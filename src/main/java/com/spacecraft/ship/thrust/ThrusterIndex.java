package com.spacecraft.ship.thrust;

import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.block.multicell.FootprintBlock;
import com.spacecraft.content.block.ship.ThrusterAnchors;
import com.spacecraft.content.block.ship.ThrusterType;
import com.spacecraft.content.block.ship.ThrusterTypeBlock;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.ship.storage.ShipSection;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.Collection;
import java.util.Collections;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.block.state.BlockState;
import org.jspecify.annotations.Nullable;

/**
 * Index des propulseurs d'un vaisseau côté client (THRUSTER_EFFECTS_DESIGN §5.4) : une entrée par case principale de propulseur, avec
 * sa famille, sa direction de poussée, son palier (squelette et partiel ne poussent pas) et ses ancres résolues dans le repère local.
 * Tenu à jour par le journal du stockage ({@link ShipBlockStorage#replayChangesSince}) en O(modifications) ; rebâti entier si le
 * journal déborde ou si l'instance de stockage change (contenu complet, scission, fusion), en sautant les sections sans propulseur
 * ({@link ShipSection#maybeHas}). Aucune poussée ne passe par ici : un changement de poussée ne touche ni l'index ni le maillage.
 *
 * <p>La classification d'un état est injectée ({@link Classifier}) : {@link #SHIP_THRUSTERS} en jeu, un classifieur de blocs vanilla
 * dans les tests (le registre des blocs est figé hors du jeu).
 */
public final class ThrusterIndex {
	/** Reconnaît la case principale d'un propulseur. */
	public interface Classifier {
		/** Entrée du propulseur dont {@code state} est la case principale en {@code pos}, ou null. */
		@Nullable Entry classify(BlockPos pos, BlockState state);

		/** Faux si {@code state} ne peut appartenir à aucun propulseur (filtre des sections). */
		boolean mayBeThruster(BlockState state);
	}

	/**
	 * Propulseur indexé : case principale ({@code BlockPos#asLong}), famille, direction de poussée ({@code Direction#ordinal}, opposée à
	 * la tuyère), palier opérationnel (complet ou endommagé), ancres (repère local) et graine du scintillement.
	 */
	public record Entry(long pos, ThrusterType type, int push, boolean operational, ThrusterAnchors.Resolved anchors, float seed) {
	}

	/** Classifieur du jeu : blocs {@link ThrusterTypeBlock}, case principale d'un bloc à empreinte. */
	public static final Classifier SHIP_THRUSTERS = new Classifier() {
		@Override
		public @Nullable Entry classify(BlockPos pos, BlockState state) {
			if (!(state.getBlock() instanceof ThrusterTypeBlock thruster)) {
				return null;
			}
			if (state.getBlock() instanceof FootprintBlock footprint && !footprint.isMain(state)) {
				return null;
			}
			ThrusterAnchors.Resolved anchors = ThrusterAnchors.resolve(state, pos);
			if (anchors == null) {
				return null;
			}
			return new Entry(pos.asLong(), thruster.type(), SEBlock.facing(state).getOpposite().ordinal(), BuildStage.isOperational(state), anchors,
				seed(pos));
		}

		@Override
		public boolean mayBeThruster(BlockState state) {
			return state.getBlock() instanceof ThrusterTypeBlock;
		}
	};

	private final Classifier classifier;
	private final Long2ObjectOpenHashMap<Entry> entries = new Long2ObjectOpenHashMap<>();
	private @Nullable ShipBlockStorage storage;
	private long seen = -1L;
	private int version;
	private int rebuilds;
	private int incrementalUpdates;
	private final LongOpenHashSet dirty = new LongOpenHashSet();

	public ThrusterIndex(Classifier classifier) {
		this.classifier = classifier;
	}

	/** Graine de scintillement d'une case : hachage stable de sa position, dans [0, 64). */
	public static float seed(BlockPos pos) {
		long h = pos.asLong() * 0x9E3779B97F4A7C15L;
		h ^= h >>> 29;
		return (h & 0xFFFF) / 1024.0F;
	}

	/**
	 * Met l'index à jour pour {@code storage} : rien si rien n'a changé, les positions du journal sinon, tout si l'instance a changé ou
	 * si le journal ne remonte pas assez loin. Renvoie vrai si les entrées ont changé.
	 */
	public boolean update(ShipBlockStorage storage) {
		if (storage != this.storage) {
			rebuild(storage);
			return true;
		}
		long count = storage.modificationCount();
		if (count == seen) {
			return false;
		}
		dirty.clear();
		if (!storage.replayChangesSince(seen, dirty::add)) {
			rebuild(storage);
			return true;
		}
		seen = count;
		incrementalUpdates++;
		boolean changed = false;
		BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
		for (long packed : dirty) {
			cursor.set(packed);
			Entry entry = classifier.classify(cursor.immutable(), storage.getBlockState(cursor));
			Entry previous = entry == null ? entries.remove(packed) : entries.put(packed, entry);
			changed |= entry == null ? previous != null : !entry.equals(previous);
		}
		if (changed) {
			version++;
		}
		return changed;
	}

	/** Reconstruction complète (tests : comparaison avec la tenue incrémentale). */
	public void rebuild(ShipBlockStorage storage) {
		this.storage = storage;
		this.seen = storage.modificationCount();
		entries.clear();
		rebuilds++;
		version++;
		BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
		for (long key : storage.sectionKeys()) {
			ShipSection section = storage.section(key);
			if (section == null || !section.maybeHas(classifier::mayBeThruster)) {
				continue;
			}
			int originX = SectionPos.x(key) << 4;
			int originY = SectionPos.y(key) << 4;
			int originZ = SectionPos.z(key) << 4;
			for (int y = 0; y < 16; y++) {
				for (int z = 0; z < 16; z++) {
					for (int x = 0; x < 16; x++) {
						BlockState state = section.get(x, y, z);
						if (!classifier.mayBeThruster(state)) {
							continue;
						}
						cursor.set(originX + x, originY + y, originZ + z);
						Entry entry = classifier.classify(cursor.immutable(), state);
						if (entry != null) {
							entries.put(entry.pos(), entry);
						}
					}
				}
			}
		}
	}

	public Collection<Entry> entries() {
		return Collections.unmodifiableCollection(entries.values());
	}

	public @Nullable Entry get(long pos) {
		return entries.get(pos);
	}

	public int size() {
		return entries.size();
	}

	public boolean isEmpty() {
		return entries.isEmpty();
	}

	/** Change à chaque modification des entrées (reconstruction comprise). */
	public int version() {
		return version;
	}

	/** Reconstructions complètes depuis la création. */
	public int rebuilds() {
		return rebuilds;
	}

	/** Mises à jour incrémentales (journal relu) depuis la création. */
	public int incrementalUpdates() {
		return incrementalUpdates;
	}

	/** Entrées triées par position (comparaison des tests). */
	public Long2ObjectMap<Entry> snapshot() {
		return new Long2ObjectOpenHashMap<>(entries);
	}

	/**
	 * Boîte (repère local, {@code [minX, minY, minZ, maxX, maxY, maxZ]}) des panaches à leur portée maximale
	 * ({@link PlumeGeometry#reach}) : la portée est fixe pour un jeu de propulseurs (pas d'apparition brusque à l'élagage) ; null sans
	 * bouche.
	 */
	public double @Nullable [] plumeBounds() {
		double[] box = null;
		for (Entry entry : entries.values()) {
			PlumeStyle style = PlumeStyle.of(entry.type());
			if (style == null) {
				continue;
			}
			for (ThrusterAnchors.Mouth mouth : entry.anchors().mouths()) {
				double reach = PlumeGeometry.reach(style, mouth.radius());
				double halo = PlumeGeometry.HALO_RADIUS * mouth.radius();
				double ex = mouth.x() + mouth.axis().getStepX() * reach;
				double ey = mouth.y() + mouth.axis().getStepY() * reach;
				double ez = mouth.z() + mouth.axis().getStepZ() * reach;
				if (box == null) {
					box = new double[] {Double.MAX_VALUE, Double.MAX_VALUE, Double.MAX_VALUE, -Double.MAX_VALUE, -Double.MAX_VALUE, -Double.MAX_VALUE};
				}
				box[0] = Math.min(box[0], Math.min(mouth.x(), ex) - halo);
				box[1] = Math.min(box[1], Math.min(mouth.y(), ey) - halo);
				box[2] = Math.min(box[2], Math.min(mouth.z(), ez) - halo);
				box[3] = Math.max(box[3], Math.max(mouth.x(), ex) + halo);
				box[4] = Math.max(box[4], Math.max(mouth.y(), ey) + halo);
				box[5] = Math.max(box[5], Math.max(mouth.z(), ez) + halo);
			}
		}
		return box;
	}
}
