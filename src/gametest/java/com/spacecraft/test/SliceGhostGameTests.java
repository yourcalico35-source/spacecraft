package com.spacecraft.test;

import com.mojang.authlib.GameProfile;
import com.spacecraft.SpaceCraft;
import com.spacecraft.network.payload.GhostPlayerPayload;
import com.spacecraft.network.payload.GhostRemovePayload;
import com.spacecraft.network.payload.GhostShipContentsPayload;
import com.spacecraft.network.payload.GhostShipDeltaPayload;
import com.spacecraft.network.payload.GhostShipPosePayload;
import com.spacecraft.paint.Paint;
import com.spacecraft.paint.PaintFinish;
import com.spacecraft.registry.ModAttachments;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.remote.RemoteView;
import com.spacecraft.remote.ViewAnchor;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.math.ShipTransform;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.space.SpaceRules;
import com.spacecraft.space.slice.SpaceSliceLevels;
import com.spacecraft.space.slice.SpaceSlices;
import com.spacecraft.space.slice.ghost.GhostSettings;
import com.spacecraft.space.slice.ghost.SliceGhostService;
import com.spacecraft.survival.SuitService;
import com.spacecraft.survival.SuitState;
import com.spacecraft.survival.look.SuitStatus;
import com.spacecraft.survival.orientation.BodyOrientationState;
import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.codec.DecoderException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.LockSupport;
import java.util.function.Consumer;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.Connection;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.game.ServerboundPlayerLoadedPacket;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.ParticleStatus;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.player.ChatVisiblity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.portal.TeleportTransition;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.joml.Vector3d;

/**
 * Fantômes de la tranche voisine, service serveur (P6C_DESIGN §J, étape 12). Le serveur de GameTest n'a pas l'espace : lot isolé
 * {@code space_ghosts}, où l'End joue la tranche 0 et le Nether la tranche 1, et où les joueurs fictifs sont servis comme
 * observateurs (payloads comptés, rien d'envoyé). Les observateurs ont une distance de vue de 4 chunks (portée horizontale de
 * 64 blocs) ; chaque test a sa colonne, à plus de 1 000 blocs des autres (les tests d'un lot tournent ensemble).
 * <ul>
 *   <li>sélection : bande de R_g = 256 blocs de part et d'autre de la frontière (signée : bande morte comprise), portée de suivi,
 *       décalage de +4 064 (repère de la tranche source et conversion), observateur loin de la frontière sans fantôme ;</li>
 *   <li>plafonds : 16 vaisseaux et 16 joueurs, les plus proches d'abord ;</li>
 *   <li>retrait : sortie de la bande, déconnexion, observateur éloigné de la frontière puis revenu, observateur sorti de la pile ;</li>
 *   <li>passage : vaisseau et joueur qui entrent dans le niveau de l'observateur ({@code ENTERED}), vaisseau qui repasse et
 *       redevient fantôme dans le tick même (sélection forcée), observateur qui passe ;</li>
 *   <li>joueur : regard, accroupi, orientation libre, équipement au premier envoi puis seulement s'il change ; spectateur et
 *       invisible exclus ;</li>
 *   <li>débit : 16 gros vaisseaux en mouvement, au plus 256 Kio sur toute seconde, contenus différés puis tous montrés ;</li>
 *   <li>boucle verticale : avec deux tranches, la voisine du dessous de l'End et celle du dessus du Nether passent par la
 *       boucle ; vaisseaux et joueurs vus à travers elle, 4 064 blocs plus bas ou plus haut, et changement de côté sans changement
 *       de niveau voisin.</li>
 *   <li>vue déportée (commande à distance) : la sélection suit l'œil de la vue, pas le corps.</li>
 * </ul>
 */
public class SliceGhostGameTests {
	private static final String SPACE_GHOSTS = "spacecraft-test:space_ghosts";
	private static final int VIEW_DISTANCE = 4;
	/** Origine des colonnes des tests (End et Nether), une par test, à 1 000 blocs d'écart. */
	private static final int BASE = 6000;
	/** Vaisseaux et joueurs créés par ce lancement (fil serveur). */
	private static final Set<UUID> CREATED = ConcurrentHashMap.newKeySet();

	// --- Sélection, rayon, décalage ------------------------------------------------------------------------------------

	/**
	 * Vaisseaux du Nether (tranche 1) vus depuis l'End (tranche 0) à y = 1 900 : dans la bande et à portée (montré, position
	 * convertie de +4 064 au mètre près du serveur), hors de la bande (332 blocs), hors de portée (80 blocs pour une vue de
	 * 64), dans la bande morte sous sa frontière (montré). Un observateur à y = 1 700 (332 blocs de la frontière) ne voit rien.
	 */
	@GameTest(environment = SPACE_GHOSTS, maxTicks = 1200)
	public void shipsNearTheBoundaryBecomeGhosts(GameTestHelper helper) {
		ServerLevel end = slice(helper, Level.END, 0);
		ServerLevel nether = slice(helper, Level.NETHER, 1);
		int x = BASE;
		int z = BASE;
		forceArea(nether, x - 48, z - 48, x + 48, z + 96, true);
		ServerPlayer observer = observer(helper, end, new Vec3(x + 0.5, 1900.0, z + 0.5));
		ServerPlayer far = observer(helper, end, new Vec3(x + 0.5, 1700.0, z + 0.5));
		ShipEntity[] ships = new ShipEntity[4];
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(ready(nether, x - 48, z - 48, x + 48, z + 96), "chunks du Nether pas encore chargés"))
			.thenExecute(() -> {
				clearLeftovers(nether, x - 48, z - 48, x + 48, z + 96);
				ships[0] = addShip(helper, nether, box(), new BlockPos(x + 10, -1950, z));
				ships[1] = addShip(helper, nether, box(), new BlockPos(x + 20, -1700, z));
				ships[2] = addShip(helper, nether, box(), new BlockPos(x, -1950, z + 80));
				ships[3] = addShip(helper, nether, box(), new BlockPos(x - 30, -2040, z));
			})
			.thenWaitUntil(() -> helper.assertTrue(indexed(nether, List.of(ships)), "vaisseaux pas encore chargés"))
			.thenExecute(SliceGhostService::requestSelection)
			.thenExecuteAfter(1, () -> {
				List<SliceGhostService.Shown> shown = SliceGhostService.shown(observer);
				helper.assertValueEqual(ids(shown), Set.of(ships[0].getUUID(), ships[3].getUUID()), "fantômes montrés (dans la bande, à portée)");
				for (SliceGhostService.Shown ghost : shown) {
					ShipEntity ship = ghost.id().equals(ships[0].getUUID()) ? ships[0] : ships[3];
					helper.assertValueEqual(ghost.sourceSlice(), 1, "tranche source");
					helper.assertTrue(Math.abs(ghost.y() - ship.getTransform().position().y()) < 1.0e-9, "position dans le repère source");
					double expected = ship.getTransform().position().y() + SpaceSlices.PITCH;
					helper.assertTrue(Math.abs(ghost.observerY(0) - expected) < 1.0e-9,
						"décalage de +4 064 : " + ghost.observerY(0) + " au lieu de " + expected);
					helper.assertTrue(Math.abs(ghost.x() - ship.getX()) < 1.0e-9 && Math.abs(ghost.z() - ship.getZ()) < 1.0e-9, "mêmes x et z");
				}
				SliceGhostService.Stats stats = SliceGhostService.stats(observer);
				helper.assertTrue(stats != null && stats.contents() == 2 && stats.poses() >= 2 && stats.removes() == 0, "compteurs : " + stats);
				helper.assertTrue(SliceGhostService.shown(far).isEmpty(), "observateur à 332 blocs de la frontière : aucun fantôme");
				SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[SliceGhostTest] sélection : %d fantôme(s) sur 4 vaisseaux, y vu %.3f et %.3f ;"
					+ " %s", shown.size(), shown.get(0).observerY(0), shown.get(1).observerY(0), stats));
				// Peindre un bloc d'un fantôme déjà montré : un changement part, pas le contenu entier.
				helper.assertTrue(ships[0].setPaint(BlockPos.ZERO, Paint.of(0x3366CC, PaintFinish.CHROME)), "bloc peint");
			})
			.thenWaitUntil(() -> {
				SliceGhostService.Stats stats = SliceGhostService.stats(observer);
				helper.assertTrue(stats != null && stats.deltas() == 1 && stats.contents() == 2, "peinture envoyée en un changement : " + stats);
			})
			.thenExecute(() -> {
				for (ShipEntity ship : ships) {
					ship.discard();
				}
				removePlayers(helper, observer, far);
				forceArea(nether, x - 48, z - 48, x + 48, z + 96, false);
			})
			.thenSucceed();
	}

	// --- Plafonds ------------------------------------------------------------------------------------------------------

	/** 20 vaisseaux et 17 joueurs dans la bande et à portée : 16 de chaque, les plus proches. */
	@GameTest(environment = SPACE_GHOSTS, maxTicks = 1200)
	public void ghostsAreCappedNearestFirst(GameTestHelper helper) {
		ServerLevel end = slice(helper, Level.END, 0);
		ServerLevel nether = slice(helper, Level.NETHER, 1);
		int x = BASE + 1000;
		int z = BASE;
		forceArea(nether, x - 16, z - 16, x + 64, z + 64, true);
		ServerPlayer observer = observer(helper, end, new Vec3(x + 0.5, 1990.0, z + 0.5));
		List<ShipEntity> ships = new ArrayList<>();
		List<ServerPlayer> players = new ArrayList<>();
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(ready(nether, x - 16, z - 16, x + 64, z + 64), "chunks du Nether pas encore chargés"))
			.thenExecute(() -> {
				clearLeftovers(nether, x - 16, z - 16, x + 64, z + 64);
				for (int i = 1; i <= 20; i++) {
					ships.add(addShip(helper, nether, box(), new BlockPos(x + 3 * i, -2000, z)));
				}
				for (int i = 1; i <= 17; i++) {
					players.add(fakePlayer(helper, "spectre-" + i, GameType.SURVIVAL, nether, new Vec3(x + 0.5, -2000.0, z + 0.5 + 3 * i)));
				}
			})
			.thenWaitUntil(() -> helper.assertTrue(indexed(nether, ships), "vaisseaux pas encore chargés"))
			.thenExecute(SliceGhostService::requestSelection)
			.thenExecuteAfter(1, () -> {
				List<SliceGhostService.Shown> shown = SliceGhostService.shown(observer);
				Set<UUID> expectedShips = new HashSet<>();
				for (int i = 0; i < GhostSettings.MAX_SHIPS; i++) {
					expectedShips.add(ships.get(i).getUUID());
				}
				Set<UUID> expectedPlayers = new HashSet<>();
				for (int i = 0; i < GhostSettings.MAX_PLAYERS; i++) {
					expectedPlayers.add(players.get(i).getUUID());
				}
				helper.assertValueEqual(ids(shown, GhostRemovePayload.SHIP), expectedShips, "16 vaisseaux les plus proches");
				helper.assertValueEqual(ids(shown, GhostRemovePayload.PLAYER), expectedPlayers, "16 joueurs les plus proches");
				SpaceCraft.LOGGER.info("[SliceGhostTest] plafonds : {} vaisseaux et {} joueurs montrés sur 20 et 17 ; {}",
					ids(shown, GhostRemovePayload.SHIP).size(), ids(shown, GhostRemovePayload.PLAYER).size(), SliceGhostService.stats(observer));
			})
			.thenExecute(() -> {
				ships.forEach(ShipEntity::discard);
				players.forEach(player -> helper.getLevel().getServer().getPlayerList().remove(player));
				removePlayers(helper, observer);
				forceArea(nether, x - 16, z - 16, x + 64, z + 64, false);
			})
			.thenSucceed();
	}

	// --- Retrait -------------------------------------------------------------------------------------------------------

	/**
	 * Retrait ({@code GONE}) : vaisseau sorti de la bande, joueur déconnecté, observateur éloigné de la frontière (puis revenu :
	 * de nouveau montré), observateur parti dans l'overworld (oublié du service).
	 */
	@GameTest(environment = SPACE_GHOSTS, maxTicks = 1200)
	public void ghostsAreRemoved(GameTestHelper helper) {
		ServerLevel end = slice(helper, Level.END, 0);
		ServerLevel nether = slice(helper, Level.NETHER, 1);
		int x = BASE + 2000;
		int z = BASE;
		forceArea(nether, x - 32, z - 32, x + 32, z + 32, true);
		ServerPlayer observer = observer(helper, end, new Vec3(x + 0.5, 1900.0, z + 0.5));
		ServerPlayer[] subject = new ServerPlayer[1];
		ShipEntity[] ships = new ShipEntity[2];
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(ready(nether, x - 32, z - 32, x + 32, z + 32), "chunks du Nether pas encore chargés"))
			.thenExecute(() -> {
				clearLeftovers(nether, x - 48, z - 48, x + 48, z + 96);
				ships[0] = addShip(helper, nether, box(), new BlockPos(x + 10, -1950, z));
				subject[0] = fakePlayer(helper, "partant", GameType.SURVIVAL, nether, new Vec3(x + 5.5, -1990.0, z + 0.5));
			})
			.thenWaitUntil(() -> helper.assertTrue(indexed(nether, List.of(ships[0])), "vaisseau pas encore chargé"))
			.thenExecute(SliceGhostService::requestSelection)
			.thenExecuteAfter(1, () -> helper.assertValueEqual(ids(SliceGhostService.shown(observer)), Set.of(ships[0].getUUID(), subject[0].getUUID()),
				"vaisseau et joueur montrés"))
			.thenExecute(() -> {
				Vector3d position = new Vector3d(ships[0].getTransform().position()).add(0.0, 950.0, 0.0);
				ships[0].setPose(position, ships[0].getTransform().rotation());
			})
			.thenWaitUntil(() -> helper.assertTrue(removed(observer, ships[0].getUUID(), GhostRemovePayload.GONE), "vaisseau sorti de la bande toujours montré"))
			.thenExecute(() -> helper.getLevel().getServer().getPlayerList().remove(subject[0]))
			.thenExecuteAfter(1, () -> helper.assertTrue(removed(observer, subject[0].getUUID(), GhostRemovePayload.GONE), "joueur déconnecté retiré au tick suivant"))
			.thenExecute(() -> {
				ships[1] = addShip(helper, nether, box(), new BlockPos(x - 10, -1950, z));
			})
			.thenWaitUntil(() -> helper.assertTrue(indexed(nether, List.of(ships[1])), "vaisseau pas encore chargé"))
			.thenExecute(SliceGhostService::requestSelection)
			.thenExecuteAfter(1, () -> helper.assertValueEqual(ids(SliceGhostService.shown(observer)), Set.of(ships[1].getUUID()), "second vaisseau montré"))
			.thenExecute(() -> observer.teleportTo(x + 0.5, 1000.0, z + 0.5))
			.thenExecuteAfter(1, () -> {
				helper.assertTrue(SliceGhostService.shown(observer).isEmpty(), "observateur loin de la frontière : plus de fantôme");
				helper.assertTrue(removed(observer, ships[1].getUUID(), GhostRemovePayload.GONE), "retrait du second vaisseau");
			})
			.thenExecute(() -> observer.teleportTo(x + 0.5, 1900.0, z + 0.5))
			.thenExecuteAfter(1, () -> helper.assertValueEqual(ids(SliceGhostService.shown(observer)), Set.of(ships[1].getUUID()),
				"revenu près de la frontière : montré de nouveau tout de suite"))
			.thenExecute(() -> observer.teleport(new TeleportTransition(helper.getLevel(), Vec3.atBottomCenterOf(helper.absolutePos(BlockPos.ZERO)), Vec3.ZERO,
				0.0F, 0.0F, TeleportTransition.DO_NOTHING)))
			.thenExecuteAfter(1, () -> {
				helper.assertTrue(SliceGhostService.stats(observer) == null, "observateur sorti de la pile : oublié");
				SpaceCraft.LOGGER.info("[SliceGhostTest] retraits vérifiés : sortie de bande, déconnexion, éloignement, retour, sortie de la pile");
			})
			.thenExecute(() -> {
				for (ShipEntity ship : ships) {
					ship.discard();
				}
				removePlayers(helper, observer);
				forceArea(nether, x - 32, z - 32, x + 32, z + 32, false);
			})
			.thenSucceed();
	}

	// --- Passage -------------------------------------------------------------------------------------------------------

	/**
	 * Passages (simulés par {@code Entity#teleport} au même Y global, comme le font {@code ShipTransfer} et {@code PlayerTransit} ;
	 * les vrais passages sont coupés dans ce lot, {@code TestHooks#sliceTransitsSuspended}, et vérifiés avec les fantômes par
	 * {@code SliceGhostClientGameTest}, étape 14) : vaisseau et
	 * joueur du Nether qui entrent dans l'End de l'observateur ({@code ENTERED}, dans le tick du passage) ; vaisseau qui repasse
	 * dans le Nether et redevient fantôme dans le tick même (sélection forcée par {@code ServerEntityLevelChangeEvents}) ;
	 * observateur qui passe à son tour dans le Nether (le vaisseau « entre » chez lui, le joueur resté dans l'End devient fantôme).
	 */
	@GameTest(environment = SPACE_GHOSTS, maxTicks = 1200)
	public void passagesHandOverInTheSameTick(GameTestHelper helper) {
		ServerLevel end = slice(helper, Level.END, 0);
		ServerLevel nether = slice(helper, Level.NETHER, 1);
		int x = BASE + 3000;
		int z = BASE;
		forceArea(nether, x - 32, z - 32, x + 32, z + 32, true);
		forceArea(end, x - 32, z - 32, x + 32, z + 32, true);
		ServerPlayer observer = observer(helper, end, new Vec3(x + 0.5, 1990.0, z + 0.5));
		ServerPlayer[] subject = new ServerPlayer[1];
		ShipEntity[] ship = new ShipEntity[1];
		UUID[] id = new UUID[1];
		long[] serviceTick = new long[1];
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(ready(nether, x - 32, z - 32, x + 32, z + 32) && ready(end, x - 32, z - 32, x + 32, z + 32),
				"chunks pas encore chargés"))
			.thenExecute(() -> {
				clearLeftovers(nether, x - 32, z - 32, x + 32, z + 32);
				clearLeftovers(end, x - 32, z - 32, x + 32, z + 32);
				ship[0] = addShip(helper, nether, box(), new BlockPos(x + 5, -2010, z));
				id[0] = ship[0].getUUID();
				subject[0] = fakePlayer(helper, "passeur", GameType.SURVIVAL, nether, new Vec3(x - 4.5, -1995.0, z + 0.5));
			})
			.thenWaitUntil(() -> helper.assertTrue(indexed(nether, List.of(ship[0])), "vaisseau pas encore chargé"))
			.thenExecute(SliceGhostService::requestSelection)
			.thenExecuteAfter(1, () -> helper.assertValueEqual(ids(SliceGhostService.shown(observer)), Set.of(id[0], subject[0].getUUID()), "fantômes montrés"))
			.thenExecute(() -> {
				serviceTick[0] = SliceGhostService.serviceTicks();
				ship[0] = moveShip(helper, ship[0], end);
			})
			.thenExecuteAfter(1, () -> {
				helper.assertValueEqual(SliceGhostService.serviceTicks(), serviceTick[0] + 1, "un seul tick du service");
				helper.assertTrue(removed(observer, id[0], GhostRemovePayload.ENTERED), "vaisseau entré chez l'observateur : ENTERED dans le tick du passage");
				helper.assertTrue(ship[0].level() == end && Math.abs(ship[0].getY() - (-2010 + SpaceSlices.PITCH + 1.0)) < 1.5, "vaisseau dans l'End, même Y global");
				subject[0].teleport(new TeleportTransition(end, subject[0].position().add(0.0, SpaceSlices.PITCH, 0.0), Vec3.ZERO, 0.0F, 0.0F,
					TeleportTransition.DO_NOTHING));
			})
			.thenExecuteAfter(1, () -> helper.assertTrue(removed(observer, subject[0].getUUID(), GhostRemovePayload.ENTERED),
				"joueur entré chez l'observateur : ENTERED"))
			.thenExecute(() -> {
				serviceTick[0] = SliceGhostService.serviceTicks();
				ship[0] = moveShip(helper, ship[0], nether);
			})
			.thenExecuteAfter(1, () -> {
				helper.assertValueEqual(SliceGhostService.serviceTicks(), serviceTick[0] + 1, "un seul tick du service");
				helper.assertTrue(ids(SliceGhostService.shown(observer)).contains(id[0]), "vaisseau repassé : fantôme dans le tick même du passage");
				observer.teleport(new TeleportTransition(nether, observer.position().subtract(0.0, SpaceSlices.PITCH, 0.0), Vec3.ZERO, 0.0F, 0.0F,
					TeleportTransition.DO_NOTHING));
			})
			.thenExecuteAfter(1, () -> {
				helper.assertTrue(removed(observer, id[0], GhostRemovePayload.ENTERED), "observateur passé : le vaisseau entre chez lui");
				helper.assertTrue(ids(SliceGhostService.shown(observer)).equals(Set.of(subject[0].getUUID())),
					"observateur passé : le joueur resté dans l'End devient fantôme : " + SliceGhostService.shown(observer) + " ; joueur "
						+ subject[0].getUUID() + " ; vaisseau " + id[0]);
				List<SliceGhostService.Shown> shown = SliceGhostService.shown(observer);
				helper.assertValueEqual(shown.getFirst().sourceSlice(), 0, "tranche source du nouveau fantôme");
				SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[SliceGhostTest] passages : retraits %s ; joueur vu à y %.2f depuis le Nether",
					SliceGhostService.removals(observer), shown.getFirst().observerY(1)));
			})
			.thenExecute(() -> {
				ship[0].discard();
				removePlayers(helper, observer, subject[0]);
				forceArea(nether, x - 32, z - 32, x + 32, z + 32, false);
				forceArea(end, x - 32, z - 32, x + 32, z + 32, false);
			})
			.thenSucceed();
	}

	// --- Joueurs -------------------------------------------------------------------------------------------------------

	/**
	 * Joueur fantôme : position (repère source), regard, accroupi, orientation libre (attachement {@code body_orientation}),
	 * équipement au premier envoi puis plus tant qu'il ne change pas, de nouveau quand il change ; spectateur et invisible exclus.
	 */
	@GameTest(environment = SPACE_GHOSTS, maxTicks = 1200)
	public void playerGhostsCarryLookEquipmentAndOrientation(GameTestHelper helper) {
		ServerLevel end = slice(helper, Level.END, 0);
		ServerLevel nether = slice(helper, Level.NETHER, 1);
		int x = BASE + 4000;
		int z = BASE;
		ServerPlayer observer = observer(helper, end, new Vec3(x + 0.5, 1990.0, z + 0.5));
		ServerPlayer[] players = new ServerPlayer[3];
		Quaterniond body = new Quaterniond().rotateY(Math.toRadians(30.0)).rotateZ(Math.toRadians(70.0));
		helper.startSequence()
			.thenExecute(() -> {
				ServerPlayer subject = fakePlayer(helper, "astronaute", GameType.SURVIVAL, nether, new Vec3(x + 3.5, -2000.0, z + 0.5));
				subject.setItemSlot(EquipmentSlot.HEAD, new ItemStack(Items.DIAMOND_HELMET));
				subject.setItemSlot(EquipmentSlot.MAINHAND, new ItemStack(Items.IRON_PICKAXE));
				subject.setYRot(135.0F);
				subject.setXRot(-20.0F);
				subject.setPose(Pose.CROUCHING);
				subject.setAttached(ModAttachments.BODY_ORIENTATION, BodyOrientationState.of(-1, body, 15.0));
				players[0] = subject;
				players[1] = fakePlayer(helper, "spectateur", GameType.SPECTATOR, nether, new Vec3(x - 2.5, -2000.0, z + 0.5));
				ServerPlayer invisible = fakePlayer(helper, "invisible", GameType.SURVIVAL, nether, new Vec3(x + 0.5, -2000.0, z + 3.5));
				invisible.setInvisible(true);
				players[2] = invisible;
				SliceGhostService.requestSelection();
			})
			.thenExecuteAfter(2, () -> {
				helper.assertValueEqual(ids(SliceGhostService.shown(observer)), Set.of(players[0].getUUID()), "seul le joueur visible est montré");
				GhostPlayerPayload sent = SliceGhostService.lastSent(observer, players[0].getUUID());
				helper.assertTrue(sent != null && sent.equipment() != null, "équipement au premier envoi");
				helper.assertTrue(sent.equipment().get(GhostPlayerPayload.SLOTS.indexOf(EquipmentSlot.HEAD)).is(Items.DIAMOND_HELMET), "casque");
				helper.assertTrue(sent.equipment().get(GhostPlayerPayload.SLOTS.indexOf(EquipmentSlot.MAINHAND)).is(Items.IRON_PICKAXE), "objet en main");
				helper.assertValueEqual(sent.sourceSlice(), 1, "tranche source");
				helper.assertTrue(Math.abs(sent.y() - -2000.0) < 1.0e-9 && sent.yaw() == 135.0F && sent.pitch() == -20.0F, "pieds et regard");
				helper.assertTrue(sent.has(GhostPlayerPayload.CROUCHING) && !sent.has(GhostPlayerPayload.FRAMED), "accroupi, sans vaisseau porteur");
				helper.assertTrue(sent.has(GhostPlayerPayload.FREE_ORIENTATION), "orientation libre transmise");
				Quaterniond received = new Quaterniond(sent.qx(), sent.qy(), sent.qz(), sent.qw());
				helper.assertTrue(Math.abs(Math.abs(received.dot(body)) - 1.0) < 1.0e-6, "même orientation libre : " + received + " / " + body);
				helper.assertTrue(Math.abs(sent.headPitch() - 15.0F) < 1.0e-4, "tangage de tête");
				players[0].teleportTo(x + 4.5, -2000.0, z + 0.5);
			})
			.thenExecuteAfter(1, () -> {
				GhostPlayerPayload sent = SliceGhostService.lastSent(observer, players[0].getUUID());
				helper.assertTrue(sent != null && sent.equipment() == null && Math.abs(sent.x() - (x + 4.5)) < 1.0e-9,
					"déplacement renvoyé sans l'équipement inchangé : " + sent + " (joueur en " + players[0].position() + ")");
				players[0].setItemSlot(EquipmentSlot.OFFHAND, new ItemStack(Items.SHIELD));
			})
			.thenExecuteAfter(1, () -> {
				GhostPlayerPayload sent = SliceGhostService.lastSent(observer, players[0].getUUID());
				helper.assertTrue(sent != null && sent.equipment() != null
					&& sent.equipment().get(GhostPlayerPayload.SLOTS.indexOf(EquipmentSlot.OFFHAND)).is(Items.SHIELD), "équipement changé : renvoyé");
				SpaceCraft.LOGGER.info("[SliceGhostTest] joueur fantôme : {} ; {}", sent, SliceGhostService.stats(observer));
				// Sans tenue, rien n'est parti ; son vol au jetpack, lui, s'annonce, puis sa fin.
				helper.assertTrue(SliceGhostService.lastSentStatus(observer, players[0].getUUID()) == null, "état envoyé d'un joueur sans tenue qui ne vole pas");
				SuitService.runtime(players[0]).set(SuitState.JETPACK_ON, true);
			})
			.thenExecuteAfter(3, () -> {
				Byte status = SliceGhostService.lastSentStatus(observer, players[0].getUUID());
				helper.assertTrue(status != null && status == SuitStatus.ONLY_FLYING, "vol d'un joueur sans tenue non transmis au fantôme : " + status);
				SuitService.runtime(players[0]).set(SuitState.JETPACK_ON, false);
			})
			.thenExecuteAfter(3, () -> {
				Byte status = SliceGhostService.lastSentStatus(observer, players[0].getUUID());
				helper.assertTrue(status != null && status == SuitStatus.CALM, "fin du vol non transmise au fantôme : " + status);
			})
			.thenExecute(() -> removePlayers(helper, observer, players[0], players[1], players[2]))
			.thenSucceed();
	}

	// --- Débit ---------------------------------------------------------------------------------------------------------

	/**
	 * Débit borné : 16 vaisseaux de 4 096 blocs (≈ 21 Kio de contenu chacun, 8 sections) en mouvement, tous dans la bande et à
	 * portée. Les contenus ne tiennent pas d'un coup dans la réserve de jetons : certains sont différés, puis tous montrés ; le
	 * débit sur toute fenêtre d'une seconde reste sous 256 Kio, et le régime établi (poses seules) est mesuré.
	 */
	@GameTest(environment = SPACE_GHOSTS, maxTicks = 2400)
	public void bandwidthIsBounded(GameTestHelper helper) {
		ServerLevel end = slice(helper, Level.END, 0);
		ServerLevel nether = slice(helper, Level.NETHER, 1);
		int x = BASE + 5000;
		int z = BASE;
		forceArea(nether, x - 48, z - 48, x + 48, z + 64, true);
		ServerPlayer observer = observer(helper, end, new Vec3(x + 0.5, 1990.0, z + 0.5));
		List<ShipEntity> ships = new ArrayList<>();
		long[] steady = new long[2];
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(ready(nether, x - 48, z - 48, x + 48, z + 64), "chunks du Nether pas encore chargés"))
			.thenExecute(() -> {
				clearLeftovers(nether, x - 48, z - 48, x + 48, z + 64);
				for (int i = 0; i < 16; i++) {
					int gx = x - 40 + (i % 4) * 20;
					int gz = z - 40 + (i / 4) * 20;
					ShipEntity ship = addShip(helper, nether, lattice(i), new BlockPos(gx, -2030, gz));
					ship.setVelocity(new Vector3d(0.0, 0.0, 0.5));
					ships.add(ship);
				}
				SliceGhostService.requestSelection();
			})
			.thenWaitUntil(() -> helper.assertTrue(ids(SliceGhostService.shown(observer), GhostRemovePayload.SHIP).size() == 16,
				"tous les vaisseaux finissent montrés : " + ids(SliceGhostService.shown(observer), GhostRemovePayload.SHIP).size() + " ; chargés "
					+ ShipManager.get(nether).size() + " ; observateur " + observer.level().dimension().identifier() + " " + observer.position() + " ; "
					+ SliceGhostService.stats(observer)))
			.thenExecute(() -> {
				SliceGhostService.Stats stats = SliceGhostService.stats(observer);
				steady[0] = stats.bytes();
				steady[1] = stats.ticks();
			})
			.thenExecuteAfter(40, () -> {
				SliceGhostService.Stats stats = SliceGhostService.stats(observer);
				double steadyRate = (stats.bytes() - steady[0]) * 20.0 / Math.max(1L, stats.ticks() - steady[1]);
				helper.assertTrue(stats.deferred() > 0, "contenus différés faute de jetons : " + stats);
				helper.assertTrue(stats.maxRateBytesPerSecond() <= GhostSettings.MAX_BYTES_PER_WINDOW + 4096,
					"débit maximal sur une seconde : " + stats.maxRateBytesPerSecond() + " octets");
				helper.assertTrue(steadyRate < GhostSettings.BYTES_PER_SECOND, "régime établi : " + steadyRate + " octets/s");
				SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[SliceGhostTest] débit : %d octets en %d ticks, %d contenus (%d différés, %d retraits,"
						+ " %d contenus encodés en tout), max %.1f Kio sur une seconde, régime établi %.1f Kio/s (16 poses par tick) ; service %.3f ms"
						+ " par tick en moyenne, max %.3f ms", stats.bytes(), stats.ticks(), stats.contents(), stats.deferred(), stats.removes(),
					SliceGhostService.encodedContents(), stats.maxRateBytesPerSecond() / 1024.0, steadyRate / 1024.0,
					SliceGhostService.averageTickNanos() / 1.0e6, SliceGhostService.maxTickNanos() / 1.0e6));
			})
			.thenExecute(() -> {
				ships.forEach(ShipEntity::discard);
				removePlayers(helper, observer);
				forceArea(nether, x - 48, z - 48, x + 48, z + 64, false);
			})
			.thenSucceed();
	}

	// --- Boucle verticale -------------------------------------------------------------------------------------------------

	/**
	 * Boucle verticale (P6C_DESIGN, « Boucle verticale ») : avec deux tranches, l'End (0) a le Nether (1) au-dessus et, par la
	 * boucle, au-dessous. Un observateur au bas de l'End (y −1 990) voit le vaisseau du haut du Nether (y 1 950), montré 4 064
	 * blocs plus bas au mètre près du serveur, et l'observateur du haut du Nether en joueur fantôme ; pas le vaisseau du bas du
	 * Nether, qui borde l'autre frontière. Réciproquement, l'observateur du haut du Nether voit le vaisseau du bas de l'End
	 * 4 064 blocs plus haut. L'observateur de l'End qui rejoint son haut change de côté sans changer de niveau voisin : le
	 * vaisseau du haut du Nether part ({@code GONE}) et celui du bas arrive dans le tick. Un spectateur (qui ne change pas de
	 * tranche) à y −50 000 sous l'End n'observe rien : il est à des kilomètres de toute frontière.
	 */
	@GameTest(environment = SPACE_GHOSTS, maxTicks = 1200)
	public void ghostsAreSeenThroughTheVerticalLoop(GameTestHelper helper) {
		ServerLevel end = slice(helper, Level.END, 0);
		ServerLevel nether = slice(helper, Level.NETHER, 1);
		int x = BASE + 6000;
		int z = BASE;
		forceArea(nether, x - 32, z - 32, x + 32, z + 32, true);
		forceArea(end, x - 32, z - 32, x + 32, z + 32, true);
		ServerPlayer bottom = observer(helper, end, new Vec3(x + 0.5, -1990.0, z + 0.5));
		ServerPlayer top = observer(helper, nether, new Vec3(x + 0.5, 1990.0, z + 0.5));
		ServerPlayer lost = fakePlayer(helper, "egare", GameType.SPECTATOR, end, new Vec3(x + 0.5, -50_000.0, z + 0.5));
		lost.updateOptions(new ClientInformation("fr_fr", VIEW_DISTANCE, ChatVisiblity.FULL, true, 0, HumanoidArm.RIGHT, false, false, ParticleStatus.ALL));
		ShipEntity[] ships = new ShipEntity[3];
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(ready(nether, x - 32, z - 32, x + 32, z + 32) && ready(end, x - 32, z - 32, x + 32, z + 32),
				"chunks pas encore chargés"))
			.thenExecute(() -> {
				clearLeftovers(nether, x - 32, z - 32, x + 32, z + 32);
				clearLeftovers(end, x - 32, z - 32, x + 32, z + 32);
				ships[0] = addShip(helper, nether, box(), new BlockPos(x + 10, 1950, z));
				ships[1] = addShip(helper, nether, box(), new BlockPos(x - 10, -1950, z));
				ships[2] = addShip(helper, end, box(), new BlockPos(x + 5, -1960, z + 5));
			})
			.thenWaitUntil(() -> helper.assertTrue(indexed(nether, List.of(ships[0], ships[1])) && indexed(end, List.of(ships[2])),
				"vaisseaux pas encore chargés"))
			.thenExecute(SliceGhostService::requestSelection)
			.thenExecuteAfter(1, () -> {
				helper.assertValueEqual(ids(SliceGhostService.shown(bottom)), Set.of(ships[0].getUUID(), top.getUUID()),
					"bas de l'End : le haut du Nether par la boucle (vaisseau et observateur)");
				helper.assertValueEqual(ids(SliceGhostService.shown(top)), Set.of(ships[2].getUUID(), bottom.getUUID()),
					"haut du Nether : le bas de l'End par la boucle (vaisseau et observateur)");
				helper.assertTrue(SliceGhostService.shown(lost).isEmpty(), "spectateur à y −50 000 : aucun fantôme " + SliceGhostService.shown(lost));
				SliceGhostService.Stats lostStats = SliceGhostService.stats(lost);
				helper.assertTrue(lostStats == null || lostStats.contents() == 0 && lostStats.poses() == 0, "rien envoyé au spectateur égaré : " + lostStats);
				SliceGhostService.Shown below = shownOf(bottom, ships[0].getUUID());
				double shipY = ships[0].getTransform().position().y();
				helper.assertValueEqual(below.sourceSlice(), 1, "tranche source");
				helper.assertTrue(Math.abs(below.y() - shipY) < 1.0e-9, "position dans le repère source");
				helper.assertTrue(Math.abs(below.observerY(0) - (shipY - SpaceSlices.PITCH)) < 1.0e-9,
					"vu 4 064 blocs plus bas : " + below.observerY(0) + " pour " + shipY);
				SliceGhostService.Shown above = shownOf(top, ships[2].getUUID());
				double endY = ships[2].getTransform().position().y();
				helper.assertValueEqual(above.sourceSlice(), 0, "tranche source");
				helper.assertTrue(Math.abs(above.observerY(1) - (endY + SpaceSlices.PITCH)) < 1.0e-9,
					"vu 4 064 blocs plus haut : " + above.observerY(1) + " pour " + endY);
				SliceGhostService.Shown player = shownOf(bottom, top.getUUID());
				helper.assertTrue(Math.abs(player.observerY(0) - (top.getY() - SpaceSlices.PITCH)) < 1.0e-9,
					"joueur du haut du Nether vu 4 064 blocs plus bas : " + player.observerY(0));
				SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[SliceGhostTest] boucle : vaisseau du haut du Nether (y %.2f) vu du bas de l'End à y %.2f ;"
					+ " vaisseau du bas de l'End (y %.2f) vu du haut du Nether à y %.2f", shipY, below.observerY(0), endY, above.observerY(1)));
				bottom.teleportTo(x + 0.5, 1990.0, z + 0.5);
			})
			.thenExecuteAfter(1, () -> {
				helper.assertTrue(removed(bottom, ships[0].getUUID(), GhostRemovePayload.GONE), "côté changé : le haut du Nether part");
				helper.assertValueEqual(ids(SliceGhostService.shown(bottom)), Set.of(ships[1].getUUID()),
					"haut de l'End : le bas du Nether, frontière ordinaire, aussitôt");
				helper.assertTrue(Math.abs(shownOf(bottom, ships[1].getUUID()).observerY(0) - (ships[1].getTransform().position().y() + SpaceSlices.PITCH))
					< 1.0e-9, "vu 4 064 blocs plus haut");
			})
			.thenExecute(() -> {
				for (ShipEntity ship : ships) {
					ship.discard();
				}
				removePlayers(helper, bottom, top, lost);
				forceArea(nether, x - 32, z - 32, x + 32, z + 32, false);
				forceArea(end, x - 32, z - 32, x + 32, z + 32, false);
			})
			.thenSucceed();
	}

	/** Ancre de vue déportée fixe (œil donné), comme celle d'un drone immobile : la sélection ne lit que son œil. */
	record FixedEye(Level level, Vec3 at) implements ViewAnchor {
		@Override
		public Kind kind() {
			return Kind.DRONE;
		}

		@Override
		public Vec3 eye() {
			return at;
		}
	}

	/**
	 * Commande à distance (correction de la revue du lot 3, I-B) : les fantômes suivent le point de vue de l'observateur
	 * ({@code RemoteView#listenerPosition}), pas son corps. Un observateur dont le corps est à 332 blocs de la frontière ne voit
	 * rien ; sa vue ouverte près de la frontière, il voit le vaisseau du Nether. Un second, dont le corps est près de la frontière
	 * mais à 190 blocs du vaisseau (portée de 64), ne le voit pas ; sa vue ouverte à côté du vaisseau, il le voit. Vues fermées :
	 * plus rien.
	 */
	@GameTest(environment = SPACE_GHOSTS, maxTicks = 1200)
	public void ghostsFollowTheRemoteView(GameTestHelper helper) {
		ServerLevel end = slice(helper, Level.END, 0);
		ServerLevel nether = slice(helper, Level.NETHER, 1);
		int x = BASE + 7000;
		int z = BASE;
		forceArea(nether, x - 32, z - 32, x + 32, z + 32, true);
		ServerPlayer deep = observer(helper, end, new Vec3(x + 0.5, 1700.0, z + 0.5));
		ServerPlayer aside = observer(helper, end, new Vec3(x + 200.5, 1900.0, z + 0.5));
		Vec3 eye = new Vec3(x + 0.5, 1900.0, z + 0.5);
		ShipEntity[] ship = new ShipEntity[1];
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(ready(nether, x - 32, z - 32, x + 32, z + 32), "chunks du Nether pas encore chargés"))
			.thenExecute(() -> {
				clearLeftovers(nether, x - 32, z - 32, x + 32, z + 32);
				ship[0] = addShip(helper, nether, box(), new BlockPos(x + 10, -1950, z));
			})
			.thenWaitUntil(() -> helper.assertTrue(indexed(nether, List.of(ship[0])), "vaisseau pas encore chargé"))
			.thenExecute(SliceGhostService::requestSelection)
			.thenExecuteAfter(1, () -> {
				helper.assertTrue(SliceGhostService.shown(deep).isEmpty(), "corps loin de la frontière : rien " + SliceGhostService.shown(deep));
				helper.assertTrue(SliceGhostService.shown(aside).isEmpty(), "corps hors de portée du vaisseau : rien " + SliceGhostService.shown(aside));
				RemoteView.open(deep, new FixedEye(end, eye));
				RemoteView.open(aside, new FixedEye(end, eye));
				helper.assertTrue(RemoteView.listenerPosition(deep).equals(eye) && RemoteView.listenerPosition(aside).equals(eye), "vues ouvertes");
				SliceGhostService.requestSelection();
			})
			.thenExecuteAfter(1, () -> {
				helper.assertValueEqual(ids(SliceGhostService.shown(deep)), Set.of(ship[0].getUUID()), "vue près de la frontière : le vaisseau");
				helper.assertValueEqual(ids(SliceGhostService.shown(aside)), Set.of(ship[0].getUUID()), "vue à côté du vaisseau : le vaisseau");
				RemoteView.close(deep, ViewAnchor.Kind.DRONE, true);
				RemoteView.close(aside, ViewAnchor.Kind.DRONE, true);
				SliceGhostService.requestSelection();
			})
			.thenExecuteAfter(1, () -> {
				helper.assertTrue(SliceGhostService.shown(deep).isEmpty(), "vue fermée, corps loin de la frontière : rien");
				helper.assertTrue(SliceGhostService.shown(aside).isEmpty(), "vue fermée, corps hors de portée : rien");
			})
			.thenExecute(() -> {
				ship[0].discard();
				removePlayers(helper, deep, aside);
				forceArea(nether, x - 32, z - 32, x + 32, z + 32, false);
			})
			.thenSucceed();
	}

	/** Fantôme montré à l'observateur, d'identifiant donné (échec du test s'il n'y est pas). */
	private static SliceGhostService.Shown shownOf(ServerPlayer observer, UUID id) {
		return SliceGhostService.shown(observer).stream().filter(ghost -> ghost.id().equals(id)).findFirst()
			.orElseThrow(() -> new AssertionError("fantôme " + id + " absent : " + SliceGhostService.shown(observer)));
	}

	// --- Outils --------------------------------------------------------------------------------------------------------

	private static ServerLevel slice(GameTestHelper helper, ResourceKey<Level> key, int expected) {
		ServerLevel level = helper.getLevel().getServer().getLevel(key);
		if (level == null) {
			throw helper.assertionException("le serveur de test n'a pas " + key.identifier());
		}
		helper.assertTrue(SpaceRules.isSpaceLike(level), key.identifier() + " joue une tranche");
		helper.assertValueEqual(SpaceSliceLevels.indexOf(level).orElse(Integer.MIN_VALUE), expected, "indice de tranche");
		return level;
	}

	/** Observateur fictif (vue de {@value #VIEW_DISTANCE} chunks) placé dans {@code level}. */
	private static ServerPlayer observer(GameTestHelper helper, ServerLevel level, Vec3 position) {
		ServerPlayer player = fakePlayer(helper, "observateur", GameType.CREATIVE, level, position);
		player.updateOptions(new ClientInformation("fr_fr", VIEW_DISTANCE, ChatVisiblity.FULL, true, 0, HumanoidArm.RIGHT, false, false, ParticleStatus.ALL));
		return player;
	}

	/** Joueur fictif (canal sans client), dans le mode donné, placé dans {@code level}. À retirer par {@code PlayerList#remove}. */
	private static ServerPlayer fakePlayer(GameTestHelper helper, String name, GameType mode, ServerLevel level, Vec3 position) {
		CommonListenerCookie cookie = CommonListenerCookie.createInitial(new GameProfile(UUID.randomUUID(), name), false);
		ServerPlayer player = new ServerPlayer(helper.getLevel().getServer(), helper.getLevel(), cookie.gameProfile(), cookie.clientInformation());
		Connection connection = new Connection(PacketFlow.SERVERBOUND);
		new EmbeddedChannel(connection);
		CREATED.add(player.getUUID());
		helper.getLevel().getServer().getPlayerList().placeNewPlayer(connection, player, cookie);
		player.connection.handleAcceptPlayerLoad(new ServerboundPlayerLoadedPacket());
		player.setGameMode(mode);
		player.teleport(new TeleportTransition(level, position, Vec3.ZERO, 0.0F, 0.0F, TeleportTransition.DO_NOTHING));
		return player;
	}

	private static void removePlayers(GameTestHelper helper, ServerPlayer... players) {
		for (ServerPlayer player : players) {
			if (player != null) {
				helper.getLevel().getServer().getPlayerList().remove(player);
			}
		}
	}

	private static ShipEntity addShip(GameTestHelper helper, ServerLevel level, ShipBlockStorage storage, BlockPos origin) {
		ShipEntity ship = ShipEntity.create(level, storage, origin);
		CREATED.add(ship.getUUID());
		helper.assertTrue(level.addFreshEntity(ship), "vaisseau ajouté");
		return ship;
	}

	/**
	 * Passage simulé : même x, z, y local rebasé vers la voisine du côté de la frontière proche ({@code Entity#teleport}, époque
	 * suivante comme {@code ShipTransfer}).
	 */
	private static ShipEntity moveShip(GameTestHelper helper, ShipEntity ship, ServerLevel destination) {
		int from = SpaceSliceLevels.indexOf(ship.level()).getAsInt();
		int to = SpaceSliceLevels.indexOf(destination).getAsInt();
		Vec3 target = new Vec3(ship.getX(), SpaceSliceLevels.range().toNeighbourY(from, to, ship.getY()), ship.getZ());
		ship.beginTransit();
		if (!(ship.teleport(new TeleportTransition(destination, target, Vec3.ZERO, ship.getYRot(), ship.getXRot(), Set.of(),
			TeleportTransition.DO_NOTHING)) instanceof ShipEntity moved)) {
			throw helper.assertionException("vaisseau non recréé dans " + destination.dimension().identifier());
		}
		return moved;
	}

	/** Pavé de 2 × 1 × 2 blocs d'armure légère. */
	private static ShipBlockStorage box() {
		ShipBlockStorage storage = new ShipBlockStorage();
		for (BlockPos pos : BlockPos.betweenClosed(0, 0, 0, 1, 0, 1)) {
			storage.setBlockState(pos, ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
		}
		return storage;
	}

	/**
	 * Treillis de 4 096 blocs sur 16 × 128 × 16 (8 sections), un bloc sur huit, d'une trentaine de sortes : ≈ 20 Kio de contenu
	 * encodé (palettes de 5 bits). {@code seed} varie les sortes d'un vaisseau à l'autre.
	 */
	private static ShipBlockStorage lattice(int seed) {
		List<Block> kinds = new ArrayList<>();
		for (Block block : BuiltInRegistries.BLOCK) {
			BlockState state = block.defaultBlockState();
			if (state.isSolidRender() && !state.hasBlockEntity() && kinds.size() < 30 + seed) {
				kinds.add(block);
			}
		}
		ShipBlockStorage storage = new ShipBlockStorage();
		int n = 0;
		for (int y = 0; y < 128; y += 2) {
			for (int z = 0; z < 16; z += 2) {
				for (int x = 0; x < 16; x += 2) {
					storage.setBlockState(new BlockPos(x, y, z), kinds.get(seed + n++ % 30).defaultBlockState());
				}
			}
		}
		storage.setBlockState(BlockPos.ZERO, Blocks.STONE.defaultBlockState());
		return storage;
	}

	/** Force (ou rend) les chunks de la zone et les génère tout de suite (mise en place de test seulement). */
	private static void forceArea(ServerLevel level, int minX, int minZ, int maxX, int maxZ, boolean force) {
		for (int cx = minX >> 4; cx <= maxX >> 4; cx++) {
			for (int cz = minZ >> 4; cz <= maxZ >> 4; cz++) {
				level.setChunkForced(cx, cz, force);
				if (force) {
					level.getChunk(cx, cz);
				}
			}
		}
	}

	/** Chunks de la zone chargés avec leurs entités ; sinon, laisse travailler les fils de chargement. */
	private static boolean ready(ServerLevel level, int minX, int minZ, int maxX, int maxZ) {
		for (int cx = minX >> 4; cx <= maxX >> 4; cx++) {
			for (int cz = minZ >> 4; cz <= maxZ >> 4; cz++) {
				if (level.getChunkSource().getChunkNow(cx, cz) == null || !level.areEntitiesLoaded(ChunkPos.pack(cx, cz))) {
					LockSupport.parkNanos(2_000_000L);
					return false;
				}
			}
		}
		return true;
	}

	/**
	 * Les vaisseaux sont indexés ({@code ENTITY_LOAD} reçu) : un chunk forcé tout juste généré n'a pas encore ses sections
	 * d'entités suivies, et un vaisseau ajouté là n'arrive dans {@code ShipManager} que quelques ticks plus tard.
	 */
	private static boolean indexed(ServerLevel level, Collection<ShipEntity> ships) {
		Collection<ShipEntity> loaded = ShipManager.get(level).ships();
		return ships.stream().allMatch(loaded::contains);
	}

	// --- Encodage des payloads (revue de P6c, point 13) ------------------------------------------------------------------

	/** Encode puis décode par le codec du payload ; vérifie qu'il ne reste rien à lire, renvoie la taille encodée et la copie. */
	private record Decoded<T>(T payload, int size) {
	}

	private static <T> Decoded<T> roundTrip(GameTestHelper helper, StreamCodec<RegistryFriendlyByteBuf, T> codec, T payload) {
		RegistryFriendlyByteBuf buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), helper.getLevel().registryAccess());
		try {
			codec.encode(buf, payload);
			int size = buf.readableBytes();
			T decoded = codec.decode(buf);
			helper.assertValueEqual(buf.readableBytes(), 0, "octets restants après le décodage de " + payload);
			return new Decoded<>(decoded, size);
		} finally {
			buf.release();
		}
	}

	/** Le décodage de ces octets est refusé (exception levée). */
	private static boolean refused(GameTestHelper helper, Consumer<RegistryFriendlyByteBuf> writer,
		StreamCodec<RegistryFriendlyByteBuf, ?> codec) {
		RegistryFriendlyByteBuf buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), helper.getLevel().registryAccess());
		try {
			writer.accept(buf);
			codec.decode(buf);
			return false;
		} catch (DecoderException e) {
			// Seule la validation du décodage compte : les octets écrits sont complets (une lecture au-delà de la fin du
			// tampon, IndexOutOfBoundsException, ne passerait pas pour un refus).
			return true;
		} finally {
			buf.release();
		}
	}

	/** Le décodage de ces octets réussit et lit tout le tampon (témoin d'un refus : les octets sont complets et valides). */
	private static boolean accepted(GameTestHelper helper, Consumer<RegistryFriendlyByteBuf> writer, StreamCodec<RegistryFriendlyByteBuf, ?> codec) {
		RegistryFriendlyByteBuf buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), helper.getLevel().registryAccess());
		try {
			writer.accept(buf);
			codec.decode(buf);
			return buf.readableBytes() == 0;
		} finally {
			buf.release();
		}
	}

	/** Blocs modifiés écrits à la main : UUID, nombre annoncé, puis autant d'entrées valides. */
	private static void writeDelta(RegistryFriendlyByteBuf buf, UUID id, int count) {
		buf.writeUUID(id);
		buf.writeVarInt(count);
		for (int i = 0; i < count; i++) {
			buf.writeLong(new BlockPos(i, 0, -i).asLong());
			buf.writeVarInt(Block.getId(Blocks.STONE.defaultBlockState()));
		}
		// Aucune peinture.
		buf.writeBoolean(false);
	}

	/** Joueur fantôme écrit à la main, sans repère, orientation ni équipement, avec ces drapeaux. */
	private static void writePlayer(RegistryFriendlyByteBuf buf, UUID id, int flags) {
		buf.writeUUID(id);
		buf.writeVarInt(0);
		buf.writeVarLong(0L);
		buf.writeByte(flags);
		buf.writeDouble(1.0);
		buf.writeDouble(2.0);
		buf.writeDouble(3.0);
		buf.writeFloat(0.0F);
		buf.writeFloat(0.0F);
		buf.writeFloat(0.0F);
	}

	/**
	 * Aller-retour encodage/décodage des cinq payloads de fantômes (modèle : {@code EarthMapGameTests#checkPayload}), cas limites
	 * compris : tranches extrêmes et valeurs du zigzag ; retrait des deux genres et des deux raisons (taille annoncée) ; pose
	 * (position double exacte, rotation, centre de masse et vitesses en float) ; blocs modifiés vides et au maximum (1 024),
	 * 1 025 refusés au décodage ; contenu vide, ordinaire et à la taille maximale, au-delà refusé ; joueur minimal (sans repère,
	 * orientation ni équipement) et complet (drapeaux, repère, orientation libre, 6 piles dont une vide), drapeau inconnu refusé.
	 * Chaque taille encodée tient dans celle que le service décompte.
	 */
	@GameTest(maxTicks = 20)
	public void ghostPayloadsRoundTrip(GameTestHelper helper) {
		UUID id = UUID.fromString("0f1e2d3c-4b5a-6978-8796-a5b4c3d2e1f0");

		// Retrait.
		for (byte kind : new byte[] {GhostRemovePayload.SHIP, GhostRemovePayload.PLAYER}) {
			for (byte reason : new byte[] {GhostRemovePayload.GONE, GhostRemovePayload.ENTERED}) {
				GhostRemovePayload remove = new GhostRemovePayload(id, kind, reason);
				Decoded<GhostRemovePayload> decoded = roundTrip(helper, GhostRemovePayload.CODEC, remove);
				helper.assertTrue(decoded.payload().equals(remove), "retrait relu : " + decoded.payload());
				helper.assertValueEqual(decoded.size(), GhostRemovePayload.ENCODED_SIZE, "taille du retrait");
			}
		}

		// Pose : tranches extrêmes (et valeurs extrêmes du zigzag), position double exacte, le reste en float exact.
		int[] slices = {0, 1, -1, SpaceSlices.SLICES_PER_SIDE, -SpaceSlices.SLICES_PER_SIDE, 63, -64, Integer.MAX_VALUE, Integer.MIN_VALUE};
		for (int slice : slices) {
			ShipTransform pose = new ShipTransform(new Vector3d(-29_999_984.123456789, 2047.9999, 1.0e-7), new Quaterniond(0.5, -0.5, 0.5, 0.5),
				new Vector3d(12.5, -3.25, 0.125));
			GhostShipPosePayload sent = new GhostShipPosePayload(id, slice, slice == 0 ? 0L : Long.MAX_VALUE / 3, pose, new Vec3(0.5, -97.25, 0.0),
				new Vec3(-0.0625, 1.5, 3.0));
			Decoded<GhostShipPosePayload> decoded = roundTrip(helper, GhostShipPosePayload.CODEC, sent);
			helper.assertTrue(decoded.payload().equals(sent), "pose relue (tranche " + slice + ") : " + decoded.payload());
			helper.assertTrue(decoded.size() <= GhostShipPosePayload.ENCODED_SIZE, "taille de la pose : " + decoded.size());
		}

		// Blocs modifiés : vides, puis au maximum ; au-delà, refusés au décodage.
		BlockState[] palette = {Blocks.AIR.defaultBlockState(), ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState(), Blocks.STONE.defaultBlockState()};
		for (int count : new int[] {0, 1, GhostShipDeltaPayload.MAX_ENTRIES}) {
			long[] positions = new long[count];
			BlockState[] states = new BlockState[count];
			for (int i = 0; i < count; i++) {
				positions[i] = new BlockPos(i - 512, (i % 7) - 3, -i).asLong();
				states[i] = palette[i % palette.length];
			}
			// Un bloc sur trois peint, chacun de sa couleur.
			int[] paints = new int[count];
			for (int i = 1; i < count; i += 3) {
				paints[i] = Paint.of(i * 12_345, PaintFinish.byIndex(i % 16));
			}
			GhostShipDeltaPayload sent = new GhostShipDeltaPayload(id, positions, states, paints);
			Decoded<GhostShipDeltaPayload> decoded = roundTrip(helper, GhostShipDeltaPayload.CODEC, sent);
			helper.assertTrue(decoded.payload().shipId().equals(id) && Arrays.equals(decoded.payload().positions(), positions)
				&& Arrays.equals(decoded.payload().states(), states) && Arrays.equals(decoded.payload().paints(), paints), "blocs modifiés relus (" + count + ")");
			helper.assertTrue(decoded.size() <= sent.encodedSize(), "taille des blocs modifiés : " + decoded.size() + " > " + sent.encodedSize());
		}
		helper.assertTrue(accepted(helper, buf -> writeDelta(buf, id, GhostShipDeltaPayload.MAX_ENTRIES), GhostShipDeltaPayload.CODEC),
			"témoin : 1 024 blocs modifiés écrits à la main acceptés");
		helper.assertTrue(refused(helper, buf -> writeDelta(buf, id, GhostShipDeltaPayload.MAX_ENTRIES + 1), GhostShipDeltaPayload.CODEC),
			"1 025 blocs modifiés (entrées complètes) refusés au décodage");

		// Contenu : vide, ordinaire, à la taille maximale ; au-delà, refusé au décodage.
		ShipBlockStorage storage = new ShipBlockStorage();
		for (int i = 0; i < 40; i++) {
			storage.setBlockState(new BlockPos(i % 5, i / 25, (i / 5) % 5), palette[1 + i % 2]);
		}
		List<GhostShipContentsPayload> contents = List.of(
			GhostShipContentsPayload.of(id, -SpaceSlices.SLICES_PER_SIDE, new ShipBlockStorage(), BlockPos.ZERO),
			GhostShipContentsPayload.of(id, 3, storage, new BlockPos(-123, 45, 6789)),
			new GhostShipContentsPayload(id, SpaceSlices.SLICES_PER_SIDE, new byte[GhostSettings.MAX_CONTENTS_BYTES], new BlockPos(1, -2, 3)));
		for (GhostShipContentsPayload sent : contents) {
			Decoded<GhostShipContentsPayload> decoded = roundTrip(helper, GhostShipContentsPayload.CODEC, sent);
			GhostShipContentsPayload copy = decoded.payload();
			helper.assertTrue(copy.shipId().equals(id) && copy.sourceSlice() == sent.sourceSlice() && Arrays.equals(copy.blocks(), sent.blocks())
				&& copy.seedOrigin().equals(sent.seedOrigin()), "contenu relu (" + sent.blocks().length + " octets)");
			helper.assertTrue(decoded.size() <= sent.encodedSize() && decoded.size() <= GhostShipContentsPayload.MAX_SIZE,
				"taille du contenu : " + decoded.size());
		}
		helper.assertValueEqual(contents.get(0).decode().blockCount(), 0, "contenu vide décodé");
		helper.assertValueEqual(contents.get(1).decode().blockCount(), storage.blockCount(), "contenu ordinaire décodé");
		for (int extra : new int[] {0, 1}) {
			Consumer<RegistryFriendlyByteBuf> writer = buf -> {
				buf.writeUUID(id);
				buf.writeVarInt(0);
				buf.writeByteArray(new byte[GhostSettings.MAX_CONTENTS_BYTES + extra]);
				buf.writeBlockPos(BlockPos.ZERO);
			};
			if (extra == 0) {
				helper.assertTrue(accepted(helper, writer, GhostShipContentsPayload.CODEC), "témoin : contenu maximal écrit à la main accepté");
			} else {
				helper.assertTrue(refused(helper, writer, GhostShipContentsPayload.CODEC), "contenu de plus de " + GhostSettings.MAX_CONTENTS_BYTES
					+ " octets (tampon complet) refusé au décodage");
			}
		}

		// Joueur : minimal, puis complet (équipement : 6 piles dont une vide).
		GhostPlayerPayload minimal = new GhostPlayerPayload(id, 0, 0L, 0, -3.0e7, -2048.5, 3.0e7, 0.0F, 0.0F, 0.0F, null, 0.0F, 0.0F, 0.0F, 0.0F,
			0.0F, 0.0F, 0.0F, 0.0F, 1.0F, 0.0F, null);
		List<ItemStack> equipment = List.of(new ItemStack(Items.DIAMOND_SWORD), ItemStack.EMPTY, new ItemStack(Items.IRON_BOOTS),
			new ItemStack(Items.LEATHER_LEGGINGS), new ItemStack(Items.DIAMOND_CHESTPLATE), new ItemStack(Items.IRON_HELMET, 1));
		GhostPlayerPayload full = new GhostPlayerPayload(id, -SpaceSlices.SLICES_PER_SIDE, 123_456_789L, GhostPlayerPayload.CROUCHING
			| GhostPlayerPayload.SEATED | GhostPlayerPayload.FRAMED | GhostPlayerPayload.FREE_ORIENTATION, 12.5, 2040.25, -7.75, 179.5F, -89.5F, -45.0F,
			UUID.randomUUID(), 1.5F, 2.0F, -3.25F, 90.0F, 10.0F, 0.0F, 0.70710677F, 0.0F, 0.70710677F, -30.0F, equipment);
		for (GhostPlayerPayload sent : List.of(minimal, full)) {
			Decoded<GhostPlayerPayload> decoded = roundTrip(helper, GhostPlayerPayload.CODEC, sent);
			GhostPlayerPayload copy = decoded.payload();
			helper.assertTrue(copy.playerId().equals(id) && copy.sourceSlice() == sent.sourceSlice() && copy.tick() == sent.tick() && copy.samePose(sent),
				"joueur relu : " + copy);
			if (sent.equipment() == null) {
				helper.assertTrue(copy.equipment() == null, "joueur minimal relu sans équipement");
				helper.assertTrue(decoded.size() <= GhostPlayerPayload.MAX_SIZE_WITHOUT_EQUIPMENT, "taille du joueur : " + decoded.size());
			} else {
				helper.assertTrue(copy.equipment() != null && copy.equipment().size() == GhostPlayerPayload.SLOTS.size(), "équipement relu");
				for (int i = 0; i < sent.equipment().size(); i++) {
					helper.assertTrue(ItemStack.matches(sent.equipment().get(i), copy.equipment().get(i)), "pile " + i + " : " + copy.equipment().get(i));
				}
			}
		}
		helper.assertTrue(accepted(helper, buf -> writePlayer(buf, id, 0), GhostPlayerPayload.CODEC), "témoin : joueur écrit à la main accepté");
		helper.assertTrue(refused(helper, buf -> writePlayer(buf, id, 1 << 6), GhostPlayerPayload.CODEC),
			"drapeau de joueur inconnu (champs complets) refusé au décodage");
		helper.succeed();
	}

	/** Fantômes montrés créés par ce lancement (le monde de test est gardé : un essai interrompu peut laisser un vaisseau). */
	private static Set<UUID> ids(List<SliceGhostService.Shown> shown) {
		Set<UUID> ids = new HashSet<>();
		shown.stream().filter(ghost -> CREATED.contains(ghost.id())).forEach(ghost -> ids.add(ghost.id()));
		return ids;
	}

	private static Set<UUID> ids(List<SliceGhostService.Shown> shown, byte kind) {
		Set<UUID> ids = new HashSet<>();
		shown.stream().filter(ghost -> ghost.kind() == kind && CREATED.contains(ghost.id())).forEach(ghost -> ids.add(ghost.id()));
		return ids;
	}

	/** Vaisseaux d'un essai précédent restés dans la zone (monde de test gardé entre deux lancements) : retirés. */
	private static void clearLeftovers(ServerLevel level, int minX, int minZ, int maxX, int maxZ) {
		for (ShipEntity ship : List.copyOf(ShipManager.get(level).ships())) {
			if (!CREATED.contains(ship.getUUID()) && ship.getX() >= minX && ship.getX() <= maxX && ship.getZ() >= minZ && ship.getZ() <= maxZ) {
				ship.discard();
			}
		}
	}

	private static boolean removed(ServerPlayer observer, UUID id, byte reason) {
		return SliceGhostService.removals(observer).stream().anyMatch(removal -> removal.id().equals(id) && removal.reason() == reason);
	}
}
