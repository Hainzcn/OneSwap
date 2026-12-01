package com.oneswap.mixin;

import com.oneswap.core.CursorGuard;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 关界面的最后一刻：先把光标上那摞东西放回它原来那一格，再让原版去关。
 *
 * <p>注入在 {@link ClientPlayerEntity#closeHandledScreen()} 的 HEAD，因为这一句之后才发
 * {@code CloseHandledScreenC2SPacket}、才把 {@code currentScreenHandler} 换回
 * {@code playerScreenHandler}。放在这里有两个好处：点击包一定排在关闭包前面；槽位编号还属于
 * 当前这个界面（箱子/工作台也照样定位得到）。</p>
 *
 * <p>为什么不注入 {@code HandledScreen#close}：那条路只有「按 Esc / 点关闭按钮」会走，
 * 传送门、死亡、别的模组直接调 {@code closeHandledScreen} 的路径都漏掉；而这一句是它们共同的
 * 必经之路。具体的放回策略见 {@link CursorGuard}。</p>
 */
@Mixin(ClientPlayerEntity.class)
public abstract class ClientPlayerEntityMixin {

    @Inject(method = "closeHandledScreen", at = @At("HEAD"))
    private void oneswap$returnCursorBeforeClose(CallbackInfo ci) {
        CursorGuard.returnBeforeClose(MinecraftClient.getInstance(), (ClientPlayerEntity) (Object) this);
    }
}
