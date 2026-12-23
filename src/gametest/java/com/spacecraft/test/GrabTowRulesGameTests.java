package com.spacecraft.test;

import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.content.blockentity.mech.JointBaseBlockEntity;
import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.grid.construction.MultiCellBlock;
import com.spacecraft.logic.ActionArg;
import com.spacecraft.logic.ActionService;
import com.spacecraft.logic.ActionSlot;
import com.spacecraft.logic.ActionTarget;
import com.spacecraft.logic.Agent;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.ship.attach.CarriedEntities;
import com.spacecraft.ship.attach.ServerShipAttachments;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipSettings;
import com.spacecraft.ship.control.PilotInput;
import com.spacecraft.ship.dock.DockLink;
import com.spacecraft.ship.dock.DockSettings;
import com.spacecraft.ship.dock.DockingService;
import com.spacecraft.ship.dock.GrabStrain;
import com.spacecraft.ship.dock.LocalTransform;
import com.spacecraft.ship.dock.ShipCluster;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.test.GrabTowGameTests.Grab;
import com.spacecraft.test.OwnershipGameTests.Cast;
import com.spacecraft.test.TestPlayers.Probe;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.joml.Vector3d;

/**
 * Remorquage par patin, règles issues de la revue du chantier « magnetic-tow » (P8_DESIGN §5.6) :
 * <ul>
 *   <li>C1 : la tête d'une articulation vers un autre vaisseau ne se saisit pas (son parent viendrait avec, hors de tout contrôle) ;
 *       saisir un vaisseau emporte ses têtes, dont les protections du monde sont vérifiées (centre de chacune) ; le pilote d'une
 *       tête du vaisseau saisi est prévenu et peut s'arracher.</li>
 *   <li>I1 : pas de contre-saisie (P des deux côtés au même tick, puis au tick suivant).</li>
 *   <li>I2 : un automate ({@code lock_toggle}) ne saisit jamais ; il pose un verrou à la main là où il le pouvait déjà, et ne
 *       libère pas une prise vue du pont saisi.</li>
 *   <li>I3 : protections du monde consultées aussi comme une casse ({@code PlayerBlockBreakEvents.BEFORE}).</li>
 *   <li>I4 : vaisseau occupé par un étranger saisi seulement avec le PvP (lot {@code grab_pvp_off}) ; épave vide, toujours.</li>
 *   <li>M4, M10 : groupe statique (pilote saisi sans commandes, arrachement possible), épave garée emportée par la commande du
 *       remorqueur, épave déjà saisie par un tiers.</li>
 * </ul>
 */
public class GrabTowRulesGameTests {
	private static final String PROTECTION = "spacecraft-test:ship_protection";
	private static final String PVP_OFF = "spacecraft-test:grab_pvp_off";
	private static final String BREAKAWAY_JOINT = "spacecraft-test:grab_breakaway_joint";
	private static final String BREAKAWAY_STATIC = "spacecraft-test:grab_breakaway_static";
	private static final String GRAB_JOINT = "message.spacecraft.dock.grab_joint";
	private static final String GRAB_CAPTIVE = "message.spacecraft.dock.grab_captive";
	private static final String GRAB_OCCUPIED = "message.spacecraft.dock.grab_occupied";
	private static final String GRAB_DOCKED = "message.spacecraft.dock.grab_docked";
	private static final String GRAB_PROTECTED = "message.spacecraft.dock.grab_protected";
	private static final String GRAB_HELD = "message.spacecraft.dock.grab_held";
	private static final String GRABBED = "message.spacecraft.dock.grabbed";
	/** Batterie (locale) du remorqueur et de l'épave des tests d'automate : à côté de leur poste. */
	private static final BlockPos TOW_BATTERY = new BlockPos(1, 1, 0);
	private static final BlockPos WRECK_BATTERY = new BlockPos(1, 1, 0);
	/** Plaque du vaisseau de B tournée vers le haut (contre-saisie), sous l'armure du remorqueur de A. */
	private static final BlockPos COUNTER_PLATE = new BlockPos(3, 0, 2);
	private static final BlockPos COUNTER_ARMOR = new BlockPos(1, 0, 0);
	/** Vaisseau à rotor (B) : origine, pont élargi en x = 3, plaque du remorqueur posée en (3, 1, 0) de ce vaisseau. */
	private static final BlockPos ROTOR_ORIGIN = new BlockPos(1, 1, 1);
	private static final BlockPos ROTOR_TOW_OFFSET = new BlockPos(3, 1, 0);
	/** Poste, batterie et propulseur ajoutés sur la tête (locaux, tête alignée sur sa base). */
	private static final BlockPos HEAD_SEAT = new BlockPos(0, 1, 0);
	private static final BlockPos HEAD_BATTERY = new BlockPos(0, 1, 1);
	private static final BlockPos HEAD_THRUSTER = new BlockPos(0, 1, -1);
	/** Poussée vers l'est (poste tourné vers le nord). */
	private static final PilotInput PUSH_EAST = new PilotInput(1.0F, 0.0F, 0.0F, 0.0F, 0.0F, 0.0F);
	private static final PilotInput FORWARD = new PilotInput(0.0F, 0.0F, 1.0F, 0.0F, 0.0F, 0.0F);

	/** « Mod de protection » de test : positions monde dont la casse est refusée à tous ({@code PlayerBlockBreakEvents.BEFORE}). */
	private static final Set<BlockPos> DENIED_BREAK = ConcurrentHashMap.newKeySet();

	static {
		PlayerBlockBreakEvents.BEFORE.register((level, player, pos, state, blockEntity) -> !DENIED_BREAK.contains(pos));
	}

	// --- Aides -----------------------------------------------------------------------------------------------------

	private static Cast cast(GameTestHelper helper) {
		return GrabTowGameTests.cast(helper);
	}

	private static BlockPos centerBlock(ShipEntity ship) {
		Vector3d center = new Vector3d(ship.getTransform().position());
		return BlockPos.containing(center.x, center.y, center.z);
	}

	/** Remorqueur ({@link GrabTowGameTests#towStorage}) avec une batterie chargée à côté du poste (automates). */
	private static ShipBlockStorage towWithBattery() {
		ShipBlockStorage storage = GrabTowGameTests.towStorage();
		storage.setBlockState(TOW_BATTERY, ModBlocks.BATTERY.defaultBlockState());
		return storage;
	}

	private static void charge(GameTestHelper helper, ShipEntity ship, BlockPos local) {
		TopologyTests.hosted(helper, ship, local, BatteryBlockEntity.class).setStored(BlockDefinitions.BATTERY.capacityMWh());
	}

	/** Action de grille {@code lock_toggle} lancée par la batterie {@code local} du vaisseau (minuterie, bouton, programme). */
	private static void gridLockToggle(GameTestHelper helper, ShipEntity ship, BlockPos local) {
		BatteryBlockEntity battery = TopologyTests.hosted(helper, ship, local, BatteryBlockEntity.class);
		ActionService.Result result = ActionService.perform(battery.gridContext(), new Agent.BlockAgent(battery),
			new ActionSlot(ActionTarget.GridRef.INSTANCE, "lock_toggle", ActionArg.NONE));
		helper.assertValueEqual(result, ActionService.Result.OK, "action de grille « lock_toggle »");
	}

	/** Le vaisseau porte-t-il un lien de patin côté patin ? */
	private static boolean carriesPad(ShipEntity ship) {
		return ship.dock().links().stream().anyMatch(link -> link.kind() == DockLink.Kind.GEAR && link.side() == DockLink.GearSide.PAD);
	}

	/** Propulseur atmosphérique monté en {@code mount} à bord d'un vaisseau existant (toutes ses cases). */
	private static void putThruster(ShipEntity ship, BlockPos mount, Direction nozzle) {
		BlockState state = AtmoThrusters.state(nozzle);
		ship.setBlockState(mount, state);
		for (MultiCellBlock.Cell cell : FootprintThrusters.block(AtmoThrusters.block()).secondaryCells(state, mount)) {
			ship.setBlockState(cell.pos(), cell.state());
		}
	}

	/** Vaisseau à rotor de B, tourné vers le haut, pont élargi en x = 3 (place du remorqueur) ; la tête apparaît au premier tick. */
	static ShipEntity rotorShip(GameTestHelper helper, Cast cast) {
		ShipEntity ship = JointTests.shipWithBase(helper, ROTOR_ORIGIN, ModBlocks.ROTOR, Direction.UP, 1, storage -> {
			for (int z = 0; z < 3; z++) {
				storage.setBlockState(new BlockPos(3, 0, z), DockingTests.armor());
			}
		});
		JointBaseBlockEntity base = JointTests.shipBase(helper, ship);
		cast.later(ship, () -> {
			JointTests.discardHead(helper, base);
			ship.discard();
		});
		ship.setOwner(cast.b.getUUID(), cast.b.getScoreboardName());
		return ship;
	}

	/** Remorqueur de A posé sur le pont élargi du vaisseau à rotor (plaque tournée vers le bas en (3, 1, 0) de ce vaisseau). */
	static ShipEntity towOnRotorShip(GameTestHelper helper, Cast cast) {
		ShipEntity tow = DockingTests.spawn(helper, GrabTowGameTests.towStorage(), ROTOR_ORIGIN.offset(ROTOR_TOW_OFFSET));
		cast.later(tow, tow::discard);
		tow.setOwner(cast.a.getUUID(), cast.a.getScoreboardName());
		tow.wakeUp();
		return tow;
	}

	static boolean aligned(ShipEntity head) {
		Quaterniond rotation = new Quaterniond(head.getTransform().rotation());
		return Math.abs(Math.abs(rotation.w) - 1.0) < 1.0e-6;
	}

	// --- C1 : têtes d'articulation ---------------------------------------------------------------------------------

	/**
	 * Tête d'un rotor du vaisseau Y de B, aucune zone protégée nulle part : P sur la tête ne la saisit pas (« monté sur l'articulation
	 * d'un autre vaisseau ») ; choix documenté de la revue : une tête ne se saisit jamais, son parent viendrait avec.
	 */
	@GameTest(environment = PROTECTION, maxTicks = 200)
	public void jointHeadCannotBeGrabbed(GameTestHelper helper) {
		Cast cast = cast(helper);
		ShipEntity parent = GrabTowGameTests.setup(helper, cast, () -> rotorShip(helper, cast));
		JointBaseBlockEntity base = JointTests.shipBase(helper, parent);
		ShipEntity[] tow = new ShipEntity[1];
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(JointTests.head(helper, base) != null, "tête du rotor pas encore là"))
			.thenExecute(cast.guard(helper, () -> {
				ShipEntity head = JointTests.requireHead(helper, base);
				helper.assertTrue(aligned(head), "tête tournée : " + head.getTransform().rotation());
				JointTests.weldHead(head);
				head.setBlockState(new BlockPos(0, 1, 0), DockingTests.armor());
				// Plaque du remorqueur juste au-dessus de l'armure posée sur la tête.
				Vec3 armor = head.getTransform().toWorld(Vec3.atCenterOf(new BlockPos(0, 1, 0)));
				ShipEntity spawned = DockingTests.spawn(helper, GrabTowGameTests.towStorage(), new BlockPos(6, 6, 6));
				cast.later(spawned, spawned::discard);
				Vector3d plate = new Vector3d(armor.x, armor.y + 1.0, armor.z).sub(0.5, 0.5, 0.5).add(spawned.getCenterOfMass());
				spawned.setPose(plate, new Quaterniond());
				spawned.setOwner(cast.a.getUUID(), cast.a.getScoreboardName());
				spawned.wakeUp();
				tow[0] = spawned;
				helper.assertValueEqual(spawned.trySeat(cast.a, GrabTowGameTests.TOW_SEAT), InteractionResult.SUCCESS, "A aux commandes du remorqueur");
			}))
			.thenWaitUntil(() -> helper.assertTrue(GrabTowGameTests.ready(tow[0]), "plaque pas encore au contact de la tête"))
			.thenExecute(() -> GrabTowGameTests.press(cast.a, tow[0]))
			.thenExecuteAfter(4, cast.last(helper, () -> {
				helper.assertTrue(!tow[0].dock().hasLinks(), "tête d'articulation saisie");
				helper.assertTrue(cast.a.shown(GRAB_JOINT), "A n'est pas prévenu : " + cast.a.overlays);
				cast.a.stopRiding();
			}))
			.thenSucceed();
	}

	/**
	 * Saisir le vaisseau Y de B emporte la tête de son rotor : centre de la tête dans une zone qui refuse la casse (Y et le bloc
	 * touché hors zone) : refus « zone protégée ». Zone levée : saisie ; groupe Y, tête et remorqueur ; A garde ses commandes
	 * (exemption 2.C1 étendue à la tête, vers le bas seulement) ; P libère.
	 */
	@GameTest(environment = PROTECTION, maxTicks = 200)
	public void grabbedShipCarriesItsHeadUnderItsClaims(GameTestHelper helper) {
		Cast cast = cast(helper);
		ShipEntity parent = GrabTowGameTests.setup(helper, cast, () -> rotorShip(helper, cast));
		JointBaseBlockEntity base = JointTests.shipBase(helper, parent);
		ShipEntity tow = GrabTowGameTests.setup(helper, cast, () -> towOnRotorShip(helper, cast));
		BlockPos[] claim = new BlockPos[1];
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(JointTests.head(helper, base) != null, "tête du rotor pas encore là"))
			.thenExecute(cast.guard(helper, () -> {
				ShipEntity head = JointTests.requireHead(helper, base);
				claim[0] = centerBlock(head);
				helper.assertTrue(!claim[0].equals(centerBlock(parent)), "centres de Y et de sa tête dans le même bloc");
				DENIED_BREAK.add(claim[0]);
				cast.later(claim, () -> DENIED_BREAK.remove(claim[0]));
				helper.assertValueEqual(tow.trySeat(cast.a, GrabTowGameTests.TOW_SEAT), InteractionResult.SUCCESS, "A aux commandes du remorqueur");
			}))
			.thenWaitUntil(() -> helper.assertTrue(GrabTowGameTests.ready(tow), "plaque pas encore au contact de Y"))
			.thenExecute(() -> GrabTowGameTests.press(cast.a, tow))
			.thenExecuteAfter(4, cast.guard(helper, () -> {
				helper.assertTrue(!tow.dock().hasLinks(), "Y saisi alors que sa tête est dans une zone protégée");
				helper.assertTrue(cast.a.shown(GRAB_PROTECTED), "A n'est pas prévenu : " + cast.a.overlays);
				DENIED_BREAK.remove(claim[0]);
				GrabTowGameTests.press(cast.a, tow);
			}))
			.thenWaitUntil(() -> helper.assertTrue(tow.dock().hasLinks(), "zone levée : A n'a pas saisi Y"))
			.thenExecuteAfter(2, cast.guard(helper, () -> {
				ShipEntity head = JointTests.requireHead(helper, base);
				DockLink pad = tow.dock().linkAt(DockLink.Kind.GEAR, GrabTowGameTests.PLATE);
				helper.assertTrue(pad != null && pad.mode() == DockLink.LockMode.GRAB, "lien du remorqueur : " + pad);
				ShipCluster cluster = DockingTests.cluster(tow);
				helper.assertTrue(cluster != null && cluster.isDynamic() && cluster.contains(parent) && cluster.contains(head), "groupe : " + cluster);
				helper.assertTrue(!DockingService.barredFromCommand(tow), "A privé de commandes par la tête du vaisseau saisi");
				GrabTowGameTests.press(cast.a, tow);
			}))
			.thenWaitUntil(() -> helper.assertTrue(!tow.dock().hasLinks() && !parent.dock().links().stream()
				.anyMatch(link -> link.kind() == DockLink.Kind.GEAR), "A n'a pas libéré Y"))
			.thenExecute(cast.last(helper, () -> cast.a.stopRiding()))
			.thenSucceed();
	}

	/**
	 * B est assis dans un poste bâti sur la tête du rotor de son vaisseau Y (batterie, propulseur qui pousse vers l'est) ; A saisit Y :
	 * B est prévenu (« saisi »), privé de commandes, et s'arrache en poussant de côté au-delà de la tenue (1 kN) après
	 * {@code BREAKAWAY_TICKS} à {@code BREAKAWAY_TICKS} + 5 ticks.
	 */
	@GameTest(environment = BREAKAWAY_JOINT, maxTicks = 300)
	public void pilotOnHeadOfGrabbedShipBreaksFree(GameTestHelper helper) {
		Cast cast = cast(helper);
		ShipEntity parent = GrabTowGameTests.setup(helper, cast, () -> rotorShip(helper, cast));
		JointBaseBlockEntity base = JointTests.shipBase(helper, parent);
		ShipEntity tow = GrabTowGameTests.setup(helper, cast, () -> towOnRotorShip(helper, cast));
		ShipEntity[] head = new ShipEntity[1];
		int[] ticks = new int[1];
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(JointTests.head(helper, base) != null, "tête du rotor pas encore là"))
			.thenExecute(cast.guard(helper, () -> {
				head[0] = JointTests.requireHead(helper, base);
				helper.assertTrue(aligned(head[0]), "tête tournée : " + head[0].getTransform().rotation());
				JointTests.weldHead(head[0]);
				head[0].setBlockState(HEAD_SEAT, GrabTowGameTests.facing(ModBlocks.PILOT_SEAT, Direction.NORTH));
				head[0].setBlockState(HEAD_BATTERY, ModBlocks.BATTERY.defaultBlockState());
				putThruster(head[0], HEAD_THRUSTER, Direction.WEST);
			}))
			.thenExecuteAfter(2, cast.guard(helper, () -> {
				charge(helper, head[0], HEAD_BATTERY);
				helper.assertValueEqual(head[0].trySeat(cast.b, HEAD_SEAT), InteractionResult.SUCCESS, "B aux commandes de la tête");
				helper.assertValueEqual(tow.trySeat(cast.a, GrabTowGameTests.TOW_SEAT), InteractionResult.SUCCESS, "A aux commandes du remorqueur");
			}))
			.thenWaitUntil(() -> helper.assertTrue(GrabTowGameTests.ready(tow), "plaque pas encore au contact de Y"))
			.thenExecute(() -> GrabTowGameTests.press(cast.a, tow))
			.thenWaitUntil(() -> helper.assertTrue(tow.dock().hasLinks(), "A n'a pas saisi Y"))
			.thenExecuteAfter(2, cast.guard(helper, () -> {
				helper.assertTrue(cast.b.shown(GRABBED), "B, sur la tête, n'est pas prévenu de la saisie : " + cast.b.overlays);
				helper.assertTrue(DockingService.barredFromCommand(head[0]), "B commande le groupe de A depuis la tête");
				GrabTowGameTests.assertOneThruster(helper, head[0], PUSH_EAST, GrabTowGameTests.expectedAtmoThrust(head[0]));
				DockSettings.GRAB_BREAK_FORCE_KN.set(1);
			}))
			.thenWaitUntil(() -> {
				if (tow.dock().hasLinks()) {
					GrabTowGameTests.pilot(cast.b, head[0], PUSH_EAST);
					ticks[0]++;
				}
				helper.assertTrue(!tow.dock().hasLinks() && !parent.dock().links().stream().anyMatch(link -> link.kind() == DockLink.Kind.GEAR),
					"prise pas encore cédée");
			})
			.thenExecute(cast.last(helper, () -> {
				helper.assertTrue(ticks[0] >= GrabStrain.BREAKAWAY_TICKS && ticks[0] <= GrabStrain.BREAKAWAY_TICKS + 5,
					"prise cédée après " + ticks[0] + " ticks de poussée");
				helper.assertTrue(cast.b.shown("message.spacecraft.dock.breakaway_progress"), "avancement pas montré à B : " + cast.b.overlays);
				helper.assertTrue(cast.b.shown("message.spacecraft.dock.broke_free"), "B n'est pas prévenu : " + cast.b.overlays);
				helper.assertTrue(cast.a.shown("message.spacecraft.dock.broke_free"), "A n'est pas prévenu : " + cast.a.overlays);
				cast.b.stopRiding();
				cast.a.stopRiding();
			}))
			.thenSucceed();
	}

	// --- I1 : contre-saisie ----------------------------------------------------------------------------------------

	/**
	 * Remorqueur TA de A posé sur le vaisseau TB de B ; la plaque de TB (tournée vers le haut) touche l'armure de TA. A et B appuient
	 * sur P au même tick (A d'abord) : seul TA saisit TB, B lit « vous êtes saisi » ; A garde ses commandes, B non. B rappuie au tick
	 * suivant : toujours pas de contre-saisie (« seul le remorqueur libère »). A libère.
	 */
	@GameTest(environment = PROTECTION, maxTicks = 200)
	public void noCounterGrabSameTickOrNext(GameTestHelper helper) {
		Cast cast = cast(helper);
		Grab grab = GrabTowGameTests.setup(helper, cast, () -> {
			ShipBlockStorage wreck = GrabTowGameTests.wreckStorage(false);
			wreck.setBlockState(COUNTER_PLATE, GrabTowGameTests.facing(ModBlocks.MAGNETIC_PLATE, Direction.UP));
			ShipEntity tb = DockingTests.spawn(helper, wreck, GrabTowGameTests.WRECK_ORIGIN);
			cast.later(tb, tb::discard);
			tb.setOwner(cast.b.getUUID(), cast.b.getScoreboardName());
			ShipBlockStorage towStorage = GrabTowGameTests.towStorage();
			towStorage.setBlockState(COUNTER_ARMOR, DockingTests.armor());
			ShipEntity ta = DockingTests.spawn(helper, towStorage, GrabTowGameTests.TOW_ORIGIN);
			cast.later(ta, ta::discard);
			ta.setOwner(cast.a.getUUID(), cast.a.getScoreboardName());
			ta.wakeUp();
			tb.wakeUp();
			return new Grab(ta, tb);
		});
		ShipEntity ta = grab.tow();
		ShipEntity tb = grab.wreck();
		helper.startSequence()
			.thenExecute(cast.guard(helper, () -> {
				helper.assertValueEqual(ta.trySeat(cast.a, GrabTowGameTests.TOW_SEAT), InteractionResult.SUCCESS, "A aux commandes de TA");
				helper.assertValueEqual(tb.trySeat(cast.b, GrabTowGameTests.WRECK_SEAT), InteractionResult.SUCCESS, "B aux commandes de TB");
			}))
			.thenWaitUntil(() -> helper.assertTrue(GrabTowGameTests.ready(ta) && GrabTowGameTests.ready(tb), "plaques pas encore au contact"))
			.thenExecuteAfter(ShipSettings.parkTicks + 5, cast.guard(helper, () -> {
				helper.assertTrue(GrabTowGameTests.free(grab), "verrouillage automatique entre deux équipages");
				GrabTowGameTests.press(cast.a, ta);
				GrabTowGameTests.press(cast.b, tb);
			}))
			.thenWaitUntil(() -> helper.assertTrue(ta.dock().hasLinks() || tb.dock().hasLinks(), "aucune saisie"))
			.thenExecuteAfter(2, cast.guard(helper, () -> {
				helper.assertTrue(carriesPad(ta) && !carriesPad(tb), "contre-saisie au même tick : TA " + ta.dock().links() + " / TB " + tb.dock().links());
				helper.assertValueEqual(tb.dock().links().size(), 1, "liens de TB");
				// Même tick : la prise de A vient d'être posée, B lit qu'il est saisi (« vous êtes saisi » si un autre contact restait à
				// trier, sinon « seul le remorqueur peut vous libérer »).
				helper.assertTrue(cast.b.shown(GRAB_CAPTIVE) || cast.b.shown(GRAB_HELD), "B n'est pas prévenu : " + cast.b.overlays);
				helper.assertTrue(!DockingService.barredFromCommand(ta), "A privé de commandes");
				helper.assertTrue(DockingService.barredFromCommand(tb), "B commande le groupe de A");
				cast.b.clearMessages();
				GrabTowGameTests.press(cast.b, tb);
			}))
			.thenExecuteAfter(4, cast.guard(helper, () -> {
				helper.assertTrue(carriesPad(ta) && !carriesPad(tb), "contre-saisie au tick suivant : TB " + tb.dock().links());
				helper.assertTrue(cast.b.shown(GRAB_HELD), "B n'est pas prévenu : " + cast.b.overlays);
				GrabTowGameTests.press(cast.a, ta);
			}))
			.thenWaitUntil(() -> helper.assertTrue(GrabTowGameTests.free(grab), "A n'a pas libéré TB"))
			.thenExecute(cast.last(helper, () -> {
				cast.a.stopRiding();
				cast.b.stopRiding();
			}))
			.thenSucceed();
	}

	/** Plaque de l'épave de B (locale), tournée vers l'est au bord du pont ; vaisseau libre d'un tiers (structure) juste devant. */
	private static final BlockPos CAPTIVE_PLATE = new BlockPos(5, 0, 2);
	private static final BlockPos THIRD_SHIP = new BlockPos(7, 1, 3);

	/**
	 * Seul cas que la règle « pas de contre-saisie » bloque à elle seule : l'épave de B, saisie par A, touche de sa plaque le vaisseau
	 * libre d'un tiers D ; B, assis dans son épave, appuie sur P : pas de saisie (« votre vaisseau est lui-même saisi »), une seule
	 * prise sur l'épave, rien sur le vaisseau de D.
	 */
	@GameTest(environment = PROTECTION, maxTicks = 200)
	public void captiveCannotGrabThirdShip(GameTestHelper helper) {
		Cast cast = cast(helper);
		Probe third = OwnershipGameTests.probe(helper, GameType.SURVIVAL, new BlockPos(0, 1, 7), TestPlayers.uniqueName("third"), false);
		cast.later(third, () -> TestPlayers.disconnect(helper, third));
		Grab grab = GrabTowGameTests.setup(helper, cast, () -> {
			ShipBlockStorage storage = GrabTowGameTests.wreckStorage(false);
			storage.setBlockState(CAPTIVE_PLATE, GrabTowGameTests.facing(ModBlocks.MAGNETIC_PLATE, Direction.EAST));
			ShipEntity wreck = DockingTests.spawn(helper, storage, GrabTowGameTests.WRECK_ORIGIN);
			cast.later(wreck, wreck::discard);
			wreck.setOwner(cast.b.getUUID(), cast.b.getScoreboardName());
			ShipEntity tow = DockingTests.spawn(helper, GrabTowGameTests.towStorage(), GrabTowGameTests.TOW_ORIGIN);
			cast.later(tow, tow::discard);
			tow.setOwner(cast.a.getUUID(), cast.a.getScoreboardName());
			tow.wakeUp();
			return new Grab(tow, wreck);
		});
		ShipEntity tow = grab.tow();
		ShipEntity wreck = grab.wreck();
		ShipEntity free = GrabTowGameTests.setup(helper, cast, () -> {
			ShipEntity ship = DockingTests.spawn(helper, DockingTests.blocks(BlockPos.ZERO, DockingTests.armor()), THIRD_SHIP);
			cast.later(ship, ship::discard);
			ship.setOwner(third.getUUID(), third.getScoreboardName());
			return ship;
		});
		helper.startSequence()
			.thenExecute(cast.guard(helper, () ->
				helper.assertValueEqual(tow.trySeat(cast.a, GrabTowGameTests.TOW_SEAT), InteractionResult.SUCCESS, "A aux commandes du remorqueur")))
			.thenWaitUntil(() -> helper.assertTrue(GrabTowGameTests.ready(tow), "plaque pas encore au contact de l'épave"))
			.thenExecute(() -> GrabTowGameTests.press(cast.a, tow))
			.thenWaitUntil(() -> helper.assertTrue(tow.dock().hasLinks(), "A n'a pas saisi l'épave"))
			.thenExecute(cast.guard(helper, () -> {
				GrabTowGameTests.assertGrabbed(helper, grab, DockLink.LockMode.GRAB);
				helper.assertValueEqual(wreck.trySeat(cast.b, GrabTowGameTests.WRECK_SEAT), InteractionResult.SUCCESS, "B aux commandes de son épave");
			}))
			.thenWaitUntil(() -> helper.assertTrue(GrabTowGameTests.ready(wreck), "plaque de l'épave pas au contact du vaisseau du tiers"))
			.thenExecute(() -> {
				cast.b.clearMessages();
				GrabTowGameTests.press(cast.b, wreck);
			})
			.thenExecuteAfter(4, cast.last(helper, () -> {
				helper.assertTrue(!free.dock().hasLinks(), "l'épave saisie a saisi le vaisseau du tiers : " + free.dock().links());
				helper.assertValueEqual(wreck.dock().links().size(), 1, "liens de l'épave");
				helper.assertTrue(cast.b.shown(GRAB_CAPTIVE), "B n'est pas prévenu : " + cast.b.overlays);
				cast.b.stopRiding();
				cast.a.stopRiding();
			}))
			.thenSucceed();
	}

	// --- I2 : automates ---------------------------------------------------------------------------------------------

	/**
	 * Minuterie ({@code lock_toggle} de la batterie du remorqueur, au nom de A) au-dessus de l'épave de B : pas de saisie. A saisit
	 * avec P ; l'automate de l'épave ({@code lock_toggle} côté pont, au nom de B) ne la libère pas ; A la libère avec P. Épave rendue
	 * publique : l'automate du remorqueur y pose un verrou à la main ({@code MANUAL}), comme avant.
	 */
	@GameTest(environment = PROTECTION, maxTicks = 240)
	public void automateNeverGrabs(GameTestHelper helper) {
		Cast cast = cast(helper);
		Grab grab = GrabTowGameTests.setup(helper, cast, () -> {
			ShipBlockStorage wreckStorage = GrabTowGameTests.wreckStorage(false);
			wreckStorage.setBlockState(WRECK_BATTERY, ModBlocks.BATTERY.defaultBlockState());
			ShipEntity wreck = DockingTests.spawn(helper, wreckStorage, GrabTowGameTests.WRECK_ORIGIN);
			cast.later(wreck, wreck::discard);
			wreck.setOwner(cast.b.getUUID(), cast.b.getScoreboardName());
			ShipEntity tow = DockingTests.spawn(helper, towWithBattery(), GrabTowGameTests.TOW_ORIGIN);
			cast.later(tow, tow::discard);
			tow.setOwner(cast.a.getUUID(), cast.a.getScoreboardName());
			charge(helper, wreck, WRECK_BATTERY);
			charge(helper, tow, TOW_BATTERY);
			tow.wakeUp();
			return new Grab(tow, wreck);
		});
		ShipEntity tow = grab.tow();
		ShipEntity wreck = grab.wreck();
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(GrabTowGameTests.ready(tow), "plaque pas encore au contact de l'épave"))
			.thenExecute(cast.guard(helper, () -> gridLockToggle(helper, tow, TOW_BATTERY)))
			.thenExecuteAfter(4, cast.guard(helper, () -> {
				helper.assertTrue(GrabTowGameTests.free(grab), "l'automate du remorqueur a saisi l'épave de B");
				helper.assertValueEqual(tow.trySeat(cast.a, GrabTowGameTests.TOW_SEAT), InteractionResult.SUCCESS, "A aux commandes du remorqueur");
				GrabTowGameTests.press(cast.a, tow);
			}))
			.thenWaitUntil(() -> helper.assertTrue(tow.dock().hasLinks(), "A n'a pas saisi l'épave"))
			.thenExecute(cast.guard(helper, () -> {
				GrabTowGameTests.assertGrabbed(helper, grab, DockLink.LockMode.GRAB);
				gridLockToggle(helper, wreck, WRECK_BATTERY);
			}))
			.thenExecuteAfter(4, cast.guard(helper, () -> {
				GrabTowGameTests.assertGrabbed(helper, grab, DockLink.LockMode.GRAB);
				GrabTowGameTests.press(cast.a, tow);
			}))
			.thenWaitUntil(() -> helper.assertTrue(GrabTowGameTests.free(grab), "A n'a pas libéré l'épave"))
			.thenExecute(cast.guard(helper, () -> {
				cast.a.stopRiding();
				wreck.setOwner(null, null);
			}))
			.thenWaitUntil(() -> helper.assertTrue(GrabTowGameTests.ready(tow), "plaque plus au contact de l'épave"))
			.thenExecute(cast.guard(helper, () -> gridLockToggle(helper, tow, TOW_BATTERY)))
			.thenWaitUntil(() -> helper.assertTrue(tow.dock().hasLinks(), "l'automate n'a pas verrouillé l'épave publique"))
			.thenExecute(cast.last(helper, () -> GrabTowGameTests.assertGrabbed(helper, grab, DockLink.LockMode.MANUAL)))
			.thenSucceed();
	}

	// --- I4 : vaisseau occupé ---------------------------------------------------------------------------------------

	/**
	 * PvP coupé (règle de jeu {@code pvp}) : B assis dans son épave, P de A ne la saisit pas (« occupé par un joueur hors de votre
	 * équipage ») ; B descend, debout dessus (attaché à la coque) : toujours pas ; B s'en va : l'épave vide se saisit. Un joueur
	 * n'est jamais « porté » par un vaisseau ({@code CarriedEntities} n'embarque ni joueur ni monture montée) : pas de troisième cas.
	 */
	@GameTest(environment = PVP_OFF, maxTicks = 200)
	public void occupiedWreckNeedsPvp(GameTestHelper helper) {
		Cast cast = cast(helper);
		Grab grab = GrabTowGameTests.setup(helper, cast, () -> GrabTowGameTests.spawn(helper, cast, cast.a, cast.b, false));
		ShipEntity tow = grab.tow();
		ShipEntity wreck = grab.wreck();
		helper.startSequence()
			.thenExecute(cast.guard(helper, () -> {
				helper.assertTrue(!helper.getLevel().isPvpAllowed(), "PvP actif dans le lot grab_pvp_off");
				helper.assertValueEqual(wreck.trySeat(cast.b, GrabTowGameTests.WRECK_SEAT), InteractionResult.SUCCESS, "B dans son épave");
				helper.assertValueEqual(tow.trySeat(cast.a, GrabTowGameTests.TOW_SEAT), InteractionResult.SUCCESS, "A aux commandes du remorqueur");
			}))
			.thenWaitUntil(() -> helper.assertTrue(GrabTowGameTests.ready(tow), "plaque pas encore au contact de l'épave"))
			.thenExecute(() -> GrabTowGameTests.press(cast.a, tow))
			.thenExecuteAfter(4, cast.guard(helper, () -> {
				helper.assertTrue(GrabTowGameTests.free(grab), "épave occupée saisie sans PvP");
				helper.assertTrue(cast.a.shown(GRAB_OCCUPIED), "A n'est pas prévenu : " + cast.a.overlays);
				cast.b.stopRiding();
				cast.a.clearMessages();
			}))
			// Descendu, B tient debout sur son épave (attaché à la coque) : toujours à bord.
			.thenWaitUntil(() -> helper.assertTrue(ServerShipAttachments.attachedTo(wreck).contains(cast.b) && wreck.seats().occupantIds().length == 0,
				"B pas debout sur son épave"))
			.thenExecute(() -> GrabTowGameTests.press(cast.a, tow))
			.thenExecuteAfter(4, cast.guard(helper, () -> {
				helper.assertTrue(GrabTowGameTests.free(grab), "épave saisie, B debout dessus, sans PvP");
				helper.assertTrue(cast.a.shown(GRAB_OCCUPIED), "A n'est pas prévenu : " + cast.a.overlays);
			}))
			// B la quitte (détaché, posé au sol à côté).
			.thenExecute(() -> {
				ServerShipAttachments.forceDetach(cast.b, ServerShipAttachments.Reason.SHIP_GONE, false);
				BlockPos away = helper.absolutePos(new BlockPos(0, 1, 7));
				cast.b.snapTo(away.getX() + 0.5, away.getY(), away.getZ() + 0.5, 0.0F, 0.0F);
			})
			.thenWaitUntil(() -> helper.assertTrue(ServerShipAttachments.attachedTo(wreck).isEmpty() && CarriedEntities.carriedBy(wreck).isEmpty()
				&& wreck.seats().occupantIds().length == 0 && GrabTowGameTests.ready(tow), "B encore à bord, ou plaque plus au contact"))
			.thenExecute(() -> GrabTowGameTests.press(cast.a, tow))
			.thenWaitUntil(() -> helper.assertTrue(tow.dock().hasLinks(), "épave vide pas saisie : " + cast.a.overlays + " ; attachés "
				+ ServerShipAttachments.attachedTo(wreck) + ", portés " + CarriedEntities.carriedBy(wreck) + ", B en " + cast.b.position()))
			.thenExecute(cast.last(helper, () -> {
				GrabTowGameTests.assertGrabbed(helper, grab, DockLink.LockMode.GRAB);
				cast.a.stopRiding();
			}))
			.thenSucceed();
	}

	/** PvP actif : B assis dans son épave, P de A la saisit, et B est prévenu (« saisi »). */
	@GameTest(environment = PROTECTION, maxTicks = 160)
	public void occupiedWreckGrabbedWithPvp(GameTestHelper helper) {
		Cast cast = cast(helper);
		Grab grab = GrabTowGameTests.setup(helper, cast, () -> GrabTowGameTests.spawn(helper, cast, cast.a, cast.b, false));
		ShipEntity tow = grab.tow();
		ShipEntity wreck = grab.wreck();
		helper.startSequence()
			.thenExecute(cast.guard(helper, () -> {
				helper.assertTrue(helper.getLevel().isPvpAllowed(), "PvP coupé dans le lot ship_protection");
				helper.assertValueEqual(wreck.trySeat(cast.b, GrabTowGameTests.WRECK_SEAT), InteractionResult.SUCCESS, "B dans son épave");
				helper.assertValueEqual(tow.trySeat(cast.a, GrabTowGameTests.TOW_SEAT), InteractionResult.SUCCESS, "A aux commandes du remorqueur");
			}))
			.thenWaitUntil(() -> helper.assertTrue(GrabTowGameTests.ready(tow), "plaque pas encore au contact de l'épave"))
			.thenExecute(() -> GrabTowGameTests.press(cast.a, tow))
			.thenWaitUntil(() -> helper.assertTrue(tow.dock().hasLinks(), "épave occupée pas saisie avec le PvP"))
			.thenExecute(cast.last(helper, () -> {
				GrabTowGameTests.assertGrabbed(helper, grab, DockLink.LockMode.GRAB);
				helper.assertTrue(cast.b.shown(GRABBED), "B n'est pas prévenu : " + cast.b.overlays);
				cast.a.stopRiding();
				cast.b.stopRiding();
			}))
			.thenSucceed();
	}

	// --- M10 : tiers, épave garée, groupe statique -------------------------------------------------------------------

	/** Épave de B saisie par A ; D (un troisième équipage) pose sa propre plaque dessus et appuie sur P : refusé, une seule prise. */
	@GameTest(environment = PROTECTION, maxTicks = 200)
	public void thirdPartyCannotTakeGrabbedWreck(GameTestHelper helper) {
		Cast cast = cast(helper);
		Probe third = OwnershipGameTests.probe(helper, GameType.SURVIVAL, new BlockPos(0, 1, 7), TestPlayers.uniqueName("third"), false);
		cast.later(third, () -> TestPlayers.disconnect(helper, third));
		Grab grab = GrabTowGameTests.setup(helper, cast, () -> GrabTowGameTests.spawn(helper, cast, cast.a, cast.b, false));
		ShipEntity tow = grab.tow();
		ShipEntity wreck = grab.wreck();
		ShipEntity other = GrabTowGameTests.setup(helper, cast, () -> {
			ShipEntity ship = DockingTests.spawn(helper, GrabTowGameTests.towStorage(), new BlockPos(5, 2, 5));
			cast.later(ship, ship::discard);
			ship.setOwner(third.getUUID(), third.getScoreboardName());
			ship.wakeUp();
			return ship;
		});
		helper.startSequence()
			.thenExecute(cast.guard(helper, () -> {
				helper.assertValueEqual(tow.trySeat(cast.a, GrabTowGameTests.TOW_SEAT), InteractionResult.SUCCESS, "A aux commandes du remorqueur");
				helper.assertValueEqual(other.trySeat(third, GrabTowGameTests.TOW_SEAT), InteractionResult.SUCCESS, "D aux commandes de son remorqueur");
			}))
			.thenWaitUntil(() -> helper.assertTrue(GrabTowGameTests.ready(tow) && GrabTowGameTests.ready(other), "plaques pas encore au contact"))
			.thenExecute(() -> GrabTowGameTests.press(cast.a, tow))
			.thenWaitUntil(() -> helper.assertTrue(tow.dock().hasLinks(), "A n'a pas saisi l'épave"))
			.thenExecuteAfter(2, () -> GrabTowGameTests.press(third, other))
			.thenExecuteAfter(4, cast.guard(helper, () -> {
				helper.assertTrue(!other.dock().hasLinks(), "D a pris l'épave déjà saisie par A");
				helper.assertValueEqual(wreck.dock().links().size(), 1, "liens de l'épave");
				helper.assertTrue(third.shown(GRAB_DOCKED), "D n'est pas prévenu : " + third.overlays);
				helper.assertValueEqual((int) third.overlays.stream().filter(message -> TestPlayers.hasKey(message, GRAB_DOCKED)).count(), 1,
					"refus répété dans le même appui : " + third.overlays);
				GrabTowGameTests.press(cast.a, tow);
			}))
			.thenWaitUntil(() -> helper.assertTrue(GrabTowGameTests.free(grab), "A n'a pas libéré l'épave"))
			.thenExecute(cast.last(helper, () -> {
				cast.a.stopRiding();
				third.stopRiding();
			}))
			.thenSucceed();
	}

	/**
	 * Épave garée de B saisie par A ; A pousse vers l'avant (propulseur du remorqueur) : le groupe part, l'épave n'est plus garée et
	 * suit le remorqueur à pose relative fixe.
	 */
	@GameTest(environment = PROTECTION, skyAccess = true, maxTicks = 200)
	public void parkedWreckFollowsTowCommand(GameTestHelper helper) {
		Cast cast = cast(helper);
		Grab grab = GrabTowGameTests.setup(helper, cast, () -> {
			ShipEntity wreck = DockingTests.spawn(helper, GrabTowGameTests.wreckStorage(false), GrabTowGameTests.WRECK_ORIGIN);
			cast.later(wreck, wreck::discard);
			wreck.setOwner(cast.b.getUUID(), cast.b.getScoreboardName());
			ShipBlockStorage storage = towWithBattery();
			AtmoThrusters.put(storage, new BlockPos(0, 1, 1), Direction.SOUTH);
			ShipEntity tow = DockingTests.spawn(helper, storage, GrabTowGameTests.TOW_ORIGIN);
			cast.later(tow, tow::discard);
			tow.setOwner(cast.a.getUUID(), cast.a.getScoreboardName());
			charge(helper, tow, TOW_BATTERY);
			wreck.setParked(true);
			tow.wakeUp();
			return new Grab(tow, wreck);
		});
		ShipEntity tow = grab.tow();
		ShipEntity wreck = grab.wreck();
		LocalTransform[] locked = new LocalTransform[1];
		double[] start = new double[1];
		helper.startSequence()
			.thenExecute(cast.guard(helper, () ->
				helper.assertValueEqual(tow.trySeat(cast.a, GrabTowGameTests.TOW_SEAT), InteractionResult.SUCCESS, "A aux commandes du remorqueur")))
			.thenWaitUntil(() -> helper.assertTrue(GrabTowGameTests.ready(tow), "plaque pas encore au contact de l'épave"))
			.thenExecute(cast.guard(helper, () -> {
				helper.assertTrue(wreck.isParked(), "épave pas garée");
				GrabTowGameTests.press(cast.a, tow);
			}))
			.thenWaitUntil(() -> helper.assertTrue(tow.dock().hasLinks(), "A n'a pas saisi l'épave"))
			.thenExecuteAfter(2, cast.guard(helper, () -> {
				locked[0] = DockingTests.relative(tow, wreck);
				start[0] = wreck.getTransform().position().z();
			}))
			.thenExecuteFor(20, () -> GrabTowGameTests.pilot(cast.a, tow, FORWARD))
			.thenExecute(cast.last(helper, () -> {
				helper.assertTrue(tow.dock().hasLinks() && wreck.dock().hasLinks(), "prise perdue");
				helper.assertTrue(!wreck.isParked(), "épave toujours garée");
				helper.assertTrue(wreck.getTransform().position().z() < start[0] - 0.1,
					"l'épave n'a pas suivi le remorqueur vers le nord : " + wreck.getTransform().position() + " (départ z = " + start[0] + ")");
				double deviation = DockingTests.deviation(DockingTests.relative(tow, wreck), locked[0]);
				helper.assertTrue(deviation < DockingTests.precision(wreck), "pose relative : écart " + deviation);
				cast.a.stopRiding();
			}))
			.thenSucceed();
	}

	/**
	 * Groupe statique (remorqueur ancré après la saisie, comme une grue de station) : B, assis dans son épave saisie, est privé de
	 * commandes (entrée remise à zéro, gâchette comprise), mais s'arrache en poussant au-delà de la tenue (1 kN).
	 */
	@GameTest(environment = BREAKAWAY_STATIC, skyAccess = true, maxTicks = 300)
	public void staticGroupCaptiveHasNoCommandsButBreaksFree(GameTestHelper helper) {
		Cast cast = cast(helper);
		Grab grab = GrabTowGameTests.setup(helper, cast, () -> GrabTowGameTests.spawnStruggle(helper, cast));
		ShipEntity tow = grab.tow();
		ShipEntity wreck = grab.wreck();
		int[] ticks = new int[1];
		GrabTowGameTests.grabFromBelow(helper, cast, grab)
			.thenExecute(cast.guard(helper, () -> {
				tow.setAnchored(true);
				DockingTests.docking(helper).markDirty();
			}))
			.thenWaitUntil(() -> {
				ShipCluster cluster = DockingTests.cluster(tow);
				helper.assertTrue(cluster != null && !cluster.isDynamic() && cluster.contains(wreck), "groupe pas statique : " + cluster);
			})
			.thenExecute(cast.guard(helper, () ->
				helper.assertValueEqual(wreck.trySeat(cast.b, GrabTowGameTests.strugglerSeat(helper, wreck)), InteractionResult.SUCCESS,
					"B aux commandes de son épave")))
			.thenExecute(() -> GrabTowGameTests.pilot(cast.b, wreck, GrabTowGameTests.PUSH_UP))
			.thenExecuteAfter(1, cast.guard(helper, () -> {
				helper.assertTrue(DockingService.barredFromCommand(wreck), "B commande dans le groupe statique de A");
				helper.assertTrue(wreck.control().inputAt(helper.getLevel().getGameTime()).isZero(), "entrée de B gardée");
				DockSettings.GRAB_BREAK_FORCE_KN.set(1);
			}))
			.thenWaitUntil(() -> {
				if (wreck.dock().hasLinks()) {
					GrabTowGameTests.pilot(cast.b, wreck, GrabTowGameTests.PUSH_UP);
					ticks[0]++;
				}
				helper.assertTrue(!wreck.dock().hasLinks() && !tow.dock().hasLinks(), "prise pas encore cédée");
			})
			.thenExecute(cast.last(helper, () -> {
				helper.assertTrue(ticks[0] >= GrabStrain.BREAKAWAY_TICKS && ticks[0] <= GrabStrain.BREAKAWAY_TICKS + 5,
					"prise cédée après " + ticks[0] + " ticks de poussée");
				tow.setAnchored(false);
				cast.b.stopRiding();
				cast.a.stopRiding();
			}))
			.thenSucceed();
	}
}
