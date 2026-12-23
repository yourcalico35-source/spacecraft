package com.spacecraft.ship.attach;

import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipFieldSum;
import com.spacecraft.ship.math.ShipTransform;
import com.spacecraft.space.EntityGravity;
import com.spacecraft.space.gravity.ArtificialGravity;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3d;
import org.jspecify.annotations.Nullable;

/**
 * Gravité ressentie par une entité attachée, dans le repère local du vaisseau (blocs/tick², vecteur dirigé vers le
 * « bas » ressenti), commune au client et au serveur. C'est la gravité vanilla de l'entité ({@link EntityGravity#base} : 0,08 pour un
 * joueur) multipliée par la somme, dans ce repère, de :
 * <ul>
 *   <li>la gravité du monde ({@link EntityGravity#worldFactor} : naturelle, plus la composante verticale des générateurs du monde ; nulle
 *       en orbite et dans l'espace), {@code Rᵀ·(0,−1,0)}. Le pont « bas » suit donc le vaisseau tant qu'il reste peu incliné ; retourné,
 *       le joueur tombe vers le plafond ;</li>
 *   <li>les champs de bord (P6b) qui contiennent le centre de l'entité. Un générateur monté sur une paroi fait glisser le joueur vers
 *       elle, sans lui permettre d'y marcher (bottes magnétiques, P3) ;</li>
 *   <li>les champs des autres vaisseaux qui contiennent ce centre ({@code ShipManager#fieldsAt}) : à bord d'un vaisseau amarré ou voisin,
 *       sur la tête d'un rotor, on pèse vers le bas du générateur.</li>
 * </ul>
 * Champs atténués par la gravité naturelle à la hauteur de l'entité. Le plafond de 1 g vaut pour l'ensemble des champs artificiels
 * ({@link ArtificialGravity#combine}) : dans une station à générateur, un vaisseau à générateur ne double pas la gravité de ses passagers.
 * Même formule que hors des vaisseaux ({@link EntityGravity#felt}) : à l'attache, rien ne change pour un même centre. Celui d'un joueur
 * qui se redresse sur un pont penché bouge de 1,44 bloc au plus.
 */
public final class ShipLocalGravity {
	private ShipLocalGravity() {
	}

	/** Gravité locale de l'entité dont les pieds locaux sont {@code local}. */
	public static Vec3 at(ShipEntity ship, ShipTransform pose, Entity entity, Vec3 local) {
		double natural = EntityGravity.natural(entity);
		return at(ship, pose, entity, local, natural, otherFields(ship, pose, entity, local, natural));
	}

	/** Comme {@link #at}, sans les champs des autres vaisseaux : ce que l'entité pèserait à bord si le sien était seul. */
	public static Vec3 withoutOtherShips(ShipEntity ship, ShipTransform pose, Entity entity, Vec3 local) {
		return at(ship, pose, entity, local, EntityGravity.natural(entity), null);
	}

	private static Vec3 at(ShipEntity ship, ShipTransform pose, Entity entity, Vec3 local, double natural, @Nullable ShipFieldSum others) {
		double base = EntityGravity.base(entity);
		double world = EntityGravity.worldFactor(entity, natural);
		Vector3d sum = new Vector3d();
		boolean fields = ArtificialGravity.attenuation(natural) > 0.0 && ship.gravityFields().addSum(local.x, local.y + entity.getBbHeight() * 0.5, local.z, sum);
		if (others != null) {
			sum.add(pose.rotation().transformInverse(others.vector()));
			fields = true;
		}
		if (!fields) {
			double gravity = base * world;
			return gravity == 0.0 ? Vec3.ZERO : pose.toLocalDir(new Vec3(0.0, -gravity, 0.0));
		}
		Vector3d up = pose.rotation().transformInverse(new Vector3d(0.0, 1.0, 0.0));
		ArtificialGravity.combine(sum, up, natural, world - natural);
		return new Vec3(base * sum.x, base * sum.y, base * sum.z);
	}

	/** Champs des autres vaisseaux au centre de l'entité, là où son corps se trouve vraiment à bord, ou null. */
	private static @Nullable ShipFieldSum otherFields(ShipEntity ship, ShipTransform pose, Entity entity, Vec3 local, double natural) {
		Vec3 center = pose.toWorld(local.add(0.0, entity.getBbHeight() * 0.5, 0.0));
		return EntityGravity.shipFields(entity, natural, center.x, center.y, center.z, ship);
	}

	/**
	 * L'inclinaison du vaisseau laisse-t-elle l'entité s'attacher (hors jetpack) ? Au-delà de 60° entre son haut et celui du monde
	 * ({@link AttachSettings#attachMaxTiltCos}), une gravité venue d'ailleurs que du bord (celle du monde, le champ d'un autre vaisseau)
	 * ferait tomber l'entité du pont : refus. Sauf si aucune n'agit (dans l'espace, l'inclinaison par rapport au monde ne veut rien dire,
	 * champ de bord ou non, même celui d'un générateur mural), ou si le champ de bord l'emporte : gravité ressentie vers le pont, à moins
	 * de 60°.
	 */
	public static boolean tiltAllowsAttach(ShipEntity ship, ShipTransform pose, Entity entity, Vec3 local) {
		if (pose.toWorldDir(new Vec3(0.0, 1.0, 0.0)).y > AttachSettings.attachMaxTiltCos) {
			return true;
		}
		double natural = EntityGravity.natural(entity);
		if (EntityGravity.base(entity) * EntityGravity.worldFactor(entity, natural) == 0.0 && otherFields(ship, pose, entity, local, natural) == null) {
			return true;
		}
		return towardsDeck(at(ship, pose, entity, local));
	}

	/**
	 * Pont incliné de plus de 60° vers lequel l'entité tombe pourtant (gravité ressentie vers lui, à moins de 60°) : l'effet d'un champ de
	 * vaisseau.
	 */
	public static boolean pullsOntoDeck(ShipEntity ship, ShipTransform pose, Entity entity, Vec3 local) {
		if (pose.toWorldDir(new Vec3(0.0, 1.0, 0.0)).y > AttachSettings.attachMaxTiltCos) {
			return false;
		}
		Vec3 felt = at(ship, pose, entity, local);
		return felt.y < 0.0 && towardsDeck(felt);
	}

	/** Gravité locale à moins de 60° de la verticale du pont, ou nulle. */
	private static boolean towardsDeck(Vec3 felt) {
		return -felt.y >= AttachSettings.attachMaxTiltCos * felt.length();
	}
}
