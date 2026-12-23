package com.spacecraft.access;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import java.util.UUID;
import net.minecraft.core.UUIDUtil;
import net.minecraft.world.entity.player.Player;
import org.jspecify.annotations.Nullable;

/**
 * Propriétaire d'un bien vanilla (conteneur posé par un joueur, wagonnet-entonnoir) : UUID et nom au moment de la pose
 * (docs/OWNERSHIP.md). Le nom sert à l'équipe vanilla d'un propriétaire hors ligne ({@code Crew#teamOf}) et au message de
 * refus. Valeur immuable, attachée par l'API Fabric et sauvegardée avec la block entity ou l'entité.
 */
public record BlockOwner(UUID id, String name) {
	public static final Codec<BlockOwner> CODEC = RecordCodecBuilder.create(instance -> instance.group(
		UUIDUtil.CODEC.fieldOf("id").forGetter(BlockOwner::id),
		Codec.STRING.optionalFieldOf("name", "").forGetter(BlockOwner::name)
	).apply(instance, BlockOwner::new));

	public static BlockOwner of(Player player) {
		return new BlockOwner(player.getUUID(), player.getScoreboardName());
	}

	/** Nom connu, ou null s'il n'a pas été enregistré. */
	public @Nullable String knownName() {
		return name.isEmpty() ? null : name;
	}
}
