package com.spacecraft.test.client;

import com.spacecraft.SpaceCraft;
import com.spacecraft.client.logic.ButtonPanelHud;
import com.spacecraft.client.ship.ShipTargeting;
import com.spacecraft.content.block.logic.ButtonPanelBlock;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.logic.ActionList;
import com.spacecraft.logic.ActionSlot;
import com.spacecraft.logic.ActionTarget;
import com.spacecraft.logic.ButtonPanelBlockEntity;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.ShipRaycast;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.geom.builders.UVPair;
import net.minecraft.client.renderer.block.dispatch.BlockStateModel;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.joml.Vector3d;
import org.joml.Vector3fc;
import org.jspecify.annotations.Nullable;

/**
 * Panneau de boutons, vrais clics (retour de jeu du 2026-10-22 : « un appui déclenche tous les boutons paramétrés ») ; captures
 * dans build/run/clientGameTest/screenshots :
 * <ul>
 *   <li>panneau mural (face sud) : clic droit sur le 1er puis sur le 4e bouton ({@code button_01}, {@code button_02}) ; panneau
 *       au sol (face vers le haut, l'orientation dont le dessin était inversé) : 1er bouton ({@code button_03}) ; panneau d'un
 *       vaisseau tourné de travers : 1er et 4e boutons ({@code button_04}) ;</li>
 *   <li>la visée vient du modèle que le jeu affiche (quad de la face avant du modèle cuit, UV interpolées), pas du code du
 *       mod : le centre du bouton dessiné est visé, la cible vanilla (ou de vaisseau) doit être ce panneau ;</li>
 *   <li>à chaque clic : un seul appui accepté, ce bouton retenu, seule sa lampe éteinte, lui seul allumé ; sous le réticule,
 *       « Bouton N » (avec son libellé quand il en a un).</li>
 * </ul>
 */
public class ButtonPanelClientGameTest implements FabricClientGameTest {
	private static final int FLOOR_Y = -60;
	private static final BlockPos BATTERY = new BlockPos(0, FLOOR_Y, -3);
	private static final BlockPos WALL_PANEL = BATTERY.above();
	private static final BlockPos FLOOR_PANEL = new BlockPos(1, FLOOR_Y, -2);
	private static final List<BlockPos> LAMPS = List.of(BATTERY.west(), BATTERY.east(), BATTERY.north(), BATTERY.north().west());
	/** Vaisseau : pont 3 × 3 en l'air, batterie au centre, panneau face au sud dessus, quatre lampes autour. */
	private static final BlockPos SHIP_BATTERY = new BlockPos(7, FLOOR_Y + 2, -3);
	private static final BlockPos SHIP_PANEL = SHIP_BATTERY.above();
	private static final List<BlockPos> SHIP_LAMPS = List.of(SHIP_BATTERY.west(), SHIP_BATTERY.east(), SHIP_BATTERY.north(),
		SHIP_BATTERY.north().west());
	/** Centre de l'image de chaque touche dans {@code button_panel_keys} et {@code button_panel_glow} (pixels de modèle). */
	private static final double[][] KEY_IMAGES = {{2.25, 2.25}, {7.25, 2.25}, {2.25, 7.25}, {7.25, 7.25}};

	/**
	 * Panneau visé : du monde ({@code shipId} −1) ou d'un vaisseau (positions locales), avec la lampe de chaque bouton (repris par
	 * {@code FacingRollClientGameTest} : panneau au roulis 1).
	 */
	record Target(int shipId, BlockPos panel, List<BlockPos> lamps, List<String> labels) {
	}

	@Override
	public void runTest(ClientGameTestContext context) {
		if (!ClientTestFilter.enabled(this)) {
			return;
		}
		context.runOnClient(minecraft -> HudVisibility.hide(minecraft, false));
		try (TestSingleplayerContext world = context.worldBuilder().create()) {
			TestServerContext server = world.getServer();
			world.getConnection().waitForChunksRender();
			server.runCommand("time set noon");
			server.runCommand("weather clear");
			server.runCommand("gamerule advance_time false");
			server.runCommand("gamemode creative @a");
			server.runCommand("setblock " + pos(BATTERY) + " spacecraft:battery");
			for (BlockPos lamp : LAMPS) {
				server.runCommand("setblock " + pos(lamp) + " spacecraft:interior_light");
			}
			server.runCommand("setblock " + pos(WALL_PANEL) + " spacecraft:button_panel[facing=south]");
			server.runCommand("setblock " + pos(FLOOR_PANEL) + " spacecraft:button_panel[facing=up]");
			server.runCommand("tp @a 0.5 " + FLOOR_Y + " -0.5 180 20");
			context.waitTicks(5);
			List<String> wallLabels = List.of("Sas", "", "", "Hangar");
			server.runOnServer(minecraftServer -> {
				ServerLevel level = minecraftServer.overworld();
				((BatteryBlockEntity) level.getBlockEntity(BATTERY)).setStored(((BatteryBlockEntity) level.getBlockEntity(BATTERY)).capacity());
				configure((ButtonPanelBlockEntity) level.getBlockEntity(WALL_PANEL), lampsOf(level, LAMPS), wallLabels);
				configure((ButtonPanelBlockEntity) level.getBlockEntity(FLOOR_PANEL), lampsOf(level, LAMPS), List.of("", "", "", ""));
			});
			// Grille statique refaite (délai de reconstruction) et alimentée avant les appuis.
			context.waitTicks(15);
			world.getConnection().waitForChunksRender();

			Target wall = new Target(-1, WALL_PANEL, LAMPS, wallLabels);
			Target floor = new Target(-1, FLOOR_PANEL, LAMPS, List.of("", "", "", ""));
			press(context, server, world, wall, 0, "button_01_mur_bouton1");
			press(context, server, world, wall, 3, "button_02_mur_bouton4");
			press(context, server, world, floor, 0, "button_03_sol_bouton1");
			press(context, server, world, floor, 3, null);

			Target ship = buildShip(context, server, world);
			press(context, server, world, ship, 0, null);
			press(context, server, world, ship, 3, "button_04_vaisseau_bouton4");
		}
	}

	static String pos(BlockPos pos) {
		return pos.getX() + " " + pos.getY() + " " + pos.getZ();
	}

	static List<SEBlockEntity> lampsOf(ServerLevel level, List<BlockPos> positions) {
		return positions.stream().map(pos -> (SEBlockEntity) level.getBlockEntity(pos)).toList();
	}

	/** Bouton {@code i} : éteindre la lampe {@code i} ; libellés donnés. */
	static void configure(ButtonPanelBlockEntity panel, List<SEBlockEntity> lamps, List<String> labels) {
		for (int i = 0; i < ButtonPanelBlockEntity.BUTTONS; i++) {
			panel.setActionList(i, ActionList.EMPTY.with(0, Optional.of(new ActionSlot(new ActionTarget.BlockRef(lamps.get(i).blockId()), "off"))));
			panel.setLabel(i, labels.get(i));
		}
	}

	/** Vaisseau assemblé puis tourné de travers (lacet, tangage, roulis) et ancré ; panneau face au sud en local. */
	private static Target buildShip(ClientGameTestContext context, TestServerContext server, TestSingleplayerContext world) {
		BlockPos deck = SHIP_BATTERY.below();
		server.runCommand("fill " + pos(deck.offset(-1, 0, -1)) + " " + pos(deck.offset(1, 0, 1)) + " spacecraft:light_armor_block");
		server.runCommand("setblock " + pos(SHIP_BATTERY) + " spacecraft:battery");
		for (BlockPos lamp : SHIP_LAMPS) {
			server.runCommand("setblock " + pos(lamp) + " spacecraft:interior_light");
		}
		server.runCommand("setblock " + pos(SHIP_PANEL) + " spacecraft:button_panel[facing=south]");
		context.waitTicks(3);
		server.runCommand("spacecraft ship assemble " + pos(deck));
		context.waitTicks(5);
		List<String> labels = List.of("", "", "", "Soute");
		Target target = server.computeOnServer(minecraftServer -> {
			ServerLevel level = minecraftServer.overworld();
			ShipEntity ship = ShipManager.get(level).nearest(Vec3.atCenterOf(SHIP_BATTERY), 4.0)
				.orElseThrow(() -> new AssertionError("vaisseau du panneau non assemblé"));
			BlockPos panel = local(ship, SHIP_PANEL);
			List<BlockPos> lamps = SHIP_LAMPS.stream().map(lamp -> local(ship, lamp)).toList();
			ship.setAnchored(true);
			ship.setPose(new Vector3d(ship.getTransform().position()).add(0.0, 0.5, 0.0), new Quaterniond()
				.rotateY(Math.toRadians(25.0)).rotateX(Math.toRadians(-15.0)).rotateZ(Math.toRadians(20.0)));
			BatteryBlockEntity battery = (BatteryBlockEntity) ship.blockEntityHost().get(local(ship, SHIP_BATTERY));
			battery.setStored(battery.capacity());
			configure((ButtonPanelBlockEntity) ship.blockEntityHost().get(panel), lamps.stream().map(lamp -> ship.blockEntityHost().get(lamp)).toList(),
				labels);
			return new Target(ship.getId(), panel, lamps, labels);
		});
		server.runCommand("tp @a 7.5 " + FLOOR_Y + " 0.0 180 0");
		context.waitTicks(10);
		world.getConnection().waitForChunksRender();
		return target;
	}

	/** Position locale (pose d'assemblage, avant toute rotation) du bloc du monde {@code world}. */
	private static BlockPos local(ShipEntity ship, BlockPos world) {
		return BlockPos.containing(ship.getTransform().toLocal(Vec3.atCenterOf(world)));
	}

	private static @Nullable ShipEntity serverShip(MinecraftServer server, int shipId) {
		return ShipManager.get(server.overworld()).byId(shipId);
	}

	private static ButtonPanelBlockEntity panel(MinecraftServer server, Target target) {
		if (target.shipId() < 0) {
			return (ButtonPanelBlockEntity) server.overworld().getBlockEntity(target.panel());
		}
		return (ButtonPanelBlockEntity) serverShip(server, target.shipId()).blockEntityHost().get(target.panel());
	}

	private static List<SEBlockEntity> lamps(MinecraftServer server, Target target) {
		if (target.shipId() < 0) {
			return lampsOf(server.overworld(), target.lamps());
		}
		ShipEntity ship = serverShip(server, target.shipId());
		return target.lamps().stream().map(lamp -> (SEBlockEntity) ship.blockEntityHost().get(lamp)).toList();
	}

	/**
	 * Visée du centre du bouton {@code button} d'après le modèle affiché, clic droit réel, puis vérifications : un appui, ce
	 * bouton, seule sa lampe éteinte, lui seul allumé ; capture {@code shot} (si non nul) pendant qu'il est allumé.
	 */
	static void press(ClientGameTestContext context, TestServerContext server, TestSingleplayerContext world, Target target, int button,
		@Nullable String shot) {
		server.runOnServer(minecraftServer -> lamps(minecraftServer, target).forEach(lamp -> lamp.setEnabled(true)));
		int before = server.computeOnServer(minecraftServer -> panel(minecraftServer, target).presses());
		context.waitTicks(12);
		Vec3 aim = context.computeOnClient(minecraft -> buttonCenter(minecraft, target, button));
		context.runOnClient(minecraft -> lookAt(minecraft, aim));
		context.waitTicks(2);
		String aimed = context.computeOnClient(minecraft -> aimedPanel(minecraft, target, aim));
		if (!aimed.isEmpty()) {
			throw new AssertionError("Visée du bouton " + (button + 1) + " de " + target + " : " + aimed);
		}
		String label = target.labels().get(button);
		context.waitFor(minecraft -> ButtonPanelHud.aimedButton() == button && ButtonPanelHud.aimedLabel().equals(label), 60);
		context.getInput().pressKey(options -> options.keyUse);
		context.waitTicks(2);
		String result = server.computeOnServer(minecraftServer -> {
			ButtonPanelBlockEntity panel = panel(minecraftServer, target);
			List<Boolean> states = lamps(minecraftServer, target).stream().map(SEBlockEntity::isEnabled).toList();
			BlockState state = panel.getBlockState();
			return "appuis +" + (panel.presses() - before) + ", bouton " + panel.lastButton() + ", lampes " + states + ", allumé "
				+ state.getValue(ButtonPanelBlock.PRESSED) + "/" + state.getValue(ButtonPanelBlock.BUTTON);
		});
		if (shot != null) {
			// Pendant que le bouton est allumé (10 ticks) : section du monde remaillée, puis capture.
			world.getConnection().waitForChunksRender();
			Shots.take(context, shot);
		}
		List<Boolean> expected = new ArrayList<>();
		for (int i = 0; i < ButtonPanelBlockEntity.BUTTONS; i++) {
			expected.add(i != button);
		}
		String wanted = "appuis +1, bouton " + button + ", lampes " + expected + ", allumé true/" + button;
		SpaceCraft.LOGGER.info("[ButtonPanelTest] {} bouton {} : {}", target.shipId() < 0 ? target.panel().toShortString() : "vaisseau", button + 1, result);
		if (!result.equals(wanted)) {
			throw new AssertionError("Clic sur le bouton " + (button + 1) + " de " + target + " : " + result + " (attendu : " + wanted + ")");
		}
	}

	/** État du panneau visé, vu du client (monde ou vaisseau). */
	private static BlockState clientState(Minecraft minecraft, Target target) {
		if (target.shipId() < 0) {
			return minecraft.level.getBlockState(target.panel());
		}
		return ((ShipEntity) minecraft.level.getEntity(target.shipId())).getBlockState(target.panel());
	}

	/** Centre du bouton dessiné, en repère monde : point du modèle cuit, puis pose du vaisseau vue par le client. */
	private static Vec3 buttonCenter(Minecraft minecraft, Target target, int button) {
		Vec3 inBlock = bakedPoint(minecraft, clientState(minecraft, target), button);
		Vec3 grid = Vec3.atLowerCornerOf(target.panel()).add(inBlock);
		return target.shipId() < 0 ? grid : ((ShipEntity) minecraft.level.getEntity(target.shipId())).getTransform().toWorld(grid);
	}

	/**
	 * Centre (relatif au coin du bloc) de la touche {@code button}, lu sur le modèle cuit que le jeu affiche : quad de texture
	 * {@code button_panel_keys} (au repos) ou {@code button_panel_glow} (enfoncée) dont les UV contiennent le centre de l'image de la
	 * touche, UV de ses sommets interpolées (sans le code du mod).
	 */
	private static Vec3 bakedPoint(Minecraft minecraft, BlockState state, int button) {
		BlockStateModel model = minecraft.getModelManager().getBlockStateModelSet().get(state);
		List<BlockStateModelPart> parts = new ArrayList<>();
		model.collectParts(RandomSource.create(42L), parts);
		List<Direction> sides = new ArrayList<>(List.of(Direction.values()));
		sides.add(null);
		for (BlockStateModelPart part : parts) {
			for (Direction side : sides) {
				for (BakedQuad quad : part.getQuads(side)) {
					TextureAtlasSprite sprite = quad.materialInfo().sprite();
					String name = sprite.contents().name().getPath();
					if (name.startsWith("block/button_panel_keys") || name.startsWith("block/button_panel_glow")) {
						Vec3 point = onQuad(quad, sprite.getU((float) (KEY_IMAGES[button][0] / 16.0)), sprite.getV((float) (KEY_IMAGES[button][1] / 16.0)));
						if (point != null) {
							return point;
						}
					}
				}
			}
		}
		throw new AssertionError("touche " + (button + 1) + " introuvable dans le modèle de " + state);
	}

	/** Point du quad (parallélogramme, UV affines) de coordonnées de texture {@code (u, v)}, null si elles sont hors du quad. */
	private static @Nullable Vec3 onQuad(BakedQuad quad, float u, float v) {
		Vector3fc p0 = quad.position(0);
		Vector3fc p1 = quad.position(1);
		Vector3fc p3 = quad.position(3);
		float u0 = UVPair.unpackU(quad.packedUV(0));
		float v0 = UVPair.unpackV(quad.packedUV(0));
		double au = UVPair.unpackU(quad.packedUV(1)) - u0;
		double av = UVPair.unpackV(quad.packedUV(1)) - v0;
		double bu = UVPair.unpackU(quad.packedUV(3)) - u0;
		double bv = UVPair.unpackV(quad.packedUV(3)) - v0;
		double det = au * bv - bu * av;
		double tu = u - u0;
		double tv = v - v0;
		double alpha = (tu * bv - bu * tv) / det;
		double beta = (au * tv - tu * av) / det;
		if (alpha < -1.0e-3 || alpha > 1.001 || beta < -1.0e-3 || beta > 1.001) {
			return null;
		}
		return new Vec3(p0.x() + alpha * (p1.x() - p0.x()) + beta * (p3.x() - p0.x()), p0.y() + alpha * (p1.y() - p0.y()) + beta * (p3.y() - p0.y()),
			p0.z() + alpha * (p1.z() - p0.z()) + beta * (p3.z() - p0.z()));
	}

	/** Tourne la tête du joueur vers le point monde {@code target}. */
	private static void lookAt(Minecraft minecraft, Vec3 target) {
		Vec3 eye = minecraft.player.getEyePosition();
		Vec3 delta = target.subtract(eye);
		float yaw = (float) Math.toDegrees(Math.atan2(-delta.x, delta.z));
		float pitch = (float) Math.toDegrees(-Math.atan2(delta.y, Math.sqrt(delta.x * delta.x + delta.z * delta.z)));
		minecraft.player.setYRot(yaw);
		minecraft.player.setXRot(pitch);
		minecraft.player.yRotO = yaw;
		minecraft.player.xRotO = pitch;
	}

	/** Vide si la cible visée est ce panneau, au point visé ; sinon la description de l'écart. */
	private static String aimedPanel(Minecraft minecraft, Target target, Vec3 aim) {
		if (target.shipId() < 0) {
			HitResult hit = minecraft.hitResult;
			if (!(hit instanceof BlockHitResult block) || hit.getType() != HitResult.Type.BLOCK || !block.getBlockPos().equals(target.panel())) {
				return "cible " + hit + (hit instanceof BlockHitResult block ? " " + block.getBlockPos() : "");
			}
			return hit.getLocation().distanceTo(aim) < 0.02 ? "" : "point " + hit.getLocation() + " au lieu de " + aim;
		}
		ShipRaycast.Hit hit = ShipTargeting.current();
		if (hit == null || hit.ship().getId() != target.shipId() || !hit.localPos().equals(target.panel())) {
			return "cible de vaisseau " + (hit == null ? "aucune" : hit.ship().getId() + " " + hit.localPos());
		}
		return hit.location().distanceTo(aim) < 0.02 ? "" : "point " + hit.location() + " au lieu de " + aim;
	}
}
