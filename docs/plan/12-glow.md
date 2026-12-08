# 12 · glow 掉帧治理（L1–L5）

**目标**：把 `DeepGlow`（歌词 / 手持物发光）的开销从"每帧 10 个 pass、4K 下一帧的 15–25%"降到 **glow 开/关差 < 5%**。
**工时**：2–3d（L1–L4），+3–5d（L5 native 化）　**优先级**：中　**依赖**：`01`（HUD/世界尺寸已分开）

---

## 1. 现状

| 事实 | 位置 |
|---|---|
| 金字塔：半分辨率 mask + `LEVELS=5` 下采样 + 4 级上采样 + 合成 ≈ 10 个 pass | `com/cheatbreaker/client/render/DeepGlow.java:36` `LEVELS`、`:438-512` 循环 |
| mask 尺寸由调用方给 | `begin(int downscale)`（`GlowHeldItemMod.maskDownscale()`、`LyricsHudMod:695`） |
| 每帧都跑（只要被调用） | 无"内容是否变化"判定 |
| 每次 FBO 切换 = render pass end/begin + 整张附件 LOAD/STORE（4K ≈ 30MB/次） | native `endPass()`/`bindFramebufferTarget` |

对照：AutoToolClient 的 `BloomUtils` 是全分辨率两趟可分离高斯（4K 下 ≈ 2.5 亿次采样/帧），**比我们还贵 5–10 倍**。
我们不需要更好的算法，只需要**不要每帧都做**+**少切 FBO**。

---

## 2. 分级方案（按顺序做，每级独立开关+独立验收）

### L1 内容不变就复用（收益最大、风险最低）
- 在 `DeepGlow` 里记一个 `contentHash`：由"要发光的几何/文本状态"决定（歌词：文本内容 + 滚动偏移 + 淡入进度 + 颜色；
  手持物：物品 ID + 附魔 + 视角 + 强度参数）。
- `begin()` 时算 hash，`end()` 时保存；如果这一帧 hash 与上一帧相同且 mask 尺寸未变 → **`begin` 直接返回 false**，
  调用方跳过 mask 绘制，只把上一帧的合成结果再叠一次（或干脆不叠，因为上次已经叠过 → 用一个 `composited` 标记）。

### L2 跟随 HUD 刷新率
- glow 的重算频率上限接到 `06-hud-cache.md` 的 `HUD refresh rate`（默认 250Hz = 每帧，可降到 60/120）。
- 与 L1 共用"复用上一帧合成图"的路径。

### L3 降规格（观感可接受）
- `LEVELS: 5 → 3`（4 次下/上 → 2 次）；
- mask 下采样 `2 → 3`（1/2 → 1/3 分辨率）；
- 上采样的 12-tap 模板 → 5-tap；
- 目标：单帧成本 ×0.4，光晕半径靠 `intensity` 补回来（**不要**靠调大半径）。

### L4 单/双趟替代金字塔
- 在最小一级做一次真正的**可分离高斯**（横向 5 tap + 纵向 5 tap），替代"再多两级叠加"。
- pass 数：10 → 6。

### L5 native 化（可选，收益 5–10% 且不抖）
- 把整条链做成一个 C++ render pass（同一 render pass 内 3–4 个 subpass 或 dynamic rendering），
  消除 GLCompat 的状态保存/恢复、FBO 绑定、命令流开销。
- 新增 `Native.glowBegin/glowEnd` + `vulkan/native/src/render/glow.cpp`；
  **这是唯一允许新增 native 渲染文件的任务**（`README.md` §4 已登记）。
- 尺寸固定为 1/2 或 1/4，不复用 `DeepGlow` 的 Java 代码。

---

## 3. 插入点

| 文件:行 | 动作 |
|---|---|
| `DeepGlow.java` `begin(int)` | 加 hash 判定 + L2 频率判定，返回 `false` 表示"这一帧不用重算" |
| `DeepGlow.java` `end(r,g,b,intensity,radius)` | 保存 hash/时间戳；L3/L4 的层数与模板改这里 |
| `GlowHeldItemMod.java:173` | 处理 `begin()` 返回 false 的路径（只 blit 上一帧结果 / 直接 return） |
| `LyricsHudMod.java:695` | 同上 |
| `DeepGlow.java` 的 `[glow]` 探针 | 补 `pass_us` / `mask=WxH levels=N reuse=0/1` |

---

## 4. 开关与默认

| 开关 | 默认 |
|---|---|
| `-Dcb.glow.reuse=true`（L1） | true |
| `-Dcb.glow.maxHz=250`（L2） | 250（等于每帧，等价关闭 L2） |
| `-Dcb.glow.levels=5`（L3） | 5 |
| `-Dcb.glow.singlePass=false`（L4） | false |
| `-Dcb.glow.native=false`（L5） | false |

## 5. 验收

1. `[frame]` 的 `post` 段：**glow 开/关差 < 5%**（4K、`RenderScale=100%`）。
2. 静止歌词/静止手持物：`[glow] reuse=1`，且 `pass_us ≈ 0`。
3. 逐像素：L3/L4 与原实现的发光峰值与半径差异 < 3/255（`shots/12/l1..l4.png`）。
4. 滚动歌词（快速换行）不出现"卡住不更新"（L1 的 hash 必须包含滚动偏移与淡入进度）。

## 6. 失败分支

| 症状 | 原因 | 改法 |
|---|---|---|
| 歌词发光"卡住" | hash 漏了某个输入（滚动/淡入/颜色） | 把该输入进 hash；用 `[glow] hash=..` 打印前后两帧对比 |
| 手持物发光延迟一帧 | L1 复用了上一帧合成图 | 手持物路径允许 `maxHz=250`（不节流），只对歌词节流 |
| L3 后光晕太小 | mask 分辨率降低导致半径变小 | 提高 `intensity`，不要提 `radius` |
| L5 native 版与 Java 版不一致 | 采样模板/颜色空间不同 | 先让 L5 与 L4 完全相同再切换；用像素 diff 卡 |
| 与 `01` 冲突 | mask 尺寸按窗口算而世界在缩放 | mask 尺寸必须用 `mc.displayWidth/Height`（HUD 层尺寸），与 RenderScale 无关 |

## 7. 回滚

五个开关全关 → 与原实现完全一致（L1 默认开但 hash 每帧变化时等价于原行为）。
L5 未启用时不要引入 native glow 文件调用。

## 8. 禁止

- 不要改成 AutoToolClient 那种"全分辨率两趟 + 带 depth 的 mask FBO + 每帧双清"。
- 不要在 `DeepGlow` 里加 `glGet*` 同步查询（会 GPU 同步，比 10 个 pass 还贵）。
- 不要把 glow 挪进 HUD 缓存（`06`）里——它要跟随世界/文字动画，自己一套节流。
