package com.spacecraft.grid.staticgrid;

import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.content.blockentity.mech.JointBaseBlockEntity;
import com.spacecraft.content.blockentity.ship.ConnectorBlockEntity;
import com.spacecraft.grid.BlockGrid;
import com.spacecraft.grid.conveyor.ConveyorNetwork;
import com.spacecraft.grid.link.ConveyorLinks;
import com.spacecraft.grid.power.PowerNetwork;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectMaps;
import it.unimi.dsi.fastutil.longs.LongCollection;
import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import it.unimi.dsi.fastutil.longs.LongSets;
import it.unimi.dsi.fastutil.objects.ReferenceLinkedOpenHashSet;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import org.jspecify.annotations.Nullable;

/**
 * Grille statique : composante connexe de blocs membres posés dans le monde, contenant au moins
 * une block entity fonctionnelle. Seul le {@link StaticGridManager} la modifie : il y ajoute un
 * bloc sans BE posé contre elle (sans re-parcours), en détache une BE retirée ou déchargée, et la
 * remplace par une nouvelle grille quand la topologie change autrement (fusion, scission, convoyeurs).
 *
 * <p>Invariant : une block entity n'appartient qu'à une grille, celle qui indexe sa position.
 */
public final class StaticGrid implements BlockGrid {
	private final long id;
	private final long builtTick;
	private final LongOpenHashSet members;
	private final Set<SEBlockEntity> blockEntities = new ReferenceLinkedOpenHashSet<>();
	private final Collection<SEBlockEntity> blockEntitiesView = Collections.unmodifiableCollection(blockEntities);
	private final Long2ObjectMap<ConveyorNetwork> conveyors;
	private final LongOpenHashSet chunks;
	private final LongOpenHashSet frontierChunks;
	private final boolean truncated;
	private final PowerNetwork power = new PowerNetwork();
	private final WorldGridContext context;
	/** Morceau d'une grille coupée par le plafond : elle a touché une grille tronquée à sa construction. */
	private final boolean partOfTruncated;
	/**
	 * Grilles tronquées touchées à la construction (même base, coupée par le plafond : {@link StaticGridBases}) ; oubliées après
	 * la première observation, pour ne retenir aucune grille dissoute.
	 */
	private List<StaticGrid> touchedTruncated;
	/** Blocs qui peuvent porter un lien vers un vaisseau ({@link #linkHolders}), ou null : à relever. */
	private @Nullable List<SEBlockEntity> linkHolders;
	/** Joueurs qui ont posé ses blocs fonctionnels ({@link #builders}), et le tick où ils ont été relevés. */
	private List<StaticGridBases.Builder> builders = List.of();
	private long buildersTick = Long.MIN_VALUE;
	/** Base du registre des bases ({@code BaseRegistry}) à laquelle la grille a été rattachée, ou 0. */
	private long baseId;

	StaticGrid(ServerLevel level, long id, long builtTick, LongCollection members, List<SEBlockEntity> blockEntities,
		Long2ObjectMap<ConveyorNetwork> conveyors, LongSet chunks, LongSet frontierChunks, boolean truncated, List<StaticGrid> touchedTruncated) {
		this.id = id;
		this.partOfTruncated = !touchedTruncated.isEmpty();
		this.touchedTruncated = touchedTruncated;
		this.builtTick = builtTick;
		this.members = new LongOpenHashSet(members);
		this.conveyors = Long2ObjectMaps.unmodifiable(conveyors);
		this.chunks = new LongOpenHashSet(chunks);
		this.frontierChunks = new LongOpenHashSet(frontierChunks);
		this.truncated = truncated;
		this.context = new WorldGridContext(level, this);
		for (SEBlockEntity blockEntity : blockEntities) {
			if (this.blockEntities.add(blockEntity)) {
				power.add(blockEntity);
			}
		}
	}

	/** Grille vide d'un niveau, pour les blocs hors de toute grille. */
	static StaticGrid empty(ServerLevel level) {
		return new StaticGrid(level, 0, 0, LongSets.EMPTY_SET, List.of(), Long2ObjectMaps.emptyMap(), LongSets.EMPTY_SET, LongSets.EMPTY_SET, false,
			List.of());
	}

	@Override
	public long id() {
		return id;
	}

	@Override
	public int size() {
		return members.size();
	}

	@Override
	public boolean contains(BlockPos gridPos) {
		return members.contains(gridPos.asLong());
	}

	@Override
	public Collection<SEBlockEntity> blockEntities() {
		return blockEntitiesView;
	}

	/**
	 * Connecteurs et bases d'articulation de la grille, les seuls blocs qui peuvent porter un lien vers un vaisseau. Relevés une fois : les
	 * BE d'une grille ne changent que par {@link #detach}.
	 */
	public List<SEBlockEntity> linkHolders() {
		if (linkHolders == null) {
			linkHolders = blockEntities.stream()
				.filter(blockEntity -> blockEntity instanceof ConnectorBlockEntity || blockEntity instanceof JointBaseBlockEntity).toList();
		}
		return linkHolders;
	}

	/** Vrai si cette BE fait partie de la grille (et donc de son réseau électrique). */
	public boolean owns(SEBlockEntity blockEntity) {
		return blockEntities.contains(blockEntity);
	}

	@Override
	public PowerNetwork power() {
		return power;
	}

	/** Réseau propre, ou réseau combiné avec les grilles reliées par des connecteurs verrouillés (P8, lot B). */
	@Override
	public @Nullable ConveyorNetwork conveyorNetwork(BlockPos gridPos) {
		return ConveyorLinks.view(context.level(), this, conveyors.get(gridPos.asLong()));
	}

	@Override
	public @Nullable ConveyorNetwork ownConveyorNetwork(BlockPos gridPos) {
		return conveyors.get(gridPos.asLong());
	}

	@Nullable ConveyorNetwork conveyorNetworkAt(long pos) {
		return conveyors.get(pos);
	}

	public WorldGridContext context() {
		return context;
	}

	/** Tick du gestionnaire auquel la grille a été construite (délai entre deux reconstructions). */
	long builtTick() {
		return builtTick;
	}

	LongSet members() {
		return members;
	}

	/** Chunks (clés {@code ChunkPos.pack}) contenant des blocs de la grille. */
	LongSet chunks() {
		return chunks;
	}

	/** Chunks inaccessibles où le parcours s'est arrêté : la grille est à refaire quand ils le redeviennent. */
	LongSet frontierChunks() {
		return frontierChunks;
	}

	/**
	 * Le parcours s'est-il arrêté à un chunk inaccessible à au plus {@code radius} chunks de {@code center} (distance de Tchebychev) ?
	 * Grille encore incomplète dans cette zone : elle sera refaite quand ce chunk arrivera (lot 6B, station jointe).
	 */
	public boolean stopsNear(ChunkPos center, int radius) {
		for (LongIterator iterator = frontierChunks.iterator(); iterator.hasNext();) {
			ChunkPos at = ChunkPos.unpack(iterator.nextLong());
			if (Math.abs(at.x() - center.x()) <= radius && Math.abs(at.z() - center.z()) <= radius) {
				return true;
			}
		}
		return false;
	}

	/** Ajout incrémental d'un bloc membre sans BE ni convoyeur, posé contre la grille. */
	void addMember(long pos, long chunk, LongCollection newFrontier) {
		members.add(pos);
		chunks.add(chunk);
		frontierChunks.addAll(newFrontier);
	}

	/**
	 * Retrait incrémental d'un bloc membre qui ne portait ni BE ni convoyeur, dans une région retirée dont le gestionnaire a
	 * vérifié qu'elle ne scinde pas la grille ({@code StaticGridManager#removeIncrementally}). Son chunk reste listé même s'il
	 * n'y a plus de membre : un événement de ce chunk refait au pire la grille.
	 */
	void removeMember(long pos) {
		members.remove(pos);
	}

	/**
	 * Retire une BE retirée ou déchargée : elle ne doit plus produire, consommer ni servir de
	 * stockage, même si la topologie n'est refaite qu'un peu plus tard.
	 *
	 * @return vrai si elle faisait partie de la grille
	 */
	boolean detach(SEBlockEntity blockEntity) {
		if (!blockEntities.remove(blockEntity)) {
			return false;
		}
		linkHolders = null;
		power.remove(blockEntity);
		return true;
	}

	/** Vrai si le plafond de taille a coupé le parcours. */
	public boolean truncated() {
		return truncated;
	}

	/** Morceau d'une grille coupée par le plafond (elle a touché une grille tronquée à sa construction). */
	boolean partOfTruncated() {
		return partOfTruncated;
	}

	/** Grilles tronquées touchées à la construction, jusqu'à la première observation des bases. */
	List<StaticGrid> touchedTruncated() {
		return touchedTruncated;
	}

	void forgetTouchedTruncated() {
		touchedTruncated = List.of();
	}

	/**
	 * Joueurs qui ont posé les blocs fonctionnels de la grille ({@link StaticGridBases#buildersOf}) : relevés au plus une fois par tick, une
	 * explosion ou un choc en demande un par bloc touché.
	 */
	List<StaticGridBases.Builder> builders(long gameTime) {
		if (buildersTick != gameTime) {
			builders = StaticGridBases.builders(this);
			buildersTick = gameTime;
		}
		return builders;
	}

	long baseId() {
		return baseId;
	}

	void baseId(long value) {
		baseId = value;
	}

	/** Nombre de réseaux de convoyeurs distincts. */
	public int conveyorNetworkCount() {
		return (int) conveyors.values().stream().distinct().count();
	}
}
