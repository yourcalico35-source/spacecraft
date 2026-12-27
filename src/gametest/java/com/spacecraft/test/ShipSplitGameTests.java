package com.spacecraft.test;

import static com.spacecraft.test.TopologyTests.NO_GRAVITY;
import static com.spacecraft.test.TopologyTests.SHIP_PERF;
import static com.spacecraft.test.TopologyTests.armor;
import static com.spacecraft.test.TopologyTests.box;

import com.spacecraft.SpaceCraft;
import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.content.blockentity.CargoContainerBlockEntity;
import com.spacecraft.content.blockentity.life.MedicalRoomBlockEntity;
import com.spacecraft.core.TestHooks;
import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.gps.GpsEntry;
import com.spacecraft.gps.GpsRegistry;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.grid.construction.ConstructionState;
import com.spacecraft.pressure.Room;
import com.spacecraft.pressure.RoomStatus;
import com.spacecraft.registry.ModAttachments;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipRegistry;
import com.spacecraft.ship.assembly.ShipSplitter;
import com.spacecraft.ship.attach.AttachFrames;
import com.spacecraft.ship.attach.CarriedEntities;
import com.spacecraft.ship.attach.ServerShipAttachments;
import com.spacecraft.ship.attach.ShipAttachable;
import com.spacecraft.ship.attach.ShipAttachment;
import com.spacecraft.ship.control.PilotInput;
import com.spacecraft.ship.dock.DockLink;
import com.spacecraft.ship.dock.DockingService;
import com.spacecraft.ship.dock.LocalTransform;
import com.spacecraft.ship.dock.ShipCluster;
import com.spacecraft.ship.math.ShipTransform;
import com.spacecraft.ship.physics.BlockMass;
import com.spacecraft.ship.physics.MassProperties;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.survival.respawn.RespawnLink;
import com.spacecraft.survival.respawn.RespawnService;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongSet;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.HashedStack;
import net.minecraft.network.protocol.game.ServerboundContainerClickPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.joml.Vector3d;

/**
 * Scission (P8_DESIGN §6.2 à §6.4, §15 lot C, étapes C2 à C4) : retrait sans coupure, pont coupé (masses, centres de masse,
 * vitesses {@code v + ω×r} et quantité de mouvement), contenus et construction conservés (puis relus), O2 d'une pièce,
 * pilote assis, joueurs attachés, entité embarquée, lien de réapparition (en ligne et résolu par le registre), GPS, lien
 * d'amarrage (scission d'un membre d'un groupe), menu fermé sans duplication, échec d'ajout sans effet, dissolution d'une
 * torche, coût. Gravité coupée (sauf la mesure de coût).
 */
public class ShipSplitGameTests {
	private static final BlockState AIR = Blocks.AIR.defaultBlockState();

	// --- C2 : file et phase de topologie -----------------------------------------------------------

	/**
	 * Anneau de 16 blocs : un retrait ne coupe rien (les deux fronts se rejoignent) ; le retrait d'une feuille ne visite
	 * rien. La phase de topologie du niveau traite elle-même un retrait noté (sans appel direct).
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 20)
	public void noSplitWithoutDisconnection(GameTestHelper helper) {
		ShipBlockStorage storage = new ShipBlockStorage();
		for (int i = 0; i < 5; i++) {
			storage.setBlockState(new BlockPos(i, 0, 0), armor());
			storage.setBlockState(new BlockPos(i, 0, 4), armor());
			storage.setBlockState(new BlockPos(0, 0, i), armor());
			storage.setBlockState(new BlockPos(4, 0, i), armor());
		}
		storage.setBlockState(new BlockPos(2, 1, 4), armor());
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(1, 2, 1));
		helper.assertValueEqual(ship.getStorage().blockCount(), 17, "blocs");
		ship.setBlockState(new BlockPos(2, 0, 0), AIR);
		helper.assertTrue(ShipSplitter.hasPending(ship), "retrait noté pour la phase de topologie");
		helper.runAfterDelay(1, () -> {
			helper.assertTrue(!ShipSplitter.hasPending(ship), "retrait traité en phase de topologie");
			helper.assertTrue(TopologyTests.children(helper, ship).isEmpty(), "aucune scission");
			helper.assertValueEqual(ship.getStorage().blockCount(), 16, "blocs restants");
			// Feuille : une seule graine, rien à visiter.
			TopologyTests.removeAndSplit(ship, new BlockPos(2, 1, 4));
			helper.assertValueEqual(ShipSplitter.lastVisited, 0, "cases visitées pour une feuille");
			helper.assertTrue(TopologyTests.children(helper, ship).isEmpty(), "aucune scission après la feuille");
			ship.discard();
			helper.succeed();
		});
	}

	// --- C3 : transaction ---------------------------------------------------------------------------

	/** Reste 4 × 3 × 4 (48 blocs), pont en (4, 1, 1), morceau 3 × 2 × 3 (18 blocs). */
	private static final BlockPos BRIDGE = new BlockPos(4, 1, 1);

	private static ShipBlockStorage dumbbell() {
		ShipBlockStorage storage = new ShipBlockStorage();
		box(storage, new BlockPos(0, 0, 0), new BlockPos(3, 2, 3), armor());
		storage.setBlockState(BRIDGE, armor());
		box(storage, new BlockPos(5, 0, 0), new BlockPos(7, 1, 2), armor());
		return storage;
	}

	private static Vector3d centerOf(ShipBlockStorage storage, BlockPos min, BlockPos max) {
		MassProperties mass = new MassProperties();
		for (BlockPos pos : BlockPos.betweenClosed(min, max)) {
			BlockState state = storage.getBlockState(pos);
			if (!state.isAir()) {
				mass.add(pos.getX(), pos.getY(), pos.getZ(), BlockMass.of(state));
			}
		}
		return mass.centerOfMass(new Vector3d());
	}

	/**
	 * Vaisseau qui file et tourne, pont meulé : deux vaisseaux, masses sommées, centre de masse de chaque morceau là où il
	 * était, même orientation et même repère local, vitesse de chacun = {@code v + ω×(x' − x)}, {@code ω' = ω} ; quantité
	 * de mouvement conservée à 1e-9 près (relatif).
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 40)
	public void bridgeRemovalSplits(GameTestHelper helper) {
		// Au-dessus du plafond de barrières (y = 8) : l'haltère fait 8 blocs de long, la largeur de la zone, et touchait ses deux murs.
		ShipEntity ship = TopologyTests.spawn(helper, dumbbell(), new BlockPos(0, 10, 0));
		ship.setVelocity(new Vector3d(1.5, 0.25, -0.75));
		ship.setAngularVelocity(new Vector3d(0.05, 0.2, -0.1));
		helper.runAfterDelay(2, () -> {
			ship.setBlockState(BRIDGE, AIR);
			ShipTransform pose = new ShipTransform(ship.getTransform().position(), ship.getTransform().rotation(), ship.getTransform().centerOfMass());
			Vector3d v = TopologyTests.copy(ship.getVelocity());
			Vector3d w = TopologyTests.copy(ship.getAngularVelocity());
			double mass = ship.getMass();
			Vector3d momentum = new Vector3d(v).mul(mass);
			Vector3d restCenter = centerOf(ship.getStorage(), new BlockPos(0, 0, 0), new BlockPos(3, 2, 3));
			Vector3d pieceCenter = centerOf(ship.getStorage(), new BlockPos(5, 0, 0), new BlockPos(7, 1, 2));
			BlockPos seed = ship.getSeedOrigin();
			ShipSplitter.processNow(ship);
			ShipEntity child = TopologyTests.onlyChild(helper, ship);
			helper.assertValueEqual(ship.getStorage().blockCount(), 48, "blocs restants");
			helper.assertValueEqual(child.getStorage().blockCount(), 18, "blocs du morceau");
			helper.assertTrue(child.getBlockState(new BlockPos(6, 1, 1)).is(ModBlocks.LIGHT_ARMOR_BLOCK), "mêmes positions locales");
			helper.assertValueEqual(child.getSeedOrigin(), seed, "même graine de modèles");
			helper.assertTrue(Math.abs(ship.getMass() + child.getMass() - mass) <= 1.0e-9 * mass, "masses sommées");
			Vector3d expectedChild = pose.localToWorld(pieceCenter, new Vector3d());
			Vector3d expectedOld = pose.localToWorld(restCenter, new Vector3d());
			double tolerance = TopologyTests.precision(expectedChild);
			helper.assertTrue(child.getTransform().position().distance(expectedChild) <= tolerance, "centre du morceau : "
				+ child.getTransform().position() + " au lieu de " + expectedChild);
			helper.assertTrue(ship.getTransform().position().distance(expectedOld) <= tolerance, "centre du reste : "
				+ ship.getTransform().position() + " au lieu de " + expectedOld);
			helper.assertTrue(new Quaterniond(child.getTransform().rotation()).sub(new Quaterniond(pose.rotation())).lengthSquared() < 1.0e-24,
				"même orientation");
			for (ShipEntity part : List.of(ship, child)) {
				Vector3d lever = new Vector3d(part.getTransform().position()).sub(pose.position());
				Vector3d expected = new Vector3d(w).cross(lever).add(v);
				helper.assertTrue(part.getVelocity().distance(expected) <= 1.0e-9 * Math.max(1.0, expected.length()), "vitesse de " + part.getId()
					+ " : " + part.getVelocity() + " au lieu de " + expected);
				helper.assertTrue(part.getAngularVelocity().distance(w) <= 1.0e-12, "vitesse angulaire de " + part.getId());
			}
			Vector3d after = new Vector3d(ship.getVelocity()).mul(ship.getMass()).add(new Vector3d(child.getVelocity()).mul(child.getMass()));
			helper.assertTrue(after.distance(momentum) <= 1.0e-9 * momentum.length(), "quantité de mouvement : " + after + " au lieu de " + momentum);
			helper.assertTrue(!child.isAsleep() && !ship.isAsleep(), "les deux vaisseaux réveillés");
			SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[ShipSplitTest] pont coupé : morceau %d blocs à %.3e de sa position attendue, "
				+ "écart de quantité de mouvement %.3e", child.getStorage().blockCount(), child.getTransform().position().distance(expectedChild),
				after.distance(momentum)));
			helper.runAfterDelay(3, () -> {
				// Au tick suivant, chacun vole de son côté (aucun contact entre eux : écart d'un bloc).
				helper.assertTrue(!child.getCollisionBody().hasShipContact() && !ship.getCollisionBody().hasShipContact(), "aucun contact parasite");
				child.discard();
				ship.discard();
				helper.succeed();
			});
		});
	}

	/** Reste : dalle 4 × 5 et un cargo d'or ; pont en (4, 0, 2) ; morceau : plateau 3 × 2, cargo de fer, armure endommagée, squelette. */
	private static final BlockPos CARGO_PIECE = new BlockPos(5, 1, 1);
	private static final BlockPos CARGO_REST = new BlockPos(0, 1, 0);
	private static final BlockPos DAMAGED = new BlockPos(6, 1, 1);
	private static final BlockPos FRAME = new BlockPos(7, 1, 1);
	private static final BlockPos FLAT_BRIDGE = new BlockPos(4, 0, 2);

	private static ShipBlockStorage cargoShip() {
		ShipBlockStorage storage = new ShipBlockStorage();
		box(storage, new BlockPos(0, 0, 0), new BlockPos(3, 0, 4), armor());
		storage.setBlockState(CARGO_REST, ModBlocks.SMALL_CARGO_CONTAINER.defaultBlockState());
		storage.setBlockState(FLAT_BRIDGE, armor());
		box(storage, new BlockPos(5, 0, 1), new BlockPos(7, 0, 2), armor());
		storage.setBlockState(CARGO_PIECE, ModBlocks.SMALL_CARGO_CONTAINER.defaultBlockState());
		storage.setBlockState(DAMAGED, armor().setValue(BuildStage.PROPERTY, BuildStage.DAMAGED));
		storage.setConstructionState(DAMAGED, new ConstructionState(5, 180.0F));
		storage.setBlockState(FRAME, armor().setValue(BuildStage.PROPERTY, BuildStage.FRAME));
		storage.setConstructionState(FRAME, new ConstructionState(1, 12.0F));
		return storage;
	}

	/**
	 * 640 lingots de fer dans le cargo du morceau, 64 d'or dans celui du reste ; entrées de construction (endommagé,
	 * squelette) : tout est retrouvé dans le bon vaisseau, rien au sol, rien en double ; puis les deux vaisseaux sauvegardés
	 * et relus (sauvegarde et rechargement après scission) : mêmes blocs, mêmes contenus, mêmes poses.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 40)
	public void contentsPreservedAndReloaded(GameTestHelper helper) {
		ShipEntity ship = TopologyTests.spawn(helper, cargoShip(), new BlockPos(0, 2, 0));
		CargoContainerBlockEntity iron = TopologyTests.hosted(helper, ship, CARGO_PIECE, CargoContainerBlockEntity.class);
		for (int slot = 0; slot < 10; slot++) {
			iron.setItem(slot, new ItemStack(Items.IRON_INGOT, 64));
		}
		TopologyTests.hosted(helper, ship, CARGO_REST, CargoContainerBlockEntity.class).setItem(0, new ItemStack(Items.GOLD_INGOT, 64));
		AABB around = ship.getWorldBounds().inflate(8.0);
		TopologyTests.removeAndSplit(ship, FLAT_BRIDGE);
		ShipEntity child = TopologyTests.onlyChild(helper, ship);
		helper.assertTrue(iron.isRemoved(), "block entity de départ retirée (sans onBlockRemoved)");
		helper.assertTrue(ship.blockEntityHost().get(CARGO_PIECE) == null && ship.getBlockState(CARGO_PIECE).isAir(), "plus rien dans l'ancien");
		helper.assertValueEqual(TopologyTests.count(TopologyTests.hosted(helper, child, CARGO_PIECE, CargoContainerBlockEntity.class), Items.IRON_INGOT),
			640, "fer du morceau");
		helper.assertValueEqual(TopologyTests.count(TopologyTests.hosted(helper, ship, CARGO_REST, CargoContainerBlockEntity.class), Items.GOLD_INGOT),
			64, "or du reste");
		helper.assertValueEqual(child.getConstructionState(DAMAGED), new ConstructionState(5, 180.0F), "construction endommagée");
		helper.assertValueEqual(child.getConstructionState(FRAME), new ConstructionState(1, 12.0F), "construction du squelette");
		helper.assertValueEqual(BuildStage.of(child.getBlockState(FRAME)), BuildStage.FRAME, "palier du squelette");
		helper.assertTrue(ship.getConstructionState(DAMAGED) == null && ship.getConstructionState(FRAME) == null, "entrées parties de l'ancien");
		helper.assertValueEqual(TopologyTests.droppedItems(helper, around, Items.IRON_INGOT) + TopologyTests.droppedItems(helper, around, Items.GOLD_INGOT),
			0, "objets au sol");
		helper.runAfterDelay(2, () -> {
			// Sauvegarde et rechargement des deux vaisseaux.
			Vector3d childPosition = TopologyTests.copy(child.getTransform().position());
			CompoundTag savedChild = TopologyTests.save(helper, child);
			CompoundTag savedOld = TopologyTests.save(helper, ship);
			child.remove(Entity.RemovalReason.UNLOADED_TO_CHUNK);
			ship.remove(Entity.RemovalReason.UNLOADED_TO_CHUNK);
			ShipEntity reloadedChild = TopologyTests.read(helper, savedChild);
			ShipEntity reloadedOld = TopologyTests.read(helper, savedOld);
			helper.assertTrue(helper.getLevel().addFreshEntity(reloadedChild) && helper.getLevel().addFreshEntity(reloadedOld), "vaisseaux relus ajoutés");
			helper.assertValueEqual(reloadedChild.getStorage().blockCount(), 9, "blocs du morceau relu");
			helper.assertValueEqual(reloadedOld.getStorage().blockCount(), 21, "blocs du reste relu");
			helper.assertValueEqual(TopologyTests.count(TopologyTests.hosted(helper, reloadedChild, CARGO_PIECE, CargoContainerBlockEntity.class),
				Items.IRON_INGOT), 640, "fer relu");
			helper.assertValueEqual(reloadedChild.getConstructionState(DAMAGED), new ConstructionState(5, 180.0F), "construction relue");
			helper.assertTrue(reloadedChild.getTransform().position().distance(childPosition) < 1.0e-9, "pose relue");
			reloadedChild.discard();
			reloadedOld.discard();
			helper.succeed();
		});
	}

	/**
	 * Coffre 5 × 5 × 5 (pièce de 27 cases à 60 % d'O2) posé sur un pilier au-dessus d'une dalle 10 × 10 (dans l'emprise du
	 * test) : le pilier coupé, l'O2 part avec le coffre.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 40)
	public void roomOxygenFollows(GameTestHelper helper) {
		ShipBlockStorage storage = new ShipBlockStorage();
		box(storage, new BlockPos(0, 0, 0), new BlockPos(9, 0, 9), armor());
		BlockPos bridge = new BlockPos(4, 1, 4);
		storage.setBlockState(bridge, armor());
		for (BlockPos pos : BlockPos.betweenClosed(2, 2, 2, 6, 6, 6)) {
			boolean wall = pos.getX() == 2 || pos.getX() == 6 || pos.getY() == 2 || pos.getY() == 6 || pos.getZ() == 2 || pos.getZ() == 6;
			if (wall) {
				storage.setBlockState(pos, armor());
			}
		}
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(0, 2, 0));
		BlockPos center = new BlockPos(4, 4, 4);
		long now = helper.getLevel().getGameTime();
		Room room = ship.rooms().computeNow(center.asLong(), now);
		helper.assertTrue(room != null && room.status() == RoomStatus.SEALED && room.volume() == 27, "pièce scellée : " + room);
		ship.rooms().setOxygen(room, 0.6 * room.capacity());
		double litres = room.oxygen();
		TopologyTests.removeAndSplit(ship, bridge);
		ShipEntity child = TopologyTests.onlyChild(helper, ship);
		helper.assertValueEqual(child.getStorage().blockCount(), 98, "coffre détaché");
		helper.assertTrue(ship.existingRooms() == null || ship.existingRooms().deposits().isEmpty() && ship.existingRooms().roomAt(center) == null,
			"plus d'O2 dans l'ancien");
		helper.assertValueEqual(child.rooms().deposits().size(), 1, "dépôt dans le morceau");
		Room moved = child.rooms().computeNow(center.asLong(), helper.getLevel().getGameTime());
		helper.assertTrue(moved != null && moved.status() == RoomStatus.SEALED, "pièce du morceau : " + moved);
		helper.assertTrue(Math.abs(moved.oxygen() - litres) <= 1.0e-6, "O2 : " + moved.oxygen() + " au lieu de " + litres);
		ship.discard();
		child.discard();
		helper.succeed();
	}

	/** Reste : dalle 4 × 4 ; pont (4, 0, 1) ; morceau : plateau 2 × 2 et poste de pilotage (5, 1, 0) tourné vers l'est. */
	private static ShipBlockStorage cockpitShip() {
		ShipBlockStorage storage = new ShipBlockStorage();
		box(storage, new BlockPos(0, 0, 0), new BlockPos(3, 0, 3), armor());
		storage.setBlockState(new BlockPos(4, 0, 1), armor());
		box(storage, new BlockPos(5, 0, 0), new BlockPos(6, 0, 1), armor());
		Cockpits.put(storage, new BlockPos(5, 1, 0), Direction.EAST);
		return storage;
	}

	/** Pilote aux commandes du morceau : rassis au même poste du nouveau vaisseau, entrée recopiée ; l'ancien n'a plus de pilote. */
	@GameTest(environment = NO_GRAVITY, maxTicks = 40)
	public void seatedPilotMoves(GameTestHelper helper) {
		ShipEntity ship = TopologyTests.spawn(helper, cockpitShip(), new BlockPos(0, 2, 0));
		BlockPos cockpit = new BlockPos(5, 1, 0);
		ServerPlayer pilot = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(5, 3, 0));
		try {
			helper.assertTrue(ship.trySeat(pilot, cockpit) == InteractionResult.SUCCESS, "pilote assis");
			PilotInput input = new PilotInput(0.0F, 0.0F, 0.5F, 0.25F, 0.0F, 0.0F);
			ship.applyPilotInput(input, false);
			long now = helper.getLevel().getGameTime();
			TopologyTests.removeAndSplit(ship, new BlockPos(4, 0, 1));
			ShipEntity child = TopologyTests.onlyChild(helper, ship);
			helper.assertTrue(pilot.getVehicle() == child, "pilote rassis dans le morceau : " + pilot.getVehicle());
			helper.assertValueEqual(child.seats().seatOf(pilot.getId()), cockpit, "même poste");
			helper.assertValueEqual(child.seats().controllerId(), pilot.getId(), "pilote aux commandes du morceau");
			helper.assertValueEqual(child.control().inputAt(now), input, "entrée recopiée");
			helper.assertTrue(ship.seats().isEmpty() && ship.control().inputAt(now).isZero(), "l'ancien n'a plus de pilote");
		} catch (RuntimeException | AssertionError e) {
			ConstructionTests.remove(helper, pilot);
			throw e;
		}
		helper.runAfterDelay(3, () -> {
			ShipEntity child = TopologyTests.onlyChild(helper, ship);
			helper.assertTrue(pilot.getVehicle() == child, "toujours assis après quelques ticks");
			pilot.stopRiding();
			ConstructionTests.remove(helper, pilot);
			child.discard();
			ship.discard();
			helper.succeed();
		});
	}

	/** Reste : dalle 5 × 5 ; pont (5, 0, 2) ; morceau : plateau 3 × 3 en x 6..8, z 1..3. */
	private static ShipBlockStorage deckShip() {
		ShipBlockStorage storage = new ShipBlockStorage();
		box(storage, new BlockPos(0, 0, 0), new BlockPos(4, 0, 4), armor());
		storage.setBlockState(new BlockPos(5, 0, 2), armor());
		box(storage, new BlockPos(6, 0, 1), new BlockPos(8, 0, 3), armor());
		return storage;
	}

	/**
	 * Scission sous un joueur attaché (vaisseau qui file et tourne) : le joueur debout sur le morceau y est ré-attaché aux
	 * mêmes pieds et au même regard, position monde inchangée à 1e-9 près ; celui du reste ne bouge pas d'attache. Le pont (9 blocs
	 * de long, x 0..8) apparaît au-dessus du plafond de barrières (y = 10) : dans la zone, son bout est était dans le mur (x = 8).
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 40)
	public void attachedPlayerMoves(GameTestHelper helper) {
		ShipEntity ship = TopologyTests.spawn(helper, deckShip(), new BlockPos(0, 10, 0));
		ServerPlayer onPiece = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(7, 11, 2), "split-piece");
		ServerPlayer onRest = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(1, 11, 1), "split-rest");
		Vec3 feetPiece = new Vec3(7.5, 1.0, 2.5);
		Vec3 feetRest = new Vec3(1.5, 1.0, 1.5);
		helper.assertTrue(ServerShipAttachments.serverAttach(onPiece, ship, feetPiece, 30.0F, 10.0F), "attache sur le morceau");
		helper.assertTrue(ServerShipAttachments.serverAttach(onRest, ship, feetRest, 0.0F, 0.0F), "attache sur le reste");
		ship.setVelocity(new Vector3d(2.0, 0.0, 1.0));
		ship.setAngularVelocity(new Vector3d(0.0, 0.3, 0.0));
		helper.runAfterDelay(3, () -> {
			try {
				int forced = ServerShipAttachments.session(onPiece).forcedDetaches;
				Vec3 worldBefore = AttachFrames.worldPosition(ship.getTransform(), feetPiece, onPiece.getEyeHeight());
				TopologyTests.removeAndSplit(ship, new BlockPos(5, 0, 2));
				ShipEntity child = TopologyTests.onlyChild(helper, ship);
				ShipAttachment moved = ShipAttachable.of(onPiece);
				helper.assertTrue(moved != null && moved.shipId == child.getId(), "joueur du morceau attaché au morceau : " + moved);
				helper.assertValueEqual(moved.feet, feetPiece, "mêmes pieds");
				helper.assertTrue(moved.yaw == 30.0F && moved.pitch == 10.0F, "même regard");
				Vec3 worldAfter = AttachFrames.worldPosition(child.getTransform(), moved.feet, onPiece.getEyeHeight());
				double tolerance = TopologyTests.precision(new Vector3d(worldBefore.x, worldBefore.y, worldBefore.z));
				helper.assertTrue(worldAfter.distanceTo(worldBefore) <= tolerance, "position monde : écart " + worldAfter.distanceTo(worldBefore));
				helper.assertTrue(onPiece.position().distanceTo(worldBefore) <= tolerance, "joueur placé : écart " + onPiece.position().distanceTo(worldBefore));
				helper.assertValueEqual(ServerShipAttachments.session(onPiece).forcedDetaches, forced, "aucun détachement imposé");
				ShipAttachment stayed = ShipAttachable.of(onRest);
				helper.assertTrue(stayed != null && stayed.shipId == ship.getId() && stayed.feet.equals(feetRest), "joueur du reste inchangé");
			} catch (RuntimeException | AssertionError e) {
				ConstructionTests.remove(helper, onPiece);
				ConstructionTests.remove(helper, onRest);
				throw e;
			}
		});
		helper.runAfterDelay(8, () -> {
			ShipEntity child = TopologyTests.onlyChild(helper, ship);
			ShipAttachment moved = ShipAttachable.of(onPiece);
			helper.assertTrue(moved != null && moved.shipId == child.getId(), "toujours attaché au morceau");
			ConstructionTests.remove(helper, onPiece);
			ConstructionTests.remove(helper, onRest);
			child.discard();
			ship.discard();
			helper.succeed();
		});
	}

	/** Objet posé sur le pont du morceau (attaché à l'apparition) : rattaché au morceau, mêmes pieds. */
	@GameTest(environment = NO_GRAVITY, maxTicks = 40)
	public void carriedItemFollowsSplit(GameTestHelper helper) {
		ShipBlockStorage storage = deckShip();
		// Poteau : l'objet doit apparaître dans la boîte des blocs du vaisseau (le pont seul s'arrête à sa face supérieure).
		storage.setBlockState(new BlockPos(8, 1, 3), armor());
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(0, 2, 0));
		ItemEntity[] item = new ItemEntity[1];
		helper.runAfterDelay(2, () -> {
			Vec3 at = ship.getTransform().toWorld(new Vec3(7.5, 1.0, 2.5));
			item[0] = new ItemEntity(helper.getLevel(), at.x, at.y, at.z, new ItemStack(Items.EMERALD));
			item[0].setDeltaMovement(Vec3.ZERO);
			helper.getLevel().addFreshEntity(item[0]);
			helper.assertTrue(CarriedEntities.isCarried(item[0]), "objet embarqué à l'apparition");
		});
		helper.runAfterDelay(6, () -> {
			Vec3 feet = ShipAttachable.of(item[0]).feet;
			TopologyTests.removeAndSplit(ship, new BlockPos(5, 0, 2));
			ShipEntity child = TopologyTests.onlyChild(helper, ship);
			helper.assertTrue(CarriedEntities.carriedBy(child).contains(item[0]), "objet rattaché au morceau");
			helper.assertTrue(!CarriedEntities.carriedBy(ship).contains(item[0]), "plus sur l'ancien");
			helper.assertTrue(ShipAttachable.of(item[0]).feet.distanceTo(feet) < 1.0e-12, "mêmes pieds");
			item[0].discard();
			child.discard();
			ship.discard();
			helper.succeed();
		});
	}

	/** Reste : dalle 5 × 5 ; pont (5, 0, 2) ; morceau : plateau x 6..8, z 0..4, salle médicale (7, 1, 3) face au nord, batterie. */
	private static final BlockPos MEDICAL = new BlockPos(7, 1, 3);

	private static ShipBlockStorage medicalShip() {
		ShipBlockStorage storage = new ShipBlockStorage();
		box(storage, new BlockPos(0, 0, 0), new BlockPos(4, 0, 4), armor());
		storage.setBlockState(new BlockPos(5, 0, 2), armor());
		box(storage, new BlockPos(6, 0, 0), new BlockPos(8, 0, 4), armor());
		storage.setBlockState(MEDICAL, ModBlocks.MEDICAL_ROOM.defaultBlockState().setValue(SEBlock.FACING, Direction.NORTH));
		storage.setBlockState(new BlockPos(8, 1, 3), ModBlocks.BATTERY.defaultBlockState());
		return storage;
	}

	/**
	 * Lien de réapparition d'un joueur en ligne vers la salle médicale du morceau : réécrit vers le morceau ; mort puis
	 * réapparition attachée au morceau. Lien périmé d'un joueur absent (encore vers l'ancien vaisseau) : résolu par le
	 * registre à la réapparition (R8).
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 60)
	public void respawnLinkRelocated(GameTestHelper helper) {
		// Le morceau doit tiquer (bilan électrique de la salle médicale) : chunks forcés quelle que soit l'origine du test.
		LongSet forced = TopologyTests.forceChunks(helper.getLevel(), helper.absolutePos(new BlockPos(-2, 0, -2)), helper.absolutePos(new BlockPos(12, 0, 8)));
		ShipEntity ship = TopologyTests.spawn(helper, medicalShip(), new BlockPos(0, 2, 0));
		ServerPlayer player = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(2, 4, 2), "respawn-online");
		ServerPlayer respawned = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(2, 4, 3), "respawn-new");
		ServerPlayer offline = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(2, 4, 4), "respawn-stale");
		Runnable cleanup = () -> {
			ConstructionTests.remove(helper, player);
			ConstructionTests.remove(helper, respawned);
			ConstructionTests.remove(helper, offline);
		};
		RespawnLink[] stale = new RespawnLink[1];
		helper.runAfterDelay(3, () -> {
			try {
				((BatteryBlockEntity) ship.blockEntityHost().get(new BlockPos(8, 1, 3))).setStored(BlockDefinitions.BATTERY.capacityMWh());
				MedicalRoomBlockEntity station = TopologyTests.hosted(helper, ship, MEDICAL, MedicalRoomBlockEntity.class);
				RespawnService.link(player, station);
				RespawnLink link = player.getAttached(ModAttachments.RESPAWN_LINK);
				helper.assertTrue(link != null && link.ship().orElseThrow().equals(ship.getUUID()), "lien vers le vaisseau : " + link);
				stale[0] = link;
				TopologyTests.removeAndSplit(ship, new BlockPos(5, 0, 2));
				ShipEntity child = TopologyTests.onlyChild(helper, ship);
				RespawnLink relocated = player.getAttached(ModAttachments.RESPAWN_LINK);
				helper.assertTrue(relocated != null && relocated.ship().orElseThrow().equals(child.getUUID()), "lien réécrit vers le morceau : " + relocated);
				helper.assertValueEqual(relocated.stationPos(), MEDICAL, "même station (repère conservé)");
			} catch (RuntimeException | AssertionError e) {
				cleanup.run();
				throw e;
			}
		});
		helper.runAfterDelay(8, () -> {
			try {
				ShipEntity child = TopologyTests.onlyChild(helper, ship);
				RespawnService.prepareRespawn(player);
				helper.assertTrue(player.getRespawnConfig() != null && player.hasAttached(ModAttachments.RESPAWN_LINK), "configuration à la mort");
				respawned.setAttached(ModAttachments.RESPAWN_LINK, player.getAttached(ModAttachments.RESPAWN_LINK));
				RespawnService.afterRespawn(respawned);
				ShipAttachment attachment = ShipAttachable.of(respawned);
				helper.assertTrue(attachment != null && attachment.shipId == child.getId(), "réapparu attaché au morceau : " + attachment);
				// Joueur absent pendant la scission : son lien vise encore l'ancien vaisseau.
				offline.setAttached(ModAttachments.RESPAWN_LINK, stale[0]);
				RespawnService.afterRespawn(offline);
				RespawnLink resolved = offline.getAttached(ModAttachments.RESPAWN_LINK);
				helper.assertTrue(resolved != null && resolved.ship().orElseThrow().equals(child.getUUID()), "lien périmé résolu : " + resolved);
				ShipAttachment offlineAttachment = ShipAttachable.of(offline);
				helper.assertTrue(offlineAttachment != null && offlineAttachment.shipId == child.getId(), "réapparu sur le morceau (lien résolu)");
				child.discard();
			} finally {
				cleanup.run();
				ship.discard();
				TopologyTests.releaseChunks(helper.getLevel(), forced);
			}
			helper.succeed();
		});
	}

	/** Balise du morceau : son entrée GPS passe au morceau, et c'est lui qui la rafraîchit ensuite. */
	@GameTest(environment = NO_GRAVITY, maxTicks = 60)
	public void gpsRelocated(GameTestHelper helper) {
		ShipBlockStorage storage = deckShip();
		BlockPos beacon = new BlockPos(7, 1, 2);
		storage.setBlockState(beacon, ModBlocks.BEACON.defaultBlockState());
		// Le morceau doit tiquer (sa balise rafraîchit l'entrée) : chunks forcés quelle que soit l'origine du test.
		LongSet forced = TopologyTests.forceChunks(helper.getLevel(), helper.absolutePos(new BlockPos(-2, 0, -2)), helper.absolutePos(new BlockPos(12, 0, 8)));
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(0, 2, 0));
		GpsRegistry registry = GpsRegistry.get(helper.getLevel().getServer());
		long[] splitAt = new long[1];
		helper.runAfterDelay(3, () -> {
			helper.assertTrue(registry.find(ship.getUUID(), beacon).isPresent(), "entrée GPS de la balise à bord");
			TopologyTests.removeAndSplit(ship, new BlockPos(5, 0, 2));
			ShipEntity child = TopologyTests.onlyChild(helper, ship);
			splitAt[0] = helper.getLevel().getGameTime();
			helper.assertTrue(registry.find(child.getUUID(), beacon).isPresent(), "entrée réindexée sous le morceau");
			helper.assertTrue(registry.find(ship.getUUID(), beacon).isEmpty(), "plus d'entrée sous l'ancien");
		});
		helper.runAfterDelay(30, () -> {
			ShipEntity child = TopologyTests.onlyChild(helper, ship);
			GpsEntry entry = registry.find(child.getUUID(), beacon).orElseThrow();
			helper.assertTrue(entry.updated() > splitAt[0], "entrée rafraîchie par la balise du morceau");
			helper.assertTrue(registry.find(ship.getUUID(), beacon).isEmpty(), "aucune entrée recréée sous l'ancien");
			child.discard();
			ship.discard();
			TopologyTests.releaseChunks(helper.getLevel(), forced);
			helper.succeed();
		});
	}

	/**
	 * Scission d'un membre d'un groupe amarré : A (dalle, pont, armure et connecteur) verrouillé à B. Le pont de A est meulé :
	 * le morceau qui porte le connecteur emporte le lien, B le cite désormais, et le groupe se reforme entre le morceau et B
	 * (même transformation relative) ; le reste de A n'est plus amarré. Zone large : dans celle de 8 blocs, B serait dans la barrière.
	 */
	@GameTest(environment = NO_GRAVITY, structure = TopologyTests.WIDE, maxTicks = 60)
	public void dockedMemberSplitMovesTheLink(GameTestHelper helper) {
		ShipBlockStorage storageA = new ShipBlockStorage();
		box(storageA, new BlockPos(-6, 0, -1), new BlockPos(-2, 0, 2), armor());
		storageA.setBlockState(new BlockPos(-1, 0, 0), armor());
		storageA.setBlockState(BlockPos.ZERO, armor());
		storageA.setBlockState(DockingTests.CONNECTOR_A, DockingTests.connector(Direction.EAST));
		DockingTests.Pair pair = DockingTests.facingPair(helper, new BlockPos(6, 2, 3), storageA, DockingTests.simpleB(), new Vector3d(), 0.0);
		ShipEntity a = pair.a();
		ShipEntity b = pair.b();
		LocalTransform[] before = new LocalTransform[1];
		helper.runAfterDelay(3, () -> {
			helper.assertValueEqual(DockingTests.docking(helper).lockForTests(a, DockingTests.CONNECTOR_A, b, DockingTests.CONNECTOR_B),
				DockingService.LockResult.LOCKED, "verrouillage");
			helper.assertTrue(DockingTests.cluster(a) != null && DockingTests.cluster(a).contains(b), "groupe formé");
			before[0] = DockingTests.relative(b, a);
			TopologyTests.removeAndSplit(a, new BlockPos(-1, 0, 0));
			ShipEntity child = TopologyTests.onlyChild(helper, a);
			helper.assertTrue(DockingTests.linked(child, DockingTests.CONNECTOR_A, DockLink.Kind.CONNECTOR), "lien porté par le morceau");
			helper.assertTrue(!DockingTests.linked(a, DockingTests.CONNECTOR_A, DockLink.Kind.CONNECTOR), "lien parti de l'ancien");
			DockLink reciprocal = b.dock().linkAt(DockLink.Kind.CONNECTOR, DockingTests.CONNECTOR_B);
			helper.assertTrue(reciprocal != null && child.getUUID().equals(reciprocal.other().shipOrNull()), "B cite le morceau : " + reciprocal);
		});
		helper.runAfterDelay(6, () -> {
			ShipEntity child = TopologyTests.onlyChild(helper, a);
			ShipCluster cluster = DockingTests.cluster(child);
			helper.assertTrue(cluster != null && cluster.contains(b) && !cluster.contains(a), "groupe reformé avec le morceau : " + cluster);
			helper.assertTrue(DockingTests.cluster(a) == null, "le reste de A n'est plus amarré");
			double deviation = DockingTests.deviation(DockingTests.relative(b, child), before[0]);
			helper.assertTrue(deviation < 1.0e-6, "transformation relative du lien : écart " + deviation);
			child.discard();
			a.discard();
			b.discard();
			helper.succeed();
		});
	}

	/**
	 * Menu ouvert sur le cargo du morceau (64 diamants) : fermé par la scission ; un clic de retrait simulé ensuite sur ce
	 * menu (paquet du client) ne rend rien : aucun diamant en double.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 40)
	public void openMenuClosedNoDupe(GameTestHelper helper) {
		ShipBlockStorage storage = deckShip();
		BlockPos cargo = new BlockPos(7, 1, 2);
		storage.setBlockState(cargo, ModBlocks.SMALL_CARGO_CONTAINER.defaultBlockState());
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(0, 2, 0));
		ServerPlayer player = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(7, 3, 4), "split-menu");
		try {
			CargoContainerBlockEntity container = TopologyTests.hosted(helper, ship, cargo, CargoContainerBlockEntity.class);
			container.setItem(0, new ItemStack(Items.DIAMOND, 64));
			player.openMenu(container);
			// Menu vanilla (ChestMenu) dont les emplacements lisent le cargo hébergé à bord.
			helper.assertTrue(player.containerMenu != player.inventoryMenu && player.containerMenu.slots.getFirst().container == container,
				"menu du cargo ouvert : " + player.containerMenu);
			int containerId = player.containerMenu.containerId;
			int stateId = player.containerMenu.getStateId();
			TopologyTests.removeAndSplit(ship, new BlockPos(5, 0, 2));
			ShipEntity child = TopologyTests.onlyChild(helper, ship);
			helper.assertTrue(player.containerMenu == player.inventoryMenu, "menu fermé par la scission");
			player.connection.handleContainerClick(new ServerboundContainerClickPacket(containerId, stateId, (short) 0, (byte) 0, ContainerInput.QUICK_MOVE,
				new Int2ObjectOpenHashMap<>(), HashedStack.EMPTY));
			int inInventory = TopologyTests.count(player.getInventory(), Items.DIAMOND);
			int inChild = TopologyTests.count(TopologyTests.hosted(helper, child, cargo, CargoContainerBlockEntity.class), Items.DIAMOND);
			helper.assertValueEqual(inInventory, 0, "diamants retirés par le clic simulé");
			helper.assertValueEqual(inChild, 64, "diamants du morceau");
			child.discard();
		} finally {
			ConstructionTests.remove(helper, player);
			ship.discard();
		}
		helper.succeed();
	}

	/** Le niveau refuse le morceau : rien n'est modifié (blocs, contenu, occupant) ; nouvel essai réussi ensuite. */
	@GameTest(environment = NO_GRAVITY, maxTicks = 40)
	public void failedAddChangesNothing(GameTestHelper helper) {
		ShipEntity ship = TopologyTests.spawn(helper, cargoShip(), new BlockPos(0, 2, 0));
		CargoContainerBlockEntity iron = TopologyTests.hosted(helper, ship, CARGO_PIECE, CargoContainerBlockEntity.class);
		iron.setItem(0, new ItemStack(Items.IRON_INGOT, 32));
		int failures = ShipSplitter.failures;
		TestHooks.failNextFragmentAdd(ship.getUUID());
		TopologyTests.removeAndSplit(ship, FLAT_BRIDGE);
		helper.assertValueEqual(ShipSplitter.failures, failures + 1, "échec compté");
		helper.assertTrue(TopologyTests.children(helper, ship).isEmpty(), "aucun morceau");
		helper.assertValueEqual(ship.getStorage().blockCount(), 30, "tous les blocs (sauf le pont) restent");
		helper.assertTrue(!iron.isRemoved() && TopologyTests.count(iron, Items.IRON_INGOT) == 32, "cargo intact à bord");
		helper.assertValueEqual(ship.getConstructionState(DAMAGED), new ConstructionState(5, 180.0F), "construction intacte");
		helper.assertTrue(ShipSplitter.hasPending(ship), "nouvel essai prévu");
		ShipSplitter.processNow(ship);
		ShipEntity child = TopologyTests.onlyChild(helper, ship);
		helper.assertValueEqual(TopologyTests.count(TopologyTests.hosted(helper, child, CARGO_PIECE, CargoContainerBlockEntity.class), Items.IRON_INGOT),
			32, "fer du morceau au nouvel essai");
		child.discard();
		ship.discard();
		helper.succeed();
	}

	// --- C4 : dissolution ---------------------------------------------------------------------------

	/** Torche posée sur le bloc d'extrémité, ce bloc meulé : la torche isolée tombe en objet, aucun vaisseau n'est créé. */
	@GameTest(environment = NO_GRAVITY, maxTicks = 20)
	public void looseTorchDissolves(GameTestHelper helper) {
		ShipBlockStorage storage = new ShipBlockStorage();
		for (int x = 0; x < 4; x++) {
			storage.setBlockState(new BlockPos(x, 0, 0), armor());
		}
		storage.setBlockState(new BlockPos(0, 1, 0), Blocks.TORCH.defaultBlockState());
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(1, 2, 2));
		AABB around = ship.getWorldBounds().inflate(3.0);
		int dissolutions = ShipSplitter.dissolutions;
		TopologyTests.removeAndSplit(ship, BlockPos.ZERO);
		helper.assertValueEqual(ShipSplitter.dissolutions, dissolutions + 1, "dissolution");
		helper.assertTrue(TopologyTests.children(helper, ship).isEmpty(), "aucun vaisseau créé");
		helper.assertTrue(ship.getBlockState(new BlockPos(0, 1, 0)).isAir(), "torche retirée du vaisseau");
		helper.assertValueEqual(ship.getStorage().blockCount(), 3, "blocs restants");
		helper.assertValueEqual(TopologyTests.droppedItems(helper, around, Items.TORCH), 1, "torche au sol");
		for (ItemEntity item : helper.getLevel().getEntitiesOfClass(ItemEntity.class, around)) {
			if (item.getItem().is(Items.TORCH)) {
				item.discard();
			}
		}
		ship.discard();
		helper.succeed();
	}

	// --- Coût -----------------------------------------------------------------------------------------

	/**
	 * 5 000 blocs environ (deux moitiés de 20 × 10 × 12 reliées par un bloc) coupés en deux : scission ≤ 30 ms (cible ;
	 * assertion à × 3) ; vérification de connexité sans scission (retrait intérieur) et retrait d'une feuille ≤ 0,2 ms
	 * (médiane de 21 mesures ; assertion à × 3). Journal {@code [ShipPerf]}.
	 */
	@GameTest(environment = SHIP_PERF, maxTicks = 100)
	public void splitCost(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		ShipBlockStorage storage = new ShipBlockStorage();
		box(storage, new BlockPos(0, 0, 0), new BlockPos(19, 9, 11), armor());
		box(storage, new BlockPos(0, 0, 13), new BlockPos(19, 9, 24), armor());
		BlockPos bridge = new BlockPos(10, 5, 12);
		storage.setBlockState(bridge, armor());
		BlockPos origin = helper.absolutePos(new BlockPos(-6, 0, -8)).atY(1400);
		LongSet forced = TopologyTests.forceChunks(level, origin, origin.offset(19, 0, 24));
		ShipEntity ship = ShipEntity.create(level, storage, origin);
		helper.assertTrue(level.addFreshEntity(ship), "ajout du vaisseau");
		helper.runAfterDelay(2, () -> {
			try {
				// Retrait intérieur (six graines qui se rejoignent) et feuilles : médianes après chauffe.
				List<Long> interior = new ArrayList<>();
				List<Long> leaves = new ArrayList<>();
				for (int i = 0; i < 31; i++) {
					BlockPos inside = new BlockPos(2 + (i % 15), 5, 5);
					TopologyTests.removeAndSplit(ship, inside);
					interior.add(ShipSplitter.lastCheckNanos);
					ship.setBlockState(inside, armor());
					BlockPos leaf = new BlockPos(2 + (i % 15), 10, 3);
					ship.setBlockState(leaf, armor());
					TopologyTests.removeAndSplit(ship, leaf);
					leaves.add(ShipSplitter.lastCheckNanos);
				}
				helper.assertTrue(TopologyTests.children(helper, ship).isEmpty(), "aucune scission pendant les mesures");
				double interiorMs = median(interior.subList(10, 31)) / 1.0e6;
				double leafMs = median(leaves.subList(10, 31)) / 1.0e6;
				int count = ship.getStorage().blockCount();
				long start = System.nanoTime();
				TopologyTests.removeAndSplit(ship, bridge);
				double totalMs = (System.nanoTime() - start) / 1.0e6;
				ShipEntity child = TopologyTests.onlyChild(helper, ship);
				helper.assertValueEqual(ship.getStorage().blockCount() + child.getStorage().blockCount(), count - 1, "blocs répartis");
				SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[ShipPerf] scission de %d blocs en deux moitiés : %.2f ms (transaction %.2f ms, "
					+ "connexité %.2f ms, %d cases) ; connexité sans scission (retrait intérieur) %.4f ms ; feuille %.4f ms (cibles 30 ms, 0,2 ms)",
					count, totalMs, ShipSplitter.lastSplitNanos / 1.0e6, ShipSplitter.lastCheckNanos / 1.0e6, ShipSplitter.lastVisited, interiorMs, leafMs));
				helper.assertTrue(totalMs < 90.0, "scission de 5 000 blocs : " + totalMs + " ms");
				helper.assertTrue(interiorMs < 0.6, "connexité sans scission : " + interiorMs + " ms");
				helper.assertTrue(leafMs < 0.6, "retrait d'une feuille : " + leafMs + " ms");
				child.discard();
			} finally {
				ship.discard();
				TopologyTests.releaseChunks(level, forced);
			}
			helper.succeed();
		});
	}

	private static double median(List<Long> values) {
		List<Long> sorted = new ArrayList<>(values);
		sorted.sort(Long::compare);
		return sorted.get(sorted.size() / 2);
	}
}
