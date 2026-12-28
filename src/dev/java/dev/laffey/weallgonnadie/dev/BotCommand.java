package dev.laffey.weallgonnadie.dev;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.builder.ArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.FloatArgument;
import net.minecraft.commands.arguments.StringArgument;
import net.minecraft.commands.suggestions.ServerOnlyCustomSuggestion;
import net.minecraft.commands.suggestions.SuggestionContext;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.GameType;
import net.minecraft.world.phys.Vec3;

import java.util.List;
import java.util.Locale;
import java.util.function.Function;

/**
 * Registers the unrestricted development-only {@code /bot} command tree.
 */
public final class BotCommand {
    private static final SuggestionProvider<CommandSourceStack> BOT_NAME_SUGGESTIONS =
            ((ServerOnlyCustomSuggestion) (server, context, builder) -> {
                List<String> names = FakeBotManager.listBots(server).stream()
                        .map(bot -> bot.getGameProfile().name())
                        .toList();
                return SuggestionContext.suggest(names, builder);
            }).toBrigadier();

    private static final GameType[] SUPPORTED_MODES = {
            GameType.SURVIVAL, GameType.ADVENTURE, GameType.CREATIVE, GameType.SPECTATOR
    };

    private static boolean registered;

    private BotCommand() {
    }

    public static void register() {
        if (registered) {
            return;
        }
        registered = true;
        CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, environment) ->
                registerCommands(dispatcher));
    }

    public static void registerCommands(CommandDispatcher<CommandSourceStack> dispatcher) {
        dispatcher.register(Commands.literal("bot")
                .then(Commands.literal("list")
                        .executes(BotCommand::list))
                .then(Commands.literal("spawn")
                        .then(withGameModes(
                                Commands.argument("name", StringArgument.word())
                                        .executes(ctx -> spawn(ctx, GameType.SURVIVAL)),
                                mode -> ctx -> spawn(ctx, mode))))
                .then(Commands.literal("remove")
                        .then(Commands.argument("name", StringArgument.word())
                                .suggests(BOT_NAME_SUGGESTIONS)
                                .executes(BotCommand::remove)))
                .then(Commands.literal("gamemode")
                        .then(withGameModes(
                                Commands.argument("name", StringArgument.word())
                                        .suggests(BOT_NAME_SUGGESTIONS),
                                mode -> ctx -> gamemode(ctx, mode))))
                .then(Commands.literal("damage")
                        .then(Commands.argument("name", StringArgument.word())
                                .suggests(BOT_NAME_SUGGESTIONS)
                                .then(Commands.argument("amount", FloatArgument.floatArg(0.1F))
                                        .executes(BotCommand::damage))))
                .then(Commands.literal("heal")
                        .then(Commands.argument("name", StringArgument.word())
                                .suggests(BOT_NAME_SUGGESTIONS)
                                .then(Commands.argument("amount", FloatArgument.floatArg(0.1F))
                                        .executes(BotCommand::heal))))
                .then(Commands.literal("kill")
                        .then(Commands.argument("name", StringArgument.word())
                                .suggests(BOT_NAME_SUGGESTIONS)
                                .executes(BotCommand::kill)))
                .then(Commands.literal("respawn")
                        .then(Commands.argument("name", StringArgument.word())
                                .suggests(BOT_NAME_SUGGESTIONS)
                                .executes(BotCommand::respawn))));
    }

    private static <T extends ArgumentBuilder<CommandSourceStack, T>> T withGameModes(
            T node,
            Function<GameType, com.mojang.brigadier.Command<CommandSourceStack>> commandFactory) {
        for (GameType mode : SUPPORTED_MODES) {
            node.then(Commands.literal(mode.getName()).executes(commandFactory.apply(mode)));
        }
        return node;
    }

    private static int list(CommandContext<CommandSourceStack> context) {
        MinecraftServer server = context.getSource().getServer();
        List<ServerPlayer> bots = FakeBotManager.listBots(server);
        if (bots.isEmpty()) {
            context.getSource().sendSuccess(() -> Component.literal("[bot] 当前没有在线机器人"), false);
            return 1;
        }
        StringBuilder sb = new StringBuilder("[bot] 在线机器人 (").append(bots.size()).append("):");
        for (ServerPlayer bot : bots) {
            sb.append("\n- ").append(FakeBotManager.formatBotStatus(bot));
        }
        String text = sb.toString();
        context.getSource().sendSuccess(() -> Component.literal(text), false);
        return bots.size();
    }

    private static int spawn(CommandContext<CommandSourceStack> context, GameType mode) {
        CommandSourceStack source = context.getSource();
        MinecraftServer server = source.getServer();
        String name = StringArgument.getString(context, "name");
        ServerLevel level = source.getLevel();
        ServerPlayer executor = source.getPlayer();
        Vec3 pos;
        float yaw;
        if (executor != null) {
            Vec3 origin = executor.position();
            pos = FakeBotManager.computeFrontPosition(origin, executor.getYRot(), 2.5, 0.0);
            yaw = FakeBotManager.computeYawFacing(pos, origin);
        } else {
            pos = source.getPosition();
            yaw = 0.0F;
        }

        ServerPlayer bot = FakeBotManager.spawnBot(server, level, pos, yaw, name, mode);
        if (bot == null) {
            source.sendFailure(Component.literal("[bot] 机器人已在线或名称冲突: " + name));
            return 0;
        }
        source.sendSuccess(() -> Component.literal(
                "[bot] 已生成 " + bot.getGameProfile().name() + " (" + mode.getName() + ")"), false);
        return 1;
    }

    private static int remove(CommandContext<CommandSourceStack> context) {
        String name = StringArgument.getString(context, "name");
        boolean removed = FakeBotManager.removeBot(context.getSource().getServer(), name);
        if (!removed) {
            context.getSource().sendFailure(Component.literal("[bot] 未找到在线机器人: " + name));
            return 0;
        }
        context.getSource().sendSuccess(() -> Component.literal("[bot] 已移除机器人: " + name), false);
        return 1;
    }

    private static int gamemode(CommandContext<CommandSourceStack> context, GameType mode) {
        ServerPlayer bot = requireBot(context);
        if (bot == null) {
            return 0;
        }
        boolean changed = FakeBotManager.setGameMode(bot, mode);
        String msg = changed
                ? "[bot] 已将 " + bot.getGameProfile().name() + " 切换为 " + mode.getName()
                : "[bot] " + bot.getGameProfile().name() + " 已经是 " + mode.getName();
        context.getSource().sendSuccess(() -> Component.literal(msg), false);
        return 1;
    }

    private static int damage(CommandContext<CommandSourceStack> context) {
        ServerPlayer bot = requireBot(context);
        if (bot == null) {
            return 0;
        }
        float amount = FloatArgument.getFloat(context, "amount");
        boolean applied = FakeBotManager.damageBot(bot, amount);
        String msg = String.format(Locale.ROOT,
                "[bot] 对 %s 造成 %.1f 点伤害（%s，当前 HP %.1f/%.1f）",
                bot.getGameProfile().name(), amount, applied ? "生效" : "未生效",
                bot.getHealth(), bot.getMaxHealth());
        context.getSource().sendSuccess(() -> Component.literal(msg), false);
        return applied ? 1 : 0;
    }

    private static int heal(CommandContext<CommandSourceStack> context) {
        ServerPlayer bot = requireBot(context);
        if (bot == null) {
            return 0;
        }
        float amount = FloatArgument.getFloat(context, "amount");
        FakeBotManager.healBot(bot, amount);
        String msg = String.format(Locale.ROOT,
                "[bot] 已治疗 %s %.1f 点生命（当前 HP %.1f/%.1f）",
                bot.getGameProfile().name(), amount, bot.getHealth(), bot.getMaxHealth());
        context.getSource().sendSuccess(() -> Component.literal(msg), false);
        return 1;
    }

    private static int kill(CommandContext<CommandSourceStack> context) {
        ServerPlayer bot = requireBot(context);
        if (bot == null) {
            return 0;
        }
        FakeBotManager.killBot(bot);
        context.getSource().sendSuccess(() -> Component.literal(
                "[bot] 已击杀 " + bot.getGameProfile().name()), false);
        return 1;
    }

    private static int respawn(CommandContext<CommandSourceStack> context) {
        ServerPlayer bot = requireBot(context);
        if (bot == null) {
            return 0;
        }
        ServerPlayer respawned = FakeBotManager.respawnBot(context.getSource().getServer(), bot);
        if (respawned == null) {
            context.getSource().sendFailure(Component.literal(
                    "[bot] " + bot.getGameProfile().name() + " 当前未处于死亡状态，无需重生"));
            return 0;
        }
        String msg = String.format(Locale.ROOT,
                "[bot] 已重生 %s（当前 HP %.1f/%.1f）",
                respawned.getGameProfile().name(), respawned.getHealth(), respawned.getMaxHealth());
        context.getSource().sendSuccess(() -> Component.literal(msg), false);
        return 1;
    }

    private static ServerPlayer requireBot(CommandContext<CommandSourceStack> context) {
        String name = StringArgument.getString(context, "name");
        ServerPlayer bot = FakeBotManager.findBot(context.getSource().getServer(), name);
        if (bot == null) {
            context.getSource().sendFailure(Component.literal("[bot] 未找到在线机器人: " + name));
        }
        return bot;
    }
}
