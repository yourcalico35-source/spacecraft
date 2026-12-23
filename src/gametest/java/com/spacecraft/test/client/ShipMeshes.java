package com.spacecraft.test.client;

import com.spacecraft.client.render.ship.ShipMesh;
import com.spacecraft.client.ship.ClientShipState;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import javax.imageio.ImageIO;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.client.Minecraft;

/**
 * Aides des tests client pour le maillage asynchrone des vaisseaux (P8 lot F) : attente d'un maillage à jour avant une
 * capture, comparaison de captures.
 */
public final class ShipMeshes {
	/** Un vaisseau dont le maillage a été mis à jour il y a moins de ce délai est à l'écran. */
	private static final long ON_SCREEN_NANOS = 250_000_000L;

	private ShipMeshes() {
	}

	/**
	 * Attend (au plus {@code maxTicks} ticks, sans échouer) que le maillage de chaque vaisseau à l'écran soit à jour : avec le
	 * maillage asynchrone, une modification apparaît une ou deux images plus tard. Un vaisseau hors du champ n'avance pas : il
	 * est ignoré.
	 */
	public static void awaitSettled(ClientGameTestContext context, int maxTicks) {
		for (int tick = 0; tick < maxTicks && !context.computeOnClient(ShipMeshes::visibleSettled); tick++) {
			context.waitTick();
		}
	}

	/** Maillages de tous les vaisseaux à l'écran à jour (thread client). */
	public static boolean visibleSettled(Minecraft minecraft) {
		if (minecraft.level == null) {
			return true;
		}
		long now = System.nanoTime();
		for (ShipEntity ship : ShipManager.get(minecraft.level).ships()) {
			if (ship.getClientExtension() instanceof ClientShipState state) {
				ShipMesh mesh = state.mesh();
				if (!mesh.isSettled() && now - mesh.lastUpdateNanos() < ON_SCREEN_NANOS) {
					return false;
				}
			}
		}
		return true;
	}

	/** Luminance moyenne (0 à 255) d'une capture, sur le rectangle donné en fractions de l'image. */
	public static double meanLuminance(Path image, double x0, double y0, double x1, double y1) {
		try {
			BufferedImage a = ImageIO.read(image.toFile());
			int minX = (int) (x0 * a.getWidth());
			int maxX = (int) (x1 * a.getWidth());
			int minY = (int) (y0 * a.getHeight());
			int maxY = (int) (y1 * a.getHeight());
			double sum = 0.0;
			long count = 0;
			for (int y = minY; y < maxY; y++) {
				for (int x = minX; x < maxX; x++) {
					int p = a.getRGB(x, y);
					sum += 0.2126 * ((p >> 16) & 0xFF) + 0.7152 * ((p >> 8) & 0xFF) + 0.0722 * (p & 0xFF);
					count++;
				}
			}
			return count == 0 ? 0.0 : sum / count;
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}

	/** Écart entre deux captures : part des pixels dont un canal diffère de plus de {@code tolerance} (%), écart maximal. */
	public record Difference(double percent, int maxDelta, long pixels) {
	}

	/** Compare deux captures et écrit l'image des différences (amplifiées) à côté de la première. */
	public static Difference compare(Path first, Path second, int tolerance) {
		try {
			BufferedImage a = ImageIO.read(first.toFile());
			BufferedImage b = ImageIO.read(second.toFile());
			if (a.getWidth() != b.getWidth() || a.getHeight() != b.getHeight()) {
				return new Difference(100.0, 255, (long) a.getWidth() * a.getHeight());
			}
			BufferedImage diff = new BufferedImage(a.getWidth(), a.getHeight(), BufferedImage.TYPE_INT_RGB);
			long differing = 0;
			int maxDelta = 0;
			for (int y = 0; y < a.getHeight(); y++) {
				for (int x = 0; x < a.getWidth(); x++) {
					int pa = a.getRGB(x, y);
					int pb = b.getRGB(x, y);
					int delta = Math.max(Math.abs(((pa >> 16) & 0xFF) - ((pb >> 16) & 0xFF)),
						Math.max(Math.abs(((pa >> 8) & 0xFF) - ((pb >> 8) & 0xFF)), Math.abs((pa & 0xFF) - (pb & 0xFF))));
					maxDelta = Math.max(maxDelta, delta);
					if (delta > tolerance) {
						differing++;
					}
					int shown = Math.min(255, delta * 8);
					diff.setRGB(x, y, shown << 16 | shown << 8 | shown);
				}
			}
			Path diffPath = first.resolveSibling("diff_" + first.getFileName().toString().replace(".png", "") + "__" + second.getFileName());
			ImageIO.write(diff, "png", diffPath.toFile());
			return new Difference(100.0 * differing / ((long) a.getWidth() * a.getHeight()), maxDelta, differing);
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}
}
