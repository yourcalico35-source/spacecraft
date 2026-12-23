package com.spacecraft.command;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.spacecraft.config.IntSetting;
import com.spacecraft.config.ServerConfigData;
import com.spacecraft.config.ServerSettings;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.network.chat.Component;
import org.jspecify.annotations.Nullable;

/**
 * {@code /spacecraft config} : réglages serveur gardés avec le monde ({@link ServerSettings}, {@link ServerConfigData}). Sans
 * argument (opérateurs, niveau 2) : tous les réglages avec valeur, défaut et bornes ; {@code <réglage>} : un seul. {@code
 * <réglage> <valeur>} et {@code reset [<réglage>]} (administrateurs, niveau 3) changent, appliquent tout de suite et
 * sauvegardent. Une valeur hors bornes ou un réglage inconnu est refusé sans rien changer.
 */
public final class ConfigCommands {
	private ConfigCommands() {
	}

	public static void initialize() {
		CommandRegistrationCallback.EVENT.register((dispatcher, buildContext, selection) -> register(dispatcher));
	}

	private static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
		dispatcher.register(Commands.literal("spacecraft")
			.then(Commands.literal("config").requires(Commands.hasPermission(Commands.LEVEL_GAMEMASTERS))
				.executes(context -> list(context.getSource()))
				.then(Commands.literal("reset")
					.executes(context -> resetAll(context.getSource()))
					.then(Commands.argument("setting", StringArgumentType.word())
						.suggests((context, builder) -> SharedSuggestionProvider.suggest(ServerSettings.names(), builder))
						.executes(context -> resetOne(context.getSource(), StringArgumentType.getString(context, "setting")))))
				.then(Commands.argument("setting", StringArgumentType.word())
					.suggests((context, builder) -> SharedSuggestionProvider.suggest(ServerSettings.names(), builder))
					.executes(context -> show(context.getSource(), StringArgumentType.getString(context, "setting")))
					.then(Commands.argument("value", IntegerArgumentType.integer())
						.executes(ConfigCommands::set)))));
	}

	/** Changer un réglage demande le niveau administrateur : refus clair (et non « réglage inconnu ») pour un opérateur de niveau 2. */
	private static boolean admin(CommandSourceStack source) {
		if (Commands.hasPermission(Commands.LEVEL_ADMINS).test(source)) {
			return true;
		}
		source.sendFailure(Component.translatable("command.spacecraft.config.admin_only"));
		return false;
	}

	private static @Nullable IntSetting find(CommandSourceStack source, String name) {
		IntSetting setting = ServerSettings.find(name);
		if (setting == null) {
			source.sendFailure(Component.translatable("command.spacecraft.config.unknown", name));
		}
		return setting;
	}

	private static Component line(IntSetting setting) {
		return Component.translatable("command.spacecraft.config.entry", setting.name(), setting.get(), setting.defaultValue(), setting.min(),
			setting.max(), Component.translatable(setting.descriptionKey()));
	}

	private static int list(CommandSourceStack source) {
		source.sendSuccess(() -> Component.translatable("command.spacecraft.config.header"), false);
		for (IntSetting setting : ServerSettings.ALL) {
			source.sendSuccess(() -> line(setting), false);
		}
		return 1;
	}

	private static int show(CommandSourceStack source, String name) {
		IntSetting setting = find(source, name);
		if (setting == null) {
			return 0;
		}
		source.sendSuccess(() -> line(setting), false);
		return 1;
	}

	private static int set(CommandContext<CommandSourceStack> context) {
		CommandSourceStack source = context.getSource();
		if (!admin(source)) {
			return 0;
		}
		IntSetting setting = find(source, StringArgumentType.getString(context, "setting"));
		if (setting == null) {
			return 0;
		}
		int value = IntegerArgumentType.getInteger(context, "value");
		if (!setting.inBounds(value)) {
			source.sendFailure(Component.translatable("command.spacecraft.config.out_of_range", value, setting.name(), setting.min(), setting.max()));
			return 0;
		}
		int before = setting.get();
		setting.set(value);
		ServerConfigData.store(source.getServer());
		source.sendSuccess(() -> Component.translatable("command.spacecraft.config.changed", setting.name(), value, before), true);
		return 1;
	}

	private static int resetOne(CommandSourceStack source, String name) {
		if (!admin(source)) {
			return 0;
		}
		IntSetting setting = find(source, name);
		if (setting == null) {
			return 0;
		}
		setting.reset();
		ServerConfigData.store(source.getServer());
		source.sendSuccess(() -> Component.translatable("command.spacecraft.config.reset_one", setting.name(), setting.defaultValue()), true);
		return 1;
	}

	private static int resetAll(CommandSourceStack source) {
		if (!admin(source)) {
			return 0;
		}
		ServerSettings.resetAll();
		ServerConfigData.store(source.getServer());
		source.sendSuccess(() -> Component.translatable("command.spacecraft.config.reset_all"), true);
		return 1;
	}
}
