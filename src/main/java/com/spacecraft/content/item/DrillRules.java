package com.spacecraft.content.item;

import com.spacecraft.SpaceCraft;
import com.spacecraft.content.block.Constructible;
import com.spacecraft.grid.GridMembership;
import com.spacecraft.grid.staticgrid.StationBlocks;
import it.unimi.dsi.fastutil.longs.Long2ByteOpenHashMap;
import java.util.Objects;
import java.util.function.Function;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.TagKey;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.BubbleColumnBlock;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.GameMasterBlock;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.piston.PistonBaseBlock;
import net.minecraft.world.level.block.piston.PistonHeadBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BedPart;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.ChestType;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.chunk.LevelChunk;
import org.jspecify.annotations.Nullable;

/**
 * Règle unique des deux foreuses, à main ({@link HandDrill}) et de vaisseau ({@code ShipDrill}), décidée le 2026-12-16 : elles
 * minent tout, avec le butin d'une pioche en diamant (pelle pour les blocs à pelle), et n'épargnent que :
 * <ul>
 *   <li>les blocs incassables et les fluides : air, eau, lave, colonne de bulles, blocs d'opérateur ({@link GameMasterBlock}),
 *       tag {@link #DRILL_IMMUNE} (bedrock, barrière, cadre et portails de l'End, ardoise renforcée, lumière, vide de
 *       structure…), dureté négative (portail du Nether) ;</li>
 *   <li>les blocs de vaisseau et de station : tout bloc de grille du mod ({@link Constructible}, où qu'il soit : seule la
 *       meuleuse les démonte), et un bloc vanilla de construction ({@code #spacecraft:grid_member}) relié à une station
 *       ({@link StationBlocks}) ; les vaisseaux et les stations ancrées n'ont aucun bloc dans les chunks du monde ;</li>
 *   <li>ce que refusent les protections du monde : point d'apparition, mode aventure, bordure ({@link #worldAllows}) et, à la
 *       casse, les mods de protection ({@code PlayerBlockBreakEvents.BEFORE}, demandé par les foreuses).</li>
 * </ul>
 * Un bloc noyé (escalier, coffre d'épave, varech) se fore, et son eau reste ({@code removeBlock} remet le fluide). Il n'y a plus
 * de plafond de dureté : le temps de forage vaut Σ dureté / débit (obsidienne comprise). Les blocs de deux cases vanilla (portes,
 * plantes hautes, lits, piston sorti) se cassent par la case qui porte le butin ({@link #mainCell}) : la case partenaire part par
 * la mise à jour vanilla, sans butin, et un seul objet est rendu. Les cases d'une casse sont lues sans charger de chunk
 * ({@link #footprint}, règle R5) : une case dont le chunk ou l'un de ses huit voisins n'est pas chargé attend
 * ({@link LoadedArea}).
 */
public final class DrillRules {
	/**
	 * Blocs que les foreuses n'abattent jamais, en plus des fluides, des blocs d'opérateur et des blocs de dureté négative :
	 * {@code #minecraft:wither_immune} (bedrock, barrière, cadre, portail et passerelle de l'End, blocs de commande, de structure,
	 * jigsaw, lumière, piston en mouvement, ardoise renforcée, blocs de test) et le vide de structure (dureté 0). Surchargeable
	 * par datapack.
	 */
	public static final TagKey<Block> DRILL_IMMUNE = TagKey.create(Registries.BLOCK, SpaceCraft.id("drill_immune"));

	private DrillRules() {
	}

	/**
	 * Le bloc lui-même se fore-t-il ? Ni air, ni fluide ({@link LiquidBlock}, {@link BubbleColumnBlock} ; un bloc noyé se fore),
	 * ni bloc de grille du mod ({@link Constructible}), ni bloc d'opérateur, ni {@link #DRILL_IMMUNE}, dureté positive ou nulle.
	 * Ne dépend que de l'état : lu au client comme au serveur ({@link HandDrill#onUseBlock}). Tests du moins cher au plus cher.
	 */
	public static boolean drillableState(BlockGetter level, BlockPos pos, BlockState state) {
		if (state.isAir()) {
			return false;
		}
		Block block = state.getBlock();
		if (block instanceof LiquidBlock || block instanceof BubbleColumnBlock || block instanceof Constructible || block instanceof GameMasterBlock
			|| state.is(DRILL_IMMUNE)) {
			return false;
		}
		return state.getDestroySpeed(level, pos) >= 0.0F;
	}

	/**
	 * Bloc forable par cet agent (joueur, ou faux joueur du propriétaire d'une foreuse de vaisseau) à cette position :
	 * {@link #drillableState}, puis {@link #worldAllows}. L'accord des mods de protection est demandé à la casse.
	 */
	public static boolean isDrillable(ServerLevel level, ServerPlayer agent, BlockPos pos, BlockState state) {
		return drillableState(level, pos, state) && worldAllows(level, agent, pos, state);
	}

	/**
	 * Partie « monde » de {@link #isDrillable}, pour un état déjà reconnu forable par {@link #drillableState} : ce n'est pas un bloc
	 * de station (bloc vanilla de construction relié à une grille statique : la lecture de l'index ne se fait que pour un membre de
	 * grille), et l'agent a le droit d'agir ici (point d'apparition, mode aventure, bordure du monde). Séparée pour que la
	 * foreuse de vaisseau ne demande son faux joueur que pour un état forable.
	 */
	public static boolean worldAllows(ServerLevel level, ServerPlayer agent, BlockPos pos, BlockState state) {
		if (state.is(GridMembership.GRID_MEMBER) && StationBlocks.isStationBlock(level, pos)) {
			return false;
		}
		return level.mayInteract(agent, pos) && !agent.blockActionRestricted(level, pos, agent.gameMode()) && level.getWorldBorder().isWithinBounds(pos);
	}

	/**
	 * Outil virtuel du butin, sans enchantement : pelle en diamant pour un bloc à pelle qui n'est pas aussi à pioche, sinon pioche
	 * en diamant (blocs à hache, houe ou cisailles compris : bûches, planches et laine donnent le bloc, le verre et les feuilles
	 * presque rien, comme à la pioche).
	 */
	public static ItemStack virtualTool(BlockState state) {
		return new ItemStack(state.is(BlockTags.MINEABLE_WITH_SHOVEL) && !state.is(BlockTags.MINEABLE_WITH_PICKAXE) ? Items.DIAMOND_SHOVEL
			: Items.DIAMOND_PICKAXE);
	}

	/**
	 * Case qui porte le butin d'un bloc vanilla de deux cases, celle que les foreuses cassent : moitié basse d'une porte, d'une
	 * plante haute, d'une petite feuille tombante ou d'une plante-amphore ({@code half}) ; tête d'un lit ; socle d'un piston sorti
	 * pour sa tête. Une demi-case orpheline (partenaire absente ou d'un autre bloc), comme tout bloc d'une case, est sa propre case
	 * principale.
	 */
	public static BlockPos mainCell(BlockState state, BlockPos pos, Function<BlockPos, BlockState> getter) {
		if (state.hasProperty(BlockStateProperties.DOUBLE_BLOCK_HALF)) {
			if (state.getValue(BlockStateProperties.DOUBLE_BLOCK_HALF) == DoubleBlockHalf.UPPER) {
				BlockPos below = pos.below();
				BlockState other = getter.apply(below);
				if (other.is(state.getBlock()) && other.hasProperty(BlockStateProperties.DOUBLE_BLOCK_HALF)
					&& other.getValue(BlockStateProperties.DOUBLE_BLOCK_HALF) == DoubleBlockHalf.LOWER) {
					return below;
				}
			}
			return pos;
		}
		if (state.getBlock() instanceof BedBlock && state.hasProperty(BedBlock.PART)) {
			if (state.getValue(BedBlock.PART) == BedPart.FOOT) {
				BlockPos head = pos.relative(state.getValue(BedBlock.FACING));
				BlockState other = getter.apply(head);
				if (other.is(state.getBlock()) && other.getValue(BedBlock.PART) == BedPart.HEAD) {
					return head;
				}
			}
			return pos;
		}
		if (state.getBlock() instanceof PistonHeadBlock) {
			Direction facing = state.getValue(PistonHeadBlock.FACING);
			BlockPos base = pos.relative(facing.getOpposite());
			BlockState other = getter.apply(base);
			if (other.getBlock() instanceof PistonBaseBlock && other.getValue(PistonBaseBlock.EXTENDED) && other.getValue(PistonBaseBlock.FACING) == facing) {
				return base;
			}
		}
		return pos;
	}

	/**
	 * Le bloc couvre-t-il plus d'une case pour une casse ? Bloc de deux cases ({@link #mainCell} : porte, plante haute, lit, tête de
	 * piston, piston sorti) ou moitié d'un coffre double : sa casse lit et modifie une case voisine ({@link #footprint}).
	 */
	public static boolean spansCells(BlockState state) {
		Block block = state.getBlock();
		return state.hasProperty(BlockStateProperties.DOUBLE_BLOCK_HALF) || block instanceof BedBlock || block instanceof PistonHeadBlock
			|| block instanceof PistonBaseBlock && state.getValue(PistonBaseBlock.EXTENDED)
			|| block instanceof ChestBlock && state.hasProperty(ChestBlock.TYPE) && state.getValue(ChestBlock.TYPE) != ChestType.SINGLE;
	}

	/**
	 * Cases d'une casse : case qui porte le butin et son état, case partenaire et son état (null pour un bloc d'une case).
	 */
	public record Footprint(BlockPos main, BlockState mainState, @Nullable BlockPos partner, @Nullable BlockState partnerState) {
	}

	/**
	 * Cases d'une casse (règle R5, revues du 2026-12-16 : I2, puis I-a) : case principale ({@link #mainCell}), case partenaire
	 * ({@link #partnerCell}) et, pour la moitié d'un coffre double, l'autre moitié (son propriétaire est lu à la casse, sa forme
	 * change au retrait). Null si l'une d'elles n'a pas tout son voisinage chargé ({@link LoadedArea#around}) : la casse attend
	 * (l'appelant ne mémorise pas ce refus). Les états sont lus par {@code getChunkNow}, jamais hors d'un chunk chargé.
	 */
	public static @Nullable Footprint footprint(LoadedArea area, BlockPos pos, BlockState state) {
		if (!area.around(pos)) {
			return null;
		}
		if (!spansCells(state)) {
			return new Footprint(pos, state, null, null);
		}
		LoadedCells cells = new LoadedCells(area.level());
		BlockPos main = mainCell(state, pos, cells);
		BlockState mainState = main.equals(pos) ? state : cells.apply(main);
		BlockPos partner = partnerCell(mainState, main, cells);
		BlockState partnerState = partner == null ? null : cells.apply(partner);
		if (cells.missed || !area.around(main) || partner != null && !area.around(partner)) {
			return null;
		}
		if (mainState.getBlock() instanceof ChestBlock && mainState.hasProperty(ChestBlock.TYPE) && mainState.getValue(ChestBlock.TYPE) != ChestType.SINGLE
			&& !area.around(main.relative(ChestBlock.getConnectedDirection(mainState)))) {
			return null;
		}
		return new Footprint(main, mainState, partner, partnerState);
	}

	/**
	 * Voisinage chargé des cases d'une casse (règle R5, contre-revue I-a du 2026-12-16) : une case n'est cassée que si son chunk et
	 * ses huit voisins sont chargés (statut FULL, {@code getChunkNow}). Garanti alors : toute case à moins de 16 blocs, en x comme en
	 * z, d'une case cassée est dans un chunk chargé ; ce que vanilla lit au retrait d'un bloc et au vidage d'un conteneur (voisins
	 * directs et leurs formes, case à deux pas à travers un bloc conducteur pour les comparateurs et le signal de redstone, coins)
	 * ne charge donc aucun chunk. Pas garanti : une chaîne de mises à jour qui court sur plus de 16 blocs (fil de redstone, rails
	 * alimentés), comme au bord de la zone chargée en vanilla. Conséquence : une case dans un chunk au bord de la zone chargée
	 * attend. Réponses gardées par chunk le temps d'une utilisation ({@link #reset} à chaque tick de la foreuse).
	 */
	public static final class LoadedArea {
		/** Clé impossible pour un chunk du monde (z = -2³¹). */
		private static final long NONE = Long.MIN_VALUE;
		/** Réponses par chunk : 1 chargé autour, 0 non, -1 inconnu. */
		private final Long2ByteOpenHashMap answers = new Long2ByteOpenHashMap();
		private @Nullable ServerLevel level;
		/** Dernier chunk demandé et sa réponse : les cases d'une zone tombent presque toutes dans le même chunk. */
		private long lastKey = NONE;
		private boolean lastAnswer;

		public LoadedArea() {
			answers.defaultReturnValue((byte) -1);
		}

		public LoadedArea(ServerLevel level) {
			this();
			reset(level);
		}

		/** Nouveau tick (ou autre niveau) : réponses oubliées. */
		public LoadedArea reset(ServerLevel level) {
			this.level = level;
			answers.clear();
			lastKey = NONE;
			return this;
		}

		public ServerLevel level() {
			return Objects.requireNonNull(level, "voisinage sans niveau");
		}

		/** Le chunk de la case et ses huit voisins sont-ils chargés ? */
		public boolean around(BlockPos pos) {
			int chunkX = SectionPos.blockToSectionCoord(pos.getX());
			int chunkZ = SectionPos.blockToSectionCoord(pos.getZ());
			long key = ChunkPos.pack(chunkX, chunkZ);
			if (key == lastKey) {
				return lastAnswer;
			}
			byte known = answers.get(key);
			boolean loaded;
			if (known >= 0) {
				loaded = known == 1;
			} else {
				ServerChunkCache chunks = level().getChunkSource();
				loaded = true;
				for (int dx = -1; dx <= 1 && loaded; dx++) {
					for (int dz = -1; dz <= 1 && loaded; dz++) {
						loaded = chunks.getChunkNow(chunkX + dx, chunkZ + dz) != null;
					}
				}
				answers.put(key, (byte) (loaded ? 1 : 0));
			}
			lastKey = key;
			lastAnswer = loaded;
			return loaded;
		}
	}

	/** Lecture d'états sans charger de chunk : une case d'un chunk non chargé se lit comme du vide, et la lecture est notée manquée. */
	private static final class LoadedCells implements Function<BlockPos, BlockState> {
		private final ServerLevel level;
		boolean missed;

		LoadedCells(ServerLevel level) {
			this.level = level;
		}

		@Override
		public BlockState apply(BlockPos pos) {
			LevelChunk chunk = level.getChunkSource().getChunkNow(SectionPos.blockToSectionCoord(pos.getX()), SectionPos.blockToSectionCoord(pos.getZ()));
			if (chunk == null) {
				missed = true;
				return Blocks.VOID_AIR.defaultBlockState();
			}
			return chunk.getBlockState(pos);
		}
	}

	/**
	 * Case partenaire d'un bloc vanilla de deux cases, ou null : l'autre moitié d'une porte ou d'une plante haute, l'autre partie
	 * d'un lit, la tête d'un piston sorti ou le socle d'une tête de piston (même bloc, parties qui se répondent). Les foreuses
	 * vérifient qu'elle aussi est forable avant de casser la case principale, qui l'emporte.
	 */
	public static @Nullable BlockPos partnerCell(BlockState state, BlockPos pos, Function<BlockPos, BlockState> getter) {
		if (state.hasProperty(BlockStateProperties.DOUBLE_BLOCK_HALF)) {
			DoubleBlockHalf half = state.getValue(BlockStateProperties.DOUBLE_BLOCK_HALF);
			BlockPos other = half == DoubleBlockHalf.LOWER ? pos.above() : pos.below();
			BlockState otherState = getter.apply(other);
			return otherState.is(state.getBlock()) && otherState.hasProperty(BlockStateProperties.DOUBLE_BLOCK_HALF)
				&& otherState.getValue(BlockStateProperties.DOUBLE_BLOCK_HALF) != half ? other : null;
		}
		if (state.getBlock() instanceof BedBlock && state.hasProperty(BedBlock.PART)) {
			BedPart part = state.getValue(BedBlock.PART);
			Direction facing = state.getValue(BedBlock.FACING);
			BlockPos other = pos.relative(part == BedPart.FOOT ? facing : facing.getOpposite());
			BlockState otherState = getter.apply(other);
			return otherState.is(state.getBlock()) && otherState.getValue(BedBlock.PART) != part ? other : null;
		}
		if (state.getBlock() instanceof PistonHeadBlock) {
			Direction facing = state.getValue(PistonHeadBlock.FACING);
			BlockPos base = pos.relative(facing.getOpposite());
			BlockState otherState = getter.apply(base);
			return otherState.getBlock() instanceof PistonBaseBlock && otherState.getValue(PistonBaseBlock.EXTENDED)
				&& otherState.getValue(PistonBaseBlock.FACING) == facing ? base : null;
		}
		if (state.getBlock() instanceof PistonBaseBlock && state.getValue(PistonBaseBlock.EXTENDED)) {
			Direction facing = state.getValue(PistonBaseBlock.FACING);
			BlockPos head = pos.relative(facing);
			BlockState otherState = getter.apply(head);
			return otherState.getBlock() instanceof PistonHeadBlock && otherState.getValue(PistonHeadBlock.FACING) == facing ? head : null;
		}
		return null;
	}
}
