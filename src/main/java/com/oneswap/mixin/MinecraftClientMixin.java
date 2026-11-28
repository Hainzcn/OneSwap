package com.oneswap.mixin;

import com.oneswap.core.SwapController;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 长矛秒切的注入点（左键单击那一条路）。
 *
 * <p>长矛不经过 {@code ClientPlayerInteractionManager#attackEntity}：{@code MinecraftClient#doAttack}
 * 读到主手带 {@code minecraft:piercing_weapon} 组件时，会直接调用 {@code attackWithPiercingWeapon}
 * 然后 return，走的是一条完全独立的链路（发的是 {@code PlayerActionC2SPacket.STAB}，不是
 * {@code PlayerInteractEntity}）。</p>
 *
 * <p>所以必须在 doAttack 的 HEAD 就把长矛换到主手：紧接着那句
 * {@code stack.get(DataComponentTypes.PIERCING_WEAPON)} 才能读到长矛，分支才会走前刺。
 * 换在 attackWithPiercingWeapon 里就晚了——那时组件已经取完，根本进不到这个分支。</p>
 *
 * <p>右键长按端枪走的是另一条链（{@code doItemUse} → {@code kinetic_weapon}），
 * 这里没有注入，所以蓄力端枪不会触发秒切；只有左键单击会。而 piercing 分支位于
 * 「准星类型」判断之前，对着空气/方块单击同样是一次完整前刺，与是否命中实体无关。</p>
 */
@Mixin(MinecraftClient.class)
public abstract class MinecraftClientMixin {

    /** 本次 doAttack 换出去之前的槽位；{@link SwapController#NO_SWAP} 表示没换。 */
    @Unique
    private int oneswap$spearReturnSlot = SwapController.NO_SWAP;

    @Inject(method = "doAttack", at = @At("HEAD"))
    private void oneswap$beforeDoAttack(CallbackInfoReturnable<Boolean> cir) {
        MinecraftClient mc = (MinecraftClient) (Object) this;
        ClientPlayerEntity player = mc.player;
        this.oneswap$spearReturnSlot = player == null
                ? SwapController.NO_SWAP
                : SwapController.getInstance().onPreSpearAttack(mc, player);
    }

    /** RETURN 覆盖 doAttack 的所有提前返回分支。 */
    @Inject(method = "doAttack", at = @At("RETURN"))
    private void oneswap$afterDoAttack(CallbackInfoReturnable<Boolean> cir) {
        MinecraftClient mc = (MinecraftClient) (Object) this;
        int returnSlot = this.oneswap$spearReturnSlot;
        this.oneswap$spearReturnSlot = SwapController.NO_SWAP;
        ClientPlayerEntity player = mc.player;
        if (player != null) {
            // true 只出现在两个分支：刺击成功（我们这里必然是它）或方块被打碎（已被换槽前的门禁排除）
            boolean attacked = Boolean.TRUE.equals(cir.getReturnValue());
            SwapController.getInstance().onPostSpearAttack(mc, player, returnSlot, attacked);
        }
    }
}
