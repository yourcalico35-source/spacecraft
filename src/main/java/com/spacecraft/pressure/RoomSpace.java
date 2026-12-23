package com.spacecraft.pressure;

import org.jspecify.annotations.Nullable;

/**
 * Vue du solveur de pièces sur un espace de cases (P7_DESIGN §4.1) : le monde ({@code WorldRoomSpace}), un vaisseau
 * ({@code ShipRoomSpace}) ou un monde synthétique de test. Une vue n'est valable que pendant un passage du gestionnaire
 * (elle peut garder des chunks en cache).
 *
 * <p>Protocole : {@link #probe} lit une case ; s'il renvoie {@link #CELL}, {@link #profile()}, {@link #exposed()} et
 * {@link #exposedReason()} décrivent cette case jusqu'à l'appel suivant. Une case dans un chunk inaccessible est
 * {@link #UNKNOWN} : jamais lue, jamais chargée (règle R5).
 */
public interface RoomSpace {
	int UNKNOWN = 0;
	int CELL = 1;

	/** Lit la case {@code pos} ({@code BlockPos#asLong}). */
	int probe(long pos);

	/** Étanchéité de la dernière case lue. */
	AirtightProfile profile();

	/** La dernière case lue est « extérieure » : toute ouverture vers elle est une fuite. */
	boolean exposed();

	/** Cause de l'exposition de la dernière case lue (null si elle n'est pas exposée). */
	@Nullable LeakReason exposedReason();

	/** Clé de chunk ({@code ChunkPos#pack}) d'une case, pour la frontière d'un parcours incomplet. */
	long chunkOf(long pos);
}
