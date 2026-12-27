package com.spacecraft.test;

import static com.spacecraft.test.DockingTests.CONNECTOR_B;

import com.spacecraft.SpaceCraft;
import com.spacecraft.config.IntSetting;
import com.spacecraft.config.ServerSettings;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.block.ship.ConnectorBlock;
import com.spacecraft.content.blockentity.CargoContainerBlockEntity;
import com.spacecraft.content.blockentity.ConveyorSorterBlockEntity;
import com.spacecraft.content.blockentity.mech.JointBaseBlockEntity;
import com.spacecraft.content.blockentity.ship.ConnectorBlockEntity;
import com.spacecraft.content.blockentity.ship.ConnectorBlockEntity.TransferMode;
import com.spacecraft.core.TestHooks;
import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.core.definition.ConstructionDefinition;
import com.spacecraft.core.definition.ConstructionDefinitions;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.construction.ConstructionRules;
import com.spacecraft.grid.construction.ConstructionService;
import com.spacecraft.grid.construction.ConstructionState;
import com.spacecraft.grid.conveyor.ConveyorNetwork;
import com.spacecraft.grid.staticgrid.StaticGrid;
import com.spacecraft.grid.staticgrid.StaticGridManager;
import com.spacecraft.logic.ActionArg;
import com.spacecraft.logic.ActionService;
import com.spacecraft.logic.ActionSlot;
import com.spacecraft.logic.ActionTarget;
import com.spacecraft.logic.Agent;
import com.spacecraft.logic.PropertyRegistry;
import com.spacecraft.logic.StatusDetail;
import com.spacecraft.network.payload.ConnectorEjectPayload;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipRegistry;
import com.spacecraft.ship.attach.CarriedRules;
import com.spacecraft.ship.dock.ConnectorEject;
import com.spacecraft.ship.dock.DockingService;
import com.spacecraft.ship.storage.ShipBlockStorage;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.fabricmc.fabric.impl.networking.RegistrationPayload;
import net.fabricmc.fabric.impl.networking.server.ServerNetworkingImpl;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.storage.TagValueInput;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3d;

/**
 * Connecteur en mode Éjecter (2026-12-16, destruction depuis le 2026-12-25) : puits de dernier recours de son réseau. Ce qu'il reçoit est
 * détruit au débit réglé, sans aucune entité d'objet, au sol comme dans l'espace ; les cargos d'abord ; rien verrouillé ni port bouché ;
 * annonce bornée aux seuls joueurs proches ; grand conteneur vidé en moins d'une minute ; anciens modes intacts. Dans le doute, rien n'est
 * détruit : délai d'armement, conteneur ou partie de la construction indisponible, vaisseau amarré, connecteur sans propriétaire.
 */
public class ConnectorEjectGameTests {
	private static final String NO_GRAVITY = TopologyTests.NO_GRAVITY;
	private static final String SPACE = "spacecraft-test:natural_gravity_off";
	/** Ligne du monde : cargo, puis connecteur tourné vers l'est (port vers l'est, à l'air libre). */
	private static final BlockPos CARGO = new BlockPos(2, 2, 3);
	private static final BlockPos CONNECTOR = new BlockPos(3, 2, 3);

	/** Attente après la pose : délai d'armement passé, réseau construit. */
	private static final int READY = ConnectorEject.ARM_TICKS + 2;

	private record Line(CargoContainerBlockEntity cargo, ConnectorBlockEntity connector) {
	}

	/** Cargo et connecteur Éjecter tourné vers l'est ; le cargo est plein de terre si {@code full}. */
	private static Line line(GameTestHelper helper, boolean full) {
		helper.setBlock(CARGO, ModBlocks.SMALL_CARGO_CONTAINER);
		helper.setBlock(CONNECTOR, DockingTests.connector(Direction.EAST));
		CargoContainerBlockEntity cargo = helper.getBlockEntity(CARGO, CargoContainerBlockEntity.class);
		if (full) {
			fill(cargo);
		}
		ConnectorBlockEntity connector = helper.getBlockEntity(CONNECTOR, ConnectorBlockEntity.class);
		connector.setTransferMode(TransferMode.EJECT);
		return new Line(cargo, connector);
	}

	private static void fill(CargoContainerBlockEntity cargo) {
		for (int slot = 0; slot < cargo.getContainerSize(); slot++) {
			cargo.setItem(slot, new ItemStack(Items.DIRT, 64));
		}
	}

	private static ConveyorNetwork network(GameTestHelper helper, BlockPos relative) {
		BlockPos absolute = helper.absolutePos(relative);
		StaticGrid grid = StaticGridManager.get(helper.getLevel()).gridAt(absolute);
		ConveyorNetwork network = grid == null ? null : grid.conveyorNetwork(absolute);
		if (network == null) {
			throw helper.assertionException("aucun réseau de convoyeurs en " + relative.toShortString());
		}
		return network;
	}

	/** Entités d'objets de la structure, quelle qu'en soit l'origine : l'éjection n'en crée aucune. */
	private static List<ItemEntity> onGround(GameTestHelper helper) {
		return helper.getLevel().getEntitiesOfClass(ItemEntity.class, helper.getBounds().inflate(1.0));
	}

	private static void assertNothingOnGround(GameTestHelper helper) {
		List<ItemEntity> found = onGround(helper);
		helper.assertTrue(found.isEmpty(), "aucune entité d'objet : " + found);
	}

	private static String statusKey(ConnectorBlockEntity connector) {
		return connector.statusDetail().key();
	}

	/** Pousse sur le réseau, après avoir vérifié que la simulation prévoit exactement le même reste. */
	private static ItemStack push(GameTestHelper helper, ConveyorNetwork network, ItemStack stack) {
		int predicted = network.simulatePush(List.of(stack), null).getFirst().getCount();
		ItemStack rest = network.push(stack, null);
		helper.assertValueEqual(rest.getCount(), predicted, "simulation égale à la poussée (" + stack + ")");
		return rest;
	}

	// --- Au sol -------------------------------------------------------------------------------------

	/** Cargo plein : les objets poussés sont détruits, aucun ne tombe dans le monde, le cargo ne change pas ; états du connecteur. */
	@GameTest(maxTicks = 160)
	public void connectorEjectOnGround(GameTestHelper helper) {
		Line line = line(helper, true);
		helper.onEachTick(() -> assertNothingOnGround(helper));
		helper.startSequence()
			.thenExecuteAfter(READY, () -> {
				helper.assertValueEqual(statusKey(line.connector()), ConnectorBlockEntity.STATUS_EJECT_IDLE, "prêt, rien à éjecter");
				ItemStack rest = push(helper, network(helper, CARGO), new ItemStack(Items.COBBLESTONE, 20));
				helper.assertValueEqual(rest.getCount(), 0, "tout est éjecté");
				helper.assertValueEqual(line.connector().ejectedItems(), 20L, "vingt objets détruits");
				helper.assertValueEqual(statusKey(line.connector()), ConnectorBlockEntity.STATUS_EJECTING, "éjection en cours");
				helper.assertTrue(!line.connector().statusDetail().bad(), "pas d'alerte");
			})
			.thenExecuteAfter(ConnectorEject.RECENT_TICKS + 1, () -> {
				helper.assertValueEqual(statusKey(line.connector()), ConnectorBlockEntity.STATUS_EJECT_IDLE, "de nouveau au repos");
				helper.assertValueEqual(line.connector().ejectedItems(), 20L, "rien d'autre détruit");
				helper.assertValueEqual(TopologyTests.count(line.cargo(), Items.DIRT), 64 * line.cargo().getContainerSize(), "cargo inchangé");
			})
			.thenSucceed();
	}

	/**
	 * Des objets déjà au sol devant le port ne limitent plus rien : la réserve entière part d'un coup. Ceux d'une ancienne version, encore
	 * étiquetés, sont des objets ordinaires : ils ne s'effacent plus au bout d'une minute et un vaisseau peut les embarquer.
	 */
	@GameTest(maxTicks = 160)
	public void connectorEjectIgnoresItemsOnTheGround(GameTestHelper helper) {
		Line line = line(helper, true);
		ServerLevel level = helper.getLevel();
		List<ItemEntity> crowd = new ArrayList<>();
		Vec3 exit = Vec3.atCenterOf(helper.absolutePos(CONNECTOR)).add(ConnectorEject.EXIT_DISTANCE, 0.0, 0.0);
		helper.startSequence()
			.thenExecuteAfter(READY, () -> {
				// Cisailles : non empilables, les entités ne fusionnent pas entre elles.
				for (int i = 0; i < 40; i++) {
					ItemEntity shears = new ItemEntity(level, exit.x + 0.4 * (i % 4), exit.y - 1.0, exit.z - 1.0 + 0.2 * (i / 4), new ItemStack(Items.SHEARS),
						0.0, 0.0, 0.0);
					shears.setPickUpDelay(32_000);
					shears.addTag("spacecraft_ejected");
					shears.addTag("spacecraft_ejected_at:" + (level.getGameTime() - 1_190L));
					level.addFreshEntity(shears);
					crowd.add(shears);
				}
			})
			.thenExecuteAfter(1, () -> {
				ConveyorNetwork network = network(helper, CARGO);
				for (int pushed = 0; pushed < ConnectorEject.BURST; pushed += 64) {
					helper.assertValueEqual(push(helper, network, new ItemStack(Items.COBBLESTONE, 64)).getCount(), 0, "pile " + pushed / 64);
				}
				helper.assertValueEqual(push(helper, network, new ItemStack(Items.COBBLESTONE, 5)).getCount(), 5, "réserve vide");
				helper.assertValueEqual(line.connector().ejectedItems(), (long) ConnectorEject.BURST, "réserve détruite");
			})
			.thenExecuteAfter(45, () -> {
				helper.assertValueEqual(onGround(helper).size(), crowd.size(), "seuls les objets d'avant sont au sol");
				for (ItemEntity shears : crowd) {
					helper.assertTrue(!shears.isRemoved(), "objet d'une ancienne version effacé");
					helper.assertTrue(CarriedRules.eligibleKind(shears) != CarriedRules.Kind.NONE, "objet d'une ancienne version embarquable");
					shears.discard();
				}
			})
			.thenSucceed();
	}

	// --- Annonce aux joueurs ------------------------------------------------------------------------

	/** Joueur sonde, dont le client connaîtrait l'annonce d'éjection ; retiré à la fin du test. */
	private static PacketProbe probe(GameTestHelper helper, BlockPos feet, String name) {
		PacketProbe probe = PacketProbe.spawn(helper, GameType.SPECTATOR, feet, name);
		ServerNetworkingImpl.getAddon(probe.player.connection).handle(
			new RegistrationPayload(RegistrationPayload.REGISTER, List.of(ConnectorEjectPayload.TYPE.id())));
		TestCleanups.always(helper, () -> probe.remove(helper));
		return probe;
	}

	private static List<ConnectorEjectPayload> announced(PacketProbe probe, int shipId, BlockPos pos) {
		return probe.payloads(ConnectorEjectPayload.class).stream().filter(eject -> eject.shipId() == shipId && eject.pos().equals(pos)).toList();
	}

	/**
	 * Dix sortes poussées à chaque tick pendant 50 ticks : un joueur proche reçoit au plus une annonce tous les {@value
	 * ConnectorEject#EFFECT_INTERVAL} ticks, bornée en sortes et en objets ; un joueur hors de portée n'en reçoit aucune.
	 */
	@GameTest(maxTicks = 160)
	public void connectorEjectTellsNearbyPlayersOnly(GameTestHelper helper) {
		Line line = line(helper, true);
		PacketProbe near = probe(helper, new BlockPos(6, 2, 6), "ejection_pres");
		PacketProbe far = probe(helper, new BlockPos(6, 2 + (int) ConnectorEjectPayload.RANGE + 16, 6), "ejection_loin");
		List<Item> kinds = List.of(Items.COBBLESTONE, Items.SAND, Items.GRAVEL, Items.ANDESITE, Items.DIORITE, Items.GRANITE, Items.TUFF,
			Items.CALCITE, Items.NETHERRACK, Items.END_STONE);
		int[] ticks = {0};
		helper.startSequence()
			.thenExecuteAfter(READY, () -> helper.onEachTick(() -> {
				if (ticks[0]++ < 50) {
					kinds.forEach(kind -> network(helper, CARGO).push(new ItemStack(kind, 4), null));
				}
			}))
			.thenExecuteAfter(60, () -> {
				List<ConnectorEjectPayload> heard = announced(near, ConnectorEjectPayload.WORLD, helper.absolutePos(CONNECTOR));
				int most = 50 / ConnectorEject.EFFECT_INTERVAL + 1;
				helper.assertTrue(heard.size() >= most - 2 && heard.size() <= most, "annonces reçues : " + heard.size());
				for (ConnectorEjectPayload eject : heard) {
					helper.assertTrue(eject.kinds().size() <= ConnectorEjectPayload.MAX_KINDS && kinds.containsAll(eject.kinds()), "sortes : " + eject.kinds());
					helper.assertTrue(eject.pieces() >= 1 && eject.pieces() <= ConnectorEjectPayload.MAX_PIECES, "objets : " + eject.pieces());
				}
				helper.assertValueEqual(announced(far, ConnectorEjectPayload.WORLD, helper.absolutePos(CONNECTOR)).size(), 0, "hors de portée : rien");
				helper.assertValueEqual(line.connector().ejectedItems(), 2_000L, "tout est détruit");
				assertNothingOnGround(helper);
			})
			.thenSucceed();
	}

	// --- Dans l'espace ------------------------------------------------------------------------------

	/** Vaisseau lancé sans gravité naturelle : tout est détruit, aucune entité ; l'annonce porte le vaisseau et la case de bord. */
	@GameTest(environment = SPACE, maxTicks = 160)
	public void connectorEjectInSpace(GameTestHelper helper) {
		ShipBlockStorage storage = DockingTests.blocks(BlockPos.ZERO, DockingTests.connector(Direction.WEST), new BlockPos(1, 0, 0),
			ModBlocks.SMALL_CARGO_CONTAINER.defaultBlockState());
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(2, 4, 3));
		CargoContainerBlockEntity cargo = TopologyTests.hosted(helper, ship, new BlockPos(1, 0, 0), CargoContainerBlockEntity.class);
		fill(cargo);
		ConnectorBlockEntity connector = TopologyTests.hosted(helper, ship, BlockPos.ZERO, ConnectorBlockEntity.class);
		connector.setTransferMode(TransferMode.EJECT);
		PacketProbe probe = probe(helper, new BlockPos(3, 3, 6), "ejection_espace");
		helper.startSequence()
			.thenExecuteAfter(READY, () -> {
				ship.setVelocity(new Vector3d(1.5, 0.0, 0.0));
				ConveyorNetwork network = ship.blockEntityHost().grid().conveyorNetwork(BlockPos.ZERO);
				helper.assertTrue(network != null, "réseau de bord");
				ItemStack rest = push(helper, network, new ItemStack(Items.COBBLESTONE, 12));
				helper.assertValueEqual(rest.getCount(), 0, "tout est éjecté");
				helper.assertValueEqual(connector.ejectedItems(), 12L, "douze objets détruits");
			})
			.thenExecuteAfter(5, () -> {
				assertNothingOnGround(helper);
				helper.assertValueEqual(announced(probe, ship.getId(), BlockPos.ZERO), List.of(new ConnectorEjectPayload(ship.getId(), BlockPos.ZERO,
					List.of(Items.COBBLESTONE), ConnectorEjectPayload.MAX_PIECES)), "annonce à bord");
				ship.discard();
			})
			.thenSucceed();
	}

	// --- Débit --------------------------------------------------------------------------------------

	/** Poussée continue pendant 100 ticks : au plus la réserve et cinq secondes de débit, jamais plus que la réserve en un tick. */
	@GameTest(maxTicks = 220)
	public void connectorEjectRateLimited(GameTestHelper helper) {
		Line line = line(helper, true);
		int[] ticks = {0};
		int perTick = (int) ConnectorEject.BURST + 64;
		int budget = (int) (ConnectorEject.BURST + ConnectorEject.ITEMS_PER_SECOND * 5);
		helper.startSequence()
			.thenExecuteAfter(READY, () -> helper.onEachTick(() -> {
				if (ticks[0] >= 100) {
					return;
				}
				long before = line.connector().ejectedItems();
				ConveyorNetwork network = network(helper, CARGO);
				int rest = 0;
				for (int pushed = 0; pushed < perTick; pushed += 64) {
					rest += network.push(new ItemStack(Items.COBBLESTONE, 64), null).getCount();
				}
				long now = line.connector().ejectedItems() - before;
				helper.assertValueEqual(now + rest, (long) perTick, "ni perdu ni inventé");
				helper.assertTrue(now <= ConnectorEject.BURST, "plus que la réserve en un tick : " + now);
				ticks[0]++;
			}))
			.thenWaitUntil(() -> helper.assertTrue(ticks[0] >= 100, "100 ticks"))
			.thenExecute(() -> {
				long total = line.connector().ejectedItems();
				helper.assertTrue(total <= budget, "débit dépassé : " + total + " > " + budget);
				// La réserve est pleine au premier tick, et onEachTick rejoue une fois le tick où il est posé : deux ticks de débit en moins.
				helper.assertTrue(total >= budget - 2 * 64, "débit trop faible : " + total);
				assertNothingOnGround(helper);
			})
			.thenSucceed();
	}

	/** Grand conteneur (729 emplacements), trieur sur sa face est, connecteur Éjecter devant le trieur. */
	private record LargeLine(CargoContainerBlockEntity cargo, ConveyorSorterBlockEntity sorter, ConnectorBlockEntity connector, BlockPos cargoPos,
		BlockPos connectorPos) {
	}

	private static LargeLine largeLine(GameTestHelper helper) {
		BlockPos main = Footprints.mainAt(ModBlocks.LARGE_CARGO_CONTAINER_3X3X3, new BlockPos(4, 1, 6), ShapeOrientation.SOUTH_UP);
		Footprints.place(helper, ModBlocks.LARGE_CARGO_CONTAINER_3X3X3, main, ShapeOrientation.SOUTH_UP);
		BlockPos sorterPos = new BlockPos(7, 2, 7);
		Footprints.place(helper, ModBlocks.CONVEYOR_SORTER, sorterPos, ShapeOrientation.EAST_UP);
		ShipToolGameTests.placeBattery(helper, sorterPos.above());
		helper.setBlock(sorterPos.east(), DockingTests.connector(Direction.EAST));
		ConnectorBlockEntity connector = helper.getBlockEntity(sorterPos.east(), ConnectorBlockEntity.class);
		connector.setTransferMode(TransferMode.EJECT);
		CargoContainerBlockEntity cargo = helper.getBlockEntity(main, CargoContainerBlockEntity.class);
		helper.assertValueEqual(cargo.getContainerSize(), 729, "emplacements");
		return new LargeLine(cargo, helper.getBlockEntity(sorterPos, ConveyorSorterBlockEntity.class), connector, main, sorterPos.east());
	}

	/**
	 * Vitesse de bout en bout : un grand conteneur plein (729 piles de 64, 46 656 objets) vidé par un trieur et un connecteur Éjecter au
	 * débit par défaut, en moins de 40 secondes de jeu ; à chaque tick, ce qui manque au conteneur est exactement ce qui est détruit.
	 */
	@GameTest(structure = TopologyTests.WIDE, maxTicks = 960)
	public void connectorEjectEmptiesALargeCargo(GameTestHelper helper) {
		LargeLine line = largeLine(helper);
		int full = 729 * 64;
		for (int slot = 0; slot < 729; slot++) {
			line.cargo().setItem(slot, new ItemStack(slot % 3 == 0 ? Items.GRAVEL : Items.COBBLESTONE, 64));
		}
		long[] ticks = {0, 0};
		helper.onEachTick(() -> {
			ticks[0]++;
			helper.assertValueEqual(TopologyTests.count(line.cargo(), null) + line.connector().ejectedItems(), (long) full, "ni perdu ni inventé");
		});
		helper.startSequence()
			.thenExecuteAfter(READY, () -> {
				line.sorter().setFilterSlot(0, new ItemStack(Items.COBBLESTONE));
				line.sorter().setFilterSlot(1, new ItemStack(Items.GRAVEL));
				ticks[1] = ticks[0];
			})
			.thenWaitUntil(() -> helper.assertTrue(line.cargo().isEmpty(), "conteneur pas encore vide"))
			.thenExecute(() -> {
				long spent = ticks[0] - ticks[1];
				SpaceCraft.LOGGER.info("[Éjection] 729 piles ({} objets) détruites en {} ticks, soit {} s", full, spent, spent / 20.0);
				helper.assertTrue(spent <= 800, "plus de 40 s : " + spent + " ticks");
				assertNothingOnGround(helper);
			})
			.thenSucceed();
	}

	/**
	 * Coût d'un passage du trieur vers l'éjection (tous les 10 ticks), grand conteneur plein : piles de 64 d'une sorte, puis 729 épées
	 * d'usures toutes différentes (le pire cas : chaque objet est sa propre sorte). Mesuré à la main, trieur à l'arrêt.
	 */
	@GameTest(structure = TopologyTests.WIDE, maxTicks = 760)
	public void connectorEjectCostPerPass(GameTestHelper helper) {
		LargeLine line = largeLine(helper);
		line.sorter().setEnabled(false);
		List<Long> stacked = new ArrayList<>();
		List<Long> unique = new ArrayList<>();
		int[] cursor = {0};
		for (int slot = 0; slot < 729; slot++) {
			line.cargo().setItem(slot, new ItemStack(Items.COBBLESTONE, 64));
		}
		helper.startSequence()
			.thenExecuteAfter(READY, () -> helper.onEachTick(() -> {
				if (helper.getTick() % BlockDefinitions.CONVEYOR_INTERVAL != 0 || unique.size() >= 20) {
					return;
				}
				if (stacked.size() == 30) {
					for (int slot = 0; slot < 729; slot++) {
						ItemStack sword = new ItemStack(Items.NETHERITE_SWORD);
						sword.setDamageValue(slot + 1);
						line.cargo().setItem(slot, sword);
					}
					cursor[0] = 0;
				}
				List<Long> costs = stacked.size() < 30 ? stacked : unique;
				ConveyorNetwork back = network(helper, line.cargoPos());
				ConveyorNetwork front = network(helper, line.connectorPos());
				long start = System.nanoTime();
				ConveyorNetwork.MoveResult result = back.moveTo(front, stack -> true, BlockDefinitions.SORTER_ITEMS_PER_CYCLE,
					front.sinkRoom(line.sorter()), BlockDefinitions.SORTER_MAX_REFUSALS, line.sorter(), cursor[0]);
				costs.add(System.nanoTime() - start);
				cursor[0] = result.cursor();
				if (costs == stacked) {
					helper.assertValueEqual(result.moved(), (int) ConnectorEject.BURST, "une réserve entière par passage");
				} else {
					helper.assertTrue(result.moved() > 0, "des épées partent à chaque passage");
				}
			}))
			.thenWaitUntil(() -> helper.assertTrue(unique.size() >= 20, "passages mesurés"))
			.thenExecute(() -> {
				double stackedMs = median(stacked);
				double uniqueMs = median(unique);
				SpaceCraft.LOGGER.info("[Éjection] coût d'un passage (tous les 10 ticks) : {} ms pour 640 objets empilés, {} ms pour des objets tous différents",
					String.format(Locale.ROOT, "%.3f", stackedMs), String.format(Locale.ROOT, "%.3f", uniqueMs));
				// Bornes larges : la machine peut être chargée par d'autres tests.
				helper.assertTrue(stackedMs < 5.0 && uniqueMs < 10.0, "coût : " + stackedMs + " ms, " + uniqueMs + " ms");
				line.cargo().clearContent();
			})
			.thenSucceed();
	}

	private static double median(List<Long> nanos) {
		return nanos.stream().sorted().skip(nanos.size() / 2).findFirst().orElseThrow() / 1.0E6;
	}

	/** Les cargos de l'avant se remplissent d'abord ; seul le trop-plein est éjecté, le reste rendu. */
	@GameTest(maxTicks = 120)
	public void connectorEjectIsLastResort(GameTestHelper helper) {
		Line line = line(helper, false);
		helper.startSequence()
			.thenExecuteAfter(READY, () -> {
				ConveyorNetwork network = network(helper, CARGO);
				helper.assertValueEqual(push(helper, network, new ItemStack(Items.COBBLESTONE, 20)).getCount(), 0, "rangé");
				helper.assertValueEqual(TopologyTests.count(line.cargo(), Items.COBBLESTONE), 20, "au cargo");
				helper.assertValueEqual(line.connector().ejectedItems(), 0L, "rien éjecté tant que le cargo a de la place");
				// Le cargo n'a plus que la pile de pierre taillée entamée : 44 places.
				int cobbleSlot = -1;
				for (int slot = 0; slot < line.cargo().getContainerSize(); slot++) {
					if (line.cargo().getItem(slot).is(Items.COBBLESTONE)) {
						cobbleSlot = slot;
					} else {
						line.cargo().setItem(slot, new ItemStack(Items.DIRT, 64));
					}
				}
				helper.assertTrue(cobbleSlot >= 0, "pile de pierre taillée");
				// Une pile de plus que la réserve et la place du cargo.
				List<ItemStack> stacks = Collections.nCopies((int) ConnectorEject.BURST / 64 + 1, new ItemStack(Items.COBBLESTONE, 64));
				int predicted = network.simulatePush(stacks, null).stream().mapToInt(ItemStack::getCount).sum();
				int rest = network.pushAll(stacks, null, null).stream().mapToInt(ItemStack::getCount).sum();
				helper.assertValueEqual(TopologyTests.count(line.cargo(), Items.COBBLESTONE), 64, "le cargo d'abord");
				helper.assertValueEqual(line.connector().ejectedItems(), (long) ConnectorEject.BURST, "trop-plein éjecté (réserve)");
				helper.assertValueEqual(rest, 64 - 44, "reste rendu");
				helper.assertValueEqual(rest, predicted, "simulation égale à la poussée");
				assertNothingOnGround(helper);
			})
			.thenSucceed();
	}

	// --- Verrouillé, port bouché, anciens modes -----------------------------------------------------

	/** Port bouché, puis connecteur verrouillé à un vaisseau : rien n'est éjecté, état juste, rien perdu. */
	@GameTest(environment = NO_GRAVITY, maxTicks = 80)
	public void connectorEjectLockedOrBlocked(GameTestHelper helper) {
		// Port bouché : une pierre devant.
		BlockPos blockedCargo = new BlockPos(1, 2, 1);
		BlockPos blockedConnector = new BlockPos(2, 2, 1);
		helper.setBlock(blockedCargo, ModBlocks.SMALL_CARGO_CONTAINER);
		helper.setBlock(blockedConnector, DockingTests.connector(Direction.EAST));
		helper.setBlock(blockedConnector.east(), Blocks.STONE);
		fill(helper.getBlockEntity(blockedCargo, CargoContainerBlockEntity.class));
		ConnectorBlockEntity blocked = helper.getBlockEntity(blockedConnector, ConnectorBlockEntity.class);
		blocked.setTransferMode(TransferMode.EJECT);
		// Station : cargo plein, connecteur Éjecter ; vaisseau en face : connecteur, cargo plein.
		Line station = line(helper, true);
		ShipEntity ship = DockingTests.spawn(helper, DockingTests.blocks(BlockPos.ZERO, DockingTests.connector(Direction.WEST), new BlockPos(1, 0, 0),
			ModBlocks.SMALL_CARGO_CONTAINER.defaultBlockState()), CONNECTOR.east());
		ship.setPose(new Vector3d(ship.getTransform().position()).add(0.25, 0.0, -0.1), ship.getTransform().rotation());
		fill(TopologyTests.hosted(helper, ship, new BlockPos(1, 0, 0), CargoContainerBlockEntity.class));
		helper.startSequence()
			.thenExecuteAfter(3, () -> {
				helper.assertValueEqual(push(helper, network(helper, blockedCargo), new ItemStack(Items.COBBLESTONE, 10)).getCount(), 10, "port bouché");
				helper.assertValueEqual(blocked.ejectCondition(), ConnectorEject.Condition.BLOCKED, "condition");
				helper.assertValueEqual(statusKey(blocked), ConnectorBlockEntity.STATUS_EJECT_BLOCKED, "état port obstrué");
				helper.assertTrue(blocked.statusDetail().bad(), "alerte");
				DockingService docking = DockingTests.docking(helper);
				helper.assertTrue(docking.isReady(ship, CONNECTOR_B) && docking.isReady(null, helper.absolutePos(CONNECTOR)), "connecteurs prêts");
				helper.assertValueEqual(docking.lockForTests(null, helper.absolutePos(CONNECTOR), ship, CONNECTOR_B), DockingService.LockResult.LOCKED,
					"verrouillage");
			})
			.thenExecuteAfter(2, () -> {
				helper.assertValueEqual(station.connector().ejectCondition(), ConnectorEject.Condition.LOCKED, "verrouillé");
				helper.assertValueEqual(statusKey(station.connector()), ConnectorBlockEntity.STATUS_EJECT_LOCKED, "état verrouillé");
				helper.assertValueEqual(push(helper, network(helper, CARGO), new ItemStack(Items.COBBLESTONE, 10)).getCount(), 10,
					"verrouillé : rien d'éjecté (réseau combiné plein)");
			})
			.thenExecuteAfter(10, () -> {
				assertNothingOnGround(helper);
				ship.discard();
			})
			.thenSucceed();
	}

	/**
	 * Modes relus : vider, recevoir, éjecter (aller-retour), clé absente = normal, valeur inconnue = normal ; action {@code transfer_eject}
	 * et propriété {@code transfer_mode} = 3. Paire Éjecter / Recevoir verrouillée : aucun transfert, et le connecteur Éjecter n'attend
	 * jamais « un connecteur Vider/Recevoir ».
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 80)
	public void connectorEjectKeepsOldModes(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		Line station = line(helper, false);
		ConnectorBlockEntity connector = station.connector();
		BlockPos worldPos = helper.absolutePos(CONNECTOR);
		for (TransferMode mode : List.of(TransferMode.DRAIN, TransferMode.RECEIVE, TransferMode.EJECT)) {
			connector.setTransferMode(mode);
			CompoundTag saved = connector.saveWithFullMetadata(level.registryAccess());
			helper.assertValueEqual(saved.getStringOr(ConnectorBlockEntity.TRANSFER_MODE_KEY, ""), mode.getSerializedName(), "clé du mode " + mode);
			BlockEntity reloaded = BlockEntity.loadStatic(worldPos, connector.getBlockState(), saved, level.registryAccess());
			helper.assertTrue(reloaded instanceof ConnectorBlockEntity copy && copy.transferMode() == mode, "mode relu : " + mode);
		}
		CompoundTag unknown = connector.saveWithFullMetadata(level.registryAccess());
		unknown.putString(ConnectorBlockEntity.TRANSFER_MODE_KEY, "inconnu");
		helper.assertTrue(BlockEntity.loadStatic(worldPos, connector.getBlockState(), unknown, level.registryAccess()) instanceof ConnectorBlockEntity copy
			&& copy.transferMode() == TransferMode.NORMAL, "valeur inconnue : normal");
		CompoundTag absent = connector.saveWithFullMetadata(level.registryAccess());
		absent.remove(ConnectorBlockEntity.TRANSFER_MODE_KEY);
		helper.assertTrue(BlockEntity.loadStatic(worldPos, connector.getBlockState(), absent, level.registryAccess()) instanceof ConnectorBlockEntity copy
			&& copy.transferMode() == TransferMode.NORMAL, "clé absente : normal");
		helper.assertValueEqual(TransferMode.EJECT.ordinal(), 3, "éjecter en fin d'énumération");

		// Action et propriété.
		GridContext context = connector.gridContext();
		connector.setTransferMode(TransferMode.NORMAL);
		helper.assertValueEqual(ActionService.perform(context, new Agent.BlockAgent(connector), new ActionSlot(new ActionTarget.BlockRef(
			connector.blockId()), "transfer_eject", ActionArg.NONE)), ActionService.Result.OK, "action transfer_eject");
		helper.assertValueEqual(PropertyRegistry.read(connector, "transfer_mode").orElse(-1.0), 3.0, "propriété : éjecter");

		// Paire Éjecter (vaisseau) / Recevoir (station), verrouillée : rien ne passe.
		connector.setTransferMode(TransferMode.RECEIVE);
		ShipEntity ship = DockingTests.spawn(helper, DockingTests.blocks(BlockPos.ZERO, DockingTests.connector(Direction.WEST), new BlockPos(1, 0, 0),
			ModBlocks.SMALL_CARGO_CONTAINER.defaultBlockState()), CONNECTOR.east());
		ship.setPose(new Vector3d(ship.getTransform().position()).add(0.25, 0.0, -0.1), ship.getTransform().rotation());
		CargoContainerBlockEntity shipCargo = TopologyTests.hosted(helper, ship, new BlockPos(1, 0, 0), CargoContainerBlockEntity.class);
		shipCargo.setItem(0, new ItemStack(Items.IRON_INGOT, 40));
		ConnectorBlockEntity eject = TopologyTests.hosted(helper, ship, CONNECTOR_B, ConnectorBlockEntity.class);
		eject.setTransferMode(TransferMode.EJECT);
		helper.startSequence()
			.thenExecuteAfter(3, () -> {
				DockingService docking = DockingTests.docking(helper);
				helper.assertValueEqual(docking.lockForTests(null, worldPos, ship, CONNECTOR_B), DockingService.LockResult.LOCKED, "verrouillage");
			})
			.thenExecuteAfter(30, () -> {
				helper.assertValueEqual(TopologyTests.count(shipCargo, Items.IRON_INGOT), 40, "rien ne quitte le vaisseau");
				helper.assertValueEqual(TopologyTests.count(station.cargo(), Items.IRON_INGOT), 0, "rien n'arrive à la station");
				String key = statusKey(eject);
				helper.assertTrue(!key.equals(ConnectorBlockEntity.STATUS_WAITING_DRAIN) && !key.equals(ConnectorBlockEntity.STATUS_WAITING_RECEIVE),
					"Éjecter n'attend jamais un connecteur Vider/Recevoir : " + key);
				helper.assertValueEqual(key, ConnectorBlockEntity.STATUS_EJECT_LOCKED, "verrouillé : éjection suspendue");
				assertNothingOnGround(helper);
				ship.discard();
			})
			.thenSucceed();
	}

	// --- Revue du 2026-12-16 : réglage, port face à un connecteur ou à une coque --------------------

	/** Nom du réglage serveur du débit d'éjection (0 : mode Éjecter désactivé). */
	private static final String RATE_SETTING = "connectors.eject_items_per_second";
	private static String conditionName(ConnectorBlockEntity connector) {
		return connector.ejectCondition().name();
	}

	/** Réglage serveur {@value #RATE_SETTING} : 0 désactive le mode Éjecter (état dédié), un débit plus haut élargit la réserve. */
	@GameTest(maxTicks = 120)
	public void connectorEjectRateSetting(GameTestHelper helper) {
		IntSetting setting = ServerSettings.find(RATE_SETTING);
		helper.assertTrue(setting != null, "réglage " + RATE_SETTING + " absent");
		helper.assertValueEqual(setting.defaultValue(), 1_280, "une pile par tick par défaut");
		helper.assertValueEqual(setting.min(), 0, "0 : désactivé");
		Line line = line(helper, true);
		helper.startSequence()
			.thenExecuteAfter(READY, () -> {
				try {
					setting.set(0);
					helper.assertValueEqual(push(helper, network(helper, CARGO), new ItemStack(Items.COBBLESTONE, 10)).getCount(), 10, "désactivé");
					helper.assertValueEqual(statusKey(line.connector()), "gui.spacecraft.connector.status.eject_disabled", "état désactivé");
					helper.assertTrue(line.connector().statusDetail().bad(), "alerte");
					setting.set(128);
					helper.assertValueEqual(push(helper, network(helper, CARGO), new ItemStack(Items.COBBLESTONE, 64)).getCount(), 0,
						"128 par seconde : réserve d'une demi-seconde, 64 d'un coup");
				} finally {
					setting.reset();
				}
				helper.assertValueEqual(line.connector().ejectedItems(), 64L, "rien perdu");
				assertNothingOnGround(helper);
			})
			.thenSucceed();
	}

	/**
	 * Connecteur Éjecter face à un connecteur prêt (revue I2) : l'éjection est suspendue, état dédié ; le reste attend à bord.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 80)
	public void connectorEjectSuspendedWhenReady(GameTestHelper helper) {
		Line station = line(helper, true);
		ShipEntity ship = DockingTests.spawn(helper, DockingTests.blocks(BlockPos.ZERO, DockingTests.connector(Direction.WEST), new BlockPos(1, 0, 0),
			ModBlocks.SMALL_CARGO_CONTAINER.defaultBlockState()), CONNECTOR.east());
		ship.setPose(new Vector3d(ship.getTransform().position()).add(0.25, 0.0, -0.1), ship.getTransform().rotation());
		fill(TopologyTests.hosted(helper, ship, new BlockPos(1, 0, 0), CargoContainerBlockEntity.class));
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertValueEqual(helper.getBlockState(CONNECTOR).getValue(ConnectorBlock.LINK), ConnectorBlock.LinkState.READY,
				"connecteurs prêts"))
			.thenExecute(() -> {
				helper.assertValueEqual(conditionName(station.connector()), "DOCKING", "prêt : éjection suspendue");
				helper.assertValueEqual(push(helper, network(helper, CARGO), new ItemStack(Items.COBBLESTONE, 10)).getCount(), 10,
					"éjection suspendue : tout est rendu");
				helper.assertValueEqual(statusKey(station.connector()), "gui.spacecraft.connector.status.eject_docking", "état dédié");
				helper.assertTrue(station.connector().statusDetail().bad(), "alerte");
				assertNothingOnGround(helper);
				ship.discard();
			})
			.thenSucceed();
	}

	/** Point de sortie dans la coque d'un vaisseau garé devant le port (revue I2) : port obstrué, rien n'est détruit. */
	@GameTest(environment = NO_GRAVITY, maxTicks = 60)
	public void connectorEjectBlockedByAShipHull(GameTestHelper helper) {
		Line station = line(helper, true);
		ShipEntity ship = DockingTests.spawn(helper, DockingTests.blocks(BlockPos.ZERO, ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState()),
			CONNECTOR.east());
		helper.startSequence()
			.thenExecuteAfter(3, () -> {
				helper.assertValueEqual(conditionName(station.connector()), "BLOCKED", "coque devant le port");
				helper.assertValueEqual(push(helper, network(helper, CARGO), new ItemStack(Items.COBBLESTONE, 10)).getCount(), 10,
					"port obstrué : tout est rendu");
				helper.assertValueEqual(statusKey(station.connector()), ConnectorBlockEntity.STATUS_EJECT_BLOCKED, "port obstrué");
				assertNothingOnGround(helper);
				ship.discard();
			})
			.thenSucceed();
	}

	/** Connecteur Éjecter hors service (sous son seuil critique, revue M2) : état propre, en alerte, pas « Rien à éjecter ». */
	@GameTest(maxTicks = 40)
	public void connectorEjectOutOfServiceHasItsOwnStatus(GameTestHelper helper) {
		Line line = line(helper, true);
		ConstructionDefinition def = ConstructionDefinitions.get(ModBlocks.CONNECTOR);
		helper.assertTrue(def != null, "connecteur constructible");
		GridContext context = line.connector().gridContext();
		ConstructionService.set(context, helper.absolutePos(CONNECTOR), new ConstructionState(def.criticalUnit() + 1, def.criticalIntegrity() - 1.0F));
		helper.assertTrue(!line.connector().isFunctional(), "hors service");
		helper.assertValueEqual(conditionName(line.connector()), "OFF", "hors service : n'éjecte pas");
		helper.assertValueEqual(statusKey(line.connector()), "gui.spacecraft.connector.status.eject_off", "état propre");
		helper.assertTrue(line.connector().statusDetail().bad(), "alerte");
		helper.assertValueEqual(push(helper, network(helper, CARGO), new ItemStack(Items.COBBLESTONE, 10)).getCount(), 10, "rien détruit");
		helper.succeed();
	}

	/** Chunk forcé loin de tout autre test : son troisième voisin à l'est n'est pas chargé. */
	private static final ChunkPos FAR_ANCHOR = new ChunkPos(-1600, 1600);

	/**
	 * Point de sortie dans un chunk non chargé (revue M6) : connecteur au bord est du chunk A + 2 (chargé, non actif), port vers
	 * A + 3 (non chargé) : port obstrué, aucune place, rien d'accepté, et A + 3 n'est pas chargé pour autant.
	 */
	@GameTest(maxTicks = 60)
	public void connectorEjectExitInAnUnloadedChunk(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		ChunkPos edge = new ChunkPos(FAR_ANCHOR.x() + 2, FAR_ANCHOR.z());
		ChunkPos beyond = new ChunkPos(FAR_ANCHOR.x() + 3, FAR_ANCHOR.z());
		BlockPos connectorPos = new BlockPos(edge.getMaxBlockX(), 200, edge.getMinBlockZ() + 8);
		BlockPos cargoPos = connectorPos.west();
		Runnable release = () -> {
			if (level.getBlockEntity(cargoPos) instanceof CargoContainerBlockEntity cargo) {
				cargo.clearContent();
			}
			level.setBlock(connectorPos, Blocks.AIR.defaultBlockState(), Block.UPDATE_CLIENTS);
			level.setBlock(cargoPos, Blocks.AIR.defaultBlockState(), Block.UPDATE_CLIENTS);
			level.setChunkForced(FAR_ANCHOR.x(), FAR_ANCHOR.z(), false);
		};
		helper.startSequence()
			.thenExecute(() -> {
				level.setChunkForced(FAR_ANCHOR.x(), FAR_ANCHOR.z(), true);
				level.getChunk(FAR_ANCHOR.x() + 1, FAR_ANCHOR.z());
				level.getChunk(edge.x(), edge.z());
			})
			.thenExecuteAfter(3, () -> {
				try {
					helper.assertTrue(level.hasChunk(edge.x(), edge.z()), "chunk A + 2 chargé");
					helper.assertTrue(!level.hasChunk(beyond.x(), beyond.z()), "chunk A + 3 non chargé");
					// Sans mise à jour des voisins : elle lirait (et chargerait) A + 3.
					level.setBlock(cargoPos, ModBlocks.SMALL_CARGO_CONTAINER.defaultBlockState(), Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE);
					level.setBlock(connectorPos, DockingTests.connector(Direction.EAST), Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE);
					if (!(level.getBlockEntity(connectorPos) instanceof ConnectorBlockEntity connector)) {
						throw helper.assertionException("connecteur absent");
					}
					connector.setTransferMode(TransferMode.EJECT);
					helper.assertTrue(!level.hasChunk(beyond.x(), beyond.z()), "A + 3 toujours non chargé après la pose");
					helper.assertValueEqual(conditionName(connector), "BLOCKED", "sortie dans un chunk non chargé");
					helper.assertValueEqual(connector.conveyorSinkRoom(), 0, "aucune place");
					helper.assertValueEqual(connector.acceptFromConveyor(new ItemStack(Items.COBBLESTONE, 10)).getCount(), 10, "rien d'accepté");
					helper.assertTrue(!level.hasChunk(beyond.x(), beyond.z()), "A + 3 jamais chargé");
				} finally {
					release.run();
				}
			})
			.thenSucceed();
	}

	// --- Dans le doute, rien n'est détruit (relecture du 2026-12-26) ----------------------------------

	private static void assertWaits(GameTestHelper helper, Line line, ConveyorNetwork network, String status, String label) {
		long before = line.connector().ejectedItems();
		helper.assertValueEqual(push(helper, network, new ItemStack(Items.COBBLESTONE, 10)).getCount(), 10, label + " : tout attend");
		helper.assertValueEqual(line.connector().ejectedItems(), before, label + " : rien détruit");
		helper.assertValueEqual(statusKey(line.connector()), status, label + " : état");
	}

	private static void assertEjects(GameTestHelper helper, Line line, ConveyorNetwork network, String label) {
		long before = line.connector().ejectedItems();
		helper.assertValueEqual(push(helper, network, new ItemStack(Items.COBBLESTONE, 10)).getCount(), 0, label + " : tout part");
		helper.assertValueEqual(line.connector().ejectedItems(), before + 10L, label + " : détruit");
	}

	private static void perform(GameTestHelper helper, ConnectorBlockEntity connector, String action, ActionService.Result expected) {
		helper.assertValueEqual(ActionService.perform(connector.gridContext(), new Agent.BlockAgent(connector), new ActionSlot(
			new ActionTarget.BlockRef(connector.blockId()), action, ActionArg.NONE)), expected, action);
	}

	/**
	 * De Recevoir à Normal, le réglage passe par Éjecter : pendant ce passage rien n'est détruit, même si des objets arrivent à chaque
	 * tick. Resté sur Éjecter, le connecteur attend {@value ConnectorEject#ARM_TICKS} ticks, puis éjecte ; Éjecter redemandé ne change rien
	 * au délai. Relu de sa sauvegarde, il garde son mode et attend de nouveau, Éjecter redemandé ou non.
	 */
	@GameTest(maxTicks = 300)
	public void connectorEjectArmsBeforeDestroying(GameTestHelper helper) {
		Line line = line(helper, true);
		ConnectorBlockEntity connector = line.connector();
		connector.setTransferMode(TransferMode.RECEIVE);
		ConveyorNetwork[] network = new ConveyorNetwork[1];
		helper.startSequence()
			.thenExecuteAfter(READY, () -> {
				network[0] = network(helper, CARGO);
				perform(helper, connector, "transfer_eject", ActionService.Result.OK);
				assertWaits(helper, line, network[0], ConnectorBlockEntity.STATUS_EJECT_ARMING, "clic sur Éjecter, même tick");
				helper.assertTrue(!connector.statusDetail().bad(), "attente, pas d'alerte");
			})
			.thenExecuteAfter(1, () -> {
				assertWaits(helper, line, network[0], ConnectorBlockEntity.STATUS_EJECT_ARMING, "tick suivant");
				perform(helper, connector, "transfer_normal", ActionService.Result.OK);
				helper.assertValueEqual(push(helper, network[0], new ItemStack(Items.COBBLESTONE, 10)).getCount(), 10, "Normal : tout attend");
			})
			.thenExecuteAfter(1, () -> {
				helper.assertValueEqual(connector.ejectedItems(), 0L, "deux changements rapides : rien détruit");
				perform(helper, connector, "transfer_eject", ActionService.Result.OK);
			})
			.thenExecuteAfter(ConnectorEject.ARM_TICKS / 2, () -> perform(helper, connector, "transfer_eject", ActionService.Result.NO_EFFECT))
			.thenExecuteAfter(ConnectorEject.ARM_TICKS - ConnectorEject.ARM_TICKS / 2 - 1,
				() -> assertWaits(helper, line, network[0], ConnectorBlockEntity.STATUS_EJECT_ARMING, "dernier tick du délai"))
			.thenExecuteAfter(1, () -> {
				assertEjects(helper, line, network[0], "délai passé");
				ServerLevel level = helper.getLevel();
				CompoundTag saved = connector.saveWithFullMetadata(level.registryAccess());
				try (ProblemReporter.ScopedCollector reporter = new ProblemReporter.ScopedCollector(SpaceCraft.LOGGER)) {
					connector.loadWithComponents(TagValueInput.create(reporter, level.registryAccess(), saved));
				}
				helper.assertValueEqual(connector.transferMode(), TransferMode.EJECT, "mode gardé");
				assertWaits(helper, line, network[0], ConnectorBlockEntity.STATUS_EJECT_ARMING, "relu");
				perform(helper, connector, "transfer_eject", ActionService.Result.NO_EFFECT);
				assertWaits(helper, line, network[0], ConnectorBlockEntity.STATUS_EJECT_ARMING, "relu, Éjecter redemandé");
			})
			.thenExecuteAfter(ConnectorEject.ARM_TICKS, () -> {
				assertEjects(helper, line, network[0], "relu, délai passé");
				helper.assertValueEqual(connector.transferMode(), TransferMode.EJECT, "mode toujours gardé");
				assertNothingOnGround(helper);
			})
			.thenSucceed();
	}

	/**
	 * Conteneur vide relié mais sous son seuil critique : le réseau ne peut rien y ranger, et rien n'est détruit pour autant ; l'état le
	 * nomme. Soudé, il reçoit ; plein, le trop-plein part.
	 */
	@GameTest(maxTicks = 140)
	public void connectorEjectWaitsForADamagedCargo(GameTestHelper helper) {
		Line line = line(helper, true);
		BlockPos damagedPos = CARGO.west();
		helper.setBlock(damagedPos, ModBlocks.SMALL_CARGO_CONTAINER);
		CargoContainerBlockEntity damaged = helper.getBlockEntity(damagedPos, CargoContainerBlockEntity.class);
		ConstructionDefinition def = ConstructionDefinitions.get(ModBlocks.SMALL_CARGO_CONTAINER);
		helper.assertTrue(def != null, "conteneur constructible");
		helper.startSequence()
			.thenExecuteAfter(READY, () -> {
				GridContext context = line.connector().gridContext();
				ConstructionService.set(context, helper.absolutePos(damagedPos), new ConstructionState(def.criticalUnit() + 1, def.criticalIntegrity() - 1.0F));
				helper.assertTrue(!damaged.isFunctional(), "conteneur sous son seuil critique");
				ConveyorNetwork network = network(helper, CARGO);
				helper.assertTrue(network.endpoints().contains(damaged), "toujours relié");
				assertWaits(helper, line, network, ConnectorBlockEntity.STATUS_EJECT_STORAGE, "conteneur abîmé");
				StatusDetail.Status status = line.connector().statusDetail();
				helper.assertTrue(status.bad(), "alerte");
				helper.assertValueEqual(status.argument(), ModBlocks.SMALL_CARGO_CONTAINER.getDescriptionId(), "bloc à souder");
				List<ItemStack> many = Collections.nCopies(80, new ItemStack(Items.COBBLESTONE, 64));
				helper.assertValueEqual(network.pushAll(many, null, null).stream().mapToInt(ItemStack::getCount).sum(), 80 * 64, "longue liste : tout attend");
				helper.assertValueEqual(network.simulatePush(many, null).stream().mapToInt(ItemStack::getCount).sum(), 80 * 64, "longue liste simulée");
				ConstructionService.set(context, helper.absolutePos(damagedPos), ConstructionRules.full(def));
				helper.assertTrue(damaged.isFunctional(), "conteneur soudé");
			})
			.thenExecuteAfter(2, () -> {
				ConveyorNetwork network = network(helper, CARGO);
				helper.assertValueEqual(push(helper, network, new ItemStack(Items.COBBLESTONE, 10)).getCount(), 0, "rangé");
				helper.assertValueEqual(TopologyTests.count(damaged, Items.COBBLESTONE), 10, "au conteneur soudé");
				helper.assertValueEqual(line.connector().ejectedItems(), 0L, "rien détruit");
				fill(damaged);
				assertEjects(helper, line, network, "conteneurs pleins");
				assertNothingOnGround(helper);
			})
			.thenSucceed();
	}

	/**
	 * Conteneur vide dans un chunk pas chargé, réseau reconstruit sans lui : l'éjection attend, et l'état dit pourquoi. Chunk revenu, il
	 * reçoit ; plein, le trop-plein part. Deux chunks du Nether propres à ce test, au-dessus de son plafond.
	 */
	@GameTest(maxTicks = 900)
	public void connectorEjectWaitsForAnUnloadedCargo(GameTestHelper helper) {
		ServerLevel nether = helper.getLevel().getServer().getLevel(Level.NETHER);
		helper.assertTrue(nether != null, "Nether absent");
		BlockPos farAt = new BlockPos(5296, 200, 5128);
		BlockPos nearAt = farAt.west(2);
		BlockPos connectorAt = farAt.west(3);
		long hidden = ChunkPos.pack(farAt.getX() >> 4, farAt.getZ() >> 4);
		helper.assertTrue(hidden != ChunkPos.pack(nearAt.getX() >> 4, nearAt.getZ() >> 4), "conteneurs dans deux chunks");
		StaticGridManager grids = StaticGridManager.get(nether);
		Runnable cleanup = () -> {
			TestHooks.setChunkHidden(Level.NETHER, hidden, false);
			grids.simulateChunkAccessibility(hidden, true);
			for (BlockPos pos : BlockPos.betweenClosed(connectorAt, farAt)) {
				if (nether.getBlockEntity(pos) instanceof CargoContainerBlockEntity cargo) {
					cargo.clearContent();
				}
				nether.setBlock(pos, Blocks.AIR.defaultBlockState(), Block.UPDATE_CLIENTS);
			}
			OrbitGameTests.forceNether(nether, Vec3.atCenterOf(farAt), false);
		};
		Line[] line = new Line[1];
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(OrbitGameTests.netherReady(nether, Vec3.atCenterOf(farAt)), "chunks du Nether prêts"))
			.thenExecute(StationPowerGameTests.guarded(() -> {
				nether.setBlock(farAt, ModBlocks.SMALL_CARGO_CONTAINER.defaultBlockState(), Block.UPDATE_ALL);
				nether.setBlock(farAt.west(), ModBlocks.CONVEYOR_TUBE.defaultBlockState(), Block.UPDATE_ALL);
				nether.setBlock(nearAt, ModBlocks.SMALL_CARGO_CONTAINER.defaultBlockState(), Block.UPDATE_ALL);
				nether.setBlock(connectorAt, DockingTests.connector(Direction.WEST), Block.UPDATE_ALL);
				line[0] = new Line((CargoContainerBlockEntity) nether.getBlockEntity(nearAt), (ConnectorBlockEntity) nether.getBlockEntity(connectorAt));
				fill(line[0].cargo());
				line[0].connector().setTransferMode(TransferMode.EJECT);
			}, cleanup))
			.thenExecuteAfter(READY, StationPowerGameTests.guarded(() -> {
				helper.assertTrue(grids.gridAt(nearAt).conveyorNetwork(nearAt).endpoints().contains(nether.getBlockEntity(farAt)), "conteneurs reliés");
				helper.assertValueEqual(statusKey(line[0].connector()), ConnectorBlockEntity.STATUS_EJECT_IDLE, "construction entière : prêt");
				TestHooks.setChunkHidden(Level.NETHER, hidden, true);
				grids.simulateChunkAccessibility(hidden, false);
			}, cleanup))
			.thenExecuteAfter(StaticGridManager.REBUILD_COOLDOWN + 2, StationPowerGameTests.guarded(() -> {
				helper.assertTrue(grids.gridAt(nearAt) != null && grids.gridAt(farAt) == null, "chunk caché : base partielle");
				assertWaits(helper, line[0], grids.gridAt(nearAt).conveyorNetwork(nearAt), ConnectorBlockEntity.STATUS_EJECT_UNLOADED, "conteneur pas chargé");
				helper.assertTrue(line[0].connector().statusDetail().bad(), "alerte");
				TestHooks.setChunkHidden(Level.NETHER, hidden, false);
				grids.simulateChunkAccessibility(hidden, true);
			}, cleanup))
			.thenExecuteAfter(StaticGridManager.REBUILD_COOLDOWN + 2, StationPowerGameTests.guarded(() -> {
				ConveyorNetwork network = grids.gridAt(nearAt).conveyorNetwork(nearAt);
				CargoContainerBlockEntity far = (CargoContainerBlockEntity) nether.getBlockEntity(farAt);
				helper.assertValueEqual(push(helper, network, new ItemStack(Items.COBBLESTONE, 10)).getCount(), 0, "chunk revenu : rangé");
				helper.assertValueEqual(TopologyTests.count(far, Items.COBBLESTONE), 10, "au conteneur revenu");
				helper.assertValueEqual(line[0].connector().ejectedItems(), 0L, "rien détruit");
				fill(far);
				assertEjects(helper, line[0], network, "conteneurs pleins");
				cleanup.run();
			}, cleanup))
			.thenSucceed();
	}

	/**
	 * Pièce articulée : ce que la tête d'un piston pousse est éjecté par la base, même construction. Tête pas chargée : l'éjection attend,
	 * un conteneur peut s'y trouver ; tête détruite : elle reprend.
	 */
	@GameTest(maxTicks = 300)
	public void connectorEjectWaitsForAnUnloadedArm(GameTestHelper helper) {
		JointBaseBlockEntity base = JointTests.worldBase(helper, new BlockPos(3, 1, 3), ModBlocks.PISTON, Direction.UP, 1);
		BlockPos cargoPos = new BlockPos(2, 1, 3);
		CargoContainerBlockEntity cargo = helper.getBlockEntity(cargoPos, CargoContainerBlockEntity.class);
		helper.setBlock(cargoPos.west(), DockingTests.connector(Direction.WEST));
		Line line = new Line(cargo, helper.getBlockEntity(cargoPos.west(), ConnectorBlockEntity.class));
		line.connector().setTransferMode(TransferMode.EJECT);
		ShipEntity[] head = new ShipEntity[1];
		helper.startSequence()
			.thenWaitUntil(() -> head[0] = StationPowerGameTests.formed(helper, base))
			.thenExecute(() -> {
				base.setAutoHead(false);
				JointTests.weldHead(head[0]);
				head[0].setBlockState(new BlockPos(1, 0, 0), ModBlocks.SMALL_CARGO_CONTAINER.defaultBlockState());
				fill(cargo);
			})
			.thenExecuteAfter(READY, () -> {
				CargoContainerBlockEntity arm = TopologyTests.hosted(helper, head[0], new BlockPos(1, 0, 0), CargoContainerBlockEntity.class);
				fill(arm);
				ConveyorNetwork fromArm = arm.gridContext().grid().conveyorNetwork(arm.gridPos());
				helper.assertTrue(fromArm != null && fromArm.endpoints().contains(cargo), "la tête et la base partagent leurs convoyeurs");
				assertEjects(helper, line, fromArm, "poussé par la tête");
				assertEjects(helper, line, network(helper, cargoPos), "poussé par la base");
				StationPowerGameTests.unload(helper, head[0]);
			})
			.thenExecuteAfter(3, () -> {
				helper.assertTrue(base.hasHead(), "la base attend sa tête");
				assertWaits(helper, line, network(helper, cargoPos), ConnectorBlockEntity.STATUS_EJECT_UNLOADED, "tête pas chargée");
				ShipRegistry.get(helper.getLevel().getServer()).remove(head[0].getUUID());
			})
			.thenExecuteAfter(3, () -> assertEjects(helper, line, network(helper, cargoPos), "tête détruite"))
			.thenSucceed();
	}

	/** Vaisseau garé contre {@code connector} (port vers l'est) : connecteur, conteneur, puis un second connecteur vers l'est. */
	private static ShipEntity visitor(GameTestHelper helper, BlockPos connector) {
		ShipEntity ship = DockingTests.spawn(helper, DockingTests.blocks(BlockPos.ZERO, DockingTests.connector(Direction.WEST), new BlockPos(1, 0, 0),
			ModBlocks.SMALL_CARGO_CONTAINER.defaultBlockState(), new BlockPos(2, 0, 0), DockingTests.connector(Direction.EAST)), connector.east());
		ship.setPose(new Vector3d(ship.getTransform().position()).add(0.25, 0.0, -0.1), ship.getTransform().rotation());
		return ship;
	}

	/**
	 * L'éjection ne franchit pas un amarrage : station et vaisseau amarré partagent leurs conteneurs, mais le trop-plein de l'un n'est
	 * jamais détruit par l'éjecteur de l'autre, dans aucun sens ; chacun garde le sien.
	 */
	@GameTest(environment = NO_GRAVITY, structure = TopologyTests.WIDE, maxTicks = 240)
	public void connectorEjectDoesNotCrossADocking(GameTestHelper helper) {
		BlockPos cargoPos = new BlockPos(4, 2, 5);
		BlockPos dock = cargoPos.east();
		helper.setBlock(cargoPos, ModBlocks.SMALL_CARGO_CONTAINER);
		helper.setBlock(dock, DockingTests.connector(Direction.EAST));
		helper.setBlock(cargoPos.west(), DockingTests.connector(Direction.WEST));
		Line station = new Line(helper.getBlockEntity(cargoPos, CargoContainerBlockEntity.class),
			helper.getBlockEntity(cargoPos.west(), ConnectorBlockEntity.class));
		fill(station.cargo());
		ShipEntity ship = visitor(helper, dock);
		Line visitor = new Line(TopologyTests.hosted(helper, ship, new BlockPos(1, 0, 0), CargoContainerBlockEntity.class),
			TopologyTests.hosted(helper, ship, new BlockPos(2, 0, 0), ConnectorBlockEntity.class));
		fill(visitor.cargo());
		visitor.connector().setTransferMode(TransferMode.EJECT);
		helper.startSequence()
			.thenExecuteAfter(3, () -> helper.assertValueEqual(DockingTests.docking(helper).lockForTests(null, helper.absolutePos(dock), ship, CONNECTOR_B),
				DockingService.LockResult.LOCKED, "verrouillage"))
			.thenExecuteAfter(READY, () -> {
				ConveyorNetwork fromStation = network(helper, cargoPos);
				ConveyorNetwork fromShip = ship.blockEntityHost().grid().conveyorNetwork(new BlockPos(1, 0, 0));
				helper.assertTrue(fromStation.endpoints().contains(visitor.cargo()) && fromStation.sameAs(fromShip), "conteneurs partagés");
				assertWaits(helper, visitor, fromStation, ConnectorBlockEntity.STATUS_EJECT_IDLE, "station vers l'éjecteur du vaisseau");
				assertEjects(helper, visitor, fromShip, "vaisseau vers le sien");
				visitor.connector().setTransferMode(TransferMode.NORMAL);
				station.connector().setTransferMode(TransferMode.EJECT);
			})
			.thenExecuteAfter(READY, () -> {
				ConveyorNetwork fromShip = ship.blockEntityHost().grid().conveyorNetwork(new BlockPos(1, 0, 0));
				assertWaits(helper, station, fromShip, ConnectorBlockEntity.STATUS_EJECT_IDLE, "vaisseau vers l'éjecteur de la station");
				assertEjects(helper, station, network(helper, cargoPos), "station vers le sien");
				assertNothingOnGround(helper);
				ship.discard();
			})
			.thenSucceed();
	}

	/**
	 * Trieur de la station vers son éjecteur : il vide les conteneurs de la station, jamais ceux du vaisseau amarré, qu'il voit pourtant à
	 * l'arrière.
	 */
	@GameTest(environment = NO_GRAVITY, structure = TopologyTests.WIDE, maxTicks = 240)
	public void connectorEjectSorterSparesTheDockedShip(GameTestHelper helper) {
		BlockPos cargoPos = new BlockPos(4, 2, 5);
		BlockPos dock = cargoPos.east();
		BlockPos sorterPos = cargoPos.west();
		helper.setBlock(cargoPos, ModBlocks.SMALL_CARGO_CONTAINER);
		helper.setBlock(dock, DockingTests.connector(Direction.EAST));
		Footprints.place(helper, ModBlocks.CONVEYOR_SORTER, sorterPos, ShapeOrientation.WEST_UP);
		ShipToolGameTests.placeBattery(helper, sorterPos.above());
		helper.setBlock(sorterPos.west(), DockingTests.connector(Direction.WEST));
		CargoContainerBlockEntity cargo = helper.getBlockEntity(cargoPos, CargoContainerBlockEntity.class);
		ConnectorBlockEntity eject = helper.getBlockEntity(sorterPos.west(), ConnectorBlockEntity.class);
		eject.setTransferMode(TransferMode.EJECT);
		ConveyorSorterBlockEntity sorter = helper.getBlockEntity(sorterPos, ConveyorSorterBlockEntity.class);
		sorter.setFilterSlot(0, new ItemStack(Items.COBBLESTONE));
		ShipEntity ship = visitor(helper, dock);
		CargoContainerBlockEntity shipCargo = TopologyTests.hosted(helper, ship, new BlockPos(1, 0, 0), CargoContainerBlockEntity.class);
		shipCargo.setItem(0, new ItemStack(Items.COBBLESTONE, 64));
		shipCargo.setItem(5, new ItemStack(Items.COBBLESTONE, 64));
		helper.startSequence()
			.thenExecuteAfter(3, () -> helper.assertValueEqual(DockingTests.docking(helper).lockForTests(null, helper.absolutePos(dock), ship, CONNECTOR_B),
				DockingService.LockResult.LOCKED, "verrouillage"))
			.thenExecuteAfter(3, () -> {
				helper.assertTrue(network(helper, cargoPos).endpoints().contains(shipCargo), "conteneur du vaisseau vu par le trieur");
				cargo.setItem(0, new ItemStack(Items.COBBLESTONE, 64));
				cargo.setItem(3, new ItemStack(Items.COBBLESTONE, 64));
			})
			.thenExecuteAfter(READY + 3 * BlockDefinitions.CONVEYOR_INTERVAL, () -> {
				helper.assertValueEqual(TopologyTests.count(cargo, Items.COBBLESTONE), 0, "conteneur de la station vidé");
				helper.assertValueEqual(TopologyTests.count(shipCargo, Items.COBBLESTONE), 128, "conteneur du vaisseau intact");
				helper.assertValueEqual(eject.ejectedItems(), 128L, "seulement ce qui est à la station");
				assertNothingOnGround(helper);
				ship.discard();
			})
			.thenSucceed();
	}

	/**
	 * Protection active : un connecteur sans propriétaire connu ne détruit pas ce qui est à quelqu'un, un conteneur sans propriétaire reçoit
	 * toujours ; le connecteur du même propriétaire éjecte, et ce qui n'est à personne peut toujours partir par un connecteur sans
	 * propriétaire.
	 */
	@GameTest(environment = TopologyTests.PROTECTION, maxTicks = 120)
	public void connectorEjectNeedsAnOwnerForOwnedItems(GameTestHelper helper) {
		Line line = line(helper, true);
		UUID owner = UUID.randomUUID();
		line.cargo().setPlacer(owner);
		line.connector().setPlacer(null);
		helper.startSequence()
			.thenExecuteAfter(READY, () -> {
				ConveyorNetwork network = network(helper, CARGO);
				ItemStack stack = new ItemStack(Items.COBBLESTONE, 10);
				helper.assertValueEqual(statusKey(line.connector()), ConnectorBlockEntity.STATUS_EJECT_IDLE, "connecteur prêt");
				helper.assertValueEqual(network.sinkRoom(line.cargo()), 0, "aucune place pour ce qui est à quelqu'un");
				helper.assertValueEqual(network.simulatePush(List.of(stack), null, line.cargo()).getFirst().getCount(), 10, "simulation");
				helper.assertValueEqual(network.push(stack, null, line.cargo()).getCount(), 10, "connecteur sans propriétaire : tout attend");
				helper.assertValueEqual(line.connector().ejectedItems(), 0L, "rien détruit");
				line.connector().setPlacer(owner);
				helper.assertValueEqual(network.simulatePush(List.of(stack), null, line.cargo()).getFirst().getCount(), 0, "simulation, même propriétaire");
				helper.assertValueEqual(network.push(stack, null, line.cargo()).getCount(), 0, "même propriétaire : éjecté");
				line.connector().setPlacer(null);
				line.cargo().setPlacer(null);
				helper.assertValueEqual(network.push(stack, null, line.cargo()).getCount(), 0, "personne des deux côtés : éjecté");
				line.cargo().setItem(0, ItemStack.EMPTY);
				line.connector().setPlacer(owner);
				helper.assertValueEqual(network.push(stack, null, line.connector()).getCount(), 0, "conteneur sans propriétaire : rangé, comme avant");
				helper.assertValueEqual(TopologyTests.count(line.cargo(), Items.COBBLESTONE), 10, "au conteneur");
				helper.assertValueEqual(line.connector().ejectedItems(), 20L, "deux éjections en tout");
			})
			.thenSucceed();
	}
}
