package com.oneswap.mixin;

import com.oneswap.OneSwapClient;
import net.minecraft.client.option.KeyBinding;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 直接接管原版「交换主副手」键。
 *
 * <p>F 在本模组里是胸甲槽的主键（点按穿鞘翅、长按起飞），所以原版换手必须彻底消失——
 * 不是「等原版要处理时抢先排空」，而是在按键语义这一层就不再返回「按下过」。</p>
 *
 * <p>为什么不满足于在 tick 头部排空排队事件：那套做法依赖「本模组的 tick 回调一定早于
 * 原版 {@code handleInputEvents}」。同一个 tick 内确实成立，但界面开着时原版压根不处理按键，
 * 事件会一直积攒到关界面那一 tick 才被消费；只要中间有一次排空没赶上，玩家就会莫名其妙
 * 换了一次副手。在这里拦截与 tick 顺序、界面开关全都无关。</p>
 *
 * <p>只拦 {@code options.swapHandsKey} 这一个实例，其它键一律放行；拦截时顺手把
 * {@code timesPressed} 清零，免得积压的按下次数在本模组关闭后一次性补发。</p>
 */
@Mixin(KeyBinding.class)
public abstract class KeyBindingMixin {

    @Shadow
    private int timesPressed;

    @Inject(method = "wasPressed", at = @At("HEAD"), cancellable = true)
    private void oneswap$claimSwapHandsKey(CallbackInfoReturnable<Boolean> cir) {
        if (!OneSwapClient.claimsSwapHandsKey((KeyBinding) (Object) this)) {
            return;
        }
        timesPressed = 0;
        cir.setReturnValue(false);
    }
}
