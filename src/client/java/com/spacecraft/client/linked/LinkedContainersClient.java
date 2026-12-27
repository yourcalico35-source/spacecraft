package com.spacecraft.client.linked;

import com.spacecraft.content.menu.linked.LinkedPanelLayout;
import com.spacecraft.content.menu.linked.NaturalOrder;
import com.spacecraft.network.payload.LinkedContainersPayload;
import com.spacecraft.network.payload.OpenLinkedContainerPayload;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import org.jspecify.annotations.Nullable;

/**
 * Conteneurs reliés, côté client : liste reçue pour le menu ouvert ({@link LinkedContainersPayload}), défilement et demande de passage.
 * Le panneau ({@link LinkedContainersPanel}) s'accroche à tout écran de conteneur et ne montre rien si la liste ne vise pas son menu :
 * il ne dépend pas de la classe de l'écran. Le défilement est gardé d'un conteneur à l'autre ; à l'ouverture, la ligne du conteneur
 * ouvert est amenée à l'écran. Fil du client.
 */
public final class LinkedContainersClient {
	/** Lignes défilées par cran de molette. */
	public static final int WHEEL_ROWS = 2;
	/** Durée de l'avis « n'est plus relié » (ticks), celle de la barre d'action. */
	private static final int GONE_TICKS = 60;

	private static @Nullable LinkedContainersPayload current;
	private static int scroll;
	/** Fractions de cran pas encore utilisées (pavé tactile, molette peu sensible). */
	private static double wheel;
	/** Conteneur demandé par un clic dans le panneau, 0 : aucun. Son écran garde le défilement. */
	private static long requested;
	/** Ligne à amener à l'écran à la prochaine image, -1 : aucune. */
	private static int reveal = -1;
	/** Menu où le conteneur demandé avait disparu, et ticks restants de l'avis. */
	private static int goneMenu;
	private static int goneTicks;

	private LinkedContainersClient() {
	}

	public static void initialize() {
		ClientPlayNetworking.registerGlobalReceiver(LinkedContainersPayload.TYPE, (payload, context) -> onList(context.client(), payload));
		ClientTickEvents.END_CLIENT_TICK.register(LinkedContainersClient::tick);
		ClientPlayConnectionEvents.JOIN.register((listener, sender, client) -> clear());
		ClientPlayConnectionEvents.DISCONNECT.register((listener, client) -> client.execute(LinkedContainersClient::clear));
		ScreenEvents.AFTER_INIT.register((client, screen, width, height) -> {
			if (screen instanceof AbstractContainerScreen<?> container) {
				LinkedContainersPanel.attach(container);
			}
		});
	}

	private static void clear() {
		current = null;
		scroll = 0;
		wheel = 0.0;
		requested = 0L;
		reveal = -1;
		goneTicks = 0;
	}

	/** Liste reçue : le menu qu'elle vise est déjà ouvert (le serveur l'ouvre avant). */
	private static void onList(Minecraft client, LinkedContainersPayload payload) {
		if (client.player == null || client.player.containerMenu.containerId != payload.containerId()) {
			return;
		}
		LinkedContainersPayload previous = current;
		// Même ordre que le serveur, avec les noms de blocs dans la langue du joueur.
		List<LinkedContainersPayload.Entry> entries = new ArrayList<>(payload.entries());
		entries.sort(Comparator.comparing((LinkedContainersPayload.Entry entry) -> entry.name().getString(), NaturalOrder.INSTANCE)
			.thenComparing(LinkedContainersPayload.Entry::pos));
		current = entries.isEmpty() ? null : new LinkedContainersPayload(payload.containerId(), payload.current(), entries, payload.omitted());
		if (previous == null || previous.containerId() != payload.containerId()) {
			if (requested == 0L || requested != payload.current()) {
				reveal = Math.max(0, index(payload.current()));
			}
			requested = 0L;
		} else if (requested != 0L && index(requested) < 0) {
			// Le serveur n'a pas ouvert le conteneur demandé : il a quitté la liste entre-temps.
			requested = 0L;
			goneMenu = payload.containerId();
			goneTicks = GONE_TICKS;
		}
	}

	private static void tick(Minecraft client) {
		int open = client.player == null ? 0 : client.player.containerMenu.containerId;
		if (current != null && current.containerId() != open) {
			current = null;
		}
		if (open == 0) {
			requested = 0L;
		}
		if (goneTicks > 0) {
			goneTicks--;
		}
	}

	/** Faut-il dire que le conteneur sur lequel le joueur vient de cliquer, dans le menu {@code containerId}, n'est plus relié ? */
	public static boolean gone(int containerId) {
		return goneTicks > 0 && goneMenu == containerId;
	}

	private static int index(long blockId) {
		List<LinkedContainersPayload.Entry> entries = current == null ? List.of() : current.entries();
		for (int i = 0; i < entries.size(); i++) {
			if (entries.get(i).blockId() == blockId) {
				return i;
			}
		}
		return -1;
	}

	/** Liste du menu {@code containerId}, triée pour l'affichage, ou null. */
	public static @Nullable LinkedContainersPayload list(int containerId) {
		LinkedContainersPayload list = current;
		return list != null && list.containerId() == containerId ? list : null;
	}

	/** Défilement borné par le panneau affiché ; la ligne du conteneur qui vient de s'ouvrir y est amenée. */
	public static int scroll(LinkedPanelLayout layout) {
		if (reveal >= 0) {
			scroll = layout.reveal(scroll, reveal);
			reveal = -1;
		}
		scroll = layout.clampScroll(scroll);
		return scroll;
	}

	static void scrollTo(LinkedPanelLayout layout, int row) {
		scroll = layout.clampScroll(row);
	}

	/** Molette : les fractions s'accumulent, et le reste repart de zéro quand le sens change. */
	static void scrollBy(LinkedPanelLayout layout, double notches) {
		if (Math.signum(notches) != Math.signum(wheel)) {
			wheel = 0.0;
		}
		wheel += notches * WHEEL_ROWS;
		int rows = (int) wheel;
		wheel -= rows;
		scrollTo(layout, scroll(layout) - rows);
	}

	/** Demande au serveur d'ouvrir ce conteneur à la place de celui du menu ; faux si c'est déjà lui. */
	static boolean open(LinkedContainersPayload list, LinkedContainersPayload.Entry entry) {
		if (entry.blockId() == list.current()) {
			return false;
		}
		requested = entry.blockId();
		ClientPlayNetworking.send(new OpenLinkedContainerPayload(list.containerId(), entry.blockId()));
		return true;
	}
}
