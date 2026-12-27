package com.spacecraft.survival.jetpack;

import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Physique du jetpack, pure (ni {@code Level} ni entité) : un pas d'un tick dans un repère donné, le monde ou le repère
 * local d'un vaisseau. Base du repère comme le vol créatif et {@code ShipLocalMotion#inputVector} : avant
 * {@code (−sin lacet, 0, cos lacet)}, gauche {@code (cos lacet, 0, sin lacet)}, haut {@code (0, 1, 0)} (haut du monde, ou
 * du vaisseau quand le joueur y est attaché).
 *
 * <p>Pour chaque axe, avec la vitesse relative au repère de référence {@code vr = v − référence} :
 * <ul>
 *   <li>entrée non nulle : accélération {@code entrée × A} ;</li>
 *   <li>sinon, amortisseurs actifs : {@code clamp(−v_axe/τ − g_axe, ±A)}, la loi des vaisseaux (compense la gravité et
 *       annule la vitesse sans oscillation) ;</li>
 *   <li>sinon rien.</li>
 * </ul>
 * La poussée ne fait jamais dépasser {@code Vmax} dans le plan des axes commandés, mais un élan déjà plus grand est
 * conservé ; le plafond ne porte que sur ce plan, pour que la compensation de la gravité par les amortisseurs des autres
 * axes ne soit jamais rognée. La gravité n'est pas plafonnée et il n'y a pas de traînée, comme dans Space Engineers.
 *
 * <p>Orientation libre en apesanteur (P6, point 7) : la commande peut porter sa propre base ({@link Command#basis()}),
 * celle du corps du joueur (avant, gauche, haut tournés par son orientation 3 axes) ; sans elle, la base du lacet
 * ({@link Basis#ofYaw}), calculée exactement comme avant.
 */
public final class JetpackMotion {
	private static final double EPSILON = 1.0E-9;

	private JetpackMotion() {
	}

	/**
	 * Base orthonormée des trois axes de poussée, dans le repère du calcul (monde, ou repère local du vaisseau).
	 *
	 * @param forward avant (+1 de {@link Command#forward()})
	 * @param left    gauche (+1 de {@link Command#strafe()})
	 * @param up      haut (+1 de {@link Command#vertical()})
	 */
	public record Basis(Vec3 forward, Vec3 left, Vec3 up) {
		/**
		 * Base du lacet seul (vol créatif, {@code ShipLocalMotion#inputVector}) : avant {@code (−sin lacet, 0, cos lacet)},
		 * gauche {@code (cos lacet, 0, sin lacet)}, haut {@code (0, 1, 0)}. Même calcul, en simple précision et par la table
		 * de {@code Mth.sin}, que le pas d'avant l'orientation libre : résultats identiques au bit près.
		 */
		public static Basis ofYaw(float yawDeg) {
			float yaw = yawDeg * Mth.DEG_TO_RAD;
			double sin = Mth.sin(yaw);
			double cos = Mth.cos(yaw);
			return new Basis(new Vec3(-sin, 0.0, cos), new Vec3(cos, 0.0, sin), new Vec3(0.0, 1.0, 0.0));
		}
	}

	/**
	 * Commande d'un tick.
	 *
	 * @param forward   +1 avant, −1 arrière
	 * @param strafe    +1 gauche, −1 droite (convention de {@code xxa})
	 * @param vertical  +1 monter, −1 descendre
	 * @param reference vitesse du repère de référence (blocs/tick) : les amortisseurs ramènent la vitesse vers elle
	 * @param basis     base des axes (orientation libre du corps), ou null pour celle du lacet ({@link Basis#ofYaw})
	 */
	public record Command(int forward, int strafe, int vertical, boolean dampeners, Vec3 reference, @Nullable Basis basis) {
		public Command(int forward, int strafe, int vertical, boolean dampeners) {
			this(forward, strafe, vertical, dampeners, Vec3.ZERO, null);
		}

		public Command(int forward, int strafe, int vertical, boolean dampeners, Vec3 reference) {
			this(forward, strafe, vertical, dampeners, reference, null);
		}

		/** Aucune entrée : seuls les amortisseurs agissent. */
		public static Command idle(boolean dampeners) {
			return new Command(0, 0, 0, dampeners);
		}
	}

	/**
	 * Résultat d'un pas.
	 *
	 * @param velocity vitesse après le pas, gravité comprise (blocs/tick)
	 * @param throttle somme des poussées par axe rapportées à {@code A}, dans [0, 3] (consommation)
	 */
	public record Result(Vec3 velocity, float throttle) {
	}

	/**
	 * @param accel        poussée par axe A (blocs/tick²)
	 * @param dampingTicks constante de temps des amortisseurs τ (ticks)
	 * @param maxSpeed     vitesse maximale donnée par la poussée (blocs/tick)
	 */
	public record Settings(double accel, double dampingTicks, double maxSpeed) {
	}

	/** Sens où poussent ses touches (repère du calcul), sans amortisseurs ni gravité ; nul sans touche. Lacet : comme {@link #step}. */
	public static Vec3 commanded(Command command, float yawDeg) {
		Basis basis = command.basis() != null ? command.basis() : Basis.ofYaw(yawDeg);
		return basis.forward().scale(Integer.signum(command.forward())).add(basis.left().scale(Integer.signum(command.strafe())))
			.add(basis.up().scale(Integer.signum(command.vertical())));
	}

	/**
	 * Un pas d'un tick.
	 *
	 * @param velocity vitesse courante (blocs/tick), repère du calcul
	 * @param gravity  gravité du tick (blocs/tick², vecteur du même repère)
	 * @param yawDeg   lacet du regard dans ce repère (degrés, convention vanilla) ; ignoré si la commande porte sa base
	 */
	public static Result step(Vec3 velocity, Vec3 gravity, Command command, float yawDeg, Settings settings) {
		double accel = settings.accel();
		Basis basis = command.basis() != null ? command.basis() : Basis.ofYaw(yawDeg);
		Vec3[] axes = {basis.forward(), basis.left(), basis.up()};
		int[] inputs = {Integer.signum(command.forward()), Integer.signum(command.strafe()), Integer.signum(command.vertical())};

		Vec3 relative = velocity.subtract(command.reference());
		Vec3 commandedVelocity = Vec3.ZERO;
		Vec3 commandedThrust = Vec3.ZERO;
		Vec3 commandedGravity = Vec3.ZERO;
		Vec3 damping = Vec3.ZERO;
		double dampingThrottle = 0.0;
		for (int i = 0; i < axes.length; i++) {
			Vec3 axis = axes[i];
			double axisVelocity = relative.dot(axis);
			double axisGravity = gravity.dot(axis);
			if (inputs[i] != 0) {
				commandedVelocity = commandedVelocity.add(axis.scale(axisVelocity));
				commandedThrust = commandedThrust.add(axis.scale(inputs[i] * accel));
				commandedGravity = commandedGravity.add(axis.scale(axisGravity));
			} else if (command.dampeners()) {
				double a = Mth.clamp(-axisVelocity / settings.dampingTicks() - axisGravity, -accel, accel);
				damping = damping.add(axis.scale(a));
				dampingThrottle += Math.abs(a) / accel;
			}
		}

		// Plafond dans le plan commandé : la poussée n'y fait pas dépasser Vmax, un élan plus grand est conservé.
		Vec3 after = commandedVelocity.add(commandedThrust).add(commandedGravity);
		double before = commandedVelocity.length();
		double limit = Math.max(settings.maxSpeed(), before);
		double length = after.length();
		if (length > limit + EPSILON && length > before + EPSILON) {
			after = after.scale(limit / length);
		}
		Vec3 appliedThrust = after.subtract(commandedVelocity).subtract(commandedGravity);
		double commandThrottle = 0.0;
		for (int i = 0; i < axes.length; i++) {
			if (inputs[i] != 0) {
				commandThrottle += Math.abs(appliedThrust.dot(axes[i])) / accel;
			}
		}

		Vec3 next = command.reference().add(relative).add(appliedThrust).add(damping).add(gravity);
		return new Result(next, (float) Mth.clamp(commandThrottle + dampingThrottle, 0.0, 3.0));
	}
}
