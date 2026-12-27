package com.spacecraft.space.gravity;

import net.minecraft.world.phys.Vec3;

/**
 * Un tick de chute dans le champ de gravité d'un vaisseau, pour un joueur qui n'est pas à bord : pur (ni {@code Level} ni entité).
 * C'est {@code LivingEntity#travelInAir} écrit pour une gravité de direction quelconque : pour une gravité vers le bas du monde et un
 * vaisseau immobile, le même résultat que vanilla, à l'attribut {@code AIR_DRAG_MODIFIER} et à {@code shouldDiscardFriction} près
 * (ignorés, comme à bord) ; dans le repère d'un vaisseau penché, le même que la physique à bord ({@code ShipLocalMotion}), que son
 * générateur tire droit vers le pont ou de biais : à bord, une chute de biais passe par {@link #fall}. À la poussée des touches près : à
 * bord, elle reste entière, comme chez vanilla.
 *
 * <p>La traînée freine par rapport au vaisseau qui attire, pas au monde : sinon un joueur qui saute à bord d'un vaisseau lancé perdrait
 * aussitôt sa vitesse et verrait le pont filer sous lui. En travers de la gravité, elle n'emporte que qui partage déjà à peu près la
 * vitesse du vaisseau ({@link #CARRY_LIMIT}) : un vaisseau rapide qui passe à côté d'un joueur en dérive ne le lance pas.
 */
public final class FieldFallMotion {
	/** Traînée en l'air de vanilla : le long de la gravité (sa verticale), et en travers. */
	private static final double DRAG_ALONG = 0.98F;
	private static final double DRAG_ACROSS = 0.91F;
	/**
	 * Vitesse relative en travers de la gravité (blocs/tick, 10 m/s) au-delà de laquelle un vaisseau plus rapide que le joueur ne l'emporte
	 * pas. Sous les 12 m/s d'un choc sans dégât : ce qu'il gagne au plus à être emporté ne le blesse pas.
	 */
	private static final double CARRY_LIMIT = 0.5;
	/** Gravité au plus d'un être vivant sous l'effet de chute lente ({@code LivingEntity#getEffectiveGravity}). */
	public static final double SLOW_FALLING_GRAVITY = 0.01;

	private FieldFallMotion() {
	}

	/**
	 * Vitesse à donner au déplacement du tick : {@code velocity} plus la poussée {@code input} des touches, sans sa part le long de la
	 * gravité. Vanilla ne pousse qu'à l'horizontale, donc jamais contre la gravité ; gardée ici, cette part retiendrait un joueur qui
	 * tombe de côté (0,25 g sans jetpack).
	 */
	public static Vec3 steer(Vec3 velocity, Vec3 input, Vec3 gravity) {
		return velocity.add(input.subtract(along(input, gravity)));
	}

	/**
	 * Vitesse d'après le déplacement : gravité, puis traînée par rapport au repère qui se déplace à {@code frame} (blocs/tick). En travers de
	 * la gravité, au-delà de {@link #CARRY_LIMIT}, elle freine un joueur plus rapide que le vaisseau, sans jamais accélérer un plus lent.
	 */
	public static Vec3 fall(Vec3 velocity, Vec3 gravity, Vec3 frame) {
		Vec3 relative = velocity.subtract(frame).add(gravity);
		Vec3 along = along(relative, gravity);
		Vec3 across = relative.subtract(along);
		boolean leftBehind = across.lengthSqr() > CARRY_LIMIT * CARRY_LIMIT && acrossSqr(frame, gravity) > acrossSqr(velocity, gravity);
		return frame.add(along.scale(DRAG_ALONG)).add(leftBehind ? across : across.scale(DRAG_ACROSS));
	}

	/** Gravité sous l'effet de chute lente : bornée tant que le joueur va dans son sens ({@code relative}, par rapport au vaisseau). */
	public static Vec3 slowed(Vec3 gravity, Vec3 relative) {
		double strength = gravity.length();
		return strength > SLOW_FALLING_GRAVITY && relative.dot(gravity) >= 0.0 ? gravity.scale(SLOW_FALLING_GRAVITY / strength) : gravity;
	}

	/** Carré de la part de {@code v} en travers de la gravité. */
	private static double acrossSqr(Vec3 v, Vec3 gravity) {
		return v.subtract(along(v, gravity)).lengthSqr();
	}

	/** Part de {@code v} le long de la gravité (non nulle). */
	private static Vec3 along(Vec3 v, Vec3 gravity) {
		return gravity.scale(v.dot(gravity) / gravity.lengthSqr());
	}
}
