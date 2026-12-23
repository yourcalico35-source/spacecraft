package com.spacecraft.client.network;

import com.spacecraft.client.render.ship.ShipMeshCache;
import com.spacecraft.client.ship.ClientPilotStatus;
import com.spacecraft.client.ship.ClientShipPrediction;
import com.spacecraft.client.ship.ClientShipState;
import com.spacecraft.client.ship.ClientThrust;
import com.spacecraft.client.ship.ClientWheels;
import com.spacecraft.client.ship.PassengerLook;
import com.spacecraft.network.payload.PilotStatusPayload;
import com.spacecraft.network.payload.ShipBlockDeltaPayload;
import com.spacecraft.network.payload.ShipContentsPayload;
import com.spacecraft.network.payload.ShipGravityFieldsPayload;
import com.spacecraft.network.payload.ShipPosePayload;
import com.spacecraft.network.payload.ShipSeatsPayload;
import com.spacecraft.network.payload.ShipThrusterMutesPayload;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientEntityEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLevelEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import org.jspecify.annotations.Nullable;

/**
 * Réception côté client des payloads de vaisseau (thread de rendu). Si l'entité n'existe pas encore
 * (paquet arrivé avant le spawn), les payloads sont mis en tampon puis rejoués à son chargement.
 *
 * <p>Le tampon (et l'état du HUD du pilote) est vidé à la connexion, à la déconnexion et à chaque changement de niveau
 * (dimension) : un identifiant d'entité n'a de sens que dans un niveau. L'index {@link ShipManager} n'a pas à être purgé ici :
 * Fabric émet {@code ENTITY_UNLOAD} pour chaque entité du niveau quitté.
 */
public final class ClientShipNetworking {
	/** Nombre maximal de payloads gardés en attente par vaisseau inconnu. */
	private static final int MAX_PENDING_PER_SHIP = 64;

	/**
	 * Payloads en attente par identifiant d'entité. Utilisé sur le thread client ; table concurrente et
	 * modifications des listes faites uniquement dans {@code compute}, pour rester sûr même appelé d'ailleurs.
	 */
	private static final Map<Integer, List<CustomPacketPayload>> PENDING = new ConcurrentHashMap<>();

	private ClientShipNetworking() {
	}

	public static void initialize() {
		ClientPlayNetworking.registerGlobalReceiver(ShipContentsPayload.TYPE, (payload, context) -> {
			ShipEntity ship = findShip(context.client(), payload.entityId());
			if (ship == null) {
				// Un contenu complet rend obsolète tout ce qui était en attente pour ce vaisseau.
				PENDING.remove(payload.entityId());
				defer(payload.entityId(), payload);
			} else {
				ship.applyContents(payload.decode(), payload.seedOrigin());
			}
		});
		ClientPlayNetworking.registerGlobalReceiver(ShipBlockDeltaPayload.TYPE, (payload, context) -> {
			ShipEntity ship = findShip(context.client(), payload.entityId());
			if (ship == null) {
				defer(payload.entityId(), payload);
			} else {
				ship.applyBlockChanges(payload.positions(), payload.states(), payload.paints());
			}
		});
		// Poses : par le simulateur de latence des tests (P8, lot E ; inactif par défaut : livrées tout de suite).
		ClientPlayNetworking.registerGlobalReceiver(ShipPosePayload.TYPE, (payload, context) ->
			ClientLatencySimulator.incoming(() -> receivePose(context.client(), payload)));
		// Propulseurs muets et bridés (effets de poussée) : par le même simulateur, comme les poses ; rejoués au chargement du vaisseau.
		ClientPlayNetworking.registerGlobalReceiver(ShipThrusterMutesPayload.TYPE, (payload, context) ->
			ClientLatencySimulator.incoming(() -> receiveMutes(context.client(), payload)));

		ClientPlayNetworking.registerGlobalReceiver(ShipSeatsPayload.TYPE, (payload, context) -> {
			ShipEntity ship = findShip(context.client(), payload.shipId());
			if (ship == null) {
				defer(payload.shipId(), payload);
			} else {
				ship.applySeats(payload.passengerIds(), payload.seats());
			}
		});
		ClientPlayNetworking.registerGlobalReceiver(PilotStatusPayload.TYPE, (payload, context) -> ClientPilotStatus.accept(payload));
		// Champs de gravité artificielle à bord (P6b) ; une table invalide (trop de champs) est ignorée.
		ClientPlayNetworking.registerGlobalReceiver(ShipGravityFieldsPayload.TYPE, (payload, context) -> {
			if (!payload.valid()) {
				return;
			}
			ShipEntity ship = findShip(context.client(), payload.shipId());
			if (ship == null) {
				defer(payload.shipId(), payload);
			} else {
				ship.gravityFields().replaceAll(payload.fields());
			}
		});

		ClientEntityEvents.ENTITY_LOAD.register((entity, level) -> {
			if (entity instanceof ShipEntity ship) {
				ship.setClientExtension(new ClientShipState(ship));
				ShipManager.onShipLoaded(ship);
				replayPending(ship);
			}
		});
		ClientEntityEvents.ENTITY_UNLOAD.register((entity, level) -> {
			if (entity instanceof ShipEntity ship) {
				if (ship.getClientExtension() instanceof ClientShipState state) {
					// Changement de dimension : le maillage est repris par la nouvelle instance (ShipMeshCache).
					state.setAsideMesh(ship);
				}
				ShipManager.onShipUnloaded(ship);
				PENDING.remove(ship.getId());
			}
		});
		ClientPlayConnectionEvents.JOIN.register((listener, sender, client) -> {
			PENDING.clear();
			ClientPilotStatus.clear();
			ClientLatencySimulator.clear();
		});
		// Peut être appelé hors du thread client : on y renvoie le nettoyage.
		ClientPlayConnectionEvents.DISCONNECT.register((listener, client) -> client.execute(() -> {
			PENDING.clear();
			ClientPilotStatus.clear();
			ShipMeshCache.clear();
			ClientLatencySimulator.clear();
		}));
		// Changement de dimension (ou de monde) : identifiants d'entité caducs, et le HUD ne doit pas montrer l'état d'un
		// vaisseau resté dans l'autre niveau.
		ClientLevelEvents.AFTER_CLIENT_LEVEL_CHANGE.register((client, level) -> {
			PENDING.clear();
			ClientPilotStatus.clear();
			PassengerLook.clear();
			ClientLatencySimulator.clear();
		});
	}

	/** Pose reçue : tampon d'instantanés du vaisseau, puis prédiction du pilote (référence et accusé, P8 lot E). */
	private static void receivePose(Minecraft client, ShipPosePayload payload) {
		ShipEntity ship = findShip(client, payload.entityId());
		if (ship == null) {
			defer(payload.entityId(), payload);
		} else if (ship.getClientExtension() instanceof ClientShipState state) {
			state.addSnapshot(payload);
			ClientShipPrediction.onPose(ship, payload);
			ClientWheels.onPose(ship, payload);
			ClientThrust.onPose(ship, payload);
		}
	}

	/**
	 * Listes des propulseurs muets et bridés : appliquées, ou gardées jusqu'au chargement du vaisseau (effets coupés ou paquet
	 * invalide : ignorées).
	 */
	private static void receiveMutes(Minecraft client, ShipThrusterMutesPayload payload) {
		if (!ClientThrust.accepts(payload)) {
			return;
		}
		ShipEntity ship = findShip(client, payload.shipId());
		if (ship == null) {
			defer(payload.shipId(), payload);
		} else {
			ClientThrust.onMutes(ship, payload);
		}
	}

	private static @Nullable ShipEntity findShip(Minecraft client, int entityId) {
		ClientLevel level = client.level;
		return level != null && level.getEntity(entityId) instanceof ShipEntity ship ? ship : null;
	}

	private static void defer(int entityId, CustomPacketPayload payload) {
		PENDING.compute(entityId, (id, pending) -> {
			List<CustomPacketPayload> list = pending != null ? pending : new ArrayList<>();
			if (list.size() < MAX_PENDING_PER_SHIP) {
				list.add(payload);
			}
			return list;
		});
	}

	private static void replayPending(ShipEntity ship) {
		List<CustomPacketPayload> pending = PENDING.remove(ship.getId());
		if (pending == null) {
			return;
		}
		for (CustomPacketPayload payload : pending) {
			switch (payload) {
				case ShipContentsPayload contents -> ship.applyContents(contents.decode(), contents.seedOrigin());
				case ShipBlockDeltaPayload delta -> ship.applyBlockChanges(delta.positions(), delta.states(), delta.paints());
				case ShipPosePayload pose -> {
					((ClientShipState) ship.getClientExtension()).addSnapshot(pose);
					ClientShipPrediction.onPose(ship, pose);
					ClientWheels.onPose(ship, pose);
					ClientThrust.onPose(ship, pose);
				}
				case ShipSeatsPayload seats -> ship.applySeats(seats.passengerIds(), seats.seats());
				case ShipGravityFieldsPayload fields -> ship.gravityFields().replaceAll(fields.fields());
				case ShipThrusterMutesPayload mutes -> ClientThrust.onMutes(ship, mutes);
				default -> {
				}
			}
		}
	}
}
