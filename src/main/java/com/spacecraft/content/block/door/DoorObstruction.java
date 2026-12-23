package com.spacecraft.content.block.door;

import com.spacecraft.grid.GridContext;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.math.ShipTransform;
import com.spacecraft.ship.storage.ShipBlockStorage;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;

/**
 * Obstruction d'une porte qui se ferme (P7_DESIGN §9.2) : les entités du contexte ({@link GridContext#isObstructed} : joueurs,
 * créatures dans le monde ; joueurs attachés à bord), et, pour une porte du monde, les blocs d'un vaisseau engagé dans
 * l'ouverture (une porte de hangar ne se referme pas sur le vaisseau qui la franchit). Le test des vaisseaux est
 * conservateur : un bloc de vaisseau (non vide, avec collision) dans une case locale que touche la boîte de la forme suffit.
 */
public final class DoorObstruction {
	/** Marge retirée de la forme : un vaisseau seulement collé à la porte ne l'obstrue pas. */
	private static final double MARGIN = 1.0E-3;

	private DoorObstruction() {
	}

	/** La forme {@code shape} (relative au bloc de grille {@code gridPos}) est-elle obstruée ? */
	public static boolean obstructed(GridContext context, BlockPos gridPos, VoxelShape shape) {
		if (shape.isEmpty()) {
			return false;
		}
		if (context.isObstructed(gridPos, shape)) {
			return true;
		}
		return !context.isShip() && shipBlockInside(context.level(), shape.move(gridPos));
	}

	/** Marge retirée de chaque côté d'une case de rideau à bord avant le test du monde ({@link #worldInsideShipCell}). */
	private static final double SHIP_CELL_MARGIN = 0.05;

	/**
	 * À bord (porte de hangar à caisson, HANGAR_SHUTTER_DESIGN, décision 2) : un bloc du monde ou d'un autre vaisseau occupe-t-il
	 * l'emplacement monde de la case locale {@code gridPos} ? Test conservateur sur la boîte monde des huit coins de la case réduite
	 * de {@value #SHIP_CELL_MARGIN} (un vaisseau incliné près du terrain peut refuser de fermer, assumé) ; une case dont l'emplacement
	 * touche un chunk non chargé est occupée (R5). Faux hors vaisseau.
	 */
	public static boolean worldInsideShipCell(GridContext context, BlockPos gridPos) {
		if (!context.isShip() || !(context.ship().orElse(null) instanceof ShipEntity ship)) {
			return false;
		}
		Level level = context.level();
		AABB box = ship.getTransform().toWorldAabb(gridPos.getX() + SHIP_CELL_MARGIN, gridPos.getY() + SHIP_CELL_MARGIN,
			gridPos.getZ() + SHIP_CELL_MARGIN, gridPos.getX() + 1.0 - SHIP_CELL_MARGIN, gridPos.getY() + 1.0 - SHIP_CELL_MARGIN,
			gridPos.getZ() + 1.0 - SHIP_CELL_MARGIN);
		if (!level.hasChunksAt(BlockPos.containing(box.minX, box.minY, box.minZ), BlockPos.containing(box.maxX, box.maxY, box.maxZ))) {
			return true;
		}
		if (!level.noBlockCollision(null, box)) {
			return true;
		}
		ShipManager ships = ShipManager.get(level);
		if (ships.size() <= 1 || !ships.anyIntersecting(box)) {
			return false;
		}
		for (ShipEntity other : ships.intersecting(box)) {
			if (other != ship && blocksIn(other, box)) {
				return true;
			}
		}
		return false;
	}

	/** Un bloc d'un vaisseau du niveau chevauche-t-il la forme placée dans le monde ? */
	static boolean shipBlockInside(Level level, VoxelShape placed) {
		ShipManager ships = ShipManager.get(level);
		if (ships.size() == 0) {
			return false;
		}
		for (AABB part : placed.toAabbs()) {
			AABB box = part.deflate(MARGIN);
			if (!ships.anyIntersecting(box)) {
				continue;
			}
			for (ShipEntity ship : ships.intersecting(box)) {
				if (blocksIn(ship, box)) {
					return true;
				}
			}
		}
		return false;
	}

	/** Cases locales touchées par la boîte monde (ses huit coins ramenés au repère du vaisseau) : un bloc avec collision ? */
	private static boolean blocksIn(ShipEntity ship, AABB world) {
		ShipTransform pose = ship.getTransform();
		double minX = Double.POSITIVE_INFINITY;
		double minY = Double.POSITIVE_INFINITY;
		double minZ = Double.POSITIVE_INFINITY;
		double maxX = Double.NEGATIVE_INFINITY;
		double maxY = Double.NEGATIVE_INFINITY;
		double maxZ = Double.NEGATIVE_INFINITY;
		for (int corner = 0; corner < 8; corner++) {
			Vec3 local = pose.toLocal(new Vec3((corner & 1) == 0 ? world.minX : world.maxX, (corner & 2) == 0 ? world.minY : world.maxY,
				(corner & 4) == 0 ? world.minZ : world.maxZ));
			minX = Math.min(minX, local.x);
			minY = Math.min(minY, local.y);
			minZ = Math.min(minZ, local.z);
			maxX = Math.max(maxX, local.x);
			maxY = Math.max(maxY, local.y);
			maxZ = Math.max(maxZ, local.z);
		}
		ShipBlockStorage storage = ship.getStorage();
		int x0 = (int) Math.floor(minX);
		int y0 = (int) Math.floor(minY);
		int z0 = (int) Math.floor(minZ);
		int x1 = (int) Math.floor(maxX);
		int y1 = (int) Math.floor(maxY);
		int z1 = (int) Math.floor(maxZ);
		if ((long) (x1 - x0 + 1) * (y1 - y0 + 1) * (z1 - z0 + 1) > 64) {
			// Boîte d'un bloc : au plus quelques cases ; au-delà, une pose aberrante, prudence.
			return true;
		}
		for (int x = x0; x <= x1; x++) {
			for (int y = y0; y <= y1; y++) {
				for (int z = z0; z <= z1; z++) {
					BlockState state = storage.getBlockState(x, y, z);
					if (!state.isAir() && !state.getCollisionShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO).isEmpty()) {
						return true;
					}
				}
			}
		}
		return false;
	}
}
