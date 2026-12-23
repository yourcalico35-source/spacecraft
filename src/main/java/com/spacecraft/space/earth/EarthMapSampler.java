package com.spacecraft.space.earth;

import com.spacecraft.space.earth.EarthMapping.OverworldPoint;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.BooleanSupplier;
import net.minecraft.core.Holder;
import net.minecraft.core.QuartPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.Climate;

/**
 * Échantillonnage des biomes de l'Overworld pour la carte de la Terre (P6C_DESIGN §G), sans générer ni charger aucun
 * chunk : {@code BiomeSource#getNoiseBiome(qx, qy, qz, sampler)} avec l'échantillonneur de climat du niveau
 * ({@code ServerChunkCache#getGenerator}, {@code #randomState}, {@code RandomState#sampler}), comme le fait vanilla pour
 * remplir les biomes d'un chunk. Sûr entre fils : la recherche du biome le plus proche garde son dernier résultat par fil
 * ({@code Climate.RTree#lastResult}, un {@code ThreadLocal}), les fonctions de densité hors d'un {@code NoiseChunk} sont
 * pures.
 *
 * <p><b>Hauteur.</b> Le quart de bloc du plus haut bloc de l'Overworld ({@link #samplingQuartY}). Seule la profondeur du
 * climat dépend de y : bien au-dessus du sol, elle est négative, et le biome le plus proche est celui de surface
 * (profondeur 0 et 1 pour la surface, [0,2 ; 0,9] pour les grottes, 1,1 pour le fond, {@code OverworldBiomeBuilder}) : les
 * autres paramètres étant 2D, on obtient le biome de surface de la colonne, jamais une grotte.
 *
 * <p><b>Calcul.</b> Une tâche par bande de {@value #BAND} lignes d'une face sur l'exécuteur fourni (en jeu
 * {@code Util.backgroundExecutor()}), interruptible entre deux lignes. Les biomes sont d'abord relevés par texel, puis la
 * palette est bâtie dans l'ordre des texels sur un seul fil : le résultat ne dépend pas de l'ordre d'exécution des tâches.
 */
public final class EarthMapSampler {
	/** Lignes de texels par tâche. */
	public static final int BAND = 16;

	private final EarthLayout layout;
	private final BiomeSource source;
	private final Climate.Sampler climate;
	private final int quartY;

	public EarthMapSampler(EarthLayout layout, BiomeSource source, Climate.Sampler climate, int quartY) {
		this.layout = layout;
		this.source = source;
		this.climate = climate;
		this.quartY = quartY;
	}

	/** Échantillonneur de la source de biomes réelle de l'Overworld. */
	public static EarthMapSampler of(ServerLevel overworld, EarthLayout layout) {
		return new EarthMapSampler(layout, overworld.getChunkSource().getGenerator().getBiomeSource(),
			overworld.getChunkSource().randomState().sampler(), samplingQuartY(overworld));
	}

	/** Hauteur d'échantillonnage (quarts de bloc) : celle du plus haut bloc du niveau. */
	public static int samplingQuartY(ServerLevel overworld) {
		return QuartPos.fromBlock(overworld.getMaxY());
	}

	/**
	 * Carte calculée : palette ARGB (les catégories d'abord, dans l'ordre de {@link EarthBiomeCategory}, puis les couleurs de
	 * repli rencontrées) et un octet d'indice par texel ({@link EarthMapFormat}).
	 *
	 * @param nanos durée du relevé des biomes (temps mur, sans la palette ni la compression)
	 */
	public record Result(int[] palette, byte[] raw, long nanos) {
	}

	/** Calcul sur le fil appelant (tests, petits échantillons). */
	public Result computeNow() {
		return computeAsync(Runnable::run, () -> false).join();
	}

	/**
	 * Calcul parallèle sur {@code executor}. Si {@code cancelled} devient vrai, les tâches s'arrêtent à la ligne suivante et
	 * le futur échoue par {@link CancellationException}.
	 */
	public CompletableFuture<Result> computeAsync(Executor executor, BooleanSupplier cancelled) {
		@SuppressWarnings("unchecked")
		Holder<Biome>[] biomes = new Holder[EarthMapFormat.RAW_SIZE];
		long start = System.nanoTime();
		List<CompletableFuture<Void>> tasks = new ArrayList<>();
		for (EarthFace face : EarthFace.values()) {
			int n = EarthMapFormat.resolution(face);
			for (int first = 0; first < n; first += BAND) {
				int from = first;
				int to = Math.min(n, first + BAND);
				tasks.add(CompletableFuture.runAsync(() -> sampleRows(face, from, to, biomes, cancelled), executor));
			}
		}
		return CompletableFuture.allOf(tasks.toArray(CompletableFuture[]::new)).thenApply(ignored -> {
			if (cancelled.getAsBoolean()) {
				throw new CancellationException("Calcul de la carte de la Terre annulé");
			}
			long nanos = System.nanoTime() - start;
			return palettize(biomes, nanos);
		});
	}

	private void sampleRows(EarthFace face, int from, int to, Holder<Biome>[] biomes, BooleanSupplier cancelled) {
		int n = EarthMapFormat.resolution(face);
		int offset = EarthMapFormat.offset(face);
		for (int j = from; j < to; j++) {
			if (cancelled.getAsBoolean()) {
				throw new CancellationException("Calcul de la carte de la Terre annulé");
			}
			for (int i = 0; i < n; i++) {
				biomes[offset + j * n + i] = biomeAt(EarthMapFormat.texelToOverworld(layout, face, i, j));
			}
		}
	}

	/** Biome de surface sous un point de l'Overworld. */
	public Holder<Biome> biomeAt(OverworldPoint point) {
		int qx = QuartPos.fromBlock((int) Math.floor(point.x()));
		int qz = QuartPos.fromBlock((int) Math.floor(point.z()));
		return source.getNoiseBiome(qx, quartY, qz, climate);
	}

	/** Palette et indices, dans l'ordre des texels (déterministe). */
	static Result palettize(Holder<Biome>[] biomes, long nanos) {
		List<Integer> palette = new ArrayList<>();
		for (EarthBiomeCategory category : EarthBiomeCategory.values()) {
			palette.add(category.color());
		}
		Map<Holder<Biome>, Integer> indices = new IdentityHashMap<>();
		byte[] raw = new byte[biomes.length];
		for (int t = 0; t < biomes.length; t++) {
			Holder<Biome> biome = biomes[t];
			Integer index = indices.get(biome);
			if (index == null) {
				index = paletteIndex(biome, palette);
				indices.put(biome, index);
			}
			raw[t] = (byte) (int) index;
		}
		int[] colors = new int[palette.size()];
		for (int k = 0; k < colors.length; k++) {
			colors[k] = palette.get(k);
		}
		return new Result(colors, raw, nanos);
	}

	/** Indice de palette d'un biome : sa catégorie, sinon sa couleur de repli (ajoutée si nouvelle, palette bornée). */
	private static int paletteIndex(Holder<Biome> biome, List<Integer> palette) {
		EarthBiomeCategory category = EarthBiomeCategory.of(biome);
		if (category != null) {
			return category.ordinal();
		}
		int color = EarthBiomeCategory.fallbackColor(biome.value());
		int existing = palette.indexOf(color);
		if (existing >= 0) {
			return existing;
		}
		if (palette.size() >= EarthMapFormat.MAX_PALETTE) {
			// Palette pleine (des centaines de biomes de mods sans tag) : la couleur de catégorie la plus proche.
			return nearest(color, palette);
		}
		palette.add(color);
		return palette.size() - 1;
	}

	private static int nearest(int color, List<Integer> palette) {
		int best = 0;
		long bestDistance = Long.MAX_VALUE;
		for (int k = 0; k < palette.size(); k++) {
			int other = palette.get(k);
			long dr = ((color >> 16) & 0xFF) - ((other >> 16) & 0xFF);
			long dg = ((color >> 8) & 0xFF) - ((other >> 8) & 0xFF);
			long db = (color & 0xFF) - (other & 0xFF);
			long distance = dr * dr + dg * dg + db * db;
			if (distance < bestDistance) {
				bestDistance = distance;
				best = k;
			}
		}
		return best;
	}
}
