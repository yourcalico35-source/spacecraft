package com.spacecraft.test;

import com.spacecraft.SpaceCraft;
import com.spacecraft.blueprint.BlueprintData;
import com.spacecraft.blueprint.ProjectorBlockEntity;
import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.block.logic.ProgrammableBlock;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.content.blockentity.door.SlidingDoorBlockEntity;
import com.spacecraft.content.blockentity.life.GasTankBlockEntity;
import com.spacecraft.content.blockentity.mech.JointBaseBlockEntity;
import com.spacecraft.content.blockentity.power.ReactorBlockEntity;
import com.spacecraft.content.blockentity.ship.ThrusterBlockEntity;
import com.spacecraft.content.menu.ProgramMenu;
import com.spacecraft.content.block.door.SlidingDoorBlock;
import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.core.definition.ConstructionDefinition;
import com.spacecraft.core.definition.ConstructionDefinitions;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.gas.GasType;
import com.spacecraft.logic.ActionArg;
import com.spacecraft.logic.ActionList;
import com.spacecraft.logic.ActionService;
import com.spacecraft.logic.ActionSlot;
import com.spacecraft.logic.ActionTarget;
import com.spacecraft.logic.Agent;
import com.spacecraft.logic.BlockActions;
import com.spacecraft.logic.ButtonPanelBlockEntity;
import com.spacecraft.logic.InteriorLightBlockEntity;
import com.spacecraft.logic.PropertyRegistry;
import com.spacecraft.logic.RateLimits;
import com.spacecraft.logic.SensorBlockEntity;
import com.spacecraft.logic.SensorBox;
import com.spacecraft.logic.TimerBlockEntity;
import com.spacecraft.logic.config.BlockConfigService;
import com.spacecraft.logic.config.ConfigValue;
import com.spacecraft.logic.program.ProgramScheduler;
import com.spacecraft.logic.program.ProgramService;
import com.spacecraft.logic.program.ProgramSettings;
import com.spacecraft.logic.program.ProgrammableBlockEntity;
import com.spacecraft.network.payload.BlockConfigPayload;
import com.spacecraft.network.payload.ProgramSourcePayload;
import com.spacecraft.registry.ModBlockEntities;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.ModItems;
import com.spacecraft.script.ScriptCompiler;
import com.spacecraft.script.ScriptError;
import com.spacecraft.script.ScriptLimits;
import com.spacecraft.script.ScriptValue;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.assembly.LocalMapping;
import com.spacecraft.ship.assembly.MergeService;
import com.spacecraft.ship.joint.JointDrive;
import com.spacecraft.ship.math.AxisRotation;
import com.spacecraft.ship.physics.BlockMass;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.tools.ShipToolBlockEntity;
import com.spacecraft.tools.ShipToolStatus;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.joml.Vector3d;

/**
 * Lot 6 de P9 (P9_DESIGN §10, §18 « Lot 6 ») : bloc programmable déclaré ; programme qui lit une batterie et allume des
 * propulseurs ; qui réagit à un capteur (argument du lancement) ; lancé par une minuterie et un bouton ; quota dépassé :
 * erreur affichée sans aucun effet, pas de relance avant « Réinitialiser » ; enregistrement validé (menu, droits, taille,
 * débit, recompilation serveur) ; droits entre grilles reliées ; fréquence propre ; budget global par tick ; programmes
 * désactivés par réglage ; état gardé au rechargement d'un vaisseau ; programme à bord, à travers une scission puis une
 * fusion ; exemples du README. Branchements de la fusion (P9_DESIGN §10.5) : programme qui oriente un rotor (lot 1, unités
 * d'affichage) ; programme qui lit le projecteur et les soudeuses (lots 3 et 5).
 */
public class ProgramGameTests {
	private static final String NO_GRAVITY = TopologyTests.NO_GRAVITY;
	private static final String PROTECTION = TopologyTests.PROTECTION;
	private static final String PROGRAMS_OFF = "spacecraft-test:programs_off";
	private static final String PROGRAM_BUDGET = "spacecraft-test:program_budget";

	/** Exemples du README (guide du joueur), vérifiés tels quels par {@link #readmeExamplesWork}. */
	static final String EXAMPLE_REACTOR = """
		# Démarre les réacteurs quand les batteries sont basses
		var total = 0
		var n = 0
		for b in blocks("battery") do
		  total = total + get(b, "charge")
		  n = n + 1
		end
		if n == 0 then
		  echo("Aucune batterie")
		  return
		end
		var moyenne = total / n
		if moyenne < 0.25 then
		  act(group("Réacteurs"), "on")
		elif moyenne > 0.9 then
		  act(group("Réacteurs"), "off")
		end
		echo("Charge moyenne :", round(moyenne * 100), "%")
		""";
	static final String EXAMPLE_AIRLOCK = """
		# Bouton 1 : run "ouvrir" ; bouton 2 : run "fermer"
		if arg() == "ouvrir" then
		  act(group("Sas"), "open")
		elif arg() == "fermer" then
		  act(group("Sas"), "close")
		else
		  echo("Argument attendu : ouvrir ou fermer")
		end
		""";
	static final String EXAMPLE_CARGO = """
		# Arrête les foreuses quand le cargo est presque plein
		var cargo = block("Cargo")
		if cargo == nil then
		  echo("Aucun bloc nommé Cargo")
		  return
		end
		var plein = get(cargo, "fill")
		if plein > 0.9 then
		  act(group("Foreuses"), "use_off")
		else
		  act(group("Foreuses"), "use_on")
		end
		echo("Cargo :", round(plein * 100), "%")
		echo("Fer :", count(cargo, "minecraft:iron_ingot"))
		""";
	static final String EXAMPLE_COUNTER = """
		# Fréquence « toutes les 100 ticks » : compte ses tours
		persist var tours = 0
		tours = tours + 1
		echo("Tour", tours, "au tick", tick())
		""";
	/** Exemples du README sur le tri et la fabrication, vérifiés par {@link #programKeepsStock}. */
	static final String EXAMPLE_STOCK = """
		# Garde 200 plaques d'acier en stock
		var objet = "steel_plate"
		var voulu = 200
		var machines = blocks("assembler")
		var stock = count(blocks("cargo_container"), objet) + count(machines, objet)
		var manque = voulu - stock - queued(machines, objet)
		if craft(machines, objet, manque) then
		  echo("Commandé :", manque)
		else
		  echo("En stock :", stock, "; en cours :", queued(machines, objet))
		end
		""";
	static final String EXAMPLE_SORTER = """
		# Règle le trieur nommé « Tri lingots »
		var trieur = block("Tri lingots")
		if trieur == nil then
		  echo("Aucun bloc nommé Tri lingots")
		  return
		end
		act(trieur, "filter_clear")
		act(trieur, "blacklist_off")
		for objet in split("iron_ingot gold_ingot nickel_ingot cobalt_ingot", " ") do
		  act(trieur, "filter_add", objet)
		end
		act(trieur, "requests_on")
		echo("Trieur réglé")
		""";
	/** Exemple du README branché sur le lot 1 (articulations), vérifié par {@link #programOrientsRotor}. */
	static final String EXAMPLE_ROTOR = """
		# Oriente le rotor « Tourelle » vers l'angle donné en argument (degrés)
		var rotor = block("Tourelle")
		if rotor == nil then
		  echo("Aucun bloc nommé Tourelle")
		  return
		end
		var cible = num(arg())
		if cible == nil then
		  echo("Argument attendu : un angle en degrés")
		  return
		end
		cible = clamp(cible, -360, 360)
		var angle = get(rotor, "value")
		var ecart = (angle - cible + 180) % 360 - 180
		if abs(ecart) < 0.5 then
		  echo("Atteint : " .. round(angle) .. "°")
		else
		  act(rotor, "set_target", cible)
		  echo("Rotor à " .. round(angle) .. "°, vers " .. cible .. "°")
		end
		""";
	/** Exemple du README branché sur les lots 3 et 5 (outils, projecteur), vérifié par {@link #programWatchesProjectorAndWelders}. */
	static final String EXAMPLE_PROJECTOR = """
		# Coupe les soudeuses quand la projection est achevée
		var p = block("Projecteur")
		if p == nil then
		  echo("Aucun bloc nommé Projecteur")
		  return
		end
		if get(p, "complete") then
		  act(group("Soudeuses"), "use_off")
		  echo("Projection achevée")
		  return
		end
		act(group("Soudeuses"), "use_on")
		var bloquees = 0
		for s in group("Soudeuses") do
		  if get(s, "blocked") then bloquees = bloquees + 1 end
		end
		echo("Blocs restants :", get(p, "remaining"), "; mauvais blocs :", get(p, "conflicts"), "; soudeuses bloquées :", bloquees)
		""";
	/**
	 * Exemple du README branché sur le lot 4 (armes), joué par {@code WeaponGameTests#programFiresSalvo} (armes actives) et
	 * {@code WeaponGameTests#weaponActionsRefusedWhenDisabled} (armes désactivées sur le serveur).
	 */
	static final String EXAMPLE_WEAPONS = """
		# Salve : un coup par arme du groupe « Canons »
		var canons = group("Canons")
		var coups = 0
		for c in canons do
		  coups = coups + (get(c, "ammo") or 0)
		end
		if len(canons) == 0 then
		  echo("Aucune arme dans le groupe Canons")
		elif coups == 0 then
		  echo("Plus de munitions")
		elif act(canons, "shoot_once") then
		  echo("Feu ! " .. coups .. " coups chargés")
		else
		  echo("Armes désactivées sur ce serveur")
		end
		""";

	private static String uniqueName(String prefix) {
		return prefix + "-" + UUID.randomUUID().toString().substring(0, 6);
	}

	private static BlockState facing(net.minecraft.world.level.block.Block block, Direction direction) {
		return block.defaultBlockState().setValue(SEBlock.FACING, direction);
	}

	static BatteryBlockEntity battery(GameTestHelper helper, BlockPos pos) {
		helper.setBlock(pos, ModBlocks.BATTERY);
		BatteryBlockEntity battery = helper.getBlockEntity(pos, BatteryBlockEntity.class);
		battery.setStored(battery.capacity());
		return battery;
	}

	private static <T extends SEBlockEntity> T place(GameTestHelper helper, BlockPos pos, BlockState state, Class<T> type) {
		helper.setBlock(pos, state);
		return helper.getBlockEntity(pos, type);
	}

	/** Bloc programmable posé avec sa source (compilée sans erreur). */
	static ProgrammableBlockEntity program(GameTestHelper helper, BlockPos pos, String source) {
		ProgrammableBlockEntity program = place(helper, pos, facing(ModBlocks.PROGRAMMABLE_BLOCK, Direction.NORTH), ProgrammableBlockEntity.class);
		ScriptError error = program.setSource(source);
		helper.assertTrue(error == null, "programme refusé : " + (error == null ? "" : error.getMessage()));
		return program;
	}

	private static ActionList list(ActionSlot... slots) {
		ActionList list = ActionList.EMPTY;
		for (int i = 0; i < slots.length; i++) {
			list = list.with(i, Optional.ofNullable(slots[i]));
		}
		return list;
	}

	private static ActionSlot run(SEBlockEntity program, String argument) {
		return new ActionSlot(new ActionTarget.BlockRef(program.blockId()), "run", new ActionArg.Text(argument));
	}

	/** Ouvre l'éditeur du bloc comme un clic du joueur ; vrai si le menu est ouvert. */
	private static boolean openEditor(GameTestHelper helper, ServerPlayer player, ProgrammableBlockEntity program) {
		GridContext context = program.gridContext();
		helper.assertTrue(context != null, "grille du bloc programmable");
		BlockPos pos = program.gridPos();
		((ProgrammableBlock) ModBlocks.PROGRAMMABLE_BLOCK).useInGrid(context, program.getBlockState(), pos, player,
			new BlockHitResult(Vec3.atCenterOf(pos), Direction.NORTH, pos, false));
		return player.containerMenu instanceof ProgramMenu menu && menu.program() == program;
	}

	// --- Contenu -------------------------------------------------------------------------------------------------

	/** Bloc déclaré : liste de construction (467 / seuil 367), masse 800 kg, 0,5 kW, actions et propriétés, réglages. */
	@GameTest(maxTicks = 20)
	public void programmableBlockIsDeclared(GameTestHelper helper) {
		ConstructionDefinition def = ConstructionDefinitions.get(ModBlocks.PROGRAMMABLE_BLOCK);
		helper.assertTrue(def != null && ConstructionDefinitions.isDeclared(ModBlocks.PROGRAMMABLE_BLOCK), "liste déclarée");
		helper.assertTrue(Math.abs(def.maxIntegrity() - 467.0F) < 0.01F && Math.abs(def.criticalIntegrity() - 367.0F) < 0.01F,
			"intégrité " + def.maxIntegrity() + " / seuil " + def.criticalIntegrity());
		helper.assertValueEqual(def.totalOf(ModItems.COMPUTER), 2, "ordinateurs");
		helper.assertValueEqual(BlockMass.of(ModBlocks.PROGRAMMABLE_BLOCK.defaultBlockState()), 800.0, "masse");
		helper.assertValueEqual(BlockDefinitions.PROGRAMMABLE_BLOCK.powerMW(), 0.0005, "puissance");
		helper.assertTrue(BlockActions.find(ModBlockEntities.PROGRAMMABLE_BLOCK, "run") != null
			&& BlockActions.find(ModBlockEntities.PROGRAMMABLE_BLOCK, "run_default") != null
			&& BlockActions.find(ModBlockEntities.PROGRAMMABLE_BLOCK, "onoff") != null, "actions run, run_default, marche/arrêt");
		helper.assertTrue(PropertyRegistry.find(ModBlockEntities.PROGRAMMABLE_BLOCK, "running") != null
			&& PropertyRegistry.find(ModBlockEntities.PROGRAMMABLE_BLOCK, "error") != null, "propriétés running et error");
		helper.assertTrue(ProgramSettings.limits().equals(ScriptLimits.DEFAULT), "réglages par défaut = bornes du langage");
		helper.succeed();
	}

	// --- Lecture, actions, déclencheurs ---------------------------------------------------------------------------

	/** Batterie pleine : le programme allume le groupe de propulseurs ; batterie à 20 % : il les éteint. */
	@GameTest(maxTicks = 100)
	public void programReadsBatteryAndSwitchesThrusters(GameTestHelper helper) {
		BlockPos base = new BlockPos(2, 1, 2);
		BatteryBlockEntity battery = battery(helper, base);
		battery.setCustomName("Batterie");
		List<ThrusterBlockEntity> thrusters = new ArrayList<>();
		for (BlockPos pos : List.of(base.east(), base.east(2))) {
			ThrusterBlockEntity thruster = place(helper, pos, AtmoThrusters.state(Direction.UP), ThrusterBlockEntity.class);
			thruster.addGroup("Propulseurs");
			thruster.setEnabled(false);
			thrusters.add(thruster);
		}
		ProgrammableBlockEntity program = program(helper, base.west(), """
			var b = block("Batterie")
			if get(b, "charge") > 0.5 then
			  act(group("Propulseurs"), "on")
			else
			  act(group("Propulseurs"), "off")
			end
			echo("charge", round(get(b, "charge"), 2))
			""");
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(program.canRun(), "alimenté"))
			.thenExecute(() -> helper.assertTrue(program.requestRun(""), "lancement demandé"))
			.thenWaitUntil(() -> helper.assertTrue(program.runs() == 1 && thrusters.stream().allMatch(SEBlockEntity::isEnabled), "propulseurs allumés"))
			.thenExecute(() -> {
				helper.assertValueEqual(program.output(), List.of("charge 1"), "sortie");
				helper.assertValueEqual(program.lastActions(), 1, "une action de groupe");
				helper.assertTrue(helper.getBlockState(base.west()).getValue(ProgrammableBlock.RUNNING), "écran allumé");
				battery.setStored(battery.capacity() * 0.2);
				helper.assertTrue(program.requestRun(""), "second lancement");
			})
			.thenWaitUntil(() -> helper.assertTrue(program.runs() == 2 && thrusters.stream().noneMatch(SEBlockEntity::isEnabled), "propulseurs éteints"))
			.thenExecute(() -> helper.assertValueEqual(program.output(), List.of("charge 0.2"), "sortie à 20 %"))
			.thenSucceed();
	}

	/**
	 * Un ancien bloc et son successeur à la vraie taille sont du même type pour un programme : {@code blocks("oxygen_tank")} rend les
	 * deux, avec le même {@code kind} ; le nouvel identifiant ne rend que le nouveau.
	 */
	@GameTest(maxTicks = 100)
	public void oldAndSizedBlocksShareTheirType(GameTestHelper helper) {
		BlockPos base = new BlockPos(3, 1, 3);
		battery(helper, base);
		GasTankBlockEntity legacy = place(helper, base.east(), ModBlocks.OXYGEN_TANK.defaultBlockState(), GasTankBlockEntity.class);
		legacy.setGasAmount(GasType.OXYGEN, 1_000.0);
		Footprints.place(helper, ModBlocks.OXYGEN_TANK_1X2X1, base.south(), ShapeOrientation.NORTH_UP);
		helper.getBlockEntity(base.south(), GasTankBlockEntity.class).setGasAmount(GasType.OXYGEN, 2_000.0);
		ProgrammableBlockEntity program = program(helper, base.west(), """
			var litres = 0
			for b in blocks("oxygen_tank") do
			  litres = litres + get(b, "litres")
			  echo(kind(b))
			end
			echo(len(blocks("oxygen_tank")), round(litres))
			for b in blocks("oxygen_tank_1x2x1") do
			  echo(kind(b), round(get(b, "litres")))
			end
			echo(len(blocks("hydrogen_tank")), len(blocks("oxygen")))
			""");
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(program.canRun(), "alimenté"))
			.thenExecute(() -> helper.assertTrue(program.requestRun(""), "lancement demandé"))
			.thenWaitUntil(() -> helper.assertValueEqual(program.runs(), 1, "lancements"))
			.thenExecute(() -> helper.assertValueEqual(program.output(), List.of("oxygen_tank", "oxygen_tank", "2 3000",
				"oxygen_tank 2000", "0 0"), "sortie"))
			.thenSucceed();
	}

	/** Capteur : à l'entrée d'un joueur, run « in » (lampe allumée) ; à la sortie, run « out » (lampe éteinte). */
	@GameTest(maxTicks = 160)
	public void programReactsToSensorArgument(GameTestHelper helper) {
		BlockPos sensorPos = new BlockPos(2, 1, 1);
		SensorBlockEntity sensor = place(helper, sensorPos, facing(ModBlocks.SENSOR, Direction.SOUTH), SensorBlockEntity.class);
		battery(helper, sensorPos.west());
		InteriorLightBlockEntity light = place(helper, sensorPos.west(2), ModBlocks.INTERIOR_LIGHT.defaultBlockState(), InteriorLightBlockEntity.class);
		light.setCustomName("Lampe");
		light.setEnabled(false);
		ProgrammableBlockEntity program = program(helper, sensorPos.east(), """
			persist var passages = 0
			if arg() == "in" then
			  passages = passages + 1
			  act(block("Lampe"), "on")
			elif arg() == "out" then
			  act(block("Lampe"), "off")
			end
			echo(arg(), passages)
			""");
		for (int i = 0; i < SensorBox.COUNT; i++) {
			sensor.setExtent(i, i == SensorBox.FRONT ? 3 : 1);
		}
		sensor.setActionList(SensorBlockEntity.LIST_DETECT, list(run(program, "in")));
		sensor.setActionList(SensorBlockEntity.LIST_LOST, list(run(program, "out")));
		ServerPlayer player = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(6, 1, 7), uniqueName("visitor"));
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(program.canRun() && !sensor.active(), "prêt, personne"))
			.thenExecute(() -> {
				Vec3 inside = Vec3.atBottomCenterOf(helper.absolutePos(new BlockPos(2, 1, 4)));
				player.snapTo(inside.x, inside.y, inside.z, 0.0F, 0.0F);
			})
			.thenWaitUntil(() -> helper.assertTrue(sensor.active() && light.isEnabled() && program.output().equals(List.of("in 1")), "entré : lampe allumée"))
			.thenExecute(() -> {
				Vec3 outside = Vec3.atBottomCenterOf(helper.absolutePos(new BlockPos(2, 1, 7)));
				player.snapTo(outside.x, outside.y, outside.z, 0.0F, 0.0F);
			})
			.thenWaitUntil(() -> helper.assertTrue(!sensor.active() && !light.isEnabled() && program.output().equals(List.of("out 1")),
				"sorti : lampe éteinte"))
			.thenExecute(() -> {
				helper.assertValueEqual(program.persisted().get("passages"), new ScriptValue.Num(1.0), "variable persistante");
				ConstructionTests.remove(helper, player);
			})
			.thenSucceed();
	}

	/** Minuterie (run « timer ») puis bouton (run « button ») : deux lancements, argument de chacun, compteur persistant. */
	@GameTest(maxTicks = 120)
	public void programTriggeredByTimerAndButton(GameTestHelper helper) {
		BlockPos base = new BlockPos(2, 1, 2);
		battery(helper, base);
		ProgrammableBlockEntity program = program(helper, base.east(), "persist var n = 0\nn = n + 1\necho(arg(), n)");
		TimerBlockEntity timer = place(helper, base.west(), facing(ModBlocks.TIMER_BLOCK, Direction.NORTH), TimerBlockEntity.class);
		timer.setDelayTicks(20);
		timer.setActionList(0, list(run(program, "timer")));
		ButtonPanelBlockEntity panel = place(helper, base.south(), facing(ModBlocks.BUTTON_PANEL, Direction.NORTH), ButtonPanelBlockEntity.class);
		panel.setActionList(0, list(run(program, "button")));
		ServerPlayer player = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(2, 1, 5), uniqueName("prog"));
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(program.canRun() && timer.isPowered() && panel.isPowered(), "alimentés"))
			.thenExecute(() -> helper.assertTrue(timer.start(), "minuterie démarrée"))
			.thenWaitUntil(() -> helper.assertTrue(program.runs() == 1, "lancé par la minuterie"))
			.thenExecute(() -> {
				helper.assertValueEqual(program.output(), List.of("timer 1"), "argument de la minuterie");
				helper.assertValueEqual(panel.press(player, panel.gridContext(), 0), ButtonPanelBlockEntity.Press.DONE, "appui");
			})
			.thenWaitUntil(() -> helper.assertTrue(program.runs() == 2, "lancé par le bouton"))
			.thenExecute(() -> {
				helper.assertValueEqual(program.output(), List.of("button 2"), "argument du bouton, compteur gardé");
				helper.assertValueEqual(ActionService.perform(program.gridContext(), new Agent.PlayerAgent(player),
					new ActionSlot(new ActionTarget.BlockRef(program.blockId()), "run", new ActionArg.Num(3.0))), ActionService.Result.BAD_ARG,
					"run attend un texte");
				helper.assertValueEqual(ActionService.perform(program.gridContext(), new Agent.PlayerAgent(player),
					new ActionSlot(new ActionTarget.BlockRef(program.blockId()), "run_default")), ActionService.Result.DEFERRED, "run sans argument");
			})
			.thenWaitUntil(() -> helper.assertTrue(program.runs() == 3 && program.output().equals(List.of(" 3")), "run_default : argument vide"))
			.thenExecute(() -> ConstructionTests.remove(helper, player))
			.thenSucceed();
	}

	/**
	 * Quota dépassé : erreur affichée (clé, ligne), aucune action exécutée (la lampe allumée par le programme avant la boucle
	 * reste éteinte), variables inchangées, pas de relance avant « Réinitialiser ». Tick borné : ≤ budget + un lancement.
	 */
	@GameTest(maxTicks = 100)
	public void quotaErrorHasNoSideEffect(GameTestHelper helper) {
		BlockPos base = new BlockPos(2, 1, 2);
		battery(helper, base);
		InteriorLightBlockEntity light = place(helper, base.east(), ModBlocks.INTERIOR_LIGHT.defaultBlockState(), InteriorLightBlockEntity.class);
		light.setCustomName("Lampe");
		light.setEnabled(false);
		ProgrammableBlockEntity program = program(helper, base.west(), """
			persist var essais = 0
			essais = essais + 1
			act(block("Lampe"), "on")
			echo("avant la boucle")
			while true do
			end
			""");
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(program.canRun(), "alimenté"))
			.thenExecute(() -> helper.assertTrue(program.requestRun(""), "lancement"))
			.thenWaitUntil(() -> helper.assertTrue(program.runs() == 1, "lancé"))
			.thenExecute(() -> {
				ScriptError error = program.error();
				helper.assertTrue(error != null && error.key().equals(ScriptError.TOO_MANY_STEPS) && error.kind() == ScriptError.Kind.QUOTA,
					"erreur de quota : " + error);
				helper.assertValueEqual(error.line(), 5, "ligne de la boucle");
				helper.assertTrue(!light.isEnabled(), "aucune action exécutée");
				helper.assertTrue(program.persisted().isEmpty(), "variable persistante non écrite");
				helper.assertValueEqual(program.output(), List.of("avant la boucle"), "sortie gardée");
				helper.assertValueEqual(program.lastSteps(), ProgramSettings.stepsPerRun + 1, "arrêté au quota");
				helper.assertValueEqual(program.state(), ProgrammableBlockEntity.State.ERROR, "état");
				helper.assertTrue(program.statusDetail().bad(), "terminal : état en rouge");
				helper.assertValueEqual(PropertyRegistry.read(program, "error").orElse(-1), 1.0, "propriété error");
				helper.assertTrue(!program.requestRun(""), "pas de relance automatique");
				CompoundTag state = BlockConfigService.screenState(program);
				helper.assertTrue(state.getCompoundOrEmpty(BlockConfigService.CUSTOM).contains(ProgrammableBlockEntity.ERROR_KEY), "erreur dans l'état d'écran");
				helper.assertTrue(!helper.getBlockState(base.west()).getValue(ProgrammableBlock.RUNNING), "écran éteint");
				helper.assertTrue(program.reset(), "réinitialisé");
				helper.assertTrue(program.error() == null && program.requestRun(""), "relancé après réinitialisation");
			})
			.thenWaitUntil(() -> helper.assertTrue(program.runs() == 2 && program.error() != null, "nouvelle erreur"))
			.thenExecute(() -> {
				helper.assertTrue(!light.isEnabled(), "toujours aucun effet");
				helper.assertTrue(ProgramScheduler.maxTickSteps <= ProgramSettings.globalStepsPerTick + ProgramSettings.stepsPerRun,
					"tick borné : " + ProgramScheduler.maxTickSteps);
			})
			.thenSucceed();
	}

	// --- Éditeur et droits -----------------------------------------------------------------------------------------

	/**
	 * Enregistrement : autre menu refusé, source trop longue refusée, erreur d'analyse gardée mais rien ne s'exécute, source
	 * valide recompilée par le serveur, débit de 2 par seconde ; réglages de l'éditeur (fréquence, exécuter, arrêter).
	 */
	@GameTest(maxTicks = 80)
	public void editorSaveValidated(GameTestHelper helper) {
		BlockPos base = new BlockPos(2, 1, 2);
		battery(helper, base);
		ProgrammableBlockEntity program = program(helper, base.east(), "echo(1)");
		ServerPlayer player = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(2, 1, 4), uniqueName("editor"));
		RateLimits.forget(player);
		BlockConfigService.resetRate(player);
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(program.canRun(), "alimenté"))
			.thenExecute(() -> {
				helper.assertTrue(openEditor(helper, player, program), "éditeur ouvert");
				int id = player.containerMenu.containerId;
				helper.assertValueEqual(ProgramService.onSave(player, new ProgramSourcePayload(id + 1, "echo(2)")), ProgramService.Outcome.NO_MENU,
					"autre menu");
				helper.assertValueEqual(ProgramService.onSave(player, new ProgramSourcePayload(id, "\n".repeat(ProgramSettings.sourceMaxLines))),
					ProgramService.Outcome.TOO_LONG, "trop de lignes");
				helper.assertValueEqual(ProgramService.onSave(player, new ProgramSourcePayload(id, "if true then")),
					ProgramService.Outcome.COMPILE_ERROR, "erreur d'analyse");
				helper.assertValueEqual(program.source(), "if true then", "source gardée");
				helper.assertValueEqual(program.state(), ProgrammableBlockEntity.State.COMPILE_ERROR, "état");
				helper.assertTrue(program.error() != null && program.error().key().equals(ScriptError.UNCLOSED), "erreur d'analyse positionnée");
				helper.assertTrue(!program.requestRun(""), "rien ne s'exécute");
				helper.assertValueEqual(ProgramService.onSave(player, new ProgramSourcePayload(id, "echo(\"ok\")")), ProgramService.Outcome.RATE_LIMITED,
					"2 par seconde");
			})
			.thenIdle(21)
			.thenExecute(() -> {
				int id = player.containerMenu.containerId;
				helper.assertValueEqual(ProgramService.onSave(player, new ProgramSourcePayload(id, "persist var k = 0\nk = k + 1\necho(\"ok\", k)")),
					ProgramService.Outcome.COMPILED, "source valide");
				helper.assertValueEqual(BlockConfigService.onConfig(player, new BlockConfigPayload(id, ProgrammableBlockEntity.FIELD_FREQUENCY,
					new ConfigValue.Num(2))), BlockConfigService.Outcome.CHANGED, "fréquence");
				helper.assertValueEqual(program.frequency(), ProgrammableBlockEntity.Frequency.TICK_10, "toutes les 10 ticks");
				helper.assertValueEqual(BlockConfigService.onConfig(player, new BlockConfigPayload(id, ProgrammableBlockEntity.FIELD_FREQUENCY,
					new ConfigValue.Num(0))), BlockConfigService.Outcome.CHANGED, "à la demande");
				helper.assertValueEqual(BlockConfigService.onConfig(player, new BlockConfigPayload(id, ProgrammableBlockEntity.FIELD_RUN,
					new ConfigValue.Text("go"))), BlockConfigService.Outcome.CHANGED, "exécuter depuis l'éditeur");
			})
			.thenWaitUntil(() -> helper.assertTrue(program.runs() == 1 && program.output().equals(List.of("ok 1")), "lancé depuis l'éditeur"))
			.thenExecute(() -> {
				int id = player.containerMenu.containerId;
				helper.assertValueEqual(BlockConfigService.onConfig(player, new BlockConfigPayload(id, ProgrammableBlockEntity.FIELD_STOP,
					new ConfigValue.Bool(true))), BlockConfigService.Outcome.CHANGED, "arrêter");
				helper.assertTrue(program.stopped() && !program.requestRun("") && program.state() == ProgrammableBlockEntity.State.STOPPED,
					"arrêté : plus de lancement");
				helper.assertValueEqual(BlockConfigService.onConfig(player, new BlockConfigPayload(id, ProgrammableBlockEntity.FIELD_RESET,
					new ConfigValue.Bool(true))), BlockConfigService.Outcome.CHANGED, "réinitialiser");
				helper.assertTrue(!program.stopped() && program.persisted().isEmpty() && program.canRun(), "réinitialisé : variables effacées, prêt");
				player.closeContainer();
				ConstructionTests.remove(helper, player);
			})
			.thenSucceed();
	}

	/**
	 * Droits (protection active) : un inconnu n'ouvre pas l'éditeur d'un vaisseau protégé et ne peut rien enregistrer ; un
	 * programme ne voit ni ne commande les blocs d'une grille amarrée d'un autre propriétaire (revue finale, B1 : lectures
	 * masquées) ; même propriétaire, il les voit et agit.
	 */
	@GameTest(environment = PROTECTION, maxTicks = 120)
	public void programRightsAcrossGrids(GameTestHelper helper) {
		ShipBlockStorage storageA = DockingTests.simpleA();
		storageA.setBlockState(new BlockPos(0, 1, 0), ModBlocks.BATTERY.defaultBlockState());
		storageA.setBlockState(new BlockPos(0, 2, 0), facing(ModBlocks.PROGRAMMABLE_BLOCK, Direction.NORTH));
		ShipBlockStorage storageB = DockingTests.simpleB();
		storageB.setBlockState(new BlockPos(1, 1, 0), ModBlocks.BATTERY.defaultBlockState());
		DockingTests.Pair pair = DockingTests.facingPair(helper, new BlockPos(1, 2, 3), storageA, storageB, new Vector3d(0.1, 0.0, 0.0), 0.0);
		ShipEntity a = pair.a();
		ShipEntity b = pair.b();
		ServerPlayer owner = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(1, 5, 3), uniqueName("owner"));
		ServerPlayer stranger = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(2, 5, 3), uniqueName("stranger"));
		RateLimits.forget(stranger);
		a.setOwner(owner.getUUID(), owner.getScoreboardName());
		b.setOwner(stranger.getUUID(), stranger.getScoreboardName());
		BatteryBlockEntity powerA = TopologyTests.hosted(helper, a, new BlockPos(0, 1, 0), BatteryBlockEntity.class);
		powerA.setStored(powerA.capacity());
		BatteryBlockEntity target = TopologyTests.hosted(helper, b, new BlockPos(1, 1, 0), BatteryBlockEntity.class);
		target.setCustomName("Batterie B");
		ProgrammableBlockEntity program = TopologyTests.hosted(helper, a, new BlockPos(0, 2, 0), ProgrammableBlockEntity.class);
		program.setSource("var b = block(\"Batterie B\")\necho(b == nil, len(blocks(\"battery\")))\nif b then echo(act(b, \"off\")) end");
		boolean[] locked = new boolean[1];
		int[] phase = new int[1];
		helper.onEachTick(() -> {
			if (!locked[0] && DockingTests.docking(helper).isReady(a, DockingTests.CONNECTOR_A)) {
				locked[0] = DockingTests.docking(helper).lockForTests(a, DockingTests.CONNECTOR_A, b, DockingTests.CONNECTOR_B)
					== com.spacecraft.ship.dock.DockingService.LockResult.LOCKED;
			}
		});
		helper.succeedWhen(() -> {
			helper.assertTrue(locked[0] && program.canRun(), "verrouillés, programme prêt");
			if (phase[0] == 0) {
				Vec3 near = a.getTransform().toWorld(Vec3.atCenterOf(new BlockPos(0, 2, 0)));
				stranger.snapTo(near.x, near.y + 1.0, near.z, 0.0F, 90.0F);
				helper.assertTrue(!openEditor(helper, stranger, program), "inconnu : éditeur refusé");
				helper.assertValueEqual(ProgramService.onSave(stranger, new ProgramSourcePayload(stranger.containerMenu.containerId, "echo(0)")),
					ProgramService.Outcome.NO_MENU, "sans menu : refusé");
				helper.assertTrue(program.requestRun(""), "lancé par le propriétaire de A");
				phase[0] = 1;
			}
			helper.assertTrue(program.runs() >= 1, "lancé");
			if (phase[0] == 1) {
				// Revue finale (B1) : le bloc d'un autre propriétaire, même amarré, est invisible au programme (ni nom, ni type).
				helper.assertValueEqual(program.output(), List.of("true 1"), "batterie de B invisible, seule celle de A est listée");
				helper.assertValueEqual(program.lastActions(), 0, "aucune action : autre propriétaire");
				helper.assertTrue(target.isEnabled(), "batterie de B intacte");
				b.setOwner(owner.getUUID(), owner.getScoreboardName());
				helper.assertTrue(program.requestRun(""), "relancé");
				phase[0] = 2;
			}
			helper.assertTrue(program.runs() >= 2, "second lancement");
			helper.assertValueEqual(program.output(), List.of("false 2", "true"), "même propriétaire : visible et commandable");
			helper.assertValueEqual(program.lastActions(), 1, "même propriétaire : accordé");
			helper.assertTrue(!target.isEnabled(), "batterie de B arrêtée");
			ConstructionTests.remove(helper, owner);
			ConstructionTests.remove(helper, stranger);
			a.discard();
			b.discard();
		});
	}

	// --- Fréquence et budget ----------------------------------------------------------------------------------------

	/** Fréquence « toutes les 10 ticks » : 10 lancements (± 1) en 100 ticks, compteur persistant. */
	@GameTest(maxTicks = 200)
	public void programFrequencyTen(GameTestHelper helper) {
		BlockPos base = new BlockPos(2, 1, 2);
		battery(helper, base);
		ProgrammableBlockEntity program = program(helper, base.east(), EXAMPLE_COUNTER);
		int[] start = new int[1];
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(program.canRun(), "alimenté"))
			.thenExecute(() -> {
				program.setFrequency(ProgrammableBlockEntity.Frequency.TICK_10);
				start[0] = program.runs();
			})
			.thenIdle(100)
			.thenExecute(() -> {
				int runs = program.runs() - start[0];
				helper.assertTrue(runs >= 9 && runs <= 11, "10 lancements en 100 ticks : " + runs);
				ScriptValue tours = program.persisted().get("tours");
				helper.assertTrue(tours instanceof ScriptValue.Num num && num.value() == program.runs(), "compteur persistant : " + tours);
			})
			.thenSucceed();
	}

	/**
	 * Budget global : 50 programmes de près de 10 000 instructions demandés au même tick, deux fois (à froid, puis code
	 * chaud). Chaque tick coûte au plus 100 000 + 10 000 instructions, tous s'exécutent en 6 ticks ; durée du pire tick au
	 * journal pour les deux tours (cible ≈ 3 ms au pire, code chaud ; marge ×3 assertée).
	 */
	@GameTest(environment = PROGRAM_BUDGET, maxTicks = 160)
	public void globalBudgetDefers(GameTestHelper helper) {
		List<ProgrammableBlockEntity> programs = new ArrayList<>();
		String heavy = "for i = 1, 9990 do end";
		for (int i = 0; i < 50; i++) {
			programs.add(program(helper, new BlockPos(1 + i % 5, 1 + i / 25, 1 + i / 5 % 5), heavy));
		}
		battery(helper, new BlockPos(1, 3, 1));
		battery(helper, new BlockPos(5, 3, 5));
		int[] firstTick = new int[1];
		int[] tick = new int[1];
		double[] coldMs = new double[1];
		helper.onEachTick(() -> tick[0]++);
		Runnable request = () -> {
			ProgramScheduler.maxTickSteps = 0;
			ProgramScheduler.maxTickNanos = 0L;
			for (ProgrammableBlockEntity program : programs) {
				helper.assertTrue(program.requestRun(""), "demande");
			}
			firstTick[0] = tick[0];
		};
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(programs.stream().allMatch(ProgrammableBlockEntity::canRun), "tous alimentés"))
			.thenExecute(request)
			.thenWaitUntil(() -> helper.assertTrue(programs.stream().allMatch(program -> program.runs() == 1), "premier tour exécuté"))
			.thenExecute(() -> {
				helper.assertTrue(ProgramScheduler.maxTickSteps <= ProgramSettings.globalStepsPerTick + ProgramSettings.stepsPerRun,
					"tick borné à froid : " + ProgramScheduler.maxTickSteps);
				coldMs[0] = ProgramScheduler.maxTickNanos / 1.0e6;
			})
			.thenExecute(request)
			.thenWaitUntil(() -> helper.assertTrue(programs.stream().allMatch(program -> program.runs() == 2), "second tour exécuté"))
			.thenExecute(() -> {
				int ticks = tick[0] - firstTick[0];
				int maxSteps = ProgramScheduler.maxTickSteps;
				double warmMs = ProgramScheduler.maxTickNanos / 1.0e6;
				SpaceCraft.LOGGER.info("[ProgramTest] 50 programmes de {} instructions : {} ticks, pire tick {} instructions, {} ms à froid, {} ms "
					+ "code chaud (cible 3 ms)", programs.getFirst().lastSteps(), ticks, maxSteps, String.format("%.3f", coldMs[0]),
					String.format("%.3f", warmMs));
				helper.assertTrue(maxSteps <= ProgramSettings.globalStepsPerTick + ProgramSettings.stepsPerRun, "tick borné : " + maxSteps);
				helper.assertTrue(maxSteps > ProgramSettings.globalStepsPerTick / 2, "le budget est bien utilisé : " + maxSteps);
				helper.assertTrue(ticks <= 7, "tous exécutés en 6 ticks : " + ticks);
				helper.assertTrue(warmMs <= 9.0, "pire tick trop lent : " + warmMs + " ms (cible 3 ms, marge ×3)");
				helper.assertTrue(programs.stream().allMatch(program -> program.error() == null), "aucune erreur");
			})
			.thenSucceed();
	}

	/** Réglage {@code mode = OFF} : aucun lancement (ni demandé, ni périodique), état « désactivés », édition permise. */
	@GameTest(environment = PROGRAMS_OFF, maxTicks = 60)
	public void programsOffSetting(GameTestHelper helper) {
		BlockPos base = new BlockPos(2, 1, 2);
		battery(helper, base);
		ProgrammableBlockEntity program = program(helper, base.east(), "echo(1)");
		program.setFrequency(ProgrammableBlockEntity.Frequency.TICK_1);
		ServerPlayer player = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(2, 1, 4), uniqueName("off"));
		RateLimits.forget(player);
		helper.startSequence()
			.thenIdle(10)
			.thenExecute(() -> {
				helper.assertValueEqual(program.state(), ProgrammableBlockEntity.State.DISABLED, "désactivés");
				helper.assertTrue(!program.requestRun(""), "lancement refusé");
				helper.assertTrue(program.statusDetail().bad() && program.statusDetail().key().endsWith("disabled"), "terminal");
				helper.assertTrue(openEditor(helper, player, program), "éditeur ouvert");
				helper.assertValueEqual(ProgramService.onSave(player, new ProgramSourcePayload(player.containerMenu.containerId, "echo(2)")),
					ProgramService.Outcome.COMPILED, "édition permise");
			})
			.thenIdle(10)
			.thenExecute(() -> {
				helper.assertValueEqual(program.runs(), 0, "aucun lancement, même périodique");
				player.closeContainer();
				ConstructionTests.remove(helper, player);
			})
			.thenSucceed();
	}

	// --- Vaisseaux ---------------------------------------------------------------------------------------------------

	/** À bord : état gardé au rechargement du vaisseau (source, variables, fréquence, sortie, erreur), recompilé. */
	@GameTest(environment = NO_GRAVITY, maxTicks = 80)
	public void programStateSurvivesShipReload(GameTestHelper helper) {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, new BlockPos(0, 0, 0), new BlockPos(3, 0, 2), TopologyTests.armor());
		storage.setBlockState(new BlockPos(0, 1, 1), ModBlocks.BATTERY.defaultBlockState());
		storage.setBlockState(new BlockPos(1, 1, 1), facing(ModBlocks.PROGRAMMABLE_BLOCK, Direction.NORTH));
		storage.setBlockState(new BlockPos(2, 1, 1), facing(ModBlocks.PROGRAMMABLE_BLOCK, Direction.NORTH));
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(1, 3, 2));
		BatteryBlockEntity battery = TopologyTests.hosted(helper, ship, new BlockPos(0, 1, 1), BatteryBlockEntity.class);
		battery.setStored(battery.capacity());
		ProgrammableBlockEntity good = TopologyTests.hosted(helper, ship, new BlockPos(1, 1, 1), ProgrammableBlockEntity.class);
		ProgrammableBlockEntity bad = TopologyTests.hosted(helper, ship, new BlockPos(2, 1, 1), ProgrammableBlockEntity.class);
		good.setSource(EXAMPLE_COUNTER);
		bad.setSource("var z = 0\necho(1 / z)");
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(good.canRun() && bad.canRun(), "alimentés à bord"))
			.thenExecute(() -> {
				helper.assertTrue(good.requestRun("") && bad.requestRun(""), "lancés");
			})
			.thenWaitUntil(() -> helper.assertTrue(good.runs() == 1 && bad.runs() == 1, "exécutés à bord"))
			.thenExecute(() -> {
				good.setFrequency(ProgrammableBlockEntity.Frequency.TICK_100);
				helper.assertTrue(bad.error() != null && bad.error().key().equals(ScriptError.DIVISION_BY_ZERO), "erreur d'exécution");
				CompoundTag saved = TopologyTests.save(helper, ship);
				ShipEntity reloaded = TopologyTests.read(helper, saved);
				ProgrammableBlockEntity good2 = TopologyTests.hosted(helper, reloaded, new BlockPos(1, 1, 1), ProgrammableBlockEntity.class);
				ProgrammableBlockEntity bad2 = TopologyTests.hosted(helper, reloaded, new BlockPos(2, 1, 1), ProgrammableBlockEntity.class);
				helper.assertValueEqual(good2.source(), EXAMPLE_COUNTER, "source");
				helper.assertValueEqual(good2.persisted().get("tours"), new ScriptValue.Num(1.0), "variable persistante");
				helper.assertValueEqual(good2.frequency(), ProgrammableBlockEntity.Frequency.TICK_100, "fréquence");
				helper.assertValueEqual(good2.output(), good.output(), "sortie");
				helper.assertTrue(good2.compiled() != null && good2.error() == null, "recompilé au chargement");
				helper.assertTrue(good2.blockId() == good.blockId(), "même identifiant");
				ScriptError error = bad2.error();
				helper.assertTrue(error != null && error.key().equals(ScriptError.DIVISION_BY_ZERO) && error.line() == 2, "erreur gardée : " + error);
				helper.assertValueEqual(bad2.state(), ProgrammableBlockEntity.State.ERROR, "toujours arrêté");
				reloaded.discard();
				ship.discard();
			})
			.thenSucceed();
	}

	private static final BlockPos S_MERGE = new BlockPos(4, 0, 1);
	private static final BlockPos A_MERGE = new BlockPos(6, 0, 1);
	private static final BlockPos BRIDGE = new BlockPos(5, 1, 1);
	private static final BlockPos S_BATTERY = new BlockPos(1, 1, 1);
	private static final BlockPos S_PROGRAM = new BlockPos(2, 1, 1);
	private static final BlockPos S_LIGHT = new BlockPos(0, 1, 1);
	private static final BlockPos A_LIGHT_1 = new BlockPos(7, 1, 1);
	private static final BlockPos A_LIGHT_2 = new BlockPos(8, 1, 1);
	private static final String GROUP_PROGRAM = """
		persist var tours = 0
		tours = tours + 1
		var n = 0
		for l in group("Lampes") do n = n + 1 end
		act(group("Lampes"), "off")
		echo(tours, n)
		""";

	/**
	 * À bord, scission puis fusion : le programme compte et éteint le groupe « Lampes » de sa construction ; après la
	 * scission, il ne voit plus que sa moitié ; après la fusion, de nouveau les trois. Identifiant et variables gardés.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 200)
	public void programSurvivesSplitAndMerge(GameTestHelper helper) {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, new BlockPos(0, 0, 0), new BlockPos(3, 0, 2), TopologyTests.armor());
		storage.setBlockState(S_MERGE, ModBlocks.MERGE_BLOCK.defaultBlockState().setValue(SEBlock.FACING, Direction.EAST));
		storage.setBlockState(A_MERGE, ModBlocks.MERGE_BLOCK.defaultBlockState().setValue(SEBlock.FACING, Direction.WEST));
		TopologyTests.box(storage, new BlockPos(7, 0, 0), new BlockPos(8, 0, 2), TopologyTests.armor());
		TopologyTests.box(storage, new BlockPos(3, 1, 1), new BlockPos(6, 1, 1), TopologyTests.armor());
		storage.setBlockState(S_BATTERY, ModBlocks.BATTERY.defaultBlockState());
		storage.setBlockState(S_PROGRAM, facing(ModBlocks.PROGRAMMABLE_BLOCK, Direction.NORTH));
		for (BlockPos light : List.of(S_LIGHT, A_LIGHT_1, A_LIGHT_2)) {
			storage.setBlockState(light, ModBlocks.INTERIOR_LIGHT.defaultBlockState());
		}
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(0, 3, 2));
		BatteryBlockEntity battery = TopologyTests.hosted(helper, ship, S_BATTERY, BatteryBlockEntity.class);
		battery.setStored(battery.capacity());
		ProgrammableBlockEntity program = TopologyTests.hosted(helper, ship, S_PROGRAM, ProgrammableBlockEntity.class);
		program.setSource(GROUP_PROGRAM);
		long programId = program.blockId();
		List<InteriorLightBlockEntity> lights = new ArrayList<>();
		for (BlockPos pos : List.of(S_LIGHT, A_LIGHT_1, A_LIGHT_2)) {
			InteriorLightBlockEntity light = TopologyTests.hosted(helper, ship, pos, InteriorLightBlockEntity.class);
			light.addGroup("Lampes");
			lights.add(light);
		}
		ShipEntity[] child = new ShipEntity[1];
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(program.canRun(), "alimenté à bord"))
			.thenExecute(() -> helper.assertTrue(program.requestRun(""), "premier lancement"))
			.thenWaitUntil(() -> helper.assertTrue(program.runs() == 1, "exécuté"))
			.thenExecute(() -> {
				helper.assertValueEqual(program.output(), List.of("1 3"), "trois lampes avant la scission");
				helper.assertTrue(lights.stream().noneMatch(SEBlockEntity::isEnabled), "toutes éteintes");
				TopologyTests.removeAndSplit(ship, BRIDGE);
				child[0] = TopologyTests.onlyChild(helper, ship);
				lights.set(1, TopologyTests.hosted(helper, child[0], A_LIGHT_1, InteriorLightBlockEntity.class));
				lights.set(2, TopologyTests.hosted(helper, child[0], A_LIGHT_2, InteriorLightBlockEntity.class));
				lights.forEach(light -> light.setEnabled(true));
				helper.assertTrue(TopologyTests.hosted(helper, ship, S_PROGRAM, ProgrammableBlockEntity.class) == program, "programme resté dans S");
				helper.assertTrue(program.requestRun(""), "lancement après la scission");
			})
			.thenWaitUntil(() -> helper.assertTrue(program.runs() == 2, "exécuté après la scission"))
			.thenExecute(() -> {
				helper.assertValueEqual(program.output(), List.of("2 1"), "une seule lampe dans sa construction");
				helper.assertTrue(!lights.get(0).isEnabled() && lights.get(1).isEnabled() && lights.get(2).isEnabled(), "seule celle de S éteinte");
			})
			.thenIdle(3)
			.thenExecute(() -> {
				ShipEntity a = child[0];
				LocalMapping mapping = LocalMapping.merge(AxisRotation.IDENTITY, A_MERGE, S_MERGE, Direction.EAST);
				Vec3 center = new Vec3(a.getCenterOfMass().x(), a.getCenterOfMass().y(), a.getCenterOfMass().z());
				Vec3 inS = mapping.apply(center);
				Vector3d world = ship.getTransform().localToWorld(inS.x, inS.y, inS.z, new Vector3d());
				a.setPose(world, new Quaterniond(ship.getTransform().rotation()));
				helper.assertValueEqual(MergeService.merge(ship, S_MERGE, a, A_MERGE), MergeService.Result.MERGED, "fusion");
				lights.set(1, TopologyTests.hosted(helper, ship, mapping.apply(A_LIGHT_1), InteriorLightBlockEntity.class));
				lights.set(2, TopologyTests.hosted(helper, ship, mapping.apply(A_LIGHT_2), InteriorLightBlockEntity.class));
				helper.assertTrue(lights.get(1).isEnabled() && lights.get(2).isEnabled(), "lampes de A toujours allumées");
				helper.assertTrue(program.blockId() == programId, "même identifiant");
				helper.assertTrue(program.requestRun(""), "lancement après la fusion");
			})
			.thenWaitUntil(() -> helper.assertTrue(program.runs() == 3, "exécuté après la fusion"))
			.thenExecute(() -> {
				helper.assertValueEqual(program.output(), List.of("3 3"), "de nouveau trois lampes, compteur gardé");
				helper.assertTrue(lights.stream().noneMatch(SEBlockEntity::isEnabled), "toutes éteintes après la fusion");
				ship.discard();
			})
			.thenSucceed();
	}

	// --- Exemples du README -------------------------------------------------------------------------------------------

	/** Les exemples du guide compilent ; réacteur sur batterie basse, sas par argument, foreuses sur cargo plein. */
	@GameTest(maxTicks = 160)
	public void readmeExamplesWork(GameTestHelper helper) {
		for (String example : List.of(EXAMPLE_REACTOR, EXAMPLE_AIRLOCK, EXAMPLE_CARGO, EXAMPLE_COUNTER, EXAMPLE_ROTOR, EXAMPLE_PROJECTOR,
			EXAMPLE_WEAPONS, EXAMPLE_STOCK, EXAMPLE_SORTER)) {
			ScriptCompiler.compile(example, ScriptLimits.DEFAULT);
		}
		BlockPos base = new BlockPos(1, 1, 1);
		BatteryBlockEntity battery = battery(helper, base);
		// Petit réacteur 2×2×2 (de (2, 1, 3) à (3, 2, 4)), contre les programmes du sas et du cargo : même grille.
		ReactorBlockEntity reactor = place(helper, base.offset(1, 0, 2), ModBlocks.SMALL_REACTOR.defaultBlockState(), ReactorBlockEntity.class);
		reactor.addGroup("Réacteurs");
		reactor.setEnabled(false);
		ProgrammableBlockEntity reactorProgram = program(helper, base.south(), EXAMPLE_REACTOR);
		SlidingDoorBlockEntity door = place(helper, base.east(2), facing(ModBlocks.SLIDING_DOOR, Direction.NORTH), SlidingDoorBlockEntity.class);
		door.addGroup("Sas");
		ProgrammableBlockEntity airlock = program(helper, base.east().south(), EXAMPLE_AIRLOCK);
		var cargo = place(helper, base.east(3), ModBlocks.SMALL_CARGO_CONTAINER.defaultBlockState(),
			com.spacecraft.content.blockentity.CargoContainerBlockEntity.class);
		cargo.setCustomName("Cargo");
		cargo.setItem(0, new ItemStack(net.minecraft.world.item.Items.IRON_INGOT, 12));
		var drill = place(helper, base.east(4), facing(ModBlocks.SHIP_DRILL, Direction.UP), com.spacecraft.tools.ShipToolBlockEntity.class);
		drill.addGroup("Foreuses");
		ProgrammableBlockEntity cargoProgram = program(helper, base.east(2).south(), EXAMPLE_CARGO);
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(reactorProgram.canRun() && airlock.canRun() && cargoProgram.canRun(), "alimentés"))
			.thenExecute(() -> {
				battery.setStored(battery.capacity() * 0.1);
				helper.assertTrue(reactorProgram.requestRun("") && airlock.requestRun("ouvrir") && cargoProgram.requestRun(""), "lancements");
			})
			.thenWaitUntil(() -> helper.assertTrue(reactorProgram.runs() == 1 && airlock.runs() == 1 && cargoProgram.runs() == 1, "exécutés"))
			.thenExecute(() -> {
				helper.assertTrue(reactor.isEnabled(), "batterie basse : réacteur démarré");
				helper.assertValueEqual(reactorProgram.output(), List.of("Charge moyenne : 10 %"), "sortie du réacteur");
				helper.assertTrue(cargoProgram.output().getFirst().startsWith("Cargo :") && cargoProgram.output().getLast().equals("Fer : 12"),
					"sortie du cargo : " + cargoProgram.output());
				helper.assertTrue(drill.isContinuous(), "cargo presque vide : foreuse en service");
			})
			.thenWaitUntil(() -> helper.assertTrue(helper.getBlockState(base.east(2)).getValue(SlidingDoorBlock.OPEN), "sas ouvert"))
			.thenExecute(() -> {
				for (int slot = 0; slot < cargo.getContainerSize(); slot++) {
					cargo.setItem(slot, new ItemStack(net.minecraft.world.item.Items.COBBLESTONE, 64));
				}
				helper.assertTrue(airlock.requestRun("fermer") && cargoProgram.requestRun("") && airlock.requestRun("autre"), "seconds lancements");
			})
			.thenWaitUntil(() -> helper.assertTrue(airlock.runs() == 3 && cargoProgram.runs() == 2, "exécutés"))
			.thenExecute(() -> {
				helper.assertTrue(!drill.isContinuous(), "cargo plein : foreuse arrêtée");
				helper.assertValueEqual(airlock.output(), List.of("Argument attendu : ouvrir ou fermer"), "argument inconnu");
				drill.setContinuous(false);
			})
			.thenWaitUntil(() -> helper.assertTrue(!helper.getBlockState(base.east(2)).getValue(SlidingDoorBlock.OPEN), "sas fermé"))
			.thenSucceed();
	}

	/**
	 * Exemples « garder un stock » et « régler un trieur » : le trieur reçoit ses lingots, l'assembleur fabrique ce qui manque avec le fer
	 * rangé derrière lui, sans recommander ce qui est déjà en file ; le stock atteint, plus aucune commande.
	 */
	@GameTest(maxTicks = 300)
	public void programKeepsStock(GameTestHelper helper) {
		BlockPos sorterPos = new BlockPos(3, 1, 3);
		helper.setBlock(sorterPos.east(), ModBlocks.SMALL_CARGO_CONTAINER);
		keepsStock(helper, sorterPos, sorterPos.east(), 0);
	}

	/** Le même programme, ses objets dans les derniers des 729 emplacements d'un grand conteneur : compte, trieur et assembleur les voient. */
	@GameTest(maxTicks = 300)
	public void programKeepsStockInALargeCargo(GameTestHelper helper) {
		BlockPos sorterPos = new BlockPos(3, 2, 3);
		BlockPos cargoPos = Footprints.mainAt(ModBlocks.LARGE_CARGO_CONTAINER_3X3X3, new BlockPos(4, 1, 2), ShapeOrientation.NORTH_UP);
		Footprints.place(helper, ModBlocks.LARGE_CARGO_CONTAINER_3X3X3, cargoPos, ShapeOrientation.NORTH_UP);
		keepsStock(helper, sorterPos, cargoPos, 724);
	}

	private static void keepsStock(GameTestHelper helper, BlockPos sorterPos, BlockPos cargoPos, int firstSlot) {
		helper.setBlock(sorterPos.west(2), ModBlocks.ASSEMBLER);
		helper.setBlock(sorterPos.west(), ModBlocks.CONVEYOR_TUBE);
		Footprints.place(helper, ModBlocks.CONVEYOR_SORTER, sorterPos, ShapeOrientation.EAST_UP);
		battery(helper, sorterPos.above());
		var assembler = helper.getBlockEntity(sorterPos.west(2), com.spacecraft.content.blockentity.MachineBlockEntity.class);
		var sorter = helper.getBlockEntity(sorterPos, com.spacecraft.content.blockentity.ConveyorSorterBlockEntity.class);
		var cargo = helper.getBlockEntity(cargoPos, com.spacecraft.content.blockentity.CargoContainerBlockEntity.class);
		sorter.setCustomName("Tri lingots");
		sorter.setBlacklist(true);
		// Filtre plein d'autre chose : le programme le vide puis le remplit dans le même lancement.
		for (int slot = 0; slot < com.spacecraft.grid.conveyor.SorterFilter.SIZE; slot++) {
			sorter.setFilterSlot(slot, new ItemStack(net.minecraft.world.item.Items.COBBLESTONE));
		}
		cargo.setItem(firstSlot, new ItemStack(net.minecraft.world.item.Items.IRON_INGOT, 64));
		for (int i = 1; i <= 3; i++) {
			cargo.setItem(firstSlot + i, new ItemStack(ModItems.STEEL_PLATE, 64));
		}
		cargo.setItem(firstSlot + 4, new ItemStack(ModItems.STEEL_PLATE, 6));
		ProgrammableBlockEntity sort = program(helper, sorterPos.above().west(), EXAMPLE_SORTER);
		ProgrammableBlockEntity stock = program(helper, sorterPos.above(2), EXAMPLE_STOCK);
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(sort.canRun() && stock.canRun(), "alimentés"))
			.thenExecute(() -> helper.assertTrue(sort.requestRun("") && stock.requestRun(""), "lancements"))
			.thenWaitUntil(() -> helper.assertTrue(sort.runs() == 1 && stock.runs() == 1, "exécutés"))
			.thenExecute(() -> {
				helper.assertValueEqual(sort.output(), List.of("Trieur réglé"), "sortie du trieur : " + sort.error());
				helper.assertValueEqual(sorter.filter().count(), 4, "quatre lingots au filtre");
				helper.assertFalse(sorter.filter().blacklist(), "liste blanche");
				helper.assertFalse(sorter.filter().contains(net.minecraft.world.item.Items.COBBLESTONE), "ancien filtre vidé");
				helper.assertValueEqual(stock.output(), List.of("Commandé : 2"), "sortie du stock");
				helper.assertValueEqual(assembler.queued(ModItems.STEEL_PLATE), 2, "deux plaques en file");
				helper.assertTrue(stock.requestRun(""), "relancé aussitôt");
			})
			.thenWaitUntil(() -> helper.assertValueEqual(stock.runs(), 2, "exécuté"))
			.thenExecute(() -> helper.assertValueEqual(stock.output(), List.of("En stock : 198 ; en cours : 2"), "rien de commandé en double"))
			.thenWaitUntil(() -> helper.assertValueEqual(TopologyTests.count(assembler, ModItems.STEEL_PLATE), 2, "plaques fabriquées"))
			.thenExecute(() -> {
				helper.assertValueEqual(TopologyTests.count(cargo, net.minecraft.world.item.Items.IRON_INGOT), 58, "fer pris derrière le trieur");
				helper.assertTrue(stock.requestRun(""), "relancé");
			})
			.thenWaitUntil(() -> helper.assertValueEqual(stock.runs(), 3, "exécuté"))
			.thenExecute(() -> helper.assertValueEqual(stock.output(), List.of("En stock : 200 ; en cours : 0"), "stock atteint"))
			.thenSucceed();
	}

	/**
	 * Fonctions d'écran sur une construction sans écran : liste vide, faux ; conteneur, erreur qui donne son nom ; bloc retiré depuis le
	 * lancement qui l'a gardé, faux sans erreur (l'hôte le dit absent).
	 */
	@GameTest(maxTicks = 100)
	public void screenFunctionsWithoutScreen(GameTestHelper helper) {
		BlockPos base = new BlockPos(2, 1, 2);
		battery(helper, base);
		BlockPos cargoPos = base.above();
		place(helper, cargoPos, ModBlocks.SMALL_CARGO_CONTAINER.defaultBlockState(), SEBlockEntity.class).setCustomName("Cargo");
		ProgrammableBlockEntity lists = program(helper, base.east(), "echo(write(blocks(\"screen\"), \"a\"), bar(group(\"Vide\"), 1))");
		ProgrammableBlockEntity wrong = program(helper, base.west(), "write(block(\"Cargo\"), \"a\")");
		ProgrammableBlockEntity kept = program(helper, base.south(),
			"persist var e = block(\"Cargo\")\nif arg() == \"écrire\" then echo(exists(e), write(e, \"a\")) end");
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(lists.canRun() && wrong.canRun() && kept.canRun(), "alimentés"))
			.thenExecute(() -> helper.assertTrue(lists.requestRun("") && wrong.requestRun("") && kept.requestRun(""), "lancements"))
			.thenWaitUntil(() -> helper.assertTrue(lists.runs() == 1 && wrong.runs() == 1 && kept.runs() == 1, "exécutés"))
			.thenExecute(() -> {
				helper.assertValueEqual(lists.output(), List.of("false false"), "aucun écran : " + lists.error());
				ScriptError error = wrong.error();
				helper.assertTrue(error != null && error.key().equals(ScriptError.NOT_A_SCREEN) && error.args().equals(List.of("Cargo")),
					"un conteneur n'est pas un écran : " + error);
				helper.setBlock(cargoPos, net.minecraft.world.level.block.Blocks.AIR);
			})
			.thenWaitUntil(() -> helper.assertTrue(kept.canRun() && kept.requestRun("écrire"), "relancé"))
			.thenWaitUntil(() -> helper.assertValueEqual(kept.runs(), 2, "exécuté"))
			.thenExecute(() -> helper.assertValueEqual(kept.output(), List.of("false false"), "bloc retiré : " + kept.error()))
			.thenSucceed();
	}

	// --- Branchements avec les lots 1, 3 et 5 (fusion, P9_DESIGN §10.5) ------------------------------------------------

	/** Angle de l'articulation en degrés (unité de la propriété {@code value} et de {@code set_target}). */
	private static double degrees(JointBaseBlockEntity joint) {
		return Math.toDegrees(joint.value());
	}

	/**
	 * Lot 1 : l'exemple « rotor vers un angle » du README pilote un rotor du monde nommé « Tourelle », dans les unités
	 * d'affichage choisies à la fusion du lot 1 ({@code get(rotor, "value")} en degrés, {@code set_target} en degrés).
	 * Lancement « 45 » : cible π/4 rad, l'angle affiché est celui d'avant le lancement (tout ou rien) ; le rotor s'arrête
	 * exactement à 45° ; relancé, « Atteint » sans action ; puis « −30 » ; un argument qui n'est pas un nombre ne fait rien.
	 * Revue finale (I8) : après plus de deux tours à pleine vitesse, « 90 » prend le chemin le plus court (sans dérouler les
	 * tours), la propriété {@code value} se lit dans un tour et l'exemple dit « Atteint » ; « 270 » s'arrête sur −90° et est
	 * reconnu atteint.
	 */
	@GameTest(maxTicks = 900)
	public void programOrientsRotor(GameTestHelper helper) {
		JointBaseBlockEntity rotor = JointTests.worldBase(helper, new BlockPos(2, 1, 2), ModBlocks.ROTOR, Direction.UP, 1);
		rotor.setCustomName("Tourelle");
		double[] spun = new double[1];
		// Contre la batterie de la base (3, 1, 2) : même grille.
		ProgrammableBlockEntity program = program(helper, new BlockPos(3, 1, 3), EXAMPLE_ROTOR);
		helper.startSequence()
			.thenWaitUntil(() -> {
				ShipEntity head = JointTests.head(helper, rotor);
				helper.assertTrue(head != null && JointTests.clusterJoint(head) != null && program.canRun(), "tête formée, programme alimenté");
			})
			.thenExecute(() -> helper.assertTrue(program.requestRun("45"), "lancement « 45 »"))
			.thenWaitUntil(() -> helper.assertTrue(program.runs() == 1, "exécuté"))
			.thenExecute(() -> {
				helper.assertTrue(program.error() == null, "sans erreur : " + program.error());
				helper.assertValueEqual(program.output(), List.of("Rotor à 0°, vers 45°"), "sortie du premier lancement");
				helper.assertValueEqual(program.lastActions(), 1, "une action");
				helper.assertTrue(rotor.mode() == JointDrive.Mode.TARGET && Math.abs(rotor.target() - Math.PI / 4.0) < 1.0e-12,
					"cible 45° = π/4 rad : " + rotor.target());
			})
			.thenWaitUntil(() -> helper.assertTrue(Math.abs(rotor.value() - Math.PI / 4.0) < 1.0e-12 && rotor.rate() == 0.0,
				"rotor arrêté à 45° : " + degrees(rotor)))
			.thenExecute(() -> {
				helper.assertTrue(Math.abs(PropertyRegistry.read(rotor, "value").orElse(Double.NaN) - 45.0) < 1.0e-9, "propriété value en degrés");
				helper.assertTrue(program.requestRun("45"), "relance « 45 »");
			})
			.thenWaitUntil(() -> helper.assertTrue(program.runs() == 2, "exécuté"))
			.thenExecute(() -> {
				helper.assertValueEqual(program.output(), List.of("Atteint : 45°"), "sortie à la cible");
				helper.assertValueEqual(program.lastActions(), 0, "aucune action à la cible");
				helper.assertTrue(program.requestRun("-30"), "lancement « -30 »");
			})
			.thenWaitUntil(() -> helper.assertTrue(program.runs() == 3, "exécuté"))
			.thenExecute(() -> helper.assertValueEqual(program.output(), List.of("Rotor à 45°, vers -30°"), "sortie vers −30°"))
			.thenWaitUntil(() -> helper.assertTrue(Math.abs(rotor.value() + Math.PI / 6.0) < 1.0e-12 && rotor.rate() == 0.0,
				"rotor arrêté à −30° : " + degrees(rotor)))
			.thenExecute(() -> helper.assertTrue(program.requestRun("droite"), "argument qui n'est pas un nombre"))
			.thenWaitUntil(() -> helper.assertTrue(program.runs() == 4, "exécuté"))
			.thenExecute(() -> {
				helper.assertValueEqual(program.output(), List.of("Argument attendu : un angle en degrés"), "message");
				helper.assertTrue(program.error() == null && program.lastActions() == 0
					&& Math.abs(rotor.target() + Math.PI / 6.0) < 1.0e-12, "rien fait");
				// Revue finale (I8) : plus de deux tours à pleine vitesse, puis le même exemple.
				rotor.setVelocity(rotor.definition().maxRate());
			})
			.thenWaitUntil(() -> helper.assertTrue(rotor.value() > 4.0 * Math.PI + 0.3, "plus de deux tours : " + degrees(rotor)))
			.thenExecute(() -> {
				spun[0] = rotor.value();
				helper.assertTrue(program.requestRun("90"), "« 90 » après deux tours");
			})
			.thenWaitUntil(() -> helper.assertTrue(program.runs() == 5, "exécuté"))
			.thenWaitUntil(() -> helper.assertTrue(rotor.rate() == 0.0 && Math.abs(rotor.turnValue() - Math.PI / 2.0) < 1.0e-9,
				"rotor arrêté à 90° (dans un tour) : " + degrees(rotor)))
			.thenExecute(() -> {
				helper.assertTrue(Math.abs(rotor.value() - spun[0]) <= Math.PI + 0.5, "chemin le plus court, sans dérouler les tours : "
					+ degrees(rotor) + "° depuis " + Math.toDegrees(spun[0]) + "°");
				helper.assertTrue(Math.abs(PropertyRegistry.read(rotor, "value").orElse(Double.NaN) - 90.0) < 1.0e-6,
					"propriété value ramenée dans un tour");
				helper.assertTrue(program.requestRun("90"), "relance « 90 »");
			})
			.thenWaitUntil(() -> helper.assertTrue(program.runs() == 6, "exécuté"))
			.thenExecute(() -> {
				helper.assertValueEqual(program.output(), List.of("Atteint : 90°"), "atteint après plusieurs tours");
				helper.assertTrue(program.requestRun("270"), "« 270 » : même position que −90°");
			})
			.thenWaitUntil(() -> helper.assertTrue(program.runs() == 7, "exécuté"))
			.thenWaitUntil(() -> helper.assertTrue(rotor.rate() == 0.0 && Math.abs(rotor.turnValue() + Math.PI / 2.0) < 1.0e-9,
				"rotor arrêté à 270° = −90° : " + degrees(rotor)))
			.thenExecute(() -> helper.assertTrue(program.requestRun("270"), "relance « 270 »"))
			.thenWaitUntil(() -> helper.assertTrue(program.runs() == 8, "exécuté"))
			.thenExecute(() -> {
				helper.assertValueEqual(program.output(), List.of("Atteint : -90°"), "270° reconnu atteint (écart ramené dans un tour)");
				JointTests.discardHead(helper, rotor);
			})
			.thenSucceed();
	}

	/**
	 * {@code add_head} est réservée aux joueurs (la tête est payée par leur inventaire) : un programme qui la lance sur un rotor
	 * s'arrête sur l'erreur {@code player_only_action}, à sa ligne, et rien n'est exécuté (avant : {@code act} rendait vrai sans
	 * effet). L'action reste déclarée pour le terminal, la barre d'outils d'un poste et le panneau de boutons. Base sans plaque
	 * d'acier dans son cargo : aucune tête ne se forme, il n'y a pas de vaisseau à retirer.
	 */
	@GameTest(maxTicks = 100)
	public void programRefusesAddHead(GameTestHelper helper) {
		JointBaseBlockEntity rotor = JointTests.worldBase(helper, new BlockPos(2, 1, 2), ModBlocks.ROTOR, Direction.UP, 0);
		rotor.setCustomName("Tourelle");
		// Contre la batterie de la base (3, 1, 2) : même grille.
		ProgrammableBlockEntity program = program(helper, new BlockPos(3, 1, 3), "act(block(\"Tourelle\"), \"add_head\")");
		helper.assertTrue(BlockActions.find(ModBlockEntities.JOINT_BASE, "add_head") != null, "add_head toujours déclarée (terminal, barre, bouton)");
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(program.canRun(), "programme alimenté"))
			.thenExecute(() -> helper.assertTrue(program.requestRun(""), "lancement demandé"))
			.thenWaitUntil(() -> helper.assertTrue(program.runs() == 1, "exécuté"))
			.thenExecute(() -> {
				ScriptError error = program.error();
				helper.assertTrue(error != null && ScriptError.PLAYER_ONLY_ACTION.equals(error.key()) && error.line() == 1
					&& error.args().equals(List.of("add_head")), "erreur « réservée aux joueurs » à la ligne 1 : " + error);
				helper.assertValueEqual(program.lastActions(), 0, "rien d'exécuté");
				helper.assertTrue(!rotor.hasHead(), "aucune tête posée");
			})
			.thenSucceed();
	}

	/**
	 * Lots 3 et 5 : l'exemple « soudeuses et projection » du README lit le projecteur ({@code complete}, {@code remaining},
	 * {@code conflicts}) et les soudeuses ({@code active}, {@code blocked}). Plan : le projecteur et une armure légère, projetée
	 * juste devant une soudeuse de vaisseau sans cargo. Premier lancement : un bloc restant, la soudeuse mise en service ; elle
	 * manque de plaques (bloquée) : le second lancement la compte ; l'armure posée, la projection est achevée et le troisième
	 * lancement coupe la soudeuse.
	 */
	@GameTest(maxTicks = 200)
	public void programWatchesProjectorAndWelders(GameTestHelper helper) {
		ShipBlockStorage storage = new ShipBlockStorage();
		storage.setBlockState(BlockPos.ZERO, facing(ModBlocks.PROJECTOR, Direction.NORTH));
		storage.setBlockState(new BlockPos(0, 0, 1), ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
		BlueprintData plan = BlueprintData.capture(UUID.randomUUID(), "Essai", UUID.randomUUID(), "Testeur", System.currentTimeMillis(),
			storage, state -> state.is(ModBlocks.PROJECTOR));
		BlockPos batteryPos = new BlockPos(1, 1, 2);
		battery(helper, batteryPos);
		BlockPos projectorPos = batteryPos.east();
		BlockPos armorPos = projectorPos.south();
		ProjectorBlockEntity projector = place(helper, projectorPos, facing(ModBlocks.PROJECTOR, Direction.NORTH), ProjectorBlockEntity.class);
		projector.setCustomName("Projecteur");
		projector.setPlan(plan);
		// Soudeuse contre la batterie, tournée vers la case projetée (devant elle, appuyée sur le projecteur).
		ShipToolBlockEntity welder = place(helper, batteryPos.south(), facing(ModBlocks.SHIP_WELDER, Direction.EAST), ShipToolBlockEntity.class);
		// Propriétaire : sans lui, sur le serveur de test (multijoueur), rien hors de sa grille (revue finale, I4).
		welder.setPlacer(ShipToolGameTests.TOOL_OWNER);
		welder.addGroup("Soudeuses");
		ProgrammableBlockEntity program = program(helper, batteryPos.north(), EXAMPLE_PROJECTOR);
		// Même propriétaire que la soudeuse : un programme sans propriétaire ne commande pas le bloc d'un autre (revue finale).
		program.setPlacer(ShipToolGameTests.TOOL_OWNER);
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(program.canRun() && projector.isProjecting(), "programme alimenté, projection active"))
			.thenExecute(() -> {
				helper.assertValueEqual(projector.refreshReport().remaining(), 1, "une armure à construire");
				helper.assertTrue(!welder.isActive(), "soudeuse à l'arrêt");
				helper.assertTrue(program.requestRun(""), "premier lancement");
			})
			.thenWaitUntil(() -> helper.assertTrue(program.runs() == 1, "exécuté"))
			.thenExecute(() -> {
				helper.assertTrue(program.error() == null, "sans erreur : " + program.error());
				helper.assertValueEqual(program.output(), List.of("Blocs restants : 1 ; mauvais blocs : 0 ; soudeuses bloquées : 0"), "sortie");
				helper.assertTrue(welder.isContinuous(), "soudeuse mise en service");
			})
			.thenWaitUntil(() -> helper.assertTrue(PropertyRegistry.read(welder, "active").orElse(0.0) == 1.0
				&& PropertyRegistry.read(welder, "blocked").orElse(0.0) == 1.0
				&& PropertyRegistry.read(welder, "status").orElse(-1.0) == ShipToolStatus.MISSING.ordinal(),
				"soudeuse active et bloquée (plaque manquante) : " + welder.status()))
			.thenExecute(() -> helper.assertTrue(program.requestRun(""), "second lancement"))
			.thenWaitUntil(() -> helper.assertTrue(program.runs() == 2, "exécuté"))
			.thenExecute(() -> {
				helper.assertValueEqual(program.output(), List.of("Blocs restants : 1 ; mauvais blocs : 0 ; soudeuses bloquées : 1"), "soudeuse comptée");
				helper.setBlock(armorPos, ModBlocks.LIGHT_ARMOR_BLOCK);
				helper.assertTrue(projector.refreshReport().complete(), "projection achevée : " + projector.report());
				helper.assertTrue(program.requestRun(""), "troisième lancement");
			})
			.thenWaitUntil(() -> helper.assertTrue(program.runs() == 3, "exécuté"))
			.thenExecute(() -> {
				helper.assertValueEqual(program.output(), List.of("Projection achevée"), "sortie à la fin");
				helper.assertTrue(!welder.isContinuous(), "soudeuse coupée");
			})
			.thenSucceed();
	}
}
