package com.spacecraft.test.client;

import static com.spacecraft.test.client.MultiCellClientGameTest.look;
import static com.spacecraft.test.client.MultiCellClientGameTest.pos;
import static com.spacecraft.test.client.MultiCellClientGameTest.shot;

import com.spacecraft.SpaceCraft;
import com.spacecraft.content.block.ReliefLight;
import com.spacecraft.registry.ModBlocks;
import java.util.List;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.fabricmc.fabric.api.client.gametest.v1.world.TestWorldSave;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.phys.Vec3;

/**
 * Lumière des blocs en relief posés quand ils étaient des cubes pleins ({@link ReliefLight}), lue <em>chez le joueur</em> : à l'ouverture
 * du monde, pour un joueur en jeu qui arrive près d'eux, et pour un joueur qui avait déjà reçu le chunk. Chaque scène est une cabine
 * d'armure lourde fermée, à cheval sur deux chunks, dont le mur du bord de chunk porte un connecteur : noire tant qu'il était plein, elle
 * est éclairée à travers lui, dans le chunk voisin du sien.
 */
public class StoredReliefLightClientGameTest implements FabricClientGameTest {
	private static final int GROUND = -60;
	/** Connecteur de chaque scène, dernière case de son chunk vers l'est ; la cabine est dans le chunk suivant. */
	private static final BlockPos NEAR = new BlockPos(15, GROUND + 1, 20);
	private static final BlockPos FAR = NEAR.offset(1600, 0, 0);
	private static final BlockPos SENT = NEAR.offset(0, 0, 16);

	@Override
	public void runTest(ClientGameTestContext context) {
		if (!ClientTestFilter.enabled(this)) {
			return;
		}
		boolean smooth = context.computeOnClient(minecraft -> minecraft.options.ambientOcclusion().get());
		TestWorldSave save;
		try (TestSingleplayerContext world = context.worldBuilder().create()) {
			save = world.getWorldSave();
			TestServerContext server = world.getServer();
			server.runCommand("time set noon");
			server.runCommand("weather clear");
			ThrusterGallery.freezeTime(server);
			server.runCommand("gamemode spectator @a");
			server.runCommand("forceload add " + FAR.getX() + " " + FAR.getZ() + " " + (FAR.getX() + 4) + " " + FAR.getZ());
			view(server, NEAR);
			context.waitTicks(40);
			for (BlockPos connector : List.of(NEAR, FAR)) {
				cabin(server, connector);
			}
			context.waitTicks(20);
			for (BlockPos connector : List.of(NEAR, FAR)) {
				server.runOnServer(s -> replaceSilently(s.overworld(), connector));
				check(context, server, connector, "avant fermeture", false, false);
			}
			server.runCommand("forceload remove all");
			context.waitTicks(5);
		}
		try (TestSingleplayerContext world = save.open()) {
			TestServerContext server = world.getServer();
			context.runOnClient(minecraft -> {
				HudVisibility.hide(minecraft, true);
				minecraft.options.ambientOcclusion().set(false);
			});
			context.waitTicks(40);
			check(context, server, NEAR, "ouverture du monde", true, true);
			shot(context, world, "relief_lumiere_ancienne_ouverture");

			server.runOnServer(s -> {
				if (s.overworld().getChunkSource().getChunkNow(FAR.getX() >> 4, FAR.getZ() >> 4) != null) {
					throw new AssertionError("scène lointaine déjà chargée");
				}
			});
			view(server, FAR);
			context.waitTicks(60);
			check(context, server, FAR, "arrivée d'un joueur en jeu", true, true);
			shot(context, world, "relief_lumiere_ancienne_arrivee");

			// Chunk déjà reçu : le connecteur remplace l'armure des deux côtés sans passer par la lumière, puis la correction du serveur.
			view(server, SENT);
			context.waitTicks(40);
			cabin(server, SENT);
			context.waitTicks(20);
			context.runOnClient(minecraft -> replaceSilently(minecraft.level, SENT));
			server.runOnServer(s -> replaceSilently(s.overworld(), SENT));
			context.waitTicks(20);
			check(context, server, SENT, "chunk déjà reçu, avant correction", false, false);
			int checked = server.computeOnServer(s -> ReliefLight.refresh(s.overworld(), s.overworld().getChunkAt(SENT)));
			if (checked != 1) {
				throw new AssertionError("cases soumises : " + checked);
			}
			context.waitTicks(20);
			check(context, server, SENT, "chunk déjà reçu", true, true);
			shot(context, world, "relief_lumiere_ancienne_deja_recu");
		} finally {
			context.runOnClient(minecraft -> {
				minecraft.options.ambientOcclusion().set(smooth);
				HudVisibility.hide(minecraft, false);
			});
		}
	}

	/** Cabine creuse de 5 cases de côté, cube plein à la place du connecteur. */
	private static void cabin(TestServerContext server, BlockPos connector) {
		server.runCommand("fill " + pos(connector.offset(0, -1, -2)) + " " + pos(connector.offset(4, 3, 2)) + " spacecraft:heavy_armor_block hollow");
	}

	/** Connecteur écrit dans la section sans passer par le moteur de lumière : la lumière du chunk reste celle du cube plein. */
	private static void replaceSilently(Level level, BlockPos at) {
		BlockState state = ReliefGalleryClientGameTest.facing(ModBlocks.CONNECTOR, Direction.WEST, 0);
		LevelChunk chunk = level.getChunkAt(at);
		chunk.getSection(chunk.getSectionIndex(at.getY())).setBlockState(at.getX() & 15, at.getY() & 15, at.getZ() & 15, state);
		chunk.markUnsaved();
	}

	private static void view(TestServerContext server, BlockPos connector) {
		Vec3 center = Vec3.atCenterOf(connector);
		look(server, center.add(-4.0, 1.5, -2.5), center);
	}

	/** Lumière du ciel dans la case du connecteur (14 au soleil) puis derrière lui, dans la cabine et le chunk voisin (13) ; 0 si sombre. */
	private static void check(ClientGameTestContext context, TestServerContext server, BlockPos connector, String when, boolean onServer,
		boolean onClient) {
		List<BlockPos> cells = List.of(connector, connector.east());
		List<Integer> lit = List.of(14, 13);
		List<Integer> dark = List.of(0, 0);
		List<Integer> serverLight = server.computeOnServer(s -> cells.stream().map(cell -> s.overworld().getBrightness(LightLayer.SKY, cell)).toList());
		List<Integer> clientLight = context.computeOnClient(minecraft -> cells.stream().map(cell -> minecraft.level.getBrightness(LightLayer.SKY, cell)).toList());
		SpaceCraft.LOGGER.info("[StoredReliefLight] {} : ciel {} au serveur, {} chez le joueur", when, serverLight, clientLight);
		if (!serverLight.equals(onServer ? lit : dark)) {
			throw new AssertionError(when + " : lumière du serveur " + serverLight);
		}
		if (connector.equals(FAR) && !onClient) {
			return; // Hors de vue du joueur.
		}
		if (!clientLight.equals(onClient ? lit : dark)) {
			throw new AssertionError(when + " : lumière chez le joueur " + clientLight + ", au serveur " + serverLight);
		}
	}
}
