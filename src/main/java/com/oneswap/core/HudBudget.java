package com.oneswap.core;

/** 持续超时才逐级收缩预算，恢复需要更长的稳定期。时间单位为纳秒。 */
final class HudBudget {
    private int level;
    private int pressure;
    private long frameNanos;
    private int frames;

    int secondary(int configured) {
        return Math.min(configured, switch (level) { case 0 -> 7; case 1, 2 -> 1; default -> 0; });
    }
    int ordinary() { return level >= 2 ? 24 : 48; }
    boolean lines() { return level == 0; }

    int fullPaths() {
        return switch (level) { case 0 -> Integer.MAX_VALUE; case 1 -> 12; case 2 -> 6; default -> 3; };
    }

    void world(long nanos) {
        frameNanos += nanos;
    }

    void frame(long nanos) {
        frameNanos += nanos;
        frames++;
    }

    void record(long nanos) {
        long frame = frames == 0 ? 0 : frameNanos / frames;
        frames = 0;
        frameNanos = 0;
        if (nanos > 3_000_000 || frame > 1_500_000) {
            pressure = Math.max(0, pressure) + 1;
            if (pressure >= 5) {
                level = Math.min(3, level + 1);
                pressure = 0;
            }
        } else if (nanos < 1_800_000 && frame < 900_000) {
            pressure = Math.min(0, pressure) - 1;
            if (pressure <= -60) {
                level = Math.max(0, level - 1);
                pressure = 0;
            }
        } else {
            pressure = 0;
        }
    }
}
