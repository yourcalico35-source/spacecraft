package com.spacecraft.test;

import static com.spacecraft.test.DockingTests.CONNECTOR_A;
import static com.spacecraft.test.DockingTests.CONNECTOR_B;

import com.mojang.authlib.GameProfile;
import com.mojang.brigadier.suggestion.Suggestion;
import com.spacecraft.access.BlockOwner;
import com.spacecraft.access.ContainerOwnership;
import com.spacecraft.content.blockentity.CargoContainerBlockEntity;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.content.blockentity.mech.JointBaseBlockEntity;
import com.spacecraft.gps.GpsEntry;
import com.spacecraft.gps.GpsRegistry;
import com.spacecraft.grid.staticgrid.StaticGridBases;
import com.spacecraft.logic.RateLimits;
import com.spacecraft.registry.ModAttachments;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.ModItems;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipRegistry;
import com.spacecraft.ship.assembly.ShipAssembler;
import com.spacecraft.ship.assembly.ShipOperationResult;
import com.spacecraft.ship.dock.DockLink;
import com.spacecraft.ship.dock.DockingService;
import com.spacecraft.ship.joint.JointHeads;
import com.spacecraft.ship.limit.BaseRegistry;
import com.spacecraft.ship.limit.GridDeletion;
import com.spacecraft.ship.limit.ShipLimits;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.survival.respawn.RespawnService;
import com.spacecraft.test.ShipLimitGameTests.Scene;
import com.spacecraft.test.TestPlayers.Probe;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import net.fabricmc.fabric.api.entity.FakePlayer;
import net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.gametest.framework.GameTestSequence;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.scores.PlayerTeam;
import org.jspecify.annotations.Nullable;

/**
 * {@code /spacecraft ship limit delete <id> [confirm]} ({@link GridDeletion}, lot {@code ship_limits}) : un joueur supprime pour de bon
 * une grille de son compte. Identifiants montrés, confirmation, refus (grille d'autrui, blocs d'autrui, joueur à bord, protection),
 * têtes d'articulation emportées, vaisseau amarré et blocs de Minecraft épargnés, contenu détruit sans rien au sol, grille qui a grandi
 * depuis sa description, grille déchargée retrouvée. La grosse base étalée sur plusieurs ticks et l'arrêt du serveur sont dans
 * {@code com.spacecraft.ship.limit.BaseRemovalGameTests}, la lecture des chunks dans {@code GridLoadingGameTests}.
 */
public class GridDeletionGameTests {
	private static final String LIMITS = "spacecraft-test:ship_limits";
	private static final String STATUS = "message.spacecraft.ship.limit.status";
	private static final String LIST_ENTRY = "message.spacecraft.ship.limit.list_entry";
	private static final String LIST_BASE = "message.spacecraft.ship.limit.list_base";
	private static final String KEY = "message.spacecraft.ship.limit.delete.";
	/** Assez pour qu'une base d'articulation alimentée refasse une tête, ou qu'une grille se reconstruise. */
	private static final int SETTLE_TICKS = 25;

	/** « Mod de protection » de test : positions dont la casse est refusée à tous. */
	private static final Set<BlockPos> PROTECTED = ConcurrentHashMap.newKeySet();

	static {
		PlayerBlockBreakEvents.BEFORE.register((level, player, pos, state, blockEntity) -> !PROTECTED.contains(pos));
	}

	// --- Outils ------------------------------------------------------------------------------------------------------

	/** Joueur dont les bases comptent (méta 20, suivi des bases démarré). */
	private static Probe owner(Scene scene, String prefix) {
		Probe player = scene.player(prefix, false);
		scene.meta(player.getUUID(), "20");
		ShipLimits.status(player);
		scene.helper.assertTrue(StaticGridBases.ensureActive(scene.server), "suivi des bases démarré");
		return player;
	}

	private static ShipLimits.Count count(Scene scene, Probe player) {
		return ShipLimits.count(scene.server, player.getUUID());
	}

	private static void block(GameTestHelper helper, BlockPos relative, Block block, Probe placer) {
		helper.setBlock(relative, block);
		helper.getBlockEntity(relative, SEBlockEntity.class).setPlacer(placer.getUUID(), placer.getScoreboardName());
	}

	/** Identifiant de la seule base du joueur. */
	private static String baseId(Scene scene, Probe player) {
		List<ShipLimits.LocatedBase> bases = count(scene, player).bases();
		scene.helper.assertValueEqual(bases.size(), 1, "bases du joueur");
		return Long.toString(bases.getFirst().id());
	}

	private static String shipId(Scene scene, Probe player, ShipEntity ship) {
		String id = count(scene, player).shipIds().get(ship.getUUID());
		scene.helper.assertTrue(id != null, "vaisseau compté");
		return id;
	}

	/** Tape la commande (débit remis à zéro) ; renvoie la réponse reçue par le joueur. */
	private static Component command(Scene scene, Probe player, String id, boolean confirm) {
		RateLimits.forget(player);
		player.clearMessages();
		ShipLimitGameTests.run(scene.server, player.createCommandSourceStack(), GridDeletion.COMMAND.substring(1) + id + (confirm ? " confirm" : ""));
		scene.helper.assertFalse(player.messages.isEmpty(), "réponse à la commande");
		return player.messages.getLast();
	}

	private static void expect(GameTestHelper helper, Component answer, String key, String what) {
		helper.assertTrue(ShipLimitGameTests.find(answer, KEY + key) != null, what + " : « " + key + " » attendu, reçu : " + answer.getString());
	}

	/**
	 * Ajoute à la séquence une commande et l'attente de sa réponse finale, recherche comprise ({@link #answer}) ; retentée tant que les
	 * recherches des tests voisins occupent le serveur.
	 */
	private static void ask(GameTestSequence sequence, Scene scene, Probe player, Supplier<String> id, boolean confirm) {
		sequence
			.thenWaitUntil(() -> accepted(scene.helper, command(scene, player, id.get(), confirm)))
			.thenWaitUntil(() -> answered(scene.helper, player));
	}

	/** Dans une attente : la commande n'a pas été écartée parce que trop de recherches sont en cours. */
	private static Component accepted(GameTestHelper helper, Component answer) {
		helper.assertTrue(ShipLimitGameTests.find(answer, KEY + "crowded") == null, "trop de recherches à la fois");
		return answer;
	}

	/** Nombre annoncé par la description : {@code blocks}, {@code heads} ou {@code items}. */
	private static void described(GameTestHelper helper, Component answer, String key, Number expected) {
		TranslatableContents line = ShipLimitGameTests.find(answer, KEY + key);
		helper.assertTrue(line != null && ((Number) line.getArgs()[0]).longValue() == expected.longValue(),
			key + " : " + expected + " attendus, reçu : " + answer.getString());
	}

	/** Les deux temps, la suppression étant faite dans la commande. */
	private static void delete(Scene scene, Probe player, String id, String what) {
		expect(scene.helper, command(scene, player, id, false), "button", what + ", demande");
		expect(scene.helper, command(scene, player, id, true), "done", what + ", confirmation");
	}

	/** Refus {@code key} dès la demande, et à la confirmation d'une demande déjà faite. */
	private static void refused(Scene scene, Probe player, String id, String key, String what) {
		expect(scene.helper, command(scene, player, id, false), "refused." + key, what);
	}

	private static void nothingDropped(GameTestHelper helper, String what) {
		AABB area = new AABB(helper.absolutePos(BlockPos.ZERO)).expandTowards(7.0, 7.0, 7.0).inflate(1.0);
		helper.assertValueEqual(helper.getLevel().getEntitiesOfClass(ItemEntity.class, area).size(), 0, what + " : objets au sol");
	}

	private static ShipEntity owned(Scene scene, ShipEntity ship, Probe owner) {
		ship.setOwner(owner.getUUID(), owner.getScoreboardName());
		return scene.keep(ship);
	}

	// --- Liste et identifiants ---------------------------------------------------------------------------------------

	/**
	 * Le joueur voit l'identifiant de son vaisseau (début de l'UUID) et de sa base (son numéro) ; un clic écrit la commande sans
	 * l'envoyer. Un opérateur qui regarde ce joueur les voit sans lien. La complétion donne aussi ceux que la liste ne montre pas.
	 */
	@GameTest(environment = LIMITS, maxTicks = 20)
	public void listShowsAnIdForEveryGrid(GameTestHelper helper) {
		Scene scene = new Scene(helper);
		scene.once(() -> {
			Probe player = owner(scene, "gridids");
			Probe operator = scene.player("grididsop", true);
			ShipEntity ship = scene.assembled(player, 0, "vaisseau");
			block(helper, new BlockPos(5, 1, 5), ModBlocks.BATTERY, player);
			helper.setBlock(new BlockPos(5, 2, 5), ModBlocks.LIGHT_ARMOR_BLOCK);
			String shipId = ship.getUUID().toString().substring(0, 8);
			String baseId = baseId(scene, player);

			ShipLimitGameTests.run(scene.server, player.createCommandSourceStack(), "spacecraft ship limit");
			Component own = ShipLimitGameTests.lastComponent(helper, player.messages, STATUS);
			for (List<String> line : List.of(List.of(LIST_ENTRY, shipId), List.of(LIST_BASE, baseId))) {
				TranslatableContents entry = ShipLimitGameTests.find(own, line.getFirst());
				helper.assertTrue(entry != null && entry.getArgs()[5] instanceof Component, "identifiant cliquable : " + own.getString());
				Component id = (Component) entry.getArgs()[5];
				helper.assertValueEqual(id.getString(), line.getLast(), "identifiant");
				helper.assertValueEqual(id.getStyle().getClickEvent(),
					new ClickEvent.SuggestCommand("/spacecraft ship limit delete " + line.getLast()), "clic : commande écrite, pas envoyée");
			}
			ShipLimitGameTests.run(scene.server, operator.createCommandSourceStack(), "spacecraft ship limit " + player.getScoreboardName());
			Component seen = ShipLimitGameTests.lastComponent(helper, operator.messages, STATUS);
			helper.assertValueEqual(ShipLimitGameTests.find(seen, LIST_ENTRY).getArgs()[5], shipId, "opérateur : sans lien");
			helper.assertValueEqual(ShipLimitGameTests.find(seen, LIST_BASE).getArgs()[5], Long.valueOf(baseId), "opérateur : sans lien");

			for (int i = 0; i < ShipLimits.MAX_LISTED + 3; i++) {
				scene.unloaded(scene.level, player.getUUID(), player.getScoreboardName());
			}
			var dispatcher = scene.server.getCommands().getDispatcher();
			List<String> completed = dispatcher.getCompletionSuggestions(dispatcher.parse("spacecraft ship limit delete ",
				player.createCommandSourceStack())).join().getList().stream().map(Suggestion::getText).toList();
			helper.assertValueEqual(completed.size(), ShipLimits.MAX_LISTED + 5, "complétion : toutes ses grilles");
			helper.assertTrue(completed.contains(shipId) && completed.contains(baseId), "complétion : " + completed);
			helper.assertTrue(dispatcher.getCompletionSuggestions(dispatcher.parse("spacecraft ship limit delete ",
				operator.createCommandSourceStack())).join().getList().isEmpty(), "complétion : jamais les grilles d'un autre");
		});
	}

	/** Complétion demandée en rafale : la même réponse pendant une seconde, puis la liste à jour. */
	@GameTest(environment = LIMITS, maxTicks = 60)
	public void completionIsReadOncePerSecond(GameTestHelper helper) {
		Scene scene = new Scene(helper);
		Probe player = owner(scene, "gridtyping");
		long[] first = new long[1];
		helper.startSequence()
			.thenExecute(scene.guard(() -> {
				scene.unloaded(scene.level, player.getUUID(), player.getScoreboardName());
				List<String> ids = GridDeletion.ids(player);
				helper.assertValueEqual(ids.size(), 1, "première liste");
				first[0] = scene.server.getTickCount();
				scene.unloaded(scene.level, player.getUUID(), player.getScoreboardName());
				helper.assertTrue(GridDeletion.ids(player) == ids, "redemandée aussitôt : rien n'est relu");
			}))
			.thenWaitUntil(() -> helper.assertValueEqual(GridDeletion.ids(player).size(), 2, "liste à jour"))
			.thenExecute(scene.last(() -> {
				long waited = scene.server.getTickCount() - first[0];
				helper.assertTrue(waited >= GridDeletion.IDS_TICKS && waited <= GridDeletion.IDS_TICKS + 2, "relue après " + waited + " ticks");
			}))
			.thenSucceed();
	}

	/** Deux vaisseaux dont l'UUID commence pareil : identifiants allongés ; le début commun est refusé, rien n'est supprimé. */
	@GameTest(environment = LIMITS, maxTicks = 20)
	public void ambiguousPrefixIsRefused(GameTestHelper helper) {
		Scene scene = new Scene(helper);
		scene.once(() -> {
			Probe player = owner(scene, "gridprefix");
			long high = UUID.randomUUID().getMostSignificantBits();
			List<ShipEntity> ships = new ArrayList<>();
			for (long i = 0; i < 2; i++) {
				ShipEntity ship = ShipEntity.create(scene.level, DockingTests.blocks(BlockPos.ZERO, DockingTests.armor(), BlockPos.ZERO.above(),
					DockingTests.armor()), helper.absolutePos(new BlockPos(2 + 3 * (int) i, 2, 2)));
				ship.setUUID(new UUID(high ^ i << 31, UUID.randomUUID().getLeastSignificantBits()));
				helper.assertTrue(scene.level.addFreshEntity(ship), "ajout");
				ships.add(owned(scene, ship, player));
			}
			String common = ships.getFirst().getUUID().toString().substring(0, 8);
			expect(helper, command(scene, player, common, false), "ambiguous", "début commun");
			String first = shipId(scene, player, ships.getFirst());
			helper.assertTrue(first.length() > 8 && first.startsWith(common), "identifiant allongé : " + first);
			delete(scene, player, first, "identifiant allongé");
			helper.assertTrue(ships.getFirst().isRemoved() && !ships.getLast().isRemoved(), "le bon vaisseau");
			helper.assertValueEqual(shipId(scene, player, ships.getLast()), common, "plus ambigu : de nouveau court");
		});
	}

	// --- Confirmation ------------------------------------------------------------------------------------------------

	/**
	 * Rien n'est supprimé sans une demande de moins de 60 s pour cette grille : confirmation seule, demande d'une autre grille, demande
	 * périmée. Confirmée, la grille quitte le monde, le registre et le compte ; la même confirmation ne vaut pas deux fois.
	 */
	@GameTest(environment = LIMITS, maxTicks = 20)
	public void deletionNeedsAFreshRequestForTheSameGrid(GameTestHelper helper) {
		Scene scene = new Scene(helper);
		scene.once(() -> {
			Probe player = owner(scene, "gridconfirm");
			ShipEntity first = scene.assembled(player, 0, "premier");
			ShipEntity second = scene.assembled(player, 8, "second");
			String firstId = shipId(scene, player, first);
			String secondId = shipId(scene, player, second);
			expect(helper, command(scene, player, firstId, true), "confirm_first", "sans demande");
			Component described = command(scene, player, firstId, false);
			described(helper, described, "blocks", 2);
			expect(helper, command(scene, player, secondId, true), "confirm_first", "autre grille");
			GridDeletion.age(player, GridDeletion.CONFIRM_TICKS);
			expect(helper, command(scene, player, firstId, true), "confirm_first", "demande périmée");
			helper.assertTrue(!first.isRemoved() && !second.isRemoved(), "rien de supprimé");
			helper.assertValueEqual(count(scene, player).total(), 2, "compte inchangé");

			command(scene, player, firstId, false);
			GridDeletion.age(player, GridDeletion.CONFIRM_TICKS - 1);
			expect(helper, command(scene, player, firstId, true), "done", "demande encore bonne");
			helper.assertTrue(first.isRemoved() && !second.isRemoved(), "seul le premier est supprimé");
			helper.assertTrue(ShipRegistry.get(scene.server).get(first.getUUID()) == null, "retiré du registre");
			helper.assertValueEqual(count(scene, player).total(), 1, "le compte baisse");
			expect(helper, command(scene, player, firstId, true), "unknown", "déjà supprimé");
			nothingDropped(helper, "vaisseau supprimé");
		});
	}

	/**
	 * Débris relié à une base entre la demande et la confirmation : son numéro désigne maintenant l'ensemble. Rien n'est supprimé, la
	 * grille est décrite de nouveau avec ses nouveaux chiffres ; cette description-là se confirme.
	 */
	@GameTest(environment = LIMITS, maxTicks = 200)
	public void gridJoinedSinceTheRequestIsDescribedAgain(GameTestHelper helper) {
		Scene scene = new Scene(helper);
		Probe player = owner(scene, "gridjoined");
		BlockPos debris = new BlockPos(1, 1, 3);
		BlockPos base = new BlockPos(5, 1, 3);
		String[] id = new String[1];
		List<BlockPos> all = List.of(debris, debris.above(), debris.east(), debris.east(2), debris.east(3), base, base.above(), base.east());
		GameTestSequence sequence = helper.startSequence()
			.thenExecute(scene.guard(() -> {
				block(helper, debris, ModBlocks.BATTERY, player);
				helper.setBlock(debris.above(), ModBlocks.LIGHT_ARMOR_BLOCK);
				id[0] = baseId(scene, player);
				block(helper, base, ModBlocks.BATTERY, player);
				helper.setBlock(base.above(), ModBlocks.LIGHT_ARMOR_BLOCK);
				helper.setBlock(base.east(), ModBlocks.LIGHT_ARMOR_BLOCK);
				helper.assertValueEqual(count(scene, player).tally().bases(), 2, "un débris et une base");
			}))
			.thenExecuteAfter(SETTLE_TICKS, scene.guard(() -> {
				Component answer = command(scene, player, id[0], false);
				expect(helper, answer, "button", "débris seul");
				described(helper, answer, "blocks", 2);
				for (int i = 1; i <= 3; i++) {
					helper.setBlock(debris.east(i), ModBlocks.LIGHT_ARMOR_BLOCK);
				}
			}));
		ask(sequence, scene, player, () -> id[0], true);
		sequence.thenExecute(scene.guard(() -> {
			Component answer = answer(player);
			expect(helper, answer, "changed", "débris relié à la base");
			expect(helper, answer, "button", "nouvelle description");
			described(helper, answer, "blocks", all.size());
			helper.assertValueEqual(baseId(scene, player), id[0], "le numéro du débris désigne l'ensemble");
			for (BlockPos pos : all) {
				helper.assertFalse(helper.getBlockState(pos).isAir(), "rien n'est supprimé en " + pos);
			}
		}));
		ask(sequence, scene, player, () -> id[0], true);
		sequence
			.thenExecute(scene.last(() -> {
				expect(helper, answer(player), "done", "nouvelle description confirmée");
				for (BlockPos pos : all) {
					helper.assertBlockPresent(Blocks.AIR, pos);
				}
				helper.assertValueEqual(count(scene, player).total(), 0, "compte");
			}))
			.thenSucceed();
	}

	/** Un objet ou un bloc de plus depuis la description : décrite de nouveau, à chaque fois. Un de moins : la confirmation vaut. */
	@GameTest(environment = LIMITS, maxTicks = 20)
	public void onlyLossesNotDescribedAskAgain(GameTestHelper helper) {
		Scene scene = new Scene(helper);
		scene.once(() -> {
			Probe player = owner(scene, "gridgrown");
			ShipEntity ship = owned(scene, DockingTests.spawn(helper, DockingTests.blocks(BlockPos.ZERO,
				ModBlocks.SMALL_CARGO_CONTAINER.defaultBlockState(), BlockPos.ZERO.above(), DockingTests.armor()), new BlockPos(3, 2, 3)), player);
			CargoContainerBlockEntity cargo = TopologyTests.hosted(helper, ship, BlockPos.ZERO, CargoContainerBlockEntity.class);
			cargo.setItem(0, new ItemStack(ModItems.STEEL_PLATE, 5));
			String id = shipId(scene, player, ship);
			// Vaisseau du joueur : son contenu est à lui, même dans un cargo sans poseur connu.
			described(helper, command(scene, player, id, false), "items", 5);
			cargo.setItem(0, new ItemStack(ModItems.STEEL_PLATE, 6));
			Component answer = command(scene, player, id, true);
			expect(helper, answer, "changed", "un objet de plus");
			described(helper, answer, "items", 6);
			ship.setBlockState(BlockPos.ZERO.above(2), DockingTests.armor());
			answer = command(scene, player, id, true);
			expect(helper, answer, "changed", "un bloc de plus");
			described(helper, answer, "blocks", 3);
			helper.assertFalse(ship.isRemoved(), "rien de supprimé");
			cargo.setItem(0, new ItemStack(ModItems.STEEL_PLATE, 2));
			expect(helper, command(scene, player, id, true), "done", "des objets en moins");
			helper.assertTrue(ship.isRemoved(), "supprimé");
		});
	}

	/**
	 * Une seule grille de son propre compte : vaisseau et base d'un autre refusés, grille cédée entre la demande et la confirmation,
	 * vaisseau d'un seul bloc, faux joueur, console.
	 */
	@GameTest(environment = LIMITS, maxTicks = 20)
	public void onlyOnesOwnCountedGridsAreDeleted(GameTestHelper helper) {
		Scene scene = new Scene(helper);
		scene.once(() -> {
			Probe player = owner(scene, "gridown");
			Probe other = owner(scene, "gridother");
			ShipEntity foreign = scene.assembled(other, 0, "vaisseau d'un autre");
			block(helper, new BlockPos(5, 1, 5), ModBlocks.BATTERY, other);
			helper.setBlock(new BlockPos(5, 2, 5), ModBlocks.LIGHT_ARMOR_BLOCK);
			for (String id : List.of(shipId(scene, other, foreign), foreign.getUUID().toString(), baseId(scene, other))) {
				expect(helper, command(scene, player, id, false), "unknown", "grille d'un autre, demande");
				expect(helper, command(scene, player, id, true), "unknown", "grille d'un autre, confirmation");
			}

			ShipEntity mine = scene.assembled(player, 2, "vaisseau du joueur");
			String id = shipId(scene, player, mine);
			command(scene, player, id, false);
			mine.setOwner(other.getUUID(), other.getScoreboardName());
			expect(helper, command(scene, player, id, true), "unknown", "cédé entre-temps");
			mine.setOwner(player.getUUID(), player.getScoreboardName());
			mine.setBlockState(mine.getStorage().bounds().maxY() == 0 ? BlockPos.ZERO.below() : BlockPos.ZERO.above(), Blocks.AIR.defaultBlockState());
			helper.assertValueEqual(count(scene, player).total(), 0, "un seul bloc : pas compté");
			expect(helper, command(scene, player, id, true), "unknown", "un seul bloc");

			FakePlayer fake = FakePlayer.get(scene.level, new GameProfile(other.getUUID(), other.getScoreboardName()));
			String otherId = shipId(scene, other, foreign);
			helper.assertFalse(GridDeletion.describe(fake, otherId).success(), "faux joueur, demande");
			helper.assertFalse(GridDeletion.confirm(fake, otherId).success(), "faux joueur, confirmation");
			helper.assertValueEqual(ShipLimitGameTests.run(scene.server, scene.server.createCommandSourceStack(),
				"spacecraft ship limit delete " + otherId), -1, "console");
			helper.assertTrue(!foreign.isRemoved() && !mine.isRemoved(), "rien de supprimé");
			helper.assertBlockPresent(ModBlocks.BATTERY, new BlockPos(5, 1, 5));
		});
	}

	// --- Refus -------------------------------------------------------------------------------------------------------

	/**
	 * Blocs d'autrui : poser plus de blocs fonctionnels que la victime rend propriétaire de sa base, sans permettre de l'effacer, ni une
	 * fois assemblée. Même équipe, ou bloc de l'autre retiré : permis.
	 */
	@GameTest(environment = LIMITS, maxTicks = 200)
	public void blocksOfAnotherCrewRefuseTheDeletion(GameTestHelper helper) {
		Scene scene = new Scene(helper);
		Probe attacker = owner(scene, "gridmost");
		Probe victim = owner(scene, "gridleast");
		BlockPos hers = new BlockPos(3, 1, 3);
		block(helper, hers, ModBlocks.BATTERY, victim);
		helper.setBlock(hers.above(), ModBlocks.LIGHT_ARMOR_BLOCK);
		GameTestSequence sequence = helper.startSequence()
			.thenWaitUntil(() -> helper.assertValueEqual(count(scene, victim).tally().bases(), 1, "base de la victime"))
			.thenExecute(scene.guard(() -> {
				block(helper, hers.east(), ModBlocks.BATTERY, attacker);
				block(helper, hers.west(), ModBlocks.BATTERY, attacker);
			}))
			.thenWaitUntil(() -> helper.assertTrue(count(scene, victim).tally().bases() == 0 && count(scene, attacker).tally().bases() == 1,
				"la base change de propriétaire"))
			.thenExecute(scene.guard(() -> {
				String id = baseId(scene, attacker);
				refused(scene, attacker, id, "blocks", "bloc de la victime");
				expect(helper, command(scene, attacker, id, true), "confirm_first", "refusée : aucune demande gardée");
				helper.setBlock(hers, Blocks.AIR);
				helper.setBlock(hers, ModBlocks.LIGHT_ARMOR_BLOCK);
			}))
			.thenExecuteAfter(SETTLE_TICKS, scene.guard(() -> {
				// Bloc de la victime posé après la demande, juste avant la confirmation : la grille est refaite, puis revérifiée.
				String id = baseId(scene, attacker);
				expect(helper, command(scene, attacker, id, false), "button", "sans bloc de la victime");
				block(helper, hers, ModBlocks.BATTERY, victim);
			}));
		ask(sequence, scene, attacker, () -> baseId(scene, attacker), true);
		sequence
			.thenExecute(scene.last(() -> {
				expect(helper, answer(attacker), "refused.blocks", "revérifié à la confirmation");
				for (BlockPos pos : List.of(hers, hers.east(), hers.west())) {
					helper.assertBlockPresent(ModBlocks.BATTERY, pos);
				}

				// Assemblée au nom de l'attaquant : le poseur suit le bloc à bord.
				ShipOperationResult assembled = ShipAssembler.assemble(scene.level, helper.absolutePos(hers), null);
				helper.assertTrue(assembled.success(), "assemblage : " + assembled.message().getString());
				ShipEntity ship = owned(scene, assembled.ship(), attacker);
				String shipId = shipId(scene, attacker, ship);
				refused(scene, attacker, shipId, "blocks", "à bord aussi");
				helper.assertFalse(ship.isRemoved(), "vaisseau intact");

				var scoreboard = scene.level.getScoreboard();
				PlayerTeam team = scoreboard.addPlayerTeam("grid-" + ship.getId());
				scene.onClose(() -> scoreboard.removePlayerTeam(team));
				scoreboard.addPlayerToTeam(attacker.getScoreboardName(), team);
				scoreboard.addPlayerToTeam(victim.getScoreboardName(), team);
				delete(scene, attacker, shipId, "même équipage");
				helper.assertTrue(ship.isRemoved(), "vaisseau supprimé");
			}))
			.thenSucceed();
	}

	/** Base passée à un autre joueur pendant que la commande attend sa grille : épargnée, le compte est relu au moment d'agir. */
	@GameTest(environment = LIMITS, maxTicks = 200)
	public void baseLostDuringTheSearchIsSpared(GameTestHelper helper) {
		Scene scene = new Scene(helper);
		Probe player = owner(scene, "gridlost");
		Probe other = owner(scene, "gridfound");
		BlockPos battery = new BlockPos(3, 1, 3);
		String[] id = new String[1];
		Component[] first = new Component[1];
		block(helper, battery, ModBlocks.BATTERY, player);
		helper.setBlock(battery.above(), ModBlocks.LIGHT_ARMOR_BLOCK);
		helper.startSequence()
			.thenExecuteAfter(SETTLE_TICKS, scene.guard(() -> {
				id[0] = baseId(scene, player);
				expect(helper, command(scene, player, id[0], false), "button", "demande");
				block(helper, battery.east(), ModBlocks.BATTERY, player);
			}))
			.thenWaitUntil(() -> {
				// Bloc fonctionnel ajouté à une grille qui vient d'être refaite : elle est encore à refaire, la confirmation l'attend.
				count(scene, player);
				helper.setBlock(battery.west(), Blocks.AIR);
				block(helper, battery.west(), ModBlocks.BATTERY, player);
				first[0] = accepted(helper, command(scene, player, id[0], true));
				for (BlockPos pos : List.of(battery, battery.east(), battery.west())) {
					helper.getBlockEntity(pos, SEBlockEntity.class).setPlacer(other.getUUID(), other.getScoreboardName());
				}
			})
			.thenExecute(scene.guard(() -> expect(helper, first[0], "searching", "grille à refaire")))
			.thenWaitUntil(() -> answered(helper, player))
			.thenExecute(scene.last(() -> {
				expect(helper, answer(player), "not_yours", "plus dans son compte");
				helper.assertBlockPresent(ModBlocks.BATTERY, battery);
				helper.assertValueEqual(count(scene, other).tally().bases(), 1, "base de l'autre joueur");
			}))
			.thenSucceed();
	}

	/**
	 * Un seul bloc à retirer protégé par un mod de protection : toute la base reste, contenu compris. Un bloc de Minecraft protégé qui la
	 * touche ne gêne pas : il n'est pas retiré.
	 */
	@GameTest(environment = LIMITS, maxTicks = 20)
	public void oneProtectedBlockKeepsTheWholeBase(GameTestHelper helper) {
		Scene scene = new Scene(helper);
		scene.once(() -> {
			Probe player = owner(scene, "gridclaim");
			BlockPos cargo = new BlockPos(3, 1, 3);
			block(helper, cargo, ModBlocks.SMALL_CARGO_CONTAINER, player);
			helper.getBlockEntity(cargo, CargoContainerBlockEntity.class).setItem(0, new ItemStack(ModItems.STEEL_PLATE, 5));
			helper.setBlock(cargo.above(), ModBlocks.LIGHT_ARMOR_BLOCK);
			BlockPos claimed = helper.absolutePos(cargo.above());
			String id = baseId(scene, player);
			command(scene, player, id, false);
			scene.onClose(() -> PROTECTED.remove(claimed));
			PROTECTED.add(claimed);
			expect(helper, command(scene, player, id, true), "refused.protected", "protégé depuis la demande");
			refused(scene, player, id, "protected", "protégé dès la demande");
			helper.assertBlockPresent(ModBlocks.LIGHT_ARMOR_BLOCK, cargo.above());
			helper.assertValueEqual(helper.getBlockEntity(cargo, CargoContainerBlockEntity.class).getItem(0).getCount(), 5, "contenu intact");
			PROTECTED.remove(claimed);
			BlockPos planks = helper.absolutePos(cargo.east());
			helper.setBlock(cargo.east(), Blocks.OAK_PLANKS);
			scene.onClose(() -> PROTECTED.remove(planks));
			PROTECTED.add(planks);
			delete(scene, player, id, "protection levée");
			helper.assertBlockPresent(Blocks.AIR, cargo);
			helper.assertBlockPresent(Blocks.OAK_PLANKS, cargo.east());
		});
	}

	/**
	 * Personne à bord ni tout près, propriétaire compris : joueur assis, debout dans la coque, contre un bloc de la base. Un joueur d'un
	 * autre équipage n'est pas nommé.
	 */
	@GameTest(environment = LIMITS, maxTicks = 20)
	public void playersAboardRefuseTheDeletion(GameTestHelper helper) {
		Scene scene = new Scene(helper);
		scene.once(() -> {
			Probe player = owner(scene, "gridaboard");
			Probe visitor = scene.player("gridvisitor", false);
			BlockPos seat = new BlockPos(1, 1, 1);
			ShipBlockStorage storage = new ShipBlockStorage();
			TopologyTests.box(storage, BlockPos.ZERO, new BlockPos(2, 0, 2), TopologyTests.armor());
			storage.setBlockState(new BlockPos(0, 3, 0), TopologyTests.armor());
			storage.setBlockState(seat, ModBlocks.PASSENGER_SEAT.defaultBlockState());
			ShipEntity ship = owned(scene, TopologyTests.spawn(helper, storage, new BlockPos(3, 2, 1)), player);
			String id = shipId(scene, player, ship);
			var stand = helper.spawn(EntityTypes.ARMOR_STAND, new BlockPos(1, 1, 6));
			ship.seats().assign(stand.getId(), seat, scene.level.getGameTime());
			expect(helper, command(scene, player, id, false), "button", "siège occupé, mais pas par un joueur");
			ship.seats().release(stand.getId(), false);
			stand.discard();

			helper.assertValueEqual(ship.trySeat(player, seat), InteractionResult.SUCCESS, "propriétaire assis");
			Component refusal = command(scene, player, id, true);
			expect(helper, refusal, "refused.aboard", "propriétaire assis");
			helper.assertTrue(refusal.getString().contains(player.getScoreboardName()), "nommé : " + refusal.getString());
			player.stopRiding();
			Vec3 away = Vec3.atBottomCenterOf(helper.absolutePos(new BlockPos(0, 1, 7)));
			player.snapTo(away.x, away.y, away.z);

			Vec3 inside = Vec3.atBottomCenterOf(helper.absolutePos(new BlockPos(5, 3, 1)));
			visitor.snapTo(inside.x, inside.y, inside.z);
			refusal = command(scene, player, id, true);
			expect(helper, refusal, "refused.aboard", "visiteur dans la coque");
			expect(helper, refusal, "refused.someone", "visiteur d'un autre équipage : pas nommé");
			helper.assertFalse(ship.isRemoved(), "vaisseau intact");
			visitor.snapTo(away.x, away.y, away.z);
			expect(helper, command(scene, player, id, true), "done", "plus personne, même demande");

			BlockPos battery = new BlockPos(3, 1, 3);
			block(helper, battery, ModBlocks.BATTERY, player);
			helper.setBlock(battery.above(), ModBlocks.LIGHT_ARMOR_BLOCK);
			Vec3 beside = Vec3.atBottomCenterOf(helper.absolutePos(battery.east()));
			visitor.snapTo(beside.x, beside.y, beside.z);
			refused(scene, player, baseId(scene, player), "aboard", "contre la base");
			visitor.snapTo(away.x, away.y, away.z);
			delete(scene, player, baseId(scene, player), "écarté");
		});
	}

	/** Drone piloté à distance : refusé tant que la session dure. */
	@GameTest(environment = RemoteControlGameTests.REMOTE, maxTicks = 100)
	public void remotePilotRefusesTheDeletion(GameTestHelper helper) {
		Scene scene = new Scene(helper);
		Probe player = RemoteControlGameTests.pilot(helper, net.minecraft.world.level.GameType.SURVIVAL, "griddrone", false);
		RemoteControlGameTests.Drone drone = RemoteControlGameTests.slab(helper, player);
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(drone.ready(helper), "drone prêt"))
			.thenExecute(scene.guard(() -> {
				String id = shipId(scene, player, drone.ship());
				helper.assertTrue(RemoteControlGameTests.take(player, drone), "prise en main : " + player.messages);
				refused(scene, player, id, "aboard", "piloté à distance");
				com.spacecraft.remote.RemoteSessions.release(player);
				delete(scene, player, id, "session finie");
				helper.assertTrue(drone.ship().isRemoved(), "drone supprimé");
			}))
			.thenExecute(scene.last(() -> RemoteControlGameTests.cleanup(helper, List.of(player), drone.ship())))
			.thenSucceed();
	}

	/** Vaisseau illisible ou en passage d'orbite pas encore écrit : refusés, rien n'est retiré du registre. */
	@GameTest(environment = LIMITS, maxTicks = 20)
	public void unreadableAndTransitingShipsAreRefused(GameTestHelper helper) {
		Scene scene = new Scene(helper);
		scene.once(() -> {
			Probe player = owner(scene, "gridtransit");
			ShipEntity ship = scene.assembled(player, 0, "vaisseau");
			ShipRegistry registry = ShipRegistry.get(scene.server);
			registry.recordTransit(ship);
			String id = shipId(scene, player, ship);
			refused(scene, player, id, "transit", "passage en attente");
			registry.confirmTransit(ship.getUUID(), Long.MAX_VALUE);

			var saved = TopologyTests.save(helper, scene.assembled(player, 8, "modèle"));
			saved.remove("UUID");
			saved.remove("blocks");
			ShipEntity unreadable = TopologyTests.read(helper, saved);
			helper.assertTrue(unreadable.isUnreadable(), "illisible");
			unreadable.setPos(Vec3.atCenterOf(helper.absolutePos(new BlockPos(5, 5, 2))));
			helper.assertTrue(scene.level.addFreshEntity(unreadable), "ajout");
			owned(scene, unreadable, player);
			refused(scene, player, shipId(scene, player, unreadable), "unreadable", "illisible");
			helper.assertTrue(!unreadable.isRemoved() && registry.get(ship.getUUID()) != null, "rien de supprimé");
			delete(scene, player, id, "passage écrit");
		});
	}

	// --- Groupe ------------------------------------------------------------------------------------------------------

	/**
	 * Vaisseau à rotor, tête sur tête : le groupe part d'un coup, et ne compte plus. Tête donnée à un autre joueur : tout est refusé.
	 */
	@GameTest(environment = LIMITS, maxTicks = 200)
	public void jointHeadsLeaveWithTheirShip(GameTestHelper helper) {
		Scene scene = new Scene(helper);
		Probe player = owner(scene, "gridheads");
		Probe other = scene.player("gridheadother", false);
		ShipEntity ship = owned(scene, JointTests.shipWithBase(helper, new BlockPos(3, 2, 2), ModBlocks.ROTOR, Direction.UP, 1), player);
		JointBaseBlockEntity base = JointTests.shipBase(helper, ship);
		ShipEntity[] heads = new ShipEntity[2];
		helper.startSequence()
			.thenWaitUntil(() -> {
				ShipEntity linked = JointTests.head(helper, base);
				helper.assertTrue(linked != null && JointTests.clusterJoint(linked) != null, "groupe formé");
			})
			.thenExecute(scene.guard(() -> {
				base.setAutoHead(false);
				heads[0] = scene.keep(JointTests.requireHead(helper, base));
				heads[0].setBlockState(BlockPos.ZERO.above(), JointTests.base(ModBlocks.ROTOR, Direction.UP));
			}))
			.thenExecuteAfter(2, scene.guard(() -> {
				JointBaseBlockEntity chained = TopologyTests.hosted(helper, heads[0], BlockPos.ZERO.above(), JointBaseBlockEntity.class);
				chained.setAutoHead(false);
				helper.assertValueEqual(JointHeads.spawnFree(chained, chained.gridContext()), JointHeads.Result.SPAWNED, "tête sur la tête");
				heads[1] = scene.keep(JointTests.requireHead(helper, chained));
				heads[1].setBlockState(BlockPos.ZERO.above(), TopologyTests.armor());
				helper.assertValueEqual(count(scene, player).total(), 1, "un groupe, une grille");
				String id = shipId(scene, player, ship);
				heads[1].setOwner(other.getUUID(), other.getScoreboardName());
				refused(scene, player, id, "head", "tête d'un autre joueur");
				heads[1].setOwner(player.getUUID(), player.getScoreboardName());

				Component described = command(scene, player, id, false);
				described(helper, described, "heads", 2);
				expect(helper, command(scene, player, id, true), "done", "groupe");
				helper.assertTrue(ship.isRemoved() && heads[0].isRemoved() && heads[1].isRemoved(), "tout le groupe est parti");
				helper.assertValueEqual(count(scene, player).total(), 0, "plus rien ne compte");
			}))
			.thenExecuteAfter(SETTLE_TICKS, scene.last(() -> {
				helper.assertValueEqual(count(scene, player).total(), 0, "toujours rien");
				nothingDropped(helper, "groupe");
			}))
			.thenSucceed();
	}

	/**
	 * Base du monde à rotor alimenté, tête automatique et plaques en réserve : base et tête partent ensemble, aucune tête n'est refaite,
	 * rien ne tombe, et le compte passe de 1 à 0 sans remonter.
	 */
	@GameTest(environment = LIMITS, maxTicks = 200)
	public void jointHeadsLeaveWithTheirBase(GameTestHelper helper) {
		Scene scene = new Scene(helper);
		Probe player = owner(scene, "gridbasehead");
		BlockPos rotor = new BlockPos(4, 1, 4);
		JointBaseBlockEntity base = JointTests.worldBase(helper, rotor, ModBlocks.ROTOR, Direction.UP, 16);
		for (BlockPos pos : List.of(rotor, rotor.east(), rotor.west())) {
			helper.getBlockEntity(pos, SEBlockEntity.class).setPlacer(player.getUUID(), player.getScoreboardName());
		}
		ShipEntity[] head = new ShipEntity[1];
		int[] most = new int[1];
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(JointTests.head(helper, base) != null, "tête automatique"))
			.thenExecuteAfter(2, scene.guard(() -> {
				head[0] = scene.keep(JointTests.requireHead(helper, base));
				head[0].setBlockState(BlockPos.ZERO.above(), TopologyTests.armor());
				helper.assertValueEqual(count(scene, player).total(), 1, "base et tête : une grille");
				delete(scene, player, baseId(scene, player), "base à rotor");
				helper.assertTrue(head[0].isRemoved(), "tête partie avec sa base");
				for (BlockPos pos : List.of(rotor, rotor.east(), rotor.west())) {
					helper.assertBlockPresent(Blocks.AIR, pos);
				}
			}))
			.thenExecuteFor(SETTLE_TICKS, () -> most[0] = Math.max(most[0], count(scene, player).total()))
			.thenExecute(scene.last(() -> {
				helper.assertValueEqual(most[0], 0, "compte après la suppression");
				nothingDropped(helper, "base à rotor");
			}))
			.thenSucceed();
	}

	/** Vaisseau amarré par connecteur : seul le vaisseau désigné part, l'autre reste, libre. */
	@GameTest(environment = LIMITS, maxTicks = 60)
	public void dockedShipIsSpared(GameTestHelper helper) {
		Scene scene = new Scene(helper);
		Probe player = owner(scene, "griddock");
		DockingTests.Pair pair = DockingTests.facingPair(helper, new BlockPos(2, 3, 3), DockingTests.simpleA(), DockingTests.simpleB(),
			new org.joml.Vector3d(), 0.0);
		owned(scene, pair.a(), player);
		owned(scene, pair.b(), player);
		helper.startSequence()
			.thenExecuteAfter(3, scene.guard(() -> {
				helper.assertValueEqual(DockingTests.docking(helper).lockForTests(pair.a(), CONNECTOR_A, pair.b(), CONNECTOR_B),
					DockingService.LockResult.LOCKED, "verrouillage");
				helper.assertValueEqual(count(scene, player).total(), 2, "deux vaisseaux");
				delete(scene, player, shipId(scene, player, pair.a()), "vaisseau amarré");
				helper.assertTrue(pair.a().isRemoved() && !pair.b().isRemoved(), "l'amarré est épargné");
			}))
			.thenExecuteAfter(2, scene.last(() -> {
				helper.assertFalse(DockingTests.linked(pair.b(), CONNECTOR_B, DockLink.Kind.CONNECTOR), "connecteur libéré");
				helper.assertValueEqual(count(scene, player).total(), 1, "un vaisseau de moins");
			}))
			.thenSucceed();
	}

	/** Vaisseau amarré au connecteur d'une base : la base part, le vaisseau reste, libre, et compte toujours. */
	@GameTest(environment = LIMITS, maxTicks = 100)
	public void shipDockedToADeletedBaseIsSpared(GameTestHelper helper) {
		Scene scene = new Scene(helper);
		Probe player = owner(scene, "gridport");
		BlockPos port = new BlockPos(2, 1, 3);
		helper.setBlock(port, DockingTests.connector(Direction.EAST));
		helper.getBlockEntity(port, SEBlockEntity.class).setPlacer(player.getUUID(), player.getScoreboardName());
		helper.setBlock(port.west(), ModBlocks.LIGHT_ARMOR_BLOCK);
		ShipEntity ship = owned(scene, DockingTests.spawn(helper, DockingTests.simpleB(), port.east()), player);
		helper.startSequence()
			.thenExecuteAfter(SETTLE_TICKS, scene.guard(() -> {
				helper.assertValueEqual(DockingTests.docking(helper).lockForTests(null, helper.absolutePos(port), ship, CONNECTOR_B),
					DockingService.LockResult.LOCKED, "verrouillage");
				helper.assertValueEqual(count(scene, player).total(), 2, "une base et un vaisseau");
			}))
			.thenExecuteAfter(2, scene.guard(() -> {
				helper.assertTrue(DockingTests.linked(ship, CONNECTOR_B, DockLink.Kind.CONNECTOR), "amarré");
				delete(scene, player, baseId(scene, player), "base au vaisseau amarré");
				helper.assertBlockPresent(Blocks.AIR, port);
				helper.assertFalse(ship.isRemoved(), "vaisseau épargné");
			}))
			.thenExecuteAfter(2, scene.last(() -> {
				helper.assertFalse(DockingTests.linked(ship, CONNECTOR_B, DockLink.Kind.CONNECTOR), "connecteur libéré");
				helper.assertTrue(!ship.isRemoved() && ship.getStorage().blockCount() == 2, "vaisseau entier");
				helper.assertValueEqual(count(scene, player).total(), 1, "seul le vaisseau compte");
				nothingDropped(helper, "base au vaisseau amarré");
			}))
			.thenSucceed();
	}

	/**
	 * Construction posée sur les rotors de deux vaisseaux : le premier supprimé, elle reste au second ; le second supprimé, elle part
	 * avec lui.
	 */
	@GameTest(environment = LIMITS, maxTicks = 200)
	public void headCarriedByTwoShipsStaysWithTheOther(GameTestHelper helper) {
		Scene scene = new Scene(helper);
		Probe player = owner(scene, "gridbridge");
		ShipEntity left = owned(scene, JointTests.shipWithBase(helper, new BlockPos(0, 2, 2), ModBlocks.ROTOR, Direction.UP, 1), player);
		ShipEntity right = owned(scene, JointTests.shipWithBase(helper, new BlockPos(4, 2, 2), ModBlocks.ROTOR, Direction.UP, 0), player);
		JointBaseBlockEntity first = JointTests.shipBase(helper, left);
		JointBaseBlockEntity second = JointTests.shipBase(helper, right);
		second.setAutoHead(false);
		ShipEntity[] bridge = new ShipEntity[1];
		helper.startSequence()
			.thenWaitUntil(() -> {
				ShipEntity linked = JointTests.head(helper, first);
				helper.assertTrue(linked != null && JointTests.clusterJoint(linked) != null, "groupe formé");
			})
			.thenExecute(scene.guard(() -> {
				first.setAutoHead(false);
				bridge[0] = scene.keep(JointTests.requireHead(helper, first));
				for (int i = 0; i <= 4; i++) {
					bridge[0].setBlockState(new BlockPos(i, 1, 0), TopologyTests.armor());
				}
				bridge[0].setBlockState(new BlockPos(4, 0, 0), bridge[0].getBlockState(BlockPos.ZERO));
				helper.assertValueEqual(JointHeads.attachAlignedResult(second, second.gridContext()), JointHeads.Result.ATTACHED, "second rotor");
			}))
			.thenExecuteAfter(2, scene.guard(() -> {
				helper.assertValueEqual(count(scene, player).total(), 2, "deux vaisseaux, un pont");
				String id = shipId(scene, player, left);
				Component answer = command(scene, player, id, false);
				helper.assertTrue(ShipLimitGameTests.find(answer, KEY + "heads") == null, "le pont n'est pas annoncé : " + answer.getString());
				expect(helper, command(scene, player, id, true), "done", "premier vaisseau");
				helper.assertTrue(left.isRemoved() && !right.isRemoved() && !bridge[0].isRemoved(), "le pont reste au second");
			}))
			.thenExecuteAfter(2, scene.last(() -> {
				helper.assertTrue(JointTests.head(helper, second) == bridge[0], "toujours la tête du second rotor");
				helper.assertValueEqual(count(scene, player).total(), 1, "un seul groupe");
				String id = shipId(scene, player, right);
				described(helper, command(scene, player, id, false), "heads", 1);
				expect(helper, command(scene, player, id, true), "done", "second vaisseau");
				helper.assertTrue(right.isRemoved() && bridge[0].isRemoved(), "le pont part avec le dernier qui le porte");
				helper.assertValueEqual(count(scene, player).total(), 0, "plus rien ne compte");
			}))
			.thenSucceed();
	}

	/** Station ancrée : un vaisseau comme un autre. */
	@GameTest(environment = LIMITS, maxTicks = 20)
	public void anchoredStationIsDeleted(GameTestHelper helper) {
		Scene scene = new Scene(helper);
		scene.once(() -> {
			Probe player = owner(scene, "gridstation");
			ShipEntity station = scene.assembled(player, 4, "station");
			station.setAnchored(true);
			delete(scene, player, shipId(scene, player, station), "station ancrée");
			helper.assertTrue(station.isRemoved(), "station supprimée");
		});
	}

	// --- Contenu -----------------------------------------------------------------------------------------------------

	/**
	 * Tout part avec les blocs de la base : objets du cargo (rien au sol, écran ouvert fermé), balise effacée du GPS, station médicale (le
	 * lien de réapparition est perdu, pas le joueur). La pierre voisine reste, et le tonneau vanilla avec ce qu'il contient.
	 */
	@GameTest(environment = LIMITS, maxTicks = 100)
	public void contentsVanishWithTheBase(GameTestHelper helper) {
		Scene scene = new Scene(helper);
		Probe player = owner(scene, "gridcontents");
		BlockPos cargo = new BlockPos(3, 1, 3);
		BlockPos beacon = cargo.east();
		BlockPos barrel = cargo.north();
		BlockPos medical = cargo.above();
		helper.setBlock(cargo.below(), Blocks.STONE);
		block(helper, cargo, ModBlocks.SMALL_CARGO_CONTAINER, player);
		block(helper, beacon, ModBlocks.BEACON, player);
		block(helper, medical, ModBlocks.SURVIVAL_KIT, player);
		helper.setBlock(barrel, Blocks.BARREL);
		GpsEntry.Key gps = GpsEntry.Key.world(scene.level.dimension(), helper.absolutePos(beacon));
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(GpsRegistry.get(scene.server).get(gps) != null, "balise au GPS"))
			.thenExecute(scene.guard(() -> {
				CargoContainerBlockEntity container = helper.getBlockEntity(cargo, CargoContainerBlockEntity.class);
				container.setItem(0, new ItemStack(ModItems.STEEL_PLATE, 40));
				((net.minecraft.world.Container) scene.level.getBlockEntity(helper.absolutePos(barrel))).setItem(0, new ItemStack(ModItems.STEEL_PLATE, 2));
				RespawnService.link(player, helper.getBlockEntity(medical, SEBlockEntity.class));
				Vec3 near = Vec3.atBottomCenterOf(helper.absolutePos(new BlockPos(6, 1, 3)));
				player.snapTo(near.x + 0.4, near.y, near.z);
				player.openMenu(container);
				helper.assertTrue(player.containerMenu != player.inventoryMenu, "cargo ouvert");
				String id = baseId(scene, player);
				Component described = command(scene, player, id, false);
				described(helper, described, "blocks", 3);
				described(helper, described, "items", 40);
				expect(helper, described, "kept", "tonneau annoncé");
				expect(helper, command(scene, player, id, true), "done", "base et contenu");
				helper.assertTrue(player.containerMenu == player.inventoryMenu, "écran fermé");
				for (BlockPos pos : List.of(cargo, beacon, medical)) {
					helper.assertBlockPresent(Blocks.AIR, pos);
					helper.assertTrue(scene.level.getBlockEntity(helper.absolutePos(pos)) == null, "plus de données en " + pos);
				}
				helper.assertBlockPresent(Blocks.STONE, cargo.below());
				helper.assertValueEqual(((net.minecraft.world.Container) scene.level.getBlockEntity(helper.absolutePos(barrel))).getItem(0).getCount(), 2,
					"contenu du tonneau");
				helper.assertTrue(GpsRegistry.get(scene.server).get(gps) == null, "balise effacée du GPS");
				helper.assertValueEqual(player.getInventory().countItem(ModItems.STEEL_PLATE), 0, "rien n'est rendu");
				RespawnService.prepareRespawn(player);
				helper.assertFalse(player.hasAttached(ModAttachments.RESPAWN_LINK), "lien de réapparition perdu");
			}))
			.thenExecuteAfter(SETTLE_TICKS, scene.last(() -> {
				nothingDropped(helper, "contenu");
				helper.assertTrue(GpsRegistry.get(scene.server).get(gps) == null, "balise toujours absente");
				helper.assertValueEqual(count(scene, player).total(), 0, "compte");
			}))
			.thenSucceed();
	}

	/**
	 * Batterie posée contre la maison d'un autre joueur (planches, briques, verre, trappe, tonneau plein) : la grille contient la maison,
	 * mais seule la batterie part. Rien d'autre ne change, et la maison ne compte plus pour personne.
	 */
	@GameTest(environment = LIMITS, maxTicks = 100)
	public void minecraftBuildingTouchingTheBaseIsKept(GameTestHelper helper) {
		Scene scene = new Scene(helper);
		Probe player = owner(scene, "gridguest");
		Probe neighbour = scene.player("gridhouse", false);
		BlockPos battery = new BlockPos(1, 1, 3);
		Map<BlockPos, BlockState> house = new LinkedHashMap<>();
		for (BlockPos pos : BlockPos.betweenClosed(2, 1, 2, 5, 3, 5)) {
			Block wall = pos.getY() == 1 ? Blocks.BRICKS : pos.getY() == 2 ? Blocks.OAK_PLANKS : Blocks.GLASS;
			house.put(pos.immutable(), wall.defaultBlockState());
		}
		BlockPos barrel = new BlockPos(3, 1, 3);
		house.put(barrel, Blocks.BARREL.defaultBlockState());
		house.put(new BlockPos(2, 4, 3), Blocks.OAK_TRAPDOOR.defaultBlockState());
		house.forEach(helper::setBlock);
		var chest = (net.minecraft.world.level.block.entity.BarrelBlockEntity) scene.level.getBlockEntity(helper.absolutePos(barrel));
		chest.setItem(4, new ItemStack(ModItems.STEEL_PLATE, 33));
		ContainerOwnership.setOwner(chest, BlockOwner.of(neighbour));
		block(helper, battery, ModBlocks.BATTERY, player);
		Runnable intact = () -> {
			house.forEach((pos, state) -> helper.assertValueEqual(helper.getBlockState(pos), state, "maison en " + pos.toShortString()));
			helper.assertTrue(scene.level.getBlockEntity(helper.absolutePos(barrel)) == chest && chest.getItem(4).getCount() == 33, "tonneau intact");
			helper.assertValueEqual(ContainerOwnership.owner(chest).id(), neighbour.getUUID(), "tonneau toujours au voisin");
		};
		helper.startSequence()
			.thenExecuteAfter(SETTLE_TICKS, scene.guard(() -> {
				String id = baseId(scene, player);
				StaticGridBases.Site site = StaticGridBases.siteAt(scene.level, helper.absolutePos(battery));
				helper.assertTrue(site != null && site.members().size() == house.size() + 1, "la maison est dans la grille");
				Component answer = command(scene, player, id, false);
				described(helper, answer, "blocks", 1);
				described(helper, answer, "items", 0);
				expect(helper, answer, "kept", "maison annoncée");
				expect(helper, command(scene, player, id, true), "done", "batterie seule");
				helper.assertBlockPresent(Blocks.AIR, battery);
				intact.run();
				helper.assertValueEqual(count(scene, player).total(), 0, "compte");
			}))
			.thenExecuteAfter(SETTLE_TICKS, scene.last(() -> {
				intact.run();
				nothingDropped(helper, "maison");
				helper.assertValueEqual(count(scene, player).total() + count(scene, neighbour).total(), 0, "la maison ne compte pas");
			}))
			.thenSucceed();
	}

	/** Four posé et rempli à bord depuis la dernière sauvegarde : compté comme le reste, avant la confirmation. */
	@GameTest(environment = LIMITS, maxTicks = 20)
	public void freshFurnaceAboardIsCounted(GameTestHelper helper) {
		Scene scene = new Scene(helper);
		scene.once(() -> {
			Probe player = owner(scene, "gridfurnace");
			ShipEntity ship = scene.assembled(player, 4, "vaisseau");
			BlockPos[] armor = new BlockPos[1];
			ship.getStorage().forEachBlock((x, y, z, state) -> {
				if (armor[0] == null || y > armor[0].getY()) {
					armor[0] = new BlockPos(x, y, z);
				}
			});
			BlockPos place = armor[0].above();
			ship.setBlockState(place, Blocks.FURNACE.defaultBlockState());
			helper.assertTrue(ship.blockEntityAt(place) instanceof net.minecraft.world.Container, "four à bord");
			((net.minecraft.world.Container) ship.blockEntityAt(place)).setItem(0, new ItemStack(ModItems.STEEL_PLATE, 7));
			String id = shipId(scene, player, ship);
			described(helper, command(scene, player, id, false), "items", 7);
			expect(helper, command(scene, player, id, true), "done", "vaisseau et four");
			helper.assertTrue(ship.isRemoved(), "vaisseau supprimé");
		});
	}

	/** Conteneur sans poseur connu, au sol ou dans une tête sans propriétaire : refusé tant qu'il n'est pas vide, puis il suit la grille. */
	@GameTest(environment = LIMITS, maxTicks = 200)
	public void contentsOfNobodyMustBeEmptiedFirst(GameTestHelper helper) {
		Scene scene = new Scene(helper);
		Probe player = owner(scene, "gridnobody");
		BlockPos battery = new BlockPos(6, 1, 6);
		BlockPos cargo = battery.north();
		block(helper, battery, ModBlocks.BATTERY, player);
		helper.setBlock(cargo, ModBlocks.SMALL_CARGO_CONTAINER);
		ShipEntity ship = owned(scene, JointTests.shipWithBase(helper, new BlockPos(1, 2, 1), ModBlocks.ROTOR, Direction.UP, 1), player);
		JointBaseBlockEntity rotor = JointTests.shipBase(helper, ship);
		helper.startSequence()
			.thenWaitUntil(() -> {
				ShipEntity linked = JointTests.head(helper, rotor);
				helper.assertTrue(linked != null && JointTests.clusterJoint(linked) != null, "groupe formé");
			})
			.thenExecuteAfter(SETTLE_TICKS, scene.last(() -> {
				CargoContainerBlockEntity container = helper.getBlockEntity(cargo, CargoContainerBlockEntity.class);
				helper.assertTrue(container.placer() == null, "cargo sans poseur");
				container.setItem(3, new ItemStack(ModItems.STEEL_PLATE, 1));
				String base = baseId(scene, player);
				refused(scene, player, base, "contents", "cargo plein sans poseur");
				helper.assertValueEqual(container.getItem(3).getCount(), 1, "contenu intact");
				container.setItem(3, ItemStack.EMPTY);
				delete(scene, player, base, "cargo vidé");
				helper.assertBlockPresent(Blocks.AIR, cargo);

				ShipEntity head = scene.keep(JointTests.requireHead(helper, rotor));
				head.setBlockState(BlockPos.ZERO.above(), ModBlocks.SMALL_CARGO_CONTAINER.defaultBlockState());
				head.setOwner(null, null);
				CargoContainerBlockEntity aboard = TopologyTests.hosted(helper, head, BlockPos.ZERO.above(), CargoContainerBlockEntity.class);
				aboard.setItem(0, new ItemStack(ModItems.STEEL_PLATE, 1));
				String id = shipId(scene, player, ship);
				refused(scene, player, id, "contents", "tête sans propriétaire, cargo plein");
				aboard.setItem(0, ItemStack.EMPTY);
				delete(scene, player, id, "tête vidée");
				helper.assertTrue(ship.isRemoved() && head.isRemoved(), "vaisseau et tête supprimés");
			}))
			.thenSucceed();
	}

	// --- Grilles déchargées ------------------------------------------------------------------------------------------

	/**
	 * Vaisseau, et grosse base à rotor avec sa tête, déchargés pour de vrai dans le Nether : la demande les charge et les décrit avec leurs
	 * vrais chiffres, sans aucun bouton avant ; de nouveau déchargés, la confirmation les recharge et les supprime en entier ; rechargés, il
	 * n'en reste rien, sauf le bloc de Minecraft qui touchait la base. Une seconde demande pendant la recherche est refusée, une autre
	 * recherche juste après une description aussi ; confirmer n'attend pas.
	 */
	@GameTest(environment = LIMITS, maxTicks = 2400)
	public void unloadedGridsAreFoundAndDeleted(GameTestHelper helper) {
		Scene scene = new Scene(helper);
		Probe player = owner(scene, "gridunloaded");
		ServerLevel nether = scene.server.getLevel(Level.NETHER);
		helper.assertTrue(nether != null, "Nether absent");
		// Chunks (608, 600) et (612, 600), à l'écart de ceux de BaseLimitGameTests.
		BlockPos rotor = new BlockPos(9736, 100, 9608);
		BlockPos hull = new BlockPos(9800, 100, 9608);
		List<ChunkPos> chunks = List.of(ChunkPos.containing(rotor), ChunkPos.containing(hull));
		List<BlockPos> slab = BlockPos.betweenClosedStream(rotor.offset(-2, -1, -2), rotor.offset(2, -1, 2)).map(BlockPos::immutable).toList();
		BlockPos planks = rotor.below(2);
		UUID[] ships = new UUID[2];
		String[] ids = new String[2];
		Component[] first = new Component[1];
		scene.onClose(() -> {
			for (ChunkPos chunk : chunks) {
				nether.setChunkForced(chunk.x(), chunk.z(), true);
			}
			for (BlockPos pos : BlockPos.betweenClosed(rotor.offset(-2, -2, -2), rotor.offset(2, 0, 2))) {
				nether.setBlock(pos, Blocks.AIR.defaultBlockState(), Block.UPDATE_ALL);
			}
			for (UUID ship : ships) {
				if (ship != null) {
					if (nether.getEntity(ship) instanceof ShipEntity left) {
						left.discard();
					}
					ShipRegistry.get(scene.server).remove(ship);
				}
			}
			for (ChunkPos chunk : chunks) {
				nether.setChunkForced(chunk.x(), chunk.z(), false);
			}
			for (BaseRegistry.Base base : List.copyOf(BaseRegistry.get(scene.server).ownedBy(player.getUUID()))) {
				BaseRegistry.get(scene.server).remove(base.id());
			}
		});
		GameTestSequence sequence = helper.startSequence()
			.thenWaitUntil(() -> {
				load(helper, nether, chunks);
				if (nether.getBlockEntity(rotor) == null) {
					for (BlockPos center : List.of(rotor, hull)) {
						for (BlockPos around : BlockPos.betweenClosed(center.offset(-3, -3, -3), center.offset(3, 3, 3))) {
							nether.setBlock(around, Blocks.AIR.defaultBlockState(), Block.UPDATE_ALL);
						}
					}
					nether.setBlock(planks, Blocks.OAK_PLANKS.defaultBlockState(), Block.UPDATE_ALL);
					for (BlockPos pos : slab) {
						nether.setBlock(pos, TopologyTests.armor(), Block.UPDATE_ALL);
					}
					nether.setBlock(rotor, JointTests.base(ModBlocks.ROTOR, Direction.UP), Block.UPDATE_ALL);
					((JointBaseBlockEntity) nether.getBlockEntity(rotor)).setAutoHead(false);
					nether.setBlock(rotor.east(), ModBlocks.SMALL_CARGO_CONTAINER.defaultBlockState(), Block.UPDATE_ALL);
					for (BlockPos pos : List.of(rotor, rotor.east())) {
						((SEBlockEntity) nether.getBlockEntity(pos)).setPlacer(player.getUUID(), player.getScoreboardName());
					}
					((CargoContainerBlockEntity) nether.getBlockEntity(rotor.east())).setItem(0, new ItemStack(ModItems.STEEL_PLATE, 7));
				}
				JointBaseBlockEntity base = (JointBaseBlockEntity) nether.getBlockEntity(rotor);
				helper.assertTrue(base.gridContext() != null && base.isFunctional() && nether.isPositionEntityTicking(rotor)
					&& nether.isPositionEntityTicking(hull), "grille du rotor");
			})
			.thenExecute(scene.guard(() -> {
				JointBaseBlockEntity base = (JointBaseBlockEntity) nether.getBlockEntity(rotor);
				helper.assertValueEqual(JointHeads.spawnFree(base, base.gridContext()), JointHeads.Result.SPAWNED, "tête");
				ships[0] = JointHeads.headShip(base);
				((ShipEntity) nether.getEntity(ships[0])).setBlockState(BlockPos.ZERO.above(), TopologyTests.armor());
				ShipEntity ship = ShipEntity.create(nether, DockingTests.blocks(BlockPos.ZERO, DockingTests.armor(), BlockPos.ZERO.above(),
					DockingTests.armor()), hull);
				ship.setAnchored(true);
				ship.setOwner(player.getUUID(), player.getScoreboardName());
				helper.assertTrue(nether.addFreshEntity(ship), "vaisseau du Nether");
				ships[1] = ship.getUUID();
				helper.assertValueEqual(count(scene, player).total(), 2, "une base et un vaisseau");
				ids[0] = baseId(scene, player);
				ids[1] = shipId(scene, player, ship);
			}))
			.thenExecuteAfter(5, scene.guard(() -> {
				for (ChunkPos chunk : chunks) {
					nether.setChunkForced(chunk.x(), chunk.z(), false);
				}
			}))
			.thenWaitUntil(() -> unloaded(helper, nether, chunks, ships));
		ask(sequence, scene, player, () -> ids[1], false);
		sequence
			.thenExecute(scene.guard(() -> {
				expect(helper, answer(player), "button", "vaisseau chargé, puis décrit");
				described(helper, answer(player), "blocks", 2);
				expect(helper, command(scene, player, ids[0], false), "wait", "une autre recherche juste après");
			}))
			.thenIdle(GridDeletion.COOLDOWN_TICKS)
			.thenWaitUntil(() -> first[0] = accepted(helper, command(scene, player, ids[0], false)))
			.thenExecute(scene.guard(() -> {
				expect(helper, first[0], "searching", "base déchargée, demande");
				helper.assertTrue(ShipLimitGameTests.find(first[0], KEY + "button") == null, "aucun bouton avant les chiffres");
				helper.assertValueEqual(count(scene, player).total(), 2, "déchargées, elles comptent");
				expect(helper, command(scene, player, ids[1], false), "busy", "une recherche à la fois");
				expect(helper, command(scene, player, ids[0], true), "busy", "rien à confirmer pendant la recherche");
				player.clearMessages();
			}))
			.thenWaitUntil(() -> answered(helper, player))
			.thenExecute(scene.guard(() -> {
				Component answer = answer(player);
				expect(helper, answer, "button", "base chargée, puis décrite");
				described(helper, answer, "blocks", slab.size() + 2 + 2);
				described(helper, answer, "heads", 1);
				described(helper, answer, "items", 7);
				expect(helper, answer, "kept", "planches annoncées");
			}))
			.thenWaitUntil(() -> unloaded(helper, nether, chunks, ships))
			.thenWaitUntil(() -> first[0] = accepted(helper, command(scene, player, ids[0], true)))
			.thenExecute(scene.guard(() -> expect(helper, first[0], "searching", "base de nouveau déchargée, confirmation")))
			.thenWaitUntil(() -> answered(helper, player))
			.thenExecute(scene.guard(() -> {
				expect(helper, answer(player), "done", "base déchargée");
				helper.assertValueEqual(count(scene, player).total(), 1, "la base ne compte plus, ni sa tête");
				helper.assertTrue(ShipRegistry.get(scene.server).get(ships[0]) == null, "tête retirée du registre");
			}));
		ask(sequence, scene, player, () -> ids[1], false);
		sequence.thenExecute(scene.guard(() -> expect(helper, answer(player), "button", "vaisseau décrit de nouveau, sans attente")));
		// Confirmé tout de suite : l'attente due à cette description ne compte pas.
		ask(sequence, scene, player, () -> ids[1], true);
		sequence
			.thenExecute(scene.guard(() -> {
				expect(helper, answer(player), "done", "vaisseau déchargé");
				helper.assertValueEqual(count(scene, player).total(), 0, "plus rien ne compte");
			}))
			.thenWaitUntil(() -> unloaded(helper, nether, chunks, ships))
			.thenWaitUntil(() -> load(helper, nether, chunks))
			.thenExecuteAfter(5, scene.last(() -> {
				helper.assertTrue(nether.getBlockState(rotor).isAir() && nether.getBlockState(rotor.east()).isAir()
					&& slab.stream().allMatch(pos -> nether.getBlockState(pos).isAir()), "base absente du disque");
				helper.assertTrue(nether.getBlockState(planks).is(Blocks.OAK_PLANKS), "planches toujours là");
				helper.assertTrue(nether.getEntity(ships[0]) == null && nether.getEntity(ships[1]) == null, "vaisseaux absents du disque");
				helper.assertValueEqual(nether.getEntitiesOfClass(ItemEntity.class, new AABB(rotor).inflate(6.0)).size(), 0, "objets au sol");
				helper.assertValueEqual(count(scene, player).total(), 0, "rechargés : rien ne compte");
			}))
			.thenSucceed();
	}

	private static void load(GameTestHelper helper, ServerLevel level, List<ChunkPos> chunks) {
		for (ChunkPos chunk : chunks) {
			level.setChunkForced(chunk.x(), chunk.z(), true);
			boolean ready = level.getChunkSource().getChunkNow(chunk.x(), chunk.z()) != null && level.areEntitiesLoaded(chunk.pack());
			if (!ready) {
				OrbitGameTests.letLoadersWork();
			}
			helper.assertTrue(ready, "chunk du Nether chargé");
		}
	}

	private static void unloaded(GameTestHelper helper, ServerLevel level, List<ChunkPos> chunks, UUID[] ships) {
		for (ChunkPos chunk : chunks) {
			boolean gone = level.getChunkSource().getChunkForLighting(chunk.x(), chunk.z()) == null && !level.areEntitiesLoaded(chunk.pack());
			if (!gone) {
				OrbitGameTests.letLoadersWork();
			}
			helper.assertTrue(gone, "chunk pas encore déchargé");
		}
		helper.assertTrue(level.getEntity(ships[0]) == null && level.getEntity(ships[1]) == null, "vaisseaux déchargés");
	}

	/** Dernière réponse de la commande reçue par le joueur, parmi ses autres messages (arrivées de joueurs…) ; null : aucune. */
	private static @Nullable Component answer(Probe player) {
		return player.messages.stream().filter(GridDeletionGameTests::isAnswer).reduce((first, second) -> second).orElse(null);
	}

	/** Réponse de la commande, telle quelle ou dans l'enveloppe d'un échec. */
	private static boolean isAnswer(Component message) {
		return message.getContents() instanceof TranslatableContents contents && contents.getKey().startsWith(KEY)
			|| message.getSiblings().stream().anyMatch(GridDeletionGameTests::isAnswer);
	}

	/** Dans une attente : la dernière réponse n'est plus l'annonce d'une recherche. */
	private static void answered(GameTestHelper helper, Probe player) {
		Component answer = answer(player);
		boolean ready = answer != null && ShipLimitGameTests.find(answer, KEY + "searching") == null;
		if (!ready) {
			OrbitGameTests.letLoadersWork();
		}
		helper.assertTrue(ready, "réponse de la recherche");
	}

	/**
	 * Grilles introuvables : une base notée dans un chunk jamais généré, un vaisseau noté là où il n'est plus. La recherche s'arrête, le
	 * dit sans proposer de bouton, n'oublie rien et ne génère pas le chunk ; il faut attendre avant de recommencer. Un joueur qui part
	 * abandonne la sienne.
	 */
	@GameTest(environment = LIMITS, maxTicks = 400)
	public void missingGridsAreNeverForgotten(GameTestHelper helper) {
		Scene scene = new Scene(helper);
		Probe player = owner(scene, "gridghost");
		Probe leaver = owner(scene, "gridleaver");
		ServerLevel nether = scene.server.getLevel(Level.NETHER);
		BlockPos far = new BlockPos(-29_000, 64, 28_000);
		ChunkPos chunk = ChunkPos.containing(far);
		BaseRegistry bases = BaseRegistry.get(scene.server);
		long base = bases.create(Level.NETHER, far, new LongOpenHashSet(new long[] {chunk.pack()}), Optional.of(player.getUUID()), 1, false);
		scene.onClose(() -> bases.remove(base));
		ShipEntity ghost = scene.unloaded(scene.level, player.getUUID(), player.getScoreboardName());
		ShipEntity left = scene.unloaded(scene.level, leaver.getUUID(), leaver.getScoreboardName());
		long[] started = new long[1];
		GameTestSequence sequence = helper.startSequence()
			.thenWaitUntil(() -> accepted(helper, command(scene, leaver, shipId(scene, leaver, left), false)))
			.thenExecute(scene.guard(() -> {
				helper.assertTrue(GridDeletion.isSearching(leaver), "recherche en cours");
				TestPlayers.disconnect(helper, leaver);
				helper.assertFalse(GridDeletion.isSearching(leaver), "parti : recherche abandonnée");
			}));
		ask(sequence, scene, player, () -> Long.toString(base), false);
		sequence
			.thenExecute(scene.guard(() -> {
				expect(helper, answer(player), "not_found", "base fantôme");
				helper.assertTrue(bases.get(base) != null, "base toujours notée");
				helper.assertTrue(nether.getChunkSource().getChunkForLighting(chunk.x(), chunk.z()) == null, "chunk pas généré");
				expect(helper, command(scene, player, Long.toString(base), true), "confirm_first", "jamais décrite, rien à confirmer");
				expect(helper, command(scene, player, Long.toString(base), false), "wait", "recommencer tout de suite");
			}))
			.thenIdle(GridDeletion.COOLDOWN_TICKS)
			.thenWaitUntil(() -> {
				accepted(helper, command(scene, player, shipId(scene, player, ghost), false));
				started[0] = scene.server.getTickCount();
			})
			.thenWaitUntil(() -> answered(helper, player))
			.thenExecute(scene.last(() -> {
				expect(helper, answer(player), "not_found", "vaisseau fantôme");
				long waited = scene.server.getTickCount() - started[0];
				helper.assertTrue(waited <= GridDeletion.WAIT_TICKS + 1, "recherche bornée : " + waited + " ticks");
				helper.assertTrue(ShipRegistry.get(scene.server).get(ghost.getUUID()) != null, "vaisseau toujours noté");
				helper.assertTrue(ShipRegistry.get(scene.server).get(left.getUUID()) != null, "vaisseau du partant toujours noté");
			}))
			.thenSucceed();
	}

	/** Deux recherches à la fois pour tout le serveur : la suivante attend, sans pénalité, et passe dès qu'une place se libère. */
	@GameTest(environment = LIMITS, maxTicks = 400)
	public void searchesAreLimitedForTheWholeServer(GameTestHelper helper) {
		Scene scene = new Scene(helper);
		List<Probe> players = new ArrayList<>();
		List<ShipEntity> ghosts = new ArrayList<>();
		for (int i = 0; i <= GridDeletion.MAX_SEARCHES; i++) {
			Probe player = owner(scene, "gridqueue" + i);
			players.add(player);
			ghosts.add(scene.unloaded(scene.level, player.getUUID(), player.getScoreboardName()));
		}
		Probe last = players.getLast();
		helper.startSequence()
			.thenWaitUntil(() -> {
				// Les places sont partagées avec les tests voisins : il les faut toutes au même tick, sinon elles sont rendues.
				for (int i = 0; i < GridDeletion.MAX_SEARCHES; i++) {
					Component answer = command(scene, players.get(i), shipId(scene, players.get(i), ghosts.get(i)), false);
					if (ShipLimitGameTests.find(answer, KEY + "searching") == null) {
						players.forEach(GridDeletion::cancel);
						accepted(helper, answer);
					}
				}
			})
			.thenExecute(scene.last(() -> {
				String id = shipId(scene, last, ghosts.getLast());
				expect(helper, command(scene, last, id, false), "crowded", "une recherche de trop");
				expect(helper, command(scene, last, id, false), "crowded", "redemandée aussitôt : pas d'attente imposée");
				helper.assertFalse(GridDeletion.isSearching(last), "aucune recherche");
				GridDeletion.cancel(players.getFirst());
				expect(helper, command(scene, last, id, false), "searching", "une place libérée");
				players.forEach(GridDeletion::cancel);
			}))
			.thenSucceed();
	}
}
