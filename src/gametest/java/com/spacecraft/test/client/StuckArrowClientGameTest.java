package com.spacecraft.test.client;

import com.spacecraft.SpaceCraft;
import com.spacecraft.client.ship.ClientShipState;
import com.spacecraft.projectile.StuckProjectiles;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.ShipSettings;
import com.spacecraft.ship.attach.ShipAttachable;
import com.spacecraft.ship.attach.ShipAttachment;
import java.util.Locale;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.projectile.arrow.Arrow;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Flèche plantée dans un vaisseau vue par un client (docs/PROJECTILES_DESIGN.md §4, drapeau {@code STUCK} ; captures dans
 * build/run/clientGameTest/screenshots) : un mur d'armure 1 × 3 × 3 assemblé, gravité des vaisseaux coupée ; une flèche tirée du
 * serveur s'y plante ; le vaisseau tourne puis monte en tournant. À chaque contrôle, pour des fractions d'image 0 ; 0,25 ; 0,5 ;
 * 0,75, la position de rendu de la flèche (vraie extraction), ramenée dans le repère du vaisseau par sa pose de rendu, reste à
 * moins de 0,05 bloc de son point local côté serveur : la flèche reste plantée à l'écran.
 */
public class StuckArrowClientGameTest implements FabricClientGameTest {
	/** Mur : x = 2, y de −56 à −54, z de 2 à 4. */
	private static final int FLOOR_Y = -56;
	/** Point de vue : spectateur au sud-ouest, regard vers la face ouest du mur. */
	private static final String VIEW = "tp @a -3.5 -53.5 8.5 -140 20";
	private static final double TOLERANCE = 0.05;

	@Override
	public void runTest(ClientGameTestContext context) {
		if (!ClientTestFilter.enabled(this)) {
			return;
		}
		boolean gravity = ShipSettings.gravityEnabled;
		context.runOnClient(minecraft -> HudVisibility.hide(minecraft, true));
		try (TestSingleplayerContext world = context.worldBuilder().create()) {
			ShipSettings.gravityEnabled = false;
			TestServerContext server = world.getServer();
			world.getConnection().waitForChunksRender();
			server.runCommand("time set noon");
			server.runCommand("weather clear");
			server.runCommand("gamerule advance_time false");
			server.runCommand("gamemode spectator @a");
			server.runCommand("fill 2 " + FLOOR_Y + " 2 2 " + (FLOOR_Y + 2) + " 4 spacecraft:light_armor_block");
			context.waitTicks(3);
			server.runCommand("spacecraft ship assemble 2 " + FLOOR_Y + " 2");
			server.runCommand(VIEW);
			context.waitTicks(5);
			world.getConnection().waitForChunksRender();

			int id = server.computeOnServer(s -> {
				Arrow arrow = new Arrow(s.overworld(), -4.0, FLOOR_Y + 1.5, 3.5, new ItemStack(Items.ARROW), null);
				arrow.shoot(1.0, 0.0, 0.0, 3.0F, 0.0F);
				s.overworld().addFreshEntity(arrow);
				return arrow.getId();
			});
			// Attente sur le fil du test (jamais d'appel au serveur depuis le fil du client).
			for (int tick = 0; tick < 100 && !stuckOnServer(server, id); tick++) {
				context.waitTick();
			}
			if (!stuckOnServer(server, id)) {
				throw new AssertionError("La flèche ne s'est pas plantée dans le mur côté serveur");
			}
			context.waitFor(minecraft -> minecraft.level.getEntity(id) != null && ShipAttachable.of(minecraft.level.getEntity(id)) != null, 100);
			context.waitTicks(5);
			check(context, server, id, "repos");
			Shots.take(context, "stuck_arrow_01_repos");

			server.runCommand("spacecraft ship spin nearest 0 0.5 0");
			context.waitTicks(15);
			check(context, server, id, "rotation");
			Shots.take(context, "stuck_arrow_02_rotation");

			server.runCommand("spacecraft ship velocity nearest 0 2 0");
			context.waitTicks(20);
			check(context, server, id, "montée en rotation");
			Shots.take(context, "stuck_arrow_03_montee");
		} finally {
			ShipSettings.gravityEnabled = gravity;
			context.runOnClient(minecraft -> HudVisibility.hide(minecraft, false));
		}
	}

	private static boolean stuckOnServer(TestServerContext server, int id) {
		return server.computeOnServer(s -> {
			Entity arrow = s.overworld().getEntity(id);
			return arrow != null && StuckProjectiles.isStuck(arrow);
		});
	}

	private static void check(ClientGameTestContext context, TestServerContext server, int id, String phase) {
		Vec3 serverLocal = server.computeOnServer(s -> {
			Entity arrow = s.overworld().getEntity(id);
			ShipAttachment attachment = arrow == null || !StuckProjectiles.isStuck(arrow) ? null : ShipAttachable.of(arrow);
			return attachment == null ? null : attachment.feet;
		});
		if (serverLocal == null) {
			throw new AssertionError("Phase « " + phase + " » : flèche plus plantée côté serveur");
		}
		String error = context.computeOnClient(minecraft -> checkOnClient(minecraft, id, serverLocal));
		if (error != null) {
			throw new AssertionError("Phase « " + phase + " » : " + error);
		}
	}

	private static @Nullable String checkOnClient(Minecraft minecraft, int id, Vec3 serverLocal) {
		ShipEntity ship = ShipManager.get(minecraft.level).ships().iterator().next();
		if (!(ship.getClientExtension() instanceof ClientShipState state)) {
			return "vaisseau sans état client";
		}
		Entity arrow = minecraft.level.getEntity(id);
		if (arrow == null || ShipAttachable.of(arrow) == null) {
			return "flèche absente ou non tenue côté client";
		}
		double worst = 0.0;
		for (float partialTick : new float[] {0.0F, 0.25F, 0.5F, 0.75F}) {
			EntityRenderState render = LevelRenderStates.extract(minecraft, arrow, partialTick);
			Vec3 local = state.renderTransform(partialTick).toLocal(new Vec3(render.x, render.y, render.z));
			double gap = local.distanceTo(serverLocal);
			worst = Math.max(worst, gap);
			if (gap > TOLERANCE) {
				return String.format(Locale.ROOT, "flèche rendue à %.3f bloc de son point local (fraction %.2f) : %s au lieu de %s", gap, partialTick,
					local, serverLocal);
			}
		}
		SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[StuckArrowClientTest] flèche plantée : écart de rendu maximal %.2e bloc", worst));
		return null;
	}
}
