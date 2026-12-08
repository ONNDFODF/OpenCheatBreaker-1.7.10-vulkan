# 10 · HCF Optimizer 批 2（生物 tick 裁剪 + 光照队列）

**目标**：两个"少算"的优化：看不见的远处生物跳过客户端 tick；客户端光照更新排队、按帧预算完成。
**工时**：3–5d　**优先级**：中（收益大但风险高于批 1）　**依赖**：`09`

参考实现：`D:\vk-build\luka-client\port-1.7.10\hcfopt-ornithe\src\main\java\dev\hcfopt\{TickCull,LightQueue}.java` + 对应 mixin

---

## 1. TickCull（生物 tick 裁剪）

### 1.1 机制
- **只在客户端**：跳过的是 `EntityLivingBase.onUpdate → onLivingUpdate` 的完整逻辑，服务端无感（客户端从不给别人的 mob 发包）。
- 跳过时改为 `cheapTick()`：只把位置向服务器发来的目标位置插值一步 + 动画值推进，保证"回来时不瞬移"。
- 触发条件（**全部**满足才裁）：非玩家、不是相机实体、不是骑乘/被骑、没拴绳、没受击/濒死/挥臂、没有药水粒子、
  不在准星上、不是刚打过的、不是 Boss、类自身不产生粒子/声音（creeper/blaze/enderman 等白名单排除）、
  上一帧**没被画出来**、并且距离相机与玩家都 > `distance`（默认 6）。
- **安全阀**：某个类必须先被"正常活体渲染路径"画到过一次，才允许裁它（防止用别的渲染路径画的实体被误判为"看不见"）。

### 1.2 插入点
| 文件:行 | 锚点 | 动作 |
|---|---|---|
| `src/main/java/net/minecraft/entity/EntityLivingBase.java:1362` | `public void onLivingUpdate()` | 开头：`if (TickCull.shouldSkip(this)) { TickCull.cheapTick(this); return; }` |
| `src/main/java/net/minecraft/client/renderer/entity/RenderManager.java` | `renderEntityWithPosYaw` / `renderEntityStatic` | 画到一个实体就 `TickCull.markDrawn(entity.getClass())` |
| `src/main/java/net/minecraft/client/renderer/entity/Render.java` | `doRender` | 同上（兜底，两条路都打） |
| 新增 `com/cheatbreaker/client/perf/TickCull.java` | 新文件 | 照 luka 同名类 |

### 1.3 验收
- **不瞬移**：`rigWatch` 思路——记录"被裁的生物"、"刚恢复的生物"、"一直完整 tick 的生物"三档单 tick 最大位移，
  退出时打印 `[tickcull] culled=N stepCulled=a stepResumed=b stepFull=c`；要求 `a,b ≈ c < 0.35 格`。
- **性能**：200 只怪（关掉 AI 让它站着也行）场景，`execute` 与 `us/frame` 下降，fps **+30~40%**；
  `[tickcull] culled/frame` 应该 ≈ 视野外怪的数量。
- **正确性**：来回传送/看向远处，怪不"滑步"、不"卡住"、不消失；死亡动画、受击动画正常。

### 1.4 失败分支
| 症状 | 改法 |
|---|---|
| 怪回来时瞬移 | `cheapTick` 的插值没生效；对照 luka 的 `Living#hcfopt$cheapTick()` |
| 怪站着不动（本该走动） | 该类原先被裁掉了却需要 AI：加入白名单或提高 `distance` |
| 女巫/烈焰人粒子消失 | 白名单排除漏了该类（它们 tick 时发粒子/声音） |
| 玩家被裁 | 条件里 `entity == mc.thePlayer` / `== mc.renderViewEntity` 没排除 |
| 与反作弊模块冲突 | `com.cheatbreaker.client.anticheat` 只观察"附近玩家"，不涉及 mob；若发现异常，先关开关 |

---

## 2. LightQueue（光照更新排队）

### 2.1 机制
- 客户端收方块变化时，原版会**立即**做 flood-fill 重算光照（一个包带很多变化时 10–20ms 卡在游戏线程）。
- 改成：把请求压进 ring（去重：同方块同类型只记一次），每帧开头在预算内（正常 300µs，积压 >2048 时 2ms）排干。
- 排干时必须**在地形重建之前**完成，否则同一帧会"重建→再脏→再重建"。

### 2.2 插入点
| 文件:行 | 锚点 | 动作 |
|---|---|---|
| `src/main/java/net/minecraft/world/World.java:2122` | `public boolean updateLightByType(EnumSkyBlock, int, int, int)` | 开头：`if (LightQueue.defer(this, type, x, y, z)) return true;`（"已排队"） |
| `src/main/java/net/minecraft/client/Minecraft.java` | `runTick()`（世界更新之前，尽早） | `LightQueue.drain()` |
| `TerrainRenderer.setup()` 的开头 | `src/vulkan/java/yt/ren/astatine/terrain/TerrainRenderer.java` `setup(...)` | 加一行断言/顺序保护：`LightQueue.drain()` 必须在 `Native.terrainSetup(...)` 之前（或直接在 `Minecraft.runTick` 里早于世界 tick） |
| 新增 `com/cheatbreaker/client/perf/LightQueue.java` | 新文件 | 照 luka 同名类（`LongSet` 去重 + ring + 预算） |

### 2.3 验收
- **卡顿**：进服/传送/大面积方块变化时，`frame time` 的 p99 下降 **≥30%**；`[lightqueue] queued=..drained=..frame_us=..`
  单帧不应超过 2.5ms。
- **正确性**：光照最终一致（推方块/放火把/挖洞，光照在 ≤3 帧内正确）；`[terrain]` 的 `Q:`（queued）不应持续上涨。
- **不重复重建**：`Native.terrainMarkDirty` 的调用次数不因本项增加 >10%。

### 2.4 失败分支
| 症状 | 改法 |
|---|---|
| 光照永久不更新 | 排干点没跑到（比如世界没 tick）→ 放到 `runTick` 更早处 |
| 地形反复重建 | 排干晚于 `TerrainRenderer.setup()` → 前移；或把积压阈值从 2048 降到 1024 |
| 进服卡一下 | 首次 `drain` 积压太多 → 首次允许"立即排干"（`draining` 标志防重入） |
| 光照闪烁 | 同一方块被"排队"和"立即"两条路同时处理 → 在 `defer` 成功后原调用必须 return |

---

## 3. 明确不做（写进文档，避免后来者重复踩）

- **`BlockCheckCache`**（实体"在方块里/在岩浆/眼在水里"缓存）：luka 实测**粒子侧慢 15%**，且实体侧收益不稳定 → 我们不做。
- **`ParticleCollisions`**（粒子碰撞盒缓存）：同上，默认 off。
- **`BenchmarkController` / `ScenePlanner`**：只是他们的基准工具，我们有自己的 `00` 夹具，不需要。

## 4. 开关与默认

`-Dcb.hcfopt.tickcull=true`（默认 true，`distance=6` 可调）
`-Dcb.hcfopt.lightqueue=true`（默认 true）

## 5. 回滚

两个开关分别关闭 → 走原逻辑；`TickCull` 的 `shouldSkip` 首行 `return false` 也是安全回退。

## 6. 禁止

- 不要在 `EntityLivingBase.onUpdate` 里裁（只能裁 `onLivingUpdate`，前者还负责位置/碰撞同步）。
- 不要在服务端世界（`!world.isRemote`）生效。
- 不要让 `LightQueue` 处理区块加载（只处理 `updateLightByType`）。
