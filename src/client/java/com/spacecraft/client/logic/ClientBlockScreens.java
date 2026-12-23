package com.spacecraft.client.logic;

import com.spacecraft.network.payload.BlockConfigPayload;
import com.spacecraft.network.payload.BlockScreenStatePayload;
import com.spacecraft.network.payload.BlockSettingsPayload;
import com.spacecraft.network.payload.BlockSettingsResultPayload;
import com.spacecraft.logic.config.ConfigValue;
import com.spacecraft.logic.config.SettingsCopyService;
import java.util.HashMap;
import java.util.Map;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.Minecraft;
import net.minecraft.nbt.CompoundTag;
import org.jspecify.annotations.Nullable;

/**
 * États d'écran de blocs reçus du serveur ({@link BlockScreenStatePayload}, P9 lot S), par numéro de menu : l'écran ouvert
 * est prévenu ({@link StateListener}) ; un état arrivé juste avant l'ouverture de l'écran est gardé pour lui. Retient aussi, d'un
 * écran à l'autre, de quel bloc viennent les réglages copiés ({@link #copiedBlock}) : on copie dans l'écran d'une roue, on colle
 * dans celui d'une autre. Thread du client.
 */
public final class ClientBlockScreens {
	/** Écran qui suit l'état de son menu. */
	public interface StateListener {
		int stateContainerId();

		void onState(CompoundTag state);

		/** Résultat d'une copie, d'un collage ou d'un « Appliquer à tous » demandé depuis ce menu ; ignoré par défaut. */
		default void onSettingsResult(SettingsCopyService.Result result) {
		}
	}

	private static final Map<Integer, CompoundTag> STATES = new HashMap<>();
	/** Identifiant du bloc dont le serveur garde les réglages copiés, vide sans copie. */
	private static String copiedBlock = "";

	private ClientBlockScreens() {
	}

	public static void register() {
		ClientPlayNetworking.registerGlobalReceiver(BlockScreenStatePayload.TYPE, (payload, context) -> accept(payload));
		ClientPlayNetworking.registerGlobalReceiver(BlockSettingsResultPayload.TYPE, (payload, context) -> accept(payload));
		ClientPlayConnectionEvents.DISCONNECT.register((listener, client) -> {
			STATES.clear();
			// Le serveur oublie lui aussi les réglages copiés à la déconnexion.
			copiedBlock = "";
		});
	}

	static void accept(BlockScreenStatePayload payload) {
		STATES.put(payload.containerId(), payload.state());
		if (Minecraft.getInstance().gui.screen() instanceof StateListener listener && listener.stateContainerId() == payload.containerId()) {
			listener.onState(payload.state());
		}
	}

	/** Le bloc copié est retenu même si l'écran qui l'a demandé est déjà fermé ; le bandeau, lui, n'est que pour cet écran. */
	static void accept(BlockSettingsResultPayload payload) {
		copiedBlock = payload.copied();
		if (Minecraft.getInstance().gui.screen() instanceof StateListener listener && listener.stateContainerId() == payload.containerId()) {
			listener.onSettingsResult(payload.result());
		}
	}

	/** Identifiant du bloc dont les réglages sont copiés ({@code BlockConfigService#BLOCK}), vide sans copie. */
	public static String copiedBlock() {
		return copiedBlock;
	}

	/** Dernier état reçu pour ce menu, ou null. */
	public static @Nullable CompoundTag state(int containerId) {
		return STATES.get(containerId);
	}

	/** Écran fermé : son état n'a plus lieu d'être. */
	public static void forget(int containerId) {
		STATES.remove(containerId);
	}

	/** Envoie un réglage au serveur (validé là-bas). */
	public static void send(int containerId, int fieldId, ConfigValue value) {
		if (ClientPlayNetworking.canSend(BlockConfigPayload.TYPE)) {
			ClientPlayNetworking.send(new BlockConfigPayload(containerId, fieldId, value));
		}
	}

	/** Demande au serveur de copier les réglages du bloc de ce menu, de les coller sur lui ou de les donner à tous ceux de son type. */
	public static void sendSettings(int containerId, BlockSettingsPayload.Op op) {
		if (ClientPlayNetworking.canSend(BlockSettingsPayload.TYPE)) {
			ClientPlayNetworking.send(new BlockSettingsPayload(containerId, op));
		}
	}
}
