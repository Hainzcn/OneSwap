package com.oneswap;

import com.oneswap.mixin.ClientPlayerInteractionManagerAccessor;
import com.oneswap.mixin.InGameHudAccessor;
import com.oneswap.mixin.LivingEntityAccessor;
import com.oneswap.mixin.MinecraftClientAccessor;
import net.minecraft.Bootstrap;
import net.minecraft.SharedConstants;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.hud.InGameHud;
import net.minecraft.client.network.ClientPlayerInteractionManager;
import net.minecraft.client.network.ClientPlayNetworkHandler;
import net.minecraft.client.render.WorldRenderer;
import net.minecraft.entity.LivingEntity;
import org.junit.jupiter.api.Test;
import org.spongepowered.asm.mixin.MixinEnvironment;

import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MixinApplyTest {
    @Test
    void clientTargetsApplyToTheMappedGameClasses() {
        SharedConstants.createGameVersion();
        Bootstrap.initialize();
        MixinEnvironment.getCurrentEnvironment().audit();
        for (var handler : new String[]{"oneswap$onSwing", "oneswap$onCombatSound", "oneswap$onEntityStatus",
                "oneswap$onExplosion", "oneswap$captureEntityDamage"}) {
            assertTrue(Arrays.stream(ClientPlayNetworkHandler.class.getDeclaredMethods())
                    .anyMatch(m -> m.getName().contains(handler)), handler);
        }
        assertTrue(Arrays.stream(WorldRenderer.class.getDeclaredMethods())
                .anyMatch(m -> m.getName().contains("oneswap$extractMarkers")));
        assertTrue(com.oneswap.mixin.CreeperAccessor.class.isAssignableFrom(net.minecraft.entity.mob.CreeperEntity.class));
        assertTrue(com.oneswap.mixin.ProjectileAccessor.class.isAssignableFrom(net.minecraft.entity.projectile.ProjectileEntity.class));
        assertTrue(com.oneswap.mixin.PersistentProjectileAccessor.class.isAssignableFrom(net.minecraft.entity.projectile.PersistentProjectileEntity.class));
        assertTrue(com.oneswap.mixin.TridentAccessor.class.isAssignableFrom(net.minecraft.entity.projectile.TridentEntity.class));
        assertTrue(MinecraftClientAccessor.class.isAssignableFrom(MinecraftClient.class));
        assertTrue(InGameHudAccessor.class.isAssignableFrom(InGameHud.class));
        assertTrue(LivingEntityAccessor.class.isAssignableFrom(LivingEntity.class));
        assertNotNull(LivingEntityAccessor.oneswap$getPotionSwirls());
        assertTrue(ClientPlayerInteractionManagerAccessor.class.isAssignableFrom(ClientPlayerInteractionManager.class));
    }
}
