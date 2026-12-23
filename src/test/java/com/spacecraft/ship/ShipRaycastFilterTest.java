package com.spacecraft.ship;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import com.spacecraft.ship.storage.ShipBlockStorage;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Surcharge filtrée du lancer de rayon local (caméra, lot 5 : visibilité du halo) : les blocs refusés par le filtre sont
 * traversés ({@code !canOcclude()} : vitres), le premier bloc accepté arrête le rayon ; sans filtre, comportement inchangé.
 */
class ShipRaycastFilterTest {
	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	/** Vitre en x = 0, pierre en x = 2, sur l'axe y = z = 0. */
	private static ShipBlockStorage glassThenStone() {
		ShipBlockStorage storage = new ShipBlockStorage();
		storage.setBlockState(new BlockPos(0, 0, 0), Blocks.GLASS.defaultBlockState());
		storage.setBlockState(new BlockPos(2, 0, 0), Blocks.STONE.defaultBlockState());
		return storage;
	}

	@Test
	void unfilteredStopsAtTheGlass() {
		ShipRaycast.LocalHit hit = ShipRaycast.clipLocal(glassThenStone(), new Vec3(-3.0, 0.5, 0.5), new Vec3(6.0, 0.5, 0.5));
		assertNotNull(hit);
		assertEquals(new BlockPos(0, 0, 0), hit.pos(), "sans filtre : la vitre arrête le rayon");
	}

	@Test
	void occludingFilterCrossesTheGlass() {
		ShipRaycast.LocalHit hit = ShipRaycast.clipLocal(glassThenStone(), new Vec3(-3.0, 0.5, 0.5), new Vec3(6.0, 0.5, 0.5),
			BlockBehaviour.BlockStateBase::canOcclude);
		assertNotNull(hit);
		assertEquals(new BlockPos(2, 0, 0), hit.pos(), "filtre « occultant » : la vitre est traversée, la pierre arrête le rayon");
		assertEquals(2.0, hit.location().x, 1.0e-9);
	}

	@Test
	void onlyGlassOnTheWayIsAMiss() {
		ShipBlockStorage storage = new ShipBlockStorage();
		storage.setBlockState(new BlockPos(0, 0, 0), Blocks.GLASS.defaultBlockState());
		storage.setBlockState(new BlockPos(1, 0, 0), Blocks.GLASS_PANE.defaultBlockState());
		assertNull(ShipRaycast.clipLocal(storage, new Vec3(-3.0, 0.5, 0.5), new Vec3(6.0, 0.5, 0.5), BlockBehaviour.BlockStateBase::canOcclude),
			"que des vitres : aucun bloc occultant touché");
	}
}
