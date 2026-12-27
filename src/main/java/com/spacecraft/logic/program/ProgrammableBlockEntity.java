package com.spacecraft.logic.program;

import com.mojang.serialization.Codec;
import com.spacecraft.SpaceCraft;
import com.spacecraft.content.block.logic.ProgrammableBlock;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.content.menu.LogicBlockMenu;
import com.spacecraft.content.menu.ProgramMenu;
import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.grid.GridContext;
import com.spacecraft.logic.ActionArg;
import com.spacecraft.logic.ActionService;
import com.spacecraft.logic.ActionSlot;
import com.spacecraft.logic.Agent;
import com.spacecraft.logic.GridOwners;
import com.spacecraft.logic.LogicBlockEntity;
import com.spacecraft.logic.RateLimits;
import com.spacecraft.logic.StatusDetail;
import com.spacecraft.logic.TargetRights;
import com.spacecraft.logic.config.ConfigField;
import com.spacecraft.logic.config.ConfigSchema;
import com.spacecraft.logic.config.ConfigValue;
import com.spacecraft.logic.config.CopiedExtra;
import com.spacecraft.logic.config.CopyableSettings;
import com.spacecraft.logic.config.SettingsCopyService;
import com.spacecraft.logic.screen.ScreenIndex;
import com.spacecraft.logic.screen.ScreenNotice;
import com.spacecraft.logic.screen.TextScreenBlockEntity;
import com.spacecraft.network.payload.ProgramSourcePayload;
import com.spacecraft.registry.ModBlockEntities;
import com.spacecraft.registry.ModMenus;
import com.spacecraft.script.CompiledScript;
import com.spacecraft.script.Interpreter;
import com.spacecraft.script.RunResult;
import com.spacecraft.script.ScreenWrite;
import com.spacecraft.script.ScriptAction;
import com.spacecraft.script.ScriptCompiler;
import com.spacecraft.script.ScriptError;
import com.spacecraft.script.ScriptValue;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;
import org.jspecify.annotations.Nullable;

/**
 * Bloc programmable (P9_DESIGN §10, lot 6) : un programme GS, recompilé à chaque enregistrement et au chargement (l'arbre
 * n'est jamais persisté), lancé par l'action {@code run} (différée : bouton, minuterie, capteur, barre, autre programme),
 * par l'éditeur, ou à une fréquence propre (aucune, chaque tick, toutes les 10 ou 100 ticks). Les lancements passent par
 * {@link ProgramScheduler} (budget global par tick) ; chacun exécute tout le programme ({@link Interpreter}) dans la
 * construction du bloc ({@link BlockScriptHost}), puis, s'il réussit, ses actions par {@code ActionService} au nom du
 * propriétaire de la grille ({@link Agent.BlockAgent} : droits et protections appliqués) et garde ses variables
 * persistantes. Une erreur (analyse, exécution, quota) arrête le programme sans aucun effet jusqu'à « Réinitialiser » ou un
 * nouvel enregistrement. Puissance 0,5 kW ; ne tourne qu'alimenté, en marche et fonctionnel.
 *
 * <p>NBT : {@code source}, {@code persist}, {@code frequency}, {@code error} (erreur d'exécution), {@code stopped},
 * {@code output}. État de bloc {@link ProgrammableBlock#RUNNING} (écran allumé : programme prêt).
 */
public class ProgrammableBlockEntity extends LogicBlockEntity implements StatusDetail {
	public static final String SOURCE_KEY = "source";
	public static final String PERSIST_KEY = "persist";
	public static final String FREQUENCY_KEY = "frequency";
	public static final String ERROR_KEY = "error";
	public static final String STOPPED_KEY = "stopped";
	public static final String OUTPUT_KEY = "output";
	/**
	 * Lancements en attente (arguments, dans l'ordre ; revue finale) : gardés par le NBT, ils survivent à une scission, une
	 * fusion ou un rechargement et repartent dès que le programme peut tourner.
	 */
	public static final String PENDING_RUNS_KEY = "pending_runs";
	/** Clés propres de l'état d'écran. */
	public static final String STATE_KEY = "state";
	public static final String STEPS_KEY = "steps";
	public static final String ACTIONS_KEY = "actions";
	public static final String RUNS_KEY = "runs";
	public static final String PENDING_KEY = "pending";
	public static final String VERSION_KEY = "source_version";
	public static final String MAX_CHARS_KEY = "max_chars";
	public static final String MAX_LINES_KEY = "max_lines";
	public static final String STATEMENTS_KEY = "statements";
	public static final String VARIABLES_KEY = "variables";

	/** Fréquence propre (choix), « Exécuter » (argument), « Arrêter », « Réinitialiser ». */
	public static final int FIELD_FREQUENCY = 16;
	public static final int FIELD_RUN = 17;
	public static final int FIELD_STOP = 18;
	public static final int FIELD_RESET = 19;
	private static final String[] LIST_KEYS = {};
	/** Fréquence et texte du programme ; jamais « Exécuter », « Arrêter », « Réinitialiser », les variables ni la sortie. */
	private static final CopyableSettings COPYABLE = new CopyableSettings(List.of(), List.of(FIELD_FREQUENCY),
		List.of("gui.spacecraft.config.copy.source"), "gui.spacecraft.config.paste_program");
	/** Manque d'énergie supporté avant le bandeau « Programme arrêté », et rappel du bandeau, en ticks. */
	private static final int OFF_GRACE_TICKS = 20;
	private static final int NOTICE_PERIOD = 100;

	/** Lancement automatique. */
	public enum Frequency {
		NONE(0), TICK_1(1), TICK_10(10), TICK_100(100);

		private final int period;

		Frequency(int period) {
			this.period = period;
		}

		public int period() {
			return period;
		}

		public String labelKey() {
			return "gui.spacecraft.program.frequency." + name().toLowerCase(java.util.Locale.ROOT);
		}

		static Frequency of(int index) {
			return index >= 0 && index < values().length ? values()[index] : NONE;
		}
	}

	/** État affiché (écran, terminal). */
	public enum State {
		/** Aucun programme (source vide ou sans instruction). */
		EMPTY,
		/** Prêt : lancé à la demande ou à sa fréquence. */
		READY,
		/** Erreur d'analyse : rien ne s'exécute avant un nouvel enregistrement. */
		COMPILE_ERROR,
		/** Erreur d'exécution ou quota : arrêté jusqu'à « Réinitialiser » ou un nouvel enregistrement. */
		ERROR,
		/** Arrêté par « Arrêter » : repart par « Exécuter » ou « Réinitialiser ». */
		STOPPED,
		/** Programmes désactivés sur ce serveur ({@link ProgramSettings#mode}). */
		DISABLED,
		/** Hors service : à l'arrêt, sous le seuil critique ou sans énergie. */
		OFF
	}

	private String source = "";
	private int sourceVersion;
	private @Nullable CompiledScript compiled;
	private @Nullable ScriptError compileError;
	private boolean compileDirty = true;
	private Map<String, ScriptValue> persisted = new LinkedHashMap<>();
	private Frequency frequency = Frequency.NONE;
	private @Nullable ScriptError runError;
	private boolean stopped;
	private List<String> output = List.of();
	private final ArrayDeque<String> pending = new ArrayDeque<>();
	/** Dans la file de {@link ProgramScheduler}. */
	boolean queued;
	private int runs;
	private int lastSteps;
	private int lastActions;
	/** Coût du dernier lancement compté à l'ordonnanceur : instructions plus travail de l'exécution des actions (audit 6.H1). */
	private int lastCost;
	/** Questions posées aux protections du monde au dernier lancement, réponses gardées exclues (audit 6.B1 ; tests). */
	private int lastClaimChecks;
	private boolean internalLogged;
	/** Bandeau posé sur les écrans de ce programme, et ticks sans énergie depuis le dernier bilan ({@link #updateScreens}). */
	private ScreenNotice screenNotice = ScreenNotice.NONE;
	private int offTicks;

	public ProgrammableBlockEntity(BlockPos pos, BlockState state) {
		super(ModBlockEntities.PROGRAMMABLE_BLOCK, pos, state);
	}

	@Override
	protected String[] listKeys() {
		return LIST_KEYS;
	}

	@Override
	protected double powerMW() {
		return BlockDefinitions.PROGRAMMABLE_BLOCK.powerMW();
	}

	@Override
	protected MenuType<LogicBlockMenu> menuType() {
		return ModMenus.PROGRAMMABLE_BLOCK;
	}

	@Override
	public @Nullable AbstractContainerMenu createMenu(int containerId, Inventory inventory, Player player) {
		return new ProgramMenu(menuType(), containerId, inventory, this);
	}

	// --- Lecture ---------------------------------------------------------------------------------------------------

	public String source() {
		return source;
	}

	/** Version de la source (change à chaque enregistrement et au chargement) : l'éditeur la recharge. */
	public int sourceVersion() {
		return sourceVersion;
	}

	public Frequency frequency() {
		return frequency;
	}

	public List<String> output() {
		return output;
	}

	public Map<String, ScriptValue> persisted() {
		return java.util.Collections.unmodifiableMap(persisted);
	}

	/** Erreur d'analyse ou d'exécution en cours, ou null. */
	public @Nullable ScriptError error() {
		compiled();
		return compileError != null ? compileError : runError;
	}

	public int runs() {
		return runs;
	}

	public int lastSteps() {
		return lastSteps;
	}

	/** Actions prises en compte par {@code ActionService} au dernier lancement réussi. */
	public int lastActions() {
		return lastActions;
	}

	/** Coût du dernier lancement compté au budget du serveur : instructions et travail de ses actions (audit 6.H1 ; tests). */
	public int lastCost() {
		return lastCost;
	}

	/** Questions posées aux protections du monde au dernier lancement, réponses gardées exclues (audit 6.B1 ; tests). */
	public int lastClaimChecks() {
		return lastClaimChecks;
	}

	public boolean stopped() {
		return stopped;
	}

	public boolean hasPending() {
		return !pending.isEmpty();
	}

	void dropPending() {
		pending.clear();
	}

	/** Programme compilé (recompilé s'il le faut), ou null (vide ou erreur d'analyse). */
	public @Nullable CompiledScript compiled() {
		if (compileDirty) {
			compileDirty = false;
			compiled = null;
			compileError = null;
			if (!source.isBlank()) {
				try {
					compiled = ScriptCompiler.compile(source, ProgramSettings.limits());
				} catch (ScriptError e) {
					compileError = e;
				}
			}
		}
		return compiled;
	}

	public State state() {
		CompiledScript script = compiled();
		if (compileError != null) {
			return State.COMPILE_ERROR;
		}
		if (script == null || script.statementCount() == 0) {
			return State.EMPTY;
		}
		if (runError != null) {
			return State.ERROR;
		}
		if (ProgramSettings.mode == ProgramSettings.Mode.OFF) {
			return State.DISABLED;
		}
		if (stopped) {
			return State.STOPPED;
		}
		return isPowered() ? State.READY : State.OFF;
	}

	/** Le programme peut-il être lancé maintenant ? */
	public boolean canRun() {
		return state() == State.READY;
	}

	// --- Commandes -------------------------------------------------------------------------------------------------

	/**
	 * Nouvelle source (enregistrement) : recompilée, erreur d'exécution, arrêt et lancements en attente effacés, sortie
	 * vidée ; les variables persistantes sont gardées (celles qui ne sont plus déclarées seront oubliées au prochain
	 * lancement réussi). Renvoie l'erreur d'analyse, ou null.
	 */
	public @Nullable ScriptError setSource(String raw) {
		String clean = raw.replace("\r\n", "\n").replace('\r', '\n');
		if (clean.length() > ProgramSourcePayload.MAX_CHARS) {
			clean = clean.substring(0, ProgramSourcePayload.MAX_CHARS);
		}
		source = clean;
		sourceVersion++;
		compileDirty = true;
		runError = null;
		stopped = false;
		pending.clear();
		output = List.of();
		setChanged();
		compiled();
		return compileError;
	}

	/** Demande un lancement avec cet argument ; faux si le programme ne peut pas tourner ou si trop de lancements attendent. */
	public boolean requestRun(String argument) {
		return request(argument, false);
	}

	private boolean request(String argument, boolean periodic) {
		if (level == null || level.isClientSide() || isRemoved() || !canRun()) {
			return false;
		}
		if (periodic && !pending.isEmpty()) {
			return true;
		}
		if (pending.size() >= Math.max(1, ProgramSettings.pendingRunsPerBlock)) {
			return false;
		}
		pending.addLast(argument.length() > Interpreter.MAX_ACTION_TEXT ? argument.substring(0, Interpreter.MAX_ACTION_TEXT) : argument);
		if (!ProgramScheduler.enqueue(this)) {
			pending.removeLast();
			return false;
		}
		return true;
	}

	/** « Exécuter » depuis l'éditeur : lève l'arrêt, puis demande un lancement. */
	public boolean runFromEditor(String argument) {
		if (stopped) {
			stopped = false;
			setChanged();
		}
		return requestRun(argument);
	}

	/** « Arrêter » : plus aucun lancement (ni demandé, ni périodique) jusqu'à « Exécuter » ou « Réinitialiser ». */
	public boolean stop() {
		boolean changed = !stopped || !pending.isEmpty();
		stopped = true;
		pending.clear();
		if (changed) {
			setChanged();
		}
		return changed;
	}

	/** « Réinitialiser » : erreur, arrêt, variables persistantes, sortie et attente effacés, écrans de ce programme vidés ; recompilation. */
	public boolean reset() {
		runError = null;
		stopped = false;
		persisted = new LinkedHashMap<>();
		output = List.of();
		pending.clear();
		compileDirty = true;
		if (assignedBlockId() != 0L && level instanceof ServerLevel serverLevel) {
			ScreenIndex.wipe(serverLevel, assignedBlockId());
		}
		setChanged();
		return true;
	}

	public boolean setFrequency(Frequency frequency) {
		if (this.frequency == frequency) {
			return false;
		}
		this.frequency = frequency;
		setChanged();
		return true;
	}

	// --- Exécution -------------------------------------------------------------------------------------------------

	/** Clé de file de l'ordonnanceur : propriétaire effectif du bloc ({@code GridOwners}), ou la clé des blocs sans propriétaire. */
	UUID schedulerOwner() {
		GridContext context = gridContext();
		UUID owner = context == null ? placer() : GridOwners.ownerOf(context, this);
		return owner == null ? ProgramScheduler.NO_OWNER : owner;
	}

	/**
	 * Premier lancement en attente (appelé par {@link ProgramScheduler}) ; renvoie le coût compté au budget du serveur : les
	 * instructions consommées plus le travail de l'exécution de ses actions (visites d'{@code ActionService}, audit 6.H1), au
	 * moins {@link ProgramSettings#minRunCost} plus une par grille de la construction (revue finale, I2).
	 *
	 * <p>Barrière d'exception (audit 6.B5) : une exception, où qu'elle naisse (construction, interpréteur, exécution des actions),
	 * met le programme en erreur ({@link State#ERROR}, gardée par le NBT : il ne repart pas au redémarrage) et n'est journalisée
	 * qu'une fois par bloc ; elle ne sort jamais du tick.
	 */
	int runPending() {
		String argument = pending.pollFirst();
		if (argument == null) {
			return 0;
		}
		GridContext context = gridContext();
		CompiledScript script = compiled();
		if (context == null || script == null || !canRun()) {
			pending.clear();
			return 0;
		}
		long workBefore = ActionService.visited;
		int steps = 0;
		int members = 1;
		BlockScriptHost host = null;
		try {
			host = new BlockScriptHost(context, this);
			members = host.memberCount();
			RunResult result = Interpreter.run(script, host, ProgramSettings.limits(), argument, persisted);
			steps = result.steps();
			runs++;
			lastSteps = result.steps();
			output = result.output();
			if (result.ok()) {
				persisted = new LinkedHashMap<>(result.persisted());
				lastActions = commit(context, host, result.actions());
				publish(host, result.screens());
			} else {
				runError = result.error();
				lastActions = 0;
				pending.clear();
				if (result.cause() != null) {
					logInternal(result.cause());
				}
			}
		} catch (RuntimeException e) {
			fail(e);
		}
		TargetRights rights = host == null ? null : host.rights();
		lastClaimChecks = rights == null ? 0 : rights.claimChecks();
		setChanged();
		long work = Math.max(0L, ActionService.visited - workBefore);
		lastCost = (int) Math.min(Integer.MAX_VALUE, Math.max(steps + work, Math.max(0, ProgramSettings.minRunCost) + members));
		return lastCost;
	}

	/** Exception hors de l'interpréteur (audit 6.B5) : programme en erreur interne, attente vidée, une ligne au journal par bloc. */
	private void fail(RuntimeException e) {
		runError = new ScriptError(ScriptError.Kind.INTERNAL, 0, 0, ScriptError.INTERNAL_ERROR, e.getClass().getSimpleName());
		lastActions = 0;
		pending.clear();
		ActionService.failures++;
		logInternal(e);
	}

	private void logInternal(Throwable cause) {
		if (!internalLogged) {
			internalLogged = true;
			SpaceCraft.LOGGER.warn("Erreur interne d'un programme en {} (signalée une fois par bloc ; programme arrêté jusqu'à « Réinitialiser »)",
				gridPos().toShortString(), cause);
		}
	}

	/**
	 * Exécute les actions d'un lancement réussi, dans l'ordre, au nom du propriétaire (droits du lancement) ; renvoie celles
	 * prises en compte.
	 */
	private int commit(GridContext context, BlockScriptHost host, List<ScriptAction> actions) {
		if (actions.isEmpty()) {
			return 0;
		}
		List<ActionSlot> slots = new ArrayList<>(actions.size());
		for (ScriptAction action : actions) {
			ActionArg arg = BlockScriptHost.toArg(action.arg());
			if (arg != null && ActionSlot.isValidId(action.action())) {
				slots.add(new ActionSlot(BlockScriptHost.toTarget(action.target()), action.action(), arg));
			}
		}
		TargetRights rights = host.rights();
		List<ActionService.Result> results = rights != null ? ActionService.performEach(context, rights, slots)
			: ActionService.performEach(context, new Agent.BlockAgent(this), slots);
		int accepted = 0;
		for (ActionService.Result result : results) {
			if (result.accepted()) {
				accepted++;
			}
		}
		return accepted;
	}

	/** Pages d'un lancement réussi, après ses actions : chacune remplace celle de son écran, dont les droits sont revus ici. */
	private void publish(BlockScriptHost host, List<ScreenWrite> pages) {
		for (ScreenWrite write : pages) {
			TextScreenBlockEntity screen = host.screen(write.screen());
			if (screen != null) {
				screen.show(write.page(), blockId(), customName());
			}
		}
	}

	/**
	 * Bandeau des écrans de ce programme (SCREENS_DESIGN §1), revu quand il change et toutes les {@value #NOTICE_PERIOD} ticks : un écran
	 * dont le chunk n'était pas chargé au moment du changement est ainsi rattrapé. Un manque d'énergie doit durer
	 * {@value #OFF_GRACE_TICKS} ticks : après un chargement, un assemblage ou une scission, le premier bilan du réseau se fait attendre.
	 */
	private void updateScreens(State state) {
		offTicks = state == State.OFF ? Math.min(OFF_GRACE_TICKS, offTicks + 1) : 0;
		long id = assignedBlockId();
		if (id == 0L || !(level instanceof ServerLevel serverLevel) || state == State.OFF && offTicks < OFF_GRACE_TICKS) {
			return;
		}
		ScreenNotice notice = switch (state) {
			case READY -> ScreenNotice.NONE;
			case COMPILE_ERROR, ERROR -> ScreenNotice.ERROR;
			case EMPTY, STOPPED, DISABLED, OFF -> ScreenNotice.STOPPED;
		};
		if (notice != screenNotice || Math.floorMod(level.getGameTime() - id, NOTICE_PERIOD) == 0) {
			screenNotice = notice;
			ScreenIndex.mark(serverLevel, id, notice);
		}
	}

	/** Bloc détruit : plus personne ne tient ses écrans à jour. */
	@Override
	public void onBlockRemoved() {
		super.onBlockRemoved();
		if (assignedBlockId() != 0L && level instanceof ServerLevel serverLevel) {
			ScreenIndex.mark(serverLevel, assignedBlockId(), ScreenNotice.STOPPED);
		}
	}

	@Override
	public void serverTick(GridContext context) {
		State state = state();
		boolean ready = state == State.READY;
		updateScreens(state);
		showState(context, ProgrammableBlock.RUNNING, ready);
		if (ready && !queued && !pending.isEmpty()) {
			// Lancements gardés par le NBT (scission, fusion, chargement : revue finale) : remis dans la file dès que le programme
			// peut tourner (un nouvel essai à chaque tick si la file est pleine).
			ProgramScheduler.enqueue(this);
		}
		int period = frequency.period();
		// Lancements périodiques étalés par identifiant (phase propre à chaque bloc).
		if (ready && period > 0 && level != null && Math.floorMod(level.getGameTime(), period) == Math.floorMod(blockId(), period)) {
			request("", true);
		}
	}

	// --- Terminal --------------------------------------------------------------------------------------------------

	@Override
	public Status statusDetail() {
		return switch (state()) {
			case EMPTY -> new Status("gui.spacecraft.program.status.empty", "", false);
			case READY -> new Status(runs > 0 ? "gui.spacecraft.program.status.ran" : "gui.spacecraft.program.status.ready", "", false);
			case COMPILE_ERROR -> new Status("gui.spacecraft.program.status.compile_error", "", true);
			case ERROR -> new Status("gui.spacecraft.program.status.error", "", true);
			case STOPPED -> new Status("gui.spacecraft.program.status.stopped", "", false);
			case DISABLED -> new Status("gui.spacecraft.program.status.disabled", "", true);
			case OFF -> Status.NONE;
		};
	}

	// --- Configuration ---------------------------------------------------------------------------------------------

	@Override
	public ConfigSchema schema() {
		List<String> options = new ArrayList<>();
		for (Frequency value : Frequency.values()) {
			options.add(value.labelKey());
		}
		return ConfigSchema.of(
			ConfigField.choice(FIELD_FREQUENCY, "gui.spacecraft.program.frequency", options),
			ConfigField.text(FIELD_RUN, "gui.spacecraft.program.run", ActionArg.MAX_TEXT),
			ConfigField.bool(FIELD_STOP, "gui.spacecraft.program.stop"),
			ConfigField.bool(FIELD_RESET, "gui.spacecraft.program.reset"));
	}

	@Override
	public boolean configure(ServerPlayer player, int fieldId, ConfigValue value) {
		return switch (fieldId) {
			case FIELD_FREQUENCY -> setFrequency(Frequency.of((int) Math.round(((ConfigValue.Num) value).value())));
			case FIELD_RUN -> runFromEditor(((ConfigValue.Text) value).value());
			case FIELD_STOP -> ((ConfigValue.Bool) value).value() && stop();
			case FIELD_RESET -> ((ConfigValue.Bool) value).value() && reset();
			default -> false;
		};
	}

	@Override
	public @Nullable ConfigValue configValue(int fieldId) {
		return fieldId == FIELD_FREQUENCY ? new ConfigValue.Num(frequency.ordinal()) : null;
	}

	@Override
	public CopyableSettings copyable() {
		return COPYABLE;
	}

	/** Le programme enregistré : celui que l'éditeur montre à qui peut configurer le bloc, le droit qu'exige déjà « Copier ». */
	@Override
	public CopiedExtra copyExtra() {
		return new CopiedSource(source);
	}

	/** Texte copié ; vide, il n'efface pas le programme d'un autre bloc. */
	private record CopiedSource(String text) implements CopiedExtra {
		@Override
		public SettingsCopyService.@Nullable Outcome refusal(SEBlockEntity target) {
			return text.isBlank() && !((ProgrammableBlockEntity) target).source.isBlank() ? SettingsCopyService.Outcome.EMPTY_PROGRAM : null;
		}

		@Override
		public Effect pasteOn(ServerPlayer player, SEBlockEntity target) {
			return ((ProgrammableBlockEntity) target).pasteSource(player, text);
		}
	}

	/** « Coller » du programme : mêmes débit et tailles qu'un enregistrement de l'éditeur ({@link ProgramService#onSave}). */
	private CopiedExtra.Effect pasteSource(ServerPlayer player, String copied) {
		if (copied.equals(source)) {
			return new CopiedExtra.Effect(false, false);
		}
		if (ProgramService.tooLong(copied)
			|| !RateLimits.tryConsume(player, RateLimits.Channel.PROGRAM_SAVE, Math.max(1, ProgramSettings.savesPerSecond))) {
			return new CopiedExtra.Effect(false, true);
		}
		setSource(copied);
		return new CopiedExtra.Effect(true, false);
	}

	/** Réglé par un collage : arrêté, il attend « Exécuter » ; à une fréquence propre, il partirait seul. */
	@Override
	public void settingsPasted() {
		stop();
	}

	@Override
	protected void writeScreenState(CompoundTag tag) {
		tag.putBoolean("powered", isPowered());
		State state = state();
		tag.putString(STATE_KEY, state.name());
		ScriptError error = error();
		if (error != null) {
			tag.store(ERROR_KEY, ProgramCodecs.ERROR, error);
		}
		tag.store(OUTPUT_KEY, ProgramCodecs.OUTPUT, output);
		tag.putInt(STEPS_KEY, lastSteps);
		tag.putInt(ACTIONS_KEY, lastActions);
		tag.putInt(RUNS_KEY, runs);
		tag.putInt(PENDING_KEY, pending.size());
		tag.putInt(VERSION_KEY, sourceVersion);
		tag.putInt(MAX_CHARS_KEY, Math.min(ProgramSourcePayload.MAX_CHARS, ProgramSettings.sourceMaxChars));
		tag.putInt(MAX_LINES_KEY, ProgramSettings.sourceMaxLines);
		tag.putInt(STATEMENTS_KEY, compiled == null ? 0 : compiled.statementCount());
		List<String> variables = new ArrayList<>();
		persisted.forEach((name, value) -> {
			if (variables.size() < 32) {
				String shown = ScriptValue.display(value);
				variables.add(name + " = " + (value instanceof ScriptValue.Str ? "\"" + ProgramCodecs.clip(shown, 48) + "\"" : ProgramCodecs.clip(shown, 48)));
			}
		});
		tag.store(VARIABLES_KEY, Codec.STRING.listOf(), variables);
	}

	// --- NBT -------------------------------------------------------------------------------------------------------

	@Override
	protected void loadAdditional(ValueInput input) {
		super.loadAdditional(input);
		String saved = input.getStringOr(SOURCE_KEY, "");
		source = saved.length() > ProgramSourcePayload.MAX_CHARS ? saved.substring(0, ProgramSourcePayload.MAX_CHARS) : saved;
		sourceVersion++;
		compileDirty = true;
		persisted = new LinkedHashMap<>(input.read(PERSIST_KEY, ProgramCodecs.PERSISTED).orElse(Map.of()));
		frequency = Frequency.of(input.getIntOr(FREQUENCY_KEY, 0));
		runError = input.read(ERROR_KEY, ProgramCodecs.ERROR).orElse(null);
		stopped = input.getBooleanOr(STOPPED_KEY, false);
		output = input.read(OUTPUT_KEY, ProgramCodecs.OUTPUT).orElse(List.of());
		pending.clear();
		for (String argument : input.read(PENDING_RUNS_KEY, Codec.STRING.listOf()).orElse(List.of())) {
			if (pending.size() >= Math.max(1, ProgramSettings.pendingRunsPerBlock)) {
				break;
			}
			pending.addLast(argument.length() > Interpreter.MAX_ACTION_TEXT ? argument.substring(0, Interpreter.MAX_ACTION_TEXT) : argument);
		}
	}

	@Override
	protected void saveAdditional(ValueOutput output) {
		super.saveAdditional(output);
		if (!source.isEmpty()) {
			output.putString(SOURCE_KEY, source);
		}
		if (!persisted.isEmpty()) {
			output.store(PERSIST_KEY, ProgramCodecs.PERSISTED, persisted);
		}
		if (frequency != Frequency.NONE) {
			output.putInt(FREQUENCY_KEY, frequency.ordinal());
		}
		if (runError != null) {
			output.store(ERROR_KEY, ProgramCodecs.ERROR, runError);
		}
		if (stopped) {
			output.putBoolean(STOPPED_KEY, true);
		}
		if (!this.output.isEmpty()) {
			output.store(OUTPUT_KEY, ProgramCodecs.OUTPUT, this.output);
		}
		if (!pending.isEmpty()) {
			output.store(PENDING_RUNS_KEY, Codec.STRING.listOf(), List.copyOf(pending));
		}
	}
}
