package com.cheatbreaker.client.render;

/**
 * 歌词"逐字出现"的亮度曲线（纯函数，没有 GL / Minecraft 依赖，方便直接单测）。
 *
 * <p>改这里之前：没唱到的字直接不画（alpha &lt;= 0.02 被跳过），但排版照常往前走 ——
 * 屏幕上就是一句话中间空着几个字的位置；刚唱到的字 alpha 又从 0 开始爬，整句看着又空又淡。
 *
 * <p>现在：每个字都有一个"底色"（{@link #PENDING}），没唱到的字也用这个亮度画出来，
 * 整句排版从第一帧就是完整的；唱到一个字，就把它从底色快速推到 1.0。
 */
public final class LyricReveal {

    /** 还没唱到的字的亮度：够看清轮廓，又不抢已经唱到的那句。 */
    public static final float PENDING = 0.35F;

    /** 一个字从底色亮到 1.0 需要多久（毫秒）。 */
    public static final float FADE_MS = 160.0F;

    private LyricReveal() {
    }

    public static float alpha(long elapsedMs, long atMs) {
        return alpha(elapsedMs, atMs, PENDING, FADE_MS);
    }

    /**
     * @param elapsedMs 这句已经开始多久
     * @param atMs      这个字的时间（相对这句开头）
     * @param pending   还没到时间时的亮度
     * @param fadeMs    从 pending 爬到 1.0 用的时间
     * @return 0..1 的亮度，永远 &gt;= pending
     */
    public static float alpha(long elapsedMs, long atMs, float pending, float fadeMs) {
        float base = Math.max(0.0F, Math.min(1.0F, pending));

        if (fadeMs <= 0.0F) {
            return base;
        }

        float t = (elapsedMs - atMs) / fadeMs;

        if (t <= 0.0F) {
            return base;              // 还没到 / 刚到：底色
        }

        float lit = t * 3.0F;         // 约 53ms 就满亮

        if (lit > 1.0F) {
            lit = 1.0F;
        }

        return Math.max(base, lit);
    }

    /** 刚唱到的字放大再弹回原大小的系数；没唱到的字保持 1.0，免得暗字叠在一起。 */
    public static float pop(long elapsedMs, long atMs) {
        float t = (elapsedMs - atMs) / FADE_MS;

        if (t < 0.0F) {
            return 1.0F;
        }

        float back = Math.max(0.0F, Math.min(1.0F, 1.0F - t));
        return 1.0F + 0.55F * back * back;
    }
}
