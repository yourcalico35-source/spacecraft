package com.spacecraft.test;

import com.spacecraft.SpaceCraft;
import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.block.SEEntityBlock;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.content.blockentity.CargoContainerBlockEntity;
import com.spacecraft.content.blockentity.MachineBlockEntity;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.content.blockentity.comms.TransmitterBlockEntity;
import com.spacecraft.content.blockentity.life.GravityGeneratorBlockEntity;
import com.spacecraft.content.blockentity.power.HydrogenEngineBlockEntity;
import com.spacecraft.content.blockentity.power.ReactorBlockEntity;
import com.spacecraft.content.blockentity.ship.ThrusterBlockEntity;
import com.spacecraft.content.menu.BatteryMenu;
import com.spacecraft.content.menu.BlockConfigMenu;
import com.spacecraft.core.OreType;
import com.spacecraft.grid.GridContext;
import com.spacecraft.logic.ActionArg;
import com.spacecraft.logic.ActionDef;
import com.spacecraft.logic.ActionService;
import com.spacecraft.logic.ActionSlot;
import com.spacecraft.logic.ActionTarget;
import com.spacecraft.logic.Agent;
import com.spacecraft.logic.ArgType;
import com.spacecraft.logic.BlockActions;
import com.spacecraft.logic.BlockLocator;
import com.spacecraft.logic.CommonFields;
import com.spacecraft.logic.GridAgent;
import com.spacecraft.logic.GridKey;
import com.spacecraft.logic.LogicSettings;
import com.spacecraft.logic.PropertyRegistry;
import com.spacecraft.logic.config.BlockConfigService;
import com.spacecraft.logic.config.CommonConfig;
import com.spacecraft.logic.config.ConfigValue;
import com.spacecraft.network.payload.BlockConfigPayload;
import com.spacecraft.registry.ModBlockEntities;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.ModItems;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.assembly.LocalMapping;
import com.spacecraft.ship.assembly.MergeService;
import com.spacecraft.ship.assembly.ShipAssembler;
import com.spacecraft.ship.assembly.ShipOperationResult;
import com.spacecraft.ship.control.PilotInput;
import com.spacecraft.ship.math.AxisRotation;
import com.spacecraft.ship.storage.ShipBlockStorage;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.fabricmc.fabric.api.entity.FakePlayer;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.SimpleMenuProvider;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.TagValueInput;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.scores.PlayerTeam;
import org.joml.Quaterniond;
import org.joml.Vector3d;

/**
 * Socle P9 (lot S, P9_DESIGN §4, §18 « Lot S ») : marche/arrêt commun (champs P6b relus, sites de travail : propulseurs,
 * raffinerie), actions et propriétés dans le monde et à bord (identifiant, groupe, grille, cible absente, plafond, file
 * différée sans récursion), configuration générique par le payload validé (renommage, groupes, mode de charge, débit,
 * droits avec la protection active), ouverture de l'écran, agent serveur au propriétaire, et identifiants et groupes qui
 * survivent à une vraie scission puis une vraie fusion.
 */
public class LogicGameTests {
	private static final String PROTECTION = TopologyTests.PROTECTION;
	private static final String NO_GRAVITY = TopologyTests.NO_GRAVITY;
	/**
	 * Actions de test ajoutées aux batteries (visibles aussi dans les tests client) : leurs libellés sont traduits par le mod
	 * de test ({@code assets/spacecraft-test/lang}), pas par le mod.
	 */
	static final Set<String> TEST_ACTIONS = Set.of("test_pulse", "test_ping", LogicAuditGameTests.THROW, LogicAuditGameTests.THROW_LATER);

	/** « Mod de protection » de test : joueurs dont l'utilisation des blocs du monde est refusée. */
	private static final Set<UUID> DENY_USE = ConcurrentHashMap.newKeySet();
	/** Exécutions des actions de test, par bloc. */
	private static final Map<SEBlockEntity, List<Long>> RUNS = Collections.synchronizedMap(new IdentityHashMap<>());
	/** Partenaire de la boucle « ping » (bloc → bloc à relancer). */
	private static final Map<SEBlockEntity, SEBlockEntity> PING_PARTNER = Collections.synchronizedMap(new IdentityHashMap<>());

	static {
		UseBlockCallback.EVENT.register((player, level, hand, hit) -> DENY_USE.contains(player.getUUID()) ? InteractionResult.FAIL : InteractionResult.PASS);
		// Actions de test (types de batterie seulement) : « pulse » différée qui compte ; « ping » différée qui relance son
		// partenaire (minuteries A → B → A).
		BlockActions.register(ModBlockEntities.BATTERY, List.of(
			ActionDef.deferred("test_pulse", ArgType.NONE, call -> record(call.block())),
			ActionDef.deferred("test_ping", ArgType.NONE, call -> {
				record(call.block());
				SEBlockEntity partner = PING_PARTNER.get(call.block());
				if (partner != null) {
					ActionService.perform(call.context(), new Agent.BlockAgent(call.block()),
						new ActionSlot(new ActionTarget.BlockRef(partner.blockId()), "test_ping"));
				}
				return true;
			})));
	}

	private static boolean record(SEBlockEntity blockEntity) {
		RUNS.computeIfAbsent(blockEntity, key -> new ArrayList<>()).add((long) blockEntity.getLevel().getServer().getTickCount());
		return true;
	}

	private static String uniqueName(String prefix) {
		return prefix + "-" + UUID.randomUUID().toString().substring(0, 6);
	}

	private static ActionService.Result act(SEBlockEntity source, ActionTarget target, String action) {
		return act(source, target, action, ActionArg.NONE);
	}

	private static ActionService.Result act(SEBlockEntity source, ActionTarget target, String action, ActionArg arg) {
		GridContext context = source.gridContext();
		if (context == null) {
			throw new AssertionError("source hors de toute grille : " + source);
		}
		return ActionService.perform(context, new Agent.BlockAgent(source), new ActionSlot(target, action, arg));
	}

	private static ActionTarget ref(SEBlockEntity blockEntity) {
		return new ActionTarget.BlockRef(blockEntity.blockId());
	}

	private static BlockConfigService.Outcome configure(ServerPlayer player, int fieldId, ConfigValue value) {
		return BlockConfigService.onConfig(player, new BlockConfigPayload(player.containerMenu.containerId, fieldId, value));
	}

	/** Coque : dalle (0..3, 0, 0..2) et une batterie en (1, 1, 1). */
	private static ShipBlockStorage deck() {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, new BlockPos(0, 0, 0), new BlockPos(3, 0, 2), TopologyTests.armor());
		storage.setBlockState(new BlockPos(1, 1, 1), ModBlocks.BATTERY.defaultBlockState());
		return storage;
	}

	// --- S1 : champs communs, sites de travail -----------------------------------------------------------

	/**
	 * NBT d'avant le lot S (clé {@code enabled} propre à quatre classes) : relu par le champ commun, sans migration, et
	 * réécrit sous la même clé ; à l'arrêt, ni production ni demande.
	 */
	@GameTest(maxTicks = 20)
	public void enabledFieldMigrates(GameTestHelper helper) {
		BlockPos reactorPos = new BlockPos(1, 1, 1);
		BlockPos beaconPos = new BlockPos(3, 1, 1);
		BlockPos gravityPos = new BlockPos(5, 1, 1);
		BlockPos enginePos = new BlockPos(1, 1, 3);
		helper.setBlock(reactorPos, ModBlocks.SMALL_REACTOR);
		helper.setBlock(beaconPos, ModBlocks.BEACON);
		helper.setBlock(gravityPos, ModBlocks.GRAVITY_GENERATOR.defaultBlockState().setValue(SEBlock.FACING, Direction.UP));
		helper.setBlock(enginePos, ModBlocks.HYDROGEN_ENGINE);
		List<SEBlockEntity> blocks = List.of(helper.getBlockEntity(reactorPos, ReactorBlockEntity.class),
			helper.getBlockEntity(beaconPos, TransmitterBlockEntity.class), helper.getBlockEntity(gravityPos, GravityGeneratorBlockEntity.class),
			helper.getBlockEntity(enginePos, HydrogenEngineBlockEntity.class));
		ServerLevel level = helper.getLevel();
		for (SEBlockEntity blockEntity : blocks) {
			CompoundTag legacy = new CompoundTag();
			legacy.putBoolean("enabled", false);
			legacy.putDouble("fuel", 0.4);
			legacy.putDouble("hydrogen", 100.0);
			legacy.putInt("range", 400);
			try (ProblemReporter.ScopedCollector reporter = new ProblemReporter.ScopedCollector(SpaceCraft.LOGGER)) {
				blockEntity.loadWithComponents(TagValueInput.create(reporter, level.registryAccess(), legacy));
			}
			helper.assertTrue(!blockEntity.isEnabled() && !blockEntity.isWorking(), "arrêt relu : " + blockEntity.getType());
			CompoundTag saved = blockEntity.saveWithoutMetadata(level.registryAccess());
			helper.assertTrue(saved.contains(CommonFields.ENABLED_KEY) && !saved.getBooleanOr(CommonFields.ENABLED_KEY, true),
				"réécrit sous la même clé : " + saved);
			blockEntity.setEnabled(true);
			try (ProblemReporter.ScopedCollector reporter = new ProblemReporter.ScopedCollector(SpaceCraft.LOGGER)) {
				blockEntity.loadWithComponents(TagValueInput.create(reporter, level.registryAccess(), saved));
			}
			helper.assertTrue(!blockEntity.isEnabled(), "rechargé : même état");
		}
		helper.assertValueEqual(((ReactorBlockEntity) blocks.get(0)).availableOutput(), 0.0, "réacteur arrêté : aucune sortie");
		helper.assertValueEqual(((TransmitterBlockEntity) blocks.get(1)).demand(), 0.0, "balise arrêtée : aucune demande");
		helper.assertValueEqual(((GravityGeneratorBlockEntity) blocks.get(2)).demand(), 0.0, "générateur arrêté : aucune demande");
		helper.assertValueEqual(((HydrogenEngineBlockEntity) blocks.get(3)).availableOutput(), 0.0, "moteur arrêté : aucune sortie");
		blocks.get(0).setEnabled(true);
		helper.assertTrue(((ReactorBlockEntity) blocks.get(0)).availableOutput() == 0.0 || blocks.get(0).isWorking(), "remis en marche");
		helper.succeed();
	}

	/**
	 * Vaisseau « croix » (gravité coupée) dont les propulseurs forment un groupe : arrêtés par une action de groupe, la
	 * commande « avant » ne le fait pas bouger et ils ne demandent rien ; remis en marche, il avance vers le nord.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 60)
	public void disabledThrusterGivesNoThrust(GameTestHelper helper) {
		// Propulseurs atmosphériques à empreinte (fiche 07) : la croix de 2 × longueur + 1 blocs toucherait les murs de barrières de la
		// zone (8 × 8 × 8) en avançant ; elle est construite au-dessus d'eux (propulseur du bas au-dessus du plafond), sans mur autour.
		BlockPos center = new BlockPos(3, 13, 3);
		Cockpits.place(helper, center, Direction.NORTH);
		// Poste de 6 cases : les propulseurs avant, arrière et du haut se posent après son nez, sa masse arrière et sa verrière.
		for (Direction direction : Direction.values()) {
			helper.setBlock(Cockpits.outside(center, Direction.NORTH, direction), AtmoThrusters.state(direction));
		}
		helper.setBlock(center.above().west(), ModBlocks.GYROSCOPE);
		helper.setBlock(center.above().east(), ModBlocks.BATTERY);
		helper.getBlockEntity(center.above().east(), BatteryBlockEntity.class).setStored(1.0);
		ShipOperationResult assembled = ShipAssembler.assemble(helper.getLevel(), helper.absolutePos(center));
		helper.assertTrue(assembled.success(), "assemblage");
		ShipEntity ship = assembled.ship();
		int reach = AtmoThrusters.length();
		// Le propulseur avant part du nez du poste : une case de plus vers le nord.
		BlockPos origin = center.offset(-reach, -reach, -reach - 1);
		BatteryBlockEntity battery = TopologyTests.hosted(helper, ship, center.above().east().subtract(origin), BatteryBlockEntity.class);
		List<ThrusterBlockEntity> thrusters = new ArrayList<>();
		for (Direction direction : Direction.values()) {
			ThrusterBlockEntity thruster = TopologyTests.hosted(helper, ship, Cockpits.outside(center, Direction.NORTH, direction).subtract(origin),
				ThrusterBlockEntity.class);
			thruster.addGroup("Propulseurs");
			thrusters.add(thruster);
		}
		helper.assertValueEqual(act(battery, new ActionTarget.GroupRef("Propulseurs"), "off"), ActionService.Result.OK, "groupe arrêté");
		for (ThrusterBlockEntity thruster : thrusters) {
			helper.assertTrue(!thruster.isEnabled() && !thruster.isWorking(), "propulseur arrêté");
		}
		PilotInput forward = new PilotInput(0, 0, 1, 0, 0, 0);
		helper.onEachTick(() -> ship.applyPilotInput(forward, false));
		helper.runAfterDelay(8, () -> {
			helper.assertTrue(Math.abs(ship.getVelocity().z()) < 1.0e-6, "arrêtés : aucune poussée, vitesse " + ship.getVelocity());
			for (ThrusterBlockEntity thruster : thrusters) {
				helper.assertValueEqual(thruster.demand(), 0.0, "arrêté : aucune demande");
			}
			helper.assertValueEqual(act(battery, new ActionTarget.GroupRef("Propulseurs"), "on"), ActionService.Result.OK, "groupe remis en marche");
		});
		helper.runAfterDelay(16, () -> {
			helper.assertValueEqual(ship.getCollisionBody().lastContactCount(), 0, "en marche : vol libre, sans contact");
			helper.assertTrue(ship.getVelocity().z() < -0.05, "en marche : le vaisseau avance vers le nord, vitesse " + ship.getVelocity());
			ship.discard();
			helper.succeed();
		});
	}

	/**
	 * Raffinerie du monde alimentée : arrêtée par une action, elle ne raffine ni ne demande rien ; remise en marche, elle produit
	 * (raffinerie de 2×4×2 cases, case principale (2,2,2), batterie contre son flanc est).
	 */
	@GameTest(maxTicks = 400)
	public void disabledRefineryStops(GameTestHelper helper) {
		BlockPos refineryPos = new BlockPos(2, 2, 2);
		helper.setBlock(refineryPos, ModBlocks.REFINERY);
		helper.setBlock(refineryPos.east(2), ModBlocks.BATTERY);
		BatteryBlockEntity battery = helper.getBlockEntity(refineryPos.east(2), BatteryBlockEntity.class);
		battery.setStored(1.0);
		double full = battery.stored();
		MachineBlockEntity refinery = helper.getBlockEntity(refineryPos, MachineBlockEntity.class);
		refinery.setItem(0, new ItemStack(ModItems.raw(OreType.NICKEL), 2));
		helper.runAfterDelay(1, () ->
			helper.assertValueEqual(act(battery, ref(refinery), "off"), ActionService.Result.OK, "raffinerie arrêtée par une action"));
		helper.runAfterDelay(60, () -> {
			helper.assertTrue(!refinery.isProcessing() && refinery.refiningProgress() == 0.0F, "arrêtée : aucun raffinage");
			helper.assertValueEqual(refinery.demand(), 0.0, "arrêtée : aucune demande");
			helper.assertValueEqual(battery.stored(), full, "batterie intacte");
			helper.assertValueEqual(PropertyRegistry.read(refinery, "working").orElse(-1), 0.0, "propriété working");
			helper.assertValueEqual(PropertyRegistry.read(refinery, "functional").orElse(-1), 1.0, "propriété functional");
			helper.assertValueEqual(act(battery, ref(refinery), "onoff"), ActionService.Result.OK, "remise en marche");
		});
		helper.runAfterDelay(61, () -> helper.succeedWhen(() -> helper.assertTrue(TopologyTests.count(refinery, ModItems.refined(OreType.NICKEL)) >= 1,
			"en marche : un lingot raffiné")));
	}

	// --- S2 : actions, groupes, grille, plafond, file différée ------------------------------------------

	/**
	 * Monde : action par identifiant (sans effet si déjà dans l'état demandé), action inconnue, argument de mauvais type,
	 * cible absente. Bord : action de groupe (les blocs du groupe sans l'action sont ignorés ; groupe sans aucun bloc qui
	 * la déclare : refus), action de grille (amortisseurs), bloc d'un autre vaisseau hors de la construction.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 20)
	public void actionsInWorldAndAboard(GameTestHelper helper) {
		BlockPos first = new BlockPos(1, 1, 1);
		helper.setBlock(first, ModBlocks.BATTERY);
		helper.setBlock(first.east(), ModBlocks.BATTERY);
		BatteryBlockEntity a = helper.getBlockEntity(first, BatteryBlockEntity.class);
		BatteryBlockEntity b = helper.getBlockEntity(first.east(), BatteryBlockEntity.class);
		a.setStored(0.01);
		helper.assertValueEqual(act(b, ref(a), "off"), ActionService.Result.OK, "arrêt par identifiant");
		helper.assertTrue(!a.isEnabled() && a.maxOutput() == 0.0 && a.maxInput() == 0.0, "batterie arrêtée : ni charge ni décharge");
		helper.assertValueEqual(act(b, ref(a), "off"), ActionService.Result.NO_EFFECT, "déjà arrêtée");
		helper.assertValueEqual(act(b, ref(a), "onoff"), ActionService.Result.OK, "bascule");
		helper.assertTrue(a.isEnabled(), "remise en marche");
		helper.assertValueEqual(act(b, ref(a), "open"), ActionService.Result.UNKNOWN_ACTION, "action non déclarée");
		helper.assertValueEqual(act(b, ref(a), "on", new ActionArg.Num(1.0)), ActionService.Result.BAD_ARG, "argument refusé");
		helper.assertValueEqual(act(b, new ActionTarget.BlockRef(0x5EED_5EEDL), "on"), ActionService.Result.MISSING, "cible absente");

		ShipBlockStorage storage = deck();
		storage.setBlockState(new BlockPos(2, 1, 1), ModBlocks.BATTERY.defaultBlockState());
		storage.setBlockState(new BlockPos(3, 1, 1), ModBlocks.BATTERY.defaultBlockState());
		storage.setBlockState(new BlockPos(0, 1, 1), ModBlocks.SMALL_CARGO_CONTAINER.defaultBlockState());
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(1, 3, 1));
		ShipEntity other = TopologyTests.spawn(helper, deck(), new BlockPos(1, 6, 1));
		BatteryBlockEntity s1 = TopologyTests.hosted(helper, ship, new BlockPos(1, 1, 1), BatteryBlockEntity.class);
		BatteryBlockEntity s2 = TopologyTests.hosted(helper, ship, new BlockPos(2, 1, 1), BatteryBlockEntity.class);
		BatteryBlockEntity s3 = TopologyTests.hosted(helper, ship, new BlockPos(3, 1, 1), BatteryBlockEntity.class);
		CargoContainerBlockEntity cargo = TopologyTests.hosted(helper, ship, new BlockPos(0, 1, 1), CargoContainerBlockEntity.class);
		BatteryBlockEntity foreign = TopologyTests.hosted(helper, other, new BlockPos(1, 1, 1), BatteryBlockEntity.class);
		s1.addGroup("Énergie");
		s2.addGroup("Énergie");
		cargo.addGroup("Énergie");
		cargo.addGroup("Soute");
		helper.assertTrue(!cargo.hasOnOff(), "cargo sans marche/arrêt");
		helper.assertValueEqual(act(s3, new ActionTarget.GroupRef("Énergie"), "off"), ActionService.Result.OK, "action de groupe");
		helper.assertTrue(!s1.isEnabled() && !s2.isEnabled() && s3.isEnabled() && cargo.isEnabled(), "seuls les blocs du groupe qui ont l'action");
		helper.assertValueEqual(act(s3, new ActionTarget.GroupRef("Soute"), "off"), ActionService.Result.UNKNOWN_ACTION, "groupe sans l'action");
		helper.assertValueEqual(act(s3, new ActionTarget.GroupRef("Inconnu"), "off"), ActionService.Result.MISSING, "groupe absent");
		helper.assertValueEqual(act(s3, ref(foreign), "off"), ActionService.Result.MISSING, "autre vaisseau : hors de la construction");
		helper.assertTrue(foreign.isEnabled(), "bloc de l'autre vaisseau intact");
		boolean dampeners = ship.control().dampeners();
		helper.assertValueEqual(act(s3, ActionTarget.GridRef.INSTANCE, "dampeners_toggle"), ActionService.Result.OK, "action de grille");
		helper.assertTrue(ship.control().dampeners() != dampeners, "amortisseurs basculés");
		helper.assertValueEqual(act(s3, ActionTarget.GridRef.INSTANCE, "explode"), ActionService.Result.UNKNOWN_ACTION, "action de grille inconnue");
		helper.assertValueEqual(PropertyRegistry.read(s1, "enabled").orElse(-1), 0.0, "propriété enabled");
		helper.assertValueEqual(PropertyRegistry.read(s3, "integrity").orElse(-1), 1.0, "propriété integrity (bloc complet)");
		ship.discard();
		other.discard();
		helper.succeed();
	}

	/**
	 * Plafond par construction et par tick (3 pour le test : 2 actions refusées sur 5) ; action différée exécutée au tick
	 * suivant, une fois même demandée deux fois ; boucle « ping » A → B → A : jamais deux exécutions d'un bloc dans un tick.
	 */
	@GameTest(maxTicks = 60)
	public void throttleAndDeferredQueue(GameTestHelper helper) {
		BlockPos first = new BlockPos(1, 1, 1);
		helper.setBlock(first, ModBlocks.BATTERY);
		helper.setBlock(first.east(), ModBlocks.BATTERY);
		BatteryBlockEntity a = helper.getBlockEntity(first, BatteryBlockEntity.class);
		BatteryBlockEntity b = helper.getBlockEntity(first.east(), BatteryBlockEntity.class);
		int before = LogicSettings.actionsPerConstructPerTick;
		List<ActionService.Result> results = new ArrayList<>();
		try {
			LogicSettings.actionsPerConstructPerTick = 3;
			for (int i = 0; i < 5; i++) {
				results.add(act(b, ref(a), "onoff"));
			}
		} finally {
			LogicSettings.actionsPerConstructPerTick = before;
		}
		helper.assertValueEqual(results.stream().filter(result -> result == ActionService.Result.OK).count(), 3L, "3 exécutées : " + results);
		helper.assertValueEqual(results.stream().filter(result -> result == ActionService.Result.THROTTLED).count(), 2L, "2 refusées : " + results);
		a.setEnabled(true);

		long asked = helper.getLevel().getServer().getTickCount();
		helper.assertValueEqual(act(b, ref(a), "test_pulse"), ActionService.Result.DEFERRED, "différée");
		helper.assertValueEqual(act(b, ref(a), "test_pulse"), ActionService.Result.DEFERRED, "déjà en attente");
		helper.assertTrue(RUNS.get(a) == null, "rien dans le tick de la demande");
		PING_PARTNER.put(a, b);
		PING_PARTNER.put(b, a);
		helper.runAfterDelay(3, () -> {
			List<Long> pulses = RUNS.get(a);
			helper.assertTrue(pulses != null && pulses.size() == 1 && pulses.getFirst() > asked, "une seule exécution, au tick suivant : " + pulses);
			RUNS.clear();
			helper.assertValueEqual(act(b, ref(a), "test_ping"), ActionService.Result.DEFERRED, "boucle lancée");
		});
		helper.runAfterDelay(30, () -> {
			PING_PARTNER.clear();
			int total = 0;
			for (SEBlockEntity blockEntity : List.of(a, b)) {
				List<Long> runs = RUNS.getOrDefault(blockEntity, List.of());
				Long2IntOpenHashMap perTick = new Long2IntOpenHashMap();
				for (long tick : runs) {
					perTick.addTo(tick, 1);
				}
				for (int count : perTick.values()) {
					helper.assertValueEqual(count, 1, "une exécution par tick au plus");
				}
				total += runs.size();
			}
			helper.assertTrue(total >= 20, "la boucle a tourné (une fois par tick, alternée) : " + total);
			RUNS.clear();
			helper.succeed();
		});
	}

	// --- S3 : configuration générique, droits, agent -------------------------------------------------------

	/**
	 * À bord : écran ouvert par le service, puis renommage, groupes, marche/arrêt et mode de charge par le payload ;
	 * valeurs refusées (vide, hors bornes, champ inconnu, autre menu) ; débit de 10 par seconde ; tout survit à la
	 * sauvegarde du vaisseau (NBT du stockage relu).
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 20)
	public void configRenameGroupsAndPersist(GameTestHelper helper) {
		ShipEntity ship = TopologyTests.spawn(helper, deck(), new BlockPos(1, 2, 1));
		BlockPos local = new BlockPos(1, 1, 1);
		BatteryBlockEntity battery = TopologyTests.hosted(helper, ship, local, BatteryBlockEntity.class);
		battery.setStored(0.01);
		ServerPlayer player = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(2, 2, 0), uniqueName("cfg"));
		helper.assertTrue(BlockConfigService.open(player, ship.blockEntityHost().context(), local), "écran ouvert");
		helper.assertTrue(player.containerMenu instanceof BlockConfigMenu menu && menu.configTarget() == battery, "menu générique sur la batterie");
		helper.assertValueEqual(configure(player, CommonConfig.NAME, new ConfigValue.Text("Batterie avant")), BlockConfigService.Outcome.CHANGED, "nom");
		helper.assertValueEqual(configure(player, CommonConfig.GROUP_ADD, new ConfigValue.Text("Énergie")), BlockConfigService.Outcome.CHANGED, "groupe");
		helper.assertValueEqual(configure(player, CommonConfig.GROUP_ADD, new ConfigValue.Text("Énergie")), BlockConfigService.Outcome.UNCHANGED, "déjà");
		helper.assertValueEqual(configure(player, CommonConfig.GROUP_ADD, new ConfigValue.Text("  ")), BlockConfigService.Outcome.REFUSED, "groupe vide");
		helper.assertValueEqual(configure(player, CommonConfig.ENABLED, new ConfigValue.Bool(false)), BlockConfigService.Outcome.CHANGED, "arrêt");
		helper.assertValueEqual(configure(player, BatteryBlockEntity.FIELD_CHARGE_MODE, new ConfigValue.Num(1)), BlockConfigService.Outcome.CHANGED,
			"mode recharge");
		helper.assertValueEqual(configure(player, BatteryBlockEntity.FIELD_CHARGE_MODE, new ConfigValue.Num(5)), BlockConfigService.Outcome.REFUSED,
			"mode hors bornes");
		helper.assertValueEqual(configure(player, BatteryBlockEntity.FIELD_CHARGE_MODE, new ConfigValue.Bool(true)), BlockConfigService.Outcome.REFUSED,
			"mauvais type");
		helper.assertValueEqual(configure(player, 99, new ConfigValue.Bool(true)), BlockConfigService.Outcome.UNKNOWN_FIELD, "champ inconnu");
		helper.assertValueEqual(BlockConfigService.onConfig(player, new BlockConfigPayload(player.containerMenu.containerId + 1, CommonConfig.NAME,
			new ConfigValue.Text("x"))), BlockConfigService.Outcome.NO_MENU, "autre numéro de menu");
		helper.assertValueEqual(battery.customName(), "Batterie avant", "nom appliqué");
		helper.assertValueEqual(battery.groups(), List.of("Énergie"), "groupes appliqués");
		battery.setEnabled(true);
		helper.assertTrue(battery.chargeMode() == BatteryBlockEntity.ChargeMode.RECHARGE && battery.maxOutput() == 0.0 && battery.maxInput() > 0.0,
			"recharge seule : ne débite rien");

		BlockConfigService.resetRate(player);
		int limited = 0;
		for (int i = 0; i < 12; i++) {
			if (configure(player, CommonConfig.NAME, new ConfigValue.Text("n" + i)) == BlockConfigService.Outcome.RATE_LIMITED) {
				limited++;
			}
		}
		helper.assertValueEqual(limited, 2, "débit : 10 par seconde");
		BlockConfigService.resetRate(player);
		configure(player, CommonConfig.NAME, new ConfigValue.Text("Batterie avant"));
		long id = battery.blockId();

		CompoundTag saved = TopologyTests.save(helper, ship);
		ShipEntity loaded = TopologyTests.read(helper, saved);
		CompoundTag data = loaded.getStorage().getBlockEntityData(local);
		helper.assertTrue(data != null, "NBT de la batterie sauvegardé");
		helper.assertValueEqual(data.getStringOr(CommonFields.NAME_KEY, ""), "Batterie avant", "nom sauvegardé");
		helper.assertValueEqual(data.getLongOr(CommonFields.BLOCK_ID_KEY, 0L), id, "identifiant sauvegardé");
		helper.assertTrue(data.getListOrEmpty(CommonFields.GROUPS_KEY).size() == 1, "groupes sauvegardés : " + data);
		helper.assertValueEqual(data.getStringOr("charge_mode", ""), "recharge", "mode sauvegardé");
		player.closeContainer();
		ConstructionTests.remove(helper, player);
		ship.discard();
		helper.succeed();
	}

	/**
	 * Protection active : un inconnu ne peut ni ouvrir la configuration d'une batterie du vaisseau, ni la régler s'il a
	 * l'écran ouvert (écran devenu invalide) ; le propriétaire et son coéquipier le peuvent. Dans le monde : refus d'un mod de protection.
	 */
	@GameTest(environment = PROTECTION, maxTicks = 20)
	public void configRejectedWithoutRights(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		ServerPlayer owner = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(1, 2, 0), uniqueName("owner"));
		ServerPlayer stranger = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(2, 2, 0), uniqueName("stranger"));
		ServerPlayer mate = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(3, 2, 0), uniqueName("mate"));
		PlayerTeam team = level.getScoreboard().addPlayerTeam(uniqueName("crew"));
		level.getScoreboard().addPlayerToTeam(owner.getScoreboardName(), team);
		level.getScoreboard().addPlayerToTeam(mate.getScoreboardName(), team);
		for (int x = 1; x <= 4; x++) {
			helper.setBlock(new BlockPos(x, 1, 2), ModBlocks.LIGHT_ARMOR_BLOCK);
		}
		helper.setBlock(new BlockPos(2, 2, 2), ModBlocks.BATTERY);
		ShipOperationResult assembled = ShipAssembler.assemble(level, helper.absolutePos(new BlockPos(1, 1, 2)), owner);
		helper.assertTrue(assembled.success(), "assemblage");
		ShipEntity ship = assembled.ship();
		BlockPos local = new BlockPos(1, 1, 0);
		BatteryBlockEntity battery = TopologyTests.hosted(helper, ship, local, BatteryBlockEntity.class);
		GridContext context = ship.blockEntityHost().context();

		helper.assertTrue(!BlockConfigService.open(stranger, context, local), "inconnu : ouverture refusée");
		helper.assertTrue(!(stranger.containerMenu instanceof BlockConfigMenu), "aucun écran ouvert");
		stranger.openMenu(new SimpleMenuProvider((id, inventory, opener) -> new BlockConfigMenu(id, inventory, battery), Component.empty()));
		helper.assertTrue(stranger.containerMenu instanceof BlockConfigMenu, "écran forcé (protection activée après l'ouverture)");
		// Depuis le 2026-10-22 (docs/OWNERSHIP.md), l'écran d'un inconnu n'est même plus valide (accès revu par stillValid) : le
		// réglage est refusé avant le contrôle de droit (NO_MENU au lieu de DENIED).
		helper.assertTrue(!stranger.containerMenu.stillValid(stranger), "écran forcé encore valide pour un inconnu");
		helper.assertValueEqual(configure(stranger, CommonConfig.NAME, new ConfigValue.Text("Pirate")), BlockConfigService.Outcome.NO_MENU,
			"inconnu : réglage refusé");
		helper.assertValueEqual(configure(stranger, CommonConfig.ENABLED, new ConfigValue.Bool(false)), BlockConfigService.Outcome.NO_MENU, "arrêt refusé");
		helper.assertTrue(battery.customName().isEmpty() && battery.isEnabled(), "rien n'a changé");

		helper.assertTrue(BlockConfigService.open(owner, context, local), "propriétaire : ouverture");
		helper.assertValueEqual(configure(owner, CommonConfig.NAME, new ConfigValue.Text("Batterie A")), BlockConfigService.Outcome.CHANGED, "propriétaire");
		helper.assertTrue(BlockConfigService.open(mate, context, local), "coéquipier : ouverture");
		helper.assertValueEqual(configure(mate, CommonConfig.GROUP_ADD, new ConfigValue.Text("Énergie")), BlockConfigService.Outcome.CHANGED, "coéquipier");

		BlockPos worldPos = new BlockPos(6, 1, 6);
		helper.setBlock(worldPos, ModBlocks.BATTERY);
		BatteryBlockEntity worldBattery = helper.getBlockEntity(worldPos, BatteryBlockEntity.class);
		GridContext worldContext = worldBattery.gridContext();
		helper.assertTrue(worldContext != null, "grille du monde");
		DENY_USE.add(stranger.getUUID());
		try {
			helper.assertTrue(!BlockConfigService.open(stranger, worldContext, worldBattery.gridPos()), "monde : refus du mod de protection");
			helper.assertTrue(BlockConfigService.open(owner, worldContext, worldBattery.gridPos()), "monde : permis aux autres");
		} finally {
			DENY_USE.remove(stranger.getUUID());
		}
		for (ServerPlayer player : List.of(owner, stranger, mate)) {
			player.closeContainer();
			ConstructionTests.remove(helper, player);
		}
		ship.discard();
		helper.succeed();
	}

	/** Agent serveur : faux joueur à l'UUID du propriétaire du vaisseau, du poseur dans le monde, sinon l'UUID par défaut. */
	@GameTest(environment = PROTECTION, maxTicks = 20)
	public void fakePlayerHasOwnerUuid(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		ServerPlayer owner = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(1, 2, 0), uniqueName("owner"));
		for (int x = 1; x <= 3; x++) {
			helper.setBlock(new BlockPos(x, 1, 2), ModBlocks.LIGHT_ARMOR_BLOCK);
		}
		helper.setBlock(new BlockPos(2, 2, 2), ModBlocks.BATTERY);
		ShipOperationResult assembled = ShipAssembler.assemble(level, helper.absolutePos(new BlockPos(1, 1, 2)), owner);
		helper.assertTrue(assembled.success(), "assemblage");
		ShipEntity ship = assembled.ship();
		ship.setCustomName(Component.literal("Ombre"));
		BatteryBlockEntity battery = TopologyTests.hosted(helper, ship, new BlockPos(1, 1, 0), BatteryBlockEntity.class);
		FakePlayer agent = GridAgent.of(ship.blockEntityHost().context(), battery);
		helper.assertValueEqual(agent.getUUID(), owner.getUUID(), "UUID du propriétaire du vaisseau");
		helper.assertValueEqual(agent.getGameProfile().name(), "[Grille Ombre]", "nom du faux joueur");
		helper.assertTrue(agent.getTeam() == null, "jamais d'équipe");
		helper.assertTrue(agent.position().distanceTo(ship.getTransform().toWorld(Vec3.atCenterOf(new BlockPos(1, 1, 0)))) < 1.0e-6,
			"placé au bloc");
		helper.assertValueEqual(new Agent.BlockAgent(battery).actingPlayer(level).getUUID(), owner.getUUID(), "agent d'un bloc");

		BlockPos placed = new BlockPos(5, 1, 5);
		BlockState state = ModBlocks.BATTERY.defaultBlockState();
		helper.setBlock(placed, state);
		state.getBlock().setPlacedBy(level, helper.absolutePos(placed), state, owner, new ItemStack(ModBlocks.BATTERY));
		BatteryBlockEntity worldBattery = helper.getBlockEntity(placed, BatteryBlockEntity.class);
		helper.assertValueEqual(worldBattery.placer(), owner.getUUID(), "poseur noté");
		helper.assertValueEqual(GridAgent.of(worldBattery.gridContext(), worldBattery).getUUID(), owner.getUUID(), "monde : UUID du poseur");
		BlockPos anonymous = new BlockPos(7, 1, 5);
		helper.setBlock(anonymous, ModBlocks.BATTERY);
		BatteryBlockEntity orphan = helper.getBlockEntity(anonymous, BatteryBlockEntity.class);
		helper.assertValueEqual(GridAgent.of(orphan.gridContext(), orphan).getUUID(), FakePlayer.DEFAULT_UUID, "sans propriétaire : UUID par défaut");
		ConstructionTests.remove(helper, owner);
		ship.discard();
		helper.succeed();
	}

	/**
	 * Entrée de l'écran : clic sur un propulseur (sans menu propre) ou clic accroupi sur une batterie et une porte → écran
	 * générique ; clic simple sur une batterie → son menu ; la bouche d'aération garde son clic accroupi (mode).
	 */
	@GameTest(maxTicks = 20)
	public void configScreenEntryPoints(GameTestHelper helper) {
		ServerPlayer player = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(3, 1, 3), uniqueName("click"));
		BlockPos thruster = new BlockPos(1, 1, 1);
		BlockPos battery = new BlockPos(3, 1, 1);
		BlockPos door = new BlockPos(5, 1, 1);
		helper.setBlock(thruster, AtmoThrusters.state(Direction.UP));
		helper.setBlock(battery, ModBlocks.BATTERY);
		helper.setBlock(door, ModBlocks.SLIDING_DOOR);
		player.setShiftKeyDown(false);
		use(helper, player, thruster);
		helper.assertTrue(player.containerMenu instanceof BlockConfigMenu, "propulseur : écran générique");
		player.closeContainer();
		player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.STONE));
		BlockPos thrusterAbs = helper.absolutePos(thruster);
		InteractionResult withItem = helper.getLevel().getBlockState(thrusterAbs).useWithoutItem(helper.getLevel(), player,
			new BlockHitResult(Vec3.atCenterOf(thrusterAbs), Direction.UP, thrusterAbs, false));
		helper.assertTrue(withItem instanceof InteractionResult.Pass && player.containerMenu == player.inventoryMenu,
			"objet en main : le clic reste à l'objet (pose contre le propulseur), " + withItem);
		player.setItemInHand(InteractionHand.MAIN_HAND, ItemStack.EMPTY);
		use(helper, player, battery);
		helper.assertTrue(player.containerMenu instanceof BatteryMenu, "batterie : son menu");
		player.closeContainer();
		player.setShiftKeyDown(true);
		use(helper, player, battery);
		helper.assertTrue(player.containerMenu instanceof BlockConfigMenu, "accroupi : écran générique");
		player.closeContainer();
		use(helper, player, door);
		helper.assertTrue(player.containerMenu instanceof BlockConfigMenu, "porte, accroupi : écran générique");
		player.closeContainer();
		player.setShiftKeyDown(false);
		ConstructionTests.remove(helper, player);
		helper.succeed();
	}

	private static void use(GameTestHelper helper, ServerPlayer player, BlockPos relative) {
		BlockPos pos = helper.absolutePos(relative);
		BlockState state = helper.getLevel().getBlockState(pos);
		InteractionResult result = state.useWithoutItem(helper.getLevel(), player, new BlockHitResult(Vec3.atCenterOf(pos), Direction.UP, pos, false));
		helper.assertTrue(result.consumesAction() || result instanceof InteractionResult.Success, "clic pris : " + result + " sur " + state);
		helper.assertTrue(state.getBlock() instanceof SEEntityBlock, "bloc fonctionnel");
	}

	// --- Identifiants et groupes à travers une vraie scission puis une vraie fusion ---------------------

	private static final BlockPos S_MERGE = new BlockPos(4, 0, 1);
	private static final BlockPos A_MERGE = new BlockPos(6, 0, 1);
	private static final BlockPos BRIDGE = new BlockPos(5, 1, 1);
	private static final BlockPos S_BATTERY = new BlockPos(1, 1, 1);
	private static final BlockPos A_BATTERY_1 = new BlockPos(7, 1, 1);
	private static final BlockPos A_BATTERY_2 = new BlockPos(8, 1, 1);

	/**
	 * S (dalle, bloc de fusion vers l'est, batterie) et A (bloc de fusion vers l'ouest à un bloc d'écart, dalle, deux
	 * batteries) reliés par un pont. Pont retiré : A part en morceau, ses batteries gardent identifiants et groupes, et ne
	 * sont plus atteignables depuis S (hors construction) mais le sont depuis A. A est ensuite posé devant S et fusionné :
	 * les batteries reviennent dans S aux positions transformées, mêmes identifiants, mêmes groupes, même état (arrêt),
	 * de nouveau atteignables ; une référence durable prise avant la scission les retrouve par les relocalisations.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 40)
	public void idsAndGroupsSurviveSplitAndMerge(GameTestHelper helper) {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, new BlockPos(0, 0, 0), new BlockPos(3, 0, 2), TopologyTests.armor());
		storage.setBlockState(S_MERGE, ModBlocks.MERGE_BLOCK.defaultBlockState().setValue(SEBlock.FACING, Direction.EAST));
		storage.setBlockState(A_MERGE, ModBlocks.MERGE_BLOCK.defaultBlockState().setValue(SEBlock.FACING, Direction.WEST));
		TopologyTests.box(storage, new BlockPos(7, 0, 0), new BlockPos(8, 0, 2), TopologyTests.armor());
		TopologyTests.box(storage, new BlockPos(3, 1, 1), new BlockPos(6, 1, 1), TopologyTests.armor());
		storage.setBlockState(S_BATTERY, ModBlocks.BATTERY.defaultBlockState());
		storage.setBlockState(A_BATTERY_1, ModBlocks.BATTERY.defaultBlockState());
		storage.setBlockState(A_BATTERY_2, ModBlocks.BATTERY.defaultBlockState());
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(0, 3, 2));
		BatteryBlockEntity s = TopologyTests.hosted(helper, ship, S_BATTERY, BatteryBlockEntity.class);
		BatteryBlockEntity a1 = TopologyTests.hosted(helper, ship, A_BATTERY_1, BatteryBlockEntity.class);
		BatteryBlockEntity a2 = TopologyTests.hosted(helper, ship, A_BATTERY_2, BatteryBlockEntity.class);
		s.addGroup("Énergie");
		a1.addGroup("Énergie");
		a2.addGroup("Énergie");
		a2.addGroup("Arrière");
		long idS = s.blockId();
		long id1 = a1.blockId();
		long id2 = a2.blockId();
		BlockLocator durable = BlockLocator.of(a2);
		helper.assertTrue(durable != null && durable.grid().equals(new GridKey.Ship(ship.getUUID())), "référence durable prise avant la scission");
		helper.assertValueEqual(act(s, new ActionTarget.GroupRef("Énergie"), "off"), ActionService.Result.OK, "groupe d'un seul vaisseau");
		helper.assertTrue(!a1.isEnabled() && !a2.isEnabled(), "les trois arrêtées");
		helper.assertValueEqual(act(s, new ActionTarget.GroupRef("Énergie"), "on"), ActionService.Result.OK, "remises en marche");
		helper.assertValueEqual(act(s, ref(a2), "off"), ActionService.Result.OK, "a2 arrêtée avant la scission");

		helper.runAfterDelay(2, () -> {
			TopologyTests.removeAndSplit(ship, BRIDGE);
			ShipEntity child = TopologyTests.onlyChild(helper, ship);
			BatteryBlockEntity c1 = TopologyTests.hosted(helper, child, A_BATTERY_1, BatteryBlockEntity.class);
			BatteryBlockEntity c2 = TopologyTests.hosted(helper, child, A_BATTERY_2, BatteryBlockEntity.class);
			helper.assertTrue(c1.blockId() == id1 && c2.blockId() == id2, "mêmes identifiants dans le morceau");
			helper.assertValueEqual(c2.groups(), List.of("Énergie", "Arrière"), "mêmes groupes");
			helper.assertTrue(!c2.isEnabled() && c1.isEnabled(), "même marche/arrêt");
			helper.assertTrue(ship.blockEntityHost().get(A_BATTERY_1) == null, "plus dans S");
			helper.assertValueEqual(act(s, new ActionTarget.BlockRef(id1), "off"), ActionService.Result.MISSING, "hors de la construction de S");
			helper.assertValueEqual(act(s, new ActionTarget.GroupRef("Énergie"), "off"), ActionService.Result.OK, "groupe de S seul");
			helper.assertTrue(!s.isEnabled() && c1.isEnabled(), "le groupe n'agit plus que dans S");
			helper.assertValueEqual(act(c1, new ActionTarget.BlockRef(id2), "on"), ActionService.Result.OK, "atteignable depuis le morceau");
			helper.assertValueEqual(act(c1, new ActionTarget.BlockRef(id2), "off"), ActionService.Result.OK, "atteignable depuis le morceau");
			BlockLocator.Found afterSplit = durable.resolve(helper.getLevel());
			helper.assertTrue(afterSplit != null && afterSplit.blockEntity() == c2, "référence durable suivie jusqu'au morceau");
			// Fusion quelques ticks plus tard (en jeu, l'alignement en demande 10) : A posé exactement devant S.
			helper.runAfterDelay(3, () -> mergeBack(helper, ship, child, s, durable, idS, id1, id2));
		});
	}

	private static void mergeBack(GameTestHelper helper, ShipEntity ship, ShipEntity child, BatteryBlockEntity s, BlockLocator durable, long idS,
			long id1, long id2) {
		LocalMapping mapping = LocalMapping.merge(AxisRotation.IDENTITY, A_MERGE, S_MERGE, Direction.EAST);
		Vec3 center = new Vec3(child.getCenterOfMass().x(), child.getCenterOfMass().y(), child.getCenterOfMass().z());
		Vec3 inS = mapping.apply(center);
		Vector3d world = ship.getTransform().localToWorld(inS.x, inS.y, inS.z, new Vector3d());
		child.setPose(world, new Quaterniond(ship.getTransform().rotation()));
		helper.assertValueEqual(MergeService.merge(ship, S_MERGE, child, A_MERGE), MergeService.Result.MERGED, "fusion");
		BatteryBlockEntity m1 = TopologyTests.hosted(helper, ship, mapping.apply(A_BATTERY_1), BatteryBlockEntity.class);
		BatteryBlockEntity m2 = TopologyTests.hosted(helper, ship, mapping.apply(A_BATTERY_2), BatteryBlockEntity.class);
		helper.assertTrue(m1.blockId() == id1 && m2.blockId() == id2 && s.blockId() == idS, "mêmes identifiants après la fusion");
		helper.assertValueEqual(m2.groups(), List.of("Énergie", "Arrière"), "mêmes groupes après la fusion");
		helper.assertTrue(!m2.isEnabled(), "état conservé");
		helper.assertValueEqual(act(s, new ActionTarget.BlockRef(id1), "off"), ActionService.Result.OK, "de nouveau atteignable depuis S");
		helper.assertValueEqual(act(s, new ActionTarget.GroupRef("Arrière"), "on"), ActionService.Result.OK, "groupe réuni");
		helper.assertTrue(m2.isEnabled() && !m1.isEnabled(), "actions appliquées aux blocs fusionnés");
		BlockLocator.Found afterMerge = durable.resolve(helper.getLevel());
		helper.assertTrue(afterMerge != null && afterMerge.blockEntity() == m2 && afterMerge.locator().pos().equals(mapping.apply(A_BATTERY_2)),
			"référence durable suivie à travers la scission puis la fusion");
		SpaceCraft.LOGGER.info("[LogicTest] identifiants {} / {} / {} conservés à travers la scission et la fusion", Long.toHexString(idS),
			Long.toHexString(id1), Long.toHexString(id2));
		ship.discard();
		helper.succeed();
	}
}
