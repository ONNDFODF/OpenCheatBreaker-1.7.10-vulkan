# 04 · 后处理"未启用就完全不建 pass"

**目标**：把客户端里所有满屏后处理逐个审计成 `isActive()` 早退；参数为 0 / 功能关闭时**一条命令都不发**（不是 shader 里乘 0）。
**工时**：1–2d　**优先级**：高（4K 下每一项都是 0.05–0.4ms）　**依赖**：`00`

---

## 1. 审计清单（已定位）

| 项 | 触发条件 / 入口 | 现在的问题 |
|---|---|---|
| **Motion blur**（Phosphor / Aggressive） | `EntityRenderer.java:1088` `if (this.theShaderGroup != null) theShaderGroup.loadShaderGroup(f)`；创建于 `:256`、`:289`、`:299` | 只要 shader group 存在就每帧跑后处理；`MotionBlurMod` 只在 `amount<=0` 时卸载（commit `fa416c8`），其它"等于没开"的状态没兜住 |
| **Container blur** | `com/cheatbreaker/client/mod/impl/ContainerBlurMod.java` | 需确认是否每帧建 pass / 只在容器打开时 |
| **FXAA** | `EntityRenderer.java:189` `fxaaShaders[10]` | 关闭时是否仍 bind/load |
| **Color saturation** | `com/cheatbreaker/client/mod/impl/ColorSaturationMod.java` | 参数 100%（默认）时是否仍跑一遍 |
| **Vignette / overlay / crosshair 特效** | `RenderUtils` / `GuiIngame` 相关 | 参数 0 时是否仍 draw |
| **DeepGlow** | `GlowHeldItemMod.java:173/212`、`LyricsHudMod.java:695` | 由 `12-glow.md` 处理，这里只登记 |
| **Enchant glint / glint distance** | `EnchantmentGlintMod.java` | 距离裁剪是否真的生效 |

---

## 2. 实现规则（三条）

1. **每个后处理必须有一个 `isActive()`**：`enabled && amount > EPS && inWorld`，且它的所有副作用（shader group、FBO、纹理）在
   `isActive()` 从 true 变 false 时**立刻释放**（照 `MotionBlurMod` 的 `reloadMotionBlurShader` 模式）。
2. **入口处早退**，不要靠 shader 参数：`if (!isActive()) return;`（不要写 `uniform mix=0`）。
3. **状态对偶**：卸载后必须保证原来 open 的东西关掉（`glDisable(GL_BLEND)`、矩阵栈平衡、`bindTexture(0)`），
   否则后续 pass 会被污染——用 `glPushAttrib/glPopAttrib` 自证。

---

## 3. 插入点

| 文件 | 动作 |
|---|---|
| `EntityRenderer.java:1088-1102` | 两个 shader group 的调用外层加 `if (mod.isActive())`；`!isActive()` 时确保 `theShaderGroup==null` 且已 `deleteShaderGroup()` |
| `MotionBlurMod.java` | `effectiveBlurType()`/`amount`/`applyInMenus` 统一收敛成一个 `isActive()`；`isActive()` 变 false 时调用 `reloadMotionBlurShader()` 卸载 |
| `ContainerBlurMod.java` | 同上；容器关闭时释放 FBO |
| `ColorSaturationMod.java` | 参数为默认值时 `isActive()=false` |
| `RenderUtils` 的 vignette/overlay 调用点 | 参数 0 时不发顶点 |

---

## 4. 验收

1. **归零实验**：把 4 个后处理类临时改成"`render()` 直接 return"（不改别的），跑 `base-full`，得到 `fps_zero`。
   然后打开真实现、但把每个都设成默认关闭状态，再跑一次 → **两者 fps 差 < 2%**，否则说明还有 pass 在偷偷跑。
2. **逐项 A/B**（4K，全屏，`RenderScale=100%`）：每项"关闭 / 开启（默认参数）"两轮，记录 `us/frame` 与 `zone`。
   把结果填进 `bench.md`，作为"玩家开这个东西要付多少"的公开数据。
3. **稳定性**：连续开关每一项 50 次（脚本里切换设置），无崩溃、无残影、无黑屏。

## 5. 失败分支

| 症状 | 原因 | 改法 |
|---|---|---|
| 关掉后画面残留上一帧残影 | FBO 没清 / 没释放，或 shader group 还在画 | `isActive()` 变 false 时 `deleteShaderGroup()` + 解除绑定 |
| 关掉后 HUD 变暗/发白 | 后处理混了颜色但没有恢复 `glColor`/blend | 退出时必须 `glColor4f(1,1,1,1)` + `glDisable(GL_BLEND)` |
| 开关瞬间掉帧（卡一帧） | 每次切换都重建 shader/FBO | 加"参数变化才重建"的缓存；切换走 `changed()` 判定 |
| 与 `01` 冲突 | RenderScale 生效时后处理的目标尺寸是主画面 | 后处理必须在 `renderScaleEnd()` 之后运行（它们在 `renderWorld` 之后，天然满足） |

## 6. 回滚

每项一个设置开关，默认保持现在的行为；只新增 `isActive()` 判定，不改渲染结果。

## 7. 禁止

- 不要在 shader 里加 `if (amount < 0.001) return;` 之类的分支代替早退。
- 不要动 `Shaders.isShadowPass` / 光影包路径。
- 不要把 `DeepGlow` 的改动混进本任务（属于 `12`）。
