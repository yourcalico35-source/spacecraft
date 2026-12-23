package com.spacecraft.gps.personal;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import com.spacecraft.gps.GpsNames;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.core.UUIDUtil;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

/**
 * Point GPS personnel d'un joueur (docs/SOCIAL_DESIGN.md §3), façon Space Engineers : sans balise ni antenne, visible du seul
 * joueur. Position <b>canonique</b> : dans l'espace, dimension de la tranche qui possède le Y global du point et y local dans
 * cette tranche ({@link GpsCoordinates}) ; ailleurs, la dimension et le y vanilla. Arrondie au centième.
 *
 * @param id          identifiant donné par le serveur
 * @param name        nom (1 à {@value GpsCoordinates#NAME_MAX} points de code, sans {@code :})
 * @param description description (0 à {@value GpsCoordinates#DESCRIPTION_MAX} points de code)
 * @param color       couleur 0xRRGGBB
 * @param showOnHud   affiché au HUD
 * @param created     création (ms, horloge réelle)
 * @param author      auteur d'origine d'un point reçu (gardé au repartage), vide pour un point créé par le joueur
 * @param authorName  nom de l'auteur d'origine
 */
public record PersonalGps(UUID id, String name, String description, ResourceKey<Level> dimension, Vec3 position, int color, boolean showOnHud,
	long created, Optional<UUID> author, Optional<String> authorName) {
	public static final Codec<PersonalGps> CODEC = RecordCodecBuilder.create(instance -> instance.group(
		UUIDUtil.CODEC.fieldOf("id").forGetter(PersonalGps::id),
		Codec.STRING.fieldOf("name").forGetter(PersonalGps::name),
		Codec.STRING.optionalFieldOf("description", "").forGetter(PersonalGps::description),
		Level.RESOURCE_KEY_CODEC.fieldOf("dimension").forGetter(PersonalGps::dimension),
		Vec3.CODEC.fieldOf("position").forGetter(PersonalGps::position),
		Codec.INT.optionalFieldOf("color", GpsCoordinates.DEFAULT_COLOR).forGetter(PersonalGps::color),
		Codec.BOOL.optionalFieldOf("show_on_hud", true).forGetter(PersonalGps::showOnHud),
		Codec.LONG.optionalFieldOf("created", 0L).forGetter(PersonalGps::created),
		UUIDUtil.CODEC.optionalFieldOf("author").forGetter(PersonalGps::author),
		Codec.STRING.optionalFieldOf("author_name").forGetter(PersonalGps::authorName)
	).apply(instance, PersonalGps::new));

	public PersonalGps {
		// Textes bornés aussi à la relecture du disque (codec non borné) : l'encodage d'un instantané ne peut pas échouer.
		name = GpsCoordinates.cleanName(name);
		description = GpsCoordinates.cleanDescription(description);
		authorName = authorName.map(origin -> GpsNames.sanitize(origin, GpsNames.MAX_LENGTH));
		color &= 0xFFFFFF;
	}

	public PersonalGps withShowOnHud(boolean show) {
		return new PersonalGps(id, name, description, dimension, position, color, show, created, author, authorName);
	}

	/** Copie reçue d'un autre joueur : nouvel identifiant, auteur d'origine gardé (sinon l'expéditeur), affichée au HUD. */
	public PersonalGps copyFor(UUID newId, UUID sender, String senderName, long now) {
		Optional<UUID> origin = author.isPresent() ? author : Optional.of(sender);
		Optional<String> originName = author.isPresent() ? authorName : Optional.of(senderName);
		return new PersonalGps(newId, name, description, dimension, position, color, true, now, origin, originName);
	}
}
