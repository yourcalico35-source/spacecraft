package com.spacecraft.space.gravity;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import org.jspecify.annotations.Nullable;

/**
 * Champs de gravité artificielle des générateurs <em>du monde</em> d'un niveau (P6B_DESIGN §6.2), côté client comme
 * côté serveur : colonne de chunk → champs dont la boîte la recouvre. Lu par le mixin M3 pour chaque entité à chaque
 * tick : le chemin rapide est « aucun champ dans le niveau ». Chaque index n'est utilisé que par le thread de son niveau ;
 * seule la table des index est partagée (solo : serveur intégré et client dans la même JVM).
 *
 * <p>Les générateurs à bord des vaisseaux n'y sont pas : leurs champs sont dans le repère local du vaisseau
 * ({@code ShipGravityFields}), et c'est {@code ShipManager#fieldsAt} qui les cherche autour d'une entité.
 */
public final class ArtificialGravityIndex {
	private static final Map<Level, ArtificialGravityIndex> INDEXES = new ConcurrentHashMap<>();

	private final Map<BlockPos, GravityFieldSpec> fields = new HashMap<>();
	private final Long2ObjectOpenHashMap<List<GravityFieldSpec>> byColumn = new Long2ObjectOpenHashMap<>();

	private ArtificialGravityIndex() {
	}

	/** Index du niveau, ou null s'il n'a aucun champ (chemin rapide de M3). */
	public static @Nullable ArtificialGravityIndex get(Level level) {
		return INDEXES.get(level);
	}

	/** Pose ou remplace le champ du générateur en {@code generator} (position monde). */
	public static void put(Level level, BlockPos generator, GravityFieldSpec spec) {
		INDEXES.computeIfAbsent(level, key -> new ArtificialGravityIndex()).set(generator.immutable(), spec);
	}

	/** Retire le champ du générateur en {@code generator} (bloc cassé ou déchargé). */
	public static void remove(Level level, BlockPos generator) {
		ArtificialGravityIndex index = INDEXES.get(level);
		if (index != null) {
			index.unset(generator);
			if (index.fields.isEmpty()) {
				INDEXES.remove(level, index);
			}
		}
	}

	/** Oublie un niveau (déchargement, déconnexion). */
	public static void forget(Level level) {
		INDEXES.remove(level);
	}

	/** Client : après un changement de niveau, oublie les index des autres niveaux client (pas de référence au niveau quitté). */
	public static void retain(@Nullable Level current) {
		INDEXES.keySet().removeIf(level -> level.isClientSide() && level != current);
	}

	private void set(BlockPos generator, GravityFieldSpec spec) {
		GravityFieldSpec previous = fields.put(generator, spec);
		if (previous != null) {
			unindex(previous);
		}
		forEachColumn(spec, key -> byColumn.computeIfAbsent(key, k -> new ArrayList<>(2)).add(spec));
	}

	private void unset(BlockPos generator) {
		GravityFieldSpec previous = fields.remove(generator);
		if (previous != null) {
			unindex(previous);
		}
	}

	private void unindex(GravityFieldSpec spec) {
		forEachColumn(spec, key -> {
			List<GravityFieldSpec> column = byColumn.get(key);
			if (column != null) {
				column.remove(spec);
				if (column.isEmpty()) {
					byColumn.remove(key);
				}
			}
		});
	}

	private static void forEachColumn(GravityFieldSpec spec, java.util.function.LongConsumer action) {
		int minX = (spec.center().getX() - spec.hx()) >> 4;
		int maxX = (spec.center().getX() + spec.hx()) >> 4;
		int minZ = (spec.center().getZ() - spec.hz()) >> 4;
		int maxZ = (spec.center().getZ() + spec.hz()) >> 4;
		for (int x = minX; x <= maxX; x++) {
			for (int z = minZ; z <= maxZ; z++) {
				action.accept(ChunkPos.pack(x, z));
			}
		}
	}

	/** Composante verticale (g, vers le bas) des champs actifs au point monde, bornée à [−1, 1]. */
	public double verticalAt(double x, double y, double z) {
		List<GravityFieldSpec> column = byColumn.get(ChunkPos.pack((int) Math.floor(x) >> 4, (int) Math.floor(z) >> 4));
		return column == null ? 0.0 : ArtificialGravity.verticalSum(column, x, y, z);
	}

	/** Champs du niveau (tests, débogage). */
	public int size() {
		return fields.size();
	}

	public GravityFieldSpec field(BlockPos generator) {
		return fields.get(generator);
	}
}
