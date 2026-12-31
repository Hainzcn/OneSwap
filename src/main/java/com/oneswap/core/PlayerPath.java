package com.oneswap.core;

import com.oneswap.mixin.FireworkRocketAccessor;
import com.oneswap.mixin.LivingEntityAccessor;
import net.minecraft.client.MinecraftClient;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.entity.effect.StatusEffects;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityPose;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.entity.projectile.FireworkRocketEntity;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.ChunkSectionPos;
import net.minecraft.util.math.Vec3d;

import java.util.ArrayList;
import java.util.List;
import java.util.function.UnaryOperator;

/** 刻末为零点。眼位与继承位移取同一帧，运动模型的速度只用于推进下一帧。 */
final class PlayerPath {
    static final int HORIZON = 80;
    record Frame(Box body, Vec3d eye, Vec3d carry, Vec3d velocity, boolean grounded, boolean reliable) {
        Vec3d feet() {
            return body.getHorizontalCenter();
        }
    }

    record Landing(Vec3d feet, int tick, double drop) {}

    @FunctionalInterface
    interface Motion {
        Vec3d step(Vec3d velocity, int tick);

        default Vec3d afterMove(Vec3d velocity, int tick) {
            return velocity;
        }
    }

    interface Terrain {
        Vec3d adjust(Box body, Vec3d step);

        default boolean known(Box body) {
            return true;
        }
    }

    private static PlayerPath cached;
    private static int age;
    private static Object owner;
    private final List<Frame> frames = new ArrayList<>();
    private final Motion motion;
    private final Terrain terrain;
    private PlayerPath immediateFold;

    PlayerPath(Frame initial, Motion motion, Terrain terrain) {
        frames.add(initial);
        this.motion = motion;
        this.terrain = terrain;
    }

    static PlayerPath of(MinecraftClient mc) {
        var player = mc.player;
        if (owner != player || age != player.age) {
            owner = player;
            age = player.age;
            Vec3d carry = Targeting.carry(player);
            Motion motion;
            if (player.isGliding()) {
                motion = glide(((LivingEntityAccessor) player)::oneswap$calcGlidingVelocity,
                        player.getRotationVector(), boostTicks(mc));
            } else if (player.getAbilities().flying || player.isTouchingWater() || player.isOnGround()) {
                motion = (v, t) -> v;
            } else {
                motion = falling(player.getFinalGravity(), airControl(player));
            }
            Vec3d velocity = player.isOnGround() || player.getAbilities().flying ? carry : player.getVelocity();
            var first = new Frame(player.getBoundingBox(), player.getEyePos(), carry, velocity,
                    player.isOnGround(), true);
            cached = new PlayerPath(first, motion, terrain(mc));
        }
        return cached;
    }

    static boolean canFall(ClientPlayerEntity player) {
        return !player.hasNoGravity() && !player.isTouchingWater() && !player.isInLava() && !player.hasVehicle()
                && !player.getAbilities().flying && !player.isClimbing()
                && !player.hasStatusEffect(StatusEffects.SLOW_FALLING) && !player.hasStatusEffect(StatusEffects.LEVITATION);
    }

    static void clear() {
        owner = null;
        cached = null;
    }

    static boolean loaded(MinecraftClient mc, Box body) {
        if (!mc.world.getWorldBorder().contains(body)) return false;
        int maxX = ChunkSectionPos.getSectionCoord(Math.nextDown(body.maxX));
        int maxZ = ChunkSectionPos.getSectionCoord(Math.nextDown(body.maxZ));
        for (int x = ChunkSectionPos.getSectionCoord(body.minX); x <= maxX; x++) {
            for (int z = ChunkSectionPos.getSectionCoord(body.minZ); z <= maxZ; z++) {
                if (!mc.world.getChunkManager().isChunkLoaded(x, z)) return false;
            }
        }
        return true;
    }

    static Terrain terrain(MinecraftClient mc) {
        return new Terrain() {
            public Vec3d adjust(Box body, Vec3d step) {
                return Entity.adjustMovementForCollisions(mc.player, step, body, mc.world, List.of());
            }

            public boolean known(Box body) {
                var pos = BlockPos.ofFloored(body.getHorizontalCenter());
                return loaded(mc, body) && !mc.world.isOutOfHeightLimit(pos) && mc.world.getFluidState(pos).isEmpty();
            }
        };
    }

    private static int boostTicks(MinecraftClient mc) {
        int boost = 0;
        for (var rocket : mc.world.getEntitiesByClass(FireworkRocketEntity.class, mc.player.getBoundingBox().expand(4),
                r -> ((FireworkRocketAccessor) r).oneswap$getShooter() == mc.player)) {
            var fireworks = rocket.getStack().get(DataComponentTypes.FIREWORKS);
            int flight = fireworks == null ? 0 : fireworks.flightDuration();
            // 服务端的两次寿命随机数未同步，按其均值估算。
            boost = Math.max(boost, Math.max(1, 10 * (1 + flight) + 6 - rocket.age));
        }
        return boost;
    }

    static Vec3d airControl(PlayerEntity player) {
        return airControl(player.sidewaysSpeed, player.forwardSpeed, player.getYaw(), player.isSprinting());
    }

    // 1.21.11 刻末的移动输入已乘 0.98。下次移动前按原版空中加速度沿视角水平轴施加。
    static Vec3d airControl(float sideways, float forward, float yaw, boolean sprinting) {
        Vec3d input = new Vec3d(sideways, 0, forward);
        if (input.lengthSquared() < 1e-7) return Vec3d.ZERO;
        if (input.lengthSquared() > 1) input = input.normalize();
        return input.multiply(sprinting ? 0.026F : 0.02F).rotateY((float) Math.toRadians(-yaw));
    }

    static Motion falling(double gravity, Vec3d control) {
        return new Motion() {
            public Vec3d step(Vec3d velocity, int tick) {
                return velocity.add(control);
            }

            public Vec3d afterMove(Vec3d velocity, int tick) {
                return LandingPhysics.nextVelocity(velocity, gravity);
            }
        };
    }

    PlayerPath folded(MinecraftClient mc, int tick) {
        if (tick == 0 && immediateFold != null) return immediateFold;
        var player = mc.player;
        var source = at(tick);
        var feet = source.feet();
        var body = player.getDimensions(EntityPose.STANDING).getBoxAt(feet);
        if (!source.reliable || !mc.world.isSpaceEmpty(player, body)) return null;
        var first = new Frame(body, feet.add(0, player.getEyeHeight(EntityPose.STANDING), 0),
                source.carry, source.velocity, false, true);
        var path = new PlayerPath(first, falling(player.getFinalGravity(), airControl(player)), terrain);
        if (tick == 0) immediateFold = path;
        return path;
    }

    PlayerPath impulse(Vec3d boost) {
        var start = at(0);
        return new PlayerPath(new Frame(start.body, start.eye, start.carry, start.velocity.add(boost),
                start.grounded, start.reliable), motion, terrain);
    }

    static Motion glide(UnaryOperator<Vec3d> physics, Vec3d look, int boostTicks) {
        // 观测速度已含本刻烟花推力。滑翔在移动前计算，下一次推力在移动后生效。
        Vec3d thrust = look.multiply(0.85);
        return new Motion() {
            public Vec3d step(Vec3d velocity, int tick) {
                return physics.apply(velocity);
            }

            public Vec3d afterMove(Vec3d velocity, int tick) {
                return tick <= boostTicks ? velocity.multiply(0.5).add(thrust) : velocity;
            }
        };
    }

    Frame at(int tick) {
        return advance(tick, false);
    }

    private Frame advance(int tick, boolean descending) {
        while (frames.size() <= tick) {
            Frame prior = frames.getLast();
            Vec3d step = motion.step(prior.velocity, frames.size());
            if (descending && step.y >= 0) return null;
            if (prior.grounded && step.y < 0) step = step.multiply(1, 0, 1);
            if (!prior.reliable || step.lengthSquared() < 1e-12 && prior.grounded) {
                frames.add(prior.reliable && prior.carry.lengthSquared() > 0
                        ? new Frame(prior.body, prior.eye, Vec3d.ZERO, Vec3d.ZERO, true, true) : prior);
                continue;
            }
            boolean known = terrain.known(prior.body.offset(step));
            Vec3d move = known ? terrain.adjust(prior.body, step) : Vec3d.ZERO;
            boolean grounded = move.y > step.y + 1e-6 || prior.grounded && step.y == 0;
            Vec3d next = new Vec3d(move.x == step.x ? step.x : 0,
                    move.y == step.y ? step.y : 0, move.z == step.z ? step.z : 0);
            if (known && !grounded) next = motion.afterMove(next, frames.size());
            frames.add(new Frame(prior.body.offset(move), prior.eye.add(move),
                    grounded ? move.multiply(1, 0, 1) : move, next, grounded, known));
        }
        return frames.get(tick);
    }

    Landing landing(int horizon) {
        for (int t = 1; t <= horizon; t++) {
            var f = at(t);
            if (!f.reliable) return null;
            if (f.grounded) return new Landing(f.feet(), t, at(0).feet().y - f.feet().y);
        }
        return null;
    }

    PearlBallistics.Shot shot(int tick) {
        Frame f = at(tick);
        return new PearlBallistics.Shot(f.eye, f.carry);
    }

    List<Vec3d> descent(double height, int ticks) {
        var eyes = new ArrayList<Vec3d>(ticks + 1);
        for (int i = 0; i <= ticks; i++) {
            var f = advance(i, true);
            if (f == null) break;
            Vec3d eye = f.feet().add(0, height, 0);
            if (i > 0 && (!f.reliable || f.grounded || eye.y >= eyes.getLast().y)) break;
            eyes.add(eye);
            if (eye.y < eyes.getFirst().y - TargetScan.RANGE) break;
        }
        return eyes;
    }
}
