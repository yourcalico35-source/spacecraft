package com.spacecraft.test;

import static com.spacecraft.test.TopologyTests.NO_GRAVITY;
import static com.spacecraft.test.TopologyTests.PROTECTION;
import static com.spacecraft.test.TopologyTests.PROTECTION_OFF;
import static com.spacecraft.test.TopologyTests.armor;
import static com.spacecraft.test.TopologyTests.box;

import com.spacecraft.SpaceCraft;
import com.spacecraft.blueprint.BlueprintData;
import com.spacecraft.blueprint.ProjectionLayers;
import com.spacecraft.blueprint.ProjectorBlockEntity;
import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.block.ship.MergeBlock;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.content.blockentity.CargoContainerBlockEntity;
import com.spacecraft.content.blockentity.life.GravityGeneratorBlockEntity;
import com.spacecraft.content.blockentity.life.MedicalRoomBlockEntity;
import com.spacecraft.content.blockentity.mech.JointBaseBlockEntity;
import com.spacecraft.content.blockentity.ship.MergeBlockEntity;
import com.spacecraft.core.TestHooks;
import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.gps.GpsRegistry;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.grid.construction.ConstructionState;
import com.spacecraft.pressure.Room;
import com.spacecraft.pressure.RoomStatus;
import com.spacecraft.registry.ModAttachments;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipRegistry;
import com.spacecraft.ship.ShipSettings;
import com.spacecraft.ship.assembly.LocalMapping;
import com.spacecraft.ship.assembly.MergeService;
import com.spacecraft.ship.dock.DockingService;
import com.spacecraft.ship.attach.AttachFrames;
import com.spacecraft.ship.attach.CarriedEntities;
import com.spacecraft.ship.attach.ServerShipAttachments;
import com.spacecraft.ship.attach.ShipAttachable;
import com.spacecraft.ship.attach.ShipAttachment;
import com.spacecraft.ship.control.PilotInput;
import com.spacecraft.ship.joint.JointAxis;
import com.spacecraft.ship.math.AxisRotation;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.space.gravity.GravityFieldSpec;
import com.spacecraft.survival.respawn.RespawnLink;
import com.spacecraft.survival.respawn.RespawnService;
import com.spacecraft.survival.respawn.StationMoves;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.animal.sheep.Sheep;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix3d;
import org.joml.Quaterniond;
import org.joml.Vector3d;

/**
 * Fusion (P8_DESIGN §6.5, §6.6, §6.9 ; §15 lot C, étapes C5 à C7) : décompte d'alignement (10 ticks, interruption, 15° :
 * rien), fusion tournée qui garde tout (blocs, contenus, construction, états tournés, pilote rassis, joueur attaché aux pieds
 * transformés, GPS, relocalisation, lien de réapparition), O2 d'une pièce, fusion basculée (états tournés hors verticale),
 * refus (chevauchement, état non tournable, trop grand, sans droits), conservation de la quantité de mouvement, station
 * ancrée qui absorbe, sauvegarde et rechargement, copie d'avant la fusion périmée à son chargement ; test croisé du lot G :
 * entités embarquées sur l'absorbé (objet et mouton) reportées sur le survivant. Gravité des vaisseaux coupée.
 *
 * <p>Survivant S : dalle 4 × 3 et bloc de fusion (4, 0, 1) tourné vers l'est. Absorbé A : bloc de fusion (0, 0, 0) et sa
 * charge derrière lui. Hors du test de décompte, A attend 18 blocs au-dessus de S (dans l'emprise du test : les structures
 * voisines sont à 5 ou 6 blocs, et un vaisseau qui déborde peut y être percuté), puis il est posé aligné et fusionné dans le
 * même tick (la détection automatique, qui demande 10 ticks, ne s'en mêle pas).
 */
public class ShipMergeGameTests {
	/** Préfixe de la marque des entités posées par un test (comptage sans les voisins du lot). */
	private static final String TEST_MARK = "spacecraft_test_";

	private static final BlockPos S_BLOCK = new BlockPos(4, 0, 1);
	private static final BlockPos A_BLOCK = BlockPos.ZERO;
	/** Rotation axiale de +90° autour de la verticale : le nord local de A va vers l'ouest local de S. */
	private static final AxisRotation QUARTER = AxisRotation.nearest(new Quaterniond().rotateY(Math.PI / 2.0));

	private static BlockState merge(Direction facing) {
		return ModBlocks.MERGE_BLOCK.defaultBlockState().setValue(SEBlock.FACING, facing);
	}

	private static ShipBlockStorage survivor() {
		ShipBlockStorage storage = new ShipBlockStorage();
		box(storage, new BlockPos(0, 0, 0), new BlockPos(3, 0, 2), armor());
		storage.setBlockState(S_BLOCK, merge(Direction.EAST));
		return storage;
	}

	/** A sans rotation : bloc de fusion tourné vers l'ouest, plateau 2 × 3 derrière (x 1..2). */
	private static ShipBlockStorage plainAbsorbed() {
		ShipBlockStorage storage = new ShipBlockStorage();
		storage.setBlockState(A_BLOCK, merge(Direction.WEST));
		box(storage, new BlockPos(1, 0, -1), new BlockPos(2, 0, 1), armor());
		return storage;
	}

	/** A à tourner d'un quart de tour : bloc de fusion vers le nord, plateau 3 × 2 derrière lui (z 1..2). */
	private static ShipBlockStorage quarterAbsorbed() {
		ShipBlockStorage storage = new ShipBlockStorage();
		storage.setBlockState(A_BLOCK, merge(Direction.NORTH));
		box(storage, new BlockPos(-1, 0, 1), new BlockPos(1, 0, 2), armor());
		return storage;
	}

	/**
	 * Pose A pour que son bloc de fusion soit exactement devant celui de S par la rotation {@code rotation} (repère de A →
	 * repère de S), plus un décalage monde et une rotation monde supplémentaire (degrés, autour de la verticale).
	 */
	static void align(ShipEntity s, BlockPos sBlock, Direction sFacing, ShipEntity a, BlockPos aBlock, AxisRotation rotation,
			Vector3d shift, double extraYawDegrees) {
		LocalMapping mapping = LocalMapping.merge(rotation, aBlock, sBlock, sFacing);
		Vec3 center = new Vec3(a.getCenterOfMass().x(), a.getCenterOfMass().y(), a.getCenterOfMass().z());
		Vec3 inS = mapping.apply(center);
		Vector3d world = s.getTransform().localToWorld(inS.x, inS.y, inS.z, new Vector3d()).add(shift);
		Quaterniond orientation = new Quaterniond().rotateY(Math.toRadians(extraYawDegrees)).mul(s.getTransform().rotation()).mul(rotation.toQuaternion());
		a.setPose(world, orientation);
	}

	private static LocalMapping mapping(AxisRotation rotation, Direction sFacing) {
		return LocalMapping.merge(rotation, A_BLOCK, S_BLOCK, sFacing);
	}

	// --- C5 : détection --------------------------------------------------------------------------------

	/**
	 * Refus en rafale (audit de sécurité de la 0.3.0) : deux vaisseaux d'équipages différents, six paires de blocs de fusion alignées à la
	 * fois. Un seul essai par {@link MergeService#SHIP_REFUSAL_COOLDOWN_TICKS} ticks, pas un par tick ; chaque paire de blocs a son tour.
	 * La cause du refus levée, la fusion se fait au plus tard au prochain essai, sans attendre le délai de la paire refusée.
	 */
	@GameTest(environment = PROTECTION, maxTicks = 200)
	public void refusedShipsWaitBetweenAttempts(GameTestHelper helper) {
		int pairs = 6;
		ShipBlockStorage survivor = new ShipBlockStorage();
		box(survivor, new BlockPos(0, 0, 0), new BlockPos(1, 0, pairs - 1), armor());
		box(survivor, new BlockPos(2, 0, 0), new BlockPos(2, 0, pairs - 1), merge(Direction.EAST));
		ShipBlockStorage absorbed = new ShipBlockStorage();
		box(absorbed, new BlockPos(0, 0, 0), new BlockPos(0, 0, pairs - 1), merge(Direction.WEST));
		box(absorbed, new BlockPos(1, 0, 0), new BlockPos(1, 0, pairs - 1), armor());
		ShipEntity s = TopologyTests.spawn(helper, survivor, new BlockPos(1, 10, 1));
		ShipEntity a = TopologyTests.spawn(helper, absorbed, new BlockPos(1, 28, 1));
		TestCleanups.always(helper, s::discard);
		TestCleanups.always(helper, a::discard);
		s.setOwner(UUID.randomUUID(), "Equipage1");
		a.setOwner(UUID.randomUUID(), "Equipage2");
		align(s, new BlockPos(2, 0, 0), Direction.EAST, a, BlockPos.ZERO, AxisRotation.IDENTITY, new Vector3d(0.05, 0.0, 0.0), 0.0);
		// Un essai refusé remet à zéro le décompte de ses deux blocs, et d'eux seuls.
		int[] counted = new int[pairs];
		List<Long> refusals = new ArrayList<>();
		List<Integer> refusedPairs = new ArrayList<>();
		Runnable observe = () -> {
			for (int z = 0; z < pairs; z++) {
				int ticks = TopologyTests.hosted(helper, s, new BlockPos(2, 0, z), MergeBlockEntity.class).alignedTicks();
				if (ticks < counted[z]) {
					refusals.add(helper.getLevel().getGameTime());
					refusedPairs.add(z);
				}
				counted[z] = ticks;
			}
		};
		long[] corrected = new long[1];
		helper.startSequence()
			.thenExecuteFor(ShipSettings.mergeAlignTicks + 3 * MergeService.SHIP_REFUSAL_COOLDOWN_TICKS, observe)
			.thenExecute(() -> {
				helper.assertTrue(refusals.size() >= 2 && refusals.size() <= 4, "essais refusés : " + refusals);
				for (int i = 1; i < refusals.size(); i++) {
					helper.assertTrue(refusals.get(i) - refusals.get(i - 1) >= MergeService.SHIP_REFUSAL_COOLDOWN_TICKS, "essais trop rapprochés : " + refusals);
				}
				helper.assertValueEqual(refusedPairs.stream().distinct().count(), (long) refusedPairs.size(), "paire refusée retentée avant les autres");
				a.setOwner(s.owner(), s.ownerName());
				corrected[0] = helper.getLevel().getGameTime();
			})
			.thenWaitUntil(() -> helper.assertTrue(a.isRemoved() || s.isRemoved(), "fusion attendue"))
			.thenExecute(() -> {
				long elapsed = helper.getLevel().getGameTime() - corrected[0];
				helper.assertTrue(elapsed <= MergeService.SHIP_REFUSAL_COOLDOWN_TICKS + 2, "second essai après " + elapsed + " ticks");
			})
			.thenSucceed();
	}

	/**
	 * Deux paires : la première alignée (0,05 bloc d'écart, 1°) compte ses ticks (état « aligning » des deux blocs, HUD),
	 * est interrompue (A écarté d'un bloc : décompte à zéro, état « idle »), puis fusionne 10 ticks après son retour, pas
	 * avant ; la seconde, désalignée de 15°, ne compte jamais. Les deux paires sont au-dessus du plafond de barrières (y = 10) : dans
	 * la zone, la seconde était dans le mur sud (z = 8) et A écarté touchait le mur est (x = 8).
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 120)
	public void alignmentCounter(GameTestHelper helper) {
		ShipEntity s = TopologyTests.spawn(helper, survivor(), new BlockPos(0, 10, 0));
		ShipEntity a = TopologyTests.spawn(helper, plainAbsorbed(), new BlockPos(1, 20, 1));
		ShipEntity s2 = TopologyTests.spawn(helper, survivor(), new BlockPos(0, 10, 8));
		ShipEntity a2 = TopologyTests.spawn(helper, plainAbsorbed(), new BlockPos(1, 26, 8));
		Vector3d gap = new Vector3d(0.05, 0.0, 0.0);
		align(s, S_BLOCK, Direction.EAST, a, A_BLOCK, AxisRotation.IDENTITY, gap, 1.0);
		align(s2, S_BLOCK, Direction.EAST, a2, A_BLOCK, AxisRotation.IDENTITY, gap, 15.0);
		long[] back = new long[1];
		int sCount = s.getStorage().blockCount();
		int aCount = a.getStorage().blockCount();
		helper.startSequence()
			.thenExecuteAfter(4, () -> {
				MergeBlockEntity counter = TopologyTests.hosted(helper, s, S_BLOCK, MergeBlockEntity.class);
				helper.assertTrue(counter.alignedTicks() >= 2 && counter.alignedTicks() < ShipSettings.mergeAlignTicks, "décompte en cours : "
					+ counter.alignedTicks());
				helper.assertValueEqual(s.getBlockState(S_BLOCK).getValue(MergeBlock.MERGE), MergeBlock.MergeState.ALIGNING, "état du bloc de S");
				helper.assertValueEqual(a.getBlockState(A_BLOCK).getValue(MergeBlock.MERGE), MergeBlock.MergeState.ALIGNING, "état du bloc de A");
				helper.assertTrue(MergeService.isAligning(s), "HUD : fusion en cours");
				helper.assertValueEqual(TopologyTests.hosted(helper, s2, S_BLOCK, MergeBlockEntity.class).alignedTicks(), 0, "15° : aucun décompte");
				// Interruption : A écarté d'un bloc.
				a.setPose(new Vector3d(a.getTransform().position()).add(1.0, 0.0, 0.0), a.getTransform().rotation());
			})
			.thenExecuteAfter(2, () -> {
				helper.assertValueEqual(TopologyTests.hosted(helper, s, S_BLOCK, MergeBlockEntity.class).alignedTicks(), 0, "décompte remis à zéro");
				helper.assertValueEqual(s.getBlockState(S_BLOCK).getValue(MergeBlock.MERGE), MergeBlock.MergeState.IDLE, "état remis au repos");
				helper.assertTrue(!a.isRemoved(), "pas de fusion pendant l'interruption");
				align(s, S_BLOCK, Direction.EAST, a, A_BLOCK, AxisRotation.IDENTITY, gap, 1.0);
				back[0] = helper.getLevel().getGameTime();
			})
			.thenWaitUntil(() -> helper.assertTrue(a.isRemoved(), "fusion attendue"))
			.thenExecute(() -> {
				long elapsed = helper.getLevel().getGameTime() - back[0];
				helper.assertTrue(elapsed >= ShipSettings.mergeAlignTicks - 1, "fusion trop tôt après le retour : " + elapsed + " ticks");
				helper.assertValueEqual(s.getStorage().blockCount(), sCount + aCount, "blocs fusionnés");
				helper.assertTrue(!a2.isRemoved() && s2.getStorage().blockCount() == sCount, "15° : aucune fusion");
				SpaceCraft.LOGGER.info("[ShipMergeTest] fusion {} ticks après le retour en alignement", elapsed);
				s.discard();
				s2.discard();
				a2.discard();
			})
			.thenSucceed();
	}

	/**
	 * Station ancrée (13 blocs) et vaisseau plus grand (43 blocs) alignés : la détection fusionne, la station survit
	 * (ancrée), reste immobile et ancrée.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 80)
	public void mergeIntoAnchoredStation(GameTestHelper helper) {
		ShipEntity station = TopologyTests.spawn(helper, survivor(), new BlockPos(0, 2, 0));
		station.setAnchored(true);
		ShipBlockStorage big = plainAbsorbed();
		box(big, new BlockPos(1, 1, -1), new BlockPos(4, 3, 1), armor());
		ShipEntity ship = TopologyTests.spawn(helper, big, new BlockPos(1, 20, 1));
		int total = station.getStorage().blockCount() + ship.getStorage().blockCount();
		helper.assertTrue(ship.getStorage().blockCount() > station.getStorage().blockCount(), "le vaisseau est le plus grand");
		align(station, S_BLOCK, Direction.EAST, ship, A_BLOCK, AxisRotation.IDENTITY, new Vector3d(), 0.0);
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(ship.isRemoved() || station.isRemoved(), "fusion attendue"))
			.thenExecute(() -> {
				helper.assertTrue(!station.isRemoved() && ship.isRemoved(), "la station ancrée survit");
				helper.assertValueEqual(station.getStorage().blockCount(), total, "blocs fusionnés");
				helper.assertTrue(station.isAnchored() && station.getVelocity().length() == 0.0 && station.getAngularVelocity().length() == 0.0,
					"station toujours ancrée et immobile");
				station.discard();
			})
			.thenSucceed();
	}

	// --- C6 : transaction ---------------------------------------------------------------------------------

	/** Hors du nez du poste de 6 cases (case devant le siège, (0, 1, 2)) et des pieds du joueur attaché ((0, 1, 1)). */
	private static final BlockPos A_CARGO = new BlockPos(1, 1, 1);
	private static final BlockPos A_DAMAGED = new BlockPos(1, 1, 2);
	private static final BlockPos A_BEACON = new BlockPos(-1, 1, 2);
	private static final BlockPos A_COCKPIT = new BlockPos(0, 1, 3);
	private static final BlockPos A_BATTERY = new BlockPos(1, 1, 3);
	private static final BlockPos A_MEDICAL = new BlockPos(-1, 1, 1);

	/** A tourné : bloc de fusion vers le nord, plateau 3 × 3 derrière (z 1..3), cargo, armure endommagée, balise, poste, salle médicale. */
	private static ShipBlockStorage richAbsorbed() {
		ShipBlockStorage storage = new ShipBlockStorage();
		storage.setBlockState(A_BLOCK, merge(Direction.NORTH));
		box(storage, new BlockPos(-1, 0, 1), new BlockPos(1, 0, 3), armor());
		storage.setBlockState(A_CARGO, ModBlocks.SMALL_CARGO_CONTAINER.defaultBlockState());
		storage.setBlockState(A_DAMAGED, armor().setValue(BuildStage.PROPERTY, BuildStage.DAMAGED));
		storage.setConstructionState(A_DAMAGED, new ConstructionState(5, 180.0F));
		storage.setBlockState(A_BEACON, ModBlocks.BEACON.defaultBlockState());
		Cockpits.put(storage, A_COCKPIT, Direction.NORTH);
		storage.setBlockState(A_BATTERY, ModBlocks.BATTERY.defaultBlockState());
		storage.setBlockState(A_MEDICAL, ModBlocks.MEDICAL_ROOM.defaultBlockState().setValue(SEBlock.FACING, Direction.EAST));
		return storage;
	}

	/**
	 * A tourné d'un quart de tour (rotation axiale exacte) fusionné dans S : somme des blocs, états tournés (poste vers
	 * l'ouest), contenus et construction, pilote rassis au poste transformé (entrée reprise), joueur attaché aux pieds
	 * transformés (position monde inchangée), GPS réindexé, relocalisation (résolution de A vers S), lien de réapparition
	 * réécrit ; A retiré. Puis S sauvegardé et relu : mêmes blocs et contenus.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 60)
	public void alignedMergeFuses(GameTestHelper helper) {
		ShipEntity s = TopologyTests.spawn(helper, survivor(), new BlockPos(0, 2, 0));
		ShipEntity a = TopologyTests.spawn(helper, richAbsorbed(), new BlockPos(2, 20, 2));
		ServerPlayer pilot = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(2, 23, 2), "merge-pilot");
		ServerPlayer walker = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(3, 23, 2), "merge-walker");
		ServerPlayer linked = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(1, 23, 2), "merge-linked");
		Runnable cleanup = () -> {
			pilot.stopRiding();
			ConstructionTests.remove(helper, pilot);
			ConstructionTests.remove(helper, walker);
			ConstructionTests.remove(helper, linked);
		};
		LocalMapping mapping = mapping(QUARTER, Direction.EAST);
		GpsRegistry gpsRegistry = GpsRegistry.get(helper.getLevel().getServer());
		// A doit avoir tické (balise publiée dans le registre GPS) avant la fusion.
		helper.startSequence().thenWaitUntil(() -> helper.assertTrue(gpsRegistry.find(a.getUUID(), A_BEACON).isPresent(), "entrée GPS de A"))
			.thenExecute(() -> mergeRich(helper, s, a, pilot, walker, linked, cleanup, mapping))
			.thenExecuteAfter(3, () -> reloadMerged(helper, s, pilot, walker, cleanup, mapping))
			.thenSucceed();
	}

	/**
	 * A, tourné d'un quart de tour, porte un générateur de gravité au champ allongé (7 × 9 × 3), incliné : après la fusion, le champ, en axes
	 * de la grille de S, a tourné avec lui (3 × 9 × 7), et l'attraction aussi.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 60)
	public void mergeTurnsTheGravityField(GameTestHelper helper) {
		BlockPos generator = new BlockPos(0, 1, 1);
		ShipBlockStorage absorbed = quarterAbsorbed();
		absorbed.setBlockState(generator, ModBlocks.GRAVITY_GENERATOR.defaultBlockState());
		ShipEntity s = TopologyTests.spawn(helper, survivor(), new BlockPos(0, 2, 0));
		ShipEntity a = TopologyTests.spawn(helper, absorbed, new BlockPos(2, 20, 2));
		helper.runAfterDelay(2, () -> {
			try {
				GravityGeneratorBlockEntity tilted = TopologyTests.hosted(helper, a, generator, GravityGeneratorBlockEntity.class);
				tilted.configure(3, 4, 1, -0.5F, true);
				tilted.configureTilt(30, -20);
				Vec3 expected = mapping(QUARTER, Direction.EAST).applyDirection(tilted.spec().pull().vector());
				align(s, S_BLOCK, Direction.EAST, a, A_BLOCK, QUARTER, new Vector3d(), 0.0);
				helper.assertValueEqual(MergeService.merge(s, S_BLOCK, a, A_BLOCK), MergeService.Result.MERGED, "fusion");
				GravityFieldSpec spec = TopologyTests.hosted(helper, s, mapping(QUARTER, Direction.EAST).apply(generator), GravityGeneratorBlockEntity.class).spec();
				helper.assertTrue(spec.hx() == 1 && spec.hy() == 4 && spec.hz() == 3, "demi-côtés après la fusion : " + spec);
				helper.assertTrue(spec.pull().down() == Direction.DOWN && spec.strength() == -0.5F, "sens et intensité gardés : " + spec);
				helper.assertTrue(spec.pull().vector().distanceTo(expected) < 1.0e-12, "attraction tournée avec la grille : " + spec + ", attendu " + expected);
			} finally {
				s.discard();
				a.discard();
			}
			helper.succeed();
		});
	}

	/**
	 * A, tourné d'un quart de tour, porte deux charnières sans tête : après la fusion, l'axe de chacune a tourné avec la grille et garde
	 * son sens. Celle face au nord (posée à l'ouest) n'a plus le sens par défaut de sa nouvelle orientation, celle face à l'est l'a encore.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 60)
	public void mergeKeepsTheHingeAxis(GameTestHelper helper) {
		BlockPos[] hinges = {new BlockPos(-1, 1, 1), new BlockPos(1, 1, 1)};
		Direction[] facings = {Direction.NORTH, Direction.EAST};
		ShipBlockStorage absorbed = quarterAbsorbed();
		for (int i = 0; i < hinges.length; i++) {
			absorbed.setBlockState(hinges[i], JointTests.base(ModBlocks.HINGE, facings[i]));
		}
		ShipEntity s = TopologyTests.spawn(helper, survivor(), new BlockPos(0, 2, 0));
		ShipEntity a = TopologyTests.spawn(helper, absorbed, new BlockPos(2, 20, 2));
		helper.runAfterDelay(2, () -> {
			try {
				Vector3d[] expected = new Vector3d[hinges.length];
				for (int i = 0; i < hinges.length; i++) {
					JointBaseBlockEntity base = TopologyTests.hosted(helper, a, hinges[i], JointBaseBlockEntity.class);
					helper.assertFalse(base.hasHead(), "préparation : charnière sans tête");
					expected[i] = QUARTER.transform(base.axis().axis().x(), base.axis().axis().y(), base.axis().axis().z(), new Vector3d());
				}
				align(s, S_BLOCK, Direction.EAST, a, A_BLOCK, QUARTER, new Vector3d(), 0.0);
				helper.assertValueEqual(MergeService.merge(s, S_BLOCK, a, A_BLOCK), MergeService.Result.MERGED, "fusion");
				for (int i = 0; i < hinges.length; i++) {
					JointBaseBlockEntity base = TopologyTests.hosted(helper, s, mapping(QUARTER, Direction.EAST).apply(hinges[i]), JointBaseBlockEntity.class);
					Direction facing = SEBlock.facing(base.getBlockState());
					helper.assertValueEqual(facing, QUARTER.apply(facings[i]), "face tournée");
					helper.assertTrue(base.axis().axis().distance(expected[i]) < 1.0e-9, "axe de la charnière face à " + facing + " : " + base.axis().axis()
						+ ", attendu " + expected[i]);
					Direction usual = JointAxis.hingeAxis(facing);
					boolean reversed = expected[i].dot(usual.getStepX(), usual.getStepY(), usual.getStepZ()) < 0.0;
					helper.assertValueEqual(reversed, i == 0, "préparation : sens opposé au sens par défaut, face à " + facing);
				}
			} finally {
				s.discard();
				a.discard();
			}
			helper.succeed();
		});
	}

	/**
	 * A, tourné d'un quart de tour, porte un projecteur décalé de (3, 0, 0) dont le plan est déjà construit : après la fusion, la
	 * projection, réglée en axes de la grille, est toujours sur les blocs venus de A, et sa couche choisie reste.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 60)
	public void mergeTurnsTheProjection(GameTestHelper helper) {
		BlueprintData plan = BlueprintGameTests.cornerPlan();
		BlockPos projector = new BlockPos(-1, 1, 1);
		BlockPos offset = new BlockPos(3, 0, 0);
		ShipBlockStorage absorbed = quarterAbsorbed();
		absorbed.setBlockState(new BlockPos(2, 0, 1), armor());
		BlueprintGameTests.addBuiltProjection(absorbed, projector, Direction.NORTH, plan, offset, AxisRotation.IDENTITY);
		ShipEntity s = TopologyTests.spawn(helper, survivor(), new BlockPos(0, 2, 0));
		ShipEntity a = TopologyTests.spawn(helper, absorbed, new BlockPos(2, 20, 2));
		helper.runAfterDelay(2, () -> {
			try {
				BlueprintGameTests.project(helper, TopologyTests.hosted(helper, a, projector, ProjectorBlockEntity.class), plan, offset, AxisRotation.IDENTITY);
				ProjectionLayers layers = new ProjectionLayers(ProjectionLayers.Mode.SINGLE, 1);
				TopologyTests.hosted(helper, a, projector, ProjectorBlockEntity.class).setLayers(layers);
				align(s, S_BLOCK, Direction.EAST, a, A_BLOCK, QUARTER, new Vector3d(), 0.0);
				helper.assertValueEqual(MergeService.merge(s, S_BLOCK, a, A_BLOCK), MergeService.Result.MERGED, "fusion");
				ProjectorBlockEntity merged = TopologyTests.hosted(helper, s, mapping(QUARTER, Direction.EAST).apply(projector), ProjectorBlockEntity.class);
				BlueprintGameTests.assertProjectionBuilt(helper, merged, "après la fusion");
				helper.assertValueEqual(merged.layers(), layers, "couche gardée, le haut est resté en haut");
			} finally {
				s.discard();
				a.discard();
			}
			helper.succeed();
		});
	}

	private static void mergeRich(GameTestHelper helper, ShipEntity s, ShipEntity a, ServerPlayer pilot, ServerPlayer walker, ServerPlayer linked,
			Runnable cleanup, LocalMapping mapping) {
		try {
			TopologyTests.hosted(helper, a, A_CARGO, CargoContainerBlockEntity.class).setItem(0, new ItemStack(Items.IRON_INGOT, 64));
			((BatteryBlockEntity) a.blockEntityHost().get(A_BATTERY)).setStored(BlockDefinitions.BATTERY.capacityMWh());
			helper.assertTrue(a.trySeat(pilot, A_COCKPIT) == InteractionResult.SUCCESS, "pilote assis dans A");
			PilotInput input = new PilotInput(0.0F, 0.0F, 0.0F, 0.0F, 0.5F, 0.0F);
			a.applyPilotInput(input, false);
			Vec3 feet = new Vec3(0.5, 1.0, 1.5);
			helper.assertTrue(ServerShipAttachments.serverAttach(walker, a, feet, 0.0F, 15.0F), "joueur attaché à A");
			RespawnService.link(linked, TopologyTests.hosted(helper, a, A_MEDICAL, MedicalRoomBlockEntity.class));
			int total = s.getStorage().blockCount() + a.getStorage().blockCount();
			UUID absorbed = a.getUUID();
			align(s, S_BLOCK, Direction.EAST, a, A_BLOCK, QUARTER, new Vector3d(), 0.0);
			Vec3 walkerWorld = AttachFrames.worldPosition(a.getTransform(), feet, walker.getEyeHeight());
			long now = helper.getLevel().getGameTime();
			helper.assertValueEqual(MergeService.merge(s, S_BLOCK, a, A_BLOCK), MergeService.Result.MERGED, "fusion");
			helper.assertTrue(a.isRemoved(), "A retiré");
			helper.assertValueEqual(s.getStorage().blockCount(), total, "somme des blocs");
			BlockState cockpit = s.getBlockState(mapping.apply(A_COCKPIT));
			helper.assertTrue(cockpit.is(ModBlocks.COCKPIT) && SEBlock.facing(cockpit) == Direction.WEST, "poste tourné vers l'ouest : " + cockpit);
			helper.assertValueEqual(SEBlock.facing(s.getBlockState(mapping.apply(A_BLOCK))), Direction.WEST, "bloc de fusion de A tourné");
			helper.assertValueEqual(s.getBlockState(S_BLOCK).getValue(MergeBlock.MERGE), MergeBlock.MergeState.IDLE, "bloc de fusion de S au repos");
			helper.assertValueEqual(TopologyTests.count(TopologyTests.hosted(helper, s, mapping.apply(A_CARGO), CargoContainerBlockEntity.class),
				Items.IRON_INGOT), 64, "contenu du cargo");
			helper.assertValueEqual(s.getConstructionState(mapping.apply(A_DAMAGED)), new ConstructionState(5, 180.0F), "construction");
			helper.assertTrue(pilot.getVehicle() == s && mapping.apply(A_COCKPIT).equals(s.seats().seatOf(pilot.getId())), "pilote rassis");
			helper.assertValueEqual(s.control().inputAt(now), input, "entrée du pilote reprise");
			ShipAttachment attachment = ShipAttachable.of(walker);
			helper.assertTrue(attachment != null && attachment.shipId == s.getId(), "joueur attaché à S");
			helper.assertTrue(attachment.feet.distanceTo(mapping.apply(feet)) < 1.0e-12, "pieds transformés : " + attachment.feet);
			Vec3 after = AttachFrames.worldPosition(s.getTransform(), attachment.feet, walker.getEyeHeight());
			helper.assertTrue(after.distanceTo(walkerWorld) < 1.0e-6, "position monde du joueur : écart " + after.distanceTo(walkerWorld));
			GpsRegistry gps = GpsRegistry.get(helper.getLevel().getServer());
			helper.assertTrue(gps.find(s.getUUID(), mapping.apply(A_BEACON)).isPresent() && gps.find(absorbed, A_BEACON).isEmpty(), "GPS réindexé");
			ShipRegistry registry = ShipRegistry.get(helper.getLevel().getServer());
			helper.assertTrue(registry.absorbedEpoch(absorbed).isPresent(), "absorption notée");
			ShipRegistry.Resolution resolution = registry.resolve(absorbed, A_MEDICAL, now);
			helper.assertTrue(resolution != null && resolution.ship().equals(s.getUUID()) && resolution.apply(A_MEDICAL).equals(mapping.apply(A_MEDICAL)),
				"relocalisation de A vers S : " + resolution);
			RespawnLink link = linked.getAttached(ModAttachments.RESPAWN_LINK);
			helper.assertTrue(link != null && link.ship().orElseThrow().equals(s.getUUID()) && link.stationPos().equals(mapping.apply(A_MEDICAL)),
				"lien de réapparition réécrit : " + link);
			StationMoves.Spot spot = StationMoves.get(helper.getLevel().getServer()).get(link.station());
			helper.assertTrue(spot != null && spot.place().equals(StationMoves.Place.of(link)), "place notée pour les joueurs absents : " + spot);
		} catch (RuntimeException | AssertionError e) {
			cleanup.run();
			s.discard();
			a.discard();
			throw e;
		}
	}

	private static void reloadMerged(GameTestHelper helper, ShipEntity s, ServerPlayer pilot, ServerPlayer walker, Runnable cleanup,
			LocalMapping mapping) {
		try {
			// Sauvegarde et rechargement après la fusion.
			pilot.stopRiding();
			ServerShipAttachments.forceDetach(walker, ServerShipAttachments.Reason.TELEPORT, false);
			CompoundTag saved = TopologyTests.save(helper, s);
			int count = s.getStorage().blockCount();
			s.remove(Entity.RemovalReason.UNLOADED_TO_CHUNK);
			ShipEntity reloaded = TopologyTests.read(helper, saved);
			helper.assertTrue(helper.getLevel().addFreshEntity(reloaded), "S relu ajouté");
			helper.assertValueEqual(reloaded.getStorage().blockCount(), count, "blocs relus");
			helper.assertValueEqual(TopologyTests.count(TopologyTests.hosted(helper, reloaded, mapping.apply(A_CARGO), CargoContainerBlockEntity.class),
				Items.IRON_INGOT), 64, "cargo relu");
			reloaded.discard();
		} finally {
			cleanup.run();
		}
	}

	/** A est un coffre 5 × 5 × 5 (27 cases à 60 % d'O2) tourné d'un quart de tour : la pièce est retrouvée dans S, même O2. */
	/**
	 * Lot G (test croisé) : un objet et un mouton posés sur le plateau de l'absorbé, embarqués ; fusion d'un quart de tour. Ils
	 * passent sur le survivant dans le même tick, sans détachement intermédiaire : pieds transformés par l'application de la
	 * fusion ({@code M·(p − ½) + t + ½}), placés à {@code T_S(pieds)}, au sol, et y restent les ticks suivants ; un seul
	 * exemplaire de chacun.
	 */
	/** Raisons des détachements suivis de l'objet puis du mouton ({@link TestHooks#watchDetaches}). */
	private static List<String> detachesOf(Entity item, Entity sheep) {
		List<String> reasons = new ArrayList<>();
		TestHooks.detachesOf(item.getUUID()).forEach(reason -> reasons.add("objet : " + reason));
		TestHooks.detachesOf(sheep.getUUID()).forEach(reason -> reasons.add("mouton : " + reason));
		return reasons;
	}

	@GameTest(environment = NO_GRAVITY, maxTicks = 200)
	public void mergeCarriesCarriedEntities(GameTestHelper helper) {
		ShipEntity s = TopologyTests.spawn(helper, survivor(), new BlockPos(0, 2, 0));
		ShipEntity a = TopologyTests.spawn(helper, quarterAbsorbed(), new BlockPos(2, 20, 2));
		// Plateau de A : x de 1 à 3, z de 3 à 4 (relatif), dessus en y = 21.
		ItemEntity item = helper.spawnItem(Items.DIAMOND, new Vec3(1.5, 21.5, 3.5));
		Sheep sheep = helper.spawnWithNoFreeWill(EntityTypes.SHEEP, new Vec3(3.5, 21.3, 4.5));
		// Marque propre à ce test : seuls ses objet et mouton sont comptés (les tests voisins du lot en posent aussi).
		String mark = TEST_MARK + UUID.randomUUID();
		item.addTag(mark);
		sheep.addTag(mark);
		Vec3[] feet = new Vec3[2];
		// Détachements comptés pour ces deux entités seulement (le compteur global bouge avec les tests voisins du lot).
		TestHooks.watchDetaches(item.getUUID());
		TestHooks.watchDetaches(sheep.getUUID());
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(CarriedEntities.isCarried(item) && CarriedEntities.isCarried(sheep)
				&& ShipAttachable.of(item).onGround && ShipAttachable.of(sheep).onGround && ShipAttachable.of(item).shipId == a.getId()
				&& ShipAttachable.of(sheep).shipId == a.getId(), "objet et mouton pas encore posés sur A"))
			.thenExecute(() -> {
				feet[0] = ShipAttachable.of(item).feet;
				feet[1] = ShipAttachable.of(sheep).feet;
				List<String> before = detachesOf(item, sheep);
				align(s, S_BLOCK, Direction.EAST, a, A_BLOCK, QUARTER, new Vector3d(), 0.0);
				helper.assertValueEqual(MergeService.merge(s, S_BLOCK, a, A_BLOCK), MergeService.Result.MERGED, "fusion");
				helper.assertTrue(detachesOf(item, sheep).equals(before), "détachement intermédiaire pendant la fusion : " + detachesOf(item, sheep));
				checkCarriedOnSurvivor(helper, s, item, sheep, feet, "fusion");
			})
			.thenExecuteAfter(5, () -> {
				checkCarriedOnSurvivor(helper, s, item, sheep, feet, "cinq ticks après");
				List<String> detached = detachesOf(item, sheep);
				TestHooks.unwatchDetaches(item.getUUID());
				TestHooks.unwatchDetaches(sheep.getUUID());
				helper.assertTrue(detached.isEmpty(), "aucun détachement de l'objet ni du mouton depuis la pose : " + detached);
				item.discard();
				sheep.discard();
				s.discard();
			})
			.thenSucceed();
	}

	private static void checkCarriedOnSurvivor(GameTestHelper helper, ShipEntity s, ItemEntity item, Sheep sheep, Vec3[] feet, String moment) {
		LocalMapping mapping = mapping(QUARTER, Direction.EAST);
		List<Entity> aboard = CarriedEntities.carriedBy(s);
		helper.assertTrue(aboard.size() == 2 && aboard.contains(item) && aboard.contains(sheep), moment + " : embarqués sur S " + aboard);
		Entity[] entities = {item, sheep};
		for (int i = 0; i < 2; i++) {
			ShipAttachment attachment = ShipAttachable.of(entities[i]);
			helper.assertTrue(attachment != null && attachment.shipId == s.getId(), moment + " : " + entities[i] + " attaché à S");
			Vec3 expectedFeet = mapping.apply(feet[i]);
			helper.assertTrue(attachment.feet.distanceTo(expectedFeet) < 1.0e-9, moment + " : pieds " + attachment.feet + " au lieu de " + expectedFeet);
			Vec3 expected = AttachFrames.worldPosition(s.getTransform(), attachment.feet, AttachFrames.anchorHeight(entities[i]));
			double error = entities[i].position().distanceTo(expected);
			helper.assertTrue(error < 1.0e-6, moment + " : " + entities[i] + " à " + error + " bloc de T(pieds)");
			helper.assertTrue(attachment.onGround, moment + " : " + entities[i] + " au sol");
		}
		// Seuls les entités marquées par ce test (une copie dupliquée porterait la même marque) : les voisins n'interfèrent plus.
		String mark = item.entityTags().stream().filter(tag -> tag.startsWith(TEST_MARK)).findFirst().orElseThrow();
		int diamonds = helper.getLevel().getEntitiesOfClass(ItemEntity.class, new net.minecraft.world.phys.AABB(helper.absolutePos(BlockPos.ZERO)).inflate(40.0),
			entity -> entity.getItem().is(Items.DIAMOND) && entity.entityTags().contains(mark)).size();
		int sheepCount = helper.getLevel().getEntitiesOfClass(Sheep.class, new net.minecraft.world.phys.AABB(helper.absolutePos(BlockPos.ZERO)).inflate(40.0),
			entity -> entity.entityTags().contains(mark)).size();
		helper.assertTrue(diamonds == 1 && sheepCount == 1, moment + " : " + diamonds + " diamant(s), " + sheepCount + " mouton(s)");
	}

	@GameTest(environment = NO_GRAVITY, maxTicks = 40)
	public void mergeCarriesRoomOxygen(GameTestHelper helper) {
		ShipEntity s = TopologyTests.spawn(helper, survivor(), new BlockPos(0, 2, 0));
		ShipBlockStorage shell = new ShipBlockStorage();
		shell.setBlockState(A_BLOCK, merge(Direction.NORTH));
		for (BlockPos pos : BlockPos.betweenClosed(-2, -2, 1, 2, 2, 5)) {
			if (Math.abs(pos.getX()) == 2 || Math.abs(pos.getY()) == 2 || pos.getZ() == 1 || pos.getZ() == 5) {
				shell.setBlockState(pos, armor());
			}
		}
		ShipEntity a = TopologyTests.spawn(helper, shell, new BlockPos(2, 23, 2));
		BlockPos center = new BlockPos(0, 0, 3);
		Room room = a.rooms().computeNow(center.asLong(), helper.getLevel().getGameTime());
		helper.assertTrue(room != null && room.status() == RoomStatus.SEALED && room.volume() == 27, "pièce de A : " + room);
		a.rooms().setOxygen(room, 0.6 * room.capacity());
		double litres = room.oxygen();
		align(s, S_BLOCK, Direction.EAST, a, A_BLOCK, QUARTER, new Vector3d(), 0.0);
		helper.assertValueEqual(MergeService.merge(s, S_BLOCK, a, A_BLOCK), MergeService.Result.MERGED, "fusion");
		BlockPos mapped = mapping(QUARTER, Direction.EAST).apply(center);
		Room moved = s.rooms().computeNow(mapped.asLong(), helper.getLevel().getGameTime());
		helper.assertTrue(moved != null && moved.status() == RoomStatus.SEALED && moved.volume() == 27, "pièce dans S : " + moved);
		helper.assertTrue(Math.abs(moved.oxygen() - litres) <= 1.0e-6, "O2 : " + moved.oxygen() + " au lieu de " + litres);
		s.discard();
		helper.succeed();
	}

	/**
	 * Fusion basculée (rotation axiale hors verticale : l'est de A vers le bas de S) : refusée avec un escalier à bord (demi-
	 * bloc non tournable, rien n'est modifié), acceptée sans lui ; le bloc de fusion de A est tourné vers le bas.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 40)
	public void unrotatableRefused(GameTestHelper helper) {
		ShipBlockStorage top = new ShipBlockStorage();
		box(top, new BlockPos(0, 0, 0), new BlockPos(2, 0, 2), armor());
		BlockPos up = new BlockPos(1, 1, 1);
		top.setBlockState(up, merge(Direction.UP));
		ShipEntity s = TopologyTests.spawn(helper, top, new BlockPos(0, 2, 0));
		ShipBlockStorage tilted = new ShipBlockStorage();
		tilted.setBlockState(A_BLOCK, merge(Direction.EAST));
		tilted.setBlockState(new BlockPos(-1, 0, 0), armor());
		tilted.setBlockState(new BlockPos(-1, 1, 0), Blocks.OAK_STAIRS.defaultBlockState());
		ShipEntity a = TopologyTests.spawn(helper, tilted, new BlockPos(2, 23, 2));
		AxisRotation tilt = AxisRotation.nearest(new Quaterniond().rotateZ(-Math.PI / 2.0));
		helper.assertTrue(!tilt.isYawOnly() && tilt.apply(Direction.EAST) == Direction.DOWN, "rotation basculée : " + tilt);
		align(s, up, Direction.UP, a, A_BLOCK, tilt, new Vector3d(), 0.0);
		int countS = s.getStorage().blockCount();
		helper.assertValueEqual(MergeService.merge(s, up, a, A_BLOCK), MergeService.Result.UNROTATABLE, "escalier non tournable");
		helper.assertTrue(!a.isRemoved() && s.getStorage().blockCount() == countS, "rien n'est modifié");
		a.setBlockState(new BlockPos(-1, 1, 0), Blocks.AIR.defaultBlockState());
		helper.assertValueEqual(MergeService.merge(s, up, a, A_BLOCK), MergeService.Result.MERGED, "fusion basculée sans l'escalier");
		BlockPos mergedA = LocalMapping.merge(tilt, A_BLOCK, up, Direction.UP).apply(A_BLOCK);
		BlockState state = s.getBlockState(mergedA);
		helper.assertTrue(state.is(ModBlocks.MERGE_BLOCK) && SEBlock.facing(state) == Direction.DOWN, "bloc de fusion de A tourné vers le bas : " + state);
		s.discard();
		helper.succeed();
	}

	/** Un bloc de A tomberait sur le bloc de fusion de S : refus, rien n'est modifié. */
	@GameTest(environment = NO_GRAVITY, maxTicks = 20)
	public void overlapRefused(GameTestHelper helper) {
		ShipEntity s = TopologyTests.spawn(helper, survivor(), new BlockPos(0, 2, 0));
		ShipBlockStorage storage = plainAbsorbed();
		storage.setBlockState(new BlockPos(-1, 0, 0), armor());
		ShipEntity a = TopologyTests.spawn(helper, storage, new BlockPos(1, 20, 1));
		align(s, S_BLOCK, Direction.EAST, a, A_BLOCK, AxisRotation.IDENTITY, new Vector3d(), 0.0);
		int countS = s.getStorage().blockCount();
		int countA = a.getStorage().blockCount();
		helper.assertValueEqual(MergeService.merge(s, S_BLOCK, a, A_BLOCK), MergeService.Result.OVERLAP, "chevauchement");
		helper.assertTrue(!a.isRemoved() && s.getStorage().blockCount() == countS && a.getStorage().blockCount() == countA, "rien n'est modifié");
		helper.assertTrue(ShipRegistry.get(helper.getLevel().getServer()).absorbedEpoch(a.getUUID()).isEmpty(), "aucune absorption notée");
		s.discard();
		a.discard();
		helper.succeed();
	}

	/**
	 * Au-delà de {@link ShipSettings#MAX_BLOCKS} (somme des deux moins un) : refus, rien n'est modifié ; à 0 (pas de limite), la
	 * même fusion a lieu.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 20)
	public void tooLargeRefused(GameTestHelper helper) {
		ShipEntity s = TopologyTests.spawn(helper, survivor(), new BlockPos(0, 2, 0));
		ShipEntity a = TopologyTests.spawn(helper, plainAbsorbed(), new BlockPos(1, 20, 1));
		align(s, S_BLOCK, Direction.EAST, a, A_BLOCK, AxisRotation.IDENTITY, new Vector3d(), 0.0);
		int total = s.getStorage().blockCount() + a.getStorage().blockCount();
		int previous = ShipSettings.MAX_BLOCKS.get();
		try {
			// Réglage changé et rétabli dans le même appel (thread du serveur) : aucun autre test ne le voit.
			ShipSettings.MAX_BLOCKS.set(total - 1);
			helper.assertValueEqual(MergeService.merge(s, S_BLOCK, a, A_BLOCK), MergeService.Result.TOO_LARGE, "trop grand");
			helper.assertTrue(!a.isRemoved() && s.getStorage().blockCount() + a.getStorage().blockCount() == total, "rien n'est modifié");
			ShipSettings.MAX_BLOCKS.set(0);
			helper.assertValueEqual(MergeService.merge(s, S_BLOCK, a, A_BLOCK), MergeService.Result.MERGED, "0 : pas de limite");
		} finally {
			ShipSettings.MAX_BLOCKS.set(previous);
		}
		helper.assertTrue(a.isRemoved() && s.getStorage().blockCount() == total, "fusionné : " + s.getStorage().blockCount());
		s.discard();
		helper.succeed();
	}

	/** Deux vaisseaux en mouvement fusionnés : quantité de mouvement (1e-9) et moment cinétique (1e-6) conservés. */
	@GameTest(environment = NO_GRAVITY, maxTicks = 20)
	public void momentumConserved(GameTestHelper helper) {
		ShipEntity s = TopologyTests.spawn(helper, survivor(), new BlockPos(0, 2, 0));
		ShipEntity a = TopologyTests.spawn(helper, quarterAbsorbed(), new BlockPos(1, 20, 1));
		align(s, S_BLOCK, Direction.EAST, a, A_BLOCK, QUARTER, new Vector3d(), 0.0);
		s.setVelocity(new Vector3d(1.0, 0.5, -0.25));
		s.setAngularVelocity(new Vector3d(0.0, 0.1, 0.02));
		a.setVelocity(new Vector3d(-0.5, 0.25, 0.75));
		a.setAngularVelocity(new Vector3d(0.03, -0.05, 0.0));
		double massS = s.getMass();
		double massA = a.getMass();
		Vector3d momentum = new Vector3d(s.getVelocity()).mul(massS).add(new Vector3d(a.getVelocity()).mul(massA));
		Vector3d positionS = TopologyTests.copy(s.getTransform().position());
		Vector3d positionA = TopologyTests.copy(a.getTransform().position());
		Matrix3d inertiaS = worldInertia(s);
		Matrix3d inertiaA = worldInertia(a);
		Vector3d vS = TopologyTests.copy(s.getVelocity());
		Vector3d vA = TopologyTests.copy(a.getVelocity());
		Vector3d wS = TopologyTests.copy(s.getAngularVelocity());
		Vector3d wA = TopologyTests.copy(a.getAngularVelocity());
		helper.assertValueEqual(MergeService.merge(s, S_BLOCK, a, A_BLOCK), MergeService.Result.MERGED, "fusion");
		Vector3d center = TopologyTests.copy(s.getTransform().position());
		Vector3d after = new Vector3d(s.getVelocity()).mul(s.getMass());
		helper.assertTrue(after.distance(momentum) <= 1.0e-9 * momentum.length(), "quantité de mouvement : " + after + " au lieu de " + momentum);
		Vector3d l0 = inertiaS.transform(new Vector3d(wS)).add(new Vector3d(positionS).sub(center).cross(vS).mul(massS))
			.add(inertiaA.transform(new Vector3d(wA))).add(new Vector3d(positionA).sub(center).cross(vA).mul(massA));
		Vector3d l1 = worldInertia(s).transform(new Vector3d(s.getAngularVelocity()));
		helper.assertTrue(l1.distance(l0) <= 1.0e-6 * Math.max(1.0, l0.length()), "moment cinétique : " + l1 + " au lieu de " + l0);
		SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[ShipMergeTest] quantité de mouvement : écart %.3e ; moment cinétique : écart %.3e",
			after.distance(momentum), l1.distance(l0)));
		s.discard();
		helper.succeed();
	}

	private static Matrix3d worldInertia(ShipEntity ship) {
		Matrix3d r = ship.getTransform().rotation().get(new Matrix3d());
		return new Matrix3d(r).mul(ship.getInertia(new Matrix3d())).mul(new Matrix3d(r).transpose());
	}

	/** Protection active, propriétaires différents : refus ; même propriétaire : fusion. */
	@GameTest(environment = PROTECTION, maxTicks = 20)
	public void mergeDeniedWithoutRights(GameTestHelper helper) {
		ShipEntity s = TopologyTests.spawn(helper, survivor(), new BlockPos(0, 2, 0));
		ShipEntity a = TopologyTests.spawn(helper, plainAbsorbed(), new BlockPos(1, 20, 1));
		UUID first = UUID.randomUUID();
		s.setOwner(first, "merge-owner-1");
		a.setOwner(UUID.randomUUID(), "merge-owner-2");
		align(s, S_BLOCK, Direction.EAST, a, A_BLOCK, AxisRotation.IDENTITY, new Vector3d(), 0.0);
		helper.assertValueEqual(MergeService.merge(s, S_BLOCK, a, A_BLOCK), MergeService.Result.DENIED, "équipages différents");
		helper.assertTrue(!a.isRemoved(), "rien n'est modifié");
		a.setOwner(first, "merge-owner-1");
		helper.assertValueEqual(MergeService.merge(s, S_BLOCK, a, A_BLOCK), MergeService.Result.MERGED, "même propriétaire");
		s.discard();
		helper.succeed();
	}

	/** Siège de pilotage posé sur le plateau d'un vaisseau des tests de fusion forcée (audit du 2026-12-05, 2.C1). */
	private static final BlockPos MERGE_SEAT = new BlockPos(1, 1, 1);
	/** Connecteur du survivant (vers le sud, derrière son plateau) et de l'absorbé (vers le sud, au bout du sien). */
	private static final BlockPos SURVIVOR_CONNECTOR = new BlockPos(1, 0, 3);
	private static final BlockPos ABSORBED_CONNECTOR = new BlockPos(2, 0, 2);

	private static BlockState pilotSeat() {
		return ModBlocks.PILOT_SEAT.defaultBlockState().setValue(SEBlock.FACING, Direction.NORTH);
	}

	/** Vaisseau T d'un tiers : un connecteur vers le nord, verrouillé (tout de suite, sans alignement) à {@code ship}. */
	private static ShipEntity lockedPartner(GameTestHelper helper, OwnershipGameTests.Cast cast, ShipEntity ship, BlockPos connector,
		BlockPos origin, ServerPlayer owner) {
		ShipEntity partner = spawnLater(helper, cast, DockingTests.blocks(BlockPos.ZERO, DockingTests.connector(Direction.NORTH)), origin);
		partner.setOwner(owner.getUUID(), owner.getScoreboardName());
		helper.assertValueEqual(DockingTests.docking(helper).lockForTests(ship, connector, partner, BlockPos.ZERO), DockingService.LockResult.LOCKED,
			"lien de départ vers le vaisseau du tiers");
		return partner;
	}

	/** Vaisseau posé, retiré à la fermeture du scénario. */
	private static ShipEntity spawnLater(GameTestHelper helper, OwnershipGameTests.Cast cast, ShipBlockStorage storage, BlockPos origin) {
		ShipEntity ship = TopologyTests.spawn(helper, storage, origin);
		return cast.later(ship, ship::discard);
	}

	/**
	 * Audit du 2026-12-05, 2.C1, protection active. Vaisseau public P (siège de pilotage, connecteur verrouillé au vaisseau T de
	 * B), vaisseau S de A collé à son bloc de fusion : sans pilote, ou piloté par B (étranger), P ne fusionne pas (« fusion
	 * forcée ») ; piloté par C (allié de A), il fusionne, le vaisseau fusionné prend le propriétaire de A et le lien vers T, non
	 * allié à A, est déverrouillé des deux côtés. Dans l'autre sens, seul compte le pilote du côté public : A aux commandes de
	 * son vaisseau S2, un vaisseau public P2 sans pilote collé contre S2 ne fusionne pas ; A assis dans P2, S2 l'absorbe, reste
	 * à A, et le lien repris de P2 vers le vaisseau T2 de B est déverrouillé.
	 */
	@GameTest(environment = PROTECTION, maxTicks = 60)
	public void forcedMergeNeedsAPilotOfTheOwnersCrew(GameTestHelper helper) {
		OwnershipGameTests.Cast cast = OwnershipGameTests.cast(helper, new BlockPos(0, 1, 7));
		ShipEntity[] ships = new ShipEntity[6];
		try {
			ShipBlockStorage publicStorage = survivor();
			publicStorage.setBlockState(MERGE_SEAT, pilotSeat());
			publicStorage.setBlockState(SURVIVOR_CONNECTOR, DockingTests.connector(Direction.SOUTH));
			ships[0] = spawnLater(helper, cast, publicStorage, new BlockPos(0, 2, 0));
			ships[1] = spawnLater(helper, cast, plainAbsorbed(), new BlockPos(1, 20, 1));
			ships[1].setOwner(cast.a.getUUID(), cast.a.getScoreboardName());
			ships[2] = lockedPartner(helper, cast, ships[0], SURVIVOR_CONNECTOR, new BlockPos(1, 2, 5), cast.b);
		} catch (RuntimeException | Error failure) {
			cast.close(helper);
			throw failure;
		}
		ShipEntity p = ships[0];
		ShipEntity s = ships[1];
		ShipEntity t = ships[2];
		helper.startSequence()
			.thenExecuteAfter(2, cast.guard(helper, () -> {
				align(p, S_BLOCK, Direction.EAST, s, A_BLOCK, AxisRotation.IDENTITY, new Vector3d(), 0.0);
				helper.assertValueEqual(MergeService.merge(p, S_BLOCK, s, A_BLOCK), MergeService.Result.UNPILOTED, "sans pilote");
				helper.assertValueEqual(p.trySeat(cast.b, MERGE_SEAT), InteractionResult.SUCCESS, "B aux commandes du vaisseau public");
			}))
			.thenExecuteAfter(1, cast.guard(helper, () -> {
				align(p, S_BLOCK, Direction.EAST, s, A_BLOCK, AxisRotation.IDENTITY, new Vector3d(), 0.0);
				helper.assertValueEqual(MergeService.merge(p, S_BLOCK, s, A_BLOCK), MergeService.Result.UNPILOTED, "vaisseau public piloté par B");
				helper.assertTrue(!s.isRemoved() && p.owner() == null, "rien n'est modifié");
				cast.b.stopRiding();
				helper.assertValueEqual(p.trySeat(cast.c, MERGE_SEAT), InteractionResult.SUCCESS, "C aux commandes du vaisseau public");
			}))
			.thenExecuteAfter(1, cast.guard(helper, () -> {
				align(p, S_BLOCK, Direction.EAST, s, A_BLOCK, AxisRotation.IDENTITY, new Vector3d(), 0.0);
				helper.assertValueEqual(MergeService.merge(p, S_BLOCK, s, A_BLOCK), MergeService.Result.MERGED, "vaisseau public piloté par C");
				helper.assertTrue(cast.a.getUUID().equals(p.owner()), "propriétaire de A non hérité : " + p.owner());
				helper.assertTrue(!p.dock().hasLinks() && !t.dock().hasLinks(), "lien vers le vaisseau de B gardé après la fusion");
				cast.c.stopRiding();
			}))
			.thenExecuteAfter(1, cast.guard(helper, () -> {
				p.discard();
				t.discard();
				ShipBlockStorage ownedStorage = survivor();
				ownedStorage.setBlockState(MERGE_SEAT, pilotSeat());
				ships[3] = spawnLater(helper, cast, ownedStorage, new BlockPos(0, 2, 0));
				ships[3].setOwner(cast.a.getUUID(), cast.a.getScoreboardName());
				ShipBlockStorage publicAbsorbed = plainAbsorbed();
				publicAbsorbed.setBlockState(ABSORBED_CONNECTOR, DockingTests.connector(Direction.SOUTH));
				publicAbsorbed.setBlockState(MERGE_SEAT, pilotSeat());
				ships[4] = spawnLater(helper, cast, publicAbsorbed, new BlockPos(1, 20, 1));
				ships[5] = lockedPartner(helper, cast, ships[4], ABSORBED_CONNECTOR, new BlockPos(3, 20, 5), cast.b);
				helper.assertValueEqual(ships[3].trySeat(cast.a, MERGE_SEAT), InteractionResult.SUCCESS, "A aux commandes de son vaisseau");
			}))
			.thenExecuteAfter(1, cast.guard(helper, () -> {
				ShipEntity s2 = ships[3];
				align(s2, S_BLOCK, Direction.EAST, ships[4], A_BLOCK, AxisRotation.IDENTITY, new Vector3d(), 0.0);
				helper.assertValueEqual(MergeService.merge(s2, S_BLOCK, ships[4], A_BLOCK), MergeService.Result.UNPILOTED,
					"A pilote S2, vaisseau public sans pilote collé contre lui");
				helper.assertTrue(!ships[4].isRemoved() && ships[4].dock().hasLinks(), "rien n'est modifié");
				cast.a.stopRiding();
				helper.assertValueEqual(ships[4].trySeat(cast.a, MERGE_SEAT), InteractionResult.SUCCESS, "A aux commandes du vaisseau public");
			}))
			.thenExecuteAfter(1, cast.last(helper, () -> {
				ShipEntity s2 = ships[3];
				align(s2, S_BLOCK, Direction.EAST, ships[4], A_BLOCK, AxisRotation.IDENTITY, new Vector3d(), 0.0);
				helper.assertValueEqual(MergeService.merge(s2, S_BLOCK, ships[4], A_BLOCK), MergeService.Result.MERGED, "vaisseau public piloté par A");
				helper.assertTrue(cast.a.getUUID().equals(s2.owner()), "propriétaire perdu : " + s2.owner());
				helper.assertTrue(!s2.dock().hasLinks() && !ships[5].dock().hasLinks(), "lien repris vers le vaisseau de B gardé");
				cast.a.stopRiding();
			}))
			.thenSucceed();
	}

	/**
	 * Solo inchangé (protection coupée, audit du 2026-12-05, 2.C1) : un ancien vaisseau sans propriétaire absorbe le vaisseau du
	 * joueur comme avant, et reste sans propriétaire.
	 */
	@GameTest(environment = PROTECTION_OFF, maxTicks = 20)
	public void ownerlessMergeUnchangedWithoutProtection(GameTestHelper helper) {
		ShipEntity s = TopologyTests.spawn(helper, survivor(), new BlockPos(0, 2, 0));
		ShipEntity a = TopologyTests.spawn(helper, plainAbsorbed(), new BlockPos(1, 20, 1));
		a.setOwner(UUID.randomUUID(), "solo-player");
		align(s, S_BLOCK, Direction.EAST, a, A_BLOCK, AxisRotation.IDENTITY, new Vector3d(), 0.0);
		helper.assertValueEqual(MergeService.merge(s, S_BLOCK, a, A_BLOCK), MergeService.Result.MERGED, "fusion en solo");
		helper.assertTrue(s.owner() == null, "le vaisseau fusionné reste sans propriétaire, comme avant");
		s.discard();
		helper.succeed();
	}

	// --- C7 : garde anti-duplication --------------------------------------------------------------------

	/**
	 * Copie de A sauvegardée avant la fusion puis chargée après (plantage entre deux écritures) : périmée à son chargement
	 * (ni indexée, ni gardée au registre), retirée en fin de tick ; S inchangé.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 20)
	public void absorbedCopyDiscardedOnLoad(GameTestHelper helper) {
		ShipEntity s = TopologyTests.spawn(helper, survivor(), new BlockPos(0, 2, 0));
		ShipEntity a = TopologyTests.spawn(helper, plainAbsorbed(), new BlockPos(1, 20, 1));
		CompoundTag before = TopologyTests.save(helper, a);
		align(s, S_BLOCK, Direction.EAST, a, A_BLOCK, AxisRotation.IDENTITY, new Vector3d(), 0.0);
		helper.assertValueEqual(MergeService.merge(s, S_BLOCK, a, A_BLOCK), MergeService.Result.MERGED, "fusion");
		int count = s.getStorage().blockCount();
		ShipEntity copy = TopologyTests.read(helper, before);
		helper.assertTrue(helper.getLevel().addFreshEntity(copy), "copie d'avant la fusion chargée");
		helper.assertTrue(copy.isStaleCopy(), "copie périmée à son chargement");
		helper.assertTrue(ShipRegistry.get(helper.getLevel().getServer()).get(copy.getUUID()) == null, "copie absente du registre");
		helper.runAfterDelay(2, () -> {
			helper.assertTrue(copy.isRemoved(), "copie retirée");
			helper.assertValueEqual(s.getStorage().blockCount(), count, "S inchangé");
			s.discard();
			helper.succeed();
		});
	}
}
