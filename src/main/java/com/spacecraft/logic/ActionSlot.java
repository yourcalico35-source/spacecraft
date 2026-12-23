package com.spacecraft.logic;

import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import io.netty.buffer.ByteBuf;
import java.util.regex.Pattern;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;

/**
 * Emplacement d'une liste d'actions (minuterie, capteur, bouton, barre d'outils ; P9_DESIGN §4.3) : une cible, l'identifiant
 * d'une action et son argument. Rien n'est validé ici contre les définitions (le client ne connaît pas l'exécuteur) :
 * {@code ActionService} revalide tout à chaque exécution, et une action inconnue ou un argument hors bornes est refusé.
 */
public record ActionSlot(ActionTarget target, String actionId, ActionArg arg) {
	/** Identifiants d'actions et de propriétés : minuscules, chiffres et soulignés, 32 caractères au plus. */
	public static final Pattern ID_PATTERN = Pattern.compile("[a-z0-9_]{1,32}");
	public static final int MAX_ID = 32;

	public ActionSlot {
		if (!isValidId(actionId)) {
			throw new IllegalArgumentException("identifiant d'action invalide : " + actionId);
		}
	}

	public ActionSlot(ActionTarget target, String actionId) {
		this(target, actionId, ActionArg.NONE);
	}

	/** Même action, autre cible. */
	public ActionSlot withTarget(ActionTarget target) {
		return new ActionSlot(target, actionId, arg);
	}

	/**
	 * L'identifiant suit-il {@link #ID_PATTERN} ? Lu caractère par caractère, sans expression régulière (audit 6.C1 : une
	 * action de groupe construisait un emplacement par membre, et relançait l'expression à chaque fois).
	 */
	public static boolean isValidId(String id) {
		if (id == null || id.isEmpty() || id.length() > MAX_ID) {
			return false;
		}
		for (int i = 0; i < id.length(); i++) {
			char c = id.charAt(i);
			if (!(c >= 'a' && c <= 'z' || c >= '0' && c <= '9' || c == '_')) {
				return false;
			}
		}
		return true;
	}

	public static final Codec<String> ID_CODEC = Codec.STRING.validate(id -> isValidId(id)
		? DataResult.success(id) : DataResult.error(() -> "identifiant d'action invalide : " + id));

	public static final Codec<ActionSlot> CODEC = RecordCodecBuilder.create(instance -> instance.group(
		ActionTarget.CODEC.fieldOf("target").forGetter(ActionSlot::target),
		ID_CODEC.fieldOf("action").forGetter(ActionSlot::actionId),
		ActionArg.CODEC.optionalFieldOf("arg", ActionArg.NONE).forGetter(ActionSlot::arg)
	).apply(instance, ActionSlot::new));

	public static final StreamCodec<ByteBuf, String> ID_STREAM_CODEC = ByteBufCodecs.stringUtf8(MAX_ID).map(id -> {
		if (!isValidId(id)) {
			throw new IllegalArgumentException("identifiant d'action invalide : " + id);
		}
		return id;
	}, id -> id);

	public static final StreamCodec<ByteBuf, ActionSlot> STREAM_CODEC = StreamCodec.composite(
		ActionTarget.STREAM_CODEC, ActionSlot::target,
		ID_STREAM_CODEC, ActionSlot::actionId,
		ActionArg.STREAM_CODEC, ActionSlot::arg,
		ActionSlot::new);
}
