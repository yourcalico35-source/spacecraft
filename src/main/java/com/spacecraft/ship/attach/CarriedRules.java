package com.spacecraft.ship.attach;

import com.spacecraft.registry.ModTags;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.dock.ConnectorEject;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ambient.AmbientCreature;
import net.minecraft.world.entity.animal.AgeableWaterCreature;
import net.minecraft.world.entity.animal.allay.Allay;
import net.minecraft.world.entity.animal.bee.Bee;
import net.minecraft.world.entity.animal.fish.WaterAnimal;
import net.minecraft.world.entity.animal.happyghast.HappyGhast;
import net.minecraft.world.entity.animal.nautilus.AbstractNautilus;
import net.minecraft.world.entity.animal.parrot.Parrot;
import net.minecraft.world.entity.boss.enderdragon.EnderDragon;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.monster.Ghast;
import net.minecraft.world.entity.monster.Guardian;
import net.minecraft.world.entity.monster.Phantom;
import net.minecraft.world.entity.player.Player;

/**
 * Entités embarquées (P8, lot D, P8_DESIGN §7.2) : qui peut être porté par un vaisseau en dehors des joueurs (P3).
 * <ul>
 *   <li>objets au sol ({@link ItemEntity}) : pas local simplifié ({@link CarriedItemMotion}) ;</li>
 *   <li>créatures terrestres ({@link Mob}) et porte-armures : pas local par {@code LivingEntity#travel} (mixin C4a) ;
 *       exclus, parce qu'ils volent, nagent ou redéfinissent {@code travel} sans {@code super} : animaux volants
 *       ({@link Bee}, {@link Parrot}), chauves-souris ({@link AmbientCreature}), animaux aquatiques ({@link WaterAnimal},
 *       {@link AgeableWaterCreature}, nautiles, gardiens), fantômes (ghast, happy ghast), phantoms, allays, dragon ;</li>
 *   <li>exclus en plus, à l'instant de l'attache : passagers, montures qui portent un passager, entités sans physique
 *       ({@code noPhysics}), morts, et le tag d'entités {@code spacecraft:not_carriable} (dragon, wither, shulker par
 *       défaut ; surchargeable par paquet de données).</li>
 * </ul>
 * Le genre d'une classe est calculé une fois ({@link ClassValue}) : la règle est lue à chaque contact par le dessus.
 */
public final class CarriedRules {
	/** Genre d'entité embarquée. */
	public enum Kind {
		/** Non embarquable (joueur, vaisseau, projectile, véhicule, créature volante ou aquatique…). */
		NONE,
		/** Objet au sol. */
		ITEM,
		/** Créature terrestre ou porte-armure. */
		MOB
	}

	private static final ClassValue<Kind> KINDS = new ClassValue<>() {
		@Override
		protected Kind computeValue(Class<?> type) {
			return classify(type);
		}
	};

	private CarriedRules() {
	}

	/** Genre d'une classe d'entité (pur, sans instance : JUnit). */
	public static Kind kindOf(Class<? extends Entity> type) {
		return KINDS.get(type);
	}

	/** Genre de l'entité, d'après sa classe seulement. */
	public static Kind kindOf(Entity entity) {
		return KINDS.get(entity.getClass());
	}

	private static Kind classify(Class<?> type) {
		if (ItemEntity.class.isAssignableFrom(type)) {
			return Kind.ITEM;
		}
		if (ArmorStand.class.isAssignableFrom(type)) {
			return Kind.MOB;
		}
		if (!Mob.class.isAssignableFrom(type) || Player.class.isAssignableFrom(type) || ShipEntity.class.isAssignableFrom(type)) {
			return Kind.NONE;
		}
		if (Bee.class.isAssignableFrom(type) || Parrot.class.isAssignableFrom(type) || AmbientCreature.class.isAssignableFrom(type) || WaterAnimal.class.isAssignableFrom(type)
			|| AgeableWaterCreature.class.isAssignableFrom(type) || AbstractNautilus.class.isAssignableFrom(type) || Guardian.class.isAssignableFrom(type)
			|| Ghast.class.isAssignableFrom(type) || HappyGhast.class.isAssignableFrom(type) || Phantom.class.isAssignableFrom(type)
			|| Allay.class.isAssignableFrom(type) || EnderDragon.class.isAssignableFrom(type)) {
			return Kind.NONE;
		}
		return Kind.MOB;
	}

	/**
	 * Règle d'état (pure) : une entité d'un genre embarquable l'est si elle est vivante, n'est ni passager ni monture
	 * portant un passager, a une physique, et n'est pas exclue (tag {@code not_carriable}, objet tout juste éjecté par un connecteur).
	 */
	public static boolean eligible(Kind kind, boolean alive, boolean passenger, boolean carriesPassenger, boolean noPhysics, boolean tagged) {
		return kind != Kind.NONE && alive && !passenger && !carriesPassenger && !noPhysics && !tagged;
	}

	/** Genre de l'entité si elle peut être embarquée maintenant, sinon {@link Kind#NONE}. */
	public static Kind eligibleKind(Entity entity) {
		Kind kind = kindOf(entity);
		if (kind == Kind.NONE) {
			return kind;
		}
		boolean alive = entity.isAlive() && !(entity instanceof LivingEntity living && living.isDeadOrDying());
		// Objet tout juste éjecté par un connecteur (mode Éjecter) : laissé derrière, comme une entité du tag not_carriable.
		boolean excluded = entity.is(ModTags.NOT_CARRIABLE) || ConnectorEject.freshlyEjected(entity);
		return eligible(kind, alive, entity.isPassenger(), entity.isVehicle(), entity.noPhysics, excluded) ? kind : Kind.NONE;
	}
}
