package com.spacecraft.test;

import com.spacecraft.access.AccessRules;
import com.spacecraft.access.BlockOwner;
import com.spacecraft.access.ContainerOwnership;
import com.spacecraft.combat.Shooter;
import com.spacecraft.combat.WeaponBlockEntity;
import com.spacecraft.combat.WeaponExplosions;
import com.spacecraft.combat.WeaponRules;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.block.life.AirVentBlock;
import com.spacecraft.content.block.door.SlidingDoorBlock;
import com.spacecraft.content.blockentity.CargoContainerBlockEntity;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.content.blockentity.power.ReactorBlockEntity;
import com.spacecraft.content.blockentity.ship.ConnectorBlockEntity;
import com.spacecraft.content.item.HandToolItem;
import com.spacecraft.content.item.ToolTarget;
import com.spacecraft.content.item.ToolTargets;
import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.grid.construction.ChunkConstructionStore;
import com.spacecraft.grid.conveyor.ConveyorNetwork;
import com.spacecraft.grid.staticgrid.StaticGridManager;
import com.spacecraft.logic.Agent;
import com.spacecraft.logic.TargetRights;
import com.spacecraft.logic.config.BlockConfigService;
import com.spacecraft.logic.terminal.ConstructView;
import com.spacecraft.logic.terminal.TerminalService;
import com.spacecraft.network.ShipSync;
import com.spacecraft.network.payload.PilotStatusPayload;
import com.spacecraft.network.payload.ShipInteractPayload;
import com.spacecraft.registry.ModAttachments;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.ModItems;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.assembly.ShipAssembler;
import com.spacecraft.ship.assembly.ShipOperationResult;
import com.spacecraft.ship.attach.ServerShipAttachments;
import com.spacecraft.ship.dock.DockLink;
import com.spacecraft.ship.dock.DockingService;
import com.spacecraft.ship.interact.ShipInteractionService;
import com.spacecraft.ship.interact.ShipProtection;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.test.TestPlayers.Probe;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.protocol.game.ServerboundPickItemFromBlockPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.vehicle.minecart.AbstractMinecart;
import net.minecraft.world.entity.vehicle.minecart.MinecartHopper;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.ItemContainerContents;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.HopperBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.ChestType;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.scores.PlayerTeam;
import org.joml.Vector3d;

/**
 * Casser oui, fouiller non (retour du joueur du 2026-10-21, docs/OWNERSHIP.md), protection active (lot {@code ship_protection}) :
 * A propriétaire, B non allié, C allié (même équipe que A), O opérateur.
 * <ul>
 *   <li>B casse les blocs de A : à la main, à la meuleuse, aux armes et aux explosions, sur un vaisseau protégé comme sur une
 *       station ; le contenu d'un conteneur détruit tombe au sol, jamais dans l'inventaire de B ;</li>
 *   <li>B n'ouvre ni un cargo du mod (vaisseau, station), ni un coffre, un tonneau, un four ou une boîte de shulker vanilla posés
 *       par A, ni le terminal de grille ou l'écran de réglage de A, ni sa porte, son moteur, sa bouche d'aération, son panneau
 *       solaire ; C et O le peuvent ; un conteneur sans poseur est public ; un coffre posé contre celui d'un non-allié reste
 *       simple ; un double coffre mêlé d'avant suit la règle la plus stricte ; la copie avec données ne recopie pas le contenu ;
 *       un écran se ferme quand on quitte l'équipe ;</li>
 *   <li>entonnoirs (de B, publics) et wagonnets-entonnoirs (de B, posés par distributeur) sous un coffre de A : rien n'est aspiré ;
 *       ceux de A : oui ; convoyeurs d'une grille du monde mêlée et connecteur verrouillé entre grilles de A et B : aucun
 *       échange ; entre alliés, ou avec un connecteur public : oui ;</li>
 *   <li>les protections du monde restent prioritaires (mode aventure, mod de protection) ; règle
 *       {@code spacecraft:break_others_property} fausse (lot {@code ownership_coop}) : seul l'équipage casse le vaisseau.</li>
 * </ul>
 * Chaque étape referme le scénario (joueurs, équipe, vaisseaux) si elle échoue ({@link Cast#guard}).
 */
public class OwnershipGameTests {
	private static final String PROTECTION = TopologyTests.PROTECTION;
	private static final String COOP = "spacecraft-test:ownership_coop";
	private static final String CONTAINER_DENIED = "message.spacecraft.access.container_owned_by";
	private static final String BLOCK_DENIED = "message.spacecraft.access.owned_by";
	private static final String SHIP_DENIED = "message.spacecraft.ship.owned_by";

	/** « Mod de protection » de test : positions monde dont la casse est refusée. */
	private static final Set<BlockPos> DENIED_BREAK = ConcurrentHashMap.newKeySet();

	static {
		PlayerBlockBreakEvents.BEFORE.register((level, player, pos, state, blockEntity) -> !DENIED_BREAK.contains(pos));
	}

	/** Les quatre joueurs du scénario, l'équipe de A et C, et ce qu'il faut retirer à la fin (joueurs en plus, vaisseaux). */
	static final class Cast {
		final Probe a;
		final Probe b;
		final Probe c;
		final Probe op;
		final PlayerTeam team;
		private final List<Runnable> cleanups = new ArrayList<>();
		private boolean closed;

		Cast(Probe a, Probe b, Probe c, Probe op, PlayerTeam team) {
			this.a = a;
			this.b = b;
			this.c = c;
			this.op = op;
			this.team = team;
		}

		/** À faire à la fermeture du scénario (vaisseau à retirer, joueur en plus). */
		<T> T later(T value, Runnable cleanup) {
			cleanups.add(cleanup);
			return value;
		}

		void close(GameTestHelper helper) {
			if (closed) {
				return;
			}
			closed = true;
			for (Runnable cleanup : cleanups) {
				cleanup.run();
			}
			helper.getLevel().getScoreboard().removePlayerTeam(team);
			for (Probe probe : List.of(a, b, c, op)) {
				// Déjà déconnecté par le scénario (propriétaire hors ligne) : rien à refaire.
				TestPlayers.disconnect(helper, probe);
			}
		}

		/** Étape d'une séquence qui referme le scénario si elle échoue (l'erreur est relancée). */
		Runnable guard(GameTestHelper helper, Runnable body) {
			return () -> {
				try {
					body.run();
				} catch (RuntimeException | Error failure) {
					close(helper);
					throw failure;
				}
			};
		}

		/** Dernière étape : le scénario est refermé quoi qu'il arrive. */
		Runnable last(GameTestHelper helper, Runnable body) {
			return () -> {
				try {
					body.run();
				} finally {
					close(helper);
				}
			};
		}
	}

	private static String uniqueName(String prefix) {
		return TestPlayers.uniqueName(prefix);
	}

	/** Joueur de test qui garde ses messages ({@link TestPlayers#probe}). */
	static Probe probe(GameTestHelper helper, GameType mode, BlockPos feet, String name, boolean operator) {
		return TestPlayers.probe(helper, mode, feet, name, operator);
	}

	static Cast cast(GameTestHelper helper, BlockPos feet) {
		return cast(helper, feet, true);
	}

	/**
	 * Distribution A, B, C, O ; {@code protected_} : la protection doit être active (sinon le scénario se referme en échec) ; faux
	 * pour un lot où elle est coupée ({@code CrewSeatGameTests}).
	 */
	static Cast cast(GameTestHelper helper, BlockPos feet, boolean protected_) {
		Probe a = probe(helper, GameType.SURVIVAL, feet, uniqueName("owner"), false);
		Probe b = probe(helper, GameType.SURVIVAL, feet, uniqueName("stranger"), false);
		Probe c = probe(helper, GameType.SURVIVAL, feet, uniqueName("ally"), false);
		Probe op = probe(helper, GameType.SURVIVAL, feet, uniqueName("op"), true);
		PlayerTeam team = helper.getLevel().getScoreboard().addPlayerTeam(uniqueName("crew"));
		helper.getLevel().getScoreboard().addPlayerToTeam(a.getScoreboardName(), team);
		helper.getLevel().getScoreboard().addPlayerToTeam(c.getScoreboardName(), team);
		Cast cast = new Cast(a, b, c, op, team);
		cast.guard(helper, () -> helper.assertTrue(AccessRules.active(helper.getLevel().getServer()) == protected_,
			protected_ ? "protection inactive dans l'environnement de test" : "protection active dans l'environnement coupé")).run();
		return cast;
	}

	/** Joueur de plus, retiré à la fermeture du scénario. */
	private static Probe extra(GameTestHelper helper, Cast cast, GameType mode, BlockPos feet, String prefix) {
		Probe probe = probe(helper, mode, feet, uniqueName(prefix), false);
		return cast.later(probe, () -> helper.getLevel().getServer().getPlayerList().remove(probe));
	}

	/** Clic droit à main vide sur un bloc du monde, par le vrai chemin du serveur ({@code useItemOn}, {@code UseBlockCallback}). */
	private static InteractionResult use(GameTestHelper helper, ServerPlayer player, BlockPos relative) {
		BlockPos pos = helper.absolutePos(relative);
		return player.gameMode.useItemOn(player, helper.getLevel(), player.getMainHandItem(), InteractionHand.MAIN_HAND,
			new BlockHitResult(Vec3.atCenterOf(pos).add(0.0, 0.5, 0.0), Direction.UP, pos, false));
	}

	/** Pose l'objet de bloc {@code item} sur le dessus de {@code support} au nom du joueur (vrai {@code BlockItem#place}). */
	private static void place(GameTestHelper helper, ServerPlayer player, Item item, BlockPos support) {
		player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(item));
		use(helper, player, support);
		player.setItemInHand(InteractionHand.MAIN_HAND, ItemStack.EMPTY);
	}

	private static boolean menuOpen(ServerPlayer player) {
		return player.containerMenu != player.inventoryMenu;
	}

	private static void close(ServerPlayer player) {
		if (menuOpen(player)) {
			player.closeContainer();
		}
	}

	/** Refusé : aucun menu ouvert (donc aucun contenu envoyé) et refus de clé {@code key} annoncé au nom du propriétaire. */
	private static void assertDenied(GameTestHelper helper, Probe player, String key, String owner, String what) {
		helper.assertTrue(!menuOpen(player), what + " : menu ouvert pour un non-allié");
		helper.assertTrue(player.denied(key, owner), what + " : refus « " + key + " » nommant " + owner + " absent (" + player.overlays + ")");
		player.overlays.clear();
	}

	private static void assertOpened(GameTestHelper helper, ServerPlayer player, String what) {
		helper.assertTrue(menuOpen(player), what + " : menu non ouvert");
		close(player);
	}

	/** Objets {@code item} au sol dans la zone du test (élargie de 2 blocs). */
	private static int ground(GameTestHelper helper, Item item) {
		AABB area = new AABB(helper.absolutePos(BlockPos.ZERO)).expandTowards(8.0, 8.0, 8.0).inflate(2.0);
		return TopologyTests.droppedItems(helper, area, item);
	}

	/** {@code ticks} ticks de meuleuse à main sur un bloc de vaisseau (comme {@code ShipProtectionGameTests#useTicks}). */
	private static void grindShip(ServerPlayer player, ShipEntity ship, BlockPos local, int ticks) {
		Vec3 hit = Vec3.atCenterOf(local).add(0.0, 0.5, 0.0);
		player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModItems.GRINDER));
		for (int tick = 0; tick < ticks; tick++) {
			ToolTargets.set(player, new ToolTarget.Ship(ship.getId(), ship.level().getGameTime(), local, Direction.UP, hit));
			ItemStack stack = player.getMainHandItem();
			stack.getItem().onUseTick(player.level(), player, stack, HandToolItem.USE_DURATION - tick);
		}
	}

	/** {@code ticks} ticks de meuleuse à main sur un bloc du monde. */
	private static void grindWorld(GameTestHelper helper, ServerPlayer player, BlockPos relative, int ticks) {
		BlockPos pos = helper.absolutePos(relative);
		Vec3 hit = Vec3.atCenterOf(pos).add(0.0, 0.5, 0.0);
		player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModItems.GRINDER));
		for (int tick = 0; tick < ticks; tick++) {
			ToolTargets.set(player, new ToolTarget.World(pos, Direction.UP, hit));
			ItemStack stack = player.getMainHandItem();
			stack.getItem().onUseTick(player.level(), player, stack, HandToolItem.USE_DURATION - tick);
		}
	}

	/** Pont 5 × 3 d'armure légère (y = 1, x 1..5, z 2..4) et blocs posés dessus, assemblé au nom de {@code owner}. */
	private static ShipEntity deck(GameTestHelper helper, Cast cast, ServerPlayer owner) {
		for (int x = 1; x <= 5; x++) {
			for (int z = 2; z <= 4; z++) {
				helper.setBlock(new BlockPos(x, 1, z), ModBlocks.LIGHT_ARMOR_BLOCK);
			}
		}
		ShipOperationResult assembled = ShipAssembler.assemble(helper.getLevel(), helper.absolutePos(new BlockPos(1, 1, 3)), owner);
		cast.guard(helper, () -> helper.assertTrue(assembled.success(), "assemblage refusé : " + assembled.message().getString())).run();
		ShipEntity ship = assembled.ship();
		return cast.later(ship, ship::discard);
	}

	// --- Vaisseau protégé ------------------------------------------------------------------------------------------------

	/**
	 * Vaisseau protégé de A (pont, cargo du mod plein d'éclats de prismarine, tonneau vanilla plein de coquilles de nautile,
	 * réservoir d'oxygène) : B n'ouvre pas le cargo (aucun menu, « ce conteneur appartient à A ») ni le terminal de A (liste vide,
	 * ouverture refusée) ; C et O l'ouvrent ; le HUD d'un poste ne montre ni réservoirs ni munitions à B, si à C. B casse le
	 * tonneau à la main et meule le cargo : les deux disparaissent, leur contenu tombe au sol, rien dans l'inventaire de B (les
	 * composants du cargo meulé, si).
	 */
	@GameTest(environment = PROTECTION, maxTicks = 120)
	public void strangerBreaksProtectedShipButCannotSearchIt(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		BlockPos cargoPos = new BlockPos(2, 2, 3);
		BlockPos barrelPos = new BlockPos(4, 2, 3);
		helper.setBlock(cargoPos, ModBlocks.SMALL_CARGO_CONTAINER);
		helper.getBlockEntity(cargoPos, CargoContainerBlockEntity.class).setItem(0, new ItemStack(Items.PRISMARINE_SHARD, 7));
		helper.setBlock(barrelPos, Blocks.BARREL);
		((Container) helper.getBlockEntity(barrelPos, BlockEntity.class)).setItem(0, new ItemStack(Items.NAUTILUS_SHELL, 3));
		helper.setBlock(new BlockPos(1, 2, 2), ModBlocks.OXYGEN_TANK);
		Cast cast = cast(helper, new BlockPos(1, 2, 3));
		ShipEntity ship = deck(helper, cast, cast.a);
		BlockPos cargo = ShipInteractGameTests.local(helper, ship, cargoPos);
		BlockPos barrel = ShipInteractGameTests.local(helper, ship, barrelPos);
		String ownerName = cast.a.getScoreboardName();
		cast.guard(helper, () -> {
			helper.assertValueEqual(ship.owner(), cast.a.getUUID(), "propriétaire noté à l'assemblage");
			ShipInteractGameTests.attach(helper, ship, cast.b, Vec3.atBottomCenterOf(cargo.east()), -90.0F, 20.0F);
			ShipInteractGameTests.attach(helper, ship, cast.c, Vec3.atBottomCenterOf(cargo.east().north()), 90.0F, 20.0F);
			ShipInteractGameTests.attach(helper, ship, cast.op, Vec3.atBottomCenterOf(cargo.east().south()), 90.0F, 20.0F);
			ShipInteractGameTests.attach(helper, ship, cast.a, Vec3.atBottomCenterOf(barrel.east()), 90.0F, 20.0F);
		}).run();
		helper.startSequence()
			.thenExecute(cast.guard(helper, () -> {
				// Fouiller : refusé à B, permis à C (équipe) et à O (opérateur).
				ShipInteractionService.handle(cast.b, ShipInteractGameTests.action(ship, cargo, Direction.EAST, ShipInteractPayload.Action.USE));
				assertDenied(helper, cast.b, CONTAINER_DENIED, ownerName, "cargo de bord");
				ShipInteractionService.handle(cast.c, ShipInteractGameTests.action(ship, cargo, Direction.EAST, ShipInteractPayload.Action.USE));
				assertOpened(helper, cast.c, "cargo de bord, allié");
				ShipInteractionService.handle(cast.op, ShipInteractGameTests.action(ship, cargo, Direction.EAST, ShipInteractPayload.Action.USE));
				assertOpened(helper, cast.op, "cargo de bord, opérateur");
				// Terminal de grille : rien de A dans la liste de B, ouverture refusée ; C voit le cargo.
				GridContext context = ship.gridContext();
				helper.assertTrue(ConstructView.snapshot(context, null, new TargetRights(new Agent.PlayerAgent(cast.b), level)).entries().isEmpty(),
					"terminal : blocs de A listés pour B");
				helper.assertTrue(!ConstructView.snapshot(context, null, new TargetRights(new Agent.PlayerAgent(cast.c), level)).entries().isEmpty(),
					"terminal : rien pour l'allié");
				Vec3 hit = Vec3.atCenterOf(cargo).add(0.5, 0.0, 0.0);
				helper.assertTrue(!TerminalService.open(cast.b, new ToolTarget.Ship(ship.getId(), level.getGameTime(), cargo, Direction.EAST, hit)),
					"terminal de A ouvert par B");
				helper.assertTrue(!menuOpen(cast.b) && cast.b.denied(SHIP_DENIED, ownerName), "terminal : refus non annoncé à B");
				cast.b.overlays.clear();
				// HUD d'un poste : réservoirs et munitions cachés à B, montrés à C.
				PilotStatusPayload stranger = ShipSync.pilotStatus(ship, cast.b.getId());
				PilotStatusPayload ally = ShipSync.pilotStatus(ship, cast.c.getId());
				helper.assertTrue(stranger.oxygenFraction() < 0.0F && stranger.cargoFill() < 0.0F && stranger.weaponRounds() == 0
					&& stranger.powerHidden() && stranger.tools() == 0 && stranger.weapons() == 0,
					"HUD : contenu du vaisseau montré à B : " + stranger);
				helper.assertTrue(ally.oxygenFraction() >= 0.0F && !ally.powerHidden(), "HUD : réservoir d'oxygène ou énergie caché à l'allié : " + ally);
				// Casser : B casse le tonneau à la main.
				cast.b.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.DIAMOND_AXE));
				ShipInteractionService.handle(cast.b, ShipInteractGameTests.action(ship, barrel, Direction.WEST, ShipInteractPayload.Action.START_BREAK));
			}))
			.thenExecuteAfter(15, cast.last(helper, () -> {
				ShipInteractionService.handle(cast.b, ShipInteractGameTests.action(ship, barrel, Direction.WEST, ShipInteractPayload.Action.STOP_BREAK));
				helper.assertTrue(ship.getBlockState(barrel).isAir(), "tonneau de A non cassé par B : casser est permis");
				helper.assertValueEqual(cast.b.getInventory().countItem(Items.NAUTILUS_SHELL), 0, "contenu du tonneau dans l'inventaire de B");
				helper.assertValueEqual(ground(helper, Items.NAUTILUS_SHELL), 3, "contenu du tonneau au sol");
				// B meule le cargo : retiré, contenu au sol, composants à B.
				grindShip(cast.b, ship, cargo, 120);
				helper.assertTrue(ship.getBlockState(cargo).isAir(), "cargo de A non meulé par B : casser est permis");
				helper.assertValueEqual(cast.b.getInventory().countItem(Items.PRISMARINE_SHARD), 0, "la meuleuse de B a avalé le contenu du cargo");
				helper.assertValueEqual(ground(helper, Items.PRISMARINE_SHARD), 7, "contenu du cargo au sol");
				helper.assertTrue(ConstructionTests.listOf(ModBlocks.SMALL_CARGO_CONTAINER).keySet().stream()
					.anyMatch(item -> cast.b.getInventory().countItem(item) > 0), "composants du cargo meulé non rendus à B");
			}))
			.thenSucceed();
	}

	// --- Station ---------------------------------------------------------------------------------------------------------

	/**
	 * Station de A (cargo posé par A, plein d'éclats d'améthyste ; cargo public sans poseur) : B n'ouvre ni le cargo, ni son
	 * écran de réglage, ni le terminal de grille dessus ; C et O l'ouvrent ; le cargo public s'ouvre à B ; l'écran de C se ferme
	 * s'il quitte l'équipe. B ne peut pas assembler la station de A en vaisseau (il en deviendrait propriétaire), A le peut. B
	 * meule le cargo : contenu au sol.
	 */
	@GameTest(environment = PROTECTION, maxTicks = 80)
	public void strangerBreaksStationButCannotSearchIt(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		BlockPos owned = new BlockPos(2, 1, 2);
		BlockPos shared = new BlockPos(5, 1, 2);
		BlockPos armor = new BlockPos(2, 1, 6);
		BlockPos second = new BlockPos(3, 1, 6);
		Cast cast = cast(helper, new BlockPos(3, 1, 3));
		helper.setBlock(owned, ModBlocks.SMALL_CARGO_CONTAINER);
		CargoContainerBlockEntity cargo = helper.getBlockEntity(owned, CargoContainerBlockEntity.class);
		cargo.setPlacer(cast.a.getUUID(), cast.a.getScoreboardName());
		cargo.setItem(0, new ItemStack(Items.AMETHYST_SHARD, 6));
		helper.setBlock(shared, ModBlocks.SMALL_CARGO_CONTAINER);
		helper.setBlock(armor, ModBlocks.LIGHT_ARMOR_BLOCK);
		helper.setBlock(second, ModBlocks.SMALL_CARGO_CONTAINER);
		helper.getBlockEntity(second, CargoContainerBlockEntity.class).setPlacer(cast.a.getUUID(), cast.a.getScoreboardName());
		String ownerName = cast.a.getScoreboardName();
		helper.startSequence()
			.thenExecuteAfter(2, cast.last(helper, () -> {
				use(helper, cast.b, owned);
				assertDenied(helper, cast.b, CONTAINER_DENIED, ownerName, "cargo de la station");
				use(helper, cast.op, owned);
				assertOpened(helper, cast.op, "cargo de la station, opérateur");
				use(helper, cast.b, shared);
				assertOpened(helper, cast.b, "cargo public");
				// L'allié ouvre ; il quitte l'équipe : l'écran n'est plus valide.
				use(helper, cast.c, owned);
				helper.assertTrue(menuOpen(cast.c), "cargo de la station : menu non ouvert pour l'allié");
				level.getScoreboard().removePlayerFromTeam(cast.c.getScoreboardName(), cast.team);
				helper.assertTrue(!cast.c.containerMenu.stillValid(cast.c), "écran du cargo toujours valide après avoir quitté l'équipe");
				close(cast.c);
				level.getScoreboard().addPlayerToTeam(cast.c.getScoreboardName(), cast.team);
				// Écran de réglage et terminal de grille sur le cargo de A.
				GridContext context = StaticGridManager.get(level).contextAt(helper.absolutePos(owned));
				helper.assertTrue(!BlockConfigService.open(cast.b, context, helper.absolutePos(owned)), "écran de réglage de A ouvert par B");
				assertDenied(helper, cast.b, CONTAINER_DENIED, ownerName, "écran de réglage");
				Vec3 hit = Vec3.atCenterOf(helper.absolutePos(owned)).add(0.0, 0.5, 0.0);
				helper.assertTrue(!TerminalService.open(cast.b, new ToolTarget.World(helper.absolutePos(owned), Direction.UP, hit)),
					"terminal ouvert par B sur le cargo de A");
				helper.assertTrue(TerminalService.open(cast.c, new ToolTarget.World(helper.absolutePos(owned), Direction.UP, hit)),
					"terminal refusé à l'allié");
				close(cast.c);
				// Assembler la station de A : refusé à B (rien ne bouge), permis à A.
				ShipOperationResult refused = ShipAssembler.assemble(level, helper.absolutePos(armor), cast.b);
				helper.assertTrue(!refused.success(), "B a assemblé la station de A");
				helper.assertBlockPresent(ModBlocks.SMALL_CARGO_CONTAINER, second);
				ShipOperationResult assembled = ShipAssembler.assemble(level, helper.absolutePos(armor), cast.a);
				helper.assertTrue(assembled.success(), "A ne peut pas assembler sa station : " + assembled.message().getString());
				assembled.ship().discard();
				// B meule le cargo de A : retiré, contenu au sol.
				grindWorld(helper, cast.b, owned, 120);
				helper.assertTrue(helper.getBlockState(owned).isAir(), "cargo de A non meulé par B : casser est permis");
				helper.assertValueEqual(cast.b.getInventory().countItem(Items.AMETHYST_SHARD), 0, "la meuleuse de B a avalé le contenu du cargo");
				helper.assertValueEqual(ground(helper, Items.AMETHYST_SHARD), 6, "contenu du cargo au sol");
			}))
			.thenSucceed();
	}

	/**
	 * Blocs du mod sans menu, posés par A : B n'ouvre pas la porte coulissante, ne bascule ni le moteur à hydrogène ni la bouche
	 * d'aération, ne lit ni la bouche ni le panneau solaire (refus annoncé) ; C le peut.
	 */
	@GameTest(environment = PROTECTION, maxTicks = 40)
	public void menulessBlocksNeedRights(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		BlockPos door = new BlockPos(1, 1, 1);
		BlockPos engine = new BlockPos(3, 1, 1);
		BlockPos vent = new BlockPos(5, 1, 1);
		BlockPos solar = new BlockPos(1, 1, 4);
		Cast cast = cast(helper, new BlockPos(3, 1, 4));
		helper.setBlock(door, ModBlocks.SLIDING_DOOR);
		helper.setBlock(engine, ModBlocks.HYDROGEN_ENGINE);
		helper.setBlock(vent, ModBlocks.AIR_VENT);
		helper.setBlock(solar, ModBlocks.SOLAR_PANEL);
		for (BlockPos pos : List.of(door, engine, vent, solar)) {
			helper.getBlockEntity(pos, SEBlockEntity.class).setPlacer(cast.a.getUUID(), cast.a.getScoreboardName());
		}
		String ownerName = cast.a.getScoreboardName();
		helper.startSequence()
			.thenExecuteAfter(2, cast.last(helper, () -> {
				boolean doorOpen = level.getBlockState(helper.absolutePos(door)).getValue(SlidingDoorBlock.OPEN);
				use(helper, cast.b, door);
				helper.assertValueEqual(level.getBlockState(helper.absolutePos(door)).getValue(SlidingDoorBlock.OPEN), doorOpen, "porte de A ouverte par B");
				helper.assertTrue(cast.b.denied(BLOCK_DENIED, ownerName), "porte : refus non annoncé (" + cast.b.overlays + ")");
				use(helper, cast.c, door);
				helper.assertValueEqual(level.getBlockState(helper.absolutePos(door)).getValue(SlidingDoorBlock.OPEN), !doorOpen, "porte refusée à l'allié");
				SEBlockEntity engineEntity = helper.getBlockEntity(engine, SEBlockEntity.class);
				boolean enabled = engineEntity.isEnabled();
				use(helper, cast.b, engine);
				helper.assertValueEqual(engineEntity.isEnabled(), enabled, "moteur de A basculé par B");
				use(helper, cast.c, engine);
				helper.assertValueEqual(engineEntity.isEnabled(), !enabled, "moteur refusé à l'allié");
				boolean depressurize = level.getBlockState(helper.absolutePos(vent)).getValue(AirVentBlock.DEPRESSURIZE);
				cast.b.setShiftKeyDown(true);
				use(helper, cast.b, vent);
				cast.b.setShiftKeyDown(false);
				helper.assertValueEqual(level.getBlockState(helper.absolutePos(vent)).getValue(AirVentBlock.DEPRESSURIZE), depressurize,
					"bouche de A basculée par B");
				cast.c.setShiftKeyDown(true);
				use(helper, cast.c, vent);
				cast.c.setShiftKeyDown(false);
				helper.assertValueEqual(level.getBlockState(helper.absolutePos(vent)).getValue(AirVentBlock.DEPRESSURIZE), !depressurize,
					"bouche refusée à l'allié");
				cast.b.overlays.clear();
				use(helper, cast.b, solar);
				helper.assertTrue(cast.b.denied(BLOCK_DENIED, ownerName) && !cast.b.shown("message.spacecraft.solar_panel"),
					"panneau solaire de A lu par B : " + cast.b.overlays);
				use(helper, cast.c, solar);
				helper.assertTrue(cast.c.shown("message.spacecraft.solar_panel"), "panneau solaire illisible pour l'allié : " + cast.c.overlays);
			}))
			.thenSucceed();
	}

	// --- Conteneurs vanilla ----------------------------------------------------------------------------------------------

	/**
	 * Conteneurs vanilla posés par A (vrai {@code BlockItem#place} : poseur mémorisé) : coffre, tonneau, four, boîte de shulker.
	 * B n'en ouvre aucun (ni menu, ni couvercle, refus annoncé), en survie comme en spectateur ; C ouvre le coffre, O le tonneau ;
	 * l'écran de C n'est plus valide s'il quitte l'équipe ; un coffre posé sans joueur (généré) est public. B pose un coffre contre
	 * celui de A : il reste simple, A garde l'accès au sien et B au sien. Copie avec données (créatif) : B n'obtient pas le
	 * contenu, l'allié si. Golems : coffre de A fermé. B casse le coffre de A à la main : contenu au sol.
	 */
	@GameTest(environment = PROTECTION, maxTicks = 60)
	public void vanillaContainersRememberTheirPlacer(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		BlockPos chest = new BlockPos(1, 2, 1);
		BlockPos neighbour = new BlockPos(2, 2, 1);
		BlockPos barrel = new BlockPos(4, 2, 1);
		BlockPos furnace = new BlockPos(6, 2, 1);
		BlockPos shulker = new BlockPos(1, 2, 3);
		BlockPos generated = new BlockPos(6, 2, 3);
		for (BlockPos pos : List.of(chest, neighbour, barrel, furnace, shulker, generated)) {
			helper.setBlock(pos.below(), Blocks.STONE);
		}
		Cast cast = cast(helper, new BlockPos(3, 1, 5));
		Probe creativeStranger = extra(helper, cast, GameType.CREATIVE, new BlockPos(3, 1, 4), "pick");
		Probe creativeAlly = extra(helper, cast, GameType.CREATIVE, new BlockPos(3, 1, 4), "pickally");
		Probe spectator = extra(helper, cast, GameType.SPECTATOR, new BlockPos(3, 1, 4), "spectator");
		level.getScoreboard().addPlayerToTeam(creativeAlly.getScoreboardName(), cast.team);
		place(helper, cast.a, Items.CHEST, chest.below());
		place(helper, cast.a, Items.BARREL, barrel.below());
		place(helper, cast.a, Items.FURNACE, furnace.below());
		place(helper, cast.a, Items.SHULKER_BOX, shulker.below());
		helper.setBlock(generated, Blocks.CHEST);
		String ownerName = cast.a.getScoreboardName();
		helper.startSequence()
			.thenExecute(cast.guard(helper, () -> {
				for (BlockPos pos : List.of(chest, barrel, furnace, shulker)) {
					BlockOwner owner = ContainerOwnership.owner(helper.getBlockEntity(pos, BlockEntity.class));
					helper.assertTrue(owner != null && owner.id().equals(cast.a.getUUID()), "poseur non mémorisé en " + pos + " : " + owner);
				}
				helper.assertTrue(ContainerOwnership.owner(helper.getBlockEntity(generated, BlockEntity.class)) == null, "coffre généré possédé");
				((Container) helper.getBlockEntity(chest, BlockEntity.class)).setItem(0, new ItemStack(Items.HEART_OF_THE_SEA, 2));
				((Container) helper.getBlockEntity(barrel, BlockEntity.class)).setItem(0, new ItemStack(Items.HEART_OF_THE_SEA, 1));
				// B : rien ne s'ouvre, le couvercle du coffre reste fermé ; de même en spectateur.
				for (BlockPos pos : List.of(chest, barrel, furnace, shulker)) {
					helper.assertTrue(use(helper, cast.b, pos) == InteractionResult.FAIL, "utilisation permise à B en " + pos);
					assertDenied(helper, cast.b, CONTAINER_DENIED, ownerName,
						"conteneur vanilla " + level.getBlockState(helper.absolutePos(pos)).getBlock().getName().getString());
				}
				helper.assertValueEqual(ChestBlockEntity.getOpenCount(level, helper.absolutePos(chest)), 0, "couvercle du coffre ouvert pour B");
				helper.assertTrue(use(helper, spectator, chest) == InteractionResult.FAIL, "coffre de A ouvert par un spectateur");
				assertDenied(helper, spectator, CONTAINER_DENIED, ownerName, "spectateur");
				// C (équipe) et O (opérateur) ouvrent ; le coffre généré est public.
				use(helper, cast.c, chest);
				assertOpened(helper, cast.c, "coffre de A, allié");
				use(helper, cast.op, barrel);
				assertOpened(helper, cast.op, "tonneau de A, opérateur");
				use(helper, cast.b, generated);
				assertOpened(helper, cast.b, "coffre généré");
				// Écran vanilla : l'allié qui quitte l'équipe le perd.
				use(helper, cast.c, barrel);
				helper.assertTrue(menuOpen(cast.c), "tonneau de A : menu non ouvert pour l'allié");
				level.getScoreboard().removePlayerFromTeam(cast.c.getScoreboardName(), cast.team);
				helper.assertTrue(!cast.c.containerMenu.stillValid(cast.c), "écran du tonneau toujours valide après avoir quitté l'équipe");
				close(cast.c);
				level.getScoreboard().addPlayerToTeam(cast.c.getScoreboardName(), cast.team);
				// Golems de cuivre : le coffre de A leur est fermé, pas le coffre public.
				helper.assertTrue(ContainerOwnership.lockedForMobs(helper.getBlockEntity(chest, BlockEntity.class)), "coffre de A ouvert aux golems");
				helper.assertTrue(!ContainerOwnership.lockedForMobs(helper.getBlockEntity(generated, BlockEntity.class)), "coffre public fermé aux golems");
				// Copie avec données : le stranger créatif n'emporte pas le contenu, l'allié créatif si.
				creativeStranger.connection.handlePickItemFromBlock(new ServerboundPickItemFromBlockPacket(helper.absolutePos(barrel), true));
				ItemContainerContents copied = creativeStranger.getMainHandItem().get(DataComponents.CONTAINER);
				helper.assertTrue(creativeStranger.getMainHandItem().is(Items.BARREL), "copie : pas de tonneau en main");
				helper.assertTrue(copied == null || copied.nonEmptyItemCopyStream().findAny().isEmpty(), "copie : contenu du tonneau de A emporté par B");
				creativeAlly.connection.handlePickItemFromBlock(new ServerboundPickItemFromBlockPacket(helper.absolutePos(barrel), true));
				ItemContainerContents allyCopy = creativeAlly.getMainHandItem().get(DataComponents.CONTAINER);
				helper.assertTrue(allyCopy != null && allyCopy.nonEmptyItemCopyStream().findAny().isPresent(), "copie : contenu refusé à l'allié");
				// B pose un coffre contre celui de A : pas de double coffre, chacun garde le sien.
				place(helper, cast.b, Items.CHEST, neighbour.below());
				helper.assertValueEqual(level.getBlockState(helper.absolutePos(neighbour)).getValue(ChestBlock.TYPE), ChestType.SINGLE,
					"coffre de B réuni à celui de A");
				helper.assertValueEqual(level.getBlockState(helper.absolutePos(chest)).getValue(ChestBlock.TYPE), ChestType.SINGLE,
					"coffre de A réuni à celui de B");
				BlockOwner half = ContainerOwnership.owner(helper.getBlockEntity(neighbour, BlockEntity.class));
				helper.assertTrue(half != null && half.id().equals(cast.b.getUUID()), "coffre de B sans poseur");
				use(helper, cast.a, chest);
				assertOpened(helper, cast.a, "coffre de A, propriétaire, à côté de celui de B");
				use(helper, cast.b, neighbour);
				assertOpened(helper, cast.b, "coffre de B, propriétaire");
				// B casse le coffre de A à la main : son contenu tombe au sol (vanilla).
				helper.assertTrue(cast.b.gameMode.destroyBlock(helper.absolutePos(chest)), "casse du coffre de A refusée à B");
			}))
			.thenExecuteAfter(1, cast.last(helper, () -> {
				helper.assertTrue(helper.getBlockState(chest).isAir(), "coffre de A toujours là");
				helper.assertValueEqual(ground(helper, Items.HEART_OF_THE_SEA), 2, "contenu du coffre de A au sol");
			}))
			.thenSucceed();
	}

	/**
	 * Doubles coffres mêlés d'avant la règle (posés directement) : moitiés de A et de B — règle la plus stricte : refusé à A comme
	 * à B, ouvert à l'opérateur ; l'entonnoir de A sous sa propre moitié n'aspire rien. Moitié publique contre moitié de A :
	 * fermé aux golems par l'une comme par l'autre moitié.
	 */
	@GameTest(environment = PROTECTION, maxTicks = 60)
	public void legacyMixedDoubleChestFollowsStrictest(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		Cast cast = cast(helper, new BlockPos(3, 1, 6));
		BlockOwner a = BlockOwner.of(cast.a);
		BlockOwner b = BlockOwner.of(cast.b);
		BlockPos left = new BlockPos(1, 2, 1);
		BlockPos right = new BlockPos(2, 2, 1);
		BlockPos publicLeft = new BlockPos(4, 2, 4);
		BlockPos ownedRight = new BlockPos(5, 2, 4);
		owned(helper, new BlockPos(1, 1, 1), Blocks.HOPPER.defaultBlockState(), a);
		doubleChest(helper, left, right, a, b);
		((Container) helper.getBlockEntity(left, BlockEntity.class)).setItem(0, new ItemStack(Items.GOLD_NUGGET, 5));
		((Container) helper.getBlockEntity(right, BlockEntity.class)).setItem(0, new ItemStack(Items.GOLD_NUGGET, 5));
		doubleChest(helper, publicLeft, ownedRight, null, a);
		helper.startSequence()
			.thenExecute(cast.guard(helper, () -> {
				helper.assertTrue(level.getBlockState(helper.absolutePos(left)).getValue(ChestBlock.TYPE) != ChestType.SINGLE, "double coffre défait");
				helper.assertTrue(use(helper, cast.a, left) == InteractionResult.FAIL, "double coffre mêlé ouvert par A");
				assertDenied(helper, cast.a, CONTAINER_DENIED, cast.b.getScoreboardName(), "double coffre mêlé, A");
				helper.assertTrue(use(helper, cast.b, right) == InteractionResult.FAIL, "double coffre mêlé ouvert par B");
				assertDenied(helper, cast.b, CONTAINER_DENIED, cast.a.getScoreboardName(), "double coffre mêlé, B");
				use(helper, cast.op, left);
				assertOpened(helper, cast.op, "double coffre mêlé, opérateur");
				helper.assertTrue(ContainerOwnership.lockedForMobs(helper.getBlockEntity(publicLeft, BlockEntity.class)),
					"moitié publique d'un double coffre possédé ouverte aux golems");
				helper.assertTrue(ContainerOwnership.lockedForMobs(helper.getBlockEntity(ownedRight, BlockEntity.class)), "moitié possédée ouverte aux golems");
			}))
			.thenExecuteAfter(40, cast.last(helper, () -> {
				helper.assertValueEqual(TopologyTests.count(container(helper, left), Items.GOLD_NUGGET)
					+ TopologyTests.count(container(helper, right), Items.GOLD_NUGGET), 10, "l'entonnoir de A a aspiré le double coffre mêlé");
			}))
			.thenSucceed();
	}

	/** Double coffre posé directement (face nord : moitié gauche à l'ouest), poseurs donnés (null : public). */
	private static void doubleChest(GameTestHelper helper, BlockPos left, BlockPos right, BlockOwner leftOwner, BlockOwner rightOwner) {
		BlockState chest = Blocks.CHEST.defaultBlockState().setValue(ChestBlock.FACING, Direction.NORTH);
		owned(helper, left, chest.setValue(ChestBlock.TYPE, ChestType.LEFT), leftOwner);
		owned(helper, right, chest.setValue(ChestBlock.TYPE, ChestType.RIGHT), rightOwner);
	}

	/**
	 * Entonnoirs : celui de B sous le coffre de A n'aspire rien, ni un entonnoir public (posé avant la règle) ; celui de A sous
	 * un autre coffre de A, si. Wagonnet-entonnoir posé par B (vrai {@code createMinecart} : poseur mémorisé) ou par un
	 * distributeur (public) sous un coffre de A : rien ; celui de A : si. Un entonnoir de A qui verse vers le coffre ou le
	 * wagonnet-entonnoir de B ne leur donne rien.
	 */
	@GameTest(environment = PROTECTION, maxTicks = 80)
	public void hoppersOnlyPullForAllies(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		Cast cast = cast(helper, new BlockPos(3, 1, 7));
		BlockOwner a = BlockOwner.of(cast.a);
		BlockOwner b = BlockOwner.of(cast.b);
		BlockPos strangerChest = new BlockPos(1, 2, 1);
		BlockPos ownChest = new BlockPos(3, 2, 1);
		BlockPos publicChest = new BlockPos(5, 2, 1);
		BlockPos strangerCartChest = new BlockPos(1, 2, 4);
		BlockPos ownCartChest = new BlockPos(3, 2, 4);
		BlockPos dispensedCartChest = new BlockPos(7, 2, 1);
		BlockPos ejecting = new BlockPos(5, 2, 4);
		BlockPos targetChest = new BlockPos(6, 2, 4);
		BlockPos ejectingToCart = new BlockPos(5, 3, 6);
		// Entonnoirs (posés vers le bas, au-dessus du vide) et coffres de A au-dessus ; un entonnoir public.
		owned(helper, new BlockPos(1, 1, 1), Blocks.HOPPER.defaultBlockState(), b);
		owned(helper, new BlockPos(3, 1, 1), Blocks.HOPPER.defaultBlockState(), a);
		owned(helper, new BlockPos(5, 1, 1), Blocks.HOPPER.defaultBlockState(), null);
		for (BlockPos pos : List.of(strangerChest, ownChest, publicChest, strangerCartChest, ownCartChest, dispensedCartChest)) {
			owned(helper, pos, Blocks.CHEST.defaultBlockState(), a);
			((Container) helper.getBlockEntity(pos, BlockEntity.class)).setItem(0, new ItemStack(Items.GOLD_NUGGET, 5));
		}
		// Rails et wagonnets-entonnoirs sous trois coffres : de B, de A, d'un distributeur.
		List<AbstractMinecart> carts = new ArrayList<>();
		for (BlockPos chest : List.of(strangerCartChest, ownCartChest, dispensedCartChest)) {
			ServerPlayer placer = chest.equals(strangerCartChest) ? cast.b : chest.equals(ownCartChest) ? cast.a : null;
			carts.add(cart(helper, cast, chest.below(), placer));
		}
		// Entonnoir de A vers l'est, plein, devant le coffre de B ; un autre au-dessus du rail d'un wagonnet-entonnoir de B.
		owned(helper, ejecting, Blocks.HOPPER.defaultBlockState().setValue(HopperBlock.FACING, Direction.EAST), a);
		((Container) helper.getBlockEntity(ejecting, BlockEntity.class)).setItem(0, new ItemStack(Items.GOLD_NUGGET, 4));
		owned(helper, targetChest, Blocks.CHEST.defaultBlockState(), b);
		MinecartHopper strangerCart = cart(helper, cast, ejectingToCart.below(), cast.b);
		owned(helper, ejectingToCart, Blocks.HOPPER.defaultBlockState(), a);
		((Container) helper.getBlockEntity(ejectingToCart, BlockEntity.class)).setItem(0, new ItemStack(Items.GOLD_NUGGET, 4));
		helper.startSequence()
			.thenExecuteAfter(40, cast.last(helper, () -> {
				helper.assertTrue(carts.get(0).getAttached(ModAttachments.ENTITY_OWNER) != null && carts.get(1).getAttached(ModAttachments.ENTITY_OWNER) != null,
					"wagonnets posés par un joueur sans poseur");
				helper.assertTrue(carts.get(2).getAttached(ModAttachments.ENTITY_OWNER) == null, "wagonnet de distributeur possédé");
				helper.assertValueEqual(TopologyTests.count(container(helper, strangerChest), Items.GOLD_NUGGET), 5, "l'entonnoir de B a aspiré le coffre de A");
				helper.assertTrue(TopologyTests.count(container(helper, ownChest), Items.GOLD_NUGGET) < 5, "l'entonnoir de A n'aspire pas son coffre");
				helper.assertValueEqual(TopologyTests.count(container(helper, publicChest), Items.GOLD_NUGGET), 5,
					"l'entonnoir public a aspiré le coffre de A");
				helper.assertValueEqual(TopologyTests.count(container(helper, strangerCartChest), Items.GOLD_NUGGET), 5,
					"le wagonnet-entonnoir de B a aspiré le coffre de A");
				helper.assertTrue(TopologyTests.count(container(helper, ownCartChest), Items.GOLD_NUGGET) < 5, "le wagonnet-entonnoir de A n'aspire rien");
				helper.assertValueEqual(TopologyTests.count(container(helper, dispensedCartChest), Items.GOLD_NUGGET), 5,
					"le wagonnet-entonnoir d'un distributeur a aspiré le coffre de A");
				helper.assertValueEqual(TopologyTests.count(container(helper, targetChest), Items.GOLD_NUGGET), 0, "l'entonnoir de A a versé chez B");
				helper.assertValueEqual(TopologyTests.count(container(helper, ejecting), Items.GOLD_NUGGET), 4, "l'entonnoir de A s'est vidé");
				helper.assertValueEqual(TopologyTests.count(strangerCart, Items.GOLD_NUGGET), 0, "l'entonnoir de A a versé dans le wagonnet de B");
				helper.assertValueEqual(TopologyTests.count(container(helper, ejectingToCart), Items.GOLD_NUGGET), 4,
					"l'entonnoir de A s'est vidé dans le wagonnet de B");
			}))
			.thenSucceed();
	}

	/**
	 * Bloc à empreinte possédé : petit réacteur 2 × 2 × 2 de A ({@code NORTH_UP}, case principale (0, 0, 0)). Toute case renvoie
	 * l'inventaire de la case principale ({@code WorldlyContainerHolder}), mais une case secondaire n'a pas de block entity :
	 * le contrôle porte sur le propriétaire du réacteur ({@code ContainerOwnership#content}). L'entonnoir de B au-dessus de la
	 * case (1, 1, 1) n'y verse rien ; ceux de C (allié, flanc ouest de (0, 1, 1)) et de A (au-dessus de (0, 1, 0)), si. B en
	 * spectateur n'ouvre pas le menu du réacteur par la case (1, 1, 0).
	 */
	@GameTest(environment = PROTECTION, maxTicks = 80)
	public void hoppersAgainstASecondaryCellFollowTheOwner(GameTestHelper helper) {
		Cast cast = cast(helper, new BlockPos(3, 1, 6));
		Probe spectator = extra(helper, cast, GameType.SPECTATOR, new BlockPos(3, 1, 5), "spectator");
		Block reactorBlock = ModBlocks.SMALL_REACTOR;
		ShapeOrientation orientation = ShapeOrientation.NORTH_UP;
		BlockPos main = new BlockPos(2, 2, 2);
		Footprints.place(helper, reactorBlock, main, orientation);
		ReactorBlockEntity reactor = helper.getBlockEntity(main, ReactorBlockEntity.class);
		reactor.setPlacer(cast.a.getUUID(), cast.a.getScoreboardName());
		BlockPos strangerHopper = Footprints.outside(reactorBlock, main, orientation, 1, 1, 1, Direction.UP);
		BlockPos allyHopper = Footprints.outside(reactorBlock, main, orientation, 0, 1, 1, Direction.WEST);
		BlockPos ownerHopper = Footprints.outside(reactorBlock, main, orientation, 0, 1, 0, Direction.UP);
		BlockPos spectated = Footprints.cell(reactorBlock, main, orientation, 1, 1, 0);
		cast.guard(helper, () -> {
			for (BlockPos cell : List.of(strangerHopper.below(), allyHopper.east(), ownerHopper.below(), spectated)) {
				helper.assertTrue(!cell.equals(main) && helper.getBlockState(cell).is(reactorBlock), "pas une case secondaire du réacteur : " + cell);
				helper.assertTrue(!helper.getBlockState(cell).hasBlockEntity() || helper.getLevel().getBlockEntity(helper.absolutePos(cell)) == null,
					"block entity sur une case secondaire : " + cell);
			}
		}).run();
		owned(helper, strangerHopper, Blocks.HOPPER.defaultBlockState(), BlockOwner.of(cast.b));
		owned(helper, allyHopper, Blocks.HOPPER.defaultBlockState().setValue(HopperBlock.FACING, Direction.EAST), BlockOwner.of(cast.c));
		owned(helper, ownerHopper, Blocks.HOPPER.defaultBlockState(), BlockOwner.of(cast.a));
		for (BlockPos hopper : List.of(strangerHopper, allyHopper, ownerHopper)) {
			container(helper, hopper).setItem(0, SmallReactorGameTests.uranium(2));
		}
		Item uranium = SmallReactorGameTests.uranium(1).getItem();
		String ownerName = cast.a.getScoreboardName();
		helper.startSequence()
			.thenExecute(cast.guard(helper, () -> {
				helper.assertTrue(use(helper, spectator, spectated) == InteractionResult.FAIL, "réacteur de A ouvert par un spectateur, case secondaire");
				assertDenied(helper, spectator, CONTAINER_DENIED, ownerName, "spectateur, case secondaire du réacteur");
			}))
			.thenExecuteAfter(40, cast.last(helper, () -> {
				helper.assertValueEqual(TopologyTests.count(container(helper, strangerHopper), uranium), 2,
					"l'entonnoir de B a versé dans le réacteur de A par une case secondaire");
				helper.assertValueEqual(TopologyTests.count(container(helper, allyHopper), uranium), 0, "l'entonnoir de l'allié C ne s'est pas vidé");
				helper.assertValueEqual(TopologyTests.count(container(helper, ownerHopper), uranium), 0, "l'entonnoir de A ne s'est pas vidé");
				helper.assertValueEqual(reactor.ingots(), 4, "uranium reçu par le réacteur : ceux de C et de A seulement");
			}))
			.thenSucceed();
	}

	/** Rail (sur de la pierre) et wagonnet-entonnoir posé par {@code placer} (null : distributeur), retiré à la fin. */
	private static MinecartHopper cart(GameTestHelper helper, Cast cast, BlockPos rail, ServerPlayer placer) {
		helper.setBlock(rail.below(), Blocks.STONE);
		helper.setBlock(rail, Blocks.RAIL);
		Vec3 at = Vec3.atBottomCenterOf(helper.absolutePos(rail)).add(0.0, 0.0625, 0.0);
		MinecartHopper cart = AbstractMinecart.createMinecart(helper.getLevel(), at.x, at.y, at.z, EntityTypes.HOPPER_MINECART,
			placer == null ? EntitySpawnReason.DISPENSER : EntitySpawnReason.SPAWN_ITEM_USE, new ItemStack(Items.HOPPER_MINECART), placer);
		cast.guard(helper, () -> helper.assertTrue(cart != null && helper.getLevel().addFreshEntity(cart), "wagonnet-entonnoir non posé")).run();
		return cast.later(cart, cart::discard);
	}

	private static void owned(GameTestHelper helper, BlockPos pos, BlockState state, BlockOwner owner) {
		helper.setBlock(pos, state);
		ContainerOwnership.setOwner(helper.getBlockEntity(pos, BlockEntity.class), owner);
	}

	private static Container container(GameTestHelper helper, BlockPos pos) {
		return (Container) helper.getBlockEntity(pos, BlockEntity.class);
	}

	// --- Convoyeurs et connecteurs ----------------------------------------------------------------------------------------

	/**
	 * Grille du monde mêlée (trois cargos collés : A, B, C) : B ne tire rien du cargo de A, C (allié) si ; ce que pousse A va chez
	 * C, jamais chez B. Connecteur de la station de A verrouillé avec le vaisseau de B : les réseaux ne sont pas partagés (le
	 * cargo de la station n'est pas dans le réseau du vaisseau) ; le vaisseau passé à C, ils le sont ; connecteur public, de
	 * nouveau avec B : partagés (le filtre par extrémité garde les cargos possédés).
	 */
	@GameTest(environment = PROTECTION, maxTicks = 120)
	public void conveyorsAndConnectorsShareOnlyBetweenAllies(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		Cast cast = cast(helper, new BlockPos(6, 1, 6));
		BlockPos cargoA = new BlockPos(1, 1, 6);
		BlockPos cargoB = new BlockPos(2, 1, 6);
		BlockPos cargoC = new BlockPos(3, 1, 6);
		CargoContainerBlockEntity a = cargo(helper, cargoA, cast.a);
		CargoContainerBlockEntity b = cargo(helper, cargoB, cast.b);
		CargoContainerBlockEntity c = cargo(helper, cargoC, cast.c);
		a.setItem(0, new ItemStack(Items.QUARTZ, 10));
		// Station de A : cargo et connecteur posés par A ; vaisseau de B en face (connecteur, cargo).
		BlockPos stationCargo = new BlockPos(1, 2, 3);
		BlockPos stationConnector = new BlockPos(2, 2, 3);
		cargo(helper, stationCargo, cast.a);
		helper.setBlock(stationConnector, DockingTests.connector(Direction.EAST));
		ConnectorBlockEntity connector = helper.getBlockEntity(stationConnector, ConnectorBlockEntity.class);
		connector.setPlacer(cast.a.getUUID(), cast.a.getScoreboardName());
		ShipBlockStorage storage = DockingTests.blocks(BlockPos.ZERO, DockingTests.connector(Direction.WEST));
		storage.setBlockState(new BlockPos(1, 0, 0), ModBlocks.SMALL_CARGO_CONTAINER.defaultBlockState());
		ShipEntity ship = DockingTests.spawn(helper, storage, new BlockPos(3, 2, 3));
		cast.later(ship, ship::discard);
		ship.setOwner(cast.b.getUUID(), cast.b.getScoreboardName());
		helper.startSequence()
			.thenExecuteAfter(2, cast.guard(helper, () -> {
				ConveyorNetwork network = StaticGridManager.get(level).contextAt(helper.absolutePos(cargoA)).grid().conveyorNetwork(helper.absolutePos(cargoA));
				helper.assertTrue(network != null && network.endpoints().containsAll(List.of(a, b, c)), "les trois cargos ne sont pas reliés");
				helper.assertValueEqual(network.pull(stack -> true, 64, b, b, 0, b.getContainerSize()), 0, "B a tiré du cargo de A");
				helper.assertValueEqual(network.pull(stack -> true, 4, c, c, 0, c.getContainerSize()), 4, "l'allié C n'a rien tiré du cargo de A");
				ItemStack rest = network.push(new ItemStack(Items.FLINT, 3), a);
				helper.assertTrue(rest.isEmpty(), "poussée de A sans place");
				helper.assertValueEqual(TopologyTests.count(b, Items.FLINT), 0, "A a poussé chez B");
				helper.assertValueEqual(TopologyTests.count(c, Items.FLINT), 3, "A n'a pas poussé chez l'allié C");
				// Verrouillage du vaisseau de B sur le connecteur de A.
				DockingService docking = DockingTests.docking(helper);
				ship.setPose(new Vector3d(ship.getTransform().position()).add(0.25, 0.0, -0.1), ship.getTransform().rotation());
				helper.assertTrue(docking.isReady(ship, DockingTests.CONNECTOR_B) && docking.isReady(null, helper.absolutePos(stationConnector)),
					"connecteurs prêts");
				helper.assertValueEqual(docking.lockForTests(null, helper.absolutePos(stationConnector), ship, DockingTests.CONNECTOR_B),
					DockingService.LockResult.LOCKED, "verrouillage");
			}))
			.thenExecuteAfter(5, cast.guard(helper, () -> {
				helper.assertTrue(DockingTests.linked(ship, DockingTests.CONNECTOR_B, DockLink.Kind.CONNECTOR), "vaisseau non verrouillé");
				helper.assertTrue(!shipNetworkReaches(helper, ship, stationCargo), "réseaux partagés entre A et B");
				ship.setOwner(cast.c.getUUID(), cast.c.getScoreboardName());
			}))
			.thenExecuteAfter(5, cast.guard(helper, () -> {
				helper.assertTrue(shipNetworkReaches(helper, ship, stationCargo), "réseaux non partagés entre alliés");
				ship.setOwner(cast.b.getUUID(), cast.b.getScoreboardName());
				connector.setPlacer(null);
			}))
			.thenExecuteAfter(5, cast.last(helper, () ->
				helper.assertTrue(shipNetworkReaches(helper, ship, stationCargo), "connecteur public : réseaux non partagés")))
			.thenSucceed();
	}

	private static CargoContainerBlockEntity cargo(GameTestHelper helper, BlockPos pos, ServerPlayer placer) {
		helper.setBlock(pos, ModBlocks.SMALL_CARGO_CONTAINER);
		CargoContainerBlockEntity cargo = helper.getBlockEntity(pos, CargoContainerBlockEntity.class);
		cargo.setPlacer(placer.getUUID(), placer.getScoreboardName());
		return cargo;
	}

	/** Le réseau de convoyeurs vu du cargo du vaisseau contient-il le cargo de la station ? */
	private static boolean shipNetworkReaches(GameTestHelper helper, ShipEntity ship, BlockPos stationCargo) {
		CargoContainerBlockEntity shipCargo = TopologyTests.hosted(helper, ship, new BlockPos(1, 0, 0), CargoContainerBlockEntity.class);
		ConveyorNetwork network = ship.gridContext().grid().conveyorNetwork(new BlockPos(1, 0, 0));
		return network != null && network.endpoints().contains(shipCargo)
			&& network.endpoints().contains(helper.getBlockEntity(stationCargo, CargoContainerBlockEntity.class));
	}

	// --- Armes et explosions ----------------------------------------------------------------------------------------------

	/**
	 * Armes : le vaisseau protégé de A et son armure de station sont des cibles permises pour B ; pas pour C (allié, sans tir ami).
	 * Une explosion de missile de C épargne le vaisseau de A, celle de B l'abîme ; une TNT allumée par B abîme un autre vaisseau
	 * protégé de A (avant : épargné).
	 */
	@GameTest(environment = PROTECTION, maxTicks = 60)
	public void weaponsAndExplosionsDamageStrangersOnly(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		Cast cast = cast(helper, new BlockPos(0, 1, 7));
		WeaponBlockEntity gunB = gun(helper, new BlockPos(0, 1, 0), cast.b);
		WeaponBlockEntity gunC = gun(helper, new BlockPos(7, 1, 0), cast.c);
		BlockPos station = new BlockPos(7, 1, 7);
		helper.setBlock(station, ModBlocks.LIGHT_ARMOR_BLOCK);
		ShipEntity ship = armorShip(helper, cast, new BlockPos(4, 4, 4), cast.a);
		helper.startSequence()
			.thenExecuteAfter(2, cast.guard(helper, () -> {
				Shooter b = Shooter.of(gunB.gridContext(), gunB, null);
				Shooter c = Shooter.of(gunC.gridContext(), gunC, null);
				helper.assertTrue(WeaponRules.mayDamageShipBlock(level, b, ship, BlockPos.ZERO), "B ne peut pas abîmer le vaisseau protégé de A");
				helper.assertTrue(!WeaponRules.mayDamageShip(level, c, ship), "l'allié C abîme le vaisseau de A sans tir ami");
				helper.assertTrue(WeaponRules.mayDamageWorldBlock(level, b, helper.absolutePos(station),
					StaticGridManager.get(level).gridAt(helper.absolutePos(station))), "B ne peut pas abîmer la station de A");
				Vec3 center = ship.getTransform().toWorld(Vec3.atCenterOf(BlockPos.ZERO)).add(0.0, 1.0, 0.0);
				WeaponExplosions.explode(level, null, center, BlockDefinitions.MISSILE, c);
				helper.assertTrue(intact(ship), "explosion de l'allié C : vaisseau de A abîmé");
				WeaponExplosions.explode(level, null, center, BlockDefinitions.MISSILE, b);
				helper.assertTrue(!intact(ship), "explosion de B : vaisseau protégé de A intact");
			}))
			.thenExecuteAfter(1, cast.last(helper, () -> {
				ShipEntity second = armorShip(helper, cast, new BlockPos(4, 4, 4), cast.a);
				Vec3 center = second.getTransform().toWorld(Vec3.atCenterOf(BlockPos.ZERO)).add(0.0, 1.0, 0.0);
				level.explode(cast.b, center.x, center.y, center.z, 2.0F, Level.ExplosionInteraction.TNT);
				helper.assertTrue(!intact(second), "TNT de B : vaisseau protégé de A intact");
			}))
			.thenSucceed();
	}

	private static WeaponBlockEntity gun(GameTestHelper helper, BlockPos pos, ServerPlayer placer) {
		helper.setBlock(pos, ModBlocks.GATLING_GUN);
		WeaponBlockEntity gun = helper.getBlockEntity(pos, WeaponBlockEntity.class);
		gun.setPlacer(placer.getUUID(), placer.getScoreboardName());
		return gun;
	}

	/** Vaisseau d'une seule armure légère complète, propriété de {@code owner}, retiré à la fin du scénario. */
	private static ShipEntity armorShip(GameTestHelper helper, Cast cast, BlockPos origin, ServerPlayer owner) {
		ShipBlockStorage storage = new ShipBlockStorage();
		storage.setBlockState(BlockPos.ZERO, TopologyTests.armor());
		ShipEntity ship = TopologyTests.spawn(helper, storage, origin);
		ship.setOwner(owner.getUUID(), owner.getScoreboardName());
		return cast.later(ship, ship::discard);
	}

	/** L'armure du vaisseau est-elle là, complète et sans dégâts ? */
	private static boolean intact(ShipEntity ship) {
		BlockState state = ship.getBlockState(BlockPos.ZERO);
		return !ship.isRemoved() && state.is(ModBlocks.LIGHT_ARMOR_BLOCK) && BuildStage.isComplete(state) && ship.getConstructionState(BlockPos.ZERO) == null;
	}

	// --- Protections du monde ---------------------------------------------------------------------------------------------

	/**
	 * Les protections du monde restent prioritaires : B en mode aventure ne meule ni ne casse rien sur le vaisseau de A ; un mod de
	 * protection qui refuse la position monde d'un bloc l'épargne ; ailleurs, B le meule.
	 */
	@GameTest(environment = PROTECTION, maxTicks = 60)
	public void worldProtectionsStillWin(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		BlockPos barrelPos = new BlockPos(4, 2, 3);
		helper.setBlock(barrelPos, Blocks.BARREL);
		Cast cast = cast(helper, new BlockPos(1, 2, 3));
		Probe adventurer = extra(helper, cast, GameType.ADVENTURE, new BlockPos(1, 2, 3), "adventurer");
		ShipEntity ship = deck(helper, cast, cast.a);
		BlockPos barrel = ShipInteractGameTests.local(helper, ship, barrelPos);
		BlockPos claimed = ShipInteractGameTests.local(helper, ship, new BlockPos(2, 1, 3));
		BlockPos free = ShipInteractGameTests.local(helper, ship, new BlockPos(2, 1, 2));
		BlockPos claimedWorld = ShipProtection.worldPos(ship, claimed);
		cast.later(claimedWorld, () -> DENIED_BREAK.remove(claimedWorld));
		DENIED_BREAK.add(claimedWorld);
		cast.guard(helper, () -> {
			ShipInteractGameTests.attach(helper, ship, adventurer, Vec3.atBottomCenterOf(barrel.west(2)), -90.0F, 20.0F);
			ShipInteractGameTests.attach(helper, ship, cast.b, Vec3.atBottomCenterOf(barrel.west(2).north()), -90.0F, 20.0F);
		}).run();
		helper.startSequence()
			.thenExecute(cast.guard(helper, () -> {
				grindShip(adventurer, ship, free, 10);
				helper.assertTrue(ship.getConstructionState(free) == null, "pont meulé en mode aventure");
				adventurer.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.DIAMOND_AXE));
				ShipInteractionService.handle(adventurer, ShipInteractGameTests.action(ship, barrel, Direction.WEST, ShipInteractPayload.Action.START_BREAK));
				grindShip(cast.b, ship, claimed, 10);
				helper.assertTrue(ship.getConstructionState(claimed) == null, "bloc refusé par le mod de protection meulé");
				grindShip(cast.b, ship, free, 10);
				helper.assertTrue(ship.getConstructionState(free) != null, "B ne meule pas le pont de A hors zone protégée");
			}))
			.thenExecuteAfter(15, cast.last(helper, () -> {
				ShipInteractionService.handle(adventurer, ShipInteractGameTests.action(ship, barrel, Direction.WEST, ShipInteractPayload.Action.STOP_BREAK));
				helper.assertTrue(ship.getBlockState(barrel).is(Blocks.BARREL), "tonneau cassé en mode aventure");
			}))
			.thenSucceed();
	}

	// --- Serveur coopératif -----------------------------------------------------------------------------------------------

	/**
	 * Règle de jeu {@code spacecraft:break_others_property} fausse (lot {@code ownership_coop}) : B ne meule ni ne casse le vaisseau
	 * protégé de A (refus « ce vaisseau appartient à A »), ses armes l'épargnent ; C (équipage) le meule. Les stations
	 * restent aux protections du monde : B meule le cargo de A posé au sol (claims conseillés, docs/OWNERSHIP.md).
	 */
	@GameTest(environment = COOP, maxTicks = 60)
	public void coopRuleProtectsShipsFromStrangers(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		BlockPos barrelPos = new BlockPos(4, 2, 3);
		BlockPos stationCargo = new BlockPos(6, 1, 6);
		helper.setBlock(barrelPos, Blocks.BARREL);
		Cast cast = cast(helper, new BlockPos(1, 2, 3));
		ShipEntity ship = deck(helper, cast, cast.a);
		BlockPos barrel = ShipInteractGameTests.local(helper, ship, barrelPos);
		BlockPos deckBlock = ShipInteractGameTests.local(helper, ship, new BlockPos(2, 1, 3));
		BlockPos mateBlock = ShipInteractGameTests.local(helper, ship, new BlockPos(2, 1, 2));
		WeaponBlockEntity gunB = gun(helper, new BlockPos(0, 1, 7), cast.b);
		cargo(helper, stationCargo, cast.a);
		String ownerName = cast.a.getScoreboardName();
		cast.guard(helper, () -> {
			helper.assertTrue(!AccessRules.breakingOthersAllowed(level), "règle break_others_property vraie dans le lot coopératif");
			ShipInteractGameTests.attach(helper, ship, cast.b, Vec3.atBottomCenterOf(barrel.west(2)), -90.0F, 20.0F);
			ShipInteractGameTests.attach(helper, ship, cast.c, Vec3.atBottomCenterOf(barrel.west(2).north()), -90.0F, 20.0F);
		}).run();
		helper.startSequence()
			.thenExecuteAfter(2, cast.guard(helper, () -> {
				grindShip(cast.b, ship, deckBlock, 10);
				helper.assertTrue(ship.getConstructionState(deckBlock) == null, "pont de A meulé par B malgré la règle");
				helper.assertTrue(cast.b.denied(SHIP_DENIED, ownerName), "meulage : refus non annoncé (" + cast.b.overlays + ")");
				grindShip(cast.c, ship, mateBlock, 10);
				helper.assertTrue(ship.getConstructionState(mateBlock) != null, "l'équipage ne meule pas son vaisseau");
				Shooter shooter = Shooter.of(gunB.gridContext(), gunB, null);
				helper.assertTrue(!WeaponRules.mayDamageShip(level, shooter, ship), "armes de B permises sur le vaisseau de A malgré la règle");
				cast.b.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.DIAMOND_AXE));
				ShipInteractionService.handle(cast.b, ShipInteractGameTests.action(ship, barrel, Direction.WEST, ShipInteractPayload.Action.START_BREAK));
			}))
			.thenExecuteAfter(15, cast.last(helper, () -> {
				ShipInteractionService.handle(cast.b, ShipInteractGameTests.action(ship, barrel, Direction.WEST, ShipInteractPayload.Action.STOP_BREAK));
				helper.assertTrue(ship.getBlockState(barrel).is(Blocks.BARREL), "tonneau de A cassé par B malgré la règle");
				// Station : la règle ne la protège pas (seules les protections du monde) ; B meule le cargo de A posé au sol.
				BlockPos beside = helper.absolutePos(stationCargo.west());
				cast.b.teleportTo(beside.getX() + 0.5, beside.getY(), beside.getZ() + 0.5);
				grindWorld(helper, cast.b, stationCargo, 10);
				helper.assertTrue(ChunkConstructionStore.get(level, helper.absolutePos(stationCargo)) != null, "station de A non meulée par B");
			}))
			.thenSucceed();
	}
}
