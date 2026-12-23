package com.spacecraft.survival.impact;

import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Derniers échantillons de vitesse d'un joueur (blocs/tick, un par position reçue, c'est-à-dire par tick client), dans un
 * repère donné (le monde, ou le repère local d'un vaisseau), le plus récent en dernier. Pur, sans état de jeu.
 *
 * <p>Vitesse d'approche d'une surface ({@link #approach}) : {@code max_j ((v_{n−j} − u)·d − (j − 1)·b)}, j = 1 pour
 * l'échantillon le plus récent, {@code u} la vitesse de la surface, {@code d} la direction de la boîte vers elle et {@code b}
 * le freinage maximal sans contact par tick. Un vrai freinage (jetpack, gravité) ne l'augmente pas : chaque tick plus ancien
 * est diminué de ce que le joueur aurait pu perdre depuis. Un arrêt impossible juste avant le contact (client qui annonce une
 * vitesse nulle au dernier moment) ne cache donc pas l'approche des ticks précédents.
 */
public final class ImpactHistory {
	private final Vec3[] samples;
	/** Indice de la prochaine écriture ; {@code size} échantillons valides avant lui. */
	private int head;
	private int size;

	public ImpactHistory(int capacity) {
		samples = new Vec3[Math.max(1, capacity)];
	}

	public void clear() {
		head = 0;
		size = 0;
	}

	public void push(Vec3 velocity) {
		samples[head] = velocity;
		head = (head + 1) % samples.length;
		size = Math.min(size + 1, samples.length);
	}

	public int size() {
		return size;
	}

	public boolean isEmpty() {
		return size == 0;
	}

	/** Échantillon {@code j} (1 = le plus récent), ou null s'il n'existe pas. */
	public @Nullable Vec3 back(int j) {
		if (j < 1 || j > size) {
			return null;
		}
		return samples[Math.floorMod(head - j, samples.length)];
	}

	public @Nullable Vec3 last() {
		return back(1);
	}

	/** Plus grande vitesse de la fenêtre (blocs/tick), 0 sans échantillon. */
	public double maxSpeed() {
		double best = 0.0;
		for (int j = 1; j <= size; j++) {
			best = Math.max(best, back(j).length());
		}
		return best;
	}

	/**
	 * Vitesse d'approche estimée (blocs/tick, ≥ 0) de la surface dans la direction unitaire {@code direction}, qui se déplace à
	 * {@code surfaceVelocity}, avec un freinage maximal sans contact de {@code braking} par tick.
	 */
	public double approach(Vec3 direction, Vec3 surfaceVelocity, double braking) {
		double best = 0.0;
		for (int j = 1; j <= size; j++) {
			Vec3 v = back(j);
			double toward = (v.x - surfaceVelocity.x) * direction.x + (v.y - surfaceVelocity.y) * direction.y
				+ (v.z - surfaceVelocity.z) * direction.z - (j - 1) * braking;
			if (toward > best) {
				best = toward;
			}
		}
		return best;
	}
}
