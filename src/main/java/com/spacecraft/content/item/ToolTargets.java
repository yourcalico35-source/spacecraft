package com.spacecraft.content.item;

import com.spacecraft.access.AccessRules;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.construction.ConstructionService;
import com.spacecraft.grid.construction.ConstructionState;
import com.spacecraft.grid.construction.ConstructionSettings;
import com.spacecraft.grid.construction.MultiCellBlock;
import com.spacecraft.grid.staticgrid.StaticGridManager;
import com.spacecraft.network.payload.ConstructionInfoPayload;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.ShipSaves;
import com.spacecraft.ship.interact.ShipInteractionService;
import com.spacecraft.ship.interact.ShipProtection;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Serveur : cible courante des outils de construction de chaque joueur (P4_DESIGN §6.2). Le client annonce ce qu'il vise
 * ({@code ToolTargetPayload}) ; rien n'est cru sur parole : valeurs bornées, au plus une annonce traitée par tick, et à
 * chaque action la cible est revalidée (âge, niveau, portée — locale à bord, avec la pose que voyait le client —, droits
 * de construction et zone protégée). Les sessions sont oubliées à la déconnexion, à la réapparition et au changement de
 * niveau. Thread serveur.
 */
public final class ToolTargets {
	/** Coordonnées locales admises à bord, comme {@code ShipInteractionService}. */
	private static final double MAX_LOCAL_COORDINATE = 30_000.0;
	/** Marge de portée d'une action, comme {@code handleUseItemOn} (1 bloc). */
	static final double ACTION_RANGE_BUFFER = 1.0;
	/** Écart maximal du point d'impact au centre du bloc visé, par axe, comme {@code handleUseItemOn}. */
	private static final double MAX_HIT_OFFSET = 1.0000001;
	/** Durée d'une réponse des protections sur la base d'une tête demandée ({@link #approveBase}). */
	private static final int BASE_APPROVAL_TICKS = 10;

	/** Bloc visé : position monde ({@code shipId} = {@link ConstructionInfoPayload#WORLD}) ou locale d'un vaisseau. */
	public record Key(int shipId, BlockPos pos) {
	}

	/**
	 * Cible validée : contexte de grille et position de grille du bloc, point d'impact et face en repère monde (effets),
	 * vaisseau éventuel.
	 */
	public record Resolved(GridContext context, BlockPos gridPos, Key key, @Nullable ShipEntity ship, BlockPos worldPos, Vec3 worldHit,
		Direction face) {
	}

	/** État d'un joueur : cible annoncée, retours déjà affichés, autorisation (mods de protection) de la cible pour l'outil. */
	public static final class Session {
		ToolTarget target = ToolTarget.NONE;
		long targetTick = Long.MIN_VALUE;
		long lastPacketTick = Long.MIN_VALUE;
		@Nullable Object feedback;
		@Nullable Key approvedKey;
		@Nullable Object approvedTool;
		boolean approved;
		/** Accord sur la base d'une tête demandée ({@link ToolTargets#approveBase}), à côté de celui de la cible, et tick de la réponse. */
		@Nullable Key baseKey;
		boolean baseApproved;
		long baseTick;

		/** Affiche un retour seulement quand il change (message de barre d'action « une fois par changement »). */
		public boolean feedbackChanged(@Nullable Object next) {
			if (Objects.equals(feedback, next)) {
				return false;
			}
			feedback = next;
			return true;
		}

		/** Autorisation (propriétaire, mods de protection) déjà demandée pour cette cible et cet outil ? */
		public @Nullable Boolean approval(Key key, Object tool) {
			return key.equals(approvedKey) && tool == approvedTool ? approved : null;
		}

		public void approve(Key key, Object tool, boolean allowed) {
			approvedKey = key;
			approvedTool = tool;
			approved = allowed;
		}
	}

	private static final Map<UUID, Session> SESSIONS = new HashMap<>();

	private ToolTargets() {
	}

	public static Session session(ServerPlayer player) {
		return SESSIONS.computeIfAbsent(player.getUUID(), uuid -> new Session());
	}

	public static void forget(UUID player) {
		SESSIONS.remove(player);
	}

	public static void clear() {
		SESSIONS.clear();
	}

	/** Annonce du client : bornée, une par tick, puis enregistrée ; le détail de construction lui est renvoyé. */
	public static void accept(ServerPlayer player, ToolTarget target) {
		if (!isSane(player, target)) {
			return;
		}
		Session session = session(player);
		long now = player.level().getGameTime();
		if (session.lastPacketTick == now) {
			return;
		}
		session.lastPacketTick = now;
		set(player, target);
		Resolved resolved = locate(player, target);
		if (resolved != null && resolved.context().canInteract(player, resolved.gridPos())) {
			sendInfo(player, resolved);
		}
	}

	/** Enregistre la cible, datée du tick courant (aussi utilisé directement par les tests). */
	public static void set(ServerPlayer player, ToolTarget target) {
		Session session = session(player);
		// Retours « une fois par changement » : oubliés quand le bloc visé change (vaisseau, position, face), pas à chaque
		// rafraîchissement de la cible par le client (point d'impact, pose), comme le filtre d'envoi du client.
		if (!sameBlock(target, session.target)) {
			session.feedback = null;
		}
		session.target = target;
		session.targetTick = player.level().getGameTime();
	}

	/** Même bloc visé : même vaisseau (ou le monde), même position, même face ; le point d'impact et la pose ne comptent pas. */
	static boolean sameBlock(ToolTarget a, ToolTarget b) {
		return switch (a) {
			case ToolTarget.None none -> b instanceof ToolTarget.None;
			case ToolTarget.World world -> b instanceof ToolTarget.World other && world.pos().equals(other.pos()) && world.face() == other.face();
			case ToolTarget.Ship ship -> b instanceof ToolTarget.Ship other && ship.shipId() == other.shipId() && ship.local().equals(other.local())
				&& ship.face() == other.face();
		};
	}

	/**
	 * Cible validée pour une action de ce tick : pas plus vieille que {@link ConstructionSettings#toolTargetTimeoutTicks},
	 * à portée ({@code portée + 1}), droits de construction et zone protégée respectés. Null sinon.
	 */
	public static @Nullable Resolved resolve(ServerPlayer player) {
		Session session = SESSIONS.get(player.getUUID());
		if (session == null || session.target instanceof ToolTarget.None
			|| player.level().getGameTime() - session.targetTick > ConstructionSettings.toolTargetTimeoutTicks) {
			return null;
		}
		if (!player.isAlive() || player.isSpectator() || !player.mayBuild()) {
			return null;
		}
		Resolved resolved = locate(player, session.target);
		if (resolved == null || !(player.level() instanceof ServerLevel level) || !level.mayInteract(player, resolved.worldPos())) {
			return null;
		}
		if (resolved.ship() == null) {
			BlockPos pos = resolved.gridPos();
			if (!player.isWithinBlockInteractionRange(pos, ACTION_RANGE_BUFFER) || player.blockActionRestricted(level, pos, player.gameMode())) {
				return null;
			}
		} else if (session.target instanceof ToolTarget.Ship ship
			&& !ShipInteractionService.isWithinReach(player, resolved.ship(), ship.local(), ship.poseTick())) {
			return null;
		}
		return resolved;
	}

	/** Contexte et positions d'une cible, sans contrôle de portée ni de droits. */
	static @Nullable Resolved locate(ServerPlayer player, ToolTarget target) {
		if (!(player.level() instanceof ServerLevel level)) {
			return null;
		}
		return switch (target) {
			case ToolTarget.None none -> null;
			case ToolTarget.World world -> level.isLoaded(world.pos())
				? new Resolved(StaticGridManager.get(level).contextAt(world.pos()), world.pos(), new Key(ConstructionInfoPayload.WORLD, world.pos()),
				null, world.pos(), world.hit(), world.face())
				: null;
			case ToolTarget.Ship ship -> {
				ShipEntity entity = ShipManager.get(level).byId(ship.shipId());
				GridContext context = entity == null || entity.isRemoved() || entity.isUnreadable() ? null : entity.gridContext();
				if (context == null) {
					yield null;
				}
				Vec3 worldHit = entity.getTransform().toWorld(ship.localHit());
				BlockPos worldPos = BlockPos.containing(entity.getTransform().toWorld(Vec3.atCenterOf(ship.local())));
				Direction face = Direction.getApproximateNearest(entity.getTransform().toWorldDir(ship.face().getUnitVec3()));
				yield new Resolved(context, ship.local(), new Key(entity.getId(), ship.local()), entity, worldPos, worldHit, face);
			}
		};
	}

	/**
	 * Cible ramenée à la case réellement modifiée {@code cell} (même grille) : protections et droits se vérifient sur elle. Sert
	 * à la moitié haute d'une porte de 2 blocs (la soudure et le meulage portent sur la moitié basse, {@link #toOwner}) et à la
	 * case à poser d'une projection. Null si le joueur n'a pas le droit d'agir sur cette case du monde (mode aventure). Le point
	 * d'impact et la face restent ceux de la case visée ; l'état de construction s'envoie toujours pour la case visée.
	 */
	public static @Nullable Resolved retarget(ServerPlayer player, Resolved target, BlockPos cell) {
		if (cell.equals(target.gridPos())) {
			return target;
		}
		ShipEntity ship = target.ship();
		BlockPos worldPos = ship == null ? cell.immutable() : BlockPos.containing(ship.getTransform().toWorld(Vec3.atCenterOf(cell)));
		if (ship == null && player.blockActionRestricted(target.context().level(), worldPos, player.gameMode())) {
			return null;
		}
		return new Resolved(target.context(), cell.immutable(), new Key(target.key().shipId(), cell.immutable()), ship, worldPos, target.worldHit(),
			target.face());
	}

	/** Cible ramenée à la case qui porte l'entrée de construction du bloc visé ({@link MultiCellBlock#owner}), voir {@link #retarget}. */
	public static @Nullable Resolved toOwner(ServerPlayer player, Resolved target) {
		return retarget(player, target, MultiCellBlock.owner(target.context(), target.gridPos()));
	}

	/** Le joueur vient de souder, de poser ou de meuler cette cible : à bord, le vaisseau sera écrit à son départ ({@link ShipSaves#touchedBy}). */
	public static void worked(ServerPlayer player, Resolved target) {
		if (target.ship() != null) {
			ShipSaves.touchedBy(player, target.ship());
		}
	}

	/** Envoie au joueur l'état de construction du bloc visé (rien pour un bloc non constructible). */
	public static void sendInfo(ServerPlayer player, Resolved resolved) {
		ConstructionState state = ConstructionService.read(resolved.context(), resolved.gridPos());
		if (state != null && ServerPlayNetworking.canSend(player, ConstructionInfoPayload.TYPE)) {
			ServerPlayNetworking.send(player, new ConstructionInfoPayload(resolved.key().shipId(), resolved.key().pos(), state.mounted(),
				state.integrity()));
		}
	}

	/**
	 * Valeurs finies et bornées (coordonnées locales comme {@code ShipInteractionService}, positions dans le niveau) ; point
	 * d'impact à moins d'un bloc du centre du bloc visé sur chaque axe, comme vanilla ({@code handleUseItemOn}) : la
	 * foreuse creuse autour de ce point, il ne peut pas être annoncé ailleurs.
	 */
	static boolean isSane(ServerPlayer player, ToolTarget target) {
		return switch (target) {
			case ToolTarget.None none -> true;
			case ToolTarget.World world -> world.hit().isFinite() && player.level().isInValidBounds(world.pos())
				&& hitInsideBlock(world.hit(), world.pos());
			case ToolTarget.Ship ship -> ship.localHit().isFinite() && Double.isFinite(ship.poseTick())
				&& Math.abs(ship.local().getX()) <= MAX_LOCAL_COORDINATE && Math.abs(ship.local().getY()) <= MAX_LOCAL_COORDINATE
				&& Math.abs(ship.local().getZ()) <= MAX_LOCAL_COORDINATE && hitInsideBlock(ship.localHit(), ship.local());
		};
	}

	/** Point d'impact dans le bloc élargi d'une marge infime, sur chaque axe (règle vanilla). */
	static boolean hitInsideBlock(Vec3 hit, BlockPos pos) {
		Vec3 offset = hit.subtract(Vec3.atCenterOf(pos));
		return Math.abs(offset.x) < MAX_HIT_OFFSET && Math.abs(offset.y) < MAX_HIT_OFFSET && Math.abs(offset.z) < MAX_HIT_OFFSET;
	}

	// --- Protections -------------------------------------------------------------------------------------

	/**
	 * Démontage de la cible (meuleuse) autorisé ? Le bloc d'un autre se démonte aussi, vaisseau protégé compris
	 * (docs/OWNERSHIP.md : casser oui, fouiller non ; règle {@code spacecraft:break_others_property} fausse : équipage seulement,
	 * {@link AccessRules#mayBreakShip}) ; à bord, le mode aventure est respecté à la position monde du bloc (dans le
	 * monde, {@link #resolve} l'a déjà vérifié) ; partout : {@code PlayerBlockBreakEvents.BEFORE} à la position monde du bloc
	 * (case du monde qui contient le centre d'un bloc de vaisseau), un refus émet {@code CANCELED}. Demandé une fois par
	 * cible et par outil, la réponse est mémorisée.
	 */
	public static boolean approveBreak(ServerPlayer player, Resolved target, BlockState state, @Nullable BlockEntity blockEntity, Object tool) {
		Session session = session(player);
		Boolean known = session.approval(target.key(), tool);
		if (known != null) {
			return known;
		}
		ServerLevel level = (ServerLevel) target.context().level();
		boolean allowed = (target.ship() == null
				|| !player.blockActionRestricted(level, target.worldPos(), player.gameMode()) && AccessRules.checkBreakShip(player, target.ship()))
			&& ShipProtection.allowBreakAt(player, level, target.worldPos(), state, blockEntity);
		session.approve(target.key(), tool, allowed);
		return allowed;
	}

	/**
	 * Travail sur la cible qui la modifie sans la casser (soudure, réparation) autorisé ? {@code UseBlockCallback} à la
	 * position monde du bloc (point d'impact et face en repère monde), comme un clic droit vanilla : seule une réponse
	 * {@code PASS} laisse faire. Demandé une fois par cible et par outil.
	 */
	public static boolean approveUse(ServerPlayer player, Resolved target, InteractionHand hand, Object tool) {
		Session session = session(player);
		Boolean known = session.approval(target.key(), tool);
		if (known != null) {
			return known;
		}
		boolean allowed = ShipProtection.allowUseAt(player, target.context().level(), hand,
			new BlockHitResult(target.worldHit(), target.face(), target.worldPos(), false));
		session.approve(target.key(), tool, allowed);
		return allowed;
	}

	/**
	 * Accord des protections sur la base {@code cell} d'une tête demandée, dans la grille de la cible : elle est modifiée, mais n'est pas la case
	 * visée, qui a son propre accord ({@link #approveUse}). Réponse gardée {@value #BASE_APPROVAL_TICKS} ticks, refus compris.
	 */
	public static boolean approveBase(ServerPlayer player, Resolved target, BlockPos cell, InteractionHand hand) {
		Session session = session(player);
		Key key = new Key(target.key().shipId(), cell);
		long now = player.level().getGameTime();
		if (!key.equals(session.baseKey) || now < session.baseTick || now - session.baseTick >= BASE_APPROVAL_TICKS) {
			session.baseApproved = ShipProtection.allowUseOnCell(player, target.context(), cell, hand);
			session.baseKey = key;
			session.baseTick = now;
		}
		return session.baseApproved;
	}
}
