package com.spacecraft.test.client;

import com.mojang.math.OctahedralGroup;
import com.mojang.math.Quadrant;
import com.spacecraft.SpaceCraft;
import com.spacecraft.client.render.multicell.MultiCellPartGeometry;
import com.spacecraft.client.render.multicell.MultiCellPartModel;
import com.spacecraft.content.block.multicell.FootprintBlock;
import com.spacecraft.test.mixin.SimpleCachedUnbakedRootAccessor;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.model.loading.v1.ModelLoadingPlugin;
import net.fabricmc.fabric.api.client.model.loading.v1.ModelModifier;
import net.minecraft.client.renderer.block.dispatch.BlockModelRotation;
import net.minecraft.client.renderer.block.dispatch.BlockStateModel;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import net.minecraft.client.renderer.block.dispatch.ModelState;
import net.minecraft.client.renderer.block.dispatch.SingleVariant;
import net.minecraft.client.renderer.block.dispatch.Variant;
import net.minecraft.client.resources.model.SimpleModelWrapper;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.Direction;
import net.minecraft.resources.Identifier;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.state.BlockState;
import org.jspecify.annotations.Nullable;

/**
 * Référence vanilla du test d'équivalence du levier L2 (docs/MULTICELL_L2_DESIGN.md §7) : un {@code ModelLoadingPlugin} de test,
 * enregistré une fois sur le fil de rendu, relève pendant un rechargement ({@link #active}) et pour chaque état des blocs à empreinte
 * et chaque état L2 des autres blocs (blocs d'une case en relief)
 * le couple (modèle, groupe), le candidat L2 et la cuisson vanilla du couple ({@code SimpleModelWrapper#bake}, exactement
 * {@code Variant#bake} : {@code asModelState()} vaut la rotation du groupe sans uvlock). L'appel {@code AfterBakeBlock} a lieu hors
 * de tout {@code compute} du baker ; le modèle est toujours rendu inchangé.
 * <ul>
 *   <li>Mode « après » (état cuit en {@link MultiCellPartModel}) : le couple est relu dans la variante source, décodée du JSON
 *       ({@link MultiCellPartModel.Root#variant}), le groupe recalculé comme vanilla ({@code SimpleModelState#asModelState}) ; le modèle
 *       et le groupe de l'état L2 doivent lui être égaux (maillon variante → couple, sinon une erreur de la racine passerait avec
 *       0 écart) ; candidat = sa géométrie (la même instance pour tous les états du modèle, vérifié).</li>
 *   <li>Mode « avant » (bascule à {@code false} : racine vanilla ; en mode « après », les états restés vanilla : cases intérieures,
 *       cages, cube de treillis) : variante {@code spacecraft} sans uvlock lue dans la racine ;
 *       candidat = {@code MultiCellPartGeometry#bake} du modèle, mémorisé par modèle ; les quads de la référence doivent être les
 *       instances mêmes de la part cuite de l'état.</li>
 * </ul>
 */
final class L2Reference {
	/** Couple de cuisson vanilla : modèle et rotation. */
	record Couple(Identifier model, OctahedralGroup group) {
	}

	/** Relevé actif (pendant le seul rechargement du test). */
	static volatile boolean active;
	static final Map<Couple, BlockStateModelPart> references = new ConcurrentHashMap<>();
	static final Map<Couple, MultiCellPartGeometry> candidates = new ConcurrentHashMap<>();
	static final Map<BlockState, Couple> states = new ConcurrentHashMap<>();
	/** États cuits en {@link MultiCellPartModel} (chemin « après ») ; les autres états relevés sont restés vanilla. */
	static final Set<BlockState> lazyStates = ConcurrentHashMap.newKeySet();
	/** Géométrie par modèle (mode « après » : partage vérifié ; mode « avant » : mémoire des candidats). */
	private static final Map<Identifier, MultiCellPartGeometry> geometries = new ConcurrentHashMap<>();
	/** Écarts relevés pendant la cuisson (fils de travail), lus par le test. */
	static final List<String> errors = Collections.synchronizedList(new ArrayList<>());
	private static boolean installed;

	private L2Reference() {
	}

	/** Enregistre le plugin de test (une fois par lancement, sur le fil de rendu). */
	static void install(ClientGameTestContext context) {
		context.runOnClient(minecraft -> {
			if (!installed) {
				ModelLoadingPlugin.register(plugin -> plugin.modifyBlockModelAfterBake().register(L2Reference::afterBake));
				installed = true;
			}
		});
	}

	/** Vide les tables (fin du test : les suivants du même lancement n'en héritent pas). */
	static void clear() {
		active = false;
		references.clear();
		candidates.clear();
		states.clear();
		lazyStates.clear();
		geometries.clear();
		errors.clear();
	}

	private static BlockStateModel afterBake(BlockStateModel model, ModelModifier.AfterBakeBlock.Context context) {
		if (!active || !(model instanceof MultiCellPartModel) && !(context.state().getBlock() instanceof FootprintBlock)) {
			return model;
		}
		try {
			if (model instanceof MultiCellPartModel lazy) {
				after(lazy, context);
			} else {
				before(model, context);
			}
		} catch (RuntimeException e) {
			errors.add(context.state() + " : " + e);
			SpaceCraft.LOGGER.error("[L2] référence de {}", context.state(), e);
		}
		return model;
	}

	private static void after(MultiCellPartModel model, ModelModifier.AfterBakeBlock.Context context) {
		MultiCellPartGeometry geometry = model.geometry();
		Couple couple = sourceCouple(context);
		if (couple == null) {
			return;
		}
		if (!couple.model().equals(geometry.model()) || couple.group() != model.group()) {
			errors.add(context.state() + " : variante source " + couple.model() + " / " + couple.group().getSerializedName() + ", état L2 "
				+ geometry.model() + " / " + model.group().getSerializedName());
			return;
		}
		MultiCellPartGeometry shared = geometries.putIfAbsent(geometry.model(), geometry);
		if (shared != null && shared != geometry) {
			errors.add(context.state() + " : géométrie de " + geometry.model() + " non partagée (deux instances dans le même rechargement)");
		}
		candidates.putIfAbsent(couple, geometry);
		reference(couple, context);
		states.put(context.state(), couple);
		lazyStates.add(context.state());
	}

	/**
	 * Couple de la variante source d'un état L2, lu sans passer par le modèle cuit : identifiant de la variante décodée, groupe de la
	 * {@code BlockModelRotation} que vanilla en tire ({@code asModelState()}, instance unique par groupe). Null après une erreur relevée.
	 */
	private static @Nullable Couple sourceCouple(ModelModifier.AfterBakeBlock.Context context) {
		if (!(context.sourceModel() instanceof MultiCellPartModel.Root root)) {
			errors.add(context.state() + " : racine " + context.sourceModel().getClass().getName() + " pour un état L2 (Root attendue)");
			return null;
		}
		Variant variant = root.variant();
		ModelState vanilla = variant.modelState().asModelState();
		for (OctahedralGroup group : OctahedralGroup.values()) {
			if (BlockModelRotation.get(group) == vanilla) {
				return new Couple(variant.modelLocation(), group);
			}
		}
		errors.add(context.state() + " : variante source " + variant + " sans BlockModelRotation (uvlock ?)");
		return null;
	}

	private static void before(BlockStateModel model, ModelModifier.AfterBakeBlock.Context context) {
		if (!(context.sourceModel() instanceof SimpleCachedUnbakedRootAccessor root)
			|| !(root.spacecrafttest$contents() instanceof SingleVariant.Unbaked single)) {
			return;
		}
		Variant variant = single.variant();
		if (!SpaceCraft.MOD_ID.equals(variant.modelLocation().getNamespace()) || variant.modelState().uvLock()) {
			return;
		}
		Variant.SimpleModelState state = variant.modelState();
		Couple couple = new Couple(variant.modelLocation(), Quadrant.fromXYZAngles(state.x(), state.y(), state.z()));
		MultiCellPartGeometry geometry = geometries.computeIfAbsent(couple.model(), id -> MultiCellPartGeometry.bake(context.baker(), id));
		if (!geometry.lazy()) {
			return;
		}
		candidates.putIfAbsent(couple, geometry);
		BlockStateModelPart reference = reference(couple, context);
		// La référence est bien la cuisson vanilla de l'état : mêmes instances de quads que sa part (cache de ModelWrapper).
		List<BlockStateModelPart> parts = new ArrayList<>();
		model.collectParts(RandomSource.create(42L), parts);
		if (parts.size() != 1) {
			errors.add(context.state() + " : " + parts.size() + " parts cuites (une attendue)");
		} else {
			sameInstances(context.state(), reference, parts.getFirst());
		}
		states.put(context.state(), couple);
	}

	private static BlockStateModelPart reference(Couple couple, ModelModifier.AfterBakeBlock.Context context) {
		BlockStateModelPart known = references.get(couple);
		if (known != null) {
			return known;
		}
		BlockStateModelPart baked = SimpleModelWrapper.bake(context.baker(), couple.model(), BlockModelRotation.get(couple.group()));
		BlockStateModelPart witness = references.putIfAbsent(couple, baked);
		return witness != null ? witness : baked;
	}

	private static void sameInstances(BlockState state, BlockStateModelPart reference, BlockStateModelPart part) {
		for (Direction side : new Direction[] {null, Direction.DOWN, Direction.UP, Direction.NORTH, Direction.SOUTH, Direction.WEST, Direction.EAST}) {
			List<BakedQuad> wanted = reference.getQuads(side);
			List<BakedQuad> got = part.getQuads(side);
			boolean same = wanted.size() == got.size();
			for (int i = 0; same && i < wanted.size(); i++) {
				same = wanted.get(i) == got.get(i);
			}
			if (!same) {
				errors.add(state + " : la référence n'a pas les quads de la part cuite de l'état (seau " + side + ")");
				return;
			}
		}
	}
}
