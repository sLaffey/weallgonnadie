package dev.laffey.weallgonnadie.mixin;

import dev.laffey.weallgonnadie.WeAllGonnaDieManager;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.damagesource.DamageSource;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ServerPlayer.class)
public abstract class ServerPlayerMixin {
    @Inject(method = "die", at = @At("HEAD"))
    private void weallgonnadie$beforeDie(DamageSource source, CallbackInfo ci) {
        WeAllGonnaDieManager.beforePlayerDie((ServerPlayer) (Object) this, source);
    }

    @Inject(method = "die", at = @At("RETURN"))
    private void weallgonnadie$afterDie(DamageSource source, CallbackInfo ci) {
        WeAllGonnaDieManager.afterPlayerDie((ServerPlayer) (Object) this);
    }
}
