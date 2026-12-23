package com.spacecraft.ship.attach;

import it.unimi.dsi.fastutil.longs.Long2LongMap;
import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;
import it.unimi.dsi.fastutil.objects.ObjectIterator;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.shapes.BooleanOp;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

/**
 * Cases d'un vaisseau dont la forme de collision a grandi récemment (dixième passage, B-1) : seule preuve qu'un recouvrement vient de
 * formes apparues sans que la coque bouge (porte ou trappe qui se ferme, bloc posé), et non d'une coque posée sur le joueur dont la
 * mémoire de l'écrasement s'est perdue. Sans preuve, le joueur reste coincé ({@link HullPath.Crush}). Tick du dernier changement de
 * chaque case, à l'horloge du niveau qui l'a vu (serveur : {@code ShipEntity#setBlockState} ; client : changements reçus), gardé
 * {@link #KEEP_TICKS} ticks au plus, {@link #MAX_CELLS} cases au plus (table pleine : la plus ancienne cède ; une preuve perdue laisse
 * le joueur coincé, jamais libre).
 */
public final class ShapeChanges {
	/** Cases gardées au plus. */
	public static final int MAX_CELLS = 256;
	/** Âge au-delà duquel un changement n'est plus gardé (ticks) : plus long que toute fenêtre de preuve. */
	public static final long KEEP_TICKS = 200L;

	private final Long2LongOpenHashMap ticks = new Long2LongOpenHashMap();
	/**
	 * Tick du changement le plus récent (douzième passage, M-11.4) ; {@code Long.MIN_VALUE} : aucun. Jamais abaissé par l'oubli d'une
	 * case : borne haute, qui laisse seulement lire la table pour rien.
	 */
	private long latestTick = Long.MIN_VALUE;

	/**
	 * La forme de collision de la case {@code local} grandit-elle de {@code previous} à {@code state} (une partie de la nouvelle forme
	 * n'était pas dans l'ancienne) ? Un état sans effet sur la forme (jauge, allumé) ou une forme qui rétrécit ne compte pas.
	 */
	public static boolean grows(BlockPos local, BlockState previous, BlockState state) {
		VoxelShape after = state.getCollisionShape(EmptyBlockGetter.INSTANCE, local);
		if (after.isEmpty()) {
			return false;
		}
		VoxelShape before = previous.getCollisionShape(EmptyBlockGetter.INSTANCE, local);
		return before != after && Shapes.joinIsNotEmpty(after, before, BooleanOp.ONLY_FIRST);
	}

	/** Note le changement de la case {@code local} de {@code previous} à {@code state} au tick {@code tick}, s'il fait grandir sa forme. */
	public void onChanged(BlockPos local, BlockState previous, BlockState state, long tick) {
		if (grows(local, previous, state)) {
			record(local.getX(), local.getY(), local.getZ(), tick);
		}
	}

	/** Note un changement de forme de la case {@code (x, y, z)} au tick {@code tick}. */
	public void record(int x, int y, int z, long tick) {
		long key = BlockPos.asLong(x, y, z);
		if (ticks.size() >= MAX_CELLS && !ticks.containsKey(key)) {
			prune(tick);
		}
		ticks.put(key, tick);
		latestTick = Math.max(latestTick, tick);
	}

	/** La forme de la case {@code (x, y, z)} a-t-elle grandi au tick {@code since} ou après ? */
	public boolean changedSince(int x, int y, int z, long since) {
		if (latestTick < since || ticks.isEmpty()) {
			return false;
		}
		long tick = ticks.getOrDefault(BlockPos.asLong(x, y, z), Long.MIN_VALUE);
		return tick != Long.MIN_VALUE && tick >= since;
	}

	public boolean isEmpty() {
		return ticks.isEmpty();
	}

	/**
	 * Tick du changement le plus récent ({@code Long.MIN_VALUE} : aucun) : aucune case n'a grandi au tick {@code since} ou après si
	 * {@code latestTick() < since} (douzième passage, M-11.4 : la preuve s'en passe sans lire la table).
	 */
	public long latestTick() {
		return ticks.isEmpty() ? Long.MIN_VALUE : latestTick;
	}

	public int size() {
		return ticks.size();
	}

	/** Oublie les changements de plus de {@link #KEEP_TICKS} ticks ; table encore pleine, le plus ancien. */
	private void prune(long now) {
		long oldestKey = 0L;
		long oldestTick = Long.MAX_VALUE;
		for (ObjectIterator<Long2LongMap.Entry> it = ticks.long2LongEntrySet().fastIterator(); it.hasNext(); ) {
			Long2LongMap.Entry entry = it.next();
			if (entry.getLongValue() < now - KEEP_TICKS) {
				it.remove();
			} else if (entry.getLongValue() < oldestTick) {
				oldestTick = entry.getLongValue();
				oldestKey = entry.getLongKey();
			}
		}
		if (ticks.size() >= MAX_CELLS) {
			ticks.remove(oldestKey);
		}
	}
}
