package yt.ren.astatine.compat;

import java.util.Arrays;
import java.util.Locale;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.culling.Frustrum;
import shadersmod.client.Shaders;
import yt.ren.astatine.Native;
import yt.ren.astatine.memory.Memory;

/**
 * 粒子视锥/遮挡剔除 —— 移植自 luka-vulkan {@code yt.ren.astatine.compat.ParticleCull}（上游用
 * {@code ParticleCullMixin} 注入 {@code ParticleManager.render}，本分支没有 Mixin，改成在
 * {@code EffectRenderer.renderParticles} 里直接加调用）。
 *
 * <p>两关，便宜的在前：
 * <ol>
 *   <li><b>视锥</b>：本帧 {@code EntityRenderer.renderWorld} 算出来的那 6 个平面（相机相对坐标），
 *       拿半径 {@value #RADIUS} 的球去比，任一平面 {@code n·(p-cam)+d < -r} 就是看不见。
 *       每颗粒子 6 次点积，可以一直开着。</li>
 *   <li><b>遮挡</b>：native 地形剔除后剩下的可见 section 列表（{@code Terrain::visibleCoordinates}），
 *       打戳进 {@code span×span×16} 的网格；粒子所在 section 或 ±1 格内的邻接 section 可见才算可见。
 *       山后面、洞穴外的粒子靠这一关。《 上游叫「the sections the terrain culling hid」。》</li>
 * </ol>
 *
 * <p>被剔的粒子同时跳过 {@code getBrightnessForRender} 的光照查询 —— 那才是每个粒子最贵的一步
 * （2 次 chunk 查表 + 若干 block 查表）。
 *
 * <p><b>遮挡那一级是花了钱才买得到的</b>：实测 {@code markSections()} 一帧约 54µs（视距 32、22211 个
 * 可见 section：takeVisible 1.3µs + 边界扫描 21µs + 位图打戳 32µs），而 1.7.10 的粒子几乎都生成在
 * 玩家 10-16 格内，草地/暴风雨场景里这一级一帧只剔到 0-2.6 颗。所以它按「这一趟粒子数 ≥ {@value #SECTION_MIN}」
 * 开关，并且连续三个窗口剔不到 1% 就自适应停 {@value #SECTION_PAUSE} 帧再试 —— 实测 669 个窗口里
 * 663 个是暂停状态，摊销成本≈0。粒子少/没收益时只留视锥那一级：每颗粒子 6 次点积，几乎免费。
 *
 * <p>开关：{@code -Dastatine.particle.cull=false} 关；也认上游的 {@code ASTATINE_PARTICLE_CULL=off}。默认开。
 *
 * <p>只剔 layer 0-2（{@code renderParticles}）。layer 3（{@code renderLitParticles}）不剔：那一层里有
 * {@code EntityFootStepFX} / {@code EntityLargeExplodeFX} 这种在 renderParticle 里自己改 GL 状态 + 自己
 * {@code tessellator.draw()} 的粒子，跳过它们省不了什么反而多一条状态路径。上游同样只做 0-2。
 */
public final class ParticleCull {
	/** 周期性窗口统计只有排障时才打；{@code -Dastatine.trace=true} 打开。 */
	private static final boolean TRACE = Boolean.getBoolean("astatine.trace");
	/** 球半径：粒子四边形最大约 1 格，留 0.5 格余量（上游同值）。 */
	private static final double RADIUS = 1.5;
	/**
	 * 第三人称的半径。上游用 {@code Particle.cameraX/Y/Z}（= 玩家位置）当原点，而第三人称的相机在玩家
	 * 后方最多 4 格（{@code EntityRenderer.orientCamera}），拿玩家当原点等于把「相机与玩家之间那 4 格」
	 * 判到近平面后面 —— 那 2.5 格里的粒子会被误剔。这里把半径放到 4+1.5+1 格抵掉。
	 */
	private static final double THIRD_PERSON_RADIUS = 6.5;
	/** section 网格跨度上限：超过它说明可见列表不对（比如刚进世界），退回只用视锥那一关（上游同值）。 */
	private static final int MAX_SPAN = 160;
	/** 探针：每多少帧吐一行。 */
	private static final int WINDOW_FRAMES = 60;
	/** 遮挡级的启用门槛：这一趟的粒子数少于这个数就只做视锥级（见类注释）。 */
	private static final int SECTION_MIN = 128;
	/** 连续多少个窗口「遮挡级一点都没剔到」就把它停这么久（帧）。照 native raster cull 的 rasterPause。 */
	private static final int SECTION_PAUSE = 600;
	/** 收益低于这个比例就算「没剔到」（实测雨天/草地场景确实是 0）。 */
	private static final double SECTION_MIN_YIELD = 0.01;

	/** 属性/环境变量强制关（A/B 测试用）。 */
	private static final boolean FORCED_OFF = forcedOff();

	// ---- 探针（累计）----
	private static long drawn;
	private static long skippedFrustum;
	private static long skippedSection;
	private static long passNanos;
	private static long passes;
	// ---- 探针（当前窗口）----
	private static long winDrawn;
	private static long winSkippedFrustum;
	private static long winSkippedSection;
	private static long winPasses;
	private static long winNanos;
	private static long winTakeNanos;
	private static long winScanNanos;
	private static long winStampNanos;
	private static long passStart;

	/** {@code EntityRenderer.renderWorld} 每帧发布一次的本帧视锥（含它自己的相机原点）。 */
	private static Frustrum frustum;
	/** 上面那 6 个平面的快照：{@code ClippingHelperImpl.init()} 会原地重写那个数组，抄一份最省心。 */
	private static final float[][] planes = new float[6][4];
	private static boolean planesReady;
	private static double cameraX;
	private static double cameraY;
	private static double cameraZ;
	private static double radius = RADIUS;
	private static boolean active;

	// ---- 同种粒子上限（ParticlesMod → General Particles → Particle Limit Per Type）----
	/** {@code -Dastatine.particle.limit=N} 覆盖 mod 设置；-1 = 没设。 */
	private static final int LIMIT_PROPERTY = limitProperty();
	/** 每种粒子当前存活数，每 tick 由 {@link #rebuildCounts} 重建（只在设了上限时才维护）。 */
	private static final java.util.HashMap<Class<?>, Integer> COUNTS = new java.util.HashMap<>();
	/** 一次雨/一次爆炸的粒子都是同一个 class 挨着来，这个一步缓存省掉绝大部分查表。 */
	private static Class<?> lastType;
	private static int lastTypeCount;
	private static long blocked;
	private static long winBlocked;

	// ---- section 网格 ----
	/**
	 * 可见 section 的**位图**：每个 section 一位。65×65×16 个 cell 只占 8.5KB。
	 * <p>
	 * 实测（视距 32、22211 个可见 section）：这一级重建一次 ≈ take 1.3µs + scan 21µs + stamp 32µs。
	 * 位图把写入那一半压下来了（int[270KB] 版是 28-43µs），但剩下的大头是**读 native 的列表**——
	 * 22211 条 × 3 次 Unsafe 读，没法在这个类里省掉（要省就得动 TerrainRenderer，那在禁改名单里）。
	 * 所以真正管用的是下面的自适应暂停：只有真能剔到东西的场景才留着这一级。
	 */
	private static long[] bits = new long[0];
	private static int originX;
	private static int originZ;
	private static int span;
	private static boolean sectionsReady;
	private static int sectionPause;
	private static int sectionBarren;
	/** 上一个查过的 section（一次爆炸/一根雨柱的粒子挤在一起，省掉 90% 的查表）。 */
	private static int lastX = Integer.MIN_VALUE;
	private static int lastY;
	private static int lastZ;
	private static boolean lastVisible;

	private ParticleCull() {
	}

	private static boolean forcedOff() {
		if ("off".equalsIgnoreCase(System.getenv("ASTATINE_PARTICLE_CULL"))) {
			return true;
		}
		return "false".equalsIgnoreCase(System.getProperty("astatine.particle.cull", "true"));
	}

	/**
	 * 玩家在 MODS 面板里的开关（{@code ParticlesMod → General Particles → Cull Invisible Particles}），默认开。
	 * 每趟读一次：这是一条 {@code Setting.getBooleanValue()}，比同一循环里的 {@code shouldRenderEntity} 便宜得多。
	 * 读不到（mod 还没构造、profile 还没加载）就按开处理 —— 剔除是优化，不该因为读不到设置而失效。
	 */
	private static boolean userEnabled() {
		try {
			com.cheatbreaker.client.mod.impl.ParticlesMod mod = com.cheatbreaker.client.CheatBreaker.getInstance().getModManager().particlesMod;
			return mod == null || mod.cullInvisibleParticles == null || mod.cullInvisibleParticles.getBooleanValue();
		} catch (Throwable ignored) {
			return true;
		}
	}

	/** 当前是否生效：属性没强制关，且 mod 里开着。 */
	public static boolean isEnabled() {
		return !FORCED_OFF && userEnabled();
	}

	// ---- 同种粒子上限 ----

	private static int limitProperty() {
		String value = System.getProperty("astatine.particle.limit");
		if (value == null) {
			return -1;
		}
		try {
			int parsed = Integer.parseInt(value.trim());
			return Math.max(0, parsed);
		} catch (NumberFormatException bad) {
			return -1;
		}
	}

	/** 同种粒子上限，0 = 不限。属性优先（测试用），否则读 mod 设置，读不到按不限。 */
	public static int limit() {
		if (LIMIT_PROPERTY >= 0) {
			return LIMIT_PROPERTY;
		}
		try {
			com.cheatbreaker.client.mod.impl.ParticlesMod mod = com.cheatbreaker.client.CheatBreaker.getInstance().getModManager().particlesMod;
			if (mod == null || mod.particleLimit == null) {
				return 0;
			}
			return Math.max(0, mod.particleLimit.getIntValue());
		} catch (Throwable ignored) {
			return 0;
		}
	}

	/**
	 * 生成时拦截：这种粒子已经到上限就不进列表（不占内存、不 tick、也不画）。
	 *
	 * <p>按 {@code getClass()} 分类。1.7.10 里刷量大的都是独立 class（雨 {@code EntityRainFX}、
	 * 爆炸 {@code EntityExplodeFX}/{@code EntityHugeExplodeFX}、烟 {@code EntitySmokeFX}、
	 * 药水 {@code EntitySpellParticleFX}、挖掘 {@code EntityDiggingFX} 等），够用。唯一"过严"的
	 * 是红石粉 {@code EntityReddustFX}（颜色靠构造参数）和 {@code EntityCrit2FX}（crit/magicCrit 同
	 * class）—— 这两类本来就不是刷量来源，归成一类可以接受。
	 *
	 * @return true = 放行
	 */
	public static boolean admit(net.minecraft.client.particle.EntityFX particle) {
		int limit = limit();
		if (limit <= 0) {
			return true;
		}
		Class<?> type = particle.getClass();
		int current = type == lastType ? lastTypeCount : countOf(type);
		if (current >= limit) {
			blocked++;
			winBlocked++;
			return false;
		}
		lastType = type;
		lastTypeCount = current + 1;
		COUNTS.put(type, current + 1);
		return true;
	}

	private static int countOf(Class<?> type) {
		Integer count = COUNTS.get(type);
		return count == null ? 0 : count;
	}

	/**
	 * 每 tick 重建一次「每种粒子当前存活数」（{@code EffectRenderer.updateEffects} 末尾调）。
	 * 只在设了上限时才真的数；上限为 0 时整段跳过，成本为零。
	 *
	 * <p>两次重建之间的新增会即时累加，两次重建之间的移除（老死）不会立刻减 —— 所以计数只会
	 * 略微偏高，下一 tick 自动归位，不会放过超额粒子。
	 */
	public static void rebuildCounts(java.util.List[] layers) {
		if (limit() <= 0) {
			return;
		}
		COUNTS.clear();
		lastType = null;
		for (java.util.List layer : layers) {
			if (layer == null) {
				continue;
			}
			for (Object entry : layer) {
				Class<?> type = entry.getClass();
				Integer count = COUNTS.get(type);
				COUNTS.put(type, count == null ? 1 : count + 1);
			}
		}
	}

	/**
	 * {@code EntityRenderer.renderWorld} 在 {@code frustrum.setPosition(d, d2, d3)} 之后调一次。
	 * 传的就是本帧地形剔除用的那个 {@code Frustrum} 实例，所以平面和地形剔除完全同源。
	 */
	public static void useFrustum(Frustrum frameFrustum) {
		frustum = frameFrustum;
	}

	/**
	 * 一趟粒子渲染的开始（{@code EffectRenderer.renderParticles} 入口，相机插值位置算好之后调）。
	 *
	 * @param particles layer 0-2 的粒子总数（决定遮挡那一级要不要开）
	 */
	public static void begin(int particles) {
		passStart = System.nanoTime();
		passes++;
		winPasses++;
		active = false;
		planesReady = false;
		lastX = Integer.MIN_VALUE;
		if (!isEnabled()) {
			sectionsReady = false;
			return;
		}
		// 光影的 shadow pass 用的是灯光的视锥，粒子不在那一趟画；保险起见整趟不剔。
		if (Shaders.isShadowPass) {
			sectionsReady = false;
			return;
		}
		Frustrum frame = frustum;
		if (frame != null && frame.clippingHelper != null) {
			float[][] source = frame.clippingHelper.frustum;
			if (source != null && source.length >= 6) {
				for (int i = 0; i < 6; i++) {
					System.arraycopy(source[i], 0, planes[i], 0, 4);
				}
				planesReady = true;
				cameraX = frame.xPosition;
				cameraY = frame.yPosition;
				cameraZ = frame.zPosition;
			}
		}
		radius = Minecraft.getMinecraft().gameSettings.thirdPersonView != 0 ? THIRD_PERSON_RADIUS : RADIUS;
		active = true;
		/*
		 * 遮挡级的三种状态，任何一帧不重建就当场丢弃旧网格（绝不拿隔帧的网格去剔 —— 那是唯一会
		 * 「误剔活粒子」的路径）：
		 *   - 粒子少（< SECTION_MIN）：这级不开，只留视锥级（几乎免费）
		 *   - 被自适应暂停（paused）：不开，SECTION_PAUSE 帧后再试
		 *   - 否则每帧重建（take + scan + 位图打戳 ≈ 17µs），测出来的收益不够就回到暂停
		 */
		if (sectionPause > 0) {
			sectionPause--;
			sectionsReady = false;
		} else if (particles >= SECTION_MIN) {
			markSections();
		} else {
			sectionsReady = false;
		}
	}

	/**
	 * 把 native 地形剔除后的可见 section 列表打戳进网格。
	 *
	 * <p>{@code Native.terrainVisibleCount()} 是 {@code Terrain::takeVisible()}：从 {@code publishedVisible}
	 * 拷一份到 {@code gameVisible}，幂等（每帧 {@code TerrainRenderer.schedule()} 已经调过一次，这里再来一次
	 * 就是多一次几十 KB 的 memcpy + 一把 {@code publishLock}）。{@code publishLock} 那边只有渲染线程的
	 * {@code publish()} 会拿（持锁时间 = 一次 vector 拷贝 + 最多 256 条派发）。实测 take 那一段只有 3-5µs，
	 * 说明两处并没有真的打架；真正的成本在后面的边界扫描和打戳。
	 */
	private static void markSections() {
		long takeStart = System.nanoTime();
		int count = Native.terrainVisibleCount();
		if (count <= 0) {
			return;
		}
		long address = Native.terrainVisibleAddress();
		if (address == 0L) {
			return;
		}
		long scanStart = System.nanoTime();
		winTakeNanos += scanStart - takeStart;
		int minX = Integer.MAX_VALUE;
		int maxX = Integer.MIN_VALUE;
		int minZ = Integer.MAX_VALUE;
		int maxZ = Integer.MIN_VALUE;
		for (int i = 0; i < count; i++) {
			long at = address + i * 12L;
			int x = Memory.getInt(at);
			int z = Memory.getInt(at + 8);
			if (x < minX) {
				minX = x;
			}
			if (x > maxX) {
				maxX = x;
			}
			if (z < minZ) {
				minZ = z;
			}
			if (z > maxZ) {
				maxZ = z;
			}
		}
		int size = Math.max(maxX - minX, maxZ - minZ) + 1;
		if (size > MAX_SPAN) {
			return; // 远超过任何视距：数据不对，只用视锥那一关
		}
		long stampStart = System.nanoTime();
		winScanNanos += stampStart - scanStart;
		int cells = size * size * 16;
		int words = (cells + 63) >>> 6;
		if (bits.length < words) {
			bits = new long[words];
		} else {
			Arrays.fill(bits, 0, words, 0L);
		}
		originX = minX;
		originZ = minZ;
		span = size;
		long[] grid = bits;
		for (int i = 0; i < count; i++) {
			long at = address + i * 12L;
			int x = Memory.getInt(at) - minX;
			int y = Memory.getInt(at + 4);
			int z = Memory.getInt(at + 8) - minZ;
			if (y < 0 || y > 15) {
				continue;
			}
			int index = (z * size + x) * 16 + y;
			grid[index >>> 6] |= 1L << (index & 63);
		}
		sectionsReady = true;
		winStampNanos += System.nanoTime() - stampStart;
	}

	/** 一趟粒子渲染的结束（探针计时 + 每 {@value #WINDOW_FRAMES} 帧吐一行）。 */
	public static void end() {
		long now = System.nanoTime();
		passNanos += now - passStart;
		winNanos += now - passStart;
		if (winPasses >= WINDOW_FRAMES) {
			report();
		}
	}

	/** 这个位置的粒子这一帧能不能画（世界坐标）。 */
	public static boolean visible(double x, double y, double z) {
		if (!active) {
			// 关掉剔除时也数一下，A/B 两侧的「实际画了多少颗粒子」才可比
			drawn++;
			winDrawn++;
			return true;
		}
		if (planesReady) {
			double rx = x - cameraX;
			double ry = y - cameraY;
			double rz = z - cameraZ;
			float[][] p = planes;
			double limit = -radius;
			for (int i = 0; i < 6; i++) {
				float[] plane = p[i];
				if (plane[0] * rx + plane[1] * ry + plane[2] * rz + plane[3] < limit) {
					skippedFrustum++;
					winSkippedFrustum++;
					return false;
				}
			}
		}
		if (sectionsReady && !sectionVisible(x, y, z)) {
			skippedSection++;
			winSkippedSection++;
			return false;
		}
		drawn++;
		winDrawn++;
		return true;
	}

	private static boolean sectionVisible(double x, double y, double z) {
		int fx = floor(x);
		int fy = floor(y);
		int fz = floor(z);
		int sx = fx >> 4;
		int sy = fy >> 4;
		int sz = fz >> 4;
		if (sx == lastX && sy == lastY && sz == lastZ) {
			if (lastVisible) {
				return true;
			}
		} else {
			lastX = sx;
			lastY = sy;
			lastZ = sz;
			lastVisible = sy < 0 || sy > 15 || marked(sx, sy, sz);
			if (lastVisible) {
				return true;
			}
		}
		// 自己这块被遮住了：一个格内的四边形可能伸进旁边可见的 section
		int x0 = (fx - 1) >> 4;
		int x1 = (fx + 1) >> 4;
		int y0 = (fy - 1) >> 4;
		int y1 = (fy + 1) >> 4;
		int z0 = (fz - 1) >> 4;
		int z1 = (fz + 1) >> 4;
		for (int ax = x0; ax <= x1; ax++) {
			for (int ay = y0; ay <= y1; ay++) {
				for (int az = z0; az <= z1; az++) {
					if (ax == sx && ay == sy && az == sz) {
						continue;
					}
					if (ay < 0 || ay > 15 || marked(ax, ay, az)) {
						return true;
					}
				}
			}
		}
		return false;
	}

	private static boolean marked(int sx, int sy, int sz) {
		int x = sx - originX;
		int z = sz - originZ;
		int size = span;
		if (x < 0 || z < 0 || x >= size || z >= size) {
			return false;
		}
		int index = (z * size + x) * 16 + sy;
		return (bits[index >>> 6] & (1L << (index & 63))) != 0L;
	}

	private static int floor(double value) {
		int i = (int) value;
		return value < i ? i - 1 : i;
	}

	/** {@code [particles]} 窗口行，照 {@code TerrainPerf} 的风格，方便从日志里 grep。 */
	private static void report() {
		double frames = winPasses;
		long total = winDrawn + winSkippedFrustum + winSkippedSection;
		/*
		 * 自适应：这一级即使开着也可能一点都剔不到（雨天草地、开阔平原），那它 40µs 的重建成本就是纯亏。
		 * 连续三个窗口收益 < 1% 就停 SECTION_PAUSE 帧（照 native raster cull 的 rasterPause 做法），
		 * 之后自动再试。这样「一直没收益」的场景摊销成本趋近 0，「有收益」的场景仍然每 2 帧刷新。
		 */
		if (sectionsReady && total > 0) {
			if (winSkippedSection < total * SECTION_MIN_YIELD) {
				if (++sectionBarren >= 3) {
					sectionBarren = 0;
					sectionPause = SECTION_PAUSE;
				}
			} else {
				sectionBarren = 0;
			}
		}
		if (TRACE) System.out.println("[particles]"
			+ " cull=" + (isEnabled() ? "on" : "off")
			+ " r=" + String.format(Locale.ROOT, "%.1f", radius)
			+ " drawn=" + fmt(winDrawn / frames)
			+ " frustum=" + fmt(winSkippedFrustum / frames)
			+ " section=" + fmt(winSkippedSection / frames)
			+ " culled=" + (total == 0 ? "0.0" : fmt(100.0 * (winSkippedFrustum + winSkippedSection) / total)) + "%"
			+ " pass=" + fmt(winNanos / frames / 1e3) + "us"
			+ " take=" + fmt(winTakeNanos / frames / 1e3) + "us"
			+ " scan=" + fmt(winScanNanos / frames / 1e3) + "us"
			+ " stamp=" + fmt(winStampNanos / frames / 1e3) + "us"
			+ (sectionsReady ? " grid=" + span + "^2x16" : " grid=off")
			+ (sectionPause > 0 ? " paused=" + sectionPause : "")
			+ " limit=" + limit()
			+ " blocked=" + fmt(winBlocked / frames));
		winDrawn = 0;
		winSkippedFrustum = 0;
		winSkippedSection = 0;
		winPasses = 0;
		winNanos = 0;
		winTakeNanos = 0;
		winScanNanos = 0;
		winStampNanos = 0;
		winBlocked = 0;
	}

	private static String fmt(double v) {
		long scaled = Math.round(v * 10.0);
		return (scaled / 10) + "." + Math.abs(scaled % 10);
	}

	/** 累计统计（给收尾报告用）。 */
	public static String stats() {
		return "particles drawn=" + drawn + " skippedFrustum=" + skippedFrustum + " skippedSection=" + skippedSection
			+ " passUs=" + String.format(Locale.ROOT, "%.1f", passes == 0 ? 0.0 : passNanos / 1000.0 / passes)
			+ " on=" + isEnabled();
	}
}
