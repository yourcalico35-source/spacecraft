package com.spacecraft.client.hud;

import com.spacecraft.client.ClientSettings;
import com.spacecraft.client.ModUiScale;
import com.spacecraft.client.input.ModKeyMappings;
import java.nio.file.Path;
import java.util.Map;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElement;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;

/**
 * Interfaces du mod masquées ou affichées (touche {@link ModKeyMappings#HUD_TOGGLE}, F7 par défaut), choix du joueur mémorisé
 * entre les parties dans {@code config/spacecraft-client.properties} ({@value #KEY_HIDDEN}).
 *
 * <p>Masqués : tous les éléments de HUD du mod, enveloppés à leur inscription par {@link #gated} — panneaux de la combinaison
 * et du pilote, panneau de navigation de l'espace, marqueurs GPS (quel que soit l'état de la touche N, qui reste le sien au
 * retour), alertes de la combinaison, indications près du réticule (construction, projection, panneau de boutons) — et la
 * barre d'outils du poste, qui rend sa place à la barre vanilla ({@code ToolbarHud}) : les chiffres déclenchent toujours les
 * emplacements du poste, et le numéro d'une barre qu'on vient de choisir (Ctrl + chiffre) s'affiche deux secondes. Restent le HUD vanilla (F1 le masque, avec celui du mod), les écrans, les rendus dans le monde (aperçu
 * de l'outil de construction, hologrammes, contours) et le bip des alertes critiques ({@link SuitAlerts#tick}) : on n'entend
 * l'asphyxie venir que par lui quand le HUD est masqué.
 *
 * <p>La touche ne compte qu'en jeu, aussi au poste de pilotage et en jetpack : vanilla ne transmet pas les touches aux
 * {@code KeyMapping} quand un écran est ouvert (inventaire, terminal, champ de saisie), comme pour les autres touches du mod.
 * Le choix survivant aux redémarrages, un rappel s'affiche en arrivant dans une partie interfaces masquées (« Interfaces du mod
 * masquées (F7 pour les afficher) ») : sans lui, un joueur qui a oublié pourrait croire le mod en panne.
 *
 * <p>La même enveloppe dessine ces éléments à l'échelle choisie pour le HUD du mod ({@link ModUiScale}, menu Options). La barre
 * d'outils du poste, qui n'y passe pas, garde celle de Minecraft : elle prend la place de la barre vanilla.
 */
public final class ModHud {
	static final String KEY_HIDDEN = "hudHidden";
	private static boolean hidden;
	/** Partie rejointe : rappel à afficher dès que le joueur voit le jeu (écran de chargement fermé). */
	private static boolean remind;

	private ModHud() {
	}

	/** Relit le choix mémorisé et branche la touche (après {@link ModKeyMappings#initialize}). */
	public static void initialize() {
		reload();
		ClientPlayConnectionEvents.JOIN.register((listener, sender, client) -> remind = true);
		ClientTickEvents.END_CLIENT_TICK.register(ModHud::tick);
	}

	private static void tick(Minecraft minecraft) {
		while (ModKeyMappings.HUD_TOGGLE.consumeClick()) {
			setHidden(!hidden);
			if (minecraft.player != null) {
				minecraft.player.sendOverlayMessage(Component.translatable(hidden ? "message.spacecraft.hud.hidden" : "message.spacecraft.hud.shown"));
			}
			remind = false;
		}
		if (remind && minecraft.player != null && minecraft.gui.screen() == null) {
			remind = false;
			if (hidden) {
				minecraft.player.sendOverlayMessage(ModKeyMappings.HUD_TOGGLE.isUnbound() ? Component.translatable("message.spacecraft.hud.hidden")
					: Component.translatable("message.spacecraft.hud.hidden_reminder", ModKeyMappings.HUD_TOGGLE.getTranslatedKeyMessage()));
			}
		}
	}

	/** Les interfaces du mod sont-elles masquées par le joueur ? */
	public static boolean hidden() {
		return hidden;
	}

	/** Masque ou affiche les interfaces du mod et mémorise le choix. */
	public static void setHidden(boolean value) {
		hidden = value;
		save(value);
	}

	/** Élément de HUD du mod à l'échelle choisie par le joueur, qui ne dessine rien tant que les interfaces du mod sont masquées. */
	public static HudElement gated(HudElement element) {
		return (graphics, deltaTracker) -> {
			if (!hidden) {
				ModUiScale.atHudScale(graphics, () -> element.extractRenderState(graphics, deltaTracker));
			}
		};
	}

	/** Fichier des réglages du client (dossier {@code config} du jeu), partagé avec la caméra ({@link ClientSettings}). */
	public static Path file() {
		return ClientSettings.file();
	}

	/** Relit le fichier : interfaces affichées s'il manque, s'il est illisible ou sans la clé. */
	public static void reload() {
		hidden = ClientSettings.getBoolean(ClientSettings.read(), KEY_HIDDEN, false);
	}

	/** Écrit le choix en gardant les autres clés du fichier ({@link ClientSettings#write}) ; un échec vaut pour la session. */
	private static void save(boolean value) {
		ClientSettings.write(Map.of(KEY_HIDDEN, Boolean.toString(value)));
	}
}
