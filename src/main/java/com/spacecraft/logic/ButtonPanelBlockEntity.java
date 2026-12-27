package com.spacecraft.logic;

import com.mojang.serialization.Codec;
import com.spacecraft.content.block.FacingRollBlock;
import com.spacecraft.content.block.logic.ButtonPanelBlock;
import com.spacecraft.content.menu.LogicBlockMenu;
import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.gps.GpsNames;
import com.spacecraft.grid.GridContext;
import com.spacecraft.logic.config.ConfigField;
import com.spacecraft.logic.config.ConfigSchema;
import com.spacecraft.logic.config.ConfigValue;
import com.spacecraft.logic.config.CopyableSettings;
import com.spacecraft.registry.ModBlockEntities;
import com.spacecraft.registry.ModMenus;
import com.spacecraft.registry.SESound;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.stream.IntStream;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;
import org.jspecify.annotations.Nullable;

/**
 * Panneau de boutons (P9_DESIGN §6.5) : quatre boutons sur la face avant, là où le modèle les dessine
 * ({@link ButtonPanelLayout}), chacun avec un libellé (au plus {@value #LABEL_MAX} points de code) et sa propre liste de
 * 9 actions, exécutée en entier pour le joueur qui appuie sur ce bouton ({@link Agent.PlayerAgent}) et seulement elle (retour
 * de jeu du 2026-10-22). « Utilisable par tous » (faux par défaut) : sinon seuls ceux qui peuvent configurer le bloc
 * appuient. Le bouton appuyé s'allume seul ({@link ButtonPanelBlock#PRESSED} et {@link ButtonPanelBlock#BUTTON}) pendant
 * {@value #PRESSED_TICKS} ticks, avec un clic ; un appui refusé (droits, énergie) fait un clic sourd. Puissance 0,1 kW.
 *
 * <p>NBT : {@code labels}, {@code anyone}, {@code button_0} à {@code button_3}.
 */
public class ButtonPanelBlockEntity extends LogicBlockEntity {
	public static final int BUTTONS = ButtonPanelLayout.BUTTONS;
	public static final int LABEL_MAX = 16;
	public static final int PRESSED_TICKS = 10;
	private static final String[] LIST_KEYS = {"button_0", "button_1", "button_2", "button_3"};
	public static final String LABELS_KEY = "labels";
	public static final String ANYONE_KEY = "anyone";

	/** Libellés 16 à 19, puis « utilisable par tous ». */
	public static final int FIELD_LABEL = 16;
	public static final int FIELD_ANYONE = 20;
	/** Tous ses champs : libellés et « utilisable par tous ». */
	private static final CopyableSettings COPYABLE = CopyableSettings.own(IntStream.rangeClosed(FIELD_LABEL, FIELD_ANYONE).boxed().toList(),
		"gui.spacecraft.config.copy.actions");

	/** Résultat d'un appui (tests). */
	public enum Press {
		DONE, NOT_A_BUTTON, DENIED, UNPOWERED,
		/** Débit du joueur dépassé ({@link LogicSettings#buttonPressesPerSecond}, multijoueur) : rien. */
		RATE_LIMITED
	}

	private final String[] labels = new String[BUTTONS];
	private boolean anyone;
	private int pressedTicks;
	private int lastButton = -1;
	/** Appuis acceptés depuis le chargement (tests). */
	private int presses;

	public ButtonPanelBlockEntity(BlockPos pos, BlockState state) {
		super(ModBlockEntities.BUTTON_PANEL, pos, state);
		Arrays.fill(labels, "");
	}

	@Override
	protected String[] listKeys() {
		return LIST_KEYS;
	}

	@Override
	protected double powerMW() {
		return BlockDefinitions.BUTTON_PANEL.powerMW();
	}

	@Override
	protected MenuType<LogicBlockMenu> menuType() {
		return ModMenus.BUTTON_PANEL;
	}

	@Override
	public @Nullable String actionListLabel(int index) {
		return "gui.spacecraft.button.list." + index;
	}

	public String label(int button) {
		return labels[button];
	}

	/** Les {@value #BUTTONS} libellés, dans l'ordre des boutons (vides : sans libellé). */
	public List<String> labels() {
		return List.of(labels);
	}

	public boolean anyone() {
		return anyone;
	}

	public int lastButton() {
		return lastButton;
	}

	public int presses() {
		return presses;
	}

	public boolean setLabel(int button, String raw) {
		String clean = GpsNames.sanitize(raw, LABEL_MAX);
		if (clean.equals(labels[button])) {
			return false;
		}
		labels[button] = clean;
		setChanged();
		return true;
	}

	public boolean setAnyone(boolean anyone) {
		if (this.anyone == anyone) {
			return false;
		}
		this.anyone = anyone;
		setChanged();
		return true;
	}

	/**
	 * Appui du joueur sur le point {@code (x, y, z)} relatif au coin du bloc (repère de la grille) : bouton dessiné sous ce
	 * point ({@link ButtonPanelLayout#buttonAt} ; ailleurs, rien), droit d'utiliser, énergie, puis liste de ce seul bouton
	 * exécutée pour le joueur.
	 */
	public Press press(ServerPlayer player, GridContext context, double x, double y, double z) {
		return press(player, context, ButtonPanelLayout.buttonAt(FacingRollBlock.orientation(getBlockState()), x, y, z));
	}

	/**
	 * Appui sur le bouton {@code button} (0 à 3 ; autre valeur : {@link Press#NOT_A_BUTTON}, rien). Le joueur qui peut
	 * commander le panneau agit en son nom ; sinon (panneau « utilisable par tous »), la liste s'exécute avec les droits du
	 * propriétaire du panneau ({@link Agent.BlockAgent}), jamais plus : rien sur le bien d'un tiers de la même construction
	 * (revue finale, B1). En multijoueur, au plus {@link LogicSettings#buttonPressesPerSecond} appuis par joueur et par seconde,
	 * tous panneaux confondus, comme la barre d'outils (contre-revue de l'audit : une macro qui appuie sur plusieurs boutons à
	 * chaque tick n'occupe pas la file différée du niveau).
	 */
	public Press press(ServerPlayer player, GridContext context, int button) {
		if (button < 0 || button >= BUTTONS) {
			return Press.NOT_A_BUTTON;
		}
		if (GridAgent.ownerRequired(player.level().getServer())
			&& !RateLimits.tryConsume(player, RateLimits.Channel.BUTTON_PRESS, Math.max(1, LogicSettings.buttonPressesPerSecond))) {
			return Press.RATE_LIMITED;
		}
		Agent agent = LogicPermissions.agentFor(player, context, this);
		boolean own = agent instanceof Agent.PlayerAgent;
		if (!own && !anyone || !LogicPermissions.mayUse(player, context, gridPos(), anyone)) {
			player.sendOverlayMessage(Component.translatable("message.spacecraft.button.denied"));
			SESound.BUTTON_DENY.play(context, gridPos());
			return Press.DENIED;
		}
		if (!isPowered()) {
			player.sendOverlayMessage(Component.translatable("message.spacecraft.logic.unpowered"));
			SESound.BUTTON_DENY.play(context, gridPos());
			return Press.UNPOWERED;
		}
		presses++;
		lastButton = button;
		pressedTicks = PRESSED_TICKS;
		showPressed(context, button);
		SESound.BUTTON_ACCEPT.play(context, gridPos());
		int accepted;
		try {
			accepted = ActionService.performAll(context, agent, actionList(button));
		} catch (RuntimeException e) {
			// Audit 6.B5 : une action qui lève une exception est journalisée ; le joueur n'est pas déconnecté.
			ActionService.failure(player.level(), "bouton " + (button + 1) + " en " + gridPos().toShortString(), e);
			accepted = 0;
		}
		String label = labels[button].isEmpty() ? Integer.toString(button + 1) : (button + 1) + " · " + labels[button];
		player.sendOverlayMessage(Component.translatable("message.spacecraft.button.pressed", label, accepted));
		return Press.DONE;
	}

	/** Allume le bouton {@code button}, seul (état de bloc : {@code pressed} et {@code button}). */
	private void showPressed(GridContext context, int button) {
		BlockState state = getBlockState();
		if (state.hasProperty(ButtonPanelBlock.PRESSED) && state.hasProperty(ButtonPanelBlock.BUTTON)) {
			BlockState lit = state.setValue(ButtonPanelBlock.PRESSED, true).setValue(ButtonPanelBlock.BUTTON, button);
			if (lit != state) {
				context.setBlockState(gridPos(), lit, Block.UPDATE_CLIENTS);
			}
		}
	}

	@Override
	public void serverTick(GridContext context) {
		if (pressedTicks > 0 && --pressedTicks == 0) {
			showState(context, ButtonPanelBlock.PRESSED, false);
		}
	}

	// --- Configuration ---------------------------------------------------------------------------------

	@Override
	public ConfigSchema schema() {
		List<ConfigField> fields = new ArrayList<>();
		for (int i = 0; i < BUTTONS; i++) {
			fields.add(ConfigField.text(FIELD_LABEL + i, "gui.spacecraft.button.label." + i, LABEL_MAX));
		}
		fields.add(ConfigField.bool(FIELD_ANYONE, "gui.spacecraft.button.anyone"));
		return new ConfigSchema(fields);
	}

	@Override
	public boolean configure(ServerPlayer player, int fieldId, ConfigValue value) {
		if (fieldId >= FIELD_LABEL && fieldId < FIELD_LABEL + BUTTONS) {
			return setLabel(fieldId - FIELD_LABEL, ((ConfigValue.Text) value).value());
		}
		return fieldId == FIELD_ANYONE && setAnyone(((ConfigValue.Bool) value).value());
	}

	@Override
	public @Nullable ConfigValue configValue(int fieldId) {
		if (fieldId >= FIELD_LABEL && fieldId < FIELD_LABEL + BUTTONS) {
			return new ConfigValue.Text(labels[fieldId - FIELD_LABEL]);
		}
		return fieldId == FIELD_ANYONE ? new ConfigValue.Bool(anyone) : null;
	}

	@Override
	public CopyableSettings copyable() {
		return COPYABLE;
	}

	@Override
	protected void writeScreenState(CompoundTag tag) {
		tag.store(LABELS_KEY, Codec.STRING.listOf(), List.of(labels));
		tag.putBoolean(ANYONE_KEY, anyone);
		tag.putBoolean("powered", isPowered());
	}

	// --- NBT -------------------------------------------------------------------------------------------

	@Override
	protected void loadAdditional(ValueInput input) {
		super.loadAdditional(input);
		List<String> saved = input.read(LABELS_KEY, Codec.STRING.listOf()).orElse(List.of());
		for (int i = 0; i < BUTTONS; i++) {
			labels[i] = i < saved.size() ? GpsNames.sanitize(saved.get(i), LABEL_MAX) : "";
		}
		anyone = input.getBooleanOr(ANYONE_KEY, false);
	}

	@Override
	protected void saveAdditional(ValueOutput output) {
		super.saveAdditional(output);
		if (Arrays.stream(labels).anyMatch(label -> !label.isEmpty())) {
			output.store(LABELS_KEY, Codec.STRING.listOf(), List.of(labels));
		}
		output.putBoolean(ANYONE_KEY, anyone);
	}
}
