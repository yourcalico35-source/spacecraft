package com.spacecraft.test;

import java.lang.reflect.Field;
import java.util.List;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.gametest.framework.GameTestInfo;
import net.minecraft.gametest.framework.GameTestListener;
import net.minecraft.gametest.framework.GameTestRunner;
import org.jspecify.annotations.Nullable;

/**
 * Nettoyages exécutés à la fin d'un GameTest, qu'il réussisse ou échoue (assertion, délai dépassé ; revue du lot 6, M-15) : tickets de
 * chunks pris par le test, réglages, etc. Un {@code finally} dans la dernière étape ne s'exécute pas si une étape précédente échoue.
 * Écouteur de fin de test vanilla, placé avant celui du lanceur : au dernier test d'un lot, celui-ci installe aussitôt le lot suivant, dont
 * un nettoyage plus tardif reprendrait les chunks (les tests les attendraient sans fin) ou les réglages. Le {@code GameTestInfo} et ses
 * écouteurs sont lus par réflexion.
 */
final class TestCleanups {
	private static @Nullable Field infoField;
	private static @Nullable Field listenersField;

	private TestCleanups() {
	}

	/** Un nettoyage, exécuté une fois. */
	private static final class Cleanup implements GameTestListener {
		private final Runnable cleanup;
		private boolean done;

		private Cleanup(Runnable cleanup) {
			this.cleanup = cleanup;
		}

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
	}

	/** {@code cleanup} exécuté une fois, à la fin du test de {@code helper} (réussi ou non), dans l'ordre des appels. */
	static void always(GameTestHelper helper, Runnable cleanup) {
		List<GameTestListener> listeners = listeners(info(helper));
		int at = 0;
		while (at < listeners.size() && listeners.get(at) instanceof Cleanup) {
			at++;
		}
		listeners.add(at, new Cleanup(cleanup));
	}

	@SuppressWarnings("unchecked")
	private static List<GameTestListener> listeners(GameTestInfo info) {
		try {
			if (listenersField == null) {
				Field field = GameTestInfo.class.getDeclaredField("listeners");
				field.setAccessible(true);
				listenersField = field;
			}
			return (List<GameTestListener>) listenersField.get(info);
		} catch (ReflectiveOperationException e) {
			throw new IllegalStateException("écouteurs de GameTestInfo introuvables", e);
		}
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
