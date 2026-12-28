package dev.laffey.weallgonnadie.mixin;

import dev.laffey.weallgonnadie.WeAllGonnaDieManager;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.damagesource.CombatTracker;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(CombatTracker.class)
public abstract class CombatTrackerMixin {
    @Shadow
    @Final
    private LivingEntity mob;

    @Inject(method = "getDeathMessage", at = @At("HEAD"), cancellable = true)
    private void weallgonnadie$overrideLinkedDeathMessage(CallbackInfoReturnable<Component> cir) {
        if (this.mob instanceof ServerPlayer player) {
            Component custom = WeAllGonnaDieManager.getLinkedDeathMessage(player);
            if (custom != null) {
                cir.setReturnValue(custom);
            }
        }
    }
}
