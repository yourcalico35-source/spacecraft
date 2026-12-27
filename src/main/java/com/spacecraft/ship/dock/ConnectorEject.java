package com.spacecraft.ship.dock;

import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.block.ship.ConnectorBlock;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.content.blockentity.ship.ConnectorBlockEntity;
import com.spacecraft.content.blockentity.ship.ConnectorBlockEntity.TransferMode;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.conveyor.ConveyorEndpoint;
import com.spacecraft.grid.conveyor.ConveyorNetwork;
import com.spacecraft.network.payload.ConnectorEjectPayload;
import com.spacecraft.registry.SESound;
import com.spacecraft.remote.RemoteView;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.attach.ShipLocalCollider;
import java.util.ArrayList;
import java.util.List;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Connecteur en mode Éjecter (P8_DESIGN §5.7 bis) : puits de dernier recours de son réseau de convoyeurs. Il <b>détruit</b> ce que le
 * réseau lui pousse quand les cargos sont pleins (le réseau passe toujours les cargos d'abord) et ne tire jamais rien lui-même. Aucune
 * entité d'objet n'est créée : les joueurs proches reçoivent de quoi dessiner quelques objets qui sortent du port
 * ({@link ConnectorEjectPayload}). État transitoire d'un connecteur (jamais sauvegardé), thread du serveur.
 *
 * <p>Conditions, calculées une fois par tick (la place lue par {@code simulatePush} et la poussée du même tick sont donc égales) :
 * mode Éjecter, connecteur fonctionnel, éjection permise par le serveur ({@link DockSettings#EJECT_ITEMS_PER_SECOND} &gt; 0), ni
 * verrouillé ni prêt face à un autre connecteur, port dégagé (cellule de la grille devant le port sans collision, point de sortie
 * chargé, libre dans le monde et hors de la coque de tout autre vaisseau), construction chargée en entier, conteneurs reliés tous en
 * service, et {@value #ARM_TICKS} ticks passés depuis le choix du mode ou le chargement. Dans le doute, rien n'est détruit : les objets
 * attendent dans leur conteneur ou leur machine. Débit : {@link EjectBudget} (réglage serveur, 1 280 objets
 * par seconde par défaut, une pile par tick ; réserve d'une demi-seconde, soit un cycle de trieur).
 */
public final class ConnectorEject {
	/** Débit par défaut (objets par seconde) : défaut du réglage {@link DockSettings#EJECT_ITEMS_PER_SECOND}. */
	public static final double ITEMS_PER_SECOND = 1_280.0;
	/** Réserve au débit par défaut ({@link #burstFor}). */
	public static final double BURST = 640.0;
	public static final double EXIT_DISTANCE = 0.75;
	/** Au plus un son et un paquet d'animation par connecteur dans cet intervalle (ticks), quel que soit le débit. */
	public static final int EFFECT_INTERVAL = 10;
	/** Objets éjectés depuis moins de tant de ticks : « Éjection en cours ». */
	public static final int RECENT_TICKS = 40;
	/**
	 * Délai d'armement : rien n'est détruit pendant ces ticks après le passage en Éjecter (le bouton de réglage passe par Éjecter pour
	 * revenir à Normal) ni après un chargement (le reste de la construction arrive).
	 */
	public static final int ARM_TICKS = 60;
	private static final double EXIT_BOX = 0.25;
	private static final long NEVER = Long.MIN_VALUE;

	/** État du connecteur vu du mode Éjecter. */
	public enum Condition {
		/** Port dégagé : prêt à éjecter. */
		CLEAR,
		/** Pas en mode Éjecter, non fonctionnel, ou hors de toute grille. */
		OFF,
		/** Éjection désactivée sur ce serveur (débit réglé à 0). */
		DISABLED,
		/** Verrouillé à un autre connecteur : il partage les réseaux et n'éjecte pas. */
		LOCKED,
		/** Prêt face à un autre connecteur : il n'éjecte pas dans le connecteur d'en face. */
		DOCKING,
		/** Port obstrué (un bloc devant, la coque d'un vaisseau, ou point de sortie non chargé). */
		BLOCKED,
		/** Une partie de la construction n'est pas chargée : un conteneur qui a de la place peut manquer au réseau. */
		UNLOADED,
		/** Un inventaire relié qui prend des dépôts est abîmé ou inachevé ({@link #waitedStorage}) : il a peut-être de la place. */
		STORAGE,
		/** Mode choisi, ou connecteur chargé, depuis moins de {@value #ARM_TICKS} ticks. */
		ARMING
	}

	private EjectBudget budget = new EjectBudget(ITEMS_PER_SECOND, BURST);
	private int budgetRate = (int) ITEMS_PER_SECOND;
	private long conditionTick = NEVER;
	/** Débit réglé lors du calcul des conditions : un réglage changé les refait sans attendre le tick suivant. */
	private int conditionRate = Integer.MIN_VALUE;
	private Condition condition = Condition.OFF;
	private @Nullable SEBlockEntity waitedStorage;
	/** Début du délai d'armement, ou {@link #NEVER} : à la première lecture des conditions. */
	private long armedSince = NEVER;
	private long ejectedTick = NEVER;
	private long ejectedItems;
	/** Dernier son et dernier paquet d'animation ; sortes et nombre d'objets à montrer dans le suivant. */
	private long effectTick = NEVER;
	private final List<Item> shownKinds = new ArrayList<>(ConnectorEjectPayload.MAX_KINDS);
	private int shownPieces;

	/** Réserve d'un débit : une demi-seconde, au moins un objet. */
	public static double burstFor(int perSecond) {
		return Math.max(1.0, perSecond / 2.0);
	}

	/** Mode changé ou relu : conditions à recalculer, et nouveau délai d'armement ({@code level} null : à la première lecture). */
	public void rearm(@Nullable Level level) {
		conditionTick = NEVER;
		armedSince = level == null ? NEVER : level.getGameTime();
	}

	/** Inventaire hors service que l'éjection attend ({@link Condition#STORAGE}), ou null. */
	public @Nullable SEBlockEntity waitedStorage() {
		return waitedStorage;
	}

	/** Conditions du tick courant (calculées une fois par tick, et de nouveau si le débit réglé change). */
	public Condition condition(ConnectorBlockEntity connector) {
		Level level = connector.getLevel();
		if (level == null || level.isClientSide()) {
			return Condition.OFF;
		}
		long now = level.getGameTime();
		int rate = DockSettings.EJECT_ITEMS_PER_SECOND.get();
		if (conditionTick != now || conditionRate != rate) {
			condition = compute(connector, level);
			conditionTick = now;
			conditionRate = rate;
		}
		return condition;
	}

	/** Objets acceptés maintenant ({@code ConveyorSink#conveyorSinkRoom}) : réserve de débit si le port est dégagé, sinon 0. */
	public int room(ConnectorBlockEntity connector) {
		if (condition(connector) != Condition.CLEAR) {
			return 0;
		}
		return budget().available(connector.getLevel().getGameTime());
	}

	/** L'éjection reprendra seule : délai d'armement, ou réserve de débit épuisée pour l'instant ({@code ConveyorSink#conveyorSinkThrottled}). */
	public boolean throttled(ConnectorBlockEntity connector) {
		Condition now = condition(connector);
		return now == Condition.ARMING || now == Condition.CLEAR && budget().available(connector.getLevel().getGameTime()) <= 0;
	}

	/** Détruit {@code min(room, count)} objets de {@code stack} et rend le reste ({@code ConveyorSink#acceptFromConveyor}). */
	public ItemStack accept(ConnectorBlockEntity connector, ItemStack stack) {
		int count = Math.min(room(connector), stack.getCount());
		GridContext context = connector.gridContext();
		if (count <= 0 || context == null || !(connector.getLevel() instanceof ServerLevel level)) {
			return stack.copy();
		}
		long now = level.getGameTime();
		budget().consume(count, now);
		if (!ejectedRecently(now)) {
			// Reste d'une éjection finie depuis longtemps : jamais montré.
			shownKinds.clear();
			shownPieces = 0;
		}
		ejectedTick = now;
		ejectedItems += count;
		show(connector, context, level, stack.getItem(), count, now);
		return stack.copyWithCount(stack.getCount() - count);
	}

	/** Des objets ont-ils été éjectés depuis moins de {@value #RECENT_TICKS} ticks ? */
	public boolean ejectedRecently(long gameTime) {
		return ejectedTick != NEVER && gameTime >= ejectedTick && gameTime - ejectedTick <= RECENT_TICKS;
	}

	/** Objets détruits par ce connecteur depuis son chargement (tests). */
	public long ejectedItems() {
		return ejectedItems;
	}

	/** Point de sortie dans le repère de la grille : au-delà de la face du port. */
	public static Vec3 exitPoint(BlockPos gridPos, Direction port) {
		return Vec3.atCenterOf(gridPos).add(port.getUnitVec3().scale(EXIT_DISTANCE));
	}

	/**
	 * Le point de sortie monde est-il libre : chargé, sans bloc du monde, hors des blocs de tout vaisseau autre que {@code own} (le
	 * vaisseau qui porte le connecteur, dont la cellule devant le port est vérifiée à part) ?
	 */
	public static boolean exitFree(Level level, @Nullable Entity own, Vec3 exit) {
		if (!level.isLoaded(BlockPos.containing(exit))) {
			return false;
		}
		AABB box = AABB.ofSize(exit, EXIT_BOX, EXIT_BOX, EXIT_BOX);
		if (!level.noBlockCollision(null, box)) {
			return false;
		}
		ShipManager ships = ShipManager.get(level);
		if (!ships.anyIntersecting(box)) {
			return true;
		}
		for (ShipEntity ship : ships.intersecting(box)) {
			if (ship != own && !ship.isRemoved() && !ship.isUnreadable()
				&& !ShipLocalCollider.isFree(ship.getStorage(), ship.getTransform().toLocalAabb(box))) {
				return false;
			}
		}
		return true;
	}

	/** Réserve au débit du réglage serveur, refaite quand le réglage change. */
	private EjectBudget budget() {
		int rate = DockSettings.EJECT_ITEMS_PER_SECOND.get();
		if (rate != budgetRate) {
			budgetRate = rate;
			budget = new EjectBudget(rate, burstFor(rate));
		}
		return budget;
	}

	private Condition compute(ConnectorBlockEntity connector, Level level) {
		waitedStorage = null;
		long now = level.getGameTime();
		if (armedSince == NEVER || armedSince > now) {
			armedSince = now;
		}
		BlockState state = connector.getBlockState();
		GridContext context = connector.gridContext();
		if (connector.transferMode() != TransferMode.EJECT || !connector.isFunctional() || context == null
			|| !(state.getBlock() instanceof ConnectorBlock) || connector.isRemoved()) {
			return Condition.OFF;
		}
		if (DockSettings.EJECT_ITEMS_PER_SECOND.get() <= 0) {
			return Condition.DISABLED;
		}
		ConnectorBlock.LinkState link = state.getValue(ConnectorBlock.LINK);
		if (link == ConnectorBlock.LinkState.LOCKED) {
			return Condition.LOCKED;
		}
		if (link == ConnectorBlock.LinkState.READY) {
			return Condition.DOCKING;
		}
		Direction port = SEBlock.facing(state);
		BlockPos front = connector.gridPos().relative(port);
		if (!context.isLoaded(front) || !context.getBlockState(front).getCollisionShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO).isEmpty()) {
			return Condition.BLOCKED;
		}
		Vec3 exit = context.toWorld(exitPoint(connector.gridPos(), port));
		if (!exitFree(level, context.ship().orElse(null), exit)) {
			return Condition.BLOCKED;
		}
		ConveyorNetwork network = context.grid().conveyorNetwork(connector.gridPos());
		ConveyorEndpoint missing = network == null ? null : network.unavailableStorage(connector);
		if (missing instanceof SEBlockEntity storage && !storage.isRemoved() && storage.isContentSaved()) {
			waitedStorage = storage;
			return Condition.STORAGE;
		}
		if (network == null || missing != null || level instanceof ServerLevel serverLevel && UnloadedParts.ofConveyors(serverLevel, context.grid())) {
			return Condition.UNLOADED;
		}
		return now - armedSince < ARM_TICKS ? Condition.ARMING : Condition.CLEAR;
	}

	/**
	 * Son et animation d'une éjection : les objets d'un même intervalle de {@value #EFFECT_INTERVAL} ticks font un seul son et un seul
	 * petit paquet (quelques sortes, quelques objets), envoyé aux seuls joueurs à portée du port, ou à portée de leur vue déportée.
	 */
	private void show(ConnectorBlockEntity connector, GridContext context, ServerLevel level, Item item, int count, long now) {
		if (shownKinds.size() < ConnectorEjectPayload.MAX_KINDS && !shownKinds.contains(item)) {
			shownKinds.add(item);
		}
		shownPieces = Math.min(ConnectorEjectPayload.MAX_PIECES, shownPieces + count);
		if (effectTick != NEVER && now >= effectTick && now - effectTick < EFFECT_INTERVAL) {
			return;
		}
		effectTick = now;
		SESound.CONNECTOR_EJECT.play(context, connector.gridPos());
		int shipId = context.ship().orElse(null) instanceof ShipEntity ship ? ship.getId() : ConnectorEjectPayload.WORLD;
		ConnectorEjectPayload payload = new ConnectorEjectPayload(shipId, connector.gridPos().immutable(), List.copyOf(shownKinds), shownPieces);
		shownKinds.clear();
		shownPieces = 0;
		Vec3 at = context.toWorld(Vec3.atCenterOf(connector.gridPos()));
		for (ServerPlayer player : level.players()) {
			if (RemoteView.nearestDistanceSqr(at, player.position(), RemoteView.viewEyeOrNull(player)) < ConnectorEjectPayload.RANGE * ConnectorEjectPayload.RANGE
				&& ServerPlayNetworking.canSend(player, ConnectorEjectPayload.TYPE)) {
				ServerPlayNetworking.send(player, payload);
			}
		}
	}
}
