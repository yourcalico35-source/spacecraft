package com.spacecraft.group;

import com.mojang.serialization.Codec;
import com.spacecraft.SpaceCraft;
import java.util.UUID;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.saveddata.SavedData;
import net.minecraft.world.level.saveddata.SavedDataType;
import org.jspecify.annotations.Nullable;

/**
 * Registre persistant des groupes ({@code SavedData} {@code spacecraft:groups}, {@code version: 1} ; docs/SOCIAL_DESIGN.md §2) :
 * l'état pur {@link GroupBook} (groupes, invitations, bannis, joueurs vus). Codec indulgent : champs facultatifs à leur
 * valeur par défaut, un groupe illisible est sauté sans perdre les autres (lecture partielle de vanilla).
 *
 * <p>{@link #peek} donne le registre du serveur courant sans passer par le stockage : {@code Crew#teamOf}, très sollicitée
 * (accès, convoyeurs, armes), ne fait qu'une lecture de champ et de table.
 */
public final class GroupRegistry extends SavedData {
	static final Codec<GroupRegistry> CODEC = GroupBook.CODEC.xmap(GroupRegistry::new, registry -> registry.book);
	public static final SavedDataType<GroupRegistry> TYPE = new SavedDataType<>(SpaceCraft.id("groups"), GroupRegistry::new, CODEC, null);

	private static @Nullable MinecraftServer currentServer;
	private static @Nullable GroupRegistry current;

	private final GroupBook book;

	public GroupRegistry() {
		this(new GroupBook());
	}

	private GroupRegistry(GroupBook book) {
		this.book = book;
	}

	public GroupBook book() {
		return book;
	}

	/** Registre du serveur (chargé ou créé), retenu pour {@link #peek}. */
	public static GroupRegistry get(MinecraftServer server) {
		GroupRegistry registry = current;
		if (registry != null && currentServer == server) {
			return registry;
		}
		registry = server.getDataStorage().computeIfAbsent(TYPE);
		currentServer = server;
		current = registry;
		return registry;
	}

	/** Registre déjà chargé de ce serveur, ou null (aucune lecture du stockage). */
	public static @Nullable GroupRegistry peek(@Nullable MinecraftServer server) {
		return server != null && currentServer == server ? current : null;
	}

	/** Oublie le registre retenu (arrêt du serveur). */
	public static void forget() {
		currentServer = null;
		current = null;
	}

	/** Équipe vanilla du groupe du joueur {@code player}, ou null s'il n'est dans aucun groupe. */
	public @Nullable String teamOf(UUID player) {
		Group group = book.groupOf(player);
		return group == null ? null : group.teamName();
	}

	/** À sauvegarder. */
	public void changed() {
		setDirty();
	}
}
