package com.spacecraft.logic.config;

import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.core.definition.BlockSuccessors;
import com.spacecraft.grid.BlockGrid;
import com.spacecraft.grid.GridContext;
import com.spacecraft.logic.Agent;
import com.spacecraft.logic.LogicPermissions;
import com.spacecraft.logic.LogicSettings;
import com.spacecraft.logic.RateLimits;
import com.spacecraft.logic.TargetRights;
import com.spacecraft.network.payload.BlockSettingsPayload;
import com.spacecraft.network.payload.BlockSettingsResultPayload;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntityType;
import org.jspecify.annotations.Nullable;

/**
 * Report des réglages d'un bloc sur d'autres du même type (P9_DESIGN §4.4 ; un ancien bloc et son successeur à la vraie taille sont du
 * même type, {@link BlockSuccessors#sameType}), demandé depuis l'écran du bloc
 * ({@link BlockSettingsPayload}) : régler une roue puis donner ses réglages à toutes celles du véhicule, au lieu de les
 * ressaisir une à une.
 * <ul>
 *   <li><b>Appliquer à tous</b> : réglages communs ({@link CopyableSettings#shared}) du bloc ouvert, sur les autres blocs du même
 *       type de sa grille. La grille, pas la construction : un vaisseau amarré n'est pas touché. Le rôle propre à la
 *       place de chaque bloc ({@link CopyableSettings#own}) ne bouge pas ;</li>
 *   <li><b>Copier</b>, <b>Coller</b> : copie conforme, rôle compris, sur un bloc choisi du même type, de n'importe quelle
 *       grille. Le presse-papiers est un instantané gardé ici, un par joueur, oublié à la déconnexion.</li>
 * </ul>
 * Nom, groupes et marche/arrêt ({@link CommonConfig}) ne sont jamais reportés. Le paquet ne porte aucune valeur : les réglages
 * sont lus ici, sur le bloc. Ceux qui ne sont pas des champs du schéma (listes d'actions, filtre, programme : {@link CopiedExtra})
 * suivent « Copier » et « Coller », jamais « Appliquer à tous ». Un collage ne démarre rien ({@link Configurable#settingsPasted}).
 *
 * <p>Contrôles, dans l'ordre de {@link BlockConfigService#onConfig} : menu de ce numéro ouvert et valide ; un jeton de débit par
 * opération, quel que soit le nombre de blocs ({@link LogicSettings#settingsCopyPerSecond}) ; droit de configurer le bloc
 * ouvert ; bloc qui déclare des champs à reporter. Puis, pour chaque bloc d'un lot, le droit de le commander
 * ({@link TargetRights}, la règle du terminal) et, champ par champ, les bornes de son propre schéma. Un bloc ou un champ refusé
 * n'arrête pas les autres. Thread du serveur.
 */
public final class SettingsCopyService {
	/** Issue d'une opération. L'ordre est celui du réseau ({@link BlockSettingsResultPayload}) : ajouter à la fin seulement. */
	public enum Outcome {
		NO_MENU,
		RATE_LIMITED,
		/** Bloc sans champ à reporter (l'écran n'en montre pas les boutons). */
		NOT_COPYABLE,
		DENIED,
		NOTHING_COPIED,
		OTHER_TYPE,
		/** Aucun autre bloc de ce type sur la grille. */
		NO_TARGET,
		DONE,
		/** Programme copié vide, sur un bloc qui en a un : rien n'est collé. */
		EMPTY_PROGRAM
	}

	/**
	 * Résultat d'une opération. Comptes exclusifs par bloc visé, sauf pour « Coller », dont le seul bloc peut être à la fois modifié et
	 * refusé (collé en partie) : {@code changed} (au moins un réglage modifié, aucun refusé), {@code unchanged} (déjà réglé), {@code denied} (pas le droit de le commander), {@code refused} (au moins un champ non pris),
	 * {@code skipped} (pas encore vus : {@link LogicSettings#settingsCopyMaxBlocks} blocs ont déjà été modifiés). Tous à zéro pour une copie et pour toute issue
	 * autre que {@link Outcome#DONE}.
	 */
	public record Result(BlockSettingsPayload.Op op, Outcome outcome, int changed, int unchanged, int denied, int refused, int skipped) {
		/** Résultat sans bloc visé. */
		private static Result of(BlockSettingsPayload.Op op, Outcome outcome) {
			return new Result(op, outcome, 0, 0, 0, 0, 0);
		}
	}

	/**
	 * Réglages copiés : valeurs lues sur un bloc {@code block} de block entity {@code type}, dans l'ordre d'application, et ceux qui ne
	 * sont pas des champs ({@code extra}, null s'il n'en a pas).
	 */
	private record Clipboard(Block block, BlockEntityType<?> type, List<BlockConfigService.FieldValue> values, @Nullable CopiedExtra extra) {
	}

	/** Écart sous lequel deux nombres sont la même valeur (erreurs d'arrondi du pas des champs). */
	private static final double SAME_NUMBER = 1.0e-9;

	private static final Map<UUID, Clipboard> CLIPBOARDS = new HashMap<>();

	private SettingsCopyService() {
	}

	public static void initialize() {
		ServerPlayNetworking.registerGlobalReceiver(BlockSettingsPayload.TYPE, (payload, context) -> onSettings(context.player(), payload));
		ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> forget(handler.player));
		ServerLifecycleEvents.SERVER_STOPPED.register(server -> CLIPBOARDS.clear());
	}

	/** Opération reçue d'un client (public pour les GameTests, qui simulent le paquet) ; le résultat est aussi envoyé au joueur. */
	public static Result onSettings(ServerPlayer player, BlockSettingsPayload payload) {
		BlockSettingsPayload.Op op = payload.op();
		if (!(player.containerMenu instanceof ConfigurableMenu menu) || menu.configContainerId() != payload.containerId() || !menu.stillValid(player)) {
			return Result.of(op, Outcome.NO_MENU);
		}
		SEBlockEntity blockEntity = menu.configTarget();
		GridContext context = blockEntity == null ? null : blockEntity.gridContext();
		if (blockEntity == null || context == null) {
			return Result.of(op, Outcome.NO_MENU);
		}
		if (!RateLimits.tryConsume(player, RateLimits.Channel.BLOCK_SETTINGS, LogicSettings.settingsCopyPerSecond)) {
			return answer(player, payload.containerId(), Result.of(op, Outcome.RATE_LIMITED));
		}
		if (!LogicPermissions.mayConfigure(player, context, blockEntity.gridPos())) {
			return answer(player, payload.containerId(), Result.of(op, Outcome.DENIED));
		}
		if (!(blockEntity instanceof Configurable configurable)) {
			return Result.of(op, Outcome.NOT_COPYABLE);
		}
		CopyableSettings copyable = configurable.copyable();
		if (copyable.isEmpty() || op == BlockSettingsPayload.Op.APPLY_ALL && copyable.shared().isEmpty()) {
			return Result.of(op, Outcome.NOT_COPYABLE);
		}
		Result result = switch (op) {
			case COPY -> {
				CLIPBOARDS.put(player.getUUID(), new Clipboard(blockEntity.getBlockState().getBlock(), blockEntity.getType(),
					read(configurable, copyable.all()), configurable.copyExtra()));
				yield Result.of(op, Outcome.DONE);
			}
			case PASTE -> paste(player, blockEntity, configurable);
			case APPLY_ALL -> applyToAll(player, context.grid(), blockEntity, read(configurable, copyable.shared()));
		};
		return answer(player, payload.containerId(), result);
	}

	/** Bloc dont les réglages sont dans le presse-papiers du joueur, ou null sans copie. */
	public static @Nullable Block copiedBlock(ServerPlayer player) {
		Clipboard clipboard = CLIPBOARDS.get(player.getUUID());
		return clipboard == null ? null : clipboard.block();
	}

	/** Oublie les réglages copiés par ce joueur (déconnexion, tests). */
	public static void forget(ServerPlayer player) {
		CLIPBOARDS.remove(player.getUUID());
	}

	/** Colle le presse-papiers du joueur sur le bloc ouvert ; ses écrans suivent, comme après un réglage simple. */
	private static Result paste(ServerPlayer player, SEBlockEntity blockEntity, Configurable configurable) {
		BlockSettingsPayload.Op op = BlockSettingsPayload.Op.PASTE;
		Clipboard clipboard = CLIPBOARDS.get(player.getUUID());
		if (clipboard == null) {
			return Result.of(op, Outcome.NOTHING_COPIED);
		}
		if (!sameType(clipboard.block(), clipboard.type(), blockEntity)) {
			return Result.of(op, Outcome.OTHER_TYPE);
		}
		Outcome refusal = clipboard.extra() == null ? null : clipboard.extra().refusal(blockEntity);
		if (refusal != null) {
			return Result.of(op, refusal);
		}
		CopiedExtra.Effect effect = apply(player, configurable, clipboard.values());
		if (clipboard.extra() != null) {
			effect = effect.and(clipboard.extra().pasteOn(player, blockEntity));
		}
		if (effect.changed()) {
			configurable.settingsPasted();
		}
		if (effect.changed() || effect.refused()) {
			BlockConfigService.broadcastState(player, blockEntity);
		}
		return new Result(op, Outcome.DONE, effect.changed() ? 1 : 0, effect.changed() || effect.refused() ? 0 : 1, 0, effect.refused() ? 1 : 0, 0);
	}

	/**
	 * Donne {@code values} aux autres blocs du type de {@code source} de la grille {@code grid}. Les droits du joueur sont résolus
	 * une fois pour le lot ; les écrans ouverts sur ces blocs suivent par la comparaison périodique de leur menu
	 * ({@code BlockConfigMenu#broadcastChanges}), sans envoi par bloc.
	 */
	private static Result applyToAll(ServerPlayer player, BlockGrid grid, SEBlockEntity source, List<BlockConfigService.FieldValue> values) {
		BlockSettingsPayload.Op op = BlockSettingsPayload.Op.APPLY_ALL;
		Block block = source.getBlockState().getBlock();
		TargetRights rights = new TargetRights(new Agent.PlayerAgent(player), player.level());
		int changed = 0;
		int unchanged = 0;
		int denied = 0;
		int refused = 0;
		int skipped = 0;
		// Copie de la liste : un réglage peut toucher la grille pendant le parcours.
		for (SEBlockEntity target : List.copyOf(grid.blockEntities())) {
			if (target == source || target.isRemoved() || !sameType(block, source.getType(), target) || !(target instanceof Configurable configurable)) {
				continue;
			}
			GridContext context = target.gridContext();
			if (context == null || context.grid() != grid) {
				continue;
			}
			// Borne sur les blocs modifiés, pas sur ceux déjà réglés : un nouveau clic reprend là où celui-ci s'arrête.
			if (changed + refused >= LogicSettings.settingsCopyMaxBlocks) {
				skipped++;
				continue;
			}
			if (!rights.allows(context, target)) {
				denied++;
				continue;
			}
			CopiedExtra.Effect effect = apply(player, configurable, values);
			if (effect.refused()) {
				refused++;
			} else if (effect.changed()) {
				changed++;
			} else {
				unchanged++;
			}
		}
		if (changed + unchanged + denied + refused + skipped == 0) {
			return Result.of(op, Outcome.NO_TARGET);
		}
		return new Result(op, Outcome.DONE, changed, unchanged, denied, refused, skipped);
	}

	/** Même bloc pour un joueur, et mêmes réglages : la même block entity (les numéros de champ n'ont de sens que pour elle). */
	private static boolean sameType(Block block, BlockEntityType<?> type, SEBlockEntity target) {
		return target.getType() == type && BlockSuccessors.sameType(block, target.getBlockState().getBlock());
	}

	/** Valeurs courantes de ces champs, dans leur ordre ; une valeur inconnue du bloc est omise. */
	private static List<BlockConfigService.FieldValue> read(Configurable configurable, List<Integer> fieldIds) {
		List<BlockConfigService.FieldValue> values = new ArrayList<>(fieldIds.size());
		for (int fieldId : fieldIds) {
			ConfigValue value = configurable.configValue(fieldId);
			if (value != null) {
				values.add(new BlockConfigService.FieldValue(fieldId, value));
			}
		}
		return List.copyOf(values);
	}

	/**
	 * Applique ces valeurs à un bloc, dans leur ordre, sans contrôle de droit. Le schéma est relu à chaque champ : les bornes de
	 * l'un peuvent dépendre de la valeur du précédent (hauteur d'une roue, bornée par sa course). Une valeur déjà en place n'est
	 * pas une modification, telle quelle ou ramenée au pas du champ : une valeur posée hors du pas par une action ou un programme
	 * (vitesse d'une roue) serait sinon refusée au second report, le bloc visé l'ayant déjà ramenée au pas.
	 */
	private static CopiedExtra.Effect apply(ServerPlayer player, Configurable target, List<BlockConfigService.FieldValue> values) {
		boolean changed = false;
		boolean refused = false;
		for (BlockConfigService.FieldValue copied : values) {
			ConfigValue current = target.configValue(copied.id());
			if (same(current, copied.value())) {
				continue;
			}
			Optional<ConfigValue> normalized = target.schema().validate(copied.id(), copied.value());
			if (normalized.isPresent() && same(current, normalized.get())) {
				continue;
			}
			if (normalized.isPresent() && target.acceptsPaste(copied.id(), normalized.get()) && target.configure(player, copied.id(), normalized.get())) {
				changed = true;
			} else {
				refused = true;
			}
		}
		return new CopiedExtra.Effect(changed, refused);
	}

	private static boolean same(@Nullable ConfigValue current, ConfigValue wanted) {
		if (current instanceof ConfigValue.Num a && wanted instanceof ConfigValue.Num b) {
			return Math.abs(a.value() - b.value()) <= SAME_NUMBER;
		}
		return wanted.equals(current);
	}

	/** Envoie le résultat au joueur, avec le type du bloc de son presse-papiers, et le rend. */
	private static Result answer(ServerPlayer player, int containerId, Result result) {
		if (ServerPlayNetworking.canSend(player, BlockSettingsResultPayload.TYPE)) {
			Block copied = copiedBlock(player);
			ServerPlayNetworking.send(player, new BlockSettingsResultPayload(containerId, result,
				copied == null ? "" : BlockSuccessors.typeId(copied).toString()));
		}
		return result;
	}
}
