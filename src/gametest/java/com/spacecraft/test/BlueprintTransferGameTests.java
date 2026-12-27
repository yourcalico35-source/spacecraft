package com.spacecraft.test;

import com.spacecraft.blueprint.BlueprintData;
import com.spacecraft.blueprint.BlueprintFiles;
import com.spacecraft.blueprint.BlueprintIds;
import com.spacecraft.blueprint.BlueprintItem;
import com.spacecraft.blueprint.BlueprintLibrary;
import com.spacecraft.blueprint.BlueprintRef;
import com.spacecraft.blueprint.BlueprintSettings;
import com.spacecraft.blueprint.BlueprintTransfer;
import com.spacecraft.blueprint.ProjectorBlock;
import com.spacecraft.blueprint.ProjectorBlockEntity;
import com.spacecraft.blueprint.ProjectorMenu;
import com.spacecraft.blueprint.UploadedBlueprints;
import com.spacecraft.command.BlueprintCommands;
import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.core.TestHooks;
import com.spacecraft.logic.RateLimits;
import com.spacecraft.network.payload.BlueprintOpenLibraryPayload;
import com.spacecraft.network.payload.BlueprintSavePayload;
import com.spacecraft.network.payload.BlueprintUploadPayload;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.ModDataComponents;
import com.spacecraft.registry.ModItems;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.storage.ShipBlockStorage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.commands.arguments.EntityAnchorArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.UUIDUtil;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NbtOps;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.network.protocol.game.ClientboundSystemChatPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

/**
 * Bibliothèque côté client (2026-12-05, P9_DESIGN §9.7), côté serveur et sans client : joueurs fictifs dont la connexion garde les
 * paquets reçus ({@link PacketProbe}), canal des plans supposé ouvert ({@link TestHooks#setAssumeBlueprintChannel}), paquets
 * entrants simulés par appel direct ({@link BlueprintTransfer#onUpload}). Capture d'un joueur distant envoyée sur son PC (rien sur le
 * serveur, objet vierge) ; clic dans le vide ; plan envoyé vers le plan vierge (identifiant dérivé, même fichier une seule fois,
 * deux joueurs deux plans) puis projeté ; vers l'écran d'un projecteur ; refus (pas de vierge, illisible, format, sections,
 * entités de blocs, débit, envoi en cours, main changée et départ pendant le décodage) sans rien consommer ; quotas du dépôt
 * (retrait annoncé, objet orphelin, copie du projecteur gardée, plafond du monde) ; droits sur le projecteur d'un vaisseau ;
 * {@code download} ; identifiant forgé et objets de l'ancienne bibliothèque. Bornes du décodage (bombe, plan vide, trop de blocs) :
 * {@code BlueprintTransferTest} ; dépôt rouvert et fichier supprimé à la main : {@code UploadedBlueprintsTest}.
 */
public class BlueprintTransferGameTests {
	private static final String NO_GRAVITY = TopologyTests.NO_GRAVITY;
	private static final String PROTECTION = TopologyTests.PROTECTION;
	private static final String QUOTA = "spacecraft-test:blueprint_quota";
	private static final BlueprintUploadPayload.Target MAIN = new BlueprintUploadPayload.Target.Hand(InteractionHand.MAIN_HAND);
	/** « Mod de protection » de test : joueurs à qui {@code UseBlockCallback} refuse l'usage de tout bloc. */
	private static final Set<UUID> DENY_USE = ConcurrentHashMap.newKeySet();

	static {
		UseBlockCallback.EVENT.register((player, level, hand, hit) -> DENY_USE.contains(player.getUUID()) ? InteractionResult.FAIL
			: InteractionResult.PASS);
	}

	// --- Aides -----------------------------------------------------------------------------------------------

	private static String suffix() {
		return UUID.randomUUID().toString().substring(0, 6);
	}

	private static BlockState facing(Block block, Direction direction) {
		return block.defaultBlockState().setValue(SEBlock.FACING, direction);
	}

	/** Plan « ligne » : projecteur (vers le nord) en (0, 0, 0), puis {@code length} armures vers l'est. */
	private static BlueprintData linePlan(String name, int length) {
		ShipBlockStorage storage = new ShipBlockStorage();
		storage.setBlockState(BlockPos.ZERO, facing(ModBlocks.PROJECTOR, Direction.NORTH));
		for (int i = 0; i < length; i++) {
			storage.setBlockState(new BlockPos(i + 1, 0, 0), TopologyTests.armor());
		}
		return BlueprintData.capture(UUID.randomUUID(), name, UUID.randomUUID(), "Testeur", System.currentTimeMillis(), storage,
			state -> state.is(ModBlocks.PROJECTOR));
	}

	private static byte[] bytes(BlueprintData data) {
		try {
			return BlueprintFiles.encodeTransfer(data);
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}

	private static byte[] compress(CompoundTag tag) {
		try {
			ByteArrayOutputStream out = new ByteArrayOutputStream();
			NbtIo.writeCompressed(tag, out);
			return out.toByteArray();
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}

	/** NBT du plan, modifié : version, sections, entités de blocs (fichiers forgés). */
	private static CompoundTag tagOf(BlueprintData data) {
		try {
			return BlueprintFiles.encode(data);
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}

	/** Joueur distant (pas l'hôte) dont le client connaît les paquets des plans. */
	private static PacketProbe remote(GameTestHelper helper, String name, BlockPos feet) {
		PacketProbe probe = PacketProbe.spawn(helper, GameType.SURVIVAL, feet, name + "-" + suffix());
		TestHooks.setAssumeBlueprintChannel(probe.player.getUUID(), true);
		return probe;
	}

	private static void remove(GameTestHelper helper, PacketProbe probe) {
		TestHooks.setAssumeBlueprintChannel(probe.player.getUUID(), false);
		TestHooks.setBlueprintHost(probe.player.getUUID(), false);
		RateLimits.forget(probe.player);
		if (helper.getLevel().getServer().getPlayerList().getPlayer(probe.player.getUUID()) == probe.player) {
			probe.remove(helper);
		}
	}

	private static CompletableFuture<BlueprintTransfer.Outcome> upload(ServerPlayer player, BlueprintUploadPayload.Target target, byte[] bytes) {
		return BlueprintTransfer.onUpload(player, new BlueprintUploadPayload(target, bytes));
	}

	/** Le joueur a reçu un message (chat ou barre d'action) portant cette clé, à n'importe quelle profondeur. */
	private static boolean said(PacketProbe probe, String key) {
		return probe.received().stream().anyMatch(r -> r.packet() instanceof ClientboundSystemChatPacket chat && hasKey(chat.content(), key));
	}

	private static boolean hasKey(Component component, String key) {
		if (component.getContents() instanceof TranslatableContents translatable) {
			if (translatable.getKey().equals(key)) {
				return true;
			}
			for (Object argument : translatable.getArgs()) {
				if (argument instanceof Component child && hasKey(child, key)) {
					return true;
				}
			}
		}
		return component.getSiblings().stream().anyMatch(child -> hasKey(child, key));
	}

	/** Le plan écrit rangé dans l'inventaire du joueur (hors main), ou null. */
	private static BlueprintRef writtenInInventory(ServerPlayer player) {
		for (ItemStack stack : player.getInventory().getNonEquipmentItems()) {
			if (stack != player.getMainHandItem() && stack.has(ModDataComponents.BLUEPRINT)) {
				return BlueprintItem.ref(stack);
			}
		}
		return null;
	}

	private static ProjectorBlockEntity worldProjector(GameTestHelper helper, BlockPos pos) {
		helper.setBlock(pos.south(), ModBlocks.BATTERY);
		BatteryBlockEntity battery = helper.getBlockEntity(pos.south(), BatteryBlockEntity.class);
		battery.setStored(battery.capacity());
		helper.setBlock(pos, facing(ModBlocks.PROJECTOR, Direction.NORTH));
		return helper.getBlockEntity(pos, ProjectorBlockEntity.class);
	}

	/** Clic droit sur le projecteur du monde en {@code pos} avec l'objet tenu en main principale. */
	private static void clickProjector(GameTestHelper helper, BlockPos pos, ServerPlayer player) {
		BlockState state = helper.getBlockState(pos);
		((ProjectorBlock) state.getBlock()).useInGrid(ConstructionTests.context(helper, pos), state, helper.absolutePos(pos), player,
			new BlockHitResult(Vec3.atCenterOf(helper.absolutePos(pos)), Direction.SOUTH, helper.absolutePos(pos), false));
	}

	/** Envois en attente d'un test, remplis au fil de la séquence. */
	private static List<CompletableFuture<BlueprintTransfer.Outcome>> pending(int count) {
		return new ArrayList<>(Collections.nCopies(count, null));
	}

	private static UploadedBlueprints repository(GameTestHelper helper) {
		return UploadedBlueprints.get(helper.getLevel().getServer());
	}

	// --- Capture et clic dans le vide ----------------------------------------------------------------------------

	/**
	 * Capture d'un joueur distant : le plan part dans un paquet {@code BlueprintSavePayload} (raison CAPTURE) qui redonne le vaisseau ;
	 * rien n'est écrit sur le serveur (ni bibliothèque, ni dépôt), les deux plans vierges restent vierges en main. Client sans le
	 * paquet : rien ne part, le joueur l'apprend.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 40)
	public void remoteCaptureGoesToThePc(GameTestHelper helper) {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, new BlockPos(0, 0, 0), new BlockPos(0, 2, 2), TopologyTests.armor());
		storage.setBlockState(new BlockPos(0, 1, 2), facing(ModBlocks.PROJECTOR, Direction.WEST));
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(4, 1, 1));
		helper.runAfterDelay(2, () -> {
			PacketProbe probe = remote(helper, "capture", new BlockPos(2, 1, 2));
			ServerPlayer player = probe.player;
			try {
				player.lookAt(EntityAnchorArgument.Anchor.EYES, ship.getTransform().toWorld(Vec3.atCenterOf(new BlockPos(0, 1, 1))));
				ItemStack blanks = new ItemStack(ModItems.BLUEPRINT, 2);
				player.setItemInHand(InteractionHand.MAIN_HAND, blanks);
				InteractionResult result = blanks.getItem().use(helper.getLevel(), player, InteractionHand.MAIN_HAND);
				helper.assertTrue(result.consumesAction(), "capture : " + result);
				List<BlueprintSavePayload> saves = probe.payloads(BlueprintSavePayload.class);
				helper.assertValueEqual(saves.size(), 1, "un plan envoyé au client");
				helper.assertValueEqual(saves.getFirst().reason(), BlueprintSavePayload.Reason.CAPTURE, "raison");
				BlueprintData received;
				try {
					received = BlueprintFiles.decodeTransfer(saves.getFirst().bytes()).data();
				} catch (BlueprintFiles.PlanFileException e) {
					throw helper.assertionException("plan reçu illisible : " + e.getMessage());
				}
				helper.assertValueEqual(received.blockCount(), storage.blockCount(), "blocs du plan reçu");
				helper.assertValueEqual(received.author(), player.getUUID(), "auteur");
				helper.assertTrue(said(probe, "message.spacecraft.blueprint.captured_remote"), "annonce de la capture");
				BlueprintLibrary library = BlueprintLibrary.get(helper.getLevel().getServer());
				helper.assertTrue(library.info(received.id()).isEmpty() && library.file(received.id()).isEmpty(), "rien dans la bibliothèque du serveur");
				helper.assertFalse(repository(helper).contains(received.id()), "rien dans le dépôt");
				helper.assertValueEqual(player.getMainHandItem().getCount(), 2, "deux plans vierges en main");
				helper.assertTrue(BlueprintItem.isBlank(player.getMainHandItem()) && writtenInInventory(player) == null, "objet resté vierge (D2)");

				TestHooks.setAssumeBlueprintChannel(player.getUUID(), false);
				probe.reset();
				blanks.getItem().use(helper.getLevel(), player, InteractionHand.MAIN_HAND);
				helper.assertTrue(probe.payloads(BlueprintSavePayload.class).isEmpty(), "client sans le paquet : rien n'est envoyé");
				helper.assertTrue(said(probe, "message.spacecraft.blueprint.no_client_mod"), "le joueur l'apprend");
			} finally {
				remove(helper, probe);
				ship.discard();
			}
			helper.succeed();
		});
	}

	/** Plan vierge cliqué dans le vide : écran « Bibliothèque » pour un joueur distant ; l'hôte garde « Visez un vaisseau ». */
	@GameTest(maxTicks = 20)
	public void clickInTheAirOpensTheLibrary(GameTestHelper helper) {
		PacketProbe probe = remote(helper, "vide", new BlockPos(1, 1, 1));
		ServerPlayer player = probe.player;
		try {
			player.setXRot(-90.0F);
			ItemStack blank = new ItemStack(ModItems.BLUEPRINT);
			player.setItemInHand(InteractionHand.MAIN_HAND, blank);
			helper.assertTrue(blank.getItem().use(helper.getLevel(), player, InteractionHand.MAIN_HAND).consumesAction(), "clic accepté");
			List<BlueprintOpenLibraryPayload> opened = probe.payloads(BlueprintOpenLibraryPayload.class);
			helper.assertTrue(opened.size() == 1 && opened.getFirst().hand() == InteractionHand.MAIN_HAND, "écran demandé au client : " + opened);

			TestHooks.setBlueprintHost(player.getUUID(), true);
			probe.reset();
			helper.assertFalse(blank.getItem().use(helper.getLevel(), player, InteractionHand.MAIN_HAND).consumesAction(), "hôte : refus");
			helper.assertTrue(probe.payloads(BlueprintOpenLibraryPayload.class).isEmpty(), "hôte : pas d'écran");
			helper.assertTrue(said(probe, "message.spacecraft.blueprint.no_ship"), "hôte : « Visez un vaisseau »");
		} finally {
			remove(helper, probe);
		}
		helper.succeed();
	}

	// --- Envoi vers le plan vierge ---------------------------------------------------------------------------------

	/**
	 * Plan envoyé vers le plan vierge (pile de 2) : un objet écrit avec l'identifiant dérivé par le serveur (jamais celui du fichier),
	 * fichier {@code <joueur>/<id>.nbt} au dépôt, un vierge reste en main ; le même fichier renvoyé ne fait qu'un plan ; un autre
	 * joueur obtient un autre plan ; l'objet chargé dans un projecteur alimenté y projette le plan.
	 */
	@GameTest(maxTicks = 100)
	public void uploadWritesTheBlankThenProjects(GameTestHelper helper) {
		PacketProbe probe = remote(helper, "envoi", new BlockPos(1, 1, 4));
		PacketProbe other = remote(helper, "autre", new BlockPos(3, 1, 4));
		ServerPlayer player = probe.player;
		BlueprintData plan = linePlan("Envoyé " + suffix(), 2);
		byte[] bytes = bytes(plan);
		UUID expected = BlueprintIds.uploadId(player.getUUID(), bytes);
		BlockPos pos = new BlockPos(2, 1, 2);
		ProjectorBlockEntity projector = worldProjector(helper, pos);
		player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModItems.BLUEPRINT, 2));
		CompletableFuture<BlueprintTransfer.Outcome> first = upload(player, MAIN, bytes);
		List<CompletableFuture<BlueprintTransfer.Outcome>> again = pending(2);
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(first.isDone(), "envoi traité"))
			.thenExecute(() -> {
				helper.assertValueEqual(first.join(), BlueprintTransfer.Outcome.WRITTEN, "issue");
				helper.assertTrue(BlueprintIds.isUploadId(expected) && !expected.equals(plan.id()), "identifiant dérivé, pas celui du fichier");
				BlueprintRef ref = writtenInInventory(player);
				helper.assertTrue(ref != null && ref.id().equals(expected), "objet écrit : " + ref);
				helper.assertValueEqual(ref.blocks(), plan.blockCount(), "blocs de la référence");
				helper.assertTrue(player.getMainHandItem().getCount() == 1 && BlueprintItem.isBlank(player.getMainHandItem()), "un vierge reste en main");
				helper.assertTrue(repository(helper).contains(expected), "rangé au dépôt");
				Path file = repository(helper).root().resolve(player.getUUID().toString()).resolve(expected + ".nbt");
				helper.assertTrue(Files.isRegularFile(file), "fichier " + file);
				helper.assertTrue(said(probe, "message.spacecraft.blueprint.uploaded"), "annonce");
				RateLimits.forget(player);
				again.set(0, upload(player, MAIN, bytes));
				other.player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModItems.BLUEPRINT));
				again.set(1, upload(other.player, MAIN, bytes));
			})
			.thenWaitUntil(() -> helper.assertTrue(again.get(0).isDone() && again.get(1).isDone(), "envois traités"))
			.thenExecute(() -> {
				helper.assertValueEqual(again.get(0).join(), BlueprintTransfer.Outcome.WRITTEN, "même fichier renvoyé");
				helper.assertValueEqual(repository(helper).entriesOf(player.getUUID()).size(), 1, "un seul plan au dépôt pour ce joueur");
				try (Stream<Path> files = Files.list(repository(helper).root().resolve(player.getUUID().toString()))) {
					helper.assertValueEqual(files.count(), 1L, "un seul fichier, aucun temporaire");
				} catch (IOException e) {
					throw new UncheckedIOException(e);
				}
				helper.assertValueEqual(again.get(1).join(), BlueprintTransfer.Outcome.WRITTEN, "autre joueur");
				BlueprintRef theirs = BlueprintItem.ref(other.player.getMainHandItem());
				helper.assertTrue(theirs != null && !theirs.id().equals(expected) && repository(helper).contains(theirs.id()), "autre joueur, autre plan");

				ItemStack written = new ItemStack(ModItems.BLUEPRINT);
				written.set(ModDataComponents.BLUEPRINT, new BlueprintRef(expected, plan.name(), plan.blockCount()));
				player.setItemInHand(InteractionHand.MAIN_HAND, written);
				probe.reset();
				clickProjector(helper, pos, player);
				helper.assertTrue(projector.plan() != null && projector.plan().id().equals(expected), "projecteur chargé depuis le dépôt");
				helper.assertTrue(said(probe, "message.spacecraft.blueprint.loaded"), "annonce du chargement");
			})
			.thenIdle(5)
			.thenExecute(() -> {
				helper.assertTrue(projector.isProjecting(), "projette");
				remove(helper, probe);
				remove(helper, other);
			})
			.thenSucceed();
	}

	/**
	 * Envoi vers l'écran ouvert d'un projecteur (D1-B) : chargé sans passer par un objet ni par le dépôt ; un autre numéro de menu,
	 * l'écran fermé avant l'envoi ou pendant le décodage : refus, le plan chargé reste.
	 */
	@GameTest(maxTicks = 80)
	public void uploadLoadsTheOpenProjector(GameTestHelper helper) {
		PacketProbe probe = remote(helper, "projo", new BlockPos(2, 1, 4));
		ServerPlayer player = probe.player;
		BlockPos pos = new BlockPos(2, 1, 2);
		ProjectorBlockEntity projector = worldProjector(helper, pos);
		player.openMenu(projector);
		helper.assertTrue(player.containerMenu instanceof ProjectorMenu, "écran du projecteur ouvert");
		int containerId = player.containerMenu.containerId;
		byte[] bytes = bytes(linePlan("Projeté " + suffix(), 3));
		UUID expected = BlueprintIds.uploadId(player.getUUID(), bytes);
		CompletableFuture<BlueprintTransfer.Outcome> wrong = upload(player, new BlueprintUploadPayload.Target.Projector(containerId + 1), bytes);
		helper.assertTrue(wrong.isDone() && wrong.join() == BlueprintTransfer.Outcome.NO_PROJECTOR, "autre menu : refus immédiat");
		CompletableFuture<BlueprintTransfer.Outcome> loaded = upload(player, new BlueprintUploadPayload.Target.Projector(containerId), bytes);
		List<CompletableFuture<BlueprintTransfer.Outcome>> closedDuring = pending(1);
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(loaded.isDone(), "envoi traité"))
			.thenExecute(() -> {
				helper.assertValueEqual(loaded.join(), BlueprintTransfer.Outcome.LOADED, "issue");
				helper.assertTrue(projector.plan() != null && projector.plan().id().equals(expected), "plan chargé, identifiant dérivé");
				helper.assertFalse(repository(helper).contains(expected), "rien au dépôt pour un projecteur");
				player.closeContainer();
				RateLimits.forget(player);
				CompletableFuture<BlueprintTransfer.Outcome> closed = upload(player, new BlueprintUploadPayload.Target.Projector(containerId), bytes);
				helper.assertTrue(closed.isDone() && closed.join() == BlueprintTransfer.Outcome.NO_PROJECTOR, "écran fermé : refus");
				player.openMenu(projector);
				RateLimits.forget(player);
				closedDuring.set(0, upload(player, new BlueprintUploadPayload.Target.Projector(player.containerMenu.containerId),
					bytes(linePlan("Autre " + suffix(), 1))));
				player.closeContainer();
			})
			.thenWaitUntil(() -> helper.assertTrue(closedDuring.get(0).isDone(), "envoi traité"))
			.thenExecute(() -> {
				helper.assertValueEqual(closedDuring.get(0).join(), BlueprintTransfer.Outcome.NO_PROJECTOR, "écran fermé pendant le décodage");
				helper.assertTrue(projector.plan().id().equals(expected), "le plan chargé reste");
				remove(helper, probe);
			})
			.thenSucceed();
	}

	// --- Refus ---------------------------------------------------------------------------------------------------

	/**
	 * Refus sans rien consommer : pas de plan vierge, NBT illisible, format inconnu, trop de sections, entités de blocs, géométries
	 * forgées (ancre à l'autre bout du monde, boîte de 2²⁵ blocs de côté) ; décodages du serveur occupés ; débit d'un
	 * envoi par seconde ; un seul envoi en cours ; main changée pendant le décodage ; joueur parti pendant le décodage (rien de
	 * gardé).
	 */
	@GameTest(maxTicks = 120)
	public void refusalsKeepTheBlank(GameTestHelper helper) {
		PacketProbe probe = remote(helper, "refus", new BlockPos(1, 1, 1));
		PacketProbe leaving = remote(helper, "parti", new BlockPos(3, 1, 1));
		ServerPlayer player = probe.player;
		BlueprintData plan = linePlan("Refus " + suffix(), 2);
		CompletableFuture<BlueprintTransfer.Outcome> noBlank = upload(player, MAIN, bytes(plan));
		helper.assertTrue(noBlank.isDone() && noBlank.join() == BlueprintTransfer.Outcome.NO_BLANK, "pas de vierge : refus immédiat");
		helper.assertTrue(said(probe, "message.spacecraft.blueprint.upload.no_blank"), "message");
		player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModItems.BLUEPRINT, 2));

		byte[] garbage = new byte[2048];
		new Random(5).nextBytes(garbage);
		CompoundTag newer = tagOf(plan);
		newer.putInt("version", 99);
		CompoundTag spread = tagOf(plan);
		CompoundTag spreadBlocks = spread.getCompoundOrEmpty("blocks").copy();
		ListTag sections = new ListTag();
		for (int i = 0; i <= BlueprintSettings.MAX_SECTIONS.get(); i++) {
			sections.add(new CompoundTag());
		}
		spreadBlocks.put("sections", sections);
		spread.put("blocks", spreadBlocks);
		CompoundTag entities = tagOf(plan);
		CompoundTag entityBlocks = entities.getCompoundOrEmpty("blocks").copy();
		entityBlocks.put("block_entities", new ListTag());
		entities.put("blocks", entityBlocks);
		// Géométries forgées (S1) : (a) ancre à −2 147 483 647 en x et z ; (b) blocs aux coins d'une boîte de 2²⁵ × 16 384 × 2²⁵.
		CompoundTag farAnchor = tagOf(plan);
		farAnchor.putIntArray("anchor", new int[] {-2_147_483_647, 0, -2_147_483_647});
		ShipBlockStorage corners = new ShipBlockStorage();
		corners.setBlockState(BlockPos.ZERO, TopologyTests.armor());
		corners.setBlockState(new BlockPos((1 << 25) - 1, 16_383, (1 << 25) - 1), TopologyTests.armor());
		CompoundTag huge = tagOf(plan);
		huge.put("blocks", ShipBlockStorage.CODEC.encodeStart(NbtOps.INSTANCE, corners).getOrThrow());
		huge.putIntArray("anchor", new int[] {0, -1, 0});
		List<byte[]> forged = List.of(garbage, compress(newer), compress(spread), compress(entities), compress(farAnchor), compress(huge));
		List<BlueprintTransfer.Outcome> expected = List.of(BlueprintTransfer.Outcome.CORRUPT, BlueprintTransfer.Outcome.UNKNOWN_VERSION,
			BlueprintTransfer.Outcome.TOO_SPREAD, BlueprintTransfer.Outcome.CORRUPT, BlueprintTransfer.Outcome.BAD_GEOMETRY,
			BlueprintTransfer.Outcome.BAD_GEOMETRY);
		List<CompletableFuture<BlueprintTransfer.Outcome>> refused = pending(forged.size());
		List<CompletableFuture<BlueprintTransfer.Outcome>> steps = pending(3);
		var sequence = helper.startSequence();
		for (int i = 0; i < forged.size(); i++) {
			int index = i;
			sequence.thenExecute(() -> {
				RateLimits.forget(player);
				refused.set(index, upload(player, MAIN, forged.get(index)));
			}).thenWaitUntil(() -> helper.assertTrue(refused.get(index).isDone(), "envoi " + index + " traité"))
				.thenExecute(() -> helper.assertValueEqual(refused.get(index).join(), expected.get(index), "fichier forgé " + index));
		}
		sequence.thenExecute(() -> {
			helper.assertTrue(player.getMainHandItem().getCount() == 2 && writtenInInventory(player) == null, "aucun vierge consommé");
			helper.assertTrue(said(probe, "message.spacecraft.blueprint.upload.unknown_version"), "message du format");
			helper.assertTrue(said(probe, "message.spacecraft.blueprint.upload.bad_geometry"), "message de la géométrie");
			// Décodages du serveur tous occupés : refus immédiat, rien en cours.
			int decodes = BlueprintSettings.concurrentUploadDecodes;
			BlueprintSettings.concurrentUploadDecodes = 0;
			try {
				RateLimits.forget(player);
				CompletableFuture<BlueprintTransfer.Outcome> saturated = upload(player, MAIN, bytes(plan));
				helper.assertTrue(saturated.isDone() && saturated.join() == BlueprintTransfer.Outcome.SERVER_BUSY, "serveur occupé : " + saturated);
				helper.assertFalse(BlueprintTransfer.isPending(player.getUUID()), "rien en cours après le refus");
			} finally {
				BlueprintSettings.concurrentUploadDecodes = decodes;
			}
			// Débit, puis envoi en cours.
			RateLimits.forget(player);
			steps.set(0, upload(player, MAIN, bytes(plan)));
			CompletableFuture<BlueprintTransfer.Outcome> fast = upload(player, MAIN, bytes(plan));
			helper.assertTrue(fast.isDone() && fast.join() == BlueprintTransfer.Outcome.RATE_LIMITED, "débit : " + fast);
			RateLimits.forget(player);
			CompletableFuture<BlueprintTransfer.Outcome> busy = upload(player, MAIN, bytes(plan));
			helper.assertTrue(busy.isDone() && busy.join() == BlueprintTransfer.Outcome.BUSY, "envoi en cours : " + busy);
		}).thenWaitUntil(() -> helper.assertTrue(steps.get(0).isDone(), "envoi traité")).thenExecute(() -> {
			helper.assertValueEqual(steps.get(0).join(), BlueprintTransfer.Outcome.WRITTEN, "premier envoi");
			// Main changée pendant le décodage.
			RateLimits.forget(player);
			byte[] changed = bytes(linePlan("Main " + suffix(), 1));
			steps.set(1, upload(player, MAIN, changed));
			player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.PAPER));
			// Joueur parti pendant le décodage : vraie déconnexion (événement DISCONNECT), qui oublie son envoi en cours.
			leaving.player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModItems.BLUEPRINT, 2));
			byte[] gone = bytes(linePlan("Parti " + suffix(), 1));
			steps.set(2, upload(leaving.player, MAIN, gone));
			helper.assertTrue(BlueprintTransfer.isPending(leaving.player.getUUID()), "envoi du partant en cours");
			leaving.player.connection.disconnect(Component.literal("test"));
			helper.assertFalse(BlueprintTransfer.isPending(leaving.player.getUUID()), "envoi en cours oublié à la déconnexion");
			// Paquet traité après la déconnexion : ignoré, rien en cours.
			RateLimits.forget(leaving.player);
			CompletableFuture<BlueprintTransfer.Outcome> late = upload(leaving.player, MAIN, gone);
			helper.assertTrue(late.isDone() && late.join() == BlueprintTransfer.Outcome.CANCELLED, "paquet après le départ : " + late);
			helper.assertFalse(BlueprintTransfer.isPending(leaving.player.getUUID()), "toujours rien en cours");
			helper.assertFalse(repository(helper).contains(BlueprintIds.uploadId(player.getUUID(), changed)), "pas encore rangé");
		}).thenWaitUntil(() -> helper.assertTrue(steps.get(1).isDone() && steps.get(2).isDone(), "envois traités")).thenExecute(() -> {
			helper.assertValueEqual(steps.get(1).join(), BlueprintTransfer.Outcome.NO_BLANK, "main changée");
			helper.assertValueEqual(steps.get(2).join(), BlueprintTransfer.Outcome.CANCELLED, "joueur parti");
			helper.assertTrue(repository(helper).entriesOf(leaving.player.getUUID()).isEmpty(), "rien de gardé du joueur parti");
			helper.assertValueEqual(repository(helper).entriesOf(player.getUUID()).size(), 1, "seul le premier envoi est rangé");
			remove(helper, probe);
			remove(helper, leaving);
		}).thenSucceed();
	}

	// --- Quotas du dépôt (lot seul : réglages abaissés) -------------------------------------------------------------

	/**
	 * Quota du joueur abaissé à 2 : le troisième envoi retire son plan le moins récemment utilisé et le joueur l'apprend par son nom ;
	 * l'objet de ce plan donne « n'est plus sur le serveur, renvoyez-le », l'hôte garde « introuvable » ; la copie déjà chargée dans un
	 * projecteur reste. Plafond du monde atteint : refus sans rien retirer, vierge gardé ; si les plans du dépôt ne servent plus, ils
	 * laissent leur place, et le joueur lit cette raison pour les siens, pas celle de son quota.
	 */
	@GameTest(environment = QUOTA, maxTicks = 120)
	public void repositoryQuotasWarnAndRefuse(GameTestHelper helper) {
		BlueprintSettings.uploadsPerPlayer = 2;
		PacketProbe probe = remote(helper, "quota", new BlockPos(2, 1, 4));
		PacketProbe late = remote(helper, "plein", new BlockPos(4, 1, 4));
		ServerPlayer player = probe.player;
		BlockPos pos = new BlockPos(2, 1, 2);
		ProjectorBlockEntity projector = worldProjector(helper, pos);
		List<BlueprintData> plans = List.of(linePlan("Ancien " + suffix(), 1), linePlan("Moyen " + suffix(), 2), linePlan("Récent " + suffix(), 3));
		UUID oldest = BlueprintIds.uploadId(player.getUUID(), bytes(plans.getFirst()));
		player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModItems.BLUEPRINT, 4));
		List<CompletableFuture<BlueprintTransfer.Outcome>> sent = pending(5);
		var sequence = helper.startSequence();
		for (int i = 0; i < plans.size(); i++) {
			int index = i;
			sequence.thenExecute(() -> {
				RateLimits.forget(player);
				sent.set(index, upload(player, MAIN, bytes(plans.get(index))));
			}).thenWaitUntil(() -> helper.assertTrue(sent.get(index).isDone(), "envoi " + index + " traité")).thenExecute(() -> {
				helper.assertValueEqual(sent.get(index).join(), BlueprintTransfer.Outcome.WRITTEN, "envoi " + index);
				if (index == 0) {
					// Copie chargée dans un projecteur avant le retrait (le chargement le sert : les deux suivants sont plus récents).
					ItemStack written = new ItemStack(ModItems.BLUEPRINT);
					written.set(ModDataComponents.BLUEPRINT, new BlueprintRef(oldest, plans.getFirst().name(), plans.getFirst().blockCount()));
					ItemStack held = player.getMainHandItem();
					player.setItemInHand(InteractionHand.MAIN_HAND, written);
					clickProjector(helper, pos, player);
					player.setItemInHand(InteractionHand.MAIN_HAND, held);
					helper.assertTrue(projector.plan() != null && projector.plan().id().equals(oldest), "copie chargée");
				}
			});
		}
		sequence.thenExecute(() -> {
			List<PacketProbe.Received> purged = probe.chatMessages("message.spacecraft.blueprint.upload.purged");
			helper.assertTrue(purged.size() == 1 && ((ClientboundSystemChatPacket) purged.getFirst().packet()).content().getContents()
				instanceof TranslatableContents translatable && plans.getFirst().name().equals(translatable.getArgs()[0]),
				"retrait annoncé dans le chat, avec le nom du plan : " + purged);
			helper.assertFalse(repository(helper).contains(oldest), "le moins récemment utilisé est retiré");
			helper.assertValueEqual(repository(helper).entriesOf(player.getUUID()).size(), 2, "quota du joueur");
			helper.assertTrue(projector.plan() != null && projector.plan().id().equals(oldest), "la copie du projecteur reste");

			ItemStack orphan = new ItemStack(ModItems.BLUEPRINT);
			orphan.set(ModDataComponents.BLUEPRINT, new BlueprintRef(oldest, plans.getFirst().name(), plans.getFirst().blockCount()));
			player.setItemInHand(InteractionHand.MAIN_HAND, orphan);
			probe.reset();
			clickProjector(helper, pos, player);
			helper.assertTrue(said(probe, "message.spacecraft.blueprint.not_found_remote"), "objet orphelin : indice pour le joueur distant");
			TestHooks.setBlueprintHost(player.getUUID(), true);
			probe.reset();
			clickProjector(helper, pos, player);
			helper.assertTrue(said(probe, "message.spacecraft.blueprint.not_found"), "hôte : message d'avant");
			TestHooks.setBlueprintHost(player.getUUID(), false);

			// Plafond du monde : refus, rien retiré à personne.
			BlueprintSettings.uploadsPerWorld = repository(helper).size();
			late.player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModItems.BLUEPRINT));
			sent.set(3, upload(late.player, MAIN, bytes(linePlan("Trop " + suffix(), 1))));
		}).thenWaitUntil(() -> helper.assertTrue(sent.get(3).isDone(), "envoi traité")).thenExecute(() -> {
			helper.assertValueEqual(sent.get(3).join(), BlueprintTransfer.Outcome.WORLD_FULL, "plafond du monde");
			helper.assertValueEqual(repository(helper).size(), BlueprintSettings.uploadsPerWorld, "rien retiré");
			helper.assertTrue(BlueprintItem.isBlank(late.player.getMainHandItem()), "vierge gardé");
			helper.assertTrue(said(late, "message.spacecraft.blueprint.upload.world_full"), "message");

			// Même plafond, plans devenus « inutilisés » : tous partent, dont les deux du joueur, qui n'est pas à son quota.
			BlueprintSettings.uploadIdleDays = 0;
			BlueprintSettings.uploadsPerPlayer = 3;
			BlueprintSettings.uploadsPerWorld = 1;
			RateLimits.forget(player);
			probe.reset();
			player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModItems.BLUEPRINT));
			sent.set(4, upload(player, MAIN, bytes(linePlan("Dernier " + suffix(), 1))));
		}).thenWaitUntil(() -> helper.assertTrue(sent.get(4).isDone(), "dernier envoi traité")).thenExecute(() -> {
			helper.assertValueEqual(sent.get(4).join(), BlueprintTransfer.Outcome.WRITTEN, "envoi à la place des plans inutilisés");
			List<Object> names = probe.chatMessages("message.spacecraft.blueprint.upload.purged_idle").stream()
				.map(received -> ((TranslatableContents) ((ClientboundSystemChatPacket) received.packet()).content().getContents()).getArgs()[0]).toList();
			helper.assertValueEqual(names, List.<Object>of(plans.get(1).name(), plans.get(2).name()), "plans inutilisés annoncés");
			helper.assertTrue(probe.chatMessages("message.spacecraft.blueprint.upload.purged").isEmpty(), "raison du quota donnée à tort");
			remove(helper, probe);
			remove(helper, late);
		}).thenSucceed();
	}

	// --- Droits et commandes ----------------------------------------------------------------------------------------

	/**
	 * Droits sur le projecteur. Vaisseau d'autrui (protection active) : l'écran ne tient pas pour un joueur hors équipage (accès
	 * revu par le menu), son envoi trouve l'écran fermé (NO_PROJECTOR) ; le propriétaire charge le plan. Projecteur du monde dont un
	 * mod de protection refuse l'usage à ce joueur ({@code UseBlockCallback}) : l'écran tient, mais le droit de régler
	 * ({@code LogicPermissions#mayConfigure}) manque : DENIED, rien de chargé.
	 */
	@GameTest(environment = PROTECTION, maxTicks = 60)
	public void projectorUploadChecksRights(GameTestHelper helper) {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, new BlockPos(0, 0, 0), new BlockPos(3, 0, 1), TopologyTests.armor());
		storage.setBlockState(new BlockPos(0, 1, 0), ModBlocks.BATTERY.defaultBlockState());
		storage.setBlockState(new BlockPos(1, 1, 0), facing(ModBlocks.PROJECTOR, Direction.NORTH));
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(2, 2, 2));
		BatteryBlockEntity battery = TopologyTests.hosted(helper, ship, new BlockPos(0, 1, 0), BatteryBlockEntity.class);
		battery.setStored(battery.capacity());
		ProjectorBlockEntity projector = TopologyTests.hosted(helper, ship, new BlockPos(1, 1, 0), ProjectorBlockEntity.class);
		PacketProbe stranger = remote(helper, "etranger", new BlockPos(1, 1, 1));
		PacketProbe owner = remote(helper, "proprio", new BlockPos(1, 1, 1));
		PacketProbe refused = remote(helper, "refuse", new BlockPos(5, 1, 4));
		ship.setOwner(owner.player.getUUID(), owner.player.getScoreboardName());
		byte[] bytes = bytes(linePlan("Bord " + suffix(), 2));
		stranger.player.openMenu(projector);
		CompletableFuture<BlueprintTransfer.Outcome> closed = upload(stranger.player,
			new BlueprintUploadPayload.Target.Projector(stranger.player.containerMenu.containerId), bytes);
		owner.player.openMenu(projector);
		CompletableFuture<BlueprintTransfer.Outcome> allowed = upload(owner.player,
			new BlueprintUploadPayload.Target.Projector(owner.player.containerMenu.containerId), bytes);
		// Projecteur du monde sans propriétaire : l'écran tient pour tous ; le « mod de protection » refuse ce joueur.
		ProjectorBlockEntity world = worldProjector(helper, new BlockPos(5, 1, 2));
		DENY_USE.add(refused.player.getUUID());
		refused.player.openMenu(world);
		boolean opened = refused.player.containerMenu instanceof ProjectorMenu menu && menu.stillValid(refused.player);
		CompletableFuture<BlueprintTransfer.Outcome> denied = upload(refused.player,
			new BlueprintUploadPayload.Target.Projector(refused.player.containerMenu.containerId), bytes);
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(closed.isDone() && allowed.isDone() && denied.isDone(), "envois traités"))
			.thenExecute(() -> {
				helper.assertValueEqual(closed.join(), BlueprintTransfer.Outcome.NO_PROJECTOR, "hors équipage : l'écran ne tient pas");
				helper.assertValueEqual(allowed.join(), BlueprintTransfer.Outcome.LOADED, "propriétaire");
				helper.assertTrue(projector.plan() != null && projector.plan().id().equals(BlueprintIds.uploadId(owner.player.getUUID(), bytes)),
					"plan du propriétaire chargé");
				// Écran ouvert et valable, mais pas le droit de régler (LogicPermissions.mayConfigure) : DENIED, et rien d'autre.
				helper.assertTrue(opened, "l'écran du projecteur du monde tenait");
				helper.assertValueEqual(denied.join(), BlueprintTransfer.Outcome.DENIED, "mod de protection");
				helper.assertTrue(said(refused, "message.spacecraft.blueprint.upload.denied"), "refus annoncé");
				helper.assertTrue(world.plan() == null, "rien de chargé");
			})
			.thenExecute(() -> {
				DENY_USE.remove(refused.player.getUUID());
				remove(helper, stranger);
				remove(helper, owner);
				remove(helper, refused);
				ship.discard();
			})
			.thenSucceed();
	}

	/**
	 * {@code /spacecraft blueprint download} (D6) : un plan de l'ancienne bibliothèque du serveur part sur le PC du joueur distant
	 * (même plan, raison DOWNLOAD) ; une seconde demande dans la seconde est refusée ; l'hôte, dont le dossier est déjà le bon, est
	 * refusé.
	 */
	@GameTest(maxTicks = 20)
	public void downloadSendsAServerPlan(GameTestHelper helper) {
		BlueprintLibrary library = BlueprintLibrary.get(helper.getLevel().getServer());
		BlueprintData data = BlueprintData.capture(UUID.randomUUID(), "Serveur " + suffix(), null, "", System.currentTimeMillis(),
			linePlanStorage(), state -> false);
		helper.assertTrue(library.save(data) instanceof BlueprintLibrary.SaveResult.Saved, "plan de la bibliothèque du serveur");
		PacketProbe probe = remote(helper, "dl", new BlockPos(1, 1, 1));
		ServerPlayer player = probe.player;
		try {
			helper.assertValueEqual(BlueprintCommands.download(player.createCommandSourceStack(), library, data.id().toString()), 1, "envoyé");
			List<BlueprintSavePayload> saves = probe.payloads(BlueprintSavePayload.class);
			helper.assertTrue(saves.size() == 1 && saves.getFirst().reason() == BlueprintSavePayload.Reason.DOWNLOAD, "paquet DOWNLOAD : " + saves);
			try {
				helper.assertValueEqual(BlueprintFiles.decodeTransfer(saves.getFirst().bytes()).data().id(), data.id(), "même plan");
			} catch (BlueprintFiles.PlanFileException e) {
				throw helper.assertionException("plan illisible : " + e.getMessage());
			}
			helper.assertTrue(said(probe, "command.spacecraft.blueprint.download.sent"), "annonce");
			helper.assertValueEqual(BlueprintCommands.download(player.createCommandSourceStack(), library, data.id().toString()), 0, "débit");
			TestHooks.setBlueprintHost(player.getUUID(), true);
			probe.reset();
			helper.assertValueEqual(BlueprintCommands.download(player.createCommandSourceStack(), library, data.id().toString()), 0, "hôte refusé");
			helper.assertTrue(said(probe, "command.spacecraft.blueprint.download.host"), "message à l'hôte");
			helper.assertTrue(probe.payloads(BlueprintSavePayload.class).isEmpty(), "rien envoyé à l'hôte");
		} finally {
			remove(helper, probe);
			library.delete(data.id());
		}
		helper.succeed();
	}

	/**
	 * Compatibilité et identité : l'objet d'un plan de l'ancienne bibliothèque du serveur charge toujours pour un joueur distant ; un
	 * fichier envoyé qui porte l'identifiant de ce plan (forgé) en reçoit un autre, et ni la bibliothèque ni le projecteur déjà
	 * chargé ne voient leur plan remplacé.
	 */
	@GameTest(maxTicks = 40)
	public void forgedIdLeavesServerPlansAlone(GameTestHelper helper) {
		BlueprintLibrary library = BlueprintLibrary.get(helper.getLevel().getServer());
		BlueprintData data = BlueprintData.capture(UUID.randomUUID(), "Ancien " + suffix(), null, "", System.currentTimeMillis(),
			linePlanStorage(), state -> false);
		helper.assertTrue(library.save(data) instanceof BlueprintLibrary.SaveResult.Saved, "plan de la bibliothèque du serveur");
		PacketProbe probe = remote(helper, "forge", new BlockPos(2, 1, 4));
		ServerPlayer player = probe.player;
		BlockPos pos = new BlockPos(2, 1, 2);
		ProjectorBlockEntity projector = worldProjector(helper, pos);
		ItemStack old = new ItemStack(ModItems.BLUEPRINT);
		old.set(ModDataComponents.BLUEPRINT, new BlueprintRef(data.id(), data.name(), data.blockCount()));
		player.setItemInHand(InteractionHand.MAIN_HAND, old);
		clickProjector(helper, pos, player);
		helper.assertTrue(projector.plan() != null && projector.plan().sameAs(data), "objet de l'ancienne bibliothèque chargé");
		BlueprintData loaded = projector.plan();
		player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModItems.BLUEPRINT));
		CompletableFuture<BlueprintTransfer.Outcome> forged = upload(player, MAIN, bytes(linePlan("Forgé " + suffix(), 4).withId(data.id())));
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(forged.isDone(), "envoi traité"))
			.thenExecute(() -> {
				helper.assertValueEqual(forged.join(), BlueprintTransfer.Outcome.WRITTEN, "issue");
				BlueprintRef ref = BlueprintItem.ref(player.getMainHandItem());
				helper.assertTrue(ref != null && !ref.id().equals(data.id()), "identifiant forgé ignoré : " + ref);
				helper.assertTrue(library.load(data.id()).map(plan -> plan.sameAs(data)).orElse(false), "plan de la bibliothèque intact");
				helper.assertTrue(projector.plan() == loaded, "plan du projecteur intact");
				remove(helper, probe);
				library.delete(data.id());
			})
			.thenSucceed();
	}

	/**
	 * Auteur d'un plan envoyé (audit de sécurité de la 0.3.0) : l'envoyeur, connu du serveur, quoi que dise le fichier ; nom et auteur sans
	 * mise en forme ni saut de ligne. Vers un objet (dépôt relu sur le disque) comme vers un projecteur.
	 */
	@GameTest(maxTicks = 60)
	public void uploadIsSignedByTheSender(GameTestHelper helper) {
		PacketProbe probe = remote(helper, "signe", new BlockPos(2, 1, 4));
		ServerPlayer player = probe.player;
		UUID claimed = UUID.randomUUID();
		String name = "Signé " + suffix();
		CompoundTag forged = tagOf(linePlan(name, 2));
		forged.putString("name", "§l" + name + "\n\u2028");
		forged.putString("author_name", "§4Administrateur\n");
		forged.store("author", UUIDUtil.CODEC, claimed);
		byte[] bytes = compress(forged);
		UUID expected = BlueprintIds.uploadId(player.getUUID(), bytes);
		ProjectorBlockEntity projector = worldProjector(helper, new BlockPos(2, 1, 2));
		player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModItems.BLUEPRINT));
		CompletableFuture<BlueprintTransfer.Outcome> stored = upload(player, MAIN, bytes);
		List<CompletableFuture<BlueprintTransfer.Outcome>> loaded = pending(1);
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(stored.isDone(), "envoi traité"))
			.thenExecute(() -> {
				helper.assertValueEqual(stored.join(), BlueprintTransfer.Outcome.WRITTEN, "issue");
				repository(helper).clearCache();
				BlueprintData plan = repository(helper).load(expected).orElseThrow(() -> helper.assertionException("plan absent du dépôt"));
				helper.assertValueEqual(plan.author(), player.getUUID(), "auteur au dépôt");
				helper.assertValueEqual(plan.authorName(), player.getScoreboardName(), "nom de l'auteur au dépôt");
				helper.assertValueEqual(plan.name(), "l" + name, "nom du plan sans mise en forme");
				BlueprintRef ref = BlueprintItem.ref(player.getMainHandItem());
				helper.assertTrue(ref != null && ref.name().equals("l" + name), "nom écrit sur l'objet : " + ref);
				player.openMenu(projector);
				RateLimits.forget(player);
				loaded.set(0, upload(player, new BlueprintUploadPayload.Target.Projector(player.containerMenu.containerId), bytes));
			})
			.thenWaitUntil(() -> helper.assertTrue(loaded.get(0) != null && loaded.get(0).isDone(), "envoi traité"))
			.thenExecute(() -> {
				helper.assertValueEqual(loaded.get(0).join(), BlueprintTransfer.Outcome.LOADED, "projecteur");
				helper.assertTrue(projector.plan() != null && player.getUUID().equals(projector.plan().author())
					&& projector.plan().authorName().equals(player.getScoreboardName()), "auteur dans le projecteur");
				remove(helper, probe);
			})
			.thenSucceed();
	}

	private static ShipBlockStorage linePlanStorage() {
		ShipBlockStorage storage = new ShipBlockStorage();
		storage.setBlockState(BlockPos.ZERO, TopologyTests.armor());
		storage.setBlockState(new BlockPos(1, 0, 0), TopologyTests.armor());
		return storage;
	}
}
