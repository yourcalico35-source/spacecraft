package com.spacecraft.ship.attach;

import com.spacecraft.ship.storage.ShipBlockStorage;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Validation serveur de ce qu'annonce un client attaché (pur). Calquée sur l'anticheat vanilla de
 * {@code handleMovePlayer} : pas maximal, puis rejeu des collisions (celles du vaisseau et des blocs du monde, dans son
 * repère local, comme le client) ; un écart de plus de 0,25 bloc depuis une position libre est refusé, et, quand le serveur
 * contrôle les déplacements, tout nouveau contact aussi ({@code isEntityCollidingWithAnythingNew}). Le vol sans appui est jugé
 * à part ({@code ServerShipAttachments}), en fin de tick.
 */
public final class ShipMoveValidator {
	private ShipMoveValidator() {
	}

	public enum Verdict {
		OK,
		/** Refusé : le serveur renvoie la position acceptée. */
		CORRECT
	}

	/**
	 * Revendication d'attache (ou de transfert) : boîte locale libre, dans les limites élargies d'un bloc avec un appui à
	 * moins de 3 blocs (sauf vol créatif), et œil annoncé — transformé par la pose que voyait le client — proche de l'œil
	 * connu du serveur (continuité), avec une marge de deux ticks de vitesse du vaisseau en ce point.
	 *
	 * @param localBounds        limites des blocs du vaisseau (repère local, bornes réelles)
	 * @param claimedEyeWorld    œil annoncé, transformé par la pose historique du {@code poseTick} annoncé
	 * @param pointSpeedPerTick  vitesse du vaisseau au point d'attache (blocs/tick)
	 */
	public static boolean claim(ShipBlockStorage storage, AABB localBounds, AABB box, Vec3 claimedEyeWorld, Vec3 serverEyeWorld,
		double pointSpeedPerTick, boolean flying) {
		if (!box.intersects(localBounds.inflate(flying ? AttachSettings.flightClaimMargin : 1.0)) || !ShipLocalCollider.isFree(storage, box)) {
			return false;
		}
		if (!flying && ShipLocalCollider.supportDistance(storage, box, 3.0) >= 3.0) {
			return false;
		}
		double tolerance = AttachSettings.attachContinuity + 2.0 * pointSpeedPerTick;
		return claimedEyeWorld.distanceToSqr(serverEyeWorld) <= tolerance * tolerance;
	}

	/**
	 * Un pas annoncé de {@code from} à {@code to} peut-il suivre un report du mouvement du vaisseau ({@link TerrainBody#carry}) ? Plus loin
	 * que ce report et le plus long des pas réunis, il sera refusé de toute façon : le report n'est pas calculé.
	 */
	public static boolean inReach(Vec3 from, Vec3 to) {
		double max = AttachSettings.terrainCarryLimit + AttachSettings.terrainPush + 5.0 * AttachSettings.maxStepPerTick;
		return from.distanceToSqr(to) <= max * max;
	}

	/** Pas local contre les seuls blocs du vaisseau (voir l'autre surcharge). */
	public static Verdict move(ShipBlockStorage storage, AABB oldBox, Vec3 oldFeet, Vec3 newFeet, boolean onGround, float maxUpStep, int ticks,
		boolean checkSpeed, boolean checkCollision) {
		return move(storage, null, oldBox, oldFeet, newFeet, onGround, maxUpStep, ticks, checkSpeed, checkCollision);
	}

	/** Pas local, boîte de départ jugée à la pose du pas, boîte entière pour les contacts (voir la dernière surcharge). */
	public static Verdict move(ShipBlockStorage storage, ShipLocalCollider.@Nullable ExtraShapes world, AABB oldBox, Vec3 oldFeet, Vec3 newFeet,
		boolean onGround, float maxUpStep, int ticks, boolean checkSpeed, boolean checkCollision) {
		return move(storage, world, world, oldBox, oldBox.getYsize(), oldFeet, newFeet, onGround, maxUpStep, ticks, checkSpeed, checkCollision);
	}

	/**
	 * Pas local d'un joueur attaché, de {@code oldFeet} à {@code newFeet}, pour {@code ticks} ticks client.
	 *
	 * <p>Collisions quand le serveur contrôle les déplacements (audit du 2026-12-05, 1.H2), comme {@code handleMovePlayer} vanilla :
	 * depuis une boîte de départ libre, le pas annoncé doit suivre le rejeu ; libre ou non, la boîte d'arrivée ne touche rien que
	 * celle de départ ne touchait déjà. La boîte de départ est jugée à la pose où elle a été acceptée ({@code startWorld}), pas à
	 * celle que choisit le client : il ne coupe pas le rejeu en annonçant une pose où un bloc du monde le recoupe. Tous ces tests
	 * ont le jeu {@link AttachSettings#contactSlack} (rejeu compris : enfoncé de moins que ce jeu, le joueur est arrêté au bloc).
	 * Sans contrôle des déplacements (solo), comme avant l'audit : rejeu depuis une boîte libre à la pose du pas, rien depuis une
	 * boîte enfoncée.
	 *
	 * @param world          blocs du monde autour du corps, à la pose que voyait le client ({@link ShipWorldShapes}), ou null
	 * @param startWorld     les mêmes, à la pose du dernier pas accepté, ou null
	 * @param contactHeight  hauteur de la boîte pour le test de nouveau contact (accroupi annoncé par le client : sa pose précède
	 *                       d'un tick celle que connaît le serveur)
	 * @param checkSpeed     pas maximal et règles de collision de l'audit (désactivés pour le propriétaire d'une partie solo et par
	 *                       la règle de jeu)
	 * @param checkCollision rejeu des collisions (désactivé en créatif et en spectateur, comme vanilla)
	 */
	public static Verdict move(ShipBlockStorage storage, ShipLocalCollider.@Nullable ExtraShapes world,
		ShipLocalCollider.@Nullable ExtraShapes startWorld, AABB oldBox, double contactHeight, Vec3 oldFeet, Vec3 newFeet, boolean onGround,
		float maxUpStep, int ticks, boolean checkSpeed, boolean checkCollision) {
		Vec3 delta = newFeet.subtract(oldFeet);
		if (checkSpeed) {
			double max = AttachSettings.maxStepPerTick * Math.max(1, ticks);
			if (delta.lengthSqr() > max * max) {
				return Verdict.CORRECT;
			}
		}
		if (!checkCollision || delta.lengthSqr() == 0.0) {
			return Verdict.OK;
		}
		if (!checkSpeed) {
			Vec3 resolved = ShipLocalCollider.collide(storage, world, oldBox, delta, maxUpStep, onGround).movement();
			return resolved.distanceToSqr(delta) > AttachSettings.moveErrorSq && ShipLocalCollider.isFree(storage, world, oldBox) ? Verdict.CORRECT
				: Verdict.OK;
		}
		double slack = AttachSettings.contactSlack;
		AABB inner = oldBox.deflate(slack);
		if (ShipLocalCollider.isFree(storage, startWorld, inner)) {
			Vec3 resolved = ShipLocalCollider.collide(storage, world, inner, delta, maxUpStep, onGround).movement();
			if (resolved.distanceToSqr(delta) > AttachSettings.moveErrorSq) {
				return Verdict.CORRECT;
			}
		}
		double top = Math.max(inner.minY, Math.min(inner.maxY, oldBox.minY + contactHeight - slack));
		AABB contact = new AABB(inner.minX, inner.minY, inner.minZ, inner.maxX, top, inner.maxZ);
		return ShipLocalCollider.touchesNew(storage, world, contact, contact.move(delta)) ? Verdict.CORRECT : Verdict.OK;
	}
}
