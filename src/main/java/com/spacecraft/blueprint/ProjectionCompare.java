package com.spacecraft.blueprint;

import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.grid.construction.MultiCellBlock;
import it.unimi.dsi.fastutil.longs.Long2BooleanOpenHashMap;
import java.util.function.BiConsumer;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import org.jspecify.annotations.Nullable;

/**
 * Comparaison d'un plan projeté avec la grille réelle (P9_DESIGN §9.4), pure : même code côté serveur (état du projecteur,
 * propriété {@code remaining}, soudeuses) et côté client (hologramme : cases construites masquées, conflits en rouge).
 *
 * <p>État d'une case du plan :
 * <ul>
 *   <li>{@link Status#BUILT} : le bloc prévu est là ({@link BlueprintData#matches}), complet ;</li>
 *   <li>{@link Status#WELD} : il est là mais incomplet ou endommagé (reste à souder) ;</li>
 *   <li>{@link Status#MISSING} : case libre, bloc constructible, une case voisine (6 faces) de la grille n'est pas libre :
 *       une soudeuse peut y poser le squelette (pas de squelette flottant, règle de SE) ;</li>
 *   <li>{@link Status#FLOATING} : case libre, bloc constructible, aucun appui encore (il viendra avec ses voisins) ;</li>
 *   <li>{@link Status#INDICATIVE} : case libre, bloc vanilla : affiché à titre indicatif, jamais posé par une soudeuse ;</li>
 *   <li>{@link Status#CONFLICT} : un autre bloc (ou le même mal orienté) occupe la case ;</li>
 *   <li>{@link Status#UNROTATABLE} : l'état du plan ne se tourne pas par la rotation choisie ;</li>
 *   <li>{@link Status#UNKNOWN} : case non chargée (rien n'est compté) ;</li>
 *   <li>{@link Status#WAITING} : case d'une partie mobile dont la tête n'est pas encore là ({@link #waiting}).</li>
 * </ul>
 * La tête d'une partie mobile ({@link ProjectedPlan.Cell#head}) est toujours construite ou à souder, jamais en conflit : c'est elle qui
 * désigne la partie, et une tête rattachée avec un quart de tour garde son propre roulis.
 *
 * Blocs « en trop » : blocs de la grille dans la boîte de la projection, hors des cases du plan, qui passent
 * {@link Rules#extra} (à bord : tout bloc ; dans le monde : nos blocs constructibles, pas le terrain).
 */
public final class ProjectionCompare {
	public enum Status {
		BUILT, WELD, MISSING, FLOATING, INDICATIVE, CONFLICT, UNROTATABLE, UNKNOWN, WAITING;

		/** Case à construire ou à souder (comptée dans « restants »). */
		public boolean remaining() {
			return this == WELD || this == MISSING || this == FLOATING || this == CONFLICT || this == UNROTATABLE || this == WAITING;
		}

		/** Case montrée par l'hologramme (rien de construit, ou un conflit). */
		public boolean displayed() {
			return this == MISSING || this == FLOATING || this == INDICATIVE || this == CONFLICT || this == UNROTATABLE;
		}
	}

	/** Lecture des blocs de la grille (positions de grille). */
	public interface Reader {
		/** État de la case, ou null si elle n'est pas chargée. */
		@Nullable BlockState get(BlockPos pos);

		/**
		 * Visite les cases chargées non libres de la boîte (blocs « en trop » candidats) ; par défaut case par case, à
		 * redéfinir pour un parcours plus rapide (sections d'un vaisseau, sections vides du monde sautées).
		 */
		default void scan(BoundingBox box, Predicate<BlockState> free, BiConsumer<BlockPos, BlockState> out) {
			BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
			for (int x = box.minX(); x <= box.maxX(); x++) {
				for (int y = box.minY(); y <= box.maxY(); y++) {
					for (int z = box.minZ(); z <= box.maxZ(); z++) {
						BlockState state = get(pos.set(x, y, z));
						if (state != null && !free.test(state)) {
							out.accept(pos.immutable(), state);
						}
					}
				}
			}
		}
	}

	/**
	 * Règles de la grille.
	 *
	 * @param free          case libre (à bord : air ; dans le monde : remplaçable)
	 * @param constructible bloc constructible (liste de construction P4)
	 * @param extra         bloc compté « en trop » s'il occupe une case de la boîte hors plan
	 * @param maxScanVolume volume au-delà duquel les blocs en trop ne sont pas cherchés (0 : jamais)
	 */
	public record Rules(Predicate<BlockState> free, Predicate<BlockState> constructible, Predicate<BlockState> extra, long maxScanVolume) {
	}

	/** Visiteur facultatif : état de chaque case du plan, puis chaque bloc en trop. */
	public interface Visitor {
		void cell(BlockPos gridPos, ProjectedPlan.Cell cell, Status status);

		default void extra(BlockPos gridPos, BlockState real) {
		}
	}

	/**
	 * Bilan : cases du plan par état, blocs en trop ({@code extrasCounted} faux si la boîte dépassait le volume de recherche).
	 *
	 * @param waiting      cases des parties mobiles qui attendent leur tête
	 * @param waitingParts nombre de ces parties
	 */
	public record Report(int total, int built, int weld, int missing, int floating, int indicative, int conflicts, int unrotatable, int unknown,
		int extras, boolean extrasCounted, int waiting, int waitingParts) {
		public static final Report EMPTY = new Report(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, true, 0, 0);

		/** Bilan d'une grille de {@code blocks} blocs dont rien n'a encore été lu. */
		public static Report unread(int blocks) {
			return new Report(blocks, 0, 0, 0, 0, 0, 0, 0, blocks, 0, true, 0, 0);
		}

		/** Bilan des deux ensemble : les grilles d'un même plan. */
		public Report plus(Report other) {
			return new Report(total + other.total, built + other.built, weld + other.weld, missing + other.missing, floating + other.floating,
				indicative + other.indicative, conflicts + other.conflicts, unrotatable + other.unrotatable, unknown + other.unknown,
				extras + other.extras, extrasCounted && other.extrasCounted, waiting + other.waiting, waitingParts + other.waitingParts);
		}

		/** Cases restant à construire ou à souder (conflits compris : il faut d'abord retirer le bloc gênant ; parties en attente comprises). */
		public int remaining() {
			return weld + missing + floating + conflicts + unrotatable + waiting;
		}

		/** Toutes les cases constructibles du plan sont construites et complètes (les cases vanilla indicatives exclues). */
		public boolean complete() {
			return remaining() == 0 && unknown == 0;
		}
	}

	private ProjectionCompare() {
	}

	/** État d'une case du plan dans la grille. */
	public static Status status(ProjectedPlan.Cell cell, BlockPos gridPos, Reader reader, Rules rules) {
		return status(cell, gridPos, reader, rules, null);
	}

	/**
	 * Comme {@link #status(ProjectedPlan.Cell, BlockPos, Reader, Rules)}, l'appui des blocs de plusieurs cases gardé dans
	 * {@code supportMemo} (case principale → appuyé) pour toute la passe : il n'est calculé qu'une fois par bloc, et non une fois par
	 * case libre (6·n² lectures pour un bloc flottant de n cases).
	 */
	private static Status status(ProjectedPlan.Cell cell, BlockPos gridPos, Reader reader, Rules rules, @Nullable Long2BooleanOpenHashMap supportMemo) {
		BlockState real = reader.get(gridPos);
		if (real == null) {
			return Status.UNKNOWN;
		}
		if (cell.head()) {
			return !rules.free().test(real) && BuildStage.isComplete(real) ? Status.BUILT : Status.WELD;
		}
		BlockState projected = cell.projected();
		if (rules.free().test(real)) {
			if (projected == null) {
				return Status.UNROTATABLE;
			}
			if (!rules.constructible().test(projected)) {
				return Status.INDICATIVE;
			}
			// Bloc de plusieurs cases (porte de 2 blocs, bloc à empreinte) : posé d'un coup depuis sa case principale, appuyé dès que
			// l'une de ses cases l'est (MULTICELL_DESIGN, décision 3 : un 3×3×3 à case principale intérieure reste constructible).
			boolean supported;
			if (supportMemo != null && projected.getBlock() instanceof MultiCellBlock) {
				long key = MultiCellBlock.mainOf(projected, gridPos).asLong();
				if (supportMemo.containsKey(key)) {
					supported = supportMemo.get(key);
				} else {
					supported = supportedBlock(gridPos, projected, reader, rules);
					supportMemo.put(key, supported);
				}
			} else {
				supported = supportedBlock(gridPos, projected, reader, rules);
			}
			return supported ? Status.MISSING : Status.FLOATING;
		}
		if (projected == null || !BlueprintData.matches(projected, real)) {
			return Status.CONFLICT;
		}
		return BuildStage.isComplete(real) ? Status.BUILT : Status.WELD;
	}

	/** Une case voisine (6 faces) de {@code gridPos} est-elle chargée et occupée ? */
	public static boolean supported(BlockPos gridPos, Reader reader, Rules rules) {
		BlockPos.MutableBlockPos neighbour = new BlockPos.MutableBlockPos();
		for (Direction direction : Direction.values()) {
			BlockState state = reader.get(neighbour.setWithOffset(gridPos, direction));
			if (state != null && !rules.free().test(state)) {
				return true;
			}
		}
		return false;
	}

	/**
	 * Appui du bloc prévu {@code projected} en {@code gridPos} : la case elle-même, ou, pour un bloc de plusieurs cases, sa case
	 * principale ou n'importe laquelle de ses cases (une porte de 2 blocs dont seule la moitié haute touche la grille est donc
	 * appuyée).
	 */
	public static boolean supportedBlock(BlockPos gridPos, BlockState projected, Reader reader, Rules rules) {
		if (supported(gridPos, reader, rules)) {
			return true;
		}
		if (!(projected.getBlock() instanceof MultiCellBlock)) {
			return false;
		}
		BlockPos mainPos = MultiCellBlock.mainOf(projected, gridPos);
		if (!mainPos.equals(gridPos) && supported(mainPos, reader, rules)) {
			return true;
		}
		MultiCellBlock.Cell main = MultiCellBlock.main(gridPos, projected);
		if (main == null) {
			return false;
		}
		for (MultiCellBlock.Cell cell : MultiCellBlock.secondaries(main.state(), main.pos())) {
			if (!cell.pos().equals(gridPos) && supported(cell.pos(), reader, rules)) {
				return true;
			}
		}
		return false;
	}

	/** Compare toute la projection à la grille. */
	public static Report compare(ProjectedPlan projection, Reader reader, Rules rules, @Nullable Visitor visitor) {
		int[] counts = new int[Status.values().length];
		Long2BooleanOpenHashMap supportMemo = new Long2BooleanOpenHashMap();
		projection.forEachCell((gridPos, cell) -> {
			Status status = status(cell, gridPos, reader, rules, supportMemo);
			counts[status.ordinal()]++;
			if (visitor != null) {
				visitor.cell(gridPos, cell, status);
			}
		});
		BoundingBox box = projection.gridBounds();
		long volume = BlueprintTransform.volume(box);
		int[] extras = new int[1];
		// Boîte collée à la borne d'un int (positions ramenées par BlueprintTransform) : jamais parcourue (la boucle ne finirait pas).
		boolean counted = rules.maxScanVolume() > 0 && volume <= rules.maxScanVolume() && box.maxX() < Integer.MAX_VALUE
			&& box.maxY() < Integer.MAX_VALUE && box.maxZ() < Integer.MAX_VALUE;
		if (counted) {
			reader.scan(box, rules.free(), (pos, real) -> {
				if (rules.extra().test(real) && projection.cellAt(pos) == null) {
					extras[0]++;
					if (visitor != null) {
						visitor.extra(pos, real);
					}
				}
			});
		}
		return new Report(projection.grid().blockCount(), counts[Status.BUILT.ordinal()], counts[Status.WELD.ordinal()],
			counts[Status.MISSING.ordinal()], counts[Status.FLOATING.ordinal()], counts[Status.INDICATIVE.ordinal()],
			counts[Status.CONFLICT.ordinal()], counts[Status.UNROTATABLE.ordinal()], counts[Status.UNKNOWN.ordinal()], extras[0], counted, 0, 0);
	}

	/**
	 * Bilan d'une partie mobile qui attend sa tête : il n'y a pas encore de grille à lire. Sa tête et ses cases constructibles restent à faire
	 * ({@link Status#WAITING}), ses cases vanilla sont indicatives, comme partout.
	 *
	 * @param projection partie placée au repos ({@link BlueprintData#atRest})
	 */
	public static Report waiting(ProjectedPlan projection, Predicate<BlockState> constructible, @Nullable Visitor visitor) {
		int[] waiting = new int[1];
		projection.forEachCell((gridPos, cell) -> {
			boolean toBuild = cell.head() || constructible.test(cell.planState());
			if (toBuild) {
				waiting[0]++;
			}
			if (visitor != null) {
				visitor.cell(gridPos, cell, toBuild ? Status.WAITING : Status.INDICATIVE);
			}
		});
		int total = projection.grid().blockCount();
		return new Report(total, 0, 0, 0, 0, total - waiting[0], 0, 0, 0, 0, true, waiting[0], 1);
	}
}
