package com.spacecraft.test;

import com.spacecraft.SpaceCraft;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.content.blockentity.CargoContainerBlockEntity;
import com.spacecraft.core.TestHooks;
import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.ModEntities;
import com.spacecraft.ship.SharedTickets;
import com.spacecraft.ship.ShipChunkTicket;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.ShipRegistry;
import com.spacecraft.ship.ShipSaves;
import com.spacecraft.ship.assembly.ShipAssembler;
import com.spacecraft.ship.assembly.ShipOperationResult;
import com.spacecraft.ship.attach.ServerShipAttachments;
import com.spacecraft.ship.attach.ShipAttachable;
import com.spacecraft.ship.attach.ShipAttachment;
import com.spacecraft.ship.control.PilotInput;
import com.spacecraft.ship.grid.ShipBlockEntityHost;
import com.spacecraft.ship.math.ShipTransform;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.space.orbit.ArrivalFinder;
import com.spacecraft.space.orbit.LevelOccupancyProbe;
import com.spacecraft.space.orbit.OrbitPreload;
import com.spacecraft.space.orbit.OrbitState;
import com.spacecraft.space.orbit.OrbitTransitions;
import com.spacecraft.space.orbit.ShipTransfer;
import com.spacecraft.space.orbit.TransitSaves;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.storage.TagValueInput;
import net.minecraft.world.level.storage.TagValueOutput;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.joml.Vector3d;

/**
 * Transitions orbitales (P6B_DESIGN §3, étapes 3 à 6 et 8 ; P6C_DESIGN étape 5), côté serveur. Le serveur de GameTest ne
 * charge pas la dimension de l'espace : les transferts directs visent le Nether (même chemin de code, {@link ShipTransfer}
 * est générique), et le suivi des états passe par l'environnement {@code earth_transit} (l'End joue la tranche 0 avec une
 * Terre de test, {@link EarthTransitGameTests}).
 */
public class OrbitGameTests {
	private static final String NO_GRAVITY = "spacecraft-test:ship_gravity_off";
	private static final String EARTH_TRANSIT = EarthTransitGameTests.EARTH_TRANSIT;
	/** Altitude d'arrivée dans le Nether : au-dessus du plafond de bedrock, dans l'air. */
	private static final double NETHER_Y = 200.0;

	// --- Mise en place ---------------------------------------------------------------------------

	/**
	 * Vaisseau de test : plancher 5 × 5, poste de pilotage tourné au sud, conteneur plein de lingots, batterie pleine,
	 * gyroscope (freinage de la rotation hors croisière).
	 */
	static ShipEntity buildShip(GameTestHelper helper) {
		for (int x = 1; x <= 5; x++) {
			for (int z = 1; z <= 5; z++) {
				helper.setBlock(new BlockPos(x, 1, z), ModBlocks.LIGHT_ARMOR_BLOCK);
			}
		}
		Cockpits.place(helper, new BlockPos(3, 2, 1), Direction.SOUTH);
		helper.setBlock(new BlockPos(1, 2, 1), ModBlocks.SMALL_CARGO_CONTAINER);
		CargoContainerBlockEntity cargo = helper.getBlockEntity(new BlockPos(1, 2, 1), CargoContainerBlockEntity.class);
		for (int slot = 0; slot < 10; slot++) {
			cargo.setItem(slot, new ItemStack(Items.IRON_INGOT, 64));
		}
		helper.setBlock(new BlockPos(5, 2, 1), ModBlocks.BATTERY);
		helper.getBlockEntity(new BlockPos(5, 2, 1), BatteryBlockEntity.class).setStored(BlockDefinitions.BATTERY.capacityMWh());
		helper.setBlock(new BlockPos(5, 2, 2), ModBlocks.GYROSCOPE);
		ShipOperationResult result = ShipAssembler.assemble(helper.getLevel(), helper.absolutePos(new BlockPos(3, 1, 3)));
		helper.assertTrue(result.success(), "assemblage refusé : " + result.message().getString());
		return result.ship();
	}

	static BlockPos local(GameTestHelper helper, ShipEntity ship, BlockPos relative) {
		return BlockPos.containing(ship.getTransform().toLocal(Vec3.atCenterOf(helper.absolutePos(relative))));
	}

	static int cargoCount(ShipEntity ship, BlockPos local) {
		ShipBlockEntityHost host = ship.blockEntityHost();
		if (host == null || !(host.get(local) instanceof CargoContainerBlockEntity cargo)) {
			return -1;
		}
		int count = 0;
		for (int slot = 0; slot < cargo.getContainerSize(); slot++) {
			count += cargo.getItem(slot).getCount();
		}
		return count;
	}

	/** Objets de fer au sol autour d'un point (aucun ne doit apparaître : pas de duplication ni de perte). */
	private static int droppedIron(ServerLevel level, Vec3 around) {
		int count = 0;
		for (ItemEntity item : level.getEntitiesOfClass(ItemEntity.class, new AABB(around, around).inflate(32.0))) {
			if (item.getItem().is(Items.IRON_INGOT)) {
				count += item.getItem().getCount();
			}
		}
		return count;
	}

	/**
	 * Chunks du Nether autour du point, forcés : vrai une fois complets, entités chargées et chunk central simulé (leur
	 * génération prend du temps réel, bien plus que les ticks du serveur de test). Le forçage est reposé à chaque appel : un
	 * test voisin du même lot peut avoir levé celui de chunks communs en finissant ({@code setChunkForced} n'a pas de
	 * compteur).
	 */
	static boolean netherReady(ServerLevel nether, Vec3 point) {
		ChunkPos chunk = ChunkPos.containing(BlockPos.containing(point));
		for (int dx = -1; dx <= 1; dx++) {
			for (int dz = -1; dz <= 1; dz++) {
				nether.setChunkForced(chunk.x() + dx, chunk.z() + dz, true);
			}
		}
		for (int dx = -1; dx <= 1; dx++) {
			for (int dz = -1; dz <= 1; dz++) {
				if (nether.getChunkSource().getChunkNow(chunk.x() + dx, chunk.z() + dz) == null
					|| !nether.areEntitiesLoaded(ChunkPos.pack(chunk.x() + dx, chunk.z() + dz))) {
					letLoadersWork();
					return false;
				}
			}
		}
		if (!nether.isPositionEntityTicking(BlockPos.containing(point))) {
			letLoadersWork();
			return false;
		}
		return true;
	}

	/**
	 * Courte pause du fil du serveur (2 ms) pendant une attente de chargement : le serveur de test enchaîne les ticks sans
	 * attendre, plus vite que les fils de génération et d'E/S des entités ; une attente comptée en ticks dépendait sinon de la
	 * charge de la machine et des tests voisins (P8, lot B : campagnes instables).
	 */
	static void letLoadersWork() {
		java.util.concurrent.locks.LockSupport.parkNanos(2_000_000L);
	}

	static void forceNether(ServerLevel nether, Vec3 point, boolean force) {
		ChunkPos chunk = ChunkPos.containing(BlockPos.containing(point));
		for (int dx = -1; dx <= 1; dx++) {
			for (int dz = -1; dz <= 1; dz++) {
				nether.setChunkForced(chunk.x() + dx, chunk.z() + dz, force);
			}
		}
		if (force) {
			generate(nether, point, 1);
		}
	}

	/**
	 * Génère tout de suite (lecture chargeante, mise en place de test seulement) les chunks autour du point : le serveur de
	 * GameTest enchaîne les ticks sans attendre, bien plus vite que la génération du Nether, qui prend du temps réel ; les
	 * attentes en ticks ne dépendent ensuite plus que du suivi des entités.
	 */
	static void generate(ServerLevel level, Vec3 point, int radius) {
		ChunkPos chunk = ChunkPos.containing(BlockPos.containing(point));
		for (int dx = -radius; dx <= radius; dx++) {
			for (int dz = -radius; dz <= radius; dz++) {
				level.getChunk(chunk.x() + dx, chunk.z() + dz);
			}
		}
	}

	static ServerLevel end(GameTestHelper helper) {
		ServerLevel end = helper.getLevel().getServer().getLevel(Level.END);
		if (end == null) {
			throw helper.assertionException("le serveur de test n'a pas d'End");
		}
		return end;
	}

	static ServerLevel nether(GameTestHelper helper) {
		ServerLevel nether = helper.getLevel().getServer().getLevel(Level.NETHER);
		if (nether == null) {
			throw helper.assertionException("le serveur de test n'a pas de Nether (P6B_DESIGN §16)");
		}
		return nether;
	}

	// --- Transfert ---------------------------------------------------------------------------------

	/**
	 * Transfert d'un vaisseau occupé vers le Nether (P6B_DESIGN §3.5) : même UUID, mêmes blocs et contenu (640 lingots, rien
	 * au sol dans les deux niveaux), mêmes vitesses à 1e-9 près, ancien vaisseau retiré sans ticket retenu, pilote rassis
	 * au même poste, joueur attaché aux mêmes pieds, entrée recopiée et croisière : la rotation n'est pas freinée par les
	 * gyroscopes pendant 20 ticks sans entrée, puis l'est après la première entrée nulle fraîche.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 3000)
	public void transferCarriesShipContentsAndOccupants(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		ServerLevel nether = nether(helper);
		ShipEntity ship = buildShip(helper);
		BlockPos cargo = local(helper, ship, new BlockPos(1, 2, 1));
		BlockPos cockpit = local(helper, ship, new BlockPos(3, 2, 1));
		ServerPlayer pilot = ShipAttachGameTests.survivalPlayer(helper);
		ServerPlayer walker = ShipAttachGameTests.survivalPlayer(helper);
		Vec3 destination = new Vec3(ship.getX(), NETHER_Y, ship.getZ());
		forceNether(nether, destination, true);
		ShipEntity[] arrived = new ShipEntity[1];
		Vec3[] expected = new Vec3[3];
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(netherReady(nether, destination), "chunks du Nether pas encore générés"))
			.thenExecute(() -> {
				helper.assertTrue(ship.trySeat(pilot, cockpit).consumesAction(), "pilote assis");
				BlockPos min = new BlockPos(ship.getStorage().bounds().minX(), ship.getStorage().bounds().minY(), ship.getStorage().bounds().minZ());
				Vec3 feet = new Vec3(min.getX() + 2.5, min.getY() + 1.0, min.getZ() + 3.5);
				helper.assertTrue(ServerShipAttachments.serverAttach(walker, ship, feet, 90.0F, 0.0F), "joueur attaché");
				ship.setVelocity(new Vector3d(2.0, 0.5, -1.0));
				ship.setAngularVelocity(new Vector3d(0.0, 0.3, 0.0));
				ship.applyPilotInput(new PilotInput(0.0F, 0.0F, 0.0F, 0.0F, 0.0F, 0.0F), false);
				expected[0] = feet;
				expected[1] = new Vec3(ship.getVelocity().x(), ship.getVelocity().y(), ship.getVelocity().z());
				expected[2] = new Vec3(ship.getAngularVelocity().x(), ship.getAngularVelocity().y(), ship.getAngularVelocity().z());
				UUID uuid = ship.getUUID();
				int blocks = ship.getStorage().blockCount();
				helper.assertValueEqual(cargoCount(ship, cargo), 640, "lingots à bord avant");
				ChunkPos sourceChunk = ship.ticketChunk();
				int sourceRadius = ship.ticketRadius();
				long epoch = ship.transitEpoch();

				arrived[0] = ShipTransfer.transfer(ship, nether, destination, null);
				ShipEntity moved = arrived[0];
				helper.assertTrue(moved != null, "transfert refusé");
				helper.assertTrue(ship.isRemoved(), "ancien vaisseau encore présent");
				helper.assertTrue(moved.level() == nether && moved.getUUID().equals(uuid), "même UUID, dans le Nether");
				helper.assertValueEqual(moved.getStorage().blockCount(), blocks, "blocs");
				helper.assertValueEqual(moved.transitEpoch(), epoch + 1, "époque de transit");
				helper.assertValueEqual(ShipRegistry.get(level.getServer()).transitEpoch(uuid), epoch + 1, "époque notée au registre");
				helper.assertValueEqual(cargoCount(moved, cargo), 640, "lingots à bord après");
				helper.assertValueEqual(droppedIron(level, ship.position()) + droppedIron(nether, moved.position()), 0, "lingots au sol");
				Vec3 velocity = new Vec3(moved.getVelocity().x(), moved.getVelocity().y(), moved.getVelocity().z());
				Vec3 spin = new Vec3(moved.getAngularVelocity().x(), moved.getAngularVelocity().y(), moved.getAngularVelocity().z());
				helper.assertTrue(velocity.distanceTo(expected[1]) < 1.0e-9, "vitesse " + velocity + " ≠ " + expected[1]);
				helper.assertTrue(spin.distanceTo(expected[2]) < 1.0e-9, "vitesse angulaire " + spin + " ≠ " + expected[2]);
				if (sourceChunk != null) {
					helper.assertValueEqual(ShipChunkTicket.holders(level, ShipChunkTicket.SIMULATION, sourceChunk, ShipChunkTicket.SIMULATION_RADIUS), 0,
						"ticket de simulation retenu dans l'overworld");
					helper.assertValueEqual(ShipChunkTicket.holders(level, ShipChunkTicket.LOADING, sourceChunk, sourceRadius), 0,
						"ticket de chargement retenu dans l'overworld");
				}
				helper.assertTrue(pilot.level() == nether && pilot.getVehicle() == moved, "pilote rassis dans le Nether");
				helper.assertTrue(cockpit.equals(moved.seats().seatOf(pilot.getId())), "même poste : " + moved.seats().seatOf(pilot.getId()));
				ShipAttachment attachment = ShipAttachable.of(walker);
				helper.assertTrue(walker.level() == nether && attachment != null && attachment.shipId == moved.getId(), "joueur ré-attaché");
				helper.assertTrue(attachment.feet.distanceTo(expected[0]) < 1.0e-9, "mêmes pieds locaux : " + attachment.feet);
				helper.assertTrue(moved.control().isCoasting(nether.getGameTime()), "croisière après le passage");
				SpaceCraft.LOGGER.info("[OrbitTest] transfert en {} ms", String.format(Locale.ROOT, "%.2f", ShipTransfer.lastDurationNanos / 1.0e6));
			})
			.thenWaitUntil(() -> helper.assertTrue(arrived[0].wasSimulatedLastTick(), "vaisseau pas encore simulé dans le Nether"))
			.thenExecuteAfter(20, () -> {
				ShipEntity moved = arrived[0];
				Vec3 spin = new Vec3(moved.getAngularVelocity().x(), moved.getAngularVelocity().y(), moved.getAngularVelocity().z());
				helper.assertTrue(spin.distanceTo(expected[2]) < 1.0e-6, "rotation freinée pendant la croisière : " + spin);
				// Première entrée fraîche (nulle) : fin de la croisière, les gyroscopes freinent.
				moved.applyPilotInput(PilotInput.ZERO, false);
			})
			.thenExecuteAfter(20, () -> {
				ShipEntity moved = arrived[0];
				helper.assertTrue(!moved.control().isCoasting(nether.getGameTime()), "croisière terminée par l'entrée fraîche");
				helper.assertTrue(moved.getAngularVelocity().length() < 0.3 - 0.05, "rotation non freinée : " + moved.getAngularVelocity().length());
			})
			.thenExecute(() -> {
				level.getServer().getPlayerList().remove(pilot);
				level.getServer().getPlayerList().remove(walker);
				arrived[0].discard();
				forceNether(nether, destination, false);
			})
			.thenSucceed();
	}

	/**
	 * Coût du transfert du plus gros vaisseau assemblable (P6B_DESIGN §14, budget 50 ms) : cube de 16 × 16 × 16 blocs
	 * (4096). La durée est journalisée ; l'assertion, large, ne vise qu'une régression grossière (machine de test variable).
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 3000)
	public void largeShipTransferCost(GameTestHelper helper) {
		ServerLevel nether = nether(helper);
		ShipBlockStorage storage = new ShipBlockStorage();
		for (BlockPos pos : BlockPos.betweenClosed(0, 0, 0, 15, 15, 15)) {
			storage.setBlockState(pos, ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
		}
		ShipEntity ship = ShipEntity.create(helper.getLevel(), storage, helper.absolutePos(new BlockPos(2, 40, 2)));
		helper.assertTrue(helper.getLevel().addFreshEntity(ship), "ajout du vaisseau");
		Vec3 destination = new Vec3(ship.getX(), NETHER_Y, ship.getZ());
		forceNether(nether, destination, true);
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(netherReady(nether, destination), "chunks du Nether pas encore générés"))
			.thenExecute(() -> {
				ShipEntity moved = ShipTransfer.transfer(ship, nether, destination, null);
				helper.assertTrue(moved != null, "transfert refusé");
				helper.assertValueEqual(moved.getStorage().blockCount(), 4096, "blocs");
				double millis = ShipTransfer.lastDurationNanos / 1.0e6;
				SpaceCraft.LOGGER.info("[OrbitTest] transfert de 4096 blocs en {} ms", String.format(Locale.ROOT, "%.2f", millis));
				helper.assertTrue(millis < 250.0, "transfert de 4096 blocs trop lent : " + millis + " ms");
				moved.discard();
				forceNether(nether, destination, false);
			})
			.thenSucceed();
	}

	/** Recréation impossible (simulée) : l'ancien vaisseau reste, époque inchangée, pilote rassis et joueur ré-attaché. */
	@GameTest(environment = NO_GRAVITY, maxTicks = 3000)
	public void failedTransferRollsBack(GameTestHelper helper) {
		ServerLevel nether = nether(helper);
		ShipEntity ship = buildShip(helper);
		Vec3 destination = new Vec3(ship.getX(), NETHER_Y, ship.getZ());
		forceNether(nether, destination, true);
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(netherReady(nether, destination), "chunks du Nether pas encore générés"))
			.thenExecute(() -> {
				failTransferAndCheck(helper, ship, nether, destination);
				forceNether(nether, destination, false);
			})
			.thenSucceed();
	}

	private static void failTransferAndCheck(GameTestHelper helper, ShipEntity ship, ServerLevel nether, Vec3 destination) {
		BlockPos cockpit = local(helper, ship, new BlockPos(3, 2, 1));
		ServerPlayer pilot = ShipAttachGameTests.survivalPlayer(helper);
		ServerPlayer walker = ShipAttachGameTests.survivalPlayer(helper);
		helper.assertTrue(ship.trySeat(pilot, cockpit).consumesAction(), "pilote assis");
		BlockPos min = new BlockPos(ship.getStorage().bounds().minX(), ship.getStorage().bounds().minY(), ship.getStorage().bounds().minZ());
		Vec3 feet = new Vec3(min.getX() + 2.5, min.getY() + 1.0, min.getZ() + 3.5);
		helper.assertTrue(ServerShipAttachments.serverAttach(walker, ship, feet, 0.0F, 0.0F), "joueur attaché");
		long epoch = ship.transitEpoch();
		TestHooks.failNextTransfer();
		ShipEntity moved = ShipTransfer.transfer(ship, nether, destination, null);
		helper.assertTrue(moved == null, "le transfert aurait dû échouer");
		helper.assertTrue(!ship.isRemoved(), "ancien vaisseau retiré malgré l'échec");
		helper.assertValueEqual(ship.transitEpoch(), epoch, "époque revenue en arrière");
		helper.assertTrue(pilot.getVehicle() == ship && cockpit.equals(ship.seats().seatOf(pilot.getId())), "pilote rassis au même poste");
		ShipAttachment attachment = ShipAttachable.of(walker);
		helper.assertTrue(attachment != null && attachment.shipId == ship.getId() && attachment.feet.distanceTo(feet) < 1.0e-9, "joueur ré-attaché");
		helper.getLevel().getServer().getPlayerList().remove(pilot);
		helper.getLevel().getServer().getPlayerList().remove(walker);
		ship.discard();
	}

	// --- Garde anti-duplication (époque de transit) --------------------------------------------------

	private static CompoundTag save(GameTestHelper helper, ShipEntity ship) {
		try (ProblemReporter.ScopedCollector reporter = new ProblemReporter.ScopedCollector(SpaceCraft.LOGGER)) {
			TagValueOutput output = TagValueOutput.createWithContext(reporter, helper.getLevel().registryAccess());
			ship.saveWithoutId(output);
			return output.buildResult();
		}
	}

	static ShipEntity load(GameTestHelper helper, ServerLevel level, CompoundTag tag) {
		ShipEntity copy = new ShipEntity(ModEntities.SHIP, level);
		try (ProblemReporter.ScopedCollector reporter = new ProblemReporter.ScopedCollector(SpaceCraft.LOGGER)) {
			copy.load(TagValueInput.create(reporter, level.registryAccess(), tag));
		}
		return copy;
	}

	private static ShipEntity smallShip(GameTestHelper helper, Vec3 at) {
		ShipBlockStorage storage = new ShipBlockStorage();
		storage.setBlockState(BlockPos.ZERO, ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
		ShipEntity ship = ShipEntity.create(helper.getLevel(), storage, BlockPos.containing(at));
		helper.assertTrue(helper.getLevel().addFreshEntity(ship), "ajout du vaisseau");
		return ship;
	}

	/**
	 * Copie périmée (P6B_DESIGN §3.8) : un vaisseau sauvegardé à l'époque n, alors que le registre note n + 1 (la copie
	 * recréée ailleurs a été sauvée avant un plantage), est écarté à son chargement : pas indexé, retiré en fin de tick.
	 */
	@GameTest
	public void staleCopyIsDiscardedOnLoad(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		ShipEntity ship = smallShip(helper, Vec3.atCenterOf(helper.absolutePos(new BlockPos(2, 0, 2)).atY(1400)));
		CompoundTag stale = save(helper, ship);
		ship.beginTransit();
		ShipRegistry.get(level.getServer()).update(ship);
		// Déchargé avec son chunk (le registre garde son entrée, époque n + 1).
		ship.remove(Entity.RemovalReason.UNLOADED_TO_CHUNK);
		ShipEntity copy = load(helper, level, stale);
		helper.assertValueEqual(copy.transitEpoch(), 0L, "époque de la copie");
		level.addFreshEntity(copy);
		helper.assertTrue(copy.isStaleCopy(), "copie périmée non détectée");
		helper.assertTrue(ShipManager.get(level).byId(copy.getId()) == null, "copie périmée indexée");
		helper.runAfterDelay(2, () -> {
			helper.assertTrue(copy.isRemoved(), "copie périmée toujours présente");
			ShipRegistry.get(level.getServer()).remove(copy.getUUID());
			helper.succeed();
		});
	}

	/**
	 * Copie plus récente : le registre est mis à jour, et une copie plus ancienne déjà chargée dans un autre niveau est
	 * retirée (le dernier état sauvegardé l'emporte).
	 */
	@GameTest(maxTicks = 3000)
	public void newerCopyWinsOverAnOlderLoadedCopy(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		ServerLevel nether = nether(helper);
		ShipEntity older = smallShip(helper, Vec3.atCenterOf(helper.absolutePos(new BlockPos(2, 0, 2)).atY(1400)));
		Vec3 netherPoint = new Vec3(older.getX(), NETHER_Y, older.getZ());
		forceNether(nether, netherPoint, true);
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(netherReady(nether, netherPoint), "chunks du Nether pas encore générés"))
			.thenExecute(() -> {
				CompoundTag tag = save(helper, older);
				tag.putLong("transit_epoch", 3L);
				ShipEntity newer = load(helper, nether, tag);
				newer.setPos(netherPoint.x, netherPoint.y, netherPoint.z);
				helper.assertTrue(nether.addFreshEntity(newer), "ajout de la copie récente");
				helper.assertTrue(!newer.isStaleCopy(), "la copie récente doit être gardée");
				helper.assertValueEqual(ShipRegistry.get(level.getServer()).transitEpoch(newer.getUUID()), 3L, "registre mis à jour");
				helper.assertTrue(older.isStaleCopy(), "l'ancienne copie chargée doit être écartée");
			})
			.thenExecuteAfter(2, () -> {
				helper.assertTrue(older.isRemoved(), "ancienne copie toujours présente");
				ShipEntity newer = nether.getEntity(older.getUUID()) instanceof ShipEntity s ? s : null;
				helper.assertTrue(newer != null && !newer.isRemoved(), "copie récente perdue");
				newer.discard();
				forceNether(nether, netherPoint, false);
			})
			.thenSucceed();
	}

	/**
	 * Passage en attente d'écriture (arrêt brutal avant la sauvegarde qui suit un passage) : une copie d'époque inférieure
	 * qui se charge est gardée (elle est peut-être la seule sur disque) et le registre revient à elle.
	 */
	@GameTest
	public void pendingTransitKeepsAnOlderCopy(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		ShipEntity ship = smallShip(helper, Vec3.atCenterOf(helper.absolutePos(new BlockPos(2, 0, 2)).atY(1400)));
		CompoundTag older = save(helper, ship);
		ship.beginTransit();
		ShipRegistry registry = ShipRegistry.get(level.getServer());
		registry.recordTransit(ship);
		helper.assertTrue(registry.isTransitPending(ship.getUUID()), "passage noté en attente");
		// La copie d'arrivée n'a jamais été écrite : seule l'ancienne revient (simulé : la nouvelle quitte ce niveau).
		ship.remove(Entity.RemovalReason.CHANGED_DIMENSION);
		ShipEntity copy = load(helper, level, older);
		helper.assertTrue(level.addFreshEntity(copy), "ajout de l'ancienne copie");
		helper.assertTrue(!copy.isStaleCopy(), "l'ancienne copie doit être gardée tant que le passage est en attente");
		helper.assertValueEqual(registry.transitEpoch(copy.getUUID()), 0L, "registre revenu à l'ancienne copie");
		helper.assertTrue(!registry.isTransitPending(copy.getUUID()), "attente levée");
		helper.runAfterDelay(2, () -> {
			helper.assertTrue(!copy.isRemoved(), "ancienne copie retirée");
			copy.discard();
			helper.succeed();
		});
	}

	/**
	 * Deux copies dans un même niveau (mixin M14) : la plus récente, chargée après, remplace l'ancienne (vanilla l'aurait
	 * refusée, UUID déjà connu) ; une copie plus ancienne qui arrive ensuite est refusée.
	 */
	@GameTest
	public void newestCopyWinsInTheSameLevel(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		ShipEntity older = smallShip(helper, Vec3.atCenterOf(helper.absolutePos(new BlockPos(2, 0, 2)).atY(1400)));
		UUID uuid = older.getUUID();
		CompoundTag tag = save(helper, older);
		tag.putLong("transit_epoch", 2L);
		ShipEntity newer = load(helper, level, tag);
		helper.assertTrue(level.addFreshEntity(newer), "copie récente refusée dans le même niveau");
		helper.assertTrue(older.isRemoved() && older.isStaleCopy(), "ancienne copie gardée");
		helper.assertTrue(level.getEntity(uuid) == newer && !newer.isStaleCopy(), "copie récente absente");
		helper.assertValueEqual(ShipRegistry.get(level.getServer()).transitEpoch(uuid), 2L, "registre à la copie récente");
		CompoundTag stale = save(helper, newer);
		stale.putLong("transit_epoch", 1L);
		ShipEntity late = load(helper, level, stale);
		helper.assertTrue(!level.addFreshEntity(late), "copie plus ancienne acceptée");
		helper.assertTrue(level.getEntity(uuid) == newer && !newer.isRemoved(), "copie récente retirée par une plus ancienne");
		helper.runAfterDelay(2, () -> {
			helper.assertTrue(!newer.isRemoved(), "copie récente retirée");
			newer.discard();
			helper.succeed();
		});
	}

	/**
	 * Persistance d'un passage ({@code TransitSaves}, retenue de la garde {@code ShipSaves} depuis l'audit du 2026-12-05) : juste
	 * après, le chunk de départ est retenu (ticket de chargement seul) et le registre note la nouvelle époque en attente ; une
	 * sauvegarde rend le départ (la copie d'arrivée, chargée, a été écrite avec lui), la suivante lève l'attente. Vers l'End : ses chunks forcés ne croisent pas ceux des tests du
	 * Nether qui tournent en même temps ({@code setChunkForced} n'a pas de compteur).
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 3000)
	public void transitHoldsItsDepartureUntilSaved(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		ServerLevel dest = end(helper);
		ShipEntity ship = smallShip(helper, Vec3.atCenterOf(helper.absolutePos(new BlockPos(2, 0, 2)).atY(1400)));
		Vec3 destination = new Vec3(ship.getX(), NETHER_Y, ship.getZ());
		forceNether(dest, destination, true);
		ShipEntity[] arrived = new ShipEntity[1];
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(netherReady(dest, destination), "chunks de l'End pas encore générés"))
			.thenExecute(() -> {
				ChunkPos departure = ChunkPos.containing(ship.blockPosition());
				UUID uuid = ship.getUUID();
				arrived[0] = ShipTransfer.transfer(ship, dest, destination, null);
				helper.assertTrue(arrived[0] != null, "transfert refusé");
				ShipRegistry registry = ShipRegistry.get(level.getServer());
				int held = SharedTickets.holders(level, ShipSaves.HOLD, departure, 0);
				helper.assertTrue(held >= 1, "chunk de départ non retenu");
				helper.assertTrue(TransitSaves.holdsDeparture(uuid), "départ suivi");
				helper.assertTrue(registry.isTransitPending(uuid), "nouvelle époque en attente au registre");
				// Sauvegarde : la copie d'arrivée, chargée, est écrite avec le chunk de départ ; le départ est rendu.
				ServerLifecycleEvents.AFTER_SAVE.invoker().onAfterSave(level.getServer(), false, false);
				helper.assertTrue(SharedTickets.holders(level, ShipSaves.HOLD, departure, 0) < held, "chunk de départ non rendu");
				helper.assertTrue(!TransitSaves.holdsDeparture(uuid), "départ encore suivi");
				helper.assertTrue(registry.isTransitPending(uuid), "attente levée avant la sauvegarde suivante");
				ServerLifecycleEvents.AFTER_SAVE.invoker().onAfterSave(level.getServer(), false, false);
				helper.assertTrue(!registry.isTransitPending(uuid), "attente non levée à la sauvegarde suivante");
				helper.assertValueEqual(registry.transitEpoch(uuid), 1L, "époque au registre");
			})
			.thenExecute(() -> {
				arrived[0].discard();
				forceNether(dest, destination, false);
			})
			.thenSucceed();
	}

	/**
	 * Copie d'arrivée refusée par la destination (UUID déjà pris par une autre entité) alors que l'ancien vaisseau est déjà
	 * retiré : le vaisseau est recréé à l'identique à son point de départ (mêmes blocs, époque d'avant), rien n'est perdu.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 3000)
	public void refusedArrivalReinstatesTheShipAtItsDeparture(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		ServerLevel dest = end(helper);
		ShipEntity ship = smallShip(helper, Vec3.atCenterOf(helper.absolutePos(new BlockPos(2, 0, 2)).atY(1400)));
		Vec3 destination = new Vec3(ship.getX(), NETHER_Y, ship.getZ());
		forceNether(dest, destination, true);
		ItemEntity[] squatter = new ItemEntity[1];
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(netherReady(dest, destination), "chunks de l'End pas encore générés"))
			.thenExecute(() -> {
				UUID uuid = ship.getUUID();
				Vec3 before = ship.position();
				int blocks = ship.getStorage().blockCount();
				squatter[0] = new ItemEntity(dest, destination.x + 4.0, destination.y, destination.z, new ItemStack(Items.STICK));
				squatter[0].setUUID(uuid);
				squatter[0].setNoGravity(true);
				helper.assertTrue(dest.addFreshEntity(squatter[0]), "ajout de l'entité qui prend l'UUID");
				int failures = ShipTransfer.failures;
				helper.assertTrue(ShipTransfer.transfer(ship, dest, destination, null) == null, "transfert accepté malgré l'UUID pris");
				helper.assertValueEqual(ShipTransfer.failures, failures + 1, "échec compté");
				helper.assertTrue(level.getEntity(uuid) instanceof ShipEntity, "vaisseau perdu");
				ShipEntity back = (ShipEntity) level.getEntity(uuid);
				helper.assertTrue(back != ship && !back.isRemoved() && !back.isStaleCopy(), "vaisseau non recréé");
				helper.assertValueEqual(back.getStorage().blockCount(), blocks, "blocs du vaisseau recréé");
				helper.assertValueEqual(back.transitEpoch(), 0L, "époque d'avant le passage");
				helper.assertTrue(back.position().distanceTo(before) < 1.0e-6, "recréé ailleurs : " + back.position());
				helper.assertTrue(!TransitSaves.holdsDeparture(uuid), "départ retenu après un échec");
			})
			.thenExecuteAfter(2, () -> {
				ShipEntity back = (ShipEntity) level.getEntity(squatter[0].getUUID());
				helper.assertTrue(back != null && !back.isRemoved(), "vaisseau recréé retiré (garde anti-duplication)");
				back.discard();
				squatter[0].discard();
				forceNether(dest, destination, false);
			})
			.thenSucceed();
	}

	// --- Orchestration ---------------------------------------------------------------------------------

	/**
	 * Suivi des états (P6B_DESIGN §3.3, P6C_DESIGN §C), vers la tranche 0 (l'End en test) : un vaisseau qui monte à 40 m/s
	 * sous le seuil est en approche (ticket de préchargement posé dans la destination), puis, le seuil franchi, passe dès
	 * que la destination est prête, au-dessus du point de la Terre de test qui correspond à son (x, z) (hors de la carte ici :
	 * structure de test loin de l'origine, point de bord) ; vitesse tournée de même norme, en s'éloignant ; ensuite, délai
	 * sans nouveau passage.
	 */
	@GameTest(environment = EARTH_TRANSIT, maxTicks = 4000)
	public void approachPreloadThenTransit(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		ServerLevel dest = end(helper);
		Vec3 start = Vec3.atCenterOf(helper.absolutePos(new BlockPos(2, 0, 2))).with(Direction.Axis.Y, 1150.0);
		ShipEntity ship = smallShip(helper, start);
		UUID uuid = ship.getUUID();
		com.spacecraft.space.transit.TransitPlan expected = com.spacecraft.space.orbit.OrbitMapping.toSpace(EarthTransitGameTests.TEST_EARTH,
			new Vec3(start.x, 1200.0, start.z), Level.END);
		boolean[] seenApproach = new boolean[1];
		ShipEntity[] arrived = new ShipEntity[1];
		helper.startSequence()
			.thenExecuteAfter(1, () -> ship.setVelocity(new Vector3d(0.0, 40.0, 0.0)))
			.thenWaitUntil(() -> {
				OrbitState state = OrbitTransitions.state(ship);
				if (state == OrbitState.APPROACH) {
					seenApproach[0] = true;
					OrbitPreload preload = OrbitTransitions.preload(ship);
					helper.assertTrue(preload != null && preload.isHeld(), "approche sans préchargement");
				}
				helper.assertTrue(seenApproach[0], "pas encore en approche : " + state);
			})
			.thenWaitUntil(() -> {
				arrived[0] = dest.getEntity(uuid) instanceof ShipEntity moved ? moved : null;
				helper.assertTrue(arrived[0] != null, "pas encore passé (état " + OrbitTransitions.state(ship) + ", y " + ship.getY() + ")");
			})
			.thenExecute(() -> {
				ShipEntity moved = arrived[0];
				helper.assertTrue(ship.isRemoved(), "ancien vaisseau encore dans l'overworld");
				// Point de bord de la carte (hors carte) ; un décalage de la recherche d'arrivée reste sous 50 blocs.
				helper.assertTrue(expected.surface().outsideMap(), "structure hors de la carte de test");
				helper.assertTrue(moved.position().distanceTo(expected.arrival()) < 50.0, "arrivée " + moved.position() + " loin de " + expected.arrival());
				helper.assertTrue(OrbitTransitions.inCooldown(moved), "délai après le passage");
				Vec3 velocity = new Vec3(moved.getVelocity().x(), moved.getVelocity().y(), moved.getVelocity().z());
				helper.assertTrue(Math.abs(velocity.length() - 40.0) < 1.0e-6, "norme de la vitesse conservée : " + velocity);
				helper.assertTrue(velocity.distanceTo(expected.rotate(new Vec3(0.0, 40.0, 0.0))) < 1.0e-6, "vitesse tournée (R_fᵀ) : " + velocity);
			})
			.thenExecuteAfter(45, () -> {
				helper.assertTrue(!OrbitTransitions.inCooldown(arrived[0]), "délai terminé après 40 ticks");
				arrived[0].discard();
				ShipRegistry.get(level.getServer()).remove(uuid);
			})
			.thenSucceed();
	}

	/** Un vaisseau en ligne de 600 blocs au-delà du seuil est refusé ({@code TOO_LARGE}), sans préchargement ni passage. */
	@GameTest(environment = EARTH_TRANSIT, maxTicks = 100)
	public void tooLargeShipIsRefused(GameTestHelper helper) {
		ShipBlockStorage storage = new ShipBlockStorage();
		for (int x = 0; x < 600; x++) {
			storage.setBlockState(new BlockPos(x, 0, 0), ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
		}
		BlockPos origin = helper.absolutePos(new BlockPos(2, 0, 2)).atY(1250).offset(-300, 0, 0);
		ShipEntity ship = ShipEntity.create(helper.getLevel(), storage, origin);
		helper.assertTrue(helper.getLevel().addFreshEntity(ship), "ajout du vaisseau");
		helper.runAfterDelay(15, () -> {
			helper.assertValueEqual(OrbitTransitions.state(ship), OrbitState.TOO_LARGE, "état orbital");
			OrbitPreload preload = OrbitTransitions.preload(ship);
			helper.assertTrue(preload == null || !preload.isHeld(), "préchargement posé pour un vaisseau trop grand");
			helper.assertTrue(!ship.isRemoved() && ship.level() == helper.getLevel(), "le vaisseau trop grand ne doit pas passer");
			ship.discard();
			helper.succeed();
		});
	}

	// --- Point d'arrivée et tickets ------------------------------------------------------------------------

	/**
	 * {@link ArrivalFinder} contre le vrai monde : pose prévue à travers un mur de la structure → décalage trouvé ; pose
	 * prévue sur un autre vaisseau (en orbite, sans bloc) → bloquée par lui, décalage.
	 */
	@GameTest
	public void arrivalFinderAvoidsBlocksAndShips(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		for (int y = 1; y <= 3; y++) {
			for (int z = 0; z <= 6; z++) {
				helper.setBlock(new BlockPos(3, y, z), Blocks.STONE);
			}
		}
		ShipBlockStorage storage = new ShipBlockStorage();
		for (BlockPos pos : BlockPos.betweenClosed(0, 0, 0, 1, 1, 1)) {
			storage.setBlockState(pos, ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
		}
		List<AABB> boxes = ArrivalFinder.solidBoxes(storage);
		AABB bounds = new AABB(0, 0, 0, 2, 2, 2);
		Vec3 wall = Vec3.atCenterOf(helper.absolutePos(new BlockPos(3, 2, 3)));
		ShipTransform planned = new ShipTransform(new Vector3d(wall.x, wall.y, wall.z), new Quaterniond(), new Vector3d(1, 1, 1));
		ArrivalFinder.Result result = ArrivalFinder.find(new LevelOccupancyProbe(level), boxes, bounds, planned, ArrivalFinder.Search.DOWN);
		helper.assertValueEqual(result.outcome(), ArrivalFinder.Outcome.FOUND, "décalage à travers le mur");
		helper.assertTrue(result.pose().position().distance(planned.position()) >= 8.0 - 1.0e-9, "pose décalée : " + result.pose().position());

		// En orbite : un autre vaisseau à la pose prévue la bloque.
		Vec3 sky = Vec3.atCenterOf(helper.absolutePos(new BlockPos(3, 0, 3))).with(Direction.Axis.Y, 1350.0);
		ShipEntity other = smallShip(helper, sky.subtract(0.5, 0.5, 0.5));
		ShipTransform onShip = new ShipTransform(new Vector3d(other.getX(), other.getY(), other.getZ()), new Quaterniond(), new Vector3d(1, 1, 1));
		ArrivalFinder.Result blocked = ArrivalFinder.find(new LevelOccupancyProbe(level), boxes, bounds, onShip, ArrivalFinder.Search.DOWN);
		helper.assertValueEqual(blocked.outcome(), ArrivalFinder.Outcome.FOUND, "décalage autour du vaisseau");
		helper.assertTrue(Math.abs(blocked.pose().position().y() - onShip.position().y() + 8.0) < 1.0e-9, "premier pas vers le bas : "
			+ blocked.pose().position());
		other.discard();
		helper.succeed();
	}

	/**
	 * Tickets partagés (P6B_DESIGN §3.3) : deux préchargements sur le même chunk et le même rayon partagent le ticket
	 * vanilla ; il ne disparaît qu'au départ du second. Un ticket de vaisseau sur le même chunk n'est pas touché.
	 */
	@GameTest
	public void preloadTicketsAreShared(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		ChunkPos chunk = ChunkPos.containing(helper.absolutePos(new BlockPos(2, 1, 2)));
		long now = level.getGameTime();
		OrbitPreload first = new OrbitPreload();
		OrbitPreload second = new OrbitPreload();
		first.update(level, chunk, 2, now);
		second.update(level, chunk, 2, now);
		SharedTickets.acquire(level, ShipChunkTicket.LOADING, chunk, 2);
		helper.assertValueEqual(SharedTickets.holders(level, OrbitPreload.TICKET, chunk, 2), 2, "deux préchargements");
		first.release();
		helper.assertValueEqual(SharedTickets.holders(level, OrbitPreload.TICKET, chunk, 2), 1, "un préchargement restant");
		helper.assertValueEqual(SharedTickets.holders(level, ShipChunkTicket.LOADING, chunk, 2), 1, "ticket de vaisseau intact");
		second.release();
		helper.assertValueEqual(SharedTickets.holders(level, OrbitPreload.TICKET, chunk, 2), 0, "plus aucun préchargement");
		SharedTickets.release(level, ShipChunkTicket.LOADING, chunk, 2);
		helper.assertValueEqual(SharedTickets.holders(level, ShipChunkTicket.LOADING, chunk, 2), 0, "ticket de vaisseau rendu");
		helper.succeed();
	}
}
