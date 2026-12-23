package com.spacecraft.ship.dock;

import com.spacecraft.ship.ShipEntity;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import net.minecraft.world.entity.Entity;
import org.jspecify.annotations.Nullable;

/**
 * Constructions articulées d'une saisie par patin (remorquage, P8_DESIGN §5.6, revue du chantier, C1). Un vaisseau saisi emporte
 * avec lui tout ce qui lui est relié par des articulations ({@code JOINT}) ; la saisie ne vaut donc que pour un vaisseau qui
 * n'est la tête d'aucune articulation, avec ses têtes de proche en proche ({@link #carried}). Saisir la tête d'un rotor ou d'un
 * piston d'un autre vaisseau est refusé : son parent viendrait avec, hors de tout contrôle (choix de la revue, plus simple et plus
 * sûr que de vérifier tout le parent). Bornes : {@link DockingService#constructionLimit()} grilles, comme la touche P.
 */
final class GrabScope {
	private GrabScope() {
	}

	/**
	 * Vaisseaux utilisables du niveau de {@code ship}, par identifiant, comme {@code DockingService#loadedShip} : null s'il est
	 * absent, retiré, copie périmée ({@code isStaleCopy}) ou illisible, ou dans un autre niveau.
	 */
	static Function<UUID, @Nullable ShipEntity> resolver(ShipEntity ship) {
		return uuid -> {
			Entity entity = uuid == null ? null : ship.level().getEntity(uuid);
			return entity instanceof ShipEntity found && !found.isRemoved() && !found.isStaleCopy() && !found.isUnreadable()
				&& found.level() == ship.level() ? found : null;
		};
	}

	/**
	 * Construction articulée de {@code ship}, lui en premier : vaisseaux chargés reliés de proche en proche par des articulations,
	 * dans les deux sens (base vers tête et tête vers base) ; une base posée dans le monde ne relie rien.
	 */
	static List<ShipEntity> joined(ShipEntity ship, Function<UUID, @Nullable ShipEntity> resolve) {
		List<ShipEntity> result = new ArrayList<>();
		Set<ShipEntity> seen = Collections.newSetFromMap(new IdentityHashMap<>());
		result.add(ship);
		seen.add(ship);
		int limit = DockingService.constructionLimit();
		for (int i = 0; i < result.size() && result.size() < limit; i++) {
			for (DockLink link : result.get(i).dock().links()) {
				if (link.kind() == DockLink.Kind.JOINT && resolve.apply(link.other().shipOrNull()) instanceof ShipEntity other && seen.add(other)) {
					result.add(other);
				}
			}
		}
		return result;
	}

	/**
	 * Ce que la saisie de {@code root} emporte : lui et ses têtes, de proche en proche (liens {@code JOINT} portés côté base), ou
	 * null si ce n'est pas un arbre qui descend de {@code root} : {@code root} est la tête d'une articulation (vaisseau ou monde),
	 * une tête de l'arbre tient aussi à une base hors de l'arbre, une articulation n'a pas de géométrie (côté inconnu), une tête
	 * n'est pas chargée, ou la borne est dépassée.
	 */
	static @Nullable List<ShipEntity> carried(ShipEntity root, Function<UUID, @Nullable ShipEntity> resolve) {
		List<ShipEntity> result = new ArrayList<>();
		Set<ShipEntity> seen = Collections.newSetFromMap(new IdentityHashMap<>());
		result.add(root);
		seen.add(root);
		int limit = DockingService.constructionLimit();
		for (int i = 0; i < result.size(); i++) {
			ShipEntity member = result.get(i);
			for (DockLink link : member.dock().links()) {
				if (link.kind() != DockLink.Kind.JOINT) {
					continue;
				}
				if (link.joint() == null) {
					return null;
				}
				if (!link.joint().base()) {
					// Côté tête : la racine n'en a aucun ; les autres membres, seulement vers un parent de l'arbre (relu à la fin).
					if (member == root) {
						return null;
					}
					continue;
				}
				ShipEntity head = resolve.apply(link.other().shipOrNull());
				if (head == null) {
					return null;
				}
				if (seen.add(head)) {
					if (result.size() >= limit) {
						return null;
					}
					result.add(head);
				}
			}
		}
		// Chaque tête ne tient qu'à des bases de l'arbre (une tête à deux bases, l'une dehors, ferait venir l'autre côté).
		for (ShipEntity member : result) {
			for (DockLink link : member.dock().links()) {
				if (link.kind() == DockLink.Kind.JOINT && link.joint() != null && !link.joint().base()
					&& result.stream().noneMatch(ship -> ship.getUUID().equals(link.other().shipOrNull()))) {
					return null;
				}
			}
		}
		return result;
	}

	/**
	 * Têtes de {@code ship} dans le groupe, de proche en proche (liens {@code JOINT} portés côté base), lui exclu : ce qu'emporte la
	 * saisie de {@code ship} ({@code DockingService#grabbedFor}).
	 */
	static List<ShipEntity> heads(ShipEntity ship, Function<UUID, @Nullable ShipEntity> resolve) {
		List<ShipEntity> result = new ArrayList<>();
		Set<ShipEntity> seen = Collections.newSetFromMap(new IdentityHashMap<>());
		seen.add(ship);
		List<ShipEntity> queue = new ArrayList<>();
		queue.add(ship);
		int limit = DockingService.constructionLimit();
		for (int i = 0; i < queue.size() && result.size() < limit; i++) {
			for (DockLink link : queue.get(i).dock().links()) {
				if (link.kind() == DockLink.Kind.JOINT && link.joint() != null && link.joint().base()
					&& resolve.apply(link.other().shipOrNull()) instanceof ShipEntity head && seen.add(head)) {
					result.add(head);
					queue.add(head);
				}
			}
		}
		return result;
	}
}
