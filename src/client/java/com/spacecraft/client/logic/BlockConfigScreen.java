package com.spacecraft.client.logic;

import com.spacecraft.client.screen.SEScreen;
import com.spacecraft.content.menu.BlockConfigMenu;
import com.spacecraft.logic.CommonFields;
import com.spacecraft.logic.config.BlockConfigService;
import com.spacecraft.logic.config.CommonConfig;
import com.spacecraft.logic.config.ConfigField;
import com.spacecraft.logic.config.ConfigType;
import com.spacecraft.logic.config.ConfigValue;
import com.spacecraft.logic.config.SettingsCopyService;
import com.spacecraft.network.payload.BlockSettingsPayload;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.FormattedText;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.world.entity.player.Inventory;
import org.jspecify.annotations.Nullable;

/**
 * Écran générique de configuration d'un bloc (P9, lot S), dessiné comme les autres écrans du mod : nom, état
 * (fonctionnel, en marche), marche/arrêt, groupes (retrait, ajout, groupes existants de la construction proposés) et
 * champs du schéma du bloc (booléen, choix, nombre, texte). Un nombre se règle par ses boutons −/+ (pas des boutons du champ,
 * Maj : dix fois plus, valeur posée sur un multiple du pas) ou se tape dans sa case (Entrée applique, valeur bornée au champ ;
 * en rouge tant qu'elle n'est pas un nombre ; sans Entrée, la case revient à la valeur du serveur). Tout part par
 * {@code BlockConfigPayload} et l'écran suit l'état renvoyé par le serveur ({@code BlockScreenStatePayload}) : rien n'est
 * appliqué localement.
 *
 * <p>Report des réglages sur d'autres blocs du même type (P9_DESIGN §4.4), si le bloc en déclare ({@code Configurable#copyable}) :
 * « Copier » et « Coller » (copie conforme, d'un écran à l'autre ; « Coller » grisé tant que les réglages copiés ne viennent pas
 * d'un bloc de ce type), « Appliquer à tous » (réglages communs, sur toute la grille). Seule l'opération part
 * ({@link BlockSettingsPayload}), le serveur lit les réglages chez lui : un nombre en cours de saisie est donc appliqué d'abord.
 * Le résultat s'affiche {@value #NOTICE_TICKS} ticks dans un bandeau, à la place de l'état et du propriétaire.
 */
public class BlockConfigScreen extends SEScreen<BlockConfigMenu> implements ClientBlockScreens.StateListener {
	private static final int WIDTH = 236;
	private static final int HEIGHT = 232;
	private static final int PAD = 8;
	private static final int NAME_Y = 41;
	private static final int TOGGLE_Y = 60;
	private static final int GROUPS_LABEL_Y = 80;
	private static final int CHIPS_Y = 91;
	private static final int CHIP_HEIGHT = 12;
	private static final int ADD_Y = 121;
	private static final int SUGGEST_Y = 139;
	private static final int FIELDS_LABEL_Y = 157;
	private static final int FIELDS_Y = 168;
	private static final int FIELD_ROW = 16;
	/** Pas des lignes d'état propres ({@link #infoLines}). */
	private static final int INFO_ROW = 12;
	private static final int MAX_FIELDS = 3;
	private static final int BUTTON_WIDTH = 54;
	private static final int BUTTON_HEIGHT = 14;
	private static final int STEP = 14;
	private static final int VALUE_X = 128;
	private static final int VALUE_WIDTH = WIDTH - PAD - VALUE_X;
	/** Caractères au plus dans la case d'un nombre. */
	private static final int NUMBER_MAX_LENGTH = 12;
	/** Bandeau du résultat d'un report de réglages : entre le titre et la case du nom. */
	private static final int NOTICE_X = 4;
	private static final int NOTICE_Y = 17;
	private static final int NOTICE_WIDTH = WIDTH - 2 * NOTICE_X;
	private static final int NOTICE_HEIGHT = 21;
	private static final int NOTICE_TEXT_WIDTH = WIDTH - 2 * PAD;
	private static final int NOTICE_LINES = 2;
	private static final int NOTICE_LINE_HEIGHT = 10;
	private static final int NOTICE_TICKS = 100;
	private static final int TOOLTIP_WIDTH = 190;
	private static final int SETTINGS_BUTTON_HEIGHT = 11;

	/** Bouton du report des réglages, coordonnées relatives au panneau. */
	private record SettingsButton(BlockSettingsPayload.Op op, String key, int x, int y, int width) {
	}

	private static final List<SettingsButton> SETTINGS_BUTTONS = List.of(
		new SettingsButton(BlockSettingsPayload.Op.COPY, "gui.spacecraft.config.copy", 57, FIELDS_LABEL_Y - 2, 42),
		new SettingsButton(BlockSettingsPayload.Op.PASTE, "gui.spacecraft.config.paste", 102, FIELDS_LABEL_Y - 2, 42),
		new SettingsButton(BlockSettingsPayload.Op.APPLY_ALL, "gui.spacecraft.config.apply_all", PAD, HEIGHT - 14, 92));

	/** Résultat affiché dans le bandeau. */
	private record Notice(Component text, int color) {
	}

	/** Pastille cliquable (groupe à retirer, groupe proposé), coordonnées relatives au panneau. */
	private record Chip(String name, int x, int y, int width) {
	}

	private CompoundTag state = new CompoundTag();
	private boolean hasState;
	private @Nullable EditBox name;
	private @Nullable EditBox group;
	private final Map<Integer, EditBox> textFields = new HashMap<>();
	/** Cases de saisie des nombres de la page, par identifiant de champ. */
	private final Map<Integer, EditBox> numberFields = new HashMap<>();
	private final List<Chip> chips = new ArrayList<>();
	private final List<Chip> suggestions = new ArrayList<>();
	private List<ConfigField> fields = List.of();
	/** Tous les champs propres du schéma ; {@link #fields} est la page affichée (P9, lot 1 : articulations, 11 champs). */
	private List<ConfigField> allFields = List.of();
	private int page;
	private final Map<Integer, ConfigValue> values = new HashMap<>();
	/** Champs nombre dont le joueur a changé le texte depuis que leur case a la main. */
	private final Set<Integer> typedNumbers = new HashSet<>();
	/** Champs que le bloc sait reporter : réglages communs, et rôle propre à sa place (« Coller » seulement). */
	private int[] sharedFields = new int[0];
	private int[] ownFields = new int[0];
	private @Nullable Notice notice;
	private int noticeTicks;
	private @Nullable Object structure;

	public BlockConfigScreen(BlockConfigMenu menu, Inventory inventory, Component title) {
		super(menu, inventory, title, WIDTH, HEIGHT);
		CompoundTag known = ClientBlockScreens.state(menu.containerId);
		if (known != null) {
			read(known);
		}
	}

	@Override
	public int stateContainerId() {
		return menu.containerId;
	}

	@Override
	public void onState(CompoundTag newState) {
		Object before = structure;
		read(newState);
		if (!Objects.equals(before, structure)) {
			rebuildWidgets();
		} else {
			refreshWidgets();
		}
	}

	private void read(CompoundTag newState) {
		state = newState;
		hasState = true;
		// Champs réglés par l'écran propre du bloc seulement (revue du lot 5, M-5) : cachés ici.
		int[] hidden = newState.getIntArray(BlockConfigService.HIDDEN_FIELDS).orElse(new int[0]);
		allFields = BlockConfigService.schema(newState).fields().stream()
			.filter(field -> Arrays.stream(hidden).noneMatch(id -> id == field.id()))
			.toList();
		page = Math.clamp(page, 0, pages() - 1);
		fields = allFields.stream().skip((long) page * MAX_FIELDS).limit(MAX_FIELDS).toList();
		values.clear();
		for (BlockConfigService.FieldValue value : BlockConfigService.values(newState)) {
			values.put(value.id(), value.value());
		}
		sharedFields = newState.getIntArray(BlockConfigService.SHARED_FIELDS).orElse(new int[0]);
		ownFields = newState.getIntArray(BlockConfigService.OWN_FIELDS).orElse(new int[0]);
		List<String> groups = BlockConfigService.strings(newState, BlockConfigService.GROUPS);
		List<String> known = BlockConfigService.strings(newState, BlockConfigService.KNOWN_GROUPS);
		structure = List.of(newState.getBooleanOr(BlockConfigService.ON_OFF, true), groups, known,
			fields.stream().map(field -> field.id() + ":" + field.type()).toList(), page, ownScreen());
	}

	/** Ligne d'état propre au bloc ({@link #infoLines}) : texte et couleur. */
	protected record InfoLine(Component text, int color) {
	}

	/**
	 * Lignes d'état propres au bloc, lues dans son état propre ({@link BlockConfigService#CUSTOM}), écrites sous ses réglages (à leur
	 * place s'il n'en a pas : écran de la caméra, lot 6) ; aucune par défaut.
	 */
	protected List<InfoLine> infoLines(CompoundTag custom) {
		return List.of();
	}

	/** Le bloc a un écran propre à proposer (bouton à droite de la marche/arrêt). */
	private boolean ownScreen() {
		return state.getBooleanOr(BlockConfigService.OWN_SCREEN, false);
	}

	/** Nombre de pages de champs propres (au moins une). */
	private int pages() {
		return Math.max(1, (allFields.size() + MAX_FIELDS - 1) / MAX_FIELDS);
	}

	/** Page suivante ou précédente : seule la structure change (champs texte recréés). */
	private void turnPage(int delta) {
		page = Math.floorMod(page + delta, pages());
		read(state);
		rebuildWidgets();
	}

	@Override
	protected void init() {
		super.init();
		textFields.clear();
		numberFields.clear();
		typedNumbers.clear();
		name = new EditBox(font, leftPos + PAD, topPos + NAME_Y, WIDTH - 2 * PAD - BUTTON_WIDTH - 4, 14, Component.translatable("gui.spacecraft.config.name"));
		name.setMaxLength(CommonFields.NAME_MAX);
		name.setHint(Component.translatable("gui.spacecraft.config.name_hint"));
		name.setValue(state.getStringOr(BlockConfigService.NAME, ""));
		addRenderableWidget(name);
		group = new EditBox(font, leftPos + PAD, topPos + ADD_Y, WIDTH - 2 * PAD - BUTTON_WIDTH - 4, 14, Component.translatable("gui.spacecraft.config.group_add"));
		group.setMaxLength(CommonFields.GROUP_NAME_MAX);
		group.setHint(Component.translatable("gui.spacecraft.config.group_hint"));
		addRenderableWidget(group);
		layoutChips();
		for (int i = 0; i < fields.size(); i++) {
			ConfigField field = fields.get(i);
			if (field.type() == ConfigType.TEXT) {
				EditBox box = new EditBox(font, leftPos + VALUE_X, topPos + FIELDS_Y + i * FIELD_ROW, VALUE_WIDTH, 14, Component.translatable(field.key()));
				box.setMaxLength((int) field.max());
				box.setValue(values.get(field.id()) instanceof ConfigValue.Text text ? text.value() : "");
				addRenderableWidget(box);
				textFields.put(field.id(), box);
			} else if (field.type() == ConfigType.NUMBER) {
				EditBox box = new EditBox(font, leftPos + VALUE_X + STEP + 1, topPos + FIELDS_Y + i * FIELD_ROW, VALUE_WIDTH - 2 * STEP - 2, 14,
					Component.translatable(field.key()));
				box.setMaxLength(NUMBER_MAX_LENGTH);
				box.setCentered(true);
				box.setValue(shownNumber(field.id()));
				box.setResponder(text -> {
					box.setTextColor(parseNumber(text) != null ? AMBER : BAD);
					if (box.isFocused()) {
						typedNumbers.add(field.id());
					}
				});
				box.setTextColor(AMBER);
				addRenderableWidget(box);
				numberFields.put(field.id(), box);
			}
		}
	}

	/** Valeur du serveur d'un champ nombre, telle qu'affichée dans sa case. */
	private String shownNumber(int fieldId) {
		return values.get(fieldId) instanceof ConfigValue.Num num ? format(num.value()) : "";
	}

	/** Nombre tapé (virgule ou point décimal, espaces ignorés), ou null s'il n'en est pas un. */
	static @Nullable Double parseNumber(String text) {
		String cleaned = text.trim().replace(',', '.').replace(" ", "").replace("\u00a0", "").replace("\u202f", "");
		if (cleaned.isEmpty()) {
			return null;
		}
		try {
			double value = Double.parseDouble(cleaned);
			return Double.isFinite(value) ? value : null;
		} catch (NumberFormatException e) {
			return null;
		}
	}

	/** Cases de nombre sans la main : elles reviennent à la valeur du serveur (saisie abandonnée sans Entrée). Bandeau : sa durée. */
	@Override
	protected void containerTick() {
		super.containerTick();
		if (notice != null && --noticeTicks <= 0) {
			notice = null;
		}
		for (Map.Entry<Integer, EditBox> entry : numberFields.entrySet()) {
			if (entry.getValue().isFocused()) {
				continue;
			}
			typedNumbers.remove(entry.getKey());
			String shown = shownNumber(entry.getKey());
			if (!entry.getValue().getValue().equals(shown)) {
				entry.getValue().setValue(shown);
			}
		}
	}

	/** Applique le nombre tapé dans la case du champ {@code fieldId} (borné au champ) ; faux s'il n'en est pas un. */
	private boolean applyNumber(int fieldId, EditBox box) {
		Double typed = parseNumber(box.getValue());
		ConfigField field = null;
		for (ConfigField candidate : fields) {
			if (candidate.id() == fieldId) {
				field = candidate;
			}
		}
		if (typed == null || field == null) {
			box.setValue(shownNumber(fieldId));
			return false;
		}
		send(fieldId, new ConfigValue.Num(Math.clamp(typed, field.min(), field.max())));
		return true;
	}

	/**
	 * Applique le nombre en cours de saisie, s'il y en a un ; faux si ce qui est tapé n'est pas un nombre. Case qui a la main sans
	 * que le joueur y ait tapé : rien à appliquer (elle montre une valeur arrondie, ou d'avant un changement venu d'ailleurs, qui
	 * remplacerait celle du serveur).
	 */
	private boolean applyTypedNumber() {
		for (Map.Entry<Integer, EditBox> entry : numberFields.entrySet()) {
			EditBox box = entry.getValue();
			if (box.isFocused() && typedNumbers.contains(entry.getKey()) && !box.getValue().equals(shownNumber(entry.getKey()))) {
				return applyNumber(entry.getKey(), box);
			}
		}
		return true;
	}

	/** Nouvelles valeurs sans changement de structure : seules les saisies non en cours suivent le serveur. */
	private void refreshWidgets() {
		if (name != null && !name.isFocused()) {
			name.setValue(state.getStringOr(BlockConfigService.NAME, ""));
		}
		for (Map.Entry<Integer, EditBox> entry : textFields.entrySet()) {
			if (!entry.getValue().isFocused() && values.get(entry.getKey()) instanceof ConfigValue.Text text) {
				entry.getValue().setValue(text.value());
			}
		}
		for (Map.Entry<Integer, EditBox> entry : numberFields.entrySet()) {
			if (!entry.getValue().isFocused()) {
				entry.getValue().setValue(shownNumber(entry.getKey()));
			}
		}
	}

	/** Pastilles des groupes du bloc (deux lignes au plus) et des groupes existants proposés (une ligne). */
	private void layoutChips() {
		chips.clear();
		suggestions.clear();
		List<String> groups = BlockConfigService.strings(state, BlockConfigService.GROUPS);
		int x = PAD;
		int y = CHIPS_Y;
		for (String name : groups) {
			int width = font.width(name) + 14;
			if (x + width > WIDTH - PAD) {
				x = PAD;
				y += CHIP_HEIGHT + 2;
				if (y > CHIPS_Y + CHIP_HEIGHT + 2) {
					break;
				}
			}
			chips.add(new Chip(name, x, y, width));
			x += width + 4;
		}
		x = PAD + font.width(Component.translatable("gui.spacecraft.config.suggest")) + 6;
		for (String name : BlockConfigService.strings(state, BlockConfigService.KNOWN_GROUPS)) {
			if (groups.contains(name)) {
				continue;
			}
			int width = font.width(name) + 12;
			if (x + width > WIDTH - PAD) {
				break;
			}
			suggestions.add(new Chip(name, x, SUGGEST_Y, width));
			x += width + 4;
		}
	}

	/** Le nom a la main à l'ouverture (comme l'écran des émetteurs) : on peut taper aussitôt, Entrée applique. */
	@Override
	protected void setInitialFocus() {
		if (name != null) {
			setInitialFocus(name);
		}
	}

	@Override
	protected int inventoryLabelY() {
		return HEIGHT;
	}

	@Override
	protected boolean hasPlayerInventory() {
		return false;
	}

	@Override
	public void removed() {
		super.removed();
		ClientBlockScreens.forget(menu.containerId);
	}

	private boolean onOff() {
		return state.getBooleanOr(BlockConfigService.ON_OFF, true);
	}

	private boolean enabled() {
		return state.getBooleanOr(BlockConfigService.ENABLED, true);
	}

	// --- Report des réglages sur d'autres blocs du même type -----------------------------------------------

	/** Le bouton de cette opération est-il affiché (le bloc a-t-il des réglages à reporter ainsi) ? */
	private boolean offers(BlockSettingsPayload.Op op) {
		return sharedFields.length > 0 || op != BlockSettingsPayload.Op.APPLY_ALL && ownFields.length > 0;
	}

	/** Le bouton affiché répond-il au clic ? Seul « Coller » peut être grisé. */
	private boolean active(BlockSettingsPayload.Op op) {
		return op != BlockSettingsPayload.Op.PASTE || canPaste();
	}

	/** Les réglages copiés viennent-ils d'un bloc du même type que celui de l'écran ? */
	public boolean canPaste() {
		String copied = ClientBlockScreens.copiedBlock();
		return offers(BlockSettingsPayload.Op.PASTE) && !copied.isEmpty() && copied.equals(state.getStringOr(BlockConfigService.BLOCK, ""));
	}

	/** Demande l'opération au serveur ; il lit les réglages chez lui, le nombre en cours de saisie doit donc lui parvenir avant. */
	private void requestSettings(BlockSettingsPayload.Op op) {
		if (op != BlockSettingsPayload.Op.PASTE && !applyTypedNumber()) {
			showNotice(new Notice(Component.translatable("gui.spacecraft.config.bad_number"), BAD));
			return;
		}
		ClientBlockScreens.sendSettings(menu.containerId, op);
	}

	@Override
	public void onSettingsResult(SettingsCopyService.Result result) {
		Component text = noticeText(result);
		if (text != null) {
			showNotice(new Notice(text, noticeColor(result)));
		}
	}

	private void showNotice(Notice shown) {
		notice = shown;
		noticeTicks = NOTICE_TICKS;
	}

	private static @Nullable Component noticeText(SettingsCopyService.Result result) {
		return switch (result.outcome()) {
			case DONE -> switch (result.op()) {
				case COPY -> Component.translatable("gui.spacecraft.config.copied");
				case PASTE -> Component.translatable(result.refused() > 0 ? "gui.spacecraft.config.paste_refused"
					: result.changed() > 0 ? "gui.spacecraft.config.pasted" : "gui.spacecraft.config.paste_same");
				case APPLY_ALL -> appliedText(result);
			};
			case NO_TARGET -> Component.translatable("gui.spacecraft.config.apply_none");
			case NOTHING_COPIED -> Component.translatable("gui.spacecraft.config.nothing_copied");
			case OTHER_TYPE -> Component.translatable("gui.spacecraft.config.paste_other_type");
			case DENIED -> Component.translatable("gui.spacecraft.config.settings_denied");
			case RATE_LIMITED -> Component.translatable("gui.spacecraft.config.too_fast");
			// Jamais envoyés au client.
			case NO_MENU, NOT_COPYABLE -> null;
		};
	}

	/** « Réglages appliqués à 5 blocs, 2 déjà réglés, 1 sans droit d'accès » : les comptes nuls sont tus. */
	private static Component appliedText(SettingsCopyService.Result result) {
		MutableComponent text = result.changed() > 0 ? counted("gui.spacecraft.config.applied", result.changed())
			: Component.translatable("gui.spacecraft.config.applied_none");
		if (result.unchanged() > 0) {
			text.append(", ").append(counted("gui.spacecraft.config.already", result.unchanged()));
		}
		if (result.denied() > 0) {
			text.append(", ").append(counted("gui.spacecraft.config.denied", result.denied()));
		}
		if (result.refused() > 0) {
			text.append(", ").append(counted("gui.spacecraft.config.refused", result.refused()));
		}
		if (result.skipped() > 0) {
			text.append(", ").append(Component.translatable("gui.spacecraft.config.limit"));
		}
		return text;
	}

	/** Texte au singulier ({@code clé_one}) ou au pluriel ({@code clé_many}). */
	private static MutableComponent counted(String key, int count) {
		return Component.translatable(key + (count == 1 ? "_one" : "_many"), count);
	}

	private static int noticeColor(SettingsCopyService.Result result) {
		if (result.outcome() != SettingsCopyService.Outcome.DONE) {
			return result.outcome() == SettingsCopyService.Outcome.DENIED ? BAD : AMBER;
		}
		if (result.denied() + result.refused() + result.skipped() > 0) {
			return AMBER;
		}
		return result.op() == BlockSettingsPayload.Op.COPY || result.changed() > 0 ? GOOD : TEXT;
	}

	/** Lignes du bandeau, {@value #NOTICE_LINES} au plus : la dernière est coupée si le texte est plus long (entier en infobulle). */
	private List<String> noticeLines(Component text) {
		List<FormattedText> lines = font.splitIgnoringLanguage(text, NOTICE_TEXT_WIDTH);
		List<String> shown = new ArrayList<>();
		for (int i = 0; i < Math.min(NOTICE_LINES, lines.size()); i++) {
			String line = lines.get(i).getString();
			boolean cut = i == NOTICE_LINES - 1 && lines.size() > NOTICE_LINES;
			shown.add(cut ? LogicUi.trim(font, line + "…", NOTICE_TEXT_WIDTH) : line);
		}
		return shown;
	}

	/** Infobulle sous la souris (boutons du report, bandeau coupé), vide s'il n'y en a pas. */
	private List<Component> settingsTooltip(int mouseX, int mouseY) {
		for (SettingsButton settings : SETTINGS_BUTTONS) {
			if (offers(settings.op()) && inArea(settings.x(), settings.y(), settings.width(), SETTINGS_BUTTON_HEIGHT, mouseX, mouseY)) {
				return switch (settings.op()) {
					case COPY -> List.of(Component.translatable("gui.spacecraft.config.copy_tip"));
					case PASTE -> pasteTooltip();
					case APPLY_ALL -> List.of(Component.translatable("gui.spacecraft.config.apply_all_tip", String.join(", ", fieldNames(sharedFields))),
						keptText(fieldNames(ownFields)));
				};
			}
		}
		if (notice != null && inArea(NOTICE_X, NOTICE_Y, NOTICE_WIDTH, NOTICE_HEIGHT, mouseX, mouseY)
			&& font.splitIgnoringLanguage(notice.text(), NOTICE_TEXT_WIDTH).size() > NOTICE_LINES) {
			return List.of(notice.text());
		}
		return List.of();
	}

	/** « Coller » : ce qu'il reporte, rôle propre compris ; ou pourquoi il est grisé. */
	private List<Component> pasteTooltip() {
		if (!canPaste()) {
			return List.of(Component.translatable(ClientBlockScreens.copiedBlock().isEmpty() ? "gui.spacecraft.config.nothing_copied"
				: "gui.spacecraft.config.paste_other_type"));
		}
		List<Component> lines = new ArrayList<>();
		lines.add(Component.translatable("gui.spacecraft.config.paste_tip"));
		if (ownFields.length > 0) {
			lines.add(Component.translatable("gui.spacecraft.config.paste_own", String.join(", ", fieldNames(ownFields))));
		}
		lines.add(keptText(List.of()));
		return lines;
	}

	/** Ce que chaque bloc garde pour lui : nom, groupes, marche/arrêt s'il en a une, et ces champs. */
	private Component keptText(List<String> fieldNames) {
		List<String> kept = new ArrayList<>();
		kept.add(inSentence("gui.spacecraft.config.name"));
		kept.add(inSentence("gui.spacecraft.config.groups"));
		if (onOff()) {
			kept.add(inSentence("gui.spacecraft.config.enabled"));
		}
		kept.addAll(fieldNames);
		return Component.translatable("gui.spacecraft.config.kept", String.join(", ", kept)).withStyle(ChatFormatting.GRAY);
	}

	/** Noms de ces champs, dans l'ordre de l'écran. */
	private List<String> fieldNames(int[] ids) {
		return allFields.stream().filter(field -> Arrays.stream(ids).anyMatch(id -> id == field.id())).map(field -> inSentence(field.key())).toList();
	}

	/** Libellé à glisser dans une phrase : sans son unité entre parenthèses, initiale en minuscule. */
	private static String inSentence(String key) {
		String label = Component.translatable(key).getString().replaceFirst("\\s*\\([^)]*\\)$", "");
		return label.isEmpty() ? label : label.substring(0, 1).toLowerCase(Locale.ROOT) + label.substring(1);
	}

	/** Texte entier du bandeau affiché, ou null (tests). */
	public @Nullable Component settingsNotice() {
		return notice == null ? null : notice.text();
	}

	/** Centre du bouton de cette opération, coordonnées absolues d'interface ; null s'il n'est pas affiché (tests). */
	public int @Nullable [] settingsButtonCenter(BlockSettingsPayload.Op op) {
		for (SettingsButton settings : SETTINGS_BUTTONS) {
			if (settings.op() == op && offers(op)) {
				return new int[] {leftPos + settings.x() + settings.width() / 2, topPos + settings.y() + SETTINGS_BUTTON_HEIGHT / 2};
			}
		}
		return null;
	}

	/** Largeur du bouton de cette opération (tests). */
	public static int settingsButtonWidth(BlockSettingsPayload.Op op) {
		return SETTINGS_BUTTONS.stream().filter(settings -> settings.op() == op).mapToInt(SettingsButton::width).findFirst().orElseThrow();
	}

	/** Centre de la case d'un nombre, coordonnées absolues d'interface ; null s'il n'est pas sur la page affichée (tests). */
	public int @Nullable [] numberFieldCenter(int fieldId) {
		EditBox box = numberFields.get(fieldId);
		return box == null ? null : new int[] {box.getX() + box.getWidth() / 2, box.getY() + box.getHeight() / 2};
	}

	// --- Dessin -----------------------------------------------------------------------------------------

	@Override
	protected void extractPanelContents(GuiGraphicsExtractor graphics, int mouseX, int mouseY) {
		int applyX = WIDTH - PAD - BUTTON_WIDTH;
		if (notice != null) {
			int x = leftPos + NOTICE_X;
			int y = topPos + NOTICE_Y;
			graphics.fill(x, y, x + NOTICE_WIDTH, y + NOTICE_HEIGHT, PANEL_INSET);
			graphics.fill(x, y, x + 2, y + NOTICE_HEIGHT, notice.color());
		}
		button(graphics, applyX, NAME_Y, BUTTON_WIDTH, BUTTON_HEIGHT, mouseX, mouseY, false);
		if (onOff()) {
			button(graphics, PAD, TOGGLE_Y, BUTTON_WIDTH * 2, BUTTON_HEIGHT, mouseX, mouseY, enabled());
		}
		button(graphics, applyX, ADD_Y, BUTTON_WIDTH, BUTTON_HEIGHT, mouseX, mouseY, false);
		for (Chip chip : chips) {
			chip(graphics, chip, mouseX, mouseY, AMBER_DIM);
		}
		for (Chip chip : suggestions) {
			chip(graphics, chip, mouseX, mouseY, EDGE_LIGHT);
		}
		graphics.fill(leftPos + PAD, topPos + FIELDS_LABEL_Y - 4, leftPos + WIDTH - PAD, topPos + FIELDS_LABEL_Y - 3, AMBER_DIM);
		if (pages() > 1) {
			button(graphics, WIDTH - PAD - 2 * STEP - 2, FIELDS_LABEL_Y - 2, STEP, 11, mouseX, mouseY, false);
			button(graphics, WIDTH - PAD - STEP, FIELDS_LABEL_Y - 2, STEP, 11, mouseX, mouseY, false);
		}
		for (SettingsButton settings : SETTINGS_BUTTONS) {
			if (offers(settings.op())) {
				// Grisé : une souris hors de l'écran, pour ne jamais l'éclairer au survol.
				button(graphics, settings.x(), settings.y(), settings.width(), SETTINGS_BUTTON_HEIGHT, active(settings.op()) ? mouseX : Integer.MIN_VALUE,
					mouseY, false);
			}
		}
		for (int i = 0; i < fields.size(); i++) {
			ConfigField field = fields.get(i);
			int y = FIELDS_Y + i * FIELD_ROW;
			switch (field.type()) {
				case BOOL, CHOICE -> button(graphics, VALUE_X, y, VALUE_WIDTH, BUTTON_HEIGHT, mouseX, mouseY,
					field.type() == ConfigType.BOOL && values.get(field.id()) instanceof ConfigValue.Bool bool && bool.value());
				case NUMBER -> {
					button(graphics, VALUE_X, y, STEP, BUTTON_HEIGHT, mouseX, mouseY, false);
					button(graphics, WIDTH - PAD - STEP, y, STEP, BUTTON_HEIGHT, mouseX, mouseY, false);
				}
				default -> {
				}
			}
		}
	}

	private void chip(GuiGraphicsExtractor graphics, Chip chip, int mouseX, int mouseY, int edge) {
		boolean hovered = inArea(chip.x(), chip.y(), chip.width(), CHIP_HEIGHT, mouseX, mouseY);
		graphics.fill(leftPos + chip.x() - 1, topPos + chip.y() - 1, leftPos + chip.x() + chip.width() + 1, topPos + chip.y() + CHIP_HEIGHT + 1,
			hovered ? AMBER : edge);
		graphics.fill(leftPos + chip.x(), topPos + chip.y(), leftPos + chip.x() + chip.width(), topPos + chip.y() + CHIP_HEIGHT, PANEL_INSET);
	}

	@Override
	protected void extractTooltip(GuiGraphicsExtractor graphics, int mouseX, int mouseY) {
		super.extractTooltip(graphics, mouseX, mouseY);
		List<FormattedCharSequence> lines = new ArrayList<>();
		for (Component text : settingsTooltip(mouseX, mouseY)) {
			lines.addAll(font.split(text, TOOLTIP_WIDTH));
		}
		if (!lines.isEmpty()) {
			graphics.setTooltipForNextFrame(font, lines, mouseX, mouseY);
		}
	}

	/** Texte du bandeau, centré en hauteur. */
	private void noticeLabel(GuiGraphicsExtractor graphics, Notice shown) {
		List<String> lines = noticeLines(shown.text());
		int y = NOTICE_Y + (NOTICE_HEIGHT - lines.size() * NOTICE_LINE_HEIGHT + 2) / 2;
		for (String line : lines) {
			graphics.text(font, line, PAD, y, shown.color(), false);
			y += NOTICE_LINE_HEIGHT;
		}
	}

	/** État, propriétaire et libellé du nom : la zone que prend le bandeau d'un résultat. */
	private void statusLabels(GuiGraphicsExtractor graphics) {
		Component status;
		int color;
		if (!state.getBooleanOr(BlockConfigService.FUNCTIONAL, true)) {
			status = Component.translatable("gui.spacecraft.config.status.damaged");
			color = BAD;
		} else if (!enabled()) {
			status = Component.translatable("gui.spacecraft.config.status.off");
			color = TEXT_DIM;
		} else {
			// État détaillé propre au bloc (P9, lot 3 : outils de vaisseau), sinon « En marche ».
			CompoundTag own = state.getCompoundOrEmpty(BlockConfigService.CUSTOM);
			String detail = own.getStringOr(BlockConfigService.STATUS, "");
			String argument = own.getStringOr(BlockConfigService.STATUS_ARG, "");
			status = detail.isEmpty() ? Component.translatable("gui.spacecraft.config.status.working")
				: argument.isEmpty() ? Component.translatable(detail) : Component.translatable(detail, Component.translatable(argument));
			color = own.getBooleanOr(BlockConfigService.STATUS_BAD, false) ? BAD : GOOD;
		}
		graphics.text(font, status, PAD, 19, color, false);
		String owner = state.getStringOr(BlockConfigService.OWNER, "");
		if (!owner.isEmpty()) {
			Component line = Component.translatable("gui.spacecraft.config.owner", owner);
			graphics.text(font, line, WIDTH - PAD - font.width(line), 19, TEXT_DIM, false);
		}
		graphics.text(font, Component.translatable("gui.spacecraft.config.name"), PAD, 31, TEXT_DIM, false);
	}

	@Override
	protected void extractLabels(GuiGraphicsExtractor graphics, int mouseX, int mouseY) {
		String custom = state.getStringOr(BlockConfigService.NAME, "");
		Component header = custom.isEmpty() ? title : Component.literal(custom);
		graphics.text(font, header, titleLabelX, titleLabelY, AMBER, false);
		if (!hasState) {
			graphics.text(font, Component.translatable("gui.spacecraft.config.loading"), PAD, 19, TEXT_DIM, false);
			return;
		}
		if (notice != null) {
			noticeLabel(graphics, notice);
		} else {
			statusLabels(graphics);
		}
		int applyX = WIDTH - PAD - BUTTON_WIDTH;
		buttonLabel(graphics, Component.translatable("gui.spacecraft.config.apply"), applyX, NAME_Y, BUTTON_WIDTH, BUTTON_HEIGHT, TEXT);
		if (onOff()) {
			buttonLabel(graphics, Component.translatable(enabled() ? "gui.spacecraft.config.turn_off" : "gui.spacecraft.config.turn_on"),
				PAD, TOGGLE_Y, BUTTON_WIDTH * 2, BUTTON_HEIGHT, TEXT);
		} else {
			graphics.text(font, Component.translatable("gui.spacecraft.config.no_on_off"), PAD, TOGGLE_Y + 3, TEXT_DIM, false);
		}
		if (ownScreen()) {
			buttonLabel(graphics, Component.translatable("gui.spacecraft.config.open_screen"), WIDTH - PAD - BUTTON_WIDTH * 2, TOGGLE_Y,
				BUTTON_WIDTH * 2, BUTTON_HEIGHT, AMBER);
		}
		graphics.text(font, Component.translatable("gui.spacecraft.config.groups"), PAD, GROUPS_LABEL_Y, TEXT_DIM, false);
		if (chips.isEmpty()) {
			graphics.text(font, Component.translatable("gui.spacecraft.config.no_groups"), PAD, CHIPS_Y + 2, TEXT_DIM, false);
		}
		for (Chip chip : chips) {
			graphics.text(font, chip.name(), chip.x() + 3, chip.y() + 2, TEXT, false);
			graphics.text(font, "×", chip.x() + chip.width() - 8, chip.y() + 2, BAD, false);
		}
		buttonLabel(graphics, Component.translatable("gui.spacecraft.config.add"), applyX, ADD_Y, BUTTON_WIDTH, BUTTON_HEIGHT, TEXT);
		if (!suggestions.isEmpty()) {
			graphics.text(font, Component.translatable("gui.spacecraft.config.suggest"), PAD, SUGGEST_Y + 2, TEXT_DIM, false);
		}
		for (Chip chip : suggestions) {
			graphics.text(font, "+" + chip.name(), chip.x() + 3, chip.y() + 2, GOOD, false);
		}
		graphics.text(font, Component.translatable("gui.spacecraft.config.settings"), PAD, FIELDS_LABEL_Y, TEXT_DIM, false);
		if (pages() > 1) {
			Component pageLabel = Component.translatable("gui.spacecraft.config.page", page + 1, pages());
			graphics.text(font, pageLabel, WIDTH - PAD - 2 * STEP - 6 - font.width(pageLabel), FIELDS_LABEL_Y, TEXT_DIM, false);
			buttonLabel(graphics, Component.literal("<"), WIDTH - PAD - 2 * STEP - 2, FIELDS_LABEL_Y - 2, STEP, 11, TEXT);
			buttonLabel(graphics, Component.literal(">"), WIDTH - PAD - STEP, FIELDS_LABEL_Y - 2, STEP, 11, TEXT);
		}
		for (SettingsButton settings : SETTINGS_BUTTONS) {
			if (offers(settings.op())) {
				buttonLabel(graphics, Component.translatable(settings.key()), settings.x(), settings.y(), settings.width(), SETTINGS_BUTTON_HEIGHT,
					active(settings.op()) ? TEXT : TEXT_DIM);
			}
		}
		List<InfoLine> info = infoLines(state.getCompoundOrEmpty(BlockConfigService.CUSTOM));
		if (fields.isEmpty() && info.isEmpty()) {
			graphics.text(font, Component.translatable("gui.spacecraft.config.no_settings"), PAD, FIELDS_Y + 3, TEXT_DIM, false);
		}
		int infoY = FIELDS_Y + fields.size() * FIELD_ROW + 3;
		for (InfoLine line : info) {
			if (infoY > HEIGHT - 22) {
				break;
			}
			graphics.text(font, line.text(), PAD, infoY, line.color(), false);
			infoY += INFO_ROW;
		}
		for (int i = 0; i < fields.size(); i++) {
			ConfigField field = fields.get(i);
			int y = FIELDS_Y + i * FIELD_ROW;
			graphics.text(font, Component.translatable(field.key()), PAD, y + 3, TEXT, false);
			ConfigValue value = values.get(field.id());
			switch (field.type()) {
				case BOOL -> buttonLabel(graphics, Component.translatable(value instanceof ConfigValue.Bool bool && bool.value()
					? "gui.spacecraft.config.yes" : "gui.spacecraft.config.no"), VALUE_X, y, VALUE_WIDTH, BUTTON_HEIGHT, TEXT);
				case CHOICE -> {
					int index = value instanceof ConfigValue.Num num ? (int) num.value() : 0;
					String key = index >= 0 && index < field.options().size() ? field.options().get(index) : "?";
					buttonLabel(graphics, Component.translatable(key), VALUE_X, y, VALUE_WIDTH, BUTTON_HEIGHT, AMBER);
				}
				case NUMBER -> {
					// La valeur est dans la case de saisie du champ (numberFields), entre les deux boutons.
					buttonLabel(graphics, Component.literal("−"), VALUE_X, y, STEP, BUTTON_HEIGHT, TEXT);
					buttonLabel(graphics, Component.literal("+"), WIDTH - PAD - STEP, y, STEP, BUTTON_HEIGHT, TEXT);
				}
				case INTS -> {
					String shown = value instanceof ConfigValue.Ints ints ? Arrays.toString(ints.values()) : "[]";
					graphics.text(font, shown, VALUE_X, y + 3, TEXT_DIM, false);
				}
				case TEXT -> {
				}
			}
		}
		long id = state.getLongOr(BlockConfigService.BLOCK_ID, 0L);
		if (id != 0L) {
			String line = "ID " + Long.toHexString(id).toUpperCase(Locale.ROOT);
			graphics.text(font, line, WIDTH - PAD - font.width(line), HEIGHT - 11, TEXT_DIM, false);
		}
	}

	private static String format(double value) {
		return value == Math.rint(value) && Math.abs(value) < 1.0e9 ? Long.toString((long) value) : String.format(Locale.ROOT, "%.2f", value);
	}

	// --- Interactions ----------------------------------------------------------------------------------

	@Override
	public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
		if (event.button() == 0 && hasState && handleClick(event)) {
			// Un bouton de l'écran rend la main à la case d'un nombre en cours de saisie (elle suit de nouveau le serveur).
			if (getFocused() instanceof EditBox box && numberFields.containsValue(box)) {
				setFocused(null);
			}
			click();
			return true;
		}
		return super.mouseClicked(event, doubleClick);
	}

	private boolean handleClick(MouseButtonEvent event) {
		double mx = event.x();
		double my = event.y();
		int applyX = WIDTH - PAD - BUTTON_WIDTH;
		if (pages() > 1 && inArea(WIDTH - PAD - 2 * STEP - 2, FIELDS_LABEL_Y - 2, STEP, 11, mx, my)) {
			turnPage(-1);
			return true;
		}
		if (pages() > 1 && inArea(WIDTH - PAD - STEP, FIELDS_LABEL_Y - 2, STEP, 11, mx, my)) {
			turnPage(1);
			return true;
		}
		for (SettingsButton settings : SETTINGS_BUTTONS) {
			if (offers(settings.op()) && active(settings.op())
				&& inArea(settings.x(), settings.y(), settings.width(), SETTINGS_BUTTON_HEIGHT, mx, my)) {
				requestSettings(settings.op());
				return true;
			}
		}
		if (inArea(applyX, NAME_Y, BUTTON_WIDTH, BUTTON_HEIGHT, mx, my) && name != null) {
			send(CommonConfig.NAME, new ConfigValue.Text(name.getValue()));
			return true;
		}
		if (onOff() && inArea(PAD, TOGGLE_Y, BUTTON_WIDTH * 2, BUTTON_HEIGHT, mx, my)) {
			send(CommonConfig.ENABLED, new ConfigValue.Bool(!enabled()));
			return true;
		}
		if (ownScreen() && inArea(WIDTH - PAD - BUTTON_WIDTH * 2, TOGGLE_Y, BUTTON_WIDTH * 2, BUTTON_HEIGHT, mx, my)) {
			send(CommonConfig.OPEN_SCREEN, new ConfigValue.Bool(true));
			return true;
		}
		if (inArea(applyX, ADD_Y, BUTTON_WIDTH, BUTTON_HEIGHT, mx, my) && group != null) {
			addGroup();
			return true;
		}
		for (Chip chip : chips) {
			if (inArea(chip.x(), chip.y(), chip.width(), CHIP_HEIGHT, mx, my)) {
				send(CommonConfig.GROUP_REMOVE, new ConfigValue.Text(chip.name()));
				return true;
			}
		}
		for (Chip chip : suggestions) {
			if (inArea(chip.x(), chip.y(), chip.width(), CHIP_HEIGHT, mx, my)) {
				send(CommonConfig.GROUP_ADD, new ConfigValue.Text(chip.name()));
				return true;
			}
		}
		for (int i = 0; i < fields.size(); i++) {
			ConfigField field = fields.get(i);
			int y = FIELDS_Y + i * FIELD_ROW;
			ConfigValue value = values.get(field.id());
			switch (field.type()) {
				case BOOL -> {
					if (inArea(VALUE_X, y, VALUE_WIDTH, BUTTON_HEIGHT, mx, my)) {
						send(field.id(), new ConfigValue.Bool(!(value instanceof ConfigValue.Bool bool && bool.value())));
						return true;
					}
				}
				case CHOICE -> {
					if (inArea(VALUE_X, y, VALUE_WIDTH, BUTTON_HEIGHT, mx, my)) {
						int count = field.options().size();
						int index = value instanceof ConfigValue.Num num ? (int) num.value() : 0;
						int next = Math.floorMod(index + (event.hasShiftDown() ? -1 : 1), count);
						send(field.id(), new ConfigValue.Num(next));
						return true;
					}
				}
				case NUMBER -> {
					double current = value instanceof ConfigValue.Num num ? num.value() : field.min();
					if (inArea(VALUE_X, y, STEP, BUTTON_HEIGHT, mx, my)) {
						send(field.id(), new ConfigValue.Num(field.nudge(current, -1, event.hasShiftDown())));
						return true;
					}
					if (inArea(WIDTH - PAD - STEP, y, STEP, BUTTON_HEIGHT, mx, my)) {
						send(field.id(), new ConfigValue.Num(field.nudge(current, 1, event.hasShiftDown())));
						return true;
					}
				}
				default -> {
				}
			}
		}
		return false;
	}

	private void addGroup() {
		if (group != null && !group.getValue().isBlank()) {
			send(CommonConfig.GROUP_ADD, new ConfigValue.Text(group.getValue()));
			group.setValue("");
		}
	}

	@Override
	public boolean keyPressed(KeyEvent event) {
		if (event.isEscape()) {
			onClose();
			return true;
		}
		if (getFocused() instanceof EditBox box) {
			if (event.isConfirmation()) {
				if (box == name) {
					send(CommonConfig.NAME, new ConfigValue.Text(box.getValue()));
				} else if (box == group) {
					addGroup();
				} else if (numberFields.containsValue(box)) {
					for (Map.Entry<Integer, EditBox> entry : numberFields.entrySet()) {
						if (entry.getValue() == box) {
							applyNumber(entry.getKey(), box);
						}
					}
					// La case lâche la main : elle montre la valeur retenue par le serveur (bornée, ramenée au pas).
					setFocused(null);
				} else {
					for (Map.Entry<Integer, EditBox> entry : textFields.entrySet()) {
						if (entry.getValue() == box) {
							send(entry.getKey(), new ConfigValue.Text(box.getValue()));
						}
					}
				}
				click();
				return true;
			}
			return box.keyPressed(event) || box.canConsumeInput() || super.keyPressed(event);
		}
		return super.keyPressed(event);
	}

	private void click() {
		if (minecraft != null) {
			minecraft.getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.UI_BUTTON_CLICK, 1.0F));
		}
	}

	private void send(int fieldId, ConfigValue value) {
		ClientBlockScreens.send(menu.containerId, fieldId, value);
	}
}
