package com.spacecraft.test.client;

import com.spacecraft.SpaceCraft;
import com.spacecraft.client.render.ship.ShipMesh;
import com.spacecraft.client.ship.ClientShipState;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.ShipSettings;
import com.spacecraft.ship.attach.ShipAttachable;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.CameraType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.core.BlockPos;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.phys.Vec3;

/**
 * Lumière interne des vaisseaux (P8 lot F3, P8_DESIGN §9.4), de nuit : une cabine d'armure ouverte au sud, avec une lanterne
 * au sol, de la lanterne de mer au plafond et un pilier d'armure lourde qui fait de l'ombre.
 * <ul>
 *   <li>avant l'assemblage (lumière du monde) puis après (lumière interne) : niveaux de lumière de blocs identiques à ceux du
 *       moteur vanilla dans toute la cabine, captures comparables ;</li>
 *   <li>lumière interne coupée : cabine sombre (capture de contrôle) ;</li>
 *   <li>joueur attaché dans la cabine, vu de face : éclairé par la lumière interne.</li>
 * </ul>
 */
public class ShipLightClientGameTest implements FabricClientGameTest {
	private static final int FLOOR = -58;
	private static final Vec3 EYE = new Vec3(0.5, FLOOR + 3.0, 11.0);
	private static final Vec3 TARGET = new Vec3(0.5, FLOOR + 2.0, -1.0);
	/** Intérieur de la cabine (sol non compris) et l'ouverture : cases comparées au moteur vanilla. */
	private static final BlockPos INSIDE_MIN = new BlockPos(-2, FLOOR + 1, -2);
	private static final BlockPos INSIDE_MAX = new BlockPos(2, FLOOR + 3, 3);
	/** Zone de l'image où se voit l'intérieur de la cabine (fractions de l'image). */
	private static final double[] CABIN_REGION = {0.38, 0.30, 0.62, 0.62};

	@Override
	public void runTest(ClientGameTestContext context) {
		if (!ClientTestFilter.enabled(this)) {
			return;
		}
		boolean gravity = ShipSettings.gravityEnabled;
		ShipSettings.gravityEnabled = false;
		try {
			run(context);
		} finally {
			ShipSettings.gravityEnabled = gravity;
			context.runOnClient(minecraft -> {
				ShipMesh.setInternalLightOverride(null);
				minecraft.options.setCameraType(CameraType.FIRST_PERSON);
			});
		}
	}

	private void run(ClientGameTestContext context) {
		context.runOnClient(minecraft -> HudVisibility.hide(minecraft, true));
		try (TestSingleplayerContext world = context.worldBuilder().create()) {
			TestServerContext server = world.getServer();
			world.getConnection().waitForChunksRender();
			server.runCommand("time set midnight");
			server.runCommand("weather clear");
			server.runCommand("gamerule advance_time false");
			server.runCommand("gamemode spectator @a");
			look(server, EYE, TARGET);
			buildCabin(server);
			context.waitTicks(10);
			world.getConnection().waitForChunksRender();

			// Lumière de blocs vanilla dans la cabine (monde), puis lumière interne après l'assemblage.
			List<Integer> vanilla = context.computeOnClient(minecraft -> {
				List<Integer> levels = new ArrayList<>();
				for (BlockPos pos : BlockPos.betweenClosed(INSIDE_MIN, INSIDE_MAX)) {
					levels.add(minecraft.level.getBrightness(LightLayer.BLOCK, pos));
				}
				return levels;
			});
			Path before = Shots.take(context, "light_01_nuit_avant_assemblage");
			server.runCommand("spacecraft ship assemble 0 " + FLOOR + " 0");
			context.waitTicks(10);
			world.getConnection().waitForChunksRender();
			// Origine des positions locales : celle du serveur (l'entité client ne la reçoit pas, voir BACKLOG).
			BlockPos origin = server.computeOnServer(s -> ShipManager.get(s.overworld()).ships().iterator().next().getSeedOrigin());
			String parity = context.computeOnClient(minecraft -> {
				ShipEntity ship = ship(minecraft);
				ShipMesh mesh = ((ClientShipState) ship.getClientExtension()).mesh();
				int index = 0;
				int differences = 0;
				StringBuilder first = new StringBuilder();
				for (BlockPos pos : BlockPos.betweenClosed(INSIDE_MIN, INSIDE_MAX)) {
					int internal = mesh.blockLight(pos.getX() - origin.getX(), pos.getY() - origin.getY(), pos.getZ() - origin.getZ());
					int expected = vanilla.get(index++);
					if (internal != expected) {
						differences++;
						if (first.length() < 200) {
							first.append(pos.toShortString()).append(" : ").append(internal).append(" au lieu de ").append(expected).append(" ; ");
						}
					}
				}
				return differences == 0 ? "identique (" + index + " cases, " + mesh.light().litCells() + " cases éclairées à bord, "
					+ countEmitters(ship) + " émetteurs)" : differences + " cases différentes : " + first;
			});
			Path after = Shots.take(context, "light_02_nuit_apres_assemblage");
			ShipMeshes.Difference difference = ShipMeshes.compare(before, after, 6);

			// Contrôle : lumière interne coupée, la cabine redevient sombre.
			context.runOnClient(minecraft -> {
				ShipMesh.setInternalLightOverride(false);
				ShipEntity ship = ship(minecraft);
				((ClientShipState) ship.getClientExtension()).mesh().markAllDirty(ship.getStorage());
			});
			context.waitTicks(3);
			Path dark = Shots.take(context, "light_03_nuit_sans_lumiere_interne");
			context.runOnClient(minecraft -> {
				ShipMesh.setInternalLightOverride(null);
				ShipEntity ship = ship(minecraft);
				((ClientShipState) ship.getClientExtension()).mesh().markAllDirty(ship.getStorage());
			});
			context.waitTicks(3);
			double[] luminance = {
				region(before), region(after), region(dark)
			};
			SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[ShipLightTest] lumière de blocs dans la cabine, vanilla / interne : %s ; captures avant/après "
					+ "assemblage %.3f %% des pixels (écart max %d) ; luminance de la cabine : monde %.1f, interne %.1f, coupée %.1f", parity,
				difference.percent(), difference.maxDelta(), luminance[0], luminance[1], luminance[2]));
			if (!parity.startsWith("identique")) {
				throw new AssertionError("Lumière interne différente du moteur vanilla : " + parity);
			}
			if (luminance[1] < 0.8 * luminance[0] || luminance[1] < 1.5 * luminance[2]) {
				throw new AssertionError(String.format(Locale.ROOT, "Cabine mal éclairée : monde %.1f, interne %.1f, coupée %.1f",
					luminance[0], luminance[1], luminance[2]));
			}

			playerIsLit(context, server, world);
		}
	}

	/** Joueur attaché dans la cabine, vu de face (troisième personne) : sa lumière de rendu vient de la lumière interne. */
	private static void playerIsLit(ClientGameTestContext context, TestServerContext server, TestSingleplayerContext world) {
		server.runCommand("gamemode survival @a");
		server.runCommand("effect give @a minecraft:resistance infinite 4 true");
		server.runCommand(String.format(Locale.ROOT, "tp @a 0.5 %d 1.5 0 0", FLOOR + 1));
		context.waitTicks(10);
		world.getConnection().waitForChunksRender();
		String light = context.computeOnClient(minecraft -> {
			if (!ShipAttachable.isAttached(minecraft.player)) {
				return "joueur non attaché";
			}
			minecraft.options.setCameraType(CameraType.THIRD_PERSON_FRONT);
			// Extraction du niveau (fenêtre de K6 ouverte) : entre deux images, sans elle, pas de lumière interne (poupée).
			EntityRenderState state = LevelRenderStates.create(minecraft, minecraft.player, 1.0F);
			ShipEntity ship = ship(minecraft);
			Vec3 eye = ShipAttachable.of(minecraft.player).feet.add(0.0, minecraft.player.getEyeHeight(), 0.0);
			int internal = ((ClientShipState) ship.getClientExtension()).mesh().blockLight((int) Math.floor(eye.x), (int) Math.floor(eye.y),
				(int) Math.floor(eye.z));
			return String.format(Locale.ROOT, "bloc %d (interne aux yeux %d), ciel %d", LightCoordsUtil.block(state.lightCoords), internal,
				LightCoordsUtil.sky(state.lightCoords));
		});
		context.waitTicks(3);
		Shots.take(context, "light_04_joueur_eclaire");
		context.runOnClient(minecraft -> minecraft.options.setCameraType(CameraType.FIRST_PERSON));
		server.runCommand("gamemode spectator @a");
		SpaceCraft.LOGGER.info("[ShipLightTest] joueur attaché dans la cabine, lumière de rendu : {}", light);
		if (!light.startsWith("bloc ")) {
			throw new AssertionError("Joueur : " + light);
		}
		int block = Integer.parseInt(light.substring(5, light.indexOf(' ', 5)));
		if (block < 9) {
			throw new AssertionError("Joueur à bord non éclairé par la lumière interne : " + light);
		}
	}

	/**
	 * Cabine 7 × 5 × 7 : plancher et toit d'armure légère, murs à l'est, à l'ouest et au nord, ouverte au sud ; lanterne au sol
	 * (coin nord-ouest), lanterne de mer au plafond, pilier d'armure lourde au milieu.
	 */
	private static void buildCabin(TestServerContext server) {
		int wallMin = FLOOR + 1;
		int roof = FLOOR + 4;
		server.runCommand(String.format(Locale.ROOT, "fill -3 %d -3 3 %d 3 spacecraft:light_armor_block", FLOOR, FLOOR));
		server.runCommand(String.format(Locale.ROOT, "fill -3 %d -3 3 %d 3 spacecraft:light_armor_block", roof, roof));
		server.runCommand(String.format(Locale.ROOT, "fill -3 %d -3 3 %d -3 spacecraft:light_armor_block", wallMin, roof - 1));
		server.runCommand(String.format(Locale.ROOT, "fill -3 %d -3 -3 %d 3 spacecraft:light_armor_block", wallMin, roof - 1));
		server.runCommand(String.format(Locale.ROOT, "fill 3 %d -3 3 %d 3 spacecraft:light_armor_block", wallMin, roof - 1));
		server.runCommand(String.format(Locale.ROOT, "fill 0 %d -1 0 %d -1 spacecraft:heavy_armor_block", wallMin, roof - 1));
		server.runCommand(String.format(Locale.ROOT, "setblock -2 %d -2 minecraft:lantern", wallMin));
		server.runCommand(String.format(Locale.ROOT, "setblock 1 %d -1 minecraft:sea_lantern", roof));
	}

	private static int countEmitters(ShipEntity ship) {
		int[] count = {0};
		ship.getStorage().forEachBlock((x, y, z, state) -> {
			if (state.getLightEmission() > 0) {
				count[0]++;
			}
		});
		return count[0];
	}

	private static double region(Path image) {
		return ShipMeshes.meanLuminance(image, CABIN_REGION[0], CABIN_REGION[1], CABIN_REGION[2], CABIN_REGION[3]);
	}

	private static ShipEntity ship(Minecraft minecraft) {
		return ShipManager.get(minecraft.level).ships().iterator().next();
	}

	private static void look(TestServerContext server, Vec3 eye, Vec3 target) {
		Vec3 d = target.subtract(eye);
		float yaw = (float) (Math.atan2(-d.x, d.z) * 180.0 / Math.PI);
		float pitch = (float) (-Math.atan2(d.y, Math.sqrt(d.x * d.x + d.z * d.z)) * 180.0 / Math.PI);
		server.runCommand(String.format(Locale.ROOT, "tp @a %.2f %.2f %.2f %.2f %.2f", eye.x, eye.y - 1.62, eye.z, yaw, pitch));
	}
}
