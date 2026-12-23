package com.spacecraft.test.client;

import com.spacecraft.SpaceCraft;
import com.spacecraft.client.render.multicell.MultiCellPartGeometry;
import com.spacecraft.client.render.multicell.MultiCellPartModel;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.block.multicell.FootprintBlock;
import com.spacecraft.grid.construction.BuildStage;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.renderer.block.BlockStateModelSet;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Coût à froid de la matérialisation L2 <b>sur le fil de rendu</b> (docs/MULTICELL_L2_DESIGN.md §12.8), mesure seulement. Pire cas
 * réaliste : un vaisseau de tous les blocs à empreinte du jeu (bloc de test exclu) dans les 24 orientations, vu pour la première
 * fois, si ses cases étaient demandées par le fil de rendu (fantôme de construction, fissures, compilation synchrone d'une section
 * près du joueur ; le maillage des vaisseaux, lui, tourne sur ses fils). Après trois rechargements ({@link MultiCellBudget#measure} :
 * cache L2 vide), le fil de rendu demande les parts de toutes les cases, palier complet et état visible de repos, par
 * {@code collectParts} comme le maillage ; chaque couple (bloc, orientation) est chronométré, puis le tout une seconde fois (tout en
 * cache). Lancé seul ({@code -PclientTests=L2ColdCost}), le code de cuisson n'est pas encore compilé par le JIT : c'est le cas d'un
 * premier vaisseau dans une session. Un appel d'échauffement non chronométré précède la mesure (le premier appel de
 * {@code collectParts} paie le chargement et l'interprétation du code, indépendamment de L2 : sans matérialisation, il coûtait 8 à
 * 14 ms) ; le pire couple rapporté est le pire parmi ceux qui matérialisent au moins une fois, le maximum brut restant au journal.
 * Échec seulement si une part demandée n'est pas dans le cache ensuite.
 */
public class L2ColdCostClientGameTest implements FabricClientGameTest {
	/** Capacité de départ des listes de parts (supérieure au nombre de parts d'une case). */
	private static final int WARM_CAPACITY = 64;

	/** Mesure d'un couple (bloc, orientation) : matérialisations faites et durée. */
	private record Sample(String block, ShapeOrientation orientation, int bakes, long nanos) {
	}

	@Override
	public void runTest(ClientGameTestContext context) {
		if (!ClientTestFilter.enabled(this)) {
			return;
		}
		try (TestSingleplayerContext world = context.worldBuilder().create()) {
			MultiCellBudget.measure(context, "L2 coût à froid (rechargement)");
			String report = context.computeOnClient(minecraft -> {
				BlockStateModelSet models = minecraft.getModelManager().getBlockStateModelSet();
				List<Block> blocks = BuiltInRegistries.BLOCK.stream().filter(block -> block instanceof FootprintBlock)
					.filter(block -> !BuiltInRegistries.BLOCK.getKey(block).getPath().equals("test_footprint")).toList();
				MultiCellPartModel.resetTrace();
				String warmup = warmUp(models, blocks);
				List<Sample> cold = pass(models, blocks, true);
				List<Sample> warm = pass(models, blocks, false);
				return summary(blocks.size(), warmup, cold, warm);
			});
			SpaceCraft.LOGGER.info(report);
		}
	}

	/**
	 * Échauffement non chronométré : un appel de {@code collectParts} sur la première part L2 du premier bloc dont la rotation n'est
	 * pas encore en cache, de sorte que le chemin de matérialisation (et non seulement celui de la lecture) soit chargé et exécuté une
	 * fois. Ce couple est donc matérialisé hors mesure. Rend le couple, pour le journal.
	 */
	private static String warmUp(BlockStateModelSet models, List<Block> blocks) {
		FootprintBlock footprint = (FootprintBlock) blocks.getFirst();
		for (ShapeOrientation orientation : ShapeOrientation.values()) {
			BlockState main = blocks.getFirst().defaultBlockState().setValue(FootprintBlock.ORIENTATION, orientation)
				.setValue(BuildStage.PROPERTY, BuildStage.COMPLETE);
			for (int part = 0; part < footprint.spec().footprint().parts(); part++) {
				if (models.get(footprint.cellState(main, part)) instanceof MultiCellPartModel model && model.geometry().cached(model.group()) == null) {
					model.collectParts(RandomSource.create(42L), new ArrayList<>(WARM_CAPACITY));
					return model.geometry().model() + " / " + model.group().getSerializedName();
				}
			}
		}
		return "aucune rotation à matérialiser dans le premier bloc";
	}

	/**
	 * Une passe sur le fil de rendu : pour chaque bloc et chaque orientation, parts de toutes ses cases. {@code first} : compte les
	 * couples absents du cache avant la demande (matérialisations) ; sinon, exige que tout soit en cache.
	 */
	private static List<Sample> pass(BlockStateModelSet models, List<Block> blocks, boolean first) {
		List<Sample> samples = new ArrayList<>();
		// Capacité acquise avant le chronomètre : la liste ne grandit pas dans la zone mesurée.
		List<BlockStateModelPart> parts = new ArrayList<>(WARM_CAPACITY);
		RandomSource random = RandomSource.create(42L);
		for (Block block : blocks) {
			FootprintBlock footprint = (FootprintBlock) block;
			String name = BuiltInRegistries.BLOCK.getKey(block).getPath();
			int cells = footprint.spec().footprint().parts();
			for (ShapeOrientation orientation : ShapeOrientation.values()) {
				BlockState main = block.defaultBlockState().setValue(FootprintBlock.ORIENTATION, orientation)
					.setValue(BuildStage.PROPERTY, BuildStage.COMPLETE);
				List<MultiCellPartModel> lazy = new ArrayList<>();
				// Couples (géométrie par identité, groupe) distincts absents du cache : matérialisations de ce couple.
				Set<List<Object>> missing = new HashSet<>();
				for (int part = 0; part < cells; part++) {
					if (models.get(footprint.cellState(main, part)) instanceof MultiCellPartModel model) {
						lazy.add(model);
						boolean cached = model.geometry().cached(model.group()) != null;
						if (!first && !cached) {
							throw new AssertionError("[L2] coût à froid : " + model.geometry().model() + " / " + model.group().getSerializedName()
								+ " absent du cache après la première passe");
						}
						if (!cached) {
							missing.add(List.of(model.geometry(), model.group()));
						}
					}
				}
				long start = System.nanoTime();
				for (MultiCellPartModel model : lazy) {
					parts.clear();
					model.collectParts(random, parts);
				}
				samples.add(new Sample(name, orientation, missing.size(), System.nanoTime() - start));
			}
		}
		return samples;
	}

	private static String summary(int blockCount, String warmup, List<Sample> cold, List<Sample> warm) {
		long coldNanos = cold.stream().mapToLong(Sample::nanos).sum();
		long warmNanos = warm.stream().mapToLong(Sample::nanos).sum();
		int bakes = cold.stream().mapToInt(Sample::bakes).sum();
		Sample raw = cold.stream().max((a, b) -> Long.compare(a.nanos(), b.nanos())).orElseThrow();
		// Pire couple parmi ceux qui matérialisent : un couple sans matérialisation ne mesure pas L2.
		Sample worst = cold.stream().filter(sample -> sample.bakes() > 0).max((a, b) -> Long.compare(a.nanos(), b.nanos())).orElse(raw);
		Sample first = cold.getFirst();
		List<Sample> later = cold.subList(Math.min(cold.size(), ShapeOrientation.values().length), cold.size());
		Sample worstLater = later.stream().filter(sample -> sample.bakes() > 0).max((a, b) -> Long.compare(a.nanos(), b.nanos())).orElse(worst);
		StringBuilder perBlock = new StringBuilder();
		for (int i = 0; i < cold.size(); i += ShapeOrientation.values().length) {
			List<Sample> block = cold.subList(i, Math.min(cold.size(), i + ShapeOrientation.values().length));
			long nanos = block.stream().mapToLong(Sample::nanos).sum();
			int blockBakes = block.stream().mapToInt(Sample::bakes).sum();
			long max = block.stream().mapToLong(Sample::nanos).max().orElse(0L);
			perBlock.append(String.format(Locale.ROOT, "%n  %-28s %5d matérialisations, %8.2f ms (%.3f ms chacune), pire orientation %6.2f ms",
				block.getFirst().block(), blockBakes, nanos / 1.0e6, blockBakes == 0 ? 0.0 : nanos / 1.0e6 / blockBakes, max / 1.0e6));
		}
		return String.format(Locale.ROOT, "[L2] coût à froid, fil de rendu : %d blocs × %d orientations, %d matérialisations en %.1f ms "
			+ "(%.3f ms chacune), échauffement hors mesure sur %s ; tout en cache ensuite : %.2f ms ; pire couple avec matérialisation %s %s "
			+ "%.2f ms (%d) ; maximum brut %s %s %.2f ms (%d matérialisations) ; premier couple %s %s %.2f ms (%d) ; pire couple avec "
			+ "matérialisation hors du premier bloc %s %s %.2f ms (%d)%s",
			blockCount, ShapeOrientation.values().length, bakes, coldNanos / 1.0e6, bakes == 0 ? 0.0 : coldNanos / 1.0e6 / bakes, warmup,
			warmNanos / 1.0e6, worst.block(), worst.orientation().getSerializedName(), worst.nanos() / 1.0e6, worst.bakes(), raw.block(),
			raw.orientation().getSerializedName(), raw.nanos() / 1.0e6, raw.bakes(), first.block(),
			first.orientation().getSerializedName(), first.nanos() / 1.0e6, first.bakes(), worstLater.block(),
			worstLater.orientation().getSerializedName(), worstLater.nanos() / 1.0e6, worstLater.bakes(), perBlock)
			+ (MultiCellPartGeometry.lazyBakesByThread().isEmpty() ? "" : " ; trace par fil " + threads());
	}

	private static String threads() {
		List<String> out = new ArrayList<>();
		MultiCellPartGeometry.lazyBakesByThread().forEach((thread, stats) -> out.add(String.format(Locale.ROOT, "%s %d (%.1f ms)", thread,
			stats[0], stats[1] / 1.0e6)));
		return out.toString();
	}
}
