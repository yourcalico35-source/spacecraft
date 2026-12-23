package com.spacecraft.ship.attach;

import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.math.ShipTransform;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import org.jspecify.annotations.Nullable;

/**
 * Anticheat de vol vanilla près des vaisseaux (mixin C3b, {@code noBlocksAround}) : y a-t-il des blocs d'un vaisseau autour de
 * cette boîte monde ? Avant l'audit de sécurité du 2026-12-05 (6.B6), toute la boîte englobante d'un vaisseau comptait comme des
 * blocs : un grand vaisseau en L ou en anneau neutralisait l'expulsion pour vol dans tout le vide qu'il enferme. Désormais seuls
 * ses blocs réels comptent, avec la règle vanilla (un bloc autre que l'air, forme de collision ou non).
 *
 * <p>Latence : le client voit un vaisseau en mouvement avec un retard ; un joueur posé sur une coque qui avance (non attaché :
 * vaisseau trop incliné pour l'attache par zone) peut être annoncé à côté de la position serveur de ses blocs. La zone cherchée
 * est donc élargie de la distance parcourue par la coque en ce point pendant ce retard ; au-delà de {@link #MAX_LAG_REACH}
 * (coque rapide), la boîte englobante du vaisseau compte comme avant : aucun joueur honnête n'est expulsé à côté d'une coque
 * qui file, et rien n'est à gagner à flotter dans le sillage d'un vaisseau rapide. Le terme de latence est plafonné
 * ({@link #MAX_LATENCY_TICKS}) : une latence annoncée énorme n'élargit pas la zone indéfiniment.
 *
 * <p>Coût : les paquets de position vanilla ne sont pas limités en nombre, et une recherche lit jusqu'à quelques milliers de cases.
 * La connexion garde donc au plus {@link PerTick#MAX_EVALUATIONS} recherches par tick ({@link PerTick}).
 */
public final class ShipBlocksAround {
	/** Retard d'affichage des vaisseaux chez le client (ticks), interpolation comprise, plus une marge, hors latence réseau. */
	static final int CLIENT_DELAY_TICKS = 6;
	/** Au-delà de cet élargissement (blocs), la boîte englobante du vaisseau compte entière (coque rapide). */
	static final double MAX_LAG_REACH = 4.0;
	/** Plafond (ticks) du terme de latence réseau dans le retard du client (une seconde). */
	static final int MAX_LATENCY_TICKS = 20;

	private ShipBlocksAround() {
	}

	/**
	 * Vrai si un bloc d'un vaisseau de ce niveau est dans {@code box} (monde), élargie du chemin de la coque pendant
	 * {@code lagTicks} ticks. Sans allocation tant que la boîte ne recoupe aucun vaisseau.
	 */
	public static boolean any(Level level, AABB box, int lagTicks) {
		ShipManager ships = ShipManager.get(level);
		if (ships.size() == 0 || !ships.anyIntersecting(box.inflate(MAX_LAG_REACH))) {
			return false;
		}
		for (ShipEntity ship : ships.intersecting(box.inflate(MAX_LAG_REACH))) {
			if (blocksAround(ship, box, lagTicks)) {
				return true;
			}
		}
		return false;
	}

	/** Retard (ticks) avec lequel le client du joueur voit les vaisseaux : interpolation, plus sa latence mesurée (plafonnée). */
	public static int lagTicks(int latencyMillis) {
		return CLIENT_DELAY_TICKS + Math.min(Math.round(Math.max(0, latencyMillis) / 50.0F), MAX_LATENCY_TICKS);
	}

	private static boolean blocksAround(ShipEntity ship, AABB box, int lagTicks) {
		ShipTransform pose = ship.getTransform();
		double reach = AttachFrames.pointVelocityPerTick(ship, pose, box.getCenter()).length() * lagTicks;
		if (reach > MAX_LAG_REACH || ship.isUnreadable()) {
			// Coque rapide, ou blocs illisibles : la boîte englobante, comme avant l'audit.
			return ship.getWorldBounds().intersects(box);
		}
		AABB area = box.inflate(reach);
		return ship.getWorldBounds().intersects(area) && ShipLocalCollider.hasBlockIn(ship.getStorage(), pose.toLocalAabb(area));
	}

	/**
	 * Recherches d'une connexion pour un tick serveur : la même boîte reprend le résultat déjà calculé ; au-delà de
	 * {@link #MAX_EVALUATIONS} boîtes différentes dans le tick, les vaisseaux ne comptent plus (seule la réponse vanilla reste),
	 * ce qui ne peut que rapprocher l'expulsion pour vol de celui qui inonde le serveur de paquets. Un client honnête envoie un
	 * paquet de position par tick, quelques-uns quand le réseau les a retenus.
	 */
	public static final class PerTick {
		/** Recherches au plus par tick serveur et par connexion. */
		public static final int MAX_EVALUATIONS = 4;
		private long tick = Long.MIN_VALUE;
		private int evaluations;
		private @Nullable AABB box;
		private boolean result;

		/** Comme {@link ShipBlocksAround#any}, au tick serveur {@code tick}. */
		public boolean any(Level level, AABB box, int lagTicks, long tick) {
			if (tick != this.tick) {
				this.tick = tick;
				this.evaluations = 0;
				this.box = null;
			}
			if (box.equals(this.box)) {
				return result;
			}
			if (evaluations >= MAX_EVALUATIONS) {
				return false;
			}
			evaluations++;
			this.box = box;
			this.result = ShipBlocksAround.any(level, box, lagTicks);
			return result;
		}
	}
}
