package com.spacecraft.test.client;

import static com.spacecraft.test.client.ThrusterEffectsClientGameTest.anchors;
import static com.spacecraft.test.client.ThrusterEffectsClientGameTest.check;
import static com.spacecraft.test.client.ThrusterEffectsClientGameTest.drive;
import static com.spacecraft.test.client.ThrusterEffectsClientGameTest.intensity;
import static com.spacecraft.test.client.ThrusterEffectsClientGameTest.largeMain;
import static com.spacecraft.test.client.ThrusterEffectsClientGameTest.look;
import static com.spacecraft.test.client.ThrusterEffectsClientGameTest.mouth;
import static com.spacecraft.test.client.ThrusterEffectsClientGameTest.registerDriver;
import static com.spacecraft.test.client.ThrusterEffectsClientGameTest.spawn;
import static com.spacecraft.test.client.ThrusterEffectsClientGameTest.stop;
import static com.spacecraft.test.client.ThrusterEffectsClientGameTest.testShip;
import static com.spacecraft.test.client.ThrusterEffectsClientGameTest.wall;
import static com.spacecraft.test.client.ThrusterEffectsClientGameTest.walledLargeShip;
import static com.spacecraft.test.client.ThrusterEffectsClientGameTest.walledShip;

import com.spacecraft.SpaceCraft;
import com.spacecraft.client.ship.ClientShipPrediction;
import com.spacecraft.client.ship.ClientShipState;
import com.spacecraft.client.ship.ClientThrust;
import com.spacecraft.client.sound.ThrusterSounds;
import com.spacecraft.content.block.ship.ThrusterAnchors;
import com.spacecraft.content.block.ship.ThrusterType;
import com.spacecraft.core.TestHooks;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.ShipSettings;
import com.spacecraft.ship.control.PilotInput;
import com.spacecraft.ship.math.ShipTransform;
import com.spacecraft.ship.physics.ShipPhysics;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.ship.thrust.sound.ThrusterSoundLaws;
import com.spacecraft.ship.thrust.sound.ThrusterSoundTuning;
import com.spacecraft.space.SpaceDimensions;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.sounds.SoundEngine;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3d;

/**
 * Sons des propulseurs côté client (THRUSTER_SOUNDS_DESIGN §7.2). Les assertions portent sur l'état du mixeur ({@link ThrusterSounds}),
 * qui ne dépend pas du moteur OpenAL ; celles du moteur (instances jouées, coque relative, recalage, {@code /stopsound}) ne
 * s'exécutent que si {@code getChannelDebugString()} montre un pool statique non nul, sinon le test le journalise. Vaisseaux d'essai
 * de {@link ThrusterEffectsClientGameTest}, poussant contre leur mur, commandés par son pilote de test.
 *
 * <ol>
 *   <li>Overworld, poussée : petit hydrogène à 12 blocs, à pleine commande ; au 3e tick, porte ouverte, allumage joué, coque nulle,
 *       volume normal à 15 % de celui que donnent les lois (§4.3) appliquées aux S observés, et au moins la moitié du volume tenu ;
 *       proxy de panoramique à moins de 5° de la bouche.</li>
 *   <li>Arrêt : porte fermée et coupure jouée en 20 ticks au plus, plus aucune instance au bout de 60 ticks.</li>
 *   <li>Tapotement (pleine commande et 0 tous les 3 ticks pendant 60 ticks) : exactement 1 allumage et 0 coupure.</li>
 *   <li>Taille : gros hydrogène à la même distance, plus grave et plus fort que le petit.</li>
 *   <li>Atmosphérique : la hauteur monte avec l'hélice (2 ticks contre 30).</li>
 *   <li>Appartenance : un étranger qui joue devient « à bord » (le joueur monte sur sa coque) : recalage, paire, ancienne normale
 *       relâchée ; puis le joueur le quitte : tenue, puis coque relâchée, normale gardée ; puis il remonte avec un recalage refusé
 *       ({@link TestHooks#setThrusterSoundRefusals}) : l'ancienne normale joue seule, sans trou, jusqu'au nouvel essai.</li>
 *   <li>Budget saturé (réduit à 5 par {@link TestHooks#setThrusterSoundLoopBudget}) : les deux voix d'un vaisseau et deux étrangers
 *       jouent ; le joueur monte à bord : reprise immédiate pour une voix, différée pour l'autre (budget plein d'une boucle
 *       désallouée), sans trou ; puis les deux paires, un seul étranger alloué, autant d'instances tenues par le moteur.</li>
 *   <li>{@code /stopsound} : la voix qui jouait est relâchée, l'essai bloqué {@value ThrusterSoundTuning#RETRY_TICKS} ticks, puis
 *       elle repart en fondu.</li>
 *   <li>Plafonds : six vaisseaux qui poussent, les 4 plus proches retenus, une boucle allouée (et vivante) pour chacun.</li>
 *   <li>Coût : 30 petits vaisseaux et celui de 64 propulseurs poussent ; tick moyen journalisé, sous 0,2 ms.</li>
 *   <li>Espace, vaisseau étranger : ionique à pleine poussée à 10 blocs ; poussée visible, mais ni instance ni volume.</li>
 *   <li>Espace, à bord : assis au poste d'un vaisseau qui pousse ; coque jouée (relative), normale nulle, l'étranger voisin muet.</li>
 *   <li>Espace, à bord puis étranger : le joueur quitte le vaisseau qui pousse ; coque relâchée après la tenue, puis plus rien.</li>
 *   <li>Pilote rapide (≈ 100 m/s) : {@code B − L}, dans le repère du vaisseau, ne s'écarte pas de sa valeur au repos de plus de
 *       0,5 bloc ; l'écart à la caméra de l'image est journalisé.</li>
 * </ol>
 */
public class ThrusterSoundsClientGameTest implements FabricClientGameTest {
	private static final int GROUND = -60;
	private static final String TAG = "[ThrusterSounds]";
	private static final double DT = ShipPhysics.TICK_SECONDS;
	private static final PilotInput FULL = new PilotInput(0, 0, 1, 0, 0, 0);
	/** Case principale du propulseur d'un vaisseau d'essai d'un seul petit ionique ou hydrogène ({@code testShip(…, 1)}). */
	private static final BlockPos SMALL_MAIN = new BlockPos(0, 0, 2);
	/** Case principale du petit atmosphérique du vaisseau d'essai ({@code ThrusterEffectsClientGameTest.SMALL_ATMO_MAIN}). */
	private static final BlockPos SMALL_ATMO_MAIN = ThrusterEffectsClientGameTest.SMALL_ATMO_MAIN;
	/** Direction (unitaire) de l'auditeur vu de la bouche : de côté, un peu au-dessus, en arrière de la tuyère. */
	private static final Vec3 SIDE = new Vec3(-0.6, 0.17, 0.78).normalize();
	private static final double DISTANCE = 12.0;
	/** Écart admis entre le volume observé au 3e tick et celui des lois. */
	private static final double LAW_TOLERANCE = 0.15;

	// --- Overworld -----------------------------------------------------------------------------------------------
	private static final BlockPos SMALL_H2 = new BlockPos(0, GROUND + 4, 30);
	private static final BlockPos LARGE_H2 = new BlockPos(24, GROUND + 4, 30);
	private static final BlockPos ATMO = new BlockPos(52, GROUND + 4, 30);
	/** Appartenance : petit hydrogène sur lequel le joueur monte. */
	private static final BlockPos OWNED = new BlockPos(0, GROUND + 4, 60);
	/** Budget saturé : vaisseau à deux voix (2 ioniques, 2 hydrogènes), et deux petits hydrogènes étrangers à côté. */
	private static final BlockPos SATURATED = new BlockPos(24, GROUND + 4, 60);
	private static final BlockPos NEAR = SATURATED.offset(12, 0, 0);
	private static final BlockPos FAR = SATURATED.offset(20, 0, 0);
	/** Budget de boucles imposé pour la saturation : 2 paires d'appartenance (4) et un seul étranger. */
	private static final int SATURATED_BUDGET = 5;
	/** Rangée de six petits hydrogènes (plafonds), espacés de {@value #ROW_STEP} blocs. */
	private static final BlockPos ROW = new BlockPos(0, GROUND + 4, 90);
	private static final int ROW_STEP = 8;
	/** Flotte du coût : 6 × 5 petits hydrogènes, et le vaisseau de 64 propulseurs à côté. */
	private static final BlockPos FLEET = new BlockPos(0, GROUND + 4, 150);
	private static final BlockPos BIG = new BlockPos(-24, GROUND + 4, 150);
	/** Seuil large du coût d'un tick du mixeur (ns) : la cible de la conception est de 30 µs pour 100 vaisseaux. */
	private static final double COST_LIMIT_NANOS = 200_000.0;

	// --- Pilote rapide -------------------------------------------------------------------------------------------
	private static final double FAST_SPEED = 100.0;
	private static final double FAST_MIN_SPEED = 50.0;
	private static final double FAST_MAX_DEVIATION = 0.5;
	private static final int FAST_TICKS = 30;

	private static final Pattern CHANNELS = Pattern.compile("Sounds: (\\d+)/(\\d+) \\+ (\\d+)/(\\d+)");

	@Override
	public void runTest(ClientGameTestContext context) {
		if (!ClientTestFilter.enabled(this)) {
			return;
		}
		registerDriver();
		boolean gravity = ShipSettings.gravityEnabled;
		ShipSettings.gravityEnabled = false;
		List<Integer> driven = new ArrayList<>();
		try (TestSingleplayerContext world = context.worldBuilder().create()) {
			TestServerContext server = world.getServer();
			server.runCommand("time set noon");
			server.runCommand("weather clear");
			server.runCommand("gamerule advance_time false");
			server.runCommand("gamemode spectator @a");
			world.getConnection().waitForChunksRender();
			String debug = context.computeOnClient(minecraft -> minecraft.getSoundManager().getChannelDebugString());
			boolean engine = staticChannels(debug) > 0;
			SpaceCraft.LOGGER.info("{} moteur son : « {} » ; vérifications du moteur {}", TAG, debug, engine ? "actives" : "sautées (pas de pool statique)");
			overworld(context, server, engine, driven);
			space(context, server, engine, driven);
		} finally {
			for (int id : driven) {
				drive(id, null);
			}
			ShipSettings.gravityEnabled = gravity;
			TestHooks.setThrusterSoundLoopBudget(0);
			TestHooks.setThrusterSoundRefusals(0);
			context.runOnClient(minecraft -> ClientShipPrediction.setEnabled(true));
		}
	}

	// --- Overworld ----------------------------------------------------------------------------------------------

	private static void overworld(ClientGameTestContext context, TestServerContext server, boolean engine, List<Integer> driven) {
		ResourceKey<Level> overworld = Level.OVERWORLD;
		int small = walledShip(server, overworld, ThrusterEffectsClientGameTest.Kind.HYDROGEN, 1, SMALL_H2, ship -> {
		});
		int large = walledLargeShip(server, overworld, ModBlocks.LARGE_HYDROGEN_THRUSTER, LARGE_H2);
		int atmo = walledShip(server, overworld, ThrusterEffectsClientGameTest.Kind.ATMOSPHERIC, 1, ATMO, ship -> {
		});
		driven.addAll(List.of(small, large, atmo));
		context.waitTicks(20);

		// 1. Poussée.
		Vec3 smallMouth = mouthCenter(SMALL_H2, ModBlocks.HYDROGEN_THRUSTER, SMALL_MAIN);
		look(server, overworld, smallMouth.add(SIDE.scale(DISTANCE)), smallMouth);
		context.waitTicks(10);
		context.runOnClient(minecraft -> ThrusterSounds.resetStats());
		drive(small, FULL);
		waitTarget(context, small, true, 60);
		List<ThrusterSounds.VoiceSnapshot> series = new ArrayList<>();
		for (int tick = 1; tick <= 3; tick++) {
			if (tick > 1) {
				context.waitTick();
			}
			series.add(present(context, small, ThrusterType.HYDROGEN, false, "1. tick " + tick));
		}
		ThrusterSounds.VoiceSnapshot first = series.getLast();
		Vec3 camera = context.computeOnClient(minecraft -> minecraft.gameRenderer.mainCamera().position());
		double angle = angle(new Vec3(first.x(), first.y(), first.z()).subtract(camera), smallMouth.subtract(camera));
		long starts = context.computeOnClient(minecraft -> ThrusterSounds.startsPlayed());
		double law = lawNormal(ThrusterType.HYDROGEN, series);
		// Volume tenu d'un petit propulseur à pleine poussée (S = 1) à cette distance : la moitié doit être atteinte en 3 ticks.
		double held = ThrusterSoundLaws.normalVolume(ThrusterSoundLaws.volume(ThrusterType.HYDROGEN, 1.0),
			ThrusterSoundLaws.distanceGain(first.distance(), ThrusterSoundLaws.range(ThrusterType.HYDROGEN, 1.0)), 1.0);
		StringBuilder sums = new StringBuilder();
		for (ThrusterSounds.VoiceSnapshot snapshot : series) {
			sums.append(String.format(Locale.ROOT, " %.3f/%.3f", snapshot.sum(), snapshot.normalVolume()));
		}
		SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "%s 1. poussée, 3 ticks (S/normale) :%s ; porte %s, %d allumage(s), normale %.3f (lois %.3f, "
			+ "tenue %.3f, visée %.3f), coque %.3f, hauteur %.3f, distance %.2f, écart du proxy %.2f°, instance %s (moteur : %s, %s)", TAG, sums,
			first.gateOn(), starts, first.normalVolume(), law, held, first.normalTarget(), first.hullVolume(), first.pitch(), first.distance(), angle,
			first.normalActive(), first.normalPlaying(), first.lastLoopResult()));
		check(first.gateOn() && starts >= 1 && first.hullVolume() == 0.0, "1. au 3e tick : porte ON, allumage joué et coque nulle ; " + first + ", "
			+ starts + " allumage(s)");
		check(Math.abs(first.normalVolume() - law) <= LAW_TOLERANCE * law, String.format(Locale.ROOT,
			"1. normale %.4f au 3e tick, lois %.4f (écart admis %.0f %%)", first.normalVolume(), law, LAW_TOLERANCE * 100.0));
		check(law >= 0.5 * held, String.format(Locale.ROOT, "1. en 3 ticks, la normale doit atteindre la moitié du volume tenu : %.4f / %.4f", law,
			held));
		check(angle < 5.0, "1. proxy de panoramique à " + angle + "° de la bouche");
		if (engine) {
			check(first.normalPlaying(), "1. moteur chargé : la boucle normale doit jouer (" + first.lastLoopResult() + ")");
		}
		context.waitTicks(30);
		ThrusterSounds.VoiceSnapshot smallSteady = present(context, small, ThrusterType.HYDROGEN, false, "1. tenu");
		SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "%s petit hydrogène tenu : S %.3f, régime %.3f, normale %.3f, hauteur %.3f ; %s", TAG,
			smallSteady.sum(), smallSteady.regime(), smallSteady.normalVolume(), smallSteady.pitch(), channels(context)));

		// 2. Arrêt.
		stop(small);
		waitTarget(context, small, false, 60);
		int off = -1;
		for (int tick = 1; tick <= 20; tick++) {
			context.waitTick();
			ThrusterSounds.VoiceSnapshot snapshot = present(context, small, ThrusterType.HYDROGEN, false, "2. tick " + tick);
			long stops = context.computeOnClient(minecraft -> ThrusterSounds.stopsPlayed());
			if (!snapshot.gateOn() && stops >= 1) {
				off = tick;
				break;
			}
		}
		long stops = context.computeOnClient(minecraft -> ThrusterSounds.stopsPlayed());
		SpaceCraft.LOGGER.info("{} 2. arrêt : porte fermée et coupure jouée au tick {} ({} coupure(s))", TAG, off, stops);
		check(off > 0, "2. porte OFF et coupure jouée en 20 ticks : " + stops + " coupure(s)");
		context.waitTicks(60 - off);
		ThrusterSounds.VoiceSnapshot released = present(context, small, ThrusterType.HYDROGEN, false, "2. relâche");
		SpaceCraft.LOGGER.info("{} 2. 60 ticks après l'arrêt : normale {}, coque {}, {} boucle(s) vivante(s)", TAG, released.normalActive(),
			released.hullActive(), loops(context));
		check(!released.normalActive() && !released.hullActive(), "2. au bout de 60 ticks, la voix ne doit plus avoir d'instance : " + released);

		// 3. Tapotement.
		context.runOnClient(minecraft -> ThrusterSounds.resetStats());
		for (int tick = 0; tick < 60; tick++) {
			if (tick % 3 == 0) {
				drive(small, (tick / 3) % 2 == 0 ? FULL : PilotInput.ZERO);
			}
			context.waitTick();
		}
		long tapStarts = context.computeOnClient(minecraft -> ThrusterSounds.startsPlayed());
		long tapStops = context.computeOnClient(minecraft -> ThrusterSounds.stopsPlayed());
		SpaceCraft.LOGGER.info("{} 3. tapotement 3 ticks sur 3 pendant 60 ticks : {} allumage(s), {} coupure(s)", TAG, tapStarts, tapStops);
		check(tapStarts == 1 && tapStops == 0, "3. tapotement : " + tapStarts + " allumage(s) et " + tapStops + " coupure(s), 1 et 0 attendus");
		stop(small);
		context.waitTicks(40);

		// 4. Taille.
		Block largeBlock = ModBlocks.LARGE_HYDROGEN_THRUSTER;
		Vec3 largeMouth = mouthCenter(LARGE_H2, largeBlock, largeMain(largeBlock));
		look(server, overworld, largeMouth.add(SIDE.scale(DISTANCE)), largeMouth);
		context.waitTicks(10);
		drive(large, FULL);
		context.waitTicks(40);
		ThrusterSounds.VoiceSnapshot largeSteady = present(context, large, ThrusterType.HYDROGEN, true, "4. gros");
		SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "%s 4. taille : gros hydrogène S %.3f, normale %.3f, hauteur %.3f, distance %.2f ; petit : "
			+ "normale %.3f, hauteur %.3f", TAG, largeSteady.sum(), largeSteady.normalVolume(), largeSteady.pitch(), largeSteady.distance(),
			smallSteady.normalVolume(), smallSteady.pitch()));
		check(largeSteady.pitch() < smallSteady.pitch(), "4. le gros doit sonner plus grave : " + largeSteady.pitch() + " / " + smallSteady.pitch());
		check(largeSteady.normalVolume() > smallSteady.normalVolume(), "4. le gros doit sonner plus fort : " + largeSteady.normalVolume() + " / "
			+ smallSteady.normalVolume());
		stop(large);

		// 5. Atmosphérique.
		Vec3 atmoMouth = mouthCenter(ATMO, ModBlocks.ATMOSPHERIC_THRUSTER, SMALL_ATMO_MAIN);
		look(server, overworld, atmoMouth.add(SIDE.scale(DISTANCE)), atmoMouth);
		context.waitTicks(10);
		drive(atmo, FULL);
		waitTarget(context, atmo, true, 60);
		context.waitTick();
		ThrusterSounds.VoiceSnapshot early = present(context, atmo, ThrusterType.ATMOSPHERIC, false, "5. 2 ticks");
		context.waitTicks(28);
		ThrusterSounds.VoiceSnapshot spun = present(context, atmo, ThrusterType.ATMOSPHERIC, false, "5. 30 ticks");
		SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "%s 5. atmosphérique : hauteur %.3f à 2 ticks (régime %.3f), %.3f à 30 ticks (régime %.3f) ; "
			+ "normale %.3f", TAG, early.pitch(), early.regime(), spun.pitch(), spun.regime(), spun.normalVolume()));
		check(early.pitch() < spun.pitch(), "5. la hauteur doit monter avec l'hélice : " + early.pitch() + " puis " + spun.pitch());
		stop(atmo);
		context.waitTicks(10);

		ownership(context, server, engine, driven);
		int foreign = saturation(context, server, engine, driven);
		stopSound(context, server, engine, foreign);
		caps(context, server, engine, driven);
		cost(context, server, engine, driven);
		for (int id : driven) {
			stop(id);
		}
		context.waitTicks(5);
	}

	/**
	 * 6. Appartenance : un petit hydrogène étranger qui joue devient « à bord » quand le joueur (survie) monte sur sa coque : recalage
	 * (paire neuve, ancienne normale qui fond puis relâchée) ; le joueur repart (spectateur) : la voix reste d'appartenance pendant la
	 * tenue, puis la coque est relâchée et la normale gardée.
	 */
	private static void ownership(ClientGameTestContext context, TestServerContext server, boolean engine, List<Integer> driven) {
		int ship = walledShip(server, Level.OVERWORLD, ThrusterEffectsClientGameTest.Kind.HYDROGEN, 1, OWNED, s -> {
		});
		driven.add(ship);
		Vec3 mouth = mouthCenter(OWNED, ModBlocks.HYDROGEN_THRUSTER, SMALL_MAIN);
		look(server, Level.OVERWORLD, mouth.add(SIDE.scale(DISTANCE)), mouth);
		context.waitTicks(20);
		drive(ship, FULL);
		context.waitTicks(30);
		ThrusterSounds.VoiceSnapshot foreign = present(context, ship, ThrusterType.HYDROGEN, false, "6. étranger");
		int before = instances(foreign);
		long startsBefore = context.computeOnClient(minecraft -> ThrusterSounds.loopStarts());
		check(!foreign.own() && foreign.allocated() && !foreign.hullActive(), "6. étranger qui pousse : alloué, sans coque, " + foreign);
		if (engine) {
			check(foreign.normalActive() && foreign.normalPlaying(), "6. moteur chargé : la normale de l'étranger doit jouer, " + foreign);
		}

		// À bord : debout sur la batterie (0, 2, 1) du vaisseau, en survie (attache).
		server.runCommand("gamemode survival @a");
		look(server, Level.OVERWORLD, new Vec3(OWNED.getX() + 0.5, OWNED.getY() + 3.05 + 1.62, OWNED.getZ() + 1.5), mouth);
		int ownAt = -1;
		int pairedAt = -1;
		boolean resynced = false;
		int maxLoops = 0;
		ThrusterSounds.VoiceSnapshot aboard = foreign;
		for (int tick = 1; tick <= 80 && pairedAt < 0; tick++) {
			context.waitTick();
			aboard = present(context, ship, ThrusterType.HYDROGEN, false, "6. à bord, tick " + tick);
			maxLoops = Math.max(maxLoops, instances(aboard));
			resynced |= aboard.resyncing();
			if (ownAt < 0 && aboard.own()) {
				ownAt = tick;
			}
			if (aboard.own() && !aboard.resyncing() && (aboard.hullActive() || !engine)) {
				pairedAt = tick;
			}
		}
		int after = instances(aboard);
		long startsAfter = context.computeOnClient(minecraft -> ThrusterSounds.loopStarts());
		SpaceCraft.LOGGER.info("{} 6. étranger → à bord : d'appartenance au tick {}, paire au tick {}, recalage vu {}, instances de la voix {} → au plus {} → {}, "
			+ "{} démarrage(s) ; {}", TAG, ownAt, pairedAt, resynced, before, maxLoops, after, startsAfter - startsBefore, aboard);
		check(ownAt > 0, "6. le vaisseau doit devenir d'appartenance (attache) : " + aboard);
		check(aboard.allocated() && aboard.normalTarget() > 0.0 && aboard.hullTarget() == 0.0, "6. à bord dans l'air : normale visée, coque nulle, "
			+ aboard);
		if (engine) {
			check(resynced, "6. moteur chargé : un recalage doit avoir lieu (budget libre)");
			check(pairedAt > 0 && pairedAt - ownAt <= ThrusterSoundTuning.RESYNC_TICKS + 2, "6. paire en " + ThrusterSoundTuning.RESYNC_TICKS
				+ " ticks environ après l'appartenance : " + ownAt + " → " + pairedAt);
			check(aboard.normalActive() && aboard.hullActive() && aboard.normalPlaying() && aboard.hullPlaying(), "6. paire jouée : " + aboard);
			check(before == 1 && maxLoops == 3 && after == 2, "6. instances de la voix : " + before + " → au plus " + maxLoops + " → " + after
				+ " (attendu 1 → 3 → 2 : normale, recalage, paire)");
			check(startsAfter - startsBefore == 1, "6. un seul démarrage (la paire du recalage) : " + (startsAfter - startsBefore));
		}

		// À bord → étranger : le joueur repart, la voix tient {@code OWN_HOLD_TICKS} ticks, puis la coque est relâchée.
		server.runCommand("gamemode spectator @a");
		look(server, Level.OVERWORLD, mouth.add(SIDE.scale(DISTANCE)), mouth);
		int lostAt = -1;
		int hullGoneAt = -1;
		ThrusterSounds.VoiceSnapshot left = aboard;
		for (int tick = 1; tick <= ThrusterSoundTuning.OWN_HOLD_TICKS + 30 && (lostAt < 0 || hullGoneAt < 0); tick++) {
			context.waitTick();
			left = present(context, ship, ThrusterType.HYDROGEN, false, "6. reparti, tick " + tick);
			if (lostAt < 0 && !left.own()) {
				lostAt = tick;
			}
			if (hullGoneAt < 0 && !left.hullActive()) {
				hullGoneAt = tick;
			}
		}
		SpaceCraft.LOGGER.info("{} 6. à bord → étranger : étranger au tick {}, coque relâchée au tick {} ; {} ; {} boucle(s)", TAG, lostAt, hullGoneAt,
			left, loops(context));
		check(lostAt > ThrusterSoundTuning.OWN_HOLD_TICKS / 2, "6. la voix doit rester d'appartenance pendant la tenue : étrangère au tick " + lostAt);
		check(lostAt > 0 && !left.own() && left.allocated(), "6. étranger de nouveau, toujours alloué : " + left);
		if (engine) {
			check(hullGoneAt >= lostAt && hullGoneAt <= lostAt + 2, "6. coque relâchée dès l'appartenance perdue (coque à 0 dans l'air) : "
				+ lostAt + " → " + hullGoneAt);
			check(left.normalActive() && left.normalPlaying() && !left.hullActive(), "6. la normale reste, la coque part : " + left);
			refusedResync(context, server, ship, mouth, left);
		}
		stop(ship);
		context.waitTicks(40);
	}

	/**
	 * 6, suite (moteur chargé) : le joueur remonte à bord, mais le moteur refuse le recalage (refus simulé). L'ancienne normale doit
	 * jouer seule, sans trou ni baisse, pendant l'essai bloqué de {@value ThrusterSoundTuning#RETRY_TICKS} ticks ; puis le recalage
	 * suivant donne la paire. Le joueur repart ensuite.
	 */
	private static void refusedResync(ClientGameTestContext context, TestServerContext server, int ship, Vec3 mouth,
			ThrusterSounds.VoiceSnapshot foreign) {
		double reference = foreign.normalVolume();
		long startsBefore = context.computeOnClient(minecraft -> ThrusterSounds.loopStarts());
		TestHooks.setThrusterSoundRefusals(1);
		int ownAt = -1;
		int refusedAt = -1;
		int pairedAt = -1;
		int silent = 0;
		double lowest = Double.POSITIVE_INFINITY;
		ThrusterSounds.VoiceSnapshot aboard = foreign;
		try {
			server.runCommand("gamemode survival @a");
			look(server, Level.OVERWORLD, new Vec3(OWNED.getX() + 0.5, OWNED.getY() + 3.05 + 1.62, OWNED.getZ() + 1.5), mouth);
			for (int tick = 1; tick <= ThrusterSoundTuning.RETRY_TICKS + 40 && pairedAt < 0; tick++) {
				context.waitTick();
				aboard = present(context, ship, ThrusterType.HYDROGEN, false, "6. recalage refusé, tick " + tick);
				if (ownAt < 0 && aboard.own()) {
					ownAt = tick;
				}
				if (refusedAt < 0 && aboard.lastLoopResult() == SoundEngine.PlayResult.NOT_STARTED) {
					refusedAt = tick;
				}
				if (!aboard.normalActive()) {
					silent++;
				}
				lowest = Math.min(lowest, aboard.normalVolume());
				if (aboard.own() && aboard.hullActive() && !aboard.resyncing()) {
					pairedAt = tick;
				}
			}
		} finally {
			TestHooks.setThrusterSoundRefusals(0);
		}
		long starts = context.computeOnClient(minecraft -> ThrusterSounds.loopStarts()) - startsBefore;
		SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "%s 6. recalage refusé : d'appartenance au tick %d, refus au tick %d, paire au tick %d ; "
			+ "%d tick(s) sans normale, normale au plus bas %.4f (étrangère : %.4f) ; %d démarrage(s) ; %s", TAG, ownAt, refusedAt, pairedAt, silent,
			lowest, reference, starts, aboard));
		check(ownAt > 0 && refusedAt == ownAt, "6. le recalage du tick d'appartenance doit être refusé : appartenance " + ownAt + ", refus "
			+ refusedAt);
		check(silent == 0, "6. recalage refusé : la normale doit jouer à chaque tick (" + silent + " tick(s) sans elle)");
		check(lowest >= 0.5 * reference, "6. recalage refusé : la normale ne doit pas retomber (" + lowest + " pour " + reference + ")");
		check(pairedAt - ownAt >= ThrusterSoundTuning.RETRY_TICKS && pairedAt - ownAt <= ThrusterSoundTuning.RETRY_TICKS
			+ ThrusterSoundTuning.RESYNC_TICKS + 3, "6. paire au nouvel essai, " + ThrusterSoundTuning.RETRY_TICKS + " ticks après le refus : "
			+ ownAt + " → " + pairedAt);
		check(starts == 1 && aboard.normalPlaying() && aboard.hullPlaying(), "6. un seul démarrage, la paire du nouvel essai : " + starts + ", "
			+ aboard);
		server.runCommand("gamemode spectator @a");
		look(server, Level.OVERWORLD, mouth.add(SIDE.scale(DISTANCE)), mouth);
		context.waitTicks(ThrusterSoundTuning.OWN_HOLD_TICKS + 10);
	}

	/**
	 * 7. Budget saturé, budget réduit à {@value #SATURATED_BUDGET}. Spectateur d'abord, à la place exacte où il se tiendra : les deux
	 * voix du vaisseau (ionique, hydrogène) et les deux étrangers jouent, quatre normales étrangères. Puis le joueur passe en survie et
	 * se pose sur la batterie (attache) : deux paires (4) et l'étranger proche remplissent le budget, l'étranger lointain est
	 * désalloué mais garde sa boucle le temps de retomber. Une voix est reprise aussitôt (la paire tient à la place de sa normale),
	 * l'autre attend la relâche de cette boucle : aucune ne doit perdre sa normale ni retomber près de 0. Renvoie l'étranger proche,
	 * qui pousse encore.
	 */
	private static int saturation(ClientGameTestContext context, TestServerContext server, boolean engine, List<Integer> driven) {
		int own = walledShip(server, Level.OVERWORLD, ThrusterEffectsClientGameTest.Kind.MIXED, 2, SATURATED, ship -> {
		});
		int near = walledShip(server, Level.OVERWORLD, ThrusterEffectsClientGameTest.Kind.HYDROGEN, 1, NEAR, ship -> {
		});
		int far = walledShip(server, Level.OVERWORLD, ThrusterEffectsClientGameTest.Kind.HYDROGEN, 1, FAR, ship -> {
		});
		driven.addAll(List.of(own, near, far));
		// Au-dessus de la batterie (0, 3, 1) du vaisseau à deux voix, en spectateur : même distance avant et après l'attache.
		look(server, Level.OVERWORLD, new Vec3(SATURATED.getX() + 0.5, SATURATED.getY() + 4.05 + 1.62, SATURATED.getZ() + 1.5),
			mouthCenter(NEAR, ModBlocks.HYDROGEN_THRUSTER, SMALL_MAIN));
		context.waitTicks(20);
		TestHooks.setThrusterSoundLoopBudget(SATURATED_BUDGET);
		try {
			for (int id : List.of(own, near, far)) {
				drive(id, FULL);
			}
			context.waitTicks(40);
			ThrusterSounds.VoiceSnapshot ionForeign = present(context, own, ThrusterType.ION, false, "7. ionique étrangère");
			ThrusterSounds.VoiceSnapshot hydrogenForeign = present(context, own, ThrusterType.HYDROGEN, false, "7. hydrogène étranger");
			check(!ionForeign.own() && !hydrogenForeign.own() && ionForeign.allocated() && hydrogenForeign.allocated(), "7. d'abord deux voix "
				+ "étrangères allouées : " + ionForeign + " ; " + hydrogenForeign);
			if (engine) {
				check(ionForeign.normalPlaying() && hydrogenForeign.normalPlaying() && loops(context) == 4, "7. moteur chargé : quatre normales "
					+ "étrangères, " + loops(context) + " instance(s)");
			}
			long startsBefore = context.computeOnClient(minecraft -> ThrusterSounds.loopStarts());

			// Attache : en survie, le joueur tombe de 0,05 bloc sur la batterie.
			server.runCommand("gamemode survival @a");
			int ownAt = -1;
			int ionPaired = -1;
			int hydrogenPaired = -1;
			int silent = 0;
			int waiting = 0;
			int maxHeld = 0;
			double ionLowest = Double.POSITIVE_INFINITY;
			double hydrogenLowest = Double.POSITIVE_INFINITY;
			for (int tick = 1; tick <= 80 && (ionPaired < 0 || hydrogenPaired < 0); tick++) {
				context.waitTick();
				ThrusterSounds.VoiceSnapshot ion = present(context, own, ThrusterType.ION, false, "7. ionique, tick " + tick);
				ThrusterSounds.VoiceSnapshot hydrogen = present(context, own, ThrusterType.HYDROGEN, false, "7. hydrogène, tick " + tick);
				if (ownAt < 0 && ion.own() && hydrogen.own()) {
					ownAt = tick;
				}
				if (!ion.normalActive() || !hydrogen.normalActive()) {
					silent++;
				}
				if (ion.own() && !ion.hullActive() || hydrogen.own() && !hydrogen.hullActive()) {
					waiting++;
				}
				ionLowest = Math.min(ionLowest, ion.normalVolume());
				hydrogenLowest = Math.min(hydrogenLowest, hydrogen.normalVolume());
				if (ionPaired < 0 && ion.own() && ion.hullActive()) {
					ionPaired = tick;
				}
				if (hydrogenPaired < 0 && hydrogen.own() && hydrogen.hullActive()) {
					hydrogenPaired = tick;
				}
				maxHeld = Math.max(maxHeld, context.computeOnClient(minecraft -> ThrusterSounds.heldLoops()));
			}
			context.waitTicks(20);
			ThrusterSounds.VoiceSnapshot ion = present(context, own, ThrusterType.ION, false, "7. ionique à bord");
			ThrusterSounds.VoiceSnapshot hydrogen = present(context, own, ThrusterType.HYDROGEN, false, "7. hydrogène à bord");
			ThrusterSounds.VoiceSnapshot first = present(context, near, ThrusterType.HYDROGEN, false, "7. étranger proche");
			ThrusterSounds.VoiceSnapshot second = present(context, far, ThrusterType.HYDROGEN, false, "7. étranger lointain");
			int live = loops(context);
			int held = context.computeOnClient(minecraft -> ThrusterSounds.heldLoops());
			int allocated = context.computeOnClient(minecraft -> ThrusterSounds.allocatedLoops());
			long starts = context.computeOnClient(minecraft -> ThrusterSounds.loopStarts()) - startsBefore;
			SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "%s 7. budget %d : à bord au tick %d ; paires au tick %d (ionique) et %d (hydrogène) ; "
				+ "%d tick(s) sans normale, %d tick(s) d'une voix à bord sans coque ; normale au plus bas %.4f / %.4f (ionique, étrangère %.4f) et "
				+ "%.4f / %.4f (hydrogène, étranger %.4f) ; %d démarrage(s) ; %d allouées, %d vivantes, %d tenues par le moteur (au plus %d) ; %s",
				TAG, SATURATED_BUDGET, ownAt, ionPaired, hydrogenPaired, silent, waiting, ionLowest, ion.normalVolume(), ionForeign.normalVolume(),
				hydrogenLowest, hydrogen.normalVolume(), hydrogenForeign.normalVolume(), starts, allocated, live, held, maxHeld, channels(context)));
			SpaceCraft.LOGGER.info("{} 7. ionique {} ; hydrogène {} ; proche {} ; lointain {}", TAG, ion, hydrogen, first, second);
			check(ownAt > 0, "7. les deux voix doivent devenir d'appartenance (attache)");
			check(ionLowest >= 0.5 * ionForeign.normalVolume() && hydrogenLowest >= 0.5 * hydrogenForeign.normalVolume(), "7. aucune normale ne "
				+ "doit retomber près de 0 : " + ionLowest + " / " + ionForeign.normalVolume() + ", " + hydrogenLowest + " / "
				+ hydrogenForeign.normalVolume());
			check(ion.own() && hydrogen.own() && ion.allocated() && hydrogen.allocated(), "7. les deux voix d'appartenance doivent être allouées : "
				+ ion + " ; " + hydrogen);
			check(first.allocated() != second.allocated(), "7. un seul étranger alloué : proche " + first.allocated() + ", lointain "
				+ second.allocated());
			if (engine) {
				check(silent == 0, "7. moteur chargé : les normales doivent jouer à chaque tick (" + silent + " tick(s) sans l'une d'elles)");
				check(waiting > 0 && ionPaired != hydrogenPaired, "7. moteur chargé : une reprise doit attendre la relâche de la boucle désallouée "
					+ "(paires aux ticks " + ionPaired + " et " + hydrogenPaired + ")");
				check(starts == 2, "7. moteur chargé : une reprise par voix, " + starts + " démarrage(s)");
				check(ion.normalActive() && ion.hullActive() && hydrogen.normalActive() && hydrogen.hullActive(), "7. moteur chargé : deux paires, "
					+ ion + " ; " + hydrogen);
				check(live == SATURATED_BUDGET && held == live, "7. moteur chargé : " + live + " instances vivantes (" + SATURATED_BUDGET
					+ " attendues), " + held + " tenues par le moteur");
			}
		} finally {
			TestHooks.setThrusterSoundLoopBudget(0);
		}
		stop(own);
		stop(far);
		server.runCommand("gamemode spectator @a");
		return near;
	}

	/**
	 * 8. {@code /stopsound} sur un étranger qui joue : la voix est relâchée, l'essai bloqué {@value ThrusterSoundTuning#RETRY_TICKS}
	 * ticks, puis elle repart, en fondu (premier volume au plus celui d'un pas de lissage depuis 0). Moteur chargé seulement.
	 */
	private static void stopSound(ClientGameTestContext context, TestServerContext server, boolean engine, int ship) {
		Vec3 mouth = mouthCenter(NEAR, ModBlocks.HYDROGEN_THRUSTER, SMALL_MAIN);
		look(server, Level.OVERWORLD, mouth.add(SIDE.scale(DISTANCE)), mouth);
		context.waitTicks(40);
		if (!engine) {
			SpaceCraft.LOGGER.info("{} 8. /stopsound : sauté (pas de pool statique)", TAG);
			stop(ship);
			return;
		}
		ThrusterSounds.VoiceSnapshot playing = present(context, ship, ThrusterType.HYDROGEN, false, "8. avant");
		check(playing.normalActive() && playing.normalPlaying(), "8. la voix doit jouer avant /stopsound : " + playing);
		long startsBefore = context.computeOnClient(minecraft -> ThrusterSounds.loopStarts());
		server.runCommand("stopsound @a block");
		int cut = -1;
		for (int tick = 1; tick <= 10 && cut < 0; tick++) {
			context.waitTick();
			if (!present(context, ship, ThrusterType.HYDROGEN, false, "8. coupure").normalActive()) {
				cut = tick;
			}
		}
		check(cut > 0, "8. /stopsound : la voix doit être relâchée en 10 ticks");
		int resumed = -1;
		ThrusterSounds.VoiceSnapshot back = null;
		for (int tick = 1; tick <= ThrusterSoundTuning.RETRY_TICKS + 10 && resumed < 0; tick++) {
			context.waitTick();
			ThrusterSounds.VoiceSnapshot snapshot = present(context, ship, ThrusterType.HYDROGEN, false, "8. reprise");
			if (snapshot.normalActive()) {
				resumed = tick;
				back = snapshot;
			}
		}
		long startsAfter = context.computeOnClient(minecraft -> ThrusterSounds.loopStarts());
		// Un pas de lissage depuis 0 : le volume du tick de reprise, si le démarrage repart bien de 0.
		double step = 1.0 - Math.exp(-DT / ThrusterSoundTuning.VOICE_TAU);
		SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "%s 8. /stopsound : relâchée au tick %d, reprise %d ticks plus tard ; normale %.4f (visée %.4f, "
			+ "un pas de lissage : %.4f) ; %d démarrage(s) ; %s", TAG, cut, resumed, back == null ? Double.NaN : back.normalVolume(),
			back == null ? Double.NaN : back.normalTarget(), back == null ? Double.NaN : step * back.normalTarget(), startsAfter - startsBefore,
			back));
		check(back != null, "8. la voix doit repartir après l'essai bloqué");
		check(resumed >= ThrusterSoundTuning.RETRY_TICKS - 1 && resumed <= ThrusterSoundTuning.RETRY_TICKS + 2, "8. reprise au bout de "
			+ ThrusterSoundTuning.RETRY_TICKS + " ticks attendue, pas " + resumed);
		check(back.normalPlaying() && startsAfter - startsBefore == 1, "8. une reprise jouée : " + back + ", " + (startsAfter - startsBefore)
			+ " démarrage(s)");
		check(back.normalVolume() <= 1.25 * step * back.normalTarget(), "8. la reprise doit entrer en fondu depuis 0 : normale " + back.normalVolume()
			+ ", visée " + back.normalTarget());
		stop(ship);
		context.waitTicks(40);
	}

	/** 9. Plafonds : six petits hydrogènes en rangée, à pleine poussée ; les 4 plus proches retenus, une boucle allouée (et vivante) chacun. */
	private static void caps(ClientGameTestContext context, TestServerContext server, boolean engine, List<Integer> driven) {
		int[] ships = new int[6];
		Vec3[] mouths = new Vec3[6];
		for (int i = 0; i < ships.length; i++) {
			BlockPos origin = ROW.offset(ROW_STEP * i, 0, 0);
			ships[i] = walledShip(server, Level.OVERWORLD, ThrusterEffectsClientGameTest.Kind.HYDROGEN, 1, origin, ship -> {
			});
			mouths[i] = mouthCenter(origin, ModBlocks.HYDROGEN_THRUSTER, SMALL_MAIN);
			driven.add(ships[i]);
		}
		Vec3 eye = mouths[0].add(-8.0, 2.0, 6.0);
		look(server, Level.OVERWORLD, eye, mouths[1]);
		context.waitTicks(20);
		for (int id : ships) {
			drive(id, FULL);
		}
		context.waitTicks(30);
		int maxLoops = 0;
		int maxSelected = 0;
		int[] selected = new int[0];
		for (int tick = 0; tick < 20; tick++) {
			context.waitTick();
			selected = context.computeOnClient(minecraft -> ThrusterSounds.selectedShips());
			maxSelected = Math.max(maxSelected, selected.length);
			maxLoops = Math.max(maxLoops, loops(context));
		}
		int allocated = context.computeOnClient(minecraft -> ThrusterSounds.allocatedLoops());
		int live = loops(context);
		int[] sorted = selected.clone();
		Arrays.sort(sorted);
		int[] nearest = Arrays.copyOf(ships, ThrusterSoundTuning.MAX_SHIPS);
		Arrays.sort(nearest);
		StringBuilder distances = new StringBuilder();
		for (Vec3 mouth : mouths) {
			distances.append(String.format(Locale.ROOT, " %.1f", mouth.distanceTo(eye)));
		}
		SpaceCraft.LOGGER.info("{} 9. plafonds : vaisseaux {} à{} blocs ; retenus {} ; au plus {} retenus et {} boucles sur 20 ticks ; {} allouées, {} "
			+ "vivantes ; {}", TAG, Arrays.toString(ships), distances, Arrays.toString(selected), maxSelected, maxLoops, allocated, live,
			channels(context));
		check(maxSelected == ThrusterSoundTuning.MAX_SHIPS, "9. " + maxSelected + " vaisseaux retenus au plus, " + ThrusterSoundTuning.MAX_SHIPS
			+ " attendus");
		check(Arrays.equals(sorted, nearest), "9. retenus " + Arrays.toString(selected) + " au lieu des 4 plus proches " + Arrays.toString(nearest));
		check(allocated == ThrusterSoundTuning.MAX_SHIPS, "9. une boucle allouée par vaisseau retenu : " + allocated);
		if (engine) {
			check(live == ThrusterSoundTuning.MAX_SHIPS && maxLoops == ThrusterSoundTuning.MAX_SHIPS, "9. moteur chargé : une boucle vivante par "
				+ "vaisseau retenu, " + live + " (au plus " + maxLoops + ")");
		}
	}

	/** 10. Coût : 30 petits hydrogènes et le vaisseau de 64 propulseurs poussent ; tick moyen du mixeur journalisé, sous 0,2 ms. */
	private static void cost(ClientGameTestContext context, TestServerContext server, boolean engine, List<Integer> driven) {
		List<Integer> fleet = new ArrayList<>();
		for (int i = 0; i < 6; i++) {
			for (int j = 0; j < 5; j++) {
				fleet.add(walledShip(server, Level.OVERWORLD, ThrusterEffectsClientGameTest.Kind.HYDROGEN, 1, FLEET.offset(8 * i, 0, 12 * j), ship -> {
				}));
			}
		}
		ShipBlockStorage storage = testShip(ThrusterEffectsClientGameTest.Kind.MIXED, 8);
		// Batteries en plus (32 ioniques × 0,45 MW) dans la coque, devant les colonnes ioniques (comme le test des effets).
		for (int x = 0; x < 8; x += 2) {
			for (int y = 1; y < 5; y++) {
				storage.setBlockState(new BlockPos(x, y, 1), ModBlocks.BATTERY.defaultBlockState());
			}
		}
		wall(server, Level.OVERWORLD, BIG, 8, 10);
		fleet.add(spawn(server, Level.OVERWORLD, storage, BIG, ship -> {
		}));
		driven.addAll(fleet);
		look(server, Level.OVERWORLD, new Vec3(FLEET.getX() + 20.0, FLEET.getY() + 8.0, FLEET.getZ() + 30.0),
			new Vec3(FLEET.getX() + 20.0, FLEET.getY(), FLEET.getZ() + 24.0));
		context.waitTicks(20);
		for (int id : fleet) {
			drive(id, FULL);
		}
		context.waitTicks(40);
		// Chauffe (compilation à la volée) : 100 ticks mesurés à part et journalisés, puis 200 ticks mesurés.
		context.runOnClient(minecraft -> {
			ThrusterSounds.resetStats();
			ClientThrust.resetStats();
		});
		int maxLoops = 0;
		int maxSelected = 0;
		double warm = 0.0;
		for (int tick = 0; tick < 300; tick++) {
			if (tick == 100) {
				warm = context.computeOnClient(minecraft -> ThrusterSounds.meanTickNanos());
				context.runOnClient(minecraft -> {
					ThrusterSounds.resetStats();
					ClientThrust.resetStats();
				});
			}
			context.waitTick();
			if (tick % 10 == 0) {
				maxLoops = Math.max(maxLoops, loops(context));
				maxSelected = Math.max(maxSelected, context.computeOnClient(minecraft -> ThrusterSounds.selectedShips().length));
			}
		}
		double mean = context.computeOnClient(minecraft -> ThrusterSounds.meanTickNanos());
		double thrust = context.computeOnClient(minecraft -> ClientThrust.meanTickNanos());
		int live = loops(context);
		int held = context.computeOnClient(minecraft -> ThrusterSounds.heldLoops());
		int tracked = context.computeOnClient(minecraft -> ShipManager.get(minecraft.level).size());
		int big = fleet.getLast();
		double bigIntensity = intensity(context, big, ThrusterType.HYDROGEN);
		SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "%s 10. coût : %d vaisseaux qui poussent (gros : hydrogène %.2f), %d vaisseaux au client ; tick "
			+ "moyen du mixeur %.1f µs sur 200 ticks (%.1f µs sur les 100 de chauffe ; seuil %.0f µs ; ClientThrust %.1f µs) ; au plus %d retenus "
			+ "et %d boucles ; %d vivantes, %d tenues par le moteur ; %s", TAG, fleet.size(), bigIntensity, tracked, mean / 1000.0, warm / 1000.0,
			COST_LIMIT_NANOS / 1000.0, thrust / 1000.0, maxSelected, maxLoops, live, held, channels(context)));
		check(mean < COST_LIMIT_NANOS, String.format(Locale.ROOT, "10. tick moyen du mixeur %.1f µs (seuil %.0f µs ; relancer avant d'enquêter : "
			+ "harnais sous charge)", mean / 1000.0, COST_LIMIT_NANOS / 1000.0));
		if (engine) {
			check(held == live, "10. moteur chargé : le moteur doit tenir les " + live + " instances du mixeur, il en tient " + held);
		}
	}

	// --- Espace -------------------------------------------------------------------------------------------------

	private static void space(ClientGameTestContext context, TestServerContext server, boolean engine, List<Integer> driven) {
		server.runCommand("spacecraft space @a");
		context.waitFor(minecraft -> minecraft.level != null && minecraft.level.dimension() == SpaceDimensions.SPACE, 600);
		context.waitTicks(40);
		server.runCommand("gamemode spectator @a");
		ResourceKey<Level> space = SpaceDimensions.SPACE;
		Vec3 arrival = context.computeOnClient(minecraft -> minecraft.player.position());
		BlockPos base = BlockPos.containing(arrival).offset(16, -6, 16);
		int ion = walledShip(server, space, ThrusterEffectsClientGameTest.Kind.ION, 1, base, ship -> {
		});
		int own = walledShip(server, space, ThrusterEffectsClientGameTest.Kind.HYDROGEN, 1, base.offset(10, 0, 0), ship -> {
		});
		driven.addAll(List.of(ion, own));
		context.waitTicks(20);

		// 11. Vaisseau étranger dans le vide.
		Vec3 ionMouth = mouthCenter(base, ModBlocks.ION_THRUSTER, SMALL_MAIN);
		look(server, space, ionMouth.add(SIDE.scale(10.0)), ionMouth);
		context.waitTicks(10);
		drive(ion, FULL);
		context.waitTicks(25);
		double ionIntensity = intensity(context, ion, ThrusterType.ION);
		ThrusterSounds.VoiceSnapshot foreign = voice(context, ion, ThrusterType.ION, false);
		SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "%s 11. espace, étranger : intensité %.3f ; voix %s", TAG, ionIntensity, foreign));
		check(ionIntensity > 0.5, "11. l'ionique doit pousser dans l'espace : " + ionIntensity);
		check(foreign != null && !foreign.normalActive() && !foreign.hullActive() && foreign.normalVolume() == 0.0 && foreign.hullVolume() == 0.0
			&& !foreign.selected(), "11. vaisseau étranger dans le vide : ni instance ni volume attendus, " + foreign);

		// 12. À bord : assis au poste d'un vaisseau qui pousse (commande du pilote : la touche avant).
		seat(context, server, space, own, "12.");
		context.getInput().holdKey(options -> options.keyUp);
		try {
			context.waitTicks(25);
			ThrusterSounds.VoiceSnapshot aboard = voice(context, own, ThrusterType.HYDROGEN, false);
			ThrusterSounds.VoiceSnapshot neighbour = voice(context, ion, ThrusterType.ION, false);
			double ownIntensity = intensity(context, own, ThrusterType.HYDROGEN);
			SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "%s 12. à bord : intensité %.3f ; voix %s ; voisin %s ; %s", TAG, ownIntensity, aboard,
				neighbour, channels(context)));
			check(ownIntensity > 0.5, "12. le vaisseau du joueur doit pousser : " + ownIntensity);
			check(aboard != null && aboard.own() && aboard.gateOn() && aboard.hullVolume() > 0.0 && aboard.normalVolume() == 0.0,
				"12. à bord dans le vide : coque audible, normale nulle attendues, " + aboard);
			check(neighbour != null && !neighbour.normalActive() && !neighbour.hullActive() && neighbour.normalVolume() == 0.0
				&& neighbour.hullVolume() == 0.0, "12. le voisin étranger doit rester muet : " + neighbour);
			if (engine) {
				check(aboard.hullActive() && aboard.normalActive(), "12. moteur chargé : paire normale et coque attendue, " + aboard);
				check(aboard.hullPlaying() && aboard.hullRelative(), "12. moteur chargé : coque jouée, relative en (0, 0, 0), " + aboard);
			}
			// Le pilote de test garde la poussée quand le joueur quittera le poste.
			drive(own, FULL);
		} finally {
			context.getInput().releaseKey(options -> options.keyUp);
		}
		dismount(context);

		// 13. À bord → étranger, dans le vide : le joueur quitte le vaisseau, qui pousse toujours.
		Vec3 ownMouth = mouthCenter(base.offset(10, 0, 0), ModBlocks.HYDROGEN_THRUSTER, SMALL_MAIN);
		server.runCommand("gamemode spectator @a");
		look(server, space, ownMouth.add(SIDE.scale(10.0)), ownMouth);
		int lostAt = -1;
		int hullGoneAt = -1;
		double hullAtLoss = Double.NaN;
		ThrusterSounds.VoiceSnapshot left = null;
		for (int tick = 1; tick <= 60; tick++) {
			context.waitTick();
			left = present(context, own, ThrusterType.HYDROGEN, false, "13. tick " + tick);
			if (lostAt < 0 && !left.own()) {
				lostAt = tick;
				hullAtLoss = left.hullVolume();
			}
			if (hullGoneAt < 0 && lostAt > 0 && !left.hullActive()) {
				hullGoneAt = tick;
			}
		}
		double leftIntensity = intensity(context, own, ThrusterType.HYDROGEN);
		SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "%s 13. à bord → étranger dans le vide : intensité %.3f ; étranger au tick %d (coque %.4f), "
			+ "coque relâchée au tick %d ; au bout de 60 ticks %s", TAG, leftIntensity, lostAt, hullAtLoss, hullGoneAt, left));
		check(leftIntensity > 0.5, "13. le vaisseau quitté doit pousser encore : " + leftIntensity);
		check(lostAt > 0 && lostAt <= ThrusterSoundTuning.OWN_HOLD_TICKS + 20, "13. le vaisseau doit redevenir étranger après la tenue : " + lostAt);
		check(!left.own() && !left.normalActive() && !left.hullActive() && left.normalVolume() == 0.0 && left.hullVolume() == 0.0,
			"13. étranger dans le vide : ni instance ni volume au bout de 60 ticks, " + left);
		if (engine) {
			check(hullGoneAt > 0 && hullGoneAt - lostAt <= 20, "13. moteur chargé : coque relâchée en 20 ticks après l'appartenance perdue : "
				+ lostAt + " → " + hullGoneAt);
		}

		// 14. Pilote rapide.
		fastPilot(context, server, space, own);
		stop(ion);
	}

	/**
	 * 14. Pilote rapide : assis, prédiction coupée (pose du serveur), amortisseurs coupés, vitesse imposée à chaque tick. Le point
	 * d'écoute à bord est porté par la pose de mi-tick, comme le barycentre : {@code B − L}, dans le repère du vaisseau, garde sa
	 * valeur au repos (sans ce report, il porterait de 0,5 à 1,5 tick de déplacement, soit 2,5 à 7,5 blocs). L'écart à la caméra de
	 * la dernière image (que vanilla donne à OpenAL) est journalisé.
	 */
	private static void fastPilot(ClientGameTestContext context, TestServerContext server, ResourceKey<Level> space, int own) {
		seat(context, server, space, own, "14.");
		context.runOnClient(minecraft -> ClientShipPrediction.setEnabled(false));
		context.getInput().holdKey(options -> options.keyUp);
		try {
			context.waitTicks(25);
			double[] rest = new double[6];
			int samples = 0;
			for (int tick = 0; tick < 5; tick++) {
				context.waitTick();
				double[] o = offsets(context, own);
				check(o != null, "14. voix du vaisseau piloté absente au repos");
				for (int i = 0; i < 6; i++) {
					rest[i] += o[3 + i];
				}
				samples++;
			}
			for (int i = 0; i < 6; i++) {
				rest[i] /= samples;
			}
			server.runOnServer(s -> ((ShipEntity) s.getLevel(space).getEntity(own)).control().setDampeners(false));
			double maxListener = 0.0;
			double maxCamera = 0.0;
			double minSpeed = Double.POSITIVE_INFINITY;
			double[] previous = null;
			int fast = 0;
			for (int tick = 0; tick < FAST_TICKS; tick++) {
				server.runOnServer(s -> ((ShipEntity) s.getLevel(space).getEntity(own)).setVelocity(new Vector3d(FAST_SPEED, 0.0, 0.0)));
				context.waitTick();
				double[] o = offsets(context, own);
				check(o != null, "14. voix du vaisseau piloté absente à " + tick + " ticks");
				if (previous != null) {
					double speed = Math.sqrt(sq(o[0] - previous[0]) + sq(o[1] - previous[1]) + sq(o[2] - previous[2])) / DT;
					if (speed > FAST_MIN_SPEED) {
						fast++;
						minSpeed = Math.min(minSpeed, speed);
						maxListener = Math.max(maxListener, Math.sqrt(sq(o[3] - rest[0]) + sq(o[4] - rest[1]) + sq(o[5] - rest[2])));
						maxCamera = Math.max(maxCamera, Math.sqrt(sq(o[6] - rest[3]) + sq(o[7] - rest[4]) + sq(o[8] - rest[5])));
					}
				}
				previous = o;
			}
			SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "%s 14. pilote rapide : %d ticks au-dessus de %.0f m/s (au moins %.1f m/s) ; écart de B − L "
				+ "au repos %.3f bloc au plus (seuil %.1f) ; écart de B − caméra de la dernière image %.3f bloc au plus", TAG, fast, FAST_MIN_SPEED,
				minSpeed, maxListener, FAST_MAX_DEVIATION, maxCamera));
			check(fast >= FAST_TICKS / 2, "14. le vaisseau doit aller vite : " + fast + " ticks au-dessus de " + FAST_MIN_SPEED + " m/s");
			check(maxListener < FAST_MAX_DEVIATION, "14. B − L doit garder sa valeur au repos : écart " + maxListener + " bloc");
		} finally {
			context.getInput().releaseKey(options -> options.keyUp);
			server.runOnServer(s -> ((ShipEntity) s.getLevel(space).getEntity(own)).setVelocity(new Vector3d()));
			context.runOnClient(minecraft -> ClientShipPrediction.setEnabled(true));
		}
		stop(own);
		dismount(context);
		server.runCommand("gamemode spectator @a");
	}

	// --- Outils -------------------------------------------------------------------------------------------------

	/** Joueur en créatif, assis au premier poste du vaisseau. */
	private static void seat(ClientGameTestContext context, TestServerContext server, ResourceKey<Level> dimension, int shipId, String step) {
		server.runCommand("gamemode creative @a");
		context.waitTicks(5);
		server.runOnServer(s -> {
			ShipEntity ship = (ShipEntity) s.getLevel(dimension).getEntity(shipId);
			ServerPlayer player = s.getPlayerList().getPlayers().getFirst();
			if (ship.trySeat(player, ship.seats().firstCockpit()) != InteractionResult.SUCCESS) {
				throw new AssertionError(step + " le joueur doit s'asseoir au poste");
			}
		});
		context.waitTicks(20);
	}

	private static void dismount(ClientGameTestContext context) {
		context.getInput().holdKey(options -> options.keyShift);
		context.waitTicks(3);
		context.getInput().releaseKey(options -> options.keyShift);
		context.waitTicks(5);
	}

	/**
	 * Vaisseau piloté : {@code B} (monde), puis {@code B − L} et {@code B − caméra}, dans le repère du vaisseau à la pose de mi-tick
	 * (celle du mixeur : les poses n'avancent qu'au tick). Null si la voix ou l'état client manque.
	 */
	private static double[] offsets(ClientGameTestContext context, int shipId) {
		return context.computeOnClient(minecraft -> {
			ThrusterSounds.VoiceSnapshot voice = ThrusterSounds.voice(shipId, ThrusterType.HYDROGEN, false);
			if (voice == null || !(minecraft.level.getEntity(shipId) instanceof ShipEntity ship)
				|| !(ship.getClientExtension() instanceof ClientShipState state)) {
				return null;
			}
			ShipTransform pose = state.renderTransform(0.5F);
			Vec3 barycenter = new Vec3(voice.worldX(), voice.worldY(), voice.worldZ());
			Vec3 listener = pose.toLocalDir(barycenter.subtract(voice.listenerX(), voice.listenerY(), voice.listenerZ()));
			Vec3 camera = pose.toLocalDir(barycenter.subtract(minecraft.gameRenderer.mainCamera().position()));
			return new double[] {barycenter.x, barycenter.y, barycenter.z, listener.x, listener.y, listener.z, camera.x, camera.y, camera.z};
		});
	}

	/**
	 * Volume normal que donnent les lois (§4.3) à une voix étrangère dans l'air (poids 1) : lissage depuis 0, à partir du premier tick
	 * où S est positif, des cibles {@code V(S) × g(d, R(S))} des S et distances observés.
	 */
	private static double lawNormal(ThrusterType type, List<ThrusterSounds.VoiceSnapshot> series) {
		double volume = 0.0;
		boolean started = false;
		for (ThrusterSounds.VoiceSnapshot snapshot : series) {
			started |= snapshot.sum() > 0.0;
			if (started) {
				double target = ThrusterSoundLaws.normalVolume(ThrusterSoundLaws.volume(type, snapshot.sum()),
					ThrusterSoundLaws.distanceGain(snapshot.distance(), ThrusterSoundLaws.range(type, snapshot.sum())), 1.0);
				volume = ThrusterSoundLaws.smooth(volume, target, ThrusterSoundTuning.VOICE_TAU, DT);
			}
		}
		return volume;
	}

	/** Voix du mixeur au dernier tick, ou null. */
	private static ThrusterSounds.VoiceSnapshot voice(ClientGameTestContext context, int shipId, ThrusterType type, boolean large) {
		return context.computeOnClient(minecraft -> ThrusterSounds.voice(shipId, type, large));
	}

	/** Voix du mixeur au dernier tick ; échoue, avec {@code what}, si le vaisseau n'est pas suivi ou n'a pas cette voix. */
	private static ThrusterSounds.VoiceSnapshot present(ClientGameTestContext context, int shipId, ThrusterType type, boolean large, String what) {
		ThrusterSounds.VoiceSnapshot snapshot = voice(context, shipId, type, large);
		check(snapshot != null, what + " : pas de voix " + type + (large ? " (gros)" : " (petit)") + " pour le vaisseau " + shipId);
		return snapshot;
	}

	/** Instances de la voix : normale, coque, ancienne normale d'un recalage. */
	private static int instances(ThrusterSounds.VoiceSnapshot voice) {
		return (voice.normalActive() ? 1 : 0) + (voice.hullActive() ? 1 : 0) + (voice.resyncing() ? 1 : 0);
	}

	private static int loops(ClientGameTestContext context) {
		return context.computeOnClient(minecraft -> ThrusterSounds.loopInstances());
	}

	/** Attend le premier tick client où la cible de poussée du vaisseau devient non nulle ({@code lit}) ou nulle ; renvoie ce tick. */
	private static int waitTarget(ClientGameTestContext context, int shipId, boolean lit, int limit) {
		for (int tick = 1; tick <= limit; tick++) {
			context.waitTick();
			boolean now = context.computeOnClient(minecraft -> {
				ClientThrust.Ship thrust = ClientThrust.of(shipId);
				return thrust != null && thrust.targetMax() > 0.0;
			});
			if (now == lit) {
				return tick;
			}
		}
		throw new AssertionError("cible de poussée du vaisseau " + shipId + " toujours " + (lit ? "nulle" : "non nulle") + " après " + limit
			+ " ticks");
	}

	/** Centre moyen des bouches (monde) d'un propulseur de case principale {@code main} d'un vaisseau d'essai posé en {@code origin}. */
	private static Vec3 mouthCenter(BlockPos origin, Block block, BlockPos main) {
		List<ThrusterAnchors.Mouth> mouths = anchors(block, main).mouths();
		if (mouths.size() == 1) {
			return mouth(origin, block, main);
		}
		double x = 0.0;
		double y = 0.0;
		double z = 0.0;
		for (ThrusterAnchors.Mouth mouth : mouths) {
			x += mouth.x();
			y += mouth.y();
			z += mouth.z();
		}
		return new Vec3(origin.getX() + x / mouths.size(), origin.getY() + y / mouths.size(), origin.getZ() + z / mouths.size());
	}

	/** Angle (degrés) entre deux directions. */
	private static double angle(Vec3 a, Vec3 b) {
		double cos = a.dot(b) / (a.length() * b.length());
		return Math.toDegrees(Math.acos(Math.clamp(cos, -1.0, 1.0)));
	}

	private static double sq(double v) {
		return v * v;
	}

	/** Canaux statiques maximaux de {@code getChannelDebugString()} (« Sounds: x/247 + y/8 »), 0 sans pool (ou format inconnu). */
	static int staticChannels(String debug) {
		Matcher matcher = CHANNELS.matcher(debug);
		return matcher.find() ? Integer.parseInt(matcher.group(2)) : 0;
	}

	private static String channels(ClientGameTestContext context) {
		return context.computeOnClient(minecraft -> minecraft.getSoundManager().getChannelDebugString());
	}
}
