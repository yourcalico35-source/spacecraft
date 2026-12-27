package com.spacecraft.ship.attach;

import com.spacecraft.combat.WeaponRules;
import com.spacecraft.grid.construction.GridDamage;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.AABB;
import org.jspecify.annotations.Nullable;

/**
 * Écrasement sous une coque, armes coupées sur un serveur multijoueur ({@link WeaponRules#sparesPlayer}, docs/SUFFOCATION_DESIGN.md) : un
 * joueur coincé, à pied ou en selle, par au moins un vaisseau dont le responsable ({@link GridDamage#blameOf}, le même que pour les chocs)
 * n'est pas de son équipage n'étouffe pas. Coincé {@link #RELEASE_TICKS} ticks de suite, il est posé dehors, de son côté du vaisseau
 * ({@link SafeArrival#release}) : garé là, ce vaisseau ne doit pas le garder prisonnier ; endormi, il attend d'être réveillé. Son
 * vaisseau, celui d'un allié, une épave sans responsable, la partie solo et les armes actives gardent la règle de
 * {@link HullGuard#crushTick}. Vaisseaux amarrés ou articulés : le responsable est celui du vaisseau qui conduit l'ensemble
 * ({@link GridDamage#driverOf}), quel que soit le propriétaire de la coque qui l'écrase.
 *
 * <p>Coût : rien tant que personne n'est coincé. Le responsable, qui demande toute la construction du vaisseau, n'est cherché qu'une fois
 * par {@link #VERDICT_TICKS} ticks et par vaisseau, ou quand le pilote change. Thread serveur.
 */
public final class UnarmedCrush {
	/**
	 * Ticks coincé avant d'être posé dehors : trois secondes, le délai qu'un joueur coincé sans raison connue attend déjà. Un vaisseau qui
	 * se pose et repart, ou dont le pilote voit son erreur, le libère avant sans qu'il change de place.
	 */
	static final int RELEASE_TICKS = SafeArrival.RELEASE_TICKS;
	/** Ticks où le verdict sur un vaisseau est gardé, au même pilote. */
	static final int VERDICT_TICKS = 20;
	/** Distance (blocs) en deçà de laquelle une coque qui ne recoupe pas le joueur le serre pourtant contre celle qui le recoupe. */
	private static final double TOUCH = 0.1;

	/** Verdict gardé : le responsable du vaisseau {@code ship} (identifiant d'entité) épargne-t-il ce joueur ? */
	record Verdict(int ship, @Nullable UUID pilot, long tick, boolean spares) {
	}

	private UnarmedCrush() {
	}

	/** Le joueur, coincé ce tick par les vaisseaux {@code pins}, est-il épargné ? Posé dehors s'il l'est depuis assez longtemps. */
	static boolean spares(ServerPlayer player, ServerLevel level, ShipManager ships, List<ShipEntity> pins) {
		if (!WeaponRules.sparesOthers(level)) {
			return false;
		}
		ServerShipAttachments.Session session = ServerShipAttachments.session(player);
		if (!pressedByAStranger(player, level, session, ships, pins)) {
			return false;
		}
		session.sparedCrushTicks++;
		if (session.crushStreak >= RELEASE_TICKS && !player.isSleeping()) {
			SafeArrival.release(player, pins);
		}
		return true;
	}

	private static boolean pressedByAStranger(ServerPlayer player, ServerLevel level, ServerShipAttachments.Session session, ShipManager ships,
		List<ShipEntity> pins) {
		for (ShipEntity ship : pins) {
			if (verdict(player, level, session, ship)) {
				return true;
			}
		}
		// Entre deux coques, celle qui le recoupe peut être la sienne : l'autre lui ferme la sortie.
		Entity pinned = player.getVehicle() != null ? player.getVehicle() : player;
		AABB around = pinned.getBoundingBox().inflate(TOUCH);
		for (ShipEntity ship : ships.intersecting(around)) {
			if (!pins.contains(ship) && !ship.isRemoved() && !ship.isUnreadable()
				&& HullPath.overlaps(ship.getStorage(), ship.getTransform(), around, 0.0) && verdict(player, level, session, ship)) {
				return true;
			}
		}
		return false;
	}

	private static boolean verdict(ServerPlayer player, ServerLevel level, ServerShipAttachments.Session session, ShipEntity ship) {
		long now = level.getGameTime();
		UUID pilot = ship.commander() instanceof Entity commander ? commander.getUUID() : null;
		for (Verdict known : session.crushVerdicts) {
			if (known.ship() == ship.getId() && Objects.equals(known.pilot(), pilot) && now - known.tick() >= 0 && now - known.tick() < VERDICT_TICKS) {
				return known.spares();
			}
		}
		session.crushVerdicts.removeIf(known -> known.ship() == ship.getId() || now - known.tick() < 0 || now - known.tick() >= VERDICT_TICKS);
		session.crushVerdictCount++;
		boolean spares = WeaponRules.sparesPlayer(level, GridDamage.blameOf(level, ship), player);
		session.crushVerdicts.add(new Verdict(ship.getId(), pilot, now, spares));
		return spares;
	}
}
