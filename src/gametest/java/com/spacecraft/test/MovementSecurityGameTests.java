package com.spacecraft.test;

import com.spacecraft.SpaceCraft;
import com.spacecraft.content.item.ToolTarget;
import com.spacecraft.logic.RateLimits;
import com.spacecraft.logic.terminal.TerminalService;
import com.spacecraft.mixin.ServerGamePacketListenerImplAccessor;
import com.spacecraft.network.ShipServerHandlers;
import com.spacecraft.network.payload.PilotInputPayload;
import com.spacecraft.network.payload.ShipLocalMovePayload;
import com.spacecraft.registry.ModAttachments;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.attach.AttachFrames;
import com.spacecraft.ship.attach.AttachSettings;
import com.spacecraft.ship.attach.CarrySweep;
import com.spacecraft.ship.attach.HullPath;
import com.spacecraft.ship.attach.SafeArrival;
import com.spacecraft.ship.attach.ServerShipAttachments;
import com.spacecraft.ship.attach.ShipAnchor;
import com.spacecraft.ship.attach.ShipAttachable;
import com.spacecraft.ship.attach.ShipAttachment;
import com.spacecraft.ship.attach.ShipLocalCollider;
import com.spacecraft.ship.control.PilotInput;
import com.spacecraft.ship.dock.DockingService;
import com.spacecraft.ship.math.ShipTransform;
import com.spacecraft.ship.physics.world.ShipPhysicsWorld;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.space.orbit.ShipTransfer;
import com.spacecraft.survival.SuitService;
import com.spacecraft.survival.SuitState;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import net.fabricmc.fabric.api.event.Event;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.projectile.arrow.Arrow;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.IronBarsBlock;
import net.minecraft.world.level.block.TrapDoorBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Half;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.joml.Vector3d;
import org.joml.Vector3dc;
import org.jspecify.annotations.Nullable;

/**
 * Audit de sécurité du 2026-12-05, lot C (réseau et déplacement) : un client modifié qui envoie des positions locales ou des
 * entrées de pilotage fabriquées.
 * <ul>
 *   <li>1.H1 : la vitesse connue du serveur (flèches, lances, portée de mêlée) vient du pas accepté, pas de la vitesse annoncée ;</li>
 *   <li>1.H2 : seau de pas par tick serveur, {@code poseTick} ramené dans {@code [t − 64, t]} et jamais plus de 3 ticks derrière
 *       le plus grand de la session, une revendication par tick, libre dans le monde, prise dans le seau, aucun nouveau contact
 *       depuis une boîte enfoncée, détachement (annoncé ou imposé) borné par le seau et les limites du vaisseau élargies de la
 *       marge (vol de 30 km, base éloignée par le dessus, chunks lointains) ou après trop de ticks sans appui ; et les joueurs
 *       honnêtes (sauts, chute de 39 blocs, chute lente, apesanteur, jetpack, créatif) ne sont jamais détachés ;</li>
 *   <li>1.H2, troisième passage : joueur porté balayé dans le monde (éperonnage contre le mur d'une base, vaisseau rapide contre
 *       un mur fin, autre vaisseau sur le chemin, plafond, joueur coincé contre un linteau ; coin d'un vaisseau tourné jugé avec
 *       la vraie boîte), détachement balayé depuis le dernier placement ({@code poseTick} tenu bas le long d'un mur), sortie des
 *       jeux de contact (monde et porteur), revendication balayée (à travers des barreaux) et joignable depuis le point du
 *       détachement, retard de pose borné, seconde revendication d'un tick reportée, coût du balayage ;</li>
 *   <li>1.H2, quatrième passage : toute la distance balayée au-delà de 32 blocs (détachement et revendication à 50 m/s sous 13 à 16
 *       ticks de retard), restauration refusée hors des limites ou derrière un plancher, chemin local d'une revendication (station
 *       au repos, barreaux), détours d'une montée de marche, chasseur amarré pris dans son mouvement, sous-pas d'un vaisseau qui
 *       tourne, vaisseau sans historique, revendication reportée partie de la place à jour, coût d'un balayage de 32 blocs en
 *       diagonale et seau de balayage ;</li>
 *   <li>1.B1 : une entrée de pilotage non numérotée à fronts par tick et par vaisseau, une demande de verrouillage en attente par
 *       pilote, numérotée ou non ;</li>
 *   <li>1.B2 : le terminal donne le même message pour tous ses échecs (pas d'oracle des grilles d'autrui) ;</li>
 *   <li>6.B6 : l'anticheat de vol vanilla ne compte que les blocs réels d'un vaisseau, pas tout le vide de sa boîte englobante.</li>
 * </ul>
 * Les règles de 1.H2 sont actives : le serveur des GameTests n'est pas une partie solo, et le mod de test juge le vol sans appui
 * même quand le serveur autorise le vol ({@link AttachSettings#judgeFloatingWhenFlightAllowed}).
 */
public class MovementSecurityGameTests {
	private static final String NO_GRAVITY = TopologyTests.NO_GRAVITY;
	private static final String WIDE = TopologyTests.WIDE;
	/** Pieds locaux au centre du pont 5 × 5 (dessus du plancher, en y = 1). */
	private static final Vec3 CENTER = new Vec3(2.5, 1.0, 2.5);
	/**
	 * Hauteur relative des ponts à 20 m/s qui sortent de leur zone de test : au-dessus du couloir des ponts à 50 m/s (30), qui les
	 * rattraperaient dans la zone du test voisin (l'ordre des tests dans la grille varie), et des vaisseaux des autres tests.
	 */
	private static final int SLOW_LANE = 64;

	// --- Mise en place ---------------------------------------------------------------------------

	/** Pont 5 × 5 d'armure légère (local y = 0), le bloc local p en {@code relativeOrigin + p}. */
	private static ShipEntity deck(GameTestHelper helper, BlockPos relativeOrigin) {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, BlockPos.ZERO, new BlockPos(4, 0, 4), TopologyTests.armor());
		return TopologyTests.spawn(helper, storage, relativeOrigin);
	}

	/** Pas local annoncé par le client, au tick de pose courant. */
	static void send(ServerPlayer player, ShipEntity ship, Vec3 feet, Vec3 velocity, int flags) {
		sendAt(player, ship, ship.level().getGameTime(), feet, velocity, flags);
	}

	private static void sendAt(ServerPlayer player, ShipEntity ship, double poseTick, Vec3 feet, Vec3 velocity, int flags) {
		ServerShipAttachments.Session session = ServerShipAttachments.session(player);
		ServerShipAttachments.onLocalMove(player, new ShipLocalMovePayload(session.lastClientSeq(), session.serverSeq(), ship.getId(), poseTick, feet,
			velocity, 0.0F, 0.0F, flags));
	}

	/** Place le joueur sur le pont dans le monde, puis revendique l'attache comme le client ; vérifie l'acceptation. */
	static void attach(GameTestHelper helper, ShipEntity ship, ServerPlayer player, Vec3 feet) {
		Vec3 world = AttachFrames.worldPosition(ship.getTransform(), feet, player.getEyeHeight());
		player.snapTo(world.x, world.y, world.z, 0.0F, 0.0F);
		ServerShipAttachments.Session session = ServerShipAttachments.session(player);
		ServerShipAttachments.onLocalMove(player, new ShipLocalMovePayload(session.lastClientSeq() + 1, session.serverSeq(), ship.getId(),
			ship.level().getGameTime(), feet, Vec3.ZERO, 0.0F, 0.0F, ShipLocalMovePayload.ON_GROUND));
		helper.assertTrue(ShipAttachable.isAttached(player), "attache refusée en " + feet);
	}

	/** Détachement annoncé par le client (transition numérotée), aux pieds locaux {@code feet}, au tick de pose {@code poseTick}. */
	private static void detachAt(ServerPlayer player, double poseTick, Vec3 feet) {
		ServerShipAttachments.Session session = ServerShipAttachments.session(player);
		ServerShipAttachments.onLocalMove(player, new ShipLocalMovePayload(session.lastClientSeq() + 1, session.serverSeq(), -1, poseTick, feet,
			Vec3.ZERO, 0.0F, 0.0F, 0));
	}

	/** Revendication d'attache (transition numérotée) aux pieds locaux {@code feet}, au tick de pose {@code poseTick}, au sol. */
	private static void claimAt(ServerPlayer player, ShipEntity ship, double poseTick, Vec3 feet) {
		ServerShipAttachments.Session session = ServerShipAttachments.session(player);
		ServerShipAttachments.onLocalMove(player, new ShipLocalMovePayload(session.lastClientSeq() + 1, session.serverSeq(), ship.getId(), poseTick,
			feet, Vec3.ZERO, 0.0F, 0.0F, ShipLocalMovePayload.ON_GROUND));
	}

	private static Vec3 feet(ServerPlayer player) {
		ShipAttachment attachment = ShipAttachable.of(player);
		return attachment == null ? null : attachment.feet;
	}

	/** Pieds locaux du joueur égaux à {@code expected} ; échec lisible (pas d'exception) s'il n'est pas attaché. */
	private static void assertFeet(GameTestHelper helper, ServerPlayer player, Vec3 expected, String message) {
		Vec3 feet = feet(player);
		helper.assertTrue(expected.equals(feet), message + " : pieds " + feet + ", attendus " + expected);
	}

	private static ServerShipAttachments.Reason lastReason(ServerPlayer player) {
		return ServerShipAttachments.session(player).lastForcedReason;
	}

	/**
	 * Recouvrement toléré d'un bloc par la boîte du joueur : le jeu de contact tant qu'il est attaché (balayage réduit de ce jeu),
	 * rien une fois détaché (sorti des blocs : la physique vanilla laisserait traverser celui qu'il recouperait).
	 */
	private static double tolerance(ServerPlayer player) {
		return ShipAttachable.isAttached(player) ? AttachSettings.contactSlack : 1.0e-6;
	}

	private static void remove(GameTestHelper helper, ServerPlayer... players) {
		for (ServerPlayer player : players) {
			helper.getLevel().getServer().getPlayerList().remove(player);
		}
	}

	private static String name(String prefix) {
		return prefix + "-" + UUID.randomUUID().toString().substring(0, 6);
	}

	// --- 1.H1 : vitesse connue -------------------------------------------------------------------

	/**
	 * Pas nul annoncé à 9 blocs/tick : la vitesse connue reste nulle, une flèche tirée vers l'est part à 3 blocs/tick (dégâts de
	 * base 6, pas 24) ; puis un pas honnête de 0,2 bloc donne une vitesse connue de 0,2 bloc/tick.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 20)
	public void announcedVelocityIsNotKnownMovement(GameTestHelper helper) {
		ShipEntity ship = deck(helper, new BlockPos(1, 1, 1));
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		attach(helper, ship, player, CENTER);
		send(player, ship, CENTER, new Vec3(9.0, 0.0, 0.0), ShipLocalMovePayload.ON_GROUND);
		helper.runAfterDelay(1, () -> {
			helper.assertTrue(ShipAttachable.isAttached(player), "pas nul refusé");
			Vec3 known = player.getKnownMovement();
			helper.assertTrue(known.length() < 1.0e-9, "vitesse connue tirée de la vitesse annoncée : " + known);
			Arrow arrow = new Arrow(helper.getLevel(), player, new ItemStack(Items.ARROW), null);
			arrow.shootFromRotation(player, 0.0F, -90.0F, 0.0F, 3.0F, 0.0F);
			double speed = arrow.getDeltaMovement().length();
			helper.assertTrue(speed < 3.0 + 1.0e-6, String.format(Locale.ROOT, "flèche à %.3f blocs/tick (dégâts de base %d au lieu de 6)", speed,
				Mth.ceil(speed * 2.0)));
			send(player, ship, CENTER.add(0.2, 0.0, 0.0), new Vec3(0.2, 0.0, 0.0), ShipLocalMovePayload.ON_GROUND);
		});
		helper.runAfterDelay(2, () -> {
			try {
				Vec3 known = player.getKnownMovement();
				helper.assertTrue(known.distanceTo(new Vec3(0.2, 0.0, 0.0)) < 1.0e-9, "pas honnête : vitesse connue " + known);
			} finally {
				remove(helper, player);
				ship.discard();
			}
			helper.succeed();
		});
	}

	// --- 1.H2 : seau de pas, tick de pose, limites, vol sans appui ------------------------------

	/**
	 * Jusqu'à 100 pas de 1,5 bloc dans le même tick (aller-retour sur le pont, chacun valide seul) : un pas est refusé avant que la
	 * distance acceptée ne dépasse la contenance du seau (64 blocs) ; cinq ticks plus tard, un pas de 1,5 bloc repasse (seau
	 * rempli de 10 blocs).
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 20)
	public void stepBudgetBoundsPacketFlood(GameTestHelper helper) {
		ShipEntity ship = deck(helper, new BlockPos(1, 1, 1));
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		attach(helper, ship, player, CENTER);
		ServerShipAttachments.Session session = ServerShipAttachments.session(player);
		Vec3 east = CENTER.add(1.5, 0.0, 0.0);
		int accepted = 0;
		// Arrêt au premier refus : la suite ne ferait qu'accumuler des corrections (détachement au-delà de 20).
		for (int i = 0; i < 100 && ShipAttachable.isAttached(player) && session.budgetRefusals == 0; i++) {
			Vec3 target = feet(player).equals(CENTER) ? east : CENTER;
			send(player, ship, target, Vec3.ZERO, ShipLocalMovePayload.ON_GROUND);
			if (target.equals(feet(player))) {
				accepted++;
			}
		}
		helper.assertTrue(session.budgetRefusals > 0, "aucun pas refusé par le seau (" + accepted + " pas acceptés)");
		helper.assertTrue(accepted * 1.5 <= AttachSettings.stepBudgetCapacity + 1.0, "distance acceptée dans un tick : " + accepted * 1.5);
		helper.runAfterDelay(5, () -> {
			try {
				helper.assertTrue(ShipAttachable.isAttached(player), "détaché : " + lastReason(player));
				Vec3 from = feet(player);
				Vec3 target = from.equals(CENTER) ? east : CENTER;
				send(player, ship, target, Vec3.ZERO, ShipLocalMovePayload.ON_GROUND);
				helper.assertValueEqual(feet(player), target, "pas accepté après remplissage du seau");
			} finally {
				remove(helper, player);
				ship.discard();
			}
			helper.succeed();
		});
	}

	/**
	 * Tick de pose annoncé 1000 ticks dans le futur, puis 1005 : ramené au tick serveur, l'écart ne vaut plus 5 ticks (10 blocs
	 * permis) mais un seul ; un pas de 3 blocs est corrigé.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 20)
	public void futurePoseTickGivesNoExtraStep(GameTestHelper helper) {
		ShipEntity ship = deck(helper, new BlockPos(1, 1, 1));
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		try {
			attach(helper, ship, player, new Vec3(0.5, 1.0, 2.5));
			long now = ship.level().getGameTime();
			Vec3 start = feet(player);
			sendAt(player, ship, now + 1000, start, Vec3.ZERO, ShipLocalMovePayload.ON_GROUND);
			helper.assertValueEqual(feet(player), start, "pas nul accepté");
			sendAt(player, ship, now + 1005, start.add(3.0, 0.0, 0.0), new Vec3(3.0, 0.0, 0.0), ShipLocalMovePayload.ON_GROUND);
			helper.assertValueEqual(feet(player), start, "pas de 3 blocs accepté grâce au tick de pose futur");
			helper.assertValueEqual(ServerShipAttachments.session(player).corrections, 1, "corrections");
		} finally {
			remove(helper, player);
			ship.discard();
		}
		helper.succeed();
	}

	/**
	 * Tick de pose qui recule : un pas annoncé 40 ticks en arrière est relevé à 3 ticks derrière le plus grand vu. Puis, vaisseau
	 * lancé à 5 m/s, un détachement au tick t suivi d'une revendication à t − 16 (même œil monde, mais 4 blocs plus loin dans le
	 * repère du vaisseau, de l'autre côté d'une cloison) : relevée à t − 3, la pose met l'œil annoncé à 3,25 blocs de l'œil serveur,
	 * la revendication est refusée.
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 60)
	public void rewoundPoseTickIsRaised(GameTestHelper helper) {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, BlockPos.ZERO, new BlockPos(4, 0, 4), TopologyTests.armor());
		TopologyTests.box(storage, new BlockPos(2, 1, 0), new BlockPos(2, 2, 4), TopologyTests.armor());
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(1, 2, 5));
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		ServerShipAttachments.Session session = ServerShipAttachments.session(player);
		Vec3 west = new Vec3(0.7, 1.0, 2.5);
		attach(helper, ship, player, west);
		long start = ship.level().getGameTime();
		sendAt(player, ship, start, west, Vec3.ZERO, ShipLocalMovePayload.ON_GROUND);
		sendAt(player, ship, start - 40, west, Vec3.ZERO, ShipLocalMovePayload.ON_GROUND);
		helper.assertTrue(session.lastPoseTick() >= start - AttachSettings.poseTickRewind - 1.0e-9,
			"tick de pose reculé de 40 ticks retenu : " + (session.lastPoseTick() - start));
		ship.setVelocity(new Vector3d(5.0, 0.0, 0.0));
		helper.runAfterDelay(20, () -> {
			try {
				helper.assertTrue(ShipAttachable.isAttached(player), "détaché avant l'essai : " + lastReason(player));
				long now = ship.level().getGameTime();
				detachAt(player, now, west);
				helper.assertTrue(!ShipAttachable.isAttached(player), "détachement refusé");
				Vec3 eye = player.getEyePosition();
				ShipTransform past = ship.poseHistory().at(now - 16);
				helper.assertTrue(past != null, "pose de t − 16 absente de l'historique");
				Vec3 feet = past.toLocal(eye).subtract(0.0, player.getEyeHeight(), 0.0);
				helper.assertTrue(feet.x > 3.3, "pieds revendiqués de ce côté-ci de la cloison : " + feet);
				int rejected = session.rejectedClaims;
				claimAt(player, ship, now - 16, feet);
				helper.assertTrue(!ShipAttachable.isAttached(player), "attaché de l'autre côté de la cloison en " + feet(player));
				helper.assertValueEqual(session.rejectedClaims - rejected, 1, "revendications refusées");
			} finally {
				remove(helper, player);
				ship.discard();
			}
			helper.succeed();
		});
	}

	/**
	 * Boucle détachement-revendication : 30 paires dans un tick, chaque revendication 1,4 bloc plus loin sur un pont de 14 blocs
	 * (chacune valide seule) ; une seule revendication par tick, le joueur n'avance que de 1,4 bloc.
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 20)
	public void detachClaimLoopIsBounded(GameTestHelper helper) {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, BlockPos.ZERO, new BlockPos(13, 0, 2), TopologyTests.armor());
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(1, 1, 6));
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		Vec3 start = new Vec3(1.0, 1.0, 1.5);
		attach(helper, ship, player, start);
		helper.runAfterDelay(1, () -> {
			try {
				ServerShipAttachments.Session session = ServerShipAttachments.session(player);
				int accepted = session.acceptedClaims;
				Vec3 from = player.position();
				long now = ship.level().getGameTime();
				Vec3 next = start;
				for (int i = 0; i < 30; i++) {
					detachAt(player, now, ShipAttachable.isAttached(player) ? feet(player) : next);
					next = next.add(1.4, 0.0, 0.0);
					claimAt(player, ship, now, next);
				}
				double moved = player.position().distanceTo(from);
				helper.assertTrue(moved < 1.5, String.format(Locale.ROOT, "joueur déplacé de %.2f blocs dans le tick", moved));
				helper.assertValueEqual(session.acceptedClaims - accepted, 1, "revendications acceptées dans le tick");
			} finally {
				remove(helper, player);
				ship.discard();
			}
			helper.succeed();
		});
	}

	/**
	 * Distance d'une revendication prise dans le seau de pas : seau vidé par des pas (sous 1,5 bloc restant), détachement sur place,
	 * puis revendication à 1,45 bloc de l'œil serveur (valide seule) : refusée.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 20)
	public void claimDistanceComesFromTheBucket(GameTestHelper helper) {
		ShipEntity ship = deck(helper, new BlockPos(1, 1, 1));
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		attach(helper, ship, player, CENTER);
		helper.runAfterDelay(1, () -> {
			try {
				ServerShipAttachments.Session session = ServerShipAttachments.session(player);
				Vec3 east = CENTER.add(1.5, 0.0, 0.0);
				for (int i = 0; i < 100 && session.budgetRefusals == 0; i++) {
					send(player, ship, feet(player).equals(CENTER) ? east : CENTER, Vec3.ZERO, ShipLocalMovePayload.ON_GROUND);
				}
				helper.assertTrue(session.budgetRefusals > 0, "seau jamais vidé");
				Vec3 held = feet(player);
				long now = ship.level().getGameTime();
				detachAt(player, now, held);
				helper.assertTrue(!ShipAttachable.isAttached(player), "détachement refusé");
				int rejected = session.rejectedClaims;
				claimAt(player, ship, now, held.add(0.0, 0.0, held.z < 2.0 ? 1.45 : -1.45));
				helper.assertTrue(!ShipAttachable.isAttached(player), "revendication acceptée, seau vide");
				helper.assertValueEqual(session.rejectedClaims - rejected, 1, "revendications refusées");
			} finally {
				remove(helper, player);
				ship.discard();
			}
			helper.succeed();
		});
	}

	/**
	 * Revendication dans un mur de base : pierre du monde dans l'espace intérieur du vaisseau ; boîte locale libre (aucun bloc du
	 * vaisseau), sur le pont, à 0,9 bloc de l'œil serveur, mais dans la pierre : refusée. Au tick suivant, à côté du mur, acceptée.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 20)
	public void claimInsideBaseWallIsRefused(GameTestHelper helper) {
		ShipEntity ship = deck(helper, new BlockPos(1, 1, 1));
		helper.setBlock(new BlockPos(4, 2, 3), Blocks.STONE);
		helper.setBlock(new BlockPos(4, 3, 3), Blocks.STONE);
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		ServerShipAttachments.Session session = ServerShipAttachments.session(player);
		Vec3 beside = new Vec3(2.6, 1.0, 2.5);
		Vec3 world = AttachFrames.worldPosition(ship.getTransform(), beside, player.getEyeHeight());
		player.snapTo(world.x, world.y, world.z, 0.0F, 0.0F);
		claimAt(player, ship, ship.level().getGameTime(), new Vec3(3.5, 1.0, 2.5));
		helper.assertTrue(!ShipAttachable.isAttached(player), "attaché dans le mur en " + feet(player));
		helper.assertValueEqual(session.rejectedClaims, 1, "revendications refusées");
		helper.runAfterDelay(1, () -> {
			try {
				// Le client a reçu le refus et sa téléportation : il la confirme avant de revendiquer à nouveau (huitième passage, BL-3 :
				// revendication refusée tant qu'une téléportation attend).
				HullGuardGameTests.acceptTeleport(player);
				claimAt(player, ship, ship.level().getGameTime(), beside);
				helper.assertValueEqual(feet(player), beside, "attaché à côté du mur");
			} finally {
				remove(helper, player);
				ship.discard();
			}
			helper.succeed();
		});
	}

	/**
	 * Pas depuis une boîte enfoncée (pierre posée sur le joueur) : 1,9 bloc vers un mur du monde, qu'elle ne touchait pas, refusé
	 * (aucun nouveau contact, comme vanilla) ; sortir du bloc où il est enfoncé reste permis.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 20)
	public void stepThroughTerrainFromEmbeddedBoxIsCorrected(GameTestHelper helper) {
		ShipEntity ship = deck(helper, new BlockPos(1, 1, 1));
		for (int y = 2; y <= 3; y++) {
			for (int z = 1; z <= 5; z++) {
				helper.setBlock(new BlockPos(5, y, z), Blocks.STONE);
			}
		}
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		try {
			Vec3 start = new Vec3(2.0, 1.0, 2.5);
			attach(helper, ship, player, start);
			helper.setBlock(new BlockPos(3, 2, 3), Blocks.STONE);
			send(player, ship, new Vec3(3.9, 1.0, 2.5), new Vec3(1.9, 0.0, 0.0), ShipLocalMovePayload.ON_GROUND);
			helper.assertValueEqual(feet(player), start, "pas dans le mur du monde depuis une boîte enfoncée");
			helper.assertValueEqual(ServerShipAttachments.session(player).corrections, 1, "corrections");
			Vec3 out = new Vec3(1.0, 1.0, 2.5);
			send(player, ship, out, new Vec3(-1.0, 0.0, 0.0), ShipLocalMovePayload.ON_GROUND);
			helper.assertValueEqual(feet(player), out, "sortie du bloc");
		} finally {
			remove(helper, player);
			ship.discard();
		}
		helper.succeed();
	}

	/**
	 * Boîte de départ jugée à la pose du dernier pas accepté : pierre du monde posée sur la tête du joueur attaché, puis vaisseau
	 * lancé à 5 m/s qui l'en éloigne (elle ne le bloque pas : il en sort). Pas sur place au premier tick où elle ne le recoupe plus ;
	 * au tick suivant, le client annonce la pose de 3 ticks plus tôt, où elle le recoupait encore, et saute de 1,9 bloc par-dessus
	 * un muret du vaisseau d'un bloc de haut : refusé (libre au pas précédent, le rejeu voit le muret).
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 80)
	public void startBoxIsJudgedAtTheLastAcceptedPose(GameTestHelper helper) {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, BlockPos.ZERO, new BlockPos(5, 0, 4), TopologyTests.armor());
		storage.setBlockState(new BlockPos(3, 1, 2), TopologyTests.armor());
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(1, 2, 5));
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		Vec3 start = new Vec3(2.6, 1.0, 2.0);
		attach(helper, ship, player, start);
		// Pierre en local (2, 2, 1) : x de 2 à 3, au-dessus du pont, à l'écart du muret ; la boîte du joueur (x de 2,3 à 2,9, y de 1
		// à 2,8, z de 1,7 à 2,3) la recoupe.
		BlockPos stonePos = new BlockPos(3, 4, 6);
		helper.setBlock(stonePos, Blocks.STONE);
		AABB stone = new AABB(helper.absolutePos(stonePos));
		ship.setVelocity(new Vector3d(5.0, 0.0, 0.0));
		int[] phase = {0};
		helper.onEachTick(() -> {
			if (phase[0] == 2 || !ShipAttachable.isAttached(player)) {
				return;
			}
			long now = ship.level().getGameTime();
			ShipTransform pose = ship.poseHistory().at(now);
			double stoneMaxX = (pose != null ? pose : ship.getTransform()).toLocalAabb(stone).maxX;
			if (phase[0] == 0 && stoneMaxX < 2.3 - 1.0e-6) {
				send(player, ship, start, Vec3.ZERO, ShipLocalMovePayload.ON_GROUND);
				phase[0] = 1;
			} else if (phase[0] == 1) {
				ShipTransform past = ship.poseHistory().at(now - 3);
				helper.assertTrue(past != null && past.toLocalAabb(stone).maxX > 2.3 + 1.0e-6,
					"la pierre ne recoupe pas la boîte de départ à la pose annoncée");
				int corrections = ServerShipAttachments.session(player).corrections;
				sendAt(player, ship, now - 3, new Vec3(4.5, 1.0, 2.0), new Vec3(1.9, 0.0, 0.0), ShipLocalMovePayload.ON_GROUND);
				helper.assertValueEqual(feet(player), start, "saut par-dessus le muret accepté");
				helper.assertValueEqual(ServerShipAttachments.session(player).corrections - corrections, 1, "corrections");
				phase[0] = 2;
			}
		});
		helper.runAfterDelay(60, () -> {
			try {
				helper.assertValueEqual(phase[0], 2, "essai jamais fait (phase, détaché : " + lastReason(player) + ")");
			} finally {
				remove(helper, player);
				ship.discard();
			}
			helper.succeed();
		});
	}

	/**
	 * Détachement annoncé, borné comme un pas : un joueur à 8,5 blocs annonce son départ à 10,5 (hors des limites élargies de la
	 * marge) ; un autre, seau de pas vidé, annonce un départ à 2 blocs. Tous deux quittent le vaisseau au dernier point accepté.
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 20)
	public void announcedDetachIsBoundedLikeAStep(GameTestHelper helper) {
		ShipEntity ship = deck(helper, new BlockPos(1, 1, 6));
		ServerPlayer far = ShipAttachGameTests.survivalPlayer(helper);
		ServerPlayer flood = ShipAttachGameTests.survivalPlayer(helper);
		try {
			attach(helper, ship, far, CENTER);
			attach(helper, ship, flood, CENTER);
			for (int i = 1; i <= 3; i++) {
				send(far, ship, CENTER.add(2.0 * i, 0.0, 0.0), new Vec3(2.0, 0.0, 0.0), 0);
			}
			Vec3 edge = CENTER.add(6.0, 0.0, 0.0);
			helper.assertValueEqual(feet(far), edge, "marche dans la marge");
			long now = ship.level().getGameTime();
			detachAt(far, now, CENTER.add(8.0, 0.0, 0.0));
			helper.assertTrue(!ShipAttachable.isAttached(far), "détachement refusé");
			Vec3 expected = AttachFrames.worldPosition(ship.getTransform(), edge, far.getEyeHeight());
			helper.assertTrue(far.position().distanceTo(expected) < 1.0e-6, "départ hors des limites : " + far.position() + " au lieu de " + expected);

			ServerShipAttachments.Session session = ServerShipAttachments.session(flood);
			Vec3 east = CENTER.add(1.5, 0.0, 0.0);
			for (int i = 0; i < 100 && session.budgetRefusals == 0; i++) {
				send(flood, ship, feet(flood).equals(CENTER) ? east : CENTER, Vec3.ZERO, ShipLocalMovePayload.ON_GROUND);
			}
			helper.assertTrue(session.budgetRefusals > 0, "seau jamais vidé");
			Vec3 held = feet(flood);
			Vec3 announced = held.add(held.equals(CENTER) ? 2.0 : -2.0, 0.0, 0.0);
			detachAt(flood, now, announced);
			helper.assertTrue(!ShipAttachable.isAttached(flood), "détachement refusé");
			Vec3 heldWorld = AttachFrames.worldPosition(ship.getTransform(), held, flood.getEyeHeight());
			helper.assertTrue(flood.position().distanceTo(heldWorld) < 1.0e-6, "départ hors du seau : " + flood.position() + " au lieu de " + heldWorld);
		} finally {
			remove(helper, far, flood);
			ship.discard();
		}
		helper.succeed();
	}

	/**
	 * Vol de 30 km au départ d'un vaisseau : 2 blocs par tick (le pas maximal, dans le seau) vers l'est, à hauteur du pont. Détaché
	 * hors des limites élargies de la marge (5 + 4 blocs), avant la sortie de la zone de test ; il ne s'éloigne plus.
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 60)
	public void flightAwayFromShipDetaches(GameTestHelper helper) {
		ShipEntity ship = deck(helper, new BlockPos(1, 1, 6));
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		attach(helper, ship, player, CENTER);
		double originX = ship.getTransform().toWorld(Vec3.ZERO).x;
		int[] tick = {0};
		helper.onEachTick(() -> {
			if (tick[0] < 40 && ShipAttachable.isAttached(player)) {
				send(player, ship, feet(player).add(2.0, 0.0, 0.0), new Vec3(2.0, 0.0, 0.0), 0);
			}
			tick[0]++;
		});
		helper.runAfterDelay(45, () -> {
			try {
				helper.assertTrue(!ShipAttachable.isAttached(player), "toujours attaché à " + (player.getX() - originX) + " blocs du vaisseau");
				helper.assertValueEqual(lastReason(player), ServerShipAttachments.Reason.OUT_OF_BOUNDS, "raison du détachement");
				double reach = player.getX() - originX;
				helper.assertTrue(reach < 5.0 + AttachSettings.serverBoundsMargin + 0.5, "joueur à " + reach + " blocs de l'origine du vaisseau");
			} finally {
				remove(helper, player);
				ship.discard();
			}
			helper.succeed();
		});
	}

	/**
	 * Base éloignée par le dessus : enclos de pierre (murs de 3 blocs, ouvert en haut) à 5 blocs du pont. Le joueur monte au-dessus
	 * des murs, traverse en diagonale (1,98 bloc par tick) et redescend : détaché hors des limites, il n'entre jamais dans l'enclos.
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 60)
	public void farBaseFromAboveIsRefused(GameTestHelper helper) {
		for (int x = 10; x <= 15; x++) {
			for (int z = 10; z <= 15; z++) {
				helper.setBlock(new BlockPos(x, 1, z), Blocks.STONE);
				if (x == 10 || x == 15 || z == 10 || z == 15) {
					for (int y = 2; y <= 4; y++) {
						helper.setBlock(new BlockPos(x, y, z), Blocks.STONE);
					}
				}
			}
		}
		AABB inside = new AABB(helper.absoluteVec(new Vec3(11, 2, 11)), helper.absoluteVec(new Vec3(15, 5, 15)));
		ShipEntity ship = deck(helper, new BlockPos(0, 1, 0));
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		attach(helper, ship, player, CENTER);
		// Montée au-dessus des murs (local y = 4,2 : monde 5,2, murs jusqu'à 5), traversée, descente sur le sol de l'enclos.
		Vec3 high = new Vec3(2.5, 4.2, 2.5);
		Vec3 over = new Vec3(13.7, 4.2, 13.7);
		Vec3[] path = new Vec3[14];
		path[0] = new Vec3(2.5, 2.6, 2.5);
		path[1] = high;
		for (int i = 1; i <= 8; i++) {
			path[1 + i] = high.add(1.4 * i, 0.0, 1.4 * i);
		}
		helper.assertTrue(path[9].distanceTo(over) < 1.0e-9, "chemin : " + path[9]);
		path[10] = over.add(0.0, -1.6, 0.0);
		path[11] = over.add(0.0, -3.2, 0.0);
		path[12] = path[11];
		path[13] = path[11];
		int[] tick = {0};
		helper.onEachTick(() -> {
			helper.assertTrue(!inside.contains(player.position()), "joueur entré dans l'enclos au tick " + tick[0] + " : " + player.position());
			if (tick[0] < path.length && ShipAttachable.isAttached(player)) {
				send(player, ship, path[tick[0]], Vec3.ZERO, tick[0] >= 11 ? ShipLocalMovePayload.ON_GROUND : 0);
			}
			tick[0]++;
		});
		helper.runAfterDelay(20, () -> {
			try {
				helper.assertTrue(!inside.contains(player.position()), "joueur dans l'enclos : " + player.position());
				helper.assertTrue(!ShipAttachable.isAttached(player), "toujours attaché en " + feet(player));
				helper.assertValueEqual(lastReason(player), ServerShipAttachments.Reason.OUT_OF_BOUNDS, "raison du détachement");
			} finally {
				remove(helper, player);
				ship.discard();
			}
			helper.succeed();
		});
	}

	/**
	 * Rafale de 2000 pas de 2 blocs vers l'est dans un seul tick (4 km) : le joueur reste près du vaisseau, et le chunk de la
	 * destination annoncée n'est pas chargé (ni généré) 40 ticks plus tard.
	 */
	@GameTest(environment = NO_GRAVITY, skyAccess = true, maxTicks = 60)
	public void packetBurstLoadsNoFarChunk(GameTestHelper helper) {
		ShipEntity ship = deck(helper, new BlockPos(1, 10, 1));
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		attach(helper, ship, player, CENTER);
		Vec3 start = player.position();
		Vec3 feet = CENTER;
		for (int i = 0; i < 2000; i++) {
			feet = feet.add(2.0, 0.0, 0.0);
			send(player, ship, feet, new Vec3(2.0, 0.0, 0.0), 0);
		}
		Vec3 far = ship.getTransform().toWorld(feet);
		int chunkX = Mth.floor(far.x) >> 4;
		int chunkZ = Mth.floor(far.z) >> 4;
		helper.runAfterDelay(40, () -> {
			try {
				helper.assertTrue(!helper.getLevel().getChunkSource().hasChunk(chunkX, chunkZ), "chunk lointain " + chunkX + ", " + chunkZ + " chargé");
				double reach = player.position().distanceTo(start);
				helper.assertTrue(reach < 12.0, "joueur à " + reach + " blocs de son point de départ");
			} finally {
				remove(helper, player);
				ship.discard();
			}
			helper.succeed();
		});
	}

	/**
	 * Vol stationnaire à 2,6 blocs au-dessus du pont (dans les limites élargies, sans bloc autour, sans jetpack) : détaché pour
	 * vol après 80 ticks serveur (la règle vanilla), pas avant.
	 */
	@GameTest(environment = NO_GRAVITY, skyAccess = true, maxTicks = 140)
	public void hoveringAboardDetaches(GameTestHelper helper) {
		hoverUntilDetached(helper, deck(helper, new BlockPos(1, 1, 1)), null);
	}

	/**
	 * Même vol stationnaire à bord d'un vaisseau sans générateur, en apesanteur, dans le champ d'un vaisseau voisin : détaché aussi. Ses
	 * chocs sont ceux d'une dérive ({@code PlayerImpacts}), mais il pèse 1 g : planer n'y est pas permis.
	 */
	@GameTest(environment = "spacecraft-test:natural_gravity_off", skyAccess = true, maxTicks = 140)
	public void hoveringAboardInAnotherShipsFieldDetaches(GameTestHelper helper) {
		ShipEntity ship = deck(helper, new BlockPos(1, 3, 1));
		ship.setAnchored(true);
		ShipEntity neighbour = GravityGeneratorGameTests.singleBlock(helper, new BlockPos(3, 1, 3), 0.0);
		GravityGeneratorGameTests.field(neighbour, BlockPos.ZERO, 3, 7, 3);
		hoverUntilDetached(helper, ship, neighbour);
	}

	private static void hoverUntilDetached(GameTestHelper helper, ShipEntity ship, @Nullable ShipEntity neighbour) {
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		attach(helper, ship, player, CENTER);
		send(player, ship, CENTER.add(0.0, 1.3, 0.0), new Vec3(0.0, 1.3, 0.0), 0);
		send(player, ship, CENTER.add(0.0, 2.6, 0.0), new Vec3(0.0, 1.3, 0.0), 0);
		helper.assertValueEqual(feet(player), CENTER.add(0.0, 2.6, 0.0), "montée acceptée");
		int[] tick = {0};
		int[] detachedAt = {-1};
		helper.onEachTick(() -> {
			if (ShipAttachable.isAttached(player)) {
				send(player, ship, CENTER.add(0.0, 2.6, 0.0), Vec3.ZERO, 0);
			} else if (detachedAt[0] < 0) {
				detachedAt[0] = tick[0];
			}
			tick[0]++;
		});
		helper.runAfterDelay(120, () -> {
			try {
				helper.assertTrue(detachedAt[0] >= 0, "jamais détaché en vol stationnaire");
				helper.assertValueEqual(lastReason(player), ServerShipAttachments.Reason.FLOATING, "raison du détachement");
				helper.assertTrue(detachedAt[0] >= AttachSettings.maxUnsupportedTicks - 2 && detachedAt[0] <= AttachSettings.maxUnsupportedTicks + 10,
					"détaché au tick " + detachedAt[0]);
			} finally {
				remove(helper, player);
				ship.discard();
				if (neighbour != null) {
					neighbour.discard();
				}
			}
			helper.succeed();
		});
	}

	/**
	 * Joueurs honnêtes, 200 ticks à bord : sauts répétés, vol stationnaire au jetpack, vol stationnaire en créatif. Aucun n'est
	 * détaché ni corrigé.
	 */
	@GameTest(environment = NO_GRAVITY, skyAccess = true, maxTicks = 240)
	public void honestPlayersStayAttached(GameTestHelper helper) {
		ShipEntity ship = deck(helper, new BlockPos(1, 1, 1));
		ServerPlayer jumper = ShipAttachGameTests.survivalPlayer(helper);
		ServerPlayer jetpack = ShipAttachGameTests.survivalPlayer(helper);
		ServerPlayer creative = ConstructionTests.player(helper, GameType.CREATIVE, new BlockPos(1, 4, 1), name("float-creative"));
		SuitService.runtime(jetpack).set(SuitState.JETPACK_ON, true);
		Vec3 jumperStart = new Vec3(0.5, 1.0, 0.5);
		Vec3 jetpackHover = new Vec3(4.5, 3.6, 0.5);
		Vec3 creativeHover = new Vec3(4.5, 3.6, 4.5);
		attach(helper, ship, jumper, jumperStart);
		attach(helper, ship, jetpack, new Vec3(4.5, 1.0, 0.5));
		attach(helper, ship, creative, new Vec3(4.5, 1.0, 4.5));
		send(jetpack, ship, jetpackHover.add(0.0, -1.3, 0.0), new Vec3(0.0, 1.3, 0.0), 0);
		send(jetpack, ship, jetpackHover, new Vec3(0.0, 1.3, 0.0), 0);
		send(creative, ship, creativeHover.add(0.0, -1.3, 0.0), new Vec3(0.0, 1.3, 0.0), 0);
		send(creative, ship, creativeHover, new Vec3(0.0, 1.3, 0.0), 0);
		int[] tick = {0};
		double[] jump = {0.0, 0.0};
		helper.onEachTick(() -> {
			if (tick[0] >= 200) {
				return;
			}
			for (ServerPlayer player : new ServerPlayer[] {jumper, jetpack, creative}) {
				helper.assertTrue(ShipAttachable.isAttached(player), player.getScoreboardName() + " détaché au tick " + tick[0] + " : " + lastReason(player));
			}
			// Saut vanilla : 0,42 au départ, gravité 0,08, frottement 0,98 ; un tick au sol entre deux sauts.
			int flags;
			if (jump[0] <= 0.0 && jump[1] <= 0.0) {
				jump[1] = 0.42;
				flags = ShipLocalMovePayload.JUMPED;
			} else {
				flags = 0;
			}
			jump[0] += jump[1];
			jump[1] = (jump[1] - 0.08) * 0.98;
			if (jump[0] <= 0.0) {
				jump[0] = 0.0;
				jump[1] = 0.0;
				flags |= ShipLocalMovePayload.ON_GROUND;
			}
			send(jumper, ship, jumperStart.add(0.0, jump[0], 0.0), new Vec3(0.0, jump[1], 0.0), flags);
			send(jetpack, ship, jetpackHover, Vec3.ZERO, 0);
			send(creative, ship, creativeHover, Vec3.ZERO, 0);
			tick[0]++;
		});
		helper.runAfterDelay(205, () -> {
			try {
				for (ServerPlayer player : new ServerPlayer[] {jumper, jetpack, creative}) {
					ServerShipAttachments.Session session = ServerShipAttachments.session(player);
					helper.assertTrue(ShipAttachable.isAttached(player), player.getScoreboardName() + " détaché : " + session.lastForcedReason);
					helper.assertValueEqual(session.corrections, 0, player.getScoreboardName() + " : corrections");
					helper.assertValueEqual(session.forcedDetaches, 0, player.getScoreboardName() + " : détachements imposés");
				}
			} finally {
				remove(helper, jumper, jetpack, creative);
				ship.discard();
			}
			helper.succeed();
		});
	}

	/**
	 * Chute honnête de 39 blocs à bord (pieds de y local 40 au pont en 1 ; pilier de 38 blocs et palier en haut, à l'écart) :
	 * environ 35 ticks sans appui ; ni détaché, ni corrigé. Joueur invulnérable (la chute le tuerait).
	 */
	@GameTest(environment = NO_GRAVITY, skyAccess = true, maxTicks = 100)
	public void longFallAboardStaysAttached(GameTestHelper helper) {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, BlockPos.ZERO, new BlockPos(4, 0, 4), TopologyTests.armor());
		TopologyTests.box(storage, new BlockPos(0, 1, 0), new BlockPos(0, 38, 0), TopologyTests.armor());
		TopologyTests.box(storage, new BlockPos(0, 39, 0), new BlockPos(2, 39, 2), TopologyTests.armor());
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(1, 1, 1));
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		player.setInvulnerable(true);
		attach(helper, ship, player, new Vec3(2.5, 40.0, 1.5));
		// Un pas hors du palier (boîte de 3,0 à 3,6), puis la chute vanilla jusqu'au pont.
		send(player, ship, new Vec3(3.3, 40.0, 1.5), new Vec3(0.8, 0.0, 0.0), 0);
		double[] fall = {40.0, 0.0};
		int[] ticks = {0};
		helper.onEachTick(() -> {
			if (fall[0] <= 1.0) {
				return;
			}
			helper.assertTrue(ShipAttachable.isAttached(player), "détaché pendant la chute au tick " + ticks[0] + " : " + lastReason(player));
			fall[1] = (fall[1] - 0.08) * 0.98;
			fall[0] = Math.max(1.0, fall[0] + fall[1]);
			send(player, ship, new Vec3(3.3, fall[0], 1.5), new Vec3(0.0, fall[1], 0.0), fall[0] <= 1.0 ? ShipLocalMovePayload.ON_GROUND : 0);
			ticks[0]++;
		});
		helper.runAfterDelay(80, () -> {
			try {
				ServerShipAttachments.Session session = ServerShipAttachments.session(player);
				helper.assertTrue(fall[0] <= 1.0, "chute inachevée : " + fall[0]);
				helper.assertTrue(ticks[0] >= 30, "chute trop courte pour le test : " + ticks[0] + " ticks");
				helper.assertTrue(ShipAttachable.isAttached(player), "détaché : " + session.lastForcedReason);
				helper.assertValueEqual(session.corrections, 0, "corrections");
				helper.assertValueEqual(feet(player), new Vec3(3.3, 1.0, 1.5), "posé sur le pont");
			} finally {
				remove(helper, player);
				ship.discard();
			}
			helper.succeed();
		});
	}

	/**
	 * Chute lente (effet de chute lente : gravité 0,01, vitesse limite 0,49 bloc/tick) de 39 blocs à bord, dans un hangar sans bloc
	 * autour : environ 125 ticks, bien plus que les 80 tolérés, mais les ticks de descente ne comptent pas ; ni détaché, ni corrigé.
	 */
	@GameTest(environment = NO_GRAVITY, skyAccess = true, maxTicks = 200)
	public void slowFallAboardStaysAttached(GameTestHelper helper) {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, BlockPos.ZERO, new BlockPos(4, 0, 4), TopologyTests.armor());
		TopologyTests.box(storage, new BlockPos(0, 1, 0), new BlockPos(0, 38, 0), TopologyTests.armor());
		TopologyTests.box(storage, new BlockPos(0, 39, 0), new BlockPos(2, 39, 2), TopologyTests.armor());
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(1, 1, 1));
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		player.setInvulnerable(true);
		player.addEffect(new MobEffectInstance(MobEffects.SLOW_FALLING, 400));
		attach(helper, ship, player, new Vec3(2.5, 40.0, 1.5));
		send(player, ship, new Vec3(3.3, 40.0, 1.5), new Vec3(0.8, 0.0, 0.0), 0);
		double[] fall = {40.0, 0.0};
		int[] ticks = {0};
		helper.onEachTick(() -> {
			if (fall[0] <= 1.0) {
				return;
			}
			helper.assertTrue(ShipAttachable.isAttached(player), "détaché pendant la chute au tick " + ticks[0] + " : " + lastReason(player));
			fall[1] = (fall[1] - 0.01) * 0.98;
			fall[0] = Math.max(1.0, fall[0] + fall[1]);
			send(player, ship, new Vec3(3.3, fall[0], 1.5), new Vec3(0.0, fall[1], 0.0), fall[0] <= 1.0 ? ShipLocalMovePayload.ON_GROUND : 0);
			ticks[0]++;
		});
		helper.runAfterDelay(170, () -> {
			try {
				ServerShipAttachments.Session session = ServerShipAttachments.session(player);
				helper.assertTrue(fall[0] <= 1.0, "chute inachevée : " + fall[0]);
				helper.assertTrue(ticks[0] > AttachSettings.maxUnsupportedTicks + 20, "chute trop courte pour le test : " + ticks[0] + " ticks");
				helper.assertTrue(ShipAttachable.isAttached(player), "détaché : " + session.lastForcedReason);
				helper.assertValueEqual(session.corrections, 0, "corrections");
			} finally {
				remove(helper, player);
				ship.discard();
			}
			helper.succeed();
		});
	}

	/**
	 * Apesanteur puis retour de la gravité : 100 ticks en vol stationnaire sans bloc autour, sans gravité (aucune limite), puis 25
	 * ticks avec : le compteur est resté à zéro, pas de détachement immédiat.
	 */
	@GameTest(environment = NO_GRAVITY, skyAccess = true, maxTicks = 160)
	public void weightlessnessKeepsTheFloatingCounterAtZero(GameTestHelper helper) {
		ShipEntity ship = deck(helper, new BlockPos(1, 1, 1));
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		attach(helper, ship, player, CENTER);
		player.setNoGravity(true);
		Vec3 hover = CENTER.add(0.0, 2.6, 0.0);
		send(player, ship, CENTER.add(0.0, 1.3, 0.0), new Vec3(0.0, 1.3, 0.0), 0);
		send(player, ship, hover, new Vec3(0.0, 1.3, 0.0), 0);
		helper.assertValueEqual(feet(player), hover, "montée acceptée");
		int[] tick = {0};
		int[] detachedAt = {-1};
		helper.onEachTick(() -> {
			if (tick[0] == 100) {
				player.setNoGravity(false);
			}
			if (ShipAttachable.isAttached(player)) {
				send(player, ship, hover, Vec3.ZERO, 0);
			} else if (detachedAt[0] < 0) {
				detachedAt[0] = tick[0];
			}
			tick[0]++;
		});
		helper.runAfterDelay(125, () -> {
			try {
				helper.assertTrue(detachedAt[0] < 0, "détaché au tick " + detachedAt[0] + " : " + lastReason(player));
			} finally {
				remove(helper, player);
				ship.discard();
			}
			helper.succeed();
		});
	}

	/**
	 * Compteur de vol vanilla : l'état « en l'air » tiré du dernier paquet vanilla d'avant l'attache est effacé à l'attache (les
	 * paquets vanilla ne le mettent plus à jour pendant l'attache), et le compteur repart de zéro.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 20)
	public void vanillaFloatingStateIsClearedAtAttach(GameTestHelper helper) {
		ShipEntity ship = deck(helper, new BlockPos(1, 1, 1));
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		ServerGamePacketListenerImplAccessor vanilla = (ServerGamePacketListenerImplAccessor) player.connection;
		try {
			vanilla.spacecraft$setClientFloating(true);
			vanilla.spacecraft$setAboveGroundTicks(30);
			attach(helper, ship, player, CENTER);
			helper.assertTrue(!vanilla.spacecraft$isClientFloating(), "état « en l'air » d'avant l'attache conservé");
			helper.assertValueEqual(vanilla.spacecraft$aboveGroundTicks(), 0, "compteur de vol à l'attache");
		} finally {
			remove(helper, player);
			ship.discard();
		}
		helper.succeed();
	}

	// --- 1.H2, troisième passage : joueur porté dans le repère du monde --------------------------

	/**
	 * Éperonnage : joueur attaché qui flotte 1,5 bloc devant la proue (dans la marge), vaisseau lancé à 4 m/s contre le mur d'un
	 * bloc d'une base. Porté contre le mur, le joueur y est retenu à bord (0.4.0 ; avant, détaché {@code OBSTRUCTED}) : il n'entre jamais
	 * dans le mur, et un détachement sur place ensuite, à ses pieds annoncés, qui sont maintenant dans la base, ne l'y pose pas.
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 80)
	public void rammingIntoBaseWallKeepsThePlayerOutside(GameTestHelper helper) {
		for (int y = 1; y <= 6; y++) {
			for (int z = 3; z <= 12; z++) {
				helper.setBlock(new BlockPos(10, y, z), Blocks.STONE);
			}
		}
		double wall = helper.absoluteVec(new Vec3(10.0, 0.0, 0.0)).x;
		ShipEntity ship = deck(helper, new BlockPos(1, 2, 5));
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		attach(helper, ship, player, CENTER);
		send(player, ship, new Vec3(4.5, 1.0, 2.5), new Vec3(2.0, 0.0, 0.0), 0);
		Vec3 front = new Vec3(6.5, 1.0, 2.5);
		send(player, ship, front, new Vec3(2.0, 0.0, 0.0), 0);
		helper.assertValueEqual(feet(player), front, "devant la proue");
		ship.setVelocity(new Vector3d(4.0, 0.0, 0.0));
		int[] tick = {0};
		helper.onEachTick(() -> {
			tick[0]++;
			helper.assertTrue(player.getBoundingBox().maxX <= wall + tolerance(player), "joueur dans le mur au tick " + tick[0] + " : x max "
				+ player.getBoundingBox().maxX);
		});
		helper.runAfterDelay(40, () -> {
			try {
				assertHeldAboard(helper, player, front);
				// Muet depuis 40 ticks, il annonce les pieds de son dernier pas, passés derrière le mur.
				Vec3 announced = AttachFrames.worldPosition(ship.getTransform(), front, player.getEyeHeight());
				helper.assertTrue(announced.x > wall, "montage : pieds annoncés hors du mur : " + announced);
				detachAt(player, ship.level().getGameTime(), front);
				helper.assertTrue(!ShipAttachable.isAttached(player), "détachement refusé");
				helper.assertTrue(player.getBoundingBox().maxX <= wall + 1.0e-6, "joueur dans la base : " + player.position());
			} finally {
				remove(helper, player);
				ship.discard();
			}
			helper.succeed();
		});
	}

	/**
	 * {@code poseTick} tenu bas (t − 64, relevé au retard maximal du client : t − 16 sans latence) : vaisseau à 5 m/s le long du mur
	 * d'une base, percé d'une porte. Au tick où la porte, à la pose retenue, est à côté du joueur (4 blocs derrière lui à la pose
	 * courante), il la franchit en trois pas de 2 blocs (acceptés : jugés à cette pose), puis annonce son détachement à la pose
	 * courante. Balayé dans le monde depuis le dernier placement, il part du point du contact avec le mur, pas de la base.
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 80)
	public void stalePoseTickBesideWallDoesNotEnterTheBase(GameTestHelper helper) {
		// Mur en z = 7 (relatif), y de 2 à 6, x de 0 à 15, porte en x = 6 (y = 3 et 4) ; la base au-delà (z ≥ 8).
		for (int x = 0; x <= 15; x++) {
			for (int y = 2; y <= 6; y++) {
				if (x != 6 || y > 4 || y < 3) {
					helper.setBlock(new BlockPos(x, y, 7), Blocks.STONE);
				}
			}
		}
		double wall = helper.absoluteVec(new Vec3(0.0, 0.0, 7.0)).z;
		Vec3 door = helper.absoluteVec(new Vec3(6.5, 3.0, 7.5));
		ShipEntity ship = deck(helper, new BlockPos(1, 2, 1));
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		Vec3 start = new Vec3(2.5, 1.0, 2.5);
		Vec3 world = AttachFrames.worldPosition(ship.getTransform(), start, player.getEyeHeight());
		player.snapTo(world.x, world.y, world.z, 0.0F, 0.0F);
		claimAt(player, ship, ship.level().getGameTime() - 64, start);
		helper.assertTrue(ShipAttachable.isAttached(player), "attache refusée");
		ship.setVelocity(new Vector3d(5.0, 0.0, 0.0));
		boolean[] done = {false};
		helper.onEachTick(() -> {
			if (done[0] || !ShipAttachable.isAttached(player)) {
				return;
			}
			long now = ship.level().getGameTime();
			ShipTransform held = ship.poseHistory().at(now - 16);
			if (held == null || Math.abs(held.toLocal(door).x - start.x) > 0.13) {
				return;
			}
			helper.assertTrue(Math.abs(ship.getTransform().toLocal(door).x - start.x) > 3.0, "porte encore à côté du joueur à la pose courante");
			for (int i = 1; i <= 3; i++) {
				sendAt(player, ship, now - 64, start.add(0.0, 0.0, 2.0 * i), new Vec3(0.0, 0.0, 2.0), 0);
			}
			helper.assertValueEqual(feet(player), start.add(0.0, 0.0, 6.0), "porte franchie à la pose retenue");
			detachAt(player, now, feet(player));
			done[0] = true;
		});
		helper.runAfterDelay(60, () -> {
			try {
				helper.assertTrue(done[0], "essai jamais fait (détaché : " + lastReason(player) + ")");
				helper.assertTrue(!ShipAttachable.isAttached(player), "toujours attaché");
				helper.assertTrue(player.getBoundingBox().maxZ <= wall + 1.0e-6, "joueur dans la base : " + player.position());
			} finally {
				remove(helper, player);
				ship.discard();
			}
			helper.succeed();
		});
	}

	/**
	 * Détachement à une pose ancienne, revendication à la pose courante : vaisseau à 12 m/s, cloison d'un bloc, joueur à l'est. Il
	 * annonce son détachement 3 ticks en arrière (posé, dans le monde, 1,8 bloc derrière sa place), puis revendique à la pose
	 * courante de l'autre côté de la cloison (même œil monde ; 1,8 bloc dans le repère du vaisseau, sous le pas maximal, seau plein) :
	 * refusée, le chemin local depuis le point de détachement traverse la cloison.
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 40)
	public void lowDetachThenClaimAtNowGainsNothing(GameTestHelper helper) {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, BlockPos.ZERO, new BlockPos(4, 0, 4), TopologyTests.armor());
		TopologyTests.box(storage, new BlockPos(2, 1, 0), new BlockPos(2, 2, 4), TopologyTests.armor());
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(1, 2, 5));
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		ServerShipAttachments.Session session = ServerShipAttachments.session(player);
		Vec3 east = new Vec3(3.4, 1.0, 2.5);
		attach(helper, ship, player, east);
		ship.setVelocity(new Vector3d(12.0, 0.0, 0.0));
		helper.runAfterDelay(6, () -> {
			try {
				long now = ship.level().getGameTime();
				send(player, ship, east, Vec3.ZERO, ShipLocalMovePayload.ON_GROUND);
				detachAt(player, now - 3, east);
				helper.assertTrue(!ShipAttachable.isAttached(player), "détachement refusé");
				Vec3 feet = AttachFrames.feetFromEye(ship.getTransform(), player.getEyePosition(), player.getEyeHeight());
				helper.assertTrue(feet.x > 1.3 && feet.x < 1.75, "pieds revendiqués à l'ouest de la cloison : " + feet);
				int rejected = session.rejectedClaims;
				claimAt(player, ship, now, feet);
				helper.assertTrue(!ShipAttachable.isAttached(player), "attaché de l'autre côté de la cloison en " + feet(player));
				helper.assertValueEqual(session.rejectedClaims - rejected, 1, "revendications refusées");
			} finally {
				remove(helper, player);
				ship.discard();
			}
			helper.succeed();
		});
	}

	/**
	 * Vaisseau rapide (80 m/s, 4 blocs par tick) qui passe sous un mur d'un bloc d'épaisseur à hauteur de tête, posé juste devant
	 * le joueur : le mur est entre deux placements (la boîte n'est dans le mur à aucun des deux). Le balayage l'arrête au contact.
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 20)
	public void fastShipCannotCarryThePlayerThroughAThinWall(GameTestHelper helper) {
		ShipEntity ship = deck(helper, new BlockPos(0, 2, 5));
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		attach(helper, ship, player, new Vec3(0.5, 1.0, 2.5));
		ship.setVelocity(new Vector3d(80.0, 0.0, 0.0));
		double origin = helper.absoluteVec(Vec3.ZERO).x;
		int[] wall = {Integer.MIN_VALUE};
		helper.runAfterDelay(1, () -> {
			// Mur en y = 4 et 5 (le pont, en y = 2, passe dessous ; la boîte du joueur va de 3 à 4,8), de 0,7 à 1,7 bloc devant elle.
			wall[0] = Mth.ceil(player.getBoundingBox().maxX - origin + 0.1);
			for (int y = 4; y <= 5; y++) {
				for (int z = 4; z <= 11; z++) {
					helper.setBlock(new BlockPos(wall[0], y, z), Blocks.STONE);
				}
			}
		});
		helper.runAfterDelay(3, () -> {
			try {
				double maxX = player.getBoundingBox().maxX - origin;
				helper.assertTrue(maxX <= wall[0] + 1.0e-6, String.format(Locale.ROOT, "joueur passé à travers le mur en x = %d : x max %.3f", wall[0], maxX));
				helper.assertTrue(!ShipAttachable.isAttached(player), "toujours attaché");
				helper.assertValueEqual(lastReason(player), ServerShipAttachments.Reason.OBSTRUCTED, "raison du détachement");
			} finally {
				remove(helper, player);
				ship.discard();
			}
			helper.succeed();
		});
	}

	/** Un bloc du monde le retient à bord, en deçà des pieds {@code last} de son dernier pas : jamais détaché par le serveur. */
	private static void assertHeldAboard(GameTestHelper helper, ServerPlayer player, Vec3 last) {
		ShipAttachment attachment = ShipAttachable.of(player);
		helper.assertTrue(attachment != null, "détaché : " + lastReason(player));
		helper.assertTrue(attachment.lastPlacedFeet != null && attachment.lastPlacedFeet.x < last.x - 0.1,
			"montage : pas retenu, placé en " + attachment.lastPlacedFeet + ", dernier pas " + last);
	}

	/**
	 * Coincé : joueur debout à 0,1 bloc devant une paroi arrière du pont, linteau de pierre du monde devant lui, à hauteur de tête
	 * (le pont passe dessous). Vitesse choisie pour qu'au tick du contact, un arrêt au contact réduit du jeu (0,001) laisse la
	 * paroi à 0,0005 bloc derrière lui : la sortie du linteau vers l'arrière entrerait dans la paroi, et il resterait dans le
	 * linteau. Arrêté au contact exact, il n'y entre pas (au-delà du jeu tant qu'il est attaché, pas du tout une fois détaché).
	 * Balayage jugé seul : l'arrivée est oubliée, le serveur ne lui rend pas de place à bord ({@link SafeArrival}, 0.4.0).
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 60)
	public void squeezedPlayerIsStoppedAtTheExactContact(GameTestHelper helper) {
		squeezed(helper, false);
	}

	/** Le même, que le serveur peut replacer à bord : jamais dans le linteau, ni derrière. */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 60)
	public void squeezedPlayerIsNeverPutPastTheLintel(GameTestHelper helper) {
		squeezed(helper, true);
	}

	private static void squeezed(GameTestHelper helper, boolean rescued) {
		for (int y = 4; y <= 5; y++) {
			for (int z = 3; z <= 12; z++) {
				helper.setBlock(new BlockPos(4, y, z), Blocks.STONE);
			}
		}
		double wall = helper.absoluteVec(new Vec3(4.0, 0.0, 0.0)).x;
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, BlockPos.ZERO, new BlockPos(4, 0, 4), TopologyTests.armor());
		TopologyTests.box(storage, new BlockPos(0, 1, 0), new BlockPos(0, 2, 4), TopologyTests.armor());
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(1, 2, 5));
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		attach(helper, ship, player, CENTER);
		Vec3 nearWall = new Vec3(1.4, 1.0, 2.5);
		send(player, ship, nearWall, new Vec3(-1.1, 0.0, 0.0), ShipLocalMovePayload.ON_GROUND);
		helper.assertValueEqual(feet(player), nearWall, "devant la paroi arrière");
		// Face avant à 1,3 bloc du linteau, paroi à 0,1 derrière : contact au 7e tick ; 7 ticks font 1,4005 bloc.
		ship.setVelocity(new Vector3d(1.4005 / 7.0 * 20.0, 0.0, 0.0));
		helper.onEachTick(() -> {
			if (!rescued && !ShipAttachable.isAttached(player)) {
				SafeArrival.forget(player);
			}
			helper.assertTrue(player.getBoundingBox().maxX <= wall + tolerance(player), "joueur dans le linteau : x max " + player.getBoundingBox().maxX);
		});
		helper.runAfterDelay(30, () -> {
			try {
				helper.assertTrue(rescued || !ShipAttachable.isAttached(player), "toujours attaché");
				helper.assertValueEqual(lastReason(player), ServerShipAttachments.Reason.OBSTRUCTED, "raison du détachement");
			} finally {
				remove(helper, player);
				ship.discard();
			}
			helper.succeed();
		});
	}

	/**
	 * Plafond : pont qui monte à 4 m/s sous un plafond de pierre. Raclé au contact de la tête, le joueur est posé juste sous le
	 * plafond, pas dedans : il ne pourrait en sortir que vers le bas, dans le pont, ce que la sortie des jeux de contact refuse.
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 60)
	public void risingShipStopsThePlayerUnderTheCeiling(GameTestHelper helper) {
		for (int x = 0; x <= 7; x++) {
			for (int z = 0; z <= 7; z++) {
				helper.setBlock(new BlockPos(x, 6, z), Blocks.STONE);
			}
		}
		double ceiling = helper.absoluteVec(new Vec3(0.0, 6.0, 0.0)).y;
		ShipEntity ship = deck(helper, new BlockPos(1, 1, 1));
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		attach(helper, ship, player, CENTER);
		ship.setVelocity(new Vector3d(0.0, 4.0, 0.0));
		helper.onEachTick(() -> helper.assertTrue(player.getBoundingBox().maxY <= ceiling + tolerance(player), "joueur dans le plafond : y max "
			+ player.getBoundingBox().maxY));
		helper.runAfterDelay(30, () -> {
			try {
				helper.assertTrue(!ShipAttachable.isAttached(player), "toujours attaché");
				helper.assertValueEqual(lastReason(player), ServerShipAttachments.Reason.OBSTRUCTED, "raison du détachement");
			} finally {
				remove(helper, player);
				ship.discard();
			}
			helper.succeed();
		});
	}

	/**
	 * Autre vaisseau sur le chemin : un pont porte le joueur à 4 m/s vers un mur de blocs d'un second vaisseau immobile, à hauteur
	 * de tête (le pont passe dessous) : raclé au contact, jamais de l'autre côté de ce mur.
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 60)
	public void carriedIntoAnotherShipIsStopped(GameTestHelper helper) {
		ShipBlockStorage wallStorage = new ShipBlockStorage();
		TopologyTests.box(wallStorage, BlockPos.ZERO, new BlockPos(0, 1, 6), TopologyTests.armor());
		ShipEntity station = TopologyTests.spawn(helper, wallStorage, new BlockPos(9, 4, 4));
		ShipEntity ship = deck(helper, new BlockPos(1, 2, 5));
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		attach(helper, ship, player, CENTER);
		double wall = station.getTransform().toWorld(Vec3.ZERO).x;
		ship.setVelocity(new Vector3d(4.0, 0.0, 0.0));
		helper.onEachTick(() -> helper.assertTrue(player.getBoundingBox().maxX <= wall + tolerance(player), "joueur dans le mur du second vaisseau : x max "
			+ player.getBoundingBox().maxX));
		helper.runAfterDelay(40, () -> {
			try {
				helper.assertTrue(!ShipAttachable.isAttached(player), "toujours attaché");
				helper.assertValueEqual(lastReason(player), ServerShipAttachments.Reason.OBSTRUCTED, "raison du détachement");
			} finally {
				remove(helper, player);
				ship.discard();
				station.discard();
			}
			helper.succeed();
		});
	}

	/**
	 * Première revendication annoncée 64 ticks en arrière : tick de pose relevé au retard maximal du client (affichage, latence
	 * plafonnée, dérive de son horloge ; 16 ticks sans latence), pas aux 64 ticks de l'historique.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 20)
	public void firstClaimPoseLagIsBounded(GameTestHelper helper) {
		ShipEntity ship = deck(helper, new BlockPos(1, 1, 1));
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		helper.runAfterDelay(1, () -> {
			try {
				long now = ship.level().getGameTime();
				Vec3 world = AttachFrames.worldPosition(ship.getTransform(), CENTER, player.getEyeHeight());
				player.snapTo(world.x, world.y, world.z, 0.0F, 0.0F);
				claimAt(player, ship, now - 64, CENTER);
				helper.assertTrue(ShipAttachable.isAttached(player), "attache refusée");
				double lag = now - ServerShipAttachments.session(player).lastPoseTick();
				helper.assertTrue(lag <= 16.0 + 1.0e-9, "retard du tick de pose retenu : " + lag + " ticks");
			} finally {
				remove(helper, player);
				ship.discard();
			}
			helper.succeed();
		});
	}

	/**
	 * Deux revendications dans un tick (attache au pont A, transfert au pont B voisin : paquets groupés par le réseau) : la seconde
	 * est reportée, ni refusée ni renvoyée en arrière ; à la fin du tick suivant, le joueur est sur B.
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, maxTicks = 20)
	public void secondClaimInATickIsDeferred(GameTestHelper helper) {
		ShipEntity a = deck(helper, new BlockPos(1, 1, 1));
		ShipEntity b = deck(helper, new BlockPos(6, 1, 1));
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		ServerShipAttachments.Session session = ServerShipAttachments.session(player);
		attach(helper, a, player, new Vec3(4.7, 1.0, 2.5));
		Vec3 onB = new Vec3(0.2, 1.0, 2.5);
		int rejected = session.rejectedClaims;
		int deferred = session.deferredClaims;
		claimAt(player, b, b.level().getGameTime(), onB);
		helper.assertTrue(ServerShipAttachments.shipOf(player) == a, "transfert traité dans le tick de l'attache");
		helper.assertValueEqual(session.deferredClaims - deferred, 1, "revendications reportées");
		helper.assertValueEqual(session.rejectedClaims - rejected, 0, "revendications refusées");
		helper.runAfterDelay(1, () -> {
			try {
				helper.assertTrue(ServerShipAttachments.shipOf(player) == b, "transfert reporté jamais fait (rejets : " + (session.rejectedClaims - rejected) + ")");
				helper.assertValueEqual(feet(player), onB, "pieds sur B");
			} finally {
				remove(helper, player);
				a.discard();
				b.discard();
			}
			helper.succeed();
		});
	}

	/**
	 * Revendication à travers une grille : barreaux de fer du monde (1/8 de bloc d'épaisseur) en travers du pont ; le joueur, pas
	 * encore attaché, se tient d'un côté et revendique une place de l'autre, à 1,3 bloc (dans la continuité de 1,5 bloc, place
	 * libre) : refusée, son chemin dans le monde traverse les barreaux. Au tick suivant, sur place, acceptée.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 20)
	public void claimThroughIronBarsIsRefused(GameTestHelper helper) {
		ShipEntity ship = deck(helper, new BlockPos(1, 1, 1));
		BlockState bars = Blocks.IRON_BARS.defaultBlockState().setValue(IronBarsBlock.NORTH, true).setValue(IronBarsBlock.SOUTH, true);
		for (int y = 2; y <= 3; y++) {
			for (int z = 1; z <= 5; z++) {
				helper.setBlock(new BlockPos(3, y, z), bars);
			}
		}
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		ServerShipAttachments.Session session = ServerShipAttachments.session(player);
		Vec3 here = new Vec3(2.0, 1.0, 2.5);
		Vec3 world = AttachFrames.worldPosition(ship.getTransform(), here, player.getEyeHeight());
		player.snapTo(world.x, world.y, world.z, 0.0F, 0.0F);
		int rejected = session.rejectedClaims;
		claimAt(player, ship, ship.level().getGameTime(), new Vec3(3.3, 1.0, 2.5));
		helper.assertTrue(!ShipAttachable.isAttached(player), "attaché de l'autre côté des barreaux en " + feet(player));
		helper.assertValueEqual(session.rejectedClaims, rejected + 1, "revendications refusées");
		helper.runAfterDelay(1, () -> {
			try {
				// Téléportation du refus confirmée, comme le client (BL-3).
				HullGuardGameTests.acceptTeleport(player);
				claimAt(player, ship, ship.level().getGameTime(), here);
				helper.assertValueEqual(feet(player), here, "attaché de son côté");
			} finally {
				remove(helper, player);
				ship.discard();
			}
			helper.succeed();
		});
	}

	/**
	 * Détaché, le joueur reprend la physique vanilla, qui laisse traverser un bloc que sa boîte recoupe déjà : un pas qui l'enfonce de
	 * 0,0005 bloc (sous le jeu de contact) dans un mur du monde est accepté à bord ; au détachement, sa boîte est sortie du mur.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 20)
	public void detachedBoxNeverOverlapsTerrain(GameTestHelper helper) {
		ShipEntity ship = deck(helper, new BlockPos(1, 1, 1));
		for (int y = 2; y <= 3; y++) {
			for (int z = 1; z <= 5; z++) {
				helper.setBlock(new BlockPos(6, y, z), Blocks.STONE);
			}
		}
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		try {
			attach(helper, ship, player, CENTER);
			send(player, ship, new Vec3(4.5, 1.0, 2.5), new Vec3(2.0, 0.0, 0.0), ShipLocalMovePayload.ON_GROUND);
			Vec3 flush = new Vec3(4.7005, 1.0, 2.5);
			send(player, ship, flush, new Vec3(0.2005, 0.0, 0.0), ShipLocalMovePayload.ON_GROUND);
			helper.assertValueEqual(feet(player), flush, "pas dans le jeu de contact");
			detachAt(player, ship.level().getGameTime(), flush);
			helper.assertTrue(!ShipAttachable.isAttached(player), "détachement refusé");
			helper.assertTrue(helper.getLevel().noBlockCollision(player, player.getBoundingBox()), "boîte dans le mur après le détachement : "
				+ player.getBoundingBox());
		} finally {
			remove(helper, player);
			ship.discard();
		}
		helper.succeed();
	}

	/**
	 * Même règle contre le vaisseau porteur, que la physique des vaisseaux au repos traverse comme vanilla : un pas qui enfonce la
	 * boîte de 0,0005 bloc (sous le jeu de contact) dans une paroi du pont est accepté à bord ; au détachement, elle en est sortie.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 20)
	public void detachedBoxNeverOverlapsTheCarrier(GameTestHelper helper) {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, BlockPos.ZERO, new BlockPos(4, 0, 4), TopologyTests.armor());
		TopologyTests.box(storage, new BlockPos(4, 1, 0), new BlockPos(4, 2, 4), TopologyTests.armor());
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(1, 1, 1));
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		try {
			attach(helper, ship, player, CENTER);
			send(player, ship, new Vec3(3.4, 1.0, 2.5), new Vec3(0.9, 0.0, 0.0), ShipLocalMovePayload.ON_GROUND);
			Vec3 flush = new Vec3(3.7005, 1.0, 2.5);
			send(player, ship, flush, new Vec3(0.3005, 0.0, 0.0), ShipLocalMovePayload.ON_GROUND);
			helper.assertValueEqual(feet(player), flush, "pas dans le jeu de contact");
			detachAt(player, ship.level().getGameTime(), flush);
			helper.assertTrue(!ShipAttachable.isAttached(player), "détachement refusé");
			AABB local = ship.getTransform().toLocalAabb(player.getBoundingBox());
			helper.assertTrue(ShipLocalCollider.isFree(ship.getStorage(), local), "boîte dans la paroi du pont après le détachement : " + local);
		} finally {
			remove(helper, player);
			ship.discard();
		}
		helper.succeed();
	}

	/**
	 * Autre vaisseau en L (trois blocs) tourné de 30° au-dessus d'un pont : le joueur, pas encore attaché, revendique une place à
	 * 0,25 bloc, vers le coin saillant du L qui n'est pas un extrême de sa boîte englobante (le vaisseau passe le tri grossier).
	 * La vraie boîte du joueur reste à 0,1 bloc du coin ; sa boîte locale englobante, plus large de 0,11 bloc sous 30°, recouperait
	 * le bloc. Balayée avec la vraie boîte, dans le repère tourné, la revendication est acceptée.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 20)
	public void rotatedShipCornerIsJudgedWithTheRealBox(GameTestHelper helper) {
		ShipEntity ship = deck(helper, new BlockPos(1, 1, 1));
		ShipBlockStorage lStorage = new ShipBlockStorage();
		TopologyTests.box(lStorage, BlockPos.ZERO, new BlockPos(1, 0, 0), TopologyTests.armor());
		lStorage.setBlockState(new BlockPos(0, 0, 1), TopologyTests.armor());
		ShipEntity other = TopologyTests.spawn(helper, lStorage, new BlockPos(2, 3, 2));
		other.setPose(new Vector3d(other.getTransform().position()), new Quaterniond().rotateY(Math.toRadians(30.0)));
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		ServerShipAttachments.Session session = ServerShipAttachments.session(player);
		try {
			// Coin saillant (1, 2) du bloc (0, 1) : place à (0,33 ; 0,33) au-delà, dans son repère.
			Vec3 corner = other.getTransform().toWorld(new Vec3(1.33, 0.5, 2.33));
			double deckTop = helper.absoluteVec(new Vec3(0.0, 2.0, 0.0)).y;
			Vec3 place = new Vec3(corner.x, deckTop, corner.z);
			Vec3 start = place.add(0.0, 0.0, 0.25);
			player.snapTo(start.x, start.y, start.z, 0.0F, 0.0F);
			Vec3 feet = ship.getTransform().toLocal(place);
			int rejected = session.rejectedClaims;
			claimAt(player, ship, ship.level().getGameTime(), feet);
			helper.assertValueEqual(session.rejectedClaims, rejected, "revendications refusées");
			helper.assertTrue(ShipAttachable.isAttached(player), "revendication refusée près du coin du vaisseau tourné");
		} finally {
			remove(helper, player);
			ship.discard();
			other.discard();
		}
		helper.succeed();
	}

	/**
	 * Coût du balayage du joueur porté (un appel par joueur attaché et par tick quand son vaisseau bouge) : balayages de 4 blocs le
	 * long d'un mur du monde, dans la boîte englobante d'un autre vaisseau (plancher et paroi à 0,2 bloc) ; moyenne journalisée,
	 * bornée très au-dessus de la mesure.
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, maxTicks = 40)
	public void carrySweepCost(GameTestHelper helper) {
		for (int x = 0; x <= 10; x++) {
			for (int y = 2; y <= 3; y++) {
				helper.setBlock(new BlockPos(x, y, 12), Blocks.STONE);
			}
		}
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, BlockPos.ZERO, new BlockPos(8, 0, 4), TopologyTests.armor());
		TopologyTests.box(storage, new BlockPos(0, 1, 0), new BlockPos(8, 3, 0), TopologyTests.armor());
		ShipEntity other = TopologyTests.spawn(helper, storage, new BlockPos(0, 1, 7));
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		try {
			// Pieds en y = 2 (sur le plancher de l'autre vaisseau, sans le recouper), z de 8,2 à 8,8 (paroi en z < 8), x de 1,7 à 6,3.
			Vec3 from = helper.absoluteVec(new Vec3(2.0, 2.0, 8.5));
			Vec3 to = from.add(4.0, 0.0, 0.0);
			long tick = helper.getLevel().getGameTime();
			double result = 0.0;
			for (int i = 0; i < 2_000; i++) {
				result = CarrySweep.firstContact(player, null, from, to, tick);
			}
			int runs = 10_000;
			long start = System.nanoTime();
			for (int i = 0; i < runs; i++) {
				result = Math.min(result, CarrySweep.firstContact(player, null, from, to, tick));
			}
			double micros = (System.nanoTime() - start) / 1.0e3 / runs;
			SpaceCraft.LOGGER.info("[CarrySweep] balayage de 4 blocs le long d'un mur, dans la boîte d'un autre vaisseau : {} µs",
				String.format(Locale.ROOT, "%.2f", micros));
			helper.assertTrue(result > 1.0, "le balayage touche quelque chose : " + result);
			helper.assertTrue(micros < 250.0, String.format(Locale.ROOT, "coût moyen d'un balayage : %.1f µs", micros));
		} finally {
			remove(helper, player);
			other.discard();
		}
		helper.succeed();
	}

	// --- 1.H2, quatrième passage : toute la distance, restauration, chemin local, seau de balayage -----------------

	/**
	 * Mur d'une base dressé en travers de la trajectoire d'un vaisseau, une fois qu'il est passé : pierre au x monde {@code x}
	 * (arrondi au bloc), deux blocs de haut depuis les pieds de {@code around}, sept de large autour. Renvoie les blocs posés (le
	 * premier donne la face ouest du mur, {@code getX()}).
	 */
	private static List<BlockPos> baseWall(GameTestHelper helper, double x, Vec3 around) {
		List<BlockPos> wall = new ArrayList<>();
		int bx = Mth.floor(x);
		int by = Mth.floor(around.y + 1.0e-6);
		int bz = Mth.floor(around.z);
		for (int y = by; y <= by + 1; y++) {
			for (int z = bz - 3; z <= bz + 3; z++) {
				BlockPos pos = new BlockPos(bx, y, z);
				helper.assertTrue(helper.getLevel().isLoaded(pos), "mur hors des chunks chargés en " + pos);
				helper.getLevel().setBlockAndUpdate(pos, Blocks.STONE.defaultBlockState());
				wall.add(pos);
			}
		}
		return wall;
	}

	private static void clear(GameTestHelper helper, List<BlockPos> blocks) {
		for (BlockPos pos : blocks) {
			helper.getLevel().setBlockAndUpdate(pos, Blocks.AIR.defaultBlockState());
		}
	}

	/**
	 * Au-delà de 32 blocs, plus de jugement de la seule arrivée (B1) : vaisseau à 50 m/s (2,5 blocs par tick), client qui tient son
	 * {@code poseTick} bas. Pas vers F annoncé à t − 18 (relevé à t − 16), puis détachement nul à t − 13 : le point visé,
	 * T_{t−13}(F), est à 33,5 blocs, derrière le mur d'une base dressé en travers de la trajectoire. Balayé sur toute la distance, le
	 * joueur s'arrête contre le mur, du côté du vaisseau.
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 60)
	public void rewoundDetachBeyond32BlocksIsSwept(GameTestHelper helper) {
		ShipEntity ship = deck(helper, new BlockPos(1, 30, 5));
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		attach(helper, ship, player, CENTER);
		ship.setVelocity(new Vector3d(50.0, 0.0, 0.0));
		helper.runAfterDelay(20, () -> {
			List<BlockPos> wall = List.of();
			try {
				long t = ship.level().getGameTime();
				Vec3 f = new Vec3(1.5, 1.0, 2.5);
				Vec3 arrival = AttachFrames.worldPosition(ship.poseHistory().at(t - 13), f, player.getEyeHeight());
				wall = baseWall(helper, arrival.x + 2.0, arrival);
				sendAt(player, ship, t - 18, f, new Vec3(1.0, 0.0, 0.0), ShipLocalMovePayload.ON_GROUND);
				assertFeet(helper, player, f, "pas vers F");
				double distance = player.position().distanceTo(arrival);
				helper.assertTrue(distance > 32.0, "point visé à " + distance + " blocs seulement");
				detachAt(player, t - 13, f);
				helper.assertTrue(!ShipAttachable.isAttached(player), "détachement refusé");
				double face = wall.getFirst().getX() + 1.0;
				helper.assertTrue(player.getBoundingBox().minX >= face - 1.0e-6, String.format(Locale.ROOT,
					"joueur dans la base : x min %.3f, mur jusqu'à %.1f, point visé %.3f", player.getBoundingBox().minX, face, arrival.x));
			} finally {
				clear(helper, wall);
				remove(helper, player);
				ship.discard();
			}
			helper.succeed();
		});
	}

	/**
	 * Variante (B1) : pas vers F à la pose courante, 15 ticks sans rien envoyer, puis détachement annoncé au plancher − 3 (relevé au
	 * retard maximal, 16 ticks) : le point visé est 40 blocs derrière, au-delà du mur d'une base. Arrêté contre le mur.
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 60)
	public void heldPoseTickDetachAfterAWaitIsSwept(GameTestHelper helper) {
		ShipEntity ship = deck(helper, new BlockPos(1, 30, 5));
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		attach(helper, ship, player, CENTER);
		ship.setVelocity(new Vector3d(50.0, 0.0, 0.0));
		Vec3 f = new Vec3(3.5, 1.0, 2.5);
		long[] stepTick = {0L};
		helper.runAfterDelay(3, () -> {
			stepTick[0] = ship.level().getGameTime();
			send(player, ship, f, new Vec3(1.0, 0.0, 0.0), ShipLocalMovePayload.ON_GROUND);
			assertFeet(helper, player, f, "pas vers F à la pose courante");
		});
		helper.runAfterDelay(18, () -> {
			List<BlockPos> wall = List.of();
			try {
				long t = ship.level().getGameTime();
				helper.assertValueEqual(t - stepTick[0], 15L, "ticks d'attente");
				Vec3 arrival = AttachFrames.worldPosition(ship.poseHistory().at(t - 16), f, player.getEyeHeight());
				wall = baseWall(helper, arrival.x + 2.0, arrival);
				double distance = player.position().distanceTo(arrival);
				helper.assertTrue(distance > 32.0, "point visé à " + distance + " blocs seulement");
				detachAt(player, stepTick[0] - AttachSettings.poseTickRewind, f);
				helper.assertTrue(!ShipAttachable.isAttached(player), "détachement refusé");
				double face = wall.getFirst().getX() + 1.0;
				helper.assertTrue(player.getBoundingBox().minX >= face - 1.0e-6, String.format(Locale.ROOT,
					"joueur dans la base : x min %.3f, mur jusqu'à %.1f, point visé %.3f", player.getBoundingBox().minX, face, arrival.x));
			} finally {
				clear(helper, wall);
				remove(helper, player);
				ship.discard();
			}
			helper.succeed();
		});
	}

	/**
	 * Revendication à plus de 32 blocs (B1) : vaisseau à 50 m/s, revendication annoncée 16 ticks en arrière (40 blocs derrière sa
	 * pose courante). Sans obstacle, acceptée (un premier joueur) ; un mur de base dressé entre les deux : refusée, le chemin du monde
	 * le traverse.
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 60)
	public void rewoundClaimBeyond32BlocksIsSwept(GameTestHelper helper) {
		ShipEntity ship = deck(helper, new BlockPos(1, 30, 5));
		ServerPlayer honest = ShipAttachGameTests.survivalPlayer(helper);
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		ServerShipAttachments.Session session = ServerShipAttachments.session(player);
		ship.setVelocity(new Vector3d(50.0, 0.0, 0.0));
		helper.runAfterDelay(20, () -> {
			List<BlockPos> wall = List.of();
			try {
				long t = ship.level().getGameTime();
				Vec3 seen = AttachFrames.worldPosition(ship.poseHistory().at(t - 16), CENTER, player.getEyeHeight());
				Vec3 current = AttachFrames.worldPosition(ship.getTransform(), CENTER, player.getEyeHeight());
				helper.assertTrue(seen.distanceTo(current) > 32.0, "revendication à " + seen.distanceTo(current) + " blocs seulement");
				honest.snapTo(seen.x, seen.y, seen.z, 0.0F, 0.0F);
				claimAt(honest, ship, t - 16, CENTER);
				helper.assertTrue(ShipAttachable.isAttached(honest), "revendication sans obstacle refusée");
				wall = baseWall(helper, (seen.x + current.x) / 2.0, seen);
				player.snapTo(seen.x, seen.y, seen.z, 0.0F, 0.0F);
				int rejected = session.rejectedClaims;
				claimAt(player, ship, t - 16, CENTER);
				helper.assertTrue(!ShipAttachable.isAttached(player), "attaché de l'autre côté du mur en " + player.position());
				helper.assertValueEqual(session.rejectedClaims, rejected + 1, "revendications refusées");
			} finally {
				clear(helper, wall);
				remove(helper, honest, player);
				ship.discard();
			}
			helper.succeed();
		});
	}

	/**
	 * Restauration à travers un plancher (B2) : vaisseau garé sous le plancher d'une base (pierre du monde entre son pont et la place
	 * sauvegardée, 4 blocs au-dessus du pont, dans ses limites grâce à un pilier). La place est libre, mais pas joignable depuis le
	 * pont : ni téléportation ni attache, le joueur reste où il était ; de même juste après une téléportation signalée du vaisseau
	 * (passage de dimension, {@code /tp}) : le chemin reste balayé, pas seulement l'arrivée. Le plancher retiré, la même place est
	 * rendue.
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, maxTicks = 40)
	public void restoreThroughAFloorIsRefused(GameTestHelper helper) {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, BlockPos.ZERO, new BlockPos(4, 0, 4), TopologyTests.armor());
		TopologyTests.box(storage, new BlockPos(4, 1, 4), new BlockPos(4, 6, 4), TopologyTests.armor());
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(1, 1, 1));
		List<BlockPos> floor = new ArrayList<>();
		for (int x = 1; x <= 4; x++) {
			for (int z = 1; z <= 4; z++) {
				helper.setBlock(new BlockPos(x, 4, z), Blocks.STONE);
				floor.add(helper.absolutePos(new BlockPos(x, 4, z)));
			}
		}
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		ServerShipAttachments.Session session = ServerShipAttachments.session(player);
		Vec3 home = player.position();
		Vec3 place = new Vec3(2.5, 5.0, 2.5);
		int unsafe = session.unsafeRestores;
		player.setAttached(ModAttachments.SHIP_ANCHOR, new ShipAnchor(ship.getUUID(), place, 0.0F, 0.0F));
		ServerShipAttachments.beginRestore(player, 40);
		helper.runAfterDelay(2, () -> {
			boolean done = false;
			try {
				helper.assertTrue(!ShipAttachable.isAttached(player), "restauré au-dessus du plancher de la base");
				helper.assertTrue(!ServerShipAttachments.isRestorePending(player), "restauration toujours en attente");
				helper.assertValueEqual(session.unsafeRestores, unsafe + 1, "restaurations refusées");
				helper.assertValueEqual(player.position(), home, "joueur déplacé");
				ship.markTeleported();
				helper.assertValueEqual(CarrySweep.restorable(player, ship, place, false), CarrySweep.Restore.UNSAFE,
					"vaisseau téléporté ce tick-ci : place derrière le plancher");
				clear(helper, floor);
				player.setAttached(ModAttachments.SHIP_ANCHOR, new ShipAnchor(ship.getUUID(), place, 0.0F, 0.0F));
				ServerShipAttachments.beginRestore(player, 40);
				done = true;
			} finally {
				if (!done) {
					remove(helper, player);
					ship.discard();
				}
			}
		});
		helper.runAfterDelay(4, () -> {
			try {
				assertFeet(helper, player, place, "plancher retiré : place rendue");
			} finally {
				remove(helper, player);
				ship.discard();
			}
			helper.succeed();
		});
	}

	/**
	 * Restauration hors de l'emprise du vaisseau (B2) : place sauvegardée dans la marge du serveur, 2 blocs au-delà du bord du pont
	 * (le chemin depuis le pont serait libre) : refusée, le joueur reste où il était. 3 blocs au-dessus du pont, dans son emprise
	 * (saut au-dessus du pont le plus haut, cinquième passage) : rendue, la colonne balayée depuis le pont est libre. Au centre du
	 * pont : rendue.
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, maxTicks = 40)
	public void restoreOutOfTheShipFootprintIsRefused(GameTestHelper helper) {
		ShipEntity ship = deck(helper, new BlockPos(1, 1, 1));
		ServerPlayer beside = ShipAttachGameTests.survivalPlayer(helper);
		ServerPlayer above = ShipAttachGameTests.survivalPlayer(helper);
		ServerPlayer aboard = ShipAttachGameTests.survivalPlayer(helper);
		Vec3 besideHome = beside.position();
		Vec3 aboveFeet = new Vec3(2.5, 4.0, 2.5);
		beside.setAttached(ModAttachments.SHIP_ANCHOR, new ShipAnchor(ship.getUUID(), new Vec3(2.5, 1.0, 7.0), 0.0F, 0.0F));
		above.setAttached(ModAttachments.SHIP_ANCHOR, new ShipAnchor(ship.getUUID(), aboveFeet, 0.0F, 0.0F));
		aboard.setAttached(ModAttachments.SHIP_ANCHOR, new ShipAnchor(ship.getUUID(), CENTER, 0.0F, 0.0F));
		for (ServerPlayer player : List.of(beside, above, aboard)) {
			ServerShipAttachments.beginRestore(player, 40);
		}
		helper.runAfterDelay(2, () -> {
			try {
				helper.assertTrue(!ShipAttachable.isAttached(beside), "restauré au-delà du bord du pont");
				helper.assertValueEqual(ServerShipAttachments.session(beside).unsafeRestores, 1, "refus, au-delà du bord");
				helper.assertValueEqual(beside.position(), besideHome, "joueur du bord déplacé");
				assertFeet(helper, above, aboveFeet, "place au-dessus du pont, dans son emprise, rendue");
				assertFeet(helper, aboard, CENTER, "place au centre du pont rendue");
			} finally {
				remove(helper, beside, above, aboard);
				ship.discard();
			}
			helper.succeed();
		});
	}

	/**
	 * Restauration à bord d'un vaisseau au-delà de la hauteur de construction (B2), comme dans une tranche d'espace : aucun bloc du
	 * monde n'y existe, la zone n'attend pas de chunk (vanilla la tient pour jamais chargée) : place rendue au tick suivant.
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, maxTicks = 40)
	public void restoreAboveTheBuildHeightIsAccepted(GameTestHelper helper) {
		ShipEntity ship = deck(helper, new BlockPos(1, 1, 1));
		Vector3dc position = ship.getTransform().position();
		ship.setPose(new Vector3d(position.x(), helper.getLevel().getMaxY() + 40.0, position.z()), new Quaterniond());
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		player.setAttached(ModAttachments.SHIP_ANCHOR, new ShipAnchor(ship.getUUID(), CENTER, 0.0F, 0.0F));
		ServerShipAttachments.beginRestore(player, 40);
		helper.runAfterDelay(2, () -> {
			try {
				assertFeet(helper, player, CENTER, "place rendue au-dessus de la hauteur de construction");
				helper.assertValueEqual(ServerShipAttachments.session(player).unsafeRestores, 0, "restaurations refusées");
			} finally {
				remove(helper, player);
				ship.discard();
			}
			helper.succeed();
		});
	}

	/**
	 * Téléportation vanilla d'un vaisseau équipé ({@code /tp} d'un opérateur : {@code Entity#teleportTo}) au-delà du plafond de
	 * balayage : signalée par {@code ShipEntity#setPos}, seule l'arrivée du joueur attaché est jugée ; il suit le vaisseau, à la même
	 * place (sans le signal : chemin trop long, détaché {@code OBSTRUCTED} au départ).
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, maxTicks = 40)
	public void vanillaTeleportKeepsTheCrewAboard(GameTestHelper helper) {
		ShipEntity ship = deck(helper, new BlockPos(1, 1, 1));
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		attach(helper, ship, player, CENTER);
		double rise = CarrySweep.MAX_SWEEP + 40.0;
		ship.teleportTo(ship.getX(), ship.getY() + rise, ship.getZ());
		helper.runAfterDelay(2, () -> {
			try {
				assertFeet(helper, player, CENTER, "équipage gardé après la téléportation");
				Vec3 expected = AttachFrames.worldPosition(ship.getTransform(), CENTER, player.getEyeHeight());
				helper.assertTrue(player.position().distanceTo(expected) < 1.0e-3, String.format(Locale.ROOT,
					"joueur à %.3f blocs de sa place après la téléportation", player.position().distanceTo(expected)));
			} finally {
				remove(helper, player);
				ship.discard();
			}
			helper.succeed();
		});
	}

	/**
	 * Ré-attache du transit orbital (B2, I2 du cinquième passage) : pont qui passe dans le Nether avec cinq joueurs attachés. Au
	 * centre du pont, et en plein saut au-dessus du pont, colonne libre : rendus à leur place. En plein saut, une pierre du Nether
	 * entre le pont et sa place : reposé sur le pont sous lui (point sûr). Sur le pont, la tête dans une pierre du Nether, et en
	 * jetpack à côté du pont (hors de son emprise) : reposés en haut de la colonne libre la plus proche. Aucun ne reste dans
	 * l'Overworld (chute mortelle depuis l'altitude du passage), aucun ne recoupe la pierre.
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, maxTicks = 400)
	public void transitSetsUnreachablePlayersDownOnTheShip(GameTestHelper helper) {
		ServerLevel nether = OrbitGameTests.nether(helper);
		ShipEntity ship = deck(helper, new BlockPos(1, 1, 1));
		Vec3 destination = new Vec3(ship.getX(), 200.0, ship.getZ());
		OrbitGameTests.forceNether(nether, destination, true);
		Map<String, Vec3> starts = new LinkedHashMap<>();
		starts.put("centre", CENTER);
		starts.put("saut", new Vec3(1.5, 2.2, 1.5));
		starts.put("plafond", new Vec3(3.5, 4.6, 1.5));
		starts.put("tête", new Vec3(3.5, 1.0, 3.5));
		starts.put("jetpack", new Vec3(2.5, 1.0, 6.0));
		Map<String, ServerPlayer> players = new LinkedHashMap<>();
		List<BlockPos> stones = new ArrayList<>();
		ShipEntity[] moved = {null};
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(OrbitGameTests.netherReady(nether, destination), "chunks du Nether pas encore générés"))
			.thenExecute(() -> {
				for (Map.Entry<String, Vec3> start : starts.entrySet()) {
					ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
					players.put(start.getKey(), player);
					helper.assertTrue(ServerShipAttachments.serverAttach(player, ship, start.getValue(), 0.0F, 0.0F), start.getKey() + " attaché");
				}
				// Même orientation et même centre de masse à l'arrivée : un point local se déduit du déplacement du vaisseau.
				Vec3 shift = destination.subtract(ship.position());
				for (Vec3 local : List.of(new Vec3(3.5, 3.6, 1.5), new Vec3(3.5, 2.0, 3.5))) {
					Vec3 world = ship.getTransform().toWorld(local).add(shift);
					BlockPos stone = BlockPos.containing(world);
					nether.setBlockAndUpdate(stone, Blocks.STONE.defaultBlockState());
					stones.add(stone);
				}
				moved[0] = ShipTransfer.transfer(ship, nether, destination, null);
				helper.assertTrue(moved[0] != null, "transfert refusé");
				Map<String, Vec3> expected = Map.of("centre", CENTER, "saut", starts.get("saut"), "plafond", new Vec3(3.5, 1.0, 1.5),
					"tête", CENTER, "jetpack", new Vec3(2.5, 1.0, 5.0 - players.get("jetpack").getBbWidth() / 2.0));
				for (Map.Entry<String, ServerPlayer> entry : players.entrySet()) {
					ServerPlayer arrived = nether.getServer().getPlayerList().getPlayer(entry.getValue().getUUID());
					helper.assertTrue(arrived != null && arrived.level() == nether, entry.getKey() + " resté dans l'Overworld");
					ShipAttachment attachment = ShipAttachable.of(arrived);
					helper.assertTrue(attachment != null && attachment.shipId == moved[0].getId(), entry.getKey() + " pas ré-attaché");
					helper.assertTrue(attachment.feet.distanceTo(expected.get(entry.getKey())) < 1.0e-6, String.format(Locale.ROOT,
						"%s ré-attaché en %s, attendu %s", entry.getKey(), attachment.feet, expected.get(entry.getKey())));
					for (BlockPos stone : stones) {
						helper.assertTrue(!arrived.getBoundingBox().deflate(1.0e-3).intersects(new AABB(stone)), entry.getKey() + " dans la pierre");
					}
				}
				helper.assertValueEqual(ServerShipAttachments.session(players.get("plafond")).unsafeRestores, 1, "place du plafond refusée");
			})
			.thenExecute(() -> {
				for (BlockPos stone : stones) {
					nether.setBlockAndUpdate(stone, Blocks.AIR.defaultBlockState());
				}
				for (ServerPlayer player : players.values()) {
					ServerPlayer arrived = nether.getServer().getPlayerList().getPlayer(player.getUUID());
					if (arrived != null) {
						nether.getServer().getPlayerList().remove(arrived);
					}
				}
				moved[0].discard();
				OrbitGameTests.forceNether(nether, destination, false);
			})
			.thenSucceed();
	}

	/**
	 * Station au repos (I1) : barreaux de fer du vaisseau en travers de son pont ; le joueur, pas encore attaché, se tient d'un côté
	 * et revendique une place de l'autre, à 1,2 bloc (continuité respectée, place libre, aucun bloc du monde, et aucune marque de
	 * détachement) : refusée, son chemin local traverse les barreaux. Au tick suivant, de son côté : acceptée.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 20)
	public void stationAtRestCannotBeEnteredThroughItsBars(GameTestHelper helper) {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, BlockPos.ZERO, new BlockPos(4, 0, 4), TopologyTests.armor());
		BlockState bars = Blocks.IRON_BARS.defaultBlockState().setValue(IronBarsBlock.NORTH, true).setValue(IronBarsBlock.SOUTH, true);
		TopologyTests.box(storage, new BlockPos(2, 1, 0), new BlockPos(2, 2, 4), bars);
		ShipEntity station = TopologyTests.spawn(helper, storage, new BlockPos(1, 1, 1));
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		ServerShipAttachments.Session session = ServerShipAttachments.session(player);
		Vec3 here = new Vec3(1.9, 1.0, 2.5);
		Vec3 world = AttachFrames.worldPosition(station.getTransform(), here, player.getEyeHeight());
		player.snapTo(world.x, world.y, world.z, 0.0F, 0.0F);
		int rejected = session.rejectedClaims;
		claimAt(player, station, station.level().getGameTime(), new Vec3(3.1, 1.0, 2.5));
		helper.assertTrue(!ShipAttachable.isAttached(player), "attaché de l'autre côté des barreaux de la station en " + feet(player));
		helper.assertValueEqual(session.rejectedClaims, rejected + 1, "revendications refusées");
		helper.runAfterDelay(1, () -> {
			try {
				// Téléportation du refus confirmée, comme le client (BL-3).
				HullGuardGameTests.acceptTeleport(player);
				claimAt(player, station, station.level().getGameTime(), here);
				assertFeet(helper, player, here, "attaché de son côté");
			} finally {
				remove(helper, player);
				station.discard();
			}
			helper.succeed();
		});
	}

	/** Ce qu'il y a autour du pont penché ({@link #tiltedShip}). */
	private enum Around {
		/** Pont plein, rien d'autre. */
		NOTHING,
		/** Un plafond d'un bloc au-dessus du centre du pont, à un bloc. */
		LOW_CEILING,
		/** Pont mince (trappes de fer fermées) au-dessus d'une cabine, son plancher 2,8 blocs plus bas. */
		CABIN_BELOW,
		/** Cloison de 3 blocs de haut en travers du pont, en x = 2. */
		WALL
	}

	/** Pont 5 × 5 (dessus en y = 1), vaisseau ancré tourné de {@code degrees} autour de Z : sur le flanc, le haut du monde est vers +x. */
	private static ShipEntity tiltedShip(GameTestHelper helper, double degrees, Around around) {
		ShipBlockStorage storage = new ShipBlockStorage();
		BlockState armor = TopologyTests.armor();
		BlockState deck = around == Around.CABIN_BELOW ? Blocks.IRON_TRAPDOOR.defaultBlockState().setValue(TrapDoorBlock.HALF, Half.TOP) : armor;
		TopologyTests.box(storage, BlockPos.ZERO, new BlockPos(4, 0, 4), deck);
		switch (around) {
			case LOW_CEILING -> storage.setBlockState(2, 2, 2, armor);
			case CABIN_BELOW -> TopologyTests.box(storage, new BlockPos(0, -3, 0), new BlockPos(4, -3, 4), armor);
			case WALL -> TopologyTests.box(storage, new BlockPos(2, 1, 0), new BlockPos(2, 3, 4), armor);
			default -> {
			}
		}
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(1, 5, 1));
		ship.setAnchored(true);
		ship.setPose(ship.getTransform().position(), new Quaterniond().rotationZ(Math.toRadians(degrees)));
		return ship;
	}

	/** Nouveau joueur dans la posture {@code posture}, droit dans le monde, le corps contre le pont du vaisseau penché ; l'œil en x, z locaux. */
	private static ServerPlayer against(GameTestHelper helper, ShipEntity ship, Pose posture, double x, double z) {
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		player.setPose(posture);
		ShipTransform pose = ship.getTransform();
		double eyeHeight = player.getEyeHeight();
		// Hauteur locale de l'œil au-dessus du point le plus bas du corps, à cette inclinaison.
		AABB body = pose.toLocalAabb(AttachFrames.localBox(player, new Vec3(0.0, -eyeHeight, 0.0)));
		Vec3 eye = pose.toWorld(new Vec3(x, 1.0 + pose.toLocal(Vec3.ZERO).y - body.minY, z));
		player.snapTo(eye.x, eye.y - eyeHeight, eye.z, 0.0F, 0.0F);
		return player;
	}

	/** Revendication que seul son chemin peut faire refuser : place libre, portée, l'œil à moins de {@link AttachSettings#attachContinuity}. */
	private static void assertOnlyThePathDecides(GameTestHelper helper, ShipEntity ship, ServerPlayer player, Vec3 claimed, String label) {
		AABB box = AttachFrames.localBox(player, claimed);
		double distance = claimed.add(0.0, player.getEyeHeight(), 0.0).distanceTo(ship.getTransform().toLocal(player.getEyePosition()));
		helper.assertTrue(distance < AttachSettings.attachContinuity && ShipLocalCollider.isFree(ship.getStorage(), box)
			&& ShipLocalCollider.supportDistance(ship.getStorage(), box, 3.0) < 3.0, label + " : refusée pour une autre raison (distance " + distance + ")");
	}

	private static final double[] STEEP = {61.0, 90.0, 180.0};
	private static final Pose[] POSTURES = {Pose.STANDING, Pose.CROUCHING, Pose.SWIMMING};

	/**
	 * Joueur collé, droit dans le monde, au pont d'un vaisseau penché de plus de 60°, sur le flanc ou retourné (tombé là par le champ de
	 * gravité du vaisseau), debout, accroupi ou en nage : il revendique sa place debout sur ce pont, l'œil jusqu'à 1,44 bloc de là.
	 * Acceptée. Sa boîte de départ ancrée à l'œil traverse le pont : jugée seule, elle y serait coincée.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 20)
	public void claimAgainstATiltedDeckIsAccepted(GameTestHelper helper) {
		for (double degrees : STEEP) {
			for (Pose posture : POSTURES) {
				ShipEntity ship = tiltedShip(helper, degrees, Around.NOTHING);
				ServerPlayer player = against(helper, ship, posture, 2.5, 2.5);
				String label = "pont penché de " + degrees + "°, " + posture;
				try {
					helper.assertFalse(HullPath.overlaps(ship.getStorage(), ship.getTransform(), player.getBoundingBox(), AttachSettings.contactSlack),
						label + " : le corps recoupe le pont");
					claimAt(player, ship, ship.level().getGameTime(), CENTER);
					assertFeet(helper, player, CENTER, label);
					helper.assertValueEqual(ServerShipAttachments.session(player).rejectedClaims, 0, label + " : revendications refusées");
				} finally {
					remove(helper, player);
					ship.discard();
				}
			}
		}
		helper.succeed();
	}

	/**
	 * Du même endroit, rien ne se traverse, dans aucune posture : ni un pont mince (place dans la cabine d'en dessous), ni un plafond bas
	 * sous lequel il est couché (place à côté, là où l'on tient debout). Seul le chemin les fait refuser.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 20)
	public void claimThroughATiltedDeckIsRefused(GameTestHelper helper) {
		for (double degrees : STEEP) {
			for (Pose posture : POSTURES) {
				assertClaimRefused(helper, degrees, posture, Around.CABIN_BELOW, 2.5, Double.NaN);
			}
		}
		assertClaimRefused(helper, 90.0, Pose.STANDING, Around.LOW_CEILING, 2.9, 3.3);
		helper.succeed();
	}

	/**
	 * Joueur en travers d'une cloison (bloc posé sur lui, vaisseau replacé), l'œil seul du côté de la cabine : il ne s'y redresse pas, son
	 * corps n'a pas passé la cloison. Refusée comme avant, alors que la boîte redressée sous son œil serait libre.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 20)
	public void claimAcrossAWallIsRefused(GameTestHelper helper) {
		for (double degrees : new double[] {75.0, 90.0, 100.0}) {
			assertClaimRefused(helper, degrees, Pose.STANDING, Around.WALL, 3.35, 3.35);
		}
		helper.succeed();
	}

	/**
	 * Revendication refusée depuis {@code eyeX}, au milieu en z : en ({@code claimedX}, 2,5) sur le pont, ou, si {@code claimedX} n'est pas
	 * un nombre, juste sous le pont mince.
	 */
	private static void assertClaimRefused(GameTestHelper helper, double degrees, Pose posture, Around around, double eyeX, double claimedX) {
		ShipEntity ship = tiltedShip(helper, degrees, around);
		ServerPlayer player = against(helper, ship, posture, eyeX, 2.5);
		String label = around + ", penché de " + degrees + "°, " + posture;
		try {
			Vec3 claimed = Double.isNaN(claimedX) ? new Vec3(eyeX, 0.8125 - player.getBbHeight(), 2.5) : new Vec3(claimedX, 1.0, 2.5);
			assertOnlyThePathDecides(helper, ship, player, claimed, label);
			helper.assertValueEqual(HullPath.overlaps(ship.getStorage(), ship.getTransform(), player.getBoundingBox(), AttachSettings.contactSlack),
				around == Around.WALL, label + " : corps en travers de la coque");
			claimAt(player, ship, ship.level().getGameTime(), claimed);
			helper.assertTrue(!ShipAttachable.isAttached(player), label + " : attaché en " + feet(player));
			helper.assertValueEqual(ServerShipAttachments.session(player).rejectedClaims, 1, label + " : revendications refusées");
		} finally {
			remove(helper, player);
			ship.discard();
		}
	}

	/**
	 * Revendication honnête depuis le sol (détour du chemin local) : station de dalles posée sur un sol de pierre, son pont 0,5 bloc
	 * plus haut. Le joueur, au pied du bord (position serveur d'avant la montée de marche), revendique sa place sur la dalle : la
	 * ligne droite couperait le coin de la dalle, la montée puis l'avancée ne touchent rien. Acceptée.
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, maxTicks = 20)
	public void claimAfterAStepUpOntoAStationIsAccepted(GameTestHelper helper) {
		for (int x = 0; x <= 8; x++) {
			for (int z = 0; z <= 6; z++) {
				helper.setBlock(new BlockPos(x, 1, z), Blocks.STONE);
			}
		}
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, BlockPos.ZERO, new BlockPos(4, 0, 4), Blocks.STONE_SLAB.defaultBlockState());
		ShipEntity station = TopologyTests.spawn(helper, storage, new BlockPos(4, 2, 1));
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		try {
			Vec3 below = new Vec3(-0.35, 0.0, 2.5);
			Vec3 world = AttachFrames.worldPosition(station.getTransform(), below, player.getEyeHeight());
			player.snapTo(world.x, world.y, world.z, 0.0F, 0.0F);
			helper.assertTrue(helper.getLevel().noBlockCollision(player, player.getBoundingBox().deflate(1.0e-3)), "joueur dans le sol");
			Vec3 onSlab = new Vec3(0.25, 0.5, 2.5);
			claimAt(player, station, station.level().getGameTime(), onSlab);
			assertFeet(helper, player, onSlab, "revendication après la montée de marche refusée");
		} finally {
			remove(helper, player);
			station.discard();
		}
		helper.succeed();
	}

	/**
	 * Montée de marche à bord (détour du balayage du joueur porté) : pont au repos, dalle de pierre du monde contre son bord, 0,5 bloc
	 * plus haut. Le joueur attaché monte sur la dalle en un pas (accepté : rejoué comme vanilla) ; le placement suivant, en ligne
	 * droite, couperait le coin de la dalle, la montée puis l'avancée ne touchent rien : il reste attaché, sans contact.
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, maxTicks = 20)
	public void stepUpOntoTerrainKeepsThePlayerAttached(GameTestHelper helper) {
		ShipEntity ship = deck(helper, new BlockPos(1, 1, 1));
		for (int z = 1; z <= 5; z++) {
			helper.setBlock(new BlockPos(6, 2, z), Blocks.STONE_SLAB);
		}
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		ServerShipAttachments.Session session = ServerShipAttachments.session(player);
		attach(helper, ship, player, new Vec3(4.0, 1.0, 2.5));
		send(player, ship, new Vec3(4.65, 1.0, 2.5), new Vec3(0.65, 0.0, 0.0), ShipLocalMovePayload.ON_GROUND);
		assertFeet(helper, player, new Vec3(4.65, 1.0, 2.5), "au bord du pont");
		int obstructions = session.obstructions;
		helper.runAfterDelay(1, () -> {
			Vec3 up = new Vec3(4.95, 1.5, 2.5);
			send(player, ship, up, new Vec3(0.3, 0.5, 0.0), ShipLocalMovePayload.ON_GROUND);
			assertFeet(helper, player, up, "montée de marche refusée");
		});
		helper.runAfterDelay(3, () -> {
			try {
				helper.assertTrue(ShipAttachable.isAttached(player), "détaché après la montée de marche : " + lastReason(player));
				helper.assertValueEqual(session.obstructions, obstructions, "contacts");
			} finally {
				remove(helper, player);
				ship.discard();
			}
			helper.succeed();
		});
	}

	/**
	 * Faux positif honnête (I3) : porte-vaisseaux à 20 m/s, chasseur amarré sur son pont (même vitesse) ; le joueur atterrit devant
	 * lui, revendication annoncée 16 ticks en arrière. Le chasseur est pris dans son mouvement depuis cette pose, pas à sa pose
	 * courante : le chemin du monde ne le traverse pas. Acceptée, et le joueur reste porté sans contact.
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 60)
	public void claimInFrontOfADockedFighterIsAccepted(GameTestHelper helper) {
		// Couloir à 64 blocs : les vaisseaux à 50 m/s des tests voisins (couloir à 30) ne rattrapent pas ceux-ci, à 20 m/s.
		ShipEntity carrier = deck(helper, new BlockPos(1, SLOW_LANE, 5));
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, BlockPos.ZERO, new BlockPos(0, 1, 0), TopologyTests.armor());
		ShipEntity fighter = TopologyTests.spawn(helper, storage, new BlockPos(2, SLOW_LANE + 1, 7));
		fighter.setPose(new Vector3d(fighter.getTransform().position()).add(0.0, 0.1, 0.0), fighter.getTransform().rotation());
		carrier.setVelocity(new Vector3d(20.0, 0.0, 0.0));
		fighter.setVelocity(new Vector3d(20.0, 0.0, 0.0));
		double offset = fighter.getX() - carrier.getX();
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		ServerShipAttachments.Session session = ServerShipAttachments.session(player);
		// Pieds devant le chasseur (à 1,2 bloc de sa face avant, dans le sens de la marche).
		Vec3 front = new Vec3(3.5, 1.0, 2.5);
		int[] obstructions = {0};
		helper.runAfterDelay(20, () -> {
			long t = carrier.level().getGameTime();
			helper.assertTrue(Math.abs(fighter.getX() - carrier.getX() - offset) < 1.0e-3, "chasseur décalé sur le pont");
			Vec3 seen = AttachFrames.worldPosition(carrier.poseHistory().at(t - 16), front, player.getEyeHeight());
			player.snapTo(seen.x, seen.y, seen.z, 0.0F, 0.0F);
			obstructions[0] = session.obstructions;
			int rejected = session.rejectedClaims;
			claimAt(player, carrier, t - 16, front);
			helper.assertValueEqual(session.rejectedClaims, rejected, "revendication devant le chasseur refusée");
			assertFeet(helper, player, front, "pieds devant le chasseur");
		});
		helper.runAfterDelay(25, () -> {
			try {
				helper.assertTrue(ShipAttachable.isAttached(player), "détaché devant le chasseur : " + lastReason(player));
				helper.assertValueEqual(session.obstructions, obstructions[0], "contacts");
			} finally {
				remove(helper, player);
				carrier.discard();
				fighter.discard();
			}
			helper.succeed();
		});
	}

	/**
	 * Rotation rapide d'un autre vaisseau (sous-pas) : un bloc qui a tourné d'un quart de tour autour du point du repère où se tient
	 * la boîte du joueur, à 0,05 bloc de sa face, entre le tick précédent et celui-ci. Aux deux poses, la boîte ne le touche pas
	 * (elle est carrée vue d'en haut) ; à mi-chemin, tournée de 45°, elle le recoupe. Une seule boîte balayée, orientée à
	 * l'arrivée, ne le voit pas ; des sous-pas de 0,1 radian, si.
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, maxTicks = 20)
	public void turningShipIsSweptInSubSteps(GameTestHelper helper) {
		ShipBlockStorage storage = new ShipBlockStorage();
		storage.setBlockState(BlockPos.ZERO, TopologyTests.armor());
		ShipEntity other = TopologyTests.spawn(helper, storage, new BlockPos(6, 3, 6));
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		try {
			long now = helper.getLevel().getGameTime();
			ShipTransform current = other.getTransform();
			Vec3 local = new Vec3(-0.35, 0.5, 0.5);
			Vec3 center = current.toWorld(local);
			Quaterniond turned = new Quaterniond().rotateY(Math.PI / 2.0).mul(current.rotation());
			Vector3d lever = turned.transform(new Vector3d(local.x, local.y, local.z).sub(current.centerOfMass()));
			ShipTransform before = new ShipTransform(new Vector3d(center.x, center.y, center.z).sub(lever), turned, current.centerOfMass());
			helper.assertTrue(before.toWorld(local).distanceTo(center) < 1.0e-9, "pose de départ mal construite");
			other.poseHistory().clear();
			other.poseHistory().record(now - 1, before, new Vector3d(), new Vector3d());
			other.poseHistory().record(now, current, new Vector3d(), new Vector3d());
			Vec3 feet = center.subtract(0.0, player.getBbHeight() / 2.0, 0.0);
			Vec3 to = feet.add(0.0, 1.0e-3, 0.0);
			helper.assertTrue(CarrySweep.firstContact(player, null, feet, to, now) > 1.0, "contact sans rotation");
			double contact = CarrySweep.firstContact(player, null, feet, to, now - 1);
			helper.assertTrue(contact <= 1.0, "bloc tourné traversé à mi-chemin : " + contact);
		} finally {
			remove(helper, player);
			other.discard();
		}
		helper.succeed();
	}

	/**
	 * Vaisseau sans historique (scindé ou chargé depuis) : barreaux d'un autre vaisseau 0,2 bloc derrière le joueur, qui file avec lui
	 * à 20 m/s ; son historique est vide. Pris immobile, le joueur porté d'un bloc semblerait traverser les barreaux ; remonté avec sa
	 * vitesse, il ne bouge pas par rapport à lui : aucun contact. Immobile pour de bon, la même course le touche.
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, maxTicks = 20)
	public void shipWithoutHistoryIsNotTakenAsImmobile(GameTestHelper helper) {
		ShipBlockStorage storage = new ShipBlockStorage();
		BlockState bars = Blocks.IRON_BARS.defaultBlockState().setValue(IronBarsBlock.NORTH, true).setValue(IronBarsBlock.SOUTH, true);
		TopologyTests.box(storage, BlockPos.ZERO, new BlockPos(0, 1, 0), bars);
		ShipEntity other = TopologyTests.spawn(helper, storage, new BlockPos(6, 3, 6));
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		try {
			long now = helper.getLevel().getGameTime();
			// Barreaux en x de 0,4375 à 0,5625 du bloc : boîte du joueur 0,2 bloc devant eux à l'arrivée, 0,075 derrière au départ.
			Vec3 to = other.getTransform().toWorld(new Vec3(1.0625, 0.0, 0.5));
			Vec3 from = to.subtract(1.0, 0.0, 0.0);
			other.setVelocity(new Vector3d(20.0, 0.0, 0.0));
			other.poseHistory().clear();
			helper.assertTrue(CarrySweep.firstContact(player, null, from, to, now - 1) > 1.0, "vaisseau sans historique pris immobile");
			other.setVelocity(new Vector3d());
			helper.assertTrue(CarrySweep.firstContact(player, null, from, to, now - 1) <= 1.0, "barreaux immobiles traversés");
		} finally {
			remove(helper, player);
			other.discard();
		}
		helper.succeed();
	}

	/**
	 * Revendication reportée traitée après le placement du tick (place à jour) : ponts A et B à 20 m/s, B derrière A, un bloc d'écart ;
	 * paroi arrière de A juste derrière le joueur. Attaché à A, il revendique B de l'autre côté de la paroi dans le même tick (reportée,
	 * annoncée au tick suivant). Partie de la place du tick précédent, sa boîte recouperait la paroi (ignorée) ; de la place à jour,
	 * le chemin du monde la traverse : refusée.
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 40)
	public void deferredTransferStartsFromTheUpdatedPlace(GameTestHelper helper) {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, BlockPos.ZERO, new BlockPos(4, 0, 4), TopologyTests.armor());
		TopologyTests.box(storage, new BlockPos(0, 1, 0), new BlockPos(0, 2, 4), TopologyTests.armor());
		ShipEntity a = TopologyTests.spawn(helper, storage, new BlockPos(8, SLOW_LANE, 5));
		ShipEntity b = deck(helper, new BlockPos(2, SLOW_LANE, 5));
		a.setVelocity(new Vector3d(20.0, 0.0, 0.0));
		b.setVelocity(new Vector3d(20.0, 0.0, 0.0));
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		ServerShipAttachments.Session session = ServerShipAttachments.session(player);
		Vec3 onA = new Vec3(1.35, 1.0, 2.5);
		Vec3 onB = new Vec3(4.7, 1.0, 2.5);
		int[] rejected = {0};
		helper.runAfterDelay(5, () -> {
			long t = a.level().getGameTime();
			Vec3 world = AttachFrames.worldPosition(a.getTransform(), onA, player.getEyeHeight());
			player.snapTo(world.x, world.y, world.z, 0.0F, 0.0F);
			claimAt(player, a, t, onA);
			helper.assertTrue(ServerShipAttachments.shipOf(player) == a, "attache à A refusée");
			rejected[0] = session.rejectedClaims;
			int deferred = session.deferredClaims;
			claimAt(player, b, t + 1, onB);
			helper.assertValueEqual(session.deferredClaims, deferred + 1, "revendications reportées");
		});
		helper.runAfterDelay(6, () -> {
			try {
				helper.assertTrue(ServerShipAttachments.shipOf(player) != b, "passé sur B à travers la paroi de A");
				helper.assertValueEqual(session.rejectedClaims, rejected[0] + 1, "revendications refusées");
			} finally {
				remove(helper, player);
				a.discard();
				b.discard();
			}
			helper.succeed();
		});
	}

	/**
	 * Coût d'un balayage en diagonale de 32 blocs (huit tronçons et plus), au-dessus d'un sol du monde et dans la boîte englobante
	 * d'un autre vaisseau, sans rien toucher : moyenne journalisée, bornée très au-dessus de la mesure.
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 40)
	public void diagonalSweepCost(GameTestHelper helper) {
		for (int x = 0; x <= 4; x++) {
			for (int z = 0; z <= 4; z++) {
				helper.setBlock(new BlockPos(x, 7, z), Blocks.STONE);
			}
		}
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, BlockPos.ZERO, new BlockPos(8, 0, 0), TopologyTests.armor());
		TopologyTests.box(storage, new BlockPos(0, 0, 8), new BlockPos(8, 0, 8), TopologyTests.armor());
		ShipEntity other = TopologyTests.spawn(helper, storage, new BlockPos(4, 20, 3));
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		try {
			Vec3 from = helper.absoluteVec(new Vec3(1.5, 8.0, 1.5));
			Vec3 to = from.add(new Vec3(1.0, 2.0, 1.0).normalize().scale(32.0));
			long tick = helper.getLevel().getGameTime();
			double result = 0.0;
			for (int i = 0; i < 500; i++) {
				result = CarrySweep.firstContact(player, null, from, to, tick);
			}
			int runs = 2_000;
			long start = System.nanoTime();
			for (int i = 0; i < runs; i++) {
				result = Math.min(result, CarrySweep.firstContact(player, null, from, to, tick));
			}
			double micros = (System.nanoTime() - start) / 1.0e3 / runs;
			SpaceCraft.LOGGER.info("[CarrySweep] balayage en diagonale de 32 blocs, sol et autre vaisseau sur le chemin : {} µs",
				String.format(Locale.ROOT, "%.2f", micros));
			helper.assertTrue(result > 1.0, "le balayage touche quelque chose : " + result);
			helper.assertTrue(micros < 2_000.0, String.format(Locale.ROOT, "coût moyen d'un balayage de 32 blocs : %.1f µs", micros));
		} finally {
			remove(helper, player);
			other.discard();
		}
		helper.succeed();
	}

	/**
	 * Alternance revendication / détachement à la pose la plus ancienne permise (I2) : vaisseau à 50 m/s, client qui annonce 16 ticks
	 * de retard, une transition par tick (40 blocs de balayage chacune) ; détaché, il se tient toujours à la place qu'il revendique
	 * (client généreux : il n'est jamais distancé). Après la rafale du seau, la longueur balayée par tick reste sous le débit du seau
	 * plus les balayages d'un tick (repli à la pose courante) ; les refus et replis ont eu lieu. Coût journalisé.
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 100)
	public void claimDetachAlternationCostIsBounded(GameTestHelper helper) {
		ShipEntity ship = deck(helper, new BlockPos(1, 30, 5));
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		ServerShipAttachments.Session session = ServerShipAttachments.session(player);
		attach(helper, ship, player, CENTER);
		ship.setVelocity(new Vector3d(50.0, 0.0, 0.0));
		int first = 18;
		int ticks = 60;
		int tail = 30;
		double[] blocks = new double[ticks];
		long[] nanos = {0L};
		int[] tick = {0};
		int refusals = session.sweepRefusals;
		helper.onEachTick(() -> {
			int i = tick[0]++ - first;
			if (i < 0 || i >= ticks) {
				return;
			}
			long now = ship.level().getGameTime();
			boolean attached = ShipAttachable.isAttached(player);
			if (!attached) {
				// Le client se tient à la place qu'il revendique, 16 ticks en arrière (élan du vaisseau gardé, ou retour en arrière).
				Vec3 back = AttachFrames.worldPosition(ship.poseHistory().at(now - 16), CENTER, player.getEyeHeight());
				player.snapTo(back.x, back.y, back.z, 0.0F, 0.0F);
			}
			double before = CarrySweep.sweptBlocks();
			long start = System.nanoTime();
			if (attached) {
				detachAt(player, now - 16, CENTER);
			} else {
				claimAt(player, ship, now - 16, CENTER);
			}
			nanos[0] += System.nanoTime() - start;
			blocks[i] = CarrySweep.sweptBlocks() - before;
		});
		helper.runAfterDelay(first + ticks + 2, () -> {
			try {
				double total = 0.0;
				double tailTotal = 0.0;
				for (int i = 0; i < ticks; i++) {
					total += blocks[i];
					if (i >= ticks - tail) {
						tailTotal += blocks[i];
					}
				}
				double perTick = tailTotal / tail;
				SpaceCraft.LOGGER.info("[CarrySweep] alternance revendication/détachement à 50 m/s, 16 ticks de retard : {} blocs en {} ticks"
					+ " ({} par tick sur les {} derniers), {} µs par tick, {} replis", String.format(Locale.ROOT, "%.1f", total), ticks,
					String.format(Locale.ROOT, "%.1f", perTick), tail, String.format(Locale.ROOT, "%.1f", nanos[0] / 1.0e3 / ticks),
					session.sweepRefusals - refusals);
				helper.assertTrue(session.sweepRefusals > refusals, "seau de balayage jamais vide");
				// Débit du seau, plus le repli à la pose courante et la remontée à bord : un tick de vaisseau chacun (2,5 blocs).
				double bound = AttachSettings.sweepBudgetPerTick + 2.0 * 50.0 / 20.0 + 1.0;
				helper.assertTrue(perTick <= bound, String.format(Locale.ROOT, "%.1f blocs balayés par tick (borne %.1f)", perTick, bound));
				helper.assertTrue(total <= AttachSettings.sweepBudgetCapacity + ticks * bound, String.format(Locale.ROOT,
					"%.1f blocs balayés en %d ticks", total, ticks));
			} finally {
				remove(helper, player);
				ship.discard();
			}
			helper.succeed();
		});
	}

	// --- 1.B1 : entrées de pilotage non numérotées ----------------------------------------------

	/**
	 * 500 entrées non numérotées « touche de verrouillage » dans un tick : une seule demande d'amarrage en attente ; au tick
	 * suivant, deux bascules des amortisseurs n'en font qu'une.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 20)
	public void unnumberedPilotFloodIsBounded(GameTestHelper helper) {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, BlockPos.ZERO, new BlockPos(4, 0, 4), TopologyTests.armor());
		BlockPos seat = new BlockPos(2, 1, 2);
		Cockpits.put(storage, seat, Direction.NORTH);
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(1, 1, 1));
		ServerPlayer pilot = ConstructionTests.player(helper, GameType.CREATIVE, new BlockPos(3, 4, 3), name("flood-pilot"));
		helper.assertTrue(ship.trySeat(pilot, seat) == InteractionResult.SUCCESS, "le pilote doit s'asseoir");
		DockingService docking = DockingService.get(helper.getLevel());
		int before = docking.pendingRequests();
		for (int i = 0; i < 500; i++) {
			ShipServerHandlers.onPilotInput(pilot, new PilotInputPayload(ship.getId(), PilotInput.ZERO, PilotInputPayload.FLAG_TOGGLE_LOCK));
		}
		int queued = docking.pendingRequests() - before;
		helper.assertValueEqual(queued, 1, "demandes de verrouillage en attente");
		helper.runAfterDelay(1, () -> {
			try {
				boolean dampeners = ship.control().dampeners();
				ShipServerHandlers.onPilotInput(pilot, new PilotInputPayload(ship.getId(), PilotInput.ZERO, PilotInputPayload.FLAG_TOGGLE_DAMPENERS));
				ShipServerHandlers.onPilotInput(pilot, new PilotInputPayload(ship.getId(), PilotInput.ZERO, PilotInputPayload.FLAG_TOGGLE_DAMPENERS));
				helper.assertValueEqual(ship.control().dampeners(), !dampeners, "amortisseurs après deux bascules dans le même tick");
			} finally {
				pilot.stopRiding();
				remove(helper, pilot);
				ship.discard();
			}
			helper.succeed();
		});
	}

	/**
	 * Touche de verrouillage non numérotée et numérotée dans le même tick (deux chemins, chacun limité à un front par tick) : une
	 * seule demande traitée, un seul « rien à verrouiller ».
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 20)
	public void numberedAndUnnumberedLockKeysMakeOneRequest(GameTestHelper helper) {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, BlockPos.ZERO, new BlockPos(4, 0, 4), TopologyTests.armor());
		BlockPos seat = new BlockPos(2, 1, 2);
		Cockpits.put(storage, seat, Direction.NORTH);
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(1, 1, 1));
		PacketProbe probe = PacketProbe.spawn(helper, GameType.CREATIVE, new BlockPos(3, 4, 3), name("lock-pilot"));
		ServerPlayer pilot = probe.player;
		helper.assertTrue(ship.trySeat(pilot, seat) == InteractionResult.SUCCESS, "le pilote doit s'asseoir");
		probe.reset();
		ShipServerHandlers.onPilotInput(pilot, new PilotInputPayload(ship.getId(), PilotInput.ZERO, PilotInputPayload.FLAG_TOGGLE_LOCK));
		ShipServerHandlers.onPilotInput(pilot, new PilotInputPayload(ship.getId(), PilotInput.ZERO, PilotInputPayload.FLAG_TOGGLE_LOCK, 1));
		helper.runAfterDelay(3, () -> {
			try {
				helper.assertValueEqual(probe.overlayMessages("message.spacecraft.dock.nothing").size(), 1, "messages « rien à verrouiller »");
			} finally {
				pilot.stopRiding();
				probe.remove(helper);
				ship.discard();
			}
			helper.succeed();
		});
	}

	// --- 1.B2 : terminal sans oracle -------------------------------------------------------------

	/**
	 * Terminal visé hors de portée : grille du monde, case vide, bloc de vaisseau, air d'un vaisseau, vaisseau inconnu ; tous
	 * refusés avec le même message (« aucune grille à portée »), jamais « trop loin ». À portée, la même grille s'ouvre.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 20)
	public void terminalFailuresLookAlike(GameTestHelper helper) {
		BlockPos lightPos = new BlockPos(2, 1, 2);
		helper.setBlock(lightPos, ModBlocks.INTERIOR_LIGHT);
		helper.setBlock(lightPos.east(), ModBlocks.BATTERY);
		ShipBlockStorage storage = new ShipBlockStorage();
		storage.setBlockState(BlockPos.ZERO, TopologyTests.armor());
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(5, 2, 5));
		PacketProbe probe = PacketProbe.spawn(helper, GameType.SURVIVAL, new BlockPos(2, 1, 4), name("oracle"));
		ServerPlayer player = probe.player;
		try {
			BlockPos light = helper.absolutePos(lightPos);
			RateLimits.forget(player);
			helper.assertTrue(TerminalService.open(player, new ToolTarget.World(light, Direction.UP, Vec3.atCenterOf(light))), "terminal à portée");
			player.closeContainer();
			Vec3 far = helper.absoluteVec(new Vec3(2.5, 40.0, 4.5));
			player.snapTo(far.x, far.y, far.z, 0.0F, 90.0F);
			probe.reset();
			BlockPos empty = helper.absolutePos(new BlockPos(5, 1, 1));
			ToolTarget[] targets = {
				new ToolTarget.World(light, Direction.UP, Vec3.atCenterOf(light)),
				new ToolTarget.World(empty, Direction.UP, Vec3.atCenterOf(empty)),
				new ToolTarget.Ship(ship.getId(), 0.0, BlockPos.ZERO, Direction.UP, new Vec3(0.5, 1.0, 0.5)),
				new ToolTarget.Ship(ship.getId(), 0.0, new BlockPos(0, 5, 0), Direction.UP, new Vec3(0.5, 6.0, 0.5)),
				new ToolTarget.Ship(-424_242, 0.0, BlockPos.ZERO, Direction.UP, new Vec3(0.5, 1.0, 0.5))
			};
			for (ToolTarget target : targets) {
				RateLimits.forget(player);
				helper.assertTrue(!TerminalService.open(player, target), "terminal ouvert hors de portée : " + target);
			}
			helper.assertValueEqual(probe.overlayMessages(TerminalService.UNAVAILABLE).size(), targets.length, "messages « aucune grille à portée »");
			helper.assertValueEqual(probe.overlayMessages("message.spacecraft.terminal.too_far").size(), 0, "messages « trop loin »");
		} finally {
			probe.remove(helper);
			ship.discard();
		}
		helper.succeed();
	}

	// --- 6.B6 : anticheat de vol vanilla près des vaisseaux --------------------------------------

	/**
	 * Vaisseau en L (barre de 13 blocs, pilier de 13 blocs) : un joueur non attaché dans le vide de sa boîte englobante, loin de
	 * ses blocs, est « sans bloc autour » pour l'anticheat vanilla ; contre le pilier, non. Au plus quatre recherches par tick et
	 * par connexion. Coque en mouvement (6 m/s) : le joueur à 1,5 bloc derrière le pilier, où son client le voit encore, n'est pas
	 * « en l'air ».
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 20)
	public void boundingBoxVoidIsNotSupport(GameTestHelper helper) {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, BlockPos.ZERO, new BlockPos(12, 0, 0), TopologyTests.armor());
		TopologyTests.box(storage, BlockPos.ZERO, new BlockPos(0, 12, 0), TopologyTests.armor());
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(1, 20, 1));
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		ServerGamePacketListenerImplAccessor vanilla = (ServerGamePacketListenerImplAccessor) player.connection;
		helper.assertTrue(!ShipAttachable.isAttached(player), "joueur attaché");
		standAt(player, ship, new Vec3(8.5, 8.0, 0.5));
		helper.assertTrue(ship.getWorldBounds().intersects(player.getBoundingBox()), "joueur hors de la boîte englobante du vaisseau");
		helper.assertTrue(vanilla.spacecraft$noBlocksAround(player), "le vide de la boîte englobante compte comme des blocs");
		standAt(player, ship, new Vec3(1.3, 6.0, 0.5));
		helper.assertTrue(!vanilla.spacecraft$noBlocksAround(player), "contre le pilier : pas de bloc autour");
		standAt(player, ship, new Vec3(-1.8, 6.0, 0.5));
		helper.assertTrue(vanilla.spacecraft$noBlocksAround(player), "vaisseau immobile, 1,5 bloc derrière le pilier : bloc autour");
		// Quatrième recherche du tick : la dernière permise. Au-delà, les vaisseaux ne comptent plus (paquets en rafale) ; la même
		// boîte reprend son résultat.
		standAt(player, ship, new Vec3(1.3, 5.0, 0.5));
		helper.assertTrue(!vanilla.spacecraft$noBlocksAround(player), "quatrième recherche, contre le pilier");
		standAt(player, ship, new Vec3(1.3, 4.0, 0.5));
		helper.assertTrue(vanilla.spacecraft$noBlocksAround(player), "cinquième recherche du tick faite malgré la limite");
		standAt(player, ship, new Vec3(1.3, 5.0, 0.5));
		helper.assertTrue(!vanilla.spacecraft$noBlocksAround(player), "même boîte que la quatrième : résultat repris");
		// Au tick suivant (une même boîte reprend le résultat du tick) : la coque est lancée.
		ship.setVelocity(new Vector3d(6.0, 0.0, 0.0));
		helper.runAfterDelay(1, () -> {
			try {
				standAt(player, ship, new Vec3(-1.8, 6.0, 0.5));
				helper.assertTrue(!vanilla.spacecraft$noBlocksAround(player), "coque en mouvement : le pilier vu par le client ne compte pas");
			} finally {
				remove(helper, player);
				ship.discard();
			}
			helper.succeed();
		});
	}

	private static void standAt(ServerPlayer player, ShipEntity ship, Vec3 localFeet) {
		Vec3 world = ship.getTransform().toWorld(localFeet);
		player.snapTo(world.x, world.y, world.z, 0.0F, 0.0F);
	}

	// --- 1.H2, cinquième passage : phase large, compteur de téléportations, transfert sans balayage -----------------

	/** Phase de fin de tick de niveau entre la physique des vaisseaux et la phase par défaut (placement des joueurs attachés). */
	private static final Identifier BEFORE_PLACEMENT = Identifier.fromNamespaceAndPath("spacecraft-test", "before_placement");
	private static @Nullable ServerLevel beforePlacementLevel;
	private static @Nullable Runnable beforePlacement;
	private static boolean beforePlacementRegistered;

	/**
	 * Exécute {@code action} au prochain tick du niveau {@code level}, après la physique des vaisseaux et avant le placement des joueurs
	 * attachés : comme une téléportation faite par le serveur pendant le tick (transition, dégagement d'un vaisseau posé).
	 */
	private static void beforeNextPlacement(ServerLevel level, Runnable action) {
		if (!beforePlacementRegistered) {
			beforePlacementRegistered = true;
			ServerTickEvents.END_LEVEL_TICK.addPhaseOrdering(ShipPhysicsWorld.PHYSICS_PHASE, BEFORE_PLACEMENT);
			ServerTickEvents.END_LEVEL_TICK.addPhaseOrdering(BEFORE_PLACEMENT, Event.DEFAULT_PHASE);
			ServerTickEvents.END_LEVEL_TICK.register(BEFORE_PLACEMENT, ticking -> {
				Runnable pending = beforePlacement;
				if (pending != null && ticking == beforePlacementLevel) {
					beforePlacement = null;
					beforePlacementLevel = null;
					pending.run();
				}
			});
		}
		beforePlacementLevel = level;
		beforePlacement = action;
	}

	/**
	 * Phase large des balayages dans l'index spatial (I1) : trente vaisseaux d'un bloc garés dans la zone du test. Un balayage au
	 * milieu d'eux les examine tous ; le même à 50 000 blocs de là n'en examine aucun (au plus les très grands vaisseaux du niveau,
	 * rendus à part) : le coût d'un balayage ne dépend pas des vaisseaux lointains. Coûts journalisés.
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, maxTicks = 40)
	public void sweepExaminesOnlyNearbyShips(GameTestHelper helper) {
		List<ShipEntity> ships = new ArrayList<>();
		for (int x = 1; x <= 9; x += 2) {
			for (int z = 1; z <= 11; z += 2) {
				ShipBlockStorage storage = new ShipBlockStorage();
				storage.setBlockState(BlockPos.ZERO, TopologyTests.armor());
				ships.add(TopologyTests.spawn(helper, storage, new BlockPos(x, 2, z)));
			}
		}
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		helper.runAfterDelay(2, () -> {
			try {
				ShipManager manager = ShipManager.get(helper.getLevel());
				long tick = helper.getLevel().getGameTime();
				// Pieds en y = 4 : un bloc au-dessus des vaisseaux, rien n'est touché ; poses d'il y a un tick (portée de 15 blocs).
				Vec3 near = helper.absoluteVec(new Vec3(1.5, 4.0, 1.5));
				Vec3 far = near.add(50_000.0, 0.0, 50_000.0);
				Vec3 path = new Vec3(8.0, 0.0, 10.0);
				long before = CarrySweep.examinedShips();
				double nearResult = CarrySweep.firstContact(player, null, near, near.add(path), tick - 1);
				long nearExamined = CarrySweep.examinedShips() - before;
				before = CarrySweep.examinedShips();
				double farResult = CarrySweep.firstContact(player, null, far, far.add(path), tick - 1);
				long farExamined = CarrySweep.examinedShips() - before;
				helper.assertTrue(nearResult > 1.0 && farResult > 1.0, "le balayage touche quelque chose : " + nearResult + ", " + farResult);
				helper.assertTrue(nearExamined >= ships.size(), "vaisseaux proches examinés : " + nearExamined);
				helper.assertTrue(farExamined <= manager.largeCount(), String.format(Locale.ROOT,
					"vaisseaux examinés loin de tout : %d (%d très grands, %d chargés)", farExamined, manager.largeCount(), manager.ships().size()));
				// Au retard maximal (portée de 244 blocs), la requête reste dans l'index (M4).
				before = CarrySweep.examinedShips();
				CarrySweep.firstContact(player, null, far, far.add(path), tick - CarrySweep.MAX_SHIP_LAG);
				long laggedExamined = CarrySweep.examinedShips() - before;
				helper.assertTrue(laggedExamined <= manager.largeCount(), String.format(Locale.ROOT,
					"vaisseaux examinés loin de tout au retard maximal : %d (%d très grands, %d chargés)", laggedExamined, manager.largeCount(),
					manager.ships().size()));
				int runs = 2_000;
				long start = System.nanoTime();
				for (int i = 0; i < runs; i++) {
					CarrySweep.firstContact(player, null, near, near.add(path), tick - 1);
				}
				double nearMicros = (System.nanoTime() - start) / 1.0e3 / runs;
				start = System.nanoTime();
				for (int i = 0; i < runs; i++) {
					CarrySweep.firstContact(player, null, far, far.add(path), tick - 1);
				}
				double farMicros = (System.nanoTime() - start) / 1.0e3 / runs;
				start = System.nanoTime();
				for (int i = 0; i < runs; i++) {
					CarrySweep.firstContact(player, null, far, far.add(path), tick - CarrySweep.MAX_SHIP_LAG);
				}
				double laggedMicros = (System.nanoTime() - start) / 1.0e3 / runs;
				SpaceCraft.LOGGER.info("[CarrySweep] phase large : {} vaisseaux examinés au milieu de {} ({} µs), {} loin de tout ({} µs ; {} µs au retard "
					+ "maximal) ; {} chargés", nearExamined, ships.size(), String.format(Locale.ROOT, "%.2f", nearMicros), farExamined,
					String.format(Locale.ROOT, "%.2f", farMicros), String.format(Locale.ROOT, "%.2f", laggedMicros), manager.ships().size());
			} finally {
				remove(helper, player);
				for (ShipEntity ship : ships) {
					ship.discard();
				}
			}
			helper.succeed();
		});
	}

	/**
	 * Téléportation signalée pendant le tick, avant le placement des joueurs (comme une transition ou un dégagement) : seule l'arrivée
	 * est jugée à ce placement-là ; au tick suivant, le vaisseau lancé à 80 m/s passe sous un mur d'un bloc, à hauteur de tête : ce
	 * trajet ordinaire est balayé (compteur relevé au placement, pas le tick de la téléportation) et le mur arrête le joueur.
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 20)
	public void tickAfterATeleportIsSwept(GameTestHelper helper) {
		ShipEntity ship = deck(helper, new BlockPos(0, 2, 5));
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		Vec3 feet = new Vec3(0.5, 1.0, 2.5);
		attach(helper, ship, player, feet);
		double origin = helper.absoluteVec(Vec3.ZERO).x;
		int[] wall = {Integer.MIN_VALUE};
		int[] teleports = {-1};
		helper.runAfterDelay(1, () -> beforeNextPlacement(helper.getLevel(), () -> {
			// Un bloc plus haut (pont en y = 3, boîte du joueur de 4 à 5,8), puis lancé vers l'est.
			ship.teleportTo(ship.getX(), ship.getY() + 1.0, ship.getZ());
			ship.setVelocity(new Vector3d(80.0, 0.0, 0.0));
			teleports[0] = ship.teleportCount();
			double maxX = AttachFrames.worldPosition(ship.getTransform(), feet, player.getEyeHeight()).x + player.getBbWidth() / 2.0;
			// Mur en y = 5 et 6, de 0,7 à 1,7 bloc devant la boîte placée à l'arrivée.
			wall[0] = Mth.ceil(maxX - origin + 0.1);
			for (int y = 5; y <= 6; y++) {
				for (int z = 4; z <= 11; z++) {
					helper.setBlock(new BlockPos(wall[0], y, z), Blocks.STONE);
				}
			}
		}));
		helper.runAfterDelay(5, () -> {
			try {
				helper.assertTrue(teleports[0] > 0, "téléportation jamais faite");
				helper.assertValueEqual(ship.teleportCount(), teleports[0], "autres téléportations");
				double maxX = player.getBoundingBox().maxX - origin;
				helper.assertTrue(maxX <= wall[0] + 1.0e-6, String.format(Locale.ROOT, "joueur passé à travers le mur en x = %d : x max %.3f", wall[0], maxX));
				helper.assertTrue(!ShipAttachable.isAttached(player), "toujours attaché");
				helper.assertValueEqual(lastReason(player), ServerShipAttachments.Reason.OBSTRUCTED, "raison du détachement");
			} finally {
				remove(helper, player);
				ship.discard();
			}
			helper.succeed();
		});
	}

	/**
	 * Transfert refusé faute de balayage (vaisseau B téléporté depuis le {@code poseTick} annoncé) : rien ne dit que le joueur a quitté
	 * A ; il y reste, attaché à la place que le serveur lui connaît, sans détachement.
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, maxTicks = 20)
	public void transferRefusedWithoutSweepKeepsThePreviousShip(GameTestHelper helper) {
		ShipEntity a = deck(helper, new BlockPos(1, 1, 5));
		ShipEntity b = deck(helper, new BlockPos(6, 1, 5));
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		ServerShipAttachments.Session session = ServerShipAttachments.session(player);
		// Pieds en x monde relatif 6 : au bord est de A, au bord ouest de B.
		Vec3 onA = new Vec3(5.0, 1.0, 2.5);
		Vec3 onB = new Vec3(0.0, 1.0, 2.5);
		attach(helper, a, player, onA);
		helper.runAfterDelay(2, () -> {
			try {
				int rejected = session.rejectedClaims;
				b.markTeleported();
				claimAt(player, b, b.level().getGameTime(), onB);
				helper.assertValueEqual(session.rejectedClaims, rejected + 1, "revendications refusées");
				helper.assertTrue(ServerShipAttachments.shipOf(player) == a, "plus attaché à A : " + ServerShipAttachments.shipOf(player));
				assertFeet(helper, player, onA, "place sur A");
			} finally {
				remove(helper, player);
				a.discard();
				b.discard();
			}
			helper.succeed();
		});
	}
}
