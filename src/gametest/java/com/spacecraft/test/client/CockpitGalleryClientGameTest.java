package com.spacecraft.test.client;

import static com.spacecraft.test.client.MultiCellClientGameTest.pos;

import com.mojang.authlib.GameProfile;
import com.spacecraft.SpaceCraft;
import com.spacecraft.client.ship.ClientSeat;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.block.multicell.Footprint;
import com.spacecraft.content.block.multicell.FootprintEntityBlock;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.grid.staticgrid.StaticGridManager;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.seat.WorldSeatEntity;
import com.spacecraft.seat.WorldSeats;
import com.spacecraft.ship.ShipSettings;
import io.netty.channel.embedded.EmbeddedChannel;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.CameraType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.client.player.RemotePlayer;
import net.minecraft.client.renderer.block.BlockStateModelSet;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.BlockPos;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

/**
 * Galerie du cockpit installé (COCKPIT_L_DESIGN §6, refonte M8 ; captures {@code cockpit_galerie_NN_*} dans
 * build/run/clientGameTest/screenshots, planches de build/planches/installation_cockpit/). D'abord les modèles cuits des 6 cases
 * (debout et nez en haut, paliers complet, partiel et endommagé) :
 * <ul>
 *   <li>des quads sur chaque case, aucune texture manquante ;</li>
 *   <li>vitrage : chaque quad {@code cockpit_verriere} en couche {@code TRANSLUCENT} (en découpe au palier partiel si sa fenêtre
 *       d'uv tombe dans un trou ; une seule fenêtre du nez y tombe en entier sur un montant opaque), tous les autres en {@code SOLID} au palier complet et jamais en translucide (GUIDE_STYLE §6.5) ;</li>
 *   <li>lueurs : feux du nez (case (0,0,0), émission 13) et écran du pupitre (case (0,1,0), émission 10) aux paliers complet et
 *       endommagé, rien d'émissif ailleurs ni au palier partiel.</li>
 * </ul>
 * Puis, en jeu : vues de 3/4 avant et arrière et de flanc avec un mannequin, un pilote assis vu de l'extérieur (second joueur fictif),
 * la vue à la première personne depuis le siège (droit devant, puis vers le pupitre), le poste dans une pièce sombre (lueurs à travers
 * le vitrage), les quatre paliers, l'objet en main et sa vignette dans l'inventaire. Avec {@code -PwithCompatMods=sodium,iris}, la
 * même série sous Sodium et Iris ({@link Shots#take}).
 */
public class CockpitGalleryClientGameTest implements FabricClientGameTest {
	private static final int GROUND = -60;
	private static final ShapeOrientation UP = ShapeOrientation.NORTH_UP;
	/** Poste seul (siège ; le nez est au nord, en z − 1, la masse arrière au sud, en z + 1). */
	private static final BlockPos SOLO = new BlockPos(0, GROUND, 1);
	/** Rangée des paliers (sièges tous les 2 blocs vers l'est). */
	private static final BlockPos STAGES = new BlockPos(8, GROUND, 1);
	/** Poste du pilote fictif. */
	private static final BlockPos PILOT_SEAT = new BlockPos(-12, GROUND, 1);
	/** Poste où s'assoit le joueur de test (vue à la première personne), devant une petite scène. */
	private static final BlockPos FIRST_SEAT = new BlockPos(24, GROUND, 1);
	/** Pièce sombre : coque d'armure lourde creuse, poste au milieu. */
	private static final BlockPos ROOM_SEAT = new BlockPos(0, GROUND, -24);
	static final String PILOT = "Pilote";
	/**
	 * Identifiant du pilote fictif : Steve (peau large par défaut, rang 15 de {@code DefaultPlayerSkin}, choisi par le hachage de
	 * l'identifiant), pour des captures identiques d'un passage à l'autre et un visage clair derrière le vitrage.
	 */
	private static final UUID PILOT_ID = new UUID(0L, 15L);

	@Override
	public void runTest(ClientGameTestContext context) {
		if (!ClientTestFilter.enabled(this)) {
			return;
		}
		boolean gravity = ShipSettings.gravityEnabled;
		ShipSettings.gravityEnabled = false;
		Shots.steadyBlockLight = true;
		try (TestSingleplayerContext world = context.worldBuilder().create()) {
			context.runOnClient(CockpitGalleryClientGameTest::modelsAreRight);
			TestServerContext server = world.getServer();
			server.runCommand("time set noon");
			server.runCommand("weather clear");
			ThrusterGallery.freezeTime(server);
			server.runCommand("gamemode spectator @a");
			context.runOnClient(minecraft -> HudVisibility.hide(minecraft, true));
			solo(context, world, server);
			stages(context, world, server);
			pilot(context, world, server);
			firstPerson(context, world, server);
			darkRoom(context, world, server);
			items(context, world, server);
			SpaceCraft.LOGGER.info("[GalerieCockpit] cockpit installé : vues, pilote, première personne, pièce sombre, paliers, objets");
		} finally {
			ShipSettings.gravityEnabled = gravity;
			Shots.steadyBlockLight = false;
			context.runOnClient(minecraft -> {
				minecraft.options.setCameraType(CameraType.FIRST_PERSON);
				HudVisibility.hide(minecraft, false);
			});
		}
	}

	static FootprintEntityBlock cockpit() {
		return (FootprintEntityBlock) ModBlocks.COCKPIT;
	}

	// --- Modèles cuits ------------------------------------------------------------------------------

	/** Modèles cuits des 6 cases : quads, textures, couche du vitrage, lueurs (voir la description de la classe). */
	static void modelsAreRight(Minecraft minecraft) {
		BlockStateModelSet models = minecraft.getModelManager().getBlockStateModelSet();
		Footprint footprint = cockpit().spec().footprint();
		int lights = footprint.part(0, 0, 0);
		int screen = footprint.part(0, 1, 0);
		int canopy = 0;
		int quads = 0;
		int opaqueGlass = 0;
		for (ShapeOrientation orientation : new ShapeOrientation[] {UP, ShapeOrientation.UP_SOUTH}) {
			BlockState main = cockpit().mainState(orientation);
			for (int part = 0; part < footprint.parts(); part++) {
				for (BuildStage stage : new BuildStage[] {BuildStage.COMPLETE, BuildStage.PARTIAL, BuildStage.DAMAGED}) {
					BlockState state = cockpit().cellState(main, part).setValue(BuildStage.PROPERTY, stage);
					List<BakedQuad> cell = ProvisionalModels.quads(models.get(state));
					String where = orientation.getSerializedName() + " case " + part + " " + stage;
					ThrusterGallery.check(!cell.isEmpty(), where + " : modèle vide");
					int expected = stage == BuildStage.PARTIAL ? 0 : part == lights ? 13 : part == screen ? 10 : 0;
					int glowing = 0;
					for (BakedQuad quad : cell) {
						BakedQuad.MaterialInfo material = quad.materialInfo();
						String sprite = material.sprite().contents().name().getPath();
						ThrusterGallery.check(!sprite.contains("missingno"), where + " : texture manquante");
						boolean glass = sprite.startsWith("block/cockpit_verriere");
						ChunkSectionLayer layer = material.layer();
						// Palier partiel : une fenêtre d'uv tombée dans un trou de la texture passe en découpe (CUTOUT) ; jamais de
						// translucide hors du verre. Verre opaque : la seule fenêtre du nez (3 × 0,9 px) qui ne montre qu'un montant.
						boolean strut = glass && stage == BuildStage.PARTIAL && part == lights && layer == ChunkSectionLayer.SOLID;
						opaqueGlass += strut ? 1 : 0;
						boolean right = strut || (glass ? layer == ChunkSectionLayer.TRANSLUCENT || stage == BuildStage.PARTIAL && layer == ChunkSectionLayer.CUTOUT
							: stage == BuildStage.COMPLETE ? layer == ChunkSectionLayer.SOLID : layer != ChunkSectionLayer.TRANSLUCENT);
						ThrusterGallery.check(right, where + " : " + sprite + " en couche " + layer);
						if (material.lightEmission() > 0) {
							ThrusterGallery.check(material.lightEmission() == expected && !material.shade(), where + " : " + sprite
								+ " émet " + material.lightEmission() + " (ombré : " + material.shade() + "), attendu " + expected + " sans ombrage");
							glowing++;
						}
						if (glass) {
							canopy++;
						}
						quads++;
					}
					ThrusterGallery.check((glowing > 0) == (expected > 0), where + " : " + glowing + " quads émissifs, attendu "
						+ (expected > 0 ? "au moins un" : "aucun"));
				}
			}
		}
		ThrusterGallery.check(canopy > 0, "aucun quad de vitrage");
		ThrusterGallery.check(opaqueGlass == 2, opaqueGlass + " fenêtres de vitrage opaques au palier partiel, attendu une par orientation");
		SpaceCraft.LOGGER.info("[GalerieCockpit] modèles cuits : {} quads sur 2 orientations × 6 cases × 3 paliers, dont {} de vitrage translucide",
			quads, canopy);
	}

	// --- Pose ---------------------------------------------------------------------------------------

	/** Pose le poste de siège {@code seat} (case principale, {@code onPlace} pose les autres cases) ; échec si une case manque. */
	static void place(TestServerContext server, BlockPos seat, ShapeOrientation orientation, BuildStage stage) {
		FootprintEntityBlock block = cockpit();
		Footprint footprint = block.spec().footprint();
		server.runOnServer(s -> {
			ServerLevel level = s.overworld();
			for (int part = 0; part < footprint.parts(); part++) {
				level.setBlock(footprint.cell(seat, orientation, part), Blocks.AIR.defaultBlockState(), Block.UPDATE_ALL);
			}
			level.setBlock(seat, block.mainState(orientation).setValue(BuildStage.PROPERTY, stage), Block.UPDATE_ALL);
			for (int part = 0; part < footprint.parts(); part++) {
				BlockPos cell = footprint.cell(seat, orientation, part);
				if (!level.getBlockState(cell).is(block)) {
					throw new AssertionError("cockpit : case " + part + " absente en " + cell.toShortString());
				}
			}
		});
	}

	/** Mannequin (un joueur à l'échelle) debout en {@code at}, tourné de {@code yaw} degrés (0 : vers le sud). */
	private static void mannequin(TestServerContext server, Vec3 at, float yaw) {
		server.runCommand(String.format(Locale.ROOT, "summon minecraft:mannequin %.2f %.2f %.2f {Rotation:[%.1ff,0.0f],hide_description:1b}", at.x, at.y,
			at.z, yaw));
	}

	/** Caméra (joueur de test, spectateur) en {@code eye}, tournée vers {@code target} ; le pilote fictif ne bouge pas. */
	static void look(TestServerContext server, Vec3 eye, Vec3 target) {
		Vec3 d = target.subtract(eye);
		float yaw = (float) (Mth.atan2(-d.x, d.z) * Mth.RAD_TO_DEG);
		float pitch = (float) (-Mth.atan2(d.y, Math.sqrt(d.x * d.x + d.z * d.z)) * Mth.RAD_TO_DEG);
		server.runCommand(String.format(Locale.ROOT, "tp @a[name=!%s] %.3f %.3f %.3f %.2f %.2f", PILOT, eye.x, eye.y - 1.62, eye.z, yaw, pitch));
	}

	private static void shot(ClientGameTestContext context, TestSingleplayerContext world, String name) {
		context.waitTicks(4);
		world.getConnection().waitForChunksRender();
		Shots.take(context, "cockpit_galerie_" + name);
	}

	/** Le joueur s'approche de {@code at} (chunks chargés avant la pose). */
	private static void approach(ClientGameTestContext context, TestServerContext server, BlockPos at) {
		look(server, Vec3.atCenterOf(at).add(-6.0, 6.0, -6.0), Vec3.atCenterOf(at));
		context.waitTicks(10);
	}

	/** Centre de la boîte du poste debout de siège {@code seat} (1 × 2 × 3, nez au nord). */
	private static Vec3 center(BlockPos seat) {
		return new Vec3(seat.getX() + 0.5, seat.getY() + 1.0, seat.getZ() + 0.5);
	}

	// --- Scènes -------------------------------------------------------------------------------------

	/** Poste seul et mannequin : 3/4 avant, 3/4 arrière, flanc, dessus. */
	private static void solo(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		approach(context, server, SOLO);
		place(server, SOLO, UP, BuildStage.COMPLETE);
		mannequin(server, new Vec3(SOLO.getX() + 1.9, SOLO.getY(), SOLO.getZ() - 0.6), 150.0F);
		context.waitTicks(5);
		Vec3 c = center(SOLO);
		look(server, c.add(-2.1, 1.2, -3.0), c.add(0.0, -0.15, 0.0));
		shot(context, world, "01_trois_quarts_avant");
		look(server, c.add(2.1, 1.3, 3.1), c.add(0.0, -0.15, 0.0));
		shot(context, world, "02_trois_quarts_arriere");
		look(server, c.add(-3.6, 0.3, 0.0), c);
		shot(context, world, "03_flanc");
		look(server, c.add(-0.9, 3.5, -1.3), c);
		shot(context, world, "04_dessus");
	}

	/** Les quatre paliers côte à côte : complet, partiel, endommagé, squelette (complet à gauche de l'image). */
	private static void stages(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		approach(context, server, STAGES.east(3));
		BuildStage[] stages = {BuildStage.COMPLETE, BuildStage.PARTIAL, BuildStage.DAMAGED, BuildStage.FRAME};
		for (int i = 0; i < stages.length; i++) {
			place(server, STAGES.east(2 * i), UP, stages[i]);
		}
		context.waitTicks(5);
		Vec3 row = center(STAGES).add(3.0, 0.0, 0.0);
		look(server, row.add(-1.6, 2.1, -5.4), row);
		shot(context, world, "05_paliers");
		look(server, row.add(2.4, 2.0, 5.6), row);
		shot(context, world, "06_paliers_dos");
	}

	/**
	 * Second joueur (fictif, côté serveur) assis dans un poste : sa posture vue de l'extérieur, de 3/4 avant et de flanc, à travers
	 * le vitrage, comme les autres joueurs le voient.
	 */
	private static void pilot(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		approach(context, server, PILOT_SEAT);
		place(server, PILOT_SEAT, UP, BuildStage.COMPLETE);
		server.runOnServer(s -> {
			ServerLevel level = s.overworld();
			ServerPlayer pilot = fakePilot(s);
			pilot.snapTo(PILOT_SEAT.getX() - 1.5, PILOT_SEAT.getY(), PILOT_SEAT.getZ() + 0.5, -90.0F, 0.0F);
			sit(level, pilot, PILOT_SEAT);
		});
		context.waitTicks(10);
		boolean seen = context.computeOnClient(minecraft -> {
			for (Entity entity : minecraft.level.entitiesForRendering()) {
				if (entity instanceof RemotePlayer remote && remote.getVehicle() instanceof WorldSeatEntity) {
					return true;
				}
			}
			return false;
		});
		ThrusterGallery.check(seen, "le client ne voit pas le pilote assis");
		Vec3 c = center(PILOT_SEAT);
		look(server, c.add(-1.5, 0.7, -2.2), c.add(0.0, 0.1, 0.0));
		shot(context, world, "07_pilote_trois_quarts_avant");
		look(server, c.add(-2.5, 0.4, 0.0), c.add(0.0, 0.2, 0.0));
		shot(context, world, "08_pilote_flanc");
		server.runOnServer(CockpitGalleryClientGameTest::removeFakePilot);
	}

	/**
	 * Second joueur fictif (côté serveur, connexion sans réseau), en créatif dans le monde principal, pour montrer un pilote assis vu
	 * de l'extérieur : Steve, identifiant fixe ({@link #PILOT_ID}).
	 */
	static ServerPlayer fakePilot(MinecraftServer s) {
		CommonListenerCookie cookie = CommonListenerCookie.createInitial(new GameProfile(PILOT_ID, PILOT), false);
		ServerPlayer pilot = new ServerPlayer(s, s.overworld(), cookie.gameProfile(), cookie.clientInformation());
		Connection connection = new Connection(PacketFlow.SERVERBOUND);
		new EmbeddedChannel(connection);
		s.getPlayerList().placeNewPlayer(connection, pilot, cookie);
		pilot.setGameMode(GameType.CREATIVE);
		return pilot;
	}

	/** Retire le joueur fictif ({@link #fakePilot}), descendu de son poste. */
	static void removeFakePilot(MinecraftServer s) {
		for (ServerPlayer player : List.copyOf(s.getPlayerList().getPlayers())) {
			if (player.getGameProfile().name().equals(PILOT)) {
				player.stopRiding();
				s.getPlayerList().remove(player);
			}
		}
	}

	/** Le joueur s'assoit au siège {@code seat} depuis n'importe où (la vue du siège n'est pas vérifiée : {@code ShipReachGameTests}) ; échec sinon. */
	static void sit(ServerLevel level, ServerPlayer player, BlockPos seat) {
		// Accroupi (Maj laissée enfoncée par un test précédent de la suite), le clic ouvrirait les réglages au lieu d'asseoir.
		player.setShiftKeyDown(false);
		InteractionResult result = WorldSeats.trySeat(player, StaticGridManager.get(level).contextAt(seat), seat);
		if (!(player.getVehicle() instanceof WorldSeatEntity)) {
			throw new AssertionError(player.getGameProfile().name() + " n'est pas assis : " + result + ", monture " + player.getVehicle()
				+ ", accroupi " + player.isShiftKeyDown() + ", mode " + player.gameMode.getGameModeForPlayer() + ", siège " + level.getBlockState(seat));
		}
	}

	/**
	 * Le joueur de test assis dans un poste du monde (grille non assemblée), à la première personne, interface affichée : droit devant
	 * (pare-brise, montants, toit), puis le regard vers le pupitre (écran émissif). Devant le nez, une petite scène pour juger le
	 * vitrage : un mur de briques, une lampe allumée et un mannequin.
	 */
	private static void firstPerson(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		approach(context, server, FIRST_SEAT);
		place(server, FIRST_SEAT, UP, BuildStage.COMPLETE);
		BlockPos wall = FIRST_SEAT.north(7);
		server.runCommand("fill " + pos(wall.offset(-3, 0, 0)) + " " + pos(wall.offset(3, 3, 0)) + " minecraft:bricks");
		server.runCommand("setblock " + pos(wall.offset(-2, 1, 1)) + " minecraft:sea_lantern");
		mannequin(server, new Vec3(FIRST_SEAT.getX() + 1.8, FIRST_SEAT.getY(), FIRST_SEAT.getZ() - 4.0), 200.0F);
		server.runCommand("gamemode creative @a");
		context.runOnClient(minecraft -> minecraft.options.keyShift.setDown(false));
		// Délai de remontée après une descente (WorldSeats) : il est gardé par joueur et en ticks du serveur, d'un monde de test à
		// l'autre ; une descente du test précédent de la suite (PilotSeat) peut encore tomber dans la fenêtre. On la laisse passer.
		context.waitTicks(WorldSeats.BOARDING_COOLDOWN_TICKS + 5);
		String seated = server.computeOnServer((MinecraftServer s) -> {
			ServerPlayer player = s.getPlayerList().getPlayers().getFirst();
			player.snapTo(FIRST_SEAT.getX() - 1.5, FIRST_SEAT.getY(), FIRST_SEAT.getZ() + 0.5, -90.0F, 0.0F);
			sit(s.overworld(), player, FIRST_SEAT);
			return "œil " + player.getEyePosition();
		});
		SpaceCraft.LOGGER.info("[GalerieCockpit] joueur assis : {}", seated);
		context.waitFor(minecraft -> ClientSeat.worldSeat() != null, 100);
		context.runOnClient(minecraft -> {
			HudVisibility.hide(minecraft, false);
			minecraft.options.setCameraType(CameraType.FIRST_PERSON);
			minecraft.gui.hud.getChat().clearMessages(false);
			minecraft.player.setYRot(180.0F);
			minecraft.player.setXRot(4.0F);
		});
		// Le rappel « Appuyez sur Maj gauche pour descendre » s'efface après 3 s environ.
		context.waitTicks(80);
		shot(context, world, "09_premiere_personne");
		context.runOnClient(minecraft -> minecraft.player.setXRot(38.0F));
		context.waitTicks(4);
		shot(context, world, "10_premiere_personne_pupitre");
		context.runOnClient(minecraft -> {
			minecraft.player.setYRot(110.0F);
			minecraft.player.setXRot(-10.0F);
		});
		context.waitTicks(4);
		shot(context, world, "11_premiere_personne_vitre_laterale");
		context.runOnClient(minecraft -> minecraft.player.setXRot(0.0F));
		server.runOnServer(s -> s.getPlayerList().getPlayers().getFirst().stopRiding());
		context.waitFor(minecraft -> ClientSeat.worldSeat() == null, 40);
		context.runOnClient(minecraft -> HudVisibility.hide(minecraft, true));
		server.runCommand("gamemode spectator @a");
	}

	/**
	 * Le poste dans une pièce sombre (coque d'armure lourde creuse), éclairée par une seule torche dans un coin éloigné : les feux du
	 * nez restent vifs (vue de 3/4 avant, basse), et l'écran du pupitre, tourné vers le siège, se voit par la vitre latérale et le
	 * toit (vue de 3/4 arrière, plongeante).
	 */
	private static void darkRoom(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		approach(context, server, ROOM_SEAT);
		BlockPos min = ROOM_SEAT.offset(-4, -1, -7);
		BlockPos max = ROOM_SEAT.offset(4, 5, 6);
		server.runCommand("fill " + pos(min) + " " + pos(max) + " spacecraft:heavy_armor_block hollow");
		server.runCommand("setblock " + pos(ROOM_SEAT.offset(3, 0, -6)) + " minecraft:torch");
		place(server, ROOM_SEAT, UP, BuildStage.COMPLETE);
		context.waitTicks(10);
		Vec3 c = center(ROOM_SEAT);
		look(server, c.add(-2.6, 0.2, -3.8), c.add(0.0, -0.4, -0.4));
		shot(context, world, "12_piece_sombre_trois_quarts_avant");
		Vec3 screen = new Vec3(ROOM_SEAT.getX() + 0.5, ROOM_SEAT.getY() + 1.15, ROOM_SEAT.getZ() - 0.1);
		look(server, screen.add(-1.9, 1.5, 1.9), screen);
		shot(context, world, "13_piece_sombre_ecran");
	}

	/** L'objet en main (première personne, mode survie, interface affichée), puis sa vignette dans l'inventaire de survie. */
	private static void items(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		server.runCommand("gamemode survival @a");
		server.runOnServer(s -> {
			ServerPlayer player = s.getPlayerList().getPlayers().getFirst();
			player.getInventory().clearContent();
			player.getInventory().setItem(0, new ItemStack(ModBlocks.COCKPIT.asItem()));
			player.getInventory().setItem(9, new ItemStack(ModBlocks.COCKPIT.asItem()));
			player.getInventory().setItem(10, new ItemStack(ModBlocks.PILOT_SEAT.asItem()));
		});
		Vec3 eye = Vec3.atLowerCornerOf(SOLO).add(0.5, 1.62, -7.0);
		look(server, eye, eye.add(0.0, -0.6, 4.0));
		context.runOnClient(minecraft -> {
			HudVisibility.hide(minecraft, false);
			minecraft.gui.hud.getChat().clearMessages(false);
			minecraft.player.getInventory().setSelectedSlot(0);
		});
		context.waitTicks(40);
		context.runOnClient(minecraft -> {
			minecraft.gui.toastManager().clear();
			minecraft.gui.hud.getChat().clearMessages(false);
		});
		shot(context, world, "14_en_main");
		context.runOnClient(minecraft -> minecraft.gui.setScreen(new InventoryScreen(minecraft.player)));
		context.getInput().setCursorPos(0.0, 0.0);
		context.waitTicks(6);
		Shots.take(context, "cockpit_galerie_15_inventaire");
		context.runOnClient(minecraft -> {
			minecraft.gui.setScreen(null);
			HudVisibility.hide(minecraft, true);
		});
		server.runCommand("gamemode spectator @a");
	}
}
