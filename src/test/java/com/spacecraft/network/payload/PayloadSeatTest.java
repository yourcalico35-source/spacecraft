package com.spacecraft.network.payload;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.logic.ActionSlot;
import com.spacecraft.logic.ActionTarget;
import io.netty.buffer.Unpooled;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Paquets des sièges de commande (siège de pilotage, 2026-10-30) : déclenchement de la barre et gâchette d'un siège de la grille
 * du monde passent le fil à l'identique (identifiant de monture, position du siège en coordonnées du monde, négatives comprises).
 */
class PayloadSeatTest {
	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	private static <T> T roundTrip(StreamCodec<RegistryFriendlyByteBuf, T> codec, T payload) {
		RegistryFriendlyByteBuf buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY));
		try {
			codec.encode(buf, payload);
			T decoded = codec.decode(buf);
			assertEquals(0, buf.readableBytes(), "tampon entièrement lu");
			return decoded;
		} finally {
			buf.release();
		}
	}

	@Test
	void seatFireRoundTrips() {
		assertEquals(new SeatFirePayload(4021, true), roundTrip(SeatFirePayload.CODEC, new SeatFirePayload(4021, true)));
		assertEquals(new SeatFirePayload(7, false), roundTrip(SeatFirePayload.CODEC, new SeatFirePayload(7, false)));
	}

	@Test
	void toolbarTriggerCarriesWorldSeat() {
		ToolbarTriggerPayload world = new ToolbarTriggerPayload(123456, new BlockPos(-30000, -61, 29999), 5, 8);
		assertEquals(world, roundTrip(ToolbarTriggerPayload.CODEC, world));
	}

	private static SeatToolbarPayload.Bar bar(int index, String... actions) {
		return new SeatToolbarPayload.Bar(index, Arrays.stream(actions).map(action -> action.isEmpty() ? SeatToolbarPayload.Slot.EMPTY
			: new SeatToolbarPayload.Slot(Optional.of(new ActionSlot(ActionTarget.GridRef.INSTANCE, action)), Items.STONE, "action." + action, "", 0)).toList());
	}

	/** Le client garde les barres que le message ne porte pas ; un autre siège repart de six barres vides. */
	@Test
	void seatToolbarSendsChangedBarsOnly() {
		BlockPos seat = new BlockPos(1, 1, 1);
		SeatToolbarPayload first = new SeatToolbarPayload(7, seat, List.of(bar(0, "a", "", "b"), bar(1), bar(2, "c")), 2).appliedTo(null);
		assertEquals(6, first.bars().size(), "six barres chez le client");
		assertTrue(first.bar(1).isEmpty() && first.bar(1).slots().isEmpty(), "barre vide : aucun emplacement transmis");
		assertEquals("b", first.bar(0).slot(2).action().orElseThrow().actionId());
		assertEquals(SeatToolbarPayload.Slot.EMPTY, first.bar(2).slot(8), "au-delà des emplacements reçus : vide");

		SeatToolbarPayload second = new SeatToolbarPayload(7, seat, List.of(bar(0, "a", "", "b"), bar(1, "d"), bar(2)), -1).appliedTo(null);
		SeatToolbarPayload change = roundTrip(SeatToolbarPayload.CODEC, second.changesSince(first));
		assertEquals(List.of(1, 2), change.bars().stream().map(SeatToolbarPayload.Bar::index).toList(), "barres 2 et 3 seulement");
		assertEquals(second, change.appliedTo(first), "barre 1 gardée, barre 3 vidée");

		SeatToolbarPayload elsewhere = new SeatToolbarPayload(8, seat, List.of(bar(3, "e")), -1);
		assertEquals(elsewhere, elsewhere.changesSince(first), "autre monture : tout est envoyé");
		assertTrue(elsewhere.appliedTo(first).bar(0).isEmpty(), "autre monture : l'ancienne barre est oubliée");
	}

	/** Rassis d'office : l'indice passe le réseau, et ne reste pas dans l'état gardé par le client. */
	@Test
	void seatToolbarTellsAReseatedPilot() {
		SeatToolbarPayload plain = new SeatToolbarPayload(8, new BlockPos(1, 1, 1), List.of(bar(3, "e")), -1);
		assertFalse(roundTrip(SeatToolbarPayload.CODEC, plain).reseated(), "sans l'indice");
		SeatToolbarPayload reseated = roundTrip(SeatToolbarPayload.CODEC, plain.asReseated());
		assertTrue(reseated.reseated(), "avec l'indice");
		assertEquals(plain.bars(), reseated.bars(), "mêmes barres");
		assertEquals(plain.appliedTo(null), reseated.appliedTo(null), "état gardé sans l'indice");
	}
}
