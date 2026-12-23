package com.spacecraft.client.paint;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import com.spacecraft.SpaceCraft;
import com.spacecraft.paint.Paint;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.ints.IntList;
import it.unimi.dsi.fastutil.ints.IntLists;
import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Arrays;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.world.item.DyeColor;
import org.jetbrains.annotations.VisibleForTesting;

/**
 * Couleurs du joueur dans l'écran du pistolet à peinture, gardées sur ce PC ({@code config/spacecraft_paint_palette.json}) :
 * {@value #SAVED} cases rangées par lui et les {@value #RECENT} dernières couleurs choisies. Sans fichier : les seize teintures vanilla.
 *
 * <p>Lecture tolérante : une couleur illisible laisse sa case vide ; un fichier abîmé est mis de côté ({@code .illisible}) et remplacé par
 * la palette de départ. L'écran la lit à l'ouverture et l'écrit à la fermeture, seulement si elle a changé.
 */
public final class PaintPalette {
	public static final int SAVED = 33;
	public static final int RECENT = 8;
	/** Contenu d'une case vide. */
	public static final int EMPTY = -1;
	private static final String FILE_NAME = "spacecraft_paint_palette.json";
	private static final String SAVED_KEY = "saved";
	private static final String RECENT_KEY = "recent";
	private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

	private final int[] saved = new int[SAVED];
	/** De la plus récente à la plus ancienne. */
	private final IntArrayList recent = new IntArrayList();
	private boolean changed;

	/** Palette de départ. */
	@VisibleForTesting
	PaintPalette() {
		Arrays.fill(saved, EMPTY);
		for (DyeColor dye : DyeColor.VALUES) {
			saved[dye.ordinal()] = dye.getTextureDiffuseColor() & 0xFFFFFF;
		}
	}

	/** Couleur 0xRRGGBB d'une case, ou {@link #EMPTY}. */
	public int saved(int slot) {
		return saved[slot];
	}

	/** Range une couleur 0xRRGGBB dans une case, ou la vide ({@link #EMPTY}). */
	public void setSaved(int slot, int color) {
		if (saved[slot] != color) {
			saved[slot] = color;
			changed = true;
		}
	}

	/** Dernières couleurs choisies, la plus récente en tête ; {@value #RECENT} au plus. */
	public IntList recent() {
		return IntLists.unmodifiable(recent);
	}

	/** Met une couleur en tête des récentes ; déjà là, elle remonte. */
	public void addRecent(int color) {
		if (!recent.isEmpty() && recent.getInt(0) == color) {
			return;
		}
		recent.rem(color);
		recent.add(0, color);
		recent.size(Math.min(recent.size(), RECENT));
		changed = true;
	}

	private static Path file() {
		return FabricLoader.getInstance().getConfigDir().resolve(FILE_NAME);
	}

	/** Palette du fichier, ou celle de départ s'il manque ou s'il est illisible. */
	public static PaintPalette load() {
		Path path = file();
		if (!Files.isRegularFile(path)) {
			return new PaintPalette();
		}
		try {
			return parse(Files.readString(path));
		} catch (IOException | JsonParseException e) {
			SpaceCraft.LOGGER.warn("Palette de peinture illisible ({}) : palette de départ", path, e);
			try {
				Files.move(path, path.resolveSibling(FILE_NAME + ".illisible"), StandardCopyOption.REPLACE_EXISTING);
			} catch (IOException moveFailure) {
				SpaceCraft.LOGGER.warn("Palette de peinture illisible non mise de côté ({})", path, moveFailure);
			}
			return new PaintPalette();
		}
	}

	/** Écrit la palette si elle a changé, par copie temporaire puis remplacement ; un échec est journalisé. */
	public void save() {
		if (!changed) {
			return;
		}
		Path path = file();
		try {
			Files.createDirectories(path.getParent());
			Path temporary = path.resolveSibling(FILE_NAME + ".tmp");
			Files.writeString(temporary, toJson());
			try {
				Files.move(temporary, path, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
			} catch (AtomicMoveNotSupportedException e) {
				Files.move(temporary, path, StandardCopyOption.REPLACE_EXISTING);
			}
			changed = false;
		} catch (IOException e) {
			SpaceCraft.LOGGER.warn("Palette de peinture non enregistrée ({})", path, e);
		}
	}

	/** Lit une palette ; {@link JsonParseException} si le texte n'est pas un objet JSON. */
	@VisibleForTesting
	static PaintPalette parse(String json) {
		if (!(JsonParser.parseString(json) instanceof JsonObject root)) {
			throw new JsonParseException("objet JSON attendu");
		}
		PaintPalette palette = new PaintPalette();
		if (root.get(SAVED_KEY) instanceof JsonArray colors) {
			for (int slot = 0; slot < SAVED; slot++) {
				palette.saved[slot] = slot < colors.size() ? color(colors.get(slot)) : EMPTY;
			}
		}
		if (root.get(RECENT_KEY) instanceof JsonArray colors) {
			for (JsonElement element : colors) {
				int color = color(element);
				if (color != EMPTY && palette.recent.size() < RECENT && !palette.recent.contains(color)) {
					palette.recent.add(color);
				}
			}
		}
		return palette;
	}

	private static int color(JsonElement element) {
		Integer color = element instanceof JsonPrimitive text && text.isString() ? Paint.parseHex(text.getAsString().strip()) : null;
		return color == null ? EMPTY : color;
	}

	@VisibleForTesting
	String toJson() {
		JsonArray slots = new JsonArray();
		for (int color : saved) {
			slots.add(color == EMPTY ? JsonNull.INSTANCE : new JsonPrimitive(Paint.hex(color)));
		}
		JsonArray last = new JsonArray();
		for (int color : recent) {
			last.add(Paint.hex(color));
		}
		JsonObject root = new JsonObject();
		root.add(SAVED_KEY, slots);
		root.add(RECENT_KEY, last);
		return GSON.toJson(root);
	}
}
