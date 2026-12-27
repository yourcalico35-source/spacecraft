package com.spacecraft.test;

import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.content.blockentity.SolarPanelBlockEntity;
import com.spacecraft.content.blockentity.life.MedicalRoomBlockEntity;
import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.grid.construction.MultiCellBlock;
import com.spacecraft.registry.ModAttachments;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipRegistry;
import com.spacecraft.ship.assembly.ShipAssembler;
import com.spacecraft.ship.assembly.ShipDisassembler;
import com.spacecraft.ship.assembly.ShipOperationResult;
import com.spacecraft.ship.attach.ServerShipAttachments;
import com.spacecraft.ship.attach.ShipAttachable;
import com.spacecraft.ship.attach.ShipAttachment;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.survival.SuitStation;
import com.spacecraft.survival.respawn.RespawnLink;
import com.spacecraft.survival.respawn.RespawnService;
import com.spacecraft.survival.respawn.StationMoves;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.portal.TeleportTransition;
import net.minecraft.world.level.storage.LevelData;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.joml.Vector3d;

/**
 * Point de réapparition qui suit sa station (2026-12-23) : base assemblée en vaisseau, vaisseau scindé ou reposé, pour un joueur en
 * ligne comme pour un joueur déconnecté à ce moment-là ; case d'arrivée bouchée depuis ; base alimentée par le soleil seul dont le
 * panneau n'est pas tické. Morts et réapparitions réelles : test client {@code SurvivalRespawnClientGameTest}.
 */
public class RespawnMoveGameTests {
	static final BlockPos STATION = new BlockPos(3, 2, 4);
	static final BlockState ROOM = ModBlocks.MEDICAL_ROOM.defaultBlockState().setValue(SEBlock.FACING, Direction.NORTH);

	/** Lien et configuration d'un joueur au moment où il se déconnecte. */
	private record Absent(RespawnLink link, ServerPlayer.RespawnConfig config) {
		static Absent of(ServerPlayer player) {
			return new Absent(player.getAttached(ModAttachments.RESPAWN_LINK), player.getRespawnConfig());
		}

		/** Le même lien, pris avant la 0.3.0 : sans identifiant de station. */
		Absent old() {
			return new Absent(new RespawnLink(link.kind(), link.dimension(), link.stationPos(), link.arrival(), link.yaw(), link.ship(),
				link.lastConfig(), 0L), config);
		}

		ServerPlayer back(GameTestHelper helper, List<ServerPlayer> players) {
			ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
			players.add(player);
			player.setAttached(ModAttachments.RESPAWN_LINK, link);
			player.setRespawnPosition(config, false);
			return player;
		}
	}

	private static void remove(GameTestHelper helper, List<ServerPlayer> players) {
		players.forEach(player -> helper.getLevel().getServer().getPlayerList().remove(player));
		players.clear();
	}

	/** Pont 3 × 3, station au bord sud face au nord, batterie chargée à côté (à l'ouest si la station occupe la case à l'est). */
	static void deck(GameTestHelper helper, BlockState station) {
		for (int x = 2; x <= 4; x++) {
			for (int z = 2; z <= 4; z++) {
				helper.setBlock(new BlockPos(x, 1, z), ModBlocks.LIGHT_ARMOR_BLOCK);
			}
		}
		helper.setBlock(STATION, station);
		BlockPos battery = helper.getBlockState(STATION.east()).isAir() ? STATION.east() : STATION.west();
		helper.setBlock(battery, ModBlocks.BATTERY);
		helper.getBlockEntity(battery, BatteryBlockEntity.class).setStored(BlockDefinitions.BATTERY.capacityMWh());
	}

	static ShipEntity assemble(GameTestHelper helper, BlockPos absolute) {
		ShipOperationResult result = ShipAssembler.assemble(helper.getLevel(), absolute);
		helper.assertTrue(result.success(), "assemblage refusé : " + result.message().getString());
		return result.ship();
	}

	/** Mort puis réapparition, comme le jeu : nouvelle instance posée par vanilla, lien et configuration copiés. */
	private static ServerPlayer dieAndRespawn(GameTestHelper helper, ServerPlayer player, List<ServerPlayer> players) {
		RespawnService.prepareRespawn(player);
		helper.assertTrue(player.hasAttached(ModAttachments.RESPAWN_LINK), "lien effacé à la mort");
		return respawn(helper, player, players);
	}

	private static ServerPlayer respawn(GameTestHelper helper, ServerPlayer player, List<ServerPlayer> players) {
		TeleportTransition place = player.findRespawnPositionAndUseSpawnBlock(true, TeleportTransition.DO_NOTHING);
		ServerPlayer respawned = ShipAttachGameTests.survivalPlayer(helper);
		players.add(respawned);
		respawned.setAttached(ModAttachments.RESPAWN_LINK, player.getAttached(ModAttachments.RESPAWN_LINK));
		if (!place.missingRespawnBlock()) {
			respawned.setRespawnPosition(player.getRespawnConfig(), false);
			respawned.snapTo(place.position());
		}
		RespawnService.afterRespawn(respawned);
		return respawned;
	}

	private static void checkAboard(GameTestHelper helper, ServerPlayer respawned, ShipEntity ship, BlockPos station, String label) {
		RespawnLink link = respawned.getAttached(ModAttachments.RESPAWN_LINK);
		helper.assertTrue(link != null && link.kind() == RespawnLink.Kind.SHIP && link.ship().orElseThrow().equals(ship.getUUID())
			&& link.stationPos().equals(station), label + " : lien vers la station de bord " + station + " : " + link);
		ShipAttachment attachment = ShipAttachable.of(respawned);
		BlockPos cell = station.relative(SEBlock.facing(ship.getStorage().getBlockState(station)));
		Vec3 feet = new Vec3(cell.getX() + 0.5, cell.getY(), cell.getZ() + 0.5);
		helper.assertTrue(attachment != null && attachment.shipId == ship.getId(), label + " : réapparu à bord");
		helper.assertTrue(attachment.feet.distanceTo(feet) < 1.0e-6, label + " : pieds " + attachment.feet + " au lieu de " + feet);
	}

	private static void checkWorld(GameTestHelper helper, ServerPlayer respawned, BlockPos station, BlockPos cell, String label) {
		RespawnLink link = respawned.getAttached(ModAttachments.RESPAWN_LINK);
		helper.assertTrue(link != null && link.kind() == RespawnLink.Kind.WORLD && link.stationPos().equals(station),
			label + " : lien vers la station du monde " + station + " : " + link);
		ServerPlayer.RespawnConfig config = respawned.getRespawnConfig();
		helper.assertTrue(config != null && config.forced() && config.respawnData().pos().equals(cell), label + " : configuration " + config);
		Vec3 expected = new Vec3(cell.getX() + 0.5, cell.getY() + 0.1, cell.getZ() + 0.5);
		helper.assertTrue(respawned.position().distanceTo(expected) < 1.0e-6,
			label + " : réapparu en " + respawned.position() + " au lieu de " + expected);
	}

	/** Lien et configuration d'un joueur en ligne juste après la conversion, avant toute mort. */
	private static void checkRewritten(GameTestHelper helper, ServerPlayer player, StationMoves.Place place, BlockPos worldCell, String label) {
		RespawnLink link = player.getAttached(ModAttachments.RESPAWN_LINK);
		helper.assertTrue(link != null && StationMoves.Place.of(link).equals(place), label + " : lien réécrit vers " + place + " : " + link);
		ServerPlayer.RespawnConfig config = player.getRespawnConfig();
		helper.assertTrue(config != null && config.forced() && config.respawnData().pos().equals(worldCell),
			label + " : configuration réécrite en " + worldCell + " : " + config);
	}

	/** Station du monde de ce type autour de la zone du test (sa case principale). */
	private static BlockPos placed(GameTestHelper helper, BlockState station) {
		for (BlockPos pos : BlockPos.betweenClosed(helper.absolutePos(new BlockPos(-2, 0, -2)), helper.absolutePos(new BlockPos(9, 5, 9)))) {
			BlockState state = helper.getLevel().getBlockState(pos);
			if (state.is(station.getBlock()) && !MultiCellBlock.isSecondary(state)) {
				return pos.immutable();
			}
		}
		throw helper.assertionException("station absente du monde après le désassemblage");
	}

	/**
	 * Point pris à la base, puis base assemblée, vaisseau tourné d'un quart de tour et reposé, puis réassemblé : à chaque étape, le
	 * joueur en ligne réapparaît devant la station, et de même ceux qui se sont déconnectés à une étape précédente.
	 */
	private static void follow(GameTestHelper helper, BlockState station) {
		deck(helper, station);
		helper.runAfterDelay(3, () -> {
			List<ServerPlayer> players = new ArrayList<>();
			List<ServerPlayer> online = new ArrayList<>();
			List<ShipEntity> ships = new ArrayList<>();
			try {
				ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
				online.add(player);
				RespawnService.link(player, (SEBlockEntity) helper.getLevel().getBlockEntity(helper.absolutePos(STATION)));
				Absent sinceBase = Absent.of(player);

				ShipEntity ship = assemble(helper, helper.absolutePos(STATION.below()));
				ships.add(ship);
				BlockPos local = GasGameTests.local(helper, ship, STATION);
				checkRewritten(helper, player, StationMoves.Place.aboard(ship.getUUID(), local), helper.absolutePos(STATION.north()), "base assemblée");
				checkAboard(helper, dieAndRespawn(helper, player, players), ship, local, "base assemblée, en ligne");
				checkAboard(helper, dieAndRespawn(helper, sinceBase.back(helper, players), players), ship, local, "base assemblée, absent");
				// Station pas relisible à la mort (chunk déchargé) : suivie à la réapparition.
				checkAboard(helper, respawn(helper, sinceBase.back(helper, players), players), ship, local, "base assemblée, vue à la réapparition");
				Absent sinceShip = Absent.of(player);
				remove(helper, players);

				ship.teleportPose(ship.getTransform().position(), new Quaterniond().rotationY(Math.PI / 2.0));
				ShipOperationResult down = ShipDisassembler.disassemble(ship);
				helper.assertTrue(down.success(), "désassemblage refusé : " + down.message().getString());
				BlockPos world = placed(helper, station);
				Direction front = SEBlock.facing(helper.getLevel().getBlockState(world));
				helper.assertTrue(front == Direction.WEST, "station tournée d'un quart de tour : " + front);
				BlockPos cell = world.relative(front);
				checkRewritten(helper, player, StationMoves.Place.world(helper.getLevel().dimension(), world), cell, "vaisseau reposé");
				checkWorld(helper, dieAndRespawn(helper, player, players), world, cell, "vaisseau reposé, en ligne");
				checkWorld(helper, dieAndRespawn(helper, sinceShip.back(helper, players), players), world, cell, "vaisseau reposé, absent");
				checkWorld(helper, respawn(helper, sinceShip.back(helper, players), players), world, cell, "vaisseau reposé, vu à la réapparition");
				checkWorld(helper, dieAndRespawn(helper, sinceBase.back(helper, players), players), world, cell, "vaisseau reposé, absent depuis la base");
				float yaw = player.getAttached(ModAttachments.RESPAWN_LINK).yaw();
				helper.assertTrue(Math.abs(Math.sin(Math.toRadians(yaw - front.getOpposite().toYRot()))) < 1.0e-3
					&& Math.cos(Math.toRadians(yaw - front.getOpposite().toYRot())) > 0.0, "regard vers la station : " + yaw);
				remove(helper, players);

				ShipEntity again = assemble(helper, world.below());
				ships.add(again);
				BlockPos last = BlockPos.containing(again.getTransform().toLocal(Vec3.atCenterOf(world)));
				checkAboard(helper, dieAndRespawn(helper, player, players), again, last, "réassemblé, en ligne");
				checkAboard(helper, dieAndRespawn(helper, sinceBase.back(helper, players), players), again, last, "réassemblé, absent depuis la base");
				checkAboard(helper, dieAndRespawn(helper, sinceShip.back(helper, players), players), again, last, "réassemblé, absent depuis le vaisseau");
			} finally {
				remove(helper, players);
				remove(helper, online);
				ships.forEach(ShipEntity::discard);
			}
			helper.succeed();
		});
	}

	@GameTest(maxTicks = 40, environment = TopologyTests.NO_GRAVITY)
	public void medicalRoomLinkFollowsTheConversions(GameTestHelper helper) {
		follow(helper, ROOM);
	}

	/** Salle médicale à sa vraie taille : même suivi, toujours devant sa case principale. */
	@GameTest(maxTicks = 40, environment = TopologyTests.NO_GRAVITY)
	public void sizedMedicalRoomLinkFollowsTheConversions(GameTestHelper helper) {
		follow(helper, Footprints.mainState(ModBlocks.MEDICAL_ROOM_2X1X2, ShapeOrientation.NORTH_UP, BuildStage.COMPLETE));
	}

	@GameTest(maxTicks = 40, environment = TopologyTests.NO_GRAVITY)
	public void survivalKitLinkFollowsTheConversions(GameTestHelper helper) {
		follow(helper, SurvivalKitGameTests.block().mainState(ShapeOrientation.NORTH_UP));
	}

	/**
	 * Deux bases construites l'une après l'autre au même endroit : chaque joueur absent retrouve la salle médicale qu'il avait choisie,
	 * que la seconde soit encore posée là (elle occupe la place de la première) ou assemblée à son tour.
	 */
	@GameTest(maxTicks = 80, environment = TopologyTests.NO_GRAVITY)
	public void twoStationsAtTheSamePlaceAreNotMixedUp(GameTestHelper helper) {
		deck(helper, ROOM);
		List<ServerPlayer> players = new ArrayList<>();
		List<ShipEntity> ships = new ArrayList<>();
		Absent[] absent = {null};
		BlockPos[] aboard = {null};
		TestCleanups.always(helper, () -> {
			remove(helper, players);
			ships.forEach(ShipEntity::discard);
		});
		helper.startSequence()
			.thenExecuteAfter(3, () -> {
				ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
				players.add(player);
				RespawnService.link(player, helper.getBlockEntity(STATION, MedicalRoomBlockEntity.class));
				absent[0] = Absent.of(player);
				remove(helper, players);
				ShipEntity gone = assemble(helper, helper.absolutePos(STATION.below()));
				ships.add(gone);
				aboard[0] = GasGameTests.local(helper, gone, STATION);
				gone.teleportPose(gone.getTransform().position().add(0.0, 10.0, 0.0, new Vector3d()), new Quaterniond());
				deck(helper, ROOM);
			})
			// La seconde base n'a sa grille qu'une fois celle de la première oubliée.
			.thenWaitUntil(() -> helper.assertTrue(helper.getBlockEntity(STATION, MedicalRoomBlockEntity.class).gridContext() != null, "seconde base sans grille"))
			.thenExecute(() -> {
				Absent first = absent[0];
				ShipEntity gone = ships.getFirst();
				BlockPos local = aboard[0];
				ServerPlayer other = ShipAttachGameTests.survivalPlayer(helper);
				players.add(other);
				RespawnService.link(other, helper.getBlockEntity(STATION, MedicalRoomBlockEntity.class));
				Absent second = Absent.of(other);
				checkAboard(helper, dieAndRespawn(helper, first.back(helper, players), players), gone, local, "seconde base posée, lien de la première");
				BlockPos station = helper.absolutePos(STATION);
				checkWorld(helper, dieAndRespawn(helper, second.back(helper, players), players), station, station.north(), "seconde base posée, son lien");
				remove(helper, players);

				ShipEntity next = assemble(helper, helper.absolutePos(STATION.below()));
				ships.add(next);
				checkAboard(helper, dieAndRespawn(helper, first.back(helper, players), players), gone, local, "les deux assemblées, lien de la première");
				checkAboard(helper, dieAndRespawn(helper, second.back(helper, players), players), next, GasGameTests.local(helper, next, STATION),
					"les deux assemblées, lien de la seconde");
			})
			.thenSucceed();
	}

	/**
	 * Base assemblée, vaisseau scindé (la salle médicale part avec le petit morceau), morceau reposé : un joueur absent depuis la base
	 * ou depuis le vaisseau entier retrouve sa salle. Lien sans identifiant (avant la 0.3.0) : la scission seule est suivie.
	 */
	@GameTest(maxTicks = 40, environment = TopologyTests.NO_GRAVITY)
	public void linkFollowsASplitThenTheLanding(GameTestHelper helper) {
		deck(helper, ROOM);
		BlockPos bridge = new BlockPos(5, 1, 3);
		helper.setBlock(bridge, ModBlocks.LIGHT_ARMOR_BLOCK);
		for (int z = 0; z <= 7; z++) {
			helper.setBlock(new BlockPos(6, 1, z), ModBlocks.LIGHT_ARMOR_BLOCK);
			helper.setBlock(new BlockPos(7, 1, z), ModBlocks.LIGHT_ARMOR_BLOCK);
		}
		helper.runAfterDelay(3, () -> {
			List<ServerPlayer> players = new ArrayList<>();
			List<ShipEntity> ships = new ArrayList<>();
			try {
				ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
				players.add(player);
				RespawnService.link(player, helper.getBlockEntity(STATION, MedicalRoomBlockEntity.class));
				Absent sinceBase = Absent.of(player);
				ShipEntity whole = assemble(helper, helper.absolutePos(STATION.below()));
				ships.add(whole);
				BlockPos local = GasGameTests.local(helper, whole, STATION);
				Absent sinceShip = Absent.of(player);
				Absent old = sinceShip.old();
				remove(helper, players);
				ServerPlayer online = old.back(helper, players);

				TopologyTests.removeAndSplit(whole, GasGameTests.local(helper, whole, bridge));
				ShipEntity piece = TopologyTests.onlyChild(helper, whole);
				ships.add(piece);
				helper.assertValueEqual(online.getAttached(ModAttachments.RESPAWN_LINK).station(), sinceShip.link().station(), "identifiant complété à la scission");
				checkAboard(helper, dieAndRespawn(helper, sinceBase.back(helper, players), players), piece, local, "scindé, absent depuis la base");
				checkAboard(helper, dieAndRespawn(helper, sinceShip.back(helper, players), players), piece, local, "scindé, absent depuis le vaisseau");
				checkAboard(helper, dieAndRespawn(helper, old.back(helper, players), players), piece, local, "scindé, lien sans identifiant");
				remove(helper, players);

				// Vaisseau d'origine déchargé, toujours au registre : la salle est quand même retrouvée sur le morceau.
				ShipRegistry.get(helper.getLevel().getServer()).update(whole);
				whole.remove(Entity.RemovalReason.UNLOADED_TO_CHUNK);
				checkAboard(helper, dieAndRespawn(helper, sinceShip.back(helper, players), players), piece, local, "scindé, vaisseau d'origine déchargé");
				remove(helper, players);

				ShipOperationResult down = ShipDisassembler.disassemble(piece);
				helper.assertTrue(down.success(), "désassemblage refusé : " + down.message().getString());
				BlockPos world = placed(helper, ROOM);
				checkWorld(helper, dieAndRespawn(helper, sinceBase.back(helper, players), players), world, world.north(), "reposé, absent depuis la base");
				checkWorld(helper, dieAndRespawn(helper, sinceShip.back(helper, players), players), world, world.north(), "reposé, absent depuis le vaisseau");
			} finally {
				remove(helper, players);
				ships.forEach(ShipEntity::discard);
				ships.forEach(ship -> ShipRegistry.get(helper.getLevel().getServer()).remove(ship.getUUID()));
			}
			helper.succeed();
		});
	}

	/**
	 * Base assemblée puis vaisseau déchargé, l'ancienne case d'arrivée bouchée (vanilla y oublie la configuration) : le joueur absent
	 * attend son vaisseau, et le lien survit à la mort suivante au lieu de passer pour remplacé par un lit.
	 */
	@GameTest(maxTicks = 40, environment = TopologyTests.NO_GRAVITY)
	public void linkToAnUnloadedShipSurvivesTheNextDeath(GameTestHelper helper) {
		deck(helper, ROOM);
		helper.runAfterDelay(3, () -> {
			List<ServerPlayer> players = new ArrayList<>();
			ShipRegistry registry = ShipRegistry.get(helper.getLevel().getServer());
			ShipEntity ship = null;
			try {
				ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
				players.add(player);
				RespawnService.link(player, helper.getBlockEntity(STATION, MedicalRoomBlockEntity.class));
				Absent absent = Absent.of(player);
				remove(helper, players);
				ship = assemble(helper, helper.absolutePos(STATION.below()));
				StationMoves.Place aboard = StationMoves.Place.aboard(ship.getUUID(), GasGameTests.local(helper, ship, STATION));
				registry.update(ship);
				ship.remove(Entity.RemovalReason.UNLOADED_TO_CHUNK);
				helper.setBlock(STATION.north(), Blocks.STONE);

				ServerPlayer respawned = respawn(helper, absent.back(helper, players), players);
				RespawnLink link = respawned.getAttached(ModAttachments.RESPAWN_LINK);
				helper.assertTrue(link != null && StationMoves.Place.of(link).equals(aboard), "lien vers le vaisseau déchargé : " + link);
				helper.assertTrue(ship.getUUID().equals(ServerShipAttachments.restoringShip(respawned)), "réapparition en attente du vaisseau");
				helper.assertTrue(respawned.getRespawnConfig() != null, "configuration reposée");
				RespawnService.prepareRespawn(respawned);
				link = respawned.getAttached(ModAttachments.RESPAWN_LINK);
				helper.assertTrue(link != null && StationMoves.Place.of(link).equals(aboard), "lien gardé à la mort suivante : " + link);
			} finally {
				remove(helper, players);
				if (ship != null) {
					registry.remove(ship.getUUID());
				}
			}
			helper.succeed();
		});
	}

	/**
	 * Station refaite à la même place après le lien : elle la remplace, dans le monde puis à bord. À bord, un débris détaché dont la
	 * boîte couvre cette place ne détourne pas le lien.
	 */
	@GameTest(maxTicks = 40, environment = TopologyTests.NO_GRAVITY)
	public void stationRebuiltInPlaceKeepsTheLink(GameTestHelper helper) {
		deck(helper, ROOM);
		helper.runAfterDelay(3, () -> {
			List<ServerPlayer> players = new ArrayList<>();
			List<ServerPlayer> online = new ArrayList<>();
			ShipRegistry registry = ShipRegistry.get(helper.getLevel().getServer());
			ShipEntity ship = null;
			ShipEntity debris = null;
			try {
				ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
				online.add(player);
				RespawnService.link(player, helper.getBlockEntity(STATION, MedicalRoomBlockEntity.class));
				long before = player.getAttached(ModAttachments.RESPAWN_LINK).station();
				helper.setBlock(STATION, Blocks.AIR);
				helper.setBlock(STATION, ROOM);
				ship = assemble(helper, helper.absolutePos(STATION.below()));
				BlockPos local = GasGameTests.local(helper, ship, STATION);
				checkRewritten(helper, player, StationMoves.Place.aboard(ship.getUUID(), local), helper.absolutePos(STATION.north()), "refaite puis assemblée");
				long after = player.getAttached(ModAttachments.RESPAWN_LINK).station();
				helper.assertTrue(after != 0L && after != before, "identifiant de la nouvelle station : " + before + " puis " + after);

				ShipBlockStorage single = new ShipBlockStorage();
				single.setBlockState(BlockPos.ZERO, ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
				debris = TopologyTests.spawn(helper, single, new BlockPos(3, 6, 3));
				registry.update(debris);
				debris.remove(Entity.RemovalReason.UNLOADED_TO_CHUNK);
				registry.addRelocation(new ShipRegistry.Relocation(ship.getUUID(), debris.getUUID(), 0, BlockPos.ZERO,
					Optional.of(new BoundingBox(local).inflatedBy(1)), ship.transitEpoch(), helper.getLevel().getGameTime()));
				ship.setBlockState(local, Blocks.AIR.defaultBlockState());
				ship.setBlockState(local, ROOM);
				checkAboard(helper, dieAndRespawn(helper, player, players), ship, local, "refaite à bord");
			} finally {
				remove(helper, players);
				remove(helper, online);
				if (ship != null) {
					ship.discard();
				}
				if (debris != null) {
					registry.remove(debris.getUUID());
				}
			}
			helper.succeed();
		});
	}

	/** Lien d'avant la 0.3.0, sans identifiant : complété au départ du joueur, il est suivi pendant son absence. */
	@GameTest(maxTicks = 40, environment = TopologyTests.NO_GRAVITY)
	public void oldLinkIsCompletedWhenThePlayerLeaves(GameTestHelper helper) {
		deck(helper, ROOM);
		helper.runAfterDelay(3, () -> {
			List<ServerPlayer> players = new ArrayList<>();
			ShipEntity ship = null;
			try {
				ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
				players.add(player);
				RespawnService.link(player, helper.getBlockEntity(STATION, MedicalRoomBlockEntity.class));
				long station = player.getAttached(ModAttachments.RESPAWN_LINK).station();
				ServerPlayer leaving = Absent.of(player).old().back(helper, players);
				helper.assertValueEqual(leaving.getAttached(ModAttachments.RESPAWN_LINK).station(), 0L, "lien d'avant la 0.3.0");
				remove(helper, players);
				Absent absent = Absent.of(leaving);
				helper.assertValueEqual(absent.link().station(), station, "identifiant complété au départ");
				ship = assemble(helper, helper.absolutePos(STATION.below()));
				checkAboard(helper, dieAndRespawn(helper, absent.back(helper, players), players), ship, GasGameTests.local(helper, ship, STATION),
					"assemblée pendant l'absence");
			} finally {
				remove(helper, players);
				if (ship != null) {
					ship.discard();
				}
			}
			helper.succeed();
		});
	}

	/** Un lit choisi avant l'assemblage garde la main : sa configuration n'est pas remplacée, le lien est retiré à la mort. */
	@GameTest(maxTicks = 40, environment = TopologyTests.NO_GRAVITY)
	public void laterBedStillWinsAfterTheAssembly(GameTestHelper helper) {
		deck(helper, ROOM);
		helper.runAfterDelay(3, () -> {
			ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
			ShipEntity ship = null;
			try {
				RespawnService.link(player, helper.getBlockEntity(STATION, MedicalRoomBlockEntity.class));
				ServerPlayer.RespawnConfig bed = new ServerPlayer.RespawnConfig(
					LevelData.RespawnData.of(helper.getLevel().dimension(), helper.absolutePos(new BlockPos(6, 1, 6)), 0.0F, 0.0F), false);
				player.setRespawnPosition(bed, false);
				ship = assemble(helper, helper.absolutePos(STATION.below()));
				helper.assertTrue(player.getRespawnConfig() == bed, "configuration du lit remplacée par l'assemblage : " + player.getRespawnConfig());
				RespawnService.prepareRespawn(player);
				helper.assertTrue(player.getRespawnConfig() == bed, "configuration du lit remplacée à la mort : " + player.getRespawnConfig());
				helper.assertTrue(!player.hasAttached(ModAttachments.RESPAWN_LINK), "lien périmé gardé");
			} finally {
				helper.getLevel().getServer().getPlayerList().remove(player);
				if (ship != null) {
					ship.discard();
				}
			}
			helper.succeed();
		});
	}

	/** Bloc posé devant la station après le lien : on réapparaît au-dessus d'elle, aussi si la station n'était pas chargée à la mort. */
	@GameTest(maxTicks = 40)
	public void blockPlacedInFrontMovesTheArrivalAbove(GameTestHelper helper) {
		deck(helper, ROOM);
		helper.runAfterDelay(3, () -> {
			List<ServerPlayer> players = new ArrayList<>();
			try {
				ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
				players.add(player);
				RespawnService.link(player, helper.getBlockEntity(STATION, MedicalRoomBlockEntity.class));
				Absent far = Absent.of(player);
				helper.setBlock(STATION.north(), Blocks.STONE);
				BlockPos station = helper.absolutePos(STATION);
				checkWorld(helper, dieAndRespawn(helper, player, players), station, station.above(), "station chargée à la mort");
				checkWorld(helper, respawn(helper, far.back(helper, players), players), station, station.above(), "station pas chargée à la mort");
			} finally {
				remove(helper, players);
			}
			helper.succeed();
		});
	}

	/**
	 * Base alimentée par un panneau solaire seul, qui n'est pas tické (chunk tout juste relu, ou trop loin des joueurs) : la station
	 * compte le soleil du moment. Panneau couvert : sans énergie. Le bilan, lui, ne compte jamais un panneau à l'arrêt.
	 */
	@GameTest(environment = "spacecraft-test:solar_forced", skyAccess = true, maxTicks = 100)
	public void solarPanelThatDoesNotTickStillPowersTheStation(GameTestHelper helper) {
		helper.setBlock(STATION, ROOM);
		helper.setBlock(STATION.east(), ModBlocks.SOLAR_PANEL);
		MedicalRoomBlockEntity room = helper.getBlockEntity(STATION, MedicalRoomBlockEntity.class);
		SolarPanelBlockEntity panel = helper.getBlockEntity(STATION.east(), SolarPanelBlockEntity.class);
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(panel.availableOutput() > 0.0, "panneau éclairé"))
			.thenExecute(() -> {
				stopTicking(panel);
				helper.assertValueEqual(panel.availableOutput(), 0.0, "production au bilan d'un panneau à l'arrêt");
				helper.assertTrue(SuitStation.powered(room.gridContext(), room.gridPos()), "station au soleil : alimentée");
				ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
				try {
					RespawnService.link(player, room);
					RespawnService.prepareRespawn(player);
					helper.assertTrue(player.hasAttached(ModAttachments.RESPAWN_LINK), "lien effacé à la mort");
				} finally {
					helper.getLevel().getServer().getPlayerList().remove(player);
				}
				helper.setBlock(STATION.east().above(), Blocks.STONE);
			})
			// La lumière du ciel est recalculée par un autre fil que celui du serveur.
			.thenWaitUntil(() -> {
				OrbitGameTests.letLoadersWork();
				stopTicking(panel);
				helper.assertTrue(!SuitStation.powered(room.gridContext(), room.gridPos()), "panneau couvert : pas alimentée");
			})
			.thenSucceed();
	}

	/** Remet le panneau dans l'état d'un bloc tout juste relu : jamais tické. */
	private static void stopTicking(SolarPanelBlockEntity panel) {
		try {
			Field lastTick = SolarPanelBlockEntity.class.getDeclaredField("lastTick");
			lastTick.setAccessible(true);
			lastTick.setLong(panel, Long.MIN_VALUE);
		} catch (ReflectiveOperationException e) {
			throw new IllegalStateException(e);
		}
	}
}
