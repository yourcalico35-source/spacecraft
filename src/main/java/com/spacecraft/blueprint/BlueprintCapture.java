package com.spacecraft.blueprint;

import com.spacecraft.core.TestHooks;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.ShipOwnership;
import com.spacecraft.ship.ShipRaycast;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.permissions.Permissions;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Capture d'un vaisseau en plan (P9_DESIGN §9.3) : blocs et orientations, sans contenu ni NBT de block entity ni état de
 * construction. Conditions : vaisseau lisible, droit de le modifier ({@code ShipOwnership#mayModify} : pas de copie du
 * vaisseau d'autrui), au plus {@link BlueprintSettings#MAX_BLOCKS} blocs, quotas de la bibliothèque. Le plan est écrit dans le
 * dossier global de la bibliothèque ({@link BlueprintLibrary#root()}), sous un nom de fichier lisible tiré du nom du plan,
 * que le message rappelle ; pour un joueur distant (bibliothèque côté client, 2026-12-05), il est envoyé sur son PC
 * ({@link #sharesFolder}). Les grilles statiques ne se capturent pas en v1 (on passe par le convertisseur de grille). Thread
 * du serveur.
 */
public final class BlueprintCapture {
	/** Résultat : plan enregistré et nom de son fichier dans le dossier de la bibliothèque, ou message de refus. */
	public record Result(@Nullable BlueprintInfo saved, @Nullable String fileName, Component message) {
		static Result refused(Component message) {
			return new Result(null, null, message);
		}

		public boolean success() {
			return saved != null;
		}
	}

	private BlueprintCapture() {
	}

	/**
	 * Vaisseau dont un bloc est sous le regard du joueur, à portée d'interaction et devant tout bloc du monde (même règle
	 * que le convertisseur de grille).
	 */
	public static Optional<ShipEntity> targetedShip(Level level, ServerPlayer player) {
		Vec3 eye = player.getEyePosition();
		Vec3 end = eye.add(player.getViewVector(1.0F).scale(player.blockInteractionRange()));
		BlockHitResult worldHit = level.clip(new ClipContext(eye, end, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, player));
		if (worldHit.getType() != HitResult.Type.MISS) {
			end = worldHit.getLocation();
		}
		return ShipManager.get(level).raycast(eye, end).map(ShipRaycast.Hit::ship);
	}

	/**
	 * Exempté du quota de plans par joueur (le quota total reste) : hôte d'une partie solo — le dossier est commun à tous ses
	 * mondes, c'est le sien — ou opérateur (niveau 2).
	 */
	public static boolean quotaExempt(ServerPlayer player) {
		return player.level().getServer().isSingleplayerOwner(player.nameAndId())
			|| player.permissions().hasPermission(Permissions.COMMANDS_GAMEMASTER);
	}

	/**
	 * Le joueur partage le dossier {@code blueprints/} du serveur (bibliothèque côté client, 2026-12-05, D9) : hôte d'une partie
	 * solo ou d'une partie en réseau local, dont le serveur intégré écrit et lit le dossier du PC, comme avant. Tout autre joueur
	 * (serveur dédié, invité d'une partie en réseau local) est distant : ses plans sont sur son PC et passent par le réseau
	 * ({@code BlueprintTransfer}).
	 */
	public static boolean sharesFolder(ServerPlayer player) {
		return player.level().getServer().isSingleplayerOwner(player.nameAndId()) || TestHooks.blueprintHost(player.getUUID());
	}

	/** Plan tiré du vaisseau ({@code data}), ou message de refus ({@code refusal}) : exactement l'un des deux. */
	public record Prepared(@Nullable BlueprintData data, @Nullable Component refusal) {
		static Prepared refused(Component message) {
			return new Prepared(null, message);
		}
	}

	/**
	 * Plan du vaisseau au nom du joueur, sous le nom {@code name} (null : nom du vaisseau, sinon « Plan »), toutes conditions
	 * vérifiées (vaisseau lisible, droit de le modifier, blocs, sections), sans rien enregistrer : la capture de l'hôte l'écrit dans
	 * la bibliothèque ({@link #capture}), celle d'un joueur distant l'envoie sur son PC ({@code BlueprintTransfer}).
	 */
	public static Prepared prepare(ServerPlayer player, ShipEntity ship, @Nullable String name) {
		if (ship.isRemoved() || ship.isUnreadable() || ship.getStorage().isEmpty()) {
			return Prepared.refused(Component.translatable("message.spacecraft.blueprint.unreadable"));
		}
		if (!ShipOwnership.mayModify(player, ship)) {
			return Prepared.refused(ShipOwnership.deniedMessage(ship));
		}
		BlueprintSettings.Limits limits = BlueprintSettings.Limits.current();
		int blocks = ship.getStorage().blockCount();
		if (blocks > limits.maxBlocks()) {
			return Prepared.refused(Component.translatable("message.spacecraft.blueprint.too_large", blocks, limits.maxBlocks()));
		}
		// Revue finale (I6) : un vaisseau étiré sur beaucoup de sections coûte autant qu'un plan bien plus gros.
		int sections = ship.getStorage().sectionKeys().size();
		if (sections > limits.maxSections()) {
			return Prepared.refused(Component.translatable("message.spacecraft.blueprint.too_spread", sections, limits.maxSections()));
		}
		String planName = name != null && !name.isBlank() ? name
			: ship.getCustomName() != null ? ship.getCustomName().getString() : "Plan";
		return new Prepared(BlueprintData.capture(UUID.randomUUID(), planName, player.getUUID(), player.getScoreboardName(),
			System.currentTimeMillis(), ship.getStorage(), state -> state.is(ModBlocks.PROJECTOR)), null);
	}

	/**
	 * Capture le vaisseau au nom du joueur, sous le nom {@code name} (null : nom du vaisseau, sinon « Plan ») : {@link #prepare},
	 * puis enregistrement dans la bibliothèque du serveur.
	 */
	public static Result capture(ServerPlayer player, ShipEntity ship, @Nullable String name) {
		Prepared prepared = prepare(player, ship, name);
		BlueprintData data = prepared.data();
		if (data == null) {
			return Result.refused(prepared.refusal());
		}
		int blocks = ship.getStorage().blockCount();
		return switch (BlueprintLibrary.get(player.level().getServer()).save(data, quotaExempt(player))) {
			case BlueprintLibrary.SaveResult.Saved saved -> new Result(saved.info(), saved.fileName(),
				Component.translatable("message.spacecraft.blueprint.captured_file", saved.info().name(), saved.info().blocks(), saved.fileName()));
			case BlueprintLibrary.SaveResult.Refused refused -> Result.refused(switch (refused.reason()) {
				case TOO_LARGE -> Component.translatable("message.spacecraft.blueprint.too_large", blocks, refused.limit());
				case PLAYER_QUOTA -> Component.translatable("message.spacecraft.blueprint.quota_player", refused.limit());
				case TOTAL_QUOTA -> Component.translatable("message.spacecraft.blueprint.quota_total", refused.limit());
				case IO_ERROR -> Component.translatable("message.spacecraft.blueprint.io_error");
				case TOO_SPREAD -> Component.translatable("message.spacecraft.blueprint.too_spread", data.sectionCount(), refused.limit());
			});
		};
	}
}
