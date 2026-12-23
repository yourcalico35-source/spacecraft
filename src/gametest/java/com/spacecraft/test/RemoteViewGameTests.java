package com.spacecraft.test;

import com.spacecraft.SpaceCraft;
import com.spacecraft.combat.WeaponService;
import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.content.blockentity.comms.TransmitterBlockEntity;
import com.spacecraft.content.blockentity.ship.RemoteControlBlockEntity;
import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.gps.GpsEntry;
import com.spacecraft.gps.GpsRegistry;
import com.spacecraft.gps.GpsService;
import com.spacecraft.gps.TransmitterKind;
import com.spacecraft.logic.ButtonLabels;
import com.spacecraft.logic.RateLimits;
import com.spacecraft.mixin.ChunkMapAccessor;
import com.spacecraft.mixin.ChunkMapTrackedEntityAccessor;
import com.spacecraft.network.RemoteServerHandlers;
import com.spacecraft.network.payload.ButtonLabelsPayload;
import com.spacecraft.network.payload.GpsMarkersPayload;
import com.spacecraft.network.payload.RemoteListPayload;
import com.spacecraft.network.payload.RemoteRequestPayload;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.remote.AntennaLink;
import com.spacecraft.remote.RemoteCandidates;
import com.spacecraft.remote.RemoteEnd;
import com.spacecraft.remote.RemotePreload;
import com.spacecraft.remote.RemoteRules;
import com.spacecraft.remote.RemoteSession;
import com.spacecraft.remote.RemoteSessions;
import com.spacecraft.remote.RemoteSettings;
import com.spacecraft.remote.RemoteView;
import com.spacecraft.remote.ViewAnchor;
import com.spacecraft.ship.SharedTickets;
import com.spacecraft.ship.ShipChunkTicket;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipOwnership;
import com.spacecraft.ship.ShipRegistry;
import com.spacecraft.ship.dock.DockingService;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.test.RemoteControlGameTests.Drone;
import com.spacecraft.test.TestPlayers.Probe;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientboundBlockDestructionPacket;
import net.minecraft.network.protocol.game.ClientboundExplodePacket;
import net.minecraft.network.protocol.game.ClientboundForgetLevelChunkPacket;
import net.minecraft.network.protocol.game.ClientboundLevelParticlesPacket;
import net.minecraft.network.protocol.game.ClientboundRemoveEntitiesPacket;
import net.minecraft.network.protocol.game.ClientboundSetChunkCacheCenterPacket;
import net.minecraft.network.protocol.game.ClientboundSoundPacket;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ChunkTrackingView;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.portal.TeleportTransition;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3d;
import org.jspecify.annotations.Nullable;

/**
 * Vue déportée côté serveur (REMOTE_CONTROL_DESIGN, lot 3) : pendant une session, vanilla suit pour le pilote les chunks et les
 * entités autour de la commande à distance du drone, à 256 blocs de son corps ; le corps garde son ticket, sa monture et le reste.
 *
 * <p>Le joueur de test n'a pas de vrai client : sa connexion n'est pas tiquée. Chaque test fait donc ce que ferait le client à
 * chaque tick ({@link #client}) : envoi des chunks en attente ({@code PlayerChunkSender#sendNextChunks}, que les mixins de la vue
 * réordonnent), accusé de réception du lot, et, hors session, paquets de position (le corps immobile, {@code ChunkMap#move}).
 * Pendant la session, aucun paquet de position : les entités sont réévaluées par la vue elle-même.
 */
public class RemoteViewGameTests {
	/** Lot de la vue déportée : gravité coupée, distance de vue du serveur 8. */
	static final String VIEW = "spacecraft-test:remote_view";
	/** Repli {@code remote.far_view = 0} ; lot seul. */
	static final String FAR_VIEW_OFF = "spacecraft-test:remote_far_view_off";
	/** Drone commandé qui quitte la zone simulée : lot seul, le test règle {@code remote.far_view} lui-même. */
	static final String UNSIMULATED = "spacecraft-test:remote_unsimulated";
	/** Préparation d'un drone : lot seul, protection coupée, vaisseau inoccupé qui rend ses chunks après 20 ticks. */
	static final String PRELOAD = "spacecraft-test:remote_preload";
	/** Origine d'un drone lointain : 256 blocs (16 chunks) au nord de la zone, 40 blocs plus haut. */
	static final BlockPos FAR = new BlockPos(0, 40, -256);
	/** Centre de la dalle d'un drone lointain : la zone retenue est centrée sur lui (seul ce chunk tique ses entités). */
	static final BlockPos FAR_CENTER = FAR.offset(2, 0, 2);
	/**
	 * Origine du drone lointain que le test de préparation décharge pour de bon : 1 024 blocs à l'ouest, hors de la grille des tests, sur
	 * sa voie ({@code CameraLinkGameTests#farLane}). Le serveur de test pose 8 zones par rangée vers l'est, rangées vers le sud, sans rien
	 * nettoyer entre les lots : à 256 blocs au nord ({@link #FAR}), une campagne complète tombe sur les rangées des autres lots et sur
	 * leurs tickets, et le chunk du drone ne se décharge pas toujours (test intermittent). L'antenne du drone (2 000 m) couvre encore le
	 * corps.
	 */
	static final BlockPos LONE_FAR = CameraLinkGameTests.farLane(CameraLinkGameTests.LANE_REMOTE_PRELOAD);

	/**
	 * Zone lointaine retenue par le test (tickets de simulation et de chargement des vaisseaux, partagés : deux tests voisins
	 * peuvent tenir le même chunk), renouvelée à chaque tick jusqu'à {@link #release}.
	 */
	static final class Hold {
		final ServerLevel level;
		final ChunkPos chunk;
		boolean held = true;
		boolean simulation = true;

		Hold(GameTestHelper helper, BlockPos relative) {
			level = helper.getLevel();
			chunk = ChunkPos.containing(helper.absolutePos(relative));
			SharedTickets.acquire(level, ShipChunkTicket.SIMULATION, chunk, ShipChunkTicket.SIMULATION_RADIUS);
			SharedTickets.acquire(level, ShipChunkTicket.LOADING, chunk, ShipChunkTicket.MIN_LOAD_RADIUS);
			// Rendue aussi si le test échoue avant de la rendre (revue du lot 6, M-15).
			TestCleanups.always(helper, this::release);
		}

		void tick() {
			if (held && level.getGameTime() % 20 == 0) {
				if (simulation) {
					SharedTickets.refresh(level, ShipChunkTicket.SIMULATION, chunk, ShipChunkTicket.SIMULATION_RADIUS);
				}
				SharedTickets.refresh(level, ShipChunkTicket.LOADING, chunk, ShipChunkTicket.MIN_LOAD_RADIUS);
			}
		}

		boolean ready() {
			return level.isPositionEntityTicking(chunk.getMiddleBlockPosition(level.getSeaLevel()));
		}

		/** Simulation rendue, chargement gardé : le drone reste chargé mais ne tique plus (son propre ticket rendu). */
		void releaseSimulation() {
			if (held && simulation) {
				simulation = false;
				SharedTickets.release(level, ShipChunkTicket.SIMULATION, chunk, ShipChunkTicket.SIMULATION_RADIUS);
			}
		}

		/** Simulation reprise après {@link #releaseSimulation} (revue du lot 6B, BL-1 : station figée qui repart). */
		void resumeSimulation() {
			if (held && !simulation) {
				simulation = true;
				SharedTickets.acquire(level, ShipChunkTicket.SIMULATION, chunk, ShipChunkTicket.SIMULATION_RADIUS);
			}
		}

		void release() {
			releaseSimulation();
			if (held) {
				held = false;
				SharedTickets.release(level, ShipChunkTicket.LOADING, chunk, ShipChunkTicket.MIN_LOAD_RADIUS);
			}
		}
	}

	/** Client simulé du joueur à ce tick : chunks envoyés et acquittés ; paquet de position seulement hors session. */
	static void client(ServerPlayer player) {
		if (player.isRemoved() || player.hasDisconnected()) {
			return;
		}
		player.connection.chunkSender.sendNextChunks(player);
		player.connection.chunkSender.onChunkBatchReceivedByClient(64.0F);
		if (!RemoteView.hasView(player)) {
			player.level().getChunkSource().move(player);
		}
	}

	/**
	 * Comme {@link #client}, sans {@code ChunkMap#move} : chunks envoyés et acquittés seulement, comme un client immobile, qui ne
	 * déclenche pas de recentrage à chaque tick (revue du lot 3, M-h : {@link #client} le force et masquerait le délai réel du retour).
	 */
	static void chunksOnly(ServerPlayer player) {
		if (player.isRemoved() || player.hasDisconnected()) {
			return;
		}
		player.connection.chunkSender.sendNextChunks(player);
		player.connection.chunkSender.onChunkBatchReceivedByClient(64.0F);
	}

	/** Centre du suivi des chunks du joueur, ou null (pas de suivi). */
	static @Nullable ChunkPos center(ServerPlayer player) {
		return player.getChunkTrackingView() instanceof ChunkTrackingView.Positioned positioned ? positioned.center() : null;
	}

	/** Chunk de la commande à distance du drone (l'œil de la vue). */
	static ChunkPos eyeChunk(Drone drone) {
		return ChunkPos.containing(BlockPos.containing(eye(drone)));
	}

	static Vec3 eye(Drone drone) {
		return drone.ship().getTransform().toWorld(Vec3.atCenterOf(drone.control()));
	}

	/** Le joueur voit-il l'entité (suivie par vanilla pour sa connexion) ? */
	static boolean tracks(ServerPlayer player, Entity entity) {
		Object tracked = ((ChunkMapAccessor) player.level().getChunkSource().chunkMap).spacecraft$entityMap().get(entity.getId());
		return tracked != null && ((ChunkMapTrackedEntityAccessor) tracked).spacecraft$seenBy().contains(player.connection);
	}

	/** Repère immobile (support d'armure sans gravité) en {@code relative}. */
	static ArmorStand marker(GameTestHelper helper, BlockPos relative) {
		ArmorStand stand = EntityTypes.ARMOR_STAND.create(helper.getLevel(), EntitySpawnReason.COMMAND);
		if (stand == null) {
			throw helper.assertionException("support d'armure non créé");
		}
		Vec3 at = Vec3.atBottomCenterOf(helper.absolutePos(relative));
		stand.snapTo(at.x, at.y, at.z, 0.0F, 0.0F);
		stand.setNoGravity(true);
		helper.getLevel().addFreshEntity(stand);
		return stand;
	}

	/** Distance de vue demandée par le client du joueur. */
	static void requestViewDistance(ServerPlayer player, int chunks) {
		ClientInformation info = player.clientInformation();
		player.updateOptions(new ClientInformation(info.language(), chunks, info.chatVisibility(), info.chatColors(), info.modelCustomisation(),
			info.mainHand(), info.textFilteringEnabled(), info.allowsListing(), info.particleStatus()));
	}

	/**
	 * Le suivi du pilote se recentre sur le drone à la prise en main (chunk de sa commande à distance, à 256 blocs du corps), y reste
	 * au fil des ticks ({@code ChunkMap#tick} le recalcule à chaque tick), puis revient au corps quand il rend la main. Le centre
	 * revient au tick même ({@code RemoteView#refresh}) ; à pied, les chunks du corps arrivent ensuite au rythme de l'envoi vanilla,
	 * comme après une téléportation (délai mesuré sans recentrage forcé : {@link #bodyReturnsOnFootLikeAStillClient}).
	 */
	@GameTest(environment = VIEW, maxTicks = 200)
	public void trackingCentersOnDrone(GameTestHelper helper) {
		Probe pilot = RemoteControlGameTests.pilot(helper, GameType.SURVIVAL, "view", false);
		Hold hold = new Hold(helper, FAR_CENTER);
		Drone[] drone = new Drone[1];
		helper.onEachTick(() -> {
			hold.tick();
			client(pilot);
		});
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(hold.ready(), "zone du drone pas encore chargée"))
			.thenExecute(() -> drone[0] = RemoteControlGameTests.slab(helper, FAR, pilot, storage -> { }))
			.thenWaitUntil(() -> helper.assertTrue(drone[0].ready(helper), "drone prêt"))
			.thenExecute(() -> {
				helper.assertValueEqual(center(pilot), pilot.chunkPosition(), "suivi centré sur le corps avant la session");
				helper.assertTrue(!eyeChunk(drone[0]).equals(pilot.chunkPosition()), "drone loin du corps");
				helper.assertTrue(RemoteControlGameTests.take(pilot, drone[0]), "prise en main");
				helper.assertTrue(RemoteView.hasView(pilot), "vue déportée ouverte");
				helper.assertValueEqual(center(pilot), eyeChunk(drone[0]), "suivi centré sur le drone dès la prise en main");
			})
			.thenExecuteAfter(5, () -> helper.assertValueEqual(center(pilot), eyeChunk(drone[0]), "suivi toujours centré sur le drone"))
			.thenExecute(() -> {
				helper.assertTrue(RemoteControlGameTests.release(pilot), "main rendue");
				helper.assertTrue(!RemoteView.hasView(pilot), "vue fermée");
				helper.assertValueEqual(center(pilot), pilot.chunkPosition(), "suivi revenu au corps");
			})
			.thenExecuteAfter(2, () -> {
				helper.assertValueEqual(center(pilot), pilot.chunkPosition(), "suivi resté sur le corps");
				hold.release();
				RemoteControlGameTests.cleanup(helper, List.of(pilot), drone[0].ship());
			})
			.thenSucceed();
	}

	/**
	 * Entités : pendant la session, un repère près du drone est vu par le pilote (réévalué par la vue quand ses chunks arrivent,
	 * sans paquet de position), un repère près du corps ne l'est plus ; la main rendue, l'inverse.
	 */
	@GameTest(environment = VIEW, maxTicks = 300)
	public void droneSurroundingsTrackedBodySurroundingsDropped(GameTestHelper helper) {
		Probe pilot = RemoteControlGameTests.pilot(helper, GameType.SURVIVAL, "track", false);
		Hold hold = new Hold(helper, FAR_CENTER);
		Drone[] drone = new Drone[1];
		ArmorStand nearBody = marker(helper, RemoteControlGameTests.FEET.offset(2, 0, 0));
		ArmorStand[] nearDrone = new ArmorStand[1];
		helper.onEachTick(() -> {
			hold.tick();
			client(pilot);
		});
		Runnable cleanup = () -> {
			hold.release();
			nearBody.discard();
			if (nearDrone[0] != null) {
				nearDrone[0].discard();
			}
			RemoteControlGameTests.cleanup(helper, List.of(pilot), drone[0] == null ? new ShipEntity[0] : new ShipEntity[] {drone[0].ship()});
		};
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(hold.ready(), "zone du drone pas encore chargée"))
			.thenExecute(() -> {
				drone[0] = RemoteControlGameTests.slab(helper, FAR, pilot, storage -> { });
				nearDrone[0] = marker(helper, FAR.offset(2, 3, 2));
			})
			.thenWaitUntil(() -> helper.assertTrue(drone[0].ready(helper) && tracks(pilot, nearBody), "drone prêt, repère du corps vu"))
			.thenExecute(() -> {
				helper.assertTrue(!tracks(pilot, nearDrone[0]), "repère du drone pas vu depuis le corps");
				helper.assertTrue(RemoteControlGameTests.take(pilot, drone[0]), "prise en main");
			})
			.thenWaitUntil(() -> helper.assertTrue(tracks(pilot, nearDrone[0]), "repère du drone pas encore vu"))
			.thenExecute(() -> {
				helper.assertTrue(!tracks(pilot, nearBody), "repère du corps lâché pendant la session");
				helper.assertTrue(tracks(pilot, drone[0].ship()), "drone vu pendant la session");
				helper.assertTrue(RemoteControlGameTests.release(pilot), "main rendue");
			})
			.thenWaitUntil(() -> helper.assertTrue(tracks(pilot, nearBody), "repère du corps pas encore revu"))
			.thenExecute(() -> {
				try {
					helper.assertTrue(!tracks(pilot, nearDrone[0]), "repère du drone lâché après la session");
				} finally {
					cleanup.run();
				}
			})
			.thenSucceed();
	}

	/**
	 * Le vaisseau où le corps est assis reste suivi depuis le corps pendant la session (sinon le client le décrocherait de son poste) ;
	 * la session continue.
	 */
	@GameTest(environment = VIEW, maxTicks = 300)
	public void riddenShipStaysTracked(GameTestHelper helper) {
		Probe pilot = RemoteControlGameTests.pilot(helper, GameType.SURVIVAL, "ridden", false);
		Hold hold = new Hold(helper, FAR_CENTER);
		Drone carrier = RemoteControlGameTests.slab(helper, pilot);
		Drone[] drone = new Drone[1];
		helper.onEachTick(() -> {
			hold.tick();
			client(pilot);
		});
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(hold.ready(), "zone du drone pas encore chargée"))
			.thenExecute(() -> drone[0] = RemoteControlGameTests.slab(helper, FAR, pilot, storage -> { }))
			.thenWaitUntil(() -> helper.assertTrue(carrier.ready(helper), "porteur pas encore prêt"))
			.thenWaitUntil(() -> helper.assertTrue(drone[0].ready(helper), "drone lointain pas encore prêt : " + drone[0].ship().position()
				+ ", tick d'entités " + helper.getLevel().isPositionEntityTicking(drone[0].ship().blockPosition())))
			.thenExecute(() -> helper.assertValueEqual(carrier.ship().trySeat(pilot, RemoteControlGameTests.SEAT), InteractionResult.SUCCESS,
				"assis au poste du porteur"))
			.thenWaitUntil(() -> helper.assertTrue(tracks(pilot, carrier.ship()), "porteur pas encore vu"))
			.thenExecute(() -> helper.assertTrue(RemoteControlGameTests.take(pilot, drone[0]), "prise en main assis"))
			.thenWaitUntil(() -> helper.assertTrue(tracks(pilot, drone[0].ship()), "drone pas encore vu"))
			.thenExecuteAfter(10, () -> {
				try {
					helper.assertValueEqual(center(pilot), eyeChunk(drone[0]), "suivi centré sur le drone");
					helper.assertTrue(tracks(pilot, carrier.ship()), "porteur toujours suivi depuis le corps");
					helper.assertTrue(pilot.getVehicle() == carrier.ship(), "toujours assis au porteur");
					helper.assertTrue(RemoteSessions.isPilotOf(pilot, drone[0].ship()), "session toujours en cours");
				} finally {
					hold.release();
					RemoteControlGameTests.cleanup(helper, List.of(pilot), drone[0].ship(), carrier.ship());
				}
			})
			.thenSucceed();
	}

	/** Le paquet retire-t-il l'entité {@code id} du client ? */
	static boolean removes(Packet<?> packet, int id) {
		return packet instanceof ClientboundRemoveEntitiesPacket remove && remove.getEntityIds().contains(id);
	}

	/** Panneau de boutons posé sur le drone de {@link #buttonLabelsReachTheView}, à deux blocs de la commande à distance. */
	private static final BlockPos DRONE_PANEL = new BlockPos(2, 1, 4);

	/**
	 * Revue du lot 4 : libellés d'un panneau de boutons du drone ({@link ButtonLabels}), relevé serveur qui suit la vue. Depuis le
	 * corps, à 256 m : écartés ; pendant la vue, à portée de l'œil du drone : rendus ; la main rendue : écartés de nouveau.
	 */
	@GameTest(environment = VIEW, maxTicks = 300)
	public void buttonLabelsReachTheView(GameTestHelper helper) {
		Probe pilot = RemoteControlGameTests.pilot(helper, GameType.SURVIVAL, "labels", false);
		Hold hold = new Hold(helper, FAR_CENTER);
		Drone[] drone = new Drone[1];
		helper.onEachTick(hold::tick);
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(hold.ready(), "zone du drone pas encore chargée"))
			.thenExecute(() -> drone[0] = RemoteControlGameTests.slab(helper, FAR, pilot, storage -> storage.setBlockState(DRONE_PANEL,
				ModBlocks.BUTTON_PANEL.defaultBlockState().setValue(SEBlock.FACING, Direction.NORTH))))
			.thenWaitUntil(() -> helper.assertTrue(drone[0].ready(helper), "drone pas encore prêt"))
			.thenExecute(() -> {
				try {
					ButtonLabelsPayload request = ButtonLabelsPayload.request(drone[0].ship().getId(), DRONE_PANEL);
					RateLimits.forget(pilot);
					helper.assertTrue(ButtonLabels.onRequest(pilot, request) == null, "panneau du drone lu depuis le corps, à 256 m");
					helper.assertTrue(RemoteControlGameTests.take(pilot, drone[0]), "prise en main");
					RateLimits.forget(pilot);
					helper.assertTrue(ButtonLabels.onRequest(pilot, request) != null, "panneau du drone écarté pendant la vue");
					helper.assertTrue(RemoteControlGameTests.release(pilot), "main rendue");
					RateLimits.forget(pilot);
					helper.assertTrue(ButtonLabels.onRequest(pilot, request) == null, "panneau du drone lu après la main rendue");
				} finally {
					hold.release();
					RemoteControlGameTests.cleanup(helper, List.of(pilot), drone[0].ship());
				}
			})
			.thenSucceed();
	}

	/**
	 * Revue du lot 4, I-3 : marqueurs GPS du pilote assis au poste d'un porteur. Sans session, l'antenne du porteur (son vaisseau) est
	 * masquée et celle du drone voisin montrée ; en session, le drone devient le vaisseau propre (son antenne, collée à la caméra, est
	 * masquée) et le porteur, vu depuis le drone, montre la sienne ; la main rendue, retour au premier cas.
	 */
	@GameTest(environment = VIEW, maxTicks = 200)
	public void gpsMarkersFollowTheDrone(GameTestHelper helper) {
		Probe pilot = RemoteControlGameTests.pilot(helper, GameType.SURVIVAL, "gpsview", false);
		Drone carrier = RemoteControlGameTests.slab(helper, pilot);
		Drone drone = RemoteControlGameTests.slab(helper, RemoteControlGameTests.ABOVE_CEILING, pilot, storage -> { });
		GpsRegistry registry = GpsRegistry.get(helper.getLevel().getServer());
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(carrier.ready(helper) && drone.ready(helper)
				&& registry.find(carrier.ship().getUUID(), carrier.antenna()).map(GpsEntry::active).orElse(false)
				&& registry.find(drone.ship().getUUID(), drone.antenna()).map(GpsEntry::active).orElse(false), "antennes pas encore actives"))
			.thenExecute(() -> {
				try {
					helper.assertValueEqual(carrier.ship().trySeat(pilot, RemoteControlGameTests.SEAT), InteractionResult.SUCCESS,
						"assis au poste du porteur");
					assertMarkers(helper, pilot, registry, drone.ship(), carrier.ship(), "assis au porteur, sans session");
					helper.assertTrue(RemoteControlGameTests.take(pilot, drone), "prise en main assis");
					assertMarkers(helper, pilot, registry, carrier.ship(), drone.ship(), "en session sur le drone");
					helper.assertTrue(RemoteControlGameTests.release(pilot), "main rendue");
					assertMarkers(helper, pilot, registry, drone.ship(), carrier.ship(), "main rendue");
				} finally {
					RemoteControlGameTests.cleanup(helper, List.of(pilot), drone.ship(), carrier.ship());
				}
			})
			.thenSucceed();
	}

	/** Marqueurs envoyés au pilote : l'antenne de {@code shown} y est, celle de {@code hidden} (vaisseau propre) n'y est pas. */
	private static void assertMarkers(GameTestHelper helper, ServerPlayer pilot, GpsRegistry registry, ShipEntity shown, ShipEntity hidden,
			String when) {
		List<GpsMarkersPayload.Marker> markers = GpsService.update(pilot, registry, helper.getLevel().getGameTime(), true);
		boolean sees = markers.stream().anyMatch(marker -> marker.ship().equals(Optional.of(shown.getUUID())));
		boolean hides = markers.stream().noneMatch(marker -> marker.ship().equals(Optional.of(hidden.getUUID())));
		helper.assertTrue(sees && hides, when + " : antenne de " + shown.getUUID() + " montrée " + sees + ", antenne du vaisseau propre "
			+ hidden.getUUID() + " masquée " + hides + " (" + markers.size() + " marqueurs)");
	}

	/**
	 * Revue du lot 3, I-A : main rendue en étant assis au porteur, loin du drone. Le porteur ne quitte jamais le suivi du pilote, à
	 * aucun tick, même pendant que les chunks du corps attendent leur envoi, et aucun paquet ne le retire du client ; le corps reste
	 * assis. Délai du retour : les chunks du corps reviennent au rythme de l'envoi vanilla (comme après une téléportation), le
	 * porteur suivi depuis le corps en attendant le sien ({@code RemoteView#isReturning}).
	 */
	@GameTest(environment = VIEW, maxTicks = 400)
	public void riddenShipNeverDroppedOnRelease(GameTestHelper helper) {
		Probe pilot = RemoteControlGameTests.pilot(helper, GameType.SURVIVAL, "seatback", false);
		Hold hold = new Hold(helper, FAR_CENTER);
		Drone carrier = RemoteControlGameTests.slab(helper, pilot);
		Drone[] drone = new Drone[1];
		boolean[] watching = new boolean[1];
		List<String> drops = new ArrayList<>();
		helper.onEachTick(() -> {
			hold.tick();
			client(pilot);
			if (watching[0]) {
				watchMount(helper, pilot, carrier.ship(), drops);
			}
		});
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(hold.ready(), "zone du drone pas encore chargée"))
			.thenExecute(() -> drone[0] = RemoteControlGameTests.slab(helper, FAR, pilot, storage -> { }))
			.thenWaitUntil(() -> helper.assertTrue(carrier.ready(helper) && drone[0].ready(helper), "porteur et drone pas encore prêts"))
			.thenExecute(() -> helper.assertValueEqual(carrier.ship().trySeat(pilot, RemoteControlGameTests.SEAT), InteractionResult.SUCCESS,
				"assis au poste du porteur"))
			.thenWaitUntil(() -> helper.assertTrue(tracks(pilot, carrier.ship()), "porteur pas encore vu"))
			.thenExecute(() -> helper.assertTrue(RemoteControlGameTests.take(pilot, drone[0]), "prise en main assis"))
			.thenWaitUntil(() -> helper.assertTrue(tracks(pilot, drone[0].ship()), "drone pas encore vu"))
			.thenExecuteAfter(5, () -> {
				pilot.sentPackets();
				watching[0] = true;
				helper.assertTrue(RemoteControlGameTests.release(pilot), "main rendue");
				// Même tick que la fermeture : la passe sans vue de refresh est déjà faite.
				watchMount(helper, pilot, carrier.ship(), drops);
				helper.assertTrue(drops.isEmpty(), "porteur retiré du pilote à la fermeture : " + drops);
				helper.assertTrue(RemoteView.isReturning(pilot), "monture suivie depuis le corps en attendant son chunk");
			})
			.thenWaitUntil(() -> helper.assertTrue(!RemoteView.isReturning(pilot), "chunk de la monture pas encore suivi"))
			.thenExecuteAfter(10, () -> {
				try {
					helper.assertTrue(drops.isEmpty(), "porteur retiré du pilote : " + drops);
					helper.assertTrue(pilot.getVehicle() == carrier.ship(), "toujours assis au porteur");
					helper.assertValueEqual(center(pilot), pilot.chunkPosition(), "suivi revenu au corps");
				} finally {
					hold.release();
					RemoteControlGameTests.cleanup(helper, List.of(pilot), drone[0].ship(), carrier.ship());
				}
			})
			.thenSucceed();
	}

	/**
	 * Rappel de position d'un client vanilla immobile ({@code LocalPlayer#positionReminder}) : un paquet de position toutes les 20
	 * ticks, donc un {@code ChunkMap#move} côté serveur ; c'est lui qui apparie les entités des chunks reçus entre-temps.
	 */
	private static final int POSITION_REMINDER_TICKS = 20;
	/** Chunk du corps revenu au plus tard (ticks) : premier lot d'envoi, le plus proche d'abord. */
	private static final int CHUNK_RETURN_TICKS = 3;

	/**
	 * Revue du lot 3, M-h : retour au corps à pied, client immobile ({@link #chunksOnly} et un {@code ChunkMap#move} toutes les
	 * {@value #POSITION_REMINDER_TICKS} ticks, le premier {@value #POSITION_REMINDER_TICKS} ticks après la main rendue : pire cas).
	 * Le suivi est recentré sur le corps au tick même ; son chunk revient au premier lot d'envoi (au plus {@value #CHUNK_RETURN_TICKS}
	 * ticks) ; un repère posé près de lui est revu au rappel de position suivant, comme après une téléportation vanilla, où les
	 * entités d'un chunk reçu attendent elles aussi le prochain paquet de position (délai à pied : au plus une seconde). Délais
	 * journalisés.
	 */
	@GameTest(environment = VIEW, maxTicks = 400)
	public void bodyReturnsOnFootLikeAStillClient(GameTestHelper helper) {
		returnWithoutMoves(helper, false, POSITION_REMINDER_TICKS);
	}

	/**
	 * Revue du lot 3, M-h et I-A : même retour, corps assis au poste d'un porteur près de lui, sans aucun {@code ChunkMap#move} (plus
	 * strict que le client réel, qui envoie sa rotation à chaque tick quand il est assis : cas de {@link #riddenShipNeverDroppedOnRelease}).
	 * Le porteur ne quitte jamais le suivi, le corps reste assis, son chunk et le repère reviennent dans le même délai que le chunk.
	 */
	@GameTest(environment = VIEW, maxTicks = 400)
	public void bodyReturnsSeatedWithoutMoves(GameTestHelper helper) {
		returnWithoutMoves(helper, true, 0);
	}

	/** Retour au corps sans recentrage à chaque tick ; {@code moveEvery} : un {@code ChunkMap#move} tous les tant de ticks après la main rendue (0 : jamais). */
	private static void returnWithoutMoves(GameTestHelper helper, boolean seated, int moveEvery) {
		Probe pilot = RemoteControlGameTests.pilot(helper, GameType.SURVIVAL, seated ? "retseat" : "retfoot", false);
		Hold hold = new Hold(helper, FAR_CENTER);
		Drone carrier = seated ? RemoteControlGameTests.slab(helper, pilot) : null;
		ArmorStand nearBody = marker(helper, RemoteControlGameTests.FEET.offset(2, 0, 0));
		Drone[] drone = new Drone[1];
		boolean[] still = new boolean[1];
		long[] released = {-1L};
		long[] chunkBack = {-1L};
		long[] markerBack = {-1L};
		List<String> drops = new ArrayList<>();
		ChunkMap map = helper.getLevel().getChunkSource().chunkMap;
		helper.onEachTick(() -> {
			hold.tick();
			long tick = helper.getLevel().getGameTime();
			if (still[0]) {
				chunksOnly(pilot);
				if (moveEvery > 0 && released[0] >= 0 && tick > released[0] && (tick - released[0]) % moveEvery == 0) {
					pilot.level().getChunkSource().move(pilot);
				}
			} else {
				client(pilot);
			}
			if (released[0] < 0) {
				return;
			}
			ChunkPos body = pilot.chunkPosition();
			if (chunkBack[0] < 0 && map.isChunkTracked(pilot, body.x(), body.z())) {
				chunkBack[0] = tick - released[0];
			}
			if (markerBack[0] < 0 && tracks(pilot, nearBody)) {
				markerBack[0] = tick - released[0];
			}
			if (carrier != null) {
				watchMount(helper, pilot, carrier.ship(), drops);
			}
		});
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(hold.ready(), "zone du drone pas encore chargée"))
			.thenExecute(() -> drone[0] = RemoteControlGameTests.slab(helper, FAR, pilot, storage -> { }))
			.thenWaitUntil(() -> helper.assertTrue(drone[0].ready(helper) && (carrier == null || carrier.ready(helper)), "drones pas encore prêts"))
			.thenExecute(() -> {
				if (carrier != null) {
					helper.assertValueEqual(carrier.ship().trySeat(pilot, RemoteControlGameTests.SEAT), InteractionResult.SUCCESS, "assis au poste du porteur");
				}
			})
			.thenWaitUntil(() -> helper.assertTrue(tracks(pilot, nearBody) && (carrier == null || tracks(pilot, carrier.ship())), "alentours du corps pas encore vus"))
			.thenExecute(() -> {
				still[0] = true;
				helper.assertTrue(RemoteControlGameTests.take(pilot, drone[0]), "prise en main");
			})
			.thenWaitUntil(() -> helper.assertTrue(tracks(pilot, drone[0].ship()) && !tracks(pilot, nearBody), "suivi pas encore passé au drone"))
			.thenExecuteAfter(5, () -> {
				pilot.sentPackets();
				helper.assertTrue(RemoteControlGameTests.release(pilot), "main rendue");
				released[0] = helper.getLevel().getGameTime();
				helper.assertValueEqual(center(pilot), pilot.chunkPosition(), "suivi recentré sur le corps au tick même");
				if (carrier != null) {
					watchMount(helper, pilot, carrier.ship(), drops);
				}
			})
			.thenWaitUntil(() -> helper.assertTrue(chunkBack[0] >= 0 && markerBack[0] >= 0, "alentours du corps pas encore revenus"))
			.thenExecute(() -> {
				try {
					int markerBound = (moveEvery > 0 ? moveEvery : 0) + CHUNK_RETURN_TICKS;
					SpaceCraft.LOGGER.info("[Remote] retour au corps {} ({}) : chunk du corps après {} tick(s) (borne {}), repère après {} tick(s) "
						+ "(borne {})", seated ? "assis" : "à pied", moveEvery > 0 ? "rappel de position toutes les " + moveEvery + " ticks"
						: "sans recentrage", chunkBack[0], CHUNK_RETURN_TICKS, markerBack[0], markerBound);
					helper.assertTrue(chunkBack[0] <= CHUNK_RETURN_TICKS, "chunk du corps revenu en " + chunkBack[0] + " ticks (borne "
						+ CHUNK_RETURN_TICKS + ")");
					helper.assertTrue(markerBack[0] <= markerBound, "repère du corps revu en " + markerBack[0] + " ticks (borne " + markerBound + ")");
					helper.assertTrue(drops.isEmpty(), "porteur retiré du pilote : " + drops);
					helper.assertTrue(carrier == null || pilot.getVehicle() == carrier.ship(), "toujours assis au porteur");
				} finally {
					hold.release();
					nearBody.discard();
					RemoteControlGameTests.cleanup(helper, List.of(pilot), carrier == null ? new ShipEntity[] {drone[0].ship()}
						: new ShipEntity[] {drone[0].ship(), carrier.ship()});
				}
			})
			.thenSucceed();
	}

	/**
	 * Revue du lot 3, I-A : changement de drone en étant assis. L'ancre est remplacée sans repasser par le corps : aucun recentrage
	 * sur le chunk du corps, aucun chunk de la zone des drones oublié, et le porteur ne quitte jamais le suivi.
	 */
	@GameTest(environment = VIEW, maxTicks = 400)
	public void switchingDronesSkipsTheBody(GameTestHelper helper) {
		Probe pilot = RemoteControlGameTests.pilot(helper, GameType.SURVIVAL, "switch", false);
		Hold hold = new Hold(helper, FAR_CENTER);
		Drone carrier = RemoteControlGameTests.slab(helper, pilot);
		Drone[] drones = new Drone[2];
		boolean[] watching = new boolean[1];
		List<String> drops = new ArrayList<>();
		helper.onEachTick(() -> {
			hold.tick();
			client(pilot);
			if (watching[0]) {
				watchMount(helper, pilot, carrier.ship(), drops);
			}
		});
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(hold.ready(), "zone des drones pas encore chargée"))
			.thenExecute(() -> {
				drones[0] = RemoteControlGameTests.slab(helper, FAR, pilot, storage -> { });
				// Second drone au-dessus du premier, même chunk : l'œil ne change pas de chunk.
				drones[1] = RemoteControlGameTests.slab(helper, FAR.offset(0, 6, 0), pilot, storage -> { });
			})
			.thenWaitUntil(() -> helper.assertTrue(carrier.ready(helper) && drones[0].ready(helper) && drones[1].ready(helper),
				"porteur et drones pas encore prêts"))
			.thenExecute(() -> helper.assertValueEqual(carrier.ship().trySeat(pilot, RemoteControlGameTests.SEAT), InteractionResult.SUCCESS,
				"assis au poste du porteur"))
			.thenWaitUntil(() -> helper.assertTrue(tracks(pilot, carrier.ship()), "porteur pas encore vu"))
			.thenExecute(() -> helper.assertTrue(RemoteControlGameTests.take(pilot, drones[0]), "prise en main du premier drone"))
			.thenWaitUntil(() -> helper.assertTrue(tracks(pilot, drones[1].ship()), "drones pas encore vus"))
			.thenExecuteAfter(5, () -> {
				pilot.sentPackets();
				watching[0] = true;
				helper.assertTrue(RemoteControlGameTests.take(pilot, drones[1]), "changement de drone");
				if (!tracks(pilot, carrier.ship())) {
					drops.add("hors du suivi au changement");
				}
				helper.assertTrue(drops.isEmpty(), "porteur retiré du pilote au changement : " + drops);
				helper.assertTrue(RemoteSessions.isPilotOf(pilot, drones[1].ship()), "session sur le second drone");
				helper.assertValueEqual(center(pilot), eyeChunk(drones[1]), "suivi centré sur le second drone");
				ChunkPos body = pilot.chunkPosition();
				for (Packet<?> packet : pilot.sentPackets()) {
					if (packet instanceof ClientboundSetChunkCacheCenterPacket centerPacket && centerPacket.getX() == body.x()
						&& centerPacket.getZ() == body.z()) {
						throw helper.assertionException("le changement de drone est repassé par le corps (centre " + body + ")");
					}
					if (packet instanceof ClientboundForgetLevelChunkPacket forget) {
						throw helper.assertionException("chunk " + forget.pos() + " oublié au changement de drone");
					}
					if (removes(packet, carrier.ship().getId())) {
						drops.add("paquet de retrait au changement");
					}
				}
			})
			.thenExecuteAfter(10, () -> {
				try {
					helper.assertTrue(drops.isEmpty(), "porteur retiré du pilote : " + drops);
					helper.assertTrue(pilot.getVehicle() == carrier.ship(), "toujours assis au porteur");
					helper.assertTrue(tracks(pilot, drones[1].ship()), "second drone toujours vu");
				} finally {
					hold.release();
					RemoteControlGameTests.cleanup(helper, List.of(pilot), drones[0].ship(), drones[1].ship(), carrier.ship());
				}
			})
			.thenSucceed();
	}

	/**
	 * Revue du lot 3, I-B : envois du mod filtrés par distance. Pendant la session, le pilote d'un drone à 256 blocs voit les fissures
	 * creusées près du drone (paquet {@code ClientboundBlockDestructionPacket} reçu), reçoit ses tirs ({@code WeaponService#receivesShot})
	 * et sa position d'écoute est l'œil ; le corps garde ses alentours. La main rendue, plus rien de près du drone.
	 */
	@GameTest(environment = VIEW, maxTicks = 300)
	public void modSendsFollowTheView(GameTestHelper helper) {
		Probe pilot = RemoteControlGameTests.pilot(helper, GameType.SURVIVAL, "sends", false);
		Hold hold = new Hold(helper, FAR_CENTER);
		Drone[] drone = new Drone[1];
		helper.onEachTick(() -> {
			hold.tick();
			client(pilot);
		});
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(hold.ready(), "zone du drone pas encore chargée"))
			.thenExecute(() -> drone[0] = RemoteControlGameTests.slab(helper, FAR, pilot, storage -> { }))
			.thenWaitUntil(() -> helper.assertTrue(drone[0].ready(helper), "drone prêt"))
			.thenExecute(() -> helper.assertTrue(RemoteControlGameTests.take(pilot, drone[0]), "prise en main"))
			.thenWaitUntil(() -> helper.assertTrue(tracks(pilot, drone[0].ship()), "drone pas encore vu"))
			.thenExecute(() -> {
				Vec3 nearDrone = eye(drone[0]).add(0.0, 3.0, 0.0);
				Vec3 nearBody = pilot.position().add(2.0, 0.0, 0.0);
				helper.assertTrue(RemoteView.listenerPosition(pilot).distanceTo(eye(drone[0])) < 1.0e-6, "écoute à l'œil du drone");
				helper.assertTrue(WeaponService.receivesShot(pilot, nearDrone), "tir près du drone reçu");
				helper.assertTrue(WeaponService.receivesShot(pilot, nearBody), "tir près du corps toujours reçu");
				helper.assertTrue(!WeaponService.receivesShot(pilot, nearDrone.add(0.0, 0.0, 600.0)), "tir loin des deux : rien");
				pilot.sentPackets();
				helper.getLevel().destroyBlockProgress(Integer.MAX_VALUE - 7, BlockPos.containing(nearDrone), 4);
				helper.assertTrue(cracksReceived(pilot, BlockPos.containing(nearDrone)), "fissures près du drone vues par son pilote");
				helper.getLevel().destroyBlockProgress(Integer.MAX_VALUE - 7, BlockPos.containing(nearBody), 4);
				helper.assertTrue(cracksReceived(pilot, BlockPos.containing(nearBody)), "fissures près du corps toujours vues");
				helper.assertTrue(RemoteControlGameTests.release(pilot), "main rendue");
			})
			.thenWaitUntil(() -> helper.assertTrue(!RemoteView.hasView(pilot), "vue fermée"))
			.thenExecute(() -> {
				try {
					Vec3 nearDrone = eye(drone[0]).add(0.0, 3.0, 0.0);
					helper.assertTrue(RemoteView.listenerPosition(pilot).equals(pilot.position()), "écoute revenue au corps");
					helper.assertTrue(!WeaponService.receivesShot(pilot, nearDrone), "tir près du drone : plus reçu");
					pilot.sentPackets();
					helper.getLevel().destroyBlockProgress(Integer.MAX_VALUE - 7, BlockPos.containing(nearDrone), 5);
					helper.assertTrue(!cracksReceived(pilot, BlockPos.containing(nearDrone)), "fissures près du drone : plus vues");
				} finally {
					hold.release();
					RemoteControlGameTests.cleanup(helper, List.of(pilot), drone[0].ship());
				}
			})
			.thenSucceed();
	}

	/**
	 * Revue du lot 3, M-a : l'œil en cache n'est valable que dans le niveau où il a été lu. Vue ouverte sans session (rien ne la
	 * ferme au changement de dimension), œil lu, corps passé au Nether dans le même tick : plus d'œil, l'écoute revient au corps.
	 */
	@GameTest(environment = VIEW, maxTicks = 100)
	public void cachedEyeDropsOnLevelChange(GameTestHelper helper) {
		Probe pilot = RemoteControlGameTests.pilot(helper, GameType.CREATIVE, "eyelevel", false);
		Drone drone = RemoteControlGameTests.slab(helper, pilot);
		ServerLevel nether = helper.getLevel().getServer().getLevel(Level.NETHER);
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(drone.ready(helper), "drone prêt"))
			.thenExecute(() -> {
				try {
					RemoteView.open(pilot, new ViewAnchor.Drone(drone.ship(), drone.control()));
					helper.assertTrue(RemoteView.viewEyeOrNull(pilot) != null, "œil lu dans l'Overworld");
					long tick = helper.getLevel().getGameTime();
					pilot.teleport(new TeleportTransition(nether, new Vec3(pilot.getX(), 200.0, pilot.getZ()), Vec3.ZERO, 0.0F, 0.0F,
						TeleportTransition.DO_NOTHING));
					helper.assertTrue(pilot.level() == nether && helper.getLevel().getGameTime() == tick, "corps dans le Nether, même tick");
					helper.assertTrue(RemoteView.viewEyeOrNull(pilot) == null, "œil de l'ancien niveau gardé après le changement de dimension");
					helper.assertTrue(RemoteView.listenerPosition(pilot).equals(pilot.position()), "écoute au corps");
				} finally {
					RemoteView.close(pilot, ViewAnchor.Kind.DRONE, false);
					RemoteControlGameTests.cleanup(helper, List.of(pilot), drone.ship());
				}
			})
			.thenSucceed();
	}

	/** Le pilote a-t-il reçu des fissures en {@code pos} depuis la lecture précédente de ses paquets ? */
	private static boolean cracksReceived(Probe pilot, BlockPos pos) {
		return pilot.sentPackets().stream().anyMatch(packet -> packet instanceof ClientboundBlockDestructionPacket cracks && cracks.getPos().equals(pos));
	}

	/** Note chaque tick où la monture n'est plus suivie pour le pilote, et chaque paquet qui la retire (paquets lus). */
	private static void watchMount(GameTestHelper helper, Probe pilot, ShipEntity mount, List<String> drops) {
		long tick = helper.getLevel().getGameTime();
		if (!tracks(pilot, mount)) {
			drops.add("hors du suivi au tick " + tick);
		}
		for (Packet<?> packet : pilot.sentPackets()) {
			if (removes(packet, mount.getId())) {
				drops.add("paquet de retrait au tick " + tick);
			}
		}
	}

	/**
	 * Le corps, loin de toute zone de test (256 blocs au sud), reste chargé et en tick d'entités par son propre ticket pendant la
	 * session, alors que son suivi est centré sur le drone resté dans la zone.
	 */
	@GameTest(environment = VIEW, maxTicks = 300)
	public void bodyChunkStaysLoadedAndTicking(GameTestHelper helper) {
		Probe pilot = RemoteControlGameTests.pilot(helper, GameType.SURVIVAL, "body", false);
		Drone drone = RemoteControlGameTests.slab(helper, pilot);
		BlockPos away = helper.absolutePos(RemoteControlGameTests.FEET.offset(0, 0, 256));
		helper.onEachTick(() -> client(pilot));
		helper.startSequence()
			.thenExecute(() -> pilot.snapTo(away.getX() + 0.5, away.getY(), away.getZ() + 0.5, 0.0F, 0.0F))
			.thenWaitUntil(() -> helper.assertTrue(drone.ready(helper) && helper.getLevel().isPositionEntityTicking(away), "corps pas encore en tick"))
			.thenExecute(() -> {
				helper.assertTrue(RemoteControlGameTests.take(pilot, drone), "prise en main de loin");
				helper.assertValueEqual(center(pilot), eyeChunk(drone), "suivi centré sur le drone");
			})
			.thenExecuteAfter(40, () -> {
				try {
					helper.assertTrue(RemoteSessions.isPilotOf(pilot, drone.ship()), "session toujours en cours");
					helper.assertTrue(helper.getLevel().isPositionEntityTicking(away), "chunk du corps toujours en tick d'entités");
					helper.assertValueEqual(center(pilot), eyeChunk(drone), "suivi toujours sur le drone");
				} finally {
					RemoteControlGameTests.cleanup(helper, List.of(pilot), drone.ship());
				}
			})
			.thenSucceed();
	}

	/**
	 * Ticket du drone pendant la session : zone chargée à la distance de vue du pilote (6 chunks), plafonnée à
	 * {@code ShipSettings.maxTicketRadius} (8) pour une distance plus grande ; revenue au rayon normal après la session.
	 */
	@GameTest(environment = VIEW, maxTicks = 200)
	public void remoteTicketRadiusFollowsViewDistance(GameTestHelper helper) {
		Probe pilot = RemoteControlGameTests.pilot(helper, GameType.SURVIVAL, "ticket", false);
		Drone drone = RemoteControlGameTests.slab(helper, pilot);
		int[] normal = new int[1];
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(drone.ready(helper), "drone prêt"))
			.thenExecute(() -> {
				requestViewDistance(pilot, 6);
				drone.ship().refreshChunkTicket();
				normal[0] = drone.ship().ticketRadius();
				helper.assertTrue(normal[0] < 6, "rayon normal du drone : " + normal[0]);
				helper.assertTrue(RemoteControlGameTests.take(pilot, drone), "prise en main");
				helper.assertValueEqual(RemoteView.viewDistance(pilot), 6, "distance de vue du pilote");
				helper.assertValueEqual(drone.ship().ticketRadius(), 6, "zone du drone à la distance de vue, dès la prise en main");
				requestViewDistance(pilot, 12);
			})
			.thenWaitUntil(() -> helper.assertValueEqual(drone.ship().ticketRadius(), 8, "zone plafonnée à maxTicketRadius"))
			.thenExecute(() -> helper.assertTrue(RemoteControlGameTests.release(pilot), "main rendue"))
			.thenWaitUntil(() -> helper.assertTrue(drone.ship().ticketRadius() <= normal[0], "zone revenue au rayon normal : " + drone.ship().ticketRadius()))
			.thenExecute(() -> RemoteControlGameTests.cleanup(helper, List.of(pilot), drone.ship()))
			.thenSucceed();
	}

	/**
	 * Lot 3B : sons, particules et paquets d'explosion évalués depuis l'œil de la vue pendant la session ; l'explosion garde la plus
	 * courte des deux distances (le corps reçoit toujours son recul). La main rendue, depuis le corps. Revue du lot 3, M-g : les
	 * paquets réellement envoyés au pilote sont observés (son, particules, explosion près du drone, à 256 blocs du corps ; son et
	 * explosion près du corps), en plus des fonctions de {@link RemoteView}.
	 */
	@GameTest(environment = VIEW, maxTicks = 200)
	public void soundsParticlesAndExplosionsFollowTheView(GameTestHelper helper) {
		Probe pilot = RemoteControlGameTests.pilot(helper, GameType.SURVIVAL, "hear", false);
		Hold hold = new Hold(helper, FAR_CENTER);
		Drone[] drone = new Drone[1];
		helper.onEachTick(hold::tick);
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(hold.ready(), "zone du drone pas encore chargée"))
			.thenExecute(() -> drone[0] = RemoteControlGameTests.slab(helper, FAR, pilot, storage -> { }))
			.thenWaitUntil(() -> helper.assertTrue(drone[0].ready(helper), "drone prêt"))
			.thenExecute(() -> {
				try {
					helper.assertTrue(RemoteControlGameTests.take(pilot, drone[0]), "prise en main");
					Vec3 eye = eye(drone[0]);
					helper.assertValueEqual(RemoteView.hearing(pilot, 0, pilot.getX()), eye.x, "écoute x depuis l'œil");
					helper.assertValueEqual(RemoteView.hearing(pilot, 2, pilot.getZ()), eye.z, "écoute z depuis l'œil");
					helper.assertValueEqual(RemoteView.particleOrigin(pilot, pilot.blockPosition()), BlockPos.containing(eye), "particules depuis l'œil");
					helper.assertValueEqual(RemoteView.explosionDistanceSqr(pilot, eye, 1.0E6), 0.0, "explosion au drone : à l'œil");
					helper.assertValueEqual(RemoteView.explosionDistanceSqr(pilot, pilot.position(), 0.0), 0.0, "explosion au corps : au corps");
					Vec3 nearDrone = eye.add(0.0, 6.0, 0.0);
					Vec3 nearBody = pilot.position().add(10.0, 1.0, 0.0);
					pilot.sentPackets();
					emit(helper, nearDrone, true);
					List<Packet<?>> during = pilot.sentPackets();
					helper.assertTrue(sound(during, nearDrone), "son près du drone entendu par son pilote : " + describe(during));
					helper.assertTrue(particles(during, nearDrone), "particules près du drone reçues");
					helper.assertTrue(explosion(during, nearDrone), "explosion près du drone reçue");
					emit(helper, nearBody, false);
					during = pilot.sentPackets();
					helper.assertTrue(explosion(during, nearBody), "explosion près du corps toujours reçue (recul)");
					helper.assertTrue(!sound(during, nearBody), "son près du corps : écouté depuis l'œil, pas reçu");
					helper.assertTrue(RemoteControlGameTests.release(pilot), "main rendue");
					helper.assertValueEqual(RemoteView.hearing(pilot, 0, pilot.getX()), pilot.getX(), "écoute revenue au corps");
					helper.assertValueEqual(RemoteView.particleOrigin(pilot, pilot.blockPosition()), pilot.blockPosition(), "particules au corps");
					pilot.sentPackets();
					emit(helper, nearDrone, true);
					List<Packet<?>> after = pilot.sentPackets();
					helper.assertTrue(!sound(after, nearDrone) && !particles(after, nearDrone) && !explosion(after, nearDrone),
						"main rendue : plus rien de près du drone");
					emit(helper, nearBody, false);
					after = pilot.sentPackets();
					helper.assertTrue(sound(after, nearBody) && explosion(after, nearBody), "main rendue : son et explosion près du corps");
				} finally {
					hold.release();
					RemoteControlGameTests.cleanup(helper, List.of(pilot), drone[0].ship());
				}
			})
			.thenSucceed();
	}

	/** Son, explosion sans dégâts de blocs (rayon 0,5 : ni le drone ni le corps touchés) et, si {@code particles}, une flamme en {@code at}. */
	private static void emit(GameTestHelper helper, Vec3 at, boolean particles) {
		ServerLevel level = helper.getLevel();
		level.playSound(null, at.x, at.y, at.z, SoundEvents.ANVIL_LAND, SoundSource.BLOCKS, 1.0F, 1.0F);
		if (particles) {
			level.sendParticles(ParticleTypes.FLAME, at.x, at.y, at.z, 1, 0.0, 0.0, 0.0, 0.0);
		}
		level.explode(null, at.x, at.y, at.z, 0.5F, Level.ExplosionInteraction.NONE);
	}

	/** Paquets reçus, pour les messages d'échec : classe et position des sons. */
	private static String describe(List<Packet<?>> packets) {
		return packets.stream().map(packet -> packet instanceof ClientboundSoundPacket sound
			? "son " + sound.getX() + " " + sound.getY() + " " + sound.getZ() : packet.getClass().getSimpleName()).toList().toString();
	}

	/**
	 * Paquet de son positionné à moins de 2 blocs de {@code at} : le paquet lit ses coordonnées en {@code float} (huitièmes de bloc
	 * divisés en simple précision), à un bloc près aux coordonnées des GameTests (millions de blocs) ; les sources comparées sont à
	 * 10 blocs au moins l'une de l'autre.
	 */
	private static boolean sound(List<Packet<?>> packets, Vec3 at) {
		return packets.stream().anyMatch(packet -> packet instanceof ClientboundSoundPacket sound
			&& new Vec3(sound.getX(), sound.getY(), sound.getZ()).distanceTo(at) < 2.0);
	}

	private static boolean particles(List<Packet<?>> packets, Vec3 at) {
		return packets.stream().anyMatch(packet -> packet instanceof ClientboundLevelParticlesPacket particles
			&& new Vec3(particles.getX(), particles.getY(), particles.getZ()).distanceTo(at) < 0.5);
	}

	private static boolean explosion(List<Packet<?>> packets, Vec3 at) {
		return packets.stream().anyMatch(packet -> packet instanceof ClientboundExplodePacket explode && explode.center().distanceTo(at) < 0.5);
	}

	/**
	 * Repli {@code remote.far_view = 0} : au-delà de la distance de vue du corps (2 chunks), prise en main refusée (le drone est nommé :
	 * droits établis) ; tout près, session sans vue déportée (suivi resté sur le corps, aucune vue ouverte), qui finit quand le drone
	 * s'éloigne ; le réglage repassé à 1 ouvre la vue au tick suivant, repassé à 0 la referme.
	 */
	@GameTest(environment = FAR_VIEW_OFF, maxTicks = 400)
	public void farViewOffFallsBackToBodyView(GameTestHelper helper) {
		Probe pilot = RemoteControlGameTests.pilot(helper, GameType.SURVIVAL, "fallback", false);
		Hold hold = new Hold(helper, FAR_CENTER);
		// Au-dessus du plafond de la zone : il en sort en vol sans heurter ses barrières.
		Drone near = RemoteControlGameTests.slab(helper, RemoteControlGameTests.ABOVE_CEILING, pilot, storage -> { });
		Drone[] far = new Drone[1];
		boolean[] flying = new boolean[1];
		helper.onEachTick(() -> {
			hold.tick();
			client(pilot);
			if (flying[0]) {
				near.ship().setVelocity(new Vector3d(40.0, 0.0, 0.0));
			}
		});
		Runnable cleanup = () -> {
			flying[0] = false;
			RemoteSettings.FAR_VIEW.set(0);
			hold.release();
			RemoteControlGameTests.cleanup(helper, List.of(pilot), far[0] == null ? new ShipEntity[] {near.ship()}
				: new ShipEntity[] {near.ship(), far[0].ship()});
		};
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(hold.ready(), "zone du drone pas encore chargée"))
			.thenExecute(() -> far[0] = RemoteControlGameTests.slab(helper, FAR, pilot, storage -> { }))
			.thenWaitUntil(() -> helper.assertTrue(far[0].ready(helper) && near.ready(helper), "drones prêts"))
			.thenExecute(() -> {
				helper.assertTrue(!RemoteSettings.farView(), "repli actif");
				pilot.clearMessages();
				helper.assertTrue(!RemoteControlGameTests.take(pilot, far[0]), "drone lointain refusé");
				RemoteControlGameTests.assertTold(helper, pilot, RemoteRules.Refusal.OUT_OF_VIEW.messageKey(), "hors de la vue du corps");
				helper.assertTrue(RemoteControlGameTests.take(pilot, near), "drone proche accepté");
				helper.assertTrue(!RemoteView.hasView(pilot), "aucune vue déportée");
				helper.assertValueEqual(center(pilot), pilot.chunkPosition(), "suivi resté sur le corps");
				RemoteSettings.FAR_VIEW.set(1);
			})
			.thenExecuteAfter(1, () -> {
				helper.assertTrue(RemoteView.hasView(pilot), "vue ouverte quand le réglage repasse à 1");
				RemoteSettings.FAR_VIEW.set(0);
			})
			.thenExecuteAfter(1, () -> {
				helper.assertTrue(!RemoteView.hasView(pilot), "vue refermée quand le réglage repasse à 0");
				helper.assertValueEqual(center(pilot), pilot.chunkPosition(), "suivi revenu au corps");
				pilot.clearMessages();
				// Le drone s'éloigne en vol (40 m/s vers l'est, au-dessus des barrières, dans les chunks chargés autour du corps), pas le
				// corps : un corps déplacé finit la session pour lui-même (RemoteEnd.BODY_MOVED, revue du lot 3, M-f).
				flying[0] = true;
			})
			.thenWaitUntil(() -> helper.assertTrue(!RemoteSessions.hasSession(pilot), "session pas encore finie"))
			.thenExecute(() -> {
				try {
					RemoteControlGameTests.assertTold(helper, pilot, RemoteEnd.OUT_OF_VIEW.messageKey(), "drone sorti de la vue du corps");
				} finally {
					cleanup.run();
				}
			})
			.thenSucceed();
	}

	/**
	 * Revue du build de la 0.3.0 : course d'un drone qui quitte la zone simulée. Un drone que vanilla ne tique plus n'a plus de bilan
	 * électrique ({@code SuppliedPower} : deux ticks de validité) ; sa session finissait alors sur « commande perdue », avant que le
	 * contrôle périodique (toutes les {@value RemoteRules#CHECK_INTERVAL_TICKS} ticks) ne voie le drone sorti de la vue. Le drone commandé
	 * est déplacé d'un coup dans un chunk chargé mais pas simulé, sur sa voie lointaine (zone tenue sans ticket de simulation : il n'y
	 * est plus tiqué, son propre ticket reste en arrière). Lot seul : le test règle {@code remote.far_view} lui-même.
	 * <ol>
	 *   <li>Repli {@code remote.far_view = 0} : déplacé hors de la vue du corps juste après un contrôle périodique (aucun contrôle dans
	 *       les deux ticks qui suivent) : fin « hors de vue » au tick suivant, jamais « commande perdue » (la course du test
	 *       {@link #farViewOffFallsBackToBodyView}, rendue déterministe).</li>
	 *   <li>Vue déportée permise : déplacé de deux chunks hors de sa zone simulée, la session tient au-delà des deux ticks de validité
	 *       d'un bilan (énergie inconnue, pas perdue) ; ramené au chunk de ses tickets (toujours simulé), le bilan revient et la session
	 *       continue. Ramené, pas rejoint par un nouveau ticket : la promotion d'un chunk en simulation se compte en ticks d'un serveur
	 *       de test qui sprinte, plus de {@value RemoteRules#UNSIMULATED_TICKS} sous la charge d'une campagne complète.</li>
	 *   <li>Déplacé de nouveau, figé plus de {@value RemoteRules#UNSIMULATED_TICKS} ticks : fin « hors de vue ».</li>
	 * </ol>
	 */
	@GameTest(environment = UNSIMULATED, maxTicks = 500)
	public void unsimulatedDroneIsNeverControlLost(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		Probe pilot = RemoteControlGameTests.pilot(helper, GameType.SURVIVAL, "unsim", false);
		BlockPos center = CameraLinkGameTests.farLane(CameraLinkGameTests.LANE_REMOTE_UNSIMULATED).offset(2, 0, 2);
		Hold hold = new Hold(helper, center);
		BlockPos holdCenter = hold.chunk.getMiddleBlockPosition(helper.absolutePos(center).getY());
		// Au-dessus du plafond de la zone : dans la vue du corps (2 chunks), à portée de son antenne (2 km) jusque sur sa voie.
		Drone drone = RemoteControlGameTests.slab(helper, RemoteControlGameTests.ABOVE_CEILING, pilot, storage -> { });
		ShipEntity ship = drone.ship();
		long[] movedAt = {-1L};
		TestCleanups.always(helper, () -> RemoteControlGameTests.cleanup(helper, List.of(pilot), ship));
		helper.onEachTick(() -> {
			hold.tick();
			client(pilot);
		});
		helper.startSequence()
			.thenExecute(() -> RemoteSettings.FAR_VIEW.set(0))
			.thenWaitUntil(() -> {
				// Chunks neufs, générés loin de la grille : pause des fils de génération (comme les voies de CameraLinkGameTests).
				boolean ready = hold.ready();
				if (!ready) {
					OrbitGameTests.letLoadersWork();
				}
				helper.assertTrue(ready, "voie pas encore prête (" + hold.chunk + ", chargé "
					+ (level.getChunkSource().getChunkNow(hold.chunk.x(), hold.chunk.z()) != null) + ")");
			})
			.thenWaitUntil(() -> helper.assertTrue(drone.ready(helper), "drone pas encore prêt (commande " + drone.remote(helper).isPowered()
				+ ", antenne " + drone.transmitter(helper).isActive() + ", simulé " + RemotePreload.simulated(ship) + ")"))
			.thenExecute(hold::releaseSimulation)
			// Les trois chunks où le drone sera posé (centre de la voie, deux chunks à l'est et à l'ouest) : chargés, entités comprises.
			.thenWaitUntil(() -> {
				boolean loaded = true;
				for (int dx = -2; dx <= 2; dx += 2) {
					loaded &= level.getChunkSource().getChunkNow(hold.chunk.x() + dx, hold.chunk.z()) != null
						&& level.areEntitiesLoaded(ChunkPos.pack(hold.chunk.x() + dx, hold.chunk.z()));
				}
				if (!loaded) {
					OrbitGameTests.letLoadersWork();
				}
				helper.assertTrue(loaded, "voie pas encore chargée");
				helper.assertTrue(!level.isPositionEntityTicking(holdCenter), "voie encore simulée");
			})
			// 1. Repli : sorti de la vue et de la zone simulée d'un coup, juste après un contrôle périodique.
			.thenExecute(() -> {
				helper.assertTrue(RemoteControlGameTests.take(pilot, drone), "prise en main, drone dans la vue du corps");
				helper.assertTrue(!RemoteView.hasView(pilot), "repli : aucune vue déportée");
			})
			.thenWaitUntil(() -> helper.assertTrue(sessionAge(pilot, level) % RemoteRules.CHECK_INTERVAL_TICKS == 1,
				"pas encore juste après un contrôle"))
			.thenExecute(() -> {
				pilot.clearMessages();
				movedAt[0] = level.getGameTime();
				moveTo(ship, Vec3.atCenterOf(holdCenter));
				helper.assertTrue(!RemotePreload.simulated(ship), "drone déplacé hors de la zone simulée (" + ship.blockPosition() + ")");
				helper.assertTrue(!RemoteView.withinBodyView(pilot, eye(drone)), "drone hors de la vue du corps");
			})
			.thenWaitUntil(() -> helper.assertTrue(!RemoteSessions.hasSession(pilot), "session pas encore finie"))
			.thenExecute(() -> {
				long elapsed = level.getGameTime() - movedAt[0];
				helper.assertTrue(elapsed <= 1, "fin au premier tick après la sortie de vue : " + elapsed + " ticks");
				helper.assertTrue(!pilot.told(RemoteEnd.CONTROL_LOST.messageKey()), "jamais « commande perdue » : " + pilot.messages);
				RemoteControlGameTests.assertTold(helper, pilot, RemoteEnd.OUT_OF_VIEW.messageKey(), "drone sorti de la vue et de la zone simulée");
				// 2. Vue déportée permise : le drone repart sur sa voie, simulée de nouveau.
				RemoteSettings.FAR_VIEW.set(1);
				hold.resumeSimulation();
			})
			.thenWaitUntil(() -> helper.assertTrue(drone.ready(helper), "drone pas encore en marche sur sa voie"))
			.thenExecute(() -> helper.assertTrue(RemoteControlGameTests.take(pilot, drone), "prise en main sur la voie, vue déportée"))
			// Tickets du drone commandé posés à la prise en main, au chunk de la voie : la zone tenue n'a plus à le simuler.
			.thenWaitUntil(() -> helper.assertTrue(RemoteSessions.isPilotOf(pilot, ship) && hold.chunk.equals(ship.ticketChunk()),
				"session ou tickets du drone pas encore sur sa voie (drone en " + ship.blockPosition() + ", tickets " + ship.ticketChunk() + ")"))
			.thenExecute(hold::releaseSimulation)
			.thenExecuteAfter(2, () -> {
				helper.assertTrue(RemotePreload.simulated(ship) && drone.remote(helper).powerResolved(), "drone simulé par ses propres tickets");
				pilot.clearMessages();
				movedAt[0] = level.getGameTime();
				moveTo(ship, Vec3.atCenterOf(holdCenter).add(32.0, 0.0, 0.0));
				helper.assertTrue(!RemotePreload.simulated(ship), "drone déplacé de deux chunks hors de sa zone simulée (" + ship.blockPosition() + ")");
			})
			.thenExecuteAfter(RemoteRules.CHECK_INTERVAL_TICKS + 2, () -> {
				helper.assertTrue(!drone.remote(helper).powerResolved(), "énergie de la commande inconnue (drone plus tiqué)");
				helper.assertTrue(RemoteSessions.isPilotOf(pilot, ship), "énergie inconnue : la session tient (pas de « commande perdue ») : "
					+ pilot.messages);
				helper.assertTrue(pilot.messages.isEmpty(), "aucune fin annoncée : " + pilot.messages);
				// Ramené au chunk de ses tickets, laissés en arrière (60 ticks de vie, renouvelés au plus 20 ticks avant le départ) :
				// simulé dès ce tick, il repart au suivant.
				moveTo(ship, Vec3.atCenterOf(holdCenter));
				helper.assertTrue(hold.chunk.equals(ship.ticketChunk()) && RemotePreload.simulated(ship), "drone ramené dans sa zone simulée ("
					+ ship.blockPosition() + ", tickets " + ship.ticketChunk() + ")");
			})
			.thenWaitUntil(() -> helper.assertTrue(drone.remote(helper).powerResolved() && drone.remote(helper).isPowered(),
				"bilan pas encore revenu (drone en " + ship.blockPosition() + ", simulé " + RemotePreload.simulated(ship) + ", session "
					+ RemoteSessions.isPilotOf(pilot, ship) + ")"))
			.thenExecute(() -> {
				helper.assertTrue(RemoteSessions.isPilotOf(pilot, ship) && pilot.messages.isEmpty(), "simulé de nouveau : la session continue : "
					+ pilot.messages);
				// 3. Figé au-delà du délai : fin « hors de vue ». Deux chunks à l'ouest du centre de la voie : chargé par la zone tenue
				// (renouvelée par le test), quatre chunks du ticket de simulation du drone, laissé en arrière.
				movedAt[0] = level.getGameTime();
				moveTo(ship, Vec3.atCenterOf(holdCenter).add(-32.0, 0.0, 0.0));
				helper.assertTrue(!RemotePreload.simulated(ship), "drone déplacé de nouveau hors de sa zone simulée (" + ship.blockPosition() + ")");
			})
			.thenWaitUntil(() -> helper.assertTrue(!RemoteSessions.hasSession(pilot), "session pas encore finie"))
			.thenExecute(() -> {
				long elapsed = level.getGameTime() - movedAt[0];
				helper.assertTrue(elapsed > RemoteRules.UNSIMULATED_TICKS, "fin seulement après le délai : " + elapsed + " ticks");
				helper.assertTrue(!pilot.told(RemoteEnd.CONTROL_LOST.messageKey()), "jamais « commande perdue » : " + pilot.messages);
				RemoteControlGameTests.assertTold(helper, pilot, RemoteEnd.OUT_OF_VIEW.messageKey(), "drone figé hors de la zone simulée");
			})
			.thenSucceed();
	}

	/** Âge de la session du joueur au tick courant (une session doit être en cours). */
	private static long sessionAge(ServerPlayer player, ServerLevel level) {
		RemoteSession session = RemoteSessions.sessionOf(player);
		if (session == null) {
			throw new IllegalStateException("aucune session");
		}
		return session.age(level.getGameTime());
	}

	/** Vaisseau déplacé d'un coup, centre de masse en {@code at}, orientation gardée, à l'arrêt. */
	private static void moveTo(ShipEntity ship, Vec3 at) {
		ship.setVelocity(new Vector3d());
		ship.setPose(new Vector3d(at.x, at.y, at.z), ship.getTransform().rotation());
	}

	// --- Liste des drones, préparation (lot 3, étapes 6 et 7) ------------------------------------------------------------------

	/** Drone lointain du test de mise en route, 320 blocs au nord : jamais dans les chunks du test de préparation (256). */
	static final BlockPos FAR_IDLE = new BlockPos(0, 40, -320);

	/**
	 * LIST (protection active) : seuls les drones que le joueur peut commander et dont une antenne active couvre son corps ; une ligne
	 * par commande à distance d'un drone chargé. Ni le drone d'un autre équipage ni un drone sans propriétaire n'y figurent. Antenne
	 * éteinte : plus listé. Débit : une liste par seconde.
	 */
	@GameTest(environment = VIEW, maxTicks = 200)
	public void listShowsOnlyJoinableDrones(GameTestHelper helper) {
		Probe pilot = RemoteControlGameTests.pilot(helper, GameType.SURVIVAL, "lister", false);
		Probe stranger = RemoteControlGameTests.pilot(helper, GameType.SURVIVAL, "other", false);
		Drone own = RemoteControlGameTests.slab(helper, pilot);
		Drone foreign = RemoteControlGameTests.slab(helper, RemoteControlGameTests.ABOVE_CEILING, stranger, storage -> { });
		Drone ownerless = RemoteControlGameTests.slab(helper, RemoteControlGameTests.ABOVE_CEILING.above(4), null, storage -> { });
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(own.ready(helper) && foreign.ready(helper) && ownerless.ready(helper), "drones prêts"))
			.thenExecute(() -> {
				helper.assertTrue(ShipOwnership.protectionActive(helper.getLevel().getServer()), "protection active");
				List<RemoteListPayload.Line> lines = RemoteCandidates.list(pilot);
				helper.assertValueEqual(lines.size(), 1, "une seule ligne : " + lines);
				RemoteListPayload.Line line = lines.getFirst();
				helper.assertValueEqual(line.ship(), own.ship().getUUID(), "son drone");
				helper.assertValueEqual(line.shipId(), own.ship().getId(), "drone chargé : identifiant d'entité");
				helper.assertValueEqual(line.control(), own.control(), "sa commande à distance");
				helper.assertValueEqual(line.range(), own.transmitter(helper).range(), "portée de son antenne");
				helper.assertValueEqual(line.distance(), (int) Math.round(RemoteViewGameTests.eye(own).distanceTo(pilot.position())), "distance");
				helper.assertTrue(lines.stream().noneMatch(l -> l.ship().equals(foreign.ship().getUUID()) || l.ship().equals(ownerless.ship().getUUID())),
					"ni le drone d'autrui ni le drone sans propriétaire");
				RateLimits.forget(pilot);
				helper.assertTrue(RemoteServerHandlers.onRequest(pilot, RemoteRequestPayload.list()), "liste demandée");
				helper.assertTrue(!RemoteServerHandlers.onRequest(pilot, RemoteRequestPayload.list()), "seconde liste dans la seconde refusée");
				own.transmitter(helper).configure(null, "", own.transmitter(helper).range(), false);
			})
			.thenWaitUntil(() -> helper.assertTrue(!own.transmitter(helper).isActive(), "antenne pas encore éteinte"))
			.thenExecute(() -> {
				helper.assertTrue(RemoteCandidates.list(pilot).isEmpty(), "antenne éteinte : plus listé");
				RemoteControlGameTests.cleanup(helper, List.of(pilot, stranger), own.ship(), foreign.ship(), ownerless.ship());
			})
			.thenSucceed();
	}

	/**
	 * Revue du lot 3, M-b : la portée n'est mesurée (liste des antennes de la construction relevée) que pour un vaisseau qui porte une
	 * commande à distance que le joueur peut prendre. Ni le vaisseau sans commande du joueur, ni le drone d'autrui ne la font relever ;
	 * son drone, si. Positions des commandes lues dans {@code ShipSeats}.
	 */
	@GameTest(environment = VIEW, maxTicks = 200)
	public void listMeasuresRangeOnlyForCommandableDrones(GameTestHelper helper) {
		Probe pilot = RemoteControlGameTests.pilot(helper, GameType.SURVIVAL, "lcost", false);
		Probe stranger = RemoteControlGameTests.pilot(helper, GameType.SURVIVAL, "lother", false);
		Drone own = RemoteControlGameTests.slab(helper, pilot);
		Drone foreign = RemoteControlGameTests.slab(helper, RemoteControlGameTests.ABOVE_CEILING, stranger, storage -> { });
		// Vaisseau du joueur sans commande à distance : antenne et batterie seulement.
		Drone relay = RemoteControlGameTests.slab(helper, RemoteControlGameTests.ABOVE_CEILING.above(4), pilot,
			storage -> storage.setBlockState(RemoteControlGameTests.CONTROL, Blocks.AIR.defaultBlockState()));
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(own.ready(helper) && foreign.transmitter(helper).isActive() && relay.transmitter(helper).isActive(),
				"vaisseaux prêts"))
			.thenExecute(() -> {
				try {
					helper.assertValueEqual(relay.ship().seats().remoteControlCount(), 0, "relais sans commande à distance");
					List<RemoteListPayload.Line> lines = RemoteCandidates.list(pilot);
					helper.assertTrue(lines.size() == 1 && lines.getFirst().ship().equals(own.ship().getUUID()), "son drone seul : " + lines);
					helper.assertTrue(!AntennaLink.isCached(relay.ship().blockEntityHost().context()), "portée mesurée pour un vaisseau sans commande");
					helper.assertTrue(!AntennaLink.isCached(foreign.ship().blockEntityHost().context()), "portée mesurée pour le drone d'autrui");
					helper.assertTrue(AntennaLink.isCached(own.ship().blockEntityHost().context()), "portée de son drone mesurée");
				} finally {
					RemoteControlGameTests.cleanup(helper, List.of(pilot, stranger), own.ship(), foreign.ship(), relay.ship());
				}
			})
			.thenSucceed();
	}

	/**
	 * Revue du lot 3, M-c : JOIN d'un drone à deux commandes à distance, la liste renvoyée pour choisir consomme le débit des listes :
	 * une LIST dans la même seconde est refusée. Le joueur est invité à choisir ; aucune session.
	 */
	@GameTest(environment = VIEW, maxTicks = 200)
	public void joinWithSeveralControlsSpendsTheListBudget(GameTestHelper helper) {
		Probe pilot = RemoteControlGameTests.pilot(helper, GameType.SURVIVAL, "lchoose", false);
		BlockPos second = new BlockPos(2, 1, 4);
		Drone drone = RemoteControlGameTests.slab(helper, RemoteControlGameTests.DRONE_ORIGIN, pilot,
			storage -> Footprints.put(storage, ModBlocks.REMOTE_CONTROL, second, ShapeOrientation.EAST_UP));
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(drone.ready(helper), "drone prêt"))
			.thenExecute(() -> {
				try {
					helper.assertValueEqual(drone.ship().seats().remoteControlCount(), 2, "deux commandes à distance");
					RateLimits.forget(pilot);
					pilot.clearMessages();
					helper.assertTrue(!RemoteServerHandlers.onRequest(pilot, RemoteRequestPayload.join(drone.ship().getUUID())), "pas de session");
					RemoteControlGameTests.assertTold(helper, pilot, "message.spacecraft.remote.join.choose", "choix demandé");
					helper.assertTrue(!RemoteSessions.hasSession(pilot), "aucune session");
					helper.assertTrue(!RemoteServerHandlers.onRequest(pilot, RemoteRequestPayload.list()), "LIST dans la seconde du JOIN refusée");
				} finally {
					RemoteControlGameTests.cleanup(helper, List.of(pilot), drone.ship());
				}
			})
			.thenSucceed();
	}

	/**
	 * Revue du lot 3, M-d : drone sans antenne propre, amarré par connecteur à un porteur du joueur qui en a une. Il est listé (sa
	 * commande, portée de l'antenne du porteur), joignable par son identifiant comme par celui du porteur (sa seule commande prise).
	 */
	@GameTest(environment = VIEW, maxTicks = 200)
	public void dockedDroneListedThroughCarrierAntenna(GameTestHelper helper) {
		Probe pilot = RemoteControlGameTests.pilot(helper, GameType.SURVIVAL, "docked", false);
		ShipBlockStorage carrierBlocks = DockingTests.simpleA();
		BlockPos carrierBattery = new BlockPos(0, 0, 1);
		BlockPos antenna = new BlockPos(1, 0, 1);
		carrierBlocks.setBlockState(carrierBattery, ModBlocks.BATTERY.defaultBlockState());
		carrierBlocks.setBlockState(antenna, ModBlocks.ANTENNA.defaultBlockState());
		ShipBlockStorage droneBlocks = DockingTests.simpleB();
		BlockPos control = new BlockPos(1, 1, 0);
		BlockPos droneBattery = new BlockPos(1, 0, 1);
		Footprints.put(droneBlocks, ModBlocks.REMOTE_CONTROL, control, ShapeOrientation.EAST_UP);
		droneBlocks.setBlockState(droneBattery, ModBlocks.BATTERY.defaultBlockState());
		DockingTests.Pair pair = DockingTests.facingPair(helper, new BlockPos(2, 2, 3), carrierBlocks, droneBlocks, new Vector3d(), 0.0);
		ShipEntity carrier = pair.a();
		ShipEntity drone = pair.b();
		carrier.setOwner(pilot.getUUID(), pilot.getScoreboardName());
		drone.setOwner(pilot.getUUID(), pilot.getScoreboardName());
		RemoteControlGameTests.charge(helper, carrier, carrierBattery);
		RemoteControlGameTests.charge(helper, drone, droneBattery);
		DockingService docking = DockingTests.docking(helper);
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(TopologyTests.hosted(helper, drone, control, RemoteControlBlockEntity.class).isPowered()
				&& TopologyTests.hosted(helper, carrier, antenna, TransmitterBlockEntity.class).isActive()
				&& GpsRegistry.get(helper.getLevel().getServer()).find(carrier.getUUID(), antenna).map(GpsEntry::active).orElse(false)
				&& docking.isReady(carrier, DockingTests.CONNECTOR_A) && docking.isReady(drone, DockingTests.CONNECTOR_B), "porteur et drone prêts"))
			.thenExecute(() -> helper.assertValueEqual(docking.lockForTests(carrier, DockingTests.CONNECTOR_A, drone, DockingTests.CONNECTOR_B),
				DockingService.LockResult.LOCKED, "amarrage"))
			.thenExecute(() -> {
				try {
					List<RemoteListPayload.Line> lines = RemoteCandidates.list(pilot);
					helper.assertValueEqual(lines.size(), 1, "une ligne : " + lines);
					RemoteListPayload.Line line = lines.getFirst();
					helper.assertTrue(line.ship().equals(drone.getUUID()) && line.shipId() == drone.getId() && line.control().equals(control),
						"commande du drone amarré : " + line);
					helper.assertValueEqual(line.range(), TopologyTests.hosted(helper, carrier, antenna, TransmitterBlockEntity.class).range(),
						"portée de l'antenne du porteur");
					helper.assertTrue(RemoteCandidates.candidate(pilot, drone.getUUID()) != null, "drone joignable par son identifiant");
					RateLimits.forget(pilot);
					helper.assertTrue(RemoteServerHandlers.onRequest(pilot, RemoteRequestPayload.join(carrier.getUUID())), "porteur joint");
					helper.assertTrue(RemoteSessions.isPilotOf(pilot, drone), "commande du drone amarré prise");
					helper.assertTrue(RemoteSessions.release(pilot), "main rendue");
					RateLimits.forget(pilot);
					helper.assertTrue(RemoteServerHandlers.onRequest(pilot, RemoteRequestPayload.join(drone.getUUID())), "drone joint");
					helper.assertTrue(RemoteSessions.isPilotOf(pilot, drone), "drone pris par son identifiant");
				} finally {
					RemoteControlGameTests.cleanup(helper, List.of(pilot), carrier, drone);
				}
			})
			.thenSucceed();
	}

	/**
	 * Correction de M-d : drone sans antenne propre, amarré par connecteur à une station (grille du monde) du joueur qui en a une. Avant
	 * l'amarrage, rien n'est listé ; amarré, sa commande est listée avec la portée de l'antenne de la station, il est joignable par son
	 * identifiant et pris en main ; l'antenne de la station éteinte, la session finit au contrôle suivant (plus de signal). Station posée
	 * par le joueur : depuis la revue du lot 7 (I-f), seules les antennes de son équipage relient un drone.
	 */
	@GameTest(environment = VIEW, maxTicks = 300)
	public void dockedDroneListedThroughStationAntenna(GameTestHelper helper) {
		Probe pilot = RemoteControlGameTests.pilot(helper, GameType.SURVIVAL, "station", false);
		BlockPos stationBattery = new BlockPos(2, 1, 3);
		BlockPos stationAntenna = new BlockPos(2, 2, 3);
		BlockPos port = new BlockPos(3, 1, 3);
		helper.setBlock(stationBattery, ModBlocks.BATTERY);
		helper.getBlockEntity(stationBattery, BatteryBlockEntity.class).setStored(BlockDefinitions.BATTERY.capacityMWh());
		helper.setBlock(stationAntenna, ModBlocks.ANTENNA);
		helper.setBlock(port, DockingTests.connector(Direction.EAST));
		CameraLinkGameTests.own(helper, pilot, stationBattery, stationAntenna);
		BlockPos connector = BlockPos.ZERO;
		BlockPos control = new BlockPos(1, 0, 0);
		BlockPos droneBattery = new BlockPos(2, 0, 0);
		ShipBlockStorage droneBlocks = DockingTests.blocks(connector, DockingTests.connector(Direction.WEST), droneBattery,
			ModBlocks.BATTERY.defaultBlockState());
		Footprints.put(droneBlocks, ModBlocks.REMOTE_CONTROL, control, ShapeOrientation.EAST_UP);
		ShipEntity drone = DockingTests.spawn(helper, droneBlocks, port.east());
		drone.setPose(new Vector3d(drone.getTransform().position()).add(0.25, 0.0, 0.0), drone.getTransform().rotation());
		drone.setOwner(pilot.getUUID(), pilot.getScoreboardName());
		RemoteControlGameTests.charge(helper, drone, droneBattery);
		GpsEntry.Key key = GpsEntry.Key.world(helper.getLevel().dimension(), helper.absolutePos(stationAntenna));
		DockingService docking = DockingTests.docking(helper);
		long[] off = {0};
		helper.startSequence()
			.thenWaitUntil(() -> {
				GpsEntry entry = GpsRegistry.get(helper.getLevel().getServer()).get(key);
				helper.assertTrue(TopologyTests.hosted(helper, drone, control, RemoteControlBlockEntity.class).isPowered()
					&& helper.getBlockEntity(stationAntenna, TransmitterBlockEntity.class).isActive() && entry != null && entry.active(),
					"station et drone prêts");
			})
			.thenExecute(() -> {
				helper.assertTrue(RemoteCandidates.list(pilot).isEmpty(), "pas amarré : rien de listé");
				helper.assertTrue(RemoteCandidates.candidate(pilot, drone.getUUID()) == null, "pas amarré : pas joignable");
				helper.assertValueEqual(docking.lockForTests(null, helper.absolutePos(port), drone, connector), DockingService.LockResult.LOCKED,
					"amarrage à la station");
			})
			.thenExecute(() -> {
				List<RemoteListPayload.Line> lines = RemoteCandidates.list(pilot);
				helper.assertValueEqual(lines.size(), 1, "une ligne : " + lines);
				RemoteListPayload.Line line = lines.getFirst();
				helper.assertTrue(line.ship().equals(drone.getUUID()) && line.shipId() == drone.getId() && line.control().equals(control),
					"commande du drone amarré : " + line);
				helper.assertValueEqual(line.range(), helper.getBlockEntity(stationAntenna, TransmitterBlockEntity.class).range(),
					"portée de l'antenne de la station");
				RemoteCandidates.Candidate candidate = RemoteCandidates.candidate(pilot, drone.getUUID());
				helper.assertTrue(candidate != null && candidate.loaded() == drone, "drone joignable par son identifiant");
				RateLimits.forget(pilot);
				helper.assertTrue(RemoteServerHandlers.onRequest(pilot, RemoteRequestPayload.join(drone.getUUID())), "drone joint");
				helper.assertTrue(RemoteSessions.isPilotOf(pilot, drone), "commande du drone amarré prise");
				pilot.clearMessages();
				helper.getBlockEntity(stationAntenna, TransmitterBlockEntity.class).setEnabled(false);
				off[0] = helper.getLevel().getGameTime();
			})
			.thenWaitUntil(() -> helper.assertTrue(!RemoteSessions.hasSession(pilot), "session encore ouverte"))
			.thenExecute(() -> {
				try {
					helper.assertTrue(helper.getLevel().getGameTime() - off[0] <= RemoteRules.CHECK_INTERVAL_TICKS + 2,
						"fin au contrôle suivant : " + (helper.getLevel().getGameTime() - off[0]) + " ticks");
					RemoteControlGameTests.assertTold(helper, pilot, RemoteControlGameTests.ended(RemoteEnd.SIGNAL_LOST), "antenne de la station éteinte");
				} finally {
					RemoteControlGameTests.cleanup(helper, List.of(pilot), drone);
				}
			})
			.thenSucceed();
	}

	/**
	 * Revue du lot 7, I-f : la règle des caméras vaut pour les drones, un tiers amarré n'est pas un relais. Drone sans antenne propre,
	 * amarré à la station d'un autre joueur (batterie, antenne active, connecteur posés par lui) : il n'est ni listé, ni joignable par son
	 * identifiant, ni pris en main (prise directe refusée, hors de portée).
	 */
	@GameTest(environment = VIEW, maxTicks = 300)
	public void droneDockedToForeignStationUnreachable(GameTestHelper helper) {
		Probe pilot = RemoteControlGameTests.pilot(helper, GameType.SURVIVAL, "foreignSt", false);
		Probe stranger = RemoteControlGameTests.pilot(helper, GameType.SURVIVAL, "stranger", false);
		BlockPos stationBattery = new BlockPos(2, 1, 3);
		BlockPos stationAntenna = new BlockPos(2, 2, 3);
		BlockPos port = new BlockPos(3, 1, 3);
		helper.setBlock(stationBattery, ModBlocks.BATTERY);
		helper.getBlockEntity(stationBattery, BatteryBlockEntity.class).setStored(BlockDefinitions.BATTERY.capacityMWh());
		helper.setBlock(stationAntenna, ModBlocks.ANTENNA);
		helper.setBlock(port, DockingTests.connector(Direction.EAST));
		CameraLinkGameTests.own(helper, stranger, stationBattery, stationAntenna);
		BlockPos connector = BlockPos.ZERO;
		BlockPos control = new BlockPos(1, 0, 0);
		BlockPos droneBattery = new BlockPos(2, 0, 0);
		ShipBlockStorage droneBlocks = DockingTests.blocks(connector, DockingTests.connector(Direction.WEST), droneBattery,
			ModBlocks.BATTERY.defaultBlockState());
		Footprints.put(droneBlocks, ModBlocks.REMOTE_CONTROL, control, ShapeOrientation.EAST_UP);
		ShipEntity drone = DockingTests.spawn(helper, droneBlocks, port.east());
		drone.setPose(new Vector3d(drone.getTransform().position()).add(0.25, 0.0, 0.0), drone.getTransform().rotation());
		drone.setOwner(pilot.getUUID(), pilot.getScoreboardName());
		RemoteControlGameTests.charge(helper, drone, droneBattery);
		GpsEntry.Key key = GpsEntry.Key.world(helper.getLevel().dimension(), helper.absolutePos(stationAntenna));
		DockingService docking = DockingTests.docking(helper);
		helper.startSequence()
			.thenWaitUntil(() -> {
				GpsEntry entry = GpsRegistry.get(helper.getLevel().getServer()).get(key);
				helper.assertTrue(TopologyTests.hosted(helper, drone, control, RemoteControlBlockEntity.class).isPowered()
					&& helper.getBlockEntity(stationAntenna, TransmitterBlockEntity.class).isActive() && entry != null && entry.active(),
					"station et drone prêts");
			})
			.thenExecute(() -> helper.assertValueEqual(docking.lockForTests(null, helper.absolutePos(port), drone, connector),
				DockingService.LockResult.LOCKED, "amarrage à la station d'autrui"))
			.thenExecute(() -> {
				try {
					helper.assertTrue(RemoteCandidates.list(pilot).isEmpty(), "drone amarré chez autrui : rien de listé");
					helper.assertTrue(RemoteCandidates.candidate(pilot, drone.getUUID()) == null, "drone amarré chez autrui : pas joignable");
					RateLimits.forget(pilot);
					helper.assertTrue(!RemoteServerHandlers.onRequest(pilot, RemoteRequestPayload.join(drone.getUUID())), "jointure refusée");
					helper.assertTrue(!RemoteSessions.take(pilot, drone, control).accepted(), "prise directe refusée : hors de portée");
					helper.assertTrue(!RemoteSessions.hasSession(pilot), "aucune session");
				} finally {
					RemoteControlGameTests.cleanup(helper, List.of(pilot, stranger), drone);
				}
			})
			.thenSucceed();
	}

	/**
	 * JOIN : le drone d'un autre équipage est refusé comme un drone inconnu (refus générique, sans nom, aucune préparation) ; son
	 * propre drone chargé et simulé est pris en main tout de suite, depuis sa seule commande à distance.
	 */
	@GameTest(environment = VIEW, maxTicks = 200)
	public void joinRefusesForeignDroneAndTakesOwn(GameTestHelper helper) {
		Probe pilot = RemoteControlGameTests.pilot(helper, GameType.SURVIVAL, "joiner", false);
		Probe stranger = RemoteControlGameTests.pilot(helper, GameType.SURVIVAL, "owner", false);
		Drone own = RemoteControlGameTests.slab(helper, pilot);
		Drone foreign = RemoteControlGameTests.slab(helper, RemoteControlGameTests.ABOVE_CEILING, stranger, storage -> { });
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(own.ready(helper) && foreign.ready(helper), "drones prêts"))
			.thenExecute(() -> {
				try {
					RateLimits.forget(pilot);
					pilot.clearMessages();
					helper.assertTrue(!RemoteServerHandlers.onRequest(pilot, RemoteRequestPayload.join(foreign.ship().getUUID())), "drone d'autrui refusé");
					Object[] args = RemoteControlGameTests.chatArgs(pilot, RemoteControlGameTests.REFUSED_UNAVAILABLE);
					helper.assertTrue(args != null && args.length == 0, "refus générique, sans nom");
					helper.assertTrue(!RemotePreload.isPending(pilot) && !RemoteSessions.hasSession(pilot), "ni préparation ni session");
					pilot.clearMessages();
					helper.assertTrue(RemoteServerHandlers.onRequest(pilot, RemoteRequestPayload.join(own.ship().getUUID())), "son drone joint");
					RemoteControlGameTests.assertControls(helper, pilot, own);
				} finally {
					RemoteControlGameTests.cleanup(helper, List.of(pilot, stranger), own.ship(), foreign.ship());
				}
			})
			.thenSucceed();
	}

	/**
	 * Préparation d'un drone hors zone : le drone, réellement déchargé avec son chunk, est rechargé par le ticket de préparation au
	 * chunk de sa dernière position connue, mis en route, puis pris en main ; tickets de la préparation rendus, ceux du drone posés,
	 * vue centrée sur lui. Drone hors de la grille des tests ({@link #LONE_FAR}) : rien d'un autre lot ne retient son chunk.
	 */
	@GameTest(environment = PRELOAD, maxTicks = 700)
	public void preloadLoadsFarDrone(GameTestHelper helper) {
		Probe pilot = RemoteControlGameTests.pilot(helper, GameType.SURVIVAL, "preload", false);
		ServerLevel level = helper.getLevel();
		Hold hold = new Hold(helper, LONE_FAR.offset(2, 0, 2));
		Drone[] drone = new Drone[1];
		ChunkPos[] chunk = new ChunkPos[1];
		helper.onEachTick(() -> {
			hold.tick();
			client(pilot);
		});
		helper.startSequence()
			.thenWaitUntil(() -> {
				// Chunks neufs, générés loin de la grille : pause des fils de génération (P8, lot B), comme les stations lointaines.
				boolean ready = hold.ready();
				if (!ready) {
					OrbitGameTests.letLoadersWork();
				}
				helper.assertTrue(ready, "zone du drone pas encore chargée");
			})
			.thenExecute(() -> drone[0] = RemoteControlGameTests.slab(helper, LONE_FAR, pilot, storage -> { }))
			.thenWaitUntil(() -> helper.assertTrue(drone[0].ready(helper) && GpsRegistry.get(level.getServer())
				.find(drone[0].ship().getUUID(), drone[0].antenna()).map(GpsEntry::active).orElse(false), "drone prêt, antenne au registre"))
			.thenExecute(hold::release)
			.thenWaitUntil(() -> helper.assertTrue(drone[0].ship().isRemoved(), "drone pas encore déchargé"))
			.thenExecute(() -> {
				UUID uuid = drone[0].ship().getUUID();
				helper.assertValueEqual(drone[0].ship().getRemovalReason(), Entity.RemovalReason.UNLOADED_TO_CHUNK, "rangé avec son chunk");
				helper.assertTrue(level.getEntity(uuid) == null, "plus chargé");
				ShipRegistry.Entry entry = ShipRegistry.get(level.getServer()).get(uuid);
				helper.assertTrue(entry != null, "drone noté au registre");
				chunk[0] = ChunkPos.containing(BlockPos.containing(entry.position()));
				RateLimits.forget(pilot);
				pilot.clearMessages();
				helper.assertTrue(RemoteServerHandlers.onRequest(pilot, RemoteRequestPayload.join(uuid)), "préparation lancée");
				helper.assertTrue(RemotePreload.isPending(pilot), "préparation en cours");
				helper.assertValueEqual(SharedTickets.holders(level, RemotePreload.TICKET, chunk[0], RemotePreload.RADIUS), 1, "ticket de recherche");
				RemoteControlGameTests.assertTold(helper, pilot, "message.spacecraft.remote.join.linking", "liaison annoncée");
			})
			.thenWaitUntil(() -> helper.assertTrue(RemoteSessions.hasSession(pilot), "session pas encore commencée"))
			.thenExecute(() -> {
				ShipEntity reloaded = level.getEntity(drone[0].ship().getUUID()) instanceof ShipEntity ship ? ship : null;
				try {
					helper.assertTrue(reloaded != null && RemoteSessions.isPilotOf(pilot, reloaded), "session sur le drone rechargé");
					helper.assertTrue(!RemotePreload.isPending(pilot), "préparation terminée");
					helper.assertValueEqual(SharedTickets.holders(level, RemotePreload.TICKET, chunk[0], RemotePreload.RADIUS), 0, "ticket de recherche rendu");
					ChunkPos shipChunk = ChunkPos.containing(reloaded.blockPosition());
					helper.assertValueEqual(SharedTickets.holders(level, RemotePreload.WARMUP, shipChunk, ShipChunkTicket.SIMULATION_RADIUS), 0,
						"ticket de mise en route rendu");
					helper.assertTrue(reloaded.ticketChunk() != null, "tickets du drone posés");
					helper.assertValueEqual(center(pilot), ChunkPos.containing(BlockPos.containing(
						reloaded.getTransform().toWorld(Vec3.atCenterOf(drone[0].control())))), "vue centrée sur le drone");
				} finally {
					RemoteControlGameTests.cleanup(helper, List.of(pilot), reloaded == null ? new ShipEntity[0] : new ShipEntity[] {reloaded});
				}
			})
			.thenSucceed();
	}

	/**
	 * Revue finale, M-3 : sans protection des biens, la liste ne montre pas à un joueur hors de l'équipage les drones d'autrui hors zone,
	 * et il ne peut pas les joindre : même règle de confiance des antennes que pour un drone chargé ({@code AntennaLink#trustedOwner}).
	 * Leur propriétaire les voit ; le sien et un drone sans propriétaire (sans protection) restent listés. Drones hors zone : notés au
	 * registre des vaisseaux et leur antenne au registre GPS, jamais ajoutés au monde.
	 */
	@GameTest(environment = PRELOAD, maxTicks = 40)
	public void farListHidesStrangersUnloadedDrones(GameTestHelper helper) {
		Probe pilot = RemoteControlGameTests.pilot(helper, GameType.SURVIVAL, "farList", false);
		Probe stranger = RemoteControlGameTests.pilot(helper, GameType.SURVIVAL, "farOwner", false);
		ServerLevel level = helper.getLevel();
		ShipRegistry ships = ShipRegistry.get(level.getServer());
		GpsRegistry gps = GpsRegistry.get(level.getServer());
		List<UUID> ghosts = new ArrayList<>();
		helper.startSequence()
			.thenExecute(() -> {
				try {
					helper.assertTrue(!ShipOwnership.protectionActive(level.getServer()) && RemoteSettings.farView(), "sans protection, vue lointaine");
					UUID theirs = farDrone(helper, stranger, "autrui", 0, ghosts);
					UUID mine = farDrone(helper, pilot, "mien", 6, ghosts);
					UUID nobody = farDrone(helper, null, "personne", 12, ghosts);
					java.util.Set<UUID> seen = new java.util.HashSet<>();
					RemoteCandidates.list(pilot).forEach(line -> seen.add(line.ship()));
					helper.assertTrue(!seen.contains(theirs), "drone d'autrui hors zone : pas listé (" + seen + ")");
					helper.assertTrue(RemoteCandidates.candidate(pilot, theirs) == null, "drone d'autrui hors zone : pas joignable");
					helper.assertTrue(seen.contains(mine), "son drone hors zone : listé (" + seen + ")");
					helper.assertTrue(seen.contains(nobody), "drone hors zone sans propriétaire, sans protection : listé (" + seen + ")");
					helper.assertTrue(RemoteCandidates.list(stranger).stream().anyMatch(line -> line.ship().equals(theirs)),
						"son propriétaire le voit");
				} finally {
					for (UUID ghost : ghosts) {
						ships.remove(ghost);
						gps.removeShip(ghost);
					}
					RemoteControlGameTests.cleanup(helper, List.of(pilot, stranger));
				}
			})
			.thenSucceed();
	}

	/**
	 * Revue du build de la 0.3.0 : sans protection des biens, le drone chargé d'un autre équipage, relié par sa propre antenne, passe la
	 * même règle de confiance des antennes ({@code AntennaLink#trustedOwner}) que son porteur ou un drone hors zone. Un joueur hors de
	 * l'équipage ne peut pas le joindre (refus générique, sans nom, aucune préparation ni ticket) ; un opérateur et son propriétaire,
	 * si. L'antenne d'un vaisseau a pour propriétaire effectif celui du vaisseau ({@code GridOwners#ownerOf}), quel qu'en soit le poseur.
	 */
	@GameTest(environment = PRELOAD, maxTicks = 200)
	public void loadedStrangerDroneNotJoinableByItsOwnAntenna(GameTestHelper helper) {
		Probe pilot = RemoteControlGameTests.pilot(helper, GameType.SURVIVAL, "ownAnt", false);
		Probe operator = RemoteControlGameTests.pilot(helper, GameType.SURVIVAL, "ownAntOp", true);
		Probe stranger = RemoteControlGameTests.pilot(helper, GameType.SURVIVAL, "ownAntOwner", false);
		Drone drone = RemoteControlGameTests.slab(helper, RemoteControlGameTests.ABOVE_CEILING, stranger, storage -> { });
		ShipEntity ship = drone.ship();
		TestCleanups.always(helper, () -> RemoteControlGameTests.cleanup(helper, List.of(pilot, operator, stranger), ship));
		helper.onEachTick(() -> {
			client(pilot);
			client(operator);
			client(stranger);
		});
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(drone.ready(helper), "drone pas encore prêt"))
			.thenExecute(() -> {
				ServerLevel level = helper.getLevel();
				helper.assertTrue(!ShipOwnership.protectionActive(level.getServer()) && RemoteSettings.farView(), "sans protection, vue lointaine");
				helper.assertTrue(ShipOwnership.mayPilot(pilot, ship), "sans protection : droit de piloter (la confiance seule refuse)");
				helper.assertTrue(GpsRegistry.get(level.getServer()).entries().stream().anyMatch(entry -> entry.ship().isPresent()
					&& entry.ship().get().equals(ship.getUUID()) && entry.active() && entry.position().distanceTo(pilot.position()) <= entry.range()),
					"son antenne active couvre le corps");
				helper.assertTrue(RemoteCandidates.candidate(pilot, ship.getUUID()) == null, "drone d'autrui chargé : pas joignable par son antenne");
				pilot.clearMessages();
				helper.assertValueEqual(RemotePreload.join(pilot, ship.getUUID()), RemotePreload.Outcome.REFUSED, "jonction refusée");
				RemoteControlGameTests.assertTold(helper, pilot, RemoteRules.Refusal.DRONE_UNAVAILABLE.messageKey(), "refus générique");
				helper.assertTrue(!RemotePreload.isPending(pilot) && !RemoteSessions.hasSession(pilot), "ni préparation ni session");
				helper.assertTrue(RemoteCandidates.candidate(operator, ship.getUUID()) != null, "un opérateur le joint");
				helper.assertTrue(RemoteCandidates.candidate(stranger, ship.getUUID()) != null, "son propriétaire le joint");
			})
			.thenSucceed();
	}

	/**
	 * Drone hors zone de {@code owner} (null : sans propriétaire), à 40 m au-dessus du corps, décalé de {@code dx} : vaisseau jamais ajouté
	 * au monde, noté au registre des vaisseaux, antenne active au registre GPS. Son identifiant, aussi ajouté à {@code ghosts}.
	 */
	private static UUID farDrone(GameTestHelper helper, @Nullable ServerPlayer owner, String name, int dx, List<UUID> ghosts) {
		ServerLevel level = helper.getLevel();
		BlockPos at = helper.absolutePos(RemoteControlGameTests.FEET.offset(dx, 40, 0));
		ShipEntity ship = ShipEntity.create(level, RemoteControlGameTests.cross(true), at);
		if (owner != null) {
			ship.setOwner(owner.getUUID(), owner.getScoreboardName());
		}
		ghosts.add(ship.getUUID());
		ShipRegistry.get(level.getServer()).update(ship);
		GpsRegistry.get(level.getServer()).update(new GpsEntry(Optional.of(ship.getUUID()), level.dimension(), BlockPos.ZERO, TransmitterKind.ANTENNA,
			name, 2000, true, Vec3.atCenterOf(at), level.getGameTime()));
		return ship.getUUID();
	}

	/**
	 * Préparation sans réponse (émetteur au registre GPS, vaisseau jamais chargé) : échec annoncé après {@code WAIT_TICKS}, ticket
	 * rendu, aucune session ; une nouvelle liaison tout de suite est refusée (attente de 5 s).
	 */
	@GameTest(environment = PRELOAD, maxTicks = 300)
	public void preloadTimesOut(GameTestHelper helper) {
		Probe pilot = RemoteControlGameTests.pilot(helper, GameType.SURVIVAL, "ghost", false);
		ServerLevel level = helper.getLevel();
		UUID ghost = UUID.randomUUID();
		Vec3 at = Vec3.atCenterOf(helper.absolutePos(RemoteControlGameTests.FEET.offset(0, 40, 256)));
		GpsEntry antenna = new GpsEntry(Optional.of(ghost), level.dimension(), BlockPos.ZERO, TransmitterKind.ANTENNA, "Fantôme", 2000, true, at,
			level.getGameTime());
		GpsRegistry registry = GpsRegistry.get(level.getServer());
		registry.update(antenna);
		ChunkPos chunk = ChunkPos.containing(BlockPos.containing(at));
		helper.startSequence()
			.thenExecute(() -> {
				RateLimits.forget(pilot);
				pilot.clearMessages();
				helper.assertTrue(RemoteCandidates.candidate(pilot, ghost) != null, "émetteur joignable (protection coupée)");
				helper.assertTrue(RemoteServerHandlers.onRequest(pilot, RemoteRequestPayload.join(ghost)), "préparation lancée");
				helper.assertValueEqual(SharedTickets.holders(level, RemotePreload.TICKET, chunk, RemotePreload.RADIUS), 1, "ticket de recherche");
			})
			.thenWaitUntil(() -> helper.assertTrue(!RemotePreload.isPending(pilot), "préparation pas encore échouée"))
			.thenExecute(() -> {
				try {
					RemoteControlGameTests.assertTold(helper, pilot, "message.spacecraft.remote.join.timeout", "échec annoncé");
					helper.assertValueEqual(SharedTickets.holders(level, RemotePreload.TICKET, chunk, RemotePreload.RADIUS), 0, "ticket rendu");
					helper.assertTrue(!RemoteSessions.hasSession(pilot), "aucune session");
					RateLimits.forget(pilot);
					helper.assertTrue(!RemoteServerHandlers.onRequest(pilot, RemoteRequestPayload.join(ghost)), "nouvelle liaison trop tôt");
					RemoteControlGameTests.assertTold(helper, pilot, "message.spacecraft.remote.join.wait", "attente annoncée");
					helper.assertTrue(!RemotePreload.isPending(pilot), "pas de nouvelle préparation");
				} finally {
					registry.remove(antenna.key());
					RemoteControlGameTests.cleanup(helper, List.of(pilot));
				}
			})
			.thenSucceed();
	}

	/**
	 * Drone chargé mais hors des chunks simulés (chunk seulement chargé, son propre ticket rendu) : sans mise en route, sa commande
	 * se lirait non alimentée. La prise en main le met en route, puis la session commence.
	 */
	@GameTest(environment = PRELOAD, maxTicks = 400)
	public void takeWarmsUpLoadedIdleDrone(GameTestHelper helper) {
		Probe pilot = RemoteControlGameTests.pilot(helper, GameType.SURVIVAL, "idle", false);
		ServerLevel level = helper.getLevel();
		Hold hold = new Hold(helper, FAR_IDLE.offset(2, 0, 2));
		Drone[] drone = new Drone[1];
		helper.onEachTick(hold::tick);
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(hold.ready(), "zone du drone pas encore chargée"))
			.thenExecute(() -> drone[0] = RemoteControlGameTests.slab(helper, FAR_IDLE, pilot, storage -> { }))
			.thenWaitUntil(() -> helper.assertTrue(drone[0].ready(helper), "drone prêt"))
			.thenExecute(hold::releaseSimulation)
			.thenWaitUntil(() -> helper.assertTrue(!level.isPositionEntityTicking(drone[0].ship().blockPosition()), "drone pas encore figé"))
			.thenExecute(() -> {
				helper.assertTrue(!drone[0].ship().isRemoved(), "drone toujours chargé");
				helper.assertTrue(!RemotePreload.simulated(drone[0].ship()), "drone hors des chunks simulés");
				RateLimits.forget(pilot);
				pilot.clearMessages();
				helper.assertTrue(RemoteServerHandlers.onRequest(pilot, RemoteRequestPayload.take(drone[0].ship().getId(), drone[0].control())),
					"mise en route lancée");
				helper.assertTrue(!RemoteSessions.hasSession(pilot) && RemotePreload.isPending(pilot), "session après la mise en route");
			})
			.thenWaitUntil(() -> helper.assertTrue(RemoteSessions.hasSession(pilot), "session pas encore commencée"))
			.thenExecute(() -> {
				try {
					RemoteControlGameTests.assertControls(helper, pilot, drone[0]);
					helper.assertTrue(!RemotePreload.isPending(pilot), "préparation terminée");
				} finally {
					hold.release();
					RemoteControlGameTests.cleanup(helper, List.of(pilot), drone[0].ship());
				}
			})
			.thenSucceed();
	}
}
