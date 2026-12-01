package com.oneswap.config;

/** 风弹投掷角度由玩家视角提供，或由配置覆盖交互包俯角。 */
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
