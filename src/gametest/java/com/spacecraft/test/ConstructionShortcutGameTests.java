package com.spacecraft.test;

import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.block.multicell.FootprintBlock;
import com.spacecraft.content.blockentity.CargoContainerBlockEntity;
import com.spacecraft.content.item.ConstructionShortcutItem;
import com.spacecraft.content.item.ConstructionShortcuts.Outcome;
import com.spacecraft.content.item.ConstructionShortcuts;
import com.spacecraft.content.item.ConstructionToolItem;
import com.spacecraft.core.definition.ConstructionDefinition;
import com.spacecraft.core.definition.ConstructionDefinitions;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.network.payload.ConstructionSelectPayload;
import com.spacecraft.network.payload.ConstructionShortcutPayload;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.ModItems;
import com.spacecraft.registry.SESound;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import java.util.List;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.HashedStack;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.network.protocol.game.ClientboundSoundPacket;
import net.minecraft.network.protocol.game.ServerboundContainerClickPacket;
import net.minecraft.network.protocol.game.ServerboundInteractPacket;
import net.minecraft.network.protocol.game.ServerboundPickItemFromBlockPacket;
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket;
import net.minecraft.network.protocol.game.ServerboundSetCreativeModeSlotPacket;
import net.minecraft.network.protocol.game.ServerboundUseItemOnPacket;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.Container;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.animal.allay.Allay;
import net.minecraft.world.entity.decoration.ItemFrame;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.inventory.InventoryMenu;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.ItemStackTemplate;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.BundleContents;
import net.minecraft.world.item.component.ItemContainerContents;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ShelfBlock;
import net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.block.entity.DecoratedPotBlockEntity;
import net.minecraft.world.level.block.entity.HopperBlockEntity;
import net.minecraft.world.level.block.entity.ShelfBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

/**
 * Raccourcis de construction de la barre d'action (palette G ; P4_DESIGN §8.5) : création (emplacement vide, vrai objet rangé,
 * inventaire plein refusé, survie sans outil refusée, créatif libre), déplacement et échange, validation des paquets forgés et
 * débit ; tous les chemins de suppression par les vrais paquets du serveur (inventaire, curseur, épée posée dessus, touches 1–9,
 * main secondaire, Q, coffre, cargo du mod, four, cadre, pot décoré, allay, mort) ; aucune duplication (clic molette, écran
 * créatif, copie de bloc) ; pose effective d'un bloc avec un raccourci tenu, orientation réglée sur le raccourci. Corrections
 * après revue : étagères alimentées (échange de rangée), écritures refusées par tous les conteneurs de blocs, pipette sur un bloc
 * caché, copie de bloc qui épargne les raccourcis, sac et boîte nettoyés en créatif, rangement fusionné, retour sonore.
 */
public class ConstructionShortcutGameTests {
	private static final BlockPos FEET = new BlockPos(3, 1, 3);

	// --- Création, déplacement, validation -----------------------------------------------------------------

	/**
	 * Création : emplacement vide ; sur une épée (rangée dans le premier emplacement libre de l'inventaire principal) ; même bloc
	 * (rien ne change) ; autre raccourci remplacé ; inventaire plein (refus, rien ne bouge) ; survie sans outil (refus) ; créatif
	 * sans outil (libre). Nom affiché : « Raccourci de construction : bloc ».
	 */
	@GameTest
	public void creationRules(GameTestHelper helper) {
		ServerPlayer builder = ConstructionTests.survivalPlayer(helper, FEET);
		ServerPlayer noTool = ConstructionTests.player(helper, GameType.SURVIVAL, FEET, "mock-sans-outil");
		ServerPlayer creative = ConstructionTests.player(helper, GameType.CREATIVE, FEET, "mock-creatif");
		try {
			Inventory inventory = builder.getInventory();
			inventory.setItem(8, new ItemStack(ModItems.CONSTRUCTION_TOOL));
			helper.assertValueEqual(ConstructionShortcuts.create(builder, 0, id(ModBlocks.LIGHT_ARMOR_BLOCK)), Outcome.DONE, "création sur un vide");
			helper.assertTrue(isShortcutOf(inventory.getItem(0), ModBlocks.LIGHT_ARMOR_BLOCK), "raccourci absent de l'emplacement 0");
			helper.assertTrue(inventory.getItem(0).getHoverName().getContents() instanceof TranslatableContents name
				&& name.getKey().equals(ConstructionShortcutItem.NAMED_KEY), "nom du raccourci : " + inventory.getItem(0).getHoverName());

			inventory.setItem(1, new ItemStack(Items.IRON_SWORD));
			helper.assertValueEqual(ConstructionShortcuts.create(builder, 1, id(ModBlocks.SURVIVAL_KIT)), Outcome.DONE, "création sur une épée");
			helper.assertTrue(isShortcutOf(inventory.getItem(1), ModBlocks.SURVIVAL_KIT), "raccourci du kit de survie absent");
			helper.assertTrue(inventory.getItem(Inventory.getSelectionSize()).is(Items.IRON_SWORD), "épée pas rangée dans le premier emplacement libre");

			helper.assertValueEqual(ConstructionShortcuts.create(builder, 0, id(ModBlocks.LIGHT_ARMOR_BLOCK)), Outcome.UNCHANGED, "même bloc");
			helper.assertValueEqual(ConstructionShortcuts.create(builder, 0, id(ModBlocks.REFINERY)), Outcome.DONE, "raccourci remplacé");
			helper.assertTrue(isShortcutOf(inventory.getItem(0), ModBlocks.REFINERY), "le raccourci remplacé n'a pas le nouveau bloc");

			for (int i = Inventory.getSelectionSize(); i < Inventory.INVENTORY_SIZE; i++) {
				if (inventory.getItem(i).isEmpty()) {
					inventory.setItem(i, new ItemStack(Items.DIRT, 64));
				}
			}
			inventory.setItem(2, new ItemStack(Items.DIAMOND_PICKAXE));
			helper.assertValueEqual(ConstructionShortcuts.create(builder, 2, id(ModBlocks.REFINERY)), Outcome.INVENTORY_FULL, "inventaire plein");
			helper.assertTrue(inventory.getItem(2).is(Items.DIAMOND_PICKAXE), "la pioche a bougé malgré le refus");

			helper.assertValueEqual(ConstructionShortcuts.create(noTool, 0, id(ModBlocks.REFINERY)), Outcome.NEED_TOOL, "survie sans outil");
			helper.assertTrue(noTool.getInventory().getItem(0).isEmpty(), "raccourci créé sans outil");
			noTool.getInventory().setItem(4, shortcutOf(ModBlocks.REFINERY));
			helper.assertTrue(isShortcutOf(noTool.getInventory().getItem(4), ModBlocks.REFINERY), "un raccourci déjà créé reste utilisable");

			helper.assertTrue(!ConstructionShortcuts.hasRealTool(creative), "le joueur créatif a un outil");
			helper.assertValueEqual(ConstructionShortcuts.create(creative, 3, id(ModBlocks.REFINERY)), Outcome.DONE, "créatif sans outil");
			helper.assertTrue(isShortcutOf(creative.getInventory().getItem(3), ModBlocks.REFINERY), "raccourci créatif absent");
			// Un raccourci ne compte pas comme un vrai outil.
			helper.assertTrue(!ConstructionShortcuts.hasRealTool(creative), "un raccourci compte comme un outil");
		} finally {
			ConstructionTests.remove(helper, builder);
			ConstructionTests.remove(helper, noTool);
			ConstructionTests.remove(helper, creative);
		}
		helper.succeed();
	}

	/** Déplacement : échange avec un raccourci, vers un vide, sur un vrai objet (rangé) ; suppression ; vrais objets intouchables. */
	@GameTest
	public void moveSwapAndRemove(GameTestHelper helper) {
		ServerPlayer player = ConstructionTests.player(helper, GameType.CREATIVE, FEET, "mock-deplacement");
		try {
			Inventory inventory = player.getInventory();
			inventory.setItem(0, shortcutOf(ModBlocks.LIGHT_ARMOR_BLOCK));
			inventory.setItem(1, shortcutOf(ModBlocks.REFINERY));
			inventory.setItem(2, new ItemStack(Items.IRON_SWORD));
			helper.assertValueEqual(ConstructionShortcuts.move(player, 0, 1), Outcome.DONE, "échange de deux raccourcis");
			helper.assertTrue(isShortcutOf(inventory.getItem(0), ModBlocks.REFINERY) && isShortcutOf(inventory.getItem(1), ModBlocks.LIGHT_ARMOR_BLOCK),
				"raccourcis non échangés");
			helper.assertValueEqual(ConstructionShortcuts.move(player, 0, 5), Outcome.DONE, "vers un vide");
			helper.assertTrue(inventory.getItem(0).isEmpty() && isShortcutOf(inventory.getItem(5), ModBlocks.REFINERY), "déplacement vers un vide");
			helper.assertValueEqual(ConstructionShortcuts.move(player, 5, 2), Outcome.DONE, "sur une épée");
			helper.assertTrue(isShortcutOf(inventory.getItem(2), ModBlocks.REFINERY) && inventory.getItem(5).isEmpty(), "raccourci posé sur l'épée");
			helper.assertTrue(inventory.getItem(Inventory.getSelectionSize()).is(Items.IRON_SWORD), "épée pas rangée dans l'inventaire");
			helper.assertValueEqual(ConstructionShortcuts.move(player, 2, 2), Outcome.UNCHANGED, "sur lui-même");
			helper.assertValueEqual(ConstructionShortcuts.move(player, 5, 1), Outcome.INVALID, "depuis un vide");
			inventory.setItem(6, new ItemStack(Items.BREAD));
			helper.assertValueEqual(ConstructionShortcuts.move(player, 6, 1), Outcome.INVALID, "un vrai objet déplacé depuis la palette");
			helper.assertValueEqual(ConstructionShortcuts.remove(player, 6), Outcome.INVALID, "un vrai objet supprimé");
			helper.assertTrue(inventory.getItem(6).is(Items.BREAD), "le pain a disparu");
			helper.assertValueEqual(ConstructionShortcuts.remove(player, 2), Outcome.DONE, "suppression");
			helper.assertTrue(inventory.getItem(2).isEmpty(), "raccourci resté après suppression");
			helper.assertValueEqual(shortcutCount(player), 1, "raccourcis restants");
		} finally {
			ConstructionTests.remove(helper, player);
		}
		helper.succeed();
	}

	/**
	 * Validation du paquet (forgé) : emplacements hors de la barre, bloc hors palette (vanilla, caché, ancien), conteneur ouvert,
	 * spectateur, débit (8 par seconde), joueur mort.
	 */
	@GameTest
	public void forgedPayloadsAreRejected(GameTestHelper helper) {
		ServerPlayer player = ConstructionTests.player(helper, GameType.CREATIVE, FEET, "mock-forge");
		ServerPlayer spammer = ConstructionTests.player(helper, GameType.CREATIVE, FEET, "mock-debit");
		ServerPlayer victim = ConstructionTests.survivalPlayer(helper, FEET);
		ServerPlayer spectator = ConstructionTests.player(helper, GameType.SPECTATOR, FEET, "mock-spectateur");
		try {
			Inventory inventory = player.getInventory();
			Identifier refinery = id(ModBlocks.REFINERY);
			for (int slot : new int[] {-1, 9, 35, 36, 40, 127}) {
				helper.assertValueEqual(ConstructionShortcuts.handle(player, ConstructionShortcutPayload.create(slot, refinery)), Outcome.INVALID,
					"création dans l'emplacement " + slot);
			}
			helper.assertValueEqual(shortcutCount(player), 0, "raccourci créé hors de la barre");
			// Débit remis à zéro entre les groupes : chaque contrôle ci-dessous doit répondre par sa propre règle.
			ConstructionShortcuts.resetRateLimits();
			Block hidden = firstBlock(block -> ConstructionDefinitions.isDeclared(block) && ConstructionDefinitions.isHidden(block));
			Block legacy = firstBlock(ConstructionDefinitions::isLegacy);
			for (Block block : List.of(Blocks.STONE, hidden, legacy)) {
				helper.assertValueEqual(ConstructionShortcuts.handle(player, ConstructionShortcutPayload.create(0, id(block))), Outcome.INVALID,
					"bloc hors palette " + block);
			}
			helper.assertValueEqual(ConstructionShortcuts.handle(player, ConstructionShortcutPayload.create(0, Identifier.withDefaultNamespace("nope"))),
				Outcome.INVALID, "bloc inconnu");
			helper.assertTrue(inventory.getItem(0).isEmpty(), "raccourci d'un bloc hors palette");
			inventory.setItem(0, shortcutOf(ModBlocks.REFINERY));
			helper.assertValueEqual(ConstructionShortcuts.handle(player, ConstructionShortcutPayload.move(0, 9)), Outcome.INVALID, "déplacement hors barre");
			helper.assertValueEqual(ConstructionShortcuts.handle(player, ConstructionShortcutPayload.move(-3, 0)), Outcome.INVALID, "depuis hors barre");
			helper.assertTrue(isShortcutOf(inventory.getItem(0), ModBlocks.REFINERY), "raccourci touché par un paquet refusé");
			ConstructionShortcuts.resetRateLimits();

			BlockPos chestPos = new BlockPos(3, 1, 4);
			helper.setBlock(chestPos, Blocks.CHEST);
			player.openMenu(helper.getBlockEntity(chestPos, ChestBlockEntity.class));
			helper.assertTrue(player.containerMenu != player.inventoryMenu, "coffre non ouvert");
			helper.assertValueEqual(ConstructionShortcuts.handle(player, ConstructionShortcutPayload.create(1, refinery)), Outcome.INVALID,
				"création avec un coffre ouvert");
			player.closeContainer();
			helper.assertValueEqual(ConstructionShortcuts.handle(spectator, ConstructionShortcutPayload.create(1, refinery)), Outcome.INVALID, "spectateur");

			// Débit : 8 demandes par seconde comptées (même refusées), les suivantes coupées.
			int limited = 0;
			for (int i = 0; i < 12; i++) {
				if (ConstructionShortcuts.handle(spammer, ConstructionShortcutPayload.remove(0)) == Outcome.RATE_LIMITED) {
					limited++;
				}
			}
			helper.assertValueEqual(limited, 4, "demandes coupées par le débit");

			victim.getInventory().setItem(8, new ItemStack(ModItems.CONSTRUCTION_TOOL));
			victim.kill(helper.getLevel());
			helper.assertValueEqual(ConstructionShortcuts.handle(victim, ConstructionShortcutPayload.create(0, refinery)), Outcome.INVALID, "joueur mort");
		} finally {
			ConstructionTests.remove(helper, player);
			ConstructionTests.remove(helper, spammer);
			ConstructionTests.remove(helper, victim);
			ConstructionTests.remove(helper, spectator);
		}
		helper.succeed();
	}

	// --- Suppression : écran d'inventaire, touches, lâchers ------------------------------------------------

	/**
	 * Écran d'inventaire, par les vrais paquets : maj-clic (vers l'inventaire), pris au curseur, épée posée dessus, touches 1–9
	 * depuis l'inventaire (supprimé, l'épée prend la place) et entre deux emplacements de la barre (gardé), vers la main
	 * secondaire ; touche F ; Q et lâcher de pile ; clic « jeter » d'un menu. Jamais d'entité d'objet.
	 */
	@GameTest
	public void inventoryScreenAndKeysDeleteIt(GameTestHelper helper) {
		ServerPlayer player = ConstructionTests.survivalPlayer(helper, FEET);
		try {
			Inventory inventory = player.getInventory();
			int itemsBefore = itemEntities(helper, player).size();
			// Maj-clic : vanilla l'envoie dans l'inventaire principal, où il est supprimé.
			inventory.setItem(0, shortcutOf(ModBlocks.REFINERY));
			click(player, InventoryMenu.USE_ROW_SLOT_START, 0, ContainerInput.QUICK_MOVE);
			helper.assertValueEqual(shortcutCount(player), 0, "raccourci après un maj-clic");

			// Pris au curseur : supprimé.
			inventory.setItem(0, shortcutOf(ModBlocks.REFINERY));
			click(player, InventoryMenu.USE_ROW_SLOT_START, 0, ContainerInput.PICKUP);
			helper.assertTrue(player.inventoryMenu.getCarried().isEmpty() && inventory.getItem(0).isEmpty(), "raccourci au curseur");

			// Épée posée sur l'emplacement du raccourci : l'épée prend la place, le raccourci (rendu au curseur) est supprimé.
			inventory.setItem(0, shortcutOf(ModBlocks.REFINERY));
			inventory.setItem(9, new ItemStack(Items.IRON_SWORD));
			click(player, 9, 0, ContainerInput.PICKUP);
			click(player, InventoryMenu.USE_ROW_SLOT_START, 0, ContainerInput.PICKUP);
			helper.assertTrue(inventory.getItem(0).is(Items.IRON_SWORD), "l'épée n'a pas pris la place du raccourci");
			helper.assertTrue(player.inventoryMenu.getCarried().isEmpty(), "curseur après l'échange : " + player.inventoryMenu.getCarried());
			helper.assertValueEqual(shortcutCount(player), 0, "raccourci après l'épée posée dessus");

			// Touche 1–9 sur un objet de l'inventaire : l'objet va dans la barre, le raccourci dans l'inventaire (supprimé).
			inventory.setItem(3, shortcutOf(ModBlocks.REFINERY));
			inventory.setItem(10, new ItemStack(Items.BREAD));
			click(player, 10, 3, ContainerInput.SWAP);
			helper.assertTrue(inventory.getItem(3).is(Items.BREAD) && inventory.getItem(10).isEmpty(), "échange rapide depuis l'inventaire");
			helper.assertValueEqual(shortcutCount(player), 0, "raccourci après l'échange rapide");

			// Touche 1–9 entre deux emplacements de la barre : il reste dans la barre, sans copie.
			inventory.setItem(4, shortcutOf(ModBlocks.REFINERY));
			click(player, InventoryMenu.USE_ROW_SLOT_START + 4, 6, ContainerInput.SWAP);
			helper.assertTrue(inventory.getItem(4).isEmpty() && isShortcutOf(inventory.getItem(6), ModBlocks.REFINERY), "échange dans la barre");
			helper.assertValueEqual(shortcutCount(player), 1, "raccourcis après l'échange dans la barre");

			// Touche de main secondaire dans l'écran : supprimé.
			click(player, InventoryMenu.USE_ROW_SLOT_START + 6, Inventory.SLOT_OFFHAND, ContainerInput.SWAP);
			helper.assertTrue(player.getOffhandItem().isEmpty() && inventory.getItem(6).isEmpty(), "raccourci en main secondaire (écran)");

			// Touche F : le vrai objet de la main secondaire vient en main, le raccourci est supprimé.
			inventory.setSelectedSlot(5);
			inventory.setItem(5, shortcutOf(ModBlocks.REFINERY));
			player.setItemInHand(InteractionHand.OFF_HAND, new ItemStack(Items.SHIELD));
			action(player, ServerboundPlayerActionPacket.Action.SWAP_ITEM_WITH_OFFHAND);
			helper.assertTrue(player.getMainHandItem().is(Items.SHIELD) && player.getOffhandItem().isEmpty(), "touche F");
			helper.assertValueEqual(shortcutCount(player), 0, "raccourci après la touche F");

			// Q, Ctrl+Q et clic « jeter » : aucune entité d'objet.
			inventory.setItem(5, shortcutOf(ModBlocks.REFINERY));
			action(player, ServerboundPlayerActionPacket.Action.DROP_ITEM);
			helper.assertTrue(inventory.getItem(5).isEmpty(), "raccourci resté après Q");
			inventory.setItem(5, shortcutOf(ModBlocks.REFINERY));
			action(player, ServerboundPlayerActionPacket.Action.DROP_ALL_ITEMS);
			helper.assertTrue(inventory.getItem(5).isEmpty(), "raccourci resté après Ctrl+Q");
			inventory.setItem(7, shortcutOf(ModBlocks.REFINERY));
			click(player, InventoryMenu.USE_ROW_SLOT_START + 7, 1, ContainerInput.THROW);
			helper.assertTrue(inventory.getItem(7).isEmpty(), "raccourci resté après « jeter »");
			helper.assertValueEqual(itemEntities(helper, player).size(), itemsBefore, "entités d'objet lâchées");

			// Grille d'artisanat (recettes) : un raccourci qui y serait est supprimé au balayage.
			player.inventoryMenu.getSlot(InventoryMenu.CRAFT_SLOT_START).set(shortcutOf(ModBlocks.REFINERY));
			ConstructionShortcuts.sweepAndSync(player);
			helper.assertTrue(player.inventoryMenu.getSlot(InventoryMenu.CRAFT_SLOT_START).getItem().isEmpty(), "raccourci dans la grille d'artisanat");
			helper.assertTrue(!BundleContents.canItemBeInBundle(shortcutOf(ModBlocks.REFINERY)), "raccourci accepté par un sac");
		} finally {
			ConstructionTests.remove(helper, player);
		}
		helper.succeed();
	}

	// --- Suppression : conteneurs, monde, mort --------------------------------------------------------------

	/**
	 * Conteneurs ouverts : maj-clic vers un coffre (il n'y entre pas) et vers le cargo du mod ; pris au curseur dans un four ;
	 * clic molette d'un joueur créatif (copie au curseur supprimée, l'original reste seul).
	 */
	@GameTest
	public void containersNeverReceiveIt(GameTestHelper helper) {
		BlockPos chestPos = new BlockPos(3, 1, 4);
		BlockPos cargoPos = new BlockPos(4, 1, 3);
		BlockPos furnacePos = new BlockPos(2, 1, 3);
		helper.setBlock(chestPos, Blocks.CHEST);
		helper.setBlock(cargoPos, ModBlocks.SMALL_CARGO_CONTAINER);
		helper.setBlock(furnacePos, Blocks.FURNACE);
		ServerPlayer player = ConstructionTests.survivalPlayer(helper, FEET);
		ServerPlayer creative = ConstructionTests.player(helper, GameType.CREATIVE, FEET, "mock-molette");
		try {
			Inventory inventory = player.getInventory();
			for (BlockPos pos : List.of(chestPos, cargoPos)) {
				inventory.setItem(0, shortcutOf(ModBlocks.REFINERY));
				player.openMenu((net.minecraft.world.MenuProvider) helper.getLevel().getBlockEntity(helper.absolutePos(pos)));
				AbstractContainerMenu menu = player.containerMenu;
				helper.assertTrue(menu != player.inventoryMenu, "conteneur non ouvert : " + pos);
				click(player, menuSlot(menu, inventory, 0), 0, ContainerInput.QUICK_MOVE);
				Container container = (Container) helper.getLevel().getBlockEntity(helper.absolutePos(pos));
				helper.assertTrue(!containsShortcut(container), "raccourci entré dans le conteneur " + pos);
				helper.assertValueEqual(shortcutCount(player), 0, "raccourci après le maj-clic vers " + pos);
				player.closeContainer();
			}

			inventory.setItem(0, shortcutOf(ModBlocks.REFINERY));
			player.openMenu((net.minecraft.world.MenuProvider) helper.getLevel().getBlockEntity(helper.absolutePos(furnacePos)));
			click(player, menuSlot(player.containerMenu, inventory, 0), 0, ContainerInput.PICKUP);
			helper.assertTrue(player.containerMenu.getCarried().isEmpty(), "raccourci au curseur du four");
			click(player, 0, 0, ContainerInput.PICKUP);
			helper.assertTrue(!containsShortcut((Container) helper.getLevel().getBlockEntity(helper.absolutePos(furnacePos))), "raccourci dans le four");
			helper.assertValueEqual(shortcutCount(player), 0, "raccourci après le four");
			player.closeContainer();

			creative.getInventory().setItem(0, shortcutOf(ModBlocks.REFINERY));
			creative.openMenu(helper.getBlockEntity(chestPos, ChestBlockEntity.class));
			click(creative, menuSlot(creative.containerMenu, creative.getInventory(), 0), 2, ContainerInput.CLONE);
			helper.assertTrue(creative.containerMenu.getCarried().isEmpty(), "copie au clic molette restée au curseur");
			helper.assertValueEqual(shortcutCount(creative), 1, "raccourcis après le clic molette");
			creative.closeContainer();
		} finally {
			ConstructionTests.remove(helper, player);
			ConstructionTests.remove(helper, creative);
		}
		helper.succeed();
	}

	/** Monde : posé dans un cadre, mis dans un pot décoré, donné à un allay ; il est supprimé, la cible reste vide. */
	@GameTest
	public void worldInteractionsDeleteIt(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		BlockPos wall = new BlockPos(3, 1, 5);
		BlockPos potPos = new BlockPos(2, 1, 2);
		helper.setBlock(wall, Blocks.STONE);
		helper.setBlock(potPos, Blocks.DECORATED_POT);
		ServerPlayer player = ConstructionTests.survivalPlayer(helper, FEET);
		ItemFrame frame = new ItemFrame(level, helper.absolutePos(wall.north()), Direction.NORTH);
		level.addFreshEntity(frame);
		Allay allay = helper.spawn(EntityTypes.ALLAY, new BlockPos(4, 1, 2));
		allay.setNoAi(true);
		try {
			Inventory inventory = player.getInventory();
			inventory.setSelectedSlot(0);
			inventory.setItem(0, shortcutOf(ModBlocks.REFINERY));
			player.connection.handleInteract(new ServerboundInteractPacket(frame.getId(), InteractionHand.MAIN_HAND, Vec3.ZERO, false));
			helper.assertTrue(frame.getItem().isEmpty(), "raccourci dans le cadre : " + frame.getItem());
			helper.assertValueEqual(shortcutCount(player), 0, "raccourci après le cadre");

			inventory.setItem(0, shortcutOf(ModBlocks.REFINERY));
			BlockPos pot = helper.absolutePos(potPos);
			player.connection.handleUseItemOn(new ServerboundUseItemOnPacket(InteractionHand.MAIN_HAND,
				new BlockHitResult(Vec3.atCenterOf(pot).add(0.0, 0.5, 0.0), Direction.UP, pot, false), 1));
			helper.assertTrue(helper.getBlockEntity(potPos, DecoratedPotBlockEntity.class).getTheItem().isEmpty(), "raccourci dans le pot décoré");
			// Le pot l'a pris de la main (survie), puis il a été supprimé : plus aucun raccourci, nulle part.
			helper.assertValueEqual(shortcutCount(player), 0, "raccourci après le pot décoré");

			inventory.setItem(0, shortcutOf(ModBlocks.REFINERY));
			player.connection.handleInteract(new ServerboundInteractPacket(allay.getId(), InteractionHand.MAIN_HAND, Vec3.ZERO, false));
			helper.assertTrue(!ConstructionShortcuts.isShortcut(allay.getMainHandItem()), "raccourci donné à l'allay");
			helper.assertTrue(!containsShortcut(allay.getInventory()), "raccourci dans l'inventaire de l'allay");
			helper.assertValueEqual(shortcutCount(player), 0, "raccourci après l'allay");

			// Dernier filet : une entité d'objet ne porte jamais de raccourci.
			ItemEntity entity = new ItemEntity(level, frame.getX(), frame.getY(), frame.getZ(), shortcutOf(ModBlocks.REFINERY));
			helper.assertTrue(entity.getItem().isEmpty(), "entité d'objet avec un raccourci");
		} finally {
			frame.discard();
			allay.discard();
			ConstructionTests.remove(helper, player);
		}
		helper.succeed();
	}

	/** Mort : le raccourci ne tombe pas (aucune entité), l'épée suit la règle vanilla ; il ne revient pas à la réapparition. */
	@GameTest
	public void deathDropsNoShortcut(GameTestHelper helper) {
		ServerPlayer player = ConstructionTests.survivalPlayer(helper, FEET);
		try {
			player.getInventory().setItem(0, shortcutOf(ModBlocks.REFINERY));
			player.getInventory().setItem(1, new ItemStack(Items.IRON_SWORD));
			player.kill(helper.getLevel());
			boolean keep = helper.getLevel().getGameRules().get(GameRules.KEEP_INVENTORY);
			List<ItemEntity> dropped = itemEntities(helper, player);
			helper.assertTrue(dropped.stream().noneMatch(item -> ConstructionShortcuts.isShortcut(item.getItem())), "raccourci tombé à la mort");
			helper.assertTrue(dropped.stream().allMatch(item -> !item.getItem().isEmpty()), "entité d'objet vide (raccourci lâché)");
			if (!keep) {
				helper.assertTrue(dropped.stream().anyMatch(item -> item.getItem().is(Items.IRON_SWORD)), "l'épée n'est pas tombée");
				helper.assertValueEqual(shortcutCount(player), 0, "raccourci resté dans l'inventaire du mort");
			}
		} finally {
			ConstructionTests.remove(helper, player);
		}
		helper.succeed();
	}

	/**
	 * Créatif : l'écran d'inventaire ne copie jamais un raccourci (clic molette posé sur un autre emplacement de la barre, dans
	 * l'inventaire, lâché) ; seul le renvoi identique est accepté. Copie de bloc (clic molette sur un bloc, barre pleine) : un vrai
	 * objet est chassé plutôt que le raccourci ; barre entièrement faite de raccourcis : comportement vanilla, le raccourci chassé
	 * vers l'inventaire est supprimé et le bloc prend sa place.
	 */
	@GameTest
	public void creativeNeverDuplicatesIt(GameTestHelper helper) {
		BlockPos stone = new BlockPos(3, 1, 4);
		helper.setBlock(stone, Blocks.STONE);
		ServerPlayer player = ConstructionTests.player(helper, GameType.CREATIVE, FEET, "mock-creatif-copie");
		try {
			Inventory inventory = player.getInventory();
			int itemsBefore = itemEntities(helper, player).size();
			ItemStack original = shortcutOf(ModBlocks.REFINERY);
			inventory.setItem(0, original);
			creativeSlot(player, InventoryMenu.USE_ROW_SLOT_START + 1, original.copy());
			helper.assertTrue(inventory.getItem(1).isEmpty(), "copie créative dans la barre");
			creativeSlot(player, 20, original.copy());
			helper.assertTrue(inventory.getItem(20).isEmpty(), "copie créative dans l'inventaire");
			creativeSlot(player, InventoryMenu.SHIELD_SLOT, original.copy());
			helper.assertTrue(player.getOffhandItem().isEmpty(), "copie créative en main secondaire");
			creativeSlot(player, -1, original.copy());
			helper.assertValueEqual(itemEntities(helper, player).size(), itemsBefore, "copie créative lâchée");
			creativeSlot(player, InventoryMenu.USE_ROW_SLOT_START, original.copy());
			helper.assertTrue(isShortcutOf(inventory.getItem(0), ModBlocks.REFINERY), "renvoi identique refusé");
			helper.assertValueEqual(shortcutCount(player), 1, "raccourcis après les copies créatives");

			// Copie de bloc, barre pleine (raccourci sélectionné et terre) : la terre est chassée, pas le raccourci.
			inventory.setSelectedSlot(0);
			for (int slot = 1; slot < Inventory.getSelectionSize(); slot++) {
				inventory.setItem(slot, new ItemStack(Items.DIRT));
			}
			player.connection.handlePickItemFromBlock(new ServerboundPickItemFromBlockPacket(helper.absolutePos(stone), false));
			helper.assertTrue(isShortcutOf(inventory.getItem(0), ModBlocks.REFINERY), "raccourci chassé par la copie de bloc");
			helper.assertTrue(inventory.getItem(inventory.getSelectedSlot()).is(Items.STONE), "le bloc copié n'est pas en main");
			helper.assertValueEqual(inventory.countItem(Items.DIRT), 8, "terre perdue par la copie de bloc");

			// Barre entièrement faite de raccourcis : choix vanilla, le raccourci sélectionné est chassé (supprimé).
			for (int slot = 0; slot < Inventory.getSelectionSize(); slot++) {
				inventory.setItem(slot, shortcutOf(ModBlocks.REFINERY));
			}
			for (int slot = Inventory.getSelectionSize(); slot < Inventory.INVENTORY_SIZE; slot++) {
				inventory.setItem(slot, ItemStack.EMPTY);
			}
			inventory.setSelectedSlot(4);
			player.connection.handlePickItemFromBlock(new ServerboundPickItemFromBlockPacket(helper.absolutePos(stone), false));
			helper.assertTrue(inventory.getItem(4).is(Items.STONE), "le bloc copié n'a pas pris la place : " + inventory.getItem(4));
			helper.assertValueEqual(shortcutCount(player), 8, "raccourcis après une copie de bloc sur une barre de raccourcis");
		} finally {
			ConstructionTests.remove(helper, player);
		}
		helper.succeed();
	}

	// --- Utilisation ---------------------------------------------------------------------------------------

	/**
	 * Raccourci tenu (survie, outil dans l'inventaire) : clic droit par le vrai paquet, squelette posé et première unité prélevée ;
	 * orientation réglée sur le raccourci (comme les touches de rotation), posée telle quelle, pour un bloc à {@code FACING} (la
	 * minuterie) comme pour un bloc d'une case à 24 orientations (le petit réacteur en relief) ; l'outil n'est pas touché.
	 */
	@GameTest
	public void heldShortcutPlacesLikeTheTool(GameTestHelper helper) {
		BlockPos base = new BlockPos(2, 1, 1);
		BlockPos base2 = new BlockPos(4, 1, 1);
		BlockPos base3 = new BlockPos(6, 1, 1);
		helper.setBlock(base, Blocks.STONE);
		helper.setBlock(base2, Blocks.STONE);
		helper.setBlock(base3, Blocks.STONE);
		ServerPlayer player = ConstructionTests.survivalPlayer(helper, FEET);
		try {
			Inventory inventory = player.getInventory();
			inventory.setItem(8, new ItemStack(ModItems.CONSTRUCTION_TOOL));
			ConstructionTests.giveList(player, ModBlocks.LIGHT_ARMOR_BLOCK);
			ConstructionTests.giveList(player, ModBlocks.TIMER_BLOCK);
			ConstructionTests.giveList(player, ModBlocks.SMALL_REACTOR);
			helper.assertValueEqual(ConstructionShortcuts.create(player, 0, id(ModBlocks.LIGHT_ARMOR_BLOCK)), Outcome.DONE, "raccourci d'armure");
			inventory.setSelectedSlot(0);
			ConstructionDefinition armor = ConstructionDefinitions.get(ModBlocks.LIGHT_ARMOR_BLOCK);
			int before = ConstructionTests.count(player, armor.unit(0));
			useOn(player, helper.absolutePos(base));
			BlockState placed = helper.getBlockState(base.above());
			helper.assertTrue(placed.is(ModBlocks.LIGHT_ARMOR_BLOCK) && BuildStage.of(placed) == BuildStage.FRAME, "squelette non posé : " + placed);
			helper.assertValueEqual(ConstructionTests.count(player, armor.unit(0)), before - 1, "première unité prélevée");
			helper.assertTrue(isShortcutOf(inventory.getItem(0), ModBlocks.LIGHT_ARMOR_BLOCK), "le raccourci n'est plus en main après la pose");

			// Bloc d'une case orienté par FACING (la raffinerie puis le petit réacteur, devenus des blocs à 24 orientations, n'en ont
			// plus ; la minuterie, dernière de l'ordre des modèles en relief, le garde le plus longtemps).
			helper.assertValueEqual(ConstructionShortcuts.create(player, 1, id(ModBlocks.TIMER_BLOCK)), Outcome.DONE, "raccourci de minuterie");
			inventory.setSelectedSlot(1);
			helper.assertTrue(ConstructionToolItem.select(player, InteractionHand.MAIN_HAND, id(ModBlocks.TIMER_BLOCK), (byte) Direction.EAST.ordinal()),
				"orientation refusée sur le raccourci");
			helper.assertValueEqual(ConstructionToolItem.selection(inventory.getItem(1)).facing().orElse(null), Direction.EAST, "orientation du raccourci");
			useOn(player, helper.absolutePos(base2));
			BlockState timer = helper.getBlockState(base2.above());
			helper.assertTrue(timer.is(ModBlocks.TIMER_BLOCK) && timer.getValue(SEBlock.FACING) == Direction.EAST, "minuterie posée : " + timer);
			// Bloc d'une case à 24 orientations (petit réacteur en relief) : orientation imposée sur le raccourci, posée telle quelle.
			helper.assertValueEqual(ConstructionShortcuts.create(player, 2, id(ModBlocks.SMALL_REACTOR)), Outcome.DONE, "raccourci de petit réacteur");
			inventory.setSelectedSlot(2);
			helper.assertTrue(ConstructionToolItem.select(player, InteractionHand.MAIN_HAND, id(ModBlocks.SMALL_REACTOR), ConstructionSelectPayload.AUTO,
				(byte) ShapeOrientation.EAST_UP.ordinal()), "orientation refusée sur le raccourci du réacteur");
			helper.assertValueEqual(ConstructionToolItem.selection(inventory.getItem(2)).orientation().orElse(null), ShapeOrientation.EAST_UP,
				"orientation du raccourci du réacteur");
			useOn(player, helper.absolutePos(base3));
			BlockState reactor = helper.getBlockState(base3.above());
			helper.assertTrue(reactor.is(ModBlocks.SMALL_REACTOR) && FootprintBlock.orientation(reactor) == ShapeOrientation.EAST_UP,
				"réacteur posé : " + reactor);
			helper.assertTrue(ConstructionToolItem.selection(inventory.getItem(8)) == null, "la sélection de l'outil a changé");
			helper.assertValueEqual(shortcutCount(player), 3, "raccourcis après les poses");
		} finally {
			ConstructionTests.remove(helper, player);
		}
		helper.succeed();
	}

	// --- Corrections après revue ------------------------------------------------------------------------------

	/**
	 * Étagères alimentées (revue, B1) : trois étagères reliées échangent toute la barre. Les raccourcis n'entrent dans aucune
	 * (supprimés), les vrais objets s'échangent ; un second joueur sans outil qui refait l'échange ne récupère aucun raccourci.
	 * Aucun objet perdu ni dupliqué.
	 */
	@GameTest
	public void poweredShelvesNeverKeepIt(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		List<BlockPos> shelves = List.of(new BlockPos(1, 2, 4), new BlockPos(2, 2, 4), new BlockPos(3, 2, 4));
		for (BlockPos pos : shelves) {
			helper.setBlock(pos.below(), Blocks.REDSTONE_BLOCK);
		}
		for (BlockPos pos : shelves) {
			helper.setBlock(pos, Blocks.ACACIA_SHELF.defaultBlockState().setValue(ShelfBlock.FACING, Direction.NORTH).setValue(ShelfBlock.POWERED, true));
		}
		ShelfBlock shelfBlock = (ShelfBlock) Blocks.ACACIA_SHELF;
		helper.assertValueEqual(shelfBlock.getAllBlocksConnectedTo(level, helper.absolutePos(shelves.get(1))).size(), 3, "étagères reliées");
		helper.getBlockEntity(shelves.get(1), ShelfBlockEntity.class).setItem(0, new ItemStack(Items.STICK, 4));
		ServerPlayer builder = ConstructionTests.survivalPlayer(helper, new BlockPos(2, 1, 2));
		ServerPlayer other = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(2, 1, 2), "mock-sans-outil-etagere");
		try {
			Inventory inventory = builder.getInventory();
			inventory.setItem(20, new ItemStack(ModItems.CONSTRUCTION_TOOL));
			for (int slot : new int[] {0, 2, 4, 6, 8}) {
				inventory.setItem(slot, shortcutOf(ModBlocks.REFINERY));
			}
			inventory.setItem(1, new ItemStack(Items.DIRT, 5));
			inventory.setItem(5, new ItemStack(Items.BREAD, 3));
			inventory.setItem(7, new ItemStack(Items.APPLE, 2));
			inventory.setSelectedSlot(0);
			useShelf(builder, helper.absolutePos(shelves.get(1)));
			for (BlockPos pos : shelves) {
				helper.assertTrue(!containsShortcut(helper.getBlockEntity(pos, ShelfBlockEntity.class)), "raccourci sur l'étagère " + pos);
			}
			helper.assertValueEqual(shortcutCount(builder), 0, "raccourcis restés après l'échange de rangée");
			helper.assertTrue(inventory.getItem(3).is(Items.STICK), "le bâton de l'étagère n'est pas venu dans la barre : " + inventory.getItem(3));

			useShelf(other, helper.absolutePos(shelves.get(0)));
			helper.assertValueEqual(shortcutCount(other), 0, "raccourci récupéré par un joueur sans outil");
			for (BlockPos pos : shelves) {
				helper.assertTrue(!containsShortcut(helper.getBlockEntity(pos, ShelfBlockEntity.class)), "raccourci sur l'étagère " + pos);
			}
			for (var expected : List.of(new ItemStack(Items.DIRT, 5), new ItemStack(Items.BREAD, 3), new ItemStack(Items.APPLE, 2),
				new ItemStack(Items.STICK, 4))) {
				int total = builder.getInventory().countItem(expected.getItem()) + other.getInventory().countItem(expected.getItem());
				for (BlockPos pos : shelves) {
					for (ItemStack stack : helper.getBlockEntity(pos, ShelfBlockEntity.class).getItems()) {
						if (stack.is(expected.getItem())) {
							total += stack.getCount();
						}
					}
				}
				helper.assertValueEqual(total, expected.getCount(), "objets " + expected.getItem() + " après les échanges");
			}
		} finally {
			ConstructionTests.remove(helper, builder);
			ConstructionTests.remove(helper, other);
		}
		helper.succeed();
	}

	/**
	 * Filet des conteneurs de blocs (revue, B1) : écrire un raccourci dans un coffre, un four, un entonnoir, un pot décoré ou un cargo
	 * du mod laisse l'emplacement vide ; un vrai objet s'y écrit normalement. Étagère : par l'échange, seul chemin d'un joueur (son
	 * {@code setItem} d'interface ne sert qu'aux entonnoirs, dont les sources sont elles-mêmes gardées).
	 */
	@GameTest
	public void containerWritesRefuseIt(GameTestHelper helper) {
		BlockPos chest = new BlockPos(1, 1, 1);
		BlockPos furnace = new BlockPos(2, 1, 1);
		BlockPos hopper = new BlockPos(3, 1, 1);
		BlockPos pot = new BlockPos(4, 1, 1);
		BlockPos shelf = new BlockPos(5, 1, 1);
		BlockPos cargo = new BlockPos(6, 1, 1);
		helper.setBlock(chest, Blocks.CHEST);
		helper.setBlock(furnace, Blocks.FURNACE);
		helper.setBlock(hopper, Blocks.HOPPER);
		helper.setBlock(pot, Blocks.DECORATED_POT);
		helper.setBlock(shelf, Blocks.ACACIA_SHELF);
		helper.setBlock(cargo, ModBlocks.SMALL_CARGO_CONTAINER);
		List<Container> containers = List.of(helper.getBlockEntity(chest, ChestBlockEntity.class),
			helper.getBlockEntity(furnace, AbstractFurnaceBlockEntity.class), helper.getBlockEntity(hopper, HopperBlockEntity.class),
			helper.getBlockEntity(pot, DecoratedPotBlockEntity.class), helper.getBlockEntity(cargo, CargoContainerBlockEntity.class));
		for (Container container : containers) {
			container.setItem(0, shortcutOf(ModBlocks.REFINERY));
			helper.assertTrue(container.getItem(0).isEmpty(), "raccourci écrit dans " + container);
			container.setItem(0, new ItemStack(Items.COAL, 3));
			helper.assertTrue(container.getItem(0).is(Items.COAL), "vrai objet refusé par " + container);
		}
		helper.getBlockEntity(pot, DecoratedPotBlockEntity.class).setTheItem(shortcutOf(ModBlocks.REFINERY));
		helper.assertTrue(helper.getBlockEntity(pot, DecoratedPotBlockEntity.class).getTheItem().isEmpty(), "raccourci dans le pot");
		ShelfBlockEntity shelfEntity = helper.getBlockEntity(shelf, ShelfBlockEntity.class);
		ItemStack previous = shelfEntity.swapItemNoUpdate(1, shortcutOf(ModBlocks.REFINERY));
		helper.assertTrue(previous.isEmpty() && shelfEntity.getItem(1).isEmpty(), "raccourci posé sur l'étagère par échange");
		helper.succeed();
	}

	/**
	 * Pipette sur un bloc caché (revue, I1 : tête de rotor) : refusée, pour l'outil comme pour un raccourci tenu ; le raccourci garde
	 * son bloc et reste dans la barre après le balayage.
	 */
	@GameTest
	public void hiddenBlocksAreNeverSelected(GameTestHelper helper) {
		ServerPlayer player = ConstructionTests.survivalPlayer(helper, FEET);
		try {
			Inventory inventory = player.getInventory();
			inventory.setSelectedSlot(0);
			inventory.setItem(0, new ItemStack(ModItems.CONSTRUCTION_TOOL));
			helper.assertTrue(ConstructionToolItem.select(player, InteractionHand.MAIN_HAND, id(ModBlocks.REFINERY), (byte) -1), "sélection refusée");
			helper.assertTrue(!ConstructionToolItem.select(player, InteractionHand.MAIN_HAND, id(ModBlocks.ROTOR_HEAD), (byte) -1),
				"bloc caché sélectionné sur l'outil");
			ConstructionToolItem.pick(player, InteractionHand.MAIN_HAND, ModBlocks.ROTOR_HEAD.defaultBlockState());
			helper.assertValueEqual(ConstructionToolItem.selectedBlock(inventory.getItem(0)), ModBlocks.REFINERY, "pipette d'un bloc caché sur l'outil");

			inventory.setItem(0, shortcutOf(ModBlocks.REFINERY));
			ConstructionToolItem.pick(player, InteractionHand.MAIN_HAND, ModBlocks.ROTOR_HEAD.defaultBlockState());
			ConstructionShortcuts.sweepAndSync(player);
			helper.assertTrue(isShortcutOf(inventory.getItem(0), ModBlocks.REFINERY), "raccourci perdu par la pipette d'un bloc caché");
		} finally {
			ConstructionTests.remove(helper, player);
		}
		helper.succeed();
	}

	/**
	 * Copie de bloc en survie (revue, M1), barre pleine : le bloc de l'inventaire vient à la place d'un vrai objet, pas du raccourci
	 * sélectionné.
	 */
	@GameTest
	public void survivalPickBlockSparesShortcuts(GameTestHelper helper) {
		BlockPos stone = new BlockPos(3, 1, 4);
		helper.setBlock(stone, Blocks.STONE);
		ServerPlayer player = ConstructionTests.survivalPlayer(helper, FEET);
		try {
			Inventory inventory = player.getInventory();
			inventory.setSelectedSlot(0);
			inventory.setItem(0, shortcutOf(ModBlocks.REFINERY));
			for (int slot = 1; slot < Inventory.getSelectionSize(); slot++) {
				inventory.setItem(slot, new ItemStack(Items.DIRT));
			}
			inventory.setItem(9, new ItemStack(Items.STONE, 7));
			player.connection.handlePickItemFromBlock(new ServerboundPickItemFromBlockPacket(helper.absolutePos(stone), false));
			helper.assertTrue(isShortcutOf(inventory.getItem(0), ModBlocks.REFINERY), "raccourci chassé par la copie de bloc");
			int picked = inventory.getSelectedSlot();
			helper.assertTrue(picked != 0 && inventory.getItem(picked).is(Items.STONE), "pierre pas venue dans la barre : emplacement " + picked);
			helper.assertTrue(inventory.getItem(9).is(Items.DIRT), "la terre n'a pas pris la place de la pierre");
			helper.assertValueEqual(inventory.countItem(Items.DIRT), 8, "terre après la copie de bloc");
		} finally {
			ConstructionTests.remove(helper, player);
		}
		helper.succeed();
	}

	/**
	 * Créatif (revue, M5) : un sac ou une boîte de Shulker qui contient un raccourci est écrit sans lui (le reste du contenu garde
	 * sa place) ; lâché, il tombe sans lui.
	 */
	@GameTest
	public void creativeNestedShortcutsAreStripped(GameTestHelper helper) {
		ServerPlayer player = ConstructionTests.player(helper, GameType.CREATIVE, FEET, "mock-creatif-sac");
		try {
			ItemStack shortcut = shortcutOf(ModBlocks.REFINERY);
			ItemStack apple = new ItemStack(Items.APPLE, 3);
			ItemStack bundle = new ItemStack(Items.BUNDLE);
			bundle.set(DataComponents.BUNDLE_CONTENTS, new BundleContents(List.of(ItemStackTemplate.fromNonEmptyStack(shortcut),
				ItemStackTemplate.fromNonEmptyStack(apple))));
			ItemStack box = new ItemStack(Items.SHULKER_BOX);
			ItemStack inner = bundle.copy();
			box.set(DataComponents.CONTAINER, ItemContainerContents.fromItems(List.of(shortcut.copy(), apple.copy(), inner)));

			creativeSlot(player, InventoryMenu.USE_ROW_SLOT_START + 1, bundle.copy());
			BundleContents written = player.getInventory().getItem(1).get(DataComponents.BUNDLE_CONTENTS);
			helper.assertTrue(written != null && written.itemCopyStream().noneMatch(ConstructionShortcuts::isShortcut), "raccourci resté dans le sac");
			helper.assertTrue(written.itemCopyStream().anyMatch(stack -> stack.is(Items.APPLE) && stack.getCount() == 3), "pommes perdues du sac");

			creativeSlot(player, 15, box.copy());
			ItemStack writtenBox = player.getInventory().getItem(15);
			helper.assertTrue(writtenBox.is(Items.SHULKER_BOX), "boîte non écrite");
			helper.assertTrue(ConstructionShortcuts.withoutNestedShortcuts(writtenBox, 0) == writtenBox, "raccourci resté dans la boîte : "
				+ writtenBox.get(DataComponents.CONTAINER));

			int before = itemEntities(helper, player).size();
			creativeSlot(player, -1, bundle.copy());
			List<ItemEntity> dropped = itemEntities(helper, player);
			helper.assertValueEqual(dropped.size(), before + 1, "sac lâché");
			helper.assertTrue(dropped.stream().allMatch(item -> ConstructionShortcuts.withoutNestedShortcuts(item.getItem(), 0) == item.getItem()),
				"raccourci dans un sac lâché");
			dropped.forEach(ItemEntity::discard);
		} finally {
			ConstructionTests.remove(helper, player);
		}
		helper.succeed();
	}

	/**
	 * Rangement (revue, M6) : sans emplacement libre, le vrai objet remplacé se range sur les piles identiques entamées si elles
	 * peuvent tout prendre ; sinon refus, rien ne bouge.
	 */
	@GameTest
	public void stashMergesIntoPartialStacks(GameTestHelper helper) {
		ServerPlayer player = ConstructionTests.player(helper, GameType.CREATIVE, FEET, "mock-rangement");
		try {
			Inventory inventory = player.getInventory();
			for (int slot = Inventory.getSelectionSize(); slot < Inventory.INVENTORY_SIZE; slot++) {
				inventory.setItem(slot, new ItemStack(Items.DIRT, 64));
			}
			inventory.setItem(12, new ItemStack(Items.BREAD, 60));
			inventory.setItem(30, new ItemStack(Items.BREAD, 62));
			inventory.setItem(2, new ItemStack(Items.BREAD, 5));
			helper.assertValueEqual(ConstructionShortcuts.create(player, 2, id(ModBlocks.REFINERY)), Outcome.DONE, "rangement sur des piles entamées");
			helper.assertTrue(isShortcutOf(inventory.getItem(2), ModBlocks.REFINERY), "raccourci absent après le rangement");
			helper.assertValueEqual(inventory.countItem(Items.BREAD), 127, "pain après le rangement");
			inventory.setItem(3, new ItemStack(Items.BREAD, 5));
			helper.assertValueEqual(ConstructionShortcuts.create(player, 3, id(ModBlocks.REFINERY)), Outcome.INVENTORY_FULL, "piles trop pleines");
			helper.assertTrue(inventory.getItem(3).is(Items.BREAD) && inventory.getItem(3).getCount() == 5, "le pain a bougé malgré le refus");
		} finally {
			ConstructionTests.remove(helper, player);
		}
		helper.succeed();
	}

	/**
	 * Retour au joueur (revue, M9), par la sonde des paquets : un clic pour une édition faite, rien pour une édition sans effet, une
	 * note grave pour un refus ; sous un déluge, un seul avertissement de débit par seconde.
	 */
	@GameTest
	public void feedbackSoundsFollowTheServer(GameTestHelper helper) {
		PacketProbe probe = PacketProbe.spawn(helper, GameType.CREATIVE, FEET, "mock-retour");
		try {
			ServerPlayer player = probe.player;
			probe.reset();
			helper.assertValueEqual(ConstructionShortcuts.handle(player, ConstructionShortcutPayload.create(0, id(ModBlocks.REFINERY))), Outcome.DONE,
				"création");
			helper.assertValueEqual(sounds(probe, true), 1, "clic après la création");
			helper.assertValueEqual(ConstructionShortcuts.handle(player, ConstructionShortcutPayload.create(0, id(ModBlocks.REFINERY))),
				Outcome.UNCHANGED, "même bloc");
			helper.assertValueEqual(sounds(probe, true) + sounds(probe, false), 1, "son pour une édition sans effet");
			helper.assertValueEqual(ConstructionShortcuts.handle(player, ConstructionShortcutPayload.remove(5)), Outcome.INVALID, "vide");
			helper.assertValueEqual(sounds(probe, false), 1, "note grave après un refus");
			probe.reset();
			for (int i = 0; i < 12; i++) {
				ConstructionShortcuts.handle(player, ConstructionShortcutPayload.create(0, id(ModBlocks.REFINERY)));
			}
			helper.assertValueEqual(sounds(probe, false), 1, "avertissements de débit dans la seconde");
		} finally {
			probe.remove(helper);
		}
		helper.succeed();
	}

	// --- Aides -----------------------------------------------------------------------------------------------

	/** Sons d'édition reçus par la sonde : clics ({@code accepted}) ou notes graves. */
	private static int sounds(PacketProbe probe, boolean accepted) {
		return (int) probe.received().stream().filter(r -> r.packet() instanceof ClientboundSoundPacket sound
			&& sound.getSound().value() == (accepted ? SESound.UI_CLICK.event() : SoundEvents.NOTE_BLOCK_BASS.value())).count();
	}

	/** Clic droit sur la face avant d'une étagère tournée vers le nord, par le vrai paquet du serveur. */
	private static void useShelf(ServerPlayer player, BlockPos absolute) {
		player.connection.handleUseItemOn(new ServerboundUseItemOnPacket(InteractionHand.MAIN_HAND,
			new BlockHitResult(new Vec3(absolute.getX() + 0.5, absolute.getY() + 0.5, absolute.getZ()), Direction.NORTH, absolute, false), 1));
	}

	private static Identifier id(Block block) {
		return BuiltInRegistries.BLOCK.getKey(block);
	}

	private static ItemStack shortcutOf(Block block) {
		return ConstructionShortcuts.shortcut(block);
	}

	private static boolean isShortcutOf(ItemStack stack, Block block) {
		return ConstructionShortcuts.isShortcut(stack) && ConstructionToolItem.selectedBlock(stack) == block;
	}

	/** Raccourcis du joueur : inventaire entier, curseurs des menus, grille d'artisanat. */
	private static int shortcutCount(ServerPlayer player) {
		int count = 0;
		for (ItemStack stack : player.getInventory()) {
			if (ConstructionShortcuts.isShortcut(stack)) {
				count++;
			}
		}
		for (AbstractContainerMenu menu : List.of(player.inventoryMenu, player.containerMenu)) {
			if (ConstructionShortcuts.isShortcut(menu.getCarried())) {
				count++;
			}
			for (Slot slot : menu.slots) {
				if (slot.container != player.getInventory() && ConstructionShortcuts.isShortcut(slot.getItem())) {
					count++;
				}
			}
			if (player.containerMenu == player.inventoryMenu) {
				break;
			}
		}
		return count;
	}

	private static boolean containsShortcut(Container container) {
		for (int i = 0; i < container.getContainerSize(); i++) {
			if (ConstructionShortcuts.isShortcut(container.getItem(i))) {
				return true;
			}
		}
		return false;
	}

	private static Block firstBlock(java.util.function.Predicate<Block> filter) {
		return BuiltInRegistries.BLOCK.stream().filter(filter).findFirst().orElseThrow(() -> new IllegalStateException("aucun bloc"));
	}

	/** Index, dans le menu, de l'emplacement {@code index} de l'inventaire du joueur. */
	private static int menuSlot(AbstractContainerMenu menu, Inventory inventory, int index) {
		for (Slot slot : menu.slots) {
			if (slot.container == inventory && slot.getContainerSlot() == index) {
				return slot.index;
			}
		}
		throw new IllegalStateException("emplacement " + index + " absent du menu " + menu);
	}

	/** Clic dans le menu ouvert, par le vrai paquet du serveur. */
	private static void click(ServerPlayer player, int slot, int button, ContainerInput input) {
		AbstractContainerMenu menu = player.containerMenu;
		player.connection.handleContainerClick(new ServerboundContainerClickPacket(menu.containerId, menu.getStateId(), (short) slot, (byte) button,
			input, new Int2ObjectOpenHashMap<>(), HashedStack.EMPTY));
	}

	private static void action(ServerPlayer player, ServerboundPlayerActionPacket.Action action) {
		player.connection.handlePlayerAction(new ServerboundPlayerActionPacket(action, BlockPos.ZERO, Direction.DOWN));
	}

	private static void creativeSlot(ServerPlayer player, int slot, ItemStack stack) {
		player.connection.handleSetCreativeModeSlot(new ServerboundSetCreativeModeSlotPacket(slot, stack));
	}

	/** Clic droit sur la face du dessus du bloc, par le vrai paquet du serveur. */
	private static void useOn(ServerPlayer player, BlockPos absolute) {
		player.connection.handleUseItemOn(new ServerboundUseItemOnPacket(InteractionHand.MAIN_HAND,
			new BlockHitResult(Vec3.atCenterOf(absolute).add(0.0, 0.5, 0.0), Direction.UP, absolute, false), 1));
	}

	/** Entités d'objet autour du joueur. */
	private static List<ItemEntity> itemEntities(GameTestHelper helper, ServerPlayer player) {
		return helper.getLevel().getEntitiesOfClass(ItemEntity.class, new AABB(player.blockPosition()).inflate(4.0));
	}
}
