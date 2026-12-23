package com.spacecraft.client.ship;

import com.spacecraft.combat.FlameSamplers;
import com.spacecraft.content.block.ship.ThrusterAnchors;
import com.spacecraft.core.TestHooks;
import com.spacecraft.content.blockentity.ship.ThrusterBlockEntity;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.math.ShipTransform;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.ship.thrust.FlameRays;
import com.spacecraft.ship.thrust.PlumeGeometry;
import com.spacecraft.ship.thrust.PlumeStyle;
import com.spacecraft.ship.thrust.ThrustSmoothing;
import com.spacecraft.ship.thrust.ThrusterIndex;
import it.unimi.dsi.fastutil.HashCommon;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import org.joml.Quaterniondc;
import org.joml.Vector3d;
import org.jspecify.annotations.Nullable;

/**
 * Occultation de la flamme dessinée (THRUSTER_DAMAGE_DESIGN D14, §3.9 lot F), côté client, au tick et jamais pendant le rendu : pour
 * chaque bouche qui dessine une flamme, la longueur libre {@code F} des rayons de {@link FlameRays} (mêmes faisceaux que les dégâts),
 * avec les échantillonneurs communs aux dégâts ({@link FlameSamplers} : mêmes règles {@code BURN}/{@code HIT}/{@code STOP}) dans le
 * vaisseau porteur, le niveau client et les autres vaisseaux clients qui recoupent ses panaches. Le rendu coupe le dessin à
 * {@code min(L, F)} ({@link PlumeGeometry#emit}). Aucun dégât, aucune prédiction : on ne fait que mesurer.
 *
 * <ul>
 *   <li><b>Portée</b> : la flamme dessinée, pas la zone dangereuse : la plus longue que le rendu puisse tracer d'ici la prochaine
 *       évaluation ({@code L} au maximum de l'intensité lissée du tick précédent, de la courante et de la cible, scintillement maximal du
 *       style), plus {@value #REACH_MARGIN_PERCENT} %. Sans arrêt dans la portée, {@code F} est infinie (rien à couper, même si la
 *       flamme s'allonge avant la prochaine évaluation).</li>
 *   <li><b>Cadence</b> : chaque propulseur toutes les {@value #INTERVAL_TICKS} ticks (phase : hachage de sa case principale, les
 *       évaluations sont étalées), et tout de suite quand sa flamme s'allume, devient plus longue que la portée évaluée, ou quand le
 *       vaisseau a bougé depuis la dernière évaluation (déplacement de la bouche plus rotation portée sur la flamme) de plus de
 *       {@value #POSE_TOLERANCE} bloc si {@code F} est finie, de plus que la marge de portée sinon (un obstacle neuf ne peut entrer
 *       dans la flamme qu'au-delà). À l'extinction comme au rallumage, {@code F} est oubliée (infinie) : jamais celle d'une flamme
 *       passée.</li>
 *   <li><b>Budget</b> : au plus {@value #MAX_CELL_VISITS_PER_TICK} lectures de case par tick, tous vaisseaux confondus (réglable par
 *       les tests : {@link TestHooks#clientFlameCellBudget}) ; une évaluation interrompue est rejetée (le propulseur garde sa
 *       dernière {@code F} et reste dû). Règles des dégâts (relecture des lots B et F) : la première évaluation du tick va toujours
 *       au bout, même au-delà du budget (une évaluation plus chère que le budget ne bloque rien) ; la file tourne par vaisseau (ordre
 *       des identifiants) puis par propulseur, et reprend au vaisseau qui suit celui interrompu, ou à lui s'il n'a rien pu évaluer à
 *       ce tick : chaque vaisseau avance, aucun n'est affamé par un autre qui a toujours des évaluations dues.</li>
 *   <li><b>Monde</b> : chunk non chargé vu comme de l'air (bord des chunks reçus ou de la distance de vue : pas de coupe nette), là
 *       où les dégâts du serveur s'arrêtent ({@link FlameSamplers.WorldSampler}).</li>
 *   <li><b>Coût</b> : rayons réduits à la longueur libre ({@link FlameRays.Result#freeLengthOnly} : à l'air libre, le rayon central
 *       seul), échantillonneurs, repères et résultat réutilisés ; rien n'est gardé d'un tick à l'autre (ni niveau, ni stockage).</li>
 * </ul>
 * Thread du client ; coupé avec les effets de poussée ({@code -Dspacecraft.thrusterEffects=false} : {@link ClientThrust#tick} ne tourne
 * pas).
 */
final class ClientFlameOcclusion implements FlameSamplers.Budget {
	/** Période d'évaluation d'un propulseur (ticks), comme les dégâts. */
	static final int INTERVAL_TICKS = 4;
	/** Lectures de case au plus par tick client, tous vaisseaux confondus. */
	static final int MAX_CELL_VISITS_PER_TICK = 2048;
	/** Marge de portée au-delà de la plus longue flamme dessinable (pour cent). */
	static final int REACH_MARGIN_PERCENT = 10;
	/** Déplacement de la flamme (bouche et rotation, blocs) depuis la dernière évaluation au-delà duquel une {@code F} finie est refaite. */
	static final double POSE_TOLERANCE = 0.25;
	private static final double REACH_MARGIN = 1.0 + REACH_MARGIN_PERCENT / 100.0;
	private static final double[] NONE = new double[0];

	/** Passage du repère local du porteur à celui d'un échantillonneur : le monde ({@code to} nul) ou un autre vaisseau. */
	private static final class PoseTransform implements FlameRays.Transform {
		private ShipTransform from = ShipTransform.IDENTITY;
		private @Nullable ShipTransform to;

		void set(ShipTransform from, @Nullable ShipTransform to) {
			this.from = from;
			this.to = to;
		}

		@Override
		public Vector3d apply(double x, double y, double z, Vector3d dest) {
			from.localToWorld(x, y, z, dest);
			ShipTransform other = to;
			return other == null ? dest : other.worldToLocal(dest.x, dest.y, dest.z, dest);
		}
	}

	/** Repère d'un autre vaisseau, réutilisé : passage et échantillonneur de son stockage. */
	private final class OtherShip {
		final PoseTransform transform = new PoseTransform();
		final FlameSamplers.ShipSampler sampler = new FlameSamplers.ShipSampler(ClientFlameOcclusion.this);
		final FlameRays.Frame frame = new FlameRays.Frame(transform, sampler);
	}

	private final FlameSamplers.ShipSampler carrierSampler = new FlameSamplers.ShipSampler(this);
	private final FlameRays.Frame carrierFrame = FlameRays.Frame.local(carrierSampler);
	private final FlameSamplers.WorldSampler worldSampler = new FlameSamplers.WorldSampler(this, null, true);
	private final PoseTransform worldTransform = new PoseTransform();
	private final FlameRays.Frame worldFrame = new FlameRays.Frame(worldTransform, worldSampler);
	private final List<OtherShip> others = new ArrayList<>();
	private final List<FlameRays.Frame> frames = new ArrayList<>();
	private final FlameRays.Result result = FlameRays.Result.freeLengthOnly();
	/** Vaisseaux candidats du porteur en cours : ceux dont la boîte recoupe celle de ses panaches. */
	private final List<ShipEntity> candidates = new ArrayList<>();
	private @Nullable ShipEntity candidatesOf;
	private final Vector3d corner = new Vector3d();
	/** Position monde de la première bouche du propulseur suivi ({@link #track}, {@link #evaluate}). */
	private final Vector3d mouthWorld = new Vector3d();
	/** Ordre des vaisseaux du tick par identifiant croissant (indices dans la liste reçue), réutilisé. */
	private int[] order = new int[16];
	/** Boîte monde de travail ({@link #worldBox}) : minX, minY, minZ, maxX, maxY, maxZ. */
	private final double[] box = new double[6];
	private double[] scratchFree = NONE;
	private double[] scratchReach = NONE;
	/**
	 * Identifiant à partir duquel reprendre la file (le premier vaisseau d'identifiant au moins égal, sinon le plus petit) : celui
	 * qui suit le vaisseau interrompu au tick précédent, ou lui s'il n'avait rien pu évaluer ; {@link Integer#MIN_VALUE} : du début.
	 */
	private int resumeShip = Integer.MIN_VALUE;
	private boolean enabled = true;
	// Budget et mesures du tick.
	private int budget = MAX_CELL_VISITS_PER_TICK;
	private int cellVisits;
	private boolean exhausted;
	private int evaluations;
	private long lastNanos;
	private int lastCellVisits;
	private int lastEvaluations;
	private boolean lastExhausted;
	private long totalNanos;
	private long totalTicks;

	/**
	 * Une lecture de case de plus dans le budget du tick ; faux (et budget marqué épuisé) au-delà, sauf pendant la première évaluation
	 * du tick, qui va toujours au bout (comme les dégâts).
	 */
	@Override
	public boolean spend() {
		if (evaluations > 0 && cellVisits >= budget) {
			exhausted = true;
			return false;
		}
		cellVisits++;
		return true;
	}

	/** Plafond de lectures de case par tick : celui du jeu, ou celui d'un test ({@link TestHooks#clientFlameCellBudget}). */
	static int cellBudget() {
		int imposed = TestHooks.clientFlameCellBudget();
		return imposed > 0 ? imposed : MAX_CELL_VISITS_PER_TICK;
	}

	boolean enabled() {
		return enabled;
	}

	/** Coupe ou rétablit l'occultation (tests : captures avant et après) ; coupée, toute bouche a {@code F} infinie. */
	void setEnabled(boolean value) {
		enabled = value;
	}

	// --- Bouches d'un propulseur -----------------------------------------------------------------------------------

	/**
	 * Bouches de flamme de l'entrée {@code entry} (ancres, {@code s0}, faisceau), résolues sur l'état de sa case principale dans
	 * {@code storage} ; {@code F} oubliée (infinie), portées inconnues : la flamme est réévaluée dès qu'elle dessine.
	 */
	static void resolve(ClientThrust.Thruster thruster, ThrusterIndex.Entry entry, ShipBlockStorage storage) {
		BlockPos main = BlockPos.of(entry.pos());
		List<ThrusterBlockEntity.FlameMouth> flames = ThrusterBlockEntity.resolveFlameMouths(storage.getBlockState(main), main);
		thruster.flameEntry = entry;
		thruster.flames = flames;
		int count = flames.size();
		thruster.free = count == 0 ? NONE : new double[count];
		thruster.reach = count == 0 ? NONE : new double[count];
		thruster.needed = count == 0 ? NONE : new double[count];
		forget(thruster);
		thruster.due = false;
		thruster.litTick = Long.MIN_VALUE;
	}

	/** {@code F} oubliée (infinie), portées et pose d'évaluation inconnues : rien de coupé avant la prochaine évaluation. */
	private static void forget(ClientThrust.Thruster thruster) {
		Arrays.fill(thruster.free, Double.POSITIVE_INFINITY);
		Arrays.fill(thruster.reach, Double.NaN);
		thruster.posed = false;
	}

	/**
	 * Suivi d'un propulseur à ce tick (après le lissage et le fondu, jamais sauté même budget épuisé), vaisseau à la pose {@code pose} :
	 * longueur dessinable de chaque bouche ; s'il dessine au-delà de sa face avant, évaluation due à sa phase, à l'allumage, si une
	 * bouche dépasse sa portée évaluée, ou si le vaisseau a bougé ({@link #moved}). Flamme éteinte ou rallumée : {@code F} oubliée.
	 */
	void track(ClientThrust.Ship ship, ThrusterIndex.Entry entry, ClientThrust.Thruster thruster, float fadeTarget, long now,
			ShipTransform pose) {
		List<ThrusterBlockEntity.FlameMouth> flames = thruster.flames;
		PlumeStyle style = PlumeStyle.of(entry.type());
		if (!enabled || flames.isEmpty() || style == null) {
			return;
		}
		int channel = ThrustSmoothing.channel(entry.push(), entry.type());
		// Plus forte intensité que le rendu peut tracer avant la prochaine évaluation : lissée (tick précédent, courant) ou cible.
		double intensity = Math.max(Math.max(ship.plume.at(channel, 0.0F), ship.plume.current(channel)), ship.targets[channel])
			* Math.max(Math.max(thruster.fade, thruster.previousFade), fadeTarget);
		boolean lit = false;
		boolean grown = false;
		for (int m = 0; m < flames.size(); m++) {
			ThrusterBlockEntity.FlameMouth flame = flames.get(m);
			double needed = PlumeGeometry.length(style, flame.mouth().radius(), intensity, style.flicker());
			thruster.needed[m] = needed;
			if (needed > flame.start()) {
				lit = true;
				grown |= !(needed <= thruster.reach[m]);
			}
		}
		if (!lit) {
			// Flamme restée dans la tuyère : rien à couper ; la prochaine qui en sort est une nouvelle flamme, sans la F de celle-ci.
			if (thruster.posed || thruster.due) {
				forget(thruster);
				thruster.due = false;
			}
			return;
		}
		if (thruster.litTick != now - 1 && thruster.litTick != now) {
			// Rallumage (ou vaisseau resté sans flamme, donc sans suivi) : une F ancienne couperait la flamme en plein air.
			forget(thruster);
			grown = true;
		}
		if (grown || Math.floorMod(now + phase(entry.pos()), INTERVAL_TICKS) == 0 || moved(thruster, pose)) {
			thruster.due = true;
		}
		thruster.litTick = now;
	}

	/**
	 * Le vaisseau a-t-il bougé depuis la dernière évaluation au point de changer {@code F} ? Déplacement de la flamme : celui de la
	 * première bouche, plus la rotation portée sur la longueur de la flamme (et sur l'écart entre bouches, au plus un bloc) ; au-delà de
	 * {@value #POSE_TOLERANCE} bloc pour une bouche à {@code F} finie, au-delà de la marge de portée ({@code portée − L}) pour une bouche
	 * sans obstacle (un obstacle neuf ne peut entrer dans la flamme qu'au-delà).
	 */
	private boolean moved(ClientThrust.Thruster thruster, ShipTransform pose) {
		if (!thruster.posed) {
			return false;
		}
		List<ThrusterBlockEntity.FlameMouth> flames = thruster.flames;
		ThrusterAnchors.Mouth first = flames.getFirst().mouth();
		pose.localToWorld(first.x(), first.y(), first.z(), mouthWorld);
		double dx = mouthWorld.x - thruster.poseX;
		double dy = mouthWorld.y - thruster.poseY;
		double dz = mouthWorld.z - thruster.poseZ;
		double shift = Math.sqrt(dx * dx + dy * dy + dz * dz);
		Quaterniondc q = pose.rotation();
		double dot = Math.abs(q.x() * thruster.poseQx + q.y() * thruster.poseQy + q.z() * thruster.poseQz + q.w() * thruster.poseQw);
		double angle = dot >= 1.0 ? 0.0 : 2.0 * Math.acos(dot);
		for (int m = 0; m < flames.size(); m++) {
			double needed = thruster.needed[m];
			if (!(needed > flames.get(m).start())) {
				continue;
			}
			double moved = shift + angle * (needed + 1.0);
			double tolerance = thruster.free[m] < Double.POSITIVE_INFINITY ? POSE_TOLERANCE : thruster.reach[m] - needed;
			if (!(moved <= tolerance)) {
				return true;
			}
		}
		return false;
	}

	/** Décalage de phase d'un propulseur : hachage stable de sa case principale. */
	private static int phase(long mainPos) {
		return (int) (HashCommon.mix(mainPos) & 0x7FFF_FFFF);
	}

	// --- Évaluations du tick --------------------------------------------------------------------------------------

	/**
	 * Évaluations dues du tick, vaisseaux {@code ships} (avec leurs effets {@code states}, même ordre) en tourniquet par identifiant
	 * croissant à partir de {@link #resumeShip} ; s'arrête au budget épuisé (la première évaluation du tick va au bout).
	 */
	void tick(Level level, List<ShipEntity> ships, List<ClientThrust.Ship> states, long now) {
		budget = cellBudget();
		cellVisits = 0;
		exhausted = false;
		evaluations = 0;
		if (!enabled || ships.isEmpty()) {
			record(0L);
			resumeShip = Integer.MIN_VALUE;
			return;
		}
		long start = System.nanoTime();
		worldSampler.reset(level);
		int count = ships.size();
		sortById(ships);
		int first = 0;
		while (first < count && ships.get(order[first]).getId() < resumeShip) {
			first++;
		}
		resumeShip = Integer.MIN_VALUE;
		for (int i = 0; i < count; i++) {
			int index = order[(first + i) % count];
			ShipEntity ship = ships.get(index);
			int before = evaluations;
			if (!ship(level, ship, states.get(index))) {
				// Vaisseau suivant (débordement : retour au plus petit) s'il a avancé, lui sinon (il passe en tête et sa première
				// évaluation y va au bout) ; il garde son propulseur de reprise.
				resumeShip = evaluations > before ? ship.getId() + 1 : ship.getId();
				break;
			}
		}
		release();
		record(System.nanoTime() - start);
	}

	/** {@link #order} : indices de {@code ships} par identifiant croissant (tri par insertion : la liste arrive presque triée). */
	private void sortById(List<ShipEntity> ships) {
		int count = ships.size();
		if (order.length < count) {
			order = new int[Math.max(count, 2 * order.length)];
		}
		for (int i = 0; i < count; i++) {
			int id = ships.get(i).getId();
			int j = i;
			while (j > 0 && ships.get(order[j - 1]).getId() > id) {
				order[j] = order[j - 1];
				j--;
			}
			order[j] = i;
		}
	}

	private void record(long nanos) {
		lastNanos = nanos;
		lastCellVisits = cellVisits;
		lastEvaluations = evaluations;
		lastExhausted = exhausted;
		totalNanos += nanos;
		totalTicks++;
	}

	/** Rien n'est gardé d'un tick à l'autre : ni niveau, ni stockage, ni vaisseau. */
	private void release() {
		worldSampler.reset(null);
		carrierSampler.release();
		for (OtherShip other : others) {
			other.sampler.release();
			other.transform.set(ShipTransform.IDENTITY, null);
		}
		worldTransform.set(ShipTransform.IDENTITY, null);
		frames.clear();
		candidates.clear();
		candidatesOf = null;
	}

	/** Nettoyage (déconnexion, changement de niveau). */
	void clear() {
		release();
		resumeShip = Integer.MIN_VALUE;
	}

	/** Évaluations dues d'un vaisseau, à partir du propulseur interrompu ; faux si le budget s'est épuisé (reprise au tick suivant). */
	private boolean ship(Level level, ShipEntity entity, ClientThrust.Ship ship) {
		int count = ship.index.size();
		if (count == 0) {
			return true;
		}
		int first = Math.floorMod(ship.occlusionResume, count);
		// Deux passes sur les entrées (de la reprise à la fin, puis du début à la reprise) : sans copie de la liste.
		for (int pass = 0; pass < 2; pass++) {
			int index = 0;
			for (ThrusterIndex.Entry entry : ship.index.entries()) {
				boolean inPass = pass == 0 ? index >= first : index < first;
				int at = index++;
				if (!inPass) {
					continue;
				}
				ClientThrust.Thruster thruster = ship.thrusters.get(entry.pos());
				if (thruster == null || !thruster.due) {
					continue;
				}
				if (!evaluate(level, entity, thruster)) {
					ship.occlusionResume = at;
					return false;
				}
			}
		}
		ship.occlusionResume = 0;
		return true;
	}

	/** Rayons de toutes les bouches d'un propulseur ; faux si le budget s'est épuisé (rien n'est appliqué, le propulseur reste dû). */
	private boolean evaluate(Level level, ShipEntity carrier, ClientThrust.Thruster thruster) {
		List<ThrusterBlockEntity.FlameMouth> flames = thruster.flames;
		int count = flames.size();
		if (scratchFree.length < count) {
			scratchFree = new double[count];
			scratchReach = new double[count];
		}
		ShipTransform pose = carrier.getTransform();
		for (int m = 0; m < count; m++) {
			ThrusterBlockEntity.FlameMouth flame = flames.get(m);
			double needed = thruster.needed[m];
			if (!(needed > flame.start())) {
				scratchFree[m] = Double.POSITIVE_INFINITY;
				scratchReach[m] = Double.NaN;
				continue;
			}
			double reach = needed * REACH_MARGIN;
			frames(level, carrier, pose, flame, reach);
			FlameRays.trace(flame.mouth(), flame.start(), flame.beam(), reach, reach, frames, result);
			if (exhausted) {
				return false;
			}
			double free = result.freeLength();
			// Aucun arrêt dans la portée : rien à couper, même si la flamme s'allonge d'ici la prochaine évaluation.
			scratchFree[m] = free >= reach ? Double.POSITIVE_INFINITY : free;
			scratchReach[m] = reach;
		}
		System.arraycopy(scratchFree, 0, thruster.free, 0, count);
		System.arraycopy(scratchReach, 0, thruster.reach, 0, count);
		ThrusterAnchors.Mouth first = flames.getFirst().mouth();
		pose.localToWorld(first.x(), first.y(), first.z(), mouthWorld);
		Quaterniondc rotation = pose.rotation();
		thruster.posed = true;
		thruster.poseX = mouthWorld.x;
		thruster.poseY = mouthWorld.y;
		thruster.poseZ = mouthWorld.z;
		thruster.poseQx = rotation.x();
		thruster.poseQy = rotation.y();
		thruster.poseQz = rotation.z();
		thruster.poseQw = rotation.w();
		thruster.due = false;
		evaluations++;
		return true;
	}

	/**
	 * Repères d'une bouche : vaisseau porteur (local), monde, autres vaisseaux dont la boîte monde recoupe celle des rayons de la bouche
	 * (parmi les candidats du porteur, cherchés une fois par vaisseau et par tick).
	 */
	private void frames(Level level, ShipEntity carrier, ShipTransform pose, ThrusterBlockEntity.FlameMouth flame, double reach) {
		frames.clear();
		carrierSampler.reset(carrier.getStorage());
		frames.add(carrierFrame);
		worldSampler.reset();
		worldTransform.set(pose, null);
		frames.add(worldFrame);
		List<ShipEntity> near = candidates(level, carrier, pose);
		if (near.isEmpty()) {
			return;
		}
		var mouth = flame.mouth();
		double inflate = flame.beam().maxRadius() + 1.0;
		double ax = mouth.axis().getStepX();
		double ay = mouth.axis().getStepY();
		double az = mouth.axis().getStepZ();
		double x0 = mouth.x() + ax * flame.start();
		double y0 = mouth.y() + ay * flame.start();
		double z0 = mouth.z() + az * flame.start();
		double x1 = mouth.x() + ax * reach;
		double y1 = mouth.y() + ay * reach;
		double z1 = mouth.z() + az * reach;
		worldBox(pose, Math.min(x0, x1) - inflate, Math.min(y0, y1) - inflate, Math.min(z0, z1) - inflate, Math.max(x0, x1) + inflate,
			Math.max(y0, y1) + inflate, Math.max(z0, z1) + inflate);
		int used = 0;
		for (ShipEntity other : near) {
			if (other.isRemoved() || !other.getWorldBounds().intersects(box[0], box[1], box[2], box[3], box[4], box[5])) {
				continue;
			}
			if (used == others.size()) {
				others.add(new OtherShip());
			}
			OtherShip slot = others.get(used++);
			slot.sampler.reset(other.getStorage());
			slot.transform.set(pose, other.getTransform());
			frames.add(slot.frame);
		}
	}

	/** Autres vaisseaux dont la boîte monde recoupe celle des panaches du porteur à leur portée maximale (une recherche par tick). */
	private List<ShipEntity> candidates(Level level, ShipEntity carrier, ShipTransform pose) {
		if (candidatesOf == carrier) {
			return candidates;
		}
		candidatesOf = carrier;
		candidates.clear();
		ClientThrust.Ship thrust = ClientThrust.of(carrier.getId());
		double[] plumes = thrust == null ? null : thrust.plumeBounds();
		if (plumes == null) {
			return candidates;
		}
		// Portée d'élagage (1,15·Lmax) : elle couvre la portée des rayons (Lmax·1,1).
		worldBox(pose, plumes[0], plumes[1], plumes[2], plumes[3], plumes[4], plumes[5]);
		for (ShipEntity other : ShipManager.get(level).ships()) {
			if (other != carrier && !other.isRemoved() && !other.isUnreadable()
				&& other.getWorldBounds().intersects(box[0], box[1], box[2], box[3], box[4], box[5])) {
				candidates.add(other);
			}
		}
		return candidates;
	}

	/** Boîte monde (dans {@link #box}) d'une boîte locale du porteur : ses huit coins portés par la pose. */
	private void worldBox(ShipTransform pose, double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
		box[0] = box[1] = box[2] = Double.POSITIVE_INFINITY;
		box[3] = box[4] = box[5] = Double.NEGATIVE_INFINITY;
		for (int i = 0; i < 8; i++) {
			pose.localToWorld((i & 1) == 0 ? minX : maxX, (i & 2) == 0 ? minY : maxY, (i & 4) == 0 ? minZ : maxZ, corner);
			box[0] = Math.min(box[0], corner.x);
			box[1] = Math.min(box[1], corner.y);
			box[2] = Math.min(box[2], corner.z);
			box[3] = Math.max(box[3], corner.x);
			box[4] = Math.max(box[4], corner.y);
			box[5] = Math.max(box[5], corner.z);
		}
	}

	// --- Mesures --------------------------------------------------------------------------------------------------

	/** Durée (ns) des évaluations du dernier tick. */
	long lastNanos() {
		return lastNanos;
	}

	/** Lectures de case du dernier tick. */
	int lastCellVisits() {
		return lastCellVisits;
	}

	/** Propulseurs évalués au dernier tick. */
	int lastEvaluations() {
		return lastEvaluations;
	}

	/** Le budget s'est épuisé au dernier tick. */
	boolean lastExhausted() {
		return lastExhausted;
	}

	/** Durée moyenne (ns) par tick depuis la dernière remise à zéro. */
	double meanNanos() {
		return totalTicks == 0 ? 0.0 : (double) totalNanos / totalTicks;
	}

	void resetStats() {
		totalNanos = 0L;
		totalTicks = 0L;
	}
}
