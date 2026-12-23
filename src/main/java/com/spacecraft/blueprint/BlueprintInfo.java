package com.spacecraft.blueprint;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.core.UUIDUtil;
import org.jspecify.annotations.Nullable;

/**
 * Métadonnées d'un plan (P9_DESIGN §9.1, §9.2) : ce que garde l'index de la bibliothèque, sans les blocs.
 *
 * @param created date de capture (millisecondes depuis l'époque Unix)
 */
public record BlueprintInfo(UUID id, String name, @Nullable UUID author, String authorName, long created, int blocks) {
	public static final Codec<BlueprintInfo> CODEC = RecordCodecBuilder.create(instance -> instance.group(
		UUIDUtil.CODEC.fieldOf("id").forGetter(BlueprintInfo::id),
		Codec.STRING.optionalFieldOf("name", "Plan").forGetter(BlueprintInfo::name),
		UUIDUtil.CODEC.optionalFieldOf("author").forGetter(info -> Optional.ofNullable(info.author())),
		Codec.STRING.optionalFieldOf("author_name", "").forGetter(BlueprintInfo::authorName),
		Codec.LONG.optionalFieldOf("created", 0L).forGetter(BlueprintInfo::created),
		Codec.INT.optionalFieldOf("blocks", 0).forGetter(BlueprintInfo::blocks)
	).apply(instance, (id, name, author, authorName, created, blocks) -> new BlueprintInfo(id, name, author.orElse(null), authorName, created, blocks)));

	/** Identifiant court affiché (8 premiers chiffres hexadécimaux), accepté par les commandes. */
	public String shortId() {
		return id.toString().substring(0, 8);
	}
}
