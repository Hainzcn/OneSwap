package com.oneswap.config;

/**
 * 风弹一键投掷的两种模式。
 *
 * <p>两者的差别只有一个：这一次交互包里的<b>俯角</b>是谁给的。</p>
 *
 * <ul>
 *   <li>{@link #MANUAL}：原样用玩家自己的视角。想砸脚就低头，想往前抛就抬平——投掷角度完全由
 *       鼠标决定，模组只负责「切到风弹并按下右键」这一件事。</li>
 *   <li>{@link #AUTO}：把交互包里的俯角改写成 {@link OneSwapConfig#windChargeAimPitch}
 *       （默认正下方 90°），玩家的视角一格都不动。风弹照样是背包里那一颗，只是出手方向不跟着
 *       镜头走——详见 {@link com.oneswap.core.WindChargeThrow}。</li>
 * </ul>
 */
public enum WindChargeMode {
    /** 手动：用玩家当前视角投掷。 */
    MANUAL("oneswap.windChargeMode.manual"),
    /** 自动：不改视角，按配置的俯角朝脚下投掷。 */
    AUTO("oneswap.windChargeMode.auto");

    private final String labelKey;

    WindChargeMode(String labelKey) {
        this.labelKey = labelKey;
    }

    public String labelKey() {
        return this.labelKey;
    }

    /** 点一下切换的模式。 */
    public WindChargeMode next() {
        return this == MANUAL ? AUTO : MANUAL;
    }
}
