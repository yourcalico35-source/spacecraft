package com.spacecraft.remote;

import com.spacecraft.SpaceCraft;
import com.spacecraft.remote.camera.CameraViews;
import com.spacecraft.ship.interact.ShipProtection;
import net.fabricmc.fabric.api.event.Event;
import net.fabricmc.fabric.api.event.player.AttackBlockCallback;
import net.fabricmc.fabric.api.event.player.AttackEntityCallback;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.fabricmc.fabric.api.event.player.UseEntityCallback;
import net.fabricmc.fabric.api.event.player.UseItemCallback;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ContainerInput;

/**
 * Corps immobile pendant une session distante (revue du lot 2, I-1) ou une vue de caméra liée (lot 6B) : ses actions sont refusées
 * côté serveur, sans fin de session ni de vue.
 * Le client normal neutralise ces entrées (lot 4) ; ceci défend contre un client modifié.
 * <ul>
 *   <li>Frapper un bloc, attaquer une entité, utiliser un objet, un bloc, une entité : rappels de Fabric, dans une phase d'avance
 *       (aucun autre écouteur n'agit), réponse {@code FAIL}. Les {@code UseBlockCallback} simulés par le mod (droits de
 *       configuration, outils du drone : {@link ShipProtection#simulating}) ne sont pas des actions du corps : ils passent.</li>
 *   <li>Casser un bloc du monde : {@code ServerPlayerGameMode#destroyBlock} (mixin {@code ServerPlayerGameModeRemoteMixin}),
 *       et non {@code PlayerBlockBreakEvents.BEFORE}, que le mod appelle lui-même au nom du pilote distant pour les dégâts de choc du
 *       drone ({@code GridDamage#worldDamageAllowed}) et ses outils ({@code ShipGrinder}, {@code ShipDrill}) : un refus là les
 *       couperait.</li>
 *   <li>Blocs d'un vaisseau (utiliser, poser, casser : {@code ShipInteractionService#handle}) : refusés au même titre.</li>
 *   <li>Lâcher un objet : touche « lâcher », inventaire créatif ; aucun clic de menu appliqué, inventaire du joueur compris (revue du
 *       lot 5 ; mixin {@code ServerGamePacketListenerImplRemoteMixin}, {@link #dropsFromMenu} pour les jets).</li>
 *   <li>Être poussé (revue du lot 4, I-6) : ni par les entités ({@code isPushable}) ni par les fluides ({@code isPushedByFluid}),
 *       des deux côtés ({@link #unpushable} : sur le serveur, un corps en session ; chez le client, le joueur local pendant sa vue,
 *       {@link #setLocalViewing}). Un mob, un ami ou un courant d'eau ne l'emportent pas hors de sa position de départ.</li>
 * </ul>
 * Coût : une lecture de table par action, rien sans session ni vue liée ({@link RemoteSessions#isActive},
 * {@link CameraViews#hasLinkedViews}). Thread du serveur.
 */
public final class RemoteBodyGuard {
	/** Phase d'avance des rappels : avant tous les écouteurs par défaut. */
	private static final Identifier PHASE = SpaceCraft.id("remote_body");

	/** Le joueur local regarde-t-il par une vue déportée (client, posé par {@code ClientRemoteView}) ? */
	private static volatile boolean localViewing;

	private RemoteBodyGuard() {
	}

	static void register() {
		AttackBlockCallback.EVENT.addPhaseOrdering(PHASE, Event.DEFAULT_PHASE);
		AttackBlockCallback.EVENT.register(PHASE, (player, level, hand, pos, direction) -> refuse(player));
		AttackEntityCallback.EVENT.addPhaseOrdering(PHASE, Event.DEFAULT_PHASE);
		AttackEntityCallback.EVENT.register(PHASE, (player, level, hand, entity, hit) -> refuse(player));
		UseItemCallback.EVENT.addPhaseOrdering(PHASE, Event.DEFAULT_PHASE);
		UseItemCallback.EVENT.register(PHASE, (player, level, hand) -> refuse(player));
		UseBlockCallback.EVENT.addPhaseOrdering(PHASE, Event.DEFAULT_PHASE);
		UseBlockCallback.EVENT.register(PHASE, (player, level, hand, hit) -> ShipProtection.simulating() ? InteractionResult.PASS : refuse(player));
		UseEntityCallback.EVENT.addPhaseOrdering(PHASE, Event.DEFAULT_PHASE);
		UseEntityCallback.EVENT.register(PHASE, (player, level, hand, entity, hit) -> refuse(player));
	}

	/**
	 * Le corps de ce joueur est-il celui d'un pilote distant, ou d'un joueur qui regarde par une caméra liée (lot 6B) : ses actions
	 * refusées ? Rien à lire sans session ni vue liée.
	 */
	public static boolean frozen(Player player) {
		if (!(player instanceof ServerPlayer serverPlayer)) {
			return false;
		}
		return RemoteSessions.isActive() && RemoteSessions.hasSession(serverPlayer) || CameraViews.isLinked(serverPlayer);
	}

	/** Client : la vue déportée du joueur local commence ({@code true}) ou finit. */
	public static void setLocalViewing(boolean viewing) {
		localViewing = viewing;
	}

	/** Une vue ou une session est-elle en cours, d'un côté ou de l'autre (garde bon marché des mixins de poussée) ? */
	public static boolean anyFrozen() {
		return localViewing || RemoteSessions.isActive() || CameraViews.hasLinkedViews();
	}

	/**
	 * Ce joueur échappe-t-il aux poussées (entités, fluides) ? Sur le serveur, le corps d'un pilote distant ({@link #frozen}) ; chez
	 * le client, le joueur local pendant sa vue déportée (les autres joueurs y sont des copies, leur corps se règle chez eux).
	 */
	public static boolean unpushable(Player player) {
		if (player.level().isClientSide()) {
			return localViewing && player.isLocalPlayer();
		}
		return frozen(player);
	}

	/**
	 * Ce clic de menu fait-il tomber un objet au sol (revue du lot 4, I-2) ? Jeter depuis une case ({@link ContainerInput#THROW}) ou
	 * lâcher l'objet porté hors de la fenêtre (clic simple ou maj-clic sur {@link AbstractContainerMenu#SLOT_CLICKED_OUTSIDE}).
	 */
	public static boolean dropsFromMenu(int slotIndex, ContainerInput input) {
		return input == ContainerInput.THROW
			|| slotIndex == AbstractContainerMenu.SLOT_CLICKED_OUTSIDE && (input == ContainerInput.PICKUP || input == ContainerInput.QUICK_MOVE);
	}

	private static InteractionResult refuse(Player player) {
		return frozen(player) ? InteractionResult.FAIL : InteractionResult.PASS;
	}
}
