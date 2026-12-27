package com.spacecraft.ship.attach;

import com.spacecraft.ship.ShipEntity;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;
import java.util.function.Predicate;
import org.jspecify.annotations.Nullable;

/**
 * Points d'entrée que le code client installe au démarrage, pour que le code commun (mixins communs) n'ait aucune
 * référence à une classe client : le mouvement local du joueur attaché est simulé côté client seulement. Le contact
 * côté serveur ({@link #serverContact}) est posé par le code commun (entités embarquées, P8).
 */
public final class AttachmentHooks {
	/** Remplace {@code Player#travel} du joueur local ; renvoie vrai si le déplacement vanilla doit être annulé. */
	@FunctionalInterface
	public interface ClientTravelHandler {
		boolean travel(Player player, Vec3 input);
	}

	/** Gestionnaire client (null sur un serveur dédié). Écrit une fois à l'initialisation du client. */
	public static volatile @Nullable ClientTravelHandler client;

	/**
	 * Le saut vanilla du joueur local est-il retenu (dérive en apesanteur sans jetpack) ? Posé par le client (null sur un
	 * serveur dédié), lu par la garde du mixin C4b.
	 */
	public static volatile @Nullable Predicate<Player> clientJumpBlocked;

	/** Vrai si le saut de ce joueur est retenu côté client (dérive). */
	public static boolean jumpBlocked(Player player) {
		Predicate<Player> blocked = clientJumpBlocked;
		return blocked != null && blocked.test(player);
	}

	/**
	 * Le joueur local flotte-t-il, sans être coincé par une coque, comme en juge le serveur ({@link ShipEntityCollisions#poseBlocked}) ? Posé
	 * par le client (null sur un serveur dédié).
	 */
	public static volatile @Nullable Predicate<Player> clientFloats;

	/** Appui par le dessus d'une entité non attachée sur un vaisseau (collisions M1) ; le client y attache son joueur. */
	@FunctionalInterface
	public interface ContactListener {
		void onShipContact(Entity entity, ShipEntity ship);
	}

	/** Écouteur de contact (client), ou null. */
	public static volatile @Nullable ContactListener contact;

	/**
	 * Écouteur de contact côté serveur (P8, lot D : entités embarquées non joueurs), ou null. Les collisions M1 tournent
	 * sur les deux threads en solo (table commune) : un contact est remis à {@link #contact} pour une entité d'un niveau
	 * client, à celui-ci pour une entité d'un niveau serveur.
	 */
	public static volatile @Nullable ContactListener serverContact;

	/** Écouteur de contact du côté de l'entité (niveau client ou serveur), ou null. */
	public static @Nullable ContactListener contactListener(Entity entity) {
		return entity.level().isClientSide() ? contact : serverContact;
	}

	private AttachmentHooks() {
	}
}
