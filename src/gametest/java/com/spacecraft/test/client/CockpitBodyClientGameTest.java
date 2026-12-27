package com.spacecraft.test.client;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.blaze3d.vertex.PoseStack;
import com.spacecraft.SpaceCraft;
import com.spacecraft.camera.OrbitLimits;
import com.spacecraft.client.camera.CameraSettings;
import com.spacecraft.client.camera.OrbitCamera;
import com.spacecraft.client.ship.AttachedRendering;
import com.spacecraft.client.ship.ClientSeat;
import com.spacecraft.client.ship.ClientShipState;
import com.spacecraft.client.ship.PilotView;
import com.spacecraft.client.suit.BodyRendering;
import com.spacecraft.client.suit.SeatedRendering;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.block.ship.ControlSeat;
import com.spacecraft.content.block.ship.PilotSeatBlock;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.seat.WorldSeats;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.ShipSettings;
import com.spacecraft.ship.control.SeatFrame;
import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.lang.reflect.Array;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.CameraType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.HumanoidModel;
import net.minecraft.client.model.geom.ModelLayers;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.model.player.PlayerModel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.LivingEntityRenderer;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Quaterniond;
import org.joml.Quaternionf;
import org.joml.Vector3d;
import org.joml.Vector3f;
import org.jspecify.annotations.Nullable;

/**
 * Corps assis dans le repère du poste (COCKPIT_L_DESIGN, lot 5, décision D3) : le joueur local s'assoit au poste de pilotage dans
 * six orientations au sol (debout, tourné à l'est, nez en haut, nez en bas, à l'envers, sur le flanc), puis dans les mêmes six
 * orientations à bord d'un vaisseau incliné (tangage 30°, roulis 20°), puis au siège de pilotage tourné vers le haut.
 *
 * <p>À chaque fois, l'état de rendu est extrait comme pour le niveau (mixin K6), puis soumis par le vrai chemin de rendu
 * ({@code EntityRenderDispatcher#submit} : décalage de rendu, K7, {@code LivingEntityRenderer#submit}, {@code AvatarRenderer#scale})
 * à un collecteur qui relève la matrice du modèle du corps au moment de sa soumission. Le vrai {@code PlayerModel} (larges et fins)
 * et l'armure sont posés par {@code setupAnim} (mixin K9 : pose rentrée) et chaque cube passe par cette matrice puis par les parties
 * ({@code ModelPart#translateAndRotate}). Les sommets sont ramenés dans le repère de l'empreinte (px, x 0..16, y 0..32, z 0..48,
 * nez en z = 0). En pose neutre de chaque poste, le coup de chaque bras (à trois instants), un arc bandé, l'accroupissement (touche
 * de descente) et le gel sont mesurés aussi : ni le torse, ni les épaules, ni le pivot ne bougent.
 *
 * <p>Critères au poste de pilotage, pour toutes les orientations, le balancement des bras à ses deux extrêmes et la tête à toutes les
 * positions (regard du joueur de −110° à 110° de lacet et de −90° à 90° de tangage, que l'affichage borne) :
 * <ul>
 *   <li>chaque sommet dans l'emprise des 6 cases, avec 0,25 px de marge ;</li>
 *   <li>surtout, chaque cube à l'intérieur de la coque : séparé d'au moins 0,25 px de chaque pièce des gabarits installés
 *       ({@code template_cockpit_*}, flancs, verrière, pare-brise, toit, nez, plancher, pupitre et pédalier compris ; axes séparateurs
 *       des deux boîtes). Seuls le siège (le pilote est assis dessus) et la cloison derrière l'appui-tête (cachée par la tête et le toit
 *       opaque, jamais vue du dehors) sont mesurés à part ;</li>
 *   <li>les pointes des pieds derrière la face intérieure du nez (dos du pédalier) avec 0,25 px de marge ;</li>
 *   <li>la tête affichée dans ses bornes ({@link SeatedRendering#clampCockpitHead}), tournée dans le bon sens.</li>
 * </ul>
 * Au siège de pilotage tourné vers le haut : le corps au-dessus de l'assise, la tête sans bornes. Les boîtes mesurées par partie du
 * corps sont écrites dans {@code build/cockpit_pilot_envelope.json}.
 *
 * <p>Caméra vanilla (réglage {@code camera.mode = vanilla}) à bord : assis au poste du vaisseau incliné, à la troisième personne, la
 * caméra recule hors du poste : les cases des postes du vaisseau piloté n'arrêtent pas son recul, le reste de la coque si (derrière ce poste, rien :
 * recul vanilla entier ; l'arrêt sur la coque est vérifié par {@code CameraOrbitClientGameTest}).
 *
 * <p>Captures {@code cockpit_body_NN_*} : un pilote (second joueur fictif) au poste du vaisseau incliné, puis au siège de pilotage
 * tourné vers le haut.
 */
public class CockpitBodyClientGameTest implements FabricClientGameTest {
	private static final int GROUND = -60;
	/** Marge exigée à l'intérieur de la coque et de l'emprise (px). */
	private static final double MARGIN = 0.25;
	/** Rangée des postes au sol (sièges tous les 8 blocs vers l'est). */
	private static final BlockPos ROW = new BlockPos(0, GROUND, 0);
	/** Vaisseau : plancher à cette hauteur, postes tous les 6 blocs vers l'est. */
	private static final BlockPos SHIP_FLOOR = new BlockPos(0, GROUND + 20, 30);
	/** Siège de pilotage tourné vers le haut. */
	private static final BlockPos PILOT_SEAT = new BlockPos(-12, GROUND, 0);
	private static final ShapeOrientation[] ORIENTATIONS = {ShapeOrientation.NORTH_UP, ShapeOrientation.EAST_UP, ShapeOrientation.UP_SOUTH,
		ShapeOrientation.DOWN_NORTH, ShapeOrientation.NORTH_DOWN, ShapeOrientation.NORTH_EAST};
	/** Tangage et roulis du vaisseau (degrés). */
	private static final double SHIP_PITCH = 30.0;
	private static final double SHIP_ROLL = 20.0;
	/** Âges où le balancement avant-arrière des bras est à ses extrêmes ({@code sin(âge · 0,067) = ±1}). */
	private static final float[] BOB_AGES = {(float) (Math.PI / 2.0 / 0.067), (float) (3.0 * Math.PI / 2.0 / 0.067)};
	/**
	 * Pièces des gabarits ignorées par le critère de la coque, mesurées à part (préfixes des noms de {@code tools/maquettes/cockpit.json}) :
	 * le siège et la cloison derrière lui ; la « cloison du pédalier » est de la coque.
	 */
	private static final List<String> SEAT_PREFIXES = List.of("socle du siège", "coussin", "lèvre du coussin", "dossier", "bas du dossier", "appui-tête");
	private static final String BULKHEAD_PREFIX = "cloison [";
	private static final String PEDALS_PREFIX = "palonnier";
	/** Comptes exacts : une pièce ajoutée, perdue ou renommée doit être classée ici avant d'être mesurée. */
	private static final int SHELL_PIECES = 137;
	private static final int SEAT_PIECES = 7;
	private static final int BULKHEAD_PIECES = 2;

	// --- Géométrie ----------------------------------------------------------------------------------------

	/** Boîte convexe (repère de l'empreinte, px) : 8 sommets et 3 axes unitaires. */
	private record Box(String name, double[][] corners, double[][] axes) {
		double min(int axis) {
			double m = Double.POSITIVE_INFINITY;
			for (double[] c : corners) {
				m = Math.min(m, c[axis]);
			}
			return m;
		}

		double max(int axis) {
			double m = Double.NEGATIVE_INFINITY;
			for (double[] c : corners) {
				m = Math.max(m, c[axis]);
			}
			return m;
		}
	}

	/** Pièces de la coque (gabarits installés), nez intérieur, cloison et siège. */
	private record Hull(List<Box> shell, List<Box> bulkhead, List<Box> seat, double noseInnerZ) {
	}

	/** Écart minimal sur les axes séparateurs de deux boîtes (≥ 0 : séparées d'au moins cet écart ; < 0 : pénétration minimale). */
	private static double separation(Box a, Box b) {
		List<double[]> axes = new ArrayList<>(15);
		for (int i = 0; i < 3; i++) {
			axes.add(a.axes[i]);
			axes.add(b.axes[i]);
		}
		for (int i = 0; i < 3; i++) {
			for (int j = 0; j < 3; j++) {
				double[] u = a.axes[i];
				double[] v = b.axes[j];
				double[] c = {u[1] * v[2] - u[2] * v[1], u[2] * v[0] - u[0] * v[2], u[0] * v[1] - u[1] * v[0]};
				double n = Math.sqrt(c[0] * c[0] + c[1] * c[1] + c[2] * c[2]);
				if (n > 1.0e-6) {
					axes.add(new double[] {c[0] / n, c[1] / n, c[2] / n});
				}
			}
		}
		double best = Double.NEGATIVE_INFINITY;
		for (double[] axis : axes) {
			double minA = Double.POSITIVE_INFINITY;
			double maxA = Double.NEGATIVE_INFINITY;
			double minB = Double.POSITIVE_INFINITY;
			double maxB = Double.NEGATIVE_INFINITY;
			for (double[] p : a.corners) {
				double d = p[0] * axis[0] + p[1] * axis[1] + p[2] * axis[2];
				minA = Math.min(minA, d);
				maxA = Math.max(maxA, d);
			}
			for (double[] p : b.corners) {
				double d = p[0] * axis[0] + p[1] * axis[1] + p[2] * axis[2];
				minB = Math.min(minB, d);
				maxB = Math.max(maxB, d);
			}
			best = Math.max(best, Math.max(minB - maxA, minA - maxB));
		}
		return best;
	}

	/** Écart des boîtes englobantes alignées (borne inférieure de l'écart réel). */
	private static double aabbGap(Box a, Box b) {
		double gap = Double.NEGATIVE_INFINITY;
		for (int k = 0; k < 3; k++) {
			gap = Math.max(gap, Math.max(b.min(k) - a.max(k), a.min(k) - b.max(k)));
		}
		return gap;
	}

	/** Gabarits installés des 6 cases, en px de l'empreinte (case (x, y, z) décalée de 16 px par case). */
	private static Hull loadHull(Minecraft minecraft) {
		List<Box> shell = new ArrayList<>();
		List<Box> bulkhead = new ArrayList<>();
		List<Box> seat = new ArrayList<>();
		double noseInner = Double.NEGATIVE_INFINITY;
		for (int y = 0; y < 2; y++) {
			for (int z = 0; z < 3; z++) {
				String path = "models/block/template_cockpit_0" + y + z + ".json";
				Resource resource = minecraft.getResourceManager().getResource(Identifier.fromNamespaceAndPath(SpaceCraft.MOD_ID, path))
					.orElseThrow(() -> new AssertionError("gabarit absent : " + path));
				JsonObject model;
				try (Reader reader = resource.openAsReader()) {
					model = JsonParser.parseReader(reader).getAsJsonObject();
				} catch (IOException e) {
					throw new AssertionError("gabarit illisible : " + path, e);
				}
				for (JsonElement element : model.getAsJsonArray("elements")) {
					JsonObject e = element.getAsJsonObject();
					String name = e.has("name") ? e.get("name").getAsString() : path;
					Box box = elementBox(name, e, 0, 16 * y, 16 * z);
					if (SEAT_PREFIXES.stream().anyMatch(name::startsWith)) {
						seat.add(box);
					} else if (name.startsWith(BULKHEAD_PREFIX)) {
						bulkhead.add(box);
					} else {
						shell.add(box);
					}
					if (name.startsWith(PEDALS_PREFIX)) {
						noseInner = Math.max(noseInner, box.max(2));
					}
				}
			}
		}
		check(shell.size() == SHELL_PIECES && seat.size() == SEAT_PIECES && bulkhead.size() == BULKHEAD_PIECES && noseInner > 0,
			"gabarits du poste inattendus : " + shell.size() + " pièces de coque, " + seat.size() + " du siège, " + bulkhead.size() + " de la cloison, nez intérieur " + noseInner);
		return new Hull(shell, bulkhead, seat, noseInner);
	}

	/** Boîte d'un élément de modèle de bloc (rotation autour de son origine, règle de la main droite comme le cuiseur vanilla). */
	private static Box elementBox(String name, JsonObject e, double ox, double oy, double oz) {
		double[] from = vector(e.getAsJsonArray("from"));
		double[] to = vector(e.getAsJsonArray("to"));
		Quaterniond rotation = new Quaterniond();
		double[] origin = {0, 0, 0};
		if (e.has("rotation")) {
			JsonObject r = e.getAsJsonObject("rotation");
			double angle = Math.toRadians(r.get("angle").getAsDouble());
			origin = vector(r.getAsJsonArray("origin"));
			switch (r.get("axis").getAsString()) {
				case "x" -> rotation.rotationAxis(angle, 1, 0, 0);
				case "y" -> rotation.rotationAxis(angle, 0, 1, 0);
				default -> rotation.rotationAxis(angle, 0, 0, 1);
			}
		}
		double[][] corners = new double[8][];
		for (int i = 0; i < 8; i++) {
			Vector3d p = new Vector3d((i & 1) == 0 ? from[0] : to[0], (i & 2) == 0 ? from[1] : to[1], (i & 4) == 0 ? from[2] : to[2]);
			p.sub(origin[0], origin[1], origin[2]).rotate(rotation).add(origin[0] + ox, origin[1] + oy, origin[2] + oz);
			corners[i] = new double[] {p.x, p.y, p.z};
		}
		double[][] axes = new double[3][];
		for (int k = 0; k < 3; k++) {
			Vector3d a = new Vector3d(k == 0 ? 1 : 0, k == 1 ? 1 : 0, k == 2 ? 1 : 0).rotate(rotation);
			axes[k] = new double[] {a.x, a.y, a.z};
		}
		return new Box(name, corners, axes);
	}

	private static double[] vector(JsonArray array) {
		return new double[] {array.get(0).getAsDouble(), array.get(1).getAsDouble(), array.get(2).getAsDouble()};
	}

	// --- Mesure du corps ----------------------------------------------------------------------------------------

	/** Poste occupé, vu du client : repère poste → monde, œil attendu (monde) et décalage de l'empreinte (px, centre de la case du siège). */
	private record SeatView(Quaterniond frame, Vec3 eye, double eyeUp, double eyeBack, boolean cockpit, double centerZ) {
	}

	/** Bilan des mesures d'un ou plusieurs états. */
	private static final class Tally {
		double hull = Double.POSITIVE_INFINITY;
		String hullWhere = "";
		double footprint = Double.POSITIVE_INFINITY;
		String footprintWhere = "";
		double nose = Double.POSITIVE_INFINITY;
		double bulkhead = Double.POSITIVE_INFINITY;
		String bulkheadWhere = "";
		double seat = Double.POSITIVE_INFINITY;
		double armor = Double.POSITIVE_INFINITY;
		String armorWhere = "";
		int states;
		final Map<String, double[]> parts = new LinkedHashMap<>();
		final List<String> failures = new ArrayList<>();

		void part(String name, Box box) {
			double[] b = parts.computeIfAbsent(name, k -> new double[] {1e9, 1e9, 1e9, -1e9, -1e9, -1e9});
			for (int k = 0; k < 3; k++) {
				b[k] = Math.min(b[k], box.min(k));
				b[k + 3] = Math.max(b[k + 3], box.max(k));
			}
		}

		void fail(String message) {
			if (failures.size() < 20) {
				failures.add(message);
			}
		}
	}

	/** Modèles mesurés : joueur à bras larges et à bras fins, et l'armure (casque, plastron, jambières, bottes). */
	private record Models(PlayerModel wide, PlayerModel slim, List<PlayerModel> armor) {
	}

	private static Models models(Minecraft minecraft) {
		var set = minecraft.getEntityModels();
		// Comme AvatarRenderer : l'armure est un PlayerModel cuit des couches d'armure.
		List<PlayerModel> armor = new ArrayList<>();
		armor.add(new PlayerModel(set.bakeLayer(ModelLayers.PLAYER_ARMOR.head()), false));
		armor.add(new PlayerModel(set.bakeLayer(ModelLayers.PLAYER_ARMOR.chest()), false));
		armor.add(new PlayerModel(set.bakeLayer(ModelLayers.PLAYER_ARMOR.legs()), false));
		armor.add(new PlayerModel(set.bakeLayer(ModelLayers.PLAYER_ARMOR.feet()), false));
		return new Models(new PlayerModel(set.bakeLayer(ModelLayers.PLAYER), false), new PlayerModel(set.bakeLayer(ModelLayers.PLAYER_SLIM), true),
			armor);
	}

	/** Poste occupé par le joueur local (client), ou null. */
	private static @Nullable SeatView seatView(Minecraft minecraft) {
		LocalPlayer player = minecraft.player;
		ShipEntity ship = PilotView.pilotedShip();
		BlockPos seat;
		BlockState state;
		Quaterniond frame;
		Vector3d eye;
		if (ship != null) {
			seat = ship.seats().seatOf(player.getId());
			if (!(ship.getClientExtension() instanceof ClientShipState shipState) || Double.isNaN(shipState.playbackTick())) {
				return null;
			}
			state = ship.getBlockState(seat);
			var pose = shipState.renderTransform(1.0F);
			frame = SeatFrame.rotation(SeatFrame.orientation(state), new Quaterniond()).premul(pose.rotation());
			eye = pose.localToWorld(SeatFrame.eyeLocal(seat, state, new Vector3d()), new Vector3d());
		} else if (ClientSeat.worldSeat() != null) {
			seat = ClientSeat.worldSeat().seatPos();
			state = minecraft.level.getBlockState(seat);
			frame = SeatFrame.rotation(SeatFrame.orientation(state), new Quaterniond());
			eye = SeatFrame.eyeLocal(seat, state, new Vector3d());
		} else {
			return null;
		}
		ControlSeat control = ControlSeat.orDefault(state);
		boolean cockpit = !(control instanceof PilotSeatBlock);
		return new SeatView(frame, new Vec3(eye.x, eye.y, eye.z), control.eyeUp(), control.eyeBack(), cockpit, cockpit ? 24.0 : 8.0);
	}

	/**
	 * Regarde dans la direction {@code (lacet, tangage)} du repère du poste (degrés ; lacet positif à droite, tangage positif vers le
	 * bas) : angles vanilla du joueur local, interpolation comprise, entre deux ticks.
	 */
	private static void lookInSeat(LocalPlayer player, Quaterniond frame, double yaw, double pitch) {
		double y = Math.toRadians(yaw);
		double p = Math.toRadians(pitch);
		Vector3d look = frame.transform(new Vector3d(Math.sin(y) * Math.cos(p), -Math.sin(p), -Math.cos(y) * Math.cos(p)));
		float worldYaw = (float) Math.toDegrees(Math.atan2(-look.x, look.z));
		float worldPitch = (float) Math.toDegrees(-Math.asin(Math.max(-1.0, Math.min(1.0, look.y))));
		player.setYRot(worldYaw);
		player.yRotO = worldYaw;
		player.setYHeadRot(worldYaw);
		player.yHeadRotO = worldYaw;
		player.setXRot(worldPitch);
		player.xRotO = worldPitch;
	}

	/** Variante de l'état de rendu mesurée en pose neutre : coup de bras, objet utilisé. */
	private record Variant(String name, Consumer<AvatarRenderState> setup) {
	}

	private static final Variant BASE = new Variant("", state -> {
	});

	/** Coup de chaque bras à trois instants, et arc bandé (objet utilisé des deux mains). */
	private static List<Variant> variants() {
		List<Variant> variants = new ArrayList<>();
		variants.add(BASE);
		for (HumanoidArm arm : HumanoidArm.values()) {
			for (float t : new float[] {0.25F, 0.5F, 0.75F}) {
				variants.add(new Variant(String.format(Locale.ROOT, ", coup du bras %s à %.2f", arm.getSerializedName(), t), state -> {
					state.attackArm = arm;
					state.attackTime = t;
				}));
			}
		}
		variants.add(new Variant(", arc bandé", state -> {
			state.isUsingItem = true;
			state.useItemHand = InteractionHand.MAIN_HAND;
			state.rightArmPose = HumanoidModel.ArmPose.BOW_AND_ARROW;
		}));
		return variants;
	}

	/**
	 * Extrait l'état de rendu du joueur local pour le regard {@code (lacet, tangage)} du poste, vérifie la donnée de corps, l'œil, la
	 * tête affichée (bornée au poste de pilotage, dans le bon sens), puis mesure tous les cubes des modèles (deux âges de balancement).
	 * {@code parts} : boîtes par partie à cumuler dans {@code tally} (pose neutre seulement), sinon seule la marge compte.
	 */
	private static void measure(Minecraft minecraft, Hull hull, Models models, SeatView seat, String where, double yaw, double pitch, Tally tally,
		boolean parts) {
		measure(minecraft, hull, models, seat, where, yaw, pitch, tally, parts, List.of(BASE));
	}

	/** Comme {@link #measure(Minecraft, Hull, Models, SeatView, String, double, double, Tally, boolean)}, pour chaque variante. */
	private static void measure(Minecraft minecraft, Hull hull, Models models, SeatView seat, String where, double yaw, double pitch, Tally tally,
		boolean parts, List<Variant> variants) {
		LocalPlayer player = minecraft.player;
		lookInSeat(player, seat.frame, yaw, pitch);
		AvatarRenderState state = (AvatarRenderState) LevelRenderStates.create(minecraft, player, 1.0F);
		String label = String.format(Locale.ROOT, "%s, regard (%.0f°, %.0f°)", where, yaw, pitch);
		BodyRendering.BodyRender body = state.getData(BodyRendering.BODY);
		if (body == null || state.getData(AttachedRendering.SHIP_FRAME) != null) {
			tally.fail(label + " : corps non posé dans le repère du poste (donnée BODY " + body + ")");
			return;
		}
		if ((state.getData(SeatedRendering.COCKPIT_POSE) != null) != seat.cockpit) {
			tally.fail(label + " : pose rentrée " + (seat.cockpit ? "absente" : "présente hors du poste de pilotage"));
		}
		Vec3 eye = new Vec3(state.x, state.y + body.pivot(), state.z);
		if (eye.distanceTo(seat.eye) > 1.0e-3) {
			tally.fail(label + " : œil rendu " + eye + " au lieu de " + seat.eye);
		}
		if (state.deathTime > 0.0F || state.isFallFlying || state.swimAmount != 0.0F || state.isUpsideDown || state.isAutoSpinAttack) {
			tally.fail(label + " : pose de rendu inattendue (mort, vol plané, nage, à l'envers)");
		}
		if (seat.cockpit) {
			float limit = SeatedRendering.cockpitYawLimit(state.xRot);
			if (state.xRot < -SeatedRendering.COCKPIT_HEAD_PITCH_UP - 1.0e-3 || state.xRot > SeatedRendering.COCKPIT_HEAD_PITCH_DOWN + 1.0e-3
				|| Math.abs(state.yRot) > limit + 1.0e-3) {
				tally.fail(String.format(Locale.ROOT, "%s : tête affichée hors bornes (%.2f°, %.2f°)", label, state.yRot, state.xRot));
			}
		}
		Matrix4f submitted = submittedPose(minecraft, state, eye);
		if (submitted == null) {
			tally.fail(label + " : modèle du corps non soumis par le rendu");
			return;
		}
		Quaterniond toSeat = new Quaterniond(seat.frame).conjugate();
		List<HumanoidModel<?>> bodies = List.of(models.wide, models.slim);
		for (Variant variant : variants) {
			AvatarRenderState posed = (AvatarRenderState) LevelRenderStates.create(minecraft, player, 1.0F);
			variant.setup.accept(posed);
			String variantLabel = label + variant.name;
			tally.states++;
			for (float age : BOB_AGES) {
				posed.ageInTicks = age;
				for (HumanoidModel<?> model : bodies) {
					List<Box> boxes = boxes(posed, model, submitted, toSeat, seat);
					for (Box box : boxes) {
						check(hull, box, variantLabel, tally, false);
						if (parts) {
							tally.part(box.name, box);
						}
					}
					if (model == models.wide && variant == BASE) {
						headDirection(boxes, variantLabel, yaw, pitch, posed, tally, seat.cockpit);
					}
				}
				for (PlayerModel armor : models.armor) {
					for (Box box : boxes(posed, armor, submitted, toSeat, seat)) {
						check(hull, box, variantLabel + " (armure)", tally, true);
					}
				}
			}
		}
	}

	/**
	 * Matrice du modèle du corps au moment où le vrai rendu le soumet ({@code EntityRenderDispatcher#submit} : décalage de rendu, K7,
	 * {@code LivingEntityRenderer#submit}, {@code AvatarRenderer#scale}), repère monde relatif à l'œil attendu, ou null. Relevée par un
	 * collecteur qui ne dessine rien. Les bras fins et l'armure (couche d'armure, même pile) passent par la même matrice.
	 */
	private static @Nullable Matrix4f submittedPose(Minecraft minecraft, AvatarRenderState state, Vec3 eye) {
		var dispatcher = minecraft.getEntityRenderDispatcher();
		EntityRenderer<?, ? super AvatarRenderState> renderer = dispatcher.getRenderer(state);
		Object bodyModel = renderer instanceof LivingEntityRenderer<?, ?, ?> living ? living.getModel() : null;
		Matrix4f[] captured = new Matrix4f[1];
		SubmitNodeCollector recorder = (SubmitNodeCollector) Proxy.newProxyInstance(SubmitNodeCollector.class.getClassLoader(),
			new Class<?>[] {SubmitNodeCollector.class}, (proxy, method, args) -> {
				if (method.getDeclaringClass() == Object.class) {
					return switch (method.getName()) {
						case "equals" -> proxy == args[0];
						case "hashCode" -> System.identityHashCode(proxy);
						default -> "collecteur de test";
					};
				}
				if (method.getName().equals("submitModel") && args != null && args.length > 2 && args[0] == bodyModel && captured[0] == null) {
					for (Object arg : args) {
						if (arg instanceof PoseStack stack) {
							captured[0] = new Matrix4f(stack.last().pose());
							break;
						}
					}
				}
				Class<?> type = method.getReturnType();
				if (type == void.class) {
					return null;
				}
				if (type.isInstance(proxy)) {
					return proxy;
				}
				return type.isPrimitive() ? Array.get(Array.newInstance(type, 1), 0) : null;
			});
		dispatcher.submit(state, new CameraRenderState(), state.x - eye.x, state.y - eye.y, state.z - eye.z, new PoseStack(), recorder);
		return captured[0];
	}

	/**
	 * Accroupi (touche de descente enfoncée, encore assis) et gelé : ni pose accroupie, ni tremblement, pivot à la hauteur d'œil debout
	 * et œil rendu au poste, la monture ayant replacé le joueur avec sa hauteur d'œil d'accroupi.
	 */
	private static void crouchedAndFrozen(Minecraft minecraft, SeatView seat, String where, Tally tally) {
		LocalPlayer player = minecraft.player;
		Entity vehicle = player.getVehicle();
		float standing = player.getEyeHeight(Pose.STANDING);
		player.setPose(Pose.CROUCHING);
		player.setTicksFrozen(player.getTicksRequiredToFreeze());
		vehicle.positionRider(player);
		try {
			String label = where + ", accroupi et gelé";
			if (player.getEyeHeight() > standing - 0.1F || !player.isFullyFrozen()) {
				tally.fail(label + " : le joueur n'est ni accroupi ni gelé (banc)");
				return;
			}
			AvatarRenderState state = (AvatarRenderState) LevelRenderStates.create(minecraft, player, 1.0F);
			BodyRendering.BodyRender body = state.getData(BodyRendering.BODY);
			if (body == null || state.isCrouching || state.isFullyFrozen || state.isUpsideDown) {
				tally.fail(label + " : corps non posé, accroupi, gelé ou retourné");
				return;
			}
			Vec3 eye = new Vec3(state.x, state.y + body.pivot(), state.z);
			if (Math.abs(body.pivot() - standing) > 1.0e-6 || eye.distanceTo(seat.eye) > 1.0e-3) {
				tally.fail(String.format(Locale.ROOT, "%s : pivot %.3f au lieu de %.3f, œil rendu %s au lieu de %s", label, body.pivot(), standing, eye,
					seat.eye));
			}
		} finally {
			player.setTicksFrozen(0);
			player.setPose(Pose.STANDING);
			vehicle.positionRider(player);
		}
	}

	/**
	 * Cubes du modèle posé pour l'état {@code state}, dans le repère de l'empreinte (px) ; {@code submitted} : matrice du modèle relevée
	 * sur le vrai rendu ({@link #submittedPose}).
	 */
	@SuppressWarnings({"unchecked", "rawtypes"})
	private static List<Box> boxes(AvatarRenderState state, HumanoidModel model, Matrix4f submitted, Quaterniond toSeat, SeatView seat) {
		model.setupAnim(state);
		PoseStack pose = new PoseStack();
		pose.last().pose().set(submitted);
		List<Box> boxes = new ArrayList<>();
		ModelPart root = model.root();
		root.visit(pose, (part, path, index, cube) -> {
			if (cube.polygons.length == 0) {
				return;
			}
			float[] min = {Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY};
			float[] max = {Float.NEGATIVE_INFINITY, Float.NEGATIVE_INFINITY, Float.NEGATIVE_INFINITY};
			for (ModelPart.Polygon polygon : cube.polygons) {
				for (ModelPart.Vertex vertex : polygon.vertices()) {
					float[] v = {vertex.worldX(), vertex.worldY(), vertex.worldZ()};
					for (int k = 0; k < 3; k++) {
						min[k] = Math.min(min[k], v[k]);
						max[k] = Math.max(max[k], v[k]);
					}
				}
			}
			Matrix4f matrix = part.pose();
			double[][] corners = new double[8][];
			for (int i = 0; i < 8; i++) {
				Vector3f p = matrix.transformPosition((i & 1) == 0 ? min[0] : max[0], (i & 2) == 0 ? min[1] : max[1], (i & 4) == 0 ? min[2] : max[2],
					new Vector3f());
				corners[i] = toFootprint(new Vector3d(p.x, p.y, p.z), toSeat, seat);
			}
			double[][] axes = new double[3][];
			for (int k = 0; k < 3; k++) {
				Vector3f a = matrix.transformDirection(k == 0 ? 1 : 0, k == 1 ? 1 : 0, k == 2 ? 1 : 0, new Vector3f()).normalize();
				Vector3d d = toSeat.transform(new Vector3d(a.x, a.y, a.z));
				axes[k] = new double[] {d.x, d.y, d.z};
			}
			String name = path.isEmpty() ? "root" : path.substring(path.lastIndexOf('/') + 1);
			boxes.add(new Box(name, corners, axes));
		});
		return boxes;
	}

	/** Point monde relatif à l'œil → px de l'empreinte du poste (centre de la case du siège en (8, 8, centerZ)). */
	private static double[] toFootprint(Vector3d relative, Quaterniond toSeat, SeatView seat) {
		Vector3d q = toSeat.transform(relative).add(0.0, seat.eyeUp, seat.eyeBack);
		return new double[] {8.0 + 16.0 * q.x, 8.0 + 16.0 * q.y, seat.centerZ + 16.0 * q.z};
	}

	/** Critères d'un cube : emprise, coque, nez (jambes), et mesures à part (cloison, siège) ; armure : marge seulement relevée. */
	private static void check(Hull hull, Box box, String label, Tally tally, boolean armor) {
		double worstHull = Double.POSITIVE_INFINITY;
		String worstElement = "";
		for (Box element : hull.shell) {
			double gap = aabbGap(box, element);
			if (gap < 2.0) {
				gap = separation(box, element);
			}
			if (gap < worstHull) {
				worstHull = gap;
				worstElement = element.name;
			}
		}
		if (armor) {
			if (worstHull < tally.armor) {
				tally.armor = worstHull;
				tally.armorWhere = label + " : " + box.name + " / " + worstElement;
			}
			return;
		}
		if (worstHull < tally.hull) {
			tally.hull = worstHull;
			tally.hullWhere = label + " : " + box.name + " / " + worstElement;
		}
		if (worstHull < MARGIN) {
			tally.fail(String.format(Locale.ROOT, "%s : %s à %.3f px de « %s » (coque, %.2f px exigés)", label, box.name, worstHull, worstElement, MARGIN));
		}
		double[] size = {16.0, 32.0, 48.0};
		for (int k = 0; k < 3; k++) {
			double m = Math.min(box.min(k), size[k] - box.max(k));
			if (m < tally.footprint) {
				tally.footprint = m;
				tally.footprintWhere = label + " : " + box.name + " (axe " + "xyz".charAt(k) + ")";
			}
			if (m < MARGIN) {
				tally.fail(String.format(Locale.ROOT, "%s : %s hors de l'emprise sur %c (%.3f px)", label, box.name, "xyz".charAt(k), m));
			}
		}
		if (box.name.endsWith("leg") || box.name.endsWith("pants")) {
			double nose = box.min(2) - hull.noseInnerZ;
			tally.nose = Math.min(tally.nose, nose);
			if (nose < MARGIN) {
				tally.fail(String.format(Locale.ROOT, "%s : %s à %.3f px de la face intérieure du nez (z = %.2f)", label, box.name, nose, hull.noseInnerZ));
			}
		}
		for (Box element : hull.bulkhead) {
			double gap = separation(box, element);
			if (gap < tally.bulkhead) {
				tally.bulkhead = gap;
				tally.bulkheadWhere = label + " : " + box.name;
			}
		}
		if (!box.name.endsWith("leg") && !box.name.endsWith("pants")) {
			for (Box element : hull.seat) {
				tally.seat = Math.min(tally.seat, separation(box, element));
			}
		}
	}

	/** Sens de la tête affichée : regard à droite → face vers +x de l'empreinte, regard vers le bas → face vers le bas. */
	private static void headDirection(List<Box> boxes, String label, double yaw, double pitch, AvatarRenderState state, Tally tally, boolean cockpit) {
		Box head = boxes.stream().filter(b -> b.name.equals("head")).findFirst().orElse(null);
		if (head == null) {
			tally.fail(label + " : pas de tête");
			return;
		}
		// Face du modèle : −z local (troisième axe, opposé).
		double[] face = {-head.axes[2][0], -head.axes[2][1], -head.axes[2][2]};
		if (Math.abs(yaw) >= 10.0 && Math.abs(pitch) <= 30.0 && Math.signum(face[0]) != Math.signum(yaw)) {
			tally.fail(String.format(Locale.ROOT, "%s : tête tournée du mauvais côté (face x %.3f, lacet affiché %.2f°)", label, face[0], state.yRot));
		}
		if (Math.abs(pitch) >= 10.0 && Math.abs(yaw) <= 20.0 && Math.signum(-face[1]) != Math.signum(pitch)) {
			tally.fail(String.format(Locale.ROOT, "%s : tête penchée du mauvais côté (face y %.3f, tangage affiché %.2f°)", label, face[1], state.xRot));
		}
		if (!cockpit && Math.abs(yaw) <= 90.0 && Math.abs(pitch) < 1.0 && Math.abs(state.yRot - yaw) > 0.5) {
			tally.fail(String.format(Locale.ROOT, "%s : tête bornée au siège de pilotage (lacet affiché %.2f°)", label, state.yRot));
		}
	}

	/** Regards mesurés : grille fine (pose neutre comprise) ou grossière, plus les coins des bornes. */
	private static List<double[]> looks(boolean fine) {
		List<double[]> looks = new ArrayList<>();
		looks.add(new double[] {0.0, 0.0});
		double step = fine ? 5.0 : 15.0;
		for (double pitch = -90.0; pitch <= 90.0 + 1.0e-9; pitch += step) {
			for (double yaw = -110.0; yaw <= 110.0 + 1.0e-9; yaw += step) {
				looks.add(new double[] {yaw, pitch});
			}
		}
		for (double pitch = -20.0; pitch <= 60.0; pitch += fine ? 1.0 : 10.0) {
			float limit = SeatedRendering.cockpitYawLimit((float) pitch);
			for (double k = -1.0; k <= 1.0; k += fine ? 0.125 : 0.5) {
				looks.add(new double[] {k * limit, pitch});
			}
		}
		looks.add(new double[] {105.0, 90.0});
		looks.add(new double[] {-105.0, -90.0});
		return looks;
	}

	// --- Scénario ------------------------------------------------------------------------------------------------

	@Override
	public void runTest(ClientGameTestContext context) {
		if (!ClientTestFilter.enabled(this)) {
			return;
		}
		boolean gravity = ShipSettings.gravityEnabled;
		ShipSettings.gravityEnabled = false;
		context.runOnClient(CockpitBodyClientGameTest::restoreCamera);
		try (TestSingleplayerContext world = context.worldBuilder().create()) {
			TestServerContext server = world.getServer();
			server.runCommand("time set noon");
			server.runCommand("weather clear");
			server.runCommand("gamerule advance_time false");
			server.runCommand("gamemode creative @a");
			context.runOnClient(minecraft -> {
				HudVisibility.hide(minecraft, true);
				minecraft.options.keyShift.setDown(false);
			});
			Hull hull = context.computeOnClient(CockpitBodyClientGameTest::loadHull);
			Models models = context.computeOnClient(CockpitBodyClientGameTest::models);
			log(String.format(Locale.ROOT, "coque : %d pièces, cloison %d, siège %d, face intérieure du nez z = %.2f px", hull.shell.size(),
				hull.bulkhead.size(), hull.seat.size(), hull.noseInnerZ));
			Tally neutral = new Tally();
			Tally ground = ground(context, world, server, hull, models, neutral);
			ShipBench bench = ship(context, world, server, hull, models);
			Tally pilotSeat = pilotSeat(context, world, server, hull, models);
			double vanillaCamera = vanillaCamera(context, server, bench);
			writeEnvelope(neutral, ground, bench.tally, pilotSeat, vanillaCamera, hull);
			try {
				captures(context, world, server, bench);
			} finally {
				// Un joueur fictif resté connecté bloquerait la fermeture du monde.
				server.runOnServer(CockpitGalleryClientGameTest::removeFakePilot);
			}
			List<String> failures = new ArrayList<>();
			failures.addAll(ground.failures);
			failures.addAll(bench.tally.failures);
			failures.addAll(pilotSeat.failures);
			if (vanillaCamera < 2.0) {
				failures.add(String.format(Locale.ROOT, "caméra vanilla à bord : bloquée à %.3f bloc de l'œil par le poste", vanillaCamera));
			}
			check(failures.isEmpty(), "corps assis : " + String.join(" ; ", failures));
		} finally {
			ShipSettings.gravityEnabled = gravity;
			context.runOnClient(minecraft -> {
				restoreCamera(minecraft);
				HudVisibility.hide(minecraft, false);
			});
		}
	}

	/** Six orientations au sol (grille du monde), regard fin pour le poste debout, grossier pour les autres. */
	private static Tally ground(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server, Hull hull, Models models,
		Tally neutral) {
		server.runCommand("tp @a " + (ROW.getX() + 20.5) + " " + GROUND + " 14.5 180 10");
		context.waitTicks(10);
		world.getConnection().waitForChunksRender();
		Tally tally = new Tally();
		for (int i = 0; i < ORIENTATIONS.length; i++) {
			ShapeOrientation orientation = ORIENTATIONS[i];
			int[] bounds = CockpitGalleryClientGameTest.cockpit().spec().footprint().bounds(orientation);
			BlockPos seat = new BlockPos(ROW.getX() + 8 * i, GROUND - bounds[1], ROW.getZ());
			CockpitGalleryClientGameTest.place(server, seat, orientation, BuildStage.COMPLETE);
			context.waitTicks(5);
			sitInWorld(context, server, seat);
			String where = "sol, " + orientation.getSerializedName();
			boolean fine = orientation == ShapeOrientation.NORTH_UP;
			context.runOnClient(minecraft -> {
				SeatView view = seatView(minecraft);
				check(view != null && view.cockpit, where + " : le joueur n'est pas assis au poste");
				measure(minecraft, hull, models, view, where, 0.0, 0.0, neutral, true);
				measure(minecraft, hull, models, view, where, 0.0, 0.0, tally, false, variants());
				crouchedAndFrozen(minecraft, view, where, tally);
				for (double[] look : looks(fine)) {
					measure(minecraft, hull, models, view, where, look[0], look[1], tally, true);
				}
			});
			report(where, tally);
			stand(context, server);
		}
		return tally;
	}

	/** Banc du vaisseau incliné : identifiant (serveur), postes locaux par orientation, bilan. */
	private record ShipBench(int shipId, Map<ShapeOrientation, BlockPos> seats, Tally tally) {
	}

	/**
	 * Vaisseau de six postes (mêmes orientations, chacun posé sur un plancher d'armure qui les relie), assemblé, incliné (tangage 30°,
	 * roulis 20°), immobile sans gravité ; le joueur s'assoit à chaque poste.
	 */
	private static ShipBench ship(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server, Hull hull, Models models) {
		int last = SHIP_FLOOR.getX() + 6 * (ORIENTATIONS.length - 1);
		server.runCommand("tp @a " + (SHIP_FLOOR.getX() + 15.5) + " " + (SHIP_FLOOR.getY() + 2) + " " + (SHIP_FLOOR.getZ() + 14.5) + " 180 10");
		context.waitTicks(10);
		world.getConnection().waitForChunksRender();
		server.runCommand("fill " + (SHIP_FLOOR.getX() - 3) + " " + SHIP_FLOOR.getY() + " " + (SHIP_FLOOR.getZ() - 3) + " " + (last + 3) + " "
			+ SHIP_FLOOR.getY() + " " + (SHIP_FLOOR.getZ() + 3) + " spacecraft:heavy_armor_block");
		for (int i = 0; i < ORIENTATIONS.length; i++) {
			int[] bounds = CockpitGalleryClientGameTest.cockpit().spec().footprint().bounds(ORIENTATIONS[i]);
			CockpitGalleryClientGameTest.place(server, new BlockPos(SHIP_FLOOR.getX() + 6 * i, SHIP_FLOOR.getY() + 1 - bounds[1], SHIP_FLOOR.getZ()),
				ORIENTATIONS[i], BuildStage.COMPLETE);
		}
		context.waitTicks(5);
		server.runCommand("spacecraft ship assemble " + SHIP_FLOOR.getX() + " " + SHIP_FLOOR.getY() + " " + SHIP_FLOOR.getZ());
		context.waitTicks(5);
		int shipId = server.computeOnServer(s -> {
			ShipEntity ship = ShipManager.get(s.overworld()).ships().iterator().next();
			ship.setPose(ship.getTransform().position(), new Quaterniond().rotationYXZ(0.0, Math.toRadians(SHIP_PITCH), Math.toRadians(SHIP_ROLL)));
			ship.stopMotion();
			return ship.getId();
		});
		Map<ShapeOrientation, BlockPos> seats = server.computeOnServer(s -> {
			ShipEntity ship = (ShipEntity) s.overworld().getEntity(shipId);
			Map<ShapeOrientation, BlockPos> found = new LinkedHashMap<>();
			ship.getStorage().forEachBlock((x, y, z, state) -> {
				if (ControlSeat.isOperationalSeat(state)) {
					found.put(SeatFrame.orientation(state), new BlockPos(x, y, z));
				}
			});
			return found;
		});
		check(seats.size() == ORIENTATIONS.length, "vaisseau : " + seats.size() + " postes trouvés sur " + ORIENTATIONS.length + " : " + seats);
		context.waitTicks(20);
		Tally tally = new Tally();
		for (ShapeOrientation orientation : ORIENTATIONS) {
			BlockPos seat = seats.get(orientation);
			context.waitTicks(ShipEntity.SEAT_CHANGE_COOLDOWN_TICKS + 2);
			String result = server.computeOnServer(s -> {
				ShipEntity ship = (ShipEntity) s.overworld().getEntity(shipId);
				ServerPlayer player = s.getPlayerList().getPlayers().getFirst();
				InteractionResult r = ship.trySeat(player, seat);
				return r + " poste " + ship.seats().seatOf(player.getId());
			});
			context.waitFor(minecraft -> PilotView.pilotedShip() != null && seat.equals(PilotView.pilotedShip().seats().seatOf(minecraft.player.getId())),
				100);
			context.waitTicks(3);
			String where = "vaisseau incliné, " + orientation.getSerializedName();
			log(where + " : assis (" + result + ")");
			context.runOnClient(minecraft -> {
				SeatView view = seatView(minecraft);
				check(view != null && view.cockpit, where + " : le joueur n'est pas assis au poste");
				measure(minecraft, hull, models, view, where, 0.0, 0.0, tally, false, variants());
				crouchedAndFrozen(minecraft, view, where, tally);
				for (double[] look : looks(false)) {
					measure(minecraft, hull, models, view, where, look[0], look[1], tally, false);
				}
			});
			report(where, tally);
		}
		return new ShipBench(shipId, seats, tally);
	}

	/** Siège de pilotage tourné vers le haut, au sol : corps au-dessus de l'assise, tête sans bornes. */
	private static Tally pilotSeat(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server, Hull hull, Models models) {
		server.runOnServer(s -> s.getPlayerList().getPlayers().getFirst().stopRiding());
		context.waitFor(minecraft -> !ClientSeat.isSeated(), 40);
		server.runCommand("tp @a " + (PILOT_SEAT.getX() + 0.5) + " " + GROUND + " " + (PILOT_SEAT.getZ() + 6.5) + " 180 10");
		context.waitTicks(10);
		world.getConnection().waitForChunksRender();
		server.runCommand("setblock " + PILOT_SEAT.getX() + " " + PILOT_SEAT.getY() + " " + PILOT_SEAT.getZ() + " spacecraft:pilot_seat[facing=up]");
		context.waitTicks(5);
		sitInWorld(context, server, PILOT_SEAT);
		Tally tally = new Tally();
		// Pièces basses du siège tourné au nord (px, PilotSeatBlock) : plateau, fût, assise. Le tronc, les bras et la tête restent
		// au-dessus de l'assise, les jambes au-dessus du plateau et du fût (0,5 px de jeu).
		double[][] seatBoxes = {{1, 0, 1, 15, 2, 15}, {5, 2, 3, 11, 5, 12}, {4, 5, 2, 12, PilotSeatBlock.SEAT_TOP_PX, 12}};
		List<Box> cushion = new ArrayList<>();
		for (double[] b : seatBoxes) {
			JsonObject e = new JsonObject();
			e.add("from", array(b[0], b[1], b[2]));
			e.add("to", array(b[3], b[4], b[5]));
			cushion.add(elementBox("assise", e, 0, 0, 0));
		}
		context.runOnClient(minecraft -> {
			SeatView view = seatView(minecraft);
			check(view != null && !view.cockpit, "siège de pilotage : le joueur n'est pas assis");
			Hull open = new Hull(List.of(), List.of(), List.of(), Double.NEGATIVE_INFINITY);
			for (double[] look : looks(false)) {
				Tally local = new Tally();
				measure(minecraft, open, models, view, "siège de pilotage (haut)", look[0], look[1], local, false);
				tally.failures.addAll(local.failures.stream().filter(f -> !f.contains("emprise")).toList());
				tally.states += local.states;
			}
			// Corps au-dessus de l'assise, pose neutre et regard extrême.
			for (double[] look : new double[][] {{0, 0}, {80, 40}, {-80, -60}}) {
				lookInSeat(minecraft.player, view.frame, look[0], look[1]);
				AvatarRenderState state = (AvatarRenderState) LevelRenderStates.create(minecraft, minecraft.player, 1.0F);
				BodyRendering.BodyRender body = state.getData(BodyRendering.BODY);
				Quaterniond toSeat = new Quaterniond(view.frame).conjugate();
				Vec3 eye = new Vec3(state.x, state.y + body.pivot(), state.z);
				Matrix4f submitted = submittedPose(minecraft, state, eye);
				check(submitted != null, "siège de pilotage : modèle du corps non soumis par le rendu");
				for (Box box : boxes(state, models.wide, submitted, toSeat, view)) {
					// Jambes : en pose vanilla, elles passent par-dessus le bord avant du coussin ; seuls le plateau et le fût comptent.
					boolean leg = box.name.endsWith("leg") || box.name.endsWith("pants");
					for (Box part : leg ? cushion.subList(0, 2) : cushion) {
						double gap = separation(box, part);
						tally.seat = Math.min(tally.seat, gap);
						if (gap < -0.5) {
							tally.fail(String.format(Locale.ROOT, "siège de pilotage, regard (%.0f°, %.0f°) : %s s'enfonce de %.3f px dans l'assise", look[0],
								look[1], box.name, -gap));
						}
					}
				}
			}
		});
		log(String.format(Locale.ROOT, "siège de pilotage (haut) : %d états, écart minimal à l'assise %.3f px", tally.states, tally.seat));
		stand(context, server);
		return tally;
	}

	/**
	 * Caméra vanilla à bord : assis au poste debout du vaisseau incliné, réglage {@code camera.mode = vanilla}, troisième personne ;
	 * renvoie la distance de la caméra à l'œil (blocs).
	 */
	private static double vanillaCamera(ClientGameTestContext context, TestServerContext server, ShipBench bench) {
		BlockPos seat = bench.seats.get(ShapeOrientation.NORTH_UP);
		context.waitTicks(WorldSeats.BOARDING_COOLDOWN_TICKS + 5);
		server.runOnServer(s -> {
			ShipEntity ship = (ShipEntity) s.overworld().getEntity(bench.shipId);
			ship.trySeat(s.getPlayerList().getPlayers().getFirst(), seat);
		});
		context.waitFor(minecraft -> PilotView.pilotedShip() != null, 100);
		context.runOnClient(minecraft -> {
			CameraSettings.setMode(CameraSettings.Mode.VANILLA);
			minecraft.options.setCameraType(CameraType.THIRD_PERSON_BACK);
		});
		context.waitTicks(10);
		double distance = context.computeOnClient(minecraft -> minecraft.gameRenderer.mainCamera().position()
			.distanceTo(PilotView.eyePosition(minecraft.player, 1.0F)));
		log(String.format(Locale.ROOT, "caméra vanilla, assis au poste du vaisseau incliné : à %.3f bloc de l'œil", distance));
		Shots.take(context, "cockpit_body_01_camera_vanilla_vaisseau");
		context.runOnClient(CockpitBodyClientGameTest::restoreCamera);
		server.runOnServer(s -> s.getPlayerList().getPlayers().getFirst().stopRiding());
		context.waitFor(minecraft -> !ClientSeat.isSeated(), 40);
		return distance;
	}

	/** Captures : pilote fictif au poste du vaisseau incliné (3/4 avant, flanc), puis au siège de pilotage tourné vers le haut. */
	private static void captures(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server, ShipBench bench) {
		server.runCommand("gamemode spectator @a");
		BlockPos seat = bench.seats.get(ShapeOrientation.NORTH_UP);
		Vec3 eye = server.computeOnServer(s -> {
			ShipEntity ship = (ShipEntity) s.overworld().getEntity(bench.shipId);
			ServerPlayer pilot = CockpitGalleryClientGameTest.fakePilot(s);
			Vector3d e = ship.getTransform().localToWorld(SeatFrame.eyeLocal(seat, ship.getBlockState(seat), new Vector3d()), new Vector3d());
			pilot.snapTo(e.x, e.y + 2.0, e.z, 0.0F, 0.0F);
			check(ship.trySeat(pilot, seat) == InteractionResult.SUCCESS, "le pilote fictif ne s'assoit pas au poste du vaisseau");
			return new Vec3(e.x, e.y, e.z);
		});
		context.waitTicks(10);
		Vec3 target = eye.add(0.0, -0.4, -0.2);
		CockpitGalleryClientGameTest.look(server, target.add(-1.8, 0.9, -2.6), target);
		shot(context, world, "02_vaisseau_incline_trois_quarts_avant");
		CockpitGalleryClientGameTest.look(server, target.add(-3.0, 0.2, 0.3), target);
		shot(context, world, "03_vaisseau_incline_flanc");
		server.runOnServer(s -> CockpitGalleryClientGameTest.removeFakePilot(s));
		// Délai de remontée : compté par joueur (même identifiant pour le pilote fictif suivant), aussi après une descente de vaisseau.
		context.waitTicks(WorldSeats.BOARDING_COOLDOWN_TICKS + 5);
		server.runOnServer(s -> {
			ServerLevel level = s.overworld();
			ServerPlayer pilot = CockpitGalleryClientGameTest.fakePilot(s);
			pilot.snapTo(PILOT_SEAT.getX() - 1.5, PILOT_SEAT.getY(), PILOT_SEAT.getZ() + 0.5, -90.0F, 0.0F);
			CockpitGalleryClientGameTest.sit(level, pilot, PILOT_SEAT);
		});
		context.waitTicks(10);
		Vec3 seatCenter = Vec3.atCenterOf(PILOT_SEAT);
		CockpitGalleryClientGameTest.look(server, seatCenter.add(-2.4, 1.6, -2.4), seatCenter.add(0.0, 0.3, 0.0));
		shot(context, world, "04_siege_pilotage_vers_le_haut");
		CockpitGalleryClientGameTest.look(server, seatCenter.add(-3.0, 0.4, 0.0), seatCenter.add(0.0, 0.3, 0.0));
		shot(context, world, "05_siege_pilotage_vers_le_haut_flanc");
		server.runOnServer(s -> CockpitGalleryClientGameTest.removeFakePilot(s));
		server.runCommand("gamemode creative @a");
	}

	private static void shot(ClientGameTestContext context, TestSingleplayerContext world, String name) {
		context.waitTicks(4);
		world.getConnection().waitForChunksRender();
		Shots.take(context, "cockpit_body_" + name);
	}

	// --- Outils ---------------------------------------------------------------------------------------------------

	/** Le joueur de test s'assoit au poste {@code seat} de la grille du monde (clic droit validé côté serveur). */
	private static void sitInWorld(ClientGameTestContext context, TestServerContext server, BlockPos seat) {
		// Délai de remontée après une descente (WorldSeats), compté par joueur en ticks du serveur.
		context.waitTicks(WorldSeats.BOARDING_COOLDOWN_TICKS + 5);
		server.runOnServer(s -> {
			ServerPlayer player = s.getPlayerList().getPlayers().getFirst();
			BlockState state = s.overworld().getBlockState(seat);
			AABB box = ControlSeat.of(state).occupantBox(seat, state);
			player.snapTo(box.minX - 1.5, GROUND, box.getCenter().z, -90.0F, 0.0F);
			CockpitGalleryClientGameTest.sit(s.overworld(), player, seat);
		});
		context.waitFor(minecraft -> ClientSeat.worldSeat() != null, 100);
		context.waitTicks(3);
	}

	private static void stand(ClientGameTestContext context, TestServerContext server) {
		server.runOnServer(s -> s.getPlayerList().getPlayers().getFirst().stopRiding());
		context.waitFor(minecraft -> !ClientSeat.isSeated(), 40);
	}

	private static void report(String where, Tally tally) {
		log(String.format(Locale.ROOT, "%s : %d états cumulés, marge coque %.3f px (%s), emprise %.3f px, nez %.3f px, cloison %.3f px, armure %.3f px",
			where, tally.states, tally.hull, tally.hullWhere, tally.footprint, tally.nose, tally.bulkhead, tally.armor));
	}

	/** Boîtes mesurées par partie (pose neutre, puis toutes positions de tête) et marges, dans {@code build/cockpit_pilot_envelope.json}. */
	private static void writeEnvelope(Tally neutral, Tally ground, Tally ship, Tally pilotSeat, double vanillaCamera, Hull hull) {
		JsonObject root = new JsonObject();
		root.addProperty("__comment", "Corps du pilote assis au poste de pilotage (COCKPIT_L_DESIGN lot 5), px de l'empreinte : x 0..16 (droite du "
			+ "pilote), y 0..32, z 0..48 (nez en z = 0). Mesuré par CockpitBodyClientGameTest sur le PlayerModel vanilla (bras larges et fins), "
			+ "pose rentrée de SeatedRendering, balancement des bras à ses deux extrêmes.");
		root.addProperty("marge_exigee_px", MARGIN);
		root.add("pose_neutre", parts(neutral));
		root.add("toutes_positions_de_tete_et_orientations", parts(ground));
		JsonObject margins = new JsonObject();
		margins.addProperty("coque_sol_px", round(ground.hull));
		margins.addProperty("coque_sol_ou", ground.hullWhere);
		margins.addProperty("coque_vaisseau_incline_px", round(ship.hull));
		margins.addProperty("coque_vaisseau_incline_ou", ship.hullWhere);
		margins.addProperty("emprise_px", round(Math.min(ground.footprint, ship.footprint)));
		margins.addProperty("nez_interieur_z_px", round(hull.noseInnerZ));
		margins.addProperty("pointes_derriere_le_nez_px", round(Math.min(ground.nose, ship.nose)));
		margins.addProperty("cloison_arriere_px_non_exigee", round(Math.min(ground.bulkhead, ship.bulkhead)));
		margins.addProperty("cloison_arriere_ou", ground.bulkhead <= ship.bulkhead ? ground.bulkheadWhere : ship.bulkheadWhere);
		margins.addProperty("siege_px_non_exige", round(Math.min(ground.seat, ship.seat)));
		margins.addProperty("armure_px_non_exigee", round(Math.min(ground.armor, ship.armor)));
		margins.addProperty("armure_ou", ground.armor <= ship.armor ? ground.armorWhere : ship.armorWhere);
		margins.addProperty("siege_de_pilotage_assise_px", round(pilotSeat.seat));
		margins.addProperty("camera_vanilla_vaisseau_blocs", round(vanillaCamera));
		root.add("marges", margins);
		JsonObject bounds = new JsonObject();
		float maxYaw = 0.0F;
		for (int pitch = -20; pitch <= 60; pitch++) {
			maxYaw = Math.max(maxYaw, SeatedRendering.cockpitYawLimit(pitch));
		}
		bounds.addProperty("lacet_max_deg", maxYaw);
		bounds.addProperty("tangage_haut_deg", SeatedRendering.COCKPIT_HEAD_PITCH_UP);
		bounds.addProperty("tangage_bas_deg", SeatedRendering.COCKPIT_HEAD_PITCH_DOWN);
		JsonArray limits = new JsonArray();
		for (int pitch = -20; pitch <= 60; pitch += 5) {
			limits.add(array(pitch, round(SeatedRendering.cockpitYawLimit(pitch))));
		}
		bounds.add("lacet_max_selon_tangage", limits);
		root.add("bornes_de_tete", bounds);
		root.addProperty("etats_mesures", ground.states + ship.states + pilotSeat.states);
		Path build = FabricLoader.getInstance().getGameDir().toAbsolutePath().getParent().getParent();
		Path file = build.resolve("cockpit_pilot_envelope.json");
		try (Writer writer = Files.newBufferedWriter(file, StandardCharsets.UTF_8)) {
			new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create().toJson(root, writer);
		} catch (IOException e) {
			throw new AssertionError("écriture de " + file, e);
		}
		log("enveloppe écrite : " + file + " ; marges " + margins);
	}

	private static JsonObject parts(Tally tally) {
		JsonObject parts = new JsonObject();
		tally.parts.forEach((name, b) -> {
			JsonObject box = new JsonObject();
			box.add("min", array(round(b[0]), round(b[1]), round(b[2])));
			box.add("max", array(round(b[3]), round(b[4]), round(b[5])));
			parts.add(name, box);
		});
		return parts;
	}

	private static JsonArray array(double... values) {
		JsonArray array = new JsonArray();
		for (double v : values) {
			array.add(v);
		}
		return array;
	}

	private static double round(double v) {
		return Math.round(v * 1000.0) / 1000.0;
	}

	private static void restoreCamera(Minecraft minecraft) {
		CameraSettings.setMode(CameraSettings.Mode.ORBIT);
		CameraSettings.setSmoothing(1.0);
		CameraSettings.setFootDistance(OrbitLimits.FOOT_DEFAULT);
		CameraSettings.setVehicleZoom(1.0);
		CameraSettings.flush();
		OrbitCamera.resetOffsets();
		minecraft.options.setCameraType(CameraType.FIRST_PERSON);
	}

	private static void check(boolean condition, String message) {
		if (!condition) {
			throw new AssertionError(message);
		}
	}

	private static void log(String message) {
		SpaceCraft.LOGGER.info("[CockpitBodyTest] {}", message);
	}
}
