package com.spacecraft.space;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.portal.TeleportTransition;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Accès direct à l'espace (commandes d'opérateur) : téléportation sur l'astéroïde de départ (tranche 0), dans une autre
 * tranche aux mêmes coordonnées locales, et retour au point de réapparition dans l'overworld.
 */
public final class SpaceTravel {
	/** Regard à l'arrivée : vers l'est (+X), où se trouvent le soleil et l'astéroïde de glace. */
	private static final float ARRIVAL_YAW = -90.0F;

	private SpaceTravel() {
	}

	/** Niveau de la tranche 0 de l'espace, {@code null} si la dimension n'est pas chargée (pack de données retiré). */
	public static @Nullable ServerLevel spaceLevel(ServerPlayer player) {
		return player.level().getServer().getLevel(SpaceDimensions.SPACE);
	}

	/** Téléporte sur l'astéroïde de départ ; faux si la dimension n'existe pas. */
	public static boolean toStartAsteroid(ServerPlayer player) {
		ServerLevel space = spaceLevel(player);
		if (space == null) {
			return false;
		}
		player.teleport(new TeleportTransition(space, arrivalPoint(space), Vec3.ZERO, ARRIVAL_YAW, 0.0F, TeleportTransition.DO_NOTHING));
		return true;
	}

	/**
	 * Point d'arrivée : sur le sol de la colonne (0, 0), lu dans le monde réel puisque l'astéroïde a pu être
	 * creusé. On descend depuis {@link AsteroidField#ARRIVAL_SCAN_TOP} (au-dessus de l'astéroïde de départ et de son
	 * compagnon) ; si la colonne a été vidée, on arrive à cette hauteur.
	 */
	public static Vec3 arrivalPoint(ServerLevel space) {
		int bottom = AsteroidField.START_CENTER_Y - 30;
		BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos(0, AsteroidField.ARRIVAL_SCAN_TOP, 0);
		// getBlockState charge (et génère au besoin) le chunk : acceptable pour une commande.
		while (pos.getY() > bottom && space.getBlockState(pos).isAir()) {
			pos.move(Direction.DOWN);
		}
		int y = pos.getY() > bottom ? pos.getY() + 1 : AsteroidField.ARRIVAL_SCAN_TOP;
		return new Vec3(0.5, y, 0.5);
	}

	/**
	 * Téléporte aux mêmes x, y, z (repère local) dans le niveau {@code slice} (une tranche de l'espace), vitesse nulle, lacet
	 * et tangage gardés. Aucune borne verticale (outil d'opérateur).
	 */
	public static void toSlice(ServerPlayer player, ServerLevel slice) {
		player.teleport(new TeleportTransition(slice, player.position(), Vec3.ZERO, player.getYRot(), player.getXRot(),
			TeleportTransition.DO_NOTHING));
	}

	/**
	 * Retour au lit (ou à l'ancre) du joueur s'il est dans l'overworld, sinon au point d'apparition du monde.
	 * Le bloc de réapparition n'est pas consommé.
	 */
	public static void toOverworldSpawn(ServerPlayer player) {
		ServerPlayer.RespawnConfig config = player.getRespawnConfig();
		TeleportTransition transition = config != null && config.respawnData().dimension() == Level.OVERWORLD
			? player.findRespawnPositionAndUseSpawnBlock(false, TeleportTransition.DO_NOTHING)
			: TeleportTransition.createDefault(player, TeleportTransition.DO_NOTHING);
		player.teleport(transition);
	}
}
