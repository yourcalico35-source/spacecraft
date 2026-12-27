package com.spacecraft.test;

import com.spacecraft.SpaceCraft;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.block.multicell.FootprintBlock;
import com.spacecraft.content.blockentity.BulkDrops;
import com.spacecraft.content.blockentity.CargoContainerBlockEntity;
import com.spacecraft.content.menu.LargeCargoMenu;
import com.spacecraft.content.recipe.MachineRecipes;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.grid.construction.ComponentSource;
import com.spacecraft.grid.construction.ConstructionService;
import com.spacecraft.grid.construction.ConveyorComponentSource;
import com.spacecraft.grid.construction.ItemSink;
import com.spacecraft.grid.conveyor.ConveyorEndpoint;
import com.spacecraft.grid.conveyor.ConveyorNetwork;
import com.spacecraft.logic.ActionTarget;
import com.spacecraft.logic.EventCondition;
import com.spacecraft.logic.EventControllerBlockEntity;
import com.spacecraft.logic.LogicSettings;
import com.spacecraft.logic.PropertyRegistry;
import com.spacecraft.logic.program.ProgrammableBlockEntity;
import com.spacecraft.network.ShipSync;
import com.spacecraft.network.payload.PilotStatusPayload;
import com.spacecraft.network.payload.ShipInteractPayload;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.script.Builtin;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.assembly.ShipAssembler;
import com.spacecraft.ship.assembly.ShipDisassembler;
import com.spacecraft.ship.assembly.ShipOperationResult;
import com.spacecraft.ship.interact.ShipInteractionService;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.tools.ShipTools;
import io.netty.buffer.Unpooled;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.zip.Deflater;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.NonNullList;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.Tag;
import net.minecraft.network.HashedStack;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundContainerSetContentPacket;
import net.minecraft.network.protocol.game.ClientboundContainerSetSlotPacket;
import net.minecraft.network.protocol.game.ServerboundContainerButtonClickPacket;
import net.minecraft.network.protocol.game.ServerboundContainerClickPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.ItemContainerContents;
import net.minecraft.world.item.component.ItemLore;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.HopperBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.HopperBlockEntity;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.scores.PlayerTeam;

/**
 * Grand conteneur de 729 emplacements (BLOCS_GRANDE_TAILLE_DESIGN §4) : sauvegarde au-delà du 256e emplacement, contenu rendu une seule fois
 * et par piles entières sur tous les chemins de casse, menu ouvert pendant un retrait, un assemblage ou un désassemblage, entonnoirs,
 * remplissage, taille du paquet d'ouverture. Total d'objets constant partout, sorte par sorte. Changement de dimension :
 * {@link DuplicationGameTests} ; transfert de connecteur : {@link ConnectorTransferGameTests} ; écran : {@code LargeCargoClientGameTest}.
 */
public class LargeCargoGameTests {
	private static final String NO_GRAVITY = TopologyTests.NO_GRAVITY;
	private static final String WIDE = TopologyTests.WIDE;
	private static final Block CARGO = ModBlocks.LARGE_CARGO_CONTAINER_3X3X3;
	private static final int SLOTS = 729;
	/** Bornes de l'octet de vanilla et du conteneur. */
	private static final int[] EDGES = {0, 255, 256, 728};
	/** Coin bas du conteneur posé dans la scène, sur un sol d'armure en y = 1. */
	private static final BlockPos CORNER = new BlockPos(6, 2, 6);

	// --- Aides ------------------------------------------------------------------------------------------------------

	/** Sol d'armure et grand conteneur dessus ; renvoie sa case principale (relative). */
	private static BlockPos place(GameTestHelper helper) {
		for (int x = 5; x <= 9; x++) {
			for (int z = 5; z <= 9; z++) {
				helper.setBlock(new BlockPos(x, 1, z), ModBlocks.LIGHT_ARMOR_BLOCK);
			}
		}
		BlockPos main = Footprints.mainAt(CARGO, CORNER, ShapeOrientation.SOUTH_UP);
		Footprints.place(helper, CARGO, main, ShapeOrientation.SOUTH_UP);
		return main;
	}

	private static CargoContainerBlockEntity cargo(GameTestHelper helper, BlockPos main) {
		CargoContainerBlockEntity cargo = helper.getBlockEntity(main, CargoContainerBlockEntity.class);
		helper.assertValueEqual(cargo.getContainerSize(), SLOTS, "emplacements");
		return cargo;
	}

	private static ShipEntity assemble(GameTestHelper helper, BlockPos at) {
		ShipOperationResult result = ShipAssembler.assemble(helper.getLevel(), helper.absolutePos(at));
		helper.assertTrue(result.success(), "assemblage refusé : " + result.message().getString());
		return result.ship();
	}

	private static ItemStack named(ItemStack stack, String name) {
		stack.set(DataComponents.CUSTOM_NAME, Component.literal(name));
		return stack;
	}

	/** Boîte de shulker remplie de 27 outils usés et nommés, tous différents, avec trois lignes de description. */
	private static ItemStack shulker(int id) {
		List<ItemStack> inside = new ArrayList<>();
		for (int i = 0; i < 27; i++) {
			ItemStack tool = named(new ItemStack(i % 2 == 0 ? Items.DIAMOND_PICKAXE : Items.NETHERITE_SWORD), "Objet " + id + "/" + i);
			tool.setDamageValue(1 + (id * 31 + i * 17) % 1_000);
			tool.set(DataComponents.LORE, new ItemLore(List.of(Component.literal("Rangé dans la boîte " + id), Component.literal("Place numéro " + i),
				Component.literal("Série " + Integer.toHexString((id * 27 + i) * 0x9E3779B9)))));
			inside.add(tool);
		}
		ItemStack box = new ItemStack(Items.SHULKER_BOX);
		box.set(DataComponents.CONTAINER, ItemContainerContents.fromItems(inside));
		return box;
	}

	/** Quatre piles reconnaissables aux bornes ({@link #EDGES}). */
	private static void fillEdges(Container cargo) {
		cargo.setItem(0, new ItemStack(Items.IRON_INGOT, 11));
		cargo.setItem(255, named(new ItemStack(Items.IRON_INGOT, 22), "Avant la borne"));
		cargo.setItem(256, shulker(256));
		cargo.setItem(728, new ItemStack(Items.DIAMOND, 33));
	}

	private static List<ItemStack> copy(Container container) {
		List<ItemStack> stacks = new ArrayList<>();
		for (int slot = 0; slot < container.getContainerSize(); slot++) {
			stacks.add(container.getItem(slot).copy());
		}
		return stacks;
	}

	private static void assertSame(GameTestHelper helper, List<ItemStack> expected, Container found, String where) {
		helper.assertValueEqual(found.getContainerSize(), expected.size(), where + " : emplacements");
		for (int slot = 0; slot < expected.size(); slot++) {
			helper.assertTrue(ItemStack.matches(expected.get(slot), found.getItem(slot)),
				where + " : emplacement " + slot + ", attendu " + expected.get(slot) + ", trouvé " + found.getItem(slot));
		}
	}

	/**
	 * 729 piles : 300 × 10 fers, 200 × 5 fers nommés, 100 × 64 diamants, 129 épées (non empilables). Regroupées : 47 + 16 + 100 + 129.
	 */
	private static final int GROUPED = 47 + 16 + 100 + 129;

	private static void fill(Container cargo) {
		for (int slot = 0; slot < SLOTS; slot++) {
			// Sortes mêlées d'un bout à l'autre du conteneur (257 est premier avec 729).
			int i = slot * 257 % SLOTS;
			cargo.setItem(slot, i < 300 ? new ItemStack(Items.IRON_INGOT, 10) : i < 500 ? named(new ItemStack(Items.IRON_INGOT, 5), "Lot")
				: i < 600 ? new ItemStack(Items.DIAMOND, 64) : new ItemStack(Items.IRON_SWORD));
		}
	}

	private static void add(Map<String, Integer> tally, ItemStack stack) {
		if (!stack.isEmpty()) {
			tally.merge(BuiltInRegistries.ITEM.getKey(stack.getItem()) + stack.getComponentsPatch().toString(), stack.getCount(), Integer::sum);
		}
	}

	private static Map<String, Integer> tally(Iterable<ItemStack> stacks) {
		Map<String, Integer> tally = new TreeMap<>();
		stacks.forEach(stack -> add(tally, stack));
		return tally;
	}

	private static List<ItemEntity> ground(GameTestHelper helper) {
		return helper.getLevel().getEntitiesOfClass(ItemEntity.class, helper.getBounds().inflate(2.0));
	}

	/** Objets des joueurs (inventaire et curseur), du sol et des conteneurs donnés, sorte par sorte. */
	private static Map<String, Integer> total(GameTestHelper helper, List<ServerPlayer> players, Container... containers) {
		Map<String, Integer> tally = new TreeMap<>();
		for (ServerPlayer player : players) {
			add(tally, player.containerMenu.getCarried());
			for (int slot = 0; slot < player.getInventory().getContainerSize(); slot++) {
				add(tally, player.getInventory().getItem(slot));
			}
		}
		for (Container container : containers) {
			for (int slot = 0; slot < container.getContainerSize(); slot++) {
				add(tally, container.getItem(slot));
			}
		}
		ground(helper).forEach(item -> add(tally, item.getItem()));
		return tally;
	}

	private static void click(ServerPlayer player, int containerId, int slot, ContainerInput input) {
		player.connection.handleContainerClick(new ServerboundContainerClickPacket(containerId, player.containerMenu.getStateId(), (short) slot, (byte) 0,
			input, new Int2ObjectOpenHashMap<>(), HashedStack.EMPTY));
	}

	// --- Sauvegarde ---------------------------------------------------------------------------------------------------

	/** Emplacements 0, 255, 256 et 728 : bloc relu, à bord, vaisseau relu de son NBT, puis reposé au sol. Rien au sol, rien de déplacé. */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, maxTicks = 60)
	public void everySlotSurvivesSavingAssemblyAndLanding(GameTestHelper helper) {
		BlockPos main = place(helper);
		CargoContainerBlockEntity cargo = cargo(helper, main);
		fillEdges(cargo);
		List<ItemStack> expected = copy(cargo);
		CompoundTag saved = cargo.saveWithFullMetadata(helper.getLevel().registryAccess());
		helper.assertTrue(BlockEntity.loadStatic(cargo.getBlockPos(), cargo.getBlockState(), saved, helper.getLevel().registryAccess())
			instanceof CargoContainerBlockEntity, "bloc relu");
		assertSame(helper, expected, (Container) BlockEntity.loadStatic(cargo.getBlockPos(), cargo.getBlockState(), saved, helper.getLevel().registryAccess()),
			"relu du NBT");
		ShipEntity ship = assemble(helper, main);
		BlockPos local = GasGameTests.local(helper, ship, main);
		assertSame(helper, expected, TopologyTests.hosted(helper, ship, local, CargoContainerBlockEntity.class), "à bord");
		helper.runAfterDelay(2, () -> {
			CompoundTag shipTag = TopologyTests.save(helper, ship);
			ship.remove(Entity.RemovalReason.UNLOADED_TO_CHUNK);
			ShipEntity reloaded = DockingGameTests.reload(helper, shipTag);
			helper.runAfterDelay(2, () -> {
				assertSame(helper, expected, TopologyTests.hosted(helper, reloaded, local, CargoContainerBlockEntity.class), "vaisseau relu");
				ShipOperationResult landed = ShipDisassembler.disassemble(reloaded);
				helper.assertTrue(landed.success(), "désassemblage refusé : " + landed.message().getString());
				assertSame(helper, expected, cargo(helper, main), "reposé");
				helper.assertTrue(ground(helper).isEmpty(), "objets au sol");
				helper.succeed();
			});
		});
	}

	/** Un conteneur d'au plus 256 emplacements garde le format de vanilla (emplacement sur un octet) ; le grand a un numéro entier. */
	@GameTest(maxTicks = 20)
	public void smallerContainersKeepTheirFormat(GameTestHelper helper) {
		Map<Block, Integer> last = Map.of(ModBlocks.SMALL_CARGO_CONTAINER, 26, ModBlocks.LARGE_CARGO_CONTAINER, 53, CARGO, 728);
		last.forEach((block, slot) -> {
			BlockEntity blockEntity = new CargoContainerBlockEntity(BlockPos.ZERO, block.defaultBlockState());
			((Container) blockEntity).setItem(slot, new ItemStack(Items.DIAMOND, 7));
			CompoundTag tag = blockEntity.saveWithoutMetadata(helper.getLevel().registryAccess());
			CompoundTag entry = tag.getListOrEmpty("Items").getCompoundOrEmpty(0);
			helper.assertValueEqual(entry.getId(), Tag.TAG_COMPOUND, "entrée");
			helper.assertValueEqual(entry.get("Slot").getId(), block == CARGO ? Tag.TAG_INT : Tag.TAG_BYTE, block + " : type du numéro");
			helper.assertValueEqual(entry.getIntOr("Slot", -1), slot, block + " : numéro");
		});
		helper.succeed();
	}

	/**
	 * 729 boîtes de shulker pleines d'objets nommés, tous différents : le paquet d'ouverture passe sous les limites du réseau (8 Mio non
	 * compressé, 2 Mio compressé), se relit à l'identique, et le NBT du bloc aussi.
	 */
	@GameTest(structure = WIDE, maxTicks = 200)
	public void fullOfFilledShulkersStillOpensAndSaves(GameTestHelper helper) throws Exception {
		CargoContainerBlockEntity cargo = cargo(helper, place(helper));
		for (int slot = 0; slot < SLOTS; slot++) {
			cargo.setItem(slot, shulker(slot));
		}
		List<ItemStack> expected = copy(cargo);
		RegistryFriendlyByteBuf buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), helper.getLevel().registryAccess());
		try {
			ClientboundContainerSetContentPacket.STREAM_CODEC.encode(buf, new ClientboundContainerSetContentPacket(1, 1, expected, ItemStack.EMPTY));
			byte[] bytes = new byte[buf.readableBytes()];
			buf.getBytes(buf.readerIndex(), bytes);
			Deflater deflater = new Deflater();
			deflater.setInput(bytes);
			deflater.finish();
			int compressed = deflater.deflate(new byte[bytes.length + 1024]);
			deflater.end();
			ClientboundContainerSetContentPacket read = ClientboundContainerSetContentPacket.STREAM_CODEC.decode(buf);
			for (int slot = 0; slot < SLOTS; slot++) {
				helper.assertTrue(ItemStack.matches(expected.get(slot), read.items().get(slot)), "relu du paquet : emplacement " + slot);
			}
			CompoundTag saved = cargo.saveWithFullMetadata(helper.getLevel().registryAccess());
			java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
			NbtIo.writeCompressed(saved, out);
			CompoundTag back = NbtIo.readCompressed(new java.io.ByteArrayInputStream(out.toByteArray()), NbtAccounter.unlimitedHeap());
			assertSame(helper, expected, (Container) BlockEntity.loadStatic(cargo.getBlockPos(), cargo.getBlockState(), back, helper.getLevel().registryAccess()),
				"relu du disque");
			SpaceCraft.LOGGER.info("[GrandConteneur] 729 boîtes pleines : paquet {} Kio ({} Kio compressé), NBT {} Kio compressé", bytes.length / 1024,
				compressed / 1024, out.size() / 1024);
			helper.assertTrue(bytes.length < 8 << 20, "paquet trop gros : " + bytes.length);
			helper.assertTrue(compressed < (2 << 20) - 1024, "paquet compressé trop gros : " + compressed);
		} finally {
			buf.release();
			cargo.clearContent();
		}
		helper.succeed();
	}

	// --- Casse ------------------------------------------------------------------------------------------------------

	/** Compte ce qui est tombé, puis l'enlève : tout le contenu, une seule fois, en {@link #GROUPED} entités au plus par piles entières. */
	private static void assertDroppedOnce(GameTestHelper helper, Map<String, Integer> expected, String path) {
		List<ItemEntity> items = ground(helper);
		Map<String, Integer> found = new TreeMap<>();
		int stacks = 0;
		for (ItemEntity item : items) {
			String key = BuiltInRegistries.ITEM.getKey(item.getItem().getItem()) + item.getItem().getComponentsPatch().toString();
			// Le reste (composants du bloc démonté) n'est pas du contenu.
			if (expected.containsKey(key)) {
				add(found, item.getItem());
				stacks++;
			}
			item.discard();
		}
		helper.assertValueEqual(found, expected, path + " : contenu tombé");
		helper.assertValueEqual(stacks, GROUPED, path + " : entités du contenu");
	}

	/** Dans le monde : retrait de la case principale, d'une case secondaire, casse, meulage au sol, dégâts, explosion. */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, maxTicks = 60)
	public void everyBreakInTheWorldDropsTheContentOnce(GameTestHelper helper) {
		Map<String, Consumer<BlockPos>> paths = new java.util.LinkedHashMap<>();
		Level level = helper.getLevel();
		paths.put("case principale", main -> helper.setBlock(main, Blocks.AIR));
		paths.put("case secondaire", main -> helper.setBlock(CORNER.offset(2, 2, 2), Blocks.AIR));
		paths.put("casse sans butin", main -> level.destroyBlock(helper.absolutePos(CORNER.offset(0, 2, 0)), false));
		paths.put("meulage", main -> {
			GridContext context = ConstructionTests.context(helper, main);
			BlockPos corner = helper.absolutePos(CORNER.offset(2, 1, 0));
			for (int tick = 0; tick < 5_000 && !context.getBlockState(corner).isAir(); tick++) {
				ConstructionService.grind(context, corner, ComponentSource.CREATIVE, 10.0F, ItemSink.dropOrGive(context, corner, null));
			}
		});
		paths.put("dégâts", main -> ConstructionService.damage(ConstructionTests.context(helper, main), helper.absolutePos(CORNER.offset(1, 2, 2)), 1.0e6F,
			level.getRandom()));
		paths.put("explosion", main -> {
			Vec3 center = Vec3.atCenterOf(helper.absolutePos(CORNER.offset(2, 2, 2))).add(0.7, 0.7, 0.7);
			for (int blast = 0; blast < 100 && helper.getBlockState(main).is(CARGO); blast++) {
				level.explode(null, center.x, center.y, center.z, 5.0F, Level.ExplosionInteraction.TNT);
			}
		});
		paths.forEach((name, action) -> {
			BlockPos main = place(helper);
			CargoContainerBlockEntity cargo = cargo(helper, main);
			fill(cargo);
			Map<String, Integer> expected = tally(copy(cargo));
			action.accept(main);
			for (BlockPos cell : Footprints.cells(CARGO, main, ShapeOrientation.SOUTH_UP)) {
				helper.assertTrue(helper.getBlockState(cell).isAir(), name + " : case restée en " + cell.toShortString());
			}
			helper.assertTrue(cargo.isRemoved() && cargo.isEmpty(), name + " : ancien conteneur vide et retiré");
			assertDroppedOnce(helper, expected, name);
		});
		helper.succeed();
	}

	/** À bord : casse créative par une case secondaire, meulage, dégâts. */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, maxTicks = 60)
	public void everyBreakAboardDropsTheContentOnce(GameTestHelper helper) {
		ServerPlayer player = ConstructionTests.player(helper, net.minecraft.world.level.GameType.CREATIVE, new BlockPos(4, 2, 7));
		TestCleanups.always(helper, () -> ConstructionTests.remove(helper, player));
		for (String path : List.of("casse", "meulage", "dégâts")) {
			BlockPos main = place(helper);
			fill(cargo(helper, main));
			ShipEntity ship = assemble(helper, main);
			BlockPos local = GasGameTests.local(helper, ship, main);
			BlockPos corner = GasGameTests.local(helper, ship, CORNER.offset(0, 2, 2));
			CargoContainerBlockEntity cargo = TopologyTests.hosted(helper, ship, local, CargoContainerBlockEntity.class);
			Map<String, Integer> expected = tally(copy(cargo));
			GridContext context = ship.gridContext();
			switch (path) {
				case "casse" -> {
					ShipInteractGameTests.attach(helper, ship, player, Vec3.atBottomCenterOf(GasGameTests.local(helper, ship, new BlockPos(5, 2, 9))), 0.0F, 0.0F);
					ShipInteractionService.handle(player, ShipInteractGameTests.action(ship, corner, Direction.UP, ShipInteractPayload.Action.START_BREAK));
				}
				case "meulage" -> {
					for (int tick = 0; tick < 5_000 && !context.getBlockState(corner).isAir(); tick++) {
						ConstructionService.grind(context, corner, ComponentSource.CREATIVE, 10.0F, ItemSink.dropOrGive(context, corner, null));
					}
				}
				default -> ConstructionService.damage(context, corner, 1.0e6F, helper.getLevel().getRandom());
			}
			helper.assertTrue(ship.getBlockState(local).isAir() && ship.getBlockState(corner).isAir(), path + " : bloc encore à bord");
			helper.assertTrue(cargo.isEmpty(), path + " : ancien conteneur vide");
			assertDroppedOnce(helper, expected, path + " à bord");
			ship.discard();
		}
		helper.succeed();
	}

	/** Conteneur détaché de son vaisseau par une scission : il part avec tout son contenu, écran ouvert compris, et rien ne tombe. */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, maxTicks = 40)
	public void splitTakesTheWholeContentAway(GameTestHelper helper) {
		ShipBlockStorage storage = new ShipBlockStorage();
		// Plus gros que le conteneur : c'est lui qui se détache.
		TopologyTests.box(storage, new BlockPos(0, 0, 0), new BlockPos(3, 3, 2), TopologyTests.armor());
		BlockPos main = Footprints.mainAt(CARGO, new BlockPos(5, 0, 0), ShapeOrientation.SOUTH_UP);
		storage.setBlockState(new BlockPos(4, 0, 1), TopologyTests.armor());
		Footprints.put(storage, CARGO, main, ShapeOrientation.SOUTH_UP);
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(3, 2, 6));
		ServerPlayer player = ConstructionTests.survivalPlayer(helper, new BlockPos(8, 2, 11));
		TestCleanups.always(helper, () -> ConstructionTests.remove(helper, player));
		helper.runAfterDelay(2, () -> {
			CargoContainerBlockEntity cargo = TopologyTests.hosted(helper, ship, main, CargoContainerBlockEntity.class);
			fill(cargo);
			Map<String, Integer> expected = tally(copy(cargo));
			helper.assertTrue(player.openMenu(cargo).isPresent(), "écran ouvert");
			int menu = player.containerMenu.containerId;
			click(player, menu, 728, ContainerInput.PICKUP);
			TopologyTests.removeAndSplit(ship, new BlockPos(4, 0, 1));
			click(player, menu, 12, ContainerInput.QUICK_MOVE);
			ShipEntity child = TopologyTests.onlyChild(helper, ship);
			CargoContainerBlockEntity moved = null;
			var box = child.getStorage().bounds();
			for (BlockPos pos : BlockPos.betweenClosed(box.minX(), box.minY(), box.minZ(), box.maxX(), box.maxY(), box.maxZ())) {
				if (child.blockEntityHost().get(pos) instanceof CargoContainerBlockEntity found) {
					helper.assertTrue(moved == null, "conteneur en double");
					moved = found;
				}
			}
			helper.assertTrue(moved != null, "conteneur absent du morceau");
			helper.assertValueEqual(total(helper, List.of(player), moved), expected, "total");
			child.discard();
			ship.discard();
			helper.succeed();
		});
	}

	/** Regroupement : sortes séparées, pile pleine et objets non empilables intacts, total constant. */
	@GameTest(maxTicks = 20)
	public void groupingNeverMixesKinds(GameTestHelper helper) {
		NonNullList<ItemStack> stacks = NonNullList.create();
		for (int i = 0; i < 40; i++) {
			stacks.add(new ItemStack(Items.IRON_INGOT, 1 + i));
			stacks.add(named(new ItemStack(Items.IRON_INGOT, 3), i % 2 == 0 ? "A" : "B"));
			stacks.add(shulker(i % 3));
			stacks.add(new ItemStack(Items.ENDER_PEARL, 16));
			stacks.add(new ItemStack(Items.ENDER_PEARL, 5));
		}
		Map<String, Integer> before = tally(stacks);
		List<ItemStack> grouped = BulkDrops.grouped(stacks);
		helper.assertValueEqual(tally(grouped), before, "total par sorte");
		// Fer : 820 en 13 piles ; A et B : 60 chacun, une pile ; 40 boîtes ; perles : 40 pleines et 200 en 13.
		helper.assertValueEqual(grouped.size(), 13 + 2 + 40 + 40 + 13, "piles");
		helper.assertTrue(grouped.stream().allMatch(stack -> stack.getCount() <= stack.getMaxStackSize()), "pile trop grande");
		helper.succeed();
	}

	// --- Menu -------------------------------------------------------------------------------------------------------

	/**
	 * Deux joueurs dans le même conteneur, dont une pile au curseur. Le conteneur est retiré, meulé, assemblé ou désassemblé sous leurs
	 * yeux ; leurs clics suivants, partis avant la fermeture de l'écran, ne sortent plus rien. Total constant.
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, maxTicks = 80)
	public void openMenusNeverDuplicate(GameTestHelper helper) {
		List<ServerPlayer> players = List.of(ConstructionTests.survivalPlayer(helper, new BlockPos(5, 2, 10)),
			ConstructionTests.player(helper, net.minecraft.world.level.GameType.SURVIVAL, new BlockPos(9, 2, 10), "cargo-b"));
		TestCleanups.always(helper, () -> players.forEach(player -> ConstructionTests.remove(helper, player)));
		for (String path : List.of("case secondaire", "meulage", "assemblage", "désassemblage")) {
			BlockPos main = place(helper);
			CargoContainerBlockEntity cargo = cargo(helper, main);
			fill(cargo);
			ShipEntity ship = null;
			if (path.equals("désassemblage")) {
				ship = assemble(helper, main);
				cargo = TopologyTests.hosted(helper, ship, GasGameTests.local(helper, ship, main), CargoContainerBlockEntity.class);
			}
			Map<String, Integer> expected = total(helper, players, cargo);
			int[] menus = new int[2];
			for (int i = 0; i < 2; i++) {
				ServerPlayer player = players.get(i);
				helper.assertTrue(player.openMenu(cargo).isPresent() && player.containerMenu instanceof LargeCargoMenu
					&& player.containerMenu.stillValid(player), path + " : écran ouvert");
				menus[i] = player.containerMenu.containerId;
				click(player, menus[i], 700 + i, ContainerInput.QUICK_MOVE);
				// Les deux visent le même emplacement : le second n'y trouve plus rien.
				click(player, menus[i], 728, ContainerInput.QUICK_MOVE);
			}
			click(players.getFirst(), menus[0], 300, ContainerInput.PICKUP);
			helper.assertFalse(players.getFirst().containerMenu.getCarried().isEmpty(), path + " : pile au curseur");
			helper.assertValueEqual(total(helper, players, cargo), expected, path + " : total avant");

			CargoContainerBlockEntity after = null;
			switch (path) {
				case "case secondaire" -> helper.setBlock(CORNER.offset(0, 0, 0), Blocks.AIR);
				case "meulage" -> {
					GridContext context = ConstructionTests.context(helper, main);
					BlockPos at = helper.absolutePos(main);
					for (int tick = 0; tick < 5_000 && !context.getBlockState(at).isAir(); tick++) {
						ConstructionService.grind(context, at, ComponentSource.CREATIVE, 10.0F, ItemSink.dropOrGive(context, at, null));
					}
				}
				case "assemblage" -> {
					ship = assemble(helper, main);
					after = TopologyTests.hosted(helper, ship, GasGameTests.local(helper, ship, main), CargoContainerBlockEntity.class);
				}
				default -> {
					ShipOperationResult landed = ShipDisassembler.disassemble(ship);
					helper.assertTrue(landed.success(), "désassemblage refusé : " + landed.message().getString());
					after = cargo(helper, main);
				}
			}
			for (int i = 0; i < 2; i++) {
				for (int slot : new int[]{0, 100, 299, 500, 727}) {
					click(players.get(i), menus[i], slot, ContainerInput.QUICK_MOVE);
				}
				click(players.get(i), menus[i], 40, ContainerInput.PICKUP);
			}
			Map<String, Integer> found = after == null ? total(helper, players) : total(helper, players, after);
			// Le meulage lâche aussi les composants du bloc : seules les sortes du contenu comptent.
			found.keySet().retainAll(expected.keySet());
			helper.assertValueEqual(found, expected, path + " : total après");
			for (ServerPlayer player : players) {
				player.closeContainer();
				player.getInventory().clearContent();
			}
			ground(helper).forEach(Entity::discard);
			if (ship != null && !ship.isRemoved()) {
				ship.discard();
			} else if (after != null) {
				after.clearContent();
				helper.setBlock(main, Blocks.AIR);
			}
		}
		helper.succeed();
	}

	/** Maj-clic dans les deux sens, y compris au-delà de la fenêtre visible, et double-clic : total constant, emplacements justes. */
	@GameTest(structure = WIDE, maxTicks = 40)
	public void clicksReachEverySlot(GameTestHelper helper) {
		ServerPlayer player = ConstructionTests.survivalPlayer(helper, new BlockPos(7, 2, 10));
		TestCleanups.always(helper, () -> ConstructionTests.remove(helper, player));
		CargoContainerBlockEntity cargo = cargo(helper, place(helper));
		for (int slot = 0; slot < SLOTS; slot++) {
			cargo.setItem(slot, new ItemStack(slot == 728 ? Items.DIAMOND : Items.DIRT, slot == 728 ? 40 : 64));
		}
		player.openMenu(cargo);
		int menu = player.containerMenu.containerId;
		helper.assertValueEqual(player.containerMenu.slots.size(), SLOTS + 36, "emplacements du menu");
		click(player, menu, 728, ContainerInput.QUICK_MOVE);
		helper.assertValueEqual(player.getInventory().getItem(8).getCount(), 40, "dernier emplacement vers la barre rapide");
		helper.assertTrue(cargo.getItem(728).isEmpty(), "dernier emplacement vidé");
		// Le conteneur est plein sauf le dernier emplacement : le Maj-clic retour y va.
		click(player, menu, SLOTS + 27 + 8, ContainerInput.QUICK_MOVE);
		helper.assertValueEqual(cargo.getItem(728).getCount(), 40, "retour au dernier emplacement");
		// Pile prise puis double-clic : les diamants épars se rassemblent au curseur.
		for (int slot = 700; slot < 720; slot++) {
			cargo.setItem(slot, new ItemStack(Items.DIAMOND, 1));
		}
		click(player, menu, 728, ContainerInput.PICKUP);
		click(player, menu, 728, ContainerInput.PICKUP_ALL);
		helper.assertValueEqual(player.containerMenu.getCarried().getCount(), 60, "diamants rassemblés");
		click(player, menu, 728, ContainerInput.PICKUP);
		helper.assertValueEqual(cargo.getItem(728).getCount(), 60, "pile reposée");
		helper.succeed();
	}

	/** Nombre de paquets de la sorte {@code type} reçus par la sonde. */
	private static long received(PacketProbe probe, Class<?> type) {
		return probe.received().stream().filter(received -> type.isInstance(received.packet())).count();
	}

	/**
	 * Maj + double-clic pendant qu'un entonnoir remplit le conteneur : un seul paquet demande le transfert, et le contenu entier n'est
	 * jamais renvoyé. Référence du même test : des clics partis avant le changement coûtent chacun un renvoi des 765 emplacements. Une
	 * demande hors du menu, d'un joueur trop loin ou d'une sorte jamais cliquée ne déplace rien. Total d'objets constant.
	 */
	@GameTest(structure = WIDE, maxTicks = 200)
	public void sweepIsOneRequest(GameTestHelper helper) {
		PacketProbe probe = PacketProbe.spawn(helper, net.minecraft.world.level.GameType.SURVIVAL, new BlockPos(7, 2, 10), "cargo-sweep");
		TestCleanups.always(helper, () -> probe.remove(helper));
		ServerPlayer player = probe.player;
		BlockPos main = place(helper);
		CargoContainerBlockEntity cargo = cargo(helper, main);
		for (int slot = 0; slot < SLOTS; slot++) {
			cargo.setItem(slot, slot % 9 == 8 ? new ItemStack(Items.IRON_INGOT, 3) : slot % 9 == 7 ? ItemStack.EMPTY : new ItemStack(Items.DIRT, 2));
		}
		BlockPos above = CORNER.offset(0, 3, 0);
		helper.setBlock(above, Blocks.HOPPER.defaultBlockState().setValue(HopperBlock.FACING, Direction.DOWN));
		HopperBlockEntity hopper = helper.getBlockEntity(above, HopperBlockEntity.class);
		for (int slot = 0; slot < hopper.getContainerSize(); slot++) {
			hopper.setItem(slot, new ItemStack(Items.COBBLESTONE, 64));
		}
		Map<String, Integer> expected = total(helper, List.of(player), cargo, hopper);
		player.openMenu(cargo);
		int menu = player.containerMenu.containerId;
		int[] stale = new int[1];
		int dirt = TopologyTests.count(cargo, Items.DIRT);
		helper.startSequence()
			.thenExecute(() -> {
				// Aucune sorte cliquée : la demande ne fait rien.
				player.connection.handleContainerButtonClick(new ServerboundContainerButtonClickPacket(menu, 0));
				helper.assertValueEqual(TopologyTests.count(cargo, Items.DIRT), dirt, "balayage sans sorte");
				stale[0] = player.containerMenu.getStateId();
			})
			.thenWaitUntil(() -> helper.assertTrue(player.containerMenu.getStateId() != stale[0], "l'entonnoir n'a encore rien changé"))
			.thenExecute(() -> {
				probe.reset();
				for (int click = 0; click < 5; click++) {
					player.connection.handleContainerClick(new ServerboundContainerClickPacket(menu, stale[0], (short) (click * 9), (byte) 0,
						ContainerInput.QUICK_MOVE, new Int2ObjectOpenHashMap<>(), HashedStack.EMPTY));
				}
				helper.assertValueEqual(received(probe, ClientboundContainerSetContentPacket.class), 5L, "renvois entiers, un par clic périmé");
				probe.reset();
				for (int wrong : new int[] {-1, SLOTS + 36, Integer.MAX_VALUE}) {
					player.connection.handleContainerButtonClick(new ServerboundContainerButtonClickPacket(menu, wrong));
				}
				player.connection.handleContainerButtonClick(new ServerboundContainerButtonClickPacket(menu + 1, 0));
				Vec3 at = player.position();
				player.snapTo(at.x, at.y + 60.0, at.z);
				player.connection.handleContainerButtonClick(new ServerboundContainerButtonClickPacket(menu, 0));
				player.snapTo(at.x, at.y, at.z);
				helper.assertValueEqual(TopologyTests.count(cargo, Items.DIRT), dirt - 10, "demandes refusées");
				player.connection.handleContainerButtonClick(new ServerboundContainerButtonClickPacket(menu, 0));
				helper.assertValueEqual(TopologyTests.count(cargo, Items.DIRT), 0, "toute la terre est passée");
				helper.assertValueEqual(TopologyTests.count(player.getInventory(), Items.DIRT), dirt, "terre chez le joueur");
				helper.assertValueEqual(TopologyTests.count(player.getInventory(), Items.IRON_INGOT), 0, "une seule sorte");
				helper.assertValueEqual(received(probe, ClientboundContainerSetContentPacket.class), 0L, "renvois entiers du balayage");
				SpaceCraft.LOGGER.info("[GrandConteneur] Maj + double-clic : {} piles, 0 renvoi entier, {} emplacements envoyés", dirt / 2,
					received(probe, ClientboundContainerSetSlotPacket.class));
			})
			.thenExecuteAfter(10, () -> {
				// Retour : la terre du joueur va dans le conteneur ; puis il se remplit, et rien ne se perd quand la place manque.
				int own = -1;
				for (int slot = SLOTS; slot < SLOTS + 36; slot++) {
					own = player.containerMenu.slots.get(slot).getItem().is(Items.DIRT) ? slot : own;
				}
				click(player, menu, own, ContainerInput.QUICK_MOVE);
				player.connection.handleContainerButtonClick(new ServerboundContainerButtonClickPacket(menu, own));
				helper.assertValueEqual(TopologyTests.count(cargo, Items.DIRT), dirt, "terre rendue");
				helper.assertValueEqual(total(helper, List.of(player), cargo, hopper), expected, "total d'objets");
				probe.reset();
			})
			.thenExecuteAfter(10, () -> {
				helper.assertValueEqual(received(probe, ClientboundContainerSetContentPacket.class), 0L, "renvoi entier après coup");
				hopper.clearContent();
				cargo.clearContent();
			})
			.thenSucceed();
	}

	/**
	 * Un balayage par tick et par joueur : le second du même tick ne déplace rien, celui d'un autre joueur passe, celui du tick suivant aussi.
	 */
	@GameTest(structure = WIDE, maxTicks = 40)
	public void oneSweepPerTickAndPlayer(GameTestHelper helper) {
		List<ServerPlayer> players = List.of(ConstructionTests.survivalPlayer(helper, new BlockPos(5, 2, 10)),
			ConstructionTests.player(helper, net.minecraft.world.level.GameType.SURVIVAL, new BlockPos(9, 2, 10), "cargo-second"));
		TestCleanups.always(helper, () -> players.forEach(player -> ConstructionTests.remove(helper, player)));
		CargoContainerBlockEntity cargo = cargo(helper, place(helper));
		List<net.minecraft.world.item.Item> sorts = List.of(Items.DIRT, Items.COBBLESTONE, Items.IRON_INGOT);
		for (int slot = 0; slot < 30; slot++) {
			cargo.setItem(slot, new ItemStack(sorts.get(slot % 3), 2));
		}
		int[] menus = new int[2];
		for (int i = 0; i < 2; i++) {
			players.get(i).openMenu(cargo);
			menus[i] = players.get(i).containerMenu.containerId;
		}
		ServerPlayer first = players.getFirst();
		helper.startSequence()
			.thenExecute(() -> {
				click(first, menus[0], 0, ContainerInput.QUICK_MOVE);
				first.connection.handleContainerButtonClick(new ServerboundContainerButtonClickPacket(menus[0], 0));
				helper.assertValueEqual(TopologyTests.count(cargo, Items.DIRT), 0, "premier balayage");
				click(first, menus[0], 1, ContainerInput.QUICK_MOVE);
				first.connection.handleContainerButtonClick(new ServerboundContainerButtonClickPacket(menus[0], 0));
				helper.assertValueEqual(TopologyTests.count(cargo, Items.COBBLESTONE), 18, "second balayage du même tick");
				click(players.getLast(), menus[1], 2, ContainerInput.QUICK_MOVE);
				players.getLast().connection.handleContainerButtonClick(new ServerboundContainerButtonClickPacket(menus[1], 0));
				helper.assertValueEqual(TopologyTests.count(cargo, Items.IRON_INGOT), 0, "balayage de l'autre joueur");
			})
			.thenExecuteAfter(1, () -> {
				first.connection.handleContainerButtonClick(new ServerboundContainerButtonClickPacket(menus[0], 0));
				helper.assertValueEqual(TopologyTests.count(cargo, Items.COBBLESTONE), 0, "balayage du tick suivant");
				helper.assertValueEqual(TopologyTests.count(first.getInventory(), Items.COBBLESTONE), 20, "pierres chez le joueur");
			})
			.thenSucceed();
	}

	/**
	 * Droits perdus pendant que l'écran est ouvert : l'allié du propriétaire, une pile au curseur, quitte son équipe. Ses clics suivants, son
	 * balayage compris, ne sortent plus rien, l'écran se ferme, la pile au curseur reste à lui ; l'écran du propriétaire reste ouvert.
	 */
	@GameTest(environment = "spacecraft-test:ship_protection", structure = WIDE, maxTicks = 60)
	public void losingRightsClosesTheOpenMenu(GameTestHelper helper) {
		ServerPlayer owner = ConstructionTests.player(helper, net.minecraft.world.level.GameType.SURVIVAL, new BlockPos(5, 2, 10), "cargo-owner");
		ServerPlayer ally = ConstructionTests.player(helper, net.minecraft.world.level.GameType.SURVIVAL, new BlockPos(9, 2, 10), "cargo-ally");
		List<ServerPlayer> players = List.of(owner, ally);
		var scoreboard = helper.getLevel().getScoreboard();
		PlayerTeam team = scoreboard.addPlayerTeam("cargo-" + Integer.toHexString(System.identityHashCode(owner)));
		players.forEach(player -> scoreboard.addPlayerToTeam(player.getScoreboardName(), team));
		TestCleanups.always(helper, () -> {
			scoreboard.removePlayerTeam(team);
			players.forEach(player -> ConstructionTests.remove(helper, player));
		});
		CargoContainerBlockEntity cargo = cargo(helper, place(helper));
		cargo.setPlacer(owner.getUUID(), owner.getScoreboardName());
		fill(cargo);
		Map<String, Integer> expected = total(helper, players, cargo);
		int[] menus = new int[2];
		List<List<ItemStack>> inside = new ArrayList<>();
		helper.startSequence()
			.thenExecute(() -> {
				for (int i = 0; i < 2; i++) {
					helper.assertTrue(players.get(i).openMenu(cargo).isPresent() && players.get(i).containerMenu.stillValid(players.get(i)), "écran ouvert");
					menus[i] = players.get(i).containerMenu.containerId;
				}
				click(ally, menus[1], 700, ContainerInput.QUICK_MOVE);
				click(ally, menus[1], 300, ContainerInput.PICKUP);
				helper.assertFalse(ally.containerMenu.getCarried().isEmpty(), "pile au curseur");
				scoreboard.removePlayerFromTeam(ally.getScoreboardName(), team);
				inside.add(copy(cargo));
				for (int slot : new int[] {0, 299, 728}) {
					click(ally, menus[1], slot, ContainerInput.QUICK_MOVE);
				}
				click(ally, menus[1], 40, ContainerInput.PICKUP);
				ally.connection.handleContainerButtonClick(new ServerboundContainerButtonClickPacket(menus[1], 0));
				assertSame(helper, inside.getFirst(), cargo, "clics après la perte des droits");
			})
			.thenWaitUntil(() -> helper.assertTrue(ally.containerMenu == ally.inventoryMenu, "écran de l'ancien allié encore ouvert"))
			.thenExecute(() -> {
				assertSame(helper, inside.getFirst(), cargo, "écran fermé");
				helper.assertTrue(ally.containerMenu.getCarried().isEmpty(), "curseur vidé");
				helper.assertValueEqual(total(helper, players, cargo), expected, "total d'objets");
				helper.assertTrue(owner.containerMenu instanceof LargeCargoMenu && owner.containerMenu.stillValid(owner), "écran du propriétaire ouvert");
				cargo.clearContent();
				ground(helper).forEach(Entity::discard);
			})
			.thenSucceed();
	}

	/** Le tableau de bord de quatre occupants ne parcourt qu'une fois les cargos ; chacun lit la même chose qu'à part. */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, maxTicks = 20)
	public void pilotStatusReadsCargosOncePerShip(GameTestHelper helper) {
		ShipBlockStorage storage = new ShipBlockStorage();
		for (int x = 0; x < 5; x++) {
			storage.setBlockState(new BlockPos(x, 0, 0), ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
		}
		storage.setBlockState(new BlockPos(0, 1, 0), ModBlocks.SHIP_GRINDER.defaultBlockState());
		BlockPos main = Footprints.mainAt(CARGO, new BlockPos(1, 1, 0), ShapeOrientation.SOUTH_UP);
		Footprints.put(storage, CARGO, main, ShapeOrientation.SOUTH_UP);
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(5, 3, 5));
		TestCleanups.always(helper, ship::discard);
		CargoContainerBlockEntity cargo = (CargoContainerBlockEntity) ship.blockEntityHost().get(main);
		for (int slot = 0; slot < SLOTS; slot += 3) {
			cargo.setItem(slot, new ItemStack(Items.DIRT, 64));
		}
		List<ServerPlayer> crew = new ArrayList<>();
		TestCleanups.always(helper, () -> crew.forEach(player -> ConstructionTests.remove(helper, player)));
		for (int i = 0; i < 4; i++) {
			crew.add(ConstructionTests.player(helper, net.minecraft.world.level.GameType.SURVIVAL, new BlockPos(3 + i, 2, 12), "cargo-crew-" + i));
		}
		long before = ShipTools.cargoReads();
		List<PilotStatusPayload> statuses = ShipSync.pilotStatuses(ship, crew);
		helper.assertValueEqual(ShipTools.cargoReads() - before, 1L, "parcours des cargos pour quatre occupants");
		for (int i = 0; i < 4; i++) {
			helper.assertValueEqual(statuses.get(i), ShipSync.pilotStatus(ship, crew.get(i).getId()), "tableau de bord de l'occupant " + i);
			helper.assertTrue(Math.abs(statuses.get(i).cargoFill() - 1.0F / 3.0F) < 1.0e-6F, "remplissage : " + statuses.get(i).cargoFill());
		}
		helper.succeed();
	}

	/**
	 * Un programme paie la lecture des 729 emplacements : quatorze tranches de 54 au lieu d'une, pour {@code count} (30) comme pour
	 * {@code get(…, "fill")} (20). Même programme sur un petit conteneur, au coût d'avant ; les deux comptes sont justes.
	 */
	@GameTest(structure = WIDE, maxTicks = 100)
	public void programsPayForEverySlice(GameTestHelper helper) {
		CargoContainerBlockEntity large = cargo(helper, place(helper));
		large.setCustomName("Cargo B");
		helper.setBlock(new BlockPos(5, 2, 9), ModBlocks.SMALL_CARGO_CONTAINER);
		CargoContainerBlockEntity small = helper.getBlockEntity(new BlockPos(5, 2, 9), CargoContainerBlockEntity.class);
		small.setCustomName("Cargo A");
		ProgramGameTests.battery(helper, new BlockPos(5, 2, 8));
		for (CargoContainerBlockEntity cargo : List.of(small, large)) {
			cargo.setItem(0, new ItemStack(Items.IRON_INGOT, 7));
			cargo.setItem(cargo.getContainerSize() - 1, named(new ItemStack(Items.IRON_INGOT, 5), "Lot"));
			cargo.setItem(1, new ItemStack(Items.DIRT, 64));
		}
		String source = """
			var c = block("Cargo %s")
			var plein = get(c, "fill")
			echo(count(c, "iron_ingot"), count(c, "minecraft:iron_ingot"), count(c, "minecraft:inconnu"), plein > 0)
			""";
		ProgrammableBlockEntity a = ProgramGameTests.program(helper, new BlockPos(5, 2, 7), source.formatted("A"));
		ProgrammableBlockEntity b = ProgramGameTests.program(helper, new BlockPos(5, 2, 6), source.formatted("B"));
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(a.canRun() && b.canRun(), "programmes pas encore alimentés"))
			.thenExecute(() -> helper.assertTrue(a.requestRun("") && b.requestRun(""), "lancements"))
			.thenWaitUntil(() -> helper.assertTrue(a.runs() == 1 && b.runs() == 1, "pas encore exécutés"))
			.thenExecute(() -> {
				helper.assertValueEqual(a.output(), List.of("12 12 0 true"), "petit conteneur");
				helper.assertValueEqual(b.output(), List.of("12 12 0 true"), "grand conteneur");
				helper.assertValueEqual(b.lastSteps() - a.lastSteps(), 13 * (3 * Builtin.COUNT_COST + Builtin.PROPERTY_COST), "surplus du grand conteneur");
				large.clearContent();
				small.clearContent();
			})
			.thenSucceed();
	}

	// --- Automates ----------------------------------------------------------------------------------------------------

	/** Entonnoirs contre des cases secondaires : l'un vide le conteneur jusqu'au dernier emplacement, l'autre le remplit. */
	@GameTest(structure = WIDE, maxTicks = 100)
	public void hoppersReachTheContentFromAnyCell(GameTestHelper helper) {
		BlockPos main = place(helper);
		CargoContainerBlockEntity cargo = cargo(helper, main);
		cargo.setItem(728, new ItemStack(Items.DIAMOND, 3));
		BlockPos below = CORNER.offset(2, -1, 2);
		helper.setBlock(below, Blocks.AIR);
		helper.setBlock(below, Blocks.HOPPER.defaultBlockState().setValue(HopperBlock.FACING, Direction.DOWN));
		BlockPos above = CORNER.offset(0, 3, 0);
		helper.setBlock(above, Blocks.HOPPER.defaultBlockState().setValue(HopperBlock.FACING, Direction.DOWN));
		HopperBlockEntity out = helper.getBlockEntity(below, HopperBlockEntity.class);
		HopperBlockEntity in = helper.getBlockEntity(above, HopperBlockEntity.class);
		in.setItem(0, new ItemStack(Items.EMERALD, 2));
		int[] stored = new int[1];
		helper.succeedWhen(() -> {
			stored[0] = Math.max(stored[0], TopologyTests.count(cargo, Items.EMERALD));
			helper.assertValueEqual(TopologyTests.count(out, Items.DIAMOND), 3, "diamants sortis du dernier emplacement");
			helper.assertValueEqual(TopologyTests.count(in, Items.EMERALD), 0, "émeraudes entrées");
			helper.assertValueEqual(TopologyTests.count(cargo, Items.EMERALD) + TopologyTests.count(out, Items.EMERALD), 2, "émeraudes en tout");
		});
	}

	/** Remplissage montré par le terminal et lu par les programmes : part des 729 emplacements. */
	@GameTest(structure = WIDE, maxTicks = 20)
	public void fillCountsEverySlot(GameTestHelper helper) {
		CargoContainerBlockEntity cargo = cargo(helper, place(helper));
		helper.assertValueEqual(PropertyRegistry.read(cargo, "fill").orElse(-1), 0.0, "vide");
		for (int slot = 0; slot < SLOTS; slot += 3) {
			cargo.setItem(slot, new ItemStack(Items.DIRT, 64));
		}
		double fill = PropertyRegistry.read(cargo, "fill").orElse(-1);
		helper.assertTrue(Math.abs(fill - 1.0 / 3.0) < 1.0e-9, "un tiers : " + fill);
		cargo.clearContent();
		helper.succeed();
	}

	/** Inventaire simple d'un réseau : tout y entre, tout en sort. */
	private record Store(Container conveyorInventory) implements ConveyorEndpoint {
		@Override
		public boolean canConveyorExtract(int slot) {
			return true;
		}

		@Override
		public boolean canConveyorInsert(int slot, ItemStack stack) {
			return true;
		}
	}

	// --- Coûts ------------------------------------------------------------------------------------------------------

	/** Médiane, en microsecondes, de {@code runs} mesures après autant de tours d'échauffement. */
	private static double median(int runs, Runnable action) {
		double[] micros = new double[runs];
		for (int i = -runs; i < runs; i++) {
			long start = System.nanoTime();
			action.run();
			if (i >= 0) {
				micros[i] = (System.nanoTime() - start) / 1000.0;
			}
		}
		java.util.Arrays.sort(micros);
		return micros[runs / 2];
	}

	/**
	 * Coûts d'un conteneur plein de 729 piles toutes différentes (le pire : rien ne se regroupe) : ouverture, tick de l'écran ouvert, lecture
	 * du remplissage, dépôt refusé, place cherchée par une meuleuse bloquée. Journal {@code [GrandConteneur]}.
	 */
	@GameTest(environment = "spacecraft-test:ship_perf", structure = WIDE, maxTicks = 200)
	public void costs(GameTestHelper helper) {
		ServerPlayer player = ConstructionTests.survivalPlayer(helper, new BlockPos(7, 2, 10));
		TestCleanups.always(helper, () -> ConstructionTests.remove(helper, player));
		BlockPos main = place(helper);
		CargoContainerBlockEntity cargo = cargo(helper, main);
		CargoContainerBlockEntity full = new CargoContainerBlockEntity(BlockPos.ZERO, CARGO.defaultBlockState());
		List<ItemStack> contents = new ArrayList<>();
		for (int slot = 0; slot < SLOTS; slot++) {
			cargo.setItem(slot, named(new ItemStack(Items.IRON_INGOT, 64), "Sorte " + slot));
			full.setItem(slot, named(new ItemStack(Items.IRON_INGOT, 64), "Autre " + slot));
			contents.add(cargo.getItem(slot).copy());
		}
		double open = median(40, () -> {
			player.openMenu(cargo);
			player.closeContainer();
		});
		player.openMenu(cargo);
		double tick = median(200, () -> player.containerMenu.broadcastChanges());
		player.closeContainer();
		double fill = median(200, () -> PropertyRegistry.read(cargo, "fill"));
		ConveyorNetwork network = new ConveyorNetwork(List.of(cargo));
		ItemStack refused = new ItemStack(Items.DIAMOND, 64);
		double push = median(200, () -> network.push(refused, null));
		// Demande sans réponse d'une raffinerie ou d'une arme (toutes les demi-secondes au plus) : chaque emplacement est lu.
		SimpleContainer input = new SimpleContainer(1);
		Predicate<ItemStack> ore = MachineRecipes.refinable(helper.getLevel());
		double pullOre = median(200, () -> network.pull(ore, 64, null, input, 0, 1));
		double pullItem = median(200, () -> network.pull(stack -> stack.is(Items.DIAMOND), 64, null, input, 0, 1));
		helper.assertTrue(input.isEmpty(), "rien à tirer");
		ConveyorNetwork destination = new ConveyorNetwork(List.of(cargo));
		List<ItemStack> others = copy(full);
		double grinder = median(20, () -> destination.simulatePush(others, null));
		// Dernier coup d'une meuleuse de vaisseau : le contenu entre pour de bon dans deux inventaires de 729 emplacements, le premier plein.
		SimpleContainer empty = new SimpleContainer(SLOTS);
		ConveyorNetwork stores = new ConveyorNetwork(List.of(cargo, new Store(empty)));
		ItemSink conveyors = new ConveyorComponentSource(new SimpleContainer(1), stores, rest -> {
		});
		double oneByOne = median(10, () -> {
			empty.clearContent();
			others.forEach(conveyors::accept);
		});
		helper.assertValueEqual(tally(copy(empty)), tally(others), "contenu rangé pile par pile");
		double lastBlow = median(20, () -> {
			empty.clearContent();
			helper.assertTrue(conveyors.acceptAll(others, true).isEmpty(), "contenu refusé");
		});
		helper.assertValueEqual(tally(copy(empty)), tally(others), "contenu rangé d'un coup");
		// Référence de la même machine, au même moment : les 54 piles d'un ancien grand conteneur devant un autre.
		SimpleContainer oldStore = new SimpleContainer(54);
		for (int slot = 0; slot < oldStore.getContainerSize(); slot++) {
			oldStore.setItem(slot, cargo.getItem(slot).copy());
		}
		ConveyorNetwork oldNetwork = new ConveyorNetwork(List.of(new Store(oldStore)));
		List<ItemStack> oldContents = others.subList(0, 54);
		double reference = median(200, () -> oldNetwork.simulatePush(oldContents, null));
		double peek = median(40, () -> ConstructionService.peekContents(ConstructionTests.context(helper, main), helper.absolutePos(main)));
		SpaceCraft.LOGGER.info("[GrandConteneur] meuleuse (médianes, µs) : bloquée {} (référence de 54 piles : {}, soit {} fois), dernier coup {} (pile par pile : {})",
			grinder, reference, grinder / reference, lastBlow, oneByOne);
		SpaceCraft.LOGGER.info("[GrandConteneur] coûts (médianes, µs) : ouverture {}, tick écran ouvert {}, remplissage {}, dépôt refusé {}, meuleuse bloquée {}, lecture du contenu {}",
			open, tick, fill, push, grinder, peek);
		SpaceCraft.LOGGER.info("[GrandConteneur] demande sans réponse (médianes, µs) : minerai {}, objet {}", pullOre, pullItem);
		// 22 ms par tick avant l'index du dépôt simulé (PushIndex), 1 à 2 ms avec ; marge large pour une machine chargée.
		helper.assertTrue(grinder < 10_000.0, "meuleuse bloquée : " + grinder + " µs par tick");
		// 13,5 fois plus de piles : autant de fois la référence si le coût suit leur nombre, 180 fois s'il suit piles × emplacements.
		helper.assertTrue(grinder < 60.0 * reference, "meuleuse bloquée : " + grinder + " µs, " + grinder / reference + " fois la référence de 54 piles");
		helper.assertTrue(lastBlow < 5_000.0, "dernier coup de meuleuse : " + lastBlow + " µs");
		cargo.clearContent();
		helper.succeed();
	}

	/**
	 * Remplissage lu par un contrôleur d'événements sur un groupe de huit grands conteneurs pleins de piles toutes différentes, à bord :
	 * 5 832 emplacements par évaluation, face au même groupe d'anciens grands conteneurs (432). Journal {@code [GrandConteneur]}.
	 */
	@GameTest(environment = "spacecraft-test:ship_perf", structure = WIDE, maxTicks = 200)
	public void eventControllerReadsTheFillOfAGroup(GameTestHelper helper) {
		List<ShipEntity> ships = new ArrayList<>();
		TestCleanups.always(helper, () -> ships.forEach(ShipEntity::discard));
		double[] micros = new double[2];
		for (int sized = 0; sized < 2; sized++) {
			Block block = sized == 1 ? CARGO : ModBlocks.LARGE_CARGO_CONTAINER;
			int step = sized == 1 ? 3 : 1;
			ShipBlockStorage storage = new ShipBlockStorage();
			List<BlockPos> mains = new ArrayList<>();
			TopologyTests.box(storage, BlockPos.ZERO, new BlockPos(4 * step - 1, 0, 2 * step - 1), TopologyTests.armor());
			BlockPos battery = new BlockPos(-1, 0, 0);
			BlockPos controller = new BlockPos(-1, 0, 1);
			storage.setBlockState(battery, ModBlocks.BATTERY.defaultBlockState());
			storage.setBlockState(controller, ModBlocks.EVENT_CONTROLLER.defaultBlockState());
			for (int i = 0; i < 8; i++) {
				BlockPos corner = new BlockPos(i % 4 * step, 1, i / 4 * step);
				if (sized == 1) {
					BlockPos main = Footprints.mainAt(CARGO, corner, ShapeOrientation.SOUTH_UP);
					Footprints.put(storage, CARGO, main, ShapeOrientation.SOUTH_UP);
					mains.add(main);
				} else {
					storage.setBlockState(corner, block.defaultBlockState());
					mains.add(corner);
				}
			}
			ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(2, 2, 2 + 8 * sized));
			ships.add(ship);
			for (BlockPos main : mains) {
				CargoContainerBlockEntity cargo = TopologyTests.hosted(helper, ship, main, CargoContainerBlockEntity.class);
				for (int slot = 0; slot < cargo.getContainerSize(); slot++) {
					cargo.setItem(slot, named(new ItemStack(Items.IRON_INGOT, 64), "Sorte " + slot));
				}
				cargo.addGroup("Soutes");
			}
			EventControllerBlockEntity events = TopologyTests.hosted(helper, ship, controller, EventControllerBlockEntity.class);
			events.configureCondition("fill", EventCondition.Comparator.AT_LEAST, 0.999, EventCondition.Combine.ALL);
			events.addTarget(new ActionTarget.GroupRef("Soutes"));
			helper.assertTrue(events.evaluate(ship.gridContext()), "huit conteneurs pleins");
			micros[sized] = median(200, () -> events.evaluate(ship.gridContext()));
			for (BlockPos main : mains) {
				TopologyTests.hosted(helper, ship, main, CargoContainerBlockEntity.class).clearContent();
			}
			helper.assertFalse(events.evaluate(ship.gridContext()), "huit conteneurs vides");
		}
		SpaceCraft.LOGGER.info("[GrandConteneur] contrôleur d'événements, groupe de huit (médianes, µs par évaluation, une toutes les {} ticks) : {} en 729 emplacements, {} en 54",
			LogicSettings.eventIntervalTicks, micros[1], micros[0]);
		helper.assertTrue(micros[1] < 2_000.0, "évaluation : " + micros[1] + " µs");
		helper.succeed();
	}
}
