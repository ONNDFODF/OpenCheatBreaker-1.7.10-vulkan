# 08 · BakePlus（4 个方块实体渲染器换成静态几何）

**目标**：把最贵的 4 个 `TileEntitySpecialRenderer` 换成"一次算好的静态几何 + 距离门限"，省掉每帧的矩阵栈/光照开关/模型动画/多次纹理切换。
**工时**：1–2d　**优先级**：高（便宜且收益确定）　**依赖**：`00`

参考实现：`D:\vk-build\luka-client\port-1.7.10\bakeplus-ornithe\src\main\java\dev\bakeplus\mixin\*.java`
（已经是 1.7.10 的类名，我们直接改写而不是 mixin）

---

## 1. 插入点（4 个类 + 1 个配置）

| 类 | 路径 | 方法 |
|---|---|---|
| 信标 | `src/main/java/net/minecraft/client/renderer/tileentity/TileEntityBeaconRenderer.java` | `renderTileEntityAt(TileEntityBeacon, double, double, double, float)` |
| 附魔台 | `src/main/java/net/minecraft/client/renderer/entity/RenderEnchantmentTable.java` | `renderTileEntityAt(TileEntityEnchantmentTable, double, double, double, float)` |
| 末地门 | `src/main/java/net/minecraft/client/renderer/tileentity/RenderEndPortal.java` | `renderTileEntityAt(TileEntityEndPortal, double, double, double, float)` |
| 刷怪笼 | `src/main/java/net/minecraft/client/renderer/tileentity/TileEntityMobSpawnerRenderer.java` | `renderTileEntityAt(TileEntityMobSpawner, double, double, double, float)` |
| 配置 | 新增 `com/cheatbreaker/client/mod/impl/BakePlusMod.java`（照现有 `AbstractMod` 抄，4 个布尔 + 2 个距离滑块） | — |

> 每个方法体开头 `if (!BakePlusConfig.staticXxx) return;` 然后**整段替换**为静态版本 + `return;`，不要保留原逻辑。

---

## 2. 四个渲染器的做法与数值（照抄 luka 的 1.7.10 版）

### 2.1 信标（`TileEntityBeaconRenderer`）
- 原实现：4 段旋转的双层光束纹理 + 每帧 `pushMatrix/rotate/blend/texte`。
- 新实现：两组互相垂直的四边形（"十字"），alpha 0.72，`blendFunc(GL_SRC_ALPHA, GL_ONE)`，`depthMask(false)`。
- 关键数值：截面 `0.30 ~ 0.70`（相对方块），高度 `256`，`v = height * 0.5`。
- 距离门限：`beaconDistance`（默认 48）外**直接 return**（连 `shouldBeamRender()` 都不查）。
- 纹理：`textures/entity/beacon_beam.png`。

### 2.2 附魔台（`RenderEnchantmentTable`）
- 原实现：`ModelBook` + 浮空/旋转/翻页动画（每帧算 sin、每帧 3 次矩阵变换）。
- 新实现：固定姿态一本书，`translate(+0.5, +0.75, +0.5)`、`rotate(80°, Z)`、`scale 0.0625`，`ModelBook.render(null, 0, 0.15, 0.85, 1, 0, 0.0625F)`。
- 纹理：`textures/entity/enchanting_table_book.png`；`glEnable(GL_CULL_FACE)`。
- 距离门限：可选（luka 没加；建议加 `enchantDistance` 默认 32）。

### 2.3 末地门（`RenderEndPortal`）
- 原实现：多层 `end_sky` + `end_portal` 叠加（每层一次 tessellator）。
- 新实现：2 个 quad —— 底层 `end_sky` 不透明（`blendFunc(770,771)`、`depthMask(true)`），上层 `end_portal` additive（`blendFunc(770,1)`、`depthMask(false)`）。
- 关键数值：底层 `y+0.75`、颜色 `(0.055, 0.075, 0.09, 1.0)`；上层 `y+0.751`、颜色 `(0.08, 0.28, 0.32, 0.72)`。

### 2.4 刷怪笼（`TileEntityMobSpawnerRenderer`）
- 原实现：每帧 `pushMatrix` + 旋转 + 渲染内部 mob 模型（最贵的那个：一个完整实体模型）。
- 新实现：笼子（父类 `TileEntityRenderer` 的静态模型）照常；**内部 mob 只在 `spawnerMobDistance`（默认 16）内画**，超出直接跳过。
- 保守做法：先只做距离门限，不动笼子本身。

---

## 3. 配置结构（照 luka 的 `BakePlusConfig`）

```java
public final class BakePlusConfig {
    public static boolean staticEndPortals = true;
    public static boolean staticBeacons = true;
    public static boolean staticEnchantingTables = true;
    public static boolean staticMobSpawners = true;
    public static volatile double beaconDistance = 48.0;
    public static volatile double spawnerMobDistance = 16.0;
    public static volatile double enchantDistance = 32.0;

    /** 跟随"方块实体距离"设置（64 = 不限制）；scale = d/64。 */
    public static void followTileDistance(int blockEntityDistance) { ... }
}
```

所有 `renderTileEntityAt` 里用 `try { ... } finally { 恢复 GL 状态 }`；**任何异常都退回原实现并只报一次**（照 `BakePlus.report`）。

---

## 4. 验收

1. **基准场景**：`/setblock` 脚本铺 30 个信标 + 100 个附魔台 + 10 个末地门 + 20 个刷怪笼（写在 `tools/scene-bakeplus.txt`）。
2. **性能**：`mcProfiler` 的 `tileentity` 段与 `[perf]`/`ASTATINE_PROFILE` 的 `zone: meshes`：
   - 场景内 fps **+20~60%**（取决于原实现占比）
   - `zone: meshes` 下降 >50%
3. **画质**：四类方块各自截图对比。允许的差异：信标光束少一层纹理旋转、附魔台的书不浮动、末地门层次少一层。
   **不允许**：位置错、穿模、漏光、alpha 反了。
4. **异常安全**：故意让某个 renderer 抛异常（临时改），确认只报一次并且画面退回原样。

## 5. 失败分支

| 症状 | 原因 | 改法 |
|---|---|---|
| 信标光束消失 | `shouldBeamRender()` 的返回值被忽略 | 保留该判断，但放在距离判断之后 |
| 末地门黑块/白块 | additive 层 `depthMask` 顺序错 | 先不透明底、再 `depthMask(false)` additive |
| 附魔台的书位置偏 | 1.7.10 的 `ModelBook` 原点与 1.8 不同 | 以原实现的 `translate/rotate` 序列为准，只把动画项去掉 |
| 刷怪笼内部 mob 不出现 | 距离用的是世界坐标而不是相机相对坐标 | 用传进来的 `d,d2,d3`（相机相对）算距离 |
| 状态泄漏（后续实体变黑） | `finally` 里没恢复 blend/lighting/depthMask | 每个方法必须成对 restore，参照原实现的收尾 |

## 6. 回滚

`BakePlusMod` 的 4 个布尔关掉 → 方法第一行 `return` 走原实现；删 `BakePlusMod` 即完全回滚。

## 7. 禁止

- 不要改 `TileEntityRendererDispatcher` 的分发逻辑（那是 `09` 的距离裁剪）。
- 不要为了省事把 `ModelBook` 换成精灵图。
- 不要给这些 renderer 加缓存纹理/display list（`09` 的云缓存才是那个思路，这里保持简单）。
