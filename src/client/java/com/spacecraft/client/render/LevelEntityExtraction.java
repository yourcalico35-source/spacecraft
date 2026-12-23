package com.spacecraft.client.render;

import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents;
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents;

/**
 * Fenêtre d'extraction des entités du niveau, à chaque image : les données de rendu propres au monde (orientation du
 * vaisseau porteur {@code SHIP_FRAME}, vrais pieds, lumière interne, orientation libre {@code BODY} ; mixin K6) ne
 * s'appliquent qu'aux états extraits pour le niveau, jamais à ceux d'une interface. {@code InventoryScreen#extractRenderState}
 * appelle le même {@code EntityRenderer#createRenderState(entity, 1)} pour la poupée de l'inventaire (vanilla l.139) : sans
 * ce drapeau, elle prendrait le roulis du joueur (et la pose du vaisseau), tournée autour d'un œil à 1,62 bloc, hors de son
 * cadre.
 *
 * <p>Ordre d'une image ({@code GameRenderer#extract}) : {@code extractCamera} ({@code Camera#extractRenderState}, seulement
 * si le niveau est rendu) → {@code LevelRenderer#extractLevel} (entités) → {@code END_EXTRACTION} (Fabric, retour de
 * {@code extractLevel}) → {@code extractGui} (écrans), puis le dessin. Le drapeau est levé en tête de
 * {@code Camera#extractRenderState} (mixin M5, même cible) et baissé à {@code END_EXTRACTION}. Ce n'est pas le seul appel :
 * Iris (packs de shaders) rappelle {@code Camera#extractRenderState} puis extrait les entités pour la passe d'ombre
 * ({@code ShadowRenderer#renderShadows}, pendant {@code renderLevel}, après {@code END_EXTRACTION}) : les ombres reçoivent
 * bien les données du monde, et le drapeau est aussi baissé à {@code END_MAIN} (fin de la passe principale), avant le tick
 * suivant (paquets, {@code ItemPickupParticle}…). Il l'est enfin avant l'extraction de tout écran, au cas où un moteur de
 * rendu tiers sauterait {@code END_EXTRACTION}. Aucune nouvelle cible de mixin. Thread de rendu seulement.
 */
public final class LevelEntityExtraction {
	private static boolean active;
	/** Extractions hors fenêtre qui auraient reçu des données du monde (tests : la poupée de l'inventaire est bien droite). */
	public static int skippedOutsideLevel;

	private LevelEntityExtraction() {
	}

	public static void initialize() {
		LevelRenderEvents.END_EXTRACTION.register(context -> active = false);
		LevelRenderEvents.END_MAIN.register(context -> active = false);
		ScreenEvents.AFTER_INIT.register((client, screen, width, height) ->
			ScreenEvents.beforeExtract(screen).register((current, graphics, mouseX, mouseY, tickProgress) -> active = false));
	}

	/** Début de l'extraction du niveau (mixin M5, tête de {@code Camera#extractRenderState}). */
	public static void begin() {
		active = true;
	}

	/** Fin de l'extraction des entités du niveau. */
	public static void end() {
		active = false;
	}

	/** Vrai pendant l'extraction des entités du niveau (pas pour une poupée d'interface ni un appel isolé). */
	public static boolean isActive() {
		return active;
	}
}
