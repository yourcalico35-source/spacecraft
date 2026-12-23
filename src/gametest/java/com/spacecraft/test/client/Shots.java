package com.spacecraft.test.client;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicReference;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Screenshot;

/**
 * Captures d'écran des tests client.
 * <p>{@link ClientGameTestContext#takeScreenshot} relance le rendu hors de la boucle de frames, ce que
 * Sodium ne supporte pas (« Global terrain uniforms have not been updated »). Avec Sodium chargé
 * (test de compatibilité {@code -PwithCompatMods}), on lit donc la cible de rendu principale juste après
 * une frame normale, comme le fait la touche F2.
 */
public final class Shots {
	private static final boolean SODIUM = FabricLoader.getInstance().isModLoaded("sodium");
	private static int counter;
	/**
	 * Lumière de bloc sans scintillement ({@code SteadyBlockLightMixin}) : captures comparables d'un passage à l'autre, pour la
	 * comparaison avant/après de docs/MULTICELL_L2_DESIGN.md §9 ({@code tools/compare_screenshots.py}). Posé par le test qui
	 * capture, retiré à la fin de son monde.
	 */
	public static volatile boolean steadyBlockLight;

	private Shots() {
	}

	public static Path take(ClientGameTestContext context, String name) {
		// Maillage asynchrone des vaisseaux (P8 lot F) : une modification récente doit être installée avant la capture.
		ShipMeshes.awaitSettled(context, 20);
		if (!SODIUM) {
			return context.takeScreenshot(name);
		}
		return takeFromFrame(context, name);
	}

	/**
	 * Capture de la dernière frame normale (comme F2), sans rendu supplémentaire : ce qui n'est collecté que pendant la boucle
	 * de frames (étiquettes {@code Gizmos} de la superposition de pressurisation) y figure.
	 */
	public static Path takeFromFrame(ClientGameTestContext context, String name) {
		context.waitTick();
		Path file = context.computeOnClient(mc -> mc.gameDirectory.toPath()
			.resolve(Screenshot.SCREENSHOT_DIR).resolve(String.format("%s_%04d_%s.png", SODIUM ? "compat" : "frame", counter++, name)));
		AtomicReference<Throwable> error = new AtomicReference<>();
		AtomicReference<Boolean> done = new AtomicReference<>(false);
		try {
			Files.createDirectories(file.getParent());
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
		context.runOnClient(mc -> {
			Screenshot.takeScreenshot(mc.gameRenderer.mainRenderTarget(), image -> {
				try (image) {
					image.writeToFile(file);
				} catch (Throwable t) {
					error.set(t);
				}
				done.set(true);
			});
		});
		context.waitFor(mc -> done.get(), 200);
		if (error.get() != null) {
			throw new IllegalStateException("Capture impossible : " + name, error.get());
		}
		return file;
	}
}
