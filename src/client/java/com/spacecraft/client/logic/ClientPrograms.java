package com.spacecraft.client.logic;

import com.spacecraft.network.payload.ProgramSourcePayload;
import com.spacecraft.registry.ModMenus;
import java.util.HashMap;
import java.util.Map;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.MenuScreens;
import org.jspecify.annotations.Nullable;

/**
 * Client du bloc programmable (P9, lot 6) : écran de l'éditeur, sources reçues du serveur ({@link ProgramSourcePayload})
 * par numéro de menu (une source arrivée avant l'ouverture de l'écran est gardée pour lui), envoi des enregistrements.
 * Thread du client.
 */
public final class ClientPrograms {
	/** Écran qui suit la source de son menu. */
	public interface SourceListener {
		int sourceContainerId();

		void onSource(String source);
	}

	private static final Map<Integer, String> SOURCES = new HashMap<>();

	private ClientPrograms() {
	}

	public static void initialize() {
		MenuScreens.register(ModMenus.PROGRAMMABLE_BLOCK, ProgramEditorScreen::new);
		ClientPlayNetworking.registerGlobalReceiver(ProgramSourcePayload.TYPE, (payload, context) -> accept(payload));
		ClientPlayConnectionEvents.DISCONNECT.register((listener, client) -> SOURCES.clear());
	}

	static void accept(ProgramSourcePayload payload) {
		SOURCES.put(payload.containerId(), payload.source());
		if (Minecraft.getInstance().gui.screen() instanceof SourceListener listener && listener.sourceContainerId() == payload.containerId()) {
			listener.onSource(payload.source());
		}
	}

	/** Dernière source reçue pour ce menu, ou null. */
	public static @Nullable String source(int containerId) {
		return SOURCES.get(containerId);
	}

	public static void forget(int containerId) {
		SOURCES.remove(containerId);
	}

	/** Envoie la source au serveur (qui valide et recompile). */
	public static void save(int containerId, String source) {
		if (source.length() <= ProgramSourcePayload.MAX_CHARS && ClientPlayNetworking.canSend(ProgramSourcePayload.TYPE)) {
			ClientPlayNetworking.send(new ProgramSourcePayload(containerId, source));
		}
	}
}
