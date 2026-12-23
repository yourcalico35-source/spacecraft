package com.spacecraft.content.item;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashMap;
import java.util.Map;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.DoublePlantBlock;
import net.minecraft.world.level.block.piston.PistonBaseBlock;
import net.minecraft.world.level.block.piston.PistonHeadBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BedPart;
import net.minecraft.world.level.block.state.properties.ChestType;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Case principale des blocs vanilla de deux cases pour les foreuses ({@link DrillRules#mainCell}, {@link DrillRules#partnerCell}) :
 * la case qui porte le butin est celle qu'on casse, la partenaire part sans butin par la mise à jour vanilla. Porte et plante
 * haute : moitié basse ; lit : tête ; piston sorti : socle. Une demi-case orpheline, comme un bloc d'une case, est sa propre case
 * principale. Blocs dont la casse touche une case voisine ({@link DrillRules#spansCells}).
 */
class DrillRulesTest {
	private static final BlockPos LOWER = new BlockPos(3, 64, -2);
	private static final BlockPos UPPER = LOWER.above();

	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	/** Monde de test : les cases données, de l'air ailleurs. */
	private static final class World {
		final Map<BlockPos, BlockState> blocks = new HashMap<>();

		World with(BlockPos pos, BlockState state) {
			blocks.put(pos, state);
			return this;
		}

		BlockState get(BlockPos pos) {
			return blocks.getOrDefault(pos, Blocks.AIR.defaultBlockState());
		}
	}

	@Test
	void doorMainCellIsTheLowerHalf() {
		BlockState lower = Blocks.IRON_DOOR.defaultBlockState().setValue(DoorBlock.HALF, DoubleBlockHalf.LOWER);
		BlockState upper = lower.setValue(DoorBlock.HALF, DoubleBlockHalf.UPPER);
		World world = new World().with(LOWER, lower).with(UPPER, upper);
		assertEquals(LOWER, DrillRules.mainCell(upper, UPPER, world::get), "moitié haute → moitié basse");
		assertEquals(LOWER, DrillRules.mainCell(lower, LOWER, world::get), "moitié basse : elle-même");
		assertEquals(UPPER, DrillRules.partnerCell(lower, LOWER, world::get), "partenaire de la moitié basse");
		assertEquals(LOWER, DrillRules.partnerCell(upper, UPPER, world::get), "partenaire de la moitié haute");
	}

	@Test
	void bedMainCellIsTheHead() {
		BlockState foot = Blocks.BED.red().defaultBlockState().setValue(BedBlock.FACING, Direction.EAST).setValue(BedBlock.PART, BedPart.FOOT);
		BlockState head = foot.setValue(BedBlock.PART, BedPart.HEAD);
		BlockPos footPos = LOWER;
		BlockPos headPos = LOWER.east();
		World world = new World().with(footPos, foot).with(headPos, head);
		assertEquals(headPos, DrillRules.mainCell(foot, footPos, world::get), "pied → tête");
		assertEquals(headPos, DrillRules.mainCell(head, headPos, world::get), "tête : elle-même");
		assertEquals(footPos, DrillRules.partnerCell(head, headPos, world::get), "partenaire de la tête");
		assertEquals(headPos, DrillRules.partnerCell(foot, footPos, world::get), "partenaire du pied");
	}

	@Test
	void tallFlowerMainCellIsTheLowerHalf() {
		BlockState lower = Blocks.SUNFLOWER.defaultBlockState().setValue(DoublePlantBlock.HALF, DoubleBlockHalf.LOWER);
		BlockState upper = lower.setValue(DoublePlantBlock.HALF, DoubleBlockHalf.UPPER);
		World world = new World().with(LOWER, lower).with(UPPER, upper);
		assertEquals(LOWER, DrillRules.mainCell(upper, UPPER, world::get));
		assertEquals(UPPER, DrillRules.partnerCell(lower, LOWER, world::get));
	}

	@Test
	void extendedPistonHeadMainCellIsTheBase() {
		BlockState base = Blocks.STICKY_PISTON.defaultBlockState().setValue(PistonBaseBlock.FACING, Direction.UP).setValue(PistonBaseBlock.EXTENDED, true);
		BlockState head = Blocks.PISTON_HEAD.defaultBlockState().setValue(PistonHeadBlock.FACING, Direction.UP);
		World world = new World().with(LOWER, base).with(UPPER, head);
		assertEquals(LOWER, DrillRules.mainCell(head, UPPER, world::get), "tête → socle");
		assertEquals(LOWER, DrillRules.mainCell(base, LOWER, world::get), "socle : lui-même");
		assertEquals(UPPER, DrillRules.partnerCell(base, LOWER, world::get), "partenaire du socle sorti");
		assertEquals(LOWER, DrillRules.partnerCell(head, UPPER, world::get), "partenaire de la tête");
		// Socle rentré : pas de partenaire ; tête d'une autre orientation : orpheline.
		BlockState retracted = base.setValue(PistonBaseBlock.EXTENDED, false);
		assertNull(DrillRules.partnerCell(retracted, LOWER, new World().with(LOWER, retracted).with(UPPER, head)::get));
		BlockState sideways = head.setValue(PistonHeadBlock.FACING, Direction.NORTH);
		assertEquals(UPPER, DrillRules.mainCell(sideways, UPPER, new World().with(LOWER, base).with(UPPER, sideways)::get));
	}

	@Test
	void orphanHalfIsItsOwnMainCell() {
		BlockState upper = Blocks.OAK_DOOR.defaultBlockState().setValue(DoorBlock.HALF, DoubleBlockHalf.UPPER);
		World alone = new World().with(UPPER, upper);
		assertEquals(UPPER, DrillRules.mainCell(upper, UPPER, alone::get), "moitié haute sans moitié basse");
		assertNull(DrillRules.partnerCell(upper, UPPER, alone::get));
		// Moitié basse d'une autre porte sous elle : pas sa partenaire.
		World mixed = new World().with(UPPER, upper).with(LOWER, Blocks.IRON_DOOR.defaultBlockState().setValue(DoorBlock.HALF, DoubleBlockHalf.LOWER));
		assertEquals(UPPER, DrillRules.mainCell(upper, UPPER, mixed::get), "autre porte en dessous");
		BlockState foot = Blocks.BED.red().defaultBlockState().setValue(BedBlock.PART, BedPart.FOOT);
		assertEquals(LOWER, DrillRules.mainCell(foot, LOWER, new World().with(LOWER, foot)::get), "pied de lit sans tête");
	}

	@Test
	void singleBlockIsItsOwnMainCell() {
		BlockState stone = Blocks.STONE.defaultBlockState();
		World world = new World().with(LOWER, stone).with(UPPER, stone);
		assertEquals(LOWER, DrillRules.mainCell(stone, LOWER, world::get));
		assertNull(DrillRules.partnerCell(stone, LOWER, world::get));
		BlockState chest = Blocks.CHEST.defaultBlockState();
		assertEquals(LOWER, DrillRules.mainCell(chest, LOWER, new World().with(LOWER, chest)::get), "coffre : chaque moitié pour elle-même");
	}

	/**
	 * Blocs dont la casse lit ou modifie une case voisine ({@link DrillRules#spansCells}, revue I2 : lus sans charger de chunk par
	 * {@link DrillRules#footprint}) : les deux cases d'une porte, d'une plante haute, d'un lit, d'un piston sorti, et la moitié d'un
	 * coffre double ; pas un bloc d'une case, ni un coffre simple, ni un piston rentré.
	 */
	@Test
	void spanningBlocksAreKnown() {
		BlockState door = Blocks.OAK_DOOR.defaultBlockState();
		BlockState foot = Blocks.BED.red().defaultBlockState().setValue(BedBlock.PART, BedPart.FOOT);
		BlockState base = Blocks.PISTON.defaultBlockState().setValue(PistonBaseBlock.EXTENDED, true);
		BlockState chest = Blocks.CHEST.defaultBlockState();
		assertTrue(DrillRules.spansCells(door.setValue(DoorBlock.HALF, DoubleBlockHalf.LOWER)), "moitié basse d'une porte");
		assertTrue(DrillRules.spansCells(door.setValue(DoorBlock.HALF, DoubleBlockHalf.UPPER)), "moitié haute d'une porte");
		assertTrue(DrillRules.spansCells(Blocks.SUNFLOWER.defaultBlockState()), "plante haute");
		assertTrue(DrillRules.spansCells(foot), "pied de lit");
		assertTrue(DrillRules.spansCells(foot.setValue(BedBlock.PART, BedPart.HEAD)), "tête de lit");
		assertTrue(DrillRules.spansCells(base), "piston sorti");
		assertTrue(DrillRules.spansCells(Blocks.PISTON_HEAD.defaultBlockState()), "tête de piston");
		assertTrue(DrillRules.spansCells(chest.setValue(ChestBlock.TYPE, ChestType.LEFT)), "moitié gauche d'un coffre double");
		assertTrue(DrillRules.spansCells(Blocks.TRAPPED_CHEST.defaultBlockState().setValue(ChestBlock.TYPE, ChestType.RIGHT)), "coffre piégé double");
		assertFalse(DrillRules.spansCells(chest), "coffre simple");
		assertFalse(DrillRules.spansCells(base.setValue(PistonBaseBlock.EXTENDED, false)), "piston rentré");
		assertFalse(DrillRules.spansCells(Blocks.STONE.defaultBlockState()), "pierre");
		assertFalse(DrillRules.spansCells(Blocks.BARREL.defaultBlockState()), "tonneau");
	}
}
