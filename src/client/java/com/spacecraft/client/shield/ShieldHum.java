package com.spacecraft.client.shield;

import com.spacecraft.registry.SESound;
import com.spacecraft.shield.ShieldSound;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.resources.sounds.AbstractTickableSoundInstance;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Ronron des générateurs de bouclier (docs/SHIELD_FIELD_DESIGN.md, « Sons ») : une boucle par générateur qui tourne, posée sur son
 * vaisseau, avec un fondu à l'entrée et à la sortie. Seuls les plus proches s'entendent, au nombre de {@link ShieldSound#HUM}. Thread du client.
 */
final class ShieldHum {
	/** Au-delà, le son ne porte plus : il s'arrête un peu plus loin qu'il ne commence, pour ne pas hésiter à la limite. */
	private static final double START = SESound.SHIELD_HUM.range() + 1.0, STOP = START + 2.0;
	private static final int CHECK_TICKS = 5;
	private static final float FADE = 0.1F;
	private static final Map<ShieldRenderer.Key, Loop> LOOPS = new HashMap<>();

	private record Near(ShieldRenderer.Key key, Vec3 at, double distance) {
	}

	private ShieldHum() {
	}

	/** Générateurs entendus (tests). */
	static int playing() {
		return LOOPS.size();
	}

	/** Monde quitté ou changé. */
	static void clear() {
		LOOPS.values().forEach(loop -> loop.releasing = true);
		LOOPS.clear();
	}

	static void tick(ClientLevel level) {
		if (level.getGameTime() % CHECK_TICKS != 0) {
			return;
		}
		Minecraft minecraft = Minecraft.getInstance();
		Vec3 ear = minecraft.gameRenderer.mainCamera().position();
		List<Near> near = new ArrayList<>();
		for (ShieldRenderer.Key key : ShieldRenderer.keys()) {
			Vec3 at = ShieldRenderer.running(level, key);
			double reach = LOOPS.containsKey(key) ? STOP : START;
			if (at != null && at.distanceToSqr(ear) < reach * reach) {
				near.add(new Near(key, at, at.distanceToSqr(ear)));
			}
		}
		near.sort(Comparator.comparingDouble(Near::distance));
		List<Near> heard = near.subList(0, Math.min(near.size(), ShieldSound.HUM.max()));
		LOOPS.entrySet().removeIf(entry -> {
			// Arrêtée par le jeu lui-même (volume à zéro, ressources rechargées) : elle pourra repartir.
			boolean kept = heard.stream().anyMatch(each -> each.key.equals(entry.getKey())) && minecraft.getSoundManager().isActive(entry.getValue());
			entry.getValue().releasing |= !kept;
			return !kept;
		});
		for (Near each : heard) {
			if (!LOOPS.containsKey(each.key)) {
				Loop loop = new Loop(each.key, each.at);
				LOOPS.put(each.key, loop);
				minecraft.getSoundManager().play(loop);
			}
		}
	}

	private static final class Loop extends AbstractTickableSoundInstance {
		private final ShieldRenderer.Key key;
		private float gain = FADE;
		private boolean releasing;

		Loop(ShieldRenderer.Key key, Vec3 at) {
			super(ShieldSound.HUM.event(), SoundSource.BLOCKS, SoundInstance.createUnseededRandom());
			this.key = key;
			looping = true;
			delay = 0;
			pitch = ShieldSound.HUM.pitch();
			volume = ShieldSound.HUM.volume() * gain;
			place(at);
		}

		@Override
		public void tick() {
			ClientLevel level = Minecraft.getInstance().level;
			Vec3 at = level == null ? null : ShieldRenderer.running(level, key);
			gain = releasing || at == null ? gain - FADE : Math.min(1.0F, gain + FADE);
			if (gain <= 0.0F) {
				stop();
				return;
			}
			volume = ShieldSound.HUM.volume() * gain;
			place(at);
		}

		private void place(@Nullable Vec3 at) {
			if (at != null) {
				x = at.x;
				y = at.y;
				z = at.z;
			}
		}
	}
}
