package com.spacecraft.content.block;

import com.spacecraft.combat.BlastJobs;
import com.spacecraft.combat.CrashBlasts;
import com.spacecraft.content.item.ConstructionToolItem;
import com.spacecraft.content.item.GridConverterItem;
import com.spacecraft.content.item.HandToolItem;
import com.spacecraft.core.PowerFormat;
import com.spacecraft.core.definition.ConstructionDefinition;
import com.spacecraft.core.definition.ConstructionDefinitions;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.grid.construction.ConstructionAccess;
import com.spacecraft.grid.construction.ConstructionRules;
import com.spacecraft.grid.construction.ConstructionService;
import com.spacecraft.grid.construction.ConstructionSettings;
import com.spacecraft.grid.construction.ConstructionState;
import com.spacecraft.grid.construction.ExplosionDamage;
import com.spacecraft.grid.construction.MultiCellBlock;
import com.spacecraft.grid.staticgrid.StaticGridManager;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.function.BiConsumer;
import java.util.function.IntSupplier;
import java.util.function.Supplier;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.Explosion;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

/**
 * Comportements communs des blocs {@link Constructible} (P4_DESIGN §4), appelés par {@link SEBlock}, la pente et la
 * fenêtre (qui héritent de classes vanilla). Aucun mixin : tout passe par des redéfinitions de méthodes de bloc.
 */
public final class ConstructibleBehaviour {
	/**
	 * Blocs de plusieurs cases déjà touchés par chaque explosion vanilla (cases principales) : une porte de 2 blocs n'en reçoit
	 * les dégâts qu'une fois. Clés faibles : l'explosion n'existe que le temps de {@code explode} ; fil du serveur seulement.
	 */
	private static final Map<Explosion, LongOpenHashSet> MULTI_CELL_HIT = new WeakHashMap<>();

	private ConstructibleBehaviour() {
	}

	/**
	 * Forme d'occlusion par palier : vide pour un squelette ou un bloc partiel (textures ajourées : on voit au travers, la
	 * lumière passe), normale sinon. La collision, elle, ne change pas avec le palier.
	 */
	public static VoxelShape occlusionShape(BlockState state, Supplier<VoxelShape> normal) {
		BuildStage stage = BuildStage.of(state);
		return stage == BuildStage.FRAME || stage == BuildStage.PARTIAL ? Shapes.empty() : normal.get();
	}

	/**
	 * Cube en relief : modèle sans occlusion ({@code noOcclusion} : les faces des voisins restent dessinées), mais collision en cube
	 * plein. La caméra le traite comme le cube plein qu'il était ; la lumière y entre ({@link #lightDampening}).
	 */
	public static boolean isReliefCube(BlockState state) {
		return !state.canOcclude() && Block.isShapeFullBlock(state.getCollisionShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO));
	}

	/**
	 * Atténuation de la lumière : 1 pour tout cube en relief ({@link #isReliefCube}), à tous les paliers, comme une case
	 * {@code lightPassing} d'un bloc à empreinte ; règle vanilla ({@code normal}) sinon. Éclairage lissé coupé, vanilla et Sodium éclairent
	 * une face en retrait ou inclinée par la lumière de la case du bloc lui-même : fermée à la lumière, cette case les rendrait noires en
	 * plein jour, comme le dessus du bloc voisin que l'on voit sous le relief. Sans effet sur la collision, l'étanchéité, l'étouffement
	 * ni les faces porteuses.
	 */
	public static int lightDampening(BlockState state, IntSupplier normal) {
		return isReliefCube(state) ? 1 : normal.getAsInt();
	}

	/**
	 * Progression de casse à la main : nulle. Vanilla n'accepte une fin de casse qu'à 70 %, donc rien ne se casse en
	 * survie ; le créatif casse sans consulter la progression. Seule la meuleuse démonte ces blocs.
	 */
	public static float destroyProgress() {
		return 0.0F;
	}

	/** Les outils de construction n'ouvrent jamais le menu du bloc visé : la main passe à l'objet ({@code useOn}). */
	public static InteractionResult useItemOn(ItemStack stack) {
		// Outils et convertisseur de grille : l'objet garde le clic (sinon un poste ou une machine, interactifs à main
		// vide, l'intercepteraient et le convertisseur ne pourrait pas assembler en visant le poste de pilotage).
		return isConstructionTool(stack) || stack.getItem() instanceof GridConverterItem
			? InteractionResult.PASS : InteractionResult.TRY_WITH_EMPTY_HAND;
	}

	public static boolean isConstructionTool(ItemStack stack) {
		return stack.getItem() instanceof HandToolItem || stack.getItem() instanceof ConstructionToolItem;
	}

	/**
	 * Explosion vanilla (P9, lot 4, étape W7 ; P4_DESIGN §4.5) : le bloc touché perd des points d'intégrité selon sa distance
	 * au centre ({@link ExplosionDamage}) au lieu d'être retiré d'office. Il garde son palier « endommagé » s'il survit ;
	 * détruit, il est retiré par le service de construction, qui répand le contenu des conteneurs et une récupération de
	 * {@link ConstructionSettings#explosionSalvageRatio} des unités montées (anti-duplication, règle A5 : jamais l'objet de
	 * bloc). Un réacteur armé qui cède explose à son tour (docs/REACTOR_EXPLOSION_DESIGN.md §E ; une chaîne par explosion,
	 * {@link BlastJobs#explosionChain} ; responsable : le joueur de l'explosion, sinon le responsable naturel). Renvoie faux pour
	 * une explosion qui ne fait que déclencher les blocs (l'appelant garde alors le comportement vanilla).
	 */
	public static boolean onExplosionHit(BlockState state, ServerLevel level, BlockPos pos, Explosion explosion, BiConsumer<ItemStack, BlockPos> onHit) {
		ConstructionDefinition def = ConstructionDefinitions.get(state);
		if (state.isAir() || def == null || explosion.getBlockInteraction() == Explosion.BlockInteraction.TRIGGER_BLOCK) {
			return false;
		}
		float points = ExplosionDamage.points(Vec3.atCenterOf(pos).distanceTo(explosion.center()), explosion.radius());
		if (state.getBlock() instanceof MultiCellBlock) {
			// Bloc de plusieurs cases : touché une fois par cette explosion, par sa case la plus proche (comme un bloc d'une case de
			// même intégrité) ; une autre de ses cases atteinte ensuite ne compte plus. Case propriétaire d'abord (O(1)) : les autres
			// cases ne sont parcourues qu'au premier impact.
			BlockPos owner = MultiCellBlock.owner(pos, state, level::getBlockState);
			LongOpenHashSet hit = MULTI_CELL_HIT.computeIfAbsent(explosion, key -> new LongOpenHashSet());
			if (hit.contains(owner.asLong())) {
				return true;
			}
			List<BlockPos> others = MultiCellBlock.otherCells(pos, state, level::getBlockState);
			if (!others.isEmpty()) {
				hit.add(owner.asLong());
				for (BlockPos other : others) {
					points = Math.max(points, ExplosionDamage.points(Vec3.atCenterOf(other).distanceTo(explosion.center()), explosion.radius()));
				}
			}
		}
		if (points > 0.0F) {
			GridContext context = StaticGridManager.get(level).contextAt(pos);
			Supplier<BlastJobs.Chain> chain = BlastJobs.explosionChain(level, explosion);
			CrashBlasts.Blast blast = CrashBlasts.prepare(context, pos, points, chain, true);
			ConstructionRules.DamageResult result = ConstructionService.damage(context, pos, points, level.getRandom(),
				ConstructionSettings.explosionSalvageRatio);
			if (blast != null && result != null && result.destroyed()) {
				chain.get().push(blast);
			}
			if (level.getBlockState(pos).isAir()) {
				state.getBlock().wasExploded(level, pos, explosion);
			}
		}
		return true;
	}

	/** Message « non fonctionnel (intégrité X %, seuil Y %) » au joueur qui tente d'utiliser le bloc. */
	public static void notFunctionalMessage(GridContext context, BlockState state, BlockPos gridPos, Player player) {
		ConstructionDefinition def = ConstructionDefinitions.get(state);
		if (def == null) {
			return;
		}
		ConstructionState current = ConstructionAccess.read(def, state, context.constructionState(gridPos));
		player.sendOverlayMessage(Component.translatable("message.spacecraft.construction.not_functional",
			PowerFormat.percent(current.integrity() / def.maxIntegrity()), PowerFormat.percent(def.criticalIntegrity() / def.maxIntegrity())));
	}
}
