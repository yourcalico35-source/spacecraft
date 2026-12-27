package com.spacecraft.logic;

import com.spacecraft.content.block.logic.TimerBlock;
import com.spacecraft.content.menu.LogicBlockMenu;
import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.grid.GridContext;
import com.spacecraft.logic.config.ConfigField;
import com.spacecraft.logic.config.ConfigSchema;
import com.spacecraft.logic.config.ConfigValue;
import com.spacecraft.logic.config.CopyableSettings;
import com.spacecraft.registry.ModBlockEntities;
import com.spacecraft.registry.ModMenus;
import java.util.List;
import net.fabricmc.fabric.api.entity.FakePlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;
import org.jspecify.annotations.Nullable;

/**
 * Minuterie (P9_DESIGN §6.2) : délai de 1 à 3 600 s au tick près ({@link LogicSettings#timerMinTicks} à
 * {@link LogicSettings#timerMaxTicks}), une liste de 9 actions exécutée au déclenchement. Actions : {@code start}
 * (différée ; sans effet si elle tourne déjà), {@code stop}, {@code trigger_now} (différée : la liste part au tick suivant ;
 * en multijoueur, au plus une fois par {@link LogicSettings#timerMinTicks} pour un automatisme, audit 6.C1).
 * Une liste qui contient {@code start} sur la minuterie elle-même fait une boucle d'exactement un délai de période
 * ({@link TimerState}). Ne décompte qu'alimentée (0,2 kW) ; à l'arrêt, le décompte est suspendu. Une liste qui lève une
 * exception arrête la minuterie, en erreur (audit 6.B5) : elle ne rejoue pas à chaque période un effet à moitié appliqué ;
 * seul un vrai joueur la relance ({@code start}).
 *
 * <p>NBT : {@code delay}, {@code remaining}, {@code running}, {@code actions}, {@code trigger_at} (déclenchement armé),
 * {@code failed}. État de bloc {@link TimerBlock#RUNNING}.
 */
public class TimerBlockEntity extends LogicBlockEntity {
	public static final String DELAY_KEY = "delay";
	public static final String REMAINING_KEY = "remaining";
	public static final String RUNNING_KEY = "running";
	public static final String TRIGGER_AT_KEY = "trigger_at";
	public static final String FAILED_KEY = "failed";
	private static final long NOT_ARMED = Long.MIN_VALUE;
	private static final String[] LIST_KEYS = {"actions"};

	/** Délai en secondes (pas d'un tick). */
	public static final int FIELD_DELAY = 16;
	/** Boutons de l'écran (valeur vraie : exécuter). */
	public static final int FIELD_START = 17;
	public static final int FIELD_STOP = 18;
	public static final int FIELD_TRIGGER = 19;
	/** Jamais les trois boutons ; la minuterie est arrêtée par le collage ({@link #settingsPasted}). */
	private static final CopyableSettings COPYABLE = new CopyableSettings(List.of(), List.of(FIELD_DELAY),
		List.of("gui.spacecraft.config.copy.actions"), "gui.spacecraft.config.paste_timer");

	private final TimerState timer = new TimerState(LogicSettings.timerMinTicks * 5);
	/** Déclenchements depuis le chargement (tests, débogage). */
	private int fired;
	/** Temps de jeu du dernier déclenchement par {@code trigger_now} ({@link Long#MIN_VALUE} : aucun depuis le chargement). */
	private long lastTrigger = Long.MIN_VALUE;
	/** Temps de jeu d'un {@code trigger_now} arrivé trop tôt et armé pour la fin du délai minimal ({@link #NOT_ARMED} : aucun). */
	private long triggerAt = NOT_ARMED;
	/** {@code trigger_now} arrivés trop tôt, armés pour plus tard (tests, débogage). */
	private int triggersDelayed;
	/** La liste a levé une exception : minuterie arrêtée, en erreur, jusqu'au prochain {@code start} (audit 6.B5). */
	private boolean failed;

	public TimerBlockEntity(BlockPos pos, BlockState state) {
		super(ModBlockEntities.TIMER, pos, state);
	}

	@Override
	protected String[] listKeys() {
		return LIST_KEYS;
	}

	@Override
	protected double powerMW() {
		return BlockDefinitions.TIMER.powerMW();
	}

	@Override
	protected MenuType<LogicBlockMenu> menuType() {
		return ModMenus.TIMER;
	}

	public int delayTicks() {
		return timer.delay();
	}

	public int remainingTicks() {
		return timer.remaining();
	}

	public boolean running() {
		return timer.running();
	}

	public int fired() {
		return fired;
	}

	public int triggersDelayed() {
		return triggersDelayed;
	}

	/** Déclenchement armé pour plus tard ({@code trigger_now} arrivé trop tôt) ? */
	public boolean triggerArmed() {
		return triggerAt != NOT_ARMED;
	}

	/** La liste a levé une exception (minuterie arrêtée, en erreur, jusqu'au prochain {@code start}) ? */
	public boolean failed() {
		return failed;
	}

	/** Délai borné aux réglages du serveur ; vrai s'il a changé. */
	public boolean setDelayTicks(int ticks) {
		if (timer.setDelay(Math.clamp(ticks, LogicSettings.timerMinTicks, LogicSettings.timerMaxTicks))) {
			setChanged();
			return true;
		}
		return false;
	}

	/** Démarre le décompte (action {@code start}, déjà différée) ; faux si elle tournait déjà. */
	public boolean start() {
		if (!timer.start()) {
			return false;
		}
		failed = false;
		setChanged();
		return true;
	}

	/**
	 * Action {@code start} de l'auteur {@code agent} : une minuterie en erreur (audit 6.B5) ne repart que si un vrai joueur la
	 * relance ; un automatisme (sa propre liste, une autre minuterie) ne la relance pas, pour ne pas rejouer l'effet à moitié
	 * appliqué à chaque période.
	 */
	public boolean start(Agent agent) {
		return (!failed || byRealPlayer(agent)) && start();
	}

	/** Arrête le décompte ; faux s'il était arrêté. */
	public boolean stop() {
		if (!timer.stop()) {
			return false;
		}
		setChanged();
		GridContext context = gridContext();
		if (context != null) {
			showState(context, TimerBlock.RUNNING, false);
		}
		return true;
	}

	/**
	 * Exécute la liste maintenant (action {@code trigger_now}, déjà différée au tick suivant) pour l'auteur {@code agent}. En
	 * multijoueur (audit 6.C1, 2026-12-05), un automatisme ne déclenche pas la même minuterie plus d'une fois par
	 * {@link LogicSettings#timerMinTicks} : plus tôt, le déclenchement n'est pas perdu, la minuterie est armée pour la fin du
	 * délai (un seul déclenchement armé à la fois). Une liste qui se redéclenche elle-même (ou deux minuteries qui se
	 * déclenchent l'une l'autre) tourne donc une fois par seconde au lieu d'une fois par tick. Un vrai joueur (pas un faux
	 * joueur) qui la déclenche lui-même n'attend pas. En solo, rien ne change. Une minuterie en erreur ({@link #failed}) n'est
	 * déclenchée que par un vrai joueur, comme pour {@link #start(Agent)} (contre-revue) : une autre minuterie ne la relance pas.
	 */
	public boolean triggerNow(Agent agent) {
		GridContext context = gridContext();
		if (context == null || !isPowered() || !(level instanceof ServerLevel serverLevel)
			|| failed && !byRealPlayer(agent)) {
			return false;
		}
		long now = serverLevel.getGameTime();
		if (GridAgent.ownerRequired(serverLevel.getServer()) && !byRealPlayer(agent) && lastTrigger != Long.MIN_VALUE && now >= lastTrigger) {
			long next = lastTrigger + Math.max(1, LogicSettings.timerMinTicks);
			if (now < next) {
				triggersDelayed++;
				if (triggerAt == NOT_ARMED) {
					triggerAt = next;
					setChanged();
				}
				return true;
			}
		}
		trigger(context, now);
		return true;
	}

	private static boolean byRealPlayer(Agent agent) {
		return agent instanceof Agent.PlayerAgent player && !(player.player() instanceof FakePlayer);
	}

	private void trigger(GridContext context, long now) {
		lastTrigger = now;
		fired++;
		fire(context, 0);
	}

	@Override
	protected void listFailed() {
		// Audit 6.B5 : une liste qui lève une exception ne rejoue pas à chaque période un effet à moitié appliqué.
		failed = true;
		triggerAt = NOT_ARMED;
		if (!stop()) {
			setChanged();
		}
	}

	@Override
	public void serverTick(GridContext context) {
		if (triggerAt != NOT_ARMED && level != null && level.getGameTime() >= triggerAt) {
			// Déclenchement armé arrivé à échéance : la liste part (rien si la minuterie n'est plus alimentée).
			triggerAt = NOT_ARMED;
			setChanged();
			if (isPowered()) {
				trigger(context, level.getGameTime());
			}
		}
		if (timer.running() && isPowered()) {
			boolean fires = timer.tick();
			setChanged();
			if (fires) {
				fired++;
				fire(context, 0);
			}
		}
		showState(context, TimerBlock.RUNNING, timer.running());
	}

	// --- Configuration ---------------------------------------------------------------------------------

	@Override
	public ConfigSchema schema() {
		return ConfigSchema.of(
			ConfigField.number(FIELD_DELAY, "gui.spacecraft.timer.delay", LogicSettings.timerMinTicks / 20.0, LogicSettings.timerMaxTicks / 20.0, 0.05),
			ConfigField.bool(FIELD_START, "gui.spacecraft.timer.start"),
			ConfigField.bool(FIELD_STOP, "gui.spacecraft.timer.stop"),
			ConfigField.bool(FIELD_TRIGGER, "gui.spacecraft.timer.trigger"));
	}

	@Override
	public boolean configure(ServerPlayer player, int fieldId, ConfigValue value) {
		GridContext context = gridContext();
		return switch (fieldId) {
			case FIELD_DELAY -> setDelayTicks((int) Math.round(((ConfigValue.Num) value).value() * 20.0));
			case FIELD_START, FIELD_STOP, FIELD_TRIGGER -> {
				if (context == null || !((ConfigValue.Bool) value).value()) {
					yield false;
				}
				// Même chemin que les autres auteurs : start et trigger_now sont différées (D8).
				String action = fieldId == FIELD_START ? "start" : fieldId == FIELD_STOP ? "stop" : "trigger_now";
				yield ActionService.perform(context, new Agent.PlayerAgent(player),
					new ActionSlot(new ActionTarget.BlockRef(blockId()), action)).accepted();
			}
			default -> false;
		};
	}

	@Override
	public @Nullable ConfigValue configValue(int fieldId) {
		return fieldId == FIELD_DELAY ? new ConfigValue.Num(timer.delay() / 20.0) : null;
	}

	@Override
	public CopyableSettings copyable() {
		return COPYABLE;
	}

	/**
	 * Réglée par un collage : arrêtée, déclenchement armé et actions en attente oubliés (une boucle se relance par une action différée).
	 * La liste collée ne part que si on le demande après.
	 */
	@Override
	public void settingsPasted() {
		if (level instanceof ServerLevel serverLevel) {
			ActionService.cancelDeferred(serverLevel, this);
		}
		triggerAt = NOT_ARMED;
		if (!stop()) {
			setChanged();
		}
	}

	@Override
	protected void writeScreenState(CompoundTag tag) {
		tag.putInt(DELAY_KEY, timer.delay());
		tag.putInt(REMAINING_KEY, timer.remaining());
		tag.putBoolean(RUNNING_KEY, timer.running());
		tag.putBoolean("powered", isPowered());
		tag.putBoolean(FAILED_KEY, failed);
	}

	// --- NBT -------------------------------------------------------------------------------------------

	@Override
	protected void loadAdditional(ValueInput input) {
		super.loadAdditional(input);
		timer.restore(Math.clamp(input.getIntOr(DELAY_KEY, timer.delay()), LogicSettings.timerMinTicks, LogicSettings.timerMaxTicks),
			input.getIntOr(REMAINING_KEY, 0), input.getBooleanOr(RUNNING_KEY, false));
		triggerAt = input.getLongOr(TRIGGER_AT_KEY, NOT_ARMED);
		failed = input.getBooleanOr(FAILED_KEY, false);
	}

	@Override
	protected void saveAdditional(ValueOutput output) {
		super.saveAdditional(output);
		output.putInt(DELAY_KEY, timer.delay());
		output.putInt(REMAINING_KEY, timer.remaining());
		output.putBoolean(RUNNING_KEY, timer.running());
		if (triggerAt != NOT_ARMED) {
			output.putLong(TRIGGER_AT_KEY, triggerAt);
		}
		if (failed) {
			output.putBoolean(FAILED_KEY, true);
		}
	}
}
