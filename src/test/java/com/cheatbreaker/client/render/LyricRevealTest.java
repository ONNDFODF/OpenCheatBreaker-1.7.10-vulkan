package com.cheatbreaker.client.render;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * 歌词"逐字出现"的亮度曲线。
 *
 * <p>这些测试锁的是那个把歌词画成"中间空一块、整句极淡"的回归：
 * 任何没唱到的字都必须仍然有底色，任何亮度都不许掉回 0。
 */
class LyricRevealTest {

    @Test
    void charsThatAreNotSungYetStillHaveABaseBrightness() {
        // 这句才刚开始，后面的字一个都没到时间：以前 alpha 是 0（等于在屏幕上留个洞）
        assertEquals(LyricReveal.PENDING, LyricReveal.alpha(0L, 5000L), 1.0E-6F);
    }

    @Test
    void aSungCharReachesFullBrightness() {
        assertEquals(1.0F, LyricReveal.alpha(54L, 0L), 1.0E-6F);
        assertEquals(1.0F, LyricReveal.alpha(5000L, 0L), 1.0E-6F);
    }

    @Test
    void brightnessNeverDropsBelowTheBase() {
        for (long elapsed = 0L; elapsed < 2000L; elapsed += 7L) {
            for (long at = 0L; at < 2000L; at += 97L) {
                float a = LyricReveal.alpha(elapsed, at);

                assertTrue(a >= LyricReveal.PENDING - 1.0E-6F, "elapsed=" + elapsed + " at=" + at + " -> " + a);
                assertTrue(a <= 1.0F + 1.0E-6F, "elapsed=" + elapsed + " at=" + at + " -> " + a);
            }
        }
    }

    @Test
    void popOnlyHappensOnceTheCharIsSung() {
        assertEquals(1.0F, LyricReveal.pop(0L, 100L), 1.0E-6F);       // 还没到：不放大，免得暗字叠在一起
        assertTrue(LyricReveal.pop(100L, 100L) > 1.4F);                // 刚亮起：明显放大
        assertEquals(1.0F, LyricReveal.pop(1000L, 100L), 1.0E-6F);     // 早就唱过：弹回原大小
    }

    @Test
    void everyCharOfALineIsDrawableOnTheVeryFirstFrame() {
        // 复刻 drawAnimated 的取时间方式：一个字都没到时间时，整句仍然全部可画
        long[] times = {0L, 0L, 330L, 330L, 330L, 330L, 660L, 660L};
        int drawable = 0;

        for (long at : times) {
            if (LyricReveal.alpha(0L, at) > 0.02F) {
                drawable++;
            }
        }

        assertEquals(times.length, drawable);
    }
}
