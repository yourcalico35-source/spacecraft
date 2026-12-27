package com.spacecraft.client.sound;

import com.spacecraft.client.ship.ClientShipState;
import com.spacecraft.content.block.door.HangarShutterBlock;
import com.spacecraft.network.payload.ShutterMovePayload;
import com.spacecraft.registry.SESound;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.math.ShipTransform;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLevelEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.resources.sounds.AbstractTickableSoundInstance;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.core.BlockPos;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Sons de la porte de hangar à caisson, côté client (docs/BLOCK_SOUNDS_DESIGN.md §7) : le serveur annonce le départ d'une course
 * ({@link ShutterMovePayload}, une par groupe), puis le client joue le départ (une case, {@value #START_TICKS} ticks), la course en
 * boucle, et l'arrivée quand le rideau, lu dans les blocs, atteint sa cible ou ne bouge plus. Une course d'une seule case n'a donc pas
 * de boucle. Fondus d'un tick : les fichiers portent déjà le leur au départ et à l'arrivée. Une course qui s'inverse repart du départ ;
 * une annonce vers l'avancement actuel (ordre annulé avant le premier pas) arrête le son sans arrivée.
 *
 * <p>Au plus {@value #MAX_MOTIONS} portes à la fois, deux canaux audio chacune. Thread du client.
 */
public final class ShutterSounds {
	/** Durée du départ, en ticks : quatre quarts de case à 2 ticks. */
	private static final int START_TICKS = 8;
	/** Sans avancer pendant ce temps (plus deux pas), le rideau est à l'arrêt : endommagé, coupé, ou annonce sans suite. */
	private static final int STALL_TICKS = 10;
	private static final int MAX_MOTIONS = 16;
	private static final Map<Key, Motion> MOTIONS = new HashMap<>();

	private record Key(int shipId, BlockPos pos) {
	}

	private ShutterSounds() {
	}

	public static void initialize() {
		ClientPlayNetworking.registerGlobalReceiver(ShutterMovePayload.TYPE, (payload, context) -> accept(payload));
		ClientTickEvents.END_LEVEL_TICK.register(ShutterSounds::tick);
		ClientPlayConnectionEvents.DISCONNECT.register((listener, client) -> client.execute(ShutterSounds::clear));
		ClientLevelEvents.AFTER_CLIENT_LEVEL_CHANGE.register((client, level) -> clear());
	}

	/** Portes suivies (tests). */
	public static int moving() {
		return MOTIONS.size();
	}

	private static void clear() {
		MOTIONS.values().forEach(Motion::release);
		MOTIONS.clear();
	}

	private static void accept(ShutterMovePayload payload) {
		ClientLevel level = Minecraft.getInstance().level;
		if (level == null) {
			return;
		}
		Key key = new Key(payload.shipId(), payload.pos());
		int progress = progress(level, key);
		if (progress < 0) {
			return;
		}
		Motion moving = MOTIONS.get(key);
		if (payload.target() == progress) {
			if (moving != null) {
				MOTIONS.remove(key);
				moving.release();
				if (moving.lastStep > 0) {
					moving.play(level, SESound.SHUTTER_END, false);
				}
			}
			return;
		}
		if (moving != null && Integer.signum(payload.target() - progress) == Integer.signum(moving.target - progress)) {
			// Même sens, longueur changée en route : le son continue vers la nouvelle cible.
			moving.target = payload.target();
			return;
		}
		if (moving != null) {
			moving.release();
		} else if (MOTIONS.size() >= MAX_MOTIONS) {
			return;
		}
		Motion motion = new Motion(key, payload.target(), payload.stepTicks(), progress);
		MOTIONS.put(key, motion);
		motion.sound = motion.play(level, SESound.SHUTTER_START, false);
	}

	private static void tick(ClientLevel level) {
		Iterator<Motion> iterator = MOTIONS.values().iterator();
		while (iterator.hasNext()) {
			if (iterator.next().tick(level)) {
				iterator.remove();
			}
		}
	}

	/** Avancement du rideau (quarts de case), ou −1 si le caisson n'est pas ou plus connu du client. */
	private static int progress(ClientLevel level, Key key) {
		if (key.shipId == ShutterMovePayload.WORLD) {
			BlockState state = level.getBlockState(key.pos);
			return state.getBlock() instanceof HangarShutterBlock ? HangarShutterBlock.progress(state, key.pos, level::getBlockState) : -1;
		}
		ShipEntity ship = ShipManager.get(level).byId(key.shipId);
		if (ship == null || ship.isRemoved()) {
			return -1;
		}
		BlockState state = ship.getBlockState(key.pos);
		return state.getBlock() instanceof HangarShutterBlock ? HangarShutterBlock.progress(state, key.pos, ship::getBlockState) : -1;
	}

	/** Position monde du caisson, ou null si son vaisseau n'est plus là. */
	private static @Nullable Vec3 position(ClientLevel level, Key key) {
		Vec3 center = Vec3.atCenterOf(key.pos);
		if (key.shipId == ShutterMovePayload.WORLD) {
			return center;
		}
		ShipEntity ship = ShipManager.get(level).byId(key.shipId);
		if (ship == null) {
			return null;
		}
		ShipTransform pose = ship.getClientExtension() instanceof ClientShipState client ? client.currentTransform() : ship.getTransform();
		return pose.toWorld(center);
	}

	/** Course en cours d'une porte. */
	private static final class Motion {
		private final Key key;
		private final int stepTicks;
		private int target;
		private int progress;
		private int age;
		private int lastStep;
		private boolean looping;
		private @Nullable PartSound sound;

		Motion(Key key, int target, int stepTicks, int progress) {
			this.key = key;
			this.target = target;
			this.stepTicks = stepTicks;
			this.progress = progress;
		}

		/** Un tick ; vrai quand la course est finie. */
		boolean tick(ClientLevel level) {
			age++;
			int now = progress(level, key);
			if (now < 0) {
				// Caisson détruit ou vaisseau parti : plus rien ne bute.
				release();
				return true;
			}
			if (now != progress) {
				progress = now;
				lastStep = age;
			}
			if (now == target || age - lastStep > STALL_TICKS + 2 * stepTicks) {
				release();
				play(level, SESound.SHUTTER_END, false);
				return true;
			}
			if (!looping && age >= START_TICKS) {
				looping = true;
				sound = play(level, SESound.SHUTTER_LOOP, true);
			}
			return false;
		}

		void release() {
			if (sound != null) {
				sound.releasing = true;
				sound = null;
			}
		}

		private @Nullable PartSound play(ClientLevel level, SESound part, boolean loop) {
			Vec3 at = position(level, key);
			if (at == null) {
				return null;
			}
			PartSound instance = new PartSound(part, key, at, loop);
			Minecraft.getInstance().getSoundManager().play(instance);
			return instance;
		}
	}

	/** Une partie du son, au caisson (il suit le vaisseau) ; la boucle entre en un tick, une partie relâchée sort en un tick. */
	private static final class PartSound extends AbstractTickableSoundInstance {
		private final Key key;
		private final float full;
		private float gain;
		private boolean releasing;

		PartSound(SESound part, Key key, Vec3 at, boolean loop) {
			super(part.event(), SoundSource.BLOCKS, SoundInstance.createUnseededRandom());
			this.key = key;
			this.full = part.volume();
			this.looping = loop;
			this.delay = 0;
			this.pitch = part.pitch();
			this.gain = loop ? 0.0F : 1.0F;
			this.volume = loop ? 0.5F * full : full;
			place(at);
		}

		@Override
		public void tick() {
			ClientLevel level = Minecraft.getInstance().level;
			Vec3 at = level == null ? null : position(level, key);
			gain = releasing ? gain - 0.5F : Math.min(1.0F, gain + 0.5F);
			if (at == null || gain <= 0.0F) {
				stop();
				return;
			}
			volume = full * gain;
			place(at);
		}

		private void place(Vec3 at) {
			x = at.x;
			y = at.y;
			z = at.z;
		}
	}
}
