package com.spacecraft.ship.attach;

import java.util.UUID;
import com.spacecraft.ship.assembly.LocalMapping;
import com.spacecraft.ship.math.ShipTransform;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.joml.Vector3d;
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
	/**
	 * Pieds (milieu du bas de la boîte), repère local. Client, créatures et objets : leur place. Joueur vu du serveur : ceux de son dernier
	 * pas accepté, d'où le suivant est rejoué ; un bloc du monde peut le retenir ailleurs. Pour savoir où il est : {@link #actualFeet}.
	 */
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
	/** Serveur : pieds locaux et pose du vaisseau de {@link #lastPlacedPosition} (corps du joueur porté, {@code CarrySweep#bodyCarried}). */
	public @Nullable Vec3 lastPlacedFeet;
	public @Nullable ShipTransform lastPlacedPose;
	/**
	 * Serveur : un bloc du monde retenait le joueur à {@link #lastPlacedPosition} : ses pieds annoncés ({@link #feet}) sont restés de l'autre
	 * côté (docs/TRAVERSEE_DESIGN.md).
	 */
	public boolean held;
	/**
	 * Serveur : au moins un pas accepté depuis {@link #lastPlacedPosition}, jugé contre ce vaisseau et le monde, pas encore contre les autres
	 * vaisseaux : le balayage de fin de tick le fera. D'ici là, {@link #feet} n'est pas un point de départ (docs/TRAVERSEE_DESIGN.md).
	 */
	public boolean unswept;
	/** Serveur : déplacement monde (blocs/tick) du dernier placement, sans la part que ce bloc a arrêtée (chocs du personnage). */
	public Vec3 placedMotion = Vec3.ZERO;
	/** Serveur : hauteur du joueur à {@link #lastPlacedPosition} (il se relève : sa boîte droite grandit). */
	public float lastPlacedHeight;
	/**
	 * Serveur : la boîte droite du joueur dans le monde mord un bloc du monde ou d'un autre vaisseau, alors que son corps, droit dans le
	 * vaisseau penché, est libre (docs/SUFFOCATION_DESIGN.md). Tant que c'est vrai, seul le corps est balayé, et il ne quitte le vaisseau
	 * que vers une place où sa boîte droite est libre.
	 */
	public boolean wedged;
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

	/**
	 * Pieds locaux de la place où l'entité se trouve : celle où un bloc du monde retient le joueur, sinon {@link #feet}. Tout code qui veut
	 * savoir où il est lit ceci ; seul le rejeu des pas d'un client lit {@link #feet}.
	 */
	public Vec3 actualFeet() {
		return held ? lastPlacedFeet : feet;
	}

	/** Comme {@link #actualFeet}, sans les pas du joueur que rien n'a encore balayés ({@link #unswept}) : sa dernière place jugée. */
	public Vec3 placedFeet() {
		return unswept ? lastPlacedFeet : actualFeet();
	}

	/**
	 * Pieds locaux d'où mesurer ce que l'entité peut atteindre à bord : {@link #actualFeet}, à {@link AttachSettings#maxStepPerTick} blocs au
	 * plus de {@link #placedFeet} (sept ticks de course : plus que ce qu'un réseau irrégulier groupe).
	 */
	public Vec3 reachFeet() {
		Vec3 placed = placedFeet();
		Vec3 steps = actualFeet().subtract(placed);
		double max = AttachSettings.maxStepPerTick;
		return steps.lengthSqr() <= max * max ? actualFeet() : placed.add(steps.normalize().scale(max));
	}

	/**
	 * Serveur, vaisseau fusionné ou scindé : cette attache reprend le dernier placement de {@code from}, exprimé dans le nouveau repère
	 * ({@code mapping}), sans déplacer le joueur. Le placement suivant est donc balayé d'où il se trouve, comme tout autre.
	 * {@code teleports} : compteur de téléportations du nouveau vaisseau à comparer à ce placement.
	 */
	void continuePlacement(ShipAttachment from, LocalMapping mapping, int teleports) {
		ShipTransform pose = from.lastPlacedPose;
		Vec3 center = mapping.apply(new Vec3(pose.centerOfMass().x(), pose.centerOfMass().y(), pose.centerOfMass().z()));
		lastPlacedPose = new ShipTransform(pose.position(), new Quaterniond(pose.rotation()).mul(mapping.rotation().toQuaternion().conjugate()),
			new Vector3d(center.x, center.y, center.z));
		lastPlacedFeet = mapping.apply(from.lastPlacedFeet);
		lastPlacedPosition = from.lastPlacedPosition;
		lastPlacedTick = from.lastPlacedTick;
		lastPlacedHeight = from.lastPlacedHeight;
		lastPlacedTeleports = teleports;
		placedMotion = from.placedMotion;
		held = from.held;
		unswept = from.unswept;
		wedged = from.wedged;
	}

	/** Pieds interpolés pour le rendu. */
	public Vec3 renderFeet(float partialTick) {
		return prevFeet.lerp(curFeet, partialTick);
	}
}
