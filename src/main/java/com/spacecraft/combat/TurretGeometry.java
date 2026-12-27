package com.spacecraft.combat;

import com.spacecraft.content.block.FacingRollBlock;
import com.spacecraft.content.block.OrientedBlock;
import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.block.multicell.FootprintBlock;
import java.util.List;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

/**
 * Géométrie d'une tourelle dans le repère de sa monture ({@link TurretAim.Frame}), en blocs : pivot de la tête, butée basse, bouches et
 * départ des tirs. Partagée par le serveur ({@link TurretBlockEntity}) et par le rendu de la tête.
 *
 * <p>La tourelle de 3 × 3 × 3 cases tient sa bouche à l'intérieur de sa propre empreinte. Rien ne part donc de là :
 * <ul>
 *   <li>un tir part de {@code max(bouche, sortie de l'empreinte + }{@value #CLEARANCE}{@code )} le long du canon ({@link #departure}),
 *       décalage du tube compris ; ses effets restent à la bouche ;</li>
 *   <li>la ligne de vue part de la sortie de l'empreinte ({@link #sightStart}), même quand le canon la dépasse : un bloc collé à la
 *       tourelle masque toujours la cible, y compris celui que le canon traverse ;</li>
 *   <li>une cible plus proche que ce départ, collée à l'empreinte ou montée sur le socle, est vue et tirée au ras de la tête
 *       ({@link #closeStart}) ; un missile, qui naîtrait derrière elle, ne part pas.</li>
 * </ul>
 * Son pivot est à 2,375 blocs de la face de pose (1,31 pour celle d'une case) : à −10°, elle ne verrait un zombie au sol qu'à 6,6 m. Elle
 * descend aux butées de Space Engineers, −43° (gatling) et −58° (missiles) : sur tout le tour, canons et paniers y gardent plus de 3 px
 * du socle et du contrefort avant. Le tir, lui, descend encore de la tolérance de tir, 2° et 0,5°
 * ({@link TurretBlockEntity#lowestPitch}). Au-delà de 46° vers un coin de l'empreinte (56° vers une face), sa propre dalle masque la cible.
 *
 * <p>La tourelle d'une case garde sa règle d'origine : tout part de la bouche, à un bloc du pivot, hors du socle.
 *
 * @param pivotHeight hauteur du pivot au-dessus de la face de la monture de la case principale
 * @param barrelLength distance du pivot à la bouche
 * @param tubes tubes de lancement, tirés à tour de rôle (vide : un seul canon, sur l'axe)
 * @param sized tourelle de 3 × 3 × 3 cases
 * @param minPitch butée basse du tangage (rad, au-dessus du plan de la monture)
 */
public record TurretGeometry(double pivotHeight, double barrelLength, List<Tube> tubes, boolean sized, double minPitch) {
	/** Centre d'un tube dans le plan de la bouche, vers la droite et vers le haut de la tête. */
	public record Tube(double right, double up) {
	}

	/** Demi-largeur de l'empreinte autour de l'axe de la monture, puis son bas et son haut depuis le centre de la case principale. */
	private static final double HALF_WIDTH = 1.5;
	private static final double BOTTOM = -0.5;
	private static final double TOP = 2.5;
	/** Boîte de la tête dans la collision du socle ({@code MultiCellSpecs.TURRET_3X3X3}) : demi-largeur, bas et haut, comme ci-dessus. */
	private static final double HEAD_HALF_WIDTH = 14.0 / 16.0;
	private static final double HEAD_BOTTOM = 12.4 / 16.0 - 0.5;
	private static final double HEAD_TOP = 44.0 / 16.0 - 0.5;
	/** Butée basse de la tourelle d'une case. */
	private static final double OLD_MIN_PITCH = Math.toRadians(-10.0);
	/** Marge du départ d'un tir au-delà de l'empreinte. */
	public static final double CLEARANCE = 0.05;
	/** Retrait du départ de la ligne de vue : juste avant la sortie, pour entrer dans un bloc voisin par sa face. */
	private static final double SIGHT_MARGIN = 0.01;

	static final TurretGeometry GATLING = new TurretGeometry(TurretBlockEntity.PIVOT_HEIGHT, TurretBlockEntity.BARREL_LENGTH, List.of(), false,
		OLD_MIN_PITCH);
	static final TurretGeometry MISSILE = new TurretGeometry(TurretBlockEntity.PIVOT_HEIGHT, TurretBlockEntity.MISSILE_BARREL_LENGTH,
		tubes(4.0 / 16.0, 2.0 / 16.0, -2.0 / 16.0), false, OLD_MIN_PITCH);
	/** Modèles {@code gatling_turret_head} et {@code missile_turret_head} : pivot à 22 px, bouches à 23,5 et 19 px. */
	static final TurretGeometry SIZED_GATLING = new TurretGeometry(22.0 / 16.0, 1.47, List.of(), true, Math.toRadians(-43.0));
	static final TurretGeometry SIZED_MISSILE = new TurretGeometry(22.0 / 16.0, 1.19, sideTubes(1.25, 0.4, 0.0, -0.4), true, Math.toRadians(-58.0));

	/** Tubes d'un caisson central : par rangée, de gauche à droite. */
	private static List<Tube> tubes(double side, double... rows) {
		return java.util.Arrays.stream(rows).boxed().flatMap(up -> List.of(new Tube(-side, up), new Tube(0.0, up), new Tube(side, up)).stream()).toList();
	}

	/** Tubes de deux paniers latéraux : par rangée, à gauche puis à droite. */
	private static List<Tube> sideTubes(double side, double... rows) {
		return java.util.Arrays.stream(rows).boxed().flatMap(up -> List.of(new Tube(-side, up), new Tube(side, up)).stream()).toList();
	}

	/** Géométrie de la tourelle posée dans cet état. */
	public static TurretGeometry of(BlockState state) {
		boolean missile = state.getBlock() instanceof WeaponHolder holder && holder.kind().firesMissiles();
		if (state.getBlock() instanceof FootprintBlock) {
			return missile ? SIZED_MISSILE : SIZED_GATLING;
		}
		return missile ? MISSILE : GATLING;
	}

	/**
	 * Repère de la monture d'un socle de tourelle (grille) : face de pose et roulis du bloc d'une case ; haut et avant du modèle pour
	 * celui de 3 × 3 × 3 cases ({@code SEBlock.facing} y rendrait l'avant, pas la monture).
	 */
	public static TurretAim.Frame frame(BlockState state) {
		if (state.getBlock() instanceof FootprintBlock && state.getBlock() instanceof OrientedBlock oriented) {
			return TurretAim.Frame.of(oriented.orientationOf(state));
		}
		return TurretAim.Frame.of(SEBlock.facing(state), FacingRollBlock.roll(state));
	}

	/** Pivot de la tête, {@code center} étant le centre de la case principale. */
	public Vec3 pivot(Vec3 center, TurretAim.Frame frame) {
		return center.add(frame.up().scale(0.5 + pivotHeight));
	}

	/** Nombre de tubes tirés à tour de rôle, un au moins. */
	public int tubeCount() {
		return Math.max(1, tubes.size());
	}

	/**
	 * Décalage du tube {@code index} autour de l'axe du canon {@code barrel} : droite de la tête
	 * {@code cos(lacet)·right − sin(lacet)·forward}, haut de la tête {@code droite × canon}. Nul pour un canon sur l'axe.
	 */
	public Vec3 tubeOffset(int index, TurretAim.Frame frame, double yaw, Vec3 barrel) {
		if (tubes.isEmpty()) {
			return Vec3.ZERO;
		}
		Tube tube = tubes.get(Math.floorMod(index, tubes.size()));
		Vec3 right = frame.right().scale(Math.cos(yaw)).subtract(frame.forward().scale(Math.sin(yaw)));
		return right.scale(tube.right()).add(right.cross(barrel).scale(tube.up()));
	}

	/**
	 * Direction d'un tir de {@code pivot + offset} vers le point visé, à {@code aim} du pivot : celle du canon {@code barrel}, sauf pour les
	 * tubes de la tourelle de 3 × 3 × 3 cases. À 1,25 bloc de l'axe, un tir parallèle manquerait une cible étroite à moins de 50 m, que le
	 * guidage (6°/s) n'a pas le temps de rattraper : chacun converge vers le point visé.
	 */
	public Vec3 launchDir(Vec3 offset, Vec3 barrel, Vec3 aim) {
		Vec3 toAim = aim.subtract(offset);
		return sized && !tubes.isEmpty() && toAim.lengthSqr() > 1.0e-8 ? toAim.normalize() : barrel;
	}

	/**
	 * Distance, depuis {@code pivot + offset} (dans l'empreinte), à laquelle la direction unitaire {@code dir} sort de l'empreinte de
	 * 3 × 3 × 3 cases.
	 */
	public double exit(TurretAim.Frame frame, Vec3 offset, Vec3 dir) {
		return exit(frame, offset, dir, HALF_WIDTH, BOTTOM, TOP);
	}

	/** Sortie d'une boîte centrée sur l'axe de la monture, depuis un point qu'elle contient. */
	private double exit(TurretAim.Frame frame, Vec3 offset, Vec3 dir, double halfWidth, double bottom, double top) {
		double right = along(offset.dot(frame.right()), dir.dot(frame.right()), -halfWidth, halfWidth);
		double forward = along(offset.dot(frame.forward()), dir.dot(frame.forward()), -halfWidth, halfWidth);
		double up = along(0.5 + pivotHeight + offset.dot(frame.up()), dir.dot(frame.up()), bottom, top);
		return Math.max(0.0, Math.min(up, Math.min(right, forward)));
	}

	private static double along(double from, double speed, double low, double high) {
		if (Math.abs(speed) < 1.0e-9) {
			return Double.POSITIVE_INFINITY;
		}
		return ((speed > 0.0 ? high : low) - from) / speed;
	}

	/** Distance de {@code pivot + offset} au départ d'un tir vers {@code dir}. */
	public double departure(TurretAim.Frame frame, Vec3 offset, Vec3 dir) {
		return sized ? Math.max(barrelLength, exit(frame, offset, dir) + CLEARANCE) : barrelLength;
	}

	/**
	 * Distance du pivot au départ du tir, et de la ligne de vue, vers une cible plus proche que {@link #departure} : au ras de la tête, hors de
	 * la collision de la tourelle. Canon sur l'axe de la tourelle de 3 × 3 × 3 cases seulement.
	 */
	public double closeStart(TurretAim.Frame frame, Vec3 dir) {
		return exit(frame, Vec3.ZERO, dir, HEAD_HALF_WIDTH, HEAD_BOTTOM, HEAD_TOP) + CLEARANCE;
	}

	/** Distance de {@code pivot + offset} au départ de la ligne de vue vers {@code dir}. */
	public double sightStart(TurretAim.Frame frame, Vec3 offset, Vec3 dir) {
		return sized ? Math.max(0.0, exit(frame, offset, dir) - SIGHT_MARGIN) : barrelLength;
	}
}
