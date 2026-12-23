package com.spacecraft.test;

import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.content.blockentity.life.MedicalRoomBlockEntity;
import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.registry.ModAttachments;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipRegistry;
import com.spacecraft.ship.assembly.ShipAssembler;
import com.spacecraft.ship.assembly.ShipOperationResult;
import com.spacecraft.ship.attach.ShipAttachable;
import com.spacecraft.ship.attach.ShipAttachment;
import com.spacecraft.ship.grid.ShipBlockEntityHost;
import com.spacecraft.survival.respawn.RespawnLink;
import com.spacecraft.survival.respawn.RespawnService;
import java.util.Locale;
import java.util.function.IntSupplier;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.portal.TeleportTransition;
import net.minecraft.world.level.storage.LevelData;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3d;

/**
 * Réapparition aux stations (P5, étape 10) : configuration vanilla forcée devant une salle médicale du monde, le dernier
 * choix (lit) l'emporte, station cassée ; salle médicale à bord d'un vaisseau chargé (configuration sur la position monde
 * courante, attache du joueur réapparu au point local) ; registre des vaisseaux.
 */
public class RespawnGameTests {
	private static final BlockPos ROOM = new BlockPos(2, 1, 2);

	private static void battery(GameTestHelper helper, BlockPos pos) {
		helper.setBlock(pos, ModBlocks.BATTERY);
		helper.getBlockEntity(pos, BatteryBlockEntity.class).setStored(BlockDefinitions.BATTERY.capacityMWh());
	}

	private static void remove(GameTestHelper helper, ServerPlayer... players) {
		for (ServerPlayer player : players) {
			helper.getLevel().getServer().getPlayerList().remove(player);
		}
	}

	/** Salle médicale face au nord, batterie voisine. */
	private static MedicalRoomBlockEntity worldRoom(GameTestHelper helper) {
		helper.setBlock(ROOM, ModBlocks.MEDICAL_ROOM.defaultBlockState().setValue(SEBlock.FACING, Direction.NORTH));
		battery(helper, ROOM.east());
		return helper.getBlockEntity(ROOM, MedicalRoomBlockEntity.class);
	}

	/** Lien monde : configuration forcée sur la case devant la station ; vanilla y fait réapparaître en case + (0,5 ; 0,1 ; 0,5). */
	@GameTest(maxTicks = 40)
	public void worldLinkForcesRespawnInFrontOfTheStation(GameTestHelper helper) {
		MedicalRoomBlockEntity room = worldRoom(helper);
		helper.runAfterDelay(3, () -> {
			ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
			try {
				RespawnService.link(player, room);
				ServerPlayer.RespawnConfig config = player.getRespawnConfig();
				BlockPos cell = helper.absolutePos(ROOM.north());
				helper.assertTrue(config != null && config.forced() && config.respawnData().pos().equals(cell),
					"configuration forcée devant la station : " + config);
				Vec3 position = player.findRespawnPositionAndUseSpawnBlock(false, TeleportTransition.DO_NOTHING).position();
				helper.assertTrue(position.distanceTo(new Vec3(cell.getX() + 0.5, cell.getY() + 0.1, cell.getZ() + 0.5)) < 1.0e-9,
					"position de réapparition vanilla : " + position);
				RespawnService.prepareRespawn(player);
				helper.assertTrue(player.hasAttached(ModAttachments.RESPAWN_LINK), "station valide : le lien reste");
				helper.assertTrue(player.getRespawnConfig() != null, "configuration conservée");
			} finally {
				remove(helper, player);
			}
			helper.succeed();
		});
	}

	/** Un lit utilisé après la station : le lien est périmé et retiré à la mort, la configuration du lit reste. */
	@GameTest(maxTicks = 40)
	public void laterBedMakesTheLinkStale(GameTestHelper helper) {
		MedicalRoomBlockEntity room = worldRoom(helper);
		helper.runAfterDelay(3, () -> {
			ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
			try {
				RespawnService.link(player, room);
				ServerPlayer.RespawnConfig bed = new ServerPlayer.RespawnConfig(
					LevelData.RespawnData.of(helper.getLevel().dimension(), helper.absolutePos(new BlockPos(5, 1, 5)), 0.0F, 0.0F), false);
				player.setRespawnPosition(bed, false);
				RespawnService.prepareRespawn(player);
				helper.assertTrue(!player.hasAttached(ModAttachments.RESPAWN_LINK), "lien périmé retiré");
				helper.assertTrue(player.getRespawnConfig() == bed, "le dernier choix (lit) l'emporte");
			} finally {
				remove(helper, player);
			}
			helper.succeed();
		});
	}

	/** Station cassée avant la mort : configuration retirée, lien retiré. */
	@GameTest(maxTicks = 40)
	public void brokenStationClearsTheRespawnPoint(GameTestHelper helper) {
		MedicalRoomBlockEntity room = worldRoom(helper);
		helper.runAfterDelay(3, () -> {
			ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
			try {
				RespawnService.link(player, room);
				helper.setBlock(ROOM, Blocks.AIR);
				RespawnService.prepareRespawn(player);
				helper.assertTrue(player.getRespawnConfig() == null, "configuration retirée");
				helper.assertTrue(!player.hasAttached(ModAttachments.RESPAWN_LINK), "lien retiré");
			} finally {
				remove(helper, player);
			}
			helper.succeed();
		});
	}

	/**
	 * Salle médicale à bord d'un vaisseau chargé : configuration forcée sur la position monde courante de la case d'arrivée,
	 * reposée à la mort ; le joueur réapparu est attaché au vaisseau, pieds au point local à 1e-6 près.
	 */
	@GameTest(maxTicks = 60, environment = "spacecraft-test:ship_gravity_off")
	public void shipLinkRespawnsAboardTheLoadedShip(GameTestHelper helper) {
		for (int x = 1; x <= 3; x++) {
			for (int z = 1; z <= 3; z++) {
				helper.setBlock(new BlockPos(x, 1, z), ModBlocks.LIGHT_ARMOR_BLOCK);
			}
		}
		BlockPos room = new BlockPos(2, 2, 3);
		helper.setBlock(room, ModBlocks.MEDICAL_ROOM.defaultBlockState().setValue(SEBlock.FACING, Direction.NORTH));
		battery(helper, new BlockPos(3, 2, 3));
		ShipOperationResult result = ShipAssembler.assemble(helper.getLevel(), helper.absolutePos(new BlockPos(1, 1, 1)));
		helper.assertTrue(result.success(), "assemblage refusé : " + result.message().getString());
		ShipEntity ship = result.ship();
		BlockPos roomLocal = GasGameTests.local(helper, ship, room);
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		ServerPlayer respawned = ShipAttachGameTests.survivalPlayer(helper);
		helper.runAfterDelay(3, () -> {
			try {
				ShipBlockEntityHost host = ship.blockEntityHost();
				MedicalRoomBlockEntity station = (MedicalRoomBlockEntity) host.get(roomLocal);
				RespawnService.link(player, station);
				RespawnLink link = player.getAttached(ModAttachments.RESPAWN_LINK);
				helper.assertTrue(link != null && link.kind() == RespawnLink.Kind.SHIP && link.arrival().equals(roomLocal.north()), "lien vaisseau : " + link);
				BlockPos expected = BlockPos.containing(ship.getTransform().toWorld(new Vec3(roomLocal.getX() + 0.5, roomLocal.getY() + 0.05, roomLocal.getZ() - 0.5)));
				// Le vaisseau bouge : la configuration suit sa position courante à la mort.
				ship.setVelocity(new Vector3d(3.0, 0.0, 0.0));
				helper.runAfterDelay(20, () -> {
					try {
						RespawnService.prepareRespawn(player);
						BlockPos moved = BlockPos.containing(ship.getTransform().toWorld(new Vec3(roomLocal.getX() + 0.5, roomLocal.getY() + 0.05,
							roomLocal.getZ() - 0.5)));
						helper.assertTrue(!moved.equals(expected), "le vaisseau a bougé");
						ServerPlayer.RespawnConfig config = player.getRespawnConfig();
						helper.assertTrue(config != null && config.forced() && config.respawnData().pos().equals(moved),
							"configuration sur la position courante : " + config + " au lieu de " + moved);
						ship.setVelocity(new Vector3d());
						respawned.setAttached(ModAttachments.RESPAWN_LINK, player.getAttached(ModAttachments.RESPAWN_LINK));
						RespawnService.afterRespawn(respawned);
						ShipAttachment attachment = ShipAttachable.of(respawned);
						Vec3 feet = new Vec3(roomLocal.getX() + 0.5, roomLocal.getY(), roomLocal.getZ() - 0.5);
						helper.assertTrue(attachment != null && attachment.shipId == ship.getId(), "joueur réapparu attaché au vaisseau");
						helper.assertTrue(attachment.feet.distanceTo(feet) < 1.0e-6, "pieds locaux : " + attachment.feet + " au lieu de " + feet);
					} finally {
						remove(helper, player, respawned);
						ship.discard();
					}
					helper.succeed();
				});
			} catch (RuntimeException | AssertionError e) {
				remove(helper, player, respawned);
				ship.discard();
				throw e;
			}
		});
	}

	/**
	 * Station de bord meulée entre la mort et la réapparition (vaisseau chargé) : pas de réapparition sur l'ancienne case ni
	 * d'attache ; lien et configuration forcée retirés, le joueur part du point d'apparition normal.
	 */
	@GameTest(maxTicks = 40, environment = "spacecraft-test:ship_gravity_off")
	public void groundShipStationSendsTheRespawnToTheWorldSpawn(GameTestHelper helper) {
		for (int x = 1; x <= 3; x++) {
			for (int z = 1; z <= 3; z++) {
				helper.setBlock(new BlockPos(x, 1, z), ModBlocks.LIGHT_ARMOR_BLOCK);
			}
		}
		BlockPos room = new BlockPos(2, 2, 3);
		helper.setBlock(room, ModBlocks.MEDICAL_ROOM.defaultBlockState().setValue(SEBlock.FACING, Direction.NORTH));
		battery(helper, new BlockPos(3, 2, 3));
		ShipOperationResult result = ShipAssembler.assemble(helper.getLevel(), helper.absolutePos(new BlockPos(1, 1, 1)));
		helper.assertTrue(result.success(), "assemblage refusé : " + result.message().getString());
		ShipEntity ship = result.ship();
		BlockPos roomLocal = GasGameTests.local(helper, ship, room);
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		ServerPlayer respawned = ShipAttachGameTests.survivalPlayer(helper);
		helper.runAfterDelay(3, () -> {
			try {
				MedicalRoomBlockEntity station = (MedicalRoomBlockEntity) ship.blockEntityHost().get(roomLocal);
				RespawnService.link(player, station);
				RespawnService.prepareRespawn(player);
				helper.assertTrue(player.hasAttached(ModAttachments.RESPAWN_LINK), "lien gardé à la mort (station présente)");
				// Meulée pendant l'écran de mort.
				ship.setBlockState(roomLocal, Blocks.AIR.defaultBlockState());
				respawned.setAttached(ModAttachments.RESPAWN_LINK, player.getAttached(ModAttachments.RESPAWN_LINK));
				respawned.setRespawnPosition(player.getRespawnConfig(), false);
				RespawnService.afterRespawn(respawned);
				helper.assertTrue(ShipAttachable.of(respawned) == null, "attaché au vaisseau sans station");
				helper.assertTrue(!respawned.hasAttached(ModAttachments.RESPAWN_LINK), "lien gardé sans station");
				helper.assertTrue(respawned.getRespawnConfig() == null, "configuration forcée gardée sans station");
			} finally {
				remove(helper, player, respawned);
				ship.discard();
			}
			helper.succeed();
		});
	}

	/**
	 * Registre des vaisseaux : mis à jour en vol, retiré quand le vaisseau est supprimé. Le bloc monte de 9 blocs : il est assemblé
	 * au-dessus du plafond de barrières (y = 10), qu'il heurtait depuis le sol de la zone.
	 */
	@GameTest(maxTicks = 80, environment = "spacecraft-test:ship_gravity_off")
	public void shipRegistryFollowsTheShip(GameTestHelper helper) {
		helper.setBlock(new BlockPos(1, 10, 1), ModBlocks.HEAVY_ARMOR_BLOCK);
		ShipOperationResult result = ShipAssembler.assemble(helper.getLevel(), helper.absolutePos(new BlockPos(1, 10, 1)));
		helper.assertTrue(result.success(), "assemblage refusé : " + result.message().getString());
		ShipEntity ship = result.ship();
		ShipRegistry registry = ShipRegistry.get(helper.getLevel().getServer());
		ship.setVelocity(new Vector3d(0.0, 4.0, 0.0));
		IntSupplier contacts = TopologyTests.worldContacts(helper, ship);
		helper.runAfterDelay(45, () -> {
			// Écart mesuré sur un vaisseau qui a volé sans rien toucher (arrêté contre le plafond, le registre le rattrapait sans peine).
			if (contacts.getAsInt() > 0) {
				ship.discard();
				helper.fail("vol libre attendu : " + contacts.getAsInt() + " contact(s) avec le monde pendant le vol");
			}
			ShipRegistry.Entry entry = registry.get(ship.getUUID());
			helper.assertTrue(entry != null, "vaisseau inscrit au registre");
			double gap = entry.position().distanceTo(new Vec3(ship.getTransform().position().x(), ship.getTransform().position().y(),
				ship.getTransform().position().z()));
			helper.assertTrue(gap < 4.0 * 1.1 + 1.0e-6, String.format(Locale.ROOT, "pose du registre à jour (écart %.2f bloc)", gap));
			helper.assertTrue(entry.dimension() == helper.getLevel().dimension(), "dimension");
			ship.discard();
			helper.assertTrue(registry.get(ship.getUUID()) == null, "retiré à la suppression");
			helper.succeed();
		});
	}
}
