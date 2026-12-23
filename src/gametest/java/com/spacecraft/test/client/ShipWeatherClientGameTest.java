package com.spacecraft.test.client;

import com.spacecraft.SpaceCraft;
import com.spacecraft.client.ship.ClientShipState;
import com.spacecraft.client.weather.ClientRainShelter;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.ShipSettings;
import com.spacecraft.ship.math.ShipTransform;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.ship.weather.ShipRainColumns;
import com.spacecraft.test.PerfShips;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.WeatherEffectRenderer;
import net.minecraft.client.renderer.state.level.WeatherRenderState;
import net.minecraft.client.sounds.SoundEventListener;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.util.Mth;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.joml.Vector3d;

/**
 * La pluie s'arrête sous les vaisseaux, côté client (chantier « weather », mixins M19 {@code WeatherEffectRenderer#extractRenderState}
 * et M20 {@code ClientLevel#tickWeatherEffects}). Cabine fermée de 7 × 5 × 7 (fenêtre au sud) à 20 blocs au-dessus du monde plat,
 * gravité des vaisseaux coupée, pluie à fond, rayon de la météo 10 :
 * <ul>
 *   <li>dans la cabine : aucune colonne de pluie dessinée sous le toit (échantillons tous les 0,25 bloc sur la verticale du centre de
 *       chaque colonne, contre une référence indépendante qui lit les cases du vaisseau à la pose de rendu) ; les colonnes hors du
 *       vaisseau gardent le bas de vanilla ; aucune éclaboussure dans la cabine ; une colonne remontée par image pour chacune des 49
 *       colonnes de la cabine (compteur) ; le son est celui de la pluie au-dessus de soi, jamais celui de la pluie autour. Ce dernier
 *       point ne vaut que pour une cabine en hauteur : le sol, 20 blocs plus bas, est hors de portée des éclaboussures (± 10 blocs) ;
 *       près du sol, vanilla peut encore placer le son sur une éclaboussure du sol et jouer celui de la pluie autour ;</li>
 *   <li>au sol sous le vaisseau : aucune éclaboussure sous son empreinte, toujours dehors ;</li>
 *   <li>en vol à 20 m/s en tournant à 0,5 rad/s, puis incliné de 30° : mêmes contrôles du rendu à chaque tick, à la fraction d'image
 *       réelle et à mi-tick, caméra au centre de la cabine à la pose de rendu ;</li>
 *   <li>coût : extraction d'une image et météo d'un tick dans la cabine ; image sous un vaisseau de 5 000 blocs (441 colonnes
 *       remontées par image, compteur).</li>
 * </ul>
 * Captures {@code weather_01} à {@code weather_04}.
 */
public class ShipWeatherClientGameTest implements FabricClientGameTest {
	/** Première case d'air au-dessus du monde plat. */
	private static final int GROUND = -60;
	/** Plancher de la cabine ; toit à {@code FLOOR + 4}. */
	private static final int FLOOR = -40;
	private static final int SIZE = 7;
	private static final int HEIGHT = 5;
	private static final int RADIUS = 10;
	/** Œil au centre de la cabine, en coordonnées locales du stockage (pieds sur le plancher, y = 1). */
	private static final Vec3 EYE_LOCAL = new Vec3(3.5, 2.62, 3.5);
	private static final int FLIGHT_TICKS = 30;
	/** Budgets (ms, médianes) : extraction d'une image et météo d'un tick dans la cabine ; image sous la coque de 5 000 blocs. */
	private static final double FRAME_MS = 0.1;
	private static final double TICK_MS = 0.05;
	private static final double HULL_FRAME_MS = 0.3;

	@Override
	public void runTest(ClientGameTestContext context) {
		if (!ClientTestFilter.enabled(this)) {
			return;
		}
		boolean gravity = ShipSettings.gravityEnabled;
		int radius = context.computeOnClient(minecraft -> minecraft.options.weatherRadius().get());
		ShipSettings.gravityEnabled = false;
		try {
			run(context);
		} finally {
			ShipSettings.gravityEnabled = gravity;
			context.runOnClient(minecraft -> {
				minecraft.options.weatherRadius().set(radius);
				ClientRainShelter.probeKeptParticles(null);
				HudVisibility.hide(minecraft, false);
			});
		}
	}

	private void run(ClientGameTestContext context) {
		context.runOnClient(minecraft -> {
			HudVisibility.hide(minecraft, true);
			minecraft.options.weatherRadius().set(RADIUS);
		});
		try (TestSingleplayerContext world = context.worldBuilder().create()) {
			TestServerContext server = world.getServer();
			world.getConnection().waitForChunksRender();
			server.runCommand("time set noon");
			server.runCommand("gamerule advance_time false");
			server.runCommand("gamerule advance_weather false");
			server.runCommand("gamemode spectator @a");
			server.runCommand("weather rain");
			context.waitTicks(2);
			// Pluie à fond tout de suite : 0,995 puis 1 au tick suivant, que le serveur diffuse (il ne diffuse qu'un changement).
			server.runOnServer(s -> s.overworld().setRainLevel(0.995F));
			UUID cabin = server.computeOnServer(s -> spawn(s.overworld(), cabin(), new BlockPos(-3, FLOOR, -3)).getUUID());
			server.runCommand(String.format(Locale.ROOT, "tp @a 0.5 %d 0.5 0 10", FLOOR + 1));
			context.waitTicks(20);
			world.getConnection().waitForChunksRender();
			float rain = context.computeOnClient(minecraft -> minecraft.level.getRainLevel(1.0F));
			if (rain < 1.0F) {
				throw new AssertionError("pluie du client à " + rain + " au lieu de 1");
			}

			insideTheCabin(context, cabin);
			underTheShip(context, server, cabin);
			inFlight(context, server, cabin);
			server.runOnServer(s -> {
				ShipEntity ship = (ShipEntity) s.overworld().getEntity(cabin);
				if (ship != null) {
					ship.discard();
				}
			});
			hullCost(context, server);
		}
	}

	// --- Phases ----------------------------------------------------------------------------------------------------------------

	/** Caméra au centre de la cabine immobile : rendu, son, éclaboussures, coût. */
	private static void insideTheCabin(ClientGameTestContext context, UUID cabin) {
		List<String> sounds = new ArrayList<>();
		SoundEventListener listener = (sound, events, range) -> {
			String id = sound.getIdentifier().toString();
			if (id.equals(SoundEvents.WEATHER_RAIN.location().toString()) || id.equals(SoundEvents.WEATHER_RAIN_ABOVE.location().toString())) {
				sounds.add(id);
			}
		};
		List<Vec3> kept = new ArrayList<>();
		long[] before = context.computeOnClient(minecraft -> {
			minecraft.getSoundManager().addListener(listener);
			ClientRainShelter.probeKeptParticles(kept);
			return new long[] {ClientRainShelter.columnsRaised(), ClientRainShelter.particlesSuppressed(), ClientRainShelter.cellsRaised()};
		});
		context.waitTicks(100);
		String render = context.computeOnClient(minecraft -> {
			minecraft.getSoundManager().removeListener(listener);
			ClientRainShelter.probeKeptParticles(null);
			ShipEntity ship = clientShip(minecraft, cabin);
			ClientShipState state = (ClientShipState) ship.getClientExtension();
			float partial = minecraft.getDeltaTracker().getGameTimeDeltaPartialTick(false);
			Vec3 eye = minecraft.gameRenderer.mainCamera().position();
			long raised = ClientRainShelter.columnsRaised();
			String check = checkColumns(minecraft, eye, partial, "cabine immobile");
			raised = ClientRainShelter.columnsRaised() - raised;
			return check + " ; " + raised + " colonnes remontées par l'image ; vaisseau à " + state.renderTransform(partial).position();
		});
		long[] after = context.computeOnClient(minecraft -> new long[] {ClientRainShelter.columnsRaised(), ClientRainShelter.particlesSuppressed(),
			ClientRainShelter.cellsRaised()});
		Shots.take(context, "weather_01_cabine");
		long above = sounds.stream().filter(id -> id.equals(SoundEvents.WEATHER_RAIN_ABOVE.location().toString())).count();
		long around = sounds.size() - above;
		long inside = kept.stream().filter(ShipWeatherClientGameTest::underCabin).count();
		log(String.format(Locale.ROOT, "cabine : %s ; 100 ticks : %d colonnes remontées par le rendu réel, %d cases de la carte des hauteurs, "
			+ "%d éclaboussures retirées, %d gardées (%d sous la cabine) ; sons : %d au-dessus, %d autour", render, after[0] - before[0],
			after[2] - before[2], after[1] - before[1], kept.size(), inside, above, around));
		expect(render.startsWith("ok (441 colonnes : 49 sur un vaisseau") && render.contains(" ; 49 colonnes remontées par l'image"),
			"rendu dans la cabine : " + render);
		expect(after[0] > before[0], "le rendu réel n'a remonté aucune colonne (M19 absent ?)");
		// Cabine à 20 blocs du sol : seules les éclaboussures du toit sont à portée (± 10 blocs), d'où « jamais autour » ; près du sol,
		// vanilla pourrait placer le son sur une éclaboussure du sol.
		expect(above > 0 && around == 0, "son dans une cabine en hauteur : " + above + " au-dessus, " + around
			+ " autour (attendu : au-dessus seulement)");
		expect(after[1] > before[1], "aucune éclaboussure retirée sur le toit (M20 absent ?)");
		expect(inside == 0, inside + " éclaboussures dans la cabine");

		// Coût : une image (M19) et un tick (M20) dans la cabine, médianes après chauffe.
		double[] cost = context.computeOnClient(minecraft -> {
			ClientLevel level = minecraft.level;
			Vec3 eye = minecraft.gameRenderer.mainCamera().position();
			double[] frame = frameCost(level, eye);
			return new double[] {frame[0], tickCost(level, eye), frame[1], frame[2]};
		});
		log(String.format(Locale.ROOT, "coût dans la cabine (médianes) : image %.4f ms (%d colonnes, %d à %d remontées), tick %.4f ms", cost[0],
			(2 * RADIUS + 1) * (2 * RADIUS + 1), (int) cost[2], (int) cost[3], cost[1]));
		expect(cost[2] == 49 && cost[3] == 49, "colonnes remontées par image dans la cabine : " + (int) cost[2] + " à " + (int) cost[3]
			+ " au lieu de 49");
		expect(cost[0] <= FRAME_MS, String.format(Locale.ROOT, "image dans la cabine : %.4f ms (budget %.2f)", cost[0], FRAME_MS));
		expect(cost[1] <= TICK_MS, String.format(Locale.ROOT, "tick dans la cabine : %.4f ms (budget %.2f)", cost[1], TICK_MS));
	}

	/** Caméra au sol sous le vaisseau : aucune éclaboussure sous son empreinte, toujours dehors ; rendu. */
	private static void underTheShip(ClientGameTestContext context, TestServerContext server, UUID cabin) {
		server.runCommand(String.format(Locale.ROOT, "tp @a 0.5 %d 0.5 0 -35", GROUND));
		context.waitTicks(10);
		List<Vec3> kept = new ArrayList<>();
		context.runOnClient(minecraft -> ClientRainShelter.probeKeptParticles(kept));
		context.waitTicks(60);
		String render = context.computeOnClient(minecraft -> {
			ClientRainShelter.probeKeptParticles(null);
			return checkColumns(minecraft, minecraft.gameRenderer.mainCamera().position(),
				minecraft.getDeltaTracker().getGameTimeDeltaPartialTick(false), "sous le vaisseau");
		});
		// Capture : regard vers le haut, le dessous du vaisseau et le trou dans la pluie qu'il fait.
		context.runOnClient(minecraft -> minecraft.player.setXRot(-75.0F));
		context.waitTicks(2);
		Shots.take(context, "weather_02_sous_le_vaisseau");
		long under = kept.stream().filter(ShipWeatherClientGameTest::underCabin).count();
		log(String.format(Locale.ROOT, "au sol sous le vaisseau : %s ; 60 ticks : %d éclaboussures gardées, %d sous l'empreinte", render,
			kept.size(), under));
		expect(render.startsWith("ok"), "rendu sous le vaisseau : " + render);
		expect(under == 0, under + " éclaboussures sous le vaisseau");
		expect(kept.size() > under, "aucune éclaboussure autour du vaisseau");
	}

	/**
	 * Vol à 20 m/s vers l'est en tournant à 0,5 rad/s, puis incliné de 30° en roulis : à chaque tick, rendu contrôlé à la fraction
	 * d'image réelle et à mi-tick, caméra au centre de la cabine à la pose de rendu.
	 */
	private static void inFlight(ClientGameTestContext context, TestServerContext server, UUID cabin) {
		// Spectateur au nord du trajet (x de −3 à 27), regard vers le sud.
		server.runCommand(String.format(Locale.ROOT, "tp @a 12.5 %d -24.5 0 0", FLOOR + 2));
		context.waitTicks(10);
		List<String> failures = new ArrayList<>();
		int[] checked = {0, 0};
		for (int phase = 0; phase < 2; phase++) {
			if (phase == 1) {
				server.runOnServer(s -> {
					ShipEntity ship = (ShipEntity) s.overworld().getEntity(cabin);
					ship.setPose(new Vector3d(ship.getTransform().position()).sub(FLIGHT_TICKS, 0.0, 0.0),
						new Quaterniond().rotateZ(Math.toRadians(30.0)));
				});
			}
			for (int tick = 0; tick < FLIGHT_TICKS; tick++) {
				server.runOnServer(s -> {
					ShipEntity ship = (ShipEntity) s.overworld().getEntity(cabin);
					ship.setVelocity(new Vector3d(20.0, 0.0, 0.0));
					ship.setAngularVelocity(new Vector3d(0.0, 0.5, 0.0));
				});
				context.waitTick();
				String what = (phase == 0 ? "en vol" : "en vol, incliné de 30°") + ", tick " + tick;
				String result = context.computeOnClient(minecraft -> {
					ShipEntity ship = clientShip(minecraft, cabin);
					ClientShipState state = (ClientShipState) ship.getClientExtension();
					float real = minecraft.getDeltaTracker().getGameTimeDeltaPartialTick(false);
					StringBuilder out = new StringBuilder();
					for (float partial : new float[] {real, 0.5F}) {
						Vec3 eye = state.renderTransform(partial).toWorld(EYE_LOCAL);
						String check = checkColumns(minecraft, eye, partial, what);
						if (!check.startsWith("ok")) {
							out.append(check).append(" ; ");
						}
					}
					return out.toString();
				});
				checked[phase]++;
				if (!result.isEmpty() && failures.size() < 5) {
					failures.add(result);
				}
				if (tick == FLIGHT_TICKS / 2) {
					Shots.take(context, phase == 0 ? "weather_03_en_vol" : "weather_04_en_vol_incline");
				}
			}
		}
		Vec3 end = context.computeOnClient(minecraft -> clientShip(minecraft, cabin).position());
		log(String.format(Locale.ROOT, "en vol : %d ticks droit, %d inclinés, deux extractions par tick ; vaisseau arrivé en %s ; échecs : %s",
			checked[0], checked[1], end, failures.isEmpty() ? "aucun" : failures));
		expect(failures.isEmpty(), "rendu en vol : " + failures);
	}

	/** Coût d'une image sous une coque de 5 000 blocs (24 × 12 × 32) qui couvre tout le carré des colonnes. */
	private static void hullCost(ClientGameTestContext context, TestServerContext server) {
		UUID hull = server.computeOnServer(s -> spawn(s.overworld(), PerfShips.hull5000(), new BlockPos(-12, FLOOR, -16)).getUUID());
		server.runCommand(String.format(Locale.ROOT, "tp @a 0.5 %d 0.5 0 -35", GROUND));
		context.waitTicks(20);
		double[] cost = context.computeOnClient(minecraft -> {
			ShipEntity ship = clientShip(minecraft, hull);
			Vec3 eye = minecraft.gameRenderer.mainCamera().position();
			double[] frame = frameCost(minecraft.level, eye);
			return new double[] {frame[0], ship.getStorage().blockCount(), frame[1], frame[2]};
		});
		// La coque couvre tout le carré des colonnes, son toit au-dessus de leur haut : aucune pluie dessinée.
		String render = context.computeOnClient(minecraft -> checkColumns(minecraft, minecraft.gameRenderer.mainCamera().position(),
			minecraft.getDeltaTracker().getGameTimeDeltaPartialTick(false), "sous la coque", false));
		log(String.format(Locale.ROOT, "coût sous une coque de %d blocs (médiane) : image %.4f ms (%d à %d colonnes remontées) ; rendu : %s",
			(int) cost[1], cost[0], (int) cost[2], (int) cost[3], render));
		expect(cost[2] == 441 && cost[3] == 441, "colonnes remontées par image sous la coque : " + (int) cost[2] + " à " + (int) cost[3]
			+ " au lieu de 441");
		expect(render.startsWith("ok (0 colonnes"), "rendu sous la coque : " + render);
		expect(cost[0] <= HULL_FRAME_MS, String.format(Locale.ROOT, "image sous la coque : %.4f ms (budget %.2f)", cost[0], HULL_FRAME_MS));
		server.runOnServer(s -> {
			ShipEntity ship = (ShipEntity) s.overworld().getEntity(hull);
			if (ship != null) {
				ship.discard();
			}
		});
	}

	// --- Référence du rendu ------------------------------------------------------------------------------------------------------

	/**
	 * Extrait les colonnes de pluie (vanilla et M19) pour {@code camera} à la fraction {@code partial}, puis les compare à une
	 * référence indépendante de {@code ShipRainColumns} : pour chaque case du vaisseau qui arrête la pluie, l'intervalle exact où la
	 * verticale du centre de la colonne la traverse (méthode des plans, en local, à la pose de rendu). Avec {@code toit} le plus haut
	 * point de ces traversées au-dessus du bas de vanilla :
	 * <ul>
	 *   <li>aucun échantillon dessiné (tous les 0,25 bloc) sous le toit n'est hors des cases (pas de pluie sous un toit) ;</li>
	 *   <li>une colonne sans toit garde le bas de vanilla ;</li>
	 *   <li>sinon, le bas est au plus à un bloc au-dessus du toit (pluie jusqu'au toit).</li>
	 * </ul>
	 * Rend « ok (…) » ou la première erreur.
	 */
	private static String checkColumns(Minecraft minecraft, Vec3 camera, float partial, String what) {
		return checkColumns(minecraft, camera, partial, what, true);
	}

	/** {@link #checkColumns(Minecraft, Vec3, float, String)} ; {@code requireOpen} : au moins une colonne hors des vaisseaux. */
	private static String checkColumns(Minecraft minecraft, Vec3 camera, float partial, String what, boolean requireOpen) {
		ClientLevel level = minecraft.level;
		WeatherRenderState state = new WeatherRenderState();
		minecraft.levelRenderer.weatherEffectRenderer().extractRenderState(level, partial, camera, state);
		List<ShipTransform> poses = new ArrayList<>();
		List<int[]> cells = new ArrayList<>();
		for (ShipEntity ship : ShipManager.get(level).ships()) {
			poses.add(ship.getClientExtension() instanceof ClientShipState client ? client.renderTransform(partial) : ship.getTransform());
			List<Integer> blocking = new ArrayList<>();
			ship.getStorage().forEachBlock((x, y, z, block) -> {
				if (ShipRainColumns.blocksRain(block)) {
					blocking.add(x);
					blocking.add(y);
					blocking.add(z);
				}
			});
			cells.add(blocking.stream().mapToInt(Integer::intValue).toArray());
		}
		int camY = Mth.floor(camera.y);
		int overShips = 0;
		int open = 0;
		List<double[]> crossings = new ArrayList<>();
		for (WeatherEffectRenderer.ColumnInstance column : state.rainColumns) {
			double cx = column.x() + 0.5;
			double cz = column.z() + 0.5;
			int vanilla = Math.max(camY - state.radius, level.getHeight(Heightmap.Types.MOTION_BLOCKING, column.x(), column.z()));
			crossings.clear();
			double roof = Double.NEGATIVE_INFINITY;
			for (int i = 0; i < poses.size(); i++) {
				crossings(poses.get(i), cells.get(i), cx, cz, crossings);
			}
			for (double[] crossing : crossings) {
				if (crossing[1] > vanilla) {
					roof = Math.max(roof, crossing[1]);
				}
			}
			if (roof == Double.NEGATIVE_INFINITY) {
				open++;
				if (column.bottomY() != vanilla) {
					return String.format(Locale.ROOT, "%s : colonne (%d, %d) hors des vaisseaux coupée en %d au lieu de %d", what, column.x(),
						column.z(), column.bottomY(), vanilla);
				}
				continue;
			}
			overShips++;
			for (double y = column.bottomY() + 0.125; y < column.topY() && y < roof; y += 0.25) {
				if (!inside(crossings, y)) {
					return String.format(Locale.ROOT, "%s : pluie sous le toit en (%.1f ; %.3f ; %.1f), toit à %.3f, colonne %d à %d", what, cx, y,
						cz, roof, column.bottomY(), column.topY());
				}
			}
			if (column.bottomY() > roof + 1.0) {
				return String.format(Locale.ROOT, "%s : colonne (%d, %d) arrêtée en %d, à plus d'un bloc au-dessus du toit (%.3f)", what, column.x(),
					column.z(), column.bottomY(), roof);
			}
		}
		if (requireOpen && open == 0) {
			return what + " : aucune colonne hors des vaisseaux";
		}
		return String.format(Locale.ROOT, "ok (%d colonnes : %d sur un vaisseau, %d dehors)", state.rainColumns.size(), overShips, open);
	}

	/**
	 * Intervalles {@code [yMin, yMax]} (monde) où la verticale {@code (cx, cz)} traverse les cases {@code cells} (x, y, z à la suite,
	 * locales) du vaisseau à la pose {@code pose} : en local, la verticale est {@code A + y·D} ; intersection des trois plans de chaque
	 * case.
	 */
	private static void crossings(ShipTransform pose, int[] cells, double cx, double cz, List<double[]> out) {
		Vector3d a = pose.worldToLocal(cx, 0.0, cz, new Vector3d());
		Vector3d d = pose.worldToLocal(cx, 1.0, cz, new Vector3d()).sub(a);
		for (int i = 0; i < cells.length; i += 3) {
			double lo = Double.NEGATIVE_INFINITY;
			double hi = Double.POSITIVE_INFINITY;
			for (int axis = 0; axis < 3 && lo < hi; axis++) {
				double origin = a.get(axis);
				double slope = d.get(axis);
				double min = cells[i + axis];
				double max = min + 1.0;
				if (Math.abs(slope) < 1.0e-12) {
					if (origin < min || origin > max) {
						hi = lo;
					}
				} else {
					double t0 = (min - origin) / slope;
					double t1 = (max - origin) / slope;
					lo = Math.max(lo, Math.min(t0, t1));
					hi = Math.min(hi, Math.max(t0, t1));
				}
			}
			if (hi - lo > 1.0e-9) {
				out.add(new double[] {lo, hi});
			}
		}
	}

	private static boolean inside(List<double[]> crossings, double y) {
		for (double[] crossing : crossings) {
			if (y >= crossing[0] && y <= crossing[1]) {
				return true;
			}
		}
		return false;
	}

	// --- Coût -------------------------------------------------------------------------------------------------------------------

	/**
	 * Ce qu'ajoute M19 à une image : {@code beginFrame} et les (2r + 1)² colonnes ; médiane de 21 après 200 de chauffe (ms), puis le
	 * plus petit et le plus grand nombre de colonnes remontées par image ({@link ClientRainShelter#columnsRaised}).
	 */
	private static double[] frameCost(ClientLevel level, Vec3 eye) {
		int cx = Mth.floor(eye.x);
		int cz = Mth.floor(eye.z);
		int[] vanilla = new int[(2 * RADIUS + 1) * (2 * RADIUS + 1)];
		int index = 0;
		for (int z = cz - RADIUS; z <= cz + RADIUS; z++) {
			for (int x = cx - RADIUS; x <= cx + RADIUS; x++) {
				vanilla[index++] = level.getHeight(Heightmap.Types.MOTION_BLOCKING, x, z);
			}
		}
		List<Long> samples = new ArrayList<>();
		long sink = 0;
		long fewest = Long.MAX_VALUE;
		long most = Long.MIN_VALUE;
		for (int trial = 0; trial < 221; trial++) {
			long raised = ClientRainShelter.columnsRaised();
			long start = System.nanoTime();
			ClientRainShelter.beginFrame(level, 0.5F, eye);
			index = 0;
			for (int z = cz - RADIUS; z <= cz + RADIUS; z++) {
				for (int x = cx - RADIUS; x <= cx + RADIUS; x++) {
					sink += ClientRainShelter.columnHeight(x, z, vanilla[index++]);
				}
			}
			long nanos = System.nanoTime() - start;
			ClientRainShelter.endFrame();
			raised = ClientRainShelter.columnsRaised() - raised;
			fewest = Math.min(fewest, raised);
			most = Math.max(most, raised);
			if (trial >= 200) {
				samples.add(nanos);
			}
		}
		return new double[] {median(samples, sink), fewest, most};
	}

	/**
	 * Ce qu'ajoute M20 à un tick : {@code beginTick}, les cases de la carte des hauteurs de 99 éclaboussures (0,225 × 21², pluie à
	 * fond) et celle de la caméra ; médiane de 21 après 200 de chauffe. Ms.
	 */
	private static double tickCost(ClientLevel level, Vec3 eye) {
		BlockPos camera = BlockPos.containing(eye);
		int particles = (int) (0.225F * (2 * RADIUS + 1) * (2 * RADIUS + 1));
		List<BlockPos> columns = new ArrayList<>();
		java.util.Random random = new java.util.Random(42L);
		for (int i = 0; i < particles; i++) {
			BlockPos column = camera.offset(random.nextInt(2 * RADIUS + 1) - RADIUS, 0, random.nextInt(2 * RADIUS + 1) - RADIUS);
			columns.add(level.getHeightmapPos(Heightmap.Types.MOTION_BLOCKING, column));
		}
		columns.add(level.getHeightmapPos(Heightmap.Types.MOTION_BLOCKING, camera));
		List<Long> samples = new ArrayList<>();
		long sink = 0;
		for (int trial = 0; trial < 221; trial++) {
			long start = System.nanoTime();
			ClientRainShelter.beginTick(level);
			for (int i = 0; i < columns.size(); i++) {
				sink += ClientRainShelter.heightmapPos(columns.get(i)).getY();
			}
			long nanos = System.nanoTime() - start;
			ClientRainShelter.endTick();
			if (trial >= 200) {
				samples.add(nanos);
			}
		}
		return median(samples, sink);
	}

	private static double median(List<Long> samples, long sink) {
		if (sink == Long.MIN_VALUE) {
			SpaceCraft.LOGGER.debug("{}", sink);
		}
		List<Long> sorted = new ArrayList<>(samples);
		sorted.sort(Long::compare);
		return sorted.get(sorted.size() / 2) / 1.0e6;
	}

	// --- Mise en place ------------------------------------------------------------------------------------------------------------

	/** Cabine fermée de 7 × 5 × 7 d'armure légère : plancher (y = 0), murs (y = 1 à 3), toit (y = 4) ; fenêtre de 3 × 2 au sud. */
	private static ShipBlockStorage cabin() {
		ShipBlockStorage storage = new ShipBlockStorage();
		for (int x = 0; x < SIZE; x++) {
			for (int y = 0; y < HEIGHT; y++) {
				for (int z = 0; z < SIZE; z++) {
					if (x == 0 || x == SIZE - 1 || y == 0 || y == HEIGHT - 1 || z == 0 || z == SIZE - 1) {
						boolean window = z == SIZE - 1 && x >= 2 && x <= 4 && y >= 2 && y <= 3;
						storage.setBlockState(x, y, z, (window ? ModBlocks.WINDOW_BLOCK : ModBlocks.LIGHT_ARMOR_BLOCK).defaultBlockState());
					}
				}
			}
		}
		return storage;
	}

	private static ShipEntity spawn(ServerLevel level, ShipBlockStorage storage, BlockPos origin) {
		ShipEntity ship = ShipEntity.create(level, storage, origin);
		if (!level.addFreshEntity(ship)) {
			throw new AssertionError("vaisseau non ajouté en " + origin.toShortString());
		}
		return ship;
	}

	private static ShipEntity clientShip(Minecraft minecraft, UUID id) {
		for (ShipEntity ship : ShipManager.get(minecraft.level).ships()) {
			if (ship.getUUID().equals(id)) {
				return ship;
			}
		}
		throw new AssertionError("vaisseau " + id + " absent du client");
	}

	/** Sous l'empreinte de la cabine immobile (x et z de −3 à 4). */
	private static boolean underCabin(Vec3 particle) {
		return particle.x >= -3.0 && particle.x < 4.0 && particle.z >= -3.0 && particle.z < 4.0;
	}

	private static void expect(boolean condition, String message) {
		if (!condition) {
			throw new AssertionError(message);
		}
	}

	private static void log(String message) {
		SpaceCraft.LOGGER.info("[ShipWeatherTest] {}", message);
	}
}
