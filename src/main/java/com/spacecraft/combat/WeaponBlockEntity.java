package com.spacecraft.combat;

import com.spacecraft.grid.GridContext;
import com.spacecraft.logic.ActionGate;
import com.spacecraft.logic.Equippable;
import com.spacecraft.logic.config.ConfigField;
import com.spacecraft.logic.config.ConfigSchema;
import com.spacecraft.logic.config.ConfigValue;
import com.spacecraft.registry.ModBlockEntities;
import com.spacecraft.ship.ShipEntity;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Arme fixe (P9_DESIGN §8.2) : gatling ou lance-missiles selon le bloc ({@link WeaponKind}), dans le monde ou à bord, avec le
 * même code (règle R1). Elle tire droit devant sa bouche quand elle est « armée » :
 * <ul>
 *   <li><b>gâchette</b> ({@link Equippable}) : emplacement « équiper » de la barre d'outils d'un poste, clic gauche tenu par le
 *       pilote ; réaffirmée à chaque tick du vaisseau par {@code EquipService} tant qu'elle est tenue, elle retombe d'elle-même
 *       {@value #TRIGGER_TICKS} ticks après (gâchette idempotente) ;</li>
 *   <li><b>tir continu</b> (actions {@code shoot_toggle}, {@code shoot_on}, {@code shoot_off}, réglage de l'écran) ;</li>
 *   <li><b>un coup</b> (action {@code shoot_once}) : le prochain tir permis par la cadence.</li>
 * </ul>
 * Le tir lui-même est fait par {@link WeaponService} après la physique ; sauvegardé : tir continu ({@code continuous}),
 * munitions (classe mère). Armes désactivées sur ce serveur : les actions de tir sont refusées ({@link ActionGate}, fusion des
 * lots 4 et 6) et l'état est « désactivées » même au repos.
 */
public class WeaponBlockEntity extends AbstractWeaponBlockEntity implements Equippable, ActionGate {
	public static final String CONTINUOUS_KEY = "continuous";
	/** Réglage de l'écran générique : tir continu (comme l'action {@code shoot_toggle}). */
	public static final int FIELD_CONTINUOUS = ConfigSchema.FIRST_BLOCK_FIELD;
	private static final ConfigSchema SCHEMA = ConfigSchema.of(ConfigField.bool(FIELD_CONTINUOUS, "gui.spacecraft.weapon.continuous"));
	/** La gâchette doit être réaffirmée à chaque tick (barre d'outils) : elle retombe d'elle-même après ce délai. */
	static final long TRIGGER_TICKS = 2;
	/** Avance de la bouche au-delà de la face avant (blocs). */
	static final double MUZZLE_OFFSET = 0.6;

	private final WeaponKind kind;
	private boolean continuous;
	private long triggerTick = Long.MIN_VALUE;
	private boolean pendingOnce;

	public WeaponBlockEntity(BlockPos pos, BlockState state) {
		this(pos, state, state.getBlock() instanceof WeaponHolder block ? block.kind() : WeaponKind.GATLING);
	}

	private WeaponBlockEntity(BlockPos pos, BlockState state, WeaponKind kind) {
		super(ModBlockEntities.WEAPON, pos, state, kind);
		this.kind = kind;
	}

	@Override
	public WeaponKind kind() {
		return kind;
	}

	// --- Utilisation -------------------------------------------------------------------------------------------------

	public boolean isContinuous() {
		return continuous;
	}

	/** Tir continu (action {@code shoot_toggle}, écran) ; vrai s'il a changé. */
	public boolean setContinuous(boolean continuous) {
		if (this.continuous == continuous) {
			return false;
		}
		this.continuous = continuous;
		setChanged();
		if (continuous) {
			WeaponService.arm(this);
		}
		return true;
	}

	/**
	 * Gâchette du poste (D9 ; réaffirmée à chaque tick du vaisseau tant qu'elle est tenue : idempotente). Transitoire : elle
	 * retombe {@value #TRIGGER_TICKS} ticks après la dernière réaffirmation.
	 */
	@Override
	public void setTriggerHeld(boolean held) {
		triggerTick = held && level != null ? level.getGameTime() : Long.MIN_VALUE;
		if (held) {
			WeaponService.arm(this);
		}
	}

	public boolean triggerHeld() {
		return level != null && triggerTick != Long.MIN_VALUE && level.getGameTime() - triggerTick <= TRIGGER_TICKS
			&& level.getGameTime() >= triggerTick;
	}

	/** Un coup au prochain tir permis (action {@code shoot_once}) ; vrai si l'arme peut tirer. */
	public boolean shootOnce() {
		if (!isWorking()) {
			return false;
		}
		pendingOnce = true;
		WeaponService.arm(this);
		return true;
	}

	/** En marche et utilisée (tir continu, gâchette tenue ou coup demandé). */
	public boolean wantsToFire() {
		return isWorking() && (continuous || triggerHeld() || pendingOnce);
	}

	/** Tire en ce moment (gâchette, tir continu, coup en attente) : propriété {@code firing}. */
	public boolean isFiring() {
		return wantsToFire() && status == WeaponStatus.FIRING;
	}

	// --- Tick ---------------------------------------------------------------------------------------------------------

	@Override
	public void serverTick(GridContext context) {
		refill(context);
		if (!isWorking()) {
			status = WeaponStatus.OFF;
			pendingOnce = false;
			return;
		}
		if (continuous) {
			// Tir continu relu d'une sauvegarde, ou arme retirée de la liste : armée de nouveau.
			WeaponService.arm(this);
		}
		if (!wantsToFire()) {
			// L'emplacement se remplit depuis les cargos toutes les 10 ticks : « sans munitions » seulement quand tout est vide.
			// Armes désactivées sur ce serveur : l'état le dit dès le repos (terminal, propriété status des programmes).
			status = !weaponsActive() ? WeaponStatus.DISABLED : availableRounds() > 0 ? WeaponStatus.READY : WeaponStatus.NO_AMMO;
		}
	}

	// --- Actions refusées ------------------------------------------------------------------------------------------------

	/**
	 * Armes désactivées sur ce serveur : les actions qui feraient tirer ({@code shoot_on}, {@code shoot_once},
	 * {@code shoot_toggle} vers le tir) sont refusées sans effet, pour la logique comme pour un programme ({@code act} rend
	 * faux) ; cesser le tir reste permis.
	 */
	@Override
	public boolean refuses(String actionId) {
		boolean wouldFire = switch (actionId) {
			case "shoot_on", "shoot_once" -> true;
			case "shoot_toggle" -> !continuous;
			default -> false;
		};
		return wouldFire && !weaponsActive();
	}

	/**
	 * Tir du tick (appelé par {@link WeaponService} après la physique, armes armées seulement) : cadence, munition, puis
	 * projectile depuis la bouche, dans la direction de la bouche. Renvoie faux quand l'arme ne veut plus tirer (retirée de la
	 * liste des armes armées).
	 */
	boolean fireTick(ServerLevel level, GridContext context, boolean weaponsActive) {
		if (isRemoved() || !wantsToFire()) {
			if (isWorking() && status == WeaponStatus.FIRING) {
				status = WeaponStatus.READY;
			}
			return false;
		}
		ServerPlayer pilot = triggerHeld() && context.ship().orElse(null) instanceof ShipEntity ship
			&& ship.commander() instanceof ServerPlayer player ? player : null;
		if (!weaponsActive) {
			status = WeaponStatus.DISABLED;
			pendingOnce = false;
			if (pilot != null) {
				WeaponService.notifyDisabled(pilot);
			}
			return true;
		}
		long now = level.getGameTime();
		if (!cadence.ready(now)) {
			status = WeaponStatus.FIRING;
			return true;
		}
		if (!hasFireCapacity(level, () -> shooter(context, pilot))) {
			// Plafond de projectiles du niveau (ou, en multijoueur, part du propriétaire) atteint : pas de tir, rien de consommé.
			return true;
		}
		if (!consumeRound()) {
			status = WeaponStatus.NO_AMMO;
			pendingOnce = false;
			return continuous || triggerHeld();
		}
		cadence.fired(now);
		pendingOnce = false;
		status = WeaponStatus.FIRING;
		Vec3 dir = facing().getUnitVec3();
		Vec3 muzzle = center().add(dir.scale(MUZZLE_OFFSET));
		WeaponService.fire(level, context, this, muzzle, dir, shooter(context, pilot));
		return true;
	}

	// --- Configuration (écran générique) ----------------------------------------------------------------------------

	@Override
	public ConfigSchema schema() {
		return SCHEMA;
	}

	@Override
	public boolean configure(ServerPlayer player, int fieldId, ConfigValue value) {
		return fieldId == FIELD_CONTINUOUS && value instanceof ConfigValue.Bool bool && setContinuous(bool.value());
	}

	@Override
	public @Nullable ConfigValue configValue(int fieldId) {
		return fieldId == FIELD_CONTINUOUS ? new ConfigValue.Bool(continuous) : null;
	}

	// --- NBT ------------------------------------------------------------------------------------------------------------

	@Override
	protected void loadAdditional(ValueInput input) {
		super.loadAdditional(input);
		continuous = input.getBooleanOr(CONTINUOUS_KEY, false);
	}

	@Override
	protected void saveAdditional(ValueOutput output) {
		super.saveAdditional(output);
		if (continuous) {
			output.putBoolean(CONTINUOUS_KEY, true);
		}
	}
}
