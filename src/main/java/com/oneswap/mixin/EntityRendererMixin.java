package com.oneswap.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.oneswap.core.EnemyMarks;
import net.minecraft.client.render.entity.EntityRenderer;
import net.minecraft.client.render.entity.state.EntityRenderState;
import net.minecraft.entity.Entity;
import org.objectweb.asm.Opcodes;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(EntityRenderer.class)
public abstract class EntityRendererMixin {
    @WrapOperation(method = "updateRenderState", at = @At(value = "FIELD",
            target = "Lnet/minecraft/client/render/entity/state/EntityRenderState;outlineColor:I", opcode = Opcodes.PUTFIELD))
    private void oneswap$outline(EntityRenderState state, int color, Operation<Void> original,
                                 @Local(argsOnly = true) Entity entity) {
        original.call(state, EnemyMarks.highlight(entity) ? 0xFFFF425A : color);
    }
}
