package dev.laffey.weallgonnadie.dev;

import io.netty.channel.ChannelFutureListener;
import io.netty.channel.embedded.EmbeddedChannel;
import net.minecraft.network.Connection;
import net.minecraft.network.DisconnectionDetails;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.common.ClientboundKeepAlivePacket;
import net.minecraft.network.protocol.common.ServerboundKeepAlivePacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerCommonPacketListenerImpl;
import org.jspecify.annotations.Nullable;

/**
 * In-memory no-op {@link Connection} for development-only fake players.
 * Drops outbound packets except keep-alives, which are echoed back on the
 * server thread so bots never time out.
 */
public class FakeConnection extends Connection {
    private final MinecraftServer server;
    private volatile boolean connected = true;

    public FakeConnection(MinecraftServer server) {
        super(PacketFlow.SERVERBOUND);
        this.server = server;
        new EmbeddedChannel(this);
    }

    @Override
    public boolean isConnected() {
        return this.connected;
    }

    @Override
    public void send(Packet<?> packet, @Nullable ChannelFutureListener listener, boolean flush) {
        if (!this.connected) {
            return;
        }
        if (packet instanceof ClientboundKeepAlivePacket keepAlive
                && this.getPacketListener() instanceof ServerCommonPacketListenerImpl commonListener) {
            long id = keepAlive.getId();
            this.server.execute(() -> {
                if (this.connected) {
                    commonListener.handleKeepAlive(new ServerboundKeepAlivePacket(id));
                }
            });
        }
    }

    @Override
    public void disconnect(DisconnectionDetails details) {
        this.connected = false;
    }

    @Override
    public void disconnectNonBlocking(DisconnectionDetails details) {
        this.connected = false;
    }
}
