package com.spacecraft.ship.assembly;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * Chunks retenus pour une file de scission ({@code ShipSplitter#holdsChunks}) : au plus {@link ShipSplitter#QUEUE_TICKET_TICKS} ticks
 * après que la file a été décidée (contre-revue du lot D de l'audit du 2026-12-05, BL2 : aucun vaisseau ne devient un chargeur de
 * chunks permanent).
 */
class SplitQueueTicketTest {
	@Test
	void chunksAreHeldForABoundedTimeOnly() {
		long queuedAt = 1_000L;
		assertTrue(ShipSplitter.holdsChunks(queuedAt, queuedAt), "file décidée à ce tick");
		assertTrue(ShipSplitter.holdsChunks(queuedAt, queuedAt + ShipSplitter.QUEUE_TICKET_TICKS), "jusqu'à la borne comprise");
		assertFalse(ShipSplitter.holdsChunks(queuedAt, queuedAt + ShipSplitter.QUEUE_TICKET_TICKS + 1), "au-delà de la borne : rendus");
		assertFalse(ShipSplitter.holdsChunks(queuedAt, Long.MAX_VALUE), "file éternelle : rendus");
		assertFalse(ShipSplitter.holdsChunks(queuedAt, queuedAt - 1), "temps qui recule (serveur relancé) : rendus");
	}
}
