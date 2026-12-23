package com.spacecraft.client.remote;

import com.spacecraft.client.hud.GpsHudElement;
import com.spacecraft.client.hud.HudPalette;
import com.spacecraft.client.logic.LogicUi;
import com.spacecraft.network.payload.CameraListPayload;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.remote.camera.CameraRef;
import java.util.List;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.network.chat.Component;
import org.jspecify.annotations.Nullable;

/**
 * Onglet « Caméras » de {@link RemoteControlListScreen} (REMOTE_CONTROL_DESIGN, complément D13 §2, lot 6B) : les caméras que le serveur
 * liste ({@code CameraDirectory}) : locales (construction du poste ou du drone) d'abord, puis celles des constructions liées par
 * antenne, de la plus proche à la plus lointaine. Chaque ligne donne le nom de la caméra et de sa construction, l'état (« à bord »,
 * « chargé », « hors zone ») et, pour une caméra liée, la distance du corps à l'antenne qui relie sur sa portée, avec une barre de
 * signal ; son bouton ouvre la vue ({@code ENTER}) ou joint la station hors zone ({@code JOIN} : le serveur la charge et renvoie la
 * liste). Liste demandée à l'ouverture de l'onglet puis toutes les {@value RemoteControlListScreen#REFRESH_MILLIS} ms. Aucun terminal,
 * aucune barre d'outils, aucun inventaire de l'autre construction : la vue et le verrouillage seulement.
 */
final class CameraListTab {
	private List<CameraListPayload.Entry> entries = List.of();
	private boolean received;
	private long lastRequest = Long.MIN_VALUE;
	/** Le serveur ne sait pas recevoir les demandes : la liste ne viendra jamais. */
	private boolean unsupported;

	CameraListTab() {
		// Écran vide jusqu'à la première liste de cette ouverture : la dernière reçue peut montrer des caméras parties.
	}

	/** Demande la liste à l'ouverture de l'onglet, puis toutes les {@value RemoteControlListScreen#REFRESH_MILLIS} ms. */
	void requestIfDue() {
		long now = System.currentTimeMillis();
		if (lastRequest == Long.MIN_VALUE || now - lastRequest >= RemoteControlListScreen.REFRESH_MILLIS) {
			if (ClientCameraView.requestList()) {
				lastRequest = now;
				unsupported = false;
			} else {
				unsupported = true;
			}
		}
	}

	/** Prochaine demande sans attendre (onglet rouvert). */
	void requestNow() {
		lastRequest = Long.MIN_VALUE;
	}

	void onList(CameraListPayload payload) {
		entries = payload.entries();
		received = true;
	}

	List<CameraListPayload.Entry> entries() {
		return entries;
	}

	/** Ouvre la caméra de la ligne {@code index}, ou joint sa station hors zone ; faux si rien n'a été envoyé. */
	boolean choose(int index) {
		if (index < 0 || index >= entries.size()) {
			return false;
		}
		CameraListPayload.Entry entry = entries.get(index);
		CameraRef ref = entry.ref();
		return entry.loaded() ? ClientCameraView.enter(ref) : ClientCameraView.join(ref);
	}

	/** Libellé du bouton de la ligne : regarder, ou joindre une station hors zone. */
	static Component action(CameraListPayload.Entry entry) {
		return Component.translatable(entry.loaded() ? "gui.spacecraft.remote.view" : "gui.spacecraft.remote.join");
	}

	/** État de la liste (sous elle), sans message d'action. */
	Component status() {
		if (unsupported && !received) {
			return Component.translatable("gui.spacecraft.remote.status.unavailable");
		}
		if (!received && entries.isEmpty()) {
			return Component.translatable("gui.spacecraft.remote.status.cameras.searching");
		}
		return entries.isEmpty() ? Component.translatable("gui.spacecraft.remote.status.cameras.none")
			: Component.translatable("gui.spacecraft.remote.status.cameras.count", entries.size());
	}

	boolean failed() {
		return unsupported && !received;
	}

	/** Une ligne : caméra et construction, état à droite ; dessous, distance (sur portée et signal pour une caméra liée). */
	static void extractLine(GuiGraphicsExtractor graphics, Font font, CameraListPayload.Entry entry, int x, int y, int textWidth, int signalMinWidth) {
		String stateKey = entry.local() ? "gui.spacecraft.remote.state.local" : entry.loaded() ? "gui.spacecraft.remote.state.loaded"
			: "gui.spacecraft.remote.state.far";
		Component state = Component.translatable(stateKey);
		int stateWidth = font.width(state);
		graphics.text(font, state, x + textWidth - stateWidth, y + 3, entry.loaded() ? LogicUi.GOOD : LogicUi.AMBER, false);
		graphics.text(font, LogicUi.trim(font, title(entry), textWidth - stateWidth - 6), x, y + 3, LogicUi.TEXT, false);
		if (entry.local()) {
			graphics.text(font, GpsHudElement.formatDistance(entry.distance()), x, y + 13, LogicUi.TEXT_DIM, false);
			return;
		}
		double signal = entry.range() > 0 ? 1.0 - (double) entry.distance() / entry.range() : 0.0;
		int color = signal > 0.2 ? LogicUi.AMBER : LogicUi.BAD;
		String distance = GpsHudElement.formatDistance(entry.distance()) + " / " + GpsHudElement.formatDistance(entry.range());
		graphics.text(font, distance, x, y + 13, LogicUi.TEXT_DIM, false);
		int barX = x + font.width(distance) + 6;
		HudPalette.bar(graphics, barX, y + 15, Math.max(signalMinWidth, x + textWidth - barX), signal, color);
	}

	/** « Caméra — Construction » ; hors zone, la construction seule (ses caméras ne sont pas encore connues). */
	static String title(CameraListPayload.Entry entry) {
		String construction = construction(entry);
		if (!entry.loaded()) {
			return construction;
		}
		String camera = entry.name().isEmpty() ? ModBlocks.CAMERA.getName().getString() : entry.name();
		return construction.isEmpty() ? camera : camera + " — " + construction;
	}

	/** Nom de la construction : envoyé, sinon « Station » pour une caméra du monde liée ; vide pour une locale sans nom. */
	static String construction(CameraListPayload.Entry entry) {
		if (!entry.construction().isEmpty()) {
			return entry.construction();
		}
		if (entry.local()) {
			return "";
		}
		return entry.ref() instanceof CameraRef.World ? Component.translatable("gui.spacecraft.remote.station").getString()
			: Component.translatable("hud.spacecraft.camera.ship").getString();
	}

	/** Entrée de la caméra {@code ref} (tests), ou null. */
	CameraListPayload.@Nullable Entry entry(CameraRef ref) {
		for (CameraListPayload.Entry entry : entries) {
			if (entry.ref().equals(ref)) {
				return entry;
			}
		}
		return null;
	}
}
