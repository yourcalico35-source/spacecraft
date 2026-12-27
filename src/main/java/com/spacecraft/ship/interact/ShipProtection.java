package com.spacecraft.ship.interact;

import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.construction.MultiCellBlock;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.math.ShipTransform;
import java.util.List;
import net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Mods de protection (claims) et blocs de vaisseau : les événements Fabric que vanilla émet pour un bloc du monde sont
 * émis pour un bloc de vaisseau à sa <em>position monde</em> (case du monde qui contient son centre, pose courante), pour
 * qu'une zone protégée le reste quand un vaisseau la traverse ou y est garé :
 * <ul>
 *   <li>casse et démontage : {@code PlayerBlockBreakEvents.BEFORE} (un refus émet {@code CANCELED}), puis {@code AFTER}
 *       une fois le bloc retiré ;</li>
 *   <li>pose, utilisation d'un bloc, soudure : {@code UseBlockCallback}, comme un clic droit vanilla ; seule une réponse
 *       {@code PASS} laisse faire (contrat Fabric : toute autre réponse arrête le traitement).</li>
 * </ul>
 * L'état de bloc transmis est celui du vaisseau ; le monde à cette position est en général de l'air. La règle du
 * propriétaire ({@code ShipOwnership}) est vérifiée à part, avant ces événements. Thread serveur.
 */
public final class ShipProtection {
	/** Profondeur des appels simulés de {@code UseBlockCallback} en cours (thread du serveur). */
	private static int simulating;

	private ShipProtection() {
	}

	/** Position monde d'un bloc local (case qui contient son centre, pose courante). */
	public static BlockPos worldPos(ShipEntity ship, BlockPos local) {
		return BlockPos.containing(ship.getTransform().toWorld(Vec3.atCenterOf(local)));
	}

	/** {@code BEFORE} à la position monde {@code worldPos} ; un refus émet {@code CANCELED}. */
	public static boolean allowBreakAt(ServerPlayer player, Level level, BlockPos worldPos, BlockState state, @Nullable BlockEntity blockEntity) {
		if (PlayerBlockBreakEvents.BEFORE.invoker().beforeBlockBreak(level, player, worldPos, state, blockEntity)) {
			return true;
		}
		PlayerBlockBreakEvents.CANCELED.invoker().onBlockBreakCanceled(level, player, worldPos, state, blockEntity);
		return false;
	}

	/**
	 * {@link #allowBreakAt} pour une casse qui n'a pas lieu (impression d'un plan, désassemblage : la place prise est jugée comme une
	 * casse de ce qui s'y trouve) : appel marqué comme simulé ({@link #simulating}), que les écouteurs qui gardent les vraies casses
	 * ignorent.
	 */
	public static boolean allowBreakSimulated(ServerPlayer player, Level level, BlockPos worldPos, BlockState state, @Nullable BlockEntity blockEntity) {
		simulating++;
		try {
			return allowBreakAt(player, level, worldPos, state, blockEntity);
		} finally {
			simulating--;
		}
	}

	/**
	 * Première des cases du monde {@code cells} que le joueur ne peut pas remplir d'un bloc, ou null si toutes lui sont ouvertes : zone
	 * du point d'apparition et bordure ({@code Level#mayInteract}), puis mods de protection. Pour ce qui pose d'un coup beaucoup de
	 * blocs sans clic par bloc (impression d'un plan, désassemblage d'un vaisseau) ; à appeler avant toute écriture.
	 *
	 * <p>Comme une vraie pose : casse de ce qui est là et clic droit avec un bloc de blindage léger en main (pas l'outil ni le plan : un
	 * mod de protection juge une pose de bloc), tous deux marqués comme simulés ({@link #simulating}). S'arrête à la première case
	 * refusée : un seul refus, donc un seul message du mod de protection. La main est rendue telle quelle (même objet), quoi qu'il
	 * arrive, et son emplacement renvoyé au client (un écouteur a pu le synchroniser entre-temps).
	 *
	 * <p>Effet de bord possible : un mod d'aide à la pose qui agit dans {@code UseBlockCallback} (au lieu de seulement juger) sans
	 * ignorer les appels simulés voit ce bloc de blindage en main et peut s'en servir ; l'objet prêté est jeté au retour, le monde
	 * reste à la charge de ce mod.
	 */
	public static @Nullable BlockPos firstDeniedPlacement(ServerPlayer player, Level level, List<BlockPos> cells) {
		if (cells.isEmpty()) {
			return null;
		}
		ItemStack held = player.getItemInHand(InteractionHand.MAIN_HAND);
		player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModBlocks.LIGHT_ARMOR_BLOCK));
		try {
			for (BlockPos cell : cells) {
				if (!allowPlacementAt(player, level, cell)) {
					return cell;
				}
			}
			return null;
		} finally {
			player.setItemInHand(InteractionHand.MAIN_HAND, held);
			if (player.connection != null) {
				player.connection.send(player.getInventory().createInventoryUpdatePacket(player.getInventory().getSelectedSlot()));
			}
		}
	}

	private static boolean allowPlacementAt(ServerPlayer player, Level level, BlockPos cell) {
		return level.mayInteract(player, cell)
			&& allowBreakSimulated(player, level, cell, level.getBlockState(cell), level.getBlockEntity(cell))
			&& allowUseAt(player, level, InteractionHand.MAIN_HAND, new BlockHitResult(Vec3.atCenterOf(cell), Direction.UP, cell, false));
	}

	/** Casse d'un bloc de vaisseau autorisée par les mods de protection (position monde) ? */
	public static boolean allowBreak(ServerPlayer player, ShipEntity ship, BlockPos local, BlockState state, @Nullable BlockEntity blockEntity) {
		return allowBreakAt(player, ship.level(), worldPos(ship, local), state, blockEntity);
	}

	/** {@code AFTER} d'un bloc de vaisseau retiré par un joueur (position monde). */
	public static void afterBreak(ServerPlayer player, ShipEntity ship, BlockPos local, BlockState state, @Nullable BlockEntity blockEntity) {
		PlayerBlockBreakEvents.AFTER.invoker().afterBlockBreak(ship.level(), player, worldPos(ship, local), state, blockEntity);
	}

	/**
	 * {@code UseBlockCallback} avec un impact déjà en repère monde : vrai seulement pour une réponse {@code PASS}. Appel simulé
	 * ({@link #simulating}) : les écouteurs du mod qui gardent les vrais clics (conteneurs possédés, docs/OWNERSHIP.md)
	 * l'ignorent ; il ne s'adresse qu'aux mods de protection.
	 */
	public static boolean allowUseAt(ServerPlayer player, Level level, InteractionHand hand, BlockHitResult worldHit) {
		simulating++;
		try {
			InteractionResult result = UseBlockCallback.EVENT.invoker().interact(player, level, hand, worldHit);
			return result instanceof InteractionResult.Pass;
		} finally {
			simulating--;
		}
	}

	/**
	 * Un {@code UseBlockCallback} simulé par le mod ({@link #allowUseAt} : position monde d'un bloc de vaisseau, droits de
	 * configuration, terminal, amarrage) ou une casse simulée ({@link #allowBreakSimulated}) est-il en cours ? Ce n'est pas un vrai
	 * clic sur le bloc du monde à cette position, ni une vraie casse.
	 */
	public static boolean simulating() {
		return simulating > 0;
	}

	/**
	 * Pose d'un bloc de plusieurs cases (case principale {@code mainPos}, état {@code mainState}, repère de la grille {@code context}) :
	 * chacune de ses cases autres que {@code except} (la case visée, déjà couverte par le clic) est-elle permise au poseur ? Zone du
	 * point d'apparition et bordure ({@code Level#mayInteract}) puis {@code UseBlockCallback} simulé à la position monde de la case
	 * (centre, face du dessus), comme un clic droit vanilla. À appeler avant tout prélèvement. Vrai pour un bloc d'une case.
	 */
	public static boolean allowUseOnCells(ServerPlayer player, GridContext context, BlockPos mainPos, BlockState mainState, @Nullable BlockPos except,
		InteractionHand hand) {
		List<MultiCellBlock.Cell> secondaries = MultiCellBlock.secondaries(mainState, mainPos);
		if (secondaries.isEmpty()) {
			return true;
		}
		for (int i = -1; i < secondaries.size(); i++) {
			BlockPos cell = i < 0 ? mainPos : secondaries.get(i).pos();
			if (!cell.equals(except) && !allowUseOnCell(player, context, cell, hand)) {
				return false;
			}
		}
		return true;
	}

	/** Une seule case de {@link #allowUseOnCells}, dans le repère de la grille {@code context}. */
	public static boolean allowUseOnCell(ServerPlayer player, GridContext context, BlockPos cell, InteractionHand hand) {
		Vec3 center = context.toWorld(Vec3.atCenterOf(cell));
		BlockPos world = BlockPos.containing(center);
		return context.level().mayInteract(player, world)
			&& allowUseAt(player, context.level(), hand, new BlockHitResult(center, Direction.UP, world, false));
	}

	/**
	 * Clic droit sur un bloc de vaisseau (pose, utilisation) autorisé par les mods de protection ? L'impact local (bloc,
	 * face, point) est ramené en repère monde par la pose courante.
	 */
	public static boolean allowUse(ServerPlayer player, ShipEntity ship, BlockPos local, Direction localFace, Vec3 localHit, InteractionHand hand) {
		ShipTransform pose = ship.getTransform();
		Direction face = Direction.getApproximateNearest(pose.toWorldDir(localFace.getUnitVec3()));
		return allowUseAt(player, ship.level(), hand, new BlockHitResult(pose.toWorld(localHit), face, worldPos(ship, local), false));
	}
}
