package com.spacecraft.client.datagen;

import com.spacecraft.registry.ModDamageTypes;
import java.util.concurrent.CompletableFuture;
import net.fabricmc.fabric.api.datagen.v1.FabricPackOutput;
import net.fabricmc.fabric.api.datagen.v1.provider.FabricTagsProvider;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.Registries;
import net.minecraft.tags.DamageTypeTags;
import net.minecraft.world.damagesource.DamageType;

/**
 * Tags des types de dégâts du mod. L'asphyxie reprend ceux de la noyade vanilla ({@code DamageTypeTagsProvider}) : elle
 * ignore l'armure (donc le bouclier), ne secoue pas la caméra, ne repousse pas et traverse l'armure des loups ; elle
 * n'est pas une noyade ({@code is_drowning}).
 */
public class ModDamageTypeTagProvider extends FabricTagsProvider<DamageType> {
	public ModDamageTypeTagProvider(FabricPackOutput output, CompletableFuture<HolderLookup.Provider> registries) {
		super(output, Registries.DAMAGE_TYPE, registries);
	}

	@Override
	protected void addTags(HolderLookup.Provider registries) {
		builder(DamageTypeTags.BYPASSES_ARMOR).add(ModDamageTypes.ASPHYXIATION);
		builder(DamageTypeTags.NO_IMPACT).add(ModDamageTypes.ASPHYXIATION);
		builder(DamageTypeTags.NO_KNOCKBACK).add(ModDamageTypes.ASPHYXIATION);
		builder(DamageTypeTags.BYPASSES_WOLF_ARMOR).add(ModDamageTypes.ASPHYXIATION);
		// Armes (P9, lot 4) : la balle est un projectile (protection contre les projectiles, boucliers), sans recul ni délai
		// d'invulnérabilité (10 coups par seconde) ; le missile est une explosion (protection contre les explosions).
		builder(DamageTypeTags.IS_PROJECTILE).add(ModDamageTypes.BULLET);
		builder(DamageTypeTags.BYPASSES_COOLDOWN).add(ModDamageTypes.BULLET);
		builder(DamageTypeTags.NO_KNOCKBACK).add(ModDamageTypes.BULLET);
		builder(DamageTypeTags.IS_EXPLOSION).add(ModDamageTypes.MISSILE);
		// Crash d'un vaisseau : comme une chute (l'armure ne protège pas, les enchantements de protection oui), sans recul.
		builder(DamageTypeTags.BYPASSES_ARMOR).add(ModDamageTypes.SHIP_CRASH);
		builder(DamageTypeTags.NO_KNOCKBACK).add(ModDamageTypes.SHIP_CRASH);
		// Choc du personnage (COLLISION_DAMAGE.md §8) : une chute (règle fall_damage, chute amortie, armure inutile), sans recul.
		builder(DamageTypeTags.IS_FALL).add(ModDamageTypes.IMPACT);
		builder(DamageTypeTags.BYPASSES_ARMOR).add(ModDamageTypes.IMPACT);
		builder(DamageTypeTags.NO_KNOCKBACK).add(ModDamageTypes.IMPACT);
		// Flamme de propulseur (THRUSTER_DAMAGE_DESIGN D7) : un feu, sans recul, qui fait fuir les animaux ; le présentoir encaisse
		// 4 par coup sans s'allumer (pas ignites_armor_stands). Ni bypasses_armor ni bypasses_cooldown : armure et délai vanilla.
		builder(DamageTypeTags.IS_FIRE).add(ModDamageTypes.THRUSTER_FLAME);
		builder(DamageTypeTags.NO_KNOCKBACK).add(ModDamageTypes.THRUSTER_FLAME);
		builder(DamageTypeTags.PANIC_ENVIRONMENTAL_CAUSES).add(ModDamageTypes.THRUSTER_FLAME);
		builder(DamageTypeTags.BURNS_ARMOR_STANDS).add(ModDamageTypes.THRUSTER_FLAME);
	}
}
