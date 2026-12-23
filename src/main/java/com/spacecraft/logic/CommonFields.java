package com.spacecraft.logic;

import com.mojang.serialization.Codec;
import com.spacecraft.gps.GpsNames;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.LongSupplier;
import net.minecraft.core.UUIDUtil;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;
import org.jspecify.annotations.Nullable;

/**
 * Champs communs à toutes les block entities fonctionnelles (P9_DESIGN §4.1), portés par {@code SEBlockEntity} :
 * <ul>
 *   <li>{@code enabled} : marche/arrêt générique (vrai par défaut). Même clé NBT que les quatre champs propres qu'il
 *       remplace (émetteur, réacteur, générateur de gravité, moteur à hydrogène) : aucune migration ;</li>
 *   <li>{@code custom_name} : nom affiché dans le terminal, filtré comme les noms GPS, au plus {@value #NAME_MAX} points de
 *       code (absent du NBT s'il est vide) ;</li>
 *   <li>{@code groups} : groupes de blocs nommés (au plus {@value #MAX_GROUPS} noms d'au plus {@value #GROUP_NAME_MAX}
 *       points de code, sans doublon, dans l'ordre d'ajout) ;</li>
 *   <li>{@code block_id} : identifiant stable de 64 bits, non nul, tiré une fois à la première demande puis sauvegardé.
 *       Il voyage avec le NBT de la block entity : assemblage, désassemblage, scission, fusion, transit ;</li>
 *   <li>{@code placer} : joueur qui a posé le bloc dans le monde (facultatif), et {@code placer_name} son nom au moment de la
 *       pose (facultatif, docs/OWNERSHIP.md : équipe d'un propriétaire longtemps hors ligne, message de refus).</li>
 * </ul>
 * Logique pure (sans monde) : relue et écrite par {@code ValueInput}/{@code ValueOutput}, testée en JUnit.
 */
public final class CommonFields {
	public static final String ENABLED_KEY = "enabled";
	public static final String NAME_KEY = "custom_name";
	public static final String GROUPS_KEY = "groups";
	public static final String BLOCK_ID_KEY = "block_id";
	public static final String PLACER_KEY = "placer";
	public static final String PLACER_NAME_KEY = "placer_name";
	/** Longueur maximale d'un nom de joueur gardé (les pseudos Minecraft en font au plus 16). */
	public static final int PLACER_NAME_MAX = 32;
	public static final int NAME_MAX = GpsNames.MAX_LENGTH;
	public static final int GROUP_NAME_MAX = 24;
	public static final int MAX_GROUPS = 8;

	private boolean enabled = true;
	private String customName = "";
	private final List<String> groups = new ArrayList<>(2);
	private final List<String> groupsView = Collections.unmodifiableList(groups);
	private long blockId;
	private @Nullable UUID placer;
	private String placerName = "";

	/** Nom saisi filtré (vide : pas de nom). */
	public static String sanitizeName(@Nullable String raw) {
		return GpsNames.sanitize(raw, NAME_MAX);
	}

	/** Nom de groupe filtré (vide : invalide). */
	public static String sanitizeGroup(@Nullable String raw) {
		return GpsNames.sanitize(raw, GROUP_NAME_MAX);
	}

	/** Identifiant aléatoire non nul. */
	public static long drawId(LongSupplier random) {
		long id;
		do {
			id = random.getAsLong();
		} while (id == 0L);
		return id;
	}

	public boolean enabled() {
		return enabled;
	}

	/** Vrai si la valeur a changé. */
	public boolean setEnabled(boolean enabled) {
		if (this.enabled == enabled) {
			return false;
		}
		this.enabled = enabled;
		return true;
	}

	public String customName() {
		return customName;
	}

	/** Nom filtré ({@link #sanitizeName}) ; vrai s'il a changé. */
	public boolean setCustomName(@Nullable String raw) {
		String clean = sanitizeName(raw);
		if (clean.equals(customName)) {
			return false;
		}
		customName = clean;
		return true;
	}

	/** Groupes, dans l'ordre d'ajout (vue non modifiable). */
	public List<String> groups() {
		return groupsView;
	}

	public boolean inGroup(String name) {
		return groups.contains(name);
	}

	/** Ajoute un groupe (nom filtré) ; faux s'il est vide, déjà présent, ou si la liste est pleine. */
	public boolean addGroup(@Nullable String raw) {
		String clean = sanitizeGroup(raw);
		if (clean.isEmpty() || groups.contains(clean) || groups.size() >= MAX_GROUPS) {
			return false;
		}
		groups.add(clean);
		return true;
	}

	/** Retire un groupe (nom filtré) ; faux s'il n'y était pas. */
	public boolean removeGroup(@Nullable String raw) {
		return groups.remove(sanitizeGroup(raw));
	}

	/** Identifiant stable, 0 tant qu'il n'a pas été tiré. */
	public long blockId() {
		return blockId;
	}

	/** Tire l'identifiant s'il ne l'est pas encore ; vrai s'il vient de l'être. */
	public boolean ensureBlockId(LongSupplier random) {
		if (blockId != 0L) {
			return false;
		}
		blockId = drawId(random);
		return true;
	}

	/** Tire l'identifiant avec l'aléa du fil courant. */
	public boolean ensureBlockId() {
		return ensureBlockId(() -> ThreadLocalRandom.current().nextLong());
	}

	public @Nullable UUID placer() {
		return placer;
	}

	/** Nom du poseur enregistré à la pose (vide : inconnu). */
	public String placerName() {
		return placerName;
	}

	/** Pose le poseur et son nom (null ou vide : inconnu ; effacé avec le poseur). */
	public void setPlacer(@Nullable UUID placer, @Nullable String name) {
		setPlacer(placer);
		this.placerName = placer == null || name == null ? "" : name.length() > PLACER_NAME_MAX ? name.substring(0, PLACER_NAME_MAX) : name;
	}

	public void setPlacer(@Nullable UUID placer) {
		if (!Objects.equals(this.placer, placer)) {
			this.placerName = "";
		}
		this.placer = placer;
	}

	/**
	 * Relit les champs (clés absentes : valeurs par défaut). Les noms sont refiltrés, les groupes invalides ou en trop
	 * ignorés : un NBT édité à la main ne peut pas dépasser les bornes.
	 */
	public void read(ValueInput input) {
		enabled = input.getBooleanOr(ENABLED_KEY, true);
		customName = sanitizeName(input.getStringOr(NAME_KEY, ""));
		groups.clear();
		for (String raw : input.read(GROUPS_KEY, Codec.STRING.listOf()).orElse(List.of())) {
			addGroup(raw);
		}
		blockId = input.getLongOr(BLOCK_ID_KEY, 0L);
		placer = input.read(PLACER_KEY, UUIDUtil.CODEC).orElse(null);
		String name = input.getStringOr(PLACER_NAME_KEY, "");
		placerName = placer == null ? "" : name.length() > PLACER_NAME_MAX ? name.substring(0, PLACER_NAME_MAX) : name;
	}

	/** Écrit les champs ; les valeurs vides ou absentes ne sont pas écrites (sauf {@code enabled}, toujours présent). */
	public void write(ValueOutput output) {
		output.putBoolean(ENABLED_KEY, enabled);
		if (!customName.isEmpty()) {
			output.putString(NAME_KEY, customName);
		}
		if (!groups.isEmpty()) {
			output.store(GROUPS_KEY, Codec.STRING.listOf(), List.copyOf(groups));
		}
		if (blockId != 0L) {
			output.putLong(BLOCK_ID_KEY, blockId);
		}
		if (placer != null) {
			output.store(PLACER_KEY, UUIDUtil.CODEC, placer);
			if (!placerName.isEmpty()) {
				output.putString(PLACER_NAME_KEY, placerName);
			}
		}
	}
}
