package com.cheatbreaker.client.mod.impl;

import yt.ren.astatine.compat.GLCompat;

import com.cheatbreaker.client.event.ClientTickEvent;
import com.cheatbreaker.client.event.RenderGlobalFloatEvent;
import com.cheatbreaker.client.event.ScaledResolutionEvent3;
import com.cheatbreaker.client.mod.AbstractMod;
import com.cheatbreaker.client.mod.ModCategory;
import com.cheatbreaker.client.mod.setting.Setting;
import com.cheatbreaker.client.music.DangoLyricLine;
import com.cheatbreaker.client.music.DangoLyrics;
import com.cheatbreaker.client.music.DangoLyricsProvider;
import com.cheatbreaker.client.music.NeteaseApi;
import com.cheatbreaker.client.music.NeteasePlayer;
import com.cheatbreaker.client.render.CjkFont;
import com.cheatbreaker.client.render.DeepGlow;
import com.cheatbreaker.client.render.GlCaps;
import com.cheatbreaker.client.util.Logging;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.client.gui.FontRenderer;
import net.minecraft.client.gui.ScaledResolution;
import net.minecraft.client.renderer.OpenGlHelper;
import net.minecraft.client.renderer.entity.RenderManager;
import net.minecraft.entity.EntityLivingBase;
import net.minecraft.util.ResourceLocation;
import org.lwjgl.opengl.GL11;

/**
 * 歌词 HUD。显示方式移植自 DangoMusic：
 * {@code common/ui/src/main/kotlin/me/sorihiko/dango/module/impls/music/LyricsModule.kt}
 * （3D 世界歌词）+ {@code legacy/src/main/kotlin/me/sorihiko/dango/lyrics/DeepGlow.kt}（发光）
 * + {@code common/core/src/main/kotlin/me/sorihiko/dango/lyrics/LyricsProvider.kt}（逐字 / 翻译 / 拆句）。
 *
 * <ul>
 *   <li><b>Dango 3D</b>：每句在世界里取一个点钉住，整块字面向你，逐字出现、逐字抖动，
 *       外面套一层 Deep Glow 的光晕；走近会被推远，走远会淡出，转头会被弹簧拉回屏幕里。</li>
 *   <li><b>POV</b>：屏幕固定的歌词块，当前行放大居中，上下 Context 行渐小渐暗（原 LyricsHud 的样式）。</li>
 * </ul>
 *
 * <p>中文：客户端自带的 Play 字体没有 CJK 字形，这里用原版 {@link FontRenderer} 并临时打开
 * {@code unicodeFlag}，和 DangoMusic 的 MC 像素字体走同一条路径。
 */
public class LyricsHudMod extends AbstractMod {
    private static final String MODE_3D = "Dango 3D";
    private static final String MODE_POV = "POV";

    /* ---------------------------------------------------------------- */
    /*  DangoMusic LyricsModule 里的常量                                  */
    /* ---------------------------------------------------------------- */

    /** "Above ground"：歌词中心最低在眼睛下面多少格 */
    private static final double GROUND_MARGIN = 0.5D;
    /** Stay on screen 弹簧的快慢（越大跟得越紧；12 大约 0.3 秒回到位） */
    private static final double SPRING = 12.0D;
    /** 翻译的字号是原文的多少 */
    private static final float TRANSLATION_SCALE = 0.72F;
    /** 翻译按多宽换行（原文是 200；字小了，按画出来差不多宽算） */
    private static final int TRANSLATION_WRAP = 270;
    /** 一句歌词从头到尾跨过多少色相（1 = 整个色环） */
    private static final float RAINBOW_SPAN = 0.6F;
    /** 一句里每行的高度（对应 CjkFont 的 10px 字号 + 行距） */
    private static final float LINE_HEIGHT = 11.0F;
    /** 歌词字号：CjkFont 的 size（屏幕上按 GL 缩放，这里只是排版基准） */
    private static final float LYRIC_SIZE = 10.0F;

    private static final String COLORS_CUSTOM = "Custom";
    private static final String COLORS_RAINBOW = "Rainbow";
    private static final String COLORS_COVER = "Cover";
    private static final String COLORS_GRADIENT = "Cover gradient";

    /** 一句歌词最多占多宽（像素，和 DangoMusic 的 wrap(text, 200) 一致） */
    private static final int WRAP_WIDTH = 200;

    private static final Object NOT_FOUND = new Object();

    // [debug] 探针计数（歌词排查用，结案删）
    private int lyricProbeTick, lyricProbeHud, lyricProbeWorld, lyricProbeDraw, lyricProbeGlyph, lyricProbeLines;
    /** [debug] 逐字 alpha 分布采样计数 */
    private int lyricProbeAlpha;
    /** [debug] 淡出层采样计数 */
    private int lyricProbeFade;

    /* ---------------------------------------------------------------- */
    /*  设置（照搬 DangoMusic 的模块项）                                  */
    /* ---------------------------------------------------------------- */

    public Setting mode;
    public Setting scale;
    public Setting distance;
    public Setting spread;
    public Setting glow;
    public Setting glowStrength;
    public Setting glowRadius;
    public Setting wiggle;
    public Setting wiggleFps;
    public Setting wiggleAmount;
    public Setting wordPop;
    public Setting facePlayer;
    public Setting keepAway;
    public Setting stayOnScreen;
    public Setting aboveGround;
    public Setting splitLines;
    public Setting translation;
    public Setting translationAnimation;
    public Setting translationWiggle;
    public Setting lyricColors;
    public Setting rainbowSpeed;
    public Setting textColor;
    public Setting translationColor;
    public Setting leadMs;

    /** POV 模式专用（原来 LyricsHud 的设置） */
    public Setting positionX;
    public Setting positionY;
    public Setting context;

    /* ---------------------------------------------------------------- */
    /*  状态                                                             */
    /* ---------------------------------------------------------------- */

    /**
     * [临时诊断开关] 把整条淡出链路短路，歌词恒为完全不透明。
     *
     * <p>用于二分确认"歌词看着很淡"到底是不是淡出造成的：
     * <ul>
     *   <li>{@link #startFade} / {@link #drawFading} 直接跳过（不做 0.4s 淡出）；</li>
     *   <li>逐字淡入的门限（alpha &gt; 0.02 才画）失效，所有字都画；</li>
     *   <li>{@link #drawGlyph} 里 alpha 强制 1.0；</li>
     *   <li>翻译的 0.85 变暗系数也去掉。</li>
     * </ul>
     * 恢复：把 true 改回 false，其它代码不用动。
     */
    private static final boolean NO_FADE = Boolean.parseBoolean(System.getProperty("cb.lyrics.noFade", "false"));

    private final DeepGlow deepGlow = new DeepGlow();
    private final Random random = new Random();
    private final ConcurrentHashMap<Long, Object> cache = new ConcurrentHashMap<Long, Object>();
    private final ConcurrentHashMap<Long, Long> notFoundAt = new ConcurrentHashMap<Long, Long>();
    private final java.util.Set<Long> pending = ConcurrentHashMap.newKeySet();

    private volatile DangoLyrics lyrics = DangoLyrics.EMPTY;
    private volatile long loadedSongId = -1L;
    private volatile long loadingSongId = -1L;
    /** 后台线程换好歌词后置 true，渲染线程在下一帧清掉漂浮中的句子 */
    private volatile boolean resetPending;
    private long lastLoadAttempt;

    /** 正在播放的歌 id（DangoMusic 的 currentKey） */
    private long currentKey = -1L;
    /** 毫秒，本地平滑时钟 */
    private double songPos;
    private long lastSeenNanos;
    private int lastIndex = -1;
    private boolean wasPaused;
    /** [lyrics probe] 淡出触发次数（4 处 startFade 全部计数） */
    private int fadeTriggers;
    /** [lyrics probe] "拖进度条"启发式（|p - songPos| > 300）触发次数 */
    private int seekResets;
    /** [lyrics probe] idx 变化次数（真正换行的次数） */
    private int indexChanges;
    /** [lyrics probe] 逐条明细的打印上限 */
    private int indexProbe;
    /** 上一次看到的 seek 计数（靠它发现"真的拖了进度条"） */
    private long lastSeekCount;
    /** POV 模式里当前这一句换了多久（淡入用） */
    private int lastLineIndex = -1;
    private long lineChangedAt;

    private static final class Floating {
        /** 这句在歌词里的下标，用来取前后几句一起显示 */
        private final int index;
        private final List<String> lines;
        private final long startMs;
        private final long revealMs;
        private double x;
        private double y;
        private double z;
        private float yaw;
        private float pitch;
        /** 每个非空白字符出现的时间（相对这句开始，毫秒），按词闪出时用 */
        private final long[] charTimes;
        private long fadeStartNanos;
        /** 这一句的翻译（已经按宽度换好行；没有就是空的），画在原文下面 */
        private List<String> translation = Collections.emptyList();
        /** Stay on screen 往回拉时的角速度（度 / 秒），用弹簧算，起步和停下都是平滑的 */
        private double vYaw;
        private double vPitch;
        /** 暂停后恢复播放时重新出现的这句：用一个短淡入代替逐字出现 */
        private long resumedAt;

        private Floating(int index, List<String> lines, long startMs, long revealMs, double x, double y, double z, float yaw, float pitch, long[] charTimes) {
            this.index = index;
            this.lines = lines;
            this.startMs = startMs;
            this.revealMs = revealMs;
            this.x = x;
            this.y = y;
            this.z = z;
            this.yaw = yaw;
            this.pitch = pitch;
            this.charTimes = charTimes;
        }
    }

    private Floating active;
    private final List<Floating> fading = new ArrayList<Floating>();

    /** 正在往发光画布上画（只画字本身，不画阴影） */
    private boolean glowPass;
    /** 彩虹的相位：每帧算一次，发光层和本体用同一个值，颜色才对得上 */
    private float rainbowPhase;

    /* GlState 复原用 */
    private GlCaps.Saved worldCaps;

    /* Stay on screen / Above ground 的跟随状态 */
    private long keepNanos;
    private double lastCamX = Double.NaN;
    private double lastCamY;
    private double lastCamZ;
    private double groundFloor = Double.NaN;

    public LyricsHudMod() throws java.io.IOException {
        super("Lyrics HUD");

        this.mode = new Setting(this, "Mode")
            .setDescription("Dango 3D floats the lyrics in the world like DangoMusic; POV keeps them on screen.")
            .changeValue(MODE_3D)
            .setStringValues(MODE_3D, MODE_POV);

        this.scale = new Setting(this, "Scale")
            .setDescription("Lyrics size.")
            .changeValue(1.0F)
            .setRange(0.5F, 3.0F);

        this.distance = new Setting(this, "Distance")
            .setDescription("How far away 3D lyrics appear (blocks).")
            .changeValue(10.0F)
            .setRange(3.0F, 40.0F)
            .setCondition(this::is3d);

        this.spread = new Setting(this, "Spread")
            .setDescription("How far left or right each line can appear (degrees).")
            .changeValue(30.0F)
            .setRange(0.0F, 60.0F)
            .setCondition(this::is3d);

        this.glow = new Setting(this, "Glow")
            .setDescription("Deep Glow style: white-hot core, wide soft halo.")
            .changeValue(true)
            .setCondition(this::is3d);

        this.glowStrength = new Setting(this, "Glow Strength")
            .setDescription("Glow brightness.")
            .changeValue(0.3F)
            .setRange(0.0F, 3.0F)
            .setCondition(this::is3d);

        this.glowRadius = new Setting(this, "Glow Radius")
            .setDescription("Halo spread: higher is wider and softer.")
            .changeValue(0.5F)
            .setRange(0.0F, 1.0F)
            .setCondition(this::is3d);

        this.wiggle = new Setting(this, "Wiggle")
            .setDescription("Low-fps jitter on every letter, like hand-drawn animation.")
            .changeValue(true)
            .setCondition(this::is3d);

        this.wiggleFps = new Setting(this, "Wiggle FPS")
            .setDescription("Jitter frame rate: lower feels more hand-drawn.")
            .changeValue(8)
            .setRange(4, 24)
            .setCondition(this::is3d);

        this.wiggleAmount = new Setting(this, "Wiggle Amount")
            .setDescription("Jitter strength.")
            .changeValue(0.8F)
            .setRange(0.0F, 2.0F)
            .setCondition(this::is3d);

        this.wordPop = new Setting(this, "Word Pop")
            .setDescription("Words pop in one by one as they are sung.")
            .changeValue(true)
            .setCondition(this::is3d);

        this.facePlayer = new Setting(this, "Face Player")
            .setDescription("Lyrics keep turning to face you.")
            .changeValue(true)
            .setCondition(this::is3d);

        this.keepAway = new Setting(this, "Keep Away")
            .setDescription("Lyrics back off when you walk or sprint into them.")
            .changeValue(true)
            .setCondition(this::is3d);

        this.stayOnScreen = new Setting(this, "Stay On Screen")
            .setDescription("Lyrics glide back into view when you turn away, so they never leave the screen.")
            .changeValue(false)
            .setCondition(this::is3d);

        this.aboveGround = new Setting(this, "Above Ground")
            .setDescription("Lyrics never appear below your eyes, so they don't sink into the ground.")
            .changeValue(false)
            .setCondition(this::is3d);

        this.splitLines = new Setting(this, "Split Lines")
            .setDescription("Split two lines written as one (NetEase often does this) so they appear separately.")
            .changeValue(true);

        this.translation = new Setting(this, "Translation")
            .setDescription("Show the translation under each lyric line when the song has one.")
            .changeValue(false);

        this.translationAnimation = new Setting(this, "Translation Animation")
            .setDescription("The translation appears character by character like the lyrics.")
            .changeValue(true)
            .setCondition(this::isTranslationOn);

        this.translationWiggle = new Setting(this, "Translation Wiggle")
            .setDescription("The translation wiggles like the lyrics (uses the Wiggle speed and amount).")
            .changeValue(true)
            .setCondition(this::isTranslationOn);

        this.lyricColors = new Setting(this, "Lyric Colors")
            .setDescription("Custom keeps one color; Rainbow flows a hue ramp across each line.")
            .changeValue(COLORS_CUSTOM)
            .setStringValues(COLORS_CUSTOM, COLORS_RAINBOW);

        this.rainbowSpeed = new Setting(this, "Rainbow Speed")
            .setDescription("How fast the rainbow flows across the lyrics.")
            .changeValue(0.25F)
            .setRange(0.05F, 1.0F)
            .setCondition(() -> COLORS_RAINBOW.equals(this.lyricColors.getStringValue()));

        this.textColor = new Setting(this, "Lyric Color")
            .setDescription("Custom lyric color. DangoMusic 的默认暖白偏粉 #F7E1D7。")
            .changeValue(0xF7E1D7)
            .setCondition(() -> COLORS_CUSTOM.equals(this.lyricColors.getStringValue()));

        this.translationColor = new Setting(this, "Translation Color")
            .setDescription("Custom translation color, shown a bit dimmer than the lyrics.")
            .changeValue(0x803D66)
            .setCondition(this::isTranslationOn);

        this.leadMs = new Setting(this, "Lead")
            .setDescription("Shift the lyric timeline; negative shows lines earlier.")
            .changeValue(0)
            .setRange(-3000, 3000)
            .setUnit("ms");

        this.positionX = new Setting(this, "Position X")
            .setDescription("Horizontal position of the POV lyric block.")
            .changeValue(50)
            .setRange(0, 100)
            .setUnit("%")
            .setCondition(this::isPov);

        this.positionY = new Setting(this, "Position Y")
            .setDescription("Vertical position of the current POV line.")
            .changeValue(72)
            .setRange(0, 100)
            .setUnit("%")
            .setCondition(this::isPov);

        this.context = new Setting(this, "Context")
            .setDescription("Already-sung / upcoming lines shown around the current one (POV).")
            .changeValue(1)
            .setRange(0, 3)
            .setCondition(this::isPov);

        this.setDescription("Synced lyrics for the built-in music player: DangoMusic's floating 3D lyrics with Deep Glow, word-by-word reveal, wiggle and translation.");
        this.setAuthors("Sorihiko (DangoMusic)", "Raccoon (Azalea)", "OpenCheatBreaker");
        this.setCategories(ModCategory.MISC);
        this.setIcon(new ResourceLocation("client/icons/mods/mumble.png"), 40, 40);

        this.addEventHandler(ClientTickEvent.class, this::onClientTick);
        this.addEventHandler(RenderGlobalFloatEvent.class, this::onWorldRender);
        this.addEventHandler(ScaledResolutionEvent3.class, this::onRenderHud);
        this.setEnabledByDefault(true);
    }

    private boolean is3d() {
        // 老配置里 Mode 存的是 "World"（旧 LyricsHud 的世界模式）：一样按 Dango 3D 处理，
        // tick 里会顺手把它迁移成 "Dango 3D"。
        return !isPov();
    }

    private boolean isPov() {
        return MODE_POV.equals(this.mode.getStringValue());
    }

    /** 老配置的 "World" 迁移到 "Dango 3D"，免得设置界面停在列表外的值上 */
    private void migrateMode() {
        String value = this.mode.getStringValue();

        if (!MODE_3D.equals(value) && !MODE_POV.equals(value)) {
            this.mode.changeValue(MODE_3D);
        }
    }

    private boolean isTranslationOn() {
        return this.translation.getBooleanValue();
    }

    @Override
    public void onDisable() {
        this.active = null;
        this.fading.clear();
        this.currentKey = -1L;
        this.lastIndex = -1;
        this.lyrics = DangoLyrics.EMPTY;
        this.loadedSongId = -1L;
        this.loadingSongId = -1L;
        this.songPos = 0.0D;
    }

    /* ------------------------------------------------------------------ */
    /*  歌词加载                                                           */
    /* ------------------------------------------------------------------ */

    private void onClientTick(ClientTickEvent event) {
        this.migrateMode();
        DangoLyrics.splitEnabled = this.splitLines.getBooleanValue();
        NeteaseApi.Song song = NeteasePlayer.current();

        // [debug] 第 0 步：数据侧到底有没有歌 / 有没有歌词
        if ((++lyricProbeTick % 40) == 0) {
            System.out.println("[lyrics] tick song=" + (song == null ? "null" : song.getId() + " playing=" + NeteasePlayer.isPlaying()
                    + " pos=" + NeteasePlayer.positionMs() + " ready=" + NeteasePlayer.isReady() + " status=" + NeteasePlayer.status())
                + " enabled=" + this.enabled + " mode=" + this.mode.getStringValue() + " lyricsLines=" + this.lyrics.size()
                + " source=" + this.lyrics.source() + " loaded=" + this.loadedSongId + " loading=" + this.loadingSongId
                + " cache=" + this.cache.size() + " pending=" + this.pending.size());
        }

        if (song == null) {
            if (this.currentKey != -1L) {
                this.lyrics = DangoLyrics.EMPTY;
                this.loadedSongId = -1L;
                this.loadingSongId = -1L;
            }

            return;
        }

        long songId = song.getId();

        if (songId == this.loadedSongId || songId == this.loadingSongId) {
            return;
        }

        long now = System.currentTimeMillis();

        if (now - this.lastLoadAttempt < 2000L) {
            return;
        }

        this.lastLoadAttempt = now;
        this.loadingSongId = songId;

        Thread loader = new Thread(() -> this.loadLyrics(songId), "Dango Lyrics Loader");
        loader.setDaemon(true);
        loader.start();
    }

    /** 对应 DangoMusic 的 requestLyrics：缓存 + 失败 30 秒冷却 */
    private void loadLyrics(long songId) {
        try {
            Object cached = this.cache.get(songId);

            if (cached == NOT_FOUND) {
                Long failedAt = this.notFoundAt.get(songId);

                if (failedAt != null && System.nanoTime() - failedAt < 30000000000L) {
                    return;
                }

                this.cache.remove(songId, NOT_FOUND);
            } else if (cached != null) {
                this.applyLyrics(songId, (DangoLyrics)cached);
                return;
            }

            if (!this.pending.add(songId)) {
                return;
            }

            DangoLyrics result;

            try {
                result = DangoLyricsProvider.neteaseLyricById(songId);
            } catch (Throwable throwable) {
                Logging.warnTagged("Lyrics", "lyric fetch failed: %s", throwable);
                System.out.println("[lyrics] fetch FAILED songId=" + songId + " : " + throwable);
                result = null;
            } finally {
                this.pending.remove(songId);
            }

            // [debug] 第 0 步：这次请求拿到了什么
            System.out.println("[lyrics] fetch songId=" + songId + " -> "
                + (result == null ? "null" : (result.size() + " lines, raw=" + result.rawLines().size() + ", src=" + result.source())));

            if (result == null) {
                this.notFoundAt.put(songId, System.nanoTime());
                this.cache.put(songId, NOT_FOUND);
            } else {
                this.notFoundAt.remove(songId);
                this.cache.put(songId, result);
            }

            if (result != null) {
                this.applyLyrics(songId, result);
            }
        } finally {
            if (this.loadingSongId == songId) {
                this.loadingSongId = -1L;
            }
        }
    }

    /**
     * 只在这里换 lyrics 和设一个"下一帧清干净"的标志：
     * active / fading 是渲染线程独占的，跨线程改会撞上正在遍历的 ArrayList。
     */
    private void applyLyrics(long songId, DangoLyrics result) {
        NeteaseApi.Song current = NeteasePlayer.current();

        if (current == null || current.getId() != songId) {
            return;
        }

        this.lyrics = result;
        this.loadedSongId = songId;
        this.resetPending = true;
    }

    /* ------------------------------------------------------------------ */
    /*  时钟                                                               */
    /* ------------------------------------------------------------------ */

    /** 跟着内置播放器的进度走（它的进度是精确的） */
    private void updateClock() {
        long now = System.nanoTime();
        NeteaseApi.Song song = NeteasePlayer.current();

        if (song == null) {
            // 超过 3 秒没在放歌就清掉
            if (this.currentKey != -1L && (now - this.lastSeenNanos) / 1.0E9D > 3.0D) {
                this.currentKey = -1L;
                if (this.active != null) {
                    this.startFade(this.active);
                    this.active = null;
                }

                this.lastIndex = -1;
            }

            return;
        }

        this.lastSeenNanos = now;
        double p = NeteasePlayer.positionMs() + this.leadMs.getIntValue();

        if (song.getId() != this.currentKey) {
            this.currentKey = song.getId();
            this.songPos = p;

            // 换歌：上一首的歌词先撤掉，等新的拉到再显示，免得用旧歌词配新时间轴
            if (song.getId() != this.loadedSongId) {
                this.lyrics = DangoLyrics.EMPTY;
            }

            if (this.active != null) {
                this.startFade(this.active);
                this.active = null;
            }

            this.lastIndex = -1;
        } else {
            // 真正的"拖了进度条"用播放器的 seek 计数判断。
            // 原来用 |p - songPos| > 300ms 当启发式：一次 400ms 的卡顿（开菜单、切屏、GC）
            // 也会让进度跳 400ms，于是正在看的那句被判成"跳了"，淡出再重画一遍 —— 屏幕上
            // 看到的就是歌词一直在淡。计数不会误判：没拖就是没拖。
            long seeks = NeteasePlayer.seekCount();

            if (seeks != this.lastSeekCount) {
                this.lastSeekCount = seeks;
                this.seekResets++;
                this.lastIndex = -1;   // 拖了进度条：下一帧按新的位置重新 spawn
            }

            this.songPos = p;
        }
    }

    private int currentIndex() {
        return this.lyrics.indexAt((long)this.songPos);
    }

    private void startFade(Floating f) {
        if (NO_FADE) {
            // [临时诊断] 不做淡出：旧的那句直接消失，屏幕上只留完全不透明的新句
            return;
        }

        this.fadeTriggers++;
        f.fadeStartNanos = System.nanoTime();
        this.fading.add(f);
    }

    private float appearOf(Floating f) {
        return f.resumedAt == 0L ? 1.0F : Math.max(0.0F, Math.min(1.0F, (System.nanoTime() - f.resumedAt) / 3.0E8F));
    }

    /* ------------------------------------------------------------------ */
    /*  入口                                                               */
    /* ------------------------------------------------------------------ */

    /** POV 模式的屏幕 HUD（原 LyricsHud 的渲染路径） */
    private void onRenderHud(ScaledResolutionEvent3 event) {
        // [debug] 第 0/1 步：HUD 入口的每个门
        boolean hudProbe = (++lyricProbeHud % 40) == 0;
        if (hudProbe) {
            System.out.println("[lyrics] hud gate pov=" + this.isPov() + " enabled=" + this.enabled + " empty="
                + this.lyrics.isEmpty() + " lines=" + this.lyrics.size() + " player="
                + (NeteasePlayer.current() == null ? "null" : NeteasePlayer.positionMs()));
        }
        if (!this.isPov() || !this.enabled) {
            return;
        }

        this.updateClock();
        this.consumeReset();

        if (this.lyrics.isEmpty() || NeteasePlayer.current() == null) {
            return;
        }

        FontRenderer font = this.mc.fontRendererObj;
        boolean previousUnicode = font.getUnicodeFlag();
        font.setUnicodeFlag(true);

        try {
            GLCompat.glEnable(GL11.GL_BLEND);
            GLCompat.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
            this.renderPov(event.getScaledResolution());
        } catch (Throwable throwable) {
            this.logError("pov", throwable);
        } finally {
            font.setUnicodeFlag(previousUnicode);
        }
    }

    /** Dango 3D 的世界歌词（DangoMusic 的 WorldRenderEndEvent 路径） */
    private void onWorldRender(RenderGlobalFloatEvent event) {
        // [debug] 第 0/1 步：世界渲染入口的每个门
        if ((++lyricProbeWorld % 40) == 0) {
            NeteaseApi.Song probeSong = NeteasePlayer.current();
            System.out.println("[lyrics] world gate is3d=" + this.is3d() + " enabled=" + this.enabled + " world="
                + (this.mc.theWorld != null) + " player=" + (this.mc.thePlayer != null) + " hideGUI="
                + this.mc.gameSettings.hideGUI + " song=" + (probeSong == null ? "null" : probeSong.getId())
                + " empty=" + this.lyrics.isEmpty() + " lines=" + this.lyrics.size() + " idx="
                + (this.lyrics.isEmpty() ? -1 : this.lyrics.indexAt((long)this.songPos)) + " pos=" + (long)this.songPos
                + " active=" + (this.active == null ? "null" : "yes")
                + " fades=" + this.fadeTriggers + " idxChanges=" + this.indexChanges + " seekResets=" + this.seekResets
                + " fading=" + this.fading.size());
        }
        if (!this.is3d() || !this.enabled) {
            return;
        }

        if (this.mc.theWorld == null || this.mc.thePlayer == null || this.mc.gameSettings.hideGUI) {
            return;
        }

        this.rainbowPhase = (float)((System.nanoTime() / 1.0E9D * this.rainbowSpeed.getFloatValue()) % 1.0D);
        this.updateClock();
        this.consumeReset();

        NeteaseApi.Song song = NeteasePlayer.current();
        this.qcLyrics();
        boolean paused = song != null && !NeteasePlayer.isPlaying();
        DangoLyrics lyrics = this.lyrics;
        long pos = (long)this.songPos;

        if (song != null && !lyrics.isEmpty()) {
            int idx = lyrics.indexAt(pos);

            if (paused) {
                // 暂停：当前这句淡出消失，恢复播放时再出现
                if (this.active != null) {
                    this.startFade(this.active);
                    this.active = null;
                }

                this.lastIndex = idx;
                this.wasPaused = true;
            } else if (idx != this.lastIndex || this.wasPaused) {
                boolean resumed = this.wasPaused && idx == this.lastIndex;
                this.indexChanges++;

                if ((++this.indexProbe) <= 40) {
                    String oldText = this.lastIndex >= 0 && lyrics.line(this.lastIndex) != null
                        ? lyrics.line(this.lastIndex).getText() : "<none>";
                    String newText = idx >= 0 && lyrics.line(idx) != null ? lyrics.line(idx).getText() : "<none>";
                    System.out.println("[lyrics] idx-change last=" + this.lastIndex + " -> " + idx + " pos=" + pos
                        + " songPos=" + (long)this.songPos + " wasPaused=" + this.wasPaused + " resumed=" + resumed
                        + " OLD='" + oldText + "' NEW='" + newText + "' same=" + oldText.equals(newText));
                }

                this.wasPaused = false;
                this.lastIndex = idx;

                if (this.active != null) {
                    this.startFade(this.active);
                }

                this.active = null;

                if (idx >= 0) {
                    DangoLyricLine line = lyrics.line(idx);

                    if (line != null && !line.getText().trim().isEmpty()) {
                        long next = idx + 1 < lyrics.lines().size() ? lyrics.lines().get(idx + 1).getTimeMs() : line.getTimeMs() + 5000L;
                        this.active = this.spawn(idx, line, next);

                        if (resumed) {
                            this.active.resumedAt = System.nanoTime();
                        }
                    }
                }
            }
        }

        this.keepOnScreen();

        FontRenderer font = this.mc.fontRendererObj;
        boolean previousUnicode = font.getUnicodeFlag();
        font.setUnicodeFlag(true);
        this.worldCaps = GlCaps.save();

        try {
            GLCompat.glEnable(GL11.GL_BLEND);
            GLCompat.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
            this.prepareTextState();
            float glowAmount = this.glowStrength.getFloatValue();

            if (this.glow.getBooleanValue() && glowAmount > 0.01F && this.deepGlow.available()
                && (this.active != null || !this.fading.isEmpty())) {
                try {
                    // 和原版 DangoMusic（1.8.9 的 DeepGlow）一致用 1/4 画布：mask 320x180 → level0 160x90，
                    // 合成时放大 8 倍，光晕又宽又柔。之前用 1/2（640x360 → level0 320x180，只放大 4 倍）
                    // 光晕半径只有原版的一半，看着就是"没有发光"。
                    if (this.deepGlow.begin()) {
                        this.glowPass = true;

                        try {
                            this.drawWorld(pos);
                        } finally {
                            this.glowPass = false;
                        }

                        // 光晕是字本身的颜色扩散出去，不另外染色
                        this.deepGlow.end(1.0F, 1.0F, 1.0F, glowAmount * 4.0F, this.glowRadius.getFloatValue());
                    }
                } catch (Throwable throwable) {
                    // 发光出任何错都不影响歌词本身：关掉发光，下面照常画字
                    this.glowPass = false;
                    this.deepGlow.disable(throwable);
                }

                // 发光画完，把文字需要的渲染状态重新设好
                this.prepareTextState();
            }

            this.drawWorld(pos);
        } catch (Throwable throwable) {
            this.logError("3d", throwable);
        } finally {
            this.glowPass = false;
            GLCompat.glDepthMask(true);

            if (this.worldCaps != null) {
                GlCaps.restore(this.worldCaps);
                this.worldCaps = null;
            }

            // 后面的手部 / 覆盖层按"默认贴图单元"来，走 MC 的包装以同步它的状态缓存
            OpenGlHelper.setActiveTexture(OpenGlHelper.defaultTexUnit);
            font.setUnicodeFlag(previousUnicode);
        }
    }

    /** 拆句开关变了：歌词行的下标都变了，重新找当前这句 */
    private void qcLyrics() {
        if (DangoLyrics.splitEnabled != this.splitLines.getBooleanValue()) {
            DangoLyrics.splitEnabled = this.splitLines.getBooleanValue();
            this.lastIndex = -1;
            this.lyrics.lines();
        }
    }

    /** 后台线程换好歌词了：漂浮中的句子只由渲染线程清理 */
    private void consumeReset() {
        if (this.resetPending) {
            this.resetPending = false;
            this.active = null;
            this.fading.clear();
            this.lastIndex = -1;
            this.lastLineIndex = -1;
        }
    }

    private void logError(String where, Throwable throwable) {
        StringBuilder detail = new StringBuilder(throwable.toString());

        for (int i = 0; i < Math.min(8, throwable.getStackTrace().length); i++) {
            detail.append(" | ").append(throwable.getStackTrace()[i]);
        }

        Logging.infoTagged("Lyrics", "%s render error: %s", where, detail);
    }

    /* ------------------------------------------------------------------ */
    /*  字体状态                                                           */
    /* ------------------------------------------------------------------ */

    /** 对应 LegacyGfx.prepareTextState + LegacyWorld.begin：关光照贴图、开混合、关深度 */
    private void prepareTextState() {
        OpenGlHelper.setActiveTexture(OpenGlHelper.lightmapTexUnit);
        GLCompat.glDisable(GL11.GL_TEXTURE_2D);
        OpenGlHelper.setActiveTexture(OpenGlHelper.defaultTexUnit);
        GLCompat.glEnable(GL11.GL_TEXTURE_2D);
        GLCompat.glTexEnvi(GL11.GL_TEXTURE_ENV, GL11.GL_TEXTURE_ENV_MODE, GL11.GL_MODULATE);
        GLCompat.glDisable(GL11.GL_LIGHTING);
        GLCompat.glDisable(GL11.GL_FOG);
        GLCompat.glDisable(GL11.GL_ALPHA_TEST);
        GLCompat.glDisable(GL11.GL_CULL_FACE);
        GLCompat.glEnable(GL11.GL_BLEND);
        GLCompat.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
        GLCompat.glDisable(GL11.GL_DEPTH_TEST);
        GLCompat.glDepthMask(false);
        GLCompat.glColor4f(1.0F, 1.0F, 1.0F, 1.0F);
    }

    private void restoreTextState() {
        GLCompat.glDepthMask(true);
        GLCompat.glEnable(GL11.GL_DEPTH_TEST);
        GLCompat.glColor4f(1.0F, 1.0F, 1.0F, 1.0F);
    }

    private float strW(String text) {
        return CjkFont.width(text, LYRIC_SIZE, CjkFont.LYRIC);
    }

    private float charW(char c) {
        return CjkFont.charWidth(c, LYRIC_SIZE, CjkFont.LYRIC);
    }

    /* ------------------------------------------------------------------ */
    /*  拆分 / 逐字时间 / 换行                                             */
    /* ------------------------------------------------------------------ */

    /** 拆成"词"：英文按空格；中日韩每两个字一组。返回每个词（去掉空白） */
    private static List<String> splitWords(String text) {
        List<String> out = new ArrayList<String>();
        StringBuilder sb = new StringBuilder();
        int cjk = 0;

        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);

            if (Character.isWhitespace(c)) {
                if (sb.length() > 0) {
                    out.add(sb.toString());
                }

                sb.setLength(0);
                cjk = 0;
            } else if (c >= 0x2E80) {
                if (sb.length() > 0 && cjk == 0) {
                    out.add(sb.toString());
                    sb.setLength(0);
                }

                sb.append(c);
                cjk++;

                if (cjk >= 2) {
                    out.add(sb.toString());
                    sb.setLength(0);
                    cjk = 0;
                }
            } else {
                if (cjk > 0) {
                    out.add(sb.toString());
                    sb.setLength(0);
                    cjk = 0;
                }

                sb.append(c);
            }
        }

        if (sb.length() > 0) {
            out.add(sb.toString());
        }

        return out;
    }

    /** 每个非空白字符的出现时间：有逐字歌词用真实时间，没有就把一句平均分给每个词 */
    private static long[] charTimes(DangoLyricLine line, long nextMs) {
        List<Long> times = new ArrayList<Long>();
        List<DangoLyricLine.Word> words = line.getWords();

        if (words != null) {
            for (DangoLyricLine.Word w : words) {
                long at = Math.max(0L, w.getStartMs() - line.getTimeMs());

                for (int i = 0; i < w.getText().length(); i++) {
                    if (!Character.isWhitespace(w.getText().charAt(i))) {
                        times.add(at);
                    }
                }
            }
        } else {
            List<String> tokens = splitWords(line.getText());
            long dur = Math.max(300L, nextMs - line.getTimeMs());
            double span = Math.min(dur * 0.75D, tokens.size() * 330.0D);

            for (int i = 0; i < tokens.size(); i++) {
                long at = (long)(span * i / Math.max(1, tokens.size()));

                for (int k = 0; k < tokens.get(i).length(); k++) {
                    times.add(at);
                }
            }
        }

        long[] out = new long[times.size()];

        for (int i = 0; i < out.length; i++) {
            out[i] = times.get(i);
        }

        return out;
    }

    /** "Above ground"：换算成距离 d 处最多能往下偏多少度（原版 pitch 向下为正） */
    private static float maxPitch(double d) {
        return (float)Math.toDegrees(Math.asin(Math.max(0.0D, Math.min(1.0D, GROUND_MARGIN / d))));
    }

    /** 按像素宽度换行：英文在空格处断，中日韩可以在任意字之间断 */
    private List<String> wrap(String text, int maxWidth) {
        List<String> out = new ArrayList<String>();
        StringBuilder sb = new StringBuilder();
        int lastSpace = -1;

        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            sb.append(c);

            if (c == ' ') {
                lastSpace = sb.length() - 1;
            }

            if (this.strW(sb.toString()) > maxWidth && sb.length() > 1) {
                if (lastSpace > 0) {
                    out.add(sb.substring(0, lastSpace).trim());
                    String rest = sb.substring(lastSpace + 1);
                    sb.setLength(0);
                    sb.append(rest);
                } else {
                    out.add(sb.substring(0, sb.length() - 1).trim());
                    sb.setLength(0);
                    sb.append(c);
                }

                lastSpace = -1;
            }
        }

        if (sb.toString().trim().length() > 0) {
            out.add(sb.toString().trim());
        }

        List<String> filtered = new ArrayList<String>(out.size());

        for (String line : out) {
            if (!line.isEmpty()) {
                filtered.add(line);
            }
        }

        return filtered;
    }

    /* ------------------------------------------------------------------ */
    /*  一句歌词的生成                                                     */
    /* ------------------------------------------------------------------ */

    private Floating spawn(int index, DangoLyricLine line, long nextMs) {
        String text = line.getText();
        long startMs = line.getTimeMs();
        long[] ct = charTimes(line, nextMs);
        List<String> lines = this.wrap(text, WRAP_WIDTH);
        int chars = 0;

        for (String l : lines) {
            chars += l.length();
        }

        long lineDur = Math.max(400L, nextMs - startMs);
        long reveal = Math.min(Math.max(chars * 55L, 250L), (long)(lineDur * 0.6D));
        List<String> tr = Collections.emptyList();

        if (this.translation.getBooleanValue() && line.getTranslation() != null) {
            tr = this.wrap(line.getTranslation(), TRANSLATION_WRAP);
        }

        EntityLivingBase player = this.mc.thePlayer;

        if (player == null) {
            Floating empty = new Floating(index, lines, startMs, reveal, 0.0D, 0.0D, 0.0D, 0.0F, 0.0F, ct);
            empty.translation = tr;
            return empty;
        }

        float yaw = player.rotationYaw + (this.random.nextFloat() * 2.0F - 1.0F) * this.spread.getFloatValue();
        double d = this.distance.getFloatValue();
        float pitch = Math.max(-60.0F, Math.min(30.0F, player.rotationPitch - 3.0F - this.random.nextFloat() * 10.0F));

        if (this.aboveGround.getBooleanValue()) {
            pitch = Math.min(pitch, maxPitch(d));
        }

        double yr = Math.toRadians(yaw);
        double pr = Math.toRadians(pitch);
        double dx = -Math.sin(yr) * Math.cos(pr);
        double dy = -Math.sin(pr);
        double dz = Math.cos(yr) * Math.cos(pr);
        double ex = RenderManager.instance.viewerPosX;
        double ey = RenderManager.instance.viewerPosY;
        double ez = RenderManager.instance.viewerPosZ;
        Floating floating = new Floating(index, lines, startMs, reveal, ex + dx * d, ey + dy * d, ez + dz * d, yaw, pitch, ct);
        floating.translation = tr;
        return floating;
    }

    /* ------------------------------------------------------------------ */
    /*  世界里的绘制（DangoMusic drawWorld / drawAnimated）                */
    /* ------------------------------------------------------------------ */

    private void drawWorld(long pos) {
        this.drawFading(pos);

        if (this.active != null) {
            this.drawOne(this.active, pos, this.appearOf(this.active), 0.0F);
        }

        this.restoreTextState();
    }

    private void drawOne(Floating f, long pos, float alphaMul, float lift) {
        double camX = RenderManager.instance.viewerPosX;
        double camY = RenderManager.instance.viewerPosY;
        double camZ = RenderManager.instance.viewerPosZ;
        double rx = f.x - camX;
        double ry = f.y - camY;
        double rz = f.z - camZ;
        double len = Math.sqrt(rx * rx + ry * ry + rz * rz);

        // 离得太近（走过去 / 疾跑）就沿视线方向把歌词往后推，保持最小距离
        double minD = this.distance.getFloatValue() * 0.6D;

        if (this.keepAway.getBooleanValue() && len > 1.0E-4D && len < minD) {
            double k = minD / len;
            rx *= k;
            ry *= k;
            rz *= k;
            f.x = camX + rx;
            f.y = camY + ry;
            f.z = camZ + rz;
            len = minD;
        }

        float yaw;
        float pitch;

        if (this.facePlayer.getBooleanValue() && len > 1.0E-4D) {
            // 朝向镜头：根据镜头 → 歌词的方向算出转角
            yaw = (float)Math.toDegrees(Math.atan2(-rx, rz));
            pitch = (float)Math.toDegrees(Math.atan2(-ry, Math.sqrt(rx * rx + rz * rz)));
        } else {
            yaw = f.yaw;
            pitch = f.pitch;
        }

        float s = 0.03F * this.scale.getFloatValue() * (this.distance.getFloatValue() / 6.5F);
        // [debug] 第 0 步：把"实际要画的字符串"原样 dump 出来（长度 + 每个 char 的码点）
        if ((++lyricProbeLines % 120) == 0) {
            StringBuilder dump = new StringBuilder("[lyrics] dump lines=" + f.lines.size() + " trans=" + f.translation.size()
                + " elapsed=" + (pos - f.startMs) + " reveal=" + f.revealMs);
            for (String line : f.lines) {
                dump.append(" | LEN=").append(line.length()).append(" '").append(line).append("' cp=");
                for (char c : line.toCharArray()) dump.append(Integer.toHexString(c)).append(',');
            }
            for (String line : f.translation) {
                dump.append(" | TRLEN=").append(line.length()).append(" '").append(line).append("' cp=");
                for (char c : line.toCharArray()) dump.append(Integer.toHexString(c)).append(',');
            }
            System.out.println(dump);
        }
        // [debug] 第 1 步：绘制侧到底画了什么、多淡、在哪
        if ((++lyricProbeDraw % 60) == 0) {
            System.out.println("[lyrics] drawOne alphaMul=" + alphaMul + " dist=" + (int)len + " lines=" + f.lines.size()
                + " scale=" + s + " rgb=" + Integer.toHexString(this.textRgb()) + " cam=" + (int)camX + "," + (int)camY + ","
                + (int)camZ + " at=" + (int)f.x + "," + (int)f.y + "," + (int)f.z + " lifted=" + lift
                + " fadeAge=" + (f.fadeStartNanos == 0L ? -1L : (System.nanoTime() - f.fadeStartNanos) / 1000000L));
        }
        GLCompat.glPushMatrix();
        GLCompat.glTranslated(rx, ry + lift, rz);
        GLCompat.glRotatef(-yaw, 0.0F, 1.0F, 0.0F);
        GLCompat.glRotatef(pitch, 1.0F, 0.0F, 0.0F);
        GLCompat.glScalef(-s, -s, s);

        this.drawAnimated(f.lines, pos - f.startMs, f.revealMs, alphaMul, this.wordPop.getBooleanValue() ? f.charTimes : null);
        this.drawTranslation(f.translation, pos - f.startMs, f.revealMs, alphaMul, f.lines.size() * LINE_HEIGHT / 2.0F + 2.5F, TRANSLATION_SCALE);
        GLCompat.glPopMatrix();
    }

    private void drawFading(long pos) {
        if (NO_FADE) {
            // [临时诊断] 淡出层整条关掉
            this.fading.clear();
            return;
        }

        long now = System.nanoTime();
        List<Floating> remove = new ArrayList<Floating>();

        for (Floating f : this.fading) {
            float t = (now - f.fadeStartNanos) / 1.0E9F;
            float a = 1.0F - t / 0.4F;

            if (a <= 0.0F) {
                remove.add(f);
                continue;
            }

            // [debug] 淡出层：真正的时长（毫秒）+ t + 当前乘数，用来判断"灰字"是不是这一句
            if ((++this.lyricProbeFade % 20) == 0) {
                System.out.println("[lyrics] fade age=" + (now - f.fadeStartNanos) / 1000000L + "ms t=" + t + " a=" + a
                    + " fading=" + this.fading.size() + " text='" + (f.lines.isEmpty() ? "" : f.lines.get(0)) + "'");
            }

            this.drawOne(f, pos, a, t * 0.4F);
        }

        this.fading.removeAll(remove);
    }

    /** 一个要画的字：[rgb] 在排版时就按它在句子里的位置定好了，抖动和动画不会让同一个字变色 */
    private static final class Glyph {
        private final char c;
        private final float x;
        private final float y;
        private final float a;
        private final int k;
        private final int rgb;
        private final float pop;

        private Glyph(char c, float x, float y, float a, int k, int rgb, float pop) {
            this.c = c;
            this.x = x;
            this.y = y;
            this.a = a;
            this.k = k;
            this.rgb = rgb;
            this.pop = pop;
        }
    }

    /** 由 (字序号, 第几帧, 种类) 得到一个固定的 -1..1 随机数 */
    private static float hashRand(int k, long frame, int salt, int seed) {
        int h = k * 73856093 ^ (int)(frame * 19349663L) ^ salt * 83492791 ^ seed;
        h ^= h >>> 13;
        h *= 0x5bd1e995;
        h ^= h >>> 15;
        return (h & 0xFFFF) / 32767.5F - 1.0F;
    }

    /**
     * 低帧率 wiggle：每个字每 1/fps 秒换一个随机的小角度、小错位、小缩放，中间保持不动，
     * 就是 AE 里 posterizeTime(8) + wiggle 的一顿一顿手绘感。
     */
    private void drawGlyphWithWiggle(Glyph g, int seed, long frame, boolean wiggleOn) {
        float amt = this.wiggleAmount.getFloatValue();
        boolean wig = wiggleOn && amt > 0.001F;

        if (!wig && g.pop == 1.0F) {
            this.drawGlyph(g.c, g.x, g.y, g.rgb, g.a, !this.glowPass);
            return;
        }

        float rot = wig ? hashRand(g.k, frame, 1, seed) * 9.0F * amt : 0.0F;
        float dx = wig ? hashRand(g.k, frame, 2, seed) * 0.8F * amt : 0.0F;
        float dy = wig ? hashRand(g.k, frame, 3, seed) * 1.6F * amt : 0.0F;
        float sc = (wig ? 1.0F + hashRand(g.k, frame, 4, seed) * 0.12F * amt : 1.0F) * g.pop;
        float cx = g.x + this.charW(g.c) / 2.0F;
        float cy = g.y + 3.5F;

        // 原来这里用 glPushMatrix/glTranslatef/glRotatef/glScalef/glTranslatef/glPopMatrix
        // （每字符 6 次 GL 调用，而且会打断批次）。现在把变换直接算进顶点坐标，
        // 整行歌词可以合进同一个 glBegin。
        this.drawGlyph(g.c, g.x, g.y, g.rgb, g.a, !this.glowPass, cx, cy, rot, sc, dx, dy);
    }

    /**
     * 画一个字：y 是字的顶部（和 MC 像素字体同一个基准），内部走 {@link CjkFont} 的即时绘制。
     *
     * <p>这里刻意不碰 {@code mc.fontRendererObj}：那个 FontRenderer 会把每一条 (文字, 颜色, 阴影)
     * 缓存成 display list，逐字 + 每帧变化的 alpha 会把它撑爆（之前在日文歌词上直接 OOM）。
     * CjkFont 是即时模式，画完什么都不留。
     */
    private void drawGlyph(char c, float x, float y, int rgb, float a, boolean shadow) {
        this.drawGlyph(c, x, y, rgb, a, shadow, 0.0F, 0.0F, 0.0F, 1.0F, 0.0F, 0.0F);
    }

    /**
     * 画一个字，可带 2D 变换（绕 px,py 旋转 rot、缩放 sc、平移 dx,dy）。
     * 变换在 {@link CjkFont#drawCharTransformed} 里直接算进顶点，不走 GL 矩阵栈。
     */
    private void drawGlyph(char c, float x, float y, int rgb, float a, boolean shadow, float px, float py, float rot, float sc, float dx, float dy) {
        if (NO_FADE) {
            a = 1.0F;   // [临时诊断] 不管上游算出来多淡，一律不透明
        }

        if (a <= 0.02F || c == ' ' || c == '\u3000') {
            return;
        }

        float r = ((rgb >> 16) & 0xFF) / 255.0F;
        float g = ((rgb >> 8) & 0xFF) / 255.0F;
        float b = (rgb & 0xFF) / 255.0F;
        float baseline = y + 7.6F;

        // [debug] 第 1 步：字实际用的 alpha / 颜色 / 当时的 GL 状态
        if ((++lyricProbeGlyph % 60) == 0) {
            java.nio.FloatBuffer cur = org.lwjgl.BufferUtils.createFloatBuffer(4);
            GLCompat.glGetFloat(0x0B00 /* GL_CURRENT_COLOR */, cur);
            GLCompat.glActiveTexture(OpenGlHelper.lightmapTexUnit);
            boolean unit1 = GLCompat.glIsEnabled(GL11.GL_TEXTURE_2D);
            int unit1Tex = GLCompat.glGetInteger(0x8069 /* GL_TEXTURE_BINDING_2D */);
            GLCompat.glActiveTexture(OpenGlHelper.defaultTexUnit);
            System.out.println("[lyrics] glyph drawn=" + lyricProbeGlyph + " a=" + a + " rgb=" + Integer.toHexString(rgb)
                + " curColor=" + cur.get(0) + "," + cur.get(1) + "," + cur.get(2) + "," + cur.get(3)
                + " lighting=" + GLCompat.glIsEnabled(GL11.GL_LIGHTING)
                + " unit1Tex2d=" + unit1 + " unit1Tex=" + unit1Tex
                + " colorMaterial=" + GLCompat.glIsEnabled(GL11.GL_COLOR_MATERIAL)
                + " blend=" + yt.ren.astatine.render.GL.blendValue(0) + "/" + yt.ren.astatine.render.GL.blendValue(1)
                + " alphaTest=" + GLCompat.glIsEnabled(0x3000) + " depthTest=" + GLCompat.glIsEnabled(0x0B71)
                + " tex2d=" + GLCompat.glIsEnabled(0x0DE1));
        }

        if (shadow) {
            GLCompat.glColor4f(0.0F, 0.0F, 0.0F, 0.45F * a);
            CjkFont.drawCharTransformed(c, x + 0.6F, baseline + 0.6F, LYRIC_SIZE, CjkFont.LYRIC, px, py, rot, sc, dx, dy);
        }

        GLCompat.glColor4f(r, g, b, a);
        CjkFont.drawCharTransformed(c, x, baseline, LYRIC_SIZE, CjkFont.LYRIC, px, py, rot, sc, dx, dy);
    }

    /**
     * 逐字出现：每个字按顺序在 revealMs 内依次淡入并从下往上浮起一点；
     * 发光由 {@link DeepGlow} 另外做（先把字画到发光画布上），这里只画字本身。
     */
    private void drawAnimated(List<String> lines, long elapsedMs, long revealMs, float alphaMul, long[] charTimes) {
        boolean flashMode = charTimes != null && charTimes.length > 0;
        int n = 0;
        int total = 0;
        int k = 0;

        for (String line : lines) {
            total += line.length();
        }

        if (total < 1) {
            total = 1;
        }

        float y = -(lines.size() * LINE_HEIGHT) / 2.0F;
        List<Glyph> glyphs = new ArrayList<Glyph>();
        int baseRgb = this.textRgb();

        for (String line : lines) {
            float lineW = this.strW(line);
            float x = -lineW / 2.0F;

            for (int i = 0; i < line.length(); i++) {
                char c = line.charAt(i);
                int rgb = this.charRgb(x + lineW / 2.0F + this.charW(c) / 2.0F, lineW, baseRgb);

                if (flashMode && !Character.isWhitespace(c)) {
                    // 按字闪出：到了这个字的时间，整个字一下子出现，先放大再弹回原大小
                    long at = charTimes[Math.min(n, charTimes.length - 1)];
                    n++;
                    float t = (elapsedMs - at) / 160.0F;

                    if (t >= 0.0F || NO_FADE) {
                        float a = Math.max(0.0F, Math.min(1.0F, t * 3.0F)) * alphaMul;
                        float back = Math.max(0.0F, Math.min(1.0F, 1.0F - t));
                        float pop = 1.0F + 0.55F * back * back;

                        if (a > 0.02F || NO_FADE) {
                            glyphs.add(new Glyph(c, x, y, a, k, rgb, pop));
                        }
                    }
                } else if (!flashMode) {
                    float appearAt = (float)k / total * revealMs;
                    float a = Math.max(0.0F, Math.min(1.0F, (elapsedMs - appearAt) / 180.0F));
                    a = a * a * (3.0F - 2.0F * a);   // smoothstep
                    float alpha = a * alphaMul;

                    if ((alpha > 0.02F || NO_FADE) && !Character.isWhitespace(c)) {
                        glyphs.add(new Glyph(c, x, y + (1.0F - a) * 5.0F, alpha, k, rgb, 1.0F));
                    }
                }

                x += this.charW(c);
                k++;
            }

            y += LINE_HEIGHT;
        }

        if (glyphs.isEmpty()) {
            return;
        }

        // [debug] 逐字 alpha 分布：判断"灰"到底是 ①还没到时间 ②淡入中 ③整句淡出 ④渲染真的压暗了
        if ((++this.lyricProbeAlpha % 40) == 0) {
            float lo = 1.0F, hi = 0.0F, sum = 0.0F;
            int dim = 0;

            for (Glyph g : glyphs) {
                lo = Math.min(lo, g.a);
                hi = Math.max(hi, g.a);
                sum += g.a;

                if (g.a < 0.995F) {
                    dim++;
                }
            }

            StringBuilder times = new StringBuilder();

            if (charTimes == null) {
                times.append("null");
            } else {
                times.append('[');

                for (int i = 0; i < Math.min(10, charTimes.length); i++) {
                    if (i > 0) {
                        times.append(',');
                    }

                    times.append(charTimes[i]);
                }

                times.append("] n=").append(charTimes.length);
            }

            System.out.println("[lyrics] alpha n=" + glyphs.size() + " min=" + lo + " avg=" + (sum / glyphs.size())
                + " max=" + hi + " dim=" + dim + " mul=" + alphaMul + " elapsed=" + elapsedMs + " reveal=" + revealMs
                + " times=" + times);
        }

        int seed = lines.hashCode();
        long frame = System.currentTimeMillis() * Math.max(1, this.wiggleFps.getIntValue()) / 1000L;
        boolean wig = this.wiggle.getBooleanValue();

        // 整行合进一次 glBegin：批处理内只写顶点，换纹理页时才 flush。
        CjkFont.beginBatch();

        for (Glyph g : glyphs) {
            this.drawGlyphWithWiggle(g, seed, frame, wig);
        }

        CjkFont.endBatch();
    }

    /**
     * 翻译：画在原文下面，字小一点、淡一点；逐字淡入。
     * 和原文用同一个位置和朝向，发光层也会画到。
     */
    private void drawTranslation(List<String> lines, long elapsedMs, long revealMs, float alphaMul, float top, float scale) {
        if (lines == null || lines.isEmpty() || !this.translation.getBooleanValue()) {
            return;
        }

        boolean animate = this.translationAnimation.getBooleanValue();
        boolean wig = this.translationWiggle.getBooleanValue();
        int baseRgb = this.translationRgb();
        int total = 0;
        int k = 0;

        for (String line : lines) {
            total += line.length();
        }

        if (total < 1) {
            total = 1;
        }

        int seed = lines.hashCode();
        long frame = System.currentTimeMillis() * Math.max(1, this.wiggleFps.getIntValue()) / 1000L;
        GLCompat.glPushMatrix();
        GLCompat.glTranslatef(0.0F, top, 0.0F);
        GLCompat.glScalef(scale, scale, 1.0F);
        List<Glyph> glyphs = new ArrayList<Glyph>();
        float y = 0.0F;

        for (String line : lines) {
            float lineW = this.strW(line);
            float x = -lineW / 2.0F;

            for (int i = 0; i < line.length(); i++) {
                char c = line.charAt(i);
                int rgb = this.charRgb(x + lineW / 2.0F + this.charW(c) / 2.0F, lineW, baseRgb);
                float a;

                if (animate) {
                    float appearAt = 120.0F + (float)k / total * revealMs;
                    float t = Math.max(0.0F, Math.min(1.0F, (elapsedMs - appearAt) / 180.0F));
                    t = t * t * (3.0F - 2.0F * t);
                    a = t;
                } else {
                    float t = Math.max(0.0F, Math.min(1.0F, (elapsedMs - 120L) / 260.0F));
                    t = t * t * (3.0F - 2.0F * t);
                    a = t;
                }

                float alpha = NO_FADE ? 1.0F : a * alphaMul * 0.85F;

                if ((alpha > 0.02F || NO_FADE) && !Character.isWhitespace(c)) {
                    glyphs.add(new Glyph(c, x, y, alpha, 1000 + k, rgb, 1.0F));
                }

                x += this.charW(c);
                k++;
            }

            y += LINE_HEIGHT;
        }

        CjkFont.beginBatch();

        for (Glyph g : glyphs) {
            this.drawGlyphWithWiggle(g, seed, frame, wig);
        }

        CjkFont.endBatch();

        GLCompat.glPopMatrix();
    }

    /* ------------------------------------------------------------------ */
    /*  颜色                                                               */
    /* ------------------------------------------------------------------ */

    /** 整句一个颜色时用的颜色（自定义颜色的 RGB） */
    private int textRgb() {
        return this.textColor.getColorValue() & 0xFFFFFF;
    }

    private int translationRgb() {
        return this.translationColor.getColorValue() & 0xFFFFFF;
    }

    /**
     * 一个字的颜色：[center] 是这个字的中心离行首多远，[width] 是整行宽。
     * 彩虹按位置铺开色相再随时间流动；其他情况整句一个颜色 [base]。
     */
    private int charRgb(float center, float width, int base) {
        if (!COLORS_RAINBOW.equals(this.lyricColors.getStringValue())) {
            return base;
        }

        float u = width > 0.0F ? Math.max(0.0F, Math.min(1.0F, center / width)) : 0.5F;
        float hue = ((u * RAINBOW_SPAN + this.rainbowPhase) % 1.0F + 1.0F) % 1.0F;
        return java.awt.Color.HSBtoRGB(hue, 0.55F, 1.0F) & 0xFFFFFF;
    }

    /* ------------------------------------------------------------------ */
    /*  不跑出屏幕（DangoMusic keepOnScreen）                              */
    /* ------------------------------------------------------------------ */

    private static double wrapDegrees(double d) {
        double v = d % 360.0D;

        if (v >= 180.0D) {
            v -= 360.0D;
        }

        if (v < -180.0D) {
            v += 360.0D;
        }

        return v;
    }

    /**
     * "Stay on screen"：歌词（连同字的宽度）超出视野时，沿着离视线最近的方向滑回屏幕边上。
     * 用视线方向的偏角（左右 / 上下）判断，视野大小按 FOV 和窗口宽高比算；离镜头的距离不变。
     *
     * <p>往回拉用的是"临界阻尼弹簧"：有速度、会慢慢加速和减速，不会一碰到边就突然开始动。
     * "Above ground" 的最低高度也算成一个边界交给同一个弹簧。
     */
    private void keepOnScreen() {
        long now = System.nanoTime();
        double dt = this.keepNanos == 0L ? 0.016D : Math.max(0.0D, Math.min(0.1D, (now - this.keepNanos) / 1.0E9D));
        this.keepNanos = now;

        if (!this.stayOnScreen.getBooleanValue()) {
            this.lastCamX = Double.NaN;
        }

        EntityLivingBase player = this.mc.thePlayer;

        if (player == null) {
            return;
        }

        if (!this.stayOnScreen.getBooleanValue() && !this.aboveGround.getBooleanValue()) {
            return;
        }

        float partial = this.mc.timer.renderPartialTicks;
        float viewYaw = player.prevRotationYaw + (player.rotationYaw - player.prevRotationYaw) * partial;
        float viewPitch = player.prevRotationPitch + (player.rotationPitch - player.prevRotationPitch) * partial;
        double camX = RenderManager.instance.viewerPosX;
        double camY = RenderManager.instance.viewerPosY;
        double camZ = RenderManager.instance.viewerPosZ;
        double carryX = 0.0D;
        double carryY = 0.0D;
        double carryZ = 0.0D;

        // 移动得快（鞘翅、骑马、矿车）时歌词跟着一起走：只靠转角度的弹簧追不上，会被甩出屏幕。
        if (!Double.isNaN(this.lastCamX) && dt > 0.0D) {
            double mx = camX - this.lastCamX;
            double my = camY - this.lastCamY;
            double mz = camZ - this.lastCamZ;
            double moved = Math.sqrt(mx * mx + my * my + mz * mz);

            // 一帧走了 50 格以上是传送 / 换维度：不跟
            if (moved < 50.0D) {
                double carry = Math.max(0.0D, Math.min(1.0D, (moved / dt - 8.0D) / 6.0D));
                carryX = mx * carry;
                carryY = my * carry;
                carryZ = mz * carry;
            }
        }

        this.lastCamX = camX;
        this.lastCamY = camY;
        this.lastCamZ = camZ;
        double maxDist = this.distance.getFloatValue() * 2.0D;

        if (this.aboveGround.getBooleanValue()) {
            double target = camY - GROUND_MARGIN;

            if (Double.isNaN(this.groundFloor)) {
                this.groundFloor = target;
            } else {
                double tau = target > this.groundFloor ? 0.3D : 0.15D;
                this.groundFloor = this.groundFloor + (target - this.groundFloor) * (1.0D - Math.exp(-dt / tau));
            }
        } else {
            this.groundFloor = Double.NaN;
        }

        double vHalf = this.mc.gameSettings.fovSetting / 2.0D;
        double aspect = this.mc.displayWidth / (double)Math.max(1, this.mc.displayHeight);
        double hHalf = Math.toDegrees(Math.atan(Math.tan(Math.toRadians(vHalf)) * aspect));
        double s = 0.03D * this.scale.getFloatValue() * (this.distance.getFloatValue() / 6.5D);

        if (this.active != null) {
            this.follow(this.active, camX, camY, camZ, dt, carryX, carryY, carryZ, maxDist, vHalf, hHalf, viewYaw, viewPitch, s);
        }

        for (Floating f : this.fading) {
            this.follow(f, camX, camY, camZ, dt, carryX, carryY, carryZ, maxDist, vHalf, hHalf, viewYaw, viewPitch, s);
        }
    }

    private void follow(
        Floating f,
        double camX,
        double camY,
        double camZ,
        double dt,
        double carryX,
        double carryY,
        double carryZ,
        double maxDist,
        double vHalf,
        double hHalf,
        float viewYaw,
        float viewPitch,
        double s
    ) {
        f.x += carryX;
        f.y += carryY;
        f.z += carryZ;
        double rx = f.x - camX;
        double ry = f.y - camY;
        double rz = f.z - camZ;
        double len = Math.sqrt(rx * rx + ry * ry + rz * rz);

        if (len < 1.0E-4D) {
            return;
        }

        // 离得太远（被甩下、传送）：沿原方向拉回设定距离的两倍以内
        if (len > maxDist) {
            double k = maxDist / len;
            rx *= k;
            ry *= k;
            rz *= k;
            len = maxDist;
            f.x = camX + rx;
            f.y = camY + ry;
            f.z = camZ + rz;
        }

        if (!this.stayOnScreen.getBooleanValue()) {
            return;
        }

        // 字本身占的角度：留出一半宽 / 高，再多留 2 度边距
        float maxLineW = 0.0F;

        for (String line : f.lines) {
            maxLineW = Math.max(maxLineW, this.strW(line));
        }

        for (String line : f.translation) {
            maxLineW = Math.max(maxLineW, this.strW(line) * TRANSLATION_SCALE);
        }

        double rows = f.lines.size() + f.translation.size() * TRANSLATION_SCALE * 2.0D;
        double halfW = Math.toDegrees(Math.atan2(maxLineW * s / 2.0D, len));
        double halfH = Math.toDegrees(Math.atan2(rows * LINE_HEIGHT * s / 2.0D, len));
        double hLim = Math.max(0.0D, hHalf - halfW - 2.0D);
        double vLim = Math.max(0.0D, vHalf - halfH - 2.0D);
        double curYaw = Math.toDegrees(Math.atan2(-rx, rz));
        double curPitch = Math.toDegrees(Math.asin(Math.max(-1.0D, Math.min(1.0D, -ry / len))));
        double dYaw = wrapDegrees(curYaw - viewYaw);
        double dPitch = curPitch - viewPitch;

        // 往下最多到哪：屏幕下边，以及（Above ground）不低于地面高度，哪个更靠上用哪个
        double lowLim = vLim;

        if (!Double.isNaN(this.groundFloor)) {
            double floorPitch = Math.toDegrees(Math.asin(Math.max(-1.0D, Math.min(1.0D, (camY - this.groundFloor) / len))));
            lowLim = Math.min(lowLim, floorPitch - viewPitch);
        }

        double tYaw = Math.max(-hLim, Math.min(hLim, dYaw));
        double tPitch = lowLim >= -vLim ? Math.max(-vLim, Math.min(lowLim, dPitch)) : lowLim;

        // 偏出去多少（在边界以内就是 0）
        double eYaw = dYaw - tYaw;
        double ePitch = dPitch - tPitch;

        if (eYaw == 0.0D && ePitch == 0.0D && Math.abs(f.vYaw) < 0.05D && Math.abs(f.vPitch) < 0.05D) {
            f.vYaw = 0.0D;
            f.vPitch = 0.0D;
            return;
        }

        // 临界阻尼弹簧，分成小步算（帧率低时也稳定）
        double moveYaw = 0.0D;
        double movePitch = 0.0D;
        double left = dt;

        while (left > 1.0E-6D) {
            double h = Math.min(left, 1.0D / 240.0D);
            left -= h;
            f.vYaw += (-SPRING * SPRING * (eYaw - moveYaw) - 2.0D * SPRING * f.vYaw) * h;
            f.vPitch += (-SPRING * SPRING * (ePitch - movePitch) - 2.0D * SPRING * f.vPitch) * h;
            moveYaw += f.vYaw * h;
            movePitch += f.vPitch * h;
        }

        double newYaw = curYaw + moveYaw;
        double newPitch = Math.max(-89.0D, Math.min(89.0D, curPitch + movePitch));
        double yr = Math.toRadians(newYaw);
        double pr = Math.toRadians(newPitch);
        f.x = camX - Math.sin(yr) * Math.cos(pr) * len;
        f.y = camY - Math.sin(pr) * len;
        f.z = camZ + Math.cos(yr) * Math.cos(pr) * len;
        // 不朝向镜头时，字的朝向跟着一起转，免得斜着看
        f.yaw = (float)(f.yaw + wrapDegrees(newYaw - curYaw));
        f.pitch = (float)Math.max(-90.0D, Math.min(90.0D, f.pitch + (newPitch - curPitch)));
    }

    /* ------------------------------------------------------------------ */
    /*  POV 模式（原 LyricsHud 的绘制）                                    */
    /* ------------------------------------------------------------------ */

    private void renderPov(ScaledResolution resolution) {
        int index = this.currentIndex();
        DangoLyricLine line = this.lyrics.line(index);

        if (line == null) {
            return;
        }

        if (index != this.lastLineIndex) {
            this.lastLineIndex = index;
            this.lineChangedAt = System.currentTimeMillis();
        }

        long sinceChange = System.currentTimeMillis() - this.lineChangedAt;
        float fade = Math.min(1.0F, sinceChange / 220.0F);
        float slide = (1.0F - fade) * 3.0F;
        float baseScale = this.scale.getFloatValue();
        float gap = 12.0F * baseScale;
        int contextLines = this.context.getIntValue();
        float centerX = resolution.getScaledWidth() * (this.positionX.getIntValue() / 100.0F);
        float centerY = resolution.getScaledHeight() * (this.positionY.getIntValue() / 100.0F);

        for (int i = contextLines; i >= 1; i--) {
            DangoLyricLine previous = this.lyrics.line(index - i);

            if (previous == null) {
                continue;
            }

            this.drawCentered(previous.getText(), centerX, centerY - i * gap, baseScale * (1.0F - i * 0.10F), 0xFF6E6E6E);
        }

        int currentColor = blend(0xFF7A7A7A, 0xFFFFFFFF, fade);
        this.drawCentered(line.getText(), centerX, centerY + slide, baseScale * 1.35F, currentColor);

        for (int i = 1; i <= contextLines; i++) {
            DangoLyricLine next = this.lyrics.line(index + i);

            if (next == null) {
                continue;
            }

            this.drawCentered(next.getText(), centerX, centerY + i * gap, baseScale * (1.0F - i * 0.08F), 0xFF9C9C9C);
        }

        if (this.translation.getBooleanValue() && line.getTranslation() != null) {
            this.drawCentered(line.getTranslation(), centerX, centerY + 14.0F * baseScale, baseScale * 0.75F, 0xFFB0B0B0);
        }
    }

    private static int blend(int from, int to, float ratio) {
        int r = (int)(((from >> 16) & 0xFF) + (((to >> 16) & 0xFF) - ((from >> 16) & 0xFF)) * ratio);
        int g = (int)(((from >> 8) & 0xFF) + (((to >> 8) & 0xFF) - ((from >> 8) & 0xFF)) * ratio);
        int b = (int)((from & 0xFF) + ((to & 0xFF) - (from & 0xFF)) * ratio);
        return 0xFF000000 | r << 16 | g << 8 | b;
    }

    private void drawCentered(String text, float centerX, float y, float textScale, int color) {
        GLCompat.glPushMatrix();
        GLCompat.glTranslatef(centerX, y, 0.0F);
        GLCompat.glScalef(textScale, textScale, 1.0F);
        this.mc.fontRendererObj.drawString(text, -this.mc.fontRendererObj.getStringWidth(text) / 2.0F, 0.0F, color, true);
        GLCompat.glPopMatrix();
    }
}
