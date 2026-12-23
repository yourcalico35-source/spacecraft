package com.spacecraft.content.blockentity.ship;

import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.logic.ActionList;
import com.spacecraft.logic.ActionListHolder;
import com.spacecraft.logic.SeatControl;
import com.spacecraft.registry.ModBlockEntities;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;
import org.jspecify.annotations.Nullable;

/**
 * Poste de pilotage (P9_DESIGN §6.9) : barre d'outils de 9 emplacements (NBT {@code toolbar}, codec {@link ActionList#CODEC}
 * figé au lot S), une page en v1, réglée dans l'onglet « Barre d'outils » du terminal ouvert assis. État transitoire
 * {@link SeatControl} : emplacement équipé ({@code equip} : arme, outil ou groupe) et blocs dont la gâchette est tenue
 * ({@code EquipService}), jamais sauvegardé.
 *
 * <p>Créée par l'hôte d'un vaisseau chargé d'avant P9 (le poste n'avait pas de block entity) ; sans tick ni énergie.
 *
 * <p>Type {@link ModBlockEntities#COCKPIT} pour le poste et le siège de pilotage ; la commande à distance
 * ({@link RemoteControlBlockEntity}, REMOTE_CONTROL_DESIGN D3) en hérite avec son propre type.
 */
public class CockpitBlockEntity extends SEBlockEntity implements ActionListHolder {
	public static final String TOOLBAR_KEY = "toolbar";

	private ActionList toolbar = ActionList.EMPTY;
	private final SeatControl<SEBlockEntity> seatControl = new SeatControl<>();
	/** Incrémenté à chaque changement de la barre ou de l'équipement (diffusion au joueur assis). */
	private int version;

	public CockpitBlockEntity(BlockPos pos, BlockState state) {
		this(ModBlockEntities.COCKPIT, pos, state);
	}

	/** Poste d'un autre type de block entity (la commande à distance, poste sans siège). */
	protected CockpitBlockEntity(BlockEntityType<?> type, BlockPos pos, BlockState state) {
		super(type, pos, state);
	}

	public ActionList toolbar() {
		return toolbar;
	}

	public void setToolbar(ActionList toolbar) {
		if (!this.toolbar.equals(toolbar)) {
			this.toolbar = toolbar;
			// L'emplacement équipé n'est plus un « equip » : équipement rangé (gâchettes relâchées au tick suivant).
			if (seatControl.equipped() >= 0 && toolbar.get(seatControl.equipped()).filter(slot -> slot.actionId().equals("equip")).isEmpty()) {
				seatControl.unequip();
			}
			version++;
			setChanged();
		}
	}

	public SeatControl<SEBlockEntity> seatControl() {
		return seatControl;
	}

	/** Version de la barre et de l'équipement (diffusion). */
	public int version() {
		return version;
	}

	/** L'équipement a changé (diffusion au joueur assis). */
	public void equipmentChanged() {
		version++;
	}

	@Override
	public int actionListCount() {
		return 1;
	}

	@Override
	public ActionList actionList(int index) {
		return toolbar;
	}

	@Override
	public void setActionList(int index, ActionList list) {
		setToolbar(list);
	}

	@Override
	public @Nullable String actionListLabel(int index) {
		return "gui.spacecraft.toolbar.title";
	}

	@Override
	public boolean allowsEquip() {
		return true;
	}

	@Override
	protected void loadAdditional(ValueInput input) {
		super.loadAdditional(input);
		toolbar = input.read(TOOLBAR_KEY, ActionList.CODEC).orElse(ActionList.EMPTY);
		version++;
	}

	@Override
	protected void saveAdditional(ValueOutput output) {
		super.saveAdditional(output);
		if (!toolbar.isEmpty()) {
			output.store(TOOLBAR_KEY, ActionList.CODEC, toolbar);
		}
	}
}
