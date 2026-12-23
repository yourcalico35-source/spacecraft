package com.spacecraft.content.blockentity;

import com.spacecraft.content.block.power.BatteryBlock;
import com.spacecraft.content.menu.BatteryMenu;
import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.power.PowerStorage;
import com.spacecraft.grid.power.SuppliedPower;
import com.spacecraft.logic.config.ConfigField;
import com.spacecraft.logic.config.ConfigSchema;
import com.spacecraft.logic.config.ConfigValue;
import com.spacecraft.logic.config.Configurable;
import com.spacecraft.logic.config.CopyableSettings;
import com.spacecraft.registry.ModBlockEntities;
import com.spacecraft.registry.ModDataComponents;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponentGetter;
import net.minecraft.core.component.DataComponentMap;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.util.StringRepresentable;
import net.minecraft.world.MenuProvider;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ContainerData;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;
import org.jspecify.annotations.Nullable;

/**
 * Batterie (de base ou avancée) : stockage du réseau électrique de sa grille. La charge (MWh) est sauvegardée ; le
 * niveau 0–3 est recopié dans la propriété {@code charge} du bloc, état visible de la jauge ({@link VisualStateSync} : au tick qui
 * suit une valeur fixée d'un coup — pose d'un objet chargé, {@link #setStored}, chargement — sinon toutes les
 * 10 ticks avec l'hystérésis de {@link BatteryBlock#chargeLevel(double, int)}). Capacité et puissances
 * viennent de la définition du bloc ({@link BatteryBlock#definition()}).
 *
 * <p>La charge passe aussi par le composant {@link ModDataComponents#STORED_ENERGY} : recopiée sur l'objet par la copie
 * avec données (sélection créative du bloc), rendue à la block entity quand on pose un objet qui la porte. Depuis P4, une
 * batterie cassée ne lâche rien (pas de table de butin : elle se démonte à la meuleuse).
 *
 * <p>Réglable par l'écran générique (P9, lot S, {@link Configurable}) : mode de charge comme dans SE — automatique (charge
 * et décharge), recharge seule (ne débite rien) ou décharge seule (n'absorbe rien) ; NBT {@code charge_mode}, absent en
 * automatique. À l'arrêt ({@code enabled} faux), ni charge ni décharge.
 */
public class BatteryBlockEntity extends SEBlockEntity implements PowerStorage, MenuProvider, Configurable {
	private static final int VISUAL_UPDATE_INTERVAL = 10;
	private static final String STORED_KEY = "stored";
	private static final String MODE_KEY = "charge_mode";
	/** Champ du mode de charge (index d'option : automatique, recharge, décharge). */
	public static final int FIELD_CHARGE_MODE = ConfigSchema.FIRST_BLOCK_FIELD;
	private static final ConfigSchema SCHEMA = ConfigSchema.of(ConfigField.choice(FIELD_CHARGE_MODE, "gui.spacecraft.config.battery.mode",
		List.of("gui.spacecraft.config.battery.mode.auto", "gui.spacecraft.config.battery.mode.recharge", "gui.spacecraft.config.battery.mode.discharge")));
	/** Mode de charge : commun à toutes les batteries d'une grille (recharge à quai, puis automatique). */
	private static final CopyableSettings COPYABLE = new CopyableSettings(List.of(FIELD_CHARGE_MODE), List.of());

	/** Mode de charge (SE) : l'ordre est celui des options du champ. */
	public enum ChargeMode implements StringRepresentable {
		AUTO("auto"),
		RECHARGE("recharge"),
		DISCHARGE("discharge");

		private final String name;

		ChargeMode(String name) {
			this.name = name;
		}

		@Override
		public String getSerializedName() {
			return name;
		}

		static ChargeMode byName(String name) {
			for (ChargeMode mode : values()) {
				if (mode.name.equals(name)) {
					return mode;
				}
			}
			return AUTO;
		}
	}

	private double stored;
	private ChargeMode mode = ChargeMode.AUTO;
	/** Flux de la dernière résolution, horodaté : affiché à 0 si la batterie n'est plus résolue. */
	private final SuppliedPower flow = new SuppliedPower();

	/** Données du menu (shorts, pas de 0,1 kWh ou 0,1 kW) : énergie, flux, capacité et puissances maximales. */
	private final ContainerData data = new ContainerData() {
		@Override
		public int get(int index) {
			return switch (index) {
				case BatteryMenu.DATA_STORED -> BatteryMenu.encode(stored);
				case BatteryMenu.DATA_FLOW -> BatteryMenu.encode(lastFlow());
				case BatteryMenu.DATA_CAPACITY -> BatteryMenu.encode(capacity());
				case BatteryMenu.DATA_MAX_INPUT -> BatteryMenu.encode(maxInput());
				case BatteryMenu.DATA_MAX_OUTPUT -> BatteryMenu.encode(maxOutput());
				default -> 0;
			};
		}

		@Override
		public void set(int index, int value) {
		}

		@Override
		public int getCount() {
			return BatteryMenu.DATA_COUNT;
		}
	};

	/** Recopie de l'état visible {@code charge}. */
	private final VisualStateSync visual = new VisualStateSync(VISUAL_UPDATE_INTERVAL);

	public BatteryBlockEntity(BlockPos pos, BlockState state) {
		super(ModBlockEntities.BATTERY, pos, state);
	}

	/** Définition du bloc porteur (batterie de base si l'état n'est pas une batterie, par prudence). */
	public BlockDefinitions.PowerStorageDefinition definition() {
		return getBlockState().getBlock() instanceof BatteryBlock battery ? battery.definition() : BlockDefinitions.BATTERY;
	}

	@Override
	public double stored() {
		return stored;
	}

	/** Fixe la charge (MWh), bornée à la capacité ; pour les tests et les outils d'administration. */
	public void setStored(double storedMWh) {
		stored = Mth.clamp(storedMWh, 0, capacity());
		visual.invalidate();
		setChanged();
	}

	@Override
	public double capacity() {
		return definition().capacityMWh();
	}

	/** Nulle sous le seuil critique (P4), à l'arrêt ou en décharge seule : la batterie ne charge plus, sa charge est conservée. */
	@Override
	public double maxInput() {
		return isWorking() && mode != ChargeMode.DISCHARGE ? definition().maxInputMW() : 0.0;
	}

	/** Nulle sous le seuil critique (P4), à l'arrêt ou en recharge seule : la batterie ne débite plus. */
	@Override
	public double maxOutput() {
		return isWorking() && mode != ChargeMode.RECHARGE ? definition().maxOutputMW() : 0.0;
	}

	public ChargeMode chargeMode() {
		return mode;
	}

	public void setChargeMode(ChargeMode mode) {
		if (this.mode != mode) {
			this.mode = mode;
			setChanged();
		}
	}

	// --- Configuration (P9, lot S) ----------------------------------------------------------------------

	@Override
	public ConfigSchema schema() {
		return SCHEMA;
	}

	@Override
	public boolean configure(ServerPlayer player, int fieldId, ConfigValue value) {
		if (fieldId != FIELD_CHARGE_MODE || !(value instanceof ConfigValue.Num num)) {
			return false;
		}
		ChargeMode wanted = ChargeMode.values()[(int) num.value()];
		if (wanted == mode) {
			return false;
		}
		setChargeMode(wanted);
		return true;
	}

	@Override
	public @Nullable ConfigValue configValue(int fieldId) {
		return fieldId == FIELD_CHARGE_MODE ? new ConfigValue.Num(mode.ordinal()) : null;
	}

	@Override
	public CopyableSettings copyable() {
		return COPYABLE;
	}

	/** Flux du tick (MW) : positif en charge, négatif en décharge ; 0 si aucun réseau ne l'a résolu récemment. */
	public double lastFlow() {
		return level != null ? flow.get(level.getGameTime()) : 0;
	}

	@Override
	public void onStorageResolved(double storedMWh, double flowMW) {
		boolean changed = storedMWh != stored;
		stored = storedMWh;
		if (level != null) {
			flow.set(flowMW, level.getGameTime());
		}
		if (changed) {
			// Niveau changé par la résolution du réseau, peut-être dans un chunk qui ne simule pas ses blocs (station à cheval) : sans
			// ticket (revue du lot 6B, BL-1).
			markChangedWithoutTicket();
		}
	}

	/**
	 * Recopie du niveau dans l'état visible de chaque case visuelle ({@link VisualStateSync#writeCells} : les huit cases de la batterie
	 * avancée) : au tick qui suit une valeur fixée d'un coup, niveau exact ; sinon au battement, avec hystérésis autour des seuils (la
	 * charge qui dérive sous le réseau ne fait pas clignoter la jauge), lue sur la case principale. Le battement rattrape une case
	 * sautée (chunk voisin pas encore chargé).
	 */
	@Override
	public void serverTick(GridContext context) {
		boolean requested = visual.takeRequest();
		if (!requested && !visual.periodic(context.level().getGameTime())) {
			return;
		}
		BlockState state = getBlockState();
		if (!state.hasProperty(BatteryBlock.CHARGE)) {
			return;
		}
		double ratio = stored / capacity();
		int level = requested ? BatteryBlock.chargeLevel(ratio) : BatteryBlock.chargeLevel(ratio, state.getValue(BatteryBlock.CHARGE));
		VisualStateSync.writeCells(context, gridPos(), state, BatteryBlock.CHARGE, level);
	}

	@Override
	public Component getDisplayName() {
		return Component.translatable(getBlockState().getBlock().getDescriptionId());
	}

	@Override
	public AbstractContainerMenu createMenu(int containerId, Inventory inventory, Player player) {
		return new BatteryMenu(containerId, inventory, data, this);
	}

	/** Pose d'un objet de batterie : reprend la charge qu'il portait (bornée à la capacité de ce bloc). */
	@Override
	protected void applyImplicitComponents(DataComponentGetter components) {
		super.applyImplicitComponents(components);
		Double energy = components.get(ModDataComponents.STORED_ENERGY);
		if (energy != null) {
			stored = Mth.clamp(energy, 0, capacity());
			visual.invalidate();
		}
	}

	/** Batterie copiée avec ses données (sélection créative) : la charge suit l'objet, sauf si elle est nulle. */
	@Override
	protected void collectImplicitComponents(DataComponentMap.Builder components) {
		super.collectImplicitComponents(components);
		if (stored > 0) {
			components.set(ModDataComponents.STORED_ENERGY, stored);
		}
	}

	/** La charge est portée par le composant : inutile de la dupliquer dans les données de block entity de l'objet. */
	@Override
	@SuppressWarnings("deprecation")
	public void removeComponentsFromTag(ValueOutput output) {
		super.removeComponentsFromTag(output);
		output.discard(STORED_KEY);
	}

	@Override
	protected void loadAdditional(ValueInput input) {
		super.loadAdditional(input);
		stored = Mth.clamp(input.getDoubleOr(STORED_KEY, 0.0), 0, capacity());
		visual.invalidate();
		mode = ChargeMode.byName(input.getStringOr(MODE_KEY, ChargeMode.AUTO.getSerializedName()));
	}

	@Override
	protected void saveAdditional(ValueOutput output) {
		super.saveAdditional(output);
		output.putDouble(STORED_KEY, stored);
		if (mode != ChargeMode.AUTO) {
			output.putString(MODE_KEY, mode.getSerializedName());
		}
	}
}
