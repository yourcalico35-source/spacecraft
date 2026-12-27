package com.spacecraft.client.logic;

import com.mojang.blaze3d.platform.InputConstants;
import com.spacecraft.client.input.ModKeyMappings;
import com.spacecraft.client.input.PilotInputCollector;
import com.spacecraft.client.remote.ClientRemoteView;
import com.spacecraft.client.ship.ClientSeat;
import com.spacecraft.client.ship.PilotView;
import com.spacecraft.content.blockentity.ship.CockpitBlockEntity;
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
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Options;
import net.minecraft.world.item.ItemStack;
import org.jspecify.annotations.Nullable;

/**
 * Barres d'outils du siège de commande où le joueur local est assis (P9_DESIGN §6.9, D9), côté client : poste ou siège de
 * pilotage, à bord d'un vaisseau ou sur une grille du monde ({@link ClientSeat}).
 * <ul>
 *   <li>Contenu des six barres reçu du serveur ({@link SeatToolbarPayload}) ; active seulement assis à ce siège avec une barre non
 *       vide, affichée ou non : sinon la barre vanilla reste (HUD et chiffres).</li>
 *   <li>Barre affichée ({@link #bar}) : choisie par Ctrl + 1 à 6 ({@link #onPress}), connue de ce seul client. Chaque prise de poste
 *       commence à la barre 1, quel que soit l'occupant d'avant ; rien n'est envoyé ni sauvegardé. Rassis d'office par le serveur
 *       (changement de dimension, scission, fusion : {@link SeatToolbarPayload#reseated}), le joueur garde sa barre.</li>
 *   <li>Chiffres 1 à 9 ({@link #handleKeys}, depuis M10 en tête de {@code handleKeybinds}) : absorbés avant vanilla (ni
 *       sélection de l'emplacement vanilla, ni barres sauvegardées du créatif), sauf avec la touche modificatrice de débogage
 *       (F3 + chiffre reste à vanilla). Un emplacement « amortisseurs » ou « verrouillage » de la grille, déclenché par le
 *       pilote aux commandes, passe par son entrée numérotée (drapeaux de bascule) : le vaisseau prédit (P8, lot E) le voit
 *       au même tick que le serveur. Les autres partent par {@link ToolbarTriggerPayload}, avec leur barre.</li>
 *   <li>Équipement, gardé quand on change de barre : si un emplacement {@code equip} est équipé et que le joueur est le pilote aux
 *       commandes, le clic gauche est absorbé ({@link #absorbAttack}) et devient la gâchette ({@code FLAG_FIRE}, {@link #isFiring}).
 *       Assis à un siège d'une grille du monde (sans pilotage), la gâchette part par {@link SeatFirePayload} ({@link #tick}).</li>
 * </ul>
 */
public final class ClientToolbar {
	private static @Nullable SeatToolbarPayload current;
	/** Icônes des emplacements de chaque barre. */
	private static List<List<ItemStack>> icons = List.of();
	/** Barre affichée (0 à 5). */
	private static int bar;
	/** Chiffres pressés avec Ctrl et encore tenus (un bit par emplacement) : leurs appuis et répétitions ne déclenchent rien. */
	private static int barKeys;
	private static int lastSlot = -1;
	private static long lastTime;
	/** Course de Minecraft en mode « basculer » avant l'appui du Ctrl qui la porte ; null : appui dans un écran, sans effet sur elle. */
	private static @Nullable Boolean sprintBefore;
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
		if (!payload.sameSeat(current) && !payload.reseated()) {
			clear();
		}
		current = payload.appliedTo(current);
		List<List<ItemStack>> stacks = new ArrayList<>(CockpitBlockEntity.BARS);
		for (SeatToolbarPayload.Bar each : current.bars()) {
			stacks.add(each.slots().stream().map(slot -> new ItemStack(slot.icon())).toList());
		}
		icons = stacks;
	}

	private static void clear() {
		current = null;
		icons = List.of();
		bar = 0;
		lastSlot = -1;
		lastTime = 0L;
	}

	/**
	 * Barres reçues, si le joueur local est toujours assis à ce siège, ou s'il commande toujours à distance le drone de cette commande
	 * (REMOTE_CONTROL_DESIGN, lot 4 : le serveur envoie alors les barres de la commande à distance).
	 */
	public static @Nullable SeatToolbarPayload toolbar() {
		SeatToolbarPayload toolbar = current;
		ClientSeat.Seat seat = toolbar == null ? null : ClientSeat.commanded();
		if (seat == null || seat.vehicleId() != toolbar.vehicleId()) {
			return null;
		}
		return toolbar.seat().equals(seat.pos()) ? toolbar : null;
	}

	/** Assis à un siège dont une barre au moins n'est pas vide : la barre du siège remplace la barre vanilla. */
	public static boolean active() {
		SeatToolbarPayload toolbar = toolbar();
		return toolbar != null && !toolbar.isEmpty();
	}

	/**
	 * Barres à montrer au HUD, ou null (barre vanilla) : celles du siège si l'une d'elles n'est pas vide ; en vue déportée (lot 4), celles
	 * du drone même vides, la barre du corps n'ayant rien à faire à l'écran.
	 */
	public static @Nullable SeatToolbarPayload shown() {
		SeatToolbarPayload toolbar = toolbar();
		return toolbar != null && (!toolbar.isEmpty() || ClientRemoteView.hasSession()) ? toolbar : null;
	}

	/** Barre affichée (0 à 5), celle que déclenchent les chiffres. */
	public static int bar() {
		return bar;
	}

	/** Icônes de la barre affichée (aucune si elle est vide). */
	static List<ItemStack> icons() {
		return bar < icons.size() ? icons.get(bar) : List.of();
	}

	/** Dernier emplacement déclenché de la barre affichée (−1 : la barre vient de changer) et son instant (HUD). */
	static int lastSlot() {
		return lastSlot;
	}

	static long lastTime() {
		return lastTime;
	}

	/**
	 * Appui d'une touche ou d'un bouton de souris (M10b, avant vanilla) : aux commandes et hors de tout écran, Ctrl + un chiffre de la
	 * barre de Minecraft affiche la barre de ce numéro (7 à 9 : rien), même vide. Ctrl se lit ici, à l'instant de l'appui, et non au
	 * tick suivant : relâché aussitôt, il changerait la barre voulue en action déclenchée.
	 */
	public static void onPress(Minecraft minecraft, InputConstants.Key key) {
		Options options = minecraft.options;
		if (options.keySprint.matches(key)) {
			sprintBefore = minecraft.gui.screen() == null ? options.keySprint.isDown() : null;
		}
		if (minecraft.gui.screen() != null || options.keyDebugModifier.isDown() || toolbar() == null
			|| !ModKeyMappings.toolbarModifierDown(minecraft)) {
			return;
		}
		for (int slot = 0; slot < options.keyHotbarSlots.length; slot++) {
			if (options.keyHotbarSlots[slot].matches(key)) {
				// Chiffres pressés avant Ctrl dans ce même tick : ils visaient la barre d'avant.
				handleKeys(options);
				keepSprint(minecraft);
				barKeys |= 1 << slot;
				if (slot < CockpitBlockEntity.BARS) {
					bar = slot;
					lastSlot = -1;
					lastTime = System.currentTimeMillis();
				}
				return;
			}
		}
	}

	/**
	 * Course en mode « basculer » : l'appui du Ctrl qui sert à changer de barre l'a inversée, elle retrouve son état d'avant. Sinon le
	 * joueur, assis, ne verrait rien et se lèverait en courant.
	 */
	private static void keepSprint(Minecraft minecraft) {
		KeyMapping sprint = minecraft.options.keySprint;
		if (sprintBefore != null && minecraft.options.toggleSprint().get() && sprint.isDown() != sprintBefore
			&& ModKeyMappings.isToolbarModifierDown(minecraft, sprint)) {
			// Dans ce mode, un appui inverse l'état.
			sprint.setDown(true);
		}
	}

	/** Chiffres 1 à 9 absorbés vers la barre affichée du poste (M10, avant vanilla) ; ceux pressés avec Ctrl n'y déclenchent rien. */
	public static void handleKeys(Options options) {
		boolean active = active() && !options.keyDebugModifier.isDown();
		for (int slot = 0; slot < options.keyHotbarSlots.length; slot++) {
			KeyMapping key = options.keyHotbarSlots[slot];
			boolean barKey = (barKeys & 1 << slot) != 0;
			while ((active || barKey) && key.consumeClick()) {
				if (!barKey) {
					trigger(slot);
				}
			}
			if (barKey && !key.isDown()) {
				barKeys &= ~(1 << slot);
			}
		}
	}

	/** Déclenche l'emplacement {@code slot} (0 à 8) de la barre affichée. */
	public static void trigger(int slot) {
		SeatToolbarPayload toolbar = toolbar();
		if (toolbar == null) {
			return;
		}
		ActionSlot action = toolbar.bar(bar).slot(slot).action().orElse(null);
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
			ClientPlayNetworking.send(new ToolbarTriggerPayload(toolbar.vehicleId(), toolbar.seat(), bar, slot));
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
