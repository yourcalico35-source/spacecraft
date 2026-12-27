package com.spacecraft.command;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.BoolArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.spacecraft.combat.WeaponSettings;
import com.spacecraft.combat.WeaponSettingsData;
import java.util.Locale;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.network.chat.Component;

/**
 * {@code /spacecraft weapons} (P9_DESIGN §8.1) : règles serveur des armes. Sans argument (opérateurs, niveau 2) : mode, activité
 * sur ce serveur, ce que le mode couvre en plus des armes ({@code WeaponRules#sparesOthers}, « Attaquer » du pilote automatique) et
 * interrupteurs. {@code mode auto|on|off}, {@code rule <nom> <vrai|faux>} et {@code reset} (administrateurs,
 * niveau 3) changent les règles et les gardent avec le monde ({@link WeaponSettingsData}).
 */
public final class WeaponCommands {
	private WeaponCommands() {
	}

	public static void initialize() {
		CommandRegistrationCallback.EVENT.register((dispatcher, buildContext, selection) -> register(dispatcher));
	}

	private static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
		dispatcher.register(Commands.literal("spacecraft")
			.then(Commands.literal("weapons").requires(Commands.hasPermission(Commands.LEVEL_GAMEMASTERS))
				.executes(context -> show(context.getSource()))
				.then(Commands.literal("mode").requires(Commands.hasPermission(Commands.LEVEL_ADMINS))
					.then(Commands.argument("mode", StringArgumentType.word())
						.suggests((context, builder) -> SharedSuggestionProvider.suggest(new String[] {"auto", "on", "off"}, builder))
						.executes(WeaponCommands::setMode)))
				.then(Commands.literal("rule").requires(Commands.hasPermission(Commands.LEVEL_ADMINS))
					.then(Commands.argument("rule", StringArgumentType.word())
						.suggests((context, builder) -> SharedSuggestionProvider.suggest(WeaponSettings.Rules.NAMES, builder))
						.then(Commands.argument("value", BoolArgumentType.bool()).executes(WeaponCommands::setRule))))
				.then(Commands.literal("reset").requires(Commands.hasPermission(Commands.LEVEL_ADMINS))
					.executes(context -> {
						WeaponSettingsData.store(context.getSource().getServer(), WeaponSettings.Rules.DEFAULTS);
						return show(context.getSource());
					}))));
	}

	private static int setMode(CommandContext<CommandSourceStack> context) {
		String name = StringArgumentType.getString(context, "mode").toLowerCase(Locale.ROOT);
		WeaponSettings.Mode mode = switch (name) {
			case "auto" -> WeaponSettings.Mode.AUTO;
			case "on" -> WeaponSettings.Mode.ON;
			case "off" -> WeaponSettings.Mode.OFF;
			default -> null;
		};
		if (mode == null) {
			context.getSource().sendFailure(Component.translatable("command.spacecraft.weapons.unknown_mode", name));
			return 0;
		}
		WeaponSettingsData.store(context.getSource().getServer(), WeaponSettings.rules().withMode(mode));
		return show(context.getSource());
	}

	private static int setRule(CommandContext<CommandSourceStack> context) {
		String name = StringArgumentType.getString(context, "rule").toLowerCase(Locale.ROOT);
		WeaponSettings.Rules rules = WeaponSettings.rules().with(name, BoolArgumentType.getBool(context, "value"));
		if (rules == null) {
			context.getSource().sendFailure(Component.translatable("command.spacecraft.weapons.unknown_rule", name));
			return 0;
		}
		WeaponSettingsData.store(context.getSource().getServer(), rules);
		return show(context.getSource());
	}

	private static int show(CommandSourceStack source) {
		WeaponSettings.Rules rules = WeaponSettings.rules();
		boolean active = WeaponSettings.active(source.getServer());
		source.sendSuccess(() -> Component.translatable("command.spacecraft.weapons.mode", rules.mode().getSerializedName(),
			Component.translatable(active ? "command.spacecraft.weapons.active" : "command.spacecraft.weapons.inactive")), false);
		source.sendSuccess(() -> Component.translatable("command.spacecraft.weapons.covers"), false);
		for (String name : WeaponSettings.Rules.NAMES) {
			Boolean value = rules.get(name);
			source.sendSuccess(() -> Component.translatable("command.spacecraft.weapons.rule", name, String.valueOf(value)), false);
		}
		return active ? 1 : 0;
	}
}
