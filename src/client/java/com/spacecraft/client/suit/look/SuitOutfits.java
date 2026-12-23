package com.spacecraft.client.suit.look;

import com.google.common.annotations.VisibleForTesting;
import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import com.mojang.serialization.Codec;
import com.mojang.serialization.JsonOps;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import com.spacecraft.SpaceCraft;
import com.spacecraft.survival.look.SuitLook;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;
import net.fabricmc.loader.api.FabricLoader;
import org.jspecify.annotations.Nullable;

/**
 * « Mes tenues » : celles que le joueur garde sur son ordinateur, dans {@code config/spacecraft-outfits.json}, pour les retrouver dans
 * tous ses mondes. Tant que ce fichier n'existe pas, celles de l'addon SpaceCraft Suit sont relues ({@value #LEGACY_FILE}, même format,
 * jamais modifié). Un changement reste en mémoire jusqu'à {@link #save} : renommer n'écrit pas le disque à chaque lettre.
 *
 * <p>Rien ne se perd en silence : une case illisible n'emporte pas les autres, et le fichier d'origine est copié de côté avant d'être
 * remplacé ; une écriture ratée est retentée ({@link #tick}). Thread client.
 */
public final class SuitOutfits {
	public static final int SLOTS = 12;
	public static final int NAME_LENGTH = 16;
	/** Ticks avant de retenter une écriture ratée (disque plein, fichier tenu par un autre programme). */
	@VisibleForTesting
	public static final int RETRY_TICKS = 600;
	private static final String FILE = "spacecraft-outfits.json";
	private static final String ASIDE_FILE = FILE + ".illisible";
	private static final String LEGACY_FILE = "spacecraft_suit_outfits.json";

	public record Outfit(String name, SuitLook look) {
		static final Codec<Outfit> CODEC = RecordCodecBuilder.create(i -> i.group(
			Codec.STRING.fieldOf("name").forGetter(Outfit::name),
			SuitLook.CODEC.fieldOf("look").forGetter(Outfit::look)
		).apply(i, Outfit::new));

		public Outfit {
			name = name.length() > NAME_LENGTH ? name.substring(0, NAME_LENGTH) : name;
		}
	}

	private static final Codec<Map<String, Outfit>> CODEC = Codec.unboundedMap(Codec.STRING, Outfit.CODEC);
	private static @Nullable SuitOutfits mine;

	private final Path folder;
	private final Map<Integer, Outfit> outfits = new TreeMap<>();
	private boolean dirty;
	/** Notre fichier a une partie illisible, pas encore copiée de côté : ne pas l'écraser d'ici là. */
	private boolean asideDue;
	/** Ticks avant la prochaine tentative d'écriture, ou -1 si aucune n'a échoué. */
	private int retryIn = -1;

	/** Tenues gardées dans ce dossier de configuration. */
	@VisibleForTesting
	public SuitOutfits(Path folder) {
		this.folder = folder;
		load();
	}

	/** Celles du joueur. */
	public static SuitOutfits mine() {
		if (mine == null) {
			mine = new SuitOutfits(FabricLoader.getInstance().getConfigDir());
		}
		return mine;
	}

	/** Fin de tick client : ne lit rien sur le disque tant que le joueur n'a pas ouvert l'écran. */
	static void endTick() {
		if (mine != null) {
			mine.tick();
		}
	}

	public @Nullable Outfit get(int slot) {
		return outfits.get(slot);
	}

	public void put(int slot, Outfit outfit) {
		outfits.put(slot, outfit);
		dirty = true;
	}

	public void remove(int slot) {
		outfits.remove(slot);
		dirty = true;
	}

	/** Lit les cases une par une : une case abîmée (fichier retouché à la main, version plus récente) ne vide pas les autres. */
	private void load() {
		Path own = folder.resolve(FILE);
		boolean legacy = !Files.exists(own);
		Path file = legacy ? folder.resolve(LEGACY_FILE) : own;
		if (!Files.exists(file)) {
			return;
		}
		boolean damaged = false;
		try {
			for (Map.Entry<String, JsonElement> entry : JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8)).getAsJsonObject().entrySet()) {
				try {
					int slot = Integer.parseInt(entry.getKey());
					if (slot < 0 || slot >= SLOTS) {
						throw new IllegalArgumentException("case inconnue");
					}
					outfits.put(slot, Outfit.CODEC.parse(JsonOps.INSTANCE, entry.getValue()).getOrThrow());
				} catch (RuntimeException e) {
					damaged = true;
					SpaceCraft.LOGGER.warn("Tenue gardée illisible, ignorée (case « {} » de {}) : {}", entry.getKey(), file, e.toString());
				}
			}
		} catch (IOException | RuntimeException e) {
			damaged = true;
			SpaceCraft.LOGGER.warn("Tenues gardées illisibles ({})", file, e);
		}
		// Le fichier de l'addon n'est jamais écrasé : rien à mettre de côté.
		asideDue = damaged && !legacy;
		setAside();
	}

	/** Copie de côté l'original en partie illisible ; vrai s'il n'y a plus rien à sauver. */
	private boolean setAside() {
		if (asideDue) {
			try {
				Files.copy(folder.resolve(FILE), folder.resolve(ASIDE_FILE), StandardCopyOption.REPLACE_EXISTING);
				asideDue = false;
			} catch (IOException e) {
				SpaceCraft.LOGGER.warn("Impossible de copier de côté {} : {}", folder.resolve(FILE), e.toString());
			}
		}
		return !asideDue;
	}

	/** Écrit les tenues si elles ont changé ; en cas d'échec, elles restent à écrire et {@link #tick} recommence plus tard. */
	public void save() {
		if (dirty) {
			dirty = !(setAside() && write());
			retryIn = dirty ? RETRY_TICKS : -1;
		}
	}

	@VisibleForTesting
	public void tick() {
		if (retryIn > 0 && --retryIn == 0) {
			save();
		}
	}

	private boolean write() {
		Map<String, Outfit> named = outfits.entrySet().stream().collect(Collectors.toMap(e -> e.getKey().toString(), Map.Entry::getValue));
		Path path = folder.resolve(FILE);
		try {
			Files.createDirectories(folder);
			// Écrit à côté puis remplace : une coupure en plein milieu ne détruit pas les tenues.
			Path temporary = folder.resolve(FILE + ".tmp");
			Files.writeString(temporary, CODEC.encodeStart(JsonOps.INSTANCE, named).getOrThrow().toString(), StandardCharsets.UTF_8);
			try {
				Files.move(temporary, path, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
			} catch (AtomicMoveNotSupportedException e) {
				Files.move(temporary, path, StandardCopyOption.REPLACE_EXISTING);
			}
			return true;
		} catch (IOException | RuntimeException e) {
			SpaceCraft.LOGGER.warn("Tenues non enregistrées ({}), nouvel essai plus tard : {}", path, e.toString());
			return false;
		}
	}
}
