package dev.laffey.weallgonnadie;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.minecraft.commands.CommandPermissionLevels;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.BooleanArgument;
import net.minecraft.commands.arguments.StringArgument;
import net.minecraft.commands.suggestions.ServerOnlyCustomSuggestion;
import net.minecraft.commands.suggestions.SuggestionContext;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * Registers the op-only {@code /weallgonnadie} command tree.
 */
public final class WeAllGonnaDieCommand {
    private static final SuggestionProvider<CommandSourceStack> MODE_SUGGESTIONS =
            ((ServerOnlyCustomSuggestion) (server, context, builder) -> {
                List<String> ids = Arrays.stream(LinkMode.values())
                        .map(LinkMode::id)
                        .toList();
                return SuggestionContext.suggest(ids, builder);
            }).toBrigadier();

    private static boolean registered;

    private WeAllGonnaDieCommand() {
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
        dispatcher.register(Commands.literal("weallgonnadie")
                .requires(Commands.hasPermission(CommandPermissionLevels.LEVEL_GAMEMASTERS))
                .then(Commands.literal("status")
                        .executes(WeAllGonnaDieCommand::status))
                .then(Commands.literal("mode")
                        .then(Commands.argument("mode", StringArgument.word())
                                .suggests(MODE_SUGGESTIONS)
                                .executes(WeAllGonnaDieCommand::setMode)))
                .then(Commands.literal("set")
                        .then(Commands.literal("enabled")
                                .then(Commands.argument("value", BooleanArgument.bool())
                                        .executes(WeAllGonnaDieCommand::setEnabled)))
                        .then(Commands.literal("broadcastMessages")
                                .then(Commands.argument("value", BooleanArgument.bool())
                                        .executes(WeAllGonnaDieCommand::setBroadcastMessages))))
                .then(Commands.literal("reload")
                        .executes(WeAllGonnaDieCommand::reload)));
    }

    private static int status(CommandContext<CommandSourceStack> context) {
        WeAllGonnaDieConfig.Data config = WeAllGonnaDieConfig.get();
        LinkMode mode = WeAllGonnaDieConfig.getMode();
        StringBuilder message = new StringBuilder();
        message.append(String.format(Locale.ROOT,
                "weallgonnadie 状态: enabled=%s | mode=%s (%s) | broadcastMessages=%s",
                config.enabled, mode.displayName(), mode.id(), config.broadcastMessages));
        Float pool = WeAllGonnaDieManager.getSharedHealth();
        if (config.enabled && mode == LinkMode.SHARED_HEALTH && pool != null) {
            message.append(String.format(Locale.ROOT, " | sharedHealth=%.2f", pool));
        }
        String text = message.toString();
        context.getSource().sendSuccess(() -> Component.literal(text), false);
        return 1;
    }

    private static int setMode(CommandContext<CommandSourceStack> context) {
        String raw = StringArgument.getString(context, "mode");
        LinkMode mode = LinkMode.fromId(raw);
        if (mode == null) {
            context.getSource().sendFailure(Component.literal(
                    "未知模式: " + raw + "（可选: death_link, shared_health）"));
            return 0;
        }
        MinecraftServer server = context.getSource().getServer();
        WeAllGonnaDieConfig.update(config -> config.mode = mode.id());
        WeAllGonnaDieManager.onConfigChanged(server);
        context.getSource().sendSuccess(() -> Component.literal(
                "weallgonnadie.mode 已设置为 " + mode.displayName() + " (" + mode.id() + ")"), true);
        return 1;
    }

    private static int setEnabled(CommandContext<CommandSourceStack> context) {
        boolean value = BooleanArgument.getBool(context, "value");
        WeAllGonnaDieConfig.update(config -> config.enabled = value);
        WeAllGonnaDieManager.onConfigChanged(context.getSource().getServer());
        context.getSource().sendSuccess(() -> Component.literal(
                "weallgonnadie.enabled 已设置为 " + value), true);
        return 1;
    }

    private static int setBroadcastMessages(CommandContext<CommandSourceStack> context) {
        boolean value = BooleanArgument.getBool(context, "value");
        WeAllGonnaDieConfig.update(config -> config.broadcastMessages = value);
        context.getSource().sendSuccess(() -> Component.literal(
                "weallgonnadie.broadcastMessages 已设置为 " + value), true);
        return 1;
    }

    private static int reload(CommandContext<CommandSourceStack> context) {
        boolean ok = WeAllGonnaDieConfig.reload();
        if (ok) {
            WeAllGonnaDieManager.onConfigChanged(context.getSource().getServer());
            context.getSource().sendSuccess(() -> Component.literal("weallgonnadie 配置已重新加载"), true);
            return 1;
        }
        context.getSource().sendFailure(Component.literal(
                "weallgonnadie 配置文件损坏，已备份为 config/weallgonnadie.json.broken，继续沿用当前配置，当前有效配置已写回 config/weallgonnadie.json"));
        return 0;
    }
}
