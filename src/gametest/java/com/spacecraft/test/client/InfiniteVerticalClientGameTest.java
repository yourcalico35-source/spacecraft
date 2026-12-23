package com.spacecraft.test.client;

import com.spacecraft.SpaceCraft;
import com.spacecraft.space.SpaceDimensions;
import com.spacecraft.space.orbit.PlayerTransit;
import com.spacecraft.space.slice.SliceMapping;
import com.spacecraft.space.slice.SpaceSliceLevels;
import com.spacecraft.space.slice.SpaceSlices;
import com.spacecraft.space.transit.TransitPlan;
import java.util.Locale;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;

/**
 * Vide sous les blocs d'une tranche, dans un vrai monde solo (P6C_DESIGN §D, étape 4 ; adapté à la boucle verticale) :
 * <ul>
 *   <li>joueur <b>spectateur</b> dans la tranche −7 à y = −5000, très loin sous ses blocs (−1984), avec un objet lâché à côté.
 *       Vanilla blesse aussi un spectateur sous le monde (dégâts « hors du monde » qui passent l'invulnérabilité) ; un
 *       spectateur ne change pas de tranche. Après 200 ticks : joueur vivant et intact côté serveur comme côté client, toujours à
 *       la même hauteur (apesanteur), objet présent dans les deux (C6 empêche aussi le client de le retirer de son niveau).
 *       Capture {@code vide_01_sous_le_monde} : l'objet qui flotte à deux blocs devant le joueur, sur fond d'étoiles ;</li>
 *   <li>le même joueur passé en <b>survie</b> : il n'y a plus de vide infini sous la −7, il passe par la boucle
 *       ({@code PlayerTransit}) en haut de la +7, au même x/z, y local rebasé d'un pas (−5000 + 4064) ; l'objet, qui ne passe
 *       pas, reste dans la −7.</li>
 * </ul>
 */
public class InfiniteVerticalClientGameTest implements FabricClientGameTest {
	private static final int SLICE = -7;
	private static final double DEPTH_Y = -5000.0;

	@Override
	public void runTest(ClientGameTestContext context) {
		if (!ClientTestFilter.enabled(this)) {
			return;
		}
		context.runOnClient(minecraft -> HudVisibility.hide(minecraft, true));
		try (TestSingleplayerContext world = context.worldBuilder().create()) {
			TestServerContext server = world.getServer();
			world.getConnection().waitForChunksRender();
			ResourceKey<Level> key = SpaceSliceLevels.key(SLICE);
			int loopSlice = SpaceSlices.DEFAULT_RANGE.neighbour(SLICE, -1);
			ResourceKey<Level> loopKey = SpaceSliceLevels.key(loopSlice);
			server.runCommand("spacecraft space @a");
			context.waitFor(minecraft -> minecraft.level != null && minecraft.level.dimension() == SpaceDimensions.SPACE, 600);
			server.runCommand("gamemode spectator @a");
			server.runCommand("spacecraft space slice " + SLICE + " @a");
			context.waitFor(minecraft -> minecraft.level != null && minecraft.level.dimension() == key && minecraft.player != null, 600);
			context.waitTicks(10);
			String in = "execute in " + key.identifier() + " run ";
			server.runCommand(String.format(Locale.ROOT, in + "tp @a 0.5 %.1f 0.5 -90 15", DEPTH_Y));
			context.waitTicks(10);
			server.runCommand(String.format(Locale.ROOT, in + "summon minecraft:item 2.5 %.1f 0.5 {Item:{id:\"minecraft:iron_ingot\",count:3},PickupDelay:32767}",
				DEPTH_Y + 1.0));
			context.waitTicks(200);

			double[] client = context.computeOnClient(minecraft -> {
				AABB around = minecraft.player.getBoundingBox().inflate(8.0);
				return new double[] {minecraft.player.isAlive() ? 1 : 0, minecraft.player.getHealth(), minecraft.player.getMaxHealth(),
					minecraft.player.getY(), minecraft.level.getEntitiesOfClass(ItemEntity.class, around).size()};
			});
			String serverSide = server.computeOnServer(s -> {
				ServerLevel level = s.getLevel(key);
				ServerPlayer player = s.getPlayerList().getPlayers().getFirst();
				int items = level == null ? -1 : level.getEntitiesOfClass(ItemEntity.class, player.getBoundingBox().inflate(8.0)).size();
				return String.format(Locale.ROOT, "%s %b %.1f %.2f %d", player.level().dimension().identifier(), player.isAlive(), player.getHealth(),
					player.getY(), items);
			});
			SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[InfiniteVerticalClientTest] tranche %d, 200 ticks à y = %.0f (spectateur) : client vivant %s,"
				+ " vie %.1f/%.1f, y %.2f, %d objet(s) ; serveur (dimension, vivant, vie, y, objets) %s", SLICE, DEPTH_Y, client[0] == 1, client[1], client[2],
				client[3], (int) client[4], serverSide));
			if (client[0] != 1 || client[1] < client[2] || Math.abs(client[3] - DEPTH_Y) > 1.0 || client[4] < 1) {
				throw new AssertionError(String.format(Locale.ROOT, "Sous la tranche, côté client : vivant %s, vie %.1f/%.1f, y %.2f, %d objet(s)",
					client[0] == 1, client[1], client[2], client[3], (int) client[4]));
			}
			String[] parts = serverSide.split(" ");
			if (!parts[0].equals(key.identifier().toString()) || !parts[1].equals("true") || Integer.parseInt(parts[4]) < 1) {
				throw new AssertionError("Sous la tranche, côté serveur : " + serverSide);
			}
			Shots.take(context, "vide_01_sous_le_monde");

			// En survie, plus de vide infini sous la −7 : passage par la boucle en haut de la +7. Le chunk de l'objet est forcé : il
			// reste chargé après le départ du joueur, pour vérifier que l'objet, lui, ne passe pas.
			server.runCommand(in + "forceload add 0 0");
			int transitsBefore = server.computeOnServer(s -> PlayerTransit.transitsOf(s.getPlayerList().getPlayers().getFirst().getUUID()));
			server.runCommand("gamemode survival @a");
			context.waitFor(minecraft -> minecraft.level != null && minecraft.level.dimension() == loopKey && minecraft.gui.screen() == null, 600);
			context.waitTicks(10);
			double expectedY = SliceMapping.mapY(SliceMapping.Direction.DOWN, DEPTH_Y);
			String loop = server.computeOnServer(s -> {
				ServerPlayer player = s.getPlayerList().getPlayers().getFirst();
				ServerLevel below = s.getLevel(key);
				int left = below == null ? -1 : below.getEntitiesOfClass(ItemEntity.class, new AABB(-6, DEPTH_Y - 6, -6, 8, DEPTH_Y + 8, 8)).size();
				return String.format(Locale.ROOT, "%s %b %.2f %.2f %.2f %d %d %s", player.level().dimension().identifier(), player.isAlive(), player.getX(),
					player.getY(), player.getZ(), PlayerTransit.transitsOf(player.getUUID()) - transitsBefore, left, PlayerTransit.lastKindOf(player.getUUID()));
			});
			SpaceCraft.LOGGER.info("[InfiniteVerticalClientTest] passé en survie : boucle {} → {} (dimension, vivant, x, y, z, passages, objets restés"
				+ " dans la {}, genre) {}", SLICE, loopSlice, SLICE, loop);
			String[] after = loop.split(" ");
			if (!after[0].equals(loopKey.identifier().toString()) || !after[1].equals("true") || Math.abs(Double.parseDouble(after[3]) - expectedY) > 1.0
				|| Math.abs(Double.parseDouble(after[2]) - 0.5) > 0.5 || !after[5].equals("1") || Integer.parseInt(after[6]) < 1
				|| !after[7].equals(TransitPlan.Kind.SLICE_DOWN.name())) {
				throw new AssertionError("Passage par la boucle sous la tranche " + SLICE + " (attendu en " + loopKey.identifier() + " à y " + expectedY
					+ ") : " + loop);
			}

			server.runCommand(in + "forceload remove all");
			server.runCommand("spacecraft space return @a");
			context.waitFor(minecraft -> minecraft.level != null && minecraft.level.dimension() == Level.OVERWORLD, 600);
		} finally {
			context.runOnClient(minecraft -> HudVisibility.hide(minecraft, false));
		}
	}
}
