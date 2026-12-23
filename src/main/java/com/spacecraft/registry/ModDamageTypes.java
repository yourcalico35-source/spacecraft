package com.spacecraft.registry;

import com.spacecraft.SpaceCraft;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.damagesource.DamageType;

/**
 * Types de dégâts du mod, déclarés par les données ({@code data/spacecraft/damage_type}, produites par le datagen) :
 * seules les clés vivent ici.
 */
public final class ModDamageTypes {
	/** Asphyxie (manque d'oxygène) : comme la noyade, sans tenir compte de l'armure ni du bouclier. */
	public static final ResourceKey<DamageType> ASPHYXIATION = ResourceKey.create(Registries.DAMAGE_TYPE, SpaceCraft.id("asphyxiation"));
	/** Balle de gatling (P9, lot 4) : projectile, sans recul ni délai d'invulnérabilité (10 coups par seconde). */
	public static final ResourceKey<DamageType> BULLET = ResourceKey.create(Registries.DAMAGE_TYPE, SpaceCraft.id("bullet"));
	/** Explosion de missile (P9, lot 4). */
	public static final ResourceKey<DamageType> MISSILE = ResourceKey.create(Registries.DAMAGE_TYPE, SpaceCraft.id("missile"));
	/**
	 * Crash d'un vaisseau, pour ses occupants (COLLISION_DAMAGE.md §2.8) : comme une chute, sans tenir compte de l'armure (les
	 * enchantements de protection comptent), ni recul.
	 */
	public static final ResourceKey<DamageType> SHIP_CRASH = ResourceKey.create(Registries.DAMAGE_TYPE, SpaceCraft.id("ship_crash"));
	/**
	 * Choc du personnage contre un bloc ou une coque, en jetpack ou en dérive (COLLISION_DAMAGE.md §8) : une chute (tag
	 * {@code is_fall} : règle {@code fall_damage}, chute amortie, l'armure ne protège pas), sans recul.
	 */
	public static final ResourceKey<DamageType> IMPACT = ResourceKey.create(Registries.DAMAGE_TYPE, SpaceCraft.id("impact"));
	/**
	 * Flamme de propulseur (THRUSTER_DAMAGE_DESIGN §3.4, D7) : un feu (tag {@code is_fire} : Résistance au feu, mobs ignifugés,
	 * objets en netherite et règle {@code fire_damage} immunisent, comme en vanilla), sans recul, panique des animaux ; le présentoir
	 * encaisse 4 par coup sans s'allumer ({@code burns_armor_stands}). L'armure protège.
	 */
	public static final ResourceKey<DamageType> THRUSTER_FLAME = ResourceKey.create(Registries.DAMAGE_TYPE, SpaceCraft.id("thruster_flame"));

	private ModDamageTypes() {
	}
}
