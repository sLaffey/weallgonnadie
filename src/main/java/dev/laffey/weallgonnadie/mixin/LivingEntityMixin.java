package dev.laffey.weallgonnadie.mixin;

import dev.laffey.weallgonnadie.WeAllGonnaDieManager;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(LivingEntity.class)
public abstract class LivingEntityMixin {
    @Inject(method = "hurtServer", at = @At("HEAD"))
    private void weallgonnadie$beforeHurtServer(
            ServerLevel level, DamageSource source, float damage, CallbackInfoReturnable<Boolean> cir) {
        if ((Object) this instanceof ServerPlayer player) {
            WeAllGonnaDieManager.beginHealthWatch(player);
        }
    }

    @Inject(method = "hurtServer", at = @At("RETURN"))
    private void weallgonnadie$afterHurtServer(
            ServerLevel level, DamageSource source, float damage, CallbackInfoReturnable<Boolean> cir) {
        if ((Object) this instanceof ServerPlayer player) {
            WeAllGonnaDieManager.endHealthWatch(player);
        }
    }

    @Inject(method = "heal", at = @At("HEAD"))
    private void weallgonnadie$beforeHeal(float heal, CallbackInfo ci) {
        if ((Object) this instanceof ServerPlayer player) {
            WeAllGonnaDieManager.beginHealthWatch(player);
        }
    }

    @Inject(method = "heal", at = @At("RETURN"))
    private void weallgonnadie$afterHeal(float heal, CallbackInfo ci) {
        if ((Object) this instanceof ServerPlayer player) {
            WeAllGonnaDieManager.endHealthWatch(player);
        }
    }

    @Inject(method = "healNaturally", at = @At("HEAD"))
    private void weallgonnadie$beforeHealNaturally(float heal, CallbackInfo ci) {
        if ((Object) this instanceof ServerPlayer player) {
            WeAllGonnaDieManager.beginHealthWatch(player);
        }
    }

    @Inject(method = "healNaturally", at = @At("RETURN"))
    private void weallgonnadie$afterHealNaturally(float heal, CallbackInfo ci) {
        if ((Object) this instanceof ServerPlayer player) {
            WeAllGonnaDieManager.endHealthWatch(player);
        }
    }
}
