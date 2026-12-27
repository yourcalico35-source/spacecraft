package com.spacecraft.test;

import static com.spacecraft.test.ShipInteractGameTests.action;
import static com.spacecraft.test.ShipInteractGameTests.attach;
import static com.spacecraft.test.ShipInteractGameTests.local;

import com.spacecraft.blueprint.BlueprintData;
import com.spacecraft.combat.Shooter;
import com.spacecraft.combat.VanillaBlockDamage;
import com.spacecraft.combat.WeaponExplosions;
import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.item.HandToolItem;
import com.spacecraft.content.item.ToolTarget;
import com.spacecraft.content.item.ToolTargets;
import com.spacecraft.content.menu.CarriedStacks;
import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.network.payload.ShipInteractPayload;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.ModItems;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipSaves;
import com.spacecraft.ship.assembly.MergeService;
import com.spacecraft.ship.assembly.ShipAssembler;
import com.spacecraft.ship.assembly.ShipDisassembler;
import com.spacecraft.ship.assembly.ShipOperationResult;
import com.spacecraft.ship.attach.ServerShipAttachments;
import com.spacecraft.ship.grid.ShipFurnace;
import com.spacecraft.ship.interact.ShipBreakTracker;
import com.spacecraft.ship.interact.ShipCraftingMenu;
import com.spacecraft.ship.interact.ShipInteractionService;
import com.spacecraft.ship.math.AxisRotation;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.space.orbit.ShipTransfer;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.BiConsumer;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.network.HashedStack;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ServerboundContainerClickPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.ExperienceOrb;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.BlastFurnaceMenu;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.inventory.CraftingContainer;
import net.minecraft.world.inventory.FurnaceMenu;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.inventory.SmokerMenu;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.item.crafting.SingleRecipeInput;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.AbstractFurnaceBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3d;
import org.jspecify.annotations.Nullable;

/**
 * Établi, four, haut fourneau et fumoir de vanilla à bord d'un vaisseau (demande du joueur du 2026-12-26) : pose, menus, cuisson
 * identique à celle de vanilla et sans rien écrire dans le monde, expérience, droits ; puis compte exact des objets pour tout ce qui
 * peut arriver au four ou à l'établi pendant que des joueurs l'ont ouvert.
 *
 * <p>Scène commune des tests de conservation ({@link Scene}) : four plein sur le pont, deux joueurs attachés à côté, tous deux dans son
 * menu, l'un avec tout le charbon au curseur.
 */
public class ShipFurnaceGameTests {
	private static final String NO_GRAVITY = "spacecraft-test:ship_gravity_off";
	private static final String PROTECTION = "spacecraft-test:ship_protection";
	private static final String MISC = "spacecraft-test:save_hold_misc";
	/** Four ou établi de la scène, posé sur le pont. */
	private static final BlockPos AT = new BlockPos(4, 2, 3);
	private static final int RAW = 16;
	private static final int COAL = 8;
	/** Lingots déjà cuits, jamais retirés : 0,7 point chacun, donc 7 points d'expérience, sans part tirée au sort. */
	private static final int INGOTS = 10;
	private static final int EXPERIENCE = 7;
	private static final int PLANKS = 36;

	// --- Aides : clics, comptes ------------------------------------------------------------------------------------------

	private static void click(ServerPlayer player, int containerId, int slot, ContainerInput input) {
		int state = player.containerMenu.containerId == containerId ? player.containerMenu.getStateId() : 0;
		player.connection.handleContainerClick(new ServerboundContainerClickPacket(containerId, state, (short) slot, (byte) 0, input,
			new Int2ObjectOpenHashMap<>(), HashedStack.EMPTY));
	}

	private static void click(ServerPlayer player, int slot, ContainerInput input) {
		click(player, player.containerMenu.containerId, slot, input);
	}

	private static AABB area(GameTestHelper helper) {
		return helper.getBounds().inflate(4.0, 8.0, 4.0);
	}

	private static int count(Container container, Item item) {
		return TopologyTests.count(container, item);
	}

	/** Objets d'un joueur : inventaire, curseur et cases d'un établi ouvert. */
	private static int held(Player player, Item item) {
		int total = count(player.getInventory(), item);
		ItemStack carried = player.containerMenu.getCarried();
		total += carried.is(item) ? carried.getCount() : 0;
		for (Slot slot : player.containerMenu.slots) {
			if (slot.container instanceof CraftingContainer && slot.getItem().is(item)) {
				total += slot.getItem().getCount();
			}
		}
		return total;
	}

	private static int aboard(ShipEntity ship, Item item) {
		int[] total = {0};
		ship.getStorage().forEachBlock((x, y, z, state) -> {
			if (ship.blockEntityAt(new BlockPos(x, y, z)) instanceof Container container) {
				total[0] += count(container, item);
			}
		});
		return total[0];
	}

	private static int onGround(ServerLevel level, AABB area, Item item) {
		int total = 0;
		for (ItemEntity entity : level.getEntitiesOfClass(ItemEntity.class, area)) {
			total += entity.getItem().is(item) ? entity.getItem().getCount() : 0;
		}
		return total;
	}

	/** Tous les objets {@code item} de la zone du test : joueurs, vaisseaux, sol, conteneurs du monde. */
	private static int everywhere(GameTestHelper helper, Item item, Collection<? extends Player> players) {
		ServerLevel level = helper.getLevel();
		int total = onGround(level, area(helper), item);
		for (Player player : players) {
			total += held(player, item);
		}
		for (ShipEntity ship : level.getEntitiesOfClass(ShipEntity.class, area(helper))) {
			total += aboard(ship, item);
		}
		for (BlockPos pos : BlockPos.betweenClosed(helper.absolutePos(new BlockPos(-1, 0, -1)), helper.absolutePos(new BlockPos(9, 9, 9)))) {
			if (level.getBlockEntity(pos) instanceof Container container) {
				total += count(container, item);
			}
		}
		return total;
	}

	private static int experience(GameTestHelper helper, Collection<? extends Player> players) {
		int total = 0;
		for (Player player : players) {
			total += player.totalExperience;
		}
		for (ExperienceOrb orb : helper.getLevel().getEntitiesOfClass(ExperienceOrb.class, area(helper))) {
			total += orb.getValue();
		}
		return total;
	}

	/** Contenu de {@link #fill} au complet, ni plus ni moins ({@code coal} : charbon attendu, un morceau brûle dès l'allumage). */
	private static void assertAllThere(GameTestHelper helper, String when, Collection<? extends Player> players, int coal) {
		helper.assertValueEqual(everywhere(helper, Items.RAW_IRON, players), RAW, "fer brut " + when);
		helper.assertValueEqual(everywhere(helper, Items.IRON_INGOT, players), INGOTS, "lingots " + when);
		helper.assertValueEqual(everywhere(helper, Items.COAL, players), coal, "charbon " + when);
	}

	private static void assertClosed(GameTestHelper helper, String when, Collection<? extends ServerPlayer> players) {
		for (ServerPlayer player : players) {
			helper.assertTrue(player.containerMenu == player.inventoryMenu, "menu encore ouvert " + when + " : " + player.containerMenu);
		}
	}

	// --- Aides : fours ---------------------------------------------------------------------------------------------------

	private static RecipeHolder<?> smelting(GameTestHelper helper, Item item) {
		return helper.getLevel().recipeAccess().getRecipeFor(RecipeType.SMELTING, new SingleRecipeInput(new ItemStack(item)), helper.getLevel())
			.orElseThrow(() -> helper.assertionException("pas de recette de four pour " + item));
	}

	private static void fill(GameTestHelper helper, AbstractFurnaceBlockEntity furnace) {
		furnace.setItem(0, new ItemStack(Items.RAW_IRON, RAW));
		furnace.setItem(1, new ItemStack(Items.COAL, COAL));
		furnace.setItem(2, new ItemStack(Items.IRON_INGOT, INGOTS));
		for (int cooked = 0; cooked < INGOTS; cooked++) {
			furnace.setRecipeUsed(smelting(helper, Items.RAW_IRON));
		}
		furnace.setChanged();
	}

	private static ShipFurnace furnace(GameTestHelper helper, ShipEntity ship, BlockPos local) {
		ShipFurnace furnace = ship.blockEntityHost() == null ? null : ship.blockEntityHost().furnace(local);
		if (furnace == null) {
			throw helper.assertionException("pas de four à bord en " + local.toShortString() + " : " + ship.getBlockState(local));
		}
		return furnace;
	}

	private static @Nullable BlockPos find(ShipEntity ship, Block block) {
		BlockPos[] found = new BlockPos[1];
		ship.getStorage().forEachBlock((x, y, z, state) -> {
			if (state.is(block)) {
				found[0] = new BlockPos(x, y, z);
			}
		});
		return found[0];
	}

	private static CompoundTag data(GameTestHelper helper, AbstractFurnaceBlockEntity furnace) {
		return furnace.saveCustomOnly(helper.getLevel().registryAccess());
	}

	private static int progress(GameTestHelper helper, AbstractFurnaceBlockEntity furnace) {
		return data(helper, furnace).getShortOr("cooking_time_spent", (short) 0);
	}

	private static boolean lit(ShipEntity ship, BlockPos local) {
		return ship.getBlockState(local).getValue(AbstractFurnaceBlock.LIT);
	}

	private static BlockState facingWest(Block furnace) {
		return furnace.defaultBlockState().setValue(AbstractFurnaceBlock.FACING, Direction.WEST);
	}

	// --- Scène commune ---------------------------------------------------------------------------------------------------

	/** Vaisseau, four ou établi (position locale) et joueurs attachés à côté ; tout est retiré à la fin du test. */
	private record Scene(ShipEntity ship, BlockPos at, ServerPlayer first, ServerPlayer second) {
		List<ServerPlayer> players() {
			return List.of(first, second);
		}
	}

	private static void cleanUp(GameTestHelper helper, Collection<? extends ServerPlayer> players) {
		TestCleanups.always(helper, () -> {
			ServerLevel level = helper.getLevel();
			for (ServerPlayer player : players) {
				if (level.getServer().getPlayerList().getPlayer(player.getUUID()) == player) {
					level.getServer().getPlayerList().remove(player);
				}
			}
			level.getEntitiesOfClass(ShipEntity.class, area(helper)).forEach(Entity::discard);
			level.getEntitiesOfClass(ItemEntity.class, area(helper)).forEach(Entity::discard);
			level.getEntitiesOfClass(ExperienceOrb.class, area(helper)).forEach(Entity::discard);
		});
	}

	/** Pont 6 × 3 ; {@code block} en {@link #AT} du monde (four : rempli par {@link #fill}), puis assemblage ; deux joueurs à côté. */
	private static Scene scene(GameTestHelper helper, Block block) {
		helper.setBlock(AT, block instanceof AbstractFurnaceBlock ? facingWest(block) : block.defaultBlockState());
		if (block instanceof AbstractFurnaceBlock) {
			fill(helper, helper.getBlockEntity(AT, AbstractFurnaceBlockEntity.class));
		}
		ShipEntity ship = ShipInteractGameTests.deck(helper, 6, null, null);
		BlockPos at = local(helper, ship, AT);
		helper.assertTrue(ship.getBlockState(at).is(block), "bloc resté dans le monde");
		return new Scene(ship, at, beside(helper, ship, at, -1), beside(helper, ship, at, 0));
	}

	/** Joueur attaché deux blocs à l'ouest de {@code at}, décalé de {@code side} blocs, tourné vers lui (est). */
	private static ServerPlayer beside(GameTestHelper helper, ShipEntity ship, BlockPos at, int side) {
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		cleanUp(helper, List.of(player));
		attach(helper, ship, player, Vec3.atBottomCenterOf(at.west(2).south(side)), -90.0F, 20.0F);
		return player;
	}

	private static void use(ServerPlayer player, ShipEntity ship, BlockPos local) {
		ShipInteractionService.handle(player, action(ship, local, Direction.WEST, ShipInteractPayload.Action.USE));
	}

	/** Les deux joueurs ouvrent le four ; le premier prend tout le charbon au curseur. Renvoie les numéros de leurs menus. */
	private static int[] openBoth(GameTestHelper helper, Scene scene) {
		for (ServerPlayer player : scene.players()) {
			use(player, scene.ship, scene.at);
			helper.assertTrue(player.containerMenu instanceof FurnaceMenu && player.containerMenu.stillValid(player), "four non ouvert à bord");
		}
		click(scene.first, 1, ContainerInput.PICKUP);
		helper.assertTrue(scene.first.containerMenu.getCarried().is(Items.COAL), "charbon au curseur");
		return new int[] {scene.first.containerMenu.containerId, scene.second.containerMenu.containerId};
	}

	/** Clics partis avant que les clients n'apprennent l'événement : même tick, anciens menus. */
	private static void lateClicks(Scene scene, int[] menus) {
		click(scene.first, menus[0], 0, ContainerInput.QUICK_MOVE);
		for (int slot = 0; slot < 3; slot++) {
			click(scene.second, menus[1], slot, ContainerInput.QUICK_MOVE);
		}
	}

	/**
	 * Un événement pendant que les deux joueurs ont le four ouvert : clics en retard, puis trois ticks plus tard menus fermés et compte
	 * exact des objets. {@code after} : contrôles propres à l'événement.
	 */
	private static void duringOpenMenus(GameTestHelper helper, Runnable event, Scene scene, Runnable after) {
		duringOpenMenus(helper, event, 0, scene, after);
	}

	/** {@code clicksAfter} : ticks entre l'événement et les clics en retard (1 : arme, qui ne détruit un bloc qu'à la fin du tick). */
	private static void duringOpenMenus(GameTestHelper helper, Runnable event, int clicksAfter, Scene scene, Runnable after) {
		int[][] menus = new int[1][];
		helper.startSequence()
			.thenExecuteAfter(5, () -> {
				helper.assertTrue(lit(scene.ship, scene.at), "four éteint avant l'événement");
				menus[0] = openBoth(helper, scene);
				event.run();
				if (clicksAfter == 0) {
					lateClicks(scene, menus[0]);
				}
			})
			.thenExecuteAfter(clicksAfter, () -> {
				if (clicksAfter > 0) {
					lateClicks(scene, menus[0]);
				}
			})
			.thenExecuteAfter(3, () -> {
				assertAllThere(helper, "après l'événement", scene.players(), COAL - 1);
				assertClosed(helper, "après l'événement", scene.players());
				after.run();
			})
			.thenSucceed();
	}

	// --- Pose et ouverture -----------------------------------------------------------------------------------------------

	/** Les quatre blocs : posés à bord, tournés vers le joueur, objet consommé, rien dans le monde ; un clic droit ouvre le bon menu. */
	@GameTest(environment = NO_GRAVITY, maxTicks = 60)
	public void placedAboardAndOpened(GameTestHelper helper) {
		ShipEntity ship = ShipInteractGameTests.deck(helper, 6, null, null);
		BlockPos at = local(helper, ship, AT);
		ServerPlayer player = beside(helper, ship, at, 0);
		Map<Item, Class<? extends AbstractContainerMenu>> menus = new LinkedHashMap<>();
		menus.put(Items.FURNACE, FurnaceMenu.class);
		menus.put(Items.BLAST_FURNACE, BlastFurnaceMenu.class);
		menus.put(Items.SMOKER, SmokerMenu.class);
		menus.put(Items.CRAFTING_TABLE, ShipCraftingMenu.class);
		helper.runAfterDelay(2, () -> {
			menus.forEach((item, menu) -> {
				Block block = Block.byItem(item);
				player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(item, 2));
				ShipInteractionService.handle(player, action(ship, at.below(), Direction.UP, ShipInteractPayload.Action.PLACE));
				BlockState placed = ship.getBlockState(at);
				helper.assertTrue(placed.is(block), item + " non posé à bord : " + placed);
				helper.assertValueEqual(player.getMainHandItem().getCount(), 1, item + " en main après la pose");
				if (block instanceof AbstractFurnaceBlock) {
					helper.assertValueEqual(placed.getValue(AbstractFurnaceBlock.FACING), Direction.WEST, item + " : face tournée vers le joueur");
				}
				helper.assertTrue(helper.getLevel().getBlockState(helper.absolutePos(AT)).isAir(), item + " écrit dans le monde");
				use(player, ship, at);
				helper.assertTrue(menu.isInstance(player.containerMenu), item + " : menu ouvert " + player.containerMenu);
				helper.assertTrue(player.containerMenu.stillValid(player), item + " : menu déjà périmé");
				player.closeContainer();
				ship.setBlockState(at, Blocks.AIR.defaultBlockState());
			});
			helper.succeed();
		});
	}

	/** Four nommé posé à bord : son nom est le titre du menu, puis revient avec l'objet. */
	@GameTest(environment = NO_GRAVITY, maxTicks = 60)
	public void namedFurnaceKeepsItsName(GameTestHelper helper) {
		ShipEntity ship = ShipInteractGameTests.deck(helper, 6, null, null);
		BlockPos at = local(helper, ship, AT);
		ServerPlayer player = beside(helper, ship, at, 0);
		helper.startSequence()
			.thenExecuteAfter(2, () -> {
				ItemStack named = new ItemStack(Items.FURNACE);
				named.set(DataComponents.CUSTOM_NAME, Component.literal("Cambuse"));
				player.setItemInHand(InteractionHand.MAIN_HAND, named);
				ShipInteractionService.handle(player, action(ship, at.below(), Direction.UP, ShipInteractPayload.Action.PLACE));
				helper.assertValueEqual(furnace(helper, ship, at).getDisplayName().getString(), "Cambuse", "titre du menu");
				player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.DIAMOND_PICKAXE));
				ShipInteractionService.handle(player, action(ship, at, Direction.WEST, ShipInteractPayload.Action.START_BREAK));
			})
			.thenExecuteAfter(15, () -> {
				ShipInteractionService.handle(player, action(ship, at, Direction.WEST, ShipInteractPayload.Action.STOP_BREAK));
				ItemStack back = player.getInventory().getNonEquipmentItems().stream().filter(stack -> stack.is(Items.FURNACE)).findFirst()
					.orElse(ItemStack.EMPTY);
				helper.assertValueEqual(back.getHoverName().getString(), "Cambuse", "nom du four repris");
			})
			.thenSucceed();
	}

	// --- Cuisson ---------------------------------------------------------------------------------------------------------

	/** Une cuisson à comparer : ingrédient, combustible et résultat au départ, puis gestes d'un joueur à certains ticks. */
	private record Recipe(String name, ItemStack input, ItemStack fuel, ItemStack result, BiConsumer<Integer, Container> gestures) {
		Recipe(String name, ItemStack input, ItemStack fuel) {
			this(name, input, fuel, ItemStack.EMPTY, (tick, furnace) -> { });
		}
	}

	/**
	 * Un four, un haut fourneau et un fumoir de bord cuisent comme ceux du monde, tick par tick (contenu, feu, avancement, expérience due,
	 * bloc allumé) : combustible qui s'épuise en route, seau rendu, éponge mouillée, résultat plein ou bloqué, ingrédient sans recette,
	 * ingrédient retiré puis remis, résultat retiré.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 60)
	public void cooksExactlyLikeVanilla(GameTestHelper helper) {
		ShipEntity ship = ShipInteractGameTests.deck(helper, 6, null, null);
		cleanUp(helper, List.of());
		BlockPos at = local(helper, ship, AT);
		BlockPos worldAt = new BlockPos(1, 5, 6);
		Map<Block, Item> inputs = Map.of(Blocks.FURNACE, Items.RAW_IRON, Blocks.BLAST_FURNACE, Items.RAW_IRON, Blocks.SMOKER, Items.BEEF);
		Map<Block, Item> results = Map.of(Blocks.FURNACE, Items.IRON_INGOT, Blocks.BLAST_FURNACE, Items.IRON_INGOT, Blocks.SMOKER, Items.COOKED_BEEF);
		helper.runAfterDelay(2, () -> {
			for (Block block : inputs.keySet()) {
				Item raw = inputs.get(block);
				Item cooked = results.get(block);
				List<Recipe> recipes = List.of(
					new Recipe("charbon", new ItemStack(raw, 3), new ItemStack(Items.COAL)),
					new Recipe("combustible épuisé", new ItemStack(raw, 4), new ItemStack(Items.OAK_PLANKS)),
					new Recipe("seau de lave", new ItemStack(raw, 2), new ItemStack(Items.LAVA_BUCKET)),
					new Recipe("éponge mouillée", new ItemStack(Items.WET_SPONGE), new ItemStack(Items.LAVA_BUCKET)),
					new Recipe("résultat presque plein", new ItemStack(raw, 5), new ItemStack(Items.COAL), new ItemStack(cooked, 62), (tick, furnace) -> { }),
					new Recipe("résultat d'un autre objet", new ItemStack(raw, 2), new ItemStack(Items.COAL), new ItemStack(Items.DIRT), (tick, furnace) -> {
						if (tick == 40) {
							furnace.removeItem(2, 1);
						}
					}),
					new Recipe("sans recette", new ItemStack(Items.DIRT, 2), new ItemStack(Items.COAL)),
					new Recipe("pas un combustible", new ItemStack(raw, 2), new ItemStack(Items.DIRT)),
					new Recipe("gestes en cours", new ItemStack(raw, 8), new ItemStack(Items.OAK_PLANKS, 2), ItemStack.EMPTY, (tick, furnace) -> {
						switch (tick) {
							case 50 -> furnace.setItem(0, ItemStack.EMPTY);
							case 80 -> furnace.setItem(0, new ItemStack(raw, 3));
							case 300 -> furnace.removeItem(2, 64);
							case 900 -> furnace.setItem(1, new ItemStack(Items.STICK, 5));
							default -> { }
						}
					}));
				for (Recipe recipe : recipes) {
					compare(helper, ship, at, worldAt, block, recipe);
				}
			}
			helper.succeed();
		});
	}

	private static void compare(GameTestHelper helper, ShipEntity ship, BlockPos at, BlockPos worldAt, Block block, Recipe recipe) {
		ServerLevel level = helper.getLevel();
		helper.setBlock(worldAt, facingWest(block));
		ship.setBlockState(at, facingWest(block));
		AbstractFurnaceBlockEntity model = helper.getBlockEntity(worldAt, AbstractFurnaceBlockEntity.class);
		ShipFurnace tested = furnace(helper, ship, at);
		for (AbstractFurnaceBlockEntity furnace : List.of(model, tested)) {
			furnace.setItem(0, recipe.input.copy());
			furnace.setItem(1, recipe.fuel.copy());
			furnace.setItem(2, recipe.result.copy());
		}
		int changes = 0;
		CompoundTag before = data(helper, model);
		for (int tick = 0; tick < 2000; tick++) {
			recipe.gestures.accept(tick, model);
			recipe.gestures.accept(tick, tested);
			AbstractFurnaceBlockEntity.serverTick(level, model.getBlockPos(), model.getBlockState(), model);
			ship.blockEntityHost().tick();
			CompoundTag expected = data(helper, model);
			CompoundTag actual = data(helper, tested);
			String when = block + ", " + recipe.name + ", tick " + tick;
			helper.assertTrue(expected.equals(actual), when + " : attendu " + expected + ", à bord " + actual);
			helper.assertValueEqual(lit(ship, at), model.getBlockState().getValue(AbstractFurnaceBlock.LIT), "bloc allumé, " + when);
			changes += expected.equals(before) ? 0 : 1;
			before = expected;
		}
		if (!recipe.name.equals("sans recette") && !recipe.name.equals("pas un combustible")
			&& !(recipe.name.equals("éponge mouillée") && block != Blocks.FURNACE)) {
			helper.assertTrue(changes > 100, block + ", " + recipe.name + " : le four de vanilla n'a rien cuit, comparaison vide");
		}
		helper.assertValueEqual(ship.blockEntityHost().awakeFurnaces(), lit(ship, at) ? 1 : 0, "fours tickés à la fin, " + block + ", " + recipe.name);
		ship.setBlockState(at, Blocks.AIR.defaultBlockState());
		helper.setBlock(worldAt, Blocks.AIR);
	}

	/**
	 * Vaisseau en vol, joueur à bord dans le menu du four : le menu reste ouvert, deux minerais cuisent en 400 ticks, le four s'allume puis
	 * s'éteint, ne coûte plus rien ensuite ; le joueur reçoit les lingots et l'expérience.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 900)
	public void cooksInFlightWithTheMenuOpen(GameTestHelper helper) {
		cookTwo(helper, false);
	}

	/** De même à bord d'un vaisseau garé. */
	@GameTest(environment = NO_GRAVITY, maxTicks = 900)
	public void cooksWhenParked(GameTestHelper helper) {
		cookTwo(helper, true);
	}

	private static void cookTwo(GameTestHelper helper, boolean parked) {
		helper.setBlock(AT, facingWest(Blocks.FURNACE));
		ShipEntity ship = ShipInteractGameTests.deck(helper, 6, null, null);
		BlockPos at = local(helper, ship, AT);
		ServerPlayer player = beside(helper, ship, at, 0);
		Vec3 start = ship.position();
		helper.startSequence()
			.thenExecuteAfter(3, () -> {
				helper.assertValueEqual(ship.blockEntityHost().awakeFurnaces(), 0, "fours vides tickés");
				if (parked) {
					ship.setParked(true);
				} else {
					ship.setVelocity(new Vector3d(0.0, 0.25, 0.0));
				}
				furnace(helper, ship, at).setItem(0, new ItemStack(Items.RAW_IRON, 2));
				furnace(helper, ship, at).setItem(1, new ItemStack(Items.OAK_PLANKS, 2));
				use(player, ship, at);
			})
			.thenExecuteAfter(2, () -> helper.assertTrue(lit(ship, at), "four éteint à bord"))
			.thenExecuteAfter(200, () -> helper.assertValueEqual(furnace(helper, ship, at).getItem(2).getCount(), 1, "lingots après 200 ticks"))
			.thenExecuteAfter(200, () -> {
				helper.assertTrue(player.containerMenu instanceof FurnaceMenu, "menu fermé pendant le vol : " + player.containerMenu);
				double moved = ship.position().distanceTo(start);
				helper.assertTrue(parked ? moved < 0.01 : moved > 3.0, "déplacement du vaisseau : " + moved);
				helper.assertValueEqual(furnace(helper, ship, at).getItem(2).getCount(), 2, "lingots après 400 ticks");
				helper.assertTrue(furnace(helper, ship, at).getItem(0).isEmpty(), "minerai restant");
				click(player, 2, ContainerInput.QUICK_MOVE);
				helper.assertValueEqual(count(player.getInventory(), Items.IRON_INGOT), 2, "lingots pris");
				helper.assertTrue(player.totalExperience == 1 || player.totalExperience == 2, "expérience (1,4 attendue) : " + player.totalExperience);
			})
			.thenExecuteAfter(215, () -> {
				helper.assertFalse(lit(ship, at), "four encore allumé, combustible épuisé");
				helper.assertValueEqual(ship.blockEntityHost().awakeFurnaces(), 0, "four éteint encore tické");
			})
			.thenSucceed();
	}

	/**
	 * Jamais rien d'écrit dans le monde aux coordonnées locales : un four de vanilla éteint y est posé en témoin ; celui de bord s'allume,
	 * cuit et s'éteint, le témoin ne change pas. Détruit, le four de bord lâche ses orbes et son contenu au vaisseau, rien là-bas.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 60)
	public void neverWritesTheWorldAtLocalCoordinates(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		helper.setBlock(AT, facingWest(Blocks.FURNACE));
		ShipEntity ship = ShipInteractGameTests.deck(helper, 6, null, null);
		cleanUp(helper, List.of());
		BlockPos at = local(helper, ship, AT);
		var forced = TopologyTests.forceChunks(level, at, at);
		BlockState replaced = level.getBlockState(at);
		TestCleanups.always(helper, () -> {
			level.setBlockAndUpdate(at, replaced);
			TopologyTests.releaseChunks(level, forced);
		});
		level.setBlockAndUpdate(at, facingWest(Blocks.FURNACE));
		furnace(helper, ship, at).setItem(0, new ItemStack(Items.RAW_IRON));
		furnace(helper, ship, at).setItem(1, new ItemStack(Items.STICK, 3));
		boolean[] burned = new boolean[1];
		for (int tick = 0; tick < 400; tick++) {
			ship.blockEntityHost().tick();
			burned[0] |= lit(ship, at);
			helper.assertValueEqual(level.getBlockState(at), facingWest(Blocks.FURNACE), "bloc du monde aux coordonnées locales, tick " + tick);
		}
		helper.assertTrue(burned[0] && !lit(ship, at) && furnace(helper, ship, at).getItem(2).is(Items.IRON_INGOT), "le four de bord n'a pas cuit");
		helper.assertTrue(level.getBlockEntity(at) instanceof AbstractFurnaceBlockEntity witness && witness.isEmpty(), "témoin rempli");
		// Sans la cuisson ci-dessus (0,7 point, tiré au sort), l'expérience lâchée est exacte.
		ship.setBlockState(at, Blocks.AIR.defaultBlockState());
		ship.setBlockState(at, facingWest(Blocks.FURNACE));
		fill(helper, furnace(helper, ship, at));
		helper.assertTrue(VanillaBlockDamage.crashShip(level, ship, at, ship.getBlockState(at), 1.0e6, true, level.getRandom()), "four non détruit");
		AABB there = new AABB(at).inflate(3.0);
		helper.assertValueEqual(level.getEntitiesOfClass(ExperienceOrb.class, there).size(), 0, "orbes aux coordonnées locales");
		helper.assertValueEqual(onGround(level, there, Items.RAW_IRON), 0, "fer brut aux coordonnées locales");
		helper.assertValueEqual(experience(helper, List.of()), EXPERIENCE, "expérience lâchée au vaisseau");
		helper.assertValueEqual(onGround(level, area(helper), Items.RAW_IRON), RAW, "fer brut lâché au vaisseau");
		helper.assertValueEqual(level.getBlockState(at), facingWest(Blocks.FURNACE), "témoin après la destruction");
		helper.succeed();
	}

	// --- Droits et fermeture du menu -------------------------------------------------------------------------------------

	/** Pont 6 × 3 et four plein en {@link #AT}, assemblés par A : le vaisseau est à lui, protection active. */
	private static ShipEntity shipOfA(GameTestHelper helper, OwnershipGameTests.Cast cast) {
		cleanUp(helper, List.of(cast.a, cast.b, cast.c, cast.op));
		helper.setBlock(AT, facingWest(Blocks.FURNACE));
		fill(helper, helper.getBlockEntity(AT, AbstractFurnaceBlockEntity.class));
		for (int x = 1; x <= 6; x++) {
			for (int z = 2; z <= 4; z++) {
				helper.setBlock(new BlockPos(x, 1, z), ModBlocks.LIGHT_ARMOR_BLOCK);
			}
		}
		ShipOperationResult assembled = ShipAssembler.assemble(helper.getLevel(), helper.absolutePos(new BlockPos(1, 1, 3)), cast.a);
		cast.guard(helper, () -> helper.assertTrue(assembled.success(), "assemblage refusé : " + assembled.message().getString())).run();
		return assembled.ship();
	}

	/**
	 * Vaisseau protégé de A : B, étranger, n'ouvre pas le four (refus des conteneurs), mais ouvre l'établi ; C, de l'équipage, et
	 * l'opérateur ouvrent le four. Le vaisseau passe à B : le menu encore ouvert de C se ferme.
	 */
	@GameTest(environment = PROTECTION, maxTicks = 80)
	public void furnaceFollowsTheCargoRuleAndTheTableIsPublic(GameTestHelper helper) {
		BlockPos tableAt = new BlockPos(4, 2, 2);
		helper.setBlock(tableAt, Blocks.CRAFTING_TABLE);
		OwnershipGameTests.Cast cast = OwnershipGameTests.cast(helper, new BlockPos(1, 2, 3));
		ShipEntity ship = shipOfA(helper, cast);
		BlockPos at = local(helper, ship, AT);
		BlockPos table = local(helper, ship, tableAt);
		helper.startSequence()
			.thenExecuteAfter(2, cast.guard(helper, () -> {
				for (ServerPlayer player : List.of(cast.a, cast.b, cast.c, cast.op)) {
					attach(helper, ship, player, Vec3.atBottomCenterOf(at.west(2)), -90.0F, 20.0F);
				}
				use(cast.b, ship, at);
				assertClosed(helper, "pour un étranger", List.of(cast.b));
				helper.assertTrue(cast.b.denied("message.spacecraft.access.container_owned_by", cast.a.getScoreboardName()),
					"refus non annoncé : " + cast.b.overlays);
				use(cast.b, ship, table);
				helper.assertTrue(cast.b.containerMenu instanceof ShipCraftingMenu, "établi refusé à un étranger");
				for (ServerPlayer player : List.of(cast.a, cast.c, cast.op)) {
					use(player, ship, at);
					helper.assertTrue(player.containerMenu instanceof FurnaceMenu, "four refusé à " + player.getScoreboardName());
				}
				ship.setOwner(cast.b.getUUID(), cast.b.getScoreboardName());
				int menu = cast.c.containerMenu.containerId;
				click(cast.c, menu, 2, ContainerInput.QUICK_MOVE);
				helper.assertValueEqual(held(cast.c, Items.IRON_INGOT), 0, "lingots pris après la perte du droit");
			}))
			.thenExecuteAfter(2, cast.last(helper, () -> {
				assertClosed(helper, "après la perte du droit", List.of(cast.a, cast.c));
				helper.assertTrue(cast.b.containerMenu instanceof ShipCraftingMenu, "établi refermé");
				helper.assertTrue(cast.op.containerMenu instanceof FurnaceMenu, "four refermé pour l'opérateur");
			}))
			.thenSucceed();
	}

	/** Le vaisseau s'en va sans les joueurs restés au sol : leurs menus se ferment, le charbon du curseur et les planches leur reviennent. */
	@GameTest(environment = NO_GRAVITY, maxTicks = 60)
	public void menusCloseWhenTheShipLeaves(GameTestHelper helper) {
		helper.setBlock(new BlockPos(4, 2, 2), Blocks.CRAFTING_TABLE);
		Scene scene = scene(helper, Blocks.FURNACE);
		BlockPos table = local(helper, scene.ship, new BlockPos(4, 2, 2));
		helper.startSequence()
			.thenExecuteAfter(5, () -> {
				openBoth(helper, scene);
				use(scene.second, scene.ship, table);
				layPlanks(helper, scene.second);
				for (ServerPlayer player : scene.players()) {
					ServerShipAttachments.forceDetach(player, ServerShipAttachments.Reason.TELEPORT, false);
				}
				Vector3d away = new Vector3d(scene.ship.getTransform().position()).add(0.0, 14.0, 0.0);
				scene.ship.setPose(away, scene.ship.getTransform().rotation());
			})
			.thenExecuteAfter(2, () -> {
				assertClosed(helper, "le vaisseau parti", scene.players());
				helper.assertValueEqual(held(scene.first, Items.COAL), COAL - 1, "charbon rendu");
				helper.assertValueEqual(held(scene.second, Items.OAK_PLANKS), PLANKS, "planches rendues");
				helper.assertValueEqual(aboard(scene.ship, Items.RAW_IRON), RAW, "fer brut resté à bord");
			})
			.thenSucceed();
	}

	// --- Conservation du four --------------------------------------------------------------------------------------------

	/** Deux joueurs prennent la même pile dans le même tick : un seul l'a, l'expérience est donnée une fois. */
	@GameTest(environment = NO_GRAVITY, maxTicks = 40)
	public void twoPlayersTakeTheSameStackOnce(GameTestHelper helper) {
		Scene scene = scene(helper, Blocks.FURNACE);
		helper.runAfterDelay(5, () -> {
			openBoth(helper, scene);
			for (int slot = 2; slot >= 0; slot -= 2) {
				click(scene.first, slot, ContainerInput.QUICK_MOVE);
				click(scene.second, slot, ContainerInput.QUICK_MOVE);
			}
			assertAllThere(helper, "deux joueurs", scene.players(), COAL - 1);
			helper.assertValueEqual(held(scene.first, Items.IRON_INGOT), INGOTS, "lingots du premier");
			helper.assertValueEqual(held(scene.second, Items.IRON_INGOT), 0, "lingots du second");
			helper.assertValueEqual(experience(helper, scene.players()), EXPERIENCE, "expérience");
			helper.succeed();
		});
	}

	/** Casse à la main par le second joueur, le four s'allumant pendant la casse : contenu, four et expérience lui reviennent, une fois. */
	@GameTest(environment = NO_GRAVITY, maxTicks = 60)
	public void handBreakReturnsEverythingOnce(GameTestHelper helper) {
		Scene scene = scene(helper, Blocks.FURNACE);
		scene.second.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.DIAMOND_PICKAXE));
		helper.assertFalse(lit(scene.ship, scene.at), "four déjà allumé au début de la casse");
		startBreak(helper, scene.second, scene.ship, scene.at);
		helper.startSequence()
			.thenExecuteAfter(15, () -> {
				helper.assertTrue(lit(scene.ship, scene.at), "four resté éteint pendant la casse");
				int[] menus = openBoth(helper, scene);
				ShipInteractionService.handle(scene.second, action(scene.ship, scene.at, Direction.WEST, ShipInteractPayload.Action.STOP_BREAK));
				helper.assertTrue(scene.ship.getBlockState(scene.at).isAir(), "four non cassé : " + scene.ship.getBlockState(scene.at));
				lateClicks(scene, menus);
			})
			.thenExecuteAfter(3, () -> {
				assertAllThere(helper, "après la casse", scene.players(), COAL - 1);
				assertClosed(helper, "après la casse", scene.players());
				helper.assertValueEqual(everywhere(helper, Items.FURNACE, scene.players()), 1, "four rendu");
				helper.assertValueEqual(scene.second.totalExperience, EXPERIENCE, "expérience de celui qui casse");
				helper.assertValueEqual(experience(helper, scene.players()), EXPERIENCE, "expérience en tout");
			})
			.thenSucceed();
	}

	private static void startBreak(GameTestHelper helper, ServerPlayer player, ShipEntity ship, BlockPos local) {
		ShipInteractionService.handle(player, action(ship, local, Direction.WEST, ShipInteractPayload.Action.START_BREAK));
		helper.assertTrue(local.equals(ShipBreakTracker.breaking(player)), "casse non commencée");
	}

	/** Le feu s'éteint pendant la casse : elle continue, le four et son contenu sont rendus une fois. */
	@GameTest(environment = NO_GRAVITY, maxTicks = 200)
	public void breakGoesOnWhenTheFireDies(GameTestHelper helper) {
		ShipEntity ship = ShipInteractGameTests.deck(helper, 6, null, null);
		BlockPos at = local(helper, ship, AT);
		ship.setBlockState(at, facingWest(Blocks.FURNACE));
		ServerPlayer player = beside(helper, ship, at, 0);
		player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.DIAMOND_PICKAXE));
		furnace(helper, ship, at).setItem(0, new ItemStack(Items.RAW_IRON, RAW));
		furnace(helper, ship, at).setItem(1, new ItemStack(Items.STICK));
		helper.startSequence()
			.thenWaitUntil(() -> {
				int left = data(helper, furnace(helper, ship, at)).getShortOr("lit_time_remaining", (short) 0);
				helper.assertTrue(left > 0 && left <= 5, "feu encore pour " + left + " ticks");
			})
			.thenExecute(() -> startBreak(helper, player, ship, at))
			.thenExecuteAfter(15, () -> {
				helper.assertFalse(lit(ship, at), "four encore allumé");
				helper.assertTrue(at.equals(ShipBreakTracker.breaking(player)), "casse oubliée quand le feu s'est éteint");
				ShipInteractionService.handle(player, action(ship, at, Direction.WEST, ShipInteractPayload.Action.STOP_BREAK));
				helper.assertTrue(ship.getBlockState(at).isAir(), "four non cassé : " + ship.getBlockState(at));
				helper.assertValueEqual(everywhere(helper, Items.RAW_IRON, List.of(player)), RAW, "fer brut");
				helper.assertValueEqual(everywhere(helper, Items.FURNACE, List.of(player)), 1, "four rendu");
				helper.assertValueEqual(everywhere(helper, Items.STICK, List.of(player)), 0, "bâton brûlé");
			})
			.thenSucceed();
	}

	/** Tout autre changement d'état fait encore repartir la casse de zéro : four tourné ou remplacé, lampe allumée. */
	@GameTest(environment = NO_GRAVITY, maxTicks = 40)
	public void otherStateChangesStillRestartTheBreak(GameTestHelper helper) {
		ShipEntity ship = ShipInteractGameTests.deck(helper, 6, null, null);
		BlockPos at = local(helper, ship, AT);
		ServerPlayer player = beside(helper, ship, at, 0);
		BlockState furnace = facingWest(Blocks.FURNACE);
		BlockState lamp = Blocks.REDSTONE_LAMP.defaultBlockState();
		Map<BlockState, BlockState> changes = new LinkedHashMap<>();
		changes.put(furnace, furnace.setValue(AbstractFurnaceBlock.FACING, Direction.EAST));
		changes.put(furnace.setValue(AbstractFurnaceBlock.LIT, true), facingWest(Blocks.SMOKER));
		changes.put(lamp, lamp.cycle(BlockStateProperties.LIT));
		var sequence = helper.startSequence();
		changes.forEach((before, after) -> sequence
			.thenExecuteAfter(2, () -> {
				ship.setBlockState(at, before);
				startBreak(helper, player, ship, at);
				ship.setBlockState(at, after);
			})
			.thenExecuteAfter(2, () -> helper.assertTrue(ShipBreakTracker.breaking(player) == null, "casse gardée de " + before + " à " + after)));
		sequence.thenSucceed();
	}

	/**
	 * Vaisseau protégé de A, menus de A et de C ouverts : B, étranger, casse le four. Le bloc est à lui, le contenu tombe au sol et
	 * l'expérience en orbes, une seule fois.
	 */
	@GameTest(environment = PROTECTION, maxTicks = 80)
	public void strangerBreakDropsEverythingOnce(GameTestHelper helper) {
		OwnershipGameTests.Cast cast = OwnershipGameTests.cast(helper, new BlockPos(1, 2, 3));
		ShipEntity ship = shipOfA(helper, cast);
		BlockPos at = local(helper, ship, AT);
		List<ServerPlayer> all = List.of(cast.a, cast.b, cast.c, cast.op);
		helper.startSequence()
			.thenExecuteAfter(2, cast.guard(helper, () -> {
				for (ServerPlayer player : List.of(cast.a, cast.b, cast.c)) {
					attach(helper, ship, player, Vec3.atBottomCenterOf(at.west(2)), -90.0F, 20.0F);
				}
				cast.b.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.DIAMOND_PICKAXE));
				startBreak(helper, cast.b, ship, at);
			}))
			.thenExecuteAfter(15, cast.guard(helper, () -> {
				Scene scene = new Scene(ship, at, cast.a, cast.c);
				int[] menus = openBoth(helper, scene);
				ShipInteractionService.handle(cast.b, action(ship, at, Direction.WEST, ShipInteractPayload.Action.STOP_BREAK));
				helper.assertTrue(ship.getBlockState(at).isAir(), "four non cassé : " + ship.getBlockState(at));
				lateClicks(scene, menus);
				helper.assertValueEqual(cast.b.totalExperience, 0, "expérience remise à l'étranger");
				helper.assertValueEqual(onGround(helper.getLevel(), area(helper), Items.RAW_IRON), RAW, "fer brut au sol");
				helper.assertValueEqual(onGround(helper.getLevel(), area(helper), Items.IRON_INGOT), INGOTS, "lingots au sol");
				helper.assertValueEqual(held(cast.b, Items.FURNACE), 1, "four remis à celui qui casse");
			}))
			.thenExecuteAfter(3, cast.last(helper, () -> {
				assertAllThere(helper, "après la casse par un étranger", all, COAL - 1);
				assertClosed(helper, "après la casse par un étranger", List.of(cast.a, cast.c));
				helper.assertValueEqual(everywhere(helper, Items.FURNACE, all), 1, "fours");
				helper.assertValueEqual(experience(helper, all), EXPERIENCE, "expérience");
			}))
			.thenSucceed();
	}

	/** Arme : le four détruit lâche son contenu et ses orbes, une fois. */
	@GameTest(environment = NO_GRAVITY, maxTicks = 60)
	public void weaponDropsEverythingOnce(GameTestHelper helper) {
		Scene scene = scene(helper, Blocks.FURNACE);
		duringOpenMenus(helper, () -> VanillaBlockDamage.damageShip(helper.getLevel(), scene.ship, scene.at, scene.ship.getBlockState(scene.at), 1.0e6F,
			Shooter.anonymous()), 1, scene, () -> {
				helper.assertTrue(scene.ship.getBlockState(scene.at).isAir(), "four non détruit par l'arme");
				helper.assertValueEqual(onGround(helper.getLevel(), area(helper), Items.RAW_IRON), RAW, "fer brut au sol");
				helper.assertValueEqual(everywhere(helper, Items.FURNACE, scene.players()), 1, "four rendu");
				helper.assertValueEqual(experience(helper, scene.players()), EXPERIENCE, "expérience");
			});
	}

	/** Choc : de même (le four lui-même peut être perdu, jamais son contenu). */
	@GameTest(environment = NO_GRAVITY, maxTicks = 60)
	public void crashDropsEverythingOnce(GameTestHelper helper) {
		Scene scene = scene(helper, Blocks.FURNACE);
		duringOpenMenus(helper, () -> helper.assertTrue(VanillaBlockDamage.crashShip(helper.getLevel(), scene.ship, scene.at,
			scene.ship.getBlockState(scene.at), 1.0e6, true, helper.getLevel().getRandom()), "four non détruit par le choc"), scene, () ->
				helper.assertValueEqual(experience(helper, scene.players()), EXPERIENCE, "expérience"));
	}

	/** Missile qui éclate à bord, au-dessus du four : détruit, il lâche son contenu et ses orbes, une fois. */
	@GameTest(environment = NO_GRAVITY, maxTicks = 60)
	public void missileBlastDropsEverythingOnce(GameTestHelper helper) {
		Scene scene = scene(helper, Blocks.FURNACE);
		scene.players().forEach(player -> player.setInvulnerable(true));
		duringOpenMenus(helper, () -> {
			// À 2 blocs : 250 points au four, qui en encaisse 180 ; 125 au pont dessous, qui en encaisse 200 et le porte jusqu'au bout.
			Vec3 center = scene.ship.getTransform().toWorld(Vec3.atCenterOf(scene.at.above(2)));
			WeaponExplosions.explode(helper.getLevel(), null, center, BlockDefinitions.MISSILE, Shooter.ofPlayer(scene.second));
		}, 1, scene, () -> {
			helper.assertTrue(scene.ship.getBlockState(scene.at).isAir(), "four non détruit par le missile");
			helper.assertValueEqual(onGround(helper.getLevel(), area(helper), Items.RAW_IRON), RAW, "fer brut au sol");
			helper.assertValueEqual(everywhere(helper, Items.FURNACE, scene.players()), 1, "four rendu");
			helper.assertValueEqual(experience(helper, scene.players()), EXPERIENCE, "expérience");
		});
	}

	/** TNT à bord : à bord, elle n'abîme que nos blocs. Le pont saute sous le four, qui reste plein sur son morceau. */
	@GameTest(environment = NO_GRAVITY, maxTicks = 60)
	public void tntAboardLosesNothing(GameTestHelper helper) {
		Scene scene = scene(helper, Blocks.FURNACE);
		scene.players().forEach(player -> player.setInvulnerable(true));
		int blocks = scene.ship.getStorage().blockCount();
		helper.startSequence()
			.thenExecuteAfter(5, () -> {
				int[] menus = openBoth(helper, scene);
				Vec3 center = scene.ship.getTransform().toWorld(Vec3.atCenterOf(scene.at.below()));
				helper.getLevel().explode(null, center.x, center.y, center.z, 4.0F, Level.ExplosionInteraction.TNT);
				lateClicks(scene, menus);
			})
			.thenExecuteAfter(3, () -> {
				assertAllThere(helper, "après la TNT", scene.players(), COAL - 1);
				List<ShipEntity> ships = helper.getLevel().getEntitiesOfClass(ShipEntity.class, area(helper));
				helper.assertValueEqual(ships.stream().filter(ship -> find(ship, Blocks.FURNACE) != null).count(), 1L, "four à bord d'un seul morceau");
				helper.assertTrue(ships.stream().mapToInt(ship -> ship.getStorage().blockCount()).sum() < blocks, "pont intact, explosion sans effet");
			})
			.thenSucceed();
	}

	/** Meuleuse à main : elle ne prend que nos blocs ; four, contenu et menus intacts. */
	@GameTest(environment = NO_GRAVITY, maxTicks = 60)
	public void handGrinderLeavesTheFurnace(GameTestHelper helper) {
		Scene scene = scene(helper, Blocks.FURNACE);
		helper.runAfterDelay(5, () -> {
			openBoth(helper, scene);
			scene.second.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModItems.GRINDER));
			Vec3 hit = Vec3.atCenterOf(scene.at).add(-0.5, 0.0, 0.0);
			for (int tick = 0; tick < 60; tick++) {
				ToolTargets.set(scene.second, new ToolTarget.Ship(scene.ship.getId(), helper.getLevel().getGameTime(), scene.at, Direction.WEST, hit));
				ItemStack tool = scene.second.getMainHandItem();
				tool.getItem().onUseTick(helper.getLevel(), scene.second, tool, HandToolItem.USE_DURATION - tick);
			}
			helper.assertTrue(scene.ship.getBlockState(scene.at).is(Blocks.FURNACE), "four meulé à la main");
			assertAllThere(helper, "après la meuleuse à main", scene.players(), COAL - 1);
			helper.succeed();
		});
	}

	/** Meuleuse de vaisseau devant un autre vaisseau : elle démonte l'armure, laisse le four et son contenu. */
	@GameTest(environment = NO_GRAVITY, maxTicks = 120)
	public void shipGrinderLeavesTheFurnace(GameTestHelper helper) {
		ShipToolGameTests.Rig rig = ShipToolGameTests.rig(helper, ShipToolGameTests.toolLine(ModBlocks.SHIP_GRINDER), new BlockPos(0, 3, 3));
		cleanUp(helper, List.of());
		ShipBlockStorage target = new ShipBlockStorage();
		target.setBlockState(BlockPos.ZERO, facingWest(Blocks.FURNACE));
		target.setBlockState(BlockPos.ZERO.above(), TopologyTests.armor());
		ShipEntity other = TopologyTests.spawn(helper, target, new BlockPos(3, 3, 3));
		fill(helper, furnace(helper, other, BlockPos.ZERO));
		helper.runAfterDelay(100, () -> {
			helper.assertTrue(!other.isRemoved() && other.getBlockState(BlockPos.ZERO).is(Blocks.FURNACE), "four meulé");
			assertAllThere(helper, "après la meuleuse de vaisseau", List.of(), COAL - 1);
			helper.assertValueEqual(count(rig.cargo(), Items.RAW_IRON), 0, "contenu aspiré par la meuleuse");
			helper.succeed();
		});
	}

	/**
	 * Assemblage, désassemblage, puis nouvel assemblage, four ouvert à chaque fois : il emporte son contenu, sa cuisson et l'expérience due ;
	 * dans le monde, c'est un vrai four qui continue.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 100)
	public void assemblyRoundTripKeepsContentAndProgress(GameTestHelper helper) {
		Scene scene = scene(helper, Blocks.FURNACE);
		ShipEntity[] again = new ShipEntity[1];
		int[] progress = new int[1];
		helper.startSequence()
			.thenExecuteAfter(5, () -> {
				int[] menus = openBoth(helper, scene);
				progress[0] = progress(helper, furnace(helper, scene.ship, scene.at));
				helper.assertTrue(progress[0] > 0, "cuisson pas commencée");
				ShipOperationResult back = ShipDisassembler.disassemble(scene.ship);
				helper.assertTrue(back.success(), "désassemblage refusé : " + back.message().getString());
				lateClicks(scene, menus);
			})
			.thenExecuteAfter(3, () -> {
				assertAllThere(helper, "après le désassemblage", scene.players(), COAL - 1);
				assertClosed(helper, "après le désassemblage", scene.players());
				AbstractFurnaceBlockEntity world = helper.getBlockEntity(AT, AbstractFurnaceBlockEntity.class);
				helper.assertFalse(world instanceof ShipFurnace, "four de bord laissé dans le monde");
				helper.assertTrue(helper.getBlockState(AT).getValue(AbstractFurnaceBlock.LIT), "four du monde éteint");
				int now = progress(helper, world);
				helper.assertTrue(now > progress[0], "cuisson arrêtée dans le monde : " + progress[0] + " puis " + now);
				progress[0] = now;
				// Four du monde ouvert par les deux joueurs, puis assemblé.
				int[] menus = new int[2];
				for (int index = 0; index < 2; index++) {
					ServerPlayer player = scene.players().get(index);
					helper.assertTrue(player.openMenu(world).isPresent(), "four du monde non ouvert");
					menus[index] = player.containerMenu.containerId;
				}
				ShipOperationResult result = ShipAssembler.assemble(helper.getLevel(), helper.absolutePos(new BlockPos(1, 1, 3)));
				helper.assertTrue(result.success(), "nouvel assemblage refusé : " + result.message().getString());
				again[0] = result.ship();
				lateClicks(scene, menus);
			})
			.thenExecuteAfter(3, () -> {
				assertAllThere(helper, "après le nouvel assemblage", scene.players(), COAL - 1);
				assertClosed(helper, "après le nouvel assemblage", scene.players());
				ShipFurnace furnace = furnace(helper, again[0], local(helper, again[0], AT));
				helper.assertTrue(progress(helper, furnace) > progress[0], "cuisson arrêtée au nouvel assemblage");
				helper.assertValueEqual(experience(helper, scene.players()), 0, "expérience lâchée");
				furnace.awardUsedRecipesAndPopExperience(scene.first);
				helper.assertValueEqual(experience(helper, scene.players()), EXPERIENCE, "expérience gardée");
			})
			.thenSucceed();
	}

	/** Scission : le four part avec son morceau, contenu et cuisson compris. */
	@GameTest(environment = NO_GRAVITY, maxTicks = 60)
	public void splitKeepsContent(GameTestHelper helper) {
		Scene scene = splitScene(helper, Blocks.FURNACE);
		BlockPos bridge = local(helper, scene.ship, new BlockPos(6, 1, 3));
		int[] progress = new int[1];
		duringOpenMenus(helper, () -> {
			progress[0] = progress(helper, furnace(helper, scene.ship, scene.at));
			TopologyTests.removeAndSplit(scene.ship, bridge);
		}, scene, () -> {
			ShipEntity child = TopologyTests.onlyChild(helper, scene.ship);
			BlockPos at = find(child, Blocks.FURNACE);
			helper.assertTrue(at != null && find(scene.ship, Blocks.FURNACE) == null, "four absent du morceau");
			helper.assertValueEqual(aboard(child, Items.RAW_IRON), RAW, "fer brut dans le morceau");
			helper.assertTrue(progress(helper, furnace(helper, child, at)) > progress[0], "cuisson arrêtée à la scission");
			helper.assertValueEqual(experience(helper, scene.players()), 0, "expérience lâchée");
		});
	}

	/** Pont de 5 blocs, puis un bloc de liaison (6, 1, 3) et un bloc isolé qui porte {@code block} en (7, 2, 3). */
	private static Scene splitScene(GameTestHelper helper, Block block) {
		BlockPos far = new BlockPos(7, 2, 3);
		helper.setBlock(new BlockPos(6, 1, 3), ModBlocks.LIGHT_ARMOR_BLOCK);
		helper.setBlock(far.below(), ModBlocks.LIGHT_ARMOR_BLOCK);
		helper.setBlock(far, block instanceof AbstractFurnaceBlock ? facingWest(block) : block.defaultBlockState());
		if (block instanceof AbstractFurnaceBlock) {
			fill(helper, helper.getBlockEntity(far, AbstractFurnaceBlockEntity.class));
		}
		ShipEntity ship = ShipInteractGameTests.deck(helper, 5, null, null);
		BlockPos at = local(helper, ship, far);
		return new Scene(ship, at, beside(helper, ship, at, -1), beside(helper, ship, at, 0));
	}

	/** Fusion : le four du vaisseau absorbé arrive sur l'autre, celui du survivant ne bouge pas. */
	@GameTest(environment = NO_GRAVITY, maxTicks = 60)
	public void mergeKeepsContent(GameTestHelper helper) {
		BlockPos survivorMerge = new BlockPos(4, 0, 1);
		BlockPos absorbedFurnace = new BlockPos(2, 1, 0);
		ShipBlockStorage survivor = new ShipBlockStorage();
		TopologyTests.box(survivor, new BlockPos(0, 0, 0), new BlockPos(3, 0, 2), TopologyTests.armor());
		survivor.setBlockState(survivorMerge, ModBlocks.MERGE_BLOCK.defaultBlockState().setValue(SEBlock.FACING, Direction.EAST));
		survivor.setBlockState(new BlockPos(0, 1, 0), facingWest(Blocks.SMOKER));
		ShipBlockStorage absorbed = new ShipBlockStorage();
		absorbed.setBlockState(BlockPos.ZERO, ModBlocks.MERGE_BLOCK.defaultBlockState().setValue(SEBlock.FACING, Direction.WEST));
		TopologyTests.box(absorbed, new BlockPos(1, 0, -1), new BlockPos(2, 0, 1), TopologyTests.armor());
		absorbed.setBlockState(absorbedFurnace, facingWest(Blocks.FURNACE));
		ShipEntity s = TopologyTests.spawn(helper, survivor, new BlockPos(0, 2, 1));
		ShipEntity a = TopologyTests.spawn(helper, absorbed, new BlockPos(2, 7, 2));
		fill(helper, furnace(helper, a, absorbedFurnace));
		furnace(helper, s, new BlockPos(0, 1, 0)).setItem(0, new ItemStack(Items.BEEF, 5));
		Scene scene = new Scene(a, absorbedFurnace, ShipAttachGameTests.survivalPlayer(helper), ShipAttachGameTests.survivalPlayer(helper));
		cleanUp(helper, scene.players());
		duringOpenMenus(helper, () -> {
			ShipMergeGameTests.align(s, survivorMerge, Direction.EAST, a, BlockPos.ZERO, AxisRotation.IDENTITY, new Vector3d(), 0.0);
			helper.assertValueEqual(MergeService.merge(s, survivorMerge, a, BlockPos.ZERO), MergeService.Result.MERGED, "fusion");
		}, scene, () -> {
			BlockPos at = find(s, Blocks.FURNACE);
			helper.assertTrue(at != null && a.isRemoved(), "four absent du survivant");
			helper.assertValueEqual(aboard(s, Items.RAW_IRON), RAW, "fer brut sur le survivant");
			helper.assertValueEqual(aboard(s, Items.BEEF), 5, "contenu du fumoir du survivant");
			helper.assertTrue(lit(s, at) && progress(helper, furnace(helper, s, at)) > 5, "cuisson arrêtée à la fusion");
		});
		for (ServerPlayer player : scene.players()) {
			helper.assertTrue(ServerShipAttachments.serverAttach(player, a, Vec3.atBottomCenterOf(new BlockPos(1, 1, 0)), -90.0F, 20.0F), "attache");
		}
	}

	/** Vaisseau supprimé : le contenu du four part avec lui, comme celui d'un cargo ; rien au sol, le charbon au curseur reste au joueur. */
	@GameTest(environment = NO_GRAVITY, maxTicks = 60)
	public void deletedShipTakesTheContentAlong(GameTestHelper helper) {
		Scene scene = scene(helper, Blocks.FURNACE);
		helper.startSequence()
			.thenExecuteAfter(5, () -> {
				int[] menus = openBoth(helper, scene);
				scene.ship.discard();
				lateClicks(scene, menus);
			})
			.thenExecuteAfter(3, () -> {
				assertClosed(helper, "après la suppression", scene.players());
				helper.assertValueEqual(everywhere(helper, Items.RAW_IRON, scene.players()), 0, "fer brut");
				helper.assertValueEqual(everywhere(helper, Items.IRON_INGOT, scene.players()), 0, "lingots");
				helper.assertValueEqual(held(scene.first, Items.COAL), COAL - 1, "charbon du joueur");
			})
			.thenSucceed();
	}

	/** Déchargement, puis rechargement depuis le NBT : contenu, feu, avancement et expérience retrouvés, une seule fois. */
	@GameTest(environment = NO_GRAVITY, maxTicks = 60)
	public void unloadAndReloadKeepsContent(GameTestHelper helper) {
		Scene scene = scene(helper, Blocks.FURNACE);
		ShipEntity[] loaded = new ShipEntity[1];
		int[] progress = new int[1];
		duringOpenMenus(helper, () -> {
			progress[0] = progress(helper, furnace(helper, scene.ship, scene.at));
			CompoundTag saved = TopologyTests.save(helper, scene.ship);
			scene.ship.remove(Entity.RemovalReason.UNLOADED_TO_CHUNK);
			loaded[0] = TopologyTests.read(helper, saved);
			helper.assertTrue(helper.getLevel().addFreshEntity(loaded[0]), "vaisseau relu refusé");
		}, scene, () -> {
			ShipFurnace furnace = furnace(helper, loaded[0], scene.at);
			helper.assertTrue(lit(loaded[0], scene.at) && progress(helper, furnace) > progress[0], "cuisson non reprise");
			furnace.awardUsedRecipesAndPopExperience(scene.second);
			helper.assertValueEqual(experience(helper, scene.players()), EXPERIENCE, "expérience gardée");
		});
	}

	/** Joueur parti avec les lingots : sur disque, le vaisseau ne les a plus (il est écrit avec l'inventaire). */
	@GameTest(environment = MISC, maxTicks = 200)
	public void takenItemsAreWrittenWithTheLeavingPlayer(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		Scene scene = scene(helper, Blocks.FURNACE);
		helper.startSequence()
			.thenExecuteAfter(5, () -> {
				openBoth(helper, scene);
				helper.assertTrue(ShipSaves.writeNow(scene.ship), "écriture immédiate refusée");
				click(scene.second, 2, ContainerInput.QUICK_MOVE);
				helper.assertValueEqual(held(scene.second, Items.IRON_INGOT), INGOTS, "lingots pris");
				level.getServer().getPlayerList().remove(scene.second);
			})
			.thenExecuteAfter(2, () -> {
				CompoundTag onDisk = PersistenceGameTests.entityOnDisk(level, scene.ship.chunkPosition(), scene.ship.getUUID());
				helper.assertTrue(onDisk != null, "vaisseau absent du disque");
				ShipEntity written = TopologyTests.read(helper, onDisk);
				helper.assertValueEqual(aboard(written, Items.IRON_INGOT), 0, "lingots encore à bord sur disque");
				helper.assertValueEqual(aboard(written, Items.RAW_IRON), RAW, "fer brut à bord sur disque");
			})
			.thenSucceed();
	}

	/**
	 * Transition orbitale, inventaires pleins : un passager dans le four, charbon au curseur ; un autre à l'établi, planches posées ; un
	 * troisième au sol dans le four. Rien ne reste dans l'ancien niveau, rien n'est doublé, la cuisson continue.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 3000)
	public void transferKeepsFurnaceAndTable(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		ServerLevel dest = OrbitGameTests.nether(helper);
		BlockPos tableAt = new BlockPos(4, 2, 2);
		helper.setBlock(tableAt, Blocks.CRAFTING_TABLE);
		Scene scene = scene(helper, Blocks.FURNACE);
		BlockPos table = local(helper, scene.ship, tableAt);
		ServerPlayer outside = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(4, 1, 1), TestPlayers.uniqueName("sol"));
		cleanUp(helper, List.of(outside));
		List<ServerPlayer> all = List.of(scene.first, scene.second, outside);
		Vec3 destination = new Vec3(scene.ship.getX(), 200.0, scene.ship.getZ());
		OrbitGameTests.forceNether(dest, destination, true);
		TestCleanups.always(helper, () -> OrbitGameTests.forceNether(dest, destination, false));
		ShipEntity[] moved = new ShipEntity[1];
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(OrbitGameTests.netherReady(dest, destination), "chunks du Nether pas encore générés"))
			.thenExecute(() -> {
				int[] menus = openBoth(helper, scene);
				for (ServerPlayer player : scene.players()) {
					for (int slot = 0; slot < 36; slot++) {
						player.getInventory().setItem(slot, new ItemStack(Items.DIRT, 64));
					}
				}
				use(scene.second, scene.ship, table);
				layPlanks(helper, scene.second);
				helper.assertTrue(outside.openMenu(furnace(helper, scene.ship, scene.at)).isPresent(), "four non ouvert du sol");
				int outsideMenu = outside.containerMenu.containerId;
				moved[0] = ShipTransfer.transfer(scene.ship, dest, destination, null);
				helper.assertTrue(moved[0] != null, "transfert refusé");
				ShipEntity arrived = moved[0];
				TestCleanups.always(helper, arrived::discard);
				lateClicks(scene, menus);
				click(outside, outsideMenu, 0, ContainerInput.QUICK_MOVE);
				click(outside, outsideMenu, 2, ContainerInput.QUICK_MOVE);
			})
			.thenExecuteAfter(3, () -> {
				assertClosed(helper, "après la transition", all);
				AABB there = AABB.ofSize(moved[0].position(), 24.0, 40.0, 24.0);
				Map<Item, Integer> expected = Map.of(Items.RAW_IRON, RAW, Items.IRON_INGOT, INGOTS, Items.OAK_PLANKS, PLANKS);
				expected.forEach((item, total) -> {
					int left = everywhere(helper, item, List.of());
					int arrived = aboard(moved[0], item) + onGround(dest, there, item) + all.stream().mapToInt(player -> held(player, item)).sum();
					helper.assertValueEqual(left, 0, item + " laissés au départ");
					helper.assertValueEqual(arrived, total, item + " à l'arrivée");
				});
				int coal = aboard(moved[0], Items.COAL) + onGround(dest, there, Items.COAL) + all.stream().mapToInt(player -> held(player, Items.COAL)).sum();
				helper.assertTrue(coal == COAL - 1 && everywhere(helper, Items.COAL, List.of()) == 0, "charbon à l'arrivée : " + coal);
				helper.assertTrue(lit(moved[0], scene.at), "four éteint par la transition");
				dest.getEntitiesOfClass(ItemEntity.class, there).forEach(Entity::discard);
			})
			.thenSucceed();
	}

	// --- Conservation de l'établi ----------------------------------------------------------------------------------------

	/** Pose 4 planches dans chacune des 9 cases de l'établi ouvert par ce joueur. */
	private static void layPlanks(GameTestHelper helper, ServerPlayer player) {
		helper.assertTrue(player.containerMenu instanceof ShipCraftingMenu, "établi non ouvert : " + player.containerMenu);
		for (int slot = 1; slot <= 9; slot++) {
			player.containerMenu.getSlot(slot).set(new ItemStack(Items.OAK_PLANKS, PLANKS / 9));
		}
	}

	private static void tableEvent(GameTestHelper helper, Scene scene, Runnable event, Runnable after) {
		helper.startSequence()
			.thenExecuteAfter(3, () -> {
				use(scene.first, scene.ship, scene.at);
				layPlanks(helper, scene.first);
				int menu = scene.first.containerMenu.containerId;
				event.run();
				for (int slot = 0; slot <= 9; slot++) {
					click(scene.first, menu, slot, ContainerInput.QUICK_MOVE);
				}
			})
			.thenExecuteAfter(3, () -> {
				assertClosed(helper, "de l'établi", List.of(scene.first));
				helper.assertValueEqual(everywhere(helper, Items.OAK_PLANKS, scene.players()), PLANKS, "planches");
				after.run();
			})
			.thenSucceed();
	}

	private static void allBackToThePlayer(GameTestHelper helper, Scene scene) {
		helper.assertValueEqual(held(scene.first, Items.OAK_PLANKS), PLANKS, "planches rendues au joueur");
	}

	/** Fabrication à bord : un établi donné par quatre planches, ingrédients consommés, rien de plus. */
	@GameTest(environment = NO_GRAVITY, maxTicks = 40)
	public void craftsAboard(GameTestHelper helper) {
		Scene scene = scene(helper, Blocks.CRAFTING_TABLE);
		helper.runAfterDelay(3, () -> {
			use(scene.first, scene.ship, scene.at);
			for (int slot : new int[] {1, 2, 4, 5}) {
				scene.first.containerMenu.getSlot(slot).set(new ItemStack(Items.OAK_PLANKS, 2));
			}
			helper.assertTrue(scene.first.containerMenu.getSlot(0).getItem().is(Items.CRAFTING_TABLE), "résultat affiché");
			click(scene.first, 0, ContainerInput.PICKUP);
			helper.assertValueEqual(held(scene.first, Items.CRAFTING_TABLE), 1, "établi fabriqué");
			helper.assertValueEqual(held(scene.first, Items.OAK_PLANKS), 4, "planches restantes");
			scene.first.closeContainer();
			helper.assertValueEqual(count(scene.first.getInventory(), Items.OAK_PLANKS), 4, "planches rendues à la fermeture");
			helper.assertValueEqual(count(scene.first.getInventory(), Items.CRAFTING_TABLE), 1, "établi rendu à la fermeture");
			helper.succeed();
		});
	}

	@GameTest(environment = NO_GRAVITY, maxTicks = 40)
	public void closedTableReturnsIngredients(GameTestHelper helper) {
		Scene scene = scene(helper, Blocks.CRAFTING_TABLE);
		tableEvent(helper, scene, scene.first::closeContainer, () -> allBackToThePlayer(helper, scene));
	}

	@GameTest(environment = NO_GRAVITY, maxTicks = 40)
	public void removedTableReturnsIngredients(GameTestHelper helper) {
		Scene scene = scene(helper, Blocks.CRAFTING_TABLE);
		tableEvent(helper, scene, () -> scene.ship.setBlockState(scene.at, Blocks.AIR.defaultBlockState()), () -> allBackToThePlayer(helper, scene));
	}

	@GameTest(environment = NO_GRAVITY, maxTicks = 40)
	public void splitTableReturnsIngredients(GameTestHelper helper) {
		Scene scene = splitScene(helper, Blocks.CRAFTING_TABLE);
		BlockPos bridge = local(helper, scene.ship, new BlockPos(6, 1, 3));
		tableEvent(helper, scene, () -> TopologyTests.removeAndSplit(scene.ship, bridge), () -> allBackToThePlayer(helper, scene));
	}

	@GameTest(environment = NO_GRAVITY, maxTicks = 40)
	public void deletedShipReturnsIngredients(GameTestHelper helper) {
		Scene scene = scene(helper, Blocks.CRAFTING_TABLE);
		tableEvent(helper, scene, scene.ship::discard, () -> allBackToThePlayer(helper, scene));
	}

	/** Joueur parti : ses planches sont dans l'inventaire écrit avec lui, pas au sol derrière le vaisseau. */
	@GameTest(environment = NO_GRAVITY, maxTicks = 40)
	public void leavingPlayerKeepsIngredients(GameTestHelper helper) {
		Scene scene = scene(helper, Blocks.CRAFTING_TABLE);
		helper.runAfterDelay(3, () -> {
			use(scene.first, scene.ship, scene.at);
			layPlanks(helper, scene.first);
			helper.getLevel().getServer().getPlayerList().remove(scene.first);
			helper.assertValueEqual(count(scene.first.getInventory(), Items.OAK_PLANKS), PLANKS, "planches parties avec le joueur");
			helper.assertValueEqual(onGround(helper.getLevel(), area(helper), Items.OAK_PLANKS), 0, "planches au sol");
			helper.succeed();
		});
	}

	/** De même, inventaire plein sauf une place pour 10 planches : elles y vont, les autres tombent au sol, aucune n'est perdue ni doublée. */
	@GameTest(environment = NO_GRAVITY, maxTicks = 40)
	public void leavingPlayerWithAFullInventoryDropsTheRest(GameTestHelper helper) {
		Scene scene = scene(helper, Blocks.CRAFTING_TABLE);
		helper.runAfterDelay(3, () -> {
			for (int slot = 0; slot < 36; slot++) {
				scene.first.getInventory().setItem(slot, slot == 0 ? new ItemStack(Items.OAK_PLANKS, 54) : new ItemStack(Items.DIRT, 64));
			}
			use(scene.first, scene.ship, scene.at);
			layPlanks(helper, scene.first);
			helper.getLevel().getServer().getPlayerList().remove(scene.first);
			helper.assertValueEqual(count(scene.first.getInventory(), Items.OAK_PLANKS), 64, "planches parties avec le joueur");
			helper.assertValueEqual(count(scene.first.getInventory(), Items.DIRT), 35 * 64, "terre partie avec le joueur");
			helper.assertValueEqual(onGround(helper.getLevel(), area(helper), Items.OAK_PLANKS), 54 + PLANKS - 64, "planches au sol");
			helper.assertValueEqual(onGround(helper.getLevel(), area(helper), Items.DIRT), 0, "terre au sol");
			helper.succeed();
		});
	}

	/** Mort : les planches tombent avec le reste de l'inventaire ; inventaire gardé à la mort, elles y retournent. */
	@GameTest(environment = NO_GRAVITY, maxTicks = 40)
	public void deadPlayerLosesNoIngredients(GameTestHelper helper) {
		Scene scene = scene(helper, Blocks.CRAFTING_TABLE);
		ServerLevel level = helper.getLevel();
		helper.startSequence()
			.thenExecuteAfter(3, () -> {
				for (ServerPlayer player : scene.players()) {
					use(player, scene.ship, scene.at);
					layPlanks(helper, player);
				}
				boolean kept = level.getGameRules().get(GameRules.KEEP_INVENTORY);
				level.getGameRules().set(GameRules.KEEP_INVENTORY, true, level.getServer());
				try {
					scene.first.kill(level);
				} finally {
					level.getGameRules().set(GameRules.KEEP_INVENTORY, false, level.getServer());
				}
				try {
					scene.second.kill(level);
				} finally {
					level.getGameRules().set(GameRules.KEEP_INVENTORY, kept, level.getServer());
				}
				helper.assertValueEqual(count(scene.first.getInventory(), Items.OAK_PLANKS), PLANKS, "planches gardées par le premier mort");
				helper.assertValueEqual(onGround(level, area(helper), Items.OAK_PLANKS), PLANKS, "planches tombées avec le second");
			})
			.thenExecuteAfter(3, () -> {
				assertClosed(helper, "d'un mort", scene.players());
				helper.assertValueEqual(everywhere(helper, Items.OAK_PLANKS, scene.players()), 2 * PLANKS, "planches en tout");
			})
			.thenSucceed();
	}

	/** Passage annulé : les ingrédients mis de côté reviennent dans leurs cases, le résultat avec eux ; entre-temps, rien à prendre. */
	@GameTest(environment = NO_GRAVITY, maxTicks = 40)
	public void cancelledTransferPutsIngredientsBack(GameTestHelper helper) {
		Scene scene = scene(helper, Blocks.CRAFTING_TABLE);
		helper.runAfterDelay(3, () -> {
			use(scene.first, scene.ship, scene.at);
			AbstractContainerMenu menu = scene.first.containerMenu;
			menu.getSlot(3).set(new ItemStack(Items.OAK_LOG, 5));
			helper.assertTrue(menu.getSlot(0).getItem().is(Items.OAK_PLANKS), "résultat affiché");
			List<CarriedStacks.Held> aside = new ArrayList<>();
			CarriedStacks.setAside(scene.first, aside);
			helper.assertTrue(menu.getSlot(3).getItem().isEmpty() && menu.getSlot(0).getItem().isEmpty(), "ingrédient ou résultat encore à prendre");
			CarriedStacks.giveBack(aside);
			helper.assertValueEqual(menu.getSlot(3).getItem().getCount(), 5, "ingrédients reposés");
			helper.assertTrue(menu.getSlot(0).getItem().is(Items.OAK_PLANKS), "résultat affiché de nouveau");
			helper.assertValueEqual(held(scene.first, Items.OAK_LOG), 5, "bûches en tout");
			helper.succeed();
		});
	}

	// --- Plans, anciennes sauvegardes ------------------------------------------------------------------------------------

	/** Un plan garde le four éteint et tourné, jamais son contenu. */
	@GameTest(environment = NO_GRAVITY, maxTicks = 40)
	public void blueprintNeverCopiesTheContent(GameTestHelper helper) {
		Scene scene = scene(helper, Blocks.FURNACE);
		helper.runAfterDelay(5, () -> {
			helper.assertTrue(lit(scene.ship, scene.at), "four éteint");
			scene.ship.flushBlockEntities();
			BlueprintData plan = BlueprintData.capture(UUID.randomUUID(), "Fours", UUID.randomUUID(), "Testeur", 0L, scene.ship.getStorage(),
				state -> false);
			int[] furnaces = new int[1];
			plan.forEachBlock((x, y, z, state) -> {
				if (state.is(Blocks.FURNACE)) {
					furnaces[0]++;
					helper.assertValueEqual(state, facingWest(Blocks.FURNACE), "four du plan");
				}
			});
			helper.assertValueEqual(furnaces[0], 1, "fours dans le plan");
			String saved = BlueprintData.CODEC.encodeStart(helper.getLevel().registryAccess().createSerializationContext(NbtOps.INSTANCE), plan)
				.getOrThrow().toString();
			helper.assertTrue(saved.contains("furnace") && !saved.contains("raw_iron") && !saved.contains("iron_ingot"), "contenu copié dans le plan : " + saved);
			helper.succeed();
		});
	}

	/**
	 * Vaisseau d'avant ce changement : le NBT d'un four embarqué (inerte alors) est celui de vanilla, il cuit dès le chargement ; un four sans
	 * NBT est vide ; des données illisibles restent telles quelles, le bloc reste inerte et le dit au clic droit.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 40)
	public void oldShipsKeepTheirFurnaces(GameTestHelper helper) {
		TestPlayers.Probe player = TestPlayers.probe(helper, GameType.SURVIVAL, new BlockPos(3, 5, 3), TestPlayers.uniqueName("four"), false);
		cleanUp(helper, List.of(player));
		BlockPos full = new BlockPos(0, 1, 0);
		BlockPos empty = new BlockPos(1, 1, 0);
		BlockPos wrong = new BlockPos(2, 1, 0);
		helper.setBlock(AT, facingWest(Blocks.FURNACE));
		fill(helper, helper.getBlockEntity(AT, AbstractFurnaceBlockEntity.class));
		CompoundTag old = helper.getBlockEntity(AT, AbstractFurnaceBlockEntity.class).saveWithFullMetadata(helper.getLevel().registryAccess());
		helper.setBlock(AT, Blocks.AIR);
		helper.getLevel().getEntitiesOfClass(ItemEntity.class, area(helper)).forEach(Entity::discard);
		helper.getLevel().getEntitiesOfClass(ExperienceOrb.class, area(helper)).forEach(Entity::discard);
		CompoundTag barrel = new CompoundTag();
		barrel.putString("id", "minecraft:barrel");
		barrel.putString("CustomName", "Soute");
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, BlockPos.ZERO, new BlockPos(2, 0, 0), TopologyTests.armor());
		for (BlockPos pos : List.of(full, empty, wrong)) {
			storage.setBlockState(pos, facingWest(Blocks.FURNACE));
		}
		storage.setBlockEntityData(full, old);
		storage.setBlockEntityData(wrong, barrel);
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(2, 3, 3));
		helper.runAfterDelay(5, () -> {
			helper.assertTrue(lit(ship, full), "four d'une ancienne sauvegarde éteint");
			assertAllThere(helper, "ancienne sauvegarde", List.of(), COAL - 1);
			helper.assertTrue(furnace(helper, ship, empty).isEmpty() && !lit(ship, empty), "four sans NBT");
			helper.assertTrue(ship.blockEntityHost().furnace(wrong) == null, "four créé depuis les données d'un tonneau");
			helper.assertValueEqual(ship.getBlockEntityData(wrong), barrel, "données illisibles gardées");
			attach(helper, ship, player, Vec3.atBottomCenterOf(empty.above()), -90.0F, 60.0F);
			use(player, ship, wrong);
			assertClosed(helper, "d'un four illisible", List.of(player));
			helper.assertTrue(player.shown("message.spacecraft.furnace.unreadable"), "four illisible muet : " + player.overlays);
			helper.assertTrue(TopologyTests.save(helper, ship).toString().contains("Soute"), "données illisibles perdues à la sauvegarde");
			helper.succeed();
		});
	}
}
