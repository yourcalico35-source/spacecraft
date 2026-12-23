package com.spacecraft.ship.math;

import com.spacecraft.ship.physics.ShipPhysics;
import java.util.ArrayDeque;
import java.util.Collection;
import java.util.Collections;
import java.util.Iterator;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.joml.Vector3d;
import org.joml.Vector3dc;
import org.jspecify.annotations.Nullable;

/**
 * Tête de lecture des poses d'un vaisseau chez le client : tampon d'instantanés reçus du serveur, lus avec un léger retard
 * ({@value #INTERPOLATION_DELAY_TICKS} ticks) pour toujours interpoler entre deux poses connues, extrapolés à vitesse constante
 * au plus {@value #MAX_EXTRAPOLATION_TICKS} ticks si un paquet manque (puis figés), et tenus à la plus ancienne pose quand la
 * tête est avant elle (premier instantané d'un vaisseau, recalage d'horloge en arrière). Logique pure, partagée par le client
 * ({@code ClientShipState}), par le serveur (reconstruction exacte de la pose qu'annonce un client non attaché,
 * {@code HullGuard} : même extrapolation, {@link #extrapolate}) et par les tests (client honnête simulé).
 *
 * <p>Pose vue (audit du 2026-12-05, 1.H2, septième passage) : à chaque avance, la tête décrit la pose échantillonnée par son tick
 * effectif {@link #viewTick} et sa durée d'extrapolation {@link #viewExtrapolation} : interpolée au tick {@code viewTick}
 * (extrapolation nulle), ou extrapolée de l'instantané du tick {@code viewTick − viewExtrapolation} pendant
 * {@code viewExtrapolation} ticks. Le serveur la recalcule de son historique avec la même formule. {@link #resyncs} compte les
 * recalages d'horloge en arrière (la tête recule de plus de {@value #RESYNC_THRESHOLD} ticks) : annoncé, il permet au serveur
 * d'abaisser le plancher des ticks de ce vaisseau au lieu de juger une pose en avance.
 */
public final class PoseTimeline {
	public static final int INTERPOLATION_DELAY_TICKS = 2;
	public static final int MAX_EXTRAPOLATION_TICKS = 5;
	private static final int MAX_SNAPSHOTS = 64;
	/** Au-delà de cet écart (ticks) entre l'horloge locale et le serveur, on se recale d'un coup. */
	public static final double RESYNC_THRESHOLD = 10.0;

	/** Instantané reçu : tick serveur, pose, vitesses (m/s, rad/s, monde). */
	public record Snapshot(long tick, ShipTransform pose, Vec3 velocity, Vec3 angularVelocity) {
	}

	/** Pose échantillonnée et ses vitesses. */
	public record Sample(ShipTransform pose, Vector3d velocity, Vector3d angularVelocity) {
	}

	private final ArrayDeque<Snapshot> snapshots = new ArrayDeque<>();
	private double playbackTick = Double.NaN;
	private double clockError;
	private double viewTick = Double.NaN;
	private double viewExtrapolation;
	private int resyncs;

	/**
	 * Ajoute un instantané (insertion triée, un instantané du même tick remplace l'ancien) et règle l'horloge de lecture : au
	 * prochain tick, on doit lire « tick reçu − retard ». Vrai pour le premier instantané (tête de lecture posée, pose tenue).
	 */
	public boolean add(Snapshot snapshot) {
		Snapshot last = snapshots.peekLast();
		if (last == null || snapshot.tick > last.tick) {
			snapshots.addLast(snapshot);
		} else {
			ArrayDeque<Snapshot> reordered = new ArrayDeque<>(snapshots.size() + 1);
			boolean inserted = false;
			for (Snapshot existing : snapshots) {
				if (!inserted && snapshot.tick <= existing.tick) {
					reordered.addLast(snapshot);
					inserted = true;
					if (snapshot.tick == existing.tick) {
						continue;
					}
				}
				reordered.addLast(existing);
			}
			snapshots.clear();
			snapshots.addAll(reordered);
		}
		while (snapshots.size() > MAX_SNAPSHOTS) {
			snapshots.removeFirst();
		}
		double target = snapshot.tick - INTERPOLATION_DELAY_TICKS - 1;
		if (Double.isNaN(playbackTick)) {
			playbackTick = target;
			// Premier instantané : pas d'interpolation depuis une pose inconnue, sa pose est tenue.
			viewTick = snapshot.tick;
			viewExtrapolation = 0.0;
			return true;
		}
		if (Math.abs(target - playbackTick) > RESYNC_THRESHOLD) {
			if (target < playbackTick) {
				resyncs++;
			}
			playbackTick = target;
		} else if (snapshot.tick >= snapshots.peekLast().tick) {
			clockError = target - playbackTick;
		}
		return false;
	}

	/**
	 * Avance la tête d'un tick, avec une petite correction progressive de la dérive d'horloge, et échantillonne ; null avant le
	 * premier instantané.
	 */
	public @Nullable Sample advance() {
		if (Double.isNaN(playbackTick) || snapshots.isEmpty()) {
			return null;
		}
		double correction = Math.clamp(clockError * 0.2, -0.1, 0.1);
		playbackTick += 1.0 + correction;
		clockError -= correction;
		Sample sample = sample(playbackTick);
		prune();
		return sample;
	}

	/** Échantillon au tick {@code tick}, et description de la pose vue ({@link #viewTick}, {@link #viewExtrapolation}). */
	private Sample sample(double tick) {
		Snapshot newest = snapshots.peekLast();
		if (tick >= newest.tick) {
			double ahead = Math.min(tick - newest.tick, MAX_EXTRAPOLATION_TICKS);
			viewTick = newest.tick + ahead;
			viewExtrapolation = ahead;
			return new Sample(extrapolate(newest.pose, newest.velocity, newest.angularVelocity, ahead * ShipPhysics.TICK_SECONDS),
				toVector(newest.velocity), toVector(newest.angularVelocity));
		}
		viewExtrapolation = 0.0;
		Snapshot after = null;
		Iterator<Snapshot> descending = snapshots.descendingIterator();
		while (descending.hasNext()) {
			Snapshot before = descending.next();
			if (before.tick <= tick) {
				viewTick = tick;
				double t = (tick - before.tick) / (double) (after.tick - before.tick);
				return new Sample(before.pose.interpolate(after.pose, t), toVector(before.velocity).lerp(toVector(after.velocity), t),
					toVector(before.angularVelocity).lerp(toVector(after.angularVelocity), t));
			}
			after = before;
		}
		// Tête avant le plus ancien instantané : sa pose est tenue.
		Snapshot oldest = snapshots.peekFirst();
		viewTick = oldest.tick;
		return new Sample(oldest.pose, toVector(oldest.velocity), toVector(oldest.angularVelocity));
	}

	/** Garde l'instantané juste avant la tête de lecture et tous les suivants. */
	private void prune() {
		while (snapshots.size() > 2) {
			Iterator<Snapshot> iterator = snapshots.iterator();
			iterator.next();
			if (iterator.next().tick <= playbackTick) {
				snapshots.removeFirst();
			} else {
				break;
			}
		}
	}

	/**
	 * Pose {@code pose} avancée de {@code dt} secondes à vitesse et vitesse angulaire (monde) constantes : la position avance en ligne
	 * droite, l'orientation tourne autour du centre de masse ({@link ShipPhysics#rotate}). La formule d'extrapolation du client,
	 * reprise telle quelle par le serveur pour reconstruire la pose qu'il voyait.
	 */
	public static ShipTransform extrapolate(ShipTransform pose, Vec3 velocity, Vec3 angularVelocity, double dt) {
		return extrapolate(pose, toVector(velocity), toVector(angularVelocity), dt);
	}

	/** Comme {@link #extrapolate(ShipTransform, Vec3, Vec3, double)}, vitesses JOML. */
	public static ShipTransform extrapolate(ShipTransform pose, Vector3dc velocity, Vector3dc angularVelocity, double dt) {
		if (dt <= 0.0) {
			return pose;
		}
		Vector3d position = new Vector3d(pose.position()).fma(dt, velocity);
		Quaterniond rotation = new Quaterniond(pose.rotation());
		ShipPhysics.rotate(rotation, angularVelocity, dt);
		return new ShipTransform(position, rotation, pose.centerOfMass());
	}

	private static Vector3d toVector(Vec3 v) {
		return new Vector3d(v.x, v.y, v.z);
	}

	// --- Lecture et reprise -------------------------------------------------------------------

	/** Tick serveur (fractionnaire) de la tête de lecture, NaN avant le premier instantané. */
	public double playbackTick() {
		return playbackTick;
	}

	public double clockError() {
		return clockError;
	}

	/** Tick effectif de la pose vue au dernier échantillon (voir la classe), NaN avant le premier instantané. */
	public double viewTick() {
		return viewTick;
	}

	/** Durée (ticks) d'extrapolation de la pose vue au dernier échantillon, 0 : interpolée ou tenue. */
	public double viewExtrapolation() {
		return viewExtrapolation;
	}

	/** Recalages d'horloge en arrière depuis la création (voir la classe). */
	public int resyncs() {
		return resyncs;
	}

	/** Instantanés retenus, du plus ancien au plus récent (lecture seule). */
	public Collection<Snapshot> snapshots() {
		return Collections.unmodifiableCollection(snapshots);
	}

	/** Oublie les instantanés (vaisseau retiré du niveau client), la tête de lecture restant où elle est. */
	public void clearSnapshots() {
		snapshots.clear();
	}

	/**
	 * Reprend une file complète (scission, relais de fantôme) : instantanés {@code snapshots} triés, tête et dérive d'horloge. La pose
	 * vue reste celle du dernier échantillon jusqu'à l'avance suivante.
	 */
	public void restore(Collection<Snapshot> restored, double playback, double error) {
		snapshots.clear();
		snapshots.addAll(restored);
		while (snapshots.size() > MAX_SNAPSHOTS) {
			snapshots.removeFirst();
		}
		playbackTick = playback;
		clockError = error;
		if (Double.isNaN(viewTick) && !Double.isNaN(playback)) {
			viewTick = playback;
			viewExtrapolation = 0.0;
		}
	}
}
