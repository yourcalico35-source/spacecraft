package com.spacecraft.test;

import com.spacecraft.combat.Shooter;
import com.spacecraft.combat.VanillaBlockDamage;
import com.spacecraft.network.payload.ShipInteractPayload;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.assembly.ShipAssembler;
import com.spacecraft.ship.assembly.ShipOperationResult;
import com.spacecraft.ship.interact.ShipInteractionService;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.ChiseledBookShelfBlockEntity;
import net.minecraft.world.level.block.entity.JukeboxBlockEntity;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * Tourne-disque qui joue, embarqué (revue du chantier vanilla-armor, C1, 2026-12-16) : son NBT de bord garde la chanson
 * ({@code ticks_since_song_started}) ; la block entity relue de ce NBT, sans niveau, arrêtait la chanson en se vidant
 * ({@code removeItemNoUpdate} → {@code setTheItem(EMPTY)} → {@code JukeboxSongPlayer.stop(null, …)}) : NPE, plantage du tick du
 * niveau. Même chose pour une bibliothèque sculptée garnie ({@code updateState} → {@code Objects.requireNonNull(level)}). Chaque
 * chemin qui retire le bloc à bord est essayé : choc, arme, casse à la main, scission ; le disque est rendu une seule fois. Ni le
 * tourne-disque ni la bibliothèque ne sont membres de grille par défaut : un datapack du serveur peut les ajouter, comme le mod de
 * test ({@code data/spacecraft/tags/block/grid_member.json}).
 */
public class ShipJukeboxGameTests {
	private static final String NO_GRAVITY = "spacecraft-test:ship_gravity_off";
	private static final Item DISC = Items.MUSIC_DISC_PIGSTEP;
	/** Tourne-disque posé sur le pont, côté est. */
	private static final BlockPos JUKEBOX = new BlockPos(4, 2, 3);
	/** Bibliothèque sculptée posée sur le pont, à côté du tourne-disque. */
	private static final BlockPos SHELF = new BlockPos(4, 2, 2);
	private static final int BOOKS = 3;

	/** Pont d'armure légère (x 1 à 6, z 2 à 4, y 1) ; tourne-disque qui joue en {@link #JUKEBOX} ; assemblé. */
	private static ShipEntity assemblePlaying(GameTestHelper helper, boolean shelf) {
		for (int x = 1; x <= 6; x++) {
			for (int z = 2; z <= 4; z++) {
				helper.setBlock(new BlockPos(x, 1, z), ModBlocks.LIGHT_ARMOR_BLOCK);
			}
		}
		helper.setBlock(JUKEBOX, Blocks.JUKEBOX);
		JukeboxBlockEntity jukebox = helper.getBlockEntity(JUKEBOX, JukeboxBlockEntity.class);
		jukebox.setTheItem(new ItemStack(DISC));
		helper.assertTrue(jukebox.getSongPlayer().isPlaying(), "le tourne-disque ne joue pas avant l'assemblage");
		if (shelf) {
			helper.setBlock(SHELF, Blocks.CHISELED_BOOKSHELF);
			ChiseledBookShelfBlockEntity books = helper.getBlockEntity(SHELF, ChiseledBookShelfBlockEntity.class);
			for (int slot = 0; slot < BOOKS; slot++) {
				books.setItem(slot, new ItemStack(Items.BOOK));
			}
		}
		ShipOperationResult result = ShipAssembler.assemble(helper.getLevel(), helper.absolutePos(new BlockPos(1, 1, 3)));
		helper.assertTrue(result.success(), "assemblage refusé : " + result.message().getString());
		ShipEntity ship = result.ship();
		BlockPos local = ShipInteractGameTests.local(helper, ship, JUKEBOX);
		helper.assertTrue(ship.getBlockState(local).is(Blocks.JUKEBOX), "tourne-disque absent du vaisseau");
		CompoundTag data = ship.getStorage().getBlockEntityData(local);
		helper.assertTrue(data != null && data.contains(JukeboxBlockEntity.TICKS_SINCE_SONG_STARTED_TAG_ID),
			"la chanson n'est pas dans le NBT de bord : " + data);
		helper.assertValueEqual(discs(helper), 0, "disque lâché à l'assemblage");
		return ship;
	}

	private static AABB area(GameTestHelper helper) {
		return helper.getBounds().inflate(4.0, 8.0, 4.0);
	}

	/** Disques au sol autour de la zone. */
	private static int discs(GameTestHelper helper) {
		return TopologyTests.droppedItems(helper, area(helper), DISC);
	}

	private static void cleanUp(GameTestHelper helper, ShipEntity... ships) {
		for (ItemEntity item : helper.getLevel().getEntitiesOfClass(ItemEntity.class, area(helper))) {
			item.discard();
		}
		for (ShipEntity ship : helper.getLevel().getEntitiesOfClass(ShipEntity.class, area(helper))) {
			ship.discard();
		}
		for (ShipEntity ship : ships) {
			ship.discard();
		}
	}

	/**
	 * Choc : le tourne-disque qui joue et une bibliothèque sculptée garnie cèdent ({@code VanillaBlockDamage.crashShip}, appel de
	 * la vidange de {@code GridDamage}) sans exception ; disque et livres au sol une seule fois (contenu toujours lâché).
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 40)
	public void playingJukeboxSurvivesCrash(GameTestHelper helper) {
		ShipEntity ship = assemblePlaying(helper, true);
		helper.runAfterDelay(2, () -> {
			try {
				ServerLevel level = helper.getLevel();
				BlockPos jukebox = ShipInteractGameTests.local(helper, ship, JUKEBOX);
				BlockPos shelf = ShipInteractGameTests.local(helper, ship, SHELF);
				helper.assertTrue(ship.getBlockState(shelf).is(Blocks.CHISELED_BOOKSHELF), "bibliothèque absente du vaisseau");
				helper.assertTrue(VanillaBlockDamage.crashShip(level, ship, jukebox, ship.getBlockState(jukebox), 1.0e6, true, level.getRandom()),
					"tourne-disque non détruit par le choc");
				helper.assertTrue(VanillaBlockDamage.crashShip(level, ship, shelf, ship.getBlockState(shelf), 1.0e6, true, level.getRandom()),
					"bibliothèque non détruite par le choc");
				helper.assertTrue(ship.getBlockState(jukebox).isAir() && ship.getBlockState(shelf).isAir(), "blocs encore là");
				helper.assertValueEqual(discs(helper), 1, "disque rendu au choc");
				helper.assertValueEqual(TopologyTests.droppedItems(helper, area(helper), Items.BOOK), BOOKS, "livres rendus au choc");
			} finally {
				cleanUp(helper, ship);
			}
			helper.succeed();
		});
	}

	/**
	 * Arme : le tourne-disque usé à fond est détruit en fin de tick du niveau (butin complet) ; le tick ne plante pas, le disque
	 * et le tourne-disque tombent une fois chacun.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 40)
	public void playingJukeboxSurvivesWeapon(GameTestHelper helper) {
		ShipEntity ship = assemblePlaying(helper, false);
		BlockPos jukebox = ShipInteractGameTests.local(helper, ship, JUKEBOX);
		helper.runAfterDelay(2, () -> VanillaBlockDamage.damageShip(helper.getLevel(), ship, jukebox, ship.getBlockState(jukebox), 1.0e6F,
			Shooter.anonymous()));
		helper.runAfterDelay(5, () -> {
			try {
				helper.assertTrue(ship.getBlockState(jukebox).isAir(), "tourne-disque non détruit par l'arme");
				helper.assertValueEqual(discs(helper), 1, "disque rendu par l'arme");
				helper.assertValueEqual(TopologyTests.droppedItems(helper, area(helper), Items.JUKEBOX), 1, "tourne-disque rendu par l'arme");
			} finally {
				cleanUp(helper, ship);
			}
			helper.succeed();
		});
	}

	/** Casse à la main (hache en diamant, survie) : le disque revient une seule fois, à l'inventaire ou au sol. */
	@GameTest(environment = NO_GRAVITY, maxTicks = 60)
	public void playingJukeboxSurvivesHandBreak(GameTestHelper helper) {
		ShipEntity ship = assemblePlaying(helper, false);
		BlockPos jukebox = ShipInteractGameTests.local(helper, ship, JUKEBOX);
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		ShipInteractGameTests.attach(helper, ship, player, Vec3.atBottomCenterOf(jukebox.west(2)), -90.0F, 20.0F);
		player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.DIAMOND_AXE));
		ShipInteractionService.handle(player, ShipInteractGameTests.action(ship, jukebox, Direction.WEST, ShipInteractPayload.Action.START_BREAK));
		helper.runAfterDelay(15, () -> {
			try {
				ShipInteractionService.handle(player, ShipInteractGameTests.action(ship, jukebox, Direction.WEST, ShipInteractPayload.Action.STOP_BREAK));
				helper.assertTrue(ship.getBlockState(jukebox).isAir(), "tourne-disque non cassé à la main : " + ship.getBlockState(jukebox));
				int held = player.getInventory().countItem(DISC);
				helper.assertValueEqual(held + discs(helper), 1, "disque rendu à la main (" + held + " à l'inventaire)");
			} finally {
				helper.getLevel().getServer().getPlayerList().remove(player);
				cleanUp(helper, ship);
			}
			helper.succeed();
		});
	}

	/**
	 * Scission : le tourne-disque, relié au pont par un seul bloc, part dans un nouveau vaisseau quand ce bloc est retiré ; le disque
	 * le suit (NBT, chanson comprise) sans tomber ; détruit ensuite par un choc, il est rendu une seule fois.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 60)
	public void playingJukeboxSurvivesSplit(GameTestHelper helper) {
		BlockPos bridge = new BlockPos(7, 1, 3);
		BlockPos far = new BlockPos(8, 1, 3);
		helper.setBlock(bridge, ModBlocks.LIGHT_ARMOR_BLOCK);
		helper.setBlock(far, ModBlocks.LIGHT_ARMOR_BLOCK);
		helper.setBlock(far.above(), Blocks.JUKEBOX);
		JukeboxBlockEntity playing = helper.getBlockEntity(far.above(), JukeboxBlockEntity.class);
		playing.setTheItem(new ItemStack(DISC));
		ShipEntity ship = assemblePlaying(helper, false);
		BlockPos farJukebox = far.above();
		helper.runAfterDelay(2, () -> {
			BlockPos local = ShipInteractGameTests.local(helper, ship, bridge);
			helper.assertTrue(ship.getBlockState(local).is(ModBlocks.LIGHT_ARMOR_BLOCK), "pont absent du vaisseau");
			ship.setBlockState(local, Blocks.AIR.defaultBlockState());
		});
		helper.runAfterDelay(8, () -> {
			try {
				ServerLevel level = helper.getLevel();
				Vec3 world = Vec3.atCenterOf(helper.absolutePos(farJukebox));
				ShipEntity holder = null;
				int found = 0;
				for (ShipEntity candidate : level.getEntitiesOfClass(ShipEntity.class, area(helper))) {
					BlockPos at = BlockPos.containing(candidate.getTransform().toLocal(world));
					if (candidate.getBlockState(at).is(Blocks.JUKEBOX)) {
						found++;
						holder = candidate;
					}
				}
				helper.assertValueEqual(found, 1, "vaisseaux qui portent le tourne-disque détaché");
				helper.assertTrue(holder != ship, "le tourne-disque détaché est resté sur le vaisseau d'origine");
				helper.assertValueEqual(discs(helper), 0, "disque lâché à la scission");
				BlockPos at = BlockPos.containing(holder.getTransform().toLocal(world));
				CompoundTag data = holder.getStorage().getBlockEntityData(at);
				helper.assertTrue(data != null && data.contains(JukeboxBlockEntity.SONG_ITEM_TAG_ID), "disque perdu à la scission : " + data);
				helper.assertTrue(VanillaBlockDamage.crashShip(level, holder, at, holder.getBlockState(at), 1.0e6, true, level.getRandom()),
					"tourne-disque détaché non détruit par le choc");
				helper.assertValueEqual(discs(helper), 1, "disque du tourne-disque détaché rendu au choc");
			} finally {
				cleanUp(helper, ship);
			}
			helper.succeed();
		});
	}
}
