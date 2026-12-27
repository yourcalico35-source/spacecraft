package com.spacecraft.test;

import com.mojang.authlib.GameProfile;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.spacecraft.grid.construction.MultiCellBlock;
import com.spacecraft.SpaceCraft;
import com.spacecraft.api.BlueprintMarketApi;
import com.spacecraft.blueprint.BlueprintData;
import com.spacecraft.blueprint.BlueprintFiles;
import com.spacecraft.blueprint.BlueprintIds;
import com.spacecraft.blueprint.BlueprintItem;
import com.spacecraft.blueprint.BlueprintLibrary;
import com.spacecraft.blueprint.BlueprintPrinter;
import com.spacecraft.blueprint.BlueprintRef;
import com.spacecraft.blueprint.BlueprintSettings;
import com.spacecraft.blueprint.ProtectedBlueprints;
import com.spacecraft.blueprint.BlueprintTransform;
import com.spacecraft.blueprint.ProjectorBlockEntity;
import com.spacecraft.blueprint.UploadedBlueprints;
import com.spacecraft.content.block.FacingRollBlock;
import com.spacecraft.content.block.door.DoorHalf;
import com.spacecraft.content.block.door.SlidingDoorBlock;
import com.spacecraft.content.item.HandToolItem;
import com.spacecraft.content.item.ToolTarget;
import com.spacecraft.content.item.ToolTargets;
import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.block.mech.JointHeadBlock;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.content.blockentity.CargoContainerBlockEntity;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.content.blockentity.mech.JointBaseBlockEntity;
import com.spacecraft.content.blockentity.power.ReactorBlockEntity;
import com.spacecraft.core.OreType;
import com.spacecraft.core.TestHooks;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.ModDataComponents;
import com.spacecraft.registry.ModItems;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.ShipSettings;
import com.spacecraft.ship.grid.ShipBlockEntityHost;
import com.spacecraft.ship.interact.ShipProtection;
import com.spacecraft.ship.limit.ShipLimits;
import com.spacecraft.ship.math.AxisRotation;
import com.spacecraft.network.payload.ShipContentsPayload;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.space.orbit.LevelOccupancyProbe;
import com.spacecraft.test.TestPlayers.Probe;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import it.unimi.dsi.fastutil.longs.LongSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.Collectors;
import net.fabricmc.fabric.api.entity.FakePlayer;
import net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.commands.CommandSource;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.gametest.framework.GameTestSequence;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.PlainTextContents;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.permissions.LevelBasedPermissionSet;
import net.minecraft.world.Container;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.Logger;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.LoggerConfig;
import org.apache.logging.log4j.core.config.Property;
import org.jspecify.annotations.Nullable;

/**
 * Impression d'un plan ({@code /spacecraft blueprint print}, P9_DESIGN §9.10) : un joueur en mode créatif, opérateur ou non, fait
 * apparaître d'un coup le vaisseau d'un plan auquel il a droit. Refus : survie, aventure, spectateur (même opérateur) ; console, bloc de
 * commande, faux joueur, {@code /execute as} lancé par une autre source ; plan d'autrui (« introuvable »), copie protégée de l'hôtel des
 * ventes (même opérateur) ; place occupée (bloc, vaisseau, entité), chunk non chargé, hors du monde, près de la Terre ; limite de
 * vaisseaux, tailles réglables ; délai de 5 s. Vaisseau imprimé : complet, vide, au joueur, têtes d'articulation offertes ; dans l'espace,
 * en Y local. Chaque impression va au journal. Un refus ne touche ni au monde, ni aux entités, ni aux autres vaisseaux.
 *
 * <p>Les commandes passent par le vrai répartiteur (texte tapé), sur la source de commande du joueur : c'est elle qui identifie le
 * demandeur. Les messages sont lus chez les joueurs de test ({@link Probe}) ; ceux de la console, par un enregistreur.
 */
public class BlueprintPrintGameTests {
	private static final String NO_GRAVITY = TopologyTests.NO_GRAVITY;
	private static final String CLEARANCE = "spacecraft-test:earth_clearance";
	private static final String SHIP_PERF = TopologyTests.SHIP_PERF;
	static final String PRINT = "command.spacecraft.blueprint.print.";
	private static final String NOT_FOUND = "command.spacecraft.blueprint.not_found";
	private static final String LIMIT_REACHED = "message.spacecraft.ship.limit.reached";
	static final String COMMAND = "spacecraft blueprint print";

	// --- Aides -----------------------------------------------------------------------------------------------

	private static String suffix() {
		return UUID.randomUUID().toString().substring(0, 6);
	}

	private static MinecraftServer server(GameTestHelper helper) {
		return helper.getLevel().getServer();
	}

	/** Nom de plan sans espace (argument non cité) et unique. */
	private static String planName(String prefix) {
		return prefix + "_" + suffix();
	}

	/** Pont 3 × 1 × 3 d'armure légère, petit cargo tourné vers le nord au-dessus du centre : 10 blocs, boîte 3 × 2 × 3, un creux en (0, 1, 0). */
	static ShipBlockStorage deck() {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, BlockPos.ZERO, new BlockPos(2, 0, 2), TopologyTests.armor());
		storage.setBlockState(new BlockPos(1, 1, 1), ModBlocks.SMALL_CARGO_CONTAINER.defaultBlockState().setValue(SEBlock.FACING, Direction.NORTH));
		return storage;
	}

	static BlueprintData plan(String name, @Nullable UUID author, ShipBlockStorage storage) {
		return BlueprintData.capture(UUID.randomUUID(), name, author, author == null ? "" : "Testeur", System.currentTimeMillis(), storage,
			state -> false);
	}

	private static byte[] bytes(BlueprintData data) {
		try {
			return BlueprintFiles.encodeTransfer(data);
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}

	/** Plan rangé au dépôt des envois au nom de {@code owner}, sous son identifiant dérivé, comme un envoi d'un joueur distant. */
	static BlueprintData uploaded(GameTestHelper helper, Scene scene, UUID owner, BlueprintData source) {
		BlueprintData data = source.withId(BlueprintIds.uploadId(owner, bytes(source)));
		UploadedBlueprints.StoreResult result = UploadedBlueprints.get(server(helper)).store(owner, data, bytes(data));
		helper.assertTrue(result instanceof UploadedBlueprints.StoreResult.Stored, "plan envoyé rangé : " + result);
		scene.onClose(() -> UploadedBlueprints.get(server(helper)).remove(data.id()));
		return data;
	}

	/** Plan enregistré dans la bibliothèque du serveur (dossier de test), supprimé à la fermeture. */
	private static BlueprintData saved(GameTestHelper helper, Scene scene, BlueprintData data) {
		BlueprintLibrary library = BlueprintLibrary.get(server(helper));
		BlueprintLibrary.SaveResult result = library.save(data);
		helper.assertTrue(result instanceof BlueprintLibrary.SaveResult.Saved, "plan « " + data.name() + " » non enregistré : " + result);
		scene.onClose(() -> library.delete(data.id()));
		return data;
	}

	static ItemStack written(BlueprintData data) {
		ItemStack stack = new ItemStack(ModItems.BLUEPRINT);
		stack.set(ModDataComponents.BLUEPRINT, new BlueprintRef(data.id(), data.name(), data.blockCount()));
		return stack;
	}

	static void hold(ServerPlayer player, ItemStack stack) {
		player.setItemInHand(InteractionHand.MAIN_HAND, stack);
	}

	/** Commande tapée sur cette source : résultat du répartiteur, −1 pour une erreur de syntaxe. */
	static int run(CommandSourceStack source, String command) {
		try {
			return source.getServer().getCommands().getDispatcher().execute(command, source);
		} catch (CommandSyntaxException e) {
			return -1;
		}
	}

	/** Commande passée par la file vanilla ({@code /execute} compris), comme un joueur qui la tape. */
	private static void perform(CommandSourceStack source, String command) {
		source.getServer().getCommands().performPrefixedCommand(source, command);
	}

	static String at(BlockPos pos) {
		return pos.getX() + " " + pos.getY() + " " + pos.getZ();
	}

	static Set<UUID> ships(ServerLevel level) {
		return ShipManager.get(level).ships().stream().map(ShipEntity::getUUID).collect(Collectors.toSet());
	}

	/** Vaisseaux chargés du niveau absents de {@code before}. */
	static List<ShipEntity> created(ServerLevel level, Set<UUID> before) {
		return ShipManager.get(level).ships().stream().filter(ship -> !before.contains(ship.getUUID()) && !ship.isRemoved()).toList();
	}

	private static ShipEntity onlyCreated(GameTestHelper helper, Scene scene, ServerLevel level, Set<UUID> before, String what) {
		List<ShipEntity> fresh = created(level, before);
		helper.assertValueEqual(fresh.size(), 1, what + " : vaisseaux créés");
		return scene.keep(fresh.getFirst());
	}

	static void assertNoneCreated(GameTestHelper helper, ServerLevel level, Set<UUID> before, String what) {
		List<ShipEntity> fresh = created(level, before);
		fresh.forEach(ShipEntity::discard);
		helper.assertTrue(fresh.isEmpty(), what + " : vaisseau créé malgré le refus (" + fresh.size() + ")");
	}

	/** Le joueur a reçu un message de clé {@code key} (à n'importe quelle profondeur : {@code sendFailure} emballe le message). */
	static void assertTold(GameTestHelper helper, Probe player, String key, String what) {
		helper.assertTrue(player.told(key), what + " : message « " + key + " » attendu, reçus : " + describe(player.messages));
	}

	static String describe(List<Component> messages) {
		return messages.stream().map(BlueprintPrintGameTests::flatten).collect(Collectors.joining(" | "));
	}

	private static String flatten(Component component) {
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

	/** Premier élément de clé {@code key} dans les messages reçus (arguments et suites compris), ou null. */
	static @Nullable TranslatableContents find(List<Component> messages, String key) {
		for (Component message : messages) {
			TranslatableContents found = ShipLimitGameTests.find(message, key);
			if (found != null) {
				return found;
			}
		}
		return null;
	}

	/** Messages reçus par une source de commande qui n'est pas un joueur (console, bloc de commande). */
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

		boolean hasKey(String key) {
			return lines.stream().anyMatch(line -> TestPlayers.hasKey(line, key));
		}

		@Override
		public String toString() {
			return describe(lines);
		}
	}

	/** Lignes du journal du mod qui contiennent {@code marker}, relevées pendant {@code body}. */
	private static List<String> logged(String marker, Runnable body) {
		List<String> lines = new CopyOnWriteArrayList<>();
		String name = SpaceCraft.LOGGER.getName();
		Logger logger = (Logger) LogManager.getLogger(name);
		LoggerConfig config = logger.getContext().getConfiguration().getLoggerConfig(name);
		AbstractAppender appender = new AbstractAppender("spacecraft-blueprint-print-" + suffix(), null, null, true, Property.EMPTY_ARRAY) {
			@Override
			public void append(LogEvent event) {
				String message = event.getMessage().getFormattedMessage();
				if (name.equals(event.getLoggerName()) && message.contains(marker)) {
					lines.add(message);
				}
			}
		};
		appender.start();
		config.addAppender(appender, null, null);
		try {
			body.run();
		} finally {
			config.removeAppender(appender.getName());
			appender.stop();
		}
		return lines;
	}

	/** Mise en place d'un test : joueurs, vaisseaux et nettoyages faits à la fin, quoi qu'il arrive. */
	static final class Scene {
		private final GameTestHelper helper;
		private final List<ServerPlayer> players = new ArrayList<>();
		private final List<ShipEntity> ships = new ArrayList<>();
		private final List<Runnable> cleanups = new ArrayList<>();
		private boolean closed;

		Scene(GameTestHelper helper) {
			this.helper = helper;
		}

		Probe player(String prefix, GameType mode, BlockPos feet, boolean operator) {
			Probe player = TestPlayers.probe(helper, mode, feet, TestPlayers.validName(prefix), operator);
			players.add(player);
			return player;
		}

		ShipEntity keep(ShipEntity ship) {
			ships.add(ship);
			return ship;
		}

		void onClose(Runnable cleanup) {
			cleanups.add(cleanup);
		}

		void close() {
			if (closed) {
				return;
			}
			closed = true;
			for (int i = cleanups.size() - 1; i >= 0; i--) {
				cleanups.get(i).run();
			}
			for (ShipEntity ship : ships) {
				if (!ship.isRemoved()) {
					ship.discard();
				}
			}
			for (ServerPlayer player : players) {
				TestPlayers.disconnect(helper, player);
			}
		}

		/** Test synchrone : corps, fermeture quoi qu'il arrive, réussite. */
		void once(Runnable body) {
			try {
				body.run();
			} finally {
				close();
			}
			helper.succeed();
		}

		/**
		 * Étape d'une séquence : la scène est fermée si elle échoue (sinon à la fin de la séquence). Une séquence ne s'arrête pas à
		 * l'échec d'une étape : les suivantes, scène fermée, ne font rien (le premier échec reste celui qui est rapporté).
		 */
		Runnable guard(Runnable step) {
			return () -> {
				if (closed) {
					return;
				}
				try {
					step.run();
				} catch (RuntimeException | Error e) {
					close();
					throw e;
				}
			};
		}

		/**
		 * Étapes jouées à {@code gap} ticks l'une de l'autre (au plus une impression par tick et par demandeur, et un délai de 1 s
		 * pour un joueur ordinaire dès que son plan est résolu), puis fermeture et réussite.
		 */
		void steps(int gap, Runnable... steps) {
			GameTestSequence sequence = helper.startSequence();
			for (int i = 0; i < steps.length; i++) {
				sequence = i == 0 ? sequence.thenExecute(guard(steps[i])) : sequence.thenExecuteAfter(gap, guard(steps[i]));
			}
			sequence.thenExecute(this::close).thenSucceed();
		}
	}

	/** Délai d'un joueur ordinaire après un plan résolu, plus une marge d'un tick. */
	private static final int AFTER_SHORT_DELAY = 21;

	// --- 1. Mode de jeu ------------------------------------------------------------------------------------------------

	/**
	 * Survie, aventure et spectateur refusés ({@code creative_only}), même pour un opérateur et même avec une source élevée au niveau
	 * des maîtres du jeu : aucun vaisseau créé, l'objet tenu ne change pas.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 20)
	public void survivalAdventureSpectatorRefused(GameTestHelper helper) {
		Scene scene = new Scene(helper);
		scene.once(() -> {
			ServerLevel level = helper.getLevel();
			Object[][] cases = {
				{GameType.SURVIVAL, false, false, "survie"},
				{GameType.ADVENTURE, false, false, "aventure"},
				{GameType.SURVIVAL, true, false, "survie, opérateur"},
				{GameType.SURVIVAL, false, true, "survie, source élevée"},
				{GameType.SPECTATOR, true, false, "spectateur, opérateur"}};
			for (Object[] c : cases) {
				Probe player = scene.player("mode", (GameType) c[0], new BlockPos(1, 1, 1), (Boolean) c[1]);
				BlueprintData data = uploaded(helper, scene, player.getUUID(), plan(planName("Mode"), player.getUUID(), deck()));
				ItemStack held = written(data);
				hold(player, held);
				CommandSourceStack source = player.createCommandSourceStack();
				if ((Boolean) c[2]) {
					source = source.withPermission(LevelBasedPermissionSet.GAMEMASTER);
				}
				Set<UUID> before = ships(level);
				helper.assertValueEqual(run(source, COMMAND), 0, c[3] + " : résultat");
				helper.assertValueEqual(run(source, COMMAND + " hand " + at(helper.absolutePos(new BlockPos(4, 0, 4)))), 0, c[3] + " : avec position");
				assertTold(helper, player, PRINT + "creative_only", (String) c[3]);
				assertNoneCreated(helper, level, before, (String) c[3]);
				helper.assertTrue(ItemStack.matches(held, player.getMainHandItem()), c[3] + " : objet tenu changé");
			}
		});
	}

	// --- 2. Console, bloc de commande, faux joueur ------------------------------------------------------------------------

	/**
	 * Seul un joueur imprime ({@code player_only}) : console en appel direct, console qui lance {@code execute as <joueur créatif>},
	 * source d'un bloc de commande (source qui n'est pas celle du joueur, entité du joueur gardée), faux joueur créatif d'un autre mod.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 20)
	public void consoleAndCommandBlockRefused(GameTestHelper helper) {
		Scene scene = new Scene(helper);
		scene.once(() -> {
			ServerLevel level = helper.getLevel();
			MinecraftServer server = server(helper);
			Probe creative = scene.player("crea", GameType.CREATIVE, new BlockPos(1, 1, 1), true);
			BlueprintData data = uploaded(helper, scene, creative.getUUID(), plan(planName("Console"), creative.getUUID(), deck()));
			hold(creative, written(data));
			Set<UUID> before = ships(level);
			String support = at(helper.absolutePos(new BlockPos(4, 0, 4)));

			Recorder console = new Recorder();
			CommandSourceStack consoleSource = server.createCommandSourceStack().withSource(console).withLevel(level);
			helper.assertValueEqual(run(consoleSource, COMMAND + " hand " + support), 0, "console");
			helper.assertTrue(console.hasKey(PRINT + "player_only"), "console : " + console);

			Recorder viaExecute = new Recorder();
			perform(server.createCommandSourceStack().withSource(viaExecute).withLevel(level),
				"execute as " + creative.getUUID() + " run " + COMMAND + " hand " + support);
			helper.assertTrue(viaExecute.hasKey(PRINT + "player_only"), "console, execute as : " + viaExecute);

			Recorder commandBlock = new Recorder();
			helper.assertValueEqual(run(creative.createCommandSourceStack().withSource(commandBlock), COMMAND + " hand " + support), 0, "bloc de commande");
			helper.assertTrue(commandBlock.hasKey(PRINT + "player_only"), "bloc de commande : " + commandBlock);
			helper.assertValueEqual(run(creative.createCommandSourceStack().withSource(CommandSource.NULL), COMMAND), 0, "source muette");

			List<Component> fakeMessages = new ArrayList<>();
			FakePlayer fake = new FakePlayer(level, new GameProfile(UUID.randomUUID(), "faux-" + suffix())) {
				@Override
				public GameType gameMode() {
					return GameType.CREATIVE;
				}

				@Override
				public void sendSystemMessage(Component message, boolean overlay) {
					fakeMessages.add(message);
				}
			};
			fake.setPos(Vec3.atBottomCenterOf(helper.absolutePos(new BlockPos(1, 1, 3))));
			hold(fake, written(data));
			helper.assertValueEqual(run(fake.createCommandSourceStack(), COMMAND + " hand " + support), 0, "faux joueur");
			helper.assertTrue(fakeMessages.stream().anyMatch(message -> TestPlayers.hasKey(message, PRINT + "player_only")),
				"faux joueur : " + describe(fakeMessages));

			assertNoneCreated(helper, level, before, "sources refusées");
			helper.assertTrue(creative.messages.stream().noneMatch(message -> TestPlayers.hasKey(message, PRINT + "done")), "rien imprimé");
		});
	}

	/**
	 * Seuls le joueur qui tape la commande et ses propres droits comptent. Refusés : fonction de récompense de progrès (pile muette élevée
	 * au niveau des maîtres du jeu, comme {@code AdvancementRewards}), {@code /function} lancé par un opérateur (pile muette), joueur
	 * absent de la liste des joueurs (PNJ d'un autre mod). Pile élevée sans être muette : les droits du joueur seuls (le plan d'un autre
	 * reste « introuvable »).
	 */
	@GameTest(environment = NO_GRAVITY, structure = TopologyTests.WIDE, maxTicks = 20)
	public void onlyTheTypingPlayerWithHisOwnRights(GameTestHelper helper) {
		Scene scene = new Scene(helper);
		scene.once(() -> {
			ServerLevel level = helper.getLevel();
			MinecraftServer server = server(helper);
			Set<UUID> before = ships(level);

			Probe rewarded = scene.player("recomp", GameType.CREATIVE, new BlockPos(1, 1, 1), false);
			hold(rewarded, written(uploaded(helper, scene, rewarded.getUUID(), plan(planName("Recompense"), rewarded.getUUID(), deck()))));
			List<String> silent = logged("Impression refusée", () -> helper.assertValueEqual(run(rewarded.createCommandSourceStack()
				.withSuppressedOutput().withPermission(LevelBasedPermissionSet.GAMEMASTER), COMMAND + " hand "
				+ at(helper.absolutePos(new BlockPos(5, -1, 5)))), 0, "fonction de récompense"));
			helper.assertTrue(silent.size() == 1 && silent.getFirst().contains(rewarded.getScoreboardName()), "refus muet au journal : " + silent);
			assertNoneCreated(helper, level, before, "fonction de récompense");

			Probe functionOp = scene.player("fonction", GameType.CREATIVE, new BlockPos(1, 1, 3), true);
			hold(functionOp, written(uploaded(helper, scene, functionOp.getUUID(), plan(planName("Fonction"), functionOp.getUUID(), deck()))));
			helper.assertValueEqual(run(functionOp.createCommandSourceStack().withSuppressedOutput(),
				COMMAND + " hand " + at(helper.absolutePos(new BlockPos(11, -1, 5)))), 0, "/function d'un opérateur");
			assertNoneCreated(helper, level, before, "/function d'un opérateur");

			Probe other = scene.player("autrui", GameType.SURVIVAL, new BlockPos(14, 1, 1), false);
			BlueprintData ofOther = saved(helper, scene, plan(planName("Autrui"), other.getUUID(), deck()));
			Probe elevated = scene.player("eleve", GameType.CREATIVE, new BlockPos(1, 1, 5), false);
			helper.assertValueEqual(run(elevated.createCommandSourceStack().withPermission(LevelBasedPermissionSet.GAMEMASTER),
				COMMAND + " " + ofOther.name() + " " + at(helper.absolutePos(new BlockPos(5, -1, 11)))), 0, "pile élevée");
			assertTold(helper, elevated, NOT_FOUND, "pile élevée : plan d'autrui");
			assertNoneCreated(helper, level, before, "pile élevée");

			List<Component> heard = new CopyOnWriteArrayList<>();
			ServerPlayer ghost = new ServerPlayer(server, level, new GameProfile(UUID.randomUUID(), TestPlayers.validName("horsliste")),
				ClientInformation.createDefault()) {
				@Override
				public GameType gameMode() {
					return GameType.CREATIVE;
				}

				@Override
				public void sendSystemMessage(Component message, boolean overlay) {
					heard.add(message);
				}
			};
			ghost.setPos(Vec3.atBottomCenterOf(helper.absolutePos(new BlockPos(8, 1, 8))));
			hold(ghost, written(uploaded(helper, scene, ghost.getUUID(), plan(planName("Fantome"), ghost.getUUID(), deck()))));
			helper.assertValueEqual(run(ghost.createCommandSourceStack(), COMMAND + " hand " + at(helper.absolutePos(new BlockPos(11, -1, 11)))), 0,
				"hors de la liste des joueurs");
			helper.assertTrue(heard.stream().anyMatch(message -> TestPlayers.hasKey(message, PRINT + "player_only")),
				"hors de la liste des joueurs : " + describe(heard));
			assertNoneCreated(helper, level, before, "hors de la liste des joueurs");
		});
	}

	// --- 3. /execute as ------------------------------------------------------------------------------------------------

	/**
	 * {@code /execute as} : seul compte le joueur qui a tapé la commande. A, opérateur et créatif, lance {@code execute as <B en survie>} :
	 * le plan de la main de A est imprimé, A en est le propriétaire. A, opérateur en survie, lance {@code execute as <B créatif>} :
	 * refus {@code creative_only}.
	 */
	@GameTest(environment = NO_GRAVITY, structure = TopologyTests.WIDE, maxTicks = 20)
	public void executeAsCountsSourcePlayer(GameTestHelper helper) {
		Scene scene = new Scene(helper);
		scene.once(() -> {
			ServerLevel level = helper.getLevel();
			Probe a = scene.player("exa", GameType.CREATIVE, new BlockPos(1, 1, 1), true);
			Probe b = scene.player("exb", GameType.SURVIVAL, new BlockPos(14, 1, 1), false);
			ShipBlockStorage bigger = deck();
			bigger.setBlockState(new BlockPos(0, 1, 0), TopologyTests.armor());
			BlueprintData planA = uploaded(helper, scene, a.getUUID(), plan(planName("PlanA"), a.getUUID(), deck()));
			BlueprintData planB = uploaded(helper, scene, b.getUUID(), plan(planName("PlanB"), b.getUUID(), bigger));
			hold(a, written(planA));
			hold(b, written(planB));
			Set<UUID> before = ships(level);
			perform(a.createCommandSourceStack(), "execute as " + b.getUUID() + " run " + COMMAND + " hand " + at(helper.absolutePos(new BlockPos(4, -1, 8))));
			ShipEntity ship = onlyCreated(helper, scene, level, before, "execute as B par A");
			helper.assertValueEqual(ship.owner(), a.getUUID(), "propriétaire : le joueur qui a tapé la commande");
			helper.assertValueEqual(ship.getStorage().blockCount(), planA.blockCount(), "plan tiré de la main de A");
			assertTold(helper, a, PRINT + "done", "A informé");
			helper.assertFalse(b.told(PRINT + "done"), "B n'est pas le demandeur");

			Probe c = scene.player("exc", GameType.SURVIVAL, new BlockPos(1, 1, 14), true);
			Probe d = scene.player("exd", GameType.CREATIVE, new BlockPos(14, 1, 14), false);
			BlueprintData planC = uploaded(helper, scene, c.getUUID(), plan(planName("PlanC"), c.getUUID(), deck()));
			BlueprintData planD = uploaded(helper, scene, d.getUUID(), plan(planName("PlanD"), d.getUUID(), deck()));
			hold(c, written(planC));
			hold(d, written(planD));
			Set<UUID> beforeC = ships(level);
			perform(c.createCommandSourceStack(), "execute as " + d.getUUID() + " run " + COMMAND + " hand " + at(helper.absolutePos(new BlockPos(10, -1, 8))));
			assertTold(helper, c, PRINT + "creative_only", "C en survie");
			assertNoneCreated(helper, level, beforeC, "C en survie");
		});
	}

	// --- 4. Impression ---------------------------------------------------------------------------------------------------

	/**
	 * Joueur créatif non opérateur, son propre envoi en main, {@code print} sans argument : vaisseau de 10 blocs devant lui (deux
	 * cases libres, centré, bas au Y des pieds), tous les paliers complets, aucun état de construction ni contenu, à lui, nommé
	 * comme le plan ; le joueur reste où il était (aucune poussée du garde des coques) ; une ligne au journal. Un second joueur imprime
	 * un plan de la bibliothèque par son nom, posé sur une case d'appui avec un quart de tour : boîte attendue, cargo tourné vers l'est.
	 */
	@GameTest(environment = NO_GRAVITY, structure = TopologyTests.WIDE, maxTicks = 40)
	public void creativeNonOperatorPrints(GameTestHelper helper) {
		Scene scene = new Scene(helper);
		ServerLevel level = helper.getLevel();
		Probe player = scene.player("crea", GameType.CREATIVE, new BlockPos(3, 1, 1), false);
		Probe second = scene.player("crea2", GameType.CREATIVE, new BlockPos(13, 1, 1), false);
		BlueprintData data = uploaded(helper, scene, player.getUUID(), plan(planName("Chasseur"), player.getUUID(), deck()));
		BlueprintData named = saved(helper, scene, plan(planName("Fregate"), second.getUUID(), deck()));
		hold(player, written(data));
		Vec3 feetBefore = player.position();
		BlockPos feet = player.blockPosition();
		scene.steps(2, () -> {
			Set<UUID> before = ships(level);
			List<String> lines = logged("Impression", () -> helper.assertValueEqual(run(player.createCommandSourceStack(), COMMAND), 1, "résultat"));
			ShipEntity ship = onlyCreated(helper, scene, level, before, "impression");
			ShipBlockStorage storage = ship.getStorage();
			helper.assertValueEqual(storage.blockCount(), data.blockCount(), "blocs");
			int[] incomplete = {0};
			storage.forEachBlock((x, y, z, state) -> {
				if (state.hasProperty(BuildStage.PROPERTY) && BuildStage.of(state) != BuildStage.COMPLETE) {
					incomplete[0]++;
				}
			});
			helper.assertValueEqual(incomplete[0], 0, "paliers incomplets");
			helper.assertValueEqual(storage.constructionCount(), 0, "états de construction");
			helper.assertValueEqual(storage.blockEntityCount(), 0, "contenus de block entity");
			helper.assertValueEqual(ship.owner(), player.getUUID(), "propriétaire");
			helper.assertTrue(ship.getCustomName() != null && ship.getCustomName().getString().equals(data.name()), "nom : " + ship.getCustomName());
			// Devant lui (lacet 0 : sud) : x centré, deux cases libres, bas au Y des pieds.
			AABB box = ship.getWorldBounds();
			AABB expected = new AABB(feet.getX() - 1, feet.getY(), feet.getZ() + 3, feet.getX() + 2, feet.getY() + 2, feet.getZ() + 6);
			helper.assertTrue(box.minX == expected.minX && box.minY == expected.minY && box.minZ == expected.minZ && box.maxX == expected.maxX
				&& box.maxY == expected.maxY && box.maxZ == expected.maxZ, "boîte " + box + ", attendue " + expected);
			helper.assertFalse(box.intersects(player.getBoundingBox()), "joueur dans la boîte");
			helper.assertTrue(player.told(PRINT + "done"), "message : " + describe(player.messages));
			helper.assertValueEqual(lines.size(), 1, "une ligne au journal : " + lines);
			helper.assertTrue(lines.getFirst().contains(player.getScoreboardName()) && lines.getFirst().contains(data.id().toString())
				&& lines.getFirst().contains(ship.getUUID().toString()), "ligne du journal : " + lines.getFirst());
		}, () -> {
			helper.assertTrue(player.position().distanceTo(feetBefore) < 1.0e-9, "joueur déplacé : " + feetBefore + " → " + player.position());
			BlockPos support = helper.absolutePos(new BlockPos(12, 0, 10));
			Set<UUID> before = ships(level);
			helper.assertValueEqual(run(second.createCommandSourceStack(), COMMAND + " " + named.name() + " " + at(support) + " clockwise_90"), 1,
				"impression par le nom, quart de tour");
			ShipEntity ship = onlyCreated(helper, scene, level, before, "impression tournée");
			AABB box = ship.getWorldBounds();
			helper.assertTrue(box.minX == support.getX() - 1 && box.minY == support.getY() + 1 && box.minZ == support.getZ() - 1
				&& box.maxX == support.getX() + 2 && box.maxY == support.getY() + 3 && box.maxZ == support.getZ() + 2, "boîte tournée " + box);
			BlockState cargo = ship.getStorage().getBlockState(new BlockPos(1, 1, 1));
			helper.assertTrue(cargo.is(ModBlocks.SMALL_CARGO_CONTAINER) && cargo.getValue(SEBlock.FACING) == Direction.EAST,
				"cargo tourné vers l'est : " + cargo);
			helper.assertValueEqual(ship.owner(), second.getUUID(), "propriétaire du second");
		});
	}

	/**
	 * Roulis (24 orientations) : un plan de 24 petits cargos, un par orientation (face et roulis), imprimé avec un quart de tour : chaque
	 * cargo a sa face avant et son haut tournés par le quart de tour (roulis gardé dans le repère du bloc).
	 */
	@GameTest(environment = NO_GRAVITY, structure = TopologyTests.WIDE, maxTicks = 20)
	public void rollSurvivesRotation(GameTestHelper helper) {
		Scene scene = new Scene(helper);
		scene.once(() -> {
			ServerLevel level = helper.getLevel();
			Probe op = scene.player("roulis", GameType.CREATIVE, new BlockPos(1, 1, 1), true);
			ShapeOrientation[] orientations = ShapeOrientation.values();
			helper.assertValueEqual(orientations.length, 24, "orientations");
			ShipBlockStorage storage = new ShipBlockStorage();
			TopologyTests.box(storage, BlockPos.ZERO, new BlockPos(11, 0, 1), TopologyTests.armor());
			for (int i = 0; i < orientations.length; i++) {
				storage.setBlockState(new BlockPos(i % 12, 1, i / 12),
					FacingRollBlock.withOrientation(ModBlocks.SMALL_CARGO_CONTAINER.defaultBlockState(), orientations[i]));
			}
			BlueprintData data = uploaded(helper, scene, op.getUUID(), plan(planName("Roulis"), op.getUUID(), storage));
			hold(op, written(data));
			AxisRotation yaw = BlueprintPrinter.yaw(Rotation.CLOCKWISE_90);
			Set<UUID> before = ships(level);
			helper.assertValueEqual(run(op.createCommandSourceStack(), COMMAND + " hand " + at(helper.absolutePos(new BlockPos(8, -1, 8))) + " clockwise_90"),
				1, "impression tournée");
			ShipEntity ship = onlyCreated(helper, scene, level, before, "impression tournée");
			for (int i = 0; i < orientations.length; i++) {
				BlockPos cell = new BlockPos(i % 12, 1, i / 12);
				BlockState original = data.getBlockState(cell);
				BlockPos world = BlueprintPrinter.toWorld(cell, data.bounds(), new BlueprintPrinter.Placement(ship.getSeedOrigin(), yaw));
				BlockState printed = ship.getStorage().getBlockState(world.subtract(ship.getSeedOrigin()));
				helper.assertTrue(printed.is(ModBlocks.SMALL_CARGO_CONTAINER), "cargo " + i + " : " + printed);
				ShapeOrientation from = FacingRollBlock.orientation(original);
				ShapeOrientation to = FacingRollBlock.orientation(printed);
				helper.assertTrue(to.north() == yaw.apply(from.north()) && to.up() == yaw.apply(from.up()),
					"orientation " + from + " → " + to + " (avant " + yaw.apply(from.north()) + ", haut " + yaw.apply(from.up()) + ")");
			}
		});
	}

	// --- 5. Place occupée --------------------------------------------------------------------------------------------------

	/**
	 * Boîte entière à nettoyer, rien n'est écrasé (opérateur créatif : une impression par tick) : un bloc de pierre dans un creux du plan
	 * ({@code blocked_block}, avec sa position ; pierre intacte), un autre vaisseau ({@code blocked_ship} ; ni bougé ni changé), un
	 * porte-armure, un autre joueur, le demandeur lui-même ({@code blocked_entity_named} : un gestionnaire voit le nom) ; chunk non
	 * chargé ({@code not_loaded}) ; au-dessus de la hauteur de construction ({@code outside_world}).
	 */
	@GameTest(environment = NO_GRAVITY, structure = TopologyTests.WIDE, maxTicks = 40)
	public void occupiedSpaceRefused(GameTestHelper helper) {
		Scene scene = new Scene(helper);
		ServerLevel level = helper.getLevel();
		Probe player = scene.player("occ", GameType.CREATIVE, new BlockPos(1, 1, 1), true);
		BlueprintData data = uploaded(helper, scene, player.getUUID(), plan(planName("Occupe"), player.getUUID(), deck()));
		hold(player, written(data));
		BlockPos support = helper.absolutePos(new BlockPos(5, 0, 5));
		// Boîte : (4..6, 1..2, 4..6) relative ; creux du plan en (0, 1, 0) → (4, 2, 4).
		BlockPos hollow = new BlockPos(4, 2, 4);
		ShipEntity[] intruder = new ShipEntity[1];
		// Vaisseaux d'avant chaque essai relevés dans la même étape : d'autres tests en créent entre deux ticks.
		scene.steps(1, () -> {
			Set<UUID> before = ships(level);
			helper.setBlock(hollow, Blocks.STONE);
			player.clearMessages();
			helper.assertValueEqual(run(player.createCommandSourceStack(), COMMAND + " hand " + at(support)), 0, "pierre");
			TranslatableContents block = find(player.messages, PRINT + "blocked_block");
			helper.assertTrue(block != null, "pierre : " + describe(player.messages));
			helper.assertTrue(flatten(Component.translatable(block.getKey(), block.getArgs())).contains(helper.absolutePos(hollow).toShortString()),
				"position de la pierre : " + describe(player.messages));
			helper.assertBlockPresent(Blocks.STONE, hollow);
			assertNoneCreated(helper, level, before, "pierre");
			helper.setBlock(hollow, Blocks.AIR);
		}, () -> {
			ShipBlockStorage other = new ShipBlockStorage();
			other.setBlockState(BlockPos.ZERO, TopologyTests.armor());
			intruder[0] = scene.keep(TopologyTests.spawn(helper, other, new BlockPos(5, 1, 5)));
			Vec3 intruderAt = position(intruder[0]);
			Set<UUID> withIntruder = ships(level);
			player.clearMessages();
			helper.assertValueEqual(run(player.createCommandSourceStack(), COMMAND + " hand " + at(support)), 0, "vaisseau");
			assertTold(helper, player, PRINT + "blocked_ship", "vaisseau");
			assertNoneCreated(helper, level, withIntruder, "vaisseau");
			helper.assertValueEqual(intruder[0].getStorage().blockCount(), 1, "vaisseau intact");
			helper.assertTrue(position(intruder[0]).distanceTo(intruderAt) < 1.0e-9, "vaisseau immobile");
			intruder[0].discard();
		}, () -> {
			Vec3 standAt = Vec3.atBottomCenterOf(helper.absolutePos(new BlockPos(5, 1, 5)));
			ArmorStand stand = new ArmorStand(level, standAt.x, standAt.y, standAt.z);
			helper.assertTrue(level.addFreshEntity(stand), "porte-armure ajouté");
			Set<UUID> before = ships(level);
			player.clearMessages();
			helper.assertValueEqual(run(player.createCommandSourceStack(), COMMAND + " hand " + at(support)), 0, "porte-armure");
			assertTold(helper, player, PRINT + "blocked_entity_named", "porte-armure");
			assertNoneCreated(helper, level, before, "porte-armure");
			helper.assertTrue(stand.isAlive(), "porte-armure intact");
			stand.discard();
		}, () -> {
			Probe bystander = scene.player("occb", GameType.SURVIVAL, new BlockPos(5, 1, 5), false);
			Set<UUID> before = ships(level);
			player.clearMessages();
			helper.assertValueEqual(run(player.createCommandSourceStack(), COMMAND + " hand " + at(support)), 0, "autre joueur");
			assertTold(helper, player, PRINT + "blocked_entity_named", "autre joueur");
			assertNoneCreated(helper, level, before, "autre joueur");
			TestPlayers.disconnect(helper, bystander);
		}, () -> {
			Set<UUID> before = ships(level);
			player.clearMessages();
			helper.assertValueEqual(run(player.createCommandSourceStack(), COMMAND + " hand " + at(helper.absolutePos(new BlockPos(1, 0, 1)))), 0,
				"sur le demandeur");
			assertTold(helper, player, PRINT + "self_in_box", "sur le demandeur");
			assertNoneCreated(helper, level, before, "sur le demandeur");
		}, () -> {
			player.clearMessages();
			helper.assertValueEqual(run(player.createCommandSourceStack(), COMMAND + " hand " + at(support.offset(200_000, 0, 0))), 0, "chunk non chargé");
			assertTold(helper, player, PRINT + "not_loaded", "chunk non chargé");
		}, () -> {
			Set<UUID> before = ships(level);
			player.clearMessages();
			helper.assertValueEqual(run(player.createCommandSourceStack(),
				COMMAND + " hand " + at(new BlockPos(support.getX(), level.getMaxY() + 5, support.getZ()))), 0, "au-dessus du monde");
			assertTold(helper, player, PRINT + "outside_world", "au-dessus du monde");
			assertNoneCreated(helper, level, before, "fin");
		});
	}

	private static Vec3 position(ShipEntity ship) {
		return new Vec3(ship.getTransform().position().x(), ship.getTransform().position().y(), ship.getTransform().position().z());
	}

	/**
	 * Joueur ordinaire : la boîte dans son niveau et son point le plus proche à 32 blocs au plus de lui ({@code too_far} : à 66 blocs,
	 * dans un autre niveau comme par {@code execute in}) ; une entité qui gêne n'est pas nommée ({@code blocked_entity} sans nom : un
	 * joueur caché n'est jamais révélé).
	 */
	@GameTest(environment = NO_GRAVITY, structure = TopologyTests.WIDE, maxTicks = 20)
	public void reachAndHiddenEntities(GameTestHelper helper) {
		Scene scene = new Scene(helper);
		scene.once(() -> {
			ServerLevel level = helper.getLevel();
			Set<UUID> before = ships(level);
			Probe far = scene.player("loin", GameType.CREATIVE, new BlockPos(1, 1, 1), false);
			hold(far, written(uploaded(helper, scene, far.getUUID(), plan(planName("Loin"), far.getUUID(), deck()))));
			helper.assertValueEqual(run(far.createCommandSourceStack(), COMMAND + " hand " + at(helper.absolutePos(new BlockPos(67, 0, 1)))), 0, "à 66 blocs");
			assertTold(helper, far, PRINT + "too_far", "à 66 blocs");

			Probe elsewhere = scene.player("ailleurs", GameType.CREATIVE, new BlockPos(1, 1, 3), false);
			hold(elsewhere, written(uploaded(helper, scene, elsewhere.getUUID(), plan(planName("Ailleurs"), elsewhere.getUUID(), deck()))));
			// Ce que fait « execute in » (réservé aux opérateurs) : même émetteur, autre niveau.
			ServerLevel nether = server(helper).getLevel(Level.NETHER);
			helper.assertTrue(nether != null, "Nether");
			helper.assertValueEqual(run(elsewhere.createCommandSourceStack().withLevel(nether), COMMAND + " hand "
				+ at(helper.absolutePos(new BlockPos(5, 0, 5)))), 0, "autre niveau");
			assertTold(helper, elsewhere, PRINT + "too_far", "autre niveau");

			Probe seeker = scene.player("radar", GameType.CREATIVE, new BlockPos(1, 1, 10), false);
			hold(seeker, written(uploaded(helper, scene, seeker.getUUID(), plan(planName("Radar"), seeker.getUUID(), deck()))));
			Probe hidden = scene.player("cache", GameType.SURVIVAL, new BlockPos(5, 1, 10), false);
			seeker.clearMessages(); // l'annonce de connexion du joueur caché le nomme : seule compte la réponse de print
			helper.assertValueEqual(run(seeker.createCommandSourceStack(), COMMAND + " hand " + at(helper.absolutePos(new BlockPos(5, 0, 10)))), 0,
				"joueur caché");
			assertTold(helper, seeker, PRINT + "occupied", "joueur caché");
			helper.assertFalse(seeker.told(PRINT + "blocked_entity_named") || seeker.told(PRINT + "blocked_entity"), "entité signalée");
			helper.assertTrue(seeker.messages.stream().noneMatch(message -> flatten(message).contains(hidden.getScoreboardName())),
				"nom révélé : " + describe(seeker.messages));
			assertNoneCreated(helper, level, before, "refus");
		});
	}

	/** Plan d'une colonne de {@code height} blocs de blindage (boîte 1 × height × 1). */
	private static ShipBlockStorage column(int height) {
		ShipBlockStorage storage = new ShipBlockStorage();
		for (int y = 0; y < height; y++) {
			storage.setBlockState(new BlockPos(0, y, 0), TopologyTests.armor());
		}
		return storage;
	}

	/** Plan d'une perche horizontale de {@code length} blocs (boîte length × 1 × 1). */
	private static ShipBlockStorage pole(int length) {
		ShipBlockStorage storage = new ShipBlockStorage();
		for (int x = 0; x < length; x++) {
			storage.setBlockState(new BlockPos(x, 0, 0), TopologyTests.armor());
		}
		return storage;
	}

	/** Longueur de la perche : centrée sur le joueur, ses bouts sont à environ 200 blocs de lui (au-delà de 160). */
	private static final int POLE = 400;

	/** Hauteur de la colonne des tests de portée : son sommet est à plus de 64 blocs du joueur. */
	private static final int TALL = 70;
	/** Case d'appui des colonnes, au-dessus du plafond de barrières de la structure de test (Y relatif 10). */
	private static final int ABOVE_CEILING = 11;

	/**
	 * Portée mesurée au point de la boîte le plus proche du joueur ordinaire (32 blocs), pas au coin le plus loin : une colonne de
	 * {@value #TALL} blocs posée au-dessus de lui (au-dessus du plafond de la structure) s'imprime, son sommet étant à plus de 64 blocs ; un pont de 3 × 2 × 3 dont le point le
	 * plus proche est à 33,5 blocs est refusé ({@code too_far}) ; une perche de {@value #POLE} blocs posée contre lui aussi
	 * ({@code too_far} : un point au-delà de 160 blocs). Un bloc qui gêne, proche ou loin : « place occupée » sans position
	 * ({@code occupied}).
	 */
	@GameTest(environment = NO_GRAVITY, structure = TopologyTests.WIDE, maxTicks = 20)
	public void reachIsMeasuredToTheNearestPoint(GameTestHelper helper) {
		Scene scene = new Scene(helper);
		BlockPos farStone = new BlockPos(3, ABOVE_CEILING + TALL, 5);
		BlockPos nearStone = new BlockPos(3, ABOVE_CEILING + 2, 9);
		scene.onClose(() -> {
			helper.setBlock(farStone, Blocks.AIR);
			helper.setBlock(nearStone, Blocks.AIR);
		});
		scene.once(() -> {
			ServerLevel level = helper.getLevel();

			Probe remote = scene.player("tourloin", GameType.CREATIVE, new BlockPos(1, 1, 5), false);
			hold(remote, written(uploaded(helper, scene, remote.getUUID(), plan(planName("Tour"), remote.getUUID(), column(TALL)))));
			helper.setBlock(farStone, Blocks.STONE);
			Set<UUID> beforeFar = ships(level);
			helper.assertValueEqual(run(remote.createCommandSourceStack(), COMMAND + " hand " + at(helper.absolutePos(new BlockPos(3, ABOVE_CEILING, 5)))), 0,
				"bloc à plus de 64 blocs");
			assertTold(helper, remote, PRINT + "occupied", "bloc à plus de 64 blocs");
			String farShown = helper.absolutePos(farStone).toShortString();
			helper.assertTrue(remote.messages.stream().noneMatch(message -> flatten(message).contains(farShown)), "position révélée : "
				+ describe(remote.messages));
			assertNoneCreated(helper, level, beforeFar, "bloc à plus de 64 blocs");

			Probe near = scene.player("tourpres", GameType.CREATIVE, new BlockPos(1, 1, 9), false);
			hold(near, written(uploaded(helper, scene, near.getUUID(), plan(planName("TourPres"), near.getUUID(), column(TALL)))));
			helper.setBlock(nearStone, Blocks.STONE);
			Set<UUID> beforeNear = ships(level);
			helper.assertValueEqual(run(near.createCommandSourceStack(), COMMAND + " hand " + at(helper.absolutePos(new BlockPos(3, ABOVE_CEILING, 9)))), 0,
				"bloc proche");
			assertTold(helper, near, PRINT + "occupied", "bloc proche");
			String nearShown = helper.absolutePos(nearStone).toShortString();
			helper.assertTrue(near.messages.stream().noneMatch(message -> flatten(message).contains(nearShown)), "bloc proche signalé : "
				+ describe(near.messages));
			assertNoneCreated(helper, level, beforeNear, "bloc proche");

			Probe off = scene.player("loin33", GameType.CREATIVE, new BlockPos(1, 1, 13), false);
			hold(off, written(uploaded(helper, scene, off.getUUID(), plan(planName("Loin33"), off.getUUID(), deck()))));
			Set<UUID> beforeOff = ships(level);
			helper.assertValueEqual(run(off.createCommandSourceStack(), COMMAND + " hand " + at(helper.absolutePos(new BlockPos(36, 0, 13)))), 0,
				"point le plus proche à 33,5 blocs");
			assertTold(helper, off, PRINT + "too_far", "point le plus proche à 33,5 blocs");
			assertNoneCreated(helper, level, beforeOff, "point le plus proche à 33,5 blocs");

			Probe poler = scene.player("perche", GameType.CREATIVE, new BlockPos(1, 1, 3), false);
			hold(poler, written(uploaded(helper, scene, poler.getUUID(), plan(planName("Perche"), poler.getUUID(), pole(POLE)))));
			Set<UUID> beforePole = ships(level);
			helper.assertValueEqual(run(poler.createCommandSourceStack(), COMMAND + " hand " + at(helper.absolutePos(new BlockPos(3, ABOVE_CEILING, 3)))),
				0, "perche de " + POLE + " blocs");
			assertTold(helper, poler, PRINT + "too_far", "perche de " + POLE + " blocs");
			assertNoneCreated(helper, level, beforePole, "perche");

			Probe builder = scene.player("tour", GameType.CREATIVE, new BlockPos(1, 1, 1), false);
			BlueprintData tall = uploaded(helper, scene, builder.getUUID(), plan(planName("Grande"), builder.getUUID(), column(TALL)));
			hold(builder, written(tall));
			Set<UUID> before = ships(level);
			helper.assertValueEqual(run(builder.createCommandSourceStack(), COMMAND + " hand " + at(helper.absolutePos(new BlockPos(3, ABOVE_CEILING, 1)))), 1,
				"grande colonne contre le joueur : " + describe(builder.messages));
			ShipEntity ship = onlyCreated(helper, scene, level, before, "grande colonne contre le joueur");
			helper.assertValueEqual(ship.getStorage().blockCount(), TALL, "blocs de la colonne");
		});
	}

	// --- 6. Limites ---------------------------------------------------------------------------------------------------------

	/**
	 * Limite de vaisseaux par grade : méta « 1 » et un vaisseau déjà à lui, le joueur créatif non opérateur est refusé avec le message de
	 * la limite (rien créé) ; exempté, il imprime (après le délai de 1 s du refus). Tailles réglables (opérateur créatif) :
	 * {@code ships.max_blocks} sous la taille du plan, {@code too_large} ; {@code blueprints.max_blocks} sous la taille du plan,
	 * {@code unusable}. Réglages rendus dans l'étape même, et quoi qu'il arrive.
	 */
	@GameTest(environment = NO_GRAVITY, structure = TopologyTests.WIDE, maxTicks = 60)
	public void limitsApply(GameTestHelper helper) {
		Scene scene = new Scene(helper);
		int shipMax = ShipSettings.MAX_BLOCKS.get();
		int planMax = BlueprintSettings.MAX_BLOCKS.get();
		scene.onClose(() -> {
			ShipSettings.MAX_BLOCKS.set(shipMax);
			BlueprintSettings.MAX_BLOCKS.set(planMax);
		});
		ServerLevel level = helper.getLevel();
		MinecraftServer server = server(helper);
		Probe player = scene.player("lim", GameType.CREATIVE, new BlockPos(1, 1, 1), false);
		UUID id = player.getUUID();
		scene.onClose(() -> {
			TestHooks.setShipLimitMeta(id, null);
			TestHooks.setShipLimitBypass(id, false);
			ShipLimits.forget(server, id);
		});
		BlueprintData data = uploaded(helper, scene, id, plan(planName("Limite"), id, deck()));
		hold(player, written(data));
		Probe op = scene.player("limop", GameType.CREATIVE, new BlockPos(1, 1, 14), true);
		BlueprintData opData = uploaded(helper, scene, op.getUUID(), plan(planName("Taille"), op.getUUID(), deck()));
		hold(op, written(opData));
		BlockPos support = helper.absolutePos(new BlockPos(5, 0, 5));
		BlockPos opSupport = helper.absolutePos(new BlockPos(10, 0, 10));
		helper.startSequence()
			.thenExecute(scene.guard(() -> {
				TestHooks.setShipLimitMeta(id, "1");
				ShipBlockStorage small = new ShipBlockStorage();
				small.setBlockState(BlockPos.ZERO, TopologyTests.armor());
				small.setBlockState(BlockPos.ZERO.above(), TopologyTests.armor());
				ShipEntity owned = ShipEntity.create(level, small, helper.absolutePos(new BlockPos(14, 5, 14)));
				owned.setOwner(id, player.getScoreboardName());
				helper.assertTrue(level.addFreshEntity(owned), "vaisseau du joueur ajouté");
				scene.keep(owned);
				helper.assertValueEqual(ShipLimits.count(server, id).total(), 1, "un vaisseau compté");
				Set<UUID> withOwned = ships(level);
				helper.assertValueEqual(run(player.createCommandSourceStack(), COMMAND + " hand " + at(support)), 0, "limite atteinte");
				TranslatableContents reached = find(player.messages, LIMIT_REACHED);
				helper.assertTrue(reached != null, "message de la limite : " + describe(player.messages));
				helper.assertValueEqual(reached.getArgs()[0], 1, "compte");
				helper.assertValueEqual(reached.getArgs()[1], 1, "limite");
				assertNoneCreated(helper, level, withOwned, "limite atteinte");
			}))
			.thenExecuteAfter(AFTER_SHORT_DELAY, scene.guard(() -> {
				TestHooks.setShipLimitBypass(id, true);
				Set<UUID> beforeBypass = ships(level);
				helper.assertValueEqual(run(player.createCommandSourceStack(), COMMAND + " hand " + at(support)), 1, "exempté");
				onlyCreated(helper, scene, level, beforeBypass, "exempté");
			}))
			.thenExecuteAfter(1, scene.guard(() -> {
				Set<UUID> beforeOp = ships(level);
				ShipSettings.MAX_BLOCKS.set(opData.blockCount() - 1);
				try {
					helper.assertValueEqual(run(op.createCommandSourceStack(), COMMAND + " hand " + at(opSupport)), 0, "ships.max_blocks");
				} finally {
					ShipSettings.MAX_BLOCKS.set(shipMax);
				}
				assertTold(helper, op, PRINT + "too_large", "ships.max_blocks");
				assertNoneCreated(helper, level, beforeOp, "ships.max_blocks");
			}))
			.thenExecuteAfter(1, scene.guard(() -> {
				Set<UUID> beforeOp = ships(level);
				BlueprintSettings.MAX_BLOCKS.set(opData.blockCount() - 1);
				try {
					helper.assertValueEqual(run(op.createCommandSourceStack(), COMMAND + " hand " + at(opSupport)), 0, "blueprints.max_blocks");
				} finally {
					BlueprintSettings.MAX_BLOCKS.set(planMax);
				}
				assertTold(helper, op, PRINT + "unusable", "blueprints.max_blocks");
				assertNoneCreated(helper, level, beforeOp, "blueprints.max_blocks");
				helper.assertValueEqual(ShipLimits.count(server, id).total(), 2, "seuls le vaisseau du joueur et l'impression exemptée");
			}))
			.thenExecute(scene::close)
			.thenSucceed();
	}

	/**
	 * Plans forgés ou démesurés (opérateur créatif) : deux îlots séparés (une scission en ferait deux vaisseaux, hors de la limite de
	 * vaisseaux) : {@code not_connected} ; croix de trois barres de 70 blocs (boîte de 343 000 cases, au-delà du volume borné) :
	 * {@code too_spread}. Rien n'est créé.
	 */
	@GameTest(environment = NO_GRAVITY, structure = TopologyTests.WIDE, maxTicks = 20)
	public void malformedPlansRefused(GameTestHelper helper) {
		Scene scene = new Scene(helper);
		ServerLevel level = helper.getLevel();
		Probe op = scene.player("forme", GameType.CREATIVE, new BlockPos(1, 1, 1), true);
		ShipBlockStorage islands = new ShipBlockStorage();
		islands.setBlockState(BlockPos.ZERO, TopologyTests.armor());
		islands.setBlockState(new BlockPos(2, 0, 0), TopologyTests.armor());
		BlueprintData split = uploaded(helper, scene, op.getUUID(), plan(planName("Ilots"), op.getUUID(), islands));
		ShipBlockStorage cross = new ShipBlockStorage();
		for (int i = 0; i < 70; i++) {
			cross.setBlockState(new BlockPos(i, 35, 35), TopologyTests.armor());
			cross.setBlockState(new BlockPos(35, i, 35), TopologyTests.armor());
			cross.setBlockState(new BlockPos(35, 35, i), TopologyTests.armor());
		}
		BlueprintData spread = uploaded(helper, scene, op.getUUID(), plan(planName("Croix"), op.getUUID(), cross));
		scene.steps(1, () -> {
			Set<UUID> before = ships(level);
			hold(op, written(split));
			helper.assertValueEqual(run(op.createCommandSourceStack(), COMMAND + " hand " + at(helper.absolutePos(new BlockPos(8, -1, 8)))), 0, "îlots");
			assertTold(helper, op, PRINT + "not_connected", "îlots");
			assertNoneCreated(helper, level, before, "îlots");
		}, () -> {
			Set<UUID> before = ships(level);
			hold(op, written(spread));
			helper.assertValueEqual(run(op.createCommandSourceStack(), COMMAND + " hand " + at(helper.absolutePos(new BlockPos(8, -1, 8)))), 0, "croix");
			assertTold(helper, op, PRINT + "too_spread", "croix");
			assertNoneCreated(helper, level, before, "croix");
		});
	}

	// --- 7. Inventaires vides ------------------------------------------------------------------------------------------------

	/**
	 * Plan capturé d'un vaisseau rempli (cargo plein, batterie chargée, petit réacteur 2 × 2 × 2 avec de l'uranium), imprimé avec un quart
	 * de tour : aucun contenu de block entity dans le stockage imprimé, les 8 cases du réacteur présentes (cases secondaires recalculées
	 * depuis la case principale tournée) ; une fois les block entities créées, tous les emplacements vides, batterie et combustible à
	 * zéro ; l'inventaire du joueur et le vaisseau d'origine ne changent pas.
	 */
	@GameTest(environment = NO_GRAVITY, structure = TopologyTests.WIDE, maxTicks = 20)
	public void printedInventoriesEmpty(GameTestHelper helper) {
		Scene scene = new Scene(helper);
		scene.once(() -> {
			ServerLevel level = helper.getLevel();
			Probe player = scene.player("inv", GameType.CREATIVE, new BlockPos(1, 1, 1), true);
			ShipBlockStorage storage = new ShipBlockStorage();
			TopologyTests.box(storage, BlockPos.ZERO, new BlockPos(4, 0, 4), TopologyTests.armor());
			storage.setBlockState(new BlockPos(0, 1, 0), ModBlocks.SMALL_CARGO_CONTAINER.defaultBlockState());
			storage.setBlockState(new BlockPos(4, 1, 0), ModBlocks.BATTERY.defaultBlockState());
			Footprints.put(storage, ModBlocks.SMALL_REACTOR, new BlockPos(2, 1, 2), ShapeOrientation.NORTH_UP);
			ShipEntity full = scene.keep(TopologyTests.spawn(helper, storage, new BlockPos(9, 1, 9)));
			CargoContainerBlockEntity cargo = TopologyTests.hosted(helper, full, new BlockPos(0, 1, 0), CargoContainerBlockEntity.class);
			cargo.setItem(0, new ItemStack(ModItems.STEEL_PLATE, 32));
			BatteryBlockEntity battery = TopologyTests.hosted(helper, full, new BlockPos(4, 1, 0), BatteryBlockEntity.class);
			battery.setStored(battery.capacity());
			ReactorBlockEntity reactor = TopologyTests.hosted(helper, full, new BlockPos(2, 1, 2), ReactorBlockEntity.class);
			reactor.setItem(0, new ItemStack(ModItems.refined(OreType.URANIUM), 4));
			reactor.setFuelMWh(1.0);
			full.blockEntityHost().saveTo(full.getStorage());
			helper.assertTrue(full.getStorage().blockEntityCount() > 0, "vaisseau d'origine rempli");
			BlueprintData data = uploaded(helper, scene, player.getUUID(), BlueprintData.capture(UUID.randomUUID(), planName("Soute"), player.getUUID(),
				"Testeur", System.currentTimeMillis(), full.getStorage(), state -> false));
			hold(player, written(data));
			Map<Item, Integer> inventory = inventory(player);
			Set<UUID> before = ships(level);
			helper.assertValueEqual(run(player.createCommandSourceStack(), COMMAND + " hand " + at(helper.absolutePos(new BlockPos(3, -1, 10)))
				+ " clockwise_90"), 1, "impression");
			ShipEntity ship = onlyCreated(helper, scene, level, before, "impression");
			ShipBlockStorage printed = ship.getStorage();
			helper.assertValueEqual(printed.blockCount(), data.blockCount(), "blocs (réacteur entier)");
			helper.assertValueEqual(printed.blockEntityCount(), 0, "contenus de block entity");
			int[] reactorCells = {0};
			printed.forEachBlock((x, y, z, state) -> {
				if (state.is(ModBlocks.SMALL_REACTOR)) {
					reactorCells[0]++;
				}
			});
			helper.assertValueEqual(reactorCells[0], 8, "cases du réacteur");
			ShipBlockEntityHost host = ship.blockEntityHost();
			helper.assertTrue(host != null, "hôte des block entities");
			host.ensureLoaded();
			int containers = 0;
			for (SEBlockEntity blockEntity : host.blockEntities()) {
				if (blockEntity instanceof Container container) {
					containers++;
					helper.assertTrue(container.isEmpty(), "contenu imprimé : " + blockEntity);
				}
				if (blockEntity instanceof BatteryBlockEntity printedBattery) {
					helper.assertValueEqual(printedBattery.stored(), 0.0, "batterie vide");
				}
				if (blockEntity instanceof ReactorBlockEntity printedReactor) {
					helper.assertValueEqual(printedReactor.fuelMWh(), 0.0, "réacteur sans combustible");
				}
			}
			helper.assertTrue(containers >= 2, "cargo et réacteur imprimés : " + containers);
			helper.assertValueEqual(inventory(player), inventory, "inventaire du joueur");
			helper.assertValueEqual(cargo.getItem(0).getCount(), 32, "cargo d'origine");
			helper.assertValueEqual(battery.stored(), battery.capacity(), "batterie d'origine");
		});
	}

	private static Map<Item, Integer> inventory(ServerPlayer player) {
		Map<Item, Integer> counts = new HashMap<>();
		for (ItemStack stack : player.getInventory().getNonEquipmentItems()) {
			if (!stack.isEmpty()) {
				counts.merge(stack.getItem(), stack.getCount(), Integer::sum);
			}
		}
		return counts;
	}

	// --- 8. Têtes d'articulation ---------------------------------------------------------------------------------------------

	/** Plan d'une articulation sur un pont : pont 3 × 1 × 3, base en (1, 1, 1) tournée vers {@code facing}, batterie et cargo à côté. */
	private static ShipBlockStorage jointDeck(Block block, Direction facing) {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, BlockPos.ZERO, new BlockPos(2, 0, 2), TopologyTests.armor());
		JointTests.putBase(storage, JointTests.SHIP_BASE, block, facing);
		storage.setBlockState(new BlockPos(0, 1, 1), ModBlocks.BATTERY.defaultBlockState());
		storage.setBlockState(new BlockPos(2, 1, 1), ModBlocks.SMALL_CARGO_CONTAINER.defaultBlockState());
		return storage;
	}

	/**
	 * Têtes d'articulation offertes : plan d'un rotor tourné vers le haut (le plan ne contient jamais la tête), imprimé : la base a sa
	 * tête, complète, sans état de construction, au joueur ; le compte de vaisseaux du joueur n'augmente que de 1 (la tête est une
	 * sous-grille). Base tournée vers le nord, quart de tour : tête à l'est de la base. Un bloc sur la case de la tête : tout est refusé.
	 */
	@GameTest(environment = NO_GRAVITY, structure = TopologyTests.WIDE, maxTicks = 20)
	public void jointHeadsRecreated(GameTestHelper helper) {
		jointHeadsRecreated(helper, ModBlocks.ROTOR, "joint");
	}

	/** Même chose avec un piston à sa vraie taille : une seule tête, devant sa case avant ; sa case arrière n'en réserve pas. */
	@GameTest(environment = NO_GRAVITY, structure = TopologyTests.WIDE, maxTicks = 20)
	public void sizedPistonHeadsRecreated(GameTestHelper helper) {
		jointHeadsRecreated(helper, ModBlocks.PISTON_1X1X2, "sizedjoint");
	}

	private static void jointHeadsRecreated(GameTestHelper helper, Block block, String name) {
		Scene scene = new Scene(helper);
		ServerLevel level = helper.getLevel();
		MinecraftServer server = server(helper);
		Probe player = scene.player(name, GameType.CREATIVE, new BlockPos(1, 1, 1), true);
		BlueprintData up = uploaded(helper, scene, player.getUUID(), plan(planName("Rotor"), player.getUUID(), jointDeck(block, Direction.UP)));
		BlueprintData north = uploaded(helper, scene, player.getUUID(), plan(planName("RotorN"), player.getUUID(), jointDeck(block, Direction.NORTH)));
		BlockPos blockedSupport = helper.absolutePos(new BlockPos(4, 3, 10));
		// Tête de la base tournée vers le haut : case (1, 2, 1) du plan, au-dessus de la boîte.
		BlockPos headWorld = blockedSupport.offset(0, 3, 0);
		scene.onClose(() -> level.setBlockAndUpdate(headWorld, Blocks.AIR.defaultBlockState()));
		scene.steps(1, () -> {
			hold(player, written(up));
			int countBefore = ShipLimits.count(server, player.getUUID()).total();
			Set<UUID> before = ships(level);
			helper.assertValueEqual(run(player.createCommandSourceStack(), COMMAND + " hand " + at(helper.absolutePos(new BlockPos(4, -1, 4)))), 1,
				"impression du rotor");
			List<ShipEntity> fresh = created(level, before);
			helper.assertValueEqual(fresh.size(), 2, "vaisseau et tête");
			fresh.forEach(scene::keep);
			ShipEntity ship = fresh.stream().filter(s -> s.getStorage().blockCount() == up.blockCount()).findFirst().orElse(null);
			helper.assertTrue(ship != null, "vaisseau du plan");
			JointBaseBlockEntity base = TopologyTests.hosted(helper, ship, JointTests.SHIP_BASE, JointBaseBlockEntity.class);
			ShipEntity head = JointTests.requireHead(helper, base);
			BlockState headState = head.getBlockState(BlockPos.ZERO);
			helper.assertTrue(headState.getBlock() instanceof JointHeadBlock && BuildStage.of(headState) == BuildStage.COMPLETE, "tête complète : " + headState);
			helper.assertValueEqual(head.getStorage().constructionCount(), 0, "tête sans état de construction");
			helper.assertValueEqual(head.owner(), player.getUUID(), "tête au joueur");
			helper.assertValueEqual(ShipLimits.count(server, player.getUUID()).total(), countBefore + 1, "la tête ne compte pas");
			assertTold(helper, player, PRINT + "done", "message");
		}, () -> {
			hold(player, written(north));
			BlockPos support = helper.absolutePos(new BlockPos(10, -1, 10));
			Set<UUID> beforeTurned = ships(level);
			helper.assertValueEqual(run(player.createCommandSourceStack(), COMMAND + " hand " + at(support) + " clockwise_90"), 1, "rotor tourné");
			List<ShipEntity> turned = created(level, beforeTurned);
			helper.assertValueEqual(turned.size(), 2, "vaisseau tourné et tête");
			turned.forEach(scene::keep);
			ShipEntity turnedShip = turned.stream().filter(s -> s.getStorage().blockCount() == north.blockCount()).findFirst().orElseThrow();
			BlockPos baseLocal = null;
			for (BlockPos pos : BlockPos.betweenClosed(BlockPos.ZERO, new BlockPos(2, 1, 2))) {
				BlockState state = turnedShip.getStorage().getBlockState(pos);
				if (state.is(block) && !MultiCellBlock.isSecondary(state)) {
					baseLocal = pos.immutable();
				}
			}
			helper.assertTrue(baseLocal != null, "base imprimée");
			helper.assertValueEqual(SEBlock.facing(turnedShip.getStorage().getBlockState(baseLocal)), Direction.EAST, "base tournée vers l'est");
			JointBaseBlockEntity turnedBase = TopologyTests.hosted(helper, turnedShip, baseLocal, JointBaseBlockEntity.class);
			ShipEntity turnedHead = JointTests.requireHead(helper, turnedBase);
			Vec3 headCell = Vec3.atCenterOf(turnedShip.getSeedOrigin().offset(baseLocal).east());
			helper.assertTrue(turnedHead.getWorldBounds().contains(headCell), "tête à l'est de la base : " + turnedHead.getWorldBounds() + ", case " + headCell);
		}, () -> {
			level.setBlockAndUpdate(headWorld, Blocks.STONE.defaultBlockState());
			hold(player, written(up));
			Set<UUID> beforeBlocked = ships(level);
			player.clearMessages();
			helper.assertValueEqual(run(player.createCommandSourceStack(), COMMAND + " hand " + at(blockedSupport)), 0, "case de la tête prise");
			assertTold(helper, player, PRINT + "blocked_block", "case de la tête prise");
			assertNoneCreated(helper, level, beforeBlocked, "case de la tête prise");
			helper.assertTrue(level.getBlockState(headWorld).is(Blocks.STONE), "pierre intacte");
		});
	}

	// --- 9. Plans d'autrui, copies protégées ------------------------------------------------------------------------------------

	/**
	 * Droits sur les plans : le plan de la bibliothèque de B, demandé par A (créatif, non opérateur) par son nom puis par son identifiant,
	 * est « introuvable » ; l'envoi de B et le plan de la bibliothèque de B mis dans la main de A (références forgées) aussi ; une copie
	 * protégée de l'hôtel des ventes est refusée ({@code protected}), même à un opérateur ; un plan partagé et un plan à soi s'impriment ;
	 * un opérateur créatif imprime le plan de B. Chaque refus d'accès de la main est inscrit au journal.
	 */
	@GameTest(environment = NO_GRAVITY, structure = TopologyTests.WIDE, maxTicks = 40)
	public void othersPlansAndProtectedRefused(GameTestHelper helper) {
		Scene scene = new Scene(helper);
		ServerLevel level = helper.getLevel();
		MinecraftServer server = server(helper);
		Probe a = scene.player("pla", GameType.CREATIVE, new BlockPos(1, 1, 1), false);
		Probe b = scene.player("plb", GameType.SURVIVAL, new BlockPos(14, 1, 1), false);
		Probe op = scene.player("plop", GameType.CREATIVE, new BlockPos(1, 1, 14), true);
		Probe d = scene.player("pld", GameType.CREATIVE, new BlockPos(14, 1, 14), false);
		BlueprintData ofB = saved(helper, scene, plan(planName("DeB"), b.getUUID(), deck()));
		BlueprintData uploadB = uploaded(helper, scene, b.getUUID(), plan(planName("EnvoiB"), b.getUUID(), deck()));
		BlueprintData uploadA = uploaded(helper, scene, a.getUUID(), plan(planName("EnvoiA"), a.getUUID(), deck()));
		BlueprintData shared = saved(helper, scene, plan(planName("Commun"), null, deck()));
		BlueprintData ofD = saved(helper, scene, plan(planName("DeD"), d.getUUID(), deck()));
		BlueprintMarketApi.Protection protection = BlueprintMarketApi.protect(server, written(uploadA), a.getUUID());
		helper.assertTrue(protection instanceof BlueprintMarketApi.Protection.Done, "copie protégée : " + protection);
		BlueprintMarketApi.Protection.Done done = (BlueprintMarketApi.Protection.Done) protection;
		UUID copyId = done.copy().id();
		scene.onClose(() -> ProtectedBlueprints.store(server).remove(copyId));
		String support = at(helper.absolutePos(new BlockPos(5, -1, 5)));
		List<String> lines = new ArrayList<>();
		// Une impression par tick et par joueur : un essai de A par étape.
		scene.steps(1, () -> {
			Set<UUID> before = ships(level);
			helper.assertValueEqual(run(a.createCommandSourceStack(), COMMAND + " " + ofB.name() + " " + support), 0, "plan de B par son nom");
			assertTold(helper, a, NOT_FOUND, "plan de B par son nom");
			assertNoneCreated(helper, level, before, "plan de B par son nom");
		}, () -> {
			a.clearMessages();
			helper.assertValueEqual(run(a.createCommandSourceStack(), COMMAND + " " + ofB.id().toString().substring(0, 8) + " " + support), 0,
				"plan de B par son identifiant");
			assertTold(helper, a, NOT_FOUND, "plan de B par son identifiant");
		}, () -> {
			hold(a, written(uploadB));
			a.clearMessages();
			lines.addAll(logged("Impression refusée", () -> helper.assertValueEqual(run(a.createCommandSourceStack(), COMMAND + " hand " + support), 0,
				"envoi de B forgé")));
			assertTold(helper, a, NOT_FOUND, "envoi de B forgé");
		}, () -> {
			hold(a, written(ofB));
			a.clearMessages();
			lines.addAll(logged("Impression refusée", () -> helper.assertValueEqual(run(a.createCommandSourceStack(), COMMAND + " hand " + support), 0,
				"plan de bibliothèque de B forgé")));
			assertTold(helper, a, NOT_FOUND, "plan de bibliothèque de B forgé");
		}, () -> {
			hold(a, done.stack().copy());
			a.clearMessages();
			lines.addAll(logged("Impression refusée", () -> helper.assertValueEqual(run(a.createCommandSourceStack(), COMMAND + " hand " + support), 0,
				"copie protégée")));
			assertTold(helper, a, PRINT + "protected", "copie protégée");
			helper.assertValueEqual(lines.size(), 3, "refus au journal : " + lines);
			helper.assertTrue(lines.stream().allMatch(line -> line.contains(a.getScoreboardName())), "demandeur nommé : " + lines);
			Set<UUID> before = ships(level);
			hold(op, done.stack().copy());
			helper.assertValueEqual(run(op.createCommandSourceStack(), COMMAND + " hand " + support), 0, "copie protégée, opérateur");
			assertTold(helper, op, PRINT + "protected", "copie protégée, opérateur");
			assertNoneCreated(helper, level, before, "refus");
		}, () -> {
			Set<UUID> before = ships(level);
			helper.assertValueEqual(run(a.createCommandSourceStack(), COMMAND + " " + shared.name() + " " + support), 1, "plan partagé");
			onlyCreated(helper, scene, level, before, "plan partagé");
			Set<UUID> beforeOwn = ships(level);
			helper.assertValueEqual(run(d.createCommandSourceStack(), COMMAND + " " + ofD.name() + " " + at(helper.absolutePos(new BlockPos(11, -1, 5)))),
				1, "plan à soi");
			onlyCreated(helper, scene, level, beforeOwn, "plan à soi");
			Set<UUID> beforeOp = ships(level);
			helper.assertValueEqual(run(op.createCommandSourceStack(), COMMAND + " " + ofB.name() + " " + at(helper.absolutePos(new BlockPos(5, -1, 11)))),
				1, "opérateur, plan de B");
			ShipEntity opShip = onlyCreated(helper, scene, level, beforeOp, "opérateur, plan de B");
			helper.assertValueEqual(opShip.owner(), op.getUUID(), "l'opérateur en est le propriétaire");
		});
	}

	/**
	 * Plans à soi et partagés tenus en main par un joueur créatif ordinaire : son plan de la bibliothèque et un plan partagé
	 * s'impriment (référence non forgée : droits vérifiés, accordés).
	 */
	@GameTest(environment = NO_GRAVITY, structure = TopologyTests.WIDE, maxTicks = 20)
	public void ownAndSharedPlansInHand(GameTestHelper helper) {
		Scene scene = new Scene(helper);
		scene.once(() -> {
			ServerLevel level = helper.getLevel();
			Probe a = scene.player("mainsoi", GameType.CREATIVE, new BlockPos(1, 1, 1), false);
			Probe b = scene.player("mainpart", GameType.CREATIVE, new BlockPos(1, 1, 14), false);
			BlueprintData own = saved(helper, scene, plan(planName("MainSoi"), a.getUUID(), deck()));
			BlueprintData shared = saved(helper, scene, plan(planName("MainCommun"), null, deck()));
			hold(a, written(own));
			hold(b, written(shared));
			Set<UUID> before = ships(level);
			helper.assertValueEqual(run(a.createCommandSourceStack(), COMMAND + " hand " + at(helper.absolutePos(new BlockPos(5, -1, 5)))), 1,
				"plan à soi en main : " + describe(a.messages));
			onlyCreated(helper, scene, level, before, "plan à soi en main");
			Set<UUID> beforeShared = ships(level);
			helper.assertValueEqual(run(b.createCommandSourceStack(), COMMAND + " hand " + at(helper.absolutePos(new BlockPos(5, -1, 11)))), 1,
				"plan partagé en main : " + describe(b.messages));
			onlyCreated(helper, scene, level, beforeShared, "plan partagé en main");
		});
	}

	/**
	 * Plans forgés : la moitié haute d'une porte coulissante sans sa moitié basse (case secondaire orpheline, que ni la capture ni la
	 * lecture ne retirent : ce n'est pas un bloc à empreinte) est refusée ({@code broken}) ;
	 * une pente de blindage noyée (WATERLOGGED) s'imprime sèche.
	 */
	@GameTest(environment = NO_GRAVITY, structure = TopologyTests.WIDE, maxTicks = 20)
	public void brokenAndWaterloggedPlans(GameTestHelper helper) {
		Scene scene = new Scene(helper);
		scene.once(() -> {
			ServerLevel level = helper.getLevel();
			Probe op = scene.player("forge", GameType.CREATIVE, new BlockPos(1, 1, 1), true);
			Probe op2 = scene.player("noye", GameType.CREATIVE, new BlockPos(1, 1, 14), true);
			ShipBlockStorage broken = new ShipBlockStorage();
			TopologyTests.box(broken, BlockPos.ZERO, new BlockPos(2, 0, 2), TopologyTests.armor());
			broken.setBlockState(new BlockPos(1, 1, 1), ModBlocks.SLIDING_DOOR.defaultBlockState().setValue(SlidingDoorBlock.HALF, DoorHalf.UPPER));
			hold(op, written(uploaded(helper, scene, op.getUUID(), plan(planName("Casse"), op.getUUID(), broken))));
			Set<UUID> before = ships(level);
			helper.assertValueEqual(run(op.createCommandSourceStack(), COMMAND + " hand " + at(helper.absolutePos(new BlockPos(5, -1, 5)))), 0,
				"moitié haute de porte sans moitié basse");
			assertTold(helper, op, PRINT + "broken", "moitié haute de porte sans moitié basse");
			assertNoneCreated(helper, level, before, "moitié haute de porte sans moitié basse");

			ShipBlockStorage wet = deck();
			BlockState slope = ModBlocks.LIGHT_ARMOR_SLOPE.defaultBlockState().setValue(BlockStateProperties.WATERLOGGED, true);
			wet.setBlockState(new BlockPos(0, 1, 2), slope);
			hold(op2, written(uploaded(helper, scene, op2.getUUID(), plan(planName("Noye"), op2.getUUID(), wet))));
			Set<UUID> beforeWet = ships(level);
			helper.assertValueEqual(run(op2.createCommandSourceStack(), COMMAND + " hand " + at(helper.absolutePos(new BlockPos(5, -1, 11)))), 1,
				"pente noyée : " + describe(op2.messages));
			ShipEntity ship = onlyCreated(helper, scene, level, beforeWet, "pente noyée");
			int[] wetCells = {0};
			int[] slopes = {0};
			ship.getStorage().forEachBlock((x, y, z, state) -> {
				if (state.is(ModBlocks.LIGHT_ARMOR_SLOPE)) {
					slopes[0]++;
				}
				if (state.hasProperty(BlockStateProperties.WATERLOGGED) && state.getValue(BlockStateProperties.WATERLOGGED)) {
					wetCells[0]++;
				}
			});
			helper.assertValueEqual(slopes[0], 1, "pente imprimée");
			helper.assertValueEqual(wetCells[0], 0, "blocs noyés");
		});
	}

	/**
	 * Zones protégées sur toutes les cases de tête, même dans la boîte : rotor tourné vers le haut dont la case de tête est un creux de
	 * la boîte (colonne en (0, 1..2, 0)) ; casse refusée sur cette seule case : {@code protected_area}, rien créé.
	 */
	@GameTest(environment = NO_GRAVITY, structure = TopologyTests.WIDE, maxTicks = 20)
	public void headCellInsideBoxIsProtected(GameTestHelper helper) {
		listenProtection();
		Scene scene = new Scene(helper);
		scene.once(() -> {
			ServerLevel level = helper.getLevel();
			Probe op = scene.player("tetezone", GameType.CREATIVE, new BlockPos(1, 1, 1), true);
			ShipBlockStorage storage = jointDeck(ModBlocks.ROTOR, Direction.UP);
			storage.setBlockState(new BlockPos(0, 1, 0), TopologyTests.armor());
			storage.setBlockState(new BlockPos(0, 2, 0), TopologyTests.armor());
			BlueprintData data = uploaded(helper, scene, op.getUUID(), plan(planName("TeteZone"), op.getUUID(), storage));
			hold(op, written(data));
			BlockPos support = helper.absolutePos(new BlockPos(8, -1, 8));
			BlockPos min = BlueprintPrinter.Placement.above(support, data, AxisRotation.IDENTITY).min();
			BlockPos headCell = min.offset(JointTests.SHIP_BASE.above());
			DENY_BREAK_AT.put(op.getUUID(), headCell);
			scene.onClose(() -> DENY_BREAK_AT.remove(op.getUUID()));
			Set<UUID> before = ships(level);
			helper.assertValueEqual(run(op.createCommandSourceStack(), COMMAND + " hand " + at(support)), 0, "case de tête protégée");
			assertTold(helper, op, PRINT + "protected_area", "case de tête protégée");
			assertNoneCreated(helper, level, before, "case de tête protégée");
		});
	}

	/** Un tick de l'outil tenu (même chemin que {@code LivingEntity#updatingUsingItem}). */
	private static void useTick(ServerPlayer player, int elapsed) {
		ItemStack stack = player.getMainHandItem();
		stack.getItem().onUseTick(player.level(), player, stack, HandToolItem.USE_DURATION - elapsed);
	}

	/** {@code ticks} ticks de soudeuse sur la case relative (face sud), cible annoncée à chaque tick. */
	private static void weld(GameTestHelper helper, ServerPlayer player, BlockPos relative, int ticks) {
		BlockPos pos = helper.absolutePos(relative);
		for (int tick = 0; tick < ticks; tick++) {
			ToolTargets.set(player, new ToolTarget.World(pos, Direction.SOUTH, Vec3.atCenterOf(pos).add(0.0, 0.0, 0.5)));
			useTick(player, tick);
		}
	}

	/** Plan « ligne » : projecteur (vers le nord) en (0, 0, 0), ancre de la projection, puis deux blindages vers l'est. */
	private static BlueprintData linePlan(String name, @Nullable UUID author) {
		ShipBlockStorage storage = new ShipBlockStorage();
		storage.setBlockState(BlockPos.ZERO, ModBlocks.PROJECTOR.defaultBlockState().setValue(SEBlock.FACING, Direction.NORTH));
		storage.setBlockState(new BlockPos(1, 0, 0), TopologyTests.armor());
		storage.setBlockState(new BlockPos(2, 0, 0), TopologyTests.armor());
		return BlueprintData.capture(UUID.randomUUID(), name, author, author == null ? "" : "Testeur", System.currentTimeMillis(), storage,
			state -> state.is(ModBlocks.PROJECTOR));
	}

	/** Projecteur du monde en {@code pos} (vers le nord), alimenté par une batterie posée au sud. */
	private static ProjectorBlockEntity poweredProjector(GameTestHelper helper, BlockPos pos) {
		helper.setBlock(pos.south(), ModBlocks.BATTERY);
		BatteryBlockEntity battery = helper.getBlockEntity(pos.south(), BatteryBlockEntity.class);
		battery.setStored(battery.capacity());
		helper.setBlock(pos, ModBlocks.PROJECTOR.defaultBlockState().setValue(SEBlock.FACING, Direction.NORTH));
		return helper.getBlockEntity(pos, ProjectorBlockEntity.class);
	}

	/**
	 * Au projecteur, la règle du créatif vaut aussi à la soudure (pas seulement au chargement). Une copie protégée chargée en survie
	 * par son acheteur : passé en créatif, il ne soude rien (refus annoncé une fois par seconde au plus) ; revenu en survie, il pose
	 * le squelette. Le plan de B, chargé en survie par un complice qui tient une référence forgée : un joueur créatif ordinaire ne
	 * soude rien. Son propre plan, chargé en créatif : il le soude.
	 */
	@GameTest(environment = NO_GRAVITY, structure = TopologyTests.WIDE, maxTicks = 40)
	public void creativeWeldingRechecksPlanRights(GameTestHelper helper) {
		Scene scene = new Scene(helper);
		MinecraftServer server = server(helper);
		Probe creator = scene.player("soudcrea", GameType.SURVIVAL, new BlockPos(14, 1, 14), false);
		Probe buyer = scene.player("soudach", GameType.SURVIVAL, new BlockPos(3, 1, 5), false);
		Probe accomplice = scene.player("soudcomp", GameType.SURVIVAL, new BlockPos(14, 1, 10), false);
		Probe welder = scene.player("soudcreat", GameType.CREATIVE, new BlockPos(3, 1, 9), false);
		Probe self = scene.player("soudsoi", GameType.CREATIVE, new BlockPos(3, 1, 13), false);
		BlueprintData upload = uploaded(helper, scene, creator.getUUID(), linePlan(planName("SoudVente"), creator.getUUID()));
		BlueprintMarketApi.Protection protection = BlueprintMarketApi.protect(server, written(upload), creator.getUUID());
		helper.assertTrue(protection instanceof BlueprintMarketApi.Protection.Done, "copie protégée : " + protection);
		BlueprintMarketApi.Protection.Done done = (BlueprintMarketApi.Protection.Done) protection;
		scene.onClose(() -> ProtectedBlueprints.store(server).remove(done.copy().id()));
		BlueprintData ofCreator = saved(helper, scene, linePlan(planName("SoudB"), creator.getUUID()));
		BlueprintData own = saved(helper, scene, linePlan(planName("SoudSoi"), self.getUUID()));
		BlockPos soldPos = new BlockPos(2, 1, 2);
		BlockPos forgedPos = new BlockPos(2, 1, 6);
		BlockPos ownPos = new BlockPos(2, 1, 10);
		ProjectorBlockEntity sold = poweredProjector(helper, soldPos);
		ProjectorBlockEntity forged = poweredProjector(helper, forgedPos);
		ProjectorBlockEntity mine = poweredProjector(helper, ownPos);
		scene.onClose(() -> {
			sold.setPlan(null);
			forged.setPlan(null);
			mine.setPlan(null);
		});
		helper.startSequence()
			.thenExecute(scene.guard(() -> {
				Component reply = sold.load(buyer, BlueprintItem.ref(done.stack()));
				helper.assertTrue(sold.plan() != null, "copie protégée chargée en survie : " + flatten(reply));
				reply = forged.load(accomplice, ref(ofCreator));
				helper.assertTrue(forged.plan() != null, "plan de B chargé en survie par le complice : " + flatten(reply));
				reply = mine.load(self, ref(own));
				helper.assertTrue(mine.plan() != null, "plan à soi chargé en créatif : " + flatten(reply));
			}))
			.thenExecuteAfter(3, scene.guard(() -> {
				helper.assertTrue(sold.isProjecting() && forged.isProjecting() && mine.isProjecting(), "projections actives");
				BlockPos soldCell = soldPos.east();
				buyer.switchMode(GameType.CREATIVE);
				hold(buyer, new ItemStack(ModItems.WELDER));
				buyer.overlays.clear();
				weld(helper, buyer, soldCell, 5);
				helper.assertBlockPresent(Blocks.AIR, soldCell);
				helper.assertValueEqual(buyer.overlays.stream().filter(message -> TestPlayers.hasKey(message, PROJECTION_DENIED)).count(), 1L,
					"refus annoncé une fois : " + describe(buyer.overlays));

				BlockPos forgedCell = forgedPos.east();
				hold(welder, new ItemStack(ModItems.WELDER));
				weld(helper, welder, forgedCell, 3);
				helper.assertBlockPresent(Blocks.AIR, forgedCell);
				helper.assertTrue(welder.overlays.stream().anyMatch(message -> TestPlayers.hasKey(message, PROJECTION_DENIED)),
					"refus annoncé : " + describe(welder.overlays));

				BlockPos ownCell = ownPos.east();
				hold(self, new ItemStack(ModItems.WELDER));
				weld(helper, self, ownCell, 3);
				helper.assertBlockPresent(ModBlocks.LIGHT_ARMOR_BLOCK, ownCell);
			}))
			.thenExecuteAfter(1, scene.guard(() -> {
				BlockPos soldCell = soldPos.east();
				buyer.switchMode(GameType.SURVIVAL);
				ConstructionTests.give(buyer, ModItems.STEEL_PLATE, 2);
				weld(helper, buyer, soldCell, 1);
				helper.assertBlockPresent(ModBlocks.LIGHT_ARMOR_BLOCK, soldCell);
				helper.setBlock(soldCell, Blocks.AIR);
				helper.setBlock(forgedPos.east(), Blocks.AIR);
				helper.setBlock(ownPos.east(), Blocks.AIR);
			}))
			.thenExecute(scene::close)
			.thenSucceed();
	}

	/** Refus de bâtir une projection en créatif (plan sans droits ou copie protégée). */
	private static final String PROJECTION_DENIED = "message.spacecraft.blueprint.projection_creative_denied";

	/**
	 * Projecteur, joueur en créatif : même règle d'accès que {@code print} au chargement. Un joueur créatif non opérateur ne charge ni
	 * le plan de la bibliothèque d'autrui, ni l'envoi d'autrui, ni une copie protégée (« introuvable », copie refusée) ; un opérateur
	 * créatif charge le plan d'autrui mais pas la copie protégée ; le joueur créatif ordinaire charge son plan de la bibliothèque et
	 * un plan partagé. Rien ne change en survie : un acheteur (autre que le créateur) charge la copie protégée, un joueur charge un
	 * plan qu'il tient en main.
	 */
	@GameTest(environment = NO_GRAVITY, structure = TopologyTests.WIDE, maxTicks = 20)
	public void creativeProjectorFollowsPrintRules(GameTestHelper helper) {
		Scene scene = new Scene(helper);
		scene.once(() -> {
			MinecraftServer server = server(helper);
			Probe owner = scene.player("projb", GameType.SURVIVAL, new BlockPos(14, 1, 1), false);
			Probe creative = scene.player("projc", GameType.CREATIVE, new BlockPos(1, 1, 1), false);
			Probe op = scene.player("projop", GameType.CREATIVE, new BlockPos(1, 1, 14), true);
			BlueprintData ofOwner = saved(helper, scene, plan(planName("ProjB"), owner.getUUID(), deck()));
			BlueprintData uploadOwner = uploaded(helper, scene, owner.getUUID(), plan(planName("ProjEnvoiB"), owner.getUUID(), deck()));
			BlueprintMarketApi.Protection protection = BlueprintMarketApi.protect(server, written(uploadOwner), owner.getUUID());
			helper.assertTrue(protection instanceof BlueprintMarketApi.Protection.Done, "copie protégée : " + protection);
			BlueprintMarketApi.Protection.Done done = (BlueprintMarketApi.Protection.Done) protection;
			UUID copyId = done.copy().id();
			scene.onClose(() -> ProtectedBlueprints.store(server).remove(copyId));
			BlueprintRef protectedRef = BlueprintItem.ref(done.stack());
			helper.assertTrue(protectedRef != null && protectedRef.id().equals(copyId), "objet de la copie protégée");
			BlockPos pos = new BlockPos(7, 1, 7);
			helper.setBlock(pos, ModBlocks.PROJECTOR.defaultBlockState().setValue(SEBlock.FACING, Direction.NORTH));
			ProjectorBlockEntity projector = helper.getBlockEntity(pos, ProjectorBlockEntity.class);
			scene.onClose(() -> projector.setPlan(null));

			Component reply = projector.load(creative, ref(ofOwner));
			helper.assertTrue(projector.plan() == null, "créatif : plan de bibliothèque d'autrui chargé");
			helper.assertTrue(TestPlayers.hasKey(reply, "message.spacecraft.blueprint.not_found")
				|| TestPlayers.hasKey(reply, "message.spacecraft.blueprint.not_found_remote"), "créatif, plan d'autrui : " + flatten(reply));
			reply = projector.load(creative, ref(uploadOwner));
			helper.assertTrue(projector.plan() == null, "créatif : envoi d'autrui chargé");
			reply = projector.load(creative, protectedRef);
			helper.assertTrue(projector.plan() == null, "créatif : copie protégée chargée");
			helper.assertTrue(TestPlayers.hasKey(reply, "message.spacecraft.blueprint.protected_creative"), "créatif, copie : " + flatten(reply));

			reply = projector.load(op, protectedRef);
			helper.assertTrue(projector.plan() == null, "opérateur créatif : copie protégée chargée");
			reply = projector.load(op, ref(ofOwner));
			helper.assertTrue(projector.plan() != null && projector.plan().id().equals(ofOwner.id()), "opérateur créatif, plan d'autrui : " + flatten(reply));
			projector.setPlan(null);

			Probe buyer = scene.player("projach", GameType.SURVIVAL, new BlockPos(14, 1, 7), false);
			reply = projector.load(buyer, protectedRef);
			helper.assertTrue(projector.plan() != null && projector.plan().id().equals(copyId), "survie : copie protégée de l'acheteur : " + flatten(reply));
			projector.setPlan(null);
			Probe survivor = scene.player("projs", GameType.SURVIVAL, new BlockPos(1, 1, 7), false);
			reply = projector.load(survivor, ref(ofOwner));
			helper.assertTrue(projector.plan() != null && projector.plan().id().equals(ofOwner.id()), "survie : règle inchangée : " + flatten(reply));
			projector.setPlan(null);

			BlueprintData own = saved(helper, scene, plan(planName("ProjSoi"), creative.getUUID(), deck()));
			BlueprintData shared = saved(helper, scene, plan(planName("ProjCommun"), null, deck()));
			reply = projector.load(creative, ref(own));
			helper.assertTrue(projector.plan() != null && projector.plan().id().equals(own.id()), "créatif : plan à soi : " + flatten(reply));
			reply = projector.load(creative, ref(shared));
			helper.assertTrue(projector.plan() != null && projector.plan().id().equals(shared.id()), "créatif : plan partagé : " + flatten(reply));
		});
	}

	private static BlueprintRef ref(BlueprintData data) {
		return new BlueprintRef(data.id(), data.name(), data.blockCount());
	}

	// --- 10. Espace ----------------------------------------------------------------------------------------------------------

	/**
	 * Dans l'espace (environnement {@code earth_clearance} : End = tranche 0 avec la Terre de test, Nether = tranche 1) : un opérateur
	 * créatif imprime dans la tranche 0, loin de la Terre (le vaisseau est dans l'End, à la position demandée), puis dans la tranche 1 en
	 * Y local (le Nether, 4 064 blocs plus haut en Y global) ; une position dans la marge de la Terre est refusée ({@code near_earth}).
	 * Une impression par tick.
	 */
	@GameTest(environment = CLEARANCE, maxTicks = 600)
	public void printInSpace(GameTestHelper helper) {
		Scene scene = new Scene(helper);
		ServerLevel end = OrbitGameTests.end(helper);
		ServerLevel nether = OrbitGameTests.nether(helper);
		Probe player = scene.player("space", GameType.CREATIVE, new BlockPos(1, 1, 1), true);
		BlueprintData data = uploaded(helper, scene, player.getUUID(), plan(planName("Orbite"), player.getUUID(), deck()));
		hold(player, written(data));
		// Tranche 0 : à ≈ 38 blocs à l'est et 44 au nord de la Terre de test (x ∈ [584,5 ; 616,5], z ∈ [−616,5 ; −584,5]), chunks forcés par
		// l'environnement.
		BlockPos endSupport = new BlockPos(655, 150, -660);
		AABB endBox = new AABB(654, 151, -661, 657, 153, -658);
		Vec3 netherColumn = Vec3.atBottomCenterOf(helper.absolutePos(new BlockPos(2, 0, 2))).add(0.0, 0.0, 64.0 * 3);
		BlockPos netherSupport = BlockPos.containing(netherColumn.x, 130, netherColumn.z);
		scene.onClose(() -> OrbitGameTests.forceNether(nether, netherColumn, false));
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(LevelOccupancyProbe.chunksReady(end, endBox) && OrbitGameTests.netherReady(nether, netherColumn),
				"chunks pas encore prêts"))
			.thenExecute(scene.guard(() -> {
				Set<UUID> beforeEnd = ships(end);
				perform(player.createCommandSourceStack(), "execute in minecraft:the_end run " + COMMAND + " hand " + at(endSupport));
				ShipEntity ship = onlyCreated(helper, scene, end, beforeEnd, "tranche 0");
				helper.assertTrue(ship.level() == end, "vaisseau dans l'End");
				AABB box = ship.getWorldBounds();
				helper.assertTrue(box.minX == 654 && box.minY == 151 && box.minZ == -661 && box.maxX == 657 && box.maxY == 153 && box.maxZ == -658,
					"position demandée : " + box);
			}))
			.thenExecuteAfter(1, scene.guard(() -> {
				Set<UUID> beforeNether = ships(nether);
				perform(player.createCommandSourceStack(), "execute in minecraft:the_nether run " + COMMAND + " hand " + at(netherSupport));
				ShipEntity high = onlyCreated(helper, scene, nether, beforeNether, "tranche 1");
				helper.assertTrue(high.getWorldBounds().minY == netherSupport.getY() + 1, "Y local dans la tranche 1 : " + high.getWorldBounds());
			}))
			.thenExecuteAfter(1, scene.guard(() -> {
				player.clearMessages();
				Set<UUID> beforeEarth = ships(end);
				perform(player.createCommandSourceStack(), "execute in minecraft:the_end run " + COMMAND + " hand " + at(new BlockPos(620, 119, -600)));
				assertTold(helper, player, PRINT + "near_earth", "marge de la Terre");
				assertNoneCreated(helper, end, beforeEarth, "marge de la Terre");
			}))
			.thenExecute(scene::close)
			.thenSucceed();
	}

	// --- 11. Délais ------------------------------------------------------------------------------------------------------------

	/**
	 * Délais. Joueur ordinaire : dès que son plan est résolu, 1 s même si l'impression est refusée (ici place prise ; essai
	 * suivant au tick d'après : {@code cooldown}), 5 s après une impression réussie (essai 21 ticks plus tard : {@code cooldown}).
	 * Gestionnaire : pas de délai, mais au plus une impression par tick (la seconde du même tick : {@code cooldown} ; au tick
	 * suivant : imprimée).
	 */
	@GameTest(environment = NO_GRAVITY, structure = TopologyTests.WIDE, maxTicks = 100)
	public void cooldown(GameTestHelper helper) {
		Scene scene = new Scene(helper);
		ServerLevel level = helper.getLevel();
		Probe player = scene.player("cool", GameType.CREATIVE, new BlockPos(1, 1, 1), false);
		BlueprintData data = uploaded(helper, scene, player.getUUID(), plan(planName("Delai"), player.getUUID(), deck()));
		hold(player, written(data));
		Probe op = scene.player("coolop", GameType.CREATIVE, new BlockPos(1, 1, 14), true);
		BlueprintData opData = uploaded(helper, scene, op.getUUID(), plan(planName("DelaiOp"), op.getUUID(), deck()));
		hold(op, written(opData));
		// Refus à sa portée : pierre dans le creux du plan (boîte (4..6, 1..2, 4..6), creux en (4, 2, 4)).
		BlockPos stone = new BlockPos(4, 2, 4);
		scene.onClose(() -> helper.setBlock(stone, Blocks.AIR));
		helper.startSequence()
			.thenExecute(scene.guard(() -> {
				Set<UUID> before = ships(level);
				helper.setBlock(stone, Blocks.STONE);
				helper.assertValueEqual(run(player.createCommandSourceStack(), COMMAND + " hand " + at(helper.absolutePos(new BlockPos(5, 0, 5)))), 0,
					"refus, place prise");
				assertTold(helper, player, PRINT + "occupied", "refus, place prise");
				helper.setBlock(stone, Blocks.AIR);

				helper.assertValueEqual(run(op.createCommandSourceStack(), COMMAND + " hand " + at(helper.absolutePos(new BlockPos(5, -1, 11)))), 1,
					"gestionnaire, première impression");
				onlyCreated(helper, scene, level, before, "gestionnaire, première impression");
				Set<UUID> afterOp = ships(level);
				helper.assertValueEqual(run(op.createCommandSourceStack(), COMMAND + " hand " + at(helper.absolutePos(new BlockPos(11, -1, 11)))), 0,
					"gestionnaire, même tick");
				assertTold(helper, op, PRINT + "one_per_tick", "gestionnaire, même tick");
				helper.assertFalse(op.told(PRINT + "cooldown"), "gestionnaire : pas de délai annoncé");
				assertNoneCreated(helper, level, afterOp, "gestionnaire, même tick");
			}))
			.thenExecuteAfter(1, scene.guard(() -> {
				Set<UUID> before = ships(level);
				player.clearMessages();
				helper.assertValueEqual(run(player.createCommandSourceStack(), COMMAND + " hand " + at(helper.absolutePos(new BlockPos(5, -1, 5)))), 0,
					"tick suivant un refus");
				assertTold(helper, player, PRINT + "cooldown", "tick suivant un refus");
				assertNoneCreated(helper, level, before, "tick suivant un refus");

				helper.assertValueEqual(run(op.createCommandSourceStack(), COMMAND + " hand " + at(helper.absolutePos(new BlockPos(11, -1, 11)))), 1,
					"gestionnaire, tick suivant");
				onlyCreated(helper, scene, level, before, "gestionnaire, tick suivant");
			}))
			.thenExecuteAfter(AFTER_SHORT_DELAY, scene.guard(() -> {
				Set<UUID> before = ships(level);
				helper.assertValueEqual(run(player.createCommandSourceStack(), COMMAND + " hand " + at(helper.absolutePos(new BlockPos(5, -1, 5)))), 1,
					"après le délai de 1 s");
				onlyCreated(helper, scene, level, before, "après le délai de 1 s");
			}))
			.thenExecuteAfter(AFTER_SHORT_DELAY, scene.guard(() -> {
				Set<UUID> before = ships(level);
				player.clearMessages();
				helper.assertValueEqual(run(player.createCommandSourceStack(), COMMAND + " hand " + at(helper.absolutePos(new BlockPos(11, -1, 5)))), 0,
					"une seconde après une impression");
				assertTold(helper, player, PRINT + "cooldown", "une seconde après une impression");
				assertNoneCreated(helper, level, before, "une seconde après une impression");
			}))
			.thenExecute(scene::close)
			.thenSucceed();
	}

	// --- 12. Zones protégées --------------------------------------------------------------------------------------------------

	/** Joueurs dont un mod de protection refuse la casse (écouteur de test). */
	private static final Set<UUID> DENY_BREAK = ConcurrentHashMap.newKeySet();
	/** Case (monde) où un mod de protection refuse la casse à un joueur suivi, et elle seule (écouteur de test). */
	static final Map<UUID, BlockPos> DENY_BREAK_AT = new ConcurrentHashMap<>();
	/** Pour chaque casse demandée à un joueur suivi : était-elle marquée comme simulée ({@code ShipProtection.simulating}) ? */
	private static final Map<UUID, List<Boolean>> BREAKS_SEEN = new ConcurrentHashMap<>();
	/** Objets en main vus par un mod de protection au clic simulé, par joueur suivi (écouteur de test). */
	private static final Map<UUID, List<ItemStack>> HANDS_SEEN = new ConcurrentHashMap<>();
	private static boolean protectionListeners;

	/** Écouteurs de protection de test (une fois par serveur de test ; sans effet hors des joueurs suivis). */
	static synchronized void listenProtection() {
		if (protectionListeners) {
			return;
		}
		protectionListeners = true;
		PlayerBlockBreakEvents.BEFORE.register((level, player, pos, state, blockEntity) -> {
			List<Boolean> breaks = BREAKS_SEEN.get(player.getUUID());
			if (breaks != null) {
				breaks.add(ShipProtection.simulating());
			}
			return !DENY_BREAK.contains(player.getUUID()) && !pos.equals(DENY_BREAK_AT.get(player.getUUID()));
		});
		UseBlockCallback.EVENT.register((player, level, hand, hit) -> {
			List<ItemStack> seen = HANDS_SEEN.get(player.getUUID());
			if (seen != null) {
				seen.add(player.getItemInHand(hand).copy());
			}
			return InteractionResult.PASS;
		});
	}

	/**
	 * Zones protégées comme une vraie pose : un mod de protection qui refuse la casse sur la zone refuse l'impression
	 * ({@code protected_area}, rien créé) ; au clic simulé, le joueur tient un objet de bloc (pas le plan) ; la casse demandée est
	 * marquée comme simulée ({@code ShipProtection.simulating}) ; sa main est rendue intacte (le même objet), refus ou réussite.
	 */
	@GameTest(environment = NO_GRAVITY, structure = TopologyTests.WIDE, maxTicks = 20)
	public void protectedAreaLikeARealPlacement(GameTestHelper helper) {
		listenProtection();
		Scene scene = new Scene(helper);
		scene.once(() -> {
			ServerLevel level = helper.getLevel();
			Set<UUID> before = ships(level);
			Probe denied = scene.player("zone", GameType.CREATIVE, new BlockPos(1, 1, 1), true);
			DENY_BREAK.add(denied.getUUID());
			scene.onClose(() -> DENY_BREAK.remove(denied.getUUID()));
			ItemStack deniedHeld = written(uploaded(helper, scene, denied.getUUID(), plan(planName("Zone"), denied.getUUID(), deck())));
			hold(denied, deniedHeld);
			helper.assertValueEqual(run(denied.createCommandSourceStack(), COMMAND + " hand " + at(helper.absolutePos(new BlockPos(5, -1, 5)))), 0,
				"casse refusée");
			assertTold(helper, denied, PRINT + "protected_area", "casse refusée");
			assertNoneCreated(helper, level, before, "casse refusée");
			helper.assertTrue(denied.getMainHandItem() == deniedHeld, "main rendue après un refus : " + denied.getMainHandItem());

			Probe watched = scene.player("main", GameType.CREATIVE, new BlockPos(1, 1, 14), true);
			List<ItemStack> seen = new CopyOnWriteArrayList<>();
			HANDS_SEEN.put(watched.getUUID(), seen);
			List<Boolean> breaks = new CopyOnWriteArrayList<>();
			BREAKS_SEEN.put(watched.getUUID(), breaks);
			scene.onClose(() -> {
				HANDS_SEEN.remove(watched.getUUID());
				BREAKS_SEEN.remove(watched.getUUID());
			});
			ItemStack watchedHeld = written(uploaded(helper, scene, watched.getUUID(), plan(planName("Main"), watched.getUUID(), deck())));
			hold(watched, watchedHeld);
			helper.assertValueEqual(run(watched.createCommandSourceStack(), COMMAND + " hand " + at(helper.absolutePos(new BlockPos(11, -1, 11)))), 1,
				"impression suivie");
			onlyCreated(helper, scene, level, before, "impression suivie");
			helper.assertFalse(seen.isEmpty(), "clic simulé vu par le mod de protection");
			helper.assertTrue(seen.stream().allMatch(stack -> stack.getItem() instanceof BlockItem && !stack.is(ModItems.BLUEPRINT)),
				"objet de bloc en main au clic simulé : " + seen.stream().map(ItemStack::toString).distinct().toList());
			helper.assertTrue(watched.getMainHandItem() == watchedHeld, "main rendue après une impression : " + watched.getMainHandItem());
			helper.assertTrue(!breaks.isEmpty() && breaks.stream().allMatch(Boolean::booleanValue), "casse simulée marquée : " + breaks);
		});
	}

	/**
	 * Position d'une zone protégée, comme celle d'un bloc qui gêne : donnée à un joueur ordinaire seulement à 64 blocs au plus de lui
	 * ({@code protected_area}) ; au-delà, « une zone protégée gêne » sans position ({@code protected_area_far}). Colonne de
	 * {@value #TALL} blocs posée au-dessus du joueur, casse refusée sur une seule case : son sommet, puis une case basse.
	 */
	@GameTest(environment = NO_GRAVITY, structure = TopologyTests.WIDE, maxTicks = 20)
	public void protectedAreaPositionOnlyNearby(GameTestHelper helper) {
		listenProtection();
		Scene scene = new Scene(helper);
		scene.once(() -> {
			ServerLevel level = helper.getLevel();
			Probe remote = scene.player("zoneloin", GameType.CREATIVE, new BlockPos(1, 1, 5), false);
			BlockPos farCell = helper.absolutePos(new BlockPos(3, ABOVE_CEILING + TALL, 5));
			DENY_BREAK_AT.put(remote.getUUID(), farCell);
			scene.onClose(() -> DENY_BREAK_AT.remove(remote.getUUID()));
			hold(remote, written(uploaded(helper, scene, remote.getUUID(), plan(planName("ZoneLoin"), remote.getUUID(), column(TALL)))));
			Set<UUID> beforeFar = ships(level);
			helper.assertValueEqual(run(remote.createCommandSourceStack(), COMMAND + " hand " + at(helper.absolutePos(new BlockPos(3, ABOVE_CEILING, 5)))),
				0, "zone à plus de 64 blocs");
			assertTold(helper, remote, PRINT + "protected_area_far", "zone à plus de 64 blocs");
			helper.assertTrue(remote.messages.stream().noneMatch(message -> flatten(message).contains(farCell.toShortString())),
				"position révélée : " + describe(remote.messages));
			assertNoneCreated(helper, level, beforeFar, "zone à plus de 64 blocs");

			Probe near = scene.player("zonepres", GameType.CREATIVE, new BlockPos(1, 1, 9), false);
			BlockPos nearCell = helper.absolutePos(new BlockPos(3, ABOVE_CEILING + 2, 9));
			DENY_BREAK_AT.put(near.getUUID(), nearCell);
			scene.onClose(() -> DENY_BREAK_AT.remove(near.getUUID()));
			hold(near, written(uploaded(helper, scene, near.getUUID(), plan(planName("ZonePres"), near.getUUID(), column(TALL)))));
			Set<UUID> beforeNear = ships(level);
			helper.assertValueEqual(run(near.createCommandSourceStack(), COMMAND + " hand " + at(helper.absolutePos(new BlockPos(3, ABOVE_CEILING, 9)))),
				0, "zone proche");
			TranslatableContents area = find(near.messages, PRINT + "protected_area");
			helper.assertTrue(area != null && flatten(Component.translatable(area.getKey(), area.getArgs())).contains(nearCell.toShortString()),
				"position de la zone proche : " + describe(near.messages));
			assertNoneCreated(helper, level, beforeNear, "zone proche");
		});
	}

	// --- 13. Coût ------------------------------------------------------------------------------------------------------------

	/** Borne d'une impression au premier tour (à froid, ms), contrôles, création, block entities et contenu compris. */
	static final long PRINT_COLD_BUDGET_MS = 250;
	/** Borne d'une impression au second tour (à chaud, ms), même mesure. */
	static final long PRINT_WARM_BUDGET_MS = 150;
	/** Côté du cadre d'arêtes du banc de la boîte large (64³ = 262 144 cases, le volume borné des impressions). */
	private static final int FRAME_SIDE = 64;
	/** Ticks de repos entre l'eau posée (lumière recalculée) et la mesure. */
	private static final int FLOOD_SETTLE_TICKS = 40;
	/**
	 * Zone du banc : 64 × 4 × 64 ({@code data/spacecraft-test/gametest/structure/empty_64x4x64.snbt}), l'emprise de la boîte large
	 * (x et z de 0 à 63) : aucun autre test n'est posé dessous. Dans la zone de 8 par défaut, la boîte couvrait les quatre tests
	 * suivants de la rangée et les quatre rangées d'après.
	 */
	private static final String BENCH = "spacecraft-test:empty_64x4x64";
	/**
	 * Pose et retrait de l'eau du banc : sans mise à jour de forme des voisines ({@link Block#UPDATE_KNOWN_SHAPE}), aucun écoulement
	 * n'est programmé (suite complète du 2026-12-16 : avec les seules {@code UPDATE_CLIENTS | UPDATE_SKIP_ON_PLACE}, chaque eau posée
	 * programmait l'écoulement de ses voisines ; la couche du fond tombait, plus de 70 000 blocs d'eau hors de la boîte avant la mesure,
	 * plus de 150 000 encore après le nettoyage, jusqu'au sol, sans lumière du ciel dessous : un test posé plus tard sous l'ancienne
	 * boîte, {@code SolarOrientationGameTests#overworldEastFaceGetsThreeQuartersOfTheTop}, ne voyait plus le ciel).
	 */
	private static final int FLOOD_FLAGS = Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE | Block.UPDATE_SKIP_ON_PLACE;

	/**
	 * Coût d'une impression (dans le tick du joueur), par un opérateur créatif (zones protégées vérifiées) dans des chunks forcés, deux
	 * tours (le premier à froid) : coque de 5 000 blocs ({@link PerfShips#hull5000}), pavé plein de 32 × 16 × 32 = 16 384 blocs (plafond
	 * {@link BlueprintSettings#MAX_BLOCKS_CEILING}, réglage monté le temps du test), et boîte large : cadre des 12 arêtes d'un cube de 64
	 * (752 blocs, boîte de 262 144 cases) posé dans de l'eau, pire cas de la sonde (aucune section vide, aucun bloc qui arrête le
	 * parcours). Mesure : impression, block entities chargées, contenu complet encodé ({@link ShipContentsPayload}, sous sa taille
	 * maximale). Bornes : {@value #PRINT_COLD_BUDGET_MS} ms à froid, {@value #PRINT_WARM_BUDGET_MS} ms à chaud ; mesures journalisées
	 * ({@code [ShipPerf] impression}).
	 */
	@GameTest(environment = SHIP_PERF, structure = BENCH, maxTicks = 1_200)
	public void printCost(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		Scene scene = new Scene(helper);
		Probe op = scene.player("banc", GameType.CREATIVE, new BlockPos(0, 1, 0), true);
		ShipBlockStorage solid = new ShipBlockStorage();
		TopologyTests.box(solid, BlockPos.ZERO, new BlockPos(31, 15, 31), TopologyTests.armor());
		ShipBlockStorage frame = new ShipBlockStorage();
		int last = FRAME_SIDE - 1;
		for (int i = 0; i < FRAME_SIDE; i++) {
			for (int a = 0; a <= last; a += last) {
				for (int b = 0; b <= last; b += last) {
					frame.setBlockState(new BlockPos(i, a, b), TopologyTests.armor());
					frame.setBlockState(new BlockPos(a, i, b), TopologyTests.armor());
					frame.setBlockState(new BlockPos(a, b, i), TopologyTests.armor());
				}
			}
		}
		BlueprintData hull = plan(planName("Coque"), op.getUUID(), PerfShips.hull5000());
		BlueprintData cube = plan(planName("Pave"), op.getUUID(), solid);
		BlueprintData wide = plan(planName("Cadre"), op.getUUID(), frame);
		BlockPos min = helper.absolutePos(new BlockPos(0, 48, 0));
		BlockPos max = min.offset(31, 15, 31);
		AABB bench = new AABB(min.getX(), min.getY(), min.getZ(), max.getX() + 1, max.getY() + 1, max.getZ() + 1);
		BlockPos wideMin = helper.absolutePos(new BlockPos(0, 80, 0));
		BlockPos wideMax = wideMin.offset(last, last, last);
		AABB wideBench = new AABB(wideMin.getX(), wideMin.getY(), wideMin.getZ(), wideMax.getX() + 1, wideMax.getY() + 1, wideMax.getZ() + 1);
		LongSet forced = TopologyTests.forceChunks(level, wideMin.offset(-16, 0, -16), wideMax.offset(16, 0, 16));
		int planMax = BlueprintSettings.MAX_BLOCKS.get();
		boolean[] flooded = {false};
		scene.onClose(() -> {
			BlueprintSettings.MAX_BLOCKS.set(planMax);
			if (flooded[0]) {
				for (BlockPos pos : BlockPos.betweenClosed(wideMin, wideMax)) {
					level.setBlock(pos, Blocks.AIR.defaultBlockState(), FLOOD_FLAGS);
				}
			}
			TopologyTests.releaseChunks(level, forced);
		});
		BlueprintPrinter.Request request = new BlueprintPrinter.Request(op.getUUID(), op.getScoreboardName(), op, "banc", true);
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(LevelOccupancyProbe.chunksReady(level, bench) && LevelOccupancyProbe.chunksReady(level, wideBench),
				"chunks du banc pas encore prêts"))
			.thenExecute(scene.guard(() -> {
				flooded[0] = true;
				BlockState water = Blocks.WATER.defaultBlockState();
				for (BlockPos pos : BlockPos.betweenClosed(wideMin, wideMax)) {
					level.setBlock(pos, water, FLOOD_FLAGS);
				}
			}))
			// L'eau posée (262 144 cases) laisse de la lumière à recalculer : mesure une fois le moteur de lumière au repos.
			.thenWaitUntil(() -> helper.assertFalse(level.getChunkSource().getLightEngine().hasLightWork(), "lumière pas encore recalculée"))
			.thenExecuteAfter(FLOOD_SETTLE_TICKS, scene.guard(() -> {
				BlueprintSettings.MAX_BLOCKS.set(BlueprintSettings.MAX_BLOCKS_CEILING);
				try {
					helper.assertValueEqual(cube.blockCount(), BlueprintSettings.MAX_BLOCKS_CEILING, "pavé au plafond des plans");
					helper.assertValueEqual(BlueprintTransform.volume(wide.bounds()), (long) FRAME_SIDE * FRAME_SIDE * FRAME_SIDE, "boîte large");
					StringBuilder report = new StringBuilder();
					for (int round = 1; round <= 2; round++) {
						long budget = round == 1 ? PRINT_COLD_BUDGET_MS : PRINT_WARM_BUDGET_MS;
						for (BlueprintData data : List.of(hull, cube, wide)) {
							BlockPos at = data == wide ? wideMin : min;
							long start = System.nanoTime();
							BlueprintPrinter.Result result = BlueprintPrinter.print(level, data, new BlueprintPrinter.Placement(at, AxisRotation.IDENTITY),
								request);
							if (!(result instanceof BlueprintPrinter.Result.Printed printed)) {
								throw helper.assertionException(Component.literal("impression du banc refusée : " + result));
							}
							ShipEntity ship = printed.ship();
							ShipBlockEntityHost host = ship.blockEntityHost();
							if (host != null) {
								host.ensureLoaded();
							}
							int size = ShipContentsPayload.of(ship.getId(), ship.getStorage(), ship.getSeedOrigin()).encodedSize();
							long nanos = System.nanoTime() - start;
							ship.discard();
							report.append(String.format(Locale.ROOT, "tour %d, %d blocs (boîte de %d cases) : %.1f ms (borne %d), contenu %.1f Kio ; ",
								round, data.blockCount(), BlueprintTransform.volume(data.bounds()), nanos / 1.0e6, budget, size / 1024.0));
							helper.assertValueEqual(ship.getStorage().blockCount(), data.blockCount(), "blocs imprimés");
							helper.assertTrue(nanos / 1_000_000 < budget, "impression de " + data.blockCount() + " blocs au tour " + round + " : "
								+ nanos / 1_000_000 + " ms");
							helper.assertTrue(size <= ShipContentsPayload.MAX_SIZE, "contenu de " + data.blockCount() + " blocs : " + size + " octets");
						}
					}
					SpaceCraft.LOGGER.info("[ShipPerf] impression d'un plan : {}", report);
				} finally {
					BlueprintSettings.MAX_BLOCKS.set(planMax);
				}
			}))
			.thenExecute(scene::close)
			.thenSucceed();
	}
}
