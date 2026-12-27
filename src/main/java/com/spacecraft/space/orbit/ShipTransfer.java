package com.spacecraft.space.orbit;

import com.spacecraft.SpaceCraft;
import com.spacecraft.content.menu.CarriedStacks;
import com.spacecraft.core.TestHooks;
import com.spacecraft.grid.construction.GridDamage;
import com.spacecraft.mixin.PersistentEntitySectionManagerInvoker;
import com.spacecraft.mixin.ServerLevelEntitiesAccessor;
import com.spacecraft.registry.ModAttachments;
import com.spacecraft.registry.ModEntities;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipRegistry;
import com.spacecraft.ship.attach.AttachFrames;
import com.spacecraft.ship.attach.SafeArrival;
import com.spacecraft.ship.attach.ServerShipAttachments;
import com.spacecraft.ship.attach.ShipAnchor;
import com.spacecraft.ship.attach.ShipAttachable;
import com.spacecraft.ship.attach.ShipAttachment;
import com.spacecraft.ship.control.PilotInput;
import com.spacecraft.ship.control.SeatFrame;
import com.spacecraft.ship.interact.ShipBreakTracker;
import com.spacecraft.ship.math.ShipTransform;
import com.spacecraft.ship.physics.ShipPhysics;
import com.spacecraft.space.transit.TransitPlan;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.portal.TeleportTransition;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.joml.Quaterniondc;
import org.joml.Vector3d;
import org.jspecify.annotations.Nullable;

/**
 * Transfert atomique d'un vaisseau et de ses occupants vers une autre dimension (P6B_DESIGN §3.5), dans un seul tick
 * serveur ({@code END_SERVER_TICK}, après le placement de fin de tick des joueurs attachés) :
 * <ol>
 *   <li>instantané des occupants (assis, attachés, en attente de restauration) et de l'entrée du pilote ;</li>
 *   <li>occupants libérés <em>sans déplacement</em> : {@code removeVehicle} pour les assis (pas de position de sortie ni
 *       d'attache debout programmée, que {@code stopRiding} déclencherait), détachement imposé pour les attachés ;</li>
 *   <li>époque de transit suivante, puis {@code Entity#teleport} vanilla du vaisseau : recréation dans la destination
 *       (même UUID, NBT complet : blocs, block entities, vitesses, nom), retrait de l'ancien ; en cas d'échec, retour en
 *       arrière (occupants rassis et ré-attachés sur l'ancien vaisseau) ;</li>
 *   <li>changement de repère ({@code frameRotation} R : celle de la face de la Terre traversée, identité entre tranches) :
 *       orientation {@code R·q}, vitesse {@code R·v} et vitesse angulaire {@code R·ω} (normes conservées) ;</li>
 *   <li>arrivée du vaisseau : entrée recopiée, croisière, tickets, registre ;</li>
 *   <li>joueurs assis téléportés à l'œil de leur poste avec la vitesse du vaisseau et le regard tourné par R, puis rassis au
 *       même poste ;</li>
 *   <li>joueurs attachés téléportés au même point local, avec l'élan de ce point, puis ré-attachés (vitesse locale
 *       reprise) ;</li>
 *   <li>joueurs en attente de restauration téléportés au point de leur ancre, sans annuler l'attente.</li>
 * </ol>
 * Les menus ouverts à bord sont fermés par le retrait de l'ancien vaisseau, après la recopie de son NBT, dans le même
 * tick : aucune fenêtre de duplication.
 *
 * <p>Participants (P8, lot 0) : d'autres systèmes transportent ce qu'ils suivent à bord ({@link TransitParticipant} :
 * entités embarquées au lot D, liens d'amarrage au lot B) ; leur instantané est pris avec celui des occupants, ils sont
 * libérés avec eux et restaurés après eux (depuis la nouvelle pose, déjà tournée), ou remis sur le vaisseau de départ en cas
 * d'échec.
 *
 * <p>Persistance : le chunk de départ reste chargé jusqu'à ce que la copie d'arrivée soit écrite, et le registre des
 * vaisseaux est écrit tout de suite avec la nouvelle époque en attente ({@link TransitSaves}). Si la copie recréée n'a pas
 * été ajoutée à la destination (UUID déjà présent), le vaisseau est recréé à l'identique à son point de départ. Si les entités
 * du chunk d'arrivée ne sont pas visibles ({@link #canArrive}), rien ne commence.
 *
 * <p>Piles au curseur ({@link CarriedStacks}) : le changement de niveau ferme les écrans ; la pile qu'un occupant tenait lui est
 * rendue une fois arrivé.
 */
public final class ShipTransfer {
	private ShipTransfer() {
	}

	private record Seated(ServerPlayer player, BlockPos seat) {
	}

	private record Attached(ServerPlayer player, Vec3 feet, float yaw, float pitch, Vec3 velocity, boolean onGround) {
	}

	/**
	 * Système qui transporte avec le vaisseau ce qu'il suit à bord (P8 : entités embarquées, lot D ; liens, lot B), dans
	 * la même transaction que les occupants. Inscrit une fois à l'initialisation ({@link #registerParticipant}).
	 *
	 * @param <S> instantané propre au participant
	 */
	public interface TransitParticipant<S> {
		/** Étape 1, avant toute mutation : ce qu'il faut transporter pour ce vaisseau, ou null s'il n'y a rien. */
		@Nullable S snapshot(ShipEntity ship);

		/** Étape 2, avec les occupants : libérer sans déplacer (détacher de l'ancien vaisseau, qui va être retiré). */
		default void release(ShipEntity ship, S snapshot) {
		}

		/** Après l'arrivée du vaisseau ({@code newShip}, déjà indexé) et de ses occupants : transporter et rattacher. */
		void restore(ShipEntity newShip, S snapshot);

		/** Échec du passage : rattacher au vaisseau de départ ({@code ship} : l'ancien, ou celui recréé à son départ). */
		default void rollback(ShipEntity ship, S snapshot) {
		}
	}

	/** Instantané d'un participant, avec son participant (types liés). */
	private record Taken<S>(TransitParticipant<S> participant, S snapshot) {
		static <S> @Nullable Taken<S> of(TransitParticipant<S> participant, ShipEntity ship) {
			S snapshot = participant.snapshot(ship);
			return snapshot == null ? null : new Taken<>(participant, snapshot);
		}

		void release(ShipEntity ship) {
			participant.release(ship, snapshot);
		}

		void restore(ShipEntity newShip) {
			participant.restore(newShip, snapshot);
		}

		void rollback(ShipEntity ship) {
			participant.rollback(ship, snapshot);
		}
	}

	private static final List<TransitParticipant<?>> PARTICIPANTS = new CopyOnWriteArrayList<>();

	/** Inscrit un participant aux transitions orbitales (initialisation du mod). */
	public static void registerParticipant(TransitParticipant<?> participant) {
		PARTICIPANTS.add(participant);
	}

	/** Retire un participant (tests). */
	public static void unregisterParticipant(TransitParticipant<?> participant) {
		PARTICIPANTS.remove(participant);
	}

	/** Compteurs (tests, débogage). */
	public static int transfers;
	public static int failures;
	/** Vaisseau dont la copie est en train d'être ajoutée à la destination (pendant {@code Entity#teleport}), ou null. */
	private static @Nullable UUID arriving;
	/** Vrai pendant le retour des membres d'un groupe dont le passage a échoué : leurs copies ne sont pas des arrivées. */
	private static boolean returning;

	/**
	 * Vrai pendant l'ajout à la destination de la copie de ce vaisseau par un passage ({@code ENTITY_LOAD} déclenché dans
	 * {@code Entity#teleport}) : sa pose est celle que le passage a choisie ({@link ArrivalFinder}, hors de la marge de la Terre
	 * en jeu), {@code EarthClearance} ne la déplace pas. Faux pour un vaisseau rétabli à son départ après un échec
	 * ({@link #reinstate}, ajouté après la téléportation) et pour les membres d'un groupe renvoyés à leur départ
	 * ({@link #transferCluster}).
	 */
	public static boolean isArriving(ShipEntity ship) {
		return arriving != null && arriving.equals(ship.getUUID());
	}
	/** Durée du dernier transfert (ns). */
	public static long lastDurationNanos;
	/** Vitesse du vaisseau juste avant et juste après le dernier transfert réussi (m/s, monde ; tests, débogage). */
	public static Vec3 lastVelocityBefore = Vec3.ZERO;
	public static Vec3 lastVelocityAfter = Vec3.ZERO;

	/**
	 * Transfère le vaisseau vers {@code dest}, son centre de masse en {@code destPosition} (rotation et vitesses
	 * inchangées). Renvoie la nouvelle instance, ou null si le transfert a échoué (rien n'a bougé).
	 *
	 * @param route sens orbital, pour le message d'arrivée (null : transfert sans message, tests)
	 */
	public static @Nullable ShipEntity transfer(ShipEntity ship, ServerLevel dest, Vec3 destPosition, @Nullable OrbitRoute route) {
		return transfer(ship, dest, destPosition, TransitPlan.IDENTITY, routeMessage(route));
	}

	/**
	 * Les entités du chunk d'arrivée sont-elles visibles ? Sinon la copie, bien ajoutée, ne serait ni suivie ni trouvée par UUID : elle
	 * passait pour refusée, le vaisseau était recréé à son départ, et la copie réapparaissait sans son pilote au retour du chunk.
	 */
	private static boolean canArrive(ServerLevel dest, Vec3 destPosition) {
		return ((PersistentEntitySectionManagerInvoker) ((ServerLevelEntitiesAccessor) dest).spacecraft$entityManager()).spacecraft$chunkVisibility()
			.get(ChunkPos.pack(BlockPos.containing(destPosition))).isAccessible();
	}

	/** Message d'arrivée de P6b pour un sens orbital (compatibilité), ou null. */
	private static @Nullable Component routeMessage(@Nullable OrbitRoute route) {
		if (route == null) {
			return null;
		}
		return Component.translatable(route == OrbitRoute.TO_SPACE ? "message.spacecraft.orbit.arrived_space" : "message.spacecraft.orbit.arrived_overworld");
	}

	/**
	 * Transfère le vaisseau vers {@code dest}, son centre de masse en {@code destPosition}, dans le repère tourné par
	 * {@code frameRotation} (P6C_DESIGN §C) : orientation {@code R·q}, vitesse {@code R·v}, vitesse angulaire {@code R·ω},
	 * appliquées après la recréation et avant de placer les occupants (qui suivent la nouvelle pose). Renvoie la nouvelle
	 * instance, ou null si le transfert a échoué (rien n'a bougé), sans même commencer si {@link #canArrive} est faux.
	 *
	 * @param frameRotation rotation de repère R ({@link TransitPlan#IDENTITY} entre tranches et pour un simple déplacement)
	 * @param message       message d'arrivée aux joueurs assis et attachés (null : aucun)
	 */
	public static @Nullable ShipEntity transfer(ShipEntity ship, ServerLevel dest, Vec3 destPosition, Quaterniondc frameRotation,
			@Nullable Component message) {
		List<CarriedStacks.Held> held = new ArrayList<>();
		try {
			return transfer(ship, dest, destPosition, frameRotation, message, held);
		} finally {
			CarriedStacks.giveBack(held);
		}
	}

	/**
	 * Comme {@link #transfer(ShipEntity, ServerLevel, Vec3, Quaterniondc, Component)} ; {@code held} reçoit les piles au curseur des
	 * occupants, que l'appelant rend une fois le vaisseau (ou tout son groupe amarré) passé ou revenu.
	 */
	private static @Nullable ShipEntity transfer(ShipEntity ship, ServerLevel dest, Vec3 destPosition, Quaterniondc frameRotation,
			@Nullable Component message, List<CarriedStacks.Held> held) {
		if (ship.isRemoved() || ship.isUnreadable() || ship.isStaleCopy() || !(ship.level() instanceof ServerLevel source) || source == dest) {
			return null;
		}
		if (!canArrive(dest, destPosition)) {
			SpaceCraft.LOGGER.debug("Vaisseau {} : entités du chunk d'arrivée {} pas encore visibles, passage remis", ship.getUUID(),
				ChunkPos.containing(BlockPos.containing(destPosition)));
			return null;
		}
		long start = System.nanoTime();
		long now = source.getGameTime();

		// 1. Instantané, avant toute mutation.
		List<Seated> seated = new ArrayList<>();
		List<Entity> released = new ArrayList<>();
		for (int id : ship.seats().occupantIds()) {
			Entity entity = source.getEntity(id);
			BlockPos seat = ship.seats().seatOf(id);
			if (entity instanceof ServerPlayer player && player.isAlive() && !player.isRemoved() && player.getVehicle() == ship && seat != null) {
				seated.add(new Seated(player, seat));
			} else if (entity != null) {
				// Mort encore assis, ou passager inattendu : libéré, jamais transporté.
				released.add(entity);
			}
		}
		List<Attached> attached = new ArrayList<>();
		for (ServerPlayer player : ServerShipAttachments.attachedTo(ship)) {
			ShipAttachment attachment = ShipAttachable.of(player);
			if (attachment != null && player.isAlive()) {
				attached.add(new Attached(player, attachment.actualFeet(), attachment.yaw, attachment.pitch, attachment.velocity, attachment.onGround));
			}
		}
		List<ServerPlayer> restoring = new ArrayList<>();
		UUID uuid = ship.getUUID();
		// Tout le serveur (contre-revue du cinquième passage, M3) : un joueur qui attend à distance depuis une autre dimension suit
		// aussi le vaisseau ; hors restauration contrôlée, seuls ceux du niveau de départ, comme avant.
		for (ServerPlayer player : source.getServer().getPlayerList().getPlayers()) {
			if (uuid.equals(ServerShipAttachments.restoringShip(player))
				&& (player.level() == source || ServerShipAttachments.restoreChecked(player))) {
				restoring.add(player);
			}
		}
		PilotInput input = ship.control().inputAt(now);
		boolean hadPilot = ship.seats().controllerId() != -1;
		Vec3 velocityBefore = AttachFrames.toVec3(ship.getVelocity());
		List<Taken<?>> participants = new ArrayList<>();
		for (TransitParticipant<?> participant : PARTICIPANTS) {
			try {
				Taken<?> taken = Taken.of(participant, ship);
				if (taken != null) {
					participants.add(taken);
				}
			} catch (RuntimeException e) {
				SpaceCraft.LOGGER.error("Transition orbitale du vaisseau {} : échec d'un participant (instantané), il ne suit pas", uuid, e);
			}
		}

		// 1 bis. Piles au curseur : le changement de niveau ferme les écrans.
		for (Seated entry : seated) {
			CarriedStacks.setAside(entry.player, held);
		}
		for (Attached entry : attached) {
			CarriedStacks.setAside(entry.player, held);
		}
		for (ServerPlayer player : restoring) {
			CarriedStacks.setAside(player, held);
		}

		// 2. Libérer sans déplacer.
		for (Seated entry : seated) {
			entry.player.removeVehicle();
			ServerShipAttachments.cancelSeatExit(entry.player);
			ShipBreakTracker.abort(entry.player);
		}
		for (Entity entity : released) {
			entity.removeVehicle();
		}
		for (Attached entry : attached) {
			ServerShipAttachments.forceDetach(entry.player, ServerShipAttachments.Reason.ORBIT_TRANSIT, (ShipEntity) null);
			ShipBreakTracker.abort(entry.player);
		}
		for (Taken<?> taken : participants) {
			guarded(uuid, "libération", () -> taken.release(ship));
		}

		// 3. Recréation du vaisseau dans la destination (époque suivante, sauvegardée avec la copie).
		ChunkPos departure = ChunkPos.containing(ship.blockPosition());
		ship.beginTransit();
		Entity moved;
		arriving = returning ? null : uuid;
		try {
			if (TestHooks.consumeTransferFailure()) {
				moved = null;
			} else {
				moved = ship.teleport(new TeleportTransition(dest, destPosition, Vec3.ZERO, ship.getYRot(), ship.getXRot(), Set.of(),
					TeleportTransition.DO_NOTHING));
			}
		} catch (RuntimeException e) {
			SpaceCraft.LOGGER.error("Vaisseau {} : exception pendant le changement de dimension", uuid, e);
			moved = null;
		} finally {
			arriving = null;
		}
		if (!(moved instanceof ShipEntity newShip)) {
			rollback(ship, true, seated, attached, participants, moved);
			return null;
		}
		if (dest.getEntity(uuid) != newShip) {
			// Copie non ajoutée à la destination (UUID déjà présent) alors que l'ancien vaisseau est déjà retiré : il est
			// recréé à l'identique à son point de départ, avant de rendre leurs places aux occupants.
			ShipEntity back = reinstate(source, ship, newShip);
			rollback(back != null ? back : ship, back == null, seated, attached, participants, moved);
			return null;
		}

		// 3 bis. Changement de repère (face de la Terre) : avant le registre, les occupants et les participants, qui lisent
		// tous la nouvelle pose.
		boolean rotated = !TransitPlan.isIdentity(frameRotation);
		if (rotated) {
			rotateFrame(newShip, frameRotation);
		}

		// 4. Arrivée : entrée recopiée, croisière, tickets, registre (nouvelle époque en attente d'écriture, chunk de
		// départ retenu jusqu'à ce qu'elle soit écrite).
		newShip.onTransitArrival(now, input, hadPilot, OrbitSettings.transitCoastTicks);
		TransitSaves.onTransferred(source, departure, newShip);
		// Suites d'un éperonnage (audit 4.H3) : elles suivent le vaisseau dans sa nouvelle dimension.
		GridDamage.onTransferred(newShip);
		ShipTransform pose = newShip.getTransform();

		// 5. Joueurs assis : à l'œil de leur poste, vitesse du vaisseau, regard tourné, rassis au même poste.
		Vec3 shipVelocity = AttachFrames.toVec3(newShip.getVelocity()).scale(ShipPhysics.TICK_SECONDS);
		for (Seated entry : seated) {
			ServerPlayer player = entry.player;
			Vector3d eye = pose.localToWorld(SeatFrame.eyeLocal(entry.seat, newShip.getBlockState(entry.seat), new Vector3d()), new Vector3d());
			Vec3 position = new Vec3(eye.x, eye.y - player.getEyeHeight(), eye.z);
			float yaw = player.getYRot();
			float pitch = player.getXRot();
			if (rotated) {
				Vec3 look = AttachFrames.viewVector(yaw, pitch);
				Vec3 view = AttachFrames.toVec3(frameRotation.transform(new Vector3d(look.x, look.y, look.z)));
				yaw = AttachFrames.yawOf(view);
				pitch = AttachFrames.pitchOf(view);
			}
			ServerPlayer arrived = player.teleport(new TeleportTransition(dest, position, shipVelocity, yaw, pitch, TeleportTransition.DO_NOTHING));
			if (arrived == null || !newShip.reseatAfterTransit(arrived, entry.seat)) {
				SpaceCraft.LOGGER.warn("Transition orbitale du vaisseau {} : {} n'a pas pu être rassis en {}", uuid, player.getScoreboardName(),
					entry.seat.toShortString());
			}
		}

		// 6. Joueurs attachés : même point local, élan de ce point, ré-attachés avec leur vitesse locale. Une place hors d'atteinte
		// depuis le vaisseau d'arrivée (audit du 2026-12-05, 1.H2 : hors de ses limites, derrière un obstacle du monde) n'est pas
		// rendue : le joueur est reposé sur le vaisseau, à son point sûr ou en haut de la colonne la plus proche, immobile (cinquième
		// passage) ; s'il n'y a nulle part, il reste où il est, déjà détaché.
		for (Attached entry : attached) {
			ServerPlayer player = entry.player;
			Vec3 feet = ServerShipAttachments.transitPlace(player, newShip, entry.feet);
			if (feet == null) {
				player.sendSystemMessage(Component.translatable("message.spacecraft.ship.restore_unsafe"));
				continue;
			}
			boolean setDown = !feet.equals(entry.feet);
			Vec3 localVelocity = setDown ? Vec3.ZERO : entry.velocity;
			double eyeHeight = player.getEyeHeight();
			Vec3 eye = AttachFrames.eyeWorld(pose, feet, eyeHeight);
			Vec3 velocity = AttachFrames.pointVelocityPerTick(newShip, pose, eye).add(pose.toWorldDir(localVelocity));
			Vec3 view = AttachFrames.worldView(pose.rotation(), entry.yaw, entry.pitch);
			ServerPlayer arrived = player.teleport(new TeleportTransition(dest, eye.subtract(0.0, eyeHeight, 0.0), velocity, AttachFrames.yawOf(view),
				AttachFrames.pitchOf(view), TeleportTransition.DO_NOTHING));
			if (arrived == null || !SafeArrival.attach(arrived, newShip, feet, entry.yaw, entry.pitch, localVelocity, setDown || entry.onGround,
				SafeArrival.Cause.DETACHED)) {
				SpaceCraft.LOGGER.warn("Transition orbitale du vaisseau {} : {} n'a pas pu être ré-attaché en {}", uuid, player.getScoreboardName(),
					feet);
			} else if (setDown) {
				arrived.sendSystemMessage(Component.translatable("message.spacecraft.ship.transit_moved"));
			}
		}

		// 7. Joueurs qui attendent ce vaisseau (reconnexion, réapparition) : l'attente continue dans la destination. Quand le serveur
		// contrôle leurs déplacements, à distance, sans téléportation avant le verdict (cinquième passage) ; sinon au point de leur ancre.
		for (ServerPlayer player : restoring) {
			ShipAnchor anchor = player.getAttached(ModAttachments.SHIP_ANCHOR);
			if (anchor != null && !ServerShipAttachments.followRestoreRemotely(player, newShip)) {
				Vec3 position = AttachFrames.worldPosition(pose, anchor.feet(), player.getEyeHeight());
				Vec3 view = AttachFrames.worldView(pose.rotation(), anchor.yaw(), anchor.pitch());
				ServerShipAttachments.teleportKeepingRestore(player, () -> player.teleport(new TeleportTransition(dest, position, Vec3.ZERO,
					AttachFrames.yawOf(view), AttachFrames.pitchOf(view), TeleportTransition.DO_NOTHING)));
			}
		}

		// 7 bis. Participants (P8) : entités embarquées, liens.
		for (Taken<?> taken : participants) {
			guarded(uuid, "restauration", () -> taken.restore(newShip));
		}

		// 8. Messages, journal.
		if (message != null) {
			for (Seated entry : seated) {
				entry.player.sendOverlayMessage(message);
			}
			for (Attached entry : attached) {
				entry.player.sendOverlayMessage(message);
			}
		}
		transfers++;
		lastDurationNanos = System.nanoTime() - start;
		lastVelocityBefore = velocityBefore;
		lastVelocityAfter = AttachFrames.toVec3(newShip.getVelocity());
		SpaceCraft.LOGGER.info("Vaisseau {} ({} blocs) passé de {} à {} en {} (époque {}, {} assis, {} attaché(s){}) en {} ms", uuid,
			newShip.getStorage().blockCount(), source.dimension().identifier(), dest.dimension().identifier(), BlockPos.containing(destPosition).toShortString(),
			newShip.transitEpoch(), seated.size(), attached.size(), rotated ? ", repère tourné" : "",
			String.format(java.util.Locale.ROOT, "%.2f", lastDurationNanos / 1.0e6));
		return newShip;
	}

	/**
	 * Tourne le repère d'un vaisseau qui vient d'arriver : orientation {@code R·q} autour de son centre de masse (qui reste
	 * en place), vitesse et vitesse angulaire tournées. Une vitesse nulle n'est pas réécrite (un vaisseau garé reste garé) ;
	 * une station ancrée n'a pas de vitesse.
	 */
	private static void rotateFrame(ShipEntity ship, Quaterniondc frameRotation) {
		ShipTransform before = ship.getTransform();
		ship.setPose(before.position(), new Quaterniond(frameRotation).mul(before.rotation()));
		if (ship.isAnchored()) {
			return;
		}
		Vector3d velocity = frameRotation.transform(new Vector3d(ship.getVelocity()));
		Vector3d angular = frameRotation.transform(new Vector3d(ship.getAngularVelocity()));
		if (ship.getVelocity().lengthSquared() > 0.0) {
			ship.setVelocity(velocity);
		}
		if (ship.getAngularVelocity().lengthSquared() > 0.0) {
			ship.setAngularVelocity(angular);
		}
	}

	/** Transferts de groupes amarrés réussis et annulés (tests, débogage). */
	public static int clusterTransfers;
	public static int clusterFailures;

	/** Transfert d'un groupe amarré sans changement de repère (compatibilité) : {@link #transferCluster(List, ServerLevel, Vec3, Quaterniondc, Component)}. */
	public static @Nullable ShipEntity transferCluster(List<ShipEntity> members, ServerLevel dest, Vec3 frameDestPosition,
			@Nullable OrbitRoute route) {
		return transferCluster(members, dest, frameDestPosition, TransitPlan.IDENTITY, routeMessage(route));
	}

	/**
	 * Transfert d'un groupe amarré (P8_DESIGN §5.8, P6C_DESIGN §C), dans le même tick : chaque membre ({@code members},
	 * membre-repère en premier) passe par {@link #transfer} (occupants et participants de chacun, époque de transit
	 * incrémentée pour chacun) à {@code dest + R·(origine_i − origine_repère)}, orienté {@code R·q_i} ({@code dest} :
	 * {@code frameDestPosition}, centre de masse du membre-repère) : déplacement rigide, donc {@code pose_i = pose_dest ∘ T_i}
	 * et poses relatives conservées. Les liens voyagent dans le NBT ; le groupe est recomposé dans la destination dès
	 * l'arrivée de tous ({@code DockingService#refreshNow}).
	 *
	 * <p>Échec d'un membre : les membres déjà passés sont renvoyés à leur point de départ par le même mécanisme (rotation
	 * inverse) ; si l'un d'eux ne peut pas revenir, le groupe est rompu (journal ERROR : les liens seront rompus à la
	 * validation). Renvoie la nouvelle instance du membre-repère, ou null en cas d'échec.
	 */
	public static @Nullable ShipEntity transferCluster(List<ShipEntity> members, ServerLevel dest, Vec3 frameDestPosition,
			Quaterniondc frameRotation, @Nullable Component message) {
		if (members.isEmpty() || !(members.getFirst().level() instanceof ServerLevel source) || source == dest) {
			return null;
		}
		ShipEntity frame = members.getFirst();
		Vec3 frameOrigin = frame.position();
		List<Vec3> arrivals = new ArrayList<>(members.size());
		for (ShipEntity member : members) {
			Vec3 origin = member.position();
			Vector3d offset = frameRotation.transform(new Vector3d(origin.x - frameOrigin.x, origin.y - frameOrigin.y, origin.z - frameOrigin.z));
			Vec3 arrival = frameDestPosition.add(offset.x, offset.y, offset.z);
			if (!canArrive(dest, arrival)) {
				// Avant le premier départ : personne à faire revenir.
				SpaceCraft.LOGGER.debug("Groupe amarré de {} : chunk d'arrivée du membre {} pas encore visible, passage remis", frame.getUUID(),
					member.getUUID());
				return null;
			}
			arrivals.add(arrival);
		}
		// Piles au curseur rendues une fois tout le groupe passé, ou revenu.
		List<CarriedStacks.Held> held = new ArrayList<>();
		try {
			return transferMembers(List.copyOf(members), source, dest, arrivals, frameRotation, message, held);
		} finally {
			CarriedStacks.giveBack(held);
		}
	}

	/** Passage des membres, un par un, vers {@code arrivals} ; à l'échec de l'un, retour des précédents (voir {@link #transferCluster}). */
	private static @Nullable ShipEntity transferMembers(List<ShipEntity> members, ServerLevel source, ServerLevel dest, List<Vec3> arrivals,
			Quaterniondc frameRotation, @Nullable Component message, List<CarriedStacks.Held> held) {
		ShipEntity frame = members.getFirst();
		Quaterniond inverse = new Quaterniond(frameRotation).conjugate();
		List<ShipEntity> arrived = new ArrayList<>(members.size());
		List<Vec3> origins = new ArrayList<>(members.size());
		for (ShipEntity member : members) {
			Vec3 origin = member.position();
			ShipEntity moved = transfer(member, dest, arrivals.get(arrived.size()), frameRotation, message, held);
			if (moved == null) {
				clusterFailures++;
				SpaceCraft.LOGGER.error("Transition orbitale du groupe de {} : le membre {} n'a pas pu passer ; retour des {} membre(s) déjà passé(s)",
					frame.getUUID(), member.getUUID(), arrived.size());
				// Retour à leur point de départ (dans la Terre pour une descente) : pas une arrivée choisie par un passage,
				// EarthClearance les examine comme un vaisseau rétabli.
				returning = true;
				try {
					for (int i = arrived.size() - 1; i >= 0; i--) {
						ShipEntity back = transfer(arrived.get(i), source, origins.get(i), inverse, null, held);
						if (back == null) {
							SpaceCraft.LOGGER.error("Transition orbitale du groupe de {} : le membre {} n'a pas pu revenir ; groupe rompu", frame.getUUID(),
								arrived.get(i).getUUID());
						}
					}
				} finally {
					returning = false;
				}
				com.spacecraft.ship.dock.DockingService.get(source).refreshNow();
				return null;
			}
			arrived.add(moved);
			origins.add(origin);
		}
		clusterTransfers++;
		com.spacecraft.ship.dock.DockingService.get(dest).refreshNow();
		SpaceCraft.LOGGER.info("Groupe amarré de {} ({} membres) passé de {} à {}", frame.getUUID(), arrived.size(), source.dimension().identifier(),
			dest.dimension().identifier());
		return arrived.getFirst();
	}

	/**
	 * Recrée dans le niveau de départ, à son ancienne position (centre de masse), le vaisseau dont la copie n'a pas pu être
	 * ajoutée à la destination : NBT complet de cette copie (blocs, block entities, vitesses, nom, époque). Null si l'ajout
	 * échoue aussi (journalisé).
	 */
	private static @Nullable ShipEntity reinstate(ServerLevel source, ShipEntity old, ShipEntity copy) {
		ShipEntity back = new ShipEntity(ModEntities.SHIP, source);
		back.restoreFrom(copy);
		// Époque d'avant le passage, notée au registre avant l'ajout (la recopie du NBT par la téléportation y a écrit la
		// suivante, et la garde anti-duplication la compare au chargement).
		back.cancelTransit();
		back.setPos(old.getX(), old.getY(), old.getZ());
		ShipRegistry.get(source.getServer()).update(back);
		source.addDuringTeleport(back);
		if (source.getEntity(back.getUUID()) != back) {
			SpaceCraft.LOGGER.error("Vaisseau {} : copie refusée par {} puis par {} ; vaisseau perdu", old.getUUID(),
				copy.level().dimension().identifier(), source.dimension().identifier());
			return null;
		}
		SpaceCraft.LOGGER.error("Vaisseau {} : copie refusée par {} (UUID déjà présent) ; vaisseau recréé à son point de départ",
			old.getUUID(), copy.level().dimension().identifier());
		return back;
	}

	/**
	 * Recréation impossible : l'époque revient en arrière (si {@code cancelEpoch}), les occupants retrouvent le vaisseau
	 * (l'ancien, ou celui recréé à son point de départ) s'il existe encore.
	 */
	private static void rollback(ShipEntity ship, boolean cancelEpoch, List<Seated> seated, List<Attached> attached, List<Taken<?>> participants,
			@Nullable Entity moved) {
		failures++;
		if (cancelEpoch) {
			ship.cancelTransit();
			if (!ship.isRemoved()) {
				// La recopie du NBT par la téléportation a pu noter l'époque suivante au registre : on revient à celle-ci.
				ShipRegistry.get(ship.level().getServer()).update(ship);
			}
		}
		SpaceCraft.LOGGER.error("Transition orbitale du vaisseau {} annulée : recréation dans la destination impossible ({})", ship.getUUID(), moved);
		if (ship.isRemoved()) {
			return;
		}
		Component message = Component.translatable("message.spacecraft.orbit.cancelled");
		for (Seated entry : seated) {
			ship.reseatAfterTransit(entry.player, entry.seat);
			entry.player.sendOverlayMessage(message);
		}
		for (Attached entry : attached) {
			SafeArrival.attach(entry.player, ship, entry.feet, entry.yaw, entry.pitch, entry.velocity, entry.onGround, SafeArrival.Cause.DETACHED);
			entry.player.sendOverlayMessage(message);
		}
		for (Taken<?> taken : participants) {
			guarded(ship.getUUID(), "retour en arrière", () -> taken.rollback(ship));
		}
	}

	/**
	 * Étape d'un participant : une exception est journalisée sans interrompre la transaction (le vaisseau et ses occupants
	 * sont peut-être déjà passés ; il faut finir de les installer).
	 */
	private static void guarded(UUID ship, String step, Runnable action) {
		try {
			action.run();
		} catch (RuntimeException e) {
			SpaceCraft.LOGGER.error("Transition orbitale du vaisseau {} : échec d'un participant ({})", ship, step, e);
		}
	}
}
