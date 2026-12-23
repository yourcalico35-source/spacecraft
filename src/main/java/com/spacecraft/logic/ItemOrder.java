package com.spacecraft.logic;

import com.spacecraft.SpaceCraft;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import org.jspecify.annotations.Nullable;

/**
 * Objet, et quantité, écrits dans l'argument texte d'une action : {@code filter_add} et {@code filter_remove} d'un trieur
 * (« iron_ingot »), {@code craft} d'un assembleur (« steel_plate 50 » ; sans quantité : un exemplaire). L'objet s'écrit en entier
 * ({@code spacecraft:steel_plate}) ou sans espace de noms : celui du mod d'abord, puis celui du jeu.
 */
public record ItemOrder(Item item, int count) {
	/** Quantité la plus grande d'une commande (huit entrées de file de 999) ; au-delà, elle y est ramenée. */
	public static final int MAX_COUNT = 8 * 999;
	private static final Pattern FORMAT = Pattern.compile("(\\S+)(?:\\s+(\\d{1,9}))?");

	/** Commande écrite « objet » ou « objet quantité », ou null (mal écrite, objet inconnu, quantité nulle). */
	public static @Nullable ItemOrder parse(String text) {
		Matcher matcher = FORMAT.matcher(text.trim());
		if (!matcher.matches()) {
			return null;
		}
		Item item = item(matcher.group(1));
		int count = matcher.group(2) == null ? 1 : Math.min(MAX_COUNT, Integer.parseInt(matcher.group(2)));
		return item == null || count <= 0 ? null : new ItemOrder(item, count);
	}

	/** Objet de ce nom (casse indifférente), ou null s'il n'existe pas. */
	public static @Nullable Item item(String name) {
		String wanted = name.trim().toLowerCase(Locale.ROOT);
		if (wanted.indexOf(':') >= 0) {
			return find(Identifier.tryParse(wanted));
		}
		Item own = find(Identifier.tryBuild(SpaceCraft.MOD_ID, wanted));
		return own != null ? own : find(Identifier.tryBuild(Identifier.DEFAULT_NAMESPACE, wanted));
	}

	private static @Nullable Item find(@Nullable Identifier id) {
		Item item = id == null ? null : BuiltInRegistries.ITEM.getOptional(id).orElse(null);
		return item == Items.AIR ? null : item;
	}
}
