package com.spacecraft.network.payload;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.gps.personal.GpsCoordinates;
import com.spacecraft.gps.personal.PersonalGps;
import com.spacecraft.gps.personal.PersonalGpsData;
import com.spacecraft.group.GroupRules;
import io.netty.buffer.Unpooled;
import io.netty.handler.codec.DecoderException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.SharedConstants;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Payloads des groupes et des points GPS personnels (docs/SOCIAL_DESIGN.md §4) : aller-retour, et lecture bornée — compte
 * négatif ou excessif et ordinal inconnu rejetés (paquet refusé, jamais lu en partie), textes coupés puis filtrés, brouillon
 * aux coordonnées non finies écarté, avis à la clé hors préfixe ignoré.
 */
class SocialPayloadsTest {
	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	private static RegistryFriendlyByteBuf buffer() {
		return new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY);
	}

	@Test
	void groupActionRoundTripsAndRejectsUnknownActions() {
		RegistryFriendlyByteBuf buf = buffer();
		UUID target = UUID.randomUUID();
		GroupActionPayload.CODEC.encode(buf, new GroupActionPayload(GroupActionPayload.Action.BAN, Optional.of(target), "§cBob\u0000"));
		GroupActionPayload read = GroupActionPayload.CODEC.decode(buf);
		assertEquals(GroupActionPayload.Action.BAN, read.action());
		assertEquals(Optional.of(target), read.target());
		assertEquals("cBob", read.text(), "texte filtré");
		RegistryFriendlyByteBuf bad = buffer();
		bad.writeByte(GroupActionPayload.Action.values().length);
		assertThrows(DecoderException.class, () -> GroupActionPayload.CODEC.decode(bad));
		RegistryFriendlyByteBuf tooLong = buffer();
		tooLong.writeByte(0);
		tooLong.writeBoolean(false);
		tooLong.writeUtf("x".repeat(GroupActionPayload.MAX_TEXT_READ + 1));
		assertThrows(DecoderException.class, () -> GroupActionPayload.CODEC.decode(tooLong), "texte trop long");
		assertEquals(GroupRules.NAME_MAX, new GroupActionPayload(GroupActionPayload.Action.CREATE, Optional.empty(), "y".repeat(40)).text().length());
	}

	@Test
	void groupStateCountsAreBounded() {
		GroupStatePayload state = new GroupStatePayload(Optional.of(new GroupStatePayload.GroupView(UUID.randomUUID(), "Pionniers", UUID.randomUUID(),
			false, List.of(new GroupStatePayload.Member(UUID.randomUUID(), "Alice", true)), List.of(), List.of())), List.of(), Optional.empty(), 3);
		RegistryFriendlyByteBuf buf = buffer();
		GroupStatePayload.CODEC.encode(buf, state);
		GroupStatePayload read = GroupStatePayload.CODEC.decode(buf);
		assertEquals("Pionniers", read.group().orElseThrow().name());
		assertEquals(3, read.maxMembers(), "limite réglée du serveur");
		// Écriture sûre : équipe d'opérateur au nom et aux entrées démesurés, listes trop longues coupées à leur borne.
		List<GroupStatePayload.Member> tooMany = new ArrayList<>();
		for (int i = 0; i < GroupRules.HARD_MAX_MEMBERS + 10; i++) {
			tooMany.add(new GroupStatePayload.Member(UUID.randomUUID(), "M".repeat(200), true));
		}
		List<String> longPlayers = new ArrayList<>();
		for (int i = 0; i < 100; i++) {
			longPlayers.add("#score_holder_" + "x".repeat(300));
		}
		GroupStatePayload huge = new GroupStatePayload(Optional.of(new GroupStatePayload.GroupView(UUID.randomUUID(), "\uD83D\uDE80".repeat(80),
			UUID.randomUUID(), true, tooMany, List.of(), List.of())), List.of(),
			Optional.of(new GroupStatePayload.OperatorTeam("Équipe ".repeat(100), longPlayers)), 99);
		RegistryFriendlyByteBuf hugeBuf = buffer();
		GroupStatePayload.CODEC.encode(hugeBuf, huge);
		GroupStatePayload hugeRead = GroupStatePayload.CODEC.decode(hugeBuf);
		assertEquals(GroupRules.HARD_MAX_MEMBERS, hugeRead.group().orElseThrow().members().size());
		assertEquals(GroupRules.HARD_MAX_MEMBERS, hugeRead.maxMembers(), "limite écrite bornée au plafond");
		assertEquals(GroupStatePayload.MAX_TEAM_PLAYERS, hugeRead.operatorTeam().orElseThrow().players().size());
		// Trop de membres : rejeté avant allocation.
		RegistryFriendlyByteBuf members = buffer();
		members.writeBoolean(true);
		members.writeUUID(UUID.randomUUID());
		members.writeUtf("G");
		members.writeUUID(UUID.randomUUID());
		members.writeBoolean(false);
		members.writeVarInt(GroupRules.HARD_MAX_MEMBERS + 1);
		assertThrows(DecoderException.class, () -> GroupStatePayload.CODEC.decode(members));
		RegistryFriendlyByteBuf negative = buffer();
		negative.writeBoolean(false);
		negative.writeVarInt(-1);
		assertThrows(DecoderException.class, () -> GroupStatePayload.CODEC.decode(negative));
		RegistryFriendlyByteBuf noLimit = buffer();
		noLimit.writeBoolean(false);
		noLimit.writeVarInt(0);
		noLimit.writeVarInt(0);
		assertThrows(DecoderException.class, () -> GroupStatePayload.CODEC.decode(noLimit), "limite de membres nulle");
	}

	@Test
	void gpsCreateIsBoundedAndDropsNonFiniteDrafts() {
		List<GpsPointCreatePayload.Draft> drafts = new ArrayList<>();
		drafts.add(new GpsPointCreatePayload.Draft("Base:nord", "d", 0x12345678, true, GpsPointCreatePayload.Mode.COORDS, 1.0, 2.0, 3.0));
		drafts.add(new GpsPointCreatePayload.Draft("NaN", "", 0, true, GpsPointCreatePayload.Mode.COORDS, Double.NaN, 0.0, 0.0));
		drafts.add(new GpsPointCreatePayload.Draft("Ici", "", 0, true, GpsPointCreatePayload.Mode.HERE, Double.NaN, 0.0, 0.0));
		RegistryFriendlyByteBuf buf = buffer();
		GpsPointCreatePayload.CODEC.encode(buf, new GpsPointCreatePayload(drafts));
		GpsPointCreatePayload read = GpsPointCreatePayload.CODEC.decode(buf);
		assertEquals(2, read.drafts().size(), "brouillon non fini écarté (sauf « ici », qui ignore ses coordonnées)");
		assertEquals("Base-nord", read.drafts().getFirst().name());
		assertEquals(0x345678, read.drafts().getFirst().color());
		RegistryFriendlyByteBuf many = buffer();
		many.writeVarInt(GpsCoordinates.MAX_PASTE + 1);
		assertThrows(DecoderException.class, () -> GpsPointCreatePayload.CODEC.decode(many));
		RegistryFriendlyByteBuf badMode = buffer();
		badMode.writeVarInt(1);
		badMode.writeUtf("n");
		badMode.writeUtf("");
		badMode.writeInt(0);
		badMode.writeBoolean(true);
		badMode.writeByte(7);
		assertThrows(DecoderException.class, () -> GpsPointCreatePayload.CODEC.decode(badMode));
		RegistryFriendlyByteBuf deletes = buffer();
		deletes.writeVarInt(PersonalGpsData.MAX_POINTS + 1);
		assertThrows(DecoderException.class, () -> GpsPointDeletePayload.CODEC.decode(deletes));
	}

	@Test
	void noticesAreClippedAndForeignKeysNeutralized() {
		// Cas du bloquant de la revue : une longue liste de pseudos en argument ne fait plus échouer l'encodage.
		String names = String.join(", ", Collections.nCopies(12, "Pseudo_De_16_car"));
		RegistryFriendlyByteBuf buf = buffer();
		SocialNoticePayload.CODEC.encode(buf, new SocialNoticePayload(SocialNoticePayload.Channel.GPS, "message.spacecraft.gps.refused.inbox_full",
			List.of(names, "deux", "trois"), true));
		SocialNoticePayload read = SocialNoticePayload.CODEC.decode(buf);
		assertEquals("message.spacecraft.gps.refused.inbox_full", read.key());
		assertEquals(SocialNoticePayload.MAX_ARGS, read.args().size());
		assertTrue(read.args().getFirst().length() <= SocialNoticePayload.MAX_ARG);
		RegistryFriendlyByteBuf foreign = buffer();
		SocialNoticePayload.CODEC.encode(foreign, new SocialNoticePayload(SocialNoticePayload.Channel.GROUP, "menu.quit", List.of(), false));
		assertEquals("message.spacecraft.group.unknown", SocialNoticePayload.CODEC.decode(foreign).key(), "clé étrangère neutralisée");
		assertEquals("ab", PayloadText.clip("ab\uD83D\uDE80", 3), "paire de substitution jamais coupée");
		assertEquals("", PayloadText.clip(null, 4));
	}

	@Test
	void personalStateAndMarkersAreBounded() {
		PersonalGps point = new PersonalGps(UUID.randomUUID(), "Base", "", Level.OVERWORLD, new Vec3(1.0, 2.0, 3.0), 0xFF7700, true, 5L,
			Optional.of(UUID.randomUUID()), Optional.of("Alice"));
		RegistryFriendlyByteBuf buf = buffer();
		PersonalGpsStatePayload.CODEC.encode(buf, new PersonalGpsStatePayload(List.of(point),
			List.of(new PersonalGpsStatePayload.Share(UUID.randomUUID(), "Alice", point, 90))));
		PersonalGpsStatePayload read = PersonalGpsStatePayload.CODEC.decode(buf);
		assertEquals(point.id(), read.points().getFirst().id());
		assertEquals(Optional.of("Alice"), read.points().getFirst().authorName());
		assertEquals(90, read.inbox().getFirst().minutesLeft());
		RegistryFriendlyByteBuf tooMany = buffer();
		tooMany.writeVarInt(PersonalGpsData.MAX_POINTS + 1);
		assertThrows(DecoderException.class, () -> PersonalGpsStatePayload.CODEC.decode(tooMany));

		RegistryFriendlyByteBuf markers = buffer();
		GpsMarkersPayload.CODEC.encode(markers, new GpsMarkersPayload(List.of(new GpsMarkersPayload.Marker(7L, GpsMarkersPayload.MarkerKind.PERSONAL,
			0xFF7700, "Base", new Vec3(1.0, 2.0, 3.0), Optional.empty(), Vec3.ZERO))));
		GpsMarkersPayload.Marker marker = GpsMarkersPayload.CODEC.decode(markers).markers().getFirst();
		assertEquals(GpsMarkersPayload.MarkerKind.PERSONAL, marker.kind());
		assertEquals(0xFF7700, marker.color());
		RegistryFriendlyByteBuf excess = buffer();
		excess.writeVarInt(GpsMarkersPayload.MAX_MARKERS + 1);
		assertThrows(DecoderException.class, () -> GpsMarkersPayload.CODEC.decode(excess));
	}
}
