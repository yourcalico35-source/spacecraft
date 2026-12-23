package com.spacecraft.test.client;

import com.spacecraft.SpaceCraft;
import com.spacecraft.client.ship.ClientShipState;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.ShipSettings;
import com.spacecraft.ship.attach.CarriedEntities;
import com.spacecraft.ship.attach.ShipAttachable;
import com.spacecraft.ship.attach.ShipAttachment;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.animal.cow.Cow;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Entités embarquées vues par un client (P8, lot D, étape D6 ; captures dans build/run/clientGameTest/screenshots) : une
 * vache et trois objets posés sur un pont 7 × 7 à muret, gravité des vaisseaux coupée ; le vaisseau tourne à 0,5 rad/s
 * puis monte en tournant. À chaque contrôle, pour des fractions d'image 0 ; 0,25 ; 0,5 ; 0,75, la position de rendu de
 * chaque entité (vraie extraction, mixin K6 compris), ramenée dans le repère du vaisseau par sa pose de rendu, reste à
 * moins de 1e-3 de ses pieds locaux côté serveur : les entités restent collées au pont à l'écran.
 */
public class CarriedEntitiesClientGameTest implements FabricClientGameTest {
	/** Pont : plancher y = −56, x et z de −3 à 3, muret de 1 bloc sur le pourtour. */
	private static final int FLOOR_Y = -56;
	/** Point de vue : spectateur au sud-est, en surplomb, regard vers le centre du pont. */
	private static final String VIEW = "tp @a 4.5 -52.5 5.5 141 33";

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
			server.runCommand("fill -3 " + FLOOR_Y + " -3 3 " + FLOOR_Y + " 3 spacecraft:heavy_armor_block");
			server.runCommand("fill -3 " + (FLOOR_Y + 1) + " -3 3 " + (FLOOR_Y + 1) + " 3 spacecraft:light_armor_block outline");
			server.runCommand("fill -2 " + (FLOOR_Y + 1) + " -2 2 " + (FLOOR_Y + 1) + " 2 air");
			context.waitTicks(3);
			server.runCommand("spacecraft ship assemble 0 " + FLOOR_Y + " 0");
			server.runCommand(VIEW);
			context.waitTicks(5);
			world.getConnection().waitForChunksRender();

			int[] ids = server.computeOnServer(s -> spawnAboard(s.overworld()));
			context.waitFor(minecraft -> allAttachedOnClient(minecraft, ids), 200);
			context.waitTicks(10);
			Shots.take(context, "carried_01_pont");

			server.runCommand("spacecraft ship spin nearest 0 0.5 0");
			context.waitTicks(10);
			check(context, server, ids, "rotation");
			Shots.take(context, "carried_02_rotation");
			context.waitTicks(17);
			check(context, server, ids, "rotation");
			Shots.take(context, "carried_03_rotation");

			// Montée lente en tournant : le pont et ce qu'il porte quittent le sol ensemble.
			server.runCommand("spacecraft ship velocity nearest 0 2 0");
			context.waitTicks(25);
			check(context, server, ids, "montée en rotation");
			Shots.take(context, "carried_04_montee");
			boolean allCarried = server.computeOnServer(s -> {
				for (int id : ids) {
					Entity entity = s.overworld().getEntity(id);
					if (entity == null || !CarriedEntities.isCarried(entity)) {
						return false;
					}
				}
				return true;
			});
			if (!allCarried) {
				throw new AssertionError("Une entité n'est plus embarquée côté serveur");
			}
		} finally {
			ShipSettings.gravityEnabled = gravity;
			context.runOnClient(minecraft -> HudVisibility.hide(minecraft, false));
		}
	}

	/** Vache (sans buts : elle se tient) et trois objets posés sur le pont ; identifiants d'entité. */
	private static int[] spawnAboard(ServerLevel level) {
		List<Entity> entities = new ArrayList<>();
		Cow cow = EntityTypes.COW.create(level, EntitySpawnReason.COMMAND);
		if (cow == null) {
			throw new AssertionError("vache non créée");
		}
		cow.snapTo(0.5, FLOOR_Y + 1.2, -0.5, 30.0F, 0.0F);
		cow.setPersistenceRequired();
		cow.removeFreeWill();
		entities.add(cow);
		ItemStack[] stacks = {new ItemStack(Items.DIAMOND), new ItemStack(Items.IRON_INGOT, 16), new ItemStack(Items.APPLE, 3)};
		double[][] spots = {{-1.5, 1.5}, {1.5, 1.5}, {-1.5, -1.5}};
		for (int i = 0; i < stacks.length; i++) {
			ItemEntity item = new ItemEntity(level, spots[i][0] + 0.5, FLOOR_Y + 1.3, spots[i][1] + 0.5, stacks[i]);
			item.setDeltaMovement(Vec3.ZERO);
			item.setNeverPickUp();
			entities.add(item);
		}
		int[] ids = new int[entities.size()];
		for (int i = 0; i < entities.size(); i++) {
			level.addFreshEntity(entities.get(i));
			ids[i] = entities.get(i).getId();
		}
		return ids;
	}

	private static boolean allAttachedOnClient(Minecraft minecraft, int[] ids) {
		for (int id : ids) {
			Entity entity = minecraft.level.getEntity(id);
			if (entity == null || ShipAttachable.of(entity) == null) {
				return false;
			}
		}
		return true;
	}

	/**
	 * Pour chaque entité : pieds locaux client ≈ serveur (1e-3, payload en flottants), et position de rendu ramenée dans le
	 * repère du vaisseau par la pose de rendu = pieds locaux à 1e-3 près, pour quatre fractions d'image.
	 */
	private static void check(ClientGameTestContext context, TestServerContext server, int[] ids, String phase) {
		List<Vec3> serverFeet = server.computeOnServer(s -> {
			List<Vec3> feet = new ArrayList<>();
			for (int id : ids) {
				Entity entity = s.overworld().getEntity(id);
				ShipAttachment attachment = entity == null ? null : ShipAttachable.of(entity);
				feet.add(attachment == null || !CarriedEntities.isCarried(entity) ? null : attachment.feet);
			}
			return feet;
		});
		String error = context.computeOnClient(minecraft -> checkOnClient(minecraft, ids, serverFeet));
		if (error != null) {
			throw new AssertionError("Phase « " + phase + " » : " + error);
		}
	}

	private static @Nullable String checkOnClient(Minecraft minecraft, int[] ids, List<Vec3> serverFeet) {
		ShipEntity ship = ShipManager.get(minecraft.level).ships().iterator().next();
		if (!(ship.getClientExtension() instanceof ClientShipState state)) {
			return "vaisseau sans état client";
		}
		double worst = 0.0;
		for (int i = 0; i < ids.length; i++) {
			Entity entity = minecraft.level.getEntity(ids[i]);
			ShipAttachment attachment = entity == null ? null : ShipAttachable.of(entity);
			if (attachment == null || serverFeet.get(i) == null) {
				return "entité " + ids[i] + " non embarquée (client " + attachment + ", serveur " + serverFeet.get(i) + ")";
			}
			if (attachment.feet.distanceTo(serverFeet.get(i)) > 1.0e-3) {
				return String.format(Locale.ROOT, "%s : pieds locaux client %s, serveur %s", entity, attachment.feet, serverFeet.get(i));
			}
			for (float partialTick : new float[] {0.0F, 0.25F, 0.5F, 0.75F}) {
				// Extraction du niveau (fenêtre de K6 ouverte) : entre deux images, sans elle, l'état serait celui d'une poupée.
				EntityRenderState render = LevelRenderStates.extract(minecraft, entity, partialTick);
				Vec3 local = state.renderTransform(partialTick).toLocal(new Vec3(render.x, render.y, render.z));
				double gap = local.distanceTo(serverFeet.get(i));
				worst = Math.max(worst, gap);
				if (gap > 1.0e-3) {
					return String.format(Locale.ROOT, "%s rendu à %.2e bloc de ses pieds locaux (fraction %.2f) : %s au lieu de %s", entity, gap,
						partialTick, local, serverFeet.get(i));
				}
			}
		}
		SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[CarriedClientTest] %d entités collées au pont : écart de rendu maximal %.2e bloc",
			ids.length, worst));
		return null;
	}
}
