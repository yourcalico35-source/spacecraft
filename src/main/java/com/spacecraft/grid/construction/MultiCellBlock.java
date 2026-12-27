package com.spacecraft.grid.construction;

import com.spacecraft.forcefield.ForceFieldBlock;
import com.spacecraft.grid.GridContext;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import org.jspecify.annotations.Nullable;

/**
 * Bloc constructible qui occupe plusieurs cases (P7_DESIGN §9.6 : porte coulissante de 2 blocs). Une seule <b>case
 * principale</b> porte l'entrée de construction et la block entity ; les <b>cases secondaires</b> n'en ont pas, suivent le
 * palier de la case principale et disparaissent avec elle. Toute opération de construction qui vise une case secondaire
 * (lecture, soudure, meulage, dégâts) s'applique à la case principale ({@link ConstructionService}) : composants, intégrité et
 * paliers n'existent qu'une fois par bloc. Une case secondaire dont la case principale manque (orpheline, jamais créée par le
 * jeu) se traite comme un bloc d'une case, pour pouvoir au moins être meulée.
 *
 * <p><b>Cases rattachées</b> (HANGAR_SHUTTER_DESIGN, décision 5 : rideau de la porte de hangar à caisson) : cases secondaires
 * <i>dynamiques</i>, d'un autre bloc, que la case principale pose et retire elle-même pendant son fonctionnement. Elles ne sont
 * jamais posées avec le bloc ({@link #secondaries} ne les donne pas) mais, une fois présentes, elles se comportent comme les
 * cases secondaires fixes : opérations ramenées à la case principale, palier recopié, retirées avec elle. Une case rattachée
 * n'est reconnue que si sa case principale la déclare dans {@link #attachedCells} ; pour les cases fixes, la règle « même bloc »
 * reste.
 *
 * <p>Les lectures passent par une fonction {@code BlockPos → BlockState} (contexte de grille, stockage d'un vaisseau, niveau) :
 * le même code sert dans le monde, à bord et côté client (aperçu de l'outil de construction).
 */
public interface MultiCellBlock {
	/** Case principale du bloc dont l'état {@code state} occupe {@code pos} : {@code pos} elle-même pour une case principale. */
	BlockPos mainCell(BlockState state, BlockPos pos);

	/** Cases secondaires d'une case principale d'état {@code mainState} en {@code mainPos}, chacune avec son état attendu. */
	List<Cell> secondaryCells(BlockState mainState, BlockPos mainPos);

	/** Nombre de cases du bloc auquel appartient {@code state} (1 pour un bloc d'une case) : la masse s'y répartit. */
	int cellCount(BlockState state);

	/**
	 * Cases rattachées présentes d'une case principale d'état {@code mainState} en {@code mainPos} (rideau déroulé), lues par
	 * {@code blocks} ; vide par défaut. Chacune doit être une case dont {@link #isAttachedCell} est vrai et dont
	 * {@link #mainCell} désigne {@code mainPos}.
	 */
	default List<BlockPos> attachedCells(BlockState mainState, BlockPos mainPos, Function<BlockPos, BlockState> blocks) {
		return List.of();
	}

	/** L'état est-il celui d'une case rattachée (case secondaire dynamique, d'un autre bloc que sa case principale) ? */
	default boolean isAttachedCell(BlockState state) {
		return false;
	}

	/**
	 * État attendu de la case principale d'après l'état d'une de ses cases secondaires (pose depuis une case secondaire :
	 * {@code /setblock}, objet de bloc, plan), ou null s'il ne s'en déduit pas (défaut : porte coulissante, rideau).
	 */
	default @Nullable BlockState mainStateOf(BlockState secondary) {
		return null;
	}

	/**
	 * La case principale {@code mainPos} (état {@code mainState}, du même bloc, déjà reconnue comme case principale) déclare-t-elle
	 * la case secondaire {@code pos} d'état {@code state} ? Défaut : parcours de {@link #secondaryCells} ; un bloc à empreinte
	 * (MULTICELL_DESIGN, décision 1) répond en O(1), sans allocation (chemins chauds : {@link #linkedMain}).
	 */
	default boolean declaresSecondary(BlockState mainState, BlockPos mainPos, BlockPos pos, BlockState state) {
		for (Cell cell : secondaryCells(mainState, mainPos)) {
			if (cell.pos().equals(pos)) {
				return true;
			}
		}
		return false;
	}

	/**
	 * Une case secondaire orpheline (sa case principale manque) est-elle un <b>débris</b> (MULTICELL_DESIGN, décision 3) :
	 * meulée, elle disparaît sans rien rendre ; détruite, sans récupération ; la soudure n'y fait rien ? Faux par défaut (porte
	 * coulissante : l'orpheline se traite comme un bloc d'une case) ; vrai pour les blocs à empreinte.
	 */
	default boolean orphanIsDebris() {
		return false;
	}

	/** Case d'un bloc de plusieurs cases : position et état. */
	record Cell(BlockPos pos, BlockState state) {
	}

	// --- Outils ------------------------------------------------------------------------------------------

	/**
	 * L'état est-il celui d'une case rattachée (rideau), quelle que soit la présence de sa case principale ? Le voile d'un champ de force,
	 * que son cadre pose et reprend de même, en est une.
	 */
	static boolean isAttached(BlockState state) {
		return state.getBlock() instanceof MultiCellBlock multi && multi.isAttachedCell(state) || ForceFieldBlock.is(state);
	}

	/** L'état est-il celui d'une case secondaire (quelle que soit la présence de sa case principale) ? */
	static boolean isSecondary(BlockState state) {
		return state.getBlock() instanceof MultiCellBlock multi && !multi.mainCell(state, BlockPos.ZERO).equals(BlockPos.ZERO);
	}

	/** Case principale prévue de {@code pos} d'après son seul état (sans vérifier qu'elle existe) ; {@code pos} pour un bloc d'une case. */
	static BlockPos mainOf(BlockState state, BlockPos pos) {
		return state.getBlock() instanceof MultiCellBlock multi ? multi.mainCell(state, pos) : pos;
	}

	/** Nombre de cases du bloc de {@code state} (1 pour tout bloc qui n'est pas de plusieurs cases). */
	static int cells(BlockState state) {
		return state.getBlock() instanceof MultiCellBlock multi ? Math.max(1, multi.cellCount(state)) : 1;
	}

	/** Cases secondaires prévues pour un bloc principal d'état {@code mainState} posé en {@code mainPos} (vide : une seule case). */
	static List<Cell> secondaries(BlockState mainState, BlockPos mainPos) {
		if (!(mainState.getBlock() instanceof MultiCellBlock multi) || !multi.mainCell(mainState, mainPos).equals(mainPos)) {
			return List.of();
		}
		return multi.secondaryCells(mainState, mainPos);
	}

	/**
	 * Case principale présente de la case secondaire {@code pos} (état {@code state}), ou null si {@code pos} n'est pas une case
	 * secondaire rattachée (case principale, bloc d'une case, ou orpheline). Case fixe : la case principale est du même bloc et la
	 * déclare dans {@link #secondaryCells} ; case rattachée ({@link #isAttachedCell}) : la case principale, qui peut être d'un autre
	 * bloc, la déclare dans {@link #attachedCells}.
	 */
	static @Nullable BlockPos linkedMain(BlockPos pos, BlockState state, Function<BlockPos, BlockState> blocks) {
		if (!(state.getBlock() instanceof MultiCellBlock multi)) {
			return null;
		}
		BlockPos main = multi.mainCell(state, pos);
		if (main.equals(pos)) {
			return null;
		}
		BlockState mainState = blocks.apply(main);
		if (multi.isAttachedCell(state)) {
			return mainState.getBlock() instanceof MultiCellBlock mainMulti && mainMulti.mainCell(mainState, main).equals(main)
				&& mainMulti.attachedCells(mainState, main, blocks).contains(pos) ? main : null;
		}
		if (mainState.getBlock() != state.getBlock() || !multi.mainCell(mainState, main).equals(main)) {
			return null;
		}
		return multi.declaresSecondary(mainState, main, pos, state) ? main : null;
	}

	/**
	 * Case principale attendue (position et état) d'une case {@code pos} d'état {@code state}, d'après son seul état : elle-même
	 * pour une case principale ou un bloc d'une case ; null si l'état de la case principale ne se déduit pas
	 * ({@link #mainStateOf}).
	 */
	static @Nullable Cell main(BlockPos pos, BlockState state) {
		if (!(state.getBlock() instanceof MultiCellBlock multi)) {
			return new Cell(pos, state);
		}
		BlockPos main = multi.mainCell(state, pos);
		if (main.equals(pos)) {
			return new Cell(pos, state);
		}
		BlockState mainState = multi.mainStateOf(state);
		return mainState == null ? null : new Cell(main, mainState);
	}

	/**
	 * La case {@code pos} est-elle un débris (MULTICELL_DESIGN, décision 3) : case secondaire d'un bloc dont les orphelines sont
	 * des débris ({@link #orphanIsDebris}), sans case principale rattachée ?
	 */
	static boolean isDebris(BlockPos pos, BlockState state, Function<BlockPos, BlockState> blocks) {
		return state.getBlock() instanceof MultiCellBlock multi && multi.orphanIsDebris() && !multi.isAttachedCell(state)
			&& !multi.mainCell(state, pos).equals(pos) && linkedMain(pos, state, blocks) == null;
	}

	/** Comme {@link #isDebris(BlockPos, BlockState, Function)}, dans la grille d'un contexte. */
	static boolean isDebris(GridContext context, BlockPos pos) {
		return isDebris(pos, context.getBlockState(pos), context::getBlockState);
	}

	/** Case qui porte l'entrée de construction de {@code pos} : sa case principale rattachée, sinon {@code pos}. */
	static BlockPos owner(BlockPos pos, BlockState state, Function<BlockPos, BlockState> blocks) {
		BlockPos main = linkedMain(pos, state, blocks);
		return main == null ? pos : main;
	}

	/** Comme {@link #owner(BlockPos, BlockState, Function)}, dans la grille d'un contexte. */
	static BlockPos owner(GridContext context, BlockPos pos) {
		return owner(pos, context.getBlockState(pos), context::getBlockState);
	}

	/**
	 * Cases secondaires présentes et rattachées à la case principale {@code mainPos} (état {@code mainState}) : cases fixes, puis
	 * cases rattachées ({@link #attachedCells}).
	 */
	static List<BlockPos> linkedSecondaries(BlockPos mainPos, BlockState mainState, Function<BlockPos, BlockState> blocks) {
		if (!(mainState.getBlock() instanceof MultiCellBlock multi) || !multi.mainCell(mainState, mainPos).equals(mainPos)) {
			return List.of();
		}
		List<BlockPos> linked = new ArrayList<>(1);
		for (Cell cell : multi.secondaryCells(mainState, mainPos)) {
			BlockState actual = blocks.apply(cell.pos());
			// Même règle que linkedMain : même bloc, qui désigne cette case principale, et que celle-ci déclare (orientation comprise).
			if (actual.getBlock() == mainState.getBlock() && multi.mainCell(actual, cell.pos()).equals(mainPos)
				&& multi.declaresSecondary(mainState, mainPos, cell.pos(), actual)) {
				linked.add(cell.pos());
			}
		}
		linked.addAll(multi.attachedCells(mainState, mainPos, blocks));
		return linked;
	}

	/**
	 * Dégâts de zone (souffle) : un bloc de plusieurs cases n'est touché qu'une fois, par sa case la plus touchée, comme un bloc
	 * d'une case de même intégrité. Remplace chaque position par sa case propriétaire ({@link #owner}) et ne garde pour chacune
	 * que le plus grand montant ; l'ordre de première apparition est conservé. Rien ne change (ni lecture de plus) sans bloc de
	 * plusieurs cases parmi les cibles.
	 */
	static void mergeByOwner(List<BlockPos> targets, List<Float> amounts, Function<BlockPos, BlockState> blocks) {
		mergeByOwner(targets, amounts, blocks, Math::max);
	}

	/**
	 * Part « monde » d'un choc : chaque case touchée reçoit sa part de l'énergie du contact ; un bloc de plusieurs cases encaisse
	 * la <b>somme</b> des parts de ses cases, sur sa case propriétaire (même regroupement que {@link #mergeByOwner}).
	 */
	static void sumByOwner(List<BlockPos> targets, List<Float> amounts, Function<BlockPos, BlockState> blocks) {
		mergeByOwner(targets, amounts, blocks, Float::sum);
	}

	private static void mergeByOwner(List<BlockPos> targets, List<Float> amounts, Function<BlockPos, BlockState> blocks,
			java.util.function.BinaryOperator<Float> combine) {
		boolean any = false;
		for (BlockPos pos : targets) {
			if (blocks.apply(pos).getBlock() instanceof MultiCellBlock) {
				any = true;
				break;
			}
		}
		if (!any) {
			return;
		}
		Map<BlockPos, Float> merged = new LinkedHashMap<>();
		for (int i = 0; i < targets.size(); i++) {
			BlockPos pos = targets.get(i);
			merged.merge(owner(pos, blocks.apply(pos), blocks), amounts.get(i), combine);
		}
		targets.clear();
		amounts.clear();
		merged.forEach((pos, amount) -> {
			targets.add(pos);
			amounts.add(amount);
		});
	}

	/**
	 * Autres cases du même bloc que {@code pos} (case principale et cases secondaires rattachées, sans {@code pos}) : ce qu'il
	 * faut retirer avec elle.
	 */
	static List<BlockPos> otherCells(BlockPos pos, BlockState state, Function<BlockPos, BlockState> blocks) {
		if (!(state.getBlock() instanceof MultiCellBlock)) {
			return List.of();
		}
		BlockPos main = owner(pos, state, blocks);
		List<BlockPos> others = new ArrayList<>(2);
		if (!main.equals(pos)) {
			others.add(main);
		}
		for (BlockPos secondary : linkedSecondaries(main, main.equals(pos) ? state : blocks.apply(main), blocks)) {
			if (!secondary.equals(pos)) {
				others.add(secondary);
			}
		}
		return others;
	}
}
