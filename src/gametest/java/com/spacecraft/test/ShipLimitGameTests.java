package com.spacecraft.test;

import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.spacecraft.api.ShipLimitApi;
import com.spacecraft.config.ServerConfigData;
import com.spacecraft.content.block.multicell.FootprintBlock;
import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.blockentity.CargoContainerBlockEntity;
import com.spacecraft.content.blockentity.mech.JointBaseBlockEntity;
import com.spacecraft.core.TestHooks;
import com.spacecraft.core.definition.ConstructionDefinitions;
import com.spacecraft.grid.construction.ComponentSource;
import com.spacecraft.grid.construction.ConstructionService;
import com.spacecraft.grid.construction.MultiCellBlock;
import com.spacecraft.logic.ActionArg;
import com.spacecraft.logic.ActionService;
import com.spacecraft.logic.ActionSlot;
import com.spacecraft.logic.ActionTarget;
import com.spacecraft.logic.Agent;
import com.spacecraft.logic.config.ConfigValue;
import com.spacecraft.network.payload.ShipInteractPayload;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.ship.interact.ShipInteractionService;
import com.spacecraft.ship.limit.SingleBlockGrids;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.ShipRegistry;
import com.spacecraft.ship.assembly.MergeService;
import com.spacecraft.ship.assembly.ShipAssembler;
import com.spacecraft.ship.assembly.ShipDisassembler;
import com.spacecraft.ship.assembly.ShipOperationResult;
import com.spacecraft.ship.assembly.ShipSplitter;
import com.spacecraft.ship.dock.DockLink;
import com.spacecraft.ship.dock.Endpoint;
import com.spacecraft.ship.dock.LocalTransform;
import com.spacecraft.ship.joint.JointAxis;
import com.spacecraft.ship.joint.JointEnd;
import com.spacecraft.ship.joint.JointHeads;
import com.spacecraft.ship.joint.JointKind;
import com.spacecraft.ship.limit.ShipLimitCache;
import com.spacecraft.ship.limit.ShipLimitSettings;
import com.spacecraft.ship.limit.ShipLimits;
import com.spacecraft.ship.math.AxisRotation;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.test.TestPlayers.Probe;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.players.NameAndId;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3d;
import org.jspecify.annotations.Nullable;

/**
 * Limite de vaisseaux par joueur selon son grade ({@link ShipLimits}, lot {@code ship_limits} : gravité des vaisseaux coupée,
 * limite par défaut à 0). La méta LuckPerms et l'exemption passent par les coutures de test ({@link TestHooks#setShipLimitMeta},
 * {@link TestHooks#setShipLimitBypass}) : LuckPerms n'est pas chargé dans les tests, la façade retombe sur les opérateurs.
 *
 * <p>Les tests d'un lot tournent ensemble dans le même niveau : chacun a ses propres joueurs (UUID uniques), donc ses propres
 * comptes. Seul {@link #serverSettingAndZeroMeanNoLimit} touche au réglage {@code ships.default_limit}, dans un seul appel (fil du
 * serveur) : aucun autre test ne voit la valeur changée, et ses joueurs ont tous une méta, qui prime sur le réglage.
 */
public class ShipLimitGameTests {
	private static final String LIMITS = "spacecraft-test:ship_limits";
	private static final String REACHED = "message.spacecraft.ship.limit.reached";
	private static final String DETAIL = "message.spacecraft.ship.limit.detail";
	private static final String IN_WORLD = "message.spacecraft.ship.limit.in_world";
	private static final String STORED = "message.spacecraft.ship.limit.stored";
	private static final String STATUS = "message.spacecraft.ship.limit.status";
	private static final String STATUS_UNLIMITED = "message.spacecraft.ship.limit.status_unlimited";
	private static final String STATUS_EXEMPT = "message.spacecraft.ship.limit.status_exempt";
	private static final String OFFLINE_NOTE = "message.spacecraft.ship.limit.offline_note";
	private static final String REACHED_GROW = "message.spacecraft.ship.limit.reached_grow";
	private static final String REACHED_DETACH = "message.spacecraft.ship.limit.reached_detach";
	private static final String RANK_UNAVAILABLE = "message.spacecraft.ship.limit.rank_unavailable";
	private static final String RANK_CACHED = "message.spacecraft.ship.limit.rank_cached";
	private static final String REACHED_DISASSEMBLE_BASE = "message.spacecraft.ship.limit.reached_disassemble_base";
	private static final String LIST_ENTRY = "message.spacecraft.ship.limit.list_entry";
	private static final String LIST_BLOCKS = "message.spacecraft.ship.limit.list_blocks";
	private static final String LIST_UNLOADED = "message.spacecraft.ship.limit.list_unloaded";
	private static final String LIST_EXTERNAL = "message.spacecraft.ship.limit.list_external";
	private static final String LIST_MORE = "message.spacecraft.ship.limit.list_more";
	/** Fournisseur externe du test de la commande (distinct de celui du lot, qu'un autre test remplace en même temps). */
	private static final String COMMAND_PROVIDER = "spacecraft-test-command";

	/**
	 * Sites d'assemblage (relatifs) : deux blocs d'armure superposés chacun (un vaisseau d'un seul bloc ne compte pas), à deux blocs
	 * d'écart (jamais reliés entre eux).
	 */
	private static final List<BlockPos> SITES = List.of(new BlockPos(1, 1, 1), new BlockPos(3, 1, 1), new BlockPos(5, 1, 1),
		new BlockPos(1, 1, 3), new BlockPos(3, 1, 3), new BlockPos(5, 1, 3), new BlockPos(1, 1, 5), new BlockPos(3, 1, 5),
		new BlockPos(5, 1, 5));

	/**
	 * Joueurs, vaisseaux et entrées de registre d'un test, retirés à la fin quoi qu'il arrive (réutilisée par
	 * {@link BaseLimitGameTests}).
	 */
	static final class Scene {
		final GameTestHelper helper;
		final ServerLevel level;
		final MinecraftServer server;
		private final List<Probe> players = new ArrayList<>();
		private final List<ShipEntity> ships = new ArrayList<>();
		private final List<UUID> entries = new ArrayList<>();
		private final List<UUID> hooked = new ArrayList<>();
		private final List<String> providers = new ArrayList<>();
		private final List<Runnable> cleanups = new ArrayList<>();
		private boolean closed;

		Scene(GameTestHelper helper) {
			this.helper = helper;
			this.level = helper.getLevel();
			this.server = level.getServer();
		}

		/** Joueur de test (survie), sans méta. */
		Probe player(String prefix, boolean operator) {
			Probe player = TestPlayers.probe(helper, GameType.SURVIVAL, new BlockPos(0, 1, 7), TestPlayers.validName(prefix), operator);
			players.add(player);
			hooked.add(player.getUUID());
			return player;
		}

		/** Méta {@code spacecraft.max_ships} du joueur (null : aucune). */
		void meta(UUID player, @Nullable String value) {
			hook(player);
			TestHooks.setShipLimitMeta(player, value);
		}

		/** Coutures de ce joueur (méta, exemption, réponse à distance) et ses valeurs connues retirées à la fin. */
		void hook(UUID player) {
			if (!hooked.contains(player)) {
				hooked.add(player);
			}
		}

		ShipEntity keep(ShipEntity ship) {
			ships.add(ship);
			return ship;
		}

		/** Pose deux blocs d'armure au site {@code index} et les assemble au nom de {@code player}. */
		ShipOperationResult assemble(Probe player, int index) {
			BlockPos site = SITES.get(index);
			helper.setBlock(site, ModBlocks.LIGHT_ARMOR_BLOCK);
			helper.setBlock(site.above(), ModBlocks.LIGHT_ARMOR_BLOCK);
			ShipOperationResult result = ShipAssembler.assemble(level, helper.absolutePos(site), player);
			if (result.success() && result.ship() != null) {
				keep(result.ship());
			}
			return result;
		}

		ShipEntity assembled(Probe player, int index, String what) {
			ShipOperationResult result = assemble(player, index);
			helper.assertTrue(result.success(), what + " : assemblage refusé (" + result.message().getString() + ")");
			return result.ship();
		}

		/** Refus de la limite au site {@code index} : message {@code reached} total/limite, site intact, aucun vaisseau créé. */
		ShipOperationResult refused(Probe player, int index, int total, int limit, String what) {
			int before = ShipManager.get(level).size();
			ShipOperationResult result = assemble(player, index);
			assertReached(helper, result, total, limit, what);
			helper.assertBlockPresent(ModBlocks.LIGHT_ARMOR_BLOCK, SITES.get(index));
			helper.assertBlockPresent(ModBlocks.LIGHT_ARMOR_BLOCK, SITES.get(index).above());
			helper.assertValueEqual(ShipManager.get(level).size(), before, what + " : vaisseaux chargés");
			return result;
		}

		/** Vaisseau hors du monde (jamais ajouté au niveau) de {@code owner}, noté au registre comme un vaisseau déchargé. */
		ShipEntity unloaded(ServerLevel where, UUID owner, String ownerName) {
			return unloaded(where, owner, ownerName, null);
		}

		/**
		 * Comme {@link #unloaded(ServerLevel, UUID, String)} ; {@code jointBase} non null : le vaisseau est la tête d'un rotor dont
		 * la base est de ce côté (vaisseau : sous-grille ; monde : vaisseau compté).
		 */
		ShipEntity unloaded(ServerLevel where, UUID owner, String ownerName, @Nullable Endpoint jointBase) {
			ShipBlockStorage storage = new ShipBlockStorage();
			storage.setBlockState(BlockPos.ZERO, ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
			storage.setBlockState(BlockPos.ZERO.above(), ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
			ShipEntity ship = ShipEntity.create(where, storage, helper.absolutePos(new BlockPos(4, 5, 4)));
			ship.setOwner(owner, ownerName);
			if (jointBase != null) {
				BlockPos basePos = new BlockPos(0, -1, 0);
				ship.dock().addLink(new DockLink(DockLink.Kind.JOINT, BlockPos.ZERO, jointBase, basePos, LocalTransform.IDENTITY, false,
					new JointEnd(JointAxis.spawn(JointKind.ROTOR, basePos, Direction.UP), false)));
			}
			ShipRegistry.get(server).update(ship);
			entries.add(ship.getUUID());
			return ship;
		}

		/** Nettoyage propre au test, fait à la fermeture (avant le départ des joueurs), dans l'ordre d'ajout. */
		void onClose(Runnable cleanup) {
			cleanups.add(cleanup);
		}

		/** Fournisseur externe déclaré par le test, retiré à la fin. */
		void provider(String modId, Component label, Function<UUID, List<UUID>> ships) {
			if (!providers.contains(modId)) {
				providers.add(modId);
			}
			ShipLimitApi.setExternalShips(modId, label, ships);
		}

		void close() {
			if (closed) {
				return;
			}
			closed = true;
			for (Runnable cleanup : cleanups) {
				cleanup.run();
			}
			ShipRegistry registry = ShipRegistry.get(server);
			for (ShipEntity ship : ships) {
				if (!ship.isRemoved()) {
					ship.discard();
				}
			}
			for (UUID entry : entries) {
				registry.remove(entry);
			}
			for (UUID player : hooked) {
				TestHooks.setShipLimitMeta(player, null);
				TestHooks.setShipLimitBypass(player, false);
				TestHooks.setShipLimitRemoteMeta(player, null);
				ShipLimits.forget(server, player);
			}
			for (String modId : providers) {
				ShipLimitApi.setExternalShips(modId, null, null);
			}
			for (Probe player : players) {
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
		 * Étape d'une séquence qui referme la scène si elle échoue (l'erreur est relancée). Jamais pour une attente
		 * ({@code thenWaitUntil}), qui échoue à chaque tick tant que sa condition n'est pas remplie.
		 */
		Runnable guard(Runnable body) {
			return () -> {
				try {
					body.run();
				} catch (RuntimeException | Error failure) {
					close();
					throw failure;
				}
			};
		}

		/** Dernière étape : la scène est refermée quoi qu'il arrive. */
		Runnable last(Runnable body) {
			return () -> {
				try {
					body.run();
				} finally {
					close();
				}
			};
		}
	}

	private static void assertReached(GameTestHelper helper, ShipOperationResult result, int total, int limit, String what) {
		helper.assertFalse(result.success(), what + " : assemblage permis");
		if (!(result.message().getContents() instanceof TranslatableContents contents) || !contents.getKey().equals(REACHED)) {
			throw helper.assertionException(Component.literal(what + " : refus inattendu « " + result.message().getString() + " »"));
		}
		Object[] args = contents.getArgs();
		helper.assertValueEqual(args[0], total, what + " : vaisseaux comptés");
		helper.assertValueEqual(args[1], limit, what + " : limite");
	}

	static int run(MinecraftServer server, CommandSourceStack source, String command) {
		try {
			return server.getCommands().getDispatcher().execute(command, source);
		} catch (CommandSyntaxException e) {
			return -1;
		}
	}

	/** Dernier message système de clé {@code key} reçu par le joueur. */
	private static TranslatableContents lastMessage(GameTestHelper helper, Probe player, String key) {
		return (TranslatableContents) lastComponent(helper, player.messages, key).getContents();
	}

	/** Dernier message de {@code messages} (système ou barre d'action) de clé {@code key}, en entier (notes et liste comprises). */
	static Component lastComponent(GameTestHelper helper, List<Component> messages, String key) {
		for (int i = messages.size() - 1; i >= 0; i--) {
			if (messages.get(i).getContents() instanceof TranslatableContents contents && contents.getKey().equals(key)) {
				return messages.get(i);
			}
		}
		throw helper.assertionException(Component.literal("message « " + key + " » attendu, reçus : " + messages));
	}

	/** Premier élément de clé {@code key} dans un message (arguments et suites compris), ou null. */
	static @Nullable TranslatableContents find(Component message, String key) {
		if (message.getContents() instanceof TranslatableContents contents) {
			if (contents.getKey().equals(key)) {
				return contents;
			}
			for (Object argument : contents.getArgs()) {
				TranslatableContents found = argument instanceof Component child ? find(child, key) : null;
				if (found != null) {
					return found;
				}
			}
		}
		for (Component sibling : message.getSiblings()) {
			TranslatableContents found = find(sibling, key);
			if (found != null) {
				return found;
			}
		}
		return null;
	}

	/** Nombre d'éléments de clé {@code key} parmi les suites d'un message (lignes de la liste). */
	private static int occurrences(Component message, String key) {
		int count = message.getContents() instanceof TranslatableContents contents && contents.getKey().equals(key) ? 1 : 0;
		for (Component sibling : message.getSiblings()) {
			count += occurrences(sibling, key);
		}
		return count;
	}

	/** Refus de la limite de clé {@code key} (articulations : barre d'action) avec ce compte et cette limite. */
	static void assertRefusal(GameTestHelper helper, @Nullable Component message, String key, int total, int limit, String what) {
		if (message == null) {
			throw helper.assertionException(Component.literal(what + " : refus attendu, rien de refusé"));
		}
		if (!(message.getContents() instanceof TranslatableContents contents) || !contents.getKey().equals(key)) {
			throw helper.assertionException(Component.literal(what + " : refus inattendu « " + message.getString() + " »"));
		}
		helper.assertValueEqual(contents.getArgs()[0], total, what + " : vaisseaux comptés");
		helper.assertValueEqual(contents.getArgs()[1], limit, what + " : limite");
	}

	// --- 1 : limite atteinte ------------------------------------------------------------------------------------------

	/**
	 * Méta « 2 » d'un joueur non opérateur : deux assemblages passent, le troisième est refusé (2/2), dans le même tick (le
	 * vaisseau assemblé est compté dès son ajout) ; le troisième site (deux blocs) est intact, aucun vaisseau n'est créé, aucun
	 * vaisseau n'est retiré.
	 */
	@GameTest(environment = LIMITS, maxTicks = 20)
	public void limitReachedRefusesTheNextAssembly(GameTestHelper helper) {
		Scene scene = new Scene(helper);
		scene.once(() -> {
			Probe player = scene.player("limit", false);
			scene.meta(player.getUUID(), "2");
			helper.assertFalse(ShipLimits.exempt(player), "joueur non opérateur exempté");
			ShipEntity first = scene.assembled(player, 0, "premier");
			ShipEntity second = scene.assembled(player, 1, "deuxième");
			helper.assertValueEqual(first.owner(), player.getUUID(), "propriétaire");
			helper.assertValueEqual(ShipLimits.ownedInWorld(scene.server, player.getUUID()), Set.of(first.getUUID(), second.getUUID()),
				"vaisseaux comptés");
			// Troisième site : rien n'est parcouru ni retiré.
			scene.refused(player, 2, 2, 2, "troisième");
			helper.assertTrue(!first.isRemoved() && !second.isRemoved(), "vaisseaux existants retirés");
			helper.assertValueEqual(ShipLimits.count(scene.server, player.getUUID()).total(), 2, "compte après le refus");
		});
	}

	// --- 2 : vaisseau déchargé -----------------------------------------------------------------------------------------

	/**
	 * Un vaisseau du joueur noté au registre mais pas chargé (dans le Nether) compte : l'entrée porte le propriétaire, la méta
	 * « 1 » refuse ; l'entrée retirée, l'assemblage passe.
	 */
	@GameTest(environment = LIMITS, maxTicks = 20)
	public void unloadedShipCounts(GameTestHelper helper) {
		Scene scene = new Scene(helper);
		scene.once(() -> {
			Probe player = scene.player("unloaded", false);
			scene.meta(player.getUUID(), "1");
			ServerLevel nether = scene.server.getLevel(Level.NETHER);
			helper.assertTrue(nether != null, "Nether absent");
			ShipEntity away = scene.unloaded(nether, player.getUUID(), player.getScoreboardName());
			ShipRegistry.Entry entry = ShipRegistry.get(scene.server).get(away.getUUID());
			helper.assertTrue(entry != null, "entrée du registre");
			helper.assertValueEqual(entry.owner(), Optional.of(player.getUUID()), "propriétaire noté au registre");
			helper.assertTrue(entry.ownerKnown() && !entry.subgrid(), "propriétaire connu, pas une sous-grille");
			helper.assertValueEqual(entry.dimension(), Level.NETHER, "dimension");
			helper.assertTrue(nether.getEntity(away.getUUID()) == null && helper.getLevel().getEntity(away.getUUID()) == null, "pas chargé");
			helper.assertValueEqual(ShipLimits.ownedInWorld(scene.server, player.getUUID()), Set.of(away.getUUID()), "vaisseau déchargé compté");
			scene.refused(player, 0, 1, 1, "vaisseau déchargé");
			ShipRegistry.get(scene.server).remove(away.getUUID());
			scene.assembled(player, 0, "entrée retirée");
		});
	}

	// --- 3 : crochet externe (hangar) -------------------------------------------------------------------------------------

	/**
	 * Fournisseur externe ({@link ShipLimitApi#setExternalShips}) qui simule un hangar : un vaisseau rangé porte le compte à 1 et
	 * refuse (le détail nomme le fournisseur) ; un UUID aussi chargé ne compte qu'une fois ; un fournisseur qui lève ou rend null
	 * compte pour 0 ; sans libellé, « rangés » ; {@code null} retire le fournisseur.
	 */
	@GameTest(environment = LIMITS, maxTicks = 20)
	public void externalShipsCount(GameTestHelper helper) {
		Scene scene = new Scene(helper);
		String provider = ShipLimitEnvironment.TEST_PROVIDER;
		try {
			scene.once(() -> {
				helper.assertValueEqual(ShipLimitApi.version(), 1, "version de l'API");
				Probe player = scene.player("hangar", false);
				UUID owner = player.getUUID();
				UUID stored = UUID.randomUUID();
				String label = "hangar de test";
				scene.meta(owner, "1");
				ShipLimitApi.setExternalShips(provider, Component.literal(label), byOwner(owner, List.of(stored)));
				ShipOperationResult refused = scene.refused(player, 0, 1, 1, "vaisseau rangé");
				Component detail = (Component) ((TranslatableContents) refused.message().getContents()).getArgs()[2];
				helper.assertTrue(TestPlayers.hasKey(detail, DETAIL) && TestPlayers.hasKey(detail, IN_WORLD), "détail : " + detail);
				helper.assertTrue(detail.getString().contains(label), "le détail nomme le fournisseur : " + detail.getString());

				scene.meta(owner, "2");
				ShipEntity first = scene.assembled(player, 0, "sous la limite");
				helper.assertValueEqual(ShipLimits.count(scene.server, owner).total(), 2, "monde et hangar");

				// État transitoire : le fournisseur cite un vaisseau encore dans le monde ; il ne compte qu'une fois.
				ShipLimitApi.setExternalShips(provider, Component.literal(label), byOwner(owner, List.of(first.getUUID())));
				ShipLimits.Count count = ShipLimits.count(scene.server, owner);
				helper.assertValueEqual(count.total(), 1, "doublon monde et hangar");
				helper.assertValueEqual(count.tally().external(), List.of(0), "rien au hangar");
				helper.assertValueEqual(count.detail(), Component.empty(), "détail omis");
				scene.assembled(player, 1, "doublon compté une fois");

				// Fournisseur en panne : compte pour 0, l'assemblage n'est pas refusé à cause de lui.
				ShipLimitApi.setExternalShips(provider, Component.literal(label), id -> {
					if (id.equals(owner)) {
						throw new IllegalStateException("panne de test");
					}
					return List.of();
				});
				scene.meta(owner, "3");
				helper.assertValueEqual(ShipLimits.count(scene.server, owner).tally().external(), List.of(0), "panne : 0");
				scene.assembled(player, 2, "fournisseur en panne");
				ShipLimitApi.setExternalShips(provider, null, id -> null);
				helper.assertValueEqual(ShipLimits.count(scene.server, owner).total(), 3, "null : 0");

				// Sans libellé : « rangés » ; puis le fournisseur retiré ne compte plus.
				ShipLimitApi.setExternalShips(provider, null, byOwner(owner, List.of(UUID.randomUUID(), UUID.randomUUID())));
				scene.meta(owner, "4");
				ShipOperationResult again = scene.refused(player, 3, 5, 4, "deux vaisseaux rangés");
				helper.assertTrue(TestPlayers.hasKey(again.message(), STORED), "libellé par défaut : " + again.message().getString());
				ShipLimitApi.setExternalShips(provider, null, null);
				helper.assertValueEqual(ShipLimits.count(scene.server, owner).tally().external(), List.of(), "fournisseur retiré");
				scene.assembled(player, 3, "fournisseur retiré");
			});
		} finally {
			ShipLimitApi.setExternalShips(provider, null, null);
		}
	}

	private static Function<UUID, List<UUID>> byOwner(UUID owner, List<UUID> ships) {
		return id -> id.equals(owner) ? ships : List.of();
	}

	// --- 4 : exemptions ------------------------------------------------------------------------------------------------

	/**
	 * Un opérateur avec la méta « 1 » et un vaisseau assemble encore (repli de la permission d'exemption sans LuckPerms) ; un
	 * joueur non opérateur refusé passe une fois exempté.
	 */
	@GameTest(environment = LIMITS, maxTicks = 20)
	public void operatorsAndBypassAreExempt(GameTestHelper helper) {
		Scene scene = new Scene(helper);
		scene.once(() -> {
			Probe operator = scene.player("oper", true);
			scene.meta(operator.getUUID(), "1");
			helper.assertTrue(ShipLimits.exempt(operator), "opérateur non exempté");
			scene.assembled(operator, 0, "opérateur, premier");
			scene.assembled(operator, 1, "opérateur, au-delà de sa limite");
			helper.assertValueEqual(ShipLimits.count(scene.server, operator.getUUID()).total(), 2, "vaisseaux de l'opérateur");

			Probe player = scene.player("bypass", false);
			scene.meta(player.getUUID(), "1");
			scene.assembled(player, 2, "joueur, premier");
			scene.refused(player, 3, 1, 1, "joueur à sa limite");
			TestHooks.setShipLimitBypass(player.getUUID(), true);
			helper.assertTrue(ShipLimits.exempt(player), "exemption");
			scene.assembled(player, 3, "joueur exempté");
		});
	}

	// --- 5 : changement à chaud ------------------------------------------------------------------------------------------

	/** La méta change sans redémarrage : « 1 » refuse, « 3 » accepte ; baissée à « 2 », elle refuse sans rien retirer. */
	@GameTest(environment = LIMITS, maxTicks = 20)
	public void metaChangeAppliesAtOnce(GameTestHelper helper) {
		Scene scene = new Scene(helper);
		scene.once(() -> {
			Probe player = scene.player("hot", false);
			scene.meta(player.getUUID(), "1");
			ShipEntity first = scene.assembled(player, 0, "premier");
			scene.refused(player, 1, 1, 1, "méta 1");
			scene.meta(player.getUUID(), "3");
			ShipEntity second = scene.assembled(player, 1, "méta 3");
			scene.meta(player.getUUID(), "2");
			scene.refused(player, 2, 2, 2, "méta baissée à 2");
			helper.assertTrue(!first.isRemoved() && !second.isRemoved(), "rien n'est retiré quand la limite baisse");
			scene.meta(player.getUUID(), "1");
			scene.refused(player, 2, 2, 1, "au-dessus de la limite");
			helper.assertTrue(!first.isRemoved() && !second.isRemoved(), "rien n'est retiré au-dessus de la limite");
		});
	}

	// --- 5 et 6 : réglage du serveur, 0 = illimité --------------------------------------------------------------------------

	/**
	 * Réglage {@code ships.default_limit} (seul test du lot qui le change, dans un seul appel) : à 0, trois assemblages sans méta
	 * passent ; réglé à 1 par la commande, refus (3/1) ; la méta « 0 » (pas de limite) passe ; une méta illisible donne le
	 * réglage ; remis à son défaut par la commande, l'assemblage passe.
	 */
	@GameTest(environment = LIMITS, maxTicks = 20)
	public void serverSettingAndZeroMeanNoLimit(GameTestHelper helper) {
		Scene scene = new Scene(helper);
		CommandSourceStack admin = scene.server.createCommandSourceStack().withSuppressedOutput();
		try {
			scene.once(() -> {
				Probe player = scene.player("setting", false);
				UUID owner = player.getUUID();
				helper.assertValueEqual(ShipLimitSettings.DEFAULT_LIMIT.get(), 0, "réglage par défaut");
				helper.assertTrue(ShipLimits.limitOf(player).unlimited(), "sans méta ni réglage : pas de limite");
				for (int i = 0; i < 3; i++) {
					scene.assembled(player, i, "défaut 0, assemblage " + (i + 1));
				}
				helper.assertValueEqual(run(scene.server, admin, "spacecraft config ships.default_limit 1"), 1, "commande de réglage");
				helper.assertValueEqual(ShipLimitSettings.DEFAULT_LIMIT.get(), 1, "réglage changé");
				helper.assertValueEqual(ShipLimits.limitOf(player).source(), ShipLimits.Source.DEFAULT, "origine de la limite");
				scene.refused(player, 3, 3, 1, "réglage 1");
				scene.meta(owner, "0");
				helper.assertValueEqual(ShipLimits.limitOf(player).source(), ShipLimits.Source.RANK, "méta 0 : grade");
				scene.assembled(player, 3, "méta 0");
				scene.meta(owner, "abc");
				helper.assertValueEqual(ShipLimits.limitOf(player), new ShipLimits.Limit(1, ShipLimits.Source.DEFAULT), "méta illisible");
				scene.refused(player, 4, 4, 1, "méta illisible");
				scene.meta(owner, null);
				helper.assertValueEqual(run(scene.server, admin, "spacecraft config reset ships.default_limit"), 1, "commande de remise");
				helper.assertValueEqual(ShipLimitSettings.DEFAULT_LIMIT.get(), 0, "réglage remis");
				scene.assembled(player, 4, "réglage remis à 0");
			});
		} finally {
			ShipLimitSettings.DEFAULT_LIMIT.reset();
			ServerConfigData.store(scene.server);
		}
	}

	// --- 7 : scission -------------------------------------------------------------------------------------------------

	private static final BlockPos BRIDGE = new BlockPos(4, 1, 1);

	/** Haltère des tests de scission : reste 4 × 3 × 4, pont en {@link #BRIDGE}, morceau 3 × 2 × 3. */
	private static ShipBlockStorage dumbbell() {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, new BlockPos(0, 0, 0), new BlockPos(3, 2, 3), TopologyTests.armor());
		storage.setBlockState(BRIDGE, TopologyTests.armor());
		TopologyTests.box(storage, new BlockPos(5, 0, 0), new BlockPos(7, 1, 2), TopologyTests.armor());
		return storage;
	}

	/**
	 * Joueur à sa limite (méta « 1 », un haltère) : le pont meulé, la scission n'est pas refusée, les deux morceaux existent et
	 * sont à lui ; l'assemblage suivant est refusé (2/1).
	 */
	@GameTest(environment = LIMITS, maxTicks = 60)
	public void splitIsNeverRefused(GameTestHelper helper) {
		Scene scene = new Scene(helper);
		Probe player = scene.player("split", false);
		scene.meta(player.getUUID(), "1");
		// Au-dessus du plafond de barrières : l'haltère fait 8 blocs de long, la largeur de la zone.
		ShipEntity ship = scene.keep(TopologyTests.spawn(helper, dumbbell(), new BlockPos(0, 10, 0)));
		ship.setOwner(player.getUUID(), player.getScoreboardName());
		helper.startSequence()
			.thenExecuteAfter(2, scene.guard(() -> {
				helper.assertValueEqual(ShipLimits.count(scene.server, player.getUUID()).total(), 1, "à sa limite");
				ship.setBlockState(BRIDGE, Blocks.AIR.defaultBlockState());
				ShipSplitter.processNow(ship);
			}))
			.thenWaitUntil(() -> helper.assertValueEqual(TopologyTests.children(helper, ship).size(), 1, "morceau détaché"))
			.thenExecute(scene.last(() -> {
				ShipEntity child = scene.keep(TopologyTests.onlyChild(helper, ship));
				helper.assertTrue(!ship.isRemoved() && !child.isRemoved(), "les deux morceaux existent");
				helper.assertValueEqual(child.owner(), player.getUUID(), "le morceau est au joueur");
				helper.assertValueEqual(ShipLimits.ownedInWorld(scene.server, player.getUUID()), Set.of(ship.getUUID(), child.getUUID()),
					"les deux morceaux comptent");
				scene.refused(player, 0, 2, 1, "après la scission");
			}))
			.thenSucceed();
	}

	// --- 7 bis : vaisseaux d'un seul bloc -------------------------------------------------------------------------------

	/**
	 * Débris d'un seul bloc (2026-12-23), joueur à sa limite (méta « 1 ») : la scission laisse une armure seule, qui ne compte ni
	 * chargée ni au registre ; un deuxième bloc y est refusé par l'outil (rien prélevé) comme par l'objet de bloc (rien consommé) ;
	 * sous la limite, il est posé et le débris compte.
	 */
	@GameTest(environment = LIMITS, maxTicks = 60)
	public void singleBlockDebrisDoesNotCount(GameTestHelper helper) {
		Scene scene = new Scene(helper);
		Probe player = scene.player("debris", false);
		UUID owner = player.getUUID();
		scene.meta(owner, "1");
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, new BlockPos(0, 0, 0), new BlockPos(3, 2, 3), TopologyTests.armor());
		storage.setBlockState(BRIDGE, TopologyTests.armor());
		storage.setBlockState(BRIDGE.east(), TopologyTests.armor());
		ShipEntity ship = scene.keep(TopologyTests.spawn(helper, storage, new BlockPos(0, 10, 0)));
		ship.setOwner(owner, player.getScoreboardName());
		helper.startSequence()
			.thenExecuteAfter(2, scene.guard(() -> {
				helper.assertValueEqual(ShipLimits.count(scene.server, owner).total(), 1, "à sa limite");
				ship.setBlockState(BRIDGE, Blocks.AIR.defaultBlockState());
				ShipSplitter.processNow(ship);
			}))
			.thenWaitUntil(() -> helper.assertValueEqual(TopologyTests.children(helper, ship).size(), 1, "débris détaché"))
			.thenExecute(scene.last(() -> {
				ShipEntity debris = scene.keep(TopologyTests.onlyChild(helper, ship));
				helper.assertValueEqual(debris.owner(), owner, "le débris est au joueur");
				helper.assertValueEqual(debris.getStorage().blockCount(), 1, "un seul bloc");
				helper.assertValueEqual(ShipLimits.ownedInWorld(scene.server, owner), Set.of(ship.getUUID()), "débris non compté");
				ShipRegistry registry = ShipRegistry.get(scene.server);
				registry.update(debris);
				registry.update(ship);
				helper.assertTrue(registry.get(debris.getUUID()).single() && !registry.get(ship.getUUID()).single(), "noté au registre");

				BlockPos only = new BlockPos(debris.getStorage().bounds().minX(), debris.getStorage().bounds().minY(),
					debris.getStorage().bounds().minZ());
				int[] taken = new int[1];
				ConstructionService.PlaceResult refused = ConstructionService.placeFrame(debris.gridContext(), only.above(),
					TopologyTests.armor(), counting(taken), null, ItemStack.EMPTY);
				assertRefusal(helper, refused.refused(), REACHED_GROW, 1, 1, "deuxième bloc, outil ou soudeuse");
				helper.assertTrue(refused.limited(), "motif : la limite de vaisseaux, pas la taille");
				helper.assertTrue(!refused.placed() && taken[0] == 0 && debris.getStorage().blockCount() == 1, "rien prélevé ni posé");
				ConstructionService.PlaceResult hull = ConstructionService.placeFrame(ship.gridContext(), new BlockPos(0, 3, 0),
					TopologyTests.armor(), counting(taken), null, ItemStack.EMPTY);
				helper.assertTrue(hull.placed(), "agrandir un vaisseau qui compte n'est jamais refusé");

				ShipInteractGameTests.attach(helper, debris, player, Vec3.atBottomCenterOf(only.above()), -90.0F, 80.0F);
				player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModBlocks.LIGHT_ARMOR_BLOCK, 4));
				player.clearMessages();
				ShipInteractionService.handle(player, ShipInteractGameTests.action(debris, only, Direction.EAST, ShipInteractPayload.Action.PLACE));
				assertRefusal(helper, lastComponent(helper, player.overlays, REACHED_GROW), REACHED_GROW, 1, 1, "deuxième bloc, objet de bloc");
				helper.assertTrue(player.getMainHandItem().getCount() == 4 && debris.getStorage().blockCount() == 1, "rien consommé ni posé");

				scene.meta(owner, "2");
				ShipInteractionService.handle(player, ShipInteractGameTests.action(debris, only, Direction.EAST, ShipInteractPayload.Action.PLACE));
				helper.assertValueEqual(debris.getStorage().blockCount(), 2, "posé sous la limite");
				helper.assertValueEqual(ShipLimits.ownedInWorld(scene.server, owner), Set.of(ship.getUUID(), debris.getUUID()), "débris agrandi : compté");
				scene.refused(player, 0, 2, 2, "à sa limite, débris agrandi compris");
			}))
			.thenSucceed();
	}

	/**
	 * Rotor seul assemblé (un seul bloc, non compté) : sa première tête est contrôlée comme un deuxième bloc, puis le groupe compte
	 * pour un, quoi qu'on construise sur la tête ; un joueur ne garde donc pas de vaisseau hors du compte derrière un rotor nu.
	 * Le détachement, le rattachement et le désassemblage ne sont refusés que s'ils augmentent le compte.
	 */
	@GameTest(environment = LIMITS, maxTicks = 200)
	public void singleRotorCountsOnceItCarriesAHead(GameTestHelper helper) {
		Scene scene = new Scene(helper);
		Probe player = scene.player("lonerotor", false);
		UUID owner = player.getUUID();
		scene.meta(owner, "1");
		ShipEntity mine = scene.assembled(player, 0, "vaisseau du joueur");
		ShipBlockStorage storage = new ShipBlockStorage();
		storage.setBlockState(BlockPos.ZERO, JointTests.base(ModBlocks.ROTOR, Direction.UP));
		ShipEntity rotor = scene.keep(TopologyTests.spawn(helper, storage, new BlockPos(4, 4, 4)));
		rotor.setOwner(owner, player.getScoreboardName());
		JointBaseBlockEntity base = TopologyTests.hosted(helper, rotor, BlockPos.ZERO, JointBaseBlockEntity.class);
		base.setAutoHead(false);
		ShipEntity[] head = new ShipEntity[1];
		ShipRegistry registry = ShipRegistry.get(scene.server);
		helper.startSequence()
			.thenExecuteAfter(2, scene.guard(() -> {
				helper.assertValueEqual(ShipLimits.ownedInWorld(scene.server, owner), Set.of(mine.getUUID()), "rotor seul non compté");
				helper.assertValueEqual(JointHeads.spawnFree(base, base.gridContext()), JointHeads.Result.SHIP_LIMIT, "tête à la limite");
				player.clearMessages();
				helper.assertFalse(base.configure(player, JointBaseBlockEntity.FIELD_ATTACHED, new ConfigValue.Bool(true)), "à l'écran");
				assertRefusal(helper, lastComponent(helper, player.overlays, REACHED_GROW), REACHED_GROW, 1, 1, "à l'écran");
				helper.assertValueEqual(base.status(), JointBaseBlockEntity.Status.SHIP_LIMIT, "état de la base");
				helper.assertTrue(base.statusDetail().bad(), "état en alerte");
				helper.assertValueEqual(JointBaseBlockEntity.Status.SHIP_LIMIT.ordinal(), JointBaseBlockEntity.Status.values().length - 1,
					"état ajouté en dernier (rangs transmis stables)");

				scene.meta(owner, "2");
				helper.assertValueEqual(JointHeads.spawnFree(base, base.gridContext()), JointHeads.Result.SPAWNED, "tête sous la limite");
				head[0] = scene.keep(JointTests.requireHead(helper, base));
				helper.assertValueEqual(ShipLimits.ownedInWorld(scene.server, owner), Set.of(mine.getUUID(), rotor.getUUID()), "le groupe compte");
				registry.update(rotor);
				helper.assertFalse(registry.get(rotor.getUUID()).single(), "noté au registre : compté une fois déchargé");
				helper.assertTrue(ShipLimits.growthRefusal(rotor) == null && ShipLimits.growthRefusal(head[0]) == null, "il compte : libre de grandir");
				head[0].setBlockState(BlockPos.ZERO.above(), TopologyTests.armor());
				helper.assertValueEqual(ShipLimits.count(scene.server, owner).total(), 2, "toujours un seul vaisseau");
				scene.refused(player, 1, 2, 2, "à sa limite");
				// Un vaisseau de moins, une base de plus, la tête reste une sous-grille : jamais refusé.
				helper.assertTrue(JointHeads.disassembleRefusal(rotor, owner) == null, "désassemblage : compte inchangé");
			}))
			.thenWaitUntil(() -> helper.assertTrue(JointTests.clusterJoint(head[0]) != null, "groupe formé"))
			.thenExecute(scene.guard(() -> helper.assertTrue(base.configure(player, JointBaseBlockEntity.FIELD_ATTACHED, new ConfigValue.Bool(false)),
				"détachement à la limite : compte inchangé, " + player.overlays)))
			.thenExecuteAfter(1, scene.guard(() -> {
				helper.assertValueEqual(ShipLimits.ownedInWorld(scene.server, owner), Set.of(mine.getUUID(), head[0].getUUID()), "la tête compte, plus le rotor");
				helper.assertTrue(JointHeads.attachAligned(base, base.gridContext()), "rattachement d'une tête comptée à la limite");
				helper.assertValueEqual(ShipLimits.ownedInWorld(scene.server, owner), Set.of(mine.getUUID(), rotor.getUUID()), "pas de garage : le groupe compte");
			}))
			.thenExecuteAfter(2, scene.guard(() -> {
				helper.assertTrue(JointHeads.detach(base, base.gridContext(), "essai"), "détachée");
				head[0].setBlockState(BlockPos.ZERO.above(), Blocks.AIR.defaultBlockState());
				scene.meta(owner, "1");
			}))
			.thenExecuteAfter(1, scene.guard(() -> {
				helper.assertValueEqual(ShipLimits.ownedInWorld(scene.server, owner), Set.of(mine.getUUID()), "rotor nu et tête nue : aucun ne compte");
				helper.assertValueEqual(JointHeads.attachAlignedResult(base, base.gridContext()), JointHeads.Result.SHIP_LIMIT, "tête nue à la limite");
				helper.assertFalse(base.hasHead(), "rien de relié");
				scene.meta(owner, "2");
				helper.assertValueEqual(JointHeads.attachAlignedResult(base, base.gridContext()), JointHeads.Result.ATTACHED, "sous la limite");
				head[0].setBlockState(BlockPos.ZERO.above(), TopologyTests.armor());
			}))
			.thenExecuteAfter(2, scene.guard(() -> {
				// Rotor public : posé au nom du joueur, il compterait, tête comprise.
				rotor.setOwner(null, null);
				scene.meta(owner, "1");
				ShipOperationResult refused = ShipDisassembler.disassemble(rotor, player);
				assertRefusal(helper, refused.success() ? null : refused.message(), REACHED_DISASSEMBLE_BASE, 2, 1, "rotor public qui porte une tête");
				rotor.setOwner(owner, player.getScoreboardName());
				ShipOperationResult result = ShipDisassembler.disassemble(rotor, player);
				helper.assertTrue(result.success(), "rotor désassemblé au-dessus de la limite : " + result.message().getString());
			}))
			.thenWaitUntil(() -> {
				ShipLimits.Count count = ShipLimits.count(scene.server, owner);
				helper.assertTrue(count.tally().bases() == 1 && count.total() == 2, "le rotor posé et sa tête comptent pour une base : " + count.tally());
			})
			.thenExecute(scene.last(() -> helper.assertTrue(head[0].dock().isSubgrid(), "tête toujours liée au rotor posé")))
			.thenSucceed();
	}

	/** Source toujours servie qui compte ce qu'on lui prend. */
	private static ComponentSource counting(int[] taken) {
		return new ComponentSource() {
			@Override
			public boolean tryTake(Item item) {
				taken[0]++;
				return true;
			}

			@Override
			public boolean canAccept(Item item) {
				return true;
			}

			@Override
			public void reserve(Item item) {
				taken[0]--;
			}

			@Override
			public void commit() {
			}

			@Override
			public boolean infinite() {
				return false;
			}

			@Override
			public boolean receivesItems() {
				return true;
			}
		};
	}

	/**
	 * Un bloc de plusieurs cases (petit réacteur, 8 cases) est un seul bloc : seul, il ne compte pas, même s'il en manque des cases ;
	 * avec une armure, si. Deux armures : deux blocs.
	 */
	@GameTest(environment = LIMITS, maxTicks = 20)
	public void multiCellBlockIsASingleBlock(GameTestHelper helper) {
		BlockState reactor = ModBlocks.SMALL_REACTOR.defaultBlockState();
		ShipBlockStorage storage = new ShipBlockStorage();
		storage.setBlockState(BlockPos.ZERO, reactor);
		List<MultiCellBlock.Cell> cells = MultiCellBlock.secondaries(reactor, BlockPos.ZERO);
		for (MultiCellBlock.Cell cell : cells) {
			storage.setBlockState(cell.pos(), cell.state());
		}
		helper.assertValueEqual(storage.blockCount(), 8, "cases du petit réacteur");
		helper.assertTrue(SingleBlockGrids.isSingle(storage), "réacteur seul : un seul bloc");
		storage.setBlockState(BlockPos.ZERO, Blocks.AIR.defaultBlockState());
		helper.assertTrue(SingleBlockGrids.isSingle(storage), "débris du réacteur, sans sa case principale : un seul bloc");
		storage.setBlockState(BlockPos.ZERO, reactor);
		storage.setBlockState(new BlockPos(0, 5, 0), TopologyTests.armor());
		helper.assertFalse(SingleBlockGrids.isSingle(storage), "réacteur et armure");
		ShipBlockStorage two = new ShipBlockStorage();
		two.setBlockState(BlockPos.ZERO, TopologyTests.armor());
		helper.assertTrue(SingleBlockGrids.isSingle(two), "une armure");
		two.setBlockState(BlockPos.ZERO.above(), TopologyTests.armor());
		helper.assertFalse(SingleBlockGrids.isSingle(two), "deux armures");
		int largest = 0;
		for (Block block : BuiltInRegistries.BLOCK) {
			if (!(block instanceof FootprintBlock)) {
				continue;
			}
			ShipBlockStorage alone = new ShipBlockStorage();
			alone.setBlockState(BlockPos.ZERO, block.defaultBlockState());
			for (MultiCellBlock.Cell cell : MultiCellBlock.secondaries(block.defaultBlockState(), BlockPos.ZERO)) {
				alone.setBlockState(cell.pos(), cell.state());
			}
			largest = Math.max(largest, alone.blockCount());
			helper.assertTrue(SingleBlockGrids.isSingle(alone), block + " : " + alone.blockCount() + " cases, un seul bloc");
		}
		helper.assertTrue(largest > 27, "plus grand bloc : " + largest + " cases");
		helper.succeed();
	}

	// --- 8 : fusion -----------------------------------------------------------------------------------------------------

	private static final BlockPos S_BLOCK = new BlockPos(4, 0, 1);
	private static final BlockPos A_BLOCK = BlockPos.ZERO;

	private static BlockState mergeBlock(Direction facing) {
		return ModBlocks.MERGE_BLOCK.defaultBlockState().setValue(SEBlock.FACING, facing);
	}

	/** Survivant des tests de fusion : dalle 4 × 3 et bloc de fusion tourné vers l'est. */
	private static ShipBlockStorage survivor() {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, new BlockPos(0, 0, 0), new BlockPos(3, 0, 2), TopologyTests.armor());
		storage.setBlockState(S_BLOCK, mergeBlock(Direction.EAST));
		return storage;
	}

	/** Absorbé : bloc de fusion tourné vers l'ouest, plateau 2 × 3 derrière. */
	private static ShipBlockStorage absorbed() {
		ShipBlockStorage storage = new ShipBlockStorage();
		storage.setBlockState(A_BLOCK, mergeBlock(Direction.WEST));
		TopologyTests.box(storage, new BlockPos(1, 0, -1), new BlockPos(2, 0, 1), TopologyTests.armor());
		return storage;
	}

	/** Deux vaisseaux du joueur, méta « 2 » : refus ; fusionnés (jamais refusé), le compte baisse et l'assemblage passe. */
	@GameTest(environment = LIMITS, maxTicks = 20)
	public void mergeLowersTheCount(GameTestHelper helper) {
		Scene scene = new Scene(helper);
		scene.once(() -> {
			Probe player = scene.player("merge", false);
			scene.meta(player.getUUID(), "2");
			ShipEntity s = scene.keep(TopologyTests.spawn(helper, survivor(), new BlockPos(0, 2, 0)));
			ShipEntity a = scene.keep(TopologyTests.spawn(helper, absorbed(), new BlockPos(1, 20, 1)));
			s.setOwner(player.getUUID(), player.getScoreboardName());
			a.setOwner(player.getUUID(), player.getScoreboardName());
			ShipMergeGameTests.align(s, S_BLOCK, Direction.EAST, a, A_BLOCK, AxisRotation.IDENTITY, new Vector3d(), 0.0);
			scene.refused(player, 6, 2, 2, "avant la fusion");
			helper.assertValueEqual(MergeService.merge(s, S_BLOCK, a, A_BLOCK), MergeService.Result.MERGED, "fusion");
			helper.assertTrue(a.isRemoved() && !s.isRemoved(), "absorbé retiré, survivant gardé");
			helper.assertValueEqual(ShipLimits.ownedInWorld(scene.server, player.getUUID()), Set.of(s.getUUID()), "compte après la fusion");
			scene.assembled(player, 6, "après la fusion");
		});
	}

	// --- 9 : articulations, « un groupe = un vaisseau » -------------------------------------------------------------------

	/** Plaques du petit cargo d'une base du monde ({@link JointTests#worldBase}). */
	private static int cargoCount(GameTestHelper helper, BlockPos cargo) {
		return helper.getBlockEntity(cargo, CargoContainerBlockEntity.class).getItem(0).getCount();
	}

	/**
	 * Rotor à bord d'un vaisseau du joueur déjà à sa limite (méta « 1 ») : sa tête est créée quand même (base sur un vaisseau :
	 * jamais refusée) ; sous-grille, elle ne compte pas, ni au registre. Le détachement volontaire est refusé à la limite (écran :
	 * message, action logique : sans effet), la tête reste reliée ; sous la limite, il passe et la tête compte.
	 */
	@GameTest(environment = LIMITS, maxTicks = 200)
	public void subgridIsNotCountedAndItsDetachIsRefusedAtTheLimit(GameTestHelper helper) {
		Scene scene = new Scene(helper);
		Probe player = scene.player("subgrid", false);
		UUID owner = player.getUUID();
		scene.meta(owner, "1");
		ShipEntity ship = scene.keep(JointTests.shipWithBase(helper, new BlockPos(2, 3, 2), ModBlocks.ROTOR, Direction.UP, 1));
		ship.setOwner(owner, player.getScoreboardName());
		JointBaseBlockEntity base = JointTests.shipBase(helper, ship);
		ShipEntity[] head = new ShipEntity[1];
		ShipRegistry registry = ShipRegistry.get(scene.server);
		helper.startSequence()
			.thenWaitUntil(() -> {
				ShipEntity linked = JointTests.head(helper, base);
				helper.assertTrue(linked != null && JointTests.clusterJoint(linked) != null, "groupe formé");
			})
			.thenExecute(scene.guard(() -> {
				head[0] = scene.keep(JointTests.requireHead(helper, base));
				helper.assertValueEqual(head[0].owner(), owner, "la tête est au joueur");
				helper.assertTrue(head[0].dock().isSubgrid() && !ship.dock().isSubgrid(), "tête sous-grille, base non");
				helper.assertValueEqual(ShipLimits.ownedInWorld(scene.server, owner), Set.of(ship.getUUID()), "sous-grille non comptée");
				registry.update(head[0]);
				helper.assertTrue(registry.get(head[0].getUUID()).subgrid(), "sous-grille notée au registre");
				base.setAutoHead(false);

				// Tête nue : un seul bloc, elle ne compterait pas, son détachement est permis ; avec un bloc de plus, elle compterait.
				helper.assertTrue(JointHeads.detachRefusal(base, base.gridContext()) == null, "tête d'un seul bloc : détachement permis");
				helper.assertTrue(ShipLimits.growthRefusal(head[0]) == null, "sous-grille à agrandir : jamais refusé");
				head[0].setBlockState(BlockPos.ZERO.above(), TopologyTests.armor());
				helper.assertFalse(base.configure(player, JointBaseBlockEntity.FIELD_ATTACHED, new ConfigValue.Bool(false)), "écran : refusé");
				assertRefusal(helper, lastComponent(helper, player.overlays, REACHED_DETACH), REACHED_DETACH, 1, 1, "écran");
				ActionService.Result action = ActionService.perform(base.gridContext(), new Agent.BlockAgent(base),
					new ActionSlot(new ActionTarget.BlockRef(base.blockId()), "detach", ActionArg.NONE));
				helper.assertValueEqual(action, ActionService.Result.NO_EFFECT, "action logique : refusée");
				helper.assertTrue(base.hasHead() && head[0].dock().isSubgrid(), "toujours reliée");

				scene.meta(owner, "2");
				helper.assertTrue(base.configure(player, JointBaseBlockEntity.FIELD_ATTACHED, new ConfigValue.Bool(false)), "écran : détachée");
			}))
			.thenExecute(scene.last(() -> {
				helper.assertTrue(!head[0].isRemoved() && !head[0].dock().isSubgrid(), "tête détachée, toujours là");
				helper.assertValueEqual(ShipLimits.ownedInWorld(scene.server, owner), Set.of(ship.getUUID(), head[0].getUUID()),
					"tête détachée comptée");
				registry.update(head[0]);
				helper.assertFalse(registry.get(head[0].getUUID()).subgrid(), "tête détachée notée au registre");
			}))
			.thenSucceed();
	}

	/**
	 * Détachement involontaire jamais refusé : la base d'un joueur à sa limite cassée, le lien se rompt, la tête libérée reste et
	 * compte (au-dessus de la limite, rien n'est supprimé) ; l'assemblage suivant est refusé.
	 */
	@GameTest(environment = LIMITS, maxTicks = 200)
	public void brokenBaseIsNeverRefused(GameTestHelper helper) {
		Scene scene = new Scene(helper);
		Probe player = scene.player("broken", false);
		UUID owner = player.getUUID();
		scene.meta(owner, "1");
		ShipEntity ship = scene.keep(JointTests.shipWithBase(helper, new BlockPos(2, 3, 2), ModBlocks.ROTOR, Direction.UP, 1));
		ship.setOwner(owner, player.getScoreboardName());
		JointBaseBlockEntity base = JointTests.shipBase(helper, ship);
		ShipEntity[] head = new ShipEntity[1];
		helper.startSequence()
			.thenWaitUntil(() -> {
				ShipEntity linked = JointTests.head(helper, base);
				helper.assertTrue(linked != null && JointTests.clusterJoint(linked) != null, "groupe formé");
			})
			.thenExecute(scene.guard(() -> {
				head[0] = scene.keep(JointTests.requireHead(helper, base));
				helper.assertValueEqual(ShipLimits.ownedInWorld(scene.server, owner), Set.of(ship.getUUID()), "à sa limite");
				head[0].setBlockState(BlockPos.ZERO.above(), TopologyTests.armor());
				ship.setBlockState(JointTests.SHIP_BASE, Blocks.AIR.defaultBlockState());
			}))
			.thenWaitUntil(() -> helper.assertFalse(head[0].dock().isSubgrid(), "lien rompu"))
			.thenExecute(scene.last(() -> {
				helper.assertTrue(!head[0].isRemoved() && !ship.isRemoved(), "rien n'est supprimé");
				helper.assertValueEqual(ShipLimits.ownedInWorld(scene.server, owner), Set.of(ship.getUUID(), head[0].getUUID()),
					"tête libérée comptée");
				scene.refused(player, 0, 2, 1, "au-dessus de la limite");
			}))
			.thenSucceed();
	}

	/**
	 * Base de rotor posée dans le monde par le joueur : la base et ce que porte sa tête comptent pour un (2026-12-23). À sa limite, la
	 * tête est créée et peut grandir ; son détachement volontaire est refusé (elle deviendrait un vaisseau de plus) ; sous la limite,
	 * détachée, elle compte, puis rattachée, plus.
	 */
	@GameTest(environment = LIMITS, maxTicks = 200)
	public void worldBaseHeadCountsWithItsBase(GameTestHelper helper) {
		Scene scene = new Scene(helper);
		Probe player = scene.player("worldhead", false);
		UUID owner = player.getUUID();
		BlockPos basePos = new BlockPos(4, 1, 5);
		BlockPos cargo = basePos.west();
		JointBaseBlockEntity base = JointTests.worldBase(helper, basePos, ModBlocks.ROTOR, Direction.UP, 4);
		base.setAutoHead(false);
		base.setPlacer(owner, player.getScoreboardName());
		ShipEntity[] first = new ShipEntity[1];
		ShipEntity[] head = new ShipEntity[1];
		ShipRegistry registry = ShipRegistry.get(scene.server);
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(base.gridContext() != null && base.isFunctional(), "grille de la base"))
			.thenExecute(scene.guard(() -> {
				// La base du monde compte : vaisseaux et bases, 2 avec le premier vaisseau.
				scene.meta(owner, "2");
				first[0] = scene.assembled(player, 0, "premier vaisseau");
				helper.assertValueEqual(ShipLimits.count(scene.server, owner).tally().bases(), 1, "la base du monde compte");
				helper.assertValueEqual(ShipLimits.count(scene.server, owner).total(), 2, "à sa limite");
				helper.assertValueEqual(JointHeads.autoHead(base, base.gridContext()), JointHeads.Result.SPAWNED, "tête à la limite : permise");
				helper.assertValueEqual(cargoCount(helper, cargo), 3, "une unité prélevée");
				head[0] = scene.keep(JointTests.requireHead(helper, base));
				helper.assertValueEqual(head[0].owner(), owner, "tête au poseur de la base");
				helper.assertTrue(head[0].dock().isSubgrid(), "base du monde : sous-grille");
				helper.assertTrue(ShipLimits.growthRefusal(head[0]) == null, "la tête grandit sans refus");
				head[0].setBlockState(BlockPos.ZERO.above(), TopologyTests.armor());
				helper.assertValueEqual(ShipLimits.count(scene.server, owner).total(), 2, "la base et sa tête comptent pour un");
				registry.update(head[0]);
				helper.assertTrue(registry.get(head[0].getUUID()).subgrid(), "registre : sous-grille");
			}))
			.thenWaitUntil(() -> helper.assertTrue(JointTests.clusterJoint(head[0]) != null, "groupe formé"))
			.thenExecute(scene.guard(() -> {
				helper.assertFalse(base.configure(player, JointBaseBlockEntity.FIELD_ATTACHED, new ConfigValue.Bool(false)), "détachement à la limite");
				assertRefusal(helper, lastComponent(helper, player.overlays, REACHED_DETACH), REACHED_DETACH, 2, 2, "détachement");
				helper.assertTrue(base.hasHead() && head[0].dock().isSubgrid(), "toujours reliée");
				scene.meta(owner, "3");
				helper.assertTrue(base.configure(player, JointBaseBlockEntity.FIELD_ATTACHED, new ConfigValue.Bool(false)), "détachée sous la limite");
			}))
			.thenExecuteAfter(1, scene.guard(() -> {
				helper.assertTrue(!head[0].isRemoved() && head[0].dock().links().isEmpty(), "tête libre");
				helper.assertValueEqual(ShipLimits.ownedInWorld(scene.server, owner), Set.of(first[0].getUUID(), head[0].getUUID()), "détachée : elle compte");
				helper.assertValueEqual(ShipLimits.count(scene.server, owner).total(), 3, "la base aussi");
				helper.assertTrue(JointHeads.attachAligned(base, base.gridContext()), "rattachée à la base du monde");
			}))
			.thenExecuteAfter(1, scene.last(() -> {
				helper.assertTrue(base.hasHead() && head[0].dock().isSubgrid(), "rattachée");
				helper.assertValueEqual(ShipLimits.count(scene.server, owner).total(), 2, "de nouveau comptée avec sa base");
			}))
			.thenSucceed();
	}

	/**
	 * Demande du joueur (2026-12-23) : dix rotors sur la même base posée dans le monde, chacun avec sa construction, un onzième monté
	 * sur une tête : une seule grille pour la limite. Un rotor cassé (jamais refusé) libère sa tête, qui compte alors.
	 */
	@GameTest(environment = LIMITS, maxTicks = 200)
	public void tenHeadsOnABaseCountForOne(GameTestHelper helper) {
		Scene scene = new Scene(helper);
		Probe player = scene.player("tenheads", false);
		UUID owner = player.getUUID();
		List<BlockPos> rotors = new ArrayList<>();
		for (int x = 0; x < 7; x++) {
			for (int z = 0; z < 7; z++) {
				helper.setBlock(new BlockPos(x, 1, z), ModBlocks.LIGHT_ARMOR_BLOCK);
				if (x % 2 == 0 && z % 2 == 0 && rotors.size() < 10) {
					rotors.add(new BlockPos(x, 2, z));
				}
			}
		}
		List<JointBaseBlockEntity> bases = new ArrayList<>();
		for (BlockPos rotor : rotors) {
			helper.setBlock(rotor, JointTests.base(ModBlocks.ROTOR, Direction.UP));
			JointBaseBlockEntity base = helper.getBlockEntity(rotor, JointBaseBlockEntity.class);
			base.setAutoHead(false);
			base.setPlacer(owner, player.getScoreboardName());
			bases.add(base);
		}
		List<ShipEntity> heads = new ArrayList<>();
		JointBaseBlockEntity[] chained = new JointBaseBlockEntity[1];
		scene.meta(owner, "1");
		helper.startSequence()
			.thenWaitUntil(() -> {
				helper.assertTrue(bases.stream().allMatch(base -> base.gridContext() != null && base.isFunctional()), "grille des rotors");
				// Posée bloc par bloc : la base compte quand sa grille est entière (StaticGridManager.REBUILD_COOLDOWN).
				helper.assertValueEqual(ShipLimits.count(scene.server, owner).total(), 1, "base entière");
			})
			.thenExecute(scene.guard(() -> {
				helper.assertValueEqual(ShipLimits.count(scene.server, owner).total(), 1, "à sa limite");
				helper.assertValueEqual(bases.size(), 10, "rotors");
				for (JointBaseBlockEntity base : bases) {
					helper.assertValueEqual(JointHeads.spawnFree(base, base.gridContext()), JointHeads.Result.SPAWNED, "tête " + base.gridPos());
					ShipEntity head = scene.keep(JointTests.requireHead(helper, base));
					head.setBlockState(BlockPos.ZERO.above(), heads.isEmpty() ? JointTests.base(ModBlocks.ROTOR, Direction.UP) : TopologyTests.armor());
					heads.add(head);
				}
				helper.assertValueEqual(ShipLimits.count(scene.server, owner).total(), 1, "dix têtes : toujours une seule grille");
			}))
			.thenExecuteAfter(2, scene.guard(() -> {
				chained[0] = TopologyTests.hosted(helper, heads.get(0), BlockPos.ZERO.above(), JointBaseBlockEntity.class);
				chained[0].setAutoHead(false);
				helper.assertValueEqual(JointHeads.spawnFree(chained[0], chained[0].gridContext()), JointHeads.Result.SPAWNED, "tête sur une tête");
				scene.keep(JointTests.requireHead(helper, chained[0])).setBlockState(BlockPos.ZERO.above(), TopologyTests.armor());
				helper.assertValueEqual(ShipLimits.count(scene.server, owner).total(), 1, "chaîne comprise");
				helper.setBlock(rotors.get(9), Blocks.AIR);
			}))
			.thenWaitUntil(() -> helper.assertFalse(heads.get(9).dock().isSubgrid(), "rotor cassé : tête libérée"))
			.thenExecute(scene.last(() -> helper.assertValueEqual(ShipLimits.ownedInWorld(scene.server, owner), Set.of(heads.get(9).getUUID()),
				"la tête libérée compte, les autres non")))
			.thenSucceed();
	}

	/**
	 * Branche du registre : une tête déchargée, d'une base posée sur un vaisseau ou dans le monde, ne compte pas ; un vaisseau
	 * déchargé, si.
	 */
	@GameTest(environment = LIMITS, maxTicks = 20)
	public void unloadedSubgridIsNotCounted(GameTestHelper helper) {
		Scene scene = new Scene(helper);
		scene.once(() -> {
			Probe player = scene.player("unloadedsub", false);
			UUID owner = player.getUUID();
			ServerLevel nether = scene.server.getLevel(Level.NETHER);
			helper.assertTrue(nether != null, "Nether absent");
			ShipEntity subgrid = scene.unloaded(nether, owner, player.getScoreboardName(), new Endpoint.ShipEndpoint(UUID.randomUUID()));
			ShipEntity rooted = scene.unloaded(nether, owner, player.getScoreboardName(), new Endpoint.WorldEndpoint(Level.NETHER, BlockPos.ZERO));
			ShipRegistry registry = ShipRegistry.get(scene.server);
			helper.assertTrue(subgrid.dock().isSubgrid() && registry.get(subgrid.getUUID()).subgrid(), "sous-grille notée au registre");
			helper.assertTrue(rooted.dock().isSubgrid() && registry.get(rooted.getUUID()).subgrid(), "tête d'une base du monde");
			helper.assertValueEqual(ShipLimits.ownedInWorld(scene.server, owner), Set.of(), "têtes déchargées non comptées");
			ShipEntity free = scene.unloaded(nether, owner, player.getScoreboardName());
			helper.assertValueEqual(ShipLimits.ownedInWorld(scene.server, owner), Set.of(free.getUUID()), "vaisseau déchargé compté");
			scene.meta(owner, "1");
			scene.refused(player, 0, 1, 1, "vaisseau déchargé");
		});
	}

	// --- 10 : commande ------------------------------------------------------------------------------------------------

	/**
	 * {@code /spacecraft ship limit} : pour soi (état {@code status} et liste : une ligne par vaisseau, blocs du vaisseau chargé) ;
	 * un non-opérateur ne vise pas un autre joueur ; un opérateur obtient l'état d'un joueur en ligne, le sien (exempté), et celui
	 * d'un joueur hors ligne : méta de la couture, liste limitée (« … et 2 autres », « déchargé », ligne du fournisseur), exemption
	 * vérifiée à distance, puis méta demandée à la façade (sans LuckPerms : réglage du serveur).
	 */
	@GameTest(environment = LIMITS, maxTicks = 60)
	public void limitCommandShowsTheStatus(GameTestHelper helper) {
		Scene scene = new Scene(helper);
		Probe player = scene.player("status", false);
		Probe other = scene.player("other", false);
		Probe operator = scene.player("statusop", true);
		NameAndId absent = new NameAndId(UUID.randomUUID(), TestPlayers.validName("absent"));
		int unloaded = ShipLimits.MAX_LISTED + 2;
		helper.startSequence()
			.thenExecute(scene.guard(() -> {
				scene.meta(player.getUUID(), "3");
				scene.assembled(player, 0, "vaisseau du joueur");
				helper.assertValueEqual(run(scene.server, player.createCommandSourceStack(), "spacecraft ship limit"), 1, "pour soi");
				TranslatableContents own = lastMessage(helper, player, STATUS);
				helper.assertValueEqual(((Component) own.getArgs()[0]).getString(), player.getScoreboardName(), "nom");
				helper.assertValueEqual(own.getArgs()[1], 1, "compte");
				helper.assertValueEqual(own.getArgs()[2], 3, "limite");
				helper.assertTrue(TestPlayers.hasKey((Component) own.getArgs()[4], "message.spacecraft.ship.limit.source.rank"), "origine : grade");
				Component ownLine = lastComponent(helper, player.messages, STATUS);
				helper.assertValueEqual(occurrences(ownLine, LIST_ENTRY), 1, "une ligne par vaisseau");
				TranslatableContents blocks = find(ownLine, LIST_BLOCKS);
				helper.assertTrue(blocks != null && Integer.valueOf(2).equals(blocks.getArgs()[0]), "blocs du vaisseau chargé");
				helper.assertValueEqual(run(scene.server, player.createCommandSourceStack(), "spacecraft ship limit " + other.getScoreboardName()),
					-1, "un non-opérateur vise un autre joueur");

				helper.assertValueEqual(run(scene.server, operator.createCommandSourceStack(), "spacecraft ship limit " + player.getScoreboardName()),
					1, "opérateur, joueur en ligne");
				TranslatableContents seen = lastMessage(helper, operator, STATUS);
				helper.assertValueEqual(((Component) seen.getArgs()[0]).getString(), player.getScoreboardName(), "joueur visé");
				helper.assertValueEqual(seen.getArgs()[1], 1, "compte du joueur visé");
				helper.assertValueEqual(run(scene.server, operator.createCommandSourceStack(), "spacecraft ship limit"), 1, "opérateur pour soi");
				lastMessage(helper, operator, STATUS_EXEMPT);

				// Hors ligne, méta de la couture : vaisseaux déchargés et un vaisseau rangé, listés.
				scene.server.services().nameToIdCache().add(absent);
				scene.meta(absent.id(), "4");
				for (int i = 0; i < unloaded; i++) {
					scene.unloaded(helper.getLevel(), absent.id(), absent.name());
				}
				UUID stored = UUID.randomUUID();
				scene.provider(COMMAND_PROVIDER, Component.literal("hangar de test"), byOwner(absent.id(), List.of(stored)));
				operator.clearMessages();
				helper.assertValueEqual(run(scene.server, operator.createCommandSourceStack(), "spacecraft ship limit " + absent.name()), 1,
					"opérateur, joueur hors ligne");
			}))
			.thenWaitUntil(() -> helper.assertTrue(operator.told(OFFLINE_NOTE), "réponse hors ligne"))
			.thenExecute(scene.guard(() -> {
				Component offline = lastComponent(helper, operator.messages, STATUS);
				TranslatableContents contents = (TranslatableContents) offline.getContents();
				helper.assertValueEqual(contents.getArgs()[1], unloaded + 1, "vaisseaux déchargés et rangé");
				helper.assertValueEqual(contents.getArgs()[2], 4, "limite du joueur hors ligne");
				helper.assertValueEqual(occurrences(offline, LIST_ENTRY), ShipLimits.MAX_LISTED, "liste limitée");
				helper.assertTrue(find(offline, LIST_UNLOADED) != null, "vaisseau déchargé");
				TranslatableContents more = find(offline, LIST_MORE);
				helper.assertTrue(more != null && Integer.valueOf(2).equals(more.getArgs()[0]), "« … et 2 autres »");
				TranslatableContents external = find(offline, LIST_EXTERNAL);
				helper.assertTrue(external != null && Integer.valueOf(1).equals(external.getArgs()[1]), "ligne du fournisseur");

				// Exemption vérifiée hors ligne (couture de la permission).
				TestHooks.setShipLimitBypass(absent.id(), true);
				operator.clearMessages();
				helper.assertValueEqual(run(scene.server, operator.createCommandSourceStack(), "spacecraft ship limit " + absent.name()), 1,
					"exemption hors ligne");
			}))
			.thenWaitUntil(() -> helper.assertTrue(operator.told(STATUS_EXEMPT), "réponse : exempté"))
			.thenExecute(scene.guard(() -> {
				// Sans couture : méta demandée à la façade (absente : réponse vide), réglage du serveur (0).
				TestHooks.setShipLimitBypass(absent.id(), false);
				scene.meta(absent.id(), null);
				operator.clearMessages();
				helper.assertValueEqual(run(scene.server, operator.createCommandSourceStack(), "spacecraft ship limit " + absent.name()), 1,
					"requête à la façade");
			}))
			.thenWaitUntil(() -> helper.assertTrue(operator.told(STATUS_UNLIMITED), "réponse de la façade"))
			.thenExecute(scene.last(() -> {
				helper.assertTrue(operator.told(OFFLINE_NOTE) && !operator.told(RANK_UNAVAILABLE), "hors ligne, grade lu");
				helper.assertValueEqual(lastMessage(helper, operator, STATUS_UNLIMITED).getArgs()[1], unloaded + 1, "compte de la réponse");
			}))
			.thenSucceed();
	}

	/**
	 * Joueur hors ligne, réponse de LuckPerms différée (délai de la couture dépassé) ou en échec : réglage du serveur appliqué,
	 * signalé (« grade illisible »), sans bloquer le serveur. Le délai se compte en millisecondes et les ticks du serveur de test
	 * peuvent être bien plus courts que 50 ms (suite complète) : délai bref, attente bornée large.
	 */
	@GameTest(environment = LIMITS, maxTicks = 1200)
	public void offlineRankUnavailableFallsBack(GameTestHelper helper) {
		Scene scene = new Scene(helper);
		Probe operator = scene.player("remoteop", true);
		NameAndId slow = new NameAndId(UUID.randomUUID(), TestPlayers.validName("slow"));
		NameAndId failing = new NameAndId(UUID.randomUUID(), TestPlayers.validName("failing"));
		helper.startSequence()
			.thenExecute(scene.guard(() -> {
				for (NameAndId absent : List.of(slow, failing)) {
					scene.server.services().nameToIdCache().add(absent);
					scene.hook(absent.id());
				}
				TestHooks.setShipLimitRemoteTimeoutMillis(20L);
				TestHooks.setShipLimitRemoteMeta(slow.id(), new CompletableFuture<>());
				TestHooks.setShipLimitRemoteMeta(failing.id(), CompletableFuture.failedFuture(new IllegalStateException("panne de test")));
				scene.unloaded(helper.getLevel(), failing.id(), failing.name());
				helper.assertValueEqual(run(scene.server, operator.createCommandSourceStack(), "spacecraft ship limit " + failing.name()), 1,
					"réponse en échec");
				helper.assertValueEqual(run(scene.server, operator.createCommandSourceStack(), "spacecraft ship limit " + slow.name()), 1,
					"réponse différée");
			}))
			.thenWaitUntil(() -> helper.assertValueEqual(operator.messages.stream().filter(message -> TestPlayers.hasKey(message, RANK_UNAVAILABLE))
				.count(), 2L, "deux réponses de repli"))
			.thenExecute(scene.last(() -> {
				TestHooks.setShipLimitRemoteTimeoutMillis(-1L);
				for (NameAndId absent : List.of(slow, failing)) {
					Component reply = operator.messages.stream()
						.filter(message -> message.getContents() instanceof TranslatableContents contents && contents.getKey().equals(STATUS_UNLIMITED)
							&& ((Component) contents.getArgs()[0]).getString().equals(absent.name()))
						.findFirst().orElseThrow(() -> helper.assertionException(Component.literal("pas de réponse pour " + absent.name())));
					helper.assertTrue(TestPlayers.hasKey(reply, RANK_UNAVAILABLE) && TestPlayers.hasKey(reply, OFFLINE_NOTE), "repli signalé");
					helper.assertValueEqual(((TranslatableContents) reply.getContents()).getArgs()[1], absent == failing ? 1 : 0, "compte");
				}
			}))
			.thenSucceed();
	}

	// --- 11 : désassemblage d'un porteur ------------------------------------------------------------------------------

	/**
	 * Désassemblage d'un vaisseau qui porte une sous-grille : la tête reste liée à la base posée, elle ne compte ni avant ni après.
	 * Vaisseau sans propriétaire désassemblé par un joueur à sa limite : ses blocs lui feraient une base de plus, refusé, rien ne
	 * change. Vaisseau du même propriétaire : − 1 pour le vaisseau, + 1 pour la base, permis même au-dessus de la limite. Par
	 * commande d'opérateur : jamais refusé ; ses blocs, sans héritier, forment une base qui ne compte pour personne, sa tête non plus.
	 */
	@GameTest(environment = LIMITS, maxTicks = 200)
	public void disassemblingACarrierKeepsItsHeadUncounted(GameTestHelper helper) {
		Scene scene = new Scene(helper);
		Probe player = scene.player("carrier", false);
		UUID owner = player.getUUID();
		scene.meta(owner, "1");
		ShipEntity ship = carrier(scene, new BlockPos(2, 3, 0));
		ShipEntity free = carrier(scene, new BlockPos(2, 3, 4));
		JointBaseBlockEntity base = JointTests.shipBase(helper, ship);
		JointBaseBlockEntity freeBase = JointTests.shipBase(helper, free);
		ShipEntity[] head = new ShipEntity[2];
		ShipEntity[] mine = new ShipEntity[1];
		helper.startSequence()
			.thenWaitUntil(() -> {
				for (JointBaseBlockEntity joint : List.of(base, freeBase)) {
					ShipEntity linked = JointTests.head(helper, joint);
					helper.assertTrue(linked != null && JointTests.clusterJoint(linked) != null, "groupe formé");
				}
			})
			.thenExecute(scene.guard(() -> {
				head[0] = scene.keep(JointTests.requireHead(helper, base));
				head[1] = scene.keep(JointTests.requireHead(helper, freeBase));
				for (ShipEntity each : head) {
					each.setOwner(owner, player.getScoreboardName());
					each.setBlockState(BlockPos.ZERO.above(), TopologyTests.armor());
				}
				mine[0] = scene.assembled(player, 0, "vaisseau du joueur");
				helper.assertValueEqual(ShipLimits.ownedInWorld(scene.server, owner), Set.of(mine[0].getUUID()), "à sa limite, sous-grilles non comptées");

				ShipOperationResult refused = ShipDisassembler.disassemble(ship, player);
				// Total après l'opération : 1 + 1 (base au joueur, héritier d'un vaisseau sans propriétaire).
				assertRefusal(helper, refused.success() ? null : refused.message(), REACHED_DISASSEMBLE_BASE, 2, 1, "désassemblage par le joueur");
				helper.assertValueEqual(((TranslatableContents) refused.message().getContents()).getArgs()[3], 1, "total actuel");
				helper.assertTrue(!ship.isRemoved() && base.hasHead() && head[0].dock().isSubgrid(), "rien n'a changé");
				helper.assertTrue(JointHeads.disassembleRefusal(ship, null) == null, "blocs contre une base qui compte déjà : rien de plus");

				ship.setOwner(owner, player.getScoreboardName());
				helper.assertValueEqual(ShipLimits.count(scene.server, owner).total(), 2, "au-dessus de sa limite");
				ShipOperationResult sameOwner = ShipDisassembler.disassemble(ship, player);
				helper.assertTrue(sameOwner.success(), "même propriétaire : " + sameOwner.message().getString());
				ShipOperationResult command = ShipDisassembler.disassemble(free);
				helper.assertTrue(command.success(), "commande d'opérateur refusée : " + command.message().getString());
			}))
			.thenWaitUntil(() -> helper.assertValueEqual(ShipLimits.count(scene.server, owner).tally().bases(), 1, "la base posée compte"))
			.thenExecuteAfter(5, scene.last(() -> {
				for (int i = 0; i < head.length; i++) {
					helper.assertTrue((i == 0 ? ship : free).isRemoved() && !head[i].isRemoved() && head[i].dock().isSubgrid(), "tête liée à la base posée");
				}
				helper.assertValueEqual(ShipLimits.ownedInWorld(scene.server, owner), Set.of(mine[0].getUUID()), "têtes jamais comptées");
				helper.assertValueEqual(ShipLimits.count(scene.server, owner).total(), 2, "son vaisseau et sa base ; celle sans héritier n'est à personne");
			}))
			.thenSucceed();
	}

	/** Vaisseau sans propriétaire, à l'arrêt en {@code relative}, dont un rotor porte une tête. */
	private static ShipEntity carrier(Scene scene, BlockPos relative) {
		ShipEntity ship = scene.keep(JointTests.shipWithBase(scene.helper, relative, ModBlocks.ROTOR, Direction.UP, 1));
		ship.setOwner(null, null);
		return ship;
	}

	// --- 12 : propriétaire hors ligne, dernières valeurs connues -------------------------------------------------------

	/**
	 * Propriétaire hors ligne (tête, détachement ou désassemblage faits en son absence) : ses dernières limite et exemption
	 * connues, notées à chaque contrôle en ligne, s'appliquent, réglage du serveur à 0 et coutures retirées (relue maintenant, la
	 * méta serait absente) ; la commande, son grade illisible à distance, les affiche aussi. Propriétaire jamais vu : le réglage
	 * du serveur le temps que la demande de fond à LuckPerms réponde, puis la limite répondue.
	 */
	@GameTest(environment = LIMITS, maxTicks = 200)
	public void offlineOwnerKeepsHisLastLimit(GameTestHelper helper) {
		Scene scene = new Scene(helper);
		Probe limited = scene.player("cached", false);
		Probe exempt = scene.player("cachedfree", false);
		Probe operator = scene.player("cachedop", true);
		UUID unseen = UUID.randomUUID();
		CompletableFuture<Optional<String>> answer = new CompletableFuture<>();
		helper.startSequence()
			.thenExecute(scene.guard(() -> {
				scene.meta(limited.getUUID(), "1");
				scene.assembled(limited, 0, "vaisseau du joueur limité");
				scene.meta(exempt.getUUID(), "1");
				TestHooks.setShipLimitBypass(exempt.getUUID(), true);
				scene.assembled(exempt, 1, "vaisseau du joueur exempté");
				scene.meta(limited.getUUID(), null);
				scene.meta(exempt.getUUID(), null);
				TestHooks.setShipLimitBypass(exempt.getUUID(), false);
				TestPlayers.disconnect(helper, limited);
				TestPlayers.disconnect(helper, exempt);
				helper.assertTrue(scene.server.getPlayerList().getPlayer(limited.getUUID()) == null
					&& scene.server.getPlayerList().getPlayer(exempt.getUUID()) == null, "hors ligne");
				helper.assertValueEqual(ShipLimitSettings.DEFAULT_LIMIT.get(), 0, "réglage du serveur");
				assertRefusal(helper, ShipLimits.refusalFor(scene.server, limited.getUUID(), ShipLimits.Reason.DETACH), REACHED_DETACH, 1, 1,
					"limite gardée hors ligne");
				helper.assertTrue(ShipLimits.refusalFor(scene.server, exempt.getUUID(), ShipLimits.Reason.DETACH) == null,
					"exemption gardée hors ligne");

				// Jamais vu : réponse de LuckPerms différée.
				scene.hook(unseen);
				scene.unloaded(helper.getLevel(), unseen, TestPlayers.validName("unseen"));
				TestHooks.setShipLimitRemoteMeta(unseen, answer);
				helper.assertTrue(ShipLimits.refusalFor(scene.server, unseen, ShipLimits.Reason.DETACH) == null, "réglage du serveur en attendant");
				helper.assertTrue(ShipLimitCache.get(scene.server).known(unseen) == null, "rien de noté avant la réponse");
				helper.assertTrue(ShipLimits.refusalFor(scene.server, unseen, ShipLimits.Reason.DETACH) == null, "toujours en attente");
				answer.complete(Optional.of("1"));
			}))
			.thenWaitUntil(() -> helper.assertTrue(ShipLimitCache.get(scene.server).known(unseen) != null, "réponse notée"))
			.thenExecute(scene.guard(() -> {
				assertRefusal(helper, ShipLimits.refusalFor(scene.server, unseen, ShipLimits.Reason.DETACH), REACHED_DETACH, 1, 1,
					"réponse de LuckPerms appliquée");

				// Commande, grade illisible à distance : la dernière limite connue, signalée.
				scene.server.services().nameToIdCache().add(new NameAndId(limited.getUUID(), limited.getScoreboardName()));
				TestHooks.setShipLimitRemoteMeta(limited.getUUID(), CompletableFuture.failedFuture(new IllegalStateException("panne de test")));
				operator.clearMessages();
				helper.assertValueEqual(run(scene.server, operator.createCommandSourceStack(), "spacecraft ship limit " + limited.getScoreboardName()),
					1, "commande pour le joueur hors ligne");
			}))
			.thenWaitUntil(() -> helper.assertTrue(operator.told(RANK_CACHED), "réponse de la commande"))
			.thenExecute(scene.last(() -> {
				Component reply = lastComponent(helper, operator.messages, STATUS);
				TranslatableContents contents = (TranslatableContents) reply.getContents();
				helper.assertValueEqual(contents.getArgs()[1], 1, "compte");
				helper.assertValueEqual(contents.getArgs()[2], 1, "dernière limite connue");
				helper.assertTrue(TestPlayers.hasKey(reply, OFFLINE_NOTE) && !TestPlayers.hasKey(reply, RANK_UNAVAILABLE), "repli signalé");
				helper.assertValueEqual(ShipLimitCache.get(scene.server).known(limited.getUUID()).rank(), Optional.of(1),
					"réponse illisible : valeurs connues gardées");
			}))
			.thenSucceed();
	}
}
