package com.spacecraft.ship.assembly;

import com.spacecraft.SpaceCraft;
import com.spacecraft.access.BlockOwner;
import com.spacecraft.access.ContainerOwnership;
import com.spacecraft.blueprint.ProjectorBlock;
import com.spacecraft.blueprint.ProjectorBlockEntity;
import com.spacecraft.combat.WorldVanillaWearStore;
import com.spacecraft.content.block.OrientedBlock;
import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.block.SEEntityBlock;
import com.spacecraft.content.block.door.HangarDoorBlock;
import com.spacecraft.content.block.door.SlidingDoorBlock;
import com.spacecraft.content.block.life.AirVentBlock;
import com.spacecraft.content.block.life.GravityGeneratorBlock;
import com.spacecraft.content.block.logic.ButtonPanelBlock;
import com.spacecraft.content.block.logic.EventControllerBlock;
import com.spacecraft.content.block.logic.InteriorLightBlock;
import com.spacecraft.content.block.logic.ProgrammableBlock;
import com.spacecraft.content.block.logic.SensorBlock;
import com.spacecraft.content.block.logic.TextScreenBlock;
import com.spacecraft.content.block.logic.TimerBlock;
import com.spacecraft.content.block.machine.RefineryBlock;
import com.spacecraft.content.block.mech.JointBase;
import com.spacecraft.content.block.power.BatteryBlock;
import com.spacecraft.content.block.power.ReactorBlock;
import com.spacecraft.content.block.ship.ConnectorBlock;
import com.spacecraft.content.block.ship.MergeBlock;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.content.blockentity.life.GravityGeneratorBlockEntity;
import com.spacecraft.content.blockentity.mech.JointBaseBlockEntity;
import com.spacecraft.forcefield.ForceFieldBlock;
import com.spacecraft.forcefield.ForceFieldFrameBlock;
import com.spacecraft.grid.GridMembership;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.grid.construction.ChunkConstructionStore;
import com.spacecraft.grid.construction.ConstructionState;
import com.spacecraft.grid.staticgrid.StaticGridBases;
import com.spacecraft.grid.staticgrid.StaticGridManager;
import com.spacecraft.logic.GridAgent;
import com.spacecraft.logic.GridIndexes;
import com.spacecraft.paint.WorldPaintStore;
import com.spacecraft.pressure.RoomTransfer;
import com.spacecraft.pressure.ship.RoomOxygenList;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipOwnership;
import com.spacecraft.ship.ShipSaves;
import com.spacecraft.ship.ShipSettings;
import com.spacecraft.ship.attach.ServerShipAttachments;
import com.spacecraft.ship.attach.ShipAttachable;
import com.spacecraft.ship.attach.ShipAttachment;
import com.spacecraft.ship.interact.ShipProtection;
import com.spacecraft.ship.joint.JointConversion;
import com.spacecraft.ship.joint.JointHeads;
import com.spacecraft.ship.limit.SingleBlockGrids;
import com.spacecraft.ship.math.AxisRotation;
import com.spacecraft.ship.math.ShipTransform;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.survival.respawn.RespawnService;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.entity.EntitySelector;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.block.PipeBlock;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.BooleanProperty;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraft.world.level.storage.TagValueInput;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.BooleanOp;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.joml.Vector3d;
import org.joml.Vector3dc;
import org.jspecify.annotations.Nullable;

/**
 * Vaisseau → monde. L'orientation est ramenée à la plus proche des 24 orientations axiales, tout est
 * pré-validé (orientation représentable, place libre, zone active, droits du joueur, aucune créature dans un bloc
 * posé, aucune case dans une zone protégée par un mod), puis les blocs sont posés en une fois, l'entité est supprimée, et enfin le
 * contenu des block entities est restauré. En cas de refus, rien n'est modifié ; à aucun moment les blocs posés et le vaisseau ne
 * coexistent.
 *
 * <p>Une construction articulée est convertie en entier ({@link JointConversion}), quelle que soit la partie visée : les blocs de la
 * grille qui porte la première base reviennent dans le monde, et les têtes des pistons, rotors et charnières restent des vaisseaux
 * liés à leur base, désormais posée ; sinon le désassemblage est refusé.
 */
public final class ShipDisassembler {
	/**
	 * Propriétés indépendantes de l'orientation : conservées telles quelles quand on bascule un bloc. Le palier de
	 * construction (P4) en fait partie : sinon un vaisseau couché refuserait de se désassembler avec un squelette à bord.
	 * P8 (lot C) : aussi les états visibles de nos blocs (fusion, connecteur, charge, réacteur, raffinerie, bouche, phase de porte),
	 * sans quoi deux vaisseaux basculés l'un par rapport à l'autre ne pourraient jamais fusionner (leurs blocs de fusion
	 * seraient « non tournables »). P9 : états visibles des blocs logiques (lot 2 : minuterie en cours, capteur et contrôleur
	 * actifs, panneau appuyé et son bouton allumé, lampe allumée), du projecteur (lot 5), du bloc programmable (lot 6 : écran allumé) et des écrans (dalle allumée) ; leur
	 * orientation ({@code facing}) est tournée comme celle de tout bloc. P7 (étape 11) : caisson de la porte de hangar
	 * ({@code housing}, recalculé par sa block entity après un basculement). Le roulis ({@code SEBlock#ROLL}) n'en fait pas partie :
	 * c'est une orientation, tournée avec la face par {@code FacingRollBlock#rotated} (branche {@link OrientedBlock}). {@code Property#equals}
	 * compare la classe et le nom : {@code active} et {@code lit} de plusieurs blocs sont égales entre elles (d'où la collecte qui tolère les doublons) ; on les cite toutes pour ne dépendre d'aucune.
	 */
	private static final Set<Property<?>> NEUTRAL_PROPERTIES = Stream.<Property<?>>of(
		BlockStateProperties.WATERLOGGED, BlockStateProperties.LIT, BlockStateProperties.POWERED,
		BlockStateProperties.OPEN, BlockStateProperties.ENABLED, BlockStateProperties.TRIGGERED, BuildStage.PROPERTY,
		MergeBlock.MERGE, ConnectorBlock.LINK, BatteryBlock.CHARGE, ReactorBlock.ACTIVE, RefineryBlock.ACTIVE, AirVentBlock.DEPRESSURIZE,
		SlidingDoorBlock.PHASE,
		HangarDoorBlock.HOUSING, TimerBlock.RUNNING, SensorBlock.ACTIVE, EventControllerBlock.ACTIVE, ButtonPanelBlock.PRESSED, InteriorLightBlock.LIT,
		ButtonPanelBlock.BUTTON, ProjectorBlock.ACTIVE, ProgrammableBlock.RUNNING, TextScreenBlock.LIT,
		// Tubes d'un cadre de champ de force : relevés par sa block entity.
		ForceFieldFrameBlock.LINKS[0], ForceFieldFrameBlock.LINKS[1], ForceFieldFrameBlock.LINKS[2], ForceFieldFrameBlock.LINKS[3]).collect(Collectors.toUnmodifiableSet());

	/** Propriété de connexion par face → sa face ({@code PipeBlock#PROPERTY_BY_DIRECTION} inversée). */
	private static final Map<Property<?>, Direction> PIPE_DIRECTIONS = pipeDirections();

	private static Map<Property<?>, Direction> pipeDirections() {
		Map<Property<?>, Direction> map = new java.util.HashMap<>();
		for (Map.Entry<Direction, BooleanProperty> entry : PipeBlock.PROPERTY_BY_DIRECTION.entrySet()) {
			map.put(entry.getValue(), entry.getKey());
		}
		return Map.copyOf(map);
	}

	private ShipDisassembler() {
	}

	/** Bloc à poser : position monde, état tourné, NBT de block entity, entrée de construction, usure vanilla (0 : intact), peinture. */
	private record Placement(BlockPos target, BlockState state, @Nullable CompoundTag blockEntityData, @Nullable ConstructionState construction,
		float vanillaWear, int paint) {
	}

	/**
	 * Désassemblage administrateur (commande) : aucune vérification de droits de construction, de zone protégée, ni de limite de
	 * vaisseaux. Les données des blocs réservés aux opérateurs ne sont pas rechargées pour autant ({@link #loadBlockEntity}) :
	 * l'opérateur n'a pas écrit ce que le vaisseau transporte.
	 */
	public static ShipOperationResult disassemble(ShipEntity ship) {
		return disassemble(ship, null);
	}

	/**
	 * Désassemblage au nom d'un joueur : il doit pouvoir modifier le vaisseau ({@link ShipOwnership}), construire et
	 * interagir à chaque position posée, mods de protection consultés pour chacune ({@link ShipProtection#firstDeniedPlacement} : un
	 * seul refus refuse tout) ; et le compte de l'héritier des blocs après l'opération (vaisseau retiré, nouvelle base
	 * formée par les blocs posés, avec ses têtes d'articulation) ne doit pas dépasser sa limite de vaisseaux et de bases
	 * ({@link JointHeads#disassembleRefusal}). {@code ship} est une partie quelconque de la construction articulée : c'est
	 * la grille qui la porte ({@link JointConversion#rootOf}) qui est posée. Si {@code ship} est une tête, il reste donc un vaisseau
	 * après un succès ; et si sa base est déjà dans le monde, c'est un refus (détacher la tête d'abord).
	 */
	public static ShipOperationResult disassemble(ShipEntity ship, @Nullable Player actor) {
		if (ship.level() instanceof ServerLevel level && !ship.isRemoved() && !ship.isUnreadable()) {
			JointConversion.Root root = JointConversion.rootOf(level, ship);
			if (root.refusal() != null) {
				return ShipOperationResult.failure(root.refusal());
			}
			if (root.worldBase() != null) {
				return ShipOperationResult.failure(JointConversion.alreadyStatic(root.worldBase()));
			}
			return disassembleGrid(root.ship(), actor, false);
		}
		return disassembleGrid(ship, actor, false);
	}

	/**
	 * Désassemblage de la grille {@code ship}, qui n'est la tête d'aucune articulation. Sa hauteur est arrondie à la case la plus
	 * proche, ou à celle du dessus si {@code raised}.
	 */
	private static ShipOperationResult disassembleGrid(ShipEntity ship, @Nullable Player actor, boolean raised) {
		if (!(ship.level() instanceof ServerLevel level) || ship.isRemoved()) {
			return ShipOperationResult.failure(Component.translatable("message.spacecraft.ship.not_found"));
		}
		if (ship.isUnreadable()) {
			return ShipOperationResult.failure(Component.translatable("message.spacecraft.ship.unreadable", ship.getId()));
		}
		if (actor != null && !actor.mayBuild()) {
			return ShipOperationResult.failure(Component.translatable("message.spacecraft.ship.no_permission"));
		}
		if (actor != null && !ShipOwnership.mayModify(actor, ship)) {
			// Protection des vaisseaux : seuls l'équipage et les opérateurs désassemblent.
			return ShipOperationResult.failure(ShipOwnership.deniedMessage(ship));
		}
		if (ship.getVelocity().length() > ShipSettings.disassemblyMaxLinearSpeed
			|| ship.getAngularVelocity().length() > ShipSettings.disassemblyMaxAngularSpeed) {
			return ShipOperationResult.failure(Component.translatable("message.spacecraft.ship.disassemble.moving"));
		}
		// État courant des block entities à bord (charge, inventaires…) → NBT du stockage, que la pose restaure.
		ship.flushBlockEntities();
		ShipBlockStorage storage = ship.getStorage();
		if (storage.isEmpty()) {
			ship.discard();
			return ShipOperationResult.success(Component.translatable("message.spacecraft.ship.disassemble.success", 0), null);
		}

		// 1) Orientation axiale la plus proche et ancrage entier commun à tous les blocs.
		ShipTransform transform = ship.getTransform();
		AxisRotation rotation = AxisRotation.nearest(transform.rotation());
		BlockState[] unrotatable = new BlockState[1];
		BlockPos[] anchors = new BlockPos[2];
		List<Placement> placements = planPlacements(ship, storage, transform, rotation, raised, unrotatable, anchors);
		if (placements == null) {
			return ShipOperationResult.failure(Component.translatable("message.spacecraft.ship.disassemble.cannot_rotate",
				unrotatable[0].getBlock().getName()));
		}
		// Voile d'un champ de force : il ne remplace rien, et n'empêche rien ; le cadre posé le retend s'il le peut.
		placements.removeIf(placement -> ForceFieldBlock.is(placement.state()) && level.isInValidBounds(placement.target())
			&& ShipAssembler.isBlockTicking(level, placement.target()) && !level.getBlockState(placement.target()).isAir());

		// 2) Pré-validation : dans le monde et la bordure, zone active, droits, place libre (les blocs remplaçables
		// sont écrasés, sauf ceux qui contiennent une source de fluide ou une block entity).
		Long2ObjectOpenHashMap<Placement> byTarget = new Long2ObjectOpenHashMap<>(placements.size());
		AABB area = null;
		for (Placement placement : placements) {
			BlockPos target = placement.target();
			if (!level.isInValidBounds(target) || !level.getWorldBorder().isWithinBounds(target)) {
				return ShipOperationResult.failure(Component.translatable("message.spacecraft.ship.disassemble.obstructed", target.toShortString()));
			}
			if (!ShipAssembler.isBlockTicking(level, target)) {
				return ShipOperationResult.failure(Component.translatable("message.spacecraft.ship.chunk_inactive", target.toShortString()));
			}
			if (actor != null && !level.mayInteract(actor, target)) {
				return ShipOperationResult.failure(Component.translatable("message.spacecraft.ship.protected", target.toShortString()));
			}
			BlockState current = level.getBlockState(target);
			// Un voile de champ de force ne retient pas un vaisseau : le bloc posé prend sa case, et le cadre s'en aperçoit.
			if (!current.isAir() && !ForceFieldBlock.is(current)) {
				if (!current.canBeReplaced() || current.hasBlockEntity()) {
					return ShipOperationResult.failure(Component.translatable("message.spacecraft.ship.disassemble.obstructed", target.toShortString()));
				}
				if (current.getFluidState().isSource()) {
					return ShipOperationResult.failure(Component.translatable("message.spacecraft.ship.disassemble.fluid", target.toShortString()));
				}
			}
			byTarget.put(target.asLong(), placement);
			area = area == null ? new AABB(target) : area.minmax(new AABB(target));
		}
		// Propriétaire des blocs posés (revue finale, I4) : celui du vaisseau, sinon le joueur qui désassemble s'il peut posséder ce
		// qu'il pose. Le faux joueur d'un autre mod ne possède rien : ses blocs restent publics (docs/OWNERSHIP.md §1). Le même
		// héritier sert au contrôle de la limite et à l'écriture des blocs (revue 3, m10).
		Heir heir = heir(ship, actor);
		if (actor != null) {
			// Limite de vaisseaux et de bases (ShipLimits), compte après l'opération : le vaisseau retiré, la base que formeraient
			// les blocs posés. Ses têtes d'articulation restent des sous-grilles de cette base : elles n'ajoutent rien. Rien n'est encore modifié.
			Component refusal = JointHeads.disassembleRefusal(ship, newBaseOwner(level, ship, heir, placements));
			if (refusal != null) {
				return ShipOperationResult.failure(refusal);
			}
		}

		// Têtes d'articulation : elles restent liées à leur base posée, et les bras suivent le redressement de la grille.
		BlockPos turned = rotation.apply(anchors[0].getX(), anchors[0].getY(), anchors[0].getZ());
		LocalMapping toWorld = new LocalMapping(rotation, anchors[1].subtract(turned));
		JointConversion.Disassembly joints = JointConversion.planDisassembly(level, ship, toWorld, actor);
		if (joints.refusal() != null) {
			if (joints.obstructed() && !raised) {
				// Vaisseau posé sur des pieds à piston, par exemple : arrondi vers le bas, il les enfonçait dans le sol.
				ShipOperationResult above = disassembleGrid(ship, actor, true);
				if (above.success()) {
					return above;
				}
			}
			return ShipOperationResult.failure(joints.refusal());
		}

		// 3) Joueurs à bord (vie à bord) : leur point d'arrivée suit la même pose redressée que les blocs, sa boîte doit
		// rester libre. Aucune autre créature (spectateurs exclus) ne doit se retrouver dans un bloc posé.
		Map<ServerPlayer, Vec3> landings = new LinkedHashMap<>();
		for (ServerPlayer player : ServerShipAttachments.attachedTo(ship)) {
			ShipAttachment attachment = ShipAttachable.of(player);
			Vec3 eye = snappedPoint(attachment.actualFeet().add(0.0, player.getEyeHeight(), 0.0), rotation, anchors[0], anchors[1]);
			// Un mur l'en sépare : il reste où il est. Sans place où tenir debout, il gêne la pose.
			Vec3 feet = ServerShipAttachments.disassemblyPlace(player, ship, eye.subtract(0.0, player.getEyeHeight(), 0.0));
			BlockPos blocking = feet == null ? BlockPos.containing(player.getEyePosition())
				: blockingPlacement(level, byTarget, player.getDimensions(player.getPose()).makeBoundingBox(feet));
			if (blocking != null) {
				return ShipOperationResult.failure(Component.translatable("message.spacecraft.ship.disassemble.entity",
					player.getDisplayName(), blocking.toShortString()));
			}
			landings.put(player, feet);
		}
		for (LivingEntity entity : level.getEntitiesOfClass(LivingEntity.class, area, EntitySelector.NO_SPECTATORS)) {
			if (entity instanceof ServerPlayer player && (landings.containsKey(player) || joints.carries(player))) {
				continue;
			}
			BlockPos blocking = blockingPlacement(level, byTarget, entity.getBoundingBox());
			if (blocking != null) {
				return ShipOperationResult.failure(Component.translatable("message.spacecraft.ship.disassemble.entity",
					entity.getDisplayName(), blocking.toShortString()));
			}
		}

		// Zones protégées (mods de claims) : chaque case remplie et chaque case de tête, jugées comme autant de poses du joueur. Dernier
		// contrôle, le plus coûteux : une seule passe, arrêtée au premier refus. L'usage de l'objet n'a consulté que la case visée.
		if (actor instanceof ServerPlayer player) {
			List<BlockPos> cells = new ArrayList<>(placements.size());
			for (Placement placement : placements) {
				cells.add(placement.target());
			}
			cells.addAll(joints.headCells());
			BlockPos denied = ShipProtection.firstDeniedPlacement(player, level, cells);
			if (denied != null) {
				return ShipOperationResult.failure(Component.translatable("message.spacecraft.ship.protected", denied.toShortString()));
			}
		}

		// 4) Pose silencieuse (mêmes drapeaux qu'à l'assemblage), avec retour arrière si le monde refuse un bloc.
		List<BlockState> previous = new ArrayList<>(placements.size());
		for (int i = 0; i < placements.size(); i++) {
			Placement placement = placements.get(i);
			BlockState old = level.getBlockState(placement.target());
			if (!level.setBlock(placement.target(), placement.state(), ShipAssembler.SILENT_FLAGS)) {
				for (int j = i - 1; j >= 0; j--) {
					level.setBlock(placements.get(j).target(), previous.get(j), ShipAssembler.SILENT_FLAGS);
				}
				return ShipOperationResult.failure(Component.translatable("message.spacecraft.ship.disassemble.obstructed", placement.target().toShortString()));
			}
			previous.add(old);
		}

		// O2 des pièces de bord (P7, étape 11) : déposé aux cases correspondantes du monde, absorbé au prochain passage.
		BlockPos anchorLocal = anchors[0];
		BlockPos anchorWorld = anchors[1];
		RoomOxygenList oxygen = RoomTransfer.planDisassembly(level, ship, local -> anchorWorld.offset(
			rotation.apply(local.getX() - anchorLocal.getX(), local.getY() - anchorLocal.getY(), local.getZ() - anchorLocal.getZ())));

		// 5) Tous les blocs sont posés : le vaisseau disparaît avant toute restauration de contenu, pour qu'aucun
		// échec ultérieur ne laisse à la fois les blocs dans le monde et le vaisseau vivant (duplication). Les joueurs à
		// bord en sont détachés, puis posés au même endroit des blocs, immobiles. Les blocs reviennent à l'héritier (plus haut).
		for (ServerPlayer player : landings.keySet()) {
			ServerShipAttachments.forceDetach(player, ServerShipAttachments.Reason.DISASSEMBLED, false);
		}
		// Chunks où le vaisseau est encore sur disque : réécrits à la fin, avec les blocs posés, même si une étape échoue (audit du
		// 2026-12-05, 3.H2).
		ShipSaves.Detached onDisk = ShipSaves.detach(ship).with(joints.ships());
		List<BlockPos> targets = new ArrayList<>(placements.size());
		List<BlockPos> contents = new ArrayList<>();
		for (Placement placement : placements) {
			targets.add(placement.target());
			if (placement.blockEntityData() != null) {
				contents.add(placement.target());
			}
		}
		try {
			return finishDisassembly(level, ship, placements, previous, landings, oxygen, joints, toWorld, contents,
				heir == null ? null : heir.id(), heir == null ? null : heir.name(), actor != null && actor.canUseGameMasterBlocks());
		} finally {
			// 8) Têtes d'articulation liées à leur base posée, même si une étape échoue. Puis blocs posés et retrait du vaisseau écrits dans
			// ce tick : les blocs n'atteignent pas le disque avant le retrait du vaisseau (sauvegarde anticipée du terrain), un arrêt
			// brutal ne le double pas.
			try {
				joints.bind(level);
			} finally {
				ShipSaves.onDisassembled(onDisk, targets, contents);
			}
		}
	}

	/**
	 * Étapes 5 (fin) à 7 du désassemblage, une fois l'état de persistance du vaisseau détaché. {@code operator} : le désassemblage est
	 * fait par un opérateur ({@link #loadBlockEntity}).
	 */
	private static ShipOperationResult finishDisassembly(ServerLevel level, ShipEntity ship, List<Placement> placements, List<BlockState> previous,
		Map<ServerPlayer, Vec3> landings, RoomOxygenList oxygen, JointConversion.Disassembly joints, LocalMapping toWorld,
		List<BlockPos> contents, @Nullable UUID heir, @Nullable String heirName, boolean operator) {
		// Avant le retrait : le vaisseau retiré rompt les liens qu'il porte encore.
		joints.release(ship);
		ship.discard();
		RoomTransfer.commitDisassembly(level, oxygen);
		for (Map.Entry<ServerPlayer, Vec3> landing : landings.entrySet()) {
			ServerPlayer player = landing.getKey();
			Vec3 feet = ServerShipAttachments.settled(player, landing.getValue());
			player.connection.teleport(feet.x, feet.y, feet.z, player.getYRot(), player.getXRot());
			player.setDeltaMovement(Vec3.ZERO);
			player.resetFallDistance();
		}

		// 6) Entrées de construction (P4 : le vaisseau a disparu, elles sont déplacées dans les chunks) et usure des blocs vanilla
		// (dernier coup maintenant : elle se répare ensuite comme celle du monde), peintures en une fois, puis contenu des block entities. Un échec de block
		// entity est journalisé avec le NBT complet (récupérable) et signalé au joueur.
		int failures = 0;
		List<SEBlockEntity> inherited = new ArrayList<>();
		long now = level.getGameTime();
		for (Placement placement : placements) {
			if (placement.construction() != null) {
				ChunkConstructionStore.put(level, placement.target(), placement.construction());
			}
			if (placement.vanillaWear() > 0.0F) {
				WorldVanillaWearStore.put(level, placement.target(), placement.vanillaWear(), now);
			}
		}
		if (ship.getStorage().hasPaint()) {
			WorldPaintStore.setAll(level, placements, Placement::target, Placement::paint);
		}
		for (Placement placement : placements) {
			if (placement.blockEntityData() != null
				&& !loadBlockEntity(level, placement.target(), level.getBlockState(placement.target()), placement.blockEntityData(), operator)) {
				failures++;
			}
			if (heir != null && level.getBlockEntity(placement.target()) instanceof SEBlockEntity blockEntity && !heir.equals(blockEntity.placer())
				&& blockEntity.inheritPlacer(heir, heirName)) {
				inherited.add(blockEntity);
			}
			// Conteneur vanilla (tonneau de bord) : il était au propriétaire du vaisseau, il le reste dans le monde (docs/OWNERSHIP.md).
			BlockEntity placed = heir == null ? null : level.getBlockEntity(placement.target());
			if (placed != null && ContainerOwnership.isProtectable(placed)) {
				ContainerOwnership.setOwner(placed, new BlockOwner(heir, heirName == null ? "" : heirName));
			}
		}

		// Groupes rangés par poseur : l'index de chaque grille touchée est oublié une fois, pas à chaque bloc (contre-revue de
		// l'audit du 2026-12-05).
		GridIndexes.invalidateGridsOf(inherited);
		// Points de réapparition pris aux stations de bord : ils suivent dans le monde.
		RespawnService.onDisassembled(level, ship.getUUID(), toWorld, contents);

		// 7) Une seule passe de mises à jour de voisins et de formes, avec l'état réellement posé.
		for (int i = 0; i < placements.size(); i++) {
			ShipAssembler.notifyBlockChanged(level, placements.get(i).target(), previous.get(i));
		}
		if (failures > 0) {
			return ShipOperationResult.success(Component.translatable("message.spacecraft.ship.disassemble.partial", placements.size(), failures), null);
		}
		if (!joints.isEmpty()) {
			return ShipOperationResult.success(Component.translatable("message.spacecraft.ship.disassemble.success_joints", placements.size(),
				joints.totals().grids()), null);
		}
		return ShipOperationResult.success(Component.translatable("message.spacecraft.ship.disassemble.success", placements.size()), null);
	}

	/** Héritier des blocs posés au désassemblage : UUID et nom du propriétaire noté sur leurs block entities. */
	private record Heir(UUID id, @Nullable String name) {
	}

	/**
	 * Héritier des blocs posés : le propriétaire du vaisseau, sinon le joueur qui désassemble s'il peut posséder ce qu'il pose
	 * ({@link GridAgent#mayOwnPlaced} : jamais le faux joueur d'un autre mod), sinon personne (blocs publics).
	 */
	private static @Nullable Heir heir(ShipEntity ship, @Nullable Player actor) {
		if (ship.owner() != null) {
			return new Heir(ship.owner(), ship.ownerName());
		}
		if (actor != null && GridAgent.mayOwnPlaced(actor)) {
			return new Heir(actor.getUUID(), actor.getScoreboardName());
		}
		return null;
	}

	/**
	 * Joueur pour qui les blocs posés feraient compter une base de plus (limite de vaisseaux et de bases), ou null : l'héritier
	 * des blocs ({@link #heir}), si
	 * <ul>
	 *   <li>ils font plus d'un bloc, ou portent une tête d'articulation qui reste liée à eux, dont un bloc fonctionnel, et ne touchent
	 *       à coup sûr aucune grille du monde ({@link StaticGridManager#wouldStartNewGrid}) : une nouvelle base ;</li>
	 *   <li>ou ils ne touchent que des bases d'un seul bloc, qui ne comptaient pas, et la réunion lui reviendrait
	 *       ({@link StaticGridBases#growsSingleBase}).</li>
	 * </ul>
	 * Agrandir ou relier une base qui compte déjà n'en ajoute pas. Sans suivi des bases (aucune limite en usage), aucun parcours : null.
	 */
	private static @Nullable UUID newBaseOwner(ServerLevel level, ShipEntity ship, @Nullable Heir heir, List<Placement> placements) {
		if (heir == null || !StaticGridBases.ensureActive(level.getServer())) {
			return null;
		}
		int functional = 0;
		LongArrayList members = new LongArrayList(placements.size());
		for (Placement placement : placements) {
			if (SEEntityBlock.isFunctional(placement.state())) {
				functional++;
			}
			if (GridMembership.isMember(placement.state())) {
				members.add(placement.target().asLong());
			}
		}
		boolean counts = functional > 0 && StaticGridManager.get(level).wouldStartNewGrid(members)
			? !SingleBlockGrids.isSingle(ship)
			: StaticGridBases.growsSingleBase(level, new LongOpenHashSet(members), functional, heir.id());
		return counts ? heir.id() : null;
	}

	/** Position d'un bloc posé dont la forme de collision chevauche la boîte, ou null. */
	private static @Nullable BlockPos blockingPlacement(ServerLevel level, Long2ObjectOpenHashMap<Placement> byTarget, AABB box) {
		VoxelShape entityShape = Shapes.create(box);
		for (BlockPos pos : BlockPos.betweenClosed(BlockPos.containing(box.minX, box.minY, box.minZ), BlockPos.containing(box.maxX, box.maxY, box.maxZ))) {
			Placement placement = byTarget.get(pos.asLong());
			if (placement == null) {
				continue;
			}
			VoxelShape shape = placement.state().getCollisionShape(level, pos);
			if (!shape.isEmpty() && Shapes.joinIsNotEmpty(shape.move(pos), entityShape, BooleanOp.AND)) {
				return pos.immutable();
			}
		}
		return null;
	}

	/**
	 * Recharge le contenu d'une block entity posée à {@code pos}. Renvoie false (et journalise en erreur, NBT
	 * complet compris pour pouvoir le récupérer) si la block entity est absente ou si le chargement échoue ; un NBT
	 * d'un autre type de block entity est ignoré avec un avertissement.
	 *
	 * <p>{@code operatorData} faux : le contenu d'un bloc réservé aux opérateurs ({@code BlockEntityType#onlyOpCanSetNbt} : bloc de
	 * commande, générateur…) est ignoré avec un avertissement, comme vanilla quand un joueur ordinaire pose un tel bloc avec ses
	 * données. Aucun vaisseau construit en jeu n'en porte (absents du tag des grilles, ou refusés par {@code
	 * ShipAssembler#isEmbeddable}) : défense en profondeur, un vaisseau au contenu fabriqué n'en fait pas des commandes dans le monde.
	 */
	static boolean loadBlockEntity(ServerLevel level, BlockPos pos, BlockState state, CompoundTag data, boolean operatorData) {
		BlockEntity blockEntity = level.getBlockEntity(pos);
		if (blockEntity == null) {
			SpaceCraft.LOGGER.error("Block entity absente après pose en {} ({}) : contenu non restauré : {}", pos.toShortString(), state, data);
			return false;
		}
		Identifier savedType = data.getString("id").map(Identifier::tryParse).orElse(null);
		Identifier actualType = BuiltInRegistries.BLOCK_ENTITY_TYPE.getKey(blockEntity.getType());
		if (savedType != null && !savedType.equals(actualType)) {
			SpaceCraft.LOGGER.warn("NBT de block entity {} ignoré en {} : le bloc posé ({}) porte une block entity {} ; contenu : {}",
				savedType, pos.toShortString(), state, actualType, data);
			return true;
		}
		if (!operatorData && blockEntity.getType().onlyOpCanSetNbt()) {
			SpaceCraft.LOGGER.warn("Données de block entity {} ignorées en {} : réservées aux opérateurs, et le désassemblage n'est pas fait par l'un d'eux",
				actualType, pos.toShortString());
			return true;
		}
		ProblemReporter.Collector reporter = new ProblemReporter.Collector(blockEntity.problemPath());
		try {
			blockEntity.loadWithComponents(TagValueInput.create(reporter, level.registryAccess(), data));
			blockEntity.setChanged();
		} catch (RuntimeException e) {
			SpaceCraft.LOGGER.error("Échec de restauration de la block entity en {} ({}) ; NBT : {}", pos.toShortString(), state, data, e);
			return false;
		}
		if (!reporter.isEmpty()) {
			// Contenu partiellement relu (objet d'un mod retiré…) : visible du joueur, NBT d'origine dans le journal.
			SpaceCraft.LOGGER.error("Restauration incomplète de la block entity en {} ({}) :\n{}\nNBT d'origine : {}",
				pos.toShortString(), state, reporter.getTreeReport(), data);
			return false;
		}
		return true;
	}

	/**
	 * Positions et états tournés ; null si un bloc ne peut pas être représenté dans l'orientation visée. Un NBT
	 * de block entity sans block entity pour le recevoir (sauvegarde ancienne) est ignoré avec un avertissement. {@code raised} :
	 * hauteur arrondie à la case du dessus (à un millième près) au lieu de la plus proche.
	 */
	private static @Nullable List<Placement> planPlacements(ShipEntity ship, ShipBlockStorage storage, ShipTransform transform,
			AxisRotation rotation, boolean raised, BlockState[] unrotatable, BlockPos[] anchors) {
		List<Placement> placements = new ArrayList<>(storage.blockCount());
		BlockPos[] anchorLocal = new BlockPos[1];
		BlockPos[] anchorWorld = new BlockPos[1];
		boolean[] failed = new boolean[1];
		Vector3dc center = transform.centerOfMass();
		Vector3dc position = transform.position();
		storage.forEachBlock((x, y, z, state) -> {
			if (failed[0]) {
				return;
			}
			if (anchorLocal[0] == null) {
				// Centre du premier bloc dans la pose « redressée » : x + M·(p + ½ − c).
				Vector3d world = rotation.transform(x + 0.5 - center.x(), y + 0.5 - center.y(), z + 0.5 - center.z(), new Vector3d()).add(position);
				anchorLocal[0] = new BlockPos(x, y, z);
				anchorWorld[0] = BlockPos.containing(world.x, raised ? Math.ceil(world.y - 0.5 - 1.0e-3) : world.y, world.z);
			}
			BlockState rotated = rotate(state, rotation);
			if (rotated == null) {
				failed[0] = true;
				unrotatable[0] = state;
				return;
			}
			BlockPos offset = rotation.apply(x - anchorLocal[0].getX(), y - anchorLocal[0].getY(), z - anchorLocal[0].getZ());
			BlockPos local = new BlockPos(x, y, z);
			CompoundTag data = storage.getBlockEntityData(local);
			if (data != null && !rotated.hasBlockEntity()) {
				SpaceCraft.LOGGER.warn("Vaisseau {} : NBT de block entity orphelin en {} ({} n'en a pas), ignoré : {}",
					ship.getId(), local.toShortString(), rotated, data);
				data = null;
			}
			data = rotateData(state, data, rotation);
			placements.add(new Placement(anchorWorld[0].offset(offset), rotated, data, storage.getConstructionState(local),
				storage.getVanillaWear(local), storage.getPaint(local)));
		});
		anchors[0] = anchorLocal[0];
		anchors[1] = anchorWorld[0];
		return failed[0] ? null : placements;
	}

	/**
	 * Point local transformé par la pose redressée du désassemblage, celle qui pose chaque bloc local {@code p} en
	 * {@code ancreMonde + M·(p − ancreLocale)} : un point continu {@code q} y va en
	 * {@code ancreMonde + ½ + M·(q − ancreLocale − ½)} (le centre d'un bloc va au centre du bloc posé).
	 */
	private static Vec3 snappedPoint(Vec3 local, AxisRotation rotation, BlockPos anchorLocal, BlockPos anchorWorld) {
		Vector3d offset = rotation.transform(local.x - anchorLocal.getX() - 0.5, local.y - anchorLocal.getY() - 0.5, local.z - anchorLocal.getZ() - 0.5,
			new Vector3d());
		return new Vec3(anchorWorld.getX() + 0.5 + offset.x, anchorWorld.getY() + 0.5 + offset.y, anchorWorld.getZ() + 0.5 + offset.z);
	}

	/**
	 * Réglages d'un bloc tourné avec sa grille (désassemblage, fusion), {@code state} étant son état d'avant le tour : ceux qui sont en
	 * axes de grille tournent aussi, c'est-à-dire les dimensions du champ d'un générateur de gravité, le décalage et la rotation d'un
	 * projecteur, et le sens de l'axe d'une charnière. La boîte du capteur, dans le repère de son modèle, suit déjà le bloc.
	 * {@code data} n'est jamais modifié.
	 */
	public static @Nullable CompoundTag rotateData(BlockState state, @Nullable CompoundTag data, AxisRotation rotation) {
		if (data == null) {
			return null;
		}
		if (state.getBlock() instanceof GravityGeneratorBlock) {
			return GravityGeneratorBlockEntity.rotated(data, rotation);
		}
		if (state.getBlock() instanceof ProjectorBlock) {
			return ProjectorBlockEntity.rotated(data, SEBlock.facing(state), rotation);
		}
		if (state.getBlock() instanceof JointBase) {
			return JointBaseBlockEntity.rotated(data, state, rotation);
		}
		return data;
	}

	/**
	 * Tourne un état de bloc. Autour de la verticale, on délègue à {@code BlockState.rotate}. Pour un
	 * basculement, seules les propriétés d'orientation connues (axe, direction 6 faces) sont transformables :
	 * tout autre propriété (moitié d'escalier, type de dalle…) rend la rotation impossible. Porte coulissante : une ancienne
	 * porte d'une case ({@code half=single}) se bascule ; une moitié de porte de 2 blocs non (sa moitié haute doit rester
	 * au-dessus : lacet seulement, P7_DESIGN §9.6).
	 */
	public static @Nullable BlockState rotate(BlockState state, AxisRotation rotation) {
		if (state.getBlock() instanceof OrientedBlock oriented) {
			// Blocs à 24 orientations (formes d'armure, porte de hangar et son rideau, blocs à empreinte, blocs à face et roulis, panneaux
			// solaires) : lacet et basculement, autres propriétés gardées, orientation canonique. Un bloc à face et roulis face vers le haut
			// ou le bas prend ainsi un roulis au lacet (FACING_ROLL_DESIGN, risque 2) ; un panneau solaire garde la direction qu'il avait à
			// bord (avant, il restait face vers le haut).
			return oriented.rotated(state, rotation);
		}
		Rotation yaw = rotation.asYawRotation();
		if (yaw != null) {
			return state.rotate(yaw);
		}
		BlockState result = state;
		for (Property<?> property : state.getProperties()) {
			if (property == BlockStateProperties.AXIS) {
				result = result.setValue(BlockStateProperties.AXIS, rotation.apply(state.getValue(BlockStateProperties.AXIS)));
			} else if (property == BlockStateProperties.FACING) {
				result = result.setValue(BlockStateProperties.FACING, rotation.apply(state.getValue(BlockStateProperties.FACING)));
			} else if (property == BlockStateProperties.HORIZONTAL_FACING) {
				Direction facing = rotation.apply(state.getValue(BlockStateProperties.HORIZONTAL_FACING));
				if (facing.getAxis().isVertical()) {
					return null;
				}
				result = result.setValue(BlockStateProperties.HORIZONTAL_FACING, facing);
			} else if (property == BlockStateProperties.FACING_HOPPER) {
				Direction facing = rotation.apply(state.getValue(BlockStateProperties.FACING_HOPPER));
				if (facing == Direction.UP) {
					return null;
				}
				result = result.setValue(BlockStateProperties.FACING_HOPPER, facing);
			} else if (PIPE_DIRECTIONS.containsKey(property)) {
				// Connexions par face (tube de convoyeur, P8 lot C) : la valeur d'une face passe à la face tournée, qui doit exister.
				BooleanProperty target = PipeBlock.PROPERTY_BY_DIRECTION.get(rotation.apply(PIPE_DIRECTIONS.get(property)));
				if (!state.hasProperty(target)) {
					return null;
				}
				result = result.setValue(target, state.getValue((BooleanProperty) property));
			} else if (property == SlidingDoorBlock.HALF) {
				if (SlidingDoorBlock.isTall(state)) {
					return null;
				}
			} else if (!NEUTRAL_PROPERTIES.contains(property)) {
				return null;
			}
		}
		return result;
	}
}
