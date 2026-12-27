package com.spacecraft.logic.screen;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.script.ScreenPage;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** Tailles des écrans : surface de la dalle, rangées annoncées dans le README et permises par une page, cases de l'empreinte. */
class ScreenSizeTest {
	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	private static void check(ScreenSize size, int width, int height, int rows, int cells) {
		assertEquals(width, size.width(), size + " : largeur");
		assertEquals(height, size.height(), size + " : hauteur");
		assertEquals(rows, size.rows(), size + " : rangées");
		assertEquals(cells, size.spec().footprint().parts(), size + " : cases");
		assertTrue(size.rows() <= ScreenPage.MAX_ROWS, size + " : plus de rangées qu'une page");
	}

	@Test
	void sizesMatchTheSlab() {
		check(ScreenSize.SMALL, 84, 84, 8, 1);
		check(ScreenSize.WIDE, 180, 84, 8, 2);
		check(ScreenSize.LARGE, 276, 180, 18, 6);
		assertEquals(ScreenPage.MAX_ROWS, ScreenSize.LARGE.rows(), "la plus haute page remplit le plus grand écran");
	}
}
