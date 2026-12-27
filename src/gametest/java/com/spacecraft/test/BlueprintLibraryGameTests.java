package com.spacecraft.test;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.ParseResults;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.suggestion.Suggestion;
import com.mojang.brigadier.suggestion.Suggestions;
import com.spacecraft.SpaceCraft;
import com.spacecraft.blueprint.BlueprintCapture;
import com.spacecraft.blueprint.BlueprintData;
import com.spacecraft.blueprint.BlueprintFileNames;
import com.spacecraft.blueprint.BlueprintFiles;
import com.spacecraft.blueprint.BlueprintItem;
import com.spacecraft.blueprint.BlueprintLibrary;
import com.spacecraft.blueprint.BlueprintMigration;
import com.spacecraft.blueprint.BlueprintRef;
import com.spacecraft.blueprint.BlueprintResolver;
import com.spacecraft.blueprint.BlueprintSettings;
import com.spacecraft.blueprint.ProjectorBlock;
import com.spacecraft.blueprint.ProjectorBlockEntity;
import com.spacecraft.command.BlueprintCommands;
import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.core.TestHooks;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.ModDataComponents;
import com.spacecraft.registry.ModItems;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.storage.ShipBlockStorage;
import io.netty.buffer.Unpooled;
import io.netty.handler.codec.DecoderException;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.commands.CommandSource;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.PlainTextContents;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.permissions.LevelBasedPermissionSet;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Bibliothèque globale des plans (2026-10-29) : dossier commun à tous les mondes, un fichier au nom lisible par plan. Capture →
 * fichier au nom du plan, doublon de nom ; {@code /blueprint list} (ses plans, plans partagés, tout pour un opérateur) ;
 * {@code /blueprint load} (plan vierge exigé, un seul consommé d'une pile, plan d'autrui refusé, plan sans auteur accepté) ;
 * {@code delete} confirmé et ses droits ; fichiers ajoutés, renommés, supprimés à la main ; fichiers corrompus, trop gros, en
 * double, à blocs inconnus ; noms malveillants ; migration de l'ancienne bibliothèque du monde ; plan chargé par commande puis
 * projeté ; coût du parcours du dossier.
 *
 * <p>Les tests qui comptent ou listent travaillent sur une bibliothèque ouverte dans un dossier isolé
 * ({@code blueprints-test/isolated/…}) ; les autres sur celle du serveur, dans le dossier de test ({@link SpaceCraftTestMod}),
 * jamais dans le vrai dossier du jeu.
 */
public class BlueprintLibraryGameTests {
	private static final String NO_GRAVITY = TopologyTests.NO_GRAVITY;

	// --- Aides -----------------------------------------------------------------------------------------------

	private static String suffix() {
		return UUID.randomUUID().toString().substring(0, 6);
	}

	/** Dossier isolé propre à un test, sous le dossier des plans de test (vidé à chaque lancement). */
	private static Path isolatedFolder(String name) throws IOException {
		Path folder = BlueprintLibrary.root().resolve("isolated").resolve(name + "-" + suffix());
		Files.createDirectories(folder);
		return folder;
	}

	/** Supprime un dossier isolé de test (seulement sous {@code blueprints-test/isolated}). */
	private static void deleteFolder(Path folder) {
		Path isolated = BlueprintLibrary.root().resolve("isolated");
		if (!folder.toAbsolutePath().normalize().startsWith(isolated) || !Files.isDirectory(folder)) {
			return;
		}
		try (Stream<Path> paths = Files.walk(folder)) {
			for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
				Files.deleteIfExists(path);
			}
		} catch (IOException e) {
			SpaceCraft.LOGGER.warn("Test : dossier {} impossible à supprimer", folder, e);
		}
	}

	private static BlueprintLibrary open(GameTestHelper helper, Path folder) {
		return BlueprintLibrary.open(folder, helper.getLevel().getServer());
	}

	private static BlockState armor() {
		return TopologyTests.armor();
	}

	/** Plan de {@code blocks} blocs d'armure (rangées de 16, couches de 256). */
	private static BlueprintData plan(String name, @Nullable UUID author, String authorName, int blocks) {
		ShipBlockStorage storage = new ShipBlockStorage();
		for (int i = 0; i < blocks; i++) {
			storage.setBlockState(new BlockPos(i % 16, i / 256, (i / 16) % 16), armor());
		}
		return BlueprintData.capture(UUID.randomUUID(), name, author, authorName, System.currentTimeMillis(), storage, state -> false);
	}

	private static BlueprintData plan(String name, @Nullable UUID author) {
		return plan(name, author, author == null ? "" : "Testeur", 3);
	}

	private static String save(GameTestHelper helper, BlueprintLibrary library, BlueprintData data) {
		BlueprintLibrary.SaveResult result = library.save(data);
		if (!(result instanceof BlueprintLibrary.SaveResult.Saved saved)) {
			throw helper.assertionException("plan « " + data.name() + " » non enregistré : " + result);
		}
		return saved.fileName();
	}

	/** Écrit un plan dans un fichier comme le ferait un joueur qui le dépose à la main (sans passer par la bibliothèque). */
	private static void writeByHand(CompoundTag tag, Path file) throws IOException {
		try (OutputStream out = Files.newOutputStream(file)) {
			NbtIo.writeCompressed(tag, out);
		}
	}

	private static ServerPlayer player(GameTestHelper helper, String prefix, int x) {
		return ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(x, 1, 1), prefix + "-" + suffix());
	}

	/** Messages reçus par une source de commande. */
	private static final class Recorder implements CommandSource {
		final List<Component> lines = new CopyOnWriteArrayList<>();

		@Override
		public void sendSystemMessage(Component message) {
			lines.add(message);
		}

		@Override
		public boolean acceptsSuccess() {
			return true;
		}

		@Override
		public boolean acceptsFailure() {
			return true;
		}

		@Override
		public boolean shouldInformAdmins() {
			return false;
		}

		void clear() {
			lines.clear();
		}

		/** Un message porte cette clé de traduction (à n'importe quelle profondeur). */
		boolean hasKey(String key) {
			return lines.stream().anyMatch(line -> hasKey(line, key));
		}

		/** Un message contient ce texte (textes littéraux et arguments, à n'importe quelle profondeur). */
		boolean mentions(String text) {
			return lines.stream().anyMatch(line -> flatten(line).contains(text));
		}

		@Override
		public String toString() {
			return lines.stream().map(Recorder::flatten).collect(Collectors.joining(" | "));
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

		static String flatten(Component component) {
			StringBuilder out = new StringBuilder();
			flatten(component, out);
			return out.toString();
		}

		private static void flatten(Component component, StringBuilder out) {
			if (component.getContents() instanceof PlainTextContents plain) {
				out.append(plain.text());
			} else if (component.getContents() instanceof TranslatableContents translatable) {
				out.append('{').append(translatable.getKey());
				for (Object argument : translatable.getArgs()) {
					out.append(' ');
					if (argument instanceof Component child) {
						flatten(child, out);
					} else {
						out.append(argument);
					}
				}
				out.append('}');
			}
			for (Component sibling : component.getSiblings()) {
				flatten(sibling, out);
			}
		}
	}

	private static CommandSourceStack source(ServerPlayer player, Recorder recorder) {
		return player.createCommandSourceStack().withSource(recorder);
	}

	private static CommandSourceStack operator(ServerPlayer player, Recorder recorder) {
		return source(player, recorder).withPermission(LevelBasedPermissionSet.GAMEMASTER);
	}

	private static @Nullable BlueprintRef writtenInInventory(ServerPlayer player) {
		for (ItemStack stack : player.getInventory().getNonEquipmentItems()) {
			BlueprintRef ref = BlueprintItem.ref(stack);
			if (ref != null && stack != player.getMainHandItem()) {
				return ref;
			}
		}
		return null;
	}

	// --- Capture → fichier au nom lisible -----------------------------------------------------------------------

	/**
	 * Capture d'un vaisseau à soi : le fichier porte le nom du plan ({@code Chasseur ….nbt}), le message le rappelle ; une
	 * seconde capture sous le même nom donne {@code Chasseur … (2).nbt} ; les deux plans se relisent, identifiants distincts.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 40)
	public void captureWritesReadableFile(GameTestHelper helper) {
		ShipBlockStorage storage = new ShipBlockStorage();
		storage.setBlockState(BlockPos.ZERO, armor());
		storage.setBlockState(new BlockPos(1, 0, 0), armor());
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(3, 1, 3));
		ServerPlayer player = player(helper, "capt", 1);
		ship.setOwner(player.getUUID(), player.getScoreboardName());
		BlueprintLibrary library = BlueprintLibrary.get(helper.getLevel().getServer());
		String name = "Chasseur " + suffix();
		List<UUID> saved = new ArrayList<>();
		try {
			BlueprintCapture.Result first = BlueprintCapture.capture(player, ship, name);
			helper.assertTrue(first.success(), "capture : " + first.message().getString());
			saved.add(first.saved().id());
			BlueprintCapture.Result second = BlueprintCapture.capture(player, ship, name);
			helper.assertTrue(second.success(), "seconde capture : " + second.message().getString());
			saved.add(second.saved().id());
			helper.assertValueEqual(first.fileName(), name + ".nbt", "nom du fichier");
			helper.assertValueEqual(second.fileName(), name + " (2).nbt", "doublon de nom");
			helper.assertTrue(Files.isRegularFile(library.directory().resolve(first.fileName())), "premier fichier");
			helper.assertTrue(Files.isRegularFile(library.directory().resolve(second.fileName())), "second fichier");
			helper.assertTrue(first.message().getContents() instanceof TranslatableContents contents
				&& contents.getKey().equals("message.spacecraft.blueprint.captured_file") && contents.getArgs().length == 3
				&& first.fileName().equals(String.valueOf(contents.getArgs()[2])), "message avec le nom du fichier : " + first.message());
			helper.assertTrue(!first.saved().id().equals(second.saved().id()), "identifiants distincts");
			library.clearCache();
			helper.assertValueEqual(library.load(second.saved().id()).orElseThrow().blockCount(), 2, "plan relu du fichier");
			helper.assertTrue(library.directory().startsWith(BlueprintLibrary.root()), "dossier de test, jamais celui du jeu");
		} finally {
			saved.forEach(library::delete);
			ConstructionTests.remove(helper, player);
			ship.discard();
		}
		helper.succeed();
	}

	// --- /blueprint list ----------------------------------------------------------------------------------------

	/**
	 * {@code /blueprint list} (relecture asynchrone, puis réponse), règles du solo : un joueur voit ses plans et les plans partagés
	 * (sans auteur, ou d'un auteur jamais venu sur le serveur), pas ceux d'un autre joueur connu ; un opérateur voit tout. Lignes
	 * cliquables ({@code /blueprint load}), pages de {@value BlueprintCommands#PAGE_SIZE}.
	 */
	@GameTest(maxTicks = 200)
	public void listShowsOwnSharedAndAll(GameTestHelper helper) throws IOException {
		Path folder = isolatedFolder("list");
		BlueprintLibrary library = BlueprintLibrary.open(folder, helper.getLevel().getServer(), false);
		ServerPlayer owner = player(helper, "own", 1);
		ServerPlayer other = player(helper, "oth", 3);
		save(helper, library, plan("Mien", owner.getUUID()));
		save(helper, library, plan("Autre", other.getUUID()));
		save(helper, library, plan("Partagé", null));
		save(helper, library, plan("Étranger", UUID.randomUUID()));
		Recorder own = new Recorder();
		Recorder op = new Recorder();
		helper.assertValueEqual(BlueprintCommands.list(source(owner, own), library, 1), 1, "liste demandée");
		BlueprintCommands.list(operator(owner, op), library, 1);
		helper.startSequence()
			.thenWaitUntil(() -> {
				helper.assertTrue(own.hasKey("command.spacecraft.blueprint.list.header"), "liste du joueur reçue : " + own);
				helper.assertTrue(op.hasKey("command.spacecraft.blueprint.list.header"), "liste de l'opérateur reçue : " + op);
			})
			.thenExecute(() -> {
				helper.assertTrue(own.mentions("Mien") && own.mentions("Partagé") && own.mentions("Étranger"), "plans visibles : " + own);
				helper.assertFalse(own.mentions("Autre"), "plan d'un autre joueur caché : " + own);
				helper.assertTrue(own.mentions("{command.spacecraft.blueprint.list.header 3 1 1}"), "trois plans, une page : " + own);
				helper.assertTrue(op.mentions("Mien") && op.mentions("Autre") && op.mentions("Partagé") && op.mentions("Étranger"),
					"l'opérateur voit tout : " + op);
				boolean clickable = own.lines.stream().anyMatch(line -> line.getStyle().getClickEvent()
					instanceof net.minecraft.network.chat.ClickEvent.SuggestCommand suggest && suggest.command().equals("/spacecraft blueprint load Mien"));
				// Joueur distant (pas l'hôte) : /blueprint est la commande de son client, le clic passe par l'alias du serveur.
				helper.assertTrue(clickable, "ligne cliquable « /spacecraft blueprint load Mien »");
				helper.assertTrue(own.mentions("{command.spacecraft.blueprint.list.hint /spacecraft blueprint load}"), "indice par l'alias : " + own);
				// L'hôte (D9) : la racine /blueprint du serveur est la sienne, les lignes et l'indice la proposent.
				TestHooks.setBlueprintHost(owner.getUUID(), true);
				Recorder host = new Recorder();
				BlueprintCommands.sendList(source(owner, host), library, 1);
				TestHooks.setBlueprintHost(owner.getUUID(), false);
				helper.assertTrue(host.lines.stream().anyMatch(line -> line.getStyle().getClickEvent()
					instanceof net.minecraft.network.chat.ClickEvent.SuggestCommand suggest && suggest.command().equals("/blueprint load Mien")),
					"hôte : ligne cliquable « /blueprint load Mien » : " + host);
				helper.assertTrue(host.mentions("{command.spacecraft.blueprint.list.hint /blueprint load}"), "hôte : indice par /blueprint : " + host);
				// Pagination : 10 plans à soi → 2 pages ; page 3 refusée.
				for (int i = 0; i < 9; i++) {
					save(helper, library, plan("Série " + i, owner.getUUID()));
				}
				own.clear();
				BlueprintCommands.sendList(source(owner, own), library, 2);
				helper.assertTrue(own.mentions("{command.spacecraft.blueprint.list.header 12 2 2}"), "page 2 sur 2 : " + own);
				helper.assertTrue(own.hasKey("command.spacecraft.blueprint.list.previous"), "lien vers la page précédente");
				own.clear();
				BlueprintCommands.sendList(source(owner, own), library, 3);
				helper.assertTrue(own.hasKey("command.spacecraft.blueprint.list.no_page"), "page inexistante : " + own);
			})
			.thenExecute(() -> {
				TestHooks.setBlueprintHost(owner.getUUID(), false);
				ConstructionTests.remove(helper, owner);
				ConstructionTests.remove(helper, other);
				deleteFolder(folder);
			})
			.thenSucceed();
	}

	// --- /blueprint load ----------------------------------------------------------------------------------------

	/**
	 * {@code /blueprint load} : refusé sans plan vierge en main (main vide, papier, plan écrit) ; une pile de 3 vierges : un seul
	 * consommé, le plan écrit rangé, deux vierges restent en main ; le plan d'un autre joueur est introuvable (par nom et par
	 * identifiant, comme un plan inexistant) sans rien consommer ; un plan sans auteur est accepté, écrit dans la main (pile d'un seul) ; nom en double
	 * ambigu, levé par le nom de fichier ; fichier devenu illisible : refus clair, rien de consommé.
	 */
	@GameTest(maxTicks = 40)
	public void loadNeedsBlankAndRights(GameTestHelper helper) throws IOException {
		Path folder = isolatedFolder("load");
		BlueprintLibrary library = open(helper, folder);
		ServerPlayer player = player(helper, "load", 1);
		ServerPlayer other = player(helper, "oth", 3);
		try {
			BlueprintData mine = plan("Mon plan", player.getUUID());
			BlueprintData theirs = plan("Plan de B", other.getUUID());
			BlueprintData shared = plan("Plan partagé", null);
			save(helper, library, mine);
			save(helper, library, theirs);
			save(helper, library, shared);
			Recorder recorder = new Recorder();
			CommandSourceStack source = source(player, recorder);

			player.setItemInHand(InteractionHand.MAIN_HAND, ItemStack.EMPTY);
			helper.assertValueEqual(BlueprintCommands.load(source, library, "Mon plan"), 0, "main vide");
			helper.assertTrue(recorder.hasKey("command.spacecraft.blueprint.load.no_blank"), "refus sans plan vierge : " + recorder);
			player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.PAPER));
			helper.assertValueEqual(BlueprintCommands.load(source, library, "Mon plan"), 0, "papier en main");
			ItemStack written = new ItemStack(ModItems.BLUEPRINT);
			written.set(ModDataComponents.BLUEPRINT, BlueprintRef.of(shared.info()));
			player.setItemInHand(InteractionHand.MAIN_HAND, written);
			helper.assertValueEqual(BlueprintCommands.load(source, library, "Mon plan"), 0, "plan déjà écrit en main");

			player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModItems.BLUEPRINT, 3));
			helper.assertValueEqual(BlueprintCommands.load(source, library, "mon PLAN"), 1, "chargement (nom sans casse) : " + recorder);
			helper.assertValueEqual(player.getMainHandItem().getCount(), 2, "un seul plan vierge consommé");
			helper.assertTrue(BlueprintItem.ref(player.getMainHandItem()) == null, "le reste de la pile reste vierge");
			BlueprintRef ref = writtenInInventory(player);
			helper.assertTrue(ref != null && ref.id().equals(mine.id()), "plan écrit rangé dans l'inventaire : " + ref);

			recorder.clear();
			helper.assertValueEqual(BlueprintCommands.load(source, library, "Plan de B"), 0, "plan d'un autre joueur");
			helper.assertTrue(recorder.hasKey("command.spacecraft.blueprint.not_found"),
				"plan d'un autre joueur : introuvable : " + recorder);
			helper.assertValueEqual(BlueprintCommands.load(source, library, theirs.info().shortId()), 0, "par identifiant non plus");
			helper.assertValueEqual(player.getMainHandItem().getCount(), 2, "rien de consommé au refus");
			helper.assertValueEqual(BlueprintCommands.load(source, library, "Inexistant"), 0, "plan introuvable");

			player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModItems.BLUEPRINT, 1));
			helper.assertValueEqual(BlueprintCommands.load(source, library, "Plan partagé"), 1, "plan sans auteur : " + recorder);
			BlueprintRef inHand = BlueprintItem.ref(player.getMainHandItem());
			helper.assertTrue(inHand != null && inHand.id().equals(shared.id()), "pile d'un seul : écrit dans la main");

			BlueprintData twin = plan("Mon plan", player.getUUID());
			String twinFile = save(helper, library, twin);
			helper.assertValueEqual(twinFile, "Mon plan (2).nbt", "doublon de nom");
			player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModItems.BLUEPRINT, 1));
			recorder.clear();
			helper.assertValueEqual(BlueprintCommands.load(source, library, "Mon plan (2)"), 1, "désigné par son nom de fichier");
			helper.assertTrue(BlueprintItem.ref(player.getMainHandItem()).id().equals(twin.id()), "le bon des deux");
			player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModItems.BLUEPRINT, 1));
			helper.assertValueEqual(BlueprintCommands.load(source, library, theirs.info().name().replace("B", "b")), 0, "toujours refusé");

			// Deux plans de même nom affiché, fichiers distincts : le nom seul est ambigu.
			BlueprintData renamed = plan("Mon plan", player.getUUID());
			Files.move(folder.resolve(save(helper, library, renamed)), folder.resolve("Autre fichier.nbt"));
			library.refresh();
			recorder.clear();
			helper.assertValueEqual(BlueprintCommands.load(source, library, "Mon plan"), 1, "le nom de fichier exact prime");
			player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModItems.BLUEPRINT, 1));
			Files.move(folder.resolve("Mon plan.nbt"), folder.resolve("Encore un.nbt"));
			library.refresh();
			recorder.clear();
			helper.assertValueEqual(BlueprintCommands.load(source, library, "Mon plan"), 0, "trois plans « Mon plan » sans fichier de ce nom");
			helper.assertTrue(recorder.hasKey("command.spacecraft.blueprint.ambiguous"), "ambigu : " + recorder);

			// Fichier devenu illisible : refus clair, plan vierge gardé.
			Files.write(folder.resolve("Autre fichier.nbt"), new byte[] {1, 2, 3, 4, 5});
			library.clearCache();
			recorder.clear();
			helper.assertValueEqual(BlueprintCommands.load(source, library, renamed.info().id().toString()), 0, "fichier illisible");
			helper.assertTrue(recorder.hasKey("command.spacecraft.blueprint.load.unreadable"), "refus : fichier illisible : " + recorder);
			helper.assertTrue(BlueprintItem.ref(player.getMainHandItem()) == null && player.getMainHandItem().getCount() == 1,
				"plan vierge gardé");
		} finally {
			ConstructionTests.remove(helper, player);
			ConstructionTests.remove(helper, other);
			deleteFolder(folder);
		}
		helper.succeed();
	}

	// --- /blueprint delete --------------------------------------------------------------------------------------

	/**
	 * {@code /blueprint delete}, règles de l'hôte (dossier partagé, D9 : bouton en {@code /blueprint}) : sans {@code confirm}, rien
	 * n'est supprimé (demande de confirmation avec bouton) ; avec, le fichier disparaît. Il ne supprime ni le plan d'un autre joueur
	 * (introuvable pour lui) ni un plan partagé (refus). Joueur distant qui n'est pas opérateur (revue S7) : la bibliothèque du
	 * serveur est en lecture seule, même pour son propre plan (refus clair). Un opérateur supprime tout.
	 */
	@GameTest(maxTicks = 40)
	public void deleteNeedsConfirmationAndRights(GameTestHelper helper) throws IOException {
		Path folder = isolatedFolder("delete");
		BlueprintLibrary library = open(helper, folder);
		ServerPlayer player = player(helper, "del", 1);
		ServerPlayer other = player(helper, "oth", 3);
		try {
			BlueprintData mine = plan("À moi", player.getUUID());
			BlueprintData theirs = plan("À lui", other.getUUID());
			BlueprintData shared = plan("À tous", null);
			Path mineFile = folder.resolve(save(helper, library, mine));
			Path theirFile = folder.resolve(save(helper, library, theirs));
			Path sharedFile = folder.resolve(save(helper, library, shared));
			Recorder recorder = new Recorder();
			CommandSourceStack source = source(player, recorder);
			BlueprintData remoteOwn = plan("Encore à moi", player.getUUID());
			Path remoteOwnFile = folder.resolve(save(helper, library, remoteOwn));
			helper.assertValueEqual(BlueprintCommands.delete(source, library, "Encore à moi", true), 0, "joueur distant : son propre plan");
			helper.assertTrue(recorder.hasKey("command.spacecraft.blueprint.delete.remote_denied") && recorder.lines.size() == 1,
				"lecture seule pour un joueur distant : " + recorder);
			helper.assertValueEqual(BlueprintCommands.delete(source, library, "Inexistant", true), 0, "même réponse pour un plan absent");
			helper.assertTrue(Files.exists(remoteOwnFile), "rien de supprimé");
			recorder.clear();
			TestHooks.setBlueprintHost(player.getUUID(), true);

			helper.assertValueEqual(BlueprintCommands.delete(source, library, "À moi", false), 0, "sans confirmation");
			helper.assertTrue(Files.exists(mineFile), "rien de supprimé sans confirmation");
			helper.assertTrue(recorder.hasKey("command.spacecraft.blueprint.delete.confirm"), "demande de confirmation : " + recorder);
			boolean button = recorder.lines.stream().anyMatch(line -> line.getContents() instanceof TranslatableContents contents
				&& contents.getArgs().length == 3 && contents.getArgs()[2] instanceof Component confirm && confirm.getStyle().getClickEvent()
				instanceof net.minecraft.network.chat.ClickEvent.RunCommand run && run.command().equals("/blueprint delete " + mine.id() + " confirm"));
			helper.assertTrue(button, "bouton de confirmation en /blueprint chez l'hôte : " + recorder);
			helper.assertValueEqual(BlueprintCommands.delete(source, library, mine.id().toString(), true), 1, "confirmé");
			helper.assertFalse(Files.exists(mineFile), "fichier supprimé");
			helper.assertTrue(library.info(mine.id()).isEmpty(), "retiré de l'index");

			recorder.clear();
			helper.assertValueEqual(BlueprintCommands.delete(source, library, "À lui", true), 0, "plan d'un autre joueur");
			helper.assertTrue(recorder.hasKey("command.spacecraft.blueprint.not_found"), "introuvable pour lui : " + recorder);
			recorder.clear();
			helper.assertValueEqual(BlueprintCommands.delete(source, library, "À tous", true), 0, "plan partagé");
			helper.assertTrue(recorder.hasKey("command.spacecraft.blueprint.delete.shared_denied"), "refus : opérateur seulement : " + recorder);
			helper.assertTrue(Files.exists(theirFile) && Files.exists(sharedFile), "rien de supprimé au refus");

			// Opérateur distant : tout.
			TestHooks.setBlueprintHost(player.getUUID(), false);
			CommandSourceStack op = operator(player, recorder);
			helper.assertValueEqual(BlueprintCommands.delete(op, library, "À tous", true), 1, "l'opérateur supprime un plan partagé");
			helper.assertValueEqual(BlueprintCommands.delete(op, library, "À lui", true), 1, "et celui d'un autre joueur");
			helper.assertValueEqual(BlueprintCommands.delete(op, library, "Encore à moi", true), 1, "et le sien");
			helper.assertFalse(Files.exists(theirFile) || Files.exists(sharedFile) || Files.exists(remoteOwnFile), "fichiers supprimés");
			helper.assertValueEqual(library.index().size(), 0, "bibliothèque vide");
		} finally {
			TestHooks.setBlueprintHost(player.getUUID(), false);
			ConstructionTests.remove(helper, player);
			ConstructionTests.remove(helper, other);
			deleteFolder(folder);
		}
		helper.succeed();
	}

	/**
	 * {@code /blueprint folder} : un opérateur reçoit le chemin du dossier (clic : copier), un joueur une simple mention sans
	 * chemin ; {@code folder open} est refusé hors d'une partie solo (le serveur de GameTest est dédié).
	 */
	@GameTest(maxTicks = 20)
	public void folderCommandShowsPathToManagers(GameTestHelper helper) throws IOException {
		Path folder = isolatedFolder("folder");
		BlueprintLibrary library = open(helper, folder);
		ServerPlayer player = player(helper, "fold", 1);
		try {
			Recorder playerLines = new Recorder();
			BlueprintCommands.folder(source(player, playerLines), library);
			helper.assertTrue(playerLines.hasKey("command.spacecraft.blueprint.folder.server"), "simple mention : " + playerLines);
			helper.assertFalse(playerLines.mentions(library.directory().toString()), "pas de chemin pour un joueur");
			Recorder opLines = new Recorder();
			BlueprintCommands.folder(operator(player, opLines), library);
			helper.assertTrue(opLines.mentions(library.directory().toString()), "chemin pour un opérateur : " + opLines);
			helper.assertFalse(opLines.hasKey("command.spacecraft.blueprint.folder.open"), "pas de bouton « Ouvrir » hors solo");
			helper.assertValueEqual(BlueprintCommands.openFolder(operator(player, opLines)), 0, "folder open refusé hors solo");
		} finally {
			ConstructionTests.remove(helper, player);
			deleteFolder(folder);
		}
		helper.succeed();
	}

	// --- Fichiers modifiés à la main -----------------------------------------------------------------------------

	/**
	 * Plan enregistré avant le filtre des noms (audit de sécurité de la 0.3.0) : code de mise en forme, retour à la ligne et séparateur
	 * Unicode dans le nom et l'auteur. Indexé, relu et montré avec des noms propres ; son fichier garde sa place et ses octets.
	 */
	@GameTest(maxTicks = 40)
	public void rawNamesAreCleanedWithoutLosingThePlan(GameTestHelper helper) throws IOException {
		Path folder = isolatedFolder("raw");
		try {
			BlueprintData data = plan("Brut", null, "Testeur", 3);
			CompoundTag tag = BlueprintFiles.encode(data);
			tag.putString("name", "§cFaux\n\u2028message");
			tag.putString("author_name", "§4Quelqu'un\r\u2029");
			Path file = folder.resolve("Ancien plan.nbt");
			writeByHand(tag, file);
			byte[] before = Files.readAllBytes(file);
			BlueprintLibrary library = open(helper, folder);
			helper.assertValueEqual(library.index().size(), 1, "plan indexé");
			BlueprintData read = library.load(data.id()).orElseThrow(() -> helper.assertionException("plan perdu"));
			helper.assertValueEqual(read.name(), "cFauxmessage", "nom");
			helper.assertValueEqual(read.authorName(), "4Quelqu'un", "auteur");
			helper.assertValueEqual(library.info(data.id()).orElseThrow().name(), "cFauxmessage", "nom de l'index");
			library.refresh();
			helper.assertTrue(library.ignored().isEmpty() && library.load(data.id()).isPresent(), "toujours là après une relecture du dossier");
			helper.assertTrue(Arrays.equals(before, Files.readAllBytes(file)), "fichier intact, sous son nom");
		} finally {
			deleteFolder(folder);
		}
		helper.succeed();
	}

	/**
	 * Fichier déposé à la main pendant que le jeu tourne : visible à la liste suivante ; renommé à la main : retrouvé sous son
	 * nouveau nom (même identifiant, objets écrits valides) ; supprimé à la main : disparu de la liste suivante.
	 */
	@GameTest(maxTicks = 300)
	public void handEditsTrackedByList(GameTestHelper helper) throws IOException {
		Path folder = isolatedFolder("hand");
		BlueprintLibrary library = open(helper, folder);
		ServerPlayer player = player(helper, "hand", 1);
		BlueprintData dropped = plan("Ajout manuel", null);
		writeByHand(BlueprintFiles.encode(dropped), folder.resolve("Ajout manuel.nbt"));
		helper.assertTrue(library.info(dropped.id()).isEmpty(), "pas encore vu");
		Recorder recorder = new Recorder();
		CommandSourceStack source = source(player, recorder);
		BlueprintCommands.list(source, library, 1);
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(recorder.hasKey("command.spacecraft.blueprint.list.header"), "liste reçue"))
			.thenExecute(() -> {
				helper.assertTrue(recorder.mentions("Ajout manuel"), "fichier ajouté à la main listé : " + recorder);
				helper.assertTrue(library.info(dropped.id()).isPresent(), "indexé");
				try {
					Files.move(folder.resolve("Ajout manuel.nbt"), folder.resolve("Renommé.nbt"));
				} catch (IOException e) {
					throw new RuntimeException(e);
				}
				recorder.clear();
				BlueprintCommands.list(source, library, 1);
			})
			.thenWaitUntil(() -> helper.assertTrue(recorder.hasKey("command.spacecraft.blueprint.list.header"), "liste reçue"))
			.thenExecute(() -> {
				helper.assertValueEqual(library.file(dropped.id()).orElseThrow().getFileName().toString(), "Renommé.nbt", "renommé à la main");
				helper.assertTrue(library.load(dropped.id()).isPresent(), "plan relu sous son nouveau nom");
				helper.assertValueEqual(library.index().size(), 1, "une seule entrée");
				try {
					Files.delete(folder.resolve("Renommé.nbt"));
				} catch (IOException e) {
					throw new RuntimeException(e);
				}
				recorder.clear();
				BlueprintCommands.list(source, library, 1);
			})
			// Joueur distant : la liste vide rappelle que ses captures vont sur son PC ; l'hôte garde le texte d'avant.
			.thenWaitUntil(() -> helper.assertTrue(recorder.hasKey("command.spacecraft.blueprint.list.empty_remote"), "liste vide reçue : " + recorder))
			.thenExecute(() -> {
				TestHooks.setBlueprintHost(player.getUUID(), true);
				Recorder host = new Recorder();
				BlueprintCommands.sendList(source(player, host), library, 1);
				TestHooks.setBlueprintHost(player.getUUID(), false);
				helper.assertTrue(host.hasKey("command.spacecraft.blueprint.list.empty") && !host.hasKey("command.spacecraft.blueprint.list.empty_remote"),
					"hôte : texte d'avant : " + host);
				helper.assertTrue(library.info(dropped.id()).isEmpty(), "supprimé à la main : retiré de l'index");
				helper.assertTrue(library.load(dropped.id()).isEmpty(), "plus lisible");
				ConstructionTests.remove(helper, player);
				deleteFolder(folder);
			})
			.thenSucceed();
	}

	// --- Fichiers corrompus, trop gros, en double, blocs inconnus -----------------------------------------------

	/**
	 * Un dossier plein de fichiers douteux s'ouvre sans exception : fichier aléatoire, fichier vide, fichier de plus de 4 Mio,
	 * plan de plus de blocs que l'enveloppe ({@link BlueprintSettings#MAX_BLOCKS_CEILING}), NBT qui n'est pas un plan, copie d'un plan
	 * (même identifiant) : tous ignorés et signalés (aux opérateurs dans la liste) ; un plan dont un bloc est inconnu se lit sans ce
	 * bloc ; le bon plan est indexé. Un plan au-dessus du réglage ({@link BlueprintSettings#MAX_BLOCKS}) mais dans l'enveloppe est
	 * indexé et lisible, mais inutilisable ({@link BlueprintResolver#usable}) ; réglage relevé, il devient utilisable sans relire
	 * le dossier.
	 */
	@GameTest(maxTicks = 40)
	public void corruptAndOversizedFilesIgnored(GameTestHelper helper) throws IOException {
		Path folder = isolatedFolder("corrupt");
		ServerPlayer player = player(helper, "corr", 1);
		try {
			byte[] noise = new byte[2048];
			new Random(7).nextBytes(noise);
			Files.write(folder.resolve("Cassé.nbt"), noise);
			Files.write(folder.resolve("Vide.nbt"), new byte[0]);
			Files.write(folder.resolve("Énorme.nbt"), new byte[(int) BlueprintFiles.MAX_FILE_BYTES + 1]);
			writeByHand(BlueprintFiles.encode(plan("Trop de blocs", null, "", BlueprintSettings.MAX_BLOCKS_CEILING + 1)), folder.resolve("Trop de blocs.nbt"));
			BlueprintData above = plan("Au-dessus du réglage", null, "", BlueprintSettings.MAX_BLOCKS.get() + 1);
			writeByHand(BlueprintFiles.encode(above), folder.resolve("Au-dessus du réglage.nbt"));
			CompoundTag notPlan = new CompoundTag();
			notPlan.putInt("foo", 1);
			writeByHand(notPlan, folder.resolve("Pas un plan.nbt"));
			BlueprintData good = plan("Bon", null);
			writeByHand(BlueprintFiles.encode(good), folder.resolve("Bon.nbt"));
			Files.copy(folder.resolve("Bon.nbt"), folder.resolve("Copie de Bon.nbt"));
			// Plan à deux blocs différents ; l'entrée de palette de la batterie devient un bloc inconnu.
			ShipBlockStorage storage = new ShipBlockStorage();
			storage.setBlockState(BlockPos.ZERO, armor());
			storage.setBlockState(new BlockPos(1, 0, 0), armor());
			storage.setBlockState(new BlockPos(2, 0, 0), ModBlocks.BATTERY.defaultBlockState());
			BlueprintData unknown = BlueprintData.capture(UUID.randomUUID(), "Inconnu", null, "", 0L, storage, state -> false);
			CompoundTag tag = BlueprintFiles.encode(unknown);
			int renamed = 0;
			for (Tag section : tag.getCompoundOrEmpty("blocks").getListOrEmpty("sections")) {
				ListTag palette = ((CompoundTag) section).getCompoundOrEmpty("states").getListOrEmpty("palette");
				for (Tag entry : palette) {
					CompoundTag state = (CompoundTag) entry;
					if (state.getStringOr("Name", "").equals("spacecraft:battery")) {
						state.putString("Name", "inconnu:bloc_disparu");
						renamed++;
					}
				}
			}
			helper.assertValueEqual(renamed, 1, "entrée de palette de la batterie trouvée");
			writeByHand(tag, folder.resolve("Inconnu.nbt"));

			BlueprintLibrary library = open(helper, folder);
			Map<String, BlueprintFiles.Problem> ignored = library.ignored().stream()
				.collect(Collectors.toMap(BlueprintLibrary.Ignored::fileName, BlueprintLibrary.Ignored::problem));
			helper.assertValueEqual(ignored.get("Cassé.nbt"), BlueprintFiles.Problem.CORRUPT, "fichier aléatoire");
			helper.assertValueEqual(ignored.get("Vide.nbt"), BlueprintFiles.Problem.CORRUPT, "fichier vide");
			helper.assertValueEqual(ignored.get("Énorme.nbt"), BlueprintFiles.Problem.TOO_BIG, "fichier trop gros");
			helper.assertValueEqual(ignored.get("Trop de blocs.nbt"), BlueprintFiles.Problem.TOO_MANY_BLOCKS, "trop de blocs");
			helper.assertValueEqual(ignored.get("Pas un plan.nbt"), BlueprintFiles.Problem.CORRUPT, "pas un plan");
			helper.assertValueEqual(ignored.get("Copie de Bon.nbt"), BlueprintFiles.Problem.DUPLICATE_ID, "copie : même identifiant");
			helper.assertValueEqual(ignored.size(), 6, "six fichiers ignorés : " + ignored);
			helper.assertValueEqual(library.index().size(), 3, "trois plans indexés");
			BlueprintData aboveRead = library.load(above.id()).orElseThrow(() -> helper.assertionException("plan au-dessus du réglage illisible"));
			helper.assertFalse(BlueprintResolver.usable(aboveRead), "plan au-dessus du réglage utilisable");
			int maxBlocks = BlueprintSettings.MAX_BLOCKS.get();
			try {
				// Réglage relevé et rétabli dans le même appel (thread du serveur) : aucun autre test ne le voit.
				BlueprintSettings.MAX_BLOCKS.set(above.blockCount());
				helper.assertTrue(BlueprintResolver.usable(library.load(above.id()).orElseThrow()), "réglage relevé : utilisable sans relecture");
			} finally {
				BlueprintSettings.MAX_BLOCKS.set(maxBlocks);
			}
			helper.assertValueEqual(library.file(good.id()).orElseThrow().getFileName().toString(), "Bon.nbt", "le premier garde l'identifiant");
			BlueprintData read = library.load(unknown.id()).orElseThrow();
			helper.assertValueEqual(read.blockCount(), 2, "bloc inconnu retiré, le reste lu");

			Recorder recorder = new Recorder();
			BlueprintCommands.sendList(operator(player, recorder), library, 1);
			helper.assertTrue(recorder.hasKey("command.spacecraft.blueprint.list.ignored"), "fichiers ignorés signalés à l'opérateur : " + recorder);
			Recorder playerLines = new Recorder();
			BlueprintCommands.sendList(source(player, playerLines), library, 1);
			helper.assertFalse(playerLines.hasKey("command.spacecraft.blueprint.list.ignored"), "pas aux joueurs");
			helper.assertTrue(playerLines.mentions("Bon") && playerLines.mentions("Inconnu"), "les plans lisibles restent listés : " + playerLines);

			// Réparé à la main : le fichier repris à la relecture suivante.
			Files.delete(folder.resolve("Cassé.nbt"));
			writeByHand(BlueprintFiles.encode(plan("Réparé", null)), folder.resolve("Cassé.nbt"));
			library.refresh();
			helper.assertFalse(library.ignored().stream().anyMatch(file -> file.fileName().equals("Cassé.nbt")), "plus ignoré");
			helper.assertValueEqual(library.index().size(), 4, "repris");
		} finally {
			ConstructionTests.remove(helper, player);
			deleteFolder(folder);
		}
		helper.succeed();
	}

	/**
	 * Plan d'un format inconnu (clé {@code version} = 3, écrit par une version plus récente du mod) : refusé par le codec (erreur, pas
	 * lu comme le format actuel), par la lecture réseau ({@code DecoderException}) ; dans la bibliothèque, le fichier est ignoré et
	 * signalé comme un fichier illisible, avec le format dans le détail, sans exception ; le plan lisible du dossier reste indexé.
	 */
	@GameTest(maxTicks = 20)
	public void unknownPlanFormatIgnored(GameTestHelper helper) throws IOException {
		BlueprintData good = plan("Actuel", null);
		CompoundTag future = BlueprintFiles.encode(plan("Futur", null));
		helper.assertValueEqual(future.getIntOr("version", 0), BlueprintData.VERSION, "format actuel écrit");
		future.putInt("version", BlueprintData.VERSION + 1);
		helper.assertTrue(BlueprintData.CODEC.parse(NbtOps.INSTANCE, future).isError(), "codec : format inconnu refusé");
		FriendlyByteBuf network = new FriendlyByteBuf(Unpooled.buffer());
		try {
			good.write(network);
			// Le format ouvre le paquet (VarInt d'un octet pour 2 et 3) : réécrit en place.
			helper.assertValueEqual((int) network.getByte(0), BlueprintData.VERSION, "format en tête du paquet");
			network.setByte(0, BlueprintData.VERSION + 1);
			boolean refused = false;
			try {
				BlueprintData.read(network);
			} catch (DecoderException e) {
				refused = e.getMessage().contains("format de plan " + (BlueprintData.VERSION + 1));
			}
			helper.assertTrue(refused, "réseau : format inconnu refusé (DecoderException)");
		} finally {
			network.release();
		}

		Path folder = isolatedFolder("format");
		try {
			writeByHand(BlueprintFiles.encode(good), folder.resolve("Actuel.nbt"));
			writeByHand(future, folder.resolve("Futur.nbt"));
			BlueprintLibrary library = open(helper, folder);
			BlueprintLibrary.Ignored ignored = library.ignored().stream().filter(file -> file.fileName().equals("Futur.nbt")).findFirst()
				.orElseThrow(() -> helper.assertionException("plan d'un format inconnu non signalé : " + library.ignored()));
			helper.assertValueEqual(ignored.problem(), BlueprintFiles.Problem.CORRUPT, "signalé comme illisible");
			helper.assertTrue(ignored.detail().contains("format de plan " + (BlueprintData.VERSION + 1)), "format dans le détail : " + ignored.detail());
			helper.assertValueEqual(library.ignored().size(), 1, "seul le plan du format inconnu est ignoré");
			helper.assertValueEqual(library.index().size(), 1, "le plan lisible reste indexé");
			helper.assertTrue(library.load(good.id()).isPresent(), "plan lisible chargé");
		} finally {
			deleteFolder(folder);
		}
		helper.succeed();
	}

	// --- Noms malveillants ----------------------------------------------------------------------------------------

	/**
	 * Noms de plans malveillants ({@code ../../x}, séparateurs Windows, chemins absolus, {@code CON}, caractères interdits,
	 * caractères bidirectionnels) : chaque fichier est créé directement dans le dossier, sous un nom nettoyé ; rien n'est écrit
	 * au-dessus. Une saisie de commande qui ressemble à un chemin n'est jamais utilisée comme chemin.
	 */
	@GameTest(maxTicks = 40)
	public void maliciousNamesNeutralized(GameTestHelper helper) throws IOException {
		Path root = isolatedFolder("names");
		Path folder = root.resolve("library");
		BlueprintLibrary library = open(helper, folder);
		ServerPlayer player = player(helper, "name", 1);
		try {
			List<String> names = List.of("../../evil", "..\\..\\evil", "CON", "nul.txt", "C:\\Windows\\evil", "/etc/passwd", "a<b>c|d?e*f:g\"h",
				"  ...  ", "\u202Eevil.exe", "COM1", "..");
			for (String name : names) {
				String fileName = save(helper, library, plan(name, player.getUUID()));
				Path file = folder.resolve(fileName);
				helper.assertTrue(Files.isRegularFile(file) && file.toAbsolutePath().normalize().getParent().equals(folder.toAbsolutePath().normalize()),
					"« " + name + " » → « " + fileName + " » dans le dossier");
				helper.assertFalse(fileName.contains("/") || fileName.contains("\\") || fileName.contains(":") || fileName.startsWith("."),
					"nom nettoyé : " + fileName);
				helper.assertFalse(BlueprintFileNames.isReserved(BlueprintFileNames.stemOf(fileName)), "pas un nom réservé : " + fileName);
				helper.assertFalse(fileName.contains("\u202E"), "pas de caractère bidirectionnel : " + fileName);
			}
			try (Stream<Path> files = Files.list(root)) {
				helper.assertValueEqual(files.toList(), List.of(folder), "rien d'écrit à côté du dossier");
			}
			helper.assertTrue(library.file(library.index().sorted().getFirst().id()).isPresent(), "fichiers retrouvés");
			helper.assertValueEqual(library.index().size(), names.size(), "tous enregistrés");
			helper.assertTrue(library.index().entries().stream().anyMatch(entry -> entry.fileName().equals("_CON.nbt")), "CON désarmé");

			Recorder recorder = new Recorder();
			player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModItems.BLUEPRINT, 1));
			helper.assertValueEqual(BlueprintCommands.load(source(player, recorder), library, "../../../../etc/passwd"), 0, "saisie en chemin");
			helper.assertTrue(recorder.hasKey("command.spacecraft.blueprint.not_found"), "introuvable, sans accès disque : " + recorder);
			helper.assertValueEqual(BlueprintCommands.load(source(player, recorder), library, "../../evil"), 1, "désigné par son nom de plan");
			try {
				BlueprintFileNames.resolveInside(folder, "../evil.nbt");
				throw helper.assertionException("chemin hors du dossier accepté");
			} catch (IOException expected) {
				// Refusé.
			}
		} finally {
			ConstructionTests.remove(helper, player);
			deleteFolder(root);
		}
		helper.succeed();
	}

	// --- Migration de l'ancienne bibliothèque du monde ---------------------------------------------------------

	/**
	 * Migration : les plans de l'ancienne bibliothèque d'un monde ({@code <uuid>.nbt}) absents du dossier y sont copiés sous
	 * leur nom lisible, même identifiant ; celui déjà présent n'est pas dupliqué ; l'ancien dossier reste intact ; une seconde
	 * migration ne copie rien ; un plan migré puis supprimé ne revient pas à la migration suivante (registre du monde
	 * {@link BlueprintMigration}, relu de son codec comme après un redémarrage).
	 */
	@GameTest(maxTicks = 40)
	public void legacyWorldPlansMigrated(GameTestHelper helper) throws IOException {
		Path root = isolatedFolder("migration");
		Path legacy = root.resolve("world-data-spacecraft-blueprints");
		Path folder = root.resolve("blueprints");
		Files.createDirectories(legacy);
		try {
			BlueprintData first = plan("Ancien A", UUID.randomUUID());
			BlueprintData second = plan("Ancien B", null);
			BlueprintData present = plan("Déjà là", UUID.randomUUID());
			for (BlueprintData data : List.of(first, second, present)) {
				writeByHand(BlueprintFiles.encode(data), legacy.resolve(data.id() + ".nbt"));
			}
			Files.writeString(legacy.resolve(UUID.randomUUID() + ".nbt"), "abîmé");
			BlueprintLibrary library = open(helper, folder);
			save(helper, library, present);
			BlueprintMigration record = new BlueprintMigration();
			helper.assertValueEqual(library.migrateFrom(legacy, record), 2, "deux plans copiés");
			try (Stream<Path> files = Files.list(legacy)) {
				helper.assertValueEqual(files.count(), 4L, "ancien dossier intact (rien supprimé)");
			}
			helper.assertValueEqual(library.file(first.id()).orElseThrow().getFileName().toString(), "Ancien A.nbt", "nom lisible");
			helper.assertValueEqual(library.file(second.id()).orElseThrow().getFileName().toString(), "Ancien B.nbt", "nom lisible");
			library.clearCache();
			helper.assertValueEqual(library.load(first.id()).orElseThrow().blockCount(), first.blockCount(), "plan copié relu, même identifiant");
			helper.assertValueEqual(library.load(first.id()).orElseThrow().author(), first.author(), "auteur gardé");
			try (Stream<Path> files = Files.list(folder)) {
				helper.assertValueEqual(files.count(), 3L, "trois fichiers, pas de doublon");
			}
			helper.assertValueEqual(library.migrateFrom(legacy, record), 0, "seconde migration : rien");
			helper.assertValueEqual(library.migrateFrom(root.resolve("absent"), record), 0, "pas d'ancien dossier : rien");

			// Supprimé après la migration (commande, modération) : le redémarrage ne le recopie pas.
			helper.assertTrue(library.delete(first.id()), "plan migré supprimé");
			CompoundTag saved = (CompoundTag) BlueprintMigration.TYPE.codec().encodeStart(net.minecraft.nbt.NbtOps.INSTANCE, record).getOrThrow();
			BlueprintMigration reloaded = BlueprintMigration.TYPE.codec().parse(net.minecraft.nbt.NbtOps.INSTANCE, saved).getOrThrow();
			helper.assertTrue(reloaded.contains(first.id()) && reloaded.contains(present.id()), "registre relu");
			BlueprintLibrary restarted = open(helper, folder);
			helper.assertValueEqual(restarted.migrateFrom(legacy, reloaded), 0, "rien de recopié au redémarrage");
			helper.assertTrue(restarted.info(first.id()).isEmpty(), "le plan supprimé ne revient pas");
			try (Stream<Path> files = Files.list(folder)) {
				helper.assertValueEqual(files.count(), 2L, "deux fichiers restent");
			}
		} finally {
			deleteFolder(root);
		}
		helper.succeed();
	}

	// --- Commande → objet → projecteur --------------------------------------------------------------------------

	/**
	 * Par le vrai répartiteur de commandes, pour un joueur distant (la racine {@code /blueprint} du serveur lui est cachée) :
	 * l'autocomplétion de {@code /spacecraft blueprint load} propose le nom de fichier entre guillemets ;
	 * {@code /spacecraft blueprint load "…"} écrit le plan vierge tenu ; cet objet, cliqué sur un projecteur alimenté, y charge le
	 * plan, qui est projeté. {@code /spacecraft blueprint info <id>} répond aussi.
	 */
	@GameTest(maxTicks = 80)
	public void commandLoadedPlanProjects(GameTestHelper helper) throws CommandSyntaxException {
		MinecraftServer server = helper.getLevel().getServer();
		BlueprintLibrary library = BlueprintLibrary.get(server);
		ServerPlayer player = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(2, 1, 4), "proj-" + suffix());
		ShipBlockStorage storage = new ShipBlockStorage();
		storage.setBlockState(BlockPos.ZERO, ModBlocks.PROJECTOR.defaultBlockState().setValue(SEBlock.FACING, Direction.NORTH));
		storage.setBlockState(new BlockPos(1, 0, 0), armor());
		storage.setBlockState(new BlockPos(2, 0, 0), armor());
		String name = "Projeté " + suffix();
		BlueprintData data = BlueprintData.capture(UUID.randomUUID(), name, player.getUUID(), player.getScoreboardName(), System.currentTimeMillis(),
			storage, state -> state.is(ModBlocks.PROJECTOR));
		String fileName = save(helper, library, data);
		String quoted = StringArgumentType.escapeIfRequired(BlueprintFileNames.stemOf(fileName));
		helper.assertTrue(quoted.startsWith("\""), "nom à guillemets : " + quoted);
		CommandDispatcher<CommandSourceStack> dispatcher = server.getCommands().getDispatcher();
		Recorder recorder = new Recorder();
		CommandSourceStack source = source(player, recorder);

		// Joueur distant (pas l'hôte) : la racine /blueprint du serveur lui est cachée, l'alias /spacecraft blueprint reste.
		helper.assertTrue(dispatcher.parse("blueprint list", source).getContext().getNodes().isEmpty(), "/blueprint du serveur caché au joueur distant");
		// L'hôte (D9) : la racine /blueprint du serveur est la sienne.
		TestHooks.setBlueprintHost(player.getUUID(), true);
		boolean hostSees = !dispatcher.parse("blueprint list", source).getContext().getNodes().isEmpty();
		TestHooks.setBlueprintHost(player.getUUID(), false);
		helper.assertTrue(hostSees, "/blueprint du serveur montré à l'hôte");
		ParseResults<CommandSourceStack> parse = dispatcher.parse("spacecraft blueprint load ", source);
		Suggestions suggestions = dispatcher.getCompletionSuggestions(parse).join();
		List<String> texts = suggestions.getList().stream().map(Suggestion::getText).toList();
		helper.assertTrue(texts.contains(quoted), "autocomplétion : " + texts);
		ParseResults<CommandSourceStack> partial = dispatcher.parse("spacecraft blueprint load \"Projet", source);
		helper.assertTrue(dispatcher.getCompletionSuggestions(partial).join().getList().stream().map(Suggestion::getText).toList().contains(quoted),
			"autocomplétion d'un début entre guillemets");

		player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModItems.BLUEPRINT, 1));
		helper.assertValueEqual(dispatcher.execute("spacecraft blueprint load " + quoted, source), 1, "chargement : " + recorder);
		ItemStack written = player.getMainHandItem();
		helper.assertTrue(BlueprintItem.ref(written) != null && BlueprintItem.ref(written).id().equals(data.id()), "plan écrit en main");
		helper.assertValueEqual(dispatcher.execute("spacecraft blueprint info " + data.info().shortId(), source), 1, "info par l'alias");
		helper.assertTrue(recorder.mentions(fileName), "info : nom du fichier : " + recorder);

		BlockPos pos = new BlockPos(2, 1, 2);
		helper.setBlock(pos.south(), ModBlocks.BATTERY);
		BatteryBlockEntity battery = helper.getBlockEntity(pos.south(), BatteryBlockEntity.class);
		battery.setStored(battery.capacity());
		helper.setBlock(pos, ModBlocks.PROJECTOR.defaultBlockState().setValue(SEBlock.FACING, Direction.NORTH));
		ProjectorBlockEntity projector = helper.getBlockEntity(pos, ProjectorBlockEntity.class);
		BlockState state = helper.getBlockState(pos);
		InteractionResult used = ((ProjectorBlock) state.getBlock()).useInGrid(ConstructionTests.context(helper, pos), state, helper.absolutePos(pos),
			player, new BlockHitResult(Vec3.atCenterOf(helper.absolutePos(pos)), Direction.SOUTH, helper.absolutePos(pos), false));
		helper.assertTrue(used.consumesAction(), "clic sur le projecteur");
		helper.assertTrue(projector.plan() != null && projector.plan().id().equals(data.id()), "plan chargé dans le projecteur");
		helper.runAfterDelay(5, () -> {
			try {
				helper.assertTrue(projector.isProjecting(), "projette");
				helper.assertValueEqual(projector.plan().blockCount(), 3, "copie complète");
			} finally {
				projector.setPlan(null);
				library.delete(data.id());
				ConstructionTests.remove(helper, player);
			}
			helper.succeed();
		});
	}

	// --- Coût du parcours ------------------------------------------------------------------------------------------

	/**
	 * Coût mesuré : {@value #SCAN_PLANS} plans de 1 024 blocs, déposés dans un dossier ; ouverture (lecture et validation de tous
	 * les fichiers) puis relecture sans changement (liste et signatures seulement). Bornes larges ; les mesures vont au journal.
	 * Sensible à la charge : à relancer seul s'il échoue en suite complète.
	 */
	@GameTest(maxTicks = 400)
	public void scanCostBounded(GameTestHelper helper) throws IOException {
		Path folder = isolatedFolder("scan");
		try {
			for (int i = 0; i < SCAN_PLANS; i++) {
				BlueprintData data = plan("Plan " + i, UUID.randomUUID(), "Testeur", 1024);
				writeByHand(BlueprintFiles.encode(data), folder.resolve("Plan " + i + ".nbt"));
			}
			long start = System.nanoTime();
			BlueprintLibrary library = open(helper, folder);
			long coldMicros = (System.nanoTime() - start) / 1000;
			helper.assertValueEqual(library.index().size(), SCAN_PLANS, "tous indexés");
			BlueprintLibrary.RefreshReport warm = library.refresh();
			helper.assertValueEqual(warm.added() + warm.changed() + warm.removed(), 0, "rien de relu sans changement");
			start = System.nanoTime();
			BlueprintLibrary second = open(helper, folder);
			long againMicros = (System.nanoTime() - start) / 1000;
			helper.assertValueEqual(second.openingReport().added(), SCAN_PLANS, "sans index repris : tout est relu");
			// Solo, monde suivant : la bibliothèque fermée laisse son index, la suivante ne relit que ce qui a changé.
			second.close();
			start = System.nanoTime();
			BlueprintLibrary reused = open(helper, folder);
			long reusedMicros = (System.nanoTime() - start) / 1000;
			helper.assertValueEqual(reused.openingReport().added() + reused.openingReport().changed(), 0, "index repris : rien de relu");
			helper.assertValueEqual(reused.index().size(), SCAN_PLANS, "index repris complet");
			SpaceCraft.LOGGER.info("Mesure : bibliothèque de {} plans de 1 024 blocs ouverte en {} ms ({} µs par plan), rouverte en {} ms ({} µs par plan), "
				+ "rouverte avec l'index repris en {} µs, relecture sans changement en {} µs", SCAN_PLANS, coldMicros / 1000, coldMicros / SCAN_PLANS,
				againMicros / 1000, againMicros / SCAN_PLANS, reusedMicros, warm.micros());
			reused.close();
			helper.assertTrue(coldMicros < 20_000_000L, "ouverture en " + coldMicros / 1000 + " ms");
			helper.assertTrue(warm.micros() < 1_000_000L, "relecture sans changement en " + warm.micros() + " µs");
		} finally {
			deleteFolder(folder);
		}
		helper.succeed();
	}

	private static final int SCAN_PLANS = 64;

	// --- Corrections après revue (2026-10-29) -------------------------------------------------------------------

	private static final String QUOTA = "spacecraft-test:blueprint_quota";

	/** Lien de dossier : jonction sous Windows (sans droits particuliers), lien symbolique ailleurs ; faux si impossible. */
	private static boolean createDirectoryLink(Path link, Path target) {
		try {
			if (System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT).contains("win")) {
				Process process = new ProcessBuilder("cmd", "/c", "mklink", "/J", link.toString(), target.toString()).redirectErrorStream(true).start();
				process.getInputStream().readAllBytes();
				return process.waitFor() == 0 && Files.isDirectory(link);
			}
			Files.createSymbolicLink(link, target);
			return true;
		} catch (IOException | UnsupportedOperationException | InterruptedException e) {
			SpaceCraft.LOGGER.warn("Test : lien {} → {} impossible à créer", link, target, e);
			return false;
		}
	}

	/**
	 * Racine en jonction (Windows) ou lien symbolique : résolue en chemin réel, l'index n'est pas vidé par les relectures ; une
	 * jonction nommée {@code .nbt} est signalée, pas ignorée en silence. Racine devenue un fichier : relecture en échec, index gardé,
	 * {@code /blueprint list} l'affiche avec un avertissement ; racine supprimée : recréée, liste vide.
	 */
	@GameTest(maxTicks = 100)
	public void linkedRootKeepsIndex(GameTestHelper helper) throws IOException {
		Path root = isolatedFolder("linked");
		ServerPlayer player = player(helper, "link", 1);
		Path plain = root.resolve("plain");
		BlueprintLibrary plainLibrary = open(helper, plain);
		save(helper, plainLibrary, plan("Gardé", null));
		Recorder recorder = new Recorder();
		try {
			Path real = root.resolve("real");
			Path link = root.resolve("link");
			Files.createDirectories(real);
			if (createDirectoryLink(link, real)) {
				BlueprintLibrary library = open(helper, link);
				helper.assertTrue(library.directory().equals(real.toRealPath()), "racine résolue : " + library.directory());
				String fileName = save(helper, library, plan("Par le lien", null));
				helper.assertTrue(Files.isRegularFile(real.resolve(fileName)), "écrit dans la cible du lien");
				library.refresh();
				helper.assertValueEqual(library.index().size(), 1, "index gardé à la relecture");
				Files.createDirectories(root.resolve("ailleurs"));
				if (createDirectoryLink(real.resolve("Lien.nbt"), root.resolve("ailleurs"))) {
					library.refresh();
					helper.assertTrue(library.ignored().stream().anyMatch(file -> file.fileName().equals("Lien.nbt")
						&& file.problem() == BlueprintFiles.Problem.NOT_REGULAR), "lien nommé .nbt signalé : " + library.ignored());
					helper.assertValueEqual(library.index().size(), 1, "le plan reste indexé");
				}
			}
			// Racine remplacée par un fichier : rien n'est retiré.
			Files.delete(plain.resolve("Gardé.nbt"));
			Files.delete(plain);
			Files.writeString(plain, "pas un dossier");
			plainLibrary.refresh();
			helper.assertValueEqual(plainLibrary.index().size(), 1, "relecture en échec : index gardé");
			BlueprintCommands.list(source(player, recorder), plainLibrary, 1);
		} catch (IOException e) {
			deleteFolder(root);
			throw e;
		}
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(recorder.hasKey("command.spacecraft.blueprint.list.header"), "liste reçue : " + recorder))
			.thenExecute(() -> {
				helper.assertTrue(recorder.hasKey("command.spacecraft.blueprint.list.stale") && recorder.mentions("Gardé"),
					"liste de l'index avec avertissement : " + recorder);
				try {
					Files.delete(plain);
				} catch (IOException e) {
					throw new RuntimeException(e);
				}
				plainLibrary.refresh();
				helper.assertValueEqual(plainLibrary.index().size(), 0, "dossier supprimé : recréé, vide");
				helper.assertTrue(Files.isDirectory(plain), "dossier recréé");
				ConstructionTests.remove(helper, player);
				deleteFolder(root);
			})
			.thenSucceed();
	}

	/**
	 * Doublons d'identifiant (copies d'un fichier) : le fichier au nom du plan garde l'identifiant quel que soit l'ordre des noms ;
	 * supprimer l'original à la main rend l'identifiant à une copie à la relecture suivante (la plus courte, mêmes dates), puis à
	 * l'autre ; {@code delete} supprime le plan et ses copies.
	 */
	@GameTest(maxTicks = 40)
	public void duplicateIdsResolvedStably(GameTestHelper helper) throws IOException {
		Path folder = isolatedFolder("duplicates");
		try {
			BlueprintData good = plan("Bon", null);
			Path original = folder.resolve("Bon.nbt");
			writeByHand(BlueprintFiles.encode(good), original);
			Files.copy(original, folder.resolve("0 - Bon.nbt"), java.nio.file.StandardCopyOption.COPY_ATTRIBUTES);
			Files.copy(original, folder.resolve("Bon - Copie.nbt"), java.nio.file.StandardCopyOption.COPY_ATTRIBUTES);
			BlueprintLibrary library = open(helper, folder);
			helper.assertValueEqual(library.file(good.id()).orElseThrow().getFileName().toString(), "Bon.nbt", "le nom du plan l'emporte");
			helper.assertValueEqual(library.duplicatesOf(good.id()).size(), 2, "deux copies écartées");

			Files.delete(original);
			library.refresh();
			helper.assertValueEqual(library.file(good.id()).orElseThrow().getFileName().toString(), "0 - Bon.nbt", "une copie reprend l'identifiant");
			library.clearCache();
			helper.assertTrue(library.load(good.id()).isPresent(), "plan lisible par sa copie");
			Files.delete(folder.resolve("0 - Bon.nbt"));
			library.refresh();
			helper.assertValueEqual(library.file(good.id()).orElseThrow().getFileName().toString(), "Bon - Copie.nbt", "puis l'autre");
			helper.assertValueEqual(library.ignored().size(), 0, "plus de doublon");

			Files.copy(folder.resolve("Bon - Copie.nbt"), original, java.nio.file.StandardCopyOption.COPY_ATTRIBUTES);
			library.refresh();
			helper.assertValueEqual(library.file(good.id()).orElseThrow().getFileName().toString(), "Bon.nbt", "l'original revenu l'emporte");
			helper.assertTrue(library.delete(good.id()), "supprimé");
			helper.assertFalse(Files.exists(original) || Files.exists(folder.resolve("Bon - Copie.nbt")), "plan et copies supprimés");
			library.refresh();
			helper.assertTrue(library.info(good.id()).isEmpty(), "ne revient pas");
		} finally {
			deleteFolder(folder);
		}
		helper.succeed();
	}

	/**
	 * Pas d'oracle : sonder un plan caché (d'un autre joueur) par préfixes successifs de son identifiant donne exactement la même
	 * réponse qu'un préfixe inexistant ; par son nom, idem pour {@code load}, {@code info} et {@code delete}. Un opérateur le voit.
	 */
	@GameTest(maxTicks = 40)
	public void hiddenPlansAnswerLikeMissingOnes(GameTestHelper helper) throws IOException {
		Path folder = isolatedFolder("oracle");
		BlueprintLibrary library = open(helper, folder);
		ServerPlayer player = player(helper, "probe", 1);
		ServerPlayer other = player(helper, "oth", 3);
		try {
			BlueprintData hidden = plan("Secret de B", other.getUUID());
			save(helper, library, hidden);
			String id = hidden.id().toString();
			for (int length : new int[] {1, 2, 3, 4, 6, 8, 36}) {
				String probe = id.substring(0, length);
				String missing = (probe.charAt(0) == '0' ? '1' : '0') + probe.substring(1);
				Recorder probed = new Recorder();
				Recorder absent = new Recorder();
				helper.assertValueEqual(BlueprintCommands.info(source(player, probed), library, probe), 0, "préfixe " + probe);
				helper.assertValueEqual(BlueprintCommands.info(source(player, absent), library, missing), 0, "préfixe " + missing);
				helper.assertValueEqual(probed.lines.size(), 1, "une ligne");
				helper.assertValueEqual(Recorder.flatten(probed.lines.getFirst()).replace(" " + probe + "}", " ?}"),
					Recorder.flatten(absent.lines.getFirst()).replace(" " + missing + "}", " ?}"), "même réponse qu'un préfixe inexistant (" + probe + ")");
				helper.assertTrue(Recorder.flatten(probed.lines.getFirst()).endsWith(" " + probe + "}"), "seule la saisie est reprise");
				helper.assertFalse(probed.mentions("Secret"), "aucun nom révélé");
			}
			player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModItems.BLUEPRINT, 1));
			// Règles de l'hôte (dossier partagé) : delete cherche le plan, comme load et info.
			TestHooks.setBlueprintHost(player.getUUID(), true);
			for (String command : new String[] {"load", "info", "delete"}) {
				Recorder recorder = new Recorder();
				CommandSourceStack source = source(player, recorder);
				int result = switch (command) {
					case "load" -> BlueprintCommands.load(source, library, "Secret de B");
					case "info" -> BlueprintCommands.info(source, library, "Secret de B");
					default -> BlueprintCommands.delete(source, library, "Secret de B", true);
				};
				helper.assertValueEqual(result, 0, command);
				helper.assertTrue(recorder.hasKey("command.spacecraft.blueprint.not_found") && recorder.lines.size() == 1, command + " : " + recorder);
			}
			TestHooks.setBlueprintHost(player.getUUID(), false);
			// Joueur distant : delete refuse avant toute recherche, même réponse pour un plan caché et un plan absent.
			Recorder hiddenDelete = new Recorder();
			Recorder missingDelete = new Recorder();
			BlueprintCommands.delete(source(player, hiddenDelete), library, "Secret de B", true);
			BlueprintCommands.delete(source(player, missingDelete), library, "Secret de Z", true);
			helper.assertValueEqual(hiddenDelete.toString(), missingDelete.toString(), "delete distant : même réponse");
			helper.assertTrue(hiddenDelete.hasKey("command.spacecraft.blueprint.delete.remote_denied"), "lecture seule : " + hiddenDelete);
			helper.assertTrue(library.info(hidden.id()).isPresent(), "rien de supprimé");
			helper.assertValueEqual(BlueprintCommands.info(operator(player, new Recorder()), library, id.substring(0, 8)), 1, "l'opérateur le voit");
		} finally {
			TestHooks.setBlueprintHost(player.getUUID(), false);
			ConstructionTests.remove(helper, player);
			ConstructionTests.remove(helper, other);
			deleteFolder(folder);
		}
		helper.succeed();
	}

	/**
	 * Serveur dédié (le serveur de GameTest en est un) : seul un fichier sans auteur est partagé ; le plan d'un auteur jamais venu
	 * dans ce monde reste le sien (dossier commun à tous les mondes). En solo et réseau local : il est partagé.
	 */
	@GameTest(maxTicks = 40)
	public void dedicatedServerSharesOnlyAuthorlessPlans(GameTestHelper helper) throws IOException {
		Path folder = isolatedFolder("dedicated");
		ServerPlayer player = player(helper, "ded", 1);
		try {
			helper.assertTrue(helper.getLevel().getServer().isDedicatedServer(), "serveur de GameTest dédié");
			BlueprintLibrary library = open(helper, folder);
			BlueprintData absent = plan("D'un absent", UUID.randomUUID());
			BlueprintData anonymous = plan("Sans auteur", null);
			save(helper, library, absent);
			save(helper, library, anonymous);
			helper.assertValueEqual(library.relation(player.getUUID(), absent.info()), BlueprintLibrary.Relation.OTHER, "auteur absent : à lui");
			helper.assertValueEqual(library.relation(player.getUUID(), anonymous.info()), BlueprintLibrary.Relation.SHARED, "sans auteur : partagé");
			player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModItems.BLUEPRINT, 1));
			helper.assertValueEqual(BlueprintCommands.load(source(player, new Recorder()), library, "D'un absent"), 0, "plan d'un absent refusé");
			helper.assertValueEqual(BlueprintCommands.load(source(player, new Recorder()), library, "Sans auteur"), 1, "plan sans auteur chargé");
			BlueprintLibrary solo = BlueprintLibrary.open(folder, helper.getLevel().getServer(), false);
			helper.assertValueEqual(solo.relation(player.getUUID(), absent.info()), BlueprintLibrary.Relation.SHARED, "en solo : partagé");
		} finally {
			ConstructionTests.remove(helper, player);
			deleteFolder(folder);
		}
		helper.succeed();
	}

	/**
	 * Quota par joueur ({@code perPlayer} = 2 le temps du test, lot isolé) : un joueur est refusé au troisième plan ; opérateur, il
	 * en est exempté (comme l'hôte d'une partie solo) ; le quota total reste pour tous.
	 */
	@GameTest(environment = QUOTA, maxTicks = 60)
	public void hostAndOperatorsExemptFromPlayerQuota(GameTestHelper helper) throws IOException {
		ShipBlockStorage storage = new ShipBlockStorage();
		storage.setBlockState(BlockPos.ZERO, armor());
		storage.setBlockState(new BlockPos(1, 0, 0), armor());
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(3, 1, 3));
		ServerPlayer player = player(helper, "quot", 1);
		ship.setOwner(player.getUUID(), player.getScoreboardName());
		MinecraftServer server = helper.getLevel().getServer();
		BlueprintLibrary library = BlueprintLibrary.get(server);
		Path folder = isolatedFolder("total");
		List<UUID> saved = new ArrayList<>();
		int perPlayer = BlueprintSettings.perPlayer;
		int total = BlueprintSettings.total;
		try {
			BlueprintSettings.perPlayer = 2;
			for (int i = 0; i < 2; i++) {
				BlueprintCapture.Result result = BlueprintCapture.capture(player, ship, "Quota " + i);
				helper.assertTrue(result.success(), "capture " + i + " : " + result.message().getString());
				saved.add(result.saved().id());
			}
			helper.assertFalse(BlueprintCapture.quotaExempt(player), "joueur non exempté");
			BlueprintCapture.Result refused = BlueprintCapture.capture(player, ship, "Quota 2");
			helper.assertTrue(!refused.success() && refused.message().getContents() instanceof TranslatableContents contents
				&& contents.getKey().equals("message.spacecraft.blueprint.quota_player"), "troisième refusé : " + refused.message());
			server.getPlayerList().op(player.nameAndId(), java.util.Optional.of(LevelBasedPermissionSet.GAMEMASTER), java.util.Optional.empty());
			helper.assertTrue(BlueprintCapture.quotaExempt(player), "opérateur exempté");
			BlueprintCapture.Result exempt = BlueprintCapture.capture(player, ship, "Quota 2");
			helper.assertTrue(exempt.success(), "opérateur : au-delà du quota par joueur : " + exempt.message().getString());
			saved.add(exempt.saved().id());

			BlueprintLibrary isolated = open(helper, folder);
			BlueprintSettings.total = 2;
			helper.assertTrue(isolated.save(plan("T1", player.getUUID()), true) instanceof BlueprintLibrary.SaveResult.Saved, "1");
			helper.assertTrue(isolated.save(plan("T2", player.getUUID()), true) instanceof BlueprintLibrary.SaveResult.Saved, "2");
			helper.assertTrue(isolated.save(plan("T3", player.getUUID()), true) instanceof BlueprintLibrary.SaveResult.Refused r
				&& r.reason() == BlueprintLibrary.Refusal.TOTAL_QUOTA, "quota total : même exempté");
		} finally {
			BlueprintSettings.perPlayer = perPlayer;
			BlueprintSettings.total = total;
			server.getPlayerList().deop(player.nameAndId());
			saved.forEach(library::delete);
			ConstructionTests.remove(helper, player);
			ship.discard();
			deleteFolder(folder);
		}
		helper.succeed();
	}

	/**
	 * Collisions de nom : deux fichiers au même nom à la forme Unicode près (NFC « É », NFD « E + accent ») coexistent sous NTFS ;
	 * l'un est indexé, l'autre signalé (jamais de remplacement silencieux) ; l'un supprimé, l'autre prend la place.
	 */
	@GameTest(maxTicks = 40)
	public void nameCollisionsReported(GameTestHelper helper) throws IOException {
		Path folder = isolatedFolder("collision");
		try {
			BlueprintData composed = plan("Éclair", null);
			BlueprintData decomposed = plan("Éclair bis", null);
			Path nfc = folder.resolve("Éclair.nbt");
			Path nfd = folder.resolve("Éclair.nbt");
			writeByHand(BlueprintFiles.encode(composed), nfc);
			writeByHand(BlueprintFiles.encode(decomposed), nfd);
			long count;
			try (Stream<Path> files = Files.list(folder)) {
				count = files.count();
			}
			if (count < 2) {
				SpaceCraft.LOGGER.warn("Test : le système de fichiers confond les formes NFC et NFD ; collision non testable ici");
				helper.succeed();
				return;
			}
			BlueprintLibrary library = open(helper, folder);
			helper.assertValueEqual(library.index().size(), 1, "un seul indexé");
			helper.assertValueEqual(library.ignored().size(), 1, "l'autre signalé");
			BlueprintLibrary.Ignored collided = library.ignored().getFirst();
			helper.assertValueEqual(collided.problem(), BlueprintFiles.Problem.NAME_COLLISION, "collision de nom");
			UUID holder = library.index().entries().getFirst().id();
			Files.delete(holder.equals(composed.id()) ? nfc : nfd);
			library.refresh();
			helper.assertValueEqual(library.index().size(), 1, "l'autre prend la place");
			helper.assertTrue(!library.index().entries().getFirst().id().equals(holder), "c'est bien l'autre plan");
			helper.assertValueEqual(library.ignored().size(), 0, "plus de collision");
		} finally {
			deleteFolder(folder);
		}
		helper.succeed();
	}

	/**
	 * Plan nommé comme un fichier : « X.nbt » (fichier {@code X.nbt.nbt}) et « X » (fichier {@code X.nbt}) se désignent chacun
	 * par leur texte exact. Un fichier déposé à la main sous le nom visé n'est jamais écrasé.
	 */
	@GameTest(maxTicks = 40)
	public void planNamedLikeAFile(GameTestHelper helper) throws IOException {
		Path folder = isolatedFolder("suffix");
		BlueprintLibrary library = open(helper, folder);
		ServerPlayer player = player(helper, "suff", 1);
		try {
			BlueprintData withSuffix = plan("X.nbt", player.getUUID());
			BlueprintData plain = plan("X", player.getUUID());
			helper.assertValueEqual(save(helper, library, withSuffix), "X.nbt.nbt", "fichier du plan « X.nbt »");
			helper.assertValueEqual(save(helper, library, plain), "X.nbt", "fichier du plan « X »");
			Recorder recorder = new Recorder();
			for (Object[] probe : new Object[][] {{"X.nbt", withSuffix}, {"X", plain}, {"X.nbt.nbt", withSuffix}}) {
				player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModItems.BLUEPRINT, 1));
				helper.assertValueEqual(BlueprintCommands.load(source(player, recorder), library, (String) probe[0]), 1, "load " + probe[0]);
				helper.assertValueEqual(BlueprintItem.ref(player.getMainHandItem()).id(), ((BlueprintData) probe[1]).id(), "plan désigné par " + probe[0]);
			}
			Files.writeString(folder.resolve("Déposé.nbt"), "fichier d'un joueur");
			helper.assertValueEqual(save(helper, library, plan("Déposé", player.getUUID())), "Déposé (2).nbt", "nom suivant");
			helper.assertValueEqual(Files.readString(folder.resolve("Déposé.nbt")), "fichier d'un joueur", "fichier existant intact");
		} finally {
			ConstructionTests.remove(helper, player);
			deleteFolder(folder);
		}
		helper.succeed();
	}

	/**
	 * Créatif, inventaire plein, pile de deux plans vierges : {@code /blueprint load} lâche le plan écrit au sol au lieu de le
	 * perdre ({@code Inventory#add} détruit en créatif ce qui ne rentre pas) ; un vierge reste en main.
	 */
	@GameTest(maxTicks = 40)
	public void creativeFullInventoryDropsWrittenPlan(GameTestHelper helper) throws IOException {
		Path folder = isolatedFolder("creative");
		BlueprintLibrary library = open(helper, folder);
		ServerPlayer player = ConstructionTests.player(helper, GameType.CREATIVE, new BlockPos(2, 1, 2), "crea-" + suffix());
		try {
			BlueprintData mine = plan("Créatif", player.getUUID());
			save(helper, library, mine);
			for (int slot = 0; slot < player.getInventory().getNonEquipmentItems().size(); slot++) {
				player.getInventory().setItem(slot, new ItemStack(Items.STONE, 64));
			}
			player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModItems.BLUEPRINT, 2));
			helper.assertValueEqual(BlueprintCommands.load(source(player, new Recorder()), library, "Créatif"), 1, "chargé");
			helper.assertTrue(player.getMainHandItem().getCount() == 1 && BlueprintItem.ref(player.getMainHandItem()) == null, "un vierge en main");
			List<net.minecraft.world.entity.item.ItemEntity> dropped = helper.getLevel().getEntitiesOfClass(net.minecraft.world.entity.item.ItemEntity.class,
				player.getBoundingBox().inflate(4.0), item -> BlueprintItem.ref(item.getItem()) != null && BlueprintItem.ref(item.getItem()).id().equals(mine.id()));
			helper.assertValueEqual(dropped.size(), 1, "plan écrit lâché au sol, pas perdu");
			dropped.forEach(net.minecraft.world.entity.Entity::discard);
		} finally {
			ConstructionTests.remove(helper, player);
			deleteFolder(folder);
		}
		helper.succeed();
	}

	/**
	 * Plan introuvable dans un petit dossier : la relecture synchrone relit au plus {@value BlueprintLibrary#SYNC_READ_BUDGET}
	 * fichiers nouveaux sur le fil du serveur, le reste en tâche de fond.
	 */
	@GameTest(maxTicks = 300)
	public void missRefreshReadsBoundedFiles(GameTestHelper helper) throws IOException {
		Path folder = isolatedFolder("budget");
		BlueprintLibrary library = open(helper, folder);
		int files = BlueprintLibrary.SYNC_READ_BUDGET * 2 + 8;
		for (int i = 0; i < files; i++) {
			writeByHand(BlueprintFiles.encode(plan("Lot " + i, null)), folder.resolve("Lot " + i + ".nbt"));
		}
		helper.startSequence()
			.thenExecute(() -> {
				// Relecture synchrone d'un plan introuvable : une fois toutes les 2 s réelles (ouverture comprise) ; levée pour le test.
				library.allowMissRefreshNow();
				helper.assertTrue(library.read(UUID.randomUUID()) instanceof BlueprintLibrary.ReadResult.Missing, "introuvable");
				int indexed = library.index().size();
				helper.assertTrue(indexed > 0 && indexed <= BlueprintLibrary.SYNC_READ_BUDGET, "lectures synchrones bornées : " + indexed);
			})
			.thenWaitUntil(() -> helper.assertValueEqual(library.index().size(), files, "le reste relu en tâche de fond"))
			.thenExecute(() -> deleteFolder(folder))
			.thenSucceed();
	}
}
