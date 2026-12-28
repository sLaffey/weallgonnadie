package dev.laffey.weallgonnadie.mixin;

import dev.laffey.weallgonnadie.WeAllGonnaDieManager;
import net.minecraft.network.Connection;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.server.players.PlayerList;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(PlayerList.class)
public abstract class PlayerListMixin {
    @Inject(method = "placeNewPlayer", at = @At("TAIL"))
    private void weallgonnadie$onPlayerJoin(
            Connection connection, ServerPlayer player, CommonListenerCookie cookie, CallbackInfo ci) {
        WeAllGonnaDieManager.onPlayerJoin(player);
    }

    @Inject(method = "remove", at = @At("TAIL"))
    private void weallgonnadie$onPlayerLeave(ServerPlayer player, CallbackInfo ci) {
        WeAllGonnaDieManager.onPlayerLeave(player);
    }
}
