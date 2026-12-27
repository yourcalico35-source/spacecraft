package com.spacecraft.network;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.network.VersionCheck.Announcement;
import com.spacecraft.network.VersionCheck.Verdict;
import com.spacecraft.network.payload.VersionCheckPayload;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.handler.codec.DecoderException;
import io.netty.handler.codec.EncoderException;
import java.util.Locale;
import net.minecraft.network.codec.ByteBufCodecs;
import org.junit.jupiter.api.Test;

/**
 * Contrôle de version à la connexion, partie pure : les trois issues de la comparaison, refus des annonces mal formées ou trop
 * longues (validation et décodage du paquet), texte reçu rendu inoffensif, délai.
 */
class VersionCheckTest {
	private static final String FINGERPRINT = "0123456789abcdef".repeat(4);
	private static final String OTHER_FINGERPRINT = "fedcba9876543210".repeat(4);
	private static final Announcement SERVER = new Announcement(FINGERPRINT, "0.1.0 (37fe7af3)");

	@Test
	void compareGivesTheThreeVerdicts() {
		assertEquals(Verdict.COMPATIBLE, VersionCheck.compare(SERVER, new Announcement(FINGERPRINT, "0.1.0 (37fe7af3)")));
		assertEquals(Verdict.BUILD_DIFFERS, VersionCheck.compare(SERVER, new Announcement(FINGERPRINT, "0.1.0 (2e1ac6f0)")));
		assertEquals(Verdict.INCOMPATIBLE, VersionCheck.compare(SERVER, new Announcement(OTHER_FINGERPRINT, "0.1.0 (2e1ac6f0)")));
		// Même build mais autre empreinte (deux arbres modifiés du même commit) : incompatible quand même.
		assertEquals(Verdict.INCOMPATIBLE, VersionCheck.compare(SERVER, new Announcement(OTHER_FINGERPRINT, "0.1.0 (37fe7af3)")));
		// Annonce invalide (refusée par parse) : incompatible.
		assertEquals(Verdict.INCOMPATIBLE, VersionCheck.compare(SERVER, null));
	}

	@Test
	void parseRefusesMalformedOrTooLongAnnouncements() {
		assertNotNull(Announcement.parse(FINGERPRINT, "x".repeat(VersionCheck.MAX_BUILD_LENGTH)));
		assertNull(Announcement.parse(FINGERPRINT, "x".repeat(VersionCheck.MAX_BUILD_LENGTH + 1)), "build trop long");
		assertNull(Announcement.parse(FINGERPRINT + "0", "0.1.0"), "empreinte trop longue");
		assertNull(Announcement.parse(FINGERPRINT.substring(1), "0.1.0"), "empreinte trop courte");
		assertNull(Announcement.parse(FINGERPRINT.toUpperCase(Locale.ROOT), "0.1.0"), "hexadécimal majuscule");
		assertNull(Announcement.parse("g".repeat(VersionCheck.FINGERPRINT_LENGTH), "0.1.0"), "pas de l'hexadécimal");
		assertNull(Announcement.parse(null, "0.1.0"));
		assertNull(Announcement.parse(FINGERPRINT, null));
		assertThrows(IllegalArgumentException.class, () -> new Announcement(FINGERPRINT, "y".repeat(VersionCheck.MAX_BUILD_LENGTH + 1)));
	}

	@Test
	void payloadRoundTripsAndRefusesTooLongStrings() {
		VersionCheckPayload payload = new VersionCheckPayload(FINGERPRINT, "0.1.0 (37fe7af3+dirty)");
		ByteBuf buf = Unpooled.buffer();
		try {
			VersionCheckPayload.CODEC.encode(buf, payload);
			assertEquals(payload, VersionCheckPayload.CODEC.decode(buf));
			assertEquals(0, buf.readableBytes());

			// Build de 65 caractères écrit à la main (un client modifié) : refusé au décodage, rien n'est lu au-delà de la borne.
			buf.clear();
			ByteBufCodecs.STRING_UTF8.encode(buf, FINGERPRINT);
			ByteBufCodecs.STRING_UTF8.encode(buf, "z".repeat(VersionCheck.MAX_BUILD_LENGTH + 1));
			assertThrows(DecoderException.class, () -> VersionCheckPayload.CODEC.decode(buf));

			buf.clear();
			ByteBufCodecs.STRING_UTF8.encode(buf, FINGERPRINT + "00");
			ByteBufCodecs.STRING_UTF8.encode(buf, "0.1.0");
			assertThrows(DecoderException.class, () -> VersionCheckPayload.CODEC.decode(buf));

			// Le jeu n'envoie jamais plus long lui-même.
			buf.clear();
			assertThrows(EncoderException.class,
				() -> VersionCheckPayload.CODEC.encode(buf, new VersionCheckPayload(FINGERPRINT, "w".repeat(VersionCheck.MAX_BUILD_LENGTH + 1))));
		} finally {
			buf.release();
		}
	}

	@Test
	void receivedTextIsMadeHarmless() {
		assertEquals("0.1.0 (37fe7af3+dirty)", VersionCheck.displayBuild("0.1.0 (37fe7af3+dirty)"));
		// Codes de mise en forme, fins de ligne et contrôles : remplacés, jamais interprétés.
		assertEquals("?k0.1.0??evil?", VersionCheck.displayBuild("§k0.1.0\r\nevil\u0000"));
		assertEquals("?s ??jndi?x?", VersionCheck.displayBuild("%s ${jndi:x}"));
		assertFalse(VersionCheck.displayBuild("a%sb").contains("%"), "pas de motif de format");
		assertEquals("?", VersionCheck.displayBuild(""));
		assertEquals("?", VersionCheck.displayBuild(null));
		assertEquals(VersionCheck.MAX_BUILD_LENGTH, VersionCheck.displayBuild("a".repeat(500)).length());
		assertEquals("0123456789ab", VersionCheck.shortFingerprint(FINGERPRINT));
		assertEquals("?", VersionCheck.shortFingerprint("§c"));
		assertTrue(VersionCheck.displayFingerprint("§c\n" + "a".repeat(100)).startsWith("invalide ("));
		assertFalse(VersionCheck.displayFingerprint("§c\n" + "a".repeat(100)).contains("\n"));
	}

	@Test
	void buildIdentityFromVersionAndCommit() {
		assertEquals("0.1.0 (37fe7af3)", VersionCheck.buildIdentity("0.1.0", "37fe7af3"));
		assertEquals("0.1.0 (37fe7af3+dirty)", VersionCheck.buildIdentity("0.1.0", "37fe7af3+dirty"));
		// Deux arbres modifiés du même commit : le hash de leurs modifications les distingue.
		assertEquals("0.1.0 (37fe7af3+dirty.5c0f19ab)", VersionCheck.buildIdentity("0.1.0", "37fe7af3+dirty.5c0f19ab"));
		assertEquals("0.1.0 (unknown)", VersionCheck.buildIdentity("0.1.0", "37fe7af3+dirty.5C0F19AB"));
		assertEquals("0.1.0 (unknown)", VersionCheck.buildIdentity("0.1.0", "37fe7af3+dirty.5c0f"));
		assertEquals("0.1.0 (unknown)", VersionCheck.buildIdentity("0.1.0", "unknown"));
		assertEquals("0.1.0 (unknown)", VersionCheck.buildIdentity("0.1.0", null));
		// Ressource non remplie (lancement hors de Gradle) : le motif reste tel quel.
		assertEquals("0.1.0 (unknown)", VersionCheck.buildIdentity("0.1.0", "${commit}"));
		assertTrue(VersionCheck.buildIdentity("9".repeat(200), "37fe7af3").length() <= VersionCheck.MAX_BUILD_LENGTH);
	}

	/** Ce qui est gardé d'un lancement à l'autre pour un build ne l'est que si ce build ne peut pas désigner deux jars différents. */
	@Test
	void onlyAKnownCommitAndItsChangesIdentifyAJar() {
		for (String build : new String[] {"0.3.1 (c8c3d010)", "0.3.1 (c8c3d010+dirty.5c0f19ab)", "0.3.1-beta+a (c8c3)"}) {
			assertTrue(VersionCheck.identifiesJar(build), build);
		}
		// Sans git, hors du jeu, modifications sans empreinte, identité tronquée ou sans commit.
		for (String build : new String[] {"0.3.1 (unknown)", "? (unknown)", "0.3.1 (c8c3d010+dirty)", "0.3.1 (c8c3d010", "0.3.1", "?", "",
			VersionCheck.buildIdentity("0.3.1", null), VersionCheck.buildIdentity("0.3.1", "c8c3d010+dirty"),
			VersionCheck.buildIdentity("9".repeat(200), "c8c3d010")}) {
			assertFalse(VersionCheck.identifiesJar(build), build);
		}
	}

	@Test
	void identicalBuildsWithDifferentFingerprintsAreTold() {
		assertArrayEquals(new String[] {"0.1.0 (37fe7af3)", "0.1.0 (2e1ac6f0)"},
			VersionCheck.describeBuilds(SERVER, OTHER_FINGERPRINT, "0.1.0 (2e1ac6f0)"));
		assertArrayEquals(new String[] {"0.1.0 (37fe7af3) #0123456789ab", "0.1.0 (37fe7af3) #fedcba987654"},
			VersionCheck.describeBuilds(SERVER, OTHER_FINGERPRINT, "0.1.0 (37fe7af3)"));
		assertArrayEquals(new String[] {"0.1.0 (37fe7af3) #0123456789ab", "0.1.0 (37fe7af3) #?"},
			VersionCheck.describeBuilds(SERVER, "pas une empreinte", "0.1.0 (37fe7af3)"));
	}

	@Test
	void fallbackTextsTakeTheirArguments() {
		assertEquals(2, VersionCheck.EN_INCOMPATIBLE.split("%s", -1).length - 1);
		assertEquals(1, VersionCheck.EN_REQUIRED.split("%s", -1).length - 1);
		assertEquals(1, VersionCheck.EN_TIMEOUT.split("%s", -1).length - 1);
		assertEquals(2, VersionCheck.EN_BUILD_DIFFERS.split("%s", -1).length - 1);
	}

	@Test
	void timeoutIsBounded() {
		long start = 1_000_000_000L;
		assertFalse(VersionCheck.expired(start, start + 14_999_000_000L, VersionCheck.TIMEOUT_MILLIS));
		assertTrue(VersionCheck.expired(start, start + 15_000_000_000L, VersionCheck.TIMEOUT_MILLIS));
		assertTrue(VersionCheck.TIMEOUT_MILLIS >= 10_000L && VersionCheck.TIMEOUT_MILLIS <= 15_000L);
		// nanoTime peut être négatif : seule la différence compte.
		assertTrue(VersionCheck.expired(Long.MIN_VALUE + 5, Long.MIN_VALUE + 5 + 15_000_000_000L, VersionCheck.TIMEOUT_MILLIS));
	}
}
