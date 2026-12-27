package com.spacecraft.client.remote;

import com.spacecraft.client.gps.ClientPersonalGps;
import com.spacecraft.client.logic.ClientBlockScreens;
import com.spacecraft.client.logic.SettingsCopyBar;
import com.spacecraft.client.screen.SEScreen;
import com.spacecraft.content.blockentity.ship.RemoteControlBlockEntity;
import com.spacecraft.content.blockentity.ship.RemoteControlBlockEntity.ShownPoint;
import com.spacecraft.content.menu.BlockConfigMenu;
import com.spacecraft.gps.personal.GpsCoordinates;
import com.spacecraft.gps.personal.PersonalGps;
import com.spacecraft.logic.config.BlockConfigService;
import com.spacecraft.logic.config.CommonConfig;
import com.spacecraft.logic.config.ConfigValue;
import com.spacecraft.registry.SESound;
import com.spacecraft.remote.autopilot.AutopilotData;
import com.spacecraft.remote.autopilot.AutopilotMode;
import com.spacecraft.remote.autopilot.WaypointParser;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.world.entity.player.Inventory;
import org.jspecify.annotations.Nullable;

/**
 * Écran de la commande à distance (REMOTE_CONTROL_DESIGN, lot 5, étape 10) : marche/arrêt de la commande, puis le pilote
 * automatique : engager ou couper, mode (aller simple, aller-retour, patrouille), vitesse maximale (−/+ de 5 m/s, Maj : 1 m/s),
 * état (point n sur m, distance, raison de la dernière coupure) et parcours : liste des points (monter, descendre, retirer, vider ;
 * molette pour défiler), ajout d'un point GPS personnel de la dimension du drone (choisi par ◀ ▶, envoyé par son identifiant : le
 * serveur le relit dans le carnet du joueur) ou de coordonnées tapées (Entrée ou « Ajouter »). Tout part par
 * {@code BlockConfigPayload} ; l'écran suit l'état renvoyé ({@code BlockScreenStatePayload}), rien n'est appliqué localement.
 *
 * <p>Lot 7 : ligne de la cible verrouillée (vaisseau ou point fixe, et sa distance ; jamais un nom) et bouton « Attaquer », actif
 * seulement avec une cible qui vaut : il engage le mode cible. La liste montre 5 points au lieu de 6 (l'écran garde 240 de haut).
 * Le bouton des modes montre et change le mode de parcours, même pendant une attaque (revue du lot 7, I-a) : elle continue, et
 * « Engager » reprendra ce parcours après elle.
 */
public class RemoteControlScreen extends SEScreen<BlockConfigMenu> implements SettingsCopyBar.Host {
	private static final int WIDTH = 236;
	/**
	 * 240 au plus : l'écran tient dans une fenêtre de 480 pixels à l'échelle 2 (la ligne de la cible a pris une ligne de la liste). Marge
	 * du bas de {@value #PAD} pixels au moins, comme sur les côtés (revue du lot 7 : le champ des coordonnées touchait le bord).
	 */
	private static final int HEIGHT = 240;
	private static final int PAD = 8;
	private static final int STATUS_Y = 19;
	private static final int TOGGLE_Y = 30;
	private static final int SECTION_Y = 49;
	private static final int ENGAGE_Y = 61;
	private static final int SPEED_Y = 78;
	private static final int STATE_Y = 95;
	/** Ligne de la cible verrouillée et bouton « Attaquer » (lot 7). */
	private static final int TARGET_Y = 109;
	private static final int ATTACK_WIDTH = 64;
	private static final int LIST_LABEL_Y = 124;
	private static final int LIST_Y = 136;
	private static final int ROW = 12;
	private static final int ROWS = 5;
	private static final int GPS_Y = LIST_Y + ROWS * ROW + 4;
	private static final int TYPED_Y = GPS_Y + 17;
	private static final int BUTTON_HEIGHT = 14;
	private static final int ADD_WIDTH = 46;
	private static final int HALF = (WIDTH - 2 * PAD - 6) / 2;
	private static final int SMALL = 10;

	private CompoundTag state = new CompoundTag();
	private CompoundTag custom = new CompoundTag();
	private boolean hasState;
	private List<ShownPoint> points = List.of();
	private int scroll;
	private int gpsChoice;
	private @Nullable EditBox typed;
	/** « Copier » et « Coller », à droite de la marche ; leur bandeau prend la ligne de l'état et du propriétaire. */
	private final SettingsCopyBar settings;

	public RemoteControlScreen(BlockConfigMenu menu, Inventory inventory, Component title) {
		super(menu, inventory, title, WIDTH, HEIGHT);
		settings = new SettingsCopyBar(menu.containerId, WIDTH - PAD - SettingsCopyBar.WIDTH, TOGGLE_Y + 1,
			new SettingsCopyBar.NoticeArea(4, 17, WIDTH - 8, 1));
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
	public SettingsCopyBar settingsCopy() {
		return settings;
	}

	@Override
	public void onState(CompoundTag newState) {
		settings.read(newState);
		read(newState);
	}

	private void read(CompoundTag newState) {
		state = newState;
		custom = newState.getCompoundOrEmpty(BlockConfigService.CUSTOM);
		points = custom.read(RemoteControlBlockEntity.POINTS_KEY, ShownPoint.CODEC.listOf()).orElse(List.of());
		scroll = Math.clamp(scroll, 0, Math.max(0, points.size() - ROWS));
		hasState = true;
	}

	@Override
	protected void init() {
		super.init();
		typed = new EditBox(font, leftPos + PAD, topPos + TYPED_Y, WIDTH - 2 * PAD - ADD_WIDTH - 4, BUTTON_HEIGHT,
			Component.translatable("gui.spacecraft.autopilot.add_typed"));
		typed.setMaxLength(WaypointParser.MAX_LENGTH);
		typed.setHint(Component.translatable("gui.spacecraft.autopilot.typed_hint"));
		addRenderableWidget(typed);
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

	// --- Lecture de l'état --------------------------------------------------------------------------

	private boolean enabled() {
		return state.getBooleanOr(BlockConfigService.ENABLED, true);
	}

	private boolean engaged() {
		return custom.getBooleanOr(RemoteControlBlockEntity.ENGAGED_KEY, false);
	}

	private int mode() {
		return Math.clamp(custom.getIntOr(RemoteControlBlockEntity.MODE_KEY, 0), 0, AutopilotMode.SELECTABLE.size() - 1);
	}

	/** Point courant mis en avant dans la liste : aucun en mode cible (lot 7), qui ne suit pas le parcours. */
	private int shownCurrent() {
		return targetMode() ? -1 : current();
	}

	/** Mode cible engagé (lot 7 ; seulement pendant une attaque depuis la revue du lot 7, I-a). */
	private boolean targetMode() {
		return custom.getBooleanOr(RemoteControlBlockEntity.TARGET_MODE_KEY, false);
	}

	/** Genre de la cible verrouillée qui vaut ({@code "ship"}, {@code "point"}), ou vide sans cible. */
	private String targetKind() {
		return custom.getStringOr(RemoteControlBlockEntity.TARGET_KIND_KEY, "");
	}

	/** « Attaquer » possible : une cible qui vaut, mode cible pas déjà engagé. */
	private boolean canAttack() {
		return !targetKind().isEmpty() && !(engaged() && targetMode());
	}

	/** Libellé de la cible : « Vaisseau » ou « Point fixe », à N m. */
	private Component targetLabel() {
		Component kind = Component.translatable("ship".equals(targetKind()) ? "gui.spacecraft.autopilot.target.ship"
			: "gui.spacecraft.autopilot.target.point");
		return Component.translatable("gui.spacecraft.autopilot.target.at", kind,
			number(custom.getDoubleOr(RemoteControlBlockEntity.TARGET_DISTANCE_KEY, 0.0)));
	}

	private double speed() {
		return custom.getDoubleOr(RemoteControlBlockEntity.SPEED_KEY, AutopilotData.DEFAULT_SPEED);
	}

	private double maxSpeed() {
		return custom.getDoubleOr(RemoteControlBlockEntity.MAX_SPEED_KEY, AutopilotData.DEFAULT_SPEED);
	}

	private int current() {
		return custom.getIntOr(RemoteControlBlockEntity.INDEX_KEY, 0);
	}

	/** Points GPS personnels de la dimension du drone, par nom. */
	private List<PersonalGps> gpsPoints() {
		String dimension = custom.getStringOr(RemoteControlBlockEntity.DIMENSION_KEY, "");
		List<PersonalGps> found = new ArrayList<>();
		for (PersonalGps point : ClientPersonalGps.state().points()) {
			if (point.dimension().identifier().toString().equals(dimension)) {
				found.add(point);
			}
		}
		found.sort(Comparator.comparing(PersonalGps::name, String.CASE_INSENSITIVE_ORDER));
		return found;
	}

	private @Nullable PersonalGps chosenGps(List<PersonalGps> gps) {
		if (gps.isEmpty()) {
			return null;
		}
		gpsChoice = Math.floorMod(gpsChoice, gps.size());
		return gps.get(gpsChoice);
	}

	// --- Dessin -------------------------------------------------------------------------------------

	@Override
	protected void extractPanelContents(GuiGraphicsExtractor graphics, int mouseX, int mouseY) {
		if (!hasState) {
			return;
		}
		settings.extract(graphics, font, leftPos, topPos, mouseX, mouseY);
		if (state.getBooleanOr(BlockConfigService.ON_OFF, true)) {
			button(graphics, PAD, TOGGLE_Y, HALF, BUTTON_HEIGHT, mouseX, mouseY, enabled());
		}
		graphics.fill(leftPos + PAD, topPos + SECTION_Y - 4, leftPos + WIDTH - PAD, topPos + SECTION_Y - 3, AMBER_DIM);
		button(graphics, PAD, ENGAGE_Y, HALF, BUTTON_HEIGHT, mouseX, mouseY, engaged());
		button(graphics, PAD + HALF + 6, ENGAGE_Y, HALF, BUTTON_HEIGHT, mouseX, mouseY, false);
		int speedX = PAD + HALF + 6;
		button(graphics, speedX, SPEED_Y, BUTTON_HEIGHT, BUTTON_HEIGHT, mouseX, mouseY, false);
		button(graphics, WIDTH - PAD - BUTTON_HEIGHT, SPEED_Y, BUTTON_HEIGHT, BUTTON_HEIGHT, mouseX, mouseY, false);
		button(graphics, WIDTH - PAD - ATTACK_WIDTH, TARGET_Y - 3, ATTACK_WIDTH, BUTTON_HEIGHT, mouseX, mouseY, engaged() && targetMode());
		button(graphics, WIDTH - PAD - ADD_WIDTH, LIST_LABEL_Y - 3, ADD_WIDTH, 12, mouseX, mouseY, false);
		graphics.fill(leftPos + PAD, topPos + LIST_Y - 1, leftPos + WIDTH - PAD, topPos + LIST_Y + ROWS * ROW + 1, PANEL_INSET);
		for (int row = 0; row < ROWS && scroll + row < points.size(); row++) {
			int index = scroll + row;
			int y = LIST_Y + row * ROW;
			if (index == shownCurrent()) {
				graphics.fill(leftPos + PAD, topPos + y, leftPos + WIDTH - PAD, topPos + y + ROW, engaged() ? AMBER_DIM : EDGE_DARK);
			}
			for (int b = 0; b < 3; b++) {
				button(graphics, rowButtonX(b), y + 1, SMALL, SMALL, mouseX, mouseY, false);
			}
		}
		button(graphics, PAD, GPS_Y, SMALL + 2, BUTTON_HEIGHT, mouseX, mouseY, false);
		button(graphics, WIDTH - PAD - ADD_WIDTH - 4 - SMALL - 2, GPS_Y, SMALL + 2, BUTTON_HEIGHT, mouseX, mouseY, false);
		button(graphics, WIDTH - PAD - ADD_WIDTH, GPS_Y, ADD_WIDTH, BUTTON_HEIGHT, mouseX, mouseY, false);
		button(graphics, WIDTH - PAD - ADD_WIDTH, TYPED_Y, ADD_WIDTH, BUTTON_HEIGHT, mouseX, mouseY, false);
	}

	/** Abscisse du bouton {@code b} d'une ligne (0 : monter, 1 : descendre, 2 : retirer). */
	private static int rowButtonX(int b) {
		return WIDTH - PAD - 3 * (SMALL + 3) + b * (SMALL + 3);
	}

	@Override
	protected void extractLabels(GuiGraphicsExtractor graphics, int mouseX, int mouseY) {
		String name = state.getStringOr(BlockConfigService.NAME, "");
		graphics.text(font, name.isEmpty() ? title : Component.literal(name), titleLabelX, titleLabelY, AMBER, false);
		if (!hasState) {
			graphics.text(font, Component.translatable("gui.spacecraft.config.loading"), PAD, STATUS_Y, TEXT_DIM, false);
			return;
		}
		Component status;
		int color;
		if (!state.getBooleanOr(BlockConfigService.FUNCTIONAL, true)) {
			status = Component.translatable("gui.spacecraft.config.status.damaged");
			color = BAD;
		} else if (!enabled()) {
			status = Component.translatable("gui.spacecraft.config.status.off");
			color = TEXT_DIM;
		} else {
			status = Component.translatable("gui.spacecraft.config.status.working");
			color = GOOD;
		}
		boolean notice = settings.showsNotice();
		if (!notice) {
			graphics.text(font, status, PAD, STATUS_Y, color, false);
		}
		String owner = state.getStringOr(BlockConfigService.OWNER, "");
		if (!owner.isEmpty() && !notice) {
			Component line = Component.translatable("gui.spacecraft.config.owner", owner);
			graphics.text(font, line, WIDTH - PAD - font.width(line), STATUS_Y, TEXT_DIM, false);
		}
		if (state.getBooleanOr(BlockConfigService.ON_OFF, true)) {
			buttonLabel(graphics, Component.translatable(enabled() ? "gui.spacecraft.config.turn_off" : "gui.spacecraft.config.turn_on"), PAD,
				TOGGLE_Y, HALF, BUTTON_HEIGHT, TEXT);
		}

		graphics.text(font, Component.translatable("gui.spacecraft.autopilot.title"), PAD, SECTION_Y, AMBER, false);
		if (!custom.getBooleanOr(RemoteControlBlockEntity.ON_SHIP_KEY, true)) {
			Component line = Component.translatable("gui.spacecraft.autopilot.not_on_ship");
			graphics.text(font, line, WIDTH - PAD - font.width(line), SECTION_Y, BAD, false);
		}
		buttonLabel(graphics, Component.translatable(engaged() ? "gui.spacecraft.autopilot.disengage" : "gui.spacecraft.autopilot.engage"), PAD,
			ENGAGE_Y, HALF, BUTTON_HEIGHT, engaged() ? GOOD : TEXT);
		buttonLabel(graphics, Component.translatable(AutopilotMode.SELECTABLE.get(mode()).translationKey()), PAD + HALF + 6, ENGAGE_Y, HALF,
			BUTTON_HEIGHT, AMBER);
		graphics.text(font, Component.translatable("gui.spacecraft.autopilot.speed"), PAD, SPEED_Y + 3, TEXT, false);
		int speedX = PAD + HALF + 6;
		buttonLabel(graphics, Component.literal("−"), speedX, SPEED_Y, BUTTON_HEIGHT, BUTTON_HEIGHT, TEXT);
		buttonLabel(graphics, Component.literal("+"), WIDTH - PAD - BUTTON_HEIGHT, SPEED_Y, BUTTON_HEIGHT, BUTTON_HEIGHT, TEXT);
		buttonLabel(graphics, Component.translatable("gui.spacecraft.autopilot.speed_value", number(speed())), speedX + BUTTON_HEIGHT,
			SPEED_Y, HALF - 2 * BUTTON_HEIGHT, BUTTON_HEIGHT, AMBER);

		Component line = autopilotStatus();
		graphics.text(font, line, PAD, STATE_Y, engaged() ? GOOD : custom.contains(RemoteControlBlockEntity.STOP_KEY) ? AMBER : TEXT_DIM, false);

		// Une seule ligne de la cible, attaque en cours comprise (revue du lot 7) : l'état dit « attaque », cette ligne dit laquelle.
		Component target = !targetKind().isEmpty() ? Component.translatable("gui.spacecraft.autopilot.target", targetLabel())
			: engaged() && targetMode() ? Component.translatable("gui.spacecraft.autopilot.target.pending")
			: Component.translatable("gui.spacecraft.autopilot.target.none");
		graphics.text(font, font.plainSubstrByWidth(target.getString(), WIDTH - 3 * PAD - ATTACK_WIDTH), PAD, TARGET_Y, targetKind().isEmpty() ? TEXT_DIM
			: TEXT, false);
		buttonLabel(graphics, Component.translatable("gui.spacecraft.autopilot.attack"), WIDTH - PAD - ATTACK_WIDTH, TARGET_Y - 3, ATTACK_WIDTH,
			BUTTON_HEIGHT, canAttack() ? BAD : TEXT_DIM);

		graphics.text(font, Component.translatable("gui.spacecraft.autopilot.list", points.size(), AutopilotData.MAX_POINTS), PAD,
			LIST_LABEL_Y, TEXT_DIM, false);
		buttonLabel(graphics, Component.translatable("gui.spacecraft.autopilot.clear"), WIDTH - PAD - ADD_WIDTH, LIST_LABEL_Y - 3, ADD_WIDTH, 12,
			points.isEmpty() ? TEXT_DIM : BAD);
		if (points.isEmpty()) {
			int lineY = LIST_Y + 2;
			for (FormattedCharSequence part : font.split(Component.translatable("gui.spacecraft.autopilot.no_points"), WIDTH - 2 * PAD - 6)) {
				graphics.text(font, part, PAD + 3, lineY, TEXT_DIM, false);
				lineY += 10;
			}
		}
		int textWidth = rowButtonX(0) - PAD - 6;
		for (int row = 0; row < ROWS && scroll + row < points.size(); row++) {
			int index = scroll + row;
			ShownPoint point = points.get(index);
			int y = LIST_Y + row * ROW;
			String label = (index + 1) + ". " + (point.name().isEmpty() ? Component.translatable("gui.spacecraft.autopilot.unnamed").getString()
				: point.name()) + "  " + GpsCoordinates.number(point.x()) + " " + GpsCoordinates.number(point.y()) + " "
				+ GpsCoordinates.number(point.z());
			graphics.text(font, font.plainSubstrByWidth(label, textWidth), PAD + 3, y + 2, index == shownCurrent() ? AMBER : TEXT, false);
			buttonLabel(graphics, Component.literal("↑"), rowButtonX(0), y + 1, SMALL, SMALL, index > 0 ? TEXT : TEXT_DIM);
			buttonLabel(graphics, Component.literal("↓"), rowButtonX(1), y + 1, SMALL, SMALL, index + 1 < points.size() ? TEXT : TEXT_DIM);
			buttonLabel(graphics, Component.literal("×"), rowButtonX(2), y + 1, SMALL, SMALL, BAD);
		}
		if (points.size() > ROWS) {
			String more = (scroll + 1) + "–" + Math.min(points.size(), scroll + ROWS) + "/" + points.size();
			graphics.text(font, more, WIDTH - PAD - font.width(more) - 3 * (SMALL + 3) - 4, LIST_LABEL_Y, TEXT_DIM, false);
		}

		List<PersonalGps> gps = gpsPoints();
		PersonalGps chosen = chosenGps(gps);
		buttonLabel(graphics, Component.literal("◀"), PAD, GPS_Y, SMALL + 2, BUTTON_HEIGHT, gps.size() > 1 ? TEXT : TEXT_DIM);
		int gpsRight = WIDTH - PAD - ADD_WIDTH - 4 - SMALL - 2;
		buttonLabel(graphics, Component.literal("▶"), gpsRight, GPS_Y, SMALL + 2, BUTTON_HEIGHT, gps.size() > 1 ? TEXT : TEXT_DIM);
		Component gpsLabel = chosen == null ? Component.translatable("gui.spacecraft.autopilot.gps_none")
			: Component.literal(font.plainSubstrByWidth(chosen.name(), gpsRight - PAD - SMALL - 8));
		buttonLabel(graphics, gpsLabel, PAD + SMALL + 2, GPS_Y, gpsRight - PAD - SMALL - 2, BUTTON_HEIGHT, chosen == null ? TEXT_DIM : TEXT);
		buttonLabel(graphics, Component.translatable("gui.spacecraft.autopilot.add"), WIDTH - PAD - ADD_WIDTH, GPS_Y, ADD_WIDTH, BUTTON_HEIGHT,
			chosen == null ? TEXT_DIM : GOOD);
		buttonLabel(graphics, Component.translatable("gui.spacecraft.autopilot.add"), WIDTH - PAD - ADD_WIDTH, TYPED_Y, ADD_WIDTH, BUTTON_HEIGHT,
			GOOD);
	}

	/** État du pilote automatique : point n sur m et distance, ou raison de la dernière coupure. */
	private Component autopilotStatus() {
		if (engaged() && targetMode()) {
			return Component.translatable("gui.spacecraft.autopilot.status.attacking");
		}
		if (engaged()) {
			int n = current() + 1;
			double distance = custom.getDoubleOr(RemoteControlBlockEntity.DISTANCE_KEY, -1.0);
			if (distance < 0.0) {
				return Component.translatable("gui.spacecraft.autopilot.status.engaged_far", n, points.size());
			}
			boolean back = custom.getIntOr(RemoteControlBlockEntity.DIRECTION_KEY, 1) < 0;
			return Component.translatable(back ? "gui.spacecraft.autopilot.status.engaged_back" : "gui.spacecraft.autopilot.status.engaged", n,
				points.size(), number(distance));
		}
		String stop = custom.getStringOr(RemoteControlBlockEntity.STOP_KEY, "");
		return stop.isEmpty() ? Component.translatable("gui.spacecraft.autopilot.status.idle")
			: Component.translatable("gui.spacecraft.autopilot.status.stopped", Component.translatable(stop));
	}

	private static String number(double value) {
		return value == Math.rint(value) && Math.abs(value) < 1.0e9 ? Long.toString((long) value) : String.format(Locale.ROOT, "%.1f", value);
	}

	// --- Interactions -------------------------------------------------------------------------------

	@Override
	public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
		if (settings.mouseClicked(event, op -> null)) {
			return true;
		}
		if (event.button() == 0 && hasState && handleClick(event)) {
			if (getFocused() == typed) {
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
		if (state.getBooleanOr(BlockConfigService.ON_OFF, true) && inArea(PAD, TOGGLE_Y, HALF, BUTTON_HEIGHT, mx, my)) {
			send(CommonConfig.ENABLED, new ConfigValue.Bool(!enabled()));
			return true;
		}
		if (inArea(PAD, ENGAGE_Y, HALF, BUTTON_HEIGHT, mx, my)) {
			send(RemoteControlBlockEntity.FIELD_ENGAGED, new ConfigValue.Bool(!engaged()));
			return true;
		}
		if (inArea(PAD + HALF + 6, ENGAGE_Y, HALF, BUTTON_HEIGHT, mx, my)) {
			// Mode de parcours suivant (Maj : précédent), attaque en cours comprise : elle continue.
			int next = Math.floorMod(mode() + (event.hasShiftDown() ? -1 : 1), AutopilotMode.SELECTABLE.size());
			send(RemoteControlBlockEntity.FIELD_MODE, new ConfigValue.Num(next));
			return true;
		}
		int step = event.hasShiftDown() ? 1 : 5;
		if (inArea(PAD + HALF + 6, SPEED_Y, BUTTON_HEIGHT, BUTTON_HEIGHT, mx, my)) {
			send(RemoteControlBlockEntity.FIELD_SPEED, new ConfigValue.Num(Math.clamp(speed() - step, AutopilotData.MIN_SPEED, maxSpeed())));
			return true;
		}
		if (inArea(WIDTH - PAD - BUTTON_HEIGHT, SPEED_Y, BUTTON_HEIGHT, BUTTON_HEIGHT, mx, my)) {
			send(RemoteControlBlockEntity.FIELD_SPEED, new ConfigValue.Num(Math.clamp(speed() + step, AutopilotData.MIN_SPEED, maxSpeed())));
			return true;
		}
		if (canAttack() && inArea(WIDTH - PAD - ATTACK_WIDTH, TARGET_Y - 3, ATTACK_WIDTH, BUTTON_HEIGHT, mx, my)) {
			send(RemoteControlBlockEntity.FIELD_ATTACK, new ConfigValue.Bool(true));
			return true;
		}
		if (!points.isEmpty() && inArea(WIDTH - PAD - ADD_WIDTH, LIST_LABEL_Y - 3, ADD_WIDTH, 12, mx, my)) {
			send(RemoteControlBlockEntity.FIELD_POINTS, new ConfigValue.Ints(new int[] {RemoteControlBlockEntity.OP_CLEAR, 0}));
			return true;
		}
		int[] ops = {RemoteControlBlockEntity.OP_UP, RemoteControlBlockEntity.OP_DOWN, RemoteControlBlockEntity.OP_REMOVE};
		for (int row = 0; row < ROWS && scroll + row < points.size(); row++) {
			for (int b = 0; b < 3; b++) {
				if (inArea(rowButtonX(b), LIST_Y + row * ROW + 1, SMALL, SMALL, mx, my)) {
					send(RemoteControlBlockEntity.FIELD_POINTS, new ConfigValue.Ints(new int[] {ops[b], scroll + row}));
					return true;
				}
			}
		}
		List<PersonalGps> gps = gpsPoints();
		int gpsRight = WIDTH - PAD - ADD_WIDTH - 4 - SMALL - 2;
		if (gps.size() > 1 && inArea(PAD, GPS_Y, SMALL + 2, BUTTON_HEIGHT, mx, my)) {
			gpsChoice--;
			return true;
		}
		if (gps.size() > 1 && inArea(gpsRight, GPS_Y, SMALL + 2, BUTTON_HEIGHT, mx, my)) {
			gpsChoice++;
			return true;
		}
		PersonalGps chosen = chosenGps(gps);
		if (chosen != null && inArea(WIDTH - PAD - ADD_WIDTH, GPS_Y, ADD_WIDTH, BUTTON_HEIGHT, mx, my)) {
			send(RemoteControlBlockEntity.FIELD_ADD_GPS, new ConfigValue.Text(chosen.id().toString()));
			return true;
		}
		if (inArea(WIDTH - PAD - ADD_WIDTH, TYPED_Y, ADD_WIDTH, BUTTON_HEIGHT, mx, my)) {
			addTyped();
			return true;
		}
		return false;
	}

	private void addTyped() {
		if (typed != null && !typed.getValue().isBlank()) {
			send(RemoteControlBlockEntity.FIELD_ADD_TYPED, new ConfigValue.Text(typed.getValue()));
			typed.setValue("");
		}
	}

	@Override
	public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
		if (inArea(PAD, LIST_Y, WIDTH - 2 * PAD, ROWS * ROW, mouseX, mouseY) && points.size() > ROWS) {
			scroll = Math.clamp(scroll - (int) Math.signum(scrollY), 0, points.size() - ROWS);
			return true;
		}
		return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
	}

	@Override
	public boolean keyPressed(KeyEvent event) {
		if (event.isEscape()) {
			onClose();
			return true;
		}
		if (getFocused() instanceof EditBox box) {
			if (event.isConfirmation() && box == typed) {
				addTyped();
				click();
				return true;
			}
			return box.keyPressed(event) || box.canConsumeInput() || super.keyPressed(event);
		}
		return super.keyPressed(event);
	}

	private void click() {
		if (minecraft != null) {
			minecraft.getSoundManager().play(SimpleSoundInstance.forUI(SESound.UI_CLICK.event(), 1.0F));
		}
	}

	private void send(int fieldId, ConfigValue value) {
		ClientBlockScreens.send(menu.containerId, fieldId, value);
	}

	// --- Tests client ---------------------------------------------------------------------------------

	/** Centre du bouton d'engagement, en coordonnées de l'interface (tests client). */
	public double[] engageButtonCenter() {
		return center(PAD, ENGAGE_Y, HALF, BUTTON_HEIGHT);
	}

	/** Centre du bouton « Attaquer » (tests client). */
	public double[] attackButtonCenter() {
		return center(WIDTH - PAD - ATTACK_WIDTH, TARGET_Y - 3, ATTACK_WIDTH, BUTTON_HEIGHT);
	}

	/** Cible affichée (genre, vide sans cible ; tests client). */
	public String shownTargetKind() {
		return hasState ? targetKind() : "";
	}

	/** Mode cible affiché engagé (tests client). */
	public boolean shownAttacking() {
		return hasState && engaged() && targetMode();
	}

	/** Centre du bouton « Ajouter » du point GPS choisi (tests client). */
	public double[] addGpsButtonCenter() {
		return center(WIDTH - PAD - ADD_WIDTH, GPS_Y, ADD_WIDTH, BUTTON_HEIGHT);
	}

	/** Centre du champ des coordonnées tapées (tests client). */
	public double[] typedBoxCenter() {
		return center(PAD, TYPED_Y, WIDTH - 2 * PAD - ADD_WIDTH - 4, BUTTON_HEIGHT);
	}

	/** Points du parcours affichés (tests client). */
	public int shownPoints() {
		return points.size();
	}

	/** Pilote automatique affiché engagé (tests client). */
	public boolean shownEngaged() {
		return hasState && engaged();
	}

	private double[] center(int x, int y, int width, int height) {
		return new double[] {leftPos + x + width / 2.0, topPos + y + height / 2.0};
	}
}
