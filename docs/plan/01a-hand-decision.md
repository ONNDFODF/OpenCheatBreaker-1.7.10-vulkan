# 01a · RenderScale 与第一人称手（决策记录）

**问题**：RenderScale 会不会影响玩家第一人称手的样子？
**结论**：**取决于 `renderScaleEnd()` 插在哪一行。**
- 包整个 `renderWorld`（luka 的 1.7.10 做法）→ **手会被缩放着色再放大**（软边/锯齿）；
- 在画手之前结束（本项目的做法，`01`）→ **手原生分辨率，像素与现在完全一致**。

---

## 1. 证据

| 事实 | 位置 |
|---|---|
| luka 的 mixin 在 `updateCameraAndRender` 里包 `renderWorld(FJ)V` 整个调用 | `port-1.7.10/cbui-ornithe/.../mixin/RenderScaleEntityRendererMixin.java` |
| 1.7.10 的 `renderHand` 在 `renderWorld` 内部 | 我们：`EntityRenderer.java:1551`（`renderWorld` 的循环里） |
| luka 自己也知道这层耦合：hand-only 模糊开着时**整帧放弃缩放** | `RenderScale.skipThisFrame()` → `handBlurOn()` |
| 手之前本来就会清深度 | `EntityRenderer.java:1547` `glClear(256)` |
| 投影矩阵不随目标尺寸变，手的屏幕位置/大小不变 | `renderHand` 只改 modelview + 自己的投影 |

---

## 2. 两种做法的观感差异

| 缩放 | 手被缩放（luka 式） | 手原生（本项目） |
|---|---|---|
| 100% | 无差别 | 无差别 |
| 85% | 极轻微软边 | 无差别 |
| 75% | 剑刃/瓶身高光边缘发软 | 无差别 |
| 66% | 明显软边；`nearest` 下变锯齿 | 无差别（世界软、手清晰） |
| 50% | 手像低分辨率贴图；附魔 glint 糊成一片 | 手清晰，观感像"景深" |

附带影响：
- **附魔光效（glint）** 是最先崩的（高频细条纹）；
- **半透明物品**（药水）边缘会二次采样；
- **HUD/准星/物品栏完全不受影响**（都在 `renderWorld` 之后）。

---

## 3. 本项目的决定

1. `renderScaleEnd()` 固定插在 `EntityRenderer.java:1538`（`RenderGlobalFloatEvent` 之后、`endStartSection("hand")` 之前）。
2. 因此 **`hand-only` 动态模糊与 RenderScale 不冲突**，不需要像 luka 那样整帧放弃缩放。
3. 提供开关 `-Dcb.renderScale.hand=true`（默认 **true** = 手原生）：
   关掉时手跟着缩放（= luka 行为），给"想要统一低分辨率观感"的人。

---

## 4. 需要一起交代的副作用

| 项 | 说明 | 处理 |
|---|---|---|
| 3D ESP / nametag / 描边 | 在 `RenderGlobalFloatEvent` 里，位于缩放区内 → 0.66 下框体会糊 | 接受；或把结束点提前到天气之前（代价：3D 框不再被深度正确遮挡） |
| 手 vs 世界锐度差 | 手清晰、世界软 = 轻微景深 | 开关 `-Dcb.renderScale.hand=false` 可统一 |
| `cameraZoom` / Forge 手部分支 | 不走 `renderHand` | 结束点在分支之前，天然覆盖 |
| ShaderPack / SubFrame 回放 | native 已自动短路 | 无需处理 |
| F2 截图 | 截的是主画面 | 仍是全尺寸 |

---

## 5. 验收（这一项的专属判据）

1. 固定站位、手持附魔钻石剑、静止、4K：
   `RenderScale=100%` vs `75% / 66% / 50%`（手原生）→ **手的像素区域完全一致**（逐像素 diff = 0）。
2. 同上但 `-Dcb.renderScale.hand=false` → 能明显看到手变软（证明"手确实会受影响"这条路存在，作为对照）。
3. `ASTATINE_PROFILE`：`zone: meshes`/`immediate` 里手部那部分的 us **不随缩放变化**。
