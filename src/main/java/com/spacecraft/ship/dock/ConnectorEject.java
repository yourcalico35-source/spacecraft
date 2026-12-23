package com.spacecraft.ship.dock;

import com.spacecraft.combat.WeaponGeometry;
import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.block.ship.ConnectorBlock;
import com.spacecraft.content.blockentity.ship.ConnectorBlockEntity;
import com.spacecraft.content.blockentity.ship.ConnectorBlockEntity.TransferMode;
import com.spacecraft.grid.GridContext;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.attach.ShipLocalCollider;
import com.spacecraft.ship.physics.ShipPhysics;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Connecteur en mode Éjecter (P8_DESIGN §5.7 bis) : puits de dernier recours de son réseau de convoyeurs. Il jette par son port ce
 * que le réseau lui pousse quand les cargos sont pleins (le réseau passe toujours les cargos d'abord) et ne tire jamais rien
 * lui-même. État transitoire d'un connecteur (jamais sauvegardé), thread du serveur.
 *
 * <p>Conditions, calculées une fois par tick (la place lue par {@code simulatePush} et la poussée du même tick sont donc égales) :
 * mode Éjecter, connecteur fonctionnel, éjection permise par le serveur ({@link DockSettings#EJECT_ITEMS_PER_SECOND} &gt; 0), ni
 * verrouillé ni prêt face à un autre connecteur, port dégagé (cellule de la grille devant le port sans collision, point de sortie
 * chargé, libre dans le monde et hors de la coque de tout autre vaisseau), moins de {@value #CROWD_LIMIT} de <em>ses</em> objets en
 * vie et moins de {@value #CROWD_LIMIT} objets au sol autour du point de sortie. Débit : {@link EjectBudget} (réglage serveur, 64 par
 * seconde par défaut ; réserve d'une demi-seconde).
 *
 * <p>Les objets sortent à {@value #EXIT_DISTANCE} bloc du centre, avec la vitesse du point de sortie (vaisseau en mouvement) plus
 * {@value #EXIT_SPEED} bloc par tick vers l'avant ; une même sorte jetée pendant le même tick complète l'entité déjà créée.
 * Ramassage après {@value #PICKUP_DELAY} ticks. Chaque objet porte l'heure de jeu de son éjection ({@link #STAMP_PREFIX}) : il
 * n'est jamais embarqué par un vaisseau pendant {@value #PROTECTION_TICKS} ticks ({@link #freshlyEjected}, sinon le vaisseau qui
 * vient de le jeter l'emporterait) et disparaît {@value #LIFETIME_TICKS} ticks après son éjection ({@link #expired}, au lieu des
 * 5 minutes vanilla), sauf s'il a été ramassé avant.
 */
public final class ConnectorEject {
	/** Débit par défaut (objets par seconde) : défaut du réglage {@link DockSettings#EJECT_ITEMS_PER_SECOND}. */
	public static final double ITEMS_PER_SECOND = 64.0;
	/** Réserve au débit par défaut ({@link #burstFor}). */
	public static final double BURST = 32.0;
	/**
	 * Plafond : au-delà de tant d'entités d'objets <em>de ce connecteur</em> encore en vie, ou de tant d'entités d'objets autour du
	 * point de sortie, le connecteur attend (« Trop d'objets »). Vérifié au début de chaque tick, pour que la place lue par
	 * {@code simulatePush} reste celle de la poussée : le tick qui atteint le plafond peut le dépasser d'autant d'entités que de
	 * sortes jetées pendant ce tick (au plus la réserve), puis plus rien ne sort avant que ses objets disparaissent ou soient ramassés.
	 */
	public static final int CROWD_LIMIT = 24;
	public static final double CROWD_RADIUS = 3.0;
	public static final double EXIT_DISTANCE = 0.75;
	/** Vitesse de sortie (bloc par tick) le long du port. */
	public static final double EXIT_SPEED = 0.2;
	/** Dispersion (bloc par tick) de la vitesse de sortie, sur chaque axe. */
	public static final double SPREAD = 0.03;
	public static final int PICKUP_DELAY = 20;
	/** Durée (ticks) pendant laquelle un objet éjecté n'est pas embarqué par un vaisseau. */
	public static final int PROTECTION_TICKS = 100;
	/** Durée de vie (ticks) d'un objet éjecté : 60 s. */
	public static final int LIFETIME_TICKS = 1_200;
	public static final int SOUND_INTERVAL = 10;
	/** Objets jetés depuis moins de tant de ticks : « Éjection en cours ». */
	public static final int RECENT_TICKS = 40;
	/** Tag des entités d'objets éjectées. */
	public static final String TAG = "spacecraft_ejected";
	/** Préfixe du tag horodaté : {@code spacecraft_ejected_at:<heure de jeu de l'éjection>}. */
	public static final String STAMP_PREFIX = TAG + "_at:";
	private static final double ITEM_HALF_HEIGHT = 0.125;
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
		/** Trop d'objets : les siens encore en vie, ou au sol autour du point de sortie. */
		CROWDED
	}

	private EjectBudget budget = new EjectBudget(ITEMS_PER_SECOND, BURST);
	private int budgetRate = (int) ITEMS_PER_SECOND;
	private long conditionTick = NEVER;
	/** Débit réglé lors du calcul des conditions : un réglage changé les refait sans attendre le tick suivant. */
	private int conditionRate = Integer.MIN_VALUE;
	private Condition condition = Condition.OFF;
	/** Entités créées pendant le tick {@link #freshTick}, complétées par les objets de même sorte du même tick. */
	private final List<ItemEntity> fresh = new ArrayList<>();
	/** Entités créées par ce connecteur et pas encore retirées (ramassées, fusionnées, disparues, déchargées). */
	private final List<ItemEntity> owned = new ArrayList<>();
	private long freshTick = NEVER;
	private long ejectedTick = NEVER;
	private long soundTick = NEVER;

	/** Réserve d'un débit : une demi-seconde, au moins un objet. */
	public static double burstFor(int perSecond) {
		return Math.max(1.0, perSecond / 2.0);
	}

	/** Les conditions du tick sont à recalculer (mode changé). */
	public void invalidate() {
		conditionTick = NEVER;
		prune();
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

	/** Port dégagé mais réserve de débit épuisée pour l'instant ({@code ConveyorSink#conveyorSinkThrottled}). */
	public boolean throttled(ConnectorBlockEntity connector) {
		return condition(connector) == Condition.CLEAR && budget().available(connector.getLevel().getGameTime()) <= 0;
	}

	/**
	 * Éjecte au plus {@code min(room, count)} objets de {@code stack} et rend le reste ({@code ConveyorSink#acceptFromConveyor}). Une
	 * entité refusée par le niveau n'est ni comptée ni prise sur la réserve : ses objets sont rendus.
	 */
	public ItemStack accept(ConnectorBlockEntity connector, ItemStack stack) {
		int count = Math.min(room(connector), stack.getCount());
		GridContext context = connector.gridContext();
		Level level = connector.getLevel();
		if (count <= 0 || context == null || level == null) {
			return stack.copy();
		}
		long now = level.getGameTime();
		int placed = spawn(connector, context, level, stack.copyWithCount(count), now);
		if (placed <= 0) {
			return stack.copy();
		}
		budget().consume(placed, now);
		ejectedTick = now;
		if (soundTick == NEVER || now < soundTick || now - soundTick >= SOUND_INTERVAL) {
			soundTick = now;
			context.playSound(connector.gridPos(), SoundEvents.DISPENSER_LAUNCH, 0.25F, 1.3F + level.getRandom().nextFloat() * 0.2F);
		}
		return stack.copyWithCount(stack.getCount() - placed);
	}

	/** Des objets sont-ils sortis depuis moins de {@value #RECENT_TICKS} ticks ? */
	public boolean ejectedRecently(long gameTime) {
		return ejectedTick != NEVER && gameTime >= ejectedTick && gameTime - ejectedTick <= RECENT_TICKS;
	}

	/** Entités de ce connecteur encore en vie (tests, plafond). */
	public int ownedAlive() {
		prune();
		return owned.size();
	}

	/** Règle pure : un objet éjecté reste protégé tant que moins de {@value #PROTECTION_TICKS} ticks ont passé depuis l'éjection. */
	public static boolean freshlyEjected(boolean tagged, long elapsedTicks) {
		return tagged && elapsedTicks >= 0 && elapsedTicks < PROTECTION_TICKS;
	}

	/** L'entité est-elle un objet tout juste éjecté par un connecteur (heure de jeu de son étiquette, pas son âge) ? */
	public static boolean freshlyEjected(Entity entity) {
		if (!(entity instanceof ItemEntity item)) {
			return false;
		}
		long stamp = ejectedAt(item);
		return stamp != NEVER && freshlyEjected(true, item.level().getGameTime() - stamp);
	}

	/**
	 * L'objet éjecté a-t-il fait son temps ({@value #LIFETIME_TICKS} ticks depuis l'éjection, ou heure de jeu qui a reculé) ? Faux
	 * pour un objet qui n'a pas été éjecté.
	 */
	public static boolean expired(ItemEntity item, long gameTime) {
		long stamp = ejectedAt(item);
		return stamp != NEVER && (gameTime < stamp || gameTime - stamp >= LIFETIME_TICKS);
	}

	/** Heure de jeu de l'éjection lue dans l'étiquette horodatée, ou {@link Long#MIN_VALUE} (pas éjecté, étiquette illisible). */
	public static long ejectedAt(ItemEntity item) {
		if (item.entityTags().isEmpty()) {
			return NEVER;
		}
		for (String tag : item.entityTags()) {
			if (tag.startsWith(STAMP_PREFIX)) {
				try {
					return Long.parseLong(tag.substring(STAMP_PREFIX.length()));
				} catch (NumberFormatException ignored) {
					return NEVER;
				}
			}
		}
		return NEVER;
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

	private void prune() {
		owned.removeIf(Entity::isRemoved);
	}

	private Condition compute(ConnectorBlockEntity connector, Level level) {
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
		prune();
		if (owned.size() >= CROWD_LIMIT) {
			return Condition.CROWDED;
		}
		double size = 2.0 * CROWD_RADIUS;
		if (level.getEntitiesOfClass(ItemEntity.class, AABB.ofSize(exit, size, size, size), Entity::isAlive).size() >= CROWD_LIMIT) {
			return Condition.CROWDED;
		}
		return Condition.CLEAR;
	}

	/** Crée les entités (fusion d'abord dans celles du tick) ; rend le nombre d'objets effectivement sortis. */
	private int spawn(ConnectorBlockEntity connector, GridContext context, Level level, ItemStack stack, long now) {
		if (freshTick != now) {
			fresh.clear();
			freshTick = now;
		}
		ItemStack rest = stack;
		for (ItemEntity entity : fresh) {
			if (rest.isEmpty()) {
				break;
			}
			ItemStack held = entity.getItem();
			if (entity.isRemoved() || !ItemStack.isSameItemSameComponents(held, rest)) {
				continue;
			}
			int added = Math.min(rest.getCount(), held.getMaxStackSize() - held.getCount());
			if (added > 0) {
				entity.setItem(held.copyWithCount(held.getCount() + added));
				rest = rest.copyWithCount(rest.getCount() - added);
			}
		}
		if (rest.isEmpty()) {
			return stack.getCount();
		}
		Direction port = SEBlock.facing(connector.getBlockState());
		Vec3 gridPoint = exitPoint(connector.gridPos(), port);
		Vec3 world = context.toWorld(gridPoint);
		Vec3 forward = context.toWorldDir(port.getUnitVec3()).scale(EXIT_SPEED);
		Vec3 carried = WeaponGeometry.pointVelocity(context, gridPoint).scale(ShipPhysics.TICK_SECONDS);
		RandomSource random = level.getRandom();
		while (!rest.isEmpty()) {
			int part = Math.min(rest.getCount(), rest.getMaxStackSize());
			Vec3 velocity = carried.add(forward).add(random.triangle(0.0, SPREAD), random.triangle(0.0, SPREAD), random.triangle(0.0, SPREAD));
			ItemEntity entity = new ItemEntity(level, world.x, world.y - ITEM_HALF_HEIGHT, world.z, rest.copyWithCount(part), velocity.x,
				velocity.y, velocity.z);
			entity.setPickUpDelay(PICKUP_DELAY);
			entity.addTag(TAG);
			entity.addTag(STAMP_PREFIX + now);
			if (!level.addFreshEntity(entity)) {
				// Refusée par le niveau : ces objets restent au réseau.
				break;
			}
			fresh.add(entity);
			owned.add(entity);
			rest = rest.copyWithCount(rest.getCount() - part);
		}
		return stack.getCount() - rest.getCount();
	}
}
