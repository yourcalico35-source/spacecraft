package com.spacecraft.client.logic;

import com.spacecraft.client.hud.ModHud;
import com.spacecraft.client.remote.ClientRemoteView;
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
import net.minecraft.world.item.ItemStack;

/**
 * Barre d'outils du poste au HUD (P9_DESIGN §6.9), à la place de la barre vanilla
 * ({@code HudElementRegistry.replaceElement(HOTBAR)}) quand le joueur est assis à un poste dont la barre n'est pas vide :
 * 9 cases à l'emplacement de la barre vanilla — numéro, icône (objet du bloc visé), code court de l'action, pastille verte
 * si la cible est en marche, voile rouge si elle est introuvable, cadre ambre pour l'emplacement équipé — et, au-dessus, le
 * libellé complet de l'emplacement équipé ou du dernier déclenché (2 s). Sinon, la barre vanilla, de même quand les
 * interfaces du mod sont masquées ({@link ModHud}, F7) : les chiffres déclenchent toujours les emplacements du poste. En session
 * distante (REMOTE_CONTROL_DESIGN, lot 4) : la barre de la commande à distance du drone, même vide, et jamais celle du corps.
 */
public final class ToolbarHud implements HudElement {
	private static final int SLOT = 20;
	private static final int BAR = 182;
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
			return;
		}
		Font font = Minecraft.getInstance().font;
		int left = graphics.guiWidth() / 2 - BAR / 2;
		int top = graphics.guiHeight() - 22;
		graphics.fill(left - 1, top - 1, left + BAR + 1, top + 22, 0xC0121417);
		graphics.fill(left, top, left + BAR, top + 1, LogicUi.AMBER_DIM);
		List<SeatToolbarPayload.Slot> slots = toolbar.slots();
		List<ItemStack> icons = ClientToolbar.icons();
		for (int i = 0; i < slots.size(); i++) {
			SeatToolbarPayload.Slot slot = slots.get(i);
			int x = left + 1 + i * SLOT;
			int y = top + 2;
			boolean equipped = i == toolbar.equipped();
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
		int labelSlot = System.currentTimeMillis() - ClientToolbar.lastTime() < LABEL_MILLIS ? ClientToolbar.lastSlot() : toolbar.equipped();
		if (labelSlot >= 0 && labelSlot < slots.size() && slots.get(labelSlot).action().isPresent()) {
			SeatToolbarPayload.Slot slot = slots.get(labelSlot);
			Component label = Component.literal((labelSlot + 1) + " · ").append(Component.translatable(slot.labelKey()));
			if (!slot.name().isEmpty()) {
				label = label.copy().append(" — " + slot.name());
			}
			int width = font.width(label);
			// Même hauteur que le nom de l'objet tenu vanilla : au-dessus des cœurs et de la faim.
			graphics.textWithBackdrop(font, label, (graphics.guiWidth() - width) / 2, graphics.guiHeight() - 59, width, 0xFFFFFFFF);
		}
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
