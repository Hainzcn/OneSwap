package com.oneswap.core;

import com.oneswap.config.OneSwapConfig;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.entity.Entity;
import net.minecraft.entity.projectile.thrown.EnderPearlEntity;
import net.minecraft.item.Item;
import net.minecraft.item.Items;
import net.minecraft.util.math.Vec3d;

/** 只将本地已接受的珍珠交互关联到随后加载的本人珍珠。手动和自动投掷共用记录。 */
public final class PearlTracker {
    private static final int SYNC_LIMIT = 12;

    static final class Flight {
        private final int start;
        private final Vec3d origin;
        private EnderPearlEntity pearl;

        private Flight(int start, Vec3d origin) {
            this.start = start;
            this.origin = origin;
        }

        int elapsed() {
            return tick - start;
        }

        EnderPearlEntity entity() {
            return pearl;
        }

        PearlBallistics.Pearl estimate() {
            if (pearl == null || pearl.isRemoved() || pearl.isTouchingWater() || pearl.getVelocity().lengthSquared() < 1e-6) {
                return null;
            }
            int lead = Math.clamp(elapsed() - pearl.age, 0, SYNC_LIMIT);
            return new PearlBallistics.Pearl(pearl.getEntityPos(), pearl.getVelocity(), pearl.age).advance(lead);
        }
    }

    private static int tick;
    private static Flight current;

    private PearlTracker() {
    }

    public static void onUse(MinecraftClient mc, Item item) {
        if (!OneSwapConfig.get().enabled || mc.player == null) {
            return;
        }
        if (item == Items.ENDER_PEARL) {
            current = new Flight(tick, mc.player.getEyePos());
        } else if (item == Items.WIND_CHARGE) {
            current = null;
        }
    }

    public static void onLoad(Entity entity, ClientWorld world) {
        if (current == null || current.pearl != null || !(entity instanceof EnderPearlEntity pearl)) {
            return;
        }
        MinecraftClient mc = MinecraftClient.getInstance();
        if (world == mc.world && mc.player != null && pearl.getOwner() == mc.player
                && current.elapsed() <= SYNC_LIMIT
                && pearl.getEntityPos().distanceTo(current.origin) <= 5 * (current.elapsed() + 1)) {
            current.pearl = pearl;
        }
    }

    public static void tick(MinecraftClient mc) {
        tick++;
        if (current == null) {
            return;
        }
        EnderPearlEntity pearl = current.entity();
        if (!OneSwapConfig.get().enabled || mc.player == null || current.elapsed() > 60
                || (pearl == null ? current.elapsed() > SYNC_LIMIT
                : pearl.isRemoved() || pearl.getEntityWorld() != mc.world || pearl.getOwner() != mc.player)) {
            current = null;
        }
    }

    static Flight current() {
        return current;
    }

    public static void reset() {
        current = null;
        tick = 0;
    }
}
