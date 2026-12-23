package com.spacecraft.client.ship;

import com.spacecraft.client.render.ship.ShipMesh;
import com.spacecraft.network.payload.ShipMergePayload;
import com.spacecraft.network.payload.ShipSplitPayload;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.assembly.LocalMapping;
import com.spacecraft.ship.math.ShipTransform;
import com.spacecraft.ship.physics.ShipPhysics;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLevelEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import org.joml.Quaterniond;
import org.joml.Vector3d;
import org.jspecify.annotations.Nullable;

/**
 * Indices de topologie reçus du serveur (P8_DESIGN §6.8, lot C) : morceau issu d'une scission ({@link ShipSplitPayload},
 * gardé {@value #SPLIT_HINT_TICKS} ticks) et vaisseau absorbé par une fusion ({@link ShipMergePayload}, gardé
 * {@value #MERGE_HINT_TICKS} ticks, soit 2 s). Thread client.
 *
 * <p>Continuité visuelle (C8, branchée au lot G sur le maillage asynchrone du lot F) :
 * <ul>
 *   <li><b>Scission</b> : au premier contenu d'un morceau, {@link #adoptSplitParent} lui fait reprendre les sections déjà
 *       construites du parent ({@link ShipMesh#adoptFrom} : aucune image sans géométrie) et le fil de ses poses
 *       ({@link ClientShipState#adoptTimeline} : l'interpolation continue celle du parent). Si la pose affichée du parent ne
 *       venait pas de l'interpolation (prédiction du pilote, membre d'un groupe), l'écart entre les deux est reporté sur le
 *       morceau, en position et en vitesse, puis amorti par un raccord de Hermite cubique (source de pose {@code CONTINUITY}),
 *       d'autant plus long que l'écart est grand ({@link #fadeTicks}) : l'à-coup visible reste sous {@value #MAX_FADE_JERK} bloc
 *       par tick.</li>
 *   <li><b>Fusion</b> : quand l'absorbé quitte le niveau client, {@link #handOverAbsorbed} donne ses maillages au survivant,
 *       qui les émet « hérités » jusqu'à ce que ses propres sections soient prêtes ({@link ShipMesh#inherit}, 2 s au plus).</li>
 * </ul>
 */
public final class ClientShipTopology implements ClientShipState.PoseOverride {
	/** Durée de vie d'un indice de scission (ticks client). */
	public static final int SPLIT_HINT_TICKS = 100;
	/** Durée de vie d'un indice de fusion (ticks client, 2 s). */
	public static final int MERGE_HINT_TICKS = 40;
	/** Durées extrêmes du fondu de la pose d'un morceau vers son interpolation (ticks client). */
	public static final int MIN_FADE_TICKS = 4;
	public static final int MAX_FADE_TICKS = 40;
	/** Variation maximale visée du pas affiché d'un tick à l'autre pendant le fondu (bloc). */
	public static final double MAX_FADE_JERK = 0.1;

	/** Fusion vue par le client : survivant et application du repère de l'absorbé vers le sien. */
	public record MergeHint(int survivorId, LocalMapping mapping, long tick) {
	}

	private record SplitHint(int parentId, long tick) {
	}

	/**
	 * Écart (monde) entre la pose affichée d'un morceau et son interpolation : position {@code position} (bloc), différence de
	 * vitesse {@code velocity} (bloc par tick) et orientation {@code rotation}, amortis en {@code duration} ticks.
	 */
	private static final class Fade {
		final Vector3d position;
		final Vector3d velocity;
		final Quaterniond rotation;
		final int duration;
		int elapsed;
		final long tick;

		Fade(Vector3d position, Vector3d velocity, Quaterniond rotation, int duration, long tick) {
			this.position = position;
			this.velocity = velocity;
			this.rotation = rotation;
			this.duration = duration;
			this.tick = tick;
		}
	}

	/**
	 * Durée du raccord d'un écart de {@code gap} blocs et {@code speedGap} blocs par tick : le raccord de Hermite
	 * {@code c(s) = h00(s)·gap + h10(s)·N·speedGap} fait varier le pas affiché d'au plus {@code (6·gap + 4·N·speedGap)/N²} d'un
	 * tick à l'autre ; plus petite durée qui le garde sous {@link #MAX_FADE_JERK}, bornée.
	 */
	public static int fadeTicks(double gap, double speedGap) {
		double j = MAX_FADE_JERK;
		double ticks = (4.0 * speedGap + Math.sqrt(16.0 * speedGap * speedGap + 24.0 * j * gap)) / (2.0 * j);
		return Math.clamp((int) Math.ceil(ticks), MIN_FADE_TICKS, MAX_FADE_TICKS);
	}

	/** Poids de l'écart de position après la fraction {@code s} du raccord ({@code h00 = 2s³ − 3s² + 1} : 1 → 0, pentes nulles). */
	static double positionWeight(double s) {
		return 2.0 * s * s * s - 3.0 * s * s + 1.0;
	}

	/** Poids de l'écart de vitesse ({@code h10 = s³ − 2s² + s} : 0 → 0, pente 1 au départ, 0 à l'arrivée). */
	static double velocityWeight(double s) {
		return s * s * s - 2.0 * s * s + s;
	}

	private static final ClientShipTopology INSTANCE = new ClientShipTopology();
	private static final Int2ObjectOpenHashMap<SplitHint> SPLITS = new Int2ObjectOpenHashMap<>();
	private static final Int2ObjectOpenHashMap<MergeHint> MERGES = new Int2ObjectOpenHashMap<>();
	private static final Int2ObjectOpenHashMap<Fade> FADES = new Int2ObjectOpenHashMap<>();

	/** Indices reçus depuis le démarrage (tests). */
	public static int splitHints;
	public static int mergeHints;
	/** Reprises faites (tests) : maillages et fils de poses de morceaux, héritages de maillages d'absorbés, fondus. */
	public static int splitAdoptions;
	public static int mergeHandovers;
	public static int continuityFades;
	/** Sections gardées telles quelles à la dernière reprise de scission. */
	public static int lastAdoptedSections;
	/** Écart (bloc) reporté sur le dernier morceau à amortir (pose affichée du parent ⊖ son interpolation), et durée du fondu. */
	public static double lastFadeGap;
	public static int lastFadeTicks;

	private ClientShipTopology() {
	}

	public static void initialize() {
		ClientPlayNetworking.registerGlobalReceiver(ShipSplitPayload.TYPE, (payload, context) -> {
			prune(now(context.client()));
			SPLITS.put(payload.childId(), new SplitHint(payload.parentId(), now(context.client())));
			splitHints++;
		});
		ClientPlayNetworking.registerGlobalReceiver(ShipMergePayload.TYPE, (payload, context) -> {
			prune(now(context.client()));
			MERGES.put(payload.absorbedId(), new MergeHint(payload.survivorId(), payload.mapping(), now(context.client())));
			mergeHints++;
		});
		ClientShipState.setPoseOverride(ClientShipState.OverrideSource.CONTINUITY, INSTANCE);
		ClientPlayConnectionEvents.DISCONNECT.register((listener, client) -> client.execute(ClientShipTopology::clear));
		ClientLevelEvents.AFTER_CLIENT_LEVEL_CHANGE.register((client, level) -> clear());
	}

	private static long now(Minecraft client) {
		return client.level == null ? 0L : client.level.getGameTime();
	}

	private static void prune(long now) {
		SPLITS.values().removeIf(hint -> now - hint.tick() > SPLIT_HINT_TICKS);
		MERGES.values().removeIf(hint -> now - hint.tick() > MERGE_HINT_TICKS);
		FADES.values().removeIf(fade -> now - fade.tick > SPLIT_HINT_TICKS);
	}

	/** Parent dont vient le morceau {@code childId} (scission récente), ou −1. */
	public static int splitParentOf(int childId, long now) {
		SplitHint hint = SPLITS.get(childId);
		return hint == null || now - hint.tick() > SPLIT_HINT_TICKS ? -1 : hint.parentId();
	}

	/** Fusion récente du vaisseau absorbé {@code absorbedId}, ou null. */
	public static @Nullable MergeHint mergeOf(int absorbedId, long now) {
		MergeHint hint = MERGES.get(absorbedId);
		return hint == null || now - hint.tick() > MERGE_HINT_TICKS ? null : hint;
	}

	// --- Continuité visuelle (C8) ---------------------------------------------------------------

	/**
	 * Premier contenu complet de {@code child} : s'il vient d'une scission et que son parent est encore là, il en reprend le fil
	 * des poses et, à origine des graines égale (toujours, D8), les maillages. Vrai si les maillages ont été repris (rien d'autre
	 * à reconstruire que les sections mixtes et leurs voisines). L'indice est consommé.
	 */
	public static boolean adoptSplitParent(ShipEntity child, ClientShipState state) {
		if (!(child.level() instanceof ClientLevel level)) {
			return false;
		}
		long now = level.getGameTime();
		int parentId = splitParentOf(child.getId(), now);
		if (parentId < 0) {
			return false;
		}
		SPLITS.remove(child.getId());
		if (!(level.getEntity(parentId) instanceof ShipEntity parent) || parent.isRemoved()
			|| !(parent.getClientExtension() instanceof ClientShipState parentState)) {
			return false;
		}
		state.adoptTimeline(child, parentState, child.getCenterOfMass());
		if (parentState.poseSource() != null) {
			// Pose affichée du parent hors interpolation (prédite, dérivée d'un repère) : l'écart suit le morceau, puis s'amortit.
			ShipTransform shown = ClientShipState.derive(parentState.currentTransform(), child.getCenterOfMass());
			ShipTransform interpolated = ClientShipState.derive(parentState.sampledTransform(), child.getCenterOfMass());
			Vector3d position = new Vector3d(shown.position()).sub(interpolated.position());
			Quaterniond rotation = new Quaterniond(shown.rotation()).mul(new Quaterniond(interpolated.rotation()).conjugate()).normalize();
			// Vitesses du point du morceau : affichée (celle de la source du parent) et interpolée, en bloc par tick.
			Vector3d shownVelocity = new Vector3d(parent.getAngularVelocity()).cross(new Vector3d(shown.position()).sub(parentState.currentTransform().position()))
				.add(parent.getVelocity());
			Vector3d interpolatedVelocity = new Vector3d(parentState.sampledAngularVelocity())
				.cross(new Vector3d(interpolated.position()).sub(parentState.sampledTransform().position())).add(parentState.sampledVelocity());
			Vector3d velocity = shownVelocity.sub(interpolatedVelocity).mul(ShipPhysics.TICK_SECONDS);
			// L'écart angulaire compte aussi, au bras de levier du morceau (rayon de sa boîte).
			double gap = position.length() + 2.0 * Math.acos(Math.min(1.0, Math.abs(rotation.w))) * child.getBoundingRadius();
			int duration = fadeTicks(gap, velocity.length());
			FADES.put(child.getId(), new Fade(position, velocity, rotation, duration, now));
			continuityFades++;
			lastFadeGap = gap;
			lastFadeTicks = duration;
		}
		if (!parent.getSeedOrigin().equals(child.getSeedOrigin())) {
			return false;
		}
		lastAdoptedSections = state.mesh().adoptFrom(parentState.mesh(), parent.getStorage(), child.getStorage());
		splitAdoptions++;
		return true;
	}

	/**
	 * Maillage d'un vaisseau qui quitte le niveau client : s'il vient d'être absorbé par une fusion et que le survivant est là,
	 * celui-ci en hérite ({@link ShipMesh#inherit}). L'indice est consommé.
	 */
	public static void handOverAbsorbed(ShipEntity absorbed, ShipMesh mesh) {
		if (!(absorbed.level() instanceof ClientLevel level)) {
			return;
		}
		MergeHint hint = mergeOf(absorbed.getId(), level.getGameTime());
		if (hint == null) {
			return;
		}
		MERGES.remove(absorbed.getId());
		if (level.getEntity(hint.survivorId()) instanceof ShipEntity survivor && !survivor.isRemoved()
			&& survivor.getClientExtension() instanceof ClientShipState state
			&& state.mesh().inherit(mesh, absorbed.getStorage(), hint.mapping())) {
			mergeHandovers++;
		}
	}

	/** Fondu de continuité d'un morceau : pose interpolée plus l'écart reporté (position et vitesse), raccordé jusqu'à 0. */
	@Override
	public ClientShipState.@Nullable OverridePose advance(ShipEntity ship, ClientShipState state) {
		if (FADES.isEmpty()) {
			return null;
		}
		Fade fade = FADES.get(ship.getId());
		if (fade == null) {
			return null;
		}
		double s = Math.min(1.0, ++fade.elapsed / (double) fade.duration);
		double weight = positionWeight(s);
		if (fade.elapsed >= fade.duration) {
			FADES.remove(ship.getId());
		}
		ShipTransform interpolated = state.currentTransform();
		Vector3d position = new Vector3d(fade.position).mul(weight).fma(velocityWeight(s) * fade.duration, fade.velocity).add(interpolated.position());
		Quaterniond rotation = new Quaterniond().slerp(fade.rotation, weight).mul(interpolated.rotation()).normalize();
		ShipTransform shown = new ShipTransform(position, rotation, interpolated.centerOfMass());
		return new ClientShipState.OverridePose(null, shown, new Vector3d(ship.getVelocity()), new Vector3d(ship.getAngularVelocity()));
	}

	/** Fondu de continuité en cours pour ce vaisseau (tests). */
	public static boolean isFading(int shipId) {
		return FADES.containsKey(shipId);
	}

	public static void clear() {
		SPLITS.clear();
		MERGES.clear();
		FADES.clear();
	}
}
