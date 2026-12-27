package com.spacecraft.client.render.space;

import com.mojang.blaze3d.GpuFormat;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.CommandEncoder;
import com.mojang.blaze3d.systems.GpuDevice;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.FilterMode;
import com.mojang.blaze3d.textures.GpuSampler;
import com.mojang.blaze3d.textures.GpuTexture;
import com.mojang.blaze3d.textures.GpuTextureView;
import com.spacecraft.SpaceCraft;
import com.spacecraft.client.space.ClientEarth;
import com.spacecraft.space.earth.EarthBiomeCategory;
import com.spacecraft.space.earth.EarthFace;
import com.spacecraft.space.earth.EarthMapFormat;
import com.spacecraft.space.sky.LavaSun;
import java.io.IOException;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.Identifier;
import net.minecraft.util.Util;
import org.jspecify.annotations.Nullable;

/**
 * Textures du ciel de l'espace (P6C_DESIGN §H), thread de rendu.
 *
 * <ul>
 *   <li><b>Carte de la Terre</b> : {@code DynamicTexture} bâtie depuis la carte reçue ({@link ClientEarth}), atlas 3×2 de
 *       cases de {@value #CELL} pixels, faces dans l'ordre de {@link EarthFace} (dessus, est, ouest / sud, nord, dessous),
 *       chaque case orientée comme la face (u vers la droite, v vers le bas). Les faces de 256² sont agrandies ×2 par
 *       interpolation bilinéaire des couleurs ; un grain léger et des hauts-fonds clairs le long des côtes donnent du relief.
 *       Peinte sur un fil de fond quand {@link ClientEarth#revision()} change, puis enregistrée sous {@link #MAP_ID}
 *       ({@code TextureManager#register}, l'ancienne est fermée) ; libérée à la déconnexion ({@code TextureManager#release}).</li>
 *   <li><b>Repli</b> : {@code earth_fallback} (même disposition 3×2) tant qu'aucune carte n'est arrivée.</li>
 *   <li><b>Soleil</b> : dessiné par {@link LavaSun} sur un fil de fond à l'approche de l'espace, ou au plus tard à sa première image
 *       ({@link #prepareSun}), une fois par lancement ; envoyé au GPU ({@value LavaSun#SIZE}², trois niveaux, 1,3 Mio) dans l'espace,
 *       puis gardé. En attendant, ou s'il est impossible à dessiner, un cube uni le remplace ({@link #plainView}).</li>
 *   <li><b>Fichiers</b> : atmosphère et nuages ({@code tools/gen_textures.py}).</li>
 * </ul>
 *
 * Échantillonneurs : bord bloqué et filtrage linéaire ({@code SamplerCache#getClampToEdge(LINEAR)}) pour la carte et
 * l'atmosphère, avec niveaux de détail pour le Soleil ({@link GalaxySky#sampler}) : ses gros pixels ne scintillent pas dans une
 * petite fenêtre ; répétition linéaire pour les nuages (motif décalé par face).
 */
public final class EarthTextures {
	/** Côté d'une case de l'atlas de la carte (pixels). */
	public static final int CELL = 512;
	public static final int ATLAS_COLUMNS = 3;
	public static final int ATLAS_ROWS = 2;
	public static final Identifier MAP_ID = SpaceCraft.id("dynamic/earth_map");
	public static final Identifier FALLBACK = SpaceCraft.id("textures/environment/earth_fallback.png");
	public static final Identifier SUN_ID = SpaceCraft.id("dynamic/sun");
	private static final Identifier PLAIN_ID = SpaceCraft.id("dynamic/plain");
	public static final Identifier ATMOSPHERE = SpaceCraft.id("textures/environment/earth_atmosphere.png");
	public static final Identifier CLOUDS = SpaceCraft.id("textures/environment/earth_clouds.png");

	/** Le dessin du Soleil commence ce nombre de blocs sous le seuil de l'espace. */
	public static final double SUN_LEAD = 256.0;

	/** Révision de {@link ClientEarth} demandée (texture installée ou en cours de construction ; −1 : aucune). */
	private static int requestedRevision = -1;
	private static @Nullable DynamicTexture map;
	/** Image de la révision {@link #requestedRevision} en cours de construction sur un fil de fond, ou null. */
	private static @Nullable CompletableFuture<NativeImage> pending;
	private static @Nullable SunTexture sun;
	/** Niveaux de la texture du Soleil, en cours de dessin sur un fil de fond ou pas encore envoyés au GPU, ou null. */
	private static @Nullable CompletableFuture<NativeImage[]> pendingSun;
	/** Le dessin du Soleil a échoué : pas d'autre essai avant la prochaine connexion. */
	private static boolean sunFailed;
	private static @Nullable DynamicTexture plain;

	private EarthTextures() {
	}

	/** Déconnexion : la texture de la carte est libérée ({@code TextureManager#release}), une construction en cours abandonnée. */
	public static void release() {
		if (map != null) {
			Minecraft.getInstance().getTextureManager().release(MAP_ID);
			map = null;
		}
		abandonPending();
		requestedRevision = -1;
		sunFailed = false;
	}

	/** Tests et mise au point : écrit l'atlas de la carte affichée en PNG ; faux sans carte. */
	public static boolean dumpMap(Path file) throws IOException {
		DynamicTexture current = map;
		if (current == null) {
			return false;
		}
		current.getPixels().writeToFile(file);
		return true;
	}

	/** Lance le dessin du Soleil sur un fil de fond (moins d'une seconde), si ce n'est déjà fait : approche de l'espace, puis espace. */
	public static void prepareSun() {
		if (sun == null && pendingSun == null && !sunFailed) {
			pendingSun = CompletableFuture.supplyAsync(EarthTextures::paintSun, Util.backgroundExecutor());
		}
	}

	/** Les niveaux de la texture du Soleil (fil de fond : mémoire native seulement, aucun appel au GPU). */
	private static NativeImage[] paintSun() {
		long start = System.nanoTime();
		int[] pixels = LavaSun.paint();
		NativeImage[] levels = new NativeImage[GalaxySky.MIP_LEVELS];
		try {
			for (int level = 0; level < levels.length; level++) {
				int size = LavaSun.SIZE >> level;
				levels[level] = new NativeImage(size, size, false);
				GalaxySky.copy(pixels, size, 0, 0, levels[level]);
				pixels = GalaxySky.halve(pixels, size, size);
			}
		} catch (RuntimeException | Error e) {
			close(levels);
			throw e;
		}
		SpaceSkyStats.sunBuilt(System.nanoTime() - start);
		return levels;
	}

	private static void close(@Nullable NativeImage[] images) {
		for (NativeImage image : images) {
			if (image != null) {
				image.close();
			}
		}
	}

	/** Texture du Soleil, dessinée si besoin puis envoyée au GPU dès qu'elle est prête, ou null en attendant. */
	static @Nullable GpuTextureView sunView() {
		prepareSun();
		CompletableFuture<NativeImage[]> job = pendingSun;
		if (job != null && job.isDone()) {
			pendingSun = null;
			try {
				long start = System.nanoTime();
				sun = new SunTexture(job.join());
				Minecraft.getInstance().getTextureManager().register(SUN_ID, sun);
				SpaceSkyStats.sunUploaded(System.nanoTime() - start);
			} catch (RuntimeException e) {
				sunFailed = true;
				SpaceCraft.LOGGER.error("Texture du Soleil impossible à dessiner", e);
			}
		}
		return sun == null ? null : sun.getTextureView();
	}

	/** Texture blanche d'un texel : le cube uni du repli, coloré par ses sommets, sans autre pipeline. */
	static GpuTextureView plainView() {
		if (plain == null) {
			NativeImage white = new NativeImage(1, 1, false);
			white.setPixel(0, 0, -1);
			plain = new DynamicTexture(() -> "SpaceCraft plain sun", white);
			Minecraft.getInstance().getTextureManager().register(PLAIN_ID, plain);
		}
		return plain.getTextureView();
	}

	/** {@code DynamicTexture} à niveaux de détail ; ferme les images une fois envoyées, ou si l'envoi échoue. */
	private static final class SunTexture extends AbstractTexture {
		SunTexture(NativeImage[] levels) {
			try {
				GpuDevice device = RenderSystem.getDevice();
				texture = device.createTexture(() -> "SpaceCraft sun", GpuTexture.USAGE_COPY_DST | GpuTexture.USAGE_TEXTURE_BINDING,
					GpuFormat.RGBA8_UNORM, LavaSun.SIZE, LavaSun.SIZE, 1, levels.length);
				textureView = device.createTextureView(texture);
				CommandEncoder encoder = device.createCommandEncoder();
				for (int level = 0; level < levels.length; level++) {
					encoder.writeToTexture(texture, levels[level], level, 0, 0, 0);
				}
			} catch (RuntimeException | Error e) {
				close();
				throw e;
			} finally {
				EarthTextures.close(levels);
			}
		}
	}

	/** Case (colonne, ligne) d'une face dans l'atlas. */
	public static int column(EarthFace face) {
		return face.ordinal() % ATLAS_COLUMNS;
	}

	public static int row(EarthFace face) {
		return face.ordinal() / ATLAS_COLUMNS;
	}

	/** Vue de la texture de la Terre : la carte si elle est arrivée, sinon le repli. */
	public static GpuTextureView earthView() {
		DynamicTexture current = mapTexture();
		return current != null ? current.getTextureView() : texture(FALLBACK).getTextureView();
	}

	/** La carte calculée est affichée (et non le repli). */
	public static boolean showsMap() {
		return mapTexture() != null;
	}

	public static GpuTextureView view(Identifier id) {
		return texture(id).getTextureView();
	}

	public static GpuSampler clampLinear() {
		return RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR);
	}

	public static GpuSampler repeatLinear() {
		return RenderSystem.getSamplerCache().getRepeat(FilterMode.LINEAR);
	}

	private static AbstractTexture texture(Identifier id) {
		return Minecraft.getInstance().getTextureManager().getTexture(id);
	}

	/**
	 * Texture de la carte à jour, ou null sans carte. Une nouvelle carte ({@link ClientEarth#revision()}) est peinte sur un fil
	 * de fond ({@code Util.backgroundExecutor()}, ~0,1 s pour 1,5 million de pixels) ; l'ancienne texture (ou le repli) reste
	 * affichée jusqu'à l'envoi de la nouvelle au GPU, sur le thread de rendu.
	 */
	private static @Nullable DynamicTexture mapTexture() {
		int revision = ClientEarth.revision();
		if (revision != requestedRevision) {
			requestedRevision = revision;
			startBuild();
		}
		CompletableFuture<NativeImage> job = pending;
		if (job != null && job.isDone()) {
			pending = null;
			NativeImage image = null;
			try {
				image = job.join();
			} catch (RuntimeException e) {
				SpaceCraft.LOGGER.error("Texture de la carte de la Terre impossible à construire", e);
			}
			if (image != null) {
				long start = System.nanoTime();
				DynamicTexture texture = new DynamicTexture(() -> "SpaceCraft earth map", image);
				Minecraft.getInstance().getTextureManager().register(MAP_ID, texture);
				map = texture;
				SpaceSkyStats.mapUploaded(System.nanoTime() - start);
			}
		}
		return map;
	}

	private static void startBuild() {
		abandonPending();
		int[] palette = ClientEarth.palette();
		byte[] raw = ClientEarth.raw();
		if (palette == null || raw == null) {
			if (map != null) {
				Minecraft.getInstance().getTextureManager().release(MAP_ID);
				map = null;
			}
			return;
		}
		// Les tableaux de ClientEarth ne sont jamais modifiés : une nouvelle carte en apporte d'autres.
		pending = CompletableFuture.supplyAsync(() -> paint(palette, raw), Util.backgroundExecutor());
	}

	/** Construction abandonnée (carte remplacée, déconnexion) : son image sera fermée dès qu'elle sera prête. */
	private static void abandonPending() {
		CompletableFuture<NativeImage> job = pending;
		pending = null;
		if (job != null) {
			job.thenAccept(NativeImage::close);
		}
	}

	/** Atlas peint (fil de fond : mémoire native seulement, aucun appel au GPU). */
	private static NativeImage paint(int[] palette, byte[] raw) {
		long start = System.nanoTime();
		NativeImage image = new NativeImage(CELL * ATLAS_COLUMNS, CELL * ATLAS_ROWS, false);
		try {
			for (EarthFace face : EarthFace.values()) {
				paintFace(image, face, palette, raw);
			}
		} catch (RuntimeException e) {
			image.close();
			throw e;
		}
		SpaceSkyStats.mapBuilt(System.nanoTime() - start);
		return image;
	}

	/** Case d'une face : couleur bilinéaire des texels, hauts-fonds le long des côtes, grain déterministe. */
	private static void paintFace(NativeImage image, EarthFace face, int[] palette, byte[] raw) {
		int n = EarthMapFormat.resolution(face);
		int offset = EarthMapFormat.offset(face);
		int[] colors = new int[n * n];
		for (int j = 0; j < n; j++) {
			for (int i = 0; i < n; i++) {
				colors[j * n + i] = texelColor(palette, raw, offset, n, i, j);
			}
		}
		int x0 = column(face) * CELL;
		int y0 = row(face) * CELL;
		double step = (double) n / CELL;
		for (int y = 0; y < CELL; y++) {
			double ty = (y + 0.5) * step - 0.5;
			int j0 = Math.clamp((int) Math.floor(ty), 0, n - 1);
			int j1 = Math.min(n - 1, j0 + 1);
			double fy = Math.clamp(ty - j0, 0.0, 1.0);
			for (int x = 0; x < CELL; x++) {
				double tx = (x + 0.5) * step - 0.5;
				int i0 = Math.clamp((int) Math.floor(tx), 0, n - 1);
				int i1 = Math.min(n - 1, i0 + 1);
				double fx = Math.clamp(tx - i0, 0.0, 1.0);
				int top = mix(colors[j0 * n + i0], colors[j0 * n + i1], fx);
				int bottom = mix(colors[j1 * n + i0], colors[j1 * n + i1], fx);
				int color = mix(top, bottom, fy);
				image.setPixel(x0 + x, y0 + y, grain(color, face.ordinal(), x, y));
			}
		}
	}

	private static int texelColor(int[] palette, byte[] raw, int offset, int n, int i, int j) {
		int index = raw[offset + j * n + i] & 0xFF;
		int color = palette[index];
		if (index == EarthBiomeCategory.RIVER.ordinal()) {
			// Rivière : plus étroite qu'un texel (32 à 128 blocs d'Overworld), elle ferait un pointillé bleu sur les terres ; elle
			// prend la couleur de la terre voisine, à peine bleuie.
			int land = landAround(palette, raw, offset, n, i, j);
			return land == 0 ? color : mix(land, color, 0.3);
		}
		if (isWater(index) && touchesLand(raw, offset, n, i, j)) {
			// Hauts-fonds : l'eau qui borde une terre est un peu plus claire.
			return mix(color, 0xFF4F9AC8, 0.3);
		}
		return color;
	}

	/** Couleur de terre la plus fréquente parmi les 8 voisins (ni eau ni rivière), ou 0 s'il n'y en a pas. */
	private static int landAround(int[] palette, byte[] raw, int offset, int n, int i, int j) {
		int best = 0;
		int bestCount = 0;
		int[] seen = new int[8];
		int[] counts = new int[8];
		int distinct = 0;
		for (int dj = -1; dj <= 1; dj++) {
			for (int di = -1; di <= 1; di++) {
				int ni = i + di;
				int nj = j + dj;
				if ((di == 0 && dj == 0) || ni < 0 || ni >= n || nj < 0 || nj >= n) {
					continue;
				}
				int other = raw[offset + nj * n + ni] & 0xFF;
				if (isWater(other) || other == EarthBiomeCategory.RIVER.ordinal()) {
					continue;
				}
				int k = 0;
				while (k < distinct && seen[k] != other) {
					k++;
				}
				if (k == distinct) {
					seen[distinct++] = other;
				}
				if (++counts[k] > bestCount) {
					bestCount = counts[k];
					best = palette[other];
				}
			}
		}
		return best;
	}

	private static boolean isWater(int index) {
		return index == EarthBiomeCategory.OCEAN.ordinal() || index == EarthBiomeCategory.DEEP_OCEAN.ordinal()
			|| index == EarthBiomeCategory.FROZEN_OCEAN.ordinal();
	}

	private static boolean touchesLand(byte[] raw, int offset, int n, int i, int j) {
		for (int d = 0; d < 4; d++) {
			int ni = i + (d == 0 ? 1 : d == 1 ? -1 : 0);
			int nj = j + (d == 2 ? 1 : d == 3 ? -1 : 0);
			if (ni >= 0 && ni < n && nj >= 0 && nj < n) {
				int other = raw[offset + nj * n + ni] & 0xFF;
				if (!isWater(other) && other != EarthBiomeCategory.RIVER.ordinal()) {
					return true;
				}
			}
		}
		return false;
	}

	/** Grain de ±3 % de luminosité, hachage déterministe de la position. */
	private static int grain(int color, int face, int x, int y) {
		int h = x * 0x27D4EB2D ^ y * 0x165667B1 ^ face * 0x61C88647;
		h ^= h >>> 15;
		h *= 0x2C1B3C6D;
		h ^= h >>> 12;
		double k = 1.0 + ((h & 0xFF) / 255.0 - 0.5) * 0.06;
		int r = Math.clamp(Math.round(((color >> 16) & 0xFF) * k), 0, 255);
		int g = Math.clamp(Math.round(((color >> 8) & 0xFF) * k), 0, 255);
		int b = Math.clamp(Math.round((color & 0xFF) * k), 0, 255);
		return 0xFF000000 | r << 16 | g << 8 | b;
	}

	private static int mix(int a, int b, double k) {
		int r = (int) Math.round(((a >> 16) & 0xFF) + (((b >> 16) & 0xFF) - ((a >> 16) & 0xFF)) * k);
		int g = (int) Math.round(((a >> 8) & 0xFF) + (((b >> 8) & 0xFF) - ((a >> 8) & 0xFF)) * k);
		int bl = (int) Math.round((a & 0xFF) + ((b & 0xFF) - (a & 0xFF)) * k);
		return 0xFF000000 | r << 16 | g << 8 | bl;
	}
}
