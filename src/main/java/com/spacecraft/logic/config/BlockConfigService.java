package com.spacecraft.logic.config;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import com.spacecraft.SpaceCraft;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.content.menu.BlockConfigMenu;
import com.spacecraft.core.definition.BlockSuccessors;
import com.spacecraft.grid.GridContext;
import com.spacecraft.logic.Construct;
import com.spacecraft.logic.ConstructResolver;
import com.spacecraft.logic.GridOwners;
import com.spacecraft.logic.LogicPermissions;
import com.spacecraft.logic.LogicSettings;
import com.spacecraft.logic.RateLimits;
import com.spacecraft.network.payload.BlockConfigPayload;
import com.spacecraft.network.payload.BlockScreenStatePayload;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalInt;
import java.util.UUID;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.MenuProvider;
import net.minecraft.world.SimpleMenuProvider;

/**
 * Configuration générique des blocs (P9_DESIGN §4.4, §4.5) : ouverture de l'écran de configuration, réception de
 * {@link BlockConfigPayload}, état d'écran ({@link BlockScreenStatePayload}).
 *
 * <p>Validation d'un réglage, dans cet ordre : menu de ce numéro ouvert et valide ({@link ConfigurableMenu}) ; débit
 * ({@link LogicSettings#configPerSecond} par joueur, compté pour tout payload visant un menu valide) ; droit de
 * configurer ({@link LogicPermissions#mayConfigure}, revérifié à chaque réglage : la protection peut changer pendant que
 * l'écran est ouvert) ; champ commun ({@link CommonConfig}) ou du schéma du bloc ({@link Configurable}), type et bornes.
 * Thread du serveur.
 */
public final class BlockConfigService {
	/** Résultat d'un réglage reçu (tests). */
	public enum Outcome {
		NO_MENU,
		RATE_LIMITED,
		DENIED,
		UNKNOWN_FIELD,
		REFUSED,
		UNCHANGED,
		CHANGED
	}

	/** Clés de l'état d'écran. */
	public static final String NAME = "name";
	public static final String DEFAULT_NAME = "default_name";
	/** Type du bloc ({@link BlockSuccessors#typeId}) : le même pour un ancien bloc et son successeur, dont les réglages se copient de l'un à l'autre. */
	public static final String BLOCK = "block";
	public static final String ENABLED = "enabled";
	public static final String ON_OFF = "on_off";
	public static final String FUNCTIONAL = "functional";
	public static final String WORKING = "working";
	public static final String GROUPS = "groups";
	public static final String KNOWN_GROUPS = "known_groups";
	public static final String BLOCK_ID = "block_id";
	public static final String OWNER = "owner";
	public static final String ON_SHIP = "on_ship";
	public static final String SCHEMA = "schema";
	public static final String VALUES = "values";
	public static final String CUSTOM = "custom";
	/**
	 * Clés facultatives de l'état propre ({@link #CUSTOM}, P9 lot 3) : état détaillé affiché par l'écran générique à la place
	 * de « En marche » (clé de traduction), son argument (clé de traduction, ex. objet manquant) et sa couleur d'alerte.
	 */
	public static final String STATUS = "status";
	public static final String STATUS_ARG = "status_arg";
	public static final String STATUS_BAD = "status_bad";
	/**
	 * Clés facultatives (revue du lot 5, M-5) : champs du schéma que l'écran générique ne montre pas
	 * ({@link Configurable#hiddenFields}) et écran propre à proposer ({@link Configurable#ownScreen}).
	 */
	public static final String HIDDEN_FIELDS = "hidden_fields";
	public static final String OWN_SCREEN = "own_screen";
	/**
	 * Clés facultatives : champs que l'écran générique propose de reporter sur d'autres blocs du même type
	 * ({@link Configurable#copyable}) : réglages communs, et rôle propre à la place du bloc. Tableaux d'entiers, absents si vides.
	 * {@code own_extra} : libellés des réglages copiés hors du schéma ; {@code paste_note} : ce qu'un collage fait de plus.
	 */
	public static final String SHARED_FIELDS = "shared_fields";
	public static final String OWN_FIELDS = "own_fields";
	public static final String OWN_EXTRA = "own_extra";
	public static final String PASTE_NOTE = "paste_note";

	/** Valeur d'un champ dans l'état d'écran. */
	public record FieldValue(int id, ConfigValue value) {
		public static final Codec<FieldValue> CODEC = RecordCodecBuilder.create(instance -> instance.group(
			Codec.INT.fieldOf("id").forGetter(FieldValue::id),
			ConfigValue.CODEC.fieldOf("value").forGetter(FieldValue::value)
		).apply(instance, FieldValue::new));
	}

	private static final Map<UUID, long[]> RATES = new HashMap<>();

	private BlockConfigService() {
	}

	public static void initialize() {
		ServerPlayNetworking.registerGlobalReceiver(BlockConfigPayload.TYPE, (payload, context) -> onConfig(context.player(), payload));
		ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> RATES.remove(handler.player.getUUID()));
		ServerLifecycleEvents.SERVER_STOPPED.register(server -> RATES.clear());
	}

	/**
	 * Ouvre l'écran de configuration du bloc {@code gridPos} de la grille {@code context} pour ce joueur, s'il en a le droit
	 * (refus annoncé). Vrai si l'écran est ouvert.
	 */
	public static boolean open(ServerPlayer player, GridContext context, BlockPos gridPos) {
		if (!(context.getBlockEntity(gridPos) instanceof SEBlockEntity blockEntity) || !LogicPermissions.checkConfigure(player, context, gridPos)) {
			return false;
		}
		OptionalInt opened = player.openMenu(new SimpleMenuProvider((containerId, inventory, opener) ->
			new BlockConfigMenu(containerId, inventory, blockEntity), blockEntity.terminalName()));
		if (opened.isEmpty()) {
			return false;
		}
		if (player.containerMenu instanceof BlockConfigMenu menu) {
			sendState(player, menu);
		}
		return true;
	}

	/** Réglage reçu d'un client (public pour les GameTests, qui simulent le paquet). */
	public static Outcome onConfig(ServerPlayer player, BlockConfigPayload payload) {
		if (!(player.containerMenu instanceof ConfigurableMenu menu) || menu.configContainerId() != payload.containerId() || !menu.stillValid(player)) {
			return Outcome.NO_MENU;
		}
		SEBlockEntity blockEntity = menu.configTarget();
		GridContext context = blockEntity == null ? null : blockEntity.gridContext();
		if (blockEntity == null || context == null) {
			return Outcome.NO_MENU;
		}
		if (!consumeRate(player)) {
			return Outcome.RATE_LIMITED;
		}
		if (!LogicPermissions.mayConfigure(player, context, blockEntity.gridPos())) {
			return Outcome.DENIED;
		}
		Outcome outcome = apply(player, blockEntity, payload.fieldId(), payload.value());
		if (outcome == Outcome.CHANGED || outcome == Outcome.REFUSED) {
			// Changé : tous les écrans ouverts sur ce bloc suivent. Refusé : l'écran de l'auteur revient à l'état réel.
			broadcastState(player, blockEntity);
		}
		return outcome;
	}

	/** Applique un réglage (commun, sinon du schéma du bloc) sans contrôle de menu ni de droit. */
	public static Outcome apply(ServerPlayer player, SEBlockEntity blockEntity, int fieldId, ConfigValue value) {
		if (fieldId == CommonConfig.OPEN_SCREEN) {
			return openOwnScreen(player, blockEntity);
		}
		CommonConfig.Outcome common = CommonConfig.apply(blockEntity, fieldId, value);
		switch (common) {
			case CHANGED -> {
				return Outcome.CHANGED;
			}
			case UNCHANGED -> {
				return Outcome.UNCHANGED;
			}
			case REFUSED -> {
				return Outcome.REFUSED;
			}
			case NOT_COMMON -> {
			}
		}
		if (!(blockEntity instanceof Configurable configurable)) {
			return Outcome.UNKNOWN_FIELD;
		}
		ConfigSchema schema = configurable.schema();
		if (schema.field(fieldId) == null) {
			return Outcome.UNKNOWN_FIELD;
		}
		return schema.validate(fieldId, value)
			.map(normalized -> configurable.configure(player, fieldId, normalized) ? Outcome.CHANGED : Outcome.UNCHANGED)
			.orElse(Outcome.REFUSED);
	}

	/**
	 * Ouvre l'écran propre du bloc ({@link Configurable#ownScreen}) à la place de l'écran générique, bloc fonctionnel : son menu
	 * envoie l'état à son premier tick. Refusé sans écran propre.
	 */
	private static Outcome openOwnScreen(ServerPlayer player, SEBlockEntity blockEntity) {
		if (!(blockEntity instanceof Configurable configurable) || !blockEntity.isFunctional()) {
			return Outcome.REFUSED;
		}
		MenuProvider provider = configurable.ownScreen();
		return provider != null && player.openMenu(provider).isPresent() ? Outcome.UNCHANGED : Outcome.REFUSED;
	}

	private static boolean consumeRate(ServerPlayer player) {
		long now = RateLimits.now(player);
		long[] window = RATES.computeIfAbsent(player.getUUID(), uuid -> RateLimits.newWindow(now));
		return RateLimits.consume(window, now, LogicSettings.configPerSecond);
	}

	/** Remet à zéro le débit d'un joueur (tests). */
	public static void resetRate(ServerPlayer player) {
		RATES.remove(player.getUUID());
	}

	// --- État d'écran ---------------------------------------------------------------------------------

	/** État de l'écran de configuration du bloc (champs communs, schéma, valeurs, état propre), borné en taille. */
	public static CompoundTag screenState(SEBlockEntity blockEntity) {
		CompoundTag state = new CompoundTag();
		state.putString(NAME, blockEntity.customName());
		state.putString(DEFAULT_NAME, blockEntity.getBlockState().getBlock().getDescriptionId());
		state.putString(BLOCK, BlockSuccessors.typeId(blockEntity.getBlockState().getBlock()).toString());
		state.putBoolean(ENABLED, blockEntity.isEnabled());
		state.putBoolean(ON_OFF, blockEntity.hasOnOff());
		state.putBoolean(FUNCTIONAL, blockEntity.isFunctional());
		state.putBoolean(WORKING, blockEntity.isWorking());
		state.putLong(BLOCK_ID, blockEntity.blockId());
		state.store(GROUPS, Codec.STRING.listOf(), List.copyOf(blockEntity.groups()));
		GridContext context = blockEntity.gridContext();
		if (context != null) {
			state.putBoolean(ON_SHIP, context.isShip());
			String owner = GridOwners.ownerNameOf(context, blockEntity);
			if (owner != null) {
				state.putString(OWNER, owner);
			}
			Construct construct = ConstructResolver.resolve(context);
			state.store(KNOWN_GROUPS, Codec.STRING.listOf(), construct.groupNames(LogicSettings.groupNamesMax));
		}
		if (blockEntity instanceof Configurable configurable) {
			ConfigSchema schema = configurable.schema();
			state.store(SCHEMA, ConfigSchema.CODEC, schema);
			List<FieldValue> values = new ArrayList<>();
			for (ConfigField field : schema.fields()) {
				ConfigValue value = configurable.configValue(field.id());
				if (value != null) {
					values.add(new FieldValue(field.id(), value));
				}
			}
			state.store(VALUES, FieldValue.CODEC.listOf(), values);
			int[] hidden = configurable.hiddenFields();
			if (hidden.length > 0) {
				state.putIntArray(HIDDEN_FIELDS, hidden);
			}
			CopyableSettings copyable = configurable.copyable();
			putFields(state, SHARED_FIELDS, copyable.shared());
			putFields(state, OWN_FIELDS, copyable.own());
			if (!copyable.extra().isEmpty()) {
				state.store(OWN_EXTRA, Codec.STRING.listOf(), copyable.extra());
			}
			if (!copyable.pasteNote().isEmpty()) {
				state.putString(PASTE_NOTE, copyable.pasteNote());
			}
			if (configurable.ownScreen() != null) {
				state.putBoolean(OWN_SCREEN, true);
			}
			CompoundTag custom = configurable.screenState();
			if (!custom.isEmpty()) {
				state.put(CUSTOM, custom);
			}
		}
		if (state.sizeInBytes() > BlockScreenStatePayload.MAX_BYTES) {
			state.remove(CUSTOM);
			SpaceCraft.LOGGER.warn("État d'écran du bloc {} en {} trop gros : état propre retiré", state.getStringOr(BLOCK, "?"),
				blockEntity.gridPos().toShortString());
		}
		return state;
	}

	/** Écrit ces identifiants de champs sous {@code key}, rien s'il n'y en a aucun. */
	private static void putFields(CompoundTag state, String key, List<Integer> fieldIds) {
		if (!fieldIds.isEmpty()) {
			state.putIntArray(key, fieldIds.stream().mapToInt(Integer::intValue).toArray());
		}
	}

	/** Envoie l'état du bloc du menu au joueur. */
	public static void sendState(ServerPlayer player, ConfigurableMenu menu) {
		SEBlockEntity blockEntity = menu.configTarget();
		if (blockEntity != null) {
			sendState(player, menu, screenState(blockEntity));
		}
	}

	/** Envoie un état déjà calculé (mémorisé par l'écran générique pour sa comparaison périodique). */
	public static void sendState(ServerPlayer player, ConfigurableMenu menu, CompoundTag state) {
		if (menu instanceof BlockConfigMenu configMenu) {
			configMenu.rememberState(state);
		}
		send(player, menu.configContainerId(), state);
	}

	private static void send(ServerPlayer player, int containerId, CompoundTag state) {
		if (ServerPlayNetworking.canSend(player, BlockScreenStatePayload.TYPE)) {
			ServerPlayNetworking.send(player, new BlockScreenStatePayload(containerId, state));
		}
	}

	/** Envoie l'état du bloc à tous les joueurs dont un menu réglable est ouvert dessus (l'auteur compris). */
	public static void broadcastState(ServerPlayer author, SEBlockEntity blockEntity) {
		CompoundTag state = null;
		for (ServerPlayer player : author.level().getServer().getPlayerList().getPlayers()) {
			if (player.containerMenu instanceof ConfigurableMenu menu && menu.configTarget() == blockEntity) {
				if (state == null) {
					state = screenState(blockEntity);
				}
				sendState(player, menu, state.copy());
			}
		}
	}

	/** Lecture tolérante des valeurs d'un état d'écran (client). */
	public static List<FieldValue> values(CompoundTag state) {
		return state.read(VALUES, FieldValue.CODEC.listOf()).orElse(List.of());
	}

	/** Lecture tolérante du schéma d'un état d'écran (client). */
	public static ConfigSchema schema(CompoundTag state) {
		return state.read(SCHEMA, ConfigSchema.CODEC).orElse(ConfigSchema.EMPTY);
	}

	/** Lecture d'une liste de chaînes d'un état d'écran. */
	public static List<String> strings(CompoundTag state, String key) {
		return state.read(key, Codec.STRING.listOf()).orElse(List.of());
	}
}
