package com.spacecraft.test;

import com.spacecraft.blueprint.BlueprintData;
import com.spacecraft.blueprint.ProjectorBlockEntity;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.content.blockentity.ConveyorSorterBlockEntity;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.content.blockentity.life.GravityGeneratorBlockEntity;
import com.spacecraft.content.blockentity.mech.JointBaseBlockEntity;
import com.spacecraft.content.blockentity.ship.ConnectorBlockEntity;
import com.spacecraft.content.blockentity.ship.ConnectorBlockEntity.TransferMode;
import com.spacecraft.content.blockentity.ship.RemoteControlBlockEntity;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.conveyor.SorterFilter;
import com.spacecraft.logic.ActionList;
import com.spacecraft.logic.ActionService;
import com.spacecraft.logic.ActionSlot;
import com.spacecraft.logic.ActionTarget;
import com.spacecraft.logic.Agent;
import com.spacecraft.logic.EventCondition;
import com.spacecraft.logic.EventControllerBlockEntity;
import com.spacecraft.logic.InteriorLightBlockEntity;
import com.spacecraft.logic.LogicBlockEntity;
import com.spacecraft.logic.RateLimits;
import com.spacecraft.logic.SensorBlockEntity;
import com.spacecraft.logic.SensorBox;
import com.spacecraft.logic.TimerBlockEntity;
import com.spacecraft.logic.config.BlockConfigService;
import com.spacecraft.logic.config.ConfigField;
import com.spacecraft.logic.config.ConfigValue;
import com.spacecraft.logic.config.Configurable;
import com.spacecraft.logic.config.ConfigurableMenu;
import com.spacecraft.logic.config.CopyableSettings;
import com.spacecraft.logic.config.SettingsCopyService.Outcome;
import com.spacecraft.logic.config.SettingsCopyService.Result;
import com.spacecraft.logic.program.ProgramSettings;
import com.spacecraft.logic.program.ProgrammableBlockEntity;
import com.spacecraft.network.payload.BlockSettingsPayload.Op;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.test.SettingsCopyGameTests.Common;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.UUID;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.MenuProvider;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.phys.Vec3;

/**
 * « Copier » et « Coller » sur les blocs aux réglages propres à leur place (P9_DESIGN §4.4) : articulations, blocs logiques et leurs
 * listes d'actions, programme, projecteur, commande à distance, gravité, émetteurs, trieur. Deux règles partout : coller ne met rien
 * en route, et ne donne jamais une action que le joueur ne pourrait pas choisir à la main. Le socle commun (droits, débit, « Appliquer à
 * tous ») est dans {@link SettingsCopyGameTests}.
 */
public class SettingsCopyBlocksGameTests {
	private static final String GROUP = "Lampes";

	// --- Aides -------------------------------------------------------------------------------------------------------

	/** Ouvre l'écran propre du bloc, ou l'écran générique s'il n'en a pas, le joueur juste au-dessus de lui. */
	private static void open(GameTestHelper helper, ServerPlayer player, SEBlockEntity blockEntity) {
		GridContext context = blockEntity.gridContext();
		helper.assertTrue(context != null, "bloc sans grille : " + blockEntity.getBlockState());
		if (context.ship().isEmpty()) {
			Vec3 above = Vec3.atBottomCenterOf(blockEntity.getBlockPos().above(2));
			player.snapTo(above.x, above.y, above.z, 0.0F, 0.0F);
		}
		if (blockEntity instanceof MenuProvider provider) {
			player.openMenu(provider);
		} else {
			helper.assertTrue(BlockConfigService.open(player, context, blockEntity.gridPos()), "écran pas ouvert sur " + blockEntity.getBlockState());
		}
		helper.assertTrue(player.containerMenu instanceof ConfigurableMenu menu && menu.configTarget() == blockEntity,
			"l'écran ouvert ne sait pas copier : " + blockEntity.getBlockState());
	}

	private static Result send(ServerPlayer player, Op op) {
		return SettingsCopyGameTests.send(player, op);
	}

	private static void copyFrom(GameTestHelper helper, ServerPlayer player, SEBlockEntity source) {
		open(helper, player, source);
		helper.assertValueEqual(send(player, Op.COPY), SettingsCopyGameTests.nothing(Op.COPY, Outcome.DONE), "copie de " + source.getBlockState());
	}

	private static Result paste(GameTestHelper helper, ServerPlayer player, SEBlockEntity target) {
		open(helper, player, target);
		return send(player, Op.PASTE);
	}

	/** Collage dont une partie n'a pas pu passer : modifié et refusé à la fois. */
	private static Result partlyRefused() {
		return new Result(Op.PASTE, Outcome.DONE, 1, 0, 0, 1, 0);
	}

	private static ActionTarget ref(SEBlockEntity blockEntity) {
		return new ActionTarget.BlockRef(blockEntity.blockId());
	}

	private static ActionList list(ActionSlot... slots) {
		ActionList list = ActionList.EMPTY;
		for (int i = 0; i < slots.length; i++) {
			list = list.with(i, Optional.ofNullable(slots[i]));
		}
		return list;
	}

	private static <T extends SEBlockEntity> T place(GameTestHelper helper, BlockPos pos, Block block, Class<T> type) {
		helper.setBlock(pos, block);
		return helper.getBlockEntity(pos, type);
	}

	private static BlockPos battery(GameTestHelper helper, BlockPos pos) {
		BatteryBlockEntity battery = place(helper, pos, ModBlocks.BATTERY, BatteryBlockEntity.class);
		battery.setStored(battery.capacity());
		return pos;
	}

	private static void floor(GameTestHelper helper, int minX, int maxX, int maxZ) {
		for (int x = minX; x <= maxX; x++) {
			for (int z = 0; z <= maxZ; z++) {
				helper.setBlock(new BlockPos(x, 1, z), DockingTests.armor());
			}
		}
	}

	/** Valeurs des champs copiables (vrai) ou des autres (faux). */
	private static Map<Integer, ConfigValue> values(Configurable configurable, boolean copyable) {
		Map<Integer, ConfigValue> values = new TreeMap<>(SettingsCopyGameTests.values(configurable));
		values.keySet().removeIf(id -> configurable.copyable().all().contains(id) != copyable);
		return values;
	}

	/** Donne à chaque champ copiable de {@code source} une valeur que {@code target} n'a pas. */
	private static void tune(GameTestHelper helper, ServerPlayer player, Configurable source, Configurable target) {
		for (int fieldId : source.copyable().all()) {
			ConfigField field = source.schema().field(fieldId);
			ConfigValue other = target.configValue(fieldId);
			ConfigValue wanted = switch (other) {
				case ConfigValue.Bool bool -> new ConfigValue.Bool(!bool.value());
				case ConfigValue.Num num -> new ConfigValue.Num(different(field, num.value()));
				case ConfigValue.Text text -> new ConfigValue.Text(text.value() + "x");
				case ConfigValue.Ints ints -> throw new AssertionError("champ sans aide de test : " + field.key());
			};
			source.configure(player, fieldId, field.normalize(wanted).orElseThrow());
			helper.assertFalse(other.equals(source.configValue(fieldId)), "réglage de départ égal, le test ne verrait rien : " + field.key());
		}
	}

	private static double different(ConfigField field, double value) {
		double step = Math.max(field.step(), field.max() - field.min() > 1000.0 ? 1.0 : 0.0);
		return value + step <= field.max() ? value + step : value - step;
	}

	// --- Toutes les familles -------------------------------------------------------------------------------------------

	/**
	 * Une paire de chaque bloc : copiés puis collés, tous les réglages déclarés sont ceux du bloc copié, et rien d'autre n'a changé (nom,
	 * groupes, marche/arrêt, tête d'articulation, mise en route). Avant cela, une copie d'un autre bloc est refusée, et un bloc d'une zone
	 * protégée aussi. « Appliquer à tous » n'existe que pour le trieur, qui y garde sa liste.
	 */
	@GameTest(environment = TopologyTests.PROTECTION, structure = TopologyTests.WIDE, maxTicks = 100)
	public void everyFamilyPastesOntoItsOwnType(GameTestHelper helper) {
		List<Block> families = List.of(ModBlocks.ROTOR, ModBlocks.HINGE, ModBlocks.PISTON, ModBlocks.TIMER_BLOCK, ModBlocks.SENSOR,
			ModBlocks.EVENT_CONTROLLER, ModBlocks.BUTTON_PANEL, ModBlocks.PROGRAMMABLE_BLOCK, ModBlocks.PROJECTOR, ModBlocks.REMOTE_CONTROL,
			ModBlocks.GRAVITY_GENERATOR, ModBlocks.BEACON, ModBlocks.ANTENNA, ModBlocks.CONVEYOR_SORTER, ModBlocks.BATTERY);
		floor(helper, 0, 15, 15);
		List<BlockPos> sources = new ArrayList<>();
		List<BlockPos> all = new ArrayList<>();
		for (int i = 0; i < families.size(); i++) {
			BlockPos source = new BlockPos(1 + i % 4 * 4, 2, 1 + i / 4 * 4);
			for (BlockPos pos : List.of(source, source.east(2))) {
				helper.setBlock(pos, families.get(i));
				if (helper.getBlockEntity(pos, SEBlockEntity.class) instanceof JointBaseBlockEntity joint) {
					// Pas de tête automatique : elle ferait naître un vaisseau dans la zone de test.
					joint.setAutoHead(false);
				}
				if (helper.getBlockEntity(pos, SEBlockEntity.class) instanceof ProjectorBlockEntity projector) {
					projector.setPlan(plan());
				}
				all.add(pos);
			}
			sources.add(source);
		}
		ServerPlayer player = SettingsCopyGameTests.player(helper, new BlockPos(8, 4, 8), "familles");
		List<BlockPos> denied = new ArrayList<>();
		TestCleanups.always(helper, () -> CameraLinkGameTests.DENIED_USE.removeAll(denied));
		SettingsCopyGameTests.whenJoined(helper, all).thenExecute(() -> {
			for (int i = 0; i < sources.size(); i++) {
				String name = families.get(i).toString();
				SEBlockEntity source = helper.getBlockEntity(sources.get(i), SEBlockEntity.class);
				SEBlockEntity target = helper.getBlockEntity(sources.get(i).east(2), SEBlockEntity.class);
				Configurable from = (Configurable) source;
				Configurable to = (Configurable) target;
				Map<Integer, ConfigValue> before = values(to, true);
				Map<Integer, ConfigValue> kept = values(to, false);
				if (to instanceof JointBaseBlockEntity) {
					// Verrouillée par le collage : vérifié plus bas.
					kept.put(JointBaseBlockEntity.FIELD_LOCKED, new ConfigValue.Bool(true));
				}
				target.setCustomName("Le mien");
				target.addGroup("Mon groupe");
				target.setEnabled(false);
				Common common = Common.of(target);
				if (i > 0) {
					helper.assertValueEqual(paste(helper, player, target), SettingsCopyGameTests.nothing(Op.PASTE, Outcome.OTHER_TYPE), name + " : copie d'un autre bloc");
				}
				tune(helper, player, from, to);
				copyFrom(helper, player, source);

				open(helper, player, target);
				denied.add(target.getBlockPos());
				CameraLinkGameTests.DENIED_USE.add(target.getBlockPos());
				Result refusal = send(player, Op.PASTE);
				helper.assertTrue(refusal.outcome() == Outcome.DENIED || refusal.outcome() == Outcome.NO_MENU, name + " : bloc protégé, " + refusal);
				helper.assertValueEqual(values(to, true), before, name + " : réglages du bloc protégé");
				CameraLinkGameTests.DENIED_USE.remove(target.getBlockPos());

				CopyableSettings copyable = to.copyable();
				if (copyable.shared().isEmpty()) {
					helper.assertValueEqual(send(player, Op.APPLY_ALL), SettingsCopyGameTests.nothing(Op.APPLY_ALL, Outcome.NOT_COPYABLE), name + " : à tous");
				}
				helper.assertValueEqual(paste(helper, player, target), SettingsCopyGameTests.pasted(true), name + " : collage");
				helper.assertValueEqual(values(to, true), values(from, true), name + " : réglages collés");
				helper.assertValueEqual(values(to, false), kept, name + " : le reste");
				helper.assertValueEqual(Common.of(target), common, name + " : nom, groupes, marche/arrêt");
				helper.assertValueEqual(send(player, Op.PASTE), SettingsCopyGameTests.pasted(false), name + " : second collage");
			}
		}).thenSucceed();
	}

	/** Plan d'un projecteur et d'un bloc d'armure. */
	private static BlueprintData plan() {
		ShipBlockStorage storage = new ShipBlockStorage();
		storage.setBlockState(BlockPos.ZERO, ModBlocks.PROJECTOR.defaultBlockState());
		storage.setBlockState(new BlockPos(1, 0, 0), DockingTests.armor());
		return BlueprintData.capture(UUID.randomUUID(), "Essai", UUID.randomUUID(), "Testeur", System.currentTimeMillis(), storage,
			state -> state.is(ModBlocks.PROJECTOR));
	}

	/** Projecteur sans plan : ses réglages n'existent pas, ils sont refusés et comptés, et il n'en reçoit pas un. */
	@GameTest(maxTicks = 60)
	public void projectorKeepsItsOwnPlan(GameTestHelper helper) {
		ProjectorBlockEntity source = place(helper, new BlockPos(1, 1, 1), ModBlocks.PROJECTOR, ProjectorBlockEntity.class);
		ProjectorBlockEntity empty = place(helper, new BlockPos(4, 1, 1), ModBlocks.PROJECTOR, ProjectorBlockEntity.class);
		ServerPlayer player = SettingsCopyGameTests.player(helper, new BlockPos(3, 1, 4), "plan");
		helper.startSequence().thenExecuteAfter(2, () -> {
			source.setPlan(plan());
			helper.assertTrue(source.setOffset(new BlockPos(2, 3, 4)) && source.setRotationIndex(5), "place du plan de départ");
			copyFrom(helper, player, source);
			helper.assertValueEqual(paste(helper, player, empty), new Result(Op.PASTE, Outcome.DONE, 0, 0, 0, 1, 0), "projecteur vide");
			helper.assertTrue(empty.plan() == null, "le plan a été copié");
			empty.setPlan(plan());
			UUID planId = empty.plan().id();
			helper.assertValueEqual(paste(helper, player, empty), SettingsCopyGameTests.pasted(true), "projecteur chargé");
			helper.assertValueEqual(empty.offset(), new BlockPos(2, 3, 4), "position collée");
			helper.assertValueEqual(empty.rotationIndex(), 5, "rotation collée");
			helper.assertValueEqual(empty.plan().id(), planId, "le plan du bloc visé");
		}).thenSucceed();
	}

	/** Intensité négative d'un générateur de vaisseau : hors bornes au sol, refusée et comptée ; les dimensions passent. */
	@GameTest(environment = TopologyTests.NO_GRAVITY, structure = TopologyTests.WIDE, maxTicks = 60)
	public void valueOutOfTargetBoundsRefused(GameTestHelper helper) {
		ShipBlockStorage storage = new ShipBlockStorage();
		storage.setBlockState(BlockPos.ZERO, DockingTests.armor());
		storage.setBlockState(new BlockPos(0, 1, 0), ModBlocks.GRAVITY_GENERATOR.defaultBlockState());
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(8, 3, 8));
		TestCleanups.always(helper, ship::discard);
		GravityGeneratorBlockEntity ground = place(helper, new BlockPos(4, 1, 8), ModBlocks.GRAVITY_GENERATOR, GravityGeneratorBlockEntity.class);
		ServerPlayer player = SettingsCopyGameTests.player(helper, new BlockPos(6, 3, 8), "gravite");
		helper.startSequence().thenExecuteAfter(2, () -> {
			GravityGeneratorBlockEntity aboard = TopologyTests.hosted(helper, ship, new BlockPos(0, 1, 0), GravityGeneratorBlockEntity.class);
			aboard.configure(3, 2, 5, -0.5F, true);
			ground.configure(1, 1, 1, 0.35F, false);
			copyFrom(helper, player, aboard);
			helper.assertValueEqual(paste(helper, player, ground), partlyRefused(), "de bord au sol");
			helper.assertTrue(ground.spec().strength() == 0.35F, "intensité gardée : " + ground.spec());
			helper.assertValueEqual(ground.configValue(GravityGeneratorBlockEntity.FIELD_HALF_Z), new ConfigValue.Num(5), "dimension collée");
			helper.assertFalse(ground.isEnabled(), "générateur mis en marche par le collage");
			aboard.configure(3, 2, 5, 0.35F, true);
			copyFrom(helper, player, aboard);
			helper.assertValueEqual(paste(helper, player, ground), SettingsCopyGameTests.pasted(false), "0,35 g déjà en place, malgré l'arrondi du float");
		}).thenSucceed();
	}

	// --- Rien ne part -----------------------------------------------------------------------------------------------------

	/**
	 * Piston avec sa tête, au repos : les réglages d'un piston qui sort y sont collés. Il est verrouillé, et sa tête n'a pas bougé après
	 * une seconde ; déverrouillé par le joueur, il part à la vitesse collée.
	 */
	@GameTest(maxTicks = 300)
	public void pastedJointWaitsForThePlayer(GameTestHelper helper) {
		JointBaseBlockEntity target = JointTests.worldBase(helper, new BlockPos(2, 1, 2), ModBlocks.PISTON, Direction.UP, 1);
		JointBaseBlockEntity source = place(helper, new BlockPos(6, 1, 6), ModBlocks.PISTON, JointBaseBlockEntity.class);
		source.setAutoHead(false);
		ServerPlayer player = SettingsCopyGameTests.player(helper, new BlockPos(5, 1, 3), "piston");
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(JointTests.head(helper, target) != null && target.hasHead(), "piston sans tête"))
			.thenExecute(() -> {
				source.setLimits(0.0, 2.0);
				source.setVelocity(1.0);
				copyFrom(helper, player, source);
				helper.assertValueEqual(paste(helper, player, target), SettingsCopyGameTests.pasted(true), "collage");
				helper.assertTrue(target.isLocked(), "piston pas verrouillé");
				helper.assertTrue(target.hasHead() && target.autoHead(), "tête détachée, ou tête automatique changée par le collage");
				helper.assertTrue(target.velocity() == 1.0 && target.upper() == 2.0, "vitesse et limite collées");
			})
			.thenExecuteAfter(20, () -> {
				helper.assertValueEqual(target.value(), 0.0, "le piston est sorti tout seul");
				target.setLocked(false);
			})
			.thenExecuteAfter(10, () -> {
				helper.assertTrue(target.value() > 0.1, "déverrouillé, le piston ne part pas : " + target.value());
				JointTests.discardHead(helper, target);
			})
			.thenSucceed();
	}

	/**
	 * Capteur qui voit quelqu'un, condition déjà remplie, minuterie à l'arrêt, en marche, en boucle (son « démarrer » attend le tick
	 * suivant), déclenchée (de même) ou armée pour plus tard : aucun collage ne joue une liste, tout de suite ou dans les deux secondes,
	 * et chaque minuterie est arrêtée. La lampe que ces listes allumeraient reste éteinte.
	 */
	@GameTest(maxTicks = 100)
	public void pastingFiresNothing(GameTestHelper helper) {
		floor(helper, 0, 7, 7);
		BlockPos battery = battery(helper, new BlockPos(0, 2, 0));
		InteriorLightBlockEntity light = place(helper, new BlockPos(7, 2, 7), ModBlocks.INTERIOR_LIGHT, InteriorLightBlockEntity.class);
		light.setEnabled(false);
		TimerBlockEntity[] timers = new TimerBlockEntity[2];
		SensorBlockEntity[] sensors = new SensorBlockEntity[2];
		EventControllerBlockEntity[] events = new EventControllerBlockEntity[2];
		List<BlockPos> all = new ArrayList<>(List.of(battery, new BlockPos(7, 2, 7)));
		for (int i = 0; i < 2; i++) {
			timers[i] = place(helper, new BlockPos(2 + 2 * i, 2, 0), ModBlocks.TIMER_BLOCK, TimerBlockEntity.class);
			sensors[i] = place(helper, new BlockPos(2 + 2 * i, 2, 2), ModBlocks.SENSOR, SensorBlockEntity.class);
			events[i] = place(helper, new BlockPos(2 + 2 * i, 2, 4), ModBlocks.EVENT_CONTROLLER, EventControllerBlockEntity.class);
			all.addAll(List.of(new BlockPos(2 + 2 * i, 2, 0), new BlockPos(2 + 2 * i, 2, 2), new BlockPos(2 + 2 * i, 2, 4)));
		}
		List<BlockPos> busyAt = List.of(new BlockPos(6, 2, 0), new BlockPos(6, 2, 2), new BlockPos(6, 2, 4), new BlockPos(0, 2, 4));
		List<TimerBlockEntity> busy = busyAt.stream().map(pos -> place(helper, pos, ModBlocks.TIMER_BLOCK, TimerBlockEntity.class)).toList();
		int[] fired = new int[busy.size()];
		all.addAll(busyAt);
		ServerPlayer player = SettingsCopyGameTests.player(helper, new BlockPos(3, 2, 3), "calme");
		SettingsCopyGameTests.whenJoined(helper, all)
			.thenWaitUntil(() -> helper.assertTrue(events[1].isPowered() && sensors[1].isPowered() && timers[1].isPowered()
				&& busy.stream().allMatch(TimerBlockEntity::isPowered), "pas encore alimentés"))
			.thenExecute(() -> {
				ActionList on = list(new ActionSlot(ref(light), "on"));
				for (int i = 0; i < SensorBox.COUNT; i++) {
					sensors[1].setExtent(i, 0);
				}
				sensors[1].setFilters(SensorBlockEntity.OWNER_CREW);
				timers[0].setDelayTicks(20);
				timers[0].setActionList(0, on);
				helper.assertTrue(timers[0].start(), "minuterie copiée en marche");
				copyFrom(helper, player, timers[0]);
				timers[0].stop();
				helper.assertValueEqual(paste(helper, player, timers[1]), SettingsCopyGameTests.pasted(true), "minuterie");
				helper.assertFalse(timers[1].running() || timers[1].triggerArmed(), "minuterie démarrée par le collage");
				keepBusy(helper, busy);
				for (int i = 0; i < busy.size(); i++) {
					fired[i] = busy.get(i).fired();
					helper.assertValueEqual(paste(helper, player, busy.get(i)), SettingsCopyGameTests.pasted(true), "minuterie occupée " + i);
					helper.assertFalse(busy.get(i).running() || busy.get(i).triggerArmed(), "minuterie occupée " + i + " : pas arrêtée par le collage");
				}

				sensors[0].setEnabled(false);
				for (int i = 0; i < SensorBox.COUNT; i++) {
					sensors[0].setExtent(i, 6);
				}
				sensors[0].setFilters(SensorBlockEntity.OWNER_CREW | SensorBlockEntity.OTHER_PLAYERS);
				sensors[0].setActionList(SensorBlockEntity.LIST_DETECT, on);
				copyFrom(helper, player, sensors[0]);
				helper.assertValueEqual(paste(helper, player, sensors[1]), SettingsCopyGameTests.pasted(true), "capteur");
				helper.assertTrue(sensors[1].active(), "le capteur collé doit déjà voir le joueur, ou ce test ne vérifie rien");

				events[0].setEnabled(false);
				events[0].configureCondition("charge", EventCondition.Comparator.AT_LEAST, 0.0, EventCondition.Combine.ANY);
				events[0].addTarget(ref(helper.getBlockEntity(battery, SEBlockEntity.class)));
				events[0].setActionList(EventControllerBlockEntity.LIST_MET, on);
				copyFrom(helper, player, events[0]);
				helper.assertValueEqual(paste(helper, player, events[1]), SettingsCopyGameTests.pasted(true), "contrôleur");
				helper.assertValueEqual(events[1].targets(), events[0].targets(), "cibles du contrôleur");
				helper.assertTrue(events[1].active(), "la condition collée doit déjà être remplie, ou ce test ne vérifie rien");
				helper.assertFalse(light.isEnabled(), "lampe allumée par un collage");
			})
			.thenExecuteAfter(40, () -> {
				helper.assertFalse(light.isEnabled(), "lampe allumée dans les deux secondes qui suivent un collage");
				for (int i = 0; i < busy.size(); i++) {
					helper.assertFalse(busy.get(i).running(), "minuterie occupée " + i + " : repartie seule");
					helper.assertValueEqual(busy.get(i).fired(), fired[i], "déclenchements de la minuterie occupée " + i);
				}
				// Les listes collées sont bien celles-là : la minuterie démarrée par le joueur allume la lampe.
				helper.assertTrue(timers[1].start(), "minuterie démarrée par le joueur");
			})
			.thenWaitUntil(() -> helper.assertTrue(light.isEnabled(), "liste collée sans effet"))
			.thenSucceed();
	}

	/**
	 * Met ces minuteries au travail, chacune à sa façon : en marche ; en boucle, au tick où elle se relance (« démarrer » attend le tick
	 * suivant) ; déclenchée, de même ; déclenchée trop tôt, donc armée pour plus tard.
	 */
	private static void keepBusy(GameTestHelper helper, List<TimerBlockEntity> timers) {
		helper.assertTrue(timers.get(0).start(), "minuterie en marche");
		TimerBlockEntity loop = timers.get(1);
		loop.setActionList(0, list(new ActionSlot(ref(loop), "start")));
		for (int i = 1; i <= 2; i++) {
			TimerBlockEntity timer = timers.get(i);
			helper.assertValueEqual(ActionService.perform(timer.gridContext(), new Agent.BlockAgent(timer), new ActionSlot(ref(timer), i == 1 ? "start" : "trigger_now")),
				ActionService.Result.DEFERRED, "action de la minuterie " + i + " en attente");
		}
		TimerBlockEntity armed = timers.get(3);
		armed.triggerNow(new Agent.BlockAgent(armed));
		armed.triggerNow(new Agent.BlockAgent(armed));
		helper.assertTrue(armed.triggerArmed(), "déclenchement armé");
	}

	/** Programme périodique collé : le texte et la fréquence arrivent, il reste arrêté jusqu'à « Exécuter » ; un texte trop long est refusé, un texte
	 * vide n'efface rien et n'arrête pas le programme en place.
	 */
	@GameTest(maxTicks = 100)
	public void pastedProgramIsStopped(GameTestHelper helper) {
		floor(helper, 0, 7, 4);
		BlockPos battery = battery(helper, new BlockPos(0, 2, 0));
		BlockPos from = new BlockPos(2, 2, 2);
		BlockPos to = new BlockPos(5, 2, 2);
		ProgrammableBlockEntity source = place(helper, from, ModBlocks.PROGRAMMABLE_BLOCK, ProgrammableBlockEntity.class);
		ProgrammableBlockEntity target = place(helper, to, ModBlocks.PROGRAMMABLE_BLOCK, ProgrammableBlockEntity.class);
		ServerPlayer player = SettingsCopyGameTests.player(helper, new BlockPos(3, 2, 4), "code");
		String text = "echo(\"bonjour\")";
		int[] runs = new int[1];
		BlockPos empty = new BlockPos(7, 2, 0);
		ProgrammableBlockEntity blank = place(helper, empty, ModBlocks.PROGRAMMABLE_BLOCK, ProgrammableBlockEntity.class);
		SettingsCopyGameTests.whenJoined(helper, List.of(battery, from, to, empty))
			.thenWaitUntil(() -> helper.assertTrue(target.isPowered(), "pas encore alimenté"))
			.thenExecute(() -> {
				source.stop();
				source.setSource(text);
				source.setFrequency(ProgrammableBlockEntity.Frequency.TICK_1);
				copyFrom(helper, player, source);
				int limit = ProgramSettings.sourceMaxChars;
				try {
					ProgramSettings.sourceMaxChars = 4;
					helper.assertValueEqual(paste(helper, player, target), partlyRefused(), "texte trop long pour ce serveur");
				} finally {
					ProgramSettings.sourceMaxChars = limit;
				}
				helper.assertValueEqual(target.source(), "", "texte refusé");
				helper.assertTrue(target.stopped(), "collé en partie : le programme doit être arrêté");
				helper.assertValueEqual(paste(helper, player, target), SettingsCopyGameTests.pasted(true), "collage");
				helper.assertValueEqual(target.source(), text, "texte collé");
				helper.assertValueEqual(target.frequency(), ProgrammableBlockEntity.Frequency.TICK_1, "fréquence collée");
				helper.assertTrue(target.stopped(), "programme pas arrêté");
				runs[0] = target.runs();

				open(helper, player, blank);
				helper.assertValueEqual(send(player, Op.COPY), SettingsCopyGameTests.nothing(Op.COPY, Outcome.DONE), "copie d'un bloc sans programme");
				source.runFromEditor("");
				helper.assertValueEqual(paste(helper, player, source), SettingsCopyGameTests.nothing(Op.PASTE, Outcome.EMPTY_PROGRAM), "programme vide");
				helper.assertValueEqual(source.source(), text, "programme effacé par un collage vide");
				helper.assertValueEqual(source.frequency(), ProgrammableBlockEntity.Frequency.TICK_1, "fréquence changée par un collage refusé");
				helper.assertFalse(source.stopped(), "programme arrêté par un collage refusé");
				source.stop();
			})
			.thenExecuteAfter(20, () -> {
				helper.assertValueEqual(target.runs(), runs[0], "lancements après le collage");
				RateLimits.forget(player);
				helper.assertTrue(target.runFromEditor(""), "« Exécuter »");
			})
			.thenWaitUntil(() -> helper.assertTrue(target.runs() > runs[0], "programme jamais lancé"))
			.thenExecute(target::stop)
			.thenSucceed();
	}

	// --- Listes d'actions ---------------------------------------------------------------------------------------------------

	/**
	 * Même construction : cible par identifiant, groupe et vaisseau entier sont gardés, « la minuterie elle-même » devient celle où l'on
	 * colle. L'action sur la lampe d'un autre joueur, que le joueur ne pourrait pas choisir ici, laisse son emplacement vide ; le
	 * contrôleur perd de même la cible qu'il ne pourrait pas lire.
	 */
	@GameTest(environment = TopologyTests.PROTECTION, maxTicks = 60)
	public void listsPastedInTheSameConstruct(GameTestHelper helper) {
		floor(helper, 0, 7, 7);
		List<BlockPos> all = List.of(new BlockPos(1, 2, 1), new BlockPos(4, 2, 1), new BlockPos(1, 2, 4), new BlockPos(4, 2, 4), new BlockPos(1, 2, 6),
			new BlockPos(4, 2, 6));
		TimerBlockEntity source = place(helper, all.get(0), ModBlocks.TIMER_BLOCK, TimerBlockEntity.class);
		TimerBlockEntity target = place(helper, all.get(1), ModBlocks.TIMER_BLOCK, TimerBlockEntity.class);
		EventControllerBlockEntity event = place(helper, all.get(2), ModBlocks.EVENT_CONTROLLER, EventControllerBlockEntity.class);
		EventControllerBlockEntity otherEvent = place(helper, all.get(3), ModBlocks.EVENT_CONTROLLER, EventControllerBlockEntity.class);
		InteriorLightBlockEntity mine = place(helper, all.get(4), ModBlocks.INTERIOR_LIGHT, InteriorLightBlockEntity.class);
		InteriorLightBlockEntity foreign = place(helper, all.get(5), ModBlocks.INTERIOR_LIGHT, InteriorLightBlockEntity.class);
		ServerPlayer player = SettingsCopyGameTests.player(helper, new BlockPos(3, 2, 3), "listes");
		ServerPlayer stranger = SettingsCopyGameTests.player(helper, new BlockPos(6, 2, 3), "voisin");
		SettingsCopyGameTests.whenJoined(helper, all).thenExecute(() -> {
			for (SEBlockEntity own : List.of(source, target, event, otherEvent, mine)) {
				own.setPlacer(player.getUUID());
			}
			foreign.setPlacer(stranger.getUUID());
			mine.addGroup(GROUP);
			ActionSlot block = new ActionSlot(ref(mine), "on");
			ActionSlot group = new ActionSlot(new ActionTarget.GroupRef(GROUP), "off");
			source.setActionList(0, list(block, group, new ActionSlot(ref(source), "start")));
			copyFrom(helper, player, source);
			helper.assertValueEqual(paste(helper, player, target), SettingsCopyGameTests.pasted(true), "listes permises");
			ActionList allowed = list(block, group, new ActionSlot(ref(target), "start"));
			helper.assertValueEqual(target.actionList(0), allowed, "liste collée");

			target.setActionList(0, ActionList.EMPTY);
			source.setActionList(0, source.actionList(0).with(3, Optional.of(new ActionSlot(ref(foreign), "on"))));
			copyFrom(helper, player, source);
			helper.assertValueEqual(paste(helper, player, target), partlyRefused(), "lampe d'un autre joueur");
			helper.assertValueEqual(target.actionList(0), allowed, "l'action sur la lampe d'autrui a été collée");

			event.addTarget(ref(mine));
			event.addTarget(ref(foreign));
			event.addTarget(new ActionTarget.GroupRef(GROUP));
			copyFrom(helper, player, event);
			helper.assertValueEqual(paste(helper, player, otherEvent), partlyRefused(), "contrôleur : lampe d'un autre joueur");
			helper.assertValueEqual(otherEvent.targets(), List.of(ref(mine), new ActionTarget.GroupRef(GROUP)), "cibles du contrôleur");
			helper.assertFalse(foreign.isEnabled() != mine.isEnabled(), "une lampe a changé d'état");
		}).thenSucceed();
	}

	/**
	 * Un coéquipier a déjà mis sur le bloc visé une action, et une cible, sur une lampe que le colleur ne peut pas commander : recoller la
	 * même chose ne les retire pas, même quand un autre réglage change. Ailleurs que là où elles sont déjà, elles restent refusées.
	 */
	@GameTest(environment = TopologyTests.PROTECTION, maxTicks = 60)
	public void pastingTheSameAgainRemovesNothing(GameTestHelper helper) {
		floor(helper, 0, 7, 7);
		List<BlockPos> all = List.of(new BlockPos(1, 2, 1), new BlockPos(4, 2, 1), new BlockPos(1, 2, 4), new BlockPos(4, 2, 4), new BlockPos(4, 2, 6));
		TimerBlockEntity source = place(helper, all.get(0), ModBlocks.TIMER_BLOCK, TimerBlockEntity.class);
		TimerBlockEntity target = place(helper, all.get(1), ModBlocks.TIMER_BLOCK, TimerBlockEntity.class);
		EventControllerBlockEntity event = place(helper, all.get(2), ModBlocks.EVENT_CONTROLLER, EventControllerBlockEntity.class);
		EventControllerBlockEntity otherEvent = place(helper, all.get(3), ModBlocks.EVENT_CONTROLLER, EventControllerBlockEntity.class);
		InteriorLightBlockEntity foreign = place(helper, all.get(4), ModBlocks.INTERIOR_LIGHT, InteriorLightBlockEntity.class);
		ServerPlayer player = SettingsCopyGameTests.player(helper, new BlockPos(3, 2, 3), "colleur");
		ServerPlayer mate = SettingsCopyGameTests.player(helper, new BlockPos(6, 2, 3), "coequipier");
		SettingsCopyGameTests.whenJoined(helper, all).thenExecute(() -> {
			for (SEBlockEntity own : List.of(source, target, event, otherEvent)) {
				own.setPlacer(player.getUUID());
			}
			foreign.setPlacer(mate.getUUID());
			ActionList list = list(new ActionSlot(ref(foreign), "on"));
			source.setActionList(0, list);
			target.setActionList(0, list);
			event.addTarget(ref(foreign));
			otherEvent.addTarget(ref(foreign));
			copyFrom(helper, player, source);
			helper.assertValueEqual(paste(helper, player, target), SettingsCopyGameTests.pasted(false), "même liste");
			helper.assertValueEqual(target.actionList(0), list, "action du coéquipier retirée");
			source.setDelayTicks(target.delayTicks() + 20);
			source.setActionList(0, list.with(1, Optional.of(new ActionSlot(ref(foreign), "off"))));
			copyFrom(helper, player, source);
			helper.assertValueEqual(paste(helper, player, target), partlyRefused(), "autre délai, et une action de plus sur cette lampe");
			helper.assertValueEqual(target.actionList(0), list, "action du coéquipier gardée, la nouvelle refusée");

			copyFrom(helper, player, event);
			helper.assertValueEqual(paste(helper, player, otherEvent), SettingsCopyGameTests.pasted(false), "même cible");
			helper.assertValueEqual(otherEvent.targets(), List.of(ref(foreign)), "cible du coéquipier retirée");
		}).thenSucceed();
	}

	/**
	 * Autre construction : le groupe est repris par son nom et agit sur les blocs d'ici, l'identifiant du bloc d'origine est gardé et
	 * s'affiche comme une cible disparue. Jouée, la liste n'atteint jamais la première construction.
	 */
	@GameTest(environment = TopologyTests.PROTECTION, structure = TopologyTests.WIDE, maxTicks = 120)
	public void listsPastedInAnotherConstruct(GameTestHelper helper) {
		floor(helper, 0, 4, 4);
		floor(helper, 8, 12, 4);
		TimerBlockEntity[] timers = new TimerBlockEntity[2];
		InteriorLightBlockEntity[] lights = new InteriorLightBlockEntity[2];
		List<List<BlockPos>> grids = new ArrayList<>();
		for (int i = 0; i < 2; i++) {
			BlockPos timer = new BlockPos(1 + 8 * i, 2, 1);
			timers[i] = place(helper, timer, ModBlocks.TIMER_BLOCK, TimerBlockEntity.class);
			lights[i] = place(helper, timer.south(2), ModBlocks.INTERIOR_LIGHT, InteriorLightBlockEntity.class);
			grids.add(List.of(timer, timer.south(2), battery(helper, timer.east(2))));
		}
		ServerPlayer player = SettingsCopyGameTests.player(helper, new BlockPos(6, 2, 4), "ailleurs");
		SettingsCopyGameTests.whenJoined(helper, grids.getFirst())
			.thenWaitUntil(() -> helper.assertTrue(timers[0].isPowered() && timers[1].isPowered(), "pas encore alimentées"))
			.thenExecute(() -> {
				helper.assertTrue(timers[0].gridContext().grid() != timers[1].gridContext().grid(), "deux constructions attendues");
				for (int i = 0; i < 2; i++) {
					lights[i].setPlacer(player.getUUID());
					timers[i].setPlacer(player.getUUID());
					lights[i].addGroup(GROUP);
					lights[i].setEnabled(false);
				}
				ActionList copied = list(new ActionSlot(ref(lights[0]), "on"), new ActionSlot(new ActionTarget.GroupRef(GROUP), "on"));
				timers[0].setActionList(0, copied);
				copyFrom(helper, player, timers[0]);
				helper.assertValueEqual(paste(helper, player, timers[1]), SettingsCopyGameTests.pasted(true), "autre construction");
				helper.assertValueEqual(timers[1].actionList(0), copied, "groupe et cible disparue gardés");
				helper.assertTrue(timers[1].triggerNow(new Agent.PlayerAgent(player)), "déclenchement par le joueur");
			})
			.thenWaitUntil(() -> helper.assertTrue(lights[1].isEnabled(), "le groupe d'ici n'a pas agi"))
			.thenExecuteAfter(5, () -> helper.assertFalse(lights[0].isEnabled(), "la lampe de l'autre construction a été allumée"))
			.thenSucceed();
	}

	/** Trieur : « Coller » donne la liste d'objets, emplacement par emplacement ; « Appliquer à tous » n'y touche pas. */
	@GameTest(maxTicks = 60)
	public void sorterListFollowsPasteOnly(GameTestHelper helper) {
		floor(helper, 0, 7, 3);
		BlockPos from = new BlockPos(1, 2, 1);
		BlockPos to = new BlockPos(5, 2, 1);
		ConveyorSorterBlockEntity source = place(helper, from, ModBlocks.CONVEYOR_SORTER, ConveyorSorterBlockEntity.class);
		ConveyorSorterBlockEntity target = place(helper, to, ModBlocks.CONVEYOR_SORTER, ConveyorSorterBlockEntity.class);
		ServerPlayer player = SettingsCopyGameTests.player(helper, new BlockPos(3, 2, 3), "tri");
		SettingsCopyGameTests.whenJoined(helper, List.of(from, to)).thenExecute(() -> {
			source.setFilterSlot(0, new ItemStack(Items.IRON_INGOT));
			source.setFilterSlot(17, new ItemStack(Items.COAL));
			source.setRequests(!target.requests());
			target.setFilterSlot(3, new ItemStack(Items.DIRT));
			copyFrom(helper, player, source);
			helper.assertValueEqual(send(player, Op.APPLY_ALL), new Result(Op.APPLY_ALL, Outcome.DONE, 1, 0, 0, 0, 0), "à tous");
			helper.assertValueEqual(target.requests(), source.requests(), "demandes reportées");
			helper.assertTrue(target.filter().get(3).is(Items.DIRT) && target.filter().get(0).isEmpty(), "« Appliquer à tous » a changé la liste");
			helper.assertValueEqual(paste(helper, player, target), SettingsCopyGameTests.pasted(true), "collage");
			for (int slot = 0; slot < SorterFilter.SIZE; slot++) {
				helper.assertTrue(ItemStack.matches(target.filter().get(slot), source.filter().get(slot)), "emplacement " + slot);
			}
		}).thenSucceed();
	}

	/** Trieur allumé dont la liste vide ne laissait rien passer : la liste collée ne le fait pas partir. S'il triait déjà, il continue. */
	@GameTest(maxTicks = 60)
	public void pasteNeverStartsASorter(GameTestHelper helper) {
		floor(helper, 0, 7, 3);
		BlockPos from = new BlockPos(1, 2, 1);
		BlockPos resting = new BlockPos(3, 2, 1);
		BlockPos sorting = new BlockPos(5, 2, 1);
		ConveyorSorterBlockEntity source = place(helper, from, ModBlocks.CONVEYOR_SORTER, ConveyorSorterBlockEntity.class);
		ConveyorSorterBlockEntity idle = place(helper, resting, ModBlocks.CONVEYOR_SORTER, ConveyorSorterBlockEntity.class);
		ConveyorSorterBlockEntity busy = place(helper, sorting, ModBlocks.CONVEYOR_SORTER, ConveyorSorterBlockEntity.class);
		source.setBlacklist(true);
		busy.setFilterSlot(3, new ItemStack(Items.DIRT));
		ServerPlayer player = SettingsCopyGameTests.player(helper, new BlockPos(3, 2, 3), "tri-repos");
		SettingsCopyGameTests.whenJoined(helper, List.of(from, resting, sorting)).thenIdle(2).thenExecute(() -> {
			copyFrom(helper, player, source);
			for (ConveyorSorterBlockEntity target : List.of(idle, busy)) {
				helper.assertValueEqual(paste(helper, player, target), SettingsCopyGameTests.pasted(true), "collage");
				helper.assertTrue(target.filter().blacklist() && target.filter().get(3).isEmpty(), "liste et sens collés");
			}
			helper.assertFalse(idle.isEnabled(), "un trieur au repos est parti tout seul");
			helper.assertTrue(busy.isEnabled(), "un trieur en marche a été éteint");
		}).thenSucceed();
	}

	/** Connecteur : « Éjecter » détruit des objets et ne se colle pas ; le reste, et les autres modes, oui. */
	@GameTest(maxTicks = 60)
	public void ejectModeIsNeverPasted(GameTestHelper helper) {
		floor(helper, 0, 7, 3);
		BlockPos from = new BlockPos(1, 2, 1);
		BlockPos to = new BlockPos(5, 2, 1);
		ConnectorBlockEntity source = place(helper, from, ModBlocks.CONNECTOR, ConnectorBlockEntity.class);
		ConnectorBlockEntity target = place(helper, to, ModBlocks.CONNECTOR, ConnectorBlockEntity.class);
		ServerPlayer player = SettingsCopyGameTests.player(helper, new BlockPos(3, 2, 3), "ejecter");
		SettingsCopyGameTests.whenJoined(helper, List.of(from, to)).thenExecute(() -> {
			source.setAutoLock(!target.autoLock());
			source.setTransferMode(TransferMode.EJECT);
			copyFrom(helper, player, source);
			helper.assertValueEqual(paste(helper, player, target), partlyRefused(), "collage d'un connecteur Éjecter");
			helper.assertValueEqual(target.transferMode(), TransferMode.NORMAL, "mode gardé");
			helper.assertValueEqual(target.autoLock(), source.autoLock(), "verrouillage automatique collé");
			source.setTransferMode(TransferMode.DRAIN);
			copyFrom(helper, player, source);
			helper.assertValueEqual(paste(helper, player, target), SettingsCopyGameTests.pasted(true), "collage d'un connecteur Vider");
			helper.assertValueEqual(target.transferMode(), TransferMode.DRAIN, "mode collé");
		}).thenSucceed();
	}

	/** Commande à distance : mode et vitesse, jamais les points ni la mise en route. */
	@GameTest(maxTicks = 60)
	public void remoteControlKeepsItsRoute(GameTestHelper helper) {
		RemoteControlBlockEntity source = place(helper, new BlockPos(1, 1, 1), ModBlocks.REMOTE_CONTROL, RemoteControlBlockEntity.class);
		RemoteControlBlockEntity target = place(helper, new BlockPos(5, 1, 1), ModBlocks.REMOTE_CONTROL, RemoteControlBlockEntity.class);
		ServerPlayer player = SettingsCopyGameTests.player(helper, new BlockPos(3, 1, 4), "drone");
		helper.startSequence().thenExecuteAfter(2, () -> {
			Agent agent = new Agent.PlayerAgent(player);
			helper.assertTrue(source.addWaypoint(agent, "10 80 10") && target.addWaypoint(agent, "20 90 20"), "points de départ");
			var route = target.autopilot().points();
			source.setSpeedLimit(17.0);
			source.configure(player, RemoteControlBlockEntity.FIELD_MODE, new ConfigValue.Num(1));
			copyFrom(helper, player, source);
			helper.assertValueEqual(paste(helper, player, target), SettingsCopyGameTests.pasted(true), "collage");
			helper.assertValueEqual(target.autopilot().speed(), 17.0, "vitesse collée");
			helper.assertValueEqual(target.autopilot().routeMode(), source.autopilot().routeMode(), "mode collé");
			helper.assertValueEqual(target.autopilot().points(), route, "points du bloc visé");
			helper.assertFalse(target.autopilot().engaged(), "pilote automatique engagé par le collage");
		}).thenSucceed();
	}
}
