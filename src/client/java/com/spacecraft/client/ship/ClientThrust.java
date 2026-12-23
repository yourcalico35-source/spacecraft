package com.spacecraft.client.ship;

import com.spacecraft.client.render.ship.ThrusterEffects;
import com.spacecraft.content.block.ship.ThrusterType;
import com.spacecraft.content.blockentity.ship.ThrusterBlockEntity;
import com.spacecraft.network.payload.ShipPosePayload;
import com.spacecraft.network.payload.ShipThrusterMutesPayload;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.control.ShipThrust;
import com.spacecraft.ship.math.ShipTransform;
import com.spacecraft.ship.physics.AtmosphereModel;
import com.spacecraft.ship.physics.ShipPhysics;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.ship.thrust.ThrustSmoothing;
import com.spacecraft.ship.thrust.ThrusterIndex;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ByteMap;
import it.unimi.dsi.fastutil.longs.Long2ByteMaps;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.ArrayList;
import java.util.List;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientEntityEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLevelEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.minecraft.world.level.Level;
import org.jspecify.annotations.Nullable;

/**
 * Effets de poussée côté client (THRUSTER_EFFECTS_DESIGN §3.4, §5.4) : pour chaque vaisseau, la poussée lue dans les poses (v4), les
 * propulseurs muets et bridés ({@link ShipThrusterMutesPayload}), l'index de ses propulseurs ({@link ThrusterIndex}), le lissage par
 * tick des 18 canaux (direction de poussée × famille) pour les panaches et les hélices, le fondu propre à chaque propulseur et l'angle
 * des hélices. Lu à l'image par {@code ThrusterPlumeRenderer} et {@code AtmosphericRotorRenderer} (interpolation à la fraction d'image).
 *
 * <ul>
 *   <li><b>Observateur</b> (et pilote dont la prédiction est coupée) : file des poussées datées par le tick serveur des poses
 *       ({@value History#CAPACITY} entrées) ; on lit la plus récente dont le tick ne dépasse pas la tête de lecture de l'interpolation
 *       ({@link ClientShipState#playbackTick}) : l'effet est daté comme la pose affichée, valeur collante entre deux poses.</li>
 *   <li><b>Pilote prédit</b> : commandes du dernier pas prédit ({@link ClientShipPrediction#predictedThrottle}), facteurs de la
 *       dernière pose reçue : la flamme répond dès le tick de l'entrée, comme le vaisseau.</li>
 *   <li>Facteurs encore inconnus (début de session) : densité de l'air au vaisseau, énergie et carburant à 1.</li>
 * </ul>
 * Rien de figé : une pose sans poussée (contrôleur inactif, vaisseau endormi, garé, ancré) vaut des commandes nulles, et le lissage
 * ramène tout à zéro. Occultation de la flamme dessinée (THRUSTER_DAMAGE_DESIGN D14, lot F) : après l'avance de tous les vaisseaux,
 * longueur libre {@code F} de chaque bouche qui dessine ({@link ClientFlameOcclusion}), lue à l'image par
 * {@link Ship#freeLength}. Ordre d'un tick client ({@code START_LEVEL_TICK}) : appelé par {@code SpaceCraftClient} juste après
 * {@link ClientShipState#advanceAll}, dans le même écouteur (ordre garanti par le code, pas par l'ordre des écouteurs : poses et
 * prédiction du tick avancées). Thread du client.
 */
public final class ClientThrust {
	private static final double DT = ShipPhysics.TICK_SECONDS;
	private static final double TWO_PI = Math.PI * 2.0;

	/** Poussées des poses récentes d'un vaisseau, datées par le tick serveur (null : pose sans poussée). */
	static final class History {
		static final int CAPACITY = 32;
		final long[] ticks = new long[CAPACITY];
		final ShipThrust[] thrusts = new ShipThrust[CAPACITY];
		int count;
		int head;

		void add(long tick, @Nullable ShipThrust thrust) {
			if (count > 0) {
				long newest = ticks[(head + count - 1) % CAPACITY];
				if (tick < newest) {
					return;
				}
				if (tick == newest) {
					// Même tick reçu deux fois (pose du pilote et diffusion) : la dernière vaut.
					thrusts[(head + count - 1) % CAPACITY] = thrust;
					return;
				}
			}
			int index;
			if (count == CAPACITY) {
				index = head;
				head = (head + 1) % CAPACITY;
			} else {
				index = (head + count) % CAPACITY;
				count++;
			}
			ticks[index] = tick;
			thrusts[index] = thrust;
		}

		/** Poussée de la pose la plus récente dont le tick ne dépasse pas {@code at} ; null si aucune (ou NaN). */
		@Nullable ShipThrust at(double at) {
			if (count == 0 || Double.isNaN(at)) {
				return null;
			}
			for (int k = count - 1; k >= 0; k--) {
				int index = (head + k) % CAPACITY;
				if (ticks[index] <= at) {
					return thrusts[index];
				}
			}
			return null;
		}

		/** Poussée la plus récente qui en porte une (facteurs du pilote prédit), ou null. */
		@Nullable ShipThrust newestWithThrust() {
			for (int k = count - 1; k >= 0; k--) {
				ShipThrust thrust = thrusts[(head + k) % CAPACITY];
				if (thrust != null) {
					return thrust;
				}
			}
			return null;
		}
	}

	/**
	 * État visuel d'un propulseur : fondu (muet, palier, limite de puissance) et angle de l'hélice, courants et du tick précédent ;
	 * occultation de ses flammes ({@link ClientFlameOcclusion}).
	 */
	public static final class Thruster {
		float fade;
		float previousFade;
		double angle;
		double previousAngle;
		/** Entrée de l'index pour laquelle {@link #flames} a été résolue (null : jamais). */
		ThrusterIndex.@Nullable Entry flameEntry;
		/** Bouches de flamme (ancre, {@code s0}, faisceau), dans l'ordre des ancres ; vide sans bouche. */
		List<ThrusterBlockEntity.FlameMouth> flames = List.of();
		/** Longueur libre {@code F} de chaque bouche (blocs depuis l'origine de la bouche ; infinie : aucun obstacle). */
		double[] free = new double[0];
		/** Portée de la dernière évaluation de chaque bouche (NaN : aucune). */
		double[] reach = new double[0];
		/** Plus longue flamme dessinable de chaque bouche à ce tick. */
		double[] needed = new double[0];
		/** Évaluation due ; dernier tick où une flamme sortait de la tuyère. */
		boolean due;
		long litTick = Long.MIN_VALUE;
		/**
		 * Pose de la dernière évaluation ({@link #posed} : il y en a une) : position monde de la première bouche et rotation du
		 * vaisseau, comparées à la pose courante (réévaluation quand le vaisseau a bougé).
		 */
		boolean posed;
		double poseX;
		double poseY;
		double poseZ;
		double poseQx;
		double poseQy;
		double poseQz;
		double poseQw;

		/** Fondu interpolé (0 : muet ou non opérationnel ; en service : sa limite de puissance, 1 sans limite). */
		public float fade(float partialTick) {
			return previousFade + (fade - previousFade) * partialTick;
		}

		/** Angle de l'hélice interpolé (rad). */
		public double angle(float partialTick) {
			return previousAngle + (angle - previousAngle) * partialTick;
		}
	}

	/** Effets de poussée d'un vaisseau. */
	public static final class Ship {
		public final ThrusterIndex index = new ThrusterIndex(ThrusterIndex.SHIP_THRUSTERS);
		final History history = new History();
		final LongOpenHashSet mutes = new LongOpenHashSet();
		/** Propulseurs bridés : limite de puissance (%) par case principale, telle que reçue. */
		Long2ByteMap limits = Long2ByteMaps.EMPTY_MAP;
		final ThrustSmoothing.Channels plume = new ThrustSmoothing.Channels(ThrustSmoothing.PLUME_RISE, ThrustSmoothing.PLUME_FALL);
		final ThrustSmoothing.Channels rotor = new ThrustSmoothing.Channels(ThrustSmoothing.ROTOR_RISE, ThrustSmoothing.ROTOR_FALL);
		final Long2ObjectOpenHashMap<Thruster> thrusters = new Long2ObjectOpenHashMap<>();
		final double[] commands = new double[ShipThrust.DIRECTIONS];
		final double[] factors = new double[ShipThrust.FAMILIES];
		final double[] targets = new double[ThrustSmoothing.CHANNELS];
		private int indexVersion = -1;
		/** Version des listes de muets et de bridés : incrémentée à chaque paquet reçu ({@link ClientThrust#onMutes}). */
		private int mutesVersion;
		private double @Nullable [] plumeBounds;
		/** Les commandes de ce tick viennent de la prédiction du pilote. */
		boolean predicted;
		/** Les facteurs de ce tick sont ceux d'une pose (sinon le repli : densité de l'air, énergie et carburant à 1). */
		boolean factorsKnown;
		long ticks;
		/** Rang (ordre de l'index) du propulseur où reprendre les évaluations d'occultation interrompues. */
		int occlusionResume;

		/** Intensité lissée du canal du propulseur (sa direction, sa famille) × son fondu, interpolée à l'image. */
		public double intensity(ThrusterIndex.Entry entry, float partialTick) {
			Thruster thruster = thrusters.get(entry.pos());
			float fade = thruster == null ? 1.0F : thruster.fade(partialTick);
			return plume.at(ThrustSmoothing.channel(entry.push(), entry.type()), partialTick) * fade;
		}

		/** Intensité courante (fin du tick) du propulseur, sans interpolation. */
		public double currentIntensity(ThrusterIndex.Entry entry) {
			Thruster thruster = thrusters.get(entry.pos());
			float fade = thruster == null ? 1.0F : thruster.fade;
			return plume.current(ThrustSmoothing.channel(entry.push(), entry.type())) * fade;
		}

		/** Vitesse de l'hélice lissée (fraction de ωmax) du propulseur, fondu compris. */
		public double rotorSpeed(ThrusterIndex.Entry entry) {
			Thruster thruster = thrusters.get(entry.pos());
			float fade = thruster == null ? 1.0F : thruster.fade;
			return rotor.current(ThrustSmoothing.channel(entry.push(), entry.type())) * fade;
		}

		/**
		 * Longueur libre {@code F} de la bouche {@code mouth} du propulseur (blocs depuis l'origine de la bouche, le long de son axe),
		 * calculée au tick : la flamme dessinée s'arrête à {@code min(L, F)}. Infinie sans obstacle, avant toute évaluation, ou
		 * occultation coupée.
		 */
		public double freeLength(ThrusterIndex.Entry entry, int mouth) {
			Thruster thruster = thrusters.get(entry.pos());
			if (thruster == null || !OCCLUSION.enabled() || mouth < 0 || mouth >= thruster.free.length) {
				return Double.POSITIVE_INFINITY;
			}
			return thruster.free[mouth];
		}

		/** Angle de l'hélice du propulseur à l'image (rad). */
		public double rotorAngle(ThrusterIndex.Entry entry, float partialTick) {
			Thruster thruster = thrusters.get(entry.pos());
			return thruster == null ? 0.0 : thruster.angle(partialTick);
		}

		/**
		 * Part de sa poussée que le propulseur (case principale) peut donner d'après le serveur : 0 s'il est muet, sa limite de puissance
		 * s'il est bridé, 1 sinon.
		 */
		public float powerLimit(long pos) {
			if (mutes.contains(pos)) {
				return 0.0F;
			}
			return limits.containsKey(pos) ? limits.get(pos) / 100.0F : 1.0F;
		}

		/** Version des listes de muets et de bridés : change à chaque paquet reçu (caches qui en dépendent, sons des propulseurs). */
		public int mutesVersion() {
			return mutesVersion;
		}

		/** Valeur lissée du canal {@code c} des panaches (fin du tick), indice {@link ThrustSmoothing#channel}. */
		public double plumeChannel(int c) {
			return plume.current(c);
		}

		/** Valeur lissée du canal {@code c} des hélices (fin du tick, constantes lentes), indice {@link ThrustSmoothing#channel}. */
		public double rotorChannel(int c) {
			return rotor.current(c);
		}

		/** Boîte locale des panaches à leur portée maximale (élagage), ou null sans bouche. */
		public double @Nullable [] plumeBounds() {
			return plumeBounds;
		}

		/** Commandes du dernier tick (6 directions de poussée, dans [0, 1]). */
		public double command(int direction) {
			return commands[direction];
		}

		/** Facteur de la famille au dernier tick. */
		public double factor(ThrusterType type) {
			return factors[type.ordinal()];
		}

		/** Les commandes du dernier tick viennent de la prédiction du pilote. */
		public boolean predicted() {
			return predicted;
		}

		/** Les facteurs viennent d'une pose (faux : repli en début de session). */
		public boolean factorsKnown() {
			return factorsKnown;
		}

		/** Plus forte cible (commande × facteur) du dernier tick. */
		public double targetMax() {
			double max = 0.0;
			for (double target : targets) {
				max = Math.max(max, target);
			}
			return max;
		}

		/** Plus forte intensité lissée du dernier tick (panaches). */
		public double plumeMax() {
			return plume.max();
		}

		/** Ticks d'avance faits pour ce vaisseau (tests : l'état avance bien, même au repos). */
		public long ticks() {
			return ticks;
		}
	}

	private static final Int2ObjectMap<Ship> SHIPS = new Int2ObjectOpenHashMap<>();
	/** Prévenu de chaque vaisseau avancé, puis de la fin du tick (étincelles : budget réparti sur tous les vaisseaux). */
	private static @Nullable TickListener listener;
	/** Mesure du coût client (tests). */
	private static long tickNanos;
	private static int tickCount;
	/** Occultation de la flamme dessinée (lot F), et vaisseaux qui ont une flamme à ce tick (réutilisés). */
	private static final ClientFlameOcclusion OCCLUSION = new ClientFlameOcclusion();
	private static final List<ShipEntity> FLAMING = new ArrayList<>();
	private static final List<Ship> FLAMING_STATES = new ArrayList<>();

	/** Vaisseau avancé ce tick, avec son état client. */
	public record TickedShip(ShipEntity ship, ClientShipState state, Ship thrust) {
	}

	/** Auditeur de l'avance : chaque vaisseau, puis la fin du tick. */
	public interface TickListener {
		void ship(TickedShip ticked);

		void end();
	}

	private ClientThrust() {
	}

	/**
	 * Nettoyage (déchargement, connexion, changement de niveau). Les muets sont reçus par {@code ClientShipNetworking} (simulateur de
	 * latence comme les poses, mis en attente si le vaisseau n'est pas encore chargé). L'avance ({@link #tick}) est appelée par
	 * {@code SpaceCraftClient} juste après {@link ClientShipState#advanceAll}. Effets coupés : rien n'est retenu ni avancé.
	 */
	public static void initialize() {
		ClientEntityEvents.ENTITY_UNLOAD.register((entity, level) -> {
			if (entity instanceof ShipEntity ship) {
				SHIPS.remove(ship.getId());
			}
		});
		ClientPlayConnectionEvents.JOIN.register((listener, sender, client) -> clear());
		ClientPlayConnectionEvents.DISCONNECT.register((listener, client) -> client.execute(ClientThrust::clear));
		ClientLevelEvents.AFTER_CLIENT_LEVEL_CHANGE.register((client, level) -> clear());
	}

	private static void clear() {
		SHIPS.clear();
		FLAMING.clear();
		FLAMING_STATES.clear();
		OCCLUSION.clear();
	}

	/** Auditeur de l'avance (étincelles), un seul. */
	public static void setListener(@Nullable TickListener tickListener) {
		listener = tickListener;
	}

	/** Pose reçue (les deux sites de réception de {@code ClientShipNetworking}) : sa poussée, datée par son tick. */
	public static void onPose(ShipEntity ship, ShipPosePayload payload) {
		if (!ThrusterEffects.enabled() || payload.thrust() == null && !SHIPS.containsKey(ship.getId())) {
			// Vaisseau sans propulseur actif et jamais poussé : rien à retenir.
			return;
		}
		SHIPS.computeIfAbsent(ship.getId(), id -> new Ship()).history.add(payload.tick(), payload.thrust());
	}

	/** Listes de muets et de bridés à retenir (effets actifs, paquet valide) ; sinon ni appliquées ni mises en attente. */
	public static boolean accepts(ShipThrusterMutesPayload payload) {
		return ThrusterEffects.enabled() && payload.valid();
	}

	/**
	 * Listes des propulseurs muets et bridés d'un vaisseau chargé : elles remplacent les précédentes. Reçues avant le vaisseau, elles
	 * sont gardées par {@code ClientShipNetworking} et rejouées à son chargement, comme les poses.
	 */
	public static void onMutes(ShipEntity entity, ShipThrusterMutesPayload payload) {
		if (!accepts(payload) || entity.getId() != payload.shipId()) {
			return;
		}
		Ship ship = SHIPS.computeIfAbsent(payload.shipId(), id -> new Ship());
		ship.mutes.clear();
		for (long pos : payload.positions()) {
			ship.mutes.add(pos);
		}
		ship.limits = payload.limits();
		ship.mutesVersion++;
	}

	/** Effets de poussée d'un vaisseau, ou null s'il n'en a jamais eu. */
	public static @Nullable Ship of(int shipId) {
		return SHIPS.get(shipId);
	}

	// --- Avance d'un tick ------------------------------------------------------------------------------------

	/**
	 * Tick client : poussée lue, lissée, fondus et hélices de chaque vaisseau du niveau qui a des propulseurs ; puis longueurs libres
	 * des flammes dues ({@link ClientFlameOcclusion}).
	 */
	public static void tick(Level level) {
		if (!ThrusterEffects.enabled()) {
			return;
		}
		long start = System.nanoTime();
		long now = level.getGameTime();
		TickListener tickListener = listener;
		FLAMING.clear();
		FLAMING_STATES.clear();
		for (ShipEntity ship : ShipManager.get(level).ships()) {
			if (ship.isRemoved() || !(ship.getClientExtension() instanceof ClientShipState state)) {
				continue;
			}
			Ship thrust = SHIPS.get(ship.getId());
			if (thrust == null) {
				// Premier passage : l'index est bâti une fois ; un vaisseau sans propulseur garde un état vide (mise à jour en O(1)).
				thrust = new Ship();
				SHIPS.put(ship.getId(), thrust);
			}
			if (thrust.index.update(ship.getStorage()) || thrust.indexVersion != thrust.index.version()) {
				reindexed(thrust, ship.getStorage());
			}
			if (thrust.index.isEmpty()) {
				continue;
			}
			if (advance(ship, state, thrust, now)) {
				FLAMING.add(ship);
				FLAMING_STATES.add(thrust);
			}
			if (tickListener != null) {
				tickListener.ship(new TickedShip(ship, state, thrust));
			}
		}
		if (tickListener != null) {
			tickListener.end();
		}
		OCCLUSION.tick(level, FLAMING, FLAMING_STATES, now);
		FLAMING.clear();
		FLAMING_STATES.clear();
		tickNanos += System.nanoTime() - start;
		tickCount++;
	}

	/**
	 * L'index a changé : états des propulseurs gardés pour ceux qui restent (bouches de flamme résolues de nouveau pour une entrée
	 * modifiée), boîte des panaches recalculée.
	 */
	private static void reindexed(Ship ship, ShipBlockStorage storage) {
		ship.indexVersion = ship.index.version();
		LongOpenHashSet present = new LongOpenHashSet();
		for (ThrusterIndex.Entry entry : ship.index.entries()) {
			present.add(entry.pos());
			if (!ship.thrusters.containsKey(entry.pos())) {
				Thruster thruster = new Thruster();
				// Un propulseur qui apparaît (contenu reçu, bloc posé) part de son état : pas de fondu d'apparition.
				float target = fadeTarget(ship, entry);
				thruster.fade = target;
				thruster.previousFade = target;
				// Hélices déphasées (graine du propulseur) : une rangée de propulseurs n'a pas toutes ses pales alignées.
				thruster.angle = (entry.seed() * 0.731) % (Math.PI * 2.0);
				thruster.previousAngle = thruster.angle;
				ship.thrusters.put(entry.pos(), thruster);
			}
			Thruster thruster = ship.thrusters.get(entry.pos());
			if (!entry.equals(thruster.flameEntry)) {
				ClientFlameOcclusion.resolve(thruster, entry, storage);
			}
		}
		ship.thrusters.keySet().removeIf(pos -> !present.contains(pos));
		ship.plumeBounds = ship.index.plumeBounds();
	}

	/** Cible du fondu : la limite de puissance d'un propulseur en service ({@link Ship#powerLimit}), 0 sinon. */
	private static float fadeTarget(Ship ship, ThrusterIndex.Entry entry) {
		return entry.operational() ? ship.powerLimit(entry.pos()) : 0.0F;
	}

	/** Avance d'un tick ; vrai si une flamme peut être dessinée (intensité lissée ou cible non nulle) : occultation à évaluer. */
	private static boolean advance(ShipEntity entity, ClientShipState state, Ship ship, long now) {
		ship.ticks++;
		ShipThrust read = null;
		if (ClientShipPrediction.predictedThrottle(entity.getId(), ship.commands)) {
			// Pilote prédit : commandes du dernier pas prédit (tick de l'entrée), facteurs de la dernière pose reçue.
			ship.predicted = true;
			read = ship.history.newestWithThrust();
		} else {
			ship.predicted = false;
			read = ship.history.at(state.playbackTick());
			for (int d = 0; d < ShipThrust.DIRECTIONS; d++) {
				ship.commands[d] = read == null ? 0.0 : read.throttleFraction(d);
			}
			if (read == null) {
				// Pose sans poussée à la tête de lecture : facteurs de la plus récente qui en avait (seulement pour le repli).
				read = ship.history.newestWithThrust();
			}
		}
		if (read != null) {
			ship.factorsKnown = true;
			for (ThrusterType type : ThrusterType.values()) {
				ship.factors[type.ordinal()] = read.factorFraction(type);
			}
		} else {
			ship.factorsKnown = false;
			double density = AtmosphereModel.density(entity.level(), entity.getY());
			ship.factors[ThrusterType.ATMOSPHERIC.ordinal()] = ThrusterType.ATMOSPHERIC.efficiency(density);
			ship.factors[ThrusterType.ION.ordinal()] = ThrusterType.ION.efficiency(density);
			ship.factors[ThrusterType.HYDROGEN.ordinal()] = 1.0;
		}
		ThrustSmoothing.targets(ship.commands, ship.factors, ship.targets);
		ship.plume.advance(ship.targets, DT);
		ship.rotor.advance(ship.targets, DT);
		boolean flaming = ship.plume.max() > 0.0 || ship.targetMax() > 0.0;
		ShipTransform pose = entity.getTransform();
		float step = 1.0F / ThrustSmoothing.FADE_TICKS;
		for (ThrusterIndex.Entry entry : ship.index.entries()) {
			Thruster thruster = ship.thrusters.get(entry.pos());
			if (thruster == null) {
				continue;
			}
			thruster.previousFade = thruster.fade;
			float target = fadeTarget(ship, entry);
			thruster.fade = thruster.fade < target ? Math.min(target, thruster.fade + step) : Math.max(target, thruster.fade - step);
			if (flaming) {
				OCCLUSION.track(ship, entry, thruster, target, now, pose);
			}
			thruster.previousAngle = thruster.angle;
			if (entry.anchors().rotor() != null) {
				double speed = ship.rotor.current(ThrustSmoothing.channel(entry.push(), entry.type())) * thruster.fade;
				double next = thruster.angle + entry.anchors().rotor().maxOmega() * speed * DT;
				if (next > TWO_PI) {
					// Recentré avec la valeur précédente : l'interpolation de l'image reste continue.
					next -= TWO_PI;
					thruster.previousAngle -= TWO_PI;
				}
				thruster.angle = next;
			}
		}
		return flaming;
	}

	// --- Mesures ---------------------------------------------------------------------------------------------

	/** Temps moyen de {@link #tick} (ns) depuis la dernière remise à zéro. */
	public static double meanTickNanos() {
		return tickCount == 0 ? 0.0 : (double) tickNanos / tickCount;
	}

	public static void resetStats() {
		tickNanos = 0;
		tickCount = 0;
		OCCLUSION.resetStats();
	}

	/** Durée (ns) des évaluations d'occultation du dernier tick (comprise dans {@link #meanTickNanos}). */
	public static long lastOcclusionNanos() {
		return OCCLUSION.lastNanos();
	}

	/** Durée moyenne (ns) des évaluations d'occultation par tick depuis la dernière remise à zéro. */
	public static double meanOcclusionNanos() {
		return OCCLUSION.meanNanos();
	}

	/**
	 * Lectures de case de l'occultation au dernier tick : au plus {@link #occlusionCellBudget}, sauf la première évaluation du tick, qui
	 * va toujours au bout.
	 */
	public static int lastOcclusionCellVisits() {
		return OCCLUSION.lastCellVisits();
	}

	/** Propulseurs dont l'occultation a été évaluée au dernier tick. */
	public static int lastOcclusionEvaluations() {
		return OCCLUSION.lastEvaluations();
	}

	/** Le budget de lectures de l'occultation s'est épuisé au dernier tick. */
	public static boolean lastOcclusionExhausted() {
		return OCCLUSION.lastExhausted();
	}

	/**
	 * Plafond de lectures de case de l'occultation par tick ({@link ClientFlameOcclusion#MAX_CELL_VISITS_PER_TICK}, ou celui des tests :
	 * {@link com.spacecraft.core.TestHooks#clientFlameCellBudget}).
	 */
	public static int occlusionCellBudget() {
		return ClientFlameOcclusion.cellBudget();
	}

	/**
	 * Coupe ou rétablit l'occultation de la flamme dessinée (tests : captures avant et après) ; coupée, aucune évaluation et toute
	 * bouche a une longueur libre infinie. Rétablie, chaque flamme est réévaluée dès le tick suivant.
	 */
	public static void setOcclusionEnabled(boolean enabled) {
		OCCLUSION.setEnabled(enabled);
		if (enabled) {
			for (Ship ship : SHIPS.values()) {
				for (Thruster thruster : ship.thrusters.values()) {
					thruster.litTick = Long.MIN_VALUE;
				}
			}
		}
	}
}
