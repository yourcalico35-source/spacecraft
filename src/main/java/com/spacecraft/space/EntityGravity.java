package com.spacecraft.space;

import com.spacecraft.core.TestHooks;
import com.spacecraft.mixin.EntityGravityInvoker;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipFieldSum;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.ShipSettings;
import com.spacecraft.ship.attach.AttachSettings;
import com.spacecraft.ship.attach.ShipAttachable;
import com.spacecraft.ship.physics.GravityField;
import com.spacecraft.space.gravity.ArtificialGravity;
import com.spacecraft.space.gravity.ArtificialGravityIndex;
import com.spacecraft.space.gravity.FieldFallMotion;
import com.spacecraft.survival.SuitSettings;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.item.FallingBlockEntity;
import net.minecraft.world.entity.vehicle.VehicleEntity;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3d;
import org.joml.Vector3dc;
import org.jspecify.annotations.Nullable;

/**
 * Gravité des entités : la gravité vanilla de chacune (0,08 pour un joueur, 0,04 pour un objet…, {@link #base}) est multipliée par un
 * facteur naturel, fonction de la dimension et de l'altitude, auquel s'ajoutent les champs artificiels.
 * <ul>
 *   <li>overworld : 1 jusqu'à {@link ShipSettings#gravityFullUntilY}, puis décroissance linéaire jusqu'à 0 à
 *       {@link ShipSettings#orbitAltitudeY}, le même profil que les vaisseaux ({@link GravityField}) ;</li>
 *   <li>toutes les tranches de l'espace ({@link SpaceRules#isSpaceLike}) : {@link SuitSettings#spaceGravityFactor} (0 par
 *       défaut : apesanteur) ;</li>
 *   <li>toute autre dimension, y compris celles des autres mods : 1 (gravité vanilla intacte).</li>
 * </ul>
 * Gravité artificielle (P6b), au centre de la boîte de l'entité :
 * <ul>
 *   <li>générateurs du monde ({@link ArtificialGravityIndex}) : composante verticale seulement, atténuée par le facteur naturel,
 *       total ≥ 0 ({@link #worldFactor}) ;</li>
 *   <li>générateurs des vaisseaux ({@link ShipManager#fieldsAt}), pour une entité qui n'est à bord d'aucun : vecteur, quelle que soit
 *       l'inclinaison du vaisseau ({@link #felt}). La physique vanilla ne connaît que le bas : sa part vers le bas passe par
 *       {@code getGravity} (mixin M3, {@link #factor(Entity)}), le reste, de côté et vers le haut, par {@link #pullAside}. À bord, la
 *       physique locale prend tout ({@code ShipLocalGravity}) : rien n'est compté deux fois.</li>
 * </ul>
 * Garde du chemin chaud (toutes les entités, à chaque tick) : « le niveau n'a aucun champ », et, dès 0,5 g de gravité naturelle, où tout
 * champ est nul, aucune recherche de vaisseau.
 */
public final class EntityGravity {
	private static final Vector3dc UP = new Vector3d(0.0, 1.0, 0.0);

	private EntityGravity() {
	}

	/** Facteur naturel à l'altitude {@code y} de la dimension {@code dimension}, dans [0, 1]. */
	public static double factor(ResourceKey<Level> dimension, double y) {
		double forced = TestHooks.naturalGravity();
		if (!Double.isNaN(forced)) {
			// Facteur imposé par un environnement de test (jamais en jeu).
			return forced;
		}
		if (dimension == Level.OVERWORLD) {
			// Chemin rapide : sous le plafond de gravité pleine, aucun calcul.
			return y <= ShipSettings.gravityFullUntilY ? 1.0 : GravityField.altitudeFactor(y, ShipSettings.gravityFullUntilY, ShipSettings.orbitAltitudeY);
		}
		if (SpaceRules.isSpaceLike(dimension)) {
			return SuitSettings.spaceGravityFactor;
		}
		return 1.0;
	}

	/** Facteur naturel à la hauteur de l'entité. */
	public static double natural(Entity entity) {
		return factor(entity.level().dimension(), entity.getY());
	}

	/** Gravité vanilla de l'entité (blocs/tick²), sans aucun facteur ; nulle si elle est sans gravité. */
	public static double base(Entity entity) {
		return entity.isNoGravity() ? 0.0 : ((EntityGravityInvoker) entity).spacecraft$getDefaultGravity();
	}

	/**
	 * Facteur du monde, sans les champs des vaisseaux : {@code natural} ({@link #natural}), plus la composante verticale des générateurs du
	 * monde qui contiennent le centre de l'entité, atténuée par la gravité naturelle, jamais négatif.
	 */
	public static double worldFactor(Entity entity, double natural) {
		ArtificialGravityIndex index = ArtificialGravityIndex.get(entity.level());
		if (index == null) {
			return natural;
		}
		double vertical = index.verticalAt(entity.getX(), centerY(entity), entity.getZ());
		return vertical == 0.0 ? natural : ArtificialGravity.entityFactor(natural, vertical);
	}

	/**
	 * Facteur de {@code getGravity} (mixin M3), jamais négatif : la part vers le bas du monde de la gravité ressentie. Pour une entité à
	 * bord, le facteur du monde seul : sa physique locale ajoute les champs des vaisseaux ({@code ShipLocalGravity}).
	 */
	public static double factor(Entity entity) {
		double natural = natural(entity);
		double world = worldFactor(entity, natural);
		Vector3d total = ShipAttachable.isAttached(entity) ? null : total(entity, natural, world);
		return total == null ? world : Math.max(0.0, -total.y);
	}

	/**
	 * Gravité ressentie par une entité qui n'est pas à bord (blocs/tick², axes du monde, vers le bas ressenti) : naturelle, générateurs
	 * du monde et champs des vaisseaux qui contiennent son centre. À bord, c'est {@code ShipLocalGravity#at}, le même vecteur dans le
	 * repère du vaisseau.
	 */
	public static Vec3 felt(Entity entity) {
		double base = base(entity);
		double natural = natural(entity);
		double world = worldFactor(entity, natural);
		Vector3d total = total(entity, natural, world);
		if (total == null) {
			return base * world == 0.0 ? Vec3.ZERO : new Vec3(0.0, -base * world, 0.0);
		}
		return new Vec3(base * total.x, base * total.y, base * total.z);
	}

	/** Norme de {@link #felt} (blocs/tick²) : ce que {@code getGravity} ne dit pas d'un champ de côté ou vers le haut. */
	public static double feltStrength(Entity entity) {
		return felt(entity).length();
	}

	/** Comme {@link #feltStrength}, si l'entité, debout, avait ses pieds en {@code feet} (monde). */
	public static double feltStrengthAt(Entity entity, Vec3 feet) {
		double base = base(entity);
		double natural = factor(entity.level().dimension(), feet.y);
		double center = feet.y + entity.getBbHeight() * 0.5;
		ArtificialGravityIndex index = ArtificialGravityIndex.get(entity.level());
		double vertical = index == null ? 0.0 : index.verticalAt(feet.x, center, feet.z);
		double world = vertical == 0.0 ? natural : ArtificialGravity.entityFactor(natural, vertical);
		ShipFieldSum fields = shipFields(entity, natural, feet.x, center, feet.z, null);
		return base * (fields == null ? world : ArtificialGravity.combine(fields.vector(), UP, natural, world - natural).length());
	}

	/**
	 * Champs des vaisseaux au centre de l'entité, ou null s'il n'y en a aucun ou si la gravité naturelle les annule. Sans l'atténuation ;
	 * tampon à lire tout de suite ({@link ShipFieldSum}).
	 */
	public static @Nullable ShipFieldSum shipFields(Entity entity) {
		return shipFields(entity, natural(entity), entity.getX(), centerY(entity), entity.getZ(), null);
	}

	/** Comme {@link #shipFields(Entity)}, à un autre point du monde et sans les champs de {@code except}. */
	public static @Nullable ShipFieldSum shipFields(Entity entity, double natural, double x, double y, double z, @Nullable ShipEntity except) {
		return ArtificialGravity.attenuation(natural) == 0.0 ? null : ShipManager.get(entity.level()).fieldsAt(x, y, z, except);
	}

	/**
	 * Ajoute à la vitesse de l'entité un tick de la part de sa gravité que vanilla n'applique pas : de côté et vers le haut, dans le champ
	 * d'un vaisseau penché ou retourné ({@code Entity#applyGravity}, {@code LivingEntity#travel} ; joueur : au sol seulement,
	 * {@code ShipFieldFall}). Rien pour :
	 * <ul>
	 *   <li>une entité à bord : sa physique locale s'en charge ;</li>
	 *   <li>les véhicules, les montures, leurs passagers et le sable qui tombe : leur physique suppose le bas du monde ;</li>
	 *   <li>une entité dans un fluide ou en lévitation : vanilla y remplace la gravité par autre chose ;</li>
	 *   <li>une entité au sol que l'adhérence retient ({@link AttachSettings#grip}, comme à bord).</li>
	 * </ul>
	 */
	public static void pullAside(Entity entity) {
		// Le moins cher d'abord : la requête de champ en dernier.
		if (entity instanceof VehicleEntity || entity instanceof FallingBlockEntity || entity.isVehicle() || entity.isPassenger()
			|| ShipAttachable.isAttached(entity) || entity.isInWater() || entity.isInLava()) {
			return;
		}
		double base = base(entity);
		double natural = natural(entity);
		Vector3d total = base == 0.0 ? null : total(entity, natural, worldFactor(entity, natural));
		if (total == null) {
			return;
		}
		double side = Math.sqrt(total.x * total.x + total.z * total.z);
		double up = Math.max(0.0, total.y);
		if (side == 0.0 && up == 0.0) {
			// Droit vers le bas : vanilla a tout appliqué.
			return;
		}
		if (entity.onGround() && total.y < 0.0 && side <= AttachSettings.grip(ArtificialGravity.attenuation(natural)) * -total.y) {
			return;
		}
		if (entity instanceof LivingEntity living) {
			if (living.hasEffect(MobEffects.LEVITATION)) {
				return;
			}
			if (living.hasEffect(MobEffects.SLOW_FALLING)) {
				base = Math.min(base, FieldFallMotion.SLOW_FALLING_GRAVITY);
			}
		}
		entity.setDeltaMovement(entity.getDeltaMovement().add(base * total.x, base * up, base * total.z));
	}

	/** Gravité totale au centre de l'entité (en g, axes du monde ; tampon), ou null si aucun champ de vaisseau n'y agit. */
	private static @Nullable Vector3d total(Entity entity, double natural, double world) {
		ShipFieldSum fields = shipFields(entity, natural, entity.getX(), centerY(entity), entity.getZ(), null);
		return fields == null ? null : ArtificialGravity.combine(fields.vector(), UP, natural, world - natural);
	}

	private static double centerY(Entity entity) {
		return entity.getY() + entity.getBbHeight() * 0.5;
	}
}
