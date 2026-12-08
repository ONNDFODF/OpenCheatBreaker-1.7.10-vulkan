# 00 · 基准夹具（先做这个，其它全靠它）

**目标**：一条命令把"现在多少 fps、时间花在哪"变成可对比的数字，之后每项优化都拿它验收。
**工时**：0.5d　**优先级**：最高　**依赖**：无

---

## 1. 已经有的东西（不要重写）

native 侧已有一个完整 profiler，`core/prof.h` + `core/prof.cpp`：

```
frames=.. fps=.. | us/frame: idle=.. execute=.. submit=.. queuePresent=.. fenceWait=.. acquire=.. gpu=.. gpuGap=..
                 | zone: terrain=.. terrainCutout=.. translucent=.. meshes=.. immediate=.. copies=.. present=..
                 | part: SETUP_CULL=.. DRAW_WALK=.. DRAW_EMIT=.. N_DRAWN=.. N_RANGES=.. N_VERTS=..
```

- CPU 桶：`IDLE`（等游戏线程）、`EXECUTE`（解命令）、`SUBMIT`、`QUEUE_PRESENT`、`FENCE_WAIT`、`ACQUIRE`
- GPU：`GPU`（整帧 timestamp）、`GPU_GAP`、`SUBMIT_TO_DONE`
- GPU 分区：`ZONE`（terrain / cutout / translucent / meshes / immediate / copies / present，`vkCmdWriteTimestamp`）
- 地形内部分段：`PART`（`DRAW_WALK`/`DRAW_EMIT`/`DRAW_ALLOC`…）+ 计数（`N_DRAWN`/`N_RANGES`/`N_VERTS`）

**开关**：环境变量 `ASTATINE_PROFILE=1`，每 2 秒一行。
`prof::enabled` 关闭时每个 scope 只多一条分支，可以常开。

---

## 2. 要做的事

### 2.1 `tools/bench.ps1`（新增）

要求：
1. 接受参数：`-Width -Height -Seconds -ExtraJvmArgs -Label`。
2. 设置 `$env:ASTATINE_PROFILE="1"`，用 `gradlew runGame` 起游戏（`-Pcb.width/-Pcb.height/-Pcb.extraJvmArgs`），
   输出重定向到 `D:\vk-build\bench-<label>.log`。
3. 跑满 `-Seconds` 秒后 `Stop-Process` 掉 java，**不要**依赖手动关窗口。
4. 从日志里抓**最后 5 行** `frames=.. fps=..`，取中位数，追加一行到 `docs/plan/bench.csv`：
   `label,width,height,git_sha,fps,gpu_us,execute_us,submit_us,queuePresent_us,fenceWait_us,terrain_us,meshes_us,immediate_us`
5. 场景固定：单人 `run/mc/saves/New World`，出生点、`fov=70`、`renderDistance=32`、
   `ofClouds=2`（fancy）、`ofFog=0`、`limitFramerate=260`（不设 260 时游戏会把帧率锁到显示器刷新率上限）。
   把这几项写进脚本的一次性 `/options` 说明（或直接在日志里校验并报错退出）。

### 2.2 `docs/plan/bench.csv` + `docs/plan/bench.md`

`bench.md` 用固定表格呈现：分辨率 × 配置 → fps/gpu_us/各桶 us。所有后续文档的验收数字都填在这里。

### 2.3 三张基线（00 的交付物）

| 基线 | 命令 | 用途 |
|---|---|---|
| `base-full` | `bench.ps1 -Width 2560 -Height 1440 -Label base-full` | 全屏基线 |
| `base-small` | `bench.ps1 -Width 854 -Height 480 -Label base-small` | 小窗基线（CPU 侧） |
| `base-void` | 站到虚空/朝天看，同上两个分辨率 | 分离"地形 fill"与"固定成本" |

---

## 3. 判读规则（写进 bench.md 顶部，后面所有人照着读）

- `gpu ≈ us/frame` 且 `idle` 小 → **GPU 受限**，去砍像素（`01`/`02`/`03`/`04`/`05`）。
- `gpu << us/frame` 且 `execute`/`submit` 占大头 → **CPU/提交受限**，去砍 draw call / HUD（`06`/`09`）。
- `queuePresent` > 0.2ms → 才需要考虑 presenter；**默认不要换 DXGI**（上游实测 DXGI 上限 ~2900fps，纯 Vulkan swapchain ~5000fps）。
- `fenceWait` 大且 `gpu` 也大 → GPU 排队，先解决最大的那个 zone。
- 两个分辨率对比：某 zone 的 us 与像素数近似线性 → 该 zone 是 fill 类，`RenderScale` 对它有效；与像素无关 → 固定成本。

参考模型（用现有两个数据点拟合，实现者先用自己的机器重算）：
`t ≈ 0.016ms + 0.204ms/Mpx` → 854×480(0.41Mpx)=0.10ms(10k fps)，2560×1440(3.69Mpx)=0.77ms(1.3k fps)。
含义：**4K 时 CPU 还有约 85% 余量**，先别优化 CPU。

---

## 4. 验收

- `bench.ps1` 连续跑 3 次 `base-full`，fps 波动 < 5%（否则场景没固定，先修夹具）。
- `base-full` 与 `base-small` 的 fps 比 ≈ 像素比（±20%），说明确实是 fill 主导。
- `bench.md` 里有完整三行基线 + 判读结论一句话。

## 5. 失败分支

| 症状 | 原因 | 改法 |
|---|---|---|
| 日志里没有 `frames=` 行 | `ASTATINE_PROFILE` 没传进游戏进程 | 用 `$env:` 设，或 `-Pcb.extraJvmArgs` 不行（这是 native 环境变量，不是 JVM 参数） |
| fps 卡在 60/144 | `limitFramerate` 被 options.txt 覆盖 | 启动后在视频设置里设 260，或直接改 `run/mc/options.txt` |
| 每次跑 fps 差很多 | 视距/云/天气不同（README §4：退出时 `optionsof.txt` 会写 `ofRenderDistanceChunks:2`） | 脚本每次跑前重写这两个文件 |
| 抓不到 fps（进程提前退） | 世界没加载完就计时 | 等日志出现 `Starting integrated` 或 `[terrain] reloaded` 再开始计时 |

## 6. 回滚

只新增文件（`tools/bench.ps1`、`docs/plan/bench.*`），不改任何游戏代码 → 删文件即回滚。

## 7. 禁止

- 不要改 `core/prof.cpp` 的输出格式（后面所有人的解析脚本都依赖它）。
- 不要在 profiler 里加 `glFinish`/`vkQueueWaitIdle` 之类的同步。
- 不要把 bench 脚本塞进 gradle 任务链（会影响 `runGame` 的正常使用）。
