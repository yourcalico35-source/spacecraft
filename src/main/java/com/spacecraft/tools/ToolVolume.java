package com.spacecraft.tools;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.function.UnaryOperator;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;

/**
 * Volume de travail d'un outil de vaisseau (P9_DESIGN §7.1), pur.
 * <ul>
 *   <li>Soudeuse et meuleuse : sphère de rayon {@code r} centrée sur la face avant avancée de {@code forward} blocs, en
 *       coordonnées de grille (ramenée en monde par {@code GridContext#toWorld}, ou dans le repère d'un autre vaisseau : une
 *       rotation conserve les distances). Les cases retenues sont celles dont le <em>centre</em> est strictement à moins de
 *       {@code r} du centre.</li>
 *   <li>Foreuse (2026-10-28) : boîte orientée de section carrée {@link DrillBox} (3 × 3 blocs sur 2 de profondeur), qui
 *       creuse un tunnel carré au lieu d'une croix.</li>
 * </ul>
 * Soudeuse et meuleuse travaillent les cases de la plus proche de la face avant à la plus lointaine
 * ({@code ToolTargetScan#ORDER}) ; la foreuse, tranche par tranche depuis la face avant, de l'extérieur vers l'axe
 * ({@link DrillBox#order}). Égalités départagées par la position (ordre déterministe).
 */
public final class ToolVolume {
	/**
	 * Bornes de la boîte de la foreuse décalées d'un millionième de bloc : une case dont le centre tombe pile sur une borne
	 * (tête décalée d'un demi-bloc exact) est tranchée toujours du même côté malgré l'arrondi de la rotation.
	 */
	private static final double EDGE = 1.0e-6;
	/** Marge des bornes de parcours de la boîte englobante (bien au-delà de {@link #EDGE} : aucune case oubliée). */
	private static final double BOUNDS_SLACK = 1.0e-3;

	private ToolVolume() {
	}

	/** Centre de la sphère : centre du bloc + {@code facing} × (0,5 + {@code forward}). */
	public static Vec3 center(BlockPos pos, Direction facing, double forward) {
		double reach = 0.5 + forward;
		return Vec3.atCenterOf(pos).add(facing.getStepX() * reach, facing.getStepY() * reach, facing.getStepZ() * reach);
	}

	/** Centre de la face avant : point de référence de l'ordre (le bloc le plus proche de l'outil est attaqué d'abord). */
	public static Vec3 front(BlockPos pos, Direction facing) {
		return center(pos, facing, 0.0);
	}

	/** Cases dont le centre est à moins de {@code radius} de {@code center} (ordre de parcours, non trié). */
	public static List<BlockPos> cells(Vec3 center, double radius) {
		List<BlockPos> result = new ArrayList<>();
		int minX = Mth.floor(center.x - radius);
		int minY = Mth.floor(center.y - radius);
		int minZ = Mth.floor(center.z - radius);
		int maxX = Mth.floor(center.x + radius);
		int maxY = Mth.floor(center.y + radius);
		int maxZ = Mth.floor(center.z + radius);
		double radiusSqr = radius * radius;
		for (int x = minX; x <= maxX; x++) {
			for (int y = minY; y <= maxY; y++) {
				for (int z = minZ; z <= maxZ; z++) {
					double dx = x + 0.5 - center.x;
					double dy = y + 0.5 - center.y;
					double dz = z + 0.5 - center.z;
					if (dx * dx + dy * dy + dz * dz < radiusSqr) {
						result.add(new BlockPos(x, y, z));
					}
				}
			}
		}
		return result;
	}

	/** Ordre de travail : distance du centre de la case à {@code reference} croissante, puis position. */
	public static Comparator<BlockPos> byDistanceTo(Vec3 reference) {
		return Comparator.<BlockPos>comparingDouble(pos -> Vec3.atCenterOf(pos).distanceToSqr(reference)).thenComparingLong(BlockPos::asLong);
	}

	/**
	 * Point des effets d'un bloc travaillé : sur sa surface du côté de l'outil (centre décalé de 0,55 bloc vers
	 * {@code toward}), pour que les éclats et les étincelles jaillissent dans le vide entre l'outil et le bloc.
	 */
	public static Vec3 surfaceToward(Vec3 blockCenter, Vec3 toward) {
		Vec3 offset = toward.subtract(blockCenter);
		double length = offset.length();
		return length < 1.0e-6 ? blockCenter : blockCenter.add(offset.scale(Math.min(0.55, length) / length));
	}

	/**
	 * Zone de la foreuse en coordonnées de grille : boîte qui part de la face avant du bloc {@code pos} tourné vers
	 * {@code facing}, de section carrée {@code 2 × halfWidth} centrée sur l'axe, sur {@code depth} blocs ; à ramener dans le
	 * monde par {@link DrillBox#transformed}. Axes transverses : deux axes de la grille perpendiculaires à {@code facing} (la
	 * section est carrée, leur choix ne change la zone que pour une case pile sur une borne).
	 */
	public static DrillBox drillBox(BlockPos pos, Direction facing, double halfWidth, double depth) {
		Direction.Axis axis = facing.getAxis();
		Vec3 side = axis == Direction.Axis.X ? new Vec3(0.0, 0.0, 1.0) : new Vec3(1.0, 0.0, 0.0);
		Vec3 up = axis == Direction.Axis.Y ? new Vec3(0.0, 0.0, 1.0) : new Vec3(0.0, 1.0, 0.0);
		return new DrillBox(front(pos, facing), facing.getUnitVec3(), side, up, halfWidth, depth);
	}

	/**
	 * Zone de la foreuse de vaisseau (2026-10-28, demande du joueur : « miner en 3 × 3 ») : boîte orientée dans le repère de
	 * la tête, de section carrée {@code 2 × halfWidth} perpendiculaire à l'axe et centrée sur lui, qui part de la face avant et
	 * s'étend sur {@code depth} blocs devant. Cases retenues : celles du monde dont le <em>centre</em> est dans la boîte, en
	 * intervalles semi-ouverts ({@code [0 ; depth[} le long de l'axe, {@code [−halfWidth ; halfWidth[} en travers).
	 * <ul>
	 *   <li>Tête alignée sur les axes du monde (vaisseau droit, ou tourné d'un quart de tour) : exactement
	 *       {@code 2·halfWidth × 2·halfWidth × depth} cases (3 × 3 × 2), quelle que soit sa position, même décalée d'une fraction
	 *       de bloc (un intervalle semi-ouvert de longueur 3 contient toujours 3 centres).</li>
	 *   <li>Tête tournée de façon quelconque (vaisseau incliné, en lacet de 45°…) : les cases dont le centre est dans la boîte.
	 *       En avançant, la boîte balaie un prisme de section carrée ; toute case dont le centre y passe traverse la boîte (plus
	 *       profonde que l'avance d'un tick) : le tunnel n'a pas de trou si la foreuse suit le rythme. Son ordre de forage
	 *       ({@link #order}) impose ce rythme à une tête poussée contre la roche : exactement pour une tête alignée (tranches
	 *       entières), à peu près pour une tête tournée (pas de tranches distinctes).</li>
	 * </ul>
	 *
	 * @param front     centre de la face avant
	 * @param axis      axe de la foreuse, unitaire, vers l'avant
	 * @param side      premier axe transverse, unitaire
	 * @param up        second axe transverse, unitaire (orthogonal aux deux autres)
	 * @param halfWidth demi-côté de la section (1,5 : 3 × 3 blocs)
	 * @param depth     profondeur depuis la face avant (2 blocs)
	 */
	public record DrillBox(Vec3 front, Vec3 axis, Vec3 side, Vec3 up, double halfWidth, double depth) {
		/** Centre de la boîte (celui de l'ancienne sphère : face avant + {@code depth / 2}). */
		public Vec3 center() {
			return front.add(axis.scale(0.5 * depth));
		}

		/** Le point est-il dans la boîte (bornes semi-ouvertes) ? */
		public boolean contains(Vec3 point) {
			return contains(point.x, point.y, point.z);
		}

		private boolean contains(double x, double y, double z) {
			double dx = x - front.x;
			double dy = y - front.y;
			double dz = z - front.z;
			double along = dx * axis.x + dy * axis.y + dz * axis.z;
			if (along < -EDGE || along >= depth - EDGE) {
				return false;
			}
			double across = dx * side.x + dy * side.y + dz * side.z;
			if (across < -halfWidth - EDGE || across >= halfWidth - EDGE) {
				return false;
			}
			double over = dx * up.x + dy * up.y + dz * up.z;
			return over >= -halfWidth - EDGE && over < halfWidth - EDGE;
		}

		/** Cases du monde dont le centre est dans la boîte (ordre de parcours, non trié). */
		public List<BlockPos> cells() {
			Vec3 center = center();
			double halfDepth = 0.5 * depth;
			double ex = Math.abs(axis.x) * halfDepth + (Math.abs(side.x) + Math.abs(up.x)) * halfWidth;
			double ey = Math.abs(axis.y) * halfDepth + (Math.abs(side.y) + Math.abs(up.y)) * halfWidth;
			double ez = Math.abs(axis.z) * halfDepth + (Math.abs(side.z) + Math.abs(up.z)) * halfWidth;
			// Cases dont le centre peut être dans la boîte englobante (marge d'arrondi) : 2 × 3 × 3 pour une tête alignée.
			int minX = Mth.ceil(center.x - ex - 0.5 - BOUNDS_SLACK);
			int minY = Mth.ceil(center.y - ey - 0.5 - BOUNDS_SLACK);
			int minZ = Mth.ceil(center.z - ez - 0.5 - BOUNDS_SLACK);
			int maxX = Mth.floor(center.x + ex - 0.5 + BOUNDS_SLACK);
			int maxY = Mth.floor(center.y + ey - 0.5 + BOUNDS_SLACK);
			int maxZ = Mth.floor(center.z + ez - 0.5 + BOUNDS_SLACK);
			List<BlockPos> result = new ArrayList<>();
			for (int x = minX; x <= maxX; x++) {
				for (int y = minY; y <= maxY; y++) {
					for (int z = minZ; z <= maxZ; z++) {
						if (contains(x + 0.5, y + 0.5, z + 0.5)) {
							result.add(new BlockPos(x, y, z));
						}
					}
				}
			}
			return result;
		}

		/**
		 * Ordre de forage : tranche par tranche depuis la face avant, et dans chaque tranche de l'extérieur vers l'axe ; clé
		 * {@code axe − (travers² + dessus²) / 4} croissante, puis position (déterministe). Tête alignée : les 4 coins de la
		 * première tranche, ses 4 bords, son centre, puis la tranche suivante (l'écart de clé dans une tranche, 0,5, reste sous
		 * l'écart entre tranches, 1). Le centre part en dernier parce qu'il est sur le chemin de la tête : le vaisseau ou le
		 * piston qui la pousse n'avance qu'une fois la tranche entière dégagée ; centre d'abord, la tête passait aussitôt et les
		 * côtés sortaient de la zone sans être forés. Tête tournée : une case proche de la face avant et loin de l'axe (qui va
		 * sortir de la zone) passe avant celles du chemin.
		 */
		public Comparator<BlockPos> order() {
			return Comparator.<BlockPos>comparingDouble(this::orderKey).thenComparingLong(BlockPos::asLong);
		}

		/** Clé de {@link #order} du centre de la case. */
		double orderKey(BlockPos pos) {
			double dx = pos.getX() + 0.5 - front.x;
			double dy = pos.getY() + 0.5 - front.y;
			double dz = pos.getZ() + 0.5 - front.z;
			double across = dx * side.x + dy * side.y + dz * side.z;
			double over = dx * up.x + dy * up.y + dz * up.z;
			return dx * axis.x + dy * axis.y + dz * axis.z - 0.25 * (across * across + over * over);
		}

		/**
		 * Boîte ramenée dans un autre repère : {@code point} pour la face avant, {@code direction} pour les axes (rotation
		 * seule, renormalisés) ; par exemple {@code GridContext#toWorld} et {@code GridContext#toWorldDir}.
		 */
		public DrillBox transformed(UnaryOperator<Vec3> point, UnaryOperator<Vec3> direction) {
			return new DrillBox(point.apply(front), direction.apply(axis).normalize(), direction.apply(side).normalize(),
				direction.apply(up).normalize(), halfWidth, depth);
		}
	}

	/** {@link #cells} triées par {@link #byDistanceTo}. */
	public static List<BlockPos> orderedCells(Vec3 center, double radius, Vec3 reference) {
		List<BlockPos> cells = cells(center, radius);
		cells.sort(byDistanceTo(reference));
		return cells;
	}
}
