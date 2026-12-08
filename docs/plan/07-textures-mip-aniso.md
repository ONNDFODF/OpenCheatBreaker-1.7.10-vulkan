# 07 · 方块图集的 mip / aniso 体检（4K 专用）

**目标**：4K + 视距 32 时，地形片元着色器最贵的是对图集的采样。先把"图集有没有 mip、aniso 开多大"这两件事量清楚，
再决定要不要调。**这一项可能只是"确认现状"，也可能是 5~15% 的白捡**。
**工时**：0.5d　**优先级**：中　**依赖**：`00`

---

## 1. 证据

| 事实 | 位置 |
|---|---|
| 纹理对象支持 mipmap 与过滤模式映射 | `vulkan/native/src/render/texture.cpp:13-16`（`MIN_FILTER`/`NEAREST`/`NEAREST_MIPMAP_LINEAR`/`LINEAR_MIPMAP_LINEAR`） |
| `mipmapped()` / `lastLevel()` / sampler 的 `mipmapMode`/`lod` 推导 | `texture.cpp:101-148` |
| mip 生成实现 | `vulkan/native/src/backend/mipmaps.cpp`（26KB，含 `vkCmdBlitImage` 链路） |
| 地形片元只做一次 `texture()`（非 greedy 时） | `vulkan/native/shaders/terrain_fast.frag:43` |
| 玩家设置里的 mipmap 等级 | `GameSettings` 的 `mipmapLevels`（1.7.10：Video Settings → Mipmap Levels） |
| 各向异性设置 | OptiFine 的 `ofAnisotropy` / `TextureManager` 的 `glTexParameterf(GL_TEXTURE_MAX_ANISOTROPY_EXT, ...)`（在本仓库搜 `MAX_ANISOTROPY`） |

---

## 2. 要做的三件事

### 2.1 现状核实（不改代码）
1. 进世界后打一条探针（可临时加在 `Texture.setParameter` 或 `mipmaps.cpp`）：
   `[tex] atlas minFilter=0x.... mipLevels=N aniso=X size=WxH`
2. 确认图集（`TextureMap.locationBlocksTexture`）拿到的是 `NEAREST` 还是 `*_MIPMAP_*`。
3. 确认 aniso 的值（1.7.10 默认 1；OptiFine 视频设置可开到 16）。

### 2.2 A/B 矩阵（4K，同一场景）
| 组合 | 期望 |
|---|---|
| mipmap=0, aniso=1 | 参考基线（远景纹理闪烁最重） |
| mipmap=4, aniso=1 | **通常最快 + 画质最好** |
| mipmap=4, aniso=4 | 画质更好，fill 更贵 |
| mipmap=4, aniso=16 | 最贵，4K 下不建议默认 |

记录每组的 `fps / zone: terrain / zone: cutout`。

### 2.3 若 mip 没生效 → 修（这才是本任务的代码部分）
可能的原因与修法：
- `GL_TEXTURE_MAX_LEVEL` 被设成 0 → 检查 `Texture.mipLevels`/`lastLevel()` 的上传逻辑；
- `glGenerateMipmap` 没被调用（1.7.10 用 `TextureUtil.generateMipmaps`）→ 确认走的是 native 的 `mipmaps.cpp` 路径；
- 图集尺寸非 2 的幂（CB 资源包可能造成）→ native 侧应能处理（Vulkan 允许 NPOT），但要确认 level 数正确。

---

## 3. 开关与默认

- 本项原则上**不改默认值**，只输出结论。
- 若确认"mip=4 比 mip=0 快 ≥5%"，把 `GameSettings.mipmapLevels` 的默认值从 4 提到 4（1.7.10 本来就是 4）并在启动日志提示。

## 4. 验收

- `docs/plan/bench.md` 里有 4 组 A/B 数字。
- 结论一句话：`图集 mip=N / aniso=X 是当前设置；对 4K 的 terrain zone 影响 ±Y%`。
- 若做了修复：远景方块边缘的闪烁明显减少（截图/录屏对比），帧耗时不升。

## 5. 失败分支

| 症状 | 原因 | 改法 |
|---|---|---|
| 加了 mip 后文字/物品栏变糊 | mip 影响到了 GUI 图集 | 只对 `locationBlocksTexture` 生效；GUI 图集保持 `NEAREST` |
| 出现黑边/接缝 | mip 采样越界到相邻 sprite | 图集需要 sprite padding 或 `GL_CLAMP` + 半像素 inset（native 已有 `UV_INSET`，见 `terrain_fast.vert:36`） |
| aniso 开了反而慢 | 4K + 远景时取样数暴涨 | 默认 1，交给玩家 |

## 6. 回滚

只读探针 + 设置项，删探针即回滚。

## 7. 禁止

- 不要为了 fps 把 mipmap 默认关掉（会换来远景闪烁和更差的缓存命中）。
- 不要动 `terrain_fast.frag` 的采样代码（`UV_INSET` 那套是修接缝用的）。
