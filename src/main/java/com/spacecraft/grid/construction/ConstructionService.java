package com.spacecraft.grid.construction;

import com.spacecraft.combat.BlastJobs;
import com.spacecraft.combat.CrashBlasts;
import com.spacecraft.combat.Shooter;
import com.spacecraft.content.blockentity.BulkDrops;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.core.definition.ConstructionDefinition;
import com.spacecraft.core.definition.ConstructionDefinitions;
import com.spacecraft.grid.GridContext;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipSettings;
import com.spacecraft.ship.interact.HeldContents;
import com.spacecraft.ship.limit.ShipLimits;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.RandomSource;
import net.minecraft.world.Container;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.SoundType;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.gameevent.GameEvent;
import org.jspecify.annotations.Nullable;

/**
 * Opérations de construction sur un bloc d'une grille (P4_DESIGN §2–§7), écrites une fois pour le monde et les vaisseaux
 * grâce au {@link GridContext} (règle R1) : pose d'un squelette, soudure, meulage, dégâts, retrait. Les transitions
 * viennent de {@link ConstructionRules} ; ici on lit et écrit l'état de bloc (palier) et l'entrée de construction, puis
 * on pousse le drapeau de fonctionnalité de la block entity.
 *
 * <p>Ordre des écritures (règle A2) : prélever puis écrire l'état (remboursement si la pose échoue) ; écrire l'état puis
 * donner (unités démontées, contenu de conteneur).
 *
 * <p>Blocs de plusieurs cases ({@link MultiCellBlock}, porte coulissante de 2 blocs) : toute opération qui vise une case
 * secondaire s'applique à la case principale, seule à porter une entrée ; le palier écrit sur la case principale est recopié sur
 * les cases secondaires, la pose écrit toutes les cases (toutes libres, sinon refus) et le retrait les efface toutes. Composants
 * et intégrité ne comptent donc qu'une fois. Une case orpheline d'un bloc à empreinte ({@link MultiCellBlock#orphanIsDebris},
 * MULTICELL_DESIGN, décision 3) est un <b>débris</b> : meulée, elle disparaît sans rien rendre ; touchée, elle est détruite sans
 * récupération ; la soudure n'y fait rien.
 */
public final class ConstructionService {
	private ConstructionService() {
	}

	/** État de construction complet du bloc de la grille, ou null s'il n'est pas constructible. */
	public static @Nullable ConstructionState read(GridContext context, BlockPos pos) {
		pos = MultiCellBlock.owner(context, pos);
		if (MultiCellBlock.isDebris(context, pos)) {
			return null;
		}
		BlockState state = context.getBlockState(pos);
		ConstructionDefinition def = ConstructionDefinitions.get(state);
		return def == null ? null : ConstructionAccess.read(def, state, context.constructionState(pos));
	}

	// --- Pose ------------------------------------------------------------------------------------

	/**
	 * @param missing premier composant manquant (squelette refusé), sinon null
	 * @param refused refus de la limite de vaisseaux et de bases (le bloc ferait une grille comptée de plus) ou de la taille
	 *                maximale d'un vaisseau (à bord), sinon null
	 */
	public record PlaceResult(boolean placed, @Nullable Item missing, @Nullable Component refused, boolean limited, boolean obstructed) {
		static final PlaceResult FAILED = new PlaceResult(false, null);

		public PlaceResult(boolean placed, @Nullable Item missing) {
			this(placed, missing, null, false, false);
		}

		/**
		 * Pose refusée par la limite de vaisseaux et de bases ({@code limited}) ou par la taille maximale d'un vaisseau : rien n'a été
		 * prélevé ni posé.
		 */
		public static PlaceResult refused(Component message, boolean limited) {
			return new PlaceResult(false, null, message, limited, false);
		}

		/** Pose refusée parce que le bloc entrerait dans le terrain ou dans un autre vaisseau : rien n'a été prélevé ni posé. */
		public static PlaceResult obstructed(Component message) {
			return new PlaceResult(false, null, message, false, true);
		}
	}

	/**
	 * Pose {@code state} (déjà orienté) en squelette : la première unité est prélevée dans {@code source} (sinon refus),
	 * puis le bloc est écrit ; si le monde le refuse, l'unité est rendue. En créatif (source infinie) le bloc est posé
	 * complet, rien n'est consommé. Les contrôles de place, de portée et de droits sont faits par l'appelant pour la case
	 * {@code pos} ; les cases secondaires d'un bloc de plusieurs cases ({@link MultiCellBlock}) sont vérifiées ici
	 * ({@link #secondariesFree}) avant tout prélèvement, puis écrites au même palier que la case principale. Dans le monde, un bloc
	 * qui commencerait une nouvelle base, ou ferait compter une base d'un seul bloc, pour un poseur à sa limite est refusé avant tout
	 * prélèvement ({@link ShipLimits#baseRefusal} : {@link PlaceResult#refused}) ; à bord, un bloc qui ferait grandir le vaisseau
	 * au-delà de {@link ShipSettings#MAX_BLOCKS} aussi ({@link #growthRefusal}), avec ou sans poseur, comme le deuxième bloc d'un
	 * vaisseau dont le propriétaire est à sa limite ({@link ShipLimits#growthRefusal}).
	 */
	public static PlaceResult placeFrame(GridContext context, BlockPos pos, BlockState state, ComponentSource source, @Nullable Player placer,
		ItemStack tool) {
		ConstructionDefinition def = ConstructionDefinitions.get(state);
		if (def == null || !secondariesFree(context, pos, state)) {
			return PlaceResult.FAILED;
		}
		boolean creative = source.infinite();
		BlockState placed = state.setValue(BuildStage.PROPERTY, creative ? BuildStage.COMPLETE : BuildStage.FRAME);
		ConstructionState frame = ConstructionRules.frame(def);
		if (!creative && ConstructionRules.isComplete(def, frame)) {
			placed = placed.setValue(BuildStage.PROPERTY, BuildStage.COMPLETE);
		}
		if (!context.isShip() && placer != null && context.level() instanceof ServerLevel serverLevel) {
			// Limite de vaisseaux et de bases : une nouvelle base séparée est refusée avant tout prélèvement.
			Component refusal = ShipLimits.baseRefusal(serverLevel, pos, placed, placer);
			if (refusal != null) {
				return PlaceResult.refused(refusal, true);
			}
		}
		if (context.isShip() && context.ship().orElse(null) instanceof ShipEntity ship) {
			// Taille maximale d'un vaisseau (ships.max_blocks) : refus avant tout prélèvement, avec ou sans poseur (soudeuse de vaisseau).
			// Puis la limite de vaisseaux et de bases : le deuxième bloc d'un vaisseau d'un seul bloc, qui ne comptait pas.
			Component refusal = growthRefusal(ship, pos, placed);
			if (refusal != null) {
				return PlaceResult.refused(refusal, false);
			}
			refusal = ShipLimits.growthRefusal(ship);
			if (refusal != null) {
				return PlaceResult.refused(refusal, true);
			}
		}
		Item first = def.unit(0);
		if (!source.tryTake(first)) {
			return new PlaceResult(false, first);
		}
		context.setBlockState(pos, placed, Block.UPDATE_ALL_IMMEDIATE);
		if (!context.getBlockState(pos).is(placed.getBlock()) || !placeSecondaries(context, pos, placed)) {
			// Pose refusée par le monde : l'unité est rendue (jamais perdue ni dupliquée).
			if (!creative) {
				source.reserve(first);
				source.commit();
			}
			return PlaceResult.FAILED;
		}
		context.setConstructionState(pos, BuildStage.isComplete(placed) ? null : frame);
		pushFunctional(context, pos);
		if (!context.isShip() && placer != null) {
			placed.getBlock().setPlacedBy(context.level(), pos, placed, placer, tool);
			context.level().gameEvent(GameEvent.BLOCK_PLACE, pos, GameEvent.Context.of(placer, placed));
		}
		SoundType sound = placed.getSoundType();
		context.playSound(pos, sound.getPlaceSound(), (sound.getVolume() + 1.0F) / 2.0F, sound.getPitch() * 0.8F);
		return new PlaceResult(true, null);
	}

	/**
	 * Refus de la pose de {@code placed} en {@code pos} (case principale) à bord de {@code ship} si elle le ferait grandir au-delà de
	 * {@link ShipSettings#MAX_BLOCKS} ({@link ShipSettings#growthRefusal}), sinon null. Compte les cases encore vides, case principale
	 * et cases secondaires ({@link MultiCellBlock}) : remplacer une case occupée ne fait pas grandir le vaisseau. Souder un squelette,
	 * basculer un état, meuler ou scinder ne passent pas par ici : jamais refusés.
	 */
	public static @Nullable Component growthRefusal(ShipEntity ship, BlockPos pos, BlockState placed) {
		int added = ship.getBlockState(pos).isAir() ? 1 : 0;
		for (MultiCellBlock.Cell cell : MultiCellBlock.secondaries(placed, pos)) {
			if (ship.getBlockState(cell.pos()).isAir()) {
				added++;
			}
		}
		return ShipSettings.growthRefusal(ship.getStorage().builtCount(), added);
	}

	/**
	 * Les cases secondaires du bloc {@code state} posé en {@code pos} ({@link MultiCellBlock}) sont-elles libres : remplaçables
	 * (air à bord), sans entité qui gêne ({@link GridContext#isObstructed}) et, dans le monde, dans la hauteur de construction et
	 * la bordure ? Vrai pour un bloc d'une case. La case {@code pos} elle-même est vérifiée par l'appelant.
	 */
	public static boolean secondariesFree(GridContext context, BlockPos pos, BlockState state) {
		for (MultiCellBlock.Cell cell : MultiCellBlock.secondaries(state, pos)) {
			BlockPos at = cell.pos();
			if (!context.isShip() && (context.level().isOutsideBuildHeight(at) || !context.level().getWorldBorder().isWithinBounds(at))) {
				return false;
			}
			if (!context.getBlockState(at).canBeReplaced()
				|| context.isObstructed(at, cell.state().getCollisionShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO))) {
				return false;
			}
		}
		return true;
	}

	/**
	 * Écrit les cases secondaires d'une case principale tout juste posée, au palier de celle-ci ; si l'une est refusée, tout ce
	 * qui vient d'être écrit est effacé (case principale comprise) et la méthode renvoie faux.
	 */
	private static boolean placeSecondaries(GridContext context, BlockPos pos, BlockState placed) {
		List<MultiCellBlock.Cell> cells = MultiCellBlock.secondaries(placed, pos);
		for (int i = 0; i < cells.size(); i++) {
			MultiCellBlock.Cell cell = cells.get(i);
			BlockState secondary = cell.state().setValue(BuildStage.PROPERTY, BuildStage.of(placed));
			context.setBlockState(cell.pos(), secondary, Block.UPDATE_ALL_IMMEDIATE);
			if (!context.getBlockState(cell.pos()).is(placed.getBlock())) {
				for (int j = 0; j < i; j++) {
					context.setBlockState(cells.get(j).pos(), Blocks.AIR.defaultBlockState(), Block.UPDATE_ALL);
				}
				context.setBlockState(pos, Blocks.AIR.defaultBlockState(), Block.UPDATE_ALL);
				context.setConstructionState(pos, null);
				return false;
			}
		}
		return true;
	}

	// --- Soudure et meulage ------------------------------------------------------------------------

	/** Soude {@code amount} points sur le bloc ; null s'il n'est pas constructible. */
	public static ConstructionRules.@Nullable WeldResult weld(GridContext context, BlockPos pos, ComponentSource source, float amount) {
		pos = MultiCellBlock.owner(context, pos);
		if (MultiCellBlock.isDebris(context, pos)) {
			// Débris d'un bloc à empreinte (case orpheline) : la soudure n'y fait rien.
			return null;
		}
		BlockState state = context.getBlockState(pos);
		ConstructionDefinition def = ConstructionDefinitions.get(state);
		if (def == null) {
			return null;
		}
		if (BuildStage.isComplete(state)) {
			return new ConstructionRules.WeldResult(ConstructionRules.full(def), ConstructionRules.WeldOutcome.COMPLETE, null, 0);
		}
		ConstructionState current = ConstructionAccess.read(def, state, context.constructionState(pos));
		ConstructionRules.WeldResult result = ConstructionRules.weld(def, current, amount, source);
		write(context, pos, state, def, result.state(), BuildStage.of(state) == BuildStage.DAMAGED);
		return result;
	}

	/**
	 * Meule {@code amount} points ; les unités démontées vont dans {@code source} après l'écriture de l'état. La dernière
	 * unité démontée retire le bloc ({@link #remove}, contenu d'un conteneur compris, donné à {@code receiver} ou lâché au
	 * bloc). Null si le bloc n'est pas constructible.
	 */
	public static ConstructionRules.@Nullable GrindResult grind(GridContext context, BlockPos pos, ComponentSource source, float amount,
		@Nullable Player receiver) {
		return grind(context, pos, source, amount, ItemSink.dropOrGive(context, pos, receiver));
	}

	/**
	 * Comme {@link #grind(GridContext, BlockPos, ComponentSource, float, Player)}, le contenu d'un conteneur retiré allant au
	 * collecteur {@code contents} (réseau de convoyeurs d'une meuleuse de vaisseau, P9 lot 3) ; ce qu'il refuse est lâché au
	 * bloc. Responsable d'une explosion de réacteur : le propriétaire de sa grille.
	 */
	public static ConstructionRules.@Nullable GrindResult grind(GridContext context, BlockPos pos, ComponentSource source, float amount,
		ItemSink contents) {
		return grind(context, pos, source, amount, contents, null);
	}

	/**
	 * Comme {@link #grind(GridContext, BlockPos, ComponentSource, float, ItemSink)}, avec le responsable d'une explosion
	 * ({@code responsible} ; null : le propriétaire de la grille du bloc). Démonter un réacteur allumé chargé d'uranium le fait
	 * exploser (docs/REACTOR_EXPLOSION_DESIGN.md §E, D1) : armé juste avant son retrait, uranium consommé (rien n'est rendu ni lâché),
	 * explosion en fin de tick ({@link BlastJobs}), vaisseau porteur abîmé (armes coupées, pas celui d'un joueur que le responsable doit
	 * épargner : {@code BlastJobs#spared}). Jamais en créatif ({@code source.infinite()},
	 * commande {@code grind} comprise), ni pour un réservoir d'hydrogène ou un lance-missiles (D4).
	 */
	public static ConstructionRules.@Nullable GrindResult grind(GridContext context, BlockPos pos, ComponentSource source, float amount,
		ItemSink contents, @Nullable Shooter responsible) {
		pos = MultiCellBlock.owner(context, pos);
		BlockState state = context.getBlockState(pos);
		ConstructionDefinition def = ConstructionDefinitions.get(state);
		if (def == null) {
			return null;
		}
		if (MultiCellBlock.isDebris(context, pos)) {
			// Débris : retiré d'un coup, sans rien rendre (les composants du bloc ne sont rendus que par sa case principale).
			removeDebris(context, pos);
			return new ConstructionRules.GrindResult(null, ConstructionRules.GrindOutcome.REMOVED, List.of());
		}
		ConstructionState current = ConstructionAccess.read(def, state, context.constructionState(pos));
		ConstructionRules.GrindResult result = ConstructionRules.grind(def, current, amount, source);
		if (result.outcome() == ConstructionRules.GrindOutcome.REMOVED) {
			Supplier<BlastJobs.Chain> chain = null;
			CrashBlasts.Blast blast = null;
			if (!source.infinite() && context.level() instanceof ServerLevel level) {
				ShipEntity carrier = context.ship().orElse(null) instanceof ShipEntity ship ? ship : null;
				chain = BlastJobs.lazyChain(level, () -> responsible != null ? responsible : Shooter.natural(level), carrier);
				blast = CrashBlasts.prepareBreaking(context, pos, chain, true);
			}
			remove(context, pos, contents);
			if (blast != null) {
				chain.get().push(blast);
			}
		} else if (result.state() != null && !result.state().equals(current)) {
			write(context, pos, state, def, result.state(), BuildStage.of(state) == BuildStage.DAMAGED);
		}
		source.commit();
		return result;
	}

	/**
	 * Retire un bloc démonté : contenu d'un conteneur versé à {@code receiver} (au sol au bloc s'il est plein, ou sans
	 * joueur), puis bloc remplacé par de l'air (les effets de retrait trouvent un conteneur vide), puis entrée effacée.
	 */
	public static void remove(GridContext context, BlockPos pos, @Nullable Player receiver) {
		remove(context, pos, ItemSink.dropOrGive(context, pos, receiver));
	}

	/**
	 * Retire un bloc démonté, le contenu d'un conteneur allant au collecteur {@code sink} (P9, lot 3 : réseau de convoyeurs
	 * d'une meuleuse de vaisseau) ; ce qu'il refuse est lâché au bloc (sans joueur). Même ordre que la version à joueur
	 * (règle A2) : contenu retiré, bloc remplacé par de l'air, entrée effacée, cases secondaires retirées, puis contenu donné.
	 */
	public static void remove(GridContext context, BlockPos pos, ItemSink sink) {
		pos = MultiCellBlock.owner(context, pos);
		List<BlockPos> secondaries = MultiCellBlock.linkedSecondaries(pos, context.getBlockState(pos), context::getBlockState);
		boolean whole = isBulk(context, pos);
		List<ItemStack> contents = takeContents(context, pos);
		context.setBlockState(pos, Blocks.AIR.defaultBlockState(), Block.UPDATE_ALL);
		context.setConstructionState(pos, null);
		removeSecondaries(context, secondaries);
		for (ItemStack rest : sink.acceptAll(contents, whole)) {
			drop(context, pos, rest.copy(), whole);
		}
	}

	/**
	 * Copie du contenu du conteneur du bloc, ou de celui qu'il garde sans être un conteneur ({@link HeldContents}), rien n'est retiré ;
	 * vide s'il n'en a pas : place à prévoir avant un retrait. Mêmes piles que celles que rendra le retrait ({@link BulkDrops}).
	 */
	public static List<ItemStack> peekContents(GridContext context, BlockPos pos) {
		List<ItemStack> contents = new ArrayList<>();
		BlockEntity blockEntity = context.getBlockEntity(pos);
		if (blockEntity instanceof Container container) {
			for (int slot = 0; slot < container.getContainerSize(); slot++) {
				ItemStack stack = container.getItem(slot);
				if (!stack.isEmpty()) {
					contents.add(stack.copy());
				}
			}
			return BulkDrops.of(container, contents);
		} else if (blockEntity != null) {
			contents.addAll(HeldContents.peek(blockEntity));
		}
		return contents;
	}

	// --- Dégâts --------------------------------------------------------------------------------------

	/**
	 * Retire {@code points} d'intégrité (chocs, P4_DESIGN §7). Bloc non détruit : palier {@code damaged} (ou squelette sous
	 * le tiers). Détruit : contenu des conteneurs et récupération ({@link ConstructionSettings#destroySalvageRatio}) lâchés
	 * au bloc, après son retrait. Null si le bloc n'est pas constructible.
	 */
	public static ConstructionRules.@Nullable DamageResult damage(GridContext context, BlockPos pos, float points, RandomSource random) {
		return damage(context, pos, points, random, ConstructionSettings.destroySalvageRatio);
	}

	/**
	 * Comme {@link #damage(GridContext, BlockPos, float, RandomSource)}, avec la fraction récupérée à la destruction
	 * ({@code salvageRatio} : {@link ConstructionSettings#explosionSalvageRatio} pour une explosion vanilla, P9 lot 4).
	 */
	public static ConstructionRules.@Nullable DamageResult damage(GridContext context, BlockPos pos, float points, RandomSource random,
		double salvageRatio) {
		pos = MultiCellBlock.owner(context, pos);
		BlockState state = context.getBlockState(pos);
		ConstructionDefinition def = ConstructionDefinitions.get(state);
		if (def == null || !(points > 0.0F)) {
			return null;
		}
		if (MultiCellBlock.isDebris(context, pos)) {
			// Débris : détruit au premier coup, sans récupération.
			removeDebris(context, pos);
			return new ConstructionRules.DamageResult(null, 0, List.of());
		}
		ConstructionState current = ConstructionAccess.read(def, state, context.constructionState(pos));
		ConstructionRules.DamageResult result = ConstructionRules.damage(def, current, points, salvageRatio, random);
		if (!result.destroyed()) {
			write(context, pos, state, def, result.state(), true);
			return result;
		}
		List<BlockPos> secondaries = MultiCellBlock.linkedSecondaries(pos, state, context::getBlockState);
		boolean whole = isBulk(context, pos);
		List<ItemStack> contents = takeContents(context, pos);
		context.setBlockState(pos, Blocks.AIR.defaultBlockState(), Block.UPDATE_ALL);
		context.setConstructionState(pos, null);
		removeSecondaries(context, secondaries);
		for (ItemStack stack : contents) {
			drop(context, pos, stack, whole);
		}
		if (context.getBlockState(pos).isAir()) {
			for (ItemStack stack : stacks(result.salvage())) {
				context.dropOrGive(pos, stack, null);
			}
		}
		return result;
	}

	// --- Écriture ----------------------------------------------------------------------------------

	/**
	 * Impose un état de construction (commandes d'opérateur) : borné à la liste, palier recalculé ({@code damaged} gardé
	 * si le bloc l'était). Faux si le bloc n'est pas constructible.
	 */
	public static boolean set(GridContext context, BlockPos pos, ConstructionState wanted) {
		pos = MultiCellBlock.owner(context, pos);
		BlockState state = context.getBlockState(pos);
		ConstructionDefinition def = ConstructionDefinitions.get(state);
		if (def == null) {
			return false;
		}
		write(context, pos, state, def, ConstructionRules.sanitize(def, wanted), BuildStage.of(state) == BuildStage.DAMAGED);
		return true;
	}

	/**
	 * Palier écrit seulement s'il change, puis recopié sur les cases secondaires rattachées ; entrée écrite (effacée quand le
	 * bloc est complet) ; drapeau de la BE poussé.
	 */
	private static void write(GridContext context, BlockPos pos, BlockState state, ConstructionDefinition def, ConstructionState next, boolean damaged) {
		BuildStage stage = ConstructionRules.stage(def, next, damaged);
		BlockState staged = state.setValue(BuildStage.PROPERTY, stage);
		if (staged != state) {
			context.setBlockState(pos, staged, Block.UPDATE_ALL);
		}
		for (BlockPos secondary : MultiCellBlock.linkedSecondaries(pos, staged, context::getBlockState)) {
			BlockState current = context.getBlockState(secondary);
			if (BuildStage.of(current) != stage) {
				context.setBlockState(secondary, current.setValue(BuildStage.PROPERTY, stage), Block.UPDATE_ALL);
			}
		}
		context.setConstructionState(pos, stage == BuildStage.COMPLETE ? null : next);
		pushFunctional(context, pos);
	}

	/**
	 * Retire les cases secondaires d'un bloc dont la case principale vient d'être retirée (dans le monde, elles ont pu déjà
	 * disparaître par leurs mises à jour de voisinage) : air, et aucune entrée ne reste.
	 */
	private static void removeSecondaries(GridContext context, List<BlockPos> secondaries) {
		for (BlockPos secondary : secondaries) {
			if (context.getBlockState(secondary).getBlock() instanceof MultiCellBlock) {
				context.setBlockState(secondary, Blocks.AIR.defaultBlockState(), Block.UPDATE_ALL);
			}
			context.setConstructionState(secondary, null);
		}
	}

	/** Retire une case orpheline d'un bloc à empreinte (débris) : air, aucune entrée, rien de rendu. */
	private static void removeDebris(GridContext context, BlockPos pos) {
		context.setBlockState(pos, Blocks.AIR.defaultBlockState(), Block.UPDATE_ALL);
		context.setConstructionState(pos, null);
	}

	private static void pushFunctional(GridContext context, BlockPos pos) {
		if (context.getBlockEntity(pos) instanceof SEBlockEntity blockEntity) {
			blockEntity.updateFunctional(context);
		}
	}

	/**
	 * Vide le conteneur du bloc (s'il en a un) emplacement par emplacement, avant son retrait (règle A8), ou le contenu qu'il garde sans
	 * être un conteneur ({@link HeldContents} : livre, aliments… ; audit de sécurité du 2026-12-05, 3.B1).
	 */
	private static List<ItemStack> takeContents(GridContext context, BlockPos pos) {
		List<ItemStack> contents = new ArrayList<>();
		BlockEntity blockEntity = context.getBlockEntity(pos);
		if (blockEntity instanceof Container container) {
			for (int slot = 0; slot < container.getContainerSize(); slot++) {
				ItemStack stack = container.removeItemNoUpdate(slot);
				if (!stack.isEmpty()) {
					contents.add(stack);
				}
			}
			container.setChanged();
			return BulkDrops.of(container, contents);
		} else if (blockEntity != null) {
			contents.addAll(HeldContents.take(blockEntity));
		}
		return contents;
	}

	/** Le bloc est-il un très grand conteneur, dont le contenu tombe par piles entières ({@link BulkDrops}) ? */
	private static boolean isBulk(GridContext context, BlockPos pos) {
		return context.getBlockEntity(pos) instanceof Container container && BulkDrops.applies(container);
	}

	private static void drop(GridContext context, BlockPos pos, ItemStack stack, boolean whole) {
		if (whole) {
			context.dropWholeOrGive(pos, stack, null);
		} else {
			context.dropOrGive(pos, stack, null);
		}
	}

	/** Regroupe des unités en piles. */
	public static List<ItemStack> stacks(List<Item> units) {
		List<ItemStack> stacks = new ArrayList<>();
		for (Item unit : units) {
			ItemStack last = stacks.isEmpty() ? ItemStack.EMPTY : stacks.getLast();
			if (!last.isEmpty() && last.is(unit) && last.getCount() < last.getMaxStackSize()) {
				last.grow(1);
			} else {
				stacks.add(new ItemStack(unit));
			}
		}
		return stacks;
	}
}
