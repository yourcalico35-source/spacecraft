package com.spacecraft.ship.interact;

import com.spacecraft.network.payload.ShipBreakProgressPayload;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.UUID;
import net.fabricmc.fabric.api.networking.v1.PlayerLookup;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.level.block.state.BlockState;
import org.jspecify.annotations.Nullable;

/**
 * Casse progressive d'un bloc de vaisseau, validée comme {@code ServerPlayerGameMode} : le client annonce le début et la
 * fin ; le serveur n'accepte la fin que si {@code vitesse × (ticks écoulés + 1) ≥ 0,7}. Une casse en cours par joueur ;
 * son étape de fissure est diffusée aux observateurs du vaisseau quand elle change. Thread serveur.
 */
public final class ShipBreakTracker {
	/** Seuil vanilla d'acceptation d'une fin de casse (tolérance de latence). */
	public static final float ACCEPT_PROGRESS = 0.7F;

	private record Breaking(int shipId, BlockPos local, BlockState state, long startTick, int stage) {
	}

	private static final Map<UUID, Breaking> ACTIVE = new HashMap<>();

	private ShipBreakTracker() {
	}

	/**
	 * Début de casse (bloc déjà validé). Renvoie vrai si le bloc doit être cassé tout de suite (créatif, casse instantanée).
	 * Un bloc incassable à la main (vitesse nulle : nos blocs en survie, P4) n'est pas suivi : aucune fissure n'est diffusée.
	 */
	public static boolean start(ServerPlayer player, ShipEntity ship, BlockPos local, BlockState state) {
		abort(player);
		if (player.isCreative()) {
			return true;
		}
		float speed = destroySpeed(player, ship, local, state);
		if (speed >= 1.0F) {
			return true;
		}
		if (speed <= 0.0F) {
			return false;
		}
		Breaking breaking = new Breaking(ship.getId(), local.immutable(), state, ship.level().getGameTime(), 0);
		ACTIVE.put(player.getUUID(), breaking);
		broadcast(player, ship, local, 0);
		return false;
	}

	/** Fin de casse annoncée : vrai si elle est acceptée (même bloc, {@link ShipInteractionRules#sameBreakTarget}, durée suffisante). */
	public static boolean stop(ServerPlayer player, ShipEntity ship, BlockPos local, BlockState state) {
		Breaking breaking = ACTIVE.remove(player.getUUID());
		if (breaking == null) {
			return false;
		}
		broadcast(player, ship, breaking.local, -1);
		if (breaking.shipId != ship.getId() || !breaking.local.equals(local)
			|| !ShipInteractionRules.sameBreakTarget(breaking.state, state)) {
			return false;
		}
		long ticks = ship.level().getGameTime() - breaking.startTick;
		return destroySpeed(player, ship, local, state) * (ticks + 1) >= ACCEPT_PROGRESS;
	}

	public static void abort(ServerPlayer player) {
		Breaking breaking = ACTIVE.remove(player.getUUID());
		if (breaking != null) {
			ShipEntity ship = ShipManager.get(player.level()).byId(breaking.shipId);
			if (ship != null) {
				broadcast(player, ship, breaking.local, -1);
			}
		}
	}

	/** Casse en cours du joueur (tests), ou null. */
	public static @Nullable BlockPos breaking(ServerPlayer player) {
		Breaking breaking = ACTIVE.get(player.getUUID());
		return breaking == null ? null : breaking.local;
	}

	/** Vitesse de casse par tick (fraction du bloc), comme {@code BlockState#getDestroyProgress}, lue sur les blocs du vaisseau. */
	public static float destroySpeed(ServerPlayer player, ShipEntity ship, BlockPos local, BlockState state) {
		return state.getDestroyProgress(player, new ShipBlockGetter(ship.getStorage()), local);
	}

	/** Fin de tick serveur : étapes de fissure diffusées ; casses abandonnées (joueur parti, vaisseau ou bloc changé) oubliées. */
	public static void tick(MinecraftServer server) {
		if (ACTIVE.isEmpty()) {
			return;
		}
		Iterator<Map.Entry<UUID, Breaking>> iterator = ACTIVE.entrySet().iterator();
		while (iterator.hasNext()) {
			Map.Entry<UUID, Breaking> entry = iterator.next();
			ServerPlayer player = server.getPlayerList().getPlayer(entry.getKey());
			Breaking breaking = entry.getValue();
			ShipEntity ship = player == null ? null : ShipManager.get(player.level()).byId(breaking.shipId);
			if (player == null || ship == null || !ShipInteractionRules.sameBreakTarget(breaking.state, ship.getBlockState(breaking.local))
				|| !player.isAlive()) {
				iterator.remove();
				if (player != null && ship != null) {
					broadcast(player, ship, breaking.local, -1);
				}
				continue;
			}
			long ticks = ship.level().getGameTime() - breaking.startTick;
			int stage = Mth.clamp((int) (destroySpeed(player, ship, breaking.local, breaking.state) * (ticks + 1) * 10.0F), 0, 9);
			if (stage != breaking.stage) {
				entry.setValue(new Breaking(breaking.shipId, breaking.local, breaking.state, breaking.startTick, stage));
				broadcast(player, ship, breaking.local, stage);
			}
		}
	}

	public static void forget(UUID player) {
		ACTIVE.remove(player);
	}

	private static void broadcast(ServerPlayer breaker, ShipEntity ship, BlockPos local, int stage) {
		ShipBreakProgressPayload payload = new ShipBreakProgressPayload(ship.getId(), breaker.getId(), local, stage);
		for (ServerPlayer observer : PlayerLookup.tracking(ship)) {
			if (ServerPlayNetworking.canSend(observer, ShipBreakProgressPayload.TYPE)) {
				ServerPlayNetworking.send(observer, payload);
			}
		}
	}
}
