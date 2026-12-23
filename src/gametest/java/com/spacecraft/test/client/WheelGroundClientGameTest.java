package com.spacecraft.test.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.spacecraft.SpaceCraft;
import com.spacecraft.client.render.block.WheelSuspensionRenderer;
import com.spacecraft.client.render.ship.WheelPartRenderer;
import com.spacecraft.client.ship.ClientShipState;
import com.spacecraft.client.ship.ClientWheels;
import com.spacecraft.client.ship.PilotView;
import com.spacecraft.content.blockentity.mech.WheelSuspensionBlockEntity;
import com.spacecraft.network.payload.ShipWheelsPayload;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.collision.LevelCollisionWorld;
import com.spacecraft.ship.control.PilotInput;
import com.spacecraft.ship.math.ShipTransform;
import com.spacecraft.ship.wheel.WheelCast;
import com.spacecraft.ship.wheel.WheelGeometry;
import com.spacecraft.ship.wheel.WheelLayout;
import com.spacecraft.ship.wheel.WheelParams;
import com.spacecraft.ship.wheel.WheelSet;
import com.spacecraft.ship.wheel.WheelSize;
import com.spacecraft.ship.wheel.WheelSpecs;
import com.spacecraft.test.WheelGround;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector3d;
import org.joml.Vector3f;
import org.jspecify.annotations.Nullable;

/**
 * La roue que le joueur voit est-elle posée sur le sol ? (revue des roues, bug « la roue 1×1 rentre dans le bloc sur lequel elle
 * roule »). Pour les trois tailles, le pneu <b>dessiné</b> est mesuré contre les blocs du monde client : ses sommets sont ceux du
 * modèle de roue (facettes de la bande de roulement), placés par la pose même du rendu ({@link WheelSuspensionRenderer#wheelPose},
 * roues extraites par {@link WheelPartRenderer#extract}) puis par la pose du vaisseau au tick. L'écart au sol ({@link WheelGround} :
 * 0 posé, positif en l'air, négatif dans le bloc) est comparé à celui de la roue de la physique côté serveur.
 *
 * <ol>
 *   <li><b>Au repos</b>, véhicule d'essai de chaque taille (rover, camion, porteur) sur sol plat, hauteur de roue réglée à 0 (usine),
 *       au plus bas et au plus haut : le pneu dessiné touche le sol à {@value #REST_TOLERANCE} près. Avant le correctif, le rendu
 *       ignorait le réglage de hauteur : roue dessinée dans le sol de 0,20 / 0,30 / 0,45 bloc au plus bas, en l'air d'autant au plus
 *       haut.</li>
 *   <li><b>Roue d'un bloc du monde</b> (grille statique), mêmes réglages : dessinée là où le lancer de rayons la place.</li>
 *   <li><b>Au bord de son bloc</b>, réglages d'usine : véhicule sur une rangée de dalles que la bande de ses roues gauches ne recouvre
 *       que de {@value #EDGE_OVERLAP} bloc, arrêté puis en roulant. Avant les lignes de rayons de bord ({@code WheelCast}), la roue
 *       descendait dans la dalle.</li>
 *   <li><b>En roulant</b>, véhicule commandé par le serveur (rendu non prédit) : le pneu ne descend pas sous le sol de plus que le
 *       dépassement des coins de son polygone ({@link #cornerOvershoot}).</li>
 *   <li><b>Piloté</b> par le joueur (rendu prédit), rover au plus bas : même borne.</li>
 * </ol>
 * Captures {@code wheelground_*} dans build/run/clientGameTest/screenshots.
 */
public class WheelGroundClientGameTest implements FabricClientGameTest {
	private static final int FLOOR_Y = -60;
	/** Écart toléré entre le pneu dessiné et le sol, véhicule au repos sur sol plat (blocs) : un quart de pixel de modèle. */
	private static final double REST_TOLERANCE = 0.016;
	/** Marge ajoutée au dépassement des coins du polygone, véhicule en mouvement (blocs). */
	private static final double MOVING_MARGIN = 0.03;
	/** Largeur de bande des roues gauches au-dessus des dalles dans le scénario du bord (blocs). */
	private static final double EDGE_OVERLAP = 0.1;
	private static final String TAG = "[WheelGroundClient] ";

	private final List<String> failures = new ArrayList<>();

	@Override
	public void runTest(ClientGameTestContext context) {
		if (!ClientTestFilter.enabled(this)) {
			return;
		}
		context.runOnClient(minecraft -> HudVisibility.hide(minecraft, true));
		try (TestSingleplayerContext world = context.worldBuilder().create()) {
			TestServerContext server = world.getServer();
			world.getConnection().waitForChunksRender();
			server.runCommand("time set noon");
			server.runCommand("weather clear");
			server.runCommand("gamerule advance_time false");
			server.runCommand("gamemode spectator @a");
			server.runCommand("tp @a 12 " + (FLOOR_Y + 3) + " 22 180 10");
			int[] ids = new int[WheelSize.values().length];
			int[] corners = {0, 9, 21};
			for (WheelSize size : WheelSize.values()) {
				int x = corners[size.ordinal()];
				ids[size.ordinal()] = server.computeOnServer(minecraftServer ->
					WheelGround.spawn(minecraftServer.overworld(), size, x, FLOOR_Y, 0.0).getId());
			}
			worldWheels(context, server);
			for (WheelSize size : WheelSize.values()) {
				int id = ids[size.ordinal()];
				context.waitFor(minecraft -> ClientWheels.hasWheels(id), 200);
				atRest(context, server, size, id);
			}
			for (WheelSize size : WheelSize.values()) {
				edge(context, server, size);
			}
			comeBack(context, server, ids);
			for (WheelSize size : WheelSize.values()) {
				rolling(context, server, size, ids[size.ordinal()]);
			}
			piloted(context, server, ids[WheelSize.SMALL.ordinal()]);
		}
		if (!failures.isEmpty()) {
			throw new AssertionError(failures.size() + " écart(s) entre la roue dessinée et le sol :\n" + String.join("\n", failures));
		}
	}

	// --- Scénarios -----------------------------------------------------------------------------------------------

	/** Hauteurs réglées essayées pour une taille : usine, plus bas, plus haut (bornes de la course d'usine). */
	private static double[] heights(WheelSize size) {
		double limit = WheelParams.maxHeight(size.definition().maxTravel());
		return new double[] {0.0, -limit, limit};
	}

	private void atRest(ClientGameTestContext context, TestServerContext server, WheelSize size, int id) {
		for (double height : heights(size)) {
			setHeight(context, server, id, size, height);
			settle(context, server, id);
			double[] physical = server.computeOnServer(minecraftServer -> WheelGround.clearances(minecraftServer.overworld(), ship(minecraftServer, id)));
			double[] drawn = context.computeOnClient(minecraft -> drawn(minecraft, id));
			String label = String.format(Locale.ROOT, "%s au repos, hauteur %+.2f", size.suffix(), height);
			log("%s : roue de la physique %+.4f à %+.4f du sol, pneu dessiné %+.4f à %+.4f", label, physical[0], physical[1], drawn[0], drawn[1]);
			expect(Math.abs(physical[0]) <= REST_TOLERANCE && Math.abs(physical[1]) <= REST_TOLERANCE,
				"%s : la roue de la physique n'est pas posée (%+.4f à %+.4f)", label, physical[0], physical[1]);
			expect(Math.abs(drawn[0]) <= REST_TOLERANCE && Math.abs(drawn[1]) <= REST_TOLERANCE,
				"%s : le pneu dessiné n'est pas posé sur le sol (%+.4f à %+.4f ; négatif : dans le bloc)", label, drawn[0], drawn[1]);
			if (height < 0.0) {
				Vector3d at = server.computeOnServer(minecraftServer -> new Vector3d(ship(minecraftServer, id).getTransform().position()));
				double back = 3.0 + 2.5 * size.ordinal();
				server.runCommand(String.format(Locale.ROOT, "tp @a %.2f %.2f %.2f 152 6", at.x - back, FLOOR_Y + 0.9 + 0.3 * size.ordinal(), at.z - 1.6 * back));
				context.waitTicks(10);
				Shots.take(context, "wheelground_" + size.suffix() + "_au_plus_bas");
			}
		}
		setHeight(context, server, id, size, 0.0);
		settle(context, server, id);
		settingChange(context, server, size, id);
	}

	/**
	 * Réglage sans effet sur la pose (adhérence) changé sur un véhicule au repos : le client reçoit un nouveau jeu de roues, et aucune
	 * image des ticks suivants ne doit dessiner les roues ailleurs que sur le sol (l'état visuel est repris de l'ancien jeu).
	 */
	private void settingChange(ClientGameTestContext context, TestServerContext server, WheelSize size, int id) {
		int version = context.computeOnClient(minecraft -> ClientWheels.of(id).version);
		server.runOnServer(minecraftServer -> WheelGround.tune(ship(minecraftServer, id), params -> params.withFrictionPct(75, size)));
		double low = 0.0;
		boolean received = false;
		for (int tick = 0; tick < 30; tick++) {
			context.waitTick();
			double[] start = context.computeOnClient(minecraft -> drawn(minecraft, id, 0.0F));
			double[] end = context.computeOnClient(minecraft -> drawn(minecraft, id, 1.0F));
			low = Math.min(low, Math.min(start[0], end[0]));
			received |= context.computeOnClient(minecraft -> ClientWheels.of(id).version) != version;
		}
		boolean kept = context.computeOnClient(minecraft -> {
			ClientWheels.accept(new ShipWheelsPayload(id, version + 100, List.of(), false));
			return ClientWheels.hasWheels(id);
		});
		expect(kept, "%s : un paquet de roues invalide a retiré les roues du véhicule", size.suffix());
		log("%s, réglage changé au repos : pneu dessiné à %+.4f du sol au plus bas", size.suffix(), low);
		expect(received, "%s : le client n'a pas reçu le réglage changé", size.suffix());
		expect(low >= -REST_TOLERANCE, "%s, réglage changé au repos : pneu dessiné à %+.4f du sol (négatif : dans le bloc)", size.suffix(), low);
	}

	/**
	 * Roues de blocs du monde (grille statique), une par taille, au-dessus d'une dalle : réglées au plus haut (la roue descend sur la
	 * dalle et se comprime), puis au plus bas (elle pend au-dessus). Le pneu dessiné doit être celui que place le lancer de rayons.
	 */
	private void worldWheels(ClientGameTestContext context, TestServerContext server) {
		for (WheelSize size : WheelSize.values()) {
			BlockPos housing = new BlockPos(-12 - 6 * size.ordinal(), FLOOR_Y + 1 + size.ordinal(), 0);
			server.runCommand("setblock " + pos(housing.north()) + " spacecraft:light_armor_block");
			server.runCommand("setblock " + pos(housing) + " spacecraft:wheel_suspension_" + size.suffix() + "[facing=south]");
			server.runCommand(String.format(Locale.ROOT, "fill %d %d 1 %d %d 3 minecraft:smooth_stone_slab", housing.getX() - 2, FLOOR_Y,
				housing.getX() + 2, FLOOR_Y));
			double limit = WheelParams.maxHeight(size.definition().maxTravel());
			for (double height : new double[] {limit, -limit}) {
				server.runOnServer(minecraftServer -> {
					if (!(minecraftServer.overworld().getBlockEntity(housing) instanceof WheelSuspensionBlockEntity wheel)) {
						throw new AssertionError("roue du monde absente en " + housing);
					}
					wheel.update(params -> params.withHeight(height, size));
				});
				context.waitFor(minecraft -> minecraft.level.getBlockEntity(housing) instanceof WheelSuspensionBlockEntity wheel
					&& Math.abs(wheel.params().sanitized(size).height() - height) < 1.0e-6, 100);
				context.waitTicks(3);
				double physical = server.computeOnServer(minecraftServer -> {
					Level level = minecraftServer.overworld();
					WheelSuspensionBlockEntity wheel = (WheelSuspensionBlockEntity) level.getBlockEntity(housing);
					WheelSet.Spec spec = WheelSpecs.local(size, wheel.params(), housing.getX(), housing.getY(), housing.getZ(), wheel.mount(), wheel.isWorking());
					double[] rolling = new double[3];
					WheelGeometry.rollingDirection(spec.axisX(), spec.axisY(), spec.axisZ(), spec.upX(), spec.upY(), spec.upZ(), rolling);
					return WheelGround.clearance(level, WheelGround.cylinder(spec, WheelCast.compression(new LevelCollisionWorld(level), spec), rolling, null));
				});
				double drawn = context.computeOnClient(minecraft -> {
					WheelSuspensionBlockEntity wheel = (WheelSuspensionBlockEntity) minecraft.level.getBlockEntity(housing);
					WheelSuspensionRenderer renderer = new WheelSuspensionRenderer();
					WheelSuspensionRenderer.State state = renderer.createRenderState();
					renderer.extractRenderState(wheel, state, 1.0F, Vec3.ZERO, null);
					return WheelGround.clearance(minecraft.level, tread(housing, state.size, state.mount, state.height, state.compression, state.roll,
						state.steer, false, null));
				});
				String label = String.format(Locale.ROOT, "roue %s d'un bloc du monde, hauteur %+.2f", size.suffix(), height);
				log("%s : roue de la physique à %+.4f de la dalle, pneu dessiné à %+.4f", label, physical, drawn);
				if (height > 0.0) {
					expect(Math.abs(physical) <= REST_TOLERANCE, "%s : la roue de la physique n'est pas posée sur la dalle (%+.4f)", label, physical);
				}
				expect(Math.abs(drawn - physical) <= REST_TOLERANCE, "%s : pneu dessiné à %+.4f de la dalle, la physique le place à %+.4f", label, drawn,
					physical);
			}
		}
	}

	/** Véhicule d'usine au bord d'une rangée de dalles (bande des roues gauches à cheval), au repos puis lancé le long du bord. */
	private void edge(ClientGameTestContext context, TestServerContext server, WheelSize size) {
		// Loin à l'est, une bande de dalles par taille, dont le bord ouest est une arête de bloc.
		int border = 60 + 30 * size.ordinal();
		server.runCommand(String.format(Locale.ROOT, "tp @a %d %d 16 160 12", border - 6, FLOOR_Y + 3));
		context.waitTicks(20);
		server.runCommand(String.format(Locale.ROOT, "fill %d %d -40 %d %d 20 minecraft:smooth_stone_slab", border, FLOOR_Y, border + 14, FLOOR_Y));
		double wheelCenter = 0.5 - WheelLayout.axleOffset(size);
		double corner = border + EDGE_OVERLAP - size.definition().width() / 2.0 - wheelCenter;
		int id = server.computeOnServer(minecraftServer -> WheelGround.spawn(minecraftServer.overworld(), size, corner, FLOOR_Y + 0.5, 0.0).getId());
		context.waitFor(minecraft -> ClientWheels.hasWheels(id), 200);
		settle(context, server, id);
		double[] rest = context.computeOnClient(minecraft -> drawn(minecraft, id));
		String label = String.format(Locale.ROOT, "%s au bord d'une dalle (%.2f bloc de bande dessus)", size.suffix(), EDGE_OVERLAP);
		Vector3d at = server.computeOnServer(minecraftServer -> new Vector3d(ship(minecraftServer, id).getTransform().position()));
		server.runCommand(String.format(Locale.ROOT, "tp @a %.2f %.2f %.2f 180 8", border - 0.8, FLOOR_Y + 0.8 + 0.4 * size.ordinal(),
			at.z + 6.0 + 2.5 * size.ordinal()));
		context.waitTicks(10);
		Shots.take(context, "wheelground_" + size.suffix() + "_bord");
		double low = Double.POSITIVE_INFINITY;
		PilotInput forward = new PilotInput(0.0F, 0.0F, 0.5F, 0.0F, 0.0F, 0.0F);
		for (int tick = 0; tick < 50; tick++) {
			server.runOnServer(minecraftServer -> ship(minecraftServer, id).applyPilotInput(forward, false));
			context.waitTick();
			low = Math.min(low, context.computeOnClient(minecraft -> drawn(minecraft, id))[0]);
		}
		log("%s : pneu dessiné à %+.4f au repos, %+.4f au plus bas en roulant", label, rest[0], low);
		expect(Math.abs(rest[0]) <= REST_TOLERANCE, "%s, au repos : pneu dessiné à %+.4f (négatif : dans la dalle)", label, rest[0]);
		expect(low >= -(cornerOvershoot(size) + MOVING_MARGIN), "%s, en roulant : pneu dessiné à %+.4f (négatif : dans la dalle)", label, low);
		server.runOnServer(minecraftServer -> ship(minecraftServer, id).discard());
		context.waitTicks(5);
	}

	/**
	 * Retour près des véhicules de départ. Juste après la téléportation, le client a encore leur ancienne copie ; le suivi vanilla la retire
	 * puis la renvoie avec les tronçons : on attend donc qu'ils soient tous là, sans interruption, pendant 40 ticks.
	 */
	private static void comeBack(ClientGameTestContext context, TestServerContext server, int[] ids) {
		server.runCommand("tp @a 12 " + (FLOOR_Y + 3) + " 22 180 10");
		int present = 0;
		int absent = 0;
		for (int tick = 0; tick < 400 && present < 40; tick++) {
			context.waitTick();
			boolean all = context.computeOnClient(minecraft -> Arrays.stream(ids).allMatch(id -> minecraft.level.getEntity(id) instanceof ShipEntity
				&& ClientWheels.hasWheels(id)));
			present = all ? present + 1 : 0;
			absent += all ? 0 : 1;
		}
		log("retour près des véhicules : absents du client pendant %d ticks", absent);
		if (present < 40) {
			throw new AssertionError("véhicules de départ absents du client après le retour du joueur");
		}
	}

	/** Véhicule lancé vers le nord par le serveur (rendu non prédit) : écart du pneu dessiné au sol, tick après tick. */
	private void rolling(ClientGameTestContext context, TestServerContext server, WheelSize size, int id) {
		double low = Double.POSITIVE_INFINITY;
		double high = Double.NEGATIVE_INFINITY;
		PilotInput forward = new PilotInput(0.0F, 0.0F, 1.0F, 0.0F, 0.0F, 0.0F);
		for (int tick = 0; tick < 60; tick++) {
			server.runOnServer(minecraftServer -> ship(minecraftServer, id).applyPilotInput(forward, false));
			context.waitTick();
			double[] drawn = context.computeOnClient(minecraft -> drawn(minecraft, id));
			low = Math.min(low, drawn[0]);
			high = Math.max(high, drawn[1]);
		}
		double speed = server.computeOnServer(minecraftServer -> ship(minecraftServer, id).getVelocity().length());
		PilotInput brake = new PilotInput(0.0F, 1.0F, 0.0F, 0.0F, 0.0F, 0.0F);
		for (int tick = 0; tick < 60; tick++) {
			server.runOnServer(minecraftServer -> ship(minecraftServer, id).applyPilotInput(brake, false));
			context.waitTick();
		}
		String label = size.suffix() + " en roulant (commandé par le serveur, " + String.format(Locale.ROOT, "%.1f", speed) + " m/s atteints)";
		log("%s : pneu dessiné de %+.4f à %+.4f du sol (coins du polygone : %.4f sous le cercle)", label, low, high, cornerOvershoot(size));
		expect(low >= -(cornerOvershoot(size) + MOVING_MARGIN) && high <= MOVING_MARGIN,
			"%s : pneu dessiné de %+.4f à %+.4f du sol (négatif : dans le bloc)", label, low, high);
	}

	/** Rover au plus bas, piloté par le joueur (rendu prédit) : arrêté, puis touche « avancer » tenue. */
	private void piloted(ClientGameTestContext context, TestServerContext server, int id) {
		WheelSize size = WheelSize.SMALL;
		double height = heights(size)[1];
		setHeight(context, server, id, size, height);
		settle(context, server, id);
		server.runCommand("gamemode creative @a");
		String seated = server.computeOnServer(minecraftServer -> {
			ShipEntity ship = ship(minecraftServer, id);
			ServerPlayer player = minecraftServer.getPlayerList().getPlayers().getFirst();
			return ship.trySeat(player, ship.seats().firstCockpit()) + " passager=" + (player.getVehicle() == ship);
		});
		context.waitTicks(30);
		if (!context.computeOnClient(minecraft -> PilotView.isControlling())) {
			throw new AssertionError("le joueur devrait être aux commandes du rover : " + seated);
		}
		double[] parked = context.computeOnClient(minecraft -> drawn(minecraft, id));
		String label = String.format(Locale.ROOT, "%s piloté, hauteur %+.2f", size.suffix(), height);
		log("%s, à l'arrêt : pneu dessiné de %+.4f à %+.4f du sol", label, parked[0], parked[1]);
		double low = Double.POSITIVE_INFINITY;
		double high = Double.NEGATIVE_INFINITY;
		context.getInput().holdKey(options -> options.keyUp);
		try {
			for (int tick = 0; tick < 50; tick++) {
				context.waitTick();
				double[] drawn = context.computeOnClient(minecraft -> drawn(minecraft, id));
				low = Math.min(low, drawn[0]);
				high = Math.max(high, drawn[1]);
			}
		} finally {
			context.getInput().releaseKey(options -> options.keyUp);
		}
		Shots.take(context, "wheelground_1x1_pilote_au_plus_bas");
		log("%s, en roulant : pneu dessiné de %+.4f à %+.4f du sol", label, low, high);
		double bound = cornerOvershoot(size) + MOVING_MARGIN;
		expect(parked[0] >= -bound && parked[1] <= MOVING_MARGIN, "%s, à l'arrêt : pneu dessiné de %+.4f à %+.4f du sol (négatif : dans le bloc)",
			label, parked[0], parked[1]);
		expect(low >= -bound && high <= MOVING_MARGIN, "%s, en roulant : pneu dessiné de %+.4f à %+.4f du sol (négatif : dans le bloc)", label, low,
			high);
		server.runOnServer(minecraftServer -> minecraftServer.getPlayerList().getPlayers().getFirst().stopRiding());
		context.waitTicks(5);
	}

	// --- Mesure du pneu dessiné ----------------------------------------------------------------------------------

	/**
	 * Sommets (monde) des facettes de la bande de roulement d'une roue dessinée : modèle de roue de la taille, placé par la pose du
	 * rendu depuis le coin du bloc de suspension {@code housing}, puis par {@code transform} (null : bloc du monde).
	 */
	private static List<Vector3d> tread(BlockPos housing, WheelSize size, Direction mount, double height, double compression, float roll, float steer,
			boolean mirrored, @Nullable ShipTransform transform) {
		PoseStack stack = new PoseStack();
		stack.translate(housing.getX(), housing.getY(), housing.getZ());
		WheelSuspensionRenderer.wheelPose(stack, size, mount, height, compression, roll, steer, mirrored);
		Matrix4f pose = stack.last().pose();
		List<Vector3d> points = new ArrayList<>();
		Direction[] faces = Direction.values();
		for (BlockStateModelPart part : WheelSuspensionRenderer.wheelParts(size)) {
			for (int k = -1; k < faces.length; k++) {
				for (BakedQuad quad : part.getQuads(k < 0 ? null : faces[k])) {
					if (!quad.materialInfo().sprite().contents().name().getPath().contains("wheel_tread")) {
						continue;
					}
					for (int vertex = 0; vertex < BakedQuad.VERTEX_COUNT; vertex++) {
						Vector3f local = pose.transformPosition(new Vector3f(quad.position(vertex)));
						Vector3d point = new Vector3d(local.x, local.y, local.z);
						points.add(transform == null ? point : transform.localToWorld(point, new Vector3d()));
					}
				}
			}
		}
		if (points.isEmpty()) {
			throw new AssertionError("aucune facette de bande de roulement dans le modèle de la roue " + size.suffix());
		}
		return points;
	}

	/** Écarts extrêmes au sol des pneus dessinés du vaisseau, à la pose et à l'état des roues du tick client : {@code {bas, haut}}. */
	private static double[] drawn(Minecraft minecraft, int id) {
		return drawn(minecraft, id, 1.0F);
	}

	/** Comme {@link #drawn(Minecraft, int)}, à la fraction d'image {@code partialTick} (0 : début du tick, 1 : fin). */
	private static double[] drawn(Minecraft minecraft, int id, float partialTick) {
		if (!(minecraft.level.getEntity(id) instanceof ShipEntity ship) || !(ship.getClientExtension() instanceof ClientShipState state)) {
			throw new AssertionError("véhicule " + id + " introuvable côté client : entité " + minecraft.level.getEntity(id) + ", joueur en "
				+ minecraft.player.position() + ", tick " + minecraft.level.getGameTime());
		}
		WheelPartRenderer.Frame frame = new WheelPartRenderer().extract(ship, null, partialTick);
		if (frame == null) {
			throw new AssertionError("aucune roue à dessiner pour le véhicule " + id);
		}
		ShipTransform transform = partialTick < 0.5F ? state.previousTransform() : state.currentTransform();
		double low = Double.POSITIVE_INFINITY;
		double high = Double.NEGATIVE_INFINITY;
		for (WheelPartRenderer.Wheel wheel : frame.wheels()) {
			double clearance = WheelGround.clearance(minecraft.level, tread(wheel.pos(), wheel.size(), wheel.mount(), wheel.height(), wheel.compression(),
				wheel.roll(), wheel.steer(), wheel.mirrored(), transform));
			low = Math.min(low, clearance);
			high = Math.max(high, clearance);
		}
		return new double[] {low, high};
	}

	/** Dépassement des coins du polygone du pneu sous le cercle de la physique (blocs) : octogone en 1×1, 16 côtés au-delà. */
	private static double cornerOvershoot(WheelSize size) {
		int sides = size == WheelSize.SMALL ? 8 : 16;
		return size.definition().radius() * (1.0 / Math.cos(Math.PI / sides) - 1.0);
	}

	// --- Outils --------------------------------------------------------------------------------------------------

	/** Règle la hauteur de toutes les roues du véhicule et attend que le client ait reçu le réglage. */
	private static void setHeight(ClientGameTestContext context, TestServerContext server, int id, WheelSize size, double height) {
		server.runOnServer(minecraftServer -> WheelGround.tune(ship(minecraftServer, id), params -> params.withHeight(height, size)));
		context.waitFor(minecraft -> {
			ClientWheels.Wheels wheels = ClientWheels.of(id);
			return wheels != null && !wheels.specs.isEmpty() && wheels.specs.stream().allMatch(spec -> Math.abs(spec.height() - height) < 1.0e-9);
		}, 200);
	}

	/** Attend que le véhicule soit immobile sur ses ressorts (moins de 1 mm/s pendant 10 ticks, 300 ticks au plus), puis 10 ticks. */
	private static void settle(ClientGameTestContext context, TestServerContext server, int id) {
		int still = 0;
		for (int tick = 0; tick < 300 && still < 10; tick++) {
			context.waitTick();
			double speed = server.computeOnServer(minecraftServer -> {
				ShipEntity ship = ship(minecraftServer, id);
				return ship.getVelocity().length() + ship.getAngularVelocity().length();
			});
			still = speed < 1.0e-3 ? still + 1 : 0;
		}
		context.waitTicks(10);
	}

	private static ShipEntity ship(MinecraftServer server, int id) {
		if (!(server.overworld().getEntity(id) instanceof ShipEntity ship)) {
			throw new AssertionError("véhicule " + id + " introuvable côté serveur");
		}
		return ship;
	}

	private static String pos(BlockPos pos) {
		return pos.getX() + " " + pos.getY() + " " + pos.getZ();
	}

	private static void log(String format, Object... args) {
		SpaceCraft.LOGGER.info(TAG + String.format(Locale.ROOT, format, args));
	}

	private void expect(boolean condition, String format, Object... args) {
		if (!condition) {
			String message = String.format(Locale.ROOT, format, args);
			SpaceCraft.LOGGER.error(TAG + "ÉCHEC : " + message);
			failures.add(message);
		}
	}
}
