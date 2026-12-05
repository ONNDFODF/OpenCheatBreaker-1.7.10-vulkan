package com.cheatbreaker.client.anticheat;

import java.util.HashMap;
import java.util.Map;

/**
 * 每个玩家、每个检查各攒一条违规分，攒到阈值就报警并把该检查归零。
 *
 * <p>对应 Meowtils 里 {@code AntiCheat.incrementViolation} 的那套 map，抽出来是为了能单测
 * （模块本身要 Minecraft 实例才能跑）。
 */
public class ViolationTracker {
    private final Map<String, Integer> levels = new HashMap<>();

    /** 返回 true 表示这一条攒够了，并把该检查的分数清回 0。 */
    public boolean flag(String check, int threshold) {
        int level = this.getLevel(check) + 1;
        if (level >= Math.max(1, threshold)) {
            this.levels.put(check, 0);
            return true;
        }

        this.levels.put(check, level);
        return false;
    }

    public int getLevel(String check) {
        Integer level = this.levels.get(check);
        return level == null ? 0 : level;
    }

    public void clear() {
        this.levels.clear();
    }
}
