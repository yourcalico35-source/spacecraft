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
import net.minecraft.world.phys.shapes.VoxelShape;
import org.jspecify.annotations.Nullable;

/**
 * Règles d'étanchéité par face (P7_DESIGN §3.2), dans cet ordre :
 * <ol>
 *   <li>air : profil vide ;</li>
 *   <li>palier P4 non opérationnel (squelette, partiel) : profil vide, un bloc en construction est un trou ;</li>
 *   <li>tag {@code spacecraft:not_airtight} : vide ; tag {@code spacecraft:airtight} : paroi ;</li>
 *   <li>{@link AirtightBlock} : masque déclaré par le bloc, et ses demi-faces (formes d'armure et de vitre) ;</li>
 *   <li>fluide sans collision (eau, lave, colonne de bulles, algues) : paroi, une base sous l'eau garde sa poche d'air ;</li>
 *   <li>forme de <b>collision</b> : pleine, paroi ; sinon une face pleine est étanche et une face partielle est gardée pour
 *       le test d'union. La forme d'occlusion ne convient pas : elle est vide pour les portes vanilla ({@code noOcclusion})
 *       et pour nos squelettes.</li>
 * </ol>
 *
 * <p>Profils en cache par état ({@code Block.BLOCK_STATE_REGISTRY}), remplis à la demande et vidés quand les tags sont
 * rechargés ({@link #invalidate()}). Le passage entre deux cases est fermé si l'une des deux faces est étanche, ou si
 * les parties pleines des deux faces, réunies, couvrent toute la face ({@link AirtightFace#closesWith}) : une dalle basse
 * contre une dalle haute ferme, deux dalles basses laissent passer. La règle est la même pour les dalles et escaliers
 * vanilla et pour nos formes, seules ou mêlées.
 *
 * <p>Utilisé sur les threads serveur (intégré ou dédié de test, dans la même JVM) : les écritures du cache sont des
 * écritures de références, au pire refaites ; l'internement passe par une table concurrente, donc un même profil n'a
 * qu'une instance.
 */
public final class Airtightness {
	private static final Direction[] DIRECTIONS = Direction.values();
	/** Taille au-delà de laquelle le cache du test d'union est vidé (il ne contient que des paires de demi-faces). */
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
	private static final Map<FacePair, Boolean> UNION = new ConcurrentHashMap<>();

	private record FacePair(AirtightFace first, AirtightFace second) {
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

	/**
	 * Profil de l'état avec la règle d'avant la 0.4.0, où une forme d'armure ou de vitre ne fermait que par ses faces pleines.
	 * Sert seulement à retrouver le volume d'une pièce dont l'O2 a été écrit avec cette règle ({@link RoomManager#putDeposit(long, double, boolean)}).
	 */
	public static AirtightProfile oldProfile(BlockState state) {
		AirtightProfile profile = profile(state);
		return state.getBlock() instanceof AirtightBlock && !profile.wall() ? intern(profile.sealedMask(), null) : profile;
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
			int declared = block.airtightFaces(state) & AirtightProfile.ALL_FACES;
			AirtightFace[] partial = null;
			for (Direction direction : DIRECTIONS) {
				if ((declared & AirtightBlock.bit(direction)) == 0) {
					partial = with(partial, direction, block.partialFace(state, direction));
				}
			}
			return intern(declared, partial);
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
		AirtightFace[] faces = null;
		for (Direction direction : DIRECTIONS) {
			if (Block.isFaceFull(collision, direction)) {
				mask |= 1 << direction.get3DDataValue();
				continue;
			}
			faces = with(faces, direction, AirtightFace.of(collision.getFaceShape(direction), direction.getAxis()));
		}
		return intern(mask, faces);
	}

	/** Table des demi-faces complétée (créée à la première). */
	private static AirtightFace @Nullable [] with(AirtightFace @Nullable [] faces, Direction direction, @Nullable AirtightFace face) {
		if (face == null) {
			return faces;
		}
		AirtightFace[] table = faces == null ? new AirtightFace[DIRECTIONS.length] : faces;
		table[direction.get3DDataValue()] = face;
		return table;
	}

	/** Instance unique du profil (masque, demi-faces). */
	static AirtightProfile intern(int mask, AirtightFace @Nullable [] faces) {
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
		AirtightFace first = from.partialFace(direction);
		if (first == null) {
			return false;
		}
		AirtightFace second = to.partialFace(direction.getOpposite());
		return second != null && first.mayCloseWith(second) && unionCovers(first, second);
	}

	/** Les deux demi-faces couvrent-elles ensemble toute la face ? (en cache par paire) */
	private static boolean unionCovers(AirtightFace first, AirtightFace second) {
		FacePair key = new FacePair(first, second);
		Boolean cached = UNION.get(key);
		if (cached != null) {
			return cached;
		}
		boolean covers = first.closesWith(second);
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
