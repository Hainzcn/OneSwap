package com.oneswap.core;

import com.oneswap.config.LandingMode;
import com.oneswap.config.LandingMode.Tool;
import com.oneswap.config.OneSwapConfig;
import net.minecraft.block.BlockState;
import net.minecraft.block.CraftingTableBlock;
import net.minecraft.block.FluidFillable;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.entity.Entity;
import net.minecraft.entity.effect.StatusEffects;
import net.minecraft.item.Items;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.RaycastContext;
import net.minecraft.world.attribute.EnvironmentAttributes;

import java.util.List;

/** 只对已预测到的着陆面出手。连续下落中最多使用一次，原版手动输入和未完成的连招优先。 */
public final class LandingAssist {
    private static final int HORIZON = 5;
    private static boolean used;

    record Landing(Vec3d feet, int tick, double drop) {
    }

    record Rescue(Tool tool, Vec3d direction, BlockHitResult surface) {
    }

    private LandingAssist() {
    }

    public static void reset() {
        used = false;
    }

    public static void tick(MinecraftClient mc) {
        ClientPlayerEntity player = mc.player;
        OneSwapConfig cfg = OneSwapConfig.get();
        if (player == null || player.isOnGround() || player.isTouchingWater() || player.getVelocity().y >= 0) {
            reset();
            return;
        }
        if (used || !cfg.autoLanding() || HotbarUse.usedThisTick(player) || PearlCatch.getInstance().active()
                || mc.options.useKey.isPressed() || mc.options.attackKey.isPressed()) {
            return;
        }
        Rescue rescue = predict(mc, cfg.landingMode);
        if (rescue == null) {
            return;
        }
        HotbarUse.Result result = switch (rescue.tool()) {
            case WATER -> HotbarUse.perform(mc, Items.WATER_BUCKET, HotbarUse.Aim.toward(rescue.direction()), HotbarUse.Return.NOW);
            case WIND -> HotbarUse.perform(mc, Items.WIND_CHARGE, HotbarUse.Aim.toward(rescue.direction()), HotbarUse.Return.NOW);
            case SNOW -> HotbarUse.place(mc, Items.POWDER_SNOW_BUCKET, rescue.surface());
        };
        used = result == HotbarUse.Result.USED;
    }

    static Rescue predict(MinecraftClient mc, LandingMode mode) {
        ClientPlayerEntity player = mc.player;
        if (mc.world == null || mc.interactionManager == null || mc.currentScreen != null
                || player == null || !player.isAlive() || player.isSpectator() || player.isInCreativeMode()
                || player.isOnGround() || player.isGliding() || player.hasVehicle() || player.isClimbing()
                || player.isTouchingWater() || player.isInLava() || player.hasNoGravity() || player.getAbilities().flying
                || player.hasStatusEffect(StatusEffects.SLOW_FALLING) || player.hasStatusEffect(StatusEffects.LEVITATION)
                || player.getVelocity().y >= -0.2 || player.fallDistance <= 0 || used) {
            return null;
        }
        Landing landing = landing(mc, player);
        if (landing == null || player.fallDistance + landing.drop() < OneSwapConfig.get().landingMinFall
                || player.fallDistance + landing.drop() <= player.getSafeFallDistance()) {
            return null;
        }
        Vec3d eye = player.getEyePos();
        Vec3d feet = landing.feet();
        BlockPos surface = BlockPos.ofFloored(feet.add(0, -0.01, 0));
        BlockPos above = surface.up();
        if (!mc.world.isChunkLoaded(surface.getX() >> 4, surface.getZ() >> 4)
                || !mc.world.isInBuildLimit(above) || !mc.world.getWorldBorder().contains(surface)
                || !mc.world.getBlockState(above).isAir()) {
            return null;
        }
        BlockState state = mc.world.getBlockState(surface);
        if (!state.isSideSolidFullSquare(mc.world, surface, Direction.UP)
                || Math.abs(feet.y - above.getY()) > 0.01) {
            return null;
        }
        Vec3d aim = new Vec3d(Math.clamp(feet.x, surface.getX() + 0.1, surface.getX() + 0.9),
                feet.y, Math.clamp(feet.z, surface.getZ() + 0.1, surface.getZ() + 0.9));
        Vec3d delta = aim.subtract(eye);
        if (!ProjectilePath.clear(mc, eye, aim.add(0, 0.02, 0), null)) {
            return null;
        }
        BlockHitResult hit = mc.world.raycast(new RaycastContext(eye, aim.add(0, -0.02, 0),
                RaycastContext.ShapeType.OUTLINE, RaycastContext.FluidHandling.NONE, player));
        boolean place = hit.getType() == HitResult.Type.BLOCK && hit.getSide() == Direction.UP
                && hit.getBlockPos().equals(surface) && delta.length() <= player.getBlockInteractionRange()
                && player.canModifyBlocks() && mc.world.canEntityModifyAt(player, surface);
        boolean water = place && !(state.getBlock() instanceof FluidFillable)
                && !mc.world.getEnvironmentAttributes().getAttributeValue(EnvironmentAttributes.WATER_EVAPORATES_GAMEPLAY, above)
                && HotbarUse.canUse(mc, Items.WATER_BUCKET);
        boolean snow = place && !state.hasBlockEntity() && !(state.getBlock() instanceof CraftingTableBlock)
                && HotbarUse.canUse(mc, Items.POWDER_SNOW_BUCKET);
        LandingPhysics.Wind wind = LandingPhysics.wind(delta, Targeting.carry(player));
        boolean charge = wind != null && HotbarUse.canUse(mc, Items.WIND_CHARGE)
                && LandingPhysics.inWindow(landing.drop(), player.getVelocity(), player.getFinalGravity(), landing.tick(), wind.time());
        Tool tool = mode.choose(water, charge, snow);
        if (tool == null) {
            return null;
        }
        return new Rescue(tool, tool == Tool.WIND ? wind.direction() : delta.normalize(), hit);
    }

    private static Landing landing(MinecraftClient mc, ClientPlayerEntity player) {
        Box box = player.getBoundingBox();
        Vec3d velocity = player.getVelocity();
        for (int tick = 1; tick <= HORIZON; tick++) {
            Vec3d moved = Entity.adjustMovementForCollisions(player, velocity, box, mc.world, List.of());
            box = box.offset(moved);
            if (moved.y > velocity.y + 1e-6) {
                Vec3d center = box.getCenter();
                return new Landing(new Vec3d(center.x, box.minY, center.z), tick, player.getY() - box.minY);
            }
            velocity = LandingPhysics.nextVelocity(moved, player.getFinalGravity());
        }
        return null;
    }
}
