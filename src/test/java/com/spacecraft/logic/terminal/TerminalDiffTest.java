package com.spacecraft.logic.terminal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.logic.ActionList;
import com.spacecraft.logic.ActionSlot;
import com.spacecraft.logic.ActionTarget;
import com.spacecraft.logic.StatusDetail;
import io.netty.buffer.Unpooled;
import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntityTypes;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Terminal de grille (P9_DESIGN §6.8) : différentiel par version (entrées nouvelles ou changées, identifiants disparus) qui,
 * appliqué à la copie du client, redonne exactement l'état du serveur ; un changement d'état détaillé seul (outil de
 * vaisseau) est envoyé ; codecs réseau de l'en-tête et des entrées.
 */
class TerminalDiffTest {
	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	private static TerminalEntry entry(long id, String name, float value) {
		return new TerminalEntry(id, 0, new BlockPos((int) id, 0, 0), Blocks.FURNACE, BlockEntityTypes.FURNACE, name, 0, TerminalEntry.ENABLED,
			"fill", value);
	}

	@Test
	void diffAppliedToCopyMatchesServer() {
		Long2ObjectLinkedOpenHashMap<TerminalEntry> sent = new Long2ObjectLinkedOpenHashMap<>();
		Long2ObjectLinkedOpenHashMap<TerminalEntry> client = new Long2ObjectLinkedOpenHashMap<>();
		List<TerminalEntry> first = List.of(entry(1, "A", 0.1F), entry(2, "B", 0.2F), entry(3, "C", Float.NaN));
		TerminalDiff.Changes full = TerminalDiff.compute(sent, first);
		assertEquals(3, full.upserts().size());
		TerminalDiff.apply(sent, full.upserts(), full.removed());
		TerminalDiff.apply(client, full.upserts(), full.removed());

		List<TerminalEntry> second = List.of(entry(1, "A", 0.1F), entry(3, "C", Float.NaN), entry(4, "D", 0.4F), entry(2, "B2", 0.2F));
		TerminalDiff.Changes changes = TerminalDiff.compute(sent, second);
		assertEquals(List.of(4L, 2L), changes.upserts().stream().map(TerminalEntry::blockId).toList(), "nouveau et renommé seulement");
		assertTrue(changes.removed().isEmpty());
		TerminalDiff.apply(sent, changes.upserts(), changes.removed());
		TerminalDiff.apply(client, changes.upserts(), changes.removed());

		List<TerminalEntry> third = new ArrayList<>(second);
		third.removeIf(entry -> entry.blockId() == 3);
		TerminalDiff.Changes removal = TerminalDiff.compute(sent, third);
		assertTrue(removal.upserts().isEmpty(), "NaN égal à NaN : aucune fausse différence");
		assertEquals(List.of(3L), List.of(removal.removed().toArray(new Long[0])));
		TerminalDiff.apply(client, removal.upserts(), removal.removed());
		assertEquals(third.size(), client.size());
		for (TerminalEntry entry : third) {
			assertEquals(entry, client.get(entry.blockId()));
		}
		assertTrue(TerminalDiff.compute(client, third).isEmpty(), "copie identique");
	}

	@Test
	void statusChangeAloneIsSent() {
		Long2ObjectLinkedOpenHashMap<TerminalEntry> sent = new Long2ObjectLinkedOpenHashMap<>();
		TerminalEntry working = entry(1, "Foreuse", 1.0F);
		TerminalDiff.Changes first = TerminalDiff.compute(sent, List.of(working));
		TerminalDiff.apply(sent, first.upserts(), first.removed());
		TerminalEntry full = new TerminalEntry(working.blockId(), working.member(), working.pos(), working.block(), working.type(), working.name(),
			working.groups(), working.flags(), working.mainProperty(), working.mainValue(),
			new StatusDetail.Status("gui.spacecraft.ship_tool.status.cargo_full", "", true));
		TerminalDiff.Changes changes = TerminalDiff.compute(sent, List.of(full));
		assertEquals(List.of(full), changes.upserts(), "état détaillé changé : entrée renvoyée");
	}

	@Test
	void codecsRoundTrip() {
		RegistryFriendlyByteBuf buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY));
		TerminalEntry entry = new TerminalEntry(-7L, 2, new BlockPos(1, -2, 3), Blocks.FURNACE, BlockEntityTypes.FURNACE, "Four",
			0b101, TerminalEntry.ENABLED | TerminalEntry.HAS_SCREEN, "", Float.NaN);
		TerminalEntry.STREAM_CODEC.encode(buf, entry);
		assertEquals(entry, TerminalEntry.STREAM_CODEC.decode(buf));
		TerminalEntry tool = new TerminalEntry(9L, 0, BlockPos.ZERO, Blocks.FURNACE, BlockEntityTypes.FURNACE, "", 0, TerminalEntry.ENABLED
			| TerminalEntry.EQUIPPABLE, "active", 1.0F, new StatusDetail.Status("gui.spacecraft.ship_tool.status.missing", "item.spacecraft.steel_plate",
			true));
		TerminalEntry.STREAM_CODEC.encode(buf, tool);
		assertEquals(tool, TerminalEntry.STREAM_CODEC.decode(buf), "état détaillé transmis");
		TerminalEntry thruster = new TerminalEntry(10L, 0, BlockPos.ZERO, Blocks.FURNACE, BlockEntityTypes.FURNACE, "", 0, TerminalEntry.ENABLED,
			"thrust", 0.0F, StatusDetail.Status.NONE, (byte) 40);
		TerminalEntry.STREAM_CODEC.encode(buf, thruster);
		assertEquals(thruster, TerminalEntry.STREAM_CODEC.decode(buf), "limite de puissance transmise");
		assertTrue(thruster.hasPowerLimit() && !tool.hasPowerLimit());
		ActionList toolbar = ActionList.EMPTY.with(2, Optional.of(new ActionSlot(new ActionTarget.GroupRef("Portes"), "toggle")));
		TerminalHeader header = new TerminalHeader(List.of("S:Navette", "W:"), List.of("Portes", "Foreuses"), true,
			List.of(ActionList.EMPTY, toolbar, ActionList.EMPTY, ActionList.EMPTY, ActionList.EMPTY, ActionList.EMPTY), 11);
		TerminalHeader.STREAM_CODEC.encode(buf, header);
		TerminalHeader decoded = TerminalHeader.STREAM_CODEC.decode(buf);
		assertEquals(header, decoded);
		assertTrue(decoded.seated());
		assertEquals(toolbar, decoded.toolbars().get(1), "six barres transmises, vides comprises");
		assertEquals(1, decoded.groupIndex("Foreuses"));
		assertEquals(List.of(0, 1), decoded.slots(), "sans emplacements donnés : l'index de chaque membre");
		// Emplacements de couleur des grilles (blanc pour l'ancre, puis stables) : transmis, un par membre.
		TerminalHeader colored = new TerminalHeader(List.of("W#1a2b", "S:Navette", "S#abcd"), List.of(0, 3, 1), List.of(), false, List.of(), -1);
		TerminalHeader.STREAM_CODEC.encode(buf, colored);
		TerminalHeader coloredDecoded = TerminalHeader.STREAM_CODEC.decode(buf);
		assertEquals(colored, coloredDecoded);
		assertEquals(3, coloredDecoded.slot(1));
		assertEquals(5, coloredDecoded.slot(5), "membre inconnu : son index");
		assertEquals(List.of(0, 1), new TerminalHeader(List.of("S:A", "S:B"), List.of(-4, 1, 9), List.of(), false, List.of(), -1).slots(),
			"un emplacement par membre, jamais négatif");
	}
}
