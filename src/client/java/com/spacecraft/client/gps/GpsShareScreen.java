package com.spacecraft.client.gps;

import com.spacecraft.client.group.ClientGroup;
import com.spacecraft.client.logic.LogicButton;
import com.spacecraft.client.logic.LogicUi;
import com.spacecraft.client.tabs.RowList;
import com.spacecraft.gps.personal.PersonalGps;
import com.spacecraft.network.payload.GpsShareSendPayload;
import com.spacecraft.network.payload.GroupStatePayload;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;
import org.jspecify.annotations.Nullable;

/**
 * Choix du destinataire d'un point GPS partagé (docs/SOCIAL_DESIGN.md §3) : tout le groupe, ou un membre précis. Le serveur
 * fait la copie depuis ses propres données et revalide le destinataire. Échap ou « Annuler » rendent l'écran GPS. Petit
 * panneau au style du terminal de grille ({@link LogicUi}), comme l'écran GPS.
 */
public final class GpsShareScreen extends Screen {
	private static final int WIDTH = 200;
	private static final int ROWS = 8;
	private static final int PAD = 8;
	private static final int LIST_Y = 22;
	private static final int BUTTON_HEIGHT = 12;

	/** Destinataire : tout le groupe ({@code member} vide) ou un membre. */
	public record Target(Optional<UUID> member, String label) {
	}

	private final Screen parent;
	private final PersonalGps point;
	private final RowList<Target> targets = new RowList<>(target -> target.member().map(UUID::toString).orElse("*"), this::paintTarget);
	private @Nullable Button share;
	private int left;
	private int top;
	private int height;

	public GpsShareScreen(Screen parent, PersonalGps point) {
		super(Component.translatable("gui.spacecraft.gps_screen.share_title", point.name()));
		this.parent = parent;
		this.point = point;
	}

	@Override
	protected void init() {
		height = LIST_Y + ROWS * RowList.ROW + 8 + BUTTON_HEIGHT + 10;
		left = (width - WIDTH) / 2;
		top = (super.height - height) / 2;
		List<Target> choices = new ArrayList<>();
		GroupStatePayload.GroupView group = ClientGroup.state().group().orElse(null);
		UUID self = minecraft != null && minecraft.player != null ? minecraft.player.getUUID() : null;
		if (group != null) {
			choices.add(new Target(Optional.empty(), Component.translatable("gui.spacecraft.gps_screen.share_group", group.members().size() - 1).getString()));
			for (GroupStatePayload.Member member : group.members()) {
				if (!member.id().equals(self)) {
					choices.add(new Target(Optional.of(member.id()), member.name()));
				}
			}
		}
		targets.place(left + PAD, top + LIST_Y, WIDTH - 2 * PAD, ROWS * RowList.ROW);
		targets.setItems(choices);
		if (!choices.isEmpty()) {
			targets.select(choices.getFirst());
		}
		int buttonY = top + height - 10 - BUTTON_HEIGHT;
		int half = (WIDTH - 2 * PAD - 6) / 2;
		share = addRenderableWidget(LogicButton.button(left + PAD, buttonY, half, BUTTON_HEIGHT, Component.translatable("gui.spacecraft.gps_screen.share"),
			b -> send()));
		addRenderableWidget(LogicButton.button(left + PAD + half + 6, buttonY, WIDTH - 2 * PAD - half - 6, BUTTON_HEIGHT,
			Component.translatable("gui.spacecraft.gps_screen.cancel"), b -> onClose()));
	}

	private void send() {
		Target target = targets.selected();
		if (target != null) {
			ClientPersonalGps.send(new GpsShareSendPayload(point.id(), target.member()));
		}
		onClose();
	}

	@Override
	public void tick() {
		if (share != null) {
			share.active = targets.selected() != null;
		}
	}

	@Override
	public void extractBackground(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
		super.extractBackground(graphics, mouseX, mouseY, partialTick);
		LogicUi.panel(graphics, left, top, WIDTH, height);
		LogicUi.header(graphics, left, top, WIDTH);
		graphics.text(font, LogicUi.trim(font, title.getString(), WIDTH - 2 * PAD), left + PAD, top + 6, LogicUi.AMBER, false);
	}

	@Override
	public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
		super.extractRenderState(graphics, mouseX, mouseY, partialTick);
		targets.extract(graphics, mouseX, mouseY);
	}

	/** Destinataire : tout le groupe en ambre, un membre en clair. */
	private void paintTarget(GuiGraphicsExtractor graphics, Target target, int x, int y, int width, boolean selected, boolean hovered, int mouseX,
		int mouseY) {
		LogicUi.text(graphics, font, target.label(), x + 1, y, width - 1, target.member().isEmpty() ? LogicUi.AMBER : LogicUi.TEXT, selected, mouseX,
			mouseY);
	}

	@Override
	public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
		if (super.mouseClicked(event, doubleClick)) {
			return true;
		}
		return event.button() == 0 && targets.mouseClicked(event.x(), event.y());
	}

	@Override
	public boolean keyPressed(KeyEvent event) {
		if (event.isConfirmation() && share != null && share.active) {
			send();
			return true;
		}
		return super.keyPressed(event);
	}

	@Override
	public void onClose() {
		if (minecraft != null) {
			minecraft.gui.setScreen(parent);
		}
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

	/** Liste des destinataires (tests client). */
	public RowList<Target> targetList() {
		return targets;
	}

	/** Bouton « Partager » (tests client). */
	public @Nullable Button shareButton() {
		return share;
	}
}
