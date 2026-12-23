package com.spacecraft.ship.assembly;

import com.spacecraft.SpaceCraft;
import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.block.ship.MergeBlock;
import com.spacecraft.content.blockentity.ship.ConnectorBlockEntity;
import com.spacecraft.content.blockentity.ship.MergeBlockEntity;
import com.spacecraft.gps.GpsRegistry;
import com.spacecraft.network.payload.ShipMergePayload;
import com.spacecraft.pressure.ship.RoomOxygenList;
import com.spacecraft.pressure.ship.ShipRoomManager;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.ShipOwnership;
import com.spacecraft.ship.ShipRegistry;
import com.spacecraft.ship.ShipSaves;
import com.spacecraft.ship.ShipSettings;
import com.spacecraft.ship.attach.AttachFrames;
import com.spacecraft.ship.attach.CarriedEntities;
import com.spacecraft.ship.attach.ServerShipAttachments;
import com.spacecraft.ship.attach.ShipAttachable;
import com.spacecraft.ship.attach.ShipAttachment;
import com.spacecraft.ship.attach.ShipLocalCollider;
import com.spacecraft.ship.control.PilotInput;
import com.spacecraft.ship.dock.ClusterMass;
import com.spacecraft.ship.dock.DockLink;
import com.spacecraft.ship.dock.DockingService;
import com.spacecraft.ship.dock.Endpoint;
import com.spacecraft.ship.joint.JointBases;
import com.spacecraft.ship.dock.ShipCluster;
import com.spacecraft.ship.interact.ShipBreakTracker;
import com.spacecraft.ship.math.AxisRotation;
import com.spacecraft.ship.math.ShipTransform;
import com.spacecraft.ship.storage.ExtractedBlocks;
import com.spacecraft.ship.storage.ImportedBlock;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.survival.respawn.RespawnService;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLevelEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.networking.v1.PlayerLookup;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix3d;
import org.joml.Quaterniond;
import org.joml.Quaterniondc;
import org.joml.Vector3d;
import org.jspecify.annotations.Nullable;

/**
 * Fusion de deux vaisseaux par leurs blocs de fusion (P8_DESIGN §6.5, §6.6, lot C). En phase de topologie, après les
 * scissions : deux blocs de fusion fonctionnels de vaisseaux différents, faces avant opposées, centres des faces à au plus
 * {@link ShipSettings#mergeCaptureDistance}, orientation relative à au plus {@link ShipSettings#mergeCaptureAngleDeg} d'une
 * rotation axiale, quasi immobiles l'un par rapport à l'autre : un décompte commence (état {@code merge = aligning} des deux
 * blocs, HUD « fusion… ») ; après {@link ShipSettings#mergeAlignTicks} ticks consécutifs, l'absorbé est réécrit dans le repère
 * du survivant par une application entière {@code p_S = M·(p_A − a) + (s + d)} (D10). Un décompte interrompu repart de zéro.
 *
 * <p>Survivant : le vaisseau ancré, sinon le plus grand, puis le plus petit UUID. Refus (message aux occupants, nouvel
 * essai de la paire après {@value #REFUSAL_COOLDOWN_TICKS} ticks) : blocs qui se chevauchent, état non tournable, plus de
 * {@link ShipSettings#MAX_BLOCKS} blocs (réglage {@code ships.max_blocks} ; 0 : pas de limite), pose recalée trop loin de la
 * pose réelle, joueur ou entité à bord obstrué, vaisseaux de deux propriétaires non alliés (protection active,
 * {@link ShipOwnership#sameCrew}), ou déjà membres d'un même groupe amarré. Un seul des deux a un propriétaire (protection
 * active) : la fusion a lieu et le vaisseau fusionné garde ce propriétaire, même si le survivant était public (audit du
 * 2026-12-05, 2.C1). Thread du serveur.
 */
public final class MergeService {
	/** Vitesse relative maximale au centre des faces (m/s) et vitesse angulaire relative maximale (rad/s). */
	public static final double MAX_RELATIVE_SPEED = 0.5;
	public static final double MAX_RELATIVE_ANGULAR = 0.05;
	/** Écart toléré à la transaction entre la pose réelle de l'absorbé et sa pose recalée (blocs, degrés). */
	public static final double MAX_SNAP_DISTANCE = 0.6;
	public static final double MAX_SNAP_ANGLE_DEG = 10.0;
	/** Délai (ticks) avant de retenter une paire refusée. */
	public static final int REFUSAL_COOLDOWN_TICKS = 100;

	/** Issue d'une fusion. */
	public enum Result {
		MERGED("done"),
		OVERLAP("refused.overlap"),
		ORIENTATION("refused.orientation"),
		TOO_LARGE("refused.too_large"),
		UNROTATABLE("refused.unrotatable"),
		DENIED("refused.denied"),
		/** Un seul côté possédé, aucun pilote du côté public qui puisse modifier le côté possédé (audit du 2026-12-05, 2.C1). */
		UNPILOTED("refused.unpiloted"),
		OBSTRUCTED("refused.obstructed"),
		DOCKED("refused.docked"),
		INVALID("refused.orientation");

		private final String key;

		Result(String key) {
			this.key = key;
		}

		/** Message aux occupants ; {@link #TOO_LARGE} porte la limite du moment ({@code ships.max_blocks}, jamais 0 dans ce cas). */
		public Component message() {
			return this == TOO_LARGE ? Component.translatable("message.spacecraft.merge." + key, ShipSettings.MAX_BLOCKS.get())
				: Component.translatable("message.spacecraft.merge." + key);
		}
	}

	/** Partenaire d'un décompte d'alignement : vaisseau et position locale de son bloc de fusion. */
	public record PartnerKey(UUID ship, long pos) {
	}

	/** Bloc de fusion fonctionnel d'un vaisseau, pour ce tick. */
	record End(ShipEntity ship, BlockPos pos, Direction facing, MergeBlockEntity blockEntity) {
		PartnerKey key() {
			return new PartnerKey(ship.getUUID(), pos.asLong());
		}

		Vector3d faceCenterWorld(Vector3d dest) {
			return ship.getTransform().localToWorld(pos.getX() + 0.5 + 0.5 * facing.getStepX(), pos.getY() + 0.5 + 0.5 * facing.getStepY(),
				pos.getZ() + 0.5 + 0.5 * facing.getStepZ(), dest);
		}
	}

	private static final class LevelState {
		final MergeIndex index = new MergeIndex();
		final Map<Set<PartnerKey>, Long> refusedUntil = new HashMap<>();
		/** Vaisseaux dont un bloc de fusion compte un alignement (HUD). */
		final Set<UUID> aligning = new HashSet<>();
	}

	private static final Map<ServerLevel, LevelState> LEVELS = new IdentityHashMap<>();

	/** Compteurs (tests, débogage). */
	public static int merges;
	public static int refusals;
	public static @Nullable Result lastResult;
	public static long lastMergeNanos;

	private MergeService() {
	}

	/** Nettoyage par niveau et à l'arrêt (la phase est inscrite par {@link ShipSplitter#initialize}). */
	public static void initialize() {
		ServerLevelEvents.UNLOAD.register((server, level) -> LEVELS.remove(level));
		ServerLifecycleEvents.SERVER_STOPPED.register(server -> LEVELS.clear());
	}

	private static LevelState state(ServerLevel level) {
		return LEVELS.computeIfAbsent(level, l -> new LevelState());
	}

	/** Un bloc de fusion de ce vaisseau compte un alignement (HUD « fusion… »). */
	public static boolean isAligning(ShipEntity ship) {
		LevelState state = ship.level() instanceof ServerLevel level ? LEVELS.get(level) : null;
		return state != null && state.aligning.contains(ship.getUUID());
	}

	private static boolean usable(ShipEntity ship, ServerLevel level) {
		return !ship.isRemoved() && !ship.isStaleCopy() && !ship.isUnreadable() && ship.level() == level;
	}

	// --- Détection (§6.5) --------------------------------------------------------------------------

	/** Phase de topologie, après les scissions : décomptes d'alignement, puis fusions (une par vaisseau et par tick). */
	public static void tick(ServerLevel level) {
		LevelState state = LEVELS.get(level);
		if (state == null && ShipManager.get(level).size() < 2) {
			return;
		}
		state = state(level);
		long now = level.getGameTime();
		state.refusedUntil.values().removeIf(until -> until <= now);
		List<End> ends = new ArrayList<>();
		for (ShipEntity ship : ShipManager.get(level).ships()) {
			if (!usable(ship, level)) {
				continue;
			}
			for (MergeBlockEntity blockEntity : state.index.of(ship)) {
				BlockState blockState = ship.getBlockState(blockEntity.getBlockPos());
				if (!blockEntity.isRemoved() && blockState.getBlock() instanceof MergeBlock) {
					ends.add(new End(ship, blockEntity.getBlockPos(), SEBlock.facing(blockState), blockEntity));
				}
			}
		}
		Set<MergeBlockEntity> counted = java.util.Collections.newSetFromMap(new IdentityHashMap<>());
		List<End[]> ready = new ArrayList<>();
		Vector3d centerA = new Vector3d();
		Vector3d centerB = new Vector3d();
		for (int i = 0; i < ends.size(); i++) {
			End a = ends.get(i);
			if (counted.contains(a.blockEntity()) || !a.blockEntity().isWorking()) {
				continue;
			}
			for (int j = i + 1; j < ends.size(); j++) {
				End b = ends.get(j);
				if (a.ship() == b.ship() || counted.contains(b.blockEntity()) || !b.blockEntity().isWorking()
					|| !a.ship().getWorldBounds().inflate(1.0).intersects(b.ship().getWorldBounds())) {
					continue;
				}
				a.faceCenterWorld(centerA);
				b.faceCenterWorld(centerB);
				if (centerA.distance(centerB) > ShipSettings.mergeCaptureDistance
					|| alignment(a.ship().getTransform().rotation(), a.facing(), b.ship().getTransform().rotation(), b.facing(),
						Math.toRadians(ShipSettings.mergeCaptureAngleDeg)) == null
					|| !slow(a.ship(), b.ship(), centerA)) {
					continue;
				}
				counted.add(a.blockEntity());
				counted.add(b.blockEntity());
				int ticksA = a.blockEntity().countAligned(b.key());
				int ticksB = b.blockEntity().countAligned(a.key());
				setVisible(a, MergeBlock.MergeState.ALIGNING);
				setVisible(b, MergeBlock.MergeState.ALIGNING);
				if (Math.min(ticksA, ticksB) >= ShipSettings.mergeAlignTicks && !state.refusedUntil.containsKey(Set.of(a.key(), b.key()))) {
					ready.add(new End[] {a, b});
				}
				break;
			}
		}
		state.aligning.clear();
		for (End end : ends) {
			if (!counted.contains(end.blockEntity())) {
				if (end.blockEntity().alignedTicks() > 0) {
					end.blockEntity().resetAlignment();
				}
				setVisible(end, MergeBlock.MergeState.IDLE);
			} else {
				state.aligning.add(end.ship().getUUID());
			}
		}
		Set<ShipEntity> done = java.util.Collections.newSetFromMap(new IdentityHashMap<>());
		for (End[] pair : ready) {
			if (done.contains(pair[0].ship()) || done.contains(pair[1].ship()) || !usable(pair[0].ship(), level) || !usable(pair[1].ship(), level)) {
				continue;
			}
			if (ShipSplitter.splitPending(pair[0].ship()) || ShipSplitter.splitPending(pair[1].ship())) {
				// Scission en cours (file plafonnée ou retraits pas encore examinés, multijoueur, audit 5.H3) : la fusion attend qu'elle
				// soit finie, sinon les morceaux encore solidaires seraient soudés pour de bon au survivant. Un morceau seulement reporté
				// par la garde ne la retient pas (contre-revue du lot D, BL2).
				continue;
			}
			Result result = merge(pair[0], pair[1]);
			done.add(pair[0].ship());
			done.add(pair[1].ship());
			if (result != Result.MERGED) {
				state.refusedUntil.put(Set.of(pair[0].key(), pair[1].key()), now + REFUSAL_COOLDOWN_TICKS);
				pair[0].blockEntity().resetAlignment();
				pair[1].blockEntity().resetAlignment();
			}
		}
	}

	/**
	 * Alignement de deux blocs de fusion (logique pure) : rotation axiale {@code M} (repère local de A → repère local de S) la
	 * plus proche de l'orientation relative {@code q_S⁻¹·q_A}, si elle en est à moins de {@code maxAngle} (radians) et si elle
	 * oppose les faces avant ({@code M·d_A = −d_S}) ; sinon null.
	 */
	public static @Nullable AxisRotation alignment(Quaterniondc rotationS, Direction facingS, Quaterniondc rotationA, Direction facingA,
			double maxAngle) {
		Quaterniond relative = new Quaterniond(rotationS).conjugate().mul(rotationA).normalize();
		AxisRotation rotation = AxisRotation.nearest(relative);
		if (rotation.apply(facingA) != facingS.getOpposite() || angle(relative, rotation.toQuaternion()) > maxAngle) {
			return null;
		}
		return rotation;
	}

	/** Angle (radians) entre deux orientations. */
	public static double angle(Quaterniondc a, Quaterniondc b) {
		double dot = Math.abs(a.x() * b.x() + a.y() * b.y() + a.z() * b.z() + a.w() * b.w());
		return 2.0 * Math.acos(Math.min(1.0, dot));
	}

	private static boolean slow(ShipEntity a, ShipEntity b, Vector3d point) {
		Vector3d va = pointVelocity(a, point, new Vector3d());
		Vector3d vb = pointVelocity(b, point, new Vector3d());
		double angular = new Vector3d(a.getAngularVelocity()).sub(b.getAngularVelocity()).length();
		return va.distance(vb) <= MAX_RELATIVE_SPEED && angular <= MAX_RELATIVE_ANGULAR;
	}

	private static Vector3d pointVelocity(ShipEntity ship, Vector3d point, Vector3d dest) {
		Vector3d lever = new Vector3d(point).sub(ship.getTransform().position());
		return dest.set(ship.getAngularVelocity()).cross(lever).add(ship.getVelocity());
	}

	/** État visible du bloc de fusion (écrit seulement s'il change : même bloc, même forme, ni réveil ni coque). */
	private static void setVisible(End end, MergeBlock.MergeState wanted) {
		BlockState current = end.ship().getBlockState(end.pos());
		if (current.getBlock() instanceof MergeBlock && current.getValue(MergeBlock.MERGE) != wanted) {
			end.ship().setBlockState(end.pos(), current.setValue(MergeBlock.MERGE, wanted));
		}
	}

	// --- Transaction (§6.6) ------------------------------------------------------------------------

	private record Seated(ServerPlayer player, BlockPos seat, boolean controller) {
	}

	private record Attached(ServerPlayer player, Vec3 feet, float yaw, float pitch, Vec3 velocity, boolean onGround) {
	}

	/** Fusionne les vaisseaux de deux blocs de fusion alignés (survivant choisi ici). */
	static Result merge(End first, End second) {
		boolean firstSurvives = survives(first.ship(), second.ship());
		End s = firstSurvives ? first : second;
		End a = firstSurvives ? second : first;
		return merge(s.ship(), s.pos(), a.ship(), a.pos());
	}

	/** Le vaisseau {@code a} survit-il à une fusion avec {@code b} ? Ancré, sinon le plus grand, puis le plus petit UUID. */
	static boolean survives(ShipEntity a, ShipEntity b) {
		if (a.isAnchored() != b.isAnchored()) {
			return a.isAnchored();
		}
		int countA = a.getStorage().blockCount();
		int countB = b.getStorage().blockCount();
		if (countA != countB) {
			return countA > countB;
		}
		return a.getUUID().compareTo(b.getUUID()) < 0;
	}

	/**
	 * Fusion de {@code absorbed} dans {@code survivor} par leurs blocs de fusion {@code absorbedBlock} et {@code survivorBlock}
	 * (P8_DESIGN §6.6), sans attendre le décompte (publique pour les tests) : application, pré-validation sans rien modifier
	 * (refus : message aux occupants des deux vaisseaux), fermeture des menus de l'absorbé et instantanés, import des blocs
	 * tournés (NBT des block entities et construction compris) et vitesses par conservation de la quantité de mouvement,
	 * garde anti-duplication, réinstallation des occupants, entités, liens, GPS, liens de réapparition et O2 dans le
	 * survivant, puis retrait de l'absorbé.
	 */
	public static Result merge(ShipEntity survivor, BlockPos survivorBlock, ShipEntity absorbed, BlockPos absorbedBlock) {
		// Appel direct pendant une scission en cours (la phase de topologie, elle, attend) : morceaux décidés détachés d'abord.
		ShipSplitter.finishQueued(survivor);
		ShipSplitter.finishQueued(absorbed);
		long start = System.nanoTime();
		Result result = mergeUnchecked(survivor, survivorBlock, absorbed, absorbedBlock);
		lastResult = result;
		if (result == Result.MERGED) {
			merges++;
			lastMergeNanos = System.nanoTime() - start;
		} else {
			refusals++;
			Component message = result.message();
			ShipSplitter.notifyOccupants(survivor, message);
			ShipSplitter.notifyOccupants(absorbed, message);
			SpaceCraft.LOGGER.info("Fusion de {} dans {} refusée : {}", absorbed.getId(), survivor.getId(), result);
		}
		return result;
	}

	private static Result mergeUnchecked(ShipEntity survivor, BlockPos survivorBlock, ShipEntity absorbed, BlockPos absorbedBlock) {
		if (!(survivor.level() instanceof ServerLevel level) || survivor == absorbed || !usable(survivor, level) || !usable(absorbed, level)) {
			return Result.INVALID;
		}
		BlockState stateS = survivor.getBlockState(survivorBlock);
		BlockState stateA = absorbed.getBlockState(absorbedBlock);
		if (!(stateS.getBlock() instanceof MergeBlock) || !(stateA.getBlock() instanceof MergeBlock)) {
			return Result.INVALID;
		}
		ShipTransform poseS = survivor.getTransform();
		ShipTransform poseA = absorbed.getTransform();
		Direction facingS = SEBlock.facing(stateS);
		AxisRotation rotation = alignment(poseS.rotation(), facingS, poseA.rotation(), SEBlock.facing(stateA), Math.toRadians(MAX_SNAP_ANGLE_DEG));
		if (rotation == null) {
			return Result.ORIENTATION;
		}
		LocalMapping mapping = LocalMapping.merge(rotation, absorbedBlock, survivorBlock, facingS);

		// 2. Pré-validation, sans rien modifier.
		ShipCluster cluster = survivor.dock().cluster();
		if (cluster != null && cluster.contains(absorbed)) {
			return Result.DOCKED;
		}
		if (ShipOwnership.protectionActive(level.getServer()) && !ShipOwnership.sameCrew(survivor, absorbed)) {
			return Result.DENIED;
		}
		if (ShipOwnership.protectionActive(level.getServer()) && !ownedSideConsents(survivor, absorbed)) {
			return Result.UNPILOTED;
		}
		ShipBlockStorage storageS = survivor.getStorage();
		ShipBlockStorage storageA = absorbed.getStorage();
		if (!ShipSettings.fitsShipLimit((long) storageS.blockCount() + storageA.blockCount())) {
			return Result.TOO_LARGE;
		}
		LongOpenHashSet positionsA = ShipSplitter.allPositions(storageA);
		Result[] problem = {null};
		storageA.forEachBlock((x, y, z, state) -> {
			if (problem[0] != null) {
				return;
			}
			if (!storageS.getBlockState(mapping.apply(new BlockPos(x, y, z))).isAir()) {
				problem[0] = Result.OVERLAP;
			} else if (ShipDisassembler.rotate(state, rotation) == null) {
				problem[0] = Result.UNROTATABLE;
			}
		});
		if (problem[0] != null) {
			return problem[0];
		}
		if (snapDeviation(poseS, poseA, storageA, mapping) > MAX_SNAP_DISTANCE) {
			return Result.ORIENTATION;
		}
		List<ServerPlayer> attachedA = ServerShipAttachments.attachedTo(absorbed);
		List<CarriedEntities.Traveller> carried = CarriedEntities.snapshot(absorbed);
		LocalMapping inverse = mapping.inverse();
		for (ServerPlayer player : attachedA) {
			ShipAttachment attachment = ShipAttachable.of(player);
			if (attachment != null && !freeAfterMerge(storageS, storageA, rotation, inverse, AttachFrames.localBox(player, mapping.apply(attachment.feet)))) {
				return Result.OBSTRUCTED;
			}
		}
		for (ServerPlayer player : ServerShipAttachments.attachedTo(survivor)) {
			ShipAttachment attachment = ShipAttachable.of(player);
			if (attachment != null && !freeAfterMerge(storageS, storageA, rotation, inverse, AttachFrames.localBox(player, attachment.feet))) {
				return Result.OBSTRUCTED;
			}
		}
		for (CarriedEntities.Traveller traveller : carried) {
			if (!freeAfterMerge(storageS, storageA, rotation, inverse, AttachFrames.localBox(traveller.entity(), mapping.apply(traveller.feet())))) {
				return Result.OBSTRUCTED;
			}
		}

		// 3. Menus de l'absorbé fermés, état vivant recopié ; instantanés.
		ShipSplitter.closeMenus(level, absorbed, positionsA);
		absorbed.flushBlockEntities();
		ExtractedBlocks extracted = absorbed.copyBlocks(positionsA);
		long now = level.getGameTime();
		List<Seated> seated = new ArrayList<>();
		List<Entity> released = new ArrayList<>();
		int controller = absorbed.seats().controllerId();
		for (int id : absorbed.seats().occupantIds()) {
			BlockPos seat = absorbed.seats().seatOf(id);
			Entity entity = level.getEntity(id);
			if (seat != null && entity instanceof ServerPlayer player && player.isAlive() && !player.isRemoved() && player.getVehicle() == absorbed) {
				seated.add(new Seated(player, seat.immutable(), id == controller));
			} else if (entity != null) {
				released.add(entity);
			}
		}
		List<Attached> attached = new ArrayList<>();
		for (ServerPlayer player : attachedA) {
			ShipAttachment attachment = ShipAttachable.of(player);
			if (attachment != null && player.isAlive()) {
				attached.add(new Attached(player, attachment.feet, attachment.yaw, attachment.pitch, attachment.velocity, attachment.onGround));
			}
		}
		ShipRoomManager roomsA = absorbed.existingRooms();
		RoomOxygenList oxygen = roomsA == null ? RoomOxygenList.EMPTY : ShipRoomManager.mapSeeds(roomsA.snapshot(), mapping);
		PilotInput input = absorbed.control().inputAt(now);
		List<ClusterMass.MemberMotion> motions = List.of(motion(survivor), motion(absorbed));

		// 5. Import des blocs tournés dans le survivant (tout est validé avant d'écrire).
		List<ImportedBlock> blocks = new ArrayList<>(extracted.blockCount());
		for (ImportedBlock block : extracted.blocks()) {
			// Usure vanilla et peinture : indépendantes de l'orientation, elles suivent le bloc pivoté.
			blocks.add(new ImportedBlock(mapping.apply(block.local()), ShipDisassembler.rotate(block.state(), rotation),
				ShipDisassembler.rotateData(block.state(), block.blockEntityData(), rotation), block.construction(), block.vanillaWear(), block.paint()));
		}
		if (!survivor.importBlocks(blocks)) {
			SpaceCraft.LOGGER.error("Fusion de {} dans {} : import refusé après validation ; rien n'est modifié", absorbed.getUUID(), survivor.getUUID());
			return Result.INVALID;
		}
		// Audit du 2026-12-05 (2.C1) : un vaisseau possédé ne devient jamais public par fusion. Survivant sans propriétaire
		// (station assemblée par commande, ancien vaisseau) : il prend celui de l'absorbé, sinon n'importe qui pourrait
		// désassembler le tout et en hériter. Protection inactive (solo) : rien ne change.
		boolean inherited = survivor.owner() == null && absorbed.owner() != null && ShipOwnership.protectionActive(level.getServer());
		if (inherited) {
			survivor.setOwner(absorbed.owner(), absorbed.ownerName());
			SpaceCraft.LOGGER.info("Fusion de {} dans {} : le vaisseau fusionné prend le propriétaire de l'absorbé ({})", absorbed.getId(),
				survivor.getId(), absorbed.ownerName() != null ? absorbed.ownerName() : absorbed.owner());
		}
		// Remorquage (contre-revue) : une prise de patin sur la construction articulée de l'un des deux vaisseaux, par un remorqueur
		// qui n'est pas de son équipage, est relâchée avant que la fusion n'y fasse entrer un vaisseau jamais vérifié (tête absorbée
		// par un tiers, ou qui en absorbe un) ; l'absorbé a encore ses liens. Protection inactive : pas de saisie.
		if (ShipOwnership.protectionActive(level.getServer())) {
			DockingService docking = DockingService.get(level);
			docking.releaseForeignHolds(survivor);
			docking.releaseForeignHolds(absorbed);
		}
		// 4. Garde anti-duplication : une copie de l'absorbé d'avant la fusion sera périmée à son chargement.
		ShipRegistry registry = ShipRegistry.get(level.getServer());
		registry.markAbsorbed(absorbed.getUUID(), survivor.getUUID(), rotation, mapping.offset(), absorbed.transitEpoch(), now);
		applyMergedVelocity(survivor, motions);

		// 6-7. Réinstallation dans le survivant (avant le retrait de l'absorbé : aucun détachement intermédiaire).
		for (Seated entry : seated) {
			entry.player().removeVehicle();
			ServerShipAttachments.cancelSeatExit(entry.player());
			ShipBreakTracker.abort(entry.player());
		}
		for (Entity entity : released) {
			entity.removeVehicle();
		}
		for (Seated entry : seated) {
			BlockPos seat = mapping.apply(entry.seat());
			boolean hadPilot = survivor.seats().controllerId() != -1;
			if (!survivor.reseatAfterTransit(entry.player(), seat)) {
				SpaceCraft.LOGGER.warn("Fusion de {} dans {} : {} n'a pas pu être rassis en {}", absorbed.getId(), survivor.getId(),
					entry.player().getScoreboardName(), seat.toShortString());
			} else if (entry.controller() && !hadPilot) {
				survivor.control().setInput(input, now);
			}
		}
		for (Attached entry : attached) {
			float[] view = ShipRelocations.mapView(mapping, entry.yaw(), entry.pitch());
			if (!ServerShipAttachments.serverAttach(entry.player(), survivor, mapping.apply(entry.feet()), view[0], view[1],
				mapping.applyDirection(entry.velocity()), entry.onGround())) {
				SpaceCraft.LOGGER.warn("Fusion de {} dans {} : {} n'a pas pu être attaché en {}", absorbed.getId(), survivor.getId(),
					entry.player().getScoreboardName(), mapping.apply(entry.feet()));
			}
		}
		CarriedEntities.release(absorbed, carried);
		for (CarriedEntities.Traveller traveller : carried) {
			Entity entity = traveller.entity();
			if (!entity.isRemoved() && !CarriedEntities.reattach(entity, survivor, mapping.apply(traveller.feet()),
				mapping.applyDirection(traveller.velocity()), traveller.onGround())) {
				SpaceCraft.LOGGER.warn("Fusion de {} dans {} : {} n'a pas pu être rattachée", absorbed.getId(), survivor.getId(), entity);
			}
		}
		List<DockLink> movedLinks = moveLinks(level, absorbed, survivor, mapping);
		int links = movedLinks.size();
		if (ShipOwnership.protectionActive(level.getServer())) {
			// Audit du 2026-12-05 (2.C1) : liens repris de l'absorbé (tous ceux du survivant s'il vient de prendre un propriétaire)
			// vers un vaisseau non allié au propriétaire du vaisseau fusionné : déverrouillés. Remorquage (revue M2) : une prise de
			// patin sur le survivant lui-même aussi (la fusion libère le vaisseau saisi, qu'il absorbe ou soit absorbé) ; déjà
			// relâchée plus haut avec toute sa construction, sauf si le survivant vient de prendre le propriétaire de l'absorbé.
			DockingService.get(level).unlockForeignLinks(survivor,
				inherited ? link -> true : link -> movedLinks.contains(link) || DockingService.isHeldDeck(survivor, link));
		}
		GpsRegistry.get(level.getServer()).relocate(absorbed.getUUID(), survivor.getUUID(), pos -> true, mapping);
		RespawnService.relocateLinks(level.getServer(), absorbed.getUUID(), survivor, pos -> true, mapping);
		if (!oxygen.isEmpty()) {
			survivor.rooms().loadDeposits(oxygen);
		}
		// Les deux blocs de fusion, désormais voisins dans le survivant, retournent au repos.
		resetMergeBlock(survivor, survivorBlock);
		resetMergeBlock(survivor, mapping.apply(absorbedBlock));
		registry.update(survivor);

		// 8. Indice de rendu hérité aux joueurs qui suivent l'absorbé, blocs du survivant diffusés, puis retrait de l'absorbé.
		sendMergeHint(absorbed, survivor, mapping);
		survivor.flushBlockChangesNow();
		int count = extracted.blockCount();
		// Là où l'absorbé est encore sur disque reste chargé jusqu'à l'écriture du survivant, épinglé jusque-là : un arrêt brutal ne
		// perd pas ses blocs (audit du 2026-12-05, lot F).
		ShipSaves.onMerged(absorbed, survivor);
		absorbed.discard();
		DockingService.get(level).markDirty();
		ShipSplitter.notifyOccupants(survivor, Result.MERGED.message());
		SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "Vaisseau %d (%s) absorbé par %d (%s) : %d blocs, rotation %d, décalage %s ; "
				+ "%d blocs, %.0f kg, v = %.3f m/s ; %d assis, %d attaché(s), %d entité(s), %d lien(s)", absorbed.getId(), absorbed.getUUID(),
			survivor.getId(), survivor.getUUID(), count, rotation.index(), mapping.offset().toShortString(), survivor.getStorage().blockCount(),
			survivor.getMass(), survivor.getVelocity().length(), seated.size(), attached.size(), carried.size(), links));
		return Result.MERGED;
	}

	/** Écart maximal (blocs) entre la position réelle des coins de l'absorbé et leur position recalée dans le survivant. */
	static double snapDeviation(ShipTransform poseS, ShipTransform poseA, ShipBlockStorage storageA, LocalMapping mapping) {
		var bounds = storageA.bounds();
		if (bounds == null) {
			return 0.0;
		}
		double worst = 0.0;
		for (int corner = 0; corner < 8; corner++) {
			Vec3 local = new Vec3((corner & 1) == 0 ? bounds.minX() : bounds.maxX() + 1, (corner & 2) == 0 ? bounds.minY() : bounds.maxY() + 1,
				(corner & 4) == 0 ? bounds.minZ() : bounds.maxZ() + 1);
			worst = Math.max(worst, poseA.toWorld(local).distanceTo(poseS.toWorld(mapping.apply(local))));
		}
		return worst;
	}

	/**
	 * La boîte (repère du survivant) est-elle libre une fois l'absorbé importé ? Blocs du survivant, et blocs de l'absorbé
	 * ramenés par l'application (états tournés), dans une copie locale de la seule zone de la boîte.
	 */
	private static boolean freeAfterMerge(ShipBlockStorage storageS, ShipBlockStorage storageA, AxisRotation rotation, LocalMapping inverse, AABB box) {
		ShipBlockStorage preview = new ShipBlockStorage();
		int minX = (int) Math.floor(box.minX) - 1;
		int minY = (int) Math.floor(box.minY) - 1;
		int minZ = (int) Math.floor(box.minZ) - 1;
		int maxX = (int) Math.floor(box.maxX) + 1;
		int maxY = (int) Math.floor(box.maxY) + 1;
		int maxZ = (int) Math.floor(box.maxZ) + 1;
		for (int x = minX; x <= maxX; x++) {
			for (int y = minY; y <= maxY; y++) {
				for (int z = minZ; z <= maxZ; z++) {
					BlockPos pos = new BlockPos(x, y, z);
					BlockState state = storageS.getBlockState(pos);
					if (state.isAir()) {
						BlockState fromA = storageA.getBlockState(inverse.apply(pos));
						state = fromA.isAir() ? fromA : ShipDisassembler.rotate(fromA, rotation);
					}
					if (state != null && !state.isAir()) {
						preview.setBlockState(pos, state);
					}
				}
			}
		}
		return ShipLocalCollider.isFree(preview, box);
	}

	private static ClusterMass.MemberMotion motion(ShipEntity ship) {
		ShipTransform pose = ship.getTransform();
		return new ClusterMass.MemberMotion(ship.getMass(), new Vector3d(pose.position()), new Quaterniond(pose.rotation()),
			ship.getInertia(new Matrix3d()), new Vector3d(ship.getVelocity()), new Vector3d(ship.getAngularVelocity()));
	}

	/**
	 * Vitesses du vaisseau fusionné par conservation de la quantité de mouvement et du moment cinétique (formules de
	 * P8_DESIGN §5.3, {@link ClusterMass#formationVelocity}) ; une station ancrée reste immobile, un vaisseau garé immobile
	 * le reste.
	 */
	static void applyMergedVelocity(ShipEntity survivor, List<ClusterMass.MemberMotion> motions) {
		if (survivor.isAnchored()) {
			return;
		}
		ShipTransform pose = survivor.getTransform();
		ClusterMass.Composite composite = new ClusterMass.Composite(survivor.getMass(), new Vector3d(survivor.getCenterOfMass()),
			survivor.getInertia(new Matrix3d()));
		Vector3d velocity = new Vector3d();
		Vector3d angular = new Vector3d();
		ClusterMass.formationVelocity(motions, composite, pose.position(), pose.rotation(), velocity, angular);
		if (survivor.isParked() && velocity.length() < 1.0e-6 && angular.length() < 1.0e-6) {
			return;
		}
		survivor.setVelocity(velocity);
		survivor.setAngularVelocity(angular);
	}

	/**
	 * Un seul côté possédé (protection active) : la fusion n'a lieu que si un pilote aux commandes (vivant) du groupe du côté
	 * <b>public</b> pourrait modifier le côté possédé ({@link ShipOwnership#pilotMayModify}, même règle que le consentement
	 * d'amarrage, {@code DockPermissions#crewConsents}). Sinon un étranger pilotant un vaisseau public (ouvert à tous) le
	 * collerait au bloc de fusion d'un vaisseau possédé : le vaisseau fusionné passe au propriétaire, ses programmes et
	 * minuteries tournent avec ses droits, ses liens sont repris (audit du 2026-12-05, 2.C1). Le pilote du côté possédé ne
	 * compte pas : piloter son vaisseau ne vaut pas accord pour tout vaisseau public qu'un autre amène contre son bloc de fusion
	 * (qui n'a pas d'interrupteur) ; pour absorber un vaisseau public, l'équipage s'assoit dedans. Sans pilote, pas de fusion.
	 * Deux côtés possédés ({@link ShipOwnership#sameCrew}) ou publics : oui.
	 */
	static boolean ownedSideConsents(ShipEntity survivor, ShipEntity absorbed) {
		if ((survivor.owner() == null) == (absorbed.owner() == null)) {
			return true;
		}
		ShipEntity owned = survivor.owner() != null ? survivor : absorbed;
		ShipEntity open = owned == survivor ? absorbed : survivor;
		return ShipOwnership.pilotMayModify(open, owned);
	}

	/**
	 * Liens d'amarrage de l'absorbé : portés par le survivant (bloc et transformation réécrits), et l'autre extrémité réécrite
	 * (vaisseau partenaire, ou connecteur du monde). Un lien entre les deux vaisseaux fusionnés disparaît des deux côtés.
	 * Renvoie les liens ajoutés au survivant.
	 */
	private static List<DockLink> moveLinks(ServerLevel level, ShipEntity absorbed, ShipEntity survivor, LocalMapping mapping) {
		List<DockLink> links = absorbed.dock().removeLinks(link -> true);
		survivor.dock().removeLinks(link -> absorbed.getUUID().equals(link.other().shipOrNull()));
		List<DockLink> moved = new ArrayList<>();
		for (DockLink link : links) {
			switch (link.other()) {
				case Endpoint.ShipEndpoint shipEndpoint -> {
					if (shipEndpoint.ship().equals(survivor.getUUID())) {
						continue;
					}
					DockLink remapped = link.remapSelf(mapping);
					survivor.dock().addLink(remapped);
					moved.add(remapped);
					if (level.getEntity(shipEndpoint.ship()) instanceof ShipEntity partner && !partner.isRemoved()) {
						partner.dock().rekey(absorbed.getUUID(), survivor.getUUID(), mapping,
							candidate -> candidate.kind() == link.kind() && candidate.otherPos().equals(link.selfPos()));
					}
				}
				case Endpoint.WorldEndpoint worldEndpoint -> {
					DockLink remapped = link.remapSelf(mapping);
					survivor.dock().addLink(remapped);
					moved.add(remapped);
					BlockPos pos = worldEndpoint.pos();
					if (worldEndpoint.dimension().equals(level.dimension()) && level.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4) != null
						&& level.getBlockEntity(pos) instanceof ConnectorBlockEntity connector) {
						ConnectorBlockEntity.WorldLink worldLink = connector.worldLink();
						if (worldLink != null && worldLink.ship().equals(absorbed.getUUID())) {
							connector.setWorldLink(new ConnectorBlockEntity.WorldLink(survivor.getUUID(), mapping.apply(worldLink.pos())));
						}
					} else if (link.kind() == DockLink.Kind.JOINT && worldEndpoint.dimension().equals(level.dimension())) {
						// Tête d'une articulation dont la base est dans le monde (P9) : la base suit la tête dans le survivant.
						JointBases.rekeyWorldBase(level, pos, absorbed.getUUID(), survivor.getUUID(), link.selfPos(), mapping);
					}
				}
			}
		}
		return moved;
	}

	private static void resetMergeBlock(ShipEntity ship, BlockPos pos) {
		BlockState state = ship.getBlockState(pos);
		if (state.getBlock() instanceof MergeBlock && state.getValue(MergeBlock.MERGE) != MergeBlock.MergeState.IDLE) {
			ship.setBlockState(pos, state.setValue(MergeBlock.MERGE, MergeBlock.MergeState.IDLE));
		}
		var host = ship.blockEntityHost();
		if (host != null && host.get(pos) instanceof MergeBlockEntity merge) {
			merge.resetAlignment();
		}
	}

	/** Indice de rendu « hérité » aux joueurs qui suivent l'absorbé (avant son retrait). */
	private static void sendMergeHint(ShipEntity absorbed, ShipEntity survivor, LocalMapping mapping) {
		ShipMergePayload payload = new ShipMergePayload(absorbed.getId(), survivor.getId(), mapping);
		for (ServerPlayer player : PlayerLookup.tracking(absorbed)) {
			if (ServerPlayNetworking.canSend(player, ShipMergePayload.TYPE)) {
				ServerPlayNetworking.send(player, payload);
			}
		}
	}
}
