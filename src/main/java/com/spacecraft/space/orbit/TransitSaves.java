package com.spacecraft.space.orbit;

import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipRegistry;
import com.spacecraft.ship.ShipSaves;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;

/**
 * Écriture sur disque d'un passage orbital (P6B_DESIGN §3.8), pour qu'un arrêt brutal ne perde ni ne double un vaisseau.
 * Un passage change deux chunks de deux dimensions : le départ (l'ancienne copie en sort) et l'arrivée (la nouvelle y
 * entre). Vanilla les écrit indépendamment : le chunk de départ, sans joueur ni ticket, se déchargeait (écrit sans le
 * vaisseau) bien avant la sauvegarde automatique qui écrit l'arrivée ; un plantage entre les deux perdait le vaisseau.
 * <ol>
 *   <li>Au passage ({@link #onTransferred}) : le chunk où le vaisseau est encore sur disque (son ancre, ou à défaut le chunk de
 *       départ) reste chargé jusqu'à l'écriture de la copie d'arrivée ({@link ShipSaves#onTransit}, qui généralise depuis l'audit
 *       de sécurité du 2026-12-05 ce qui était fait ici pour les seuls passages), et le registre des vaisseaux est écrit tout de
 *       suite avec la nouvelle époque en attente ({@code ShipRegistry#recordTransit}).</li>
 *   <li>Copie d'arrivée écrite, par la sauvegarde ({@code AFTER_SAVE}) ou à son déchargement (le chunk retenu est alors réécrit
 *       sans elle en fin de tick) : {@link ShipSaves} rend la retenue et note ici l'époque écrite ({@link #onWritten}).</li>
 *   <li>À la sauvegarde suivante (les écritures précédentes ont eu tout un cycle pour aboutir), ou tout de suite pour une
 *       sauvegarde complète ({@code flush} : arrêt, {@code save-all flush}) : l'attente du registre est levée
 *       ({@link #confirmWritten}, appelé par {@link ShipSaves#afterSave}).</li>
 * </ol>
 * Thread serveur ; rien n'est sauvegardé ici (après un redémarrage, l'attente encore inscrite au registre suffit).
 */
public final class TransitSaves {
	/** Copies d'arrivée écrites (époque) : l'attente du registre sera levée à la sauvegarde suivante. */
	private static final Map<UUID, Long> WRITTEN = new HashMap<>();

	private TransitSaves() {
	}

	public static void initialize() {
		ServerLifecycleEvents.SERVER_STOPPED.register(server -> WRITTEN.clear());
	}

	/** Passage réussi : le chunk où le vaisseau est encore sur disque reste chargé jusqu'à l'écriture de la copie d'arrivée. */
	public static void onTransferred(ServerLevel source, ChunkPos departure, ShipEntity arrived) {
		ShipSaves.onTransit(source, departure, arrived);
	}

	/**
	 * Une copie du vaisseau vient d'être écrite ({@link ShipSaves} : sauvegarde, déchargement, écriture immédiate) : si un passage
	 * l'attendait, son époque est notée, confirmée à la sauvegarde suivante.
	 */
	public static void onWritten(ShipEntity ship) {
		if (ship.level() instanceof ServerLevel level && ShipRegistry.get(level.getServer()).isTransitPending(ship.getUUID())) {
			WRITTEN.merge(ship.getUUID(), ship.transitEpoch(), Math::max);
		}
	}

	/** Chunk retenu pour ce vaisseau jusqu'à sa prochaine écriture (tests, débogage). */
	public static boolean holdsDeparture(UUID ship) {
		return !ShipSaves.holds(ship).isEmpty();
	}

	/** Lève l'attente du registre pour les copies écrites avant cette sauvegarde. */
	public static void confirmWritten(MinecraftServer server) {
		if (WRITTEN.isEmpty()) {
			return;
		}
		ShipRegistry registry = ShipRegistry.get(server);
		for (Map.Entry<UUID, Long> entry : WRITTEN.entrySet()) {
			registry.confirmTransit(entry.getKey(), entry.getValue());
		}
		WRITTEN.clear();
	}
}
