package com.spacecraft.content.blockentity;

import com.spacecraft.content.block.logic.SensorBlock;
import com.spacecraft.logic.SensorBlockEntity;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Mise à niveau du NBT brut d'une block entity gardé hors d'un chunk (stockage d'un vaisseau, {@code ShipBlockStorage}) : à bord, le
 * NBT reste tel quel jusqu'à l'instanciation de la block entity, et un désassemblage ou une fusion le relit avec un état déjà tourné.
 * Une conversion qui dépend de l'état où le NBT a été sauvegardé doit donc être faite au décodage, avec cet état-là.
 *
 * <p>Aujourd'hui : repère des étendues du capteur (FACING_ROLL_DESIGN, {@link SensorBlockEntity#upgradeLegacyTag}).
 */
public final class LegacyBlockEntityData {
	private LegacyBlockEntityData() {
	}

	/**
	 * NBT à jour pour l'état {@code state} où il a été sauvegardé : {@code data} lui-même s'il n'y a rien à convertir, sinon une copie
	 * convertie (le NBT d'origine n'est jamais modifié).
	 */
	public static CompoundTag upgrade(BlockState state, CompoundTag data) {
		if (state.getBlock() instanceof SensorBlock && !data.contains(SensorBlockEntity.FRAME_KEY)) {
			CompoundTag upgraded = data.copy();
			SensorBlockEntity.upgradeLegacyTag(state, upgraded);
			return upgraded;
		}
		return data;
	}
}
