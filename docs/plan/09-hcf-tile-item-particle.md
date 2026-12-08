# 09 · HCF Optimizer 批 1（距离与上限：低风险、收益确定）

**目标**：5 个互相独立的子项，每个都能单独开关、单独验收。全部是"少画/少算远处的东西"，不改任何渲染路径。
**工时**：3–5d　**优先级**：高　**依赖**：`00`、`08`（共用"方块实体距离"设置项）

参考实现：`D:\vk-build\luka-client\port-1.7.10\hcfopt-ornithe\src\main\java\dev\hcfopt\`
（`TileEntityRendererDispatcherMixin` / `RenderEntityItemMixin` / `EffectRendererMixin` / `RenderGlobalCloudsMixin` / `SrvLookup`）

---

## 1. 子项一览

| # | 子项 | 机制 | 默认 | 预期 |
|---|---|---|---|---|
| 9.1 | 方块实体渲染距离 | 牌子 24 / 箱子 48 / 头颅 48（格）外不画 | 开 | 成排箱子/牌子场景 +20~40% |
| 9.2 | 掉落物渲染上限 | 最多 256 个，16 格内豁免 | 开 | 战利品堆 +20~50% |
| 9.3 | 粒子上限 | 远粒子上限 8000 / 每 tick 新生成 512 / 96 格不建；32 格豁免 | 开 | 粒子爆炸场景 +30%+ |
| 9.4 | 云 mesh 缓存 | fancy 云烘成一个 display list，只随纹理格/颜色/可见面变化重建 | 开 | 云场景 CPU -50% |
| 9.5 | SRV 查询加固 | 3 次重试、成功缓存 10 分钟、系统 DNS 失效走 1.1.1.1/DoH | 开 | 服务器列表不再"ping 超时" |

---

## 2. 逐个插入点

### 9.1 方块实体渲染距离
| 文件:行 | 锚点 | 动作 |
|---|---|---|
| `client/renderer/tileentity/TileEntityRendererDispatcher.java:94` | `public void renderTileEntity(TileEntity, float)` | 方法开头按方块类型查距离表，超出 `return` |
| 同上 `:107` | `renderTileEntityAt(TileEntity, double,double,double,float)` | 兜底：用 `d,d2,d3` 的平方和判距离（相机相对坐标） |

距离表：`sign=24`、`chest=48`、`skull=48`、其它走全局 `tileDistance`（与 `08` 共用，64 = 不限制，按 `d/64` 缩放）。
注意：**箱子/牌子的内容（`renderTileEntity` 已经拿到的 TE）不要清理**，只跳过渲染。

### 9.2 掉落物上限
| 文件:行 | 锚点 | 动作 |
|---|---|---|
| `client/renderer/entity/RenderItem.java:48` | `doRender(EntityItem, double,double,double,float,float)` | 每帧计数器（`frame` 变化时清零）：超过 `maxRenderedItems` 且距离 > 16 格 → `return` |
| `client/renderer/entity/RenderXPOrb.java` | `doRender(EntityXPOrb, ...)` | 同上（经验球单独计数） |
| 计数复位点 | `RenderGlobal.renderEntities` 或 `EntityRenderer.renderWorld` 的帧首 | `ItemRenderBudget.beginFrame()` |

排序问题：想要"画最近的 256 个"需要先按距离排序（luka 的做法是**先收集再画**）；简化版可以先到先画，
但**必须保证 16 格内的一定画**。若实现排序，放在 `RenderGlobal.renderEntities` 收集阶段。

### 9.3 粒子上限
| 文件:行 | 锚点 | 动作 |
|---|---|---|
| `client/particle/EffectRenderer.java` | `addEffect(EntityFX)` | `perTickSpawns` 超 512 且距离 > 32 → 丢弃；`particles.size()` 超上限且最远者距离 > 96 → 移除最远 |
| 同上 | `updateEffects()` | 每 tick 重置 `perTickSpawns` |
| 与既有 UI | `com/cheatbreaker/client/mod/impl/ParticlesMod.java` | 复用它的设置项，追加"远距离上限 / 每 tick 上限 / 距离上限" |

**不要**动粒子的物理/渲染，只控制"生不生成、留不留"。

### 9.4 云 mesh 缓存
| 文件:行 | 锚点 | 动作 |
|---|---|---|
| `client/renderer/RenderGlobal.java:1416` | `renderCloudsFancy(float)` | 开头：`int list = CloudMeshCache.listFor(cellX, cellZ, r, g, b, bottom, top); if (list != 0) { glCallList(list); return; }` |
| 新增 `com/cheatbreaker/client/render/CloudMeshCache.java` | 新文件 | 照 luka 的 `CloudMeshCache.java`（≈16KB）移植：key = 纹理格 + 四向颜色打包 + 上/下面可见位 |

参考常量：`CELL=8`、`REACH=4`、`THICKNESS=4.0`、`ALPHA=0.8`、`UV_STEP=1/256`、`INSET=1/1024`。

### 9.5 SRV 查询加固
| 文件:行 | 锚点 | 动作 |
|---|---|---|
| `client/multiplayer/ServerAddress.java:60-75` | `_minecraft._tcp.` 的 `DirContext.getAttributes` | 换成 `SrvLookup.resolve(host)`：3 次重试 / 成功缓存 10min / 失败缓存 30s / 系统 DNS 无答案时走 1.1.1.1 与 DoH |
| 新增 `com/cheatbreaker/client/util/SrvLookup.java` | 新文件 | 直接移植 luka 同名类（注意去掉 Fabric 依赖） |

注意：**返回值形状必须与原来一致**（`{host, port}`，去掉目标末尾的点）。

---

## 3. 开关与默认

全部默认开，各有独立开关：
`-Dcb.hcfopt.tileDistance=true`、`-Dcb.hcfopt.itemCap=true`、`-Dcb.hcfopt.particleCap=true`、
`-Dcb.hcfopt.cloudMesh=true`、`-Dcb.hcfopt.srv=true`。

## 4. 验收（每项独立）

| 子项 | 场景 | 判据 |
|---|---|---|
| 9.1 | 200 个箱子 + 200 个牌子排成两排 | fps +20%, `zone: meshes` -40%；远处箱子消失但靠近即出现 |
| 9.2 | 地面 2000 个掉落物 + 100 个经验球 | fps +30%；16 格内一个不少 |
| 9.3 | TNT 连爆 + 火光粒子 | fps +30%；远处粒子消失，近处完整 |
| 9.4 | 站在云层下方抬头，跑动 | `execute`/`submit` 下降；云外观与原来像素级一致（同一 display list 每次同样三角形） |
| 9.5 | 连一个用 SRV 的服务器（如 `*.hypixel.net` 类） | 服务器列表不再"ping 超时"，能直接进服 |

## 5. 失败分支

| 症状 | 原因 | 改法 |
|---|---|---|
| 远处箱子"闪烁出现" | 距离用了方块中心而非相机距离 | 统一用 `d,d2,d3` 的平方和；门限加 2 格迟滞 |
| 掉落物"跳变" | 上限排序每帧抖动 | 只在"超出上限"时按距离排序，且边界值加迟滞 |
| 粒子突然整批消失 | 上限用 `remove(0)` 移除了最近的 | 只移除距离 > 32 的最远者 |
| 云缓存不刷新 | key 漏了某个输入（颜色/纹理格/可见面） | 逐项打 key 到 `[cloud] rebuild=...`，跑 10 秒确认只在变化时重建 |
| 云 mesh 内存泄漏 | 每次重建 `glNewList` 但没 `glDeleteLists` | 重建前删旧 list |
| SRV 反而更慢 | 缓存没命中每个服务器 | 确认 key 是 host（小写）；失败缓存别当真缓存用 |

## 6. 回滚

每个子项一个开关；`-Dcb.hcfopt.*=false` 各自回到原逻辑。

## 7. 禁止

- 不要把 `BlockCheckCache` / `ParticleCollisions` 混进来（luka 实测粒子侧反而慢 15%，我们默认不做——见 `10` 文档说明）。
- 不要动 `EffectRenderer` 的渲染顺序。
- 不要为了距离裁剪去改 `TerrainRenderer` 的区块调度。
