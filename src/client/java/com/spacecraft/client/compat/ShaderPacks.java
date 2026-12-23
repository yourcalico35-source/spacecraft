package com.spacecraft.client.compat;

import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.spacecraft.SpaceCraft;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.renderer.RenderPipelines;
import org.jspecify.annotations.Nullable;

/**
 * Pack de shaders Iris actif ? (caméra, lot 5 : le contour du vaisseau caché passe par le type de rendu {@code OUTLINE}
 * vanilla, qu'un pack remplace ou ignore ; il est coupé dans ce cas.) Sans dépendance de compilation : l'API publique d'Iris
 * ({@code net.irisshaders.iris.api.v0.IrisApi#getInstance().isShaderPackInUse()}, vérifiée par {@code javap} dans
 * {@code iris-fabric-1.11.4+mc26.1.2} et {@code +mc26.2}) est résolue une fois par réflexion, puis appelée par une poignée liée mise en cache ;
 * le pack pouvant changer en jeu, la valeur est relue à chaque appel (un accès de champ chez Iris). Sans Iris : toujours faux.
 * Si l'API manque ou échoue alors qu'Iris est chargé, on suppose un pack actif (prudence : pas de contour) et on le journalise
 * une fois. Thread de rendu.
 *
 * <p>Passe d'ombre (effets de poussée, THRUSTER_EFFECTS_DESIGN §4.1) : {@code IrisApi#isRenderingShadowPass()} (même API publique,
 * {@code iris-fabric-1.11.4+mc26.1.2}), par la même réflexion : un pack qui dessine les entités dans sa carte d'ombre n'y reçoit pas
 * les panaches (lumière additive, sans ombre). Sans Iris, ou API muette : faux (les panaches restent dessinés).
 *
 * <p>Programme des flammes (portage 26.2) : voir {@link #drawLikeDragonRays(RenderPipeline)}.
 */
public final class ShaderPacks {
	private static final String IRIS_API = "net.irisshaders.iris.api.v0.IrisApi";
	private static final String IRIS_PROGRAM = "net.irisshaders.iris.api.v0.IrisProgram";
	/** Table interne des programmes d'Iris (pas d'API publique pour {@code lightning}). */
	private static final String IRIS_PIPELINES = "net.irisshaders.iris.pipeline.IrisPipelines";

	private static boolean resolved;
	/** {@code isShaderPackInUse()} liée à l'instance de l'API, ou null (pas d'Iris, ou API introuvable). */
	private static @Nullable MethodHandle inUse;
	/** {@code isRenderingShadowPass()} liée à l'instance de l'API, ou null. */
	private static @Nullable MethodHandle shadowPass;
	/** Iris chargé mais API inutilisable : on suppose un pack actif. */
	private static boolean unknown;

	private ShaderPacks() {
	}

	/** Vrai si un pack de shaders Iris est actif (ou si Iris est chargé et que son API ne répond pas). */
	public static boolean inUse() {
		if (!resolved) {
			resolve();
		}
		MethodHandle handle = inUse;
		if (handle == null) {
			return unknown;
		}
		try {
			return (boolean) handle.invokeExact();
		} catch (Throwable error) {
			inUse = null;
			unknown = true;
			SpaceCraft.LOGGER.warn("API d'Iris inutilisable ({}) : contour du vaisseau coupé par prudence", error.toString());
			return true;
		}
	}

	/** Vrai pendant la passe d'ombre d'un pack de shaders Iris ; faux sans Iris ou si l'API ne répond pas. */
	public static boolean renderingShadowPass() {
		if (!resolved) {
			resolve();
		}
		MethodHandle handle = shadowPass;
		if (handle == null) {
			return false;
		}
		try {
			return (boolean) handle.invokeExact();
		} catch (Throwable error) {
			shadowPass = null;
			SpaceCraft.LOGGER.warn("API d'Iris inutilisable ({}) : passe d'ombre supposée absente", error.toString());
			return false;
		}
	}

	/**
	 * Fait dessiner {@code own} par un pack de shaders Iris avec les programmes du {@code DRAGON_RAYS} vanilla, comme les flammes de
	 * 26.1 qui l'utilisaient directement. Sans pack, Iris ne remplace aucun shader : cet enregistrement n'y change rien. Avec un pack, un
	 * pipeline inconnu d'Iris garde son shader vanilla au lieu du programme du pack (« Missing program … in override list »). À appeler
	 * une fois, avant le premier dessin de {@code own} : Iris lit sa table quand le {@code GlDevice} compile le pipeline
	 * ({@code MixinShaderManager_Overrides}).
	 *
	 * <p>Iris ({@code iris-fabric-1.11.4+mc26.2}, lu par {@code javap}) associe {@code DRAGON_RAYS} à {@code ShaderKey.LIGHTNING}
	 * (programme {@code lightning}, sans test alpha, brouillard par sommet, pleine lumière) et, en passe d'ombre, à
	 * {@code SHADOW_LIGHTNING}. Aucune valeur de {@code IrisProgram} n'y mène : {@code IrisApi#assignPipeline} passe par
	 * {@code ShaderKey.findBestMatch(pipeline, ProgramId.fromAPI(programme))}, et {@code fromAPI} ne produit jamais {@code Lightning}.
	 * D'où l'appel interne {@code IrisPipelines.copyPipeline(DRAGON_RAYS, own)}, statique et public, qui recopie les deux associations.
	 *
	 * <p>Si cet appel interne disparaît : {@code IrisProgram.BASIC} par l'API publique. C'est le seul programme général dont
	 * {@code findBestMatch} trouve une clé au format {@code POSITION_COLOR} des flammes ({@code BASIC_COLOR}) ; pour
	 * {@code EMISSIVE_ENTITIES}, {@code BEACON_BEAM} ou {@code ENTITIES_TRANSLUCENT}, il retombe sur la première clé du programme, d'un
	 * autre format de sommet (attributs absents du tampon) ; {@code SKY_BASIC} et {@code CLOUDS} visent le ciel et les nuages, que les
	 * packs traitent à part. {@code BASIC_COLOR} diffère toutefois de {@code LIGHTNING} : brouillard coupé, éclairage par carte de
	 * lumière. Aucune des deux voies : avertissement, et le pack dessine les flammes avec le shader vanilla. Thread de rendu.
	 */
	public static void drawLikeDragonRays(RenderPipeline own) {
		if (!FabricLoader.getInstance().isModLoaded("iris")) {
			return;
		}
		MethodHandles.Lookup lookup = MethodHandles.publicLookup();
		try {
			Class<?> pipelines = Class.forName(IRIS_PIPELINES);
			lookup.findStatic(pipelines, "copyPipeline", MethodType.methodType(void.class, RenderPipeline.class, RenderPipeline.class))
				.invoke(RenderPipelines.DRAGON_RAYS, own);
			return;
		} catch (Throwable error) {
			SpaceCraft.LOGGER.warn("Table interne d'Iris inaccessible ({}) : {} passe par le programme basic de l'API publique",
				error.toString(), own.getLocation());
		}
		try {
			Class<?> api = Class.forName(IRIS_API);
			Class<?> program = Class.forName(IRIS_PROGRAM);
			Object instance = lookup.findStatic(api, "getInstance", MethodType.methodType(api)).invoke();
			Object basic = lookup.findStaticGetter(program, "BASIC", program).invoke();
			lookup.findVirtual(api, "assignPipeline", MethodType.methodType(void.class, RenderPipeline.class, program))
				.invoke(instance, own, basic);
		} catch (Throwable error) {
			SpaceCraft.LOGGER.warn("API d'Iris inutilisable ({}) : {} gardera son shader vanilla sous un pack", error.toString(),
				own.getLocation());
		}
	}

	private static void resolve() {
		resolved = true;
		if (!FabricLoader.getInstance().isModLoaded("iris")) {
			return;
		}
		try {
			Class<?> api = Class.forName(IRIS_API);
			MethodHandles.Lookup lookup = MethodHandles.publicLookup();
			Object instance = lookup.findStatic(api, "getInstance", MethodType.methodType(api)).invoke();
			inUse = lookup.findVirtual(api, "isShaderPackInUse", MethodType.methodType(boolean.class)).bindTo(instance);
		} catch (Throwable error) {
			unknown = true;
			SpaceCraft.LOGGER.warn("API d'Iris introuvable ({}) : contour du vaisseau coupé par prudence", error.toString());
		}
		// Résolue à part : une API sans passe d'ombre ne coupe pas le contour, et inversement.
		try {
			Class<?> api = Class.forName(IRIS_API);
			MethodHandles.Lookup lookup = MethodHandles.publicLookup();
			Object instance = lookup.findStatic(api, "getInstance", MethodType.methodType(api)).invoke();
			shadowPass = lookup.findVirtual(api, "isRenderingShadowPass", MethodType.methodType(boolean.class)).bindTo(instance);
		} catch (Throwable error) {
			SpaceCraft.LOGGER.warn("API d'Iris sans passe d'ombre lisible ({}) : panaches des propulseurs gardés dans toutes les passes",
				error.toString());
		}
	}
}
