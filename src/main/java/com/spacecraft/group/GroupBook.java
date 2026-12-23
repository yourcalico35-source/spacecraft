package com.spacecraft.group;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.core.UUIDUtil;
import org.jspecify.annotations.Nullable;

/**
 * Ensemble des groupes (état pur, sans Minecraft ; docs/SOCIAL_DESIGN.md §2) : groupes par identifiant, index joueur →
 * groupe (un joueur est dans un groupe au plus), invitations reçues par joueur, et table des joueurs déjà vus sur le
 * serveur ({@link Known} : nom → UUID, tenue à chaque connexion), qui sert à inviter ou bannir un joueur hors ligne par son
 * nom sans interroger le réseau (le cache des profils de vanilla le ferait sur le fil du serveur pour un nom inconnu).
 * Modifié par {@link GroupRules}, persisté par {@link GroupRegistry}.
 */
public final class GroupBook {
	/** Joueurs vus gardés au plus (les plus anciens sortent). */
	public static final int MAX_KNOWN = 4_096;

	/** Joueur déjà vu : UUID, nom tel qu'écrit, dernière connexion (ms). */
	public record Known(UUID id, String name, long seen) {
		static final Codec<Known> CODEC = RecordCodecBuilder.create(instance -> instance.group(
			UUIDUtil.CODEC.fieldOf("id").forGetter(Known::id),
			Codec.STRING.fieldOf("name").forGetter(Known::name),
			Codec.LONG.optionalFieldOf("seen", 0L).forGetter(Known::seen)
		).apply(instance, Known::new));

		public Known {
			name = Group.text(name);
		}
	}

	public static final Codec<GroupBook> CODEC = RecordCodecBuilder.create(instance -> instance.group(
		Codec.INT.optionalFieldOf("version").forGetter(book -> Optional.of(1)),
		Group.CODEC.listOf().optionalFieldOf("groups", List.of()).forGetter(book -> List.copyOf(book.groups.values())),
		Known.CODEC.listOf().optionalFieldOf("known", List.of()).forGetter(book -> List.copyOf(book.known.values()))
	).apply(instance, (version, groups, known) -> {
		GroupBook book = new GroupBook();
		for (Group group : groups) {
			book.add(group);
		}
		for (Known player : known) {
			book.remember(player.id(), player.name(), player.seen());
		}
		return book;
	}));

	private final Map<UUID, Group> groups = new LinkedHashMap<>();
	private final Map<UUID, UUID> groupOfPlayer = new HashMap<>();
	/** Par nom en minuscules ; ordre d'accès (le plus ancien en tête). */
	private final LinkedHashMap<String, Known> known = new LinkedHashMap<>(16, 0.75F, true);
	private final Map<UUID, String> knownNameById = new HashMap<>();

	public Collection<Group> groups() {
		return Collections.unmodifiableCollection(groups.values());
	}

	public @Nullable Group get(UUID id) {
		return groups.get(id);
	}

	/** Groupe du joueur, ou null. */
	public @Nullable Group groupOf(UUID player) {
		UUID id = groupOfPlayer.get(player);
		return id == null ? null : groups.get(id);
	}

	/** Groupe par nom (sans casse), ou null. */
	public @Nullable Group byName(String name) {
		for (Group group : groups.values()) {
			if (group.name().equalsIgnoreCase(name)) {
				return group;
			}
		}
		return null;
	}

	/** Groupe par nom d'équipe vanilla, ou null. */
	public @Nullable Group byTeam(String teamName) {
		for (Group group : groups.values()) {
			if (group.teamName().equals(teamName)) {
				return group;
			}
		}
		return null;
	}

	/** Invitations en attente reçues par {@code player} (tous groupes), dans l'ordre des groupes. */
	public List<GroupInvitation> invitationsOf(UUID player) {
		List<GroupInvitation> found = new ArrayList<>();
		for (Group group : groups.values()) {
			Group.Invite invite = group.invites.get(player);
			if (invite != null) {
				found.add(new GroupInvitation(group, invite));
			}
		}
		return found;
	}

	/** Invitation reçue, avec son groupe. */
	public record GroupInvitation(Group group, Group.Invite invite) {
	}

	void add(Group group) {
		groups.put(group.id(), group);
		for (Group.Member member : group.members()) {
			UUID previous = groupOfPlayer.put(member.id(), group.id());
			if (previous != null && !previous.equals(group.id())) {
				// Fichier incohérent (deux groupes pour un joueur) : le dernier lu l'emporte, l'autre le perd.
				Group other = groups.get(previous);
				if (other != null) {
					other.members.remove(member.id());
				}
			}
		}
	}

	void remove(Group group) {
		groups.remove(group.id());
		for (Group.Member member : group.members()) {
			groupOfPlayer.remove(member.id(), group.id());
		}
	}

	void addMember(Group group, Group.Member member) {
		group.members.put(member.id(), member);
		groupOfPlayer.put(member.id(), group.id());
	}

	void removeMember(Group group, UUID player) {
		group.members.remove(player);
		groupOfPlayer.remove(player, group.id());
	}

	/** Retire toutes les invitations reçues par {@code player} ; renvoie les groupes concernés. */
	List<Group> clearInvitations(UUID player) {
		List<Group> touched = new ArrayList<>();
		for (Group group : groups.values()) {
			if (group.invites.remove(player) != null) {
				touched.add(group);
			}
		}
		return touched;
	}

	// --- Joueurs vus -----------------------------------------------------------------------------------------------------

	/** Note un joueur vu (connexion) ; renvoie vrai si la table a changé. */
	public boolean remember(UUID id, String rawName, long now) {
		String name = Group.text(rawName);
		if (name.isEmpty()) {
			return false;
		}
		String previousName = knownNameById.get(id);
		if (previousName != null && !previousName.equalsIgnoreCase(name)) {
			// Ancien nom oublié seulement s'il désigne encore ce joueur (un autre a pu le reprendre).
			Known previous = known.get(previousName.toLowerCase(Locale.ROOT));
			if (previous != null && previous.id().equals(id)) {
				known.remove(previousName.toLowerCase(Locale.ROOT));
			}
		}
		Known before = known.put(name.toLowerCase(Locale.ROOT), new Known(id, name, now));
		if (before != null && !before.id().equals(id)) {
			// Nom repris par un autre compte : l'ancien n'est plus joignable par ce nom.
			knownNameById.remove(before.id());
		}
		knownNameById.put(id, name);
		Iterator<Map.Entry<String, Known>> eldest = known.entrySet().iterator();
		while (known.size() > MAX_KNOWN && eldest.hasNext()) {
			Known dropped = eldest.next().getValue();
			eldest.remove();
			knownNameById.remove(dropped.id(), dropped.name());
		}
		return before == null || !before.id().equals(id) || !before.name().equals(name);
	}

	/** Joueur vu sous ce nom (sans casse), ou vide. */
	public Optional<Known> known(String name) {
		return Optional.ofNullable(known.get(name.toLowerCase(Locale.ROOT)));
	}

	/** Dernier nom connu d'un joueur vu, ou null. */
	public @Nullable String knownName(UUID id) {
		return knownNameById.get(id);
	}
}
