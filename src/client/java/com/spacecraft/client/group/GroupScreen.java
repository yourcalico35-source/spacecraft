package com.spacecraft.client.group;

import com.spacecraft.client.input.ModKeyMappings;
import com.spacecraft.client.logic.LogicButton;
import com.spacecraft.client.logic.LogicConfirmScreen;
import com.spacecraft.client.logic.LogicUi;
import com.spacecraft.client.tabs.InventoryTabs;
import com.spacecraft.client.tabs.RowList;
import com.spacecraft.client.tabs.TabbedScreen;
import com.spacecraft.group.GroupRules;
import com.spacecraft.network.payload.GroupActionPayload;
import com.spacecraft.network.payload.GroupStatePayload;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.multiplayer.PlayerInfo;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.util.FormattedCharSequence;
import org.jspecify.annotations.Nullable;

/**
 * Onglet « Groupe » de l'inventaire (docs/SOCIAL_DESIGN.md §2) : créer un groupe, accepter ou refuser une invitation, voir
 * les membres et leur connexion ; le chef invite (pseudo saisi ou joueur en ligne choisi), exclut, bannit, nomme un autre
 * chef, annule une invitation, lève un bannissement ; chacun peut quitter, le chef dissoudre (avec confirmation,
 * {@link LogicConfirmScreen}). Un joueur d'une équipe {@code /team} d'opérateur la voit en lecture seule. Tout part au serveur
 * ({@link ClientGroup#send}), qui renvoie l'état ; l'avis de la dernière action s'affiche en bas du panneau.
 *
 * <p>Style du terminal de grille ({@link TabbedScreen}) : nombre de membres à droite du bandeau ; sous lui, le nom du groupe en
 * ambre et son chef, « Quitter » et « Dissoudre » à droite, puis un filet ; membres à pastille verte (en ligne) ou grise,
 * étoile ambre du chef ; colonne droite du chef à trois sous-onglets (Inviter, Attente, Bannis) ; durées restantes en cyan.
 */
public final class GroupScreen extends TabbedScreen {
	/** Rangée du nom du groupe et des boutons Quitter / Dissoudre, puis son filet (relatifs au haut du panneau). */
	private static final int INFO_Y = TABS_Y;
	private static final int INFO_RULE_Y = INFO_Y + 15;
	/** Libellés de colonnes et sous-onglets du chef, puis haut des listes. */
	private static final int COLUMNS_Y = INFO_RULE_Y + 4;
	private static final int LISTS_Y = COLUMNS_Y + 16;
	private static final int COLUMN_GAP = 10;
	private static final int LEAVE_WIDTH = 62;

	private enum Mode {
		LOADING, NONE, OPERATOR, GROUP
	}

	/** Colonne de droite du chef. */
	public enum Side {
		INVITE, SENT, BANNED
	}

	/** Joueur en ligne qu'on peut inviter. */
	public record Candidate(UUID id, String name) {
	}

	private Mode mode = Mode.LOADING;
	/** Disposition bâtie pour le chef (boutons de gestion) ou pour un membre : refaite si le chef change. */
	private boolean builtAsLeader;
	private Side side = Side.INVITE;
	private int seenRevision = -1;
	private final List<Button> buttons = new ArrayList<>();
	private @Nullable EditBox nameBox;
	private @Nullable EditBox inviteBox;
	private final RowList<GroupStatePayload.Received> received = new RowList<>(GroupStatePayload.Received::groupId, this::paintReceived);
	private final RowList<GroupStatePayload.Member> members = new RowList<>(GroupStatePayload.Member::id, this::paintMember);
	private final RowList<Candidate> candidates = new RowList<>(Candidate::id, this::paintCandidate);
	private final RowList<GroupStatePayload.Sent> sent = new RowList<>(GroupStatePayload.Sent::target, this::paintSent);
	private final RowList<GroupStatePayload.Banned> banned = new RowList<>(GroupStatePayload.Banned::id, this::paintBanned);
	private final RowList<String> teamPlayers = new RowList<>(name -> name, this::paintName);
	private @Nullable Button create;
	private @Nullable Button accept;
	private @Nullable Button decline;
	private @Nullable Button kick;
	private @Nullable Button ban;
	private @Nullable Button promote;
	private @Nullable Button invite;
	private @Nullable Button cancel;
	private @Nullable Button unban;
	/** Boutons de la rangée du nom (Quitter, Dissoudre) : largeur réservée à droite du nom. */
	private int infoButtonsWidth;

	public GroupScreen() {
		super(InventoryTabs.Tab.GROUP, Component.translatable("gui.spacecraft.group_screen.title"));
	}

	@Override
	protected KeyMapping shortcut() {
		return ModKeyMappings.GROUP_SCREEN;
	}

	private static Mode modeOf(GroupStatePayload state) {
		if (!ClientGroup.received()) {
			return Mode.LOADING;
		}
		if (state.group().isPresent()) {
			return Mode.GROUP;
		}
		return state.operatorTeam().isPresent() ? Mode.OPERATOR : Mode.NONE;
	}

	/** Écran ouvert : état frais demandé au serveur (une fois par ouverture, pas à chaque reconstruction). */
	@Override
	public void added() {
		super.added();
		ClientGroup.send(GroupActionPayload.Action.REFRESH);
	}

	@Override
	protected void initContents() {
		buttons.clear();
		create = accept = decline = kick = ban = promote = invite = cancel = unban = null;
		nameBox = inviteBox = null;
		infoButtonsWidth = 0;
		GroupStatePayload state = ClientGroup.state();
		mode = modeOf(state);
		builtAsLeader = ClientGroup.leader();
		int rowB = bottomRow();
		int full = panelWidth - 2 * PAD;
		switch (mode) {
			case NONE -> {
				int boxY = top + INFO_Y + 26;
				nameBox = new EditBox(font, left + PAD, boxY, full - 72, ROW_H, Component.translatable("gui.spacecraft.group_screen.name_hint"));
				nameBox.setMaxLength(GroupRules.NAME_MAX * 2);
				nameBox.setHint(Component.translatable("gui.spacecraft.group_screen.name_hint"));
				addRenderableWidget(nameBox);
				create = button("create", left + panelWidth - PAD - 64, boxY, 64, () -> {
					if (nameBox != null && !nameBox.getValue().isBlank()) {
						ClientGroup.send(GroupActionPayload.Action.CREATE, nameBox.getValue());
					}
				});
				int listY = boxY + 30;
				received.place(left + PAD, listY, full, RowList.fit(rowB - 5 - listY));
				int half = (full - 4) / 2;
				accept = button("accept", left + PAD, rowB, half, () -> answer(true));
				decline = button("decline", left + PAD + half + 4, rowB, full - half - 4, () -> answer(false));
			}
			case OPERATOR -> teamPlayers.place(left + PAD, top + INFO_Y + 26, full, RowList.fit(top + panelHeight - 18 - (top + INFO_Y + 26)));
			case GROUP -> initGroup(state, rowB);
			case LOADING -> {
			}
		}
		seenRevision = -1;
		refreshLists();
	}

	private void initGroup(GroupStatePayload state, int rowB) {
		boolean leader = ClientGroup.leader();
		int columnWidth = (panelWidth - 2 * PAD - COLUMN_GAP) / 2;
		int listTop = top + LISTS_Y;
		int listHeight = RowList.fit(rowB - 5 - listTop);
		int leftColumn = left + PAD;
		int rightColumn = leftColumn + columnWidth + COLUMN_GAP;
		int full = panelWidth - 2 * PAD;
		int right = left + panelWidth - PAD;
		button("leave", right - LEAVE_WIDTH, top + INFO_Y, LEAVE_WIDTH, this::confirmLeave);
		infoButtonsWidth = LEAVE_WIDTH + 6;
		if (!leader) {
			members.place(leftColumn, listTop, full, RowList.fit(top + panelHeight - 18 - listTop));
			return;
		}
		button("dissolve", right - 2 * LEAVE_WIDTH - 5, top + INFO_Y, LEAVE_WIDTH, this::confirmDissolve);
		infoButtonsWidth += LEAVE_WIDTH + 5;
		members.place(leftColumn, listTop, columnWidth, listHeight);
		int third = (columnWidth - 8) / 3;
		kick = button("kick", leftColumn, rowB, third, () -> onMember(GroupActionPayload.Action.KICK));
		ban = button("ban", leftColumn + third + 4, rowB, third, () -> onMember(GroupActionPayload.Action.BAN));
		promote = button("promote", leftColumn + 2 * (third + 4), rowB, columnWidth - 2 * (third + 4), () -> onMember(GroupActionPayload.Action.PROMOTE));
		int tab = (columnWidth - 4) / 3;
		for (Side choice : Side.values()) {
			int x = rightColumn + choice.ordinal() * (tab + 2);
			LogicButton sideTab = LogicButton.tab(x, top + COLUMNS_Y, choice == Side.BANNED ? columnWidth - 2 * (tab + 2) : tab, sideLabel(choice),
				choice == side, b -> {
					side = choice;
					rebuildWidgets();
				});
			addRenderableWidget(sideTab);
			buttons.add(sideTab);
		}
		switch (side) {
			case INVITE -> {
				inviteBox = new EditBox(font, rightColumn, listTop, columnWidth - 54, ROW_H, Component.translatable("gui.spacecraft.group_screen.invite_hint"));
				inviteBox.setMaxLength(16);
				inviteBox.setHint(Component.translatable("gui.spacecraft.group_screen.invite_hint"));
				addRenderableWidget(inviteBox);
				invite = button("invite", rightColumn + columnWidth - 50, listTop, 50, this::invite);
				int candidatesY = listTop + 26;
				candidates.place(rightColumn, candidatesY, columnWidth, RowList.fit(rowB - 5 - candidatesY));
			}
			case SENT -> {
				sent.place(rightColumn, listTop, columnWidth, listHeight);
				cancel = button("cancel", rightColumn, rowB, columnWidth, () -> {
					GroupStatePayload.Sent chosen = sent.selected();
					if (chosen != null) {
						ClientGroup.send(GroupActionPayload.Action.CANCEL_INVITE, chosen.target());
					}
				});
			}
			case BANNED -> {
				banned.place(rightColumn, listTop, columnWidth, listHeight);
				unban = button("unban", rightColumn, rowB, columnWidth, () -> {
					GroupStatePayload.Banned chosen = banned.selected();
					if (chosen != null) {
						ClientGroup.send(GroupActionPayload.Action.UNBAN, chosen.id());
					}
				});
			}
		}
	}

	private Button button(String key, int x, int y, int width, Runnable action) {
		Button button = addButton(x, y, width, Component.translatable("gui.spacecraft.group_screen." + key), action);
		buttons.add(button);
		return button;
	}

	private static Component sideLabel(Side side) {
		return Component.translatable("gui.spacecraft.group_screen.side_" + side.name().toLowerCase(Locale.ROOT));
	}

	// --- Actions -----------------------------------------------------------------------------------------------------------

	private void answer(boolean yes) {
		GroupStatePayload.Received chosen = received.selected();
		if (chosen != null) {
			ClientGroup.send(yes ? GroupActionPayload.Action.ACCEPT : GroupActionPayload.Action.DECLINE, chosen.groupId());
		}
	}

	private void onMember(GroupActionPayload.Action action) {
		GroupStatePayload.Member chosen = members.selected();
		if (chosen != null) {
			ClientGroup.send(action, chosen.id());
		}
	}

	private void invite() {
		if (inviteBox == null) {
			return;
		}
		String text = inviteBox.getValue().strip();
		Candidate chosen = candidates.selected();
		if (chosen != null && (text.isEmpty() || text.equalsIgnoreCase(chosen.name()))) {
			ClientGroup.send(GroupActionPayload.Action.INVITE, chosen.id());
		} else if (!text.isEmpty()) {
			ClientGroup.send(GroupActionPayload.Action.INVITE, text);
		}
		inviteBox.setValue("");
		candidates.select(null);
	}

	private void confirmLeave() {
		GroupStatePayload.GroupView group = ClientGroup.state().group().orElse(null);
		if (group == null || minecraft == null) {
			return;
		}
		boolean handOver = ClientGroup.leader() && group.members().size() > 1;
		minecraft.gui.setScreen(new LogicConfirmScreen(yes -> {
			if (yes) {
				ClientGroup.send(GroupActionPayload.Action.LEAVE);
			}
			minecraft.gui.setScreen(new GroupScreen());
		}, Component.translatable("gui.spacecraft.group_screen.confirm_leave_title"),
			Component.translatable(handOver ? "gui.spacecraft.group_screen.confirm_leave_leader" : "gui.spacecraft.group_screen.confirm_leave", group.name())));
	}

	private void confirmDissolve() {
		GroupStatePayload.GroupView group = ClientGroup.state().group().orElse(null);
		if (group == null || minecraft == null) {
			return;
		}
		minecraft.gui.setScreen(new LogicConfirmScreen(yes -> {
			if (yes) {
				ClientGroup.send(GroupActionPayload.Action.DISSOLVE);
			}
			minecraft.gui.setScreen(new GroupScreen());
		}, Component.translatable("gui.spacecraft.group_screen.confirm_dissolve_title"),
			Component.translatable("gui.spacecraft.group_screen.confirm_dissolve", group.name())));
	}

	// --- État ----------------------------------------------------------------------------------------------------------------

	@Override
	public void tick() {
		super.tick();
		GroupStatePayload state = ClientGroup.state();
		if (modeOf(state) != mode || ClientGroup.leader() != builtAsLeader) {
			rebuildWidgets();
			return;
		}
		if (ClientGroup.revision() != seenRevision) {
			refreshLists();
		}
		updateButtons();
	}

	private void refreshLists() {
		seenRevision = ClientGroup.revision();
		GroupStatePayload state = ClientGroup.state();
		received.setItems(state.received());
		teamPlayers.setItems(state.operatorTeam().map(GroupStatePayload.OperatorTeam::players).orElse(List.of()));
		state.group().ifPresent(group -> {
			members.setItems(group.members());
			sent.setItems(group.sent());
			banned.setItems(group.banned());
			Set<UUID> excluded = new HashSet<>();
			group.members().forEach(member -> excluded.add(member.id()));
			group.sent().forEach(invitation -> excluded.add(invitation.target()));
			group.banned().forEach(ban -> excluded.add(ban.id()));
			List<Candidate> online = new ArrayList<>();
			if (minecraft != null && minecraft.getConnection() != null) {
				for (PlayerInfo info : minecraft.getConnection().getOnlinePlayers()) {
					if (!excluded.contains(info.getProfile().id())) {
						online.add(new Candidate(info.getProfile().id(), info.getProfile().name()));
					}
				}
			}
			online.sort(Comparator.comparing(Candidate::name, String.CASE_INSENSITIVE_ORDER));
			candidates.setItems(online);
		});
		if (received.selected() == null && !received.items().isEmpty()) {
			received.select(received.items().getFirst());
		}
	}

	private void updateButtons() {
		boolean typed = nameBox != null && GroupRules.cleanName(nameBox.getValue()) != null;
		if (create != null) {
			create.active = typed;
		}
		boolean invitation = received.selected() != null;
		if (accept != null) {
			accept.active = invitation;
		}
		if (decline != null) {
			decline.active = invitation;
		}
		GroupStatePayload.Member member = members.selected();
		boolean other = member != null && minecraft != null && minecraft.player != null && !member.id().equals(minecraft.player.getUUID());
		for (Button button : new Button[] {kick, ban, promote}) {
			if (button != null) {
				button.active = other;
			}
		}
		if (invite != null && inviteBox != null) {
			invite.active = candidates.selected() != null || !inviteBox.getValue().isBlank();
		}
		if (cancel != null) {
			cancel.active = sent.selected() != null;
		}
		if (unban != null) {
			unban.active = banned.selected() != null;
		}
	}

	// --- Dessin --------------------------------------------------------------------------------------------------------------

	@Override
	protected @Nullable Component headerInfo() {
		return ClientGroup.state().group()
			.map(group -> (Component) Component.translatable("gui.spacecraft.group_screen.count", group.members().size(), ClientGroup.state().maxMembers()))
			.orElse(null);
	}

	@Override
	public void extractBackground(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
		super.extractBackground(graphics, mouseX, mouseY, partialTick);
		if (mode == Mode.GROUP) {
			rule(graphics, left + PAD, top + INFO_RULE_Y, left + panelWidth - PAD);
			if (ClientGroup.leader()) {
				int columnWidth = (panelWidth - 2 * PAD - COLUMN_GAP) / 2;
				rule(graphics, left + PAD + columnWidth + COLUMN_GAP, top + COLUMNS_Y + LogicUi.TAB_HEIGHT, left + panelWidth - PAD);
			}
		}
	}

	@Override
	public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
		super.extractRenderState(graphics, mouseX, mouseY, partialTick);
		GroupStatePayload state = ClientGroup.state();
		int full = panelWidth - 2 * PAD;
		switch (mode) {
			case LOADING -> label(graphics, Component.translatable("gui.spacecraft.group_screen.loading"), left + PAD, top + INFO_Y + 2, full);
			case NONE -> {
				// Invitation à créer ou rejoindre : deux lignes au plus (le français ne tient pas sur une).
				List<FormattedCharSequence> lines = font.split(Component.translatable("gui.spacecraft.group_screen.none"), full);
				for (int i = 0; i < Math.min(2, lines.size()); i++) {
					graphics.text(font, lines.get(i), left + PAD, top + INFO_Y + 1 + i * 10, LogicUi.TEXT, false);
				}
				label(graphics, Component.translatable("gui.spacecraft.group_screen.received", state.received().size()), left + PAD, received.y() - 11, full);
				received.extract(graphics, mouseX, mouseY);
				if (state.received().isEmpty()) {
					empty(graphics, received);
				}
			}
			case OPERATOR -> {
				String team = state.operatorTeam().map(GroupStatePayload.OperatorTeam::name).orElse("");
				LogicUi.text(graphics, font, Component.translatable("gui.spacecraft.group_screen.operator_team", team).getString(), left + PAD, top + INFO_Y + 1,
					full, LogicUi.TEXT, false, mouseX, mouseY);
				label(graphics, Component.translatable("gui.spacecraft.group_screen.read_only"), left + PAD, top + INFO_Y + 11, full);
				teamPlayers.extract(graphics, mouseX, mouseY);
			}
			case GROUP -> state.group().ifPresent(group -> extractGroup(graphics, group, mouseX, mouseY));
		}
		extractNotice(graphics, ClientGroup.notice(), ClientGroup.noticeRefusal(), mouseX, mouseY);
	}

	/** Nom du groupe (ambre) et chef (gris), membres ; colonne droite du chef selon le sous-onglet. */
	private void extractGroup(GuiGraphicsExtractor graphics, GroupStatePayload.GroupView group, int mouseX, int mouseY) {
		String leaderName = group.members().stream().filter(member -> member.id().equals(group.leader())).map(GroupStatePayload.Member::name)
			.findFirst().orElse("?");
		int x = left + PAD;
		int width = panelWidth - 2 * PAD - infoButtonsWidth;
		int nameWidth = LogicUi.text(graphics, font, group.name(), x, top + INFO_Y + 2, Math.max(40, width * 3 / 5), LogicUi.AMBER, false, mouseX, mouseY);
		String led = " · " + Component.translatable("gui.spacecraft.group_screen.led_by", leaderName).getString();
		LogicUi.text(graphics, font, led, x + nameWidth, top + INFO_Y + 2, width - nameWidth, LogicUi.TEXT_DIM, false, mouseX, mouseY);
		label(graphics, Component.translatable("gui.spacecraft.group_screen.members"), members.x(), top + COLUMNS_Y + 2, members.width());
		members.extract(graphics, mouseX, mouseY);
		if (!ClientGroup.leader()) {
			return;
		}
		switch (side) {
			case INVITE -> {
				label(graphics, Component.translatable("gui.spacecraft.group_screen.online"), candidates.x(), candidates.y() - 11, candidates.width());
				candidates.extract(graphics, mouseX, mouseY);
				if (candidates.items().isEmpty()) {
					empty(graphics, candidates);
				}
			}
			case SENT -> {
				sent.extract(graphics, mouseX, mouseY);
				if (sent.items().isEmpty()) {
					empty(graphics, sent);
				}
			}
			case BANNED -> {
				banned.extract(graphics, mouseX, mouseY);
				if (banned.items().isEmpty()) {
					empty(graphics, banned);
				}
			}
		}
	}

	private void empty(GuiGraphicsExtractor graphics, RowList<?> list) {
		list.extractEmpty(graphics, font, Component.translatable("gui.spacecraft.group_screen.empty"));
	}

	private void paintReceived(GuiGraphicsExtractor graphics, GroupStatePayload.Received item, int x, int y, int width, boolean selected, boolean hovered,
		int mouseX, int mouseY) {
		Component row = Component.translatable("gui.spacecraft.group_screen.received_row", item.groupName(), item.inviterName());
		String left = timeLeft(item.minutesLeft()).getString();
		int leftWidth = font.width(left);
		LogicUi.text(graphics, font, row.getString(), x + 1, y, width - leftWidth - 7, LogicUi.TEXT, selected, mouseX, mouseY);
		graphics.text(font, left, x + width - leftWidth, y, RowList.ink(LogicUi.CYAN, selected), selected);
	}

	/** Membre : pastille verte (en ligne) ou grise, nom (gris hors ligne), « (vous) » en gris, étoile ambre du chef. */
	private void paintMember(GuiGraphicsExtractor graphics, GroupStatePayload.Member item, int x, int y, int width, boolean selected, boolean hovered,
		int mouseX, int mouseY) {
		graphics.fill(x + 1, y + 2, x + 5, y + 6, item.online() ? LogicUi.GOOD : LogicUi.EDGE_LIGHT);
		GroupStatePayload.GroupView group = ClientGroup.state().group().orElse(null);
		boolean leader = group != null && group.leader().equals(item.id());
		boolean self = minecraft != null && minecraft.player != null && minecraft.player.getUUID().equals(item.id());
		String you = self ? " " + Component.translatable("gui.spacecraft.group_screen.you").getString() : "";
		int youWidth = font.width(you);
		int nameX = x + 8;
		int available = width - 8 - (leader ? 10 : 0);
		int nameWidth = LogicUi.text(graphics, font, item.name(), nameX, y, available - youWidth, RowList.ink(item.online() ? LogicUi.TEXT
			: LogicUi.TEXT_DIM, selected), selected, mouseX, mouseY);
		if (self) {
			graphics.text(font, you, nameX + nameWidth, y, RowList.ink(LogicUi.TEXT_DIM, selected), selected);
		}
		if (leader) {
			graphics.text(font, "★", x + width - font.width("★"), y, LogicUi.AMBER, selected);
		}
	}

	private void paintCandidate(GuiGraphicsExtractor graphics, Candidate item, int x, int y, int width, boolean selected, boolean hovered,
		int mouseX, int mouseY) {
		graphics.fill(x + 1, y + 2, x + 5, y + 6, LogicUi.GOOD);
		LogicUi.text(graphics, font, item.name(), x + 8, y, width - 8, LogicUi.TEXT, selected, mouseX, mouseY);
	}

	private void paintSent(GuiGraphicsExtractor graphics, GroupStatePayload.Sent item, int x, int y, int width, boolean selected, boolean hovered,
		int mouseX, int mouseY) {
		String left = timeLeft(item.minutesLeft()).getString();
		int leftWidth = font.width(left);
		LogicUi.text(graphics, font, item.name(), x + 1, y, width - leftWidth - 7, LogicUi.TEXT, selected, mouseX, mouseY);
		graphics.text(font, left, x + width - leftWidth, y, RowList.ink(LogicUi.CYAN, selected), selected);
	}

	private void paintBanned(GuiGraphicsExtractor graphics, GroupStatePayload.Banned item, int x, int y, int width, boolean selected, boolean hovered,
		int mouseX, int mouseY) {
		graphics.fill(x + 1, y + 2, x + 5, y + 6, LogicUi.BAD);
		LogicUi.text(graphics, font, item.name(), x + 8, y, width - 8, LogicUi.TEXT, selected, mouseX, mouseY);
	}

	private void paintName(GuiGraphicsExtractor graphics, String item, int x, int y, int width, boolean selected, boolean hovered, int mouseX, int mouseY) {
		LogicUi.text(graphics, font, item, x + 1, y, width - 1, LogicUi.TEXT, selected, mouseX, mouseY);
	}

	/** Temps restant d'une invitation : « 71 h » ou « 45 min ». */
	private static Component timeLeft(int minutes) {
		return minutes >= 60 ? Component.translatable("gui.spacecraft.group_screen.hours", minutes / 60)
			: Component.translatable("gui.spacecraft.group_screen.minutes", Math.max(1, minutes));
	}

	// --- Entrées -------------------------------------------------------------------------------------------------------------

	@Override
	public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
		if (super.mouseClicked(event, doubleClick)) {
			return true;
		}
		if (event.button() != 0) {
			return false;
		}
		RowList<?>[] lists = switch (mode) {
			case NONE -> new RowList<?>[] {received};
			case OPERATOR -> new RowList<?>[] {teamPlayers};
			case GROUP -> !ClientGroup.leader() ? new RowList<?>[] {members} : switch (side) {
				case INVITE -> new RowList<?>[] {members, candidates};
				case SENT -> new RowList<?>[] {members, sent};
				case BANNED -> new RowList<?>[] {members, banned};
			};
			case LOADING -> new RowList<?>[0];
		};
		for (RowList<?> list : lists) {
			if (list.mouseClicked(event.x(), event.y())) {
				if (list == candidates && inviteBox != null && candidates.selected() != null) {
					inviteBox.setValue(candidates.selected().name());
				}
				setFocused(null);
				return true;
			}
		}
		return false;
	}

	@Override
	public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
		for (RowList<?> list : List.of(received, members, candidates, sent, banned, teamPlayers)) {
			if (list.mouseScrolled(mouseX, mouseY, scrollY)) {
				return true;
			}
		}
		return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
	}

	@Override
	public boolean keyPressed(KeyEvent event) {
		if (event.isConfirmation() && getFocused() == nameBox && create != null && create.active) {
			create.onPress(event);
			return true;
		}
		if (event.isConfirmation() && getFocused() == inviteBox && invite != null && invite.active) {
			invite.onPress(event);
			return true;
		}
		return super.keyPressed(event);
	}

	// --- Tests client --------------------------------------------------------------------------------------------------------

	/** Bouton de clé {@code gui.spacecraft.group_screen.<key>} (tests client : vrais clics), ou null. */
	public @Nullable Button button(String key) {
		String full = "gui.spacecraft.group_screen." + key;
		for (Button button : buttons) {
			if (button.getMessage().getContents() instanceof TranslatableContents contents
				&& contents.getKey().equals(full)) {
				return button;
			}
		}
		return null;
	}

	/** Boutons et sous-onglets de l'écran (tests client : libellés qui tiennent). */
	public List<Button> buttons() {
		return List.copyOf(buttons);
	}

	/** Liste des invitations reçues (tests client). */
	public RowList<GroupStatePayload.Received> receivedList() {
		return received;
	}

	/** Liste des membres (tests client). */
	public RowList<GroupStatePayload.Member> memberList() {
		return members;
	}

	/** Liste des joueurs en ligne à inviter (tests client). */
	public RowList<Candidate> candidateList() {
		return candidates;
	}

	/** Champ du nom du groupe à créer (tests client). */
	public @Nullable EditBox nameBox() {
		return nameBox;
	}
}
