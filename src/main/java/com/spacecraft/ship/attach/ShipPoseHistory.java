package com.spacecraft.ship.attach;

import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.math.ShipTransform;
import com.spacecraft.ship.physics.ShipPhysics;
import java.util.Arrays;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3d;
import org.joml.Vector3dc;
import org.jspecify.annotations.Nullable;

/**
 * Historique des poses d'un vaisseau (serveur), daté par le temps de jeu : un anneau de
 * {@link AttachSettings#poseHistoryTicks} entrées, une par tick. Il sert à valider et à convertir ce qu'un client
 * annonce dans le repère du vaisseau à la pose qu'il voyait (son {@code poseTick}, en retard sur le serveur) :
 * revendication d'attache, point de détachement et élan.
 *
 * <p>{@link #at(double)} interpole entre deux entrées encadrantes (position linéaire, orientation sphérique, comme le
 * client) et borne aux extrémités. Les entrées sont immuables ; l'anneau n'est utilisé que sur le thread serveur.
 */
public final class ShipPoseHistory {
	/** Pose et vitesses (m/s, rad/s, repère monde) d'un tick. */
	public record Entry(long tick, ShipTransform pose, Vector3dc velocity, Vector3dc angularVelocity) {
	}

	private final Entry[] entries;
	/** Indice de la prochaine écriture ; {@code size} entrées valides avant lui. */
	private int head;
	private int size;
	/** Une entrée a été écrasée (anneau plein) depuis le dernier vidage : le vaisseau était là avant {@link #oldest()}. */
	private boolean truncated;
	/**
	 * Boîtes balayées du garde des coques ({@link HullGuard}), partagées par les joueurs proches dans le tick : jusqu'à
	 * {@link #SWEPT_CACHE} retards (ticks entiers) à la fois, chacune valable pour le tick {@code sweptTicks[i]}, le retard
	 * {@code sweptLags[i]} et les bornes monde {@code sweptBounds[i]} (même objet), remplacées tour à tour ; effacées à chaque
	 * entrée. Des joueurs de latences différentes ne se les volent plus.
	 */
	static final int SWEPT_CACHE = 4;
	final long[] sweptTicks = {Long.MIN_VALUE, Long.MIN_VALUE, Long.MIN_VALUE, Long.MIN_VALUE};
	final int[] sweptLags = new int[SWEPT_CACHE];
	final @Nullable AABB[] sweptBounds = new AABB[SWEPT_CACHE];
	final @Nullable AABB[] swept = new AABB[SWEPT_CACHE];
	int sweptNext;
	/**
	 * Bornes monde et rayon englobant du vaisseau pour les candidats du garde des coques ({@link HullGuard}, coût,
	 * docs/P3_DESIGN.md §20.2) : lus une fois par tick au lieu d'une fois par jugement d'un joueur proche. Valables au tick
	 * {@code factsTick} tant que le compteur de changements de {@code factsManager} vaut {@code factsChanges} : une pose, une case
	 * ou une roue qui change l'avance ({@code ShipEntity#invalidatePose}, {@code ShipManager#markMoved}). Périmés à chaque entrée
	 * ({@code factsTick} remis à zéro).
	 */
	long factsTick = Long.MIN_VALUE;
	long factsChanges;
	@Nullable ShipManager factsManager;
	@Nullable AABB factsBounds;
	double factsRadius;

	public ShipPoseHistory() {
		this(AttachSettings.poseHistoryTicks);
	}

	public ShipPoseHistory(int capacity) {
		entries = new Entry[Math.max(2, capacity)];
	}

	/**
	 * Enregistre la pose du tick (après la physique). Un tick déjà enregistré est remplacé ; un tick antérieur au
	 * dernier (horloge revenue en arrière, rechargement) vide l'historique.
	 */
	public void record(long tick, ShipTransform pose, Vector3dc velocity, Vector3dc angularVelocity) {
		Entry entry = new Entry(tick, pose, new Vector3d(velocity), new Vector3d(angularVelocity));
		Arrays.fill(sweptTicks, Long.MIN_VALUE);
		factsTick = Long.MIN_VALUE;
		Entry last = newest();
		if (last != null) {
			if (tick == last.tick) {
				entries[index(size - 1)] = entry;
				return;
			}
			if (tick < last.tick) {
				clear();
			}
		}
		if (size == entries.length) {
			truncated = true;
		}
		entries[head] = entry;
		head = (head + 1) % entries.length;
		size = Math.min(size + 1, entries.length);
	}

	public void clear() {
		Arrays.fill(sweptTicks, Long.MIN_VALUE);
		factsTick = Long.MIN_VALUE;
		Arrays.fill(entries, null);
		head = 0;
		size = 0;
		truncated = false;
	}

	public int size() {
		return size;
	}

	/**
	 * Des entrées plus anciennes que {@link #oldest()} ont été écrasées depuis le dernier vidage : le vaisseau existait avant (faux :
	 * l'historique commence à son apparition, à son chargement ou au dernier retour en arrière de l'horloge).
	 */
	public boolean truncated() {
		return truncated;
	}

	/** Entrée enregistrée exactement au tick {@code tick}, ou null (sans interpolation ni bornage). */
	public @Nullable Entry entry(long tick) {
		for (int i = size - 1; i >= 0; i--) {
			Entry entry = entries[index(i)];
			if (entry.tick == tick) {
				return entry;
			}
			if (entry.tick < tick) {
				return null;
			}
		}
		return null;
	}

	public @Nullable Entry newest() {
		return size == 0 ? null : entries[index(size - 1)];
	}

	public @Nullable Entry oldest() {
		return size == 0 ? null : entries[index(0)];
	}

	/** Pose au tick (fractionnaire) demandé, interpolée et bornée à l'historique ; null si l'historique est vide. */
	public @Nullable ShipTransform at(double tick) {
		Entry[] pair = bracket(tick);
		if (pair == null) {
			return null;
		}
		if (pair[0] == pair[1]) {
			return pair[0].pose;
		}
		double t = (tick - pair[0].tick) / (double) (pair[1].tick - pair[0].tick);
		return pair[0].pose.interpolate(pair[1].pose, t);
	}

	/**
	 * Vitesse (m/s, monde) du point monde {@code point} du vaisseau au tick demandé : {@code v + ω × (p − x)}, avec la
	 * pose et les vitesses interpolées. Vecteur nul si l'historique est vide.
	 */
	public Vector3d pointVelocity(double tick, Vector3dc point, Vector3d dest) {
		Entry[] pair = bracket(tick);
		if (pair == null) {
			return dest.zero();
		}
		double t = pair[0] == pair[1] ? 0.0 : (tick - pair[0].tick) / (double) (pair[1].tick - pair[0].tick);
		ShipTransform pose = pair[0] == pair[1] ? pair[0].pose : pair[0].pose.interpolate(pair[1].pose, t);
		Vector3d v = new Vector3d(pair[0].velocity).lerp(pair[1].velocity, t);
		Vector3d w = new Vector3d(pair[0].angularVelocity).lerp(pair[1].angularVelocity, t);
		return pointVelocity(pose, v, w, point, dest);
	}

	/** Vitesse du point monde {@code point} au tick demandé, en blocs par tick (vitesse d'un joueur). */
	public Vec3 pointVelocityPerTick(double tick, Vec3 point) {
		Vector3d v = pointVelocity(tick, new Vector3d(point.x, point.y, point.z), new Vector3d());
		return new Vec3(v.x, v.y, v.z).scale(ShipPhysics.TICK_SECONDS);
	}

	/** {@code v + ω × (p − x)} pour une pose et des vitesses données (m/s, rad/s, monde). */
	public static Vector3d pointVelocity(ShipTransform pose, Vector3dc velocity, Vector3dc angularVelocity, Vector3dc point, Vector3d dest) {
		Vector3d r = new Vector3d(point).sub(pose.position());
		return new Vector3d(angularVelocity).cross(r, dest).add(velocity);
	}

	/** Entrées encadrant le tick (identiques s'il est hors de l'historique ou tombe sur une entrée), ou null. */
	private Entry @Nullable [] bracket(double tick) {
		if (size == 0 || !Double.isFinite(tick)) {
			Entry last = newest();
			return last == null ? null : new Entry[] {last, last};
		}
		Entry first = oldest();
		Entry last = newest();
		if (tick <= first.tick) {
			return new Entry[] {first, first};
		}
		if (tick >= last.tick) {
			return new Entry[] {last, last};
		}
		// Les ticks sont croissants : recherche dichotomique dans l'anneau.
		int low = 0;
		int high = size - 1;
		while (high - low > 1) {
			int mid = (low + high) >>> 1;
			if (entries[index(mid)].tick <= tick) {
				low = mid;
			} else {
				high = mid;
			}
		}
		return new Entry[] {entries[index(low)], entries[index(high)]};
	}

	private int index(int i) {
		return Math.floorMod(head - size + i, entries.length);
	}
}
