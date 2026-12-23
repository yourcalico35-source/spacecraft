package com.spacecraft.test;

import com.spacecraft.SpaceCraft;
import com.spacecraft.content.block.ship.ThrusterType;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.content.blockentity.life.GasTankBlockEntity;
import com.spacecraft.content.blockentity.mech.WheelSuspensionBlockEntity;
import com.spacecraft.content.blockentity.ship.ThrusterBlockEntity;
import com.spacecraft.content.item.ToolTarget;
import com.spacecraft.content.menu.BlockConfigMenu;
import com.spacecraft.grid.BlockGrid;
import com.spacecraft.grid.GridContext;
import com.spacecraft.logic.ActionArg;
import com.spacecraft.logic.ActionService;
import com.spacecraft.logic.ActionSlot;
import com.spacecraft.logic.ActionTarget;
import com.spacecraft.logic.Agent;
import com.spacecraft.logic.PropertyRegistry;
import com.spacecraft.logic.RateLimits;
import com.spacecraft.logic.config.BlockConfigService;
import com.spacecraft.logic.config.SettingsCopyService;
import com.spacecraft.logic.terminal.ConstructView;
import com.spacecraft.logic.terminal.GridSlots;
import com.spacecraft.logic.terminal.TerminalEntry;
import com.spacecraft.logic.terminal.TerminalService;
import com.spacecraft.network.ShipSync;
import com.spacecraft.network.payload.BlockSettingsPayload;
import com.spacecraft.network.payload.ShipInteractPayload;
import com.spacecraft.network.payload.ShipThrusterMutesPayload;
import com.spacecraft.network.payload.TerminalEditPayload;
import com.spacecraft.network.payload.TerminalPowerPayload;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.assembly.ShipAssembler;
import com.spacecraft.ship.assembly.ShipDisassembler;
import com.spacecraft.ship.assembly.ShipOperationResult;
import com.spacecraft.ship.control.PilotInput;
import com.spacecraft.ship.control.ShipController;
import com.spacecraft.ship.interact.ShipInteractionRules;
import com.spacecraft.ship.interact.ShipInteractionService;
import com.spacecraft.ship.wheel.WheelSize;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.OptionalDouble;
import java.util.UUID;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.gametest.framework.GameTestSequence;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.storage.TagValueInput;
import net.minecraft.world.phys.Vec3;

/**
 * Limite de puissance des propulseurs (2026-12-22, {@link ThrusterBlockEntity#powerLimit}) : poussée, électricité et hydrogène à la
 * mesure de la limite, comparés sur trois vaisseaux identiques à 100, 50 et 0 % ; à 0 %, muet et sans flamme qui brûle ; propulseurs
 * bridés envoyés aux clients ; sauvegarde, conversions ; actions, propriété, « Appliquer à tous », terminal de grille, clic à bord.
 *
 * <p>Vaisseau d'essai : celui de {@link ThrusterEffectsGameTests}. Dans le monde : une barre de blindage et, contre elle, quatre
 * ioniques, un hydrogène et une batterie, en une seule grille.
 */
public class ThrusterPowerGameTests {
	private static final String VACUUM = "spacecraft-test:thruster_vacuum";
	private static final PilotInput FORWARD = new PilotInput(0, 0, 1, 0, 0, 0);
	/** Limites des trois vaisseaux comparés, empilés avec un bloc d'écart. */
	private static final int[] COMPARED = {100, 50, 0};
	/** Plein du réservoir des vaisseaux comparés (L). */
	private static final double LITRES = 1_000.0;
	/** Écart relatif toléré entre une mesure à 50 % et la moitié de celle à 100 %. */
	private static final double TOLERANCE = 1.0e-6;
	private static final List<BlockPos> SHIP_THRUSTERS = List.of(ThrusterEffectsGameTests.ION_BACK, ThrusterEffectsGameTests.ION_DOWN,
		ThrusterEffectsGameTests.HYDROGEN, ThrusterEffectsGameTests.ATMOSPHERIC);
	/** Les six blocs. */
	private static final List<Block> THRUSTERS = List.of(ModBlocks.ATMOSPHERIC_THRUSTER, ModBlocks.LARGE_ATMOSPHERIC_THRUSTER, ModBlocks.ION_THRUSTER,
		ModBlocks.LARGE_ION_THRUSTER, ModBlocks.HYDROGEN_THRUSTER, ModBlocks.LARGE_HYDROGEN_THRUSTER);

	/** Rangée du monde contre la barre (y = 2, z = 3) : ioniques, hydrogène, batterie. */
	private static final List<BlockPos> IONS = List.of(new BlockPos(1, 2, 4), new BlockPos(2, 2, 4), new BlockPos(3, 2, 4), new BlockPos(4, 2, 4));
	private static final BlockPos ROW_HYDROGEN = new BlockPos(5, 2, 4);
	private static final BlockPos ROW_BATTERY = new BlockPos(6, 2, 4);
	private static final BlockPos PLAYER = new BlockPos(3, 2, 1);

	// --- Aides -------------------------------------------------------------------------------------------------------

	private static ThrusterBlockEntity onShip(ShipEntity ship, BlockPos local) {
		return ThrusterEffectsGameTests.hosted(ship, local, ThrusterBlockEntity.class);
	}

	private static ThrusterBlockEntity inWorld(GameTestHelper helper, BlockPos pos) {
		return helper.getBlockEntity(pos, ThrusterBlockEntity.class);
	}

	private static boolean muted(ShipEntity ship, BlockPos local) {
		return Arrays.binarySearch(ship.control().thrusterMutes(), local.asLong()) >= 0;
	}

	private static void assertHalf(GameTestHelper helper, double full, double half, String what) {
		helper.assertTrue(full > 0.0, what + " à 100 % : " + full);
		helper.assertTrue(Math.abs(half - 0.5 * full) <= TOLERANCE * full, what + " : " + half + " à 50 %, " + full + " à 100 %");
	}

	private static ServerPlayer player(GameTestHelper helper, BlockPos feet, String prefix) {
		ServerPlayer player = ConstructionTests.player(helper, GameType.SURVIVAL, feet, prefix + "-" + UUID.randomUUID().toString().substring(0, 6));
		TestCleanups.always(helper, () -> {
			SettingsCopyService.forget(player);
			player.closeContainer();
			ConstructionTests.remove(helper, player);
		});
		return player;
	}

	/** Pose la rangée du monde ; la séquence rendue commence quand elle forme une seule grille. */
	private static GameTestSequence row(GameTestHelper helper) {
		for (int x = 1; x <= 6; x++) {
			helper.setBlock(new BlockPos(x, 2, 3), DockingTests.armor());
		}
		for (BlockPos pos : IONS) {
			helper.setBlock(pos, FootprintThrusters.state(ModBlocks.ION_THRUSTER, Direction.SOUTH));
		}
		helper.setBlock(ROW_HYDROGEN, FootprintThrusters.state(ModBlocks.HYDROGEN_THRUSTER, Direction.SOUTH));
		helper.setBlock(ROW_BATTERY, ModBlocks.BATTERY);
		List<BlockPos> all = new ArrayList<>(IONS);
		all.addAll(List.of(ROW_HYDROGEN, ROW_BATTERY));
		return helper.startSequence().thenWaitUntil(() -> {
			BlockGrid grid = null;
			for (BlockPos pos : all) {
				GridContext context = helper.getBlockEntity(pos, SEBlockEntity.class).gridContext();
				helper.assertTrue(context != null && (grid == null || context.grid() == grid), "bloc en " + pos + " pas encore dans la grille des autres");
				grid = context.grid();
			}
		});
	}

	private static List<Integer> limits(GameTestHelper helper) {
		return IONS.stream().map(pos -> inWorld(helper, pos).powerLimitPct()).toList();
	}

	// --- Vol ---------------------------------------------------------------------------------------------------------

	/**
	 * Trois vaisseaux identiques, seuls les propulseurs à hydrogène ({@code hydrogen}) ou seuls les électriques en marche, réglés à 100,
	 * 50 et 0 %, reçoivent la même commande « avant » entière pendant quatre ticks, dans le vide (aucune traînée). À 50 % : moitié de la
	 * poussée disponible, de la commande et de la demande de chaque propulseur, de la vitesse et de la consommation (batterie : ce que
	 * le vaisseau à 0 % consomme sans pousser est déduit). À 0 % : ni poussée, ni vitesse, ni consommation, et tous muets.
	 */
	private static void compare(GameTestHelper helper, boolean hydrogen) {
		List<ShipEntity> ships = new ArrayList<>();
		List<BlockPos> running = SHIP_THRUSTERS.stream().filter(local -> local.equals(ThrusterEffectsGameTests.HYDROGEN) == hydrogen).toList();
		for (int i = 0; i < COMPARED.length; i++) {
			ShipEntity ship = ThrusterEffectsGameTests.spawn(helper, ThrusterEffectsGameTests.FREE.above(5 * i), LITRES);
			for (BlockPos local : SHIP_THRUSTERS) {
				onShip(ship, local).setPowerLimitPct(COMPARED[i]);
				onShip(ship, local).setEnabled(running.contains(local));
			}
			ships.add(ship);
		}
		TestCleanups.always(helper, () -> ships.forEach(ShipEntity::discard));
		double[] stored = new double[COMPARED.length];
		double[] speed = new double[COMPARED.length];
		helper.startSequence()
			.thenIdle(2)
			.thenExecute(() -> {
				double[][] thrust = new double[COMPARED.length][];
				for (int i = 0; i < COMPARED.length; i++) {
					thrust[i] = ShipController.flightModel(ships.get(i)).maxThrust();
					stored[i] = battery(ships.get(i)).stored();
				}
				assertHalf(helper, thrust[0][Direction.NORTH.ordinal()], thrust[1][Direction.NORTH.ordinal()], "poussée disponible vers l'avant");
				helper.assertTrue(Arrays.stream(thrust[2]).allMatch(value -> value == 0.0), "aucune poussée disponible à 0 % : " + Arrays.toString(thrust[2]));
			})
			.thenExecuteFor(4, () -> ships.forEach(ship -> ship.applyPilotInput(FORWARD, false)))
			.thenExecute(() -> {
				for (BlockPos local : running) {
					ThrusterBlockEntity full = onShip(ships.get(0), local);
					ThrusterBlockEntity half = onShip(ships.get(1), local);
					ThrusterBlockEntity none = onShip(ships.get(2), local);
					if (local.equals(ThrusterEffectsGameTests.ION_DOWN)) {
						continue;
					}
					helper.assertValueEqual(full.command(), 1.0, "commande à 100 % en " + local);
					helper.assertValueEqual(half.command(), 0.5, "commande à 50 % en " + local);
					helper.assertValueEqual(none.command(), 0.0, "commande à 0 % en " + local);
					helper.assertValueEqual(half.demand(), 0.5 * full.demand(), "demande électrique à 50 % en " + local);
					helper.assertValueEqual(none.demand(), 0.0, "demande électrique à 0 % en " + local);
					helper.assertValueEqual(PropertyRegistry.read(half, "thrust"), OptionalDouble.of(0.5), "propriété thrust en " + local);
				}
				helper.assertValueEqual(ships.get(0).control().powerFactor(), 1.0, "batterie suffisante à 100 %");
				ships.forEach(ship -> ship.applyPilotInput(PilotInput.ZERO, false));
			})
			// Chaque commande est débitée au tick qui la suit : mesures une fois tout consommé.
			.thenIdle(4)
			.thenExecute(() -> {
				double[] used = new double[COMPARED.length];
				double[] burnt = new double[COMPARED.length];
				for (int i = 0; i < COMPARED.length; i++) {
					ShipEntity ship = ships.get(i);
					helper.assertValueEqual(ship.getCollisionBody().lastContactCount(), 0, "vol libre, sans contact");
					speed[i] = -ship.getVelocity().z();
					used[i] = stored[i] - battery(ship).stored();
					burnt[i] = LITRES - ThrusterEffectsGameTests.hosted(ship, ThrusterEffectsGameTests.TANK, GasTankBlockEntity.class).litres();
				}
				assertHalf(helper, speed[0], speed[1], "vitesse prise");
				helper.assertValueEqual(ships.get(2).getVelocity().length(), 0.0, "vitesse à 0 %");
				if (hydrogen) {
					assertHalf(helper, burnt[0], burnt[1], "hydrogène brûlé");
				} else {
					assertHalf(helper, used[0] - used[2], used[1] - used[2], "électricité des propulseurs");
				}
				helper.assertValueEqual(burnt[2], 0.0, "hydrogène brûlé à 0 %");
			})
			.thenWaitUntil(() -> {
				for (BlockPos local : running) {
					helper.assertTrue(muted(ships.get(2), local), "réglé à 0 % : muet en " + local);
					helper.assertFalse(muted(ships.get(1), local) || muted(ships.get(0), local), "réglé à 50 ou 100 % : pas muet en " + local);
				}
			})
			.thenSucceed();
	}

	private static BatteryBlockEntity battery(ShipEntity ship) {
		return ThrusterEffectsGameTests.hosted(ship, ThrusterEffectsGameTests.BATTERY, BatteryBlockEntity.class);
	}

	@GameTest(environment = VACUUM, maxTicks = 60)
	public void electricThrustAndUseFollowTheLimit(GameTestHelper helper) {
		compare(helper, false);
	}

	@GameTest(environment = VACUUM, maxTicks = 60)
	public void hydrogenThrustAndUseFollowTheLimit(GameTestHelper helper) {
		compare(helper, true);
	}

	/**
	 * Un propulseur bridé ne freine pas les autres de son groupe : deux propulseurs vers l'avant, l'ionique à 20 % ; la commande du
	 * groupe reste entière, l'hydrogène donne toute sa poussée, et la poussée disponible est la somme des parts.
	 */
	@GameTest(environment = VACUUM, maxTicks = 40)
	public void limitedThrusterLeavesItsGroupAlone(GameTestHelper helper) {
		ShipEntity ship = ThrusterEffectsGameTests.spawn(helper, ThrusterEffectsGameTests.FREE, LITRES);
		TestCleanups.always(helper, ship::discard);
		ThrusterBlockEntity ion = onShip(ship, ThrusterEffectsGameTests.ION_BACK);
		ThrusterBlockEntity burner = onShip(ship, ThrusterEffectsGameTests.HYDROGEN);
		ion.setPowerLimitPct(20);
		helper.startSequence()
			.thenIdle(2)
			.thenExecute(() -> {
				double wanted = 0.2 * ion.definition().maxThrustN() + burner.definition().maxThrustN();
				double thrust = ShipController.flightModel(ship).maxThrust()[Direction.NORTH.ordinal()];
				helper.assertTrue(Math.abs(thrust - wanted) <= TOLERANCE * wanted, "poussée du groupe : " + thrust + " N, attendu " + wanted);
			})
			.thenExecuteFor(3, () -> ship.applyPilotInput(FORWARD, false))
			.thenExecute(() -> {
				helper.assertValueEqual(burner.command(), 1.0, "l'hydrogène à 100 % donne tout");
				helper.assertValueEqual(ion.command(), 0.2, "l'ionique à 20 %");
			})
			.thenSucceed();
	}

	// --- Muets, bridés et flammes --------------------------------------------------------------------------------------

	/**
	 * Limites envoyées aux joueurs : un propulseur bridé est dans la liste des bridés, à sa valeur ; à 0 %, dans celle des muets ; de
	 * retour à 100 %, dans aucune, et rien n'est envoyé au début du suivi.
	 */
	@GameTest(environment = TopologyTests.NO_GRAVITY, maxTicks = 100)
	public void limitsAreSentWithTheMutes(GameTestHelper helper) {
		ShipEntity ship = ThrusterEffectsGameTests.spawn(helper, ThrusterEffectsGameTests.FREE, LITRES);
		TestCleanups.always(helper, ship::discard);
		PilotInput nudge = new PilotInput(0, 0.01F, 0, 0, 0, 0);
		helper.onEachTick(() -> ship.applyPilotInput(nudge, false));
		ThrusterBlockEntity ion = onShip(ship, ThrusterEffectsGameTests.ION_BACK);
		ThrusterBlockEntity atmospheric = onShip(ship, ThrusterEffectsGameTests.ATMOSPHERIC);
		helper.startSequence()
			.thenIdle(12)
			.thenExecute(() -> {
				helper.assertTrue(ShipSync.mutesPayload(ship) == null, "tous à 100 % : rien à envoyer");
				ion.setPowerLimitPct(30);
				atmospheric.setPowerLimitPct(0);
			})
			.thenIdle(ShipController.MUTES_INTERVAL_TICKS + 1)
			.thenExecute(() -> {
				ShipThrusterMutesPayload sent = ShipSync.mutesPayload(ship);
				helper.assertTrue(sent != null && sent.valid(), "listes envoyées");
				helper.assertTrue(Arrays.equals(sent.positions(), new long[] {ThrusterEffectsGameTests.ATMOSPHERIC.asLong()}), "muets : "
					+ Arrays.toString(sent.positions()));
				helper.assertTrue(sent.limits().size() == 1 && sent.limits().get(ThrusterEffectsGameTests.ION_BACK.asLong()) == 30, "bridés : " + sent.limits());
				ion.setPowerLimitPct(31);
				atmospheric.setPowerLimitPct(100);
			})
			.thenIdle(ShipController.MUTES_INTERVAL_TICKS + 1)
			.thenExecute(() -> {
				ShipThrusterMutesPayload sent = ShipSync.mutesPayload(ship);
				helper.assertTrue(sent != null && sent.positions().length == 0 && sent.limits().get(ThrusterEffectsGameTests.ION_BACK.asLong()) == 31,
					"une limite changée est renvoyée, sans muet");
				ion.setPowerLimitPct(100);
			})
			.thenIdle(ShipController.MUTES_INTERVAL_TICKS + 1)
			.thenExecute(() -> helper.assertTrue(ShipSync.mutesPayload(ship) == null, "de retour à 100 % : plus rien à envoyer"))
			.thenSucceed();
	}

	/**
	 * Dégâts des flammes d'un petit hydrogène poussé à fond contre le mur de la zone : à 0 %, rien ne brûle ; à 25 %, la pierre à une
	 * case d'air brûle, pas celle d'une case plus loin, hors de la flamme raccourcie ; à 100 %, celle-ci brûle.
	 */
	@GameTest(environment = ThrusterDamageGameTests.DAMAGE, maxTicks = 200)
	public void flameDamageFollowsTheLimit(GameTestHelper helper) {
		ThrusterDamageGameTests.Layout layout = new ThrusterDamageGameTests.Layout(ModBlocks.HYDROGEN_THRUSTER, 1);
		ThrusterDamageGameTests.Rig rig = ThrusterDamageGameTests.rig(helper, layout, 3, 1);
		TestCleanups.always(helper, rig::discard);
		double quarter = ThrusterDamageGameTests.expectedDanger(layout, 0.25);
		helper.assertTrue(quarter > 1.0 && quarter < 2.0 && ThrusterDamageGameTests.expectedDanger(layout, 1.0) > 2.0,
			"zone dangereuse à 25 % : " + quarter);
		BlockPos near = rig.world(layout.ahead(1));
		BlockPos far = rig.world(layout.ahead(2));
		helper.setBlock(near, Blocks.STONE);
		helper.setBlock(far, Blocks.STONE);
		rig.thruster().setPowerLimitPct(0);
		helper.onEachTick(rig::tick);
		helper.startSequence()
			.thenIdle(30)
			.thenExecute(() -> {
				helper.assertTrue(ShipController.flameMuted(rig.thruster()), "réglé à 0 % : muet");
				helper.assertValueEqual(ThrusterDamageGameTests.points(helper, near), 0.0F, "pierre proche à 0 %");
				rig.thruster().setPowerLimitPct(25);
			})
			.thenWaitUntil(() -> helper.assertTrue(ThrusterDamageGameTests.points(helper, near) > 0.0F, "pierre proche à 25 % ; " + rig.describe()))
			.thenExecute(() -> helper.setBlock(near, Blocks.AIR))
			.thenIdle(30)
			.thenExecute(() -> {
				helper.assertValueEqual(ThrusterDamageGameTests.points(helper, far), 0.0F, "pierre lointaine à 25 %");
				rig.thruster().setPowerLimitPct(100);
			})
			.thenWaitUntil(() -> helper.assertTrue(ThrusterDamageGameTests.points(helper, far) > 0.0F, "pierre lointaine à 100 % ; " + rig.describe()))
			.thenExecute(rig::assertStill)
			.thenSucceed();
	}

	// --- Sauvegarde et conversions ---------------------------------------------------------------------------------------

	/**
	 * Les six blocs : 100 % à la pose et rien d'écrit ; une autre limite est écrite et relue ; une ancienne sauvegarde (sans la clé) vaut
	 * 100 % ; une valeur hors bornes est ramenée.
	 */
	@GameTest(maxTicks = 20)
	public void limitIsSavedAndClamped(GameTestHelper helper) {
		BlockPos pos = new BlockPos(3, 2, 2);
		for (Block block : THRUSTERS) {
			helper.setBlock(pos, FootprintThrusters.state(block, Direction.SOUTH));
			ThrusterBlockEntity thruster = inWorld(helper, pos);
			String name = block.getName().getString();
			helper.assertValueEqual(thruster.powerLimitPct(), 100, name + " : à la pose");
			CompoundTag old = thruster.saveCustomOnly(helper.getLevel().registryAccess());
			helper.assertFalse(old.contains("power_limit"), name + " : rien d'écrit à 100 %");
			helper.assertTrue(thruster.setPowerLimitPct(40), name + " : 40 %");
			CompoundTag saved = thruster.saveCustomOnly(helper.getLevel().registryAccess());
			helper.assertValueEqual(saved.getIntOr("power_limit", -1), 40, name + " : limite écrite");
			load(helper, thruster, old);
			helper.assertValueEqual(thruster.powerLimitPct(), 100, name + " : ancienne sauvegarde");
			load(helper, thruster, saved);
			helper.assertValueEqual(thruster.powerLimitPct(), 40, name + " : relue");
			saved.putInt("power_limit", 250);
			load(helper, thruster, saved);
			helper.assertValueEqual(thruster.powerLimitPct(), 100, name + " : trop haute");
			saved.putInt("power_limit", -5);
			load(helper, thruster, saved);
			helper.assertValueEqual(thruster.powerLimitPct(), 0, name + " : négative");
			helper.assertTrue(thruster.setPowerLimitPct(130) && thruster.powerLimitPct() == 100 && !thruster.setPowerLimitPct(100),
				name + " : réglage borné");
			helper.setBlock(pos, Blocks.AIR);
		}
		helper.succeed();
	}

	private static void load(GameTestHelper helper, ThrusterBlockEntity thruster, CompoundTag data) {
		try (ProblemReporter.ScopedCollector reporter = new ProblemReporter.ScopedCollector(SpaceCraft.LOGGER)) {
			thruster.loadCustomOnly(TagValueInput.create(reporter, helper.getLevel().registryAccess(), data));
		}
	}

	/** Grille du monde assemblée en vaisseau, puis désassemblée : la limite suit le bloc. */
	@GameTest(environment = TopologyTests.NO_GRAVITY, maxTicks = 20)
	public void limitSurvivesConversions(GameTestHelper helper) {
		for (int x = 2; x <= 4; x++) {
			helper.setBlock(new BlockPos(x, 2, 4), ModBlocks.LIGHT_ARMOR_BLOCK);
		}
		BlockPos pos = new BlockPos(3, 3, 4);
		helper.setBlock(pos, FootprintThrusters.state(ModBlocks.ION_THRUSTER, Direction.UP));
		inWorld(helper, pos).setPowerLimitPct(35);
		ShipOperationResult result = ShipAssembler.assemble(helper.getLevel(), helper.absolutePos(new BlockPos(3, 2, 4)));
		helper.assertTrue(result.success(), "assemblage refusé : " + result.message().getString());
		ShipEntity ship = result.ship();
		helper.assertValueEqual(onShip(ship, PressureTests.local(helper, ship, pos)).powerLimitPct(), 35, "à bord");
		ShipOperationResult back = ShipDisassembler.disassemble(ship);
		helper.assertTrue(back.success(), "désassemblage refusé : " + back.message().getString());
		helper.assertValueEqual(inWorld(helper, pos).powerLimitPct(), 35, "de retour dans le monde");
		helper.succeed();
	}

	// --- Logique et réglages -----------------------------------------------------------------------------------------------

	private static ActionService.Result act(SEBlockEntity source, ThrusterBlockEntity target, String action, ActionArg arg) {
		return ActionService.perform(source.gridContext(), new Agent.BlockAgent(source), new ActionSlot(new ActionTarget.BlockRef(target.blockId()), action,
			arg));
	}

	/** Actions {@code thrust_limit_inc}, {@code thrust_limit_dec} (pas de 10, bornés) et {@code set_thrust_limit} (0 à 100), propriété {@code thrust_limit} (0 à 1). */
	@GameTest(maxTicks = 60)
	public void actionsAndProperty(GameTestHelper helper) {
		row(helper).thenExecute(() -> {
			SEBlockEntity source = helper.getBlockEntity(ROW_BATTERY, SEBlockEntity.class);
			ThrusterBlockEntity thruster = inWorld(helper, IONS.getFirst());
			helper.assertValueEqual(act(source, thruster, "thrust_limit_inc", ActionArg.NONE), ActionService.Result.NO_EFFECT, "déjà à 100 %");
			helper.assertValueEqual(act(source, thruster, "thrust_limit_dec", ActionArg.NONE), ActionService.Result.OK, "thrust_limit_dec");
			helper.assertValueEqual(thruster.powerLimitPct(), 90, "100 − 10");
			helper.assertValueEqual(act(source, thruster, "set_thrust_limit", new ActionArg.Num(5.0)), ActionService.Result.OK, "set_thrust_limit 5");
			helper.assertValueEqual(PropertyRegistry.read(thruster, "thrust_limit"), OptionalDouble.of(0.05), "propriété thrust_limit");
			helper.assertValueEqual(act(source, thruster, "thrust_limit_dec", ActionArg.NONE), ActionService.Result.OK, "thrust_limit_dec, borné");
			helper.assertValueEqual(thruster.powerLimitPct(), 0, "borné à 0 %");
			helper.assertValueEqual(act(source, thruster, "thrust_limit_dec", ActionArg.NONE), ActionService.Result.NO_EFFECT, "déjà à 0 %");
			helper.assertValueEqual(act(source, thruster, "thrust_limit_inc", ActionArg.NONE), ActionService.Result.OK, "thrust_limit_inc");
			helper.assertValueEqual(thruster.powerLimitPct(), 10, "0 + 10");
			helper.assertValueEqual(act(source, thruster, "set_thrust_limit", new ActionArg.Num(101.0)), ActionService.Result.BAD_ARG, "set_thrust_limit hors bornes");
			helper.assertValueEqual(thruster.powerLimitPct(), 10, "inchangé");
			helper.assertValueEqual(limits(helper), List.of(10, 100, 100, 100), "les autres propulseurs");
		}).thenSucceed();
	}

	/** Groupe mixte : les actions de puissance des roues ne touchent pas les propulseurs, celles des propulseurs pas les roues. */
	@GameTest(maxTicks = 60)
	public void mixedGroupKeepsActionsApart(GameTestHelper helper) {
		BlockPos wheelPos = new BlockPos(7, 2, 3);
		helper.setBlock(wheelPos, WheelContentGameTests.wheel(WheelSize.SMALL, Direction.WEST));
		row(helper).thenWaitUntil(() -> helper.assertTrue(helper.getBlockEntity(wheelPos, WheelSuspensionBlockEntity.class).gridContext() != null
			&& helper.getBlockEntity(wheelPos, WheelSuspensionBlockEntity.class).gridContext().grid()
				== helper.getBlockEntity(ROW_BATTERY, SEBlockEntity.class).gridContext().grid(), "roue pas encore dans la grille"))
			.thenExecute(() -> {
				SEBlockEntity source = helper.getBlockEntity(ROW_BATTERY, SEBlockEntity.class);
				ThrusterBlockEntity thruster = inWorld(helper, IONS.getFirst());
				WheelSuspensionBlockEntity wheel = helper.getBlockEntity(wheelPos, WheelSuspensionBlockEntity.class);
				int wheelPower = wheel.params().powerPct();
				thruster.addGroup("Propulsion");
				wheel.addGroup("Propulsion");
				helper.assertValueEqual(actGroup(source, "power_dec"), ActionService.Result.OK, "action des roues");
				helper.assertValueEqual(wheel.params().powerPct(), wheelPower - 5, "roue bridée");
				helper.assertValueEqual(thruster.powerLimitPct(), 100, "propulseur inchangé");
				helper.assertValueEqual(actGroup(source, "thrust_limit_dec"), ActionService.Result.OK, "action des propulseurs");
				helper.assertValueEqual(wheel.params().powerPct(), wheelPower - 5, "roue inchangée");
				helper.assertValueEqual(thruster.powerLimitPct(), 90, "propulseur bridé");
			}).thenSucceed();
	}

	private static ActionService.Result actGroup(SEBlockEntity source, String action) {
		return ActionService.perform(source.gridContext(), new Agent.BlockAgent(source), new ActionSlot(new ActionTarget.GroupRef("Propulsion"), action,
			ActionArg.NONE));
	}

	/** « Appliquer à tous » : la limite va aux ioniques de la grille, pas à l'hydrogène ; « Copier » et « Coller » la reprennent. */
	@GameTest(maxTicks = 60)
	public void applyAllAndPasteCarryTheLimit(GameTestHelper helper) {
		ServerPlayer player = player(helper, PLAYER, "puissance");
		row(helper).thenExecute(() -> {
			ThrusterBlockEntity source = inWorld(helper, IONS.getFirst());
			source.setPowerLimitPct(43);
			helper.assertTrue(BlockConfigService.open(player, source.gridContext(), source.gridPos()), "configuration du propulseur");
			SettingsCopyService.Result applied = settings(player, BlockSettingsPayload.Op.APPLY_ALL);
			helper.assertTrue(applied.outcome() == SettingsCopyService.Outcome.DONE && applied.changed() == 3, "trois ioniques changés : " + applied);
			helper.assertValueEqual(limits(helper), List.of(43, 43, 43, 43), "ioniques, au pas de 1");
			helper.assertValueEqual(inWorld(helper, ROW_HYDROGEN).powerLimitPct(), 100, "hydrogène");
			settings(player, BlockSettingsPayload.Op.COPY);
			ThrusterBlockEntity target = inWorld(helper, IONS.getLast());
			target.setPowerLimitPct(75);
			helper.assertTrue(BlockConfigService.open(player, target.gridContext(), target.gridPos()), "configuration de la cible");
			SettingsCopyService.Result pasted = settings(player, BlockSettingsPayload.Op.PASTE);
			helper.assertTrue(pasted.changed() == 1 && target.powerLimitPct() == 43, "collé : " + pasted + ", " + target.powerLimitPct() + " %");
		}).thenSucceed();
	}

	private static SettingsCopyService.Result settings(ServerPlayer player, BlockSettingsPayload.Op op) {
		RateLimits.forget(player);
		return SettingsCopyService.onSettings(player, new BlockSettingsPayload(player.containerMenu.containerId, op));
	}

	/**
	 * Clic droit à bord, mains vides, debout ou accroupi : la configuration du propulseur s'ouvre, comme dans le monde ; un bloc en main
	 * se pose toujours contre lui.
	 */
	@GameTest(environment = TopologyTests.NO_GRAVITY, maxTicks = 20)
	public void emptyHandsConfigureOnBoard(GameTestHelper helper) {
		ShipEntity ship = ThrusterEffectsGameTests.spawn(helper, ThrusterEffectsGameTests.FREE, LITRES);
		TestCleanups.always(helper, ship::discard);
		BlockPos local = ThrusterEffectsGameTests.ION_BACK;
		ServerPlayer player = player(helper, ThrusterEffectsGameTests.FREE.offset(local.getX() + 2, 0, local.getZ()), "bord");
		for (BlockPos block : List.of(local, ThrusterEffectsGameTests.GYROSCOPE)) {
			for (boolean sneaking : new boolean[] {false, true}) {
				String what = ship.getBlockState(block) + ", accroupi " + sneaking;
				player.setShiftKeyDown(sneaking);
				helper.assertValueEqual(ShipInteractionRules.decide(player, ship.getBlockState(block)).use(), ShipInteractionRules.Use.USE_BLOCK,
					"mains vides, " + what);
				ShipInteractionService.handle(player, ShipInteractGameTests.action(ship, block, Direction.EAST, ShipInteractPayload.Action.USE));
				helper.assertTrue(player.containerMenu instanceof BlockConfigMenu, "configuration ouverte, " + what + " : " + player.containerMenu);
				player.closeContainer();
				RateLimits.forget(player);
			}
		}
		helper.assertValueEqual(ShipInteractionRules.decide(player, ModBlocks.MERGE_BLOCK.defaultBlockState()).use(),
			ShipInteractionRules.Use.USE_BLOCK, "bloc de fusion");
		player.setShiftKeyDown(false);
		player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModBlocks.LIGHT_ARMOR_BLOCK));
		helper.assertValueEqual(ShipInteractionRules.decide(player, ship.getBlockState(local)).use(), ShipInteractionRules.Use.PLACE, "bloc en main");
		helper.succeed();
	}

	// --- Terminal de grille --------------------------------------------------------------------------------------------------

	private static int openTerminal(GameTestHelper helper, ServerPlayer player) {
		BlockPos at = helper.absolutePos(IONS.getFirst());
		RateLimits.forget(player);
		helper.assertTrue(TerminalService.open(player, new ToolTarget.World(at, Direction.UP, Vec3.atCenterOf(at))), "terminal ouvert");
		return player.containerMenu.containerId;
	}

	private static TerminalService.BatchResult power(ServerPlayer player, int containerId, boolean relative, int percent, List<Long> blockIds) {
		return TerminalService.onPower(player, new TerminalPowerPayload(containerId, blockIds, relative, percent));
	}

	/**
	 * Réglage en lot depuis le terminal : même valeur pour tous, ou écart ajouté à celle de chacun dans ses bornes (un identifiant en
	 * double compte une fois) ; un bloc qui n'est pas un propulseur est refusé, un bloc inconnu compté absent. Un autre menu, une valeur
	 * hors bornes ou un lot vide ne changent rien. Un lot prend un jeton de débit. La limite est dans la ligne du terminal.
	 */
	@GameTest(environment = TopologyTests.NO_GRAVITY, maxTicks = 60)
	public void terminalSetsManyAtOnce(GameTestHelper helper) {
		ServerPlayer player = player(helper, PLAYER, "lot");
		row(helper).thenExecute(() -> {
			SEBlockEntity battery = helper.getBlockEntity(ROW_BATTERY, SEBlockEntity.class);
			List<Long> ions = IONS.stream().map(pos -> inWorld(helper, pos).blockId()).toList();
			int id = openTerminal(helper, player);
			helper.assertValueEqual(power(player, id + 1, false, 50, ions).outcome(), TerminalService.Outcome.NO_MENU, "autre menu");
			for (int percent : new int[] {-1, 101}) {
				helper.assertValueEqual(power(player, id, false, percent, ions).outcome(), TerminalService.Outcome.REFUSED, "valeur " + percent);
			}
			helper.assertValueEqual(power(player, id, true, Integer.MIN_VALUE, ions).outcome(), TerminalService.Outcome.REFUSED, "écart hors bornes");
			helper.assertValueEqual(power(player, id, false, 50, List.of()).outcome(), TerminalService.Outcome.REFUSED, "aucun bloc");
			helper.assertValueEqual(limits(helper), List.of(100, 100, 100, 100), "rien de changé");

			List<Long> mixed = new ArrayList<>(ions.subList(0, 2));
			mixed.addAll(List.of(battery.blockId(), 0x5EEDL));
			TerminalService.BatchResult set = power(player, id, false, 45, mixed);
			helper.assertValueEqual(set, new TerminalService.BatchResult(TerminalService.Outcome.CHANGED, 2, 0, 1, 0, 1),
				"deux propulseurs, une batterie, un inconnu");
			helper.assertValueEqual(limits(helper), List.of(45, 45, 100, 100), "même valeur pour les deux");
			inWorld(helper, IONS.get(1)).setPowerLimitPct(5);

			TerminalService.BatchResult less = power(player, id, true, -10, List.of(ions.get(0), ions.get(1), ions.get(2), ions.get(0)));
			helper.assertValueEqual(less.changed(), 3, "écart de −10 : " + less);
			helper.assertValueEqual(limits(helper), List.of(35, 0, 90, 100), "chacun décalé une fois, borné à 0 %");
			TerminalService.BatchResult more = power(player, id, true, 10, ions);
			helper.assertTrue(more.changed() == 3 && more.unchanged() == 1, "écart de +10 : " + more);
			helper.assertValueEqual(limits(helper), List.of(45, 10, 100, 100), "borné à 100 %");

			// Un jeton par lot : dix par seconde pour ce joueur, réglages et groupes confondus.
			RateLimits.forget(player);
			for (int i = 1; i <= 10; i++) {
				helper.assertValueEqual(power(player, id, false, i, ions).outcome(), TerminalService.Outcome.CHANGED, "lot " + i);
			}
			helper.assertValueEqual(power(player, id, false, 50, ions).outcome(), TerminalService.Outcome.RATE_LIMITED, "onzième lot");
			helper.assertValueEqual(TerminalService.onEdit(player, new TerminalEditPayload(id, ions.getFirst(), TerminalEditPayload.TOGGLE, "")),
				TerminalService.Outcome.RATE_LIMITED, "même débit que les modifications simples");
			helper.assertValueEqual(limits(helper), List.of(10, 10, 10, 10), "lot refusé : rien de changé");

			for (TerminalEntry entry : ConstructView.snapshot(battery.gridContext(), null, null, new GridSlots()).entries()) {
				boolean thruster = entry.block() == ModBlocks.ION_THRUSTER || entry.block() == ModBlocks.HYDROGEN_THRUSTER;
				helper.assertValueEqual((int) entry.powerLimit(), !thruster ? -1 : ions.contains(entry.blockId()) ? 10 : 100, "ligne de "
					+ entry.block().getName().getString());
			}
		}).thenSucceed();
	}

	/** Protection active : le propulseur d'un autre joueur garde sa limite et est compté « interdit », sans arrêter le lot. */
	@GameTest(environment = TopologyTests.PROTECTION, maxTicks = 60)
	public void terminalSkipsForeignThrusters(GameTestHelper helper) {
		ServerPlayer owner = player(helper, PLAYER, "poseur");
		ServerPlayer stranger = player(helper, PLAYER.east(), "voisin");
		row(helper).thenExecute(() -> {
			for (int i = 0; i < IONS.size(); i++) {
				inWorld(helper, IONS.get(i)).setPlacer((i == 2 ? stranger : owner).getUUID());
			}
			int id = openTerminal(helper, owner);
			List<Long> ions = IONS.stream().map(pos -> inWorld(helper, pos).blockId()).toList();
			helper.assertValueEqual(power(owner, id, false, 60, ions), new TerminalService.BatchResult(TerminalService.Outcome.CHANGED, 3, 0, 0, 1, 0),
				"trois au joueur, un à autrui");
			helper.assertValueEqual(power(owner, id, true, -10, ions).denied(), 1, "écart : même refus");
			helper.assertValueEqual(limits(helper), List.of(50, 50, 100, 50), "celui d'autrui intact");
		}).thenSucceed();
	}

	/** Le facteur par famille de la pose ne porte pas la limite : elle voyage à part, par propulseur. */
	@GameTest(environment = VACUUM, maxTicks = 40)
	public void poseFactorsIgnoreTheLimit(GameTestHelper helper) {
		ShipEntity ship = ThrusterEffectsGameTests.spawn(helper, ThrusterEffectsGameTests.FREE, LITRES);
		TestCleanups.always(helper, ship::discard);
		onShip(ship, ThrusterEffectsGameTests.ION_BACK).setPowerLimitPct(10);
		helper.startSequence()
			.thenIdle(3)
			.thenExecute(() -> {
				var thrust = ship.control().thrustAt(helper.getLevel().getGameTime());
				helper.assertTrue(thrust != null && thrust.factor(ThrusterType.ION) == 255, "facteur ionique de la pose : " + thrust);
			})
			.thenSucceed();
	}
}
