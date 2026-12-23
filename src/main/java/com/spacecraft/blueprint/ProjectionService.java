package com.spacecraft.blueprint;

import com.spacecraft.SpaceCraft;
import com.spacecraft.access.AccessRules;
import com.spacecraft.access.BlockOwner;
import com.spacecraft.content.block.SEBlock;
import com.spacecraft.core.definition.ConstructionDefinition;
import com.spacecraft.core.definition.ConstructionDefinitions;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.construction.ComponentSource;
import com.spacecraft.grid.construction.ConstructionService;
import com.spacecraft.grid.construction.MultiCellBlock;
import com.spacecraft.logic.LogThrottle;
import com.spacecraft.ship.ShipEntity;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import org.jspecify.annotations.Nullable;

/**
 * Cases projetées et pose de leurs squelettes (P9_DESIGN §9.4), côté serveur. Une case projetée est <b>constructible</b>
 * ({@link #buildableAt}) si :
 * <ol>
 *   <li>la grille y est libre (à bord : air ; dans le monde : remplaçable), chunk chargé ;</li>
 *   <li>l'état prévu a une liste de construction (les blocs vanilla ne s'affichent qu'à titre indicatif) et une orientation
 *       que la liste admet ;</li>
 *   <li>une case voisine (6 faces) de la grille est occupée (règle de SE : pas de squelette flottant) ;</li>
 *   <li>aucune entité ne gêne (monde : {@code isUnobstructed} ; à bord : joueurs attachés) ; dans le monde, la case est dans
 *       la bordure et la hauteur de construction.</li>
 * </ol>
 * Bloc de plusieurs cases ({@link MultiCellBlock} : porte de 2 blocs) : seule sa case principale (moitié basse) est
 * constructible, si ses cases secondaires remplissent aussi les règles 1 et 4 ; la pose les écrit toutes, et les cases
 * secondaires du plan se trouvent alors construites.
 * Seules les soudeuses posent ces squelettes ({@link #place}), en payant la première unité comme toute pose (D12) ; droits
 * et protections sont vérifiés par l'appelant (soudeuse à main ou de vaisseau), dont le droit sur la projection elle-même
 * ({@link #mayBuild} : alliés du propriétaire du projecteur, audit du 2026-12-05, 2.B3) et, en créatif, sur le plan
 * ({@link #creativeRefusal}). Thread du serveur.
 */
public final class ProjectionService {
	/** Refus de bâtir une projection en créatif ({@link #creativeRefusal}). */
	public static final String CREATIVE_DENIED = "message.spacecraft.blueprint.projection_creative_denied";
	private static final LogThrottle CREATIVE_DENIED_LOG = LogThrottle.flood();

	/** Case projetée : projection qui la porte et case du plan. */
	public record Projected(ProjectorIndex.Entry entry, ProjectedPlan.Cell cell) {
	}

	/** Case constructible : projection et état à poser (orienté dans la grille). */
	public record Buildable(ProjectorIndex.Entry entry, BlockState state) {
	}

	private ProjectionService() {
	}

	/** Règles de comparaison de la grille de ce contexte. */
	public static ProjectionCompare.Rules rules(GridContext context) {
		return context.isShip() ? GridCells.shipRules(ProjectionService::constructible)
			: GridCells.worldRules(ProjectionService::constructible, BlueprintSettings.maxScanVolume);
	}

	/** Lecteur non chargeant des blocs de la grille de ce contexte. */
	public static ProjectionCompare.Reader reader(GridContext context) {
		if (context.ship().orElse(null) instanceof ShipEntity ship) {
			return GridCells.ship(ship.getStorage());
		}
		return GridCells.level(context.level());
	}

	/** Voir {@link GridCells#constructible} (têtes d'articulation exclues). */
	public static boolean constructible(BlockState state) {
		return GridCells.constructible(state);
	}

	/** Bilan de la projection dans la grille de ce contexte. */
	public static ProjectionCompare.Report compare(GridContext context, ProjectedPlan projection) {
		return ProjectionCompare.compare(projection, reader(context), rules(context), null);
	}

	/** Tick serveur du budget de bilans, cases déjà comparées dans ce tick, bilans faits dans ce tick. */
	private static long budgetTick = Long.MIN_VALUE;
	private static long budgetCells;
	private static int budgetCompares;
	/** Bilans reportés faute de budget (tests, mesures). */
	public static int deferredCompares;

	/**
	 * Budget de bilans du serveur (revue finale, I6) : consomme le coût du bilan de {@code projection} (cases du plan, plus la
	 * boîte cherchée pour les blocs en trop) dans {@link BlueprintSettings#compareCellsPerTick} pour le tick courant ; faux s'il
	 * est épuisé (le projecteur réessaie au tick suivant). Le premier bilan d'un tick passe toujours. Thread du serveur.
	 */
	public static boolean tryConsumeCompare(ServerLevel level, ProjectedPlan projection) {
		long now = level.getServer().getTickCount();
		if (now != budgetTick) {
			budgetTick = now;
			budgetCells = 0L;
			budgetCompares = 0;
		}
		BoundingBox box = projection.gridBounds();
		long volume = BlueprintTransform.volume(box);
		long cost = projection.plan().blockCount() + Math.min(volume, Math.max(0L, BlueprintSettings.maxScanVolume));
		if (budgetCompares > 0 && budgetCells + cost > Math.max(1L, BlueprintSettings.compareCellsPerTick)) {
			deferredCompares++;
			return false;
		}
		budgetCells += cost;
		budgetCompares++;
		return true;
	}

	/** Case projetée en {@code gridPos} par une projection active de la grille (la première inscrite), ou null. */
	public static @Nullable Projected projectedAt(GridContext context, BlockPos gridPos) {
		for (ProjectorIndex.Entry entry : ProjectorIndex.onGrid(context)) {
			ProjectedPlan.Cell cell = entry.projection().cellAt(gridPos);
			if (cell != null) {
				return new Projected(entry, cell);
			}
		}
		return null;
	}

	/**
	 * Case à poser pour la case projetée {@code gridPos} : elle-même, ou la case principale du bloc de plusieurs cases dont elle
	 * est une case secondaire (soudeuse pointée sur la moitié haute d'une porte de 2 blocs projetée : la porte se pose par sa
	 * moitié basse).
	 */
	public static BlockPos placementCell(GridContext context, BlockPos gridPos) {
		Projected projected = projectedAt(context, gridPos);
		BlockState state = projected == null ? null : projected.cell().projected();
		BlockPos main = state == null ? gridPos : MultiCellBlock.mainOf(state, gridPos);
		if (main.equals(gridPos)) {
			return gridPos;
		}
		// La case principale projetée doit bien porter cette case secondaire (plan cohérent), sinon rien n'est redirigé.
		Projected mainCell = projectedAt(context, main);
		BlockState mainState = mainCell == null ? null : mainCell.cell().projected();
		if (mainState != null) {
			for (MultiCellBlock.Cell cell : MultiCellBlock.secondaries(mainState, main)) {
				if (cell.pos().equals(gridPos)) {
					return main;
				}
			}
		}
		return gridPos;
	}

	/** Squelette constructible en {@code gridPos} (règles de la classe), ou null. */
	public static @Nullable Buildable buildableAt(GridContext context, BlockPos gridPos) {
		Projected projected = projectedAt(context, gridPos);
		if (projected == null) {
			return null;
		}
		BlockState state = projected.cell().projected();
		ConstructionDefinition def = state == null || !constructible(state) ? null : ConstructionDefinitions.get(state);
		if (def == null || MultiCellBlock.isSecondary(state)) {
			return null;
		}
		if (state.hasProperty(SEBlock.FACING) && !def.allowedFacings().contains(state.getValue(SEBlock.FACING))) {
			return null;
		}
		if (!context.isShip() && (context.level().isOutsideBuildHeight(gridPos.getY()) || !context.level().getWorldBorder().isWithinBounds(gridPos))) {
			return null;
		}
		ProjectionCompare.Reader reader = reader(context);
		ProjectionCompare.Rules rules = rules(context);
		BlockState real = reader.get(gridPos);
		if (real == null || !rules.free().test(real) || !ProjectionCompare.supportedBlock(gridPos, state, reader, rules)) {
			return null;
		}
		if (context.isObstructed(gridPos, state.getCollisionShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO))) {
			return null;
		}
		for (MultiCellBlock.Cell cell : MultiCellBlock.secondaries(state, gridPos)) {
			BlockState there = reader.get(cell.pos());
			if (there == null || !rules.free().test(there)) {
				return null;
			}
		}
		if (!ConstructionService.secondariesFree(context, gridPos, state)) {
			return null;
		}
		return new Buildable(projected.entry(), state);
	}

	/**
	 * Le joueur peut-il bâtir les cases de la projection de {@code buildable} (audit du 2026-12-05, 2.B3) ? Seuls le
	 * propriétaire du projecteur (son poseur ; à bord, le propriétaire du vaisseau), son équipe ou son groupe et les opérateurs
	 * ({@link AccessRules#mayAccess}) : sinon un étranger qui soude la projection d'autrui devient poseur, donc propriétaire, des
	 * blocs prévus dans sa base. Projecteur public ou protection inactive : tout le monde.
	 */
	public static boolean mayBuild(Player player, Buildable buildable) {
		ProjectorBlockEntity projector = buildable.entry().projector();
		return AccessRules.mayAccess(player, AccessRules.ownerOf(projector), AccessRules.ownerNameOf(projector));
	}

	/**
	 * Un joueur qui pose sans payer (créatif, {@link Player#hasInfiniteMaterials}) peut-il bâtir le plan de cette projection ? Null
	 * s'il le peut, sinon la raison (journal). Ses droits sur le plan sont revérifiés à chaque pose
	 * ({@link BlueprintAccess#creativeBuildRefusal}, P9_DESIGN §9.10) : vérifiés au seul chargement, un plan chargé en survie (copie
	 * protégée de l'acheteur, plan d'autrui chargé par un complice avec une référence forgée) se bâtirait gratuitement une fois en
	 * créatif. Survie et aventure : toujours null, rien ne change.
	 */
	public static @Nullable String creativeRefusal(ServerPlayer player, Buildable buildable) {
		if (!player.hasInfiniteMaterials()) {
			return null;
		}
		BlueprintData plan = buildable.entry().projector().plan();
		return plan == null ? null : BlueprintAccess.creativeBuildRefusal(player, plan);
	}

	/** Annonce au joueur le refus {@code why} de {@link #creativeRefusal} et le met au journal (débit borné) ; à l'appelant d'en borner le rythme. */
	public static void reportCreativeRefusal(ServerPlayer player, Buildable buildable, String why) {
		player.sendOverlayMessage(Component.translatable(CREATIVE_DENIED));
		BlueprintData plan = buildable.entry().projector().plan();
		CREATIVE_DENIED_LOG.info(SpaceCraft.LOGGER, player.level().getServer().getTickCount(),
			"Projection refusée à {} ({}) en créatif : plan {} « {} » ({})", player.getScoreboardName(), player.getUUID(),
			plan == null ? "?" : plan.id(), plan == null ? "?" : plan.name(), why);
	}

	/**
	 * Un automate du propriétaire {@code actor} (soudeuse de vaisseau : propriétaire de son agent) peut-il bâtir les cases de
	 * cette projection ? Allié du propriétaire du projecteur ({@link AccessRules#ownersAllied}) ; projecteur public ou protection
	 * inactive : oui ; automate sans propriétaire : seulement un projecteur public.
	 */
	public static boolean mayBuild(Level level, @Nullable UUID actor, @Nullable String actorName, Buildable buildable) {
		ProjectorBlockEntity projector = buildable.entry().projector();
		return AccessRules.ownersAllied(level, actor, actorName, AccessRules.ownerOf(projector), AccessRules.ownerNameOf(projector));
	}

	/** Propriétaire du projecteur de {@code buildable} (refus annoncé), ou null s'il est public. */
	public static @Nullable BlockOwner projectorOwner(Buildable buildable) {
		ProjectorBlockEntity projector = buildable.entry().projector();
		UUID owner = AccessRules.ownerOf(projector);
		String name = AccessRules.ownerNameOf(projector);
		return owner == null ? null : new BlockOwner(owner, name == null ? "" : name);
	}

	/**
	 * Pose le squelette d'une case constructible : première unité prélevée dans {@code source} ({@code ConstructionService}
	 * de P4 : en créatif, bloc complet sans rien consommer), poseur {@code placer} dans le monde (propriétaire du bloc). Le bloc prend
	 * aussitôt la peinture du plan, sans coût ; un bloc déjà construit n'est jamais repeint.
	 */
	public static ConstructionService.PlaceResult place(GridContext context, BlockPos gridPos, Buildable buildable, ComponentSource source,
		@Nullable Player placer, ItemStack tool) {
		ConstructionService.PlaceResult result = ConstructionService.placeFrame(context, gridPos, buildable.state(), source, placer, tool);
		if (result.placed()) {
			context.setPaint(gridPos, buildable.entry().projection().paintAt(gridPos));
		}
		return result;
	}
}
