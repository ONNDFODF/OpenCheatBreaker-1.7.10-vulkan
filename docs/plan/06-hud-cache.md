# 06 · HUD 缓存（已决定不做）

> **结论：放弃，代码已回退（2026-12-08）。** 实测三次都不合格：
> 1. 手搓 `glGenFramebuffers`（只有颜色附件）→ HUD 整个消失。因为 HUD 是在 `GL_DEPTH_TEST` 开着的
>    状态下画的，没有深度附件时片元全被丢掉。
> 2. 改成"重画帧不贴、只有复用帧贴"→ HUD 变成一帧有一帧无的闪烁（50% 占空比）。
> 3. 换成 vanilla `Framebuffer`（自带深度附件）+ 每帧都贴 → 仍然闪。
>
> 对比 luka 的实现（`port-1.7.10/cbui-ornithe/.../hud/HudCache.java`）：它能成立靠三件我们没有的东西：
> ① 绘制期由 `TabCacheBlendMixin` 把混合改成预乘、粘贴用 `(ONE, ONE_MINUS_SRC_ALPHA)` 保证 alpha 累加；
> ② 只贴 64px 瓦片里被 HUD 盒子碰到的那些（满屏贴本身就不便宜）；
> ③ 他们的 HUD 是自绘的一套盒子，混合函数可控 —— 我们的 HUD 是 85 个 CB mod 各自设混合，
>    想整层缓存就得到每个 mod 里改混合语义。
>
> 想要这条路，正确顺序是：先做**瓦片化**（只贴脏区）+ **逐个 mod 归一混合**，再谈整层缓存。
> 在 `RenderScale` 之外，这一档收益最小、风险最大，先搁置。

**原目标**：把 `GuiIngame.renderGameOverlay` 的结果画进离屏图，按固定频率重画、其余帧贴上一张。
**工时**：1d　**优先级**：低（已放弃）　**依赖**：`00`

---

## 保留的结论（对将来有用）

| 事实 | 位置 |
|---|---|
| 世界 pass 结束后开始画 HUD | `EntityRenderer.updateCameraAndRender` 里 `ingameUI.renderGameOverlay(...)` |
| 进入时深度测试是关的、alpha test 是开的 | 同上（`GuiIngame.setupOverlayRendering` 之后） |
| HUD 有 ~85 个 mod 参与，混合函数各设各的 | `com.cheatbreaker.client.mod.impl.**` |
| 缓存 FBO 必须有深度附件（否则 HUD 全丢） | 实测 |
| 重画帧也必须把图贴回屏幕 | 实测 |
| 按时间（Hz）节流才有意义，按帧数在 1000fps 下等于没节流 | luka `GlobalOptions.hudRefresh`（默认 120） |

**目标**：CB 有 ~85 个 HUD mod，每帧全重画。改成"脏了才重画、否则复用上一张 HUD 纹理"，把 CPU 侧每帧成本压下来。
**工时**：1.5–2d　**优先级**：中（`01` 之后必做，否则 CPU 会顶住）　**依赖**：`01`

---

## 1. 证据

| 事实 | 位置 |
|---|---|
| HUD 唯一入口 | `EntityRenderer.java:1116` `this.mc.ingameGUI.renderGameOverlay(f, this.mc.currentScreen != null, n, n2)` |
| 调用时机 | 在 `renderWorld(...)` 之后、`updateCameraAndRender` 内 → **天然在主画面、原生分辨率** |
| HUD 内容来源 | `GuiIngame.renderGameOverlay` + `com/cheatbreaker/client/...` 的 mod 列表（`ModManager`，85 个 impl） |
| 帧时间模型 | 4K 时 `us/frame = 0.016ms + 0.204ms/Mpx` → CPU 余量 ~85%；但 `RenderScale=50%` 后 GPU 只剩 ~0.2ms，CPU 会成为新瓶颈 |

---

## 2. 设计

```
每帧：
  if (dirty || frame % hudRefreshInterval == 0)  → 画进 hudFbo（原生分辨率，含 alpha），dirty=false
  else                                          → 跳过绘制
  blit hudFbo → 主画面（always）                    ← 一次满屏 quad + 1 次纹理绑定
```

- `hudFbo` 尺寸 = `mc.displayWidth/Height`，**不参与 RenderScale**。
- `hudRefreshInterval`：默认 1（每帧都画 = 行为完全不变），设置项 `HUD refresh rate` 30–250Hz（照 luka 的默认 120）。
- `dirty` 来源（必须全部实现，否则会出现"血条不动"这类 bug）：
  - 文字/数字类：FPS、CPS、坐标、时间、ping、计时器、实体计数 → 每帧都变，**必须进"逐帧重画白名单"**
  - 状态类：血量/饥饿/护甲/经验/药水/计分板/聊天新消息/回血动画
  - 交互类：准星（受击/方块命中）、按键显示（keystrokes）、点击波纹
  - 设置变化：HUD 编辑器拖动、主题/缩放/字体变化 → 强制 `dirty=true`

**推荐分两档**（比"全部一起节流"安全得多）：
- **逐帧层**：准星、FPS/CPS、keystrokes、动画型 HUD —— 永远每帧重画（自己画到主画面，不进缓存）；
- **缓存层**：文本块、计分板、药水、聊天、面板背景 —— 走 `hudFbo` + 节流。

这样"节流"只影响本来就不怎么变的东西，不会伤到输入反馈。

---

## 3. 插入点

| 文件:行 | 动作 |
|---|---|
| `EntityRenderer.java:1116` | 包一层 `HudCache.begin()/end()`（或 `if (!HudCache.shouldDraw()) { HudCache.blit(); } else { 原调用; HudCache.commit(); }`） |
| 新增 `src/vulkan/java/yt/ren/astatine/perf/HudCache.java` | FBO 管理 + 脏标记 + 节流计数 + 尺寸变化重建（照 `DeepGlow` 的 FBO 管理写法） |
| `com/cheatbreaker/client/mod/impl/*` 里需要通知脏的 mod | 调 `HudCache.dirty()`（只在状态真的变化时调，别每帧调） |
| `GuiIngame` 聊天/计分板变更点 | 同上 |

---

## 4. 实现形状（关键片段）

```java
public final class HudCache {
    private static long fbo;            // Native.framebufferCreate(...) 或 GLCompat 的 Fbo
    private static int width, height;
    private static boolean dirty = true;
    private static int framesSinceDraw;
    private static int interval = 1;    // 1 = 每帧；20 = 12Hz @240fps

    public static void dirty() { dirty = true; }

    /** false 时这一帧不要画 HUD，只 blit 上一张。 */
    public static boolean shouldRedraw() {
        return dirty || framesSinceDraw >= interval;
    }

    public static void begin() { /* 确保 fbo 尺寸正确；bind；glClear(COLOR) */ }
    public static void commit() { dirty = false; framesSinceDraw = 0; /* unbind */ }
    public static void blit()   { framesSinceDraw++; /* 全屏 quad，glDisable(BLEND) 或 keep */ }
}
```

注意：
- `hudFbo` 需要 **alpha**（HUD 是半透明的），blit 时用 `GL_ONE, GL_ONE_MINUS_SRC_ALPHA` 或直接不透明覆盖（HUD 自己已经和世界混合过一次，所以**建议不透明覆盖**，避免二次混合变亮——先做 A/B 再定）。
- `glClear` 到透明黑之后 HUD 直接画；若走"不透明覆盖"，HUD 覆盖不到的地方必须是透明的 → 用 `glBlendFuncSeparate` 或先画一遍世界…… **最简做法：`hudFbo` 用 RGBA，blit 时用 `SRC_ALPHA/ONE_MINUS_SRC_ALPHA`，并在 `commit()` 时不 clear 到透明而是每帧 clear 到 `(0,0,0,0)`**。

---

## 5. 开关与默认

- `-Dcb.hud.cache=false`（默认 **false**，先保证不回归）
- `-Dcb.hud.refresh=250`（Hz，250 = 每帧）
- `-Dcb.hud.perFrame=<mod 名单>`：逐帧白名单，默认 `crosshair,fps,cps,keystrokes`

## 6. 验收

1. **正确性**：`refresh=250`（每帧）时，与缓存关闭状态截图 `像素差 = 0`；聊天、计分板、药水、血量、准星、keystrokes 全部正常。
2. **正确性 2**：`refresh=60` 时，手动触发变化（受伤、拾取、聊天、切物品）后**立刻**（<1 帧）更新。
3. **性能**（4K，`RenderScale=50%` 让 GPU 不再是瓶颈）：`refresh=250` → `refresh=60` 的 fps 提升 **+8~20%**；
   `RenderScale=100%` 时预计 <3%（GPU 受限）。
4. 尺寸变化（全屏↔窗口）不崩、不糊。

## 7. 失败分支

| 症状 | 原因 | 改法 |
|---|---|---|
| 血量/饥饿条不动 | 没接脏标记 | 加入脏源；或把该 mod 放进逐帧白名单 |
| HUD 变暗/发白 | 二次混合 | blit 改用不透明覆盖，或 HUD 层不 clear 到透明 |
| 准星拖影 | 准星进了缓存层 | 准星必须在逐帧层 |
| 文字发虚 | blit 用了 linear | 用 `NEAREST`（1:1 尺寸，不需要插值） |
| 编辑器拖动时残影 | 拖动不置脏 | `HudEditor` 移动/缩放时 `dirty()` |

## 8. 回滚

`-Dcb.hud.cache=false` → 走原路径（一次 `renderGameOverlay` 直接画到主画面）。

## 9. 禁止

- 不要把准星/FPS/CPS 放进缓存层。
- 不要让 HUD 缓存吃 `RenderScale` 的缩放。
- 不要在 `hudFbo` 里画 3D 东西（ESP 属于世界 pass）。
