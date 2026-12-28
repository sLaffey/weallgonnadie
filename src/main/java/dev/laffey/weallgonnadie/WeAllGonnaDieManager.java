package dev.laffey.weallgonnadie;

import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.fabricmc.fabric.api.entity.event.v1.ServerPlayerEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundHurtAnimationPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.level.GameType;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Coordinates death linking and shared health synchronization across all
 * participating online players.
 */
public final class WeAllGonnaDieManager {
    private static final float EPSILON = 1e-4F;
    private static final float MIN_ALIVE_HEALTH = 0.01F;

    private static boolean initialized;
    private static boolean propagating;
    private static Float sharedHealth;
    private static long poolVersion;

    private static final ThreadLocal<ArrayDeque<WatchFrame>> WATCH_STACK = ThreadLocal.withInitial(ArrayDeque::new);
    private static final Map<UUID, Integer> IN_FLIGHT_COUNTS = new HashMap<>();
    private static final Map<UUID, Component> PENDING_DEATH_CAUSES = new HashMap<>();
    private static ServerPlayer activeLinkedDeathTrigger;
    private static Component activeLinkedDeathCause;
    private static LinkMode activeLinkedDeathMode;

    private record WatchFrame(UUID playerId, float healthBefore, long poolVersionBefore, boolean active) {
    }

    private WeAllGonnaDieManager() {
    }

    public static void init() {
        if (initialized) {
            return;
        }
        initialized = true;

        ServerLivingEntityEvents.AFTER_DEATH.register((entity, damageSource) -> {
            if (entity instanceof ServerPlayer player) {
                onPlayerDeath(player, damageSource);
            }
        });
        ServerPlayerEvents.AFTER_RESPAWN.register(WeAllGonnaDieManager::onPlayerRespawn);
        ServerLifecycleEvents.SERVER_STOPPED.register(server -> resetRuntimeState());
    }

    public static void resetRuntimeState() {
        propagating = false;
        sharedHealth = null;
        poolVersion = 0L;
        WATCH_STACK.get().clear();
        IN_FLIGHT_COUNTS.clear();
        PENDING_DEATH_CAUSES.clear();
        activeLinkedDeathTrigger = null;
        activeLinkedDeathCause = null;
        activeLinkedDeathMode = null;
    }

    public static Float getSharedHealth() {
        return sharedHealth;
    }

    public static boolean isParticipating(ServerPlayer player) {
        if (player == null || player.hasDisconnected()) {
            return false;
        }
        GameType mode = player.gameMode.getGameModeForPlayer();
        return mode == GameType.SURVIVAL || mode == GameType.ADVENTURE;
    }

    private static boolean isAliveParticipant(ServerPlayer player) {
        return isParticipating(player) && player.isAlive() && !player.isDeadOrDying();
    }

    private static void setSharedHealth(Float value) {
        sharedHealth = value;
        poolVersion++;
    }

    public static void beginHealthWatch(ServerPlayer player) {
        boolean active = WeAllGonnaDieConfig.isEnabled()
                && WeAllGonnaDieConfig.getMode() == LinkMode.SHARED_HEALTH
                && !propagating
                && isParticipating(player)
                && !player.isDeadOrDying();
        WATCH_STACK.get().push(new WatchFrame(player.getUUID(), player.getHealth(), poolVersion, active));
        if (active) {
            IN_FLIGHT_COUNTS.merge(player.getUUID(), 1, Integer::sum);
        }
    }

    public static void endHealthWatch(ServerPlayer player) {
        ArrayDeque<WatchFrame> stack = WATCH_STACK.get();
        if (stack.isEmpty()) {
            return;
        }
        WatchFrame frame = stack.pop();
        if (!frame.active()) {
            return;
        }

        int remaining = decrementInFlight(frame.playerId());
        if (remaining > 0) {
            // Defer delta propagation to the outermost frame for this player to avoid double counting.
            return;
        }

        if (!WeAllGonnaDieConfig.isEnabled()
                || WeAllGonnaDieConfig.getMode() != LinkMode.SHARED_HEALTH
                || propagating
                || !isParticipating(player)
                || player.isDeadOrDying()) {
            return;
        }

        float delta = player.getHealth() - frame.healthBefore();
        if (Math.abs(delta) <= EPSILON) {
            return;
        }

        boolean poolChangedConcurrently = poolVersion != frame.poolVersionBefore();
        if (sharedHealth == null) {
            setSharedHealth(frame.healthBefore());
        }

        MinecraftServer server = player.level().getServer();
        List<ServerPlayer> participants = getAliveParticipants(server, null);
        float maxCap = player.getMaxHealth();
        for (ServerPlayer participant : participants) {
            if (participant.getMaxHealth() > maxCap) {
                maxCap = participant.getMaxHealth();
            }
        }

        float nextShared = Math.clamp(sharedHealth + delta, 0.0F, maxCap);
        if (nextShared <= 0.0F) {
            Component cause = player.getCombatTracker().getDeathMessage();
            if (cause == null) {
                cause = player.damageSources().generic().getLocalizedDeathMessage(player);
            }
            setSharedHealth(null);
            killAllParticipating(server, player, true, cause);
            return;
        }

        setSharedHealth(nextShared);
        propagating = true;
        try {
            for (ServerPlayer other : participants) {
                if (other == player && !poolChangedConcurrently) {
                    continue;
                }
                if (IN_FLIGHT_COUNTS.containsKey(other.getUUID())) {
                    continue;
                }
                float target = Math.clamp(nextShared, MIN_ALIVE_HEALTH, other.getMaxHealth());
                if (Math.abs(other.getHealth() - target) > EPSILON) {
                    boolean tookDamage = target < other.getHealth();
                    other.setHealth(target);
                    if (tookDamage && other != player && other.connection != null) {
                        other.connection.send(new ClientboundHurtAnimationPacket(other));
                    }
                }
            }
        } finally {
            propagating = false;
        }
    }

    private static int decrementInFlight(UUID playerId) {
        Integer current = IN_FLIGHT_COUNTS.get(playerId);
        if (current == null || current <= 1) {
            IN_FLIGHT_COUNTS.remove(playerId);
            return 0;
        }
        int next = current - 1;
        IN_FLIGHT_COUNTS.put(playerId, next);
        return next;
    }

    public static void beforePlayerDie(ServerPlayer player, DamageSource source) {
        if (!WeAllGonnaDieConfig.isEnabled() || propagating || !isParticipating(player)) {
            return;
        }
        Component cause = player.getCombatTracker().getDeathMessage();
        if (cause == null) {
            cause = source.getLocalizedDeathMessage(player);
        }
        PENDING_DEATH_CAUSES.put(player.getUUID(), cause);
    }

    public static void afterPlayerDie(ServerPlayer player) {
        if (player != null) {
            PENDING_DEATH_CAUSES.remove(player.getUUID());
        }
    }

    public static Component getLinkedDeathMessage(ServerPlayer player) {
        if (!propagating || activeLinkedDeathCause == null || activeLinkedDeathTrigger == null || player == null) {
            return null;
        }
        if (player == activeLinkedDeathTrigger) {
            return activeLinkedDeathCause.copy();
        }
        return buildLinkedDeathMessage(player, activeLinkedDeathCause, activeLinkedDeathMode);
    }

    public static Component buildLinkedDeathMessage(ServerPlayer victim, Component causeMessage, LinkMode mode) {
        if (mode == LinkMode.SHARED_HEALTH) {
            return Component.empty()
                    .append(victim.getDisplayName())
                    .append(Component.literal(" 因共享血条归零而死亡（起因："))
                    .append(causeMessage.copy())
                    .append(Component.literal("）"));
        }
        return Component.empty()
                .append(victim.getDisplayName())
                .append(Component.literal(" 一同死亡（起因："))
                .append(causeMessage.copy())
                .append(Component.literal("）"));
    }

    public static void onPlayerDeath(ServerPlayer victim, DamageSource source) {
        if (!WeAllGonnaDieConfig.isEnabled() || propagating || !isParticipating(victim)) {
            return;
        }
        Component cause = PENDING_DEATH_CAUSES.remove(victim.getUUID());
        if (cause == null) {
            cause = source.getLocalizedDeathMessage(victim);
        }
        setSharedHealth(null);
        killAllParticipating(victim.level().getServer(), victim, false, cause);
    }

    public static void killAllParticipating(MinecraftServer server, ServerPlayer victim, boolean includeVictim) {
        Component cause = victim.getCombatTracker().getDeathMessage();
        if (cause == null) {
            cause = victim.damageSources().generic().getLocalizedDeathMessage(victim);
        }
        killAllParticipating(server, victim, includeVictim, cause);
    }

    public static void killAllParticipating(
            MinecraftServer server, ServerPlayer victim, boolean includeVictim, Component causeMessage) {
        if (server == null || victim == null) {
            return;
        }
        Component resolvedCause = causeMessage != null
                ? causeMessage
                : victim.damageSources().generic().getLocalizedDeathMessage(victim);
        LinkMode mode = WeAllGonnaDieConfig.getMode();
        int linkedCount = 0;
        propagating = true;
        activeLinkedDeathTrigger = victim;
        activeLinkedDeathCause = resolvedCause;
        activeLinkedDeathMode = mode;
        try {
            for (ServerPlayer other : List.copyOf(server.getPlayerList().getPlayers())) {
                if (!includeVictim && other == victim) {
                    continue;
                }
                if (isAliveParticipant(other)) {
                    other.kill(other.level());
                    if (other != victim) {
                        linkedCount++;
                    }
                }
            }
        } finally {
            activeLinkedDeathTrigger = null;
            activeLinkedDeathCause = null;
            activeLinkedDeathMode = null;
            propagating = false;
        }

        if (linkedCount > 0 && WeAllGonnaDieConfig.isBroadcastMessages()) {
            Component broadcast = mode == LinkMode.SHARED_HEALTH
                    ? Component.literal("因「")
                            .append(resolvedCause.copy())
                            .append(Component.literal("」，共享血条归零，其余 " + linkedCount + " 名玩家一同死亡。"))
                    : Component.literal("因「")
                            .append(resolvedCause.copy())
                            .append(Component.literal("」，其余 " + linkedCount + " 名玩家一同死亡。"));
            server.getPlayerList().broadcastSystemMessage(broadcast, false);
        }
    }

    public static void onPlayerJoin(ServerPlayer player) {
        if (!WeAllGonnaDieConfig.isEnabled()
                || WeAllGonnaDieConfig.getMode() != LinkMode.SHARED_HEALTH
                || !isAliveParticipant(player)) {
            return;
        }
        syncJoiningPlayer(player);
    }

    public static void onPlayerLeave(ServerPlayer player) {
        IN_FLIGHT_COUNTS.remove(player.getUUID());
        PENDING_DEATH_CAUSES.remove(player.getUUID());
        if (getAliveParticipants(player.level().getServer(), player).isEmpty()) {
            setSharedHealth(null);
        }
    }

    public static void onPlayerRespawn(ServerPlayer oldPlayer, ServerPlayer newPlayer, boolean alive) {
        if (!WeAllGonnaDieConfig.isEnabled()
                || WeAllGonnaDieConfig.getMode() != LinkMode.SHARED_HEALTH
                || !isParticipating(newPlayer)
                || !newPlayer.isAlive()) {
            return;
        }
        syncJoiningPlayer(newPlayer);
    }

    public static void onGameModeChanged(ServerPlayer player, GameType oldMode, GameType newMode) {
        if (!WeAllGonnaDieConfig.isEnabled() || WeAllGonnaDieConfig.getMode() != LinkMode.SHARED_HEALTH) {
            return;
        }
        boolean wasParticipating = isParticipatingMode(oldMode);
        boolean nowParticipating = isParticipatingMode(newMode);
        if (!wasParticipating && nowParticipating && isAliveParticipant(player)) {
            syncJoiningPlayer(player);
        } else if (wasParticipating && !nowParticipating) {
            if (getAliveParticipants(player.level().getServer(), player).isEmpty()) {
                setSharedHealth(null);
            }
        }
    }

    public static void onConfigChanged(MinecraftServer server) {
        if (!WeAllGonnaDieConfig.isEnabled() || WeAllGonnaDieConfig.getMode() != LinkMode.SHARED_HEALTH) {
            setSharedHealth(null);
            return;
        }
        if (server == null) {
            return;
        }
        List<ServerPlayer> participants = getAliveParticipants(server, null);
        if (participants.isEmpty()) {
            setSharedHealth(null);
            return;
        }
        float minHealth = minHealthOf(participants);
        setSharedHealth(minHealth);
        propagating = true;
        try {
            for (ServerPlayer player : participants) {
                float target = Math.clamp(minHealth, MIN_ALIVE_HEALTH, player.getMaxHealth());
                if (Math.abs(player.getHealth() - target) > EPSILON) {
                    player.setHealth(target);
                }
            }
        } finally {
            propagating = false;
        }
    }

    private static void syncJoiningPlayer(ServerPlayer player) {
        List<ServerPlayer> others = getAliveParticipants(player.level().getServer(), player);
        if (others.isEmpty()) {
            setSharedHealth(player.getHealth());
            return;
        }
        if (sharedHealth == null) {
            setSharedHealth(minHealthOf(others));
        }
        float target = Math.clamp(sharedHealth, MIN_ALIVE_HEALTH, player.getMaxHealth());
        propagating = true;
        try {
            if (Math.abs(player.getHealth() - target) > EPSILON) {
                player.setHealth(target);
            }
        } finally {
            propagating = false;
        }
    }

    private static boolean isParticipatingMode(GameType mode) {
        return mode == GameType.SURVIVAL || mode == GameType.ADVENTURE;
    }

    private static List<ServerPlayer> getAliveParticipants(MinecraftServer server, ServerPlayer excluded) {
        List<ServerPlayer> result = new ArrayList<>();
        if (server == null) {
            return result;
        }
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            if (player == excluded) {
                continue;
            }
            if (isAliveParticipant(player)) {
                result.add(player);
            }
        }
        return result;
    }

    private static float minHealthOf(List<ServerPlayer> players) {
        float min = Float.MAX_VALUE;
        for (ServerPlayer player : players) {
            if (player.getHealth() < min) {
                min = player.getHealth();
            }
        }
        return min == Float.MAX_VALUE ? 20.0F : min;
    }
}
