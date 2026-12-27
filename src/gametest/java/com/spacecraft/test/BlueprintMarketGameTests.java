package com.spacecraft.test;

import com.spacecraft.api.BlueprintMarketApi;
import com.spacecraft.blueprint.BlueprintData;
import com.spacecraft.blueprint.BlueprintFiles;
import com.spacecraft.blueprint.BlueprintIds;
import com.spacecraft.blueprint.BlueprintItem;
import com.spacecraft.blueprint.BlueprintLibrary;
import com.spacecraft.blueprint.BlueprintPreviewService;
import com.spacecraft.blueprint.BlueprintRef;
import com.spacecraft.blueprint.BlueprintResolver;
import com.spacecraft.blueprint.BlueprintSettings;
import com.spacecraft.blueprint.ProjectorBlock;
import com.spacecraft.blueprint.ProjectorBlockEntity;
import com.spacecraft.blueprint.ProtectedBlueprints;
import com.spacecraft.blueprint.UploadedBlueprints;
import com.spacecraft.command.BlueprintCommands;
import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.core.TestHooks;
import com.spacecraft.logic.RateLimits;
import com.spacecraft.network.payload.BlueprintPreviewHidePayload;
import com.spacecraft.network.payload.BlueprintPreviewShowPayload;
import com.spacecraft.network.payload.BlueprintSavePayload;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.ModDataComponents;
import com.spacecraft.registry.ModItems;
import com.spacecraft.ship.storage.ShipBlockStorage;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.List;
import java.util.UUID;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.SimpleMenuProvider;
import net.minecraft.world.inventory.ChestMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

/**
 * Plans à l'hôtel des ventes (P9_DESIGN §9.9), API publique {@link BlueprintMarketApi}, partie protection (lot S1) : copie
 * protégée d'un plan envoyé (fichier au dépôt des copies, identifiant v8 dérivé, objet rendu sans toucher l'original), qui survit à
 * la purge des envois du vendeur et se charge dans un projecteur ; idempotence ; refus ({@code NOT_A_BLUEPRINT}, {@code NOT_FOUND},
 * {@code UNUSABLE}, {@code CREATOR_LIMIT}) ; plan de la bibliothèque ; les 4 statuts de {@code check} ; nettoyage
 * ({@code protected prune}) : essai à blanc sans suppression, épinglage, liste d'épinglage qui lève. Les plafonds abaissés le sont
 * le temps d'un appel, dans le même tick (aucun autre test ne les voit). Aperçu 3D (lot S2) : les 6 réponses de
 * {@code showPreview}, {@code hidePreview} et la commande d'essai {@code preview}.
 */
public class BlueprintMarketGameTests {
	private static String suffix() {
		return UUID.randomUUID().toString().substring(0, 6);
	}

	private static MinecraftServer server(GameTestHelper helper) {
		return helper.getLevel().getServer();
	}

	private static CommandSourceStack console(GameTestHelper helper) {
		return server(helper).createCommandSourceStack().withSuppressedOutput();
	}

	/** Plan de {@code blocks} armures en ligne. */
	private static BlueprintData plan(String name, int blocks) {
		return BlueprintData.capture(UUID.randomUUID(), name, UUID.randomUUID(), "Testeur", System.currentTimeMillis(), storageOf(blocks), state -> false);
	}

	private static ShipBlockStorage storageOf(int blocks) {
		ShipBlockStorage storage = new ShipBlockStorage();
		for (int i = 0; i < blocks; i++) {
			storage.setBlockState(new BlockPos(i, 0, 0), TopologyTests.armor());
		}
		return storage;
	}

	private static byte[] bytes(BlueprintData data) {
		try {
			return BlueprintFiles.encodeTransfer(data);
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}

	/** Plan rangé au dépôt des envois au nom de {@code seller}, sous son identifiant dérivé, comme un envoi d'un joueur distant. */
	private static BlueprintData uploaded(GameTestHelper helper, UUID seller, String name, int blocks) {
		BlueprintData source = plan(name + " " + suffix(), blocks);
		BlueprintData data = source.withId(BlueprintIds.uploadId(seller, bytes(source)));
		UploadedBlueprints.StoreResult result = UploadedBlueprints.get(server(helper)).store(seller, data, bytes(data));
		helper.assertTrue(result instanceof UploadedBlueprints.StoreResult.Stored, "plan envoyé rangé : " + result);
		return data;
	}

	/** Objet de plan écrit (pile de {@code count}, nom personnalisé) qui vise {@code data}. */
	private static ItemStack written(BlueprintData data, int count) {
		ItemStack stack = new ItemStack(ModItems.BLUEPRINT, count);
		stack.set(ModDataComponents.BLUEPRINT, new BlueprintRef(data.id(), data.name(), data.blockCount()));
		stack.set(DataComponents.CUSTOM_NAME, Component.literal("Vitrine"));
		return stack;
	}

	private static BlueprintMarketApi.Protection.Done done(GameTestHelper helper, BlueprintMarketApi.Protection protection) {
		if (protection instanceof BlueprintMarketApi.Protection.Done done) {
			return done;
		}
		throw helper.assertionException("protection refusée : " + protection);
	}

	private static void refused(GameTestHelper helper, BlueprintMarketApi.Protection protection, BlueprintMarketApi.Refusal reason, String what) {
		helper.assertValueEqual(protection, new BlueprintMarketApi.Protection.Refused(reason), what);
	}

	private static ProjectorBlockEntity worldProjector(GameTestHelper helper, BlockPos pos) {
		helper.setBlock(pos.south(), ModBlocks.BATTERY);
		BatteryBlockEntity battery = helper.getBlockEntity(pos.south(), BatteryBlockEntity.class);
		battery.setStored(battery.capacity());
		helper.setBlock(pos, ModBlocks.PROJECTOR.defaultBlockState().setValue(SEBlock.FACING, Direction.NORTH));
		return helper.getBlockEntity(pos, ProjectorBlockEntity.class);
	}

	private static void clickProjector(GameTestHelper helper, BlockPos pos, ServerPlayer player) {
		BlockState state = helper.getBlockState(pos);
		((ProjectorBlock) state.getBlock()).useInGrid(ConstructionTests.context(helper, pos), state, helper.absolutePos(pos), player,
			new BlockHitResult(Vec3.atCenterOf(helper.absolutePos(pos)), Direction.SOUTH, helper.absolutePos(pos), false));
	}

	// --- Protection ----------------------------------------------------------------------------------------------

	/**
	 * Plan envoyé par un vendeur, protégé : fichier {@code protected_blueprints/<vendeur>/<copie>.nbt}, copie v8 distincte de la
	 * source, objet d'origine intact, objet rendu identique hormis la référence. Après {@code uploads purge} du vendeur, la source a
	 * disparu mais la copie se résout toujours et un projecteur la charge ; protéger un autre objet de la même source donne encore
	 * cette copie (revue critique de S4).
	 */
	@GameTest(maxTicks = 40)
	public void protectedCopySurvivesTheSellerPurge(GameTestHelper helper) {
		PacketProbe probe = PacketProbe.spawn(helper, GameType.SURVIVAL, new BlockPos(2, 1, 4), "vendeur-" + suffix());
		ServerPlayer seller = probe.player;
		try {
			MinecraftServer server = server(helper);
			BlueprintData source = uploaded(helper, seller.getUUID(), "Croiseur", 3);
			ItemStack original = written(source, 2);
			ItemStack before = original.copy();
			BlueprintMarketApi.Protection.Done done = done(helper, BlueprintMarketApi.protect(server, original, seller.getUUID()));
			UUID copyId = BlueprintIds.protectedId(source.id());
			helper.assertTrue(done.created(), "copie écrite par cet appel");
			helper.assertValueEqual(done.copy().id(), copyId, "identifiant de la copie");
			helper.assertTrue(BlueprintIds.isUploadId(copyId) && !copyId.equals(source.id()), "copie v8, distincte de la source");
			helper.assertValueEqual(done.source(), new BlueprintMarketApi.PlanRef(source.id(), source.name(), source.blockCount()), "source");
			helper.assertValueEqual(done.copy(), new BlueprintMarketApi.PlanRef(copyId, source.name(), source.blockCount()), "copie");
			helper.assertTrue(ItemStack.matches(original, before), "objet reçu jamais modifié");
			ItemStack sold = done.stack();
			helper.assertTrue(sold != original && sold.getCount() == 2 && sold.is(ModItems.BLUEPRINT), "copie de l'objet, même nombre");
			helper.assertValueEqual(BlueprintItem.ref(sold), new BlueprintRef(copyId, source.name(), source.blockCount()), "référence de la copie");
			helper.assertValueEqual(sold.get(DataComponents.CUSTOM_NAME), Component.literal("Vitrine"), "autres composants gardés");
			Path file = ProtectedBlueprints.directory(server).resolve(seller.getUUID().toString()).resolve(copyId + ".nbt");
			helper.assertTrue(Files.isRegularFile(file), "fichier " + file);
			helper.assertTrue(BlueprintMarketApi.isProtected(server, sold) && !BlueprintMarketApi.isProtected(server, original), "isProtected");

			helper.assertValueEqual(BlueprintCommands.uploadsPurge(console(helper), seller.getUUID().toString(), true), 1, "purge du vendeur");
			helper.assertFalse(UploadedBlueprints.get(server).contains(source.id()), "source purgée");
			helper.assertTrue(BlueprintResolver.resolve(server, source.id()).isEmpty(), "source introuvable");
			helper.assertTrue(BlueprintResolver.resolve(server, copyId).isPresent(), "la copie se résout toujours");
			helper.assertValueEqual(BlueprintMarketApi.check(server, sold), BlueprintMarketApi.Check.OK, "check de l'objet vendu");
			helper.assertValueEqual(BlueprintMarketApi.check(server, original), BlueprintMarketApi.Check.NOT_FOUND, "check de l'objet d'origine");
			BlueprintMarketApi.Protection.Done relisted = done(helper, BlueprintMarketApi.protect(server, written(source, 1), seller.getUUID()));
			helper.assertFalse(relisted.created(), "source purgée, copie déjà là : rien d'écrit");
			helper.assertValueEqual(relisted.copy().id(), copyId, "source purgée : même copie");
			helper.assertValueEqual(relisted.source(), new BlueprintMarketApi.PlanRef(source.id(), source.name(), source.blockCount()),
				"source décrite par l'objet");
			helper.assertValueEqual(BlueprintItem.ref(relisted.stack()), new BlueprintRef(copyId, source.name(), source.blockCount()),
				"objet remis en vente : vise la copie");

			BlockPos pos = new BlockPos(2, 1, 2);
			ProjectorBlockEntity projector = worldProjector(helper, pos);
			seller.setItemInHand(InteractionHand.MAIN_HAND, sold.copyWithCount(1));
			clickProjector(helper, pos, seller);
			helper.assertTrue(projector.plan() != null && projector.plan().id().equals(copyId), "projecteur chargé avec la copie : "
				+ (projector.plan() == null ? null : projector.plan().id()));
		} finally {
			probe.remove(helper);
		}
		helper.succeed();
	}

	/**
	 * Idempotence : protéger l'objet rendu (revente par un acheteur) le rend tel quel, source = copie, sans rien écrire ; protéger
	 * de nouveau la même source (autre vendeur) donne la même copie, {@code created} faux, sans fichier chez le second.
	 */
	@GameTest(maxTicks = 20)
	public void protectionIsIdempotent(GameTestHelper helper) {
		MinecraftServer server = server(helper);
		UUID seller = UUID.randomUUID();
		UUID buyer = UUID.randomUUID();
		BlueprintData source = uploaded(helper, seller, "Frégate", 2);
		BlueprintMarketApi.Protection.Done first = done(helper, BlueprintMarketApi.protect(server, written(source, 1), seller));
		int copies = ProtectedBlueprints.store(server).size();
		BlueprintMarketApi.Protection.Done resold = done(helper, BlueprintMarketApi.protect(server, first.stack(), buyer));
		helper.assertFalse(resold.created(), "revente : rien d'écrit");
		helper.assertValueEqual(resold.copy(), first.copy(), "même copie");
		helper.assertValueEqual(resold.source(), first.copy(), "source = copie");
		helper.assertTrue(ItemStack.matches(resold.stack(), first.stack()), "objet rendu tel quel");
		BlueprintMarketApi.Protection.Done again = done(helper, BlueprintMarketApi.protect(server, written(source, 1), buyer));
		helper.assertFalse(again.created(), "même source : created faux");
		helper.assertValueEqual(again.copy().id(), first.copy().id(), "même source, même copie");
		helper.assertValueEqual(ProtectedBlueprints.store(server).size(), copies, "aucune copie de plus");
		helper.assertTrue(ProtectedBlueprints.store(server).entriesOf(buyer).isEmpty(), "rien au nom du second vendeur");
		helper.succeed();
	}

	/**
	 * Refus : objet qui n'est pas un plan, pile vide, plan vierge ({@code NOT_A_BLUEPRINT}) ; identifiant inconnu ({@code NOT_FOUND}) ;
	 * plan plus grand que les réglages ({@code UNUSABLE}) ; plafond du créateur abaissé à 1 ({@code CREATOR_LIMIT}, rien retiré).
	 * Plan de la bibliothèque du serveur : protégé.
	 */
	@GameTest(maxTicks = 20)
	public void refusalsAndLibraryPlans(GameTestHelper helper) {
		MinecraftServer server = server(helper);
		UUID seller = UUID.randomUUID();
		refused(helper, BlueprintMarketApi.protect(server, new ItemStack(Items.STONE), seller), BlueprintMarketApi.Refusal.NOT_A_BLUEPRINT, "pierre");
		refused(helper, BlueprintMarketApi.protect(server, ItemStack.EMPTY, seller), BlueprintMarketApi.Refusal.NOT_A_BLUEPRINT, "pile vide");
		refused(helper, BlueprintMarketApi.protect(server, new ItemStack(ModItems.BLUEPRINT), seller), BlueprintMarketApi.Refusal.NOT_A_BLUEPRINT,
			"plan vierge");
		ItemStack unknown = new ItemStack(ModItems.BLUEPRINT);
		unknown.set(ModDataComponents.BLUEPRINT, new BlueprintRef(UUID.randomUUID(), "Fantôme", 3));
		refused(helper, BlueprintMarketApi.protect(server, unknown, seller), BlueprintMarketApi.Refusal.NOT_FOUND, "identifiant inconnu");

		BlueprintData big = uploaded(helper, seller, "Grand", 3);
		// Réglage abaissé sous le plan : il reste lisible (le dépôt lit dans l'enveloppe, cache vidé ou non), mais inutilisable.
		// Réglage changé et rétabli dans le même appel (fil du serveur) : aucun autre test ne le voit.
		int maxBlocks = BlueprintSettings.MAX_BLOCKS.get();
		BlueprintSettings.MAX_BLOCKS.set(2);
		try {
			refused(helper, BlueprintMarketApi.protect(server, written(big, 1), seller), BlueprintMarketApi.Refusal.UNUSABLE, "plan trop grand");
		} finally {
			BlueprintSettings.MAX_BLOCKS.set(maxBlocks);
		}

		BlueprintData first = uploaded(helper, seller, "Premier", 1);
		BlueprintData second = uploaded(helper, seller, "Second", 1);
		int perCreator = BlueprintSettings.protectedPerCreator;
		BlueprintSettings.protectedPerCreator = 1;
		try {
			done(helper, BlueprintMarketApi.protect(server, written(first, 1), seller));
			refused(helper, BlueprintMarketApi.protect(server, written(second, 1), seller), BlueprintMarketApi.Refusal.CREATOR_LIMIT, "plafond");
			helper.assertTrue(ProtectedBlueprints.store(server).contains(BlueprintIds.protectedId(first.id())), "rien retiré");
			helper.assertFalse(ProtectedBlueprints.store(server).contains(BlueprintIds.protectedId(second.id())), "rien écrit");
		} finally {
			BlueprintSettings.protectedPerCreator = perCreator;
		}

		BlueprintData library = plan("Bibliothèque " + suffix(), 2);
		helper.assertTrue(BlueprintLibrary.get(server).save(library) instanceof BlueprintLibrary.SaveResult.Saved, "plan de la bibliothèque");
		BlueprintMarketApi.Protection.Done done = done(helper, BlueprintMarketApi.protect(server, written(library, 1), seller));
		helper.assertTrue(done.created() && done.copy().id().equals(BlueprintIds.protectedId(library.id())), "copie d'un plan de la bibliothèque");
		helper.assertTrue(BlueprintLibrary.get(server).delete(library.id()), "nettoyage de la bibliothèque");
		helper.assertTrue(BlueprintResolver.resolve(server, done.copy().id()).isPresent(), "copie gardée sans la source");
		helper.succeed();
	}

	/** Les 4 statuts de {@code check}. */
	@GameTest(maxTicks = 20)
	public void checkStatuses(GameTestHelper helper) {
		MinecraftServer server = server(helper);
		// 17 blocs en ligne : deux sections de 16³ (le réglage des sections ne descend pas sous 1).
		BlueprintData data = uploaded(helper, UUID.randomUUID(), "Contrôle", 17);
		helper.assertValueEqual(data.sectionCount(), 2, "sections du plan");
		helper.assertValueEqual(BlueprintMarketApi.check(server, new ItemStack(Items.STONE)), BlueprintMarketApi.Check.NOT_A_BLUEPRINT, "pierre");
		helper.assertValueEqual(BlueprintMarketApi.check(server, new ItemStack(ModItems.BLUEPRINT)), BlueprintMarketApi.Check.NOT_A_BLUEPRINT, "vierge");
		ItemStack unknown = new ItemStack(ModItems.BLUEPRINT);
		unknown.set(ModDataComponents.BLUEPRINT, new BlueprintRef(UUID.randomUUID(), "Fantôme", 3));
		helper.assertValueEqual(BlueprintMarketApi.check(server, unknown), BlueprintMarketApi.Check.NOT_FOUND, "inconnu");
		helper.assertValueEqual(BlueprintMarketApi.check(server, written(data, 1)), BlueprintMarketApi.Check.OK, "trouvé");
		// Réglage changé et rétabli dans le même appel : voir refusalsAndLibraryPlans.
		int maxSections = BlueprintSettings.MAX_SECTIONS.get();
		BlueprintSettings.MAX_SECTIONS.set(1);
		try {
			helper.assertValueEqual(BlueprintMarketApi.check(server, written(data, 1)), BlueprintMarketApi.Check.UNUSABLE, "trop de sections");
		} finally {
			BlueprintSettings.MAX_SECTIONS.set(maxSections);
		}
		helper.assertValueEqual(BlueprintMarketApi.plan(written(data, 1)).orElseThrow(),
			new BlueprintMarketApi.PlanRef(data.id(), data.name(), data.blockCount()), "plan");
		helper.assertTrue(BlueprintMarketApi.plan(new ItemStack(ModItems.BLUEPRINT)).isEmpty() && BlueprintMarketApi.version() >= 1, "plan vide, version");
		helper.succeed();
	}

	/**
	 * Un plan vendu ne part en fichier que chez son auteur (audit de sécurité de la 0.3.0) : {@code download} ne connaît, pour l'acheteur, ni
	 * la copie protégée, ni l'envoi du vendeur, ni le plan du vendeur dans la bibliothèque, par identifiant comme par nom. Le renvoi d'un
	 * plan, qui le signe du nom de l'envoyeur, demande ce fichier. Le vendeur, lui, reçoit le sien.
	 */
	@GameTest(maxTicks = 20)
	public void soldPlansNeverReachTheBuyerAsFiles(GameTestHelper helper) {
		MinecraftServer server = server(helper);
		BlueprintLibrary library = BlueprintLibrary.get(server);
		PacketProbe seller = PacketProbe.spawn(helper, GameType.SURVIVAL, new BlockPos(2, 1, 4), "vend-" + suffix());
		PacketProbe buyer = PacketProbe.spawn(helper, GameType.CREATIVE, new BlockPos(4, 1, 4), "achat-" + suffix());
		TestHooks.setAssumeBlueprintChannel(seller.player.getUUID(), true);
		TestHooks.setAssumeBlueprintChannel(buyer.player.getUUID(), true);
		BlueprintData shelved = BlueprintData.capture(UUID.randomUUID(), "Rayon " + suffix(), seller.player.getUUID(), seller.player.getScoreboardName(),
			System.currentTimeMillis(), storageOf(2), state -> false);
		try {
			helper.assertTrue(library.save(shelved) instanceof BlueprintLibrary.SaveResult.Saved, "plan du vendeur dans la bibliothèque");
			BlueprintData sent = uploaded(helper, seller.player.getUUID(), "Vendu", 3);
			UUID sentCopy = done(helper, BlueprintMarketApi.protect(server, written(sent, 1), seller.player.getUUID())).copy().id();
			UUID shelvedCopy = done(helper, BlueprintMarketApi.protect(server, written(shelved, 1), seller.player.getUUID())).copy().id();
			for (String query : List.of(sent.id().toString(), sentCopy.toString(), sent.name(), shelved.id().toString(), shelvedCopy.toString(),
				shelved.name())) {
				RateLimits.forget(buyer.player);
				helper.assertValueEqual(BlueprintCommands.download(buyer.player.createCommandSourceStack(), library, query), 0, "téléchargement de " + query);
			}
			helper.assertTrue(buyer.payloads(BlueprintSavePayload.class).isEmpty(), "fichier envoyé à l'acheteur");
			helper.assertValueEqual(BlueprintCommands.download(seller.player.createCommandSourceStack(), library, shelved.id().toString()), 1, "son auteur");
			helper.assertValueEqual(seller.payloads(BlueprintSavePayload.class).size(), 1, "fichier envoyé à son auteur");
		} finally {
			library.delete(shelved.id());
			for (PacketProbe probe : List.of(seller, buyer)) {
				TestHooks.setAssumeBlueprintChannel(probe.player.getUUID(), false);
				RateLimits.forget(probe.player);
				probe.remove(helper);
			}
		}
		helper.succeed();
	}

	// --- Nettoyage ----------------------------------------------------------------------------------------------

	/**
	 * {@code protected prune 30} : deux copies datées de 60 jours, l'une épinglée. L'essai à blanc ne supprime rien ; une liste
	 * d'épinglage qui lève arrête tout ; avec {@code confirm}, seule la copie non épinglée part.
	 */
	@GameTest(maxTicks = 20)
	public void pruneKeepsPinnedCopiesAndNeedsConfirm(GameTestHelper helper) {
		MinecraftServer server = server(helper);
		UUID seller = UUID.randomUUID();
		UUID kept = done(helper, BlueprintMarketApi.protect(server, written(uploaded(helper, seller, "Épinglé", 1), 1), seller)).copy().id();
		UUID dropped = done(helper, BlueprintMarketApi.protect(server, written(uploaded(helper, seller, "Oublié", 1), 1), seller)).copy().id();
		UploadedBlueprints store = ProtectedBlueprints.store(server);
		store.saveUses();
		FileTime old = FileTime.fromMillis(System.currentTimeMillis() - 60L * 86_400_000L);
		try {
			for (UUID id : List.of(kept, dropped)) {
				Files.setLastModifiedTime(ProtectedBlueprints.directory(server).resolve(seller.toString()).resolve(id + ".nbt"), old);
			}
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
		helper.assertTrue(BlueprintCommands.protectedRescan(console(helper)) >= 2, "relecture de l'index");
		BlueprintMarketApi.setPinnedSource("spacecraft-test", () -> List.of(kept));
		try {
			helper.assertValueEqual(BlueprintCommands.protectedPrune(console(helper), 30, false), 0, "essai à blanc : rien supprimé");
			helper.assertTrue(store.contains(kept) && store.contains(dropped), "les deux copies restent");
			ProtectedBlueprints.PruneResult preview = ProtectedBlueprints.prune(server, 30, false);
			helper.assertTrue(preview.candidates().stream().anyMatch(entry -> entry.id().equals(dropped))
				&& preview.candidates().stream().noneMatch(entry -> entry.id().equals(kept)), "copie épinglée hors de la liste");

			BlueprintMarketApi.setPinnedSource("spacecraft-test-panne", () -> {
				throw new IllegalStateException("panne simulée");
			});
			helper.assertValueEqual(BlueprintCommands.protectedPrune(console(helper), 30, true), 0, "liste qui lève : rien supprimé");
			helper.assertTrue(store.contains(dropped), "copie gardée");
			BlueprintMarketApi.setPinnedSource("spacecraft-test-panne", null);

			helper.assertTrue(BlueprintCommands.protectedPrune(console(helper), 30, true) >= 1, "suppression confirmée");
			helper.assertFalse(store.contains(dropped), "copie non épinglée supprimée");
			helper.assertFalse(Files.exists(ProtectedBlueprints.directory(server).resolve(seller.toString()).resolve(dropped + ".nbt")), "fichier");
			helper.assertTrue(store.contains(kept), "copie épinglée gardée");
		} finally {
			BlueprintMarketApi.setPinnedSource("spacecraft-test", null);
			BlueprintMarketApi.setPinnedSource("spacecraft-test-panne", null);
		}
		helper.succeed();
	}

	// --- Aperçu 3D (lot S2) -------------------------------------------------------------------------------------

	/** Ouvre au joueur un menu 9 × 6 générique dont la case 13 porte {@code shown} (comme le menu de l'hôtel des ventes). */
	private static SimpleContainer openChest(ServerPlayer player, ItemStack shown) {
		SimpleContainer container = new SimpleContainer(54);
		container.setItem(BlueprintCommands.PREVIEW_SLOT, shown);
		player.openMenu(new SimpleMenuProvider((id, inventory, opener) -> ChestMenu.sixRows(id, inventory, container), Component.literal("HDV")));
		return container;
	}

	/**
	 * Les 6 réponses de {@code showPreview} : {@code NO_MENU} (inventaire seul, case hors du conteneur), {@code NO_CHANNEL} (joueur
	 * fictif sans canal), {@code NOT_A_BLUEPRINT} (case vide), {@code SHOWN} (contenu du plan, puis « introuvable » sans contenu),
	 * {@code RATE_LIMITED} à la 5e demande de la même seconde (rien d'envoyé), « occupé » avec un seau d'un octet ; puis
	 * {@code hidePreview} envoie le retrait du conteneur ouvert. Aucun paquet n'est envoyé pour un refus.
	 */
	@GameTest(maxTicks = 20)
	public void previewStatuses(GameTestHelper helper) {
		PacketProbe probe = PacketProbe.spawn(helper, GameType.SURVIVAL, new BlockPos(1, 1, 1), "apercu-" + suffix());
		ServerPlayer player = probe.player;
		long previewBytes = BlueprintSettings.previewBytes;
		long previewBytesPerTick = BlueprintSettings.previewBytesPerTick;
		try {
			BlueprintData data = uploaded(helper, player.getUUID(), "Aperçu", 3);
			helper.assertValueEqual(BlueprintMarketApi.showPreview(player, 13), BlueprintMarketApi.Preview.NO_MENU, "inventaire seul");
			SimpleContainer container = openChest(player, written(data, 1));
			int containerId = player.containerMenu.containerId;
			helper.assertTrue(player.containerMenu != player.inventoryMenu, "menu ouvert");
			helper.assertValueEqual(BlueprintMarketApi.showPreview(player, 13), BlueprintMarketApi.Preview.NO_CHANNEL, "sans canal");
			helper.assertTrue(probe.payloads(BlueprintPreviewShowPayload.class).isEmpty(), "rien d'envoyé sans canal");

			TestHooks.setAssumeBlueprintChannel(player.getUUID(), true);
			helper.assertValueEqual(BlueprintMarketApi.showPreview(player, player.containerMenu.slots.size()), BlueprintMarketApi.Preview.NO_MENU,
				"case hors du conteneur");
			helper.assertValueEqual(BlueprintMarketApi.showPreview(player, -1), BlueprintMarketApi.Preview.NO_MENU, "case négative");
			helper.assertValueEqual(BlueprintMarketApi.showPreview(player, 0), BlueprintMarketApi.Preview.NOT_A_BLUEPRINT, "case vide");
			helper.assertTrue(probe.payloads(BlueprintPreviewShowPayload.class).isEmpty(), "rien d'envoyé pour un refus");

			helper.assertValueEqual(BlueprintMarketApi.showPreview(player, 13), BlueprintMarketApi.Preview.SHOWN, "plan affiché");
			List<BlueprintPreviewShowPayload> sent = probe.payloads(BlueprintPreviewShowPayload.class);
			helper.assertValueEqual(sent.size(), 1, "un aperçu envoyé");
			BlueprintPreviewShowPayload shown = sent.getFirst();
			helper.assertTrue(shown.status() == BlueprintPreviewShowPayload.Status.OK && shown.contents() != null
				&& shown.contents().id().equals(data.id()) && shown.containerId() == containerId, "contenu du plan pour ce conteneur : " + shown);

			ItemStack unknown = new ItemStack(ModItems.BLUEPRINT);
			unknown.set(ModDataComponents.BLUEPRINT, new BlueprintRef(UUID.randomUUID(), "Fantôme", 5));
			container.setItem(12, unknown);
			helper.assertValueEqual(BlueprintMarketApi.showPreview(player, 12), BlueprintMarketApi.Preview.SHOWN, "plan introuvable");
			BlueprintPreviewShowPayload missing = probe.payloads(BlueprintPreviewShowPayload.class).getLast();
			helper.assertTrue(missing.status() == BlueprintPreviewShowPayload.Status.NOT_FOUND && missing.contents() == null
				&& missing.name().equals("Fantôme") && missing.blocks() == 5, "introuvable, sans contenu : " + missing);

			RateLimits.forget(player);
			probe.reset();
			for (int i = 0; i < BlueprintSettings.previewsPerSecond; i++) {
				helper.assertValueEqual(BlueprintMarketApi.showPreview(player, 13), BlueprintMarketApi.Preview.SHOWN, "demande " + (i + 1));
			}
			helper.assertValueEqual(BlueprintMarketApi.showPreview(player, 13), BlueprintMarketApi.Preview.RATE_LIMITED, "5e demande");
			helper.assertValueEqual(probe.payloads(BlueprintPreviewShowPayload.class).size(), BlueprintSettings.previewsPerSecond,
				"rien d'envoyé pour la 5e");

			RateLimits.forget(player);
			BlueprintPreviewService.forget(player);
			BlueprintSettings.previewBytes = 1;
			BlueprintSettings.previewBytesPerTick = 0;
			probe.reset();
			helper.assertValueEqual(BlueprintMarketApi.showPreview(player, 13), BlueprintMarketApi.Preview.SHOWN, "seau vide");
			BlueprintPreviewShowPayload busy = probe.payloads(BlueprintPreviewShowPayload.class).getFirst();
			helper.assertTrue(busy.status() == BlueprintPreviewShowPayload.Status.BUSY && busy.contents() == null, "occupé : " + busy);

			probe.reset();
			BlueprintMarketApi.hidePreview(player);
			List<BlueprintPreviewHidePayload> hidden = probe.payloads(BlueprintPreviewHidePayload.class);
			helper.assertTrue(hidden.size() == 1 && hidden.getFirst().containerId() == containerId, "retrait du conteneur ouvert : " + hidden);
		} finally {
			BlueprintSettings.previewBytes = previewBytes;
			BlueprintSettings.previewBytesPerTick = previewBytesPerTick;
			TestHooks.setAssumeBlueprintChannel(player.getUUID(), false);
			RateLimits.forget(player);
			BlueprintPreviewService.forget(player);
			player.closeContainer();
			probe.remove(helper);
		}
		helper.succeed();
	}

	/** {@code /spacecraft blueprint preview} : sans plan écrit en main, refus ; avec, menu d'essai ouvert et aperçu envoyé juste après. */
	@GameTest(maxTicks = 20)
	public void previewCommandOpensATestMenu(GameTestHelper helper) {
		PacketProbe probe = PacketProbe.spawn(helper, GameType.SURVIVAL, new BlockPos(1, 1, 1), "commande-" + suffix());
		ServerPlayer player = probe.player;
		TestHooks.setAssumeBlueprintChannel(player.getUUID(), true);
		BlueprintData data = uploaded(helper, player.getUUID(), "Essai", 2);
		CommandSourceStack source = server(helper).createCommandSourceStack().withEntity(player).withPosition(player.position())
			.withSuppressedOutput();
		helper.assertValueEqual(BlueprintCommands.preview(source), 0, "sans plan en main : refus");
		player.setItemInHand(InteractionHand.MAIN_HAND, written(data, 3));
		helper.assertValueEqual(BlueprintCommands.preview(source), 1, "commande acceptée");
		int containerId = player.containerMenu.containerId;
		helper.assertTrue(player.containerMenu != player.inventoryMenu
			&& BlueprintItem.ref(player.containerMenu.getSlot(BlueprintCommands.PREVIEW_SLOT).getItem()) != null, "menu d'essai, plan en case 13");
		helper.assertValueEqual(player.getMainHandItem().getCount(), 3, "objet tenu intact");
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertFalse(probe.payloads(BlueprintPreviewShowPayload.class).isEmpty(), "aperçu envoyé"))
			.thenExecute(() -> {
				BlueprintPreviewShowPayload shown = probe.payloads(BlueprintPreviewShowPayload.class).getFirst();
				helper.assertTrue(shown.containerId() == containerId && shown.status() == BlueprintPreviewShowPayload.Status.OK
					&& shown.planId().equals(data.id()), "aperçu du plan tenu, pour le menu d'essai : " + shown);
				TestHooks.setAssumeBlueprintChannel(player.getUUID(), false);
				RateLimits.forget(player);
				BlueprintPreviewService.forget(player);
				player.closeContainer();
				probe.remove(helper);
			}).thenSucceed();
	}
}
