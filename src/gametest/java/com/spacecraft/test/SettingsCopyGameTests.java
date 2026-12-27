package com.spacecraft.test;

import com.spacecraft.SpaceCraft;
import com.spacecraft.combat.TurretBlockEntity;
import com.spacecraft.combat.WeaponBlockEntity;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.block.door.HangarShutterBlock;
import com.spacecraft.content.block.mech.WheelSuspensionBlock;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.content.blockentity.BatteryBlockEntity.ChargeMode;
import com.spacecraft.content.blockentity.CargoContainerBlockEntity;
import com.spacecraft.content.blockentity.MachineBlockEntity;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.content.blockentity.TestFootprintBlockEntity;
import com.spacecraft.content.blockentity.door.HangarShutterBlockEntity;
import com.spacecraft.content.blockentity.door.SlidingDoorBlockEntity;
import com.spacecraft.content.blockentity.life.GasGeneratorBlockEntity;
import com.spacecraft.content.blockentity.life.MedicalRoomBlockEntity;
import com.spacecraft.content.blockentity.mech.WheelSuspensionBlockEntity;
import com.spacecraft.content.blockentity.power.ReactorBlockEntity;
import com.spacecraft.content.blockentity.ship.CameraBlockEntity;
import com.spacecraft.content.blockentity.ship.ConnectorBlockEntity;
import com.spacecraft.content.blockentity.ship.ConnectorBlockEntity.TransferMode;
import com.spacecraft.grid.BlockGrid;
import com.spacecraft.grid.GridContext;
import com.spacecraft.logic.LogicSettings;
import com.spacecraft.logic.RateLimits;
import com.spacecraft.logic.config.BlockConfigService;
import com.spacecraft.logic.config.ConfigField;
import com.spacecraft.logic.config.ConfigValue;
import com.spacecraft.logic.config.Configurable;
import com.spacecraft.logic.config.CopyableSettings;
import com.spacecraft.logic.config.SettingsCopyService;
import com.spacecraft.logic.config.SettingsCopyService.Outcome;
import com.spacecraft.logic.config.SettingsCopyService.Result;
import com.spacecraft.network.payload.BlockSettingsPayload;
import com.spacecraft.network.payload.BlockSettingsPayload.Op;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.shield.ShieldGeneratorBlockEntity;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.dock.DockingService;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.ship.wheel.WheelParams;
import com.spacecraft.ship.wheel.WheelSet;
import com.spacecraft.ship.wheel.WheelSize;
import com.spacecraft.tools.ShipToolBlockEntity;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.gametest.framework.GameTestSequence;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.MenuProvider;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.EntityBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import org.joml.Vector3d;

/**
 * Réglages d'un bloc reportés sur d'autres du même type ({@link SettingsCopyService}, P9_DESIGN §4.4) : « Appliquer à tous »,
 * « Copier » et « Coller ». Chaque test lit le compte rendu <b>et</b> les réglages réels des blocs : un compte juste sur des blocs
 * intacts, ou des blocs changés sans être comptés, seraient tous deux des défauts que le joueur verrait.
 *
 * <p>Les paquets sont simulés : l'écran est ouvert par {@link BlockConfigService#open}, puis {@link SettingsCopyService#onSettings}
 * reçoit l'opération. Rien ne s'exécute entre deux appels d'une même étape (thread du serveur) : une limite du serveur abaissée puis
 * rendue dans la même étape n'atteint aucun autre test.
 */
public class SettingsCopyGameTests {
	/** Barre de blindage du monde : elle relie en une seule grille tout ce qui la touche. */
	private static final int BEAM_LENGTH = 6;
	private static final int BEAM_Y = 2;
	private static final int BEAM_Z = 3;
	/** Suspension 2×2 et batterie, de l'autre côté de la barre que les roues 1×1. */
	private static final BlockPos MEDIUM = new BlockPos(3, BEAM_Y, BEAM_Z - 1);
	private static final BlockPos BATTERY = new BlockPos(5, BEAM_Y, BEAM_Z - 1);
	/** Joueur devant la rangée de roues, à portée de tous les blocs. */
	private static final BlockPos PLAYER = new BlockPos(3, BEAM_Y, BEAM_Z + 3);

	/** Réglages tous différents de ceux d'usine, au pas de l'écran : un champ oublié ou reporté à tort se voit. */
	private static final WheelParams SOURCE = new WheelParams(75, 15, 0.10, 0.30, 35, 60, 7.0, 12.0, true, true, false, false, true, false, -40, 55);

	/** Roues visées : communs d'usine, rôle propre différent sur chacune et différent de celui de {@link #SOURCE}. */
	private static final List<WheelParams> TARGETS = List.of(
		WheelParams.defaults(WheelSize.SMALL),
		withRole(true, false, false, true, false, false, 0, 20),
		withRole(false, true, true, false, true, true, -15, 0));

	// --- Aides -------------------------------------------------------------------------------------------------------

	private static WheelParams withRole(boolean invertPropulsion, boolean invertSteering, boolean propulsion, boolean steering, boolean brake,
			boolean handbrake, int propulsionOverride, int steeringOverride) {
		WheelParams factory = WheelParams.defaults(WheelSize.SMALL);
		return new WheelParams(factory.strengthPct(), factory.dampingPct(), factory.height(), factory.travel(), factory.frictionPct(),
			factory.powerPct(), factory.maxSpeed(), factory.maxSteerDeg(), invertPropulsion, invertSteering, propulsion, steering, brake, handbrake,
			propulsionOverride, steeringOverride);
	}

	/** Réglages communs de {@code shared}, rôle propre de {@code own} : ce que doit devenir une roue visée par « Appliquer à tous ». */
	private static WheelParams merged(WheelParams shared, WheelParams own) {
		return new WheelParams(shared.strengthPct(), shared.dampingPct(), shared.height(), shared.travel(), shared.frictionPct(),
			shared.powerPct(), shared.maxSpeed(), shared.maxSteerDeg(), own.invertPropulsion(), own.invertSteering(), own.propulsion(),
			own.steering(), own.brake(), own.handbrake(), own.propulsionOverridePct(), own.steeringOverridePct());
	}

	/** Au millième : le pas de l'écran laisse des erreurs d'arrondi de l'ordre de 1e-17, et parfois un zéro négatif. */
	private static WheelParams rounded(WheelParams p) {
		return new WheelParams(p.strengthPct(), p.dampingPct(), rounded(p.height()), rounded(p.travel()), p.frictionPct(), p.powerPct(),
			rounded(p.maxSpeed()), rounded(p.maxSteerDeg()), p.invertPropulsion(), p.invertSteering(), p.propulsion(), p.steering(), p.brake(),
			p.handbrake(), p.propulsionOverridePct(), p.steeringOverridePct());
	}

	private static double rounded(double value) {
		return Math.rint(value * 1000.0) / 1000.0 + 0.0;
	}

	private static void assertParams(GameTestHelper helper, WheelSuspensionBlockEntity wheel, WheelParams expected, String what) {
		helper.assertValueEqual(rounded(wheel.params()), rounded(expected), what);
	}

	private static BlockState wheel(WheelSize size, Direction mount) {
		return ModBlocks.wheelSuspension(size).defaultBlockState().setValue(WheelSuspensionBlock.MOUNT, mount);
	}

	/** Barre de blindage et {@code count} suspensions 1×1 côte à côte contre elle ; rend leurs positions. */
	private static List<BlockPos> smallRow(GameTestHelper helper, int count) {
		for (int x = 1; x <= BEAM_LENGTH; x++) {
			helper.setBlock(new BlockPos(x, BEAM_Y, BEAM_Z), DockingTests.armor());
		}
		List<BlockPos> row = new ArrayList<>();
		for (int i = 0; i < count; i++) {
			BlockPos pos = new BlockPos(1 + i, BEAM_Y, BEAM_Z + 1);
			helper.setBlock(pos, wheel(WheelSize.SMALL, Direction.SOUTH));
			row.add(pos);
		}
		return row;
	}

	private static WheelSuspensionBlockEntity wheelAt(GameTestHelper helper, BlockPos pos) {
		return helper.getBlockEntity(pos, WheelSuspensionBlockEntity.class);
	}

	/**
	 * Séquence qui commence quand ces blocs du monde forment une seule grille. Une grille du monde se construit à la demande et peut
	 * attendre quelques ticks avant d'en absorber une autre : sans cette attente, une cible manquerait par hasard.
	 */
	static GameTestSequence whenJoined(GameTestHelper helper, List<BlockPos> positions) {
		return helper.startSequence().thenWaitUntil(() -> {
			BlockGrid grid = null;
			for (BlockPos pos : positions) {
				GridContext context = helper.getBlockEntity(pos, SEBlockEntity.class).gridContext();
				helper.assertTrue(context != null, "bloc en " + pos + " pas encore dans sa grille");
				helper.assertTrue(grid == null || context.grid() == grid, "bloc en " + pos + " pas encore dans la grille des autres");
				grid = context.grid();
			}
		});
	}

	/** Joueur de survie, retiré à la fin du test avec son écran et ses réglages copiés. */
	static ServerPlayer player(GameTestHelper helper, BlockPos feet, String prefix) {
		ServerPlayer player = ConstructionTests.player(helper, GameType.SURVIVAL, feet, prefix + "-" + UUID.randomUUID().toString().substring(0, 6));
		TestCleanups.always(helper, () -> {
			SettingsCopyService.forget(player);
			player.closeContainer();
			ConstructionTests.remove(helper, player);
		});
		return player;
	}

	private static void open(GameTestHelper helper, ServerPlayer player, SEBlockEntity blockEntity) {
		GridContext context = blockEntity.gridContext();
		helper.assertTrue(context != null, "bloc sans grille : " + blockEntity.getBlockState());
		helper.assertTrue(BlockConfigService.open(player, context, blockEntity.gridPos()), "écran pas ouvert sur " + blockEntity.getBlockState());
	}

	/** Opération sur le bloc ouvert, débit remis à zéro. */
	static Result send(ServerPlayer player, Op op) {
		RateLimits.forget(player);
		return sendTo(player, player.containerMenu.containerId, op);
	}

	/** Opération pour ce numéro de menu, au débit courant du joueur. */
	private static Result sendTo(ServerPlayer player, int containerId, Op op) {
		return SettingsCopyService.onSettings(player, new BlockSettingsPayload(containerId, op));
	}

	private static Result applied(int changed, int unchanged, int denied, int skipped) {
		return new Result(Op.APPLY_ALL, Outcome.DONE, changed, unchanged, denied, 0, skipped);
	}

	static Result pasted(boolean changed) {
		return new Result(Op.PASTE, Outcome.DONE, changed ? 1 : 0, changed ? 0 : 1, 0, 0, 0);
	}

	/** Issue sans aucun bloc compté : refus, copie, grille sans autre bloc du type. */
	static Result nothing(Op op, Outcome outcome) {
		return new Result(op, outcome, 0, 0, 0, 0, 0);
	}

	private static void copyFrom(GameTestHelper helper, ServerPlayer player, SEBlockEntity source) {
		open(helper, player, source);
		helper.assertValueEqual(send(player, Op.COPY), nothing(Op.COPY, Outcome.DONE), "copie");
		helper.assertTrue(SettingsCopyService.copiedBlock(player) == source.getBlockState().getBlock(), "presse-papiers : pas le bloc copié");
	}

	/** Nom, groupes et marche/arrêt : jamais reportés. */
	record Common(String name, List<String> groups, boolean enabled) {
		static Common of(SEBlockEntity blockEntity) {
			return new Common(blockEntity.customName(), List.copyOf(blockEntity.groups()), blockEntity.isEnabled());
		}
	}

	private static void identify(GameTestHelper helper, SEBlockEntity blockEntity, String name, String group, boolean enabled) {
		helper.assertTrue(blockEntity.setCustomName(name) && blockEntity.addGroup(group), "nom et groupe pas posés : " + name);
		blockEntity.setEnabled(enabled);
		helper.assertValueEqual(Common.of(blockEntity), new Common(name, List.of(group), enabled), "identité de départ");
	}

	/** Valeurs de tous les champs du bloc qui en ont une. */
	static Map<Integer, ConfigValue> values(Configurable configurable) {
		Map<Integer, ConfigValue> values = new TreeMap<>();
		for (ConfigField field : configurable.schema().fields()) {
			ConfigValue value = configurable.configValue(field.id());
			if (value != null) {
				values.put(field.id(), value);
			}
		}
		return values;
	}

	/**
	 * Un ancien bloc et son successeur à la vraie taille : le même bloc pour un joueur. Copier et coller, puis appliquer à tous, vont de l'un
	 * à l'autre dans les deux sens. Tourelles : seuls blocs agrandis à réglages copiables ; la tourelle lance-missiles, de même block entity,
	 * reste d'un autre type. Un réservoir n'a rien à copier, ancien ou nouveau, mais les écrans lui voient bien un seul type.
	 */
	@GameTest(structure = TopologyTests.WIDE, maxTicks = 60)
	public void oldAndSizedBlocksShareTheirSettings(GameTestHelper helper) {
		for (int x = 0; x <= 14; x++) {
			helper.setBlock(new BlockPos(x, 1, 7), DockingTests.armor());
		}
		BlockPos old = new BlockPos(1, 2, 7);
		BlockPos sized = new BlockPos(4, 2, 7);
		BlockPos other = new BlockPos(8, 2, 7);
		BlockPos oldTank = new BlockPos(11, 2, 7);
		BlockPos sizedTank = new BlockPos(13, 2, 7);
		helper.setBlock(old, ModBlocks.GATLING_TURRET);
		Footprints.place(helper, ModBlocks.GATLING_TURRET_3X3X3, sized, ShapeOrientation.NORTH_UP);
		Footprints.place(helper, ModBlocks.MISSILE_TURRET_3X3X3, other, ShapeOrientation.NORTH_UP);
		helper.setBlock(oldTank, ModBlocks.OXYGEN_TANK);
		Footprints.place(helper, ModBlocks.OXYGEN_TANK_1X2X1, sizedTank, ShapeOrientation.NORTH_UP);
		ServerPlayer player = player(helper, new BlockPos(6, 2, 10), "tailles");
		whenJoined(helper, List.of(old, sized, other, oldTank, sizedTank)).thenExecute(() -> {
			TurretBlockEntity before = helper.getBlockEntity(old, TurretBlockEntity.class);
			TurretBlockEntity after = helper.getBlockEntity(sized, TurretBlockEntity.class);
			TurretBlockEntity missiles = helper.getBlockEntity(other, TurretBlockEntity.class);
			helper.assertTrue(before.gridContext().grid() == after.gridContext().grid() && missiles.gridContext().grid() == after.gridContext().grid(),
				"une seule grille");
			double untouched = missiles.range();
			before.setRange(32.0);
			copyFrom(helper, player, before);
			open(helper, player, missiles);
			helper.assertValueEqual(send(player, Op.PASTE), nothing(Op.PASTE, Outcome.OTHER_TYPE), "gatling sur lance-missiles");
			open(helper, player, after);
			helper.assertValueEqual(send(player, Op.PASTE), pasted(true), "de l'ancienne à la nouvelle");
			helper.assertValueEqual(after.range(), 32.0, "portée collée");

			after.setRange(48.0);
			helper.assertValueEqual(send(player, Op.APPLY_ALL), applied(1, 0, 0, 0), "de la nouvelle à toutes");
			helper.assertValueEqual(before.range(), 48.0, "ancienne réglée depuis la nouvelle");
			before.setRange(64.0);
			open(helper, player, before);
			helper.assertValueEqual(send(player, Op.APPLY_ALL), applied(1, 0, 0, 0), "de l'ancienne à toutes");
			helper.assertValueEqual(after.range(), 64.0, "nouvelle réglée depuis l'ancienne");
			copyFrom(helper, player, after);
			before.setRange(16.0);
			open(helper, player, before);
			helper.assertValueEqual(send(player, Op.PASTE), pasted(true), "de la nouvelle à l'ancienne");
			helper.assertValueEqual(before.range(), 64.0, "portée collée sur l'ancienne");
			helper.assertValueEqual(missiles.range(), untouched, "tourelle d'un autre type");

			for (List<BlockPos> pair : List.of(List.of(old, sized), List.of(oldTank, sizedTank))) {
				helper.assertValueEqual(shownType(helper, pair.getLast()), shownType(helper, pair.getFirst()), "type montré aux écrans (« Coller » proposé)");
			}
			helper.assertFalse(shownType(helper, other).equals(shownType(helper, sized)), "types différents confondus");
		}).thenSucceed();
	}

	private static String shownType(GameTestHelper helper, BlockPos pos) {
		return BlockConfigService.screenState(helper.getBlockEntity(pos, SEBlockEntity.class)).getStringOr(BlockConfigService.BLOCK, "");
	}

	// --- Appliquer à tous ----------------------------------------------------------------------------------------------

	/**
	 * Les huit réglages communs vont sur toutes les roues 1×1 de la grille ; sens, rôle, freins, forçages, nom, groupes et marche/arrêt
	 * de chacune restent les siens, et la roue de départ ne change pas. Recommencé, tout est déjà réglé.
	 */
	@GameTest(maxTicks = 60)
	public void applyAllSetsSharedKeepsOwn(GameTestHelper helper) {
		List<BlockPos> row = smallRow(helper, TARGETS.size() + 1);
		ServerPlayer player = player(helper, PLAYER, "tous");
		whenJoined(helper, row).thenExecute(() -> {
			WheelSuspensionBlockEntity source = wheelAt(helper, row.getFirst());
			source.setParams(SOURCE);
			identify(helper, source, "Roue modèle", "Modèle", false);
			List<Common> before = new ArrayList<>();
			for (int i = 0; i < TARGETS.size(); i++) {
				WheelSuspensionBlockEntity target = wheelAt(helper, row.get(i + 1));
				target.setParams(TARGETS.get(i));
				identify(helper, target, "Roue " + i, "Train " + i, i != 1);
				before.add(Common.of(target));
			}
			open(helper, player, source);
			helper.assertValueEqual(send(player, Op.APPLY_ALL), applied(TARGETS.size(), 0, 0, 0), "premier report");
			for (int i = 0; i < TARGETS.size(); i++) {
				WheelSuspensionBlockEntity target = wheelAt(helper, row.get(i + 1));
				assertParams(helper, target, merged(SOURCE, TARGETS.get(i)), "roue " + i + " : communs reportés, rôle gardé");
				helper.assertValueEqual(Common.of(target), before.get(i), "roue " + i + " : nom, groupes, marche/arrêt");
			}
			assertParams(helper, source, SOURCE, "roue de départ");
			helper.assertValueEqual(Common.of(source), new Common("Roue modèle", List.of("Modèle"), false), "roue de départ : nom, groupes, marche/arrêt");
			helper.assertTrue(SettingsCopyService.copiedBlock(player) == null, "« Appliquer à tous » a rempli le presse-papiers");
			helper.assertValueEqual(send(player, Op.APPLY_ALL), applied(0, TARGETS.size(), 0, 0), "second report : déjà réglées");
		}).thenSucceed();
	}

	/** Même grille, autre bloc : une roue 2×2 et une batterie gardent leurs réglages, dans les deux sens, et ne sont pas comptées. */
	@GameTest(maxTicks = 60)
	public void applyAllSkipsOtherSizesAndTypes(GameTestHelper helper) {
		List<BlockPos> row = smallRow(helper, 3);
		helper.setBlock(MEDIUM, wheel(WheelSize.MEDIUM, Direction.NORTH));
		helper.setBlock(BATTERY, ModBlocks.BATTERY);
		List<BlockPos> all = new ArrayList<>(row);
		all.addAll(List.of(MEDIUM, BATTERY));
		ServerPlayer player = player(helper, PLAYER, "tailles");
		whenJoined(helper, all).thenExecute(() -> {
			WheelSuspensionBlockEntity source = wheelAt(helper, row.getFirst());
			WheelSuspensionBlockEntity medium = wheelAt(helper, MEDIUM);
			BatteryBlockEntity battery = helper.getBlockEntity(BATTERY, BatteryBlockEntity.class);
			source.setParams(SOURCE);
			WheelParams mediumBefore = medium.params();
			open(helper, player, source);
			helper.assertValueEqual(send(player, Op.APPLY_ALL), applied(2, 0, 0, 0), "depuis une 1×1");
			WheelParams small = merged(SOURCE, WheelParams.defaults(WheelSize.SMALL));
			for (BlockPos pos : row.subList(1, row.size())) {
				assertParams(helper, wheelAt(helper, pos), small, "roue 1×1 en " + pos);
			}
			helper.assertValueEqual(medium.params(), mediumBefore, "roue 2×2");
			helper.assertValueEqual(battery.chargeMode(), ChargeMode.AUTO, "batterie");

			// Le mode de charge a le même numéro de champ que la force d'une roue : seul le type du bloc les sépare.
			battery.setChargeMode(ChargeMode.RECHARGE);
			open(helper, player, battery);
			helper.assertValueEqual(send(player, Op.APPLY_ALL), nothing(Op.APPLY_ALL, Outcome.NO_TARGET), "depuis la batterie");
			assertParams(helper, source, SOURCE, "roue 1×1 de départ");
			helper.assertValueEqual(medium.params(), mediumBefore, "roue 2×2 après la batterie");
		}).thenSucceed();
	}

	@GameTest(maxTicks = 60)
	public void applyAllAloneReportsNoTarget(GameTestHelper helper) {
		List<BlockPos> row = smallRow(helper, 1);
		helper.setBlock(MEDIUM, wheel(WheelSize.MEDIUM, Direction.NORTH));
		ServerPlayer player = player(helper, PLAYER, "seule");
		whenJoined(helper, List.of(row.getFirst(), MEDIUM)).thenExecute(() -> {
			WheelSuspensionBlockEntity source = wheelAt(helper, row.getFirst());
			WheelSuspensionBlockEntity medium = wheelAt(helper, MEDIUM);
			WheelParams mediumBefore = medium.params();
			source.setParams(SOURCE);
			open(helper, player, source);
			helper.assertValueEqual(send(player, Op.APPLY_ALL), nothing(Op.APPLY_ALL, Outcome.NO_TARGET), "seule de son type");
			assertParams(helper, source, SOURCE, "roue de départ");
			helper.assertValueEqual(medium.params(), mediumBefore, "roue 2×2");
		}).thenSucceed();
	}

	/**
	 * Les bornes de la hauteur viennent de la course : reportée avant elle, une hauteur au maximum serait refusée par une roue réglée à
	 * course courte. Dans l'autre sens, la course raccourcie ramène la hauteur de la cible, puis la hauteur copiée est prise.
	 */
	@GameTest(maxTicks = 60)
	public void travelBeforeHeight(GameTestHelper helper) {
		List<BlockPos> row = smallRow(helper, 2);
		ServerPlayer player = player(helper, PLAYER, "course");
		whenJoined(helper, row).thenExecute(() -> {
			WheelSuspensionBlockEntity source = wheelAt(helper, row.getFirst());
			WheelSuspensionBlockEntity target = wheelAt(helper, row.getLast());
			WheelParams factory = WheelParams.defaults(WheelSize.SMALL);
			double longTravel = WheelParams.maxTravel(WheelSize.SMALL);
			double shortTravel = 2.0 * WheelParams.LENGTH_STEP;
			double high = WheelParams.maxHeight(longTravel);
			double low = -WheelParams.maxHeight(shortTravel);
			helper.assertTrue(high > WheelParams.maxHeight(shortTravel), "hauteurs mal choisies : la borne ne dépend pas de la course");

			source.setParams(factory.withTravel(longTravel, WheelSize.SMALL).withHeight(high, WheelSize.SMALL));
			target.setParams(factory.withTravel(shortTravel, WheelSize.SMALL));
			open(helper, player, source);
			helper.assertValueEqual(send(player, Op.APPLY_ALL), applied(1, 0, 0, 0), "vers une course courte");
			assertParams(helper, target, source.params(), "course longue, hauteur au maximum");
			helper.assertValueEqual(rounded(target.params().height()), rounded(high), "hauteur au maximum");

			source.setParams(factory.withTravel(shortTravel, WheelSize.SMALL).withHeight(low, WheelSize.SMALL));
			helper.assertValueEqual(send(player, Op.APPLY_ALL), applied(1, 0, 0, 0), "vers une course longue");
			assertParams(helper, target, source.params(), "course courte, hauteur au minimum");
			helper.assertValueEqual(rounded(target.params().height()), rounded(low), "hauteur au minimum");
		}).thenSucceed();
	}

	/**
	 * Une vitesse hors du pas de l'écran (posée par une action ou un programme) est ramenée au pas sur les cibles. Le second report ne
	 * doit pas y voir une différence : sinon il compterait à chaque fois des blocs modifiés, ou refusés, sans rien changer.
	 */
	@GameTest(maxTicks = 60)
	public void offStepValueIsUnchangedTwice(GameTestHelper helper) {
		List<BlockPos> row = smallRow(helper, 3);
		ServerPlayer player = player(helper, PLAYER, "pas");
		whenJoined(helper, row).thenExecute(() -> {
			WheelSuspensionBlockEntity source = wheelAt(helper, row.getFirst());
			WheelParams factory = WheelParams.defaults(WheelSize.SMALL);
			source.setParams(factory.withMaxSpeed(12.5, WheelSize.SMALL));
			helper.assertValueEqual(source.params().maxSpeed(), 12.5, "vitesse hors du pas");
			open(helper, player, source);
			helper.assertValueEqual(send(player, Op.APPLY_ALL), applied(2, 0, 0, 0), "premier report");
			List<WheelParams> after = new ArrayList<>();
			for (BlockPos pos : row.subList(1, row.size())) {
				WheelParams params = wheelAt(helper, pos).params();
				helper.assertValueEqual(rounded(params), rounded(factory.withMaxSpeed(12.0, WheelSize.SMALL)), "vitesse ramenée au pas en " + pos);
				after.add(params);
			}
			helper.assertValueEqual(send(player, Op.APPLY_ALL), applied(0, 2, 0, 0), "second report");
			for (int i = 0; i < after.size(); i++) {
				helper.assertValueEqual(wheelAt(helper, row.get(i + 1)).params(), after.get(i), "roue " + i + " après le second report");
			}
			helper.assertValueEqual(source.params().maxSpeed(), 12.5, "roue de départ");
		}).thenSucceed();
	}

	/** Au-delà de la limite de blocs d'un lot, les suivants gardent leurs réglages et sont comptés à part. */
	@GameTest(maxTicks = 60)
	public void targetLimit(GameTestHelper helper) {
		List<BlockPos> row = smallRow(helper, 5);
		ServerPlayer player = player(helper, PLAYER, "limite");
		whenJoined(helper, row).thenExecute(() -> {
			WheelSuspensionBlockEntity source = wheelAt(helper, row.getFirst());
			WheelParams factory = WheelParams.defaults(WheelSize.SMALL);
			source.setParams(SOURCE);
			open(helper, player, source);
			int limit = LogicSettings.settingsCopyMaxBlocks;
			LogicSettings.settingsCopyMaxBlocks = 2;
			try {
				helper.assertValueEqual(send(player, Op.APPLY_ALL), applied(2, 0, 0, 2), "quatre cibles, limite de deux");
				int set = 0;
				for (BlockPos pos : row.subList(1, row.size())) {
					WheelParams params = rounded(wheelAt(helper, pos).params());
					boolean changed = params.equals(rounded(merged(SOURCE, factory)));
					helper.assertTrue(changed || params.equals(rounded(factory)), "roue en " + pos + " réglée à moitié : " + params);
					set += changed ? 1 : 0;
				}
				helper.assertValueEqual(set, 2, "roues réglées");
				// Les roues déjà réglées ne comptent pas dans la limite : le même clic, à limite égale, finit le travail.
				helper.assertValueEqual(send(player, Op.APPLY_ALL), applied(2, 2, 0, 0), "second clic : les deux autres");
				helper.assertValueEqual(send(player, Op.APPLY_ALL), applied(0, 4, 0, 0), "troisième clic : tout est réglé");
			} finally {
				LogicSettings.settingsCopyMaxBlocks = limit;
			}
		}).thenSucceed();
	}

	// --- Copier, coller ------------------------------------------------------------------------------------------------

	/**
	 * « Coller » donne tous les réglages copiés, rôle compris, à une roue de la grille ou d'une autre ; nom, groupes et marche/arrêt
	 * restent ceux de la cible. Collé deux fois, plus rien ne change.
	 */
	@GameTest(maxTicks = 60)
	public void pasteCopiesOwnToo(GameTestHelper helper) {
		List<BlockPos> row = smallRow(helper, 3);
		BlockPos apart = new BlockPos(3, BEAM_Y + 2, BEAM_Z + 1);
		helper.setBlock(apart, wheel(WheelSize.SMALL, Direction.SOUTH));
		ServerPlayer player = player(helper, PLAYER, "coller");
		whenJoined(helper, row)
			.thenWaitUntil(() -> helper.assertTrue(wheelAt(helper, apart).gridContext() != null, "roue isolée pas encore dans sa grille"))
			.thenExecute(() -> {
				WheelSuspensionBlockEntity source = wheelAt(helper, row.getFirst());
				WheelSuspensionBlockEntity isolated = wheelAt(helper, apart);
				helper.assertTrue(isolated.gridContext().grid() != source.gridContext().grid(), "la roue isolée est dans la même grille");
				source.setParams(SOURCE);
				identify(helper, source, "Roue modèle", "Modèle", false);
				copyFrom(helper, player, source);
				List<WheelSuspensionBlockEntity> targets = List.of(wheelAt(helper, row.get(1)), isolated);
				for (WheelSuspensionBlockEntity target : targets) {
					identify(helper, target, "Cible", "Train", true);
					open(helper, player, target);
					helper.assertValueEqual(send(player, Op.PASTE), pasted(true), "collage en " + target.gridPos());
					assertParams(helper, target, SOURCE, "tous les réglages collés en " + target.gridPos());
					helper.assertValueEqual(Common.of(target), new Common("Cible", List.of("Train"), true), "nom, groupes, marche/arrêt");
					helper.assertValueEqual(send(player, Op.PASTE), pasted(false), "second collage en " + target.gridPos());
				}
				assertParams(helper, wheelAt(helper, row.get(2)), WheelParams.defaults(WheelSize.SMALL), "roue voisine, jamais ouverte");
				assertParams(helper, source, SOURCE, "roue copiée");
			}).thenSucceed();
	}

	@GameTest(maxTicks = 60)
	public void pasteRefusedOnOtherTypeOrEmpty(GameTestHelper helper) {
		List<BlockPos> row = smallRow(helper, 1);
		helper.setBlock(MEDIUM, wheel(WheelSize.MEDIUM, Direction.NORTH));
		helper.setBlock(BATTERY, ModBlocks.BATTERY);
		ServerPlayer player = player(helper, PLAYER, "autre");
		whenJoined(helper, List.of(row.getFirst(), MEDIUM, BATTERY)).thenExecute(() -> {
			WheelSuspensionBlockEntity source = wheelAt(helper, row.getFirst());
			WheelSuspensionBlockEntity medium = wheelAt(helper, MEDIUM);
			BatteryBlockEntity battery = helper.getBlockEntity(BATTERY, BatteryBlockEntity.class);
			WheelParams mediumBefore = medium.params();

			helper.assertTrue(SettingsCopyService.copiedBlock(player) == null, "presse-papiers vide au départ");
			open(helper, player, medium);
			helper.assertValueEqual(send(player, Op.PASTE), nothing(Op.PASTE, Outcome.NOTHING_COPIED), "rien de copié");
			helper.assertValueEqual(medium.params(), mediumBefore, "roue 2×2, rien de copié");

			source.setParams(SOURCE);
			copyFrom(helper, player, source);
			open(helper, player, medium);
			helper.assertValueEqual(send(player, Op.PASTE), nothing(Op.PASTE, Outcome.OTHER_TYPE), "1×1 sur 2×2");
			helper.assertValueEqual(medium.params(), mediumBefore, "roue 2×2, autre type copié");
			open(helper, player, battery);
			helper.assertValueEqual(send(player, Op.PASTE), nothing(Op.PASTE, Outcome.OTHER_TYPE), "roue sur batterie");
			helper.assertValueEqual(battery.chargeMode(), ChargeMode.AUTO, "batterie");
			helper.assertTrue(SettingsCopyService.copiedBlock(player) == ModBlocks.WHEEL_SUSPENSION_1X1, "un collage refusé a vidé le presse-papiers");
		}).thenSucceed();
	}

	/** La copie est un instantané : la roue copiée changée ensuite, c'est l'ancienne valeur qui est collée. */
	@GameTest(maxTicks = 60)
	public void clipboardIsASnapshot(GameTestHelper helper) {
		List<BlockPos> row = smallRow(helper, 2);
		ServerPlayer player = player(helper, PLAYER, "photo");
		whenJoined(helper, row).thenExecute(() -> {
			WheelSuspensionBlockEntity source = wheelAt(helper, row.getFirst());
			WheelSuspensionBlockEntity target = wheelAt(helper, row.getLast());
			source.setParams(SOURCE);
			copyFrom(helper, player, source);
			WheelParams later = SOURCE.withStrengthPct(20, WheelSize.SMALL).withInvertPropulsion(false);
			source.setParams(later);
			open(helper, player, target);
			helper.assertValueEqual(send(player, Op.PASTE), pasted(true), "collage");
			assertParams(helper, target, SOURCE, "valeurs du moment de la copie");
			assertParams(helper, source, later, "roue copiée, changée depuis");
		}).thenSucceed();
	}

	/** Le presse-papiers est propre à chaque joueur, et {@code forget} (déconnexion) le vide. */
	@GameTest(maxTicks = 60)
	public void clipboardForgotten(GameTestHelper helper) {
		List<BlockPos> row = smallRow(helper, 2);
		ServerPlayer player = player(helper, PLAYER, "oubli");
		ServerPlayer other = player(helper, PLAYER.east(), "tiers");
		whenJoined(helper, row).thenExecute(() -> {
			WheelSuspensionBlockEntity source = wheelAt(helper, row.getFirst());
			WheelSuspensionBlockEntity target = wheelAt(helper, row.getLast());
			WheelParams factory = WheelParams.defaults(WheelSize.SMALL);
			source.setParams(SOURCE);
			copyFrom(helper, player, source);
			helper.assertTrue(SettingsCopyService.copiedBlock(other) == null, "copie visible d'un autre joueur");
			open(helper, other, target);
			helper.assertValueEqual(send(other, Op.PASTE), nothing(Op.PASTE, Outcome.NOTHING_COPIED), "collage par un autre joueur");

			SettingsCopyService.forget(player);
			helper.assertTrue(SettingsCopyService.copiedBlock(player) == null, "presse-papiers vidé");
			open(helper, player, target);
			helper.assertValueEqual(send(player, Op.PASTE), nothing(Op.PASTE, Outcome.NOTHING_COPIED), "collage après l'oubli");
			assertParams(helper, target, factory, "roue visée");

			// Événement de déconnexion de Fabric, celui que le service écoute (PlayerList#remove seul ne l'émet pas) : rien ne reste en
			// mémoire pour un joueur parti.
			copyFrom(helper, other, source);
			ServerPlayConnectionEvents.DISCONNECT.invoker().onPlayDisconnect(other.connection, helper.getLevel().getServer());
			helper.assertTrue(SettingsCopyService.copiedBlock(other) == null, "presse-papiers gardé après la déconnexion");
		}).thenSucceed();
	}

	// --- Menu et débit ---------------------------------------------------------------------------------------------------

	/**
	 * Un jeton par opération, quel que soit le nombre de roues : {@code settingsCopyPerSecond} opérations passent dans la seconde, la
	 * suivante est refusée et ne change rien. Un numéro de menu périmé ou un menu fermé ne changent rien non plus, sans prendre de jeton.
	 */
	@GameTest(maxTicks = 60)
	public void oneTokenPerBatch(GameTestHelper helper) {
		List<BlockPos> row = smallRow(helper, 5);
		ServerPlayer player = player(helper, PLAYER, "debit");
		whenJoined(helper, row).thenExecute(() -> {
			WheelSuspensionBlockEntity source = wheelAt(helper, row.getFirst());
			WheelParams factory = WheelParams.defaults(WheelSize.SMALL);
			source.setParams(SOURCE);
			open(helper, player, source);
			int container = player.containerMenu.containerId;
			RateLimits.forget(player);
			for (int i = 0; i <= LogicSettings.settingsCopyPerSecond; i++) {
				helper.assertValueEqual(sendTo(player, container + 1, Op.APPLY_ALL), nothing(Op.APPLY_ALL, Outcome.NO_MENU), "mauvais numéro de menu");
			}
			assertTargets(helper, row, factory, "mauvais numéro de menu");

			for (int i = 0; i < LogicSettings.settingsCopyPerSecond; i++) {
				helper.assertValueEqual(sendTo(player, container, Op.APPLY_ALL), i == 0 ? applied(4, 0, 0, 0) : applied(0, 4, 0, 0), "opération " + i);
			}
			WheelParams next = SOURCE.withStrengthPct(20, WheelSize.SMALL);
			source.setParams(next);
			for (Op op : Op.values()) {
				helper.assertValueEqual(sendTo(player, container, op), nothing(op, Outcome.RATE_LIMITED), "opération de trop");
			}
			assertTargets(helper, row, merged(SOURCE, factory), "opération de trop");
			helper.assertTrue(SettingsCopyService.copiedBlock(player) == null, "copie faite au-delà du débit");
			helper.assertValueEqual(send(player, Op.APPLY_ALL), applied(4, 0, 0, 0), "seconde suivante");
			assertTargets(helper, row, merged(next, factory), "seconde suivante");

			source.setParams(SOURCE);
			player.closeContainer();
			helper.assertValueEqual(send(player, Op.APPLY_ALL), nothing(Op.APPLY_ALL, Outcome.NO_MENU), "menu fermé, numéro de l'inventaire");
			RateLimits.forget(player);
			helper.assertValueEqual(sendTo(player, container, Op.APPLY_ALL), nothing(Op.APPLY_ALL, Outcome.NO_MENU), "menu fermé, ancien numéro");
			assertTargets(helper, row, merged(next, factory), "menu fermé");
		}).thenSucceed();
	}

	/** Toutes les roues de la rangée sauf la première. */
	private static void assertTargets(GameTestHelper helper, List<BlockPos> row, WheelParams expected, String what) {
		for (BlockPos pos : row.subList(1, row.size())) {
			assertParams(helper, wheelAt(helper, pos), expected, what + " : roue en " + pos);
		}
	}

	// --- Droits ------------------------------------------------------------------------------------------------------------

	/** Base partagée : la roue d'un autre joueur, dans la même grille, garde ses réglages et est comptée « sans droit d'accès ». */
	@GameTest(environment = TopologyTests.PROTECTION, maxTicks = 60)
	public void foreignWorldBlocksDenied(GameTestHelper helper) {
		List<BlockPos> row = smallRow(helper, 4);
		ServerPlayer player = player(helper, PLAYER, "poseur");
		ServerPlayer stranger = player(helper, PLAYER.east(), "voisin");
		whenJoined(helper, row).thenExecute(() -> {
			WheelSuspensionBlockEntity source = wheelAt(helper, row.getFirst());
			WheelSuspensionBlockEntity foreign = wheelAt(helper, row.get(2));
			WheelParams factory = WheelParams.defaults(WheelSize.SMALL);
			source.setPlacer(player.getUUID());
			wheelAt(helper, row.get(1)).setPlacer(player.getUUID());
			foreign.setPlacer(stranger.getUUID());
			// La quatrième n'a pas de poseur : ouverte à tous.
			source.setParams(SOURCE);
			open(helper, player, source);
			helper.assertValueEqual(send(player, Op.APPLY_ALL), applied(2, 0, 1, 0), "deux roues permises, une à autrui");
			assertParams(helper, wheelAt(helper, row.get(1)), merged(SOURCE, factory), "roue du joueur");
			assertParams(helper, wheelAt(helper, row.get(3)), merged(SOURCE, factory), "roue sans poseur");
			assertParams(helper, foreign, factory, "roue d'autrui");
		}).thenSucceed();
	}

	/**
	 * Vaisseau passé à un autre propriétaire pendant que l'écran est ouvert : aucune des trois opérations ne passe. L'écran n'est alors
	 * plus valide (accès revu par {@code BlockConfigMenu#stillValid}, docs/OWNERSHIP.md) : l'issue est {@code NO_MENU}, avant même le
	 * contrôle des droits. Vaisseau rendu, tout repasse.
	 */
	@GameTest(environment = TopologyTests.PROTECTION, structure = TopologyTests.WIDE, maxTicks = 60)
	public void foreignShipDenied(GameTestHelper helper) {
		ShipEntity ship = wheeledShip(helper, new BlockPos(6, 3, 6));
		ServerPlayer owner = player(helper, new BlockPos(7, 3, 11), "capitaine");
		ServerPlayer stranger = player(helper, new BlockPos(9, 3, 11), "pirate");
		helper.startSequence().thenExecuteAfter(2, () -> {
			ship.setOwner(owner.getUUID(), owner.getScoreboardName());
			WheelSuspensionBlockEntity source = TopologyTests.hosted(helper, ship, SHIP_SMALL.getFirst(), WheelSuspensionBlockEntity.class);
			WheelParams factory = WheelParams.defaults(WheelSize.SMALL);
			source.setParams(SOURCE);
			copyFrom(helper, owner, source);
			WheelParams changed = SOURCE.withStrengthPct(20, WheelSize.SMALL);
			source.setParams(changed);

			ship.setOwner(stranger.getUUID(), stranger.getScoreboardName());
			for (Op op : Op.values()) {
				helper.assertValueEqual(send(owner, op), nothing(op, Outcome.NO_MENU), "vaisseau d'autrui");
			}
			assertParams(helper, source, changed, "vaisseau d'autrui : roue ouverte");
			for (BlockPos local : SHIP_SMALL.subList(1, SHIP_SMALL.size())) {
				assertParams(helper, TopologyTests.hosted(helper, ship, local, WheelSuspensionBlockEntity.class), factory, "vaisseau d'autrui : roue " + local);
			}

			ship.setOwner(owner.getUUID(), owner.getScoreboardName());
			helper.assertValueEqual(send(owner, Op.APPLY_ALL), applied(3, 0, 0, 0), "vaisseau rendu");
			helper.assertValueEqual(send(owner, Op.PASTE), pasted(true), "vaisseau rendu : la copie d'avant");
			assertParams(helper, source, SOURCE, "vaisseau rendu : collage");
		}).thenSucceed();
	}

	/**
	 * Zones refusées par un mod de protection après l'ouverture de l'écran (l'écran tient, l'accès au bloc n'a pas changé) : sur le bloc
	 * ouvert, les trois opérations sont refusées ({@code DENIED}) ; sur une cible, elle seule est comptée « sans droit d'accès ».
	 */
	@GameTest(environment = TopologyTests.PROTECTION, maxTicks = 60)
	public void protectedPositionsDenied(GameTestHelper helper) {
		List<BlockPos> row = smallRow(helper, 3);
		ServerPlayer player = player(helper, PLAYER, "zone");
		BlockPos sourcePos = helper.absolutePos(row.getFirst());
		BlockPos claimedPos = helper.absolutePos(row.getLast());
		TestCleanups.always(helper, () -> CameraLinkGameTests.DENIED_USE.removeAll(List.of(sourcePos, claimedPos)));
		whenJoined(helper, row).thenExecute(() -> {
			WheelSuspensionBlockEntity source = wheelAt(helper, row.getFirst());
			WheelParams factory = WheelParams.defaults(WheelSize.SMALL);
			source.setParams(SOURCE);
			open(helper, player, source);
			CameraLinkGameTests.DENIED_USE.add(sourcePos);
			for (Op op : Op.values()) {
				helper.assertValueEqual(send(player, op), nothing(op, Outcome.DENIED), "bloc ouvert protégé");
			}
			helper.assertTrue(SettingsCopyService.copiedBlock(player) == null, "copie d'un bloc protégé");
			assertTargets(helper, row, factory, "bloc ouvert protégé");

			CameraLinkGameTests.DENIED_USE.remove(sourcePos);
			CameraLinkGameTests.DENIED_USE.add(claimedPos);
			helper.assertValueEqual(send(player, Op.APPLY_ALL), applied(1, 0, 1, 0), "une cible protégée");
			assertParams(helper, wheelAt(helper, row.get(1)), merged(SOURCE, factory), "cible libre");
			assertParams(helper, wheelAt(helper, row.getLast()), factory, "cible protégée");
		}).thenSucceed();
	}

	// --- Vaisseaux ---------------------------------------------------------------------------------------------------------

	/** Suspensions 1×1 et 2×2 du vaisseau de test, positions locales : de part et d'autre d'une quille de blindage. */
	private static final List<BlockPos> SHIP_SMALL = List.of(new BlockPos(0, 0, 0), new BlockPos(2, 0, 0), new BlockPos(0, 0, 4),
		new BlockPos(2, 0, 4));
	private static final BlockPos SHIP_MEDIUM = new BlockPos(0, 0, 2);

	/** Vaisseau de quatre roues 1×1 et une 2×2, retiré à la fin du test. */
	private static ShipEntity wheeledShip(GameTestHelper helper, BlockPos origin) {
		ShipBlockStorage storage = new ShipBlockStorage();
		for (int z = 0; z <= 4; z++) {
			storage.setBlockState(new BlockPos(1, 0, z), DockingTests.armor());
		}
		for (BlockPos local : SHIP_SMALL) {
			storage.setBlockState(local, wheel(WheelSize.SMALL, local.getX() == 0 ? Direction.WEST : Direction.EAST));
		}
		storage.setBlockState(SHIP_MEDIUM, wheel(WheelSize.MEDIUM, Direction.WEST));
		ShipEntity ship = TopologyTests.spawn(helper, storage, origin);
		TestCleanups.always(helper, ship::discard);
		return ship;
	}

	/**
	 * Sur un vaisseau, toutes les roues 1×1 reçoivent les réglages et la physique les lit au tick suivant, même sur un vaisseau
	 * immobile : des réglages écrits sans la prévenir ne prendraient effet qu'à la prochaine modification de la coque.
	 */
	@GameTest(environment = TopologyTests.NO_GRAVITY, structure = TopologyTests.WIDE, maxTicks = 300)
	public void shipWheelsFollow(GameTestHelper helper) {
		ShipEntity ship = wheeledShip(helper, new BlockPos(6, 4, 6));
		ServerPlayer player = player(helper, new BlockPos(7, 4, 11), "rover");
		// Sans forçage : une propulsion forcée ferait tourner les roues pendant la mesure.
		WheelParams wanted = SOURCE.withPropulsionOverridePct(0, WheelSize.SMALL).withSteeringOverridePct(0, WheelSize.SMALL);
		WheelParams factory = WheelParams.defaults(WheelSize.SMALL);
		long[] appliedAt = new long[1];
		// Un vaisseau neuf naît endormi, sans roues physiques : réveillé, il les prend, puis se rendort.
		ship.wakeUp();
		helper.startSequence()
			.thenWaitUntil(() -> {
				WheelSet wheels = ship.getCollisionBody().wheels();
				helper.assertTrue(wheels != null && wheels.size() == SHIP_SMALL.size() + 1, "cinq roues physiques attendues : " + (wheels == null ? 0 : wheels.size()));
				helper.assertTrue(ship.isAsleep(), "vaisseau pas encore rendormi");
			})
			.thenExecute(() -> {
				WheelSuspensionBlockEntity source = TopologyTests.hosted(helper, ship, SHIP_SMALL.getFirst(), WheelSuspensionBlockEntity.class);
				WheelSuspensionBlockEntity medium = TopologyTests.hosted(helper, ship, SHIP_MEDIUM, WheelSuspensionBlockEntity.class);
				source.setParams(wanted);
				WheelParams mediumBefore = medium.params();
				open(helper, player, source);
				helper.assertValueEqual(send(player, Op.APPLY_ALL), applied(3, 0, 0, 0), "trois autres roues 1×1");
				for (BlockPos local : SHIP_SMALL.subList(1, SHIP_SMALL.size())) {
					assertParams(helper, TopologyTests.hosted(helper, ship, local, WheelSuspensionBlockEntity.class), merged(wanted, factory), "roue " + local);
				}
				helper.assertValueEqual(medium.params(), mediumBefore, "roue 2×2");
				appliedAt[0] = helper.getLevel().getGameTime();
			})
			.thenWaitUntil(() -> {
				WheelSet wheels = ship.getCollisionBody().wheels();
				helper.assertTrue(wheels != null && wheels.size() == SHIP_SMALL.size() + 1, "roues physiques perdues");
				for (WheelSet.Spec spec : wheels.specs()) {
					assertSpec(helper, spec, spec.size() == WheelSize.SMALL ? wanted : WheelParams.defaults(spec.size()));
				}
			})
			.thenExecute(() -> {
				long elapsed = helper.getLevel().getGameTime() - appliedAt[0];
				helper.assertTrue(elapsed <= 2L, "réglages lus par la physique après " + elapsed + " ticks");
			})
			.thenSucceed();
	}

	/** La roue physique lit les huit réglages communs de {@code params}. */
	private static void assertSpec(GameTestHelper helper, WheelSet.Spec spec, WheelParams params) {
		double maxPower = spec.size().definition().maxPowerMW() * 1.0e6 * params.powerFraction();
		assertNear(helper, spec.stiffness(), params.stiffness(spec.size().definition()), "raideur");
		assertNear(helper, spec.dampingRatio(), params.dampingRatio(), "amortissement");
		assertNear(helper, spec.travel(), params.travel(), "course");
		assertNear(helper, spec.height(), params.height(), "hauteur");
		assertNear(helper, spec.friction(), params.friction(), "adhérence");
		assertNear(helper, spec.maxPower(), maxPower, "puissance");
		assertNear(helper, spec.maxSpeed(), params.maxSpeed(), "vitesse maximale");
		assertNear(helper, spec.maxSteer(), params.maxSteerRad(), "braquage");
	}

	private static void assertNear(GameTestHelper helper, double value, double expected, String what) {
		helper.assertTrue(Math.abs(value - expected) <= 1.0e-6 * Math.max(1.0, Math.abs(expected)), what + " de la roue physique : " + value
			+ " au lieu de " + expected);
	}

	/**
	 * « De la grille » veut dire de la grille, pas de la construction amarrée : depuis la base, les roues du vaisseau amarré gardent leurs
	 * réglages, et depuis le vaisseau, celles de la base. Régler son véhicule au garage ne dérègle pas ceux des autres.
	 */
	@GameTest(environment = TopologyTests.NO_GRAVITY, structure = TopologyTests.WIDE, maxTicks = 100)
	public void dockedShipUntouched(GameTestHelper helper) {
		BlockPos port = new BlockPos(6, 3, 6);
		BlockPos baseSource = new BlockPos(4, 3, 7);
		BlockPos baseTarget = new BlockPos(4, 3, 5);
		helper.setBlock(port, DockingTests.connector(Direction.EAST));
		helper.setBlock(port.west(), DockingTests.armor());
		helper.setBlock(port.west(2), DockingTests.armor());
		helper.setBlock(baseSource, wheel(WheelSize.SMALL, Direction.SOUTH));
		helper.setBlock(baseTarget, wheel(WheelSize.SMALL, Direction.NORTH));

		BlockPos shipPort = new BlockPos(0, 0, 1);
		BlockPos shipSource = new BlockPos(2, 0, 2);
		BlockPos shipTarget = new BlockPos(2, 0, 0);
		ShipBlockStorage storage = DockingTests.blocks(shipPort, DockingTests.connector(Direction.WEST), new BlockPos(1, 0, 1), DockingTests.armor(),
			new BlockPos(2, 0, 1), DockingTests.armor(), shipSource, wheel(WheelSize.SMALL, Direction.SOUTH), shipTarget,
			wheel(WheelSize.SMALL, Direction.NORTH));
		ShipEntity ship = DockingTests.spawn(helper, storage, port.east().north());
		TestCleanups.always(helper, ship::discard);
		// À un quart de bloc du port, comme un vaisseau qui vient s'amarrer.
		ship.setPose(new Vector3d(ship.getTransform().position()).add(0.25, 0.0, 0.0), ship.getTransform().rotation());
		ServerPlayer player = player(helper, new BlockPos(7, 3, 10), "garage");
		WheelParams factory = WheelParams.defaults(WheelSize.SMALL);

		whenJoined(helper, List.of(port, baseSource, baseTarget)).thenExecuteAfter(5, () -> {
			helper.assertValueEqual(DockingTests.docking(helper).lockForTests(null, helper.absolutePos(port), ship, shipPort),
				DockingService.LockResult.LOCKED, "amarrage");
			helper.assertTrue(ship.dock().hasLinks(), "vaisseau amarré");
			WheelSuspensionBlockEntity onBase = wheelAt(helper, baseSource);
			WheelSuspensionBlockEntity otherOnBase = wheelAt(helper, baseTarget);
			WheelSuspensionBlockEntity onShip = TopologyTests.hosted(helper, ship, shipSource, WheelSuspensionBlockEntity.class);
			WheelSuspensionBlockEntity otherOnShip = TopologyTests.hosted(helper, ship, shipTarget, WheelSuspensionBlockEntity.class);

			onBase.setParams(SOURCE);
			open(helper, player, onBase);
			helper.assertValueEqual(send(player, Op.APPLY_ALL), applied(1, 0, 0, 0), "depuis la base");
			assertParams(helper, otherOnBase, merged(SOURCE, factory), "depuis la base : autre roue de la base");
			assertParams(helper, onShip, factory, "depuis la base : roue du vaisseau");
			assertParams(helper, otherOnShip, factory, "depuis la base : autre roue du vaisseau");

			WheelParams shipParams = factory.withStrengthPct(20, WheelSize.SMALL).withFrictionPct(50, WheelSize.SMALL);
			onShip.setParams(shipParams);
			open(helper, player, onShip);
			helper.assertValueEqual(send(player, Op.APPLY_ALL), applied(1, 0, 0, 0), "depuis le vaisseau");
			assertParams(helper, otherOnShip, shipParams, "depuis le vaisseau : autre roue du vaisseau");
			assertParams(helper, onBase, SOURCE, "depuis le vaisseau : roue de la base");
			assertParams(helper, otherOnBase, merged(SOURCE, factory), "depuis le vaisseau : autre roue de la base");
		}).thenSucceed();
	}

	// --- Autres blocs ------------------------------------------------------------------------------------------------------

	/**
	 * Batteries, portes, tourelles, connecteurs et portes de hangar, tous dans une grille, deux par type et loin l'un de l'autre (des
	 * portes voisines formeraient un groupe). « Appliquer à tous » ne donne que les réglages communs : jamais le mode de transfert d'un
	 * connecteur ni la longueur d'un rideau, qui ne passent que par « Coller ». Un type voisin (batterie avancée, tourelle
	 * lance-missiles) n'est pas visé.
	 */
	@GameTest(maxTicks = 60)
	public void otherBlocks(GameTestHelper helper) {
		for (int x = 0; x <= 6; x++) {
			for (int z = 0; z <= 6; z++) {
				helper.setBlock(new BlockPos(x, 1, z), DockingTests.armor());
			}
		}
		BlockPos battery = new BlockPos(0, 2, 0);
		// Huit cases (2×2×2) : au milieu, où elles ne gênent rien quel que soit leur côté.
		BlockPos advanced = new BlockPos(3, 2, 4);
		BlockPos door = new BlockPos(0, 2, 2);
		BlockPos shutter = new BlockPos(2, 2, 2);
		BlockPos turret = new BlockPos(0, 2, 4);
		BlockPos missiles = new BlockPos(3, 2, 6);
		BlockPos connector = new BlockPos(0, 2, 6);
		int apart = 6;
		helper.setBlock(battery, ModBlocks.BATTERY);
		helper.setBlock(battery.east(apart), ModBlocks.BATTERY);
		helper.setBlock(advanced, ModBlocks.ADVANCED_BATTERY);
		helper.setBlock(door, ModBlocks.SLIDING_DOOR);
		helper.setBlock(door.east(apart), ModBlocks.SLIDING_DOOR);
		helper.setBlock(shutter, ModBlocks.HANGAR_SHUTTER);
		helper.setBlock(shutter.east(2), ModBlocks.HANGAR_SHUTTER);
		helper.setBlock(turret, ModBlocks.GATLING_TURRET);
		helper.setBlock(turret.east(apart), ModBlocks.GATLING_TURRET);
		helper.setBlock(missiles, ModBlocks.MISSILE_TURRET);
		helper.setBlock(connector, DockingTests.connector(Direction.UP));
		helper.setBlock(connector.east(apart), DockingTests.connector(Direction.UP));
		ServerPlayer player = player(helper, new BlockPos(3, 5, 4), "divers");
		List<BlockPos> all = List.of(battery, battery.east(apart), advanced, door, door.east(apart), shutter, shutter.east(2), turret, turret.east(apart),
			missiles, connector, connector.east(apart));
		whenJoined(helper, all).thenExecute(() -> {
			batteries(helper, player, battery, battery.east(apart), advanced);
			doors(helper, player, door, door.east(apart));
			turrets(helper, player, turret, turret.east(apart), missiles);
			connectors(helper, player, connector, connector.east(apart));
			shutters(helper, player, shutter, shutter.east(2));
		}).thenSucceed();
	}

	private static void batteries(GameTestHelper helper, ServerPlayer player, BlockPos from, BlockPos to, BlockPos otherType) {
		BatteryBlockEntity source = helper.getBlockEntity(from, BatteryBlockEntity.class);
		BatteryBlockEntity target = helper.getBlockEntity(to, BatteryBlockEntity.class);
		source.setChargeMode(ChargeMode.RECHARGE);
		open(helper, player, source);
		helper.assertValueEqual(send(player, Op.APPLY_ALL), applied(1, 0, 0, 0), "batteries");
		helper.assertValueEqual(target.chargeMode(), ChargeMode.RECHARGE, "mode de charge reporté");
		helper.assertValueEqual(helper.getBlockEntity(otherType, BatteryBlockEntity.class).chargeMode(), ChargeMode.AUTO, "batterie avancée");
	}

	private static void doors(GameTestHelper helper, ServerPlayer player, BlockPos from, BlockPos to) {
		SlidingDoorBlockEntity source = helper.getBlockEntity(from, SlidingDoorBlockEntity.class);
		SlidingDoorBlockEntity target = helper.getBlockEntity(to, SlidingDoorBlockEntity.class);
		boolean wanted = !target.reactsToRedstone();
		source.setReactsToRedstone(wanted);
		open(helper, player, source);
		helper.assertValueEqual(send(player, Op.APPLY_ALL), applied(1, 0, 0, 0), "portes coulissantes");
		helper.assertValueEqual(target.reactsToRedstone(), wanted, "réaction à la redstone reportée");
	}

	private static void turrets(GameTestHelper helper, ServerPlayer player, BlockPos from, BlockPos to, BlockPos otherType) {
		TurretBlockEntity source = helper.getBlockEntity(from, TurretBlockEntity.class);
		TurretBlockEntity target = helper.getBlockEntity(to, TurretBlockEntity.class);
		TurretBlockEntity missiles = helper.getBlockEntity(otherType, TurretBlockEntity.class);
		Map<Integer, ConfigValue> missilesBefore = values(missiles);
		double range = TurretBlockEntity.MIN_RANGE + 4.0;
		boolean mobs = !target.targetsMobs();
		boolean players = !target.targetsPlayers();
		boolean ships = !target.targetsShips();
		source.setRange(range);
		source.setTargetMobs(mobs);
		source.setTargetPlayers(players);
		source.setTargetShips(ships);
		helper.assertTrue(target.range() != range, "portée de départ déjà égale");
		open(helper, player, source);
		helper.assertValueEqual(send(player, Op.APPLY_ALL), applied(1, 0, 0, 0), "tourelles");
		helper.assertValueEqual(rounded(target.range()), range, "portée reportée");
		helper.assertValueEqual(target.targetsMobs(), mobs, "visée des mobs reportée");
		helper.assertValueEqual(target.targetsPlayers(), players, "visée des joueurs reportée");
		helper.assertValueEqual(target.targetsShips(), ships, "visée des vaisseaux reportée");
		helper.assertValueEqual(values(missiles), missilesBefore, "tourelle lance-missiles");
	}

	private static void connectors(GameTestHelper helper, ServerPlayer player, BlockPos from, BlockPos to) {
		ConnectorBlockEntity source = helper.getBlockEntity(from, ConnectorBlockEntity.class);
		ConnectorBlockEntity target = helper.getBlockEntity(to, ConnectorBlockEntity.class);
		boolean autoLock = !target.autoLock();
		source.setAutoLock(autoLock);
		source.setTransferMode(TransferMode.DRAIN);
		copyFrom(helper, player, source);
		helper.assertValueEqual(send(player, Op.APPLY_ALL), applied(1, 0, 0, 0), "connecteurs");
		helper.assertValueEqual(target.autoLock(), autoLock, "verrouillage automatique reporté");
		helper.assertValueEqual(target.transferMode(), TransferMode.NORMAL, "« Appliquer à tous » a donné le mode de transfert");
		open(helper, player, target);
		helper.assertValueEqual(send(player, Op.PASTE), pasted(true), "collage sur le connecteur");
		helper.assertValueEqual(target.transferMode(), TransferMode.DRAIN, "mode de transfert collé");
	}

	private static void shutters(GameTestHelper helper, ServerPlayer player, BlockPos from, BlockPos to) {
		HangarShutterBlockEntity source = helper.getBlockEntity(from, HangarShutterBlockEntity.class);
		HangarShutterBlockEntity target = helper.getBlockEntity(to, HangarShutterBlockEntity.class);
		boolean redstone = !target.reactsToRedstone();
		source.setReactsToRedstone(redstone);
		source.applyLength(7);
		target.applyLength(3);
		copyFrom(helper, player, source);
		helper.assertValueEqual(send(player, Op.APPLY_ALL), applied(1, 0, 0, 0), "portes de hangar");
		helper.assertValueEqual(target.reactsToRedstone(), redstone, "réaction à la redstone reportée");
		helper.assertValueEqual(target.length(), 3, "« Appliquer à tous » a donné la longueur");
		open(helper, player, target);
		helper.assertValueEqual(send(player, Op.PASTE), pasted(true), "collage sur la porte de hangar");
		helper.assertValueEqual(target.length(), 7, "longueur collée");
		helper.assertValueEqual(source.length(), 7, "longueur de la porte copiée");

		// Porte fermée, course occupée (le sol) : la longueur est refusée et comptée, la redstone est collée quand même.
		target.applyLength(1);
		target.setReactsToRedstone(!redstone);
		BlockPos absolute = helper.absolutePos(to);
		helper.getLevel().setBlock(absolute, target.getBlockState().setValue(HangarShutterBlock.OPEN, false), Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE);
		helper.assertValueEqual(send(player, Op.PASTE), new Result(Op.PASTE, Outcome.DONE, 1, 0, 0, 1, 0), "collage d'une longueur impossible");
		helper.assertValueEqual(target.length(), 1, "longueur gardée après le refus");
		helper.assertValueEqual(target.reactsToRedstone(), redstone, "redstone collée malgré la longueur refusée");
	}

	/**
	 * Lampe, puis foreuse : elles n'ont que nom, groupes et marche/arrêt, jamais reportés ({@link #NOT_COPYABLE}). Un client forgé qui
	 * envoie quand même les opérations n'obtient rien, et garde sa copie précédente.
	 */
	@GameTest(maxTicks = 60)
	public void uncopyableBlockRefused(GameTestHelper helper) {
		List<BlockPos> row = smallRow(helper, 1);
		BlockPos lamp = new BlockPos(1, BEAM_Y, BEAM_Z - 1);
		BlockPos drill = new BlockPos(4, BEAM_Y, BEAM_Z - 1);
		for (BlockPos pos : List.of(lamp, lamp.east(2))) {
			helper.setBlock(pos, ModBlocks.INTERIOR_LIGHT);
		}
		for (BlockPos pos : List.of(drill, drill.east(2))) {
			helper.setBlock(pos, ModBlocks.SHIP_DRILL);
		}
		ServerPlayer player = player(helper, PLAYER, "refus");
		whenJoined(helper, List.of(row.getFirst(), lamp, lamp.east(2), drill, drill.east(2))).thenExecute(() -> {
			copyFrom(helper, player, wheelAt(helper, row.getFirst()));
			for (BlockPos pos : List.of(lamp, drill)) {
				SEBlockEntity source = helper.getBlockEntity(pos, SEBlockEntity.class);
				SEBlockEntity target = helper.getBlockEntity(pos.east(2), SEBlockEntity.class);
				identify(helper, source, "Modèle", "Groupe modèle", false);
				identify(helper, target, "Voisin", "Groupe voisin", true);
				open(helper, player, source);
				for (Op op : Op.values()) {
					helper.assertValueEqual(send(player, op), nothing(op, Outcome.NOT_COPYABLE), "bloc sans réglage à reporter");
				}
				helper.assertValueEqual(Common.of(source), new Common("Modèle", List.of("Groupe modèle"), false), "bloc ouvert");
				helper.assertValueEqual(Common.of(target), new Common("Voisin", List.of("Groupe voisin"), true), "bloc voisin du même type");
				helper.assertTrue(SettingsCopyService.copiedBlock(player) == ModBlocks.WHEEL_SUSPENSION_1X1, "copie précédente perdue");
			}
		}).thenSucceed();
	}

	/**
	 * Blocs réglables ou à écran propre qui ne se copient pas, et pourquoi. Un bloc réglable ajouté au mod est copiable
	 * ({@link Configurable#copyable}) ou nommé ici : c'est un choix, écrit aussi dans P9_DESIGN §4.4.
	 */
	private static final Map<Class<?>, String> NOT_COPYABLE = Map.of(
		WeaponBlockEntity.class, "seul champ : le tir continu, une mise en route",
		ShipToolBlockEntity.class, "seul champ : la marche continue, une mise en route",
		CameraBlockEntity.class, "aucun réglage : son écran montre l'image",
		MachineBlockEntity.class, "la file est un travail en cours, avec ses objets",
		GasGeneratorBlockEntity.class, "un contenu, aucun réglage",
		ReactorBlockEntity.class, "un contenu, aucun réglage",
		CargoContainerBlockEntity.class, "un contenu, aucun réglage",
		MedicalRoomBlockEntity.class, "un point de réapparition : à qui il sert, pas comment il marche",
		ShieldGeneratorBlockEntity.class, "aucun réglage : marche et arrêt seulement",
		TestFootprintBlockEntity.class, "bloc de test, absent du jeu");

	/**
	 * Tous les blocs du mod à block entity : un bloc réglable, ou qui a son propre écran, est copiable ou expliqué dans
	 * {@link #NOT_COPYABLE}. Chaque champ déclaré reportable existe dans le schéma, une seule fois, et a une valeur (un champ-commande
	 * n'en a pas).
	 */
	@GameTest
	public void everyConfigurableBlockIsCopyableOrExplained(GameTestHelper helper) {
		Set<String> unexplained = new TreeSet<>();
		Set<Class<?>> explained = new HashSet<>();
		int copied = 0;
		for (Block block : BuiltInRegistries.BLOCK) {
			if (!BuiltInRegistries.BLOCK.getKey(block).getNamespace().equals(SpaceCraft.MOD_ID) || !(block instanceof EntityBlock entityBlock)) {
				continue;
			}
			BlockEntity blockEntity = entityBlock.newBlockEntity(BlockPos.ZERO, block.defaultBlockState());
			CopyableSettings copyable = blockEntity instanceof Configurable configurable ? configurable.copyable() : CopyableSettings.NONE;
			if (copyable.isEmpty()) {
				if (blockEntity instanceof Configurable || blockEntity instanceof MenuProvider) {
					explained.add(blockEntity.getClass());
					if (!NOT_COPYABLE.containsKey(blockEntity.getClass())) {
						unexplained.add(block + " (" + blockEntity.getClass().getSimpleName() + ")");
					}
				}
				continue;
			}
			copied++;
			Configurable configurable = (Configurable) blockEntity;
			helper.assertValueEqual(new HashSet<>(copyable.all()).size(), copyable.shared().size() + copyable.own().size(), "doublon dans " + block);
			helper.assertValueEqual(configurable.copyExtra() != null, !copyable.extra().isEmpty(), block + " : réglages hors du schéma annoncés à l'écran");
			for (int fieldId : copyable.all()) {
				helper.assertTrue(configurable.schema().field(fieldId) != null, block + " : champ " + fieldId + " absent du schéma");
				helper.assertTrue(configurable.configValue(fieldId) != null, block + " : champ " + fieldId + " sans valeur");
			}
			if (configurable instanceof WheelSuspensionBlockEntity) {
				List<Integer> shared = copyable.shared();
				helper.assertTrue(shared.indexOf(WheelSuspensionBlockEntity.FIELD_TRAVEL) >= 0
					&& shared.indexOf(WheelSuspensionBlockEntity.FIELD_TRAVEL) < shared.indexOf(WheelSuspensionBlockEntity.FIELD_HEIGHT),
					block + " : la course doit être reportée avant la hauteur " + shared);
				helper.assertTrue(!copyable.all().contains(WheelSuspensionBlockEntity.FIELD_STATE), block + " : l'état n'est pas un réglage");
				helper.assertValueEqual(copyable.all().size(), configurable.schema().fields().size() - 1, block + " : tous les réglages sauf l'état");
			}
		}
		helper.assertTrue(unexplained.isEmpty(), "ni copiables ni expliqués : " + unexplained);
		helper.assertValueEqual(explained, NOT_COPYABLE.keySet(), "blocs expliqués qui n'existent plus, ou devenus copiables");
		helper.assertTrue(copied > 0, "aucun bloc copiable");
		helper.succeed();
	}
}
