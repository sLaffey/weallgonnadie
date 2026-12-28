package dev.laffey.weallgonnadie.dev;

import com.mojang.authlib.GameProfile;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.minecraft.core.UUIDUtil;
import net.minecraft.gametest.framework.GameTestServer;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ServerboundClientCommandPacket;
import net.minecraft.network.protocol.game.ServerboundPlayerLoadedPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.world.level.GameType;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Manages lifecycle, spawning, removal, and health actions for
 * development-only fake bots.
 */
public final class FakeBotManager {
    private static final Set<UUID> BOT_UUIDS = ConcurrentHashMap.newKeySet();
    private static final String[] DEFAULT_BOT_NAMES = {"BotAlice", "BotBob", "BotCharlie"};
    private static boolean initialized;

    private FakeBotManager() {
    }

    public static void init() {
        if (initialized) {
            return;
        }
        initialized = true;

        ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> {
            if (server instanceof GameTestServer) {
                return;
            }
            ServerPlayer player = handler.player;
            if (isBot(player)) {
                return;
            }
            if (!getOnlineBots(server).isEmpty()) {
                return;
            }
            server.execute(() -> {
                if (player.hasDisconnected() || !getOnlineBots(server).isEmpty()) {
                    return;
                }
                List<String> spawned = spawnDefaultBots(server, player);
                if (!spawned.isEmpty()) {
                    player.sendSystemMessage(Component.literal(
                            "[weallgonnadie-dev] 已自动生成测试机器人: " + String.join(", ", spawned)
                                    + "\n常用指令: /bot list | /bot spawn <名> [模式] | /bot remove <名>"
                                    + " | /bot gamemode <名> <模式> | /bot damage <名> <数值>"
                                    + " | /bot heal <名> <数值> | /bot kill <名> | /bot respawn <名>"
                                    + "\n模组指令(需开启作弊/OP 2级): /weallgonnadie status | mode | set | reload"));
                }
            });
        });

        ServerLifecycleEvents.SERVER_STOPPING.register(FakeBotManager::removeAllBots);
    }

    public static boolean isBot(UUID uuid) {
        return uuid != null && BOT_UUIDS.contains(uuid);
    }

    public static boolean isBot(ServerPlayer player) {
        return player != null && isBot(player.getUUID());
    }

    public static Vec3 computeFrontPosition(Vec3 origin, float yawDegrees, double forward, double right) {
        double rad = Math.toRadians(yawDegrees);
        double forwardX = -Math.sin(rad);
        double forwardZ = Math.cos(rad);
        double rightX = -forwardZ;
        double rightZ = forwardX;
        return new Vec3(
                origin.x + forwardX * forward + rightX * right,
                origin.y,
                origin.z + forwardZ * forward + rightZ * right);
    }

    public static float computeYawFacing(Vec3 from, Vec3 target) {
        return (float) Math.toDegrees(Math.atan2(-(target.x - from.x), target.z - from.z));
    }

    private static List<String> spawnDefaultBots(MinecraftServer server, ServerPlayer player) {
        ServerLevel level = player.level();
        Vec3 origin = player.position();
        float yaw = player.getYRot();
        double[][] offsets = {
                {2.8, -1.6},
                {3.0, 0.0},
                {2.8, 1.6}
        };
        List<String> spawned = new ArrayList<>();
        for (int i = 0; i < DEFAULT_BOT_NAMES.length; i++) {
            String name = DEFAULT_BOT_NAMES[i];
            Vec3 pos = computeFrontPosition(origin, yaw, offsets[i][0], offsets[i][1]);
            float botYaw = computeYawFacing(pos, origin);
            ServerPlayer bot = spawnBot(server, level, pos, botYaw, name, GameType.SURVIVAL);
            if (bot != null) {
                spawned.add(name);
            }
        }
        return spawned;
    }

    public static ServerPlayer spawnBot(
            MinecraftServer server, ServerLevel level, Vec3 pos, float yaw, String name, GameType mode) {
        UUID uuid = UUIDUtil.createOfflinePlayerUUID(name);
        if (server.getPlayerList().getPlayer(uuid) != null
                || server.getPlayerList().getPlayerByName(name) != null) {
            return null;
        }

        BOT_UUIDS.add(uuid);
        CommonListenerCookie cookie = CommonListenerCookie.createInitial(new GameProfile(uuid, name), false);
        ServerPlayer bot = new ServerPlayer(server, level, cookie.gameProfile(), cookie.clientInformation());
        FakeConnection connection = new FakeConnection(server);
        try {
            server.getPlayerList().placeNewPlayer(connection, bot, cookie);
        } catch (RuntimeException | Error e) {
            BOT_UUIDS.remove(uuid);
            throw e;
        }
        bot.snapTo(pos.x, pos.y, pos.z, yaw, 0.0F);
        bot.setYHeadRot(yaw);
        bot.gameMode.changeGameModeForPlayer(mode);
        bot.connection.handleAcceptPlayerLoad(new ServerboundPlayerLoadedPacket());
        bot.setInvulnerableTime(0);
        bot.damageCooldownTime = 0;
        return bot;
    }

    public static boolean removeBot(MinecraftServer server, String name) {
        ServerPlayer bot = findBot(server, name);
        if (bot == null) {
            return false;
        }
        UUID uuid = bot.getUUID();
        server.getPlayerList().remove(bot);
        BOT_UUIDS.remove(uuid);
        return true;
    }

    public static void removeAllBots(MinecraftServer server) {
        if (server != null) {
            for (ServerPlayer bot : new ArrayList<>(getOnlineBots(server))) {
                server.getPlayerList().remove(bot);
            }
        }
        BOT_UUIDS.clear();
    }

    public static boolean setGameMode(ServerPlayer bot, GameType mode) {
        return bot.setGameMode(mode);
    }

    public static boolean damageBot(ServerPlayer bot, float amount) {
        bot.setInvulnerableTime(0);
        bot.damageCooldownTime = 0;
        return bot.hurtServer(bot.level(), bot.damageSources().generic(), amount);
    }

    public static void healBot(ServerPlayer bot, float amount) {
        bot.heal(amount);
    }

    public static void killBot(ServerPlayer bot) {
        bot.setInvulnerableTime(0);
        bot.damageCooldownTime = 0;
        bot.kill(bot.level());
    }

    public static ServerPlayer respawnBot(MinecraftServer server, ServerPlayer bot) {
        if (server == null || bot == null || !bot.isDeadOrDying()) {
            return null;
        }
        UUID uuid = bot.getUUID();
        bot.connection.handleClientCommand(
                new ServerboundClientCommandPacket(ServerboundClientCommandPacket.Action.PERFORM_RESPAWN));
        ServerPlayer respawned = server.getPlayerList().getPlayer(uuid);
        if (respawned != null) {
            respawned.connection.handleAcceptPlayerLoad(new ServerboundPlayerLoadedPacket());
            respawned.setInvulnerableTime(0);
            respawned.damageCooldownTime = 0;
        }
        return respawned;
    }

    public static List<ServerPlayer> listBots(MinecraftServer server) {
        return getOnlineBots(server);
    }

    public static List<ServerPlayer> getOnlineBots(MinecraftServer server) {
        List<ServerPlayer> bots = new ArrayList<>();
        if (server == null) {
            return bots;
        }
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            if (BOT_UUIDS.contains(player.getUUID())) {
                bots.add(player);
            }
        }
        return bots;
    }

    public static ServerPlayer findBot(MinecraftServer server, String name) {
        for (ServerPlayer bot : getOnlineBots(server)) {
            if (bot.getGameProfile().name().equalsIgnoreCase(name)) {
                return bot;
            }
        }
        return null;
    }

    public static String formatBotStatus(ServerPlayer bot) {
        return String.format(Locale.ROOT,
                "%s [%s] HP %.1f/%.1f (%s)",
                bot.getGameProfile().name(),
                bot.gameMode().getName(),
                bot.getHealth(),
                bot.getMaxHealth(),
                bot.isDeadOrDying() ? "已死亡" : "存活");
    }
}
