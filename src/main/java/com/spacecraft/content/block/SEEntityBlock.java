package com.spacecraft.content.block;

import com.mojang.serialization.MapCodec;
import com.spacecraft.access.AccessRules;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.grid.GridContext;
import com.spacecraft.logic.GridAgent;
import com.spacecraft.logic.config.BlockConfigService;
import net.fabricmc.fabric.api.entity.FakePlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.MenuProvider;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.EntityBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityTicker;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import org.jspecify.annotations.Nullable;

/**
 * Bloc portant une {@link SEBlockEntity}. Dans le monde, la BE est tickée côté serveur avec le
 * contexte de sa grille statique ; à bord d'un vaisseau, c'est l'hôte qui la tick (le ticker
 * vanilla l'ignore alors). Un clic droit ouvre son menu si elle en a un.
 */
public abstract class SEEntityBlock extends SEBlock implements EntityBlock {
	protected SEEntityBlock(Properties properties) {
		super(properties);
	}

	@Override
	protected abstract MapCodec<? extends SEEntityBlock> codec();

	/**
	 * Cet état porte-t-il une block entity ? Même réponse que {@link #newBlockEntity}, sans la créer : non pour la case secondaire d'un
	 * bloc de plusieurs cases, ni pour un bloc de cette famille qui n'en a pas (train d'atterrissage).
	 */
	protected boolean hasBlockEntity(BlockState state) {
		return true;
	}

	/**
	 * Bloc « fonctionnel » : l'état porte une block entity du mod, donc fait une base à lui seul (limite de vaisseaux et de bases). Vrai
	 * une seule fois par bloc, quelle que soit sa taille : sur sa case principale.
	 */
	public static boolean isFunctional(BlockState state) {
		return state.getBlock() instanceof SEEntityBlock block && block.hasBlockEntity(state);
	}

	/** Faux pour les BE purement passives (aucun ticker enregistré). */
	protected boolean ticks() {
		return true;
	}

	@Override
	public <T extends BlockEntity> @Nullable BlockEntityTicker<T> getTicker(Level level, BlockState state, BlockEntityType<T> type) {
		if (level.isClientSide() || !ticks()) {
			return null;
		}
		return (tickLevel, pos, tickState, blockEntity) -> {
			if (blockEntity instanceof SEBlockEntity seBlockEntity && !seBlockEntity.isHosted()) {
				GridContext context = seBlockEntity.gridContext();
				if (context != null) {
					seBlockEntity.refreshFunctional(context);
					seBlockEntity.serverTick(context);
				}
			}
		};
	}

	@Override
	public boolean isInteractive(BlockState state) {
		return true;
	}

	/**
	 * Ouvre le menu de la block entity ; un bloc sous son seuil critique n'ouvre rien et dit pourquoi (P4). Accroupi (main
	 * vide), ou main vide sur un bloc sans menu propre (propulseur, gyroscope…), ouvre l'écran générique de configuration
	 * (P9, lot S : nom, marche/arrêt, groupes, réglages), sous réserve du droit de configurer. Le menu d'un bloc qui a un
	 * propriétaire ne s'ouvre qu'à lui, son équipe et les opérateurs ({@link AccessRules#checkAccess}, docs/OWNERSHIP.md : casser
	 * oui, fouiller non) ; un refus est annoncé, rien du contenu n'est envoyé.
	 */
	@Override
	public InteractionResult useInGrid(GridContext context, BlockState state, BlockPos gridPos, Player player, BlockHitResult hitResult) {
		if (openConfigOnSneak(context, gridPos, player)) {
			return InteractionResult.SUCCESS;
		}
		if (!context.isFunctional(gridPos)) {
			ConstructibleBehaviour.notFunctionalMessage(context, state, gridPos, player);
			return InteractionResult.SUCCESS;
		}
		BlockEntity blockEntity = context.getBlockEntity(gridPos);
		if (blockEntity instanceof MenuProvider provider) {
			if (AccessRules.checkAccess(player, context, gridPos)) {
				player.openMenu(provider);
			}
			return InteractionResult.SUCCESS;
		}
		// Main vide seulement : avec un objet, le clic reste à l'objet (poser un bloc contre un propulseur, comme avant).
		if (blockEntity instanceof SEBlockEntity && player instanceof ServerPlayer serverPlayer && player.getMainHandItem().isEmpty()) {
			BlockConfigService.open(serverPlayer, context, gridPos);
			return InteractionResult.SUCCESS;
		}
		return InteractionResult.PASS;
	}

	/**
	 * Clic accroupi à main vide : écran générique de configuration du bloc (P9, lot S). À appeler en tête des
	 * {@code useInGrid} redéfinis dont l'accroupissement est libre (et de {@code ControlSeat#use}, partagé par les postes) ; vrai
	 * si le clic est pris (refus de droit compris).
	 */
	public static boolean openConfigOnSneak(GridContext context, BlockPos gridPos, Player player) {
		if (!player.isSecondaryUseActive() || !(player instanceof ServerPlayer serverPlayer)
			|| !(context.getBlockEntity(gridPos) instanceof SEBlockEntity)) {
			return false;
		}
		BlockConfigService.open(serverPlayer, context, gridPos);
		return true;
	}

	/** Pose par un joueur dans le monde (objet, ou squelette posé par l'outil de construction) : il en devient le poseur (P9, lot S). */
	@Override
	public void setPlacedBy(Level level, BlockPos pos, BlockState state, @Nullable LivingEntity by, ItemStack itemStack) {
		super.setPlacedBy(level, pos, state, by, itemStack);
		// Le faux joueur par défaut de Fabric (bloc sans propriétaire qui pose : soudeuse sur une projection) ne devient
		// propriétaire de rien (revue finale, I4) ; le faux joueur d'un autre mod non plus (audit du 2026-12-05, 2.B2,
		// docs/OWNERSHIP.md §1 : bloc public) : seuls un vrai joueur et l'agent d'une grille du mod qui a un propriétaire.
		if (!level.isClientSide() && by instanceof Player player && GridAgent.mayOwnPlaced(player)
			&& level.getBlockEntity(pos) instanceof SEBlockEntity blockEntity && !blockEntity.isHosted()) {
			// Nom gardé pour l'équipe d'un poseur hors ligne ; pas celui d'un faux joueur (agent de grille : « [Grille …] »).
			blockEntity.setPlacer(player.getUUID(), player instanceof FakePlayer ? null : player.getScoreboardName());
		}
	}

	@Override
	protected boolean triggerEvent(BlockState state, Level level, BlockPos pos, int b0, int b1) {
		super.triggerEvent(state, level, pos, b0, b1);
		BlockEntity blockEntity = level.getBlockEntity(pos);
		return blockEntity != null && blockEntity.triggerEvent(b0, b1);
	}

	@Override
	protected @Nullable MenuProvider getMenuProvider(BlockState state, Level level, BlockPos pos) {
		return level.getBlockEntity(pos) instanceof MenuProvider provider ? provider : null;
	}
}
