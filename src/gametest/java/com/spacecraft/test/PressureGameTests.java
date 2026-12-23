package com.spacecraft.test;

import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.pressure.Room;
import com.spacecraft.pressure.RoomStatus;
import com.spacecraft.pressure.world.ChunkOxygenStore;
import com.spacecraft.pressure.world.ChunkRoomOxygen;
import com.spacecraft.pressure.world.WorldRoomManager;
import com.spacecraft.registry.ModBlocks;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.DoorHingeSide;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.chunk.LevelChunk;

/**
 * Pièces du monde (P7_DESIGN §16, étape 4) : coquille étanche, brèche, barrières étanches de la structure de test, porte
 * vanilla (scission et fusion), paliers de construction, tags, persistance dans le chunk de la graine, commande.
 *
 * <p>Coquille d'armure légère de (1, 1, 1) à (5, 5, 5) : intérieur 3 × 3 × 3, centre (3, 3, 3).
 */
public class PressureGameTests {
	private static final BlockPos MIN = new BlockPos(1, 1, 1);
	private static final BlockPos MAX = new BlockPos(5, 5, 5);
	private static final BlockPos CENTER = new BlockPos(3, 3, 3);
	/** Bloc de la paroi est, au milieu. */
	private static final BlockPos WALL = new BlockPos(5, 3, 3);

	private static void shell(GameTestHelper helper) {
		PressureTests.shell(helper, MIN, MAX, ModBlocks.LIGHT_ARMOR_BLOCK);
	}

	@GameTest
	public void lightArmorShellIsSealed(GameTestHelper helper) {
		shell(helper);
		Room room = PressureTests.compute(helper, CENTER);
		helper.assertTrue(room != null, "aucune pièce");
		helper.assertValueEqual(room.status(), RoomStatus.SEALED, "statut");
		helper.assertValueEqual(room.volume(), 27, "volume");
		helper.succeed();
	}

	/** Coquille pleine (2 700 L), bloc de paroi retiré : non étanche en au plus 5 ticks, O2 perdu. */
	@GameTest(skyAccess = true, maxTicks = 40)
	public void breachLeaksWithinFiveTicks(GameTestHelper helper) {
		shell(helper);
		Room room = PressureTests.compute(helper, CENTER);
		WorldRoomManager manager = PressureTests.world(helper);
		PressureTests.fill(helper, manager, room);
		helper.assertValueEqual(room.oxygen(), 2700.0, "O2 de départ");
		long since = PressureTests.now(helper);
		helper.setBlock(WALL, Blocks.AIR);
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(status(helper, CENTER) == RoomStatus.LEAKING, "pas encore de fuite"))
			.thenExecute(() -> {
				PressureTests.assertWithin(helper, since, 5, "fuite (pièce créée au tick " + PressureTests.roomAt(helper, CENTER).createdTick()
					+ ", brèche au tick " + since + ")");
				helper.assertValueEqual(PressureTests.roomAt(helper, CENTER).oxygen(), 0.0, "O2 restant");
				helper.assertTrue(!manager.isLive(room), "ancienne pièce encore vivante");
			})
			.thenSucceed();
	}

	/**
	 * Sans {@code skyAccess}, un trou relie la coquille à la zone de test, fermée par des barrières (pleines, donc étanches) :
	 * une seule pièce étanche plus grande. Ce test documente le piège des GameTests de fuite.
	 */
	@GameTest
	public void barriersOfTheTestAreaAreAirtight(GameTestHelper helper) {
		shell(helper);
		helper.setBlock(WALL, Blocks.AIR);
		Room room = PressureTests.compute(helper, CENTER);
		helper.assertTrue(room != null && room.status() == RoomStatus.SEALED, "pièce : " + room);
		// 8 × 8 × 8 cases d'air moins les 97 blocs restants de la coquille (98 moins celui retiré).
		helper.assertValueEqual(room.volume(), 512 - 97, "volume");
		helper.succeed();
	}

	/**
	 * Deux pièces séparées par une porte en fer : ouverte, elles fusionnent (somme des O2) ; refermée, l'O2 se répartit au
	 * prorata des volumes, sans perte.
	 */
	@GameTest(maxTicks = 60)
	public void ironDoorMergesAndSplitsConservingOxygen(GameTestHelper helper) {
		PressureTests.shell(helper, new BlockPos(0, 0, 1), new BlockPos(3, 4, 4), ModBlocks.LIGHT_ARMOR_BLOCK);
		PressureTests.shell(helper, new BlockPos(3, 0, 1), new BlockPos(6, 4, 4), ModBlocks.LIGHT_ARMOR_BLOCK);
		BlockPos doorPos = new BlockPos(3, 1, 2);
		setDoor(helper, doorPos, false);
		WorldRoomManager manager = PressureTests.world(helper);
		BlockPos westCell = new BlockPos(1, 2, 3);
		BlockPos eastCell = new BlockPos(5, 2, 3);
		Room west = PressureTests.compute(helper, westCell);
		Room east = PressureTests.compute(helper, eastCell);
		helper.assertTrue(west != null && east != null && west != east, "deux pièces attendues");
		manager.setOxygen(west, 1000.0);
		manager.setOxygen(east, 500.0);
		int westVolume = west.volume();
		int eastVolume = east.volume();
		long[] since = {PressureTests.now(helper)};
		setDoor(helper, doorPos, true);
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(PressureTests.roomAt(helper, westCell) != null
				&& PressureTests.roomAt(helper, westCell) == PressureTests.roomAt(helper, eastCell), "pièces pas encore fusionnées"))
			.thenExecute(() -> {
				PressureTests.assertWithin(helper, since[0], 5, "fusion (pièce créée au tick " + PressureTests.roomAt(helper, westCell).createdTick()
					+ ", porte ouverte au tick " + since[0] + ")");
				Room merged = PressureTests.roomAt(helper, westCell);
				helper.assertValueEqual(merged.volume(), westVolume + eastVolume, "volume fusionné");
				helper.assertTrue(Math.abs(merged.oxygen() - 1500.0) < 1.0e-6, "O2 fusionné : " + merged.oxygen());
				since[0] = PressureTests.now(helper);
				setDoor(helper, doorPos, false);
			})
			.thenWaitUntil(() -> helper.assertTrue(PressureTests.roomAt(helper, westCell) != PressureTests.roomAt(helper, eastCell),
				"pièces pas encore séparées"))
			.thenExecute(() -> {
				PressureTests.assertWithin(helper, since[0], 5, "scission");
				Room a = PressureTests.roomAt(helper, westCell);
				Room b = PressureTests.roomAt(helper, eastCell);
				helper.assertTrue(a != null && b != null && a != b, "pièces non séparées");
				helper.assertTrue(Math.abs(a.oxygen() + b.oxygen() - 1500.0) < 1.0e-6, "O2 perdu à la scission : " + (a.oxygen() + b.oxygen()));
				double expected = 1500.0 * a.volume() / (a.volume() + b.volume());
				helper.assertTrue(Math.abs(a.oxygen() - expected) < 1.0e-6, "prorata : " + a.oxygen() + " au lieu de " + expected);
			})
			.thenSucceed();
	}

	/** Porte en fer de deux blocs tournée vers l'ouest (panneau contre la face est de sa case quand elle est fermée). */
	private static void setDoor(GameTestHelper helper, BlockPos lower, boolean open) {
		BlockState door = Blocks.IRON_DOOR.defaultBlockState().setValue(DoorBlock.FACING, Direction.WEST).setValue(DoorBlock.OPEN, open)
			.setValue(DoorBlock.HINGE, DoorHingeSide.LEFT);
		helper.setBlock(lower, door.setValue(DoorBlock.HALF, DoubleBlockHalf.LOWER));
		helper.setBlock(lower.above(), door.setValue(DoorBlock.HALF, DoubleBlockHalf.UPPER));
	}

	/** Paroi remplacée par un squelette d'armure : la pièce fuit ; endommagée (toutes ses unités), elle est étanche. */
	@GameTest(skyAccess = true, maxTicks = 40)
	public void constructionStageDecidesAirtightness(GameTestHelper helper) {
		shell(helper);
		PressureTests.compute(helper, CENTER);
		long[] since = {PressureTests.now(helper)};
		helper.setBlock(WALL, ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState().setValue(BuildStage.PROPERTY, BuildStage.FRAME));
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(status(helper, CENTER) == RoomStatus.LEAKING, "squelette encore étanche"))
			.thenExecute(() -> {
				PressureTests.assertWithin(helper, since[0], 5, "fuite par le squelette");
				// La case du squelette est indexée par la pièce qui fuit : la souder la rend sale, elle est refaite.
				since[0] = PressureTests.now(helper);
				helper.setBlock(WALL, ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState().setValue(BuildStage.PROPERTY, BuildStage.DAMAGED));
			})
			.thenWaitUntil(() -> helper.assertTrue(status(helper, CENTER) == RoomStatus.SEALED, "bloc endommagé pas encore étanche"))
			.thenExecute(() -> {
				PressureTests.assertWithin(helper, since[0], 5, "étanchéité du bloc endommagé");
				helper.assertValueEqual(PressureTests.roomAt(helper, CENTER).volume(), 27, "volume");
			})
			.thenSucceed();
	}

	/** Paroi de vitres (tag {@code spacecraft:airtight}) : étanche ; tapis dans un trou du plancher (tag {@code not_airtight}) : fuite. */
	@GameTest(skyAccess = true)
	public void glassPanesSealAndCarpetsLeak(GameTestHelper helper) {
		shell(helper);
		for (int y = MIN.getY(); y <= MAX.getY(); y++) {
			for (int z = MIN.getZ(); z <= MAX.getZ(); z++) {
				helper.setBlock(new BlockPos(MAX.getX(), y, z), Blocks.GLASS_PANE);
			}
		}
		Room sealed = PressureTests.compute(helper, CENTER);
		helper.assertTrue(sealed != null && sealed.status() == RoomStatus.SEALED, "paroi de vitres non étanche : " + sealed);
		long since = PressureTests.now(helper);
		helper.setBlock(new BlockPos(3, 1, 3), Blocks.CARPET.pick(DyeColor.WHITE));
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(status(helper, CENTER) == RoomStatus.LEAKING, "tapis encore étanche"))
			.thenExecute(() -> PressureTests.assertWithin(helper, since, 5, "fuite par le tapis (pièce créée au tick "
				+ PressureTests.roomAt(helper, CENTER).createdTick() + ", tapis posé au tick " + since + ")"))
			.thenSucceed();
	}

	/**
	 * Persistance simulée : O2 à 73 %, sauvegarde ({@code BEFORE_SAVE}) : l'enregistrement du chunk de la graine vaut 1 971 L
	 * exactement. Un gestionnaire neuf (comme après un redémarrage) relit ce chunk et retrouve la pièce à 73 %.
	 */
	@GameTest
	public void oxygenIsSavedInTheSeedChunk(GameTestHelper helper) {
		shell(helper);
		WorldRoomManager manager = PressureTests.world(helper);
		Room room = PressureTests.compute(helper, CENTER);
		manager.setOxygen(room, 0.73 * room.capacity());
		ServerLifecycleEvents.BEFORE_SAVE.invoker().onBeforeSave(helper.getLevel().getServer(), false, false);
		LevelChunk chunk = helper.getLevel().getChunkAt(BlockPos.of(room.seed()));
		ChunkRoomOxygen records = ChunkOxygenStore.records(chunk);
		helper.assertTrue(records != null && records.contains(room.seed()), "aucun enregistrement dans le chunk de la graine");
		helper.assertValueEqual(records.get(room.seed()), 1971.0, "enregistrement");

		WorldRoomManager restarted = new WorldRoomManager(helper.getLevel());
		restarted.onChunkAccessible(chunk);
		helper.assertValueEqual(restarted.deposits().get(room.seed()), 1971.0, "dépôt relu");
		restarted.tick(helper.getLevel().getGameTime());
		Room reloaded = restarted.roomAt(helper.absolutePos(CENTER));
		helper.assertTrue(reloaded != null && reloaded.status() == RoomStatus.SEALED, "pièce non retrouvée : " + reloaded);
		helper.assertTrue(Math.abs(reloaded.level() - 0.73) < 1.0e-6, "niveau relu : " + reloaded.level());
		helper.succeed();
	}

	/** {@code /spacecraft pressure info <pos>} calcule la pièce et renvoie son volume ; {@code /spacecraft room fill} la remplit. */
	@GameTest
	public void infoCommandReportsTheRoom(GameTestHelper helper) {
		shell(helper);
		BlockPos center = helper.absolutePos(CENTER);
		String at = " " + center.getX() + " " + center.getY() + " " + center.getZ();
		helper.assertValueEqual(command(helper, "spacecraft pressure info" + at), 27, "résultat de la commande");
		helper.assertValueEqual(command(helper, "spacecraft room fill 50" + at), 50, "remplissage");
		helper.assertTrue(Math.abs(PressureTests.roomAt(helper, CENTER).oxygen() - 1350.0) < 1.0e-6, "O2 après remplissage");
		helper.succeed();
	}

	private static RoomStatus status(GameTestHelper helper, BlockPos relative) {
		Room room = PressureTests.roomAt(helper, relative);
		return room == null ? null : room.status();
	}

	static int command(GameTestHelper helper, String text) {
		try {
			return helper.getLevel().getServer().getCommands().getDispatcher().execute(text,
				helper.getLevel().getServer().createCommandSourceStack().withLevel(helper.getLevel()).withSuppressedOutput());
		} catch (CommandSyntaxException exception) {
			throw new IllegalStateException("commande refusée : " + text, exception);
		}
	}
}
