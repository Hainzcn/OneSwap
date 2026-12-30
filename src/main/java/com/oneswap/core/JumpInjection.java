package com.oneswap.core;

import com.oneswap.config.OneSwapConfig;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;

import java.util.EnumSet;

/** 同一玩家同一 tick 的起跳请求合并为一次输入。取消仅影响发起方。 */
public final class JumpInjection {
    enum Source { TAKEOFF, WIND, PEARL }

    private static ClientPlayerEntity target;
    private static final EnumSet<Source> pending = EnumSet.noneOf(Source.class);

    private JumpInjection() {
    }

    static void request(ClientPlayerEntity player, Source source) {
        if (player != target) {
            clear();
            target = player;
        }
        pending.add(source);
    }

    static boolean isPending(ClientPlayerEntity player, Source source) {
        return target == player && pending.contains(source);
    }

    static void cancel(Source source) {
        pending.remove(source);
        if (pending.isEmpty()) {
            target = null;
        }
    }

    public static boolean consume(ClientPlayerEntity player) {
        if (player != target) {
            return false;
        }
        OneSwapConfig cfg = OneSwapConfig.get();
        boolean jump = cfg.enabled && player.isAlive() && player.isOnGround() && !player.isGliding()
                && !player.hasVehicle() && MinecraftClient.getInstance().currentScreen == null
                && pending.stream().anyMatch(source -> switch (source) {
                    case TAKEOFF -> cfg.takeoff;
                    case WIND -> cfg.autoWindCharge();
                    case PEARL -> cfg.autoPearlCatch();
                });
        clear();
        return jump;
    }

    public static void clear() {
        target = null;
        pending.clear();
    }
}
