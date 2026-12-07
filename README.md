<p align="center">
  <img src="docs/logo.png" alt="CheatBreaker" width="160">
</p>

<h1 align="center">OpenCheatBreaker 1.7.10 — Vulkan backend</h1>

This branch replaces Minecraft 1.7.10's OpenGL renderer with a native Vulkan renderer
(ported from [luka-vulkan](https://github.com/)) while keeping the CheatBreaker client,
its mods and its UI intact.

---

## 1. Architecture

```
                        ┌──────────────────────────────────────────┐
  Java (Minecraft)      │  RenderGlobal.sortAndRender              │
                        │    → TerrainRenderer.setup/schedule/upload│
                        │    → SectionCapture (runs RenderBlocks)  │
                        └───────────────┬──────────────────────────┘
                                        │ JNI (Native.java)
                        ┌───────────────▼──────────────────────────┐
  native C++            │  Terrain: storage, culling, sorting,     │
  (vulkan/native)       │  meshing, vkCmdDraw*Indirect             │
                        └───────────────┬──────────────────────────┘
                                        │
                        ┌───────────────▼──────────────────────────┐
  everything else       │  GLCompat → GL (command stream) → native │
  (GUI, entities, HUD)  │  fixed-function pipeline emulation       │
                        └──────────────────────────────────────────┘
```

**Windowing**: LWJGL2's `Display`/`Mouse`/`Keyboard` are replaced by
[pylon](https://maven.cloverclient.com) (`pl.tomgirl:pylon`), a complete LWJGL2 API
reimplementation on LWJGL3 + SDL3. `Start.java` installs a `GpuSurface`
(`yt.ren.astatine.window.VulkanSurface`) that creates an SDL3 window with
`SDL_PROP_WINDOW_CREATE_VULKAN_BOOLEAN` and hands its `HWND` to the native side.

**GL emulation**: every `gl*` call site in the game sources was rewritten to `GLCompat.*`
(~4000 sites). `GLCompat` encodes the fixed-function state machine into a native ring
buffer (`Native.streamAddress()`), which the native renderer decodes each frame.

**Terrain does not use any of that.** Block geometry is captured by running the game's own
`RenderBlocks` into a `Tessellator` (`SectionCapture`), handed to the native mesher via
`Native.terrainBuildCaptured`, and drawn by native code with its own frustum culling,
software-raster occlusion culling, indirect draws and translucent sorting.

---

## 2. Building

### Java

Requires JDK 25 (toolchain) and JDK 21 (to launch the wrapper). The game's natives and
assets are copied from an installed CheatBreaker launcher
(`%APPDATA%/CheatBreaker/downloads`, 1.7.10 downloaded once), or pass
`-Pcb.launcherDir=<launcher data dir>`.

```
./gradlew jar          # build/libs/
./gradlew test
./gradlew releaseZip   # build/distributions/OpenCheatBreaker-1.7.10.zip
./gradlew runGame      # copies natives+assets into run/ and starts with an offline account
```

If the Gradle toolchain cannot find JDK 25:

```
./gradlew compileJava -Porg.gradle.java.installations.paths=C:\Users\<you>\.jdks\ms-25.0.3,"C:\Program Files\Java\jdk-21"
```

### Native

**`vcvarsall.bat` is mandatory** — without it `ninja` cannot find the MSVC standard
headers and dies on `fatal error C1083: cannot open include file: "atomic"`.

```powershell
$vc='C:\Program Files (x86)\Microsoft Visual Studio\18\BuildTools\VC\Auxiliary\Build\vcvarsall.bat'
$ninja='C:\Users\<you>\AppData\Local\Microsoft\WinGet\Packages\Ninja-build.Ninja_Microsoft.Winget.Source_8wekyb3d8bbwe'
& cmd.exe /c "call `"$vc`" x64 >nul 2>&1 && set PATH=$ninja;%PATH% && cd /d D:\vk-build && ninja"
```

Build directory is `D:\vk-build` (short path: MSVC hits `C1083` on long paths).
`tools/build-native.ps1` wraps configure+build, but its exit-code check is broken
(`$code` comes back null and it throws "configure failed" even when configure succeeded) —
prefer calling `ninja` directly as above.

**The DLL must be copied to TWO places**, because the game loads the one under `run/`:

```
D:\vk-build\astatine.dll
  → vulkan/natives/windows-x64/astatine.dll
  → run/astatine/natives/astatine.dll      ← this is the one that actually loads
```

Forgetting the second copy means you are testing the previous build. This has burned hours.

### Running

```
./gradlew runGame -Pcb.username=Dev -Pcb.width=1280 -Pcb.height=720
```

Game data lives in `run/mc/`. The client never talks to CheatBreaker's servers:
`isOfflineMode()` always returns true, the player-assets websocket is stubbed, cosmetics and
emotes are unlocked locally.

---

## 3. Hard-won lessons

These are the bugs that cost the most time. Each one looked like something else.

### 3.1 The window handle, not the SDL handle

`Native.initialize(window, ...)` — the **first** argument feeds `windowSize()`
(`GetClientRect`). It must be the Win32 `HWND`, not SDL's `SDL_Window*`.

Passing the SDL pointer makes `GetClientRect` fail, so width/height come back 0,
`SurfaceTarget::recreate()` returns early, `presenter.create()` is **never called**, and the
screen stays black while `present()` reports a healthy 120 fps. The symptom ("presenting
works but nothing appears") points everywhere except the real cause.

```java
long hwnd = SDL_GetPointerProperty(SDL_GetWindowProperties(window),
    SDL_PROP_WINDOW_WIN32_HWND_POINTER, 0L);
Native.initialize(hwnd, 0, 0, 0, 0, 0, hwnd, ...);   // both: window size + native window
```

### 3.2 Heap buffers have no native address

`Memory.address(FloatBuffer.wrap(array))` returns **0**. Anything that hands that address to
native code reads from address zero and crashes the JVM with
`EXCEPTION_ACCESS_VIOLATION` in `Memory.getFloat`.

This bit us in `GluCompat.gluPerspective`, which built a projection matrix with
`FloatBuffer.wrap(m)`. `GLCompat.glMultMatrixf` passed `Memory.address(...) = 0` to
`GLState.multMatrix`, which read 16 floats from address 0.

The tell: the crash only happened **inside the world**, because `EntityRenderer` is the only
caller of `gluPerspective`. The menu worked fine for hours.

Rule: any buffer handed to `Memory.address` must be `ByteBuffer.allocateDirect(...)`.

### 3.3 `glPushAttrib(0)` must restore nothing

`op::PUSH_ATTRIB` / `op::POP_ATTRIB` had no argument slot, and `RenderState::pushAttributes()`
saved the whole attribute set (lighting, lights[], colorMaterial, lightModelAmbient,
lightPositions, lightDiffuse) with `popAttributes()` restoring all of it. Meanwhile the Java
side skipped the capability bitmap when `mask == 0`.

`RenderUtils` uses `glPushAttrib(0)`, whose GL semantics is "save nothing, restore nothing".
So a `glDisable(GL_LIGHTING)` issued between push and pop was undone on the native side but
kept on the Java side. Native then kept `LIGHTING` on for every later draw.

`lit()` with `COLOR_MATERIAL` and no active lights returns `color * sceneAmbient`, and MC
sets `GL_LIGHT_MODEL_AMBIENT` to 0.4 — so 3D lyrics rendered at **0.36x** (`0.4 × glyph
sample 0.91`, measured `90/247, 82/226, 79/215`) and looked darker the more directly you
faced them, because `max(dot(normal, direction), 0)` depends on the camera.

Fix: the mask travels in the op slot, is stored in the stack frame, and `mask == 0` restores
nothing on both sides.

### 3.4 The visibility deadlock

`Terrain::reset()` initialised `GraphNode.visibility = 0`. That field is a 6×6 = 36-bit
direction bitmap, and `culling.cpp`'s BFS advances by `connections(visibility, incoming)` —
all zero means **the BFS cannot leave the camera's own section**.

The four numbers in `[terrain]` were four projections of one bug:

```
visible=1        only the camera section
scheduled=0      nothing handed out to build
C: 0/10000       nothing compiled
Q: 10000         everything still queued
```

Fix: initialise to `ALL_VISIBLE` (`occlusion.h`'s `(1ull << 36) - 1`, already used by
`occlusion.cpp` for "no occlusion information yet").

### 3.5 `Terrain::upload()` had no caller

`TerrainRenderer.accept()` — whose only job is `upload()` — was never called from anywhere.
The one `upload()` inside `schedule()` was gated behind `if (urgent)`, and `urgent` requires
`section.compiled`, which only `apply()` sets, and `apply()` only runs from `upload()`.

A perfect cycle: nothing ever uploaded, so nothing was ever marked compiled, so `urgent`
never fired, so `upload()` never ran.

Fix: call `upload()` unconditionally at the end of `setup()`, **every frame**. Removing it
makes the terrain disappear again.

### 3.6 Breaking a block leaves a hole

`World.setBlock` notifies through `markBlockForUpdate`, and that method —
along with `markBlockForRenderUpdate` — **never told the native terrain anything**.
`markBlockRangeForRenderUpdate` did notify, but without the vanilla ±1 block expansion.

Consequence: the static world renders perfectly, but breaking a block on a section boundary
leaves the newly exposed face permanently missing, because the face belongs to the
*neighbouring* section and nothing asked it to rebuild.

Fix: all three entry points notify with the vanilla ±1 expansion.

### 3.7 Replacing `sortAndRender` silently dropped the view-distance check

Vanilla's `sortAndRender` starts with

```java
if (this.mc.gameSettings.renderDistanceChunks != this.renderDistanceChunks && !Config.isLoadChunksFar())
    this.loadRenderers();
```

`loadRenderers()` is the only path to `TerrainRenderer.reload` → `Native.terrainConfigure`,
so deleting that check means the render distance slider does nothing forever. The native
side keeps the view distance it was created with.

Keep it at the top of the replacement.

### 3.8 OptiFine's fog-off patch lived in the replaced method

`RenderGlobal.renderSortedRenderers(Fast)` contains
`if (Config.isFogOff() && entityRenderer.fogStandard) glDisable(2912)`. Native terrain no
longer goes through those methods, so `EntityRenderer`'s `glEnable(2912)` stays in effect for
the whole frame and fog cannot be turned off.

Fix: apply the same guard around the native terrain draw in `sortAndRender`, and restore it
in a `finally` so entities and clouds keep their fog.

### 3.9 `meshTint` applied to every mesh, including text

`424bbb3` added a per-draw tint so the hurt flash could reach vertices that were baked into a
display list at compile time (`inColor * draw.color`). But CheatBreaker's chat and HUD text
**also** go through display lists, and while its vertices are baked white, the live `glColor`
at draw time is `(0, 0, 0, 0.314)` — white × black = **solid black text**.

Probe that proved it:

```
[tint] textured mesh kept its own colours: glColor=(0.000, 0.000, 0.000, 0.314) vertexColour=1
```

Fix: tint only an **untextured** mesh (`meshTint && !textureEnabled(0)`). The hurt flash
disables texturing (`tex0=0`) so it still gets tinted; text keeps its atlas (`tex0=1`) and
is left alone.

### 3.10 Out-of-bounds `vkCmdBlitImage` kills the device on resize

Maximising the window crashed with `vkGetFenceStatus failed with VkResult -4`. That call is
the *reporter*, not the cause: the device was already lost.

Validation named it:

```
dstOffsets[1].x is 2560 exceed dst extent 1280
```

On the resize frame a mod's FBO still had the old size while the blit used the new one. GL
clamps silently; Vulkan does not, and NVIDIA treats it as illegal usage, reporting
`DEVICE_LOST` on the next `vkQueueSubmit`.

Fix: clamp in `copyFramebuffer` / `copyFromTarget` / `copyFromSurface`.

Diagnostic that found it: `core/device_lost.h`'s `lost::note()`, hooked into `check()`,
records the **first** `VK_ERROR_DEVICE_LOST` with its call site — otherwise the last failure
in the log hides the first one.

### 3.11 Air sections ate the whole build budget

95.86% of the section pool is pure air, but every one of them used to occupy a dispatch slot
and run the full `SectionCapture.run()` — 4096 `getBlock`/`getBlockMetadata` pairs to
discover there is nothing to draw. At view distance 32 that is 67600 sections at 11 per
frame, so 94% of the work proved emptiness.

Fix: `Terrain::skipEmpty()` — reuse `deliver → apply` but skip `meshCaptured`, substituting
an empty `MeshResult` whose visibility comes from the real `resolveVisibility(emptyMask, 0)`
(which early-outs to `ALL_VISIBLE` at `occlusion.cpp:46` since `opaqueCount < 256`). Air
detection is `getBlockStorageArray()[y] == null`, verified against running all 4096
`getBlock` calls over 1.13M samples with 100% agreement.

The fast path needs its **own quota** that does not consume `budgetNanos` and is excluded
from `buildNanos`. Counting it pushes `buildNanos` from 0.06 to 0.33 ms, which drops
`affordable` to 1.5/frame and makes everything **slower**.

Result: build time 40 s → 4 s. End-to-end still 40 s, because at t=4 s all sections are
processed while only 696 have geometry — the remaining 36 s is waiting for chunk data from
the integrated server.

### 3.12 `budgetNanos` was capped by the floor, not the ceiling

```
budgetNanos = frameNanos * 0.25, clamped to [0.5 ms, 6 ms]
```

At ~500 fps `frameNanos` is ~2 ms, so `2 × 0.25 = 0.49` gets **raised** to the 0.5 ms floor.
`MAX_BUDGET_NANOS = 6 ms` never applies. Raising the ceiling does nothing; the floor is what
binds.

### 3.13 `.gitignore`'s `astatine/` matched any directory

`astatine/` (no leading slash) matches a directory of that name **at any depth**, so files
newly created under `src/vulkan/java/yt/ren/astatine/` were silently ignored — two new
source files were never tracked. Anchored to `/astatine/`.

### 3.14 Editing Java with PowerShell destroys the encoding

`Get-Content | Set-Content` round-trips through the console encoding and turns UTF-8 Chinese
comments into mojibake, and in one case corrupted the file badly enough to need
`git checkout --`. Use an editor that respects UTF-8, and prefer literal `edit` operations
over whole-file rewrites.

Also, when driving `git commit -m` from PowerShell, a message containing quotes or `&&`
gets re-parsed as arguments. Write the message to a file and pass `-F`.

---

## 4. Debugging

### `[terrain]` line

`Terrain::debug()` carries the numbers that make terrain problems diagnosable in one glance:

| field | meaning |
|---|---|
| `C: r/total,compiled` | `r` = sections with polygons in the visible list, `total` = pool size (includes air), `compiled` = compiled count |
| `D:` | view distance |
| `B:` | sections currently building |
| `Q:` | queued |
| `M:` | vertex memory |
| `G:` | sections with geometry anywhere in the world |
| `L:` | per-layer draw list sizes |
| `N: n r\|w` | cull list size, regular / wide |
| `R: a/b` | sections actually drawn |
| `W: x/y` | writable / total |
| `PC: run/dropped` | pending depth clears executed / discarded |

`visible=1` with a large `Q` means the culling BFS is stuck — see 3.4.

### Probes

Everything is a `System.out.println` with a bracketed tag, greppable and cheap to remove:

```
[terrain]        scheduler state (every ~120 frames)
[terrain-async]  worker pool occupancy
[particles]      cull=.. drawn=.. frustum=.. section=.. culled=..% pass=..us .. limit=.. blocked=..
[lowlatency]     only on state change
[tint]           mesh tint decisions (first 24)
[hitcolor]       hit colour computation (first 12)
[lyrics]         tick / gate / dump / glyph
[glow]           pyramid parameters
[device-lost]    first VK_ERROR_DEVICE_LOST with call site
[resize]         rebuild steps, one line per step
[swapchain]      requested extent vs currentExtent vs min/maxImageExtent on failure
```

### A/B testing

Most tunables are system properties so the same binary can be compared across two launches
(properties are read at startup — changing them mid-run does not work):

```
-Dastatine.particle.cull=false      disable particle culling
-Dastatine.particle.limit=N         per-type particle cap (0 = unlimited)
-Dastatine.terrain.airskip=false    disable the air-section fast path
-Dastatine.low.latency=true         force the low-latency mod on
-Dastatine.presenter=gdi            offscreen render + StretchDIBits instead of a swapchain
-Dastatine.validation=true          enable Vulkan validation layers
```

Pass through Gradle with `-Pcb.extraJvmArgs=...`.

### Gotcha: view distance resets itself

Quitting the game writes `optionsof.txt` with `ofRenderDistanceChunks:2`, which **overrides**
`options.txt`. Every launch needs the view distance set back to 32 before measurements are
comparable.

### Frame timing

`mcProfiler` sections plus `[particles] pass=..us` give per-subsystem costs. The renderer's
own `prof::` scopes (`ACQUIRE`, `SETUP_CULL`, `PARTICLE_CULL`, `FENCE_WAIT`, …) are exposed
through `Native.profile*`.

---

## 5. What is deliberately not implemented

| | why |
|---|---|
| **Shader packs** | `Shaders.startup()` returns early; `Shaderpacks.isWorldActive()` is hardcoded false. GLSL translation is only available for `CustomProgram` (mod shaders), via shaderc, not for full shader packs. |
| **`Pbuffer`** | pylon has none, so OptiFine's threaded chunk updates cannot create an update context; `WrUpdates` throws instead. |
| **Greedy meshing** | Upstream measured no FPS gain (the game is not vertex-bound) and merged faces cost GPU time. Default off, and there is nothing to enable. |
| **Multi-threaded meshing** | `RenderBlocks` mutates shared `Block` state (`setBlockBoundsBasedOnState`), so it cannot move to a worker without replacing large parts of the game. The air fast path (3.11) removed most of the pressure instead. |
| **CTM / connected textures** | Visual only, not ported. |

---

## 6. Other notes

Every cosmetic in `libs/cosmetics-master.jar` (capes, dragon wings, hats) plus every emote is
unlocked locally. `LocalCosmetics` scans `assets/minecraft/client/cosmetics/` and persists the
equipped set in `config/cheatbreaker-client-1.7.10-<branch>/local_cosmetics.json`.

Game sounds use Paulscode's pure-Java `LibraryJavaSound` instead of OpenAL, so no OpenAL
native is needed. Voice chat is Java as well. Only pylon's SDL3 natives remain.

The **AntiCheat** mod (`com.cheatbreaker.client.anticheat`, ported from Meowtils 2.1.0)
watches nearby players for `AutoBlock`, `NoSlow`, `Killaura` and `Legit Scaffold`, each
needing *Violation Level* violations (default 3) before reporting.
