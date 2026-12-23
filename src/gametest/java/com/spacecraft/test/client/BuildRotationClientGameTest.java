package com.spacecraft.test.client;

import com.spacecraft.SpaceCraft;
import com.spacecraft.client.construction.ConstructionPaletteScreen;
import com.spacecraft.client.construction.ConstructionRotation;
import com.spacecraft.client.input.ModKeyMappings;
import com.spacecraft.content.block.FacingRoll;
import com.spacecraft.content.block.FacingRollBlock;
import com.spacecraft.content.block.armor.ArmorMaterial;
import com.spacecraft.content.block.armor.shape.ArmorShape;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.block.mech.WheelSuspensionBlock;
import com.spacecraft.content.item.ConstructionSelection;
import com.spacecraft.content.item.ConstructionToolItem;
import com.spacecraft.network.payload.ConstructionSelectPayload;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.ShipSettings;
import com.spacecraft.ship.math.AxisRotation;
import java.util.Locale;
import java.util.Optional;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.KeyMapping;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.joml.Vector3dc;
import org.jspecify.annotations.Nullable;

/**
 * Rotation à la Space Engineers de l'outil de construction (ARMOR_SHAPES_DESIGN, « Rotation à la Space Engineers »), de bout en bout :
 * touches simulées, orientation lue sur l'objet côté serveur, captures de l'aperçu et de la légende
 * ({@code build/run/clientGameTest/screenshots}, préfixe {@code rotation_}).
 * <ol>
 *   <li>forme à 24 orientations, regard au nord, à l'est et en plongée : chaque touche fait le quart de tour attendu autour de l'axe
 *       attendu ;</li>
 *   <li>deux appuis dans le même tick : deux quarts de tour ; retour automatique ; premier quart de tour depuis l'automatique parti de
 *       l'aperçu ;</li>
 *   <li>bloc à face et roulis (plaque magnétique, FACING_ROLL_DESIGN) : 24 orientations, la rotation autour de l'axe de la face est
 *       acceptée (roulis) ; bloc {@code FACING} sans roulis (siège de pilotage) : la face suit l'axe, la rotation autour de l'axe de la
 *       face est refusée ;</li>
 *   <li>roue ({@code HORIZONTAL_FACING}) : seul le lacet agit, l'orientation imposée est celle posée ;</li>
 *   <li>à bord d'un vaisseau couché (90° de roulis) : axes du repère local ;</li>
 *   <li>captures : de face, de biais, en plongée, au milieu d'une animation, refus, roue, nuit, vaisseau.</li>
 * </ol>
 */
public class BuildRotationClientGameTest implements FabricClientGameTest {
	private static final int FLOOR_Y = -60;
	/** Bloc de sol visé (l'aperçu se pose dessus, en {@code FLOOR_Y}). */
	private static final BlockPos GROUND = new BlockPos(0, FLOOR_Y - 1, 0);
	private static final BlockPos GHOST = GROUND.above();
	private static final int SHIP_X = 30;
	private static final ArmorShape SHAPE = ArmorShape.SLOPE_2X1_BASE;

	@Override
	public void runTest(ClientGameTestContext context) {
		if (!ClientTestFilter.enabled(this)) {
			return;
		}
		boolean gravity = ShipSettings.gravityEnabled;
		ShipSettings.gravityEnabled = false;
		try (TestSingleplayerContext world = context.worldBuilder().create()) {
			TestServerContext server = world.getServer();
			world.getConnection().waitForChunksRender();
			server.runCommand("time set noon");
			server.runCommand("weather clear");
			server.runCommand("gamerule advance_time false");
			server.runCommand("gamemode creative @a");
			context.runOnClient(minecraft -> HudVisibility.hide(minecraft, false));
			server.runCommand("item replace entity @a weapon.mainhand with spacecraft:construction_tool");

			shapeKeys(context, world, server);
			quickPressesAndAuto(context, world, server);
			facingBlock(context, world, server);
			wheel(context, world, server);
			night(context, world, server);
			rotatedShip(context, world, server);
			french(context, world, server);
		} finally {
			ShipSettings.gravityEnabled = gravity;
			context.runOnClient(minecraft -> ConstructionRotation.freezeAnimationForTests(null));
			setLanguage(context, "en_us");
		}
	}

	// --- Scènes ----------------------------------------------------------------------------------------------

	/** Forme à 24 orientations : chaque touche autour de l'axe attendu, regard au nord, à l'est, en plongée ; captures. */
	private static void shapeKeys(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		Block slope = shapeBlock();
		selectShape(context, server, slope, ShapeOrientation.NORTH_UP);
		// Regard au nord (35° vers le bas) : lacet autour du haut, tangage autour de l'ouest (gauche), roulis autour du sud (vers l'œil).
		aimAtGhost(context, world, server, 0.5, FLOOR_Y + 2.2, 3.2);
		Shots.take(context, "rotation_01_face_nord");
		checkSix(context, server, Direction.UP, Direction.WEST, Direction.SOUTH, "nord");

		aimAtGhost(context, world, server, 2.6, FLOOR_Y + 2.0, 2.8);
		Shots.take(context, "rotation_02_de_biais");
		// Au milieu d'un quart de tour (animation figée à 25 %) : l'aperçu est entre ses deux orientations, l'axe du lacet éclairé.
		context.runOnClient(minecraft -> ConstructionRotation.freezeAnimationForTests(0.25F));
		context.getInput().pressKey(ModKeyMappings.ROTATE_YAW_PLUS);
		context.waitTicks(2);
		Shots.take(context, "rotation_03_animation");
		context.runOnClient(minecraft -> ConstructionRotation.freezeAnimationForTests(null));

		// Regard à l'est : lacet autour du haut, tangage autour du nord, roulis autour de l'ouest.
		aimAtGhost(context, world, server, -2.7, FLOOR_Y + 2.2, 0.5);
		checkSix(context, server, Direction.UP, Direction.NORTH, Direction.WEST, "est");

		// Plongée (≈ 70° vers le bas, tourné vers le nord) : le haut de l'écran est le nord, la vue remonte vers le haut du monde.
		aimAtGhost(context, world, server, 0.5, FLOOR_Y + 3.2, 1.6);
		Shots.take(context, "rotation_04_plongee");
		checkSix(context, server, Direction.NORTH, Direction.WEST, Direction.UP, "plongée");
	}

	/** Deux appuis dans le même tick, retour automatique, premier quart de tour depuis l'automatique. */
	private static void quickPressesAndAuto(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		aimAtGhost(context, world, server, 0.5, FLOOR_Y + 2.2, 3.2);
		ShapeOrientation start = orientation(server);
		// Avant tout retour du serveur : la seconde demande part de la première (sélection en attente).
		context.getInput().holdKeyFor(ModKeyMappings.ROTATE_YAW_PLUS, 0);
		context.getInput().holdKeyFor(ModKeyMappings.ROTATE_YAW_PLUS, 0);
		context.waitTicks(4);
		ShapeOrientation twice = orientation(server);
		ShapeOrientation expected = SHAPE.canonical(start.then(AxisRotation.quarterTurn(Direction.UP)).then(AxisRotation.quarterTurn(Direction.UP)));
		if (twice != expected) {
			throw new AssertionError("deux appuis rapides : " + twice + " au lieu de " + expected + " (départ " + start + ")");
		}
		context.getInput().pressKey(ModKeyMappings.ROTATE_AUTO);
		context.waitTicks(3);
		if (server.computeOnServer(s -> selection(s).orientation().isPresent())) {
			throw new AssertionError("Retour arrière : l'orientation devrait revenir en automatique");
		}
		// Depuis l'automatique, le quart de tour part de l'aperçu (pose au sol, regard au nord : NORTH_UP), sans saut.
		context.getInput().pressKey(ModKeyMappings.ROTATE_YAW_PLUS);
		context.waitTicks(3);
		ShapeOrientation fromAuto = orientation(server);
		ShapeOrientation expectedFromAuto = SHAPE.canonical(ShapeOrientation.NORTH_UP.then(AxisRotation.quarterTurn(Direction.UP)));
		if (fromAuto != expectedFromAuto) {
			throw new AssertionError("premier quart de tour depuis l'automatique : " + fromAuto + " au lieu de " + expectedFromAuto);
		}
		log(server, "deux appuis rapides " + start + " → " + twice + ", depuis l'automatique → " + fromAuto);
	}

	/**
	 * Plaque magnétique (bloc à face et roulis, FACING_ROLL_DESIGN : 24 orientations ; déjà en relief et hors de la liste des refontes :
	 * elle le restera ; les propulseurs sont devenus des blocs à empreinte, fiches 07 à 09) : depuis l'aperçu automatique (au sol,
	 * regard au nord : face vers le haut, haut du modèle au nord), chaque touche fait le quart de tour attendu et la face suit l'axe ;
	 * autour de l'axe de la face (lacet d'une face vers le haut), le quart de tour est accepté : face inchangée, roulis + 1. La pose
	 * garde l'orientation imposée. Siège de pilotage ({@code FACING} à faces horizontales, sans roulis) : la face suit le lacet ;
	 * autour de l'axe de la face, ou vers une face verticale, refus (face inchangée).
	 */
	private static void facingBlock(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		Block plate = ModBlocks.MAGNETIC_PLATE;
		server.runOnServer(s -> ConstructionToolItem.select(player(s), InteractionHand.MAIN_HAND, BuiltInRegistries.BLOCK.getKey(plate),
			ConstructionSelectPayload.AUTO));
		aimAtGhost(context, world, server, 0.5, FLOOR_Y + 2.2, 3.2);
		// Aperçu automatique : face cliquée (le dessus du sol), donc vers le haut, haut du modèle au nord (pose droite dans la vue).
		// Début : la face haute vient vers le joueur (sud), quart de tour parti de l'aperçu.
		pressOriented(context, server, ModKeyMappings.ROTATE_PITCH_MINUS, Direction.EAST, Direction.SOUTH, ShapeOrientation.UP_NORTH,
			"Début depuis l'aperçu (haut)");
		// Puis la face proche monte.
		pressOriented(context, server, ModKeyMappings.ROTATE_PITCH_PLUS, Direction.WEST, Direction.UP, null, "Tangage + (la face proche monte)");
		pressOriented(context, server, ModKeyMappings.ROTATE_ROLL_PLUS, Direction.SOUTH, Direction.WEST, null, "Inser (haut vers la gauche)");
		pressOriented(context, server, ModKeyMappings.ROTATE_ROLL_MINUS, Direction.NORTH, Direction.UP, null, "Page ↑ (compense Inser)");
		// Face vers le haut : le lacet tourne autour d'elle ; accepté, il change le roulis.
		ShapeOrientation beforeYaw = orientation(server);
		pressOriented(context, server, ModKeyMappings.ROTATE_YAW_PLUS, Direction.UP, Direction.UP, null, "Page ↓ autour de la face (roulis)");
		ShapeOrientation afterYaw = orientation(server);
		if (FacingRoll.roll(afterYaw) != (FacingRoll.roll(beforeYaw) + 1) % 4) {
			throw new AssertionError("lacet autour de la face : roulis " + FacingRoll.roll(beforeYaw) + " → " + FacingRoll.roll(afterYaw));
		}
		Shots.take(context, "rotation_05_plaque_magnetique");
		// Pose : l'orientation imposée (face et roulis) est celle du bloc posé.
		context.getInput().pressKey(options -> options.keyUse);
		context.waitTicks(5);
		BlockState placed = server.computeOnServer(s -> s.overworld().getBlockState(GHOST));
		if (!placed.is(plate) || FacingRollBlock.orientation(placed) != afterYaw) {
			throw new AssertionError("plaque posée à l'outil : " + placed + " (orientation " + afterYaw + " attendue)");
		}
		server.runCommand(String.format(Locale.ROOT, "setblock %d %d %d air", GHOST.getX(), GHOST.getY(), GHOST.getZ()));
		context.waitTicks(3);
		log(server, "plaque magnétique : lacet autour de la face accepté, " + beforeYaw + " → " + afterYaw);

		// Siège de pilotage : face horizontale seulement, sans roulis (branche FACING).
		Block seat = ModBlocks.PILOT_SEAT;
		server.runOnServer(s -> ConstructionToolItem.select(player(s), InteractionHand.MAIN_HAND, BuiltInRegistries.BLOCK.getKey(seat),
			ConstructionSelectPayload.AUTO));
		aimAtGhost(context, world, server, 0.5, FLOOR_Y + 2.2, 3.2);
		// Aperçu automatique : tourné comme le joueur (nord). Page ↓ : vers l'ouest.
		pressFacing(context, server, ModKeyMappings.ROTATE_YAW_PLUS, Direction.WEST, "siège, Page ↓");
		// Face à l'ouest : le tangage (autour de l'ouest) tourne autour d'elle, rien ne change (refus).
		pressFacing(context, server, ModKeyMappings.ROTATE_PITCH_PLUS, Direction.WEST, "siège, Début autour de la face (refus)");
		// Le roulis (autour du sud) la rendrait verticale : hors de sa liste (refus).
		pressFacing(context, server, ModKeyMappings.ROTATE_ROLL_PLUS, Direction.WEST, "siège, Inser vers le bas (refus)");
		if (server.computeOnServer(s -> selection(s).orientation().isPresent())) {
			throw new AssertionError("siège de pilotage : orientation à 24 valeurs imposée à un bloc sans roulis");
		}
		Shots.take(context, "rotation_05b_siege_refus");
	}

	/** Roue : seul le lacet agit ; tangage et roulis refusés ; l'orientation imposée est celle posée. */
	private static void wheel(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		Block wheel = ModBlocks.WHEEL_SUSPENSION_1X1;
		server.runOnServer(s -> ConstructionToolItem.select(player(s), InteractionHand.MAIN_HAND, BuiltInRegistries.BLOCK.getKey(wheel),
			ConstructionSelectPayload.AUTO));
		aimAtGhost(context, world, server, 0.5, FLOOR_Y + 2.2, 3.2);
		// Aperçu automatique sur le sol : face de montage vers le joueur (sud). Page ↓ : vers l'est.
		pressFacing(context, server, ModKeyMappings.ROTATE_YAW_PLUS, Direction.EAST, "roue, Page ↓");
		pressFacing(context, server, ModKeyMappings.ROTATE_PITCH_PLUS, Direction.EAST, "roue, Début (refus)");
		pressFacing(context, server, ModKeyMappings.ROTATE_ROLL_PLUS, Direction.EAST, "roue, Inser (refus)");
		Shots.take(context, "rotation_06_roue");
		// Refus figé au début de son tremblement : aperçu penché.
		context.runOnClient(minecraft -> ConstructionRotation.freezeAnimationForTests(0.1F));
		context.getInput().pressKey(ModKeyMappings.ROTATE_PITCH_MINUS);
		context.waitTicks(2);
		Shots.take(context, "rotation_07_roue_refus");
		context.runOnClient(minecraft -> ConstructionRotation.freezeAnimationForTests(null));
		// Pose : la face de montage imposée est celle du bloc posé.
		context.getInput().pressKey(options -> options.keyUse);
		context.waitTicks(5);
		BlockState placed = server.computeOnServer(s -> s.overworld().getBlockState(GHOST));
		if (!placed.is(wheel) || placed.getValue(WheelSuspensionBlock.MOUNT) != Direction.EAST) {
			throw new AssertionError("roue posée à l'outil : " + placed + " (face de montage est attendue)");
		}
		server.runCommand(String.format(Locale.ROOT, "setblock %d %d %d air", GHOST.getX(), GHOST.getY(), GHOST.getZ()));
		context.waitTicks(3);
	}

	/** Repère et légende de nuit. */
	private static void night(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		selectShape(context, server, shapeBlock(), ShapeOrientation.EAST_UP);
		server.runCommand("time set midnight");
		aimAtGhost(context, world, server, 2.6, FLOOR_Y + 2.0, 2.8);
		context.waitTicks(10);
		Shots.take(context, "rotation_08_nuit");
		server.runCommand("time set noon");
		context.waitTicks(3);
	}

	/**
	 * Vaisseau couché (90° de roulis autour de l'axe Z du monde : l'est local monte) : regard vers l'est sur la face haute locale, les
	 * axes sont ceux du repère local (lacet autour de l'est local, tangage autour du nord local, roulis autour du haut local).
	 */
	private static void rotatedShip(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		int y = FLOOR_Y + 6;
		server.runCommand(String.format(Locale.ROOT, "tp @a %d %d %d", SHIP_X, y + 2, -4));
		context.waitTicks(5);
		world.getConnection().waitForChunksRender();
		server.runCommand(String.format(Locale.ROOT, "fill %d %d %d %d %d %d spacecraft:light_armor_block", SHIP_X - 1, y, -1, SHIP_X + 1, y, 1));
		context.waitTicks(3);
		server.runCommand(String.format(Locale.ROOT, "spacecraft ship assemble %d %d %d", SHIP_X, y, 0));
		context.waitTicks(10);
		context.waitFor(minecraft -> !ShipManager.get(minecraft.level).ships().isEmpty(), 100);
		server.runOnServer(s -> {
			ShipEntity ship = ShipManager.get(s.overworld()).ships().iterator().next();
			ship.setPose(ship.getTransform().position(), new Quaterniond().rotationZ(Math.PI / 2.0));
		});
		context.waitTicks(10);
		Vector3dc center = server.computeOnServer(s -> ShipManager.get(s.overworld()).ships().iterator().next().getTransform().position());
		// La plaque est devenue un mur vertical ; sa face haute locale regarde l'ouest du monde.
		aim(context, world, server, center.x() - 3.6, center.y() + 0.9, center.z() + 0.4, center.x() - 0.5, center.y() + 0.3, center.z() + 0.2);
		selectShape(context, server, shapeBlock(), ShapeOrientation.NORTH_UP);
		context.waitTicks(3);
		Shots.take(context, "rotation_09_vaisseau_couche");
		checkSix(context, server, Direction.EAST, Direction.NORTH, Direction.UP, "vaisseau couché");
		server.runCommand("spacecraft ship disassemble nearest");
		context.waitTicks(5);
	}

	/** Légende et indice de la palette en français (libellés des touches de vanilla : Suppr, Page suiv., Début…). */
	private static void french(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		setLanguage(context, "fr_fr");
		selectShape(context, server, shapeBlock(), ShapeOrientation.NORTH_UP);
		aimAtGhost(context, world, server, 2.6, FLOOR_Y + 2.0, 2.8);
		Shots.take(context, "rotation_10_legende_fr");
		// Palette à l'échelle d'interface 1 : elle tient dans la petite fenêtre de test, indice des formes compris.
		int scale = context.computeOnClient(minecraft -> minecraft.options.guiScale().get());
		context.runOnClient(minecraft -> {
			minecraft.options.guiScale().set(1);
			minecraft.resizeGui();
			minecraft.gui.setScreen(new ConstructionPaletteScreen(InteractionHand.MAIN_HAND));
		});
		context.waitForScreen(ConstructionPaletteScreen.class);
		context.waitTicks(3);
		Shots.take(context, "rotation_11_palette_fr");
		context.runOnClient(minecraft -> {
			minecraft.gui.setScreen(null);
			minecraft.options.guiScale().set(scale);
			minecraft.resizeGui();
		});
		context.waitTicks(3);
	}

	/** Change la langue du client et attend le rechargement des ressources. */
	static void setLanguage(ClientGameTestContext context, String code) {
		boolean changed = context.computeOnClient(minecraft -> !minecraft.getLanguageManager().getSelected().equals(code));
		if (!changed) {
			return;
		}
		java.util.concurrent.atomic.AtomicReference<java.util.concurrent.CompletableFuture<Void>> reload = new java.util.concurrent.atomic.AtomicReference<>();
		context.runOnClient(minecraft -> {
			minecraft.getLanguageManager().setSelected(code);
			minecraft.options.languageCode = code;
			reload.set(minecraft.reloadResourcePacks());
		});
		context.waitFor(minecraft -> reload.get().isDone(), 1200);
		context.waitTicks(3);
	}

	// --- Vérifications -----------------------------------------------------------------------------------------

	/**
	 * Les six touches, chacune une fois, comparées au quart de tour attendu autour de {@code yaw}, {@code pitch} et {@code roll} (sens
	 * « + » ; l'opposé pour la touche « − »).
	 */
	private static void checkSix(ClientGameTestContext context, TestServerContext server, Direction yaw, Direction pitch, Direction roll,
		String view) {
		pressShape(context, server, ModKeyMappings.ROTATE_YAW_PLUS, yaw, view + ", Page ↓");
		pressShape(context, server, ModKeyMappings.ROTATE_YAW_MINUS, yaw.getOpposite(), view + ", Suppr");
		pressShape(context, server, ModKeyMappings.ROTATE_PITCH_PLUS, pitch, view + ", Début");
		pressShape(context, server, ModKeyMappings.ROTATE_PITCH_MINUS, pitch.getOpposite(), view + ", Fin");
		pressShape(context, server, ModKeyMappings.ROTATE_ROLL_PLUS, roll, view + ", Inser");
		pressShape(context, server, ModKeyMappings.ROTATE_ROLL_MINUS, roll.getOpposite(), view + ", Page ↑");
		log(server, "regard " + view + " : lacet + autour de " + yaw + ", tangage + autour de " + pitch + ", roulis + autour de " + roll);
	}

	private static void pressShape(ClientGameTestContext context, TestServerContext server, KeyMapping key, Direction axis, String label) {
		ShapeOrientation before = orientation(server);
		context.getInput().pressKey(key);
		context.waitTicks(3);
		ShapeOrientation got = orientation(server);
		ShapeOrientation want = SHAPE.canonical(before.then(AxisRotation.quarterTurn(axis)));
		if (got != want) {
			throw new AssertionError(label + " : " + got + " au lieu de " + want + " (départ " + before + ", axe attendu " + axis + ")");
		}
	}

	/**
	 * Bloc à face et roulis : la touche fait le quart de tour de l'orientation autour de {@code axis} (depuis {@code from}, sinon
	 * l'orientation imposée), face {@code face} à l'arrivée.
	 */
	private static void pressOriented(ClientGameTestContext context, TestServerContext server, KeyMapping key, Direction axis, Direction face,
		@Nullable ShapeOrientation from, String label) {
		ShapeOrientation before = from != null ? from : orientation(server);
		context.getInput().pressKey(key);
		context.waitTicks(3);
		ShapeOrientation got = orientation(server);
		ShapeOrientation want = before.then(AxisRotation.quarterTurn(axis));
		if (got != want || got.north() != face) {
			throw new AssertionError(label + " : " + got + " au lieu de " + want + " (départ " + before + ", axe attendu " + axis + ", face " + face + ")");
		}
	}

	private static void pressFacing(ClientGameTestContext context, TestServerContext server, KeyMapping key, Direction expected, String label) {
		context.getInput().pressKey(key);
		context.waitTicks(3);
		Optional<Direction> got = server.computeOnServer(s -> selection(s).facing());
		if (!got.equals(Optional.of(expected))) {
			throw new AssertionError(label + " : face " + got + " au lieu de " + expected);
		}
	}

	private static void selectShape(ClientGameTestContext context, TestServerContext server, Block block, ShapeOrientation orientation) {
		server.runOnServer(s -> ConstructionToolItem.select(player(s), InteractionHand.MAIN_HAND, BuiltInRegistries.BLOCK.getKey(block),
			ConstructionSelectPayload.AUTO, (byte) SHAPE.canonical(orientation).ordinal()));
		context.waitTicks(3);
	}

	private static ShapeOrientation orientation(TestServerContext server) {
		return server.computeOnServer(s -> selection(s).orientation().orElse(null));
	}

	private static ConstructionSelection selection(MinecraftServer server) {
		return ConstructionToolItem.selection(player(server).getMainHandItem());
	}

	private static Block shapeBlock() {
		return ModBlocks.armorShape(ArmorMaterial.LIGHT, SHAPE);
	}

	// --- Outils -----------------------------------------------------------------------------------------------

	/** Œil en {@code (x, y, z)}, regard vers le dessus du bloc de sol visé (l'aperçu se pose en {@link #GHOST}). */
	private static void aimAtGhost(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server, double x, double y,
		double z) {
		Vec3 top = Vec3.atBottomCenterOf(GHOST);
		aim(context, world, server, x, y, z, top.x, top.y - 0.01, top.z);
	}

	/**
	 * Place l'œil du joueur en {@code (x, y, z)} et le fait regarder le point donné ; chat effacé. Vol créatif rendu à chaque fois
	 * (vanilla l'arrête quand le joueur touche le sol).
	 */
	private static void aim(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server, double x, double y, double z,
		double tx, double ty, double tz) {
		server.runOnServer(s -> {
			player(s).getAbilities().flying = true;
			player(s).onUpdateAbilities();
		});
		server.runCommand(String.format(Locale.ROOT, "tp @a %.3f %.3f %.3f", x, y - 1.62, z));
		context.waitTicks(5);
		world.getConnection().waitForChunksRender();
		context.runOnClient(minecraft -> {
			Vec3 eye = minecraft.player.getEyePosition();
			double dx = tx - eye.x, dy = ty - eye.y, dz = tz - eye.z;
			float yaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
			float pitch = (float) Math.toDegrees(-Math.atan2(dy, Math.sqrt(dx * dx + dz * dz)));
			minecraft.player.setYRot(yaw);
			minecraft.player.setXRot(pitch);
			minecraft.player.yRotO = yaw;
			minecraft.player.xRotO = pitch;
			minecraft.gui.hud.getChat().clearMessages(false);
		});
		// Quelques images : la caméra (repère des touches) suit le nouveau regard.
		context.waitTicks(3);
	}

	private static ServerPlayer player(MinecraftServer server) {
		return server.getPlayerList().getPlayers().getFirst();
	}

	private static void log(TestServerContext server, String message) {
		server.runOnServer(s -> SpaceCraft.LOGGER.info("[BuildRotationTest] {}", message));
	}
}
