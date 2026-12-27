package com.spacecraft.test.client;

import com.spacecraft.SpaceCraft;
import com.spacecraft.client.network.ClientLatencySimulator;
import com.spacecraft.client.ship.ClientShipState;
import com.spacecraft.content.block.door.SlidingDoorBlock;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.ShipSettings;
import com.spacecraft.ship.attach.AttachFrames;
import com.spacecraft.ship.attach.ServerShipAttachments;
import com.spacecraft.ship.attach.ShipAttachable;
import com.spacecraft.ship.attach.ShipAttachment;
import com.spacecraft.ship.math.ShipTransform;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.space.SpaceDimensions;
import com.spacecraft.survival.SuitService;
import com.spacecraft.survival.SuitSettings;
import com.spacecraft.test.TestShips;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestDedicatedServerConnection;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestDedicatedServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Options;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.vehicle.boat.Boat;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.storage.LevelData;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.joml.Quaternionf;
import org.joml.Vector3d;
import org.joml.Vector3f;
import org.jspecify.annotations.Nullable;

/**
 * Passer la porte ouverte d'un vaisseau penché, dans l'espace, avec le vaisseau du joueur qui l'a signalé (P3_DESIGN §21) : vraies entrées,
 * serveur dédié (puis en solo et à 300 ms), en jetpack (survie et créatif) et en vol créatif, vaisseau droit puis penché de 10 à 90° sur
 * plusieurs axes, immobile puis en mouvement lent.
 *
 * <p>Une scène : le joueur vient de 3,5 blocs devant la porte, dans l'axe, et entre ; ressort, reste 40 ticks juste devant la porte sans rien
 * toucher, puis rentre. S'il est bloqué dehors, il est mis à bord pour essayer la sortie. Attendu : il passe les trois fois, sans dégâts, sans
 * tick d'écrasement, sans refus du serveur ; ni son œil ni sa vue ne sautent, et dehors la coque ne le baisse pas ni ne coupe son vol.
 *
 * <p>Le pilote de ces scènes corrige ses touches à chaque tick ; {@link Scenes#held} tient la même touche d'un bout à l'autre. Trappes de
 * plancher et de toit : {@link Scenes#hatches}. Puis ce qui ne change pas ({@link Scenes#controls}) : vaisseau qui passe sur un joueur
 * immobile, porte fermée ou ouverte, coque pleine, dessous plein, porte fermée, toit ; et ce qui entoure la montée à bord
 * ({@link Scenes#aside}) : mort en pleine bascule de la vue, posture d'un joueur pris dans la masse, bateau près d'un vaisseau.
 */
public class DoorPassageClientGameTest implements FabricClientGameTest {
	private static final String TAG = "[DoorPassage]";
	/** Scènes lancées, toutes par défaut : morceaux de libellés séparés par « ; », ceux à éviter précédés de « ! ». */
	private static final String ONLY = System.getProperty("spacecraft.doorPassage", "");
	/** Milieu de la porte, au monde : le vaisseau pivote autour. */
	private static final Vec3 PIVOT = new Vec3(200.5, 90.0, 0.5);
	private static final Vec3 DOOR = new Vec3(7.5, 3.0, 6.5);
	/** Hauteur de l'œil d'un corps debout, droit dans la porte, à 10 cm du seuil. */
	private static final double EYE = 3.72;
	/** Face extérieure de la paroi. */
	private static final double HULL = 7.0;
	private static final double START = 10.5;
	private static final double INSIDE = 4.6;
	/** Juste devant la porte : il s'arrête là en sortant. */
	private static final double WAIT = HULL + 0.95;
	private static final double APPROACH = 0.18;
	/** Latence simulée (ticks) des poses du vaisseau : 300 ms. */
	private static final int LATENCY = 6;
	private static final double MAX_JUMP = 0.45;
	/** De même par une trappe : la montée en vol créatif, 0,375 bloc, et l'appui de 0,15 que le tick de l'attache compte deux fois. */
	private static final double MAX_CLIMB = 0.55;
	/** Plus grande rotation de la vue (degrés) au tick où il monte à bord ou le quitte. */
	private static final double MAX_TURN = 6.0;
	/** Entrée, sortie, rentrée : une bascule chacune, sans aller-retour. */
	private static final int MAX_FLIPS = 3;
	/** Deux appuis sur Saut à moins de 7 ticks l'un de l'autre coupent le vol créatif. */
	private static final int JUMP_PAUSE = 9;

	private enum Mode {
		JETPACK("jetpack, survie"), CREATIVE_JETPACK("jetpack, créatif"), FLIGHT("vol créatif");

		private final String label;

		Mode(String label) {
			this.label = label;
		}
	}

	@Override
	public void runTest(ClientGameTestContext context) {
		if (!ClientTestFilter.enabled(this)) {
			return;
		}
		boolean gravity = ShipSettings.gravityEnabled;
		List<String> failures = new ArrayList<>();
		List<String> table = new ArrayList<>();
		try {
			try (TestDedicatedServerContext server = context.worldBuilder().createServer()) {
				ShipSettings.gravityEnabled = false;
				try (TestDedicatedServerConnection connection = server.connect()) {
					connection.waitForChunksRender();
					new Scenes(context, server, "dédié", failures, table).run(tilts(), 0);
					new Scenes(context, server, "dédié 300 ms", failures, table).run(few(), LATENCY);
					new Scenes(context, server, "touche tenue", failures, table).held();
					new Scenes(context, server, "trappe", failures, table).hatches();
					new Scenes(context, server, "contrôle", failures, table).controls();
					new Scenes(context, server, "autour", failures, table).aside();
				}
			}
			try (TestSingleplayerContext world = context.worldBuilder().create()) {
				ShipSettings.gravityEnabled = false;
				world.getConnection().waitForChunksRender();
				new Scenes(context, world.getServer(), "solo", failures, table).run(few(), 0);
			}
		} finally {
			ShipSettings.gravityEnabled = gravity;
			context.runOnClient(minecraft -> ClientLatencySimulator.setDelayTicks(0));
			table.forEach(line -> SpaceCraft.LOGGER.info("{} | {}", TAG, line));
		}
		if (!failures.isEmpty()) {
			throw new AssertionError(TAG + " " + failures.size() + " échec(s) :\n- " + String.join("\n- ", failures));
		}
	}

	private static boolean chosen(String label) {
		List<String> pieces = Arrays.stream(ONLY.split(";")).filter(piece -> !piece.isBlank()).toList();
		List<String> wanted = pieces.stream().filter(piece -> !piece.startsWith("!")).toList();
		return pieces.stream().noneMatch(piece -> piece.startsWith("!") && label.contains(piece.substring(1))) && (wanted.isEmpty() || wanted.stream().anyMatch(label::contains));
	}

	private static Quaterniond turn(double x, double y, double z, double degrees) {
		return new Quaterniond().rotateAxis(Math.toRadians(degrees), x, y, z);
	}

	/** Penchants essayés : autour de l'axe de la porte (z), du seuil (x), des trois axes à la fois ; à plat mais tourné ; à l'envers. */
	private static Map<String, Quaterniond> tilts() {
		Map<String, Quaterniond> tilts = new LinkedHashMap<>();
		tilts.put("droit", new Quaterniond());
		for (int degrees : new int[] {10, 20, 45, 90}) {
			tilts.put("roulis " + degrees, turn(0, 0, 1, degrees));
			tilts.put("tangage +" + degrees, turn(1, 0, 0, degrees));
			tilts.put("tangage -" + degrees, turn(1, 0, 0, -degrees));
			tilts.put("oblique " + degrees, turn(1, 0.6, -0.8, degrees));
		}
		tilts.put("lacet 20", turn(0, 1, 0, 20));
		tilts.put("lacet 45", turn(0, 1, 0, 45));
		tilts.put("retourné", turn(0, 0, 1, 180));
		return tilts;
	}

	private static Map<String, Quaterniond> few() {
		Map<String, Quaterniond> all = tilts();
		all.keySet().retainAll(Set.of("droit", "roulis 20", "tangage +45", "tangage -45", "oblique 90"));
		return all;
	}

	/** Touches tenues d'un tick ; {@code landed} : son vol créatif a été coupé, il le reprend par deux appuis sur Saut. */
	private record Keys(boolean forward, boolean up, boolean down, boolean landed) {
		static final Keys NONE = new Keys(false, false, false, false);

		Keys(boolean forward, boolean up, boolean down) {
			this(forward, up, down, false);
		}
	}

	/** Trajet : axe où il avance, et prochain point donné depuis l'œil (repère du vaisseau). */
	private record Route(Direction.Axis axis, Function<Vec3, Vec3> next) {
		/** Par la porte, jusqu'à l'œil {@code z} : l'écart à son axe d'abord. */
		static Route door(double z) {
			return new Route(Direction.Axis.Z, eye -> {
				double reach = Math.hypot(eye.x - DOOR.x, eye.y - EYE) > 0.12 ? 0.4 : 1.0;
				return new Vec3(DOOR.x, EYE, z < eye.z ? Math.max(z, eye.z - reach) : Math.min(z, eye.z + reach));
			});
		}

		/** De même par la trappe de {@link Scenes#hatches}, jusqu'à l'œil {@code y}. */
		static Route hatch(double y) {
			return new Route(Direction.Axis.Y, eye -> {
				double reach = Math.hypot(eye.x - 3.5, eye.z - 3.5) > 0.12 ? 0.4 : 1.0;
				return new Vec3(3.5, y < eye.y ? Math.max(y, eye.y - reach) : Math.min(y, eye.y + reach), 3.5);
			});
		}

		static Route straight(Direction.Axis axis, Vec3 goal) {
			return new Route(axis, eye -> goal);
		}
	}

	/** Le joueur, vu de son client : œil d'un corps debout dans le repère du vaisseau, et s'il est debout. */
	private record Seen(boolean attached, Vec3 eye, boolean standing, Quaternionf camera, float health, boolean flying) {
	}

	/** Mesures d'une étape. */
	private static final class Leg {
		boolean passed;
		int ticks;
		int flips;
		/** Ticks accroupi ou à plat ventre, dehors : la coque l'empêche de tenir debout. */
		int bent;
		/** Fois où son vol créatif a été coupé, dehors : la coque est prise pour un sol. */
		int landings;
		/** Fois où il s'est posé, à bord ou sur le seuil. */
		int posed;
		/** Plus grand déplacement de l'œil en un tick, repère du vaisseau. */
		double jump;
		/** Plus grande perte de vitesse (blocs par tick, repère du vaisseau) au tick d'une attache ou d'un détachement. */
		double lostSpeed;
		/** Plus grande rotation de la caméra (degrés) au tick d'une attache ou d'un détachement. */
		double turn;
		float lost;
		Vec3 last = Vec3.ZERO;

		String verdict() {
			return (passed ? "passe" : "bloqué") + (lost > 0.0F ? String.format(Locale.ROOT, ", blessé de %.0f", lost) : "");
		}
	}

	private static final class Scenes {
		private final ClientGameTestContext context;
		private final TestServerContext server;
		private final String where;
		private final List<String> failures;
		private final List<String> table;
		private Keys held = Keys.NONE;
		private int sinceUp = JUMP_PAUSE;
		private int shipId = -1;
		private Seen seen = new Seen(false, Vec3.ZERO, true, new Quaternionf(), 20.0F, false);

		Scenes(ClientGameTestContext context, TestServerContext server, String where, List<String> failures, List<String> table) {
			this.context = context;
			this.server = server;
			this.where = where;
			this.failures = failures;
			this.table = table;
		}

		/** Joueur en créatif dans l'espace, au-dessus de la place du vaisseau, avec {@code latency} ticks de retard. */
		private void prepare(int latency) {
			context.runOnClient(minecraft -> {
				HudVisibility.hide(minecraft, false);
				ClientLatencySimulator.setDelayTicks(latency);
			});
			server.runCommand("gamemode creative @a");
			server.runCommand(String.format(Locale.ROOT, "execute in spacecraft:space run tp @a %.1f %.1f %.1f 0 0", PIVOT.x, PIVOT.y + 16.0, PIVOT.z));
			context.waitTicks(40);
		}

		void run(Map<String, Quaterniond> tilts, int latency) {
			prepare(latency);
			spawn(TestShips.load(TestShips.SHUTTLE));
			for (Mode mode : Mode.values()) {
				for (Map.Entry<String, Quaterniond> tilt : tilts.entrySet()) {
					for (boolean moving : new boolean[] {false, true}) {
						if (mode == Mode.CREATIVE_JETPACK && (moving || !few().containsKey(tilt.getKey()))) {
							continue;
						}
						scene(tilt.getKey(), tilt.getValue(), moving, mode);
					}
				}
			}
			remove();
		}

		private void spawn(ShipBlockStorage storage) {
			shipId = server.computeOnServer(s -> {
				ServerLevel level = s.getLevel(SpaceDimensions.SPACE);
				ShipEntity ship = ShipEntity.create(level, storage, BlockPos.containing(PIVOT));
				if (!level.addFreshEntity(ship)) {
					throw new AssertionError("vaisseau non ajouté");
				}
				return ship.getId();
			});
			context.waitTicks(20);
		}

		private void remove() {
			keep(Keys.NONE);
			JetpackClientGameTest.toggleJetpack(context, server, false);
			server.runOnServer(s -> {
				player(s).setGameMode(GameType.CREATIVE);
				player(s).teleportTo(s.getLevel(SpaceDimensions.SPACE), PIVOT.x, PIVOT.y + 16.0, PIVOT.z, Set.of(), 0.0F, 0.0F, true);
				ship(s).discard();
			});
			context.waitTicks(10);
		}

		/** Vaisseau penché de {@code rotation}, au repos, et joueur en {@code start} (œil, repère du vaisseau), prêt. */
		private void place(Quaterniond rotation, Mode mode, Vec3 start) {
			keep(Keys.NONE);
			JetpackClientGameTest.toggleJetpack(context, server, false);
			server.runOnServer(s -> {
				ServerPlayer player = player(s);
				player.setGameMode(GameType.CREATIVE);
				player.teleportTo(s.getLevel(SpaceDimensions.SPACE), PIVOT.x, PIVOT.y + 16.0, PIVOT.z, Set.of(), 0.0F, 0.0F, true);
				ShipEntity ship = ship(s);
				Vector3d arm = rotation.transform(new Vector3d(DOOR.x, DOOR.y, DOOR.z).sub(ship.getTransform().centerOfMass()));
				ship.setPose(new Vector3d(PIVOT.x, PIVOT.y, PIVOT.z).sub(arm), rotation);
				ship.setVelocity(new Vector3d());
				ship.setAngularVelocity(new Vector3d());
			});
			// Le client a fini de voir le vaisseau aller à sa place.
			context.waitTicks(16);
			server.runOnServer(s -> {
				ServerPlayer player = player(s);
				Vec3 eye = ship(s).getTransform().toWorld(start);
				player.teleportTo(s.getLevel(SpaceDimensions.SPACE), eye.x, eye.y - player.getEyeHeight(), eye.z, Set.of(), 0.0F, 0.0F, true);
				ready(player, mode);
			});
			context.waitTicks(4);
			if (mode != Mode.FLIGHT) {
				JetpackClientGameTest.toggleJetpack(context, server, true);
			}
		}

		private Seen look() {
			return look(shipId);
		}

		/** Ce que voit le joueur ; {@code ship} null : loin de tout vaisseau, sans son œil. */
		private Seen look(@Nullable Integer ship) {
			return context.computeOnClient(minecraft -> see(minecraft.player, minecraft.gameRenderer.mainCamera().rotation(), ship));
		}

		/**
		 * Ce qui ne doit pas changer, vaisseau penché : un vaisseau, rapide ou lent, qui avance sur un joueur immobile le pousse ; on ne
		 * traverse ni la coque ni la porte fermée ; on se pose sur le toit.
		 */
		void controls() {
			prepare(0);
			ShipBlockStorage closed = TestShips.load(TestShips.SHUTTLE);
			for (int y = 2; y <= 3; y++) {
				BlockPos pos = new BlockPos(7, y, 6);
				closed.setBlockState(pos, closed.getBlockState(pos).setValue(SlidingDoorBlock.OPEN, false).setValue(SlidingDoorBlock.PHASE, 0));
			}
			spawn(closed);
			Map<String, Quaterniond> all = tilts();
			for (Mode mode : new Mode[] {Mode.CREATIVE_JETPACK, Mode.FLIGHT}) {
				for (String tilt : List.of("droit", "roulis 20", "tangage -45", "oblique 45")) {
					String label = String.format(Locale.ROOT, "%s | %s | %s", where, mode.label, tilt);
					if (!chosen(label)) {
						continue;
					}
					pushed(label + " | vaisseau à 14 m/s", all.get(tilt), mode, 5.5, 14.0, 24, false);
					pushed(label + " | vaisseau à 5 m/s", all.get(tilt), mode, 5.5, 5.0, 40, false);
					stopped(label + " | coque pleine", all.get(tilt), mode, 5.5, tilt);
					stopped(label + " | porte fermée", all.get(tilt), mode, DOOR.x, tilt);
					belly(label + " | dessous plein", all.get(tilt), mode);
					roof(label + " | toit", all.get(tilt), mode);
				}
			}
			remove();
			spawn(TestShips.load(TestShips.SHUTTLE));
			for (Mode mode : new Mode[] {Mode.CREATIVE_JETPACK, Mode.FLIGHT}) {
				for (String tilt : List.of("roulis 20", "roulis 45", "tangage -45", "oblique 45", "oblique 90")) {
					String label = String.format(Locale.ROOT, "%s | %s | %s", where, mode.label, tilt);
					if (chosen(label)) {
						pushed(label + " | porte ouverte à 14 m/s", all.get(tilt), mode, DOOR.x, 14.0, 24, tilt.equals("tangage -45"));
						pushed(label + " | porte ouverte à 5 m/s", all.get(tilt), mode, DOOR.x, 5.0, 40, tilt.equals("tangage -45"));
					}
				}
			}
			remove();
		}

		/**
		 * Comme un joueur devant une porte : il la regarde une fois, tient « avancer » jusqu'à être dedans, se replace, puis tient « reculer »
		 * jusqu'à être dehors, sans rien corriger quand sa vue passe d'un repère à l'autre. En vol créatif, là où l'axe de la porte reste à plat.
		 */
		void held() {
			prepare(0);
			spawn(TestShips.load(TestShips.SHUTTLE));
			Map<String, Quaterniond> all = tilts();
			for (Mode mode : new Mode[] {Mode.JETPACK, Mode.FLIGHT}) {
				for (String tilt : mode == Mode.FLIGHT ? List.of("droit", "roulis 10", "roulis 45", "roulis 90", "lacet 20", "retourné")
					: List.of("droit", "roulis 20", "tangage +45", "tangage -45", "oblique 45", "oblique 90")) {
					String label = String.format(Locale.ROOT, "%s | %s | %s", where, mode.label, tilt);
					if (chosen(label)) {
						hold(label, all.get(tilt), mode);
					}
				}
			}
			for (String tilt : List.of("roulis 20", "oblique 45")) {
				String label = where + " | lancé | " + tilt;
				if (chosen(label)) {
					rush(label, all.get(tilt));
				}
			}
			remove();
		}

		private void hold(String label, Quaterniond rotation, Mode mode) {
			place(rotation, mode, new Vec3(DOOR.x, EYE, HULL + (mode == Mode.FLIGHT ? 3.0 : 2.5)));
			server.runOnServer(s -> ready(player(s), mode));
			face();
			int[] before = counters();
			seen = look();
			Leg in = tethered(label, "entrée", options -> options.keyUp, eye -> eye.z < 6.0);
			// Son élan l'a mené au fond, peut-être sur le tuyau : du côté de la porte d'abord, puis à sa hauteur.
			Vec3 facing = new Vec3(DOOR.x, EYE, 5.2);
			leg(mode, label, "se replace", Route.straight(Direction.Axis.Y, facing), eye -> eye.distanceTo(facing) < 0.1, 60);
			keep(Keys.NONE);
			context.waitTicks(5);
			face();
			seen = look();
			Leg out = tethered(label, "sortie", options -> options.keyDown, eye -> eye.z > HULL + 1.0);
			int[] after = counters();
			double turn = Math.max(in.turn, out.turn);
			boolean refused = false;
			for (int i : new int[] {0, 1, 2, 3, 5}) {
				refused |= after[i] > before[i];
			}
			result(String.format(Locale.ROOT, "%s | %s en %d ticks | %s en %d ticks | refus %d, corrections %d, détachements imposés %d, coque %d, écrasé %d | caméra %.1f°, baissé %d, vol coupé %d | %d bascules",
				label, in.verdict(), in.ticks, out.verdict(), out.ticks, after[0] - before[0], after[1] - before[1], after[2] - before[2], after[3] - before[3], after[5] - before[5], turn,
				in.bent + out.bent, in.landings + out.landings, in.flips + out.flips),
				in.passed && out.passed && !refused && in.lost + out.lost == 0.0F && turn <= MAX_TURN && in.bent + out.bent + in.landings + out.landings == 0 && in.flips + out.flips <= 2);
		}

		/** Regarde droit vers la paroi de la porte, une fois. */
		private void face() {
			context.runOnClient(minecraft -> {
				ShipAttachment attachment = ShipAttachable.of(minecraft.player);
				Vec3 inwards = new Vec3(0.0, 0.0, -1.0);
				DoorPassageClientGameTest.look(minecraft.player, attachment, attachment != null ? inwards : pose(minecraft.player, shipId).toWorldDir(inwards));
			});
			context.waitTicks(2);
			// Il ne tourne plus la tête : toute rotation de la vue est un saut.
			asked = 0.0;
		}

		/**
		 * Lancé en jetpack à près de 20 m/s, touche toujours tenue : il entre sans heurter le cadre, comme dans un vaisseau droit.
		 */
		private void rush(String label, Quaterniond rotation) {
			place(rotation, Mode.JETPACK, new Vec3(DOOR.x, EYE, HULL + 4.5));
			server.runOnServer(s -> ready(player(s), Mode.JETPACK));
			face();
			int[] before = counters();
			seen = look();
			Leg in = tethered(label, "entrée", options -> options.keyUp, eye -> eye.z < 6.0);
			int[] after = counters();
			result(String.format(Locale.ROOT, "%s | %s en %d ticks, élan perdu %.2f | refus %d, corrections %d, écrasé %d", label, in.verdict(), in.ticks, in.lostSpeed, after[0] - before[0], after[1] - before[1],
				after[5] - before[5]), in.passed && in.lost == 0.0F && in.lostSpeed < 0.2 && after[0] == before[0] && after[1] == before[1] && after[5] == before[5]);
		}

		/** Une étape, la touche {@code key} tenue d'un bout à l'autre. */
		private Leg tethered(String label, String part, Function<Options, KeyMapping> key, Function<Vec3, Boolean> arrived) {
			context.getInput().holdKey(key);
			Leg leg = leg(Mode.FLIGHT, label, part, null, arrived, 80);
			context.getInput().releaseKey(key);
			return leg;
		}

		/** Pièce ouverte par une trappe d'un bloc dans son plancher, ou dans son toit : mêmes étapes que par la porte. */
		void hatches() {
			prepare(0);
			Map<String, Quaterniond> tilts = new LinkedHashMap<>();
			tilts.put("roulis 20", turn(0, 0, 1, 20));
			tilts.put("oblique 45", turn(1, 0.6, -0.8, 45));
			tilts.put("roulis 150", turn(0, 0, 1, 150));
			for (boolean roof : new boolean[] {false, true}) {
				BlockPos hatch = new BlockPos(3, roof ? 5 : 0, 3);
				spawn(TestShips.room(hatch, hatch));
				for (Mode mode : new Mode[] {Mode.JETPACK, Mode.FLIGHT}) {
					for (Map.Entry<String, Quaterniond> tilt : tilts.entrySet()) {
						String label = String.format(Locale.ROOT, "%s | %s | %s | %s", where, mode.label, roof ? "toit" : "plancher", tilt.getKey());
						if (chosen(label)) {
							hatch(label, tilt.getValue(), mode, roof);
						}
					}
				}
				remove();
			}
		}

		private void hatch(String label, Quaterniond rotation, Mode mode, boolean roof) {
			double front = roof ? 8.6 : -1.2;
			place(rotation, mode, new Vec3(3.5, roof ? 10.6 : -3.2, 3.5));
			server.runOnServer(s -> ready(player(s), mode));
			context.waitTicks(4);
			seen = look();
			int[] before = counters();
			// Dedans, les pieds au-dessus du plancher et la tête sous le toit.
			Function<Vec3, Boolean> inside = eye -> eye.y > 2.65 && eye.y < 4.8;
			Function<Vec3, Boolean> outside = eye -> roof ? eye.y > front - 0.15 : eye.y < front + 0.15;
			Leg in = leg(mode, label, "entrée", Route.hatch(3.0), inside, 100);
			keep(Keys.NONE);
			context.waitTicks(10);
			seen = look();
			int[] leaving = counters();
			Leg out = leg(mode, label, "sortie", Route.hatch(front), outside, 100);
			Leg wait = leg(mode, label, "devant la trappe", null, eye -> false, 40);
			int[] standing = counters();
			server.runOnServer(s -> ready(player(s), mode));
			Leg back = leg(mode, label, "rentrée", Route.hatch(3.0), inside, 100);
			keep(Keys.NONE);
			report(label, MAX_CLIMB, in, out, wait, back, before, leaving, standing, counters());
		}

		/** Ce qui entoure la montée à bord. */
		void aside() {
			prepare(0);
			if (chosen(where + " | mort")) {
				reborn(where + " | mort, même dimension", true);
				reborn(where + " | mort, autre dimension", false);
			}
			if (chosen(where + " | coincé")) {
				stuck(where + " | coincé dans un creux");
			}
			if (chosen(where + " | paroi")) {
				grazing(where + " | paroi frôlée");
			}
			if (chosen(where + " | bateau")) {
				boat(where + " | bateau");
			}
		}

		/**
		 * Mort à bord d'un vaisseau penché : la vue du joueur réapparu, dont les ticks repartent de zéro, reste droite, aussi quand il atteint l'âge
		 * où l'autre, mort, a été rendu au monde.
		 */
		private void reborn(String label, boolean here) {
			// D'abord un joueur tout neuf, pour que cet âge soit vite atteint.
			die(here);
			back();
			spawn(TestShips.load(TestShips.SHUTTLE));
			UUID uuid = server.computeOnServer(s -> ship(s).getUUID());
			place(turn(1, 0.6, -0.8, 45), Mode.FLIGHT, new Vec3(DOOR.x, EYE, HULL + 1.6));
			Seen now = look();
			for (int tick = 0; tick < 80 && !now.attached; tick++) {
				keep(context.computeOnClient(minecraft -> aim(minecraft.player, shipId, Mode.FLIGHT, Route.door(INSIDE))));
				context.waitTick();
				now = look();
			}
			keep(Keys.NONE);
			// La vue a fini de passer dans le vaisseau : à sa mort, elle repart en entier vers le monde.
			context.waitTicks(12);
			ClientLevel before = context.computeOnClient(minecraft -> minecraft.level);
			int age = die(here);
			boolean same = context.computeOnClient(minecraft -> minecraft.level) == before;
			int young = context.computeOnClient(minecraft -> minecraft.player.tickCount);
			double worst = 0.0;
			for (int tick = young; tick < age + 14; tick++) {
				context.waitTick();
				worst = Math.max(worst, Math.abs(roll(look(null).camera)));
			}
			boolean flying = context.computeOnClient(minecraft -> minecraft.player.getAbilities().flying);
			result(String.format(Locale.ROOT, "%s | %s, mort jusqu'à %d ticks, réapparu dans %s monde, suivi de %d à %d ticks%s, vue penchée de %.1f° au plus", label,
				now.attached ? "monté à bord" : "pas monté à bord", age, same ? "le même" : "un autre", young, age + 14, flying ? "" : " sans voler", worst),
				now.attached && same == here && young < age && flying && worst < 0.5);
			back();
			// Déchargé pendant son absence, le vaisseau revient sous un autre numéro.
			for (int tick = 0; tick < 200 && !server.computeOnServer(s -> s.getLevel(SpaceDimensions.SPACE).getEntity(uuid) instanceof ShipEntity); tick++) {
				context.waitTick();
			}
			shipId = server.computeOnServer(s -> s.getLevel(SpaceDimensions.SPACE).getEntity(uuid).getId());
			remove();
		}

		/** Ramène le joueur dans l'espace, au-dessus de la place du vaisseau. */
		private void back() {
			server.runCommand(String.format(Locale.ROOT, "execute in spacecraft:space run tp @a %.1f %.1f %.1f 0 0", PIVOT.x, PIVOT.y + 16.0, PIVOT.z));
			context.waitTicks(20);
			server.runOnServer(s -> ready(player(s), Mode.FLIGHT));
		}

		/** Meurt et réapparaît dans l'espace ({@code here}) ou au point de départ du monde, en vol créatif ; rend l'âge du mort (ticks). */
		private int die(boolean here) {
			server.runOnServer(s -> {
				ServerPlayer player = player(s);
				player.setGameMode(GameType.CREATIVE);
				player.setRespawnPosition(here ? new ServerPlayer.RespawnConfig(LevelData.RespawnData.of(SpaceDimensions.SPACE,
					BlockPos.containing(PIVOT.x, PIVOT.y + 24.0, PIVOT.z), 0.0F, 0.0F), true) : null, false);
			});
			server.runCommand("kill @a");
			context.waitFor(minecraft -> minecraft.player != null && minecraft.player.isDeadOrDying(), 100);
			context.waitTicks(25);
			int age = context.computeOnClient(minecraft -> minecraft.player.tickCount);
			context.runOnClient(minecraft -> minecraft.player.respawn());
			context.waitFor(minecraft -> minecraft.player != null && minecraft.player.isAlive(), 400);
			context.runOnClient(minecraft -> minecraft.gui.setScreen(null));
			server.runOnServer(s -> ready(player(s), Mode.FLIGHT));
			context.waitTicks(3);
			return age;
		}

		/** En vol créatif, il descend le long d'une paroi penchée, sans rien pour le porter à bord, puis passe sous son arête : il vole toujours. */
		private void grazing(String label) {
			spawn(TestShips.load(TestShips.SHUTTLE));
			place(turn(1, 0, 0, -45), Mode.FLIGHT, new Vec3(5.5, EYE + 1.5, HULL + 3.0));
			keep(new Keys(false, false, true));
			int sliding = 0;
			Seen last = look();
			Seen now = last;
			for (int tick = 0; tick < 40 && now.flying; tick++) {
				context.waitTick();
				now = look();
				// Il descend sans s'enfoncer vers la paroi : elle le retient.
				sliding += now.eye.y < last.eye.y - 0.05 && Math.abs(now.eye.z - last.eye.z) < 0.01 ? 1 : 0;
				last = now;
			}
			keep(Keys.NONE);
			result(String.format(Locale.ROOT, "%s | %s, glisse %d tick(s), œil %.2f %.2f %.2f", label, now.flying ? "vole toujours" : "vol coupé", sliding, now.eye.x, now.eye.y, now.eye.z),
				now.flying && sliding > 5 && now.eye.y < -1.0 && !now.attached);
			remove();
		}

		/** En vol créatif, coincé debout dans un creux où seul un corps à plat ventre tiendrait : même posture chez lui et sur le serveur. */
		private void stuck(String label) {
			spawn(TestShips.hollow());
			place(turn(0, 0, 1, 10), Mode.FLIGHT, new Vec3(3.5, 4.7, 3.5));
			int apart = 0;
			String last = "";
			for (int tick = 0; tick < 20; tick++) {
				context.waitTick();
				Pose client = context.computeOnClient(minecraft -> minecraft.player.getPose());
				Pose known = server.computeOnServer(s -> player(s).getPose());
				last = client + " chez lui, " + known + " sur le serveur";
				apart += client == known ? 0 : 1;
			}
			Seen now = look();
			boolean within = now.eye.x > 1.0 && now.eye.x < 6.0 && now.eye.y > 1.0 && now.eye.y < 6.0 && now.eye.z > 1.0 && now.eye.z < 6.0;
			result(String.format(Locale.ROOT, "%s | %s%s, %d tick(s) sur 20 en désaccord", label, last, within ? "" : ", sorti du creux", apart), within && apart == 0);
			remove();
		}

		/** Posé sur un bateau, dans la boîte englobante d'un vaisseau penché mais loin de sa coque : le vol créatif s'arrête, comme partout. */
		private void boat(String label) {
			spawn(TestShips.load(TestShips.SHUTTLE));
			Quaterniond rotation = turn(0, 0, 1, 45);
			// 3,5 blocs au-dessus du toit, repère du vaisseau.
			Vec3 perch = new Vec3(7.0, 10.5, 3.5);
			place(rotation, Mode.FLIGHT, perch.add(0.0, 4.0, 0.0));
			int boatId = server.computeOnServer(s -> {
				ServerLevel level = s.getLevel(SpaceDimensions.SPACE);
				Vec3 at = ship(s).getTransform().toWorld(perch);
				Boat boat = EntityTypes.OAK_BOAT.create(level, EntitySpawnReason.COMMAND);
				boat.setNoGravity(true);
				boat.setPos(at);
				level.addFreshEntity(boat);
				ServerPlayer player = player(s);
				player.teleportTo(level, at.x, at.y + 1.4, at.z, Set.of(), 0.0F, 0.0F, true);
				return boat.getId();
			});
			context.waitTicks(10);
			boolean around = context.computeOnClient(minecraft -> ShipManager.get(minecraft.level).byId(shipId).getWorldBounds().intersects(minecraft.player.getBoundingBox()));
			int ticks = 0;
			keep(new Keys(false, false, true));
			while (ticks < 60 && context.computeOnClient(minecraft -> minecraft.player.getAbilities().flying)) {
				context.waitTick();
				ticks++;
			}
			keep(Keys.NONE);
			Seen now = look();
			double above = context.computeOnClient(minecraft -> minecraft.player.getY() - minecraft.level.getEntity(boatId).getY());
			result(String.format(Locale.ROOT, "%s | %s après %d ticks, à %.2f bloc au-dessus du bateau%s", label, now.flying ? "vole encore" : "posé", ticks, above,
				around ? "" : ", hors de la boîte englobante"), !now.flying && around && !now.attached && above > 0.4 && above < 0.8);
			server.runOnServer(s -> s.getLevel(SpaceDimensions.SPACE).getEntity(boatId).discard());
			remove();
		}

		private void result(String line, boolean ok) {
			table.add(line + (ok ? " | bien" : " | RATÉ"));
			SpaceCraft.LOGGER.info("{} {}", TAG, table.getLast());
			if (!ok) {
				failures.add(table.getLast());
			}
		}

		/**
		 * Le vaisseau avance sur le joueur immobile en {@code x}, à {@code speed} m/s : poussé devant la coque, jamais pris à bord. Sauf si son
		 * corps, les pieds en avant, tient dans la porte ouverte ({@code engulfed}) : rien ne le pousse, la coque se referme autour de lui et la
		 * zone le prend une fois son œil dedans, comme avant.
		 */
		private void pushed(String label, Quaterniond rotation, Mode mode, double x, double speed, int ticks, boolean engulfed) {
			place(rotation, mode, new Vec3(x, EYE, HULL + 4.5));
			Vec3 before = context.computeOnClient(minecraft -> minecraft.player.position());
			server.runOnServer(s -> ship(s).setVelocity(rotation.transform(new Vector3d(0.0, 0.0, speed))));
			int aboard = 0;
			double boardedAt = Double.NaN;
			double nearest = Double.MAX_VALUE;
			for (int tick = 0; tick < ticks; tick++) {
				context.waitTick();
				Seen now = look();
				if (now.attached && aboard++ == 0) {
					boardedAt = now.eye.z;
					boarded(label, tick, before(now), now);
				}
				seen = now;
				nearest = Math.min(nearest, now.eye.z);
			}
			Vec3 after = context.computeOnClient(minecraft -> minecraft.player.position());
			double moved = rotation.transformInverse(new Vector3d(after.x - before.x, after.y - before.y, after.z - before.z)).z;
			result(String.format(Locale.ROOT, "%s | poussé de %.1f, à bord %d tick(s), au plus près z = %.2f", label, moved, aboard, nearest),
				engulfed ? boardedAt < HULL : aboard == 0 && moved > 1.0 && nearest > HULL);
		}

		/** Le joueur pousse contre la paroi en {@code x} : arrêté dehors, sans monter à bord. */
		private void stopped(String label, Quaterniond rotation, Mode mode, double x, String tilt) {
			place(rotation, mode, new Vec3(x, EYE, HULL + 2.5));
			int[] before = counters();
			double nearest = Double.MAX_VALUE;
			double height = 0.0;
			// Hauteur de l'œil quand il a contourné la paroi, par-dessous ou par-dessus.
			double around = Double.NaN;
			int aboard = 0;
			for (int tick = 0; tick < 50; tick++) {
				keep(context.computeOnClient(minecraft -> aim(minecraft.player, shipId, mode, Route.straight(Direction.Axis.Z, new Vec3(x, EYE, INSIDE)))));
				context.waitTick();
				Seen now = look();
				// Le dessous du plancher, en demi-blocs, est à y = 1,5 et le dessus du toit à 6 : plus bas ou plus haut, son œil est dehors.
				boolean outside = now.eye.y < 1.5 || now.eye.y > 6.0;
				if (outside && now.eye.z < HULL - 0.35 && Double.isNaN(around)) {
					around = now.eye.y;
				}
				if (!outside && now.eye.z < nearest) {
					nearest = now.eye.z;
					height = now.eye.y;
				}
				if (now.attached && aboard++ == 0) {
					boarded(label, tick, before(now), now);
				}
				seen = now;
			}
			keep(Keys.NONE);
			int[] after = counters();
			// Presque à plat, comme avant : la zone le prend dans le renfoncement de la porte, et en jetpack le contact de la paroi.
			boolean kept = aboard == 0 || tilt.equals("droit") || tilt.equals("roulis 20") && mode != Mode.FLIGHT && x != DOOR.x;
			result(String.format(Locale.ROOT, "%s | au plus près z = %.2f (y = %.2f), contourné à y = %.2f, à bord %d tick(s), refus %d, corrections %d, coque %d, écrasé %d", label, nearest, height, around, aboard,
				after[0] - before[0], after[1] - before[1], after[3] - before[3], after[5] - before[5]),
				kept && nearest > HULL - 0.35 && after[0] == before[0] && after[1] == before[1] && after[3] == before[3] && after[5] == before[5]);
		}

		private Seen before(Seen now) {
			return seen != null ? seen : now;
		}

		private static void boarded(String label, int tick, Seen before, Seen now) {
			SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "%s %s : à bord au tick %d, œil %.3f %.3f %.3f puis %.3f %.3f %.3f", TAG, label, tick, before.eye.x, before.eye.y, before.eye.z,
				now.eye.x, now.eye.y, now.eye.z));
		}

		/** Le joueur pousse vers le haut contre le dessous plein de la navette, l'œil déjà dans ses limites : arrêté dehors, sans monter à bord. */
		private void belly(String label, Quaterniond rotation, Mode mode) {
			place(rotation, mode, new Vec3(5.5, -3.0, 5.7));
			int[] before = counters();
			Seen highest = null;
			int aboard = 0;
			for (int tick = 0; tick < 50; tick++) {
				keep(context.computeOnClient(minecraft -> aim(minecraft.player, shipId, mode, Route.straight(Direction.Axis.Y, new Vec3(5.5, 4.0, 5.7)))));
				context.waitTick();
				Seen now = look();
				// Glissé dehors le long de la coque penchée, il n'est plus dessous.
				highest = highest == null || now.eye.y > highest.eye.y && now.eye.z < HULL - 0.35 ? now : highest;
				aboard += now.attached ? 1 : 0;
			}
			keep(Keys.NONE);
			int[] after = counters();
			result(String.format(Locale.ROOT, "%s | œil au plus haut %.2f %.2f %.2f%s, à bord %d tick(s), refus %d", label, highest.eye.x, highest.eye.y, highest.eye.z,
				highest.standing ? "" : " (baissé)", aboard, after[0] - before[0]), aboard == 0 && highest.eye.y > -1.0 && highest.eye.y < 1.5 && after[0] == before[0]);
		}

		/** Descendu sur le toit de la navette, il y est posé, à bord. */
		private void roof(String label, Quaterniond rotation, Mode mode) {
			place(rotation, mode, new Vec3(6.5, 11.0, 3.5));
			for (int tick = 0; tick < 60; tick++) {
				keep(context.computeOnClient(minecraft -> aim(minecraft.player, shipId, mode, Route.straight(Direction.Axis.Y, new Vec3(6.5, 0.0, 3.5)))));
				context.waitTick();
			}
			Seen now = look();
			keep(Keys.NONE);
			result(String.format(Locale.ROOT, "%s | œil à y = %.2f, %s", label, now.eye.y, now.attached ? "à bord" : "libre"), now.attached && now.eye.y > 7.0 && now.eye.y < 8.8);
		}

		private ShipEntity ship(MinecraftServer s) {
			return ShipManager.get(s.getLevel(SpaceDimensions.SPACE)).byId(shipId);
		}

		private static ServerPlayer player(MinecraftServer s) {
			return s.getPlayerList().getPlayers().getFirst();
		}

		private void scene(String tilt, Quaterniond rotation, boolean moving, Mode mode) {
			String label = String.format(Locale.ROOT, "%s | %s | %s | %s", where, mode.label, tilt, moving ? "mouvement lent" : "immobile");
			if (!chosen(label)) {
				return;
			}
			place(rotation, mode, new Vec3(DOOR.x, EYE, START));
			if (moving) {
				server.runOnServer(s -> {
					ship(s).setVelocity(new Vector3d(0.4, 0.2, 0.3));
					ship(s).setAngularVelocity(new Vector3d(0.01, 0.02, -0.01));
				});
			}
			context.waitTicks(4);
			seen = look();
			int[] before = counters();
			Leg in = leg(mode, label, "entrée", Route.door(INSIDE), eye -> eye.z < INSIDE + 0.4, 80);
			keep(Keys.NONE);
			if (!in.passed) {
				Shots.take(context, "porte_" + label.replaceAll("[^a-zA-Z0-9]+", "_"));
				server.runOnServer(s -> {
					ServerPlayer player = player(s);
					if (!ServerShipAttachments.serverAttach(player, ship(s), new Vec3(DOOR.x, EYE - player.getEyeHeight(), INSIDE), 0.0F, 0.0F)) {
						throw new AssertionError(label + " : montage, attache refusée");
					}
				});
			}
			server.runOnServer(s -> ready(player(s), mode));
			// Arrêté à bord, vu pareil des deux côtés.
			context.waitTicks(10);
			seen = look();
			if (!seen.attached || Math.abs(seen.eye.z - INSIDE) > 1.5) {
				result(label + " | " + in.verdict() + " | montage : pas à bord devant la porte, œil " + seen.eye, false);
				return;
			}
			int[] leaving = counters();
			Leg out = leg(mode, label, "sortie", Route.door(WAIT), eye -> eye.z > WAIT - 0.12, 60);
			Leg wait = leg(mode, label, "devant la porte", null, eye -> false, 40);
			int[] outside = counters();
			server.runOnServer(s -> ready(player(s), mode));
			Leg back = leg(mode, label, "rentrée", Route.door(INSIDE), eye -> eye.z < INSIDE + 0.4, 90);
			keep(Keys.NONE);
			report(label, MAX_JUMP, in, out, wait, back, before, leaving, outside, counters());
		}

		/**
		 * Bilan d'une scène, d'un pas de l'œil de {@code step} au plus ; compteurs du serveur relevés avant l'entrée, avant la sortie, après
		 * l'attente dehors et à la fin.
		 */
		private void report(String label, double step, Leg in, Leg out, Leg wait, Leg back, int[] before, int[] leaving, int[] outside, int[] after) {
			boolean safe = in.lost + out.lost + wait.lost + back.lost == 0.0F && after[5] == before[5];
			double jump = Math.max(Math.max(in.jump, out.jump), Math.max(wait.jump, back.jump));
			double turn = Math.max(Math.max(in.turn, out.turn), Math.max(wait.turn, back.turn));
			int flips = in.flips + out.flips + wait.flips + back.flips;
			double lostSpeed = Math.max(Math.max(in.lostSpeed, out.lostSpeed), Math.max(wait.lostSpeed, back.lostSpeed));
			int bent = in.bent + out.bent + wait.bent + back.bent;
			int landings = in.landings + out.landings + wait.landings + back.landings;
			boolean refused = false;
			for (int i = 0; i < 4; i++) {
				refused |= after[i] > before[i];
			}
			result(String.format(Locale.ROOT, "%s | %s | %s | %s | %s | écrasé %d (dont %d devant la porte) | refus %d, corrections %d, détachements imposés %d, coque %d+%d"
				+ " | œil %.2f, caméra %.1f°, élan perdu %.2f, baissé %d, vol coupé %d, posé %d | %d bascules", label, in.verdict(), out.verdict(), wait.lost > 0.0F ? String.format(Locale.ROOT, "blessé de %.0f", wait.lost)
				: "indemne", back.verdict(), after[5] - before[5], outside[5] - leaving[5], after[0] - before[0], after[1] - before[1], after[2] - before[2], after[3] - before[3],
				after[4] - before[4], jump, turn, lostSpeed, bent, landings, in.posed + out.posed + wait.posed + back.posed, flips),
				in.passed && out.passed && back.passed && safe && !refused && jump <= step && turn <= MAX_TURN && bent == 0 && landings == 0 && flips <= MAX_FLIPS);
		}

		/** Prêt pour une étape : mode de jeu, vie, combinaison pleine. */
		private static void ready(ServerPlayer player, Mode mode) {
			GameType type = mode == Mode.JETPACK ? GameType.SURVIVAL : GameType.CREATIVE;
			if (player.gameMode() != type) {
				player.setGameMode(type);
			}
			boolean flying = mode == Mode.FLIGHT;
			if (player.getAbilities().flying != flying) {
				player.getAbilities().flying = flying;
				player.onUpdateAbilities();
			}
			player.setHealth(player.getMaxHealth());
			player.resetFallDistance();
			SuitService.runtime(player).setHydrogen(SuitSettings.hydrogenCapacity);
			SuitService.runtime(player).setOxygen(SuitSettings.oxygenCapacity);
		}

		private int[] counters() {
			return server.computeOnServer(s -> {
				ServerShipAttachments.Session session = ServerShipAttachments.session(player(s));
				return new int[] {session.rejectedClaims, session.corrections, session.forcedDetaches, session.hullRefusals, session.hullPushes,
					session.hullCrushTicks};
			});
		}

		/** Une étape : le long de {@code route} (null : aucune touche), jusqu'à {@code arrived}. */
		private Leg leg(Mode mode, String label, String part, @Nullable Route route, Function<Vec3, Boolean> arrived, int ticks) {
			Leg leg = new Leg();
			leg.last = seen.eye;
			double pace = 0.0;
			for (int tick = 0; tick < ticks && !leg.passed; tick++) {
				leg.ticks++;
				asked = 0.0;
				keep(route == null ? Keys.NONE : context.computeOnClient(minecraft -> aim(minecraft.player, shipId, mode, route)));
				context.waitTick();
				Seen now = look();
				double jump = now.eye.distanceTo(seen.eye);
				// Vol repris au sol : le saut de vanilla.
				if (!held.landed) {
					leg.jump = Math.max(leg.jump, jump);
				}
				if (jump > MAX_JUMP) {
					SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "%s %s, %s tick %d : saut de %.2f, œil %.2f %.2f %.2f → %.2f %.2f %.2f, %s puis %s", TAG, label, part, tick,
						jump, seen.eye.x, seen.eye.y, seen.eye.z, now.eye.x, now.eye.y, now.eye.z, seen.attached ? "à bord" : "libre", now.attached ? "à bord" : "libre"));
				}
				if (!now.standing) {
					// À bord, il se baisse de lui-même : posé, la touche de descente encore tenue.
					leg.bent += now.attached ? 0 : 1;
					SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "%s %s, %s tick %d : baissé, œil debout %.2f %.2f %.2f, %s", TAG, label, part, tick, now.eye.x, now.eye.y,
						now.eye.z, now.attached ? "à bord" : "libre"));
				}
				if (seen.flying && !now.flying) {
					// Peu penché, il peut entrer sans être à bord et se poser sur le seuil (plancher à y = 2), comme dans un vaisseau droit.
					boolean sill = now.eye.z < HULL + 0.2 && Math.abs(now.eye.y - 3.62) < 0.1;
					leg.landings += now.attached || sill ? 0 : 1;
					leg.posed += now.attached || sill ? 1 : 0;
					SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "%s %s, %s tick %d : vol coupé, œil %.2f %.2f %.2f, %s", TAG, label, part, tick, now.eye.x, now.eye.y,
						now.eye.z, now.attached ? "à bord" : "libre"));
				}
				if (now.attached != seen.attached) {
					leg.flips++;
					leg.lostSpeed = Math.max(leg.lostSpeed, pace - jump);
					// L'angle dont le pilote vient de tourner le regard ne compte pas.
					double turned = Math.toDegrees(new Quaternionf(seen.camera).difference(now.camera).angle());
					turned = Math.max(0.0, Math.min(turned, 360.0 - turned) - asked);
					leg.turn = Math.max(leg.turn, turned);
					SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "%s %s, %s tick %d : %s, œil %.2f %.2f %.2f → %.2f %.2f %.2f, caméra %.1f°", TAG, label, part, tick,
						now.attached ? "attaché" : "détaché", seen.eye.x, seen.eye.y, seen.eye.z, now.eye.x, now.eye.y, now.eye.z, turned));
				}
				if (now.health < seen.health) {
					leg.lost += seen.health - now.health;
					String cause = server.computeOnServer(s -> String.valueOf(player(s).getLastDamageSource()));
					SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "%s %s, %s tick %d : vie %.1f, œil %.2f %.2f %.2f, %s", TAG, label, part, tick, now.health, now.eye.x,
						now.eye.y, now.eye.z, cause));
				}
				seen = now;
				pace = jump;
				leg.last = now.eye;
				leg.passed = arrived.apply(now.eye);
			}
			if (!leg.passed && route != null) {
				SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "%s %s, %s : bloqué, œil %.2f %.2f %.2f, %s", TAG, label, part, leg.last.x, leg.last.y, leg.last.z,
					seen.attached ? "à bord" : "libre"));
			}
			return leg;
		}

		private void keep(Keys keys) {
			Keys wanted = keys.landed ? new Keys(false, !held.up, false) : keys.up && !held.up && sinceUp < JUMP_PAUSE ? new Keys(keys.forward, false, keys.down) : keys;
			sinceUp = wanted.up && !held.up ? 0 : sinceUp + 1;
			toggle(held.forward, wanted.forward, options -> options.keyUp);
			toggle(held.up, wanted.up, options -> options.keyJump);
			toggle(held.down, wanted.down, options -> options.keyShift);
			held = new Keys(wanted.forward, wanted.up, wanted.down, keys.landed);
		}

		private void toggle(boolean before, boolean wanted, Function<Options, KeyMapping> key) {
			if (wanted && !before) {
				context.getInput().holdKey(key);
			} else if (!wanted && before) {
				context.getInput().releaseKey(key);
			}
		}
	}

	private static ShipTransform pose(LocalPlayer player, int shipId) {
		return ((ClientShipState) ShipManager.get(player.level()).byId(shipId).getClientExtension()).currentTransform();
	}

	private static Vec3 localEye(LocalPlayer player, int shipId, double height) {
		ShipAttachment attachment = ShipAttachable.of(player);
		return attachment != null ? attachment.feet.add(0.0, height, 0.0) : pose(player, shipId).toLocal(player.position().add(0.0, height, 0.0));
	}

	private static Seen see(LocalPlayer player, Quaternionf camera, @Nullable Integer shipId) {
		return new Seen(ShipAttachable.isAttached(player), shipId == null ? Vec3.ZERO : localEye(player, shipId, player.getEyeHeight(Pose.STANDING)), player.getPose() == Pose.STANDING, new Quaternionf(camera),
			player.getHealth(), player.getAbilities().flying);
	}

	/**
	 * Regard et touches pour suivre {@code route}, l'écart à son axe d'abord : le regard
	 * droit dessus en jetpack ; en vol créatif, le lacet, et la montée ou la descente par petits appuis (axes du monde s'il est libre, du
	 * vaisseau à bord).
	 */
	private static Keys aim(LocalPlayer player, int shipId, Mode mode, Route route) {
		ShipEntity ship = ShipManager.get(player.level()).byId(shipId);
		ShipTransform pose = pose(player, shipId);
		ShipAttachment attachment = ShipAttachable.of(player);
		Vec3 eye = localEye(player, shipId, player.getEyeHeight(Pose.STANDING));
		Vec3 local = route.next.apply(eye).subtract(eye);
		Vec3 velocity = attachment != null ? attachment.velocity
			: pose.toLocalDir(player.getDeltaMovement().subtract(AttachFrames.pointVelocityPerTick(ship, pose, player.getEyePosition())));
		// Repère des touches : celui du vaisseau à bord, du monde sinon.
		Vec3 wanted = attachment != null ? local : pose.toWorldDir(local);
		Vec3 centred = local.scale(3.0).with(route.axis, local.get(route.axis));
		Vec3 heading = attachment != null ? centred : pose.toWorldDir(centred);
		Vec3 speed = attachment != null ? velocity : pose.toWorldDir(velocity);
		if (mode != Mode.FLIGHT) {
			Vec3 direction = heading.normalize();
			look(player, attachment, direction);
			return new Keys(wanted.length() > 0.05 && speed.dot(direction) < APPROACH, false, false);
		}
		if (!player.getAbilities().flying) {
			return new Keys(false, false, false, true);
		}
		Vec3 level = new Vec3(heading.x, 0.0, heading.z);
		boolean forward = level.length() > 0.06;
		if (forward) {
			look(player, attachment, level.normalize());
		}
		boolean slow = Math.abs(speed.y) < 0.03;
		return new Keys(forward && speed.dot(level.normalize()) < APPROACH, wanted.y > 0.6 || slow && wanted.y > 0.06, wanted.y < -0.6 || slow && wanted.y < -0.06);
	}

	/** Angle (degrés) dont le pilote vient de tourner le regard. */
	private static double asked;

	/** Roulis (degrés) d'une caméra par rapport à l'horizon du monde. */
	private static double roll(Quaternionf camera) {
		Vector3f right = camera.transform(new Vector3f(1.0F, 0.0F, 0.0F));
		Vector3f up = camera.transform(new Vector3f(0.0F, 1.0F, 0.0F));
		return Math.toDegrees(Math.atan2(right.y, up.y));
	}

	private static void look(LocalPlayer player, @Nullable ShipAttachment attachment, Vec3 direction) {
		float yaw = attachment != null ? attachment.yaw : player.getYRot();
		float pitch = attachment != null ? attachment.pitch : player.getXRot();
		asked = Math.toDegrees(Math.acos(Math.clamp(Vec3.directionFromRotation(pitch, yaw).dot(direction), -1.0, 1.0)));
		if (attachment != null) {
			attachment.yaw = AttachFrames.yawOf(direction);
			attachment.pitch = AttachFrames.pitchOf(direction);
		} else {
			player.setYRot(AttachFrames.yawOf(direction));
			player.setXRot(AttachFrames.pitchOf(direction));
		}
	}
}
