package com.spacecraft.client.projection;

import com.spacecraft.blueprint.BlueprintFileNames;
import com.spacecraft.blueprint.BlueprintIndex;
import com.spacecraft.blueprint.BlueprintInfo;
import com.spacecraft.blueprint.BlueprintItem;
import com.spacecraft.blueprint.BlueprintLibrary;
import com.spacecraft.client.logic.LogicButton;
import com.spacecraft.client.logic.LogicConfirmScreen;
import com.spacecraft.client.logic.LogicUi;
import com.spacecraft.client.tabs.RowList;
import com.spacecraft.network.payload.BlueprintUploadPayload;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;
import org.jspecify.annotations.Nullable;

/**
 * Écran « Bibliothèque » des plans du PC (bibliothèque côté client, 2026-12-05, D1-A) : sur un serveur distant, un plan vierge
 * cliqué dans le vide (ou {@code /blueprint}) l'ouvre. Liste du dossier {@code blueprints/} avec un champ de recherche ; boutons
 * « Envoyer » (le plan choisi part vers le plan vierge tenu, {@link ClientBlueprintLibrary#upload}), « Infos » (détail du plan à
 * la place de la liste), « Supprimer » (après confirmation), « Dossier » (explorateur de fichiers) et « Actualiser » (relecture du
 * dossier). Pendant l'envoi, « Envoi… », puis l'écran se ferme : le résultat arrive par la barre d'action et l'inventaire. Panneau
 * au style du terminal de grille ({@link LogicUi}), comme l'écran GPS.
 */
public final class BlueprintLibraryScreen extends Screen {
	private static final int WIDTH = 260;
	private static final int PAD = 8;
	private static final int SEARCH_Y = 22;
	private static final int LIST_Y = 38;
	private static final int ROWS = 10;
	private static final int BUTTON_HEIGHT = 12;
	private static final int GAP = 6;

	private final BlueprintUploadPayload.Target target;
	private final RowList<BlueprintIndex.Entry> plans = new RowList<>(BlueprintIndex.Entry::id, this::paintPlan);
	private @Nullable EditBox search;
	private @Nullable Button send;
	private @Nullable Button info;
	private @Nullable Button delete;
	private int left;
	private int top;
	private int panelHeight;
	private boolean showInfo;
	private boolean sending;
	private boolean reading = true;
	private boolean opened;
	/** Échec de la dernière suppression, montré sous la liste jusqu'à l'action suivante. */
	private @Nullable Component failure;

	public BlueprintLibraryScreen(BlueprintUploadPayload.Target target) {
		super(Component.translatable("gui.spacecraft.blueprint_library.title"));
		this.target = target;
	}

	private BlueprintLibrary library() {
		return ClientBlueprintLibrary.library(minecraft);
	}

	@Override
	protected void init() {
		panelHeight = LIST_Y + ROWS * RowList.ROW + 4 + 20 + 4 + BUTTON_HEIGHT + GAP + BUTTON_HEIGHT + 10;
		left = (width - WIDTH) / 2;
		top = (height - panelHeight) / 2;
		int inner = WIDTH - 2 * PAD;
		String query = search != null ? search.getValue() : "";
		search = new EditBox(font, left + PAD, top + SEARCH_Y, inner, BUTTON_HEIGHT, Component.translatable("gui.spacecraft.blueprint_library.search"));
		search.setHint(Component.translatable("gui.spacecraft.blueprint_library.search"));
		search.setMaxLength(64);
		search.setValue(query);
		search.setResponder(text -> refreshList());
		addRenderableWidget(search);
		plans.place(left + PAD, top + LIST_Y, inner, ROWS * RowList.ROW);

		int rowA = top + panelHeight - 10 - BUTTON_HEIGHT - GAP - BUTTON_HEIGHT;
		int rowB = rowA + BUTTON_HEIGHT + GAP;
		int infoWidth = 70;
		send = addRenderableWidget(LogicButton.button(left + PAD, rowA, inner - infoWidth - GAP, BUTTON_HEIGHT,
			Component.translatable("gui.spacecraft.blueprint_library.send"), b -> send()));
		info = addRenderableWidget(LogicButton.button(left + PAD + inner - infoWidth, rowA, infoWidth, BUTTON_HEIGHT,
			Component.translatable("gui.spacecraft.blueprint_library.info"), b -> showInfo = !showInfo));
		int third = (inner - 2 * GAP) / 3;
		delete = addRenderableWidget(LogicButton.button(left + PAD, rowB, third, BUTTON_HEIGHT, Component.translatable("gui.spacecraft.blueprint_library.delete"),
			b -> confirmDelete()));
		addRenderableWidget(LogicButton.button(left + PAD + third + GAP, rowB, third, BUTTON_HEIGHT,
			Component.translatable("gui.spacecraft.blueprint_library.folder"), b -> ClientBlueprintLibrary.openFolder()));
		addRenderableWidget(LogicButton.button(left + PAD + 2 * (third + GAP), rowB, inner - 2 * (third + GAP), BUTTON_HEIGHT,
			Component.translatable("gui.spacecraft.blueprint_library.refresh"), b -> reload()));
		refreshList();
		if (!opened) {
			opened = true;
			reload();
		}
	}

	/** Relit le dossier (hors du fil de rendu), puis la liste. */
	private void reload() {
		reading = true;
		failure = null;
		library().refreshAsync().handle((report, error) -> {
			reading = false;
			refreshList();
			return null;
		});
	}

	/** Liste des plans du dossier qui répondent à la recherche (nom du plan ou du fichier), du plus récent au plus ancien. */
	private void refreshList() {
		String query = search == null ? "" : BlueprintFileNames.key(search.getValue().strip());
		List<BlueprintIndex.Entry> shown = new ArrayList<>();
		for (BlueprintIndex.Entry entry : library().entries()) {
			if (query.isEmpty() || BlueprintFileNames.key(entry.info().name()).contains(query) || BlueprintFileNames.key(entry.stem()).contains(query)) {
				shown.add(entry);
			}
		}
		plans.setItems(shown);
		if (plans.selected() == null && !shown.isEmpty()) {
			plans.select(shown.getFirst());
		}
	}

	/** La cible attend encore un plan : plan vierge dans la main (l'écran du projecteur a son propre panneau). */
	private boolean targetReady() {
		return !(target instanceof BlueprintUploadPayload.Target.Hand hand) || minecraft.player != null
			&& BlueprintItem.isBlank(minecraft.player.getItemInHand(hand.hand()));
	}

	private void send() {
		BlueprintIndex.Entry entry = plans.selected();
		if (entry == null || sending || !targetReady()) {
			return;
		}
		sending = true;
		failure = null;
		ClientBlueprintLibrary.upload(minecraft, target, entry.id()).thenAccept(sent -> {
			sending = false;
			if (sent && minecraft.gui.screen() == this) {
				onClose();
			}
		});
	}

	/** Supprime le plan choisi et ses copies (fichiers du même plan), après confirmation ; un échec s'affiche sous la liste. */
	private void confirmDelete() {
		BlueprintIndex.Entry entry = plans.selected();
		if (entry == null) {
			return;
		}
		failure = null;
		int copies = library().duplicatesOf(entry.id()).size();
		Component message = copies == 0
			? Component.translatable("gui.spacecraft.blueprint_library.delete_message", entry.info().name(), entry.fileName())
			: Component.translatable("gui.spacecraft.blueprint_library.delete_message_copies", entry.info().name(), entry.fileName(), copies);
		minecraft.gui.setScreen(new LogicConfirmScreen(confirmed -> {
			if (confirmed && !library().delete(entry.id())) {
				failure = Component.translatable("command.spacecraft.blueprint.delete.failed", entry.fileName());
			}
			minecraft.gui.setScreen(this);
		}, Component.translatable("gui.spacecraft.blueprint_library.delete_title"), message));
	}

	@Override
	public void tick() {
		BlueprintIndex.Entry selected = plans.selected();
		if (send != null) {
			send.active = selected != null && !sending && !ClientBlueprintLibrary.uploading() && targetReady();
		}
		if (info != null) {
			info.active = selected != null;
		}
		if (delete != null) {
			delete.active = selected != null && !sending;
		}
	}

	@Override
	public void extractBackground(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
		super.extractBackground(graphics, mouseX, mouseY, partialTick);
		LogicUi.panel(graphics, left, top, WIDTH, panelHeight);
		LogicUi.header(graphics, left, top, WIDTH);
		String count = Component.translatable("gui.spacecraft.blueprint_library.count", library().index().size()).getString();
		int countWidth = font.width(count);
		graphics.text(font, LogicUi.trim(font, title.getString(), WIDTH - 3 * PAD - countWidth), left + PAD, top + 6, LogicUi.AMBER, false);
		graphics.text(font, count, left + WIDTH - PAD - countWidth, top + 6, LogicUi.TEXT_DIM, false);
	}

	@Override
	public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
		super.extractRenderState(graphics, mouseX, mouseY, partialTick);
		BlueprintIndex.Entry selected = plans.selected();
		if (showInfo && selected != null) {
			extractDetails(graphics, selected);
		} else {
			plans.extract(graphics, mouseX, mouseY);
			if (plans.items().isEmpty()) {
				plans.extractEmptyWrapped(graphics, font, Component.translatable(reading ? "gui.spacecraft.blueprint_library.reading"
					: search != null && !search.getValue().isBlank() ? "gui.spacecraft.blueprint_library.no_match" : "gui.spacecraft.blueprint_library.empty"));
			}
		}
		int statusY = top + LIST_Y + ROWS * RowList.ROW + 5;
		int inner = WIDTH - 2 * PAD;
		if (sending || ClientBlueprintLibrary.uploading()) {
			graphics.text(font, Component.translatable("gui.spacecraft.blueprint_library.sending").getString(), left + PAD, statusY, LogicUi.AMBER, false);
		} else if (failure != null) {
			LogicUi.text(graphics, font, failure.getString(), left + PAD, statusY, inner, LogicUi.BAD, false, mouseX, mouseY);
		} else if (!targetReady()) {
			graphics.text(font, LogicUi.trim(font, Component.translatable("gui.spacecraft.blueprint_library.no_blank").getString(), inner), left + PAD,
				statusY, LogicUi.BAD, false);
		} else if (selected != null) {
			BlueprintInfo planInfo = selected.info();
			LogicUi.text(graphics, font, selected.fileName(), left + PAD, statusY, inner, LogicUi.TEXT, false, mouseX, mouseY);
			String line = Component.translatable("gui.spacecraft.blueprint_library.summary", planInfo.blocks(),
				ClientBlueprintCommands.author(planInfo), ClientBlueprintCommands.date(planInfo)).getString();
			LogicUi.text(graphics, font, line, left + PAD, statusY + 10, inner, LogicUi.TEXT_DIM, false, mouseX, mouseY);
		}
	}

	/** Détail du plan choisi, à la place de la liste. */
	private void extractDetails(GuiGraphicsExtractor graphics, BlueprintIndex.Entry entry) {
		int x = plans.x();
		int y = plans.y();
		LogicUi.well(graphics, x, y, plans.width(), plans.height());
		String[] lines = ClientBlueprintCommands.details(entry).getString().split("\n");
		for (int i = 0; i < lines.length && (i + 1) * 11 <= plans.height(); i++) {
			graphics.text(font, LogicUi.trim(font, lines[i], plans.width() - 8), x + 4, y + 3 + i * 11, i == 0 ? LogicUi.AMBER : LogicUi.TEXT, false);
		}
	}

	/** Ligne : nom du plan, et son nombre de blocs à droite. */
	private void paintPlan(GuiGraphicsExtractor graphics, BlueprintIndex.Entry entry, int x, int y, int width, boolean selected, boolean hovered,
		int mouseX, int mouseY) {
		String blocks = Component.translatable("gui.spacecraft.projector.blocks", entry.info().blocks()).getString();
		int blocksWidth = font.width(blocks);
		LogicUi.text(graphics, font, entry.info().name(), x + 1, y, width - blocksWidth - 8, RowList.ink(LogicUi.TEXT, selected), false, mouseX, mouseY);
		graphics.text(font, blocks, x + width - blocksWidth, y, RowList.ink(LogicUi.TEXT_DIM, selected), false);
	}

	@Override
	public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
		if (super.mouseClicked(event, doubleClick)) {
			return true;
		}
		if (event.button() == 0 && !showInfo && plans.mouseClicked(event.x(), event.y())) {
			if (doubleClick) {
				send();
			}
			return true;
		}
		return false;
	}

	@Override
	public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
		return plans.mouseScrolled(mouseX, mouseY, scrollY) || super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
	}

	@Override
	public boolean keyPressed(KeyEvent event) {
		if (event.isConfirmation() && send != null && send.active) {
			send();
			return true;
		}
		return super.keyPressed(event);
	}

	@Override
	public boolean isPauseScreen() {
		return false;
	}

	/** Fond du jeu assombri sans flou, comme l'écran GPS. */
	@Override
	public boolean isInGameUi() {
		return true;
	}

	/** Liste des plans (tests client). */
	public RowList<BlueprintIndex.Entry> planList() {
		return plans;
	}

	/** Bouton « Envoyer » (tests client). */
	public @Nullable Button sendButton() {
		return send;
	}

	/** Champ de recherche (tests client). */
	public @Nullable EditBox searchBox() {
		return search;
	}

	/** Relecture du dossier en cours (tests client). */
	public boolean reading() {
		return reading;
	}
}
