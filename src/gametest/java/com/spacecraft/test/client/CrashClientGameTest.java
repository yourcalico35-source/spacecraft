package com.spacecraft.test.client;

import com.spacecraft.SpaceCraft;
import com.spacecraft.combat.CrashBlasts;
import com.spacecraft.content.blockentity.life.GasTankBlockEntity;
import com.spacecraft.grid.construction.CrashEffects;
import com.spacecraft.grid.gas.GasType;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import java.util.List;
import java.util.Locale;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * Vérification visuelle des dégâts de collision v2 (COLLISION_DAMAGE.md, captures dans build/run/clientGameTest/screenshots) :
 * un petit vaisseau (3 × 3 × 3 armures légères) puis un grand (6 × 4 × 6) frappent l'herbe à 100 m/s, la vitesse d'une chute
 * depuis l'arrivée d'une descente : captures avant le choc, pendant l'explosion (particules et son vanilla), puis de l'épave.
 * Côté serveur, l'effet est joué et les vaisseaux perdent l'essentiel de leurs blocs ; le terrain est intact.
 */
public class CrashClientGameTest implements FabricClientGameTest {
	/** Sol du monde plat de test : dessus de l'herbe en y = −60. */
	private static final int GROUND = -60;
	/**
	 * Le client affiche les poses avec 2 à 3 ticks de retard (à 100 m/s, 10 à 15 blocs) : la capture de l'explosion attend que
	 * l'épave soit affichée au sol, la gerbe dure 8 ticks.
	 */
	private static final int CLIENT_DELAY_TICKS = 4;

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

			crash(context, world, server, "crash_petit", 0, 3, 3, 3, 27, 20, false, true);
			crash(context, world, server, "crash_grand", 40, 6, 4, 6, 144, 60, true, true);
			// Règle de jeu désactivée (commande du joueur) : même crash, terrain intact.
			server.runCommand("gamerule spacecraft:collision_terrain_damage false");
			crash(context, world, server, "crash_sans_cratere", 80, 3, 3, 3, 27, 20, false, false);
			server.runCommand("gamerule spacecraft:collision_terrain_damage true");
		}
	}

	/**
	 * Assemble un pavé d'armure légère {@code sx × sy × sz} à 30 blocs au-dessus du sol en x = {@code x0}, le lance vers le bas
	 * à 100 m/s et capture le choc, l'épave, puis le cratère seul (épave et objets retirés) ; au moins {@code minLost} blocs
	 * doivent être détruits. {@code tank} : un réservoir d'hydrogène plein au centre de la face du dessous, qui explose au choc.
	 * {@code crater} : un cratère est attendu dans l'herbe et la terre sous l'épave (sinon le terrain doit rester intact).
	 */
	private static void crash(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server, String name, int x0, int sx,
			int sy, int sz, int blocks, int minLost, boolean tank, boolean crater) {
		int y0 = GROUND + 30;
		double cx = x0 + sx / 2.0;
		double cz = sz / 2.0;
		look(server, new Vec3(cx - 12.0, GROUND + 6.0, cz + 12.0), new Vec3(cx, GROUND + 2.0, cz));
		server.runCommand(String.format(Locale.ROOT, "fill %d %d 0 %d %d %d spacecraft:light_armor_block", x0, y0, x0 + sx - 1, y0 + sy - 1, sz - 1));
		BlockPos tankPos = new BlockPos(x0 + sx / 2, y0, sz / 2);
		if (tank) {
			server.runCommand(String.format(Locale.ROOT, "setblock %d %d %d spacecraft:hydrogen_tank", tankPos.getX(), tankPos.getY(), tankPos.getZ()));
		}
		context.waitTicks(2);
		server.runCommand(String.format(Locale.ROOT, "spacecraft ship assemble %d %d 0", x0, y0));
		int ship = server.computeOnServer(s -> ShipManager.get(s.overworld()).nearest(new Vec3(x0 + 0.5, y0 + 0.5, 0.5), 4.0)
			.orElseThrow(() -> new AssertionError("Aucun vaisseau assemblé en " + x0 + ", " + y0)).getId());
		context.waitTicks(3);
		if (tank) {
			BlockPos local = tankPos.subtract(new BlockPos(x0, y0, 0));
			server.runOnServer(s -> {
				ShipEntity shipEntity = ShipManager.get(s.overworld()).byId(ship);
				for (BlockPos pos : BlockPos.betweenClosed(local.offset(-3, -3, -3), local.offset(3, 3, 3))) {
					if (shipEntity.blockEntityHost().get(pos.immutable()) instanceof GasTankBlockEntity gas) {
						gas.setGasAmount(GasType.HYDROGEN, gas.capacity());
					}
				}
			});
		}
		world.getConnection().waitForChunksRender();
		Shots.take(context, name + "_01_avant");
		long effects = server.computeOnServer(s -> CrashEffects.played());
		long blasts = server.computeOnServer(s -> CrashBlasts.detonated());
		server.runCommand("spacecraft ship velocity " + ship + " 0 -100 0");
		boolean exploded = false;
		for (int tick = 0; tick < 40 && !exploded; tick++) {
			context.waitTick();
			exploded = server.computeOnServer(s -> CrashEffects.played()) > effects;
		}
		if (!exploded) {
			throw new AssertionError(name + " : aucun effet d'explosion");
		}
		context.waitTicks(CLIENT_DELAY_TICKS);
		Shots.take(context, name + "_02_explosion");
		context.waitTicks(40);
		int remaining = server.computeOnServer(s -> {
			int count = 0;
			for (ShipEntity piece : ShipManager.get(s.overworld()).intersecting(new AABB(x0 - 4, GROUND - 2, -4, x0 + sx + 4,
				y0 + sy + 2, sz + 4))) {
				count += piece.getStorage().blockCount();
			}
			return count;
		});
		// Herbe et terre creusées sous et autour de l'épave (monde plat : 3 couches au-dessus de la bedrock).
		int dug = server.computeOnServer(s -> {
			int count = 0;
			for (int x = x0 - 10; x < x0 + sx + 10; x++) {
				for (int z = -10; z < sz + 10; z++) {
					for (int y = GROUND - 4; y < GROUND; y++) {
						if (s.overworld().getBlockState(new BlockPos(x, y, z)).isAir()) {
							count++;
						}
					}
				}
			}
			return count;
		});
		long detonated = server.computeOnServer(s -> CrashBlasts.detonated()) - blasts;
		SpaceCraft.LOGGER.info("[CrashClient] {} : {} blocs perdus sur {}, {} explosion(s) de réservoir, {} bloc(s) de terrain creusé(s)", name,
			blocks - remaining, blocks, detonated, dug);
		world.getConnection().waitForChunksRender();
		Shots.take(context, name + "_03_epave");
		// Le cratère seul : épave et objets retirés, vue plongeante.
		server.runOnServer(s -> {
			AABB around = new AABB(x0 - 12, GROUND - 6, -12, x0 + sx + 12, y0 + sy + 4, sz + 12);
			for (ShipEntity piece : List.copyOf(ShipManager.get(s.overworld()).intersecting(around))) {
				piece.discard();
			}
			for (ItemEntity item : s.overworld().getEntitiesOfClass(ItemEntity.class, around)) {
				item.discard();
			}
		});
		look(server, new Vec3(cx - 7.0, GROUND + 9.0, cz + 7.0), new Vec3(cx, GROUND - 2.0, cz));
		context.waitTicks(4);
		world.getConnection().waitForChunksRender();
		Shots.take(context, name + "_04_cratere");
		if (blocks - remaining < minLost) {
			throw new AssertionError(name + " : " + (blocks - remaining) + " blocs perdus seulement");
		}
		if (crater && dug == 0) {
			throw new AssertionError(name + " : aucun cratère");
		}
		if (!crater && dug > 0) {
			throw new AssertionError(name + " : terrain creusé malgré la règle de jeu désactivée (" + dug + " blocs)");
		}
		if (tank && detonated < 1) {
			throw new AssertionError(name + " : le réservoir plein n'a pas explosé");
		}
	}

	/** Place la caméra (spectateur) en {@code eye}, tournée vers {@code target}. */
	private static void look(TestServerContext server, Vec3 eye, Vec3 target) {
		Vec3 d = target.subtract(eye);
		float yaw = (float) (Mth.atan2(-d.x, d.z) * Mth.RAD_TO_DEG);
		float pitch = (float) (-Mth.atan2(d.y, Math.sqrt(d.x * d.x + d.z * d.z)) * Mth.RAD_TO_DEG);
		server.runCommand(String.format(Locale.ROOT, "tp @a %.2f %.2f %.2f %.2f %.2f", eye.x, eye.y - 1.62, eye.z, yaw, pitch));
	}
}
