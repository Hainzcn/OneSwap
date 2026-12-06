package com.oneswap.config;

/**
 * F 键起飞之后的按键语义。
 *
 * <p>只影响「起飞已经开始之后」怎么收尾：点按 F 穿鞘翅这条语义在两种模式下都一样。</p>
 */
public enum TakeoffMode {
    /** 切换：按下起飞，鞘翅一直穿着，脱下交给 R；与加入模式时的手感一致。 */
    TOGGLE("oneswap.takeoffMode.toggle"),
    /** 长按：按住 F 才飞，松手立刻换回胸甲 / 脱下鞘翅；滑翔中按疾跑键可锁定本次。 */
    HOLD("oneswap.takeoffMode.hold");

    private final String labelKey;

    TakeoffMode(String labelKey) {
        this.labelKey = labelKey;
    }

    public String labelKey() {
        return this.labelKey;
    }

    /** 点一下切换的模式。 */
    public TakeoffMode next() {
        return this == TOGGLE ? HOLD : TOGGLE;
    }
}
