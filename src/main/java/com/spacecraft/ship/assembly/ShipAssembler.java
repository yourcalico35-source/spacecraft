package com.spacecraft.ship.assembly;

import com.spacecraft.SpaceCraft;
import com.spacecraft.access.AccessRules;
import com.spacecraft.access.BlockOwner;
import com.spacecraft.access.ContainerOwnership;
import com.spacecraft.combat.WorldVanillaWearStore;
import com.spacecraft.content.block.comms.Transmitter;
import com.spacecraft.content.block.logistics.ConveyorTubeBlock;
import com.spacecraft.forcefield.ForceFieldFrameBlockEntity;
import com.spacecraft.gps.GpsEntry;
import com.spacecraft.gps.GpsRegistry;
import com.spacecraft.grid.GridMembership;
import com.spacecraft.grid.construction.ChunkConstructionStore;
import com.spacecraft.paint.Paint;
import com.spacecraft.paint.WorldPaintStore;
import com.spacecraft.pressure.RoomTransfer;
import com.spacecraft.seat.WorldSeats;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipSaves;
import com.spacecraft.ship.ShipSettings;
import com.spacecraft.ship.interact.ShipProtection;
import com.spacecraft.ship.joint.JointConversion;
import com.spacecraft.ship.limit.ShipLimits;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.survival.respawn.RespawnService;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import net.fabricmc.fabric.api.tag.convention.v2.ConventionalBlockTags;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.FullChunkStatus;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.entity.BlockEntityTypes;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import org.jspecify.annotations.Nullable;

/**
 * Monde → vaisseau. Parcours en largeur depuis un bloc à travers les blocs connectés (6 voisins) du tag
 * {@link GridMembership#GRID_MEMBER}, validation complète, puis retrait des blocs du monde sans drop ni vidage
 * de conteneur et création de la {@link ShipEntity}. Rien n'est modifié si la validation échoue, et tout est
 * remis en place si le monde refuse une écriture ou l'entité.
 *
 * <p>Au nom d'un joueur : il doit pouvoir construire, interagir avec chaque bloc (protection du spawn, bordure), le
 * casser selon les mods de protection ({@code PlayerBlockBreakEvents.BEFORE} par bloc) et avoir accès au contenu de chaque bloc
 * qui a un propriétaire ({@link AccessRules} : poseur d'un bloc du mod ou d'un conteneur vanilla, docs/OWNERSHIP.md) ; il
 * devient le propriétaire du vaisseau ({@code ShipOwnership}), donc de tout ce qu'il contient : assembler la base d'un autre
 * ne doit pas ouvrir ses cargos. Il ne doit pas avoir atteint sa limite de vaisseaux et de bases ({@link ShipLimits#refusal},
 * vérifiée avant tout parcours ; assembler sa propre base ne change pas le compte). Le détachement volontaire d'une sous-grille,
 * qui crée aussi un vaisseau compté, est contrôlé par {@code JointHeads} ; une scission ne l'est jamais.
 *
 * <p>Une construction articulée est convertie en entier ({@link JointConversion}) : les têtes des pistons, rotors et charnières
 * assemblés, déjà des vaisseaux, restent liées à leur base partie à bord, à leur place ; sinon l'assemblage est refusé.
 */
public final class ShipAssembler {
	/**
	 * Retrait sans effets de bord : clients prévenus, mais ni drop, ni {@code preRemoveSideEffects}
	 * (qui viderait les conteneurs), ni mise à jour de forme ou de voisins (faite en une passe à la fin).
	 */
	public static final int SILENT_FLAGS = Block.UPDATE_CLIENTS | Block.UPDATE_SKIP_ALL_SIDEEFFECTS;

	/**
	 * Block entities vanilla dessinées par un {@code BlockEntityRenderer} (liste de {@code BlockEntityRenderers},
	 * 26.2 ; le lit n'y figure plus, ce n'est plus une block entity). Depuis 26.1 ces blocs ont tous
	 * {@code RenderShape.MODEL} (modèle limité à la particule) : la forme de rendu ne suffit plus à les reconnaître,
	 * et ils seraient invisibles à bord (règle R7).
	 */
	private static final Set<BlockEntityType<?>> RENDERED_BY_BLOCK_ENTITY_RENDERER = Set.of(
		BlockEntityTypes.SIGN, BlockEntityTypes.HANGING_SIGN, BlockEntityTypes.MOB_SPAWNER, BlockEntityTypes.PISTON,
		BlockEntityTypes.CHEST, BlockEntityTypes.ENDER_CHEST, BlockEntityTypes.TRAPPED_CHEST, BlockEntityTypes.ENCHANTING_TABLE,
		BlockEntityTypes.LECTERN, BlockEntityTypes.END_PORTAL, BlockEntityTypes.END_GATEWAY, BlockEntityTypes.BEACON,
		BlockEntityTypes.SKULL, BlockEntityTypes.BANNER, BlockEntityTypes.STRUCTURE_BLOCK, BlockEntityTypes.TEST_INSTANCE_BLOCK,
		BlockEntityTypes.SHULKER_BOX, BlockEntityTypes.CONDUIT, BlockEntityTypes.BELL,
		BlockEntityTypes.CAMPFIRE, BlockEntityTypes.BRUSHABLE_BLOCK, BlockEntityTypes.DECORATED_POT, BlockEntityTypes.TRIAL_SPAWNER,
		BlockEntityTypes.VAULT, BlockEntityTypes.COPPER_GOLEM_STATUE, BlockEntityTypes.SHELF);

	private ShipAssembler() {
	}

	/**
	 * Assemblage administrateur (commande) : aucune vérification de droits de construction. Au plus {@link ShipSettings#assemblyLimit}
	 * blocs (réglages {@code ships.max_assembly_blocks} et {@code ships.max_blocks}).
	 */
	public static ShipOperationResult assemble(ServerLevel level, BlockPos start) {
		return assemble(level, start, ShipSettings.assemblyLimit(), null);
	}

	/**
	 * Assemblage au nom d'un joueur : il doit pouvoir construire et interagir avec chaque bloc retiré. Au plus
	 * {@link ShipSettings#assemblyLimit} blocs.
	 */
	public static ShipOperationResult assemble(ServerLevel level, BlockPos start, @Nullable Player actor) {
		return assemble(level, start, ShipSettings.assemblyLimit(), actor);
	}

	public static ShipOperationResult assemble(ServerLevel level, BlockPos start, int maxBlocks, @Nullable Player actor) {
		if (!isBlockTicking(level, start)) {
			return ShipOperationResult.failure(Component.translatable("message.spacecraft.ship.chunk_inactive", start.toShortString()));
		}
		if (!level.getBlockState(start).is(GridMembership.GRID_MEMBER)) {
			return ShipOperationResult.failure(Component.translatable("message.spacecraft.ship.assemble.not_member"));
		}
		if (actor != null && !actor.mayBuild()) {
			return ShipOperationResult.failure(Component.translatable("message.spacecraft.ship.no_permission"));
		}
		if (actor != null) {
			// Limite de vaisseaux et de bases par joueur (méta du grade, réglage du serveur) : refus avant tout parcours et tout retrait ;
			// assembler sa propre base ne change pas le compte.
			Component refusal = ShipLimits.refusal(actor, level, start);
			if (refusal != null) {
				return ShipOperationResult.failure(refusal);
			}
		}

		// 1) Parcours en largeur, sans rien modifier.
		List<BlockPos> positions = new ArrayList<>();
		LongOpenHashSet visited = new LongOpenHashSet();
		ArrayDeque<BlockPos> queue = new ArrayDeque<>();
		visited.add(start.asLong());
		queue.add(start.immutable());
		while (!queue.isEmpty()) {
			BlockPos pos = queue.poll();
			positions.add(pos);
			if (positions.size() > maxBlocks) {
				return ShipOperationResult.failure(Component.translatable("message.spacecraft.ship.assemble.too_large", maxBlocks));
			}
			for (Direction direction : Direction.values()) {
				BlockPos neighbor = pos.relative(direction);
				if (visited.contains(neighbor.asLong())) {
					continue;
				}
				if (!level.isInValidBounds(neighbor)) {
					continue;
				}
				if (!isBlockTicking(level, neighbor)) {
					// On ne sait pas si la structure continue, et un bloc retiré là ne serait pas vu des clients :
					// refuser plutôt que couper le vaisseau ou laisser des blocs fantômes.
					return ShipOperationResult.failure(Component.translatable("message.spacecraft.ship.chunk_inactive", neighbor.toShortString()));
				}
				if (level.getBlockState(neighbor).is(GridMembership.GRID_MEMBER)) {
					visited.add(neighbor.asLong());
					queue.add(neighbor);
				}
			}
		}

		// 2) Validation (règle R7, blocs déplaçables, droits du joueur) et origine locale = coin minimal.
		int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE;
		int maxX = Integer.MIN_VALUE, maxY = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
		for (BlockPos pos : positions) {
			BlockState state = level.getBlockState(pos);
			if (!isEmbeddable(state, level, pos)) {
				return ShipOperationResult.failure(Component.translatable("message.spacecraft.ship.assemble.unsupported",
					state.getBlock().getName(), pos.toShortString()));
			}
			if (actor != null && !level.mayInteract(actor, pos)) {
				return ShipOperationResult.failure(Component.translatable("message.spacecraft.ship.protected", pos.toShortString()));
			}
			if (actor instanceof ServerPlayer player && !ShipProtection.allowBreakAt(player, level, pos, state, level.getBlockEntity(pos))) {
				// Mods de protection (claims) : assembler retire le bloc du monde, comme une casse.
				return ShipOperationResult.failure(Component.translatable("message.spacecraft.ship.protected", pos.toShortString()));
			}
			if (actor != null && state.hasBlockEntity()) {
				// Le vaisseau appartiendra à l'acteur : il doit déjà avoir accès au contenu de chaque bloc possédé.
				BlockEntity blockEntity = level.getBlockEntity(pos);
				BlockOwner owner = blockEntity == null ? null : ContainerOwnership.owner(blockEntity);
				if (!AccessRules.mayAccess(actor, owner)) {
					return ShipOperationResult.failure(AccessRules.deniedMessage(level.getServer(), owner, blockEntity instanceof Container));
				}
			}
			minX = Math.min(minX, pos.getX());
			minY = Math.min(minY, pos.getY());
			minZ = Math.min(minZ, pos.getZ());
			maxX = Math.max(maxX, pos.getX());
			maxY = Math.max(maxY, pos.getY());
			maxZ = Math.max(maxZ, pos.getZ());
		}
		BlockPos origin = new BlockPos(minX, minY, minZ);
		// Voile d'un champ de force dont tout le tour part : il part aussi, et l'air qu'il retient avec lui.
		for (BlockPos veil : ForceFieldFrameBlockEntity.veilsWithin(level, positions, visited)) {
			if (visited.add(veil.asLong())) {
				positions.add(veil);
			}
		}
		JointConversion.Assembly joints = JointConversion.planAssembly(level, positions, actor);
		if (joints.refusal() != null) {
			return ShipOperationResult.failure(joints.refusal());
		}

		// 3) Copie : blocs (sans fluide), NBT complet des block entities, entrées de construction (P4) et usure des blocs vanilla
		// (fraction effective, réparation du monde comprise : à bord, elle ne baissera plus) ; le retrait de l'étape 4 purge ensuite les
		// entrées des chunks (mixin M11) : elles sont déplacées, jamais dupliquées.
		ShipBlockStorage storage = new ShipBlockStorage();
		List<BlockState> previousStates = new ArrayList<>(positions.size());
		for (BlockPos pos : positions) {
			BlockState state = level.getBlockState(pos);
			previousStates.add(state);
			BlockPos local = pos.subtract(origin);
			storage.setBlockState(local, withoutFluid(state));
			if (state.hasBlockEntity()) {
				BlockEntity blockEntity = level.getBlockEntity(pos);
				if (blockEntity != null) {
					storage.setBlockEntityData(local, blockEntity.saveWithFullMetadata(level.registryAccess()));
				}
			}
			storage.setConstructionState(local, ChunkConstructionStore.get(level, pos));
			storage.setVanillaWear(local, WorldVanillaWearStore.effective(level, pos));
			storage.setPaint(local, WorldPaintStore.get(level, pos));
		}

		// L'entité vit au centre de masse : son chunk doit être actif pour qu'elle soit ajoutée et suivie. Le joueur qui
		// assemble en devient le propriétaire (protection des vaisseaux) ; par commande, le vaisseau n'en a pas.
		ShipEntity ship = ShipEntity.create(level, storage, origin);
		if (actor != null) {
			ship.setOwner(actor.getUUID(), actor.getScoreboardName());
		}
		if (!isBlockTicking(level, ship.blockPosition())) {
			return ShipOperationResult.failure(Component.translatable("message.spacecraft.ship.chunk_inactive", ship.blockPosition().toShortString()));
		}

		// Pièces du monde fermées par les blocs assemblés (P7, étape 11) : leur O2 part avec le vaisseau, sans souffle.
		RoomTransfer.Assembly oxygen = RoomTransfer.planAssembly(level, visited, origin);

		// Occupants des sièges de la grille (siège du monde, sans pilotage) : ils descendent tant que les blocs sont là (sortie
		// calculée contre eux) et se retrouvent debout dans le vaisseau qui naît.
		WorldSeats.dismountAssembled(level, visited, new BoundingBox(minX, minY, minZ, maxX, maxY, maxZ));

		// Peintures déjà copiées : retirées du monde en une fois, le retrait bloc par bloc n'a plus rien à effacer.
		if (storage.hasPaint()) {
			WorldPaintStore.setAll(level, positions, pos -> Paint.NONE);
		}

		// 4) Retrait du monde sans effets de bord (la block entity, déjà copiée, part avec son bloc ; un bloc noyé
		// laisse son eau sur place). Si le monde refuse une écriture, tout ce qui a été retiré est remis.
		for (int i = 0; i < positions.size(); i++) {
			BlockPos pos = positions.get(i);
			if (!level.setBlock(pos, previousStates.get(i).getFluidState().createLegacyBlock(), SILENT_FLAGS)) {
				SpaceCraft.LOGGER.error("Assemblage en {} : le monde a refusé de retirer {} en {} ; annulation",
					origin.toShortString(), previousStates.get(i), pos.toShortString());
				restore(level, positions, previousStates, storage, origin, i);
				return ShipOperationResult.failure(Component.translatable("message.spacecraft.ship.assemble.failed"));
			}
		}

		if (!level.addFreshEntity(ship)) {
			// Cas anormal (identifiant en double…) : on remet chaque bloc exactement comme avant, eau et contenu compris.
			int failures = restore(level, positions, previousStates, storage, origin, positions.size());
			SpaceCraft.LOGGER.error("Impossible d'ajouter le vaisseau assemblé en {} : {} bloc(s) remis en place, {} échec(s)",
				origin.toShortString(), positions.size() - failures, failures);
			return ShipOperationResult.failure(Component.translatable("message.spacecraft.ship.assemble.failed"));
		}

		joints.commit(level, ship, origin);
		RoomTransfer.commitAssembly(level, oxygen, ship);
		forgetWorldTransmitters(level, positions, previousStates);
		// Points de réapparition pris aux stations de la base : ils suivent à bord.
		RespawnService.onAssembled(level, ship, origin);

		// 5) Une seule passe de mises à jour de voisins et de formes autour de la zone libérée.
		for (int i = 0; i < positions.size(); i++) {
			notifyBlockChanged(level, positions.get(i), previousStates.get(i));
		}
		// 6) Vaisseau et terrain écrits dans ce tick (audit du 2026-12-05, 3.H2), chunks des contenus d'abord : les blocs retirés
		// n'atteignent pas le disque avant lui (sauvegarde anticipée du terrain), un arrêt brutal ne les perd pas.
		List<BlockPos> contents = new ArrayList<>();
		for (int i = 0; i < positions.size(); i++) {
			if (previousStates.get(i).hasBlockEntity()) {
				contents.add(positions.get(i));
			}
		}
		ShipSaves.onAssembled(ship, joints.ships(), positions, contents);

		SpaceCraft.LOGGER.debug("Vaisseau assemblé : {} blocs, {} block entities, origine {}", storage.blockCount(), storage.blockEntityCount(), origin);
		if (!joints.isEmpty()) {
			return ShipOperationResult.success(Component.translatable("message.spacecraft.ship.assemble.success_joints",
				storage.builtCount() + joints.totals().blocks(), Math.round(ship.getMass() + joints.totals().mass()), joints.totals().grids()), ship);
		}
		return ShipOperationResult.success(Component.translatable("message.spacecraft.ship.assemble.success",
			storage.builtCount(), Math.round(ship.getMass())), ship);
	}

	/**
	 * Émetteurs du monde partis à bord (revue du lot 4) : leur entrée du monde quitte le {@link GpsRegistry} tout de suite, sans
	 * attendre la purge (jusqu'à 15 s d'une « station » fantôme à l'ancienne place, listée aussi aux pilotes distants). Le retrait silencieux du monde ne passe pas par {@code onBlockRemoved} ; à bord, l'émetteur publie sa
	 * nouvelle entrée à son prochain relevé.
	 */
	private static void forgetWorldTransmitters(ServerLevel level, List<BlockPos> positions, List<BlockState> previousStates) {
		GpsRegistry registry = null;
		for (int i = 0; i < positions.size(); i++) {
			if (previousStates.get(i).getBlock() instanceof Transmitter) {
				if (registry == null) {
					registry = GpsRegistry.get(level.getServer());
				}
				registry.remove(GpsEntry.Key.world(level.dimension(), positions.get(i)));
			}
		}
	}

	/**
	 * Remet en place les {@code count} premiers blocs retirés (état d'origine, entrée de construction, usure vanilla, dernier coup
	 * maintenant, puis contenu de leur block entity) et toutes les peintures, silencieusement : les voisins n'ont encore rien vu. Renvoie le nombre d'échecs
	 * (journalisés).
	 */
	private static int restore(ServerLevel level, List<BlockPos> positions, List<BlockState> previousStates, ShipBlockStorage storage,
			BlockPos origin, int count) {
		int failures = 0;
		for (int i = 0; i < count; i++) {
			BlockPos pos = positions.get(i);
			BlockState state = previousStates.get(i);
			if (!level.setBlock(pos, state, SILENT_FLAGS) && level.getBlockState(pos) != state) {
				failures++;
				SpaceCraft.LOGGER.error("Annulation d'assemblage : impossible de remettre {} en {}", state, pos.toShortString());
				continue;
			}
			ChunkConstructionStore.put(level, pos, storage.getConstructionState(pos.subtract(origin)));
			float wear = storage.getVanillaWear(pos.subtract(origin));
			if (wear > 0.0F) {
				WorldVanillaWearStore.put(level, pos, wear, level.getGameTime());
			}
			CompoundTag data = storage.getBlockEntityData(pos.subtract(origin));
			// Données du monde d'il y a un instant : remises telles quelles, blocs d'opérateur compris.
			if (data != null && !ShipDisassembler.loadBlockEntity(level, pos, state, data, true)) {
				failures++;
			}
		}
		if (storage.hasPaint()) {
			WorldPaintStore.setAll(level, positions, pos -> storage.getPaint(pos.subtract(origin)));
		}
		return failures;
	}

	/**
	 * Mises à jour différées d'un bloc changé avec {@link #SILENT_FLAGS}, dans l'ordre de
	 * {@code Level.setBlock(…, UPDATE_ALL)} : voisins, puis formes (indirectes de l'ancien état, directes et
	 * indirectes du nouveau) avec les mêmes drapeaux que vanilla (sans mise à jour de voisins ni drop). Un tube convoyeur posé
	 * reprend enfin les bras de ses voisins du monde, ce que {@code onPlace} (sauté par {@link #SILENT_FLAGS}) aurait fait :
	 * désassemblé contre un bloc du monde, il garderait sinon les bras qu'il avait à bord.
	 */
	public static void notifyBlockChanged(ServerLevel level, BlockPos pos, BlockState oldState) {
		BlockState newState = level.getBlockState(pos);
		level.updateNeighboursOnBlockSet(pos, oldState);
		int shapeFlags = Block.UPDATE_ALL & ~(Block.UPDATE_NEIGHBORS | Block.UPDATE_SUPPRESS_DROPS);
		oldState.updateIndirectNeighbourShapes(level, pos, shapeFlags);
		newState.updateNeighbourShapes(level, pos, shapeFlags);
		newState.updateIndirectNeighbourShapes(level, pos, shapeFlags);
		BlockState connected = ConveyorTubeBlock.connected(newState, level::getBlockState, pos);
		if (connected != newState) {
			// Changer un bras ne change aucun accès : pas de mise à jour de forme des voisins.
			level.setBlock(pos, connected, Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE);
		}
	}

	/**
	 * Le chunk de la position est au moins {@link FullChunkStatus#BLOCK_TICKING} : c'est la condition pour que
	 * {@code Level.setBlock} prévienne les clients (sinon : blocs fantômes). Ne charge jamais de chunk.
	 */
	public static boolean isBlockTicking(ServerLevel level, BlockPos pos) {
		LevelChunk chunk = level.getChunkSource().getChunkNow(SectionPos.blockToSectionCoord(pos.getX()), SectionPos.blockToSectionCoord(pos.getZ()));
		return chunk != null && chunk.getFullStatus().isOrAfter(FullChunkStatus.BLOCK_TICKING);
	}

	/**
	 * Un bloc est embarquable s'il est déplaçable (cassable, absent de {@code c:relocation_not_supported}, même s'il
	 * est dans le tag de grille) et conforme à la règle R7 : rendu par son seul modèle (pas de
	 * {@code BlockEntityRenderer} : coffre, boîte de Shulker, panneau… refusés ; tonneau et nos machines acceptés)
	 * et sans fluide (un bloc noyé l'est sans son eau, un bloc de fluide pur est refusé).
	 */
	public static boolean isEmbeddable(BlockState state, BlockGetter level, BlockPos pos) {
		if (state.isAir()) {
			return false;
		}
		if (state.is(ConventionalBlockTags.RELOCATION_NOT_SUPPORTED) || state.getDestroySpeed(level, pos) < 0.0F) {
			return false;
		}
		if (!state.getFluidState().isEmpty() && !state.hasProperty(BlockStateProperties.WATERLOGGED)) {
			return false;
		}
		return state.getRenderShape() == RenderShape.MODEL && !isRenderedByBlockEntityRenderer(state);
	}

	private static boolean isRenderedByBlockEntityRenderer(BlockState state) {
		if (!state.hasBlockEntity()) {
			return false;
		}
		for (BlockEntityType<?> type : RENDERED_BY_BLOCK_ENTITY_RENDERER) {
			if (type.isValid(state)) {
				return true;
			}
		}
		return false;
	}

	/** État sans fluide ({@code WATERLOGGED} à faux s'il existe) : un vaisseau n'embarque jamais de fluide. */
	public static BlockState withoutFluid(BlockState state) {
		return state.hasProperty(BlockStateProperties.WATERLOGGED) ? state.setValue(BlockStateProperties.WATERLOGGED, false) : state;
	}
}
