package com.spacecraft.client.ship;

import com.spacecraft.client.construction.ConstructionClient;
import com.spacecraft.network.payload.ShipInteractPayload;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.ShipRaycast;
import com.spacecraft.ship.attach.ShipAttachable;
import com.spacecraft.ship.interact.ShipInteractionRules;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Visée des blocs de vaisseau (client, mixins K5). À chaque {@code Minecraft#pick} (chaque image et chaque tick), le rayon
 * du regard est lancé contre les vaisseaux ; si un bloc de vaisseau est plus proche que la cible vanilla (bloc, entité ou
 * rien), il devient la cible courante et la cible vanilla est remplacée par un « raté » à l'impact : on ne casse ni
 * n'utilise plus le monde à travers une coque, et le contour vanilla disparaît (le nôtre est dessiné par
 * {@code ShipOutlineRenderer}). Pour un joueur attaché, l'œil est celui de la caméra : le réticule vise exactement le bloc
 * touché.
 *
 * <p>Clic droit ({@link #onUse}) selon {@link ShipInteractionRules} : utiliser le bloc, poser le bloc tenu (ou le squelette
 * de l'outil de construction, P4), pipette de l'outil de construction (accroupi sur un bloc constructible : la sélection est
 * envoyée au serveur), ou laisser vanilla utiliser l'objet (manger, arc, convertisseur de grille, soudeuse et meuleuse en
 * utilisation continue…), jamais sur le bloc du monde derrière.
 */
public final class ShipTargeting {
	private static ShipRaycast.@Nullable Hit current;

	private ShipTargeting() {
	}

	/** Bloc de vaisseau visé, ou null. */
	public static ShipRaycast.@Nullable Hit current() {
		ShipRaycast.Hit hit = current;
		return hit == null || hit.ship().isRemoved() ? null : hit;
	}

	public static void clear() {
		current = null;
	}

	/** Mixin K5a, en fin de {@code Minecraft#pick}. */
	public static void afterPick(Minecraft minecraft, float partialTicks) {
		current = null;
		LocalPlayer player = minecraft.player;
		if (player == null || minecraft.level == null || minecraft.getCameraEntity() != player) {
			return;
		}
		ShipManager ships = ShipManager.get(minecraft.level);
		// Gardes bon marché : aucun vaisseau ; pilote aux commandes (il ne vise rien à bord) ; spectateur.
		if (ships.size() == 0 || player.getVehicle() instanceof ShipEntity || player.isSpectator()) {
			return;
		}
		Vec3 eye = ShipAttachable.isAttached(player) ? ShipCameraFrame.eyePosition(player, partialTicks, player.getEyeHeight()) : null;
		if (eye == null) {
			eye = player.getEyePosition(partialTicks);
		}
		Vec3 view = player.getViewVector(partialTicks);
		ShipRaycast.Hit hit = ships.raycast(eye, eye.add(view.scale(player.blockInteractionRange()))).orElse(null);
		if (hit == null) {
			return;
		}
		HitResult vanilla = minecraft.hitResult;
		if (vanilla != null && vanilla.getType() != HitResult.Type.MISS && vanilla.getLocation().distanceTo(eye) <= hit.distance()) {
			return;
		}
		current = hit;
		Direction worldFace = Direction.getApproximateNearest(hit.ship().getTransform().toWorldDir(hit.face().getUnitVec3()));
		minecraft.hitResult = BlockHitResult.miss(hit.location(), worldFace, BlockPos.containing(hit.location()));
		minecraft.crosshairPickEntity = null;
	}

	/** Mixin K5d, en tête de {@code Minecraft#startUseItem} : vrai si le clic droit est pris en charge (vanilla annulé). */
	public static boolean onUse(Minecraft minecraft) {
		ShipRaycast.Hit hit = current();
		LocalPlayer player = minecraft.player;
		if (hit == null || player == null || player.isHandsBusy() || ShipBreakController.isBreaking()
			|| !ClientPlayNetworking.canSend(ShipInteractPayload.TYPE)) {
			return false;
		}
		BlockState state = hit.ship().getBlockState(hit.localPos());
		ShipInteractionRules.Decision decision = ShipInteractionRules.decide(player, state);
		if (decision.use() == ShipInteractionRules.Use.PICK) {
			// Pipette de l'outil de construction (P4) : le serveur valide la sélection.
			ConstructionClient.pick(state);
			player.swing(InteractionHand.MAIN_HAND);
			return true;
		}
		ShipInteractPayload.Action action = switch (decision.use()) {
			case USE_BLOCK -> ShipInteractPayload.Action.USE;
			case PLACE -> ShipInteractPayload.Action.PLACE;
			case VANILLA, PICK -> null;
		};
		if (action == null) {
			return false;
		}
		InteractionHand hand = decision.hand() == null ? InteractionHand.MAIN_HAND : decision.hand();
		send(hit, action, hand);
		player.swing(hand);
		return true;
	}

	static void send(ShipRaycast.Hit hit, ShipInteractPayload.Action action, InteractionHand hand) {
		if (!ClientPlayNetworking.canSend(ShipInteractPayload.TYPE)) {
			return;
		}
		// Pose vue par le joueur : interpolée (tête de lecture), ou prédite pour le vaisseau piloté (tick serveur courant estimé, P8 E5).
		double poseTick = hit.ship().getClientExtension() instanceof ClientShipState state ? state.interactionPoseTick() : 0.0;
		ClientPlayNetworking.send(new ShipInteractPayload(hit.ship().getId(), Double.isFinite(poseTick) ? poseTick : 0.0, hit.localPos(),
			hit.face(), hit.localLocation(), hand, action));
	}
}
