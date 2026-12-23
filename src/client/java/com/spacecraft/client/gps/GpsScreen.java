package com.spacecraft.client.gps;

import com.spacecraft.client.group.ClientGroup;
import com.spacecraft.client.hud.GpsHudElement;
import com.spacecraft.client.input.ModKeyMappings;
import com.spacecraft.client.logic.LogicButton;
import com.spacecraft.client.logic.LogicUi;
import com.spacecraft.client.tabs.InventoryTabs;
import com.spacecraft.client.tabs.RowList;
import com.spacecraft.client.tabs.TabbedScreen;
import com.spacecraft.gps.personal.GpsCoordinates;
import com.spacecraft.gps.personal.PersonalGps;
import com.spacecraft.gps.personal.PersonalGpsData;
import com.spacecraft.network.payload.GpsPointCreatePayload;
import com.spacecraft.network.payload.GpsPointUpdatePayload;
import com.spacecraft.network.payload.GpsShareAnswerPayload;
import com.spacecraft.network.payload.PersonalGpsStatePayload;
import com.spacecraft.space.slice.SpaceSliceLevels;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.OptionalInt;
import java.util.Set;
import java.util.UUID;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;
import org.jspecify.annotations.Nullable;

/**
 * Onglet « GPS » de l'inventaire (docs/SOCIAL_DESIGN.md §3) : points GPS personnels façon Space Engineers, sans balise ni
 * antenne. À gauche, la liste (pastille de couleur — un clic dessus bascule l'affichage au HUD —, nom, distance), filtrée et
 * triée (distance ou nom), et « + Ici », « + Coordonnées », « Coller » (format {@code GPS:nom:x:y:z:} de Space Engineers) ; à
 * droite, l'éditeur du point choisi : nom, description, X / Y / Z (Y global dans l'espace), dimension, palette de 16
 * couleurs, affichage au HUD ; « Enregistrer », « Supprimer », « Copier » (presse-papiers, au format de Space Engineers avec la
 * couleur), « Partager » (au groupe ou à un membre : {@link GpsShareScreen}). Sous-onglet « Reçus (N) » : points partagés par
 * les membres du groupe, à garder ou refuser. Tout part au serveur, qui renvoie l'instantané ; l'avis de la dernière action
 * s'affiche en bas du panneau.
 *
 * <p>Style du terminal de grille ({@link TabbedScreen}) : sous-onglets « Mes points » / « Reçus (N) » sous le bandeau (qui
 * compte les points), liste à fonds alternés (distance en cyan, comme les valeurs du terminal), libellés gris, titre de
 * l'éditeur en ambre pour un nouveau point, couleur choisie cerclée d'ambre, bascule HUD allumée en vert quand le point est
 * affiché.
 */
public final class GpsScreen extends TabbedScreen {
	/** Palette de 16 couleurs (0xRRGGBB) ; la 9e est la couleur par défaut, celle de Space Engineers. */
	public static final int[] PALETTE = {
		0xFFFFFF, 0xC0C0C0, 0xFF5555, 0xFF8C1A, 0xFFD23F, 0xB5E61D, 0x4CD964, 0x1ABC9C,
		GpsCoordinates.DEFAULT_COLOR, 0x3D8BFF, 0x5B5BFF, 0x9B59B6, 0xE056FD, 0xFF6FA8, 0xA0522D, 0x7F8C8D
	};
	private static final int LIST_WIDTH = 140;
	/** Écart entre la colonne de la liste et celle de l'éditeur. */
	private static final int GAP = 10;
	private static final int SWATCH = 10;
	/** Largeur d'un sous-onglet, et du bouton de tri. */
	private static final int TAB_WIDTH = 90;
	private static final int SORT_WIDTH = 40;
	/** Haut de la liste des points, sous le filtre (relatif au haut du panneau). */
	private static final int LIST_Y = CONTENT_Y + 16;
	/** Rangées de l'éditeur (relatives au haut du panneau) : un libellé, puis son champ 10 pixels plus bas. */
	private static final int HEADING_Y = CONTENT_Y + 1;
	private static final int NAME_Y = HEADING_Y + 10;
	private static final int DESCRIPTION_LABEL_Y = NAME_Y + 16;
	private static final int DESCRIPTION_Y = DESCRIPTION_LABEL_Y + 10;
	private static final int COORDS_LABEL_Y = DESCRIPTION_Y + 16;
	private static final int COORDS_Y = COORDS_LABEL_Y + 10;
	private static final int DIMENSION_Y = COORDS_Y + 16;
	private static final int PALETTE_Y = DIMENSION_Y + 12;

	private final List<Button> buttons = new ArrayList<>();
	private final RowList<PersonalGps> list = new RowList<>(PersonalGps::id, this::paintPoint);
	private final RowList<PersonalGpsStatePayload.Share> shares = new RowList<>(PersonalGpsStatePayload.Share::id, this::paintShare);
	/** Sous-onglet « Reçus » affiché. */
	private boolean showingReceived;
	private @Nullable LogicButton receivedTab;
	private @Nullable Button keep;
	private @Nullable Button declineShare;
	private @Nullable EditBox filter;
	private @Nullable EditBox name;
	private @Nullable EditBox description;
	private @Nullable EditBox xBox;
	private @Nullable EditBox yBox;
	private @Nullable EditBox zBox;
	private @Nullable Button save;
	private @Nullable Button delete;
	private @Nullable Button copy;
	private @Nullable LogicButton hud;
	private @Nullable Button shareButton;
	private boolean sortByName;
	private int seenRevision = -1;
	/** Brouillon d'un nouveau point (« + Coordonnées ») : l'éditeur crée au lieu de modifier. */
	private boolean draft;
	private int color = GpsCoordinates.DEFAULT_COLOR;
	private boolean showOnHud = true;
	/** Champs modifiés depuis le dernier remplissage : un instantané reçu ne les écrase pas. */
	private boolean dirty;
	/** Points connus avant une création : le premier nouveau point reçu est choisi. */
	private @Nullable Set<UUID> knownBeforeCreate;
	private @Nullable UUID filledFor;

	public GpsScreen() {
		super(InventoryTabs.Tab.GPS, Component.translatable("gui.spacecraft.gps_screen.title"));
	}

	@Override
	protected KeyMapping shortcut() {
		return ModKeyMappings.GPS_SCREEN;
	}

	@Override
	protected void initContents() {
		buttons.clear();
		filter = name = description = xBox = yBox = zBox = null;
		save = delete = copy = keep = declineShare = null;
		hud = null;
		int rowB = bottomRow();
		int rowA = rowB - ROW_STEP;
		int leftX = left + PAD;
		tab("tab_mine", leftX, !showingReceived, () -> switchView(false));
		receivedTab = tab("tab_received", leftX + TAB_WIDTH + 4, showingReceived, () -> switchView(true));
		updateReceivedLabel();
		if (showingReceived) {
			shares.place(leftX, top + CONTENT_Y, LIST_WIDTH, RowList.fit(rowB - 5 - (top + CONTENT_Y)));
			int half = (LIST_WIDTH - 4) / 2;
			keep = button("keep", leftX, rowB, half, () -> answer(true));
			declineShare = button("decline", leftX + half + 4, rowB, LIST_WIDTH - half - 4, () -> answer(false));
			seenRevision = -1;
			refreshShares();
			return;
		}
		filter = new EditBox(font, leftX, top + CONTENT_Y, LIST_WIDTH - SORT_WIDTH - 4, ROW_H, Component.translatable("gui.spacecraft.gps_screen.filter"));
		filter.setHint(Component.translatable("gui.spacecraft.gps_screen.filter"));
		filter.setMaxLength(GpsCoordinates.NAME_MAX);
		filter.setResponder(text -> refreshList());
		addRenderableWidget(filter);
		buttons.add(addRenderableWidget(LogicButton.button(leftX + LIST_WIDTH - SORT_WIDTH, top + CONTENT_Y, SORT_WIDTH, ROW_H, sortLabel(), b -> {
			sortByName = !sortByName;
			b.setMessage(sortLabel());
			refreshList();
		})));
		list.place(leftX, top + LIST_Y, LIST_WIDTH, RowList.fit(rowB - 5 - (top + LIST_Y)));
		int third = (LIST_WIDTH - 8) / 3;
		button("add_here", leftX, rowB, third, this::addHere);
		button("add_coords", leftX + third + 4, rowB, third, this::startDraft);
		button("paste", leftX + 2 * (third + 4), rowB, LIST_WIDTH - 2 * (third + 4), this::paste);

		int rightX = rightX();
		int rightWidth = rightWidth();
		name = box(rightX, top + NAME_Y, rightWidth, "name", GpsCoordinates.NAME_MAX);
		description = box(rightX, top + DESCRIPTION_Y, rightWidth, "description", GpsCoordinates.DESCRIPTION_MAX);
		int coordWidth = (rightWidth - 8) / 3;
		xBox = box(rightX, top + COORDS_Y, coordWidth, "x", 16);
		yBox = box(rightX + coordWidth + 4, top + COORDS_Y, coordWidth, "y", 16);
		zBox = box(rightX + 2 * (coordWidth + 4), top + COORDS_Y, rightWidth - 2 * (coordWidth + 4), "z", 16);
		int paletteWidth = 8 * (SWATCH + 1);
		hud = button("hud_shown", rightX + paletteWidth + 6, top + PALETTE_Y + (2 * SWATCH + 1 - ROW_H) / 2, rightWidth - paletteWidth - 6, () -> {
			showOnHud = !showOnHud;
			dirty = true;
			updateHudLabel();
		});
		int half = (rightWidth - 4) / 2;
		save = button("save", rightX, rowA, half, this::save);
		delete = button("delete", rightX + half + 4, rowA, rightWidth - half - 4, this::deleteOrCancel);
		copy = button("copy", rightX, rowB, half, this::copy);
		shareButton = button("share", rightX + half + 4, rowB, rightWidth - half - 4, this::share);
		seenRevision = -1;
		refreshList();
		fill(list.selected(), true);
	}

	/** Colonne de l'éditeur (ou du détail d'un point reçu) : abscisse et largeur. */
	private int rightX() {
		return left + PAD + LIST_WIDTH + GAP;
	}

	private int rightWidth() {
		return panelWidth - 2 * PAD - LIST_WIDTH - GAP;
	}

	private EditBox box(int x, int y, int width, String key, int maxLength) {
		EditBox box = new EditBox(font, x, y, width, ROW_H, Component.translatable("gui.spacecraft.gps_screen." + key));
		box.setMaxLength(maxLength);
		box.setHint(Component.translatable("gui.spacecraft.gps_screen." + key + "_hint"));
		box.setResponder(text -> dirty = true);
		addRenderableWidget(box);
		return box;
	}

	private LogicButton button(String key, int x, int y, int width, Runnable action) {
		LogicButton button = addButton(x, y, width, Component.translatable("gui.spacecraft.gps_screen." + key), action);
		buttons.add(button);
		return button;
	}

	/** Sous-onglet sous le bandeau ; choisi, il est inactif. */
	private LogicButton tab(String key, int x, boolean selected, Runnable action) {
		LogicButton tab = addRenderableWidget(LogicButton.tab(x, top + TABS_Y, TAB_WIDTH, Component.translatable("gui.spacecraft.gps_screen." + key), selected,
			button -> action.run()));
		buttons.add(tab);
		return tab;
	}

	private Component sortLabel() {
		return Component.translatable(sortByName ? "gui.spacecraft.gps_screen.sort_name" : "gui.spacecraft.gps_screen.sort_distance");
	}

	private void updateHudLabel() {
		if (hud != null) {
			hud.setMessage(Component.translatable(showOnHud ? "gui.spacecraft.gps_screen.hud_shown" : "gui.spacecraft.gps_screen.hud_hidden"));
			hud.setLit(showOnHud && hud.active);
		}
	}

	// --- Liste -----------------------------------------------------------------------------------------------------------------

	private void refreshList() {
		String needle = filter == null ? "" : filter.getValue().strip().toLowerCase(Locale.ROOT);
		List<PersonalGps> points = new ArrayList<>();
		for (PersonalGps point : ClientPersonalGps.state().points()) {
			if (needle.isEmpty() || point.name().toLowerCase(Locale.ROOT).contains(needle)) {
				points.add(point);
			}
		}
		Comparator<PersonalGps> byName = Comparator.comparing(PersonalGps::name, String.CASE_INSENSITIVE_ORDER);
		if (sortByName) {
			points.sort(byName);
		} else {
			// Les points d'une autre dimension (distance inconnue) viennent après, par nom.
			points.sort(Comparator.comparingDouble((PersonalGps point) -> {
				double distance = ClientPersonalGps.distance(point);
				return Double.isNaN(distance) ? Double.MAX_VALUE : distance;
			}).thenComparing(byName));
		}
		list.setItems(points);
	}

	/** Remplit l'éditeur avec le point (ou vide) ; sans {@code force}, seulement si l'utilisateur n'a rien modifié. */
	private void fill(@Nullable PersonalGps point, boolean force) {
		if (!force && dirty) {
			return;
		}
		if (name == null || description == null || xBox == null || yBox == null || zBox == null) {
			return;
		}
		if (point == null) {
			if (!draft) {
				name.setValue("");
				description.setValue("");
				xBox.setValue("");
				yBox.setValue("");
				zBox.setValue("");
				color = GpsCoordinates.DEFAULT_COLOR;
				showOnHud = true;
			}
		} else {
			draft = false;
			name.setValue(point.name());
			description.setValue(point.description());
			xBox.setValue(number(point.position().x));
			yBox.setValue(number(ClientPersonalGps.shownY(point)));
			zBox.setValue(number(point.position().z));
			color = point.color();
			showOnHud = point.showOnHud();
		}
		filledFor = point == null ? null : point.id();
		dirty = false;
		updateHudLabel();
	}

	private static String number(double value) {
		return GpsCoordinates.number(value);
	}

	private void switchView(boolean received) {
		showingReceived = received;
		rebuildWidgets();
	}

	private void updateReceivedLabel() {
		if (receivedTab != null) {
			receivedTab.setMessage(Component.translatable("gui.spacecraft.gps_screen.tab_received", ClientPersonalGps.state().inbox().size()));
		}
	}

	private void refreshShares() {
		shares.setItems(ClientPersonalGps.state().inbox());
		if (shares.selected() == null && !shares.items().isEmpty()) {
			shares.select(shares.items().getFirst());
		}
	}

	private void answer(boolean keepIt) {
		PersonalGpsStatePayload.Share share = shares.selected();
		if (share != null) {
			ClientPersonalGps.send(new GpsShareAnswerPayload(share.id(), keepIt));
		}
	}

	private void share() {
		PersonalGps point = list.selected();
		if (point == null || minecraft == null) {
			return;
		}
		if (ClientGroup.state().group().isEmpty()) {
			ClientPersonalGps.notice(Component.translatable("message.spacecraft.gps.refused.no_group"), true);
			return;
		}
		minecraft.gui.setScreen(new GpsShareScreen(this, point));
	}

	@Override
	public void tick() {
		super.tick();
		if (showingReceived) {
			if (ClientPersonalGps.revision() != seenRevision) {
				seenRevision = ClientPersonalGps.revision();
				refreshShares();
				updateReceivedLabel();
			}
			boolean chosen = shares.selected() != null;
			if (keep != null) {
				keep.active = chosen;
			}
			if (declineShare != null) {
				declineShare.active = chosen;
			}
			return;
		}
		if (ClientPersonalGps.revision() != seenRevision) {
			updateReceivedLabel();
			seenRevision = ClientPersonalGps.revision();
			UUID selectedBefore = list.selected() == null ? null : list.selected().id();
			refreshList();
			selectNewlyCreated();
			PersonalGps selected = list.selected();
			if (selected != null && (selectedBefore == null || !selected.id().equals(selectedBefore) || !selected.id().equals(filledFor))) {
				fill(selected, true);
			} else if (selected != null) {
				fill(selected, false);
			} else if (!draft && filledFor != null) {
				fill(null, true);
			}
		}
		updateButtons();
	}

	private void selectNewlyCreated() {
		if (knownBeforeCreate == null) {
			return;
		}
		PersonalGps newest = null;
		for (PersonalGps point : ClientPersonalGps.state().points()) {
			if (!knownBeforeCreate.contains(point.id()) && (newest == null || point.created() >= newest.created())) {
				newest = point;
			}
		}
		if (newest != null) {
			knownBeforeCreate = null;
			draft = false;
			if (list.items().contains(newest)) {
				list.select(newest);
			}
		}
	}

	private void updateButtons() {
		boolean editing = draft || list.selected() != null;
		if (save != null) {
			save.active = editing && name != null;
		}
		if (delete != null) {
			delete.active = editing;
			delete.setMessage(Component.translatable(draft ? "gui.spacecraft.gps_screen.cancel" : "gui.spacecraft.gps_screen.delete"));
		}
		if (copy != null) {
			copy.active = list.selected() != null && !draft;
		}
		if (shareButton != null) {
			shareButton.active = list.selected() != null && !draft;
		}
		if (hud != null) {
			hud.active = editing;
			hud.setLit(showOnHud && editing);
		}
		for (EditBox box : new EditBox[] {name, description, xBox, yBox, zBox}) {
			if (box != null) {
				box.setEditable(editing);
			}
		}
	}

	// --- Actions ---------------------------------------------------------------------------------------------------------------

	private void rememberPoints() {
		Set<UUID> known = new HashSet<>();
		ClientPersonalGps.state().points().forEach(point -> known.add(point.id()));
		knownBeforeCreate = known;
	}

	private void addHere() {
		rememberPoints();
		ClientPersonalGps.create(List.of(new GpsPointCreatePayload.Draft("", "", PALETTE[ClientPersonalGps.state().points().size() % PALETTE.length],
			true, GpsPointCreatePayload.Mode.HERE, 0.0, 0.0, 0.0)));
	}

	private void startDraft() {
		LocalPlayer player = minecraft == null ? null : minecraft.player;
		list.select(null);
		draft = true;
		filledFor = null;
		if (name != null && description != null && xBox != null && yBox != null && zBox != null && player != null) {
			name.setValue("");
			description.setValue("");
			xBox.setValue(number(player.getX()));
			yBox.setValue(number(ClientPersonalGps.playerShownY(player)));
			zBox.setValue(number(player.getZ()));
			color = GpsCoordinates.DEFAULT_COLOR;
			showOnHud = true;
			updateHudLabel();
			setFocused(name);
		}
		dirty = false;
	}

	private void paste() {
		if (minecraft == null) {
			return;
		}
		List<GpsCoordinates.Parsed> parsed = GpsCoordinates.parse(minecraft.keyboardHandler.getClipboard());
		if (parsed.isEmpty()) {
			ClientPersonalGps.notice(Component.translatable("gui.spacecraft.gps_screen.paste_none"), true);
			return;
		}
		List<GpsPointCreatePayload.Draft> drafts = new ArrayList<>();
		for (GpsCoordinates.Parsed point : parsed) {
			drafts.add(new GpsPointCreatePayload.Draft(point.name(), "", point.rgb(), true, GpsPointCreatePayload.Mode.COORDS, point.x(), point.y(),
				point.z()));
		}
		rememberPoints();
		ClientPersonalGps.create(drafts);
	}

	/** Coordonnées saisies, ou null si l'une n'est pas un nombre. */
	private double @Nullable [] typedCoordinates() {
		try {
			return new double[] {parse(xBox), parse(yBox), parse(zBox)};
		} catch (NumberFormatException invalid) {
			return null;
		}
	}

	private static double parse(@Nullable EditBox box) {
		if (box == null) {
			throw new NumberFormatException();
		}
		double value = Double.parseDouble(box.getValue().strip().replace(',', '.'));
		if (!Double.isFinite(value)) {
			throw new NumberFormatException();
		}
		return value;
	}

	private void save() {
		if (name == null || description == null) {
			return;
		}
		double[] typed = typedCoordinates();
		if (typed == null) {
			ClientPersonalGps.notice(Component.translatable("gui.spacecraft.gps_screen.invalid_coordinates"), true);
			return;
		}
		if (draft) {
			rememberPoints();
			ClientPersonalGps.create(List.of(new GpsPointCreatePayload.Draft(name.getValue(), description.getValue(), color, showOnHud,
				GpsPointCreatePayload.Mode.COORDS, typed[0], typed[1], typed[2])));
			dirty = false;
			return;
		}
		PersonalGps point = list.selected();
		if (point == null) {
			return;
		}
		boolean moved = Math.abs(typed[0] - point.position().x) > 0.005 || Math.abs(typed[1] - ClientPersonalGps.shownY(point)) > 0.005
			|| Math.abs(typed[2] - point.position().z) > 0.005;
		ClientPersonalGps.update(new GpsPointUpdatePayload(point.id(), name.getValue(), description.getValue(), color, showOnHud, moved, typed[0],
			typed[1], typed[2]));
		dirty = false;
	}

	private void deleteOrCancel() {
		if (draft) {
			draft = false;
			fill(null, true);
			return;
		}
		PersonalGps point = list.selected();
		if (point != null) {
			ClientPersonalGps.delete(List.of(point.id()));
			list.select(null);
		}
	}

	private void copy() {
		PersonalGps point = list.selected();
		if (point != null && minecraft != null) {
			String text = ClientPersonalGps.export(point);
			minecraft.keyboardHandler.setClipboard(text);
			ClientPersonalGps.notice(Component.translatable("gui.spacecraft.gps_screen.copied", text), false);
		}
	}

	/** Bascule l'affichage au HUD d'un point de la liste (clic sur sa pastille). */
	private void toggleHud(PersonalGps point) {
		ClientPersonalGps.update(new GpsPointUpdatePayload(point.id(), point.name(), point.description(), point.color(), !point.showOnHud(), false,
			0.0, 0.0, 0.0));
	}

	// --- Dessin ----------------------------------------------------------------------------------------------------------------

	@Override
	protected @Nullable Component headerInfo() {
		return Component.translatable("gui.spacecraft.gps_screen.count", ClientPersonalGps.state().points().size(), PersonalGpsData.MAX_POINTS);
	}

	@Override
	public void extractBackground(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
		super.extractBackground(graphics, mouseX, mouseY, partialTick);
		rule(graphics, left + PAD, top + TABS_Y + LogicUi.TAB_HEIGHT, left + panelWidth - PAD);
	}

	@Override
	public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
		super.extractRenderState(graphics, mouseX, mouseY, partialTick);
		if (showingReceived) {
			extractReceived(graphics, mouseX, mouseY);
			extractNotice(graphics, ClientPersonalGps.notice(), ClientPersonalGps.noticeRefusal(), mouseX, mouseY);
			return;
		}
		list.extract(graphics, mouseX, mouseY);
		if (list.items().isEmpty()) {
			list.extractEmpty(graphics, font, Component.translatable(ClientPersonalGps.state().points().isEmpty() ? "gui.spacecraft.gps_screen.empty"
				: "gui.spacecraft.gps_screen.no_match"));
		}
		int rightX = rightX();
		int rightWidth = rightWidth();
		PersonalGps point = list.selected();
		if (draft) {
			graphics.text(font, LogicUi.trim(font, Component.translatable("gui.spacecraft.gps_screen.new_point").getString(), rightWidth), rightX,
				top + HEADING_Y, LogicUi.AMBER, false);
		} else {
			label(graphics, Component.translatable(point != null ? "gui.spacecraft.gps_screen.editing" : "gui.spacecraft.gps_screen.pick"), rightX,
				top + HEADING_Y, rightWidth);
		}
		label(graphics, Component.translatable("gui.spacecraft.gps_screen.description"), rightX, top + DESCRIPTION_LABEL_Y, rightWidth);
		LocalPlayer player = minecraft == null ? null : minecraft.player;
		boolean space = point != null ? ClientPersonalGps.slice(point).isPresent() : player != null && ClientPersonalGps.inSpace(player);
		int coordWidth = (rightWidth - 8) / 3;
		label(graphics, Component.literal("X"), rightX, top + COORDS_LABEL_Y, coordWidth);
		label(graphics, Component.translatable(space ? "gui.spacecraft.gps_screen.y_global" : "gui.spacecraft.gps_screen.y"), rightX + coordWidth + 4,
			top + COORDS_LABEL_Y, coordWidth);
		label(graphics, Component.literal("Z"), rightX + 2 * (coordWidth + 4), top + COORDS_LABEL_Y, coordWidth);
		ResourceKey<Level> dimension = point != null ? point.dimension() : player != null ? player.level().dimension() : Level.OVERWORLD;
		if (point != null || draft) {
			label(graphics, dimensionLabel(dimension), rightX, top + DIMENSION_Y, rightWidth);
		}
		extractPalette(graphics, rightX, top + PALETTE_Y, mouseX, mouseY, point != null || draft);
		extractNotice(graphics, ClientPersonalGps.notice(), ClientPersonalGps.noticeRefusal(), mouseX, mouseY);
	}

	/** Sous-onglet « Reçus » : liste des partages et détail du partage choisi. */
	private void extractReceived(GuiGraphicsExtractor graphics, int mouseX, int mouseY) {
		shares.extract(graphics, mouseX, mouseY);
		if (shares.items().isEmpty()) {
			shares.extractEmpty(graphics, font, Component.translatable("gui.spacecraft.gps_screen.received_empty"));
		}
		PersonalGpsStatePayload.Share share = shares.selected();
		if (share == null) {
			return;
		}
		int x = rightX();
		int width = rightWidth();
		PersonalGps point = share.point();
		int y = top + HEADING_Y;
		graphics.fill(x, y, x + 6, y + 6, 0xFF000000 | point.color());
		LogicUi.text(graphics, font, point.name(), x + 10, y, width - 10, LogicUi.AMBER, false, mouseX, mouseY);
		y += 14;
		List<Line> lines = new ArrayList<>();
		lines.add(new Line(Component.translatable("gui.spacecraft.gps_screen.received_from", share.senderName()), LogicUi.TEXT));
		point.authorName().filter(author -> !author.equals(share.senderName()))
			.ifPresent(author -> lines.add(new Line(Component.translatable("gui.spacecraft.gps_screen.received_author", author), LogicUi.TEXT_DIM)));
		lines.add(new Line(Component.literal("X " + GpsCoordinates.number(point.position().x) + "   Y " + GpsCoordinates.number(ClientPersonalGps.shownY(point))
			+ "   Z " + GpsCoordinates.number(point.position().z)), LogicUi.CYAN));
		lines.add(new Line(dimensionLabel(point.dimension()), LogicUi.TEXT_DIM));
		lines.add(new Line(Component.translatable("gui.spacecraft.gps_screen.received_expires", Math.max(1, share.minutesLeft() / 60)), LogicUi.TEXT_DIM));
		if (!point.description().isEmpty()) {
			lines.add(new Line(Component.literal(point.description()), LogicUi.TEXT));
		}
		double distance = ClientPersonalGps.distance(point);
		if (!Double.isNaN(distance)) {
			lines.add(new Line(Component.translatable("gui.spacecraft.gps_screen.received_distance", GpsHudElement.formatDistance(distance)), LogicUi.CYAN));
		}
		for (Line line : lines) {
			LogicUi.text(graphics, font, line.text().getString(), x, y, width, line.color(), false, mouseX, mouseY);
			y += 11;
		}
	}

	/** Ligne du détail d'un point reçu, et sa couleur. */
	private record Line(Component text, int color) {
	}

	private void paintShare(GuiGraphicsExtractor graphics, PersonalGpsStatePayload.Share share, int x, int y, int width, boolean selected,
		boolean hovered, int mouseX, int mouseY) {
		graphics.fill(x + 1, y + 1, x + 7, y + 7, 0xFF000000 | share.point().color());
		String from = LogicUi.trim(font, share.senderName(), width / 2);
		int fromWidth = font.width(from);
		LogicUi.text(graphics, font, share.point().name(), x + 10, y, width - fromWidth - 14, LogicUi.TEXT, selected, mouseX, mouseY);
		graphics.text(font, from, x + width - fromWidth, y, RowList.ink(LogicUi.TEXT_DIM, selected), selected);
	}

	/** Palette : cadre sombre, éclairé au survol ; la couleur choisie est cerclée d'ambre ; éteinte sans point à modifier. */
	private void extractPalette(GuiGraphicsExtractor graphics, int x, int y, int mouseX, int mouseY, boolean enabled) {
		int chosenX = -1;
		int chosenY = -1;
		for (int i = 0; i < PALETTE.length; i++) {
			int sx = x + (i % 8) * (SWATCH + 1);
			int sy = y + (i / 8) * (SWATCH + 1);
			boolean hovered = enabled && LogicUi.inside(sx, sy, SWATCH, SWATCH, mouseX, mouseY);
			graphics.fill(sx - 1, sy - 1, sx + SWATCH + 1, sy + SWATCH + 1, hovered ? LogicUi.EDGE_LIGHT : LogicUi.EDGE_DARK);
			graphics.fill(sx, sy, sx + SWATCH, sy + SWATCH, (enabled ? 0xFF000000 : 0x50000000) | PALETTE[i]);
			if (enabled && PALETTE[i] == color) {
				chosenX = sx;
				chosenY = sy;
			}
		}
		if (chosenX >= 0) {
			// Cadre ambre de deux pixels, par-dessus les voisines.
			graphics.fill(chosenX - 2, chosenY - 2, chosenX + SWATCH + 2, chosenY, LogicUi.AMBER);
			graphics.fill(chosenX - 2, chosenY + SWATCH, chosenX + SWATCH + 2, chosenY + SWATCH + 2, LogicUi.AMBER);
			graphics.fill(chosenX - 2, chosenY, chosenX, chosenY + SWATCH, LogicUi.AMBER);
			graphics.fill(chosenX + SWATCH, chosenY, chosenX + SWATCH + 2, chosenY + SWATCH, LogicUi.AMBER);
			graphics.fill(chosenX, chosenY, chosenX + SWATCH, chosenY + SWATCH, LogicUi.EDGE_DARK);
			graphics.fill(chosenX + 1, chosenY + 1, chosenX + SWATCH - 1, chosenY + SWATCH - 1, 0xFF000000 | color);
		}
	}

	/** Couleur de la palette sous la souris, ou −1. */
	private int swatchAt(double mouseX, double mouseY) {
		int x = rightX();
		int y = top + PALETTE_Y;
		for (int i = 0; i < PALETTE.length; i++) {
			int sx = x + (i % 8) * (SWATCH + 1);
			int sy = y + (i / 8) * (SWATCH + 1);
			if (mouseX >= sx && mouseX < sx + SWATCH && mouseY >= sy && mouseY < sy + SWATCH) {
				return i;
			}
		}
		return -1;
	}

	static Component dimensionLabel(ResourceKey<Level> dimension) {
		OptionalInt slice = SpaceSliceLevels.indexOf(dimension);
		if (slice.isPresent()) {
			return Component.translatable("gui.spacecraft.gps_screen.dimension", Component.translatable("gui.spacecraft.gps_screen.dimension.space"));
		}
		Component name = dimension == Level.OVERWORLD ? Component.translatable("gui.spacecraft.gps_screen.dimension.overworld")
			: dimension == Level.NETHER ? Component.translatable("gui.spacecraft.gps_screen.dimension.nether")
			: dimension == Level.END ? Component.translatable("gui.spacecraft.gps_screen.dimension.end")
			: Component.literal(dimension.identifier().toString());
		return Component.translatable("gui.spacecraft.gps_screen.dimension", name);
	}

	/**
	 * Ligne d'un point : pastille de sa couleur (pleine : affiché au HUD ; creuse : masqué ; infobulle, et un clic bascule), nom
	 * (gris s'il est masqué), distance en cyan (« — » dans une autre dimension).
	 */
	private void paintPoint(GuiGraphicsExtractor graphics, PersonalGps point, int x, int y, int width, boolean selected, boolean hovered,
		int mouseX, int mouseY) {
		int dot = 0xFF000000 | point.color();
		if (point.showOnHud()) {
			graphics.fill(x + 1, y + 1, x + 7, y + 7, dot);
		} else {
			graphics.fill(x + 1, y + 1, x + 7, y + 2, dot);
			graphics.fill(x + 1, y + 6, x + 7, y + 7, dot);
			graphics.fill(x + 1, y + 2, x + 2, y + 6, dot);
			graphics.fill(x + 6, y + 2, x + 7, y + 6, dot);
		}
		double distance = ClientPersonalGps.distance(point);
		String right = Double.isNaN(distance) ? "—" : GpsHudElement.formatDistance(distance);
		int rightWidth = font.width(right);
		LogicUi.text(graphics, font, point.name(), x + 10, y, width - rightWidth - 14, RowList.ink(point.showOnHud() ? LogicUi.TEXT : LogicUi.TEXT_DIM,
			selected), selected, mouseX, mouseY);
		graphics.text(font, right, x + width - rightWidth, y, RowList.ink(Double.isNaN(distance) ? LogicUi.TEXT_DIM : LogicUi.CYAN, selected), selected);
		if (hovered && mouseX < x + 8) {
			graphics.setTooltipForNextFrame(font, Component.translatable(point.showOnHud() ? "gui.spacecraft.gps_screen.hud_dot_shown"
				: "gui.spacecraft.gps_screen.hud_dot_hidden"), mouseX, mouseY);
		}
	}

	// --- Entrées ---------------------------------------------------------------------------------------------------------------

	@Override
	public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
		if (super.mouseClicked(event, doubleClick)) {
			return true;
		}
		if (event.button() != 0) {
			return false;
		}
		if (showingReceived) {
			return shares.mouseClicked(event.x(), event.y());
		}
		int swatch = swatchAt(event.x(), event.y());
		if (swatch >= 0 && (draft || list.selected() != null)) {
			color = PALETTE[swatch];
			dirty = true;
			return true;
		}
		PersonalGps clicked = list.at(event.x(), event.y());
		if (clicked != null && event.x() < list.x() + 10) {
			toggleHud(clicked);
			return true;
		}
		if (list.mouseClicked(event.x(), event.y())) {
			draft = false;
			knownBeforeCreate = null;
			fill(list.selected(), true);
			setFocused(null);
			return true;
		}
		return false;
	}

	@Override
	public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
		RowList<?> scrolled = showingReceived ? shares : list;
		return scrolled.mouseScrolled(mouseX, mouseY, scrollY) || super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
	}

	@Override
	public boolean keyPressed(KeyEvent event) {
		if (event.isConfirmation() && getFocused() instanceof EditBox box && box != filter && save != null && save.active) {
			save.onPress(event);
			return true;
		}
		return super.keyPressed(event);
	}

	// --- Tests client ----------------------------------------------------------------------------------------------------------

	/** Bouton de clé {@code gui.spacecraft.gps_screen.<key>} (tests client : vrais clics), ou null. */
	public @Nullable Button button(String key) {
		String full = "gui.spacecraft.gps_screen." + key;
		for (Button button : buttons) {
			if (button.getMessage().getContents() instanceof TranslatableContents contents && contents.getKey().equals(full)) {
				return button;
			}
		}
		return null;
	}

	/** Boutons et sous-onglets de l'écran (tests client : libellés qui tiennent). */
	public List<Button> buttons() {
		return List.copyOf(buttons);
	}

	/** Liste des reçus (tests client). */
	public RowList<PersonalGpsStatePayload.Share> shareList() {
		return shares;
	}

	/** Liste des points (tests client). */
	public RowList<PersonalGps> pointList() {
		return list;
	}

	/** Champ du nom (tests client). */
	public @Nullable EditBox nameBox() {
		return name;
	}
}
