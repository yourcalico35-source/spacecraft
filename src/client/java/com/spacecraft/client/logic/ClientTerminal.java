package com.spacecraft.client.logic;

import com.spacecraft.logic.terminal.TerminalDiff;
import com.spacecraft.logic.terminal.TerminalEntry;
import com.spacecraft.logic.terminal.TerminalHeader;
import com.spacecraft.logic.terminal.TerminalUsage;
import com.spacecraft.network.payload.GridTerminalPayload;
import com.spacecraft.network.payload.TerminalUsagePayload;
import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectMaps;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.Minecraft;
import org.jspecify.annotations.Nullable;

/**
 * Contenu de la construction reçu pour un menu ouvert ({@link GridTerminalPayload}, P9 lot 2) : terminal de grille et
 * écrans des blocs logiques (choix des cibles). Copie tenue à jour par les différentiels du serveur ; l'écran ouvert de
 * même numéro est prévenu ({@link Listener}). Le terminal de grille reçoit en plus l'énergie de la construction
 * ({@link TerminalUsagePayload}, 2026-12-22), que son écran relit à chaque image. Thread du client.
 */
public final class ClientTerminal {
	/** Écran qui suit le contenu de la construction de son menu. */
	public interface Listener {
		int terminalContainerId();

		void onTerminal(View view);
	}

	/** Copie côté client. */
	public static final class View {
		private TerminalHeader header = TerminalHeader.EMPTY;
		private final Long2ObjectLinkedOpenHashMap<TerminalEntry> entries = new Long2ObjectLinkedOpenHashMap<>();
		private int version;
		private boolean received;
		private boolean usagePartial;
		private List<TerminalUsage.MemberPower> usageMembers = List.of();
		private List<TerminalUsage.TypeUsage> usageTypes = List.of();
		private final Long2ObjectOpenHashMap<TerminalUsage.BlockUsage> usageBlocks = new Long2ObjectOpenHashMap<>();
		private int usageVersion;

		public TerminalHeader header() {
			return header;
		}

		public List<TerminalEntry> entries() {
			return new ArrayList<>(entries.values());
		}

		public @Nullable TerminalEntry get(long blockId) {
			return entries.get(blockId);
		}

		public int size() {
			return entries.size();
		}

		/** Incrémentée à chaque réception (les écrans refont leurs listes). */
		public int version() {
			return version;
		}

		public boolean received() {
			return received;
		}

		/** Énergie reçue au moins une fois (elle suit la liste d'un tick au premier envoi). */
		public boolean usageReceived() {
			return usageVersion > 0;
		}

		/** Incrémentée à chaque réception de l'énergie, à part de {@link #version} : la liste des blocs n'est pas refaite pour elle. */
		public int usageVersion() {
			return usageVersion;
		}

		/** La construction a trop de blocs à vérifier : tous ne sont pas comptés ({@link TerminalUsage#partial}). */
		public boolean usagePartial() {
			return usagePartial;
		}

		/** Bilan de chaque grille, dans l'ordre des membres de l'en-tête. */
		public List<TerminalUsage.MemberPower> usageMembers() {
			return usageMembers;
		}

		/** Consommation par grille et par type de bloc. */
		public List<TerminalUsage.TypeUsage> usageTypes() {
			return usageTypes;
		}

		/** Consommation des blocs de la liste, par identifiant (un bloc absent n'a pas de consommation). */
		public Long2ObjectMap<TerminalUsage.BlockUsage> usageBlocks() {
			return Long2ObjectMaps.unmodifiable(usageBlocks);
		}
	}

	private static final View EMPTY = new View();
	private static final Map<Integer, View> VIEWS = new HashMap<>();

	private ClientTerminal() {
	}

	public static void register() {
		ClientPlayNetworking.registerGlobalReceiver(GridTerminalPayload.TYPE, (payload, context) -> accept(payload));
		ClientPlayNetworking.registerGlobalReceiver(TerminalUsagePayload.TYPE, (payload, context) -> accept(payload));
		ClientPlayConnectionEvents.DISCONNECT.register((listener, client) -> VIEWS.clear());
	}

	static void accept(GridTerminalPayload payload) {
		View view = VIEWS.computeIfAbsent(payload.containerId(), id -> new View());
		if (payload.full()) {
			view.entries.clear();
		}
		payload.header().ifPresent(header -> view.header = header);
		TerminalDiff.apply(view.entries, payload.upserts(), LongArrayList.wrap(payload.removed()));
		view.version++;
		view.received = true;
		if (Minecraft.getInstance().gui.screen() instanceof Listener listener && listener.terminalContainerId() == payload.containerId()) {
			listener.onTerminal(view);
		}
	}

	static void accept(TerminalUsagePayload payload) {
		// La liste des blocs part toujours avant l'énergie : sans vue, l'écran a été fermé entre-temps.
		View view = VIEWS.get(payload.containerId());
		if (view == null) {
			return;
		}
		if (payload.full()) {
			view.usageBlocks.clear();
		}
		for (long blockId : payload.removed()) {
			view.usageBlocks.remove(blockId);
		}
		for (TerminalUsage.BlockUsage block : payload.upserts()) {
			view.usageBlocks.put(block.blockId(), block);
		}
		view.usagePartial = payload.partial();
		view.usageMembers = payload.members();
		view.usageTypes = payload.types();
		view.usageVersion++;
	}

	/** Contenu reçu pour ce menu (vide tant que rien n'est arrivé). */
	public static View view(int containerId) {
		return VIEWS.getOrDefault(containerId, EMPTY);
	}

	/** Écran fermé : son contenu n'a plus lieu d'être. */
	public static void forget(int containerId) {
		VIEWS.remove(containerId);
	}
}
