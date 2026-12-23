package com.spacecraft.test.client;

import com.spacecraft.SpaceCraft;
import com.spacecraft.blueprint.BlueprintData;
import com.spacecraft.blueprint.BlueprintFiles;
import com.spacecraft.blueprint.BlueprintIds;
import com.spacecraft.blueprint.BlueprintIndex;
import com.spacecraft.blueprint.BlueprintItem;
import com.spacecraft.blueprint.BlueprintLibrary;
import com.spacecraft.blueprint.BlueprintRef;
import com.spacecraft.blueprint.BlueprintSettings;
import com.spacecraft.blueprint.ProjectorBlockEntity;
import com.spacecraft.blueprint.UploadedBlueprints;
import com.spacecraft.client.projection.BlueprintLibraryScreen;
import com.spacecraft.client.projection.ClientBlueprintLibrary;
import com.spacecraft.client.projection.ClientProjections;
import com.spacecraft.client.projection.ProjectorScreen;
import com.spacecraft.client.tabs.RowList;
import com.spacecraft.content.block.SEBlock;
import com.spacecraft.core.TestHooks;
import com.spacecraft.network.payload.BlueprintSavePayload;
import com.spacecraft.network.payload.ProjectionPayload;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.ModItems;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.ShipSettings;
import com.spacecraft.ship.storage.ShipBlockStorage;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;
import java.util.stream.Stream;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestDedicatedServerConnection;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestDedicatedServerContext;
import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.ChatComponent;
import net.minecraft.client.multiplayer.chat.GuiMessage;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;
import org.lwjgl.glfw.GLFW;

/**
 * Bibliothèque des plans côté client sur un vrai serveur dédié (2026-12-05, P9_DESIGN §9.7 ; captures dans
 * build/run/clientGameTest/screenshots). Le serveur du harnais tourne dans la même JVM et le même dossier que le client : le
 * dossier des plans du PC est donc détourné vers {@code blueprints-client-test}, distinct de celui du serveur
 * ({@code blueprints-test}). Jeu en français pendant tout le test (les libellés les plus longs), à l'échelle d'interface par
 * défaut ; l'anglais est rétabli à la fin.
 * <ol>
 *   <li>Écran « Bibliothèque » d'un dossier vide : le texte d'invitation passe à la ligne
 *       ({@code plans_serveur_00_bibliotheque_vide}).</li>
 *   <li>Capture d'un vaisseau avec deux plans vierges : un fichier dans le dossier du PC, rien dans la bibliothèque ni dans le
 *       dépôt du serveur, les deux vierges en main ({@code plans_serveur_01_capture}) ; un plan envoyé ensuite par le serveur
 *       sans nouvelle action du joueur est ignoré.</li>
 *   <li>Clic dans le vide : écran « Bibliothèque » ; le plan capturé, choisi puis envoyé à la touche Entrée, écrit un vierge avec
 *       un identifiant du dépôt ({@code plans_serveur_02_bibliotheque}).</li>
 *   <li>Clic sur un projecteur du monde avec l'objet écrit : plan chargé et projeté ({@code plans_serveur_03_projection}).</li>
 *   <li>Écran du projecteur, panneau « Bibliothèque » ouvert et lignes choisies à la vraie souris : un autre plan du PC chargé
 *       directement ({@code plans_serveur_04_projecteur_bibliotheque}).</li>
 *   <li>{@code /blueprint list} traitée par le client : son en-tête est dans le chat ({@code plans_serveur_05_liste}).</li>
 *   <li>Déconnexion puis reconnexion : objet, dépôt et projection intacts ; l'objet recharge son plan
 *       ({@code plans_serveur_06_reconnexion}).</li>
 *   <li>Pire plan valide (4 096 états distincts sur 256 sections) envoyé vers le vierge : plus de 32 767 octets, donc découpé par
 *       Fabric ({@code registerLarge}), reçu en entier sans déconnexion.</li>
 *   <li>Taille des plans réglée par le serveur ({@code /spacecraft config blueprints.max_blocks}) : à 6 000, un vaisseau de
 *       5 000 blocs capturé arrive sur le PC et y est renvoyé sans refus ; remis à 4 096, le même envoi est refusé (« au plus
 *       4 096 blocs »), et la copie du PC reste dans sa bibliothèque.</li>
 * </ol>
 */
public class BlueprintTransferDedicatedClientGameTest implements FabricClientGameTest {
	private static final int FLOOR_Y = -60;
	private static final BlockPos PROJECTOR = new BlockPos(0, FLOOR_Y, 2);
	private static final String CLIENT_FOLDER = "blueprints-client-test";
	private static final String SHIP_NAME = "Frégate distante";
	private static final String SECOND_NAME = "Station du PC";
	private static final String LARGE_NAME = "Croiseur de 5 000 blocs";
	/** Blocs du vaisseau de l'étape 8 : 20 × 10 × 25, au-dessus du réglage par défaut des plans (4 096). */
	private static final int LARGE_BLOCKS = 5_000;
	/** Taille au-delà de laquelle Fabric découpe un paquet du client vers le serveur ({@code SAFE_C2S_SPLIT_SIZE}, 26.2). */
	private static final int C2S_SPLIT_SIZE = 32_767;
	/** Clés des messages (chat et barre d'action) venus du serveur pendant le test. */
	private static final List<String> SERVER_KEYS = new CopyOnWriteArrayList<>();
	/** Messages venus du serveur pendant le test (arguments des refus). */
	private static final List<Component> SERVER_MESSAGES = new CopyOnWriteArrayList<>();
	/** Écouteur des messages du serveur inscrit (une fois : Fabric ne désinscrit pas) ; il ne relève rien hors du test. */
	private static boolean listenerRegistered;
	private static volatile boolean collecting;

	@Override
	public void runTest(ClientGameTestContext context) {
		if (!ClientTestFilter.enabled(this)) {
			return;
		}
		if (!listenerRegistered) {
			listenerRegistered = true;
			ClientReceiveMessageEvents.GAME.register((Component message, boolean overlay) -> {
				if (collecting) {
					collectKeys(message, SERVER_KEYS);
					SERVER_MESSAGES.add(message);
				}
			});
		}
		SERVER_KEYS.clear();
		SERVER_MESSAGES.clear();
		collecting = true;
		boolean gravity = ShipSettings.gravityEnabled;
		String language = context.computeOnClient(minecraft -> minecraft.getLanguageManager().getSelected());
		Path root = context.computeOnClient(minecraft -> minecraft.gameDirectory.toPath().resolve(CLIENT_FOLDER).toAbsolutePath().normalize());
		clearPlans(root);
		TestHooks.setClientBlueprintRoot(root);
		context.runOnClient(minecraft -> HudVisibility.hide(minecraft, false));
		context.runOnClient(minecraft -> setLanguage(minecraft, "fr_fr"));
		try (TestDedicatedServerContext server = context.worldBuilder().createServer()) {
			ShipSettings.gravityEnabled = false;
			UUID written;
			try (TestDedicatedServerConnection connection = server.connect()) {
				connection.waitForChunksRender();
				server.runCommand("time set noon");
				server.runCommand("weather clear");
				server.runCommand("gamerule advance_time false");
				server.runCommand("gamemode survival @a");
				if (!context.computeOnClient(ClientBlueprintLibrary::isRemote)) {
					throw new AssertionError("Le client devrait se savoir sur un serveur distant");
				}
				emptyLibrary(context);
				UUID captured = capture(context, server, root);
				written = sendFromLibraryScreen(context, server, captured);
				loadWrittenItem(context, server, written);
				projectorPanel(context, server, captured);
				server.runCommand(String.format(Locale.ROOT, "tp @a 3.5 %d -5.5 21 5", FLOOR_Y));
				context.waitTicks(5);
				context.runOnClient(minecraft -> minecraft.player.connection.sendCommand("blueprint list"));
				context.waitTicks(10);
				if (SERVER_KEYS.contains("command.unknown.command")) {
					throw new AssertionError("/blueprint list est partie au serveur au lieu d'être traitée par le client");
				}
				List<String> chat = context.computeOnClient(BlueprintTransferDedicatedClientGameTest::chatKeys);
				if (!chat.contains("command.spacecraft.blueprint.list.header")) {
					throw new AssertionError("En-tête de /blueprint list absent du chat : " + chat);
				}
				shot(context, "plans_serveur_05_liste");
			}
			try (TestDedicatedServerConnection connection = server.connect()) {
				connection.waitForChunksRender();
				reconnected(context, server, written);
				nearMaximumUpload(context, server);
				sizeSetByTheServer(context, server, root);
			}
		} finally {
			collecting = false;
			ShipSettings.gravityEnabled = gravity;
			TestHooks.setClientBlueprintRoot(null);
			context.runOnClient(minecraft -> setLanguage(minecraft, language));
			clearPlans(root);
		}
	}

	// --- Étapes ------------------------------------------------------------------------------------------------

	/** Étape 0 : écran « Bibliothèque » du dossier du PC encore vide, une fois le dossier lu. */
	private static void emptyLibrary(ClientGameTestContext context) {
		context.runOnClient(minecraft -> ClientBlueprintLibrary.openScreen(minecraft, ClientBlueprintLibrary.mainHand()));
		context.waitFor(minecraft -> minecraft.gui.screen() instanceof BlueprintLibraryScreen screen && !screen.reading()
			&& screen.planList().items().isEmpty(), 100);
		context.waitTicks(2);
		shot(context, "plans_serveur_00_bibliotheque_vide");
		context.runOnClient(minecraft -> minecraft.gui.setScreen(null));
		context.waitTicks(2);
	}

	/** Étape 1 : capture d'un vaisseau par le joueur distant ; renvoie l'identifiant du plan reçu par le PC. */
	private static UUID capture(ClientGameTestContext context, TestDedicatedServerContext server, Path root) {
		Path serverRoot = BlueprintLibrary.root();
		int serverPlans = countPlans(serverRoot);
		server.runCommand("tp @a 0.5 " + FLOOR_Y + " 0.5 0 0");
		server.runOnServer(s -> {
			ServerPlayer player = player(s);
			player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModItems.BLUEPRINT, 2));
			ShipBlockStorage storage = new ShipBlockStorage();
			for (int x = 0; x <= 2; x++) {
				for (int y = 0; y <= 2; y++) {
					storage.setBlockState(new BlockPos(x, y, 0), ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
				}
			}
			storage.setBlockState(new BlockPos(1, 0, 0), facing(ModBlocks.PROJECTOR, Direction.NORTH));
			ShipEntity ship = ShipEntity.create(s.overworld(), storage, new BlockPos(-1, FLOOR_Y + 1, 3));
			ship.setCustomName(Component.literal(SHIP_NAME));
			ship.setOwner(player.getUUID(), player.getScoreboardName());
			if (!s.overworld().addFreshEntity(ship)) {
				throw new AssertionError("vaisseau non ajouté");
			}
		});
		context.waitTicks(10);
		context.runOnClient(minecraft -> minecraft.gameMode.useItem(minecraft.player, InteractionHand.MAIN_HAND));
		context.waitFor(minecraft -> countPlans(root) == 1, 100);
		context.waitTicks(5);
		shot(context, "plans_serveur_01_capture");
		UUID captured = context.computeOnClient(minecraft -> {
			List<BlueprintIndex.Entry> entries = ClientBlueprintLibrary.library(minecraft).entries();
			return entries.stream().filter(entry -> entry.info().name().equals(SHIP_NAME)).map(BlueprintIndex.Entry::id).findFirst().orElse(null);
		});
		if (captured == null) {
			throw new AssertionError("Plan capturé absent de la bibliothèque du PC");
		}
		if (countPlans(serverRoot) != serverPlans) {
			throw new AssertionError("La capture distante a écrit dans la bibliothèque du serveur");
		}
		check(context, server, s -> {
			ItemStack hand = player(s).getMainHandItem();
			if (hand.getCount() != 2 || !BlueprintItem.isBlank(hand)) {
				return "les deux plans vierges devraient rester en main : " + hand;
			}
			return UploadedBlueprints.get(s).size() == 0 ? null : "la capture ne doit rien ranger au dépôt";
		}, 1);
		if (!SERVER_KEYS.contains("message.spacecraft.blueprint.captured_remote")) {
			throw new AssertionError("Annonce de la capture absente : " + SERVER_KEYS);
		}
		// Plan du serveur sans action du joueur (la capture a servi la sienne) : ignoré par le client, rien d'écrit.
		server.runOnServer(s -> ServerPlayNetworking.send(player(s), new BlueprintSavePayload(BlueprintSavePayload.Reason.CAPTURE,
			unsolicitedPlan())));
		context.waitTicks(20);
		if (countPlans(root) != 1) {
			throw new AssertionError("Plan du serveur enregistré sans action du joueur : " + countPlans(root) + " fichier(s)");
		}
		server.runOnServer(s -> List.copyOf(ShipManager.get(s.overworld()).ships()).forEach(ShipEntity::discard));
		return captured;
	}

	/** Étape 2 : clic dans le vide, écran « Bibliothèque », envoi du plan capturé ; renvoie l'identifiant écrit sur l'objet. */
	private static UUID sendFromLibraryScreen(ClientGameTestContext context, TestDedicatedServerContext server, UUID captured) {
		server.runCommand("tp @a 0.5 " + FLOOR_Y + " 0.5 0 -90");
		// Fin du délai du plan vierge après la capture.
		context.waitFor(minecraft -> !minecraft.player.getCooldowns().isOnCooldown(minecraft.player.getMainHandItem()), 60);
		context.waitTicks(5);
		context.runOnClient(minecraft -> minecraft.gameMode.useItem(minecraft.player, InteractionHand.MAIN_HAND));
		context.waitFor(minecraft -> minecraft.gui.screen() instanceof BlueprintLibraryScreen screen
			&& screen.planList().items().stream().anyMatch(entry -> entry.id().equals(captured)), 100);
		context.runOnClient(minecraft -> {
			BlueprintLibraryScreen screen = (BlueprintLibraryScreen) minecraft.gui.screen();
			screen.planList().select(screen.planList().items().stream().filter(entry -> entry.id().equals(captured)).findFirst().orElseThrow());
		});
		context.waitTicks(2);
		shot(context, "plans_serveur_02_bibliotheque");
		context.getInput().pressKey(GLFW.GLFW_KEY_ENTER);
		context.waitFor(minecraft -> minecraft.gui.screen() == null, 100);
		UUID[] written = new UUID[1];
		check(context, server, s -> {
			ServerPlayer player = player(s);
			BlueprintRef ref = writtenRef(player);
			if (ref == null) {
				return "aucun objet écrit dans l'inventaire";
			}
			if (ref.id().equals(captured) || !BlueprintIds.isUploadId(ref.id()) || !UploadedBlueprints.get(s).contains(ref.id())) {
				return "objet écrit sans identifiant du dépôt : " + ref;
			}
			if (player.getMainHandItem().getCount() != 1 || !BlueprintItem.isBlank(player.getMainHandItem())) {
				return "un vierge devrait rester en main : " + player.getMainHandItem();
			}
			written[0] = ref.id();
			return null;
		}, 100);
		return written[0];
	}

	/** Étape 3 : l'objet écrit chargé dans un projecteur du monde, puis projeté. */
	private static void loadWrittenItem(ClientGameTestContext context, TestDedicatedServerContext server, UUID written) {
		server.runOnServer(s -> {
			ServerLevel level = s.overworld();
			level.setBlock(PROJECTOR.south(), ModBlocks.BATTERY.defaultBlockState(), Block.UPDATE_ALL);
			TestBatteries.at(level, PROJECTOR.south()).setStored(TestBatteries.at(level, PROJECTOR.south()).capacity());
			level.setBlock(PROJECTOR, facing(ModBlocks.PROJECTOR, Direction.NORTH), Block.UPDATE_ALL);
		});
		server.runCommand("tp @a 0.5 " + FLOOR_Y + " 0.5 0 35");
		context.waitTicks(5);
		clickProjectorWithWritten(context, server);
		check(context, server, s -> {
			BlueprintData plan = projected(s);
			return plan != null && plan.id().equals(written) ? null : "le projecteur ne projette pas le plan de l'objet : " + plan;
		}, 60);
		showProjection(context, server, "plans_serveur_03_projection");
	}

	/**
	 * Étape 4 : écran du projecteur, panneau « Bibliothèque » ouvert à la souris, ligne du plan capturé puis de l'autre plan du PC
	 * choisies à la souris ; chargement direct de ce dernier.
	 */
	private static void projectorPanel(ClientGameTestContext context, TestDedicatedServerContext server, UUID captured) {
		UUID second = context.computeOnClient(minecraft -> {
			ShipBlockStorage storage = new ShipBlockStorage();
			for (int x = 0; x <= 4; x++) {
				for (int z = 0; z <= 4; z++) {
					storage.setBlockState(new BlockPos(x, 0, z), ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
				}
			}
			storage.setBlockState(new BlockPos(2, 0, 2), facing(ModBlocks.PROJECTOR, Direction.NORTH));
			storage.setBlockState(new BlockPos(0, 1, 0), ModBlocks.HEAVY_ARMOR_BLOCK.defaultBlockState());
			storage.setBlockState(new BlockPos(4, 1, 4), ModBlocks.HEAVY_ARMOR_BLOCK.defaultBlockState());
			BlueprintData data = BlueprintData.capture(UUID.randomUUID(), SECOND_NAME, minecraft.player.getUUID(), minecraft.player.getScoreboardName(),
				System.currentTimeMillis(), storage, state -> state.is(ModBlocks.PROJECTOR));
			if (!(ClientBlueprintLibrary.library(minecraft).save(data, true) instanceof BlueprintLibrary.SaveResult.Saved)) {
				throw new AssertionError("second plan non enregistré sur le PC");
			}
			return data.id();
		});
		server.runCommand("tp @a 0.5 " + FLOOR_Y + " 0.5 0 35");
		context.waitTicks(5);
		// Main vide (case 9 de la barre) : le clic droit ouvre l'écran du projecteur.
		context.runOnClient(minecraft -> {
			minecraft.player.getInventory().setSelectedSlot(8);
			minecraft.gameMode.useItemOn(minecraft.player, InteractionHand.MAIN_HAND, projectorHit());
		});
		// État du bloc reçu : l'écran ne répond aux clics qu'ensuite.
		context.waitFor(minecraft -> minecraft.gui.screen() instanceof ProjectorScreen screen && screen.hasState(), 100);
		clickAt(context, minecraft -> {
			ProjectorScreen screen = (ProjectorScreen) minecraft.gui.screen();
			return new double[] {screen.libraryButtonX(), screen.libraryButtonY()};
		});
		context.waitFor(minecraft -> minecraft.gui.screen() instanceof ProjectorScreen screen && screen.libraryOpen()
			&& screen.libraryList().items().stream().anyMatch(entry -> entry.id().equals(second))
			&& screen.libraryList().items().stream().anyMatch(entry -> entry.id().equals(captured)), 100);
		for (UUID chosen : List.of(captured, second)) {
			clickAt(context, minecraft -> rowCenter(((ProjectorScreen) minecraft.gui.screen()).libraryList(), chosen));
			context.waitFor(minecraft -> minecraft.gui.screen() instanceof ProjectorScreen screen && screen.libraryList().selected() != null
				&& screen.libraryList().selected().id().equals(chosen), 20);
		}
		// Un envoi par seconde et par joueur : celui de l'étape 2 est loin, mais la fenêtre est garantie.
		context.waitTicks(20);
		shot(context, "plans_serveur_04_projecteur_bibliotheque");
		context.getInput().pressKey(GLFW.GLFW_KEY_ENTER);
		check(context, server, s -> {
			BlueprintData plan = projected(s);
			if (plan == null || !plan.name().equals(SECOND_NAME)) {
				return "le panneau n'a pas chargé le second plan : " + plan;
			}
			if (plan.id().equals(second) || !BlueprintIds.isUploadId(plan.id())) {
				return "identifiant du plan chargé non dérivé par le serveur : " + plan.id();
			}
			return UploadedBlueprints.get(s).contains(plan.id()) ? "un envoi vers le projecteur ne doit rien ranger au dépôt" : null;
		}, 100);
		context.waitFor(minecraft -> minecraft.gui.screen() instanceof ProjectorScreen screen && !screen.libraryOpen(), 40);
		context.runOnClient(minecraft -> minecraft.player.closeContainer());
		context.waitTicks(5);
	}

	/** Étape 6 : après reconnexion, objet, dépôt et projection intacts ; l'objet recharge son plan. */
	private static void reconnected(ClientGameTestContext context, TestDedicatedServerContext server, UUID written) {
		check(context, server, s -> {
			ServerPlayer player = player(s);
			BlueprintRef ref = writtenRef(player);
			if (ref == null || !ref.id().equals(written)) {
				return "objet écrit perdu à la reconnexion : " + ref;
			}
			if (!UploadedBlueprints.get(s).contains(written)) {
				return "plan retiré du dépôt après la déconnexion de son auteur";
			}
			BlueprintData plan = projected(s);
			return plan != null && plan.name().equals(SECOND_NAME) ? null : "projection perdue : " + plan;
		}, 100);
		server.runCommand("tp @a 0.5 " + FLOOR_Y + " 0.5 0 35");
		context.waitTicks(5);
		clickProjectorWithWritten(context, server);
		check(context, server, s -> {
			BlueprintData plan = projected(s);
			return plan != null && plan.id().equals(written) ? null : "l'objet ne recharge pas son plan après la reconnexion : " + plan;
		}, 60);
		showProjection(context, server, "plans_serveur_06_reconnexion");
	}

	/**
	 * Étape 7 : pire plan valide envoyé du PC vers le vierge. Plus de {@value #C2S_SPLIT_SIZE} octets : Fabric le découpe
	 * ({@code registerLarge}, côté client vers serveur) ; le serveur le reçoit en entier et le joueur reste connecté.
	 */
	private static void nearMaximumUpload(ClientGameTestContext context, TestDedicatedServerContext server) {
		BlueprintData worst = worstPlan();
		int bytes;
		try {
			bytes = BlueprintFiles.encodeTransfer(worst).length;
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
		SpaceCraft.LOGGER.info("[BlueprintTransferTest] pire plan : {} blocs, {} sections, {} octets envoyés", worst.blockCount(),
			worst.sectionCount(), bytes);
		if (bytes <= C2S_SPLIT_SIZE || bytes > BlueprintFiles.TRANSFER_MAX_BYTES) {
			throw new AssertionError("Pire plan de " + bytes + " octets : hors de la plage voulue (découpé, sous la borne)");
		}
		context.runOnClient(minecraft -> {
			if (!(ClientBlueprintLibrary.library(minecraft).save(worst, true) instanceof BlueprintLibrary.SaveResult.Saved)) {
				throw new AssertionError("pire plan non enregistré sur le PC");
			}
			minecraft.player.getInventory().setSelectedSlot(0);
		});
		context.waitTicks(20);
		context.runOnClient(minecraft -> ClientBlueprintLibrary.upload(minecraft, ClientBlueprintLibrary.mainHand(), worst.id()));
		check(context, server, s -> {
			if (s.getPlayerList().getPlayers().isEmpty()) {
				return "joueur déconnecté par l'envoi";
			}
			ItemStack hand = player(s).getMainHandItem();
			BlueprintRef ref = BlueprintItem.ref(hand);
			if (ref == null) {
				return "vierge non écrit : " + hand;
			}
			return ref.blocks() == BlueprintSettings.MAX_BLOCKS.defaultValue() && UploadedBlueprints.get(s).contains(ref.id()) ? null
				: "pire plan reçu incomplet : " + ref;
		}, 200);
		if (!context.computeOnClient(minecraft -> minecraft.getConnection() != null)) {
			throw new AssertionError("Client déconnecté par l'envoi du pire plan");
		}
	}

	/**
	 * Étape 8 : taille des plans réglée par le serveur (le client ne connaît pas le réglage : il garde l'enveloppe). À 6 000 blocs, un
	 * vaisseau de {@value #LARGE_BLOCKS} blocs capturé par le joueur distant arrive sur son PC, puis renvoyé vers un vierge, il est
	 * accepté. Réglage remis à 4 096 : le même envoi est refusé avec la borne du serveur, sans rien consommer, et la copie du PC
	 * reste dans sa bibliothèque. Le réglage est remis à son défaut quoi qu'il arrive.
	 */
	private static void sizeSetByTheServer(ClientGameTestContext context, TestDedicatedServerContext server, Path root) {
		server.runCommand("spacecraft config blueprints.max_blocks 6000");
		try {
			int before = countPlans(root);
			server.runCommand("tp @a 0.5 " + FLOOR_Y + " 0.5 0 0");
			context.runOnClient(minecraft -> minecraft.player.getInventory().setSelectedSlot(0));
			server.runOnServer(s -> {
				ServerPlayer player = player(s);
				player.getInventory().setItem(0, new ItemStack(ModItems.BLUEPRINT, 2));
				ShipBlockStorage storage = new ShipBlockStorage();
				for (BlockPos pos : BlockPos.betweenClosed(0, 0, 0, 19, 9, 24)) {
					storage.setBlockState(pos, ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
				}
				if (storage.blockCount() != LARGE_BLOCKS) {
					throw new AssertionError("vaisseau de " + storage.blockCount() + " blocs");
				}
				ShipEntity ship = ShipEntity.create(s.overworld(), storage, new BlockPos(-10, FLOOR_Y + 1, 3));
				ship.setCustomName(Component.literal(LARGE_NAME));
				ship.setOwner(player.getUUID(), player.getScoreboardName());
				if (!s.overworld().addFreshEntity(ship)) {
					throw new AssertionError("grand vaisseau non ajouté");
				}
			});
			context.waitTicks(10);
			context.runOnClient(minecraft -> minecraft.gameMode.useItem(minecraft.player, InteractionHand.MAIN_HAND));
			context.waitFor(minecraft -> countPlans(root) == before + 1, 200);
			UUID large = context.computeOnClient(minecraft -> ClientBlueprintLibrary.library(minecraft).entries().stream()
				.filter(entry -> entry.info().name().equals(LARGE_NAME)).map(BlueprintIndex.Entry::id).findFirst().orElse(null));
			if (large == null) {
				throw new AssertionError("Grand plan capturé absent de la bibliothèque du PC");
			}
			server.runOnServer(s -> List.copyOf(ShipManager.get(s.overworld()).ships()).forEach(ShipEntity::discard));

			// Réglage à 6 000 : renvoyé vers le vierge, accepté.
			context.waitFor(minecraft -> !minecraft.player.getCooldowns().isOnCooldown(minecraft.player.getMainHandItem()), 60);
			context.waitTicks(25);
			context.runOnClient(minecraft -> ClientBlueprintLibrary.upload(minecraft, ClientBlueprintLibrary.mainHand(), large));
			check(context, server, s -> {
				ServerPlayer player = player(s);
				BlueprintRef ref = null;
				for (ItemStack stack : player.getInventory().getNonEquipmentItems()) {
					BlueprintRef candidate = BlueprintItem.ref(stack);
					if (candidate != null && candidate.name().equals(LARGE_NAME)) {
						ref = candidate;
					}
				}
				if (ref == null) {
					return "grand plan refusé par le serveur réglé à 6 000 blocs : " + SERVER_KEYS;
				}
				if (ref.blocks() != LARGE_BLOCKS || !UploadedBlueprints.get(s).contains(ref.id())) {
					return "grand plan mal rangé : " + ref;
				}
				return player.getMainHandItem().getCount() == 1 && BlueprintItem.isBlank(player.getMainHandItem()) ? null
					: "un vierge devrait rester en main : " + player.getMainHandItem();
			}, 200);

			// Réglage remis à 4 096 : le même envoi est refusé, avec la borne du serveur ; rien consommé, copie du PC gardée.
			server.runCommand("spacecraft config blueprints.max_blocks 4096");
			SERVER_MESSAGES.clear();
			context.waitTicks(25);
			context.runOnClient(minecraft -> ClientBlueprintLibrary.upload(minecraft, ClientBlueprintLibrary.mainHand(), large));
			String refusal = "message.spacecraft.blueprint.upload.too_many_blocks";
			context.waitFor(minecraft -> SERVER_MESSAGES.stream().anyMatch(message -> message.getContents() instanceof TranslatableContents contents
				&& contents.getKey().equals(refusal)), 200);
			Object bound = SERVER_MESSAGES.stream().map(Component::getContents).filter(contents -> contents instanceof TranslatableContents t
				&& t.getKey().equals(refusal)).map(contents -> ((TranslatableContents) contents).getArgs()[0]).findFirst().orElseThrow();
			if (!String.valueOf(bound).equals("4096")) {
				throw new AssertionError("Refus sans la borne du serveur (4096) : " + bound);
			}
			check(context, server, s -> player(s).getMainHandItem().getCount() == 1 && BlueprintItem.isBlank(player(s).getMainHandItem()) ? null
				: "vierge consommé par un refus : " + player(s).getMainHandItem(), 1);
			boolean kept = context.computeOnClient(minecraft -> ClientBlueprintLibrary.library(minecraft).entries().stream()
				.anyMatch(entry -> entry.id().equals(large)));
			if (!kept || countPlans(root) != before + 1) {
				throw new AssertionError("Copie du PC perdue après le refus du serveur");
			}
		} finally {
			server.runCommand("spacecraft config reset blueprints.max_blocks");
		}
	}

	// --- Aides -------------------------------------------------------------------------------------------------

	private static BlockState facing(Block block, Direction direction) {
		return block.defaultBlockState().setValue(SEBlock.FACING, direction);
	}

	private static ServerPlayer player(MinecraftServer server) {
		return server.getPlayerList().getPlayers().getFirst();
	}

	/** Plan du projecteur du monde, ou null (pas de plan, ou chunk pas encore rechargé). */
	private static @Nullable BlueprintData projected(MinecraftServer server) {
		return server.overworld().getBlockEntity(PROJECTOR) instanceof ProjectorBlockEntity projector && projector.isProjecting()
			? projector.plan() : null;
	}

	/** Le plan écrit rangé dans la barre d'inventaire du joueur, ou null. */
	private static @Nullable BlueprintRef writtenRef(ServerPlayer player) {
		for (int slot = 0; slot < 9; slot++) {
			BlueprintRef ref = BlueprintItem.ref(player.getInventory().getItem(slot));
			if (ref != null) {
				return ref;
			}
		}
		return null;
	}

	private static BlockHitResult projectorHit() {
		return new BlockHitResult(Vec3.atCenterOf(PROJECTOR).add(0.0, 0.0, -0.5), Direction.NORTH, PROJECTOR, false);
	}

	/** Clic droit du client sur le projecteur, l'objet écrit sélectionné dans la barre. */
	private static void clickProjectorWithWritten(ClientGameTestContext context, TestDedicatedServerContext server) {
		int slot = server.computeOnServer(s -> {
			ServerPlayer player = player(s);
			for (int i = 0; i < 9; i++) {
				if (BlueprintItem.ref(player.getInventory().getItem(i)) != null) {
					return i;
				}
			}
			throw new AssertionError("objet écrit absent de la barre");
		});
		context.runOnClient(minecraft -> minecraft.player.getInventory().setSelectedSlot(slot));
		context.waitTicks(2);
		context.runOnClient(minecraft -> minecraft.gameMode.useItemOn(minecraft.player, InteractionHand.MAIN_HAND, projectorHit()));
	}

	/** Langue du jeu changée sans recharger les ressources (seulement les traductions) ; les options ne sont pas touchées. */
	private static void setLanguage(Minecraft minecraft, String code) {
		minecraft.getLanguageManager().setSelected(code);
		minecraft.getLanguageManager().onResourceManagerReload(minecraft.getResourceManager());
	}

	/** Clic gauche de la vraie souris au point de l'interface donné (coordonnées mises à l'échelle), calculé sur le fil du client. */
	private static void clickAt(ClientGameTestContext context, Function<Minecraft, double[]> point) {
		double[] window = context.computeOnClient(minecraft -> {
			double[] gui = point.apply(minecraft);
			return new double[] {gui[0] * minecraft.getWindow().getScreenWidth() / minecraft.getWindow().getGuiScaledWidth(),
				gui[1] * minecraft.getWindow().getScreenHeight() / minecraft.getWindow().getGuiScaledHeight()};
		});
		context.getInput().setCursorPos(window[0], window[1]);
		context.waitTick();
		context.getInput().pressMouse(GLFW.GLFW_MOUSE_BUTTON_LEFT);
		context.waitTick();
	}

	/** Centre de la ligne du plan {@code id} dans la liste (liste non défilée), en coordonnées de l'interface. */
	private static double[] rowCenter(RowList<BlueprintIndex.Entry> list, UUID id) {
		List<BlueprintIndex.Entry> items = list.items();
		int row = -1;
		for (int i = 0; i < items.size(); i++) {
			if (items.get(i).id().equals(id)) {
				row = i;
			}
		}
		if (row < 0 || (row + 1) * RowList.ROW > list.height()) {
			throw new AssertionError("ligne du plan " + id + " hors de la liste visible : " + row);
		}
		return new double[] {list.x() + list.width() / 2.0, list.y() + row * RowList.ROW + RowList.ROW / 2.0};
	}

	/**
	 * Clés des messages du chat (y compris ceux des commandes du client, qui ne passent pas par les événements de réception) ;
	 * champ privé de {@link ChatComponent} lu par réflexion.
	 */
	private static List<String> chatKeys(Minecraft minecraft) {
		try {
			Field field = ChatComponent.class.getDeclaredField("allMessages");
			field.setAccessible(true);
			List<String> keys = new ArrayList<>();
			for (Object message : (List<?>) field.get(minecraft.gui.hud.getChat())) {
				collectKeys(((GuiMessage) message).content(), keys);
			}
			return keys;
		} catch (ReflectiveOperationException e) {
			throw new AssertionError("Chat illisible", e);
		}
	}

	/** Capture d'écran sans les notifications de connexion de vanilla (discussion non vérifiable, interactions sociales). */
	private static void shot(ClientGameTestContext context, String name) {
		context.runOnClient(minecraft -> minecraft.gui.toastManager().clear());
		context.waitTick();
		Shots.take(context, name);
	}

	/** Recul face au projecteur, maillage de l'hologramme installé, puis capture. */
	private static void showProjection(ClientGameTestContext context, TestDedicatedServerContext server, String shot) {
		server.runCommand(String.format(Locale.ROOT, "tp @a 3.5 %d -5.5 21 5", FLOOR_Y));
		context.waitFor(minecraft -> ClientProjections.current().stream().anyMatch(p -> p.key().shipId() == ProjectionPayload.WORLD
			&& p.key().projector().equals(PROJECTOR) && p.mesh() != null), 200);
		context.waitTicks(10);
		shot(context, shot);
	}

	/**
	 * Attend qu'une vérification du serveur passe (null) ; échec avec son dernier message après {@code ticks} ticks. La vérification
	 * tourne sur le fil du serveur.
	 */
	private static void check(ClientGameTestContext context, TestDedicatedServerContext server, Function<MinecraftServer, @Nullable String> test,
			int ticks) {
		String problem = null;
		for (int tick = 0; tick < ticks; tick++) {
			problem = server.computeOnServer(test::apply);
			if (problem == null) {
				return;
			}
			context.waitTick();
		}
		throw new AssertionError(problem);
	}

	private static void collectKeys(Component component, List<String> into) {
		if (component.getContents() instanceof TranslatableContents translatable) {
			into.add(translatable.getKey());
		}
		component.getSiblings().forEach(sibling -> collectKeys(sibling, into));
	}

	private static int countPlans(Path folder) {
		if (!Files.isDirectory(folder)) {
			return 0;
		}
		try (Stream<Path> files = Files.list(folder)) {
			return (int) files.filter(file -> Files.isRegularFile(file) && file.getFileName().toString().endsWith(".nbt")).count();
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}

	/** Vide le dossier des plans du PC de ce test (seulement ses fichiers {@code .nbt} et temporaires, pas de sous-dossier). */
	private static void clearPlans(Path folder) {
		if (!Files.isDirectory(folder) || !folder.getFileName().toString().equals(CLIENT_FOLDER)) {
			return;
		}
		try (Stream<Path> files = Files.list(folder)) {
			for (Path file : files.toList()) {
				String name = file.getFileName().toString();
				if (Files.isRegularFile(file) && (name.endsWith(".nbt") || name.endsWith(".tmp"))) {
					Files.delete(file);
				}
			}
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}

	/** Octets d'un petit plan valide, envoyé par le serveur sans que le joueur l'ait demandé. */
	private static byte[] unsolicitedPlan() {
		ShipBlockStorage storage = new ShipBlockStorage();
		storage.setBlockState(BlockPos.ZERO, ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
		try {
			return BlueprintFiles.encodeTransfer(BlueprintData.capture(UUID.randomUUID(), "Plan non demandé", null, "", System.currentTimeMillis(),
				storage, state -> false));
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}

	/**
	 * Pire plan valide aux réglages par défaut, comme {@code BlueprintTransferTest#worstPlan} (mesure de l'étape E1) :
	 * {@link BlueprintSettings#MAX_BLOCKS} blocs d'états tous distincts parmi les plus longs, seize par section sur
	 * {@link BlueprintSettings#MAX_SECTIONS} sections, en positions aléatoires.
	 */
	private static BlueprintData worstPlan() {
		Set<BlockState> distinct = new LinkedHashSet<>();
		for (BlockState state : Block.BLOCK_STATE_REGISTRY) {
			BlockState normalized = BlueprintData.normalize(state);
			if (!normalized.isAir()) {
				distinct.add(normalized);
			}
		}
		List<BlockState> states = new ArrayList<>(distinct);
		states.sort(Comparator.comparingInt((BlockState state) -> NbtUtils.writeBlockState(state).toString().length()).reversed());
		int blocks = BlueprintSettings.MAX_BLOCKS.defaultValue();
		int sections = BlueprintSettings.MAX_SECTIONS.defaultValue();
		int perSection = blocks / sections;
		Random random = new Random(42);
		ShipBlockStorage storage = new ShipBlockStorage();
		int next = 0;
		for (int section = 0; section < sections; section++) {
			int sx = section % 8;
			int sy = (section / 8) % 4;
			int sz = section / 32;
			Set<Integer> cells = new LinkedHashSet<>();
			while (cells.size() < perSection) {
				cells.add(random.nextInt(4096));
			}
			for (int cell : cells) {
				storage.setBlockState(new BlockPos(sx * 16 + (cell & 15), sy * 16 + ((cell >> 4) & 15), sz * 16 + (cell >> 8)), states.get(next++));
			}
		}
		return BlueprintData.capture(UUID.randomUUID(), "Pire plan", null, "", System.currentTimeMillis(), storage, state -> false);
	}
}
