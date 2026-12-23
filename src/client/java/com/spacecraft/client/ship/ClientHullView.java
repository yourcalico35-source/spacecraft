package com.spacecraft.client.ship;

import com.spacecraft.network.payload.ShipViewPayload;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.attach.AttachSettings;
import com.spacecraft.ship.math.ShipTransform;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Vue des vaisseaux proches annoncée au serveur par le joueur local non attaché ({@link ShipViewPayload}, audit du 2026-12-05, 1.H2,
 * sixième et septième passages) : pour chaque vaisseau à moins de {@link AttachSettings#hullViewRadius} blocs de sa boîte, dont la
 * pose a été lue au moins une fois, la description exacte de la pose échantillonnée de ses instantanés
 * ({@link ClientShipState#viewTick}, {@link ClientShipState#viewExtrapolation}, {@link ClientShipState#resyncs}), les
 * {@link ShipViewPayload#MAX_ENTRIES} plus proches. Envoyée par {@link ClientAttachment#sendPosition} juste avant la position
 * vanilla, à chaque tick où il n'est pas attaché (et au tick d'un détachement) : le serveur rejoue à ces poses la poussée des coques
 * et les collisions de ce tick. Rien n'est envoyé loin de tout vaisseau.
 * <ul>
 *   <li>Le tick d'interaction n'est pas pris : au tick d'un détachement du vaisseau piloté, il vaudrait le tick serveur estimé de la
 *       prédiction et relèverait le plancher du serveur au-dessus de la tête de lecture.</li>
 *   <li>Fondu de la prédiction : après le détachement d'un vaisseau piloté, sa pose affichée passe en quelques ticks de la pose
 *       prédite à celle de la tête de lecture ({@code ClientShipState} : surcharges de pose). Pendant ce fondu, l'entrée annoncée
 *       décrit la tête de lecture, pas le mélange affiché : le serveur juge une pose voisine, pas la même (limite documentée,
 *       docs/P3_DESIGN.md §20.3) ; c'est le vaisseau que le joueur vient de quitter, dont il s'éloigne.</li>
 *   <li>Les vaisseaux au repos (garés, endormis, ancrés) sont annoncés aussi, bien que le serveur ne les juge pas : un vaisseau se
 *       réveille à tout tick, et sa première pose en mouvement doit trouver un plancher et une horloge déjà tenus (sinon elle partirait
 *       du repli). Coût borné : au plus huit entrées de 18 octets par tick, seulement près d'un vaisseau. Les vaisseaux en mouvement passent
 *       d'abord (huitième passage) : avec plus de huit vaisseaux proches, ce sont les vaisseaux au repos qui manquent.</li>
 * </ul>
 */
public final class ClientHullView {
	private ClientHullView() {
	}

	/** Annonce la vue des vaisseaux proches, s'il y en a. */
	public static void send(LocalPlayer local) {
		ShipManager ships = ShipManager.get(local.level());
		if (ships.size() == 0 || !ClientPlayNetworking.canSend(ShipViewPayload.TYPE)) {
			return;
		}
		AABB area = local.getBoundingBox().inflate(AttachSettings.hullViewRadius);
		if (!ships.anyIntersecting(area)) {
			return;
		}
		Vec3 center = local.getBoundingBox().getCenter();
		List<ShipEntity> seen = new ArrayList<>();
		for (ShipEntity ship : ships.intersecting(area)) {
			if (!ship.isUnreadable() && ship.getClientExtension() instanceof ClientShipState state && !Double.isNaN(state.viewTick())) {
				seen.add(ship);
			}
		}
		if (seen.isEmpty()) {
			return;
		}
		// Les vaisseaux en mouvement d'abord (huitième passage) : seuls ceux-là sont jugés ; un absent serait jugé à un tick déduit.
		seen.sort(Comparator.comparing((ShipEntity ship) -> !moving((ClientShipState) ship.getClientExtension()))
			.thenComparingDouble(ship -> ship.getWorldBounds().distanceToSqr(center)));
		List<ShipViewPayload.Entry> entries = new ArrayList<>(Math.min(seen.size(), ShipViewPayload.MAX_ENTRIES));
		for (ShipEntity ship : seen.subList(0, Math.min(seen.size(), ShipViewPayload.MAX_ENTRIES))) {
			ClientShipState state = (ClientShipState) ship.getClientExtension();
			entries.add(new ShipViewPayload.Entry(ship.getId(), state.viewTick(), state.viewExtrapolation(), state.resyncs() & 0xFF));
		}
		ClientPlayNetworking.send(new ShipViewPayload(entries));
	}

	/**
	 * Pose d'un autre vaisseau comme obstacle d'une sortie de coque ({@code ShipPusher#exit}, neuvième passage, I-C) : celle que voit
	 * le client, en mouvement ou non (le serveur prend la même : pose d'arrivée d'un candidat, pose courante d'un vaisseau immobile sur
	 * la fenêtre du client) ; null pour un vaisseau sans état client.
	 */
	static @Nullable ShipTransform poseOf(ShipEntity ship) {
		return ship.getClientExtension() instanceof ClientShipState ? ship.getTransform() : null;
	}

	/** Le vaisseau bouge-t-il à la tête de lecture : vitesse échantillonnée, ou pose changée depuis le tick précédent ? */
	private static boolean moving(ClientShipState state) {
		return state.sampledVelocity().lengthSquared() > 0.0 || state.sampledAngularVelocity().lengthSquared() > 0.0
			|| !state.previousTransform().position().equals(state.currentTransform().position())
			|| !state.previousTransform().rotation().equals(state.currentTransform().rotation());
	}
}
