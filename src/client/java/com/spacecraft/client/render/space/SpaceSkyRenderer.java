package com.spacecraft.client.render.space;

import com.mojang.blaze3d.PrimitiveTopology;
import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.buffers.GpuBufferSlice;
import com.mojang.blaze3d.opengl.GlStateManager;
import com.mojang.blaze3d.pipeline.BlendFunction;
import com.mojang.blaze3d.pipeline.ColorTargetState;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.systems.RenderPass;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.GpuSampler;
import com.mojang.blaze3d.textures.GpuTextureView;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.spacecraft.SpaceCraft;
import com.spacecraft.client.render.RenderBackend;
import com.spacecraft.client.space.ClientEarth;
import com.spacecraft.space.earth.EarthFace;
import com.spacecraft.space.earth.EarthLayout;
import com.spacecraft.space.earth.EarthLight;
import com.spacecraft.space.earth.EarthMapping;
import com.spacecraft.space.earth.EarthShells;
import com.spacecraft.space.sky.LavaSun;
import com.spacecraft.space.slice.SpaceSlices;
import com.spacecraft.space.solar.SunDirection;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.function.Consumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.BindGroupLayouts;
import net.minecraft.client.renderer.DynamicUniforms;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Matrix4fStack;
import org.joml.Vector3f;
import org.joml.Vector3fc;
import org.joml.Vector4f;
import org.jspecify.annotations.Nullable;
import org.lwjgl.opengl.GL11;
import org.lwjgl.system.MemoryStack;

/**
 * Ciel de l'espace (P6C_DESIGN §H) : le Soleil et la Terre, vus depuis toutes les tranches. Fabric 26.1 n'a pas d'API de
 * ciel : le dessin est appelé par le mixin M13c ({@code SkyRenderer#renderSunMoonAndStars}, TAIL), juste après les étoiles,
 * dans la passe du ciel (avant la passe principale : ce qui est devant la Terre passe par-dessus, ce qui est derrière est
 * caché par le masque de profondeur ; les LOD de Distant Horizons passent par-dessus), avec la matrice de vue
 * empilée ({@code RenderSystem.getModelViewStack()}, axes du monde, œil à l'origine). Le disque du soleil vanilla est
 * annulé par M13b. Repli : {@link #renderAtStartMain} dessine au début de la passe principale ({@code START_MAIN}) ; il
 * s'active par la propriété système {@code -Dspacecraft.skyFallback=true}.
 *
 * <p><b>Ordre</b> : Voie lactée ({@link GalaxySky} : cube du fond centré sur l'œil, puis les étoiles), Soleil, Terre, nuages,
 * couches d'atmosphère, puis le masque de profondeur de la Terre ({@link EarthDepthMask} : le vrai cube, en profondeur seulement,
 * qui cache au pixel près ce qui est derrière l'imposteur). Sans test de profondeur, l'ordre fait tout : le fond et les étoiles,
 * dessinés en premier, sont cachés par le Soleil et la Terre.
 * Pipelines sans brouillard ni test de profondeur : {@code END_SKY} vanilla (position, UV, couleur ; mélange translucide) pour le
 * Soleil, la Terre et les nuages ; {@link #ADDITIVE} (mêmes shaders vanilla, mélange additif {@code OVERLAY}, sans élimination des
 * faces) pour le fond de la Voie lactée (ajouté au noir du ciel, il revient à un dessin opaque) et les étoiles ;
 * {@link #ADDITIVE_CULLED} (le même, faces arrière éliminées) pour l'atmosphère ; pipeline dédié, en profondeur seulement, pour
 * le masque. Quatre changements de pipeline par image, comme avant la Voie lactée (chacun coûte sous Iris).
 *
 * <p><b>Six dessins au plus, six transformations écrites d'un coup</b> (19 et 19 avant le 2026-12-04) : sous Sodium, le pilote
 * NVIDIA travaille sans son optimisation multithread et chaque appel OpenGL coûte sur le thread de rendu ; chaque dessin refait
 * aussi tout {@code GlCommandEncoder#trySetup} (texture, échantillonneur, {@code glDrawBuffers}, ciseau), et Sodium désactive
 * {@code GL_ARB_buffer_storage} : chaque {@code writeTransform} mappe, vide et démappe le tampon. Chaque objet est donc <b>un seul
 * dessin</b> de son tampon entier, placé par la matrice de modèle-vue : Voie lactée, Soleil, Terre, nuages, les trois couches
 * d'atmosphère (un tampon de trois cubes déjà agrandis) et le masque. Les faces ne sont plus choisies sur le CPU :
 * l'élimination des faces arrière par le pipeline garde exactement les faces dont l'œil est devant le plan, ce que le CPU testait
 * (et compte encore pour {@link SpaceSkyStats} ; {@code ImposterCullingTest}). La lumière du Soleil sur la Terre, les nuages et
 * l'atmosphère ({@link EarthLight}), qui ne dépend que de sa direction, est cuite dans les couleurs des sommets, réécrites
 * seulement quand l'angle du soleil change (il est fixe dans l'espace : une seule écriture, à la première image,
 * {@link SpaceSkyState}), comme le quad du Soleil ; ce qui dépend de la
 * distance (à l'approche : effacement des nuages et de l'atmosphère, lumière rendue neutre) reste dans le
 * {@code ColorModulator}. Toutes les transformations de l'image sont écrites en un seul mappage
 * ({@code DynamicUniforms#writeTransforms}), avant la passe. Ce qui reste (mesuré sous Sodium et Iris, P6C_DESIGN « Dessins du
 * ciel regroupés ») tient surtout à la passe elle-même : son premier dessin (~20 µs), chaque changement de pipeline (4 à 6 µs de
 * plus qu'un dessin ordinaire), sa création et sa fermeture (~8 µs chacune).
 *
 * <p>Ordre et mélange inchangés par le regroupement : les faces d'un cube convexe vues de face, depuis l'extérieur, ne se
 * recouvrent pas à l'écran (un rayon issu de l'œil n'entre qu'une fois dans le cube) : l'ordre des faces dans un dessin ne change
 * rien au mélange translucide des nuages, et les couches d'atmosphère restent dessinées l'une après l'autre (ordre des sommets,
 * respecté par le GPU), comme avant. Seule la quantification des couleurs de sommets sur 8 bits change le résultat : moins d'un
 * niveau par couche, jusqu'à trois niveaux là où la Terre, les nuages et les trois couches d'atmosphère se superposent (mesuré sur
 * les captures des tests client) ; un pixel isolé de la silhouette de l'atmosphère peut changer davantage, les couches étant
 * agrandies dans les sommets et non plus par la matrice.
 *
 * <ul>
 *   <li><b>Voie lactée</b> : cube de demi-arête {@value GalaxySky#SKY_HALF_SIZE} centré sur l'œil, sans décalage (à l'infini,
 *       identique depuis toutes les tranches), fixe dans le repère du monde comme le Soleil (angle des étoiles fixe dans
 *       l'espace), texture de l'atlas du fond ; étoiles : quads statiques à {@value GalaxySky#STAR_DISTANCE} unités. Un seul
 *       dessin pour les deux (une texture, un tampon, la vue seule), en mélange additif. Les étoiles vanilla sont annulées (M13d)
 *       dès que les nôtres sont prêtes ; le fond apparaît quand il est entièrement envoyé au GPU.</li>
 *   <li><b>Soleil</b> : cube de lave et sa couronne, dessinés d'avance ({@link LavaSun}, texture de {@link EarthTextures#sunView})
 *       sur un seul quad de 15° de part et d'autre du centre, à {@value LavaSun#DISTANCE} unités dans la direction du soleil, sans
 *       décalage (à l'infini). L'œil le voit toujours sous le même angle : l'image est exacte. Direction :
 *       {@link SunDirection#ofAngle}, la même que le solaire. Tant que la texture n'est pas prête, le même cube, uni, tient sa place ;
 *       elle apparaît ensuite en fondu par-dessus (sept dessins pendant une demi-seconde).</li>
 *   <li><b>Terre</b> : imposteur {@link EarthMapping#imposter} avec le décalage de tranche (la Terre est en tranche 0 ; vue
 *       de la tranche n, elle est décalée de −{@value SpaceSlices#PITCH}·n) : homothétie de centre l'œil, directions exactes,
 *       tout le cube à moins de D. Rien si l'œil est dans le cube. Éclairée par le Soleil : lumière à peine chaude, qui garde les
 *       couleurs de la carte, continue d'une face à l'autre, nuit à l'opposé (couleurs des sommets, chaque face découpée en cases),
 *       rendue neutre à l'approche de la surface ({@code ColorModulator}).</li>
 *   <li><b>Atmosphère</b> : 3 couches additives (+1,5 %, +3,5 %, +6 %), bleues, plus vives côté jour, la première avec un reflet
 *       chaud face au Soleil, effacées à l'approche de la surface (sous 64 blocs, {@code ColorModulator}) ; nuages à +0,3 %, éclairés comme la
 *       Terre, effacés sous 48 blocs.</li>
 * </ul>
 *
 * Coût mesuré par {@link SpaceSkyStats} (cible : moins de 0,1 ms CPU par image).
 */
public final class SpaceSkyRenderer {
	/** Propriété système du repli : {@code -Dspacecraft.skyFallback=true} dans les arguments JVM du client. */
	public static final String FALLBACK_PROPERTY = "spacecraft.skyFallback";
	/**
	 * Réglage : dessiner au début de la passe principale ({@code START_MAIN}) plutôt qu'à la fin de la passe du ciel (repli
	 * si un mod ou un pack de shaders repeint le ciel par-dessus). Le mod n'a pas de fichier de configuration client : il
	 * s'active sans recompiler par la propriété système {@value #FALLBACK_PROPERTY} ({@code -Dspacecraft.skyFallback=true},
	 * lue au chargement de la classe ; faux par défaut, ou si la valeur n'est pas {@code true}). Modifiable en jeu par le code
	 * (tests).
	 */
	public static boolean renderAtStartMain = Boolean.getBoolean(FALLBACK_PROPERTY);

	/**
	 * Inscrit les pipelines du ciel de l'espace ({@link #ADDITIVE}, {@link #ADDITIVE_CULLED} et celui du masque de profondeur)
	 * parmi les pipelines statiques de vanilla ({@code RenderPipelines#register}) : {@code ShaderManager} les précompile avec les
	 * autres, dont {@code END_SKY}, à chaque rechargement des ressources, y compris le premier, qui suit l'initialisation du client.
	 * Sans cela, chacun serait compilé à sa première utilisation : {@link #ADDITIVE_CULLED} à la première image où l'atmosphère
	 * apparaît, en plein vol. Appelé par l'initialisation du client.
	 */
	public static void registerPipelines() {
		RenderPipelines.register(ADDITIVE);
		RenderPipelines.register(ADDITIVE_CULLED);
		RenderPipelines.register(EarthDepthMask.PIPELINE);
	}

	/**
	 * Mélange additif du ciel ({@code OVERLAY}, comme le soleil vanilla) : texture × couleur du sommet × {@code ColorModulator},
	 * sans profondeur ni élimination des faces (shaders vanilla {@code core/position_tex_color}). Fond de la Voie lactée (sur le
	 * noir du ciel, vu de l'intérieur du cube) et étoiles (couleur de l'étoile, intensité en alpha). Précompilé au chargement des
	 * ressources ({@link #registerPipelines}). Mêmes groupes de liaison que {@code END_SKY} en 26.2 (globales, transformations et
	 * projection, {@code Sampler0}).
	 */
	public static final RenderPipeline ADDITIVE = RenderPipeline.builder(RenderPipelines.GLOBALS_SNIPPET)
		.withBindGroupLayout(BindGroupLayouts.MATRICES_PROJECTION)
		.withLocation(SpaceCraft.id("pipeline/space_sky_additive"))
		.withVertexShader("core/position_tex_color")
		.withFragmentShader("core/position_tex_color")
		.withBindGroupLayout(BindGroupLayouts.SAMPLER0)
		.withColorTargetState(new ColorTargetState(BlendFunction.OVERLAY))
		.withVertexBinding(0, DefaultVertexFormat.POSITION_TEX_COLOR)
		.withPrimitiveTopology(PrimitiveTopology.QUADS)
		.withCull(false)
		.build();
	/**
	 * {@link #ADDITIVE} avec élimination des faces arrière : les couches d'atmosphère, dessinées d'un coup (les trois cubes
	 * entiers), dont il ne reste que les faces tournées vers l'œil. Pipeline du mod, comme {@link #ADDITIVE} (même situation sous
	 * un pack de shaders Iris) ; il prend la place d'{@link #ADDITIVE} après la Terre : pas de changement de pipeline de plus.
	 */
	public static final RenderPipeline ADDITIVE_CULLED = RenderPipeline.builder(RenderPipelines.GLOBALS_SNIPPET)
		.withBindGroupLayout(BindGroupLayouts.MATRICES_PROJECTION)
		.withLocation(SpaceCraft.id("pipeline/space_sky_additive_culled"))
		.withVertexShader("core/position_tex_color")
		.withFragmentShader("core/position_tex_color")
		.withBindGroupLayout(BindGroupLayouts.SAMPLER0)
		.withColorTargetState(new ColorTargetState(BlendFunction.OVERLAY))
		.withVertexBinding(0, DefaultVertexFormat.POSITION_TEX_COLOR)
		.withPrimitiveTopology(PrimitiveTopology.QUADS)
		.build();

	/** Nuages (agrandissement : {@link EarthShells#CLOUD_GROW}) : opacité. */
	private static final float CLOUD_OPACITY = 0.75F;
	/** Nuages effacés à l'approche : absents sous 48 blocs de la surface, entiers au-delà de 384. */
	private static final double CLOUD_FADE_NEAR = 48.0;
	private static final double CLOUD_FADE_FAR = 384.0;
	/** Atmosphère et teinte de la lumière effacées à l'approche : absentes sous 64 blocs, entières au-delà de h/2. */
	private static final double ATMOSPHERE_FADE_NEAR = 64.0;
	/** Décalage du motif des nuages par face (répétition) : les faces voisines ne montrent pas les mêmes nuages. */
	private static final float[][] CLOUD_OFFSETS = {{0.0F, 0.0F}, {0.37F, 0.11F}, {0.71F, 0.53F}, {0.13F, 0.77F}, {0.53F, 0.29F}, {0.89F, 0.61F}};
	/** Marge des UV de l'atlas de la Terre (demi-texel de la texture de repli, 256 px par case) : pas de fuite entre cases. */
	private static final float ATLAS_INSET = 0.5F / 256.0F;

	private static final EarthFace[] FACES = EarthFace.values();
	/** Quads de la Terre ou des nuages, chaque face découpée en {@value EarthLight#GRID}² cases, puis des trois couches d'atmosphère. */
	private static final int CUBE_QUADS = 6 * EarthLight.GRID * EarthLight.GRID;
	private static final int ATMOSPHERE_QUADS = EarthShells.ATMOSPHERE_LAYERS * 6 * EarthLight.ATMOSPHERE_GRID * EarthLight.ATMOSPHERE_GRID;
	/** Durée du fondu du cube uni au Soleil dessiné (ns). */
	private static final long SUN_FADE_NANOS = 500_000_000L;
	/** Indices d'un quad (2 triangles). */
	private static final int QUAD_INDICES = 6;
	/** Ni décalage de modèle ni transformation de texture (constantes jamais modifiées, comme dans {@code DynamicUniforms}). */
	private static final Vector3fc NO_OFFSET = new Vector3f();
	private static final Matrix4fc NO_TEXTURE_TRANSFORM = new Matrix4f();
	/** Dessins de l'image en cours, dans l'ordre : Voie lactée, Soleil, Terre, nuages, atmosphère, masque. */
	private static final List<Draw> DRAWS = new ArrayList<>(8);
	/** Transformations de l'image en cours (une par dessin), écrites d'un coup juste avant la passe. */
	private static final List<DynamicUniforms.Transform> TRANSFORMS = new ArrayList<>(8);

	/**
	 * Quad du Soleil, puis les faces du cube uni qui le remplace en attendant sa texture ; axes du monde, l'œil à l'origine : réécrits,
	 * comme les cubes éclairés, quand l'angle du soleil change.
	 */
	private static @Nullable GpuBuffer sunQuads;
	/** Dernière image où le cube uni a été dessiné seul ({@code System.nanoTime}). */
	private static long plainSunNanos = System.nanoTime() - SUN_FADE_NANOS;
	/** Cubes éclairés (couleurs des sommets selon la direction du soleil). */
	private static @Nullable GpuBuffer earthCube;
	private static @Nullable GpuBuffer cloudCube;
	/** Les trois couches d'atmosphère, cubes déjà agrandis de {@code 1 + grow}, l'une après l'autre. */
	private static @Nullable GpuBuffer atmosphereCubes;
	/** Angle du soleil (radians) du quad et des cubes éclairés ; NaN tant qu'ils ne sont pas écrits. */
	private static float litSunAngle = Float.NaN;

	private SpaceSkyRenderer() {
	}

	/** M13c : fin de {@code renderSunMoonAndStars}, après les étoiles. */
	public static void renderInSkyPass() {
		if (!renderAtStartMain) {
			render();
		}
	}

	/** {@code START_MAIN} : repli, avant les chunks opaques. */
	public static void renderAtStartOfMainPass() {
		if (renderAtStartMain) {
			render();
		}
	}

	/**
	 * M13b : dans l'espace, le disque du soleil vanilla est remplacé par le Soleil de lave, et la lune (nouvelle lune, dont le
	 * contour restait visible) n'est pas dessinée : pas d'autre astre.
	 */
	public static boolean replacesVanillaSun() {
		return SpaceSkyState.active();
	}

	/** M13d : dans l'espace, les étoiles vanilla sont remplacées par celles de la Voie lactée, dès qu'elles sont prêtes. */
	public static boolean replacesVanillaStars() {
		return SpaceSkyState.active() && GalaxySky.starsReady();
	}

	private static void render() {
		if (!SpaceSkyState.active()) {
			return;
		}
		long start = System.nanoTime();
		float sunAngle = SpaceSkyState.sunAngle();
		Vec3 sun = SunDirection.ofAngle(sunAngle * Mth.RAD_TO_DEG);
		ensureBuffers(sunAngle, sun);
		// Hors de toute passe : lancement de la génération, installation des étoiles, une étape d'envoi du fond au GPU.
		GalaxySky.prepare();
		DRAWS.clear();
		TRANSFORMS.clear();
		collectGalaxy();
		boolean sunShown = collectSun();
		EarthLayout layout = ClientEarth.layout();
		int slice = SpaceSkyState.slice();
		EarthMapping.Imposter imposter = EarthMapping.imposter(layout, slice, SpaceSkyState.cameraX(), SpaceSkyState.cameraY(),
			SpaceSkyState.cameraZ(), SpaceSkyState.depthFar());
		int earthFaces = 0;
		int cloudFaces = 0;
		int atmosphereFaces = 0;
		boolean map = false;
		if (imposter != null) {
			map = EarthTextures.showsMap();
			double distance = EarthMapping.distanceToSurface(layout, SpaceSkyState.cameraX(), SpaceSlices.toGlobalY(slice, SpaceSkyState.cameraY()),
				SpaceSkyState.cameraZ());
			float fade = approachFade(distance, ATMOSPHERE_FADE_NEAR, 0.5 * layout.halfSize());
			Vector3f tint = EarthLight.approachTint(imposter, sun, fade);
			earthFaces = collectEarth(imposter, tint);
			cloudFaces = collectClouds(imposter, tint, approachFade(distance, CLOUD_FADE_NEAR, CLOUD_FADE_FAR));
			atmosphereFaces = collectAtmosphere(imposter, fade);
		}
		collectDepthMask(layout, slice);
		submit();
		SpaceSkyStats.frame(System.nanoTime() - start, slice, imposter, earthFaces, sunShown, cloudFaces, atmosphereFaces, map);
	}

	/**
	 * Effacement à l'approche de la surface (le voile d'atmosphère ou la couche de nuages couvrirait toute la vue) : 0 sous
	 * {@code near} blocs, 1 au-delà de {@code far}, raccord doux entre les deux.
	 */
	static float approachFade(double distanceToSurface, double near, double far) {
		double t = Math.clamp((distanceToSurface - near) / (far - near), 0.0, 1.0);
		return (float) (t * t * (3.0 - 2.0 * t));
	}

	// --- Voie lactée ---------------------------------------------------------------------------------------------------

	/**
	 * Fond (cube centré sur l'œil, sommets déjà à l'échelle) et étoiles en <b>un seul dessin</b>, avant tout le reste, avec la
	 * seule rotation de la vue : une texture (atlas du fond et sprite), un tampon (cube puis étoiles) ; tant que le fond n'est pas
	 * prêt, le dessin commence après le cube (étoiles seules) ; rien tant que les étoiles ne sont pas prêtes.
	 */
	private static void collectGalaxy() {
		GpuTextureView texture = GalaxySky.view();
		GpuBuffer mesh = GalaxySky.mesh();
		if (texture == null || mesh == null) {
			return;
		}
		DRAWS.add(new Draw(ADDITIVE, texture, GalaxySky.sampler(), mesh, transform(RenderSystem.getModelViewStack(), 1.0F, 1.0F, 1.0F, 1.0F),
			GalaxySky.firstVertex(), GalaxySky.indexCount()));
	}

	// --- Soleil --------------------------------------------------------------------------------------------------------

	/**
	 * Le Soleil et sa couronne en un seul quad, avec la seule rotation de la vue. Tant que sa texture n'est pas prête (ou si elle est
	 * impossible à dessiner), le cube uni ; puis, une demi-seconde, les deux : la texture en fondu par-dessus. Vrai si le Soleil
	 * dessiné est affiché.
	 */
	private static boolean collectSun() {
		GpuTextureView texture = EarthTextures.sunView();
		long now = System.nanoTime();
		if (texture == null) {
			plainSunNanos = now;
		}
		float shown = Math.min(1.0F, (float) (now - plainSunNanos) / SUN_FADE_NANOS);
		if (shown < 1.0F) {
			DRAWS.add(new Draw(RenderPipelines.END_SKY, EarthTextures.plainView(), EarthTextures.clampLinear(), sunQuads,
				transform(RenderSystem.getModelViewStack(), 1.0F, 1.0F, 1.0F, 1.0F), 4, QUAD_INDICES * LavaSun.PLAIN_FACES));
		}
		if (texture != null) {
			DRAWS.add(new Draw(RenderPipelines.END_SKY, texture, GalaxySky.sampler(), sunQuads,
				transform(RenderSystem.getModelViewStack(), 1.0F, 1.0F, 1.0F, shown), 0, QUAD_INDICES));
		}
		return texture != null;
	}

	/**
	 * Quad du Soleil, perpendiculaire à sa direction : le haut de l'image du côté du zénith, vu de l'œil dans le sens direct
	 * ({@code END_SKY} élimine les faces arrière) ; puis les faces visibles du cube uni, à la même place que le cube de l'image.
	 */
	private static void sunQuads(BufferBuilder builder, Vec3 sun) {
		// Le soleil tourne autour de l'axe z (SunDirection) : cet axe est toujours perpendiculaire à sa direction.
		Vec3 right = new Vec3(0.0, 0.0, 1.0);
		Vec3 up = right.cross(sun);
		for (int corner = 0; corner < 4; corner++) {
			int x = corner == 1 || corner == 2 ? 1 : -1;
			int y = corner >= 2 ? 1 : -1;
			sunPoint(builder, sun, right, up, x * LavaSun.HALF_SIZE, y * LavaSun.HALF_SIZE, 0.0).setUv((1 + x) / 2.0F, (1 - y) / 2.0F).setColor(-1);
		}
		for (int face = 0; face < LavaSun.PLAIN_FACES; face++) {
			for (int corner = 0; corner < 4; corner++) {
				double[] point = LavaSun.plainCorner(face, corner);
				sunPoint(builder, sun, right, up, point[0], point[1], point[2]).setUv(0.5F, 0.5F).setColor(LavaSun.plainColor(face));
			}
		}
	}

	/** Sommet donné dans le repère de l'image du Soleil (droite, haut, vers l'œil), depuis le centre du Soleil. */
	private static VertexConsumer sunPoint(BufferBuilder builder, Vec3 sun, Vec3 right, Vec3 up, double x, double y, double toEye) {
		Vec3 point = sun.scale(LavaSun.DISTANCE - toEye).add(right.scale(x)).add(up.scale(y));
		return builder.addVertex((float) point.x, (float) point.y, (float) point.z);
	}

	// --- Terre ---------------------------------------------------------------------------------------------------------

	/**
	 * La Terre en un seul dessin du cube entier : {@code END_SKY} élimine les faces arrière, il reste exactement les faces
	 * visibles de l'imposteur (œil devant leur plan, {@link EarthMapping.Imposter#isVisible}, invariant par l'homothétie de
	 * centre l'œil). Lumière du Soleil dans les couleurs des sommets ({@link #ensureBuffers}), {@code tint} à l'approche.
	 */
	private static int collectEarth(EarthMapping.Imposter imposter, Vector3f tint) {
		Matrix4fStack stack = RenderSystem.getModelViewStack();
		stack.pushMatrix();
		stack.translate((float) imposter.offsetX(), (float) imposter.offsetY(), (float) imposter.offsetZ());
		stack.scale((float) imposter.halfSize());
		DRAWS.add(new Draw(RenderPipelines.END_SKY, EarthTextures.earthView(), EarthTextures.clampLinear(), earthCube,
			transform(stack, tint.x, tint.y, tint.z, 1.0F), 0, QUAD_INDICES * CUBE_QUADS));
		stack.popMatrix();
		return Integer.bitCount(imposter.visibleFaces());
	}

	/**
	 * Nuages en un seul dessin du cube entier ({@code END_SKY}, faces arrière éliminées) : éclairés comme la Terre ; opacité et
	 * effacement à l'approche dans le {@code ColorModulator}. Rien si l'œil est dans la coque.
	 */
	private static int collectClouds(EarthMapping.Imposter imposter, Vector3f tint, float fade) {
		if (fade <= 0.0F) {
			return 0;
		}
		// Faces tournées vers l'œil, comptées pour SpaceSkyStats : celles que l'élimination des faces arrière garde.
		int towardEye = Integer.bitCount(EarthShells.facesTowardEye(imposter, EarthShells.cloudHalfSize(imposter)));
		if (towardEye == 0) {
			return 0;
		}
		Matrix4fStack stack = RenderSystem.getModelViewStack();
		stack.pushMatrix();
		stack.translate((float) imposter.offsetX(), (float) imposter.offsetY(), (float) imposter.offsetZ());
		stack.scale((float) EarthShells.cloudHalfSize(imposter));
		DRAWS.add(new Draw(RenderPipelines.END_SKY, EarthTextures.view(EarthTextures.CLOUDS), EarthTextures.repeatLinear(), cloudCube,
			transform(stack, tint.x, tint.y, tint.z, CLOUD_OPACITY * fade), 0, QUAD_INDICES * CUBE_QUADS));
		stack.popMatrix();
		return towardEye;
	}

	/**
	 * Les trois couches d'atmosphère en un seul dessin ({@link #ADDITIVE_CULLED}, faces arrière éliminées) du tampon des trois
	 * cubes déjà agrandis, dans l'ordre des couches : couleur et intensité dans les sommets, effacement à l'approche dans le
	 * {@code ColorModulator}. Rien si l'œil est dans toutes les coques.
	 */
	private static int collectAtmosphere(EarthMapping.Imposter imposter, float fade) {
		if (fade <= 0.0F) {
			return 0;
		}
		int towardEye = 0;
		for (int layer = 0; layer < EarthShells.ATMOSPHERE_LAYERS; layer++) {
			towardEye += Integer.bitCount(EarthShells.facesTowardEye(imposter, EarthShells.atmosphereHalfSize(imposter, layer)));
		}
		if (towardEye == 0) {
			return 0;
		}
		Matrix4fStack stack = RenderSystem.getModelViewStack();
		stack.pushMatrix();
		stack.translate((float) imposter.offsetX(), (float) imposter.offsetY(), (float) imposter.offsetZ());
		stack.scale((float) imposter.halfSize());
		DRAWS.add(new Draw(ADDITIVE_CULLED, EarthTextures.view(EarthTextures.ATMOSPHERE), EarthTextures.clampLinear(), atmosphereCubes,
			transform(stack, 1.0F, 1.0F, 1.0F, fade), 0, QUAD_INDICES * ATMOSPHERE_QUADS));
		stack.popMatrix();
		return towardEye;
	}

	// --- Masque de profondeur ------------------------------------------------------------------------------------------

	/**
	 * Masque de profondeur de la Terre ({@link EarthDepthMask}) : le vrai cube, à l'échelle 1, à sa vraie place (décalage de
	 * tranche compris), en profondeur seulement, après l'imposteur ; rien si la caméra est dans le cube.
	 */
	private static void collectDepthMask(EarthLayout layout, int slice) {
		Vec3 offset = EarthMapping.maskOffset(layout, slice, SpaceSkyState.cameraX(), SpaceSkyState.cameraY(), SpaceSkyState.cameraZ());
		EarthDepthMask.frame(offset);
		if (offset == null) {
			return;
		}
		Matrix4fStack stack = RenderSystem.getModelViewStack();
		stack.pushMatrix();
		stack.translate((float) offset.x, (float) offset.y, (float) offset.z);
		stack.scale((float) layout.halfSize());
		DRAWS.add(new Draw(EarthDepthMask.PIPELINE, null, null, EarthDepthMask.cube(), transform(stack, 1.0F, 1.0F, 1.0F, 1.0F), 0,
			EarthDepthMask.INDEX_COUNT));
		stack.popMatrix();
	}

	// --- Passe et tampons ----------------------------------------------------------------------------------------------

	/**
	 * Un dessin : pipeline, texture (aucune pour le masque de profondeur), sommets, rang de sa transformation dans
	 * {@link #TRANSFORMS}, premier sommet et nombre d'indices ({@value #QUAD_INDICES} par quad : un pour le Soleil, trois pour le
	 * cube uni qui le remplace en attendant,
	 * {@link #CUBE_QUADS} pour la Terre et pour les nuages, {@link #ATMOSPHERE_QUADS} pour l'atmosphère, 6 pour le masque et pour le
	 * fond de la Voie lactée, plus un par étoile et par halo d'étoile).
	 */
	private record Draw(RenderPipeline pipeline, @Nullable GpuTextureView texture, @Nullable GpuSampler sampler, @Nullable GpuBuffer vertices,
		int transform, int baseVertex, int indexCount) {
	}

	/** Tests : lire le masque de couleur OpenGL réel après la passe du ciel (synchronisation : jamais en jeu). */
	public static boolean probeGlState;
	/** Masque de couleur OpenGL lu après la dernière passe du ciel quand {@link #probeGlState} ({@code ColorTargetState.WRITE_*}). */
	public static int colorMaskAfterSky = -1;

	/**
	 * Transformation et couleur d'un dessin, ajoutées à {@link #TRANSFORMS} (écrites toutes ensemble par {@link #submit}) ;
	 * renvoie leur rang. Copie de la pile, pour deux raisons : les transformations attendent leur écriture commune pendant que la
	 * pile change ; et {@code DynamicUniformStorage} (26.2), qui écrit les données tout de suite, garde la dernière transformation
	 * écrite telle quelle, par référence ({@code lastUniform} ; 26.1 copiait), jusqu'à l'écriture suivante ou {@code endFrame}, pour
	 * la comparer à la suivante : une matrice modifiée ensuite ferait reprendre à tort son bloc (avec une écriture par dessin et la
	 * pile elle-même, deux dessins de même couleur à la suite recevaient ainsi le même bloc). Vanilla copie de même
	 * ({@code SkyRenderer}).
	 */
	private static int transform(Matrix4fStack stack, float r, float g, float b, float a) {
		TRANSFORMS.add(new DynamicUniforms.Transform(new Matrix4f(stack), new Vector4f(r, g, b, a), NO_OFFSET, NO_TEXTURE_TRANSFORM));
		return TRANSFORMS.size() - 1;
	}

	/**
	 * Tous les dessins de l'image dans une seule passe sur la cible principale (couleur et profondeur, comme le ciel vanilla),
	 * en ne changeant de pipeline, de texture ou de sommets que lorsqu'il le faut : une passe par objet coûtait plus du double
	 * avec Iris. Les transformations sont d'abord écrites en un seul mappage ({@code DynamicUniforms#writeTransforms}, hors de la
	 * passe) : une écriture par dessin mappait, vidait et démappait le tampon à chaque fois sous Sodium (1 µs chacune).
	 */
	private static void submit() {
		if (DRAWS.isEmpty()) {
			TRANSFORMS.clear();
			return;
		}
		GpuBufferSlice[] transforms = RenderSystem.getDynamicUniforms().writeTransforms(TRANSFORMS.toArray(new DynamicUniforms.Transform[0]));
		GpuTextureView color = Minecraft.getInstance().gameRenderer.mainRenderTarget().getColorTextureView();
		GpuTextureView depth = Minecraft.getInstance().gameRenderer.mainRenderTarget().getDepthTextureView();
		RenderSystem.AutoStorageIndexBuffer indices = RenderSystem.getSequentialBuffer(PrimitiveTopology.QUADS);
		int indexCount = 0;
		for (Draw draw : DRAWS) {
			indexCount = Math.max(indexCount, draw.indexCount());
		}
		GpuBuffer indexBuffer = indices.getBuffer(indexCount);
		try (RenderPass pass = RenderSystem.getDevice().createCommandEncoder().createRenderPass(() -> "Space sky", color, Optional.empty(), depth,
			OptionalDouble.empty())) {
			RenderPipeline pipeline = null;
			GpuTextureView texture = null;
			GpuBuffer vertices = null;
			for (Draw draw : DRAWS) {
				if (draw.pipeline() != pipeline) {
					pipeline = draw.pipeline();
					pass.setPipeline(pipeline);
					RenderSystem.bindDefaultUniforms(pass);
					pass.setIndexBuffer(indexBuffer, indices.type());
					texture = null;
					vertices = null;
				}
				if (draw.texture() != null && draw.texture() != texture) {
					texture = draw.texture();
					pass.bindTexture("Sampler0", texture, draw.sampler());
				}
				if (draw.vertices() != vertices) {
					vertices = draw.vertices();
					pass.setVertexBuffer(0, vertices == null ? null : vertices.slice());
				}
				// Chaque dessin a sa propre transformation (sa tranche du tampon) : toujours liée.
				pass.setUniform("DynamicTransforms", transforms[draw.transform()]);
				pass.drawIndexed(draw.indexCount(), 1, 0, draw.baseVertex(), 0);
			}
		}
		DRAWS.clear();
		TRANSFORMS.clear();
		// Le masque de profondeur (dernier dessin, sans écriture de couleur) laisse le masque de couleur OpenGL à « rien » :
		// blaze3d le remet à chaque pipeline, mais les rendus en OpenGL direct qui suivent (Distant Horizons efface et remplit
		// son tampon de couleur sans le remettre) n'écrivaient plus aucune couleur : écran gris bruité dans l'espace (retour de
		// jeu, 2026-10-15). Remis à l'état par défaut ; le cache de GlStateManager reste cohérent. Sous OpenGL seulement : sous
		// Vulkan (backend expérimental de 26.2), pas de contexte OpenGL, ni masque à remettre ni état à lire.
		if (!RenderBackend.isOpenGl()) {
			return;
		}
		GlStateManager._colorMask(ColorTargetState.WRITE_ALL);
		if (probeGlState) {
			// Lu dans l'état OpenGL lui-même (pas le cache) : ce que verra un rendu en OpenGL direct juste après le ciel (tests).
			try (MemoryStack stack = MemoryStack.stackPush()) {
				ByteBuffer mask = stack.malloc(4);
				GL11.glGetBooleanv(GL11.GL_COLOR_WRITEMASK, mask);
				colorMaskAfterSky = (mask.get(0) != 0 ? 1 : 0) | (mask.get(1) != 0 ? 2 : 0) | (mask.get(2) != 0 ? 4 : 0) | (mask.get(3) != 0 ? 8 : 0);
			}
		}
	}

	/**
	 * Tampons de sommets, selon la direction du soleil {@code sun} (angle {@code sunAngle}, radians) : quad du Soleil, Terre, nuages
	 * et atmosphère éclairés ({@link EarthLight}). Écrits à la première image, puis réécrits en place seulement si l'angle change (un
	 * pack de données qui ferait tourner le soleil de l'espace ; il y est fixe).
	 */
	private static void ensureBuffers(float sunAngle, Vec3 sun) {
		if (Float.compare(litSunAngle, sunAngle) == 0) {
			return;
		}
		sunQuads = vertices(sunQuads, "Space sun", 1 + LavaSun.PLAIN_FACES, builder -> sunQuads(builder, sun));
		earthCube = vertices(earthCube, "Space earth cube", CUBE_QUADS, builder -> cube(builder, 1.0F, EarthLight.GRID, (face, u, v) -> new float[] {
			(EarthTextures.column(face) + inset(u)) / EarthTextures.ATLAS_COLUMNS, (EarthTextures.row(face) + inset(v)) / EarthTextures.ATLAS_ROWS},
			sun, EarthLight::surface));
		cloudCube = vertices(cloudCube, "Space earth cloud cube", CUBE_QUADS, builder -> cube(builder, 1.0F, EarthLight.GRID, (face, u, v) ->
			new float[] {u + CLOUD_OFFSETS[face.ordinal()][0], v + CLOUD_OFFSETS[face.ordinal()][1]}, sun, EarthLight::surface));
		atmosphereCubes = vertices(atmosphereCubes, "Space earth atmosphere cubes", ATMOSPHERE_QUADS, builder -> {
			for (int layer = 0; layer < EarthShells.ATMOSPHERE_LAYERS; layer++) {
				int index = layer;
				cube(builder, EarthShells.atmosphereVertexScale(layer), EarthLight.ATMOSPHERE_GRID, (face, u, v) -> new float[] {u, v}, sun,
					facing -> EarthLight.atmosphere(index, facing));
			}
		});
		litSunAngle = sunAngle;
	}

	private static float inset(float t) {
		return ATLAS_INSET + (1.0F - 2.0F * ATLAS_INSET) * t;
	}

	/** UV d'un coin de face : (u, v) ∈ [0 ; 1]² dans le repère de la face (u le long de t_u, v le long de t_v). */
	@FunctionalInterface
	private interface FaceUv {
		float[] at(EarthFace face, float u, float v);
	}

	/** Couleur de sommet (ARGB) d'un point, selon {@link EarthLight#facing}. */
	@FunctionalInterface
	private interface FacingColor {
		int at(float facing);
	}

	/**
	 * Sommets {@code POSITION_TEX_COLOR} de {@code quads} quads remplis par {@code fill} : nouveau tampon si {@code target} est
	 * nul, sinon réécrits en place ({@code USAGE_COPY_DST}, hors de toute passe).
	 */
	private static GpuBuffer vertices(@Nullable GpuBuffer target, String label, int quads, Consumer<BufferBuilder> fill) {
		VertexFormat format = DefaultVertexFormat.POSITION_TEX_COLOR;
		try (ByteBufferBuilder bytes = ByteBufferBuilder.exactlySized(4 * quads * format.getVertexSize())) {
			BufferBuilder builder = new BufferBuilder(bytes, PrimitiveTopology.QUADS, format);
			fill.accept(builder);
			try (MeshData mesh = builder.buildOrThrow()) {
				if (target == null) {
					return RenderSystem.getDevice().createBuffer(() -> label, GpuBuffer.USAGE_VERTEX | GpuBuffer.USAGE_COPY_DST, mesh.vertexBuffer());
				}
				RenderSystem.getDevice().createCommandEncoder().writeToBuffer(target.slice(), mesh.vertexBuffer());
				return target;
			}
		}
	}

	/**
	 * Cube {@code [−scale ; scale]³}, faces dans l'ordre de {@link EarthFace}, chacune en {@code grid}² cases de 4 sommets tournés
	 * comme {@link EarthFace#corner}, dans le sens direct vu de l'extérieur : les faces arrière sont éliminées par le pipeline.
	 * Couleur {@code color} de chaque point selon la lumière du soleil {@code sun} qu'il reçoit.
	 */
	private static void cube(BufferBuilder builder, float scale, int grid, FaceUv uv, Vec3 sun, FacingColor color) {
		int side = grid + 1;
		Vector3f[] points = new Vector3f[side * side];
		int[] colors = new int[side * side];
		for (EarthFace face : FACES) {
			for (int k = 0; k < points.length; k++) {
				Vector3f point = face.point(2.0F * (k % side) / grid - 1.0F, 2.0F * (k / side) / grid - 1.0F);
				colors[k] = color.at(EarthLight.facing(point.x, point.y, point.z, sun));
				points[k] = point.mul(scale);
			}
			for (int cell = 0; cell < grid * grid; cell++) {
				for (int corner = 0; corner < EarthFace.CORNERS; corner++) {
					int i = cell % grid + (EarthFace.cornerA(corner) + 1) / 2;
					int j = cell / grid + (EarthFace.cornerB(corner) + 1) / 2;
					Vector3f point = points[j * side + i];
					float[] texture = uv.at(face, (float) i / grid, (float) j / grid);
					builder.addVertex(point.x, point.y, point.z).setUv(texture[0], texture[1]).setColor(colors[j * side + i]);
				}
			}
		}
	}
}
