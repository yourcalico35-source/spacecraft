package com.spacecraft.ship.joint;

/**
 * Commande d'une articulation pour un tick (P9_DESIGN §5.5, étapes 1 à 4), logique pure (JUnit {@code JointDriveTest}) :
 * consigne de vitesse (vitesse commandée, ou poursuite d'une cible), accélération bornée par le couple ou la force,
 * calage statique (un mouvement qui lève une charge trop lourde est refusé ; le maintien est toujours assuré), puis
 * limites. L'obstruction (étape 5) est appliquée ensuite par le balayage, qui peut raccourcir le pas.
 */
public final class JointDrive {
	/** Écart (radians ou blocs) sous lequel une cible est considérée atteinte. */
	public static final double TARGET_EPSILON = 1.0e-9;

	private JointDrive() {
	}

	/** Angle ramené dans ]−π, π]. */
	public static double wrapAngle(double angle) {
		double wrapped = angle - 2.0 * Math.PI * Math.floor((angle + Math.PI) / (2.0 * Math.PI));
		return wrapped <= -Math.PI ? wrapped + 2.0 * Math.PI : wrapped;
	}

	/**
	 * Cible d'un rotor sans limite (revue finale de P9, I8) : sa valeur cumule les tours ; l'angle demandé {@code target} est
	 * rejoint par le chemin le plus court, soit {@code current + wrap(target − current)}.
	 */
	public static double shortestGoal(double current, double target) {
		return current + wrapAngle(target - current);
	}

	/** Mode de commande. */
	public enum Mode {
		/** Vitesse constante commandée (le joueur, une action) jusqu'aux limites. */
		VELOCITY,
		/** Poursuite de la cible à la vitesse commandée (valeur absolue), arrêt sans dépassement. */
		TARGET
	}

	/**
	 * Consigne.
	 *
	 * @param velocity vitesse commandée (signée en mode {@code VELOCITY} ; sa valeur absolue borne la poursuite en mode
	 *                 {@code TARGET}, la vitesse maximale si elle est nulle)
	 * @param lower    limite basse (radians ou blocs)
	 * @param upper    limite haute
	 * @param maxRate  vitesse maximale du bloc
	 */
	public record Command(Mode mode, double velocity, double target, double lower, double upper, double maxRate) {
		/** Vitesse visée avant accélération bornée, pour la valeur courante {@code value}. */
		double desiredRate(double value, double maxAccel, double dt) {
			if (mode == Mode.VELOCITY) {
				return Math.clamp(velocity, -maxRate, maxRate);
			}
			double goal = Math.clamp(target, Math.min(lower, upper), Math.max(lower, upper));
			double error = goal - value;
			if (Math.abs(error) <= TARGET_EPSILON) {
				return 0.0;
			}
			double speed = velocity != 0.0 ? Math.min(Math.abs(velocity), maxRate) : maxRate;
			// Freinage : √(2·α·|e|) ; et jamais plus que l'écart en un tick (pas de dépassement en temps discret).
			double braking = maxAccel > 0.0 && Double.isFinite(maxAccel) ? Math.sqrt(2.0 * maxAccel * Math.abs(error)) : Double.MAX_VALUE;
			return Math.signum(error) * Math.min(Math.min(speed, braking), Math.abs(error) / dt);
		}
	}

	/**
	 * Résultat d'un pas.
	 *
	 * @param value      nouvelle valeur
	 * @param rate       nouvelle vitesse (nulle à une butée ou au calage)
	 * @param atLimit    une limite a arrêté le mouvement
	 * @param overloaded la charge dépasse l'effort maximal : le mouvement qui la lève est refusé
	 */
	public record Step(double value, double rate, boolean atLimit, boolean overloaded) {
	}

	/**
	 * Pas d'un tick.
	 *
	 * @param value     valeur courante
	 * @param rate      vitesse courante
	 * @param maxAccel  accélération maximale ({@code effort / inertie} autour de l'axe ; infinie : sans inertie)
	 * @param load      couple (ou force) de la charge autour de l'axe, signé : positif s'il tend à augmenter la valeur
	 * @param maxEffort couple (ou force) maximal du bloc
	 * @param hold      verrouillé, non alimenté ou non fonctionnel : immobile, vitesse nulle
	 */
	public static Step step(double value, double rate, Command command, double maxAccel, double load, double maxEffort, boolean hold,
			double dt) {
		if (hold) {
			return new Step(value, 0.0, false, false);
		}
		double desired = command.desiredRate(value, maxAccel, dt);
		double next;
		if (!(maxAccel < Double.POSITIVE_INFINITY)) {
			next = desired;
		} else {
			double change = Math.clamp(desired - rate, -maxAccel * dt, maxAccel * dt);
			next = rate + change;
		}
		if (command.mode() == Mode.TARGET) {
			// Pas de dépassement en temps discret : un pas qui franchirait la cible s'y arrête (dernier freinage plus fort que
			// l'accélération maximale, au plus d'un tick ; articulation infiniment rigide).
			double goal = Math.clamp(command.target(), Math.min(command.lower(), command.upper()), Math.max(command.lower(), command.upper()));
			double error = goal - value;
			if (next * error > 0.0 && Math.abs(next * dt) > Math.abs(error)) {
				next = error / dt;
			}
		}
		// Calage statique : une charge plus lourde que l'effort maximal ne peut pas être levée (travail du poids négatif).
		boolean overloaded = Math.abs(load) > maxEffort;
		if (overloaded && next * load < 0.0) {
			next = 0.0;
		} else {
			overloaded = false;
		}
		double lower = Math.min(command.lower(), command.upper());
		double upper = Math.max(command.lower(), command.upper());
		double moved = value + next * dt;
		boolean atLimit = false;
		if (next > 0.0 && moved > upper) {
			moved = Math.max(value, upper);
			next = 0.0;
			atLimit = true;
		} else if (next < 0.0 && moved < lower) {
			moved = Math.min(value, lower);
			next = 0.0;
			atLimit = true;
		}
		if (command.mode() == Mode.TARGET) {
			double goal = Math.clamp(command.target(), lower, upper);
			if (Math.abs(goal - moved) <= TARGET_EPSILON) {
				moved = goal;
				next = 0.0;
			}
		}
		return new Step(moved, next, atLimit, overloaded);
	}
}
