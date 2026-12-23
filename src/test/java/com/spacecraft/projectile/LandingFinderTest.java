package com.spacecraft.projectile;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.ship.ShipRaycast;
import com.spacecraft.ship.attach.AttachFrames;
import com.spacecraft.ship.attach.ShipLocalCollider;
import com.spacecraft.ship.storage.ShipBlockStorage;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Place d'arrivée de la perle (docs/PROJECTILES_DESIGN.md §5) : boîte fermée touchée de l'extérieur (place dehors) ou de
 * l'intérieur (place dedans) ; mur, plafond, pont ; aucune place (null). Cadre non tourné : boîte du monde = boîte locale.
 */
class LandingFinderTest {
	private static final double WIDTH = 0.6;
	private static final double HEIGHT = 1.8;
	private static final double CROUCH = 1.5;

	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	/** Tests de place sur les seuls blocs du stockage (cadre = monde). */
	private record StorageSpace(ShipBlockStorage storage) implements LandingFinder.Space {
		@Override
		public boolean isFree(Vec3 feet, double height, boolean frameAligned) {
			return ShipLocalCollider.isFree(storage, AttachFrames.box((float) WIDTH, (float) height, feet));
		}

		@Override
		public boolean clearPath(Vec3 from, Vec3 to) {
			return from.distanceToSqr(to) < 1.0e-12 || ShipRaycast.clipLocalColliders(storage, from, to, false) == null;
		}

		@Override
		public boolean isReachable(Vec3 feet, double height, boolean frameAligned) {
			return true;
		}
	}

	private static ShipBlockStorage hollow(int size) {
		ShipBlockStorage storage = new ShipBlockStorage();
		for (BlockPos pos : BlockPos.betweenClosed(BlockPos.ZERO, new BlockPos(size - 1, size - 1, size - 1))) {
			if (pos.getX() == 0 || pos.getY() == 0 || pos.getZ() == 0 || pos.getX() == size - 1 || pos.getY() == size - 1 || pos.getZ() == size - 1) {
				storage.setBlockState(pos, Blocks.STONE.defaultBlockState());
			}
		}
		return storage;
	}

	private static LandingFinder.Landing find(ShipBlockStorage storage, Vec3 hit, Direction face, Vec3 direction, Vec3 start) {
		return LandingFinder.find(new LandingFinder.Request(hit, face, direction.normalize(), start, new Quaterniond(), WIDTH, HEIGHT, CROUCH),
			new StorageSpace(storage));
	}

	private static AABB standing(LandingFinder.Landing landing) {
		return AttachFrames.box((float) WIDTH, (float) (landing.crouching() ? CROUCH : HEIGHT), landing.feet());
	}

	@Test
	void closedBoxHitFromOutsideLandsOutside() {
		ShipBlockStorage box = hollow(5);
		LandingFinder.Landing landing = find(box, new Vec3(5.0, 2.6, 2.5), Direction.EAST, new Vec3(-1.0, -0.1, 0.0), new Vec3(6.4, 2.7, 2.5));
		assertNotNull(landing);
		assertFalse(landing.deck());
		assertFalse(landing.crouching());
		AABB player = standing(landing);
		assertTrue(player.minX >= 5.0, "devant la face est, dehors : " + player);
		assertEquals(5.0 + WIDTH / 2.0 + 1.0e-3, landing.feet().x, 1.0e-9, "au contact de la face");
		assertFalse(player.intersects(new AABB(1, 1, 1, 4, 4, 4)), "jamais dans la cabine");
	}

	@Test
	void closedBoxHitFromInsideLandsInside() {
		ShipBlockStorage box = hollow(5);
		LandingFinder.Landing landing = find(box, new Vec3(4.0, 2.6, 2.5), Direction.WEST, new Vec3(1.0, 0.0, 0.0), new Vec3(2.8, 2.6, 2.5));
		assertNotNull(landing);
		AABB player = standing(landing);
		assertTrue(new AABB(1, 1, 1, 4, 4, 4).contains(player.getCenter()) && player.minY >= 1.0 && player.maxX <= 4.0,
			"dans la cabine, devant la paroi intérieure : " + player);
	}

	@Test
	void ceilingHitFromBelowLandsBelow() {
		ShipBlockStorage slab = new ShipBlockStorage();
		for (int x = 0; x < 4; x++) {
			for (int z = 0; z < 4; z++) {
				slab.setBlockState(new BlockPos(x, 0, z), Blocks.STONE.defaultBlockState());
			}
		}
		LandingFinder.Landing landing = find(slab, new Vec3(1.5, 0.0, 1.5), Direction.DOWN, new Vec3(0.0, 1.0, 0.0), new Vec3(1.5, -1.2, 1.5));
		assertNotNull(landing);
		assertEquals(-HEIGHT - 1.0e-3, landing.feet().y, 1.0e-9, "sous le plafond, tête contre lui");
	}

	@Test
	void deckHitLandsOnDeck() {
		ShipBlockStorage slab = new ShipBlockStorage();
		for (int x = 0; x < 4; x++) {
			for (int z = 0; z < 4; z++) {
				slab.setBlockState(new BlockPos(x, 0, z), Blocks.STONE.defaultBlockState());
			}
		}
		LandingFinder.Landing landing = find(slab, new Vec3(1.5, 1.0, 2.0), Direction.UP, new Vec3(0.3, -1.0, 0.0), new Vec3(1.1, 2.4, 2.0));
		assertNotNull(landing);
		assertTrue(landing.deck(), "pont : boîte du cadre, le lanceur y sera attaché");
		assertEquals(1.0 + 1.0e-3, landing.feet().y, 1.0e-9);
		assertEquals(1.5, landing.feet().x, 1.0e-9);
	}

	@Test
	void lowRoomGivesCrouchingPlace() {
		// Plancher de sable des âmes (collision de 14/16) et plafond en dalles hautes : 1,625 de hauteur libre ; debout (1,8) ne passe
		// pas, accroupi (1,5) oui.
		ShipBlockStorage room = new ShipBlockStorage();
		for (int x = -3; x < 4; x++) {
			for (int z = -3; z < 4; z++) {
				room.setBlockState(new BlockPos(x, 0, z), Blocks.SOUL_SAND.defaultBlockState());
				room.setBlockState(new BlockPos(x, 2, z), Blocks.SMOOTH_STONE_SLAB.defaultBlockState()
					.setValue(net.minecraft.world.level.block.SlabBlock.TYPE, net.minecraft.world.level.block.state.properties.SlabType.TOP));
			}
		}
		LandingFinder.Landing landing = find(room, new Vec3(0.5, 0.875, 0.5), Direction.UP, new Vec3(0.0, -1.0, 0.0), new Vec3(0.5, 2.0, 0.5));
		assertNotNull(landing);
		assertTrue(landing.crouching(), "accroupi");
		assertTrue(landing.deck());
	}

	@Test
	void noRoomNoLanding() {
		// Tunnel d'un bloc de section, fermé au bout : aucune boîte de joueur n'y entre.
		ShipBlockStorage solid = new ShipBlockStorage();
		for (BlockPos pos : BlockPos.betweenClosed(new BlockPos(0, -1, -1), new BlockPos(6, 1, 1))) {
			if (!(pos.getY() == 0 && pos.getZ() == 0 && pos.getX() < 6)) {
				solid.setBlockState(pos.immutable(), Blocks.STONE.defaultBlockState());
			}
		}
		assertNull(find(solid, new Vec3(6.0, 0.5, 0.5), Direction.WEST, new Vec3(1.0, 0.0, 0.0), new Vec3(4.6, 0.5, 0.5)), "aucune place");
	}

	@Test
	void pathMustNotCrossAWall() {
		// Paroi fine entre l'impact et le départ : le recul le long du chemin et le départ sont de l'autre côté, refusés.
		ShipBlockStorage storage = new ShipBlockStorage();
		for (int y = -3; y < 4; y++) {
			for (int z = -3; z < 4; z++) {
				storage.setBlockState(new BlockPos(0, y, z), Blocks.STONE.defaultBlockState());
				storage.setBlockState(new BlockPos(3, y, z), Blocks.STONE.defaultBlockState());
			}
		}
		// Impact sur la face est du mur x = 0 ; l'espace entre les murs (x de 1 à 3) est assez large pour une boîte.
		LandingFinder.Landing landing = find(storage, new Vec3(1.0, 0.5, 0.5), Direction.EAST, new Vec3(-1.0, 0.0, 0.0), new Vec3(5.0, 0.5, 0.5));
		assertNotNull(landing);
		assertTrue(landing.feet().x > 1.0 && landing.feet().x < 3.0, "entre les murs, du côté de l'impact : " + landing.feet());
	}

	/** Une place libre que l'appelant juge injoignable ({@code isReachable} faux : coque fermée) n'est jamais gardée. */
	@Test
	void unreachablePlacesAreNeverKept() {
		ShipBlockStorage box = hollow(7);
		StorageSpace free = new StorageSpace(box);
		LandingFinder.Space closed = new LandingFinder.Space() {
			@Override
			public boolean isFree(Vec3 feet, double height, boolean frameAligned) {
				return free.isFree(feet, height, frameAligned);
			}

			@Override
			public boolean clearPath(Vec3 from, Vec3 to) {
				return free.clearPath(from, to);
			}

			@Override
			public boolean isReachable(Vec3 feet, double height, boolean frameAligned) {
				return false;
			}
		};
		LandingFinder.Request request = new LandingFinder.Request(new Vec3(3.5, 1.0, 3.5), Direction.UP, new Vec3(0.0, -1.0, 0.0), new Vec3(3.5, 2.4, 3.5),
			new Quaterniond(), WIDTH, HEIGHT, CROUCH);
		assertNotNull(LandingFinder.find(request, free), "cas mal construit : place libre sur le plancher intérieur");
		assertNull(LandingFinder.find(request, closed));
	}
}
