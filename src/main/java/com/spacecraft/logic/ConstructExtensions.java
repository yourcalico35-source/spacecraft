package com.spacecraft.logic;

import com.spacecraft.grid.BlockGrid;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import net.minecraft.world.level.Level;

/**
 * Liens logiques entre grilles qui étendent une construction (P9_DESIGN §4.2) : chaque extension donne, pour une grille,
 * les grilles qui lui sont directement reliées ; {@link ConstructResolver} en fait la fermeture. Le lot S enregistre les
 * paires de {@code GridLinkTable} ({@link ConstructResolver#connectorLinks}) : connecteurs P8 verrouillés et, depuis le lot 1,
 * articulations actives (base et tête, base dans le monde comprise), que {@code DockingService} y inscrit. Enregistrement à
 * l'initialisation du mod.
 */
public final class ConstructExtensions {
	@FunctionalInterface
	public interface Extension {
		/** Grilles directement reliées à {@code grid} (chargées et construites seulement). */
		void linked(Level level, BlockGrid grid, Consumer<BlockGrid> out);
	}

	private static final List<Extension> EXTENSIONS = new CopyOnWriteArrayList<>();

	private ConstructExtensions() {
	}

	public static void register(Extension extension) {
		EXTENSIONS.add(extension);
	}

	static List<Extension> all() {
		return EXTENSIONS;
	}

	/**
	 * Extensions enregistrées (tests : le raccourci des vues liées, {@code CameraViews#linkFacts}, revue du lot 7, I-b, suppose que
	 * la table des liens, {@link ConstructResolver#connectorLinks}, est la seule).
	 */
	public static int count() {
		return EXTENSIONS.size();
	}
}
