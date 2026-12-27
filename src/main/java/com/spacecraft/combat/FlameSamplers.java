package com.spacecraft.combat;

import com.spacecraft.content.block.Constructible;
import com.spacecraft.forcefield.ForceFieldBlock;
import com.spacecraft.grid.construction.MultiCellBlock;
import com.spacecraft.ship.interact.ShipBlockGetter;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.ship.thrust.FlameRays;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.util.Mth;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.jspecify.annotations.Nullable;

/**
 * Échantillonneurs des rayons de flamme ({@link FlameRays.Sampler}, THRUSTER_DAMAGE_DESIGN §3.2) : les règles
 * {@code EMPTY}/{@code BURN}/{@code HIT}/{@code STOP} d'une case, une seule fois, communes aux dégâts (serveur,
 * {@link ThrusterFlames}) et à l'occultation de la flamme dessinée (client, lot F, D14). Aucun dégât ici : on classe des cases.
 *
 * <ul>
 *   <li>{@link #classify} : classement d'un état non vide (bloc immunisé, fluide, forme de collision touchée ou manquée) ;</li>
 *   <li>{@link ShipSampler} : cases d'un vaisseau dans son repère local (stockage, dans ses bornes seulement) ;</li>
 *   <li>{@link WorldSampler} : cases du monde (chunks déjà chargés seulement, jamais de chargement : un chunk absent arrête le rayon).</li>
 * </ul>
 * Chaque lecture de case passe par un {@link Budget} : épuisé, la case vaut {@code STOP} et l'appelant rejette l'évaluation.
 */
public final class FlameSamplers {
	/** Part du segment où {@link VoxelShape#clip} essaie d'abord le point de départ (« à l'intérieur de la forme ? »). */
	private static final double CLIP_PROBE = 0.001;

	private FlameSamplers() {
	}

	/** Budget de lectures de case d'un échantillonneur. */
	@FunctionalInterface
	public interface Budget {
		/** Sans limite (tests). */
		Budget UNLIMITED = () -> true;

		/** Une lecture de case de plus ; faux si le budget est épuisé (la case vaut alors {@code STOP}). */
		boolean spend();
	}

	/**
	 * Classement d'un état non vide (règles {@code BURN}/{@code HIT}/{@code STOP}, §3.2) : bloc vanilla immunisé
	 * ({@link VanillaBlockDamage#immune}) : {@code STOP} ; sans forme de collision : {@code STOP} s'il porte un fluide, {@code BURN}
	 * sinon ; forme touchée par le segment ({@code shape.clip}, comme {@code WorldClip}) : {@code HIT} au point de contact ; forme
	 * manquée (le rayon passe au-dessus d'une dalle, entre deux barreaux) : {@code EMPTY}.
	 *
	 * <p>Forme pleine ({@link Shapes#block}, la plupart des blocs) : toujours touchée, sans {@code clip} (une liste de boîtes et
	 * quatre objets par appel, le tiers du coût des rayons contre un mur de pierre). Le contact est celui que donnerait
	 * {@link VoxelShape#clip} : son point d'essai (1/1000 du segment depuis son début) s'il est dans la case, sinon l'entrée du rayon
	 * dans la case, que {@link FlameRays} compte faute de point donné. Seul écart : un rayon parti de l'intérieur du bloc et qui en
	 * sort avant ce point d'essai, que {@code clip} laisserait passer, s'arrête ici.
	 */
	public static FlameRays.Sample classify(BlockState state, BlockGetter getter, BlockPos pos, FlameRays.Segment segment) {
		if (ForceFieldBlock.is(state)) {
			// Le voile d'un champ de force laisse tout passer, flammes comprises.
			return FlameRays.Sample.EMPTY;
		}
		if (!Constructible.is(state) && VanillaBlockDamage.immune(state, getter, pos)) {
			return FlameRays.Sample.STOP;
		}
		VoxelShape shape = state.getCollisionShape(EmptyBlockGetter.INSTANCE, pos);
		if (shape.isEmpty()) {
			return state.getFluidState().isEmpty() ? FlameRays.Sample.BURN : FlameRays.Sample.STOP;
		}
		if (shape == Shapes.block()) {
			double x = segment.x0() + CLIP_PROBE * (segment.x1() - segment.x0());
			double y = segment.y0() + CLIP_PROBE * (segment.y1() - segment.y0());
			double z = segment.z0() + CLIP_PROBE * (segment.z1() - segment.z0());
			if (Mth.floor(x) == pos.getX() && Mth.floor(y) == pos.getY() && Mth.floor(z) == pos.getZ()) {
				segment.hitAt(x, y, z);
			}
			return FlameRays.Sample.HIT;
		}
		BlockHitResult hit = shape.clip(segment.from(), segment.to(), pos);
		if (hit == null) {
			return FlameRays.Sample.EMPTY;
		}
		segment.hitAt(hit.getLocation());
		return FlameRays.Sample.HIT;
	}

	/**
	 * Cases d'un vaisseau (porteur ou autre), dans son repère local : lecture du stockage, dans ses bornes seulement (hors bornes : air,
	 * sans lecture ni dépense). Réutilisable d'un vaisseau à l'autre ({@link #reset}).
	 */
	public static final class ShipSampler implements FlameRays.Sampler {
		private final Budget budget;
		private final BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
		private @Nullable ShipBlockStorage storage;
		private @Nullable BoundingBox bounds;
		private @Nullable ShipBlockGetter getter;
		private BlockState last = Blocks.AIR.defaultBlockState();

		public ShipSampler(Budget budget) {
			this.budget = budget;
		}

		public ShipSampler(Budget budget, ShipBlockStorage storage) {
			this(budget);
			reset(storage);
		}

		/** Lit désormais {@code storage} (bornes relues ; lecteur vanilla recréé seulement si le stockage a changé). */
		public ShipSampler reset(ShipBlockStorage storage) {
			if (storage != this.storage || getter == null) {
				this.storage = storage;
				this.getter = new ShipBlockGetter(storage);
			}
			this.bounds = storage.bounds();
			this.last = Blocks.AIR.defaultBlockState();
			return this;
		}

		/** Oublie le stockage (aucune référence gardée) ; à {@link #reset} avant tout nouvel usage. */
		public void release() {
			storage = null;
			getter = null;
			bounds = null;
			last = Blocks.AIR.defaultBlockState();
		}

		@Override
		public FlameRays.Sample classify(int x, int y, int z, FlameRays.Segment segment) {
			ShipBlockStorage blocks = storage;
			BoundingBox box = bounds;
			if (blocks == null || getter == null || box == null || x < box.minX() || x > box.maxX() || y < box.minY() || y > box.maxY()
				|| z < box.minZ() || z > box.maxZ()) {
				last = Blocks.AIR.defaultBlockState();
				return FlameRays.Sample.EMPTY;
			}
			if (!budget.spend()) {
				return FlameRays.Sample.STOP;
			}
			BlockState block = blocks.getBlockState(x, y, z);
			last = block;
			if (block.isAir()) {
				return FlameRays.Sample.EMPTY;
			}
			return FlameSamplers.classify(block, getter, cursor.set(x, y, z), segment);
		}

		@Override
		public long owner(int x, int y, int z) {
			ShipBlockStorage blocks = storage;
			if (blocks != null && last.getBlock() instanceof MultiCellBlock) {
				return MultiCellBlock.owner(new BlockPos(x, y, z), last, blocks::getBlockState).asLong();
			}
			return BlockPos.asLong(x, y, z);
		}
	}

	/**
	 * Cases du monde (logique de {@code WorldClip#visit}), serveur comme client ({@code getChunkSource().getChunkNow}) : hors de la
	 * hauteur du monde, air ; chunk non chargé (jamais de chargement) : {@code STOP}, ou air pour le dessin côté client
	 * ({@code unknownEmpty} : une flamme au bord des chunks reçus, ou de la distance de vue, n'est pas coupée net ; les dégâts du
	 * serveur gardent {@code STOP}). Dernier chunk lu gardé (les cases voisines sont presque toujours dans le même), oublié à chaque
	 * {@link #reset}.
	 */
	public static final class WorldSampler implements FlameRays.Sampler {
		private final Budget budget;
		private final boolean unknownEmpty;
		private final BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
		private @Nullable Level level;
		private int chunkX;
		private int chunkZ;
		private @Nullable LevelChunk chunk;
		private BlockState last = Blocks.AIR.defaultBlockState();

		/** Chunk non chargé : {@code STOP} (dégâts du serveur). */
		public WorldSampler(Budget budget, @Nullable Level level) {
			this(budget, level, false);
		}

		/** {@code unknownEmpty} : chunk non chargé vu comme de l'air (dessin côté client seulement), sinon {@code STOP}. */
		public WorldSampler(Budget budget, @Nullable Level level, boolean unknownEmpty) {
			this.budget = budget;
			this.unknownEmpty = unknownEmpty;
			this.level = level;
			reset();
		}

		/** Oublie le dernier chunk lu (à chaque bouche : les blocs ont pu changer depuis). */
		public void reset() {
			chunkX = Integer.MIN_VALUE;
			chunkZ = Integer.MIN_VALUE;
			chunk = null;
			last = Blocks.AIR.defaultBlockState();
		}

		/** Lit désormais {@code level} (null : plus aucune référence gardée, toute case vaut {@code STOP}). */
		public void reset(@Nullable Level level) {
			this.level = level;
			reset();
		}

		private @Nullable LevelChunk chunk(Level at, int x, int z) {
			if (x != chunkX || z != chunkZ) {
				chunkX = x;
				chunkZ = z;
				chunk = at.getChunkSource().getChunkNow(x, z);
			}
			return chunk;
		}

		/** État d'une case d'un chunk déjà chargé, air sinon (cases d'un bloc à empreinte, sans charger de chunk). */
		private BlockState stateNow(BlockPos pos) {
			Level at = level;
			LevelChunk loaded = at == null ? null : chunk(at, SectionPos.blockToSectionCoord(pos.getX()), SectionPos.blockToSectionCoord(pos.getZ()));
			return loaded == null ? Blocks.AIR.defaultBlockState() : loaded.getBlockState(pos);
		}

		@Override
		public FlameRays.Sample classify(int x, int y, int z, FlameRays.Segment segment) {
			Level at = level;
			if (at == null) {
				last = Blocks.AIR.defaultBlockState();
				return FlameRays.Sample.STOP;
			}
			if (y < at.getMinY() || y > at.getMaxY()) {
				last = Blocks.AIR.defaultBlockState();
				return FlameRays.Sample.EMPTY;
			}
			if (!budget.spend()) {
				return FlameRays.Sample.STOP;
			}
			LevelChunk loaded = chunk(at, SectionPos.blockToSectionCoord(x), SectionPos.blockToSectionCoord(z));
			if (loaded == null) {
				if (unknownEmpty) {
					last = Blocks.AIR.defaultBlockState();
					return FlameRays.Sample.EMPTY;
				}
				return FlameRays.Sample.STOP;
			}
			cursor.set(x, y, z);
			BlockState block = loaded.getBlockState(cursor);
			last = block;
			if (block.isAir()) {
				return FlameRays.Sample.EMPTY;
			}
			return FlameSamplers.classify(block, at, cursor, segment);
		}

		@Override
		public long owner(int x, int y, int z) {
			if (last.getBlock() instanceof MultiCellBlock) {
				return MultiCellBlock.owner(new BlockPos(x, y, z), last, this::stateNow).asLong();
			}
			return BlockPos.asLong(x, y, z);
		}
	}
}
