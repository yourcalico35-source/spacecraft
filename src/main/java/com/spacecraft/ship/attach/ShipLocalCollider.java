package com.spacecraft.ship.attach;

import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.ship.storage.ShipSection;
import it.unimi.dsi.fastutil.floats.FloatArraySet;
import it.unimi.dsi.fastutil.floats.FloatArrays;
import it.unimi.dsi.fastutil.floats.FloatSet;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import net.minecraft.util.Mth;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.BooleanOp;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.jspecify.annotations.Nullable;

/**
 * Collisions d'une boîte contre les blocs d'un vaisseau, dans son repère local (pur : aucun {@code Level}). Les formes
 * de collision y sont alignées sur les axes : on reprend donc exactement la résolution vanilla
 * ({@code Entity#collide}) — collecte des formes comme {@code BlockCollisions}, {@link Shapes#collide} axe par axe dans
 * l'ordre {@link Direction#axisStepOrder}, puis montée de marche — appliquée aux formes du vaisseau seul. Le résultat
 * est identique à celui de vanilla sur un monde contenant les mêmes blocs, rotation du vaisseau comprise.
 *
 * <p>Formes : {@code getCollisionShape(EmptyBlockGetter, pos, CollisionContext.empty())}, sans contexte d'entité
 * (échafaudage, neige poudreuse : comportement « sans entité »).
 *
 * <p>Blocs du monde ({@link ExtraShapes}, facultatifs : {@link ShipWorldShapes}), pour qu'un joueur attaché ne traverse pas le
 * terrain ni les blocs voisins du vaisseau. Ils entrent dans la même résolution que ceux du vaisseau (même ordre d'axes, même
 * montée de marche), à leur forme exacte même quand le vaisseau est penché ({@link TerrainBody}) ; le long d'un mur du monde de
 * biais, le pas glisse.
 */
public final class ShipLocalCollider {
	/** Marge des bords de boîte, comme vanilla. */
	private static final double EPSILON = 1.0E-7;
	/** Part de la normale d'un mur sur chacun des deux axes horizontaux au-delà de laquelle il est de biais. */
	private static final double SLANTED = 1.0E-3;
	/** {@link Direction#values()}, une fois (la méthode copie le tableau à chaque appel). */
	private static final Direction[] DIRECTIONS = Direction.values();
	/** L'état d'une case hors des sections du stockage ({@link ShipBlockStorage#getBlockState(int, int, int)}). */
	private static final BlockState AIR = Blocks.AIR.defaultBlockState();

	private ShipLocalCollider() {
	}

	/**
	 * Déplacement résolu et axes rognés par une collision. {@code slide} : normale horizontale (repère local) du mur du monde de biais
	 * le long duquel le pas a glissé sans que rien d'autre l'arrête, ou null.
	 */
	public record Result(Vec3 movement, boolean x, boolean y, boolean z, @Nullable Vec3 slide) {
		public boolean horizontal() {
			return x || z;
		}
	}

	/** Obstacles venus d'ailleurs que des blocs du vaisseau (blocs du monde), qui s'ajoutent aux siens. */
	@FunctionalInterface
	public interface ExtraShapes {
		/** La boîte {@code box} parmi les obstacles de la zone {@code area} (repère local). */
		TerrainBody around(AABB box, AABB area);
	}

	/** Visiteur d'une forme de collision (déjà placée à sa position locale). */
	@FunctionalInterface
	public interface ShapeVisitor {
		/** Renvoie faux pour arrêter le parcours. */
		boolean visit(BlockPos pos, BlockState state, VoxelShape shape);
	}

	/**
	 * Parcourt les formes de collision qui recoupent {@code area} (bords exclus), comme {@code BlockCollisions} : les
	 * blocs intérieurs, plus la couronne d'un bloc pour les formes qui débordent (clôtures, murets).
	 */
	public static void forEachShape(ShipBlockStorage storage, AABB area, ShapeVisitor visitor) {
		int x0 = Mth.floor(area.minX - EPSILON) - 1;
		int x1 = Mth.floor(area.maxX + EPSILON) + 1;
		int y0 = Mth.floor(area.minY - EPSILON) - 1;
		int y1 = Mth.floor(area.maxY + EPSILON) + 1;
		int z0 = Mth.floor(area.minZ - EPSILON) - 1;
		int z1 = Mth.floor(area.maxZ + EPSILON) + 1;
		VoxelShape areaShape = null;
		BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
		for (int x = x0; x <= x1; x++) {
			boolean xEdge = x == x0 || x == x1;
			for (int z = z0; z <= z1; z++) {
				boolean zEdge = z == z0 || z == z1;
				for (int y = y0; y <= y1; y++) {
					int edges = (xEdge ? 1 : 0) + (zEdge ? 1 : 0) + (y == y0 || y == y1 ? 1 : 0);
					if (edges >= 2) {
						// Arêtes et coins de la couronne : seulement les pistons en mouvement chez vanilla (jamais à bord).
						continue;
					}
					BlockState state = storage.getBlockState(x, y, z);
					if (state.isAir() || edges == 1 && !state.hasLargeCollisionShape()) {
						continue;
					}
					pos.set(x, y, z);
					VoxelShape blockShape = state.getCollisionShape(EmptyBlockGetter.INSTANCE, pos, CollisionContext.empty());
					if (blockShape == Shapes.block()) {
						if (area.intersects(x, y, z, x + 1.0, y + 1.0, z + 1.0) && !visitor.visit(pos, state, blockShape.move(pos))) {
							return;
						}
					} else if (!blockShape.isEmpty()) {
						VoxelShape shape = blockShape.move(pos);
						if (areaShape == null) {
							areaShape = Shapes.create(area);
						}
						if (Shapes.joinIsNotEmpty(shape, areaShape, BooleanOp.AND) && !visitor.visit(pos, state, shape)) {
							return;
						}
					}
				}
			}
		}
	}

	/**
	 * Visiteur des parties d'une forme de collision (déjà placée à sa position locale) : ses boîtes alignées, celles de
	 * {@link VoxelShape#toAabbs}, dans le même ordre et aux mêmes valeurs.
	 */
	@FunctionalInterface
	public interface PartsVisitor {
		/**
		 * Les {@code count} parties de la forme du bloc {@code pos} : {@code parts[6i .. 6i + 5]} vaut
		 * {@code minX, minY, minZ, maxX, maxY, maxZ}. Tampon réutilisé d'un bloc à l'autre, à ne pas garder. Renvoie faux pour
		 * arrêter le parcours.
		 */
		boolean visit(BlockPos pos, BlockState state, double[] parts, int count);
	}

	/**
	 * Comme {@link #forEachShape} : mêmes blocs, même ordre, même arrêt ; le visiteur reçoit les parties de chaque forme au lieu de
	 * la forme. Rien n'est alloué pour un bloc plein, ni forme déplacée ni liste de boîtes : c'est le cas courant d'une coque, et le
	 * chemin chaud du garde des coques (docs/P3_DESIGN.md §20.2, coût). Une autre forme passe par {@link VoxelShape#toAabbs}. La
	 * section du stockage est reprise d'une case à la suivante tant qu'elle ne change pas : les mêmes états que
	 * {@link ShipBlockStorage#getBlockState(int, int, int)}, sans une recherche par case ; le visiteur ne change pas le stockage.
	 */
	public static void forEachParts(ShipBlockStorage storage, AABB area, PartsVisitor visitor) {
		int x0 = Mth.floor(area.minX - EPSILON) - 1;
		int x1 = Mth.floor(area.maxX + EPSILON) + 1;
		int y0 = Mth.floor(area.minY - EPSILON) - 1;
		int y1 = Mth.floor(area.maxY + EPSILON) + 1;
		int z0 = Mth.floor(area.minZ - EPSILON) - 1;
		int z1 = Mth.floor(area.maxZ + EPSILON) + 1;
		VoxelShape areaShape = null;
		double[] parts = null;
		boolean sectionRead = false;
		long sectionKey = 0L;
		ShipSection section = null;
		BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
		for (int x = x0; x <= x1; x++) {
			boolean xEdge = x == x0 || x == x1;
			for (int z = z0; z <= z1; z++) {
				boolean zEdge = z == z0 || z == z1;
				for (int y = y0; y <= y1; y++) {
					int edges = (xEdge ? 1 : 0) + (zEdge ? 1 : 0) + (y == y0 || y == y1 ? 1 : 0);
					if (edges >= 2) {
						// Arêtes et coins de la couronne : comme forEachShape.
						continue;
					}
					long key = SectionPos.asLong(x >> 4, y >> 4, z >> 4);
					if (!sectionRead || key != sectionKey) {
						section = storage.section(key);
						sectionKey = key;
						sectionRead = true;
					}
					BlockState state = section == null ? AIR : section.get(x & 15, y & 15, z & 15);
					if (state.isAir() || edges == 1 && !state.hasLargeCollisionShape()) {
						continue;
					}
					pos.set(x, y, z);
					VoxelShape blockShape = state.getCollisionShape(EmptyBlockGetter.INSTANCE, pos, CollisionContext.empty());
					if (blockShape == Shapes.block()) {
						if (area.intersects(x, y, z, x + 1.0, y + 1.0, z + 1.0)) {
							if (parts == null) {
								parts = new double[6];
							}
							// Valeurs de Shapes.block().move(pos).toAabbs() : 0 + x et 1 + x.
							parts[0] = x;
							parts[1] = y;
							parts[2] = z;
							parts[3] = x + 1.0;
							parts[4] = y + 1.0;
							parts[5] = z + 1.0;
							if (!visitor.visit(pos, state, parts, 1)) {
								return;
							}
						}
					} else if (!blockShape.isEmpty()) {
						VoxelShape shape = blockShape.move(pos);
						if (areaShape == null) {
							areaShape = Shapes.create(area);
						}
						if (Shapes.joinIsNotEmpty(shape, areaShape, BooleanOp.AND)) {
							List<AABB> boxes = shape.toAabbs();
							if (parts == null || parts.length < 6 * boxes.size()) {
								parts = new double[Math.max(6, 6 * boxes.size())];
							}
							for (int i = 0; i < boxes.size(); i++) {
								AABB box = boxes.get(i);
								parts[6 * i] = box.minX;
								parts[6 * i + 1] = box.minY;
								parts[6 * i + 2] = box.minZ;
								parts[6 * i + 3] = box.maxX;
								parts[6 * i + 4] = box.maxY;
								parts[6 * i + 5] = box.maxZ;
							}
							if (!visitor.visit(pos, state, parts, boxes.size())) {
								return;
							}
						}
					}
				}
			}
		}
	}

	/**
	 * La partie {@code parts[i .. i + 5]} ({@link PartsVisitor}) recoupe-t-elle la boîte {@code box} ? Les mêmes comparaisons que
	 * {@code AABB#intersects(AABB)} appelé sur la partie (contacts de surface exclus).
	 */
	static boolean intersects(double[] parts, int i, AABB box) {
		return parts[i] < box.maxX && parts[i + 3] > box.minX && parts[i + 1] < box.maxY && parts[i + 4] > box.minY
			&& parts[i + 2] < box.maxZ && parts[i + 5] > box.minZ;
	}

	/** Formes de collision qui recoupent la zone. */
	public static List<VoxelShape> collectShapes(ShipBlockStorage storage, AABB area) {
		List<VoxelShape> shapes = new ArrayList<>();
		forEachShape(storage, area, (pos, state, shape) -> shapes.add(shape));
		return shapes;
	}

	/**
	 * Vrai si au moins une case de la zone (repère local, bornes comprises comme {@code BlockPos.betweenClosed}) porte un bloc
	 * autre que l'air, avec ou sans forme de collision (échelle, tapis) : la règle de {@code noBlocksAround} vanilla
	 * ({@code getBlockStates(…).allMatch(isAir)}), appliquée aux blocs du vaisseau.
	 */
	public static boolean hasBlockIn(ShipBlockStorage storage, AABB area) {
		int x0 = Mth.floor(area.minX);
		int x1 = Mth.floor(area.maxX);
		int y0 = Mth.floor(area.minY);
		int y1 = Mth.floor(area.maxY);
		int z0 = Mth.floor(area.minZ);
		int z1 = Mth.floor(area.maxZ);
		for (int x = x0; x <= x1; x++) {
			for (int z = z0; z <= z1; z++) {
				for (int y = y0; y <= y1; y++) {
					if (!storage.getBlockState(x, y, z).isAir()) {
						return true;
					}
				}
			}
		}
		return false;
	}

	/** Vrai si aucune forme de collision du vaisseau ne recoupe la boîte (contacts de surface exclus). */
	public static boolean isFree(ShipBlockStorage storage, AABB box) {
		boolean[] blocked = {false};
		forEachParts(storage, box.deflate(EPSILON), (pos, state, parts, count) -> {
			blocked[0] = true;
			return false;
		});
		return !blocked[0];
	}

	/** Vrai si ni le vaisseau ni les blocs du monde ne recoupent la boîte (contacts de surface exclus). */
	public static boolean isFree(ShipBlockStorage storage, @Nullable ExtraShapes extra, AABB box) {
		return isFree(storage, box) && (extra == null || !extra.around(box, box).touches(box));
	}

	/**
	 * Vrai si une forme du vaisseau ou des formes supplémentaires recoupe {@code newBox} sans recouper {@code oldBox} (contacts de
	 * surface exclus) : la règle {@code isEntityCollidingWithAnythingNew} de l'anticheat vanilla. Une boîte enfoncée peut sortir de
	 * ce qu'elle recoupe déjà, pas entrer dans autre chose.
	 */
	public static boolean touchesNew(ShipBlockStorage storage, @Nullable ExtraShapes extra, AABB oldBox, AABB newBox) {
		VoxelShape old = Shapes.create(oldBox);
		AABB area = newBox.deflate(EPSILON);
		boolean[] found = {false};
		forEachShape(storage, area, (pos, state, shape) -> {
			if (!Shapes.joinIsNotEmpty(shape, old, BooleanOp.AND)) {
				found[0] = true;
				return false;
			}
			return true;
		});
		return found[0] || extra != null && extra.around(newBox, newBox).touchesNew(oldBox, newBox);
	}

	/**
	 * Fraction du déplacement {@code delta}, en ligne droite, où la boîte fait son premier nouveau contact avec les blocs du
	 * vaisseau ({@link SweptContact} : contacts de surface exclus, formes que la boîte de départ recoupe déjà ignorées), dans
	 * {@code [0, 1]}, ou l'infini s'il n'y en a pas.
	 */
	public static double firstNewContact(ShipBlockStorage storage, AABB box, Vec3 delta) {
		return firstNewContact(storage, box, box, delta);
	}

	/**
	 * Comme {@link #firstNewContact(ShipBlockStorage, AABB, Vec3)}, pour une jambe d'un chemin qui part de {@code start} : les formes
	 * que {@code start} recoupe sont ignorées, la boîte balayée part de {@code box}.
	 */
	static double firstNewContact(ShipBlockStorage storage, AABB start, AABB box, Vec3 delta) {
		SweptContact contact = new SweptContact(start, box, delta);
		forEachShape(storage, box.expandTowards(delta), (pos, state, shape) -> {
			contact.accept(shape);
			return true;
		});
		return contact.first();
	}

	/**
	 * Chemin local de la boîte {@code box} sur {@code delta} sans nouveau contact avec les blocs du vaisseau (audit du 2026-12-05,
	 * 1.H2) : en ligne droite ou, pour un chemin court ({@link CarrySweep#DETOUR_LIMIT}), en deux jambes, verticale puis horizontale
	 * ou l'inverse. La physique vanilla résout l'axe vertical à part (montée de marche, saut par-dessus un rebord) : la ligne droite
	 * couperait le coin d'un bloc que le joueur a contourné. Chaque détour est un chemin continu de la boîte : il ne traverse pas plus
	 * une paroi que la ligne droite.
	 */
	public static boolean clearPath(ShipBlockStorage storage, AABB box, Vec3 delta) {
		if (firstNewContact(storage, box, box, delta) > 1.0) {
			return true;
		}
		if (delta.lengthSqr() > CarrySweep.DETOUR_LIMIT * CarrySweep.DETOUR_LIMIT) {
			return false;
		}
		Vec3 vertical = new Vec3(0.0, delta.y, 0.0);
		Vec3 horizontal = new Vec3(delta.x, 0.0, delta.z);
		return legsClear(storage, box, vertical, horizontal) || legsClear(storage, box, horizontal, vertical);
	}

	private static boolean legsClear(ShipBlockStorage storage, AABB box, Vec3 first, Vec3 second) {
		return (first.lengthSqr() == 0.0 || firstNewContact(storage, box, box, first) > 1.0)
			&& (second.lengthSqr() == 0.0 || firstNewContact(storage, box, box.move(first), second) > 1.0);
	}

	/**
	 * Déplacement de la boîte résolu contre les blocs du vaisseau, montée de marche comprise (recopie de
	 * {@code Entity#collide}, l. 1083-1112). {@code onGround} : la boîte était au sol au tick précédent.
	 */
	public static Result collide(ShipBlockStorage storage, AABB box, Vec3 movement, float maxUpStep, boolean onGround) {
		return collide(storage, null, box, movement, maxUpStep, onGround);
	}

	/**
	 * Comme {@link #collide(ShipBlockStorage, AABB, Vec3, float, boolean)}, contre les blocs du vaisseau et ceux du monde
	 * ({@code extra}) à la fois : une seule résolution, comme vanilla contre le monde. Un pas arrêté par un mur du monde de biais (vaisseau
	 * penché ou tourné) glisse le long de lui.
	 */
	public static Result collide(ShipBlockStorage storage, @Nullable ExtraShapes extra, AABB box, Vec3 movement, float maxUpStep,
		boolean onGround) {
		if (movement.lengthSqr() == 0.0) {
			return new Result(movement, false, false, false, null);
		}
		AABB area = box.expandTowards(movement);
		List<VoxelShape> shapes = collectShapes(storage, area);
		TerrainBody terrain = extra == null ? null : extra.around(box, area);
		Vec3 step = collideWithShapes(movement, box, shapes, terrain);
		Vec3 wall = terrain == null ? null : terrain.wall();
		boolean xCollision = movement.x != step.x;
		boolean yCollision = movement.y != step.y;
		boolean zCollision = movement.z != step.z;
		boolean onGroundAfterCollision = yCollision && movement.y < 0.0;
		if (maxUpStep > 0.0F && (onGroundAfterCollision || onGround) && (xCollision || zCollision)) {
			AABB groundedBox = onGroundAfterCollision ? box.move(0.0, step.y, 0.0) : box;
			AABB stepUpBox = groundedBox.expandTowards(movement.x, maxUpStep, movement.z);
			if (!onGroundAfterCollision) {
				stepUpBox = stepUpBox.expandTowards(0.0, -1.0E-5F, 0.0);
			}
			List<VoxelShape> stepShapes = collectShapes(storage, stepUpBox);
			TerrainBody stepTerrain = extra == null ? null : extra.around(box, stepUpBox);
			float stepHeightToSkip = (float) step.y;
			for (float height : candidateStepUpHeights(groundedBox, stepShapes, stepTerrain, maxUpStep, stepHeightToSkip)) {
				Vec3 stepFromGround = collideWithShapes(new Vec3(movement.x, height, movement.z), groundedBox, stepShapes, stepTerrain);
				if (stepFromGround.horizontalDistanceSqr() > step.horizontalDistanceSqr()) {
					double distanceToGround = box.minY - groundedBox.minY;
					step = stepFromGround.subtract(0.0, distanceToGround, 0.0);
					wall = null;
					break;
				}
			}
		}
		Vec3 slide = null;
		if (wall != null && Math.min(Math.abs(wall.x), Math.abs(wall.z)) > SLANTED) {
			slide = new Vec3(wall.x, 0.0, wall.z).normalize();
			Vec3 slid = slideAlong(storage, extra, box, movement, step.y, slide);
			// Celui des deux qui avance le plus dans le sens voulu.
			if (slid.x * movement.x + slid.z * movement.z > step.x * movement.x + step.z * movement.z) {
				step = slid;
			}
			if (Math.abs((movement.z - slid.z) * slide.x - (movement.x - slid.x) * slide.z) > SLANTED) {
				// Arrêté le long du mur par autre chose : un coin.
				slide = null;
			}
		}
		return new Result(step, movement.x != step.x, movement.y != step.y, movement.z != step.z, slide);
	}

	/**
	 * Le pas {@code movement}, de hauteur déjà résolue {@code stepY}, le long du mur du monde de normale horizontale {@code wall} (repère
	 * local) qui l'a arrêté : sa part horizontale parallèle au mur, résolue axe par axe, celui qui s'en écarte d'abord.
	 */
	private static Vec3 slideAlong(ShipBlockStorage storage, ExtraShapes extra, AABB box, Vec3 movement, double stepY, Vec3 wall) {
		// Un pas déjà parallèle au mur est arrêté aussi : le premier de ses deux axes pouvait y mener.
		double into = Math.min(0.0, movement.x * wall.x + movement.z * wall.z);
		double alongX = movement.x - wall.x * into;
		double alongZ = movement.z - wall.z * into;
		AABB from = box.move(0.0, stepY, 0.0);
		AABB area = from.expandTowards(alongX, 0.0, alongZ);
		List<VoxelShape> shapes = collectShapes(storage, area);
		TerrainBody terrain = extra.around(box, area);
		double x;
		double z;
		if (alongX * wall.x >= 0.0) {
			x = limit(Direction.Axis.X, from, shapes, terrain, alongX);
			z = limit(Direction.Axis.Z, from.move(x, 0.0, 0.0), shapes, terrain, alongZ);
		} else {
			z = limit(Direction.Axis.Z, from, shapes, terrain, alongZ);
			x = limit(Direction.Axis.X, from.move(0.0, 0.0, z), shapes, terrain, alongX);
		}
		return new Vec3(x, stepY, z);
	}

	/** Hauteurs de marche candidates (recopie de {@code Entity#collectCandidateStepUpHeights}). */
	private static float[] candidateStepUpHeights(AABB box, List<VoxelShape> shapes, @Nullable TerrainBody terrain, float maxStepHeight,
		float stepHeightToSkip) {
		FloatSet candidates = new FloatArraySet(4);
		for (VoxelShape shape : shapes) {
			for (double coord : shape.getCoords(Direction.Axis.Y)) {
				float relative = (float) (coord - box.minY);
				if (!(relative < 0.0F) && relative != stepHeightToSkip) {
					if (relative > maxStepHeight) {
						break;
					}
					candidates.add(relative);
				}
			}
		}
		if (terrain != null) {
			for (double top : terrain.topsAbove(box.minY)) {
				float relative = (float) top;
				if (!(relative < 0.0F) && relative != stepHeightToSkip && relative <= maxStepHeight) {
					candidates.add(relative);
				}
			}
		}
		float[] sorted = candidates.toFloatArray();
		FloatArrays.unstableSort(sorted);
		return sorted;
	}

	/** Résolution axe par axe (recopie de {@code Entity#collideWithShapes}). */
	public static Vec3 collideWithShapes(Vec3 movement, AABB box, List<VoxelShape> shapes) {
		return collideWithShapes(movement, box, shapes, null);
	}

	private static Vec3 collideWithShapes(Vec3 movement, AABB box, List<VoxelShape> shapes, @Nullable TerrainBody terrain) {
		if (shapes.isEmpty() && (terrain == null || terrain.isEmpty())) {
			return movement;
		}
		Vec3 resolved = Vec3.ZERO;
		for (Direction.Axis axis : Direction.axisStepOrder(movement)) {
			double axisMovement = movement.get(axis);
			if (axisMovement != 0.0) {
				resolved = resolved.with(axis, limit(axis, box.move(resolved), shapes, terrain, axisMovement));
			}
		}
		return resolved;
	}

	/** Part du déplacement {@code distance} selon {@code axis} que la boîte parcourt avant un bloc du vaisseau ou du monde. */
	private static double limit(Direction.Axis axis, AABB box, List<VoxelShape> shapes, @Nullable TerrainBody terrain, double distance) {
		double free = Shapes.collide(axis, box, shapes, distance);
		return terrain == null ? free : terrain.limit(box, axis, free);
	}

	/**
	 * Espace libre sous la boîte jusqu'au premier bloc du vaisseau, plafonné à {@code max} (recopie de
	 * {@code Entity#getAvailableSpaceBelow}) : {@code max} s'il n'y a rien dessous.
	 */
	public static double supportDistance(ShipBlockStorage storage, AABB box, double max) {
		AABB below = new AABB(box.minX, box.minY - max, box.minZ, box.maxX, box.minY, box.maxZ);
		List<VoxelShape> shapes = collectShapes(storage, below);
		return shapes.isEmpty() ? max : -Shapes.collide(Direction.Axis.Y, box, shapes, -max);
	}

	/**
	 * Bloc qui porte la boîte (recopie de {@code findSupportingBlock}) : parmi les formes juste sous elle, la plus proche
	 * de {@code feet} ; null s'il n'y en a aucune.
	 */
	public static @Nullable BlockPos supportingBlock(ShipBlockStorage storage, AABB box, Vec3 feet) {
		AABB area = new AABB(box.minX, box.minY - 1.0E-6, box.minZ, box.maxX, box.minY, box.maxZ);
		BlockPos[] best = {null};
		double[] bestDistance = {Double.MAX_VALUE};
		forEachShape(storage, area, (pos, state, shape) -> {
			double distance = pos.distToCenterSqr(feet);
			if (distance < bestDistance[0] || distance == bestDistance[0] && (best[0] == null || best[0].compareTo(pos) < 0)) {
				best[0] = pos.immutable();
				bestDistance[0] = distance;
			}
			return true;
		});
		return best[0];
	}

	/**
	 * Vecteur de translation minimal (repère local) qui sort la boîte des blocs du vaisseau : on essaie les six
	 * directions, en accumulant la pénétration tant que la boîte reste bloquée, et on garde la plus courte (le haut est
	 * préféré à 0,1 bloc près, pour poser plutôt que pousser de côté). Vecteur nul si la boîte est déjà libre, null si
	 * aucune direction ne la libère en moins de {@code maxPush}.
	 */
	public static @Nullable Vec3 minimumTranslation(ShipBlockStorage storage, AABB box, double maxPush) {
		if (isFree(storage, box)) {
			return Vec3.ZERO;
		}
		Vec3 best = null;
		double bestLength = Double.MAX_VALUE;
		Vec3 up = null;
		for (Direction direction : Direction.values()) {
			double push = pushOut(storage, box, direction, maxPush);
			if (push < 0.0) {
				continue;
			}
			Vec3 candidate = Vec3.atLowerCornerOf(direction.getUnitVec3i()).scale(push);
			if (direction == Direction.UP) {
				up = candidate;
			}
			if (push < bestLength) {
				bestLength = push;
				best = candidate;
			}
		}
		if (up != null && up.length() <= bestLength + 0.1) {
			return up;
		}
		return best;
	}

	/**
	 * Distances de poussée qui libèrent la boîte (repère local) dans chacune des six directions, dans l'ordre de
	 * {@link Direction#values()}, ou −1 au-delà de {@code maxPush} : les candidates de {@link #minimumTranslation}, que
	 * {@link HullPath#exits} trie sans en écarter aucune.
	 */
	public static double[] pushDistances(ShipBlockStorage storage, AABB box, double maxPush) {
		double[] distances = new double[DIRECTIONS.length];
		for (int i = 0; i < DIRECTIONS.length; i++) {
			distances[i] = pushOut(storage, box, DIRECTIONS[i], maxPush);
		}
		return distances;
	}

	/** Distance de poussée dans une direction pour libérer la boîte, ou −1 au-delà de {@code maxPush}. */
	private static double pushOut(ShipBlockStorage storage, AABB box, Direction direction, double maxPush) {
		double push = 0.0;
		for (int iteration = 0; iteration < 16; iteration++) {
			AABB moved = box.move(direction.getStepX() * push, direction.getStepY() * push, direction.getStepZ() * push);
			double[] needed = {0.0};
			forEachParts(storage, moved.deflate(EPSILON), (pos, state, parts, count) -> {
				for (int i = 0; i < 6 * count; i += 6) {
					if (!intersects(parts, i, moved)) {
						continue;
					}
					double penetration = switch (direction) {
						case EAST -> parts[i + 3] - moved.minX;
						case WEST -> moved.maxX - parts[i];
						case UP -> parts[i + 4] - moved.minY;
						case DOWN -> moved.maxY - parts[i + 1];
						case SOUTH -> parts[i + 5] - moved.minZ;
						case NORTH -> moved.maxZ - parts[i + 2];
					};
					needed[0] = Math.max(needed[0], penetration);
				}
				return true;
			});
			if (needed[0] <= 0.0) {
				return push;
			}
			push += needed[0] + 1.0E-6;
			if (push > maxPush) {
				return -1.0;
			}
		}
		return -1.0;
	}
}
