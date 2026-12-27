package com.spacecraft.ship.attach;

import com.spacecraft.network.payload.ShipViewPayload;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.math.ShipTransform;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * État d'un joueur non attaché face aux coques en mouvement ({@link HullGuard}, audit du 2026-12-05, 1.H2, sixième et septième
 * passages), dans sa session : serveur seul, thread serveur.
 * <ul>
 *   <li>position serveur jugée ({@link #posX}…) : celle de laquelle partent les rejeux, tenue à jour à chaque pas accepté (jugé ou
 *       non), poussée, détachement et téléportation ; sa génération ({@link #gen}) avance à chaque jugement et à chaque rupture
 *       de continuité (vraie téléportation, période sans contrôle) ; {@link #positionTick} dit seulement si le client est actif
 *       (fin de tick), jamais d'où part un rejeu ;</li>
 *   <li>par vaisseau (au plus {@link #MAX_SHIPS}) : tick de la dernière pose jugée ({@code τ_jugé}), valable pour la génération
 *       où il a été écrit et tant que le vaisseau n'a pas été téléporté ; plancher des vues (plus grand tick de vue retenu) ;
 *       recalages d'horloge annoncés. Un rang qui porte une pose jugée valable n'est jamais remplacé : un vaisseau de plus est
 *       ignoré (il sera jugé depuis le repli, {@link HullGuard}) ;</li>
 *   <li>vue en attente ({@link ShipViewPayload} reçue, pas encore consommée par un paquet de position jugé) ;</li>
 *   <li>horloge du client : plus grand tick retenu de sa dernière vue, et le tick serveur de son arrivée ;</li>
 *   <li>seau de jugements ({@link StepBudget}) et listes réutilisées de la phase large (vidées après chaque usage : aucune
 *       référence de vaisseau gardée).</li>
 * </ul>
 */
public final class HullView {
	/** Vaisseaux suivis au plus. */
	static final int MAX_SHIPS = 16;

	final int[] ids = new int[MAX_SHIPS];
	/** Tick de la dernière pose jugée (la position serveur y est hors de ses blocs, ou y a été poussée). */
	final double[] judged = new double[MAX_SHIPS];
	/** Durée d'extrapolation de la pose jugée (0 : historique ; huitième passage : le rejeu suivant repart le long de sa branche). */
	final double[] judgedExtrapolations = new double[MAX_SHIPS];
	/** Génération de {@link #judged} : valable seulement si c'est la génération courante. */
	final int[] judgedGen = new int[MAX_SHIPS];
	/** {@link ShipEntity#teleportCount} au jugement : un vaisseau téléporté depuis repart du repli. */
	final int[] teleports = new int[MAX_SHIPS];
	/** Plus grand tick de vue retenu pour ce vaisseau, NaN : aucun. */
	final double[] floors = new double[MAX_SHIPS];
	/**
	 * Plancher d'avant la dernière vue de ce vaisseau (après un éventuel recalage annoncé), NaN : aucun. Départ du rejeu sans pose
	 * jugée : jamais le plancher que la vue en attente vient de relever elle-même (un saut de vue se rejouerait depuis lui).
	 */
	final double[] startFloors = new double[MAX_SHIPS];
	/** Recalages d'horloge en arrière annoncés (modulo 256), −1 : inconnu. */
	final int[] resyncs = new int[MAX_SHIPS];
	/** Tick serveur du dernier recalage accepté (plancher abaissé). */
	final long[] resyncTicks = new long[MAX_SHIPS];
	/** Tick serveur du dernier usage (remplacement du moins récent). */
	final long[] touched = new long[MAX_SHIPS];
	int size;

	/** Vue en attente : vaisseaux, ticks effectifs et durées d'extrapolation retenus (bornés), plus grand de ces ticks. */
	final int[] viewIds = new int[ShipViewPayload.MAX_ENTRIES];
	final double[] viewTicks = new double[ShipViewPayload.MAX_ENTRIES];
	final double[] viewExtrapolations = new double[ShipViewPayload.MAX_ENTRIES];
	int viewSize;
	boolean viewPending;
	double viewMax = Double.NaN;
	/**
	 * Plus grand tick des entrées interpolées (ou tenues) de la vue en attente, NaN : aucune (huitième passage). Seul tick dont on tire
	 * la pose d'un vaisseau absent de la vue : une entrée extrapolée ou figée (vaisseau au repos, instantanés espacés) peut retarder.
	 */
	double viewMaxInterpolated = Double.NaN;

	/** Horloge du client : plus grand tick retenu de la dernière vue reçue (NaN : aucune), et tick serveur de son arrivée. */
	double clock = Double.NaN;
	long clockArrival;

	/** Génération de la position serveur (voir la classe). */
	int gen;
	/** Tick de vue auquel vaut la position serveur pour la fin de tick (client actif ?), NaN : inconnu. */
	double positionTick = Double.NaN;
	/** Position serveur (pieds) jugée. */
	double posX = Double.NaN;
	double posY = Double.NaN;
	double posZ = Double.NaN;
	/** Le joueur n'était plus contrôlé (créatif, règle) : à son retour, rupture de continuité. */
	boolean unguarded;
	/** Tick serveur du dernier rejeu à l'arrêt (un par tick au plus). */
	long standstillTick = Long.MIN_VALUE;
	/** Niveau de l'état : un changement de niveau l'efface (identifiants d'entité d'un autre niveau). */
	@Nullable Level level;
	/**
	 * Premier tick où le joueur est dans ce niveau (dixième passage) : apparition de l'entité, ou arrivée dans le niveau. Un rejeu sans
	 * pose jugée ne part jamais d'avant : le client n'était pas là pour y être poussé.
	 */
	double since = Double.NEGATIVE_INFINITY;
	/** Mémoires de l'écrasement gardées au départ du joueur encore à rendre (vaisseau pas encore chargé ; {@link CrushArchive}). */
	boolean restorePending;
	/** Tick du niveau du dernier essai de {@link CrushArchive#restore} : un par tick au plus (onzième passage, M-10.5). */
	long restoreTick = Long.MIN_VALUE;

	/** Une restauration est-elle due au tick {@code tick} : au plus une par tick (onzième passage, M-10.5) ? La note faite. */
	boolean restoreDue(long tick) {
		if (restoreTick == tick) {
			return false;
		}
		restoreTick = tick;
		return true;
	}

	/** Seau des jugements (rejeux d'une position ou d'une vue près d'une coque), payé au prorata des échantillons (huitième passage). */
	final StepBudget judgements = new StepBudget();
	/** Jetons pris dans le tick serveur {@link #tokensTick} (plafond par tick, {@link AttachSettings#hullJudgementTokensPerTickCap}). */
	double tokensTaken;
	long tokensTick = Long.MIN_VALUE;
	/** Candidats de la phase large ({@code ShipManager#collectNear}), réutilisée. */
	final List<ShipEntity> near = new ArrayList<>();
	/** Candidats retenus d'un jugement, réutilisée. */
	final List<ShipEntity> candidates = new ArrayList<>();
	/** Vaisseaux qui coincent le joueur ou sa monture ce tick ({@code HullGuard#crushTick}), réutilisée ; vide entre deux appels. */
	final List<ShipEntity> pins = new ArrayList<>(2);
	/**
	 * Vaisseaux autour du joueur ({@code HullGuard#shipsAround}, M-12.1), réutilisée, et sa requête dans l'index. Gardée jusqu'au
	 * prochain appel (mémo du tick) ou à l'effacement de l'état.
	 */
	final List<ShipEntity> around = new ArrayList<>();
	final List<ShipEntity> aroundNear = new ArrayList<>();
	/** Mémo de {@link #around} : tick, gestionnaire et compteur de ses changements, retard, zone couverte. */
	long aroundTick = Long.MIN_VALUE;
	@Nullable Object aroundManager;
	long aroundChanges;
	double aroundLag;
	double aroundMinX;
	double aroundMinY;
	double aroundMinZ;
	double aroundMaxX;
	double aroundMaxY;
	double aroundMaxZ;
	/** Tick de pose de chaque candidat retenu, réutilisé (agrandi au besoin). */
	private double[] candidateTicks = new double[8];
	/** Durée d'extrapolation de la pose de chaque candidat retenu, réutilisé. */
	private double[] candidateExtrapolations = new double[8];
	/** Poses du rejeu de chaque candidat ({@code HullGuard#path}), réutilisé (les poses sont oubliées à l'agrandissement près). */
	private ShipTransform[][] candidatePaths = new ShipTransform[8][];
	/** Pose vue de chaque candidat, réutilisé. */
	private ShipTransform[] candidatePoses = new ShipTransform[8];
	/** Mémoire de l'écrasement d'un vaisseau hors jugement (écrasement, pas contre un vaisseau immobile), réutilisée. */
	final HullPath.Crush scratchCrush = new HullPath.Crush();
	/** Mémoire de l'écrasement de chaque candidat pendant un jugement (neuvième passage), réutilisée. */
	private HullPath.Crush[] candidateCrushes = new HullPath.Crush[0];

	/** Écrasements en cours (neuvième passage, BL-A) : vaisseaux que la boîte recoupe (clé : identifiant ; monture : {@code ~id}). */
	static final int MAX_CRUSHES = 8;
	final int[] crushKeys = new int[MAX_CRUSHES];
	final HullPath.Crush[] crushes = new HullPath.Crush[MAX_CRUSHES];
	int crushSize;
	/** Vaisseaux perdus déjà jugés à la pose courante dans le tick {@link #rescuedTick} (BL-B ; sans rang compris). */
	final int[] rescued = new int[MAX_SHIPS];
	int rescuedSize;
	long rescuedTick = Long.MIN_VALUE;
	/** Échantillons de rejeu faits pour le serveur (fin de tick, arrêt, attente) dans le tick {@link #serverTick} (neuvième passage, BL-B). */
	int serverSamples;
	long serverTick = Long.MIN_VALUE;
	/**
	 * Le client doit être recalé à la confirmation de la téléportation en attente (neuvième passage, I-A) : cible déplacée par un
	 * recalage ({@code HullGuard#resync} : revendication refusée…) depuis son envoi.
	 */
	boolean resendOnConfirm;
	/**
	 * Pieds où sortir le joueur d'un vaisseau perdu, notés par un paquet refusé (neuvième passage, BL-B) : vanilla le renvoie d'abord
	 * à son départ (téléportation de refus), puis le garde l'y déplace ({@code HullGuard#onTeleported}).
	 */
	@Nullable Vec3 rescueTo;
	/** Cible envoyée de la téléportation en attente, notée à son premier déplacement ({@link #moved}). */
	boolean moved;
	double sentX;
	double sentY;
	double sentZ;

	HullView() {
		Arrays.fill(judged, Double.NaN);
		Arrays.fill(floors, Double.NaN);
		Arrays.fill(startFloors, Double.NaN);
		Arrays.fill(resyncs, -1);
		for (int i = 0; i < MAX_CRUSHES; i++) {
			crushes[i] = new HullPath.Crush();
		}
	}

	/** Mémoire de l'écrasement du vaisseau de clé {@code key} copiée dans {@code out} ({@code NONE} sans écrasement en cours). */
	void crushInto(int key, HullPath.Crush out) {
		boolean appeared = out.appeared;
		out.reset();
		for (int i = 0; i < crushSize; i++) {
			if (crushKeys[i] == key) {
				out.set(crushes[i]);
				break;
			}
		}
		out.appeared = appeared;
	}

	/** Une mémoire d'un vaisseau arrivé sur le joueur (écrasement vrai) ? */
	boolean arrived() {
		for (int i = 0; i < crushSize; i++) {
			if (crushKeys[i] >= 0 && crushes[i].kind() == HullPath.Crush.ARRIVED) {
				return true;
			}
		}
		return false;
	}

	/** Une mémoire de l'écrasement est-elle gardée pour la clé {@code key} ? */
	boolean hasCrush(int key) {
		for (int i = 0; i < crushSize; i++) {
			if (crushKeys[i] == key) {
				return true;
			}
		}
		return false;
	}

	/** Garde la mémoire {@code memory} du vaisseau de clé {@code key}, l'oublie si elle est {@code NONE} (table pleine : la plus ancienne cède). */
	void remember(int key, HullPath.Crush memory) {
		for (int i = 0; i < crushSize; i++) {
			if (crushKeys[i] == key) {
				if (memory.kind() == HullPath.Crush.NONE) {
					forgetCrush(i);
				} else {
					crushes[i].set(memory);
				}
				return;
			}
		}
		if (memory.kind() == HullPath.Crush.NONE) {
			return;
		}
		if (crushSize == MAX_CRUSHES) {
			forgetCrush(0);
		}
		crushKeys[crushSize] = key;
		crushes[crushSize].set(memory);
		crushSize++;
	}

	/** Oublie toutes les mémoires d'écrasement. */
	void forgetCrushes() {
		while (crushSize > 0) {
			forgetCrush(crushSize - 1);
		}
	}

	void forgetCrush(int index) {
		HullPath.Crush freed = crushes[index];
		for (int i = index; i < crushSize - 1; i++) {
			crushKeys[i] = crushKeys[i + 1];
			crushes[i] = crushes[i + 1];
		}
		crushSize--;
		crushes[crushSize] = freed;
		freed.reset();
	}

	/** Vaisseau perdu jugé à la pose courante dans ce tick (BL-B) : son rejeu repart de maintenant. */
	void rescue(int shipId, long now) {
		if (rescuedTick != now) {
			rescuedTick = now;
			rescuedSize = 0;
		}
		if (rescuedSize < rescued.length) {
			rescued[rescuedSize++] = shipId;
		}
	}

	boolean isRescued(int shipId, long now) {
		if (rescuedTick != now) {
			return false;
		}
		for (int i = 0; i < rescuedSize; i++) {
			if (rescued[i] == shipId) {
				return true;
			}
		}
		return false;
	}

	HullPath.Crush[] candidateCrushes(int count) {
		if (candidateCrushes.length < count) {
			HullPath.Crush[] grown = Arrays.copyOf(candidateCrushes, Math.max(count, candidateCrushes.length * 2));
			for (int i = candidateCrushes.length; i < grown.length; i++) {
				grown[i] = new HullPath.Crush();
			}
			candidateCrushes = grown;
		}
		return candidateCrushes;
	}

	/** Rang du vaisseau, ou −1. */
	int slot(int shipId) {
		for (int i = 0; i < size; i++) {
			if (ids[i] == shipId) {
				return i;
			}
		}
		return -1;
	}

	/** Le rang {@code slot} porte-t-il une pose jugée valable (génération courante) ? */
	boolean hasJudged(int slot) {
		return judgedGen[slot] == gen && !Double.isNaN(judged[slot]);
	}

	/**
	 * Rang du vaisseau, créé au besoin (sans pose jugée ni plancher) à la place du moins récemment servi parmi ceux qui ne portent
	 * aucune pose jugée valable et n'ont pas servi dans ce tick ; −1 si aucun ne convient (le vaisseau n'est pas suivi : jamais une
	 * pose jugée oubliée pour lui).
	 */
	int slotFor(int shipId, long now) {
		return slotFor(shipId, now, null);
	}

	/**
	 * Rang d'un candidat d'un jugement (huitième passage, I-1) : le sien s'il en a un, sinon un rang libre, sinon, comme
	 * {@link #slotFor(int, long)}, celui du moins récemment servi parmi ceux qui ne portent aucune pose jugée valable et n'ont pas
	 * servi dans ce tick. À défaut, les candidats passent avant les rangs qui ne servent qu'à la vue : celui du moins récemment servi
	 * parmi les vaisseaux qui ne sont pas candidats ({@code candidates}) et n'ont pas servi dans ce tick, pose jugée comprise (ce
	 * vaisseau, s'il redevient candidat, repart de la position jugée). −1 si aucun ne convient (tous candidats ou servis dans ce
	 * tick) : le candidat est rejoué sans rang, du tick de la position jugée (le repli à défaut), et rien n'est gardé pour lui.
	 */
	int candidateSlot(int shipId, long now, List<ShipEntity> candidates) {
		return slotFor(shipId, now, candidates);
	}

	private int slotFor(int shipId, long now, @Nullable List<ShipEntity> candidates) {
		int slot = slot(shipId);
		if (slot >= 0) {
			touched[slot] = now;
			return slot;
		}
		if (size < MAX_SHIPS) {
			slot = size++;
		} else {
			slot = -1;
			for (int i = 0; i < size; i++) {
				// Ni une pose jugée valable, ni un rang servi dans ce tick (une autre entrée de la même vue).
				if (!hasJudged(i) && touched[i] < now && (slot < 0 || touched[i] < touched[slot])) {
					slot = i;
				}
			}
			if (slot < 0 && candidates != null) {
				for (int i = 0; i < size; i++) {
					if (touched[i] < now && !isCandidate(ids[i], candidates) && (slot < 0 || touched[i] < touched[slot])) {
						slot = i;
					}
				}
			}
			if (slot < 0) {
				return -1;
			}
		}
		ids[slot] = shipId;
		judged[slot] = Double.NaN;
		judgedExtrapolations[slot] = 0.0;
		judgedGen[slot] = gen - 1;
		floors[slot] = Double.NaN;
		startFloors[slot] = Double.NaN;
		resyncs[slot] = -1;
		resyncTicks[slot] = Long.MIN_VALUE;
		teleports[slot] = 0;
		touched[slot] = now;
		return slot;
	}

	private static boolean isCandidate(int shipId, List<ShipEntity> candidates) {
		for (int i = 0; i < candidates.size(); i++) {
			if (candidates.get(i).getId() == shipId) {
				return true;
			}
		}
		return false;
	}

	/** Pose jugée {@code tick} (extrapolée de {@code extrapolation} ticks, 0 : historique) du vaisseau {@code ship} au rang {@code slot}. */
	void judge(int slot, double tick, double extrapolation, ShipEntity ship) {
		judged[slot] = tick;
		judgedExtrapolations[slot] = extrapolation;
		judgedGen[slot] = gen;
		teleports[slot] = ship.teleportCount();
	}

	/** Rang du vaisseau dans la vue en attente, ou −1 s'il n'y figure pas (ou qu'aucune vue n'attend). */
	int viewIndex(int shipId) {
		if (!viewPending) {
			return -1;
		}
		for (int i = 0; i < viewSize; i++) {
			if (viewIds[i] == shipId) {
				return i;
			}
		}
		return -1;
	}

	/** Tick retenu de la vue en attente pour ce vaisseau, ou NaN s'il n'y figure pas (ou qu'aucune vue n'attend). */
	double viewTick(int shipId) {
		int index = viewIndex(shipId);
		return index < 0 ? Double.NaN : viewTicks[index];
	}

	/** Place pour {@code count} ticks de candidats. */
	double[] candidateTicks(int count) {
		if (candidateTicks.length < count) {
			candidateTicks = new double[Math.max(count, candidateTicks.length * 2)];
		}
		return candidateTicks;
	}

	/** Place pour {@code count} durées d'extrapolation de candidats. */
	double[] candidateExtrapolations(int count) {
		if (candidateExtrapolations.length < count) {
			candidateExtrapolations = new double[Math.max(count, candidateExtrapolations.length * 2)];
		}
		return candidateExtrapolations;
	}

	/** Place pour {@code count} rejeux de candidats. */
	ShipTransform[][] candidatePaths(int count) {
		if (candidatePaths.length < count) {
			candidatePaths = new ShipTransform[Math.max(count, candidatePaths.length * 2)][];
		}
		return candidatePaths;
	}

	/** Place pour {@code count} poses vues de candidats. */
	ShipTransform[] candidatePoses(int count) {
		if (candidatePoses.length < count) {
			candidatePoses = new ShipTransform[Math.max(count, candidatePoses.length * 2)];
		}
		return candidatePoses;
	}

	/** Rupture de continuité : les poses jugées sont périmées. */
	void broken() {
		gen++;
		positionTick = Double.NaN;
	}

	/** Position jugée (pieds) : {@code x, y, z}. */
	void judgedAt(double x, double y, double z) {
		posX = x;
		posY = y;
		posZ = z;
	}

	/** La position serveur {@code x, y, z} est-elle celle du dernier jugement (à {@code tolerance} près) ? */
	boolean isJudgedPosition(double x, double y, double z, double tolerance) {
		return Math.abs(posX - x) <= tolerance && Math.abs(posY - y) <= tolerance && Math.abs(posZ - z) <= tolerance;
	}

	/** Tout oublier (attache acceptée, changement de niveau), sauf le seau. */
	void clear() {
		size = 0;
		viewSize = 0;
		viewPending = false;
		viewMax = Double.NaN;
		viewMaxInterpolated = Double.NaN;
		clock = Double.NaN;
		gen++;
		positionTick = Double.NaN;
		posX = Double.NaN;
		posY = Double.NaN;
		posZ = Double.NaN;
		unguarded = false;
		near.clear();
		candidates.clear();
		around.clear();
		aroundNear.clear();
		aroundTick = Long.MIN_VALUE;
		aroundManager = null;
		Arrays.fill(candidatePaths, null);
		Arrays.fill(candidatePoses, null);
		forgetCrushes();
		rescuedSize = 0;
		resendOnConfirm = false;
		moved = false;
		rescueTo = null;
	}

	/**
	 * Cible de la téléportation en attente déplacée de {@code sent} à {@code target} : notée la première fois (la cible que le client a
	 * reçue) ; à renvoyer à la confirmation ({@code resend}) si elle en diffère.
	 */
	void moveAwaitingTarget(Vec3 sent, Vec3 target, boolean resend) {
		if (!moved) {
			moved = true;
			sentX = sent.x;
			sentY = sent.y;
			sentZ = sent.z;
		}
		resendOnConfirm |= resend && (target.x != sentX || target.y != sentY || target.z != sentZ);
	}
}
