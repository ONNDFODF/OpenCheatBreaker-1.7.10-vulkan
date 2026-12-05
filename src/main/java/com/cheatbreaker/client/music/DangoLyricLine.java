package com.cheatbreaker.client.music;

import java.util.List;

/**
 * 移植自 DangoMusic {@code common/core/src/main/kotlin/me/sorihiko/dango/lyrics/LyricsProvider.kt}
 * 的 {@code LyricWord} / {@code LyricLine}。字段和方法一一对应，只是换成 Java。
 */
public final class DangoLyricLine {

    /** 逐字歌词里的一个字 / 词 */
    public static final class Word {
        private final long startMs;
        private final long durMs;
        private final String text;

        public Word(long startMs, long durMs, String text) {
            this.startMs = startMs;
            this.durMs = durMs;
            this.text = text;
        }

        public long getStartMs() {
            return this.startMs;
        }

        public long getDurMs() {
            return this.durMs;
        }

        public String getText() {
            return this.text;
        }
    }

    private final long timeMs;
    private final String text;
    /** 网易云逐字歌词（yrc）里这一句的每个字 / 词的时间；普通 LRC 歌词为 null */
    private final List<Word> words;
    /** 这一句的翻译（音乐平台提供的，没有就是 null） */
    private final String translation;

    public DangoLyricLine(long timeMs, String text) {
        this(timeMs, text, null, null);
    }

    public DangoLyricLine(long timeMs, String text, List<Word> words) {
        this(timeMs, text, words, null);
    }

    public DangoLyricLine(long timeMs, String text, List<Word> words, String translation) {
        this.timeMs = timeMs;
        this.text = text;
        this.words = words;
        this.translation = translation;
    }

    public long getTimeMs() {
        return this.timeMs;
    }

    public String getText() {
        return this.text;
    }

    public List<Word> getWords() {
        return this.words;
    }

    public String getTranslation() {
        return this.translation;
    }

    /** 换一句翻译（其它字段不变），对应 Kotlin 的 {@code copy(translation = ...)} */
    public DangoLyricLine withTranslation(String value) {
        return new DangoLyricLine(this.timeMs, this.text, this.words, value);
    }

    /** 去掉逐字时间（跨过 yrc 修复切换点的那句用），对应 Kotlin 的 {@code copy(words = null)} */
    public DangoLyricLine withoutWords() {
        return new DangoLyricLine(this.timeMs, this.text, null, this.translation);
    }
}
