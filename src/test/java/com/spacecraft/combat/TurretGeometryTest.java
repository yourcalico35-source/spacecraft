package com.spacecraft.combat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.block.multicell.AutoOrientation;
import com.spacecraft.content.block.multicell.Footprint;
import com.spacecraft.content.block.multicell.MultiCellSpecs;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

/**
 * Géométrie des tourelles ({@link TurretGeometry}), dans toutes les directions que la tête peut prendre et les 24 orientations du socle :
 * un tir part hors de l'empreinte de 3 × 3 × 3 cases, au plus près d'elle ; ni lui, ni la ligne de vue, qui part du bord intérieur de
 * l'empreinte, ni le tir au ras de la tête vers une cible collée ne touchent la collision de la tourelle. Monstres de toutes tailles collés
 * à l'empreinte, visés et tirés. Repère de l'empreinte, repos et pose. Tourelle d'une case : valeurs d'avant.
 */
class TurretGeometryTest {
	private static final double EPS = 1.0e-9;
	private static final Vec3 CENTER = new Vec3(0.5, 0.5, 0.5);
	/** Épaisseur de la dalle du socle. */
	private static final double SLAB = 2.6 / 16.0;
	private static final List<TurretGeometry> SIZED = List.of(TurretGeometry.SIZED_GATLING, TurretGeometry.SIZED_MISSILE);

	/** Enveloppe de l'empreinte posée, case principale en (0, 0, 0). */
	private static AABB envelope(ShapeOrientation orientation) {
		int[] box = MultiCellSpecs.TURRET_3X3X3.footprint().bounds(orientation);
		return new AABB(box[0], box[1], box[2], box[3] + 1.0, box[4] + 1.0, box[5] + 1.0);
	}

	/** Boîtes de collision posées, case principale en (0, 0, 0). */
	private static List<AABB> collision(ShapeOrientation orientation) {
		Footprint footprint = MultiCellSpecs.TURRET_3X3X3.footprint();
		List<AABB> boxes = new ArrayList<>();
		for (int part = 0; part < footprint.parts(); part++) {
			BlockPos cell = footprint.cell(BlockPos.ZERO, orientation, part);
			MultiCellSpecs.TURRET_3X3X3.shape(orientation, part).toAabbs().forEach(box -> boxes.add(box.move(cell)));
		}
		return boxes;
	}

	private interface Shot {
		void check(TurretGeometry geometry, ShapeOrientation orientation, TurretAim.Frame frame, Vec3 offset, Vec3 dir, String where);
	}

	/** Tangage le plus bas d'un tir (degrés) : butée basse, plus la tolérance de tir. */
	private static double lowest(TurretGeometry geometry) {
		return Math.toDegrees(geometry.minPitch()) - (geometry.tubeCount() == 1 ? TurretBlockEntity.FIRE_TOLERANCE_DEGREES
			: TurretBlockEntity.MISSILE_FIRE_TOLERANCE_DEGREES);
	}

	/** Tous les tubes, lacets par 15° et tangages du plus bas ({@link #lowest}) à 90°. */
	private static void everyShot(Iterable<ShapeOrientation> orientations, Shot shot) {
		for (TurretGeometry geometry : SIZED) {
			for (ShapeOrientation orientation : orientations) {
				TurretAim.Frame frame = TurretAim.Frame.of(orientation);
				for (int yaw = -180; yaw < 180; yaw += 15) {
					for (double pitch : new double[] {lowest(geometry), Math.toDegrees(geometry.minPitch()), -30.0, -10.0, 0.0, 10.0, 25.0, 45.0, 60.0, 80.0, 90.0}) {
						TurretAim.Angles angles = new TurretAim.Angles(Math.toRadians(yaw), Math.toRadians(pitch));
						Vec3 dir = TurretAim.directionOf(frame, angles);
						for (int tube = 0; tube < geometry.tubeCount(); tube++) {
							shot.check(geometry, orientation, frame, geometry.tubeOffset(tube, frame, angles.yaw(), dir), dir,
								orientation + ", lacet " + yaw + ", tangage " + pitch + ", tube " + tube);
						}
					}
				}
			}
		}
	}

	@Test
	void shotsLeaveTheFootprint() {
		everyShot(List.of(ShapeOrientation.values()), (geometry, orientation, frame, offset, dir, where) -> {
			AABB box = envelope(orientation);
			Vec3 axis = geometry.pivot(CENTER, frame).add(offset);
			assertTrue(box.contains(axis), where + " : pivot dans l'empreinte");
			double exit = geometry.exit(frame, offset, dir);
			assertTrue(box.inflate(1.0e-6).contains(axis.add(dir.scale(exit))) && !box.contains(axis.add(dir.scale(exit + 1.0e-6))),
				where + " : la sortie est sur l'enveloppe");
			double departure = geometry.departure(frame, offset, dir);
			assertFalse(box.contains(axis.add(dir.scale(departure))), where + " : départ hors de l'empreinte");
			assertEquals(Math.max(geometry.barrelLength(), exit + TurretGeometry.CLEARANCE), departure, EPS, where);
			assertTrue(box.inflate(1.0e-6).contains(axis.add(dir.scale(geometry.sightStart(frame, offset, dir)))), where + " : vue depuis l'empreinte");
		});
	}

	/**
	 * Un tir vers une cible en vue ne rencontre jamais la collision de sa tourelle. Très bas, la direction sort de l'empreinte à travers la
	 * dalle du socle : la ligne de vue s'y arrête, il n'y a pas de tir.
	 */
	@Test
	void shotsNeverTouchTheirOwnTurret() {
		List<ShapeOrientation> mounts = List.of(ShapeOrientation.NORTH_UP, ShapeOrientation.UP_NORTH, ShapeOrientation.NORTH_DOWN);
		for (ShapeOrientation orientation : mounts) {
			List<AABB> boxes = collision(orientation);
			assertTrue(boxes.size() > 20, "collision réduite");
			everyShot(List.of(orientation), (geometry, same, frame, offset, dir, where) -> {
				Vec3 axis = geometry.pivot(CENTER, frame).add(offset);
				Vec3 far = axis.add(dir.scale(6.0));
				Vec3 start = axis.add(dir.scale(geometry.departure(frame, offset, dir)));
				Vec3 sight = axis.add(dir.scale(geometry.sightStart(frame, offset, dir)));
				double height = 0.5 + axis.add(dir.scale(geometry.exit(frame, offset, dir))).subtract(CENTER).dot(frame.up());
				if (height < SLAB) {
					assertTrue(boxes.stream().anyMatch(box -> box.contains(sight) || box.clip(sight, far).isPresent()), where + " : sa dalle la masque");
					return;
				}
				for (AABB box : boxes) {
					assertFalse(box.contains(start) || box.clip(start, far).isPresent(), where + " : tir contre " + box);
					assertFalse(box.contains(sight) || box.clip(sight, far).isPresent(), where + " : vue contre " + box);
					if (geometry.tubeCount() == 1) {
						Vec3 close = axis.add(dir.scale(geometry.closeStart(frame, dir)));
						assertFalse(box.contains(close) || box.clip(close, far).isPresent(), where + " : tir au ras de la tête contre " + box);
					}
				}
			});
		}
	}

	/** Les six tubes convergent : le tir passe par le point visé, à toute distance, sans toucher la tourelle ; canon sur l'axe : inchangé. */
	@Test
	void tubesConvergeOnTheirTarget() {
		List<AABB> boxes = collision(ShapeOrientation.NORTH_UP);
		everyShot(List.of(ShapeOrientation.NORTH_UP), (geometry, orientation, frame, offset, barrel, where) -> {
			for (double distance : new double[] {4.0, 10.0, 60.0, 2000.0}) {
				Vec3 aim = barrel.scale(distance);
				Vec3 dir = geometry.launchDir(offset, barrel, aim);
				if (geometry.tubeCount() == 1) {
					assertEquals(barrel, dir, where);
					continue;
				}
				assertEquals(0.0, aim.subtract(offset).cross(dir).length(), 1.0e-6, where + " : tir par le point visé à " + distance);
				Vec3 pivot = geometry.pivot(CENTER, frame);
				Vec3 start = pivot.add(offset).add(dir.scale(geometry.departure(frame, offset, dir)));
				assertFalse(envelope(orientation).contains(start), where + " : départ hors de l'empreinte à " + distance);
				for (AABB box : boxes) {
					assertFalse(box.contains(start) || box.clip(start, pivot.add(aim)).isPresent(), where + " : tir convergent contre " + box);
				}
			}
		});
		Vec3 north = new Vec3(0.0, 0.0, -1.0);
		assertEquals(north, TurretGeometry.MISSILE.launchDir(new Vec3(0.25, 0.125, 0.0), north, north.scale(5.0)), "ancienne tourelle : tubes parallèles");
	}

	@Test
	void knownDistances() {
		TurretAim.Frame floor = TurretAim.Frame.of(ShapeOrientation.NORTH_UP);
		TurretGeometry gatling = TurretGeometry.SIZED_GATLING;
		assertEquals(0.0, gatling.pivot(CENTER, floor).distanceTo(new Vec3(0.5, 38.0 / 16.0, 0.5)), EPS, "pivot à 38 px du sol");
		assertEquals(1.5, gatling.exit(floor, Vec3.ZERO, new Vec3(0.0, 0.0, -1.0)), EPS, "vers l'avant");
		assertEquals(1.55, gatling.departure(floor, Vec3.ZERO, new Vec3(0.0, 0.0, -1.0)), EPS, "vers l'avant");
		assertEquals(1.5 * Math.sqrt(2.0), gatling.exit(floor, Vec3.ZERO, new Vec3(1.0, 0.0, 1.0).normalize()), EPS, "vers un coin");
		assertEquals(10.0 / 16.0, gatling.exit(floor, Vec3.ZERO, new Vec3(0.0, 1.0, 0.0)), EPS, "vers le haut");
		assertEquals(1.47, gatling.departure(floor, Vec3.ZERO, new Vec3(0.0, 1.0, 0.0)), EPS, "vers le haut : la bouche dépasse déjà");
		TurretGeometry missile = TurretGeometry.SIZED_MISSILE;
		assertEquals(6, missile.tubeCount());
		assertEquals(1, gatling.tubeCount());
		Vec3 left = missile.tubeOffset(0, floor, 0.0, new Vec3(0.0, 0.0, -1.0));
		assertEquals(0.0, left.distanceTo(new Vec3(-1.25, 0.4, 0.0)), EPS, "premier tube, à gauche en haut");
		assertEquals(0.25, missile.exit(floor, left, new Vec3(-1.0, 0.0, 0.0)), EPS, "le décalage du tube compte");
		assertEquals(0.0, missile.tubeOffset(6, floor, 0.0, new Vec3(0.0, 0.0, -1.0)).distanceTo(left), EPS, "à tour de rôle");
	}

	/** Boîtes (largeur, hauteur) des monstres, des plus grands aux plus petits. */
	private enum Monster {
		ZOMBIE(0.6, 1.95), CREEPER(0.6, 1.7), SPIDER(1.4, 0.9), BABY_ZOMBIE(0.49, 0.98), CAVE_SPIDER(0.7, 0.5), SMALL_SLIME(0.52, 0.52),
		SILVERFISH(0.4, 0.3), ENDERMITE(0.4, 0.3);

		final Vec3 half;

		Monster(double width, double height) {
			half = new Vec3(width / 2.0, height / 2.0, width / 2.0);
		}

		/** Demi-taille de la boîte dans la direction (axe du monde) {@code dir}. */
		double half(Vec3 dir) {
			return Math.abs(dir.dot(half));
		}

		/**
		 * Boîte posée sur le plan de la monture {@code frame}, à {@code gap} de la face de l'empreinte tournée vers {@code side}, décalée de
		 * {@code along} le long de cette face.
		 */
		AABB at(TurretAim.Frame frame, Vec3 side, double gap, double along) {
			Vec3 center = CENTER.add(frame.up().scale(half(frame.up()) - 0.5)).add(side.scale(1.5 + half(side) + gap)).add(side.cross(frame.up()).scale(along));
			return new AABB(center.subtract(half), center.add(half));
		}
	}

	/** Point visé sur la boîte {@code box} par la tourelle {@code geometry}, ou null. */
	private static Vec3 aim(TurretGeometry geometry, TurretAim.Frame frame, AABB box) {
		return TurretAim.aimPoint(geometry.pivot(CENTER, frame), frame.up(), Math.toRadians(lowest(geometry)), box.getCenter(), box.inflate(BulletSystem.HIT_MARGIN));
	}

	/**
	 * Monstre collé à l'empreinte, tout le long de ses quatre faces, coins compris, la tourelle au sol, au plafond ou contre un mur : il est
	 * visé, et un tube au moins tire dans sa boîte sans rencontrer la tourelle, d'aussi bas que la tolérance le permet. Le plus petit est à la
	 * limite : 2,5 cm plus près, la gatling le manquerait.
	 */
	@Test
	void monstersAtTheFootAreInReach() {
		for (ShapeOrientation orientation : List.of(ShapeOrientation.NORTH_UP, ShapeOrientation.UP_NORTH, ShapeOrientation.NORTH_DOWN)) {
			TurretAim.Frame frame = TurretAim.Frame.of(orientation);
			List<AABB> boxes = collision(orientation);
			for (TurretGeometry geometry : SIZED) {
				for (Monster monster : Monster.values()) {
					for (Vec3 side : List.of(frame.forward(), frame.right(), frame.forward().scale(-1.0), frame.right().scale(-1.0))) {
						double reach = 1.5 + monster.half(side.cross(frame.up()));
						for (int step = -8; step <= 8; step++) {
							String where = monster + " " + orientation + ", " + geometry.tubeCount() + " tube(s), face " + side + ", décalage " + reach * step / 8.0;
							AABB box = monster.at(frame, side, 0.0, reach * step / 8.0);
							Vec3 point = aim(geometry, frame, box);
							assertNotNull(point, where + " : pas visé");
							assertTrue(box.inflate(BulletSystem.HIT_MARGIN + 1.0e-6).contains(point), where + " : visé hors de sa boîte");
							assertTrue(clearShot(geometry, frame, boxes, point), where + " : aucun tir libre");
						}
					}
				}
			}
		}
		TurretAim.Frame floor = TurretAim.Frame.of(ShapeOrientation.NORTH_UP);
		assertNotNull(aim(TurretGeometry.SIZED_GATLING, floor, Monster.SILVERFISH.at(floor, floor.forward(), -0.024, 0.0)), "poisson d'argent à 1,676 m");
		assertNull(aim(TurretGeometry.SIZED_GATLING, floor, Monster.SILVERFISH.at(floor, floor.forward(), -0.026, 0.0)), "poisson d'argent à 1,674 m");
	}

	/** Un tube au moins tire vers {@code point} d'un départ devant lui, sans rencontrer la collision {@code boxes} de la tourelle. */
	private static boolean clearShot(TurretGeometry geometry, TurretAim.Frame frame, List<AABB> boxes, Vec3 point) {
		Vec3 pivot = geometry.pivot(CENTER, frame);
		TurretAim.Angles head = TurretAim.clamp(TurretAim.anglesOf(frame, point.subtract(pivot)), geometry.minPitch());
		Vec3 barrel = TurretAim.directionOf(frame, head);
		for (int tube = 0; tube < geometry.tubeCount(); tube++) {
			Vec3 axis = pivot.add(geometry.tubeOffset(tube, frame, head.yaw(), barrel));
			Vec3 toPoint = point.subtract(axis);
			Vec3 dir = toPoint.normalize();
			double departure = geometry.departure(frame, axis.subtract(pivot), dir);
			Vec3 start = axis.add(dir.scale(departure));
			if (toPoint.length() > departure && boxes.stream().noneMatch(box -> box.contains(start) || box.clip(start, point).isPresent())) {
				return true;
			}
		}
		return false;
	}

	/** Point visé : le centre tant qu'il est à portée, puis là où la ligne la plus basse traverse la boîte ; rien juste dessous, ni sans boîte. */
	@Test
	void aimPointFollowsTheLowestLine() {
		Vec3 up = new Vec3(0.0, 1.0, 0.0);
		double lowest = Math.toRadians(-45.0);
		AABB box = new AABB(3.0, -4.0, -0.5, 4.0, -3.0, 0.5);
		AABB higher = box.move(0.0, 0.01, 0.0);
		assertEquals(higher.getCenter(), TurretAim.aimPoint(Vec3.ZERO, up, lowest, higher.getCenter(), higher), "centre au-dessus de −45°");
		AABB lower = box.move(0.0, -0.5, 0.0);
		assertEquals(0.0, TurretAim.aimPoint(Vec3.ZERO, up, lowest, lower.getCenter(), lower).distanceTo(new Vec3(3.75, -3.75, 0.0)), 1.0e-9, "milieu de la traversée");
		AABB missed = box.move(0.0, -1.1, 0.0);
		assertNull(TurretAim.aimPoint(Vec3.ZERO, up, lowest, missed.getCenter(), missed), "la ligne passe au-dessus");
		assertNull(TurretAim.aimPoint(Vec3.ZERO, up, lowest, lower.getCenter(), null), "centre seul");
		AABB under = new AABB(-0.5, -4.0, -0.5, 0.5, -3.0, 0.5);
		assertNull(TurretAim.aimPoint(Vec3.ZERO, up, lowest, under.getCenter(), under), "juste dessous");
	}

	/** Boîte de la tête : celle de la collision du socle ; une cible montée dessus est hors d'elle, tirée d'un point libre. */
	@Test
	void closeShotsStartFromTheHeadBox() {
		TurretAim.Frame floor = TurretAim.Frame.of(ShapeOrientation.NORTH_UP);
		TurretGeometry gatling = TurretGeometry.SIZED_GATLING;
		assertEquals(6.0 / 16.0 + TurretGeometry.CLEARANCE, gatling.closeStart(floor, new Vec3(0.0, 1.0, 0.0)), EPS, "vers le haut");
		assertEquals(14.0 / 16.0 + TurretGeometry.CLEARANCE, gatling.closeStart(floor, new Vec3(1.0, 0.0, 0.0)), EPS, "vers le côté");
		List<AABB> boxes = collision(ShapeOrientation.NORTH_UP);
		assertEquals(44.0 / 16.0, boxes.stream().mapToDouble(box -> box.maxY).max().orElseThrow(), 1.0e-6, "haut de la tête");
	}

	/** Tourelle d'une case : pivot, bouche et tubes d'avant ; tout part de la bouche ; butée basse à −10°. */
	@Test
	void oneCaseTurretsKeepTheirMuzzle() {
		TurretAim.Frame floor = TurretAim.Frame.of(Direction.UP, 0);
		Vec3 north = new Vec3(0.0, 0.0, -1.0);
		for (TurretGeometry geometry : List.of(TurretGeometry.GATLING, TurretGeometry.MISSILE)) {
			assertEquals(0.0, geometry.pivot(CENTER, floor).distanceTo(new Vec3(0.5, 1.0 + 5.0 / 16.0, 0.5)), EPS);
			assertEquals(geometry.barrelLength(), geometry.departure(floor, Vec3.ZERO, north), EPS);
			assertEquals(geometry.barrelLength(), geometry.sightStart(floor, Vec3.ZERO, north), EPS);
			assertEquals(-10.0, Math.toDegrees(geometry.minPitch()), EPS);
		}
		assertEquals(1.0, TurretGeometry.GATLING.barrelLength(), EPS);
		assertEquals(0.6, TurretGeometry.MISSILE.barrelLength(), EPS);
		double[][] before = {{-0.25, 0.125}, {0.0, 0.125}, {0.25, 0.125}, {-0.25, -0.125}, {0.0, -0.125}, {0.25, -0.125}};
		for (int tube = 0; tube < before.length; tube++) {
			assertEquals(0.0, TurretGeometry.MISSILE.tubeOffset(tube, floor, 0.0, north).distanceTo(new Vec3(before[tube][0], before[tube][1], 0.0)), EPS, "tube " + tube);
		}
	}

	/**
	 * Repère d'une empreinte : direct, monture au haut du modèle. Pose : monture sur la face cliquée, pleine ou non, et canon au repos comme
	 * la tourelle d'une case (sens du regard au sol et au plafond, vers le haut au mur) ; bloc remplacé : au sol.
	 */
	@Test
	void footprintFrameAndPlacement() {
		for (ShapeOrientation orientation : ShapeOrientation.values()) {
			TurretAim.Frame frame = TurretAim.Frame.of(orientation);
			assertEquals(orientation.up().getUnitVec3(), frame.up());
			assertEquals(orientation.north().getUnitVec3(), frame.forward());
			assertEquals(0.0, frame.right().cross(frame.up()).add(frame.forward()).length(), EPS, orientation + " : base directe");
		}
		for (Direction clicked : Direction.values()) {
			for (Direction look : Direction.Plane.HORIZONTAL) {
				for (Direction support : new Direction[] {clicked, null}) {
					TurretAim.Frame frame = TurretAim.Frame.of(AutoOrientation.MOUNT_OUT.orientation(look, look, support, clicked));
					assertEquals(clicked.getUnitVec3(), frame.up(), "monture sur la face cliquée");
					assertEquals((clicked.getAxis().isVertical() ? look : Direction.UP).getUnitVec3(), frame.forward(), "canon au repos, " + clicked);
					if (clicked.getAxis().isHorizontal()) {
						assertEquals(TurretAim.Frame.of(clicked).forward(), frame.forward(), "comme l'ancienne au mur");
					}
				}
			}
			assertEquals(ShapeOrientation.NORTH_UP, AutoOrientation.MOUNT_OUT.orientation(Direction.NORTH, clicked), "bloc remplacé : au sol");
		}
	}
}
