package com.spacecraft.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.llamalad7.mixinextras.sugar.Share;
import com.llamalad7.mixinextras.sugar.ref.LocalBooleanRef;
import com.spacecraft.access.ContainerOwnership;
import com.spacecraft.content.item.ConstructionShortcuts;
import com.spacecraft.ship.attach.HullGuard;
import com.spacecraft.ship.attach.ServerShipAttachments;
import com.spacecraft.ship.attach.ShipBlocksAround;
import com.spacecraft.ship.attach.ShipAttachable;
import com.spacecraft.survival.drift.DriftGuard;
import com.spacecraft.survival.impact.PlayerImpacts;
import java.util.Set;
import net.minecraft.network.protocol.game.ClientboundContainerClosePacket;
import net.minecraft.network.protocol.game.ServerboundAcceptTeleportationPacket;
import net.minecraft.network.protocol.game.ServerboundContainerClosePacket;
import net.minecraft.network.protocol.game.ServerboundInteractPacket;
import net.minecraft.network.protocol.game.ServerboundPickItemFromBlockPacket;
import net.minecraft.network.protocol.game.ServerboundSetCreativeModeSlotPacket;
import net.minecraft.network.protocol.game.ServerboundUseItemOnPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.PositionMoveRotation;
import net.minecraft.world.entity.Relative;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * C3 — vie à bord (P3), anticheat vanilla face à un joueur attaché à un vaisseau.
 * <ul>
 *   <li>C3a {@code handleMovePlayer}, appel {@code ServerPlayer#isPassenger} (propriétaire vérifié au bytecode) : un
 *       joueur attaché passe par la branche « passager » (rotation et suivi des chunks, sans contrôle de déplacement) ;
 *       sa position vient de {@code ShipLocalMovePayload}. Indispensable aussi quand l'attache vient du serveur et que
 *       le client envoie encore des positions vanilla. Garde : attache non nulle.</li>
 *   <li>C3b {@code noBlocksAround} : les blocs d'un vaisseau sous ou contre le joueur comptent comme des blocs (sinon un
 *       joueur debout sur un vaisseau sans y être attaché serait « en vol » et expulsé au bout de 4 s). Depuis l'audit de
 *       sécurité du 2026-12-05 (6.B6), seuls ses blocs réels comptent, pas tout le vide de sa boîte englobante, avec une
 *       marge pour le retard du client près d'une coque en mouvement ({@link ShipBlocksAround}). Garde : un vaisseau
 *       recoupe la boîte testée (AABB, sans allocation) ; au plus quatre recherches par tick et par connexion, la même boîte
 *       reprenant le résultat ({@link ShipBlocksAround.PerTick}).</li>
 *   <li>C3c {@code teleport(PositionMoveRotation, Set)} (HEAD) : toute téléportation (commande, perle, portail,
 *       montée en selle, sortie de véhicule) détache d'abord le joueur ; l'imposition part avant le paquet de position,
 *       l'ordre de la connexion garantit que le client se détache avant de l'appliquer. Garde : attache non nulle. Elle
 *       remet aussi à zéro l'historique des chocs du personnage ({@link PlayerImpacts#onTeleport}). Rien pour un joueur
 *       déconnecté (onzième passage, M-10.1) : le retrait de la liste le fait descendre de sa monture après l'événement de
 *       départ, et cette téléportation lui recréerait une session (et un état de chocs) orpheline. Sauf le renvoi vanilla d'un
 *       joueur attaché (C3l). Au retour (RETURN), voir C3i.</li>
 *   <li>C3d {@code handlePlayerKnownMovement} (HEAD) : appelé seulement quand une position vanilla est acceptée (après le
 *       rejeu anticheat et {@code absSnapTo}), avec le déplacement d'un tick client : échantillon des chocs du personnage
 *       ({@link PlayerImpacts#onWorldMove}), et vitesse connue d'un joueur en apesanteur ({@link DriftGuard#onAccepted}). Garde (dans
 *       l'appel) : ni passager, ni attaché.</li>
 *   <li>C3e {@code handlePickItemFromBlock}, appel {@code ServerboundPickItemFromBlockPacket#includeData} : la copie d'un bloc
 *       avec ses données (créatif, Ctrl + clic molette) ne recopie pas le contenu d'un conteneur que le joueur n'a pas le droit
 *       d'ouvrir (docs/OWNERSHIP.md, {@link ContainerOwnership#mayCopyData}) ; il reçoit le bloc seul. Garde : données
 *       demandées.</li>
 *   <li>C3f raccourcis de construction ({@link ConstructionShortcuts}) : au retour de {@code handleContainerClick},
 *       {@code handleSetCreativeModeSlot}, {@code handlePlayerAction} (échange de main, lâcher), {@code handlePickItemFromBlock}
 *       et {@code handlePickItemFromEntity}, un raccourci sorti de la barre d'action (inventaire, curseur, main secondaire,
 *       conteneur ouvert) est supprimé avant tout autre tick (un entonnoir viderait sinon le coffre où il vient d'entrer). Et dans
 *       {@code handleSetCreativeModeSlot}, juste après le contrôle de fil : l'écran créatif n'écrit jamais de raccourci (ni copie
 *       au clic molette, ni barre sauvegardée), sauf le renvoi identique de celui de l'emplacement. Coût : une comparaison
 *       d'objet par emplacement.</li>
 *   <li>C3g {@code handleUseItemOn} (retour) : un raccourci tenu ne reste pas dans le conteneur du bloc visé ; second filet derrière
 *       C16, qui refuse déjà l'écriture d'un raccourci dans les conteneurs de blocs (étagères reliées comprises).</li>
 *   <li>C3h {@code handleInteract} (retour) : ni dans un cadre, ni dans l'équipement ou l'inventaire d'une créature (allay,
 *       porte-armure).</li>
 *   <li>C3i {@code handleMovePlayer}, appel {@code isEntityCollidingWithAnythingNew} (unique, {@code invokevirtual} d'une méthode
 *       privée, vérifié au bytecode) : un paquet que le rejeu vanilla allait accepter est refusé aussi s'il traverse une coque en
 *       mouvement à la pose que voyait le client ({@link HullGuard#refusesMove}, audit du 2026-12-05, 1.H2, sixième passage) ;
 *       vanilla renvoie alors le joueur à son départ. Garde (dans l'appel) : un vaisseau chargé, joueur contrôlé et non attaché.
 *       Avant lui, un gain de vitesse sans cause en apesanteur est refusé de la même façon ({@link DriftGuard#refuses}, audit de la
 *       0.3.0, fiche 50) ; garde : joueur contrôlé, puis la gravité naturelle. Et à chaque téléportation (C3c), la vue en attente du
 *       garde est abandonnée ({@link HullGuard#onTeleport}) ; au retour de {@code teleport} (même cible, RETURN), une destination
 *       autre que la position jugée rompt la continuité du garde ({@link HullGuard#onTeleported}, septième passage). Garde : un
 *       vaisseau chargé, joueur non attaché.</li>
 *   <li>C3j {@code handleMoveVehicle}, appel {@code isEntityCollidingWithAnythingNew} (unique dans la méthode, vérifié au bytecode) :
 *       le déplacement d'une monture que le rejeu vanilla allait accepter est refusé aussi s'il traverse une coque qu'elle recoupe
 *       déjà, selon la mémoire de son écrasement ({@link HullGuard#refusesVehicleMove}, dixième passage, I-2) ; vanilla renvoie alors
 *       la monture à son départ. Garde (dans l'appel) : joueur contrôlé, la boîte de départ recoupe un vaisseau.</li>
 *   <li>C3k {@code handleAcceptTeleportPacket} (RETURN, neuvième passage, I-A) : la cible d'une téléportation déplacée par un
 *       recalage pendant l'attente est renvoyée à la confirmation ({@link HullGuard#onTeleportAccepted}) ; jamais à un joueur
 *       attaché (treizième passage). Tout ce que le serveur avait envoyé avant est alors appliqué chez le client
 *       ({@link DriftGuard#onTeleportConfirmed}).</li>
 *   <li>C3l {@code updateAwaitingTeleport}, appel {@code teleport(DDDFF)V} (privée, seul appel, vérifié au bytecode,
 *       {@code require = 1}, à revérifier à chaque montée de version ; treizième passage, faille de la sortie de poste en vol) : un
 *       drapeau marque le renvoi vanilla d'une téléportation non confirmée (plus de 20 ticks). Pour un joueur attaché, C3c n'y voit
 *       pas une téléportation : ni détachement, ni chocs remis à zéro, ni rupture du garde ; seul le compteur des téléportations
 *       avance ({@link ServerShipAttachments#onTeleportResent}). La tête de C3c consomme le drapeau et garde son verdict pour son
 *       retour (contre-revue, M4 : variable partagée entre les deux injections) : une téléportation imbriquée pendant le renvoi (autre
 *       mod) est une vraie téléportation. Sa cible est le dernier placement à bord : la cible d'une
 *       téléportation en attente suit toute position imposée par le mod ({@code ServerShipAttachments#followAwaitingTeleport},
 *       par l'accesseur {@link ServerGamePacketListenerImplAccessor}), et la confirmation ne déplace rien. Une heuristique (même
 *       cible, sans composante relative) confondrait un mod qui téléporte un joueur attaché sur lui-même avec ce renvoi.</li>
 *   <li>C3m {@code handleContainerClose}, appel {@code ServerPlayer#doCloseContainer} (unique) : le joueur ferme son écran pendant que
 *       le serveur en ouvre un autre à sa place (conteneur relié, bloc ouvert depuis le terminal). Vanilla ne lit pas le numéro du
 *       paquet : il ferme le nouveau menu, et le client affiche ensuite un écran dont plus rien ne répond. Le menu est fermé comme
 *       avant, et le client est prévenu. Garde : le numéro fermé n'est pas celui du menu ouvert.</li>
 * </ul>
 * Fabric n'a aucun événement de paquet de mouvement ni de téléportation (seulement le changement de dimension), ni de paquet
 * d'inventaire ; ses rappels d'utilisation (bloc, entité) précèdent l'interaction et ne voient pas où l'objet est parti.
 */
@Mixin(ServerGamePacketListenerImpl.class)
abstract class ServerGamePacketListenerImplMixin {
	@Shadow
	public ServerPlayer player;
	/** Recherches de blocs de vaisseau de C3b dans le tick courant (créées au premier paquet en l'air). */
	@Unique
	private ShipBlocksAround.@Nullable PerTick spacecraft$shipBlocksAround;
	/**
	 * C3l : la prochaine téléportation est le renvoi vanilla d'une téléportation non confirmée ({@code updateAwaitingTeleport}) ; consommé
	 * par la tête de C3c (contre-revue du treizième passage, M4).
	 */
	@Unique
	private boolean spacecraft$resending;

	@WrapOperation(method = "handleMovePlayer", at = @At(value = "INVOKE", target = "Lnet/minecraft/server/level/ServerPlayer;isPassenger()Z"))
	private boolean spacecraft$attachedMovesLikePassenger(ServerPlayer target, Operation<Boolean> original) {
		return original.call(target) || ShipAttachable.isAttached(target);
	}

	@ModifyReturnValue(method = "noBlocksAround", at = @At("RETURN"))
	private boolean spacecraft$shipBlocksAreBlocks(boolean original, @Local(argsOnly = true) Entity entity) {
		if (!original) {
			return false;
		}
		if (spacecraft$shipBlocksAround == null) {
			spacecraft$shipBlocksAround = new ShipBlocksAround.PerTick();
		}
		return !spacecraft$shipBlocksAround.any(entity.level(), entity.getBoundingBox().inflate(0.0625).expandTowards(0.0, -0.55, 0.0),
			ShipBlocksAround.lagTicks(player.connection.latency()), player.level().getServer().getTickCount());
	}

	@WrapOperation(method = "handleMovePlayer", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/server/network/ServerGamePacketListenerImpl;isEntityCollidingWithAnythingNew(Lnet/minecraft/world/level/LevelReader;Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/phys/AABB;DDD)Z"))
	private boolean spacecraft$movingHullsCollide(ServerGamePacketListenerImpl self, LevelReader level, Entity entity, AABB oldAABB, double x, double y,
		double z, Operation<Boolean> original) {
		return original.call(self, level, entity, oldAABB, x, y, z) || DriftGuard.refuses(player, oldAABB, x, y, z)
			|| HullGuard.refusesMove(player, oldAABB, x, y, z);
	}

	@WrapOperation(method = "handleMoveVehicle", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/server/network/ServerGamePacketListenerImpl;isEntityCollidingWithAnythingNew(Lnet/minecraft/world/level/LevelReader;Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/phys/AABB;DDD)Z"))
	private boolean spacecraft$pinnedMountsStay(ServerGamePacketListenerImpl self, LevelReader level, Entity entity, AABB oldAABB, double x, double y,
		double z, Operation<Boolean> original) {
		return original.call(self, level, entity, oldAABB, x, y, z) || HullGuard.refusesVehicleMove(player, entity, oldAABB, x, y, z);
	}

	@Inject(method = "teleport(Lnet/minecraft/world/entity/PositionMoveRotation;Ljava/util/Set;)V", at = @At("HEAD"))
	private void spacecraft$detachBeforeTeleport(PositionMoveRotation destination, Set<Relative> relatives, CallbackInfo ci,
		@Share("resent") LocalBooleanRef resent) {
		// Drapeau de C3l consommé au premier passage : une téléportation imbriquée pendant le renvoi (autre mod) est une vraie
		// téléportation. Le verdict de cet appel vaut pour son retour.
		boolean resending = spacecraft$resending;
		spacecraft$resending = false;
		if (player.hasDisconnected()) {
			return;
		}
		if (resending && ShipAttachable.isAttached(player)) {
			// C3l : renvoi vanilla vers le dernier placement à bord, pas une téléportation (ni détachement, ni rupture).
			resent.set(true);
			ServerShipAttachments.onTeleportResent(player);
			return;
		}
		ServerShipAttachments.onTeleport(player);
		PlayerImpacts.onTeleport(player);
	}

	@Inject(method = "teleport(Lnet/minecraft/world/entity/PositionMoveRotation;Ljava/util/Set;)V", at = @At("RETURN"))
	private void spacecraft$afterTeleport(PositionMoveRotation destination, Set<Relative> relatives, CallbackInfo ci,
		@Share("resent") LocalBooleanRef resent) {
		if (player.hasDisconnected() || resent.get()) {
			return;
		}
		HullGuard.onTeleported(player);
	}

	/**
	 * C3l : le renvoi vanilla d'une téléportation non confirmée est marqué pour C3c (seul appel de la méthode, vérifié au bytecode) ;
	 * C3c consomme la marque à sa tête, et elle est retirée au retour dans tous les cas.
	 */
	@WrapOperation(method = "updateAwaitingTeleport", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/server/network/ServerGamePacketListenerImpl;teleport(DDDFF)V"), require = 1)
	private void spacecraft$markResend(ServerGamePacketListenerImpl self, double x, double y, double z, float yRot, float xRot,
		Operation<Void> original) {
		spacecraft$resending = true;
		try {
			original.call(self, x, y, z, yRot, xRot);
		} finally {
			spacecraft$resending = false;
		}
	}

	/** C3k : confirmation d'une téléportation : la position déplacée pendant l'attente est renvoyée (garde des coques, neuvième passage, I-A). */
	@Inject(method = "handleAcceptTeleportPacket", at = @At("RETURN"))
	private void spacecraft$afterTeleportAccepted(ServerboundAcceptTeleportationPacket packet, CallbackInfo ci) {
		// Avant le garde des coques, qui peut renvoyer une téléportation : celle-ci n'est pas encore confirmée.
		DriftGuard.onTeleportConfirmed(player, packet.getId());
		HullGuard.onTeleportAccepted(player);
	}

	@WrapOperation(method = "handlePickItemFromBlock",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/network/protocol/game/ServerboundPickItemFromBlockPacket;includeData()Z"))
	private boolean spacecraft$noDataOfOthers(ServerboundPickItemFromBlockPacket packet, Operation<Boolean> original) {
		return original.call(packet) && ContainerOwnership.mayCopyData(player, packet.pos());
	}

	@Inject(method = "handlePlayerKnownMovement", at = @At("HEAD"))
	private void spacecraft$observeImpacts(Vec3 movement, CallbackInfo ci) {
		PlayerImpacts.onWorldMove(player, movement);
		DriftGuard.onAccepted(player, movement);
	}

	@Inject(method = {"handleContainerClick", "handleSetCreativeModeSlot", "handlePlayerAction", "handlePickItemFromBlock",
		"handlePickItemFromEntity"}, at = @At("RETURN"))
	private void spacecraft$sweepShortcuts(CallbackInfo ci) {
		ConstructionShortcuts.sweepAndSync(player);
	}

	@Inject(method = "handleSetCreativeModeSlot", at = @At(value = "INVOKE", shift = At.Shift.AFTER,
		target = "Lnet/minecraft/network/protocol/PacketUtils;ensureRunningOnSameThread(Lnet/minecraft/network/protocol/Packet;Lnet/minecraft/network/PacketListener;Lnet/minecraft/server/level/ServerLevel;)V"),
		cancellable = true)
	private void spacecraft$creativeShortcut(ServerboundSetCreativeModeSlotPacket packet, CallbackInfo ci) {
		if (ConstructionShortcuts.rejectCreativeSlot(player, packet.slotNum(), packet.itemStack())) {
			ci.cancel();
		}
	}

	/** C3m : menu fermé par la fermeture de celui qu'il remplaçait : le client ferme aussi l'écran qu'il va recevoir. */
	@WrapOperation(method = "handleContainerClose", at = @At(value = "INVOKE", target = "Lnet/minecraft/server/level/ServerPlayer;doCloseContainer()V"))
	private void spacecraft$closeTheReplacingMenu(ServerPlayer target, Operation<Void> original,
		@Local(argsOnly = true) ServerboundContainerClosePacket packet) {
		AbstractContainerMenu open = target.containerMenu;
		original.call(target);
		if (open != target.inventoryMenu && open.containerId != packet.getContainerId()) {
			target.connection.send(new ClientboundContainerClosePacket(open.containerId));
		}
	}

	@Inject(method = "handleUseItemOn", at = @At("RETURN"))
	private void spacecraft$shortcutLeavesNoBlock(ServerboundUseItemOnPacket packet, CallbackInfo ci) {
		ConstructionShortcuts.afterBlockUse(player, packet.getHitResult().getBlockPos());
	}

	@Inject(method = "handleInteract", at = @At("RETURN"))
	private void spacecraft$shortcutLeavesNoEntity(ServerboundInteractPacket packet, CallbackInfo ci) {
		ConstructionShortcuts.afterEntityInteraction(player, player.level().getEntityOrPart(packet.entityId()));
	}
}
