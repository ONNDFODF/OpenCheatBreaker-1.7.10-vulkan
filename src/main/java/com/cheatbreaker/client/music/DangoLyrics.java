package com.cheatbreaker.client.music;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 移植自 DangoMusic {@code common/core/src/main/kotlin/me/sorihiko/dango/lyrics/LyricsProvider.kt}
 * 的 {@code Lyrics} 与 {@code LyricSplit}。
 *
 * <p>{@code lines} 在原版是 {@code get()} 计算的：开了拆句就是拆开的版本，否则是原始行。
 * 这里保持一致，只在开关变化时重算。
 */
public final class DangoLyrics {
    public static final DangoLyrics EMPTY = new DangoLyrics(Collections.<DangoLyricLine>emptyList(), "none");

    /** Split lines 开关（对应 DangoMusic 的 {@code LyricSplit.enabled}） */
    public static boolean splitEnabled = true;

    private static final int MIN_CHARS = 2;
    private static final long MIN_MS = 500L;

    private final List<DangoLyricLine> raw;
    private final String sourceName;
    private List<DangoLyricLine> split;
    private boolean splitFor;

    public DangoLyrics(List<DangoLyricLine> rawLines, String sourceName) {
        List<DangoLyricLine> filtered = new ArrayList<DangoLyricLine>(rawLines.size());

        // 去掉"纯音乐，请欣赏"这类提示（网易云给没歌词的歌塞的一句话）
        for (DangoLyricLine line : rawLines) {
            if (!isPlaceholder(line.getText())) {
                filtered.add(line);
            }
        }

        this.raw = filtered;
        this.sourceName = sourceName;
    }

    public static boolean isPlaceholder(String text) {
        StringBuilder sb = new StringBuilder();

        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);

            if (Character.isLetterOrDigit(c)) {
                sb.append(Character.toLowerCase(c));
            }
        }

        String t = sb.toString();

        if (t.isEmpty()) {
            return false;
        }

        return t.equals("纯音乐")
            || t.startsWith("纯音乐请欣赏")
            || t.contains("没有填词的纯音乐")
            || t.equals("instrumental")
            || t.equals("纯音乐请您欣赏")
            || t.equals("暂无歌词");
    }

    /** 当前用的歌词行：开了 Split lines 就是拆开后的 */
    public List<DangoLyricLine> lines() {
        if (!splitEnabled) {
            return this.raw;
        }

        if (this.split == null || !this.splitFor) {
            this.split = split(this.raw);
            this.splitFor = true;
        }

        return this.split;
    }

    public List<DangoLyricLine> rawLines() {
        return this.raw;
    }

    public String source() {
        return this.sourceName;
    }

    public boolean isEmpty() {
        return this.lines().isEmpty();
    }

    public int size() {
        return this.lines().size();
    }

    public DangoLyricLine line(int index) {
        List<DangoLyricLine> all = this.lines();
        return index >= 0 && index < all.size() ? all.get(index) : null;
    }

    /** 最后一句开始时间 <= pos 的下标，没有则 -1 */
    public int indexAt(long pos) {
        List<DangoLyricLine> all = this.lines();
        int lo = 0;
        int hi = all.size() - 1;
        int ans = -1;

        while (lo <= hi) {
            int mid = (lo + hi) >>> 1;

            if (all.get(mid).getTimeMs() <= pos) {
                ans = mid;
                lo = mid + 1;
            } else {
                hi = mid - 1;
            }
        }

        return ans;
    }

    /* ------------------------------------------------------------------ */
    /*  LyricSplit：把"两句写在一行"的歌词拆开                              */
    /* ------------------------------------------------------------------ */

    private static boolean isCjk(char c) {
        return c >= 0x2E80 && c != '\u3000';
    }

    /** text 里可以拆开的位置：返回每段的起始下标（第一段是 0） */
    private static List<Integer> cuts(String text) {
        List<Integer> starts = new ArrayList<Integer>();
        starts.add(0);
        int i = 0;

        while (i < text.length()) {
            char c = text.charAt(i);

            if (c == ' ' || c == '\u3000') {
                int j = i;
                boolean fullWidth = false;

                while (j < text.length() && (text.charAt(j) == ' ' || text.charAt(j) == '\u3000')) {
                    if (text.charAt(j) == '\u3000') {
                        fullWidth = true;
                    }

                    j++;
                }

                Character prev = trimEndLast(text.substring(0, i));
                Character next = j < text.length() ? text.charAt(j) : null;

                if (prev != null && next != null && (fullWidth || (isCjk(prev) && isCjk(next)))) {
                    starts.add(j);
                }

                i = j;
            } else {
                i++;
            }
        }

        return starts;
    }

    private static Character trimEndLast(String text) {
        int end = text.length();

        while (end > 0 && Character.isWhitespace(text.charAt(end - 1))) {
            end--;
        }

        return end > 0 ? text.charAt(end - 1) : null;
    }

    /** 一段待合并的歌词（对应 Kotlin 的 {@code Seg}） */
    private static final class Seg {
        private String text;
        private long startMs;
        private final List<DangoLyricLine.Word> words;

        private Seg(String text, long startMs, List<DangoLyricLine.Word> words) {
            this.text = text;
            this.startMs = startMs;
            this.words = words;
        }

        private int chars() {
            int n = 0;

            for (int i = 0; i < this.text.length(); i++) {
                if (!Character.isWhitespace(this.text.charAt(i))) {
                    n++;
                }
            }

            return n;
        }
    }

    public static List<DangoLyricLine> split(List<DangoLyricLine> lines) {
        List<DangoLyricLine> out = new ArrayList<DangoLyricLine>(lines.size());

        for (int li = 0; li < lines.size(); li++) {
            DangoLyricLine line = lines.get(li);

            // 带翻译的句子不拆：翻译是对着整句的
            if (line.getTranslation() != null) {
                out.add(line);
                continue;
            }

            Long nextMs = li + 1 < lines.size() ? lines.get(li + 1).getTimeMs() : null;
            List<Seg> segs = segments(line, nextMs);

            if (segs.size() <= 1) {
                out.add(line);
                continue;
            }

            // 太短的并回前一段
            List<Seg> merged = new ArrayList<Seg>();

            for (Seg sg : segs) {
                Seg prev = merged.isEmpty() ? null : merged.get(merged.size() - 1);

                if (prev != null && (sg.chars() < MIN_CHARS || prev.chars() < MIN_CHARS || sg.startMs - prev.startMs < MIN_MS)) {
                    prev.text = prev.text + " " + sg.text;

                    if (sg.words != null && prev.words != null) {
                        prev.words.addAll(sg.words);
                    }
                } else {
                    merged.add(sg);
                }
            }

            // 最后一段离下一句太近也并回去
            if (merged.size() > 1 && nextMs != null && nextMs - merged.get(merged.size() - 1).startMs < MIN_MS) {
                Seg last = merged.remove(merged.size() - 1);
                Seg prev = merged.get(merged.size() - 1);
                prev.text = prev.text + " " + last.text;

                if (last.words != null && prev.words != null) {
                    prev.words.addAll(last.words);
                }
            }

            if (merged.size() <= 1) {
                out.add(line);
                continue;
            }

            for (Seg sg : merged) {
                out.add(new DangoLyricLine(sg.startMs, sg.text, sg.words));
            }
        }

        Collections.sort(out, (a, b) -> Long.compare(a.getTimeMs(), b.getTimeMs()));
        return out;
    }

    private static List<Seg> segments(DangoLyricLine line, Long nextMs) {
        List<DangoLyricLine.Word> words = line.getWords();

        if (words != null) {
            // 逐字歌词：按每个字在整行里的位置分到各段，段的开始时间 = 段里第一个字的时间
            StringBuilder fullBuilder = new StringBuilder();

            for (DangoLyricLine.Word w : words) {
                fullBuilder.append(w.getText());
            }

            String full = fullBuilder.toString();
            List<Integer> starts = cuts(full);

            if (starts.size() <= 1) {
                return Collections.emptyList();
            }

            List<Seg> segs = new ArrayList<Seg>(starts.size());

            for (int i = 0; i < starts.size(); i++) {
                segs.add(new Seg("", Long.MAX_VALUE, new ArrayList<DangoLyricLine.Word>()));
            }

            int pos = 0;

            for (DangoLyricLine.Word w : words) {
                int firstChar = -1;

                for (int i = 0; i < w.getText().length(); i++) {
                    if (!Character.isWhitespace(w.getText().charAt(i))) {
                        firstChar = i;
                        break;
                    }
                }

                int at = pos + (firstChar >= 0 ? firstChar : 0);
                int k = -1;

                for (int i = 0; i < starts.size(); i++) {
                    if (starts.get(i) <= at) {
                        k = i;
                    }
                }

                if (k < 0) {
                    k = 0;
                }

                segs.get(k).words.add(w);

                if (firstChar >= 0 && w.getStartMs() < segs.get(k).startMs) {
                    segs.get(k).startMs = w.getStartMs();
                }

                pos += w.getText().length();
            }

            List<Seg> ok = new ArrayList<Seg>();

            for (Seg sg : segs) {
                for (DangoLyricLine.Word w : sg.words) {
                    if (!w.getText().trim().isEmpty()) {
                        ok.add(sg);
                        break;
                    }
                }
            }

            for (Seg sg : ok) {
                StringBuilder sb = new StringBuilder();

                for (DangoLyricLine.Word w : sg.words) {
                    sb.append(w.getText());
                }

                sg.text = sb.toString().trim();
            }

            return ok.size() <= 1 ? Collections.<Seg>emptyList() : ok;
        }

        // 普通 LRC：只有整行开始时间，按字数比例估每段的开始时间
        String text = line.getText();
        List<Integer> starts = cuts(text);

        if (starts.size() <= 1) {
            return Collections.emptyList();
        }

        List<String> parts = new ArrayList<String>(starts.size());

        for (int i = 0; i < starts.size(); i++) {
            int from = starts.get(i);
            int to = i + 1 < starts.size() ? starts.get(i + 1) : text.length();
            parts.add(text.substring(from, to).trim());
        }

        List<Integer> counts = new ArrayList<Integer>(parts.size());
        int total = 0;

        for (String part : parts) {
            int n = 0;

            for (int i = 0; i < part.length(); i++) {
                if (!Character.isWhitespace(part.charAt(i))) {
                    n++;
                }
            }

            counts.add(n);
            total += n;
        }

        if (total < 1) {
            total = 1;
        }

        long end = nextMs != null ? nextMs : line.getTimeMs() + total * 300L;
        long dur = Math.max(0L, end - line.getTimeMs());
        long singing = (long)(dur * 0.85D);
        long before = 0L;
        List<Seg> out = new ArrayList<Seg>(parts.size());

        for (int i = 0; i < parts.size(); i++) {
            out.add(new Seg(parts.get(i), line.getTimeMs() + singing * before / total, null));
            before += counts.get(i);
        }

        return out;
    }
}
