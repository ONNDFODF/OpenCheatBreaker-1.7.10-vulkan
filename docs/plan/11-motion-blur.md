# 11 · 动态模糊重写（V1/V2/V3 + float16 history + hand-only）

**目标**：把 CB 现有的 `MotionBlurMod`（`glAccum` 累加 + 整屏 shader group 后处理）换成 luka 的时间混合模型：
**权重随帧时间缩放**（任何 fps 观感一致）+ **float16 历史**（高 fps 不产生"永久残影"）+ **hand-only**（世界清晰、手糊）。
**工时**：4–6d　**优先级**：中　**依赖**：`01`（尺寸相关）、`04`（"未启用不建 pass"的模式复用）

参考实现：`D:\vk-build\luka-client\port-1.7.10\motionblur-ornithe\src\main\java\dev\motionblur\`
（`BlurRenderer` 27KB / `AlphaMath` / `HandBlur` / `MotionBlurConfig` / `Smoothing`）

---

## 1. 现状与问题（我们这边）

| 事实 | 位置 |
|---|---|
| 三种模式：`Accumulation`（`glAccum`）、`Aggressive`、`Phosphor`（shader group） | `com/cheatbreaker/client/mod/impl/MotionBlurMod.java` |
| `Accumulation` 在我们后端是模拟实现 → 每帧整屏拷贝，最贵 | `GLCompat.glAccum` |
| `amount<=0` 时会卸载 shader group（唯一正确的卸载路径） | 提交 `fa416c8` 的注释 |
| shader group 每帧一次满屏后处理 | `EntityRenderer.java:1088-1102` |

要抄的三件事：
1. `history = history * keep + frame * (1 - keep)`，`keep = weight^(dt * referenceFps)`，`referenceFps=240`；
2. 历史纹理必须是 **float16**（否则几百 fps 下单帧权重 < 1/255，8bit 历史不更新 = 永久残影）；
3. `hand-only`：手画进单独一层（窗口尺寸），只有手糊。

---

## 2. 新增文件（照 luka 结构，去掉 Fabric 依赖）

| 新文件 | 作用 | 来源 |
|---|---|---|
| `com/cheatbreaker/client/render/motionblur/AlphaMath.java` | 纯数学：`frameWeight(level, mode)` / `retention(weight, dt, refFps)` | 直接移植 |
| `.../BlurRenderer.java` | 历史纹理 + FBO + 两/三趟混合 | 移植，把 `GL11/GL30` 换成 `GLCompat` |
| `.../HandBlur.java` | hand-only 层 | 移植 |
| `.../MotionBlurSettings.java` | 运行时设置（level/mode/handOnly/smooth*） | 移植 |
| 改造 `MotionBlurMod.java` | 保留 CB 的设置项与 UI，实现体换成上面三个 | 改 |

关键常量（照抄）：
- `DEFAULT_REFERENCE_FPS = 240`，范围 60–1000
- `V1: w = 0.69 + 0.03*level`；`V2: w = level/10`（≤0.99）；`V3: w = 0.95*level/10`（≤0.675）
- `MAX_DT = 0.25`、`MIN_DT = 0.0001`、`MAX_EFFECTIVE_ALPHA = 0.999`

---

## 3. 插入点

| 文件:行 | 锚点 | 动作 |
|---|---|---|
| `EntityRenderer.java:1547` 之后（手画完、`renderWorld` 内末尾） | `this.renderHand(f, i)` 之后 | **世界混合**：`BlurRenderer.endFrame()`（读主画面 → 混合 → 写回） |
| `EntityRenderer.java:733` | `renderHand(float, int, boolean, boolean, boolean)` 开头/结尾 | `HandBlur.beginHand(w,h)` / `HandBlur.endHand()` |
| `EntityRenderer.java:1088-1102` | shader group 调用 | 移除旧的 motion blur shader group 路径（不删 FXAA 的） |
| `ItemRenderer` 的挥臂插值 | `renderItemInFirstPerson` 里 `renderSway/swingProgress` | `smoothSwings`：把挥臂进度插值到渲染时刻 |
| `EntityRenderer` 的 FOV 计算 | `updateFovModifierHand` | `smoothFov` |
| 手部摇摆 | `renderHand` 里的 sway 计算 | `smoothHandSway` |

**顺序要求**：`BlurRenderer.endFrame()` 必须在 `renderScaleEnd()`（`01`）之后、HUD 之前 —— 即在 `renderWorld` 的最后、`renderHand` 之后。

---

## 4. 实现要点（容易错的地方）

1. **float16 可用性**：`Native.framebufferCreateFloat(w,h)` 已存在（`Native.java:61`）；
   GL 侧可用 `GL_RGBA16F` 附件（`texture.cpp` 支持 `rgba16f`）。**启动时探测一次**，失败则退回 8bit + 仅 V2（与 luka 相同）。
2. **混合语义**：`history` 是**线性光**（luka 用 `pow(c, 2.2)` 进出），否则高光会偏；若不想做 gamma，至少保证 V2 的正确性。
3. **不透明覆盖**：混合时 `glDisable(GL_BLEND)` + 全屏 quad 覆盖整帧（不要用 `SRC_ALPHA`，否则会漏底）。
4. **静止短路**：`dt` 很小或相机/手完全没动 → `keep≈0`，仍要判断"这一帧有没有必要混合"（比较相机矩阵/挥臂进度），否则静止时也在做满屏 pass。
5. **`fixedDt`**：留一个"固定 dt"入口（`BlurRenderer.fixedDt`），供将来任何离线渲染使用。
   **注意：SubFrame 已决定不做**（见 `13-subframe-DROPPED.md`），所以这里**只需要留 hook，不需要实现导出路径**。
6. **`hand-only` 与非 hand-only 的互斥**：hand-only 时世界不混合，只把 hand 层混合后叠回；此时**不做世界满屏 pass**。

---

## 5. 开关与默认

| 开关 | 默认 |
|---|---|
| `Motion Blur` 主开关（CB 设置） | 关 |
| `Level 1..10` | 5 |
| `Mode: phosphor / blend / capped` | capped（V3） |
| `Hand only` | 关 |
| `Frame skip 1..10` | 1 |
| `Reference FPS`（只在 config 文件里） | 240 |
| `Smooth swings / FOV / hand sway` | 与 luka 一致（开） |

## 6. 验收

1. **帧率无关性**：同一 `level` 下，240fps 与 1000fps 两档的"残影半衰时长"差 < 5%（打印 `[blur] dt=.. keep=.. half_life=..`）。
2. **无永久残影**：1000fps 下转头后 0.3 秒内画面回到干净（8bit 路径会出现"糊住不动"，float16 路径不会）。
3. **静止零成本**：站着不动时 `[blur] skip=1`，`zone` 不增加。
4. **hand-only**：世界清晰、只有手/物品有拖影；与 `01` 的 RenderScale 同时开启不冲突（手层是窗口尺寸）。
5. **性能**：4K 下开启 V3 时 fps 下降 **< 8%**（旧实现 `Accumulation` 通常 >25%）。

## 7. 失败分支

| 症状 | 原因 | 改法 |
|---|---|---|
| 永久残影 | 走了 8bit 路径 | 强制 float16；不可用就降级成"仅 V2 + 每 4 帧清一次历史" |
| 高光发灰 | 没做 sRGB→linear→sRGB | 按 luka 的 `pow(2.2)` 处理 |
| 手层有黑边 | hand 层 clear 到黑而不是透明 | `glClearColor(0,0,0,0)` + 预乘 alpha 语义统一 |
| 与 RenderScale 打架 | 混合时读的是缩放后的 target | 确保 `renderScaleEnd()` 先执行（插入点在 `renderHand` 之后是天然正确的） |
| 挥臂/手抖在 2000fps 下仍不顺 | `smooth*` 没接（只是视图旋转插值） | 三处插值逐个接上；用 2000fps 录像逐帧看 |
| shader 编译失败（GLSL 120 → SPIR-V） | 用了不支持的写法 | 只用 `texture2D`/`gl_FragColor`；复杂算子先做最小可编译版本 |

## 8. 回滚

`Motion Blur` 主开关关闭 → `isActive()=false` → 不建 pass、不建 FBO（`04` 的模式），帧耗时回到基线。
需要彻底回退时，保留旧 `MotionBlurMod` 的 `Accumulation` 分支在开关后面（默认不选）。

## 9. 禁止

- 不要用 `glAccum` 实现任何模式（我们的后端的模拟实现每帧整屏拷贝）。
- 不要在 `renderWorld` 之内、`renderScaleEnd()` 之前做混合。
- 不要让 hand-only 与 `01` 的缩放互相跳过（luka 是"整帧放弃缩放"，我们不需要——手层本来就在缩放之外）。
