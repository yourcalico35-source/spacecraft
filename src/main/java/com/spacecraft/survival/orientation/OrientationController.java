package com.spacecraft.survival.orientation;

import com.spacecraft.survival.SuitSettings;
import org.joml.Quaterniond;
import org.joml.Quaterniondc;
import org.joml.Vector3d;

/**
 * Machine d'états de l'orientation libre (P6, point 7), pure : orientation {@code q} (dans le repère courant, monde ou
 * vaisseau), mode, part de tête {@code h} et lacet précédent (pôle). Le client l'enveloppe ({@code FreeOrientation}) ;
 * les tests JUnit la pilotent sans Minecraft.
 * <ul>
 *   <li>{@link Mode#VANILLA} : rien n'est intégré, {@code q} suit le regard vanilla ({@link #reseed}), roulis nul, h = 1 ;</li>
 *   <li>{@link Mode#FREE} : souris ({@link #turn}) et roulis ({@link #frame}) dans le repère du corps, sans butée ; h
 *       descend vers 0 (corps entier) en {@link SuitSettings#headShareRampTicks} ticks ;</li>
 *   <li>{@link Mode#RIGHTING} : le roulis est retiré en gardant l'avant (approche exponentielle de constante
 *       {@link SuitSettings#rightingTimeConstantTicks}), h remonte vers 1 ; la souris agit encore dans le repère du corps.
 *       Fin quand le roulis passe sous {@value #RIGHTED_ROLL_DEGREES}° avec h = 1, ou au bout de
 *       {@link SuitSettings#rightingMaxTicks} ticks (calé : roulis retiré d'un coup).</li>
 * </ul>
 * Transitions au tick ({@link #tick}) : VANILLA ou RIGHTING → FREE si le vol libre est voulu ; FREE → RIGHTING sinon ;
 * sortie immédiate (VANILLA, roulis retiré, avant gardé) si demandée. Intégration à l'image ({@link #frame}), avec la durée
 * écoulée en ticks.
 *
 * <p>Corps en partie debout (h > 0 : rampe d'entrée et redressement) : le lacet du corps se lit sur l'avant, indéfini au
 * pôle, et basculerait de 180° si le regard le traversait. Le tangage est alors tenu sous
 * {@value #PARTIAL_BODY_PITCH_LIMIT}° : la souris y agit comme vanilla et ne fait pas franchir le pôle ({@link #turn}), un
 * regard déjà au-delà (entrée en regardant à la verticale) y est ramené en douceur (même constante de temps que le
 * redressement) ou dès le premier mouvement de souris, et la cible du redressement est prise à ce tangage au plus. Le corps
 * entier (h = 0) n'a aucune butée.
 */
public final class OrientationController {
	public enum Mode {
		VANILLA,
		FREE,
		RIGHTING
	}

	/** Roulis résiduel (degrés) sous lequel le redressement est terminé. */
	public static final double RIGHTED_ROLL_DEGREES = 0.5;
	/** Durée maximale (ticks) intégrée en une image : au-delà (gel, image très longue), on la borne. */
	public static final double MAX_FRAME_TICKS = 2.0;
	private static final Quaterniondc IDENTITY = new Quaterniond();
	/** Tangage maximal (degrés) quand le corps est en partie debout (rampe, redressement). */
	public static final double PARTIAL_BODY_PITCH_LIMIT = 89.0;

	private final Quaterniond orientation = new Quaterniond();
	private final Quaterniond scratch = new Quaterniond();
	/**
	 * Correction du corps rendu après un changement de repère, à gauche du corps calculé ({@link #modelBody}) : le haut
	 * auquel se rapporte un corps en partie debout change avec le repère ; la correction garde le corps rendu continu, puis
	 * s'efface (même constante de temps que le redressement). Identité le reste du temps.
	 */
	private final Quaterniond bodyCorrection = new Quaterniond();
	private Mode mode = Mode.VANILLA;
	private double headShare = 1.0;
	private double previousYaw;
	private int rightingTicks;

	public Mode mode() {
		return mode;
	}

	/** Orientation libre ou redressement en cours : la caméra et le modèle suivent {@code q}. */
	public boolean isActive() {
		return mode != Mode.VANILLA;
	}

	public boolean isFree() {
		return mode == Mode.FREE;
	}

	/** Part de tête {@code h} ∈ [0, 1] (0 : le corps entier suit le regard ; 1 : corps debout). */
	public double headShare() {
		return headShare;
	}

	/** Orientation courante (lecture seule ; copier pour la garder). */
	public Quaterniondc orientation() {
		return orientation;
	}

	public double previousYaw() {
		return previousYaw;
	}

	/**
	 * Transitions d'un tick.
	 *
	 * @param wantsFree     conditions du vol libre réunies (avec hystérésis, {@link FreeFlightRules#nextFree})
	 * @param immediateExit retour vanilla sans redressement (mort, assis, endormi, spectateur, changement de repère imposé)
	 */
	public void tick(boolean wantsFree, boolean immediateExit) {
		if (immediateExit) {
			if (mode != Mode.VANILLA) {
				exitToVanilla();
			}
			return;
		}
		switch (mode) {
			case VANILLA -> {
				if (wantsFree) {
					mode = Mode.FREE;
				}
			}
			case FREE -> {
				if (!wantsFree) {
					mode = Mode.RIGHTING;
					rightingTicks = 0;
				}
			}
			case RIGHTING -> {
				if (wantsFree) {
					// Reprise sans saut : q continue d'où il est, h redescend au même rythme.
					mode = Mode.FREE;
				} else if (++rightingTicks >= SuitSettings.rightingMaxTicks
					|| headShare >= 1.0 && Math.abs(deriveAngles().roll()) < RIGHTED_ROLL_DEGREES) {
					exitToVanilla();
				}
			}
		}
	}

	/**
	 * Intégration d'une image.
	 *
	 * @param dtTicks   durée écoulée depuis l'image précédente, en ticks (bornée à [0, {@value #MAX_FRAME_TICKS}])
	 * @param rollInput +1 roulis à gauche, −1 à droite, 0 aucun (sans effet hors {@link Mode#FREE})
	 */
	public void frame(double dtTicks, int rollInput) {
		double dt = Math.clamp(dtTicks, 0.0, MAX_FRAME_TICKS);
		if (dt <= 0.0) {
			return;
		}
		double ramp = dt / Math.max(SuitSettings.headShareRampTicks, 1.0E-6);
		double fraction = 1.0 - Math.exp(-dt / Math.max(SuitSettings.rightingTimeConstantTicks, 1.0E-6));
		if (BodyOrientation.angle(bodyCorrection, IDENTITY) > 1.0E-3) {
			BodyOrientation.approach(bodyCorrection, IDENTITY, fraction);
		} else {
			bodyCorrection.identity();
		}
		switch (mode) {
			case FREE -> {
				if (rollInput != 0) {
					BodyOrientation.roll(orientation, Integer.signum(rollInput) * SuitSettings.rollDegreesPerTick * dt);
				}
				if (headShare > 0.0) {
					// Rampe d'entrée : un regard au-delà de la limite (vertical) en est écarté en douceur.
					BodyOrientation.limitPitch(orientation, previousYaw, PARTIAL_BODY_PITCH_LIMIT, scratch);
					BodyOrientation.approach(orientation, scratch, fraction);
				}
				headShare = headShare - ramp < 1.0E-9 ? 0.0 : headShare - ramp;
			}
			case RIGHTING -> {
				BodyOrientation.upright(orientation, previousYaw, scratch);
				BodyOrientation.limitPitch(scratch, previousYaw, PARTIAL_BODY_PITCH_LIMIT, scratch);
				BodyOrientation.approach(orientation, scratch, fraction);
				headShare = headShare + ramp > 1.0 - 1.0E-9 ? 1.0 : headShare + ramp;
			}
			case VANILLA -> {
			}
		}
	}

	/** Corps en partie debout : le regard ne doit ni atteindre ni franchir le pôle. */
	public boolean partialBody() {
		return mode == Mode.RIGHTING || mode == Mode.FREE && headShare > 0.0;
	}

	/**
	 * Souris ; faux (rien fait) en mode vanilla, où la souris reste vanilla. Corps entier : lacet et tangage dans le repère
	 * du corps, sans butée. Corps en partie debout ({@link #partialBody}) : le lacet du corps se lit sur le cap du regard,
	 * mal conditionné près du pôle ; la souris y agit donc comme {@code Entity#turn} sur les angles du regard : lacet
	 * + 0,15·dx, tangage + 0,15·dy borné à ±{@value #PARTIAL_BODY_PITCH_LIMIT}° (un regard au-delà y est ramené), roulis
	 * gardé. Le pôle n'est ni atteint ni franchi, le cap varie comme la souris.
	 */
	public boolean turn(double xo, double yo) {
		if (mode == Mode.VANILLA) {
			return false;
		}
		if (!partialBody()) {
			BodyOrientation.turn(orientation, xo, yo);
			return true;
		}
		BodyOrientation.Angles angles = BodyOrientation.decompose(orientation, previousYaw);
		double yaw = angles.yaw() + xo * BodyOrientation.MOUSE_DEGREES;
		double pitch = Math.clamp(angles.pitch() + yo * BodyOrientation.MOUSE_DEGREES, -PARTIAL_BODY_PITCH_LIMIT, PARTIAL_BODY_PITCH_LIMIT);
		BodyOrientation.fromLook(yaw, pitch, angles.roll(), orientation);
		previousYaw = yaw;
		return true;
	}

	/** Regard imposé de l'extérieur (téléportation, visée de test) : nouvel avant, roulis gardé. */
	public void reseed(double yaw, double pitch) {
		double roll = mode == Mode.VANILLA ? 0.0 : BodyOrientation.decompose(orientation, previousYaw).roll();
		BodyOrientation.fromLook(yaw, pitch, roll, orientation);
		previousYaw = yaw;
	}

	/** Orientation imposée (regard et roulis, degrés), par exemple à une attache imposée par le serveur. */
	public void orient(double yaw, double pitch, double roll) {
		BodyOrientation.fromLook(yaw, pitch, roll, orientation);
		previousYaw = yaw;
		bodyCorrection.identity();
	}

	/**
	 * Changement de repère : {@code q ← r·q} (attache : {@code r = R⁻¹} ; détachement : {@code r = R}). Le lacet précédent
	 * (pôle) est ré-exprimé dans le nouveau repère ; le corps rendu reste continu ({@link #bodyCorrection}).
	 */
	public void reframe(Quaterniondc r) {
		Quaterniond before = modelBody(new Quaterniond());
		orientation.premul(r).normalize();
		double yaw = Math.toRadians(previousYaw);
		Vector3d heading = r.transform(new Vector3d(-Math.sin(yaw), 0.0, Math.cos(yaw)));
		if (heading.x * heading.x + heading.z * heading.z > 1.0E-6) {
			previousYaw = Math.toDegrees(Math.atan2(-heading.x, heading.z));
		}
		previousYaw = BodyOrientation.decompose(orientation, previousYaw).yaw();
		Quaterniond raw = BodyOrientation.modelBody(orientation, previousYaw, headShare, new Quaterniond());
		bodyCorrection.set(r).mul(before).mul(raw.conjugate()).normalize();
	}

	/** Lacet, tangage et roulis courants ; le lacet est retenu pour le pôle suivant. */
	public BodyOrientation.Angles deriveAngles() {
		BodyOrientation.Angles angles = BodyOrientation.decompose(orientation, previousYaw);
		previousYaw = angles.yaw();
		return angles;
	}

	/** Orientation du corps (modèle) pour la part de tête courante, correction de changement de repère comprise. */
	public Quaterniond modelBody(Quaterniond dest) {
		BodyOrientation.modelBody(orientation, previousYaw, headShare, dest);
		return dest.premul(bodyCorrection).normalize();
	}

	/** Tangage de la tête par rapport au corps (degrés). */
	public double headPitch() {
		return BodyOrientation.headPitch(orientation, previousYaw, headShare);
	}

	/** Retour au mode vanilla, regard {@code (yaw, pitch)} sans roulis. */
	public void reset(double yaw, double pitch) {
		mode = Mode.VANILLA;
		headShare = 1.0;
		rightingTicks = 0;
		BodyOrientation.fromLook(yaw, pitch, 0.0, orientation);
		previousYaw = yaw;
		bodyCorrection.identity();
	}

	/** Sortie vers vanilla : roulis retiré d'un coup, avant gardé, corps debout. */
	private void exitToVanilla() {
		BodyOrientation.upright(orientation, previousYaw, scratch);
		orientation.set(scratch);
		bodyCorrection.identity();
		mode = Mode.VANILLA;
		headShare = 1.0;
		rightingTicks = 0;
	}
}
