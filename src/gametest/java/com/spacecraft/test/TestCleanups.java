package com.spacecraft.test;

import java.lang.reflect.Field;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.gametest.framework.GameTestInfo;
import net.minecraft.gametest.framework.GameTestListener;
import net.minecraft.gametest.framework.GameTestRunner;
import org.jspecify.annotations.Nullable;

/**
 * Nettoyages exécutés à la fin d'un GameTest, qu'il réussisse ou échoue (assertion, délai dépassé ; revue du lot 6, M-15) : tickets de
 * chunks pris par le test, réglages, etc. Un {@code finally} dans la dernière étape ne s'exécute pas si une étape précédente échoue.
 * Écouteur de fin de test vanilla ({@link GameTestInfo#addListener}), le {@code GameTestInfo} lu par réflexion sur le helper.
 */
final class TestCleanups {
	private static @Nullable Field infoField;

	private TestCleanups() {
	}

	/** {@code cleanup} exécuté une fois, à la fin du test de {@code helper} (réussi ou non). */
	static void always(GameTestHelper helper, Runnable cleanup) {
		info(helper).addListener(new GameTestListener() {
			private boolean done;

			@Override
			public void testStructureLoaded(GameTestInfo testInfo) {
			}

			@Override
			public void testPassed(GameTestInfo testInfo, GameTestRunner runner) {
				run();
			}

			@Override
			public void testFailed(GameTestInfo testInfo, GameTestRunner runner) {
				run();
			}

			@Override
			public void testAddedForRerun(GameTestInfo original, GameTestInfo copy, GameTestRunner runner) {
			}

			private void run() {
				if (!done) {
					done = true;
					cleanup.run();
				}
			}
		});
	}

	private static GameTestInfo info(GameTestHelper helper) {
		try {
			if (infoField == null) {
				Field field = GameTestHelper.class.getDeclaredField("testInfo");
				field.setAccessible(true);
				infoField = field;
			}
			return (GameTestInfo) infoField.get(helper);
		} catch (ReflectiveOperationException e) {
			throw new IllegalStateException("GameTestInfo introuvable", e);
		}
	}
}
