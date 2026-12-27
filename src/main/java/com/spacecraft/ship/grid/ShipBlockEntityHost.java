package com.spacecraft.ship.grid;

import com.spacecraft.SpaceCraft;
import com.spacecraft.content.block.SEEntityBlock;
import com.spacecraft.content.block.logistics.ConveyorTubeBlock;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.grid.conveyor.ConveyorConnectable;
import com.spacecraft.grid.link.PowerLinks;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.storage.ShipBlockStorage;
import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongCollection;
import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import org.jspecify.annotations.Nullable;

/**
 * Hôte des block entities d'un vaisseau (serveur uniquement, règle R2). Les block entities de nos blocs
 * ({@link SEBlockEntity}) sont instanciées depuis le NBT du stockage à la première utilisation, avec le vrai niveau
 * ({@code setLevel}) et leur position locale, puis rattachées au contexte du vaisseau ({@code attachToHost}) : elles ne
 * sont jamais enregistrées dans un chunk, et leurs {@code setChanged()} reviennent ici.
 *
 * <p>Le NBT du stockage n'est réécrit qu'à la sauvegarde et avant un désassemblage ({@link #saveTo}) : l'état vivant
 * est dans les block entities entre-temps. Les block entities vanilla embarquées (tonneau…) ne sont pas instanciées :
 * leur NBT reste tel quel dans le stockage (blocs inertes à bord, ARCHITECTURE §2.1). Seuls les fours de vanilla fonctionnent à
 * bord ({@link ShipFurnace}) : tenus à part ({@link #furnace}), ils n'entrent ni dans les réseaux ni dans {@link #blockEntities()}.
 *
 * <p>Un NBT qui ne peut pas être relu laisse sa position sans block entity : le NBT d'origine est conservé (jamais
 * remplacé par un état vierge) et réécrit tel quel.
 */
public final class ShipBlockEntityHost {
	private final ShipEntity ship;
	private final ShipGrid grid;
	private final ShipGridContext context;
	private final Long2ObjectLinkedOpenHashMap<SEBlockEntity> blockEntities = new Long2ObjectLinkedOpenHashMap<>();
	/** Positions dont le NBT n'a pas pu être relu : on n'y crée rien, pour ne pas écraser ce NBT. */
	private final LongOpenHashSet unreadable = new LongOpenHashSet();
	private final List<SEBlockEntity> tickList = new ArrayList<>();
	private final Long2ObjectLinkedOpenHashMap<ShipFurnace> furnaces = new Long2ObjectLinkedOpenHashMap<>();
	/** Fours qui brûlent, refroidissent ou dont le contenu vient de changer : les seuls à être tickés. */
	private final List<ShipFurnace> awakeFurnaces = new ArrayList<>();
	private boolean loaded;
	private boolean networksDirty = true;
	/** Reconstructions de la grille du vaisseau (tests : un état visible n'en déclenche aucune). */
	private long gridRebuilds;
	private boolean tickListDirty = true;
	/** Incrémenté à chaque changement de l'ensemble des block entities (caches du contrôleur de vol). */
	private int version;
	/** Block entities prévenues d'un retrait de leur bloc ({@code onBlockRemoved}) depuis la création de l'hôte (tests). */
	private int blockRemovedNotifications;

	public ShipBlockEntityHost(ShipEntity ship) {
		this.ship = ship;
		this.grid = new ShipGrid(ship, this);
		this.context = new ShipGridContext(ship, grid, this);
	}

	public ShipGridContext context() {
		return context;
	}

	public ShipGrid grid() {
		return grid;
	}

	public int version() {
		return version;
	}

	public boolean isLoaded() {
		return loaded;
	}

	/**
	 * Nombre de block entities prévenues du retrait de leur bloc ({@code SEBlockEntity#onBlockRemoved} : GPS…) depuis la
	 * création de l'hôte ; les retraits relocalisés ({@link #releaseRelocated}) n'en font pas partie (tests).
	 */
	public int blockRemovedNotifications() {
		return blockRemovedNotifications;
	}

	/** Block entities hébergées (vue non modifiable ; instanciées au besoin). */
	public Collection<SEBlockEntity> blockEntities() {
		ensureLoaded();
		return Collections.unmodifiableCollection(blockEntities.values());
	}

	public @Nullable SEBlockEntity get(BlockPos local) {
		return get(local.asLong());
	}

	public @Nullable SEBlockEntity get(long localKey) {
		ensureLoaded();
		return blockEntities.get(localKey);
	}

	/** Four de vanilla de cette position, ou null (autre bloc, ou NBT illisible laissé inerte). */
	public @Nullable ShipFurnace furnace(BlockPos local) {
		ensureLoaded();
		return furnaces.get(local.asLong());
	}

	/** Fours tickés en ce moment : 0 si tous sont éteints (tests). */
	public int awakeFurnaces() {
		return awakeFurnaces.size();
	}

	/** Le contenu de ce four a changé : il est tické jusqu'à ce qu'il n'ait plus rien à faire. */
	void wake(ShipFurnace furnace) {
		if (!furnace.awake && !furnace.isRemoved()) {
			furnace.awake = true;
			awakeFurnaces.add(furnace);
		}
	}

	/** Instancie les block entities de nos blocs et les fours depuis le stockage (une fois, côté serveur). */
	public void ensureLoaded() {
		if (loaded || !(ship.level() instanceof ServerLevel) || ship.isUnreadable()) {
			return;
		}
		loaded = true;
		ShipBlockStorage storage = ship.getStorage();
		storage.forEachBlock((x, y, z, state) -> {
			if (state.getBlock() instanceof SEEntityBlock) {
				BlockPos pos = new BlockPos(x, y, z);
				create(pos, state, storage.getBlockEntityData(pos));
			} else if (ShipFurnace.supports(state)) {
				BlockPos pos = new BlockPos(x, y, z);
				createFurnace(pos, state, storage.getBlockEntityData(pos));
			}
		});
		changed();
	}

	/** Four du bloc local, depuis son NBT s'il y en a un ; tické au moins une fois : il s'arrête seul s'il est éteint. */
	private void createFurnace(BlockPos pos, BlockState state, @Nullable CompoundTag data) {
		ShipFurnace furnace = ShipFurnace.load(ship, this, pos, state, data);
		if (furnace == null) {
			unreadable.add(pos.asLong());
			return;
		}
		furnaces.put(pos.asLong(), furnace);
		wake(furnace);
	}

	/**
	 * Crée la block entity du bloc local (depuis son NBT s'il y en a un) ; vrai si elle a été créée. Un bloc de nos blocs peut
	 * n'en avoir aucune (moitié haute d'une porte de 2 blocs : {@code newBlockEntity} rend null) : rien n'est alors à refaire.
	 */
	private boolean create(BlockPos pos, BlockState state, @Nullable CompoundTag data) {
		BlockEntity blockEntity;
		if (data != null) {
			blockEntity = BlockEntity.loadStatic(pos, state, data, ship.level().registryAccess());
			if (!(blockEntity instanceof SEBlockEntity)) {
				// Erreur déjà journalisée par loadStatic (type inconnu, échec de lecture) : on garde le NBT intact.
				SpaceCraft.LOGGER.error("Vaisseau {} : block entity illisible en {} ({}), laissée inerte ; NBT conservé : {}",
					ship.getId(), pos.toShortString(), state, data);
				unreadable.add(pos.asLong());
				return false;
			}
		} else {
			blockEntity = ((SEEntityBlock) state.getBlock()).newBlockEntity(pos, state);
		}
		if (blockEntity instanceof SEBlockEntity seBlockEntity) {
			seBlockEntity.setLevel(ship.level());
			seBlockEntity.attachToHost(context);
			blockEntities.put(pos.asLong(), seBlockEntity);
			return true;
		}
		return false;
	}

	/**
	 * Un bloc local vient de changer (après mise à jour du stockage, qui a déjà effacé le NBT d'un bloc remplacé). Une
	 * nouvelle block entity est créée depuis le NBT du stockage à cette position s'il y en a un (sinon vierge).
	 */
	public void onBlockChanged(BlockPos pos, BlockState previous, BlockState state) {
		if (!loaded) {
			return;
		}
		long key = pos.asLong();
		if ((previous.getBlock() instanceof ConveyorConnectable || state.getBlock() instanceof ConveyorConnectable)
			&& !ConveyorTubeBlock.isArmsOnlyChange(previous, state) && !ConveyorConnectable.keepsConnections(previous, state)) {
			// Les bras d'un tube suivent les liaisons : les recalculer ne change pas le réseau ; un état visible (cœur d'un réacteur) à
			// faces reliées égales non plus.
			networksDirty = true;
		}
		SEBlockEntity existing = blockEntities.get(key);
		if (existing != null) {
			if (state.is(previous.getBlock()) && existing.getType().isValid(state)) {
				// Simple changement d'état (orientation, indicateur de charge) : la block entity reste.
				existing.setBlockState(state);
				return;
			}
			blockEntities.remove(key);
			// Bloc retiré ou remplacé (pas un déchargement) : registres persistants prévenus (GPS, P6b).
			blockRemovedNotifications++;
			existing.onBlockRemoved();
			existing.setRemoved();
			changed();
		}
		if (!state.is(previous.getBlock())) {
			unreadable.remove(key);
		}
		onFurnaceChanged(pos, previous, state);
		// Changement d'état d'un bloc sans block entity (moitié haute d'une porte de 2 blocs : phase, palier) : rien à refaire,
		// ni grille ni caches (revue de la porte de 2 blocs).
		if (state.getBlock() instanceof SEEntityBlock && !blockEntities.containsKey(key) && !unreadable.contains(key)
			&& create(pos, state, ship.getStorage().getBlockEntityData(pos))) {
			changed();
		}
	}

	/** Four allumé ou tourné : il reste ; bloc remplacé : il est retiré (menus fermés) ; nouveau four : créé depuis le stockage. */
	private void onFurnaceChanged(BlockPos pos, BlockState previous, BlockState state) {
		long key = pos.asLong();
		ShipFurnace existing = furnaces.get(key);
		if (existing != null) {
			if (state.is(previous.getBlock())) {
				existing.setBlockState(state);
				return;
			}
			furnaces.remove(key);
			existing.setRemoved();
		}
		if (ShipFurnace.supports(state) && !unreadable.contains(key)) {
			createFurnace(pos, state, ship.getStorage().getBlockEntityData(pos));
		}
	}

	/**
	 * Blocs partis vers un autre vaisseau (scission, fusion : {@code ShipEntity#removeBlocksRelocated}) : leurs block
	 * entities sont retirées ({@code setRemoved} : menus fermés, champ de gravité retiré) <em>sans</em>
	 * {@code onBlockRemoved} (le bloc continue d'exister ailleurs, ses registres sont relocalisés par l'appelant). Le NBT
	 * doit avoir été recopié avant ({@code ShipEntity#copyBlocks}).
	 */
	public void releaseRelocated(LongCollection positions) {
		if (!loaded) {
			return;
		}
		boolean removed = false;
		for (LongIterator it = positions.iterator(); it.hasNext(); ) {
			long key = it.nextLong();
			unreadable.remove(key);
			SEBlockEntity existing = blockEntities.remove(key);
			if (existing != null) {
				existing.setRemoved();
				removed = true;
			}
			ShipFurnace furnace = furnaces.remove(key);
			if (furnace != null) {
				furnace.setRemoved();
			}
		}
		if (removed) {
			changed();
		} else {
			networksDirty = true;
		}
	}

	/**
	 * Blocs arrivés d'un autre vaisseau ({@code ShipEntity#importBlocks}, stockage déjà écrit, NBT compris) : leurs block
	 * entities sont créées depuis ce NBT. Sans effet tant que l'hôte n'est pas chargé (il les créera toutes depuis le
	 * stockage à la première utilisation).
	 */
	public void adoptImported(LongCollection positions) {
		if (!loaded) {
			return;
		}
		ShipBlockStorage storage = ship.getStorage();
		for (LongIterator it = positions.iterator(); it.hasNext(); ) {
			long key = it.nextLong();
			unreadable.remove(key);
			BlockPos pos = BlockPos.of(key);
			BlockState state = storage.getBlockState(pos);
			if (state.getBlock() instanceof SEEntityBlock && !blockEntities.containsKey(key)) {
				create(pos, state, storage.getBlockEntityData(pos));
			} else if (ShipFurnace.supports(state) && !furnaces.containsKey(key)) {
				createFurnace(pos, state, storage.getBlockEntityData(pos));
			}
		}
		changed();
	}

	/** Reconstructions de la grille depuis la création de l'hôte (tests). */
	public long gridRebuilds() {
		return gridRebuilds;
	}

	private void changed() {
		version++;
		networksDirty = true;
		tickListDirty = true;
	}

	/**
	 * Tick serveur : réseaux reconstruits si besoin, résolution électrique (une fois par tick, avant les forces du
	 * vol), puis tick de chaque block entity avec le contexte du vaisseau.
	 */
	public void tick() {
		ensureLoaded();
		if (!loaded) {
			return;
		}
		if (networksDirty) {
			networksDirty = false;
			gridRebuilds++;
			grid.rebuild();
			for (SEBlockEntity blockEntity : blockEntities.values()) {
				blockEntity.onGridRebuilt(grid);
			}
		}
		// Énergie partagée par les connecteurs verrouillés (P8, lot B) : une seule résolution par tick serveur pour le groupe.
		if (ship.level() instanceof ServerLevel serverLevel) {
			PowerLinks.resolve(serverLevel, grid, serverLevel.getServer().getTickCount());
		} else {
			grid.power().resolve();
		}
		if (tickListDirty) {
			tickListDirty = false;
			tickList.clear();
			tickList.addAll(blockEntities.values());
		}
		// Copie stable : un tick peut changer des blocs (indicateur de charge d'une batterie…).
		for (SEBlockEntity blockEntity : tickList) {
			if (!blockEntity.isRemoved()) {
				blockEntity.refreshFunctional(context);
				blockEntity.serverTick(context);
			}
		}
		if (!awakeFurnaces.isEmpty() && ship.level() instanceof ServerLevel serverLevel) {
			cook(serverLevel);
		}
	}

	private void cook(ServerLevel level) {
		// Du dernier au premier : un four qui s'arrête sort de la liste, un four réveillé entre-temps s'ajoute à la fin.
		for (int i = awakeFurnaces.size() - 1; i >= 0; i--) {
			ShipFurnace furnace = awakeFurnaces.get(i);
			if (furnace.isRemoved() || !furnace.cook(level)) {
				furnace.awake = false;
				awakeFurnaces.remove(i);
			}
		}
	}

	/** Réécrit le NBT complet de chaque block entity hébergée dans le stockage (sauvegarde, désassemblage). */
	public void saveTo(ShipBlockStorage storage) {
		if (!loaded) {
			return;
		}
		for (SEBlockEntity blockEntity : blockEntities.values()) {
			saveOne(blockEntity, storage);
		}
		for (ShipFurnace furnace : furnaces.values()) {
			saveOne(furnace, storage);
		}
	}

	/** Réécrit le NBT de la block entity d'une position, s'il y en a une. */
	public void saveTo(ShipBlockStorage storage, BlockPos pos) {
		if (!loaded) {
			return;
		}
		BlockEntity blockEntity = blockEntities.get(pos.asLong());
		if (blockEntity == null) {
			blockEntity = furnaces.get(pos.asLong());
		}
		if (blockEntity != null) {
			saveOne(blockEntity, storage);
		}
	}

	private void saveOne(BlockEntity blockEntity, ShipBlockStorage storage) {
		storage.setBlockEntityData(blockEntity.getBlockPos(), blockEntity.saveWithFullMetadata(ship.level().registryAccess()));
	}

	/**
	 * Retire toutes les block entities (vaisseau supprimé, déchargé ou contenu remplacé) : elles passent « retirées »,
	 * ce qui ferme les menus encore ouverts dessus. L'hôte se rechargera depuis le stockage s'il resservait.
	 */
	public void unload() {
		for (SEBlockEntity blockEntity : blockEntities.values()) {
			blockEntity.setRemoved();
		}
		for (ShipFurnace furnace : furnaces.values()) {
			furnace.setRemoved();
		}
		blockEntities.clear();
		furnaces.clear();
		awakeFurnaces.clear();
		unreadable.clear();
		tickList.clear();
		loaded = false;
		changed();
	}
}
