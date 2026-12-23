package com.spacecraft.test;

import static com.spacecraft.test.DockingTests.CONNECTOR_B;

import com.spacecraft.config.IntSetting;
import com.spacecraft.config.ServerSettings;
import com.spacecraft.content.block.ship.ConnectorBlock;
import com.spacecraft.content.blockentity.CargoContainerBlockEntity;
import com.spacecraft.content.blockentity.ship.ConnectorBlockEntity;
import com.spacecraft.content.blockentity.ship.ConnectorBlockEntity.TransferMode;
import com.spacecraft.core.definition.ConstructionDefinition;
import com.spacecraft.core.definition.ConstructionDefinitions;
import com.spacecraft.grid.GridContext;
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
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.attach.CarriedRules;
import com.spacecraft.ship.dock.ConnectorEject;
import com.spacecraft.ship.dock.DockingService;
import com.spacecraft.ship.storage.ShipBlockStorage;
import java.util.ArrayList;
import java.util.List;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3d;

/**
 * Connecteur en mode Éjecter (2026-12-16) : puits de dernier recours de son réseau. Objets devant le port, au sol comme dans l'espace
 * (vitesse du point de sortie plus 0,2 bloc par tick vers l'extérieur, jamais embarqués juste après) ; plafond des objets au sol et
 * fusion par tick ; débit borné ; les cargos d'abord ; rien verrouillé ni port bouché ; anciens modes intacts.
 */
public class ConnectorEjectGameTests {
	private static final String NO_GRAVITY = TopologyTests.NO_GRAVITY;
	private static final String SPACE = "spacecraft-test:natural_gravity_off";
	/** Ligne du monde : cargo, puis connecteur tourné vers l'est (port vers l'est, à l'air libre). */
	private static final BlockPos CARGO = new BlockPos(2, 2, 3);
	private static final BlockPos CONNECTOR = new BlockPos(3, 2, 3);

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

	/** Entités d'objets éjectées (étiquetées) dans la structure. */
	private static List<ItemEntity> ejected(GameTestHelper helper) {
		List<ItemEntity> found = new ArrayList<>();
		for (ItemEntity entity : helper.getLevel().getEntitiesOfClass(ItemEntity.class, helper.getBounds().inflate(4.0))) {
			if (entity.entityTags().contains(ConnectorEject.TAG)) {
				found.add(entity);
			}
		}
		return found;
	}

	private static int ejectedCount(GameTestHelper helper, Item item) {
		int total = 0;
		for (ItemEntity entity : ejected(helper)) {
			if (entity.getItem().is(item)) {
				total += entity.getItem().getCount();
			}
		}
		return total;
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

	/** Cargo plein : les objets sortent devant le port (aucun dans un bloc), étiquetés, total conservé ; états du connecteur. */
	@GameTest(maxTicks = 100)
	public void connectorEjectOnGround(GameTestHelper helper) {
		Line line = line(helper, true);
		helper.startSequence()
			.thenExecuteAfter(2, () -> {
				helper.assertValueEqual(statusKey(line.connector()), ConnectorBlockEntity.STATUS_EJECT_IDLE, "prêt, rien à éjecter");
				ItemStack rest = push(helper, network(helper, CARGO), new ItemStack(Items.COBBLESTONE, 20));
				helper.assertValueEqual(rest.getCount(), 0, "tout est éjecté");
				helper.assertValueEqual(statusKey(line.connector()), ConnectorBlockEntity.STATUS_EJECTING, "éjection en cours");
				helper.assertTrue(!line.connector().statusDetail().bad(), "pas d'alerte");
				for (ItemEntity entity : ejected(helper)) {
					helper.assertTrue(entity.getX() > helper.absolutePos(CONNECTOR).getX() + 1.0, "sortie devant le port : " + entity.position());
				}
			})
			.thenExecuteAfter(30, () -> {
				helper.assertValueEqual(ejectedCount(helper, Items.COBBLESTONE), 20, "vingt objets au sol");
				for (ItemEntity entity : ejected(helper)) {
					BlockPos at = entity.blockPosition();
					helper.assertTrue(helper.getLevel().getBlockState(at).getCollisionShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO).isEmpty(),
						"objet dans un bloc : " + entity.position());
					helper.assertTrue(entity.getX() > helper.absolutePos(CONNECTOR).getX() + 1.0, "devant le port : " + entity.position());
				}
				helper.assertValueEqual(TopologyTests.count(line.cargo(), Items.DIRT), 64 * line.cargo().getContainerSize(), "cargo inchangé");
			})
			.thenExecuteAfter(ConnectorEject.RECENT_TICKS + 1, () -> helper.assertValueEqual(statusKey(line.connector()),
				ConnectorBlockEntity.STATUS_EJECT_IDLE, "de nouveau au repos"))
			.thenSucceed();
	}

	// --- Dans l'espace ------------------------------------------------------------------------------

	/**
	 * Vaisseau lancé sans gravité naturelle, port vers l'arrière : vitesse des objets égale à la vitesse du point de sortie plus 0,2 bloc
	 * par tick vers l'extérieur (à la dispersion près) ; pas embarqués par le vaisseau ; hors de son volume au bout de 40 ticks.
	 */
	@GameTest(environment = SPACE, maxTicks = 100)
	public void connectorEjectInSpace(GameTestHelper helper) {
		ShipBlockStorage storage = DockingTests.blocks(BlockPos.ZERO, DockingTests.connector(Direction.WEST), new BlockPos(1, 0, 0),
			ModBlocks.SMALL_CARGO_CONTAINER.defaultBlockState());
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(2, 4, 3));
		CargoContainerBlockEntity cargo = TopologyTests.hosted(helper, ship, new BlockPos(1, 0, 0), CargoContainerBlockEntity.class);
		fill(cargo);
		ConnectorBlockEntity connector = TopologyTests.hosted(helper, ship, BlockPos.ZERO, ConnectorBlockEntity.class);
		connector.setTransferMode(TransferMode.EJECT);
		double speed = 1.5;
		List<ItemEntity> launched = new ArrayList<>();
		helper.startSequence()
			.thenExecuteAfter(2, () -> {
				ship.setVelocity(new Vector3d(speed, 0.0, 0.0));
				ConveyorNetwork network = ship.blockEntityHost().grid().conveyorNetwork(BlockPos.ZERO);
				helper.assertTrue(network != null, "réseau de bord");
				ItemStack rest = push(helper, network, new ItemStack(Items.COBBLESTONE, 12));
				helper.assertValueEqual(rest.getCount(), 0, "tout est éjecté");
				launched.addAll(ejected(helper));
				helper.assertTrue(!launched.isEmpty(), "objets éjectés");
				Vec3 expected = new Vec3(speed / 20.0 - ConnectorEject.EXIT_SPEED, 0.0, 0.0);
				for (ItemEntity entity : launched) {
					Vec3 velocity = entity.getDeltaMovement();
					helper.assertTrue(Math.abs(velocity.x - expected.x) <= 0.031 && Math.abs(velocity.y) <= 0.031 && Math.abs(velocity.z) <= 0.031,
						"vitesse " + velocity + ", attendue " + expected);
					helper.assertValueEqual(CarriedRules.eligibleKind(entity), CarriedRules.Kind.NONE, "objet frais jamais embarqué");
					helper.assertTrue(ConnectorEject.freshlyEjected(entity), "protégé");
				}
			})
			.thenExecuteAfter(40, () -> {
				AABB hull = ship.getBoundingBox().inflate(0.25);
				for (ItemEntity entity : launched) {
					helper.assertTrue(!entity.isRemoved(), "objet disparu");
					helper.assertTrue(!hull.intersects(entity.getBoundingBox()), "objet encore dans le volume du vaisseau : " + entity.position() + " / "
						+ hull);
				}
				ship.discard();
			})
			.thenSucceed();
	}

	// --- Plafond, fusion, débit ---------------------------------------------------------------------

	/**
	 * 24 objets au sol devant le port : plus rien n'est accepté (« trop d'objets »), rien perdu. Place libérée : deux poussées du même
	 * tick font une seule entité ; une pile de 64 poussée d'un coup : la réserve (32) en une entité ; des perles (piles de 16) : deux.
	 */
	@GameTest(maxTicks = 100)
	public void connectorEjectCapMerges(GameTestHelper helper) {
		Line line = line(helper, true);
		ServerLevel level = helper.getLevel();
		List<ItemEntity> crowd = new ArrayList<>();
		Vec3 exit = Vec3.atCenterOf(helper.absolutePos(CONNECTOR)).add(ConnectorEject.EXIT_DISTANCE, 0.0, 0.0);
		helper.startSequence()
			.thenExecuteAfter(2, () -> {
				// Cisailles : non empilables, les entités ne fusionnent pas entre elles.
				for (int i = 0; i < ConnectorEject.CROWD_LIMIT; i++) {
					ItemEntity shears = new ItemEntity(level, exit.x + 0.4 * (i % 4), exit.y - 1.0, exit.z - 1.0 + 0.4 * (i / 4), new ItemStack(Items.SHEARS),
						0.0, 0.0, 0.0);
					shears.setPickUpDelay(32_000);
					level.addFreshEntity(shears);
					crowd.add(shears);
				}
			})
			.thenExecuteAfter(1, () -> {
				ItemStack rest = push(helper, network(helper, CARGO), new ItemStack(Items.COBBLESTONE, 10));
				helper.assertValueEqual(rest.getCount(), 10, "plafond atteint : rien d'accepté");
				helper.assertValueEqual(line.connector().ejectCondition(), ConnectorEject.Condition.CROWDED, "trop d'objets");
				helper.assertValueEqual(statusKey(line.connector()), ConnectorBlockEntity.STATUS_EJECT_CROWDED, "état trop d'objets");
				helper.assertTrue(line.connector().statusDetail().bad(), "alerte");
				helper.assertValueEqual(ejected(helper).size(), 0, "aucune entité créée");
				crowd.forEach(ItemEntity::discard);
			})
			.thenExecuteAfter(1, () -> {
				ConveyorNetwork network = network(helper, CARGO);
				helper.assertValueEqual(push(helper, network, new ItemStack(Items.COBBLESTONE, 16)).getCount(), 0, "première poussée");
				helper.assertValueEqual(push(helper, network, new ItemStack(Items.COBBLESTONE, 16)).getCount(), 0, "seconde poussée du tick");
				List<ItemEntity> created = ejected(helper);
				helper.assertValueEqual(created.size(), 1, "une seule entité par sorte et par tick");
				helper.assertValueEqual(created.getFirst().getItem().getCount(), 32, "pile fusionnée");
				helper.assertValueEqual(push(helper, network, new ItemStack(Items.COBBLESTONE, 5)).getCount(), 5, "réserve vide");
				created.forEach(ItemEntity::discard);
			})
			.thenExecuteAfter(12, () -> {
				ConveyorNetwork network = network(helper, CARGO);
				helper.assertValueEqual(push(helper, network, new ItemStack(Items.COBBLESTONE, 64)).getCount(), 32, "64 d'un coup : la réserve passe");
				List<ItemEntity> created = ejected(helper);
				helper.assertValueEqual(created.size(), 1, "une entité");
				created.forEach(ItemEntity::discard);
			})
			.thenExecuteAfter(12, () -> {
				helper.assertValueEqual(push(helper, network(helper, CARGO), new ItemStack(Items.ENDER_PEARL, 16)).getCount(), 0, "perles");
				helper.assertValueEqual(push(helper, network(helper, CARGO), new ItemStack(Items.ENDER_PEARL, 16)).getCount(), 0, "perles encore");
				List<ItemEntity> created = ejected(helper);
				helper.assertValueEqual(created.size(), 2, "piles de 16 : deux entités");
				int pearls = 0;
				for (ItemEntity entity : created) {
					pearls += entity.getItem().getCount();
				}
				helper.assertValueEqual(pearls, 32, "rien perdu");
			})
			.thenSucceed();
	}

	/** Poussée continue pendant 100 ticks : au plus 32 + 64 × 5 objets éjectés, jamais plus de 32 par tick. */
	@GameTest(maxTicks = 160)
	public void connectorEjectRateLimited(GameTestHelper helper) {
		line(helper, true);
		int[] accepted = {0};
		int[] ticks = {0};
		int budget = (int) (ConnectorEject.BURST + ConnectorEject.ITEMS_PER_SECOND * 5);
		helper.startSequence()
			.thenExecuteAfter(2, () -> helper.onEachTick(() -> {
				if (ticks[0] >= 100) {
					return;
				}
				// Les objets éjectés sont retirés à chaque tick : seul le débit compte ici, pas le plafond au sol.
				ejected(helper).forEach(ItemEntity::discard);
				ItemStack rest = network(helper, CARGO).push(new ItemStack(Items.COBBLESTONE, 64), null);
				int now = 64 - rest.getCount();
				helper.assertTrue(now <= ConnectorEject.BURST, "plus que la réserve en un tick : " + now);
				accepted[0] += now;
				ticks[0]++;
			}))
			.thenWaitUntil(() -> helper.assertTrue(ticks[0] >= 100, "100 ticks"))
			.thenExecute(() -> {
				helper.assertTrue(accepted[0] <= budget, "débit dépassé : " + accepted[0] + " > " + budget);
				helper.assertTrue(accepted[0] >= budget - 8, "débit trop faible : " + accepted[0]);
				ejected(helper).forEach(ItemEntity::discard);
			})
			.thenSucceed();
	}

	/** Les cargos de l'avant se remplissent d'abord ; seul le trop-plein est éjecté, le reste rendu. */
	@GameTest(maxTicks = 60)
	public void connectorEjectIsLastResort(GameTestHelper helper) {
		Line line = line(helper, false);
		helper.startSequence()
			.thenExecuteAfter(2, () -> {
				ConveyorNetwork network = network(helper, CARGO);
				helper.assertValueEqual(push(helper, network, new ItemStack(Items.COBBLESTONE, 20)).getCount(), 0, "rangé");
				helper.assertValueEqual(TopologyTests.count(line.cargo(), Items.COBBLESTONE), 20, "au cargo");
				helper.assertValueEqual(ejected(helper).size(), 0, "rien éjecté tant que le cargo a de la place");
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
				ItemStack rest = push(helper, network, new ItemStack(Items.COBBLESTONE, 100));
				helper.assertValueEqual(TopologyTests.count(line.cargo(), Items.COBBLESTONE), 64, "le cargo d'abord");
				helper.assertValueEqual(ejectedCount(helper, Items.COBBLESTONE), 32, "trop-plein éjecté (réserve)");
				helper.assertValueEqual(rest.getCount(), 100 - 44 - 32, "reste rendu");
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
				helper.assertValueEqual(ejected(helper).size(), 0, "rien au sol");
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
				helper.assertValueEqual(ejected(helper).size(), 0, "rien au sol");
				ship.discard();
			})
			.thenSucceed();
	}

	// --- Revue du 2026-12-16 : plafond propre, durée de vie, réglage, port face à un connecteur ou à une coque --------------------

	/** Nom du réglage serveur du débit d'éjection (0 : mode Éjecter désactivé). */
	private static final String RATE_SETTING = "connectors.eject_items_per_second";
	/** Préfixe de l'étiquette horodatée d'un objet éjecté (heure de jeu de l'éjection). */
	private static final String STAMP_PREFIX = ConnectorEject.TAG + "_at:";
	/** Quarante sortes distinctes : des entités d'éjection qui ne fusionnent pas entre elles. */
	private static final List<Item> KINDS = List.of(Items.COBBLESTONE, Items.DIRT, Items.SAND, Items.GRAVEL, Items.ANDESITE, Items.DIORITE,
		Items.GRANITE, Items.DEEPSLATE, Items.COBBLED_DEEPSLATE, Items.TUFF, Items.CALCITE, Items.NETHERRACK, Items.END_STONE, Items.CLAY_BALL,
		Items.FLINT, Items.COAL, Items.CHARCOAL, Items.RAW_IRON, Items.RAW_COPPER, Items.RAW_GOLD, Items.IRON_INGOT, Items.COPPER_INGOT,
		Items.GOLD_INGOT, Items.REDSTONE, Items.LAPIS_LAZULI, Items.QUARTZ, Items.AMETHYST_SHARD, Items.STICK, Items.OAK_PLANKS,
		Items.SPRUCE_PLANKS, Items.BIRCH_PLANKS, Items.OAK_LOG, Items.BONE, Items.STRING, Items.FEATHER, Items.LEATHER, Items.PAPER, Items.WHEAT,
		Items.BREAD, Items.APPLE);

	private static int ejectedItems(GameTestHelper helper) {
		int total = 0;
		for (ItemEntity entity : ejected(helper)) {
			total += entity.getItem().getCount();
		}
		return total;
	}

	private static String conditionName(ConnectorBlockEntity connector) {
		return connector.ejectCondition().name();
	}

	/**
	 * Port en hauteur tourné vers le bas (revue I1) : les objets tombent loin du point de sortie, hors du cube de comptage autour du
	 * port. Une sorte nouvelle à chaque tick (aucune fusion entre entités) : le connecteur s'arrête quand {@value
	 * ConnectorEject#CROWD_LIMIT} de <em>ses</em> entités sont en vie (« Trop d'objets »), le réseau attend, rien n'est perdu.
	 */
	@GameTest(maxTicks = 120)
	public void connectorEjectCapsItsOwnItems(GameTestHelper helper) {
		// Sous le plafond de la structure (8 de haut) : la sortie est à 4,75 blocs du sol, hors du cube de comptage autour du port.
		BlockPos cargoPos = new BlockPos(3, 7, 3);
		BlockPos connectorPos = new BlockPos(3, 6, 3);
		helper.setBlock(cargoPos, ModBlocks.SMALL_CARGO_CONTAINER);
		helper.setBlock(connectorPos, DockingTests.connector(Direction.DOWN));
		fill(helper.getBlockEntity(cargoPos, CargoContainerBlockEntity.class));
		ConnectorBlockEntity connector = helper.getBlockEntity(connectorPos, ConnectorBlockEntity.class);
		connector.setTransferMode(TransferMode.EJECT);
		int[] accepted = {0};
		int[] ticks = {0};
		helper.startSequence()
			.thenExecuteAfter(2, () -> helper.onEachTick(() -> {
				if (ticks[0] >= 70) {
					return;
				}
				Item kind = KINDS.get(ticks[0] % KINDS.size());
				ItemStack rest = network(helper, cargoPos).push(new ItemStack(kind, 64), null);
				accepted[0] += 64 - rest.getCount();
				ticks[0]++;
			}))
			.thenWaitUntil(() -> helper.assertTrue(ticks[0] >= 70, "70 ticks"))
			.thenExecute(() -> {
				int alive = ejected(helper).size();
				helper.assertTrue(alive <= ConnectorEject.CROWD_LIMIT + 1, "entités éjectées en vie : " + alive + " (plafond "
					+ ConnectorEject.CROWD_LIMIT + ")");
				helper.assertValueEqual(conditionName(connector), "CROWDED", "plafond atteint");
				helper.assertValueEqual(statusKey(connector), ConnectorBlockEntity.STATUS_EJECT_CROWDED, "état trop d'objets");
				helper.assertValueEqual(ejectedItems(helper), accepted[0], "rien perdu : tout ce qui a été accepté est au sol");
				ejected(helper).forEach(ItemEntity::discard);
			})
			.thenSucceed();
	}

	/**
	 * Durée de vie (revue I1) : un objet éjecté porte l'heure de jeu de son éjection dans une étiquette ; il disparaît 60 s après,
	 * même si son âge vanilla dit le contraire (étiquette reculée à 59,5 s : retiré dans la seconde).
	 */
	@GameTest(maxTicks = 100)
	public void connectorEjectedItemsExpireAfterAMinute(GameTestHelper helper) {
		line(helper, true);
		List<ItemEntity> launched = new ArrayList<>();
		helper.startSequence()
			.thenExecuteAfter(2, () -> {
				helper.assertValueEqual(push(helper, network(helper, CARGO), new ItemStack(Items.COBBLESTONE, 5)).getCount(), 0, "éjecté");
				launched.addAll(ejected(helper));
				helper.assertValueEqual(launched.size(), 1, "une entité");
				ItemEntity item = launched.getFirst();
				long now = helper.getLevel().getGameTime();
				String stamp = item.entityTags().stream().filter(tag -> tag.startsWith(STAMP_PREFIX)).findFirst().orElse(null);
				helper.assertTrue(stamp != null, "étiquette horodatée absente : " + item.entityTags());
				helper.assertValueEqual(stamp, STAMP_PREFIX + now, "étiquette horodatée");
				helper.assertTrue(ConnectorEject.freshlyEjected(item), "protégé juste après l'éjection");
				item.removeTag(stamp);
				item.addTag(STAMP_PREFIX + (now - 1190));
				helper.assertTrue(!ConnectorEject.freshlyEjected(item), "plus protégé : l'heure compte, pas l'âge");
			})
			.thenWaitUntil(() -> helper.assertTrue(launched.getFirst().isRemoved(), "objet éjecté depuis 60 s encore là"))
			.thenSucceed();
	}

	/** Réglage serveur {@value #RATE_SETTING} : 0 désactive le mode Éjecter (état dédié), un débit plus haut élargit la réserve. */
	@GameTest(maxTicks = 60)
	public void connectorEjectRateSetting(GameTestHelper helper) {
		IntSetting setting = ServerSettings.find(RATE_SETTING);
		helper.assertTrue(setting != null, "réglage " + RATE_SETTING + " absent");
		helper.assertValueEqual(setting.defaultValue(), 64, "64 par seconde par défaut");
		helper.assertValueEqual(setting.min(), 0, "0 : désactivé");
		Line line = line(helper, true);
		helper.startSequence()
			.thenExecuteAfter(2, () -> {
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
				helper.assertValueEqual(ejectedCount(helper, Items.COBBLESTONE), 64, "rien perdu");
				ejected(helper).forEach(ItemEntity::discard);
			})
			.thenSucceed();
	}

	/**
	 * Connecteur Éjecter face à un connecteur prêt (revue I2) : l'éjection est suspendue (rien n'est jeté dans le connecteur d'en face),
	 * état dédié ; le reste attend à bord.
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
					"rien jeté vers le connecteur d'en face");
				helper.assertValueEqual(statusKey(station.connector()), "gui.spacecraft.connector.status.eject_docking", "état dédié");
				helper.assertTrue(station.connector().statusDetail().bad(), "alerte");
				helper.assertValueEqual(ejected(helper).size(), 0, "rien au sol");
				ship.discard();
			})
			.thenSucceed();
	}

	/** Point de sortie dans la coque d'un vaisseau garé devant le port (revue I2) : port obstrué, rien n'est jeté dans la coque. */
	@GameTest(environment = NO_GRAVITY, maxTicks = 60)
	public void connectorEjectBlockedByAShipHull(GameTestHelper helper) {
		Line station = line(helper, true);
		ShipEntity ship = DockingTests.spawn(helper, DockingTests.blocks(BlockPos.ZERO, ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState()),
			CONNECTOR.east());
		helper.startSequence()
			.thenExecuteAfter(3, () -> {
				helper.assertValueEqual(conditionName(station.connector()), "BLOCKED", "coque devant le port");
				helper.assertValueEqual(push(helper, network(helper, CARGO), new ItemStack(Items.COBBLESTONE, 10)).getCount(), 10,
					"rien jeté dans la coque");
				helper.assertValueEqual(statusKey(station.connector()), ConnectorBlockEntity.STATUS_EJECT_BLOCKED, "port obstrué");
				helper.assertValueEqual(ejected(helper).size(), 0, "rien au sol");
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
		helper.assertValueEqual(push(helper, network(helper, CARGO), new ItemStack(Items.COBBLESTONE, 10)).getCount(), 10, "rien jeté");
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
}
