package com.spacecraft.combat;

import it.unimi.dsi.fastutil.HashCommon;

/**
 * Usure d'un bloc vanilla (pur, sans registres : JUnit) : fraction de 0 à 1 de sa résistance courante, cumulée par les armes, les
 * flammes et les chocs ({@link VanillaBlockDamage}). Gardée en fraction et non en points : changer le plafond à bord ne fait pas
 * reculer les fissures, et l'usure passe du monde au vaisseau (assemblage) et inversement (désassemblage) sans conversion.
 */
public final class VanillaWear {
	/** Plus grand identifiant de fissure (les foreuses prennent de −1 000 à −999 999, au-dessus). */
	static final int MAX_CRACK_ID = -1_000_001;
	/** Plus petit identifiant de fissure. */
	static final int MIN_CRACK_ID = -2_000_000_000;

	private VanillaWear() {
	}

	/**
	 * Fraction effective d'une usure {@code fraction} reçue au tick {@code lastHit}, au tick {@code now} : inchangée pendant
	 * {@code delayTicks}, puis réparée linéairement, de l'usure complète à zéro en {@code recoveryTicks} ; {@code recoveryTicks} ≤ 0 :
	 * jamais de réparation. Toujours dans [0, 1].
	 */
	public static float effective(float fraction, long lastHit, long now, long delayTicks, long recoveryTicks) {
		if (!(fraction > 0.0F)) {
			return 0.0F;
		}
		float clamped = Math.min(fraction, 1.0F);
		if (recoveryTicks <= 0L) {
			return clamped;
		}
		long idle = now - lastHit - Math.max(0L, delayTicks);
		if (idle <= 0L) {
			return clamped;
		}
		double healed = clamped - (double) idle / recoveryTicks;
		return healed <= 0.0 ? 0.0F : (float) healed;
	}

	/**
	 * Étape de fissure (0 à 9) d'une usure {@code fraction} ; −1 sans usure. Une somme de fractions en flottants qui tombe juste sous
	 * un palier (3 × 0,1 = 0,29999998) compte pour ce palier.
	 */
	public static int stage(float fraction) {
		if (!(fraction > 0.0F)) {
			return -1;
		}
		return Math.clamp((int) (fraction * 10.0F + 1.0e-4F), 0, 9);
	}

	/**
	 * Identifiant de fissure, déterministe, du bloc {@code pos} ({@code BlockPos#asLong}) de {@code owner} (identifiant d'entité du
	 * vaisseau, ou {@code Integer.MIN_VALUE} pour le monde) : dans [{@value #MIN_CRACK_ID} ; {@value #MAX_CRACK_ID}], négatif (jamais
	 * celui d'une entité) et sous ceux des foreuses. Le même bloc garde la même fissure d'un coup à l'autre, sans mémoire ; deux blocs
	 * qui tombent sur le même identifiant ne se gênent qu'à l'affichage.
	 */
	public static int crackId(int owner, long pos) {
		long hash = HashCommon.mix(pos * 0x9E3779B97F4A7C15L + HashCommon.mix((long) owner));
		long span = (long) MAX_CRACK_ID - MIN_CRACK_ID + 1L;
		return (int) (MAX_CRACK_ID - Math.floorMod(hash, span));
	}
}
