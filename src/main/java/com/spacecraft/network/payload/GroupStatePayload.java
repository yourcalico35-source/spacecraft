package com.spacecraft.network.payload;

import com.spacecraft.SpaceCraft;
import com.spacecraft.gps.GpsNames;
import com.spacecraft.group.GroupRules;
import io.netty.handler.codec.DecoderException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.core.UUIDUtil;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/**
 * Serveur vers un joueur : état de l'écran « Groupe » (docs/SOCIAL_DESIGN.md §4), instantané complet envoyé à la connexion,
 * à la demande ({@code REFRESH}) et après chaque changement qui le concerne. Son groupe (membres et connexion ; au chef
 * seulement : invitations envoyées et bannis), ses invitations reçues, l'équipe d'opérateur où il se trouve (lecture seule),
 * et l'avis de sa dernière action va à part ({@link SocialNoticePayload}). Lecture
 * bornée : chaque compte vérifié avant allocation (paquet rejeté sinon), textes coupés puis filtrés.
 */
public record GroupStatePayload(Optional<GroupView> group, List<Received> received, Optional<OperatorTeam> operatorTeam,
	int maxMembers)
	implements CustomPacketPayload {
	public static final Type<GroupStatePayload> TYPE = new Type<>(SpaceCraft.id("group_state"));
	public static final StreamCodec<RegistryFriendlyByteBuf, GroupStatePayload> CODEC = CustomPacketPayload.codec(
		GroupStatePayload::write, GroupStatePayload::read);
	/** Membres d'une équipe d'opérateur montrés au plus. */
	public static final int MAX_TEAM_PLAYERS = 64;
	/** Longueur lue d'un nom (caractères UTF-16), puis filtrée. */
	private static final int MAX_NAME_READ = 64;

	/** Membre : UUID, nom, en ligne. */
	public record Member(UUID id, String name, boolean online) {
	}

	/** Invitation envoyée (vue du chef) : cible, nom, minutes restantes. */
	public record Sent(UUID target, String name, int minutesLeft) {
	}

	/** Banni : UUID, nom. */
	public record Banned(UUID id, String name) {
	}

	/** Groupe du joueur ; {@code sent} et {@code banned} vides s'il n'en est pas le chef. */
	public record GroupView(UUID id, String name, UUID leader, boolean adopted, List<Member> members, List<Sent> sent, List<Banned> banned) {
	}

	/** Invitation reçue : groupe, son nom, auteur, minutes restantes. */
	public record Received(UUID groupId, String groupName, String inviterName, int minutesLeft) {
	}

	/** Équipe {@code /team} d'opérateur du joueur (non convertie en groupe) : nom affiché et membres. */
	public record OperatorTeam(String name, List<String> players) {
	}

	/**
	 * Écriture sûre (revue de sécurité) : chaque liste est coupée à sa borne de lecture et chaque texte à sa longueur
	 * ({@link PayloadText#clip}) : une équipe {@code /team} au nom très long ou une donnée relue du disque ne fait jamais échouer
	 * l'encodage (qui couperait la connexion du joueur).
	 */
	private void write(RegistryFriendlyByteBuf buf) {
		buf.writeBoolean(group.isPresent());
		group.ifPresent(view -> {
			UUIDUtil.STREAM_CODEC.encode(buf, view.id());
			text(buf, view.name());
			UUIDUtil.STREAM_CODEC.encode(buf, view.leader());
			buf.writeBoolean(view.adopted());
			List<Member> members = first(view.members(), GroupRules.HARD_MAX_MEMBERS);
			buf.writeVarInt(members.size());
			for (Member member : members) {
				UUIDUtil.STREAM_CODEC.encode(buf, member.id());
				text(buf, member.name());
				buf.writeBoolean(member.online());
			}
			List<Sent> sentList = first(view.sent(), GroupRules.HARD_MAX_PENDING);
			buf.writeVarInt(sentList.size());
			for (Sent sent : sentList) {
				UUIDUtil.STREAM_CODEC.encode(buf, sent.target());
				text(buf, sent.name());
				buf.writeVarInt(Math.max(0, sent.minutesLeft()));
			}
			List<Banned> bannedList = first(view.banned(), GroupRules.HARD_MAX_BANNED);
			buf.writeVarInt(bannedList.size());
			for (Banned banned : bannedList) {
				UUIDUtil.STREAM_CODEC.encode(buf, banned.id());
				text(buf, banned.name());
			}
		});
		List<Received> receivedList = first(received, GroupRules.HARD_MAX_RECEIVED);
		buf.writeVarInt(receivedList.size());
		for (Received invitation : receivedList) {
			UUIDUtil.STREAM_CODEC.encode(buf, invitation.groupId());
			text(buf, invitation.groupName());
			text(buf, invitation.inviterName());
			buf.writeVarInt(Math.max(0, invitation.minutesLeft()));
		}
		buf.writeVarInt(Math.clamp(maxMembers, 1, GroupRules.HARD_MAX_MEMBERS));
		buf.writeBoolean(operatorTeam.isPresent());
		operatorTeam.ifPresent(team -> {
			text(buf, team.name());
			List<String> players = first(team.players(), MAX_TEAM_PLAYERS);
			buf.writeVarInt(players.size());
			for (String player : players) {
				text(buf, player);
			}
		});
	}

	private static void text(RegistryFriendlyByteBuf buf, String text) {
		buf.writeUtf(PayloadText.clip(text, MAX_NAME_READ), MAX_NAME_READ);
	}

	private static <T> List<T> first(List<T> list, int max) {
		return list.size() <= max ? list : list.subList(0, max);
	}

	private static int count(RegistryFriendlyByteBuf buf, int max, String what) {
		int count = buf.readVarInt();
		if (count < 0 || count > max) {
			throw new DecoderException("Nombre de " + what + " invalide : " + count);
		}
		return count;
	}

	private static String name(RegistryFriendlyByteBuf buf) {
		return GpsNames.sanitize(buf.readUtf(MAX_NAME_READ), GpsNames.MAX_LENGTH);
	}

	private static GroupStatePayload read(RegistryFriendlyByteBuf buf) {
		Optional<GroupView> group = Optional.empty();
		if (buf.readBoolean()) {
			UUID id = UUIDUtil.STREAM_CODEC.decode(buf);
			String name = name(buf);
			UUID leader = UUIDUtil.STREAM_CODEC.decode(buf);
			boolean adopted = buf.readBoolean();
			int memberCount = count(buf, GroupRules.HARD_MAX_MEMBERS, "membres");
			List<Member> members = new ArrayList<>(memberCount);
			for (int i = 0; i < memberCount; i++) {
				members.add(new Member(UUIDUtil.STREAM_CODEC.decode(buf), name(buf), buf.readBoolean()));
			}
			int sentCount = count(buf, GroupRules.HARD_MAX_PENDING, "invitations envoyées");
			List<Sent> sent = new ArrayList<>(sentCount);
			for (int i = 0; i < sentCount; i++) {
				sent.add(new Sent(UUIDUtil.STREAM_CODEC.decode(buf), name(buf), buf.readVarInt()));
			}
			int bannedCount = count(buf, GroupRules.HARD_MAX_BANNED, "bannis");
			List<Banned> banned = new ArrayList<>(bannedCount);
			for (int i = 0; i < bannedCount; i++) {
				banned.add(new Banned(UUIDUtil.STREAM_CODEC.decode(buf), name(buf)));
			}
			group = Optional.of(new GroupView(id, name, leader, adopted, List.copyOf(members), List.copyOf(sent), List.copyOf(banned)));
		}
		int receivedCount = count(buf, GroupRules.HARD_MAX_RECEIVED, "invitations reçues");
		List<Received> received = new ArrayList<>(receivedCount);
		for (int i = 0; i < receivedCount; i++) {
			received.add(new Received(UUIDUtil.STREAM_CODEC.decode(buf), name(buf), name(buf), buf.readVarInt()));
		}
		int maxMembers = buf.readVarInt();
		if (maxMembers < 1 || maxMembers > GroupRules.HARD_MAX_MEMBERS) {
			throw new DecoderException("Limite de membres invalide : " + maxMembers);
		}
		Optional<OperatorTeam> operatorTeam = Optional.empty();
		if (buf.readBoolean()) {
			String name = name(buf);
			int playerCount = count(buf, MAX_TEAM_PLAYERS, "membres d'équipe");
			List<String> players = new ArrayList<>(playerCount);
			for (int i = 0; i < playerCount; i++) {
				players.add(name(buf));
			}
			operatorTeam = Optional.of(new OperatorTeam(name, List.copyOf(players)));
		}
		return new GroupStatePayload(group, List.copyOf(received), operatorTeam, maxMembers);
	}

	@Override
	public Type<GroupStatePayload> type() {
		return TYPE;
	}
}
