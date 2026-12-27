package com.spacecraft.test.client;

import com.mojang.authlib.GameProfile;
import com.spacecraft.SpaceCraft;
import com.spacecraft.client.ship.ClientShipState;
import com.spacecraft.client.space.ghost.ClientGhosts;
import com.spacecraft.client.suit.FlightMotion;
import com.spacecraft.client.suit.JetpackPose;
import com.spacecraft.network.payload.BodyOrientationPayload;
import com.spacecraft.network.payload.GhostPlayerPayload;
import com.spacecraft.registry.ModAttachments;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.attach.ServerShipAttachments;
import com.spacecraft.ship.attach.ShipAttachable;
import com.spacecraft.ship.attach.ShipAttachment;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.space.orbit.PlayerTransit;
import com.spacecraft.space.orbit.ShipTransfer;
import com.spacecraft.space.slice.SpaceSliceLevels;
import com.spacecraft.space.slice.SpaceSlices;
import com.spacecraft.space.slice.ghost.GhostSettings;
import com.spacecraft.space.slice.ghost.SliceGhostService;
import com.spacecraft.space.transit.TransitPlan;
import com.spacecraft.test.AtmoThrusters;
import com.spacecraft.survival.SuitService;
import com.spacecraft.survival.SuitState;
import com.spacecraft.survival.look.SuitLook;
import com.spacecraft.survival.orientation.BodyOrientation;
import com.spacecraft.survival.orientation.ServerBodyOrientation;
import com.spacecraft.test.Cockpits;
import io.netty.channel.embedded.EmbeddedChannel;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Queue;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.game.ServerboundPlayerLoadedPacket;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.portal.TeleportTransition;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.joml.Vector3d;
import org.jspecify.annotations.Nullable;

/**
 * Fantômes de la tranche voisine dans un vrai monde solo (P6C_DESIGN §J, étape 12) : les vraies tranches 0 et +1, un observateur
 * en spectateur dans la tranche 0, à quelques dizaines de blocs sous la frontière (y 2 032).
 * <ul>
 *   <li>{@code tranche_01_fantome_vaisseau} : navette de la tranche +1 juste au-dessus de la frontière (bas à y −2 010), vue en
 *       contre-plongée depuis y 2 030 de la tranche 0 : fantôme à y + 4 064 au millième près, maillé ; ni dans {@code ShipManager},
 *       ni touché par un rayon, ni visé par le réticule ;</li>
 *   <li>fantôme en mouvement : pas réguliers d'un tick à l'autre (interpolation), même position que le serveur à l'arrêt ;</li>
 *   <li>{@code tranche_02_fantome_joueur} : joueur fictif de la tranche +1, jetpack allumé, incliné (orientation libre, roulis 70°),
 *       casque, plastron et épée : fantôme dessiné avec sa peau, son équipement et son orientation ;</li>
 *   <li>{@code tranche_06_vaisseau_qui_passe} : un vaisseau de la tranche 0, piloté par un joueur fictif assis et portant un
 *       second joueur fictif attaché sur son pont, monte et passe la frontière par un <b>vrai passage</b> (P6C étape 6 :
 *       {@code OrbitTransitions}, {@code ShipTransfer}) pendant que l'observateur reste de l'autre côté : il reste dessiné à
 *       chaque image (en vrai, en fantôme provisoire, puis en fantôme du serveur), sans saut du Y global affiché, le fantôme
 *       reprend le maillage et la file de poses du vrai vaisseau, sa première pose porte la vitesse recopiée par le transfert,
 *       et l'équipage apparaît en
 *       fantômes portés par le vaisseau (assis, attaché) ;</li>
 *   <li>{@code tranche_03_relais} : l'observateur passe à son tour dans la tranche +1 par un vrai passage de joueur seul
 *       ({@code PlayerTransit}) : le vrai vaisseau reprend le maillage de son fantôme, section par section, sans image sans
 *       géométrie ni saut du Y global affiché ;</li>
 *   <li><b>boucle verticale</b> (P6C_DESIGN, « Boucle verticale ») : l'observateur au bas de la tranche −7 voit une navette du
 *       haut de la +7 en fantôme, 4 064 blocs sous son y local ({@code boucle_01_fantome}) ; un vaisseau inoccupé de la −7 descend
 *       et passe par la boucle dans la +7 par un vrai passage : il reste dessiné à chaque image (vrai, fantôme provisoire, puis
 *       fantôme de la +7), sans saut du Y global affiché ({@code boucle_02_vaisseau_qui_passe}) ;</li>
 *   <li>débit reçu par l'observateur (au plus 256 Kio sur toute seconde) et coût du service et du dessin, consignés.</li>
 * </ul>
 * Les passages entre tranches sont actifs dans ce monde réel : rien n'est simulé. Solo seulement (le serveur dédié de test
 * partage le port 25565).
 */
public class SliceGhostClientGameTest implements FabricClientGameTest {
	private static final int X = 2000;
	private static final int Z = 2000;
	private static final ResourceKey<Level> SLICE0 = SpaceSliceLevels.key(0);
	private static final ResourceKey<Level> SLICE1 = SpaceSliceLevels.key(1);
	/** Tranches extrêmes, voisines par la boucle verticale : le haut de la +7 borde le bas de la −7. */
	private static final ResourceKey<Level> SLICE_TOP = SpaceSliceLevels.key(SpaceSlices.DEFAULT_RANGE.highest());
	private static final ResourceKey<Level> SLICE_BOTTOM = SpaceSliceLevels.key(SpaceSlices.DEFAULT_RANGE.lowest());
	private static final double EYE = 1.62;
	/** Poste de pilotage et pieds du joueur attaché du vaisseau piloté ({@link #crewDeck}), en coordonnées locales. */
	private static final BlockPos COCKPIT = new BlockPos(2, 1, 0);
	private static final Vec3 WALKER_FEET = new Vec3(1.5, 1.0, 3.5);
	/** Au-dessus du pont, sans appui : le pilote y vole au jetpack avant de se rasseoir. */
	private static final Vec3 HOVER_FEET = new Vec3(3.5, 2.5, 3.5);
	/** Vitesse du vaisseau piloté qui passe la frontière (m/s) : surtout verticale, un peu de dérive à recopier. */
	private static final Vector3d CROSSING_VELOCITY = new Vector3d(0.4, 5.0, -0.2);
	/** Actions en fin de tick serveur (phase par défaut, comme la file des transitions) ; vraies une fois faites. */
	private static final Queue<BooleanSupplier> END_OF_TICK = new ConcurrentLinkedQueue<>();
	private static boolean hooked;
	/** UUID du joueur du client de test. */
	private static UUID observerId;

	@Override
	public void runTest(ClientGameTestContext context) {
		if (!ClientTestFilter.enabled(this)) {
			return;
		}
		hook();
		context.runOnClient(minecraft -> HudVisibility.hide(minecraft, true));
		try (TestSingleplayerContext world = context.worldBuilder().create()) {
			TestServerContext server = world.getServer();
			world.getConnection().waitForChunksRender();
			server.runCommand("spacecraft space @a");
			context.waitFor(minecraft -> minecraft.level != null && minecraft.level.dimension() == SLICE0, 600);
			observerId = context.computeOnClient(minecraft -> minecraft.player.getUUID());
			server.runCommand("gamemode spectator @a");
			server.runCommand(String.format(Locale.ROOT, "execute in %s run forceload add %d %d %d %d", SLICE1.identifier(), X - 48, Z - 48, X + 48, Z + 48));
			server.runOnServer(s -> SliceGhostService.resetCostMeasures());
			lookAt(server, SLICE0, new Vec3(X - 3.5, 2040.0, Z + 9.5), new Vec3(X + 11.5, 2055.5, Z + 23.5));
			context.waitTicks(20);

			List<UUID> ships = new ArrayList<>();
			List<UUID> fakePlayers = new ArrayList<>();
			UUID shuttle = shipGhost(context, server);
			ships.add(shuttle);
			movingGhost(context, server, shuttle);
			fakePlayers.add(playerGhost(context, server));
			ships.add(pilotedShipPasses(context, server, fakePlayers));
			observerPasses(context, server, shuttle);
			loopGhosts(context, server);
			report(context, server);

			server.runOnServer(s -> {
				for (UUID id : fakePlayers) {
					ServerPlayer other = s.getPlayerList().getPlayer(id);
					if (other != null) {
						other.stopRiding();
						s.getPlayerList().remove(other);
					}
				}
				for (UUID id : ships) {
					for (ServerLevel level : List.of(s.getLevel(SLICE0), s.getLevel(SLICE1))) {
						if (level.getEntity(id) instanceof ShipEntity ship) {
							ship.discard();
						}
					}
				}
			});
			server.runCommand(String.format(Locale.ROOT, "execute in %s run forceload remove all", SLICE1.identifier()));
			server.runCommand("spacecraft space return @a");
			context.waitFor(minecraft -> minecraft.level != null && minecraft.level.dimension() == Level.OVERWORLD, 600);
		} finally {
			ClientGhosts.watch(null);
			context.runOnClient(minecraft -> HudVisibility.hide(minecraft, false));
		}
	}

	// --- Vaisseau fantôme ------------------------------------------------------------------------------------------------

	private static UUID shipGhost(ClientGameTestContext context, TestServerContext server) {
		UUID id = server.computeOnServer(s -> {
			ServerLevel level = s.getLevel(SLICE1);
			ShipEntity ship = ShipEntity.create(level, shuttle(), new BlockPos(X + 8, -2010, Z + 18));
			if (!level.addFreshEntity(ship)) {
				throw new IllegalStateException("navette non ajoutée");
			}
			return ship.getUUID();
		});
		context.waitFor(minecraft -> ghost(id) != null && ghost(id).sections() > 0, 400);
		awaitGhostsSettled(context);
		context.waitTicks(5);
		double serverY = server.computeOnServer(s -> ship(s, SLICE1, id).getTransform().position().y());
		ClientGhosts.ShipView view = context.computeOnClient(minecraft -> ghost(id));
		expect(view.sourceSlice() == 1, "tranche source du fantôme : " + view.sourceSlice());
		expect(Math.abs(view.y() - (serverY + SpaceSlices.PITCH)) < 1.0e-6,
			String.format(Locale.ROOT, "fantôme à y %.6f au lieu de %.6f + 4 064", view.y(), serverY));
		String interaction = context.computeOnClient(minecraft -> {
			for (ShipEntity ship : ShipManager.get(minecraft.level).ships()) {
				if (ship.getUUID().equals(id)) {
					return "le fantôme est un vaisseau du niveau client";
				}
			}
			Vec3 eye = minecraft.player.getEyePosition();
			Vec3 center = new Vec3(view.x(), view.y(), view.z());
			if (ShipManager.get(minecraft.level).raycast(eye, center.add(center.subtract(eye))).isPresent()) {
				return "un rayon vers le fantôme touche un vaisseau";
			}
			if (minecraft.hitResult != null && minecraft.hitResult.getType() != HitResult.Type.MISS) {
				return "réticule sur " + minecraft.hitResult.getType();
			}
			return null;
		});
		expect(interaction == null, interaction);
		Shots.take(context, "tranche_01_fantome_vaisseau");
		ClientGhosts.RenderStats stats = context.computeOnClient(minecraft -> ClientGhosts.renderStats());
		expect(stats.shipFrames() > 0 && stats.shipQuads() > 0, "fantôme jamais dessiné : " + stats);
		SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[SliceGhostClientTest] navette fantôme : %d blocs, %d sections, y vu %.3f (serveur %.3f) ;"
				+ " %d images, %.1f quads par image", view.blocks(), view.sections(), view.y(), serverY, stats.shipFrames(),
			stats.shipQuads() / (double) stats.shipFrames()));
		return id;
	}

	/** Fantôme en mouvement : pas réguliers (−0,1 bloc par tick à 2 m/s), puis même position que le serveur à l'arrêt. */
	private static void movingGhost(ClientGameTestContext context, TestServerContext server, UUID id) {
		int posesBefore = context.computeOnClient(minecraft -> ClientGhosts.posesReceived);
		server.runOnServer(s -> ship(s, SLICE1, id).setVelocity(new Vector3d(0.0, 0.0, -2.0)));
		List<Double> zs = new ArrayList<>();
		for (int i = 0; i < 30; i++) {
			context.waitTick();
			zs.add(context.computeOnClient(minecraft -> ghost(id).z()));
		}
		server.runOnServer(s -> ship(s, SLICE1, id).setVelocity(new Vector3d()));
		context.waitTicks(15);
		double worst = 0.0;
		for (int i = 8; i < zs.size() - 1; i++) {
			worst = Math.max(worst, Math.abs(zs.get(i + 1) - zs.get(i) + 0.1));
		}
		double serverZ = server.computeOnServer(s -> ship(s, SLICE1, id).getTransform().position().z());
		double clientZ = context.computeOnClient(minecraft -> ghost(id).z());
		int poses = context.computeOnClient(minecraft -> ClientGhosts.posesReceived) - posesBefore;
		SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[SliceGhostClientTest] fantôme en mouvement : écart au pas régulier %.4f bloc,"
			+ " position finale %.6f (serveur %.6f), %d poses reçues", worst, clientZ, serverZ, poses));
		expect(worst < 0.03, "pas irréguliers du fantôme en mouvement : écart " + worst);
		expect(Math.abs(serverZ - clientZ) < 1.0e-6, "fantôme arrêté ailleurs que le vaisseau : " + clientZ + " / " + serverZ);
		expect(poses >= 25, "poses reçues pendant le mouvement : " + poses);
	}

	// --- Joueur fantôme --------------------------------------------------------------------------------------------------

	private static UUID playerGhost(ClientGameTestContext context, TestServerContext server) {
		Vec3 spot = new Vec3(X + 0.5, -2022.0, Z + 6.5);
		UUID id = server.computeOnServer(s -> {
			ServerPlayer mate = fakePlayer(s, s.getLevel(SLICE1), "Equipier", spot, 90.0F);
			SuitService.runtime(mate).set(SuitState.JETPACK_ON, true);
			mate.setItemSlot(EquipmentSlot.HEAD, new ItemStack(Items.IRON_HELMET));
			mate.setItemSlot(EquipmentSlot.CHEST, new ItemStack(Items.DIAMOND_CHESTPLATE));
			mate.setItemSlot(EquipmentSlot.MAINHAND, new ItemStack(Items.IRON_SWORD));
			return mate.getUUID();
		});
		lookAt(server, SLICE0, new Vec3(X - 4.5, 2041.0, Z + 6.5), new Vec3(X + 0.5, 2043.0, Z + 6.5));
		context.waitTicks(5);
		Quaterniond body = BodyOrientation.fromLook(90.0, 20.0, 70.0, new Quaterniond());
		// Comme un vrai client : l'orientation est renvoyée tous les 5 ticks (sans quoi le serveur la fait expirer).
		AtomicBoolean orienting = new AtomicBoolean(true);
		server.runOnServer(s -> {
			int[] tick = {0};
			END_OF_TICK.add(() -> {
				ServerPlayer mate = s.getPlayerList().getPlayer(id);
				if (!orienting.get() || mate == null) {
					return true;
				}
				if (tick[0]++ % 5 == 0) {
					ServerBodyOrientation.onPayload(mate, new BodyOrientationPayload(-1, (float) body.x, (float) body.y, (float) body.z, (float) body.w, 0.0F,
						BodyOrientationPayload.ACTIVE));
				}
				return false;
			});
		});
		context.waitTicks(3);
		boolean applied = server.computeOnServer(s -> s.getPlayerList().getPlayer(id).getAttached(ModAttachments.BODY_ORIENTATION) != null);
		expect(applied, "orientation libre du joueur fictif refusée par le serveur");
		long before = context.computeOnClient(minecraft -> ClientGhosts.renderStats().freeOrientationApplied());
		for (int i = 0; i < 200 && !context.computeOnClient(minecraft -> playerGhost(id) != null
			&& (playerGhost(id).flags() & GhostPlayerPayload.FREE_ORIENTATION) != 0); i++) {
			context.waitTick();
		}
		String diagnosis = server.computeOnServer(s -> {
			ServerPlayer observer = self(s);
			ServerPlayer mate = s.getPlayerList().getPlayer(id);
			return "observateur " + observer.level().dimension().identifier() + " " + observer.position() + " ; montrés " + SliceGhostService.shown(observer)
				+ " ; dernier état " + SliceGhostService.lastSent(observer, id) + " ; équipier " + mate.level().dimension().identifier() + " "
				+ mate.position() + " orientation " + mate.getAttached(ModAttachments.BODY_ORIENTATION) + " spectateur " + mate.isSpectator() + " vivant "
				+ mate.isAlive();
		});
		String clientSide = context.computeOnClient(minecraft -> "fantômes joueurs " + ClientGhosts.playerViews() + ", reçus " + ClientGhosts.playerUpdatesReceived);
		expect(context.computeOnClient(minecraft -> playerGhost(id) != null && (playerGhost(id).flags() & GhostPlayerPayload.FREE_ORIENTATION) != 0),
			"joueur fantôme incliné absent : " + diagnosis + " ; " + clientSide);
		context.waitTicks(10);
		ClientGhosts.PlayerView view = context.computeOnClient(minecraft -> playerGhost(id));
		ClientGhosts.RenderStats stats = context.computeOnClient(minecraft -> ClientGhosts.renderStats());
		expect(Math.abs(view.y() - (spot.y + SpaceSlices.PITCH)) < 1.0e-6, "joueur fantôme à y " + view.y());
		expect(stats.playersExtracted() > 0 && stats.freeOrientationApplied() > before, "joueur fantôme non dessiné incliné : " + stats);
		Shots.take(context, "tranche_02_fantome_joueur");
		// Sa pose de vol : les membres seulement, le corps est déjà orienté.
		FlightMotion.Pose flight = view.flight();
		expect(flight != null && flight.limbs() > 0.5F && flight.limbs() < 0.8F && flight.body() < 0.1F, "pose de vol du joueur fantôme : " + flight);
		// Sa tenue, composée en cours de route, arrive au fantôme sans qu'il reparaisse.
		expect(view.look() == null, "tenue d'un joueur qui n'en a pas : " + view.look());
		SuitLook look = SuitLook.DEFAULT.withEnabled(true);
		server.runOnServer(s -> s.getPlayerList().getPlayer(id).setAttached(ModAttachments.SUIT_LOOK, look));
		context.waitTicks(10);
		SuitLook shown = context.computeOnClient(minecraft -> playerGhost(id) == null ? null : playerGhost(id).look());
		expect(look.equals(shown), "tenue du joueur fantôme : " + shown);
		Shots.take(context, "tranche_02_fantome_joueur_tenue");
		silence(context, id, look);
		orienting.set(false);
		SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[SliceGhostClientTest] joueur fantôme à (%.2f ; %.2f ; %.2f), drapeaux %d ; %d extractions,"
			+ " %d inclinées", view.x(), view.y(), view.z(), view.flags(), stats.playersExtracted(), stats.freeOrientationApplied()));
		return id;
	}

	/**
	 * Silence du serveur assez long pour effacer le fantôme : la pose suivante le recrée avec ce qu'il portait, que le serveur, qui l'a
	 * déjà envoyé, ne renvoie pas.
	 */
	private static void silence(ClientGameTestContext context, UUID id, SuitLook look) {
		List<Item> worn = context.computeOnClient(minecraft -> items(playerGhost(id)));
		expect(worn.containsAll(List.of(Items.IRON_HELMET, Items.DIAMOND_CHESTPLATE, Items.IRON_SWORD)), "équipement du joueur fantôme : " + worn);
		int timeouts = context.computeOnClient(minecraft -> ClientGhosts.timeouts);
		// Une pose reçue juste avant le tick sauve le fantôme : on recommence.
		for (int i = 0; i < 20 && context.computeOnClient(minecraft -> ClientGhosts.timeouts) == timeouts; i++) {
			context.runOnClient(minecraft -> ClientGhosts.expirePlayers());
			context.waitTick();
		}
		expect(context.computeOnClient(minecraft -> ClientGhosts.timeouts) > timeouts, "fantôme gardé malgré le silence du serveur");
		context.waitFor(minecraft -> playerGhost(id) != null && !playerGhost(id).equipment().isEmpty(), 60);
		ClientGhosts.PlayerView back = context.computeOnClient(minecraft -> playerGhost(id));
		expect(look.equals(back.look()), "tenue du fantôme recréé : " + back.look());
		expect(worn.equals(items(back)), "équipement du fantôme recréé : " + items(back) + " au lieu de " + worn);
	}

	private static List<Item> items(ClientGhosts.@Nullable PlayerView view) {
		return view == null ? List.of() : view.equipment().stream().map(ItemStack::getItem).toList();
	}

	// --- Relais (vrais passages) -------------------------------------------------------------------------------------------

	/**
	 * Vrai passage d'un vaisseau piloté pendant que l'observateur reste dans la tranche 0 : un pont de 5 × 5 dont le poste de
	 * pilotage est occupé par un joueur fictif, un second joueur fictif attaché sur le pont, monte à 5 m/s (avec un peu de
	 * dérive) et passe la frontière (centre de masse au-delà de 2 048) ; la file des transitions le recrée dans la tranche +1 au
	 * même Y global, avec son équipage, en fin de tick serveur ({@code OrbitTransitions}, {@code ShipTransfer}). Suivi image par
	 * image et tick par tick : toujours dessiné, Y global continu (0,25 bloc par tick), maillage et file de poses repris par le
	 * fantôme, première pose du fantôme reçue du serveur à la vitesse du vaisseau (recopiée par le transfert), pilote et
	 * passager montrés en fantômes portés par le vaisseau (assis, attaché).
	 */
	private static UUID pilotedShipPasses(ClientGameTestContext context, TestServerContext server, List<UUID> fakePlayers) {
		lookAt(server, SLICE0, new Vec3(X - 34.5, 2000.0, Z - 6.5), new Vec3(X - 16.5, 2046.0, Z - 14.5));
		context.waitTicks(10);
		int transfersBefore = server.computeOnServer(s -> ShipTransfer.transfers);
		UUID[] ids = server.computeOnServer(s -> {
			ServerLevel level = s.getLevel(SLICE0);
			ShipEntity ship = ShipEntity.create(level, crewDeck(), new BlockPos(X - 20, 2036, Z - 20));
			if (!level.addFreshEntity(ship)) {
				throw new IllegalStateException("vaisseau piloté non ajouté");
			}
			ServerPlayer pilot = fakePlayer(s, level, "Pilote", new Vec3(X - 17.5, 2037.0, Z - 19.5), 0.0F);
			ServerPlayer walker = fakePlayer(s, level, "Passager", new Vec3(X - 18.5, 2037.0, Z - 16.5), 90.0F);
			pilot.setAttached(ModAttachments.SUIT_LOOK, SuitLook.DEFAULT.withEnabled(true));
			if (!ship.trySeat(pilot, COCKPIT).consumesAction()) {
				throw new IllegalStateException("pilote non assis");
			}
			if (!ServerShipAttachments.serverAttach(walker, ship, WALKER_FEET, 90.0F, 0.0F)) {
				throw new IllegalStateException("passager non attaché");
			}
			return new UUID[] {ship.getUUID(), pilot.getUUID(), walker.getUUID()};
		});
		UUID id = ids[0];
		UUID pilotId = ids[1];
		UUID walkerId = ids[2];
		fakePlayers.add(pilotId);
		fakePlayers.add(walkerId);
		context.waitFor(minecraft -> realMesh(minecraft, id) > 0, 200);
		ShipMeshes.awaitSettled(context, 40);
		int adoptedBefore = context.computeOnClient(minecraft -> ClientGhosts.adoptedFromReal);
		int[] provisionalsBefore = context.computeOnClient(minecraft -> new int[] {ClientGhosts.provisionals, ClientGhosts.provisionalsExpired});
		context.runOnClient(minecraft -> ClientGhosts.watch(id));
		server.runOnServer(s -> ship(s, SLICE0, id).setVelocity(new Vector3d(CROSSING_VELOCITY)));
		List<Double> ys = new ArrayList<>();
		Vec3 firstGhostVelocity = null;
		int firstGhostTick = -1;
		for (int i = 0; i < 90; i++) {
			context.waitTick();
			ys.add(context.computeOnClient(minecraft -> displayedGlobalY(minecraft, id)));
			if (firstGhostVelocity == null) {
				// Première pose du fantôme venue du serveur (après celles reprises du vrai vaisseau garé) : vitesse recopiée.
				ClientGhosts.ShipView view = context.computeOnClient(minecraft -> ghost(id));
				if (view != null && view.sourceSlice() == 1 && view.posesReceived() > 0) {
					firstGhostVelocity = view.latestVelocity();
					firstGhostTick = i;
				}
			}
		}
		int[] frames = context.computeOnClient(minecraft -> new int[] {ClientGhosts.watchedFrames, ClientGhosts.watchedFramesReal,
			ClientGhosts.watchedFramesGhost, ClientGhosts.watchedFramesMissing, ClientGhosts.adoptedFromReal, ClientGhosts.lastAdoptedSections,
			ClientGhosts.provisionals - provisionalsBefore[0], ClientGhosts.provisionalsExpired - provisionalsBefore[1]});
		context.runOnClient(minecraft -> ClientGhosts.watch(null));
		String crossing = server.computeOnServer(s -> {
			ShipEntity arrived = ship(s, SLICE1, id);
			if (arrived == null) {
				ShipEntity stayed = ship(s, SLICE0, id);
				return "vaisseau absent de la tranche +1 (y local dans la tranche 0 : " + (stayed == null ? "?" : stayed.getY()) + ")";
			}
			if (ShipTransfer.transfers == transfersBefore) {
				return "aucun transfert";
			}
			ServerPlayer pilot = s.getPlayerList().getPlayer(pilotId);
			if (pilot == null || pilot.level() != arrived.level() || pilot.getVehicle() != arrived) {
				return "pilote non rassis";
			}
			ServerPlayer walker = s.getPlayerList().getPlayer(walkerId);
			ShipAttachment attachment = walker == null ? null : ShipAttachable.of(walker);
			if (attachment == null || attachment.shipId != arrived.getId() || attachment.feet.distanceTo(WALKER_FEET) > 1.0e-9) {
				return "passager non ré-attaché aux mêmes pieds : " + attachment;
			}
			if (ShipTransfer.lastVelocityBefore.distanceTo(ShipTransfer.lastVelocityAfter) > 1.0e-9) {
				return "vitesse non conservée au transfert : " + ShipTransfer.lastVelocityBefore + " → " + ShipTransfer.lastVelocityAfter;
			}
			return String.format(Locale.ROOT, "ok, transfert %.2f ms, y local %.2f", ShipTransfer.lastDurationNanos / 1.0e6, arrived.getY());
		});
		ClientGhosts.PlayerView pilotGhost = context.computeOnClient(minecraft -> playerGhost(pilotId));
		ClientGhosts.PlayerView walkerGhost = context.computeOnClient(minecraft -> playerGhost(walkerId));
		server.runOnServer(s -> {
			ShipEntity ship = ship(s, SLICE1, id);
			if (ship != null) {
				ship.setVelocity(new Vector3d());
			}
		});
		double worst = 0.0;
		int gaps = 0;
		double step = CROSSING_VELOCITY.y * 0.05;
		for (int i = 4; i < ys.size() - 1; i++) {
			if (Double.isNaN(ys.get(i)) || Double.isNaN(ys.get(i + 1))) {
				gaps++;
				continue;
			}
			worst = Math.max(worst, Math.abs(ys.get(i + 1) - ys.get(i) - step));
		}
		ClientGhosts.ShipView view = context.computeOnClient(minecraft -> ghost(id));
		SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[SliceGhostClientTest] vaisseau piloté qui passe (vrai passage) : %s ; %d images (%d en vrai,"
				+ " %d en fantôme, %d sans) ; Y global de %.2f à %.2f, écart au pas %.4f, %d trous ; maillage repris par le fantôme %d fois"
				+ " (%d sections) ; fantômes provisoires %d (%d expirés) ; première pose du fantôme au tick %d, vitesse %s ; équipage fantôme : pilote %s,"
				+ " passager %s ; fantôme %s", crossing, frames[0], frames[1], frames[2], frames[3], ys.get(0), ys.get(ys.size() - 1), worst, gaps,
			frames[4] - adoptedBefore, frames[5], frames[6], frames[7], firstGhostTick, firstGhostVelocity, pilotGhost, walkerGhost, view));
		expect(crossing.startsWith("ok"), "vrai passage du vaisseau piloté : " + crossing);
		expect(view != null && view.sourceSlice() == 1, "vaisseau passé sans fantôme : " + view);
		expect(frames[4] > adoptedBefore && frames[5] > 0, "maillage du vrai vaisseau non repris par le fantôme");
		expect(frames[6] == 1 && frames[7] == 0, "fantôme provisoire au retrait du vaisseau : " + frames[6] + " créé(s), " + frames[7] + " expiré(s)");
		expect(view.framesWithoutGeometry() == 0, "images sans géométrie du fantôme : " + view.framesWithoutGeometry());
		expect(frames[3] == 0 && frames[1] > 0 && frames[2] > 0, "images sans le vaisseau pendant le passage : " + frames[3]);
		expect(gaps == 0 && worst < 0.08, "Y global affiché discontinu au passage : écart " + worst + ", " + gaps + " trou(s)");
		Vec3 expected = new Vec3(CROSSING_VELOCITY.x, CROSSING_VELOCITY.y, CROSSING_VELOCITY.z);
		expect(firstGhostVelocity != null && firstGhostVelocity.distanceTo(expected) < 1.0e-5, "vitesse de la première pose du fantôme : "
			+ firstGhostVelocity + " au lieu de " + expected);
		expect(pilotGhost != null && (pilotGhost.flags() & GhostPlayerPayload.FRAMED) != 0 && (pilotGhost.flags() & GhostPlayerPayload.SEATED) != 0,
			"pilote fantôme non assis dans le vaisseau : " + pilotGhost);
		expect(walkerGhost != null && (walkerGhost.flags() & GhostPlayerPayload.FRAMED) != 0 && (walkerGhost.flags() & GhostPlayerPayload.SEATED) == 0,
			"passager fantôme non porté par le vaisseau : " + walkerGhost);
		context.waitTicks(5);
		Shots.take(context, "tranche_06_vaisseau_qui_passe");
		pilotAtPost(context, server, pilotId);
		pilotTakesHisSeat(context, server, id, pilotId);
		return id;
	}

	/** Le pilote fantôme vole au-dessus du pont, le corps penché, puis se rassied : dès l'image où il est assis, rien ne reste de son vol. */
	private static void pilotTakesHisSeat(ClientGameTestContext context, TestServerContext server, UUID id, UUID pilotId) {
		expect(context.computeOnClient(minecraft -> playerGhost(pilotId).flight()) == null, "pose de vol d'un pilote fantôme assis");
		server.runOnServer(s -> {
			ServerPlayer pilot = s.getPlayerList().getPlayer(pilotId);
			pilot.stopRiding();
			SuitService.runtime(pilot).set(SuitState.JETPACK_ON, true);
			if (!ServerShipAttachments.serverAttach(pilot, ship(s, SLICE1, id), HOVER_FEET, 0.0F, 0.0F)) {
				throw new IllegalStateException("pilote non attaché au-dessus du pont");
			}
		});
		for (int i = 0; i < 100 && !context.computeOnClient(minecraft -> flies(playerGhost(pilotId))); i++) {
			context.waitTick();
		}
		ClientGhosts.PlayerView flying = context.computeOnClient(minecraft -> playerGhost(pilotId));
		expect(flies(flying) && (flying.flags() & GhostPlayerPayload.FRAMED) != 0, "pilote fantôme sans pose de vol au-dessus du pont : " + flying);
		server.runOnServer(s -> {
			if (!ship(s, SLICE1, id).trySeat(s.getPlayerList().getPlayer(pilotId), COCKPIT).consumesAction()) {
				throw new IllegalStateException("pilote non rassis");
			}
		});
		context.waitFor(minecraft -> playerGhost(pilotId) != null && (playerGhost(pilotId).flags() & GhostPlayerPayload.SEATED) != 0, 60);
		context.waitTick();
		ClientGhosts.PlayerView seated = context.computeOnClient(minecraft -> playerGhost(pilotId));
		expect((seated.flags() & GhostPlayerPayload.SEATED) != 0 && seated.flight() == null, "pose de vol gardée une fois assis : " + seated);
		expect(!context.computeOnClient(minecraft -> JetpackPose.known(pilotId)), "vol gardé en mémoire une fois assis : il reviendrait en se levant");
	}

	private static boolean flies(ClientGhosts.@Nullable PlayerView view) {
		return view != null && view.flight() != null && view.flight().limbs() > 0.9F && view.flight().body() > 0.9F;
	}

	/** De près, le pilote fantôme est dessiné dans le poste fermé comme un vrai pilote (poste reconnu dans le vaisseau fantôme). */
	private static void pilotAtPost(ClientGameTestContext context, TestServerContext server, UUID pilotId) {
		ClientGhosts.PlayerView pilot = context.computeOnClient(minecraft -> playerGhost(pilotId));
		Vec3 head = new Vec3(pilot.x(), pilot.y() + 1.4, pilot.z());
		lookAt(server, SLICE0, head.add(-1.6, -1.0, 2.4), head.add(0.0, -0.1, 0.0));
		context.waitTicks(20);
		long before = context.computeOnClient(minecraft -> ClientGhosts.renderStats().seatedAtPost());
		context.waitTicks(5);
		Shots.take(context, "tranche_07_pilote_fantome_au_poste");
		expect(context.computeOnClient(minecraft -> ClientGhosts.renderStats().seatedAtPost()) > before, "pilote fantôme dessiné hors de son poste");
	}

	/**
	 * Vrai passage de l'observateur (joueur seul, {@code PlayerTransit}) : passé en créatif (un spectateur ne passe pas), placé
	 * d'un coup au-delà du seuil de la tranche 0 (y 2 049) en regardant la navette fantôme, il est recréé dans la tranche +1 au
	 * même Y global en fin de tick serveur. Le vrai vaisseau reprend le maillage du fantôme section par section
	 * ({@code ShipMesh#adopt}), sans image sans géométrie ni saut du Y global affiché de la navette (immobile), et le fantôme
	 * disparaît.
	 */
	private static void observerPasses(ClientGameTestContext context, TestServerContext server, UUID id) {
		ClientGhosts.ShipView before = context.computeOnClient(minecraft -> ghost(id));
		expect(before != null, "navette fantôme absente avant le passage de l'observateur");
		Vec3 target = new Vec3(before.x(), before.y(), before.z());
		lookAt(server, SLICE0, new Vec3(X - 2.5, 2040.0, Z + 2.5), target);
		server.runOnServer(s -> self(s).setGameMode(GameType.CREATIVE));
		context.waitTicks(10);
		awaitGhostsSettled(context);
		int handoversBefore = context.computeOnClient(minecraft -> ClientGhosts.handovers);
		int ghostsBefore = context.computeOnClient(minecraft -> ClientGhosts.shipViews().size());
		int transitsBefore = server.computeOnServer(s -> PlayerTransit.transits);
		double globalBefore = context.computeOnClient(minecraft -> displayedGlobalY(minecraft, id));
		context.runOnClient(minecraft -> ClientGhosts.watch(id));
		// Au-delà du seuil d'un coup (téléportation dans la même tranche, même regard) : le passage suit en fin de tick serveur.
		lookAt(server, SLICE0, new Vec3(X - 2.5, 2049.0, Z + 2.5), target);
		List<Double> ys = new ArrayList<>();
		for (int i = 0; i < 400 && !context.computeOnClient(minecraft -> minecraft.level != null && minecraft.level.dimension() == SLICE1
			&& minecraft.gui.screen() == null && realMesh(minecraft, id) > 0); i++) {
			context.waitTick();
			ys.add(context.computeOnClient(minecraft -> displayedGlobalY(minecraft, id)));
		}
		for (int i = 0; i < 5; i++) {
			context.waitTick();
			ys.add(context.computeOnClient(minecraft -> displayedGlobalY(minecraft, id)));
		}
		String passage = server.computeOnServer(s -> {
			ServerPlayer player = self(s);
			if (PlayerTransit.transits == transitsBefore || PlayerTransit.lastKind != TransitPlan.Kind.SLICE_UP || player.level() != s.getLevel(SLICE1)) {
				return "pas de vrai passage (" + PlayerTransit.lastKind + ", " + player.level().dimension().identifier() + ")";
			}
			return String.format(Locale.ROOT, "ok, y local %.2f (Y global %.2f)", player.getY(), SpaceSlices.toGlobalY(1, player.getY()));
		});
		String result = context.computeOnClient(minecraft -> {
			ShipEntity real = realShip(minecraft, id);
			if (ClientGhosts.handovers - handoversBefore != ghostsBefore) {
				return "relais fantôme → vaisseau : " + (ClientGhosts.handovers - handoversBefore) + " pour " + ghostsBefore + " fantômes de la tranche +1";
			}
			if (ClientGhosts.lastHandoverTotalSections == 0 || ClientGhosts.lastHandoverReusedSections != ClientGhosts.lastHandoverTotalSections) {
				return "sections reprises : " + ClientGhosts.lastHandoverReusedSections + " / " + ClientGhosts.lastHandoverTotalSections;
			}
			// La navette elle-même (le dernier relais peut être celui d'un autre fantôme) : toutes ses sections, hélice comprise.
			if (real != null && ((ClientShipState) real.getClientExtension()).mesh().lastAdoptKept() != real.getStorage().sectionKeys().size()) {
				return "sections reprises de la navette : " + ((ClientShipState) real.getClientExtension()).mesh().lastAdoptKept() + " / "
					+ real.getStorage().sectionKeys().size();
			}
			if (real == null || ((ClientShipState) real.getClientExtension()).mesh().framesWithoutGeometry() != 0) {
				return "images sans géométrie du vrai vaisseau : " + (real == null ? "absent" : ((ClientShipState) real.getClientExtension()).mesh()
					.framesWithoutGeometry());
			}
			if (ghost(id) != null) {
				return "fantôme encore présent après le relais";
			}
			return null;
		});
		int[] handover = context.computeOnClient(minecraft -> {
			ShipEntity real = realShip(minecraft, id);
			return new int[] {ClientGhosts.lastHandoverReusedSections, ClientGhosts.lastHandoverTotalSections, ClientGhosts.watchedFrames,
				ClientGhosts.watchedFramesReal, ClientGhosts.watchedFramesGhost, ClientGhosts.watchedFramesMissing,
				real == null ? -1 : ((ClientShipState) real.getClientExtension()).mesh().lastAdoptKept(), real == null ? -1 : real.getStorage().sectionKeys().size()};
		});
		context.runOnClient(minecraft -> ClientGhosts.watch(null));
		double drift = 0.0;
		int gaps = 0;
		for (double y : ys) {
			if (Double.isNaN(y)) {
				gaps++;
			} else {
				drift = Math.max(drift, Math.abs(y - globalBefore));
			}
		}
		SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[SliceGhostClientTest] observateur passé (vrai passage) : %s ; relais %s ; sections reprises"
				+ " %d / %d (navette, hélice comprise : %d / %d) ; %d images (%d en vrai, %d en fantôme, %d sans) ; Y global de la navette %.3f, écart"
				+ " %.2e sur %d ticks, %d trous", passage, result == null ? "réussi" : result, handover[0], handover[1], handover[6], handover[7], handover[2],
			handover[3], handover[4], handover[5], globalBefore, drift, ys.size(), gaps));
		expect(passage.startsWith("ok"), "vrai passage de l'observateur : " + passage);
		expect(result == null, result);
		expect(handover[5] == 0, "images sans la navette pendant le passage de l'observateur : " + handover[5]);
		expect(gaps == 0 && drift < 1.0e-6, "Y global affiché de la navette discontinu au passage : écart " + drift + ", " + gaps + " trou(s)");
		Shots.take(context, "tranche_03_relais");
	}

	// --- Boucle verticale -------------------------------------------------------------------------------------------------

	/**
	 * Fantômes à travers la boucle verticale : l'observateur (spectateur) au bas de la tranche −7 voit la +7 au-dessous de lui.
	 * Une navette du haut de la +7 (bas à y 2 000) est montrée en fantôme de tranche source +7, 4 064 blocs sous son y local au
	 * millième près ; puis un pont inoccupé de la −7 descend à 5 m/s (un peu de dérive) et passe par la boucle dans la +7 (vrai
	 * passage) : toujours dessiné, en vrai puis en fantôme provisoire puis en fantôme de la +7, Y global affiché continu (pas de
	 * 0,25 bloc par tick dans le repère de l'observateur).
	 */
	private static void loopGhosts(ClientGameTestContext context, TestServerContext server) {
		server.runCommand(String.format(Locale.ROOT, "execute in %s run forceload add %d %d %d %d", SLICE_TOP.identifier(), X - 48, Z - 48, X + 48, Z + 48));
		server.runCommand(String.format(Locale.ROOT, "execute in %s run forceload add %d %d %d %d", SLICE_BOTTOM.identifier(), X - 48, Z - 48, X + 48, Z + 48));
		server.runOnServer(s -> self(s).setGameMode(GameType.SPECTATOR));
		lookAt(server, SLICE_BOTTOM, new Vec3(X - 3.5, -2030.0, Z + 9.5), new Vec3(X + 11.5, -2061.0, Z + 23.5));
		context.waitFor(minecraft -> minecraft.level != null && minecraft.level.dimension() == SLICE_BOTTOM && minecraft.gui.screen() == null, 600);
		context.waitTicks(20);
		List<UUID> created = new ArrayList<>();
		try {
			// Navette du haut de la +7, vue en fantôme depuis le bas de la −7.
			UUID shuttle = server.computeOnServer(s -> {
				ServerLevel level = s.getLevel(SLICE_TOP);
				ShipEntity ship = ShipEntity.create(level, shuttle(), new BlockPos(X + 8, 2000, Z + 18));
				if (!level.addFreshEntity(ship)) {
					throw new IllegalStateException("navette de la +7 non ajoutée");
				}
				return ship.getUUID();
			});
			created.add(shuttle);
			context.waitFor(minecraft -> ghost(shuttle) != null && ghost(shuttle).sections() > 0, 400);
			awaitGhostsSettled(context);
			context.waitTicks(5);
			double serverY = server.computeOnServer(s -> ship(s, SLICE_TOP, shuttle).getTransform().position().y());
			ClientGhosts.ShipView view = context.computeOnClient(minecraft -> ghost(shuttle));
			expect(view.sourceSlice() == SpaceSlices.DEFAULT_RANGE.highest(), "tranche source du fantôme par la boucle : " + view.sourceSlice());
			expect(Math.abs(view.y() - (serverY - SpaceSlices.PITCH)) < 1.0e-6,
				String.format(Locale.ROOT, "fantôme par la boucle à y %.6f au lieu de %.6f − 4 064", view.y(), serverY));
			Shots.take(context, "boucle_01_fantome");
			SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[SliceGhostClientTest] boucle : navette du haut de la +7 (y %.3f) vue du bas de la −7 à y %.3f",
				serverY, view.y()));

			// Pont inoccupé de la −7 qui descend et passe par la boucle dans la +7, suivi image par image.
			lookAt(server, SLICE_BOTTOM, new Vec3(X - 34.5, -2000.0, Z - 6.5), new Vec3(X - 16.5, -2046.0, Z - 14.5));
			context.waitTicks(10);
			int transfersBefore = server.computeOnServer(s -> ShipTransfer.transfers);
			UUID id = server.computeOnServer(s -> {
				ServerLevel level = s.getLevel(SLICE_BOTTOM);
				ShipEntity ship = ShipEntity.create(level, crewDeck(), new BlockPos(X - 20, -2036, Z - 20));
				if (!level.addFreshEntity(ship)) {
					throw new IllegalStateException("pont de la −7 non ajouté");
				}
				return ship.getUUID();
			});
			created.add(id);
			context.waitFor(minecraft -> realMesh(minecraft, id) > 0, 200);
			ShipMeshes.awaitSettled(context, 40);
			int[] provisionalsBefore = context.computeOnClient(minecraft -> new int[] {ClientGhosts.provisionals, ClientGhosts.provisionalsExpired});
			context.runOnClient(minecraft -> ClientGhosts.watch(id));
			Vector3d velocity = new Vector3d(0.2, -5.0, 0.1);
			server.runOnServer(s -> ship(s, SLICE_BOTTOM, id).setVelocity(velocity));
			List<Double> ys = new ArrayList<>();
			for (int i = 0; i < 90; i++) {
				context.waitTick();
				ys.add(context.computeOnClient(minecraft -> displayedGlobalY(minecraft, id)));
			}
			int[] frames = context.computeOnClient(minecraft -> new int[] {ClientGhosts.watchedFrames, ClientGhosts.watchedFramesReal,
				ClientGhosts.watchedFramesGhost, ClientGhosts.watchedFramesMissing, ClientGhosts.provisionals - provisionalsBefore[0],
				ClientGhosts.provisionalsExpired - provisionalsBefore[1]});
			context.runOnClient(minecraft -> ClientGhosts.watch(null));
			String crossing = server.computeOnServer(s -> {
				ShipEntity arrived = ship(s, SLICE_TOP, id);
				if (arrived == null) {
					ShipEntity stayed = ship(s, SLICE_BOTTOM, id);
					return "vaisseau absent de la tranche +7 (y local dans la −7 : " + (stayed == null ? "?" : stayed.getY()) + ")";
				}
				if (ShipTransfer.transfers == transfersBefore) {
					return "aucun transfert";
				}
				if (ShipTransfer.lastVelocityBefore.distanceTo(ShipTransfer.lastVelocityAfter) > 1.0e-9) {
					return "vitesse non conservée au transfert";
				}
				arrived.setVelocity(new Vector3d());
				return String.format(Locale.ROOT, "ok, transfert %.2f ms, y local dans la +7 %.2f", ShipTransfer.lastDurationNanos / 1.0e6, arrived.getY());
			});
			double worst = 0.0;
			int gaps = 0;
			double step = velocity.y * 0.05;
			for (int i = 4; i < ys.size() - 1; i++) {
				if (Double.isNaN(ys.get(i)) || Double.isNaN(ys.get(i + 1))) {
					gaps++;
					continue;
				}
				worst = Math.max(worst, Math.abs(ys.get(i + 1) - ys.get(i) - step));
			}
			ClientGhosts.ShipView passed = context.computeOnClient(minecraft -> ghost(id));
			SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[SliceGhostClientTest] vaisseau qui passe par la boucle (vrai passage −7 → +7) : %s ; %d images"
					+ " (%d en vrai, %d en fantôme, %d sans) ; Y global affiché de %.2f à %.2f, écart au pas %.4f, %d trous ; fantômes provisoires %d"
					+ " (%d expirés) ; fantôme %s", crossing, frames[0], frames[1], frames[2], frames[3], ys.get(0), ys.get(ys.size() - 1), worst, gaps,
				frames[4], frames[5], passed));
			expect(crossing.startsWith("ok"), "vrai passage par la boucle : " + crossing);
			expect(passed != null && passed.sourceSlice() == SpaceSlices.DEFAULT_RANGE.highest(), "vaisseau passé par la boucle sans fantôme de la +7 : "
				+ passed);
			expect(frames[3] == 0 && frames[1] > 0 && frames[2] > 0, "images sans le vaisseau pendant le passage par la boucle : " + frames[3]);
			expect(frames[5] == 0, "fantôme provisoire expiré sans relais : " + frames[5]);
			expect(gaps == 0 && worst < 0.08, "Y global affiché discontinu au passage par la boucle : écart " + worst + ", " + gaps + " trou(s)");
			context.waitTicks(5);
			Shots.take(context, "boucle_02_vaisseau_qui_passe");
		} finally {
			server.runOnServer(s -> {
				for (UUID id : created) {
					for (ResourceKey<Level> key : List.of(SLICE_TOP, SLICE_BOTTOM)) {
						if (s.getLevel(key).getEntity(id) instanceof ShipEntity ship) {
							ship.discard();
						}
					}
				}
			});
			server.runCommand(String.format(Locale.ROOT, "execute in %s run forceload remove all", SLICE_TOP.identifier()));
			server.runCommand(String.format(Locale.ROOT, "execute in %s run forceload remove all", SLICE_BOTTOM.identifier()));
		}
	}

	/** Débit reçu par l'observateur et coût du service (serveur) et du dessin des fantômes (client), consignés. */
	private static void report(ClientGameTestContext context, TestServerContext server) {
		String serverSide = server.computeOnServer(s -> {
			ServerPlayer player = self(s);
			SliceGhostService.Stats stats = SliceGhostService.stats(player);
			return String.format(Locale.ROOT, "%s ; service %.4f ms par tick en moyenne, max %.3f ms, %d contenus encodés", stats,
				SliceGhostService.averageTickNanos() / 1.0e6, SliceGhostService.maxTickNanos() / 1.0e6, SliceGhostService.encodedContents());
		});
		int maxRate = server.computeOnServer(s -> {
			SliceGhostService.Stats stats = SliceGhostService.stats(self(s));
			return stats == null ? 0 : stats.maxRateBytesPerSecond();
		});
		ClientGhosts.RenderStats stats = context.computeOnClient(minecraft -> ClientGhosts.renderStats());
		SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[SliceGhostClientTest] débit : %s ; dessin des vaisseaux fantômes %.4f ms par image"
				+ " (extraction et maillage, %d images), émission %.4f ms ; joueurs fantômes %.4f ms par image (%d images) ; contenus reçus %d (%d octets)",
			serverSide, stats.shipExtractNanos() / 1.0e6 / Math.max(1L, stats.shipFrames()), stats.shipFrames(),
			stats.shipEmitNanos() / 1.0e6 / Math.max(1L, stats.shipFrames()), stats.playerExtractNanos() / 1.0e6 / Math.max(1L, stats.playerFrames()),
			stats.playerFrames(), ClientGhosts.contentsReceived, ClientGhosts.contentBytesReceived));
		expect(maxRate <= GhostSettings.MAX_BYTES_PER_WINDOW, "débit sur une seconde : " + maxRate + " octets");
	}

	// --- Outils --------------------------------------------------------------------------------------------------------

	/** Branche (une fois) l'exécution des actions de fin de tick serveur, en phase par défaut (avant le service des fantômes). */
	private static void hook() {
		if (hooked) {
			return;
		}
		hooked = true;
		ServerTickEvents.END_SERVER_TICK.register(server -> {
			List<BooleanSupplier> pending = new ArrayList<>();
			BooleanSupplier action;
			while ((action = END_OF_TICK.poll()) != null) {
				pending.add(action);
			}
			for (BooleanSupplier each : pending) {
				if (!each.getAsBoolean()) {
					END_OF_TICK.add(each);
				}
			}
		});
	}

	/**
	 * Joueur fictif en survie (connexion sans client, chargement acquitté), placé en {@code feet} dans {@code level}. Sa
	 * connexion n'est pas tickée : il ne bouge que par le code du test, de son poste ou de son attache.
	 */
	private static ServerPlayer fakePlayer(MinecraftServer server, ServerLevel level, String name, Vec3 feet, float yaw) {
		CommonListenerCookie cookie = CommonListenerCookie.createInitial(new GameProfile(UUID.randomUUID(), name), false);
		ServerPlayer player = new ServerPlayer(server, level, cookie.gameProfile(), cookie.clientInformation());
		Connection connection = new Connection(PacketFlow.SERVERBOUND);
		new EmbeddedChannel(connection);
		server.getPlayerList().placeNewPlayer(connection, player, cookie);
		player.connection.handleAcceptPlayerLoad(new ServerboundPlayerLoadedPacket());
		player.setGameMode(GameType.SURVIVAL);
		player.teleport(new TeleportTransition(level, feet, Vec3.ZERO, yaw, 0.0F, TeleportTransition.DO_NOTHING));
		return player;
	}

	/** Place l'observateur (pieds) dans le niveau et l'oriente vers {@code target} (lui seul : le joueur fictif ne bouge pas). */
	private static void lookAt(TestServerContext server, ResourceKey<Level> level, Vec3 feet, Vec3 target) {
		Vec3 eye = feet.add(0.0, EYE, 0.0);
		Vec3 d = target.subtract(eye);
		float yaw = (float) Math.toDegrees(Math.atan2(-d.x, d.z));
		float pitch = (float) Math.toDegrees(-Math.atan2(d.y, Math.sqrt(d.x * d.x + d.z * d.z)));
		server.runOnServer(s -> self(s).teleport(new TeleportTransition(s.getLevel(level), feet, Vec3.ZERO, yaw, pitch, TeleportTransition.DO_NOTHING)));
	}

	/** Le joueur du client de test (l'observateur), et non un joueur fictif. */
	private static ServerPlayer self(MinecraftServer server) {
		ServerPlayer player = server.getPlayerList().getPlayer(observerId);
		if (player == null) {
			throw new IllegalStateException("joueur du client absent du serveur");
		}
		return player;
	}

	private static @Nullable ShipEntity ship(MinecraftServer server, ResourceKey<Level> level, UUID id) {
		ServerLevel serverLevel = server.getLevel(level);
		return serverLevel != null && serverLevel.getEntity(id) instanceof ShipEntity ship ? ship : null;
	}

	private static ClientGhosts.@Nullable ShipView ghost(UUID id) {
		for (ClientGhosts.ShipView view : ClientGhosts.shipViews()) {
			if (view.id().equals(id)) {
				return view;
			}
		}
		return null;
	}

	private static ClientGhosts.@Nullable PlayerView playerGhost(UUID id) {
		for (ClientGhosts.PlayerView view : ClientGhosts.playerViews()) {
			if (view.id().equals(id)) {
				return view;
			}
		}
		return null;
	}

	private static @Nullable ShipEntity realShip(Minecraft minecraft, UUID id) {
		if (minecraft.level == null) {
			return null;
		}
		for (ShipEntity ship : ShipManager.get(minecraft.level).ships()) {
			if (ship.getUUID().equals(id) && ship.getClientExtension() instanceof ClientShipState) {
				return ship;
			}
		}
		return null;
	}

	/** Sections installées du vrai vaisseau dans le niveau client (0 s'il n'y est pas). */
	private static int realMesh(Minecraft minecraft, UUID id) {
		ShipEntity ship = realShip(minecraft, id);
		return ship == null ? 0 : ((ClientShipState) ship.getClientExtension()).mesh().sections().size();
	}

	/** Y global affiché du vaisseau (vrai ou fantôme, pose du tick), NaN s'il n'est ni l'un ni l'autre. */
	private static double displayedGlobalY(Minecraft minecraft, UUID id) {
		int slice = SpaceSliceLevels.indexOf(minecraft.level).orElseThrow();
		ShipEntity real = realShip(minecraft, id);
		if (real != null && !Double.isNaN(((ClientShipState) real.getClientExtension()).playbackTick())) {
			return SpaceSlices.toGlobalY(slice, ((ClientShipState) real.getClientExtension()).currentTransform().position().y());
		}
		ClientGhosts.ShipView view = ghost(id);
		return view == null ? Double.NaN : SpaceSlices.toGlobalY(slice, view.y());
	}

	private static void awaitGhostsSettled(ClientGameTestContext context) {
		for (int i = 0; i < 40 && !context.computeOnClient(minecraft -> ClientGhosts.settled()); i++) {
			context.waitTick();
		}
	}

	/**
	 * Navette de 7 × 3 × 12 : coque d'armure légère, arrière d'armure lourde, verrière de fenêtres, bandes orange, quatre tuyères
	 * noires et, au milieu, un propulseur atmosphérique de 1×1×2 (rotor gardé dans le maillage du fantôme, retiré à bord : le
	 * relais fantôme ↔ vaisseau doit reprendre toutes les sections quand même). Créée directement, sans assemblage.
	 */
	private static ShipBlockStorage shuttle() {
		ShipBlockStorage storage = new ShipBlockStorage();
		BlockState armor = ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState();
		BlockState heavy = ModBlocks.HEAVY_ARMOR_BLOCK.defaultBlockState();
		BlockState window = ModBlocks.WINDOW_BLOCK.defaultBlockState();
		BlockState stripe = Blocks.CONCRETE.pick(DyeColor.ORANGE).defaultBlockState();
		BlockState nozzle = Blocks.CONCRETE.pick(DyeColor.BLACK).defaultBlockState();
		for (int z = 1; z <= 10; z++) {
			for (int x = 1; x <= 5; x++) {
				storage.setBlockState(new BlockPos(x, 0, z), armor);
				storage.setBlockState(new BlockPos(x, 2, z), z >= 8 && x >= 2 && x <= 4 ? window : armor);
			}
			storage.setBlockState(new BlockPos(0, 1, z), z == 4 || z == 5 ? stripe : armor);
			storage.setBlockState(new BlockPos(6, 1, z), z == 4 || z == 5 ? stripe : armor);
		}
		for (int x = 1; x <= 5; x++) {
			storage.setBlockState(new BlockPos(x, 1, 11), window);
			for (int y = 0; y <= 2; y++) {
				storage.setBlockState(new BlockPos(x, y, 0), heavy);
			}
		}
		for (int x : new int[] {1, 2, 4, 5}) {
			storage.setBlockState(new BlockPos(x, 1, -1), nozzle);
		}
		AtmoThrusters.put(storage, new BlockPos(3, 1, -1), Direction.NORTH);
		return storage;
	}

	/**
	 * Pont de 5 × 5 d'armure légère (rangée arrière orange) portant un poste de pilotage tourné vers le sud en {@link #COCKPIT} ;
	 * le pont reste libre au-dessus de {@link #WALKER_FEET} pour le joueur attaché. Sans entité de bloc (créé directement).
	 */
	private static ShipBlockStorage crewDeck() {
		ShipBlockStorage storage = new ShipBlockStorage();
		BlockState armor = ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState();
		BlockState stripe = Blocks.CONCRETE.pick(DyeColor.ORANGE).defaultBlockState();
		for (int x = 0; x < 5; x++) {
			for (int z = 0; z < 5; z++) {
				storage.setBlockState(new BlockPos(x, 0, z), z == 4 ? stripe : armor);
			}
		}
		Cockpits.put(storage, COCKPIT, Direction.SOUTH);
		return storage;
	}

	private static void expect(boolean condition, @Nullable String message) {
		if (!condition) {
			throw new AssertionError(message);
		}
	}
}
