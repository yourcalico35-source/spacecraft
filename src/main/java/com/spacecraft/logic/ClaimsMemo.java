package com.spacecraft.logic;

import it.unimi.dsi.fastutil.longs.Long2BooleanOpenHashMap;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.UUID;
import net.minecraft.server.level.ServerLevel;
import org.jspecify.annotations.Nullable;

/**
 * Réponses des protections du monde gardées pour les blocs automatiques (audit 6.B1, 2026-12-05 ; partagées depuis la
 * relecture de l'audit) : une mémoire par couple (niveau, propriétaire de l'auteur), commune à tous ses blocs (programmes,
 * minuteries, capteurs, contrôleurs), par position, pour {@link LogicSettings#claimsMemoTicks} ticks ; ensuite tout est oublié.
 * Une protection modifiée est donc prise en compte au plus une période plus tard.
 *
 * <p>Bornes : {@value #MAX_ENTRIES} positions par propriétaire et {@value #MAX_OWNERS} propriétaires par niveau (au-delà, la
 * mémoire est vidée) ; les mémoires expirées sont retirées une fois par période. Vidée, une mémoire rend sa place
 * ({@code trim}). Multijoueur seulement ({@link TargetRights}) ; thread du serveur.
 */
public final class ClaimsMemo {
	static final int MAX_ENTRIES = 16_384;
	static final int MAX_OWNERS = 1_024;
	private static final Object NO_OWNER = new Object();

	/** Mémoires d'un niveau, par propriétaire. */
	private static final class LevelMemos {
		final Map<Object, ClaimsMemo> byOwner = new HashMap<>();
		long sweepAt = Long.MIN_VALUE;
	}

	private static final Map<ServerLevel, LevelMemos> LEVELS = new IdentityHashMap<>();

	private final Long2BooleanOpenHashMap answers = new Long2BooleanOpenHashMap();
	private long since;

	private ClaimsMemo(long now) {
		this.since = now;
	}

	/** Mémoire du propriétaire {@code owner} (null : sans propriétaire) dans {@code level} au tick {@code now}, vidée si elle a expiré. */
	static ClaimsMemo of(ServerLevel level, @Nullable UUID owner, long now) {
		int ticks = Math.max(1, LogicSettings.claimsMemoTicks);
		LevelMemos memos = LEVELS.computeIfAbsent(level, key -> new LevelMemos());
		if (now >= memos.sweepAt || now < memos.sweepAt - ticks) {
			memos.byOwner.values().removeIf(memo -> memo.expired(now, ticks));
			memos.sweepAt = now + ticks;
		}
		Object key = owner == null ? NO_OWNER : owner;
		ClaimsMemo memo = memos.byOwner.get(key);
		if (memo == null) {
			if (memos.byOwner.size() >= MAX_OWNERS) {
				memos.byOwner.clear();
			}
			memo = new ClaimsMemo(now);
			memos.byOwner.put(key, memo);
		} else if (memo.expired(now, ticks)) {
			memo.reset(now);
		}
		return memo;
	}

	private boolean expired(long now, int ticks) {
		return now < since || now - since >= ticks;
	}

	private void reset(long now) {
		answers.clear();
		answers.trim();
		since = now;
	}

	boolean knows(long pos) {
		return answers.containsKey(pos);
	}

	boolean get(long pos) {
		return answers.get(pos);
	}

	/** Garde la réponse ; une mémoire pleine est d'abord vidée (et repart de ce tick). */
	void put(long pos, boolean allowed, long now) {
		if (answers.size() >= MAX_ENTRIES) {
			reset(now);
		}
		answers.put(pos, allowed);
	}

	/** Oublie les mémoires du niveau (déchargé). */
	public static void forget(ServerLevel level) {
		LEVELS.remove(level);
	}

	/** Oublie tout (arrêt du serveur). */
	public static void clear() {
		LEVELS.clear();
	}
}
