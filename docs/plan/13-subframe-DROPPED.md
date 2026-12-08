# 13 · SubFrame —— ❌ **已决定不做（2026-12-07）**

> **这份文档不在执行清单里。不要派活，不要实现。**
>
> 决定理由：功能级模块（录制 / 回放 / 自由相机 / 子帧视频导出），对方 1.7.10 版约 700KB 源码、10–30 人日，
> **对 fps 没有收益**，却是整个计划里唯一的大工程与最大风险项（确定性、内存、包格式）。
> 当前优先级是把 M0–M6 的性能收益落地。
>
> 连带取消的依赖：
> - 不需要 `yt/ren/astatine/replay/**`、`video/**`；
> - 不需要 ffmpeg 打包/探测（`FfmpegInstaller`/`Encoders`）；
> - `11-motion-blur.md` 里的 `fixedDt` 降级为"预留 hook"，不必实现导出路径；
> - `01-render-scale.md` 里 native 的 `replayRendering` 短路保持现状即可，不需要额外适配。
> - `00-instrumentation.md` 的基准夹具与它无关，不受影响。
>
> 以下内容仅作**存档调研**，未来若要重新评估时作为参考。

---

# （存档）13 · SubFrame

**目标**：抄 luka 的 SubFrame：把游戏内发生的一切录成文件 → 用自由相机回放 → 渲染成带动态模糊的 30/60fps 视频。
**工时**：10–30d，**必须分 4 期**　**优先级**：低（功能级，不提升 fps）　**依赖**：`01`（尺寸）、`11`（导出用 BlurRenderer）

参考实现：`D:\vk-build\luka-client\port-1.7.10\subframe-ornithe\src\main\java\dev\subframe\`（≈700KB）
**这一份是"1.7.10 已经移植过"的版本**，类名与我们的环境一致（`Minecraft`/`WorldClient`/`NetHandlerPlayClient`、`Tessellator`）。

---

## 1. 分期（每期都能独立交付、独立回滚）

| 期 | 内容 | 主要文件（luka） | 我们的落点 | 工时 | 价值 |
|---|---|---|---|---|---|
| **S1** | 录制：连接期间把 clientbound play 包 spool 到临时文件；按键开始 take，记每 tick 玩家状态 + 每帧相机 + 粒子 + 输入 | `Recorder`(47K)、`PacketTap`、`PlayerState`、`ParticleState`、`Recording` | 新增 `yt/ren/astatine/replay/Recorder.java` + `Recording.java`；收包挂点 `NetHandlerPlayClient` | 3–5d | 产出录像文件 |
| **S2** | 回放：把录制加载进内存，用假连接驱动 `WorldClient` 重放包，按 tick 重建世界与实体 | `Replay`(113K)、`Determinism`、`FrozenTimer`、`ChunkWait` | 新增 `replay/Replay*.java`；`Minecraft.runTick` 分叉 | 5–8d | 能看回放 |
| **S3** | 自由相机 + 回放 UI（时间轴、切玩家视角、暂停菜单、库存） | `Freecam`、`ReplayScreen`、`ReplayMenuScreen`(41K)、`ReplayManagerScreen`(35K) | 新增 `replay/gui/**` | 5–8d | 可用产品 |
| **S4** | 视频导出：每个输出帧渲染 `subframes` 个子帧（`partialTicks` 在快门窗口均分），RGBA16F 加权累加，ffmpeg 编码 | `BlendPlan`、`Accumulator`、`Encoders`、`FfmpegSink`、`FfmpegInstaller` | 新增 `yt/ren/astatine/video/**` + `RenderTime` 注入 | 4–6d | 核心卖点 |

> **建议先做 S4-live**：不依赖 S2/S3，只对"当前这一帧"用 N 个 `partialTicks` 重画并混合，直接出 30/60fps 视频。
> 1–2 周可出成品，再回头补 S1–S3。

---

## 2. 关键技术点（照抄 luka 已验证的结论）

1. **子帧混合**（`BlendPlan`）：子帧在统一时间网格上，输出帧 k 平均"结束于它末尾的 n 个网格时刻"，
   权重可选 `equal/ascending/descending/pyramid/gaussian/gaussian_sym/gaussian_reverse`，`shutter ∈ [0.05, 2.0]`。
2. **累加器**（`Accumulator`）：每输出帧若干个 RGBA16F slot；每个子帧只拷贝一次（`staging`），
   转线性光 × 权重加到所有包含它的 slot；`resolve` 回 sRGB 画进主画面。
   → 我们已有 `Native.framebufferCreateFloat`、`GL_RGBA16F` 支持（`texture.cpp` 格式表里有 `rgba16f`）。
3. **固定 dt**：导出时要把 `BlurRenderer.fixedDt` 设成 `1/outputFps`，否则时间相关的模糊会随机器帧率变化。
4. **冻结时间**：导出期间 `FrozenTimer`（luka 用）——`System.currentTimeMillis()` 类的时间推进要冻结，
   否则粒子/动画每次都不同，回放不稳定。
5. **编码**（`Encoders`）：优先 `h264_nvenc`（`-rc vbr -cq 17 -b:v 0 -qmin 9 -qmax 29`），
   回退 `libx264 -preset medium -crf 16 -pix_fmt yuv420p`；高帧率（>H.264 上限）自动切 HEVC。
   `FfmpegInstaller` 负责下载/解压 ffmpeg（我们已有 `tools/*.ps1` 下载资产的先例）。
6. **确定性**：粒子用"录制轨迹重放"（`ParticleState` 存 tick/class/量化位置），不要指望重跑随机数。

---

## 3. 插入点（按期）

### S1（录制）
| 文件:行 | 动作 |
|---|---|
| `src/main/java/net/minecraft/client/network/NetHandlerPlayClient.java` | 每个 `handle*` 之前 `PacketTap.onClientbound(packet)`（只记录 play 阶段） |
| `src/main/java/net/minecraft/client/network/NetworkManager.java` | 连接建立/断开时 `Recorder.attach/detach` |
| `src/main/java/net/minecraft/client/Minecraft.java` `runTick` | take 期间 `Recorder.onTick()`（玩家状态、粒子快照） |
| `EntityRenderer.renderWorld` 末尾 | take 期间 `Recorder.onFrame(camera)`（每帧相机 + partialTicks） |

### S2（回放）
| 文件:行 | 动作 |
|---|---|
| `Minecraft.runTick` | 回放模式：用录制的 tick 代替真实 tick（`Replay.tick()`） |
| `Minecraft`/`NetHandlerPlayClient` | 假连接：`Replay` 直接调用 `handle*` 把包喂给 `WorldClient` |
| `World`/`ChunkProviderClient` | `ChunkWait`：等世界的区块加载到与录制一致再推进 tick |

### S3（自由相机 + UI）
| 文件:行 | 动作 |
|---|---|
| `EntityRenderer`/`RenderManager` 的相机实体 | 回放时用 `Freecam`/`ReplayScreen` 的相机代替玩家 |
| `GuiIngame`/`GuiScreen` | 新增回放菜单（照 luka 的三个 screen，改成 CB 的 UI 风格） |

### S4（导出）
| 文件:行 | 动作 |
|---|---|
| `EntityRenderer.renderWorld` | `RenderTime` 提供 `partialTicks`（导出模式下由 BlendPlan 决定，不再是 `mc.timer.renderPartialTicks`） |
| `TerrainRenderer.setup` | 导出时冻结预算（`frameNanos`），否则每个子帧的区块构建量不同 → 画面不一致 |
| 新 `video/Accumulator` | 每次子帧画完 `capture()`，输出帧结束时 `resolve()` |
| 新 `video/FfmpegSink` | 把 `resolve()` 的结果读回（`Native.readbackBegin`/`glReadPixels`）喂给 ffmpeg stdin |

---

## 4. 开关与默认

- 主开关：`SubFrame`（mod 列表里一个入口），默认关。
- 录制裁剪：录制开始键 / 停止键 / 最大内存（默认 2GB，超出转临时文件）。
- 导出：`outputFps(30/60)`、`subframes(16)`、`shutter(0.5)`、`weighting(equal)`、`encoder(auto/nvenc/x264)`。

## 5. 验收

1. **S1**：录 30 秒，文件大小合理（≈几十 MB），能在 S2 里加载不崩。
2. **S2**：用 luka 的 `SelfTest` 思路——录 300 帧 live 的 RGB（`LiveCapture`），回放同样 300 帧，**逐帧平均像素差 < 2/255**。
3. **S3**：自由相机能飞出玩家视角、能切到某个玩家视角、时间轴拖动能跳 tick。
4. **S4**：导出的 60fps 视频与"关掉 motion blur 的 live 录制"观感一致；同一段导出两次，画面完全一致（确定性）。

## 6. 失败分支

| 症状 | 原因 | 改法 |
|---|---|---|
| 回放与 live 不一致 | 粒子/随机/时间未固定 | 粒子走轨迹重放；`FrozenTimer`；固定 `fixedDt` |
| 回放卡在加载 | 区块未到齐就 tick | `ChunkWait` 等待条件放宽（等到"渲染过的区块数稳定 3 tick"） |
| 导出中途 GPU 设备丢失 | 累加器开太多 RGBA16F slot（4K×16 slot = 几百 MB） | slot 数降到 4–6；或降到 1080p 导出 |
| ffmpeg 找不到/编码失败 | 没装或 NVENC 不可用 | 优先 bundled ffmpeg；失败回退 x264；都失败则只输出 PNG 序列 |
| 导出画面撕裂 | 子帧之间世界在变（区块流式加载） | 导出前 `ChunkWait` 稳定，且冻结地形调度（`01`/`TerrainRenderer` 的预算） |

## 7. 回滚

`SubFrame` 主开关关闭 → 所有挂点走 `if (!Recorder.active) return;`；删除 `replay/`、`video/` 目录即彻底回退。

## 8. 禁止

- 不要把录制做成"每帧存整帧图像"（磁盘与内存都撑不住），必须存包 + tick 状态。
- 不要在 S1 阶段就实现回放（两件事纠缠会拖死进度）。
- 不要改 `TerrainRenderer` 的调度策略来配合导出——只允许"冻结预算"这一处开关。
- 不要在导出路径里用 `glFinish` 同步每一帧（用 `Native.readbackBegin` 的异步通道）。
