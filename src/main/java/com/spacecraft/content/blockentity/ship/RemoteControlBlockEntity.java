package com.spacecraft.content.blockentity.ship;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import com.spacecraft.content.menu.BlockConfigMenu;
import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.gps.personal.GpsCoordinates;
import com.spacecraft.gps.personal.PersonalGps;
import com.spacecraft.gps.personal.PersonalGpsData;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.power.PowerConsumer;
import com.spacecraft.grid.power.PowerPriority;
import com.spacecraft.grid.power.SuppliedPower;
import com.spacecraft.logic.ActionArg;
import com.spacecraft.logic.ActionGate;
import com.spacecraft.logic.Agent;
import com.spacecraft.logic.config.ConfigField;
import com.spacecraft.logic.config.ConfigSchema;
import com.spacecraft.logic.config.ConfigValue;
import com.spacecraft.logic.config.Configurable;
import com.spacecraft.logic.config.CopyableSettings;
import com.spacecraft.registry.ModBlockEntities;
import com.spacecraft.registry.ModMenus;
import com.spacecraft.remote.RemoteMessages;
import com.spacecraft.remote.RemoteSessions;
import com.spacecraft.remote.camera.TargetLock;
import com.spacecraft.remote.autopilot.AutopilotActions;
import com.spacecraft.remote.autopilot.AutopilotController;
import com.spacecraft.remote.autopilot.AutopilotData;
import com.spacecraft.remote.autopilot.AutopilotMode;
import com.spacecraft.remote.autopilot.AutopilotPlan;
import com.spacecraft.remote.autopilot.AutopilotStop;
import com.spacecraft.remote.autopilot.AutopilotTarget;
import com.spacecraft.remote.autopilot.Waypoint;
import com.spacecraft.remote.autopilot.WaypointParser;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipSettings;
import com.spacecraft.ship.control.ShipControlState;
import com.spacecraft.space.slice.SpaceSliceLevels;
import com.spacecraft.space.slice.SpaceSlices;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.MenuProvider;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3d;
import org.jspecify.annotations.Nullable;

/**
 * Commande à distance (REMOTE_CONTROL_DESIGN, D3) : un poste de pilotage sans siège. Elle hérite de {@link CockpitBlockEntity}
 * ses barres d'outils (NBT {@code toolbar}, {@code toolbar2}…) et son état transitoire {@code SeatControl}, donc tout ce qui sert un
 * poste ({@code ToolbarService}, {@code EquipService}, onglet « Barre d'outils » du terminal). En plus du poste : consommateur
 * {@link PowerPriority#UTILITY} de {@link BlockDefinitions#REMOTE_CONTROL} en service, marche/arrêt commun (une commande éteinte
 * refuse la prise en main) et écran propre au clic ({@link ModMenus#REMOTE_CONTROL}).
 *
 * <p>Pilote automatique (lot 5) : réglages et parcours ({@link AutopilotData}, NBT {@value #AUTOPILOT_KEY}), réglés par l'écran de
 * la commande ({@link Configurable} : marche, mode, vitesse, points). Un point GPS personnel est désigné par son identifiant et
 * relu dans le carnet du joueur côté serveur ({@link PersonalGpsData}), jamais ses coordonnées venues du client ; des coordonnées
 * tapées sont lues par {@link WaypointParser}. La commande engagée se signale à son vaisseau à chaque tick de grille
 * ({@link #serverTick}) ; le vol est conduit par {@link AutopilotController}.
 *
 * <p>Cible verrouillée (lot 6) : un {@link TargetLock} copié par la caméra qui l'a verrouillée ({@code CameraViews}), NBT
 * {@value #TARGET_LOCK_KEY} ; prolongé par chaque balayage d'une caméra de la construction qui la touche, oublié quand il ne vaut plus
 * depuis la commande ({@link #targetLock(ServerLevel, long)} ; contrôle toutes les {@value #TARGET_CHECK_TICKS} ticks à bord). C'est
 * la cible que poursuit le mode « cible » du pilote automatique (lot 7) : « Attaquer » ({@link #attack}, champ {@link #FIELD_ATTACK}
 * de l'écran, action {@code attack} de la barre d'outils) l'engage pour un joueur ou un bloc automatique.
 *
 * <p>GS (lot 8) : propriétés et actions déclarées par {@link AutopilotActions}. Au moment de {@code act} ({@link ActionGate}), seuls
 * un point tapé illisible ou hors du niveau et la commande à distance désactivée sur le serveur sont refusés (revue finale, IMP-2) ;
 * les actions qui engagent le pilote automatique ({@code autopilot_on}, {@code goto}, {@code attack}…) sont jugées à l'exécution
 * ({@link AutopilotController#refusal}) : un autre que l'auteur commande le drone, plafond par propriétaire, énergie, cible.
 */
public class RemoteControlBlockEntity extends CockpitBlockEntity implements PowerConsumer, MenuProvider, Configurable, ActionGate {
	/** Clé NBT du pilote automatique. */
	public static final String AUTOPILOT_KEY = "autopilot";
	/** Clé NBT de la cible verrouillée (lot 6). */
	public static final String TARGET_LOCK_KEY = "target_lock";
	/** Intervalle du contrôle de la cible verrouillée au tick de grille (ticks). */
	public static final int TARGET_CHECK_TICKS = 20;

	// --- Champs de l'écran (identifiants ≥ ConfigSchema.FIRST_BLOCK_FIELD) ------------------------------
	public static final int FIELD_ENGAGED = 16;
	public static final int FIELD_MODE = 17;
	public static final int FIELD_SPEED = 18;
	/** Coordonnées tapées (« x y z », « x,y,z » ou « GPS:nom:x:y:z: »), ajoutées à la fin du parcours. */
	public static final int FIELD_ADD_TYPED = 19;
	/** Identifiant d'un point GPS personnel du joueur, ajouté à la fin du parcours. */
	public static final int FIELD_ADD_GPS = 20;
	/** Opération sur la liste : {@code [op, index]} ({@link #OP_REMOVE}, {@link #OP_UP}, {@link #OP_DOWN}, {@link #OP_CLEAR}). */
	public static final int FIELD_POINTS = 21;
	public static final int OP_REMOVE = 0;
	public static final int OP_UP = 1;
	public static final int OP_DOWN = 2;
	public static final int OP_CLEAR = 3;
	/** « Attaquer » (lot 7) : vrai engage le mode cible sur la cible verrouillée, faux le coupe. */
	public static final int FIELD_ATTACK = 22;
	/** Mode de parcours et vitesse ; jamais la mise en route, l'attaque ni les points, qui sont des lieux. */
	private static final CopyableSettings COPYABLE = CopyableSettings.own(List.of(FIELD_MODE, FIELD_SPEED));
	/** Marge (blocs) sous le plafond et au-dessus du plancher du niveau pour un point tapé. */
	public static final int Y_MARGIN = 8;
	/** Message d'un point tapé illisible (revue finale, M-4). */
	public static final String POINT_UNREADABLE = "message.spacecraft.autopilot.point.unreadable";
	/** Message d'un point tapé lisible mais hors du niveau du drone (bornes en y ou à l'horizontale, autre tranche de l'espace). */
	public static final String POINT_OUT_OF_LEVEL = "message.spacecraft.autopilot.point.out_of_level";

	// --- État d'écran propre (BlockConfigService.CUSTOM) ----------------------------------------------
	public static final String ENGAGED_KEY = "engaged";
	public static final String MODE_KEY = "mode";
	public static final String SPEED_KEY = "speed";
	public static final String MAX_SPEED_KEY = "max_speed";
	public static final String POINTS_KEY = "points";
	public static final String INDEX_KEY = "index";
	public static final String DIRECTION_KEY = "direction";
	public static final String STOP_KEY = "stop";
	public static final String DISTANCE_KEY = "distance";
	public static final String DIMENSION_KEY = "dimension";
	public static final String ON_SHIP_KEY = "autopilot_on_ship";
	/** Mode cible choisi (lot 7). */
	public static final String TARGET_MODE_KEY = "target_mode";
	/** Cible verrouillée qui vaut : {@code "ship"} ou {@code "point"} (absent : aucune ; jamais de nom). */
	public static final String TARGET_KIND_KEY = "target_kind";
	/** Distance de la cible verrouillée (m, arrondie ; absente sans cible). */
	public static final String TARGET_DISTANCE_KEY = "target_distance";

	/** Point montré à l'écran : nom et coordonnées telles qu'on les tape (Y global dans l'espace). */
	public record ShownPoint(String name, double x, double y, double z) {
		public static final Codec<ShownPoint> CODEC = RecordCodecBuilder.create(instance -> instance.group(
			Codec.STRING.fieldOf("name").forGetter(ShownPoint::name),
			Codec.DOUBLE.fieldOf("x").forGetter(ShownPoint::x),
			Codec.DOUBLE.fieldOf("y").forGetter(ShownPoint::y),
			Codec.DOUBLE.fieldOf("z").forGetter(ShownPoint::z)
		).apply(instance, ShownPoint::new));
	}

	private final SuppliedPower supplied = new SuppliedPower();
	private AutopilotData autopilot = AutopilotData.DEFAULT;
	private @Nullable TargetLock targetLock;
	/** Tick depuis lequel la commande engagée n'est plus alimentée ({@link Long#MIN_VALUE} : alimentée). Transitoire. */
	private long unpoweredSince = Long.MIN_VALUE;
	/** Pourquoi le dernier verrou a été oublié (null : aucun oublié depuis le dernier verrou reçu). Transitoire. */
	private TargetLock.@Nullable Status lastTargetLoss;
	/** Dernière cible jugée permise pour le mode cible ({@code AutopilotTarget#vet}) : rejugée à chaque nouvelle cible. Transitoire. */
	private @Nullable TargetLock vettedLock;
	/** Tick du dernier jugement de {@link #vettedLock} (revue du lot 7 : la cible est rejugée toutes les {@value #TARGET_CHECK_TICKS} ticks). */
	private long vettedAt = Long.MIN_VALUE;

	public RemoteControlBlockEntity(BlockPos pos, BlockState state) {
		super(ModBlockEntities.REMOTE_CONTROL, pos, state);
	}

	// --- Énergie ---------------------------------------------------------------------------------------

	@Override
	public PowerPriority priority() {
		return PowerPriority.UTILITY;
	}

	@Override
	public double demand() {
		return isWorking() ? BlockDefinitions.REMOTE_CONTROL.powerMW() : 0.0;
	}

	@Override
	public double maxDemand() {
		return BlockDefinitions.REMOTE_CONTROL.powerMW();
	}

	@Override
	public void onPowerSupplied(double satisfaction) {
		if (level != null) {
			supplied.set(demand() > 0.0 ? satisfaction : 0.0, level.getGameTime());
		}
	}

	/** En marche, fonctionnelle et alimentée au dernier bilan (satisfaction d'au moins 0,99). */
	public boolean isPowered() {
		return isWorking() && level != null && supplied.get(level.getGameTime()) >= 0.99;
	}

	/**
	 * Le dernier bilan électrique date-t-il de ce tick ou du précédent ({@link SuppliedPower#valid}) ? Faux pour la commande d'un drone
	 * que vanilla n'a pas tiqué depuis deux ticks (chunk pas encore simulé) : {@link #isPowered} y lit faux, mais l'énergie est
	 * inconnue, pas perdue (session distante : {@code RemoteRules#endOnTick}).
	 */
	public boolean powerResolved() {
		return level != null && supplied.valid(level.getGameTime());
	}

	/**
	 * Ticks d'affilée sans aucune énergie reçue jusqu'à {@code gameTime} (0 : elle en reçoit) ; lu à chaque tick du pilote automatique
	 * engagé. Un manque partiel (propulseurs qui tirent sur les batteries) ne compte pas (revue du lot 5, M-3).
	 */
	public long unpoweredTicks(long gameTime) {
		if (isWorking() && level != null && supplied.get(level.getGameTime()) > 0.0) {
			unpoweredSince = Long.MIN_VALUE;
			return 0L;
		}
		if (unpoweredSince == Long.MIN_VALUE || unpoweredSince > gameTime) {
			unpoweredSince = gameTime;
		}
		return gameTime - unpoweredSince;
	}

	// --- Pilote automatique (lot 5) --------------------------------------------------------------------

	/** Réglages et état du pilote automatique. */
	public AutopilotData autopilot() {
		return autopilot;
	}

	/** Vaisseau qui porte la commande, ou null (grille statique, client, bloc retiré). */
	public @Nullable ShipEntity ship() {
		GridContext context = gridContext();
		return context != null && context.ship().orElse(null) instanceof ShipEntity ship ? ship : null;
	}

	/**
	 * Tick de grille : la commande engagée se signale à son vaisseau (après un chargement, ou un transfert de la commande dans un autre
	 * vaisseau) ; si une autre commande du vaisseau l'a remplacée, elle se coupe ({@link AutopilotStop#REPLACED}). À la reprise
	 * (revue du lot 5, I-3 et I-4), les points hors du niveau sont retirés et les refus d'un engagement refaits
	 * ({@link AutopilotController#resumeStop} : commande à distance désactivée, autre vaisseau, plafond…) ; en cas de refus, coupée,
	 * amortisseurs du vaisseau allumés.
	 */
	@Override
	public void serverTick(GridContext context) {
		super.serverTick(context);
		if (targetLock != null && context.level() instanceof ServerLevel serverLevel
			&& Math.floorMod(serverLevel.getGameTime() + blockId(), TARGET_CHECK_TICKS) == 0) {
			targetLock(serverLevel, serverLevel.getGameTime());
		}
		if (!autopilot.engaged()) {
			return;
		}
		if (!(context.ship().orElse(null) instanceof ShipEntity ship)) {
			stopAutopilot(AutopilotStop.NO_SHIP);
			return;
		}
		ShipControlState control = ship.control();
		BlockPos claimed = control.autopilotPos();
		if (claimed == null) {
			UUID key = AutopilotController.capKey(ship, autopilot.engagedBy().orElse(null));
			AutopilotData kept = autopilot.retainPoints(point -> pointInLevel(context.level(), point));
			if (!kept.equals(autopilot)) {
				autopilot = kept;
				setChanged();
			}
			AutopilotStop refused = AutopilotController.resumeStop(ship, autopilot, key);
			if (refused == null && autopilot.mode() == AutopilotMode.TARGET && context.level() instanceof ServerLevel serverLevel) {
				// Mode cible (lot 7) : il ne reprend que sur un verrou gardé (valable, ou vaisseau en attente de ses chunks).
				TargetLock.Status status = checkTarget(serverLevel, serverLevel.getGameTime());
				if (status == null || !status.kept()) {
					refused = AutopilotTarget.stopFor(lastTargetLoss);
				}
			}
			if (refused != null) {
				stopAutopilot(refused);
				control.setDampeners(true);
				return;
			}
			control.engageAutopilot(gridPos(), context.level().getGameTime(), key);
			ship.wakeUp();
		} else if (!claimed.equals(gridPos())) {
			stopAutopilot(AutopilotStop.REPLACED);
		}
	}

	/** Point suivant du parcours (arrivée au point courant). */
	public void advanceAutopilot(AutopilotPlan next) {
		autopilot = autopilot.withPlan(next);
		setChanged();
	}

	/**
	 * Coupe le pilote automatique pour la raison {@code reason} : la commande le rend au vaisseau si elle l'avait, la raison est gardée
	 * pour l'écran et annoncée à qui l'a engagé et au commandant du drone (sauf coupure à l'écran). Amortisseurs allumés à toute
	 * coupure automatique (revue du lot 5, I-5) : pas à la main, ni sur une entrée du pilote ou des amortisseurs basculés par lui
	 * ({@link #keepsDampeners}). Sans effet s'il n'était pas engagé.
	 */
	public void stopAutopilot(AutopilotStop reason) {
		if (!autopilot.engaged()) {
			return;
		}
		autopilot = autopilot.disengage(reason);
		unpoweredSince = Long.MIN_VALUE;
		setChanged();
		ShipEntity ship = ship();
		if (ship != null && gridPos().equals(ship.control().autopilotPos())) {
			ship.control().releaseAutopilot();
			if (!keepsDampeners(reason)) {
				ship.control().setDampeners(true);
			}
		}
		if (reason != AutopilotStop.MANUAL) {
			announce(ship, Component.translatable(reason.messageKey(), ship != null ? ship.getName() : terminalName()));
		}
	}

	/** Coupure décidée par le joueur (à la main, entrée du pilote, amortisseurs basculés) : ses amortisseurs restent tels quels. */
	public static boolean keepsDampeners(AutopilotStop reason) {
		return reason == AutopilotStop.MANUAL || reason == AutopilotStop.PILOT_INPUT || reason == AutopilotStop.DAMPENERS;
	}

	/** Message au joueur qui a engagé le pilote automatique (connecté) et au commandant du drone. */
	private void announce(@Nullable ShipEntity ship, Component message) {
		MinecraftServer server = level == null ? null : level.getServer();
		if (server == null) {
			return;
		}
		ServerPlayer engager = autopilot.engagedBy().map(id -> server.getPlayerList().getPlayer(id)).orElse(null);
		if (engager != null && !engager.hasDisconnected()) {
			RemoteMessages.tell(engager, message);
		}
		if (ship != null && ship.commander() instanceof ServerPlayer commander && commander != engager) {
			RemoteMessages.tell(commander, message);
		}
	}

	@Override
	public void onBlockRemoved() {
		super.onBlockRemoved();
		ShipEntity ship = ship();
		if (autopilot.engaged() && ship != null && gridPos().equals(ship.control().autopilotPos())) {
			// Commande cassée ou retirée : coupure automatique, amortisseurs allumés (revue du lot 5, I-5).
			ship.control().releaseAutopilot();
			ship.control().setDampeners(true);
		}
	}

	// --- Cible verrouillée (lot 6) -----------------------------------------------------------------------

	/** Cible verrouillée, sans contrôle (null : aucune). */
	public @Nullable TargetLock rawTargetLock() {
		return targetLock;
	}

	/**
	 * Cible verrouillée si elle vaut encore au tick {@code gameTime} depuis la commande ({@link TargetLock#check} : pas expirée, même
	 * niveau, vaisseau chargé, à 2 km au plus), sinon null : une cible qui ne vaut plus est oubliée ; une cible en attente (vaisseau dans
	 * un chunk non chargé : revue du lot 6, M-11) est gardée.
	 */
	public @Nullable TargetLock targetLock(ServerLevel serverLevel, long gameTime) {
		TargetLock.Status status = checkTarget(serverLevel, gameTime);
		return status != null && status.valid() ? targetLock : null;
	}

	/**
	 * État de la cible verrouillée au tick {@code gameTime} depuis la commande ({@link TargetLock#check}), ou null sans verrou. Une
	 * cible qui ne vaut plus est oubliée, et la raison retenue ({@link #lastTargetLoss}) ; une cible en attente est gardée.
	 */
	public TargetLock.@Nullable Status checkTarget(ServerLevel serverLevel, long gameTime) {
		if (targetLock == null) {
			return null;
		}
		GridContext context = gridContext();
		TargetLock.Status status = context == null ? TargetLock.Status.LOST
			: targetLock.check(serverLevel, context.toWorld(Vec3.atCenterOf(gridPos())), gameTime);
		if (!status.kept()) {
			setTargetLock(null);
			lastTargetLoss = status;
		}
		return status;
	}

	/**
	 * Pourquoi le dernier verrou a été oublié (expiré, vaisseau disparu, autre niveau, trop loin), ou null : aucun oublié depuis le
	 * dernier reçu. Sert aux messages du mode cible (lot 7) : « verrou expiré » plutôt que « aucune cible ». Transitoire.
	 */
	public TargetLock.@Nullable Status lastTargetLoss() {
		return lastTargetLoss;
	}

	/** Copie de la cible verrouillée par une caméra (null : oubliée). */
	public void setTargetLock(@Nullable TargetLock lock) {
		if (targetLock != lock) {
			targetLock = lock;
			if (lock != null) {
				lastTargetLoss = null;
			}
			setChanged();
		}
	}

	/**
	 * La cible {@code lock} a-t-elle été jugée permise pour le mode cible (même vaisseau, même point) il y a moins de
	 * {@value #TARGET_CHECK_TICKS} ticks ? Au-delà, elle est rejugée (revue du lot 7 : une cible devenue alliée, ou le tir ami coupé
	 * pendant l'attaque, l'arrête avec sa raison).
	 */
	public boolean vetted(TargetLock lock, long gameTime) {
		return vettedLock != null && vettedLock.sameTarget(lock) && vettedAt != Long.MIN_VALUE && gameTime >= vettedAt
			&& gameTime - vettedAt < TARGET_CHECK_TICKS;
	}

	/** Note la cible {@code lock} jugée permise pour le mode cible ({@code AutopilotTarget#vet}) au tick {@code gameTime}. */
	public void markVetted(@Nullable TargetLock lock, long gameTime) {
		vettedLock = lock;
		vettedAt = lock == null ? Long.MIN_VALUE : gameTime;
	}

	// --- GS (lot 8) ------------------------------------------------------------------------------------

	@Override
	public boolean refuses(String actionId) {
		return AutopilotActions.refuses(this, actionId, null);
	}

	@Override
	public boolean refuses(String actionId, Agent agent) {
		return AutopilotActions.refuses(this, actionId, agent);
	}

	/**
	 * Comme {@link #refuses(String, Agent)}, et {@code waypoint_add} ou {@code goto} dont le point tapé est illisible ou hors du niveau
	 * (revue du lot 8, I-4 ; {@link AutopilotActions#refusesPoint}) : {@code act} rend faux tout de suite.
	 */
	@Override
	public boolean refuses(String actionId, Agent agent, ActionArg arg) {
		return AutopilotActions.refusesPoint(this, actionId, arg) || AutopilotActions.refuses(this, actionId, agent);
	}

	/**
	 * Un point tapé refusé ({@link AutopilotActions#pointRefusal}) est dit au joueur auteur dans le chat, précisément : « point
	 * illisible » ou « hors du niveau » (revue finale, M-4), à la place de l'avertissement générique de la barre d'outils.
	 */
	@Override
	public boolean tellRefusal(String actionId, ServerPlayer player, ActionArg arg) {
		Component message = AutopilotActions.pointRefusal(this, actionId, arg);
		if (message == null) {
			return false;
		}
		RemoteMessages.tell(player, message);
		return true;
	}

	/** Centre du bloc dans le monde (pose serveur de sa grille), ou null hors grille. */
	public @Nullable Vec3 worldCenter() {
		GridContext context = gridContext();
		return context == null ? null : context.toWorld(Vec3.atCenterOf(gridPos()));
	}

	/**
	 * État de la cible verrouillée relu depuis la commande, sans rien oublier (propriétés et refus du GS : lecture sans effet), ou null
	 * sans verrou ou hors serveur.
	 */
	public TargetLock.@Nullable Status peekTarget() {
		Vec3 center = worldCenter();
		if (targetLock == null || center == null || !(level instanceof ServerLevel serverLevel)) {
			return null;
		}
		return targetLock.check(serverLevel, center, serverLevel.getGameTime());
	}

	/**
	 * Distance (m) du centre de la commande au point courant du parcours, ou −1 : aucun point, point dans une autre dimension, hors
	 * grille.
	 */
	public double waypointDistance() {
		Waypoint current = autopilot.current();
		Vec3 center = worldCenter();
		if (current == null || center == null || level == null || !current.dimension().equals(level.dimension())) {
			return -1.0;
		}
		return center.distanceTo(current.position());
	}

	/** Un pilote distant tient-il le drone depuis cette commande ({@code RemoteSessions}, jamais l'état du bloc) ? */
	public boolean controlled() {
		ShipEntity ship = ship();
		return ship != null && RemoteSessions.isControlled(ship) && gridPos().equals(ship.seats().remotePos());
	}

	// --- Persistance -----------------------------------------------------------------------------------

	@Override
	protected void loadAdditional(ValueInput input) {
		super.loadAdditional(input);
		autopilot = input.read(AUTOPILOT_KEY, AutopilotData.CODEC).orElse(AutopilotData.DEFAULT);
		if (!autopilot.engaged() && autopilot.mode() == AutopilotMode.TARGET) {
			// Attaque coupée avant la revue du lot 7 (I-a) : le mode cible ne reste pas choisi sans attaque.
			autopilot = autopilot.withMode(autopilot.routeMode());
		}
		targetLock = input.read(TARGET_LOCK_KEY, TargetLock.CODEC).orElse(null);
	}

	@Override
	protected void saveAdditional(ValueOutput output) {
		super.saveAdditional(output);
		if (!autopilot.equals(AutopilotData.DEFAULT)) {
			output.store(AUTOPILOT_KEY, AutopilotData.CODEC, autopilot);
		}
		if (targetLock != null) {
			output.store(TARGET_LOCK_KEY, TargetLock.CODEC, targetLock);
		}
	}

	// --- Réglages (écran de la commande) ---------------------------------------------------------------

	@Override
	public ConfigSchema schema() {
		List<String> modes = AutopilotMode.SELECTABLE.stream().map(AutopilotMode::translationKey).toList();
		return ConfigSchema.of(
			ConfigField.bool(FIELD_ENGAGED, "gui.spacecraft.autopilot.engaged"),
			ConfigField.choice(FIELD_MODE, "gui.spacecraft.autopilot.mode", modes),
			ConfigField.number(FIELD_SPEED, "gui.spacecraft.autopilot.speed", AutopilotData.MIN_SPEED,
				Math.max(AutopilotData.MIN_SPEED, ShipSettings.maxLinearSpeed), 1.0, 5.0),
			ConfigField.text(FIELD_ADD_TYPED, "gui.spacecraft.autopilot.add_typed", WaypointParser.MAX_LENGTH),
			ConfigField.text(FIELD_ADD_GPS, "gui.spacecraft.autopilot.add_gps", 36),
			ConfigField.ints(FIELD_POINTS, "gui.spacecraft.autopilot.points", 0, AutopilotData.MAX_POINTS),
			ConfigField.bool(FIELD_ATTACK, "gui.spacecraft.autopilot.attack"));
	}

	@Override
	public boolean configure(ServerPlayer player, int fieldId, ConfigValue value) {
		return switch (fieldId) {
			case FIELD_ENGAGED -> value instanceof ConfigValue.Bool bool && setEngaged(player, bool.value());
			case FIELD_MODE -> value instanceof ConfigValue.Num num && setMode((int) num.value());
			case FIELD_SPEED -> value instanceof ConfigValue.Num num && setSpeed(num.value());
			case FIELD_ADD_TYPED -> value instanceof ConfigValue.Text text && addWaypoint(new Agent.PlayerAgent(player), text.value());
			case FIELD_ADD_GPS -> value instanceof ConfigValue.Text text && addPersonal(player, text.value());
			case FIELD_POINTS -> value instanceof ConfigValue.Ints ints && editPoints(ints.values());
			case FIELD_ATTACK -> value instanceof ConfigValue.Bool bool && setAttacking(player, bool.value());
			default -> false;
		};
	}

	/** Écran propre (points, mode, vitesse, état) proposé par l'écran générique du terminal ou d'une session (revue du lot 5, M-5). */
	@Override
	public MenuProvider ownScreen() {
		return this;
	}

	/** Points GPS (identifiant) et opérations sur la liste ({@code [op, index]}) : illisibles dans l'écran générique, écran propre seul. */
	@Override
	public int[] hiddenFields() {
		return new int[] {FIELD_ADD_GPS, FIELD_POINTS};
	}

	@Override
	public CopyableSettings copyable() {
		return COPYABLE;
	}

	@Override
	public @Nullable ConfigValue configValue(int fieldId) {
		return switch (fieldId) {
			case FIELD_ENGAGED -> new ConfigValue.Bool(autopilot.engaged());
			case FIELD_MODE -> new ConfigValue.Num(Math.max(0, AutopilotMode.SELECTABLE.indexOf(autopilot.routeMode())));
			case FIELD_SPEED -> new ConfigValue.Num(autopilot.speed());
			case FIELD_ATTACK -> new ConfigValue.Bool(attacking());
			default -> null;
		};
	}

	/** Mode cible engagé ? */
	public boolean attacking() {
		return autopilot.engaged() && autopilot.mode() == AutopilotMode.TARGET;
	}

	/** « Attaquer » à l'écran : vrai engage le mode cible ({@link #attack}), faux le coupe ; vrai si l'état a changé. */
	private boolean setAttacking(ServerPlayer player, boolean attack) {
		if (attack == attacking()) {
			return false;
		}
		if (!attack) {
			stopAutopilot(AutopilotStop.MANUAL);
			return true;
		}
		return attack(new Agent.PlayerAgent(player));
	}

	/**
	 * « Attaquer » (lot 7) : engage le pilote automatique en mode cible sur la cible verrouillée de la commande, pour l'auteur
	 * {@code agent} : un joueur (écran, barre d'outils), ou un bloc automatique qui agit pour le propriétaire de sa grille (GS du
	 * lot 8). Refus ({@link AutopilotController#refusal(ShipEntity, RemoteControlBlockEntity, AutopilotData, Agent)} : aucune cible,
	 * verrou expiré, grille du même équipage sans tir ami…) annoncé dans le chat à un joueur, tu pour un bloc. Un parcours engagé est
	 * interrompu, pas oublié (revue du lot 7, I-a) : son mode et son point courant sont gardés, et « Engager » le reprend après
	 * l'attaque ; un parcours fini repartira du premier point. Seule action qui engage le mode cible. Vrai si le mode cible a été
	 * engagé ; faux, sans rien relire, si le drone attaque déjà (par cette commande ou une autre : revue finale, IMP-1), ou en cas de
	 * refus.
	 */
	public boolean attack(Agent agent) {
		ShipEntity ship = ship();
		if (attacking() || AutopilotTarget.attacking(ship)) {
			// Le drone attaque déjà, par cette commande ou une autre (revue finale, IMP-1) : sans effet, sans relire la cible.
			return false;
		}
		AutopilotData route = autopilot;
		if (!route.engaged() && route.stop().map(stop -> stop == AutopilotStop.ARRIVED).orElse(true)) {
			// Parcours fini (ou jamais engagé) : il repartira du premier point, comme « Engager » l'aurait fait.
			route = route.withPlan(AutopilotPlan.start(route.routeMode(), route.points().size()));
		}
		AutopilotData target = route.withMode(AutopilotMode.TARGET);
		AutopilotController.Refusal refusal = AutopilotController.refusal(ship, this, target, agent);
		if (refusal != null || ship == null) {
			if (agent instanceof Agent.PlayerAgent player) {
				RemoteMessages.tell(player.player(), AutopilotController.message(refusal != null ? refusal : AutopilotController.Refusal.NO_SHIP));
			}
			return false;
		}
		autopilot = target;
		engage(ship, agent);
		return true;
	}

	/** Engage (refus annoncé au joueur, dans le chat) ou coupe le pilote automatique ; vrai si l'état a changé. */
	private boolean setEngaged(ServerPlayer player, boolean engaged) {
		if (engaged == autopilot.engaged()) {
			return false;
		}
		if (!engaged) {
			return autopilotOff();
		}
		return autopilotOn(new Agent.PlayerAgent(player));
	}

	/**
	 * Engage le pilote automatique sur son parcours de points (mode de parcours, point courant ; jamais le mode cible, revue du lot 7,
	 * I-a : seul {@link #attack} l'engage) pour l'auteur {@code agent} : un joueur (écran, barre d'outils), ou un bloc automatique qui
	 * agit pour le propriétaire de sa grille (GS, lot 8). Refus
	 * ({@link AutopilotController#refusal(ShipEntity, RemoteControlBlockEntity, AutopilotData, Agent)}) annoncé dans le chat à un joueur,
	 * tu pour un bloc. Vrai s'il a été engagé ; faux s'il l'était déjà ou en cas de refus.
	 */
	public boolean autopilotOn(Agent agent) {
		if (autopilot.engaged()) {
			return false;
		}
		ShipEntity ship = ship();
		AutopilotController.Refusal refusal = AutopilotController.refusal(ship, this, autopilot, agent);
		if (refusal != null || ship == null) {
			tell(agent, AutopilotController.message(refusal != null ? refusal : AutopilotController.Refusal.NO_SHIP));
			return false;
		}
		engage(ship, agent);
		return true;
	}

	/** Coupe le pilote automatique à la main ({@link AutopilotStop#MANUAL} : amortisseurs tels quels) ; vrai s'il était engagé. */
	public boolean autopilotOff() {
		if (!autopilot.engaged()) {
			return false;
		}
		stopAutopilot(AutopilotStop.MANUAL);
		return true;
	}

	/**
	 * « Aller à » (GS, lot 8) : la liste est remplacée par le seul point tapé {@code text} (comme {@link #typedWaypoint}), en aller simple,
	 * et le pilote automatique engagé pour {@code agent}, d'un coup : en cas de refus (point illisible ou hors du niveau, refus
	 * d'engagement), rien ne change. Un parcours ou une attaque en cours est remplacé. Refus annoncé dans le chat à un joueur, tu pour un
	 * bloc ; un programme voit le refus du point tout de suite ({@code act} rend faux, revue du lot 8, I-4).
	 */
	public boolean goTo(Agent agent, String text) {
		if (level == null) {
			return false;
		}
		Waypoint point = typedWaypoint(level, text);
		if (point == null) {
			tell(agent, pointRefusal(text));
			return false;
		}
		AutopilotData cleared = autopilot.points().isEmpty() ? autopilot : autopilot.clearPoints();
		AutopilotData next = cleared == null ? null : cleared.add(point);
		if (next == null) {
			return false;
		}
		next = next.withMode(AutopilotMode.ONE_WAY);
		ShipEntity ship = ship();
		AutopilotController.Refusal refusal = AutopilotController.refusal(ship, this, next, agent);
		if (refusal != null || ship == null) {
			tell(agent, AutopilotController.message(refusal != null ? refusal : AutopilotController.Refusal.NO_SHIP));
			return false;
		}
		// Parcours neuf : premier point, sans reprise d'un ancien parcours ni de son arrêt.
		autopilot = next.disengage(AutopilotStop.ARRIVED);
		engage(ship, agent);
		return true;
	}

	/** Mode de parcours choisi (GS, lot 8 ; pas le mode cible) ; vrai s'il a changé. Une attaque en cours continue, et le reprendra. */
	public boolean selectMode(AutopilotMode mode) {
		return setMode(AutopilotMode.SELECTABLE.indexOf(mode));
	}

	/** Vitesse maximale (m/s, bornée à {@code [1, vitesse maximale du serveur]}) ; vrai si elle a changé. */
	public boolean setSpeedLimit(double speed) {
		return setSpeed(speed);
	}

	/**
	 * Ajoute à la fin du parcours le point tapé {@code text} ({@link #typedWaypoint} : « x y z », « x,y,z » ou « GPS:nom:x:y:z: », Y
	 * global dans l'espace) pour {@code agent} ; refus (point illisible ou hors du niveau, liste déjà à {@value AutopilotData#MAX_POINTS}
	 * points) annoncé dans le chat à un joueur, tu pour un bloc. Un programme voit tout de suite le refus d'un point illisible ou hors du
	 * niveau ({@code act} rend faux, revue du lot 8, I-4 ; {@link AutopilotActions#refusesPoint}), jugé de nouveau ici ; la liste pleine
	 * ne se juge qu'ici, à l'exécution (revue finale, IMP-2 : un {@code waypoints_clear} du même lancement l'a peut-être vidée) : le
	 * point de trop n'est pas ajouté.
	 */
	public boolean addWaypoint(Agent agent, String text) {
		if (level == null) {
			return false;
		}
		Waypoint point = typedWaypoint(level, text);
		if (point == null) {
			tell(agent, pointRefusal(text));
			return false;
		}
		return addPoint(agent, point);
	}

	/** Vide la liste des points (un parcours de points engagé se coupe, {@link AutopilotStop#NO_WAYPOINTS}) ; vrai si elle a changé. */
	public boolean clearWaypoints() {
		return editPoints(new int[] {OP_CLEAR});
	}

	/**
	 * Oublie la cible verrouillée (GS, lot 8) ; une attaque en cours se coupe ({@link AutopilotStop#NO_TARGET}, amortisseurs allumés).
	 * Vrai s'il y avait une cible.
	 */
	public boolean clearTarget() {
		if (targetLock == null) {
			return false;
		}
		setTargetLock(null);
		if (attacking()) {
			stopAutopilot(AutopilotStop.NO_TARGET);
		}
		return true;
	}

	/** Refus dit dans le chat à un joueur ; un bloc automatique n'en reçoit pas. */
	private static void tell(Agent agent, Component message) {
		if (agent instanceof Agent.PlayerAgent player) {
			RemoteMessages.tell(player.player(), message);
		}
	}

	/**
	 * Engage le pilote automatique pour {@code player} (null : aucun joueur) sans contrôle (déjà fait par
	 * {@link AutopilotController#refusal}) : parcours repris au point courant, au premier s'il était fini ; le mode cible ne touche
	 * pas au point courant du parcours (revue du lot 7, I-a) ; noté engagé sur ce vaisseau ; une autre commande du vaisseau qui l'avait
	 * se coupera. Privé (revue du lot 8) : on n'y arrive que par {@link #autopilotOn}, {@link #goTo} ou {@link #attack}, qui font le
	 * contrôle.
	 */
	private void engage(ShipEntity ship, @Nullable UUID player) {
		boolean restart = autopilot.mode() != AutopilotMode.TARGET && autopilot.stop().map(stop -> stop == AutopilotStop.ARRIVED).orElse(true);
		autopilot = autopilot.engage(player, ship.getUUID(), restart);
		unpoweredSince = Long.MIN_VALUE;
		// Mode cible (lot 7) : la cible vient d'être jugée par le refus ; le vol la rejugera si elle change.
		markVetted(autopilot.mode() == AutopilotMode.TARGET ? targetLock : null, ship.level().getGameTime());
		ship.control().engageAutopilot(gridPos(), ship.level().getGameTime(), AutopilotController.capKey(ship, player));
		ship.wakeUp();
		setChanged();
	}

	/**
	 * Engage le pilote automatique pour un auteur quelconque, sans contrôle (voir
	 * {@link AutopilotController#refusal(ShipEntity, RemoteControlBlockEntity, AutopilotData, Agent)}) : réservé aux engagements de
	 * cette classe, après leur contrôle (revue du lot 7 ; le GS du lot 8 passe par {@link #autopilotOn}, {@link #goTo} et
	 * {@link #attack}).
	 */
	private void engage(ShipEntity ship, Agent agent) {
		engage(ship, AutopilotController.engager(agent));
	}

	/**
	 * Mode de parcours de rang {@code index} parmi {@link AutopilotMode#SELECTABLE} (écran, GS) ; vrai s'il a changé. Pendant une
	 * attaque, elle continue : le mode choisi est gardé pour la reprise du parcours (revue du lot 7, I-a).
	 */
	private boolean setMode(int index) {
		if (index < 0 || index >= AutopilotMode.SELECTABLE.size() || AutopilotMode.SELECTABLE.get(index) == autopilot.routeMode()) {
			return false;
		}
		autopilot = autopilot.withRouteMode(AutopilotMode.SELECTABLE.get(index));
		setChanged();
		return true;
	}

	private boolean setSpeed(double speed) {
		double clamped = AutopilotData.clampSpeed(speed);
		if (clamped == autopilot.speed()) {
			return false;
		}
		autopilot = autopilot.withSpeed(clamped);
		setChanged();
		return true;
	}

	/**
	 * Point tapé dans le niveau {@code level} (celui du drone), ou null s'il est illisible ou hors bornes : y entre le plancher et le
	 * plafond du niveau à {@value #Y_MARGIN} blocs près (Overworld : jusqu'à l'altitude d'orbite) ; dans une tranche de l'espace, y global
	 * de cette tranche, gardé en y local.
	 */
	public static @Nullable Waypoint typedWaypoint(Level level, String text) {
		double minY = minPointY(level);
		double maxY = maxPointY(level);
		OptionalInt slice = SpaceSliceLevels.indexOf(level);
		if (slice.isPresent()) {
			minY = SpaceSlices.toGlobalY(slice.getAsInt(), minY);
			maxY = SpaceSlices.toGlobalY(slice.getAsInt(), maxY);
		}
		Optional<WaypointParser.Parsed> parsed = WaypointParser.parse(text, Math.min(minY, maxY), Math.max(minY, maxY));
		if (parsed.isEmpty()) {
			return null;
		}
		Vec3 at = parsed.get().position();
		if (slice.isPresent()) {
			if (SpaceSlices.ownerOf(at.y) != slice.getAsInt()) {
				return null;
			}
			at = new Vec3(at.x, SpaceSlices.toLocalY(slice.getAsInt(), at.y), at.z);
		}
		return new Waypoint(parsed.get().name(), level.dimension(), at);
	}

	/**
	 * Raison du refus d'un point tapé {@code text} que {@link #typedWaypoint} n'a pas pris (revue finale, M-4) : illisible
	 * ({@link #POINT_UNREADABLE} : format, nombres) ou lisible mais hors du niveau du drone ({@link #POINT_OUT_OF_LEVEL}).
	 */
	public static Component pointRefusal(String text) {
		return Component.translatable(WaypointParser.read(text).isPresent() ? POINT_OUT_OF_LEVEL : POINT_UNREADABLE);
	}

	/**
	 * Y tel qu'on le tape d'un y local du niveau {@code level} (réciproque de {@link #typedWaypoint}) : global dans une tranche de
	 * l'espace, vanilla ailleurs ; non arrondi (propriétés GS du lot 8).
	 */
	public static double typedY(Level level, double localY) {
		OptionalInt slice = SpaceSliceLevels.indexOf(level);
		return slice.isPresent() ? SpaceSlices.toGlobalY(slice.getAsInt(), localY) : localY;
	}

	/** Y local le plus bas d'un point dans le niveau {@code level} : le plancher à {@value #Y_MARGIN} blocs près. */
	private static double minPointY(Level level) {
		return level.getMinY() + Y_MARGIN;
	}

	/** Y local le plus haut d'un point dans le niveau {@code level} : le plafond (Overworld : l'altitude d'orbite) à {@value #Y_MARGIN} blocs près. */
	private static double maxPointY(Level level) {
		return (level.dimension() == Level.OVERWORLD ? ShipSettings.orbitAltitudeY : level.getMaxY()) - Y_MARGIN;
	}

	/**
	 * Point valable dans le niveau {@code level} (revue du lot 5, M-1) : bornes des points GPS ({@link AutopilotData#inBounds}) et,
	 * s'il est dans ce niveau, y local entre ses bornes ({@link #typedWaypoint}). Un point d'une autre dimension n'est pas jugé ici
	 * (refus « autre dimension »).
	 */
	public static boolean pointInLevel(Level level, Waypoint point) {
		if (!AutopilotData.inBounds(point)) {
			return false;
		}
		if (!point.dimension().equals(level.dimension())) {
			return true;
		}
		double y = point.position().y;
		return y >= Math.min(minPointY(level), maxPointY(level)) && y <= Math.max(minPointY(level), maxPointY(level));
	}

	/** Ajoute un point GPS personnel du joueur, relu dans son carnet (même dimension que le drone) ; refus annoncé. */
	private boolean addPersonal(ServerPlayer player, String id) {
		MinecraftServer server = level == null ? null : level.getServer();
		if (server == null) {
			return false;
		}
		UUID uuid;
		try {
			uuid = UUID.fromString(id.strip());
		} catch (IllegalArgumentException e) {
			RemoteMessages.tell(player, Component.translatable("message.spacecraft.autopilot.point.unknown"));
			return false;
		}
		PersonalGps point = PersonalGpsData.get(server).of(player.getUUID()).point(uuid);
		if (point == null) {
			RemoteMessages.tell(player, Component.translatable("message.spacecraft.autopilot.point.unknown"));
			return false;
		}
		if (!point.dimension().equals(level.dimension())) {
			RemoteMessages.tell(player, Component.translatable("message.spacecraft.autopilot.point.other_dimension"));
			return false;
		}
		Waypoint waypoint = new Waypoint(point.name(), point.dimension(), point.position());
		if (!pointInLevel(level, waypoint)) {
			RemoteMessages.tell(player, Component.translatable("message.spacecraft.autopilot.point.out_of_bounds"));
			return false;
		}
		return addPoint(new Agent.PlayerAgent(player), waypoint);
	}

	private boolean addPoint(Agent agent, Waypoint point) {
		AutopilotData added = autopilot.add(point);
		if (added == null) {
			tell(agent, Component.translatable("message.spacecraft.autopilot.point.full", AutopilotData.MAX_POINTS));
			return false;
		}
		autopilot = added;
		setChanged();
		return true;
	}

	/**
	 * Retire, monte, descend un point, ou vide la liste ({@code [op, index]}) ; vrai si la liste a changé. Le point courant suit
	 * l'opération (revue du lot 5, M-4 : juste avec des points en double).
	 */
	private boolean editPoints(int[] op) {
		if (op.length < 1) {
			return false;
		}
		int index = op.length > 1 ? op[1] : -1;
		AutopilotData edited = switch (op[0]) {
			case OP_REMOVE -> autopilot.removePoint(index);
			case OP_UP -> autopilot.swapPoints(index, index - 1);
			case OP_DOWN -> autopilot.swapPoints(index, index + 1);
			case OP_CLEAR -> autopilot.clearPoints();
			default -> null;
		};
		if (edited == null) {
			return false;
		}
		if (edited.points().isEmpty() && autopilot.engaged() && autopilot.mode() != AutopilotMode.TARGET) {
			stopAutopilot(AutopilotStop.NO_WAYPOINTS);
			edited = edited.disengage(AutopilotStop.NO_WAYPOINTS);
		}
		autopilot = edited;
		setChanged();
		return true;
	}

	/**
	 * État propre de l'écran : marche, mode, vitesse et vitesse maximale, points (coordonnées telles qu'on les tape), point courant
	 * et sens, raison de la dernière coupure, distance du point courant (au mètre, −1 inconnue) et dimension du drone (points GPS
	 * proposés).
	 */
	@Override
	public CompoundTag screenState() {
		CompoundTag state = new CompoundTag();
		state.putBoolean(ENGAGED_KEY, autopilot.engaged());
		state.putInt(MODE_KEY, Math.max(0, AutopilotMode.SELECTABLE.indexOf(autopilot.routeMode())));
		state.putDouble(SPEED_KEY, autopilot.speed());
		state.putDouble(MAX_SPEED_KEY, Math.max(AutopilotData.MIN_SPEED, ShipSettings.maxLinearSpeed));
		List<ShownPoint> shown = new ArrayList<>(autopilot.points().size());
		for (Waypoint point : autopilot.points()) {
			OptionalInt slice = SpaceSliceLevels.indexOf(point.dimension());
			shown.add(new ShownPoint(point.name(), GpsCoordinates.round(point.position().x), GpsCoordinates.shownY(slice, point.position().y),
				GpsCoordinates.round(point.position().z)));
		}
		state.store(POINTS_KEY, ShownPoint.CODEC.listOf(), shown);
		state.putInt(INDEX_KEY, autopilot.index());
		state.putInt(DIRECTION_KEY, autopilot.direction());
		autopilot.stop().ifPresent(stop -> state.putString(STOP_KEY, stop.statusKey()));
		ShipEntity ship = ship();
		state.putBoolean(ON_SHIP_KEY, ship != null);
		Waypoint current = autopilot.current();
		double distance = -1.0;
		if (ship != null && current != null && current.dimension().equals(ship.level().dimension())) {
			BlockPos pos = gridPos();
			Vector3d reference = ship.getTransform().localToWorld(pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5, new Vector3d());
			distance = Math.rint(reference.distance(current.position().x, current.position().y, current.position().z));
		}
		state.putDouble(DISTANCE_KEY, distance);
		if (level != null) {
			state.putString(DIMENSION_KEY, level.dimension().identifier().toString());
		}
		state.putBoolean(TARGET_MODE_KEY, autopilot.mode() == AutopilotMode.TARGET);
		// Cible (lot 7) : son genre et sa distance seulement, jamais son nom (celui d'un autre équipage ne se montre pas).
		TargetLock lock = level instanceof ServerLevel serverLevel ? targetLock(serverLevel, serverLevel.getGameTime()) : null;
		GridContext context = gridContext();
		if (lock != null && level instanceof ServerLevel serverLevel && context != null) {
			ShipEntity target = lock.resolveShip(serverLevel);
			Vec3 at = target != null ? new Vec3(target.getTransform().position().x(), target.getTransform().position().y(),
				target.getTransform().position().z()) : lock.point();
			state.putString(TARGET_KIND_KEY, lock.kind().getSerializedName());
			state.putDouble(TARGET_DISTANCE_KEY, Math.rint(at.distanceTo(context.toWorld(Vec3.atCenterOf(gridPos())))));
		}
		return state;
	}

	// --- Écran -----------------------------------------------------------------------------------------

	@Override
	public Component getDisplayName() {
		return terminalName();
	}

	@Override
	public @Nullable AbstractContainerMenu createMenu(int containerId, Inventory inventory, Player player) {
		return new BlockConfigMenu(ModMenus.REMOTE_CONTROL, containerId, inventory, this);
	}
}
