package com.spacecraft.content.blockentity.ship;

import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.logic.ActionList;
import com.spacecraft.logic.ActionListHolder;
import com.spacecraft.logic.ActionSlot;
import com.spacecraft.logic.EquipService;
import com.spacecraft.logic.SeatControl;
import com.spacecraft.registry.ModBlockEntities;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;

/**
 * Poste de pilotage (P9_DESIGN §6.9) : {@value #BARS} barres d'outils de 9 emplacements (codec {@link ActionList#CODEC} figé au
 * lot S), réglées dans l'onglet « Barre d'outils » du terminal ouvert assis. NBT : {@code toolbar} pour la barre 1, la seule
 * d'avant la 0.4.0, puis {@code toolbar2} à {@code toolbar6} ; une barre vide n'est pas écrite. La barre affichée n'est pas un état
 * du poste : chaque joueur choisit la sienne ({@code ClientToolbar}). État transitoire {@link SeatControl} : emplacement équipé
 * ({@code equip} : arme, outil ou groupe ; {@link #slotId}) et blocs dont la gâchette est tenue ({@code EquipService}), jamais
 * sauvegardé.
 *
 * <p>Créée par l'hôte d'un vaisseau chargé d'avant P9 (le poste n'avait pas de block entity) ; sans tick ni énergie.
 *
 * <p>Type {@link ModBlockEntities#COCKPIT} pour le poste et le siège de pilotage ; la commande à distance
 * ({@link RemoteControlBlockEntity}, REMOTE_CONTROL_DESIGN D3) en hérite avec son propre type.
 */
public class CockpitBlockEntity extends SEBlockEntity implements ActionListHolder {
	/** Clé NBT de la barre 1 ; les suivantes portent leur numéro ({@link #toolbarKey}). */
	public static final String TOOLBAR_KEY = "toolbar";
	/** Barres d'outils d'un poste. */
	public static final int BARS = 6;

	private List<ActionList> toolbars = Collections.nCopies(BARS, ActionList.EMPTY);
	private final SeatControl<SEBlockEntity> seatControl = new SeatControl<>();
	/** Incrémenté à chaque changement d'une barre ou de l'équipement (diffusion au joueur assis). */
	private int version;

	public CockpitBlockEntity(BlockPos pos, BlockState state) {
		this(ModBlockEntities.COCKPIT, pos, state);
	}

	/** Poste d'un autre type de block entity (la commande à distance, poste sans siège). */
	protected CockpitBlockEntity(BlockEntityType<?> type, BlockPos pos, BlockState state) {
		super(type, pos, state);
	}

	/** Emplacement {@code slot} (0 à 8) de la barre {@code bar} (0 à 5) en un seul nombre : celui de l'équipement du poste. */
	public static int slotId(int bar, int slot) {
		return bar * ActionList.SIZE + slot;
	}

	private static String toolbarKey(int bar) {
		return bar == 0 ? TOOLBAR_KEY : TOOLBAR_KEY + (bar + 1);
	}

	/** Les {@value #BARS} barres du poste (liste immuable). */
	public List<ActionList> toolbars() {
		return toolbars;
	}

	/** Barre 1. */
	public ActionList toolbar() {
		return toolbars.getFirst();
	}

	/** Remplace la barre 1. */
	public void setToolbar(ActionList toolbar) {
		setActionList(0, toolbar);
	}

	/** Action de l'emplacement équipé, toutes barres confondues ; vide si rien n'est équipé. */
	public Optional<ActionSlot> equippedAction() {
		int equipped = seatControl.equipped();
		return equipped < 0 ? Optional.empty() : toolbars.get(equipped / ActionList.SIZE).get(equipped % ActionList.SIZE);
	}

	public SeatControl<SEBlockEntity> seatControl() {
		return seatControl;
	}

	/** Version des barres et de l'équipement (diffusion). */
	public int version() {
		return version;
	}

	/** L'équipement a changé (diffusion au joueur assis). */
	public void equipmentChanged() {
		version++;
	}

	@Override
	public int actionListCount() {
		return BARS;
	}

	@Override
	public ActionList actionList(int index) {
		return toolbars.get(index);
	}

	@Override
	public void setActionList(int index, ActionList list) {
		if (!toolbars.get(index).equals(list)) {
			List<ActionList> changed = new ArrayList<>(toolbars);
			changed.set(index, list);
			toolbars = List.copyOf(changed);
			// L'emplacement équipé n'est plus un « equip » : équipement rangé (gâchettes relâchées au tick suivant). Régler une autre
			// barre ne le range pas.
			if (equippedAction().filter(slot -> slot.actionId().equals(EquipService.EQUIP)).isEmpty()) {
				seatControl.unequip();
			}
			version++;
			setChanged();
		}
	}

	@Override
	public boolean allowsEquip() {
		return true;
	}

	@Override
	protected void loadAdditional(ValueInput input) {
		super.loadAdditional(input);
		List<ActionList> read = new ArrayList<>(BARS);
		for (int bar = 0; bar < BARS; bar++) {
			read.add(input.read(toolbarKey(bar), ActionList.CODEC).orElse(ActionList.EMPTY));
		}
		toolbars = List.copyOf(read);
		version++;
	}

	@Override
	protected void saveAdditional(ValueOutput output) {
		super.saveAdditional(output);
		for (int bar = 0; bar < BARS; bar++) {
			if (!toolbars.get(bar).isEmpty()) {
				output.store(toolbarKey(bar), ActionList.CODEC, toolbars.get(bar));
			}
		}
	}
}
