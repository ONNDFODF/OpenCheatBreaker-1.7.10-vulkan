# 02 · 云后置（天空后置已证伪）

> **2026-12-07 更正：天空不能后置。** 1.7.10 的 `renderSky` 不是无限远的 skybox，而是**半径约 100 格的穹顶**
> （`RenderGlobal.renderSky` 里 `startDrawing(6)` 的三角扇，顶点在相机 ±100 附近）。
> 它开着深度测试、关着深度写。挪到地形之后时，凡是**比 100 格更远**的地形像素都会被这个穹顶盖掉
> —— 视距 32 时那几乎是整条地平线。所以天空必须留在帧首（先画、后被地形覆盖）。
> 想让天空后置，得先把穹顶换成"投影到远裁剪面的整屏 quad"（另一个实现，不是调顺序）。
>
> **已实施的只有云**：云是 y=128 以上的真实 3D 四边形，后置后靠深度测试正确剔除，收益 3~8%。

**目标**：云从"地形之前满屏画一遍再被盖掉"改成"地形之后画，被地形挡住的像素由深度测试拒掉"。
**工时**：0.5d　**优先级**：中　**依赖**：`00`

---

## 1. 证据

| 事实 | 位置 |
|---|---|
| 清屏（color+depth） | `EntityRenderer.java` `GLCompat.glClear(16640)` |
| 天空先画（**保持不动**，原因见文首） | `EntityRenderer.renderWorld` 里 `renderGlobal.renderSky(f)` |
| 云原来在 `prepareterrain` 之前 | 同上，`if (renderViewEntity.posY < 128.0) this.renderCloudsCheck(...)` |
| 不透明地形 | 同上，`renderGlobal.sortAndRender(renderViewEntity, 0, f)` |
| 云是真实 3D 几何、开深度测试 | `RenderGlobal.renderCloudsFancy`（没有 `glDisable(GL_DEPTH_TEST)`） |
| 另一个云入口（云上/云下）本来就在地形之后 | `EntityRenderer` 的 `aboveClouds` 段 |

结论：只挪云即可，天空留在原地。

---

## 2. 目标顺序

```
清屏 → 不透明地形(layer0) → 剪裁地形(layer1) → 天空 → 云 → 半透明地形(水/pass1) → 实体 → 方块破坏进度 → 粒子 → 天气 → 手 → HUD
```

硬约束：
- 天空/云**必须在半透明水之前**（水要和天空混合）；
- 天空**必须在实体之前**（实体不受影响，但不该被天空盖住）；
- `Config.isSkyEnabled()/isSunMoonEnabled()/isStarsEnabled()` 的判断原样保留；CB 的 `CustomSky.renderSky` 跟着一起挪。

---

## 3. 插入点

| 文件:行 | 动作 |
|---|---|
| `EntityRenderer.java:1272` | 删除这一段的天空调用（保留 `setupFog(-1, f)` 之外的东西不动） |
| `EntityRenderer.java:1324` | 删除 `renderCloudsCheck` 这一处 |
| `EntityRenderer.java:1339` 之后 | 插入：`setupFog(-1, f)`（关雾画天空）→ `renderGlobal.renderSky(f)` → `setupFog(1, f)`/`setupFog(0, f)` 恢复 → `if (posY < 128) renderCloudsCheck(...)` |

注意 `renderCloudsCheck` 内部自己会 `setupFog(0, f)` + `glEnable(GL_FOG)` + `glPushMatrix/Pop`，所以云之前不需要额外设置；
但**天空之前必须 `setupFog(-1, f)`**（原本在 1272 之前就是这句），天空之后再按地形需要 `setupFog(1, f)`。

---

## 4. 实现形状（伪代码，直接写进 renderWorld）

```java
renderGlobal.sortAndRender(renderViewEntity, 0, f);   // 原 1339，不动

// —— 新增：天空与云在地形之后 —— 
if ((Config.isSkyEnabled() || Config.isSunMoonEnabled() || Config.isStarsEnabled()) && !Shaders.isShadowPass) {
    this.setupFog(-1, f);
    GLCompat.glEnable(2912);          // 与原来 1272 之前的上下文一致；若原本没这句就不要加
    renderGlobal.renderSky(f);
}
if (renderViewEntity.posY < 128.0) this.renderCloudsCheck(renderGlobal, f);

this.setupFog(1, f);                 // 恢复地形的雾设置（原 1276 附近那两句）
GLCompat.glEnable(2912);
```

`EntityRenderer.java:1276-1280` 那两句 `glEnable(2912); setupFog(1, f);` 原本在天空之后、地形之前，
挪动后要保证**地形仍然拿到同样的雾状态**：把这段跟着地形调用一起留下来即可。

---

## 5. 开关与默认

- `-Dcb.skyLast=true`（默认 true）；false 时走原来的顺序。
- 建议顺手加 `[order] sky=after-terrain clouds=after-terrain` 一条一次性日志，方便确认生效。

---

## 6. 验收

1. **画质**：同机位截图（主世界白天/黄昏、下界、末地、站在水边、抬头看天、站在云上、下雨）A/B 对比，`像素差 < 2/255`。
   重点关注：日月位置、星的密度、云边缘、水与天空交界、虚空暗角。
2. **性能**（4K）：`base-full` 对比，预期 **+7~18%**；`zone: immediate`（天空/云属于即时几何）应明显下降。
3. **回归**：`CustomSky` 资源包（`run/mc/resourcepacks` 里放一个带 custom sky 的包）仍然正常；`ofClouds=0`（关云）时不出现黑块。

## 7. 失败分支

| 症状 | 原因 | 改法 |
|---|---|---|
| 天空盖住地形 | 天空没被深度测试拒掉（深度被 `glDepthMask(true)` 污染或 test 被关） | 确认 `renderSky` 内部仍是 `glDepthMask(false)`；确认地形画完没有 `glClear(GL_DEPTH_BUFFER_BIT)` |
| 水下面变黑 | 天空挪到了水之后 | 顺序必须是"天空 → 水" |
| 云出现在地面之下 | 云的深度测试被关 | `renderCloudsFancy` 里不得 `glDisable(GL_DEPTH_TEST)`（现在没有，别加） |
| 虚空里出现残影 | 暗角 quad 现在盖在已画好的地形上 | 暗角 quad 保持在地形之后、天空之前的位置关系；若冲突，把它留在原位置单独挪 |
| fps 反而下降 | 天空被拒的像素少（视野全天空）而多了一次状态切换 | 该项对"抬头看天"场景无收益是正常的；门槛按"看地平线"场景算 |

## 8. 回滚

`-Dcb.skyLast=false` 即回到原顺序（把两段调用包在 if/else 里）。

## 9. 禁止

- 不要改 `RenderGlobal.renderSky` / `renderCloudsFancy` 的内部实现（那是 `09` 的云 mesh 缓存）。
- 不要动 `aboveClouds`（`:1528`）那处。
- 不要为了省像素去改云的绘制距离/密度（那是设置项，属于玩家选择）。
