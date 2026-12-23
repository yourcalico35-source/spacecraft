package com.spacecraft.pressure;

import com.spacecraft.SpaceCraft;
import net.minecraft.core.registries.Registries;
import net.minecraft.tags.TagKey;
import net.minecraft.world.level.block.Block;

/**
 * Tags d'étanchéité (surchargeables par datapack) : ils l'emportent sur la forme de collision (P7_DESIGN §3.5).
 * {@link #AIRTIGHT} fait d'une case une paroi (vitres : cloison au milieu de la case, que le modèle à la case ne peut pas
 * représenter) ; {@link #NOT_AIRTIGHT} la rend traversable (feuilles, tapis, échelle : une face pleine par leur forme,
 * mais qui ne doit pas fermer une pièce).
 */
public final class PressureTags {
	public static final TagKey<Block> AIRTIGHT = TagKey.create(Registries.BLOCK, SpaceCraft.id("airtight"));
	public static final TagKey<Block> NOT_AIRTIGHT = TagKey.create(Registries.BLOCK, SpaceCraft.id("not_airtight"));

	private PressureTags() {
	}
}
