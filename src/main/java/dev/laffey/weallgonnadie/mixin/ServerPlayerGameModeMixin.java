package dev.laffey.weallgonnadie.mixin;

import dev.laffey.weallgonnadie.WeAllGonnaDieManager;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.ServerPlayerGameMode;
import net.minecraft.world.level.GameType;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.ArrayDeque;

@Mixin(ServerPlayerGameMode.class)
public abstract class ServerPlayerGameModeMixin {
    @Unique
    private static final ThreadLocal<ArrayDeque<GameType>> WEALLGONNADIE$PREV_MODE_STACK =
            ThreadLocal.withInitial(ArrayDeque::new);

    @Shadow
    @Final
    protected ServerPlayer player;

    @Shadow
    public abstract GameType getGameModeForPlayer();

    @Inject(method = "changeGameModeForPlayer", at = @At("HEAD"))
    private void weallgonnadie$beforeGameModeChange(GameType newMode, CallbackInfoReturnable<Boolean> cir) {
        WEALLGONNADIE$PREV_MODE_STACK.get().push(this.getGameModeForPlayer());
    }

    @Inject(method = "changeGameModeForPlayer", at = @At("RETURN"))
    private void weallgonnadie$afterGameModeChange(GameType newMode, CallbackInfoReturnable<Boolean> cir) {
        ArrayDeque<GameType> stack = WEALLGONNADIE$PREV_MODE_STACK.get();
        if (stack.isEmpty()) {
            return;
        }
        GameType oldMode = stack.pop();
        if (cir.getReturnValueZ()) {
            WeAllGonnaDieManager.onGameModeChanged(this.player, oldMode, this.getGameModeForPlayer());
        }
    }
}
