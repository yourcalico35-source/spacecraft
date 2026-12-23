package com.spacecraft.test;

import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.content.blockentity.mech.JointBaseBlockEntity;
import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.logic.ActionArg;
import com.spacecraft.logic.ActionService;
import com.spacecraft.logic.ActionSlot;
import com.spacecraft.logic.ActionTarget;
import com.spacecraft.logic.Agent;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.assembly.MergeService;
import com.spacecraft.ship.assembly.ShipAssembler;
import com.spacecraft.ship.assembly.ShipOperationResult;
import com.spacecraft.ship.attach.CarriedEntities;
import com.spacecraft.ship.attach.ServerShipAttachments;
import com.spacecraft.ship.control.PilotInput;
import com.spacecraft.ship.dock.DockLink;
import com.spacecraft.ship.dock.DockSettings;
import com.spacecraft.ship.dock.DockingService;
import com.spacecraft.ship.dock.GrabStrain;
import com.spacecraft.ship.dock.ShipCluster;
import com.spacecraft.ship.joint.JointHeads;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.test.GrabTowGameTests.Grab;
import com.spacecraft.test.OwnershipGameTests.Cast;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.level.block.state.BlockState;
import org.joml.Quaterniond;
import org.joml.Vector3d;
import org.jspecify.annotations.Nullable;

/**
 * Remorquage par patin, contre-revue du chantier « magnetic-tow » (P8_DESIGN §5.6) : la prise tient sur ce qui a été vérifié au
 * moment de saisir, et sur rien d'autre.
 * <ul>
 *   <li>1 : la construction saisie ne grandit pas après coup sans contrôle : une tête libre alignée ne se rattache pas à une base
 *       du vaisseau saisi (tête automatique) ; la fusion d'une tête du vaisseau saisi libère la prise.</li>
 *   <li>2 : sans PvP, un joueur hors de l'équipage du remorqueur qui monte à bord après la saisie la relâche (sans délai de
 *       nouvelle saisie) ; avec le PvP, elle tient.</li>
 *   <li>3 : la tenue est celle de tous les patins de la construction du remorqueur (coque et tête de rotor), rompus ensemble.</li>
 *   <li>4 : un remorqueur piloté, membre endormi d'un groupe dont l'épave est le repère, est encore sondé : P saisit une seconde
 *       épave au lieu de lâcher la première.</li>
 *   <li>M1, M2 : un vaisseau saisi ne s'amarre pas tout seul ; la fusion du vaisseau saisi libère la prise, qu'il absorbe l'autre ou
 *       soit absorbé.</li>
 *   <li>Amarrage à la main : tant qu'il est saisi, le vaisseau ne s'amarre à aucun vaisseau hors de sa construction, même de son
 *       équipage : ni par connecteur (touche P du pilote saisi, action {@code lock_toggle} d'un automate), ni par patin.</li>
 *   <li>Contre-revue finale : une prise par construction tenue (détacher et rattacher un rotor du remorqueur ne remet pas
 *       l'arrachement à zéro) ; délai de nouvelle saisie pour chaque vaisseau du remorqueur (tête de rotor comprise) ; fusion de la
 *       tête d'un vaisseau public saisi.</li>
 * </ul>
 */
public class GrabTowHoldGameTests {
	private static final String PROTECTION = "spacecraft-test:ship_protection";
	private static final String PVP_OFF = "spacecraft-test:grab_pvp_off";
	private static final String BREAKAWAY_TOW = "spacecraft-test:grab_breakaway_tow";
	private static final String BREAKAWAY_TOGGLE = "spacecraft-test:grab_breakaway_toggle";
	private static final String BREAKAWAY_HEAD = "spacecraft-test:grab_breakaway_head";
	private static final String BROKE_FREE = "message.spacecraft.dock.broke_free";
	private static final String GRAB_NO_DOCK = "message.spacecraft.dock.grab_no_dock";
	/** Ticks de poussée sous la tenue sans que la prise cède. */
	private static final int HOLD_TICKS = 60;

	private static Cast cast(GameTestHelper helper) {
		return GrabTowGameTests.cast(helper);
	}

	private static BlockState merge(Direction facing) {
		return ModBlocks.MERGE_BLOCK.defaultBlockState().setValue(SEBlock.FACING, facing);
	}

	/** Pose {@code ship} pour que son coin local (0, 0, 0) soit au point local {@code corner} de {@code reference}, même orientation. */
	private static void placeAt(ShipEntity reference, Vector3d corner, ShipEntity ship) {
		Quaterniond rotation = new Quaterniond(reference.getTransform().rotation());
		Vector3d world = reference.getTransform().localToWorld(corner.x, corner.y, corner.z, new Vector3d());
		ship.setPose(rotation.transform(new Vector3d(ship.getCenterOfMass())).add(world), rotation);
	}

	/** Liens {@code GRAB} des deux côtés (plaque du remorqueur, pont de l'épave). */
	private static void assertHeld(GameTestHelper helper, Grab grab) {
		GrabTowGameTests.assertGrabbed(helper, grab, DockLink.LockMode.GRAB);
	}

	private static boolean hasGear(ShipEntity ship) {
		return ship.dock().links().stream().anyMatch(link -> link.kind() == DockLink.Kind.GEAR);
	}

	// --- 1 : la construction saisie ne grandit pas sans contrôle ------------------------------------------------------

	/**
	 * Tête du rotor du vaisseau Y de B détachée, restée alignée sur sa base (tête automatique coupée). A saisit Y. La base de Y ne
	 * rattache pas la tête libre (refus « droits ») : X serait emporté par A sans contrôle. A libère Y : la même tête se rattache.
	 */
	@GameTest(environment = PROTECTION, maxTicks = 240)
	public void freeHeadNotAttachedToGrabbedShip(GameTestHelper helper) {
		Cast cast = cast(helper);
		ShipEntity parent = GrabTowGameTests.setup(helper, cast, () -> GrabTowRulesGameTests.rotorShip(helper, cast));
		JointBaseBlockEntity base = JointTests.shipBase(helper, parent);
		ShipEntity tow = GrabTowGameTests.setup(helper, cast, () -> GrabTowRulesGameTests.towOnRotorShip(helper, cast));
		ShipEntity[] head = new ShipEntity[1];
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(JointTests.head(helper, base) != null, "tête du rotor pas encore là"))
			.thenExecute(cast.guard(helper, () -> {
				head[0] = JointTests.requireHead(helper, base);
				ShipEntity free = head[0];
				cast.later(free, free::discard);
				free.setOwner(cast.b.getUUID(), cast.b.getScoreboardName());
				base.setAutoHead(false);
				helper.assertTrue(JointHeads.detach(base, base.gridContext(), "test"), "tête détachée");
			}))
			.thenWaitUntil(() -> helper.assertTrue(!base.hasHead() && head[0].dock().links().isEmpty() && DockingTests.cluster(parent) == null,
				"tête pas encore libre"))
			.thenExecute(cast.guard(helper, () ->
				helper.assertValueEqual(tow.trySeat(cast.a, GrabTowGameTests.TOW_SEAT), InteractionResult.SUCCESS, "A aux commandes du remorqueur")))
			.thenWaitUntil(() -> helper.assertTrue(GrabTowGameTests.ready(tow), "plaque pas encore au contact de Y"))
			.thenExecute(() -> GrabTowGameTests.press(cast.a, tow))
			.thenWaitUntil(() -> helper.assertTrue(tow.dock().hasLinks(), "A n'a pas saisi Y"))
			.thenExecuteAfter(2, cast.guard(helper, () -> {
				DockLink pad = tow.dock().linkAt(DockLink.Kind.GEAR, GrabTowGameTests.PLATE);
				helper.assertTrue(pad != null && pad.mode() == DockLink.LockMode.GRAB, "lien du remorqueur : " + pad);
				helper.assertValueEqual(JointHeads.attachAlignedResult(base, base.gridContext()), JointHeads.Result.DENIED,
					"tête libre rattachée au vaisseau saisi");
				helper.assertTrue(!base.hasHead() && head[0].dock().links().isEmpty(), "tête rattachée au vaisseau saisi");
				GrabTowGameTests.press(cast.a, tow);
			}))
			.thenWaitUntil(() -> helper.assertTrue(!tow.dock().hasLinks() && !hasGear(parent), "A n'a pas libéré Y"))
			.thenExecuteAfter(2, cast.last(helper, () -> {
				helper.assertValueEqual(JointHeads.attachAlignedResult(base, base.gridContext()), JointHeads.Result.ATTACHED,
					"Y libéré : la tête libre ne se rattache pas");
				cast.a.stopRiding();
			}))
			.thenSucceed();
	}

	/** Bloc de fusion posé sur la tête du rotor (local de la tête), tourné vers le haut. */
	private static final BlockPos HEAD_MERGE = new BlockPos(0, 1, 0);

	/**
	 * A saisit Y (vaisseau à rotor de B) ; la tête du rotor porte un bloc de fusion tourné vers le haut. Un vaisseau X de B (bloc de
	 * fusion tourné vers le bas) l'absorbe : X devient la tête du rotor de Y. La prise de A est relâchée (X n'a jamais été vérifié).
	 */
	@GameTest(environment = PROTECTION, maxTicks = 240)
	public void headMergeReleasesGrab(GameTestHelper helper) {
		Cast cast = cast(helper);
		ShipEntity parent = GrabTowGameTests.setup(helper, cast, () -> GrabTowRulesGameTests.rotorShip(helper, cast));
		JointBaseBlockEntity base = JointTests.shipBase(helper, parent);
		ShipEntity tow = GrabTowGameTests.setup(helper, cast, () -> GrabTowRulesGameTests.towOnRotorShip(helper, cast));
		ShipEntity[] head = new ShipEntity[1];
		ShipEntity[] other = new ShipEntity[1];
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(JointTests.head(helper, base) != null, "tête du rotor pas encore là"))
			.thenExecute(cast.guard(helper, () -> {
				head[0] = JointTests.requireHead(helper, base);
				helper.assertTrue(GrabTowRulesGameTests.aligned(head[0]), "tête tournée : " + head[0].getTransform().rotation());
				JointTests.weldHead(head[0]);
				head[0].setOwner(cast.b.getUUID(), cast.b.getScoreboardName());
				head[0].setBlockState(HEAD_MERGE, merge(Direction.UP));
				helper.assertValueEqual(tow.trySeat(cast.a, GrabTowGameTests.TOW_SEAT), InteractionResult.SUCCESS, "A aux commandes du remorqueur");
			}))
			.thenWaitUntil(() -> helper.assertTrue(GrabTowGameTests.ready(tow), "plaque pas encore au contact de Y"))
			.thenExecute(() -> GrabTowGameTests.press(cast.a, tow))
			.thenWaitUntil(() -> helper.assertTrue(tow.dock().hasLinks(), "A n'a pas saisi Y"))
			.thenExecuteAfter(2, cast.guard(helper, () -> {
				ShipCluster cluster = DockingTests.cluster(tow);
				helper.assertTrue(cluster != null && cluster.contains(parent) && cluster.contains(head[0]), "groupe : " + cluster);
				ShipEntity x = DockingTests.spawn(helper, DockingTests.blocks(BlockPos.ZERO, merge(Direction.DOWN), new BlockPos(0, 1, 0),
					DockingTests.armor()), new BlockPos(6, 6, 6));
				cast.later(x, x::discard);
				x.setOwner(cast.b.getUUID(), cast.b.getScoreboardName());
				other[0] = x;
				// Bloc de fusion de X juste au-dessus de celui de la tête, puis fusion dans le même tick (X survit).
				placeAt(head[0], new Vector3d(0.0, 2.0, 0.0), x);
				helper.assertValueEqual(MergeService.merge(x, BlockPos.ZERO, head[0], HEAD_MERGE), MergeService.Result.MERGED, "fusion de la tête dans X");
			}))
			.thenExecuteAfter(2, cast.last(helper, () -> {
				helper.assertTrue(head[0].isRemoved(), "tête pas absorbée");
				helper.assertTrue(other[0].dock().links().stream().anyMatch(link -> link.kind() == DockLink.Kind.JOINT), "X pas devenu la tête de Y");
				helper.assertTrue(!tow.dock().hasLinks() && !hasGear(parent), "Y toujours saisi alors que X, jamais vérifié, est devenu sa tête : "
					+ tow.dock().links());
				cast.a.stopRiding();
			}))
			.thenSucceed();
	}

	/**
	 * Contre-revue finale, M2 : comme {@link #headMergeReleasesGrab}, mais Y est public (sa tête reste à B) : A saisit Y (la tête de
	 * B est d'un autre équipage) ; X de B absorbe la tête. La prise est relâchée même si Y, public, passe pour allié de tous.
	 */
	@GameTest(environment = PROTECTION, maxTicks = 240)
	public void publicHullHeadMergeReleasesGrab(GameTestHelper helper) {
		Cast cast = cast(helper);
		ShipEntity parent = GrabTowGameTests.setup(helper, cast, () -> {
			ShipEntity ship = GrabTowRulesGameTests.rotorShip(helper, cast);
			ship.setOwner(null, null);
			return ship;
		});
		JointBaseBlockEntity base = JointTests.shipBase(helper, parent);
		ShipEntity tow = GrabTowGameTests.setup(helper, cast, () -> GrabTowRulesGameTests.towOnRotorShip(helper, cast));
		ShipEntity[] head = new ShipEntity[1];
		ShipEntity[] other = new ShipEntity[1];
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(JointTests.head(helper, base) != null, "tête du rotor pas encore là"))
			.thenExecute(cast.guard(helper, () -> {
				head[0] = JointTests.requireHead(helper, base);
				helper.assertTrue(GrabTowRulesGameTests.aligned(head[0]), "tête tournée : " + head[0].getTransform().rotation());
				JointTests.weldHead(head[0]);
				head[0].setOwner(cast.b.getUUID(), cast.b.getScoreboardName());
				head[0].setBlockState(HEAD_MERGE, merge(Direction.UP));
				helper.assertValueEqual(tow.trySeat(cast.a, GrabTowGameTests.TOW_SEAT), InteractionResult.SUCCESS, "A aux commandes du remorqueur");
			}))
			.thenWaitUntil(() -> helper.assertTrue(GrabTowGameTests.ready(tow), "plaque pas encore au contact de Y"))
			.thenExecute(() -> GrabTowGameTests.press(cast.a, tow))
			.thenWaitUntil(() -> helper.assertTrue(tow.dock().hasLinks(), "A n'a pas saisi Y"))
			.thenExecuteAfter(2, cast.guard(helper, () -> {
				DockLink pad = tow.dock().linkAt(DockLink.Kind.GEAR, GrabTowGameTests.PLATE);
				helper.assertTrue(pad != null && pad.mode() == DockLink.LockMode.GRAB, "lien du remorqueur (Y public, tête de B) : " + pad);
				ShipEntity x = DockingTests.spawn(helper, DockingTests.blocks(BlockPos.ZERO, merge(Direction.DOWN), new BlockPos(0, 1, 0),
					DockingTests.armor()), new BlockPos(6, 6, 6));
				cast.later(x, x::discard);
				x.setOwner(cast.b.getUUID(), cast.b.getScoreboardName());
				other[0] = x;
				placeAt(head[0], new Vector3d(0.0, 2.0, 0.0), x);
				helper.assertValueEqual(MergeService.merge(x, BlockPos.ZERO, head[0], HEAD_MERGE), MergeService.Result.MERGED, "fusion de la tête dans X");
			}))
			.thenExecuteAfter(2, cast.last(helper, () -> {
				helper.assertTrue(head[0].isRemoved(), "tête pas absorbée");
				helper.assertTrue(other[0].dock().links().stream().anyMatch(link -> link.kind() == DockLink.Kind.JOINT), "X pas devenu la tête de Y");
				helper.assertTrue(!tow.dock().hasLinks() && !hasGear(parent), "Y public toujours saisi alors que X, jamais vérifié, est devenu sa "
					+ "tête : " + tow.dock().links());
				cast.a.stopRiding();
			}))
			.thenSucceed();
	}

	// --- 2 : occupants sans PvP ------------------------------------------------------------------------------------

	/**
	 * PvP coupé : A saisit l'épave vide de B ; B s'assoit dedans : la prise est relâchée (« arraché » aux deux), sans délai de nouvelle
	 * saisie : B parti, P de A la saisit aussitôt.
	 */
	@GameTest(environment = PVP_OFF, maxTicks = 300)
	public void strangerBoardingWithoutPvpReleasesGrab(GameTestHelper helper) {
		Cast cast = cast(helper);
		Grab grab = GrabTowGameTests.setup(helper, cast, () -> GrabTowGameTests.spawn(helper, cast, cast.a, cast.b, false));
		ShipEntity tow = grab.tow();
		ShipEntity wreck = grab.wreck();
		helper.startSequence()
			.thenExecute(cast.guard(helper, () -> {
				helper.assertTrue(!helper.getLevel().isPvpAllowed(), "PvP actif dans le lot grab_pvp_off");
				helper.assertValueEqual(tow.trySeat(cast.a, GrabTowGameTests.TOW_SEAT), InteractionResult.SUCCESS, "A aux commandes du remorqueur");
			}))
			.thenWaitUntil(() -> helper.assertTrue(GrabTowGameTests.ready(tow), "plaque pas encore au contact de l'épave"))
			.thenExecute(() -> GrabTowGameTests.press(cast.a, tow))
			.thenWaitUntil(() -> helper.assertTrue(tow.dock().hasLinks(), "épave vide pas saisie"))
			.thenExecute(cast.guard(helper, () -> {
				assertHeld(helper, grab);
				helper.assertValueEqual(wreck.trySeat(cast.b, GrabTowGameTests.WRECK_SEAT), InteractionResult.SUCCESS, "B monte dans son épave saisie");
			}))
			.thenWaitUntil(() -> helper.assertTrue(GrabTowGameTests.free(grab), "B à bord sans PvP : prise gardée"))
			.thenExecute(cast.guard(helper, () -> {
				helper.assertTrue(cast.b.shown(BROKE_FREE), "B n'est pas prévenu : " + cast.b.overlays);
				helper.assertTrue(cast.a.shown(BROKE_FREE), "A n'est pas prévenu : " + cast.a.overlays);
				cast.b.stopRiding();
			}))
			.thenExecuteAfter(2, () -> {
				ServerShipAttachments.forceDetach(cast.b, ServerShipAttachments.Reason.SHIP_GONE, false);
				BlockPos away = helper.absolutePos(new BlockPos(0, 1, 7));
				cast.b.snapTo(away.getX() + 0.5, away.getY(), away.getZ() + 0.5, 0.0F, 0.0F);
			})
			.thenWaitUntil(() -> helper.assertTrue(ServerShipAttachments.attachedTo(wreck).isEmpty() && CarriedEntities.carriedBy(wreck).isEmpty()
				&& wreck.seats().occupantIds().length == 0 && GrabTowGameTests.ready(tow), "B encore à bord, ou plaque plus au contact"))
			.thenExecute(() -> {
				cast.a.clearMessages();
				GrabTowGameTests.press(cast.a, tow);
			})
			.thenWaitUntil(() -> helper.assertTrue(tow.dock().hasLinks(), "B parti : épave pas ressaisie : " + cast.a.overlays))
			.thenExecute(cast.last(helper, () -> {
				assertHeld(helper, grab);
				helper.assertTrue(!cast.a.shown("message.spacecraft.dock.grab_too_soon"), "délai de nouvelle saisie après un départ : " + cast.a.overlays);
				cast.a.stopRiding();
			}))
			.thenSucceed();
	}

	/** PvP actif : A saisit l'épave vide de B ; B s'assoit dedans : la prise tient. */
	@GameTest(environment = PROTECTION, maxTicks = 200)
	public void strangerBoardingWithPvpKeepsGrab(GameTestHelper helper) {
		Cast cast = cast(helper);
		Grab grab = GrabTowGameTests.setup(helper, cast, () -> GrabTowGameTests.spawn(helper, cast, cast.a, cast.b, false));
		ShipEntity tow = grab.tow();
		ShipEntity wreck = grab.wreck();
		helper.startSequence()
			.thenExecute(cast.guard(helper, () -> {
				helper.assertTrue(helper.getLevel().isPvpAllowed(), "PvP coupé dans le lot ship_protection");
				helper.assertValueEqual(tow.trySeat(cast.a, GrabTowGameTests.TOW_SEAT), InteractionResult.SUCCESS, "A aux commandes du remorqueur");
			}))
			.thenWaitUntil(() -> helper.assertTrue(GrabTowGameTests.ready(tow), "plaque pas encore au contact de l'épave"))
			.thenExecute(() -> GrabTowGameTests.press(cast.a, tow))
			.thenWaitUntil(() -> helper.assertTrue(tow.dock().hasLinks(), "épave vide pas saisie"))
			.thenExecute(cast.guard(helper, () ->
				helper.assertValueEqual(wreck.trySeat(cast.b, GrabTowGameTests.WRECK_SEAT), InteractionResult.SUCCESS, "B monte dans son épave saisie")))
			.thenExecuteFor(20, cast.guard(helper, () -> helper.assertTrue(!GrabTowGameTests.free(grab), "prise relâchée avec le PvP")))
			.thenExecute(cast.last(helper, () -> {
				assertHeld(helper, grab);
				helper.assertTrue(!cast.b.shown(BROKE_FREE), "« arraché » avec le PvP : " + cast.b.overlays);
				cast.b.stopRiding();
				cast.a.stopRiding();
			}))
			.thenSucceed();
	}

	// --- 3 : patins de toute la construction du remorqueur --------------------------------------------------------------

	/** Épave qui lutte (structure) : pont 5 × 5 en y = 6, poste et batterie dessus, propulseur dessous (il pousse vers le haut). */
	private static final BlockPos HIGH_SEAT = new BlockPos(1, 7, 1);
	private static final BlockPos HIGH_BATTERY = new BlockPos(2, 7, 1);
	private static final BlockPos HIGH_THRUSTER = new BlockPos(5, 5, 5);
	/** Remorqueur à rotor de A sous l'épave (structure), poste, colonne d'armure et plaque de la coque (locaux). */
	private static final BlockPos ROTOR_TOW_ORIGIN = new BlockPos(1, 2, 1);
	private static final BlockPos ROTOR_TOW_SEAT = new BlockPos(2, 1, 0);
	private static final BlockPos HULL_COLUMN = new BlockPos(0, 2, 1);
	private static final BlockPos HULL_PLATE = new BlockPos(0, 3, 1);
	/** Plaque posée sur la tête du rotor (local de la tête), tournée vers le haut, sur l'axe du rotor. */
	private static final BlockPos HEAD_PLATE = new BlockPos(0, 1, 0);

	private static ShipEntity highWreck(GameTestHelper helper, Cast cast) {
		for (int x = 1; x <= 5; x++) {
			for (int z = 1; z <= 5; z++) {
				helper.setBlock(new BlockPos(x, 6, z), DockingTests.armor());
			}
		}
		helper.setBlock(HIGH_SEAT, GrabTowGameTests.facing(ModBlocks.PILOT_SEAT, Direction.NORTH));
		helper.setBlock(HIGH_BATTERY, ModBlocks.BATTERY);
		helper.getBlockEntity(HIGH_BATTERY, BatteryBlockEntity.class).setStored(BlockDefinitions.BATTERY.capacityMWh());
		helper.setBlock(HIGH_THRUSTER, AtmoThrusters.state(Direction.DOWN));
		ShipOperationResult result = ShipAssembler.assemble(helper.getLevel(), helper.absolutePos(new BlockPos(3, 6, 3)));
		helper.assertTrue(result.success(), "assemblage refusé : " + result.message().getString());
		ShipEntity wreck = result.ship();
		cast.later(wreck, wreck::discard);
		wreck.setOwner(cast.b.getUUID(), cast.b.getScoreboardName());
		return wreck;
	}

	private static ShipEntity rotorTow(GameTestHelper helper, Cast cast) {
		return rotorTow(helper, cast, null);
	}

	/** Remorqueur à rotor de A, d'identifiant {@code uuid} (null : tiré au hasard). */
	private static ShipEntity rotorTow(GameTestHelper helper, Cast cast, @Nullable UUID uuid) {
		ShipEntity tow = JointTests.shipWithBase(helper, ROTOR_TOW_ORIGIN, ModBlocks.ROTOR, Direction.UP, 1, storage -> {
			storage.setBlockState(ROTOR_TOW_SEAT, GrabTowGameTests.facing(ModBlocks.PILOT_SEAT, Direction.NORTH));
			storage.setBlockState(HULL_COLUMN, DockingTests.armor());
			storage.setBlockState(HULL_PLATE, GrabTowGameTests.facing(ModBlocks.MAGNETIC_PLATE, Direction.UP));
		}, uuid);
		JointBaseBlockEntity base = JointTests.shipBase(helper, tow);
		cast.later(tow, () -> {
			JointTests.discardHead(helper, base);
			tow.discard();
		});
		tow.setOwner(cast.a.getUUID(), cast.a.getScoreboardName());
		return tow;
	}

	/**
	 * Remorqueur de A à deux patins sur deux vaisseaux de sa construction (plaque de la coque, plaque de la tête de son rotor) sous
	 * l'épave de B : un appui pose deux liens {@code GRAB}. Tenue de 75 % de la poussée de B par patin (150 % pour les deux) : B
	 * pousse {@value #HOLD_TICKS} ticks, rien ne cède (une tenue comptée par vaisseau de patin céderait). Tenue de 40 % par patin
	 * (80 %) : les deux liens cèdent ensemble après {@code BREAKAWAY_TICKS} à {@code BREAKAWAY_TICKS} + 5 ticks, un seul arrachement ;
	 * P de A aussitôt : refusé pour les deux plaques (délai).
	 */
	@GameTest(environment = BREAKAWAY_TOW, skyAccess = true, maxTicks = 500)
	public void padsOfTowConstructionAddUp(GameTestHelper helper) {
		Cast cast = cast(helper);
		ShipEntity wreck = GrabTowGameTests.setup(helper, cast, () -> highWreck(helper, cast));
		ShipEntity tow = GrabTowGameTests.setup(helper, cast, () -> rotorTow(helper, cast));
		JointBaseBlockEntity base = JointTests.shipBase(helper, tow);
		DockingService docking = DockingTests.docking(helper);
		ShipEntity[] head = new ShipEntity[1];
		double[] thrust = new double[1];
		int[] ticks = new int[1];
		int[] breakaways = new int[1];
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(JointTests.head(helper, base) != null, "tête du rotor pas encore là"))
			.thenExecute(cast.guard(helper, () -> {
				head[0] = JointTests.requireHead(helper, base);
				helper.assertTrue(GrabTowRulesGameTests.aligned(head[0]), "tête tournée : " + head[0].getTransform().rotation());
				JointTests.weldHead(head[0]);
				head[0].setOwner(cast.a.getUUID(), cast.a.getScoreboardName());
				head[0].setBlockState(HEAD_PLATE, GrabTowGameTests.facing(ModBlocks.MAGNETIC_PLATE, Direction.UP));
				helper.assertValueEqual(tow.trySeat(cast.a, ROTOR_TOW_SEAT), InteractionResult.SUCCESS, "A aux commandes du remorqueur");
			}))
			.thenWaitUntil(() -> helper.assertTrue(GrabTowGameTests.ready(tow), "plaques pas encore au contact de l'épave"))
			.thenExecuteAfter(5, () -> GrabTowGameTests.press(cast.a, tow))
			.thenWaitUntil(() -> helper.assertValueEqual(wreck.dock().links().size(), 2, "liens de l'épave"))
			.thenExecute(cast.guard(helper, () -> {
				DockLink hull = tow.dock().linkAt(DockLink.Kind.GEAR, HULL_PLATE);
				DockLink top = head[0].dock().linkAt(DockLink.Kind.GEAR, HEAD_PLATE);
				helper.assertTrue(hull != null && hull.mode() == DockLink.LockMode.GRAB, "lien de la plaque de la coque : " + hull);
				helper.assertTrue(top != null && top.mode() == DockLink.LockMode.GRAB, "lien de la plaque de la tête : " + top);
				helper.assertValueEqual(wreck.trySeat(cast.b, PressureTests.local(helper, wreck, HIGH_SEAT)), InteractionResult.SUCCESS,
					"B aux commandes de son épave");
				thrust[0] = GrabTowGameTests.expectedAtmoThrust(wreck);
				GrabTowGameTests.assertOneThruster(helper, wreck, GrabTowGameTests.PUSH_UP, thrust[0]);
				DockSettings.GRAB_BREAK_FORCE_KN.set((int) Math.ceil(0.75 * thrust[0] / 1000.0));
			}))
			.thenExecuteFor(HOLD_TICKS, cast.guard(helper, () -> {
				GrabTowGameTests.pilot(cast.b, wreck, GrabTowGameTests.PUSH_UP);
				helper.assertValueEqual(wreck.dock().links().size(), 2, "patin cédé seul (tenue comptée par vaisseau de patin) : liens de l'épave");
			}))
			.thenExecute(cast.guard(helper, () -> {
				helper.assertTrue(cast.b.shown("message.spacecraft.dock.breakaway_weak"), "B n'est pas prévenu : " + cast.b.overlays);
				int weaker = (int) Math.floor(0.4 * thrust[0] / 1000.0);
				helper.assertTrue(weaker >= 1, "poussée trop faible pour le test : " + thrust[0] + " N");
				DockSettings.GRAB_BREAK_FORCE_KN.set(weaker);
				breakaways[0] = docking.breakaways;
			}))
			.thenWaitUntil(() -> {
				if (wreck.dock().hasLinks()) {
					GrabTowGameTests.pilot(cast.b, wreck, GrabTowGameTests.PUSH_UP);
					ticks[0]++;
				}
				helper.assertTrue(!wreck.dock().hasLinks() && !hasGear(tow) && !hasGear(head[0]), "prise pas encore cédée");
			})
			.thenExecute(cast.guard(helper, () -> {
				GrabTowGameTests.pilot(cast.b, wreck, PilotInput.ZERO);
				helper.assertTrue(ticks[0] >= GrabStrain.BREAKAWAY_TICKS && ticks[0] <= GrabStrain.BREAKAWAY_TICKS + 5,
					"prise cédée après " + ticks[0] + " ticks de poussée");
				helper.assertValueEqual(docking.breakaways, breakaways[0] + 1, "arrachements comptés");
				helper.assertTrue(cast.b.shown(BROKE_FREE), "B n'est pas prévenu : " + cast.b.overlays);
				helper.assertTrue(cast.a.shown(BROKE_FREE), "A n'est pas prévenu : " + cast.a.overlays);
				cast.a.clearMessages();
			}))
			.thenWaitUntil(() -> helper.assertTrue(GrabTowGameTests.ready(tow), "plaques plus au contact de l'épave"))
			.thenExecute(() -> GrabTowGameTests.press(cast.a, tow))
			.thenExecuteAfter(4, cast.last(helper, () -> {
				helper.assertTrue(!wreck.dock().hasLinks(), "saisie reprise aussitôt par une des plaques : " + wreck.dock().links());
				helper.assertTrue(cast.a.shown("message.spacecraft.dock.grab_too_soon"), "A n'est pas prévenu : " + cast.a.overlays);
				cast.b.stopRiding();
				cast.a.stopRiding();
			}))
			.thenSucceed();
	}

	/** Sous la tenue : 40 % de la poussée de B par patin (une plaque : la prise cède). */
	private static void weakHold(GameTestHelper helper, double thrust) {
		int weaker = (int) Math.floor(0.4 * thrust / 1000.0);
		helper.assertTrue(weaker >= 1, "poussée trop faible pour le test : " + thrust + " N");
		DockSettings.GRAB_BREAK_FORCE_KN.set(weaker);
	}

	/**
	 * Contre-revue finale, I1 : la prise ne dépend pas de la construction du remorqueur. Remorqueur de A dont l'identifiant est le
	 * plus grand possible : la tête de son rotor (sans plaque) a un identifiant plus petit. A saisit l'épave de B par la plaque de
	 * sa coque ; tenue de 40 % de la poussée de B. Pendant que B pousse, la tête du rotor est détachée puis rattachée toutes les 10
	 * ticks (deux minuteries décalées) : B s'arrache quand même après {@code BREAKAWAY_TICKS} à {@code BREAKAWAY_TICKS} + 5 ticks
	 * (une clé de prise tirée de la construction du remorqueur changerait à chaque fois, et le compteur repartirait de zéro).
	 */
	@GameTest(environment = BREAKAWAY_TOGGLE, skyAccess = true, maxTicks = 400)
	public void towRotorToggleCannotResetBreakaway(GameTestHelper helper) {
		Cast cast = cast(helper);
		ShipEntity wreck = GrabTowGameTests.setup(helper, cast, () -> highWreck(helper, cast));
		ShipEntity tow = GrabTowGameTests.setup(helper, cast,
			() -> rotorTow(helper, cast, new UUID(Long.MAX_VALUE, ThreadLocalRandom.current().nextLong())));
		JointBaseBlockEntity base = JointTests.shipBase(helper, tow);
		ShipEntity[] head = new ShipEntity[1];
		double[] thrust = new double[1];
		int[] ticks = new int[1];
		int[] toggles = new int[1];
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(JointTests.head(helper, base) != null, "tête du rotor pas encore là"))
			.thenExecute(cast.guard(helper, () -> {
				head[0] = JointTests.requireHead(helper, base);
				ShipEntity rotorHead = head[0];
				cast.later(rotorHead, rotorHead::discard);
				helper.assertTrue(GrabTowRulesGameTests.aligned(rotorHead), "tête tournée : " + rotorHead.getTransform().rotation());
				helper.assertTrue(rotorHead.getUUID().compareTo(tow.getUUID()) < 0, "identifiant de la tête pas plus petit que celui du remorqueur");
				JointTests.weldHead(rotorHead);
				rotorHead.setOwner(cast.a.getUUID(), cast.a.getScoreboardName());
				base.setAutoHead(false);
				helper.assertValueEqual(tow.trySeat(cast.a, ROTOR_TOW_SEAT), InteractionResult.SUCCESS, "A aux commandes du remorqueur");
			}))
			.thenWaitUntil(() -> helper.assertTrue(GrabTowGameTests.ready(tow), "plaque pas encore au contact de l'épave"))
			.thenExecuteAfter(5, () -> GrabTowGameTests.press(cast.a, tow))
			.thenWaitUntil(() -> helper.assertValueEqual(wreck.dock().links().size(), 1, "liens de l'épave"))
			.thenExecute(cast.guard(helper, () -> {
				DockLink hull = tow.dock().linkAt(DockLink.Kind.GEAR, HULL_PLATE);
				helper.assertTrue(hull != null && hull.mode() == DockLink.LockMode.GRAB, "lien de la plaque de la coque : " + hull);
				helper.assertValueEqual(wreck.trySeat(cast.b, PressureTests.local(helper, wreck, HIGH_SEAT)), InteractionResult.SUCCESS,
					"B aux commandes de son épave");
				thrust[0] = GrabTowGameTests.expectedAtmoThrust(wreck);
				GrabTowGameTests.assertOneThruster(helper, wreck, GrabTowGameTests.PUSH_UP, thrust[0]);
				weakHold(helper, thrust[0]);
			}))
			.thenWaitUntil(() -> {
				if (wreck.dock().hasLinks()) {
					GrabTowGameTests.pilot(cast.b, wreck, GrabTowGameTests.PUSH_UP);
					ticks[0]++;
					if (ticks[0] % 10 == 5) {
						// Minuteries de A : « détacher » puis « rattacher » la tête du rotor du remorqueur.
						if (base.hasHead()) {
							helper.assertTrue(JointHeads.detach(base, base.gridContext(), "test"), "tête détachée");
						} else {
							helper.assertValueEqual(JointHeads.attachAlignedResult(base, base.gridContext()), JointHeads.Result.ATTACHED,
								"tête rattachée");
						}
						toggles[0]++;
					}
				}
				helper.assertTrue(!wreck.dock().hasLinks() && !hasGear(tow), "prise pas encore cédée");
			})
			.thenExecute(cast.last(helper, () -> {
				GrabTowGameTests.pilot(cast.b, wreck, PilotInput.ZERO);
				helper.assertTrue(toggles[0] >= 2, "tête basculée " + toggles[0] + " fois seulement");
				helper.assertTrue(ticks[0] >= GrabStrain.BREAKAWAY_TICKS && ticks[0] <= GrabStrain.BREAKAWAY_TICKS + 5,
					"prise cédée après " + ticks[0] + " ticks de poussée");
				helper.assertTrue(cast.b.shown(BROKE_FREE), "B n'est pas prévenu : " + cast.b.overlays);
				cast.b.stopRiding();
				cast.a.stopRiding();
			}))
			.thenSucceed();
	}

	/**
	 * Contre-revue finale, M1 : le délai de nouvelle saisie vaut pour chaque vaisseau de la construction du remorqueur, pas pour les
	 * seuls vaisseaux de patin. A saisit l'épave de B par la plaque de sa coque ; une plaque est ensuite posée sur la tête de son
	 * rotor, contre l'épave (dans le même groupe : ni sondée, ni verrouillée). B s'arrache (tenue de 40 %). P de A aussitôt : ni la
	 * plaque de la coque ni celle de la tête ne ressaisissent (« trop tôt »).
	 */
	@GameTest(environment = BREAKAWAY_HEAD, skyAccess = true, maxTicks = 400)
	public void towHeadWaitsAfterBreakaway(GameTestHelper helper) {
		Cast cast = cast(helper);
		ShipEntity wreck = GrabTowGameTests.setup(helper, cast, () -> highWreck(helper, cast));
		ShipEntity tow = GrabTowGameTests.setup(helper, cast, () -> rotorTow(helper, cast));
		JointBaseBlockEntity base = JointTests.shipBase(helper, tow);
		ShipEntity[] head = new ShipEntity[1];
		double[] thrust = new double[1];
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(JointTests.head(helper, base) != null, "tête du rotor pas encore là"))
			.thenExecute(cast.guard(helper, () -> {
				head[0] = JointTests.requireHead(helper, base);
				helper.assertTrue(GrabTowRulesGameTests.aligned(head[0]), "tête tournée : " + head[0].getTransform().rotation());
				JointTests.weldHead(head[0]);
				head[0].setOwner(cast.a.getUUID(), cast.a.getScoreboardName());
				helper.assertValueEqual(tow.trySeat(cast.a, ROTOR_TOW_SEAT), InteractionResult.SUCCESS, "A aux commandes du remorqueur");
			}))
			.thenWaitUntil(() -> helper.assertTrue(GrabTowGameTests.ready(tow), "plaque pas encore au contact de l'épave"))
			.thenExecuteAfter(5, () -> GrabTowGameTests.press(cast.a, tow))
			.thenWaitUntil(() -> helper.assertValueEqual(wreck.dock().links().size(), 1, "liens de l'épave"))
			.thenExecute(cast.guard(helper, () -> {
				head[0].setBlockState(HEAD_PLATE, GrabTowGameTests.facing(ModBlocks.MAGNETIC_PLATE, Direction.UP));
				helper.assertValueEqual(wreck.trySeat(cast.b, PressureTests.local(helper, wreck, HIGH_SEAT)), InteractionResult.SUCCESS,
					"B aux commandes de son épave");
				thrust[0] = GrabTowGameTests.expectedAtmoThrust(wreck);
				GrabTowGameTests.assertOneThruster(helper, wreck, GrabTowGameTests.PUSH_UP, thrust[0]);
				weakHold(helper, thrust[0]);
			}))
			.thenWaitUntil(() -> {
				if (wreck.dock().hasLinks()) {
					GrabTowGameTests.pilot(cast.b, wreck, GrabTowGameTests.PUSH_UP);
				}
				helper.assertTrue(!wreck.dock().hasLinks() && !hasGear(tow), "prise pas encore cédée");
			})
			.thenExecute(cast.guard(helper, () -> {
				GrabTowGameTests.pilot(cast.b, wreck, PilotInput.ZERO);
				helper.assertTrue(!hasGear(head[0]), "plaque de la tête verrouillée pendant la prise : " + head[0].dock().links());
				cast.a.clearMessages();
			}))
			.thenWaitUntil(() -> helper.assertTrue(GrabTowGameTests.ready(tow), "plaques plus au contact de l'épave"))
			.thenExecuteAfter(5, () -> GrabTowGameTests.press(cast.a, tow))
			.thenExecuteAfter(4, cast.last(helper, () -> {
				helper.assertTrue(!wreck.dock().hasLinks(), "saisie reprise aussitôt par la plaque de la tête du rotor : " + wreck.dock().links());
				helper.assertTrue(cast.a.shown("message.spacecraft.dock.grab_too_soon"), "A n'est pas prévenu : " + cast.a.overlays);
				cast.b.stopRiding();
				cast.a.stopRiding();
			}))
			.thenSucceed();
	}

	// --- 4 : remorqueur endormi -------------------------------------------------------------------------------------

	/** Seconde plaque du remorqueur (locale), tournée vers l'est, à côté du poste ; seconde épave (structure) juste devant. */
	private static final BlockPos SIDE_PLATE = new BlockPos(1, 1, 0);
	private static final BlockPos SECOND_WRECK = new BlockPos(5, 3, 3);

	/**
	 * A saisit l'épave de B, plus lourde (repère du groupe) ; une seconde épave de B touche la plaque de côté du remorqueur. Le
	 * groupe s'endort ; P de A saisit la seconde épave et garde la première (le remorqueur piloté, membre endormi, est encore
	 * sondé).
	 */
	@GameTest(environment = PROTECTION, maxTicks = 300)
	public void sleepingTowGrabsSecondWreck(GameTestHelper helper) {
		Cast cast = cast(helper);
		Grab grab = GrabTowGameTests.setup(helper, cast, () -> {
			ShipEntity wreck = DockingTests.spawn(helper, GrabTowGameTests.wreckStorage(false), GrabTowGameTests.WRECK_ORIGIN);
			cast.later(wreck, wreck::discard);
			wreck.setOwner(cast.b.getUUID(), cast.b.getScoreboardName());
			ShipBlockStorage storage = GrabTowGameTests.towStorage();
			storage.setBlockState(SIDE_PLATE, GrabTowGameTests.facing(ModBlocks.MAGNETIC_PLATE, Direction.EAST));
			ShipEntity tow = DockingTests.spawn(helper, storage, GrabTowGameTests.TOW_ORIGIN);
			cast.later(tow, tow::discard);
			tow.setOwner(cast.a.getUUID(), cast.a.getScoreboardName());
			tow.wakeUp();
			return new Grab(tow, wreck);
		});
		ShipEntity tow = grab.tow();
		ShipEntity wreck = grab.wreck();
		ShipEntity[] second = new ShipEntity[1];
		helper.startSequence()
			.thenExecute(cast.guard(helper, () ->
				helper.assertValueEqual(tow.trySeat(cast.a, GrabTowGameTests.TOW_SEAT), InteractionResult.SUCCESS, "A aux commandes du remorqueur")))
			.thenWaitUntil(() -> helper.assertTrue(GrabTowGameTests.ready(tow), "plaque pas encore au contact de l'épave"))
			.thenExecute(() -> GrabTowGameTests.press(cast.a, tow))
			.thenWaitUntil(() -> helper.assertTrue(tow.dock().hasLinks(), "A n'a pas saisi l'épave"))
			.thenExecute(cast.guard(helper, () -> {
				assertHeld(helper, grab);
				ShipCluster cluster = DockingTests.cluster(tow);
				helper.assertTrue(cluster != null && cluster.frame() == wreck, "l'épave, plus lourde, n'est pas le repère : " + cluster);
				ShipEntity ship = DockingTests.spawn(helper, DockingTests.blocks(BlockPos.ZERO, DockingTests.armor()), SECOND_WRECK);
				cast.later(ship, ship::discard);
				ship.setOwner(cast.b.getUUID(), cast.b.getScoreboardName());
				second[0] = ship;
				cluster.frame().stopMotion();
			}))
			.thenWaitUntil(() -> helper.assertTrue(!tow.wasSimulatedLastTick() && !wreck.wasSimulatedLastTick(), "groupe pas encore endormi"))
			.thenWaitUntil(() -> helper.assertTrue(GrabTowGameTests.ready(tow), "remorqueur piloté endormi pas sondé : seconde épave pas vue"))
			.thenExecute(() -> GrabTowGameTests.press(cast.a, tow))
			.thenExecuteAfter(4, cast.last(helper, () -> {
				DockLink first = tow.dock().linkAt(DockLink.Kind.GEAR, GrabTowGameTests.PLATE);
				DockLink side = tow.dock().linkAt(DockLink.Kind.GEAR, SIDE_PLATE);
				helper.assertTrue(first != null && first.mode() == DockLink.LockMode.GRAB, "P a lâché la première épave : " + tow.dock().links());
				helper.assertTrue(side != null && side.mode() == DockLink.LockMode.GRAB, "seconde épave pas saisie : " + tow.dock().links());
				helper.assertValueEqual(second[0].dock().links().size(), 1, "liens de la seconde épave");
				cast.a.stopRiding();
			}))
			.thenSucceed();
	}

	// --- M1 : pas d'amarrage automatique ----------------------------------------------------------------------------

	/** Connecteur d'un autre vaisseau de B (structure), tourné vers l'ouest, face à celui de l'épave. */
	private static final BlockPos PARTNER_CONNECTOR = new BlockPos(6, 1, 5);

	/**
	 * Épave de B saisie par A ; son connecteur, réglé en verrouillage automatique, est prêt face à celui d'un autre vaisseau de B :
	 * il ne se verrouille pas tant que l'épave est saisie. A la libère : verrouillage automatique.
	 */
	@GameTest(environment = PROTECTION, maxTicks = 240)
	public void grabbedShipNeverAutoDocks(GameTestHelper helper) {
		Cast cast = cast(helper);
		Grab grab = GrabTowGameTests.setup(helper, cast, () -> GrabTowGameTests.spawn(helper, cast, cast.a, cast.b, true));
		ShipEntity tow = grab.tow();
		ShipEntity wreck = grab.wreck();
		ShipEntity partner = GrabTowGameTests.setup(helper, cast, () -> {
			ShipEntity ship = DockingTests.spawn(helper, DockingTests.blocks(BlockPos.ZERO, DockingTests.connector(Direction.WEST)), PARTNER_CONNECTOR);
			cast.later(ship, ship::discard);
			ship.setOwner(cast.b.getUUID(), cast.b.getScoreboardName());
			return ship;
		});
		DockingService docking = DockingTests.docking(helper);
		helper.startSequence()
			.thenExecute(cast.guard(helper, () ->
				helper.assertValueEqual(tow.trySeat(cast.a, GrabTowGameTests.TOW_SEAT), InteractionResult.SUCCESS, "A aux commandes du remorqueur")))
			.thenWaitUntil(() -> helper.assertTrue(GrabTowGameTests.ready(tow), "plaque pas encore au contact de l'épave"))
			.thenExecute(() -> GrabTowGameTests.press(cast.a, tow))
			.thenWaitUntil(() -> helper.assertTrue(tow.dock().hasLinks(), "A n'a pas saisi l'épave"))
			.thenExecute(cast.guard(helper, () -> {
				assertHeld(helper, grab);
				var connector = DockingTests.connectorEntity(wreck, GrabTowGameTests.WRECK_CONNECTOR);
				helper.assertTrue(connector != null, "connecteur de l'épave");
				connector.setAutoLock(true);
			}))
			.thenWaitUntil(() -> helper.assertTrue(docking.isReady(wreck, GrabTowGameTests.WRECK_CONNECTOR), "connecteurs pas prêts"))
			.thenExecuteAfter(10, cast.guard(helper, () -> {
				helper.assertTrue(!DockingTests.linked(wreck, GrabTowGameTests.WRECK_CONNECTOR, DockLink.Kind.CONNECTOR)
					&& !partner.dock().hasLinks(), "épave saisie amarrée toute seule");
				GrabTowGameTests.press(cast.a, tow);
			}))
			.thenWaitUntil(() -> helper.assertTrue(DockingTests.linked(wreck, GrabTowGameTests.WRECK_CONNECTOR, DockLink.Kind.CONNECTOR),
				"épave libérée : pas de verrouillage automatique"))
			.thenExecute(cast.last(helper, () -> {
				helper.assertTrue(!tow.dock().hasLinks(), "liens du remorqueur : " + tow.dock().links());
				cast.a.stopRiding();
			}))
			.thenSucceed();
	}

	// --- M2 : la fusion libère, dans les deux sens -------------------------------------------------------------------

	/** Bloc de fusion de l'épave (local), tourné vers l'est, au bord du pont. */
	private static final BlockPos WRECK_MERGE = new BlockPos(5, 0, 2);

	private static Grab mergeGrab(GameTestHelper helper, Cast cast) {
		ShipBlockStorage storage = GrabTowGameTests.wreckStorage(false);
		storage.setBlockState(WRECK_MERGE, merge(Direction.EAST));
		ShipEntity wreck = DockingTests.spawn(helper, storage, GrabTowGameTests.WRECK_ORIGIN);
		cast.later(wreck, wreck::discard);
		wreck.setOwner(cast.b.getUUID(), cast.b.getScoreboardName());
		ShipEntity tow = DockingTests.spawn(helper, GrabTowGameTests.towStorage(), GrabTowGameTests.TOW_ORIGIN);
		cast.later(tow, tow::discard);
		tow.setOwner(cast.a.getUUID(), cast.a.getScoreboardName());
		tow.wakeUp();
		return new Grab(tow, wreck);
	}

	/** Vaisseau X de B : bloc de fusion tourné vers l'ouest en (0, 0, 0), une armure dessus (dans l'emprise du test une fois posé). */
	private static ShipEntity mergePartner(GameTestHelper helper, Cast cast) {
		ShipBlockStorage storage = DockingTests.blocks(BlockPos.ZERO, merge(Direction.WEST), new BlockPos(0, 1, 0), DockingTests.armor());
		ShipEntity ship = DockingTests.spawn(helper, storage, new BlockPos(6, 6, 6));
		cast.later(ship, ship::discard);
		ship.setOwner(cast.b.getUUID(), cast.b.getScoreboardName());
		return ship;
	}

	/** A saisit l'épave (séquence commune), puis {@code merge} une fois la prise posée. */
	private static void grabThenMerge(GameTestHelper helper, Cast cast, Grab grab, Runnable merge, Runnable check) {
		ShipEntity tow = grab.tow();
		helper.startSequence()
			.thenExecute(cast.guard(helper, () ->
				helper.assertValueEqual(tow.trySeat(cast.a, GrabTowGameTests.TOW_SEAT), InteractionResult.SUCCESS, "A aux commandes du remorqueur")))
			.thenWaitUntil(() -> helper.assertTrue(GrabTowGameTests.ready(tow), "plaque pas encore au contact de l'épave"))
			.thenExecute(() -> GrabTowGameTests.press(cast.a, tow))
			.thenWaitUntil(() -> helper.assertTrue(tow.dock().hasLinks(), "A n'a pas saisi l'épave"))
			.thenExecuteAfter(2, cast.guard(helper, () -> {
				assertHeld(helper, grab);
				merge.run();
			}))
			.thenExecuteAfter(2, cast.last(helper, () -> {
				check.run();
				cast.a.stopRiding();
			}))
			.thenSucceed();
	}

	/** L'épave saisie de B absorbe un petit vaisseau X de B (fusion) : la prise de A est relâchée. */
	@GameTest(environment = PROTECTION, maxTicks = 200)
	public void grabbedShipAbsorbingReleasesGrab(GameTestHelper helper) {
		Cast cast = cast(helper);
		Grab grab = GrabTowGameTests.setup(helper, cast, () -> mergeGrab(helper, cast));
		ShipEntity wreck = grab.wreck();
		ShipEntity x = GrabTowGameTests.setup(helper, cast, () -> mergePartner(helper, cast));
		grabThenMerge(helper, cast, grab, () -> {
			placeAt(wreck, new Vector3d(WRECK_MERGE.getX() + 1, WRECK_MERGE.getY(), WRECK_MERGE.getZ()), x);
			helper.assertValueEqual(MergeService.merge(wreck, WRECK_MERGE, x, BlockPos.ZERO), MergeService.Result.MERGED, "fusion de X dans l'épave");
		}, () -> {
			helper.assertTrue(x.isRemoved(), "X pas absorbé");
			helper.assertTrue(!grab.tow().dock().hasLinks() && !hasGear(wreck), "épave toujours saisie après avoir absorbé X : " + wreck.dock().links());
		});
	}

	/** Un vaisseau X de B absorbe l'épave saisie de B (fusion, X survivant) : la prise de A est relâchée. */
	@GameTest(environment = PROTECTION, maxTicks = 200)
	public void grabbedShipAbsorbedReleasesGrab(GameTestHelper helper) {
		Cast cast = cast(helper);
		Grab grab = GrabTowGameTests.setup(helper, cast, () -> mergeGrab(helper, cast));
		ShipEntity wreck = grab.wreck();
		ShipEntity x = GrabTowGameTests.setup(helper, cast, () -> mergePartner(helper, cast));
		grabThenMerge(helper, cast, grab, () -> {
			placeAt(wreck, new Vector3d(WRECK_MERGE.getX() + 1, WRECK_MERGE.getY(), WRECK_MERGE.getZ()), x);
			helper.assertValueEqual(MergeService.merge(x, BlockPos.ZERO, wreck, WRECK_MERGE), MergeService.Result.MERGED, "fusion de l'épave dans X");
		}, () -> {
			helper.assertTrue(wreck.isRemoved(), "épave pas absorbée");
			helper.assertTrue(!grab.tow().dock().hasLinks() && !hasGear(x), "X a repris la prise de l'épave absorbée : " + x.dock().links());
		});
	}

	// --- Amarrage à la main du vaisseau saisi -------------------------------------------------------------------------

	/** Connecteur de l'épave et connecteur d'un autre vaisseau de B, prêts face à face. */
	private static boolean connectorsReady(DockingService docking, ShipEntity wreck) {
		return docking.isReady(wreck, GrabTowGameTests.WRECK_CONNECTOR);
	}

	private static boolean wreckDocked(ShipEntity wreck, ShipEntity partner) {
		return DockingTests.linked(wreck, GrabTowGameTests.WRECK_CONNECTOR, DockLink.Kind.CONNECTOR) || partner.dock().hasLinks();
	}

	/** Action de grille {@code lock_toggle} lancée par un automate de l'épave (agent : son connecteur, faux joueur de B). */
	private static void wreckLockToggle(GameTestHelper helper, ShipEntity wreck) {
		var connector = DockingTests.connectorEntity(wreck, GrabTowGameTests.WRECK_CONNECTOR);
		helper.assertTrue(connector != null, "connecteur de l'épave");
		ActionService.Result result = ActionService.perform(connector.gridContext(), new Agent.BlockAgent(connector),
			new ActionSlot(ActionTarget.GridRef.INSTANCE, "lock_toggle", ActionArg.NONE));
		helper.assertValueEqual(result, ActionService.Result.OK, "action de grille « lock_toggle »");
	}

	/**
	 * Épave de B saisie par A (PvP : B peut monter à bord) ; son connecteur est prêt face à celui d'un autre vaisseau de B. B, aux
	 * commandes de l'épave, appuie sur P : refusé (« l'un de ces vaisseaux est saisi ») ; un automate de l'épave lance
	 * {@code lock_toggle} : refusé aussi. A libère l'épave : la touche P de B l'amarre (le refus venait bien de la prise).
	 */
	@GameTest(environment = PROTECTION, maxTicks = 300)
	public void grabbedCrewCannotDockByConnector(GameTestHelper helper) {
		Cast cast = cast(helper);
		Grab grab = GrabTowGameTests.setup(helper, cast, () -> GrabTowGameTests.spawn(helper, cast, cast.a, cast.b, true));
		ShipEntity tow = grab.tow();
		ShipEntity wreck = grab.wreck();
		ShipEntity partner = GrabTowGameTests.setup(helper, cast, () -> {
			ShipEntity ship = DockingTests.spawn(helper, DockingTests.blocks(BlockPos.ZERO, DockingTests.connector(Direction.WEST)), PARTNER_CONNECTOR);
			cast.later(ship, ship::discard);
			ship.setOwner(cast.b.getUUID(), cast.b.getScoreboardName());
			return ship;
		});
		DockingService docking = DockingTests.docking(helper);
		helper.startSequence()
			.thenExecute(cast.guard(helper, () ->
				helper.assertValueEqual(tow.trySeat(cast.a, GrabTowGameTests.TOW_SEAT), InteractionResult.SUCCESS, "A aux commandes du remorqueur")))
			.thenWaitUntil(() -> helper.assertTrue(GrabTowGameTests.ready(tow), "plaque pas encore au contact de l'épave"))
			.thenExecute(() -> GrabTowGameTests.press(cast.a, tow))
			.thenWaitUntil(() -> helper.assertTrue(tow.dock().hasLinks(), "A n'a pas saisi l'épave"))
			.thenExecute(cast.guard(helper, () -> {
				assertHeld(helper, grab);
				helper.assertValueEqual(wreck.trySeat(cast.b, GrabTowGameTests.WRECK_SEAT), InteractionResult.SUCCESS, "B aux commandes de son épave");
			}))
			.thenWaitUntil(() -> helper.assertTrue(connectorsReady(docking, wreck), "connecteurs pas prêts"))
			.thenExecute(() -> {
				cast.b.clearMessages();
				GrabTowGameTests.press(cast.b, wreck);
			})
			.thenExecuteAfter(4, cast.guard(helper, () -> {
				helper.assertTrue(!wreckDocked(wreck, partner), "touche P : épave saisie amarrée à un autre vaisseau de B");
				helper.assertTrue(cast.b.shown(GRAB_NO_DOCK), "B n'est pas prévenu : " + cast.b.overlays);
				assertHeld(helper, grab);
				wreckLockToggle(helper, wreck);
			}))
			.thenExecuteAfter(4, cast.guard(helper, () -> {
				helper.assertTrue(!wreckDocked(wreck, partner), "lock_toggle : épave saisie amarrée à un autre vaisseau de B");
				assertHeld(helper, grab);
				GrabTowGameTests.press(cast.a, tow);
			}))
			.thenWaitUntil(() -> helper.assertTrue(GrabTowGameTests.free(grab), "A n'a pas libéré l'épave"))
			.thenWaitUntil(() -> helper.assertTrue(connectorsReady(docking, wreck), "connecteurs plus prêts après la libération"))
			.thenExecute(() -> GrabTowGameTests.press(cast.b, wreck))
			.thenWaitUntil(() -> helper.assertTrue(DockingTests.linked(wreck, GrabTowGameTests.WRECK_CONNECTOR, DockLink.Kind.CONNECTOR),
				"épave libérée : la touche P de B ne l'amarre pas"))
			.thenExecute(cast.last(helper, () -> {
				cast.b.stopRiding();
				cast.a.stopRiding();
			}))
			.thenSucceed();
	}

	/** Plaque de l'épave (locale), tournée vers l'est au bord du pont ; autre vaisseau de B (structure) juste devant. */
	private static final BlockPos WRECK_PLATE = new BlockPos(5, 0, 2);
	private static final BlockPos OWN_SHIP = new BlockPos(7, 1, 3);

	/**
	 * Même règle par patin : l'épave de B, saisie par A, touche de sa plaque un autre vaisseau de B ; B, aux commandes de l'épave,
	 * appuie sur P : pas de verrou à la main (« l'un de ces vaisseaux est saisi »). A libère l'épave : la plaque se verrouille
	 * aussitôt sur l'autre vaisseau de B (verrouillage automatique entre vaisseaux d'un même équipage, de nouveau permis ; la
	 * touche P de B, dans la course, le déverrouillerait).
	 */
	@GameTest(environment = PROTECTION, maxTicks = 300)
	public void grabbedCrewCannotDockByPad(GameTestHelper helper) {
		Cast cast = cast(helper);
		Grab grab = GrabTowGameTests.setup(helper, cast, () -> {
			ShipBlockStorage storage = GrabTowGameTests.wreckStorage(false);
			storage.setBlockState(WRECK_PLATE, GrabTowGameTests.facing(ModBlocks.MAGNETIC_PLATE, Direction.EAST));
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
		ShipEntity own = GrabTowGameTests.setup(helper, cast, () -> {
			ShipEntity ship = DockingTests.spawn(helper, DockingTests.blocks(BlockPos.ZERO, DockingTests.armor()), OWN_SHIP);
			cast.later(ship, ship::discard);
			ship.setOwner(cast.b.getUUID(), cast.b.getScoreboardName());
			return ship;
		});
		helper.startSequence()
			.thenExecute(cast.guard(helper, () ->
				helper.assertValueEqual(tow.trySeat(cast.a, GrabTowGameTests.TOW_SEAT), InteractionResult.SUCCESS, "A aux commandes du remorqueur")))
			.thenWaitUntil(() -> helper.assertTrue(GrabTowGameTests.ready(tow), "plaque pas encore au contact de l'épave"))
			.thenExecute(() -> GrabTowGameTests.press(cast.a, tow))
			.thenWaitUntil(() -> helper.assertTrue(tow.dock().hasLinks(), "A n'a pas saisi l'épave"))
			.thenExecute(cast.guard(helper, () -> {
				assertHeld(helper, grab);
				helper.assertValueEqual(wreck.trySeat(cast.b, GrabTowGameTests.WRECK_SEAT), InteractionResult.SUCCESS, "B aux commandes de son épave");
			}))
			.thenWaitUntil(() -> helper.assertTrue(GrabTowGameTests.ready(wreck), "plaque de l'épave pas au contact de l'autre vaisseau de B"))
			.thenExecute(() -> {
				cast.b.clearMessages();
				GrabTowGameTests.press(cast.b, wreck);
			})
			.thenExecuteAfter(4, cast.guard(helper, () -> {
				helper.assertTrue(!own.dock().hasLinks(), "épave saisie verrouillée à un autre vaisseau de B : " + own.dock().links());
				helper.assertValueEqual(wreck.dock().links().size(), 1, "liens de l'épave");
				helper.assertTrue(cast.b.shown(GRAB_NO_DOCK), "B n'est pas prévenu : " + cast.b.overlays);
				GrabTowGameTests.press(cast.a, tow);
			}))
			.thenWaitUntil(() -> helper.assertTrue(!tow.dock().hasLinks(), "A n'a pas libéré l'épave"))
			.thenWaitUntil(() -> helper.assertTrue(DockingTests.linked(wreck, WRECK_PLATE, DockLink.Kind.GEAR) && own.dock().hasLinks(),
				"épave libérée : sa plaque ne se verrouille pas sur l'autre vaisseau de B"))
			.thenExecute(cast.last(helper, () -> {
				cast.b.stopRiding();
				cast.a.stopRiding();
			}))
			.thenSucceed();
	}
}
