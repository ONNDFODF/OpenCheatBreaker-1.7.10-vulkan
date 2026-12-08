# 蓝图索引（给子代理）

这一组文档是**可独立执行的施工图**。每份 = 一个功能/一项优化，互不重叠、按文件划分，可以并行分派。
每份都写了：插入点（文件:行 + 锚点）、实现形状、开关、验收判据、失败分支、回滚。

先读这一份，再按分配读你那一份；**不要读别人的文档去改不属于你的文件**。

---

## 0. 全局约定（所有任务都适用）

1. **默认行为不变**：每个功能加默认关闭/默认 100% 的开关；开关关掉时，帧耗时与现在相同（±2%）。
2. **开关命名**：`-Dcb.<area>.<flag>=true|false`（例：`-Dcb.renderScale=75`、`-Dcb.terrain.earlyz=false`）。
   运行时也能切的优先走 `Native.setFlag` / `flags.h`（见 `vulkan/native/src/core/flags.h`）。
3. **一个任务一个提交**，提交信息写清楚"改了什么/为什么/验收数字"。不要夹带格式化、不要重排 import。
4. **改 Java 用能保持 UTF-8 的编辑器**，不要用 `Get-Content | Set-Content` 整文件回写（README 3.14：会把中文注释写成乱码）。
5. **native 改了必须重编 + 拷两份 DLL**（README §2）：`D:\vk-build\astatine.dll` → `vulkan/natives/windows-x64/` **和** `run/astatine/natives/`。
   只拷第一份等于在测旧二进制，这个坑已经埋过。
6. **验收一律用同一套**（见 `00-instrumentation.md`）：`ASTATINE_PROFILE=1` + 固定场景 + 两个分辨率。
   没有数字的"看起来变快了"不接受。
7. **单项门槛 ≥5%**，不到就默认关掉并把数字写进文档，不要硬留。
8. **画质回归要截图**：每项都要有 100%（或关闭）与生效状态的同机位对比图，放在 `docs/plan/shots/<item>/`。
9. **不要顺手改**：`vulkan/native/src/terrain/*`（除非文档明确要求）、`TerrainRenderer` 的预算参数、`EntityRenderer` 里与水/雾/透明层顺序无关的部分。

---

## 1. 任务清单与依赖

| 文档 | 内容 | 工时 | 依赖 | 风险 |
|---|---|---|---|---|
| `00-instrumentation.md` | 基准夹具：`ASTATINE_PROFILE` 采集脚本 + 表格 | 0.5d | — | 无 |
| `01-render-scale.md` | RenderScale（native 已实现，缺 Java 接线 + 设置项） | 0.5–1d | 00 | 低 |
| `01a-hand-decision.md` | RenderScale 是否影响第一人称手：决策记录 + 结束点依据 | — | 01 | — |
| `02-draw-order-sky-clouds.md` | 天空/云移到不透明地形之后 | 0.5d | 00 | 低 |
| `03-solid-layer-early-z.md` | solid 层关 alpha test → 开 early-Z | 0.5d | 00 | 低 |
| `04-postfx-unload.md` | 后处理"未启用就完全不建 pass"审计 | 1–2d | 00 | 低 |
| `05-clears.md` | 跳过彩色清屏 / 手部前深度清屏加 scissor | 0.5d | 02 | 中（易出残影） |
| `06-hud-cache.md` | HUD 缓存 + 节流 | 1.5–2d | 01 | 中（输入延迟） |
| `07-textures-mip-aniso.md` | 图集 mip / aniso 体检与 A/B | 0.5d | 00 | 低 |
| `08-bakeplus.md` | 4 个方块实体渲染器换成静态几何 | 1–2d | 00 | 低 |
| `09-hcf-tile-item-particle.md` | 方块实体距离 / 掉落物上限 / 粒子上限 / 云 mesh 缓存 / SRV | 3–5d | 00 | 低 |
| `10-hcf-tickcull-lightqueue.md` | 生物 tick 裁剪 + 光照队列 | 3–5d | 09 | 中 |
| `11-motion-blur.md` | 动态模糊重写（V1/V2/V3 + float16 history + hand-only） | 4–6d | 01 | 中 |
| `12-glow.md` | glow 掉帧治理 L1–L5 | 2–3d(+3–5d) | 01 | 低 |
| ~~`13-subframe.md`~~ | ❌ **决定不做**（功能级、10–30d、对 fps 无收益、风险最高）；调研已留档为 `13-subframe-DROPPED.md` | — | — | — |

**执行顺序**：`00` 必须先做完（否则所有验收没有基准）。
之后可并行：`01` / `02` / `03` / `04` / `07` / `08` / `09`。
`05` 在 `02` 之后；`06` 在 `01` 之后；`11`、`12` 在 `01` 之后。
（SubFrame 已决定不做，无后续任务。）

## 2. 建议的子代理分工（文件不冲突，可同时跑）

| 子代理 | 任务 | 独占文件 |
|---|---|---|
| **A** | 00 + 01 + 06 | 新增 `src/vulkan/java/yt/ren/astatine/render/RenderScale.java`、`src/vulkan/java/yt/ren/astatine/perf/*`、`tools/bench.ps1`、`EntityRenderer`（01/06 的插入点）、`GuiIngame` |
| **B** | 02 + 03 + 05 | `EntityRenderer.renderWorld` 的绘制顺序段、`RenderGlobal.sortAndRender` |
| **C** | 04 + 12 | `MotionBlurMod`/`ContainerBlurMod`/`ColorSaturationMod`/FXAA 的开关点、`DeepGlow.java` |
| **D** | 08 + 09 + 10 | `renderer/tileentity/*`、`renderer/entity/RenderItem|RenderXPOrb`、`EffectRenderer`、`RenderGlobal.renderCloudsFancy`、`World.updateLightByType`、`EntityLivingBase` |
| **E** | 07 + 11 | 纹理参数 A/B 报告、新增 `render/motionblur/*` |

> A 和 B 都会碰 `EntityRenderer.java`：**先由 A 落 01/06 的插入点并提交，B 再在此基础上改 02/05**，或者两人约定行号偏移后自行 rebase。

## 3. 验收记录格式（每份文档末尾都贴这个表的填写结果）

```
item:      01-render-scale
build:     <git sha>
scene:     spawn / 固定朝向 / 视距32 / 天空+云+地形满屏
config:    ASTATINE_PROFILE=1, vsync=off
RES        100%     85%      75%      66%      50%
2560x1440  ___fps   ___fps   ___fps   ___fps   ___fps
   gpu_us  ___      ___      ___      ___      ___
854x480    ___fps   ...
视觉:      shots/01/100-vs-75.png（差异仅在世界：软边；手/文字一致）
结论:      保留 / 关闭（原因）
```

## 4. 失败与回滚的通用做法

- 任何一项出问题：**先把它自己的开关关掉**，确认帧耗时回到基线，再决定修还是弃。
- 纯 Java 改动：`git checkout -- <file>` 即可复原。
- native 改动：保留上一版 `astatine.dll` 为 `astatine.dll.bak`，回滚时拷回两处。
- 不要让两个任务同时改 `vulkan/native/src/render/renderer.cpp`；需要改它的一律先在本文件下登记（目前只有 `01` 允许临时加探针、`12-L5` 允许做 native glow pass）。
