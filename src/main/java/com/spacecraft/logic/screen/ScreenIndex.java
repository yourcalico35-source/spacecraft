package com.spacecraft.logic.screen;

import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.objects.ReferenceLinkedOpenHashSet;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLevelEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.minecraft.server.level.ServerLevel;
import org.jspecify.annotations.Nullable;

/**
 * Écrans chargés qui ont une page, par niveau et par programme qui l'a écrite (SCREENS_DESIGN §4). Tenu par les changements, pas par un
 * passage à chaque tick : un écran s'inscrit à sa première page ou à son premier tick après un chargement, et sort quand sa page est
 * vidée ou qu'il est retiré ou déchargé. Le programme y retrouve ses écrans pour le bandeau et « Réinitialiser » ({@link #mark},
 * {@link #wipe}) ; {@link ScreenSync} y lit les écrans à envoyer. Fil du serveur.
 */
public final class ScreenIndex {
	private static final Map<ServerLevel, ScreenIndex> LEVELS = new IdentityHashMap<>();

	/** Écrans par rang ({@link TextScreenBlockEntity#slot}) ; null : rang libre, repris par le prochain écran. */
	private final List<@Nullable TextScreenBlockEntity> slots = new ArrayList<>();
	private final IntArrayList free = new IntArrayList();
	private final Long2ObjectOpenHashMap<ReferenceLinkedOpenHashSet<TextScreenBlockEntity>> byWriter = new Long2ObjectOpenHashMap<>();

	private ScreenIndex() {
	}

	public static void initialize() {
		ServerLevelEvents.UNLOAD.register((server, level) -> forget(level));
		ServerLifecycleEvents.SERVER_STOPPED.register(server -> List.copyOf(LEVELS.keySet()).forEach(ScreenIndex::forget));
	}

	private static void forget(ServerLevel level) {
		ScreenIndex index = LEVELS.remove(level);
		if (index != null) {
			for (TextScreenBlockEntity screen : index.slots) {
				if (screen != null) {
					screen.indexedLevel = null;
				}
			}
		}
	}

	/**
	 * Accorde l'inscription de l'écran avec sa page et son programme. Un écran qui n'était pas inscrit dans ce niveau prend un nouveau
	 * numéro de contenu : relu d'une sauvegarde il n'en a pas, et 0 veut dire « inconnu » pour {@link ScreenSync}.
	 */
	static void update(TextScreenBlockEntity screen) {
		ServerLevel level = screen.page() != null && !screen.isRemoved() && screen.getLevel() instanceof ServerLevel server ? server : null;
		if (level == screen.indexedLevel && (level == null || screen.writer() == screen.indexedWriter)) {
			return;
		}
		boolean entering = level != screen.indexedLevel;
		remove(screen);
		if (level != null) {
			if (entering) {
				screen.renew();
			}
			ScreenIndex index = LEVELS.computeIfAbsent(level, key -> new ScreenIndex());
			if (index.free.isEmpty()) {
				screen.slot = index.slots.size();
				index.slots.add(screen);
			} else {
				screen.slot = index.free.popInt();
				index.slots.set(screen.slot, screen);
			}
			index.byWriter.computeIfAbsent(screen.writer(), key -> new ReferenceLinkedOpenHashSet<>()).add(screen);
			screen.indexedLevel = level;
			screen.indexedWriter = screen.writer();
		}
	}

	static void remove(TextScreenBlockEntity screen) {
		ScreenIndex index = screen.indexedLevel == null ? null : LEVELS.get(screen.indexedLevel);
		screen.indexedLevel = null;
		if (index != null) {
			index.slots.set(screen.slot, null);
			index.free.add(screen.slot);
			ReferenceLinkedOpenHashSet<TextScreenBlockEntity> written = index.byWriter.get(screen.indexedWriter);
			if (written != null && written.remove(screen) && written.isEmpty()) {
				index.byWriter.remove(screen.indexedWriter);
			}
		}
	}

	/** Aucun écran n'a de page, dans aucun niveau. */
	static boolean isEmpty() {
		for (ScreenIndex index : LEVELS.values()) {
			if (index.count() > 0) {
				return false;
			}
		}
		return true;
	}

	private int count() {
		return slots.size() - free.size();
	}

	/** Écrans du niveau qui ont une page, chacun à son rang, et null aux rangs libres ; liste vide s'il n'y en a aucun. À ne pas garder. */
	static List<@Nullable TextScreenBlockEntity> screens(ServerLevel level) {
		ScreenIndex index = LEVELS.get(level);
		return index == null || index.count() == 0 ? List.of() : index.slots;
	}

	/** Écrans dont la page vient du programme {@code writer} (copie : l'appelant peut les vider). */
	public static List<TextScreenBlockEntity> writtenBy(ServerLevel level, long writer) {
		ScreenIndex index = LEVELS.get(level);
		ReferenceLinkedOpenHashSet<TextScreenBlockEntity> written = index == null ? null : index.byWriter.get(writer);
		return written == null ? List.of() : List.copyOf(written);
	}

	/** Bandeau des écrans du programme {@code writer} ; un écran repris par un autre programme n'est plus à lui. */
	public static void mark(ServerLevel level, long writer, ScreenNotice notice) {
		for (TextScreenBlockEntity screen : writtenBy(level, writer)) {
			screen.mark(notice);
		}
	}

	/** Vide les écrans du programme {@code writer} (« Réinitialiser »). */
	public static void wipe(ServerLevel level, long writer) {
		for (TextScreenBlockEntity screen : writtenBy(level, writer)) {
			screen.wipe();
		}
	}
}
