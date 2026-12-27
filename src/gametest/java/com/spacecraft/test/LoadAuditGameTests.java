package com.spacecraft.test;

import com.spacecraft.SpaceCraft;
import com.spacecraft.blueprint.BlueprintData;
import com.spacecraft.blueprint.BlueprintSettings;
import com.spacecraft.blueprint.ProjectionSync;
import com.spacecraft.blueprint.ProjectorBlockEntity;
import com.spacecraft.blueprint.ProjectorIndex;
import com.spacecraft.combat.BulletSystem;
import com.spacecraft.combat.Shooter;
import com.spacecraft.combat.WeaponBlockEntity;
import com.spacecraft.combat.WeaponKind;
import com.spacecraft.combat.WeaponService;
import com.spacecraft.combat.WeaponSettings;
import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.content.blockentity.ship.MergeBlockEntity;
import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.grid.staticgrid.StaticGridManager;
import com.spacecraft.network.ShipContentsSync;
import com.spacecraft.network.payload.BlueprintContentsPayload;
import com.spacecraft.network.payload.ShipContentsPayload;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.ModEntities;
import com.spacecraft.registry.ModItems;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.ShipRaycast;
import com.spacecraft.ship.ShipSaves;
import com.spacecraft.ship.ShipSettings;
import com.spacecraft.ship.assembly.ShipSplitter;
import com.spacecraft.ship.attach.AttachedShips;
import com.spacecraft.ship.attach.ServerShipAttachments;
import com.spacecraft.ship.attach.ShipAttachable;
import com.spacecraft.ship.attach.ShipAttachment;
import com.spacecraft.ship.dock.DockingService;
import com.spacecraft.ship.math.AxisRotation;
import com.spacecraft.ship.dock.ShipCluster;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.space.earth.EarthClearance;
import it.unimi.dsi.fastutil.longs.LongSet;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.fabricmc.fabric.api.networking.v1.EntityTrackingEvents;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.FullChunkStatus;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.storage.TagValueInput;
import net.minecraft.world.level.storage.TagValueOutput;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.joml.Vector3d;
import org.jspecify.annotations.Nullable;

/**
 * Audit de sécurité du 2026-12-05, lot D (charge serveur et synchronisation) : chaque faille corrigée a son test, qui échoue sans
 * la correction. Le serveur de GameTest est dédié : multijoueur par défaut ; le lot {@code load_audit_solo} le traite en partie solo,
 * où les plafonds multijoueur ne s'appliquent pas (comportement d'avant l'audit).
 */
public class LoadAuditGameTests {
	static final String AUDIT = "spacecraft-test:load_audit";
	static final String SPLIT = "spacecraft-test:load_split";
	static final String WEAPONS = "spacecraft-test:load_weapons";
	static final String GRIDS = "spacecraft-test:load_grids";
	static final String SOLO = "spacecraft-test:load_audit_solo";
	static final String SPLIT_PAIR = "spacecraft-test:load_split_pair";
	static final String SYNC = "spacecraft-test:load_sync";
	static final String SPLIT_RETRY = "spacecraft-test:load_split_retry";
	static final String SPLIT_GUARD = "spacecraft-test:load_split_guard";
	/** Zone de 32 × 10 × 32 ({@code data/spacecraft-test/gametest/structure/empty_32x10x32.snbt}) : peigne et station entiers dedans. */
	static final String ROOMY = "spacecraft-test:empty_32x10x32";

	private static BlockState armor() {
		return ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState();
	}

	private static ShipBlockStorage cube(int side) {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, BlockPos.ZERO, new BlockPos(side - 1, side - 1, side - 1), armor());
		return storage;
	}

	// --- 5.C1 et 1.B3 : contenu complet des vaisseaux au début du suivi ------------------------------------------------------

	private static int contents(PacketProbe probe, ShipEntity ship) {
		int count = 0;
		for (ShipContentsPayload payload : probe.payloads(ShipContentsPayload.class)) {
			count += payload.entityId() == ship.getId() ? 1 : 0;
		}
		return count;
	}

	private static void flip(ShipEntity ship, ServerPlayer player) {
		EntityTrackingEvents.START_TRACKING.invoker().onStartTracking(ship, player);
		EntityTrackingEvents.STOP_TRACKING.invoker().onStopTracking(ship, player);
	}

	/**
	 * 5.C1 : un client qui oscille à la limite du suivi (200 bascules dans un tick) ne provoque qu'un encodage au plus et 1 +
	 * {@link ShipContentsSync#PAIR_BURST} envois ; le renvoi refusé part après la recharge s'il suit encore le vaisseau, et rien ne
	 * part s'il a cessé de le suivre ; une nouvelle version du contenu est encodée une fois.
	 */
	@GameTest(environment = AUDIT, maxTicks = 160)
	public void trackingFlipsEncodeOnceAndSendBounded(GameTestHelper helper) {
		ShipEntity ship = TopologyTests.spawn(helper, cube(4), new BlockPos(2, 4, 2));
		PacketProbe probe = PacketProbe.spawn(helper, GameType.SURVIVAL, new BlockPos(1, 1, 1), "audit-flips");
		ServerPlayer player = probe.player;
		int refill = (int) ShipContentsSync.PAIR_REFILL_TICKS + 2;
		int[] total = new int[1];
		long[] encodings = new long[1];
		helper.startSequence()
			.thenIdle(3)
			.thenExecute(() -> {
				long before = ShipContentsSync.encodings();
				int sentBefore = contents(probe, ship);
				for (int i = 0; i < 200; i++) {
					flip(ship, player);
				}
				EntityTrackingEvents.START_TRACKING.invoker().onStartTracking(ship, player);
				helper.assertTrue(ShipContentsSync.encodings() - before <= 1, "encodages : " + (ShipContentsSync.encodings() - before));
				int sent = contents(probe, ship);
				helper.assertTrue(sent - sentBefore <= 1 + ShipContentsSync.PAIR_BURST, "envois pendant les bascules : " + (sent - sentBefore));
				helper.assertTrue(sent >= 1, "le joueur a reçu le vaisseau");
				helper.assertValueEqual(ShipContentsSync.pendingCount(player), 1, "contenu de la dernière bascule en attente");
				total[0] = sent;
			})
			.thenIdle(refill)
			.thenExecute(() -> {
				helper.assertValueEqual(ShipContentsSync.pendingCount(player), 0, "contenu en attente envoyé après la recharge");
				helper.assertValueEqual(contents(probe, ship) - total[0], 1, "un envoi de plus");
				// Bascule refusée puis fin du suivi : plus rien à envoyer.
				EntityTrackingEvents.START_TRACKING.invoker().onStartTracking(ship, player);
				helper.assertValueEqual(ShipContentsSync.pendingCount(player), 1, "jeton épuisé : en attente");
				EntityTrackingEvents.STOP_TRACKING.invoker().onStopTracking(ship, player);
				helper.assertValueEqual(ShipContentsSync.pendingCount(player), 0, "fin du suivi : attente annulée");
				total[0] = contents(probe, ship);
			})
			.thenIdle(refill)
			.thenExecute(() -> {
				helper.assertValueEqual(contents(probe, ship), total[0], "rien d'envoyé pour un vaisseau qui n'est plus suivi");
				// Nouvelle version du contenu : encodée une fois au renvoi suivant.
				ship.setBlockState(new BlockPos(4, 0, 0), armor());
				encodings[0] = ShipContentsSync.encodings();
				EntityTrackingEvents.START_TRACKING.invoker().onStartTracking(ship, player);
				helper.assertValueEqual(contents(probe, ship) - total[0], 1, "renvoi permis après la recharge");
				helper.assertValueEqual(ShipContentsSync.encodings() - encodings[0], 1L, "nouvelle version encodée une fois");
				probe.remove(helper);
				ship.discard();
			})
			.thenSucceed();
	}

	/** Revue B1, solo : aucune limite ; chaque bascule envoie le contenu tout de suite, rien n'attend ; un seul encodage. */
	@GameTest(environment = SOLO, maxTicks = 40)
	public void trackingFlipsUnlimitedInSolo(GameTestHelper helper) {
		ShipEntity ship = TopologyTests.spawn(helper, cube(4), new BlockPos(2, 4, 2));
		PacketProbe probe = PacketProbe.spawn(helper, GameType.SURVIVAL, new BlockPos(1, 1, 1), "audit-flips-solo");
		ServerPlayer player = probe.player;
		helper.startSequence()
			.thenIdle(3)
			.thenExecute(() -> {
				long before = ShipContentsSync.encodings();
				int sentBefore = contents(probe, ship);
				for (int i = 0; i < 20; i++) {
					flip(ship, player);
				}
				helper.assertValueEqual(contents(probe, ship) - sentBefore, 20, "solo : chaque bascule envoie le contenu");
				helper.assertValueEqual(ShipContentsSync.pendingCount(player), 0, "solo : rien en attente");
				helper.assertTrue(ShipContentsSync.encodings() - before <= 1, "encodages : " + (ShipContentsSync.encodings() - before));
				probe.remove(helper);
				ship.discard();
			})
			.thenSucceed();
	}

	private static void start(ShipEntity ship, ServerPlayer player) {
		EntityTrackingEvents.START_TRACKING.invoker().onStartTracking(ship, player);
	}

	private static void stop(ShipEntity ship, ServerPlayer player) {
		EntityTrackingEvents.STOP_TRACKING.invoker().onStopTracking(ship, player);
	}

	/**
	 * Revue I2 (lot {@code load_sync} : seau d'un octet) : des renvois d'un vaisseau tiers vident le seau du joueur ; le vaisseau
	 * où il est attaché part quand même tout de suite, le tiers attend ; détaché, le sien attend aussi.
	 */
	@GameTest(environment = SYNC, maxTicks = 40)
	public void ownShipSentDespiteDrainedBucket(GameTestHelper helper) {
		ShipEntity other = TopologyTests.spawn(helper, cube(3), new BlockPos(1, 4, 1));
		ShipEntity own = TopologyTests.spawn(helper, cube(3), new BlockPos(1, 9, 1));
		PacketProbe probe = PacketProbe.spawn(helper, GameType.SURVIVAL, new BlockPos(1, 1, 1), "audit-own-ship");
		ServerPlayer player = probe.player;
		helper.startSequence()
			.thenIdle(3)
			.thenExecute(() -> {
				try {
					// Renvois du tiers : le premier vide le seau d'un octet, les suivants attendent ; le dernier suivi reste en attente.
					for (int i = 0; i < 3; i++) {
						start(other, player);
						stop(other, player);
					}
					start(other, player);
					helper.assertValueEqual(ShipContentsSync.pendingCount(player), 1, "renvoi du tiers en attente : seau vide");
					start(own, player);
					stop(own, player);
					ShipAttachable.set(player, new ShipAttachment(own.getId(), own.getUUID(), new Vec3(1.5, 3.0, 1.5), 0.0F, 0.0F));
					helper.assertTrue(ShipContentsSync.aboard(player, own), "joueur à bord de son vaisseau");
					int before = contents(probe, own);
					start(own, player);
					helper.assertValueEqual(contents(probe, own) - before, 1, "vaisseau du joueur envoyé tout de suite malgré le seau vide");
					helper.assertValueEqual(ShipContentsSync.pendingCount(player), 1, "seul le tiers attend");
					ShipAttachable.set(player, null);
					stop(own, player);
					start(own, player);
					helper.assertValueEqual(ShipContentsSync.pendingCount(player), 2, "détaché : son vaisseau attend comme les autres");
				} finally {
					ShipAttachable.set(player, null);
					probe.remove(helper);
					other.discard();
					own.discard();
				}
			})
			.thenSucceed();
	}

	/**
	 * Contre-revue du lot D, BL1 (lot {@code load_sync} : seau d'un octet) : un joueur attaché à A, amarré à B, fait osciller le suivi
	 * de B à chaque paquet, B suivi en fin de tick. À l'entrée dans le suivi, B (membre du groupe, pas le porteur) n'a pas la
	 * priorité : rien de plus que le premier envoi et le renvoi permis par le seau. Suivi en fin de tick, il est servi depuis la file avec la priorité,
	 * jamais sans le jeton du couple : au plus {@link ShipContentsSync#PAIR_BURST} renvois immédiats (plus le premier envoi), puis un
	 * par seconde ; le groupe n'est parcouru qu'une fois par tick.
	 */
	@GameTest(environment = SYNC, structure = TopologyTests.WIDE, maxTicks = 120)
	public void aboardGroupFlipsStayBounded(GameTestHelper helper) {
		DockingTests.Pair pair = DockingTests.facingPair(helper, new BlockPos(1, 11, 3), DockingTests.simpleA(), DockingTests.simpleB(),
			new Vector3d(0.2, 0.0, 0.0), 0.0);
		PacketProbe probe = PacketProbe.spawn(helper, GameType.SURVIVAL, new BlockPos(1, 1, 1), "audit-aboard-flips");
		ServerPlayer player = probe.player;
		ShipEntity a = pair.a();
		ShipEntity b = pair.b();
		Runnable attach = () -> ShipAttachable.set(player, new ShipAttachment(a.getId(), a.getUUID(), new Vec3(0.5, 1.0, 0.5), 0.0F, 0.0F));
		// Bascules d'un tick : vingt, puis B suivi en fin de tick (son contenu attend dans la file).
		Runnable flips = () -> {
			attach.run();
			for (int i = 0; i < 20; i++) {
				flip(b, player);
			}
			start(b, player);
		};
		int[] mark = new int[2];
		long[] priority = new long[1];
		helper.startSequence()
			.thenIdle(3)
			.thenExecute(() -> helper.assertValueEqual(DockingTests.docking(helper).lockForTests(a, DockingTests.CONNECTOR_A, b,
				DockingTests.CONNECTOR_B), DockingService.LockResult.LOCKED, "verrouillage"))
			.thenIdle(3)
			.thenExecute(() -> {
				helper.assertTrue(DockingTests.cluster(a) != null && DockingTests.cluster(a) == DockingTests.cluster(b), "groupe amarré");
				attach.run();
				helper.assertTrue(ShipContentsSync.aboard(player, b), "attaché à A : à bord du groupe, donc de B");
				mark[0] = contents(probe, b);
				priority[0] = ShipContentsSync.prioritySends();
				long scans = ShipContentsSync.aboardScans();
				for (int i = 0; i < 200; i++) {
					flip(b, player);
				}
				start(b, player);
				int immediate = contents(probe, b) - mark[0];
				// Premier envoi (gratuit) et renvoi permis par le seau d'un octet ; ensuite le seau est vide.
				helper.assertTrue(immediate <= 2, "200 bascules : à l'entrée du suivi, pas de priorité pour un membre du groupe (premier "
					+ "envoi et renvoi du seau au plus) : " + immediate);
				helper.assertTrue(ShipContentsSync.aboardScans() - scans <= 1, "groupe parcouru une fois dans le tick : "
					+ (ShipContentsSync.aboardScans() - scans));
			})
			.thenExecuteFor(ShipContentsSync.PAIR_BURST + 2, flips)
			.thenExecute(() -> {
				int burst = contents(probe, b) - mark[0];
				long served = ShipContentsSync.prioritySends() - priority[0];
				helper.assertTrue(served >= ShipContentsSync.PAIR_BURST - 1, "suivi en fin de tick : B servi depuis la file malgré le seau vide "
					+ "(priorité) : " + served);
				helper.assertTrue(burst >= ShipContentsSync.PAIR_BURST, "à bord : B part malgré le seau vide : " + burst);
				helper.assertTrue(burst <= 1 + ShipContentsSync.PAIR_BURST, "renvois immédiats bornés par le jeton : " + burst);
				mark[1] = contents(probe, b);
			})
			// Deux secondes de bascules à chaque tick : deux jetons regagnés, donc deux renvois (un de plus au plus, en bordure).
			.thenExecuteFor((int) (2 * ShipContentsSync.PAIR_REFILL_TICKS), flips)
			.thenExecute(() -> {
				try {
					int later = contents(probe, b) - mark[1];
					helper.assertTrue(later >= 1 && later <= 3, "ensuite, un renvoi par seconde : " + later + " en 2 s");
				} finally {
					ShipAttachable.set(player, null);
					probe.remove(helper);
					a.discard();
					b.discard();
				}
			})
			.thenSucceed();
	}

	/**
	 * Revue I2 (lot {@code load_sync} : seau d'un octet, un renvoi par recharge) : deux contenus en attente, le plus lointain mis en
	 * file le premier ; le seau rechargé envoie d'abord le plus proche du joueur.
	 */
	@GameTest(environment = SYNC, maxTicks = 200)
	public void pendingContentsServedNearestFirst(GameTestHelper helper) {
		ShipEntity near = TopologyTests.spawn(helper, cube(2), new BlockPos(1, 4, 1));
		ShipEntity far = TopologyTests.spawn(helper, cube(2), new BlockPos(1, 24, 1));
		PacketProbe probe = PacketProbe.spawn(helper, GameType.SURVIVAL, new BlockPos(1, 1, 1), "audit-nearest");
		ServerPlayer player = probe.player;
		int[] sent = new int[2];
		helper.startSequence()
			.thenIdle(3)
			.thenExecute(() -> {
				for (ShipEntity ship : List.of(far, near)) {
					start(ship, player);
					stop(ship, player);
				}
				// Le premier renvoi vide le seau ; ensuite, le lointain puis le proche attendent (dans cet ordre).
				start(far, player);
				stop(far, player);
				start(far, player);
				start(near, player);
				helper.assertValueEqual(ShipContentsSync.pendingCount(player), 2, "deux contenus en attente");
				sent[0] = contents(probe, near);
				sent[1] = contents(probe, far);
			})
			.thenWaitUntil(() -> helper.assertValueEqual(ShipContentsSync.pendingCount(player), 1, "seau pas encore rechargé"))
			.thenExecute(() -> {
				try {
					helper.assertValueEqual(contents(probe, near) - sent[0], 1, "le plus proche part le premier");
					helper.assertValueEqual(contents(probe, far) - sent[1], 0, "le plus lointain attend encore");
				} finally {
					probe.remove(helper);
					near.discard();
					far.discard();
				}
			})
			.thenSucceed();
	}

	// --- 5.H1 : index spatial, occupation ------------------------------------------------------------------------------------

	/**
	 * 5.H1 : les requêtes de {@link ShipManager} servies par l'index rendent exactement ce que rend le parcours complet (même liste,
	 * même ordre, même premier touché, même plus proche), pour 48 vaisseaux dont 16 qui bougent et tournent, tick après tick. Trois
	 * d'entre eux sont téléportés toutes les 100 requêtes, dans la zone de 64 × 64 blocs : ils changent de colonne de l'index entre
	 * deux requêtes du même tick (index qui ne suivrait pas les déplacements : requêtes fausses). Des vaisseaux immobiles changent aussi
	 * de forme entre deux requêtes : bloc posé hors de leurs bornes, bloc retiré, stockage remplacé (revue du lot D).
	 */
	@GameTest(environment = AUDIT, maxTicks = 200)
	public void shipQueriesMatchFullScan(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		BlockPos base = helper.absolutePos(new BlockPos(0, 60, 0));
		LongSet forced = TopologyTests.forceChunks(level, base.offset(-8, 0, -8), base.offset(72, 0, 72));
		Random random = new Random(20261205L);
		List<ShipEntity> ships = new ArrayList<>();
		for (int i = 0; i < 48; i++) {
			BlockPos at = new BlockPos(random.nextInt(60), 60 + random.nextInt(30), random.nextInt(60));
			ShipEntity ship = TopologyTests.spawn(helper, cube(1 + random.nextInt(3)), at);
			ship.setPose(new Vector3d(ship.getTransform().position()), new Quaterniond().rotateXYZ(random.nextDouble(), random.nextDouble(),
				random.nextDouble()));
			if (i < 16) {
				ship.setVelocity(new Vector3d(random.nextDouble() * 3.0 - 1.5, random.nextDouble() - 0.5, random.nextDouble() * 3.0 - 1.5));
				ship.setAngularVelocity(new Vector3d(0.0, random.nextDouble() - 0.5, 0.0));
			}
			ships.add(ship);
		}
		ShipManager manager = ShipManager.get(level);
		Map<ShipEntity, Deque<BlockPos>> added = new IdentityHashMap<>();
		long[] indexed = new long[1];
		int[] ticks = new int[1];
		String[] mismatch = new String[1];
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(ships.stream().allMatch(ship -> ShipManager.get(level).byId(ship.getId()) == ship),
				"vaisseaux pas encore tous chargés"))
			.thenExecute(() -> indexed[0] = manager.indexedQueries())
			.thenWaitUntil(() -> {
				// Une différence est gardée, jamais réessayée (une attente réessaie toute assertion fausse au tick suivant).
				if (mismatch[0] == null) {
					mismatch[0] = compareQueries(manager, ships, random, base, added);
				}
				helper.assertTrue(mismatch[0] != null || ++ticks[0] >= 40, "requêtes comparées pendant " + ticks[0] + " ticks");
			})
			.thenExecute(() -> {
				try {
					helper.assertTrue(mismatch[0] == null, "index et parcours complet diffèrent : " + mismatch[0]);
					helper.assertTrue(manager.indexedQueries() - indexed[0] > 1_000, "requêtes servies par l'index : " + (manager.indexedQueries() - indexed[0]));
				} finally {
					ships.forEach(ShipEntity::discard);
					TopologyTests.releaseChunks(level, forced);
				}
			})
			.thenSucceed();
	}

	/** 300 requêtes au hasard comparées au parcours complet : null si tout concorde, sinon la première différence. */
	private static @Nullable String compareQueries(ShipManager manager, List<ShipEntity> ships, Random random, BlockPos base,
		Map<ShipEntity, Deque<BlockPos>> added) {
		for (int q = 0; q < 300; q++) {
			if (q % 100 == 0) {
				teleportSome(ships, random, base);
			}
			if (q % 100 == 50) {
				reshapeSome(ships, random, added);
			}
			ShipEntity target = ships.get(random.nextInt(ships.size()));
			Vec3 center = target.getWorldBounds().getCenter().add(random.nextGaussian() * 4.0, random.nextGaussian() * 2.0, random.nextGaussian() * 4.0);
			double half = random.nextDouble() * (q % 50 == 0 ? 6_000.0 : 6.0);
			AABB box = new AABB(center.x - half, center.y - half, center.z - half, center.x + half, center.y + half, center.z + half);
			if (manager.anyIntersecting(box) != manager.anyIntersectingScan(box)) {
				return "anyIntersecting " + box;
			}
			if (!manager.intersecting(box).equals(manager.intersectingScan(box))) {
				return "intersecting " + box;
			}
			Vec3 to = center.add(random.nextGaussian() * 30.0, random.nextGaussian() * 5.0, random.nextGaussian() * 30.0);
			Optional<ShipRaycast.Hit> hit = manager.raycast(center, to);
			Optional<ShipRaycast.Hit> scanned = manager.raycastScan(center, to);
			if (!Objects.equals(hit.map(ShipRaycast.Hit::ship).orElse(null), scanned.map(ShipRaycast.Hit::ship).orElse(null))
				|| !Objects.equals(hit.map(ShipRaycast.Hit::distance).orElse(-1.0), scanned.map(ShipRaycast.Hit::distance).orElse(-1.0))) {
				return "raycast " + center + " → " + to;
			}
			double radius = q % 97 == 0 ? Double.NaN : random.nextDouble() * 20.0;
			if (!Objects.equals(manager.nearest(center, radius).orElse(null), manager.nearestScan(center, radius).orElse(null))) {
				return "nearest " + center + " " + radius;
			}
		}
		return null;
	}

	/** Trois des 16 vaisseaux mobiles téléportés au hasard dans la zone (colonnes chargées, au-dessus des autres tests du lot). */
	private static void teleportSome(List<ShipEntity> ships, Random random, BlockPos base) {
		for (int k = 0; k < 3; k++) {
			ShipEntity ship = ships.get(random.nextInt(16));
			ship.setPose(new Vector3d(base.getX() + 2.0 + random.nextDouble() * 58.0, base.getY() + random.nextDouble() * 30.0,
				base.getZ() + 2.0 + random.nextDouble() * 58.0), ship.getTransform().rotation());
		}
	}

	/**
	 * Vaisseaux immobiles (les 32 derniers) qui changent de forme : un bloc posé au-delà de leurs bornes (la boîte grandit), le dernier
	 * bloc posé sur un autre retiré (elle rétrécit ; jamais une scission), et un stockage remplacé par un cube d'une autre taille.
	 */
	private static void reshapeSome(List<ShipEntity> ships, Random random, Map<ShipEntity, Deque<BlockPos>> added) {
		ShipEntity grown = ships.get(16 + random.nextInt(32));
		Deque<BlockPos> blocks = added.computeIfAbsent(grown, ship -> new ArrayDeque<>());
		BlockPos next = new BlockPos(-1 - blocks.size(), 0, 0);
		grown.setBlockState(next, armor());
		blocks.push(next);
		for (Map.Entry<ShipEntity, Deque<BlockPos>> entry : added.entrySet()) {
			if (entry.getKey() != grown && !entry.getValue().isEmpty()) {
				entry.getKey().setBlockState(entry.getValue().pop(), Blocks.AIR.defaultBlockState());
				break;
			}
		}
		ShipEntity replaced = ships.get(16 + random.nextInt(32));
		if (!added.containsKey(replaced)) {
			replaced.applyContents(cube(1 + random.nextInt(4)), BlockPos.ZERO);
		}
	}

	/**
	 * 5.H1 : {@link ServerShipAttachments#hasAttached} en O(1) donne la réponse du parcours des joueurs à tout moment : une attache et
	 * une détache se voient dans le même tick, y compris par l'accesseur brut de l'attache (celui de tous les chemins) ; sans
	 * changement, aucun relevé de plus.
	 */
	@GameTest(environment = AUDIT, maxTicks = 40)
	public void hasAttachedFollowsAttachAndDetach(GameTestHelper helper) {
		ShipBlockStorage deck = new ShipBlockStorage();
		TopologyTests.box(deck, BlockPos.ZERO, new BlockPos(4, 0, 4), armor());
		ShipEntity ship = TopologyTests.spawn(helper, deck, new BlockPos(2, 30, 2));
		ServerPlayer player = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(4, 31, 4), "audit-attached");
		helper.startSequence()
			.thenIdle(2)
			.thenExecute(() -> {
				AABB bounds = ship.getWorldBounds();
				Vec3 feet = ship.getTransform().toLocal(new Vec3(bounds.getCenter().x, bounds.maxY, bounds.getCenter().z));
				helper.assertFalse(ServerShipAttachments.hasAttached(ship), "personne d'attaché");
				helper.assertTrue(ServerShipAttachments.serverAttach(player, ship, feet, 0.0F, 0.0F), "attache refusée");
				helper.assertTrue(ServerShipAttachments.hasAttached(ship), "attache vue dans le même tick");
				long rebuilds = AttachedShips.rebuilds();
				for (int i = 0; i < 1_000; i++) {
					helper.assertTrue(ServerShipAttachments.hasAttached(ship), "toujours attaché");
				}
				helper.assertValueEqual(AttachedShips.rebuilds() - rebuilds, 0L, "aucun relevé de plus sans changement");
				// Accesseur brut, sans aucun autre effet : seul le crochet de l'attache prévient l'instantané.
				ShipAttachment attachment = ShipAttachable.of(player);
				ShipAttachable.set(player, null);
				helper.assertFalse(ServerShipAttachments.hasAttached(ship), "attache retirée par l'accesseur brut : vue dans le même tick");
				ShipAttachable.set(player, attachment);
				helper.assertTrue(ServerShipAttachments.hasAttached(ship), "attache remise par l'accesseur brut : vue dans le même tick");
				ServerShipAttachments.forceDetach(player, ServerShipAttachments.Reason.TELEPORT, false);
				helper.assertFalse(ServerShipAttachments.hasAttached(ship), "détache vue dans le même tick");
			})
			.thenIdle(1)
			.thenExecute(() -> {
				helper.assertValueEqual(ServerShipAttachments.hasAttached(ship), attachedByScan(helper.getLevel(), ship), "réponse du parcours des joueurs");
				helper.assertFalse(ServerShipAttachments.hasAttached(ship), "toujours détaché au tick suivant");
				ConstructionTests.remove(helper, player);
				ship.discard();
			})
			.thenSucceed();
	}

	/** Réponse du parcours complet des joueurs du niveau (celle d'avant l'audit). */
	private static boolean attachedByScan(ServerLevel level, ShipEntity ship) {
		for (ServerPlayer player : level.players()) {
			ShipAttachment attachment = ShipAttachable.of(player);
			if (attachment != null && attachment.shipId == ship.getId()) {
				return true;
			}
		}
		return false;
	}

	/**
	 * 5.M3 : l'occupation d'un groupe amarré est relevée une fois par tick et par changement, et non par chaque membre ; un pilote qui
	 * descend se voit dans le même tick.
	 */
	@GameTest(environment = AUDIT, structure = TopologyTests.WIDE, maxTicks = 80)
	public void dockedGroupOccupancyOncePerTick(GameTestHelper helper) {
		ShipBlockStorage storageA = DockingTests.simpleA();
		Cockpits.put(storageA, new BlockPos(0, 1, 0), Direction.NORTH);
		DockingTests.Pair pair = DockingTests.facingPair(helper, new BlockPos(1, 11, 3), storageA, DockingTests.simpleB(), new Vector3d(0.2, 0.0, 0.0),
			0.0);
		ServerPlayer[] pilot = new ServerPlayer[1];
		helper.startSequence()
			.thenIdle(3)
			.thenExecute(() -> helper.assertValueEqual(DockingTests.docking(helper).lockForTests(pair.a(), DockingTests.CONNECTOR_A, pair.b(),
				DockingTests.CONNECTOR_B), DockingService.LockResult.LOCKED, "verrouillage"))
			.thenIdle(3)
			.thenExecute(() -> {
				pilot[0] = ConstructionTests.player(helper, GameType.CREATIVE, new BlockPos(1, 1, 1), "audit-occupant");
				helper.assertTrue(pair.a().trySeat(pilot[0], new BlockPos(0, 1, 0)) == InteractionResult.SUCCESS, "le pilote s'assoit");
			})
			.thenIdle(2)
			.thenExecute(() -> {
				ShipCluster cluster = DockingTests.cluster(pair.a());
				helper.assertTrue(cluster != null && cluster == DockingTests.cluster(pair.b()), "groupe amarré");
				helper.assertTrue(pair.b().dock().groupOccupied(pair.b()), "B : son groupe est occupé (pilote dans A)");
				helper.assertFalse(pair.a().dock().groupOccupied(pair.a()), "A : seul occupé, lui exclu");
				int before = cluster.occupancyEvaluations();
				for (int i = 0; i < 50; i++) {
					pair.a().dock().groupOccupied(pair.a());
					pair.b().dock().groupOccupied(pair.b());
				}
				helper.assertTrue(cluster.occupancyEvaluations() - before <= 1, "relevés dans le tick : " + (cluster.occupancyEvaluations() - before));
				pilot[0].stopRiding();
				helper.assertFalse(pair.b().dock().groupOccupied(pair.b()), "pilote descendu : vu dans le même tick");
				ConstructionTests.remove(helper, pilot[0]);
				pair.a().discard();
				pair.b().discard();
			})
			.thenSucceed();
	}

	// --- 5.M1 et 1.M1 : plans des projecteurs --------------------------------------------------------------------------------

	private static BlueprintData linePlan(int length) {
		ShipBlockStorage storage = new ShipBlockStorage();
		storage.setBlockState(BlockPos.ZERO, ModBlocks.PROJECTOR.defaultBlockState().setValue(SEBlock.FACING, Direction.NORTH));
		for (int i = 0; i < length; i++) {
			storage.setBlockState(new BlockPos(i + 1, 0, 0), armor());
		}
		return BlueprintData.capture(UUID.randomUUID(), "Audit", UUID.randomUUID(), "Testeur", System.currentTimeMillis(), storage,
			state -> state.is(ModBlocks.PROJECTOR));
	}

	/**
	 * Projecteurs alimentés, un plan chacun, par rangées de 7 (x = 1, 3, … 13 ; rangées en z = 1, 4, 7) ; batterie de chacun en z + 1.
	 * Tout tient dans la zone large de 16 × 16 ({@link TopologyTests#WIDE}) : rien ne déborde sur les tests voisins du lot.
	 */
	private static List<ProjectorBlockEntity> projectors(GameTestHelper helper, List<BlueprintData> plans) {
		List<ProjectorBlockEntity> projectors = new ArrayList<>();
		for (int i = 0; i < plans.size(); i++) {
			int x = 1 + 2 * (i % 7);
			int z = 1 + 3 * (i / 7);
			BlockPos battery = new BlockPos(x, 1, z + 1);
			helper.setBlock(battery, ModBlocks.BATTERY);
			BatteryBlockEntity cell = helper.getBlockEntity(battery, BatteryBlockEntity.class);
			cell.setStored(cell.capacity());
			BlockPos pos = new BlockPos(x, 1, z);
			helper.setBlock(pos, ModBlocks.PROJECTOR.defaultBlockState().setValue(SEBlock.FACING, Direction.NORTH));
			ProjectorBlockEntity projector = helper.getBlockEntity(pos, ProjectorBlockEntity.class);
			projector.setPlan(plans.get(i));
			projectors.add(projector);
		}
		return projectors;
	}

	private static int planContents(PacketProbe probe, Set<UUID> plans) {
		int count = 0;
		for (BlueprintContentsPayload payload : probe.payloads(BlueprintContentsPayload.class)) {
			count += plans.contains(payload.data().id()) ? 1 : 0;
		}
		return count;
	}

	private static boolean allProjecting(GameTestHelper helper, List<ProjectorBlockEntity> projectors, boolean projecting) {
		for (ProjectorBlockEntity projector : projectors) {
			boolean indexed = ProjectorIndex.entries(helper.getLevel()).stream().anyMatch(entry -> entry.projector() == projector);
			if (indexed != projecting) {
				return false;
			}
		}
		return true;
	}

	/**
	 * 5.M1 : 20 projecteurs (plus que les 16 plans gardés par un client) éteints puis rallumés trois fois : leurs plans ne sont
	 * envoyés qu'une fois (délai de grâce de la table des plans), et le client les garde tous pendant l'extinction.
	 */
	@GameTest(environment = AUDIT, structure = TopologyTests.WIDE, maxTicks = 200)
	public void projectorTogglesDoNotResendPlans(GameTestHelper helper) {
		List<BlueprintData> plans = new ArrayList<>();
		Set<UUID> ids = new HashSet<>();
		for (int i = 0; i < 20; i++) {
			BlueprintData plan = linePlan(1 + i % 3);
			plans.add(plan);
			ids.add(plan.id());
		}
		List<ProjectorBlockEntity> projectors = projectors(helper, plans);
		PacketProbe probe = PacketProbe.spawn(helper, GameType.SURVIVAL, new BlockPos(8, 1, 12), "audit-projections");
		var sequence = helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(allProjecting(helper, projectors, true), "projecteurs pas encore inscrits"))
			.thenExecute(() -> {
				ProjectionSync.sync(probe.player);
				helper.assertValueEqual(planContents(probe, ids), 20, "chaque plan envoyé une fois");
			});
		for (int cycle = 0; cycle < 3; cycle++) {
			sequence = sequence
				.thenExecute(() -> projectors.forEach(projector -> projector.setPlan(null)))
				.thenWaitUntil(() -> helper.assertTrue(allProjecting(helper, projectors, false), "projecteurs pas encore éteints"))
				.thenExecute(() -> {
					ProjectionSync.sync(probe.player);
					for (UUID id : ids) {
						helper.assertTrue(ProjectionSync.clientHasPlan(probe.player, id), "plan gardé par le client pendant l'extinction");
					}
					for (int i = 0; i < projectors.size(); i++) {
						projectors.get(i).setPlan(plans.get(i));
					}
				})
				.thenWaitUntil(() -> helper.assertTrue(allProjecting(helper, projectors, true), "projecteurs pas encore rallumés"))
				.thenExecute(() -> {
					ProjectionSync.sync(probe.player);
					helper.assertValueEqual(planContents(probe, ids), 20, "aucun plan renvoyé après une bascule");
				});
		}
		sequence.thenExecute(() -> probe.remove(helper)).thenSucceed();
	}

	/**
	 * 5.M1 : seau d'octets par joueur. Avec un seau d'un octet (regagné à chaque tick), une synchronisation n'envoie qu'un contenu de
	 * plan ; les autres projections attendent les suivantes, et toutes finissent par partir.
	 */
	@GameTest(environment = AUDIT, structure = TopologyTests.WIDE, maxTicks = 200)
	public void planBytesBoundedPerViewer(GameTestHelper helper) {
		List<BlueprintData> plans = new ArrayList<>();
		Set<UUID> ids = new HashSet<>();
		for (int i = 0; i < 6; i++) {
			BlueprintData plan = linePlan(2);
			plans.add(plan);
			ids.add(plan.id());
		}
		List<ProjectorBlockEntity> projectors = projectors(helper, plans);
		PacketProbe probe = PacketProbe.spawn(helper, GameType.SURVIVAL, new BlockPos(6, 1, 6), "audit-plan-bytes");
		int[] syncs = new int[1];
		int[] most = new int[1];
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(allProjecting(helper, projectors, true), "projecteurs pas encore inscrits"))
			.thenExecute(() -> {
				long capacity = BlueprintSettings.viewerPlanBytes;
				long refill = BlueprintSettings.viewerPlanBytesPerTick;
				long deferred = ProjectionSync.deferredForBytes();
				try {
					// Seau du joueur créé à sa première synchronisation, avec ces réglages.
					BlueprintSettings.viewerPlanBytes = 1L;
					BlueprintSettings.viewerPlanBytesPerTick = 1_000_000L;
					ProjectionSync.sync(probe.player);
				} finally {
					BlueprintSettings.viewerPlanBytes = capacity;
					BlueprintSettings.viewerPlanBytesPerTick = refill;
				}
				helper.assertTrue(probe.payloads(BlueprintContentsPayload.class).size() <= 1, "un contenu au plus par synchronisation");
				helper.assertTrue(ProjectionSync.deferredForBytes() > deferred, "projections remises faute d'octets");
			})
			.thenWaitUntil(() -> {
				int before = probe.payloads(BlueprintContentsPayload.class).size();
				ProjectionSync.sync(probe.player);
				syncs[0]++;
				// Gardé, jamais réessayé : une attente réessaie toute assertion fausse au tick suivant.
				most[0] = Math.max(most[0], probe.payloads(BlueprintContentsPayload.class).size() - before);
				helper.assertValueEqual(planContents(probe, ids), ids.size(), "plans pas encore tous envoyés après " + syncs[0] + " synchronisations");
			})
			.thenExecute(() -> {
				probe.remove(helper);
				helper.assertTrue(most[0] <= 1, "un contenu au plus par synchronisation : " + most[0]);
			})
			.thenSucceed();
	}

	/** Revue B1, solo : aucun seau ; même réglé à un octet, une synchronisation envoie tous les plans, rien n'est remis. */
	@GameTest(environment = SOLO, structure = TopologyTests.WIDE, maxTicks = 200)
	public void planBytesUnlimitedInSolo(GameTestHelper helper) {
		List<BlueprintData> plans = new ArrayList<>();
		Set<UUID> ids = new HashSet<>();
		for (int i = 0; i < 6; i++) {
			BlueprintData plan = linePlan(2);
			plans.add(plan);
			ids.add(plan.id());
		}
		List<ProjectorBlockEntity> projectors = projectors(helper, plans);
		PacketProbe probe = PacketProbe.spawn(helper, GameType.SURVIVAL, new BlockPos(6, 1, 6), "audit-plan-bytes-solo");
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(allProjecting(helper, projectors, true), "projecteurs pas encore inscrits"))
			.thenExecute(() -> {
				long capacity = BlueprintSettings.viewerPlanBytes;
				long refill = BlueprintSettings.viewerPlanBytesPerTick;
				long deferred = ProjectionSync.deferredForBytes();
				try {
					BlueprintSettings.viewerPlanBytes = 1L;
					BlueprintSettings.viewerPlanBytesPerTick = 0L;
					ProjectionSync.sync(probe.player);
				} finally {
					BlueprintSettings.viewerPlanBytes = capacity;
					BlueprintSettings.viewerPlanBytesPerTick = refill;
				}
				helper.assertValueEqual(planContents(probe, ids), ids.size(), "solo : tous les plans dans la même synchronisation");
				helper.assertValueEqual(ProjectionSync.deferredForBytes(), deferred, "solo : rien remis faute d'octets");
				probe.remove(helper);
			})
			.thenSucceed();
	}

	private static boolean showsPlan(GameTestHelper helper, ProjectorBlockEntity projector, BlueprintData plan) {
		return ProjectorIndex.entries(helper.getLevel()).stream()
			.anyMatch(entry -> entry.projector() == projector && entry.projection().plan().id().equals(plan.id()));
	}

	/**
	 * Revue du lot D, multijoueur : un projecteur change de plan alors que le seau du joueur est vide (un octet, jamais regagné) ;
	 * l'ancien plan est retiré de son écran au lieu d'y rester, périmé, jusqu'à la recharge.
	 */
	@GameTest(environment = AUDIT, structure = TopologyTests.WIDE, maxTicks = 200)
	public void stalePlanHiddenWhenBucketEmpty(GameTestHelper helper) {
		BlueprintData first = linePlan(2);
		BlueprintData second = linePlan(3);
		ProjectorBlockEntity projector = projectors(helper, List.of(first)).getFirst();
		PacketProbe probe = PacketProbe.spawn(helper, GameType.SURVIVAL, new BlockPos(6, 1, 6), "audit-stale-plan");
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(showsPlan(helper, projector, first), "projecteur pas encore inscrit"))
			.thenExecute(() -> {
				long capacity = BlueprintSettings.viewerPlanBytes;
				long refill = BlueprintSettings.viewerPlanBytesPerTick;
				try {
					BlueprintSettings.viewerPlanBytes = 1L;
					BlueprintSettings.viewerPlanBytesPerTick = 0L;
					ProjectionSync.sync(probe.player);
				} finally {
					BlueprintSettings.viewerPlanBytes = capacity;
					BlueprintSettings.viewerPlanBytesPerTick = refill;
				}
				helper.assertValueEqual(ProjectionSync.sentCount(probe.player), 1, "premier plan affiché");
				projector.setPlan(second);
			})
			.thenWaitUntil(() -> helper.assertTrue(showsPlan(helper, projector, second), "nouveau plan pas encore inscrit"))
			.thenExecute(() -> {
				long hidden = ProjectionSync.hiddenForBytes();
				ProjectionSync.sync(probe.player);
				helper.assertValueEqual(ProjectionSync.sentCount(probe.player), 0, "ancien plan retiré de l'écran");
				helper.assertValueEqual(ProjectionSync.hiddenForBytes() - hidden, 1L, "un plan périmé masqué");
				helper.assertFalse(ProjectionSync.clientHasPlan(probe.player, second.id()), "nouveau plan en attente d'octets");
				probe.remove(helper);
			})
			.thenSucceed();
	}

	// --- 5.B3 : tickets de zone ---------------------------------------------------------------------------------------------

	/**
	 * 5.B3 : une zone non finie ou démesurée n'est jamais chargée ; en multijoueur, le budget de tickets du tick borne le reste.
	 * Contre-revue du lot D : un groupe plus gros que le budget d'un tick ne passe seul qu'avec le crédit voulu, accumulé sur plusieurs
	 * ticks ; un groupe démesuré passe dès que le crédit est plein, et plusieurs groupes trop gros passent chacun à son tour.
	 */
	@GameTest(environment = AUDIT, maxTicks = 200)
	public void loadAreaIsBounded(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		BlockPos p = helper.absolutePos(BlockPos.ZERO);
		AABB small = new AABB(p.getX(), p.getY(), p.getZ(), p.getX() + 8, p.getY() + 8, p.getZ() + 8);
		AABB nan = new AABB(Double.NaN, 0.0, 0.0, 1.0, 1.0, 1.0);
		AABB huge = small.inflate(20_000.0, 0.0, 20_000.0);
		long[] refusedAt = new long[1];
		long[] creditAt = new long[1];
		int[] mediumPasses = new int[1];
		helper.assertValueEqual(EarthClearance.areaTiles(nan), -1L, "boîte non finie");
		helper.assertTrue(EarthClearance.areaTiles(huge) > EarthClearance.MAX_AREA_TILES, "boîte démesurée");
		helper.assertTrue(EarthClearance.areaTiles(small) <= 4, "petite boîte : quelques carrés");
		helper.assertFalse(EarthClearance.loadArea(level, nan), "zone non finie refusée");
		helper.assertFalse(EarthClearance.loadArea(level, huge), "zone démesurée refusée (aucun ticket)");
		helper.startSequence()
			.thenExecute(() -> {
				int saved = EarthClearance.areaTilesPerTick;
				long tiles = EarthClearance.areaTiles(small);
				try {
					EarthClearance.areaTilesPerTick = (int) (2 * tiles);
					helper.assertTrue(EarthClearance.loadArea(level, small), "dans le budget du tick");
					helper.assertTrue(EarthClearance.loadArea(level, small), "dans le budget du tick");
					helper.assertFalse(EarthClearance.loadArea(level, small), "budget du tick épuisé");
				} finally {
					EarthClearance.areaTilesPerTick = saved;
				}
			})
			.thenIdle(1)
			.thenExecute(() -> {
				int saved = EarthClearance.areaTilesPerTick;
				try {
					EarthClearance.areaTilesPerTick = (int) EarthClearance.areaTiles(small);
					helper.assertTrue(EarthClearance.loadArea(level, small), "budget rendu au tick suivant");
					// Budget du tick illimité : une zone de plus de MAX_AREA_TILES carrés reste refusée par sa propre borne (réservation
					// seule : aucun ticket posé, même si la borne manquait).
					EarthClearance.areaTilesPerTick = Integer.MAX_VALUE;
					helper.assertFalse(EarthClearance.reserveArea(level, EarthClearance.MAX_AREA_TILES + 1L),
						"zone démesurée refusée quel que soit le budget du tick");
					helper.assertTrue(EarthClearance.reserveArea(level, EarthClearance.MAX_AREA_TILES), "zone à la borne acceptée");
				} finally {
					EarthClearance.areaTilesPerTick = saved;
				}
			})
			.thenIdle(1)
			.thenExecute(() -> {
				// Revue du lot D : un groupe qui demande plus que le budget d'un tick passe seul dans un tick.
				int saved = EarthClearance.areaTilesPerTick;
				try {
					EarthClearance.areaTilesPerTick = (int) (2 * EarthClearance.areaTiles(small));
					helper.assertTrue(EarthClearance.loadAreas(level, new Object(), List.of(small, small.move(64.0, 0.0, 0.0),
						small.move(128.0, 0.0, 0.0))), "groupe plus gros que le budget, seul dans le tick : accepté");
					helper.assertFalse(EarthClearance.loadArea(level, small), "tick pris par le groupe servi seul");
				} finally {
					EarthClearance.areaTilesPerTick = saved;
				}
			})
			.thenIdle(1)
			.thenExecute(() -> {
				// Zones d'un groupe réservées ensemble : refusé, il ne garde rien ; il aura le tick suivant pour lui.
				int saved = EarthClearance.areaTilesPerTick;
				try {
					EarthClearance.areaTilesPerTick = (int) (2 * EarthClearance.areaTiles(small));
					helper.assertTrue(EarthClearance.loadArea(level, small), "première zone dans le budget");
					helper.assertFalse(EarthClearance.loadAreas(level, GROUP, List.of(small.move(64.0, 0.0, 0.0), small.move(128.0, 0.0, 0.0))),
						"groupe qui dépasse ce qui reste : refusé en entier");
					helper.assertTrue(EarthClearance.loadArea(level, small.move(128.0, 0.0, 0.0)), "rien réservé par le groupe refusé");
					refusedAt[0] = level.getGameTime();
				} finally {
					EarthClearance.areaTilesPerTick = saved;
				}
			})
			.thenIdle(1)
			.thenExecute(() -> {
				int saved = EarthClearance.areaTilesPerTick;
				try {
					EarthClearance.areaTilesPerTick = (int) (2 * EarthClearance.areaTiles(small));
					helper.assertValueEqual(level.getGameTime(), refusedAt[0] + 1, "tick suivant le refus");
					helper.assertFalse(EarthClearance.loadArea(level, small), "tick réservé au groupe refusé au tick précédent");
					helper.assertTrue(EarthClearance.loadAreas(level, GROUP, List.of(small.move(64.0, 0.0, 0.0), small.move(128.0, 0.0, 0.0))),
						"le groupe refusé passe au tick suivant");
				} finally {
					EarthClearance.areaTilesPerTick = saved;
				}
			})
			// Contre-revue : crédit des groupes servis seuls (budget de 100 carrés par tick, crédit de 40 ticks : 4 000 carrés). Réservations
			// seules, aucun ticket posé. Le crédit se remplit d'abord.
			.thenIdle(EarthClearance.AREA_CREDIT_TICKS + 1)
			.thenExecute(() -> withAreaBudget(CREDIT_BUDGET, () -> {
				helper.assertTrue(EarthClearance.reserveGroup(level, CREDIT_A, 1_000L), "groupe de 1 000 carrés, seul : crédit plein");
				helper.assertTrue(EarthClearance.reserveGroup(level, CREDIT_A, 1_000L), "second examen du même groupe dans le tick : sans frais");
				helper.assertFalse(EarthClearance.reserveArea(level, 10L), "tick pris par le groupe servi seul");
			}))
			.thenIdle(1)
			.thenExecute(() -> withAreaBudget(CREDIT_BUDGET, () -> {
				// Crédit : 3 000 + 100 regagnés = 3 100.
				helper.assertFalse(EarthClearance.reserveGroup(level, CREDIT_B, 3_500L), "groupe qui dépasse le crédit : refusé");
				helper.assertTrue(EarthClearance.reserveArea(level, 10L), "le groupe qui attend son crédit ne retient pas les autres");
				creditAt[0] = level.getGameTime();
			}))
			.thenWaitUntil(() -> withAreaBudget(CREDIT_BUDGET, () -> helper.assertTrue(EarthClearance.reserveGroup(level, CREDIT_B, 3_500L),
				"crédit pas encore assez regagné")))
			.thenExecute(() -> {
				long waited = level.getGameTime() - creditAt[0];
				helper.assertTrue(waited >= 4, "crédit accumulé sur plusieurs ticks avant de passer (400 carrés à 100 par tick) : " + waited);
				creditAt[0] = level.getGameTime();
			})
			// Groupe dix fois plus gros que le crédit plein : il passe quand le crédit est plein (jamais bloqué pour de bon).
			.thenWaitUntil(() -> withAreaBudget(CREDIT_BUDGET, () -> helper.assertTrue(EarthClearance.reserveGroup(level, CREDIT_C,
				10L * CREDIT_BUDGET * EarthClearance.AREA_CREDIT_TICKS), "crédit pas encore plein")))
			.thenExecute(() -> {
				long waited = level.getGameTime() - creditAt[0];
				helper.assertTrue(waited <= EarthClearance.AREA_CREDIT_TICKS + 2, "groupe démesuré servi seul dès que le crédit est plein : "
					+ waited + " ticks");
				creditAt[0] = level.getGameTime();
			})
			// Chacun son tour : un groupe moyen (150 carrés) examiné avant le démesuré à chaque tick ne vide pas le crédit sans fin. Tick
			// suivant : le démesuré ne repasse pas comme second examen du tick où il est passé seul.
			.thenIdle(1)
			.thenWaitUntil(() -> withAreaBudget(CREDIT_BUDGET, () -> {
				if (EarthClearance.reserveGroup(level, CREDIT_B, 150L)) {
					mediumPasses[0]++;
				}
				helper.assertTrue(EarthClearance.reserveGroup(level, CREDIT_C, 10L * CREDIT_BUDGET * EarthClearance.AREA_CREDIT_TICKS),
					"groupe démesuré : pas encore son tour");
			}))
			.thenExecute(() -> {
				long waited = level.getGameTime() - creditAt[0];
				helper.assertTrue(waited <= EarthClearance.AREA_CREDIT_TICKS + 3, "le démesuré passe à son tour malgré le groupe moyen qui "
					+ "redemande à chaque tick : " + waited + " ticks");
				helper.assertTrue(mediumPasses[0] <= 1, "le groupe moyen repasse derrière le démesuré : " + mediumPasses[0] + " passage(s)");
				creditAt[0] = level.getGameTime();
			})
			.thenWaitUntil(() -> withAreaBudget(CREDIT_BUDGET, () -> helper.assertTrue(EarthClearance.reserveGroup(level, CREDIT_B, 150L),
				"groupe moyen : pas encore son tour")))
			.thenExecute(() -> helper.assertTrue(level.getGameTime() - creditAt[0] <= 3, "puis le groupe moyen : "
				+ (level.getGameTime() - creditAt[0]) + " ticks"))
			.thenSucceed();
	}

	/** Budget de tickets par tick des essais du crédit de {@link #loadAreaIsBounded}. */
	private static final int CREDIT_BUDGET = 100;
	private static final Object CREDIT_A = new Object();
	private static final Object CREDIT_B = new Object();
	private static final Object CREDIT_C = new Object();

	/** Exécute {@code body} avec {@code budget} carrés de tickets par tick, puis rend le réglage. */
	private static void withAreaBudget(int budget, Runnable body) {
		int saved = EarthClearance.areaTilesPerTick;
		try {
			EarthClearance.areaTilesPerTick = budget;
			body.run();
		} finally {
			EarthClearance.areaTilesPerTick = saved;
		}
	}

	/** Clé de groupe des essais de {@link #loadAreaIsBounded}. */
	private static final Object GROUP = new Object();

	/** Revue du lot D, solo : ni borne de carrés ni budget du tick ; une zone non finie reste refusée. */
	@GameTest(environment = SOLO, maxTicks = 20)
	public void loadAreaUnboundedInSolo(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		BlockPos p = helper.absolutePos(BlockPos.ZERO);
		AABB small = new AABB(p.getX(), p.getY(), p.getZ(), p.getX() + 8, p.getY() + 8, p.getZ() + 8);
		int saved = EarthClearance.areaTilesPerTick;
		try {
			helper.assertTrue(EarthClearance.reserveArea(level, EarthClearance.MAX_AREA_TILES + 1L), "solo : pas de borne de carrés");
			EarthClearance.areaTilesPerTick = 1;
			helper.assertTrue(EarthClearance.loadAreas(level, new Object(), List.of(small, small.move(64.0, 0.0, 0.0))), "solo : pas de budget");
			helper.assertTrue(EarthClearance.loadArea(level, small.move(128.0, 0.0, 0.0)), "solo : pas de budget, même ensuite");
			helper.assertFalse(EarthClearance.loadArea(level, new AABB(Double.NaN, 0.0, 0.0, 1.0, 1.0, 1.0)), "zone non finie refusée");
		} finally {
			EarthClearance.areaTilesPerTick = saved;
		}
		helper.succeed();
	}

	/** 5.B3, multijoueur : trois grilles statiques dues au même tick sont refaites une par tick (budget réduit du lot). */
	@GameTest(environment = GRIDS, maxTicks = 80)
	public void staticGridRebuildsShareATickBudget(GameTestHelper helper) {
		gridRebuilds(helper, false);
	}

	/** 5.B3, solo : aucun budget, les trois grilles dues sont refaites dans le même tick, comme avant l'audit. */
	@GameTest(environment = SOLO, maxTicks = 80)
	public void staticGridRebuildsUnboundedInSolo(GameTestHelper helper) {
		gridRebuilds(helper, true);
	}

	private static void gridRebuilds(GameTestHelper helper, boolean solo) {
		StaticGridManager manager = StaticGridManager.get(helper.getLevel());
		for (int g = 0; g < 3; g++) {
			for (int i = 0; i < 4; i++) {
				helper.setBlock(new BlockPos(1 + i, 1, 1 + 3 * g), ModBlocks.BATTERY);
			}
		}
		int[] lastBuilds = new int[1];
		int[] most = new int[1];
		int[] deferred = new int[1];
		helper.startSequence()
			.thenIdle(3)
			.thenExecute(() -> {
				for (int g = 0; g < 3; g++) {
					helper.assertTrue(manager.gridAt(helper.absolutePos(new BlockPos(1, 1, 1 + 3 * g))) != null, "grille " + g);
				}
				deferred[0] = manager.deferredRebuilds();
				lastBuilds[0] = manager.gridBuilds();
				// Une batterie de plus contre chaque grille : les trois deviennent dues au même tick (même construction).
				for (int g = 0; g < 3; g++) {
					helper.setBlock(new BlockPos(5, 1, 1 + 3 * g), ModBlocks.BATTERY);
				}
				helper.onEachTick(() -> {
					int builds = manager.gridBuilds();
					most[0] = Math.max(most[0], builds - lastBuilds[0]);
					lastBuilds[0] = builds;
				});
			})
			.thenWaitUntil(() -> {
				for (int g = 0; g < 3; g++) {
					helper.assertTrue(manager.gridAt(helper.absolutePos(new BlockPos(5, 1, 1 + 3 * g))) == manager.gridAt(helper.absolutePos(
						new BlockPos(1, 1, 1 + 3 * g))), "grille " + g + " pas encore refaite avec sa nouvelle batterie");
				}
			})
			.thenExecute(() -> {
				if (solo) {
					// Au moins trois : un autre test du lot peut refaire ses grilles dans le même tick (compteur du niveau).
					helper.assertTrue(most[0] >= 3, "solo : trois grilles refaites dans le même tick : " + most[0]);
					helper.assertValueEqual(manager.deferredRebuilds() - deferred[0], 0, "solo : rien de remis");
				} else {
					helper.assertValueEqual(most[0], 1, "une grille refaite par tick au plus (budget de " + SettingEnvironment.GRID_BUDGET + " cases)");
					helper.assertTrue(manager.deferredRebuilds() - deferred[0] >= 2, "reconstructions remises au tick suivant");
				}
			})
			.thenSucceed();
	}

	// --- 5.H3 : scission en masse (vaisseau « peigne ») -----------------------------------------------------------------------

	/** Plaque de {@code side} × {@code side} en y = 0 ; une dent (armure, puis batterie) sur chaque case de x et z pairs. */
	private static ShipBlockStorage comb(int side) {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, BlockPos.ZERO, new BlockPos(side - 1, 0, side - 1), armor());
		for (int x = 0; x < side; x += 2) {
			for (int z = 0; z < side; z += 2) {
				storage.setBlockState(new BlockPos(x, 1, z), armor());
				storage.setBlockState(new BlockPos(x, 2, z), ModBlocks.BATTERY.defaultBlockState());
			}
		}
		return storage;
	}

	private static final int COMB_SIDE = 20;
	private static final int COMB_PIECES = (COMB_SIDE / 2) * (COMB_SIDE / 2) - 1;

	/** Retire la plaque du peigne d'un coup (retraits du même tick) : il ne reste que des dents séparées. */
	private static void cutPlate(ShipEntity ship) {
		for (int x = 0; x < COMB_SIDE; x++) {
			for (int z = 0; z < COMB_SIDE; z++) {
				ship.setBlockState(new BlockPos(x, 0, z), Blocks.AIR.defaultBlockState());
			}
		}
	}

	private static void assertPinnedWithOld(GameTestHelper helper, ShipEntity old, List<ShipEntity> children) {
		Set<UUID> partners = ShipSaves.partners(old.getUUID());
		for (ShipEntity child : children) {
			helper.assertTrue(partners.contains(child.getUUID()), "morceau " + child.getId() + " épinglé avec l'ancien vaisseau (ShipSaves.onSplit)");
		}
	}

	/**
	 * 5.H3, solo : les 99 dents partent dans la même passe, comme avant ; les block entities ne sont vidées qu'une fois et une seule
	 * ligne de bilan est écrite ; chaque morceau est épinglé avec l'ancien vaisseau.
	 */
	@GameTest(environment = SOLO, maxTicks = 60)
	public void combSplitsAtOnceWithOneFlushInSolo(GameTestHelper helper) {
		LongSet forced = TopologyTests.forceChunks(helper.getLevel(), helper.absolutePos(new BlockPos(-8, 0, -8)), helper.absolutePos(new BlockPos(40, 0, 40)));
		ShipEntity ship = TopologyTests.spawn(helper, comb(COMB_SIDE), new BlockPos(2, 10, 2));
		helper.startSequence()
			.thenIdle(2)
			.thenExecute(() -> {
				int splits = ShipSplitter.splits;
				int flushes = ShipSplitter.blockEntityFlushes;
				int reports = ShipSplitter.passReports;
				cutPlate(ship);
				ShipSplitter.processNow(ship);
				helper.assertValueEqual(ShipSplitter.splits - splits, COMB_PIECES, "solo : toutes les dents dans la même passe");
				helper.assertValueEqual(ShipSplitter.blockEntityFlushes - flushes, 1, "un seul vidage des block entities pour la passe");
				helper.assertValueEqual(ShipSplitter.passReports - reports, 1, "une seule ligne de bilan pour la passe");
				List<ShipEntity> children = TopologyTests.children(helper, ship);
				helper.assertValueEqual(children.size(), COMB_PIECES, "morceaux notés au registre");
				assertPinnedWithOld(helper, ship, children);
				children.forEach(ShipEntity::discard);
				ship.discard();
				TopologyTests.releaseChunks(helper.getLevel(), forced);
			})
			.thenSucceed();
	}

	/**
	 * 5.H3, multijoueur : au plus {@link ShipSettings#splitPiecesPerTick} dents par tick ; les autres partent aux ticks suivants, un
	 * vidage des block entities par passe, chacune épinglée avec l'ancien vaisseau.
	 */
	@GameTest(environment = SPLIT, maxTicks = 80)
	public void combSplitIsCappedPerTick(GameTestHelper helper) {
		LongSet forced = TopologyTests.forceChunks(helper.getLevel(), helper.absolutePos(new BlockPos(-8, 0, -8)), helper.absolutePos(new BlockPos(40, 0, 40)));
		ShipEntity ship = TopologyTests.spawn(helper, comb(COMB_SIDE), new BlockPos(2, 10, 2));
		int cap = ShipSettings.splitPiecesPerTick;
		int[] start = new int[4];
		int[] last = new int[1];
		int[] most = new int[1];
		helper.startSequence()
			.thenIdle(2)
			.thenExecute(() -> {
				start[0] = ShipSplitter.splits;
				start[1] = ShipSplitter.blockEntityFlushes;
				start[2] = ShipSplitter.passReports;
				start[3] = ShipSplitter.labelings;
				int postponed = ShipSplitter.postponements;
				cutPlate(ship);
				ShipSplitter.processNow(ship);
				helper.assertValueEqual(ShipSplitter.splits - start[0], cap, "première passe : plafond du tick");
				helper.assertValueEqual(ShipSplitter.blockEntityFlushes - start[1], 1, "un vidage pour la passe");
				helper.assertValueEqual(ShipSplitter.postponements - postponed, COMB_PIECES - cap, "dents remises au tick suivant");
				last[0] = ShipSplitter.splits;
				helper.onEachTick(() -> {
					most[0] = Math.max(most[0], ShipSplitter.splits - last[0]);
					last[0] = ShipSplitter.splits;
				});
			})
			.thenWaitUntil(() -> helper.assertValueEqual(ShipSplitter.splits - start[0], COMB_PIECES, "dents pas encore toutes détachées"))
			.thenExecute(() -> {
				helper.assertTrue(most[0] <= cap, "au plus " + cap + " morceaux par tick : " + most[0]);
				int passes = ShipSplitter.passReports - start[2];
				helper.assertTrue(ShipSplitter.blockEntityFlushes - start[1] <= passes, "un vidage par passe au plus");
				helper.assertTrue(passes <= (COMB_PIECES + cap - 1) / cap + 1, "passes : " + passes);
				// Revue I1 : les morceaux décidés à la première passe sont repris sans nouvel étiquetage aux ticks suivants.
				helper.assertValueEqual(ShipSplitter.labelings - start[3], 1, "un seul étiquetage pour toute la scission");
				List<ShipEntity> children = TopologyTests.children(helper, ship);
				helper.assertValueEqual(children.size(), COMB_PIECES, "morceaux notés au registre, différés compris");
				assertPinnedWithOld(helper, ship, children);
				helper.assertValueEqual(blocks(ship, children), 2 * (COMB_PIECES + 1), "blocs conservés (dents)");
				children.forEach(ShipEntity::discard);
				ship.discard();
				TopologyTests.releaseChunks(helper.getLevel(), forced);
			})
			.thenSucceed();
	}

	/** Blocs du vaisseau et de ses morceaux. */
	private static int blocks(ShipEntity ship, List<ShipEntity> children) {
		int count = ship.getStorage().blockCount();
		for (ShipEntity child : children) {
			count += child.getStorage().blockCount();
		}
		return count;
	}

	/**
	 * Revue I1, multijoueur : deux peignes coupés dans le même tick ; le premier plafonné repasse en fin de file et le second avance au
	 * tick suivant (aucun ne monopolise le budget du niveau) ; un étiquetage par vaisseau en tout. Une file terminée sans plafond
	 * (arrêt du serveur, fusion appelée directement : {@link ShipSplitter#finishQueued}) détache tout d'un coup ; les blocs sont
	 * conservés. Ancré, un vaisseau en file retient ses chunks jusqu'au dernier morceau, puis les rend.
	 */
	@GameTest(environment = SPLIT_PAIR, maxTicks = 80)
	public void splittingShipsBothAdvance(GameTestHelper helper) {
		LongSet forced = TopologyTests.forceChunks(helper.getLevel(), helper.absolutePos(new BlockPos(-8, 0, -8)), helper.absolutePos(new BlockPos(40, 0, 40)));
		ShipEntity a = TopologyTests.spawn(helper, comb(COMB_SIDE), new BlockPos(2, 10, 2));
		ShipEntity b = TopologyTests.spawn(helper, comb(COMB_SIDE), new BlockPos(2, 20, 2));
		int teeth = 2 * (COMB_PIECES + 1);
		int[] labelings = new int[1];
		helper.startSequence()
			.thenIdle(2)
			.thenExecute(() -> {
				labelings[0] = ShipSplitter.labelings;
				// Ancrés : au repos, ils ne retiendraient pas leurs chunks sans leur file de scission.
				a.setAnchored(true);
				b.setAnchored(true);
				cutPlate(a);
				cutPlate(b);
			})
			.thenWaitUntil(() -> helper.assertTrue(a.getStorage().blockCount() < teeth || b.getStorage().blockCount() < teeth, "aucune scission encore"))
			.thenExecute(() -> {
				// Contre-revue : celui que le budget épuisé a fait passer n'a pas encore de file, mais sa scission est en cours (retraits pas
				// encore examinés) : une fusion l'attend, l'arrêt du serveur la termine.
				ShipEntity skipped = a.getStorage().blockCount() < teeth ? b : a;
				helper.assertFalse(ShipSplitter.hasQueuedPieces(skipped), "passé faute de budget : pas encore de file");
				helper.assertTrue(ShipSplitter.splitPending(skipped), "passé faute de budget : scission en cours (retraits non examinés)");
			})
			.thenIdle(1)
			.thenExecute(() -> {
				helper.assertTrue(a.getStorage().blockCount() < teeth, "le premier peigne avance : " + a.getStorage().blockCount());
				helper.assertTrue(b.getStorage().blockCount() < teeth, "le second avance aussi : " + b.getStorage().blockCount());
				ShipEntity unfinished = ShipSplitter.hasQueuedPieces(a) ? a : b;
				helper.assertTrue(ShipSplitter.hasQueuedPieces(unfinished), "scission encore étalée");
				helper.assertTrue(unfinished.ticketChunk() != null, "file en cours : chunks retenus malgré l'ancrage");
				ShipSplitter.finishQueued(unfinished);
				helper.assertFalse(ShipSplitter.hasQueuedPieces(unfinished), "file terminée sans plafond");
				helper.assertValueEqual(unfinished.getStorage().blockCount(), 2, "une seule dent reste après la fin sans plafond");
			})
			.thenWaitUntil(() -> helper.assertTrue(!ShipSplitter.hasPending(a) && !ShipSplitter.hasPending(b), "scissions pas encore finies"))
			.thenWaitUntil(() -> helper.assertTrue(a.ticketChunk() == null && b.ticketChunk() == null, "chunks pas encore rendus après la file"))
			.thenExecute(() -> {
				try {
					helper.assertValueEqual(ShipSplitter.labelings - labelings[0], 2, "un étiquetage par vaisseau, aucun de plus par tick");
					for (ShipEntity ship : List.of(a, b)) {
						List<ShipEntity> children = TopologyTests.children(helper, ship);
						helper.assertValueEqual(children.size(), COMB_PIECES, "morceaux de " + ship.getId());
						helper.assertValueEqual(blocks(ship, children), teeth, "blocs conservés pour " + ship.getId());
						children.forEach(ShipEntity::discard);
					}
				} finally {
					a.discard();
					b.discard();
					TopologyTests.releaseChunks(helper.getLevel(), forced);
				}
			})
			.thenSucceed();
	}

	/** Le chunk de cette position est-il au moins « block ticking » (garde de la scission) ? */
	private static boolean blockTicking(ServerLevel level, BlockPos pos) {
		LevelChunk chunk = level.getChunkSource().getChunkNow(SectionPos.blockToSectionCoord(pos.getX()), SectionPos.blockToSectionCoord(pos.getZ()));
		return chunk != null && chunk.getFullStatus().isOrAfter(FullChunkStatus.BLOCK_TICKING);
	}

	/** Longueur de la tige des tests de la garde : son bout est à plus de 13 chunks du centre de masse du vaisseau. */
	private static final int GUARD_ROD = 240;

	/** Côté de la zone où aucun chunk n'est chargé là où arrive le bout de la tige, ni juste autour ; l'est si tous le sont. */
	private static Direction emptySide(GameTestHelper helper) {
		for (Direction side : Direction.Plane.HORIZONTAL) {
			BlockPos tip = helper.absolutePos(new BlockPos(2, 10, 2)).relative(side, GUARD_ROD + (side.getAxisDirection() == Direction.AxisDirection.POSITIVE ? 9 : 0));
			boolean empty = true;
			for (int dx = -2; dx <= 2; dx++) {
				for (int dz = -2; dz <= 2; dz++) {
					empty &= helper.getLevel().getChunkSource().getChunkNow((tip.getX() >> 4) + dx, (tip.getZ() >> 4) + dz) == null;
				}
			}
			if (empty) {
				return side;
			}
		}
		return Direction.EAST;
	}

	/**
	 * Contre-revue du lot D, BL2 (lot {@code load_split_retry}) : vaisseau ancré, cube de 10 × 10 × 10 et tige de {@value #GUARD_ROD}
	 * blocs dont le bout est dans un chunk non simulé. On coupe le bout : la garde reporte le morceau, qui sort de la file (pas de
	 * file, pas de scission en cours pour une fusion, aucun chunk retenu), ses retraits restent notés. Une fois son chunk simulé, il
	 * est détaché au nouvel essai, au rythme de {@link ShipSplitter#RETRY_TICKS} ticks ; les blocs sont conservés. Le chunk du bout est
	 * généré d'abord (forcé puis rendu) : le serveur de test enchaîne ses ticks plus vite qu'une génération à froid. La tige part du côté où
	 * rien n'est chargé ({@link #emptySide}) : une zone de test ou un joueur voisins garderaient sinon ce chunk simulé.
	 */
	@GameTest(environment = SPLIT_RETRY, maxTicks = 1_000)
	public void guardDeferredPieceRetriesWithoutHoldingChunks(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		LongSet forced = TopologyTests.forceChunks(level, helper.absolutePos(new BlockPos(-8, 0, -8)), helper.absolutePos(new BlockPos(40, 0, 40)));
		Direction side = emptySide(helper);
		// Première case de la tige, hors du cube de 10 de côté.
		BlockPos root = side.getAxisDirection() == Direction.AxisDirection.POSITIVE ? BlockPos.ZERO.relative(side, 10) : BlockPos.ZERO.relative(side);
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, BlockPos.ZERO, new BlockPos(9, 9, 9), armor());
		for (int i = 0; i < GUARD_ROD; i++) {
			storage.setBlockState(root.relative(side, i), armor());
		}
		int total = storage.blockCount();
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(2, 10, 2));
		ship.setAnchored(true);
		BlockPos cut = root.relative(side, GUARD_ROD - 3);
		BlockPos tip = BlockPos.containing(ship.getTransform().toWorld(Vec3.atCenterOf(root.relative(side, GUARD_ROD - 1))));
		long[] cutAt = new long[1];
		int[] deferrals = new int[1];
		LongSet[] tipChunk = {TopologyTests.forceChunks(level, tip, tip)};
		// Même raté, le test ne laisse ni vaisseau, ni chunk forcé aux suivants.
		TestCleanups.always(helper, () -> {
			if (!ship.isRemoved()) {
				TopologyTests.children(helper, ship).forEach(ShipEntity::discard);
				ship.discard();
			}
			TopologyTests.releaseChunks(level, forced);
			if (tipChunk[0] != null) {
				TopologyTests.releaseChunks(level, tipChunk[0]);
			}
		});
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(blockTicking(level, tip), "chunk du bout pas encore généré"))
			.thenExecute(() -> {
				TopologyTests.releaseChunks(level, tipChunk[0]);
				tipChunk[0] = null;
			})
			.thenWaitUntil(() -> helper.assertFalse(blockTicking(level, tip), "chunk du bout encore simulé"))
			.thenExecute(() -> {
				helper.assertTrue(ship.ticketChunk() == null, "ancré : aucun chunk retenu avant la coupe");
				deferrals[0] = ShipSplitter.deferrals;
				ship.setBlockState(cut, Blocks.AIR.defaultBlockState());
				cutAt[0] = level.getGameTime();
			})
			.thenIdle(1)
			.thenExecute(() -> {
				helper.assertValueEqual(ShipSplitter.deferrals - deferrals[0], 1, "morceau du bout reporté par la garde");
				helper.assertFalse(ShipSplitter.hasQueuedPieces(ship), "morceau reporté : hors de la file");
				helper.assertFalse(ShipSplitter.splitPending(ship), "morceau reporté : aucune scission en cours, une fusion ne l'attend pas");
				helper.assertTrue(ShipSplitter.hasPending(ship), "retraits gardés pour le nouvel essai");
			})
			.thenIdle(2)
			.thenExecute(() -> {
				helper.assertTrue(ship.ticketChunk() == null, "aucun chunk retenu pour un morceau reporté par la garde");
				tipChunk[0] = TopologyTests.forceChunks(level, tip, tip);
			})
			.thenWaitUntil(() -> helper.assertValueEqual(TopologyTests.children(helper, ship).size(), 1, "morceau du bout pas encore détaché"))
			.thenExecute(() -> {
				long elapsed = level.getGameTime() - cutAt[0];
				helper.assertTrue(elapsed >= ShipSplitter.RETRY_TICKS, "nouvel essai pas avant " + ShipSplitter.RETRY_TICKS + " ticks : " + elapsed);
				// Reports : le premier, puis un par nouvel essai refusé (chunk pas encore chargé), un essai toutes les RETRY_TICKS ticks.
				int deferred = ShipSplitter.deferrals - deferrals[0];
				helper.assertTrue(deferred <= elapsed / ShipSplitter.RETRY_TICKS, "au plus un essai toutes les " + ShipSplitter.RETRY_TICKS
					+ " ticks : " + deferred + " report(s) en " + elapsed + " ticks");
				List<ShipEntity> children = TopologyTests.children(helper, ship);
				helper.assertValueEqual(children.getFirst().getStorage().blockCount(), 2, "bout de deux blocs détaché");
				helper.assertValueEqual(blocks(ship, children), total - 1, "blocs conservés (moins le bloc coupé)");
				helper.assertFalse(ShipSplitter.hasPending(ship), "plus rien en attente");
			})
			.thenSucceed();
	}

	/** Dents au bout de la tige de {@link #guardDeferredCombNeverHoldsChunks} : plus que le plafond du tick. */
	private static final int GUARD_TEETH = 48;

	/**
	 * Contre-revue du lot D, variante de BL2 (lot {@code load_split_guard}) : vaisseau ancré, cube de 10 × 10 × 10, tige de
	 * {@value #GUARD_ROD} blocs et, à son bout, un dos vertical qui porte {@value #GUARD_TEETH} dents (plus que
	 * {@link ShipSettings#splitPiecesPerTick}), toutes dans un même chunk non simulé. On coupe le dos : la garde reporte toutes les dents
	 * dans la même passe, avant de leur donner une place du tick ; aucune n'entre dans la file et le vaisseau ne retient ses chunks à aucun
	 * tick ; tant que rien ne change, les nouveaux essais ne refont pas d'étiquetage. Passé {@link ShipSplitter#QUEUE_TICKET_TICKS} +
	 * 2 × {@link ShipSplitter#RETRY_TICKS} ticks, le chunk des dents redevient simulé : elles partent au nouvel essai suivant, au rythme du
	 * plafond ; la file née de ce nouvel essai garde la date de la coupe et ne retient aucun chunk. Les blocs sont conservés.
	 */
	@GameTest(environment = SPLIT_GUARD, maxTicks = 2_000)
	public void guardDeferredCombNeverHoldsChunks(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		int cap = ShipSettings.splitPiecesPerTick;
		helper.assertTrue(GUARD_TEETH > cap, "plus de dents que le plafond du tick (" + cap + ")");
		LongSet forced = TopologyTests.forceChunks(level, helper.absolutePos(new BlockPos(-8, 0, -8)), helper.absolutePos(new BlockPos(136, 0, 40)));
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, BlockPos.ZERO, new BlockPos(9, 9, 9), armor());
		for (int x = 10; x < 10 + GUARD_ROD; x++) {
			storage.setBlockState(new BlockPos(x, 0, 0), armor());
		}
		int back = 10 + GUARD_ROD;
		int backHeight = 2 * GUARD_TEETH - 1;
		for (int y = 0; y < backHeight; y++) {
			storage.setBlockState(new BlockPos(back, y, 0), armor());
		}
		for (int i = 0; i < GUARD_TEETH; i++) {
			storage.setBlockState(new BlockPos(back + 1, 2 * i, 0), armor());
		}
		int total = storage.blockCount();
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(2, 10, 2));
		ship.setAnchored(true);
		// Centre de masse de chaque dent (un bloc) : même colonne de chunk pour toutes.
		BlockPos teeth = BlockPos.containing(ship.getTransform().toWorld(new Vec3(back + 1.5, 0.5, 0.5)));
		BlockPos topTooth = BlockPos.containing(ship.getTransform().toWorld(new Vec3(back + 1.5, 2 * GUARD_TEETH - 1.5, 0.5)));
		helper.assertTrue(SectionPos.blockToSectionCoord(teeth.getX()) == SectionPos.blockToSectionCoord(topTooth.getX())
			&& SectionPos.blockToSectionCoord(teeth.getZ()) == SectionPos.blockToSectionCoord(topTooth.getZ()), "dents dans un même chunk");
		long[] cutAt = new long[1];
		long[] tickingAt = {-1L};
		int[] start = new int[4];
		boolean[] watch = new boolean[2];
		String[] seen = new String[1];
		LongSet[] teethChunk = {TopologyTests.forceChunks(level, teeth, teeth)};
		helper.onEachTick(() -> {
			if (ship.isRemoved() || seen[0] != null) {
				return;
			}
			long elapsed = level.getGameTime() - cutAt[0];
			if (watch[0] && ShipSplitter.hasQueuedPieces(ship)) {
				seen[0] = "dents reportées en file, " + elapsed + " ticks après la coupe";
			} else if ((watch[0] || watch[1]) && ship.ticketChunk() != null) {
				seen[0] = "chunks retenus " + elapsed + " ticks après la coupe";
			}
			if (watch[1] && tickingAt[0] < 0 && blockTicking(level, teeth)) {
				tickingAt[0] = level.getGameTime();
			}
		});
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(blockTicking(level, teeth), "chunk des dents pas encore généré"))
			.thenExecute(() -> {
				TopologyTests.releaseChunks(level, teethChunk[0]);
				teethChunk[0] = null;
			})
			.thenWaitUntil(() -> helper.assertFalse(blockTicking(level, teeth), "chunk des dents encore simulé"))
			.thenExecute(() -> {
				helper.assertTrue(ship.ticketChunk() == null, "ancré : aucun chunk retenu avant la coupe");
				start[0] = ShipSplitter.deferrals;
				start[1] = ShipSplitter.labelings;
				start[2] = ShipSplitter.postponements;
				start[3] = ShipSplitter.splits;
				for (int y = 0; y < backHeight; y++) {
					ship.setBlockState(new BlockPos(back, y, 0), Blocks.AIR.defaultBlockState());
				}
				cutAt[0] = level.getGameTime();
				watch[0] = true;
			})
			.thenIdle(1)
			.thenExecute(() -> {
				helper.assertValueEqual(ShipSplitter.deferrals - start[0], GUARD_TEETH, "toutes les dents reportées par la garde dans la même passe");
				helper.assertValueEqual(ShipSplitter.postponements - start[2], 0, "aucune dent reportée remise au tick suivant (place du tick, file)");
				helper.assertFalse(ShipSplitter.hasQueuedPieces(ship), "dents reportées : pas de file");
				helper.assertFalse(ShipSplitter.splitPending(ship), "dents reportées : aucune scission en cours");
				helper.assertTrue(ShipSplitter.hasPending(ship), "retraits gardés pour le nouvel essai");
			})
			.thenWaitUntil(() -> helper.assertTrue(level.getGameTime() - cutAt[0] >= ShipSplitter.QUEUE_TICKET_TICKS + 2L * ShipSplitter.RETRY_TICKS,
				"attente des nouveaux essais"))
			.thenExecute(() -> {
				helper.assertTrue(seen[0] == null, "rien de retenu tant que les dents sont reportées : " + seen[0]);
				helper.assertTrue(ship.ticketChunk() == null, "aucun chunk retenu passé QUEUE_TICKET_TICKS + 2 × RETRY_TICKS");
				helper.assertValueEqual(ShipSplitter.splits - start[3], 0, "aucune dent détachée hors d'un chunk simulé");
				helper.assertTrue(ShipSplitter.deferrals - start[0] >= 2 * GUARD_TEETH, "nouveaux essais faits (reports comptés) : "
					+ (ShipSplitter.deferrals - start[0]));
				helper.assertValueEqual(ShipSplitter.labelings - start[1], 1, "rien de changé : nouveaux essais sans étiquetage");
				watch[0] = false;
				watch[1] = true;
				teethChunk[0] = TopologyTests.forceChunks(level, teeth, teeth);
			})
			.thenWaitUntil(() -> helper.assertValueEqual(ShipSplitter.splits - start[3], GUARD_TEETH, "dents pas encore toutes détachées"))
			.thenExecute(() -> {
				try {
					long done = level.getGameTime();
					helper.assertTrue(seen[0] == null, "file du nouvel essai sans chunks retenus (date de la coupe) : " + seen[0]);
					helper.assertTrue(tickingAt[0] >= 0, "chunk des dents vu simulé");
					long wait = done - tickingAt[0];
					long bound = ShipSplitter.RETRY_TICKS + (GUARD_TEETH + cap - 1) / cap + 2;
					helper.assertTrue(wait <= bound, "dents détachées au nouvel essai qui suit, au rythme du plafond : " + wait + " ticks (borne " + bound + ")");
					helper.assertValueEqual(ShipSplitter.postponements - start[2], GUARD_TEETH - cap, "nouvel essai : file pour ce qui dépasse le plafond");
					helper.assertValueEqual(ShipSplitter.labelings - start[1], 2, "un étiquetage à la coupe, un au nouvel essai");
					List<ShipEntity> children = TopologyTests.children(helper, ship);
					helper.assertValueEqual(children.size(), GUARD_TEETH, "dents notées au registre");
					helper.assertValueEqual(blocks(ship, children), total - backHeight, "blocs conservés (moins le dos coupé)");
					helper.assertFalse(ShipSplitter.hasPending(ship), "plus rien en attente");
					children.forEach(ShipEntity::discard);
				} finally {
					ship.discard();
					TopologyTests.releaseChunks(level, forced);
					if (teethChunk[0] != null) {
						TopologyTests.releaseChunks(level, teethChunk[0]);
					}
				}
			})
			.thenSucceed();
	}

	/**
	 * Contre-revue du lot D (lot {@code load_split_retry}) : station ancrée en peigne, bloc de fusion aligné avec celui d'un petit
	 * vaisseau. On coupe la plaque au tick où la fusion devient prête : la fusion automatique attend la fin de la file (100 dents,
	 * 32 par tick), puis a lieu ; aucune dent n'est soudée au survivant. Zone de {@value #ROOMY} : tout y tient, aucun mur de
	 * barrières d'une zone voisine ne heurte le petit vaisseau.
	 */
	@GameTest(environment = SPLIT_RETRY, structure = ROOMY, maxTicks = 120)
	public void autoMergeWaitsForTheQueue(GameTestHelper helper) {
		LongSet forced = TopologyTests.forceChunks(helper.getLevel(), helper.absolutePos(new BlockPos(-8, 0, -8)), helper.absolutePos(new BlockPos(48, 0, 40)));
		ShipBlockStorage stationStorage = comb(COMB_SIDE);
		// Corps de la station hors de la plaque : il reste après la coupe (13 blocs, plus que chaque dent), avec le bloc de fusion.
		TopologyTests.box(stationStorage, new BlockPos(COMB_SIDE, 0, 0), new BlockPos(COMB_SIDE + 3, 0, 2), armor());
		BlockPos mergeAt = new BlockPos(COMB_SIDE + 4, 0, 1);
		stationStorage.setBlockState(mergeAt, ModBlocks.MERGE_BLOCK.defaultBlockState().setValue(SEBlock.FACING, Direction.EAST));
		ShipEntity station = TopologyTests.spawn(helper, stationStorage, new BlockPos(2, 4, 2));
		station.setAnchored(true);
		ShipBlockStorage smallStorage = new ShipBlockStorage();
		smallStorage.setBlockState(BlockPos.ZERO, ModBlocks.MERGE_BLOCK.defaultBlockState().setValue(SEBlock.FACING, Direction.WEST));
		TopologyTests.box(smallStorage, new BlockPos(1, 0, -1), new BlockPos(2, 0, 1), armor());
		int smallBlocks = smallStorage.blockCount();
		ShipEntity small = TopologyTests.spawn(helper, smallStorage, new BlockPos(2, 8, 2));
		ShipMergeGameTests.align(station, mergeAt, Direction.EAST, small, BlockPos.ZERO, AxisRotation.IDENTITY, new Vector3d(), 0.0);
		MergeBlockEntity counter = TopologyTests.hosted(helper, station, mergeAt, MergeBlockEntity.class);
		int pieces = COMB_PIECES + 1;
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(counter.alignedTicks() >= ShipSettings.mergeAlignTicks - 1, "décompte de fusion : "
				+ counter.alignedTicks()))
			.thenExecute(() -> {
				cutPlate(station);
				ShipSplitter.processNow(station);
				helper.assertTrue(ShipSplitter.hasQueuedPieces(station), "scission étalée : file en cours");
			})
			.thenIdle(1)
			.thenExecute(() -> {
				helper.assertTrue(!small.isRemoved() && !station.isRemoved(), "fusion retenue pendant la file");
				helper.assertTrue(counter.alignedTicks() >= ShipSettings.mergeAlignTicks, "fusion prête : " + counter.alignedTicks());
				helper.assertTrue(ShipSplitter.hasQueuedPieces(station), "file encore en cours");
			})
			.thenWaitUntil(() -> helper.assertTrue(small.isRemoved(), "fusion attendue après la file"))
			.thenExecute(() -> {
				try {
					helper.assertFalse(ShipSplitter.hasQueuedPieces(station), "file finie avant la fusion");
					List<ShipEntity> children = TopologyTests.children(helper, station);
					helper.assertValueEqual(children.size(), pieces, "toutes les dents détachées en vaisseaux");
					helper.assertValueEqual(station.getStorage().blockCount(), 13 + smallBlocks, "corps et petit vaisseau fusionnés, aucune dent soudée");
					children.forEach(ShipEntity::discard);
				} finally {
					station.discard();
					TopologyTests.releaseChunks(helper.getLevel(), forced);
				}
			})
			.thenSucceed();
	}

	/**
	 * Contre-revue du lot D (lot {@code load_split_retry}) : une file ne reprend que sur le stockage où ses morceaux ont été décidés.
	 * Peigne coupé, file en cours, puis relu intact comme par {@code /data merge entity}, le nouveau stockage amené à la même version :
	 * rien n'est détaché du peigne relu (la scission est redécidée depuis les retraits gardés, et il n'y en a plus).
	 */
	@GameTest(environment = SPLIT_RETRY, structure = ROOMY, maxTicks = 120)
	public void queueResumesOnlyOnItsOwnStorage(GameTestHelper helper) {
		LongSet forced = TopologyTests.forceChunks(helper.getLevel(), helper.absolutePos(new BlockPos(-8, 0, -8)), helper.absolutePos(new BlockPos(40, 0, 40)));
		ShipEntity ship = TopologyTests.spawn(helper, comb(COMB_SIDE), new BlockPos(2, 4, 2));
		ship.setAnchored(true);
		int intact = ship.getStorage().blockCount();
		// Case vide entre quatre dents : modifiée puis vidée pour régler la version d'un stockage sans changer ses blocs.
		BlockPos spare = new BlockPos(1, 1, 1);
		int[] detached = new int[1];
		helper.startSequence()
			.thenIdle(2)
			.thenExecute(() -> {
				CompoundTag saved = saveShip(helper, ship);
				ShipEntity probe = new ShipEntity(ModEntities.SHIP, helper.getLevel());
				loadShip(probe, helper, saved);
				// Version de départ d'un stockage relu ; celle de la file doit la dépasser pour que le stockage relu puisse l'égaler.
				bumpVersion(helper, ship.getStorage(), spare, probe.getStorage().modificationCount() + 2);
				cutPlate(ship);
				ShipSplitter.processNow(ship);
				helper.assertTrue(ShipSplitter.hasQueuedPieces(ship), "scission étalée : file en cours");
				long version = ship.getStorage().modificationCount();
				detached[0] = TopologyTests.children(helper, ship).size();
				loadShip(ship, helper, saved);
				bumpVersion(helper, ship.getStorage(), spare, version);
				helper.assertValueEqual(ship.getStorage().blockCount(), intact, "peigne relu intact");
				helper.assertTrue(ShipSplitter.hasQueuedPieces(ship), "file d'avant la relecture encore notée");
			})
			.thenWaitUntil(() -> helper.assertFalse(ShipSplitter.hasPending(ship), "scission pas encore redécidée"))
			.thenExecute(() -> {
				List<ShipEntity> children = TopologyTests.children(helper, ship);
				try {
					helper.assertValueEqual(children.size(), detached[0], "aucune dent détachée du peigne relu (file d'un autre stockage)");
					helper.assertValueEqual(ship.getStorage().blockCount(), intact, "peigne relu entier");
				} finally {
					children.forEach(ShipEntity::discard);
					ship.discard();
					TopologyTests.releaseChunks(helper.getLevel(), forced);
				}
			})
			.thenSucceed();
	}

	private static CompoundTag saveShip(GameTestHelper helper, ShipEntity ship) {
		try (ProblemReporter.ScopedCollector reporter = new ProblemReporter.ScopedCollector(SpaceCraft.LOGGER)) {
			TagValueOutput output = TagValueOutput.createWithContext(reporter, helper.getLevel().registryAccess());
			ship.saveWithoutId(output);
			return output.buildResult();
		}
	}

	/** Relecture d'un vaisseau, vivant ou non (ce que fait {@code /data merge entity}). */
	private static void loadShip(ShipEntity ship, GameTestHelper helper, CompoundTag saved) {
		try (ProblemReporter.ScopedCollector reporter = new ProblemReporter.ScopedCollector(SpaceCraft.LOGGER)) {
			ship.load(TagValueInput.create(reporter, helper.getLevel().registryAccess(), saved));
		}
	}

	/** Amène la version de {@code storage} à {@code target} par des changements de {@code spare} (vide), laissé vide à la fin. */
	private static void bumpVersion(GameTestHelper helper, ShipBlockStorage storage, BlockPos spare, long target) {
		helper.assertTrue(storage.getBlockState(spare).isAir(), "case de réglage vide");
		long missing = target - storage.modificationCount();
		helper.assertTrue(missing >= 2, "version à régler trop proche : " + missing);
		if (missing % 2 != 0) {
			// Trois changements : vide, blindage, pierre, vide.
			storage.setBlockState(spare, armor());
			storage.setBlockState(spare, Blocks.STONE.defaultBlockState());
			storage.setBlockState(spare, Blocks.AIR.defaultBlockState());
		}
		while (storage.modificationCount() < target) {
			storage.setBlockState(spare, armor());
			storage.setBlockState(spare, Blocks.AIR.defaultBlockState());
		}
		helper.assertValueEqual(storage.modificationCount(), target, "version réglée");
	}

	// --- 5.B2 : plafond d'armes partagé par propriétaire ----------------------------------------------------------------------

	private static int fill(ServerLevel level, BulletSystem bullets, Shooter shooter, BlockPos at) {
		int added = 0;
		Vec3 position = Vec3.atCenterOf(at);
		while (added < 2 * WeaponSettings.maxBullets && WeaponService.hasCapacity(level, WeaponKind.GATLING, () -> shooter)
			&& bullets.add(position, new Vec3(0.0, 1.0, 0.0), BlockDefinitions.GATLING, shooter)) {
			added++;
		}
		return added;
	}

	/** 5.B2, multijoueur : un propriétaire seul a tout le plafond ; dès qu'un second veut tirer, chacun n'a plus que sa part. */
	@GameTest(environment = WEAPONS, maxTicks = 100)
	public void weaponCapIsSharedPerOwner(GameTestHelper helper) {
		weaponShares(helper, false);
	}

	/** 5.B2, solo : plafond du niveau seul, comme avant l'audit. */
	@GameTest(environment = SOLO, maxTicks = 100)
	public void weaponCapUnchangedInSolo(GameTestHelper helper) {
		weaponShares(helper, true);
	}

	private static void weaponShares(GameTestHelper helper, boolean solo) {
		ServerLevel level = helper.getLevel();
		BulletSystem bullets = WeaponService.bullets(level);
		Shooter a = Shooter.naturalOwnedBy(level, UUID.randomUUID(), "audit-a");
		Shooter b = Shooter.naturalOwnedBy(level, UUID.randomUUID(), "audit-b");
		BlockPos at = helper.absolutePos(new BlockPos(1, 2, 1));
		int cap = WeaponSettings.maxBullets;
		Shooter c = Shooter.naturalOwnedBy(level, UUID.randomUUID(), "audit-c");
		Shooter d = Shooter.naturalOwnedBy(level, UUID.randomUUID(), "audit-d");
		helper.setBlock(new BlockPos(2, 1, 2), ModBlocks.GATLING_GUN);
		WeaponBlockEntity gun = helper.getBlockEntity(new BlockPos(2, 1, 2), WeaponBlockEntity.class);
		helper.startSequence()
			// Réessayé au tick suivant si un propriétaire étranger au test compte encore (au build complet, le lot weapons_pvp_off,
			// juste avant, venait de tirer : « 1024 au lieu de 2048 » au tick 0) ; ses demandes s'oublient en OWNER_ACTIVE_TICKS ticks.
			.thenWaitUntil(() -> {
				bullets.clear();
				try {
					helper.assertValueEqual(fill(level, bullets, a, at), cap, "seul à tirer : tout le plafond du niveau");
					// Seulement une fois a seul vérifié : la demande de b le compterait parmi les concurrents de l'essai suivant.
					helper.assertFalse(WeaponService.hasCapacity(level, WeaponKind.GATLING, () -> b), "plafond plein");
				} finally {
					bullets.clear();
				}
			})
			.thenIdle(1)
			// Réessayé au tick suivant si un propriétaire étranger au test (projectile ou tir d'un lot précédent, plafond partagé par le
			// niveau) compte encore parmi les concurrents ; ses demandes s'oublient en OWNER_ACTIVE_TICKS ticks.
			.thenWaitUntil(() -> {
				bullets.clear();
				int again = fill(level, bullets, a, at);
				int other = fill(level, bullets, b, at);
				bullets.clear();
				if (solo) {
					helper.assertValueEqual(again, cap, "solo : le premier reprend tout le plafond");
					helper.assertValueEqual(other, 0, "solo : rien pour le second");
				} else {
					helper.assertValueEqual(again, WeaponService.ownerShare(cap, 2), "part du premier");
					helper.assertValueEqual(other, cap - again, "le second tire aussi");
				}
			})
			// Revue du lot D : demandes de a et b oubliées ; une arme sans munitions ne compte pas parmi les concurrents.
			.thenIdle((int) WeaponService.OWNER_ACTIVE_TICKS + 2)
			.thenExecute(() -> {
				bullets.clear();
				helper.assertValueEqual(gun.availableRounds(), 0, "arme vide");
				gun.hasFireCapacity(level, () -> c);
				helper.assertValueEqual(fill(level, bullets, d, at), cap, "arme sans munitions : pas concurrente, tout le plafond pour l'autre");
				bullets.clear();
				gun.setItem(0, new ItemStack(ModItems.GATLING_AMMO, 1));
				helper.assertTrue(gun.availableRounds() > 0, "arme chargée");
				gun.hasFireCapacity(level, () -> c);
				helper.assertValueEqual(fill(level, bullets, d, at), solo ? cap : WeaponService.ownerShare(cap, 2),
					"arme chargée : concurrente en multijoueur");
				bullets.clear();
			})
			.thenSucceed();
	}
}
