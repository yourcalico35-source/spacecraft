package com.spacecraft.survival.drift;

import com.spacecraft.SpaceCraft;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.attach.AttachSettings;
import com.spacecraft.ship.attach.ServerShipAttachments;
import com.spacecraft.ship.attach.ShipAttachable;
import com.spacecraft.ship.attach.ShipBlocksAround;
import com.spacecraft.ship.attach.ShipLocalCollider;
import com.spacecraft.ship.attach.ShipPusher;
import com.spacecraft.ship.attach.StepBudget;
import com.spacecraft.ship.math.ShipTransform;
import com.spacecraft.space.EntityGravity;
import com.spacecraft.survival.SuitRuntime;
import com.spacecraft.survival.SuitService;
import com.spacecraft.survival.SuitSettings;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;
import net.fabricmc.fabric.api.entity.event.v1.ServerPlayerEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.gamerule.v1.GameRuleBuilder;
import net.minecraft.core.BlockPos;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.common.ClientboundPingPacket;
import net.minecraft.network.protocol.game.ClientboundEntityEventPacket;
import net.minecraft.network.protocol.game.ClientboundExplodePacket;
import net.minecraft.network.protocol.game.ClientboundPlayerPositionPacket;
import net.minecraft.network.protocol.game.ClientboundSetEntityMotionPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.util.Util;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.PositionMoveRotation;
import net.minecraft.world.entity.Relative;
import net.minecraft.world.entity.projectile.FishingHook;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.gamerules.GameRule;
import net.minecraft.world.level.gamerules.GameRuleCategory;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Élan d'un joueur en apesanteur, contrôlé par le serveur (P5_DESIGN §15, R2 ; audit de sécurité de la 0.3.0, fiche 50). Le client calcule
 * son mouvement en dérive et en jetpack ; le serveur vérifie ici qu'il ne gagne pas de vitesse sans cause, et mesure la poussée réellement
 * donnée par le jetpack ({@link SuitRuntime#oweThrust}).
 *
 * <p><b>Priorité : ne jamais gêner un joueur honnête.</b> Seul un gain de vitesse est examiné, par déplacement reçu et non par tick du
 * serveur (un réseau saccadé ne change rien), et il est d'abord confronté à tout ce qui l'explique, du moins au plus coûteux :
 * <ol>
 *   <li>la dérive elle-même : garder ou perdre de la vitesse, d'où qu'elle vienne, ne demande rien ;</li>
 *   <li>le jetpack, utilisable maintenant ou il y a peu : jusqu'à sa poussée et sa vitesse maximales, par rapport au monde ou au vaisseau
 *       quitté (amortisseurs relatifs) ;</li>
 *   <li>toute vitesse que le serveur a envoyée au client, dans l'ordre ({@link DriftLedger}) : recul, flèche, explosion, charge de vent,
 *       canne à pêche, souffle, téléportation, perle, portail, et n'importe quel mod qui passe par ces paquets ;</li>
 *   <li>ce que le client a fait pendant que ses déplacements étaient ignorés : poussée continuée jusqu'à la confirmation d'une
 *       téléportation ({@link #waitExplains}), premier point après un détachement imposé ({@link #jumped}) ;</li>
 *   <li>le champ de gravité d'un vaisseau, là où le client voyait ce vaisseau ;</li>
 *   <li>un contact ({@link #againstWorld}) : bloc, coque de vaisseau, entité qui pousse, piston ;</li>
 *   <li>une petite réserve pour ce que cette liste aurait oublié ({@link SuitSettings#driftUnexplainedSpeed}).</li>
 * </ol>
 * Au-delà, le déplacement est refusé comme vanilla refuse un pas dans un mur (retour à la dernière position acceptée, mixin C3i), puis le
 * joueur retrouve sa dernière vitesse connue : ni dégâts, ni expulsion, et un joueur à sec n'est pas immobilisé.
 *
 * <p><b>Une tolérance ne se cumule pas.</b> Un client modifié choisit quand il s'attache, s'assoit, se tait, confirme une téléportation ou
 * frôle une coque, et peut le refaire à chaque déplacement. Chaque marge a donc une vitesse d'arrivée, fixée par ce que le serveur connaît
 * (coque, monture, vitesse maximale du jetpack), ou un seau qui se remplit lentement ; aucune n'ajoute à la dernière vitesse montrée.
 *
 * <p><b>Hors du contrôle</b> (la vitesse connue suit alors le joueur, jusqu'à celle d'une chute libre,
 * {@link SuitSettings#driftHeldSpeed}, sauf si le vol lui est permis) : gravité ressentie au-dessus du seuil de la dérive, joueur attaché ou
 * passager, créatif, spectateur, vol permis, élytres sous une vitesse large, lévitation, fluide, échelle, trident, sommeil, changement de
 * dimension, temps gelé, règle {@code PLAYER_MOVEMENT_CHECK} coupée, et le propriétaire d'une partie solo. Un administrateur coupe ce seul
 * contrôle par la règle de jeu {@link #RULE} (un mod qui déplace le joueur sans passer par le serveur, un grappin par exemple).
 */
public final class DriftGuard {
	/** Règle de jeu : ce contrôle est actif (vrai par défaut). Identifiant {@code spacecraft:zero_gravity_movement_check}. */
	public static final GameRule<Boolean> RULE = GameRuleBuilder.forBoolean(true).category(GameRuleCategory.PLAYER)
		.buildAndRegister(SpaceCraft.id("zero_gravity_movement_check"));
	/** Repères envoyés au client ({@link DriftLedger#mark}) : pings vanilla numérotés dans cette plage. */
	private static final int PING_BASE = 0x5C000000;
	private static final int PING_MASK = 0xFFFFFF;
	/** Événement d'entité d'un hameçon ramené : le client du joueur accroché ajoute lui-même l'élan à sa vitesse. */
	private static final byte HOOK_PULLED = 31;
	/** Part de la distance au lanceur que donne un hameçon ramené ({@code FishingHook#pullEntity}). */
	private static final double HOOK_PULL = 0.1;
	/** Vitesse (blocs/tick) que donne au plus un corps poussé hors d'un bloc ({@code LocalPlayer#moveTowardsClosestSpace}). */
	private static final double SQUEEZE = 0.1;
	/** Élan donné au plus par une entité qui touche le joueur, par échantillon, et par toutes ensemble (blocs/tick). */
	private static final double PUSH_PER_ENTITY = 0.11;
	private static final double PUSH_TOTAL = 0.35;
	/** Vitesse (blocs/tick) au-delà de laquelle être poussé par une entité n'explique plus rien. */
	private static final double PUSH_SPEED = 1.0;
	/** Vitesse (blocs/tick) que donne au plus un piston : un bloc de slime lancé, plus son propre déplacement. */
	private static final double PISTON_SPEED = 1.6;
	/**
	 * Un piston a fini son mouvement quand le client en montre l'effet (300 ms) : distance (blocs) où il se cherche encore, avec sa tête, un
	 * bloc de slime ou celui qu'il a poussé, et poussées ainsi admises sans l'avoir vu bouger : rafale, et recharge par tick.
	 */
	private static final double PISTON_REACH = 2.0;
	private static final double PISTONS = 4.0;
	private static final double PISTONS_PER_TICK = 0.1;
	/** Distance (blocs) à une coque, et élan qu'elle peut donner en plus de sa propre vitesse (sortie d'un recouvrement). */
	private static final double HULL_REACH = 0.6;
	private static final double HULL_LIFT = 0.65;
	/** Vitesses du vaisseau quitté essayées dans la fenêtre du retard du client. */
	private static final int FRAME_POSES = 5;
	/** Chemin (blocs) d'une coque entre deux des poses essayées dans cette fenêtre, et nombre de poses au plus. */
	private static final double HULL_STEP = 2.0;
	private static final int HULL_POSES = 70;
	/** Vitesse maximale d'un vaisseau (blocs/tick). */
	private static final double MAX_SHIP_SPEED = 5.0;
	/** Marge (blocs/tick) sur la vitesse maximale du jetpack. */
	private static final double SPEED_MARGIN = 0.05;
	private static final double HULL_SPEED_MARGIN = 0.15;
	/** Gain (blocs/tick) d'un tick de chute dans un champ de gravité, pendant l'attente d'une confirmation, et gain total de cette chute. */
	private static final double FALL_PER_TICK = 0.1;
	private static final double WAIT_FALL = 2.0;
	/** Marges d'une attache refusée : rafale, et recharge par tick. */
	private static final double REJECTIONS = 3.0;
	private static final double REJECTIONS_PER_TICK = 0.025;
	/** Poussées d'une coque en travers d'un élan déjà plus grand qu'elle : une, et une de plus par minute. */
	private static final double SHOVES = 1.0;
	private static final double SHOVES_PER_TICK = 1.0 / 1200.0;
	/** Dégagements hors d'une coque ({@link ShipPusher#MAX_PUSH}), et premiers points après un détachement : rafale, et recharge par tick. */
	private static final double EXITS = 2.0;
	private static final double EXITS_PER_TICK = 0.05;
	private static final double JUMPS = 3.0;
	private static final double JUMPS_PER_TICK = 0.025;
	/** Part de la poussée observée qui est comptée : l'annonce du client est arrondie. */
	private static final double OBSERVED_SHARE = 0.97;
	/** Écart (axes) entre la poussée observée et l'annonce à partir duquel un contact est cherché. */
	private static final double THRUST_NOISE = 0.25;
	private static final long NEVER = Long.MIN_VALUE / 2;

	/** Compteurs d'un joueur (tests, débogage). */
	public static final class Stats {
		/** Déplacements jugés, et ceux qui montraient un gain sans cause connue avant la recherche d'un contact. */
		public int judged;
		public int searched;
		/** Déplacements passés sur la réserve, et refusés. */
		public int tolerated;
		public int refused;
		/** Dernier gain inexpliqué (blocs/tick). */
		public double lastUnexplained;
		/** Poussée observée (axes·ticks). */
		public double observedThrust;
	}

	/** Suite à donner au déplacement que vanilla va accepter ({@link #onAccepted}). */
	private enum Outcome {
		/** Pas passé par le contrôle. */
		NONE,
		/** Hors du contrôle : la vitesse connue le suit. */
		FOLLOW,
		/** Paquet sans déplacement qui confirme une téléportation. */
		IGNORE,
		/** Jugé et accepté. */
		ACCEPT
	}

	private static final class State {
		final ServerPlayer player;
		final DriftLedger ledger = new DriftLedger();
		final StepBudget packets = new StepBudget();
		final Stats stats;
		Outcome outcome = Outcome.NONE;
		/** Vitesse et poussée de l'échantillon jugé, en attente de l'accord de vanilla. */
		Vec3 kept = Vec3.ZERO;
		double thrust;
		/** Position de la dernière acceptation, ou null (téléportation, détachement). */
		@Nullable Vec3 position;
		/** Dernier déplacement accepté, ou autre moment où la vitesse a été connue : tick du serveur et temps réel. */
		long knownTick;
		long knownNanos;
		/** Gains possibles pendant l'attente d'une confirmation, au premier déplacement qui la suit : jetpack, et chute. */
		double waitThrust;
		double waitFall;
		/** Une téléportation attend sa confirmation : envoi de la première, et ticks déjà écoulés alors sans déplacement reçu. */
		boolean waiting;
		long waitTick;
		long waitNanos;
		double waitGap;
		/** Détaché d'autorité, sans téléportation : le client part d'où il se voyait, pas d'où le serveur l'a laissé. */
		boolean displaced;
		final StepBudget jumps = new StepBudget();
		final StepBudget exits = new StepBudget();
		final StepBudget rejections = new StepBudget();
		final StepBudget shoves = new StepBudget();
		final StepBudget pistons = new StepBudget();
		/** Position au tick précédent sur une monture ou un siège, ou null. */
		@Nullable Vec3 ridePosition;
		/** Dernier repère envoyé ({@link DriftLedger#mark}). */
		long marks;
		/** Derniers ticks : hors du contrôle (gravité, vol, fluide…), en vol plané, jetpack utilisable. */
		long heldTick = NEVER;
		long glideTick = NEVER;
		long jetpackTick = NEVER;
		/** Vaisseau quitté (repère des amortisseurs relatifs), −1 sans, et sa dernière vitesse connue au point du joueur. */
		int frameShip = -1;
		@Nullable Vec3 frameVelocity;
		long frameTick = NEVER;
		/** Vitesse à rendre au client après un refus. */
		@Nullable Vec3 giveBack;
		/** Refus depuis la dernière ligne du journal, et tick de celle-ci. */
		int unlogged;
		long logTick = NEVER;

		State(ServerPlayer player, Stats stats) {
			this.player = player;
			this.stats = stats;
		}
	}

	private static final Map<UUID, State> STATES = new HashMap<>();

	private DriftGuard() {
	}

	public static void initialize() {
		ServerPlayerEvents.LEAVE.register(player -> STATES.remove(player.getUUID()));
		ServerLifecycleEvents.SERVER_STOPPED.register(server -> STATES.clear());
	}

	private static State state(ServerPlayer player) {
		State state = STATES.get(player.getUUID());
		if (state == null || state.player != player) {
			// Réapparition : un autre corps, sans vitesse connue ; les compteurs continuent.
			state = new State(player, state == null ? new Stats() : state.stats);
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

	/** Vitesse connue du joueur (blocs/tick), celle qu'il peut garder sans fin, ou null (tests). */
	public static @Nullable Vec3 knownVelocity(ServerPlayer player) {
		return state(player).ledger.velocity();
	}

	// --- Causes envoyées par le serveur -----------------------------------------------------------------------

	/**
	 * Mixin C32, tout paquet envoyé à un joueur : ceux qui changent sa vitesse sont notés dans l'ordre. C'est le seul endroit où passent
	 * toutes les poussées du serveur, vanilla ou d'un autre mod. Quatre tests de classe pour les autres paquets.
	 */
	public static void onSend(ServerPlayer player, Packet<?> packet) {
		if (!(packet instanceof ClientboundSetEntityMotionPacket || packet instanceof ClientboundPlayerPositionPacket
			|| packet instanceof ClientboundExplodePacket || packet instanceof ClientboundEntityEventPacket)) {
			return;
		}
		MinecraftServer server = player.level().getServer();
		if (!server.isSameThread()) {
			server.execute(() -> onSend(player, packet));
			return;
		}
		if (player.hasDisconnected()) {
			return;
		}
		long now = player.level().getGameTime();
		switch (packet) {
			case ClientboundSetEntityMotionPacket motion when motion.id() == player.getId() -> state(player).ledger.velocitySent(motion.movement(), now);
			case ClientboundExplodePacket explosion when explosion.playerKnockback().isPresent() ->
				state(player).ledger.impulseSent(explosion.playerKnockback().get(), now);
			case ClientboundEntityEventPacket event when event.getEventId() == HOOK_PULLED -> {
				if (event.getEntity(player.level()) instanceof FishingHook hook && hook.getHookedIn() == player && hook.getOwner() instanceof Entity owner) {
					state(player).ledger.impulseSent(owner.position().subtract(hook.position()).scale(HOOK_PULL), now);
				}
			}
			case ClientboundPlayerPositionPacket teleport -> {
				Set<Relative> relatives = teleport.relatives();
				PositionMoveRotation change = teleport.change();
				boolean turned = relatives.contains(Relative.ROTATE_DELTA) && !(relatives.contains(Relative.Y_ROT) && change.yRot() == 0.0F
					&& relatives.contains(Relative.X_ROT) && change.xRot() == 0.0F);
				boolean moved = relatives.contains(Relative.X) || relatives.contains(Relative.Y) || relatives.contains(Relative.Z);
				State state = state(player);
				if (!state.waiting) {
					state.waiting = true;
					state.waitGap = Math.min(SuitSettings.driftGraceTicks, sinceKnown(state, player));
					state.waitTick = player.level().getServer().getTickCount();
					state.waitNanos = Util.getNanos();
				}
				state.ledger.teleportSent(teleport.id(), change.deltaMovement(), relatives.contains(Relative.DELTA_X),
					relatives.contains(Relative.DELTA_Y), relatives.contains(Relative.DELTA_Z), turned || moved, now);
			}
			default -> {
			}
		}
	}

	/**
	 * Mixin C3k : le client confirme la téléportation {@code id}, et avec elle tout ce que le serveur avait envoyé avant. Si elle lui a laissé
	 * sa vitesse (perle, fruit de chorus, {@code teleportTo}), il a pu pousser ou tomber depuis l'envoi de la première encore en attente :
	 * vanilla ignore ce qu'il envoie avant de confirmer, tout l'aller-retour. Son silence d'avant ne compte que quelques ticks.
	 */
	public static void onTeleportConfirmed(ServerPlayer player, int id) {
		State state = existing(player);
		if (state == null) {
			return;
		}
		boolean kept = state.ledger.teleportConfirmed(id);
		state.position = null;
		state.displaced = false;
		state.waiting = state.waiting && state.ledger.awaitsTeleport();
		if (kept) {
			long now = player.level().getGameTime();
			double waited = Math.min(SuitSettings.driftWaitTicks, since(player, state.waitTick, state.waitNanos) + state.waitGap + 1.0);
			int grace = ShipBlocksAround.lagTicks(player.connection.latency()) + SuitSettings.driftGraceTicks + (int) waited;
			state.waitThrust = now - state.jetpackTick <= grace || SuitService.jetpackUsable(player) ? waited * DriftLedger.maxThrust() : 0.0;
			state.waitFall = now - state.heldTick <= grace ? Math.min(WAIT_FALL, waited * FALL_PER_TICK) : 0.0;
		}
	}

	/** Mixin C32, réponse à un ping : vrai si c'est un repère de ce contrôle. */
	public static boolean isMark(int pingId) {
		return (pingId & ~PING_MASK) == PING_BASE;
	}

	/** Mixin C32 : le client répond au repère {@code pingId} ; tout ce qui était parti avant lui est appliqué ({@link DriftLedger#heard}). */
	public static void onMark(ServerPlayer player, int pingId) {
		State state = existing(player);
		if (state == null) {
			return;
		}
		// Numéro complet : le dernier envoyé dont les bits de poids faible sont ceux de la réponse.
		long number = state.marks - ((state.marks - pingId) & PING_MASK);
		if (number > 0) {
			state.ledger.heard(number);
		}
	}

	/** La vitesse du joueur est connue à cet instant. */
	private static void known(State state, ServerPlayer player) {
		state.knownTick = player.level().getServer().getTickCount();
		state.knownNanos = Util.getNanos();
	}

	/** Ticks du client écoulés depuis {@link #known} : au moins ceux du serveur, et le temps réel quand celui-ci est en retard. */
	private static double sinceKnown(State state, ServerPlayer player) {
		return since(player, state.knownTick, state.knownNanos);
	}

	private static double since(ServerPlayer player, long serverTick, long nanos) {
		return Math.max(player.level().getServer().getTickCount() - serverTick, (Util.getNanos() - nanos) / 5.0E7);
	}

	/**
	 * Joueur détaché d'un vaisseau : il en garde l'élan, {@code velocity} dans le monde (blocs/tick), à la marge du retard entre les deux côtés
	 * près ; ce vaisseau devient le repère de ses amortisseurs, même quand une téléportation l'en a détaché. Vaisseau disparu : vitesse
	 * inconnue. {@code imposed} : décidé par le serveur, le client l'apprend plus tard et part d'où il se voyait ({@link #jumped}).
	 */
	public static void onDetached(ServerPlayer player, @Nullable ShipEntity ship, @Nullable Vec3 velocity, boolean imposed) {
		State state = state(player);
		state.position = null;
		state.displaced = imposed;
		state.frameShip = ship == null ? -1 : ship.getId();
		state.frameVelocity = null;
		if (velocity == null || !Double.isFinite(velocity.lengthSqr())) {
			state.ledger.forget();
		} else {
			state.ledger.start(velocity, SuitSettings.driftDetachMargin);
		}
		known(state, player);
	}

	/**
	 * Attache refusée : le client s'était déjà placé à bord de {@code ship} (null : le serveur ne le connaît pas) et le quitte en
	 * l'apprenant, comme un détachement. Il n'a envoyé aucune position entre-temps ; sa vitesse est celle d'avant, celle du vaisseau, ou entre
	 * les deux. {@code left} : vitesse à bord du vaisseau d'où il venait, ou null.
	 *
	 * <p>Un client modifié peut se faire refuser à chaque tick, par n'importe quel vaisseau : seule compte la vitesse d'un vaisseau à portée
	 * ({@link #mayHaveBoarded}), la marge vaut autour d'elle et non autour de celle du joueur, et elle vient d'un seau ({@link #REJECTIONS}).
	 */
	public static void onRejected(ServerPlayer player, @Nullable ShipEntity ship, @Nullable Vec3 left) {
		State state = state(player);
		state.position = null;
		state.displaced = true;
		if (left != null) {
			state.ledger.start(left, SuitSettings.driftDetachMargin);
		}
		if (ship != null) {
			long now = player.level().getGameTime();
			Vec3 velocity = ship.poseHistory().pointVelocityPerTick(now, player.getEyePosition());
			if (velocity.length() > MAX_SHIP_SPEED) {
				velocity = velocity.scale(MAX_SHIP_SPEED / velocity.length());
			}
			if (mayHaveBoarded(player, ship, velocity)) {
				state.frameShip = ship.getId();
				state.frameVelocity = null;
				state.ledger.velocitySent(velocity, now);
				if (left != null || state.rejections.tryTake(1.0, player.level().getServer().getTickCount(), Util.getNanos(), REJECTIONS_PER_TICK,
					REJECTIONS)) {
					state.ledger.beside(velocity, SuitSettings.driftDetachMargin);
				}
			}
		}
		known(state, player);
	}

	/**
	 * Le client a-t-il pu se voir à bord de {@code ship} : sa place, sur le chemin que ce vaisseau vient de faire à la vitesse {@code velocity}
	 * (blocs/tick) pendant le retard du client, à la distance où il annonce les coques ({@link AttachSettings#hullViewRadius}) ?
	 */
	private static boolean mayHaveBoarded(ServerPlayer player, ShipEntity ship, Vec3 velocity) {
		return ship.getWorldBounds().expandTowards(velocity.scale(-ServerShipAttachments.maxPoseLag(player))).inflate(AttachSettings.hullViewRadius)
			.intersects(player.getBoundingBox());
	}

	// --- Déplacements -------------------------------------------------------------------------------------------

	/**
	 * Mixin C3i : le déplacement que vanilla allait accepter, de la boîte {@code from} à la position donnée, est-il un gain de vitesse sans
	 * cause ? Vrai : vanilla renvoie le joueur à son départ.
	 */
	public static boolean refuses(ServerPlayer player, AABB from, double x, double y, double z) {
		if (!enabled(player) || ShipAttachable.isAttached(player) || player.isPassenger()) {
			return false;
		}
		State state = state(player);
		long now = player.level().getGameTime();
		state.ledger.expire(now, SuitSettings.driftCauseTicks);
		state.outcome = Outcome.FOLLOW;
		if (held(player)) {
			state.heldTick = now;
			return false;
		}
		Vec3 start = new Vec3((from.minX + from.maxX) * 0.5, from.minY, (from.minZ + from.maxZ) * 0.5);
		Vec3 move = new Vec3(x - start.x, y - start.y, z - start.z);
		if (state.ledger.isEcho(move)) {
			state.outcome = Outcome.IGNORE;
			return false;
		}
		Vec3 gravity = EntityGravity.felt(player);
		if (gravity.lengthSqr() > SuitSettings.freeOrientationEnterGravity * SuitSettings.freeOrientationEnterGravity) {
			state.heldTick = now;
			return false;
		}
		if (state.position != null && state.position.distanceToSqr(start) > 1.0E-6) {
			// Le serveur a déplacé le joueur sans le lui dire : ce déplacement mêle les deux, la vitesse connue reste.
			state.outcome = Outcome.IGNORE;
			return false;
		}
		return judge(player, state, from, move, gravity, now);
	}

	/** Ce joueur est-il contrôlé : comme ses autres déplacements ({@link ServerShipAttachments#movementChecked}), et la règle {@link #RULE}. */
	private static boolean enabled(ServerPlayer player) {
		return ServerShipAttachments.movementChecked(player) && player.level().getGameRules().get(RULE);
	}

	private static boolean judge(ServerPlayer player, State state, AABB from, Vec3 move, Vec3 gravity, long now) {
		Stats stats = state.stats;
		DriftLedger ledger = state.ledger;
		stats.judged++;
		// Poses de vaisseau que le client pouvait voir : la fenêtre du garde des coques.
		double lag = ServerShipAttachments.maxPoseLag(player);
		int grace = ShipBlocksAround.lagTicks(player.connection.latency()) + SuitSettings.driftGraceTicks;
		if (player.isFallFlying()) {
			state.glideTick = now;
		}
		// Le client apprend la fin d'un champ de gravité, d'un vol permis ou d'un vol plané après le serveur : vitesses ordinaires admises.
		double cap = now - state.glideTick <= grace ? SuitSettings.driftGlideSpeed : now - state.heldTick <= grace ? SuitSettings.driftEntrySpeed : 0.0;
		if (SuitService.jetpackUsable(player)) {
			state.jetpackTick = now;
		}
		boolean jetpack = now - state.jetpackTick <= grace;
		boolean paced = state.packets.tryTake(1.0, player.level().getServer().getTickCount(), Util.getNanos(), SuitSettings.driftPacketsPerTick,
			SuitSettings.driftPacketBurst);
		double noise = DriftLedger.NOISE + gravity.length() * 1.5;
		double left = ledger.weigh(move, gravity.scale(1.5), jetpack ? (before, after) -> thrustReaches(player, state, before, after, lag, now) : null, cap);
		if (left > 0.0 && waitExplains(player, state, move, left, lag, now)) {
			left = 0.0;
		}
		if (left > 0.0 && ShipManager.get(player.level()).fieldPassed(player.getX(), from.minY + player.getBbHeight() * 0.5, player.getZ(), lag)) {
			// Le client voyait encore le vaisseau, et tombait dans son champ : hors du contrôle, comme dans un champ à la pose courante.
			state.heldTick = now;
			state.outcome = Outcome.FOLLOW;
			return false;
		}
		Vec3 kept = move;
		boolean touching = false;
		if (left > 0.0) {
			stats.searched++;
			Contact contact = againstWorld(player, state, from, move, left, lag, now);
			left = contact.left();
			kept = contact.kept();
			touching = true;
		}
		if (left > 0.0 && jumped(player, state, move, lag)) {
			// Le client part de sa propre place : ce déplacement n'est pas une vitesse, celle connue reste.
			state.outcome = Outcome.IGNORE;
			state.displaced = false;
			return false;
		}
		if (!paced) {
			// Bien plus de déplacements que le temps écoulé n'en permet : chacun est en trop.
			left = Math.max(left, move.length());
		}
		if (left > 0.0) {
			stats.lastUnexplained = left;
			if (!ledger.tolerate(left, move, paced, now)) {
				refuse(player, state, left, now);
				return true;
			}
			stats.tolerated++;
		}
		state.outcome = Outcome.ACCEPT;
		state.kept = kept;
		state.thrust = jetpack && cap == 0.0 && !touching ? observedThrust(player, ledger, move, gravity, noise, lag, now) : 0.0;
		return false;
	}

	/**
	 * Premier déplacement après une téléportation qui a laissé au client sa vitesse : le gain {@code left} tient-il dans ce qu'il a pu pousser
	 * ou tomber en l'attendant ? Comme en un seul tick, mais à sa pleine vitesse, le jetpack n'ajoute rien dans le sens d'un élan qui la
	 * dépasse déjà, et ne la dépasse pas en travers, dans le repère du monde ou du vaisseau quitté. Une chute s'arrête à la vitesse limite.
	 */
	private static boolean waitExplains(ServerPlayer player, State state, Vec3 move, double left, double lag, long now) {
		Vec3 base = state.ledger.base();
		if (base == null || left > state.waitThrust + state.waitFall) {
			return false;
		}
		if (state.waitFall > 0.0 && move.length() <= Math.max(SuitSettings.driftHeldSpeed, Math.hypot(base.length(), state.waitFall))
			&& move.length() <= Math.max(SuitSettings.driftUnknownSpeed, base.length())) {
			return true;
		}
		if (state.waitThrust <= 0.0) {
			return false;
		}
		double top = SuitSettings.jetpackMaxSpeed + HULL_SPEED_MARGIN;
		return inSomeFrame(player, state, lag, now, frame -> {
			Vec3 from = base.subtract(frame);
			Vec3 to = move.subtract(frame);
			double speed = from.length();
			double along = speed < 1.0E-6 ? 0.0 : to.dot(from) / speed;
			double across = Math.sqrt(Math.max(0.0, to.lengthSqr() - along * along));
			return along <= Math.max(speed, top) + DriftLedger.NOISE && along >= -top && (across <= top || to.length() <= speed);
		});
	}

	/**
	 * Premier déplacement après un détachement imposé ou une attache refusée, sans téléportation : il relie la place que le serveur a donnée au
	 * joueur à celle où son client se voyait, quelques poses plus tôt ou plus tard. Pas plus que cet écart, et pas à répétition.
	 */
	private static boolean jumped(ServerPlayer player, State state, Vec3 move, double lag) {
		if (!state.displaced) {
			return false;
		}
		Vec3 velocity = state.ledger.velocity();
		double speed = (velocity == null ? MAX_SHIP_SPEED : Math.min(MAX_SHIP_SPEED, velocity.length())) + SuitSettings.jetpackMaxSpeed;
		return move.length() <= speed * (lag + 2.0) && state.jumps.tryTake(1.0, player.level().getServer().getTickCount(), Util.getNanos(),
			JUMPS_PER_TICK, JUMPS);
	}

	/** Mixin C3d : vanilla a accepté un déplacement ; la vitesse connue et la poussée due en découlent. */
	public static void onAccepted(ServerPlayer player, Vec3 movement) {
		State state = existing(player);
		if (state == null) {
			return;
		}
		Outcome outcome = state.outcome;
		state.outcome = Outcome.NONE;
		if (player.isPassenger() || ShipAttachable.isAttached(player)) {
			return;
		}
		state.position = player.position();
		if (outcome != Outcome.IGNORE) {
			known(state, player);
			state.waitThrust = 0.0;
			state.waitFall = 0.0;
		}
		switch (outcome) {
			case ACCEPT -> {
				state.displaced = false;
				state.ledger.accept(state.kept);
				if (state.thrust > 0.0) {
					state.stats.observedThrust += state.thrust;
					SuitService.runtime(player).oweThrust(state.thrust);
				}
			}
			case FOLLOW -> {
				if (player.getAbilities().mayfly || player.isSpectator()) {
					state.ledger.follow(movement);
				} else if (!state.ledger.isEcho(movement)) {
					state.ledger.follow(movement, SuitSettings.driftHeldSpeed);
				}
			}
			case NONE -> state.ledger.follow(movement);
			case IGNORE -> {
			}
		}
	}

	/**
	 * Fin de tick de la combinaison : après un refus, le client (remis à l'arrêt par la téléportation vanilla) retrouve la vitesse qu'il avait
	 * avant le gain refusé ; sur une monture ou un siège, la vitesse connue est celle de la monture ; et un repère suit les poussées du tick
	 * ({@link DriftLedger#mark}).
	 */
	public static void tick(ServerPlayer player) {
		State state = existing(player);
		if (state == null) {
			if (!player.isPassenger() || !enabled(player)) {
				return;
			}
			state = state(player);
		}
		Vec3 back = state.giveBack;
		state.giveBack = null;
		if (player.isPassenger()) {
			ride(player, state);
		} else {
			state.ridePosition = null;
			if (back != null && !ShipAttachable.isAttached(player) && back.lengthSqr() > 1.0E-6) {
				player.connection.send(new ClientboundSetEntityMotionPacket(player.getId(), back));
			}
		}
		if (state.ledger.needsMark() && enabled(player)) {
			state.ledger.mark(++state.marks);
			player.connection.send(new ClientboundPingPacket(PING_BASE | (int) (state.marks & PING_MASK)));
		}
	}

	/**
	 * Un tick sur une monture ou un siège : en se levant, le joueur en a au plus la vitesse, à la marge d'un détachement près. Celle d'un
	 * vaisseau est connue ; celle d'une autre monture est son déplacement du tick.
	 */
	private static void ride(ServerPlayer player, State state) {
		Vec3 at = player.position();
		Entity vehicle = player.getRootVehicle();
		Vec3 velocity;
		if (vehicle instanceof ShipEntity ship) {
			velocity = ship.poseHistory().pointVelocityPerTick(player.level().getGameTime(), player.getEyePosition());
			state.frameShip = ship.getId();
			state.frameVelocity = null;
		} else {
			velocity = state.ridePosition == null ? Vec3.ZERO : at.subtract(state.ridePosition);
			if (!(velocity.lengthSqr() <= MAX_SHIP_SPEED * MAX_SHIP_SPEED)) {
				// Monture téléportée.
				velocity = Vec3.ZERO;
			}
			state.frameShip = -1;
		}
		state.ridePosition = at;
		state.position = null;
		state.ledger.start(velocity, SuitSettings.driftDetachMargin);
		known(state, player);
	}

	private static void refuse(ServerPlayer player, State state, double unexplained, long now) {
		state.outcome = Outcome.NONE;
		state.stats.refused++;
		// Vitesse de départ de l'échantillon : celle rendue après un premier refus compte déjà, même si aucun déplacement ne l'a encore montrée.
		state.giveBack = state.ledger.base();
		state.unlogged++;
		if (now - state.logTick >= SuitSettings.driftLogTicks) {
			SpaceCraft.LOGGER.warn(String.format(Locale.ROOT, "%s : élan sans cause en apesanteur (%.2f bloc/tick en trop en %s), %d déplacement(s) refusé(s)",
				player.getScoreboardName(), unexplained, player.blockPosition().toShortString(), state.unlogged));
			state.logTick = now;
			state.unlogged = 0;
		}
	}

	/**
	 * Hors du contrôle : autre chose que l'élan mène le joueur, ou vanilla lui permet de voler. La gravité naturelle est lue en premier, sans
	 * rien allouer : elle suffit pour tous les joueurs restés sous l'altitude de l'apesanteur.
	 */
	private static boolean held(ServerPlayer player) {
		return EntityGravity.natural(player) * EntityGravity.base(player) > SuitSettings.freeOrientationEnterGravity || !player.isAlive()
			|| player.isSpectator() || player.getAbilities().invulnerable || player.getAbilities().mayfly || player.getAbilities().flying
			|| player.isSleeping() || player.noPhysics || player.isChangingDimension() || player.isInLiquid() || player.isAutoSpinAttack()
			|| player.hasEffect(MobEffects.LEVITATION) || player.getCamera() != player || player.onClimbable()
			|| !player.level().tickRateManager().runsNormally();
	}

	// --- Jetpack --------------------------------------------------------------------------------------------------

	/**
	 * Le jetpack peut-il mener de {@code from} à {@code to} ? Sa poussée ne fait jamais dépasser sa vitesse maximale dans le sens où elle
	 * s'exerce ({@code JetpackMotion}), par rapport au monde ou au vaisseau quitté, vu par le client avec un retard inconnu : la vitesse de ce
	 * vaisseau est essayée sur toute la fenêtre du retard.
	 */
	private static boolean thrustReaches(ServerPlayer player, State state, Vec3 from, Vec3 to, double lag, long now) {
		Vec3 delta = to.subtract(from);
		double length = delta.length();
		if (length < 1.0E-9) {
			return true;
		}
		double max = SuitSettings.jetpackMaxSpeed;
		double along = to.dot(delta) / length;
		return along <= max + SPEED_MARGIN
			|| state.frameShip != -1 && inSomeFrame(player, state, lag, now, frame -> along - frame.dot(delta) / length <= max + HULL_SPEED_MARGIN);
	}

	/**
	 * {@code test} est-il vrai dans l'un des repères de vitesse des amortisseurs : le monde, ou le vaisseau quitté, à la vitesse (blocs/tick) qu'il
	 * avait au point du joueur sur toute la fenêtre du retard ?
	 */
	private static boolean inSomeFrame(ServerPlayer player, State state, double lag, long now, Predicate<Vec3> test) {
		if (test.test(Vec3.ZERO)) {
			return true;
		}
		if (state.frameShip == -1) {
			return false;
		}
		ShipEntity ship = ShipManager.get(player.level()).byId(state.frameShip);
		if (ship != null && !ship.isRemoved()
			&& ship.getWorldBounds().distanceToSqr(player.position()) <= SuitSettings.driftFrameRange * SuitSettings.driftFrameRange) {
			state.frameTick = now;
			for (int i = 0; i < FRAME_POSES; i++) {
				Vec3 frame = ship.poseHistory().pointVelocityPerTick(now - lag * i / (FRAME_POSES - 1), player.position());
				state.frameVelocity = frame;
				if (test.test(frame)) {
					return true;
				}
			}
			return false;
		}
		// Vaisseau disparu ou trop loin : le client l'apprend un peu plus tard.
		return state.frameVelocity != null && now - state.frameTick <= lag + SuitSettings.driftGraceTicks && test.test(state.frameVelocity);
	}

	/**
	 * Poussée (somme des axes, au plus 3) que montre un déplacement accepté : le changement de vitesse, freinage compris, rapporté à la poussée
	 * d'un axe. C'est un minimum : une poussée en biais des axes du corps en demande davantage, que l'annonce du client compte. Un choc
	 * ralentit aussi : contre un obstacle, seul le gain de vitesse est compté.
	 */
	private static double observedThrust(ServerPlayer player, DriftLedger ledger, Vec3 move, Vec3 gravity, double noise, double lag, long now) {
		Vec3 base = ledger.base();
		if (base == null) {
			return 0.0;
		}
		double accel = SuitSettings.jetpackAcceleration;
		double change = ledger.change(move, gravity);
		double thrust = change / accel;
		if (change > DriftLedger.maxThrust()
			|| thrust > SuitService.runtime(player).announcedThrottle(now) + THRUST_NOISE && touches(player, player.getBoundingBox().inflate(0.05), lag)) {
			thrust = DriftLedger.gain(move, base, noise) / accel;
		}
		return thrust <= DriftLedger.NOISE ? 0.0 : Math.min(3.0, thrust * OBSERVED_SHARE);
	}

	// --- Contacts ---------------------------------------------------------------------------------------------------

	private static boolean touches(ServerPlayer player, AABB box, double lag) {
		return !player.level().noBlockCollision(player, box) || ShipBlocksAround.any(player.level(), box, (int) Math.ceil(lag));
	}

	/** Gain que rien n'explique après la recherche d'un contact, et vitesse que garde le joueur. */
	private record Contact(double left, Vec3 kept) {
	}

	/**
	 * Gain {@code left} que ni le jetpack ni un paquet n'expliquent, face à ce qui touche le joueur :
	 * <ul>
	 *   <li>bloc du monde ou coque : rebond (slime, lit), sortie d'un bloc, élan retenu au bord d'un bloc en étant accroupi : jamais plus
	 *       vite que ces dernières secondes, ni sur un axe ni en tout ; et une marche montée, qui ne donne pas d'élan ;</li>
	 *   <li>coque de vaisseau, à la pose que voyait le client : elle mène un joueur à sa propre vitesse, pas au-delà ({@link ShipPusher}), et
	 *       ne s'ajoute à un élan plus grand qu'en travers, une fois ({@link #SHOVES}) ; elle dégage un joueur pris dedans jusqu'à
	 *       {@link ShipPusher#MAX_PUSH} blocs d'un coup, sans lui donner d'élan (rare : {@link #EXITS}) ;</li>
	 *   <li>entités qui poussent : un peu à chaque échantillon, à l'horizontale, jusqu'à {@link #PUSH_SPEED} ;</li>
	 *   <li>piston : le bloc qui avance, ou son bloc de slime ; ou, quelques fois, un piston ou un bloc de slime qui a fini d'avancer.</li>
	 * </ul>
	 */
	private static Contact againstWorld(ServerPlayer player, State state, AABB from, Vec3 move, double left, double lag, long now) {
		ServerLevel level = player.level();
		DriftLedger ledger = state.ledger;
		Vec3 base = ledger.base() == null ? Vec3.ZERO : ledger.base();
		double speed = move.length();
		double known = base.length();
		if (speed > SuitSettings.driftUnknownSpeed + ShipPusher.MAX_PUSH) {
			return new Contact(left, move);
		}
		int tick = level.getServer().getTickCount();
		AABB target = from.move(move);
		double best = left;
		Vec3 kept = move;

		double hull = hullSpeed(player, target, lag, now);
		if (hull >= 0.0) {
			best = Math.min(best, Math.max(0.0, speed - Math.max(hull + HULL_LIFT, known)));
			if (best > 0.0 && speed <= Math.min(SuitSettings.driftUnknownSpeed, Math.hypot(known, hull))
				&& state.shoves.tryTake(1.0, tick, Util.getNanos(), SHOVES_PER_TICK, SHOVES)) {
				return new Contact(0.0, move);
			}
			if (best > 0.0 && best <= ShipPusher.MAX_PUSH && state.exits.tryTake(1.0, tick, Util.getNanos(), EXITS_PER_TICK, EXITS)) {
				return new Contact(0.0, base);
			}
		}
		if (best > 0.0 && (hull >= 0.0 || !level.noBlockCollision(player, from.expandTowards(move).inflate(0.1)))) {
			double x = rebound(move.x, base.x, Math.max(SQUEEZE, ledger.recentPeak(0)));
			double z = rebound(move.z, base.z, Math.max(SQUEEZE, ledger.recentPeak(2)));
			double y = rebound(move.y, base.y, ledger.recentPeak(1));
			double step = y > 0.0 ? Math.min(y, player.maxUpStep() + 0.01) : 0.0;
			y -= step;
			Vec3 run = step > 0.0 ? move.subtract(0.0, step, 0.0) : move;
			double top = Math.max(known, Math.max(2.0 * SQUEEZE, ledger.recentSpeed()));
			double rest = Math.max(Math.sqrt(x * x + y * y + z * z), run.length() - top - DriftLedger.NOISE);
			if (rest < best) {
				best = Math.max(0.0, rest);
				// Un arrondi, admis, ne fait pas monter la vitesse d'un rebond à l'autre.
				kept = best == 0.0 && run.length() > top ? run.scale(top / run.length()) : run;
			}
		}
		double across = Math.hypot(DriftLedger.gain(move.x, base.x), DriftLedger.gain(move.z, base.z));
		double beyond = move.horizontalDistance() - Math.max(PUSH_SPEED, base.horizontalDistance());
		if (best > 0.0 && across > 0.0 && beyond < best) {
			int pushers = level.getEntities(player, target.minmax(from).inflate(0.3), other -> other.isPushable() || other.canBeCollidedWith(player)).size();
			if (pushers > 0) {
				double rest = Math.max(Math.max(0.0, beyond), left - Math.min(across, Math.min(PUSH_TOTAL, PUSH_PER_ENTITY * pushers)));
				if (rest < best) {
					best = rest;
					kept = move;
				}
			}
		}
		if (best > 0.0 && speed <= Math.max(PISTON_SPEED, known) && pistonPushed(level, state, target.minmax(from), speed, tick)) {
			best = 0.0;
			kept = move;
		}
		return new Contact(best, kept);
	}

	/** Gain sur un axe contre un obstacle : nul jusqu'à la vitesse {@code peak}, dans un sens ou dans l'autre. */
	private static double rebound(double to, double from, double peak) {
		return Math.abs(to) <= Math.max(peak, Math.abs(from)) + DriftLedger.NOISE ? 0.0 : DriftLedger.gain(to, from);
	}

	/**
	 * Un piston a-t-il pu pousser le joueur le long de {@code swept} ? Un bloc encore en mouvement à un bloc de là suffit. Sinon le client est
	 * en retard : un piston, sa tête ou un bloc de slime immobiles tout près l'expliquent aussi, jusqu'à {@link #PISTON_SPEED} et rarement.
	 */
	private static boolean pistonPushed(ServerLevel level, State state, AABB swept, double speed, int tick) {
		AABB near = swept.inflate(1.0);
		AABB area = swept.inflate(PISTON_REACH);
		boolean settled = false;
		for (BlockPos pos : BlockPos.betweenClosed(Mth.floor(area.minX), Mth.floor(area.minY), Mth.floor(area.minZ), Mth.floor(area.maxX),
			Mth.floor(area.maxY), Mth.floor(area.maxZ))) {
			BlockState block = level.getBlockState(pos);
			boolean moving = block.is(Blocks.MOVING_PISTON);
			if (moving && pos.getX() >= Mth.floor(near.minX) && pos.getX() <= Mth.floor(near.maxX) && pos.getY() >= Mth.floor(near.minY)
				&& pos.getY() <= Mth.floor(near.maxY) && pos.getZ() >= Mth.floor(near.minZ) && pos.getZ() <= Mth.floor(near.maxZ)) {
				return true;
			}
			settled |= moving || block.is(Blocks.PISTON) || block.is(Blocks.STICKY_PISTON) || block.is(Blocks.PISTON_HEAD) || block.is(Blocks.SLIME_BLOCK);
		}
		return settled && speed <= PISTON_SPEED && state.pistons.tryTake(1.0, tick, Util.getNanos(), PISTONS_PER_TICK, PISTONS);
	}

	/**
	 * Plus grande vitesse (blocs/tick), au point du joueur, d'une coque à moins de {@link #HULL_REACH} de la boîte, aux poses que le client
	 * pouvait voir ; −1 sans coque proche.
	 */
	private static double hullSpeed(ServerPlayer player, AABB box, double lag, long now) {
		ShipManager ships = ShipManager.get(player.level());
		if (ships.size() == 0) {
			return -1.0;
		}
		AABB search = box.inflate(HULL_REACH + MAX_SHIP_SPEED * lag);
		if (!ships.anyIntersecting(search)) {
			return -1.0;
		}
		Vec3 center = box.getCenter();
		double best = -1.0;
		for (ShipEntity ship : ships.intersecting(search)) {
			double speed = Math.min(MAX_SHIP_SPEED, Math.max(ship.poseHistory().pointVelocityPerTick(now, center).length(),
				ship.poseHistory().pointVelocityPerTick(now - lag, center).length()));
			if (speed <= best || !ship.getWorldBounds().inflate(HULL_REACH + speed * (lag + 1)).intersects(box)) {
				continue;
			}
			if (ship.isUnreadable()) {
				best = speed;
				continue;
			}
			int poses = Mth.clamp(Mth.ceil(speed * lag / HULL_STEP) + 1, 2, HULL_POSES);
			double reach = HULL_REACH + 0.5 * speed * lag / (poses - 1);
			for (int i = 0; i < poses; i++) {
				ShipTransform pose = ship.poseHistory().at(now - lag * i / (poses - 1));
				if (pose == null) {
					pose = ship.getTransform();
				}
				if (ShipLocalCollider.hasBlockIn(ship.getStorage(), pose.toLocalAabb(box).inflate(reach))) {
					best = speed;
					break;
				}
			}
		}
		return best;
	}
}
