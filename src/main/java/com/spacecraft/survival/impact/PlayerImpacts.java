package com.spacecraft.survival.impact;

import com.spacecraft.SpaceCraft;
import com.spacecraft.combat.Shooter;
import com.spacecraft.combat.WeaponRules;
import com.spacecraft.grid.construction.GridDamage;
import com.spacecraft.logic.GridAgent;
import com.spacecraft.registry.ModDamageTypes;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.attach.AttachFrames;
import com.spacecraft.ship.attach.AttachSettings;
import com.spacecraft.ship.attach.ServerShipAttachments;
import com.spacecraft.ship.attach.ShipAttachable;
import com.spacecraft.ship.attach.ShipAttachment;
import com.spacecraft.ship.attach.ShipEntityCollisions;
import com.spacecraft.ship.attach.ShipLocalCollider;
import com.spacecraft.ship.attach.ShipLocalGravity;
import com.spacecraft.ship.math.ShipTransform;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.space.EntityGravity;
import com.spacecraft.survival.FieldFallRules;
import com.spacecraft.survival.SuitService;
import com.spacecraft.survival.SuitSettings;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Predicate;
import net.fabricmc.fabric.api.entity.event.v1.ServerPlayerEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.Mth;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.BubbleColumnBlock;
import net.minecraft.world.level.block.HayBlock;
import net.minecraft.world.level.block.HoneyBlock;
import net.minecraft.world.level.block.PowderSnowBlock;
import net.minecraft.world.level.block.SlimeBlock;
import net.minecraft.world.level.block.SweetBerryBushBlock;
import net.minecraft.world.level.block.WebBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Chocs du personnage (COLLISION_DAMAGE.md §8), côté serveur : un joueur qui percute un bloc du monde ou une coque de vaisseau
 * en jetpack, ou en dérivant en apesanteur, se blesse selon la variation de sa vitesse relative à la surface touchée.
 *
 * <p><b>Autorité du serveur.</b> Rien ne vient d'un paquet « j'ai pris un choc » ni des drapeaux du client (« au sol »,
 * collision horizontale) : les vitesses sont tirées des positions acceptées par le serveur, une par paquet de position (un tick
 * client) — paquets vanilla hors vaisseau ({@code handlePlayerKnownMovement}, mixin C3d), pas locaux validés à bord
 * ({@code ServerShipAttachments#step}) — et les contacts sont cherchés par le serveur, à la position reçue, contre ses propres
 * blocs et vaisseaux (une coque en mouvement à la pose que voyait le client, d'après son retard estimé). Le client ne peut
 * pas traverser un bloc (rejeu anticheat vanilla, validation des pas locaux) ; il ne peut pas non plus effacer l'approche en
 * s'annonçant arrêté juste avant le contact ({@link ImpactHistory#approach} : le freinage maximal possible est déduit des
 * vitesses plus anciennes).
 *
 * <p><b>Régime.</b> Le joueur est « suivi » ({@link #owns}) tant que le jetpack est utilisable, qu'il dérive en
 * apesanteur, ou qu'il y dériverait sans le champ d'un vaisseau dont il n'est pas l'occupant ({@link #active} : la chute vers un
 * vaisseau se juge comme une dérive). Pendant ce régime, les dégâts de chute vanilla (et la chute locale à bord) sont annulés : aucun double compte.
 * Jetpack coupé ou à sec en gravité, le régime cesse aussitôt et le joueur redevient un joueur Minecraft ordinaire : la chute
 * vanilla reprend, comptée à partir de là (et depuis le sommet s'il montait encore), son élan vers le bas compté comme la
 * hauteur qui le donnerait ({@code v² / 2g} : couper le jetpack juste avant le sol n'efface pas la vitesse). Les
 * {@link SuitSettings#jetpackFallGraceTicks} ticks qui suivent, la chute vanilla reste annulée (paquets en vol) et c'est le
 * choc qui juge un contact. Hors régime (marche, saut, chute sans jetpack en gravité), vanilla seul.
 * Dans le même tick qu'un crash de vaisseau ({@code CrashInjuries}), le délai d'invulnérabilité vanilla ne garde que la plus
 * forte des deux blessures.
 *
 * <p><b>Coque en mouvement</b> (audit de sécurité du 2026-12-05, 4.H4) : la part du choc qu'apporte la coque (au-delà de l'élan
 * propre du joueur, {@link ImpactTracker.Impact#ownSpeedChange}) relève du vaisseau qui bouge ({@code GridDamage#blameOf} : son
 * joueur responsable, ou l'éperonneur qui l'a lancé). Ses règles des dégâts physiques ({@code WeaponRules#mayHurtPhysically} :
 * équipage toujours, autre joueur avec la règle {@code pvp}) la permettent : choc entier, imputé au joueur responsable s'il est
 * connecté et que la victime n'est pas de l'équipage ; sinon, seule la part propre compte (comme contre une coque immobile). Armes
 * coupées ({@link WeaponRules#sparesOthers}), la vitesse que cette coque lui a donnée ne compte pas non plus dans le choc suivant : être
 * projeté contre un mur est la suite du même choc.
 * Vaisseau sans propriétaire ni pilote : choc entier, sans attaquant.
 *
 * <p><b>Jamais un choc</b> : téléportation (commande, portail, passage de tranche, montée ou entrée dans la Terre,
 * réapparition, changement de dimension), changement de repère (attache, détachement, attache imposée), pas local corrigé,
 * passager, décélération expliquée par le monde (toile d'araignée, fluide, échelle, bloc qui ralentit), contact prolongé (appui,
 * glissade), souffle de décompression récent, créatif et spectateur.
 */
public final class PlayerImpacts {
	/** Épaisseur de la tranche cherchée devant une face de la boîte (blocs) : le client s'arrête au contact exact. */
	static final double CONTACT_GAP = 0.01;
	/** Retrait des arêtes de la tranche : une face ne touche pas ce que touche sa voisine (le sol sous un mur). */
	static final double CONTACT_INSET = 1.0E-3;
	/** Retard d'affichage des vaisseaux chez le client (ticks) : {@code ClientShipState.INTERPOLATION_DELAY_TICKS} + 1. */
	static final int CLIENT_SHIP_DELAY_TICKS = 3;
	/** Marge (ticks) de la fenêtre de poses d'une coque en mouvement autour du retard estimé. */
	static final int LAG_MARGIN_TICKS = 3;
	/** Vitesse maximale d'un vaisseau (blocs/tick) : rayon de recherche des coques en mouvement. */
	static final double MAX_SHIP_SPEED = 5.0;
	/** Distance maximale (blocs) parcourue par une coque entre deux poses essayées. */
	static final double MOVING_STEP = 0.3;
	/**
	 * Sans nouvelle position depuis ce nombre de ticks, un choc de coque en attente est jugé sur un joueur immobile : le
	 * client vanilla n'envoie rien tant qu'il ne bouge pas (arrêté contre une coque qui s'éloigne).
	 */
	static final int STILL_TICKS = 3;
	/** Vitesse (blocs/tick) sous laquelle un échantillon compte comme un arrêt (fin de l'élan d'un souffle). */
	static final double STILL_SPEED = 0.05;
	/** Au-delà de ce volume (blocs³), la recherche des blocs qui ralentissent se limite à la boîte d'arrivée. */
	private static final double MAX_SCAN_VOLUME = 96.0;

	/** Compteurs d'un joueur (tests, débogage). */
	public static final class Stats {
		/** Chocs relevés (au-dessus du seuil d'examen), qu'ils blessent ou non. */
		public int impacts;
		/** Chocs relevés hors régime ou excusés (aucun dégât). */
		public int consumed;
		/** Chocs qui ont infligé des dégâts. */
		public int hurts;
		public double lastSpeedChange;
		public float lastDamage;
		public float totalDamage;
		/** Remises à zéro (téléportations, changements de repère, corrections). */
		public int resets;
		/** Échantillons dont la décélération s'explique par le monde. */
		public int explained;
		/**
		 * Chocs dont la part d'une coque en mouvement a été refusée par les règles de son vaisseau (audit 4.H4) : seule la part
		 * propre du joueur a compté.
		 */
		public int foreignRefused;
	}

	static final class State {
		final ServerPlayer player;
		final ImpactTracker tracker = new ImpactTracker(SuitSettings.impactWindowSamples);
		/** Repère des échantillons : −1 le monde, sinon l'identifiant du vaisseau porteur. */
		int frameShip = -1;
		boolean owned;
		long lastOwnedTick = Long.MIN_VALUE / 2;
		long excusedUntil = Long.MIN_VALUE / 2;
		/** Vitesse (m/s) retirée des chocs jusqu'à {@link #excusedUntil} (souffle de décompression). */
		double excusedSpeed;
		/** Dernier tick où un souffle a poussé le joueur, ou une coque ({@link #thrown}). */
		long excuseRefreshTick = Long.MIN_VALUE / 2;
		/** La vitesse excusée vient d'une coque qui n'avait pas le droit de le blesser : elle ne dépasse jamais celle qu'il garde. */
		boolean thrown;
		/** Tick du dernier échantillon (position acceptée). */
		long lastSampleTick = Long.MIN_VALUE / 2;
		/**
		 * Audit 4.H4 : responsable de chaque coque en mouvement touchée récemment (UUID du vaisseau), pris au contact ; il sert si le
		 * vaisseau a disparu avant la confirmation du choc (détruit, déchargé).
		 */
		final Map<UUID, Hull> hulls = new HashMap<>();
		final Stats stats = new Stats();

		State(ServerPlayer player) {
			this.player = player;
		}

		void reset() {
			tracker.reset();
			stats.resets++;
		}
	}

	/** Responsable d'une coque en mouvement ({@link GridDamage#blameOf}) et tick où il a été pris. */
	private record Hull(Shooter shooter, long tick) {
	}

	/** Âge (ticks) au-delà duquel le responsable d'une coque est repris au contact suivant. */
	private static final int HULL_REFRESH_TICKS = 5;
	/** Âge (ticks) au-delà duquel le responsable d'une coque est oublié (bien plus que l'attente d'une confirmation). */
	private static final int HULL_KEEP_TICKS = 40;

	private static final Map<UUID, State> STATES = new HashMap<>();

	private PlayerImpacts() {
	}

	public static void initialize() {
		ServerTickEvents.END_LEVEL_TICK.register(PlayerImpacts::tick);
		ServerPlayerEvents.LEAVE.register(player -> STATES.remove(player.getUUID()));
		ServerLifecycleEvents.SERVER_STOPPED.register(server -> STATES.clear());
	}

	/** État du joueur, recréé si l'instance a changé (réapparition : on repart de zéro). */
	static State state(ServerPlayer player) {
		State state = STATES.get(player.getUUID());
		if (state == null || state.player != player) {
			state = new State(player);
			STATES.put(player.getUUID(), state);
		}
		return state;
	}

	private static @Nullable State existing(ServerPlayer player) {
		State state = STATES.get(player.getUUID());
		return state != null && state.player == player ? state : null;
	}

	/** Compteurs du joueur (tests). */
	public static Stats stats(ServerPlayer player) {
		return state(player).stats;
	}

	/** Le joueur est-il dans le régime des chocs (jetpack, dérive, ou chute qui en suit une) ? */
	public static boolean owns(ServerPlayer player) {
		State state = existing(player);
		return state != null && state.owned;
	}

	/** Dans le régime ce tick ou dans les {@code ticks} derniers ticks (dégâts de chute vanilla annulés). */
	public static boolean ownedRecently(ServerPlayer player, int ticks) {
		State state = existing(player);
		return state != null && (state.owned || state.lastOwnedTick >= player.level().getGameTime() - ticks);
	}

	// --- Événements ------------------------------------------------------------------------------

	/** Toute téléportation serveur (mixin C3c) : l'historique ne vaut plus rien. */
	public static void onTeleport(ServerPlayer player) {
		state(player).reset();
	}

	/**
	 * Joueur dans le souffle d'une décompression, qui peut lui donner jusqu'à {@code speedPerTick} (blocs/tick) : cette vitesse
	 * est retirée de ses chocs (le souffle seul ne blesse pas) jusqu'à son premier choc ou son premier arrêt une fois le souffle
	 * passé, au plus {@link SuitSettings#impactBlowoutGraceTicks} ticks.
	 */
	public static void excuse(ServerPlayer player, double speedPerTick) {
		State state = state(player);
		long now = player.level().getGameTime();
		state.excusedUntil = now + SuitSettings.impactBlowoutGraceTicks;
		state.excusedSpeed = Math.max(0.0, speedPerTick) * ImpactModel.TICKS_PER_SECOND;
		state.excuseRefreshTick = now;
		state.thrown = false;
	}

	/**
	 * Armes coupées, une coque dont le choc vient d'être refusé a donné au joueur {@code speed} (m/s) : le mur où elle l'envoie ne le
	 * blesse pas non plus de cette vitesse. Même excuse qu'un souffle, jusqu'à son premier choc ou son premier arrêt, sans jamais réduire
	 * celle qui court déjà ; elle fond avec l'élan ({@link #settleThrown}), et dure donc plus longtemps : dériver jusqu'au mur prend du temps.
	 */
	private static void excuseThrow(State state, double speed, long now) {
		state.excusedSpeed = now <= state.excusedUntil ? Math.max(state.excusedSpeed, speed) : speed;
		state.thrown = true;
		state.excusedUntil = Math.max(state.excusedUntil, now + SuitSettings.impactThrownGraceTicks);
		state.excuseRefreshTick = now;
	}

	/** Un joueur projeté par une coque qui ralentit perd d'autant son excuse : la vitesse qu'il reprend ensuite est la sienne. */
	private static void settleThrown(State state, long now, Vec3 movement) {
		if (state.thrown && now <= state.excusedUntil && now - state.excuseRefreshTick > 2) {
			state.excusedSpeed = Math.min(state.excusedSpeed, movement.length() * ImpactModel.TICKS_PER_SECOND);
		}
	}

	/**
	 * Fin de l'élan donné par un souffle ou une coque : une fois le souffle passé (plus de poussée depuis 2 ticks), la marge cesse dès que
	 * le joueur s'arrête ou heurte quelque chose ({@code settled}).
	 */
	private static void settleExcuse(State state, long now, boolean settled) {
		if (settled && state.excusedUntil >= now && now - state.excuseRefreshTick > 2) {
			state.excusedUntil = Long.MIN_VALUE / 2;
		}
	}

	/**
	 * Attache acceptée (revendication du client) : la dernière vitesse monde devient la vitesse relative au point du vaisseau,
	 * dans son repère local, à la pose que voyait le client.
	 */
	public static void onAttached(ServerPlayer player, ShipEntity ship, ShipTransform pose, double poseTick, Vec3 feet) {
		State state = state(player);
		Vec3 world = state.frameShip == -1 ? state.tracker.lastVelocity() : null;
		Vec3 local = null;
		if (world != null) {
			Vec3 eye = AttachFrames.eyeWorld(pose, feet, player.getEyeHeight());
			local = pose.toLocalDir(world.subtract(ship.poseHistory().pointVelocityPerTick(poseTick, eye)));
		}
		state.frameShip = ship.getId();
		state.tracker.rebase(local);
	}

	/** Attache imposée par le serveur (sortie de poste, reconnexion, transition, scission) : on repart sans historique. */
	public static void onServerAttached(ServerPlayer player, ShipEntity ship) {
		State state = state(player);
		state.frameShip = ship.getId();
		state.reset();
	}

	/**
	 * Détachement (annoncé ou imposé) au point local {@code feet}, à la pose {@code pose} du tick {@code poseTick} : la dernière
	 * vitesse locale devient une vitesse monde (vitesse du point du vaisseau comprise). Sans vaisseau, on repart sans historique.
	 * {@code heldMotion} : vitesse monde (blocs/tick) d'un joueur qu'un bloc du monde retenait ({@link #onHeld} a déjà jugé ce choc), sinon null.
	 */
	public static void onDetached(ServerPlayer player, @Nullable ShipEntity ship, @Nullable ShipTransform pose, double poseTick, Vec3 feet,
		@Nullable Vec3 heldMotion) {
		State state = state(player);
		Vec3 local = ship != null && state.frameShip == ship.getId() ? state.tracker.lastVelocity() : null;
		Vec3 world = null;
		if (local != null && pose != null) {
			Vec3 eye = AttachFrames.eyeWorld(pose, feet, player.getEyeHeight());
			world = heldMotion != null ? heldMotion : ship.poseHistory().pointVelocityPerTick(poseTick, eye).add(pose.toWorldDir(local));
		}
		state.frameShip = -1;
		state.tracker.rebase(world);
		if (world == null) {
			state.stats.resets++;
		}
	}

	/**
	 * Un bloc du monde retient à bord un joueur que son vaisseau y portait (docs/TRAVERSEE_DESIGN.md) : {@code stopped}, la vitesse monde
	 * (blocs/tick) qu'il y perd, est un choc comme un autre (mêmes seuils, même régime). La part du vaisseau relève de ses règles, comme celle
	 * de toute coque en mouvement ; seul ce que le joueur y ajoutait en se déplaçant à bord est la sienne.
	 */
	public static void onHeld(ServerPlayer player, ShipEntity ship, ShipAttachment attachment, Vec3 stopped) {
		double speed = stopped.length();
		if (speed < ImpactModel.watchedApproach()) {
			return;
		}
		Vec3 direction = stopped.scale(1.0 / speed);
		double own = Mth.clamp(speed - AttachFrames.pointVelocityPerTick(ship, ship.getTransform(), player.getEyePosition()).dot(direction), 0.0, speed);
		ServerLevel level = player.level();
		float multiplier = Direction.getApproximateNearest(direction) == Direction.DOWN
			? landingMultiplier(player, slab(player.getBoundingBox(), Direction.DOWN, CONTACT_GAP, 0.0, CONTACT_INSET), level::getBlockState) : 1.0F;
		apply(player, state(player), new ImpactTracker.Impact(speed * ImpactModel.TICKS_PER_SECOND, multiplier, direction,
			own * ImpactModel.TICKS_PER_SECOND, ship.getUUID()), active(player, SuitService.jetpackUsable(player), attachment, ship));
	}

	/** Pas local refusé (correction imposée) : le client repart du point du serveur, à l'arrêt. */
	public static void onCorrected(ServerPlayer player) {
		state(player).reset();
	}

	// --- Échantillons ----------------------------------------------------------------------------

	/**
	 * Position vanilla acceptée (mixin C3d, {@code handlePlayerKnownMovement}, après {@code absSnapTo}) : déplacement d'un tick
	 * client, dans le monde. Passagers et joueurs attachés n'y passent pas (branche « passager »).
	 */
	public static void onWorldMove(ServerPlayer player, Vec3 movement) {
		if (player.isPassenger() || ShipAttachable.isAttached(player) || !Double.isFinite(movement.lengthSqr())) {
			return;
		}
		State state = state(player);
		if (state.frameShip != -1) {
			// Détachement que le serveur n'a pas vu passer (ne devrait pas arriver) : pas de conversion.
			state.frameShip = -1;
			state.reset();
		}
		ServerLevel level = player.level();
		state.lastSampleTick = level.getGameTime();
		boolean jetpack = SuitService.jetpackUsable(player);
		boolean active = active(player, jetpack, null, null);
		double braking = ImpactModel.braking(jetpack, EntityGravity.feltStrength(player));
		AABB box = player.getBoundingBox();
		ImpactTracker tracker = state.tracker;
		if (decelerates(tracker, movement, braking) && sweep(box, movement, area -> slowsInWorld(level, area))) {
			tracker.observeExplained(movement);
			state.stats.explained++;
			return;
		}
		List<ImpactTracker.Contact> contacts = new ArrayList<>(2);
		double watched = ImpactModel.watchedApproach();
		for (Direction direction : Direction.values()) {
			Vec3 d = direction.getUnitVec3();
			if (tracker.approach(d, Vec3.ZERO, braking) < watched) {
				continue;
			}
			AABB slab = slab(box, direction, CONTACT_GAP, 0.0, CONTACT_INSET);
			boolean world = !level.noBlockCollision(player, slab);
			if (world || restingShipContact(level, slab)) {
				float multiplier = world && direction == Direction.DOWN ? landingMultiplier(player, slab, level::getBlockState) : 1.0F;
				contacts.add(new ImpactTracker.Contact(d, Vec3.ZERO, direction.ordinal(), false, multiplier));
			}
		}
		movingShipContacts(level, player, state, box, tracker.maxSpeed(), contacts);
		ImpactTracker.Impact impact = tracker.observe(movement, contacts, braking);
		if (impact != null) {
			apply(player, state, impact, active);
		}
		settleThrown(state, level.getGameTime(), movement);
		settleExcuse(state, level.getGameTime(), movement.lengthSqr() < STILL_SPEED * STILL_SPEED);
	}

	/**
	 * Pas local validé d'un joueur attaché ({@code ServerShipAttachments#step}), de {@code oldFeet} à {@code newFeet} : un tick
	 * client dans le repère du vaisseau, où la coque est immobile.
	 */
	public static void onLocalStep(ServerPlayer player, ShipEntity ship, Vec3 oldFeet, Vec3 newFeet) {
		State state = state(player);
		if (state.frameShip != ship.getId()) {
			state.frameShip = ship.getId();
			state.reset();
		}
		Vec3 movement = newFeet.subtract(oldFeet);
		state.lastSampleTick = player.level().getGameTime();
		ShipAttachment attachment = ShipAttachable.of(player);
		boolean jetpack = SuitService.jetpackUsable(player);
		boolean active = active(player, jetpack, attachment, ship);
		double gravity = ShipLocalGravity.at(ship, ship.getTransform(), player, newFeet).length();
		double braking = ImpactModel.braking(jetpack, gravity);
		ShipBlockStorage storage = ship.getStorage();
		AABB box = AttachFrames.localBox(player, newFeet);
		ImpactTracker tracker = state.tracker;
		if (decelerates(tracker, movement, braking) && sweep(box, movement, area -> slowsInStorage(storage, area))) {
			tracker.observeExplained(movement);
			state.stats.explained++;
			return;
		}
		List<ImpactTracker.Contact> contacts = new ArrayList<>(2);
		double watched = ImpactModel.watchedApproach();
		for (Direction direction : Direction.values()) {
			Vec3 d = direction.getUnitVec3();
			if (tracker.approach(d, Vec3.ZERO, braking) < watched) {
				continue;
			}
			AABB slab = slab(box, direction, CONTACT_GAP, 0.0, CONTACT_INSET);
			if (!ShipLocalCollider.isFree(storage, slab)) {
				float multiplier = direction == Direction.DOWN ? landingMultiplier(player, slab, storage::getBlockState) : 1.0F;
				contacts.add(new ImpactTracker.Contact(d, Vec3.ZERO, direction.ordinal(), false, multiplier));
			}
		}
		ImpactTracker.Impact impact = tracker.observe(movement, contacts, braking);
		if (impact != null) {
			apply(player, state, impact, active);
		}
		settleThrown(state, player.level().getGameTime(), movement);
		settleExcuse(state, player.level().getGameTime(), movement.lengthSqr() < STILL_SPEED * STILL_SPEED);
	}

	// --- Régime ----------------------------------------------------------------------------------

	/** Fin de tick de niveau : régime de chaque joueur, chute vanilla remise à zéro pendant le régime. */
	static void tick(ServerLevel level) {
		if (level.players().isEmpty()) {
			return;
		}
		long now = level.getGameTime();
		// Copie : un choc peut tuer un joueur pendant le parcours.
		for (ServerPlayer player : List.copyOf(level.players())) {
			State state = state(player);
			ShipAttachment attachment = ShipAttachable.of(player);
			ShipEntity ship = attachment != null ? ServerShipAttachments.shipOf(player) : null;
			boolean jetpack = SuitService.jetpackUsable(player);
			if (active(player, jetpack, attachment, ship)) {
				state.owned = true;
			} else if (state.owned) {
				// Jetpack coupé ou à sec en gravité, fin de la dérive : joueur ordinaire, la chute vanilla reprend dès maintenant.
				state.owned = false;
				handOverFall(player, state, attachment, ship, now);
			}
			if (state.owned) {
				player.resetFallDistance();
				state.lastOwnedTick = now;
			}
			// Plus aucune position depuis quelques ticks : le joueur est immobile.
			settleExcuse(state, now, now - state.lastSampleTick >= STILL_TICKS);
			if (!state.hulls.isEmpty()) {
				state.hulls.values().removeIf(hull -> now - hull.tick() > HULL_KEEP_TICKS || hull.tick() > now);
			}
			if (player.isPassenger() || !player.isAlive() || player.isSpectator()) {
				state.tracker.reset();
			} else if (state.tracker.pendingCount() > 0 && now - state.lastSampleTick >= STILL_TICKS) {
				// Choc de coque en attente, plus aucune position : le joueur est arrêté (échantillon immobile).
				state.lastSampleTick = now;
				double gravity = attachment != null && ship != null ? ShipLocalGravity.at(ship, ship.getTransform(), player, attachment.actualFeet()).length()
					: EntityGravity.feltStrength(player);
				ImpactTracker.Impact impact = state.tracker.observe(Vec3.ZERO, List.of(), ImpactModel.braking(jetpack, gravity));
				if (impact != null) {
					apply(player, state, impact, active(player, jetpack, attachment, ship));
				}
			}
		}
	}

	/**
	 * Le régime commence ou se prolonge : jetpack utilisable, dérive en apesanteur, ou champ d'un vaisseau dont le joueur n'est pas
	 * l'occupant là où il dériverait sans lui, dehors comme à bord d'un vaisseau sans gravité (vivant, ni créatif ni spectateur).
	 */
	static boolean active(ServerPlayer player, boolean jetpack, @Nullable ShipAttachment attachment, @Nullable ShipEntity ship) {
		if (!player.isAlive() || player.isSpectator() || player.getAbilities().invulnerable) {
			return false;
		}
		return jetpack || drifting(player, attachment, ship)
			|| (attachment == null ? FieldFallRules.weightlessWithoutShips(player) : weightlessWithoutOtherShips(player, attachment, ship));
	}

	/**
	 * Dérive en apesanteur sans jetpack, jugée par le serveur avec les conditions de {@code ZeroGravityDrift} (client) : gravité
	 * ressentie au plus le seuil de sortie de l'orientation libre (le client n'y entre qu'au seuil d'entrée : le serveur est le
	 * plus large des deux).
	 */
	public static boolean drifting(ServerPlayer player, @Nullable ShipAttachment attachment, @Nullable ShipEntity ship) {
		if (heldOtherwise(player) || attachment == null && player.onClimbable()) {
			return false;
		}
		double gravity;
		if (attachment != null) {
			if (ship == null) {
				return false;
			}
			gravity = ShipLocalGravity.at(ship, ship.getTransform(), player, attachment.actualFeet()).length();
		} else {
			gravity = EntityGravity.feltStrength(player);
		}
		return gravity <= SuitSettings.freeOrientationExitGravity;
	}

	/**
	 * Joueur à bord qui y dériverait sans les champs des autres vaisseaux : ses chocs restent ceux de la dérive. Sans cela, le générateur du
	 * vaisseau voisin le rendrait invulnérable, la chute locale ne blessant pas dans l'espace. Ne permet pas de planer : il pèse
	 * ({@code ServerShipAttachments}, vol sans appui).
	 */
	private static boolean weightlessWithoutOtherShips(ServerPlayer player, ShipAttachment attachment, @Nullable ShipEntity ship) {
		return ship != null && !heldOtherwise(player)
			&& ShipLocalGravity.withoutOtherShips(ship, ship.getTransform(), player, attachment.actualFeet()).length() <= SuitSettings.freeOrientationExitGravity;
	}

	/** Porté par autre chose que la gravité : ni dérive ni chute. */
	private static boolean heldOtherwise(ServerPlayer player) {
		return player.isPassenger() || player.isSleeping() || player.getAbilities().flying || player.isInLiquid() || player.isFallFlying()
			|| player.hasEffect(MobEffects.LEVITATION);
	}

	/**
	 * Fin du régime : la chute vanilla (ou la chute locale à bord) reprend la main. Un joueur qui descend à {@code v} y entre
	 * comme un joueur vanilla qui tombe à cette vitesse : distance de chute d'au moins {@code v² / 2g}, la hauteur qui la donne
	 * (vitesse du dernier échantillon, s'il date de ce tick ou du précédent ; immobile, rien). Un joueur qui monte n'y gagne
	 * rien : vanilla remet la distance à zéro tant qu'il monte, la chute part du sommet.
	 */
	private static void handOverFall(ServerPlayer player, State state, @Nullable ShipAttachment attachment, @Nullable ShipEntity ship, long now) {
		Vec3 velocity = now - state.lastSampleTick <= 1 ? state.tracker.lastVelocity() : null;
		if (velocity == null) {
			return;
		}
		if (attachment == null) {
			double gravity = player.getGravity();
			double down = -velocity.y;
			if (state.frameShip == -1 && gravity > 1.0E-6 && down > 0.0) {
				player.fallDistance = Math.max(player.fallDistance, down * down / (2.0 * gravity));
			}
		} else if (ship != null && state.frameShip == ship.getId()) {
			Vec3 gravity = ShipLocalGravity.at(ship, ship.getTransform(), player, attachment.actualFeet());
			double g = gravity.length();
			double down = g > 1.0E-6 ? velocity.dot(gravity) / g : 0.0;
			if (down > 0.0) {
				ServerShipAttachments.seedLocalFall(player, down * down / (2.0 * g));
			}
		}
	}

	// --- Dégâts ----------------------------------------------------------------------------------

	private static void apply(ServerPlayer player, State state, ImpactTracker.Impact impact, boolean active) {
		Stats stats = state.stats;
		stats.impacts++;
		stats.lastSpeedChange = impact.speedChange();
		ServerLevel level = player.level();
		long now = level.getGameTime();
		// Les ticks qui suivent la fin du régime, la chute vanilla est encore annulée : c'est le choc qui juge un contact.
		boolean owned = state.owned || active || now - state.lastOwnedTick <= SuitSettings.jetpackFallGraceTicks;
		// Souffle de décompression récent : sa vitesse ne compte pas (lu avant que le choc ne termine l'excuse, ci-dessous). Impulsion
		// d'une charge de vent : chute ignorée (vanilla).
		boolean blownOut = now <= state.excusedUntil;
		double excusedSpeed = state.excusedSpeed;
		double speedChange = blownOut ? Math.max(0.0, impact.speedChange() - excusedSpeed) : impact.speedChange();
		// Le choc termine le vol dû au souffle (une fois le souffle passé).
		settleExcuse(state, now, true);
		boolean excused = player.isIgnoringFallDamageFromCurrentImpulse();
		// Audit 4.H4 : la part du choc qu'apporte une coque en mouvement relève de son vaisseau ; refusée par ses règles (PvP coupé,
		// joueur hors de l'équipage), seule la part propre du joueur compte. Vaisseau disparu depuis le contact : son responsable pris
		// au contact. Multijoueur seulement : en solo, le choc entier compte, sans attaquant, comme avant l'audit (revue du lot A).
		ServerPlayer attacker = null;
		if (impact.source() != null && impact.ownSpeedChange() < impact.speedChange() && GridAgent.ownerRequired(level.getServer())) {
			Hull recorded = state.hulls.get(impact.source());
			Shooter hull = level.getEntity(impact.source()) instanceof ShipEntity ship && !ship.isRemoved() ? GridDamage.blameOf(level, ship)
				: recorded == null ? null : recorded.shooter();
			if (hull == null || WeaponRules.answersForEntities(hull) && !WeaponRules.mayHurtPhysically(level, hull, player)) {
				double own = impact.ownSpeedChange();
				speedChange = blownOut ? Math.max(0.0, own - excusedSpeed) : own;
				stats.foreignRefused++;
				if (WeaponRules.sparesOthers(level)) {
					excuseThrow(state, impact.speedChange() - own, now);
				}
			} else if (WeaponRules.answersForEntities(hull) && !hull.isCrew(player)) {
				attacker = hull.attacker(level);
			}
		}
		float amount = ImpactModel.damage(speedChange) * impact.multiplier();
		stats.lastDamage = 0.0F;
		if (!owned || excused || !player.isAlive() || player.isSpectator() || player.getAbilities().invulnerable) {
			stats.consumed++;
			SpaceCraft.LOGGER.debug(String.format(Locale.ROOT, "%s : choc à %.1f m/s sans dégâts (régime %s, excusé %s)", player.getScoreboardName(),
				impact.speedChange(), owned, excused));
			return;
		}
		if (amount <= 0.0F || !level.getGameRules().get(GameRules.FALL_DAMAGE)) {
			return;
		}
		stats.lastDamage = amount;
		stats.totalDamage += amount;
		stats.hurts++;
		LivingEntity.Fallsounds sounds = player.getFallSounds();
		level.playSound(null, player.getX(), player.getY(), player.getZ(), amount > 4.0F ? sounds.big() : sounds.small(), SoundSource.PLAYERS, 1.0F,
			1.0F);
		SpaceCraft.LOGGER.debug(String.format(Locale.ROOT, "%s : choc à %.1f m/s (direction %s, facteur %.1f), %.1f points de vie",
			player.getScoreboardName(), impact.speedChange(), impact.direction(), impact.multiplier(), amount));
		player.hurtServer(level, player.damageSources().source(ModDamageTypes.IMPACT, attacker), amount);
	}

	// --- Contacts --------------------------------------------------------------------------------

	/**
	 * Tranche contre la face {@code direction} de la boîte : {@code outside} au-delà de la face, {@code inside} en deçà, arêtes
	 * retirées de {@code inset}.
	 */
	static AABB slab(AABB b, Direction direction, double outside, double inside, double inset) {
		return switch (direction) {
			case DOWN -> new AABB(b.minX + inset, b.minY - outside, b.minZ + inset, b.maxX - inset, b.minY + inside, b.maxZ - inset);
			case UP -> new AABB(b.minX + inset, b.maxY - inside, b.minZ + inset, b.maxX - inset, b.maxY + outside, b.maxZ - inset);
			case NORTH -> new AABB(b.minX + inset, b.minY + inset, b.minZ - outside, b.maxX - inset, b.maxY - inset, b.minZ + inside);
			case SOUTH -> new AABB(b.minX + inset, b.minY + inset, b.maxZ - inside, b.maxX - inset, b.maxY - inset, b.maxZ + outside);
			case WEST -> new AABB(b.minX - outside, b.minY + inset, b.minZ + inset, b.minX + inside, b.maxY - inset, b.maxZ - inset);
			case EAST -> new AABB(b.maxX - inside, b.minY + inset, b.minZ + inset, b.maxX + outside, b.maxY - inset, b.maxZ - inset);
		};
	}

	/** Un vaisseau au repos (endormi, garé, ancré : pose identique chez le client) a un bloc dans la tranche. */
	private static boolean restingShipContact(Level level, AABB slab) {
		ShipManager ships = ShipManager.get(level);
		if (ships.size() == 0 || !ships.anyIntersecting(slab)) {
			return false;
		}
		for (ShipEntity ship : ships.intersecting(slab)) {
			if (!ship.isUnreadable() && ShipEntityCollisions.isAtRest(ship)
				&& !ShipLocalCollider.isFree(ship.getStorage(), ship.getTransform().toLocalAabb(slab))) {
				return true;
			}
		}
		return false;
	}

	/**
	 * Coques en mouvement touchées : le client voit un vaisseau avec un retard ({@link #CLIENT_SHIP_DELAY_TICKS} plus sa
	 * latence) ; la boîte du joueur est comparée aux poses de l'historique dans cette fenêtre, la face au contact (à la distance
	 * parcourue par la coque en un demi-tick près) la plus proche du retard estimé l'emporte. Le choc attend la confirmation de
	 * l'échantillon suivant ({@link ImpactTracker}).
	 */
	private static void movingShipContacts(ServerLevel level, ServerPlayer player, State state, AABB box, double playerSpeed,
		List<ImpactTracker.Contact> out) {
		ShipManager ships = ShipManager.get(level);
		if (ships.size() == 0) {
			return;
		}
		int lag = CLIENT_SHIP_DELAY_TICKS + Math.round(Math.max(0, player.connection.latency()) / 50.0F);
		int maxK = Math.min(lag + LAG_MARGIN_TICKS, AttachSettings.poseHistoryTicks - 1);
		int minK = Math.max(0, lag - LAG_MARGIN_TICKS);
		AABB search = box.inflate(1.0 + MAX_SHIP_SPEED * maxK);
		if (!ships.anyIntersecting(search)) {
			return;
		}
		long now = level.getGameTime();
		boolean foreignHulls = GridAgent.ownerRequired(level.getServer());
		Vec3 center = box.getCenter();
		for (ShipEntity ship : ships.intersecting(search)) {
			if (ship.isUnreadable() || ShipEntityCollisions.isAtRest(ship) || ship.poseHistory().size() == 0) {
				continue;
			}
			// Sous-pas : la coque avance d'au plus MOVING_STEP bloc entre deux poses essayées ; tolérance d'un demi-sous-pas.
			double speed = Math.min(MAX_SHIP_SPEED, ship.poseHistory().pointVelocityPerTick(now - lag, center).length());
			if (speed + playerSpeed < ImpactModel.watchedApproach() || !ship.getWorldBounds().inflate(1.0 + speed * (maxK + 1)).intersects(box)) {
				// Approche relative trop lente pour compter, ou coque hors de portée pendant toute la fenêtre.
				continue;
			}
			int steps = Math.max(1, Mth.ceil(speed / MOVING_STEP));
			double tolerance = CONTACT_GAP + 0.5 * speed / steps;
			ShipBlockStorage storage = ship.getStorage();
			int span = (maxK - minK) * steps;
			// Poses essayées de la plus proche du retard estimé à la plus lointaine : la première au contact l'emporte.
			for (int i = 0; i <= 2 * span; i++) {
				int offset = (i + 1) / 2 * (i % 2 == 0 ? 1 : -1);
				double tick = now - lag - (double) offset / steps;
				if (tick < now - maxK - 1.0E-9 || tick > now - minK + 1.0E-9) {
					continue;
				}
				ShipTransform pose = ship.poseHistory().at(tick);
				if (pose == null) {
					continue;
				}
				AABB local = pose.toLocalAabb(box);
				if (!ShipLocalCollider.isFree(storage, local.deflate(tolerance))) {
					// Enfoncé dans la coque à cette pose : ce n'est pas celle que voyait le client.
					continue;
				}
				Direction touched = null;
				for (Direction direction : Direction.values()) {
					if (!ShipLocalCollider.isFree(storage, slab(local, direction, tolerance, tolerance, CONTACT_INSET + tolerance))) {
						touched = direction;
						break;
					}
				}
				if (touched != null) {
					Vec3 d = pose.toWorldDir(touched.getUnitVec3()).normalize();
					Vec3 surface = ship.poseHistory().pointVelocityPerTick(tick, center);
					out.add(new ImpactTracker.Contact(d, surface, Direction.getApproximateNearest(d).ordinal(), true, 1.0F, ship.getUUID()));
					// Responsable de la coque pris au contact (audit 4.H4, multijoueur seulement) : le vaisseau peut disparaître avant
					// la confirmation.
					Hull hull = state.hulls.get(ship.getUUID());
					if (foreignHulls && (hull == null || now - hull.tick() > HULL_REFRESH_TICKS || hull.tick() > now)) {
						state.hulls.put(ship.getUUID(), new Hull(GridDamage.blameOf(level, ship), now));
					}
					break;
				}
			}
		}
	}

	/**
	 * Facteur des dégâts d'un atterrissage sur les blocs de la tranche sous les pieds, comme {@code Block#fallOn} : bloc de
	 * slime 0 (sauf accroupi), botte de foin et bloc de miel 0,2, lit 0,5 ; le plus clément des blocs touchés.
	 */
	private static float landingMultiplier(ServerPlayer player, AABB slab, Function<BlockPos, BlockState> states) {
		float multiplier = 1.0F;
		for (BlockPos pos : BlockPos.betweenClosed(Mth.floor(slab.minX), Mth.floor(slab.minY), Mth.floor(slab.minZ), Mth.floor(slab.maxX),
			Mth.floor(slab.maxY), Mth.floor(slab.maxZ))) {
			Block block = states.apply(pos).getBlock();
			float factor = 1.0F;
			if (block instanceof SlimeBlock && !player.isSuppressingBounce()) {
				factor = 0.0F;
			} else if (block instanceof HayBlock || block instanceof HoneyBlock) {
				factor = 0.2F;
			} else if (block instanceof BedBlock) {
				factor = 0.5F;
			}
			multiplier = Math.min(multiplier, factor);
		}
		return multiplier;
	}

	// --- Décélérations expliquées ----------------------------------------------------------------

	/** La vitesse a chuté de plus que le freinage possible depuis l'échantillon précédent. */
	private static boolean decelerates(ImpactTracker tracker, Vec3 movement, double braking) {
		Vec3 last = tracker.lastVelocity();
		return last != null && last.distanceToSqr(movement) > braking * braking;
	}

	/** Le volume balayé par la boîte pendant le tick (borné), ou la boîte d'arrivée seule, satisfait {@code test}. */
	private static boolean sweep(AABB box, Vec3 movement, Predicate<AABB> test) {
		AABB swept = box.expandTowards(movement.reverse());
		double volume = swept.getXsize() * swept.getYsize() * swept.getZsize();
		return test.test(volume <= MAX_SCAN_VOLUME ? swept : box);
	}

	/** Un bloc du monde de la zone (ou juste sous elle) ralentit le joueur sans le heurter. */
	private static boolean slowsInWorld(Level level, AABB area) {
		for (BlockPos pos : blocksOf(area)) {
			if (slows(level.getBlockState(pos))) {
				return true;
			}
		}
		return false;
	}

	private static boolean slowsInStorage(ShipBlockStorage storage, AABB area) {
		for (BlockPos pos : blocksOf(area)) {
			if (slows(storage.getBlockState(pos))) {
				return true;
			}
		}
		return false;
	}

	/** Blocs de la zone, plus la demi-hauteur de bloc dessous (bloc qui règle la vitesse de marche, comme vanilla). */
	private static Iterable<BlockPos> blocksOf(AABB area) {
		return BlockPos.betweenClosed(Mth.floor(area.minX), Mth.floor(area.minY - 0.5), Mth.floor(area.minZ), Mth.floor(area.maxX - 1.0E-7),
			Mth.floor(area.maxY - 1.0E-7), Mth.floor(area.maxZ - 1.0E-7));
	}

	/**
	 * Bloc qui freine un corps sans l'arrêter : fluide, colonne de bulles, échelle et liane, toile d'araignée, buisson de baies,
	 * neige poudreuse, bloc de miel, sable des âmes (facteur de vitesse sous 1).
	 */
	static boolean slows(BlockState state) {
		if (state.isAir()) {
			return false;
		}
		Block block = state.getBlock();
		return !state.getFluidState().isEmpty() || state.is(BlockTags.CLIMBABLE) || block instanceof WebBlock || block instanceof SweetBerryBushBlock
			|| block instanceof PowderSnowBlock || block instanceof HoneyBlock || block instanceof BubbleColumnBlock || block.getSpeedFactor() < 1.0F;
	}
}
