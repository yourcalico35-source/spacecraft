package com.spacecraft.test;

import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.content.blockentity.life.MedicalRoomBlockEntity;
import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.registry.ModAttachments;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.ModEntities;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipRegistry;
import com.spacecraft.ship.assembly.ShipAssembler;
import com.spacecraft.ship.assembly.ShipOperationResult;
import com.spacecraft.ship.attach.AttachFrames;
import com.spacecraft.ship.attach.AttachSettings;
import com.spacecraft.ship.attach.ServerShipAttachments;
import com.spacecraft.ship.attach.ShipAnchor;
import com.spacecraft.ship.attach.ShipAttachable;
import com.spacecraft.ship.attach.ShipAttachment;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.space.orbit.ShipTransfer;
import com.spacecraft.survival.respawn.RespawnLink;
import com.spacecraft.survival.respawn.RespawnService;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import net.fabricmc.fabric.api.entity.event.v1.ServerPlayerEvents;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.animal.pig.Pig;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * Restaurations à bord contrôlées (audit de sécurité du 2026-12-05, 1.H2, cinquième passage, B2) : aucune ne téléporte le joueur
 * vers sa place avant un verdict sûr. Reconnexion quand le vaisseau a changé de dimension, transition orbitale d'un vaisseau qu'un
 * joueur attend, réapparition à une station de soin dont la case d'arrivée touche le mur d'une base (vaisseau chargé ou déchargé),
 * et station honnête sur la coque extérieure.
 */
public class RestoreSecurityGameTests {
	private static final String NO_GRAVITY = TopologyTests.NO_GRAVITY;
	private static final String WIDE = TopologyTests.WIDE;
	/** Pieds locaux au centre du pont 5 × 5 (dessus du plancher, en y = 1). */
	private static final Vec3 CENTER = new Vec3(2.5, 1.0, 2.5);

	/** Pont 5 × 5 d'armure légère (local y = 0), le bloc local p en {@code relativeOrigin + p}. */
	private static ShipEntity deck(GameTestHelper helper, BlockPos relativeOrigin) {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, BlockPos.ZERO, new BlockPos(4, 0, 4), TopologyTests.armor());
		return TopologyTests.spawn(helper, storage, relativeOrigin);
	}

	/** Bloc de pierre du Nether qui contient le point local {@code local} du vaisseau arrivé (déplacé de {@code shift}). */
	private static BlockPos stoneAt(ServerLevel nether, ShipEntity ship, Vec3 shift, Vec3 local) {
		BlockPos stone = BlockPos.containing(ship.getTransform().toWorld(local).add(shift));
		nether.setBlockAndUpdate(stone, Blocks.STONE.defaultBlockState());
		return stone;
	}

	private static void removeEverywhere(ServerPlayer... players) {
		for (ServerPlayer player : players) {
			ServerPlayer current = player.level().getServer().getPlayerList().getPlayer(player.getUUID());
			if (current != null) {
				current.level().getServer().getPlayerList().remove(current);
			}
		}
	}

	private static void assertOutOf(GameTestHelper helper, ServerPlayer player, List<BlockPos> stones, String who) {
		for (BlockPos stone : stones) {
			helper.assertTrue(!player.getBoundingBox().deflate(1.0e-3).intersects(new AABB(stone)), who + " dans un bloc de pierre");
		}
	}

	/**
	 * Joueur au point d'apparition du monde : dimension de réapparition, à l'intérieur du rayon de réapparition vanilla
	 * ({@code PlayerSpawnFinder} tire une colonne au hasard dans ce rayon).
	 */
	private static void assertAtWorldSpawn(GameTestHelper helper, ServerPlayer player) {
		ServerLevel level = player.level().getServer().findRespawnDimension();
		BlockPos spawn = level.getRespawnData().pos();
		int radius = Math.max(1, level.getGameRules().get(GameRules.RESPAWN_RADIUS)) + 1;
		helper.assertTrue(player.level() == level && Math.abs(player.getX() - spawn.getX() - 0.5) <= radius
			&& Math.abs(player.getZ() - spawn.getZ() - 0.5) <= radius, "pas au point d'apparition du monde " + spawn + " : " + player.position());
	}

	// --- Reconnexion et transition (B2, chemins 1 et 2) ---------------------------------------------------------------------

	/**
	 * Reconnexion quand le vaisseau est passé dans le Nether (B2, chemin 1) : le joueur qui se tenait dans la marge du bord du pont,
	 * maintenant contre un mur de pierre du Nether, n'est pas téléporté avant le verdict ; refusé, il reste à sa position de
	 * déconnexion, dans l'Overworld. Le joueur du centre du pont attend lui aussi dans l'Overworld, puis il est rendu à bord, dans le
	 * Nether.
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, maxTicks = 400)
	public void reconnectAcrossDimensionsWaitsForTheVerdict(GameTestHelper helper) {
		ServerLevel nether = OrbitGameTests.nether(helper);
		ShipEntity ship = deck(helper, new BlockPos(1, 1, 1));
		Vec3 destination = new Vec3(ship.getX(), 200.0, ship.getZ());
		OrbitGameTests.forceNether(nether, destination, true);
		ServerPlayer margin = ShipAttachGameTests.survivalPlayer(helper);
		ServerPlayer honest = ShipAttachGameTests.survivalPlayer(helper);
		Vec3 marginHome = margin.position();
		Vec3 honestHome = honest.position();
		List<BlockPos> stones = new ArrayList<>();
		ShipEntity[] moved = {null};
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(OrbitGameTests.netherReady(nether, destination), "chunks du Nether pas encore générés"))
			.thenExecute(() -> {
				moved[0] = ShipTransfer.transfer(ship, nether, destination, null);
				helper.assertTrue(moved[0] != null, "transfert refusé");
				ShipRegistry.Entry entry = ShipRegistry.get(nether.getServer()).get(moved[0].getUUID());
				helper.assertTrue(entry != null && entry.dimension() == nether.dimension(), "registre : " + entry);
				// Mur de pierre du Nether contre le bord du pont (z local de 5 à 6), deux blocs de haut.
				for (int x = 0; x < 5; x++) {
					for (double y : new double[] {1.5, 2.5}) {
						stones.add(stoneAt(nether, moved[0], Vec3.ZERO, new Vec3(x + 0.5, y, 5.5)));
					}
				}
				// Pieds dans la marge du bord du pont : la boîte dépasse du pont (z de 4,9 à 5,5), jusque dans le mur.
				margin.setAttached(ModAttachments.SHIP_ANCHOR, new ShipAnchor(moved[0].getUUID(), new Vec3(2.5, 1.0, 5.2), 0.0F, 0.0F));
				honest.setAttached(ModAttachments.SHIP_ANCHOR, new ShipAnchor(moved[0].getUUID(), CENTER, 0.0F, 0.0F));
				ServerPlayerEvents.JOIN.invoker().onJoin(margin);
				ServerPlayerEvents.JOIN.invoker().onJoin(honest);
				for (ServerPlayer player : List.of(margin, honest)) {
					helper.assertTrue(player.level() == helper.getLevel(), player.getScoreboardName() + " téléporté avant le verdict");
					helper.assertTrue(ServerShipAttachments.isRestorePending(player), "restauration en attente");
				}
				helper.assertValueEqual(margin.position(), marginHome, "joueur de la marge déplacé avant le verdict");
				helper.assertValueEqual(honest.position(), honestHome, "joueur du centre déplacé avant le verdict");
			})
			.thenWaitUntil(() -> helper.assertTrue(!ServerShipAttachments.isRestorePending(margin)
				&& !ServerShipAttachments.isRestorePending(nether.getServer().getPlayerList().getPlayer(honest.getUUID())), "verdicts en attente"))
			.thenExecute(() -> {
				helper.assertTrue(margin.level() == helper.getLevel(), "joueur de la marge passé dans le Nether");
				helper.assertTrue(!ShipAttachable.isAttached(margin), "joueur de la marge attaché");
				helper.assertValueEqual(margin.position(), marginHome, "joueur de la marge déplacé");
				helper.assertValueEqual(ServerShipAttachments.session(margin).unsafeRestores, 1, "place de la marge refusée");
				ServerPlayer arrived = nether.getServer().getPlayerList().getPlayer(honest.getUUID());
				helper.assertTrue(arrived != null && arrived.level() == nether, "joueur du centre resté dans l'Overworld");
				ShipAttachment attachment = ShipAttachable.of(arrived);
				helper.assertTrue(attachment != null && attachment.shipId == moved[0].getId() && attachment.feet.distanceTo(CENTER) < 1.0e-9,
					"joueur du centre rendu à bord : " + attachment);
				assertOutOf(helper, arrived, stones, "joueur du centre");
			})
			.thenExecute(() -> {
				for (BlockPos stone : stones) {
					nether.setBlockAndUpdate(stone, Blocks.AIR.defaultBlockState());
				}
				removeEverywhere(margin, honest);
				moved[0].discard();
				OrbitGameTests.forceNether(nether, destination, false);
			})
			.thenSucceed();
	}

	/**
	 * Transition orbitale d'un vaisseau que deux joueurs attendent (B2, chemin 2) : ni l'un ni l'autre n'est téléporté avec le
	 * vaisseau ; l'attente continue à distance. Place libre à l'arrivée : rendu à bord, dans le Nether. Tête dans une pierre du
	 * Nether à l'arrivée : refusé, il reste où il était, dans l'Overworld.
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, maxTicks = 400)
	public void transitOfAnAwaitedShipWaitsForTheVerdict(GameTestHelper helper) {
		ServerLevel nether = OrbitGameTests.nether(helper);
		ShipEntity ship = deck(helper, new BlockPos(1, 1, 1));
		Vec3 destination = new Vec3(ship.getX(), 200.0, ship.getZ());
		OrbitGameTests.forceNether(nether, destination, true);
		ServerPlayer blocked = ShipAttachGameTests.survivalPlayer(helper);
		ServerPlayer honest = ShipAttachGameTests.survivalPlayer(helper);
		Vec3 blockedHome = blocked.position();
		Vec3 honestHome = honest.position();
		Vec3 blockedFeet = new Vec3(3.5, 1.0, 3.5);
		List<BlockPos> stones = new ArrayList<>();
		ShipEntity[] moved = {null};
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(OrbitGameTests.netherReady(nether, destination), "chunks du Nether pas encore générés"))
			.thenExecute(() -> {
				stones.add(stoneAt(nether, ship, destination.subtract(ship.position()), new Vec3(3.5, 2.0, 3.5)));
				blocked.setAttached(ModAttachments.SHIP_ANCHOR, new ShipAnchor(ship.getUUID(), blockedFeet, 0.0F, 0.0F));
				honest.setAttached(ModAttachments.SHIP_ANCHOR, new ShipAnchor(ship.getUUID(), CENTER, 0.0F, 0.0F));
				ServerShipAttachments.beginRestore(blocked, 200);
				ServerShipAttachments.beginRestore(honest, 200);
				// Le passage a lieu avant la fin du tick : les deux attendent encore le vaisseau.
				moved[0] = ShipTransfer.transfer(ship, nether, destination, null);
				helper.assertTrue(moved[0] != null, "transfert refusé");
				for (ServerPlayer player : List.of(blocked, honest)) {
					helper.assertTrue(player.level() == helper.getLevel(), player.getScoreboardName() + " téléporté avec le vaisseau");
					helper.assertTrue(ServerShipAttachments.isRestorePending(player), "attente interrompue par le passage");
				}
				helper.assertValueEqual(blocked.position(), blockedHome, "joueur bloqué déplacé avant le verdict");
				helper.assertValueEqual(honest.position(), honestHome, "joueur libre déplacé avant le verdict");
			})
			.thenWaitUntil(() -> helper.assertTrue(!ServerShipAttachments.isRestorePending(blocked)
				&& !ServerShipAttachments.isRestorePending(nether.getServer().getPlayerList().getPlayer(honest.getUUID())), "verdicts en attente"))
			.thenExecute(() -> {
				helper.assertTrue(blocked.level() == helper.getLevel() && !ShipAttachable.isAttached(blocked), "joueur bloqué rendu à bord");
				helper.assertValueEqual(blocked.position(), blockedHome, "joueur bloqué déplacé");
				helper.assertValueEqual(ServerShipAttachments.session(blocked).unsafeRestores, 1, "place bloquée refusée");
				ServerPlayer arrived = nether.getServer().getPlayerList().getPlayer(honest.getUUID());
				helper.assertTrue(arrived != null && arrived.level() == nether, "joueur libre resté dans l'Overworld");
				ShipAttachment attachment = ShipAttachable.of(arrived);
				helper.assertTrue(attachment != null && attachment.shipId == moved[0].getId() && attachment.feet.distanceTo(CENTER) < 1.0e-9,
					"joueur libre rendu à bord : " + attachment);
			})
			.thenExecute(() -> {
				for (BlockPos stone : stones) {
					nether.setBlockAndUpdate(stone, Blocks.AIR.defaultBlockState());
				}
				removeEverywhere(blocked, honest);
				moved[0].discard();
				OrbitGameTests.forceNether(nether, destination, false);
			})
			.thenSucceed();
	}

	// --- Réapparition (B2, chemin 3) -----------------------------------------------------------------------------------------

	/** Station de soin à bord : son vaisseau, sa position locale, et le lien d'un joueur posé à sa mort. */
	private record Station(ShipEntity ship, BlockPos local, ServerPlayer owner) {
	}

	/**
	 * Plancher d'armure 3 × 3 (y = 1), salle médicale au bord nord du plancher (2, 2, 1) face au nord, batterie à l'est : la case
	 * d'arrivée (2, 2, 0) est hors de la coque, sans plancher dessous. Assemblée, liée par un joueur, configuration posée à sa mort.
	 */
	private static Station outerHullStation(GameTestHelper helper) {
		for (int x = 1; x <= 3; x++) {
			for (int z = 1; z <= 3; z++) {
				helper.setBlock(new BlockPos(x, 1, z), ModBlocks.LIGHT_ARMOR_BLOCK);
			}
		}
		BlockPos room = new BlockPos(2, 2, 1);
		helper.setBlock(room, ModBlocks.MEDICAL_ROOM.defaultBlockState().setValue(SEBlock.FACING, Direction.NORTH));
		helper.setBlock(room.east(), ModBlocks.BATTERY);
		helper.getBlockEntity(room.east(), BatteryBlockEntity.class).setStored(BlockDefinitions.BATTERY.capacityMWh());
		ShipOperationResult result = ShipAssembler.assemble(helper.getLevel(), helper.absolutePos(new BlockPos(1, 1, 1)));
		helper.assertTrue(result.success(), "assemblage refusé : " + result.message().getString());
		ShipEntity ship = result.ship();
		BlockPos local = GasGameTests.local(helper, ship, room);
		ServerPlayer owner = ShipAttachGameTests.survivalPlayer(helper);
		return new Station(ship, local, owner);
	}

	/** Lien pris et configuration posée à la mort ; le joueur réapparu reçoit le lien et la configuration (comme vanilla). */
	private static ServerPlayer respawned(GameTestHelper helper, Station station) {
		RespawnService.link(station.owner(), (MedicalRoomBlockEntity) station.ship().blockEntityHost().get(station.local()));
		RespawnLink link = station.owner().getAttached(ModAttachments.RESPAWN_LINK);
		helper.assertTrue(link != null && link.arrival().equals(station.local().north()), "lien vers la case devant la station : " + link);
		RespawnService.prepareRespawn(station.owner());
		ServerPlayer respawned = ShipAttachGameTests.survivalPlayer(helper);
		respawned.setAttached(ModAttachments.RESPAWN_LINK, link);
		respawned.setRespawnPosition(station.owner().getRespawnConfig(), false);
		return respawned;
	}

	/** Pierre du monde (cases relatives de la zone de test) ; positions absolues rendues. */
	private static List<BlockPos> stones(GameTestHelper helper, BlockPos... relative) {
		List<BlockPos> stones = new ArrayList<>();
		for (BlockPos pos : relative) {
			helper.setBlock(pos, Blocks.STONE);
			stones.add(helper.absolutePos(pos));
		}
		return stones;
	}

	/** Toutes les cases autour de la station bloquées : mur devant (2 blocs), pierre à l'ouest, au sud et au-dessus. */
	private static List<BlockPos> blockEverything(GameTestHelper helper) {
		return stones(helper, new BlockPos(2, 2, 0), new BlockPos(2, 3, 0), new BlockPos(1, 2, 1), new BlockPos(2, 2, 2), new BlockPos(2, 3, 1));
	}

	/**
	 * Station honnête sur la coque extérieure (B2, chemin 3) : case d'arrivée hors de la coque, sans plancher dessous, rien du monde
	 * devant : le joueur réapparu y est attaché, regard vers la station.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 40)
	public void outerHullStationRespawnsAboard(GameTestHelper helper) {
		Station station = outerHullStation(helper);
		ServerPlayer[] respawned = {null};
		helper.runAfterDelay(3, () -> {
			try {
				respawned[0] = respawned(helper, station);
				RespawnService.afterRespawn(respawned[0]);
				ShipAttachment attachment = ShipAttachable.of(respawned[0]);
				BlockPos arrival = station.local().north();
				Vec3 feet = new Vec3(arrival.getX() + 0.5, arrival.getY(), arrival.getZ() + 0.5);
				helper.assertTrue(attachment != null && attachment.shipId == station.ship().getId(), "joueur réapparu attaché au vaisseau");
				helper.assertTrue(attachment.feet.distanceTo(feet) < 1.0e-6, "pieds locaux : " + attachment.feet + " au lieu de " + feet);
			} finally {
				removeEverywhere(station.owner());
				if (respawned[0] != null) {
					removeEverywhere(respawned[0]);
				}
				station.ship().discard();
			}
			helper.succeed();
		});
	}

	/**
	 * Vaisseau chargé garé la face de sa station contre un mur d'un bloc (B2, chemin 3) : la case d'arrivée est dans le mur ; une
	 * autre case voisine de la station, dans le vaisseau, est libre : le joueur y réapparaît, attaché, regard vers la station.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 40)
	public void stationAgainstAWallRespawnsInAnotherCellAboard(GameTestHelper helper) {
		Station station = outerHullStation(helper);
		ServerPlayer[] respawned = {null};
		helper.runAfterDelay(3, () -> {
			try {
				respawned[0] = respawned(helper, station);
				List<BlockPos> wall = stones(helper, new BlockPos(2, 2, 0), new BlockPos(2, 3, 0), new BlockPos(2, 3, 1));
				RespawnService.afterRespawn(respawned[0]);
				ShipAttachment attachment = ShipAttachable.of(respawned[0]);
				helper.assertTrue(attachment != null && attachment.shipId == station.ship().getId(), "joueur réapparu attaché au vaisseau");
				BlockPos cell = attachment == null ? null : BlockPos.containing(attachment.feet.add(0.0, 0.5, 0.0));
				helper.assertTrue(cell != null && !cell.equals(station.local().north()) && cell.distManhattan(station.local()) == 1,
					"case voisine de la station attendue : " + cell);
				assertOutOf(helper, respawned[0], wall, "joueur réapparu");
				Vec3 toStation = Vec3.atBottomCenterOf(station.local()).subtract(attachment.feet).normalize();
				Vec3 look = AttachFrames.viewVector(attachment.yaw, 0.0F);
				helper.assertTrue(look.dot(toStation) > 0.99, String.format(Locale.ROOT, "regard %s, station vers %s", look, toStation));
			} finally {
				removeEverywhere(station.owner());
				if (respawned[0] != null) {
					removeEverywhere(respawned[0]);
				}
				station.ship().discard();
			}
			helper.succeed();
		});
	}

	/**
	 * Vaisseau chargé, toutes les cases autour de la station bloquées par le monde (B2, chemin 3) : ni téléportation dans le mur, ni
	 * attache ; le joueur réapparaît au point d'apparition du monde ; le lien reste (le vaisseau peut repartir).
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 40)
	public void blockedStationOfALoadedShipRespawnsAtTheWorldSpawn(GameTestHelper helper) {
		Station station = outerHullStation(helper);
		ServerPlayer[] respawned = {null};
		helper.runAfterDelay(3, () -> {
			try {
				respawned[0] = respawned(helper, station);
				List<BlockPos> wall = blockEverything(helper);
				RespawnService.afterRespawn(respawned[0]);
				helper.assertTrue(!ShipAttachable.isAttached(respawned[0]), "attaché à bord malgré le mur");
				helper.assertTrue(!ServerShipAttachments.isRestorePending(respawned[0]), "restauration en attente");
				assertAtWorldSpawn(helper, respawned[0]);
				assertOutOf(helper, respawned[0], wall, "joueur réapparu");
				helper.assertTrue(respawned[0].hasAttached(ModAttachments.RESPAWN_LINK), "lien rompu");
			} finally {
				removeEverywhere(station.owner());
				if (respawned[0] != null) {
					removeEverywhere(respawned[0]);
				}
				station.ship().discard();
			}
			helper.succeed();
		});
	}

	/**
	 * Vaisseau déchargé, toutes les cases autour de la station bloquées par le monde (B2, chemin 3) : le joueur attend au point
	 * d'apparition du monde, jamais à la case d'arrivée ; le vaisseau revenu, la place est refusée : il y reste, sans attache.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 60)
	public void blockedStationOfAnUnloadedShipNeverPlacesThePlayerInTheWall(GameTestHelper helper) {
		unloadedStation(helper, true);
	}

	/**
	 * Vaisseau déchargé, station honnête sur la coque extérieure (B2, chemin 3) : le joueur attend au point d'apparition du monde ;
	 * le vaisseau revenu, il est téléporté à la case d'arrivée et attaché.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 60)
	public void stationOfAnUnloadedShipRespawnsAboardAfterTheVerdict(GameTestHelper helper) {
		unloadedStation(helper, false);
	}

	private static void unloadedStation(GameTestHelper helper, boolean blocked) {
		Station station = outerHullStation(helper);
		ServerLevel level = helper.getLevel();
		ServerPlayer[] respawned = {null};
		ShipEntity[] reloaded = {null};
		List<BlockPos> wall = new ArrayList<>();
		Vec3[] spawn = {null};
		helper.startSequence()
			.thenExecuteAfter(3, () -> {
				respawned[0] = respawned(helper, station);
				if (blocked) {
					wall.addAll(blockEverything(helper));
				}
				// « Déchargement » : copie sauvegardée, vaisseau retiré avec son chunk (le registre garde sa pose).
				reloaded[0] = new ShipEntity(ModEntities.SHIP, level);
				reloaded[0].restoreFrom(station.ship());
				station.ship().remove(Entity.RemovalReason.UNLOADED_TO_CHUNK);
				RespawnService.afterRespawn(respawned[0]);
				helper.assertTrue(ServerShipAttachments.isRestorePending(respawned[0]), "restauration à distance attendue");
				assertAtWorldSpawn(helper, respawned[0]);
				spawn[0] = respawned[0].position();
			})
			.thenExecuteAfter(2, () -> {
				helper.assertTrue(ServerShipAttachments.isRestorePending(respawned[0]), "attente finie sans vaisseau");
				helper.assertTrue(respawned[0].position().distanceTo(spawn[0]) < 1.0e-6, "joueur déplacé sans vaisseau");
				// Protégé des dégâts pendant l'attente (M5).
				assertHurt(helper, respawned[0], false, "pendant l'attente");
				helper.assertTrue(level.addFreshEntity(reloaded[0]), "retour du vaisseau");
			})
			.thenWaitUntil(() -> helper.assertTrue(!ServerShipAttachments.isRestorePending(respawned[0]), "verdict en attente"))
			.thenExecute(() -> {
				if (blocked) {
					helper.assertTrue(!ShipAttachable.isAttached(respawned[0]), "attaché à bord malgré le mur");
					helper.assertTrue(respawned[0].position().distanceTo(spawn[0]) < 1.0e-6, "joueur parti du point d'apparition");
					helper.assertValueEqual(ServerShipAttachments.session(respawned[0]).unsafeRestores, 1, "place refusée");
					assertOutOf(helper, respawned[0], wall, "joueur réapparu");
				} else {
					ShipAttachment attachment = ShipAttachable.of(respawned[0]);
					BlockPos arrival = station.local().north();
					Vec3 feet = new Vec3(arrival.getX() + 0.5, arrival.getY(), arrival.getZ() + 0.5);
					helper.assertTrue(attachment != null && attachment.shipId == reloaded[0].getId(), "joueur pas rendu à bord : " + attachment);
					helper.assertTrue(attachment.feet.distanceTo(feet) < 1.0e-6, "pieds locaux : " + attachment.feet + " au lieu de " + feet);
				}
				// L'attente finie, plus de protection.
				assertHurt(helper, respawned[0], true, "après l'attente");
			})
			.thenExecute(() -> {
				removeEverywhere(station.owner(), respawned[0]);
				reloaded[0].discard();
			})
			.thenSucceed();
	}

	/** Coup de 2 points sans source (le joueur est en survie, client chargé) : encaissé ou non, selon {@code expected}. */
	private static void assertHurt(GameTestHelper helper, ServerPlayer player, boolean expected, String when) {
		float health = player.getHealth();
		player.invulnerableTime = 0;
		boolean hurt = player.hurtServer((ServerLevel) player.level(), player.damageSources().generic(), 2.0F);
		helper.assertTrue(hurt == expected && (player.getHealth() < health) == expected, String.format(Locale.ROOT,
			"dégâts %s : encaissés %s, santé %.1f → %.1f", when, hurt, health, player.getHealth()));
	}

	// --- Contre-revue du cinquième passage ----------------------------------------------------------------------------------

	/**
	 * Joueur tué pendant une restauration à distance (contre-revue, I1) : pont passé dans le Nether, place du joueur sur le plancher
	 * d'une base, au-dessus du pont (dalle de pierre du Nether entre les deux). La restauration s'arrête sans que la place soit jugée,
	 * sans téléportation : le joueur reste dans l'Overworld, à sa position de déconnexion.
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, maxTicks = 400)
	public void deadPlayerWaitingRemotelyIsNeverTeleported(GameTestHelper helper) {
		ServerLevel nether = OrbitGameTests.nether(helper);
		ShipEntity ship = deck(helper, new BlockPos(1, 1, 1));
		Vec3 destination = new Vec3(ship.getX(), 200.0, ship.getZ());
		OrbitGameTests.forceNether(nether, destination, true);
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		Vec3 home = player.position();
		List<BlockPos> stones = new ArrayList<>();
		ShipEntity[] moved = {null};
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(OrbitGameTests.netherReady(nether, destination), "chunks du Nether pas encore générés"))
			.thenExecute(() -> {
				moved[0] = ShipTransfer.transfer(ship, nether, destination, null);
				helper.assertTrue(moved[0] != null, "transfert refusé");
				// Dalle de la base, de 1,5 à 2,5 en y local : la place (pieds en y = 3) est sur elle, le pont dessous.
				for (int x = 0; x < 5; x++) {
					for (int z = 0; z < 5; z++) {
						stones.add(stoneAt(nether, moved[0], Vec3.ZERO, new Vec3(x + 0.5, 2.0, z + 0.5)));
					}
				}
				player.setAttached(ModAttachments.SHIP_ANCHOR, new ShipAnchor(moved[0].getUUID(), new Vec3(2.5, 3.0, 2.5), 0.0F, 0.0F));
				ServerPlayerEvents.JOIN.invoker().onJoin(player);
				helper.assertTrue(ServerShipAttachments.isRestorePending(player), "restauration en attente");
				// Tué pendant l'attente.
				player.setHealth(0.0F);
			})
			.thenWaitUntil(() -> helper.assertTrue(!ServerShipAttachments.isRestorePending(player), "restauration encore en attente"))
			.thenExecute(() -> {
				helper.assertTrue(player.level() == helper.getLevel(), "joueur mort passé dans le Nether");
				helper.assertValueEqual(player.position(), home, "joueur mort déplacé");
				helper.assertTrue(!ShipAttachable.isAttached(player), "joueur mort attaché");
				helper.assertValueEqual(ServerShipAttachments.session(player).unsafeRestores, 0, "place jugée pour un joueur mort");
			})
			.thenExecute(() -> {
				for (BlockPos stone : stones) {
					nether.setBlockAndUpdate(stone, Blocks.AIR.defaultBlockState());
				}
				removeEverywhere(player);
				moved[0].discard();
				OrbitGameTests.forceNether(nether, destination, false);
			})
			.thenSucceed();
	}

	/**
	 * Station à la pointe d'une coque glissée dans une meurtrière 1 × 1 d'un mur d'épaisseur 1 (contre-revue, M2) : sa face au ras de
	 * l'intérieur de la base, la case d'arrivée dans la base. La boîte du joueur ne tient pas dans la meurtrière : pas de
	 * réapparition dans la base ; aucune autre case libre autour de la station : point d'apparition du monde.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 40)
	public void stationInAWallSlitDoesNotEnterTheBase(GameTestHelper helper) {
		// Pointe : salle médicale (2, 2, 1) face au nord, batterie derrière elle, sur un plancher 3 × 3 plus au sud.
		for (int x = 1; x <= 3; x++) {
			for (int z = 2; z <= 4; z++) {
				helper.setBlock(new BlockPos(x, 1, z), ModBlocks.LIGHT_ARMOR_BLOCK);
			}
		}
		BlockPos room = new BlockPos(2, 2, 1);
		helper.setBlock(room, ModBlocks.MEDICAL_ROOM.defaultBlockState().setValue(SEBlock.FACING, Direction.NORTH));
		helper.setBlock(room.south(), ModBlocks.BATTERY);
		helper.getBlockEntity(room.south(), BatteryBlockEntity.class).setStored(BlockDefinitions.BATTERY.capacityMWh());
		ShipOperationResult result = ShipAssembler.assemble(helper.getLevel(), helper.absolutePos(new BlockPos(1, 1, 2)));
		helper.assertTrue(result.success(), "assemblage refusé : " + result.message().getString());
		Station station = new Station(result.ship(), GasGameTests.local(helper, result.ship(), room), ShipAttachGameTests.survivalPlayer(helper));
		ServerPlayer[] respawned = {null};
		helper.runAfterDelay(3, () -> {
			try {
				respawned[0] = respawned(helper, station);
				// Mur de la base en z = 1, de x = 0 à 4 et de y = 1 à 4, percé de la seule case de la station.
				List<BlockPos> wall = new ArrayList<>();
				for (int x = 0; x <= 4; x++) {
					for (int y = 1; y <= 4; y++) {
						if (x != room.getX() || y != room.getY()) {
							wall.addAll(stones(helper, new BlockPos(x, y, 1)));
						}
					}
				}
				RespawnService.afterRespawn(respawned[0]);
				helper.assertTrue(!ShipAttachable.isAttached(respawned[0]), "réapparu à bord, dans la base : " + ShipAttachable.of(respawned[0]));
				helper.assertTrue(!ServerShipAttachments.isRestorePending(respawned[0]), "restauration en attente");
				assertAtWorldSpawn(helper, respawned[0]);
				assertOutOf(helper, respawned[0], wall, "joueur réapparu");
			} finally {
				removeEverywhere(station.owner());
				if (respawned[0] != null) {
					removeEverywhere(respawned[0]);
				}
				station.ship().discard();
			}
			helper.succeed();
		});
	}

	/**
	 * Reconnexions en boucle (contre-revue, M6) : l'attente d'une restauration est laissée dans l'ancre au départ du joueur ; à la
	 * reconnexion, le délai compte depuis la première attente : une ancre qui a déjà attendu presque tout son délai échoue aussitôt.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 40)
	public void reconnectLoopDoesNotRestartTheDelay(GameTestHelper helper) {
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		// Vaisseau inconnu : la restauration attend jusqu'à son délai.
		UUID missing = UUID.randomUUID();
		helper.startSequence()
			.thenExecute(() -> {
				player.setAttached(ModAttachments.SHIP_ANCHOR, new ShipAnchor(missing, CENTER, 0.0F, 0.0F));
				ServerPlayerEvents.JOIN.invoker().onJoin(player);
				helper.assertTrue(ServerShipAttachments.isRestorePending(player), "restauration en attente");
			})
			.thenExecuteAfter(5, () -> {
				ServerPlayerEvents.LEAVE.invoker().onLeave(player);
				ShipAnchor anchor = player.getAttached(ModAttachments.SHIP_ANCHOR);
				helper.assertTrue(anchor != null && anchor.waited() >= 5, "attente non gardée dans l'ancre : " + anchor);
				// Comme après une longue suite de reconnexions : le délai est presque épuisé.
				player.setAttached(ModAttachments.SHIP_ANCHOR, anchor.withWaited(AttachSettings.restoreTimeout - 2));
				ServerPlayerEvents.JOIN.invoker().onJoin(player);
				helper.assertTrue(ServerShipAttachments.isRestorePending(player), "restauration en attente après la reconnexion");
			})
			.thenExecuteAfter(5, () -> {
				helper.assertTrue(!ServerShipAttachments.isRestorePending(player), "délai relancé par la reconnexion");
				helper.assertTrue(!player.hasAttached(ModAttachments.SHIP_ANCHOR), "ancre gardée après l'échec");
			})
			.thenExecute(() -> removeEverywhere(player))
			.thenSucceed();
	}

	/**
	 * Joueur qui attend à distance depuis l'Overworld un vaisseau passé dans le Nether, qui en repart aussitôt vers l'Overworld
	 * (contre-revue, M3) : l'attente suit le vaisseau d'une dimension à l'autre ; le joueur est rendu à bord à l'arrivée.
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, maxTicks = 400)
	public void remoteWaitFollowsASecondTransit(GameTestHelper helper) {
		ServerLevel nether = OrbitGameTests.nether(helper);
		ShipEntity ship = deck(helper, new BlockPos(1, 1, 1));
		Vec3 origin = ship.position();
		Vec3 destination = new Vec3(ship.getX(), 200.0, ship.getZ());
		OrbitGameTests.forceNether(nether, destination, true);
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		ShipEntity[] back = {null};
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(OrbitGameTests.netherReady(nether, destination), "chunks du Nether pas encore générés"))
			.thenExecute(() -> {
				ShipEntity moved = ShipTransfer.transfer(ship, nether, destination, null);
				helper.assertTrue(moved != null, "transfert vers le Nether refusé");
				player.setAttached(ModAttachments.SHIP_ANCHOR, new ShipAnchor(moved.getUUID(), CENTER, 0.0F, 0.0F));
				ServerPlayerEvents.JOIN.invoker().onJoin(player);
				helper.assertTrue(ServerShipAttachments.isRestorePending(player), "restauration en attente");
				back[0] = ShipTransfer.transfer(moved, helper.getLevel(), origin, null);
				helper.assertTrue(back[0] != null, "retour vers l'Overworld refusé");
			})
			.thenWaitUntil(() -> helper.assertTrue(!ServerShipAttachments.isRestorePending(player), "restauration encore en attente"))
			.thenExecute(() -> {
				ShipAttachment attachment = ShipAttachable.of(player);
				helper.assertTrue(player.level() == helper.getLevel() && attachment != null && attachment.shipId == back[0].getId()
					&& attachment.feet.distanceTo(CENTER) < 1.0e-9, "joueur pas rendu à bord après le second passage : " + attachment);
			})
			.thenExecute(() -> {
				removeEverywhere(player);
				back[0].discard();
				OrbitGameTests.forceNether(nether, destination, false);
			})
			.thenSucceed();
	}

	/** Attente protégée d'un vaisseau qui ne vient pas, au point courant du joueur (comme au point d'apparition du monde, M5). */
	private static void shieldedWait(GameTestHelper helper, ServerPlayer player) {
		player.setAttached(ModAttachments.SHIP_ANCHOR, new ShipAnchor(UUID.randomUUID(), CENTER, 0.0F, 0.0F));
		ServerShipAttachments.beginRestore(player, 400, null, null,
			new ServerShipAttachments.RemoteRestore(helper.getLevel().dimension(), player.position(), null, null, true));
		helper.assertTrue(ServerShipAttachments.isRestorePending(player), "restauration en attente");
		helper.assertTrue(ServerShipAttachments.isShieldedWait(player), "bouclier attendu");
	}

	/**
	 * Bouclier de l'attente au point d'apparition (contre-revue, M5, retouche) : sous le bouclier, le joueur n'inflige aucun dégât, et
	 * sa première attaque est annulée ; elle fait tomber le bouclier, la suivante porte. Un autre joueur s'écarte de 0,9 bloc (le
	 * bouclier tient), puis de 1,5 bloc : le bouclier tombe au tick suivant et ne revient pas quand il retourne au point. Les deux
	 * attentes continuent.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 40)
	public void shieldedWaitDropsOnFirstActionOrMove(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		ServerPlayer striker = ShipAttachGameTests.survivalPlayer(helper);
		ServerPlayer walker = ShipAttachGameTests.survivalPlayer(helper);
		Pig pig = helper.spawn(EntityTypes.PIG, new BlockPos(1, 1, 1));
		pig.setNoAi(true);
		Vec3[] point = {null};
		helper.startSequence()
			.thenExecute(() -> {
				// Avant toute assertion : une étape en échec n'arrête pas les suivantes.
				point[0] = walker.position();
				shieldedWait(helper, striker);
				shieldedWait(helper, walker);
				assertHurt(helper, striker, false, "sous le bouclier");
				// Dégâts attribués au joueur protégé (coup, projectile) : refusés, sans lever le bouclier.
				pig.invulnerableTime = 0;
				helper.assertTrue(!pig.hurtServer(level, striker.damageSources().playerAttack(striker), 2.0F)
					&& pig.getHealth() == pig.getMaxHealth(), "dégâts infligés sous le bouclier");
				helper.assertTrue(ServerShipAttachments.isShieldedWait(striker), "bouclier tombé sans action");
				// Première attaque : annulée, le bouclier tombe ; l'attente continue.
				striker.attack(pig);
				helper.assertValueEqual(pig.getHealth(), pig.getMaxHealth(), "santé du cochon après un coup porté sous le bouclier");
				helper.assertTrue(!ServerShipAttachments.isShieldedWait(striker), "bouclier gardé après une attaque");
				helper.assertTrue(ServerShipAttachments.isRestorePending(striker), "attente arrêtée par l'attaque");
				assertHurt(helper, striker, true, "après l'attaque");
				walker.snapTo(point[0].x + 0.9, point[0].y, point[0].z, 0.0F, 0.0F);
			})
			.thenExecuteAfter(1, () -> {
				helper.assertTrue(ServerShipAttachments.isShieldedWait(walker), "bouclier tombé à 0,9 bloc du point");
				walker.snapTo(point[0].x + 1.5, point[0].y, point[0].z, 0.0F, 0.0F);
				// Sans bouclier, le coup suivant porte.
				pig.invulnerableTime = 0;
				striker.attack(pig);
				helper.assertTrue(pig.getHealth() < pig.getMaxHealth(), "coup sans bouclier sans effet");
			})
			.thenExecuteAfter(1, () -> {
				walker.snapTo(point[0].x, point[0].y, point[0].z, 0.0F, 0.0F);
				helper.assertTrue(!ServerShipAttachments.isShieldedWait(walker), "bouclier gardé après un écart de 1,5 bloc");
				helper.assertTrue(ServerShipAttachments.isRestorePending(walker), "attente arrêtée par l'écart");
				assertHurt(helper, walker, true, "après l'écart");
			})
			.thenExecute(() -> {
				removeEverywhere(striker, walker);
				pig.discard();
			})
			.thenSucceed();
	}
}
