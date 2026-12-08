# 蓝图：从 luka-client 移植 Motion Blur / BakePlus / HCF Optimizer + 全屏 FPS 与 glow 治理

状态：**规划（未实施）**。本文件只定方案、落点、验收与回滚，不含代码改动。

参考源码：`D:\vk-build\luka-client`（浅克隆 main，GPL-3.0；我们仓库同为 GPL-3.0，照现有 NOTICE 惯例记来源即可）。
**关键点：对方仓库自带 `port-1.7.10/`，四个功能都已为 1.7.10 写过一遍**，用的是 1.7.10 的类名
（`RenderEndPortal`、`RenderEnchantmentTable`、`EntityLivingBase`…），可以直接对读着抄，不需要反推 1.8.9 语义。

我们这边的差异（决定了移植成本）：
- 我们是 **直改源码**（CheatBreaker 1.7.10 反编译源码树），没有 mixin：对方的 `@Inject(HEAD, cancellable)`
  在我们这里就是在方法第一行 `return` 或整段替换，**更省事**。
- 渲染走 `GLCompat` → native 命令流；FBO / `glCopyTexSubImage2D` / GLSL（`CustomProgram`，shaderc）
  都已可用，`rgba16f` 也在格式表里 → Motion Blur 的"float16 历史帧"路线可行。
- 地形是 native（`Terrain`），方块实体（TE）、实体、粒子、云、HUD 仍走 GLCompat 即时模式
  → **BakePlus / HCF Opt 的收益点全在 GLCompat 侧，是真实收益**。

---

## 0. 结论速览

| 功能 | 来源（luka） | 我们落点 | 难度 | 预计收益 | 建议顺序 |
|---|---|---|---|---|---|
| **BakePlus** | `port-1.7.10/bakeplus-ornithe/**`（4 个渲染器，≈12KB） | `net/minecraft/client/renderer/tileentity/*` 4 个类 | ★☆☆☆☆ | 信标/附魔台/末地门/刷怪笼场景 +20~60% | M1（先做，1–2 天） |
| **HCF Optimizer** | `port-1.7.10/hcfopt-ornithe/**`（19 个组件，≈120KB） | `World` / `Entity*` / `RenderGlobal` / `EffectRenderer` / `GuiIngame` | ★★★☆☆ | 大团战 +30~80%，进服卡顿 -50% | M2/M3（拆 2 批） |
| **Motion Blur** | `port-1.7.10/motionblur-ornithe/**`（≈60KB） | 替换 `com/cheatbreaker/client/mod/impl/MotionBlurMod.java` + `EntityRenderer` | ★★★☆☆ | 观感对齐 + 高帧率不再"永久残影" | M4 |
| **SubFrame** | `port-1.7.10/subframe-ornithe/**`（≈700KB，录制/回放/导出） | — | ★★★★★ | 功能级（不是性能） | **不做**（见 §5） |
| **全屏 FPS** | `cbui-ornithe/.../config/{PerfOptions,RenderScaleModule}.java` 的思路 | `renderer.cpp` 后处理/天空序 + 新增 RenderScale | ★★★☆☆ | 4K 1300 → 2000~2600（缩放 0.75）/ 纯原生 ~1500~1800 | M5 |
| **glow 掉帧** | 无（我们自己 `DeepGlow`） | `com/cheatbreaker/client/render/DeepGlow.java` + native | ★★☆☆☆ | glow 开/关差从 ~20% 降到 <5% | M6 |

---

## 1. 现状地基（我们已有什么）

| 能力 | 位置 | 状态 |
|---|---|---|
| 固定管线模拟 + 命令流 | `src/vulkan/java/yt/ren/astatine/compat/GLCompat.java`、`native/src/render/commands.cpp` | 可用 |
| FBO / 纹理拷贝 / 回读 | `CopyFromTarget`、`CopyFromSurface`、`Readback`、`vkCmdBlitImage` | 可用（README 3.10 已修越界） |
| GLSL 后处理程序 | `render/custom_programs.cpp`、`shaderpack/compiler.cpp`（shaderc） | 可用（`f8020f6` 真 GLSL 编译） |
| rgba16f 附件 | `render/texture.cpp` 格式表 | 可用（需实测 Intel 驱动） |
| GPU/CPU 区段计时 | `core/prof.h`（`ACQUIRE`/`SETUP_CULL`/`FENCE_WAIT`…）、`Native.profile*` | 可用，缺"一帧一行"汇总 |
| 地形预算/调度 | `TerrainRenderer`（`budgetNanos`、`FAST_ENTRIES`）、`Terrain::apply/upload` | 可用 |
| 运行时 A/B 开关 | `core/flags.h`（RASTER_CULL / SPLIT / DIRECT / NEAR_FIRST / PRESENT_EVERY / PRESENT_DEFER） | 可用 |
| 渲染缩放入口 | 无 | **缺** |
| 实体/方块实体距离裁剪、tick 裁剪、光照队列、云缓存 | 无 | **缺** |
| 回放/录制/视频导出 | 无 | **缺** |
| 现有后处理 mod | `ContainerBlurMod`、`MotionBlurMod`（glAccum + shader group）、`ColorSaturationMod`、`EnhancementGlintMod` | 有，但都是"每帧整屏"路线 |

---

## 2. BakePlus（M1）

**机制**：把 4 个最贵的 `TileEntitySpecialRenderer` 换成"一次算好的静态几何 + 距离门限"，省掉每帧的
矩阵栈、光照开关、模型动画与多次 texture 切换。

| 原类（对方 1.7.10 版即是我们的类名） | 做法 | 关键数值（照抄） |
|---|---|---|
| `TileEntityBeaconRenderer` | 4 段旋转双层光束 → 两组交叉四边形；`beaconDistance` 外直接 return | 截面 0.30~0.70、`v=height*0.5`、alpha 0.72、`blendFunc(770,1)`、`depthMask(false)` |
| `RenderEnchantmentTable` | 浮动书本动画 → 一次性 `ModelBook.render(...,0.0F,0.15F,0.85F)`，去掉 `rotate/bob` | 平移 `+0.5,+0.75,+0.5`、`rotate(80°,Z)`、`scale 0.0625` |
| `RenderEndPortal` | 多层 `end_sky` 叠加 → 2 个 quad（底 sky + 上层 additive portal） | `0.08,0.28,0.32,0.72`、`blendFunc(770,1)`、`depthMask(false)` |
| `TileEntityMobSpawnerRenderer` | 只保留笼子；内部旋转 mob 在 `spawnerMobDistance` 外跳过 | 默认 16 格 |
| `BakePlusConfig` | 4 个 bool + 2 个距离，跟随"方块实体距离"设置按 `d/64` 缩放 | 64→(48,16)、32→(24,8) |

**落点**：`src/main/java/net/minecraft/client/renderer/tileentity/{TileEntityBeaconRenderer,RenderEnchantmentTable,RenderEndPortal,TileEntityMobSpawnerRenderer}.java`，
开关放 `com/cheatbreaker/client/mod/impl/` 新增 `BakePlusMod.java`（照 CB mod 惯例注册进 `ModManager`）。

**验收**：固定场景（30 信标 + 100 附魔台 + 10 末地门 + 20 刷怪笼，`/setblock` 脚本铺）。
`mcProfiler` 的 `tileentity` 段从 X ms → Y ms；F3 帧率 +20% 以上；逐块对照 vanilla 截图，视觉差 = 光束少一层纹理旋转（可接受）。

**风险/回滚**：全是纯 Java、单类可回退（`git checkout -- <file>`）；坐标系/法线画反就只影响该方块。

---

## 3. HCF Optimizer（M2 + M3）

对方拆成 9 个独立开关，我们照抄"独立开关 + 独立验收"，不要一把梭。

### M2（低风险、收益确定）
| 子项 | 机制 | 落点 | 默认 |
|---|---|---|---|
| **TileRenderDistance** | 牌子 24 / 箱子 48 / 头颅 48 格外不画（`TileEntityRendererDispatcher`） | `renderer/tileentity/TileEntityRendererDispatcher.java` | 开 |
| **ItemRenderCap** | 掉落物/经验球超过 256 个只画最近的、16 格内豁免 | `renderer/entity/RenderEntityItem.java`、`EntityItem` 渲染入口 | 开 |
| **ParticleCaps** | 远粒子上限 8000、每 tick 新生上限 512、96 格外不建；32 格内豁免 | `client/particle/EffectRenderer.java` + 我们已有 `ParticlesMod` UI | 开 |
| **CloudMeshCache** | 原版 fancy 云烘成 1 个 display list，只随"纹理格 + 四向颜色 + 可见面"变化重建 | `RenderGlobal.renderClouds*` | 开 |
| **SrvLookup** | 服务器列表 SRV 查询：3 次重试、成功缓存 10 分钟、系统 DNS 失效后走 1.1.1.1/DoH | `client/multiplayer/ServerAddress`/`GuiMultiplayer` 的解析入口 | 开 |

`CloudMeshCache` 注意：我们 native 地形与云是两条路，云仍走 GLCompat display list → 直接受益；
云 mesh 在 `RenderGlobal` 里是每次 tessellate，热天/高空场景收益最明显。

### M3（需要"便宜 tick"的正确实现）
| 子项 | 机制 | 落点 | 默认 |
|---|---|---|---|
| **TickCull** | 上一帧没被画 + 距相机/玩家都 > `distance` 的非玩家生物跳过 `onLivingUpdate`，只做"向服务器位置插值一步 + 动画值推进"；玩家/相机/骑乘/拴绳/受击/濒死/挥臂/带药水粒子/准星目标/刚打过的/ Boss/自身会发粒子或声音的（creeper/blaze/enderman）**永不裁**；某类生物必须先被"正常活体渲染器"画到过一次才允许裁 | `entity/EntityLivingBase.java`（`onLivingUpdate` 入口）、`RenderGlobal.renderEntities` 打"本帧画过"标记 | 开，`distance=6` |
| **LightQueue** | 客户端光照更新排队，每帧 300µs 预算（积压 >2048 时 2ms），跨帧做完再触发区块重建 | `world/World.updateLightByType` + `markBlockRangeForRenderUpdate` 链 | 开 |
| **BlockCheckCache** | 实体"在方块里/在岩浆/眼在水里/火里"按 box + 区块计数器缓存 | `entity/Entity.java` 的 `isEntityInsideOpaqueBlock`/`handleWaterMovement` 等 | **关**（对方实测粒子侧慢 15%） |
| **ParticleCollisions** | 粒子碰撞盒缓存 | `client/particle/EntityFX.java` | **关**（同上） |
| **BenchmarkController + ScenePlanner** | 一条命令铺基准场景（漏斗/物品/怪/箱子/牌子） | 新增 `dev/BenchScene.java`，只在 `-Dcb.bench=true` 时有命令 | 关 |

**TickCull 与 native 地形的交互**：native 侧 `markDirty` 预算已存在；LightQueue 排队的更新会让
`markDirty` 在"光照完成后"才发生，必须保证 **drain 在每帧 `TerrainRenderer.setup()` 之前**，
否则同帧内会出现"重建 → 再脏 → 再重建"的双倍开销。

**验收**：
- TickCull：`[tickcull] culled=N stepMax=culled/resumed/full` 三个最大单 tick 位移差 < 0.35 格（对方 `rigWatch` 同思路）；
  200 只怪场景 fps 对比；来回传送观察"回到视野的怪是否滑步"。
- LightQueue：进服/传送窗口内 `[terrain] B:（building）` 峰值下降、`frame time p99` 下降 ≥30%。
- CloudMeshCache：`[cloud] rebuild=1/帧` 只在颜色/纹理格变化时出现。

**回滚**：每个子项一个系统属性 + 一个 config 字段；`-Dcb.hcfopt.tickcull=false` 等。

---

## 4. Motion Blur（M4）

**对方的设计（要抄的就是这套）**：
- 三种模式：**V1 phosphor** `history = max(history*f, frame)`；**V2 blend** `history*w + frame*(1-w)`；
  **V3 capped** V2 但 w ≤ 0.675（不会糊成一片）。
- **权重按帧时间缩放**：`retention = weight^(dt * referenceFps)`，`referenceFps` 默认 240（= 玩家对比的那台机器）。
  → 200fps 和 2000fps 看起来一致，这是"frame-rate-independent"的核心。
- **历史帧必须是 float16**：几百 fps 时单帧权重远小于 1/255，8bit 历史会"卡住不更新"（永久残影）。8bit 只作 fallback。
- **hand-only**：手/手持物单独一层（`renderHand` 前后切 FBO），只有手糊、世界清晰。
- **三个平滑**：`smoothSwings` / `smoothFov` / `smoothHandSway` —— 把挥臂、FOV 变化、手臂摇摆插值到渲染时刻。

**我们的落点**：
- 新增 `com/cheatbreaker/client/render/motionblur/{BlurRenderer,AlphaMath,HandBlur,MotionBlurSettings}.java`（≈35KB，几乎是纯 Java+GLCompat）；
- `MotionBlurMod` 保留 CB 的设置项（Blur Type / Amount / Apply In Menus），只把实现体换成 V1/V2/V3；
- 挂点：`EntityRenderer.renderWorld` 末尾（世界画完、HUD 之前）做一次混合；`renderHand` 前后做 hand 层；
  `ItemRenderer`（挥臂）、`EntityRenderer.updateFovModifierHand`（FOV）、`EntityRenderer` 摇摆（handSway）各一处插值。

**验收**：
- 240fps 与 1000fps 两档，同样 `level=5`，`[blur] dt=.. keep=..` 打印的 fade 半衰时长一致（±5%）；
- 静止不动时 `[blur] keep=0 skip`（没有相机位移就不做全屏 pass）；
- 8bit fallback 路径在 `-Dcb.blur.float16=false` 下仍能出画面。

**风险**：`glAccum` 老模式（CB 现有 Accumulation）在我们后端是模拟实现，每帧整屏拷贝 —— 建议这一版直接**移除**
Accumulation 模式，只留 V1/V2/V3，避免用户选到最贵的那条路。

---

## 5. ~~SubFrame~~ —— **决定不做（2026-12-07）**

**结论：不做。** 理由：它是功能级模块（录制/回放/自由相机/子帧导出，对方 1.7.10 版约 700KB 源码），
对 fps 没有直接收益，却是整个蓝图里唯一的"大工程"（10–30 人日）与最大风险项（确定性、内存、包格式）。
当前优先级是**先把手上的性能收益落地**（M0–M6），SubFrame 留档待以后需要时再评估。

顺带取消的依赖：
- 不需要 `yt/ren/astatine/replay/**`、`video/**`；
- 不需要 ffmpeg 打包/探测（`FfmpegInstaller`/`Encoders`）；
- `11-motion-blur.md` 里的 `fixedDt`（为导出准备）降级为"预留 hook"，不必实现导出路径；
- `01-render-scale.md` 里 native 的 `replayRendering` 短路只是保留现状，不需要额外适配。

> 以下为当时的调研存档，**不实施**，仅在未来重新评估时作为参考。

**（存档）是什么**：录制 → 回放（自由相机）→ 视频导出（子帧混合 + ffmpeg）。四块可以独立交付。

| 期 | 内容 | 对应对方文件 | 我们落点 | 体量 | 价值 |
|---|---|---|---|---|---|
| **S1** | 录制：连接期间把 clientbound play 包 spool 到临时文件；按键开始 take，记每 tick 玩家状态、每帧相机、粒子、输入 | `Recorder.java`(47K)、`PacketTap`、`PlayerState`、`ParticleState` | `NetHandlerPlayClient`/`NetworkManager` 收包入口 + 新增 `yt/ren/astatine/replay/Recorder.java` | 中 | 有录像文件 |
| **S2** | 回放：内存加载录制，用假连接驱动 `WorldClient` 重放包，按 tick 重建世界与实体 | `Replay.java`(113K)、`Recording.java`、`Determinism`、`FrozenTimer` | 新增 `replay/Replay*.java`；`Minecraft` tick/render 分叉 | 大 | 能看回放 |
| **S3** | 自由相机 + 回放 UI（时间轴、玩家视角、暂停菜单、库存） | `Freecam.java`、`ReplayMenuScreen`(41K)、`ReplayManagerScreen`(35K)、`ReplayScreen` | 新增 `replay/gui/**` | 大 | 可用产品 |
| **S4** | 视频导出：每输出帧渲染 `subframes` 个子帧（`partialTicks` 在一个快门窗口内均分），RGBA16F 累加（sRGB→linear→加权→回 sRGB），ffmpeg 编码（NVENC 优先，H.264/HEVC） | `BlendPlan`、`Accumulator`、`Encoders`、`FfmpegSink`、`FfmpegInstaller` | `replay/video/**` + `EntityRenderer` 的 partialTicks 注入 | 中 | 核心卖点 |

**可以更早拿到价值的最小切片**：S4 其实**不依赖 S2/S3** —— 做成"live 子帧导出"：
录一段 live 帧（不做世界重建），对每帧用若干子帧重画并混合，直接出 30/60fps 带动态模糊的视频。
这样 S1 轻量化成"帧缓冲序列 + 相机轨迹"，1–2 周可出成品；回放再慢慢补。

**必须提前定死的技术点**：
1. 子帧重画需要"同一 tick 内用不同 `partialTicks` 重画世界" —— 我们的 native terrain 按帧 `setup()`，
   重画时相机参数要能多次下发（`TerrainRenderer.setup` 已是幂等，改 `tickDelta` 即可，但 `frameNanos` 预算会抖动，
   导出时要冻结预算）。
2. RGBA16F 累加需要 additive blend + 多次 draw 到不同 slot；我们 `rgba16f` 在格式表里有，但要实测
   `glBlendFunc(GL_ONE, GL_ONE)` 在该格式上是否走 float 混合（若驱动不支持 float blend → 改"逐子帧 CPU 累加"退路，慢 5–10×）。
3. ffmpeg：对方自带 `FfmpegInstaller`（下载/解压）与 NVENC 探测；我们仓库已有 `tools/*.ps1` 下载资产的先例，照做。
4. 确定性：粒子/随机数/时间 —— 对方记录了粒子状态与 `DataWatcher`；1.7.10 侧他们已写过 `ParticleState`，
   直接抄。回放不一致的兜底是"只回放世界+玩家，粒子用录制轨迹重放"。

**验收**：他们自带 `SelfTest.java` + `LiveCapture.java`（把 live 帧 RGB dump 出来逐帧 diff）——
我们照做：同一场景录 300 帧，回放渲染与 live 逐帧平均像素差 < 2/255。

**风险**：这是唯一"大工程"项。**先做 S4-live，再决定 S1–S3** 是否值得。

---

## 6. 全屏 FPS：1300 → ？

### 6.1 先算账（说明瓶颈在哪）
| | 像素 | fps | 吞吐 |
|---|---|---|---|
| 小窗 854×480 | 0.41 Mpx | ~10,000 | 4.1 Gpx/s |
| 全屏 2560×1440 | 3.69 Mpx | ~1,300 | 4.8 Gpx/s |

两者落在**同一个 ~4.5 Gpx/s 的"逐像素天花板"**上：像素比 8.99×，帧率比 7.7×，85% 的差异被像素数解释。
→ **小窗是 CPU/提交受限，全屏是 fill/带宽受限**。推论：
- 想提全屏 fps，唯一杠杆是**少画像素 / 少读写像素**（分辨率、overdraw、全屏 pass 数量、附件格式、带宽）。
- 想提小窗 fps（10k → 更高）才是 CPU 侧（命令流编码、submit、present，`SPLIT`/`DIRECT`/`PRESENT_DEFER` 那几个开关）。

按纯 fill 模型，1080p 应能到 ~2,300fps；如果实测只有 ~1,900，说明还有"与像素无关的固定成本"（fence 等待、pass 切换）。

### 6.2 M0：先把账算实（半天）
新增 `[frame]` 探针（每 300 帧一行），字段：
`fps / gpu_us / cpu_us / acquire / setup_cull / terrain_o / terrain_t / entities / particles / hud / post / present / waits`
—— 数据来源：`prof::` 区段（已有）+ `Native.profile*` + `glFinish`-free 的 VK timestamp。

判据：
- 某段 us ∝ 像素数（两分辨率对比）→ **fill/带宽**瓶颈，只能靠降像素或砍 pass；
- 某段 us 与像素无关且≈帧时间 → **CPU/提交/等待**瓶颈，靠 `SPLIT`/`DIRECT`/少 draw call 解决；
- `waits`/`FENCE_WAIT` 占大头 → GPU 排队，说明前面某段已经吃满 GPU（顺着最大的那段查）。

### 6.3 干预清单（按 ROI 排序）

| # | 干预 | 机制 | 预期（4K 原生 → ） | 风险 |
|---|---|---|---|---|
| 1 | **RenderScale（0.5–1.0）** | 3D 场景渲到小 FBO，HUD 仍原生分辨率，最后 1 次上采样 | 0.75 → ×1.78；0.66 → ×2.3 | 需要 native 侧"可缩放的世界附件 + 一次采样上屏"，HUD/文字必须不走缩放 |
| 2 | **后处理按需卸载** | glow/blur/color-saturation/vignette/container-blur 在参数=0 时**完全不建 pass**（`fa416c8` 已有先例） | +5~15% | 无 |
| 3 | **天空后置（sky last）** | 现在 `EntityRenderer` 先画天空再画地形，天空那一遍是满屏无遮挡；改成"地形先画 + 天空只填 depth==1.0 的像素"（`depth func GL_EQUAL 1.0` + 天空最后画） | 省 1 个满屏 pass，+10~25% | 雾/云/水的顺序要一起改；透明层必须仍在天空之后 |
| 4 | **HUD 节流** | 4K 下 HUD 四边形面积大；HUD 以 120–240Hz 重绘，其余帧复用上一张 HUD 纹理 | +8~20% | 输入延迟：鼠标/动画型 HUD 元素要单列白名单 |
| 5 | **半透明 overdraw** | 水面/粒子/玻璃按"远→近"已有排序；再做 per-section 的 "被遮挡就不画" + 同层邻面合并（greedy 只对不透明开） | +5~15% | 排序错误会闪 |
| 6 | **present 路径** | 确认 `DIRECT=1`、`SPLIT=1`、`PRESENT_DEFER=1`、`BUFFER_COUNT=6` 都生效；**独占全屏**（`vkCreateWin32Surface` + 真 fullscreen）避开 DWM 合成 | +3~10% | 独占全屏切窗要能恢复 |
| 7 | **附件格式** | 确认每帧没有 "rgba16f 世界附件 → 8bit resolve → 再 blit"；如果没有 HDR 需求就全程 8bit | 省 30–60% 带宽 | 与 glow/motion blur 的 float 需求冲突，需要分层附件 |
| 8 | **fence/queue 等待** | `FENCE_WAIT`/`acquire` 若随像素线性增长，说明是 GPU 排队而非 CPU —— 交给 1/2/3 解决；若恒定很大，查 `waitIdle` 是否被某 mod 每帧调用 | — | 诊断项 |

**结论**：4K 全屏 1300fps 已经是"每帧 0.77ms 画 3.7M 像素"的成绩；纯原生分辨率的天花板大概 1500–1800，
要再往上只能降内部渲染分辨率（1 号干预），或把满屏 pass 一个个砍掉（2/3/4）。
**对小窗 10000fps 的正确表述**：那是 CPU 侧成绩，和全屏不是同一个瓶颈，别拿它当基准去追。

---

## 7. glow 掉帧治理（M6）

**现状**：`DeepGlow` = 半屏 mask + 5 级下采样 + 4 级上采样 + 合成 ≈ **10 个全屏/半屏 quad + 10 次 FBO 切换**。
在 4K 全屏、一帧 0.77ms 的预算里，这条链很容易吃掉 15–25%；再叠加每次 FBO 切换导致的
**render pass end/begin + 整张 color LOAD/STORE**（4K × 8B ≈ 30MB/次），pipeline 与带宽双杀。

**分层方案（从"零风险"到"根治"）**：

| 级 | 做法 | 收益 | 风险 |
|---|---|---|---|
| **L0** | 先量：`[glow] mask=WxH levels=5 pass_us=… total_us=…`（探针已存在 `[glow]`，补计时）；再跑两分辨率对照 | — | 无 |
| **L1** | **内容不变则复用**：歌词文本/滚动/淡入都没变时，直接复用上一帧合成结果（只做最后一次叠加） | 静态时接近 0 | 歌词逐字淡入 → 判定"变了"要严格 |
| **L2** | **跟随 HUD 节流**：glow 以 60–120Hz 重算，其余帧复用（和 6.3-4 共用同一套 HUD 纹理缓存） | 与 6.3-4 叠加后 +10~20% | 快速滚动时残影 |
| **L3** | **降规格**：LEVELS 5→3；mask 1/2→1/3；UP 采样 12 tap→5 tap；只在 alpha>阈值处下采样 | 单帧成本 ×0.4 | 光晕半径变小，需重调 intensity |
| **L4** | **单 pass 替代金字塔**：一轮 dual-Kawase（或 2 次 separable 高斯）在 1/4 分辨率做完 | 10 pass → 3 pass | 观感略变，需比对 |
| **L5** | **native 化**：整条 glow 链做成一个 C++ render pass（同一 render pass 内 3–4 个 subpass 或 dynamic rendering），彻底消灭 GLCompat 的 state 保存/恢复、FBO 绑定与命令流开销 | 再省 5–10%，且稳定不抖 | 工作量 3–5 天 |

**验收**：
- `[frame]` 里 `post` 段：glow 开/关差 **< 5%**（现在大概率 20%+）；
- 静止歌词 `[glow] reuse=1`；滚动时 `[glow] pass_us` 与 L3/L4 的规格一致；
- 逐像素对照截图（峰值/边缘）差异 < 3/255。

---

## 8. 里程碑

| 里程碑 | 内容 | 工期 | 通过判据 |
|---|---|---|---|
| **M0** | `[frame]` 探针 + 两分辨率基线 + `[glow]` 计时 | 1d | 有 A/B 基线表；瓶颈归属写进 README |
| **M1** | BakePlus（4 个渲染器 + 开关 mod） | 1–2d | 基准场景 +20%；截图无回归 |
| **M2** | HCF Opt 批 1（TE 距离 / 掉落物上限 / 粒子上限 / 云缓存 / SRV） | 3–5d | 团战场景 +30%；进服不再 "ping 超时" |
| **M3** | HCF Opt 批 2（TickCull / LightQueue） | 3–5d | 200 怪 +40%；传送窗口 p99 帧时 -30% |
| **M4** | Motion Blur 重写（V1/V2/V3 + hand-only + 3 平滑） | 4–6d | 240/1000fps 观感一致；静止不做 pass |
| **M5** | 全屏 FPS 三件套（RenderScale / 后处理按需卸载 / 天空后置 + HUD 节流） | 3–5d | 4K 1300 → ≥2000（0.75 缩放口径）；纯原生 ≥1500 |
| **M6** | glow L1–L4（L5 native 化可选） | 2–3d（+3–5d） | glow 开销 < 5% |

依赖：M0 先于 M5/M6；M1/M2/M3/M4 相互独立，可并行。（M7/SubFrame 已决定不做，见 §5。）

---

## 9. 失败分支与回滚

| 症状 | 最可能原因 | 改法 |
|---|---|---|
| TickCull 后怪"滑步/瞬移" | 未豁免某类会自更新的生物 | 扩充豁免表（对方列表照抄）+ `rigWatch` 打印三档最大位移，>0.35 格就关该类 |
| LightQueue 后地形反复重建 | drain 时机在地形 upload 之后 | drain 移到 `TerrainRenderer.setup()` 之前；积压阈值降到 1024 |
| Motion Blur 高帧率出"永久残影" | 走了 8bit 历史 | 强制 float16 路径；`rgba16f` 不可用就降级成 V2 only |
| RenderScale 后字变糊 | HUD 被一起缩放 | HUD/文字/准星走独立的原生分辨率层；只缩 3D 世界 |
| 天空后置后水面/粒子穿透 | 透明层提前画 | 顺序固定：不透明地形 → 天空（只填 depth=1）→ 半透明地形 → 实体 → 天气 → HUD |
| 任何一项收益不达标 | 场景不对/被别的瓶颈掩盖 | 用 M0 的 `[frame]` 重新定位；单项 `-Dcb.<feature>=false` 关掉，避免叠加噪声 |

**回滚**：
- 每个里程碑一个独立开关（`-Dcb.bakeplus` / `-Dcb.hcfopt.*` / `-Dcb.blur` / `-Dcb.renderScale` / `-Dcb.glow.*`），
  默认值写进 config，界面里可关；
- 纯 Java 改动：`git checkout -- <file>` 即可；native 改动：`astatine.dll` 保留 `.bak`，`D:\vk-build` 保留上一版产物；
- 未提交的现有改动（水修复）：`src/main/java/net/minecraft/client/renderer/RenderGlobal.java`、
  `vulkan/native/src/terrain/terrain.cpp`、`vulkan/natives/windows-x64/astatine.dll` —— 实施前先单独成一个提交，避免和后续功能混在一起。

---

## 10. 占位符

| 占位符 | 取值 |
|---|---|
| `LUKA` | `D:\vk-build\luka-client`（`git clone --depth 1 https://github.com/lukalul/luka-client.git`） |
| `LUKA1710` | `LUKA\port-1.7.10`（**1.7.10 移植版，优先读这个**） |
| `OURS` | `D:\OpenCheatBreaker-1.7.10-vulkan` |
| `RES_SMALL` / `RES_FULL` | `854x480` / 显示器原生（2560x1440 或 3840x2160） |
| `SCENE` | 基准场景：`dev/BenchScene`（M2 落地后可用 `/bench` 一键铺） |
| `SWITCH` | `-Dcb.<feature>=false`、`-Dastatine.validation=true`（查 Vulkan 校验）、`ASTATINE_*`（native A/B） |
| `THRESHOLD` | 单项收益门槛：≥5% 才保留，否则默认关 |
