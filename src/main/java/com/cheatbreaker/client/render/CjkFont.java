package com.cheatbreaker.client.render;

import yt.ren.astatine.render.GLCapabilities;

import yt.ren.astatine.compat.GLCompat;

import com.cheatbreaker.client.util.Logging;
import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.GraphicsEnvironment;
import java.awt.RenderingHints;
import java.awt.font.FontRenderContext;
import java.awt.font.GlyphVector;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferByte;
import java.awt.geom.Rectangle2D;
import java.io.File;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.EXTFramebufferObject;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL30;

/**
 * 移植自 DangoMusic {@code legacy/src/main/kotlin/me/sorihiko/dango/font/CjkFont.kt}。
 *
 * <p>中日韩文字 / 符号字体：用系统自带字体（微软雅黑 → 日文 / 韩文字体 → Segoe UI Symbol），
 * 遇到没见过的字才现场画出来，塞进 1024×1024 的贴图页里（满了开新页），之后直接复用。
 * 不需要打包任何字体文件。
 *
 * <p>为什么歌词要用它而不是 {@code mc.fontRendererObj}：这个客户端的 FontRenderer 带一层
 * {@code CachedString} + {@code glGenLists} 的缓存，逐字绘制 + 每帧变化的 alpha 会往缓存里塞
 * 上万条 display list，切到日文歌词时直接 OOM。这里全部是即时模式（glBegin/glVertex），
 * 画完什么都不留 —— 和 DangoMusic 在 1.8.9 上跑的是同一条路。
 *
 * <p>只能在渲染线程调用；投影矩阵、颜色、混合由调用方负责。
 */
public final class CjkFont {

    /** 样式：普通 / 粗体 / 海报体（文闪用） */
    public static final int PLAIN = 0;
    public static final int BOLD = 1;
    public static final int DISPLAY = 2;
    /** 歌词：平滑字体 */
    public static final int LYRIC = 3;

    private static final int PAGE = 1024;
    private static final int PAD = 4;

    /** 字形贴图里的字号（像素），屏幕上按需缩放 */
    private static float baseOf(int style) {
        return style == DISPLAY ? 96.0F : 48.0F;
    }

    public static final class Glyph {
        public final int page;
        public final float u0;
        public final float v0;
        public final float u1;
        public final float v1;
        /** 以下单位都是 base 字号下的像素 */
        public final float w;
        public final float h;
        public final float left;
        public final float top;
        public final float adv;
        public final float base;

        private Glyph(int page, float u0, float v0, float u1, float v1, float w, float h, float left, float top, float adv, float base) {
            this.page = page;
            this.u0 = u0;
            this.v0 = v0;
            this.u1 = u1;
            this.v1 = v1;
            this.w = w;
            this.h = h;
            this.left = left;
            this.top = top;
            this.adv = adv;
            this.base = base;
        }
    }

    private static final List<String> DISPLAY_FAMILIES = Arrays.asList(
        "Impact", "Anton", "Bebas Neue", "Arial Black", "Segoe UI Black"
    );

    private static final List<String> FAMILIES = Arrays.asList(
        "Microsoft YaHei UI", "Microsoft YaHei", "PingFang SC",
        "Yu Gothic UI", "Meiryo UI", "Meiryo",
        "Malgun Gothic",
        "Noto Sans CJK SC", "Source Han Sans SC", "SimHei", "MS Gothic",
        "Segoe UI Symbol", "Segoe UI", "Arial Unicode MS"
    );

    private static final FontRenderContext FRC = new FontRenderContext(null, true, true);
    private static final List<Font>[] FONT_LISTS = new List[4];
    private static final Map<Integer, Glyph> GLYPHS = new HashMap<Integer, Glyph>();
    private static final List<Integer> PAGES = new ArrayList<Integer>();

    /** [debug] 图集页数（歌词排查用，结案删）。 */
    public static int pageCount() {
        return PAGES.size();
    }

    /** [debug] 第 index 页的纹理 id / 图集游标 / 已缓存字形数。 */
    public static String debugState() {
        return "page=" + PAGE + " px=" + px + " py=" + py + " rowH=" + rowH + " pages=" + PAGES.size() + " glyphs="
            + GLYPHS.size() + " ids=" + PAGES;
    }

    /** [debug] 绑定某个图集页（同 bindPage，但对外）。 */
    public static void bindPageDebug(int index) {
        if (index >= 0 && index < PAGES.size()) bindPage(index);
    }

    /** [debug] 单个字形的字段（歌词排查用，结案删）。 */
    public static String glyphDebug(char c, int style) {
        Glyph g = glyph(c, style);
        if (g == null) return "null";
        return "page=" + g.page + " u=" + g.u0 + ".." + g.u1 + " v=" + g.v0 + ".." + g.v1 + " w=" + g.w + " h=" + g.h
            + " left=" + g.left + " top=" + g.top + " adv=" + g.adv + " base=" + g.base;
    }

    /** [debug] 第 index 页的纹理 id（-1 = 没有这一页）。 */
    public static int pageId(int index) {
        return index >= 0 && index < PAGES.size() ? PAGES.get(index) : -1;
    }
    private static final List<Boolean> DIRTY = new ArrayList<Boolean>();

    private static int px = PAD;
    private static int py = PAD;
    private static int rowH = 0;

    private static Set<String> available;
    private static List<Font> fileFonts;

    private CjkFont() {
    }

    private static Set<String> availableFamilies() {
        if (available == null) {
            Set<String> names = new HashSet<String>();

            try {
                String[] list = GraphicsEnvironment.getLocalGraphicsEnvironment().getAvailableFontFamilyNames(Locale.ENGLISH);

                for (String name : list) {
                    names.add(name.toLowerCase(Locale.ROOT));
                }
            } catch (Throwable throwable) {
                Logging.warnTagged("Lyrics", "font family lookup failed: %s", throwable);
            }

            available = names;
        }

        return available;
    }

    private static List<Font> fonts(int style) {
        if (FONT_LISTS[style] != null) {
            return FONT_LISTS[style];
        }

        float base = baseOf(style);
        int awtStyle = style == PLAIN ? Font.PLAIN : Font.BOLD;
        List<Font> list = new ArrayList<Font>();
        Set<String> names = availableFamilies();

        if (style == DISPLAY) {
            for (String family : DISPLAY_FAMILIES) {
                if (names.contains(family.toLowerCase(Locale.ROOT))) {
                    list.add(new Font(family, Font.PLAIN, 1).deriveFont(base));
                }
            }
        }

        for (String family : FAMILIES) {
            if (names.contains(family.toLowerCase(Locale.ROOT))) {
                list.add(new Font(family, awtStyle, 1).deriveFont(base));
            }
        }

        boolean cjk = false;

        for (Font font : list) {
            if (font.canDisplay('中')) {
                cjk = true;
                break;
            }
        }

        if (!cjk) {
            for (Font font : fileFonts()) {
                list.add(font.deriveFont(awtStyle, base));
            }
        }

        // Java 的逻辑字体在 Windows 上会映射到系统的中文字体，作为最后的兜底
        list.add(new Font(Font.DIALOG, awtStyle, 1).deriveFont(base));
        FONT_LISTS[style] = list;

        if (!cjk && fileFonts().isEmpty()) {
            Logging.warnTagged("Lyrics", "no CJK system font found; lyrics may show as boxes");
        }

        return list;
    }

    /** 按名字认出来的中文字体文件，越靠前越好 */
    private static final List<String> FILE_HINTS = Arrays.asList(
        "notosanscjk", "notosanssc", "notosanshans", "sourcehansans", "misans", "harmonyos_sans_sc",
        "hyqihei", "droidsansfallback", "wqy", "cjk", "fallback", "msyh", "simhei"
    );

    private static List<File> fontDirs() {
        List<File> dirs = new ArrayList<File>();
        dirs.add(new File("/system/fonts"));
        dirs.add(new File("/usr/share/fonts"));
        dirs.add(new File(System.getProperty("user.home", "") + "/.fonts"));
        String windir = System.getenv("WINDIR");

        if (windir != null) {
            dirs.add(new File(windir, "Fonts"));
        }

        String localAppData = System.getenv("LOCALAPPDATA");

        if (localAppData != null) {
            dirs.add(new File(localAppData + "/Microsoft/Windows/Fonts"));
        }

        return dirs;
    }

    /** 找不到任何能显示中文的系统字体时，直接从字体目录加载字体文件（只找一次） */
    private static synchronized List<Font> fileFonts() {
        if (fileFonts != null) {
            return fileFonts;
        }

        List<File> files = new ArrayList<File>();

        for (File dir : fontDirs()) {
            scanFonts(dir, 0, files);
        }

        files.sort((a, b) -> {
            int ha = hintIndex(a.getName().toLowerCase(Locale.ROOT));
            int hb = hintIndex(b.getName().toLowerCase(Locale.ROOT));

            if (ha != hb) {
                return ha - hb;
            }

            return a.getName().compareTo(b.getName());
        });

        List<Font> out = new ArrayList<Font>();

        for (File file : files) {
            if (out.size() >= 2) {
                break;
            }

            try {
                Font font = Font.createFont(Font.TRUETYPE_FONT, file);

                if (font.canDisplay('中')) {
                    out.add(font);
                }
            } catch (Throwable ignored) {
                // 这个字体文件读不了就下一个
            }
        }

        fileFonts = out;
        return out;
    }

    private static int hintIndex(String name) {
        for (int i = 0; i < FILE_HINTS.size(); i++) {
            if (name.contains(FILE_HINTS.get(i))) {
                return i;
            }
        }

        return FILE_HINTS.size();
    }

    private static void scanFonts(File dir, int depth, List<File> out) {
        File[] list = dir.listFiles();

        if (list == null) {
            return;
        }

        for (File file : list) {
            String name = file.getName().toLowerCase(Locale.ROOT);

            if (file.isDirectory()) {
                if (depth < 3) {
                    scanFonts(file, depth + 1, out);
                }
            } else if ((name.endsWith(".ttf") || name.endsWith(".otf") || name.endsWith(".ttc")) && hintIndex(name) < FILE_HINTS.size()) {
                out.add(file);
            }
        }
    }

    public static Glyph glyph(char c, int style) {
        int key = c * 4 + style;
        Glyph cached = GLYPHS.get(key);

        if (cached != null) {
            return cached;
        }

        Glyph glyph;

        try {
            glyph = render(c, style);
        } catch (Throwable throwable) {
            glyph = null;
        }

        GLYPHS.put(key, glyph);
        return glyph;
    }

    public static float width(String text, float size, int style) {
        float w = 0.0F;

        for (int i = 0; i < text.length(); i++) {
            Glyph glyph = glyph(text.charAt(i), style);

            if (glyph == null) {
                continue;
            }

            w += glyph.adv * size / glyph.base;
        }

        return w;
    }

    public static float charWidth(char c, float size, int style) {
        Glyph glyph = glyph(c, style);

        if (glyph == null) {
            return 0.0F;
        }

        return glyph.adv * size / glyph.base;
    }

    private static Glyph render(char c, int style) {
        float base = baseOf(style);
        Font font = null;

        for (Font candidate : fonts(style)) {
            if (candidate.canDisplay(c)) {
                font = candidate;
                break;
            }
        }

        if (font == null) {
            return null;
        }

        GlyphVector gv = font.createGlyphVector(FRC, new char[]{c});
        float adv = gv.getGlyphMetrics(0).getAdvanceX();
        Rectangle2D bounds = gv.getVisualBounds();

        if (bounds.getWidth() <= 0.0D || bounds.getHeight() <= 0.0D) {
            // 空格之类：没有可见部分，只占位置
            return new Glyph(-1, 0.0F, 0.0F, 0.0F, 0.0F, 0.0F, 0.0F, 0.0F, 0.0F, adv, base);
        }

        int left = (int)Math.floor(bounds.getX()) - 1;
        int top = (int)Math.floor(bounds.getY()) - 1;
        int w = (int)Math.ceil(bounds.getX() + bounds.getWidth()) + 1 - left;
        int h = (int)Math.ceil(bounds.getY() + bounds.getHeight()) + 1 - top;

        if (w > PAGE - PAD * 2 || h > PAGE - PAD * 2) {
            return null;
        }

        if (PAGES.isEmpty()) {
            newPage();
        }

        if (px + w + PAD > PAGE) {
            px = PAD;
            py += rowH + PAD;
            rowH = 0;
        }

        if (py + h + PAD > PAGE) {
            newPage();
        }

        BufferedImage image = new BufferedImage(w, h, BufferedImage.TYPE_BYTE_GRAY);
        Graphics2D g = image.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_ON);
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
        g.setColor(Color.WHITE);
        g.drawGlyphVector(gv, -left, -top);
        g.dispose();

        int page = PAGES.size() - 1;
        upload(PAGES.get(page), px, py, w, h, ((DataBufferByte)image.getRaster().getDataBuffer()).getData());
        DIRTY.set(page, Boolean.TRUE);

        Glyph glyph = new Glyph(
            page,
            (float)px / PAGE, (float)py / PAGE,
            (float)(px + w) / PAGE, (float)(py + h) / PAGE,
            w, h,
            left, top,
            adv, base
        );
        px += w + PAD;
        rowH = Math.max(rowH, h);
        return glyph;
    }

    /* ------------------------------------------------------------------ */
    /*  贴图                                                               */
    /* ------------------------------------------------------------------ */

    private static Boolean canMipmap;

    private static boolean canMipmap() {
        if (canMipmap == null) {
            try {
                org.lwjgl.opengl.ContextCapabilities caps = GLCapabilities.getCapabilities();
                canMipmap = caps.OpenGL30 || caps.GL_EXT_framebuffer_object;
            } catch (Throwable throwable) {
                canMipmap = Boolean.FALSE;
            }
        }

        return canMipmap.booleanValue();
    }

    private static void genMipmap() {
        if (GLCapabilities.getCapabilities().OpenGL30) {
            GLCompat.glGenerateMipmap(GL11.GL_TEXTURE_2D);
        } else {
            EXTFramebufferObject.glGenerateMipmapEXT(GL11.GL_TEXTURE_2D);
        }
    }

    private static void newPage() {
        int prev = GLCompat.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        int id = GLCompat.glGenTextures();
        GLCompat.glBindTexture(GL11.GL_TEXTURE_2D, id);
        // 白色 RGB + 字形透明度：不管当前的纹理环境是什么模式，颜色都由顶点颜色决定，不会变黑
        ByteBuffer zero = BufferUtils.createByteBuffer(PAGE * PAGE * 4);
        GLCompat.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA8, PAGE, PAGE, 0, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, zero);
        GLCompat.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_LINEAR);
        GLCompat.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE);
        GLCompat.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE);

        if (canMipmap()) {
            // 缩小显示时用多级纹理，字不会发虚闪烁；只到第 2 级，避免相邻字形串色
            GLCompat.glTexParameteri(GL11.GL_TEXTURE_2D, GL12.GL_TEXTURE_MAX_LEVEL, 2);
            GLCompat.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR_MIPMAP_LINEAR);
            genMipmap();
        } else {
            GLCompat.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR);
        }

        GLCompat.glBindTexture(GL11.GL_TEXTURE_2D, prev);
        PAGES.add(id);
        DIRTY.add(Boolean.FALSE);
        px = PAD;
        py = PAD;
        rowH = 0;
    }

    private static void upload(int tex, int x, int y, int w, int h, byte[] data) {
        ByteBuffer buf = BufferUtils.createByteBuffer(w * h * 4);

        for (int i = 0; i < w * h; i++) {
            buf.put((byte)0xFF).put((byte)0xFF).put((byte)0xFF).put(data[i]);
        }

        buf.flip();
        int prevTex = GLCompat.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        int prevAlign = GLCompat.glGetInteger(GL11.GL_UNPACK_ALIGNMENT);
        int prevRow = GLCompat.glGetInteger(GL11.GL_UNPACK_ROW_LENGTH);
        GLCompat.glPixelStorei(GL11.GL_UNPACK_ALIGNMENT, 1);
        GLCompat.glPixelStorei(GL11.GL_UNPACK_ROW_LENGTH, 0);
        GLCompat.glBindTexture(GL11.GL_TEXTURE_2D, tex);
        GLCompat.glTexSubImage2D(GL11.GL_TEXTURE_2D, 0, x, y, w, h, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, buf);
        GLCompat.glBindTexture(GL11.GL_TEXTURE_2D, prevTex);
        GLCompat.glPixelStorei(GL11.GL_UNPACK_ALIGNMENT, prevAlign);
        GLCompat.glPixelStorei(GL11.GL_UNPACK_ROW_LENGTH, prevRow);
    }

    private static void bindPage(int index) {
        // 直接用 GL 绑定：MC 的状态缓存可能和实际状态对不上
        GLCompat.glBindTexture(GL11.GL_TEXTURE_2D, PAGES.get(index));

        if (DIRTY.get(index).booleanValue()) {
            if (canMipmap()) {
                genMipmap();
            }

            DIRTY.set(index, Boolean.FALSE);
        }
    }

    /* ------------------------------------------------------------------ */
    /*  绘制（固定管线，调用方设好投影、颜色、混合）                        */
    /* ------------------------------------------------------------------ */

    /** 从 x 开始、以 baseline 为基线画一段文字 */
    public static void draw(String text, float x, float baseline, float size, int style) {
        int bound = -1;
        boolean begun = false;
        float pen = x;

        // 先把字形都准备好（上传贴图不能放在 glBegin 里）
        Glyph[] list = new Glyph[text.length()];

        for (int i = 0; i < text.length(); i++) {
            list[i] = glyph(text.charAt(i), style);
        }

        for (Glyph g : list) {
            if (g == null) {
                continue;
            }

            float scale = size / g.base;

            if (g.page >= 0) {
                if (g.page != bound) {
                    if (begun) {
                        GLCompat.glEnd();
                    }

                    bindPage(g.page);
                    bound = g.page;
                    GLCompat.glBegin(GL11.GL_QUADS);
                    begun = true;
                }

                quad(g, pen + g.left * scale, baseline + g.top * scale, scale);
            }

            pen += g.adv * scale;
        }

        if (begun) {
            GLCompat.glEnd();
        }
    }

    /** 单个字：逐字动画每帧要不同 alpha，单独画省得每帧造字符串 */
    public static void drawChar(char c, float x, float baseline, float size, int style) {
        Glyph g = glyph(c, style);

        if (g == null || g.page < 0) {
            return;
        }

        float scale = size / g.base;
        bindPage(g.page);
        GLCompat.glBegin(GL11.GL_QUADS);
        quad(g, x + g.left * scale, baseline + g.top * scale, scale);
        GLCompat.glEnd();
    }

    /** 把字形的可见部分居中放在 (cx, cy) */
    public static void drawCentered(String text, float cx, float cy, float size, int style) {
        List<Glyph> list = new ArrayList<Glyph>();

        for (int i = 0; i < text.length(); i++) {
            Glyph g = glyph(text.charAt(i), style);

            if (g != null) {
                list.add(g);
            }
        }

        if (list.isEmpty()) {
            return;
        }

        float scale = size / list.get(0).base;
        float total = 0.0F;

        for (int i = 0; i < list.size(); i++) {
            Glyph g = list.get(i);
            total += i == list.size() - 1 ? g.w : g.adv;
        }

        float pen = cx - total * scale / 2.0F;

        for (Glyph g : list) {
            if (g.page >= 0) {
                bindPage(g.page);
                GLCompat.glBegin(GL11.GL_QUADS);
                quad(g, pen, cy - g.h * scale / 2.0F, scale);
                GLCompat.glEnd();
            }

            pen += g.adv * scale;
        }
    }

    private static void quad(Glyph g, float x, float y, float scale) {
        float w = g.w * scale;
        float h = g.h * scale;
        GLCompat.glTexCoord2f(g.u0, g.v0);
        GLCompat.glVertex2f(x, y);
        GLCompat.glTexCoord2f(g.u0, g.v1);
        GLCompat.glVertex2f(x, y + h);
        GLCompat.glTexCoord2f(g.u1, g.v1);
        GLCompat.glVertex2f(x + w, y + h);
        GLCompat.glTexCoord2f(g.u1, g.v0);
        GLCompat.glVertex2f(x + w, y);
    }

    /* ---------------- 批处理 + CPU 侧变换 ---------------- */

    /**
     * 批处理状态。开着的时候 {@link #drawCharTransformed} 只往同一个 glBegin 里写顶点，
     * 不再每个字符 begin/end 一次；跨纹理页时才 flush 并重新 begin。
     */
    private static boolean batchOpen = false;
    private static int batchPage = -1;

    /** 开始一批逐字绘制。期间调用方可以随意切 glColor4f（glBegin 内合法）。 */
    public static void beginBatch() {
        if (batchOpen) {
            GLCompat.glEnd();
        }

        batchOpen = false;
        batchPage = -1;
    }

    public static void endBatch() {
        if (batchOpen) {
            GLCompat.glEnd();
            batchOpen = false;
        }

        batchPage = -1;
    }

    /** 保证当前批次绑定在 page 上；换页时收口旧批次再开新的。 */
    private static void ensureBatch(int page) {
        if (batchOpen && batchPage == page) {
            return;
        }

        if (batchOpen) {
            GLCompat.glEnd();
            batchOpen = false;
        }

        bindPage(page);
        GLCompat.glBegin(GL11.GL_QUADS);
        batchOpen = true;
        batchPage = page;
    }

    /**
     * 带 2D 仿射变换的单字：绕 (px, py) 旋转 rotDeg 度、缩放 sc、再平移 (dx, dy)。
     * <p>
     * 变换直接作用到 4 个角点的坐标上（CPU 计算），不再用
     * {@code glPushMatrix/glTranslatef/glRotatef/glScalef/glPopMatrix} ——
     * 那套每字符 5 次 GL 调用，而且会把批次打断。改成顶点变换后整行可以合进一个 glBegin。
     * <p>
     * 必须在 {@link #beginBatch()} 与 {@link #endBatch()} 之间调用。
     */
    public static void drawCharTransformed(
        char c,
        float x,
        float baseline,
        float size,
        int style,
        float px,
        float py,
        float rotDeg,
        float sc,
        float dx,
        float dy
    ) {
        Glyph g = glyph(c, style);

        if (g == null || g.page < 0) {
            return;
        }

        float scale = size / g.base;
        float x0 = x + g.left * scale;
        float y0 = baseline + g.top * scale;

        // 批次外调用时退化成单字符提交（等价于原来的 drawChar 行为），避免漏掉 glEnd。
        boolean ownBatch = !batchOpen;

        if (ownBatch) {
            bindPage(g.page);
            GLCompat.glBegin(GL11.GL_QUADS);
        } else {
            ensureBatch(g.page);
        }

        if (rotDeg == 0.0F && sc == 1.0F && dx == 0.0F && dy == 0.0F) {
            quad(g, x0, y0, scale);

            if (ownBatch) {
                GLCompat.glEnd();
            }

            return;
        }

        float rad = (float)(rotDeg * Math.PI / 180.0);
        float cos = (float)Math.cos(rad);
        float sin = (float)Math.sin(rad);
        float w = g.w * scale;
        float h = g.h * scale;

        // 四个角，顺序与 quad() 一致：左下、左上、右上、右下（y 轴向下）
        float ax = x0, ay = y0;
        float bx = x0, by = y0 + h;
        float cx = x0 + w, cy = y0 + h;
        float ex = x0 + w, ey = y0;

        float v0x = (ax - px) * sc * cos - (ay - py) * sc * sin + px + dx;
        float v0y = (ax - px) * sc * sin + (ay - py) * sc * cos + py + dy;
        float v1x = (bx - px) * sc * cos - (by - py) * sc * sin + px + dx;
        float v1y = (bx - px) * sc * sin + (by - py) * sc * cos + py + dy;
        float v2x = (cx - px) * sc * cos - (cy - py) * sc * sin + px + dx;
        float v2y = (cx - px) * sc * sin + (cy - py) * sc * cos + py + dy;
        float v3x = (ex - px) * sc * cos - (ey - py) * sc * sin + px + dx;
        float v3y = (ex - px) * sc * sin + (ey - py) * sc * cos + py + dy;

        GLCompat.glTexCoord2f(g.u0, g.v0);
        GLCompat.glVertex2f(v0x, v0y);
        GLCompat.glTexCoord2f(g.u0, g.v1);
        GLCompat.glVertex2f(v1x, v1y);
        GLCompat.glTexCoord2f(g.u1, g.v1);
        GLCompat.glVertex2f(v2x, v2y);
        GLCompat.glTexCoord2f(g.u1, g.v0);
        GLCompat.glVertex2f(v3x, v3y);

        if (ownBatch) {
            GLCompat.glEnd();
        }
    }
}
