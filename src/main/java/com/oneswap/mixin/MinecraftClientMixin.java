package com.oneswap.mixin;

import com.oneswap.core.GlideFirework;
import com.oneswap.core.SwapController;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 长矛秒切的两个入口：左键 {@code doAttack}、右键 {@code doItemUse}。
 *
 * <p>两边都只做一件事——问 {@link SwapController#tryLunge} 要不要接管这次点击，要接管就
 * <b>取消原版</b>（前刺已由我们自己发出 {@code PlayerActionC2SPacket.STAB}）。</p>
 *
 * <p>为什么连左键也要取消原版：原版 {@code doAttack} 里那句
 * {@code isBelowMinimumAttackCharge(stack, 0)} 是拿 {@code ATTACK_SPEED} 属性算蓄力的，而这个属性
 * 要等本 tick 的实体更新（{@code world.tickEntities → LivingEntity#tick → sendEquipmentChanges}）
 * 才按新武器刷新。所以「HEAD 里换成矛、再让原版往下跑」这条路，蓄力门禁读到的永远是换出去之前
 * 那把剑/斧的攻速，突进就被锁成剑/斧的节奏；打完 {@code beforePlayerAttack()} 又把
 * {@code ticksSinceLastAttack} 归零，冷却条也按剑/斧重算。详见 {@link SwapController#tryLunge}。</p>
 *
 * <p>分工是「<b>右键预备、左键突进</b>」：右键把剑/斧换成空手（{@link SwapController#tryLunge}
 * 的 {@code leftClick = false} 分支），左键再按下去时手上真的是空手，{@code ATTACK_SPEED} 已经
 * 跨 tick 刷成 4.0，原版蓄力门禁自然只要求 5 tick。松开右键由
 * {@link SwapController#onClientTick} 把原武器换回来。</p>
 *
 * <p>这里不再需要处理 {@code itemUseCooldown}：预备是幂等的（已经预备过就吞掉重复派发），
 * 按住右键时原版每 tick 多调几次 {@code doItemUse} 也只是被吞掉，不会重复换手。</p>
 */
@Mixin(MinecraftClient.class)
public abstract class MinecraftClientMixin {

    /**
     * 左键：<b>突进</b>。名单放行的手持物（默认含空手）单击 → 一记前刺。
     *
     * <p>判断不成立时直接放行，原版的挖方块、普通挥击、重锤路径都不受影响；手持黑名单里的物品
     * （默认含剑/斧/镐/铲/锄/木棍）也走这条路放行，于是原版挥击照旧——这正是「手持剑斧左键不突进」。
     * 想突进就先按住右键进入预备状态，那时手上是空手，这一下就会被接管。</p>
     */
    @Inject(method = "doAttack", at = @At("HEAD"), cancellable = true)
    private void oneswap$beforeDoAttack(CallbackInfoReturnable<Boolean> cir) {
        MinecraftClient mc = (MinecraftClient) (Object) this;
        ClientPlayerEntity player = mc.player;
        if (player != null && SwapController.getInstance().tryLunge(mc, player, true)) {
            // 这一下已经按前刺打出去了，原版 doAttack 不能再跑一遍（否则会多一次普通挥击）
            cir.setReturnValue(false);
        }
    }

    /**
     * 右键：<b>预备</b>。手持剑/斧时按下右键 → 把武器暂时换成空手，等玩家自己按左键突进。
     *
     * <p>原版 {@code doItemUse} 只负责「使用物品 / 与方块或实体交互」，里面没有任何攻击入口，
     * 所以换手这一步必须整段接管。判断不成立时放行，放置、开箱、举盾、进食都不受影响。</p>
     *
     * <p><b>穿着鞘翅 + 手持剑/斧是唯一的例外</b>：这个组合下右键全部归 {@link GlideFirework}
     * 的烟花护航管（见 {@link GlideFirework#blocksSpearPrep}），不分滑翔与否，主手<b>不能</b>
     * 换成空手——右手一空，副手这次右键就永远用不上了。护航接管时取消原版、由它自己按节奏
     * 发射（没滑翔时先持续按着直到首发）；护航不接管（背包里没有烟花）时原样放行给原版，
     * 但同样跳过预备路径。</p>
     */
    @Inject(method = "doItemUse", at = @At("HEAD"), cancellable = true)
    private void oneswap$beforeDoItemUse(CallbackInfo ci) {
        MinecraftClient mc = (MinecraftClient) (Object) this;
        ClientPlayerEntity player = mc.player;
        if (player == null) {
            return;
        }
        GlideFirework fireworks = GlideFirework.getInstance();
        if (fireworks.isFiring()) {
            // 护航自己发的那一发：原样放行给原版，既不能取消，也不能被预备突进抢走
            return;
        }
        if (fireworks.blocksSpearPrep(mc, player)) {
            if (fireworks.onRightClick(mc, player)) {
                ci.cancel();
            }
            return;
        }
        if (SwapController.getInstance().tryLunge(mc, player, false)) {
            ci.cancel();
        }
    }
}
