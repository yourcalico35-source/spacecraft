package com.spacecraft.tools;

import java.util.HashMap;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import org.jspecify.annotations.Nullable;

/**
 * Blocs entamés par les foreuses de vaisseau (2026-10-28) : les zones de 3 × 3 de deux foreuses voisines se recouvrent (deux
 * colonnes sur trois pour des foreuses jointives), et l'ordre de forage attaque d'abord l'extérieur des tranches, justement la
 * partie commune. Sans arbitrage, les deux foreuses usaient leur débit sur le même bloc et le travail de celle qui ne le
 * cassait pas était perdu (≈ 10 % de blocs en moins pour 4 foreuses espacées de 2, mesuré). Une foreuse réserve donc le bloc
 * qu'elle laisse entamé à la fin de son tick ({@link #update}) ; une autre le saute tant que la réservation a au plus un tick
 * ({@link #takenByOthers} : l'ordre des ticks entre foreuses n'importe pas). Butin et expérience ne sont de toute façon comptés
 * qu'une fois (un seul retrait du bloc). Bloc abattu retenu par un cargo plein : pas de réservation (une foreuse qui a de la
 * place peut le prendre).
 * <p>Au plus une réservation par foreuse en service et par niveau ; libérée quand la foreuse passe à un autre bloc, s'arrête
 * ou est retirée, sinon périmée après un tick et purgée. Thread du serveur.
 */
final class DrillClaims {
	/** Au-delà de ce nombre de réservations dans un niveau, les périmées sont purgées à la réservation suivante. */
	private static final int PURGE_SIZE = 64;
	private static final Map<ServerLevel, Map<BlockPos, Claim>> LEVELS = new WeakHashMap<>();

	private record Claim(ShipToolBlockEntity owner, long tick) {
		boolean live(long now) {
			return now - tick <= 1 && !owner.isRemoved();
		}
	}

	private DrillClaims() {
	}

	/** Blocs entamés par une autre foreuse que {@code tool} (réservation d'au plus un tick), pour le tick en cours. */
	static Predicate<BlockPos> takenByOthers(ServerLevel level, ShipToolBlockEntity tool) {
		Map<BlockPos, Claim> claims = LEVELS.get(level);
		if (claims == null || claims.isEmpty()) {
			return pos -> false;
		}
		long now = level.getGameTime();
		return pos -> {
			Claim claim = claims.get(pos);
			return claim != null && claim.owner() != tool && claim.live(now);
		};
	}

	/** Réserve {@code pos} pour {@code tool} à ce tick (null : aucune) et libère sa réservation précédente si elle change. */
	static void update(ServerLevel level, ShipToolBlockEntity tool, @Nullable BlockPos pos) {
		if (tool.claimedLevel != null && (tool.claimedLevel != level || !tool.claimed.equals(pos))) {
			release(tool);
		}
		if (pos == null) {
			return;
		}
		long now = level.getGameTime();
		Map<BlockPos, Claim> claims = LEVELS.computeIfAbsent(level, key -> new HashMap<>());
		if (claims.size() >= PURGE_SIZE) {
			claims.values().removeIf(claim -> !claim.live(now));
		}
		BlockPos key = pos.immutable();
		claims.put(key, new Claim(tool, now));
		tool.claimed = key;
		tool.claimedLevel = level;
	}

	/** Libère la réservation de {@code tool}, s'il en a une (arrêt, retrait, plus rien d'entamé). */
	static void release(ShipToolBlockEntity tool) {
		ServerLevel level = tool.claimedLevel;
		BlockPos pos = tool.claimed;
		tool.claimed = null;
		tool.claimedLevel = null;
		if (level == null || pos == null) {
			return;
		}
		Map<BlockPos, Claim> claims = LEVELS.get(level);
		if (claims != null) {
			Claim claim = claims.get(pos);
			if (claim != null && claim.owner() == tool) {
				claims.remove(pos);
			}
		}
	}
}
