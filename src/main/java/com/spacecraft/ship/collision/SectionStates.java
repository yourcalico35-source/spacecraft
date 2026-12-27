package com.spacecraft.ship.collision;

import com.spacecraft.SpaceCraft;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.concurrent.atomic.AtomicBoolean;
import net.minecraft.util.BitStorage;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.Palette;
import net.minecraft.world.level.chunk.PalettedContainer;
import org.jspecify.annotations.Nullable;

/**
 * Stockage et palette d'une section vanilla, pris une fois pour la décoder d'un coup ({@link WorldRegionCache}) au lieu d'un
 * {@code PalettedContainer#get} par case.
 *
 * <p>Le champ {@code PalettedContainer#data} est d'un type privé (record {@code Data}), hors de portée d'un accesseur de mixin : il
 * est lu par des {@link MethodHandle} constants, que la JVM compile en simples lectures de champs. S'ils sont introuvables (conteneur
 * réécrit par un autre mod), {@link #data} rend null et les sections sont relues case par case, avec les mêmes résultats.
 */
final class SectionStates {
	private static final @Nullable MethodHandle DATA;
	private static final @Nullable MethodHandle STORAGE;
	private static final @Nullable MethodHandle PALETTE;

	static {
		MethodHandle data = null;
		MethodHandle storage = null;
		MethodHandle palette = null;
		try {
			Class<?> type = Class.forName(PalettedContainer.class.getName() + "$Data", false, PalettedContainer.class.getClassLoader());
			MethodHandles.Lookup lookup = MethodHandles.privateLookupIn(PalettedContainer.class, MethodHandles.lookup());
			data = lookup.findGetter(PalettedContainer.class, "data", type).asType(MethodType.methodType(Object.class, PalettedContainer.class));
			storage = lookup.findVirtual(type, "storage", MethodType.methodType(BitStorage.class))
				.asType(MethodType.methodType(BitStorage.class, Object.class));
			palette = lookup.findVirtual(type, "palette", MethodType.methodType(Palette.class)).asType(MethodType.methodType(Palette.class, Object.class));
		} catch (ReflectiveOperationException | RuntimeException e) {
			SpaceCraft.LOGGER.warn("Stockage des sections illisible d'un coup : collisions lues case par case (plus lent, mêmes résultats)", e);
			data = null;
		}
		DATA = data;
		STORAGE = storage;
		PALETTE = palette;
	}

	private static final AtomicBoolean UNKNOWN_STORAGE_SEEN = new AtomicBoolean();

	private SectionStates() {
	}

	/** Signale, une seule fois, un stockage que {@link WorldRegionCache} ne sait pas décoder (classe d'un autre mod). */
	static void warnUnknownStorage(BitStorage storage) {
		if (UNKNOWN_STORAGE_SEEN.compareAndSet(false, true)) {
			SpaceCraft.LOGGER.warn("Stockage de section inconnu ({}) : collisions lues case par case (plus lent, mêmes résultats)", storage.getClass().getName());
		}
	}

	/** Contenu actuel du conteneur (stockage et palette cohérents entre eux), à passer aux deux méthodes suivantes ; null si illisible. */
	static @Nullable Object data(PalettedContainer<BlockState> states) {
		if (DATA == null) {
			return null;
		}
		try {
			return (Object) DATA.invokeExact((PalettedContainer) states);
		} catch (Throwable e) {
			throw unexpected(e);
		}
	}

	static BitStorage storage(Object data) {
		try {
			return (BitStorage) STORAGE.invokeExact(data);
		} catch (Throwable e) {
			throw unexpected(e);
		}
	}

	@SuppressWarnings("unchecked")
	static Palette<BlockState> palette(Object data) {
		try {
			return (Palette<BlockState>) (Palette) PALETTE.invokeExact(data);
		} catch (Throwable e) {
			throw unexpected(e);
		}
	}

	private static IllegalStateException unexpected(Throwable cause) {
		return new IllegalStateException("lecture du stockage d'une section", cause);
	}
}
