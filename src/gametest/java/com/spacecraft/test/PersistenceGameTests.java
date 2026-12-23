package com.spacecraft.test;

import com.spacecraft.SpaceCraft;
import com.spacecraft.content.blockentity.CargoContainerBlockEntity;
import com.spacecraft.mixin.ChunkMapAccessor;
import com.spacecraft.mixin.ServerLevelEntitiesAccessor;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.ModEntities;
import com.spacecraft.ship.SharedTickets;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.ShipRegistry;
import com.spacecraft.ship.ShipSaves;
import com.spacecraft.ship.assembly.ShipAssembler;
import com.spacecraft.ship.assembly.ShipDisassembler;
import com.spacecraft.ship.assembly.ShipOperationResult;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.test.mixin.EntityManagerStorageAccessor;
import com.spacecraft.test.mixin.EntityStorageAccessor;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.UUIDUtil;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ChunkHolder;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.chunk.storage.SimpleRegionStorage;
import net.minecraft.world.level.entity.Visibility;
import net.minecraft.world.level.portal.TeleportTransition;
import net.minecraft.world.level.storage.TagValueInput;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.joml.Vector3d;
import org.jspecify.annotations.Nullable;

/**
 * Garde de persistance des vaisseaux ({@link ShipSaves}, audit de sécurité du 2026-12-05, lot F) : ce qu'un redémarrage après un
 * arrêt brutal trouverait sur disque. Le « disque » est lu brut dans le stockage du niveau ({@link #onDisk} pour les entités,
 * {@link #terrainBlockEntities} pour le terrain), écritures encore en file comprises (elles aboutissent en quelques millisecondes,
 * sans attendre de sauvegarde) : c'est l'état que relirait le serveur s'il s'arrêtait là, sans la sauvegarde suivante.
 * <ul>
 *   <li>3.H1 : un vaisseau sorti du chunk où il est sur disque n'y est plus réécrit vide avant d'être écrit ailleurs ; l'ancre est
 *       notée au chargement, et suivie à un {@code /tp} ;</li>
 *   <li>3.H2 : un assemblage et un désassemblage à cheval sur deux chunks atteignent le disque d'un bloc, terrain et vaisseau
 *       ensemble ;</li>
 *   <li>3.M1 : les deux vaisseaux d'une scission restent chargés jusqu'à la sauvegarde qui les écrit tous les deux ; aucun n'est écrit
 *       seul, ni par un déchargement, ni par une écriture immédiate voisine ;</li>
 *   <li>vaisseau détruit : effacé tout de suite du chunk où il était encore sur disque.</li>
 * </ul>
 * Gravité coupée. Les tests qui déclenchent une vraie sauvegarde ({@code saveAllChunks}, comme la sauvegarde automatique, qui rend
 * toutes les retenues) ont chacun leur lot ; les autres se partagent {@code save_hold_misc}, loin les uns des autres dans l'End. Une
 * sauvegarde automatique pendant une attente rend aussi les retenues : les assertions qui en dépendent sont alors sautées
 * ({@link #SAVES}).
 */
public class PersistenceGameTests {
	private static final String FLIGHT = "spacecraft-test:save_hold_flight";
	private static final String SPLIT = "spacecraft-test:save_hold_split";
	private static final String ASSEMBLY = "spacecraft-test:save_hold_assembly";
	private static final String MISC = "spacecraft-test:save_hold_misc";
	/** Départ du vol de 3.H1, dans l'End, loin de tout autre test (centre d'un chunk, en l'air). */
	private static final Vec3 DEPARTURE = new Vec3(-5992.5, 200.5, 6008.5);
	/** Arrivée : 40 chunks plus à l'est. */
	private static final Vec3 ARRIVAL = DEPARTURE.add(640.0, 0.0, 0.0);
	/** Vaisseau détruit loin de son ancre. */
	private static final Vec3 DESTROY_ANCHOR = new Vec3(-5992.5, 200.5, 7008.5);
	private static final Vec3 DESTROY_AT = DESTROY_ANCHOR.add(160.0, 0.0, 0.0);
	/** Scission dont le morceau part loin, puis perd ses chunks. */
	private static final Vec3 SPLIT_OLD = new Vec3(-5992.5, 200.5, 8008.5);
	private static final Vec3 SPLIT_PIECE = SPLIT_OLD.add(320.0, 0.0, 0.0);
	/** Vaisseau relu, puis déplacé par un {@code /tp}. */
	private static final Vec3 LOAD_AT = new Vec3(-5992.5, 200.5, 9008.5);
	private static final Vec3 TELEPORT_TO = LOAD_AT.add(160.0, 0.0, 0.0);
	/** Assemblage et désassemblage à cheval sur deux chunks (vers l'est). */
	private static final Vec3 ASSEMBLY_AT = new Vec3(-5992.5, 200.5, 10008.5);
	/** Scission à cheval sur deux chunks, puis écriture immédiate voisine. */
	private static final Vec3 PINNED_AT = new Vec3(-5992.5, 200.5, 11008.5);
	/** Vaisseau parti de son ancre puis masqué (chunk passé HIDDEN, pas encore déchargé). */
	private static final Vec3 HIDDEN_ANCHOR = new Vec3(-5992.5, 200.5, 12008.5);
	private static final Vec3 HIDDEN_AT = HIDDEN_ANCHOR.add(160.0, 0.0, 0.0);
	/** Copie plus récente qui remplace, dans le même niveau, une copie chargée (M14). */
	private static final Vec3 OLDER_COPY_AT = new Vec3(-5992.5, 200.5, 13008.5);
	private static final Vec3 NEWER_COPY_AT = OLDER_COPY_AT.add(160.0, 0.0, 0.0);
	/** Ticks laissés au chunk de départ pour se décharger, sans ticket (quelques suffisent). */
	private static final int UNLOAD_WAIT = 100;
	/** Ticks laissés au chunk d'un morceau qui vient de bouger : ses propres tickets expirent d'abord (sommeil, puis 60 ticks). */
	private static final int PIECE_UNLOAD_WAIT = 400;
	/** Sauvegardes vues ({@code AFTER_SAVE}) : une sauvegarde automatique pendant une attente rend les retenues. */
	private static final AtomicInteger SAVES = new AtomicInteger();

	static {
		ServerLifecycleEvents.AFTER_SAVE.register((server, flush, force) -> SAVES.incrementAndGet());
	}

	/**
	 * Identifiants des entités du chunk sur disque (écritures en file comprises) : ce qu'un redémarrage relirait. Lecture
	 * bloquante, servie par le fil d'entrées-sorties du stockage.
	 */
	static Set<UUID> onDisk(ServerLevel level, ChunkPos chunk) {
		Object manager = ((ServerLevelEntitiesAccessor) level).spacecraft$entityManager();
		Object storage = ((EntityManagerStorageAccessor) manager).spacecrafttest$permanentStorage();
		SimpleRegionStorage region = ((EntityStorageAccessor) storage).spacecrafttest$simpleRegionStorage();
		Optional<CompoundTag> tag = region.read(chunk).join();
		Set<UUID> ids = new HashSet<>();
		tag.ifPresent(root -> root.getListOrEmpty("Entities").compoundStream()
			.forEach(entity -> entity.read("UUID", UUIDUtil.CODEC).ifPresent(ids::add)));
		return ids;
	}

	/** NBT de l'entité {@code uuid} dans le chunk sur disque (écritures en file comprises), ou null. */
	static @Nullable CompoundTag entityOnDisk(ServerLevel level, ChunkPos chunk, UUID uuid) {
		Object manager = ((ServerLevelEntitiesAccessor) level).spacecraft$entityManager();
		Object storage = ((EntityManagerStorageAccessor) manager).spacecrafttest$permanentStorage();
		SimpleRegionStorage region = ((EntityStorageAccessor) storage).spacecrafttest$simpleRegionStorage();
		return region.read(chunk).join().stream().flatMap(root -> root.getListOrEmpty("Entities").compoundStream())
			.filter(entity -> entity.read("UUID", UUIDUtil.CODEC).filter(uuid::equals).isPresent()).findFirst().orElse(null);
	}

	/** Block entities du chunk de terrain sur disque (écritures en file comprises), par position. */
	static Map<BlockPos, CompoundTag> terrainBlockEntities(ServerLevel level, ChunkPos chunk) {
		Optional<CompoundTag> tag = level.getChunkSource().chunkMap.read(chunk).join();
		Map<BlockPos, CompoundTag> found = new HashMap<>();
		tag.ifPresent(root -> root.getListOrEmpty("block_entities").compoundStream()
			.forEach(blockEntity -> found.put(new BlockPos(blockEntity.getIntOr("x", 0), blockEntity.getIntOr("y", 0), blockEntity.getIntOr("z", 0)),
				blockEntity)));
		return found;
	}

	private static ShipEntity oneBlockShip(ServerLevel level, Vec3 at) {
		ShipBlockStorage storage = new ShipBlockStorage();
		storage.setBlockState(BlockPos.ZERO, ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
		return ShipEntity.create(level, storage, BlockPos.containing(at));
	}

	/** Nouvelle entité relue du NBT dans {@code level} (comme au chargement d'un chunk), sans l'ajouter. */
	private static ShipEntity read(ServerLevel level, CompoundTag saved) {
		ShipEntity loaded = new ShipEntity(ModEntities.SHIP, level);
		try (ProblemReporter.ScopedCollector reporter = new ProblemReporter.ScopedCollector(SpaceCraft.LOGGER)) {
			loaded.load(TagValueInput.create(reporter, level.registryAccess(), saved));
		}
		return loaded;
	}

	/** Chunk attendu (la garde peut n'en avoir aucun : {@code assertValueEqual} ne prend pas de valeur nulle). */
	private static void assertPlace(GameTestHelper helper, ShipSaves.@Nullable Place actual, ShipSaves.Place expected, String name) {
		helper.assertTrue(expected.equals(actual), name + " : " + actual + " au lieu de " + expected);
	}

	private static int held(ServerLevel level, ChunkPos chunk) {
		return SharedTickets.holders(level, ShipSaves.HOLD, chunk, 0);
	}

	private static ChunkPos chunkOf(Vec3 point) {
		return ChunkPos.containing(BlockPos.containing(point));
	}

	/** Chunk de terrain prêt à être écrit tout de suite (chargé, sans promotion en cours). */
	private static boolean readyForSaving(ServerLevel level, BlockPos pos) {
		ChunkHolder holder = ((ChunkMapAccessor) level.getChunkSource().chunkMap).spacecraft$getVisibleChunkIfPresent(ChunkPos.pack(pos));
		return holder != null && holder.isReadyForSaving() && level.areEntitiesLoaded(ChunkPos.pack(pos));
	}

	// --- 3.H1 : vol ---------------------------------------------------------------------------------

	/**
	 * Vaisseau écrit dans le chunk A (sauvegarde ou écriture immédiate), puis parti 40 chunks plus loin (B) ; A n'a plus ni joueur ni
	 * ticket. Avant le lot F, A se déchargeait, réécrit sans le vaisseau, bien avant que la sauvegarde suivante n'écrive B : un arrêt
	 * brutal entre les deux perdait le vaisseau. Désormais A reste chargé (retenue de chargement seul, rayon 0) : sur disque, le
	 * vaisseau est toujours en A ou en B. La sauvegarde suivante l'écrit en B, réécrit A sans lui et rend la retenue.
	 */
	@GameTest(environment = FLIGHT, maxTicks = 2400)
	public void flightKeepsTheChunkWhereTheShipIsOnDisk(GameTestHelper helper) {
		ServerLevel end = OrbitGameTests.end(helper);
		ChunkPos departure = chunkOf(DEPARTURE);
		ChunkPos arrival = chunkOf(ARRIVAL);
		OrbitGameTests.forceNether(end, DEPARTURE, true);
		OrbitGameTests.forceNether(end, ARRIVAL, true);
		ShipEntity[] ship = new ShipEntity[1];
		long[] unforcedAt = new long[1];
		int[] savesBefore = new int[1];
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(OrbitGameTests.netherReady(end, DEPARTURE) && OrbitGameTests.netherReady(end, ARRIVAL),
				"chunks de l'End pas encore prêts"))
			.thenExecute(() -> {
				ship[0] = oneBlockShip(end, DEPARTURE);
				helper.assertTrue(end.addFreshEntity(ship[0]), "ajout du vaisseau");
				UUID uuid = ship[0].getUUID();
				helper.assertTrue(ShipSaves.writeNow(ship[0]), "écriture immédiate refusée");
				helper.assertTrue(onDisk(end, departure).contains(uuid), "vaisseau absent du disque en A après son écriture");
				assertPlace(helper, ShipSaves.written(uuid), new ShipSaves.Place(end, departure), "ancre");
				int before = held(end, departure);
				// En vol : il quitte A pour B.
				ship[0].setPose(new Vector3d(ARRIVAL.x, ARRIVAL.y, ARRIVAL.z), new Quaterniond());
				helper.assertValueEqual(ship[0].chunkPosition(), arrival, "chunk d'arrivée");
				helper.assertTrue(ShipSaves.holds(uuid).contains(new ShipSaves.Place(end, departure)), "ancre A non retenue au départ");
				helper.assertValueEqual(held(end, departure), before + 1, "tickets de retenue en A");
				// Plus rien d'autre ne garde A : sans la retenue, il se décharge en quelques ticks.
				OrbitGameTests.forceNether(end, DEPARTURE, false);
				unforcedAt[0] = helper.getTick();
				savesBefore[0] = SAVES.get();
			})
			.thenWaitUntil(() -> helper.assertTrue(!end.areEntitiesLoaded(departure.pack()) || helper.getTick() - unforcedAt[0] >= UNLOAD_WAIT,
				"chunk A encore chargé"))
			.thenExecute(() -> {
				UUID uuid = ship[0].getUUID();
				// Arrêt brutal ici : le redémarrage relirait A et B tels qu'ils sont sur disque.
				Set<UUID> atDeparture = onDisk(end, departure);
				Set<UUID> atArrival = onDisk(end, arrival);
				helper.assertTrue(atDeparture.contains(uuid) || atArrival.contains(uuid),
					"vaisseau perdu par un arrêt brutal : ni en A (" + atDeparture + ") ni en B (" + atArrival + ") sur disque");
				if (SAVES.get() == savesBefore[0]) {
					// (Une sauvegarde automatique pendant l'attente a écrit B et rendu la retenue : A a pu se décharger, sans perte.)
					helper.assertTrue(end.areEntitiesLoaded(departure.pack()), "chunk A déchargé malgré la retenue");
				}
				// Sauvegarde (automatique ou save-all) : écrit B avec le vaisseau, A sans lui, et rend la retenue.
				end.getServer().saveAllChunks(true, false, false);
				helper.assertTrue(onDisk(end, arrival).contains(uuid), "vaisseau absent du disque en B après la sauvegarde");
				helper.assertTrue(!onDisk(end, departure).contains(uuid), "vaisseau encore en A sur disque après la sauvegarde (doublon)");
				helper.assertTrue(ShipSaves.holds(uuid).isEmpty(), "retenue gardée après la sauvegarde : " + ShipSaves.holds(uuid));
				helper.assertValueEqual(held(end, departure), 0, "tickets de retenue en A après la sauvegarde");
				assertPlace(helper, ShipSaves.written(uuid), new ShipSaves.Place(end, arrival), "nouvelle ancre");
			})
			.thenExecute(() -> {
				ship[0].discard();
				OrbitGameTests.forceNether(end, ARRIVAL, false);
			})
			.thenSucceed();
	}

	/**
	 * Cas le plus courant de 3.H1 : vaisseau relu d'une sauvegarde (comme au chargement de son chunk, {@code ENTITY_LOAD}) : son ancre
	 * est notée là. Puis un {@code /tp} dans la même dimension (téléportation vanilla : {@code teleportSetPosition}, qui ne passe pas
	 * par {@code setPos}) l'emmène 10 chunks plus loin : l'ancre est retenue.
	 */
	@GameTest(environment = MISC, maxTicks = 2400)
	public void anchorIsNotedAtLoadAndHeldAfterATeleport(GameTestHelper helper) {
		ServerLevel end = OrbitGameTests.end(helper);
		ChunkPos loadedAt = chunkOf(LOAD_AT);
		ChunkPos teleportedTo = chunkOf(TELEPORT_TO);
		OrbitGameTests.forceNether(end, LOAD_AT, true);
		OrbitGameTests.forceNether(end, TELEPORT_TO, true);
		ShipEntity[] copy = new ShipEntity[1];
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(OrbitGameTests.netherReady(end, LOAD_AT) && OrbitGameTests.netherReady(end, TELEPORT_TO),
				"chunks de l'End pas encore prêts"))
			.thenExecute(() -> {
				ShipEntity ship = oneBlockShip(end, LOAD_AT);
				helper.assertTrue(end.addFreshEntity(ship), "ajout du vaisseau");
				UUID uuid = ship.getUUID();
				CompoundTag saved = TopologyTests.save(helper, ship);
				// Déchargé avec son chunk : la garde l'oublie.
				ship.remove(Entity.RemovalReason.UNLOADED_TO_CHUNK);
				helper.assertTrue(ShipSaves.written(uuid) == null, "état gardé après le déchargement");
				// Rechargé : relu du NBT et ajouté, comme par la lecture de son chunk.
				copy[0] = read(end, saved);
				helper.assertTrue(end.addFreshEntity(copy[0]), "ajout de la copie relue");
				assertPlace(helper, ShipSaves.written(uuid), new ShipSaves.Place(end, loadedAt), "ancre notée au chargement");
				// /tp dans la même dimension.
				copy[0].teleport(new TeleportTransition(end, TELEPORT_TO, Vec3.ZERO, 0.0F, 0.0F, Set.of(), TeleportTransition.DO_NOTHING));
				helper.assertValueEqual(copy[0].chunkPosition(), teleportedTo, "chunk après le /tp");
				helper.assertTrue(ShipSaves.holds(uuid).contains(new ShipSaves.Place(end, loadedAt)), "ancre non retenue après un /tp");
				helper.assertTrue(held(end, loadedAt) >= 1, "pas de ticket de retenue sur l'ancre");
			})
			.thenExecute(() -> {
				copy[0].discard();
				OrbitGameTests.forceNether(end, LOAD_AT, false);
				OrbitGameTests.forceNether(end, TELEPORT_TO, false);
			})
			.thenSucceed();
	}

	/**
	 * Copie relue qui remplace, dans le même niveau, une copie plus ancienne encore chargée (M14,
	 * {@code ShipRegistry#supersedeOlderCopy}) : son ancre est là où elle a été lue, pas à celle de la copie retirée. Sinon, partie de
	 * là, elle laissait son vrai chunk sur disque sans retenue (3.H1).
	 */
	@GameTest(environment = MISC, maxTicks = 2400)
	public void newerCopyInTheSameLevelTakesItsOwnAnchor(GameTestHelper helper) {
		ServerLevel end = OrbitGameTests.end(helper);
		ChunkPos newerChunk = chunkOf(NEWER_COPY_AT);
		OrbitGameTests.forceNether(end, OLDER_COPY_AT, true);
		OrbitGameTests.forceNether(end, NEWER_COPY_AT, true);
		ShipEntity[] copies = new ShipEntity[2];
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(OrbitGameTests.netherReady(end, OLDER_COPY_AT) && OrbitGameTests.netherReady(end, NEWER_COPY_AT),
				"chunks de l'End pas encore prêts"))
			.thenExecute(() -> {
				ShipEntity ship = oneBlockShip(end, OLDER_COPY_AT);
				CompoundTag saved = TopologyTests.save(helper, ship);
				UUID uuid = ship.getUUID();
				// Copie plus ancienne, relue en A : ancre A.
				copies[0] = read(end, saved);
				helper.assertTrue(end.addFreshEntity(copies[0]), "ajout de la copie ancienne");
				assertPlace(helper, ShipSaves.written(uuid), new ShipSaves.Place(end, chunkOf(OLDER_COPY_AT)), "ancre de la copie ancienne");
				// Copie plus récente (époque supérieure), relue en B dans le même niveau : elle remplace l'ancienne.
				CompoundTag newer = saved.copy();
				newer.putLong("transit_epoch", saved.getLongOr("transit_epoch", 0L) + 1L);
				copies[1] = read(end, newer);
				copies[1].setPose(new Vector3d(NEWER_COPY_AT.x, NEWER_COPY_AT.y, NEWER_COPY_AT.z), new Quaterniond());
				helper.assertTrue(end.addFreshEntity(copies[1]), "ajout de la copie récente");
				helper.assertTrue(copies[0].isRemoved(), "mise en place : copie ancienne non remplacée");
				assertPlace(helper, ShipSaves.written(uuid), new ShipSaves.Place(end, newerChunk), "ancre de la copie récente");
			})
			.thenExecute(() -> {
				copies[1].discard();
				OrbitGameTests.forceNether(end, OLDER_COPY_AT, false);
				OrbitGameTests.forceNether(end, NEWER_COPY_AT, false);
			})
			.thenSucceed();
	}

	/**
	 * Vaisseau parti de son ancre A vers B, puis masqué (B passé HIDDEN : plus suivi par son niveau, pas encore déchargé), quand une
	 * écriture immédiate atteint A (autre vaisseau garé en A). Son chunk actuel est inconnu de l'écriture : écrire A sans lui le
	 * perdait (A vide sur disque, B pas encore écrit). Désormais l'écriture est abandonnée ; le vaisseau reste sur disque en A.
	 */
	@GameTest(environment = MISC, maxTicks = 2400)
	public void immediateWriteDoesNotEraseAHiddenShipFromItsAnchor(GameTestHelper helper) {
		ServerLevel end = OrbitGameTests.end(helper);
		ChunkPos anchor = chunkOf(HIDDEN_ANCHOR);
		ChunkPos away = chunkOf(HIDDEN_AT);
		OrbitGameTests.forceNether(end, HIDDEN_ANCHOR, true);
		OrbitGameTests.forceNether(end, HIDDEN_AT, true);
		ShipEntity[] ships = new ShipEntity[2];
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(OrbitGameTests.netherReady(end, HIDDEN_ANCHOR) && OrbitGameTests.netherReady(end, HIDDEN_AT),
				"chunks de l'End pas encore prêts"))
			.thenExecute(() -> {
				ShipEntity ship = oneBlockShip(end, HIDDEN_ANCHOR);
				helper.assertTrue(end.addFreshEntity(ship), "ajout du vaisseau");
				ships[0] = ship;
				UUID uuid = ship.getUUID();
				helper.assertTrue(ShipSaves.writeNow(ship), "écriture immédiate refusée");
				ShipEntity parked = oneBlockShip(end, HIDDEN_ANCHOR.add(0.0, 4.0, 0.0));
				helper.assertTrue(end.addFreshEntity(parked), "ajout du vaisseau garé");
				ships[1] = parked;
				ship.setPose(new Vector3d(HIDDEN_AT.x, HIDDEN_AT.y, HIDDEN_AT.z), new Quaterniond());
				helper.assertTrue(ShipSaves.holds(uuid).contains(new ShipSaves.Place(end, anchor)), "ancre non retenue");
				// B passe HIDDEN (comme un chunk qui quitte le statut FULL) : le vaisseau n'est plus suivi, son déchargement attend le
				// tick suivant des entités.
				var entities = ((ServerLevelEntitiesAccessor) end).spacecraft$entityManager();
				entities.updateChunkStatus(away, Visibility.HIDDEN);
				try {
					helper.assertTrue(!ShipManager.get(end).ships().contains(ship), "mise en place : vaisseau encore suivi");
					boolean wrote = ShipSaves.writeNow(parked);
					// Arrêt brutal ici.
					Set<UUID> atAnchor = onDisk(end, anchor);
					Set<UUID> atAway = onDisk(end, away);
					helper.assertTrue(atAnchor.contains(uuid) || atAway.contains(uuid),
						"vaisseau masqué perdu par l'écriture de son ancre : ni en A (" + atAnchor + ") ni en B (" + atAway + ") sur disque");
					helper.assertTrue(!wrote, "écriture immédiate faite malgré un vaisseau masqué");
				} finally {
					entities.updateChunkStatus(away, Visibility.TICKING);
				}
			})
			.thenExecute(() -> {
				for (ShipEntity ship : ships) {
					if (ship != null && !ship.isRemoved()) {
						ship.discard();
					}
				}
				OrbitGameTests.forceNether(end, HIDDEN_ANCHOR, false);
				OrbitGameTests.forceNether(end, HIDDEN_AT, false);
			})
			.thenSucceed();
	}

	/**
	 * Vaisseau détruit loin de son ancre (retenue) : la copie de l'ancre est effacée du disque en fin de tick, et la retenue rendue.
	 * Avant, la retenue gardait la copie sur disque jusqu'à la sauvegarde suivante, pendant que le butin pouvait être écrit ailleurs
	 * (déchargement, inventaire d'un joueur qui se déconnecte) : un arrêt brutal ramenait le vaisseau entier, en plus de son butin.
	 */
	@GameTest(environment = MISC, maxTicks = 2400)
	public void destroyedShipIsErasedFromItsAnchorAtOnce(GameTestHelper helper) {
		ServerLevel end = OrbitGameTests.end(helper);
		ChunkPos anchor = chunkOf(DESTROY_ANCHOR);
		OrbitGameTests.forceNether(end, DESTROY_ANCHOR, true);
		OrbitGameTests.forceNether(end, DESTROY_AT, true);
		UUID[] uuid = new UUID[1];
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(OrbitGameTests.netherReady(end, DESTROY_ANCHOR) && OrbitGameTests.netherReady(end, DESTROY_AT),
				"chunks de l'End pas encore prêts"))
			.thenExecute(() -> {
				ShipEntity ship = oneBlockShip(end, DESTROY_ANCHOR);
				helper.assertTrue(end.addFreshEntity(ship), "ajout du vaisseau");
				uuid[0] = ship.getUUID();
				helper.assertTrue(ShipSaves.writeNow(ship), "écriture immédiate refusée");
				ship.setPose(new Vector3d(DESTROY_AT.x, DESTROY_AT.y, DESTROY_AT.z), new Quaterniond());
				helper.assertTrue(ShipSaves.holds(uuid[0]).contains(new ShipSaves.Place(end, anchor)), "ancre non retenue");
				helper.assertTrue(onDisk(end, anchor).contains(uuid[0]), "vaisseau absent du disque à l'ancre");
				ship.discard();
			})
			.thenExecuteAfter(2, () -> {
				helper.assertTrue(!onDisk(end, anchor).contains(uuid[0]), "vaisseau détruit encore sur disque à son ancre (il reviendrait entier)");
				helper.assertValueEqual(held(end, anchor), 0, "tickets de retenue gardés après la destruction");
				OrbitGameTests.forceNether(end, DESTROY_ANCHOR, false);
				OrbitGameTests.forceNether(end, DESTROY_AT, false);
			})
			.thenSucceed();
	}

	// --- 3.H2 : assemblage et désassemblage --------------------------------------------------------

	/**
	 * Cas de l'audit : plateau à cheval sur deux chunks (dans l'End, coordonnées fixes : la frontière est connue), l'entité du vaisseau
	 * dans l'un, un cargo garni à chaque bout (l'un est dans l'autre chunk, quel que soit celui du centre de masse). Le terrain modifié
	 * part sur disque en quelques secondes (sauvegarde anticipée de vanilla) ; le vaisseau, avant le lot F, seulement à la sauvegarde
	 * suivante : un arrêt brutal entre les deux perdait les blocs assemblés, ou doublait le cargo désassemblé (dans le terrain écrit, et
	 * encore à bord du vaisseau sur disque). Désormais les deux sont écrits dans le même tick ; le disque est relu (entités et terrain)
	 * juste après chaque opération.
	 */
	@GameTest(environment = ASSEMBLY, maxTicks = 2400)
	public void assemblyAndDisassemblyReachTheDiskTogether(GameTestHelper helper) {
		ServerLevel end = OrbitGameTests.end(helper);
		OrbitGameTests.forceNether(end, ASSEMBLY_AT, true);
		// Frontière de chunks en x = boundary : cargo ouest et armures jusqu'à boundary - 1 d'un côté, le reste et le cargo est de l'autre.
		int boundary = chunkOf(ASSEMBLY_AT).getMaxBlockX() + 1;
		BlockPos center = BlockPos.containing(ASSEMBLY_AT);
		BlockPos west = new BlockPos(boundary - 6, center.getY(), center.getZ());
		BlockPos east = new BlockPos(boundary + 3, center.getY(), center.getZ());
		List<BlockPos> blocks = new ArrayList<>();
		for (int x = west.getX(); x <= east.getX(); x++) {
			blocks.add(new BlockPos(x, center.getY(), center.getZ()));
		}
		ChunkPos westChunk = ChunkPos.containing(west);
		ChunkPos eastChunk = ChunkPos.containing(east);
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(OrbitGameTests.netherReady(end, ASSEMBLY_AT) && readyForSaving(end, west) && readyForSaving(end, east),
				"chunks de l'End pas encore prêts"))
			.thenExecute(() -> {
				for (BlockPos pos : blocks) {
					end.setBlockAndUpdate(pos, (pos.equals(west) || pos.equals(east) ? ModBlocks.SMALL_CARGO_CONTAINER : ModBlocks.LIGHT_ARMOR_BLOCK)
						.defaultBlockState());
				}
				for (BlockPos cargo : List.of(west, east)) {
					helper.assertTrue(end.getBlockEntity(cargo) instanceof CargoContainerBlockEntity, "cargo non posé en " + cargo);
					((CargoContainerBlockEntity) end.getBlockEntity(cargo)).setItem(0, new ItemStack(Items.DIAMOND, 7));
				}
				// Plateau déjà sur disque, comme un terrain bâti de longue date (sauvegarde : lot seul).
				end.getServer().saveAllChunks(true, false, false);
				for (BlockPos cargo : List.of(west, east)) {
					helper.assertTrue(terrainBlockEntities(end, ChunkPos.containing(cargo)).containsKey(cargo),
						"mise en place : cargo absent du terrain sur disque en " + cargo.toShortString());
				}
				ShipOperationResult result = ShipAssembler.assemble(end, blocks.get(1));
				helper.assertTrue(result.success(), "assemblage refusé : " + result.message().getString());
				ShipEntity ship = result.ship();
				UUID uuid = ship.getUUID();
				ChunkPos shipChunk = ship.chunkPosition();
				try {
					helper.assertTrue(!westChunk.equals(eastChunk) && (shipChunk.equals(westChunk) || shipChunk.equals(eastChunk)),
						"mise en place : plateau à cheval sur " + westChunk + " et " + eastChunk + ", vaisseau en " + shipChunk);
					// Arrêt brutal juste après l'assemblage : le vaisseau est sur disque, et le terrain sans ses blocs aussi.
					helper.assertTrue(onDisk(end, shipChunk).contains(uuid), "vaisseau assemblé absent du disque");
					for (BlockPos cargo : List.of(west, east)) {
						helper.assertTrue(!terrainBlockEntities(end, ChunkPos.containing(cargo)).containsKey(cargo),
							"cargo assemblé encore dans le terrain sur disque en " + cargo.toShortString() + " (doublé)");
						helper.assertTrue(!end.getChunkAt(cargo).isUnsaved(), "terrain assemblé non écrit en " + cargo.toShortString());
					}
					assertPlace(helper, ShipSaves.written(uuid), new ShipSaves.Place(end, shipChunk), "ancre du vaisseau assemblé");
					ShipOperationResult back = ShipDisassembler.disassemble(ship);
					helper.assertTrue(back.success(), "désassemblage refusé : " + back.message().getString());
					// Arrêt brutal juste après le désassemblage : les cargos sont dans le terrain écrit, plus à bord d'un vaisseau sur disque.
					helper.assertTrue(!onDisk(end, shipChunk).contains(uuid), "vaisseau désassemblé encore sur disque (doublon de ses blocs)");
					for (BlockPos cargo : List.of(west, east)) {
						CompoundTag onDisk = terrainBlockEntities(end, ChunkPos.containing(cargo)).get(cargo);
						helper.assertTrue(onDisk != null, "cargo désassemblé absent du terrain sur disque en " + cargo.toShortString() + " (perdu)");
						helper.assertTrue(!onDisk.getListOrEmpty("Items").isEmpty(), "contenu du cargo désassemblé absent du disque en " + cargo.toShortString());
						helper.assertTrue(end.getBlockState(cargo).is(ModBlocks.SMALL_CARGO_CONTAINER), "cargo non reposé en " + cargo.toShortString());
					}
					helper.assertTrue(ShipSaves.written(uuid) == null && ShipSaves.holds(uuid).isEmpty(), "état gardé pour un vaisseau désassemblé");
				} finally {
					if (!ship.isRemoved()) {
						ship.discard();
					}
					for (BlockPos cargo : List.of(west, east)) {
						if (end.getBlockEntity(cargo) instanceof CargoContainerBlockEntity container) {
							container.clearContent();
						}
					}
					for (BlockPos pos : blocks) {
						end.setBlockAndUpdate(pos, Blocks.AIR.defaultBlockState());
					}
					OrbitGameTests.forceNether(end, ASSEMBLY_AT, false);
				}
			})
			.thenSucceed();
	}

	// --- 3.M1 : scission ------------------------------------------------------------------------------

	/**
	 * Scission d'une barre de trois blocs (bloc du milieu retiré) : l'ancien vaisseau et le morceau sont épinglés (retenue de
	 * chargement seul qui suit chacun) et groupés jusqu'à la sauvegarde suivante, qui les écrit tous les deux et rend les épingles.
	 */
	@GameTest(environment = SPLIT, maxTicks = 100)
	public void splitPinsBothShipsUntilSaved(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		ShipBlockStorage storage = new ShipBlockStorage();
		for (int x = 0; x < 3; x++) {
			storage.setBlockState(new BlockPos(x, 0, 0), TopologyTests.armor());
		}
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(1, 2, 1));
		helper.startSequence()
			.thenExecuteAfter(1, () -> {
				TopologyTests.removeAndSplit(ship, new BlockPos(1, 0, 0));
				ShipEntity piece = TopologyTests.onlyChild(helper, ship);
				assertPlace(helper, ShipSaves.pin(ship.getUUID()), new ShipSaves.Place(level, ship.chunkPosition()), "épingle de l'ancien vaisseau");
				assertPlace(helper, ShipSaves.pin(piece.getUUID()), new ShipSaves.Place(level, piece.chunkPosition()), "épingle du morceau");
				helper.assertTrue(ShipSaves.partners(ship.getUUID()).contains(piece.getUUID()), "ancien vaisseau et morceau non groupés");
				helper.assertTrue(held(level, ship.chunkPosition()) >= 1 && held(level, piece.chunkPosition()) >= 1, "chunks non retenus");
				// Sauvegarde : les deux sont écrits ensemble, les épingles rendues.
				level.getServer().saveAllChunks(true, false, false);
				helper.assertTrue(ShipSaves.pin(ship.getUUID()) == null && ShipSaves.pin(piece.getUUID()) == null, "épingles gardées après la sauvegarde");
				helper.assertTrue(ShipSaves.partners(ship.getUUID()).isEmpty(), "groupe gardé après la sauvegarde");
				helper.assertValueEqual(held(level, ship.chunkPosition()), 0, "tickets de l'ancien vaisseau après la sauvegarde");
				helper.assertValueEqual(held(level, piece.chunkPosition()), 0, "tickets du morceau après la sauvegarde");
				helper.assertTrue(onDisk(level, ship.chunkPosition()).contains(ship.getUUID()), "ancien vaisseau absent du disque");
				helper.assertTrue(onDisk(level, piece.chunkPosition()).contains(piece.getUUID()), "morceau absent du disque");
				piece.discard();
				ship.discard();
			})
			.thenSucceed();
	}

	/**
	 * Le morceau d'une scission part loin (20 chunks), puis son chunk perd ses tickets forcés. Avant le lot F, il se déchargeait (écrit
	 * seul) des minutes avant la sauvegarde qui réécrit l'ancien vaisseau : un arrêt brutal entre les deux trouvait sur disque le morceau
	 * <em>et</em> l'ancien vaisseau entier (blocs doublés). Désormais l'épingle garde son chunk chargé : il n'est pas écrit seul.
	 */
	@GameTest(environment = MISC, maxTicks = 2400)
	public void pinnedPieceIsNotWrittenAloneByItsUnload(GameTestHelper helper) {
		ServerLevel end = OrbitGameTests.end(helper);
		ChunkPos oldChunk = chunkOf(SPLIT_OLD);
		ChunkPos pieceChunk = chunkOf(SPLIT_PIECE);
		OrbitGameTests.forceNether(end, SPLIT_OLD, true);
		OrbitGameTests.forceNether(end, SPLIT_PIECE, true);
		ShipEntity[] ships = new ShipEntity[2];
		long[] unforcedAt = new long[1];
		int[] savesBefore = new int[1];
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(OrbitGameTests.netherReady(end, SPLIT_OLD) && OrbitGameTests.netherReady(end, SPLIT_PIECE),
				"chunks de l'End pas encore prêts"))
			.thenExecute(() -> {
				ShipBlockStorage storage = new ShipBlockStorage();
				for (int x = 0; x < 3; x++) {
					storage.setBlockState(new BlockPos(x, 0, 0), TopologyTests.armor());
				}
				ShipEntity ship = ShipEntity.create(end, storage, BlockPos.containing(SPLIT_OLD));
				helper.assertTrue(end.addFreshEntity(ship), "ajout du vaisseau");
				helper.assertTrue(ShipSaves.writeNow(ship), "écriture immédiate refusée");
				TopologyTests.removeAndSplit(ship, new BlockPos(1, 0, 0));
				List<ShipEntity> pieces = children(end, ship);
				helper.assertValueEqual(pieces.size(), 1, "morceaux détachés");
				ShipEntity piece = pieces.getFirst();
				ships[0] = ship;
				ships[1] = piece;
				piece.setPose(new Vector3d(SPLIT_PIECE.x, SPLIT_PIECE.y, SPLIT_PIECE.z), new Quaterniond());
				helper.assertValueEqual(piece.chunkPosition(), pieceChunk, "chunk du morceau");
				assertPlace(helper, ShipSaves.pin(piece.getUUID()), new ShipSaves.Place(end, pieceChunk), "épingle du morceau après son départ");
				OrbitGameTests.forceNether(end, SPLIT_PIECE, false);
				unforcedAt[0] = helper.getTick();
				savesBefore[0] = SAVES.get();
			})
			.thenWaitUntil(() -> helper.assertTrue(!end.areEntitiesLoaded(pieceChunk.pack()) || helper.getTick() - unforcedAt[0] >= PIECE_UNLOAD_WAIT,
				"chunk du morceau encore chargé"))
			.thenExecute(() -> {
				if (SAVES.get() == savesBefore[0]) {
					// (Une sauvegarde automatique pendant l'attente a écrit les deux ensemble : rien à juger.)
					helper.assertTrue(!onDisk(end, pieceChunk).contains(ships[1].getUUID()),
						"morceau écrit seul par son déchargement (l'ancien vaisseau entier est encore sur disque : blocs doublés)");
					helper.assertTrue(onDisk(end, oldChunk).contains(ships[0].getUUID()), "ancien vaisseau absent du disque");
					helper.assertTrue(end.areEntitiesLoaded(pieceChunk.pack()), "chunk du morceau déchargé malgré l'épingle");
				}
				ships[1].discard();
				ships[0].discard();
				OrbitGameTests.forceNether(end, SPLIT_OLD, false);
			})
			.thenSucceed();
	}

	/**
	 * Écriture immédiate à côté d'une scission en attente : barre à cheval sur deux chunks (dans l'End, coordonnées fixes) scindée en
	 * deux, une moitié dans chaque chunk, puis un assemblage dans le chunk de l'ancien vaisseau, qui écrit ce chunk tout de suite. Sans
	 * précaution, l'ancien vaisseau y était écrit sans l'autre moitié : un arrêt brutal la perdait. Désormais l'écriture prend tout le
	 * groupe : sur disque, les deux moitiés sont là, et leurs épingles sont rendues.
	 */
	@GameTest(environment = MISC, maxTicks = 2400)
	public void immediateWriteNextToAPinnedSplitWritesBothHalves(GameTestHelper helper) {
		ServerLevel end = OrbitGameTests.end(helper);
		OrbitGameTests.forceNether(end, PINNED_AT, true);
		int boundary = chunkOf(PINNED_AT).getMaxBlockX() + 1;
		ShipEntity[] ships = new ShipEntity[3];
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(OrbitGameTests.netherReady(end, PINNED_AT), "chunks de l'End pas encore prêts"))
			.thenExecute(() -> {
				ShipBlockStorage storage = new ShipBlockStorage();
				for (int x = 0; x < 10; x++) {
					storage.setBlockState(new BlockPos(x, 0, 0), TopologyTests.armor());
				}
				// Blocs locaux 0 à 7 avant la frontière (7 retiré), 8 et 9 après : le centre de masse, donc l'ancre de l'écriture qui suit,
				// est du côté de l'ancien vaisseau ; seul le groupe d'épingles relie le morceau à l'écriture de ce chunk.
				BlockPos at = BlockPos.containing(PINNED_AT);
				ShipEntity ship = ShipEntity.create(end, storage, new BlockPos(boundary - 8, at.getY(), at.getZ()));
				helper.assertTrue(end.addFreshEntity(ship), "ajout du vaisseau");
				ships[0] = ship;
				helper.assertTrue(ShipSaves.writeNow(ship), "écriture immédiate refusée");
				TopologyTests.removeAndSplit(ship, new BlockPos(7, 0, 0));
				List<ShipEntity> pieces = children(end, ship);
				helper.assertValueEqual(pieces.size(), 1, "morceaux détachés");
				ShipEntity piece = pieces.getFirst();
				ships[1] = piece;
				ChunkPos shipChunk = ship.chunkPosition();
				ChunkPos pieceChunk = piece.chunkPosition();
				helper.assertTrue(!shipChunk.equals(pieceChunk), "mise en place : les deux moitiés dans le même chunk " + shipChunk);
				helper.assertTrue(ShipSaves.partners(ship.getUUID()).contains(piece.getUUID()), "moitiés non groupées");
				helper.assertTrue(ShipSaves.holds(ship.getUUID()).isEmpty(),
					"mise en place : ancien vaisseau retenu ailleurs " + ShipSaves.holds(ship.getUUID()));
				// Assemblage de deux blocs dans le chunk de l'ancien vaisseau, au-dessus.
				BlockPos first = new BlockPos(shipChunk.getMinBlockX() + 4, at.getY() + 4, at.getZ());
				end.setBlockAndUpdate(first, ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
				end.setBlockAndUpdate(first.east(), ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
				ShipOperationResult result = ShipAssembler.assemble(end, first);
				helper.assertTrue(result.success(), "assemblage refusé : " + result.message().getString());
				ShipEntity built = result.ship();
				ships[2] = built;
				helper.assertValueEqual(built.chunkPosition(), shipChunk, "mise en place : chunk du vaisseau assemblé");
				// Arrêt brutal ici.
				Set<UUID> atShip = onDisk(end, shipChunk);
				helper.assertTrue(atShip.contains(built.getUUID()) && atShip.contains(ship.getUUID()), "chunk de l'assemblage non écrit : " + atShip);
				helper.assertTrue(onDisk(end, pieceChunk).contains(piece.getUUID()),
					"moitié de scission écrite seule : l'autre est absente du disque (perdue par un arrêt brutal)");
				helper.assertTrue(ShipSaves.pin(ship.getUUID()) == null && ShipSaves.pin(piece.getUUID()) == null, "épingles gardées après l'écriture");
				helper.assertTrue(ShipSaves.partners(ship.getUUID()).isEmpty(), "groupe gardé après l'écriture");
			})
			.thenExecute(() -> {
				for (ShipEntity ship : ships) {
					if (ship != null && !ship.isRemoved()) {
						ship.discard();
					}
				}
				OrbitGameTests.forceNether(end, PINNED_AT, false);
			})
			.thenSucceed();
	}

	/** Morceaux détachés de {@code ship} dans {@code level} (relocalisations de scission notées au registre). */
	private static List<ShipEntity> children(ServerLevel level, ShipEntity ship) {
		return ShipRegistry.get(level.getServer()).relocationsFrom(ship.getUUID()).stream()
			.map(relocation -> level.getEntity(relocation.to()))
			.filter(entity -> entity instanceof ShipEntity)
			.map(entity -> (ShipEntity) entity)
			.toList();
	}
}
