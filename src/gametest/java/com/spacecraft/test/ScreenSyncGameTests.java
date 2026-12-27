package com.spacecraft.test;

import com.spacecraft.SpaceCraft;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.logic.screen.ScreenIndex;
import com.spacecraft.logic.screen.ScreenNotice;
import com.spacecraft.logic.screen.ScreenSync;
import com.spacecraft.logic.screen.TextScreenBlockEntity;
import com.spacecraft.network.payload.ScreenPagesPayload;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.remote.RemoteView;
import com.spacecraft.remote.ViewAnchor;
import com.spacecraft.script.ScreenPage;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.storage.ShipBlockStorage;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.portal.TeleportTransition;
import net.minecraft.world.level.storage.LevelData;
import net.minecraft.world.level.storage.TagValueInput;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3d;
import org.jspecify.annotations.Nullable;

/**
 * Envoi des pages d'écran (SCREENS_DESIGN §4 et §5) : rien pour un écran inchangé ni pour un joueur éloigné, deux envois par seconde au
 * plus, retrait hors de portée, changement de dimension, débit d'un joueur, durée d'une passe. Les joueurs de test ne déclarent pas les
 * paquets du mod : les passes sont faites à la main, au tick {@code now} du test, ou par {@link ScreenSync#tick} appelé à chaque tick quand
 * c'est la cadence qui compte. Un environnement à part : aucun autre écran autour.
 */
public class ScreenSyncGameTests {
	private static final String SYNC = "spacecraft-test:screen_sync";
	private static final String WIDE = TopologyTests.WIDE;

	/** Entrées reçues par la sonde pour l'écran de cette place, dans l'ordre. */
	private static List<ScreenPagesPayload.Entry> entries(PacketProbe probe, int shipId, BlockPos pos) {
		return probe.payloads(ScreenPagesPayload.class).stream().flatMap(payload -> payload.entries().stream())
			.filter(entry -> entry.shipId() == shipId && entry.pos().equals(pos)).toList();
	}

	/**
	 * Vide les écrans des autres tests de cet environnement : chacun tient en un tick, mais ses blocs restent, et leurs pages prendraient
	 * les octets du joueur de celui-ci.
	 */
	private static void alone(GameTestHelper helper) {
		ScreenIndex.wipe(helper.getLevel(), 5L);
		ScreenIndex.wipe(helper.getLevel(), 6L);
	}

	private static void sync(PacketProbe probe, long now) {
		ScreenSync.sync(List.of(probe.player), now);
	}

	private static void moveTo(ServerPlayer player, Vec3 at) {
		player.snapTo(at.x, at.y - player.getEyeHeight(), at.z, 0.0F, 0.0F);
	}

	/**
	 * Dans le monde : page et bandeau reçus à l'identique, puis rien tant que rien ne change ; un changement d'auteur seul ne s'envoie pas ;
	 * à 50 blocs, le joueur garde l'écran sans en découvrir ; à 100 blocs, retrait puis 0 octet ; retour, page vidée, bloc retiré.
	 */
	@GameTest(environment = SYNC, maxTicks = 40)
	public void onlyChangesAreSentToNearbyPlayers(GameTestHelper helper) {
		alone(helper);
		BlockPos pos = new BlockPos(3, 2, 3);
		BlockPos absolute = helper.absolutePos(pos);
		TextScreenBlockEntity screen = ScreenGameTests.screen(helper, ModBlocks.SCREEN_1X1, pos, ShapeOrientation.NORTH_UP);
		PacketProbe probe = PacketProbe.spawn(helper, GameType.SURVIVAL, new BlockPos(3, 1, 1), "ecran-proche");
		PacketProbe far = PacketProbe.spawn(helper, GameType.SURVIVAL, new BlockPos(3, 1, 1), "ecran-loin");
		TestCleanups.always(helper, () -> {
			probe.remove(helper);
			far.remove(helper);
		});
		Vec3 center = Vec3.atCenterOf(absolute);
		moveTo(far.player, center.add(0.0, 100.0, 0.0));
		long now = 1_000L;
		sync(probe, now);
		helper.assertValueEqual(entries(probe, ScreenPagesPayload.WORLD, absolute).size(), 0, "écran sans page : rien");
		ScreenPage page = ScreenGameTests.page("Fer : 12", "Énergie");
		screen.show(page, 5L, "Stock");
		sync(probe, now += 10);
		List<ScreenPagesPayload.Entry> received = entries(probe, ScreenPagesPayload.WORLD, absolute);
		helper.assertValueEqual(received, List.of(new ScreenPagesPayload.Entry(ScreenPagesPayload.WORLD, absolute, page, ScreenNotice.NONE)), "page reçue");
		probe.reset();
		for (int i = 0; i < 20; i++) {
			screen.show(ScreenGameTests.page("Fer : 12", "Énergie"), 5L, "Stock");
			ScreenSync.sync(List.of(probe.player, far.player), now += 10);
		}
		screen.show(page, 6L, "Autre");
		sync(probe, now += 10);
		helper.assertValueEqual(probe.payloads(ScreenPagesPayload.class).size(), 0, "écran inchangé : aucun paquet");
		moveTo(probe.player, center.add(0.0, 55.0, 0.0));
		screen.show(ScreenGameTests.page("Fer : 13"), 6L, "Autre");
		sync(probe, now += 10);
		helper.assertValueEqual(entries(probe, ScreenPagesPayload.WORLD, absolute).size(), 1, "entre 48 et 64 blocs : l'écran connu reste à jour");
		moveTo(probe.player, center.add(0.0, 100.0, 0.0));
		sync(probe, now += 10);
		helper.assertTrue(entries(probe, ScreenPagesPayload.WORLD, absolute).getLast().page() == null, "au-delà : retiré");
		probe.reset();
		moveTo(probe.player, center.add(0.0, 55.0, 0.0));
		for (int i = 0; i < 5; i++) {
			screen.show(ScreenGameTests.page("Fer", String.valueOf(i)), 6L, "Autre");
			sync(probe, now += 10);
		}
		helper.assertValueEqual(probe.payloads(ScreenPagesPayload.class).size(), 0, "à 55 blocs, un écran jamais reçu n'est pas envoyé");
		helper.assertValueEqual(far.payloads(ScreenPagesPayload.class).size(), 0, "à 100 blocs : 0 octet");
		moveTo(probe.player, center.add(0.0, 10.0, 0.0));
		sync(probe, now += 10);
		helper.assertValueEqual(entries(probe, ScreenPagesPayload.WORLD, absolute).size(), 1, "de retour : page renvoyée");
		helper.setBlock(pos, Blocks.AIR);
		sync(probe, now + 10);
		helper.assertTrue(entries(probe, ScreenPagesPayload.WORLD, absolute).getLast().page() == null, "bloc retiré : page retirée");
		helper.succeed();
	}

	/** Vue déportée (caméra, drone) : les écrans proches de son œil sont envoyés aussi, et oubliés quand elle se ferme. */
	@GameTest(environment = SYNC, maxTicks = 40)
	public void screensNearARemoteViewAreSent(GameTestHelper helper) {
		alone(helper);
		BlockPos pos = new BlockPos(3, 2, 3);
		BlockPos absolute = helper.absolutePos(pos);
		ScreenGameTests.screen(helper, ModBlocks.SCREEN_1X1, pos, ShapeOrientation.NORTH_UP).show(ScreenGameTests.page("vu de loin"), 5L, "");
		PacketProbe probe = PacketProbe.spawn(helper, GameType.SURVIVAL, new BlockPos(3, 1, 1), "ecran-camera");
		TestCleanups.always(helper, () -> {
			RemoteView.close(probe.player, ViewAnchor.Kind.DRONE, true);
			probe.remove(helper);
		});
		Vec3 center = Vec3.atCenterOf(absolute);
		moveTo(probe.player, center.add(0.0, 100.0, 0.0));
		sync(probe, 1_000L);
		helper.assertValueEqual(entries(probe, ScreenPagesPayload.WORLD, absolute).size(), 0, "corps à 100 blocs, sans vue : rien");
		RemoteView.open(probe.player, new SliceGhostGameTests.FixedEye(helper.getLevel(), center.add(0.0, 5.0, 0.0)));
		sync(probe, 1_010L);
		helper.assertValueEqual(entries(probe, ScreenPagesPayload.WORLD, absolute).size(), 1, "vue à 5 blocs : page reçue");
		RemoteView.close(probe.player, ViewAnchor.Kind.DRONE, true);
		sync(probe, 1_020L);
		helper.assertTrue(entries(probe, ScreenPagesPayload.WORLD, absolute).getLast().page() == null, "vue fermée : retirée");
		helper.succeed();
	}

	/** Changement de dimension : la table du joueur est vidée sans retrait (le client a tout oublié), et la page renvoyée au retour. */
	@GameTest(environment = SYNC, maxTicks = 40)
	public void dimensionChangeForgetsEverything(GameTestHelper helper) {
		alone(helper);
		BlockPos pos = new BlockPos(3, 2, 3);
		BlockPos absolute = helper.absolutePos(pos);
		TextScreenBlockEntity screen = ScreenGameTests.screen(helper, ModBlocks.SCREEN_1X1, pos, ShapeOrientation.NORTH_UP);
		screen.show(ScreenGameTests.page("ici"), 5L, "");
		PacketProbe probe = PacketProbe.spawn(helper, GameType.SURVIVAL, new BlockPos(3, 1, 1), "ecran-nether");
		ServerLevel home = helper.getLevel();
		TestCleanups.always(helper, () -> {
			probe.player.setServerLevel(home);
			probe.remove(helper);
		});
		sync(probe, 1_000L);
		helper.assertValueEqual(entries(probe, ScreenPagesPayload.WORLD, absolute).size(), 1, "page reçue");
		probe.reset();
		probe.player.setServerLevel(home.getServer().getLevel(Level.NETHER));
		sync(probe, 1_010L);
		helper.assertValueEqual(ScreenSync.shownCount(probe.player), 0, "table vidée");
		helper.assertValueEqual(probe.payloads(ScreenPagesPayload.class).size(), 0, "rien pour l'autre dimension");
		probe.player.setServerLevel(home);
		sync(probe, 1_020L);
		helper.assertValueEqual(entries(probe, ScreenPagesPayload.WORLD, absolute).size(), 1, "page renvoyée au retour");
		helper.succeed();
	}

	private static void goTo(ServerPlayer player, ServerLevel level, Vec3 at) {
		player.teleport(new TeleportTransition(level, at, Vec3.ZERO, 0.0F, 0.0F, TeleportTransition.DO_NOTHING));
	}

	/**
	 * Aller-retour de dimension entre deux passes, par téléportation puis par réapparition : le client a vidé sa table à chaque changement
	 * de niveau, la page lui est renvoyée. Réapparition dans la même dimension : le client garde son niveau et ses pages, rien ne repart.
	 */
	@GameTest(environment = SYNC, maxTicks = 100)
	public void roundTripBetweenTwoPassesResendsThePage(GameTestHelper helper) {
		alone(helper);
		BlockPos pos = new BlockPos(3, 2, 3);
		BlockPos absolute = helper.absolutePos(pos);
		ScreenGameTests.screen(helper, ModBlocks.SCREEN_1X1, pos, ShapeOrientation.NORTH_UP).show(ScreenGameTests.page("ici"), 5L, "");
		PacketProbe probe = PacketProbe.spawn(helper, GameType.CREATIVE, new BlockPos(3, 1, 1), "ecran-retour");
		ServerPlayer[] player = {probe.player};
		TestCleanups.always(helper, () -> ConstructionTests.remove(helper, player[0]));
		ServerLevel home = helper.getLevel();
		ServerLevel nether = home.getServer().getLevel(Level.NETHER);
		Vec3 here = player[0].position();
		Vec3 there = new Vec3(here.x, 200.0, here.z);
		ScreenSync.sync(List.of(player[0]), 1_000L);
		helper.assertValueEqual(entries(probe, ScreenPagesPayload.WORLD, absolute).size(), 1, "page reçue");

		probe.reset();
		goTo(player[0], nether, there);
		goTo(player[0], home, here);
		helper.assertTrue(player[0].level() == home, "joueur revenu");
		ScreenSync.sync(List.of(player[0]), 1_010L);
		helper.assertValueEqual(entries(probe, ScreenPagesPayload.WORLD, absolute).size(), 1, "page renvoyée après un aller-retour");

		probe.reset();
		int shown = ScreenSync.shownCount(player[0]);
		player[0] = respawn(player[0], null);
		helper.assertTrue(player[0].level() == home, "réapparu dans la même dimension");
		moveTo(player[0], Vec3.atCenterOf(absolute));
		ScreenSync.sync(List.of(player[0]), 1_020L);
		helper.assertValueEqual(probe.payloads(ScreenPagesPayload.class).size(), 0, "même dimension : le client a gardé la page");
		helper.assertValueEqual(ScreenSync.shownCount(player[0]), shown, "même dimension : table gardée");

		player[0] = respawn(player[0], new ServerPlayer.RespawnConfig(LevelData.RespawnData.of(Level.NETHER, BlockPos.containing(there), 0.0F, 0.0F), true));
		helper.assertTrue(player[0].level() == nether, "réapparu dans le Nether");
		player[0] = respawn(player[0], null);
		helper.assertTrue(player[0].level() == home, "réapparu dans le monde");
		moveTo(player[0], Vec3.atCenterOf(absolute));
		ScreenSync.sync(List.of(player[0]), 1_030L);
		helper.assertValueEqual(entries(probe, ScreenPagesPayload.WORLD, absolute).size(), 1, "page renvoyée après deux réapparitions");
		helper.succeed();
	}

	/** Réapparition au point {@code config}, ou au point d'apparition du monde ; le joueur garde sa connexion, donc sa sonde. */
	private static ServerPlayer respawn(ServerPlayer player, ServerPlayer.@Nullable RespawnConfig config) {
		player.setRespawnPosition(config, false);
		return player.level().getServer().getPlayerList().respawn(player, true, Entity.RemovalReason.CHANGED_DIMENSION);
	}

	/**
	 * Écran relu d'une sauvegarde, puis republié à l'identique par un autre programme avant son premier tick : la page ne part qu'une
	 * fois. Son numéro de contenu ne doit pas être 0, qui veut dire « inconnu » pour chaque joueur.
	 */
	@GameTest(environment = SYNC, maxTicks = 40)
	public void reloadedScreenIsSentOnce(GameTestHelper helper) {
		alone(helper);
		BlockPos pos = new BlockPos(3, 2, 3);
		BlockPos absolute = helper.absolutePos(pos);
		TextScreenBlockEntity screen = ScreenGameTests.screen(helper, ModBlocks.SCREEN_1X1, pos, ShapeOrientation.NORTH_UP);
		TextScreenBlockEntity saved = new TextScreenBlockEntity(absolute, screen.getBlockState());
		saved.show(ScreenGameTests.page("gardée"), 5L, "Stock");
		var registries = helper.getLevel().registryAccess();
		screen.loadCustomOnly(TagValueInput.create(ProblemReporter.DISCARDING, registries, saved.saveCustomOnly(registries)));
		PacketProbe probe = PacketProbe.spawn(helper, GameType.SURVIVAL, new BlockPos(3, 1, 1), "ecran-relu");
		TestCleanups.always(helper, () -> probe.remove(helper));
		helper.assertTrue(screen.show(ScreenGameTests.page("gardée"), 6L, "Autre"), "auteur changé");
		for (int pass = 0; pass < 3; pass++) {
			sync(probe, 1_000L + 10 * pass);
		}
		helper.assertValueEqual(entries(probe, ScreenPagesPayload.WORLD, absolute).size(), 1, "envois en trois passes");
		helper.succeed();
	}

	/** À bord : clé du vaisseau et position locale ; la portée suit le vaisseau qui s'éloigne ; vaisseau retiré, page retirée. */
	@GameTest(environment = SYNC, maxTicks = 40)
	public void shipScreensFollowTheirShip(GameTestHelper helper) {
		alone(helper);
		ShipBlockStorage storage = new ShipBlockStorage();
		storage.setBlockState(BlockPos.ZERO, TopologyTests.armor());
		BlockPos local = new BlockPos(0, 1, 0);
		Footprints.put(storage, ModBlocks.SCREEN_1X1, local, ShapeOrientation.NORTH_UP);
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(3, 3, 3));
		PacketProbe probe = PacketProbe.spawn(helper, GameType.SURVIVAL, new BlockPos(3, 1, 1), "ecran-vaisseau");
		TestCleanups.always(helper, () -> {
			probe.remove(helper);
			ship.discard();
		});
		TopologyTests.hosted(helper, ship, local, TextScreenBlockEntity.class).show(ScreenGameTests.page("à bord"), 5L, "");
		sync(probe, 1_000L);
		helper.assertValueEqual(entries(probe, ship.getId(), local).size(), 1, "page reçue à bord");
		Vector3d start = new Vector3d(ship.getTransform().position());
		ship.setPose(new Vector3d(start).add(0.0, 100.0, 0.0), ship.getTransform().rotation());
		sync(probe, 1_010L);
		helper.assertTrue(entries(probe, ship.getId(), local).getLast().page() == null, "vaisseau éloigné : retirée");
		ship.setPose(start, ship.getTransform().rotation());
		sync(probe, 1_020L);
		helper.assertTrue(entries(probe, ship.getId(), local).getLast().page() != null, "de retour : renvoyée");
		ship.discard();
		sync(probe, 1_030L);
		helper.assertTrue(entries(probe, ship.getId(), local).getLast().page() == null, "vaisseau retiré : page retirée");
		helper.succeed();
	}

	/** Page de 2 Kio (huit lignes de 64 caractères de quatre octets), différente pour chaque numéro. */
	private static ScreenPage heavy(int number) {
		List<ScreenPage.Line> lines = new ArrayList<>(Collections.nCopies(7, new ScreenPage.Text("🚀".repeat(64), 1, ScreenPage.Color.WHITE)));
		lines.add(new ScreenPage.Text("🚀".repeat(62) + Character.toString(0x1F300 + number % 200) + Character.toString(0x1F300 + number / 200), 1,
			ScreenPage.Color.WHITE));
		return new ScreenPage(lines);
	}

	/**
	 * 50 écrans de 2 Kio réécrits à chaque tick pendant 600 ticks : le débit du joueur reste dans son seau (64 Kio, puis 1 Kio par tick),
	 * aucun écran n'est oublié, et rien ne part entre deux passes.
	 */
	@GameTest(environment = SYNC, structure = WIDE, maxTicks = 100)
	public void rewrittenScreensStayInTheBucket(GameTestHelper helper) {
		alone(helper);
		List<TextScreenBlockEntity> screens = new ArrayList<>();
		for (int i = 0; i < 50; i++) {
			screens.add(ScreenGameTests.screen(helper, ModBlocks.SCREEN_1X1, new BlockPos(1 + i % 10, 1 + i / 10, 8), ShapeOrientation.NORTH_UP));
		}
		PacketProbe probe = PacketProbe.spawn(helper, GameType.SURVIVAL, new BlockPos(5, 1, 2), "ecran-debit");
		TestCleanups.always(helper, () -> probe.remove(helper));
		Set<BlockPos> places = screens.stream().map(TextScreenBlockEntity::gridPos).collect(Collectors.toSet());
		int ticks = 600;
		int number = 0;
		long bytes = 0L;
		int largest = 0;
		int most = 0;
		Map<BlockPos, Long> last = new HashMap<>();
		long longestWait = 0L;
		long lastPass = Long.MIN_VALUE / 2;
		for (long tick = 0; tick < ticks; tick++) {
			for (TextScreenBlockEntity screen : screens) {
				screen.show(heavy(number++), 5L, "");
			}
			probe.reset();
			ScreenSync.tick(10_000L + tick, () -> List.of(probe.player));
			int pass = 0;
			for (ScreenPagesPayload payload : probe.payloads(ScreenPagesPayload.class)) {
				for (ScreenPagesPayload.Entry entry : payload.entries()) {
					pass += entry.bytes();
					if (!places.contains(entry.pos())) {
						// Écran d'un autre test de cet environnement.
						continue;
					}
					largest = Math.max(largest, entry.bytes());
					Long before = last.put(entry.pos(), tick);
					longestWait = Math.max(longestWait, tick - (before == null ? 0L : before));
				}
			}
			if (pass > 0) {
				helper.assertTrue(tick - lastPass >= ScreenSync.INTERVAL, "envois aux ticks " + lastPass + " et " + tick);
				lastPass = tick;
			}
			bytes += pass;
			most = Math.max(most, pass);
			helper.assertTrue(bytes <= ScreenSync.BUCKET_BYTES + ScreenSync.BYTES_PER_TICK * tick + largest, "seau dépassé au tick " + tick + " : " + bytes);
		}
		SpaceCraft.LOGGER.info("[ScreenTest] 50 écrans de 2 Kio réécrits à chaque tick, {} ticks : {} octets, {} au plus en une passe, attente la plus "
			+ "longue {} ticks", ticks, bytes, most, longestWait);
		helper.assertValueEqual(last.size(), 50, "tous les écrans envoyés");
		helper.assertTrue(longestWait <= 120, "écran oublié pendant " + longestWait + " ticks");
		helper.succeed();
	}

	/** Une petite page réécrite à chaque tick, à portée d'un joueur : deux envois par seconde, chacun dans son dernier état. */
	@GameTest(environment = SYNC, maxTicks = 40)
	public void fastScreenIsSentTwiceASecond(GameTestHelper helper) {
		alone(helper);
		BlockPos pos = new BlockPos(3, 2, 3);
		TextScreenBlockEntity screen = ScreenGameTests.screen(helper, ModBlocks.SCREEN_1X1, pos, ShapeOrientation.NORTH_UP);
		PacketProbe probe = PacketProbe.spawn(helper, GameType.SURVIVAL, new BlockPos(3, 1, 1), "ecran-rapide");
		TestCleanups.always(helper, () -> probe.remove(helper));
		List<Integer> sent = new ArrayList<>();
		for (int tick = 0; tick < 100; tick++) {
			screen.show(ScreenGameTests.page("tick " + tick), 5L, "");
			probe.reset();
			ScreenSync.tick(5_000L + tick, () -> List.of(probe.player));
			for (ScreenPagesPayload.Entry entry : entries(probe, ScreenPagesPayload.WORLD, helper.absolutePos(pos))) {
				helper.assertValueEqual(entry.page(), ScreenGameTests.page("tick " + tick), "dernier état");
				sent.add(tick);
			}
		}
		helper.assertValueEqual(sent.size(), 10, "envois en 5 secondes, aux ticks " + sent);
		for (int i = 1; i < sent.size(); i++) {
			helper.assertValueEqual(sent.get(i) - sent.get(i - 1), ScreenSync.INTERVAL, "ticks entre deux envois : " + sent);
		}
		helper.succeed();
	}

	/**
	 * Durée d'une passe pour 500 écrans et 50 joueurs, tous à portée : rien de changé, puis les 500 réécrits. Cible 0,5 ms pour la passe
	 * au repos ; marge ×3 pour une machine chargée.
	 */
	@GameTest(environment = SYNC, structure = WIDE, maxTicks = 200)
	public void passIsCheapForManyScreensAndPlayers(GameTestHelper helper) {
		alone(helper);
		List<TextScreenBlockEntity> screens = new ArrayList<>();
		for (int i = 0; i < 500; i++) {
			TextScreenBlockEntity screen = ScreenGameTests.screen(helper, ModBlocks.SCREEN_1X1, new BlockPos(1 + i % 10, 1 + i / 10 % 5, 3 + i / 50),
				ShapeOrientation.NORTH_UP);
			screen.show(ScreenGameTests.page("Écran", String.valueOf(i)), 5L, "");
			screens.add(screen);
		}
		List<ServerPlayer> players = new ArrayList<>();
		for (int i = 0; i < 50; i++) {
			players.add(ConstructionTests.player(helper, GameType.SPECTATOR, new BlockPos(1 + i % 10, 1, 1), "ecran-" + i));
		}
		TestCleanups.always(helper, () -> players.forEach(player -> ConstructionTests.remove(helper, player)));
		long now = 100_000L;
		for (int i = 0; i < 40; i++) {
			ScreenSync.sync(players, now += 10);
		}
		for (ServerPlayer player : players) {
			helper.assertTrue(ScreenSync.shownCount(player) >= 500, "écrans envoyés à chacun : " + ScreenSync.shownCount(player));
		}
		long entries = ScreenSync.entriesSent();
		double idle = medianMs(players, now, 200, 60, () -> {
		});
		helper.assertValueEqual(ScreenSync.entriesSent(), entries, "passe au repos : rien envoyé");
		int[] number = new int[1];
		double busy = medianMs(players, now + 10_000_000L, 20, 20, () -> {
			number[0]++;
			screens.forEach(screen -> screen.show(ScreenGameTests.page("Écran", "n° " + number[0]), 5L, ""));
		});
		SpaceCraft.LOGGER.info("[ScreenTest] passe pour 500 écrans et 50 joueurs : {} ms au repos (cible 0,5 ms), {} ms quand les 500 changent",
			String.format("%.3f", idle), String.format("%.3f", busy));
		helper.assertTrue(idle <= 1.5, "passe au repos trop lente : " + idle + " ms (cible 0,5 ms, marge ×3)");
		helper.succeed();
	}

	/** Médiane de {@code count} passes, après {@code warmup} passes de chauffe ; {@code before} : avant chaque passe, hors mesure. */
	private static double medianMs(List<ServerPlayer> players, long start, int warmup, int count, Runnable before) {
		double[] times = new double[count];
		long now = start;
		for (int i = -warmup; i < times.length; i++) {
			// Assez loin de la passe précédente pour que tous les seaux soient pleins.
			now += 1_000L;
			before.run();
			long from = System.nanoTime();
			ScreenSync.sync(players, now);
			if (i >= 0) {
				times[i] = (System.nanoTime() - from) / 1.0e6;
			}
		}
		Arrays.sort(times);
		return times[times.length / 2];
	}
}
