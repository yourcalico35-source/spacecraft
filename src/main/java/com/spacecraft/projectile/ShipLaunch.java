package com.spacecraft.projectile;

import com.spacecraft.mixin.ProjectileAccessor;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.attach.AttachFrames;
import com.spacecraft.ship.attach.ShipAttachable;
import com.spacecraft.ship.attach.ShipAttachment;
import com.spacecraft.ship.math.ShipTransform;
import java.util.UUID;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerEntityEvents;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Élan hérité d'un projectile tiré depuis un vaisseau (serveur, docs/PROJECTILES_DESIGN.md §7). Le porteur du tireur est le
 * vaisseau où il est attaché (debout, créature embarquée) ou son véhicule racine s'il s'agit d'un vaisseau (assis). Le projectile
 * part avec la vitesse du point du vaisseau où il naît, plus le mouvement du tireur relatif au vaisseau : il ne heurte pas la coque
 * de son tireur en sortant, et un vaisseau qui monte ne rattrape pas sa propre flèche.
 * <ul>
 *   <li>{@code Projectile#shootFromRotation} (arc, objets lancés : mixin C26, à la fin) : vanilla a ajouté
 *       {@code (k.x, auSol ? 0 : k.y, k.z)}, {@code k = source.getKnownMovement()} ; on le retire et on ajoute la vitesse du point
 *       et le mouvement relatif du tireur (attaché : sa vitesse locale tournée par la pose ; assis : rien).</li>
 *   <li>{@code Projectile#shoot} seul (arbalète, créatures) : vanilla n'ajoute rien ; à l'apparition du projectile neuf
 *       ({@code ENTITY_LOAD}, pas encore tiré), on ajoute la vitesse du point.</li>
 * </ul>
 * Un projectile traité est marqué ({@link Marked}) : rien n'est compté deux fois. La marque garde aussi le vaisseau que le tireur
 * occupe au lancer, le centre de sa boîte dans le repère de ce vaisseau ({@link #launchCenter}) et s'il y est assis : seul un
 * tireur assis voit le premier tick sauter la case de départ dans ce vaisseau-là ({@link ShipProjectiles}), et une perle n'arrive
 * « de l'intérieur » que sur lui, par un passage qui part de cette boîte ({@link PearlLandings}).
 *
 * <p>Dégâts des flèches (mixin C25d, {@link #impactSpeed}) : vanilla les tire de la vitesse dans le monde ; on prend la vitesse
 * relative au vaisseau qui porte la cible (attachée, assise ou embarquée). Entre deux membres d'un même équipage, l'élan hérité du
 * vaisseau ne compte pas ; une cible dans le monde garde la règle vanilla.
 */
public final class ShipLaunch {
	private ShipLaunch() {
	}

	/**
	 * Interface « duck » ajoutée à {@link Projectile} par mixin (C26) : élan déjà hérité ; vaisseau occupé par le tireur au lancer,
	 * centre de la boîte du tireur dans son repère et tireur assis (serveur ; perdus au rechargement : le projectile est alors traité
	 * comme tiré du dehors).
	 */
	public interface Marked {
		boolean spacecraft$launchInherited();

		void spacecraft$markLaunchInherited();

		@Nullable UUID spacecraft$launchShip();

		@Nullable Vec3 spacecraft$launchPoint();

		boolean spacecraft$launchSeated();

		void spacecraft$markLaunchShip(UUID ship, Vec3 localPoint, boolean seated);
	}

	/** Vaisseau que le tireur occupait au lancer (attaché ou assis), ou null. */
	public static @Nullable UUID launchShip(Projectile projectile) {
		return ((Marked) projectile).spacecraft$launchShip();
	}

	/** Centre de la boîte du tireur au lancer dans le repère de {@link #launchShip} ({@link #launchCenter}), ou null. */
	public static @Nullable Vec3 launchPoint(Projectile projectile) {
		return ((Marked) projectile).spacecraft$launchPoint();
	}

	/** Le tireur était-il assis dans {@link #launchShip} (son véhicule racine) au lancer ? */
	public static boolean launchSeated(Projectile projectile) {
		return ((Marked) projectile).spacecraft$launchSeated();
	}

	/** Inscription (initialisation du mod). */
	public static void register() {
		ServerEntityEvents.ENTITY_LOAD.register(ShipLaunch::onEntityLoad);
	}

	/**
	 * Vitesse corrigée (blocs par tick) : {@code delta} moins l'apport vanilla de {@code known} (verticale exclue au sol), plus la
	 * vitesse du point {@code pointVelocity} et le mouvement relatif du tireur {@code relative}.
	 */
	public static Vec3 corrected(Vec3 delta, Vec3 known, boolean onGround, Vec3 pointVelocity, Vec3 relative) {
		return delta.subtract(known.x, onGround ? 0.0 : known.y, known.z).add(pointVelocity).add(relative);
	}

	/** Mixin C26, à la fin de {@code Projectile#shootFromRotation} (serveur). */
	public static void afterShootFromRotation(Projectile projectile, Entity source) {
		if (!(projectile.level() instanceof ServerLevel) || !ShipProjectiles.handles(projectile) || marked(projectile)) {
			return;
		}
		ShipEntity carrier = carrier(source);
		if (carrier == null) {
			return;
		}
		ShipTransform pose = carrier.getTransform();
		Vec3 known = source.getKnownMovement();
		Vec3 point = AttachFrames.pointVelocityPerTick(carrier, pose, projectile.position());
		projectile.setDeltaMovement(corrected(projectile.getDeltaMovement(), known, source.onGround(), point, relative(source, pose)));
		mark(projectile, source, carrier, pose);
	}

	/** Projectile neuf (pas encore tiré, pas marqué) dont le tireur est à bord : vitesse du point ajoutée. */
	private static void onEntityLoad(Entity entity, ServerLevel level) {
		if (!(entity instanceof Projectile projectile) || !ShipProjectiles.handles(projectile) || marked(projectile)
			|| ((ProjectileAccessor) projectile).spacecraft$hasBeenShot()) {
			return;
		}
		Entity owner = projectile.getOwner();
		ShipEntity carrier = owner == null ? null : carrier(owner);
		if (carrier == null) {
			return;
		}
		ShipTransform pose = carrier.getTransform();
		projectile.setDeltaMovement(projectile.getDeltaMovement().add(AttachFrames.pointVelocityPerTick(carrier, pose, projectile.position())));
		mark(projectile, owner, carrier, pose);
	}

	private static boolean marked(Projectile projectile) {
		return ((Marked) projectile).spacecraft$launchInherited();
	}

	/** Élan hérité, vaisseau occupé, centre de la boîte du tireur dans son repère, tireur assis. */
	private static void mark(Projectile projectile, Entity source, ShipEntity carrier, ShipTransform pose) {
		Marked marked = (Marked) projectile;
		marked.spacecraft$markLaunchInherited();
		marked.spacecraft$markLaunchShip(carrier.getUUID(), launchCenter(source, pose), seated(source));
	}

	/**
	 * Centre de la boîte du tireur dans le repère du vaisseau (contre-revue, I-a) : pour une entité attachée, celui de sa boîte locale
	 * (pieds de son dernier placement plus la demi-hauteur, le long du haut local) ; sinon (assise, ou sur une monture embarquée), le centre de sa
	 * boîte du monde ramené dans ce repère. Pas le point de départ du projectile : l'œil moins 0,1 bloc vers le bas du monde sort de la
	 * boîte du tireur sur un vaisseau penché, et la boîte réduite centrée là entrait dans la paroi contre laquelle il se tenait.
	 */
	static Vec3 launchCenter(Entity source, ShipTransform pose) {
		ShipAttachment attachment = ShipAttachable.of(source);
		if (attachment != null && attachment.shipId >= 0) {
			return AttachFrames.localBox(source, attachment.placedFeet()).getCenter();
		}
		return pose.toLocal(source.getBoundingBox().getCenter());
	}

	/** Tireur assis dans un vaisseau (son véhicule racine) : son œil peut être dans le bloc du siège. */
	static boolean seated(Entity source) {
		return source.getRootVehicle() instanceof ShipEntity ship && ship != source;
	}

	/**
	 * Mixin C25d ({@code AbstractArrow#onHitEntity}, autour de {@code Vec3#length} de la vitesse) : vitesse d'impact de la flèche
	 * (blocs par tick) sur {@code target}, relative au vaisseau qui porte la cible ({@link #carrier}), au point d'impact ; sans
	 * vaisseau porteur, ou côté client, la vitesse dans le monde ({@code worldSpeed}, vanilla).
	 */
	public static double impactSpeed(Projectile arrow, Entity target, double worldSpeed) {
		if (!(arrow.level() instanceof ServerLevel)) {
			return worldSpeed;
		}
		ShipEntity carrier = carrier(target);
		if (carrier == null) {
			return worldSpeed;
		}
		Vec3 point = AttachFrames.pointVelocityPerTick(carrier, carrier.getTransform(), arrow.position());
		return arrow.getDeltaMovement().subtract(point).length();
	}

	/**
	 * Vaisseau qui porte l'entité : celui de son attache (debout, embarquée), sinon son véhicule racine s'il en est un (assise). Une
	 * monture n'est jamais embarquée (une créature montée est détachée, bateaux et wagonnets ne sont pas embarqués) : son cavalier
	 * n'a pas de porteur (troisième contre-revue, M-4).
	 */
	static @Nullable ShipEntity carrier(Entity source) {
		ShipAttachment attachment = ShipAttachable.of(source);
		if (attachment != null && attachment.shipId >= 0) {
			ShipEntity ship = ShipManager.get(source.level()).byId(attachment.shipId);
			return ship != null && !ship.isRemoved() && !ship.isUnreadable() ? ship : null;
		}
		return source.getRootVehicle() instanceof ShipEntity ship && ship != source && !ship.isRemoved() && !ship.isUnreadable() ? ship : null;
	}

	/**
	 * Mouvement du tireur relatif au vaisseau (blocs par tick, axes du monde) : pour une entité attachée (joueur debout, créature
	 * embarquée), sa vitesse locale du dernier pas accepté, tournée par la pose (celle que le placement écrit dans son
	 * {@code deltaMovement}) ; assis, rien. Pas tirée de {@code getKnownMovement}, qui date du dernier placement : la vitesse du
	 * vaisseau a pu changer depuis.
	 */
	private static Vec3 relative(Entity source, ShipTransform pose) {
		ShipAttachment attachment = ShipAttachable.of(source);
		return attachment == null ? Vec3.ZERO : pose.toWorldDir(attachment.velocity);
	}
}
