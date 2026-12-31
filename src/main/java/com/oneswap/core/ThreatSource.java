package com.oneswap.core;

import net.minecraft.client.network.AbstractClientPlayerEntity;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.entity.Entity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.mob.CreeperEntity;
import net.minecraft.entity.mob.ShulkerEntity;
import net.minecraft.entity.passive.BeeEntity;
import net.minecraft.entity.passive.LlamaEntity;
import net.minecraft.entity.passive.PandaEntity;
import net.minecraft.entity.passive.RabbitEntity;
import net.minecraft.entity.passive.SnowGolemEntity;
import net.minecraft.entity.passive.WolfEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.entity.player.SkinTextures;
import net.minecraft.registry.Registries;
import net.minecraft.util.Identifier;

import java.util.UUID;

/** 在威胁成立时保存来源身份和外观，弹体与爆炸反馈的寿命可以超过来源实体。 */
public record ThreatSource(UUID uuid, int id, Identifier type, String variant, SkinTextures skin) {
    private static final Identifier PLAYER = Identifier.ofVanilla("player");

    public boolean player() {
        return PLAYER.equals(type);
    }

    static ThreatSource shooter(PlayerEntity viewer, Entity owner) {
        return owner instanceof LivingEntity && Targeting.opponent(viewer, owner) && !owner.isInvisibleTo(viewer)
                ? of(owner) : null;
    }

    static ThreatSource of(Entity actor) {
        var type = Registries.ENTITY_TYPE.getId(actor.getType());
        return new ThreatSource(actor.getUuid(), actor.getId(), type, variant(actor, type),
                actor instanceof AbstractClientPlayerEntity player ? player.getSkin() : null);
    }

    private static String variant(Entity actor, Identifier type) {
        return switch (actor) {
            case CreeperEntity creeper when creeper.isCharged() -> "charged_creeper";
            case BeeEntity bee when bee.hasAngerTime() -> "angry_bee";
            case ShulkerEntity shulker when shulker.getColor() != null ->
                    shulker.getColor().asString().replace("gray", "grey") + "_shulker";
            case SnowGolemEntity snow when !snow.hasPumpkin() -> "sheared_golem";
            case RabbitEntity rabbit when rabbit.getVariant() == RabbitEntity.Variant.EVIL -> "caerbannog_rabbit";
            case PandaEntity panda when panda.getProductGene() == PandaEntity.Gene.BROWN -> "brown_panda";
            case LlamaEntity llama -> llama.getVariant().asString().replace("gray", "grey") + "_" + type.getPath();
            case WolfEntity wolf -> {
                var coat = wolf.get(DataComponentTypes.WOLF_VARIANT);
                String name = coat == null ? "pale" : coat.getKey().map(key -> key.getValue().getPath()).orElse("pale");
                yield name + (wolf.isTamed() ? "/tame" : wolf.hasAngerTime() ? "/angry" : "");
            }
            default -> "";
        };
    }
}
