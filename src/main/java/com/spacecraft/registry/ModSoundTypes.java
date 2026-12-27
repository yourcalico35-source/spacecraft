package com.spacecraft.registry;

import net.minecraft.world.level.block.SoundType;

/**
 * Sons des matières du mod : pose, démontage, pas, frappe et chute (docs/BLOCK_SOUNDS_DESIGN.md §2). Même volume et hauteur 1 pour les trois :
 * le reste se règle dans {@code sounds.json} ({@link SESound}). Un bloc du mod prend une de ces trois matières ; seuls les minerais et les blocs de
 * minerai brut, de la roche, gardent les sons de Minecraft.
 */
public final class ModSoundTypes {
	/**
	 * Volume commun. Minecraft joue un pas à 0,15 fois ce volume, et {@code sounds.json} ne peut que baisser un son : 1,3 donne aux pas le
	 * niveau validé, et {@code sounds.json} ramène les autres gestes au leur.
	 */
	public static final float VOLUME = 1.3F;
	/** Armure légère et tout bloc fonctionnel. */
	public static final SoundType METAL = new SoundType(VOLUME, 1.0F, SESound.METAL_BREAK.event(), SESound.METAL_STEP.event(),
		SESound.METAL_PLACE.event(), SESound.METAL_HIT.event(), SESound.METAL_FALL.event());
	public static final SoundType HEAVY_ARMOR = new SoundType(VOLUME, 1.0F, SESound.HEAVY_ARMOR_BREAK.event(), SESound.HEAVY_ARMOR_STEP.event(),
		SESound.HEAVY_ARMOR_PLACE.event(), SESound.HEAVY_ARMOR_HIT.event(), SESound.HEAVY_ARMOR_FALL.event());
	/** Fenêtre et ses formes. */
	public static final SoundType ARMORED_GLASS = new SoundType(VOLUME, 1.0F, SESound.ARMORED_GLASS_BREAK.event(),
		SESound.ARMORED_GLASS_STEP.event(), SESound.ARMORED_GLASS_PLACE.event(), SESound.ARMORED_GLASS_HIT.event(),
		SESound.ARMORED_GLASS_FALL.event());

	private ModSoundTypes() {
	}
}
