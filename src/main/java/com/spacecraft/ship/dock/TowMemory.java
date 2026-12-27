package com.spacecraft.ship.dock;

import com.spacecraft.combat.Shooter;
import com.spacecraft.combat.WeaponRules;
import com.spacecraft.grid.construction.GridDamage;
import com.spacecraft.ship.ShipEntity;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.minecraft.server.level.ServerLevel;

/**
 * Vaisseaux saisis par un autre équipage ({@link DockLink.LockMode#GRAB}) et qui les mène, une instance par {@link DockingService}. Tant que
 * le remorqueur conduit le groupe, il répond déjà de ses chocs ({@code GridDamage#driverOf}). Lâché, le vaisseau saisi garde l'élan qu'il
 * lui a donné : il en subit les suites comme un éperonnage dont le remorqueur est l'auteur ({@link GridDamage#onLetGo}).
 *
 * <p>« Lâché » se constate, quelle qu'en soit la cause : prise libérée ou arrachée, patin cassé, remorqueur détruit, désassemblé ou coupé du
 * patin qui tient encore. En fin de phase d'amarrage, avant que les vaisseaux ne bougent. Un verrou posé à la main par qui peut modifier le
 * vaisseau touché (propriétaire, allié, vaisseau public) n'est pas une saisie : rien n'est retenu. Armes actives ou partie solo
 * ({@link WeaponRules#sparesOthers}) : rien non plus, un vaisseau lâché s'écrase « à soi ».
 */
final class TowMemory {
	/** Le remorqueur (pilote compris) est relu au plus tous les tant de ticks. */
	private static final int REFRESH_TICKS = 20;

	/** Membre qui conduisait, responsables d'alors ({@link Shooter#chain}), tick de ce relevé, et dernier tick où il conduisait. */
	private record Tow(UUID driver, List<Shooter.Identity> by, long read, long last) {
	}

	private final Map<UUID, Tow> tows = new HashMap<>();

	void tick(ServerLevel level, List<ShipEntity> ships, DockingService service, long now) {
		if (!WeaponRules.sparesOthers(level)) {
			tows.clear();
			return;
		}
		for (ShipEntity ship : ships) {
			if (ship.dock().hasLinks() && isGrabbed(ship)) {
				note(level, ship, service, now);
			}
		}
		for (Iterator<Map.Entry<UUID, Tow>> iterator = tows.entrySet().iterator(); iterator.hasNext();) {
			Map.Entry<UUID, Tow> entry = iterator.next();
			if (entry.getValue().last() == now) {
				continue;
			}
			iterator.remove();
			ShipEntity released = service.loadedShip(entry.getKey());
			if (released != null) {
				GridDamage.onLetGo(released, entry.getValue().by());
			}
		}
	}

	private static boolean isGrabbed(ShipEntity ship) {
		for (DockLink link : ship.dock().links()) {
			if (link.mode() == DockLink.LockMode.GRAB && GearLinks.isHeldDeck(ship, link)) {
				return true;
			}
		}
		return false;
	}

	/** Le vaisseau saisi {@code ship} et ses têtes sont-ils conduits par un membre du groupe qui n'est pas des leurs ? Retenu alors. */
	private void note(ServerLevel level, ShipEntity ship, DockingService service, long now) {
		ShipCluster cluster = ship.dock().cluster();
		ShipEntity driver = cluster == null ? null : cluster.controlMember();
		if (driver == null || driver.isRemoved()) {
			return;
		}
		List<ShipEntity> construction = GrabScope.joined(ship, service::loadedShip);
		if (construction.contains(driver)) {
			return;
		}
		Tow known = tows.get(ship.getUUID());
		boolean stale = known == null || !known.driver().equals(driver.getUUID()) || now - known.read() >= REFRESH_TICKS || now < known.read();
		List<Shooter.Identity> by = stale ? GridDamage.blameOf(level, ship).chain() : known.by();
		Tow tow = new Tow(driver.getUUID(), by, stale ? now : known.read(), now);
		for (ShipEntity member : construction) {
			tows.put(member.getUUID(), tow);
		}
	}
}
