package com.spacecraft.network.payload;

import com.spacecraft.SpaceCraft;
import com.spacecraft.gps.GpsNames;
import com.spacecraft.group.GroupRules;
import io.netty.handler.codec.DecoderException;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.core.UUIDUtil;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/**
 * Client vers serveur : action de l'écran « Groupe » (docs/SOCIAL_DESIGN.md §4). {@code target} : joueur visé (invitation,
 * exclusion, bannissement, débannissement, nomination, annulation) ou groupe (accepter, refuser) ; {@code text} : nom du
 * groupe à créer, ou pseudo d'un joueur à inviter ou bannir par son nom. Lecture bornée : ordinal vérifié (paquet rejeté
 * sinon), texte d'au plus {@value #MAX_TEXT_READ} caractères puis filtré ({@link GpsNames#sanitize}, {@value GroupRules#NAME_MAX}
 * points de code). Droits, débit et validité revus sur le fil du serveur ({@code GroupService}).
 */
public record GroupActionPayload(Action action, Optional<UUID> target, String text) implements CustomPacketPayload {
	public static final Type<GroupActionPayload> TYPE = new Type<>(SpaceCraft.id("group_action"));
	public static final StreamCodec<RegistryFriendlyByteBuf, GroupActionPayload> CODEC = CustomPacketPayload.codec(
		GroupActionPayload::write, GroupActionPayload::read);
	/** Caractères UTF-16 lus au plus (deux fois la longueur permise : caractères hors du plan de base). */
	public static final int MAX_TEXT_READ = GroupRules.NAME_MAX * 2;

	/** Actions, dans l'ordre du réseau. */
	public enum Action {
		CREATE, INVITE, CANCEL_INVITE, ACCEPT, DECLINE, KICK, BAN, UNBAN, PROMOTE, LEAVE, DISSOLVE, REFRESH;

		private static final Action[] VALUES = values();
	}

	public GroupActionPayload {
		text = GpsNames.sanitize(text, GroupRules.NAME_MAX);
	}

	public static GroupActionPayload of(Action action) {
		return new GroupActionPayload(action, Optional.empty(), "");
	}

	public static GroupActionPayload of(Action action, UUID target) {
		return new GroupActionPayload(action, Optional.of(target), "");
	}

	public static GroupActionPayload of(Action action, String text) {
		return new GroupActionPayload(action, Optional.empty(), text);
	}

	private void write(RegistryFriendlyByteBuf buf) {
		buf.writeByte(action.ordinal());
		buf.writeBoolean(target.isPresent());
		target.ifPresent(uuid -> UUIDUtil.STREAM_CODEC.encode(buf, uuid));
		buf.writeUtf(text, MAX_TEXT_READ);
	}

	private static GroupActionPayload read(RegistryFriendlyByteBuf buf) {
		int ordinal = buf.readUnsignedByte();
		if (ordinal >= Action.VALUES.length) {
			throw new DecoderException("Action de groupe inconnue : " + ordinal);
		}
		Optional<UUID> target = buf.readBoolean() ? Optional.of(UUIDUtil.STREAM_CODEC.decode(buf)) : Optional.empty();
		return new GroupActionPayload(Action.VALUES[ordinal], target, buf.readUtf(MAX_TEXT_READ));
	}

	@Override
	public Type<GroupActionPayload> type() {
		return TYPE;
	}
}
