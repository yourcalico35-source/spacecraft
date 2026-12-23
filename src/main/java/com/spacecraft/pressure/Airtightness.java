package com.spacecraft.pressure;

import com.spacecraft.grid.construction.BuildStage;
import java.util.Arrays;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.jspecify.annotations.Nullable;

/**
 * Règles d'étanchéité par face (P7_DESIGN §3.2), dans cet ordre :
 * <ol>
 *   <li>air : profil vide ;</li>
 *   <li>palier P4 non opérationnel (squelette, partiel) : profil vide, un bloc en construction est un trou ;</li>
 *   <li>tag {@code spacecraft:not_airtight} : vide ; tag {@code spacecraft:airtight} : paroi ;</li>
 *   <li>{@link AirtightBlock} : masque déclaré par le bloc ;</li>
 *   <li>fluide sans collision (eau, lave, colonne de bulles, algues) : paroi, une base sous l'eau garde sa poche d'air ;</li>
 *   <li>forme de <b>collision</b> : pleine, paroi ; sinon une face pleine est étanche et une face partielle est gardée pour
 *       le test d'union. La forme d'occlusion ne convient pas : elle est vide pour les portes vanilla ({@code noOcclusion})
 *       et pour nos squelettes.</li>
 * </ol>
 *
 * <p>Profils en cache par état ({@code Block.BLOCK_STATE_REGISTRY}), remplis à la demande et vidés quand les tags sont
 * rechargés ({@link #invalidate()}). Le passage entre deux cases est fermé si l'une des deux faces est étanche, ou si
 * l'union des deux demi-faces partielles couvre la face ({@code Shapes#faceShapeOccludes}, le test de la lumière) : une
 * dalle basse contre une dalle haute ferme, deux dalles basses laissent passer.
 *
 * <p>Utilisé sur les threads serveur (intégré ou dédié de test, dans la même JVM) : les écritures du cache sont des
 * écritures de références, au pire refaites ; l'internement passe par une table concurrente, donc un même profil n'a
 * qu'une instance.
 */
public final class Airtightness {
	private static final Direction[] DIRECTIONS = Direction.values();
	/** Taille au-delà de laquelle le cache du test d'union est vidé (il ne contient que des paires de formes partielles). */
	private static final int UNION_CACHE_LIMIT = 4096;

	/**
	 * Lectures des tags et du palier. Les registres sont gelés en JUnit (nos blocs n'y sont pas, les tags ne sont pas
	 * chargés) : les tests passent leurs propres prédicats.
	 */
	public interface Overrides {
		boolean airtightTag(BlockState state);

		boolean notAirtightTag(BlockState state);

		/** Palier de construction qui laisse passer l'air : squelette ou partiel (P4). */
		boolean openStage(BlockState state);
	}

	/** Tags du jeu et palier lu dans l'état de bloc. */
	public static final Overrides DEFAULT = new Overrides() {
		@Override
		public boolean airtightTag(BlockState state) {
			return state.is(PressureTags.AIRTIGHT);
		}

		@Override
		public boolean notAirtightTag(BlockState state) {
			return state.is(PressureTags.NOT_AIRTIGHT);
		}

		@Override
		public boolean openStage(BlockState state) {
			return BuildStage.isConstructible(state) && !BuildStage.isOperational(state);
		}
	};

	private static volatile AirtightProfile[] cache = new AirtightProfile[0];
	private static final Map<AirtightProfile.Key, AirtightProfile> INTERNED = new ConcurrentHashMap<>();
	private static final Map<ShapePair, Boolean> UNION = new ConcurrentHashMap<>();

	private record ShapePair(VoxelShape first, VoxelShape second) {
	}

	private Airtightness() {
	}

	/** Profil canonique de l'état (en cache). */
	public static AirtightProfile profile(BlockState state) {
		int id = Block.BLOCK_STATE_REGISTRY.getId(state);
		AirtightProfile[] table = cache;
		if (id >= 0 && id < table.length) {
			AirtightProfile cached = table[id];
			if (cached != null) {
				return cached;
			}
		}
		AirtightProfile profile = profile(state, DEFAULT);
		if (id >= 0) {
			if (id >= table.length) {
				table = Arrays.copyOf(table, Math.max(Block.BLOCK_STATE_REGISTRY.size(), id + 1));
				cache = table;
			}
			table[id] = profile;
		}
		return profile;
	}

	/** Profil canonique calculé avec les prédicats donnés (sans cache par état). */
	public static AirtightProfile profile(BlockState state, Overrides overrides) {
		if (state.isAir() || overrides.openStage(state) || overrides.notAirtightTag(state)) {
			return AirtightProfile.EMPTY;
		}
		if (overrides.airtightTag(state)) {
			return AirtightProfile.WALL;
		}
		if (state.getBlock() instanceof AirtightBlock block) {
			return intern(block.airtightFaces(state) & AirtightProfile.ALL_FACES, null);
		}
		VoxelShape collision;
		try {
			collision = state.getCollisionShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO);
		} catch (RuntimeException e) {
			// Forme illisible sans monde (bloc d'un autre mod) : prudence, le bloc laisse passer l'air. Jamais d'exception
			// ici : ce calcul part du mixin M11, au milieu d'une écriture de bloc.
			return state.getFluidState().isEmpty() ? AirtightProfile.EMPTY : AirtightProfile.WALL;
		}
		if (collision.isEmpty()) {
			return state.getFluidState().isEmpty() ? AirtightProfile.EMPTY : AirtightProfile.WALL;
		}
		if (state.isCollisionShapeFullBlock(EmptyBlockGetter.INSTANCE, BlockPos.ZERO)) {
			return AirtightProfile.WALL;
		}
		if (state.getBlock().hasDynamicShape()) {
			// Forme qui dépend de la block entity (piston en mouvement, boîte de Shulker…) : seule une forme pleine compte,
			// une forme partielle lue sans monde n'est pas sûre ; le bloc laisse passer l'air.
			return AirtightProfile.EMPTY;
		}
		int mask = 0;
		VoxelShape[] faces = null;
		for (Direction direction : DIRECTIONS) {
			if (Block.isFaceFull(collision, direction)) {
				mask |= 1 << direction.get3DDataValue();
				continue;
			}
			VoxelShape face = collision.getFaceShape(direction);
			if (!face.isEmpty()) {
				if (faces == null) {
					faces = new VoxelShape[DIRECTIONS.length];
				}
				faces[direction.get3DDataValue()] = face;
			}
		}
		return intern(mask, faces);
	}

	/** Instance unique du profil (masque, formes de face partielles). */
	static AirtightProfile intern(int mask, VoxelShape @Nullable [] faces) {
		if (mask == AirtightProfile.ALL_FACES) {
			return AirtightProfile.WALL;
		}
		if (mask == 0 && faces == null) {
			return AirtightProfile.EMPTY;
		}
		return INTERNED.computeIfAbsent(AirtightProfile.Key.of(mask, faces), key -> new AirtightProfile(mask, faces));
	}

	/**
	 * Le passage de la case de profil {@code from} vers sa voisine de profil {@code to}, dans la direction {@code direction},
	 * est-il fermé ?
	 */
	public static boolean passageClosed(AirtightProfile from, Direction direction, AirtightProfile to) {
		if (from.sealed(direction) || to.sealed(direction.getOpposite())) {
			return true;
		}
		VoxelShape first = from.partialFace(direction);
		if (first == null) {
			return false;
		}
		VoxelShape second = to.partialFace(direction.getOpposite());
		return second != null && unionCovers(first, second);
	}

	/** Les deux demi-faces partielles couvrent-elles ensemble toute la face ? (en cache par paire de formes) */
	private static boolean unionCovers(VoxelShape first, VoxelShape second) {
		ShapePair key = new ShapePair(first, second);
		Boolean cached = UNION.get(key);
		if (cached != null) {
			return cached;
		}
		boolean covers = Shapes.faceShapeOccludes(first, second);
		if (UNION.size() >= UNION_CACHE_LIMIT) {
			UNION.clear();
		}
		UNION.put(key, covers);
		return covers;
	}

	/** Tags rechargés : les profils sont recalculés à la demande (les pièces sont marquées sales par l'appelant). */
	public static void invalidate() {
		cache = new AirtightProfile[0];
	}
}
