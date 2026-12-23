package com.spacecraft.client.render.ship;

import com.mojang.blaze3d.opengl.GlStateManager;
import com.spacecraft.client.particle.ThrusterSparkParticle;
import com.spacecraft.client.render.RenderBackend;
import com.spacecraft.client.ship.ThrusterSparks;
import com.spacecraft.registry.ModParticles;
import net.fabricmc.fabric.api.client.particle.v1.ParticleProviderRegistry;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents;
import org.lwjgl.opengl.GL11;

/**
 * Effets de poussée côté rendu (THRUSTER_EFFECTS_DESIGN §4) : inscription des pièces ({@link ThrusterPlumeRenderer} pour les panaches,
 * {@link AtmosphericRotorRenderer} pour les hélices), bornes de l'image et rétablissement de l'état OpenGL. Les étincelles
 * ({@code ThrusterSparks}) et l'avance par tick ({@code ClientThrust}) suivent le même interrupteur.
 *
 * <p>Image : les compteurs et le budget de bouches repartent à zéro au début de l'extraction des entités (première extraction après
 * {@code END_EXTRACTION} de l'image précédente ; la passe d'ombre d'Iris, qui réextrait après, n'a pas de panache) ; les mesures de
 * l'image sont relevées à {@code END_MAIN}.
 *
 * <p>Masque de profondeur (règle de Distant Horizons, P6C_DESIGN) : les flammes ({@code FlameRenderType}, sans écriture de
 * profondeur) et le voile ({@code debugQuads}) laissent {@code glDepthMask(false)} comme tout pipeline translucide vanilla ; blaze3d le remet au pipeline suivant, mais un rendu en OpenGL
 * direct qui suivrait sans le remettre n'écrirait plus la profondeur. Une image où un panache ou une lueur d'hélice a été soumis le
 * rend donc juste après le dessin de la passe translucide : à {@code AFTER_TRANSLUCENT_FEATURES} depuis 26.2, injecté après
 * {@code PreparedFrame#executeTranslucent}, qui dessine la géométrie translucide (en 26.1, il précédait le {@code endBatch} qui la
 * dessinait, d'où {@code BEFORE_GIZMOS} ; en 26.2, {@code BEFORE_GIZMOS} est appelé pendant la collecte des soumissions, avant tout
 * dessin de l'image) ; sans effet si le masque est déjà vrai (cache de {@link GlStateManager}). Sonde de test : l'état OpenGL réel lu juste
 * après ({@link #setProbeDepthMask}). Sous OpenGL seulement ({@link RenderBackend}) : sous Vulkan (backend expérimental de 26.2),
 * pas de contexte OpenGL, ni masque à remettre ni état à lire.
 *
 * <p>Repli global, au lancement : {@code -Dspacecraft.thrusterEffects=false} coupe tout : aucune pièce inscrite (ni panache, ni hélice
 * tournante), aucun tick de {@code ClientThrust}, aucune étincelle, boîte d'élagage des vaisseaux inchangée, et les quads d'hélice
 * restent dans le maillage des vaisseaux (hélice fixe, comme avant les effets).
 */
public final class ThrusterEffects {
	/** Propriété système : {@code false} coupe les effets de poussée (lue une fois, au lancement). */
	public static final String PROPERTY = "spacecraft.thrusterEffects";
	private static final boolean ENABLED = !"false".equalsIgnoreCase(System.getProperty(PROPERTY, "true"));
	private static boolean probeDepthMask;
	/** Masque de profondeur OpenGL lu après le rétablissement, dans la dernière image où un effet a été soumis (null : jamais). */
	private static Boolean depthMaskAfterRestore;
	private static int restoredFrames;

	private ThrusterEffects() {
	}

	public static void initialize() {
		// Fournisseurs des étincelles et braises (§4.3) : inscrits même effets coupés (types du registre commun, textures chargées).
		ParticleProviderRegistry.getInstance().register(ModParticles.ION_SPARK, ThrusterSparkParticle.Provider::new);
		ParticleProviderRegistry.getInstance().register(ModParticles.HYDROGEN_EMBER, ThrusterSparkParticle.Provider::new);
		if (!ENABLED) {
			return;
		}
		ShipPartRenderers.register(new ThrusterPlumeRenderer());
		ShipPartRenderers.register(new AtmosphericRotorRenderer());
		LevelRenderEvents.END_EXTRACTION.register(context -> ThrusterPlumeRenderer.extractionEnded());
		LevelRenderEvents.AFTER_TRANSLUCENT_FEATURES.register(context -> restoreDepthMask());
		LevelRenderEvents.END_MAIN.register(context -> ThrusterPlumeRenderer.endFrame());
		// Étincelles et braises : relevées pendant l'avance de ClientThrust, émises à la fin de son tick (budget réparti).
		ThrusterSparks.initialize();
	}

	/** Effets actifs (panaches, hélices tournantes, étincelles) : réglage du lancement. */
	public static boolean enabled() {
		return ENABLED;
	}

	private static void restoreDepthMask() {
		if (!ThrusterPlumeRenderer.takeSubmitted() || !RenderBackend.isOpenGl()) {
			return;
		}
		GlStateManager._depthMask(true);
		restoredFrames++;
		if (probeDepthMask) {
			// Lu dans l'état OpenGL lui-même (pas le cache) : ce que verra un rendu en OpenGL direct juste après.
			depthMaskAfterRestore = GL11.glGetBoolean(GL11.GL_DEPTH_WRITEMASK);
		}
	}

	/** Sonde du masque de profondeur (tests) : lue après le rétablissement des images où un effet additif est soumis. */
	public static void setProbeDepthMask(boolean probe) {
		probeDepthMask = probe;
		depthMaskAfterRestore = null;
	}

	/** Masque de profondeur lu par la sonde (null : aucune image mesurée). */
	public static Boolean depthMaskAfterRestore() {
		return depthMaskAfterRestore;
	}

	/** Images où le masque a été rendu depuis le lancement (tests ; jamais sous Vulkan). */
	public static int restoredFrames() {
		return restoredFrames;
	}
}
