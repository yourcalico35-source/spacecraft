package com.spacecraft.remote.autopilot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Optional;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

/** Points tapés à l'écran de la commande (REMOTE_CONTROL_DESIGN, lot 5) : formats acceptés, refus. */
class WaypointParserTest {
	private static final double MIN_Y = -56.0;
	private static final double MAX_Y = 1192.0;

	private static Optional<WaypointParser.Parsed> parse(String text) {
		return WaypointParser.parse(text, MIN_Y, MAX_Y);
	}

	@Test
	void readsTheThreeFormats() {
		assertEquals(new WaypointParser.Parsed("", new Vec3(10.5, 64.0, -20.0)), parse("10.5 64 -20").orElseThrow());
		assertEquals(new WaypointParser.Parsed("", new Vec3(10.5, 64.0, -20.0)), parse("  10.5   64\t-20 ").orElseThrow());
		assertEquals(new WaypointParser.Parsed("", new Vec3(1.0, 2.0, 3.0)), parse("1,2,3").orElseThrow());
		assertEquals(new WaypointParser.Parsed("", new Vec3(1.0, 2.0, 3.0)), parse("1 , 2 ,3").orElseThrow());
		assertEquals(new WaypointParser.Parsed("Base", new Vec3(100.0, 70.0, -5.25)), parse("GPS:Base:100:70:-5.25:").orElseThrow());
		assertEquals(new WaypointParser.Parsed("Base", new Vec3(100.0, 70.0, -5.25)), parse("GPS:Base:100:70:-5.25:#FF75C9F1:").orElseThrow(),
			"couleur facultative");
		assertEquals(new WaypointParser.Parsed("", new Vec3(0.5, 0.0, -0.25)), parse("+.5 0 -.25").orElseThrow());
	}

	@Test
	void refusesGarbageAndUnboundedValues() {
		assertTrue(parse("").isEmpty());
		assertTrue(parse("   ").isEmpty());
		assertTrue(parse("1 2").isEmpty(), "deux nombres");
		assertTrue(parse("1 2 3 4").isEmpty(), "quatre nombres");
		assertTrue(parse("1;2;3").isEmpty());
		assertTrue(parse("1,2 3").isEmpty(), "séparateurs mêlés");
		assertTrue(parse("NaN 64 0").isEmpty());
		assertTrue(parse("Infinity 64 0").isEmpty());
		assertTrue(parse("1e3 64 0").isEmpty(), "pas de notation scientifique");
		assertTrue(parse("0x10 64 0").isEmpty());
		assertTrue(parse("1d 64 0").isEmpty());
		assertTrue(parse("30000001 64 0").isEmpty(), "|x| au-delà de 3e7");
		assertTrue(parse("0 64 -30000001").isEmpty(), "|z| au-delà de 3e7");
		assertTrue(parse("30000000 64 -30000000").isPresent(), "bornes comprises");
		assertTrue(parse("0 -57 0").isEmpty(), "sous le niveau, marge comprise");
		assertTrue(parse("0 1193 0").isEmpty(), "au-dessus du niveau");
		assertTrue(parse("0 -56 0").isPresent() && parse("0 1192 0").isPresent(), "bornes de y comprises");
		assertTrue(parse("GPS:Base:100:70:").isEmpty(), "format SE incomplet");
		assertTrue(parse("GPS:A:1:2:3:GPS:B:4:5:6:").isEmpty(), "un seul point");
	}

	@Test
	void refusesTooLongTexts() {
		String padded = "1 2 3" + " ".repeat(WaypointParser.MAX_LENGTH - 5);
		assertTrue(parse(padded).isPresent(), "64 caractères");
		assertTrue(parse(padded + " ").isEmpty(), "65 caractères");
	}

	/** Revue finale, M-4 : {@code read} lit le format sans les bornes, pour dire « illisible » ou « hors du niveau ». */
	@Test
	void readTellsUnreadableFromOutOfBounds() {
		assertTrue(WaypointParser.read("0 100000 0").isPresent() && parse("0 100000 0").isEmpty(), "lisible, au-dessus du niveau");
		assertTrue(WaypointParser.read("40000000 70 0").isPresent() && parse("40000000 70 0").isEmpty(), "lisible, hors de la bordure");
		assertEquals(parse("GPS:Base:100:70:-5.25:"), WaypointParser.read("GPS:Base:100:70:-5.25:"), "dans les bornes : même lecture");
		assertTrue(WaypointParser.read("nope").isEmpty(), "illisible");
		assertTrue(WaypointParser.read("1 2").isEmpty(), "deux nombres");
		assertTrue(WaypointParser.read("NaN 64 0").isEmpty(), "non fini");
	}
}
