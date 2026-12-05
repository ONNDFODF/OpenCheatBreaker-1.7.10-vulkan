package com.cheatbreaker.client.music;

import com.cheatbreaker.client.util.Logging;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 移植自 DangoMusic {@code common/core/src/main/kotlin/me/sorihiko/dango/lyrics/LyricsProvider.kt} 的
 * {@code LyricsProvider}：按网易云歌曲 ID 取歌词（yrc 逐字优先、LRC 兜底、翻译对齐、yrc 漂移修复）。
 *
 * <p>与原版一一对应，只是 Java 化：String.lines() → split、coerceIn/coerceAtLeast → Math.min/max。
 */
public final class DangoLyricsProvider {

    private static final String UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Safari/537.36 DangoMusic";

    /** 逐字歌词和普通歌词时间差多少毫秒算"漂移" */
    private static final long DRIFT_MS = 10000L;

    /** 制作人员名单：短短的角色名 + 冒号 + 名字 */
    private static final Pattern STAFF_LINE = Pattern.compile("^[^:：]{1,40}\\s[:：]\\s|^[^:：]{1,12}[:：]");

    private static final Pattern TIME_TAG = Pattern.compile("\\[(\\d{1,3}):(\\d{1,2})(?:[.:](\\d{1,3}))?]");

    private static final Pattern CREDIT = Pattern.compile(
        "^\\s*(作词|作曲|编曲|制作人|制作|混音|母带|和声|吉他|贝斯|鼓|弦乐|录音|监制|出品|发行|统筹|词|曲|OP|SP|Lyricist|Lyrics by|Composer|Composed by|Producer|Produced by|Arranger|Arranged by)\\s*[:：]",
        Pattern.CASE_INSENSITIVE
    );

    private static final Pattern YRC_LINE = Pattern.compile("^\\[(\\d+),(\\d+)](.*)$");
    private static final Pattern YRC_WORD = Pattern.compile("\\((\\d+),(\\d+),\\d+\\)([^(]*)");

    private DangoLyricsProvider() {
    }

    /**
     * 按网易云歌曲 ID 取歌词。优先拿逐字歌词（yrc，每个字都有时间，文闪用），
     * 拿不到再用普通 LRC。
     */
    public static DangoLyrics neteaseLyricById(long id) {
        String lrcText = null;
        String yrcText = null;
        String transText = null;
        String[] urls = new String[]{
            "https://music.163.com/api/song/lyric/v1?id=" + id + "&cp=false&lv=0&kv=0&tv=0&rv=0&yv=0&ytv=0&yrv=0",
            "https://music.163.com/api/song/lyric?id=" + id + "&lv=-1&kv=-1&tv=-1&yv=-1"
        };

        for (String url : urls) {
            if (lrcText != null && yrcText != null) {
                break;
            }

            try {
                String body = httpGet(url, "https://music.163.com/");

                if (body == null) {
                    continue;
                }

                JsonObject o = JsonParser.parseString(body).getAsJsonObject();

                if (lrcText == null) {
                    lrcText = lyricField(o, "lrc");
                }

                if (yrcText == null) {
                    yrcText = lyricField(o, "yrc");
                }

                if (transText == null) {
                    transText = lyricField(o, "tlyric");
                }
            } catch (Throwable throwable) {
                Logging.warnTagged("Lyrics", "NetEase lyric request failed: %s", throwable);
            }
        }

        List<DangoLyricLine> trans = transText != null ? parseLrc(transText) : Collections.<DangoLyricLine>emptyList();

        if (yrcText != null) {
            List<DangoLyricLine> lines = repairYrc(parseYrc(yrcText), lrcText != null ? parseLrc(lrcText) : Collections.<DangoLyricLine>emptyList());

            if (!lines.isEmpty()) {
                return new DangoLyrics(withTranslation(lines, trans), "NetEase");
            }
        }

        List<DangoLyricLine> lines = lrcText != null ? parseLrc(lrcText) : Collections.<DangoLyricLine>emptyList();
        return lines.isEmpty() ? null : new DangoLyrics(withTranslation(lines, trans), "NetEase");
    }

    /**
     * 网易云有的歌逐字歌词后半截是坏的：从某一句开始时间整体往后跑偏，一个字能占十几秒，
     * 按逐字放就会停在半句。普通 LRC 一般是对的：把每句逐字歌词按顺序对上 LRC 里同样文字的那句
     * （取时间最近的），连续 3 句都比 LRC 差 10 秒以上，就从那一句起改用 LRC（没有逐字）；
     * 之前的逐字照用，跨过切换点的那句去掉逐字。制作人员名单不参与判断。
     */
    static List<DangoLyricLine> repairYrc(List<DangoLyricLine> yrc, List<DangoLyricLine> lrc) {
        if (yrc.isEmpty() || lrc.isEmpty()) {
            return yrc;
        }

        List<String> lrcNorm = new ArrayList<String>(lrc.size());

        for (DangoLyricLine line : lrc) {
            lrcNorm.add(norm(line.getText()));
        }

        int p = 0;
        int run = 0;
        long cut = -1L;

        for (DangoLyricLine line : yrc) {
            if (STAFF_LINE.matcher(line.getText()).find()) {
                continue;
            }

            String n = norm(line.getText());

            if (n.isEmpty()) {
                continue;
            }

            int best = -1;

            for (int j = p; j < Math.min(lrc.size(), p + 8); j++) {
                if (!lrcNorm.get(j).equals(n)) {
                    continue;
                }

                if (best < 0 || Math.abs(lrc.get(j).getTimeMs() - line.getTimeMs()) < Math.abs(lrc.get(best).getTimeMs() - line.getTimeMs())) {
                    best = j;
                }
            }

            if (best < 0) {
                continue;
            }

            p = best + 1;

            if (Math.abs(line.getTimeMs() - lrc.get(best).getTimeMs()) > DRIFT_MS) {
                if (run == 0) {
                    cut = lrc.get(best).getTimeMs();
                }

                run++;

                if (run >= 3) {
                    break;
                }
            } else {
                run = 0;
            }
        }

        if (run < 3) {
            return yrc;
        }

        Logging.infoTagged("Lyrics", "NetEase lyric: word timing drifts from %d ms, using line timing after that", cut);

        List<DangoLyricLine> out = new ArrayList<DangoLyricLine>();

        for (DangoLyricLine line : yrc) {
            if (line.getTimeMs() >= cut) {
                continue;
            }

            List<DangoLyricLine.Word> words = line.getWords();
            boolean crosses = false;

            if (words != null) {
                for (DangoLyricLine.Word word : words) {
                    if (word.getStartMs() >= cut) {
                        crosses = true;
                        break;
                    }
                }
            }

            out.add(words != null && crosses
                ? new DangoLyricLine(line.getTimeMs(), line.getText(), null, line.getTranslation())
                : line);
        }

        for (DangoLyricLine line : lrc) {
            if (line.getTimeMs() >= cut) {
                out.add(line);
            }
        }

        Collections.sort(out, (a, b) -> Long.compare(a.getTimeMs(), b.getTimeMs()));
        return out;
    }

    private static String norm(String text) {
        StringBuilder sb = new StringBuilder();

        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);

            if (Character.isLetterOrDigit(c)) {
                sb.append(Character.toLowerCase(c));
            }
        }

        return sb.toString();
    }

    /**
     * 按时间把翻译对到每一句上：取时间最近的那句翻译（相差 1.5 秒以内）。
     * 翻译和原文一样、或者是 "//" 这种占位的不要。
     */
    public static List<DangoLyricLine> withTranslation(List<DangoLyricLine> lines, List<DangoLyricLine> trans) {
        List<DangoLyricLine> usable = new ArrayList<DangoLyricLine>();

        for (DangoLyricLine line : trans) {
            if (isRealTranslation(line.getText())) {
                usable.add(line);
            }
        }

        if (usable.isEmpty()) {
            return lines;
        }

        long[] times = new long[usable.size()];

        for (int i = 0; i < usable.size(); i++) {
            times[i] = usable.get(i).getTimeMs();
        }

        List<DangoLyricLine> out = new ArrayList<DangoLyricLine>(lines.size());

        for (DangoLyricLine line : lines) {
            int i = Arrays.binarySearch(times, line.getTimeMs());

            if (i < 0) {
                i = -i - 1;
            }

            int best = -1;
            long bestDiff = Long.MAX_VALUE;

            for (int j : new int[]{i - 1, i}) {
                if (j < 0 || j >= usable.size()) {
                    continue;
                }

                long d = Math.abs(usable.get(j).getTimeMs() - line.getTimeMs());

                if (d < bestDiff) {
                    bestDiff = d;
                    best = j;
                }
            }

            String t = best >= 0 && bestDiff <= 1500L ? usable.get(best).getText().trim() : null;
            out.add(t == null || t.equals(line.getText().trim()) ? line : line.withTranslation(t));
        }

        return out;
    }

    public static boolean isRealTranslation(String text) {
        String t = text.trim();

        if (t.isEmpty() || t.equals("//")) {
            return false;
        }

        for (int i = 0; i < t.length(); i++) {
            if (Character.isLetterOrDigit(t.charAt(i))) {
                return true;
            }
        }

        return false;
    }

    private static String lyricField(JsonObject o, String key) {
        if (!o.has(key) || !o.get(key).isJsonObject()) {
            return null;
        }

        JsonObject obj = o.getAsJsonObject(key);

        if (!obj.has("lyric") || obj.get("lyric").isJsonNull()) {
            return null;
        }

        String value = obj.get("lyric").getAsString();
        return value.trim().isEmpty() ? null : value;
    }

    /**
     * 网易云逐字歌词：
     * <pre>[16210,3460](16210,670,0)还(16880,410,0)没(17290,600,0)有…</pre>
     * 每行 [开始,时长]，每个字 (开始,时长,0)字。以 { 开头的行是作词作曲之类的信息，跳过。
     */
    public static List<DangoLyricLine> parseYrc(String text) {
        List<DangoLyricLine> out = new ArrayList<DangoLyricLine>();

        for (String raw : text.split("\r?\n")) {
            Matcher m = YRC_LINE.matcher(raw.trim());

            if (!m.find()) {
                continue;
            }

            long start = Long.parseLong(m.group(1));
            List<DangoLyricLine.Word> words = new ArrayList<DangoLyricLine.Word>();
            Matcher w = YRC_WORD.matcher(m.group(3));

            while (w.find()) {
                String t = w.group(3);

                if (!t.isEmpty()) {
                    words.add(new DangoLyricLine.Word(Long.parseLong(w.group(1)), Long.parseLong(w.group(2)), t));
                }
            }

            if (words.isEmpty()) {
                continue;
            }

            StringBuilder lineBuilder = new StringBuilder();

            for (DangoLyricLine.Word word : words) {
                lineBuilder.append(word.getText());
            }

            String lineText = lineBuilder.toString().trim();

            if (lineText.isEmpty() || CREDIT.matcher(lineText).find()) {
                continue;
            }

            out.add(new DangoLyricLine(start, lineText, words));
        }

        Collections.sort(out, (a, b) -> Long.compare(a.getTimeMs(), b.getTimeMs()));
        return out;
    }

    public static boolean isCredit(String text) {
        return CREDIT.matcher(text).find();
    }

    public static List<DangoLyricLine> parseLrc(String text) {
        List<DangoLyricLine> out = new ArrayList<DangoLyricLine>();

        for (String raw : text.split("\r?\n")) {
            List<Long> tags = new ArrayList<Long>();
            String rest = raw.trim();

            while (true) {
                Matcher m = TIME_TAG.matcher(rest);

                if (!m.find() || m.start() != 0) {
                    break;
                }

                long min = Long.parseLong(m.group(1));
                long sec = Long.parseLong(m.group(2));
                String fracStr = m.group(3);
                long frac;

                if (fracStr == null || fracStr.isEmpty()) {
                    frac = 0L;
                } else if (fracStr.length() == 1) {
                    frac = Long.parseLong(fracStr) * 100L;
                } else if (fracStr.length() == 2) {
                    frac = Long.parseLong(fracStr) * 10L;
                } else {
                    frac = Long.parseLong(fracStr.substring(0, 3));
                }

                tags.add(min * 60000L + sec * 1000L + frac);
                rest = rest.substring(m.end());
            }

            if (tags.isEmpty()) {
                continue;
            }

            String lyric = rest.trim();

            if (CREDIT.matcher(lyric).find()) {
                continue;
            }

            for (Long t : tags) {
                out.add(new DangoLyricLine(t, lyric));
            }
        }

        Collections.sort(out, (a, b) -> Long.compare(a.getTimeMs(), b.getTimeMs()));
        return out;
    }

    private static String httpGet(String url, String referer) {
        HttpURLConnection conn = null;

        try {
            conn = (HttpURLConnection)new URL(url).openConnection();
            conn.setConnectTimeout(6000);
            conn.setReadTimeout(8000);
            conn.setRequestProperty("User-Agent", UA);
            conn.setRequestProperty("Accept", "application/json");

            if (referer != null) {
                conn.setRequestProperty("Referer", referer);
            }

            int code = conn.getResponseCode();

            if (code < 200 || code > 299) {
                return null;
            }

            InputStream stream = conn.getInputStream();
            java.io.ByteArrayOutputStream buffer = new java.io.ByteArrayOutputStream();
            byte[] chunk = new byte[4096];
            int read;

            while ((read = stream.read(chunk)) > 0) {
                buffer.write(chunk, 0, read);
            }

            stream.close();
            return new String(buffer.toByteArray(), StandardCharsets.UTF_8);
        } catch (Throwable ignored) {
            return null;
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }
}
