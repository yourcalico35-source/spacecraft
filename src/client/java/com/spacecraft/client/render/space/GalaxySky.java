package com.spacecraft.client.render.space;

import com.mojang.blaze3d.GpuFormat;
import com.mojang.blaze3d.PrimitiveTopology;
import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.CommandEncoder;
import com.mojang.blaze3d.systems.GpuDevice;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.FilterMode;
import com.mojang.blaze3d.textures.GpuSampler;
import com.mojang.blaze3d.textures.GpuTexture;
import com.mojang.blaze3d.textures.GpuTextureView;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.spacecraft.SpaceCraft;
import com.spacecraft.network.LocalVersion;
import com.spacecraft.network.VersionCheck;
import com.spacecraft.space.sky.GalaxyCubemap;
import com.spacecraft.space.sky.GalaxyModel;
import com.spacecraft.space.sky.GalaxyPalette;
import com.spacecraft.space.sky.GalaxyStars;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import net.fabricmc.loader.api.FabricLoader;
import org.jspecify.annotations.Nullable;

/**
 * Voie lactée de l'espace (P6C_DESIGN, « Voie lactée (2026-10-15) »), côté client, thread de rendu : fond nébuleux en cubemap
 * ({@link GalaxyCubemap}, atlas 3×2) et catalogue d'étoiles ({@link GalaxyStars}) calculés par le générateur procédural pur
 * ({@code com.spacecraft.space.sky}), puis envoyés au GPU. <b>Un seul dessin</b> par image pour le fond et les étoiles : une
 * texture (l'atlas du fond, plus une bande du sprite des étoiles), un tampon de sommets (le cube du fond, puis les quads des
 * étoiles), une transformation (la vue) ; chaque dessin de plus coûte sous Iris.
 *
 * <ul>
 *   <li><b>Génération</b> au premier passage dans l'espace ({@link #prepare}, appelé par {@link SpaceSkyRenderer} hors de sa
 *       passe), sur un fil de fond dédié : d'abord les étoiles (≈ 0,6 s : catalogue, sommets, bande du sprite), puis le fond,
 *       lui-même réparti sur {@link #generationThreads()} fils (≈ 3 s sur 6 fils pour 1 024² par face). Avant que le fond soit
 *       prêt, les étoiles seules (le dessin saute les 24 sommets du cube) ; avant les étoiles, les étoiles vanilla (M13d ne les
 *       annule qu'une fois les nôtres prêtes).</li>
 *   <li><b>Gardée sur le disque</b> ({@link GalaxyCacheFile}, dossier {@value #CACHE_FOLDER} du jeu) : écrite après son premier
 *       affichage, sur un fil de priorité minimale, puis relue (0,17 à 0,31 s mesurées, sur le fil de fond) aux entrées suivantes, tant
 *       que le jar du mod ne change pas. Fichier absent, abîmé ou illisible : générée comme avant. Un générateur modifié ne doit pas être
 *       masqué : coupée en développement, sauf avec la propriété système {@value #CACHE_PROPERTY}, et toujours pour un build qui
 *       n'identifie pas son jar ({@link VersionCheck#identifiesJar}).</li>
 *   <li><b>Texture</b> RGBA8 de 3 084 × 2 120, 3 niveaux (≈ 33 Mo) : les 6 cases du fond (1 028 texels, bordure comprise), puis
 *       une bande de {@value #STRIP_HEIGHT} rangées : marges transparentes et, au milieu, les cases du cœur et du halo du sprite
 *       ({@value #SPRITE_CELL} texels). Cases et bande restent alignées jusqu'au niveau 2, où les marges (4 texels) séparent
 *       encore le sprite du fond. Échantillonneur bord bloqué, linéaire avec mipmaps (fenêtres plus petites que la texture,
 *       étoiles minuscules devant leur sprite).</li>
 *   <li><b>Envoi au GPU</b> sur le thread de rendu : la texture et la bande du sprite (3 niveaux) avec les étoiles, puis le fond
 *       étalé sur 8 images (une case du niveau 0 par image, puis les niveaux 1 et 2) : pas d'à-coup ; images CPU fermées après
 *       l'envoi. Le niveau 0 du fond est gardé case par case (découpé sur le fil de fond) : depuis 26.2, l'envoi d'une image au
 *       GPU n'a plus de décalage dans la source, chaque case est donc envoyée comme une image entière.</li>
 *   <li><b>Libération</b> ({@link #release}) hors de tout monde (à chaque tick client sans niveau : la tâche postée par
 *       l'événement de déconnexion peut être jetée par {@code Minecraft#disconnect}, qui vide la file des tâches), à la
 *       déconnexion et à l'arrêt du client : texture et tampon ; une génération en cours est abandonnée (ses résultats sont
 *       fermés dès qu'ils arrivent). Rien ne vient des ressources : un rechargement des ressources (F3+T) ne touche à rien.</li>
 *   <li><b>Palette</b> : {@link #DEFAULT_PALETTE}, ou la propriété système {@value #PALETTE_PROPERTY} ({@code classique},
 *       {@code nebuleuse}, {@code braise}) ; {@link #select} pour les tests (régénère).</li>
 * </ul>
 */
public final class GalaxySky {
	/** Palette choisie (la constante que le joueur choisira ; même graine pour tout le monde). */
	public static final GalaxyPalette DEFAULT_PALETTE = GalaxyPalette.CLASSIQUE;
	/** Propriété système pour essayer une autre palette sans recompiler : {@code -Dspacecraft.galaxyPalette=braise}. */
	public static final String PALETTE_PROPERTY = "spacecraft.galaxyPalette";
	/** Propriété système : {@code true} garde la Voie lactée sur le disque même en développement, {@code false} jamais. */
	public static final String CACHE_PROPERTY = "spacecraft.galaxyCache";
	/** Dossier du mod dans le dossier du jeu, à côté de {@code blueprints/} ; l'effacer ne fait rien perdre. */
	public static final String CACHE_FOLDER = "spacecraft-cache";
	/** Distance des étoiles (comme les étoiles vanilla) ; dans le plan lointain même à 2 chunks de vue. */
	static final float STAR_DISTANCE = 100.0F;
	/** Demi-arête du cube du fond (coins à 87 unités, dans le plan lointain même à 2 chunks de vue). */
	static final float SKY_HALF_SIZE = 50.0F;
	/** Niveaux de la texture : les cases (1 028 texels) et la bande du sprite restent alignées jusqu'au niveau 2. */
	static final int MIP_LEVELS = 3;
	/** Côté d'une case du sprite des étoiles (cœur, halo). */
	private static final int SPRITE_CELL = 32;
	/** Marge transparente autour des cases du sprite (4 texels au niveau 2 : le filtrage n'atteint jamais le fond). */
	private static final int SPRITE_MARGIN = 16;
	/** Hauteur de la bande du sprite sous les cases du fond. */
	static final int STRIP_HEIGHT = SPRITE_CELL + 2 * SPRITE_MARGIN;
	/** Sommets du cube du fond, en tête du tampon (les étoiles suivent). */
	private static final int CUBE_VERTICES = 4 * GalaxyCubemap.FACES;

	/** Tests : faux = ni fond ni étoiles du mod (étoiles vanilla, comme avant), pour les mesures de pixels sur fond noir. */
	public static boolean enabled = true;

	private static GalaxyPalette palette = GalaxyPalette.byId(System.getProperty(PALETTE_PROPERTY), DEFAULT_PALETTE);
	private static @Nullable Job job;
	private static boolean failed;
	/** Dossier où la Voie lactée est gardée, ou null (coupé). */
	private static @Nullable Path cacheFolder = defaultCacheFolder();
	/**
	 * L'écriture a échoué (disque plein, dossier protégé, fichier tenu par un autre programme) : plus d'autre essai jusqu'au prochain
	 * lancement. La lecture continue : le fichier en place, écrit par un autre jeu ou avant l'échec, peut être bon.
	 */
	private static volatile boolean cacheWriteFailed;
	/** Images en mémoire native pas encore rendues, tous fils confondus. */
	private static final AtomicInteger NATIVE_IMAGES = new AtomicInteger();

	private static @Nullable GpuTexture texture;
	private static @Nullable GpuTextureView textureView;
	private static @Nullable GpuBuffer mesh;
	private static int starIndexCount;
	private static int starCount;
	private static int haloCount;
	private static int resolution;

	private static @Nullable SkyImages pendingImages;
	private static int uploadStep;
	private static boolean skyReady;
	private static long uploadNanos;
	private static volatile double starsMillis = -1.0;
	private static volatile double skyMillis = -1.0;

	private GalaxySky() {
	}

	/** Palette affichée (ou en cours de génération). */
	public static GalaxyPalette palette() {
		return palette;
	}

	/** Tests : change de palette (tout est libéré puis régénéré au prochain passage dans l'espace). */
	public static void select(GalaxyPalette selected) {
		if (selected != palette) {
			release();
			palette = selected;
		}
	}

	private static @Nullable Path defaultCacheFolder() {
		String asked = System.getProperty(CACHE_PROPERTY);
		boolean kept = asked != null ? Boolean.parseBoolean(asked.trim()) : !FabricLoader.getInstance().isDevelopmentEnvironment();
		return kept ? FabricLoader.getInstance().getGameDir().resolve(CACHE_FOLDER).toAbsolutePath().normalize() : null;
	}

	/** Dossier où la Voie lactée est gardée, ou null (coupé). */
	public static @Nullable Path cacheFolder() {
		return cacheFolder;
	}

	/** Tests : garde la Voie lactée dans {@code folder} (null : coupé), à partir de la prochaine génération. */
	public static void keepIn(@Nullable Path folder) {
		cacheFolder = folder;
		cacheWriteFailed = false;
	}

	/** Fils de la génération du fond : tous les cœurs sauf deux (rendu, serveur intégré), de 1 à 6. */
	static int generationThreads() {
		return Math.clamp(Runtime.getRuntime().availableProcessors() - 2, 1, 6);
	}

	/**
	 * Image du ciel de l'espace, hors de toute passe : lance la génération si besoin, installe les étoiles quand elles sont
	 * prêtes, envoie au GPU une étape du fond par image.
	 */
	static void prepare() {
		if (!enabled || failed) {
			return;
		}
		Job current = job;
		if (current == null) {
			current = start();
		}
		if (mesh == null && current.stars.isDone()) {
			StarMesh stars = join(current.stars, "étoiles");
			if (stars != null) {
				installStars(stars);
			}
		}
		if (mesh != null && !skyReady && pendingImages == null && !current.taken && current.sky.isDone()) {
			current.taken = true;
			pendingImages = join(current.sky, "fond");
		}
		if (pendingImages != null) {
			uploadStep(pendingImages);
		}
	}

	/** Les étoiles du mod sont prêtes (elles remplacent alors les étoiles vanilla). */
	public static boolean starsReady() {
		return enabled && mesh != null && textureView != null;
	}

	/** Le fond est entièrement envoyé au GPU. */
	public static boolean skyReady() {
		return enabled && skyReady && starsReady();
	}

	/** Texture du fond et du sprite des étoiles, ou null tant que les étoiles ne sont pas prêtes. */
	static @Nullable GpuTextureView view() {
		return starsReady() ? textureView : null;
	}

	/** Sommets : le cube du fond (24), puis les étoiles. */
	static @Nullable GpuBuffer mesh() {
		return mesh;
	}

	/** Premier sommet du dessin : 0 (fond et étoiles) ou 24 (étoiles seules, fond pas encore prêt). */
	static int firstVertex() {
		return skyReady() ? 0 : CUBE_VERTICES;
	}

	/** Indices du dessin : cube (36) et étoiles, ou étoiles seules. */
	static int indexCount() {
		return skyReady() ? EarthDepthMask.INDEX_COUNT + starIndexCount : starIndexCount;
	}

	static GpuSampler sampler() {
		return RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR, true);
	}

	/**
	 * Hors de tout monde (écran titre, entre deux mondes : appelé à chaque tick client sans niveau), déconnexion, arrêt du client,
	 * changement de palette : libère la texture et le tampon ; une génération en cours est abandonnée. Le prochain passage dans
	 * l'espace régénère. Rien à faire (et rien de coûteux) si rien n'est alloué.
	 */
	public static void release() {
		failed = false;
		if (job == null && pendingImages == null && mesh == null && texture == null) {
			return;
		}
		long gpuBytes = stats().gpuBytes();
		Job current = job;
		job = null;
		if (current != null) {
			// Les sommets sont dans un tampon direct (ramasse-miettes) ; les images, en mémoire native, sont fermées dès qu'elles
			// arrivent si elles n'ont pas déjà été prises (celles du fond prises pour l'envoi sont fermées plus bas).
			current.cancelled.set(true);
			current.stars.thenAccept(stars -> {
				if (stars != null && !stars.installed) {
					stars.strip.close();
				}
			});
			if (!current.taken) {
				current.sky.thenAccept(images -> {
					if (images != null) {
						images.close();
					}
				});
			}
		}
		if (pendingImages != null) {
			pendingImages.close();
			pendingImages = null;
		}
		if (mesh != null) {
			mesh.close();
			mesh = null;
		}
		if (textureView != null) {
			textureView.close();
			textureView = null;
		}
		if (texture != null) {
			texture.close();
			texture = null;
		}
		starIndexCount = 0;
		starCount = 0;
		haloCount = 0;
		resolution = 0;
		skyReady = false;
		uploadStep = 0;
		uploadNanos = 0L;
		SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[Galaxy] Voie lactée libérée (%.1f Mo de texture)", gpuBytes / 1048576.0));
	}

	/**
	 * Bilan pour les tests et la mise au point : palette, étoiles et fond prêts, nombre d'étoiles et de halos, côté d'une face,
	 * durées de calcul (ou de relecture) des étoiles et du fond (fil de fond), durée cumulée de l'envoi au GPU, mémoire GPU de la
	 * texture ; étoiles et fond relus du disque ; images encore en mémoire native (0 hors de tout monde, écriture finie).
	 */
	public record Stats(GalaxyPalette palette, boolean starsReady, boolean skyReady, int stars, int halos, int resolution, double starsMillis,
		double skyMillis, double uploadMillis, long gpuBytes, boolean fromDisk, int nativeImages) {
	}

	public static Stats stats() {
		long bytes = 0L;
		if (texture != null) {
			for (int level = 0; level < texture.getMipLevels(); level++) {
				bytes += 4L * texture.getWidth(level) * texture.getHeight(level);
			}
		}
		return new Stats(palette, starsReady(), skyReady(), starCount, haloCount, resolution, starsMillis, skyMillis, uploadNanos / 1.0e6, bytes,
			job != null && skyReady() && job.source.fromDisk(), NATIVE_IMAGES.get());
	}

	// --- Géométrie de l'atlas -------------------------------------------------------------------------------------------

	/** Dimensions de la texture pour un côté de face : largeur, hauteur des cases, hauteur totale (bande comprise). */
	private record Atlas(int resolution, int cell, int width, int cellsHeight, int height) {
		static Atlas of(int resolution) {
			int cell = resolution + 2 * GalaxyCubemap.BORDER;
			int cellsHeight = GalaxyCubemap.ROWS * cell;
			return new Atlas(resolution, cell, GalaxyCubemap.COLUMNS * cell, cellsHeight, cellsHeight + STRIP_HEIGHT);
		}

		/** Abscisse de la case {@code index} du sprite (0 cœur, 1 halo) dans la bande. */
		static int spriteX(int index) {
			return SPRITE_MARGIN + index * (SPRITE_CELL + 2 * SPRITE_MARGIN);
		}
	}

	// --- Génération (fil de fond) ----------------------------------------------------------------------------------------

	/**
	 * Une génération : étoiles puis fond, sur un fil de fond dédié ; {@code cancelled} l'interrompt ; {@code taken} (thread de
	 * rendu) : les images du fond ont été prises pour l'envoi.
	 */
	private static final class Job {
		final Source source;
		final AtomicBoolean cancelled;
		final CompletableFuture<@Nullable StarMesh> stars;
		final CompletableFuture<@Nullable SkyImages> sky;
		boolean taken;

		Job(Source source, CompletableFuture<@Nullable StarMesh> stars, CompletableFuture<@Nullable SkyImages> sky) {
			this.source = source;
			this.cancelled = source.cancelled;
			this.stars = stars;
			this.sky = sky;
		}
	}

	/**
	 * D'où viennent les étoiles puis le fond d'une génération : du disque s'ils y sont, sinon du générateur. Les deux étapes se suivent
	 * sur les fils de fond, jamais en même temps ; le thread de rendu ne lit {@link #fromDisk} qu'une fois le fond arrivé.
	 */
	private static final class Source {
		final GalaxyPalette palette;
		final Atlas atlas;
		final AtomicBoolean cancelled = new AtomicBoolean();
		/** Dossier du fichier (null : cache coupé, ou build qui n'identifie pas son jar) et clé du contenu. */
		final @Nullable Path folder;
		final GalaxyCacheFile.Key key;
		private @Nullable GalaxyModel model;
		private boolean starsFromDisk;
		private boolean skyFromDisk;

		Source(GalaxyPalette palette, Atlas atlas, @Nullable Path folder) {
			this.palette = palette;
			this.atlas = atlas;
			this.key = new GalaxyCacheFile.Key(LocalVersion.get().build(), palette.id(), atlas.resolution());
			this.folder = VersionCheck.identifiesJar(key.build()) ? folder : null;
		}

		/** Le générateur, préparé seulement s'il faut calculer. */
		private GalaxyModel model() {
			if (model == null) {
				model = new GalaxyModel(palette);
			}
			return model;
		}

		@Nullable StarMesh stars() {
			if (cancelled.get()) {
				return null;
			}
			StarMesh kept = folder == null ? null : readStars(this, folder);
			starsFromDisk = kept != null;
			if (kept != null) {
				return kept;
			}
			SpaceCraft.LOGGER.info("[Galaxy] génération de la Voie lactée ({}, {}² par face, {} fils)", palette.id(), atlas.resolution(),
				generationThreads());
			return buildStars(model(), atlas);
		}

		@Nullable SkyImages sky() {
			SkyImages kept = starsFromDisk && folder != null && !cancelled.get() ? readSky(this, folder) : null;
			skyFromDisk = kept != null;
			return kept != null || cancelled.get() ? kept : buildSky(model(), atlas, generationThreads(), cancelled);
		}

		/** Rien n'a été calculé : le fichier est complet, il n'y a rien à écrire. */
		boolean fromDisk() {
			return starsFromDisk && skyFromDisk;
		}
	}

	/**
	 * Sommets (format {@code POSITION_TEX_COLOR}, tampon direct : cube du fond puis étoiles), indices des étoiles, bande du
	 * sprite (3 niveaux, mémoire native ; {@code installed} : prise par le thread de rendu, qui la ferme).
	 */
	private static final class StarMesh {
		final ByteBuffer vertices;
		final int starIndexCount;
		final int stars;
		final int halos;
		final SkyImages strip;
		volatile boolean installed;

		StarMesh(ByteBuffer vertices, int starIndexCount, int stars, int halos, SkyImages strip) {
			this.vertices = vertices;
			this.starIndexCount = starIndexCount;
			this.stars = stars;
			this.halos = halos;
			this.strip = strip;
		}
	}

	/**
	 * Niveaux d'une image (mémoire native) et côté d'une face. Fond : le niveau 0 est gardé par case ({@code cells}, dans l'ordre
	 * des faces de {@link GalaxyCubemap} ; {@code levels[0]} vide), envoyé case par case ; bande du sprite : {@code cells} vide.
	 */
	private record SkyImages(@Nullable NativeImage[] levels, @Nullable NativeImage @Nullable [] cells, int resolution) implements AutoCloseable {
		@Override
		public void close() {
			close(levels);
			if (cells != null) {
				close(cells);
			}
		}

		private static void close(@Nullable NativeImage[] images) {
			for (NativeImage image : images) {
				if (image != null && !image.isClosed()) {
					image.close();
					NATIVE_IMAGES.decrementAndGet();
				}
			}
		}
	}

	private static Job start() {
		Source source = new Source(palette, Atlas.of(faceResolution(RenderSystem.getDevice())), cacheFolder);
		if (cacheFolder != null && source.folder == null) {
			SpaceCraft.LOGGER.info("[Galaxy] Voie lactée non gardée sur le disque : le build {} n'identifie pas son jar", source.key.build());
		}
		Executor executor = runnable -> {
			Thread thread = new Thread(runnable, "SpaceCraft galaxy");
			thread.setDaemon(true);
			thread.setPriority(Thread.NORM_PRIORITY - 1);
			thread.start();
		};
		CompletableFuture<@Nullable StarMesh> stars = CompletableFuture.supplyAsync(source::stars, executor);
		CompletableFuture<@Nullable SkyImages> sky = stars.thenApplyAsync(ignored -> source.sky(), executor);
		Job created = new Job(source, stars, sky);
		job = created;
		return created;
	}

	/** Côté d'une face : {@value GalaxyCubemap#DEFAULT_RESOLUTION}, ou moins si le GPU n'accepte pas l'atlas (multiple de 4). */
	private static int faceResolution(GpuDevice device) {
		int max = device.getDeviceInfo().limits().maxTextureSize();
		int fit = (max / GalaxyCubemap.COLUMNS - 2 * GalaxyCubemap.BORDER) / 4 * 4;
		return Math.max(64, Math.min(GalaxyCubemap.DEFAULT_RESOLUTION, fit));
	}

	private static @Nullable StarMesh buildStars(GalaxyModel model, Atlas atlas) {
		long start = System.nanoTime();
		GalaxyStars stars = GalaxyStars.generate(model, GalaxyStars.DEFAULT_COUNT);
		int halos = stars.haloCount();
		int quads = GalaxyCubemap.FACES + stars.count() + halos;
		VertexFormat format = DefaultVertexFormat.POSITION_TEX_COLOR;
		ByteBuffer copy;
		int indexCount;
		try (ByteBufferBuilder bytes = ByteBufferBuilder.exactlySized(quads * 4 * format.getVertexSize())) {
			BufferBuilder builder = new BufferBuilder(bytes, PrimitiveTopology.QUADS, format);
			skyCube(builder, atlas);
			for (int i = 0; i < stars.count(); i++) {
				double m = stars.magnitude(i);
				quad(builder, stars, i, GalaxyStars.halfSize(m), 0, GalaxyStars.intensity(m), atlas);
			}
			for (int i = 0; i < stars.count(); i++) {
				double m = stars.magnitude(i);
				double halo = GalaxyStars.haloIntensity(m);
				if (halo > 0.0) {
					quad(builder, stars, i, GalaxyStars.haloHalfSize(m), 1, halo, atlas);
				}
			}
			try (MeshData built = builder.buildOrThrow()) {
				ByteBuffer vertices = built.vertexBuffer();
				copy = ByteBuffer.allocateDirect(vertices.remaining()).order(ByteOrder.nativeOrder());
				copy.put(vertices).flip();
				indexCount = built.drawState().indexCount() - EarthDepthMask.INDEX_COUNT;
			}
		}
		SkyImages strip = strip(atlas);
		starsMillis = (System.nanoTime() - start) / 1.0e6;
		return new StarMesh(copy, indexCount, stars.count(), halos, strip);
	}

	/**
	 * Cube du fond, vu de l'intérieur, de demi-arête {@value #SKY_HALF_SIZE} (à l'échelle : la vue seule le place) : 4 sommets
	 * par face dans l'ordre des faces de {@link GalaxyCubemap}, coin {@code (n + a·t_u + b·t_v)·demi-arête} et UV de l'atlas aux
	 * mêmes (a, b), blancs ; tournés dans le sens direct vu de l'intérieur ({@code (−1,−1), (1,−1), (1,1), (−1,1)}, l'inverse du
	 * cube de la Terre), bien que le pipeline additif n'élimine pas les faces (de l'intérieur, chaque direction n'en traverse
	 * qu'une).
	 */
	private static void skyCube(BufferBuilder builder, Atlas atlas) {
		int[][] corners = {{-1, -1}, {1, -1}, {1, 1}, {-1, 1}};
		for (int face = 0; face < GalaxyCubemap.FACES; face++) {
			int[] n = GalaxyCubemap.normal(face);
			int[] tu = GalaxyCubemap.tangentU(face);
			int[] tv = GalaxyCubemap.tangentV(face);
			for (int[] corner : corners) {
				int a = corner[0];
				int b = corner[1];
				float u = (float) ((GalaxyCubemap.column(face) * atlas.cell() + GalaxyCubemap.BORDER + (a + 1) * 0.5 * atlas.resolution()) / atlas.width());
				float v = (float) ((GalaxyCubemap.row(face) * atlas.cell() + GalaxyCubemap.BORDER + (b + 1) * 0.5 * atlas.resolution()) / atlas.height());
				builder.addVertex(SKY_HALF_SIZE * (n[0] + a * tu[0] + b * tv[0]), SKY_HALF_SIZE * (n[1] + a * tu[1] + b * tv[1]),
					SKY_HALF_SIZE * (n[2] + a * tu[2] + b * tv[2])).setUv(u, v).setColor(-1);
			}
		}
	}

	/**
	 * Quad d'une étoile à {@value #STAR_DISTANCE} unités, perpendiculaire à sa direction, de demi-taille angulaire
	 * {@code halfSize} (radians), sur la case {@code cell} du sprite (0 cœur, 1 halo), intensité en alpha.
	 */
	private static void quad(BufferBuilder builder, GalaxyStars stars, int i, double halfSize, int cell, double intensity, Atlas atlas) {
		float dx = stars.x(i);
		float dy = stars.y(i);
		float dz = stars.z(i);
		// Base du plan tangent : e1 = up × d, e2 = d × e1.
		float ux = Math.abs(dy) > 0.9F ? 1.0F : 0.0F;
		float uy = Math.abs(dy) > 0.9F ? 0.0F : 1.0F;
		float e1x = uy * dz;
		float e1y = -ux * dz;
		float e1z = ux * dy - uy * dx;
		float k = 1.0F / (float) Math.sqrt(e1x * e1x + e1y * e1y + e1z * e1z);
		e1x *= k;
		e1y *= k;
		e1z *= k;
		float e2x = dy * e1z - dz * e1y;
		float e2y = dz * e1x - dx * e1z;
		float e2z = dx * e1y - dy * e1x;
		float h = (float) (halfSize * STAR_DISTANCE);
		float cx = dx * STAR_DISTANCE;
		float cy = dy * STAR_DISTANCE;
		float cz = dz * STAR_DISTANCE;
		float x0 = Atlas.spriteX(cell);
		float y0 = atlas.cellsHeight() + SPRITE_MARGIN;
		float u0 = (x0 + 0.5F) / atlas.width();
		float u1 = (x0 + SPRITE_CELL - 0.5F) / atlas.width();
		float v0 = (y0 + 0.5F) / atlas.height();
		float v1 = (y0 + SPRITE_CELL - 0.5F) / atlas.height();
		int color = Math.clamp(Math.round(intensity * 255.0), 0, 255) << 24 | stars.rgb(i);
		builder.addVertex(cx - h * e1x - h * e2x, cy - h * e1y - h * e2y, cz - h * e1z - h * e2z).setUv(u0, v1).setColor(color);
		builder.addVertex(cx + h * e1x - h * e2x, cy + h * e1y - h * e2y, cz + h * e1z - h * e2z).setUv(u1, v1).setColor(color);
		builder.addVertex(cx + h * e1x + h * e2x, cy + h * e1y + h * e2y, cz + h * e1z + h * e2z).setUv(u1, v0).setColor(color);
		builder.addVertex(cx - h * e1x + h * e2x, cy - h * e1y + h * e2y, cz - h * e1z + h * e2z).setUv(u0, v0).setColor(color);
	}

	/**
	 * Bande du sprite, 3 niveaux : blanc, profil en alpha ({@link GalaxyStars#coreProfile} puis {@link GalaxyStars#haloProfile}),
	 * transparente ailleurs (blanc d'alpha nul : pas de liseré sombre au filtrage) ; niveaux suivants par moyenne de 2×2 texels.
	 */
	private static SkyImages strip(Atlas atlas) {
		int width = atlas.width();
		int height = STRIP_HEIGHT;
		int[] pixels = new int[width * height];
		Arrays.fill(pixels, 0x00FFFFFF);
		for (int cell = 0; cell < 2; cell++) {
			int x0 = Atlas.spriteX(cell);
			for (int y = 0; y < SPRITE_CELL; y++) {
				for (int x = 0; x < SPRITE_CELL; x++) {
					double px = (x + 0.5) / SPRITE_CELL * 2.0 - 1.0;
					double py = (y + 0.5) / SPRITE_CELL * 2.0 - 1.0;
					double r = Math.sqrt(px * px + py * py);
					double alpha = cell == 0 ? GalaxyStars.coreProfile(r) : GalaxyStars.haloProfile(r);
					pixels[(SPRITE_MARGIN + y) * width + x0 + x] = Math.clamp((int) Math.round(alpha * 255.0), 0, 255) << 24 | 0xFFFFFF;
				}
			}
		}
		return images(pixels, width, height, atlas.resolution(), 0);
	}

	private static @Nullable SkyImages buildSky(GalaxyModel model, Atlas atlas, int threads, AtomicBoolean cancelled) {
		long start = System.nanoTime();
		GalaxyCubemap cubemap = GalaxyCubemap.generate(model, atlas.resolution(), threads, cancelled::get);
		if (cubemap == null) {
			return null;
		}
		SkyImages images = images(cubemap.pixels(), cubemap.width(), cubemap.height(), atlas.resolution(), atlas.cell());
		skyMillis = (System.nanoTime() - start) / 1.0e6;
		if (cancelled.get()) {
			images.close();
			return null;
		}
		return images;
	}

	/**
	 * Les {@value #MIP_LEVELS} niveaux d'une image ARGB (côtés divisibles par 4) en mémoire native ; {@code cell > 0} (fond) : le
	 * niveau 0 en {@value GalaxyCubemap#FACES} images d'une case ({@code cell} texels de côté, à la place de la face dans l'atlas).
	 */
	private static SkyImages images(int[] argb, int width, int height, int faceResolution, int cell) {
		SkyImages images = allocate(width, height, faceResolution, cell);
		boolean filled = false;
		try {
			int[] pixels = argb;
			int w = width;
			int h = height;
			for (int level = 0; level < MIP_LEVELS; level++) {
				if (level == 0 && images.cells() != null) {
					for (int face = 0; face < GalaxyCubemap.FACES; face++) {
						copy(pixels, w, GalaxyCubemap.column(face) * cell, GalaxyCubemap.row(face) * cell, images.cells()[face]);
					}
				} else {
					copy(pixels, w, 0, 0, images.levels()[level]);
				}
				if (level + 1 < MIP_LEVELS) {
					pixels = halve(pixels, w, h);
					w /= 2;
					h /= 2;
				}
			}
			filled = true;
			return images;
		} finally {
			if (!filled) {
				images.close();
			}
		}
	}

	/** Les images de {@link #images}, aux mêmes tailles, au contenu encore indéterminé. */
	private static SkyImages allocate(int width, int height, int faceResolution, int cell) {
		SkyImages images = new SkyImages(new NativeImage[MIP_LEVELS], cell > 0 ? new NativeImage[GalaxyCubemap.FACES] : null, faceResolution);
		boolean complete = false;
		try {
			for (int level = 0; level < MIP_LEVELS; level++) {
				if (level == 0 && images.cells() != null) {
					for (int face = 0; face < GalaxyCubemap.FACES; face++) {
						images.cells()[face] = new NativeImage(cell, cell, false);
						NATIVE_IMAGES.incrementAndGet();
					}
				} else {
					images.levels()[level] = new NativeImage(width >> level, height >> level, false);
					NATIVE_IMAGES.incrementAndGet();
				}
			}
			complete = true;
			return images;
		} finally {
			if (!complete) {
				images.close();
			}
		}
	}

	/** Copie dans {@code image} le rectangle de sa taille pris en ({@code x0}, {@code y0}) dans les pixels ARGB de largeur {@code width}. */
	static void copy(int[] pixels, int width, int x0, int y0, NativeImage image) {
		for (int y = 0; y < image.getHeight(); y++) {
			for (int x = 0; x < image.getWidth(); x++) {
				image.setPixel(x, y, pixels[(y0 + y) * width + x0 + x]);
			}
		}
	}

	/** Niveau de mipmap suivant : moyenne de 2×2 texels par canal, alpha compris (les cases restent alignées : côtés pairs). */
	static int[] halve(int[] pixels, int width, int height) {
		int w = width / 2;
		int h = height / 2;
		int[] out = new int[w * h];
		for (int y = 0; y < h; y++) {
			for (int x = 0; x < w; x++) {
				int a = pixels[2 * y * width + 2 * x];
				int b = pixels[2 * y * width + 2 * x + 1];
				int c = pixels[(2 * y + 1) * width + 2 * x];
				int d = pixels[(2 * y + 1) * width + 2 * x + 1];
				int result = 0;
				for (int shift = 0; shift <= 24; shift += 8) {
					int sum = ((a >>> shift) & 0xFF) + ((b >>> shift) & 0xFF) + ((c >>> shift) & 0xFF) + ((d >>> shift) & 0xFF);
					result |= ((sum + 2) >> 2) << shift;
				}
				out[y * w + x] = result;
			}
		}
		return out;
	}

	// --- Fichier gardé sur le disque (fils de fond) -----------------------------------------------------------------------

	/** Étoiles et bande du sprite relues du disque, ou null s'il faut les calculer (pas de fichier pour cette clé, ou inutilisable). */
	private static @Nullable StarMesh readStars(Source source, Path folder) {
		long start = System.nanoTime();
		SkyImages strip = null;
		StarMesh kept = null;
		try (GalaxyCacheFile file = GalaxyCacheFile.open(folder, source.key)) {
			if (file == null) {
				return null;
			}
			ByteBuffer vertices = ByteBuffer.allocateDirect(file.sectionBytes(GalaxyCacheFile.VERTICES)).order(ByteOrder.nativeOrder());
			file.read(GalaxyCacheFile.VERTICES, vertices);
			strip = allocate(source.atlas.width(), STRIP_HEIGHT, source.atlas.resolution(), 0);
			for (int level = 0; level < MIP_LEVELS; level++) {
				file.read(GalaxyCacheFile.STRIP + level, strip.levels()[level].getPixelBytes());
			}
			starsMillis = (System.nanoTime() - start) / 1.0e6;
			int stars = GalaxyStars.DEFAULT_COUNT;
			kept = new StarMesh(vertices.flip(), 6 * (stars + file.halos()), stars, file.halos(), strip);
		} catch (IOException | RuntimeException e) {
			// Fermeture du fichier comprise : rien n'est rendu.
			kept = null;
			unusable(source, folder, e);
		} finally {
			if (kept == null && strip != null) {
				strip.close();
			}
		}
		return kept;
	}

	/** Fond relu du disque, ou null s'il faut le calculer ou si la génération est abandonnée (relu section par section). */
	private static @Nullable SkyImages readSky(Source source, Path folder) {
		long start = System.nanoTime();
		Atlas atlas = source.atlas;
		SkyImages images = null;
		boolean read = false;
		try (GalaxyCacheFile file = GalaxyCacheFile.open(folder, source.key)) {
			if (file == null) {
				return null;
			}
			images = allocate(atlas.width(), atlas.cellsHeight(), atlas.resolution(), atlas.cell());
			int section = GalaxyCacheFile.CELLS;
			for (ByteBuffer pixels : pixels(images)) {
				if (source.cancelled.get()) {
					return null;
				}
				file.read(section++, pixels);
			}
			skyMillis = (System.nanoTime() - start) / 1.0e6;
			read = true;
		} catch (IOException | RuntimeException e) {
			read = false;
			unusable(source, folder, e);
		} finally {
			if (!read && images != null) {
				images.close();
			}
		}
		return read ? images : null;
	}

	private static void unusable(Source source, Path folder, Exception cause) {
		SpaceCraft.LOGGER.warn("[Galaxy] {} inutilisable, Voie lactée recalculée : {}", folder.resolve(source.key.fileName()), cause.toString());
	}

	/** Mémoire des images du fond, dans l'ordre des sections du fichier : les cases du niveau 0, puis les niveaux 1 et suivants. */
	private static List<ByteBuffer> pixels(SkyImages sky) {
		List<ByteBuffer> pixels = new ArrayList<>();
		for (NativeImage cell : sky.cells()) {
			pixels.add(cell.getPixelBytes());
		}
		for (int level = 1; level < MIP_LEVELS; level++) {
			pixels.add(sky.levels()[level].getPixelBytes());
		}
		return pixels;
	}

	/**
	 * Garde sur le disque une Voie lactée qui vient d'être calculée puis affichée, sur un fil de priorité minimale. Le fil devient
	 * propriétaire de {@code sky} et le ferme, même si le joueur quitte le monde entre-temps ; la bande du sprite, déjà fermée après son
	 * envoi, est recalculée (quelques millisecondes).
	 */
	private static void keep(Source source, Path folder, StarMesh stars, SkyImages sky) {
		Thread thread = new Thread(() -> {
			long start = System.nanoTime();
			try (sky; SkyImages strip = strip(source.atlas)) {
				List<ByteBuffer> sections = new ArrayList<>();
				sections.add(stars.vertices.duplicate());
				for (NativeImage level : strip.levels()) {
					sections.add(level.getPixelBytes());
				}
				sections.addAll(pixels(sky));
				long bytes = GalaxyCacheFile.write(folder, source.key, stars.halos, sections);
				SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[Galaxy] Voie lactée gardée sur le disque : %s (%.1f Mo, %.0f ms)",
					folder.resolve(source.key.fileName()), bytes / 1048576.0, (System.nanoTime() - start) / 1.0e6));
			} catch (IOException | RuntimeException e) {
				cacheWriteFailed = true;
				SpaceCraft.LOGGER.warn("[Galaxy] Voie lactée non gardée dans {}, pas d'autre essai avant le prochain lancement : {}", folder,
					e.toString());
			}
		}, "SpaceCraft galaxy cache");
		thread.setDaemon(true);
		thread.setPriority(Thread.MIN_PRIORITY);
		thread.start();
	}

	// --- Envoi au GPU (thread de rendu) ----------------------------------------------------------------------------------

	private static <T> @Nullable T join(CompletableFuture<@Nullable T> future, String what) {
		try {
			return future.join();
		} catch (RuntimeException e) {
			SpaceCraft.LOGGER.error("[Galaxy] {} de la Voie lactée impossibles à calculer", what, e);
			failed = true;
			return null;
		}
	}

	/** Étoiles prêtes : texture entière (fond encore vide), bande du sprite à ses 3 niveaux, tampon des sommets. */
	private static void installStars(StarMesh stars) {
		long start = System.nanoTime();
		stars.installed = true;
		try (SkyImages strip = stars.strip) {
			GpuDevice device = RenderSystem.getDevice();
			Atlas atlas = Atlas.of(strip.resolution());
			texture = device.createTexture(() -> "Space galaxy sky and stars", GpuTexture.USAGE_COPY_DST | GpuTexture.USAGE_TEXTURE_BINDING,
				GpuFormat.RGBA8_UNORM, atlas.width(), atlas.height(), 1, MIP_LEVELS);
			textureView = device.createTextureView(texture);
			CommandEncoder encoder = device.createCommandEncoder();
			for (int level = 0; level < MIP_LEVELS; level++) {
				NativeImage image = strip.levels()[level];
				encoder.writeToTexture(texture, image, level, 0, 0, atlas.cellsHeight() >> level);
			}
			mesh = device.createBuffer(() -> "Space galaxy sky cube and stars", GpuBuffer.USAGE_VERTEX, stars.vertices.duplicate());
			starIndexCount = stars.starIndexCount;
			starCount = stars.stars;
			haloCount = stars.halos;
			resolution = atlas.resolution();
		}
		uploadNanos += System.nanoTime() - start;
	}

	/**
	 * Une étape de l'envoi du fond : une case du niveau 0 par image (6 images), puis les cases des niveaux 1 et 2 (une image
	 * chacun) ; à la fin, le fond est affiché et les images CPU sont fermées, ou confiées au fil qui les garde sur le disque.
	 */
	private static void uploadStep(SkyImages images) {
		GpuTexture target = texture;
		if (target == null) {
			return;
		}
		long start = System.nanoTime();
		CommandEncoder encoder = RenderSystem.getDevice().createCommandEncoder();
		int cell = images.resolution() + 2 * GalaxyCubemap.BORDER;
		if (uploadStep < GalaxyCubemap.FACES) {
			int x = GalaxyCubemap.column(uploadStep) * cell;
			int y = GalaxyCubemap.row(uploadStep) * cell;
			encoder.writeToTexture(target, images.cells()[uploadStep], 0, 0, x, y);
		} else {
			int level = uploadStep - GalaxyCubemap.FACES + 1;
			NativeImage image = images.levels()[level];
			encoder.writeToTexture(target, image, level, 0, 0, 0);
		}
		uploadStep++;
		uploadNanos += System.nanoTime() - start;
		if (uploadStep == GalaxyCubemap.FACES + MIP_LEVELS - 1) {
			pendingImages = null;
			skyReady = true;
			Job current = job;
			Path folder = current == null || cacheWriteFailed || current.source.fromDisk() ? null : current.source.folder;
			StarMesh stars = folder == null ? null : current.stars.join();
			if (stars != null) {
				keep(current.source, folder, stars, images);
			} else {
				images.close();
			}
			Stats stats = stats();
			SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[Galaxy] Voie lactée prête (%s, %s) : %d étoiles (%d halos) en %.0f ms, fond %d² par"
				+ " face en %.0f ms, envoi au GPU %.1f ms en tout (fond en %d images), %.1f Mo", stats.palette().id(),
				stats.fromDisk() ? "relue du disque" : "calculée", stats.stars(), stats.halos(), stats.starsMillis(), stats.resolution(),
				stats.skyMillis(), stats.uploadMillis(), GalaxyCubemap.FACES + MIP_LEVELS - 1, stats.gpuBytes() / 1048576.0));
		}
	}
}
