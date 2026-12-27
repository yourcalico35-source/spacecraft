package com.spacecraft.registry;

import com.spacecraft.SpaceCraft;
import com.spacecraft.combat.MissileEntity;
import com.spacecraft.seat.WorldSeatEntity;
import com.spacecraft.ship.ShipEntity;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MobCategory;

/** Types d'entités du mod. */
public final class ModEntities {
	public static final ResourceKey<EntityType<?>> SHIP_KEY = ResourceKey.create(Registries.ENTITY_TYPE, SpaceCraft.id("ship"));

	/**
	 * Vaisseau : petite boîte (la taille réelle est gérée par le vaisseau lui-même), suivi large, non invocable
	 * par /summon (un vaisseau vide n'a pas de sens). La pose ne passe que par {@code ShipPosePayload} : les
	 * paquets de mouvement vanilla sont coupés (intervalle infini, comme les nuages d'effets) et le client ignore
	 * les positions vanilla une fois la première pose reçue.
	 */
	public static final EntityType<ShipEntity> SHIP = Registry.register(BuiltInRegistries.ENTITY_TYPE, SHIP_KEY,
		EntityType.Builder.<ShipEntity>of(ShipEntity::new, MobCategory.MISC)
			.sized(1.0F, 1.0F)
			.clientTrackingRange(16)
			.updateInterval(Integer.MAX_VALUE)
			.noSummon()
			.noLootTable()
			.fireImmune()
			.build(SHIP_KEY));

	public static final ResourceKey<EntityType<?>> MISSILE_KEY = ResourceKey.create(Registries.ENTITY_TYPE, SpaceCraft.id("missile"));

	/**
	 * Missile du lance-missiles (P9, lot 4) : petite boîte, suivi à 128 blocs, recalé toutes les 5 ticks (le client intègre le
	 * même mouvement entre deux recalages), non invocable (il n'a de sens que tiré par une arme), jamais sauvegardé.
	 */
	public static final EntityType<MissileEntity> MISSILE = Registry.register(BuiltInRegistries.ENTITY_TYPE, MISSILE_KEY,
		EntityType.Builder.<MissileEntity>of(MissileEntity::new, MobCategory.MISC)
			.sized(0.3F, 0.3F)
			.clientTrackingRange(8)
			.updateInterval(5)
			.noSummon()
			.noLootTable()
			.fireImmune()
			.build(MISSILE_KEY));

	public static final ResourceKey<EntityType<?>> WORLD_SEAT_KEY = ResourceKey.create(Registries.ENTITY_TYPE, SpaceCraft.id("world_seat"));

	/**
	 * Monture invisible d'un siège de commande de la grille du monde (poste ou siège de pilotage) : minuscule, suivie aussi loin
	 * qu'un bateau (le joueur assis est dessiné à sa place), immobile (paquets de mouvement coupés, comme le vaisseau), non
	 * invocable, jamais sauvegardée ({@link WorldSeatEntity#shouldBeSaved}). Le type reste sérialisable : vanilla refuse qu'un
	 * joueur monte une entité qui ne l'est pas.
	 */
	public static final EntityType<WorldSeatEntity> WORLD_SEAT = Registry.register(BuiltInRegistries.ENTITY_TYPE, WORLD_SEAT_KEY,
		EntityType.Builder.<WorldSeatEntity>of(WorldSeatEntity::new, MobCategory.MISC)
			.sized(0.25F, 0.25F)
			.clientTrackingRange(10)
			.updateInterval(Integer.MAX_VALUE)
			.noSummon()
			.noLootTable()
			.fireImmune()
			.build(WORLD_SEAT_KEY));

	private ModEntities() {
	}

	/**
	 * Une entité de ce type ne doit pas naître pour cette raison : vaisseau, missile et monture de siège ne sont créés que par le mod
	 * et relus du disque, jamais tirés d'un objet (œuf d'apparition, seau, distributeur) ni d'un générateur. Un vaisseau y arriverait
	 * avec un contenu choisi par le porteur de l'objet, ou vide. Consulté par {@code EntityTypeMixin} ; une ruche, elle, crée ses
	 * occupants sous la raison d'une relecture du disque ({@code LOAD}) : elle est arrêtée à part ({@code BeehiveOccupantMixin}).
	 */
	public static boolean refusesSpawn(EntityType<?> type, EntitySpawnReason reason) {
		return switch (reason) {
			case SPAWN_ITEM_USE, DISPENSER, BUCKET, SPAWNER, TRIAL_SPAWNER -> isOwn(type);
			default -> false;
		};
	}

	/** Type d'entité du mod : vaisseau, missile ou monture de siège. */
	public static boolean isOwn(EntityType<?> type) {
		return type == SHIP || type == MISSILE || type == WORLD_SEAT;
	}

	/** Force le chargement de la classe, donc l'enregistrement de ses champs statiques. */
	public static void initialize() {
	}
}
