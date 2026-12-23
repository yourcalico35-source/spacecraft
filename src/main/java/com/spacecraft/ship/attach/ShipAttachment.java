package com.spacecraft.ship.attach;

import java.util.UUID;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Attache d'une entité à un vaisseau (vie à bord) : l'entité vit dans le repère local du vaisseau (coordonnées de
 * grille, le bloc {@code (x,y,z)} occupant {@code [x,x+1]³}), indépendant du centre de masse : poser ou casser un bloc
 * ne la déplace pas. Sa position monde en est déduite à chaque tick ({@code posMonde = T(pieds + hŒil·ŷ) − hŒil·ŷ}).
 *
 * <p>Simple conteneur mutable, porté par l'entité (champ « duck » {@link ShipAttachable}) : client et serveur ont
 * chacun le leur, sur leur thread. Vitesses en blocs par tick, angles en degrés, tous dans le repère local.
 */
public final class ShipAttachment {
	/** Vaisseau porteur : identifiant d'entité (réseau) et UUID (sauvegarde, reconnexion). */
	public final int shipId;
	public final UUID shipUuid;

	// --- Physique locale ------------------------------------------------------------------------
	/** Pieds (milieu du bas de la boîte), repère local. */
	public Vec3 feet;
	/** Vitesse relative au vaisseau, repère local, blocs/tick. */
	public Vec3 velocity = Vec3.ZERO;
	/** Regard local : lacet (0 = vers +Z local) et tangage, comme les angles vanilla. */
	public float yaw;
	public float pitch;
	public boolean onGround;
	public boolean horizontalCollision;
	public boolean minorHorizontalCollision;
	public boolean verticalCollision;
	/** Saut demandé par vanilla ({@code jumpFromGround} intercepté), appliqué au prochain pas local. */
	public boolean jumpRequested;
	/** Un saut a été appliqué pendant le dernier pas (statistiques côté serveur). */
	public boolean jumped;
	/** Chute en cours dans le repère local (blocs), remise à zéro à l'atterrissage. */
	public double localFall;
	/** Poussée du jetpack au dernier pas local (somme des axes, 0 s'il ne portait pas le joueur). */
	public float jetThrottle;

	// --- Rendu et animation ----------------------------------------------------------------------
	/** Pieds du tick précédent et du tick courant, interpolés au rendu avec la pose du vaisseau. */
	public Vec3 prevFeet;
	public Vec3 curFeet;
	/** Orientation locale du corps et de la tête (animation), valeurs précédentes pour l'interpolation. */
	public float bodyYaw;
	public float bodyYawO;
	public float headYaw;
	public float headYawO;
	/** Tangage local au rendu (tick courant et précédent). */
	public float renderPitch;
	public float pitchO;
	/** Distance locale parcourue au dernier tick (animation des jambes). */
	public float walkDistance;
	/** Distance cumulée et seuil du prochain bruit de pas (comme {@code Entity#moveDist}/{@code nextStep}). */
	public float stepDistance;
	public float nextStep = 1.0F;

	// --- Raccord avec vanilla --------------------------------------------------------------------
	/** Dernière valeur écrite dans {@code deltaMovement} (vitesse relative, axes monde) : un écart = impulsion reçue. */
	public Vec3 lastWrittenDelta = Vec3.ZERO;
	/** Dernière position monde imposée (détection d'un déplacement par un tiers, départ du balayage du joueur porté). */
	public Vec3 lastPlacedPosition;
	/** Tick serveur de {@link #lastPlacedPosition} (serveur : pose des autres vaisseaux au départ du balayage). */
	public long lastPlacedTick = Long.MIN_VALUE;
	/**
	 * Serveur : compteur de téléportations du vaisseau ({@code ShipEntity#teleportCount}) relevé à {@link #lastPlacedPosition} : s'il a
	 * changé, le placement suivant ne juge que l'arrivée.
	 */
	public int lastPlacedTeleports;
	/**
	 * Entité embarquée non joueur (P8) : {@code deltaMovement} vu au premier déplacement vanilla annulé du tick (mixin
	 * C1d), avant le frottement vanilla ; sert à isoler une impulsion reçue par un objet. Null s'il n'y en a pas eu.
	 */
	public @Nullable Vec3 preMoveDelta;

	public ShipAttachment(int shipId, UUID shipUuid, Vec3 feet, float yaw, float pitch) {
		this.shipId = shipId;
		this.shipUuid = shipUuid;
		this.feet = feet;
		this.prevFeet = feet;
		this.curFeet = feet;
		this.lastPlacedPosition = Vec3.ZERO;
		this.yaw = yaw;
		this.pitch = pitch;
		this.pitchO = pitch;
		this.renderPitch = pitch;
		this.bodyYaw = yaw;
		this.bodyYawO = yaw;
		this.headYaw = yaw;
		this.headYawO = yaw;
	}

	/** Pieds interpolés pour le rendu. */
	public Vec3 renderFeet(float partialTick) {
		return prevFeet.lerp(curFeet, partialTick);
	}
}
