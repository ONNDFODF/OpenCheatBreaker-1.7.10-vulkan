# 01 · RenderScale（native 已实现，只缺 Java 接线）

**目标**：把世界 pass 渲到 `percent%` 尺寸的 FBO，最后拉伸回主画面，HUD/文字/手保持原生分辨率。
**工时**：0.5–1d　**优先级**：最高（ROI 最大）　**依赖**：`00`

---

## 1. 证据（已核对，实现者需复核行号）

| 事实 | 位置 |
|---|---|
| native 侧已完整实现缩放：建 `scaleTarget`、切 target、viewport/scissor 自动换算、结束时拉伸回主画面 | `vulkan/native/src/render/renderer.cpp:379` `renderScaleBegin`、`:399` `renderScaleEnd` |
| `present()` 会兜底调用 `renderScaleEnd()`（世界 pass 抛异常时也不会卡住） | `renderer.cpp:1303` |
| 100% / 0% / `externalPass` / `replayRendering` 时自动短路（等于不生效） | `renderer.cpp:381-397` |
| JNI 已导出 | `vulkan/native/src/jni/natives.cpp:480`、`:490` |
| Java 绑定已存在 | `src/vulkan/java/yt/ren/astatine/Native.java:65-66` |
| **全仓库没有任何 Java 调用者** | `grep renderScaleBegin` 只命中 `Native.java` |
| 当前 native 绑定的 framebuffer 句柄 | `src/vulkan/java/yt/ren/astatine/render/GL.java:221` `GL.framebufferValue()`（0 = 窗口） |
| 世界 pass 起点 | `src/main/java/net/minecraft/client/renderer/EntityRenderer.java:1192` `renderWorld(float, long)` |
| 世界 pass 内"画手"之前的最佳结束点 | 同上文件 `:1538`（`RenderGlobalFloatEvent` 之后、`:1539` `endStartSection("hand")` 之前） |

---

## 2. 插入点

| 文件:行 | 锚点 | 动作 |
|---|---|---|
| `src/vulkan/java/yt/ren/astatine/render/RenderScale.java` | 新文件 | 见 §3 |
| `EntityRenderer.java:1192` 后（`renderWorld` 方法体第一行） | `public void renderWorld(float f, long l) {` | `yt.ren.astatine.render.RenderScale.begin();` |
| `EntityRenderer.java:1538` 之后 | `handleEvent(new RenderGlobalFloatEvent(renderGlobal, f));` | `yt.ren.astatine.render.RenderScale.end();` |
| CB 视频设置页 | `com/cheatbreaker/client/mod/impl/` 里新增 `RenderScaleMod.java`（照现有 `AbstractMod` 抄一个只有一项设置的 mod） | `Render Scale: 100 / 85 / 75 / 66 / 50 %` + `Pixelated(nearest)` 布尔 |

> 不要用 mixin——我们是直改源码。

---

## 3. 实现形状

```java
package yt.ren.astatine.render;

import yt.ren.astatine.Native;
import yt.ren.astatine.render.GL;

/** 世界 pass 的渲染缩放。native 侧自己做 FBO 切换与拉伸（renderer.cpp: renderScaleBegin/End）。 */
public final class RenderScale {
    private static int percent = 100;      // 由设置项写
    private static boolean nearest;        // 由"Pixelated"写
    private static boolean active;

    public static void set(int pct, boolean pixelated) {
        percent = Math.max(25, Math.min(100, pct));
        nearest = pixelated;
    }

    public static void begin() {
        if (percent >= 100) return;                        // JNI 内部已有 Renderer::ready() 保护，Java 侧不需要判断原生是否可用
        long picture = GL.framebufferValue();              // 游戏刚绑过 mc.getFramebuffer()
        if (picture == 0L) return;                         // 窗口直绘：native 侧 picture=null 会自己短路，这里提前省一次命令
        Native.renderScaleBegin(picture, percent, nearest);
        active = true;
    }

    public static void end() {
        if (!active) return;
        active = false;
        Native.renderScaleEnd();
    }
}
```

要点：
1. `begin()` 必须在游戏 `bindFramebuffer(mc.getFramebuffer())` **之后**（`updateCameraAndRender` 里已绑过），
   否则 native 的 `requested != picture` 检查会直接返回、缩放不生效。
2. `end()` 放在画手之前 → **手走原生分辨率**（见 `01a-hand.md` 的结论）。
3. `active` 是幂等保护；native 的 `renderScaleBegin` 自己也会先 `renderScaleEnd()`，重复调用安全。
4. 若 `GL.framebufferValue()` 在某些路径下返回 0（窗口直绘 `direct`），native 会短路 → 表现为"这一帧不缩放"，不崩。

---

## 4. 开关与默认

- `-Dcb.renderScale=<25..100>`，默认 `100`（行为与现在完全相同）。
- `-Dcb.renderScale.nearest=true`，默认 `false`（linear 拉伸）。
- 设置界面改动立即生效（下一帧读 `percent`），不需要重载资源。

---

## 5. 验收

1. **功能**：`-Dcb.renderScale=75` 进世界，画面正常、无黑屏、无残影；按 F2 截图仍是全窗口尺寸。
2. **性能**（`00` 的夹具，4K 全屏）：

| 设置 | 预期 fps |
|---|---|
| 100% | 基线（≈1300） |
| 85% | ≈1600 |
| 75% | ≈2100 |
| 66% | ≈2900 |
| 50% | ≈4500 |

   `[frame]` 的 `zone: terrain/translucent/immediate` 应按 `s²` 下降；`present`/`submit` 只按 1 次满屏上采样增加（≈+0.04ms）。

3. **画质**：`shots/01/100-vs-75.png` 同机位对比——世界变软，**HUD 文字、准星、物品栏、手完全一致**。
4. **不缩放路径**：`percent=100` 时 `ASTATINE_PROFILE` 的 `us/frame` 与基线差值 < 2%（证明 100% 真的没有额外开销）。

---

## 6. 失败分支

| 症状 | 原因 | 改法 |
|---|---|---|
| 画面全黑/花屏 | `end()` 没执行到（世界 pass 中途 return/抛异常） | 确认 `EntityRenderer:1538` 在**所有** return 路径之前；native 的 `present()` 兜底会救，但会有 1 帧异常 |
| 完全没变化（fps 不变） | `picture` 与 native 的 `requested` 不一致 | 临时在 native `renderScaleBegin` 里打一行 `[renderScale] picture=%p requested=%p`，对照 `GL.framebufferValue()` 的值排查 |
| 世界被裁掉一角 | viewport 没跟着缩放（native 注释要求 `currentViewport/currentScissor` 在目标切换后重算） | 检查 `renderer.cpp` 的 `currentViewport()` 是否已按 `scaleTarget` 尺寸换算；未换算则在此文件修正（这是 `01` 唯一允许碰 native 的地方） |
| HUD 也变糊了 | 结束点放太晚（在 `renderGameOverlay` 之后） | 结束点必须在 `renderWorld` 内部，HUD 在 `updateCameraAndRender` 里更后面 |
| 手变糊 | 结束点放太晚（在 `renderHand` 之后） | 移到 `:1538` |
| 缩放后文字/线框抖动 | 用 `nearest` 又在 85% 这种非整数比 | 默认 `linear`；`nearest` 只给 50/66 这种明显像素风的档 |

## 7. 回滚

`RenderScale.begin()` 首行 `if (true) return;` 或默认 `percent=100` → 完全无行为变化；删除新文件 + 两处调用即彻底回滚。

## 8. 禁止

- 不要自己用 Java FBO 实现缩放（native 已有一份，做两份会互相打架）。
- 不要缩放 HUD/皮肤/背包 GUI。
- 不要在 `percent` 变化时重建纹理/资源。
