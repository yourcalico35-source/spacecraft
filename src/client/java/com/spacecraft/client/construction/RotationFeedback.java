package com.spacecraft.client.construction;

import net.minecraft.core.Direction;
import net.minecraft.util.Util;
import org.joml.Quaternionf;
import org.jspecify.annotations.Nullable;

/**
 * Retours visuels des touches de rotation (ARMOR_SHAPES_DESIGN, « Rotation à la Space Engineers ») : l'aperçu tourne en douceur vers
 * sa nouvelle orientation au lieu de sauter, l'axe utilisé s'illumine un instant dans le repère, et une rotation impossible fait
 * trembler l'aperçu autour de l'axe demandé pendant que son cercle clignote. Horloge réelle (indépendante des ticks), état du seul
 * aperçu du joueur local.
 *
 * <p>Décalage d'animation : l'aperçu dessine le nouvel état précédé d'une rotation (repère de la grille, autour du centre du bloc) qui
 * ramène à l'état affiché avant l'appui, puis la réduit à rien. Un nouvel appui pendant l'animation part de l'orientation affichée
 * à cet instant : deux appuis rapides s'enchaînent sans à-coup.
 */
final class RotationFeedback {
	/** Durée du quart de tour animé. */
	static final long TURN_NANOS = 140_000_000L;
	/** Durée du tremblement d'une rotation impossible. */
	static final long DENY_NANOS = 360_000_000L;
	/** Amplitude du tremblement (radians, ≈ 9°). */
	private static final float DENY_AMPLITUDE = 0.16F;
	/** Au-delà de cet angle (≈ 170°), le décalage repart d'un seul quart de tour : le chemin le plus court resterait ambigu. */
	private static final float MAX_OFFSET = 0.95F * (float) Math.PI;

	private static final Quaternionf START = new Quaternionf();
	private static long turnStart = Long.MIN_VALUE;
	private static @Nullable Direction deniedAxis;
	private static long denyStart = Long.MIN_VALUE;
	/** Avancement imposé (tests client : capture au milieu d'une animation), null en jeu. */
	private static @Nullable Float frozen;

	private RotationFeedback() {
	}

	/** Un quart de tour vient d'être demandé autour de l'axe orienté {@code turnAxis} (repère de la grille). */
	static void turn(Direction turnAxis) {
		long now = Util.getNanos();
		Quaternionf shown = offset(now, new Quaternionf());
		Quaternionf back = new Quaternionf().rotationAxis((float) (-Math.PI / 2.0), turnAxis.getStepX(), turnAxis.getStepY(), turnAxis.getStepZ());
		// Nouvel état = Q·ancien : décalage·Q·ancien doit rester l'affiché (décalage courant·ancien), donc décalage = courant·Q⁻¹.
		START.set(shown).mul(back);
		if (angle(START) > MAX_OFFSET) {
			START.set(back);
		}
		turnStart = now;
		deniedAxis = null;
	}

	/** Rotation refusée autour de {@code turnAxis} (face inchangée ou interdite) : tremblement. */
	static void deny(Direction turnAxis) {
		deniedAxis = turnAxis;
		denyStart = Util.getNanos();
	}

	/** Oublie tout (retour en automatique, changement de bloc) : l'aperçu se dessine tel quel. */
	static void reset() {
		turnStart = Long.MIN_VALUE;
		denyStart = Long.MIN_VALUE;
		deniedAxis = null;
	}

	/** Fige les animations à l'avancement donné (0 à 1), ou les rend à l'horloge ({@code null}). Réservé aux tests. */
	static void freeze(@Nullable Float progress) {
		frozen = progress;
	}

	/** Décalage à appliquer à l'aperçu à l'instant {@code now} ({@code dest}, identité hors animation). */
	static Quaternionf offset(long now, Quaternionf dest) {
		dest.identity();
		float t = progress(now, turnStart, TURN_NANOS);
		if (t < 1.0F) {
			float eased = 1.0F - (1.0F - t) * (1.0F - t) * (1.0F - t);
			START.slerp(new Quaternionf(), eased, dest);
		}
		float d = progress(now, denyStart, DENY_NANOS);
		if (d < 1.0F && deniedAxis != null) {
			float wobble = DENY_AMPLITUDE * (float) Math.sin(d * 4.0 * Math.PI) * (1.0F - d);
			dest.mul(new Quaternionf().rotationAxis(wobble, deniedAxis.getStepX(), deniedAxis.getStepY(), deniedAxis.getStepZ()));
		}
		return dest;
	}

	private static float progress(long now, long start, long duration) {
		if (start == Long.MIN_VALUE) {
			return 1.0F;
		}
		if (frozen != null) {
			return frozen;
		}
		return Math.clamp((float) (now - start) / duration, 0.0F, 1.0F);
	}

	/** Angle d'une rotation unitaire, dans [0, π]. */
	private static float angle(Quaternionf q) {
		return 2.0F * (float) Math.acos(Math.min(1.0F, Math.abs(q.w)));
	}
}
