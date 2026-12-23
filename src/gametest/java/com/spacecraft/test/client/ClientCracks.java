package com.spacecraft.test.client;

import java.lang.reflect.Field;
import java.util.List;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.server.level.BlockDestructionProgress;

/**
 * Fissures de casse connues du rendu du client ({@code ClientLevel#destroyingBlocks} depuis 26.2, {@code LevelRenderer} avant ;
 * privé, lu par réflexion) : ce que le client dessine, paquets {@code destroyBlockProgress} reçus compris.
 */
final class ClientCracks {
	private ClientCracks() {
	}

	/** Fissures dont l'identifiant est négatif (foreuses et armes : jamais celui d'une entité). Thread du client. */
	static List<BlockDestructionProgress> negative(Minecraft minecraft) {
		return all(minecraft).values().stream().filter(progress -> progress.getId() < 0).toList();
	}

	@SuppressWarnings("unchecked")
	private static Map<Integer, BlockDestructionProgress> all(Minecraft minecraft) {
		try {
			if (minecraft.level == null) {
				throw new IllegalStateException("Fissures du rendu : aucun niveau client");
			}
			Field field = ClientLevel.class.getDeclaredField("destroyingBlocks");
			field.setAccessible(true);
			return (Map<Integer, BlockDestructionProgress>) field.get(minecraft.level);
		} catch (ReflectiveOperationException e) {
			throw new IllegalStateException("Fissures du rendu : lecture impossible", e);
		}
	}

	/** Description courte (bloc et étape) des fissures, pour le journal. */
	static String describe(List<BlockDestructionProgress> cracks) {
		return cracks.stream().map(c -> c.getPos().toShortString() + " étape " + c.getProgress()).toList().toString();
	}
}
