# 03 · solid 层关掉 alpha test → 打开 early-Z

**目标**：不透明地形（`LAYER_SOLID`）明明不需要 alpha test，却因为世界渲染全程 `glEnable(GL_ALPHA_TEST)`，
被 native 编译成带 `discard` 的片元着色器变体 → 失去 `early_fragment_tests` → 先着色再深度测试 → overdraw 一个都省不掉。
**工时**：0.5d　**优先级**：高　**依赖**：`00`

---

## 1. 证据

| 事实 | 位置 |
|---|---|
| 世界渲染一开始就开 alpha test | `EntityRenderer.java:1211-1212` `glEnable(3008); glAlphaFunc(516, 0.1F)` |
| 地形绘制入口（一次画两层） | `RenderGlobal.java` `sortAndRender` 的 `layer == 0` 分支：`TerrainRenderer.drawOpaqueLayers()` |
| 该入口展开为两次 native draw | `src/vulkan/java/yt/ren/astatine/terrain/TerrainRenderer.java` `drawOpaqueLayers()` |
| native 用 GL 状态推 pipeline key，`NO_DISCARD` 位 = `!state.alphaTest` | `vulkan/native/src/render/pipeline_key.h:24`、`render/pipelines.cpp:443`（`terrainFastFragment(noDiscard, greedy)`） |
| `NO_DISCARD` 变体才带 `layout(early_fragment_tests) in;` | `vulkan/native/shaders/terrain_fast.frag:22-24` |
| solid 层只收"整方块、不透明"的几何 | `src/vulkan/java/yt/ren/astatine/terrain/SectionCapture.java` `target()`：`isOpaqueCube() && renderType==0 → LAYER_SOLID` |

结论成立：solid 层没有任何依赖 alpha test 的几何，切掉它只换来 early-Z。

---

## 2. 插入点

| 文件:行 | 锚点 | 动作 |
|---|---|---|
| `src/main/java/net/minecraft/client/renderer/RenderGlobal.java` | `sortAndRender` 里 `if (layer == 0) return TerrainRenderer.drawOpaqueLayers();` | 拆成两次 draw，中间切 alpha test |
| `src/vulkan/java/yt/ren/astatine/compat/GLCompat.java` | 若没有 `isEnabled(int)` 访问器 | 新增 `public static boolean isEnabled(int cap)`，读 `RenderState` 的 capability 位（见下） |
| `src/vulkan/java/yt/ren/astatine/terrain/TerrainRenderer.java` | `drawOpaqueLayers()` | 新增 `drawSolid()` / `drawCutout()` 两个方法（或加参数） |

---

## 3. 实现形状

```java
// RenderGlobal.sortAndRender，layer == 0 分支
if (layer == 0) {
    boolean alphaTest = yt.ren.astatine.compat.GLCompat.isEnabled(3008); // GL_ALPHA_TEST
    int drawn;
    if (alphaTest && EARLY_Z) {
        yt.ren.astatine.compat.GLCompat.glDisable(3008);
        drawn = Native.terrainDraw(TerrainRenderer.LAYER_SOLID);
        yt.ren.astatine.compat.GLCompat.glEnable(3008);
        drawn += Native.terrainDraw(TerrainRenderer.LAYER_CUTOUT);
    } else {
        drawn = TerrainRenderer.drawOpaqueLayers();
    }
    return drawn;
}
```

**访问器已存在**：`GLCompat.glIsEnabled(int capability)`（`GLCompat.java:45` → `GL.isEnabled(...)`），
直接 `GLCompat.glIsEnabled(3008)` 读 `GL_ALPHA_TEST` 当前状态，不需要新增任何 API。
（不要用 `glGetInteger`：alpha test 不是整数状态。）

> 先做 5 分钟可行性检查：在 `sortAndRender` 里打一行 `[terrain] alphaTest=?` 确认进世界时确实是 `true`。
> 若已经被关掉，本任务直接作废（收益已存在）。

---

## 4. 开关与默认

- `-Dcb.terrain.earlyz=true`（默认 true）；false 时走原来的单次调用。
- 只在 solid 层切；**cutout 层必须保持 alpha test 开**（树叶/玻璃靠它）。

---

## 5. 验收

1. **性能**（4K，站地面看建筑群/树林）：
   - `zone: terrain` 下降 **10~25%**；总 fps **+8~20%**。
   - 对比 `-Dcb.terrain.earlyz=false` 与 `true` 两轮，同一场景。
2. **画质**：截图 A/B `像素差 = 0`（理论上前所未有的像素应该完全一样；只要资源包里不透明方块贴图没有半透明像素）。
   若出现"某些方块的缝/边缘变了"，说明该资源包的不透明方块贴图带 alpha——记录并按 §7 处理。
3. **回归**：树叶、玻璃、藤蔓、火把、铁轨、草（cutout 层）完全正常。

## 6. 失败分支

| 症状 | 原因 | 改法 |
|---|---|---|
| 没有收益 | overdraw 本来就低（视野开阔、前方无遮挡）或 GPU 未受 fill 限制 | 换"密集建筑/树林"场景再测；若稳定 < 3% 就默认关并记录 |
| 树叶/玻璃出现空洞 | cutout 层也被关了 alpha test | 只关 solid 层；`draw(1)` 之前必须 `glEnable(3008)` |
| native 侧 pipeline 没变化 | `key::NO_DISCARD` 不来自 `alphaTest` | 读 `render/pipelines.cpp:443` + `render/state.*` 的 `computePipelineState()`，确认 `alphaTest` 参与 key；不参与则本任务作废并记录 |
| 部分资源包边缘变化 | 不透明方块贴图带 alpha 像素 | 保持开关默认 false，让玩家手动开；文档记录这个副作用 |

## 7. 回滚

`-Dcb.terrain.earlyz=false`，或直接 `git checkout -- RenderGlobal.java`。

## 8. 禁止

- 不要关掉 cutout 层的 alpha test（会破叶子/玻璃）。
- 不要为此改 `SectionCapture` 的层划分。
- 不要给 `terrain_fast.frag` 加任何分支来做"软 alpha"。
