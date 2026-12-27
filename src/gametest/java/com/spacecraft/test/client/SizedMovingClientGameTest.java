package com.spacecraft.test.client;

import static com.spacecraft.test.client.MultiCellClientGameTest.look;

import com.spacecraft.SpaceCraft;
import com.spacecraft.client.combat.ClientTurrets;
import com.spacecraft.combat.TurretAim;
import com.spacecraft.combat.TurretBlockEntity;
import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.block.multicell.AutoOrientation;
import com.spacecraft.content.block.multicell.FootprintEntityBlock;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.content.blockentity.CargoContainerBlockEntity;
import com.spacecraft.content.blockentity.mech.JointBaseBlockEntity;
import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.core.definition.BlockSuccessors;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.network.payload.TurretStatePayload;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.ModItems;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipSettings;
import com.spacecraft.ship.dock.DockLink;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.test.Footprints;
import java.util.List;
import java.util.Locale;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3d;

/**
 * Blocs agrandis en service, l'ancien à côté du nouveau (BLOCS_GRANDE_TAILLE_DESIGN ; captures {@code mobile_*} dans
 * build/run/clientGameTest/screenshots) : pistons au sol, au mur et à bord, rentrés, en course puis sortis de trois blocs, le tube
 * continu entre la face de la base et la tête dans les poses de rendu ; trains d'atterrissage verrouillés sur un pont. La galerie des
 * blocs posés est dans {@link SizedBlockClientGameTest}. Tourelles : têtes à −10°, 45° et 90° au sol, contre un mur et sous un plafond, en
 * butée basse vers l'avant (au-dessus du pupitre), un coin, le côté et l'arrière, puis un tir réel, la tête dessinée pointée sur la cible.
 */
public class SizedMovingClientGameTest implements FabricClientGameTest {
	private static final int GROUND = -60;
	/** Anciens pistons à l'ouest, nouveaux à l'est ; la case donnée est celle dont sort la tige. */
	private static final BlockPos OLD_PISTON = new BlockPos(-2, GROUND + 1, 0);
	private static final BlockPos NEW_PISTON = new BlockPos(2, GROUND + 2, 0);
	private static final BlockPos OLD_WALL_PISTON = new BlockPos(-2, GROUND + 3, 19);
	private static final BlockPos NEW_WALL_PISTON = new BlockPos(2, GROUND + 3, 18);
	private static final BlockPos SHIP_ORIGIN = new BlockPos(20, GROUND + 6, 0);
	private static final BlockPos SHIP_PISTON = new BlockPos(1, 2, 1);
	private static final BlockPos DECK_ORIGIN = new BlockPos(20, GROUND + 6, 20);
	private static final double STROKE = 3.0;
	/** Scènes des tourelles, au sol, contre un mur et sous un plafond : case de l'axe de la nouvelle, du côté de sa monture. */
	private static final BlockPos FLOOR_TURRET = new BlockPos(-30, GROUND + 1, 0);
	private static final BlockPos WALL_TURRET = new BlockPos(-30, GROUND + 4, 24);
	private static final BlockPos CEILING_TURRET = new BlockPos(-30, GROUND + 7, 48);
	private static final double AIM_YAW = 0.6;

	@Override
	public void runTest(ClientGameTestContext context) {
		if (!ClientTestFilter.enabled(this)) {
			return;
		}
		boolean gravity = ShipSettings.gravityEnabled;
		Shots.steadyBlockLight = true;
		context.runOnClient(minecraft -> HudVisibility.hide(minecraft, true));
		try (TestSingleplayerContext world = context.worldBuilder().create()) {
			TestServerContext server = world.getServer();
			server.runCommand("time set noon");
			server.runCommand("weather clear");
			server.runCommand("gamerule advance_time false");
			server.runCommand("gamemode spectator @a");
			server.runOnServer(s -> ShipSettings.gravityEnabled = false);
			context.waitTicks(20);
			Scene scene = new Scene(context, world, server);
			scene.pistonsOnTheGround();
			scene.pistonsOnAWall();
			scene.pistonAboard();
			scene.gearsOnADeck();
			scene.turrets(ModBlocks.GATLING_TURRET_3X3X3, "gatling");
			scene.turrets(ModBlocks.MISSILE_TURRET_3X3X3, "missiles");
		} finally {
			ShipSettings.gravityEnabled = gravity;
			Shots.steadyBlockLight = false;
			context.runOnClient(minecraft -> HudVisibility.hide(minecraft, false));
		}
	}

	private record Scene(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		private void shot(Vec3 eye, Vec3 target, String name) {
			look(server, eye, target);
			context.waitTicks(8);
			world.getConnection().waitForChunksRender();
			Shots.take(context, "mobile_" + name);
		}

		/** Pistons tournés vers le haut : rentrés, en course, sortis, puis rentrés de nouveau. */
		void pistonsOnTheGround() {
			server.runCommand("fill -5 " + GROUND + " -2 5 " + GROUND + " 2 spacecraft:heavy_armor_block");
			server.runOnServer(s -> {
				worldPiston(s.overworld(), OLD_PISTON, false, Direction.UP);
				worldPiston(s.overworld(), NEW_PISTON, true, Direction.UP);
			});
			int[] heads = heads(OLD_PISTON, NEW_PISTON);
			Vec3 eye = new Vec3(3.4, GROUND + 4.6, -6.6);
			Vec3 target = new Vec3(0.5, GROUND + 2.8, 0.5);
			shot(eye, target, "piston_01_rentre");
			extend(OLD_PISTON, NEW_PISTON);
			context.waitTicks(20);
			shot(eye, target, "piston_02_en_course");
			awaitExtended(OLD_PISTON, NEW_PISTON);
			shot(eye, target, "piston_03_sorti");
			shot(new Vec3(-3.6, GROUND + 3.4, 6.0), target, "piston_04_sorti_dos");
			checkTube(heads[0], face(OLD_PISTON, Direction.UP), "ancien piston au sol");
			checkTube(heads[1], face(NEW_PISTON, Direction.UP), "nouveau piston au sol");
			server.runOnServer(s -> {
				for (BlockPos pos : List.of(OLD_PISTON, NEW_PISTON)) {
					ShipJointClientGameTest.base(s, pos).setVelocity(-2.0);
				}
			});
			ShipJointClientGameTest.waitServer(context, server, s -> ShipJointClientGameTest.base(s, OLD_PISTON).value() < 1.0e-9
				&& ShipJointClientGameTest.base(s, NEW_PISTON).value() < 1.0e-9, 160, "pistons pas rentrés");
			context.waitTicks(6);
			shot(eye, target, "piston_05_rentre_apres");
		}

		/** Pistons tournés vers le nord, dos à un mur, sortis. */
		void pistonsOnAWall() {
			server.runCommand("fill -5 " + GROUND + " 20 5 " + (GROUND + 6) + " 20 spacecraft:heavy_armor_block");
			server.runOnServer(s -> {
				worldPiston(s.overworld(), OLD_WALL_PISTON, false, Direction.NORTH);
				worldPiston(s.overworld(), NEW_WALL_PISTON, true, Direction.NORTH);
			});
			int[] heads = heads(OLD_WALL_PISTON, NEW_WALL_PISTON);
			extend(OLD_WALL_PISTON, NEW_WALL_PISTON);
			awaitExtended(OLD_WALL_PISTON, NEW_WALL_PISTON);
			shot(new Vec3(7.2, GROUND + 5.4, 11.6), new Vec3(0.8, GROUND + 3.2, 17.4), "piston_06_mur_sorti");
			checkTube(heads[0], face(OLD_WALL_PISTON, Direction.NORTH), "ancien piston au mur");
			checkTube(heads[1], face(NEW_WALL_PISTON, Direction.NORTH), "nouveau piston au mur");
		}

		/** Piston agrandi à bord d'un vaisseau, sorti. */
		void pistonAboard() {
			int ship = server.computeOnServer(s -> spawnPistonShip(s.overworld()));
			ShipJointClientGameTest.waitServer(context, server, s -> {
				DockLink link = ShipJointClientGameTest.ship(s, ship).dock().linkAt(DockLink.Kind.JOINT, SHIP_PISTON);
				return link != null && link.other().shipOrNull() != null;
			}, 80, "tête du piston de bord jamais créée");
			int head = server.computeOnServer(s -> s.overworld().getEntity(ShipJointClientGameTest.ship(s, ship).dock()
				.linkAt(DockLink.Kind.JOINT, SHIP_PISTON).other().shipOrNull()).getId());
			finish(head);
			server.runOnServer(s -> {
				JointBaseBlockEntity base = (JointBaseBlockEntity) ShipJointClientGameTest.ship(s, ship).blockEntityHost().get(SHIP_PISTON);
				base.setLimits(0.0, STROKE);
				base.setVelocity(2.0);
			});
			ShipJointClientGameTest.waitServer(context, server, s -> Math.abs(((JointBaseBlockEntity) ShipJointClientGameTest.ship(s, ship)
				.blockEntityHost().get(SHIP_PISTON)).value() - STROKE) < 1.0e-9, 160, "piston de bord pas sorti");
			context.waitTicks(6);
			Vec3 center = Vec3.atLowerCornerOf(SHIP_ORIGIN).add(1.5, 2.8, 1.5);
			shot(center.add(5.0, 1.6, -5.4), center, "piston_07_a_bord_sorti");
		}

		/** Deux petits vaisseaux posés sur le même pont, l'un sur un ancien train, l'autre sur un nouveau : un seul lien chacun. */
		void gearsOnADeck() {
			int[] ships = server.computeOnServer(s -> spawnGears(s.overworld()));
			ShipJointClientGameTest.waitServer(context, server, s -> ShipJointClientGameTest.ship(s, ships[0]).dock().links().size() == 1
				&& ShipJointClientGameTest.ship(s, ships[1]).dock().links().size() == 1, 80, "trains pas verrouillés");
			Vec3 center = Vec3.atLowerCornerOf(DECK_ORIGIN).add(5.5, 2.0, 3.5);
			shot(center.add(3.4, 1.7, -6.4), center, "train_01_verrouille");
			shot(center.add(-4.0, 0.6, 6.0), center, "train_02_verrouille_dos");
			shot(center.add(6.6, -0.3, -1.6), center.add(1.6, -0.2, 0.0), "train_03_patins");
			ShipJointClientGameTest.waitServer(context, server, s -> ShipJointClientGameTest.ship(s, ships[1]).dock().links().size() == 1, 1,
				"le nouveau train a perdu son lien, ou en a pris un second");
		}

		/** Tourelle agrandie et l'ancienne à l'ouest, mêmes angles : au sol, au mur, au plafond ; puis un tir de la nouvelle. */
		void turrets(Block sized, String name) {
			String prefix = "tourelle_" + name + "_";
			aims(sized, FLOOR_TURRET, Direction.UP, Direction.NORTH, new Vec3(2.8, 1.4, -4.6), prefix + "sol_");
			aims(sized, WALL_TURRET, Direction.NORTH, Direction.UP, new Vec3(1.6, 1.8, -5.0), prefix + "mur_");
			aims(sized, CEILING_TURRET, Direction.DOWN, Direction.NORTH, new Vec3(2.8, -1.4, -4.6), prefix + "plafond_");
			lowest(sized, prefix + "butee_");
			fires(sized, name);
		}

		/** Tourelle agrandie seule au sol, en butée basse dans quatre directions, vue de côté au ras du socle. */
		private void lowest(Block sized, String prefix) {
			BlockPos main = FLOOR_TURRET;
			server.runOnServer(s -> {
				for (BlockPos pos : BlockPos.betweenClosed(main.offset(-4, -1, -4), main.offset(4, -1, 4))) {
					s.overworld().setBlockAndUpdate(pos.immutable(), ModBlocks.HEAVY_ARMOR_BLOCK.defaultBlockState());
				}
				s.overworld().setBlockAndUpdate(main, ((FootprintEntityBlock) sized).mainState(AutoOrientation.of(Direction.NORTH, Direction.UP)));
			});
			double pitch = server.computeOnServer(s -> ((TurretBlockEntity) s.overworld().getBlockEntity(main)).geometry().minPitch());
			for (int yaw : new int[] {0, 45, 90, 180}) {
				double angle = Math.toRadians(yaw);
				server.runCommand(String.format(Locale.ROOT, "data merge block %d %d %d {yaw:%.5ff,pitch:%.5ff}", main.getX(), main.getY(), main.getZ(), angle, pitch));
				Vec3 dir = new Vec3(Math.sin(angle), 0.0, -Math.cos(angle));
				Vec3 side = new Vec3(Math.cos(angle), 0.0, Math.sin(angle));
				Vec3 center = Vec3.atCenterOf(main).add(dir.scale(0.7)).add(0.0, 0.9, 0.0);
				look(server, center.add(side.scale(4.2)).add(dir.scale(1.4)).add(0.0, 0.6, 0.0), center);
				context.waitTicks(26);
				TurretAim.Angles shown = shown(main);
				if (Math.abs(TurretAim.wrap(shown.yaw() - angle)) > 1.0e-3 || Math.abs(shown.pitch() - pitch) > 1.0e-3) {
					throw new AssertionError(prefix + yaw + " : tête dessinée à " + shown);
				}
				shot(center.add(side.scale(4.2)).add(dir.scale(1.4)).add(0.0, 0.6, 0.0), center, prefix + yaw);
			}
			clear(main);
		}

		/** Monture tournée vers {@code up}, avant vers {@code forward}, sur une plaque de 9 × 5 blocs : trois tangages, puis tout est retiré. */
		private void aims(Block sized, BlockPos main, Direction up, Direction forward, Vec3 eye, String prefix) {
			BlockPos old = main.west(3);
			look(server, Vec3.atCenterOf(main).add(eye), Vec3.atCenterOf(main));
			context.waitTicks(20);
			server.runOnServer(s -> {
				for (int x = -4; x <= 3; x++) {
					for (int i = -2; i <= 2; i++) {
						s.overworld().setBlockAndUpdate(main.relative(up.getOpposite()).east(x).relative(forward, i), ModBlocks.HEAVY_ARMOR_BLOCK.defaultBlockState());
					}
				}
				s.overworld().setBlockAndUpdate(old, oldState(BlockSuccessors.predecessor(sized), up));
				s.overworld().setBlockAndUpdate(main, ((FootprintEntityBlock) sized).mainState(AutoOrientation.of(forward, up)));
			});
			Vec3 center = Vec3.atCenterOf(main).add(-1.0, 0.0, 0.0).add(up.getUnitVec3().scale(1.4));
			for (int pitch : new int[] {-10, 45, 90}) {
				for (BlockPos pos : List.of(old, main)) {
					server.runCommand(String.format(Locale.ROOT, "data merge block %d %d %d {yaw:%.5ff,pitch:%.5ff}", pos.getX(), pos.getY(), pos.getZ(),
						AIM_YAW, Math.toRadians(pitch)));
				}
				context.waitTicks(26);
				for (BlockPos pos : List.of(old, main)) {
					TurretAim.Angles shown = shown(pos);
					if (Math.abs(shown.yaw() - AIM_YAW) > 1.0e-3 || Math.abs(shown.pitch() - Math.toRadians(pitch)) > 1.0e-3) {
						throw new AssertionError(prefix + pitch + " : tête dessinée à " + shown);
					}
				}
				shot(center.add(eye), center, prefix + (pitch < 0 ? "moins_10" : pitch));
			}
			clear(main);
		}

		private TurretAim.Angles shown(BlockPos pos) {
			return context.computeOnClient(minecraft -> {
				ClientTurrets.State state = ClientTurrets.get(TurretStatePayload.WORLD, pos);
				if (state == null) {
					throw new AssertionError("tourelle inconnue du client en " + pos.toShortString());
				}
				return state.at(minecraft.level.getGameTime() + minecraft.getDeltaTracker().getGameTimeDeltaPartialTick(true));
			});
		}

		private void clear(BlockPos main) {
			server.runOnServer(s -> {
				for (BlockPos pos : BlockPos.betweenClosed(main.offset(-5, -4, -4), main.offset(5, 4, 4))) {
					if (pos.getY() >= GROUND && !s.overworld().getBlockState(pos).isAir()) {
						s.overworld().setBlock(pos.immutable(), Blocks.AIR.defaultBlockState(), Block.UPDATE_CLIENTS | Block.UPDATE_SUPPRESS_DROPS);
					}
				}
			});
			// Munitions tombées du conteneur retiré.
			server.runCommand("kill @e[type=item]");
			context.waitTicks(4);
		}

		/** Tir réel sur une cible en l'air : pris au départ d'un coup ; la tête dessinée, arrêtée, pointe la cible à 2° près. */
		private void fires(Block sized, String name) {
			BlockPos main = FLOOR_TURRET;
			server.runOnServer(s -> {
				ServerLevel level = s.overworld();
				for (int x = -3; x <= 3; x++) {
					for (int z = -2; z <= 2; z++) {
						level.setBlockAndUpdate(main.offset(x, -1, z), ModBlocks.HEAVY_ARMOR_BLOCK.defaultBlockState());
					}
				}
				level.setBlockAndUpdate(main, ((FootprintEntityBlock) sized).mainState(AutoOrientation.of(Direction.NORTH, Direction.UP)));
				level.setBlockAndUpdate(main.west(2), ModBlocks.BATTERY.defaultBlockState());
				((BatteryBlockEntity) level.getBlockEntity(main.west(2))).setStored(BlockDefinitions.BATTERY.capacityMWh());
				level.setBlockAndUpdate(main.east(2), ModBlocks.SMALL_CARGO_CONTAINER.defaultBlockState());
				TurretBlockEntity turret = (TurretBlockEntity) level.getBlockEntity(main);
				((CargoContainerBlockEntity) level.getBlockEntity(main.east(2))).setItem(0, new ItemStack(turret.kind().ammo(), 8));
				turret.setRange(40.0);
			});
			Vec3 pivot = server.computeOnServer(s -> ((TurretBlockEntity) s.overworld().getBlockEntity(main)).pivot());
			Vec3 target = pivot.add(-9.0, 5.0, -11.0);
			look(server, pivot.add(5.0, 1.6, -5.0), pivot.add(-1.0, 0.0, -1.0));
			context.waitTicks(20);
			world.getConnection().waitForChunksRender();
			int husk = server.computeOnServer(s -> {
				Mob mob = EntityTypes.HUSK.create(s.overworld(), EntitySpawnReason.COMMAND);
				mob.setPos(target.x, target.y - mob.getBbHeight() / 2.0, target.z);
				mob.setNoAi(true);
				mob.setNoGravity(true);
				mob.setInvulnerable(true);
				mob.setPersistenceRequired();
				s.overworld().addFreshEntity(mob);
				return mob.getId();
			});
			ShipJointClientGameTest.waitServer(context, server, s -> ((TurretBlockEntity) s.overworld().getBlockEntity(main)).firedThisTick(), 200,
				"la tourelle " + name + " ne tire pas");
			context.waitTicks(2);
			Shots.takeFromFrame(context, "mobile_tourelle_" + name + "_tir");
			context.waitTicks(14);
			Vec3 barrel = TurretAim.directionOf(TurretAim.Frame.of(AutoOrientation.of(Direction.NORTH, Direction.UP)), shown(main));
			double error = Math.toDegrees(TurretAim.angleBetween(barrel, target.subtract(pivot)));
			SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[Agrandis] tourelle %s : tête dessinée à %.2f° de la cible, %d tir(s)", name, error,
				server.computeOnServer(s -> ((TurretBlockEntity) s.overworld().getBlockEntity(main)).shotsFired())));
			if (error > 2.0) {
				throw new AssertionError("tourelle " + name + " : tête dessinée à " + error + "° de la cible");
			}
			server.runOnServer(s -> s.overworld().getEntity(husk).discard());
			clear(main);
		}

		private int[] heads(BlockPos... bases) {
			int[] heads = new int[bases.length];
			for (int i = 0; i < bases.length; i++) {
				heads[i] = ShipJointClientGameTest.awaitHead(context, server, bases[i]);
				finish(heads[i]);
			}
			context.waitTicks(4);
			return heads;
		}

		/** La base crée sa tête en squelette : montrée finie. */
		private void finish(int head) {
			ShipJointClientGameTest.setHeadStage(server, head, BuildStage.COMPLETE);
		}

		private void extend(BlockPos... bases) {
			server.runOnServer(s -> {
				for (BlockPos pos : bases) {
					JointBaseBlockEntity base = ShipJointClientGameTest.base(s, pos);
					base.setLimits(0.0, STROKE);
					base.setVelocity(1.0);
				}
			});
		}

		private void awaitExtended(BlockPos... bases) {
			for (BlockPos pos : bases) {
				ShipJointClientGameTest.waitServer(context, server, s -> Math.abs(ShipJointClientGameTest.base(s, pos).value() - STROKE) < 1.0e-9, 200,
					"piston pas sorti en " + pos.toShortString());
			}
			context.waitTicks(6);
		}

		private void checkTube(int head, Vector3d face, String what) {
			double[] tube = context.computeOnClient(minecraft -> ShipJointClientGameTest.tubeCheck(minecraft, head, face));
			SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[Agrandis] %s : extension de rendu %.4f, bout du tube à %.3e bloc de la face", what,
				tube[0], tube[1]));
			if (Math.abs(tube[0] - STROKE) > 1.0e-3 || tube[1] > 1.0e-3) {
				throw new AssertionError(what + " : tube discontinu, extension " + tube[0] + ", écart " + tube[1]);
			}
		}
	}

	/** Milieu de la face avant de la case {@code pos}. */
	private static Vector3d face(BlockPos pos, Direction facing) {
		return new Vector3d(pos.getX() + 0.5 + 0.5 * facing.getStepX(), pos.getY() + 0.5 + 0.5 * facing.getStepY(),
			pos.getZ() + 0.5 + 0.5 * facing.getStepZ());
	}

	private static BlockState oldState(Block block, Direction facing) {
		return block.defaultBlockState().setValue(SEBlock.FACING, facing);
	}

	/** Piston du monde, sa case avant en {@code pos} : petit conteneur garni contre son dos (la tête en vient), batterie à l'est. */
	private static void worldPiston(ServerLevel level, BlockPos pos, boolean sized, Direction facing) {
		BlockPos back = pos.relative(facing.getOpposite(), sized ? 2 : 1);
		level.setBlockAndUpdate(back, ModBlocks.SMALL_CARGO_CONTAINER.defaultBlockState());
		((CargoContainerBlockEntity) level.getBlockEntity(back)).setItem(0, new ItemStack(ModItems.STEEL_PLATE, 2));
		if (sized) {
			FootprintEntityBlock block = (FootprintEntityBlock) ModBlocks.PISTON_1X1X2;
			level.setBlockAndUpdate(pos, block.mainState(AutoOrientation.of(facing, up(facing))));
		} else {
			level.setBlockAndUpdate(pos, oldState(ModBlocks.PISTON, facing));
		}
		BlockPos battery = pos.relative(facing.getOpposite(), sized ? 1 : 0).east();
		level.setBlockAndUpdate(battery, ModBlocks.BATTERY.defaultBlockState());
		((BatteryBlockEntity) level.getBlockEntity(battery)).setStored(BlockDefinitions.BATTERY.capacityMWh());
	}

	private static Direction up(Direction facing) {
		return facing.getAxis().isVertical() ? Direction.NORTH : Direction.UP;
	}

	/** Pont de 3 × 3, piston agrandi au centre tourné vers le haut, conteneur sous son dos, batterie à côté. */
	private static int spawnPistonShip(ServerLevel level) {
		ShipBlockStorage storage = new ShipBlockStorage();
		for (int x = 0; x <= 2; x++) {
			for (int z = 0; z <= 2; z++) {
				storage.setBlockState(new BlockPos(x, 0, z), ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
			}
		}
		BlockPos cargo = new BlockPos(1, 0, 1);
		BlockPos battery = new BlockPos(0, 1, 1);
		storage.setBlockState(cargo, ModBlocks.SMALL_CARGO_CONTAINER.defaultBlockState());
		storage.setBlockState(battery, ModBlocks.BATTERY.defaultBlockState());
		Footprints.put(storage, ModBlocks.PISTON_1X1X2, SHIP_PISTON, AutoOrientation.of(Direction.UP, Direction.NORTH));
		ShipEntity ship = spawn(level, storage, SHIP_ORIGIN);
		((BatteryBlockEntity) ship.blockEntityHost().get(battery)).setStored(BlockDefinitions.BATTERY.capacityMWh());
		((CargoContainerBlockEntity) ship.blockEntityHost().get(cargo)).setItem(0, new ItemStack(ModItems.STEEL_PLATE, 2));
		return ship.getId();
	}

	/** Pont de 11 × 7 et deux plateformes de 3 × 3 posées dessus : à l'ouest sur un ancien train, à l'est sur un nouveau. */
	private static int[] spawnGears(ServerLevel level) {
		ShipBlockStorage deck = new ShipBlockStorage();
		for (int x = 0; x <= 10; x++) {
			for (int z = 0; z <= 6; z++) {
				deck.setBlockState(new BlockPos(x, 0, z), ModBlocks.HEAVY_ARMOR_BLOCK.defaultBlockState());
			}
		}
		spawn(level, deck, DECK_ORIGIN);
		ShipBlockStorage old = new ShipBlockStorage();
		old.setBlockState(BlockPos.ZERO, oldState(ModBlocks.LANDING_GEAR, Direction.DOWN));
		platform(old, 1);
		ShipBlockStorage sized = new ShipBlockStorage();
		Footprints.put(sized, ModBlocks.LANDING_GEAR_1X3X2, BlockPos.ZERO, AutoOrientation.of(Direction.DOWN, Direction.NORTH));
		platform(sized, 2);
		return new int[] {spawn(level, old, DECK_ORIGIN.offset(2, 1, 3)).getId(), spawn(level, sized, DECK_ORIGIN.offset(7, 1, 3)).getId()};
	}

	private static void platform(ShipBlockStorage storage, int y) {
		for (int x = -1; x <= 1; x++) {
			for (int z = -1; z <= 1; z++) {
				storage.setBlockState(new BlockPos(x, y, z), ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
			}
		}
	}

	private static ShipEntity spawn(ServerLevel level, ShipBlockStorage storage, BlockPos origin) {
		ShipEntity ship = ShipEntity.create(level, storage, origin);
		if (!level.addFreshEntity(ship)) {
			throw new AssertionError("vaisseau refusé");
		}
		ship.wakeUp();
		return ship;
	}
}
