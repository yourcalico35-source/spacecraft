package com.spacecraft.blueprint;

import com.mojang.serialization.Codec;
import com.spacecraft.SpaceCraft;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import net.minecraft.core.UUIDUtil;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.saveddata.SavedData;
import net.minecraft.world.level.saveddata.SavedDataType;

/**
 * Plans de l'ancienne bibliothèque d'un monde déjà migrés vers le dossier global (bibliothèque globale, corrections après revue
 * du 2026-10-29) : donnée sauvegardée du monde ({@code data/spacecraft/blueprint_migration.dat}). Chaque identifiant n'est migré
 * qu'une fois par monde : un plan migré puis supprimé du dossier (commande, modération, à la main) ne revient pas au démarrage
 * suivant. L'ancien dossier du monde reste intact (sauvegarde).
 */
public final class BlueprintMigration extends SavedData {
	static final Codec<BlueprintMigration> CODEC = UUIDUtil.CODEC.listOf().fieldOf("migrated").codec()
		.xmap(BlueprintMigration::new, migration -> List.copyOf(migration.migrated));
	public static final SavedDataType<BlueprintMigration> TYPE = new SavedDataType<>(SpaceCraft.id("blueprint_migration"), BlueprintMigration::new,
		CODEC, null);

	private final Set<UUID> migrated = new LinkedHashSet<>();

	/** Registre vide (nouveau monde, ou tests : registre en mémoire). */
	public BlueprintMigration() {
	}

	private BlueprintMigration(List<UUID> ids) {
		migrated.addAll(ids);
	}

	/** Registre du monde du serveur. */
	public static BlueprintMigration get(MinecraftServer server) {
		return server.getDataStorage().computeIfAbsent(TYPE);
	}

	public boolean contains(UUID id) {
		return migrated.contains(id);
	}

	/** Note l'identifiant comme migré (ou déjà présent dans le dossier). */
	public void add(UUID id) {
		if (migrated.add(id)) {
			setDirty();
		}
	}

	public int size() {
		return migrated.size();
	}
}
