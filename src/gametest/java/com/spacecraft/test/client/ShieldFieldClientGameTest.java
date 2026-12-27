package com.spacecraft.test.client;

import com.spacecraft.SpaceCraft;
import com.spacecraft.client.forcefield.ForceFieldProbe;
import com.spacecraft.client.hud.ModHud;
import com.spacecraft.client.shield.ShieldProbe;
import com.spacecraft.combat.Shooter;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.SESound;
import com.spacecraft.shield.ShieldGeneratorBlockEntity;
import com.spacecraft.shield.ShieldGuard;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.ShipSettings;
import com.spacecraft.ship.storage.ShipBlockStorage;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.sounds.SoundEventListener;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.level.block.Block;
import org.joml.Quaterniond;
import org.joml.Vector3d;

/**
 * Bouclier et champ de force côté client (docs/SHIELD_FIELD_DESIGN.md), avec captures ({@code champ_*}, {@code bouclier_*}) : voile dans le
 * monde, éteint, traversé par une créature et par le joueur sans être retenu ; bouclier touché, fissuré, rompu ; écran du générateur ;
 * intégrité au poste ; sons entendus par le joueur. Relève aussi le temps de rendu et de suivi de chacun.
 */
public class ShieldFieldClientGameTest implements FabricClientGameTest {
	private static final int FLOOR_Y = -60;
	/** Passage 7 × 5 dans un mur, plan z = 10. */
	private static final int WALL_X = 0, WALL_Z = 10;
	private static final BlockPos BATTERY = new BlockPos(3, 1, 4), GENERATOR = new BlockPos(4, 1, 4), SEAT = new BlockPos(4, 1, 7);

	@Override
	public void runTest(ClientGameTestContext context) {
		if (!ClientTestFilter.enabled(this)) {
			return;
		}
		boolean gravity = ShipSettings.gravityEnabled;
		Map<String, Integer> heard = new TreeMap<>();
		SoundEventListener listener = (sound, events, range) -> heard.merge(sound.getIdentifier().toString(), 1, Integer::sum);
		double[] volume = new double[1];
		ShipSettings.gravityEnabled = false;
		try (TestSingleplayerContext world = context.worldBuilder().create()) {
			TestServerContext server = world.getServer();
			world.getConnection().waitForChunksRender();
			server.runCommand("time set 13500");
			server.runCommand("weather clear");
			server.runCommand("gamerule advance_time false");
			server.runCommand("gamerule spawn_mobs false");
			server.runCommand("gamemode survival @a");
			server.runCommand("effect give @a minecraft:resistance infinite 4 true");
			context.runOnClient(minecraft -> {
				ModHud.setHidden(true);
				var master = minecraft.options.getSoundSourceOptionInstance(SoundSource.MASTER);
				volume[0] = master.get();
				master.set(0.02);
				minecraft.getSoundManager().addListener(listener);
			});
			context.runOnClient(minecraft -> log("sans champ ni bouclier", ForceFieldProbe.tickNanos(minecraft)));
			field(context, world, server);
			shield(context, world, server);
			context.runOnClient(minecraft -> SpaceCraft.LOGGER.info("[ShieldClient] sons entendus : {}", heard));
			// Levé et plein ne s'entendent pas ici : l'essai règle la réserve lui-même. Allumé : vérifié par ses paquets (ForceFieldGameTests).
			for (SESound sound : new SESound[] {SESound.FORCE_FIELD_TOUCH, SESound.FORCE_FIELD_PASS, SESound.FORCE_FIELD_SHIP, SESound.FORCE_FIELD_OFF,
				SESound.SHIELD_HUM, SESound.SHIELD_HIT, SESound.SHIELD_BREAK, SESound.SHIELD_DOWN}) {
				if (!heard.containsKey(sound.event().location().toString())) {
					throw new AssertionError("Son jamais entendu : " + sound + ", parmi " + heard);
				}
			}
		} finally {
			context.runOnClient(minecraft -> {
				minecraft.getSoundManager().removeListener(listener);
				if (volume[0] > 0.0) {
					minecraft.options.getSoundSourceOptionInstance(SoundSource.MASTER).set(volume[0]);
				}
				HudVisibility.hide(minecraft, false);
				ModHud.setHidden(false);
			});
			ShipSettings.gravityEnabled = gravity;
		}
	}

	private static void log(String what, double nanos) {
		SpaceCraft.LOGGER.info("[ShieldClient] {} : {} µs", what, String.format(Locale.ROOT, "%.2f", nanos / 1_000.0));
	}

	private static ServerPlayer player(MinecraftServer server) {
		return server.getPlayerList().getPlayers().getFirst();
	}

	// ---------------------------------------------------------------- champ de force

	private static void field(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		server.runCommand("fill " + (WALL_X - 2) + " " + FLOOR_Y + " " + WALL_Z + " " + (WALL_X + 10) + " " + (FLOOR_Y + 8) + " " + WALL_Z + " spacecraft:light_armor_block");
		server.runCommand("fill " + WALL_X + " " + FLOOR_Y + " " + WALL_Z + " " + (WALL_X + 8) + " " + (FLOOR_Y + 6) + " " + WALL_Z + " spacecraft:force_field_frame");
		server.runCommand("fill " + (WALL_X + 1) + " " + (FLOOR_Y + 1) + " " + WALL_Z + " " + (WALL_X + 7) + " " + (FLOOR_Y + 5) + " " + WALL_Z + " minecraft:air");
		server.runCommand("setblock " + (WALL_X - 1) + " " + FLOOR_Y + " " + (WALL_Z + 1) + " spacecraft:battery");
		server.runOnServer(s -> ((BatteryBlockEntity) s.overworld().getBlockEntity(new BlockPos(WALL_X - 1, FLOOR_Y, WALL_Z + 1)))
			.setStored(BlockDefinitions.BATTERY.capacityMWh()));
		server.runCommand("fill " + (WALL_X + 1) + " " + FLOOR_Y + " " + (WALL_Z - 6) + " " + (WALL_X + 7) + " " + FLOOR_Y + " " + (WALL_Z + 6) + " minecraft:smooth_stone replace minecraft:air");
		view(context, world, server, 4.5, FLOOR_Y + 1.0, WALL_Z - 7.5, 0, -8);
		context.waitTicks(60);
		context.waitFor(minecraft -> minecraft.level.getBlockState(new BlockPos(WALL_X + 4, FLOOR_Y + 3, WALL_Z)).is(ModBlocks.FORCE_FIELD), 100);
		Shots.take(context, "champ_01_face");
		context.runOnClient(minecraft -> log("un champ en vue, suivi par tick", ForceFieldProbe.tickNanos(minecraft)));
		view(context, world, server, -3.5, FLOOR_Y + 3.0, WALL_Z - 5.5, -42, 5);
		Shots.take(context, "champ_02_biais");

		// Une créature debout dans le voile : sa silhouette et ses ondes.
		view(context, world, server, 4.5, FLOOR_Y + 1.0, WALL_Z - 5.5, 0, 5);
		server.runCommand("summon minecraft:zombie 4.5 " + (FLOOR_Y + 1) + " " + (WALL_Z + 0.5) + " {NoAI:1b,PersistenceRequired:1b}");
		context.waitTicks(8);
		Shots.take(context, "champ_03_creature_dans_le_voile");
		context.runOnClient(minecraft -> log("un champ traversé, suivi par tick", ForceFieldProbe.tickNanos(minecraft)));
		server.runCommand("kill @e[type=minecraft:zombie]");

		crossingShip(context, world, server);

		// Le joueur marche à travers, aller seulement : jamais retenu, ni replacé par le serveur.
		server.runCommand("tp @a 4.5 " + (FLOOR_Y + 1) + " " + (WALL_Z - 1.5) + " 0 0");
		context.waitTicks(10);
		double[] last = {Double.NEGATIVE_INFINITY};
		context.getInput().holdKey(options -> options.keyUp);
		for (int i = 0; i < 16; i++) {
			context.waitTick();
			double z = context.computeOnClient(minecraft -> minecraft.player.getZ());
			if (z < last[0] - 1.0e-3) {
				throw new AssertionError("Joueur ramené en arrière dans le voile : " + last[0] + " puis " + z);
			}
			last[0] = z;
		}
		context.getInput().releaseKey(options -> options.keyUp);
		if (last[0] < WALL_Z + 1.0) {
			throw new AssertionError("Le joueur n'a pas traversé le voile : z = " + last[0]);
		}
		context.waitTicks(5);
		double server2 = server.computeOnServer(s -> player(s).getZ()), client = context.computeOnClient(minecraft -> minecraft.player.getZ());
		if (Math.abs(server2 - client) > 0.1) {
			throw new AssertionError("Client et serveur d'accord sur la place du joueur : " + client + " et " + server2);
		}

		server.runOnServer(s -> ((com.spacecraft.forcefield.ForceFieldFrameBlockEntity) s.overworld().getBlockEntity(new BlockPos(WALL_X + 4, FLOOR_Y + 6, WALL_Z)))
			.setEnabled(false));
		view(context, world, server, 4.5, FLOOR_Y + 1.0, WALL_Z - 7.5, 0, -8);
		context.waitTicks(30);
		context.waitFor(minecraft -> minecraft.level.getBlockState(new BlockPos(WALL_X + 4, FLOOR_Y + 3, WALL_Z)).isAir(), 60);
		Shots.take(context, "champ_04_eteint");
		// Paliers et bouts libres.
		server.runCommand("fill -4 " + FLOOR_Y + " 6 12 " + (FLOOR_Y + 9) + " 14 minecraft:air");
		String[] stages = {"complete", "damaged", "partial", "frame"};
		for (int i = 0; i < stages.length; i++) {
			server.runCommand("setblock " + (i * 2) + " " + (FLOOR_Y + 1) + " 8 spacecraft:force_field_frame[build_stage=" + stages[i] + "]");
			server.runCommand("setblock " + (i * 2) + " " + (FLOOR_Y + 3) + " 8 spacecraft:shield_generator[build_stage=" + stages[i] + "]");
		}
		view(context, world, server, 3.5, FLOOR_Y + 1.0, 2.5, 0, 0);
		Shots.take(context, "champ_05_paliers");
		server.runCommand("fill -4 " + FLOOR_Y + " 6 12 " + (FLOOR_Y + 9) + " 14 minecraft:air");
	}

	/** Un petit vaisseau, puis un autre fait de longues poutres (creux et très étendu), en travers du voile : silhouette et durée du relevé. */
	private static void crossingShip(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		for (int beams = 0; beams < 2; beams++) {
			boolean wide = beams == 1;
			server.runOnServer(s -> {
				ShipBlockStorage storage = new ShipBlockStorage();
				for (int z = 0; z < 8; z++) {
					for (int x = 0; x < 3; x++) {
						storage.setBlockState(new BlockPos(x, 0, z), block(x == 1 ? ModBlocks.HEAVY_ARMOR_BLOCK : ModBlocks.LIGHT_ARMOR_BLOCK));
					}
				}
				storage.setBlockState(new BlockPos(1, 1, 3), block(ModBlocks.PILOT_SEAT));
				for (int i = 1; wide && i < 150; i++) {
					storage.setBlockState(new BlockPos(1, 0, 7 + i), block(ModBlocks.LIGHT_ARMOR_BLOCK));
					storage.setBlockState(new BlockPos(1, i, 9), block(ModBlocks.LIGHT_ARMOR_BLOCK));
					storage.setBlockState(new BlockPos(1 + i, 0, 9), block(ModBlocks.LIGHT_ARMOR_BLOCK));
				}
				ShipEntity ship = ShipEntity.create(s.overworld(), storage, new BlockPos(WALL_X + 3, FLOOR_Y + 2, WALL_Z - 4));
				s.overworld().addFreshEntity(ship);
				ship.setVelocity(new Vector3d(0.0, 0.0, 0.1));
			});
			view(context, world, server, 7.5, FLOOR_Y + 1.0, WALL_Z - 6.5, 25, -4);
			context.waitTicks(10);
			Shots.take(context, wide ? "champ_07_vaisseau_etendu" : "champ_06_vaisseau");
			String what = wide ? "silhouette d'un vaisseau étendu (150 m, creux), par relevé" : "silhouette d'un petit vaisseau, par relevé";
			long[] worst = {0L};
			for (int i = 0; i < 10; i++) {
				context.waitTick();
				worst[0] = Math.max(worst[0], context.computeOnClient(minecraft -> ForceFieldProbe.outlineNanos()));
			}
			log(what + ", au pire", worst[0]);
			server.runCommand("spacecraft ship delete nearest");
			context.waitTicks(10);
		}
	}

	private static void view(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server, double x, double y, double z, double yaw, double pitch) {
		server.runCommand(String.format(Locale.ROOT, "tp @a %.2f %.2f %.2f %.1f %.1f", x, y, z, yaw, pitch));
		context.runOnClient(minecraft -> minecraft.player.getAbilities().flying = false);
		context.waitTicks(6);
		world.getConnection().waitForChunksRender();
	}

	// ---------------------------------------------------------------- bouclier

	private static void shield(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		server.runCommand("time set noon");
		server.runOnServer(s -> {
			ShipBlockStorage storage = new ShipBlockStorage();
			for (int x = 0; x < 9; x++) {
				for (int z = 0; z < 12; z++) {
					boolean wing = z > 2 && z < 8, body = x > 2 && x < 6;
					if (wing || body) {
						storage.setBlockState(new BlockPos(x, 0, z), block(ModBlocks.LIGHT_ARMOR_BLOCK));
					}
					if (body && z < 4) {
						storage.setBlockState(new BlockPos(x, 1, z), block(ModBlocks.HEAVY_ARMOR_BLOCK));
					}
				}
			}
			storage.setBlockState(BATTERY, block(ModBlocks.BATTERY));
			storage.setBlockState(GENERATOR, block(ModBlocks.SHIELD_GENERATOR));
			storage.setBlockState(SEAT, block(ModBlocks.PILOT_SEAT));
			ShipEntity ship = ShipEntity.create(s.overworld(), storage, new BlockPos(0, FLOOR_Y + 4, 12));
			s.overworld().addFreshEntity(ship);
			ship.setPose(new Vector3d(ship.getTransform().position()), new Quaterniond().rotationY(Math.toRadians(25.0)));
		});
		context.waitTicks(5);
		server.runOnServer(s -> {
			ShipEntity ship = ship(s);
			((BatteryBlockEntity) ship.blockEntityHost().get(BATTERY)).setStored(BlockDefinitions.BATTERY.capacityMWh());
			generator(s).setEnabled(true);
		});
		context.waitTicks(10);
		server.runOnServer(s -> generator(s).setCharge(0.8));
		server.runCommand("tp @a 4.5 " + (FLOOR_Y + 5) + " 14.5 0 20");
		context.waitTicks(5);
		server.runOnServer(s -> ((com.spacecraft.content.block.SEBlock) ModBlocks.SHIELD_GENERATOR).useInGrid(ship(s).gridContext(), ship(s).getBlockState(GENERATOR), GENERATOR,
			player(s), new net.minecraft.world.phys.BlockHitResult(net.minecraft.world.phys.Vec3.atCenterOf(GENERATOR), net.minecraft.core.Direction.UP, GENERATOR, false)));
		context.waitTicks(30);
		if (!context.computeOnClient(minecraft -> minecraft.gui.screen() instanceof com.spacecraft.client.shield.ShieldScreen)) {
			throw new AssertionError("Écran du générateur non ouvert");
		}
		humming(context, 1);
		Shots.takeFromFrame(context, "bouclier_01_ecran");
		context.runOnClient(minecraft -> minecraft.player.closeContainer());
		context.runOnClient(minecraft -> ModHud.setHidden(false));
		server.runOnServer(s -> SpaceCraft.LOGGER.info("[ShieldClient] assis au poste : {}", ship(s).trySeat(player(s), SEAT)));
		context.waitTicks(30);
		Shots.takeFromFrame(context, "bouclier_02_poste");
		context.runOnClient(minecraft -> ModHud.setHidden(true));
		server.runOnServer(s -> {
			player(s).stopRiding();
			generator(s).setCharge(1.0);
		});
		view(context, world, server, 5.5, FLOOR_Y + 1.0, 3.5, 0, -20);
		context.waitTicks(30);
		Shots.take(context, "bouclier_03_repos");
		context.runOnClient(minecraft -> log("bouclier au repos, suivi par image", ShieldProbe.frameNanos()));
		hit(context, server, 30.0F);
		Shots.take(context, "bouclier_04_touche");
		context.runOnClient(minecraft -> log("bouclier touché, dessin par image", ShieldProbe.frameNanos()));
		server.runOnServer(s -> generator(s).setCharge(0.45));
		context.waitTicks(40);
		hit(context, server, 60.0F);
		Shots.take(context, "bouclier_05_fissure");
		context.waitTicks(20);
		int[] before = {server.computeOnServer(s -> ship(s).getStorage().blockCount())};
		server.runOnServer(s -> ShieldGuard.shot(ship(s), new BlockPos(4, 1, 0), 4_000.0F, Shooter.anonymous()));
		context.waitTicks(5);
		Shots.take(context, "bouclier_06_rompu");
		if (server.computeOnServer(s -> ship(s).getStorage().blockCount()) != before[0]) {
			throw new AssertionError("Le calcul du bouclier ne doit pas toucher la coque");
		}

		server.runCommand("spacecraft ship delete nearest");
		context.waitTicks(130);
		context.runOnClient(minecraft -> {
			if (ShieldProbe.known() != 0) {
				throw new AssertionError("Bouclier d'un vaisseau disparu gardé en mémoire");
			}
		});
		humming(context, 0);
	}

	private static void humming(ClientGameTestContext context, int expected) {
		int heard = context.computeOnClient(minecraft -> ShieldProbe.humming());
		if (heard != expected) {
			throw new AssertionError("Générateurs qui ronronnent : " + heard + ", attendu " + expected);
		}
	}

	private static net.minecraft.world.level.block.state.BlockState block(Block block) {
		return block.defaultBlockState();
	}

	private static void hit(ClientGameTestContext context, TestServerContext server, float points) {
		server.runOnServer(s -> {
			for (BlockPos pos : new BlockPos[] {new BlockPos(4, 1, 0), new BlockPos(7, 0, 3)}) {
				if (ShieldGuard.shot(ship(s), pos, points, Shooter.anonymous()) != 0.0F) {
					SpaceCraft.LOGGER.info("[ShieldClient] une part du coup passe");
				}
			}
		});
		context.waitTicks(4);
	}

	private static ShipEntity ship(MinecraftServer server) {
		return ShipManager.get(server.overworld()).ships().iterator().next();
	}

	private static ShieldGeneratorBlockEntity generator(MinecraftServer server) {
		return (ShieldGeneratorBlockEntity) ship(server).blockEntityHost().get(GENERATOR);
	}
}
