package com.spacecraft.client.logic;

import com.spacecraft.client.hud.ModHud;
import com.spacecraft.client.remote.ClientRemoteView;
import com.spacecraft.content.blockentity.ship.CockpitBlockEntity;
import com.spacecraft.logic.ActionList;
import com.spacecraft.logic.ActionSlot;
import com.spacecraft.network.payload.SeatToolbarPayload;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElement;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.world.item.ItemStack;

/**
 * Barre d'outils affichée du poste au HUD (P9_DESIGN §6.9), à la place de la barre vanilla
 * ({@code HudElementRegistry.replaceElement(HOTBAR)}) quand le joueur est assis à un poste dont une des six barres n'est pas vide :
 * 9 cases à l'emplacement de la barre vanilla — numéro, icône (objet du bloc visé), code court de l'action, pastille verte
 * si la cible est en marche, voile rouge si elle est introuvable, cadre ambre pour l'emplacement équipé. À gauche, le numéro de la
 * barre (« 2/6 ») et six repères : ambre pour la barre affichée, clairs pour les autres barres réglées, sombres pour les vides.
 * Au-dessus, la barre qu'on vient de choisir ou le libellé complet du dernier emplacement déclenché (2 s), sinon celui de
 * l'emplacement équipé, avec sa barre si elle n'est pas affichée. Sans barre réglée, la barre vanilla, de même quand les
 * interfaces du mod sont masquées ({@link ModHud}, F7) : les chiffres déclenchent toujours les emplacements du poste, et la barre
 * qu'on vient de choisir s'affiche quand même, seule, pour savoir ce qu'ils déclencheront. En session distante
 * (REMOTE_CONTROL_DESIGN, lot 4) : la barre de la commande à distance du drone, même vide, et jamais celle du corps.
 */
public final class ToolbarHud implements HudElement {
	private static final int SLOT = 20;
	private static final int BAR = 182;
	/** Largeur du numéro de la barre, à gauche des cases ; pas des six repères sous lui. */
	private static final int INDEX = 21;
	private static final int PIP = 3;
	private static final long LABEL_MILLIS = 2000L;
	/** Codes courts des actions courantes ; les autres : 3 premières lettres. */
	private static final Map<String, String> SHORT = Map.ofEntries(
		Map.entry("onoff", "I/O"), Map.entry("on", "ON"), Map.entry("off", "OFF"), Map.entry("start", ">"), Map.entry("stop", "[]"),
		Map.entry("trigger_now", ">>"), Map.entry("open", "OPN"), Map.entry("close", "CLS"), Map.entry("toggle", "<>"),
		Map.entry("lock", "LCK"), Map.entry("unlock", "UNL"), Map.entry("lock_toggle", "LCK"), Map.entry("auto_lock_toggle", "AUT"),
		Map.entry("transfer_normal", "NRM"), Map.entry("transfer_drain", "OUT"), Map.entry("transfer_receive", "IN"),
		Map.entry("dampeners_toggle", "DMP"), Map.entry("depressurize_toggle", "O2"), Map.entry("equip", "EQP"),
		Map.entry("shoot_toggle", "FIR"), Map.entry("shoot_on", "FIR"), Map.entry("shoot_off", "STP"), Map.entry("shoot_once", "1x"));

	private final HudElement vanilla;

	public ToolbarHud(HudElement vanilla) {
		this.vanilla = vanilla;
	}

	@Override
	public void extractRenderState(GuiGraphicsExtractor graphics, DeltaTracker deltaTracker) {
		SeatToolbarPayload toolbar = ModHud.hidden() ? null : ClientToolbar.shown();
		if (toolbar == null) {
			// Vue déportée (lot 4) : jamais la barre du corps, même avant l'arrivée de celle du drone ou interfaces du mod masquées.
			if (!ClientRemoteView.hasSession()) {
				vanilla.extractRenderState(graphics, deltaTracker);
			}
			// Six barres vides, ou interfaces du mod masquées : la barre vanilla reste, mais Ctrl + chiffre répond quand même.
			SeatToolbarPayload seat = ClientToolbar.toolbar();
			if (seat != null && barJustChosen()) {
				label(graphics, barLabel(seat.bar(ClientToolbar.bar()).isEmpty()));
			}
			return;
		}
		Font font = Minecraft.getInstance().font;
		int index = ClientToolbar.bar();
		SeatToolbarPayload.Bar bar = toolbar.bar(index);
		int left = graphics.guiWidth() / 2 - BAR / 2;
		int top = graphics.guiHeight() - 22;
		graphics.fill(left - 1, top - 1, left + BAR + 1, top + 22, 0xC0121417);
		graphics.fill(left, top, left + BAR, top + 1, LogicUi.AMBER_DIM);
		extractIndex(graphics, font, toolbar, index, left - 1 - INDEX, top);
		List<ItemStack> icons = ClientToolbar.icons();
		for (int i = 0; i < ActionList.SIZE; i++) {
			SeatToolbarPayload.Slot slot = bar.slot(i);
			int x = left + 1 + i * SLOT;
			int y = top + 2;
			boolean equipped = CockpitBlockEntity.slotId(index, i) == toolbar.equipped();
			graphics.fill(x, y, x + SLOT - 2, y + SLOT - 2, equipped ? LogicUi.AMBER : LogicUi.EDGE_LIGHT);
			graphics.fill(x + 1, y + 1, x + SLOT - 3, y + SLOT - 3, equipped ? 0xFF4A3A10 : LogicUi.PANEL_INSET);
			if (slot.action().isPresent()) {
				if (i < icons.size() && !icons.get(i).isEmpty()) {
					graphics.item(icons.get(i), x + 1, y + 1);
				}
				if (slot.has(SeatToolbarPayload.MISSING)) {
					graphics.fill(x + 1, y + 1, x + SLOT - 3, y + SLOT - 3, 0x80E5583F);
				}
				if (slot.has(SeatToolbarPayload.ON)) {
					graphics.fill(x + SLOT - 6, y + 2, x + SLOT - 4, y + 4, LogicUi.GOOD);
				}
				// Code court à demi-taille, en bas à droite : l'icône reste lisible.
				String code = code(slot.action().get());
				graphics.pose().pushMatrix();
				graphics.pose().translate(x + SLOT - 3, y + SLOT - 7);
				graphics.pose().scale(0.5F, 0.5F);
				graphics.text(font, code, -font.width(code), 0, LogicUi.TEXT, true);
				graphics.pose().popMatrix();
			}
			graphics.text(font, Integer.toString(i + 1), x + 2, y + 1, slot.action().isPresent() ? LogicUi.AMBER : LogicUi.TEXT_DIM, true);
		}
		if (barJustChosen()) {
			label(graphics, barLabel(bar.isEmpty()));
			return;
		}
		int labelled = recent() ? CockpitBlockEntity.slotId(index, ClientToolbar.lastSlot()) : toolbar.equipped();
		if (labelled < 0) {
			return;
		}
		int labelBar = labelled / ActionList.SIZE;
		SeatToolbarPayload.Slot slot = toolbar.bar(labelBar).slot(labelled % ActionList.SIZE);
		if (slot.action().isPresent()) {
			MutableComponent label = Component.literal((labelled % ActionList.SIZE + 1) + " · ").append(Component.translatable(slot.labelKey()));
			if (!slot.name().isEmpty()) {
				label.append(" — " + slot.name());
			}
			if (labelBar != index) {
				// En dernier : dans une petite fenêtre, le panneau du vaisseau peut couvrir le début d'un long libellé.
				label.append(" · ").append(Component.translatable("gui.spacecraft.toolbar.bar", labelBar + 1));
			}
			label(graphics, label);
		}
	}

	/** Numéro de la barre affichée et six repères, dans le prolongement de la barre à sa gauche. */
	private static void extractIndex(GuiGraphicsExtractor graphics, Font font, SeatToolbarPayload toolbar, int index, int x, int top) {
		graphics.fill(x, top - 1, x + INDEX, top + 22, 0xC0121417);
		graphics.fill(x + 1, top, x + INDEX + 1, top + 1, LogicUi.AMBER_DIM);
		String number = (index + 1) + "/" + CockpitBlockEntity.BARS;
		graphics.text(font, number, x + 2, top + 5, LogicUi.AMBER, true);
		for (int i = 0; i < CockpitBlockEntity.BARS; i++) {
			int pip = x + 2 + i * PIP;
			graphics.fill(pip, top + 16, pip + PIP - 1, top + 19,
				i == index ? LogicUi.AMBER : toolbar.bar(i).isEmpty() ? LogicUi.PANEL : LogicUi.TEXT_DIM);
		}
	}

	/** Un libellé est à montrer un instant : barre choisie ou emplacement déclenché. */
	private static boolean recent() {
		return System.currentTimeMillis() - ClientToolbar.lastTime() < LABEL_MILLIS;
	}

	private static boolean barJustChosen() {
		return recent() && ClientToolbar.lastSlot() < 0;
	}

	/** « Barre 2/6 », et « vide » si elle l'est. */
	private static Component barLabel(boolean empty) {
		return Component.translatable(empty ? "gui.spacecraft.toolbar.bar.empty" : "gui.spacecraft.toolbar.bar",
			(ClientToolbar.bar() + 1) + "/" + CockpitBlockEntity.BARS);
	}

	/** Libellé à la hauteur du nom de l'objet tenu vanilla : au-dessus des cœurs et de la faim. */
	private static void label(GuiGraphicsExtractor graphics, Component label) {
		Font font = Minecraft.getInstance().font;
		int width = font.width(label);
		graphics.textWithBackdrop(font, label, (graphics.guiWidth() - width) / 2, graphics.guiHeight() - 59, width, 0xFFFFFFFF);
	}

	private static String code(ActionSlot slot) {
		String code = SHORT.get(slot.actionId());
		if (code != null) {
			return code;
		}
		String id = slot.actionId().replace("_", "");
		return id.substring(0, Math.min(3, id.length())).toUpperCase(Locale.ROOT);
	}
}
