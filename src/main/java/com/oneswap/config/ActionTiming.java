package com.oneswap.config;

import java.util.concurrent.ThreadLocalRandom;

/** 每个动作入队时只采样一次。固定时序不使用随机数。 */
public enum ActionTiming {
    IMMEDIATE, MACE, SPEAR, UTILITY;

    public int sampleMs(OneSwapConfig cfg) {
        return switch (this) {
            case IMMEDIATE -> 0;
            case MACE -> sample(cfg.jitterEnabled && cfg.randomizeDelay, cfg.returnDelayMs,
                    cfg.minDelayMs, cfg.maxDelayMs, 500);
            case SPEAR -> sample(cfg.jitterEnabled && cfg.spearRandomizeDelay, cfg.spearReturnDelayMs,
                    cfg.spearMinDelayMs, cfg.spearMaxDelayMs, 500);
            case UTILITY -> sample(cfg.jitterEnabled, cfg.utilityDelayMs,
                    cfg.utilityMinDelayMs, cfg.utilityMaxDelayMs, 150);
        };
    }

    private static int sample(boolean random, int fixed, int min, int max, int limit) {
        if (!random) {
            return Math.clamp(fixed, 0, limit);
        }
        int low = Math.clamp(Math.min(min, max), 0, limit);
        int high = Math.clamp(Math.max(min, max), 0, limit);
        return low == high ? low : ThreadLocalRandom.current().nextInt(low, high + 1);
    }
}
