package com.spacecraft.logic.terminal;

import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.content.blockentity.ship.ThrusterBlockEntity;
import com.spacecraft.content.item.ToolTarget;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.staticgrid.StaticGrid;
import com.spacecraft.grid.staticgrid.StaticGridManager;
import com.spacecraft.logic.ActionArg;
import com.spacecraft.logic.ActionDef;
import com.spacecraft.logic.ActionService;
import com.spacecraft.logic.ActionSlot;
import com.spacecraft.logic.ActionTarget;
import com.spacecraft.logic.Agent;
import com.spacecraft.logic.ArgType;
import com.spacecraft.logic.BlockActions;
import com.spacecraft.logic.CommonFields;
import com.spacecraft.logic.Construct;
import com.spacecraft.logic.ConstructResolver;
import com.spacecraft.logic.GridIndexes;
import com.spacecraft.logic.GridKey;
import com.spacecraft.logic.LogicPermissions;
import com.spacecraft.logic.LogicSettings;
import com.spacecraft.logic.RateLimits;
import com.spacecraft.logic.TargetRights;
import com.spacecraft.logic.config.BlockConfigService;
import com.spacecraft.network.payload.TerminalActionPayload;
import com.spacecraft.network.payload.TerminalEditPayload;
import com.spacecraft.network.payload.TerminalGroupsPayload;
import com.spacecraft.network.payload.TerminalOpenPayload;
import com.spacecraft.network.payload.TerminalPowerPayload;
import com.spacecraft.remote.RemoteBodyGuard;
import com.spacecraft.seat.SeatSession;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import it.unimi.dsi.fastutil.longs.LongLinkedOpenHashSet;
import java.util.ArrayList;
import java.util.List;
import java.util.OptionalInt;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.MenuProvider;
import net.minecraft.world.SimpleMenuProvider;
import org.jspecify.annotations.Nullable;

/**
 * Terminal de grille (P9_DESIGN §6.8), côté serveur.
 * <ul>
 *   <li>Ouverture ({@link TerminalOpenPayload}, touche K, 2 par seconde) : sur le bloc de grille visé (monde ou vaisseau),
 *       à portée, ou sur la grille du siège de commande occupé (vaisseau ou grille du monde) ; droit de configurer exigé
 *       (comme l'écran générique) ;</li>
 *   <li>modifications ({@link TerminalEditPayload}) : menu de ce numéro ouvert et valide, débit
 *       ({@link LogicSettings#configPerSecond} par seconde), bloc dans la construction, droit de commander ce bloc
 *       ({@code LogicPermissions#mayCommand} : protections à sa position et propriété — un connecteur verrouillé ou une armure
 *       collée à la base d'un autre ne donne aucun droit sur ses blocs, revue finale B1), chaînes filtrées ; la liste ne
 *       montre que ces blocs ({@link ConstructView}) ;</li>
 *   <li>lot de groupes ({@link TerminalGroupsPayload}, 2026-12-21) : un groupe ajouté à plusieurs blocs choisis, ou retiré
 *       d'eux. Mêmes contrôles, dans le même ordre, et même débit : un jeton pour tout le lot. La construction est résolue
 *       une fois, les droits du joueur aussi ({@link TargetRights}, la règle de {@code LogicPermissions#mayCommand}), et l'index
 *       des groupes de chaque grille touchée est oublié une fois, après le lot ({@link GridIndexes#invalidateGridsOf}) ; un bloc
 *       absent, interdit ou déjà dans {@link CommonFields#MAX_GROUPS} groupes est passé sans arrêter le lot, et sans message
 *       (comme une modification simple refusée) ;</li>
 *   <li>limite de puissance de propulseurs ({@link TerminalPowerPayload}) : la même valeur pour tous, ou un écart ajouté à celle de
 *       chacun. Mêmes contrôles et même débit que le lot de groupes ; un bloc qui n'est pas un propulseur est refusé ;</li>
 *   <li>action de plusieurs blocs ({@link TerminalActionPayload}, 2026-12-25) : tout allumer, tout éteindre, ou une action sans argument.
 *       Mêmes contrôles et même débit que le lot de groupes ; un bloc qui ne la déclare pas est passé, et l'exécution a les plafonds d'une
 *       action de groupe ({@link ActionService#performBlocks}) ;</li>
 *   <li>« Configurer… » ouvre l'écran du bloc sans contrôle de portée (le terminal fait foi, {@link RemoteAccess}) : son
 *       menu s'il en a un (bloc fonctionnel), sinon l'écran générique. {@code useInGrid} n'est pas appelé, contrairement à la
 *       conception : il assoirait le joueur à un poste distant ou basculerait une porte. Depuis une ancre distante (session de
 *       commande à distance, revue du lot 2, B-1) : l'écran générique seulement, jamais un menu qui porte un inventaire.</li>
 * </ul>
 * Thread du serveur.
 */
public final class TerminalService {
	/** Résultat d'une modification reçue (tests). */
	public enum Outcome {
		NO_MENU, RATE_LIMITED, MISSING, DENIED, REFUSED, UNCHANGED, CHANGED
	}

	/**
	 * Résultat d'un lot de groupes, de limites de puissance ou d'actions reçu (tests). {@code outcome} : {@link Outcome#NO_MENU},
	 * {@link Outcome#RATE_LIMITED} ou {@link Outcome#REFUSED} (nom vide après filtrage, valeur hors bornes, aucun bloc) pour un lot
	 * écarté en entier, tous les comptes à zéro ; sinon {@link Outcome#CHANGED} si au moins un bloc a changé,
	 * {@link Outcome#UNCHANGED} si aucun. Comptes par bloc demandé :
	 * {@code changed} (groupe ajouté ou retiré, limite changée, action exécutée ou mise en file), {@code unchanged} (déjà dans le groupe,
	 * déjà hors de lui, déjà à cette limite, action sans effet), {@code missing} (hors de la construction), {@code denied} (pas le droit de
	 * le commander), {@code refused} (ajout refusé : le bloc est déjà dans {@link CommonFields#MAX_GROUPS} groupes ; limite : pas un
	 * propulseur ; action : pas déclarée, refusée par le bloc, ou plafond du tick atteint).
	 */
	public record BatchResult(Outcome outcome, int changed, int unchanged, int missing, int denied, int refused) {
		/** Lot écarté en entier. */
		private static BatchResult rejected(Outcome outcome) {
			return new BatchResult(outcome, 0, 0, 0, 0, 0);
		}
	}

	/** Ouvertures du terminal par seconde et par joueur. */
	public static final int OPEN_PER_SECOND = 2;
	/**
	 * Unique message d'échec de l'ouverture (audit de sécurité du 2026-12-05, 1.B2) : pas de grille, trop loin, bloc ou vaisseau
	 * absent. Des messages différents faisaient du terminal une sonde (où sont les grilles d'autrui, quelle forme a un vaisseau).
	 */
	public static final String UNAVAILABLE = "message.spacecraft.terminal.no_grid";
	/** Blocs d'un lot d'actions non traités : plafond atteint (marche/arrêt, autre action), ou refus des blocs. */
	public static final String BATCH_AGAIN = "message.spacecraft.terminal.batch.again";
	public static final String BATCH_REST = "message.spacecraft.terminal.batch.rest";
	public static final String BATCH_REFUSED = "message.spacecraft.terminal.batch.refused";
	/** Marge de portée (blocs) au-delà de la portée d'interaction, celle des contextes de grille ({@code canInteract}). */
	private static final double REACH_BUFFER = 4.0;

	private TerminalService() {
	}

	public static void initialize() {
		ServerPlayNetworking.registerGlobalReceiver(TerminalOpenPayload.TYPE, (payload, context) -> open(context.player(), payload.target()));
		ServerPlayNetworking.registerGlobalReceiver(TerminalEditPayload.TYPE, (payload, context) -> onEdit(context.player(), payload));
		ServerPlayNetworking.registerGlobalReceiver(TerminalGroupsPayload.TYPE, (payload, context) -> onGroups(context.player(), payload));
		ServerPlayNetworking.registerGlobalReceiver(TerminalPowerPayload.TYPE, (payload, context) -> onPower(context.player(), payload));
		ServerPlayNetworking.registerGlobalReceiver(TerminalActionPayload.TYPE, (payload, context) -> onAction(context.player(), payload));
	}

	// --- Ouverture -------------------------------------------------------------------------------------------

	/** Ouvre le terminal sur la cible (rien : le vaisseau du poste occupé) ; vrai si le menu est ouvert. */
	public static boolean open(ServerPlayer player, ToolTarget target) {
		if (!player.isAlive() || player.isSpectator() || !(player.level() instanceof ServerLevel level)) {
			return false;
		}
		if (!RateLimits.tryConsume(player, RateLimits.Channel.TERMINAL_OPEN, OPEN_PER_SECOND)) {
			return false;
		}
		// Portée d'abord, puis la grille ; tous les échecs donnent le même message (1.B2).
		TerminalAnchor anchor = anchorFor(player, level, target);
		GridContext context = anchor == null ? null : anchor.resolve(level);
		if (context == null || !anchor.isValid(player)) {
			player.sendOverlayMessage(Component.translatable(UNAVAILABLE));
			return false;
		}
		if (!LogicPermissions.checkConfigure(player, context, anchor.pos())) {
			return false;
		}
		Component title = Component.translatable("gui.spacecraft.terminal.title");
		OptionalInt opened = player.openMenu(new SimpleMenuProvider((containerId, inventory, opener) ->
			new GridTerminalMenu(containerId, inventory, anchor), title));
		return opened.isPresent();
	}

	/**
	 * Ancre de la cible, ou null. La portée est vérifiée avant toute lecture (chargement du chunk, grille, bloc du vaisseau) : hors
	 * de portée, rien ne distingue une case vide d'une grille (1.B2). Pendant une session distante, seul le terminal du drone
	 * ({@code None} : poste commandé) s'ouvre ; une cible visée par le corps, jamais (revue du lot 3, M-e).
	 */
	private static @Nullable TerminalAnchor anchorFor(ServerPlayer player, ServerLevel level, ToolTarget target) {
		return switch (target) {
			case ToolTarget.None none -> {
				// Assis à un siège de commande (vaisseau ou grille du monde) : sa grille, et l'onglet de sa barre d'outils.
				// Poste commandé à distance : ancre distante (pas d'inventaire, revue du lot 2, B-1).
				SeatSession session = SeatSession.of(player);
				yield session == null ? null : new TerminalAnchor(session.gridKey(), session.seat(), true, session.remote());
			}
			case ToolTarget.World world -> {
				// Corps d'un pilote distant (revue du lot 3, M-e) : aucun terminal ni inventaire de ses alentours pendant la session.
				if (RemoteBodyGuard.frozen(player) || !player.isWithinBlockInteractionRange(world.pos(), REACH_BUFFER) || !level.isLoaded(world.pos())) {
					yield null;
				}
				StaticGrid grid = StaticGridManager.get(level).gridAt(world.pos());
				yield grid == null ? null : new TerminalAnchor(new GridKey.World(level.dimension(), world.pos()), world.pos(), false);
			}
			case ToolTarget.Ship ship -> {
				ShipEntity entity = RemoteBodyGuard.frozen(player) ? null : ShipManager.get(level).byId(ship.shipId());
				if (entity == null || entity.isRemoved() || !entity.isWithinInteractionRange(player, ship.local(), REACH_BUFFER)
					|| entity.isUnreadable() || entity.getBlockState(ship.local()).isAir()) {
					yield null;
				}
				yield new TerminalAnchor(new GridKey.Ship(entity.getUUID()), ship.local(), false);
			}
		};
	}

	// --- Modifications ---------------------------------------------------------------------------------------

	/** Modification reçue d'un client (public pour les GameTests, qui simulent le paquet). */
	public static Outcome onEdit(ServerPlayer player, TerminalEditPayload payload) {
		if (!(player.containerMenu instanceof GridTerminalMenu menu) || menu.containerId != payload.containerId() || !menu.stillValid(player)) {
			return Outcome.NO_MENU;
		}
		GridContext source = menu.source();
		if (source == null) {
			return Outcome.NO_MENU;
		}
		if (!RateLimits.tryConsume(player, RateLimits.Channel.TERMINAL_EDIT, LogicSettings.configPerSecond)) {
			return Outcome.RATE_LIMITED;
		}
		Construct.Located located = ConstructResolver.resolve(source).find(payload.blockId());
		if (located == null) {
			return Outcome.MISSING;
		}
		SEBlockEntity blockEntity = located.blockEntity();
		// Revue finale (B1) : le joueur doit pouvoir commander ce bloc (protections à sa position et propriété), sur la grille de
		// l'ancre comme sur une grille reliée ; un bloc d'un tiers n'est ni listé ni modifiable.
		if (!(player.level() instanceof ServerLevel level) || !LogicPermissions.mayCommand(new Agent.PlayerAgent(player), level, located.context(), blockEntity)) {
			return Outcome.DENIED;
		}
		Outcome outcome = apply(player, menu, source, located, payload.op(), payload.arg());
		if (outcome == Outcome.CHANGED) {
			menu.view().refreshSoon();
		}
		return outcome;
	}

	/**
	 * Lot de groupes reçu d'un client (public pour les GameTests, qui simulent le paquet) : le groupe est ajouté à chaque bloc
	 * demandé, ou retiré de chacun. Mêmes contrôles que {@link #onEdit}, dans le même ordre, sur le même débit : un jeton pour
	 * le lot. La construction et les droits du joueur sont résolus une fois. Les blocs changent sans oublier l'index de leur
	 * grille ({@link SEBlockEntity#changeGroupInBatch}) : il l'est une fois par grille touchée, après la boucle
	 * ({@link GridIndexes#invalidateGridsOf}), au lieu d'un parcours de tous les index en cache à chaque bloc changé (jusqu'à
	 * {@value TerminalGroupsPayload#MAX_BLOCKS} par lot). Un identifiant en double dans le lot change son bloc une fois, puis le
	 * trouve inchangé.
	 */
	public static BatchResult onGroups(ServerPlayer player, TerminalGroupsPayload payload) {
		if (!(player.containerMenu instanceof GridTerminalMenu menu) || menu.containerId != payload.containerId() || !menu.stillValid(player)) {
			return BatchResult.rejected(Outcome.NO_MENU);
		}
		GridContext source = menu.source();
		if (source == null) {
			return BatchResult.rejected(Outcome.NO_MENU);
		}
		if (!RateLimits.tryConsume(player, RateLimits.Channel.TERMINAL_EDIT, LogicSettings.configPerSecond)) {
			return BatchResult.rejected(Outcome.RATE_LIMITED);
		}
		// Nom filtré une fois : c'est lui que les blocs portent (pas la chaîne reçue).
		String group = CommonFields.sanitizeGroup(payload.group());
		if (group.isEmpty() || payload.blockIds().isEmpty()) {
			return BatchResult.rejected(Outcome.REFUSED);
		}
		Construct construct = ConstructResolver.resolve(source);
		// Un instantané de droits pour le lot, comme pour la liste (ConstructView) : même règle que LogicPermissions#mayCommand
		// (protections à la position du bloc et propriété), réponses gardées par vaisseau, par propriétaire et par position.
		TargetRights rights = new TargetRights(new Agent.PlayerAgent(player), player.level());
		List<SEBlockEntity> changedBlocks = new ArrayList<>();
		int unchanged = 0;
		int missing = 0;
		int denied = 0;
		int refused = 0;
		for (long blockId : payload.blockIds()) {
			Construct.Located located = construct.find(blockId);
			if (located == null) {
				missing++;
				continue;
			}
			SEBlockEntity blockEntity = located.blockEntity();
			if (!rights.allows(located.context(), blockEntity)) {
				denied++;
			} else if (payload.add() && blockEntity.inGroup(group)) {
				// Déjà dedans, ou identifiant en double dans le lot (sa première occurrence l'y a mis).
				unchanged++;
			} else if (blockEntity.changeGroupInBatch(group, payload.add())) {
				changedBlocks.add(blockEntity);
			} else if (payload.add()) {
				refused++;
			} else {
				unchanged++;
			}
		}
		int changed = changedBlocks.size();
		if (changed > 0) {
			// Index des groupes : oublié une fois par grille touchée, pas par un parcours des index en cache à chaque bloc changé.
			GridIndexes.invalidateGridsOf(changedBlocks);
			menu.view().refreshSoon();
		}
		return new BatchResult(changed > 0 ? Outcome.CHANGED : Outcome.UNCHANGED, changed, unchanged, missing, denied, refused);
	}

	/**
	 * Limite de puissance reçue d'un client pour les propulseurs choisis (public pour les GameTests, qui simulent le paquet) : la même
	 * valeur pour tous, ou un écart ajouté à celle de chacun, lue ici et non dans la vue du client. Mêmes contrôles que
	 * {@link #onGroups}, dans le même ordre, sur le même débit : un jeton pour le lot. Un identifiant en double compte une fois : un
	 * écart ne s'ajoute pas deux fois au même propulseur.
	 */
	public static BatchResult onPower(ServerPlayer player, TerminalPowerPayload payload) {
		if (!(player.containerMenu instanceof GridTerminalMenu menu) || menu.containerId != payload.containerId() || !menu.stillValid(player)) {
			return BatchResult.rejected(Outcome.NO_MENU);
		}
		GridContext source = menu.source();
		if (source == null) {
			return BatchResult.rejected(Outcome.NO_MENU);
		}
		if (!RateLimits.tryConsume(player, RateLimits.Channel.TERMINAL_EDIT, LogicSettings.configPerSecond)) {
			return BatchResult.rejected(Outcome.RATE_LIMITED);
		}
		int percent = payload.percent();
		if (percent > ThrusterBlockEntity.FULL_POWER_PCT || percent < (payload.relative() ? -ThrusterBlockEntity.FULL_POWER_PCT : 0)
			|| payload.blockIds().isEmpty()) {
			return BatchResult.rejected(Outcome.REFUSED);
		}
		Construct construct = ConstructResolver.resolve(source);
		TargetRights rights = new TargetRights(new Agent.PlayerAgent(player), player.level());
		int changed = 0;
		int unchanged = 0;
		int missing = 0;
		int denied = 0;
		int refused = 0;
		for (long blockId : new LongLinkedOpenHashSet(payload.blockIds())) {
			Construct.Located located = construct.find(blockId);
			if (located == null) {
				missing++;
			} else if (!rights.allows(located.context(), located.blockEntity())) {
				denied++;
			} else if (!(located.blockEntity() instanceof ThrusterBlockEntity thruster)) {
				refused++;
			} else if (thruster.setPowerLimitPct(payload.relative() ? thruster.powerLimitPct() + percent : percent)) {
				changed++;
			} else {
				unchanged++;
			}
		}
		if (changed > 0) {
			menu.view().refreshSoon();
		}
		return new BatchResult(changed > 0 ? Outcome.CHANGED : Outcome.UNCHANGED, changed, unchanged, missing, denied, refused);
	}

	/**
	 * Action reçue d'un client pour plusieurs blocs choisis (public pour les GameTests, qui simulent le paquet) : « Tout allumer », « Tout
	 * éteindre », ou une action sans argument. Mêmes contrôles que {@link #onGroups}, dans le même ordre, sur le même débit : un jeton pour
	 * le lot, un identifiant en double compté une fois. Un bloc qui ne déclare pas l'action est passé, comme dans une action de groupe.
	 *
	 * <p>Exécution aux règles d'une action de groupe ({@link ActionService#performBlocks}) : plafonds d'actions et de visites par tick,
	 * quotas de la file différée. Au plafond, le reste du lot est compté refusé et l'écran montre ce qui reste. Un bloc déjà en marche (ou
	 * déjà arrêté) n'entame pas ce plafond : un second clic finit le travail au lieu de recommencer par les mêmes blocs. Le joueur apprend
	 * combien de blocs n'ont pas été traités ({@link #tellRefused}).
	 */
	public static BatchResult onAction(ServerPlayer player, TerminalActionPayload payload) {
		if (!(player.containerMenu instanceof GridTerminalMenu menu) || menu.containerId != payload.containerId() || !menu.stillValid(player)) {
			return BatchResult.rejected(Outcome.NO_MENU);
		}
		GridContext source = menu.source();
		if (source == null) {
			return BatchResult.rejected(Outcome.NO_MENU);
		}
		if (!RateLimits.tryConsume(player, RateLimits.Channel.TERMINAL_EDIT, LogicSettings.configPerSecond)) {
			return BatchResult.rejected(Outcome.RATE_LIMITED);
		}
		if (payload.blockIds().isEmpty()) {
			return BatchResult.rejected(Outcome.REFUSED);
		}
		String action = payload.action();
		boolean on = action.equals(TerminalBatch.ON);
		boolean onOff = on || action.equals(TerminalBatch.OFF);
		Construct construct = ConstructResolver.resolve(source);
		TargetRights rights = new TargetRights(new Agent.PlayerAgent(player), player.level());
		List<Long> targets = new ArrayList<>();
		int changed = 0;
		int unchanged = 0;
		int missing = 0;
		int denied = 0;
		int refused = 0;
		for (long blockId : new LongLinkedOpenHashSet(payload.blockIds())) {
			Construct.Located located = construct.find(blockId);
			if (located == null) {
				missing++;
			} else if (!rights.allows(located.context(), located.blockEntity())) {
				denied++;
			} else if (!TerminalBatch.accepts(located.blockEntity().getType(), action)) {
				refused++;
			} else if (onOff && located.blockEntity().isEnabled() == on) {
				unchanged++;
			} else {
				targets.add(blockId);
			}
		}
		long told = ActionService.refusalsTold;
		List<ActionService.Result> results = ActionService.performBlocks(source, rights, targets, action);
		for (ActionService.Result result : results) {
			switch (result) {
				case OK, DEFERRED -> changed++;
				case NO_EFFECT -> unchanged++;
				default -> refused++;
			}
		}
		if (changed > 0) {
			menu.view().refreshSoon();
		}
		BatchResult batch = new BatchResult(changed > 0 ? Outcome.CHANGED : Outcome.UNCHANGED, changed, unchanged, missing, denied, refused);
		boolean limited = results.contains(ActionService.Result.THROTTLED);
		if (limited || refused > 0 && ActionService.refusalsTold == told) {
			tellRefused(player, batch, limited, onOff);
		}
		return batch;
	}

	/**
	 * Dit au joueur combien de blocs du lot n'ont pas été traités : dans le chat, qui se relit une fois le menu fermé (la barre d'action est
	 * cachée par l'écran). Plafond atteint ({@code limited}) : un second clic finit pour la marche/arrêt, les blocs déjà dans l'état voulu
	 * étant passés ; pour une autre action, il reprendrait les mêmes blocs. Sinon les blocs ont refusé, sans avoir dit pourquoi eux-mêmes.
	 */
	private static void tellRefused(ServerPlayer player, BatchResult batch, boolean limited, boolean onOff) {
		int total = batch.changed() + batch.unchanged() + batch.missing() + batch.denied() + batch.refused();
		player.sendSystemMessage(Component.translatable(!limited ? BATCH_REFUSED : onOff ? BATCH_AGAIN : BATCH_REST, batch.refused(), total));
	}

	private static Outcome apply(ServerPlayer player, GridTerminalMenu menu, GridContext source, Construct.Located located, int op, String arg) {
		SEBlockEntity blockEntity = located.blockEntity();
		return switch (op) {
			case TerminalEditPayload.RENAME -> blockEntity.setCustomName(arg) ? Outcome.CHANGED : Outcome.UNCHANGED;
			case TerminalEditPayload.GROUP_ADD -> {
				if (blockEntity.inGroup(arg)) {
					yield Outcome.UNCHANGED;
				}
				yield blockEntity.addGroup(arg) ? Outcome.CHANGED : Outcome.REFUSED;
			}
			case TerminalEditPayload.GROUP_REMOVE -> blockEntity.removeGroup(arg) ? Outcome.CHANGED : Outcome.UNCHANGED;
			case TerminalEditPayload.TOGGLE -> {
				if (!blockEntity.hasOnOff()) {
					yield Outcome.REFUSED;
				}
				yield blockEntity.setEnabled(!blockEntity.isEnabled()) ? Outcome.CHANGED : Outcome.UNCHANGED;
			}
			case TerminalEditPayload.ACTION -> {
				ActionDef def = ActionSlot.isValidId(arg) ? BlockActions.find(blockEntity.getType(), arg) : null;
				if (def == null || !def.arg().equals(ArgType.NONE)) {
					yield Outcome.REFUSED;
				}
				ActionService.Result result;
				try {
					result = ActionService.perform(source, new Agent.PlayerAgent(player),
						new ActionSlot(new ActionTarget.BlockRef(blockEntity.blockId()), arg, ActionArg.NONE));
				} catch (RuntimeException e) {
					// Audit 6.B5 : journalisée, sans déconnecter le joueur.
					ActionService.failure(player.level(), "terminal, action " + arg, e);
					result = ActionService.Result.REFUSED;
				}
				yield result.accepted() ? Outcome.CHANGED : Outcome.REFUSED;
			}
			case TerminalEditPayload.OPEN_SCREEN -> openScreen(player, menu, located) ? Outcome.CHANGED : Outcome.REFUSED;
			default -> Outcome.REFUSED;
		};
	}

	/**
	 * Ouvre l'écran du bloc par le terminal : son menu (fonctionnel), sinon l'écran générique. Depuis une ancre distante, l'écran
	 * générique seulement (aucun emplacement) : jamais le menu propre du bloc, qui porterait son inventaire et celui du joueur.
	 */
	private static boolean openScreen(ServerPlayer player, GridTerminalMenu menu, Construct.Located located) {
		SEBlockEntity blockEntity = located.blockEntity();
		TerminalAnchor anchor = menu.anchor();
		if (anchor == null) {
			return false;
		}
		RemoteAccess.grant(player, blockEntity, anchor);
		if (!anchor.remote() && blockEntity instanceof MenuProvider provider && blockEntity.isFunctional()) {
			return player.openMenu(provider).isPresent();
		}
		return BlockConfigService.open(player, located.context(), blockEntity.gridPos());
	}
}
