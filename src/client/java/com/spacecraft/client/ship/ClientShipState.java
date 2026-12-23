package com.spacecraft.client.ship;

import com.spacecraft.client.render.ship.ShipMesh;
import com.spacecraft.client.render.ship.ShipMeshCache;
import com.spacecraft.client.space.ghost.ClientGhosts;
import com.spacecraft.network.payload.ShipPosePayload;
import com.spacecraft.ship.ShipClientExtension;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.math.PoseTimeline;
import com.spacecraft.ship.math.ShipTransform;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongIterator;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3d;
import org.joml.Vector3dc;
import org.jspecify.annotations.Nullable;

/**
 * État client d'un vaisseau : tampon d'instantanés de pose reçus du serveur, rendus avec un léger retard
 * ({@value #INTERPOLATION_DELAY_TICKS} ticks) pour toujours interpoler entre deux poses connues, et
 * extrapolation bornée ({@value #MAX_EXTRAPOLATION_TICKS} ticks) si un paquet manque.
 *
 * <p>À chaque tick client : pose précédente ← courante, courante ← échantillon du tampon. Le rendu
 * interpole entre les deux selon {@code partialTick} (position linéaire, orientation sphérique), comme les
 * entités vanilla. Porte aussi le maillage et la lumière monde échantillonnée par section.
 *
 * <p>Sources de pose (P8, lot 0) : une {@link PoseOverride} peut remplacer l'interpolation pour un vaisseau, par ordre de
 * priorité {@link OverrideSource} : dérivation d'un membre de groupe amarré (lot B), puis prédiction du vaisseau piloté
 * (lot E), puis fondu de continuité d'un morceau détaché (lot G), puis l'interpolation des instantanés. Le tampon
 * d'instantanés avance dans tous les cas (repli immédiat).
 *
 * <p>Scission (P8 lot G, C8) : un morceau reprend le fil des poses de son parent ({@link #adoptTimeline}) et ses maillages
 * ({@link ShipMesh#adoptFrom}) ; à la fusion, le survivant hérite des maillages de l'absorbé ({@link ShipMesh#inherit}).
 */
public final class ClientShipState implements ShipClientExtension {
	public static final int INTERPOLATION_DELAY_TICKS = PoseTimeline.INTERPOLATION_DELAY_TICKS;
	public static final int MAX_EXTRAPOLATION_TICKS = PoseTimeline.MAX_EXTRAPOLATION_TICKS;

	/** Sources de pose qui peuvent remplacer l'interpolation, par priorité décroissante. */
	public enum OverrideSource {
		/** Membre d'un groupe amarré : pose dérivée de celle du repère (lot B). */
		CLUSTER,
		/** Vaisseau piloté par le joueur local : pose prédite (lot E). */
		PREDICTION,
		/** Morceau d'une scission dont le parent n'était pas interpolé : fondu de sa pose affichée vers l'interpolation (lot G). */
		CONTINUITY
	}

	/**
	 * Poses fournies par une source à la place de l'interpolation pour le tick client qui commence.
	 *
	 * @param previous pose du tick précédent, ou null : la pose courante d'avant ({@code previous ← current})
	 * @param current  pose du tick qui commence
	 */
	public record OverridePose(@Nullable ShipTransform previous, ShipTransform current, Vector3dc velocity, Vector3dc angularVelocity) {
	}

	/** Source de pose d'un vaisseau (client), inscrite par {@link #setPoseOverride}. */
	public interface PoseOverride {
		/**
		 * Poses du tick client qui commence pour ce vaisseau, ou null si cette source ne s'applique pas (la suivante, puis
		 * l'interpolation, sont essayées). Appelé à chaque tick client, après l'avance du tampon d'instantanés.
		 */
		@Nullable OverridePose advance(ShipEntity ship, ClientShipState state);

		/**
		 * Vrai si la pose de ce vaisseau dérive d'autres vaisseaux qui doivent avancer d'abord (membre d'un groupe : son
		 * repère) : il est avancé après tous les autres ({@link #advanceAll}).
		 */
		default boolean advancesAfterOthers(ShipEntity ship) {
			return false;
		}

		/**
		 * Pose de rendu à la fraction d'image {@code partialTick} quand cette source a fourni la pose du tick (P8, lot B) ; null :
		 * interpolation habituelle entre la pose précédente et la courante. Un membre de groupe amarré la dérive de la pose de
		 * rendu de son repère, ce qui garde le groupe rigide à toute fraction d'image.
		 */
		default @Nullable ShipTransform render(ShipEntity ship, ClientShipState state, float partialTick) {
			return null;
		}
	}

	private static final EnumMap<OverrideSource, PoseOverride> OVERRIDES = new EnumMap<>(OverrideSource.class);

	/** Tête de lecture des instantanés (logique partagée avec le serveur, qui reconstruit la pose annoncée). */
	private final PoseTimeline timeline = new PoseTimeline();
	/** Vaisseau porté (pose de rendu fournie par une source, P8). */
	private final ShipEntity ship;
	/** Source de la pose courante (null : interpolation des instantanés). */
	private @Nullable OverrideSource poseSource;
	/** Pose serveur la plus récente reçue (tick le plus grand) : accusé et drapeaux pour la prédiction (P8, lot E). */
	private @Nullable ShipPosePayload latestPose;
	private ShipTransform previous;
	private ShipTransform current;
	/** Pose du tick tirée des instantanés, avant toute source (P8 lot G : écart d'une pose remplacée à l'interpolation). */
	private ShipTransform sampled;
	/** Vitesses (m/s, rad/s) de cette pose échantillonnée. */
	private final Vector3d sampledVelocity = new Vector3d();
	private final Vector3d sampledAngularVelocity = new Vector3d();
	/** Un contenu complet a déjà été reçu (le premier seul peut reprendre les maillages d'un parent de scission). */
	private boolean contentsReceived;
	private ShipMesh mesh = new ShipMesh();
	private final Long2IntOpenHashMap sectionLight = new Long2IntOpenHashMap();

	public ClientShipState(ShipEntity ship) {
		this.ship = ship;
		this.current = ship.getTransform();
		this.previous = current;
		this.sampled = current;
		sectionLight.defaultReturnValue(LightCoordsUtil.FULL_BRIGHT);
	}

	// --- Pose ----------------------------------------------------------------------------------

	public void addSnapshot(ShipPosePayload payload) {
		if (latestPose == null || payload.tick() >= latestPose.tick()) {
			latestPose = payload;
		}
		if (timeline.add(new PoseTimeline.Snapshot(payload.tick(), payload.pose(), payload.velocity(), payload.angularVelocity()))) {
			// Premier instantané : pas d'interpolation depuis une pose inconnue.
			current = payload.pose();
			previous = current;
			sampled = current;
		}
	}

	/**
	 * Avance la pose d'un tick : précédente ← courante, courante ← échantillon du tampon. Appelé pour tous les vaisseaux du
	 * niveau au début du tick des entités ({@code ClientTickEvents.START_LEVEL_TICK}), avant toute entité : le joueur
	 * attaché (vie à bord) et les joueurs distants lisent ainsi la pose du tick, quel que soit l'ordre des entités.
	 */
	public void advancePose(ShipEntity ship) {
		ShipTransform before = current;
		previous = current;
		PoseTimeline.Sample sample = timeline.advance();
		if (sample != null) {
			current = sample.pose();
			ship.setClientPose(current, sample.velocity(), sample.angularVelocity());
		}
		sampled = current;
		sampledVelocity.set(ship.getVelocity());
		sampledAngularVelocity.set(ship.getAngularVelocity());
		poseSource = null;
		if (OVERRIDES.isEmpty()) {
			return;
		}
		for (Map.Entry<OverrideSource, PoseOverride> entry : OVERRIDES.entrySet()) {
			OverridePose override = entry.getValue().advance(ship, this);
			if (override != null) {
				previous = override.previous() != null ? override.previous() : before;
				current = override.current();
				ship.setClientPose(current, override.velocity(), override.angularVelocity());
				poseSource = entry.getKey();
				return;
			}
		}
	}

	/** Avance la pose de tous les vaisseaux du niveau client ({@code START_LEVEL_TICK}). */
	public static void advanceAll(Level level) {
		List<ShipEntity> deferred = null;
		for (ShipEntity ship : ShipManager.get(level).ships()) {
			if (!ship.isRemoved() && ship.getClientExtension() instanceof ClientShipState state) {
				if (!OVERRIDES.isEmpty() && advancesAfterOthers(ship)) {
					if (deferred == null) {
						deferred = new ArrayList<>();
					}
					deferred.add(ship);
				} else {
					state.advancePose(ship);
				}
			}
		}
		if (deferred != null) {
			for (ShipEntity ship : deferred) {
				((ClientShipState) ship.getClientExtension()).advancePose(ship);
			}
		}
	}

	private static boolean advancesAfterOthers(ShipEntity ship) {
		for (PoseOverride override : OVERRIDES.values()) {
			if (override.advancesAfterOthers(ship)) {
				return true;
			}
		}
		return false;
	}

	/** Inscrit (ou retire, avec null) la source de pose {@code source} (initialisation du client, thread du client). */
	public static void setPoseOverride(OverrideSource source, @Nullable PoseOverride override) {
		if (override == null) {
			OVERRIDES.remove(source);
		} else {
			OVERRIDES.put(source, override);
		}
	}

	/** Source de la pose courante, ou null : interpolation des instantanés (HUD, tests). */
	public @Nullable OverrideSource poseSource() {
		return poseSource;
	}

	/** Pose serveur la plus récente reçue (accusé d'entrée, drapeaux d'état), ou null (P8, lot E). */
	public @Nullable ShipPosePayload latestPose() {
		return latestPose;
	}

	/**
	 * Tick serveur de la pose que voit le joueur, à annoncer avec une interaction ({@code ShipInteractPayload}, cible d'outil) :
	 * la tête de lecture des instantanés, ou, pour le vaisseau prédit (P8 §8.3, E5), le tick serveur courant estimé (la pose
	 * prédite est en avance sur les instantanés ; le serveur borne ce tick à « maintenant »). 0 avant la première pose.
	 */
	public double interactionPoseTick() {
		if (poseSource == OverrideSource.PREDICTION) {
			long estimated = ClientShipPrediction.estimatedServerTick(ship);
			if (estimated != Long.MIN_VALUE) {
				return estimated;
			}
		}
		double playbackTick = timeline.playbackTick();
		return Double.isNaN(playbackTick) ? 0.0 : playbackTick;
	}

	/**
	 * Pose de ce vaisseau que voit le joueur local, telle qu'il l'annonce au serveur quand il n'est pas attaché
	 * ({@code ClientHullView}, 1.H2, septième passage) : tick effectif de la pose échantillonnée des instantanés
	 * ({@link PoseTimeline#viewTick}, NaN avant le premier). Le serveur la reconstruit exactement de son historique.
	 */
	public double viewTick() {
		return timeline.viewTick();
	}

	/** Durée (ticks) d'extrapolation de la pose vue, 0 : interpolée ou tenue ({@link PoseTimeline#viewExtrapolation}). */
	public double viewExtrapolation() {
		return timeline.viewExtrapolation();
	}

	/** Recalages d'horloge en arrière de ce vaisseau ({@link PoseTimeline#resyncs}), annoncés avec la vue. */
	public int resyncs() {
		return timeline.resyncs();
	}

	/** Tick de l'entité : seulement la lumière monde (la pose avance dans {@link #advancePose}). */
	@Override
	public void tick(ShipEntity ship) {
		sampleWorldLight(ship);
	}

	/**
	 * Tick serveur (fractionnaire) de la pose courante : la tête de lecture du tampon. NaN avant le premier instantané.
	 * C'est la date annoncée au serveur pour une position locale, et celle de lecture des joueurs distants attachés.
	 */
	public double playbackTick() {
		return timeline.playbackTick();
	}

	/**
	 * Pose de rendu : interpolation entre la pose du tick précédent et la courante, ou pose fournie par la source qui a
	 * donné la pose du tick ({@link PoseOverride#render}, membre d'un groupe amarré).
	 */
	public ShipTransform renderTransform(float partialTick) {
		if (poseSource != null) {
			PoseOverride override = OVERRIDES.get(poseSource);
			ShipTransform rendered = override == null ? null : override.render(ship, this, partialTick);
			if (rendered != null) {
				return rendered;
			}
		}
		return previous.interpolate(current, partialTick);
	}

	/** Pose du tick client précédent (à interpoler avec {@link #currentTransform()}, comme xo/x des entités). */
	public ShipTransform previousTransform() {
		return previous;
	}

	public ShipTransform currentTransform() {
		return current;
	}

	/** Pose du tick tirée des instantanés (interpolation), avant toute source de pose. */
	public ShipTransform sampledTransform() {
		return sampled;
	}

	/** Vitesse (m/s) de la pose échantillonnée. */
	public Vector3dc sampledVelocity() {
		return sampledVelocity;
	}

	/** Vitesse angulaire (rad/s) de la pose échantillonnée. */
	public Vector3dc sampledAngularVelocity() {
		return sampledAngularVelocity;
	}

	/**
	 * Morceau issu d'une scission (P8 lot G, C8 ; même repère local que le parent, D8) : reprend le fil des poses de
	 * {@code parent}, transporté au centre de masse {@code centerOfMass} du morceau : instantanés (vitesse du point
	 * {@code v + ω×r}), tête de lecture et dérive d'horloge, poses précédente, courante et échantillonnée. L'interpolation du
	 * morceau continue ainsi celle du parent, au lieu de partir de sa première pose (la plus récente du serveur, en avance de
	 * {@value #INTERPOLATION_DELAY_TICKS} ticks et plus sur l'affichage) puis d'attendre que la tête de lecture la rattrape.
	 * À appeler avant la première pose propre du morceau (qui suit son contenu).
	 */
	public void adoptTimeline(ShipEntity ship, ClientShipState parent, Vector3dc centerOfMass) {
		List<PoseTimeline.Snapshot> adopted = new ArrayList<>(parent.timeline.snapshots().size());
		for (PoseTimeline.Snapshot snapshot : parent.timeline.snapshots()) {
			ShipTransform pose = derive(snapshot.pose(), centerOfMass);
			Vec3 velocity = pointVelocity(snapshot.velocity(), snapshot.angularVelocity(), snapshot.pose(), pose);
			adopted.add(new PoseTimeline.Snapshot(snapshot.tick(), pose, velocity, snapshot.angularVelocity()));
		}
		timeline.restore(adopted, parent.timeline.playbackTick(), parent.timeline.clockError());
		previous = derive(parent.previous, centerOfMass);
		current = derive(parent.current, centerOfMass);
		sampled = derive(parent.sampled, centerOfMass);
		Vec3 sampledPoint = pointVelocity(new Vec3(parent.sampledVelocity.x, parent.sampledVelocity.y, parent.sampledVelocity.z),
			new Vec3(parent.sampledAngularVelocity.x, parent.sampledAngularVelocity.y, parent.sampledAngularVelocity.z), parent.sampled, sampled);
		sampledVelocity.set(sampledPoint.x, sampledPoint.y, sampledPoint.z);
		sampledAngularVelocity.set(parent.sampledAngularVelocity);
		Vec3 velocity = pointVelocity(new Vec3(parent.ship.getVelocity().x(), parent.ship.getVelocity().y(), parent.ship.getVelocity().z()),
			new Vec3(parent.ship.getAngularVelocity().x(), parent.ship.getAngularVelocity().y(), parent.ship.getAngularVelocity().z()),
			parent.current, current);
		ship.setClientPose(current, toVector(velocity), new Vector3d(parent.ship.getAngularVelocity()));
	}

	/** Même repère local que {@code pose}, centre de masse {@code centerOfMass} : même rotation, position de ce point. */
	public static ShipTransform derive(ShipTransform pose, Vector3dc centerOfMass) {
		Vector3d position = pose.localToWorld(centerOfMass, new Vector3d());
		return new ShipTransform(position, pose.rotation(), new Vector3d(centerOfMass));
	}

	/** Vitesse du centre de masse de {@code to}, point du corps de pose {@code from} : {@code v + ω × (x' − x)}. */
	private static Vec3 pointVelocity(Vec3 velocity, Vec3 angularVelocity, ShipTransform from, ShipTransform to) {
		Vector3d lever = new Vector3d(to.position()).sub(from.position());
		Vector3d result = toVector(angularVelocity).cross(lever).add(velocity.x, velocity.y, velocity.z);
		return new Vec3(result.x, result.y, result.z);
	}

	private static Vector3d toVector(Vec3 v) {
		return new Vector3d(v.x, v.y, v.z);
	}

	// --- Lumière -------------------------------------------------------------------------------

	/** Lumière monde d'une section ({@code LightCoordsUtil.pack(bloc, ciel)}). */
	public int sectionLight(long sectionKey) {
		return sectionLight.get(sectionKey);
	}

	/**
	 * Échantillonne la lumière du monde au centre et aux 8 coins de chaque section (limitée aux blocs
	 * réels du vaisseau) et garde le maximum : un coin enfoncé dans le terrain ne noircit pas la section.
	 */
	private void sampleWorldLight(ShipEntity ship) {
		Level level = ship.level();
		BoundingBox bounds = ship.getStorage().bounds();
		if (bounds == null) {
			sectionLight.clear();
			return;
		}
		ShipTransform pose = current;
		Vector3d world = new Vector3d();
		BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
		Long2IntOpenHashMap updated = new Long2IntOpenHashMap();
		LongIterator keys = ship.getStorage().sectionKeys().iterator();
		while (keys.hasNext()) {
			long key = keys.nextLong();
			double minX = Math.max(SectionPos.x(key) << 4, bounds.minX());
			double minY = Math.max(SectionPos.y(key) << 4, bounds.minY());
			double minZ = Math.max(SectionPos.z(key) << 4, bounds.minZ());
			double maxX = Math.min((SectionPos.x(key) << 4) + 16, bounds.maxX() + 1);
			double maxY = Math.min((SectionPos.y(key) << 4) + 16, bounds.maxY() + 1);
			double maxZ = Math.min((SectionPos.z(key) << 4) + 16, bounds.maxZ() + 1);
			int sky = 0;
			int block = 0;
			for (int i = 0; i < 9; i++) {
				double x = i == 8 ? (minX + maxX) * 0.5 : ((i & 1) == 0 ? minX : maxX);
				double y = i == 8 ? (minY + maxY) * 0.5 : ((i & 2) == 0 ? minY : maxY);
				double z = i == 8 ? (minZ + maxZ) * 0.5 : ((i & 4) == 0 ? minZ : maxZ);
				pose.localToWorld(x, y, z, world);
				pos.set(world.x, world.y, world.z);
				sky = Math.max(sky, level.getBrightness(LightLayer.SKY, pos));
				block = Math.max(block, level.getBrightness(LightLayer.BLOCK, pos));
			}
			updated.put(key, LightCoordsUtil.pack(block, sky));
		}
		sectionLight.clear();
		sectionLight.putAll(updated);
	}

	// --- Maillage ------------------------------------------------------------------------------

	public ShipMesh mesh() {
		return mesh;
	}

	/**
	 * Contenu complet reçu : maillage repris d'une instance précédente du vaisseau (changement de dimension), ou, pour le
	 * premier contenu d'un morceau de scission, du parent (P8 lot G, {@link ClientShipTopology#adoptSplitParent}) ; sinon tout
	 * refaire.
	 */
	@Override
	public void onContentsReplaced(ShipEntity ship) {
		boolean first = !contentsReceived;
		contentsReceived = true;
		// Relais d'un fantôme de la tranche voisine (P6c, étape 12) : maillage et file de poses repris, sans image manquante.
		if (first && ClientGhosts.handOverToReal(ship, this)) {
			return;
		}
		if (ShipMeshCache.adopt(ship, mesh)) {
			return;
		}
		if (first && ClientShipTopology.adoptSplitParent(ship, this)) {
			return;
		}
		mesh.markAllDirty(ship.getStorage());
	}

	@Override
	public void onBlockChanged(ShipEntity ship, int x, int y, int z) {
		mesh.markBlockDirty(x, y, z);
	}

	/** Vaisseau retiré du niveau client : son maillage est mis de côté ({@link ShipMeshCache}), l'état repart à neuf. */
	@Override
	public void onRemoved(ShipEntity ship) {
		setAsideMesh(ship);
		timeline.clearSnapshots();
		latestPose = null;
	}

	/**
	 * Met le maillage de côté (idempotent : retrait de l'entité et {@code ENTITY_UNLOAD}, ordre non garanti). Un vaisseau qui
	 * vient d'être absorbé par une fusion le laisse aussi à son survivant ({@link ClientShipTopology#handOverAbsorbed}, lot G).
	 */
	public void setAsideMesh(ShipEntity ship) {
		if (!mesh.isEmpty()) {
			ClientShipTopology.handOverAbsorbed(ship, mesh);
			ShipMeshCache.setAside(ship, mesh);
			// Vaisseau d'une tranche qui disparaît (passage de frontière) : il peut revenir aussitôt en fantôme (P6c, étape 12).
			// Retiré par le serveur (raison de retrait déjà posée, y compris pendant ENTITY_UNLOAD, que vanilla émet avant
			// onRemoval), et non déchargé avec le niveau que quitte le client : fantôme provisoire possible (étape 14).
			ClientGhosts.park(ship, mesh, exportTimeline(), ship.isRemoved());
			mesh = new ShipMesh();
		}
	}

	// --- Relais des fantômes entre tranches (P6c, étape 12) -----------------------------------

	/** Instantané de pose exporté (relais entre un vaisseau et son fantôme de la tranche voisine). */
	public record TimelineSnapshot(long tick, ShipTransform pose, Vec3 velocity, Vec3 angularVelocity) {
	}

	/**
	 * File de poses complète d'un vaisseau : instantanés (ticks serveur), tête de lecture et dérive d'horloge, poses précédente et
	 * courante. Un vaisseau qui passe une frontière la confie à son fantôme, et un fantôme à la vraie entité : l'interpolation
	 * continue sans repartir de la pose la plus récente (en avance de {@value #INTERPOLATION_DELAY_TICKS} ticks et plus).
	 */
	public record Timeline(List<TimelineSnapshot> snapshots, double playbackTick, double clockError, ShipTransform previous,
		ShipTransform current) {
		/** Même file, décalée de {@code dy} en Y (changement de repère vers une tranche voisine : ±{@code PITCH}). */
		public Timeline shifted(double dy) {
			if (dy == 0.0) {
				return this;
			}
			List<TimelineSnapshot> moved = new ArrayList<>(snapshots.size());
			for (TimelineSnapshot snapshot : snapshots) {
				moved.add(new TimelineSnapshot(snapshot.tick(), shift(snapshot.pose(), dy), snapshot.velocity(), snapshot.angularVelocity()));
			}
			return new Timeline(List.copyOf(moved), playbackTick, clockError, shift(previous, dy), shift(current, dy));
		}

		private static ShipTransform shift(ShipTransform pose, double dy) {
			return new ShipTransform(new Vector3d(pose.position()).add(0.0, dy, 0.0), pose.rotation(), pose.centerOfMass());
		}
	}

	/** File de poses courante (copie). */
	public Timeline exportTimeline() {
		List<TimelineSnapshot> exported = new ArrayList<>(timeline.snapshots().size());
		for (PoseTimeline.Snapshot snapshot : timeline.snapshots()) {
			exported.add(new TimelineSnapshot(snapshot.tick(), snapshot.pose(), snapshot.velocity(), snapshot.angularVelocity()));
		}
		return new Timeline(List.copyOf(exported), timeline.playbackTick(), timeline.clockError(), previous, current);
	}

	/**
	 * Reprend la file de poses d'un fantôme (déjà dans le repère du niveau de ce vaisseau), avant sa première pose propre : la
	 * pose suivante du serveur s'y insère, et l'affichage continue celui du fantôme. Sans effet si la file n'a jamais été lue.
	 */
	public void importTimeline(ShipEntity ship, Timeline timeline) {
		if (Double.isNaN(timeline.playbackTick()) || timeline.snapshots().isEmpty()) {
			return;
		}
		List<PoseTimeline.Snapshot> imported = new ArrayList<>(timeline.snapshots().size());
		for (TimelineSnapshot snapshot : timeline.snapshots()) {
			imported.add(new PoseTimeline.Snapshot(snapshot.tick(), snapshot.pose(), snapshot.velocity(), snapshot.angularVelocity()));
		}
		this.timeline.restore(imported, timeline.playbackTick(), timeline.clockError());
		previous = timeline.previous();
		current = timeline.current();
		sampled = current;
		TimelineSnapshot newest = timeline.snapshots().getLast();
		sampledVelocity.set(newest.velocity().x, newest.velocity().y, newest.velocity().z);
		sampledAngularVelocity.set(newest.angularVelocity().x, newest.angularVelocity().y, newest.angularVelocity().z);
		ship.setClientPose(current, new Vector3d(sampledVelocity), new Vector3d(sampledAngularVelocity));
	}
}
