package com.spacecraft.test.client;

import com.spacecraft.SpaceCraft;
import com.spacecraft.client.ship.ClientAttachment;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.content.blockentity.CargoContainerBlockEntity;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.content.blockentity.mech.JointBaseBlockEntity;
import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.registry.ModAttachments;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.ModItems;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.ShipSettings;
import com.spacecraft.ship.assembly.ShipDisassembler;
import com.spacecraft.ship.assembly.ShipOperationResult;
import com.spacecraft.ship.attach.ServerShipAttachments;
import com.spacecraft.ship.attach.ShipAttachable;
import com.spacecraft.ship.attach.ShipAttachment;
import com.spacecraft.ship.grid.ShipBlockEntityHost;
import com.spacecraft.ship.joint.JointHeads;
import com.spacecraft.space.orbit.ShipTransfer;
import com.spacecraft.survival.SuitStation;
import com.spacecraft.survival.respawn.RespawnLink;
import com.spacecraft.survival.respawn.RespawnService;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.fabricmc.fabric.api.entity.event.v1.ServerPlayerEvents;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.joml.Vector3d;
import org.jspecify.annotations.Nullable;

/**
 * Réapparition aux salles médicales en solo (P5, étape 10), captures dans build/run/clientGameTest/screenshots : dans le
 * monde (devant la station) ; à bord d'un vaisseau chargé (attaché au point d'arrivée) ; à bord d'un vaisseau
 * <em>déchargé</em> (joueur parti à 2000 blocs, vaisseau déchargé, mort) : le joueur réapparaît à sa position connue,
 * figé ({@code PENDING}) le temps que le vaisseau se charge, puis il est attaché ; enfin devant une salle médicale du monde
 * dont la batterie est sur la tête d'un piston, tout étant déchargé à la mort : la station se charge avant la tête, le lien reste.
 * Aussi (2026-12-23) : la base du point assemblée en vaisseau, puis reposée ; base déchargée alimentée par un panneau solaire seul.
 */
public class SurvivalRespawnClientGameTest implements FabricClientGameTest {
	/** Pont du vaisseau, au-dessus du sol plat : il flotte (gravité des vaisseaux coupée pendant le test). */
	static final int DECK_Y = -50;
	/** Abscisse où part le vaisseau pendant l'absence du joueur. */
	private static final int AWAY = 640;

	@Override
	public void runTest(ClientGameTestContext context) {
		if (!ClientTestFilter.enabled(this)) {
			return;
		}
		context.runOnClient(minecraft -> HudVisibility.hide(minecraft, false));
		boolean gravity = ShipSettings.gravityEnabled;
		try (TestSingleplayerContext world = context.worldBuilder().create()) {
			ShipSettings.gravityEnabled = false;
			TestServerContext server = world.getServer();
			world.getConnection().waitForChunksRender();
			prepare(context, server);

			worldRespawn(context, server, () -> world.getConnection().waitForChunksRender());
			convertedRespawn(context, server);
			solarRespawn(context, server, () -> world.getConnection().waitForChunksRender());
			buildShip(context, server);
			shipRespawn(context, server, "respawn_02_vaisseau");
			unloadedShipRespawn(context, server, () -> world.getConnection().waitForChunksRender());
			voyageRespawns(context, server, "respawn_solo");
			unloadedHeadRespawn(context, server, () -> world.getConnection().waitForChunksRender());
		} finally {
			ShipSettings.gravityEnabled = gravity;
		}
	}

	static void prepare(ClientGameTestContext context, TestServerContext server) {
		server.runCommand("time set noon");
		server.runCommand("weather clear");
		server.runCommand("gamerule advance_time false");
		server.runCommand("gamemode survival @a");
		server.runCommand("tp @a 0.5 -60 0.5 0 10");
		context.waitTicks(10);
	}

	// --- Monde -------------------------------------------------------------------------------------------

	private static void worldRespawn(ClientGameTestContext context, TestServerContext server, Runnable waitForChunks) {
		server.runCommand("setblock 4 -60 6 spacecraft:medical_room[facing=north]");
		server.runCommand("setblock 5 -60 6 spacecraft:battery[orientation=north_up]");
		context.waitTicks(3);
		server.runOnServer(s -> {
			ServerPlayer player = player(s);
			((BatteryBlockEntity) player.level().getBlockEntity(new BlockPos(5, -60, 6))).setStored(BlockDefinitions.BATTERY.capacityMWh());
		});
		context.waitTicks(3);
		String linked = server.computeOnServer(s -> {
			ServerPlayer player = player(s);
			String message = RespawnService.link(player, (SEBlockEntity) player.level().getBlockEntity(new BlockPos(4, -60, 6))).getString();
			return message + " ; configuration " + player.getRespawnConfig();
		});
		SpaceCraft.LOGGER.info("[RespawnTest] lien monde : {}", linked);
		// On meurt ailleurs.
		server.runCommand("tp @a 30.5 -60 30.5");
		context.waitTicks(10);
		dieAndRespawn(context, server);
		Vec3 position = context.computeOnClient(minecraft -> minecraft.player.position());
		SpaceCraft.LOGGER.info("[RespawnTest] réapparu dans le monde en {}", position);
		if (Math.abs(position.x - 4.5) > 0.01 || Math.abs(position.z - 5.5) > 0.01 || position.y < -60.01 || position.y > -59.8) {
			throw new AssertionError("Réapparition devant la salle médicale attendue en (4.5, -60, 5.5) : " + position);
		}
		context.runOnClient(minecraft -> {
			minecraft.player.setYRot(0.0F);
			minecraft.player.setXRot(20.0F);
		});
		context.waitTicks(10);
		waitForChunks.run();
		Shots.take(context, "respawn_01_monde");
	}

	/** La base du point de réapparition est assemblée en vaisseau, puis reposée : on réapparaît devant la même salle à chaque fois. */
	private static void convertedRespawn(ClientGameTestContext context, TestServerContext server) {
		server.runCommand("spacecraft ship assemble 4 -60 6");
		context.waitTicks(10);
		server.runCommand("tp @a 20.5 -60 0.5");
		context.waitTicks(10);
		dieAndRespawn(context, server);
		// Pas de plancher à bord : on arrive sur l'herbe devant la salle, sans rester attaché au vaisseau.
		checkWorldArrival(context, server, 4.5, 5.5, "base assemblée");
		RespawnLink aboard = server.computeOnServer(s -> player(s).getAttached(ModAttachments.RESPAWN_LINK));
		if (aboard.kind() != RespawnLink.Kind.SHIP) {
			throw new AssertionError("Le lien devait suivre la base assemblée : " + aboard);
		}
		Shots.take(context, "respawn_06_base_assemblee");
		server.runCommand("tp @a 30.5 -60 30.5");
		context.waitTicks(10);
		server.runOnServer(s -> {
			ShipOperationResult result = ShipDisassembler.disassemble(ShipManager.get(player(s).level()).ships().iterator().next());
			if (!result.success()) {
				throw new AssertionError("Désassemblage refusé : " + result.message().getString());
			}
		});
		context.waitTicks(10);
		dieAndRespawn(context, server);
		checkWorldArrival(context, server, 4.5, 5.5, "base reposée");
	}

	/** Base alimentée par un panneau solaire seul, déchargée à la mort : le panneau n'a pas encore été tické à la réapparition. */
	private static void solarRespawn(ClientGameTestContext context, TestServerContext server, Runnable waitForChunks) {
		BlockPos room = new BlockPos(20, -60, 6);
		server.runCommand("setblock 20 -60 6 spacecraft:medical_room[facing=north]");
		server.runCommand("setblock 21 -60 6 spacecraft:solar_panel");
		context.waitTicks(30);
		server.runOnServer(s -> RespawnService.link(player(s), (SEBlockEntity) player(s).level().getBlockEntity(room)));
		server.runCommand("tp @a 2000.5 -60 0.5");
		for (int waited = 0; server.computeOnServer(s -> player(s).level().isLoaded(room)); waited += 20) {
			if (waited > 2400) {
				throw new AssertionError("La base solaire ne s'est pas déchargée");
			}
			context.waitTicks(20);
		}
		waitForChunks.run();
		dieAndRespawn(context, server);
		checkWorldArrival(context, server, 20.5, 5.5, "base solaire déchargée");
		waitForChunks.run();
	}

	private static void checkWorldArrival(ClientGameTestContext context, TestServerContext server, double x, double z, String label) {
		Vec3 position = context.computeOnClient(minecraft -> minecraft.player.position());
		boolean linked = server.computeOnServer(s -> player(s).hasAttached(ModAttachments.RESPAWN_LINK));
		SpaceCraft.LOGGER.info("[RespawnTest] {} : réapparu en {}, lien gardé {}, attaché {}", label, position, linked,
			context.computeOnClient(minecraft -> ShipAttachable.isAttached(minecraft.player)));
		if (!linked || Math.abs(position.x - x) > 0.01 || Math.abs(position.z - z) > 0.01) {
			throw new AssertionError(label + " : réapparu en " + position + " au lieu de (" + x + ", -60, " + z + "), lien gardé " + linked);
		}
	}

	static void dieAndRespawn(ClientGameTestContext context, TestServerContext server) {
		server.runCommand("kill @a");
		context.waitFor(minecraft -> minecraft.player != null && minecraft.player.isDeadOrDying(), 100);
		context.waitTicks(25);
		context.runOnClient(minecraft -> minecraft.player.respawn());
		context.waitFor(minecraft -> minecraft.player != null && minecraft.player.isAlive(), 200);
		context.runOnClient(minecraft -> minecraft.gui.setScreen(null));
		context.waitTicks(10);
	}

	// --- Vaisseau ----------------------------------------------------------------------------------------

	/** Pont 5×5, salle médicale face au nord (on réapparaît devant elle, sur le pont), batterie chargée, assemblé. */
	static void buildShip(ClientGameTestContext context, TestServerContext server) {
		server.runCommand(String.format(Locale.ROOT, "fill -2 %d -2 2 %d 2 spacecraft:heavy_armor_block", DECK_Y, DECK_Y));
		server.runCommand(String.format(Locale.ROOT, "setblock 0 %d 2 spacecraft:medical_room[facing=north]", DECK_Y + 1));
		server.runCommand(String.format(Locale.ROOT, "setblock 1 %d 2 spacecraft:battery[orientation=north_up]", DECK_Y + 1));
		context.waitTicks(3);
		server.runOnServer(s -> ((BatteryBlockEntity) player(s).level().getBlockEntity(new BlockPos(1, DECK_Y + 1, 2)))
			.setStored(BlockDefinitions.BATTERY.capacityMWh()));
		server.runCommand(String.format(Locale.ROOT, "spacecraft ship assemble 0 %d 0", DECK_Y));
		context.waitTicks(10);
		server.runOnServer(s -> {
			ShipEntity ship = ShipManager.get(player(s).level()).ships().iterator().next();
			ShipBlockEntityHost host = ship.blockEntityHost();
			BlockPos room = BlockPos.containing(ship.getTransform().toLocal(new Vec3(0.5, DECK_Y + 1.5, 2.5)));
			RespawnService.link(player(s), host.get(room));
		});
		String link = server.computeOnServer(s -> String.valueOf(player(s).getAttached(ModAttachments.RESPAWN_LINK)));
		SpaceCraft.LOGGER.info("[RespawnTest] lien vaisseau : {}", link);
	}

	/** Mort puis réapparition : attaché au vaisseau, pieds au point d'arrivée, côté client comme côté serveur. */
	static void shipRespawn(ClientGameTestContext context, TestServerContext server, String shot) {
		server.runCommand("tp @a 20.5 -60 0.5");
		context.waitTicks(10);
		dieAndRespawn(context, server);
		context.waitFor(minecraft -> ShipAttachable.isAttached(minecraft.player), 200);
		checkArrival(context, server, shot);
	}

	private static void checkArrival(ClientGameTestContext context, TestServerContext server, String shot) {
		ShipAttachment client = context.computeOnClient(minecraft -> ShipAttachable.of(minecraft.player));
		RespawnLink link = server.computeOnServer(s -> player(s).getAttached(ModAttachments.RESPAWN_LINK));
		boolean serverAttached = server.computeOnServer(s -> ShipAttachable.isAttached(player(s)));
		Vec3 expected = new Vec3(link.arrival().getX() + 0.5, link.arrival().getY(), link.arrival().getZ() + 0.5);
		SpaceCraft.LOGGER.info("[RespawnTest] réapparu à bord : pieds locaux client {}, attendu {}, attaché serveur {}", client.feet, expected,
			serverAttached);
		if (!serverAttached || client.feet.distanceTo(expected) > 0.05) {
			throw new AssertionError("Réapparition à bord : pieds " + client.feet + " au lieu de " + expected + ", serveur attaché " + serverAttached);
		}
		context.waitTicks(10);
		Shots.take(context, shot);
	}

	/**
	 * Le vaisseau du lien voyage : parti à 640 blocs, tourné et en vol pendant que le joueur meurt au point de départ ; puis mort à bord
	 * en plein vol ; puis passé dans le Nether, le joueur mort dans l'Overworld. À chaque fois, réapparition à bord.
	 */
	static void voyageRespawns(ClientGameTestContext context, TestServerContext server, String shot) {
		server.runCommand("tp @a 20.5 -60 0.5");
		context.waitTicks(20);
		UUID ship = server.computeOnServer(s -> player(s).getAttached(ModAttachments.RESPAWN_LINK).ship().orElseThrow());
		forceChunks(context, server, Level.OVERWORLD, true);
		server.runOnServer(s -> {
			ShipEntity moving = find(s, ship);
			moving.teleportPose(new Vector3d(AWAY, 120.0, 0.5), new Quaterniond().rotationY(Math.PI / 2.0));
			moving.setVelocity(new Vector3d(20.0, 0.0, 0.0));
		});
		context.waitTicks(20);
		forceChunks(context, server, Level.OVERWORLD, false);
		voyage(context, server, ship, "parti loin, en vol", shot + "_voyage_1_loin");

		server.runOnServer(s -> find(s, ship).setVelocity(new Vector3d(20.0, 0.0, 0.0)));
		context.waitTicks(10);
		voyage(context, server, ship, "mort à bord, en vol", shot + "_voyage_2_a_bord");

		server.runCommand("tp @a 20.5 -60 0.5");
		context.waitTicks(20);
		// Le vaisseau a pu se décharger avec le départ du joueur : rappelé près de lui avant de changer de dimension.
		forceChunks(context, server, Level.OVERWORLD, true);
		forceChunks(context, server, Level.NETHER, true);
		for (int waited = 0; server.computeOnServer(s -> find(s, ship) == null); waited++) {
			if (waited > 400) {
				throw new AssertionError("Vaisseau introuvable avant le passage dans le Nether");
			}
			context.waitTick();
		}
		boolean moved = server.computeOnServer(s -> ShipTransfer.transfer(find(s, ship), s.getLevel(Level.NETHER), new Vec3(AWAY, 200.0, 0.5), null) != null);
		if (!moved) {
			throw new AssertionError("Passage dans le Nether refusé");
		}
		context.waitTicks(20);
		forceChunks(context, server, Level.NETHER, false);
		forceChunks(context, server, Level.OVERWORLD, false);
		voyage(context, server, ship, "passé dans le Nether", shot + "_voyage_3_nether");
	}

	private static void voyage(ClientGameTestContext context, TestServerContext server, UUID ship, String label, String shot) {
		dieAndRespawn(context, server);
		int ticks = 0;
		while (!context.computeOnClient(minecraft -> ShipAttachable.isAttached(minecraft.player))
			|| !server.computeOnServer(s -> ShipAttachable.isAttached(player(s)))) {
			if (++ticks > RespawnService.SHIP_RESTORE_TIMEOUT) {
				throw new AssertionError(label + " : pas à bord ; " + server.computeOnServer(s -> player(s).position() + " dans "
					+ player(s).level().dimension().identifier() + ", lien " + player(s).getAttached(ModAttachments.RESPAWN_LINK) + ", vaisseau " + find(s, ship)));
			}
			context.waitTick();
		}
		String where = server.computeOnServer(s -> {
			ShipEntity aboard = find(s, ship);
			ServerPlayer player = player(s);
			if (aboard == null || ShipAttachable.of(player).shipId != aboard.getId() || player.level() != aboard.level()
				|| player.position().distanceTo(aboard.position()) > 12.0) {
				throw new AssertionError(label + " : joueur en " + player.position() + ", vaisseau " + aboard);
			}
			return player.position() + " dans " + player.level().dimension().identifier();
		});
		SpaceCraft.LOGGER.info("[RespawnTest] voyage, {} : à bord après {} ticks, en {}", label, ticks, where);
		checkArrival(context, server, shot);
	}

	/** Garde chargés (ou relâche) les chunks autour du point où va le vaisseau, et attend qu'ils soient prêts. */
	private static void forceChunks(ClientGameTestContext context, TestServerContext server, ResourceKey<Level> dimension, boolean force) {
		server.runOnServer(s -> {
			for (int x = -2; x <= 2 + AWAY / 32; x++) {
				for (int z = -2; z <= 2; z++) {
					s.getLevel(dimension).setChunkForced((AWAY >> 4) + x, z, force);
				}
			}
		});
		for (int waited = 0; force && !server.computeOnServer(s -> s.getLevel(dimension).isPositionEntityTicking(new BlockPos(AWAY, 120, 0))); waited++) {
			if (waited > 2400) {
				throw new AssertionError("Chunks d'arrivée du vaisseau pas prêts dans " + dimension.identifier());
			}
			context.waitTick();
		}
	}

	private static @Nullable ShipEntity find(MinecraftServer server, UUID ship) {
		for (ServerLevel level : server.getAllLevels()) {
			if (level.getEntity(ship) instanceof ShipEntity found && !found.isRemoved()) {
				return found;
			}
		}
		return null;
	}

	/** Joueur parti à 2000 blocs, vaisseau déchargé, mort : figé à la réapparition, puis attaché quand le vaisseau est chargé. */
	private static void unloadedShipRespawn(ClientGameTestContext context, TestServerContext server, Runnable waitForChunks) {
		server.runCommand("tp @a 2000.5 -60 0.5");
		int waited = 0;
		while (server.computeOnServer(s -> ShipManager.get(player(s).level()).size() > 0)) {
			context.waitTicks(20);
			waited += 20;
			if (waited > 2400) {
				throw new AssertionError("Le vaisseau ne s'est pas déchargé");
			}
		}
		SpaceCraft.LOGGER.info("[RespawnTest] vaisseau déchargé après {} ticks", waited);
		waitForChunks.run();
		int restores = context.computeOnClient(minecraft -> ClientAttachment.restoresReceived);
		server.runCommand("kill @a");
		context.waitFor(minecraft -> minecraft.player != null && minecraft.player.isDeadOrDying(), 100);
		context.waitTicks(25);
		context.runOnClient(minecraft -> minecraft.player.respawn());
		context.waitFor(minecraft -> minecraft.player != null && minecraft.player.isAlive(), 200);
		context.runOnClient(minecraft -> minecraft.gui.setScreen(null));
		boolean pending = context.computeOnClient(minecraft -> ClientAttachment.isFrozen());
		Shots.take(context, "respawn_03_vaisseau_decharge_attente");
		int ticks = 0;
		for (; ticks < RespawnService.SHIP_RESTORE_TIMEOUT; ticks++) {
			pending |= context.computeOnClient(minecraft -> ClientAttachment.isFrozen());
			if (server.computeOnServer(s -> ShipAttachable.isAttached(player(s)))
				&& context.computeOnClient(minecraft -> ShipAttachable.isAttached(minecraft.player))) {
				break;
			}
			context.waitTick();
		}
		// Le client a reçu la restauration en attente (figé), même si le vaisseau s'est chargé dans le même tick.
		pending |= context.computeOnClient(minecraft -> ClientAttachment.restoresReceived) > restores;
		boolean restorePending = server.computeOnServer(s -> ServerShipAttachments.isRestorePending(player(s)));
		SpaceCraft.LOGGER.info("[RespawnTest] vaisseau déchargé : figé {}, attaché après {} ticks (restauration en cours {})", pending, ticks, restorePending);
		if (!pending || ticks >= RespawnService.SHIP_RESTORE_TIMEOUT) {
			throw new AssertionError("Réapparition à bord d'un vaisseau déchargé : figé " + pending + ", attaché après " + ticks + " ticks");
		}
		waitForChunks.run();
		checkArrival(context, server, "respawn_04_vaisseau_decharge_attache");
	}

	/**
	 * Salle médicale du monde alimentée par la batterie d'une tête de piston ; joueur mort à 2000 blocs, base et tête déchargées. À la
	 * réapparition, le chunk de la station vient de se charger, pas encore la tête : le lien ne doit pas être effacé. Une fois la
	 * tête chargée, la station est alimentée.
	 */
	private static void unloadedHeadRespawn(ClientGameTestContext context, TestServerContext server, Runnable waitForChunks) {
		BlockPos base = new BlockPos(12, -60, 7);
		BlockPos room = new BlockPos(12, -60, 6);
		server.runCommand("tp @a 9.5 -60 0.5 0 10");
		context.waitTicks(20);
		server.runCommand("setblock 12 -60 7 spacecraft:piston[facing=up]");
		server.runCommand("setblock 11 -60 7 spacecraft:small_cargo_container");
		server.runCommand("setblock 13 -60 7 spacecraft:battery[orientation=north_up]");
		server.runCommand("setblock 12 -60 6 spacecraft:medical_room[facing=north]");
		context.waitTicks(3);
		server.runOnServer(s -> {
			ServerLevel level = player(s).level();
			((BatteryBlockEntity) level.getBlockEntity(base.east())).setStored(BlockDefinitions.BATTERY.capacityMWh());
			((CargoContainerBlockEntity) level.getBlockEntity(base.west())).setItem(0, new ItemStack(ModItems.STEEL_PLATE, 1));
		});
		for (int waited = 0; server.computeOnServer(s -> head(s, base) == null); waited++) {
			if (waited > 200) {
				throw new AssertionError("La tête du piston n'est pas apparue");
			}
			context.waitTick();
		}
		server.runOnServer(s -> head(s, base).setBlockState(new BlockPos(0, 1, 0), ModBlocks.BATTERY.defaultBlockState()));
		context.waitTicks(5);
		server.runOnServer(s -> {
			ServerLevel level = player(s).level();
			((BatteryBlockEntity) level.getBlockEntity(base.east())).setStored(0.0);
			((BatteryBlockEntity) head(s, base).blockEntityHost().get(new BlockPos(0, 1, 0))).setStored(BlockDefinitions.BATTERY.capacityMWh());
			RespawnService.link(player(s), (SEBlockEntity) level.getBlockEntity(room));
		});
		context.waitTicks(5);
		server.runCommand("tp @a 2000.5 -60 0.5");
		for (int waited = 0; server.computeOnServer(s -> player(s).level().isLoaded(room) || ShipManager.get(player(s).level()).size() > 0); waited += 20) {
			if (waited > 2400) {
				throw new AssertionError("La base et la tête ne se sont pas déchargées");
			}
			context.waitTicks(20);
		}
		waitForChunks.run();
		// Phase par défaut : avant le contrôle de la station par RespawnService, dans le même appel.
		AtomicReference<Boolean> headLoaded = new AtomicReference<>();
		ServerPlayerEvents.AFTER_RESPAWN.register((oldPlayer, newPlayer, alive) -> headLoaded.compareAndSet(null,
			head(newPlayer.level().getServer(), base) != null));
		dieAndRespawn(context, server);
		if (!Boolean.FALSE.equals(headLoaded.get())) {
			throw new AssertionError("La tête devait être déchargée au moment de la réapparition : chargée " + headLoaded.get());
		}
		Vec3 position = context.computeOnClient(minecraft -> minecraft.player.position());
		boolean linked = server.computeOnServer(s -> player(s).hasAttached(ModAttachments.RESPAWN_LINK));
		SpaceCraft.LOGGER.info("[RespawnTest] tête déchargée : réapparu en {}, lien gardé {}", position, linked);
		if (!linked || Math.abs(position.x - 12.5) > 0.01 || Math.abs(position.z - 5.5) > 0.01) {
			throw new AssertionError("Réapparition devant la station de la tête déchargée attendue en (12.5, -60, 5.5) : " + position + ", lien gardé " + linked);
		}
		for (int waited = 0; !server.computeOnServer(s -> {
			SEBlockEntity station = (SEBlockEntity) player(s).level().getBlockEntity(room);
			return station.gridContext() != null && SuitStation.powered(station.gridContext(), room);
		}); waited++) {
			if (waited > 400) {
				throw new AssertionError("Station pas alimentée par la tête rechargée");
			}
			context.waitTick();
		}
		waitForChunks.run();
		Shots.take(context, "respawn_05_tete_dechargee");
	}

	/** Vaisseau chargé de la tête liée à la base du monde en {@code base}, ou null. */
	private static ShipEntity head(MinecraftServer server, BlockPos base) {
		ServerLevel level = player(server).level();
		UUID head = level.getBlockEntity(base) instanceof JointBaseBlockEntity joint ? JointHeads.headShip(joint) : null;
		return head != null && level.getEntity(head) instanceof ShipEntity ship ? ship : null;
	}

	static ServerPlayer player(MinecraftServer server) {
		return server.getPlayerList().getPlayers().getFirst();
	}
}
