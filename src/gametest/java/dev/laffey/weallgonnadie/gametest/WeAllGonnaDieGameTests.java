package dev.laffey.weallgonnadie.gametest;

import com.mojang.authlib.GameProfile;
import dev.laffey.weallgonnadie.LinkMode;
import dev.laffey.weallgonnadie.WeAllGonnaDieConfig;
import dev.laffey.weallgonnadie.WeAllGonnaDieManager;
import io.netty.channel.ChannelFutureListener;
import io.netty.channel.embedded.EmbeddedChannel;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.Connection;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.game.ClientboundPlayerCombatKillPacket;
import net.minecraft.network.protocol.game.ServerboundClientCommandPacket;
import net.minecraft.network.protocol.game.ServerboundPlayerLoadedPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.stats.Stats;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.monster.zombie.Zombie;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.gamerules.GameRules;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Headless Fabric game tests covering configuration, death linking,
 * shared health synchronization, totem handling, respawn flows, and commands.
 */
public class WeAllGonnaDieGameTests {
    private static final Logger LOGGER = LoggerFactory.getLogger(WeAllGonnaDieGameTests.class);
    private static final float EPSILON = 1e-3F;

    private static Path configPath() {
        return FabricLoader.getInstance().getConfigDir().resolve("weallgonnadie.json");
    }

    private static Path brokenConfigPath() {
        return configPath().resolveSibling("weallgonnadie.json.broken");
    }

    // ------------------------------------------------------------------
    // 1. Default config
    // ------------------------------------------------------------------

    @GameTest(maxTicks = 20)
    public void defaultConfigIsDeathLinkAndEnabled(GameTestHelper helper) {
        WeAllGonnaDieConfig.Data previous = WeAllGonnaDieConfig.snapshot();
        Path path = configPath();
        byte[] originalBytes = readFileIfExists(path);
        try {
            WeAllGonnaDieConfig.Data fresh = new WeAllGonnaDieConfig.Data();
            helper.assertTrue(fresh.enabled, "默认 enabled 应为 true");
            helper.assertTrue(LinkMode.DEATH_LINK.id().equals(fresh.mode), "默认 mode 应为 death_link");
            helper.assertTrue(fresh.broadcastMessages, "默认 broadcastMessages 应为 true");

            Files.deleteIfExists(path);
            boolean loaded = WeAllGonnaDieConfig.reload();
            helper.assertTrue(loaded, "缺失配置文件时 reload 应返回 true 并创建默认配置");
            helper.assertTrue(WeAllGonnaDieConfig.isEnabled(), "重载默认配置后 enabled 应为 true");
            helper.assertTrue(WeAllGonnaDieConfig.getMode() == LinkMode.DEATH_LINK,
                    "重载默认配置后 mode 应为 DEATH_LINK");
            helper.assertTrue(WeAllGonnaDieConfig.isBroadcastMessages(),
                    "重载默认配置后 broadcastMessages 应为 true");
            helper.assertTrue(Files.isRegularFile(path), "缺失配置文件时应生成默认配置文件");
        } catch (IOException e) {
            throw new AssertionError("IO error during defaultConfigIsDeathLinkAndEnabled", e);
        } finally {
            restoreConfigFileAndSnapshot(path, originalBytes, previous);
            WeAllGonnaDieManager.resetRuntimeState();
        }
        helper.succeed();
    }

    // ------------------------------------------------------------------
    // 2-7. Death link mode
    // ------------------------------------------------------------------

    @GameTest(maxTicks = 20)
    public void deathLinkKillsAllSurvivalPlayers(GameTestHelper helper) {
        MinecraftServer server = helper.getLevel().getServer();
        WeAllGonnaDieConfig.Data previous = WeAllGonnaDieConfig.snapshot();
        List<ServerPlayer> spawned = new ArrayList<>();
        try {
            configureMode(true, LinkMode.DEATH_LINK);
            ServerPlayer a = spawnPlayer(helper, spawned, "DL_A", GameType.SURVIVAL);
            ServerPlayer b = spawnPlayer(helper, spawned, "DL_B", GameType.SURVIVAL);
            ServerPlayer c = spawnPlayer(helper, spawned, "DL_C", GameType.SURVIVAL);

            makeVulnerable(a, b, c);
            hurtGeneric(helper.getLevel(), a, 100.0F);

            assertDead(helper, a, "受害者 A 应已死亡");
            assertDead(helper, b, "生存队友 B 应被连坐死亡");
            assertDead(helper, c, "生存队友 C 应被连坐死亡");
        } finally {
            cleanup(server, spawned, previous);
        }
        helper.succeed();
    }

    @GameTest(maxTicks = 20)
    public void deathLinkIncludesAdventurePlayers(GameTestHelper helper) {
        MinecraftServer server = helper.getLevel().getServer();
        WeAllGonnaDieConfig.Data previous = WeAllGonnaDieConfig.snapshot();
        List<ServerPlayer> spawned = new ArrayList<>();
        try {
            configureMode(true, LinkMode.DEATH_LINK);

            // Survival -> Adventure
            ServerPlayer survivalA = spawnPlayer(helper, spawned, "DLA_S1", GameType.SURVIVAL);
            ServerPlayer adventureB = spawnPlayer(helper, spawned, "DLA_A1", GameType.ADVENTURE);
            makeVulnerable(survivalA, adventureB);
            hurtGeneric(helper.getLevel(), survivalA, 100.0F);
            assertDead(helper, survivalA, "生存玩家 A 应已死亡");
            assertDead(helper, adventureB, "冒险玩家 B 应被生存玩家连坐死亡");

            // Clean up first pair and verify Adventure -> Survival
            removePlayers(server, spawned);
            WeAllGonnaDieManager.resetRuntimeState();

            ServerPlayer adventureC = spawnPlayer(helper, spawned, "DLA_A2", GameType.ADVENTURE);
            ServerPlayer survivalD = spawnPlayer(helper, spawned, "DLA_S2", GameType.SURVIVAL);
            makeVulnerable(adventureC, survivalD);
            hurtGeneric(helper.getLevel(), adventureC, 100.0F);
            assertDead(helper, adventureC, "冒险玩家 C 应已死亡");
            assertDead(helper, survivalD, "生存玩家 D 应被冒险玩家连坐死亡");
        } finally {
            cleanup(server, spawned, previous);
        }
        helper.succeed();
    }

    @GameTest(maxTicks = 20)
    public void deathLinkExemptsCreativeAndSpectator(GameTestHelper helper) {
        MinecraftServer server = helper.getLevel().getServer();
        WeAllGonnaDieConfig.Data previous = WeAllGonnaDieConfig.snapshot();
        List<ServerPlayer> spawned = new ArrayList<>();
        try {
            configureMode(true, LinkMode.DEATH_LINK);
            ServerPlayer survivalA = spawnPlayer(helper, spawned, "DLE_S1", GameType.SURVIVAL);
            ServerPlayer survivalB = spawnPlayer(helper, spawned, "DLE_S2", GameType.SURVIVAL);
            ServerPlayer creative = spawnPlayer(helper, spawned, "DLE_C", GameType.CREATIVE);
            ServerPlayer spectator = spawnPlayer(helper, spawned, "DLE_SP", GameType.SPECTATOR);

            makeVulnerable(survivalA, survivalB);
            hurtGeneric(helper.getLevel(), survivalA, 100.0F);

            assertDead(helper, survivalA, "生存 A 应死亡");
            assertDead(helper, survivalB, "生存 B 应被连坐死亡");
            assertAlive(helper, creative, "创造玩家不应被连坐死亡");
            assertAlive(helper, spectator, "旁观玩家不应被连坐死亡");

            // Reverse: killing creative or spectator must not kill survival players.
            removePlayers(server, spawned);
            WeAllGonnaDieManager.resetRuntimeState();

            ServerPlayer survivalE = spawnPlayer(helper, spawned, "DLE_S3", GameType.SURVIVAL);
            ServerPlayer creativeF = spawnPlayer(helper, spawned, "DLE_C2", GameType.CREATIVE);
            ServerPlayer spectatorG = spawnPlayer(helper, spawned, "DLE_SP2", GameType.SPECTATOR);
            makeVulnerable(survivalE);

            creativeF.kill(helper.getLevel());
            assertAlive(helper, survivalE, "创造玩家死亡不应连坐生存玩家");

            spectatorG.kill(helper.getLevel());
            assertAlive(helper, survivalE, "旁观玩家死亡不应连坐生存玩家");
        } finally {
            cleanup(server, spawned, previous);
        }
        helper.succeed();
    }

    @GameTest(maxTicks = 20)
    public void deathLinkBypassesTeammateTotem(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        MinecraftServer server = level.getServer();
        WeAllGonnaDieConfig.Data previous = WeAllGonnaDieConfig.snapshot();
        boolean prevKeepInventory = level.getGameRules().get(GameRules.KEEP_INVENTORY);
        List<ServerPlayer> spawned = new ArrayList<>();
        try {
            level.getGameRules().set(GameRules.KEEP_INVENTORY, true, server);
            configureMode(true, LinkMode.DEATH_LINK);
            ServerPlayer victim = spawnPlayer(helper, spawned, "DLT_V", GameType.SURVIVAL);
            ServerPlayer mainHandMate = spawnPlayer(helper, spawned, "DLT_M", GameType.SURVIVAL);
            ServerPlayer offHandMate = spawnPlayer(helper, spawned, "DLT_O", GameType.SURVIVAL);

            mainHandMate.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.TOTEM_OF_UNDYING));
            offHandMate.setItemInHand(InteractionHand.OFF_HAND, new ItemStack(Items.TOTEM_OF_UNDYING));

            makeVulnerable(victim, mainHandMate, offHandMate);
            hurtGeneric(level, victim, 100.0F);

            assertDead(helper, victim, "受害者应已死亡");
            assertDead(helper, mainHandMate, "主手持有图腾的队友仍应被连坐死亡");
            assertDead(helper, offHandMate, "副手持有图腾的队友仍应被连坐死亡");
            helper.assertTrue(mainHandMate.getMainHandItem().is(Items.TOTEM_OF_UNDYING)
                    && mainHandMate.getMainHandItem().getCount() == 1, "队友主手图腾不应被消耗");
            helper.assertTrue(offHandMate.getOffhandItem().is(Items.TOTEM_OF_UNDYING)
                    && offHandMate.getOffhandItem().getCount() == 1, "队友副手图腾不应被消耗");
            helper.assertTrue(mainHandMate.getStats().getValue(Stats.ITEM_USED.get(Items.TOTEM_OF_UNDYING)) == 0,
                    "队友主手图腾使用次数应为 0");
            helper.assertTrue(offHandMate.getStats().getValue(Stats.ITEM_USED.get(Items.TOTEM_OF_UNDYING)) == 0,
                    "队友副手图腾使用次数应为 0");
            helper.assertFalse(mainHandMate.hasEffect(MobEffects.REGENERATION), "队友不应获得图腾再生效果");
            helper.assertFalse(offHandMate.hasEffect(MobEffects.REGENERATION), "队友不应获得图腾再生效果");
        } finally {
            level.getGameRules().set(GameRules.KEEP_INVENTORY, prevKeepInventory, server);
            cleanup(server, spawned, previous);
        }
        helper.succeed();
    }

    @GameTest(maxTicks = 20)
    public void deathLinkVictimTotemPreventsChainDeath(GameTestHelper helper) {
        MinecraftServer server = helper.getLevel().getServer();
        WeAllGonnaDieConfig.Data previous = WeAllGonnaDieConfig.snapshot();
        List<ServerPlayer> spawned = new ArrayList<>();
        try {
            configureMode(true, LinkMode.DEATH_LINK);
            ServerPlayer victim = spawnPlayer(helper, spawned, "DLVT_V", GameType.SURVIVAL);
            ServerPlayer mate = spawnPlayer(helper, spawned, "DLVT_M", GameType.SURVIVAL);

            victim.setItemInHand(InteractionHand.OFF_HAND, new ItemStack(Items.TOTEM_OF_UNDYING));
            makeVulnerable(victim, mate);
            hurtGeneric(helper.getLevel(), victim, 100.0F);

            assertAlive(helper, victim, "受害者触发图腾后应存活");
            assertHealthNear(helper, victim.getHealth(), 1.0F, "受害者触发图腾后血量应为 1.0");
            helper.assertTrue(victim.getOffhandItem().isEmpty(), "受害者图腾应已被消耗");
            assertAlive(helper, mate, "队友不应被连坐死亡");
            assertHealthNear(helper, mate.getHealth(), 20.0F, "队友血量应保持满血 20.0");
        } finally {
            cleanup(server, spawned, previous);
        }
        helper.succeed();
    }

    @GameTest(maxTicks = 20)
    public void deathLinkDoesNotSyncNonLethalDamageOrHeal(GameTestHelper helper) {
        MinecraftServer server = helper.getLevel().getServer();
        WeAllGonnaDieConfig.Data previous = WeAllGonnaDieConfig.snapshot();
        List<ServerPlayer> spawned = new ArrayList<>();
        try {
            configureMode(true, LinkMode.DEATH_LINK);
            ServerPlayer a = spawnPlayer(helper, spawned, "DLN_A", GameType.SURVIVAL);
            ServerPlayer b = spawnPlayer(helper, spawned, "DLN_B", GameType.SURVIVAL);

            makeVulnerable(a, b);
            hurtGeneric(helper.getLevel(), a, 6.0F);
            assertHealthNear(helper, a.getHealth(), 14.0F, "A 扣血后应为 14.0");
            assertHealthNear(helper, b.getHealth(), 20.0F, "连坐模式下非致命伤害不应同步给 B");

            a.heal(4.0F);
            assertHealthNear(helper, a.getHealth(), 18.0F, "A heal 后应为 18.0");
            assertHealthNear(helper, b.getHealth(), 20.0F, "连坐模式下 heal 不应同步给 B");

            a.healNaturally(2.0F);
            assertHealthNear(helper, a.getHealth(), 20.0F, "A healNaturally 后应为 20.0");
            assertHealthNear(helper, b.getHealth(), 20.0F, "连坐模式下 healNaturally 不应同步给 B");
            helper.assertTrue(WeAllGonnaDieManager.getSharedHealth() == null, "连坐模式下不应初始化共享血池");
        } finally {
            cleanup(server, spawned, previous);
        }
        helper.succeed();
    }

    // ------------------------------------------------------------------
    // 8-18. Shared health mode
    // ------------------------------------------------------------------

    @GameTest(maxTicks = 20)
    public void sharedHealthSyncsDamageWithoutRecursion(GameTestHelper helper) {
        MinecraftServer server = helper.getLevel().getServer();
        WeAllGonnaDieConfig.Data previous = WeAllGonnaDieConfig.snapshot();
        List<ServerPlayer> spawned = new ArrayList<>();
        try {
            configureMode(true, LinkMode.SHARED_HEALTH);
            ServerPlayer a = spawnPlayer(helper, spawned, "SHD_A", GameType.SURVIVAL);
            ServerPlayer b = spawnPlayer(helper, spawned, "SHD_B", GameType.SURVIVAL);
            ServerPlayer c = spawnPlayer(helper, spawned, "SHD_C", GameType.SURVIVAL);

            makeVulnerable(a, b, c);
            hurtGeneric(helper.getLevel(), a, 6.0F);

            assertHealthNear(helper, a.getHealth(), 14.0F, "A 受伤后应为 14.0");
            assertHealthNear(helper, b.getHealth(), 14.0F, "B 应同步降至 14.0");
            assertHealthNear(helper, c.getHealth(), 14.0F, "C 应同步降至 14.0");
            helper.assertTrue(WeAllGonnaDieManager.getSharedHealth() != null, "共享血池应已初始化");
            assertHealthNear(helper, WeAllGonnaDieManager.getSharedHealth(), 14.0F, "共享血池应为 14.0");
        } finally {
            cleanup(server, spawned, previous);
        }
        helper.succeed();
    }

    @GameTest(maxTicks = 20)
    public void sharedHealthSyncsHealAndHealNaturally(GameTestHelper helper) {
        MinecraftServer server = helper.getLevel().getServer();
        WeAllGonnaDieConfig.Data previous = WeAllGonnaDieConfig.snapshot();
        List<ServerPlayer> spawned = new ArrayList<>();
        try {
            configureMode(true, LinkMode.SHARED_HEALTH);
            ServerPlayer a = spawnPlayer(helper, spawned, "SHH_A", GameType.SURVIVAL);
            ServerPlayer b = spawnPlayer(helper, spawned, "SHH_B", GameType.SURVIVAL);
            ServerPlayer c = spawnPlayer(helper, spawned, "SHH_C", GameType.SURVIVAL);

            makeVulnerable(a, b, c);
            hurtGeneric(helper.getLevel(), a, 10.0F);
            assertHealthNear(helper, a.getHealth(), 10.0F, "前置扣血后 A 应为 10.0");
            assertHealthNear(helper, b.getHealth(), 10.0F, "前置扣血后 B 应为 10.0");
            assertHealthNear(helper, c.getHealth(), 10.0F, "前置扣血后 C 应为 10.0");

            a.heal(4.0F);
            assertHealthNear(helper, a.getHealth(), 14.0F, "A heal(4) 后 A 应为 14.0");
            assertHealthNear(helper, b.getHealth(), 14.0F, "A heal(4) 后 B 应同步为 14.0");
            assertHealthNear(helper, c.getHealth(), 14.0F, "A heal(4) 后 C 应同步为 14.0");
            assertHealthNear(helper, WeAllGonnaDieManager.getSharedHealth(), 14.0F, "共享血池应为 14.0");

            b.healNaturally(3.0F);
            assertHealthNear(helper, a.getHealth(), 17.0F, "B healNaturally(3) 后 A 应同步为 17.0");
            assertHealthNear(helper, b.getHealth(), 17.0F, "B healNaturally(3) 后 B 应为 17.0");
            assertHealthNear(helper, c.getHealth(), 17.0F, "B healNaturally(3) 后 C 应同步为 17.0");
            assertHealthNear(helper, WeAllGonnaDieManager.getSharedHealth(), 17.0F, "共享血池应为 17.0");
        } finally {
            cleanup(server, spawned, previous);
        }
        helper.succeed();
    }

    @GameTest(maxTicks = 20)
    public void sharedHealthIgnoresAbsorptionDamage(GameTestHelper helper) {
        MinecraftServer server = helper.getLevel().getServer();
        WeAllGonnaDieConfig.Data previous = WeAllGonnaDieConfig.snapshot();
        List<ServerPlayer> spawned = new ArrayList<>();
        try {
            configureMode(true, LinkMode.SHARED_HEALTH);
            ServerPlayer a = spawnPlayer(helper, spawned, "SHA_A", GameType.SURVIVAL);
            ServerPlayer b = spawnPlayer(helper, spawned, "SHA_B", GameType.SURVIVAL);

            makeVulnerable(a, b);
            AttributeInstance maxAbsorption = a.getAttribute(Attributes.MAX_ABSORPTION);
            helper.assertTrue(maxAbsorption != null, "A 应有 MAX_ABSORPTION 属性");
            maxAbsorption.setBaseValue(4.0D);
            a.setAbsorptionAmount(4.0F);
            assertHealthNear(helper, a.getAbsorptionAmount(), 4.0F, "A 应拥有 4.0 吸收黄心");

            hurtGeneric(helper.getLevel(), a, 3.0F);
            assertHealthNear(helper, a.getAbsorptionAmount(), 1.0F, "A 应剩余 1.0 吸收黄心");
            assertHealthNear(helper, a.getHealth(), 20.0F, "完全被黄心吸收时 A 红心应为 20.0");
            assertHealthNear(helper, b.getHealth(), 20.0F, "完全被黄心吸收时 B 红心应保持 20.0");

            makeVulnerable(a);
            hurtGeneric(helper.getLevel(), a, 5.0F);
            assertHealthNear(helper, a.getAbsorptionAmount(), 0.0F, "A 黄心应已被耗尽");
            assertHealthNear(helper, a.getHealth(), 16.0F, "A 红心应扣减 4.0 至 16.0");
            assertHealthNear(helper, b.getHealth(), 16.0F, "B 红心应同步扣减 4.0 至 16.0");
            assertHealthNear(helper, WeAllGonnaDieManager.getSharedHealth(), 16.0F, "共享血池应为 16.0");
        } finally {
            cleanup(server, spawned, previous);
        }
        helper.succeed();
    }

    @GameTest(maxTicks = 20)
    public void sharedHealthVictimTotemSyncsToOneHealth(GameTestHelper helper) {
        MinecraftServer server = helper.getLevel().getServer();
        WeAllGonnaDieConfig.Data previous = WeAllGonnaDieConfig.snapshot();
        List<ServerPlayer> spawned = new ArrayList<>();
        try {
            configureMode(true, LinkMode.SHARED_HEALTH);
            ServerPlayer a = spawnPlayer(helper, spawned, "SHVT_A", GameType.SURVIVAL);
            ServerPlayer b = spawnPlayer(helper, spawned, "SHVT_B", GameType.SURVIVAL);

            a.setItemInHand(InteractionHand.OFF_HAND, new ItemStack(Items.TOTEM_OF_UNDYING));
            b.setItemInHand(InteractionHand.OFF_HAND, new ItemStack(Items.TOTEM_OF_UNDYING));

            makeVulnerable(a, b);
            hurtGeneric(helper.getLevel(), a, 100.0F);

            assertAlive(helper, a, "A 触发图腾后应存活");
            assertHealthNear(helper, a.getHealth(), 1.0F, "A 触发图腾后血量应为 1.0");
            helper.assertTrue(a.getOffhandItem().isEmpty(), "A 的图腾应已被消耗");

            assertAlive(helper, b, "B 应存活");
            assertHealthNear(helper, b.getHealth(), 1.0F, "B 应同步降至 1.0");
            helper.assertTrue(b.getOffhandItem().is(Items.TOTEM_OF_UNDYING)
                    && b.getOffhandItem().getCount() == 1, "B 的图腾不应被消耗");
            assertHealthNear(helper, WeAllGonnaDieManager.getSharedHealth(), 1.0F, "共享血池应为 1.0");
        } finally {
            cleanup(server, spawned, previous);
        }
        helper.succeed();
    }

    @GameTest(maxTicks = 20)
    public void sharedHealthLethalDamageKillsAllIgnoringTeammateTotem(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        MinecraftServer server = level.getServer();
        WeAllGonnaDieConfig.Data previous = WeAllGonnaDieConfig.snapshot();
        boolean prevKeepInventory = level.getGameRules().get(GameRules.KEEP_INVENTORY);
        List<ServerPlayer> spawned = new ArrayList<>();
        try {
            level.getGameRules().set(GameRules.KEEP_INVENTORY, true, server);
            configureMode(true, LinkMode.SHARED_HEALTH);
            ServerPlayer a = spawnPlayer(helper, spawned, "SHLT_A", GameType.SURVIVAL);
            ServerPlayer b = spawnPlayer(helper, spawned, "SHLT_B", GameType.SURVIVAL);
            ServerPlayer c = spawnPlayer(helper, spawned, "SHLT_C", GameType.SURVIVAL);

            b.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.TOTEM_OF_UNDYING));
            c.setItemInHand(InteractionHand.OFF_HAND, new ItemStack(Items.TOTEM_OF_UNDYING));

            makeVulnerable(a, b, c);
            hurtGeneric(level, a, 100.0F);

            assertDead(helper, a, "A 应已死亡");
            assertDead(helper, b, "持有主手图腾的 B 应一同死亡");
            assertDead(helper, c, "持有副手图腾的 C 应一同死亡");
            helper.assertTrue(b.getMainHandItem().is(Items.TOTEM_OF_UNDYING)
                    && b.getMainHandItem().getCount() == 1, "B 主手图腾不应被消耗");
            helper.assertTrue(c.getOffhandItem().is(Items.TOTEM_OF_UNDYING)
                    && c.getOffhandItem().getCount() == 1, "C 副手图腾不应被消耗");
            helper.assertTrue(b.getStats().getValue(Stats.ITEM_USED.get(Items.TOTEM_OF_UNDYING)) == 0,
                    "B 主手图腾使用次数应为 0");
            helper.assertTrue(c.getStats().getValue(Stats.ITEM_USED.get(Items.TOTEM_OF_UNDYING)) == 0,
                    "C 副手图腾使用次数应为 0");
            helper.assertFalse(b.hasEffect(MobEffects.REGENERATION), "B 不应获得图腾再生效果");
            helper.assertFalse(c.hasEffect(MobEffects.REGENERATION), "C 不应获得图腾再生效果");
        } finally {
            level.getGameRules().set(GameRules.KEEP_INVENTORY, prevKeepInventory, server);
            cleanup(server, spawned, previous);
        }
        helper.succeed();
    }

    @GameTest(maxTicks = 20)
    public void sharedHealthExemptsCreativeAndSpectator(GameTestHelper helper) {
        MinecraftServer server = helper.getLevel().getServer();
        WeAllGonnaDieConfig.Data previous = WeAllGonnaDieConfig.snapshot();
        List<ServerPlayer> spawned = new ArrayList<>();
        try {
            configureMode(true, LinkMode.SHARED_HEALTH);
            ServerPlayer survival = spawnPlayer(helper, spawned, "SHE_S", GameType.SURVIVAL);
            ServerPlayer creative = spawnPlayer(helper, spawned, "SHE_C", GameType.CREATIVE);
            ServerPlayer spectator = spawnPlayer(helper, spawned, "SHE_SP", GameType.SPECTATOR);

            makeVulnerable(survival);
            hurtGeneric(helper.getLevel(), survival, 8.0F);

            assertHealthNear(helper, survival.getHealth(), 12.0F, "生存玩家应降至 12.0");
            assertHealthNear(helper, creative.getHealth(), 20.0F, "创造玩家血量不应受影响");
            assertHealthNear(helper, spectator.getHealth(), 20.0F, "旁观玩家血量不应受影响");

            creative.setHealth(10.0F);
            creative.heal(5.0F);
            assertHealthNear(helper, survival.getHealth(), 12.0F, "创造玩家回血不应影响生存玩家");

            spectator.setHealth(10.0F);
            spectator.heal(6.0F);
            assertHealthNear(helper, survival.getHealth(), 12.0F, "旁观玩家回血不应影响生存玩家");

            creative.hurtServer(helper.getLevel(), helper.getLevel().damageSources().generic(), 5.0F);
            spectator.hurtServer(helper.getLevel(), helper.getLevel().damageSources().generic(), 5.0F);
            assertHealthNear(helper, survival.getHealth(), 12.0F, "创造/旁观受伤不应影响生存玩家");

            creative.kill(helper.getLevel());
            assertAlive(helper, survival, "创造玩家死亡不应影响生存玩家");
        } finally {
            cleanup(server, spawned, previous);
        }
        helper.succeed();
    }

    @GameTest(maxTicks = 20)
    public void sharedHealthNewJoinerSyncsToCurrentPool(GameTestHelper helper) {
        MinecraftServer server = helper.getLevel().getServer();
        WeAllGonnaDieConfig.Data previous = WeAllGonnaDieConfig.snapshot();
        List<ServerPlayer> spawned = new ArrayList<>();
        try {
            configureMode(true, LinkMode.SHARED_HEALTH);
            ServerPlayer a = spawnPlayer(helper, spawned, "SHJ_A", GameType.SURVIVAL);

            makeVulnerable(a);
            hurtGeneric(helper.getLevel(), a, 8.0F);
            assertHealthNear(helper, a.getHealth(), 12.0F, "A 应降至 12.0");
            assertHealthNear(helper, WeAllGonnaDieManager.getSharedHealth(), 12.0F, "共享血池应为 12.0");

            ServerPlayer b = spawnPlayer(helper, spawned, "SHJ_B", GameType.SURVIVAL);
            assertHealthNear(helper, b.getHealth(), 12.0F, "新加入的生存玩家 B 应立即同步为 12.0");
        } finally {
            cleanup(server, spawned, previous);
        }
        helper.succeed();
    }

    @GameTest(maxTicks = 20)
    public void sharedHealthGameModeSwitchBackSyncsToCurrentPool(GameTestHelper helper) {
        MinecraftServer server = helper.getLevel().getServer();
        WeAllGonnaDieConfig.Data previous = WeAllGonnaDieConfig.snapshot();
        List<ServerPlayer> spawned = new ArrayList<>();
        try {
            configureMode(true, LinkMode.SHARED_HEALTH);
            ServerPlayer a = spawnPlayer(helper, spawned, "SHG_A", GameType.SURVIVAL);
            ServerPlayer b = spawnPlayer(helper, spawned, "SHG_B", GameType.CREATIVE);

            makeVulnerable(a);
            hurtGeneric(helper.getLevel(), a, 9.0F);
            assertHealthNear(helper, a.getHealth(), 11.0F, "A 应降至 11.0");
            assertHealthNear(helper, b.getHealth(), 20.0F, "创造模式 B 应保持 20.0");

            boolean changed = b.gameMode.changeGameModeForPlayer(GameType.SURVIVAL);
            helper.assertTrue(changed, "B 应成功切回生存模式");
            assertHealthNear(helper, b.getHealth(), 11.0F, "B 切回生存后应同步为 11.0");
        } finally {
            cleanup(server, spawned, previous);
        }
        helper.succeed();
    }

    @GameTest(maxTicks = 20)
    public void sharedHealthWipeRespawnFlow(GameTestHelper helper) {
        MinecraftServer server = helper.getLevel().getServer();
        WeAllGonnaDieConfig.Data previous = WeAllGonnaDieConfig.snapshot();
        List<ServerPlayer> spawned = new ArrayList<>();
        try {
            configureMode(true, LinkMode.SHARED_HEALTH);
            ServerPlayer a = spawnPlayer(helper, spawned, "SHR_A", GameType.SURVIVAL);
            ServerPlayer b = spawnPlayer(helper, spawned, "SHR_B", GameType.SURVIVAL);

            makeVulnerable(a, b);
            hurtGeneric(helper.getLevel(), a, 100.0F);
            assertDead(helper, a, "团灭后 A 应死亡");
            assertDead(helper, b, "团灭后 B 应死亡");
            helper.assertTrue(WeAllGonnaDieManager.getSharedHealth() == null, "团灭后共享血池应清空");

            ServerPlayer newA = performRespawn(server, spawned, a);
            assertAlive(helper, newA, "首位复活的 A 应存活");
            assertHealthNear(helper, newA.getHealth(), 20.0F, "首位复活的 A 应为满血 20.0");
            assertHealthNear(helper, WeAllGonnaDieManager.getSharedHealth(), 20.0F, "共享血池应重置为 20.0");

            makeVulnerable(newA);
            hurtGeneric(newA.level(), newA, 7.0F);
            assertHealthNear(helper, newA.getHealth(), 13.0F, "A 复活后受伤应为 13.0");
            assertHealthNear(helper, WeAllGonnaDieManager.getSharedHealth(), 13.0F, "共享血池应为 13.0");

            ServerPlayer newB = performRespawn(server, spawned, b);
            assertAlive(helper, newB, "次位复活的 B 应存活");
            assertHealthNear(helper, newB.getHealth(), 13.0F, "次位复活的 B 应同步为 13.0");
        } finally {
            cleanup(server, spawned, previous);
        }
        helper.succeed();
    }

    @GameTest(maxTicks = 20)
    public void sharedHealthHandlesDifferentMaxHealthSafely(GameTestHelper helper) {
        MinecraftServer server = helper.getLevel().getServer();
        WeAllGonnaDieConfig.Data previous = WeAllGonnaDieConfig.snapshot();
        List<ServerPlayer> spawned = new ArrayList<>();
        try {
            configureMode(true, LinkMode.SHARED_HEALTH);
            ServerPlayer a = spawnPlayer(helper, spawned, "SHM_A", GameType.SURVIVAL);
            ServerPlayer b = spawnPlayer(helper, spawned, "SHM_B", GameType.SURVIVAL);

            AttributeInstance maxHealthB = b.getAttribute(Attributes.MAX_HEALTH);
            helper.assertTrue(maxHealthB != null, "B 应有 MAX_HEALTH 属性");
            maxHealthB.setBaseValue(40.0D);
            helper.assertTrue(Math.abs(b.getMaxHealth() - 40.0F) < EPSILON, "B 最大生命值应为 40.0");

            // Heal B from 20 -> 40: pool rises to 40, A must stay capped at its own max (20).
            b.heal(20.0F);
            assertHealthNear(helper, b.getHealth(), 40.0F, "B 应回满至 40.0");
            assertHealthNear(helper, a.getHealth(), 20.0F, "A 不应超过自身最大生命值 20.0");
            assertHealthNear(helper, WeAllGonnaDieManager.getSharedHealth(), 40.0F, "共享血池应为 40.0");

            // B takes 15 damage (40 -> 25): A remains capped safely at 20 and alive.
            makeVulnerable(a, b);
            hurtGeneric(helper.getLevel(), b, 15.0F);
            assertHealthNear(helper, b.getHealth(), 25.0F, "B 受伤 15 后应为 25.0");
            assertHealthNear(helper, a.getHealth(), 20.0F, "血池 25 高于 A 上限时 A 应保持满血 20.0");
            assertAlive(helper, a, "A 不应因上限差异异常死亡");
            assertHealthNear(helper, WeAllGonnaDieManager.getSharedHealth(), 25.0F, "共享血池应为 25.0");

            // A takes 10 damage (delta -10): pool drops to 15, both stay alive and B drops to 15.
            hurtGeneric(helper.getLevel(), a, 10.0F);
            assertAlive(helper, a, "A 应存活");
            assertAlive(helper, b, "B 应存活");
            assertHealthNear(helper, a.getHealth(), 10.0F, "A 应为 10.0");
            assertHealthNear(helper, b.getHealth(), 15.0F, "B 应按增量降至 15.0");
            assertHealthNear(helper, WeAllGonnaDieManager.getSharedHealth(), 15.0F, "共享血池应为 15.0");
        } finally {
            cleanup(server, spawned, previous);
        }
        helper.succeed();
    }

    @GameTest(maxTicks = 20)
    public void switchingModeToSharedHealthNormalizesToLowest(GameTestHelper helper) {
        MinecraftServer server = helper.getLevel().getServer();
        WeAllGonnaDieConfig.Data previous = WeAllGonnaDieConfig.snapshot();
        List<ServerPlayer> spawned = new ArrayList<>();
        try {
            configureMode(true, LinkMode.DEATH_LINK);
            ServerPlayer a = spawnPlayer(helper, spawned, "SW_A", GameType.SURVIVAL);
            ServerPlayer b = spawnPlayer(helper, spawned, "SW_B", GameType.SURVIVAL);

            makeVulnerable(a, b);
            hurtGeneric(helper.getLevel(), a, 8.0F);
            assertHealthNear(helper, a.getHealth(), 12.0F, "切换前 A 应为 12.0");
            assertHealthNear(helper, b.getHealth(), 20.0F, "切换前 B 应为 20.0");

            configureMode(true, LinkMode.SHARED_HEALTH);
            WeAllGonnaDieManager.onConfigChanged(server);

            assertHealthNear(helper, a.getHealth(), 12.0F, "切换后 A 应保持 12.0");
            assertHealthNear(helper, b.getHealth(), 12.0F, "切换后 B 应拉平至最低血量 12.0");
            assertHealthNear(helper, WeAllGonnaDieManager.getSharedHealth(), 12.0F, "共享血池应为 12.0");
        } finally {
            cleanup(server, spawned, previous);
        }
        helper.succeed();
    }

    // ------------------------------------------------------------------
    // 19. Disabled mod
    // ------------------------------------------------------------------

    @GameTest(maxTicks = 20)
    public void disabledModDoesNotInterfereInBothModes(GameTestHelper helper) {
        MinecraftServer server = helper.getLevel().getServer();
        WeAllGonnaDieConfig.Data previous = WeAllGonnaDieConfig.snapshot();
        List<ServerPlayer> spawned = new ArrayList<>();
        try {
            // Disabled in death_link
            configureMode(false, LinkMode.DEATH_LINK);
            ServerPlayer a = spawnPlayer(helper, spawned, "DIS_A", GameType.SURVIVAL);
            ServerPlayer b = spawnPlayer(helper, spawned, "DIS_B", GameType.SURVIVAL);
            makeVulnerable(a, b);
            hurtGeneric(helper.getLevel(), a, 100.0F);
            assertDead(helper, a, "A 应已死亡");
            assertAlive(helper, b, "禁用模组时连坐死亡不应生效");

            removePlayers(server, spawned);
            WeAllGonnaDieManager.resetRuntimeState();

            // Disabled in shared_health
            configureMode(false, LinkMode.SHARED_HEALTH);
            ServerPlayer c = spawnPlayer(helper, spawned, "DIS_C", GameType.SURVIVAL);
            ServerPlayer d = spawnPlayer(helper, spawned, "DIS_D", GameType.SURVIVAL);
            makeVulnerable(c, d);

            hurtGeneric(helper.getLevel(), c, 6.0F);
            assertHealthNear(helper, c.getHealth(), 14.0F, "C 受伤后应为 14.0");
            assertHealthNear(helper, d.getHealth(), 20.0F, "禁用模组时共享血条伤害不应生效");

            c.heal(3.0F);
            assertHealthNear(helper, c.getHealth(), 17.0F, "C heal 后应为 17.0");
            assertHealthNear(helper, d.getHealth(), 20.0F, "禁用模组时共享血条回血不应生效");

            makeVulnerable(c);
            hurtGeneric(helper.getLevel(), c, 100.0F);
            assertDead(helper, c, "C 应已死亡");
            assertAlive(helper, d, "禁用模组时共享血条致死不应连坐 D");
        } finally {
            cleanup(server, spawned, previous);
        }
        helper.succeed();
    }

    // ------------------------------------------------------------------
    // 20. Config reload & broken JSON backup
    // ------------------------------------------------------------------

    @GameTest(maxTicks = 20)
    public void configReloadAndBrokenJsonBackup(GameTestHelper helper) {
        WeAllGonnaDieConfig.Data previous = WeAllGonnaDieConfig.snapshot();
        Path path = configPath();
        Path broken = brokenConfigPath();
        byte[] originalBytes = readFileIfExists(path);
        byte[] originalBrokenBytes = readFileIfExists(broken);
        try {
            Files.createDirectories(path.getParent());
            Files.writeString(path,
                    "{\"enabled\":false,\"mode\":\"shared_health\",\"broadcastMessages\":false}",
                    StandardCharsets.UTF_8);

            boolean validReload = WeAllGonnaDieConfig.reload();
            helper.assertTrue(validReload, "合法 JSON 重载应返回 true");
            helper.assertFalse(WeAllGonnaDieConfig.isEnabled(), "重载后 enabled 应为 false");
            helper.assertTrue(WeAllGonnaDieConfig.getMode() == LinkMode.SHARED_HEALTH,
                    "重载后 mode 应为 SHARED_HEALTH");
            helper.assertFalse(WeAllGonnaDieConfig.isBroadcastMessages(),
                    "重载后 broadcastMessages 应为 false");

            // Invalid field type
            String badTypeJson = "{\"enabled\":\"false\"}";
            Files.writeString(path, badTypeJson, StandardCharsets.UTF_8);
            Files.deleteIfExists(broken);

            boolean badTypeReload = WeAllGonnaDieConfig.reload();
            helper.assertFalse(badTypeReload, "字段类型非法的 JSON 重载应返回 false");
            helper.assertTrue(Files.isRegularFile(broken), "损坏配置应生成 .broken 备份文件");
            helper.assertTrue(badTypeJson.equals(Files.readString(broken, StandardCharsets.UTF_8)),
                    ".broken 文件应保留损坏的原始内容");
            helper.assertFalse(WeAllGonnaDieConfig.isEnabled(), "失败重载后应保留内存当前快照 enabled=false");
            helper.assertTrue(WeAllGonnaDieConfig.getMode() == LinkMode.SHARED_HEALTH,
                    "失败重载后应保留内存当前快照 mode=SHARED_HEALTH");
            helper.assertFalse(WeAllGonnaDieConfig.isBroadcastMessages(),
                    "失败重载后应保留内存当前快照 broadcastMessages=false");

            String rewritten = Files.readString(path, StandardCharsets.UTF_8);
            helper.assertTrue(rewritten.contains("\"shared_health\""), "live 配置文件应被重写为当前有效快照");

            // Syntax corruption
            String brokenSyntax = "{not valid json";
            Files.writeString(path, brokenSyntax, StandardCharsets.UTF_8);
            Files.deleteIfExists(broken);

            boolean syntaxReload = WeAllGonnaDieConfig.reload();
            helper.assertFalse(syntaxReload, "语法损坏的 JSON 重载应返回 false");
            helper.assertTrue(Files.isRegularFile(broken), "语法损坏配置应生成 .broken 备份文件");
            helper.assertTrue(brokenSyntax.equals(Files.readString(broken, StandardCharsets.UTF_8)),
                    ".broken 文件应保留语法损坏内容");
            helper.assertTrue(WeAllGonnaDieConfig.getMode() == LinkMode.SHARED_HEALTH,
                    "语法损坏重载后仍应保留当前内存快照");
        } catch (IOException e) {
            throw new AssertionError("IO error during configReloadAndBrokenJsonBackup", e);
        } finally {
            restoreFile(broken, originalBrokenBytes);
            restoreConfigFileAndSnapshot(path, originalBytes, previous);
            WeAllGonnaDieManager.resetRuntimeState();
        }
        helper.succeed();
    }

    // ------------------------------------------------------------------
    // 21. Command end-to-end
    // ------------------------------------------------------------------

    @GameTest(maxTicks = 20)
    public void commandEndToEnd(GameTestHelper helper) {
        MinecraftServer server = helper.getLevel().getServer();
        WeAllGonnaDieConfig.Data previous = WeAllGonnaDieConfig.snapshot();
        Path path = configPath();
        byte[] originalBytes = readFileIfExists(path);
        List<ServerPlayer> spawned = new ArrayList<>();
        try {
            configureMode(true, LinkMode.DEATH_LINK);
            WeAllGonnaDieConfig.update(cfg -> cfg.broadcastMessages = true);

            ServerPlayer a = spawnPlayer(helper, spawned, "CMD_A", GameType.SURVIVAL);
            ServerPlayer b = spawnPlayer(helper, spawned, "CMD_B", GameType.SURVIVAL);
            makeVulnerable(a, b);
            hurtGeneric(helper.getLevel(), a, 6.0F);
            assertHealthNear(helper, a.getHealth(), 14.0F, "命令前置: A 应为 14.0");
            assertHealthNear(helper, b.getHealth(), 20.0F, "命令前置: B 应为 20.0");

            CommandSourceStack source = server.createCommandSourceStack();

            // status
            server.getCommands().performPrefixedCommand(source, "weallgonnadie status");

            // mode shared_health -> normalizes online players to lowest health (14.0)
            server.getCommands().performPrefixedCommand(source, "weallgonnadie mode shared_health");
            helper.assertTrue(WeAllGonnaDieConfig.getMode() == LinkMode.SHARED_HEALTH,
                    "mode 命令应切换为 SHARED_HEALTH");
            assertHealthNear(helper, a.getHealth(), 14.0F, "命令切共享血条后 A 应为 14.0");
            assertHealthNear(helper, b.getHealth(), 14.0F, "命令切共享血条后 B 应拉平为 14.0");
            assertHealthNear(helper, WeAllGonnaDieManager.getSharedHealth(), 14.0F, "共享血池应为 14.0");

            // invalid mode should be ignored
            server.getCommands().performPrefixedCommand(source, "weallgonnadie mode invalid_mode");
            helper.assertTrue(WeAllGonnaDieConfig.getMode() == LinkMode.SHARED_HEALTH,
                    "非法 mode 命令不应覆盖当前模式");

            // set enabled false / true
            server.getCommands().performPrefixedCommand(source, "weallgonnadie set enabled false");
            helper.assertFalse(WeAllGonnaDieConfig.isEnabled(), "set enabled false 应生效");
            helper.assertTrue(WeAllGonnaDieManager.getSharedHealth() == null, "禁用后共享血池应清空");

            server.getCommands().performPrefixedCommand(source, "weallgonnadie set enabled true");
            helper.assertTrue(WeAllGonnaDieConfig.isEnabled(), "set enabled true 应生效");
            assertHealthNear(helper, WeAllGonnaDieManager.getSharedHealth(), 14.0F, "重新启用后共享血池应重建");

            // set broadcastMessages false
            server.getCommands().performPrefixedCommand(source, "weallgonnadie set broadcastMessages false");
            helper.assertFalse(WeAllGonnaDieConfig.isBroadcastMessages(),
                    "set broadcastMessages false 应生效");

            // reload from disk
            Files.writeString(path,
                    "{\"enabled\":true,\"mode\":\"death_link\",\"broadcastMessages\":true}",
                    StandardCharsets.UTF_8);
            server.getCommands().performPrefixedCommand(source, "weallgonnadie reload");
            helper.assertTrue(WeAllGonnaDieConfig.getMode() == LinkMode.DEATH_LINK,
                    "reload 命令应加载磁盘上的 death_link");
            helper.assertTrue(WeAllGonnaDieConfig.isBroadcastMessages(),
                    "reload 命令应加载磁盘上的 broadcastMessages=true");
            helper.assertTrue(WeAllGonnaDieManager.getSharedHealth() == null,
                    "reload 切回 death_link 后共享血池应清空");
        } catch (IOException e) {
            throw new AssertionError("IO error during commandEndToEnd", e);
        } finally {
            cleanup(server, spawned, previous);
            restoreFile(path, originalBytes);
        }
        helper.succeed();
    }

    // ------------------------------------------------------------------
    // 22-24. Custom linked death messages
    // ------------------------------------------------------------------

    @GameTest(maxTicks = 20)
    public void deathLinkCustomDeathMessageIncludesTriggerAndFallCause(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        MinecraftServer server = level.getServer();
        WeAllGonnaDieConfig.Data previous = WeAllGonnaDieConfig.snapshot();
        List<ServerPlayer> spawned = new ArrayList<>();
        Map<UUID, Component> deathMessages = new HashMap<>();
        try {
            configureMode(true, LinkMode.DEATH_LINK);
            ServerPlayer a = spawnPlayer(helper, spawned, "DLC_A", GameType.SURVIVAL, deathMessages);
            ServerPlayer b = spawnPlayer(helper, spawned, "DLC_B", GameType.SURVIVAL, deathMessages);

            makeVulnerable(a, b);
            a.hurtServer(level, level.damageSources().fall(), 100.0F);

            assertDead(helper, a, "触发者 A 应已死亡");
            assertDead(helper, b, "队友 B 应被连坐死亡");

            Component msgA = deathMessages.get(a.getUUID());
            Component msgB = deathMessages.get(b.getUUID());
            helper.assertTrue(msgA != null, "A 应收到死亡消息数据包");
            helper.assertTrue(msgB != null, "B 应收到死亡消息数据包");

            String textA = msgA.getString();
            String textB = msgB.getString();
            LOGGER.info("[CustomDeathMessage][fall] A={} | B={}", textA, textB);

            helper.assertTrue(textB.contains("DLC_B"), "B 死亡消息应包含自身名称 DLC_B: " + textB);
            helper.assertTrue(textB.contains("一同死亡（起因："), "B 死亡消息应包含连坐死亡模板: " + textB);
            helper.assertTrue(textB.contains("DLC_A"), "B 死亡消息应包含触发者名称 DLC_A: " + textB);
            helper.assertTrue(textB.toLowerCase().contains("hit the ground too hard"),
                    "B 死亡消息应包含摔落死因 hit the ground too hard: " + textB);
            helper.assertFalse(textA.contains("一同死亡（起因："), "触发者 A 死亡消息不应包含连坐模板: " + textA);
        } finally {
            cleanup(server, spawned, previous);
        }
        helper.succeed();
    }

    @GameTest(maxTicks = 20)
    public void deathLinkCustomDeathMessageIncludesMobKiller(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        MinecraftServer server = level.getServer();
        WeAllGonnaDieConfig.Data previous = WeAllGonnaDieConfig.snapshot();
        List<ServerPlayer> spawned = new ArrayList<>();
        Map<UUID, Component> deathMessages = new HashMap<>();
        Zombie zombie = new Zombie(level);
        try {
            configureMode(true, LinkMode.DEATH_LINK);
            ServerPlayer a = spawnPlayer(helper, spawned, "DLM_A", GameType.SURVIVAL, deathMessages);
            ServerPlayer b = spawnPlayer(helper, spawned, "DLM_B", GameType.SURVIVAL, deathMessages);

            zombie.setPos(a.getX(), a.getY(), a.getZ());
            level.addFreshEntity(zombie);

            makeVulnerable(a, b);
            a.hurtServer(level, level.damageSources().mobAttack(zombie), 100.0F);

            assertDead(helper, a, "触发者 A 应已死亡");
            assertDead(helper, b, "队友 B 应被连坐死亡");

            Component msgA = deathMessages.get(a.getUUID());
            Component msgB = deathMessages.get(b.getUUID());
            helper.assertTrue(msgA != null, "A 应收到死亡消息数据包");
            helper.assertTrue(msgB != null, "B 应收到死亡消息数据包");

            String textA = msgA.getString();
            String textB = msgB.getString();
            LOGGER.info("[CustomDeathMessage][mob] A={} | B={}", textA, textB);

            helper.assertTrue(textB.contains("DLM_B"), "B 死亡消息应包含自身名称 DLM_B: " + textB);
            helper.assertTrue(textB.contains("一同死亡（起因："), "B 死亡消息应包含连坐死亡模板: " + textB);
            helper.assertTrue(textB.contains("DLM_A"), "B 死亡消息应包含触发者名称 DLM_A: " + textB);
            helper.assertTrue(textB.contains("Zombie"), "B 死亡消息应包含击杀生物 Zombie: " + textB);
            helper.assertFalse(textA.contains("一同死亡（起因："), "触发者 A 死亡消息不应包含连坐模板: " + textA);
        } finally {
            zombie.discard();
            cleanup(server, spawned, previous);
        }
        helper.succeed();
    }

    @GameTest(maxTicks = 20)
    public void sharedHealthCustomDeathMessageIncludesModeTriggerAndLavaCause(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        MinecraftServer server = level.getServer();
        WeAllGonnaDieConfig.Data previous = WeAllGonnaDieConfig.snapshot();
        List<ServerPlayer> spawned = new ArrayList<>();
        Map<UUID, Component> deathMessages = new HashMap<>();
        try {
            configureMode(true, LinkMode.SHARED_HEALTH);
            ServerPlayer a = spawnPlayer(helper, spawned, "SHC_A", GameType.SURVIVAL, deathMessages);
            ServerPlayer b = spawnPlayer(helper, spawned, "SHC_B", GameType.SURVIVAL, deathMessages);

            makeVulnerable(a, b);
            a.hurtServer(level, level.damageSources().lava(), 100.0F);

            assertDead(helper, a, "触发者 A 应已死亡");
            assertDead(helper, b, "队友 B 应因共享血条归零而死亡");

            Component msgA = deathMessages.get(a.getUUID());
            Component msgB = deathMessages.get(b.getUUID());
            helper.assertTrue(msgA != null, "A 应收到死亡消息数据包");
            helper.assertTrue(msgB != null, "B 应收到死亡消息数据包");

            String textA = msgA.getString();
            String textB = msgB.getString();
            LOGGER.info("[CustomDeathMessage][lava] A={} | B={}", textA, textB);

            helper.assertTrue(textB.contains("SHC_B"), "B 死亡消息应包含自身名称 SHC_B: " + textB);
            helper.assertTrue(textB.contains("因共享血条归零而死亡（起因："), "B 死亡消息应包含共享血条归零模板: " + textB);
            helper.assertTrue(textB.contains("SHC_A"), "B 死亡消息应包含触发者名称 SHC_A: " + textB);
            helper.assertTrue(textB.toLowerCase().contains("lava"), "B 死亡消息应包含熔岩死因 lava: " + textB);
            helper.assertFalse(textA.contains("因共享血条归零而死亡（起因："), "触发者 A 死亡消息不应包含共享血条模板: " + textA);
        } finally {
            cleanup(server, spawned, previous);
        }
        helper.succeed();
    }

    // ------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------

    private static ServerPlayer spawnPlayer(
            GameTestHelper helper, List<ServerPlayer> spawned, String name, GameType mode) {
        return spawnPlayer(helper, spawned, name, mode, null);
    }

    private static ServerPlayer spawnPlayer(
            GameTestHelper helper,
            List<ServerPlayer> spawned,
            String name,
            GameType mode,
            @Nullable Map<UUID, Component> deathMessages) {
        ServerLevel level = helper.getLevel();
        MinecraftServer server = level.getServer();
        UUID playerId = UUID.randomUUID();
        CommonListenerCookie cookie = CommonListenerCookie.createInitial(
                new GameProfile(playerId, name), false);
        ServerPlayer player = new ServerPlayer(server, level, cookie.gameProfile(), cookie.clientInformation());
        Connection connection = deathMessages != null
                ? new CapturingConnection(PacketFlow.SERVERBOUND, playerId, deathMessages)
                : new Connection(PacketFlow.SERVERBOUND);
        new EmbeddedChannel(connection);
        server.getPlayerList().placeNewPlayer(connection, player, cookie);
        player.gameMode.changeGameModeForPlayer(mode);
        spawned.add(player);
        return player;
    }

    private static final class CapturingConnection extends Connection {
        private final UUID playerId;
        private final Map<UUID, Component> deathMessages;

        CapturingConnection(PacketFlow receiving, UUID playerId, Map<UUID, Component> deathMessages) {
            super(receiving);
            this.playerId = playerId;
            this.deathMessages = deathMessages;
        }

        @Override
        public void send(Packet<?> packet, @Nullable ChannelFutureListener listener, boolean flush) {
            if (packet instanceof ClientboundPlayerCombatKillPacket killPacket) {
                this.deathMessages.put(this.playerId, killPacket.message());
            }
            super.send(packet, listener, flush);
        }
    }

    private static void makeVulnerable(ServerPlayer... players) {
        for (ServerPlayer player : players) {
            if (player.connection != null && !player.connection.hasClientLoaded()) {
                player.connection.handleAcceptPlayerLoad(new ServerboundPlayerLoadedPacket());
            }
            player.setInvulnerableTime(0);
            player.damageCooldownTime = 0;
            player.setPermanentlyInvulnerable(false);
        }
    }

    private static ServerPlayer performRespawn(
            MinecraftServer server, List<ServerPlayer> spawned, ServerPlayer deadPlayer) {
        UUID id = deadPlayer.getUUID();
        deadPlayer.connection.handleClientCommand(
                new ServerboundClientCommandPacket(ServerboundClientCommandPacket.Action.PERFORM_RESPAWN));
        ServerPlayer respawned = server.getPlayerList().getPlayer(id);
        if (respawned == null) {
            throw new AssertionError("Respawned player missing from PlayerList: " + id);
        }
        replacePlayer(spawned, deadPlayer, respawned);
        return respawned;
    }

    private static void hurtGeneric(ServerLevel level, ServerPlayer player, float amount) {
        player.hurtServer(level, level.damageSources().generic(), amount);
    }

    private static void configureMode(boolean enabled, LinkMode mode) {
        WeAllGonnaDieConfig.update(cfg -> {
            cfg.enabled = enabled;
            cfg.mode = mode.id();
        });
    }

    private static void replacePlayer(List<ServerPlayer> spawned, ServerPlayer oldPlayer, ServerPlayer newPlayer) {
        int index = spawned.indexOf(oldPlayer);
        if (index >= 0) {
            spawned.set(index, newPlayer);
        } else {
            spawned.add(newPlayer);
        }
    }

    private static void removePlayers(MinecraftServer server, List<ServerPlayer> spawned) {
        for (ServerPlayer player : spawned) {
            if (!player.hasDisconnected()) {
                server.getPlayerList().remove(player);
            }
        }
        spawned.clear();
    }

    private static void cleanup(
            MinecraftServer server, List<ServerPlayer> spawned, WeAllGonnaDieConfig.Data previous) {
        removePlayers(server, spawned);
        WeAllGonnaDieConfig.restore(previous);
        WeAllGonnaDieManager.resetRuntimeState();
    }

    private static void assertDead(GameTestHelper helper, ServerPlayer player, String message) {
        helper.assertTrue(player.isDeadOrDying() || !player.isAlive(), message);
    }

    private static void assertAlive(GameTestHelper helper, ServerPlayer player, String message) {
        helper.assertTrue(player.isAlive() && !player.isDeadOrDying(), message);
    }

    private static void assertHealthNear(GameTestHelper helper, float actual, float expected, String message) {
        helper.assertTrue(Math.abs(actual - expected) <= EPSILON,
                message + " (expected=" + expected + ", actual=" + actual + ")");
    }

    private static byte[] readFileIfExists(Path path) {
        try {
            return Files.isRegularFile(path) ? Files.readAllBytes(path) : null;
        } catch (IOException e) {
            throw new AssertionError("Failed to snapshot " + path, e);
        }
    }

    private static void restoreFile(Path path, byte[] originalBytes) {
        try {
            if (originalBytes == null) {
                Files.deleteIfExists(path);
            } else {
                Files.createDirectories(path.getParent());
                Files.write(path, originalBytes);
            }
        } catch (IOException e) {
            throw new AssertionError("Failed to restore " + path, e);
        }
    }

    private static void restoreConfigFileAndSnapshot(
            Path path, byte[] originalBytes, WeAllGonnaDieConfig.Data previous) {
        WeAllGonnaDieConfig.restore(previous);
        restoreFile(path, originalBytes);
    }
}
