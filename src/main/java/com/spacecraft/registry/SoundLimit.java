package com.spacecraft.registry;

import java.util.ArrayDeque;
import java.util.Deque;
import net.minecraft.world.phys.Vec3;

/**
 * Plafond d'un son que beaucoup de blocs peuvent jouer à la fois : au plus {@code max} par fenêtre de {@code window} ticks à portée
 * d'oreille les uns des autres. Minecraft n'a qu'environ 247 canaux audio : une foule de sons identiques ne prend ainsi pas ceux des
 * autres, et un de plus ne s'entendrait pas. Un seul thread : une instance par niveau côté serveur, une par client.
 */
public class SoundLimit {
	private final int max;
	private final int window;
	private final double radiusSqr;

	private record Played(long tick, Vec3 at) {
	}

	private final Deque<Played> recent = new ArrayDeque<>();

	/** {@code volume} : volume du code, dont Minecraft tire la portée (16 blocs, puis 16 fois le volume). */
	public SoundLimit(int max, int window, float volume) {
		this.max = max;
		this.window = window;
		radiusSqr = Math.pow(16.0 * Math.max(1.0F, volume), 2.0);
	}

	/** Un son de plus en {@code at} ? S'il est admis, il compte. */
	public final boolean admit(long now, Vec3 at) {
		while (!recent.isEmpty() && (now - recent.getFirst().tick() >= window || recent.getFirst().tick() > now)) {
			recent.removeFirst();
		}
		int near = 0;
		for (Played played : recent) {
			if (played.at().distanceToSqr(at) <= radiusSqr && ++near >= max) {
				return false;
			}
		}
		recent.addLast(new Played(now, at));
		return true;
	}
}
