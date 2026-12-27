package com.spacecraft.client.suit;

import net.minecraft.util.Mth;

/**
 * Mouvement d'un joueur qui vole au jetpack, d'une image à l'autre (docs/SUIT_LOOK_DESIGN.md §5), d'après l'addon SpaceCraft Suit de Maxou :
 * le corps penche dans le sens de sa vitesse par un ressort amorti, davantage quand il accélère, et se cabre en freinant ; il se couche
 * dans les virages et se redresse pour se poser. Des nombres seulement, sans rien lire du jeu : {@link JetpackPose} les fournit et
 * applique le résultat au modèle.
 */
public final class FlightMotion {
	/**
	 * Pose d'une image.
	 *
	 * @param limbs   part de la pose des bras et des jambes, de 0 (au sol) à 1
	 * @param body    part de l'inclinaison du corps entier : 0 en orientation libre, où le corps est déjà orienté
	 * @param lean    inclinaison vers l'avant, en degrés
	 * @param bank    inclinaison vers la droite, en degrés
	 * @param effort  0 à l'arrêt, 1 en pleine course : les jambes pendent moins
	 * @param climb   de -1 (descente rapide) à 1 (montée rapide)
	 * @param landing de 0 à 1 à l'approche du sol en descendant
	 * @param time    horloge du balancement, en secondes
	 */
	public record Pose(float limbs, float body, float lean, float bank, float effort, float climb, float landing, float time) {
	}

	private static final float MAX_LEAN = 16.0F;
	private static final float MAX_LEAN_BACK = 10.0F;
	private static final float MAX_BANK = 11.0F;
	/** Vitesse verticale (blocs par tick) tenue pour rapide. */
	private static final float FAST_CLIMB = 0.35F;
	/** Vitesse (blocs par tick) à partir de laquelle les jambes ne pendent presque plus. */
	private static final float FULL_EFFORT = 0.35F;
	/** Vitesse retenue au plus : une téléportation ne doit pas cabrer le corps pendant des secondes. */
	private static final float MAX_SPEED = 1.5F;
	/** Virage retenu au plus, en degrés par seconde. */
	private static final float MAX_TURN = 720.0F;
	/** Part gardée de la pose des membres en orientation libre. */
	private static final float FREE_LIMBS = 0.7F;
	/** Sous cette part, la pose ne se voit plus. */
	private static final float NEGLIGIBLE = 0.01F;
	/** Durée comptée au plus pour une image (secondes) : un joueur revenu dans la vue ne saute pas à sa nouvelle pose. */
	private static final float MAX_STEP = 0.1F;
	/** En dessous, c'est la même image extraite deux fois (passe d'ombre d'un moteur de rendu tiers). */
	private static final float MIN_STEP = 1.0E-4F;

	private float weight;
	/** 1 debout dans la gravité, 0 en orientation libre. */
	private float upright;
	private final Spring lean = new Spring();
	private final Spring bank = new Spring();
	private float effort;
	private float climb;
	private float landing;
	/** Vitesses suivies en retard : l'écart avec la vitesse réelle, c'est l'accélération. */
	private float slowForward;
	private float slowRight;
	private float heading = Float.NaN;
	private int frame;
	private float turnRate;

	/** @param free le joueur commence son vol en orientation libre */
	public FlightMotion(boolean free) {
		upright = free ? 0.0F : 1.0F;
	}

	/** Ressort amorti : le corps suit la cible avec un petit dépassement, comme une vraie masse. */
	private static final class Spring {
		private static final float STIFFNESS = 7.0F;
		private static final float DAMPING = 0.6F;
		/** Pas de calcul par seconde : court, pour rester stable à bas nombre d'images par seconde. */
		private static final float RATE = 120.0F;
		private float value;
		private float speed;

		void follow(float target, float seconds) {
			int steps = Mth.ceil(seconds * RATE);
			float dt = seconds / steps;
			for (int i = 0; i < steps; i++) {
				speed += (STIFFNESS * STIFFNESS * (target - value) - 2.0F * DAMPING * STIFFNESS * speed) * dt;
				value += speed * dt;
			}
		}
	}

	private static float toward(float value, float target, float seconds, float speed) {
		return value + (target - value) * (1.0F - (float) Math.exp(-seconds * speed));
	}

	/**
	 * Une image de plus. Vitesses en blocs par tick dans le repère du corps, relatives au vaisseau s'il en porte un.
	 *
	 * @param free   orientation libre : ni inclinaison du corps ni virage, seulement les membres
	 * @param yaw    lacet du corps, en degrés, dans le repère {@code inFrame}
	 * @param inFrame repère du lacet (−1 : le monde, sinon le vaisseau) : quand il change, le lacet saute sans que le joueur ait tourné
	 * @param ground 0 loin du sol, 1 pieds presque posés ({@link #descending})
	 */
	public void advance(boolean flying, boolean free, float forward, float up, float right, float yaw, int inFrame, float ground, float seconds) {
		if (seconds < MIN_STEP) {
			return;
		}
		float dt = Math.min(MAX_STEP, seconds);
		float ahead = Mth.clamp(forward, -MAX_SPEED, MAX_SPEED);
		float aside = Mth.clamp(right, -MAX_SPEED, MAX_SPEED);
		slowForward = toward(slowForward, ahead, dt, 3.0F);
		slowRight = toward(slowRight, aside, dt, 3.0F);

		// En tournant en pleine course, on se couche dans le virage.
		boolean sameHeading = !free && !Float.isNaN(heading) && frame == inFrame;
		float rate = sameHeading ? Mth.clamp(Mth.wrapDegrees(yaw - heading) / dt, -MAX_TURN, MAX_TURN) : 0.0F;
		turnRate = toward(turnRate, rate, dt, 6.0F);
		heading = free ? Float.NaN : yaw;
		frame = inFrame;
		float turnBank = Mth.clamp(turnRate * Math.max(0.0F, ahead) * 0.25F, -8.0F, 8.0F);

		climb = toward(climb, flying ? Mth.clamp(up / FAST_CLIMB, -1.0F, 1.0F) : 0.0F, dt, 4.0F);
		landing = toward(landing, flying && !free ? ground : 0.0F, dt, 6.0F);
		effort = toward(effort, flying ? Math.min(1.0F, (Math.abs(ahead) + Math.abs(aside)) / FULL_EFFORT) : 0.0F, dt, 5.0F);
		weight = toward(weight, flying ? 1.0F : 0.0F, dt, 6.0F);
		upright = toward(upright, free ? 0.0F : 1.0F, dt, 8.0F);

		float wantedLean = Mth.clamp(ahead * 35.0F + (ahead - slowForward) * 60.0F, -MAX_LEAN_BACK, MAX_LEAN)
			- Math.max(0.0F, climb) * 3.0F - landing * 6.0F;
		float wantedBank = Mth.clamp(aside * 28.0F + (aside - slowRight) * 45.0F + turnBank, -MAX_BANK, MAX_BANK);
		lean.follow(flying ? wantedLean : 0.0F, dt);
		bank.follow(flying ? wantedBank : 0.0F, dt);
	}

	/** Le joueur descend : c'est le moment de chercher le sol sous ses pieds. */
	public boolean descending() {
		return climb < -0.1F;
	}

	/** Le vol est fini et le corps a repris sa pose ordinaire. */
	public boolean settled() {
		return weight < NEGLIGIBLE;
	}

	public Pose pose(float time) {
		float body = weight * upright;
		return new Pose(weight * Mth.lerp(upright, FREE_LIMBS, 1.0F), body < NEGLIGIBLE ? 0.0F : body, lean.value, bank.value, effort, climb, landing, time);
	}
}
