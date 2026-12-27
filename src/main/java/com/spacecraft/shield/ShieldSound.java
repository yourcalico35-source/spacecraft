package com.spacecraft.shield;

import com.spacecraft.grid.GridContext;
import com.spacecraft.registry.SESound;
import com.spacecraft.registry.SoundLimit;
import java.util.EnumMap;
import java.util.IdentityHashMap;
import java.util.Map;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLevelEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.world.phys.Vec3;

/**
 * Sons du bouclier et du champ de force (docs/SHIELD_FIELD_DESIGN.md, « Sons ») : le son de {@link SESound}, et combien il en joue au plus
 * par fenêtre de {@value #WINDOW_TICKS} ticks à portée d'oreille ({@link SoundLimit}).
 */
public enum ShieldSound {
	/** Le bouclier se lève. */
	RAISE(SESound.SHIELD_RAISE, 3),
	/** Réserve pleine. */
	FULL(SESound.SHIELD_FULL, 3),
	/** Coup arrêté, plus grave quand la réserve baisse ({@link #hitPitch}). */
	HIT(SESound.SHIELD_HIT, 6),
	/** Le bouclier cède, là où le dernier coup a porté ; {@link #DOWN} au même instant, au générateur. */
	BREAK(SESound.SHIELD_BREAK, 3),
	DOWN(SESound.SHIELD_DOWN, 3),
	/** Ronron du générateur, en boucle : ici le nombre de générateurs entendus à la fois, les plus proches. */
	HUM(SESound.SHIELD_HUM, 4),
	/** Le voile commence à s'étendre, puis à se retirer. */
	FIELD_ON(SESound.FORCE_FIELD_ON, 4),
	FIELD_OFF(SESound.FORCE_FIELD_OFF, 4),
	/** Un corps touche le voile ; un objet au sol, à {@link #ITEM_VOLUME}, a son propre plafond. */
	FIELD_TOUCH(SESound.FORCE_FIELD_TOUCH, 4),
	/** Un corps est passé de l'autre côté. */
	FIELD_PASS(SESound.FORCE_FIELD_PASS, 4),
	/** Un vaisseau touche le voile. */
	FIELD_SHIP(SESound.FORCE_FIELD_SHIP, 2);

	public static final int WINDOW_TICKS = 4;
	public static final float ITEM_VOLUME = 0.15F;
	/** Hauteur d'un coup sur une réserve presque vide, par rapport à une réserve pleine. */
	private static final float EMPTY_PITCH = 0.85F;

	private static final Map<ServerLevel, Map<ShieldSound, SoundLimit>> LEVELS = new IdentityHashMap<>();

	private final SESound sound;
	private final int max;

	ShieldSound(SESound sound, int max) {
		this.sound = sound;
		this.max = max;
	}

	public static void initialize() {
		ServerLevelEvents.UNLOAD.register((server, level) -> LEVELS.remove(level));
		ServerLifecycleEvents.SERVER_STOPPED.register(server -> LEVELS.clear());
	}

	public SoundEvent event() {
		return sound.event();
	}

	public float volume() {
		return sound.volume();
	}

	public float pitch() {
		return sound.pitch();
	}

	/** Nombre joué au plus par fenêtre, à portée d'oreille. */
	public int max() {
		return max;
	}

	/** Un plafond neuf pour ce son (clients et tests ; le serveur garde les siens par niveau). */
	public SoundLimit limit() {
		return new SoundLimit(max, WINDOW_TICKS, volume());
	}

	/** Hauteur d'un coup sur une réserve remplie à {@code charge} (0 à 1). */
	static float hitPitch(double charge) {
		return HIT.pitch() * (EMPTY_PITCH + (1.0F - EMPTY_PITCH) * (float) Math.clamp(charge, 0.0, 1.0));
	}

	/** Joue le son au bloc {@code pos}, sauf s'il y en a déjà assez autour. Thread serveur. */
	public void play(GridContext context, BlockPos pos) {
		play(context, pos, pitch());
	}

	void play(GridContext context, BlockPos pos, float pitch) {
		if (context.level() instanceof ServerLevel level && LEVELS.computeIfAbsent(level, key -> new EnumMap<>(ShieldSound.class))
			.computeIfAbsent(this, ShieldSound::limit).admit(level.getGameTime(), context.toWorld(Vec3.atCenterOf(pos)))) {
			context.playSound(pos, event(), volume(), pitch);
		}
	}
}
