package com.spacecraft.group;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import com.spacecraft.gps.GpsNames;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.core.UUIDUtil;
import org.jspecify.annotations.Nullable;

/**
 * Groupe de joueurs du mod (docs/SOCIAL_DESIGN.md §2) : nom, chef, membres (avec leur date d'arrivée : le plus ancien
 * succède au chef qui part), invitations en attente, bannis, refus récents, équipe vanilla qui le reflète
 * ({@link #teamName()}, alliance de tout le mod par {@code Crew}). État pur et mutable, modifié par {@link GroupRules} ;
 * persisté par {@link GroupRegistry}. Heures en millisecondes de l'horloge réelle (expirations de 72 h, délai de 10 min) ;
 * les ordres de la liste (arrivée des membres, invitations) sont gardés. Textes bornés à la construction (aussi à la relecture
 * du disque : {@link #text}), pour que l'encodage d'un payload ne puisse jamais échouer.
 */
public final class Group {
	/** Longueur maximale d'un nom de joueur gardé (points de code). */
	public static final int PLAYER_NAME_MAX = 32;

	/** Nom de joueur borné et filtré (pseudo vanilla inchangé). */
	static String text(String raw) {
		return GpsNames.sanitize(raw, PLAYER_NAME_MAX);
	}

	/**
	 * Membre : UUID, dernier nom connu (corrigé à la connexion), arrivée (ms) ; {@code stale} : ce nom a été repris par un autre
	 * joueur (revue de sécurité) — retiré de l'équipe vanilla, il n'y fait plus foi jusqu'à la prochaine connexion du membre, dont
	 * l'alliance tient par son UUID ({@code Crew#teamOf}).
	 */
	public record Member(UUID id, String name, long joined, boolean stale) {
		static final Codec<Member> CODEC = RecordCodecBuilder.create(instance -> instance.group(
			UUIDUtil.CODEC.fieldOf("id").forGetter(Member::id),
			Codec.STRING.optionalFieldOf("name", "").forGetter(Member::name),
			Codec.LONG.optionalFieldOf("joined", 0L).forGetter(Member::joined),
			Codec.BOOL.optionalFieldOf("stale_name", false).forGetter(Member::stale)
		).apply(instance, Member::new));

		public Member {
			name = text(name);
		}

		public Member(UUID id, String name, long joined) {
			this(id, name, joined, false);
		}
	}

	/** Invitation en attente : cible, son nom, auteur, création et expiration (ms). */
	public record Invite(UUID target, String targetName, UUID inviter, String inviterName, long created, long expires) {
		static final Codec<Invite> CODEC = RecordCodecBuilder.create(instance -> instance.group(
			UUIDUtil.CODEC.fieldOf("target").forGetter(Invite::target),
			Codec.STRING.optionalFieldOf("target_name", "").forGetter(Invite::targetName),
			UUIDUtil.CODEC.fieldOf("inviter").forGetter(Invite::inviter),
			Codec.STRING.optionalFieldOf("inviter_name", "").forGetter(Invite::inviterName),
			Codec.LONG.optionalFieldOf("created", 0L).forGetter(Invite::created),
			Codec.LONG.fieldOf("expires").forGetter(Invite::expires)
		).apply(instance, Invite::new));

		public Invite {
			targetName = text(targetName);
			inviterName = text(inviterName);
		}

		public boolean expired(long now) {
			return now >= expires;
		}
	}

	/** Banni : UUID, nom, date (ms). */
	public record Banned(UUID id, String name, long since) {
		static final Codec<Banned> CODEC = RecordCodecBuilder.create(instance -> instance.group(
			UUIDUtil.CODEC.fieldOf("id").forGetter(Banned::id),
			Codec.STRING.optionalFieldOf("name", "").forGetter(Banned::name),
			Codec.LONG.optionalFieldOf("since", 0L).forGetter(Banned::since)
		).apply(instance, Banned::new));

		public Banned {
			name = text(name);
		}
	}

	/** Refus récent d'une invitation de ce groupe : pas de nouvelle invitation avant {@link GroupRules#declineCooldownMs()}. */
	record Declined(UUID id, long at) {
		static final Codec<Declined> CODEC = RecordCodecBuilder.create(instance -> instance.group(
			UUIDUtil.CODEC.fieldOf("id").forGetter(Declined::id),
			Codec.LONG.fieldOf("at").forGetter(Declined::at)
		).apply(instance, Declined::new));
	}

	public static final Codec<Group> CODEC = RecordCodecBuilder.create(instance -> instance.group(
		UUIDUtil.CODEC.fieldOf("id").forGetter(Group::id),
		Codec.STRING.fieldOf("name").forGetter(Group::name),
		UUIDUtil.CODEC.fieldOf("leader").forGetter(Group::leader),
		Codec.STRING.fieldOf("team").forGetter(Group::teamName),
		Codec.BOOL.optionalFieldOf("adopted", false).forGetter(Group::adopted),
		Codec.LONG.optionalFieldOf("created", 0L).forGetter(Group::created),
		Member.CODEC.listOf().fieldOf("members").forGetter(group -> List.copyOf(group.members.values())),
		Invite.CODEC.listOf().optionalFieldOf("invites", List.of()).forGetter(group -> List.copyOf(group.invites.values())),
		Banned.CODEC.listOf().optionalFieldOf("banned", List.of()).forGetter(group -> List.copyOf(group.banned.values())),
		Declined.CODEC.listOf().optionalFieldOf("declined", List.of()).forGetter(group -> group.declined.entrySet().stream()
			.map(entry -> new Declined(entry.getKey(), entry.getValue())).toList())
	).apply(instance, Group::decoded));

	private final UUID id;
	private String name;
	private UUID leader;
	private final String teamName;
	private final boolean adopted;
	private final long created;
	final LinkedHashMap<UUID, Member> members = new LinkedHashMap<>();
	final LinkedHashMap<UUID, Invite> invites = new LinkedHashMap<>();
	final LinkedHashMap<UUID, Banned> banned = new LinkedHashMap<>();
	final LinkedHashMap<UUID, Long> declined = new LinkedHashMap<>();

	Group(UUID id, String name, UUID leader, String teamName, boolean adopted, long created) {
		this.id = id;
		this.name = GpsNames.sanitize(name, GroupRules.NAME_MAX);
		this.leader = leader;
		this.teamName = teamName;
		this.adopted = adopted;
		this.created = created;
	}

	private static Group decoded(UUID id, String name, UUID leader, String team, boolean adopted, long created, List<Member> members,
		List<Invite> invites, List<Banned> banned, List<Declined> declined) {
		Group group = new Group(id, name, leader, team, adopted, created);
		for (Member member : members) {
			group.members.putIfAbsent(member.id(), member);
		}
		for (Invite invite : invites) {
			group.invites.putIfAbsent(invite.target(), invite);
		}
		for (Banned ban : banned) {
			group.banned.putIfAbsent(ban.id(), ban);
		}
		for (Declined refusal : declined) {
			group.declined.put(refusal.id(), refusal.at());
		}
		return group;
	}

	/** Nom de l'équipe vanilla d'un nouveau groupe : {@code spacecraft_} et les 8 premiers chiffres hexadécimaux de son UUID. */
	public static String teamNameFor(UUID id) {
		return GroupTeams.TEAM_PREFIX + id.toString().substring(0, 8);
	}

	public UUID id() {
		return id;
	}

	public String name() {
		return name;
	}

	void rename(String name) {
		this.name = name;
	}

	public UUID leader() {
		return leader;
	}

	void setLeader(UUID leader) {
		this.leader = leader;
	}

	/** Équipe vanilla qui reflète le groupe. */
	public String teamName() {
		return teamName;
	}

	/** Équipe d'opérateur convertie ({@code /spacecraft group adopt}) : elle garde ses options (tir ami compris). */
	public boolean adopted() {
		return adopted;
	}

	public long created() {
		return created;
	}

	public boolean isLeader(UUID player) {
		return leader.equals(player);
	}

	public boolean isMember(UUID player) {
		return members.containsKey(player);
	}

	public @Nullable Member member(UUID player) {
		return members.get(player);
	}

	public Collection<Member> members() {
		return Collections.unmodifiableCollection(members.values());
	}

	public int size() {
		return members.size();
	}

	public Collection<Invite> invites() {
		return Collections.unmodifiableCollection(invites.values());
	}

	public Optional<Invite> invite(UUID target) {
		return Optional.ofNullable(invites.get(target));
	}

	public Collection<Banned> banned() {
		return Collections.unmodifiableCollection(banned.values());
	}

	public boolean isBanned(UUID player) {
		return banned.containsKey(player);
	}

	/** Date du dernier refus d'une invitation de ce groupe par {@code player}, ou vide. */
	public Optional<Long> declinedAt(UUID player) {
		return Optional.ofNullable(declined.get(player));
	}

	/** Le plus ancien des membres autres que {@code except} (successeur du chef), ou null. */
	@Nullable Member oldestExcept(UUID except) {
		Member oldest = null;
		for (Member member : members.values()) {
			if (!member.id().equals(except) && (oldest == null || member.joined() < oldest.joined())) {
				oldest = member;
			}
		}
		return oldest;
	}

	/** Nom du membre ou du banni {@code player}, sinon celui de son invitation, sinon null. */
	public @Nullable String nameOf(UUID player) {
		Member member = members.get(player);
		if (member != null) {
			return member.name();
		}
		Invite invite = invites.get(player);
		if (invite != null) {
			return invite.targetName();
		}
		Banned ban = banned.get(player);
		return ban != null ? ban.name() : null;
	}

	/** Membres dans l'ordre d'arrivée (copie). */
	public List<Member> membersByArrival() {
		List<Member> list = new ArrayList<>(members.values());
		list.sort((a, b) -> Long.compare(a.joined(), b.joined()));
		return list;
	}
}
