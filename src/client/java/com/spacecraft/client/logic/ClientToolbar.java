package com.spacecraft.client.logic;

import com.spacecraft.client.input.PilotInputCollector;
import com.spacecraft.client.remote.ClientRemoteView;
import com.spacecraft.client.ship.ClientSeat;
import com.spacecraft.client.ship.PilotView;
import com.spacecraft.logic.ActionSlot;
import com.spacecraft.logic.ActionTarget;
import com.spacecraft.network.payload.PilotInputPayload;
import com.spacecraft.network.payload.SeatFirePayload;
import com.spacecraft.network.payload.SeatToolbarPayload;
import com.spacecraft.network.payload.ToolbarTriggerPayload;
import com.spacecraft.seat.WorldSeatEntity;
import java.util.ArrayList;
import java.util.List;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Options;
import net.minecraft.world.item.ItemStack;
import org.jspecify.annotations.Nullable;

/**
 * Barre d'outils du siège de commande où le joueur local est assis (P9_DESIGN §6.9, D9), côté client : poste ou siège de
 * pilotage, à bord d'un vaisseau ou sur une grille du monde ({@link ClientSeat}).
 * <ul>
 *   <li>Contenu reçu du serveur ({@link SeatToolbarPayload}) ; active seulement assis à ce siège avec une barre non vide :
 *       sinon la barre vanilla reste (HUD et chiffres).</li>
 *   <li>Chiffres 1 à 9 ({@link #handleKeys}, depuis M10 en tête de {@code handleKeybinds}) : absorbés avant vanilla (ni
 *       sélection de l'emplacement vanilla, ni barres sauvegardées du créatif), sauf avec la touche modificatrice de débogage
 *       (F3 + chiffre reste à vanilla). Un emplacement « amortisseurs » ou « verrouillage » de la grille, déclenché par le
 *       pilote aux commandes, passe par son entrée numérotée (drapeaux de bascule) : le vaisseau prédit (P8, lot E) le voit
 *       au même tick que le serveur. Les autres partent par {@link ToolbarTriggerPayload}.</li>
 *   <li>Équipement : si un emplacement {@code equip} est équipé et que le joueur est le pilote aux commandes, le clic
 *       gauche est absorbé ({@link #absorbAttack}) et devient la gâchette ({@code FLAG_FIRE}, {@link #isFiring}). Assis à un
 *       siège d'une grille du monde (sans pilotage), la gâchette part par {@link SeatFirePayload} ({@link #tick}).</li>
 * </ul>
 */
public final class ClientToolbar {
	private static @Nullable SeatToolbarPayload current;
	private static List<ItemStack> icons = List.of();
	private static int lastSlot = -1;
	private static long lastTime;
	/** Gâchette envoyée au tick précédent (siège du monde) : une dernière fois « relâchée » quand elle cesse. */
	private static boolean lastWorldFire;
	/** Déclenchements envoyés au serveur ou par l'entrée du pilote (tests). */
	public static int triggers;

	private ClientToolbar() {
	}

	public static void register() {
		ClientPlayNetworking.registerGlobalReceiver(SeatToolbarPayload.TYPE, (payload, context) -> accept(payload));
		ClientPlayConnectionEvents.DISCONNECT.register((listener, client) -> clear());
	}

	static void accept(SeatToolbarPayload payload) {
		if (payload.vehicleId() < 0) {
			clear();
			return;
		}
		current = payload;
		List<ItemStack> stacks = new ArrayList<>(payload.slots().size());
		for (SeatToolbarPayload.Slot slot : payload.slots()) {
			stacks.add(new ItemStack(slot.icon()));
		}
		icons = stacks;
	}

	private static void clear() {
		current = null;
		icons = List.of();
		lastSlot = -1;
	}

	/**
	 * Barre reçue, si le joueur local est toujours assis à ce siège, ou s'il commande toujours à distance le drone de cette commande
	 * (REMOTE_CONTROL_DESIGN, lot 4 : le serveur envoie alors la barre de la commande à distance).
	 */
	public static @Nullable SeatToolbarPayload toolbar() {
		SeatToolbarPayload toolbar = current;
		ClientSeat.Seat seat = toolbar == null ? null : ClientSeat.commanded();
		if (seat == null || seat.vehicleId() != toolbar.vehicleId()) {
			return null;
		}
		return toolbar.seat().equals(seat.pos()) ? toolbar : null;
	}

	/** Assis à un siège dont la barre n'est pas vide : la barre du siège remplace la barre vanilla. */
	public static boolean active() {
		SeatToolbarPayload toolbar = toolbar();
		return toolbar != null && !toolbar.isEmpty();
	}

	/**
	 * Barre à montrer au HUD, ou null (barre vanilla) : celle du siège si elle n'est pas vide ; en vue déportée (lot 4), celle du drone
	 * même vide, la barre du corps n'ayant rien à faire à l'écran.
	 */
	public static @Nullable SeatToolbarPayload shown() {
		SeatToolbarPayload toolbar = toolbar();
		return toolbar != null && (!toolbar.isEmpty() || ClientRemoteView.hasSession()) ? toolbar : null;
	}

	static List<ItemStack> icons() {
		return icons;
	}

	/** Dernier emplacement déclenché et son instant (HUD). */
	static int lastSlot() {
		return lastSlot;
	}

	static long lastTime() {
		return lastTime;
	}

	/** Chiffres 1 à 9 absorbés vers la barre du poste (M10, avant vanilla). */
	public static void handleKeys(Options options) {
		if (!active() || options.keyDebugModifier.isDown()) {
			return;
		}
		for (int slot = 0; slot < options.keyHotbarSlots.length; slot++) {
			while (options.keyHotbarSlots[slot].consumeClick()) {
				trigger(slot);
			}
		}
	}

	/** Déclenche l'emplacement {@code slot} (0 à 8). */
	public static void trigger(int slot) {
		SeatToolbarPayload toolbar = toolbar();
		if (toolbar == null || slot < 0 || slot >= toolbar.slots().size()) {
			return;
		}
		ActionSlot action = toolbar.slots().get(slot).action().orElse(null);
		if (action == null) {
			return;
		}
		lastSlot = slot;
		lastTime = System.currentTimeMillis();
		triggers++;
		if (PilotView.isCommanding() && action.target() instanceof ActionTarget.GridRef) {
			if (action.actionId().equals("dampeners_toggle")) {
				PilotInputCollector.queueToggle(PilotInputPayload.FLAG_TOGGLE_DAMPENERS);
				return;
			}
			if (action.actionId().equals("lock_toggle")) {
				PilotInputCollector.queueToggle(PilotInputPayload.FLAG_TOGGLE_LOCK);
				return;
			}
			if (action.actionId().equals("handbrake_toggle")) {
				// Frein à main des roues (WHEELS_DESIGN, lot R3) : par l'entrée numérotée, prédit au même tick que le serveur.
				PilotInputCollector.queueToggle(PilotInputPayload.FLAG_TOGGLE_HANDBRAKE);
				return;
			}
		}
		if (ClientPlayNetworking.canSend(ToolbarTriggerPayload.TYPE)) {
			ClientPlayNetworking.send(new ToolbarTriggerPayload(toolbar.vehicleId(), toolbar.seat(), slot));
		}
	}

	/**
	 * Le siège a un équipement et le joueur local s'en sert : pilote aux commandes à bord, pilote distant d'un drone (lot 4 : la
	 * gâchette part avec son entrée), ou occupant d'un siège de la grille du monde (sans pilote, il a la gâchette).
	 */
	public static boolean hasEquipment() {
		SeatToolbarPayload toolbar = toolbar();
		return toolbar != null && toolbar.equipped() >= 0 && (PilotView.isCommanding() || worldSeat() != null);
	}

	/** Siège de la grille du monde dont le joueur local tient la gâchette, ou null (pas en session distante : c'est celle du drone). */
	private static @Nullable WorldSeatEntity worldSeat() {
		return ClientRemoteView.hasSession() ? null : ClientSeat.worldSeat();
	}

	/**
	 * Fin de tick client : assis à un siège de la grille du monde, gâchette envoyée à chaque tick tant qu'elle est tenue, puis une
	 * fois relâchée (à bord, elle part avec l'entrée du pilote).
	 */
	public static void tick() {
		WorldSeatEntity mount = worldSeat();
		boolean held = mount != null && isFiring();
		if (mount != null && (held || lastWorldFire) && ClientPlayNetworking.canSend(SeatFirePayload.TYPE)) {
			ClientPlayNetworking.send(new SeatFirePayload(mount.getId(), held));
		}
		lastWorldFire = held;
	}

	/** Clic gauche tenu sur un équipement : gâchette ({@code FLAG_FIRE}), aucune casse de bloc. */
	public static boolean isFiring() {
		Minecraft minecraft = Minecraft.getInstance();
		return minecraft.gui.screen() == null && hasEquipment() && minecraft.options.keyAttack.isDown();
	}

	/** Pilote équipé : les clics d'attaque ne partent pas à vanilla (M10). */
	public static void absorbAttack(Options options) {
		if (hasEquipment()) {
			while (options.keyAttack.consumeClick()) {
				// Gâchette : lue par l'entrée du pilote (isFiring), pas une attaque.
			}
		}
	}
}
