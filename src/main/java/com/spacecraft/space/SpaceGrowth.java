package com.spacecraft.space;

import com.spacecraft.pressure.Airtightness;
import com.spacecraft.pressure.PressureService;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.BonemealableBlock;
import net.minecraft.world.level.block.CactusBlock;
import net.minecraft.world.level.block.ChorusFlowerBlock;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.NetherWartBlock;
import net.minecraft.world.level.block.NyliumBlock;
import net.minecraft.world.level.block.SpreadingSnowyBlock;
import net.minecraft.world.level.block.SugarCaneBlock;
import net.minecraft.world.level.block.VineBlock;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Cultures de l'espace : dans une tranche ({@link SpaceRules#isSpaceLike}), une plante ne pousse, ni d'elle-même ni par la
 * poudre d'os, que dans une <b>pièce du monde respirable</b> ({@link PressureService#breathableRoomAt} : étanche, O2 à 50 % ou
 * plus, comme pour respirer). Une pièce inconnue, en attente, qui fuit ou trop vide ne compte pas. Hors de l'espace, rien ne
 * change ; à bord d'un vaisseau non plus (ses blocs ne reçoivent pas de tic aléatoire). La plante garde son stade quand la
 * pièce se vide : elle ne meurt pas, sa croissance reprend avec l'air.
 *
 * <ul>
 *   <li>Mixin C20 ({@code BlockStateBase#randomTick}) : {@link #blocksRandomTick}.</li>
 *   <li>Mixin C21a ({@code BoneMealItem#growCrop}) : {@link #refusesBoneMeal} ; C21b ({@code growWaterPlant}) :
 *       {@link #refusesWaterPlant} ; C21c ({@code useOn}) : {@link #explainRefusedBoneMeal}, message au joueur.</li>
 * </ul>
 *
 * <p>Sans état mutable. {@link #isGrowthBlock} et {@link #airSource} ne lisent ni le monde ni les pièces (testés en JUnit).
 */
public final class SpaceGrowth {
	/** Message de la barre d'action quand la poudre d'os est refusée faute d'air (C21c). */
	public static final String NO_AIR_MESSAGE = "message.spacecraft.space.no_air_to_grow";
	/** Message de la barre d'action quand la poudre d'os est refusée à une plante sous l'eau, même dans une pièce (C21c). */
	public static final String UNDERWATER_MESSAGE = "message.spacecraft.space.no_growth_underwater";

	/** Où une plante prend son air ({@link #airSource}). */
	public enum AirSource {
		/** Nulle part : l'état porte un fluide (plante noyée ou aquatique ; l'eau est une paroi, jamais dans une pièce). */
		NONE,
		/** Sa propre case (plante sans collision pleine : cultures, pousses, tiges…). */
		OWN_CELL,
		/**
		 * La case au-dessus ou celle du dessous, l'une des deux suffit : bloc-paroi qui pousse vers le haut (fleur de chorus, herbe
		 * qui reçoit la poudre d'os) ou vers le bas (terre racinée, feuilles de palétuvier tenues pour étanches par un datapack).
		 */
		ABOVE_OR_BELOW
	}

	/**
	 * Une classe de bloc est-elle une plante qui pousse ? En cache par classe : C20 est un chemin chaud (chaque tic aléatoire de
	 * bloc d'une tranche).
	 */
	private static final ClassValue<Boolean> GROWTH = new ClassValue<>() {
		@Override
		protected Boolean computeValue(Class<?> type) {
			if (BonemealableBlock.class.isAssignableFrom(type)) {
				// Feuilles (palétuvier compris : ses propagules), herbe et mycélium qui se propagent, nylium : leurs tics
				// aléatoires (dépérissement, propagation) restent vanilla.
				return !LeavesBlock.class.isAssignableFrom(type) && !SpreadingSnowyBlock.class.isAssignableFrom(type)
					&& !NyliumBlock.class.isAssignableFrom(type);
			}
			return SugarCaneBlock.class.isAssignableFrom(type) || CactusBlock.class.isAssignableFrom(type)
				|| NetherWartBlock.class.isAssignableFrom(type) || VineBlock.class.isAssignableFrom(type)
				|| ChorusFlowerBlock.class.isAssignableFrom(type);
		}
	};

	private SpaceGrowth() {
	}

	/**
	 * Plante qui pousse : un {@link BonemealableBlock} qui n'est ni des feuilles, ni de l'herbe ou du mycélium qui se
	 * propagent, ni du nylium ; ou une canne à sucre, un cactus, une verrue du Nether, une liane, une fleur de chorus (plantes
	 * vanilla qui poussent sans accepter la poudre d'os). Les plantes des mods qui héritent de ces classes sont couvertes.
	 */
	public static boolean isGrowthBlock(Block block) {
		return GROWTH.get(block.getClass());
	}

	/**
	 * Où la plante de cet état prend son air : nulle part si l'état porte un fluide, la case au-dessus ou celle du dessous si
	 * l'état est une paroi (une paroi n'est dans aucune pièce), sinon sa propre case. Fonction pure de l'état.
	 */
	public static AirSource airSource(BlockState state) {
		if (!state.getFluidState().isEmpty()) {
			return AirSource.NONE;
		}
		return Airtightness.profile(state).wall() ? AirSource.ABOVE_OR_BELOW : AirSource.OWN_CELL;
	}

	/**
	 * C20 : le tic aléatoire de ce bloc est-il refusé ? Une plante d'une tranche sans air. Garde : niveau de l'espace d'abord
	 * (une lecture de table), puis la classe du bloc (en cache), puis la pièce.
	 */
	public static boolean blocksRandomTick(ServerLevel level, BlockPos pos, BlockState state) {
		return SpaceRules.isSpaceLike(level) && isGrowthBlock(state.getBlock()) && !hasAir(level, pos, state);
	}

	/** C21a : la poudre d'os sur cette case est-elle refusée (et non consommée) ? Dans une tranche, sans air. */
	public static boolean refusesBoneMeal(ServerLevel level, BlockPos pos) {
		return SpaceRules.isSpaceLike(level) && !hasAir(level, pos, level.getBlockState(pos));
	}

	/** C21b : herbes et coraux sous l'eau, jamais dans l'espace (l'eau est une paroi, aucune pièce ne la contient). */
	public static boolean refusesWaterPlant(Level level) {
		return level instanceof ServerLevel && SpaceRules.isSpaceLike(level);
	}

	/**
	 * C21c : le joueur clique avec de la poudre d'os ; si elle va être refusée faute d'air, alors que vanilla l'aurait
	 * utilisée, un message s'affiche dans sa barre d'action. On suit {@code BoneMealItem#useOn} : cible qui accepte la poudre
	 * d'os ({@code growCrop}, refusée par C21a), sinon face pleine contre une source d'eau ({@code growWaterPlant}, refusée par
	 * C21b). Seulement pour le joueur : ni distributeur ni villageois (ils appellent {@code growCrop} sans passer par ici).
	 */
	public static void explainRefusedBoneMeal(ServerLevel level, Player player, BlockPos pos, Direction face) {
		if (!SpaceRules.isSpaceLike(level)) {
			return;
		}
		BlockState state = level.getBlockState(pos);
		if (state.getBlock() instanceof BonemealableBlock block && block.isValidBonemealTarget(level, pos, state)) {
			if (!hasAir(level, pos, state)) {
				// Une plante sous l'eau ne pousse jamais dans l'espace, même dans une pièce : un message à part.
				player.sendOverlayMessage(Component.translatable(airSource(state) == AirSource.NONE ? UNDERWATER_MESSAGE : NO_AIR_MESSAGE));
			}
			return;
		}
		BlockPos relative = pos.relative(face);
		if (state.isFaceSturdy(level, pos, face) && level.getBlockState(relative).is(Blocks.WATER) && level.getFluidState(relative).isFull()) {
			player.sendOverlayMessage(Component.translatable(UNDERWATER_MESSAGE));
		}
	}

	/** La plante de cet état, à cette case, a-t-elle de l'air ({@link #airSource} dans une pièce du monde respirable) ? */
	static boolean hasAir(ServerLevel level, BlockPos pos, BlockState state) {
		return switch (airSource(state)) {
			case NONE -> false;
			case OWN_CELL -> PressureService.breathableRoomAt(level, pos);
			case ABOVE_OR_BELOW -> PressureService.breathableRoomAt(level, pos.above()) || PressureService.breathableRoomAt(level, pos.below());
		};
	}
}
