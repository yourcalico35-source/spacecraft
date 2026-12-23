package com.spacecraft.projectile;

import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.attach.AttachFrames;
import com.spacecraft.ship.attach.CarrySweep;
import com.spacecraft.ship.attach.ShipLocalCollider;
import com.spacecraft.ship.math.ShipTransform;
import java.util.List;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Sortie en ligne droite d'une boîte réduite hors des vaisseaux (perle de l'Ender, docs/PROJECTILES_DESIGN.md §6 ; revue C1,
 * contre-revue K1). Le cube de côté {@code side}, aligné sur les axes du vaisseau {@code frame}, part de {@code center} (repère de
 * {@code frame}) le long d'un de ses axes. Il sort s'il quitte les bornes de tous les vaisseaux qu'il rencontre sans avoir touché,
 * avant, ni un bloc d'un vaisseau, ni un bloc du monde :
 * <ul>
 *   <li>longueur : jusqu'à la sortie des bornes de {@code frame}, allongée tant que le chemin entre dans les bornes d'un autre
 *       vaisseau (station contre laquelle le vaisseau est amarré, hangar) jusqu'à les avoir quittées aussi ;</li>
 *   <li>blocs de {@code frame} : la boîte allongée le long de l'axe, cube de départ compris, est libre dans son repère (balayage
 *       exact, testé d'abord : une coque fermée refuse sans autre recherche) ;</li>
 *   <li>blocs des autres vaisseaux rencontrés (bornes gonflées de {@link #SHAPE_REACH} : formes qui dépassent leur case) :
 *       balayage, dans leur repère, de la boîte qui englobe le cube tourné ; elle doit partir libre ;</li>
 *   <li>blocs du monde : boîtes du monde qui englobent le cube balayé ({@code noBlockCollision}, une boîte, pas un segment) : une
 *       seule si la sortie dérive de moins de {@link #ALIGNED_DRIFT} bloc d'un axe du monde, sinon une par pas de {@link #STEP} ;
 *       chaque colonne de chunks du chemin doit être chargée, sauf au-dessus ou au-dessous de la hauteur de construction (aucun
 *       bloc).</li>
 * </ul>
 * Une fois hors des bornes de tous les vaisseaux, le cube est dans le monde : ce qui l'y attend (terrain, poche fermée) est l'affaire
 * de vanilla. Prudente : vaisseau illisible, chunk non chargé, sortie de plus de {@link #MAX_LENGTH} blocs, plus de
 * {@link #MAX_SHIPS} autres vaisseaux rencontrés ou budget de cases épuisé ({@link Budget}) : pas de sortie.
 *
 * <p>Couloir de l'équipage ({@link #corridorClear}, troisième contre-revue C-1) : même balayage, contre les blocs du vaisseau, des
 * autres vaisseaux (sous-grilles comprises) et du monde, le long d'un chemin quelconque du repère, en ligne droite ou en deux
 * jambes.
 */
final class HullEscape {
	/** Longueur au plus d'une sortie (bornes énormes : refus). */
	static final double MAX_LENGTH = 128.0;
	/** Autres vaisseaux rencontrés au plus le long d'une sortie. */
	static final int MAX_SHIPS = 8;
	/** Pas du balayage des blocs du monde, quand la sortie n'est pas parallèle à un axe du monde. */
	static final double STEP = 1.0;
	/**
	 * Dérive latérale au plus (blocs, sur tout le chemin) d'une sortie balayée dans le monde d'une seule boîte (troisième
	 * contre-revue, M-2). La boîte qui réunit les boîtes de départ et d'arrivée contient toujours le volume balayé ; elle n'en déborde
	 * que de la dérive. Sans ce seuil, un vaisseau tourné de 1e-7 rad payait une boîte par bloc.
	 */
	static final double ALIGNED_DRIFT = 1.0e-4;
	/** Portée au-delà de leurs bornes des formes des autres vaisseaux (barrière, mur : 1,5 bloc de haut ; troisième contre-revue, M-5). */
	static final double SHAPE_REACH = 0.5;
	/** Élargissement de la recherche des autres vaisseaux (monde) : {@link #SHAPE_REACH} tourné, et la marge. */
	private static final double NEAR = 1.0;
	/** Marge de sortie des bornes. */
	private static final double MARGIN = 1.0e-3;
	/** Marge des bords de boîte de la collecte des formes ({@code ShipLocalCollider}). */
	private static final double EPSILON = 1.0e-7;
	private static final Vec3[] FRAME_AXES = {new Vec3(1.0, 0.0, 0.0), new Vec3(0.0, 1.0, 0.0), new Vec3(0.0, 0.0, 1.0)};
	private static final Direction.Axis[] AXES = Direction.Axis.values();

	private HullEscape() {
	}

	/**
	 * Budget de cases d'une arrivée de perle (contre-revue, mineur 7) : chaque balayage contre des blocs, de vaisseau ou du monde,
	 * prend d'abord les cases de sa zone (couronne d'un bloc comprise, comme la collecte des formes). Un balayage qui ne tient plus
	 * dans le budget n'est pas fait et compte comme bouché : le coût d'une perle est borné, au prix d'un refus prudent.
	 */
	static final class Budget {
		private long left;

		Budget(long cells) {
			left = cells;
		}

		/** Prend les cases de la zone ; faux, sans rien prendre, si le reste du budget ne suffit pas. */
		boolean spend(AABB area) {
			long cells = cells(area);
			if (cells > left) {
				return false;
			}
			left -= cells;
			return true;
		}

		/** Comme {@link #spend(AABB)}, {@code times} fois la zone (chemin à détours). */
		boolean spend(AABB area, int times) {
			long cells = cells(area) * times;
			if (cells > left) {
				return false;
			}
			left -= cells;
			return true;
		}

		long left() {
			return left;
		}

		/** Cases que visite la collecte des formes dans la zone (couronne d'un bloc comprise). */
		static long cells(AABB area) {
			long x = Mth.floor(area.maxX + EPSILON) - Mth.floor(area.minX - EPSILON) + 3L;
			long y = Mth.floor(area.maxY + EPSILON) - Mth.floor(area.minY - EPSILON) + 3L;
			long z = Mth.floor(area.maxZ + EPSILON) - Mth.floor(area.minZ - EPSILON) + 3L;
			return x * y * z;
		}
	}

	/** Boîte englobante et direction d'une sortie dans le repère d'un autre vaisseau. */
	private record Local(AABB box, Vec3 direction) {
	}

	/**
	 * Le cube {@code box} (repère de {@code frame}, libre dans ses blocs) sort-il le long de l'axe {@code direction} de {@code frame}
	 * des bornes de tous les vaisseaux rencontrés, sans toucher avant un bloc de vaisseau ni un bloc du monde ? {@code owner} :
	 * contexte de collision des blocs du monde (comme {@code noCollision} de vanilla).
	 */
	static boolean escapes(ServerLevel level, @Nullable Entity owner, ShipEntity frame, AABB box, Direction direction, Budget budget) {
		AABB extent = AttachFrames.localBounds(frame);
		Vec3 axis = direction.getUnitVec3();
		double[] span = new double[2];
		if (extent == null || !overlap(box, axis, extent, span) || span[1] <= 0.0) {
			return true;
		}
		double length = span[1];
		// Blocs de frame d'abord, jusqu'à la sortie de ses bornes : une coque fermée refuse ici, sans chercher d'autre vaisseau. Au-delà
		// de ses bornes, frame n'a aucun bloc (pas de second balayage, M-2) : une forme haute dépasse vers le haut d'une case que la
		// sortie, parallèle à un axe, a déjà traversée si elle passe au-dessus.
		if (!frameClear(frame, box, axis, length, budget)) {
			return false;
		}
		ShipTransform framePose = frame.getTransform();
		Vec3 worldAxis = framePose.toWorldDir(axis);
		AABB worldBox = framePose.toWorldAabb(box);
		ShipManager manager = ShipManager.get(level);
		List<ShipEntity> met;
		// Allonge la sortie jusqu'à quitter les bornes de tous les vaisseaux qu'elle rencontre.
		for (int round = 0; ; round++) {
			if (length > MAX_LENGTH || round > MAX_SHIPS) {
				return false;
			}
			met = manager.intersecting(worldBox.minmax(worldBox.move(worldAxis.scale(length + MARGIN))).inflate(NEAR));
			if (met.size() > MAX_SHIPS + 1) {
				return false;
			}
			double longer = length;
			for (ShipEntity other : met) {
				if (other == frame) {
					continue;
				}
				if (other.isRemoved() || other.isUnreadable()) {
					return false;
				}
				AABB otherExtent = AttachFrames.localBounds(other);
				Local local = local(other, framePose, box, worldAxis);
				// Entrée avant le bout du balayage (longueur + marge, M-1) : sortie allongée jusqu'à quitter ces bornes aussi.
				if (otherExtent != null && overlap(local.box(), local.direction(), otherExtent, span) && span[0] < length + MARGIN && span[1] > longer) {
					longer = span[1];
				}
			}
			if (longer <= length) {
				break;
			}
			length = longer;
		}
		double travel = length + MARGIN;
		return othersClear(met, frame, framePose, box, worldAxis, travel, budget) && worldClear(level, owner, worldBox, worldAxis, travel, budget);
	}

	/**
	 * Blocs des vaisseaux {@code ships} autres que {@code frame} le long du chemin du cube {@code box} (repère de {@code framePose}),
	 * de direction monde unitaire {@code worldAxis}, sur {@code travel} blocs : pour chaque vaisseau dont les bornes, gonflées de
	 * {@link #SHAPE_REACH} dans son repère (M-5), recoupent le chemin, la boîte qui englobe le cube tourné part libre et ne touche
	 * aucun bloc. Vaisseau retiré ou illisible : refus.
	 */
	private static boolean othersClear(List<ShipEntity> ships, ShipEntity frame, ShipTransform framePose, AABB box, Vec3 worldAxis, double travel,
		Budget budget) {
		double[] span = new double[2];
		for (ShipEntity other : ships) {
			if (other == frame) {
				continue;
			}
			if (other.isRemoved() || other.isUnreadable()) {
				return false;
			}
			AABB otherExtent = AttachFrames.localBounds(other);
			if (otherExtent == null) {
				continue;
			}
			Local local = local(other, framePose, box, worldAxis);
			if (!overlap(local.box(), local.direction(), otherExtent.inflate(SHAPE_REACH), span) || span[0] >= travel || span[1] <= 0.0) {
				continue;
			}
			Vec3 localDelta = local.direction().scale(travel);
			if (!budget.spend(local.box().expandTowards(localDelta)) || !ShipLocalCollider.isFree(other.getStorage(), local.box())
				|| ShipLocalCollider.firstNewContact(other.getStorage(), local.box(), localDelta) <= 1.0) {
				return false;
			}
		}
		return true;
	}

	/**
	 * Couloir de l'équipage (troisième contre-revue, C-1) : le cube {@code box} (repère de {@code frame}, libre) va-t-il de sa place à
	 * {@code box + delta} sans toucher un bloc de {@code frame}, d'un autre vaisseau (sous-grille de piston ou de rotor, chasseur
	 * posé) ni du monde ? En ligne droite, ou en deux jambes, verticale puis horizontale ou l'inverse, pour un chemin d'au plus
	 * {@link CarrySweep#DETOUR_LIMIT} blocs (comme {@code ShipLocalCollider.clearPath}). Chaque jambe prend ses cases au budget.
	 */
	static boolean corridorClear(ServerLevel level, @Nullable Entity owner, ShipEntity frame, AABB box, Vec3 delta, Budget budget) {
		if (legClear(level, owner, frame, box, delta, budget)) {
			return true;
		}
		if (delta.lengthSqr() > CarrySweep.DETOUR_LIMIT * CarrySweep.DETOUR_LIMIT) {
			return false;
		}
		Vec3 vertical = new Vec3(0.0, delta.y, 0.0);
		Vec3 horizontal = new Vec3(delta.x, 0.0, delta.z);
		return legClear(level, owner, frame, box, vertical, budget) && legClear(level, owner, frame, box.move(vertical), horizontal, budget)
			|| legClear(level, owner, frame, box, horizontal, budget) && legClear(level, owner, frame, box.move(horizontal), vertical, budget);
	}

	/**
	 * Une jambe du couloir : le cube parti libre de {@code box} (repère de {@code frame}) sur {@code delta} ne touche aucun bloc de
	 * {@code frame}, des autres vaisseaux ({@link #othersClear}) ni du monde ({@link #worldClear}).
	 */
	private static boolean legClear(ServerLevel level, @Nullable Entity owner, ShipEntity frame, AABB box, Vec3 delta, Budget budget) {
		double length = delta.length();
		if (length < 1.0e-9) {
			return true;
		}
		if (!budget.spend(box.expandTowards(delta)) || ShipLocalCollider.firstNewContact(frame.getStorage(), box, delta) <= 1.0) {
			return false;
		}
		ShipTransform framePose = frame.getTransform();
		Vec3 worldDirection = framePose.toWorldDir(delta.scale(1.0 / length));
		AABB worldBox = framePose.toWorldAabb(box);
		List<ShipEntity> near = ShipManager.get(level).intersecting(worldBox.minmax(worldBox.move(worldDirection.scale(length))).inflate(NEAR));
		if (near.size() > MAX_SHIPS + 1) {
			return false;
		}
		return othersClear(near, frame, framePose, box, worldDirection, length, budget) && worldClear(level, owner, worldBox, worldDirection, length,
			budget);
	}

	/**
	 * Blocs de {@code frame} le long de la sortie, sur {@code length + MARGIN} : la boîte balayée le long d'un axe du repère est la
	 * boîte allongée ({@code expandTowards}) ; elle doit être libre, cube de départ compris. Équivaut au balayage
	 * ({@code firstNewContact}) d'un cube parti libre, et s'arrête au premier bloc trouvé.
	 */
	private static boolean frameClear(ShipEntity frame, AABB box, Vec3 axis, double length, Budget budget) {
		AABB swept = box.expandTowards(axis.scale(length + MARGIN));
		return budget.spend(swept) && ShipLocalCollider.isFree(frame.getStorage(), swept);
	}

	/**
	 * Instants (multiples de {@code direction}) où la boîte mobile recoupe {@code extent}, bords exclus : {@code span[0]} entrée,
	 * {@code span[1]} sortie ; faux si elle ne la recoupe jamais. Une boîte qui ne bouge pas le long d'un axe le recoupe toujours
	 * ou jamais sur cet axe.
	 */
	static boolean overlap(AABB box, Vec3 direction, AABB extent, double[] span) {
		double enter = Double.NEGATIVE_INFINITY;
		double exit = Double.POSITIVE_INFINITY;
		for (Direction.Axis axis : AXES) {
			double u = direction.get(axis);
			double low = box.min(axis);
			double high = box.max(axis);
			if (Math.abs(u) < 1.0e-12) {
				if (high <= extent.min(axis) || low >= extent.max(axis)) {
					return false;
				}
				continue;
			}
			double a = (extent.min(axis) - high) / u;
			double b = (extent.max(axis) - low) / u;
			enter = Math.max(enter, Math.min(a, b));
			exit = Math.min(exit, Math.max(a, b));
		}
		span[0] = enter;
		span[1] = exit;
		return enter < exit;
	}

	/**
	 * Boîte qui englobe le cube {@code box} (repère de la pose {@code framePose}) dans le repère de {@code other}, et direction de la
	 * sortie dans ce repère : demi-côtés {@code h·Σ|M_ij|}, {@code M} la rotation du repère du cube vers celui de {@code other}.
	 */
	private static Local local(ShipEntity other, ShipTransform framePose, AABB box, Vec3 worldAxis) {
		ShipTransform pose = other.getTransform();
		Vec3 center = pose.toLocal(framePose.toWorld(box.getCenter()));
		double half = box.getXsize() / 2.0;
		double hx = 0.0;
		double hy = 0.0;
		double hz = 0.0;
		for (Vec3 frameAxis : FRAME_AXES) {
			Vec3 v = pose.toLocalDir(framePose.toWorldDir(frameAxis));
			hx += Math.abs(v.x);
			hy += Math.abs(v.y);
			hz += Math.abs(v.z);
		}
		AABB local = new AABB(center.x - half * hx, center.y - half * hy, center.z - half * hz, center.x + half * hx, center.y + half * hy,
			center.z + half * hz);
		return new Local(local, pose.toLocalDir(worldAxis));
	}

	/**
	 * Blocs du monde le long de la sortie : boîtes qui englobent le cube balayé de {@code start} à {@code start + axis·travel}, une
	 * seule si le chemin dérive de moins de {@link #ALIGNED_DRIFT} bloc d'un axe du monde (la boîte réunie ne déborde du volume
	 * balayé que de la dérive), sinon une par pas de {@link #STEP} au plus (prudentes : elles débordent du volume balayé) ; sans forme
	 * de collision du monde, colonnes de chunks chargées. Une boîte hors de la hauteur de construction n'a rien à toucher : ni test,
	 * ni budget.
	 */
	private static boolean worldClear(ServerLevel level, @Nullable Entity owner, AABB start, Vec3 axis, double travel, Budget budget) {
		int steps = drift(axis, travel) <= ALIGNED_DRIFT ? 1 : Math.max(1, (int) Math.ceil(travel / STEP));
		AABB previous = start;
		for (int i = 1; i <= steps; i++) {
			AABB next = start.move(axis.scale(travel * i / steps));
			AABB swept = previous.minmax(next);
			previous = next;
			if (outsideBuildHeight(level, swept)) {
				continue;
			}
			if (!budget.spend(swept) || !loaded(level, swept) || !level.noBlockCollision(owner, swept)) {
				return false;
			}
		}
		return true;
	}

	/**
	 * Dérive latérale (blocs) d'un chemin de direction unitaire {@code axis} sur {@code travel} blocs : écart, au bout, à l'axe du
	 * monde le plus proche.
	 */
	static double drift(Vec3 axis, double travel) {
		double x = Math.abs(axis.x);
		double y = Math.abs(axis.y);
		double z = Math.abs(axis.z);
		double lateral;
		if (x >= y && x >= z) {
			lateral = Math.hypot(y, z);
		} else if (y >= z) {
			lateral = Math.hypot(x, z);
		} else {
			lateral = Math.hypot(x, y);
		}
		return lateral * travel;
	}

	/**
	 * Zone sans bloc du monde possible : au-dessous de la hauteur de construction, ou au-dessus d'au moins 1,5 bloc (forme haute,
	 * barrière ou mur, du bloc du sommet). Un vaisseau d'une tranche d'espace vole souvent au-delà.
	 */
	private static boolean outsideBuildHeight(ServerLevel level, AABB area) {
		return area.maxY < level.getMinY() || area.minY > level.getMaxY() + 2.5;
	}

	/** Colonnes de chunks de la zone chargées (les blocs du monde y sont connus). */
	@SuppressWarnings("deprecation")
	private static boolean loaded(ServerLevel level, AABB area) {
		return level.hasChunksAt(Mth.floor(area.minX), Mth.floor(area.minZ), Mth.floor(area.maxX), Mth.floor(area.maxZ));
	}
}
