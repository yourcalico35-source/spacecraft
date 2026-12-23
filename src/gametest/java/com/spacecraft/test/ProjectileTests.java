package com.spacecraft.test;

import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.attach.ServerShipAttachments;
import com.spacecraft.ship.math.ShipTransform;
import com.spacecraft.ship.storage.ShipBlockStorage;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.projectile.arrow.Arrow;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix3d;
import org.jspecify.annotations.Nullable;

/** Aides communes des GameTests des projectiles vanilla contre les coques (docs/PROJECTILES_DESIGN.md). */
final class ProjectileTests {
	/** Gravité des vaisseaux coupée, lot seul (flèches, perles et boules de feu n'atteignent pas les autres lots). */
	static final String ENV = "spacecraft-test:projectiles";
	/** Lot seul des mesures de coût. */
	static final String PERF = "spacecraft-test:projectiles_perf";
	/** Lot seul sans aucun vaisseau : tous les appels sortent par le chemin rapide. */
	static final String NO_SHIPS = "spacecraft-test:projectiles_no_ships";
	/** Lot seul du coût des arrivées des perles (compteur global de {@code PearlLandings}). */
	static final String PEARL_PERF = "spacecraft-test:projectiles_pearl_perf";
	/** Lot seul des cases prises au budget par une arrivée de perle (compteur global de {@code PearlLandings}). */
	static final String PEARL_CELLS = "spacecraft-test:projectiles_pearl_cells";
	/** Lot seul du coût d'un tick d'arrivées de perles en rafale (compteur global de {@code PearlLandings}). */
	static final String PEARL_BURST = "spacecraft-test:projectiles_pearl_burst";
	/** Règle {@code mob_griefing} fausse (rendue au démontage). */
	static final String NO_GRIEFING = "spacecraft-test:projectiles_no_griefing";
	/** Zone de test de 16 × 8 × 16. */
	static final String WIDE = TopologyTests.WIDE;
	/** 32 × 10 × 32 : un peu plus de hauteur pour un vaisseau qui monte. */
	static final String ROOMY = LoadAuditGameTests.ROOMY;
	/** Zone de 72 × 8 × 12 ({@code data/spacecraft-test/gametest/structure/empty_72x8x12.snbt}) : tunnel de 60 blocs entier dedans. */
	static final String LONG = "spacecraft-test:empty_72x8x12";
	/** Vitesse d'une flèche d'arc bandé à fond (blocs par tick). */
	static final float BOW_SPEED = 3.0F;

	private ProjectileTests() {
	}

	/** Boîte creuse {@code size}³ d'armure légère : parois d'un bloc, intérieur {@code (size − 2)}³ d'air. */
	static ShipBlockStorage hollowBox(int size) {
		ShipBlockStorage storage = new ShipBlockStorage();
		for (BlockPos pos : BlockPos.betweenClosed(BlockPos.ZERO, new BlockPos(size - 1, size - 1, size - 1))) {
			boolean wall = pos.getX() == 0 || pos.getY() == 0 || pos.getZ() == 0 || pos.getX() == size - 1 || pos.getY() == size - 1
				|| pos.getZ() == size - 1;
			if (wall) {
				storage.setBlockState(pos, TopologyTests.armor());
			}
		}
		return storage;
	}

	/** Intérieur d'air de la boîte creuse, repère local. */
	static AABB interior(int size) {
		return new AABB(1.0, 1.0, 1.0, size - 1.0, size - 1.0, size - 1.0);
	}

	/** Boîte creuse {@code size}³ posée au point relatif {@code origin}. */
	static ShipEntity hollowShip(GameTestHelper helper, int size, BlockPos origin) {
		return TopologyTests.spawn(helper, hollowBox(size), origin);
	}

	/** Joueur fictif en survie attaché au vaisseau, pieds locaux {@code feet}, regard local {@code yaw}. */
	static ServerPlayer attachedPlayer(GameTestHelper helper, ShipEntity ship, Vec3 feet, float yaw) {
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		helper.assertTrue(ServerShipAttachments.serverAttach(player, ship, feet, yaw, 0.0F), "attache du joueur refusée en " + feet);
		return player;
	}

	/**
	 * Joueur fictif en survie posé dans le monde aux pieds {@code feet} (monde), sans téléportation (aucune confirmation attendue,
	 * comme {@code HullGuardGameTests.place}).
	 */
	static ServerPlayer worldPlayer(GameTestHelper helper, Vec3 feet, float yaw, float pitch) {
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		player.snapTo(feet.x, feet.y, feet.z, yaw, pitch);
		return player;
	}

	static void remove(GameTestHelper helper, ServerPlayer player) {
		helper.getLevel().getServer().getPlayerList().remove(player);
	}

	/** Flèche sans tireur partie de {@code from} (monde) vers {@code direction}, à {@code speed} blocs par tick, sans dispersion. */
	static Arrow arrow(GameTestHelper helper, Vec3 from, Vec3 direction, float speed) {
		Arrow arrow = new Arrow(helper.getLevel(), from.x, from.y, from.z, new ItemStack(Items.ARROW), null);
		arrow.shoot(direction.x, direction.y, direction.z, speed, 0.0F);
		helper.assertTrue(helper.getLevel().addFreshEntity(arrow), "ajout de la flèche");
		return arrow;
	}

	/**
	 * Vrai si la boîte monde {@code box} recoupe un bloc du vaisseau à sa pose courante, au sens exact : boîte monde contre cube
	 * tourné (axes séparateurs), contacts de surface exclus à {@code 1e-7} près. Les formes de collision sont des cubes pleins
	 * pour l'armure des tests.
	 */
	static boolean touchesShipBlocks(ShipEntity ship, AABB box) {
		ShipTransform pose = ship.getTransform();
		ShipBlockStorage storage = ship.getStorage();
		BoundingBox bounds = storage.bounds();
		if (bounds == null) {
			return false;
		}
		AABB local = pose.toLocalAabb(box);
		AABB shrunk = box.deflate(1.0e-7);
		Matrix3d r = pose.rotation().get(new Matrix3d());
		for (int x = Math.max(bounds.minX(), Mth.floor(local.minX)); x <= Math.min(bounds.maxX(), Mth.floor(local.maxX)); x++) {
			for (int y = Math.max(bounds.minY(), Mth.floor(local.minY)); y <= Math.min(bounds.maxY(), Mth.floor(local.maxY)); y++) {
				for (int z = Math.max(bounds.minZ(), Mth.floor(local.minZ)); z <= Math.min(bounds.maxZ(), Mth.floor(local.maxZ)); z++) {
					if (!storage.getBlockState(x, y, z).isAir() && cubeIntersects(pose, r, x, y, z, shrunk)) {
						return true;
					}
				}
			}
		}
		return false;
	}

	/** Le cube local {@code [x, x+1]×[y, y+1]×[z, z+1]}, tourné par la pose, recoupe-t-il la boîte monde ? (15 axes séparateurs.) */
	private static boolean cubeIntersects(ShipTransform pose, Matrix3d r, int x, int y, int z, AABB box) {
		Vec3 cubeCenter = pose.toWorld(new Vec3(x + 0.5, y + 0.5, z + 0.5));
		Vec3 boxCenter = box.getCenter();
		double[] boxHalf = {(box.maxX - box.minX) / 2.0, (box.maxY - box.minY) / 2.0, (box.maxZ - box.minZ) / 2.0};
		Vec3[] cubeAxes = {new Vec3(r.m00, r.m01, r.m02), new Vec3(r.m10, r.m11, r.m12), new Vec3(r.m20, r.m21, r.m22)};
		Vec3[] worldAxes = {new Vec3(1, 0, 0), new Vec3(0, 1, 0), new Vec3(0, 0, 1)};
		Vec3 d = cubeCenter.subtract(boxCenter);
		Vec3[] axes = new Vec3[15];
		int n = 0;
		for (Vec3 a : worldAxes) {
			axes[n++] = a;
		}
		for (Vec3 a : cubeAxes) {
			axes[n++] = a;
		}
		for (Vec3 a : worldAxes) {
			for (Vec3 b : cubeAxes) {
				axes[n++] = a.cross(b);
			}
		}
		for (Vec3 axis : axes) {
			double length = axis.length();
			if (length < 1.0e-9) {
				continue;
			}
			Vec3 u = axis.scale(1.0 / length);
			double boxRadius = boxHalf[0] * Math.abs(u.x) + boxHalf[1] * Math.abs(u.y) + boxHalf[2] * Math.abs(u.z);
			double cubeRadius = 0.5 * (Math.abs(u.dot(cubeAxes[0])) + Math.abs(u.dot(cubeAxes[1])) + Math.abs(u.dot(cubeAxes[2])));
			if (Math.abs(d.dot(u)) >= boxRadius + cubeRadius) {
				return false;
			}
		}
		return true;
	}

	/** Vrai si la boîte monde recoupe l'intérieur (local) de la boîte creuse {@code size}³, au sens conservatif. */
	static boolean inInterior(ShipEntity ship, AABB box, int size) {
		return ship.getTransform().toLocalAabb(box).intersects(interior(size).deflate(1.0e-3));
	}

	/** Premier vaisseau de la liste dont la boîte monde du joueur recoupe un bloc, ou null. */
	static @Nullable ShipEntity firstTouched(AABB box, ShipEntity... ships) {
		for (ShipEntity ship : ships) {
			if (!ship.isRemoved() && touchesShipBlocks(ship, box)) {
				return ship;
			}
		}
		return null;
	}
}
