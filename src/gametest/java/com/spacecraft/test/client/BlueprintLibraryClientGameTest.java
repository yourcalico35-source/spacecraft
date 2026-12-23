package com.spacecraft.test.client;

import com.spacecraft.blueprint.BlueprintData;
import com.spacecraft.blueprint.BlueprintItem;
import com.spacecraft.blueprint.BlueprintLibrary;
import com.spacecraft.blueprint.BlueprintRef;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.ModItems;
import com.spacecraft.ship.storage.ShipBlockStorage;
import java.util.UUID;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import org.jspecify.annotations.Nullable;

/**
 * Bibliothèque globale des plans en jeu (2026-10-29 ; captures dans build/run/clientGameTest/screenshots) : en solo, trois plans
 * dans le dossier (le sien, un plan partagé sans auteur, un plan d'un autre joueur, visible de l'hôte) ;
 * {@code /blueprint list} dans le chat ({@code blueprint_01_liste}) ; autocomplétion de {@code /blueprint load} avec un nom à
 * guillemets ({@code blueprint_02_autocompletion}) ; {@code /blueprint load "Frégate éclair"} avec deux plans vierges en main
 * (un seul consommé), puis {@code /blueprint folder} : chemin et bouton « Ouvrir » de l'hôte ({@code blueprint_03_load_dossier} ;
 * le bouton n'est pas cliqué).
 */
public class BlueprintLibraryClientGameTest implements FabricClientGameTest {
	@Override
	public void runTest(ClientGameTestContext context) {
		if (!ClientTestFilter.enabled(this)) {
			return;
		}
		try (TestSingleplayerContext world = context.worldBuilder().create()) {
			// Interface visible (chat) : un test précédent du même lancement a pu la masquer.
			context.runOnClient(minecraft -> HudVisibility.hide(minecraft, false));
			TestServerContext server = world.getServer();
			world.getConnection().waitForChunksRender();
			server.runCommand("time set noon");
			server.runCommand("weather clear");
			server.runCommand("gamerule advance_time false");
			server.runCommand("tp @a 0.5 -60 0.5 0 20");
			UUID[] ids = server.computeOnServer(BlueprintLibraryClientGameTest::savePlans);
			context.waitTicks(5);

			context.runOnClient(minecraft -> minecraft.player.connection.sendCommand("blueprint list"));
			context.waitTicks(10);
			Shots.take(context, "blueprint_01_liste");

			// Saisie au clavier (comme un joueur) : l'autocomplétion demande les noms au serveur.
			context.runOnClient(minecraft -> minecraft.gui.setScreen(new ChatScreen("/blueprint load", false)));
			context.waitTicks(2);
			context.getInput().typeChars(" \"F");
			context.waitTicks(10);
			Shots.take(context, "blueprint_02_autocompletion");
			context.runOnClient(minecraft -> minecraft.gui.setScreen(null));

			server.runOnServer(minecraftServer -> player(minecraftServer).setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModItems.BLUEPRINT, 2)));
			context.waitTicks(2);
			context.runOnClient(minecraft -> minecraft.player.connection.sendCommand("blueprint load \"Frégate éclair\""));
			context.waitTicks(5);
			context.runOnClient(minecraft -> minecraft.player.connection.sendCommand("blueprint folder"));
			context.waitTicks(10);
			Shots.take(context, "blueprint_03_load_dossier");

			String check = server.computeOnServer(minecraftServer -> {
				ServerPlayer player = player(minecraftServer);
				ItemStack hand = player.getMainHandItem();
				if (hand.getCount() != 1 || BlueprintItem.ref(hand) != null) {
					return "main : " + hand;
				}
				for (ItemStack stack : player.getInventory().getNonEquipmentItems()) {
					BlueprintRef ref = BlueprintItem.ref(stack);
					if (ref != null && ref.id().equals(ids[0])) {
						return null;
					}
				}
				return "plan écrit absent de l'inventaire";
			});
			server.runOnServer(minecraftServer -> {
				BlueprintLibrary library = BlueprintLibrary.get(minecraftServer);
				for (UUID id : ids) {
					library.delete(id);
				}
			});
			if (check != null) {
				throw new AssertionError("/blueprint load : " + check);
			}
		}
	}

	private static ServerPlayer player(MinecraftServer server) {
		return server.getPlayerList().getPlayers().getFirst();
	}

	/** Trois plans : le sien (« Frégate éclair »), un plan sans auteur, un plan d'un autre joueur ; renvoie leurs identifiants. */
	private static UUID[] savePlans(MinecraftServer server) {
		ServerPlayer player = player(server);
		BlueprintLibrary library = BlueprintLibrary.get(server);
		UUID[] ids = new UUID[3];
		ids[0] = save(library, "Frégate éclair", player.getUUID(), player.getScoreboardName(), 12);
		ids[1] = save(library, "Station partagée", null, "", 40);
		ids[2] = save(library, "Chasseur", UUID.randomUUID(), "Ami", 7);
		return ids;
	}

	private static UUID save(BlueprintLibrary library, String name, @Nullable UUID author, String authorName, int blocks) {
		ShipBlockStorage storage = new ShipBlockStorage();
		for (int i = 0; i < blocks; i++) {
			storage.setBlockState(new BlockPos(i % 8, i / 64, (i / 8) % 8), ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
		}
		BlueprintData data = BlueprintData.capture(UUID.randomUUID(), name, author, authorName, System.currentTimeMillis(), storage, state -> false);
		if (!(library.save(data) instanceof BlueprintLibrary.SaveResult.Saved)) {
			throw new AssertionError("plan « " + name + " » non enregistré");
		}
		return data.id();
	}
}
