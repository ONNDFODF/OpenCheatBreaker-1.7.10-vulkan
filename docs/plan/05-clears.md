# 05 · 全屏 clear 的去留（彩色清屏 + 手部前深度清屏）

**目标**：4K 下每帧有两次满屏 clear（帧首 color+depth、画手前 depth）。第二次可以 scissor，第一次的彩色部分在"天空必定覆盖全屏"时可以省。
**工时**：0.5d　**优先级**：低（3–8%）　**依赖**：`02`（天空顺序改了才能判断覆盖）

---

## 1. 证据

| 事实 | 位置 |
|---|---|
| 帧首 clear | `EntityRenderer.java:1250` `GLCompat.glClear(16640)` = `GL_COLOR_BUFFER_BIT \| GL_DEPTH_BUFFER_BIT` |
| 画手前 clear depth | `EntityRenderer.java:1547` `GLCompat.glClear(256)`（只清 depth） |
| native 对"没被消费的 depth clear"有专门处理与计数 | `render/renderer.cpp` `present()` 里的 `pendingClear`/`PC: run/dropped`；`Terrain::debug` 的 `PC:` 字段 |
| clear 的代价 | 4K：3.69M × (4B color + 4B depth) ≈ 30MB 写；depth-only ≈ 15MB |
| 天空覆盖判断 | `Config.isSkyEnabled()` + `Shaders.isShadowPass` + 维度（下界/末地都是全屏天空盒） |

---

## 2. 两项改动

### 2.1 跳过彩色清屏（条件严格）

```java
// EntityRenderer.java:1250
boolean skyCoversAll = Config.isSkyEnabled() && !Shaders.isShadowPass
        && (this.mc.theWorld.provider.dimensionId >= 0 || dimensionHasSkyBox);
GLCompat.glClear(skyCoversAll ? 256 /*DEPTH*/ : 16640);
```

判断依据：`renderSky` 在四种情况下都画满屏（主世界穹顶、下界雾墙、末地 6 面盒、有 `CustomSky` 时也是满屏）。
**保守起见默认关闭**，只在"主世界 + 天空开启"时生效；虚空/自定义维度退回原行为。

### 2.2 手部前深度清屏加 scissor

```java
// EntityRenderer.java:1547 之前
GLCompat.glEnable(3089);                      // GL_SCISSOR_TEST
GLCompat.glScissor(handX, handY, handW, handH); // 手在屏幕上的保守包围盒
GLCompat.glClear(256);
GLCompat.glDisable(3089);
```

手在 1.7.10 的屏幕位置/大小：由 `renderHand` 的投影决定，保守取**右下角 55% × 60%** 区域即可覆盖手和物品挥动
（用 `mc.displayWidth/Height` 换算，四舍五入到 16 的倍数）。若出现手被世界裁切（说明包围盒太小），按 §6 处理。

> 更彻底的做法是"手不依赖深度清屏"（把手画在单独的 depth range 里），但那是 `11-motion-blur.md` 的范围，本任务不做。

---

## 3. 开关与默认

- `-Dcb.clear.skipColor=false`（默认 **false**，先量再开）
- `-Dcb.clear.handScissor=true`（默认 true，风险低）

## 4. 验收

1. 视觉：主世界（看天/看地/看水平线）、下界、末地、虚空（`/tp` 到 y=0 以下）、下雨、`CustomSky` 资源包 —— 各截一张，`像素差 < 1/255`。
2. 性能：每项单独 A/B，4K 期望 **+2~4%**（彩色）/ **+1~3%**（手部 scissor）。两项合计 **+3~7%**。
3. `Terrain::debug` 的 `PC: run/dropped` 不应变成 `dropped > 0`（说明 depth clear 被丢了）。

## 5. 失败分支

| 症状 | 原因 | 改法 |
|---|---|---|
| 天空外出现上一帧残影 | 天空没覆盖全屏（视野被裁/维度判断错） | 关掉 `skipColor`；把判断收紧到"主世界 + `isSkyEnabled` + 非阴影 pass" |
| 手被世界一刀切 | scissor 太小 | 放大包围盒；或用 `glScissor(0,0,displayWidth, displayHeight/2+高)` 的整条下半屏 |
| 下界出现彩色残影 | 下界的"天空"是雾色 quad，覆盖依赖雾设置 | 下界/末地一律不清屏跳过，只对主世界生效 |
| `PC dropped` 增加 | 有 pass 在 clear 之前打开 | 确认 scissor disable 之后再进入 `renderHand`；必要时把 clear 移到最后一次 pass 关闭之后 |

## 6. 回滚

两个开关分别关闭即恢复原状（`glClear(16640)` + 无 scissor）。

## 7. 禁止

- 不要动 depth clear 的**必要性**（不清 depth 会让手被地形挡住，这是正确性问题）。
- 不要改 native 的 `pendingClear` 机制。
- 不要在 `01` 的缩放下做这项（尺寸不同，先完成 `01` 再回来量）。
