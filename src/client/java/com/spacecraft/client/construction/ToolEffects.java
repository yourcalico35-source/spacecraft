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
import com.spacecraft.registry.SESound;
import net.minecraft.client.Minecraft;
import net.minecraft.core.particles.BlockParticleOption;
import net.minecraft.core.particles.DustParticleOptions;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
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
			playTool(level, at, SESound.HAND_DRILL, elapsedTicks);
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
			playTool(level, at, SESound.HAND_WELDER, elapsedTicks);
		} else if (tool instanceof GrinderItem) {
			level.addParticle(ParticleTypes.SCRAPE, at.x, at.y, at.z, random.nextGaussian() * 0.5, random.nextDouble() * 0.5,
				random.nextGaussian() * 0.5);
			if (elapsedTicks % 2 == 0) {
				level.addParticle(ParticleTypes.CRIT, at.x, at.y, at.z, random.nextGaussian() * 0.2, random.nextDouble() * 0.2,
					random.nextGaussian() * 0.2);
			}
			playTool(level, at, SESound.HAND_GRINDER, elapsedTicks);
		} else if (tool instanceof PaintGunItem && Paintable.accepts(aim.state()) && !player.isSecondaryUseActive()) {
			PaintGunSettings settings = PaintGunItem.settings(stack);
			level.addParticle(new DustParticleOptions(settings.eraser() ? 0xC0C0C0 : settings.color(), 0.6F), at.x + random.nextGaussian() * 0.08,
				at.y + random.nextGaussian() * 0.08, at.z + random.nextGaussian() * 0.08, 0.0, 0.0, 0.0);
		}
	}

	/** Son de l'outil au travail, à hauteur fixe : les fichiers s'enchaînent sans creux au pas de {@link SESound#TOOL_INTERVAL} ticks. */
	private static void playTool(Level level, Vec3 at, SESound sound, int elapsedTicks) {
		if (elapsedTicks % SESound.TOOL_INTERVAL == 0) {
			level.playLocalSound(at.x, at.y, at.z, sound.event(), SoundSource.PLAYERS, sound.volume(), sound.pitch(), false);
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
