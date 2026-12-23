package com.spacecraft.client.construction;

import com.spacecraft.client.ship.ClientShipState;
import com.spacecraft.content.block.Constructible;
import com.spacecraft.content.item.GrinderItem;
import com.spacecraft.content.item.HandDrillItem;
import com.spacecraft.content.item.HandToolItem;
import com.spacecraft.content.item.PaintGunItem;
import com.spacecraft.content.item.WelderItem;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.paint.PaintGunSettings;
import com.spacecraft.paint.Paintable;
import net.minecraft.client.Minecraft;
import net.minecraft.core.particles.BlockParticleOption;
import net.minecraft.core.particles.DustParticleOptions;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.SoundType;
import net.minecraft.world.phys.Vec3;

/**
 * Effets client des outils à main pour le joueur local (P4_DESIGN §6.9), au point d'impact (transformé par la pose du
 * vaisseau pour un bloc de vaisseau) : étincelles et petites flammes de la soudeuse, raclures de la meuleuse, débris de la
 * foreuse, et leurs sons. Les autres joueurs voient les effets envoyés par le serveur.
 */
final class ToolEffects {
	private ToolEffects() {
	}

	static void tick(Player player, ItemStack stack, HandToolItem tool, int elapsedTicks) {
		Minecraft minecraft = Minecraft.getInstance();
		if (player != minecraft.player || minecraft.level == null) {
			return;
		}
		ConstructionClient.Aim aim = ConstructionClient.aim(minecraft);
		if (aim == null) {
			return;
		}
		Level level = minecraft.level;
		RandomSource random = level.getRandom();
		Vec3 at = worldPoint(aim);
		if (tool instanceof HandDrillItem) {
			if (aim.ship() != null || aim.state().isAir()) {
				return;
			}
			for (int i = 0; i < 3; i++) {
				level.addParticle(new BlockParticleOption(ParticleTypes.BLOCK, aim.state()), at.x, at.y, at.z,
					random.nextGaussian() * 0.1, 0.1, random.nextGaussian() * 0.1);
			}
			if (elapsedTicks % 4 == 0) {
				SoundType sound = aim.state().getSoundType();
				level.playLocalSound(at.x, at.y, at.z, sound.getHitSound(), SoundSource.PLAYERS, 0.5F, sound.getPitch() * 0.7F, false);
			}
			return;
		}
		if (!Constructible.is(aim.state())) {
			return;
		}
		if (tool instanceof WelderItem && !BuildStage.isComplete(aim.state())) {
			for (int i = 0; i < 2; i++) {
				level.addParticle(ParticleTypes.ELECTRIC_SPARK, at.x, at.y, at.z, random.nextGaussian() * 0.08, random.nextDouble() * 0.08,
					random.nextGaussian() * 0.08);
			}
			if (elapsedTicks % 4 == 0) {
				level.addParticle(ParticleTypes.SMALL_FLAME, at.x, at.y, at.z, 0.0, 0.01, 0.0);
			}
			if (elapsedTicks % 6 == 0) {
				float pitch = 1.6F + random.nextFloat() * 0.3F;
				level.playLocalSound(at.x, at.y, at.z, SoundEvents.FIRECHARGE_USE, SoundSource.PLAYERS, 0.15F, pitch, false);
			}
		} else if (tool instanceof GrinderItem) {
			level.addParticle(ParticleTypes.SCRAPE, at.x, at.y, at.z, random.nextGaussian() * 0.5, random.nextDouble() * 0.5,
				random.nextGaussian() * 0.5);
			if (elapsedTicks % 2 == 0) {
				level.addParticle(ParticleTypes.CRIT, at.x, at.y, at.z, random.nextGaussian() * 0.2, random.nextDouble() * 0.2,
					random.nextGaussian() * 0.2);
			}
			if (elapsedTicks % 6 == 0) {
				float pitch = 1.2F + random.nextFloat() * 0.2F;
				level.playLocalSound(at.x, at.y, at.z, SoundEvents.GRINDSTONE_USE, SoundSource.PLAYERS, 0.3F, pitch, false);
			}
		} else if (tool instanceof PaintGunItem && Paintable.accepts(aim.state()) && !player.isSecondaryUseActive()) {
			PaintGunSettings settings = PaintGunItem.settings(stack);
			level.addParticle(new DustParticleOptions(settings.eraser() ? 0xC0C0C0 : settings.color(), 0.6F), at.x + random.nextGaussian() * 0.08,
				at.y + random.nextGaussian() * 0.08, at.z + random.nextGaussian() * 0.08, 0.0, 0.0, 0.0);
		}
	}

	private static Vec3 worldPoint(ConstructionClient.Aim aim) {
		if (aim.ship() == null) {
			return aim.hit();
		}
		if (aim.ship().getClientExtension() instanceof ClientShipState state) {
			return state.currentTransform().toWorld(aim.hit());
		}
		return aim.ship().getTransform().toWorld(aim.hit());
	}
}
