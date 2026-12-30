package com.oneswap.config;

public enum LandingMode implements LabeledOption {
    OFF("oneswap.landing.off"),
    WATER_FIRST("oneswap.landing.waterFirst", Tool.WATER, Tool.WIND, Tool.SNOW),
    WIND_FIRST("oneswap.landing.windFirst", Tool.WIND, Tool.WATER, Tool.SNOW),
    WATER_ONLY("oneswap.landing.waterOnly", Tool.WATER),
    WIND_ONLY("oneswap.landing.windOnly", Tool.WIND),
    SNOW_ONLY("oneswap.landing.snowOnly", Tool.SNOW);

    public enum Tool { WATER, WIND, SNOW }

    private final String label;
    private final Tool[] order;

    LandingMode(String label, Tool... order) {
        this.label = label;
        this.order = order;
    }

    @Override
    public String labelKey() {
        return label;
    }

    public Tool choose(boolean water, boolean wind, boolean snow) {
        for (Tool tool : order) {
            boolean ready = switch (tool) {
                case WATER -> water;
                case WIND -> wind;
                case SNOW -> snow;
            };
            if (ready) {
                return tool;
            }
        }
        return null;
    }
}
