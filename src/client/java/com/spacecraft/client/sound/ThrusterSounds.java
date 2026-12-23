package com.spacecraft.client.sound;

import com.spacecraft.SpaceCraft;
import com.spacecraft.client.render.ship.ThrusterEffects;
import com.spacecraft.client.ship.ClientShipState;
import com.spacecraft.client.ship.ClientThrust;
import com.spacecraft.content.block.ship.ThrusterAnchors;
import com.spacecraft.content.block.ship.ThrusterType;
import com.spacecraft.content.block.ship.ThrusterTypeBlock;
import com.spacecraft.core.TestHooks;
import com.spacecraft.registry.ModSounds;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.control.ShipThrust;
import com.spacecraft.ship.math.ShipTransform;
import com.spacecraft.ship.physics.AtmosphereModel;
import com.spacecraft.ship.physics.ShipPhysics;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.ship.thrust.ThrustSmoothing;
import com.spacecraft.ship.thrust.ThrusterIndex;
import com.spacecraft.ship.thrust.sound.AudibleSelection;
import com.spacecraft.ship.thrust.sound.ThrusterAcoustics;
import com.spacecraft.ship.thrust.sound.ThrusterSoundGate;
import com.spacecraft.ship.thrust.sound.ThrusterSoundLaws;
import com.spacecraft.ship.thrust.sound.ThrusterSoundTuning;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLevelEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.client.sounds.SoundEngine;
import net.minecraft.client.sounds.SoundManager;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.Identifier;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import org.joml.Vector3d;
import org.jspecify.annotations.Nullable;

/**
 * Mixeur des sons de propulseurs (THRUSTER_SOUNDS_DESIGN §4), côté client. Une voix par (vaisseau, famille, taille) : elle se calcule
 * à partir des 18 canaux déjà lissés de {@link ClientThrust} et des poids précalculés de {@link ThrusterAcoustics}, sans reparcourir
 * les propulseurs. Les instances tickables ({@link ThrusterLoopSound}, {@link ThrusterOneShotSound}) ne font que recopier ses valeurs.
 *
 * <p>Appelé par {@code SpaceCraftClient} juste après {@link ClientThrust#tick}, dans le même écouteur de {@code START_LEVEL_TICK} : les
 * canaux de ce tick sont avancés, et le moteur son ({@code SoundManager#tick}, plus loin dans {@code Minecraft#tick}) reçoit les
 * valeurs sans tick de latence. Un tick déroule, dans l'ordre :
 * <ol>
 *   <li>le parcours des vaisseaux qui ont des propulseurs ;</li>
 *   <li>la reconstruction de l'acoustique si l'index, les muets ou l'état de {@code ClientThrust} ont changé ;</li>
 *   <li>{@code evaluate} et la porte de chaque voix, pour tous ces vaisseaux, audibles ou non ;</li>
 *   <li>les poids de l'air, une distance peu coûteuse (pose courante) et les candidats ;</li>
 *   <li>la sélection ({@link AudibleSelection} : {@value ThrusterSoundTuning#MAX_SHIPS} vaisseaux,
 *       {@value ThrusterSoundTuning#MAX_LOOPS} boucles) ;</li>
 *   <li>pour les vaisseaux retenus, la pose de mi-tick, puis la gestion des instances et le lissage : paire normale et coque démarrée
 *       au même tick, recalage, relâche, essai bloqué après un refus ;</li>
 *   <li>les sons ponctuels ;</li>
 *   <li>le balayage des vaisseaux absents (voix relâchées aussitôt, sans coupure jouée) ;</li>
 *   <li>les mesures.</li>
 * </ol>
 * Tous les démarrages passent par ici, jamais par le {@code tick()} d'une instance : on modifierait la liste que le moteur parcourt.
 * Pas d'allocation dans le cas courant, hors les vues de {@code ShipManager#ships()} et la pose de mi-tick des vaisseaux retenus ;
 * une instance n'est créée qu'à son démarrage.
 *
 * <p>Budget : {@value ThrusterSoundTuning#MAX_LOOPS} instances de boucle vivantes, plafond strict ; un test peut le réduire
 * ({@link TestHooks#setThrusterSoundLoopBudget}) pour saturer la sélection.
 *
 * <p>Interrupteurs, lus au lancement : {@code -Dspacecraft.thrusterSounds=false} coupe le son seul. Sans effets de poussée
 * ({@code -Dspacecraft.thrusterEffects=false}), il n'y a pas de son non plus, puisque les canaux n'avancent pas. Thread du client.
 */
public final class ThrusterSounds {
	/** Propriété système : {@code false} coupe les sons de propulseurs (lue une fois, au lancement). */
	public static final String PROPERTY = "spacecraft.thrusterSounds";
	private static final boolean ENABLED = !"false".equalsIgnoreCase(System.getProperty(PROPERTY, "true"));
	private static final double DT = ShipPhysics.TICK_SECONDS;
	private static final int VOICES = ThrusterAcoustics.VOICES;
	/** Familles par ordinal ({@code values()} alloue un tableau à chaque appel). */
	private static final ThrusterType[] TYPES = ThrusterType.values();
	private static final int NORMAL = 0;
	private static final int HULL = 1;

	/** Sons d'un vaisseau qui a des propulseurs. */
	private static final class ShipSound {
		final int id;
		final ThrusterAcoustics acoustics = new ThrusterAcoustics();
		/** Voix par indice ; créée dès que l'acoustique en a un propulseur, gardée tant que le vaisseau est suivi. */
		final @Nullable ThrusterVoice[] voices = new ThrusterVoice[VOICES];
		final AudibleSelection.Candidate candidate = new AudibleSelection.Candidate();
		/** État de {@code ClientThrust} et versions pour lesquels l'acoustique a été bâtie. */
		ClientThrust.@Nullable Ship thrust;
		int indexVersion;
		int mutesVersion;
		/** L'acoustique a un propulseur atmosphérique : les canaux de l'hélice sont lus (recalculé à chaque reconstruction). */
		boolean rotor;
		/** Dernier tick du mixeur où le vaisseau a été parcouru. */
		long seen;
		@Nullable ClientShipState state;
		boolean own;
		/** Air à la source {@code a_S}, à {@code ship.getY()}. */
		double airSource;

		ShipSound(int id) {
			this.id = id;
		}
	}

	/**
	 * Lecture d'une voix pour les tests : état du mixeur, qui ne dépend pas du moteur OpenAL, puis celui des instances. {@code x, y, z} :
	 * position poussée (proxy de panoramique) ; {@code worldX..Z} : barycentre {@code B} ; {@code listenerX..Z} : auditeur {@code L}
	 * du même tick.
	 */
	public record VoiceSnapshot(boolean gateOn, boolean own, boolean selected, boolean allocated, double sum, double regime, double normalTarget,
			double hullTarget, double normalVolume, double hullVolume, double pitch, double x, double y, double z, double distance,
			double worldX, double worldY, double worldZ, double listenerX, double listenerY, double listenerZ,
			boolean normalActive, boolean hullActive, boolean resyncing, boolean normalPlaying, boolean hullPlaying, boolean hullRelative,
			SoundEngine.@Nullable PlayResult lastLoopResult, SoundEngine.@Nullable PlayResult lastOneShotResult) {
	}

	private static final Int2ObjectOpenHashMap<ShipSound> SHIPS = new Int2ObjectOpenHashMap<>();
	/** Mêmes vaisseaux que {@link #SHIPS}, parcourus par indice (balayage sans itérateur). */
	private static final List<ShipSound> TRACKED = new ArrayList<>();
	private static final List<AudibleSelection.Candidate> CANDIDATES = new ArrayList<>();
	private static final List<ShipSound> CANDIDATE_SHIPS = new ArrayList<>();
	private static final IntOpenHashSet PREVIOUS = new IntOpenHashSet();
	private static final AudibleSelection.Result RESULT = new AudibleSelection.Result();
	private static final ThrusterSoundListener LISTENER = new ThrusterSoundListener();
	private static final ThrusterAcoustics.Evaluation EVALUATION = new ThrusterAcoustics.Evaluation();
	private static final double[] PLUME = new double[ThrustSmoothing.CHANNELS];
	private static final double[] ROTOR = new double[ThrustSmoothing.CHANNELS];
	private static final double[] COMMANDS = new double[ShipThrust.DIRECTIONS];
	private static final double[] FACTORS = new double[ShipThrust.FAMILIES];
	private static final double[] TARGETS = new double[ThrustSmoothing.CHANNELS];
	private static final double[] WEIGHTS = new double[2];
	private static final double[] PAN = new double[3];
	private static final Vector3d WORLD = new Vector3d();
	private static final BlockPos.MutableBlockPos CURSOR = new BlockPos.MutableBlockPos();
	/** Événements par famille (ordinal) et variante ({@link #NORMAL}, {@link #HULL}), résolus à l'initialisation. */
	private static final SoundEvent[][] LOOPS = new SoundEvent[TYPES.length][2];
	private static final @Nullable SoundEvent[][] STARTS = new SoundEvent[TYPES.length][2];
	private static final @Nullable SoundEvent[][] STOPS = new SoundEvent[TYPES.length][2];
	/** Événements déjà signalés comme refusés par le moteur (un avertissement par événement). */
	private static final Set<Identifier> WARNED = new HashSet<>();

	/** Compteur de ticks du mixeur, strictement croissant (portes, tenue, essais). */
	private static long tick;
	/** Instances de boucle vivantes (normales, coques, anciennes normales d'un recalage). */
	private static int liveLoops;
	/** Démarrages réussis d'une normale ou d'une paire, recalages compris (mesure des tests : reprise, recalage). */
	private static long loopStarts;
	private static long startsPlayed;
	private static long stopsPlayed;
	private static long tickNanos;
	private static int tickCount;

	private ThrusterSounds() {
	}

	/**
	 * Résout les événements ({@code ModSounds}, enregistrés par l'initialisation commune) et inscrit le nettoyage : connexion,
	 * déconnexion et changement de niveau relâchent toutes les instances et vident l'état. Le tick ({@link #tick}) est appelé par
	 * {@code SpaceCraftClient}. Son coupé : rien n'est inscrit.
	 */
	public static void initialize() {
		for (ThrusterType type : TYPES) {
			for (int variant = NORMAL; variant <= HULL; variant++) {
				boolean vacuum = variant == HULL;
				LOOPS[type.ordinal()][variant] = ModSounds.loop(type, vacuum);
				STARTS[type.ordinal()][variant] = ModSounds.start(type, vacuum);
				STOPS[type.ordinal()][variant] = ModSounds.stop(type, vacuum);
			}
		}
		if (!ENABLED) {
			return;
		}
		ClientPlayConnectionEvents.JOIN.register((listener, sender, client) -> clear());
		ClientPlayConnectionEvents.DISCONNECT.register((listener, client) -> client.execute(ThrusterSounds::clear));
		ClientLevelEvents.AFTER_CLIENT_LEVEL_CHANGE.register((client, level) -> clear());
		// Point d'écoute à bord, relevé à chaque image dans le repère du vaisseau porteur (ThrusterSoundListener#frame).
		LevelRenderEvents.END_EXTRACTION.register(context -> {
			if (enabled()) {
				LISTENER.frame(context);
			}
		});
	}

	/** Budget de boucles : {@value ThrusterSoundTuning#MAX_LOOPS}, ou celui qu'impose un test ({@link TestHooks#thrusterSoundLoopBudget}). */
	private static int budget() {
		int imposed = TestHooks.thrusterSoundLoopBudget();
		return imposed > 0 ? imposed : ThrusterSoundTuning.MAX_LOOPS;
	}

	/** Sons de propulseurs actifs : réglage du lancement, et effets de poussée actifs (sans eux, les canaux n'avancent pas). */
	public static boolean enabled() {
		return ENABLED && ThrusterEffects.enabled();
	}

	// --- Tick ------------------------------------------------------------------------------------------------------------

	/** Tick du niveau, juste après {@link ClientThrust#tick} (voir la classe). */
	public static void tick(ClientLevel level) {
		if (!enabled()) {
			return;
		}
		long start = System.nanoTime();
		Minecraft minecraft = Minecraft.getInstance();
		SoundManager sounds = minecraft.getSoundManager();
		long now = ++tick;
		LISTENER.update(minecraft, level, now);
		double lx = LISTENER.x();
		double ly = LISTENER.y();
		double lz = LISTENER.z();
		double air = LISTENER.air();
		CANDIDATES.clear();
		CANDIDATE_SHIPS.clear();
		// 1 à 4 : parcours, acoustique, voix et portes, candidats.
		for (ShipEntity entity : ShipManager.get(level).ships()) {
			if (entity.isRemoved() || !(entity.getClientExtension() instanceof ClientShipState state)) {
				continue;
			}
			ClientThrust.Ship thrust = ClientThrust.of(entity.getId());
			if (thrust == null || thrust.index.isEmpty()) {
				continue;
			}
			ShipSound ship = SHIPS.get(entity.getId());
			if (ship == null) {
				ship = new ShipSound(entity.getId());
				SHIPS.put(ship.id, ship);
				TRACKED.add(ship);
			}
			ship.seen = now;
			ship.state = state;
			if (ship.thrust != thrust || ship.indexVersion != thrust.index.version() || ship.mutesVersion != thrust.mutesVersion()) {
				rebuild(ship, thrust, entity.getStorage());
			}
			ship.own = LISTENER.isOwn(entity);
			ship.airSource = ThrusterSoundLaws.airBlend(AtmosphereModel.density(level, entity.getY()));
			evaluate(ship, entity, thrust, state, lx, ly, lz, air, now);
			if (ship.candidate.eligible()) {
				CANDIDATES.add(ship.candidate);
				CANDIDATE_SHIPS.add(ship);
			} else {
				silence(ship);
			}
		}
		// 5 : sélection.
		AudibleSelection.select(CANDIDATES, PREVIOUS, ThrusterSoundTuning.MAX_SHIPS, budget(), RESULT);
		RESULT.copyTo(PREVIOUS);
		// 6 et 7 : pose de mi-tick, lissage, instances, sons ponctuels.
		for (int i = 0; i < CANDIDATE_SHIPS.size(); i++) {
			mix(CANDIDATE_SHIPS.get(i), sounds, lx, ly, lz, now);
		}
		// 8 : vaisseaux absents de ce parcours.
		sweep(now);
		// 9 : mesures.
		tickNanos += System.nanoTime() - start;
		tickCount++;
	}

	/**
	 * Acoustique rebâtie (index, muets, bridés ou état de {@code ClientThrust} changés) : chaque propulseur opérationnel et non muet, son
	 * échelle lue sur son bloc, sa limite de puissance et le centre moyen de ses bouches. Les voix gardent leur porte : un propulseur
	 * qui devient muet ou bridé fait retomber S en douceur (lissage de la voix), sans couper la boucle.
	 */
	private static void rebuild(ShipSound ship, ClientThrust.Ship thrust, ShipBlockStorage storage) {
		ship.thrust = thrust;
		ship.indexVersion = thrust.index.version();
		ship.mutesVersion = thrust.mutesVersion();
		ship.acoustics.clear();
		ship.rotor = false;
		for (ThrusterIndex.Entry entry : thrust.index.entries()) {
			List<ThrusterAnchors.Mouth> mouths = entry.anchors().mouths();
			double x = 0.0;
			double y = 0.0;
			double z = 0.0;
			for (int m = 0; m < mouths.size(); m++) {
				ThrusterAnchors.Mouth mouth = mouths.get(m);
				x += mouth.x();
				y += mouth.y();
				z += mouth.z();
			}
			if (mouths.isEmpty()) {
				// Tout propulseur a au moins une bouche ; repli sur le centre de sa case principale.
				CURSOR.set(entry.pos());
				x = CURSOR.getX() + 0.5;
				y = CURSOR.getY() + 0.5;
				z = CURSOR.getZ() + 0.5;
			} else {
				x /= mouths.size();
				y /= mouths.size();
				z /= mouths.size();
			}
			ship.acoustics.add(entry.push(), entry.type(), scale(storage, entry), entry.operational(), thrust.powerLimit(entry.pos()), x, y, z);
		}
		for (int v = 0; v < VOICES; v++) {
			if (ship.voices[v] == null && ship.acoustics.has(v)) {
				ship.voices[v] = new ThrusterVoice(v);
			}
			// Une voix atmosphérique gardée sans propulseur (tous retirés) n'a plus besoin des canaux de l'hélice.
			ship.rotor |= ship.voices[v] != null && ship.acoustics.has(v) && ThrusterAcoustics.usesRotor(ship.voices[v].type);
		}
	}

	/** Échelle d'un propulseur : poussée de son bloc rapportée à celle de sa famille (1 pour un petit). */
	private static double scale(ShipBlockStorage storage, ThrusterIndex.Entry entry) {
		BlockState state = storage.getBlockState(CURSOR.set(entry.pos()));
		if (state.getBlock() instanceof ThrusterTypeBlock block) {
			double family = entry.type().definition().maxThrustN();
			return family > 0.0 ? block.definition().maxThrustN() / family : 1.0;
		}
		return 1.0;
	}

	/**
	 * Étapes 3 et 4 pour un vaisseau : chaque voix évaluée sur ses canaux (hélice pour l'atmosphérique, panache sinon), sa porte avancée,
	 * puis, si elle pousse ou joue, sa position à la pose courante (distance peu coûteuse, avant la sélection) et ses volumes visés.
	 * Élagage grossier d'abord : un vaisseau étranger dont aucune voix ne joue et dont la boîte en monde est à
	 * {@value ThrusterSoundTuning#RANGE_MAX} blocs ou plus (au-delà de toute portée) ne calcule ni position, ni volume, ni gain ; ses
	 * portes avancent quand même.
	 */
	private static void evaluate(ShipSound ship, ShipEntity entity, ClientThrust.Ship thrust, ClientShipState state, double lx, double ly, double lz,
			double air, long now) {
		for (int c = 0; c < ThrustSmoothing.CHANNELS; c++) {
			PLUME[c] = thrust.plumeChannel(c);
		}
		if (ship.rotor) {
			for (int c = 0; c < ThrustSmoothing.CHANNELS; c++) {
				ROTOR[c] = thrust.rotorChannel(c);
			}
		}
		AudibleSelection.Candidate candidate = ship.candidate.reset(ship.id, ship.own);
		// Poids de l'air (§4.3) : un calcul par vaisseau, pour toutes ses voix (les sons ponctuels qui jouent les suivent).
		ThrusterSoundLaws.weights(ship.own, air, ship.airSource, WEIGHTS);
		double normalWeight = WEIGHTS[ThrusterSoundLaws.NORMAL];
		double hullWeight = WEIGHTS[ThrusterSoundLaws.HULL];
		boolean far = !ship.own && !playing(ship) && distanceTo(entity.getWorldBounds(), lx, ly, lz) >= ThrusterSoundTuning.RANGE_MAX;
		ShipTransform pose = null;
		for (int v = 0; v < VOICES; v++) {
			ThrusterVoice voice = ship.voices[v];
			if (voice == null) {
				continue;
			}
			voice.normalWeight = normalWeight;
			voice.hullWeight = hullWeight;
			ThrusterAcoustics.Evaluation evaluation = ship.acoustics.evaluate(v, ThrusterAcoustics.usesRotor(voice.type) ? ROTOR : PLUME, EVALUATION);
			voice.sum = evaluation.sum();
			voice.regime = evaluation.regime();
			voice.localX = evaluation.x();
			voice.localY = evaluation.y();
			voice.localZ = evaluation.z();
			voice.event = voice.gate.update(voice.sum, voice.regime, now);
			voice.pitchTarget = ThrusterSoundLaws.pitch(voice.type, voice.large, voice.regime);
			voice.allocated = false;
			boolean alive = voice.hasLoops();
			// Hors de portée (élagage) : volume non calculé.
			voice.volume = far ? 0.0 : ThrusterSoundLaws.volume(voice.type, voice.sum);
			if (voice.volume <= 0.0 && !alive) {
				voice.normalTarget = 0.0;
				voice.hullTarget = 0.0;
				voice.distance = Double.POSITIVE_INFINITY;
				continue;
			}
			if (pose == null) {
				pose = state.currentTransform();
			}
			place(voice, pose, lx, ly, lz);
			candidate.voice(v, aim(voice), voice.distance, alive);
		}
	}

	/** Une voix du vaisseau a une instance de boucle vivante. */
	private static boolean playing(ShipSound ship) {
		for (ThrusterVoice voice : ship.voices) {
			if (voice != null && voice.hasLoops()) {
				return true;
			}
		}
		return false;
	}

	/** Distance (blocs) d'un point à une boîte, 0 dedans. */
	private static double distanceTo(AABB box, double x, double y, double z) {
		double dx = Math.max(0.0, Math.max(box.minX - x, x - box.maxX));
		double dy = Math.max(0.0, Math.max(box.minY - y, y - box.maxY));
		double dz = Math.max(0.0, Math.max(box.minZ - z, z - box.maxZ));
		return Math.sqrt(dx * dx + dy * dy + dz * dz);
	}

	/** Barycentre de la voix porté en monde par {@code pose}, proxy de panoramique et vraie distance à l'auditeur. */
	private static void place(ThrusterVoice voice, ShipTransform pose, double lx, double ly, double lz) {
		pose.localToWorld(voice.localX, voice.localY, voice.localZ, WORLD);
		voice.worldX = WORLD.x;
		voice.worldY = WORLD.y;
		voice.worldZ = WORLD.z;
		voice.distance = ThrusterSoundLaws.panPosition(lx, ly, lz, WORLD.x, WORLD.y, WORLD.z, PAN);
		voice.panX = PAN[0];
		voice.panY = PAN[1];
		voice.panZ = PAN[2];
	}

	/** Volumes visés des deux variantes (§4.3), à la distance et aux poids de la voix ; renvoie le niveau perçu. */
	private static double aim(ThrusterVoice voice) {
		double gain = ThrusterSoundLaws.distanceGain(voice.distance, ThrusterSoundLaws.range(voice.type, voice.sum));
		voice.normalTarget = ThrusterSoundLaws.normalVolume(voice.volume, gain, voice.normalWeight);
		voice.hullTarget = ThrusterSoundLaws.hullVolume(voice.volume, voice.hullWeight);
		return ThrusterSoundLaws.level(voice.normalTarget, voice.hullTarget);
	}

	/** Vaisseau non candidat : aucune instance vivante ; ses voix visent et valent 0. */
	private static void silence(ShipSound ship) {
		for (ThrusterVoice voice : ship.voices) {
			if (voice != null) {
				voice.allocated = false;
				voice.normalTarget = 0.0;
				voice.hullTarget = 0.0;
				voice.normalVolume = 0.0;
				voice.hullVolume = 0.0;
				voice.pitch = voice.pitchTarget;
			}
		}
	}

	/**
	 * Étapes 6 et 7 pour un candidat. Vaisseau retenu : la pose de mi-tick (une allocation) replace ses voix qui jouent, puis les voix
	 * allouées visent leurs volumes à la distance précise ; une voix non allouée vise 0, puis sa boucle est relâchée. Les instances
	 * sont gérées avant le lissage : un démarrage remet les volumes lissés à 0 ({@link #start}) et le lissage du tick part de là, si
	 * bien qu'un démarrage différé (budget, essai bloqué, reprise après {@code /stopsound}) entre en fondu au lieu de sauter au volume
	 * atteint entre-temps. Le lissage d'une voix allouée ne dépend pas du moteur : sans pool (harnais), l'état du mixeur reste celui
	 * d'une voix qui joue.
	 */
	private static void mix(ShipSound ship, SoundManager sounds, double lx, double ly, double lz, long now) {
		AudibleSelection.Candidate candidate = ship.candidate;
		boolean selected = candidate.selected() && ship.state != null;
		ShipTransform pose = null;
		for (int v = 0; v < VOICES; v++) {
			ThrusterVoice voice = ship.voices[v];
			if (voice == null) {
				continue;
			}
			voice.allocated = candidate.allocated(v);
			boolean oneShot = selected && voice.event != ThrusterSoundGate.Event.NONE;
			if (selected && (voice.allocated || voice.hasLoops() || oneShot)) {
				if (pose == null) {
					// La position n'est poussée qu'une fois par tick : la pose de mi-tick réduit l'écart à ±v·dt/2 (§4.2) ; à bord,
					// l'auditeur est porté par cette même pose (ThrusterSoundListener), et B − L ne doit rien à la vitesse.
					pose = ship.state.renderTransform(0.5F);
				}
				place(voice, pose, lx, ly, lz);
			}
			if (voice.allocated) {
				aim(voice);
			} else {
				voice.normalTarget = 0.0;
				voice.hullTarget = 0.0;
			}
			manage(voice, ship.own, sounds, now);
			if (voice.allocated || voice.hasLoops()) {
				voice.normalVolume = ThrusterSoundLaws.smooth(voice.normalVolume, voice.normalTarget, ThrusterSoundTuning.VOICE_TAU, DT);
				voice.hullVolume = ThrusterSoundLaws.smooth(voice.hullVolume, voice.hullTarget, ThrusterSoundTuning.VOICE_TAU, DT);
				voice.pitch = ThrusterSoundLaws.smooth(voice.pitch, voice.pitchTarget, ThrusterSoundTuning.VOICE_TAU, DT);
			} else {
				voice.normalVolume = 0.0;
				voice.hullVolume = 0.0;
				voice.pitch = voice.pitchTarget;
			}
			if (oneShot) {
				oneShot(ship, voice, sounds);
			}
		}
	}

	/**
	 * Cycle de vie des boucles d'une voix (§4.4, §4.5) :
	 * <ul>
	 *   <li>une instance arrêtée par le moteur (arrêt général, {@code /stopsound}, rechargement) relâche la voix, avec un nouvel essai après
	 *       {@value ThrusterSoundTuning#RETRY_TICKS} ticks ;</li>
	 *   <li>quand les variantes qui ont une instance restent sous {@value ThrusterSoundTuning#RELEASE_LEVEL} (visé et lissé) pendant
	 *       {@value ThrusterSoundTuning#RELEASE_TICKS} ticks, les boucles sont relâchées ; une voix qui repart avant est reprise telle
	 *       quelle ;</li>
	 *   <li>étrangère devenue « à bord » et allouée : recalage, une paire neuve et l'ancienne normale qui fond à puissance égale, si le
	 *       budget tient la paire neuve à côté de l'ancienne normale. Sinon, si la paire neuve tient à la place de l'ancienne normale,
	 *       reprise ({@link #takeOver}) : une bascule sèche de repli, celle que la conception écarte d'ordinaire (§3, saut de phase),
	 *       retenue ici parce qu'elle ne dure qu'un tick et ne coupe rien. Sinon encore (budget plein de boucles désallouées qui
	 *       retombent, essai bloqué après un refus), l'ancienne normale continue de jouer seule et l'on réessaie au tick suivant ; cela
	 *       converge, puisque les autres voix ne sont pas allouées au-delà du budget moins 2 et que leurs boucles désallouées finissent
	 *       relâchées ;</li>
	 *   <li>une voix allouée sans boucle démarre : sa normale, et sa coque au même tick si elle est d'appartenance ; un refus
	 *       ({@code NOT_STARTED}) relâche la paire et bloque les essais pendant {@value ThrusterSoundTuning#RETRY_TICKS} ticks ;</li>
	 *   <li>« à bord » redevenue étrangère : la coque descend vers 0, puis est relâchée.</li>
	 * </ul>
	 * Plafond strict du budget ({@value ThrusterSoundTuning#MAX_LOOPS} instances vivantes) : un démarrage qui le dépasserait attend le tick
	 * suivant. Il se libère toujours : la sélection n'alloue pas plus que le budget, les voix non allouées retombent à 0 puis sont
	 * relâchées, un recalage dure {@value ThrusterSoundTuning#RESYNC_TICKS} ticks.
	 */
	private static void manage(ThrusterVoice voice, boolean own, SoundManager sounds, long now) {
		if (voice.hasLoops()) {
			if (!engineHolds(voice, sounds)) {
				releaseLoops(voice);
				voice.retryAt = now + ThrusterSoundTuning.RETRY_TICKS;
			} else {
				voice.quietTicks = loudestHeld(voice) < ThrusterSoundTuning.RELEASE_LEVEL ? voice.quietTicks + 1 : 0;
				if (voice.quietTicks >= ThrusterSoundTuning.RELEASE_TICKS) {
					releaseLoops(voice);
				}
			}
		}
		if (own && voice.allocated && voice.hasLoops() && voice.hull == null && voice.fading == null && now >= voice.retryAt) {
			if (liveLoops + ThrusterSoundTuning.OWN_LOOP_COST <= budget()) {
				// Un refus garde l'ancienne normale et bloque les essais : elle joue seule jusqu'au prochain.
				start(voice, true, sounds, now, true);
			} else if (liveLoops - ThrusterSoundTuning.FOREIGN_LOOP_COST + ThrusterSoundTuning.OWN_LOOP_COST <= budget()) {
				takeOver(voice, sounds, now);
			}
		}
		if (!voice.hasLoops()) {
			if (voice.allocated && now >= voice.retryAt) {
				start(voice, own, sounds, now, false);
			}
		} else if (!own && voice.hull != null && voice.hullVolume < ThrusterSoundTuning.RELEASE_LEVEL) {
			voice.hull.release();
			voice.hull = null;
			liveLoops--;
		}
		if (voice.fading != null) {
			// Recalage : l'ancienne normale suit cos, la nouvelle sin (copies non corrélées : puissance égale), puis l'ancienne est relâchée.
			voice.resyncTicks++;
			if (voice.resyncTicks > ThrusterSoundTuning.RESYNC_TICKS) {
				voice.fading.release();
				voice.fading = null;
				liveLoops--;
				voice.resyncTicks = 0;
			} else {
				double angle = 0.5 * Math.PI * voice.resyncTicks / ThrusterSoundTuning.RESYNC_TICKS;
				voice.fading.fade((float) Math.cos(angle));
				if (voice.normal != null) {
					voice.normal.fade((float) Math.sin(angle));
				}
			}
		}
	}

	/**
	 * Reprise : la paire neuve remplace l'ancienne normale (bascule sèche, sans fondu croisé), sa normale au volume lissé de l'ancienne
	 * (pas de trou), sa coque en fondu depuis 0. L'ancienne normale n'est relâchée qu'une fois la paire démarrée : si le moteur
	 * refuse, elle reste et joue seule jusqu'au prochain essai. Appelée quand la paire tient à sa place dans le budget.
	 */
	private static void takeOver(ThrusterVoice voice, SoundManager sounds, long now) {
		ThrusterLoopSound previous = voice.normal;
		double volume = voice.normalVolume;
		voice.normal = null;
		liveLoops--;
		start(voice, true, sounds, now, false);
		if (voice.hasLoops()) {
			previous.release();
			voice.normalVolume = volume;
		} else {
			voice.normal = previous;
			liveLoops++;
		}
	}

	/** Plus fort volume (visé ou lissé) des seules variantes qui ont une instance : une variante sans instance ne retient pas la voix. */
	private static double loudestHeld(ThrusterVoice voice) {
		double loudest = 0.0;
		if (voice.normal != null || voice.fading != null) {
			loudest = Math.max(voice.normalTarget, voice.normalVolume);
		}
		if (voice.hull != null) {
			loudest = Math.max(loudest, Math.max(voice.hullTarget, voice.hullVolume));
		}
		return loudest;
	}

	/**
	 * Démarre la normale de la voix, et sa coque si {@code pair}, l'une après l'autre dans ce tick : boucles statiques préchargées, même
	 * hauteur à chaque tick, l'écart entre les jumeaux reste constant. {@code resync} : la normale en place devient l'ancienne qui fond,
	 * et la nouvelle part de 0 (fondu croisé). Sinon, les volumes lissés repartent de 0 : un démarrage différé entre en fondu.
	 */
	private static void start(ThrusterVoice voice, boolean pair, SoundManager sounds, long now, boolean resync) {
		int cost = pair ? ThrusterSoundTuning.OWN_LOOP_COST : ThrusterSoundTuning.FOREIGN_LOOP_COST;
		if (liveLoops + cost > budget()) {
			return;
		}
		int type = voice.type.ordinal();
		ThrusterLoopSound normal = new ThrusterLoopSound(LOOPS[type][NORMAL], voice, false);
		ThrusterLoopSound hull = pair ? new ThrusterLoopSound(LOOPS[type][HULL], voice, true) : null;
		if (resync) {
			normal.fade(0.0F);
		}
		// Refus simulé par un test (TestHooks#setThrusterSoundRefusals), comme un moteur sans canal libre.
		SoundEngine.PlayResult result = TestHooks.takeThrusterSoundRefusal() ? SoundEngine.PlayResult.NOT_STARTED : play(sounds, normal);
		if (hull != null && result != SoundEngine.PlayResult.NOT_STARTED) {
			SoundEngine.PlayResult second = play(sounds, hull);
			if (second == SoundEngine.PlayResult.NOT_STARTED || result == SoundEngine.PlayResult.STARTED) {
				result = second;
			}
		}
		voice.lastLoopResult = result;
		if (result == SoundEngine.PlayResult.NOT_STARTED) {
			// Pas de périphérique, pool plein, fichier absent : la paire entière est relâchée (une moitié démarrée s'arrête à son tick).
			normal.release();
			if (hull != null) {
				hull.release();
			}
			voice.retryAt = now + ThrusterSoundTuning.RETRY_TICKS;
			return;
		}
		if (resync) {
			voice.fading = voice.normal;
			voice.resyncTicks = 0;
		} else {
			voice.normalVolume = 0.0;
			voice.hullVolume = 0.0;
		}
		voice.normal = normal;
		voice.hull = hull;
		voice.quietTicks = 0;
		liveLoops += cost;
		loopStarts++;
	}

	/** Le moteur tient encore chaque boucle de la voix. */
	private static boolean engineHolds(ThrusterVoice voice, SoundManager sounds) {
		return (voice.normal == null || sounds.isActive(voice.normal)) && (voice.hull == null || sounds.isActive(voice.hull))
			&& (voice.fading == null || sounds.isActive(voice.fading));
	}

	/** Relâche toutes les boucles de la voix (elles s'arrêtent à leur prochain tick). */
	private static void releaseLoops(ThrusterVoice voice) {
		if (voice.normal != null) {
			voice.normal.release();
			voice.normal = null;
			liveLoops--;
		}
		if (voice.hull != null) {
			voice.hull.release();
			voice.hull = null;
			liveLoops--;
		}
		if (voice.fading != null) {
			voice.fading.release();
			voice.fading = null;
			liveLoops--;
		}
		voice.resyncTicks = 0;
		voice.quietTicks = 0;
	}

	/**
	 * Son ponctuel signalé par la porte, pour une voix d'un vaisseau retenu (§4.4) : allumage au volume de la poussée cible
	 * (commandes × facteurs, {@link ThrustSmoothing#targets}), coupure au volume du pic de S de la phase ON ; puis gain de distance et
	 * poids de l'air. Les deux variantes partent au même tick, chacune seulement si son volume est audible ; chacune suit ensuite le
	 * poids de sa variante ({@link ThrusterOneShotSound}).
	 */
	private static void oneShot(ShipSound ship, ThrusterVoice voice, SoundManager sounds) {
		boolean start = voice.event == ThrusterSoundGate.Event.START;
		int type = voice.type.ordinal();
		SoundEvent normalEvent = start ? STARTS[type][NORMAL] : STOPS[type][NORMAL];
		SoundEvent hullEvent = start ? STARTS[type][HULL] : STOPS[type][HULL];
		ClientThrust.Ship thrust = ship.thrust;
		if (normalEvent == null || hullEvent == null || thrust == null) {
			return;
		}
		double sum;
		if (start) {
			for (int d = 0; d < ShipThrust.DIRECTIONS; d++) {
				COMMANDS[d] = thrust.command(d);
			}
			for (ThrusterType family : TYPES) {
				FACTORS[family.ordinal()] = thrust.factor(family);
			}
			ThrustSmoothing.targets(COMMANDS, FACTORS, TARGETS);
			sum = ship.acoustics.sum(voice.index, TARGETS);
		} else {
			sum = voice.gate.peakSum();
		}
		double volume = ThrusterSoundLaws.volume(voice.type, sum);
		double gain = ThrusterSoundLaws.distanceGain(voice.distance, ThrusterSoundLaws.range(voice.type, sum));
		double normal = ThrusterSoundLaws.normalVolume(volume, gain, voice.normalWeight);
		double hull = ThrusterSoundLaws.hullVolume(volume, voice.hullWeight);
		boolean played = false;
		if (ThrusterSoundLaws.audible(normal)) {
			voice.lastOneShotResult = play(sounds, new ThrusterOneShotSound(normalEvent, voice, false, (float) normal));
			played = true;
		}
		if (ThrusterSoundLaws.audible(hull)) {
			voice.lastOneShotResult = play(sounds, new ThrusterOneShotSound(hullEvent, voice, true, (float) hull));
			played = true;
		}
		if (played) {
			if (start) {
				startsPlayed++;
			} else {
				stopsPlayed++;
			}
		}
	}

	/** Démarrage par le moteur ; un refus est signalé une fois par événement (le moteur, lui, se tait le plus souvent). */
	private static SoundEngine.PlayResult play(SoundManager sounds, SoundInstance instance) {
		SoundEngine.PlayResult result = sounds.play(instance);
		if (result == SoundEngine.PlayResult.NOT_STARTED && WARNED.add(instance.getIdentifier())) {
			SpaceCraft.LOGGER.warn("Son de propulseur refusé par le moteur (NOT_STARTED) : {} ; {} ; nouvel essai des boucles dans {} ticks",
				instance.getIdentifier(), sounds.getChannelDebugString(), ThrusterSoundTuning.RETRY_TICKS);
		}
		return result;
	}

	/** Étape 8 : un vaisseau absent du parcours (déchargé, supprimé, sans propulseur) voit ses voix relâchées aussitôt, sans coupure jouée. */
	private static void sweep(long now) {
		for (int i = TRACKED.size() - 1; i >= 0; i--) {
			ShipSound ship = TRACKED.get(i);
			if (ship.seen == now) {
				continue;
			}
			drop(ship);
			SHIPS.remove(ship.id);
			int last = TRACKED.size() - 1;
			TRACKED.set(i, TRACKED.get(last));
			TRACKED.remove(last);
		}
	}

	private static void drop(ShipSound ship) {
		for (ThrusterVoice voice : ship.voices) {
			if (voice != null) {
				releaseLoops(voice);
				voice.dropped = true;
			}
		}
		ship.state = null;
	}

	/** Connexion, déconnexion, changement de niveau : toutes les instances relâchées, état vidé. */
	private static void clear() {
		for (int i = 0; i < TRACKED.size(); i++) {
			drop(TRACKED.get(i));
		}
		SHIPS.clear();
		TRACKED.clear();
		CANDIDATES.clear();
		CANDIDATE_SHIPS.clear();
		PREVIOUS.clear();
		AudibleSelection.select(CANDIDATES, PREVIOUS, ThrusterSoundTuning.MAX_SHIPS, budget(), RESULT);
		LISTENER.reset();
		liveLoops = 0;
	}

	// --- Lectures pour les tests -----------------------------------------------------------------------------------------

	/** Voix (vaisseau, famille, taille) au dernier tick, ou null si le vaisseau n'est pas suivi ou n'a pas cette voix. */
	public static @Nullable VoiceSnapshot voice(int shipId, ThrusterType type, boolean large) {
		ShipSound ship = SHIPS.get(shipId);
		ThrusterVoice voice = ship == null ? null : ship.voices[ThrusterAcoustics.voice(type, large)];
		if (voice == null) {
			return null;
		}
		SoundManager sounds = Minecraft.getInstance().getSoundManager();
		ThrusterLoopSound hull = voice.hull;
		return new VoiceSnapshot(voice.gate.on(), ship.own, ship.candidate.selected(), voice.allocated, voice.sum,
			voice.regime, voice.normalTarget, voice.hullTarget, voice.normalVolume, voice.hullVolume, voice.pitch, voice.panX, voice.panY,
			voice.panZ, voice.distance, voice.worldX, voice.worldY, voice.worldZ, LISTENER.x(), LISTENER.y(), LISTENER.z(), voice.normal != null, hull != null, voice.fading != null, voice.normal != null && sounds.isActive(voice.normal),
			hull != null && sounds.isActive(hull), hull != null && hull.isRelative() && hull.getX() == 0.0 && hull.getY() == 0.0 && hull.getZ() == 0.0,
			voice.lastLoopResult, voice.lastOneShotResult);
	}

	/** Instances de boucle vivantes, tous vaisseaux confondus (au plus le budget, {@value ThrusterSoundTuning#MAX_LOOPS}). */
	public static int loopInstances() {
		return liveLoops;
	}

	/**
	 * Instances de boucle des voix que le moteur tient vraiment ({@code SoundManager#isActive}) ; hors transitoire (arrêt par le moteur
	 * pas encore vu par le mixeur), égal à {@link #loopInstances}. Ne compte pas les instances relâchées que le moteur n'a pas encore
	 * ôtées.
	 */
	public static int heldLoops() {
		SoundManager sounds = Minecraft.getInstance().getSoundManager();
		int held = 0;
		for (int i = 0; i < TRACKED.size(); i++) {
			for (ThrusterVoice voice : TRACKED.get(i).voices) {
				if (voice != null) {
					held += held(sounds, voice.normal) + held(sounds, voice.hull) + held(sounds, voice.fading);
				}
			}
		}
		return held;
	}

	private static int held(SoundManager sounds, @Nullable ThrusterLoopSound loop) {
		return loop != null && sounds.isActive(loop) ? 1 : 0;
	}

	/** Instances allouées par la sélection au dernier tick (au plus le budget), indépendamment du moteur OpenAL. */
	public static int allocatedLoops() {
		return RESULT.loops();
	}

	/** Démarrages réussis d'une normale ou d'une paire, recalages compris, depuis le lancement (jamais remis à zéro). */
	public static long loopStarts() {
		return loopStarts;
	}

	/** Vaisseaux retenus au dernier tick, par rang. */
	public static int[] selectedShips() {
		int[] ships = new int[RESULT.size()];
		for (int i = 0; i < ships.length; i++) {
			ships[i] = RESULT.ship(i);
		}
		return ships;
	}

	/** Allumages joués (au moins une variante demandée au moteur, quel que soit son résultat) depuis la dernière remise à zéro. */
	public static long startsPlayed() {
		return startsPlayed;
	}

	/** Coupures jouées, comme {@link #startsPlayed}. */
	public static long stopsPlayed() {
		return stopsPlayed;
	}

	/** Temps moyen de {@link #tick} (ns) depuis la dernière remise à zéro. */
	public static double meanTickNanos() {
		return tickCount == 0 ? 0.0 : (double) tickNanos / tickCount;
	}

	/** Remet à zéro les mesures et les compteurs de sons ponctuels. */
	public static void resetStats() {
		tickNanos = 0;
		tickCount = 0;
		startsPlayed = 0;
		stopsPlayed = 0;
	}
}
