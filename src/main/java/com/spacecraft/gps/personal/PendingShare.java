package com.spacecraft.gps.personal;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import com.spacecraft.gps.GpsNames;
import java.util.UUID;
import net.minecraft.core.UUIDUtil;

/**
 * Point GPS partagé en attente dans la boîte de réception d'un joueur (docs/SOCIAL_DESIGN.md §3) : le destinataire le garde
 * (copie ajoutée à ses points, auteur d'origine conservé) ou le refuse ; il expire au bout de {@link #TTL_MS} (7 jours).
 *
 * @param id         identifiant du partage (liens « [Garder] [Refuser] »)
 * @param sender     expéditeur
 * @param senderName son nom à l'envoi
 * @param point      copie du point faite par le serveur à l'envoi
 * @param sent       date d'envoi (ms)
 * @param expires    expiration (ms)
 */
public record PendingShare(UUID id, UUID sender, String senderName, PersonalGps point, long sent, long expires) {
	public static final long TTL_MS = 7L * 24L * 3_600_000L;
	public static final Codec<PendingShare> CODEC = RecordCodecBuilder.create(instance -> instance.group(
		UUIDUtil.CODEC.fieldOf("id").forGetter(PendingShare::id),
		UUIDUtil.CODEC.fieldOf("sender").forGetter(PendingShare::sender),
		Codec.STRING.optionalFieldOf("sender_name", "").forGetter(PendingShare::senderName),
		PersonalGps.CODEC.fieldOf("point").forGetter(PendingShare::point),
		Codec.LONG.optionalFieldOf("sent", 0L).forGetter(PendingShare::sent),
		Codec.LONG.fieldOf("expires").forGetter(PendingShare::expires)
	).apply(instance, PendingShare::new));

	public PendingShare {
		senderName = GpsNames.sanitize(senderName, GpsNames.MAX_LENGTH);
	}

	public boolean expired(long now) {
		return now >= expires;
	}
}
