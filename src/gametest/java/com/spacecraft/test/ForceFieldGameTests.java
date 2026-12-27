package com.spacecraft.test;

import com.spacecraft.blueprint.BlueprintData;
import com.spacecraft.combat.Shooter;
import com.spacecraft.combat.WeaponService;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.forcefield.ForceFieldBlock;
import com.spacecraft.forcefield.ForceFieldFrameBlockEntity;
import com.spacecraft.forcefield.ForceFieldPlane;
import com.spacecraft.forcefield.ForceFieldSettings;
import com.spacecraft.pressure.PressureService;
import com.spacecraft.pressure.Room;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.SESound;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.assembly.ShipAssembler;
import com.spacecraft.ship.assembly.ShipDisassembler;
import com.spacecraft.ship.assembly.ShipOperationResult;
import com.spacecraft.ship.storage.ShipBlockStorage;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.gametest.framework.GameTestSequence;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.MoverType;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.projectile.arrow.Arrow;
import net.minecraft.world.entity.projectile.throwableitemprojectile.ThrownEnderpearl;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3d;

/**
 * Champ de force (docs/SHIELD_FIELD_DESIGN.md) : il retient l'air et l'eau, laisse passer joueurs, créatures, objets, projectiles et
 * vaisseaux, suit l'assemblage, et ne laisse jamais de voile sans cadre.
 */
public class ForceFieldGameTests {
	private static final String WEAPONS = "spacecraft-test:weapons";
	private static final BlockPos MIN = new BlockPos(1, 1, 1), MAX = new BlockPos(5, 5, 5), CENTER = new BlockPos(3, 3, 3);
	/** Batterie sous le bas du cadre ; milieu du passage, au sud de la pièce. */
	private static final BlockPos BATTERY = new BlockPos(3, 0, 5), HOLE = new BlockPos(3, 3, 5);

	/** Pièce 3 × 3 × 3 dont le mur sud est un cadre fermé autour d'un passage 3 × 3, alimenté. */
	private static void room(GameTestHelper helper) {
		PressureTests.shell(helper, MIN, MAX, ModBlocks.LIGHT_ARMOR_BLOCK);
		for (int x = 1; x <= 5; x++) {
			for (int y = 1; y <= 5; y++) {
				boolean ring = x == 1 || x == 5 || y == 1 || y == 5;
				helper.setBlock(new BlockPos(x, y, 5), ring ? ModBlocks.FORCE_FIELD_FRAME : Blocks.AIR);
			}
		}
		helper.setBlock(BATTERY, ModBlocks.BATTERY);
		helper.getBlockEntity(BATTERY, BatteryBlockEntity.class).setStored(BlockDefinitions.BATTERY.capacityMWh());
	}

	private static int veil(GameTestHelper helper) {
		int count = 0;
		for (BlockPos pos : BlockPos.betweenClosed(new BlockPos(0, 0, 0), new BlockPos(7, 7, 7))) {
			count += ForceFieldBlock.is(helper.getBlockState(pos)) ? 1 : 0;
		}
		return count;
	}

	private static int veil(ShipEntity ship) {
		return ship.getStorage().blockCount() - ship.getStorage().builtCount();
	}

	private static GameTestSequence up(GameTestHelper helper) {
		return helper.startSequence().thenWaitUntil(() -> helper.assertValueEqual(veil(helper), 9, "cases de voile"));
	}

	private static ShipEntity assemble(GameTestHelper helper) {
		ShipOperationResult result = ShipAssembler.assemble(helper.getLevel(), helper.absolutePos(MIN));
		helper.assertTrue(result.success(), "assemblage refusé : " + result.message().getString());
		return result.ship();
	}

	/** Le champ ferme la pièce : étanche, et un joueur debout dans le voile respire l'air de la pièce sans étouffer. */
	@GameTest(environment = WEAPONS, maxTicks = 100)
	public void fieldSealsRoom(GameTestHelper helper) {
		room(helper);
		up(helper).thenExecute(() -> {
			Room room = PressureTests.compute(helper, CENTER);
			helper.assertTrue(room != null && room.isSealed(), "pièce étanche : " + room);
			helper.assertValueEqual(room.volume(), 27, "volume");
			PressureTests.fill(helper, PressureTests.world(helper), room);
			ServerPlayer player = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(3, 2, 5));
			try {
				helper.assertFalse(player.isInWall(), "le voile n'étouffe pas");
				helper.assertTrue(helper.getLevel().noCollision(player), "aucune collision dans le voile");
				PressureService.Located located = PressureService.locate(player);
				helper.assertTrue(located != null && located.room().isSealed(), "dans le voile, on respire l'air de la pièce");
			} finally {
				ConstructionTests.remove(helper, player);
			}
		}).thenSucceed();
	}

	/** Joueur, créature, objet, flèche, perle, balle et vaisseau passent ; le voile reste. */
	@GameTest(environment = WEAPONS, maxTicks = 160)
	public void everythingPassesThrough(GameTestHelper helper) {
		room(helper);
		List<Entity> spawned = new ArrayList<>();
		ServerPlayer[] player = {null};
		ShipEntity[] ship = {null};
		float[] full = {0.0F};
		double plane = helper.absoluteVec(Vec3.atCenterOf(HOLE)).z;
		up(helper)
			.thenExecute(() -> {
				player[0] = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(3, 2, 6));
				double before = player[0].getZ();
				player[0].move(MoverType.SELF, new Vec3(0.0, 0.0, -2.0));
				helper.assertTrue(Math.abs(player[0].getZ() - before + 2.0) < 1.0e-6, "joueur arrêté à " + player[0].getZ());
				player[0].move(MoverType.SELF, new Vec3(0.0, 0.0, 2.0));
				helper.assertTrue(Math.abs(player[0].getZ() - before) < 1.0e-6, "joueur arrêté au retour");
				Entity pig = EntityTypes.PIG.create(helper.getLevel(), net.minecraft.world.entity.EntitySpawnReason.COMMAND);
				pig.setPos(helper.absoluteVec(new Vec3(3.5, 2.0, 6.5)));
				pig.move(MoverType.SELF, new Vec3(0.0, 0.0, -2.0));
				helper.assertTrue(pig.getZ() < plane, "créature arrêtée");
				Vec3 from = helper.absoluteVec(new Vec3(3.5, 3.5, 6.8)), speed = new Vec3(0.0, 0.0, -0.4);
				spawned.add(new ItemEntity(helper.getLevel(), from.x - 1.0, from.y, from.z, new ItemStack(Items.STICK), 0.0, 0.0, -0.4));
				spawned.add(new Arrow(helper.getLevel(), from.x + 1.0, from.y, from.z, new ItemStack(Items.ARROW), null));
				ThrownEnderpearl pearl = new ThrownEnderpearl(EntityTypes.ENDER_PEARL, helper.getLevel());
				pearl.setPos(from.add(0.0, 1.0, 0.0));
				spawned.add(pearl);
				for (Entity entity : spawned) {
					entity.setNoGravity(true);
					entity.setDeltaMovement(speed);
					helper.getLevel().addFreshEntity(entity);
				}
			})
			.thenExecuteAfter(6, () -> {
				for (Entity entity : spawned) {
					helper.assertTrue(entity.getZ() < plane, entity.getType().toShortString() + " arrêté par le voile");
					entity.discard();
				}
				full[0] = ConstructionTests.read(helper, new BlockPos(2, 3, 1)).integrity();
				// Balle tirée du dehors sur le mur du fond.
				helper.assertTrue(WeaponService.bullets(helper.getLevel()).add(helper.absoluteVec(new Vec3(2.5, 3.5, 6.8)), new Vec3(0.0, 0.0, -400.0),
					BlockDefinitions.GATLING, Shooter.natural(helper.getLevel())), "balle ajoutée");
			})
			.thenExecuteAfter(4, () -> {
				helper.assertTrue(ConstructionTests.read(helper, new BlockPos(2, 3, 1)).integrity() < full[0], "la balle atteint le mur du fond");
				helper.assertValueEqual(veil(helper), 9, "le voile reste après les passages");
				ShipBlockStorage storage = new ShipBlockStorage();
				storage.setBlockState(BlockPos.ZERO, TopologyTests.armor());
				ship[0] = TopologyTests.spawn(helper, storage, new BlockPos(3, 3, 6));
				ship[0].setVelocity(new Vector3d(0.0, 0.0, -4.0));
			})
			.thenExecuteAfter(12, () -> {
				helper.assertTrue(ship[0].getTransform().toWorld(Vec3.atCenterOf(BlockPos.ZERO)).z < plane - 0.5, "vaisseau arrêté par le voile");
				helper.assertTrue(ship[0].getStorage().getConstructionState(BlockPos.ZERO) == null, "vaisseau intact");
				ship[0].discard();
				ConstructionTests.remove(helper, player[0]);
				helper.assertValueEqual(veil(helper), 9, "le voile reste après le vaisseau");
			})
			.thenSucceed();
	}

	/** Il retient l'eau ; coupé, le voile disparaît et l'eau coule. */
	@GameTest(environment = WEAPONS, maxTicks = 160)
	public void fieldHoldsWaterUntilSwitchedOff(GameTestHelper helper) {
		room(helper);
		up(helper)
			.thenExecute(() -> helper.setBlock(new BlockPos(3, 2, 4), Blocks.WATER))
			.thenExecuteAfter(40, () -> {
				helper.assertValueEqual(veil(helper), 9, "le voile retient l'eau");
				helper.getBlockEntity(new BlockPos(3, 5, 5), ForceFieldFrameBlockEntity.class).setEnabled(false);
			})
			.thenWaitUntil(() -> helper.assertValueEqual(veil(helper), 0, "voile après la coupure"))
			.thenWaitUntil(() -> helper.assertFalse(helper.getBlockState(new BlockPos(3, 2, 5)).getFluidState().isEmpty(), "l'eau ne coule pas"))
			.thenSucceed();
	}

	/** Sans courant : il tient sa réserve de trois secondes, puis tombe ; le courant revenu, il se retend. */
	@GameTest(environment = WEAPONS, maxTicks = 260)
	public void powerCutLeavesAReserve(GameTestHelper helper) {
		room(helper);
		BatteryBlockEntity battery = helper.getBlockEntity(BATTERY, BatteryBlockEntity.class);
		up(helper)
			.thenExecute(() -> battery.setStored(0.0))
			.thenExecuteAfter(40, () -> helper.assertValueEqual(veil(helper), 9, "voile pendant la réserve"))
			.thenExecuteAfter(40, () -> {
				helper.assertValueEqual(veil(helper), 0, "voile après la réserve");
				battery.setStored(BlockDefinitions.BATTERY.capacityMWh());
			})
			.thenWaitUntil(() -> helper.assertValueEqual(veil(helper), 9, "voile avec le courant"))
			.thenSucceed();
	}

	/** Cadre ouvert, bloc chef compris : aucune case de voile ne reste ; refermé, le champ revient. */
	@GameTest(environment = WEAPONS, maxTicks = 400)
	public void brokenRingLeavesNoVeil(GameTestHelper helper) {
		room(helper);
		GameTestSequence sequence = up(helper);
		for (BlockPos broken : new BlockPos[] {new BlockPos(3, 5, 5), new BlockPos(1, 2, 5), new BlockPos(2, 1, 5)}) {
			sequence.thenExecute(() -> helper.setBlock(broken, Blocks.AIR))
				.thenExecuteAfter(25, () -> {
					helper.assertValueEqual(veil(helper), 0, "voile sans tour fermé");
					helper.setBlock(broken, ModBlocks.FORCE_FIELD_FRAME);
				})
				.thenWaitUntil(() -> helper.assertValueEqual(veil(helper), 9, "voile revenu"));
		}
		sequence.thenSucceed();
	}

	/** Tous les cadres retirés dans le même tick : le voile sans chef tombe tout seul. */
	@GameTest(environment = WEAPONS, maxTicks = 200)
	public void orphanVeilCollapses(GameTestHelper helper) {
		room(helper);
		up(helper)
			.thenExecute(() -> {
				for (int x = 1; x <= 5; x++) {
					for (int y = 1; y <= 5; y++) {
						if (x == 1 || x == 5 || y == 1 || y == 5) {
							helper.setBlock(new BlockPos(x, y, 5), Blocks.AIR);
						}
					}
				}
			})
			.thenExecuteAfter(80, () -> helper.assertValueEqual(veil(helper), 0, "voile orphelin"))
			.thenSucceed();
	}

	/** À bord, tout le tour détruit dans le même tick (explosion), une coque derrière le voile : rien ne reste, ni voile, ni vaisseau vide. */
	@GameTest(environment = WEAPONS, maxTicks = 160)
	public void ringLostAtOnceLeavesNoVeilAboard(GameTestHelper helper) {
		List<BlockPos> ring = new ArrayList<>();
		ShipBlockStorage storage = new ShipBlockStorage();
		for (int x = 0; x < 5; x++) {
			for (int y = 0; y < 5; y++) {
				storage.setBlockState(new BlockPos(x, y, 1), TopologyTests.armor());
				if (x == 0 || x == 4 || y == 0 || y == 4) {
					ring.add(new BlockPos(x, y, 0));
					storage.setBlockState(new BlockPos(x, y, 0), ModBlocks.FORCE_FIELD_FRAME.defaultBlockState());
				}
			}
		}
		BlockPos battery = new BlockPos(2, 2, 2);
		ShipEntity[] again = {null};
		storage.setBlockState(battery, ModBlocks.BATTERY.defaultBlockState());
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(1, 1, 3));
		TopologyTests.hosted(helper, ship, battery, BatteryBlockEntity.class).setStored(BlockDefinitions.BATTERY.capacityMWh());
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertValueEqual(veil(ship), 9, "voile à bord"))
			.thenExecute(() -> ring.stream().sorted(java.util.Comparator.comparingLong(BlockPos::asLong))
				.forEach(pos -> ship.setBlockState(pos, Blocks.AIR.defaultBlockState())))
			.thenExecuteAfter(5, () -> {
				helper.assertValueEqual(veil(ship), 0, "voile orphelin à bord");
				helper.assertValueEqual(ship.getStorage().blockCount(), 26, "coque et batterie gardées");
				// Rechargé puis détruit avant que ses cadres aient cherché leur chef.
				ring.forEach(pos -> ship.setBlockState(pos, ModBlocks.FORCE_FIELD_FRAME.defaultBlockState()));
			})
			.thenWaitUntil(() -> helper.assertValueEqual(veil(ship), 9, "voile revenu"))
			.thenExecute(() -> {
				ShipEntity loaded = TopologyTests.read(helper, TopologyTests.save(helper, ship));
				ship.discard();
				helper.assertTrue(helper.getLevel().addFreshEntity(loaded), "vaisseau rechargé");
				again[0] = loaded;
			})
			.thenExecuteAfter(2, () -> {
				helper.assertValueEqual(veil(again[0]), 9, "voile gardé au rechargement");
				ring.forEach(pos -> again[0].setBlockState(pos, Blocks.AIR.defaultBlockState()));
			})
			.thenExecuteAfter(3, () -> {
				helper.assertValueEqual(veil(again[0]), 0, "voile orphelin au rechargement");
				again[0].discard();
			})
			.thenSucceed();
	}

	/** Voile porté par un vaisseau tourné : joueur à pied puis en vol, bateau, wagonnet, créature et autre vaisseau le passent dans les deux sens. */
	@GameTest(environment = WEAPONS, maxTicks = 160)
	public void veilAboardStopsNobody(GameTestHelper helper) {
		ShipBlockStorage storage = new ShipBlockStorage();
		for (int x = 0; x < 5; x++) {
			for (int y = 0; y < 5; y++) {
				if (x == 0 || x == 4 || y == 0 || y == 4) {
					storage.setBlockState(new BlockPos(x, y, 0), ModBlocks.FORCE_FIELD_FRAME.defaultBlockState());
				}
			}
		}
		BlockPos battery = new BlockPos(2, 5, 0);
		storage.setBlockState(battery, ModBlocks.BATTERY.defaultBlockState());
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(1, 1, 3));
		ship.setPose(new Vector3d(ship.getTransform().position()), new org.joml.Quaterniond().rotationY(Math.toRadians(20.0)));
		TopologyTests.hosted(helper, ship, battery, BatteryBlockEntity.class).setStored(BlockDefinitions.BATTERY.capacityMWh());
		ShipEntity[] other = {null};
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertValueEqual(veil(ship), 9, "voile à bord"))
			.thenExecute(() -> {
				Vec3 start = ship.getTransform().toWorld(new Vec3(2.5, 1.05, 1.5)), end = ship.getTransform().toWorld(new Vec3(2.5, 1.05, -0.5));
				ServerPlayer player = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(3, 2, 6));
				try {
					List<Entity> bodies = new ArrayList<>();
					for (var type : List.of(EntityTypes.PIG, EntityTypes.OAK_BOAT, EntityTypes.MINECART)) {
						bodies.add(type.create(helper.getLevel(), net.minecraft.world.entity.EntitySpawnReason.COMMAND));
					}
					bodies.add(player); // en dernier : un bateau s'arrête contre un joueur debout sur sa route
					for (Entity body : bodies) {
						for (int way = 0; way < 4; way++) {
							if (way == 2 && body != player) {
								break;
							}
							player.getAbilities().flying = way >= 2;
							Vec3 from = way % 2 == 0 ? start : end, to = way % 2 == 0 ? end : start;
							body.setPos(from);
							for (int step = 0; step < 4; step++) {
								body.move(MoverType.SELF, to.subtract(from).scale(0.25));
								helper.assertFalse(body.isInWall(), body.getType().toShortString() + " étouffe dans le voile");
							}
							helper.assertTrue(body.position().distanceTo(to) < 1.0e-3, body.getType().toShortString() + " arrêté par le voile à bord, sens " + way
								+ ", à " + body.position().distanceTo(to) + " m du but");
						}
					}
				} finally {
					ConstructionTests.remove(helper, player);
				}
				ShipBlockStorage small = new ShipBlockStorage();
				small.setBlockState(BlockPos.ZERO, TopologyTests.armor());
				other[0] = TopologyTests.spawn(helper, small, new BlockPos(3, 3, 6));
				Vec3 inside = ship.getTransform().toWorld(new Vec3(2.5, 2.5, 2.0));
				other[0].setPose(new Vector3d(other[0].getTransform().position()).add(inside.x, inside.y, inside.z)
					.sub(vector(other[0].getTransform().toWorld(Vec3.atCenterOf(BlockPos.ZERO)))), new org.joml.Quaterniond(ship.getTransform().rotation()));
				other[0].setVelocity(vector(end.subtract(start).normalize().scale(4.0)));
			})
			.thenExecuteAfter(16, () -> {
				Vec3 at = ship.getTransform().toLocal(other[0].getTransform().toWorld(Vec3.atCenterOf(BlockPos.ZERO)));
				helper.assertTrue(at.z < -0.5, "vaisseau arrêté par le voile d'un autre : z = " + at.z);
				helper.assertTrue(other[0].getStorage().getConstructionState(BlockPos.ZERO) == null, "vaisseau intact");
				helper.assertValueEqual(veil(ship), 9, "le voile reste");
				other[0].discard();
				ship.discard();
			})
			.thenSucceed();
	}

	private static Vector3d vector(Vec3 v) {
		return new Vector3d(v.x, v.y, v.z);
	}

	/** Champ éteint pendant qu'un bout du passage était déchargé : le voile qui revient avec ce bout, sauvegardé, est retiré par le chef. */
	@GameTest(environment = WEAPONS, maxTicks = 160)
	public void veilComingBackIsRemovedWhenOff(GameTestHelper helper) {
		room(helper);
		BlockPos lamp = new BlockPos(3, 5, 5);
		up(helper)
			.thenExecute(() -> helper.getBlockEntity(lamp, ForceFieldFrameBlockEntity.class).setEnabled(false))
			.thenWaitUntil(() -> helper.assertValueEqual(veil(helper), 0, "voile éteint"))
			.thenExecuteAfter(5, () -> {
				for (int y = 2; y <= 4; y++) {
					helper.getLevel().setBlock(helper.absolutePos(new BlockPos(4, y, 5)), ModBlocks.FORCE_FIELD.defaultBlockState()
						.setValue(ForceFieldBlock.AXIS, Direction.Axis.Z), net.minecraft.world.level.block.Block.UPDATE_CLIENTS
						| net.minecraft.world.level.block.Block.UPDATE_KNOWN_SHAPE);
				}
				helper.assertValueEqual(veil(helper), 3, "voile revenu");
			})
			.thenExecuteAfter(25, () -> helper.assertValueEqual(veil(helper), 0, "voile étanche et gratuit gardé champ éteint"))
			.thenSucceed();
	}

	/** Un son quand le voile se retire, un quand il s'étend, pour tout le cadre. */
	@GameTest(environment = "spacecraft-test:shield_sounds", maxTicks = 200)
	public void switchingSoundsOnce(GameTestHelper helper) {
		room(helper);
		ForceFieldFrameBlockEntity frame = helper.getBlockEntity(new BlockPos(3, 5, 5), ForceFieldFrameBlockEntity.class);
		PacketProbe probe = PacketProbe.spawn(helper, GameType.SPECTATOR, new BlockPos(3, 3, 7), "sons_champ");
		TestCleanups.always(helper, () -> probe.remove(helper));
		up(helper)
			.thenIdle(10)
			.thenExecute(() -> {
				probe.reset();
				frame.setEnabled(false);
			})
			.thenWaitUntil(() -> helper.assertValueEqual(veil(helper), 0, "voile éteint"))
			.thenIdle(10)
			.thenExecute(() -> {
				heardOnce(helper, probe, SESound.FORCE_FIELD_OFF, SESound.FORCE_FIELD_ON);
				frame.setEnabled(true);
			})
			.thenWaitUntil(() -> helper.assertValueEqual(veil(helper), 9, "voile rallumé"))
			.thenIdle(10)
			.thenExecute(() -> heardOnce(helper, probe, SESound.FORCE_FIELD_ON, SESound.FORCE_FIELD_OFF))
			.thenSucceed();
	}

	private static void heardOnce(GameTestHelper helper, PacketProbe probe, SESound sound, SESound other) {
		List<PacketProbe.Received> played = BlockSoundGameTests.sounds(helper, probe, sound);
		helper.assertValueEqual(played.size(), 1, "sons " + sound);
		BlockSoundGameTests.assertAsInTheTable(helper, played, sound);
		helper.assertValueEqual(BlockSoundGameTests.sounds(helper, probe, other).size(), 0, "sons " + other);
		probe.reset();
	}

	/** Courant haché : la réserve ne se refait pas d'un coup, le champ tombe. */
	@GameTest(environment = WEAPONS, maxTicks = 220)
	public void choppedPowerDoesNotHoldTheField(GameTestHelper helper) {
		room(helper);
		BatteryBlockEntity battery = helper.getBlockEntity(BATTERY, BatteryBlockEntity.class);
		double full = BlockDefinitions.BATTERY.capacityMWh();
		up(helper)
			.thenExecute(() -> battery.setStored(0.0))
			.thenExecuteAfter(45, () -> {
				helper.assertValueEqual(veil(helper), 9, "la réserve tient");
				battery.setStored(full);
			})
			.thenExecuteAfter(5, () -> battery.setStored(0.0))
			.thenExecuteAfter(30, () -> helper.assertValueEqual(veil(helper), 0, "réserve déjà usée"))
			.thenExecute(() -> battery.setStored(full))
			.thenExecuteAfter(50, () -> helper.assertValueEqual(veil(helper), 9, "le courant revenu, il se retend"))
			.thenSucceed();
	}

	/**
	 * Voile trop gourmand pour la batterie : servi le premier, il prendrait tout le courant sans jamais s'allumer. Il n'en demande plus que
	 * par courts essais, et se tend dès que le courant suffit.
	 */
	@GameTest(environment = "spacecraft-test:force_field_starved", maxTicks = 300)
	public void fieldTooBigForThePowerLeavesItToOthers(GameTestHelper helper) {
		TestCleanups.always(helper, ForceFieldSettings.WATTS_PER_BLOCK::reset);
		ForceFieldSettings.WATTS_PER_BLOCK.set(1_000_000);
		room(helper);
		ForceFieldFrameBlockEntity[] leader = new ForceFieldFrameBlockEntity[1];
		int[] asking = new int[1];
		helper.startSequence()
			.thenWaitUntil(() -> {
				for (BlockPos pos : BlockPos.betweenClosed(new BlockPos(1, 1, 5), new BlockPos(5, 5, 5))) {
					if (helper.getLevel().getBlockEntity(helper.absolutePos(pos)) instanceof ForceFieldFrameBlockEntity frame && frame.maxDemand() > 0.0) {
						leader[0] = frame;
					}
				}
				helper.assertTrue(leader[0] != null, "champ trouvé");
			})
			.thenIdle(20)
			.thenExecuteFor(99, () -> {
				asking[0] += leader[0].demand() > 0.0 ? 1 : 0;
				helper.assertValueEqual(veil(helper), 0, "voile sans assez de courant");
			})
			.thenExecute(() -> {
				helper.assertTrue(asking[0] > 0 && asking[0] <= 20, "ticks où il demande du courant, sur 99 : " + asking[0]);
				ForceFieldSettings.WATTS_PER_BLOCK.reset();
			})
			.thenExecuteAfter(50, () -> helper.assertValueEqual(veil(helper), 9, "assez de courant, il se tend"))
			.thenSucceed();
	}

	/** La taille permise se mesure d'un bord à l'autre : même réponse depuis toutes les cases, et un tour ouvert est refusé partout. */
	@GameTest
	public void sizeIsTheSameFromEveryCell(GameTestHelper helper) {
		BlockState frame = ModBlocks.FORCE_FIELD_FRAME.defaultBlockState(), air = Blocks.AIR.defaultBlockState();
		for (int width : new int[] {48, 49, 60}) {
			for (boolean open : new boolean[] {false, true}) {
				Function<BlockPos, BlockState> blocks = pos -> {
					boolean inside = pos.getX() >= -1 && pos.getX() <= width && pos.getY() >= -1 && pos.getY() <= 10;
					boolean ring = inside && (pos.getX() == -1 || pos.getX() == width || pos.getY() == -1 || pos.getY() == 10);
					return ring && !(open && pos.getX() == width && pos.getY() == 5) ? frame : air;
				};
				for (int x = 0; x < width; x++) {
					ForceFieldPlane plane = ForceFieldPlane.find(new BlockPos(x, x % 10, 0), Direction.Axis.Z, 48, pos -> true, blocks).plane();
					helper.assertTrue(plane != null == (width <= 48 && !open), "largeur " + width + (open ? " ouverte" : "") + " depuis " + x);
				}
			}
		}
		helper.succeed();
	}

	/** Vaisseau garé en travers d'un voile : il se désassemble, ses blocs prennent les cases du voile, qui tombe. */
	@GameTest(environment = WEAPONS, maxTicks = 120)
	public void shipAcrossVeilDisassembles(GameTestHelper helper) {
		room(helper);
		up(helper)
			.thenExecute(() -> {
				ShipBlockStorage storage = new ShipBlockStorage();
				TopologyTests.box(storage, BlockPos.ZERO, new BlockPos(0, 0, 2), TopologyTests.armor());
				ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(3, 3, 4));
				ShipOperationResult result = ShipDisassembler.disassemble(ship);
				helper.assertTrue(result.success(), "désassemblage refusé : " + result.message().getString());
				for (int z = 4; z <= 6; z++) {
					helper.assertBlockPresent(ModBlocks.LIGHT_ARMOR_BLOCK, new BlockPos(3, 3, z));
				}
			})
			.thenExecuteAfter(30, () -> helper.assertValueEqual(veil(helper), 0, "passage obstrué : plus de voile"))
			.thenSucceed();
	}

	/** Assemblé, le vaisseau emporte le voile et l'air de la pièce ; sauvegardé, relu puis désassemblé, il les garde. */
	@GameTest(environment = WEAPONS, maxTicks = 240)
	public void assemblyCarriesFieldAndAir(GameTestHelper helper) {
		room(helper);
		ShipEntity[] ship = {null};
		BlockPos[] center = {null};
		up(helper)
			.thenExecute(() -> {
				Room room = PressureTests.compute(helper, CENTER);
				PressureTests.fill(helper, PressureTests.world(helper), room);
				ship[0] = assemble(helper);
				helper.assertValueEqual(veil(helper), 0, "voile resté dans le monde");
				helper.assertValueEqual(veil(ship[0]), 9, "voile emporté");
				center[0] = PressureTests.local(helper, ship[0], CENTER);
				Room aboard = PressureTests.computeOnShip(helper, ship[0], center[0]);
				helper.assertTrue(aboard != null && aboard.isSealed() && aboard.level() > 0.99, "air emporté : " + aboard);
			})
			.thenExecuteAfter(60, () -> {
				helper.assertValueEqual(veil(ship[0]), 9, "champ toujours tendu à bord");
				ShipEntity loaded = TopologyTests.read(helper, TopologyTests.save(helper, ship[0]));
				ship[0].discard();
				helper.assertTrue(helper.getLevel().addFreshEntity(loaded), "vaisseau rechargé");
				ship[0] = loaded;
			})
			.thenExecuteAfter(1, () -> helper.assertValueEqual(veil(ship[0]), 9, "voile au rechargement"))
			.thenExecuteAfter(40, () -> {
				helper.assertValueEqual(veil(ship[0]), 9, "voile gardé après le rechargement");
				BlueprintData plan = BlueprintData.capture(UUID.randomUUID(), "Champ", UUID.randomUUID(), "Testeur", 0L, ship[0].getStorage(), state -> false);
				helper.assertValueEqual(plan.blockCount(), ship[0].getStorage().builtCount(), "le plan ignore le voile");
				ShipOperationResult result = ShipDisassembler.disassemble(ship[0]);
				helper.assertTrue(result.success(), "désassemblage refusé : " + result.message().getString());
			})
			.thenWaitUntil(() -> helper.assertValueEqual(veil(helper), 9, "voile rendu au monde"))
			.thenSucceed();
	}

	/** À bord, le cadre coupé en deux morceaux : aucun voile ne reste, et aucun vaisseau fait de voile seul. */
	@GameTest(environment = WEAPONS, maxTicks = 120)
	public void splitRingLeavesNoVeilShip(GameTestHelper helper) {
		ShipBlockStorage storage = new ShipBlockStorage();
		for (int x = 0; x < 5; x++) {
			for (int y = 0; y < 5; y++) {
				if (x == 0 || x == 4 || y == 0 || y == 4) {
					storage.setBlockState(new BlockPos(x, y, 0), ModBlocks.FORCE_FIELD_FRAME.defaultBlockState());
				}
			}
		}
		storage.setBlockState(new BlockPos(0, 0, 1), ModBlocks.BATTERY.defaultBlockState());
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(1, 1, 3));
		TopologyTests.hosted(helper, ship, new BlockPos(0, 0, 1), BatteryBlockEntity.class).setStored(BlockDefinitions.BATTERY.capacityMWh());
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertValueEqual(veil(ship), 9, "voile à bord"))
			.thenExecute(() -> {
				ship.setBlockState(new BlockPos(2, 0, 0), Blocks.AIR.defaultBlockState());
				ship.setBlockState(new BlockPos(2, 4, 0), Blocks.AIR.defaultBlockState());
			})
			.thenExecuteAfter(40, () -> {
				List<ShipEntity> pieces = new ArrayList<>(TopologyTests.children(helper, ship));
				pieces.add(ship);
				int blocks = 0;
				for (ShipEntity piece : pieces) {
					helper.assertValueEqual(veil(piece), 0, "voile d'un morceau");
					blocks += piece.getStorage().blockCount();
				}
				helper.assertValueEqual(pieces.size(), 2, "morceaux");
				helper.assertValueEqual(blocks, 15, "blocs gardés");
				pieces.forEach(Entity::discard);
			})
			.thenSucceed();
	}

	/** Dans le monde, couper son cadre n'éteint pas celui qu'un autre joueur a posé contre lui. */
	@GameTest(environment = WEAPONS, maxTicks = 100)
	public void switchStopsAtAnotherOwner(GameTestHelper helper) {
		room(helper);
		BlockPos mine = new BlockPos(3, 5, 5), same = new BlockPos(2, 5, 5), theirs = new BlockPos(4, 5, 5);
		UUID owner = UUID.randomUUID();
		helper.getBlockEntity(mine, ForceFieldFrameBlockEntity.class).setPlacer(owner);
		helper.getBlockEntity(same, ForceFieldFrameBlockEntity.class).setPlacer(owner);
		helper.getBlockEntity(theirs, ForceFieldFrameBlockEntity.class).setPlacer(UUID.randomUUID());
		up(helper)
			.thenExecute(() -> helper.getBlockEntity(mine, ForceFieldFrameBlockEntity.class).setEnabled(false))
			.thenExecuteAfter(3, () -> {
				helper.assertFalse(helper.getBlockEntity(same, ForceFieldFrameBlockEntity.class).isEnabled(), "cadre du même joueur");
				helper.assertTrue(helper.getBlockEntity(theirs, ForceFieldFrameBlockEntity.class).isEnabled(), "cadre d'un autre joueur");
			})
			.thenSucceed();
	}
}
