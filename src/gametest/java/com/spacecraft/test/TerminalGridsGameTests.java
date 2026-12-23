package com.spacecraft.test;

import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.content.item.ToolTarget;
import com.spacecraft.logic.Agent;
import com.spacecraft.logic.CommonFields;
import com.spacecraft.logic.ConstructResolver;
import com.spacecraft.logic.RateLimits;
import com.spacecraft.logic.TargetRights;
import com.spacecraft.logic.terminal.ConstructView;
import com.spacecraft.logic.terminal.GridSlots;
import com.spacecraft.logic.terminal.GridTerminalMenu;
import com.spacecraft.logic.terminal.TerminalEntry;
import com.spacecraft.logic.terminal.TerminalHeader;
import com.spacecraft.logic.terminal.TerminalService;
import com.spacecraft.network.payload.TerminalEditPayload;
import com.spacecraft.network.payload.TerminalGroupsPayload;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.dock.DockingService;
import com.spacecraft.ship.storage.ShipBlockStorage;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.GameType;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3d;

/**
 * Couleurs des grilles au terminal (2026-10-22) : une base du monde (batterie entre deux connecteurs) et deux vaisseaux
 * amarrés, l'un nommé, l'autre non. Chaque entrée porte sa grille (membre de l'en-tête, libellé), la grille de l'ancre a
 * l'emplacement 0 (blanc), les autres des emplacements distincts, stables d'un instantané à l'autre, retrouvés après un
 * déverrouillage puis un nouveau verrouillage ; ouvert depuis un vaisseau, c'est lui qui est blanc. Protection active : les
 * blocs d'un vaisseau amarré d'autrui ne sont toujours pas listés.
 *
 * <p>Lot de groupes (2026-12-21, {@code TerminalService#onGroups}) sur la même scène : un groupe posé en un paquet sur des blocs
 * de la base et des deux vaisseaux (nom filtré, bloc inconnu compté, index des groupes à jour, rejeu sans effet, retrait,
 * identifiant en double, nom vide refusé) ; un jeton de débit pour tout le lot ; bloc déjà dans huit groupes et bloc d'un
 * vaisseau d'autrui passés sans arrêter le lot.
 */
public class TerminalGridsGameTests {
	private static final String NO_GRAVITY = TopologyTests.NO_GRAVITY;
	private static final String PROTECTION = TopologyTests.PROTECTION;
	/** Base : batterie, connecteur vers l'est (vaisseau A), connecteur vers l'ouest (vaisseau B). */
	private static final BlockPos BATTERY = new BlockPos(4, 2, 3);
	private static final BlockPos PORT_A = new BlockPos(5, 2, 3);
	private static final BlockPos PORT_B = new BlockPos(3, 2, 3);
	/** Vaisseau A : connecteur vers l'ouest (0,0,0), batterie (1,0,0). Vaisseau B : batterie (0,0,0), connecteur vers l'est (1,0,0). */
	private static final BlockPos CONNECTOR_A = BlockPos.ZERO;
	private static final BlockPos BATTERY_A = new BlockPos(1, 0, 0);
	private static final BlockPos BATTERY_B = BlockPos.ZERO;
	private static final BlockPos CONNECTOR_B = new BlockPos(1, 0, 0);

	private record Scene(BatteryBlockEntity base, ShipEntity a, ShipEntity b) {
	}

	/**
	 * Base et deux vaisseaux prêts à s'amarrer (à un quart de bloc de leur port) : 7,5 blocs de x = 0,75 à 8,25, dans la zone large
	 * ({@link TopologyTests#WIDE}) ; dans celle de 8, A entrait dans le mur de barrières x = 8.
	 */
	private static Scene scene(GameTestHelper helper) {
		helper.setBlock(BATTERY, ModBlocks.BATTERY);
		helper.setBlock(PORT_A, DockingTests.connector(Direction.EAST));
		helper.setBlock(PORT_B, DockingTests.connector(Direction.WEST));
		ShipBlockStorage storageA = DockingTests.blocks(CONNECTOR_A, DockingTests.connector(Direction.WEST), BATTERY_A,
			ModBlocks.BATTERY.defaultBlockState());
		ShipBlockStorage storageB = DockingTests.blocks(BATTERY_B, ModBlocks.BATTERY.defaultBlockState(), CONNECTOR_B,
			DockingTests.connector(Direction.EAST));
		ShipEntity a = DockingTests.spawn(helper, storageA, PORT_A.east());
		ShipEntity b = DockingTests.spawn(helper, storageB, PORT_B.west(2));
		a.setPose(new Vector3d(a.getTransform().position()).add(0.25, 0.0, 0.0), a.getTransform().rotation());
		b.setPose(new Vector3d(b.getTransform().position()).add(-0.25, 0.0, 0.0), b.getTransform().rotation());
		a.setCustomName(Component.literal("Navette"));
		return new Scene(helper.getBlockEntity(BATTERY, BatteryBlockEntity.class), a, b);
	}

	private static void lock(GameTestHelper helper, Scene scene, boolean shipA, boolean shipB) {
		DockingService docking = DockingTests.docking(helper);
		if (shipA) {
			helper.assertValueEqual(docking.lockForTests(null, helper.absolutePos(PORT_A), scene.a(), CONNECTOR_A), DockingService.LockResult.LOCKED,
				"verrouillage de A");
		}
		if (shipB) {
			helper.assertValueEqual(docking.lockForTests(null, helper.absolutePos(PORT_B), scene.b(), CONNECTOR_B), DockingService.LockResult.LOCKED,
				"verrouillage de B");
		}
	}

	/** Membre de l'en-tête de la grille de ce bloc, d'après les entrées (−1 : non listé). */
	private static int memberOf(ConstructView.Snapshot snapshot, SEBlockEntity blockEntity) {
		return snapshot.entries().stream().filter(entry -> entry.blockId() == blockEntity.blockId()).mapToInt(TerminalEntry::member).findFirst()
			.orElse(-1);
	}

	private static String shortUuid(ShipEntity ship) {
		return ship.getUUID().toString().substring(0, 4);
	}

	private static String uniqueName(String prefix) {
		return prefix + "-" + UUID.randomUUID().toString().substring(0, 6);
	}

	/** Ouvre le terminal de {@code player} sur la batterie de la base (débits remis à zéro) ; rend le numéro du menu. */
	private static int openTerminal(GameTestHelper helper, ServerPlayer player) {
		BlockPos at = helper.absolutePos(BATTERY);
		RateLimits.forget(player);
		helper.assertTrue(TerminalService.open(player, new ToolTarget.World(at, Direction.UP, Vec3.atCenterOf(at))), "terminal ouvert sur la base");
		helper.assertTrue(player.containerMenu instanceof GridTerminalMenu, "menu du terminal");
		return player.containerMenu.containerId;
	}

	/** Lot de groupes reçu de {@code player} (paquet simulé) : {@code group} ajouté aux blocs {@code blockIds}, ou retiré d'eux. */
	private static TerminalService.BatchResult batch(ServerPlayer player, int containerId, boolean add, String group, long... blockIds) {
		List<Long> ids = new ArrayList<>(blockIds.length);
		for (long blockId : blockIds) {
			ids.add(blockId);
		}
		return TerminalService.onGroups(player, new TerminalGroupsPayload(containerId, ids, add, group));
	}

	/** Blocs du groupe dans la construction de la base, d'après les index des grilles (monde et vaisseaux amarrés). */
	private static int indexed(Scene scene, String group) {
		return ConstructResolver.resolve(scene.base().gridContext()).group(group).size();
	}

	@GameTest(environment = NO_GRAVITY, structure = TopologyTests.WIDE, maxTicks = 120)
	public void dockedGridsCarryIdentityAndStableSlots(GameTestHelper helper) {
		Scene scene = scene(helper);
		BatteryBlockEntity batteryA = TopologyTests.hosted(helper, scene.a(), BATTERY_A, BatteryBlockEntity.class);
		BatteryBlockEntity batteryB = TopologyTests.hosted(helper, scene.b(), BATTERY_B, BatteryBlockEntity.class);
		GridSlots slots = new GridSlots();
		int[] before = new int[2];
		ServerPlayer player = ConstructionTests.player(helper, GameType.CREATIVE, new BlockPos(4, 4, 1), "term-grids");
		helper.startSequence()
			.thenExecuteAfter(5, () -> {
				lock(helper, scene, true, true);
				// Depuis la base : elle est blanche (emplacement 0), libellé « W#… » ; chaque vaisseau a son membre et son libellé.
				ConstructView.Snapshot snapshot = ConstructView.snapshot(scene.base().gridContext(), null, null, slots);
				TerminalHeader header = snapshot.header();
				helper.assertValueEqual(header.members().size(), 3, "construction : base et deux vaisseaux " + header.members());
				helper.assertValueEqual(header.slot(0), GridSlots.ROOT, "grille de l'ancre en premier, blanche");
				helper.assertTrue(header.members().getFirst().matches("W#[0-9a-f]{4}"), "base sans nom : identifiant court " + header.members());
				int memberBase = memberOf(snapshot, scene.base());
				int memberA = memberOf(snapshot, batteryA);
				int memberB = memberOf(snapshot, batteryB);
				helper.assertValueEqual(memberBase, 0, "batterie de la base : membre de l'ancre");
				helper.assertValueEqual(header.members().get(memberA), "S:Navette", "batterie de A : grille de A");
				helper.assertValueEqual(header.members().get(memberB), "S#" + shortUuid(scene.b()), "batterie de B : grille de B (sans nom)");
				before[0] = header.slot(memberA);
				before[1] = header.slot(memberB);
				helper.assertValueEqual(Set.of(before[0], before[1]), Set.of(1, 2), "deux couleurs distinctes après le blanc");
				for (TerminalEntry entry : snapshot.entries()) {
					helper.assertTrue(entry.member() >= 0 && entry.member() < header.members().size(), "entrée rattachée à une grille : " + entry);
				}
				// Instantané suivant : rien ne bouge.
				helper.assertValueEqual(ConstructView.snapshot(scene.base().gridContext(), null, null, slots).header(), header, "en-tête stable");
				// Depuis le vaisseau A : il devient blanc, la base prend la première couleur, B la suivante.
				ConstructView.Snapshot fromA = ConstructView.snapshot(scene.a().gridContext(), null, null);
				helper.assertValueEqual(fromA.header().members().getFirst(), "S:Navette", "A en premier");
				helper.assertValueEqual(fromA.header().slot(memberOf(fromA, batteryA)), GridSlots.ROOT, "A blanc depuis son terminal");
				helper.assertValueEqual(fromA.header().slot(memberOf(fromA, scene.base())), 1, "base : première couleur");
				helper.assertValueEqual(fromA.header().slot(memberOf(fromA, batteryB)), 2, "B : couleur suivante");
				// A se déverrouille (clic sur son connecteur).
				DockingTests.docking(helper).requestToggle(scene.a().gridContext(), CONNECTOR_A, player);
			})
			.thenWaitUntil(() -> helper.assertTrue(!scene.a().dock().hasLinks(), "A pas encore déverrouillé"))
			.thenExecute(() -> {
				ConstructView.Snapshot snapshot = ConstructView.snapshot(scene.base().gridContext(), null, null, slots);
				helper.assertValueEqual(snapshot.header().members().size(), 2, "A parti : base et B");
				helper.assertValueEqual(memberOf(snapshot, batteryA), -1, "blocs de A plus listés");
				helper.assertValueEqual(snapshot.header().slot(memberOf(snapshot, batteryB)), before[1], "B garde sa couleur");
				lock(helper, scene, true, false);
				ConstructView.Snapshot again = ConstructView.snapshot(scene.base().gridContext(), null, null, slots);
				helper.assertValueEqual(again.header().slot(memberOf(again, batteryA)), before[0], "A revenu : sa couleur d'avant");
				helper.assertValueEqual(again.header().slot(memberOf(again, batteryB)), before[1], "B : inchangée");
				helper.assertValueEqual(slots.nextSlot(), 3, "aucun emplacement redonné ni ajouté");
				ConstructionTests.remove(helper, player);
				scene.a().discard();
				scene.b().discard();
			})
			.thenSucceed();
	}

	/**
	 * Protection active : base et vaisseau A au joueur, vaisseau B à un autre. Le terminal du joueur liste la base et A (blanc,
	 * une couleur), aucun bloc de B ; B reste membre de la construction (et prend sa couleur) mais n'a aucune ligne.
	 */
	@GameTest(environment = PROTECTION, structure = TopologyTests.WIDE, maxTicks = 100)
	public void foreignDockedShipStaysHidden(GameTestHelper helper) {
		Scene scene = scene(helper);
		ServerPlayer owner = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(4, 4, 1), "term-owner-" + UUID.randomUUID().toString()
			.substring(0, 6));
		ServerPlayer stranger = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(4, 4, 5), "term-other-" + UUID.randomUUID().toString()
			.substring(0, 6));
		BatteryBlockEntity batteryA = TopologyTests.hosted(helper, scene.a(), BATTERY_A, BatteryBlockEntity.class);
		BatteryBlockEntity batteryB = TopologyTests.hosted(helper, scene.b(), BATTERY_B, BatteryBlockEntity.class);
		helper.startSequence()
			.thenExecuteAfter(5, () -> {
				for (BlockPos pos : List.of(BATTERY, PORT_A, PORT_B)) {
					helper.getBlockEntity(pos, SEBlockEntity.class).setPlacer(owner.getUUID());
				}
				scene.a().setOwner(owner.getUUID(), owner.getScoreboardName());
				scene.b().setOwner(stranger.getUUID(), stranger.getScoreboardName());
				lock(helper, scene, true, true);
				ConstructView.Snapshot snapshot = ConstructView.snapshot(scene.base().gridContext(), null,
					new TargetRights(new Agent.PlayerAgent(owner), helper.getLevel()), new GridSlots());
				TerminalHeader header = snapshot.header();
				helper.assertValueEqual(header.members().size(), 3, "B reste membre de la construction");
				helper.assertValueEqual(memberOf(snapshot, scene.base()), 0, "base listée, blanche");
				helper.assertTrue(memberOf(snapshot, batteryA) > 0 && header.slot(memberOf(snapshot, batteryA)) > GridSlots.ROOT,
					"A listé, en couleur");
				helper.assertValueEqual(memberOf(snapshot, batteryB), -1, "aucun bloc de B");
				int memberB = header.members().indexOf("S#" + shortUuid(scene.b()));
				helper.assertTrue(memberB > 0, "B dans l'en-tête : " + header.members());
				helper.assertTrue(snapshot.entries().stream().noneMatch(entry -> entry.member() == memberB), "aucune ligne de la grille de B");
				ConstructionTests.remove(helper, owner);
				ConstructionTests.remove(helper, stranger);
				scene.a().discard();
				scene.b().discard();
			})
			.thenSucceed();
	}

	/**
	 * Lot de groupes sur trois grilles : un paquet pose « Foreuses » sur la batterie de la base et sur celle de chaque vaisseau
	 * amarré (nom filtré comme à la saisie, identifiant inconnu compté à part), et les index des groupes de chaque grille suivent ;
	 * le même lot rejoué ne change rien ; un lot « retirer » l'ôte des deux vaisseaux ; un identifiant en double dans un lot
	 * change son bloc une fois, puis le compte inchangé ; un nom vide après filtrage, ou aucun bloc, est refusé. Les index sont
	 * oubliés une fois par grille après chaque lot ({@code GridIndexes#invalidateGridsOf}) : les comptes par l'index le prouvent.
	 */
	@GameTest(environment = NO_GRAVITY, structure = TopologyTests.WIDE, maxTicks = 100)
	public void batchGroupsAcrossDockedGrids(GameTestHelper helper) {
		Scene scene = scene(helper);
		BatteryBlockEntity batteryA = TopologyTests.hosted(helper, scene.a(), BATTERY_A, BatteryBlockEntity.class);
		BatteryBlockEntity batteryB = TopologyTests.hosted(helper, scene.b(), BATTERY_B, BatteryBlockEntity.class);
		ServerPlayer player = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(4, 4, 1), uniqueName("lot-grids"));
		helper.startSequence()
			.thenExecuteAfter(5, () -> {
				lock(helper, scene, true, true);
				int id = openTerminal(helper, player);
				long base = scene.base().blockId();
				long a = batteryA.blockId();
				long b = batteryB.blockId();
				// Index des trois grilles construits avant le lot : c'est leur mise à jour qui est vérifiée ensuite.
				helper.assertValueEqual(indexed(scene, "Foreuses"), 0, "aucun bloc dans le groupe au départ");
				TerminalService.BatchResult added = batch(player, id, true, "  Fo§reuses ", base, a, b, 0x5EEDL);
				helper.assertValueEqual(added.outcome(), TerminalService.Outcome.CHANGED, "lot « ajouter »");
				helper.assertValueEqual(added.changed(), 3, "trois blocs changés : " + added);
				helper.assertValueEqual(added.missing(), 1, "bloc hors de la construction compté : " + added);
				helper.assertTrue(added.unchanged() == 0 && added.denied() == 0 && added.refused() == 0, "rien d'autre : " + added);
				for (SEBlockEntity blockEntity : List.of(scene.base(), batteryA, batteryB)) {
					helper.assertValueEqual(blockEntity.groups(), List.of("Foreuses"), "groupe posé, nom filtré");
				}
				helper.assertValueEqual(indexed(scene, "Foreuses"), 3, "index des groupes à jour (monde et vaisseaux)");
				TerminalService.BatchResult replayed = batch(player, id, true, "  Fo§reuses ", base, a, b, 0x5EEDL);
				helper.assertValueEqual(replayed.outcome(), TerminalService.Outcome.UNCHANGED, "même lot rejoué");
				helper.assertTrue(replayed.changed() == 0 && replayed.unchanged() == 3 && replayed.missing() == 1, "rejeu sans effet : " + replayed);
				TerminalService.BatchResult removed = batch(player, id, false, "Foreuses", a, b);
				helper.assertValueEqual(removed.outcome(), TerminalService.Outcome.CHANGED, "lot « retirer »");
				helper.assertValueEqual(removed.changed(), 2, "retiré des deux vaisseaux : " + removed);
				helper.assertTrue(batteryA.groups().isEmpty() && batteryB.groups().isEmpty() && scene.base().inGroup("Foreuses"),
					"retiré de A et de B, gardé sur la base");
				helper.assertValueEqual(indexed(scene, "Foreuses"), 1, "index des groupes à jour après le retrait");
				// Identifiant en double dans un lot : le bloc change une fois, sa seconde occurrence le trouve déjà changé.
				TerminalService.BatchResult doubled = batch(player, id, true, "Foreuses", a, a);
				helper.assertValueEqual(doubled.outcome(), TerminalService.Outcome.CHANGED, "lot « ajouter » avec un identifiant en double");
				helper.assertTrue(doubled.changed() == 1 && doubled.unchanged() == 1, "changé une fois, puis inchangé : " + doubled);
				helper.assertTrue(doubled.missing() == 0 && doubled.denied() == 0 && doubled.refused() == 0, "rien d'autre : " + doubled);
				helper.assertValueEqual(batteryA.groups(), List.of("Foreuses"), "groupe posé une seule fois");
				helper.assertValueEqual(indexed(scene, "Foreuses"), 2, "index des groupes à jour après le lot en double");
				TerminalService.BatchResult undone = batch(player, id, false, "Foreuses", a, a);
				helper.assertValueEqual(undone.outcome(), TerminalService.Outcome.CHANGED, "lot « retirer » avec un identifiant en double");
				helper.assertTrue(undone.changed() == 1 && undone.unchanged() == 1, "retiré une fois, puis inchangé : " + undone);
				helper.assertTrue(batteryA.groups().isEmpty(), "groupe retiré de A");
				helper.assertValueEqual(indexed(scene, "Foreuses"), 1, "index des groupes à jour après le retrait en double");
				TerminalService.BatchResult unnamed = batch(player, id, true, "§", base, a, b);
				helper.assertValueEqual(unnamed.outcome(), TerminalService.Outcome.REFUSED, "nom vide après filtrage");
				helper.assertValueEqual(batch(player, id, true, "Foreuses").outcome(), TerminalService.Outcome.REFUSED, "aucun bloc");
				helper.assertTrue(batteryA.groups().isEmpty() && scene.base().groups().equals(List.of("Foreuses")), "lots refusés : rien de posé");
				player.closeContainer();
				ConstructionTests.remove(helper, player);
				scene.a().discard();
				scene.b().discard();
			})
			.thenSucceed();
	}

	/**
	 * Débit : un lot prend un seul jeton du débit des modifications, quel que soit son nombre de blocs. Un lot pour un autre
	 * numéro de menu est écarté sans rien consommer ; après un lot de trois blocs, neuf modifications simples passent encore
	 * dans la même seconde, la dixième non, et le lot suivant non plus (aucun groupe posé).
	 */
	@GameTest(environment = NO_GRAVITY, structure = TopologyTests.WIDE, maxTicks = 100)
	public void batchCostsOneRateToken(GameTestHelper helper) {
		Scene scene = scene(helper);
		BatteryBlockEntity batteryA = TopologyTests.hosted(helper, scene.a(), BATTERY_A, BatteryBlockEntity.class);
		BatteryBlockEntity batteryB = TopologyTests.hosted(helper, scene.b(), BATTERY_B, BatteryBlockEntity.class);
		ServerPlayer player = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(4, 4, 1), uniqueName("lot-debit"));
		helper.startSequence()
			.thenExecuteAfter(5, () -> {
				lock(helper, scene, true, true);
				int id = openTerminal(helper, player);
				long base = scene.base().blockId();
				long a = batteryA.blockId();
				long b = batteryB.blockId();
				helper.assertValueEqual(batch(player, id + 1, true, "Lot", base, a, b).outcome(), TerminalService.Outcome.NO_MENU, "autre menu");
				helper.assertTrue(scene.base().groups().isEmpty() && batteryA.groups().isEmpty() && batteryB.groups().isEmpty(), "autre menu : rien de posé");
				TerminalService.BatchResult first = batch(player, id, true, "Lot", base, a, b);
				helper.assertTrue(first.outcome() == TerminalService.Outcome.CHANGED && first.changed() == 3, "lot de trois blocs : " + first);
				// Même tick, donc même seconde de débit : le lot a pris un jeton sur dix, il en reste neuf.
				TerminalEditPayload toggle = new TerminalEditPayload(id, base, TerminalEditPayload.TOGGLE, "");
				for (int i = 1; i <= 9; i++) {
					helper.assertValueEqual(TerminalService.onEdit(player, toggle), TerminalService.Outcome.CHANGED, "modification simple " + i + " acceptée");
				}
				helper.assertValueEqual(TerminalService.onEdit(player, toggle), TerminalService.Outcome.RATE_LIMITED, "dixième modification simple : débit épuisé");
				TerminalService.BatchResult late = batch(player, id, true, "Tard", base, a, b);
				helper.assertValueEqual(late.outcome(), TerminalService.Outcome.RATE_LIMITED, "lot suivant : débit épuisé");
				helper.assertValueEqual(late.changed(), 0, "lot refusé : aucun bloc changé");
				for (SEBlockEntity blockEntity : List.of(scene.base(), batteryA, batteryB)) {
					helper.assertValueEqual(blockEntity.groups(), List.of("Lot"), "aucun groupe posé par le lot refusé");
				}
				player.closeContainer();
				ConstructionTests.remove(helper, player);
				scene.a().discard();
				scene.b().discard();
			})
			.thenSucceed();
	}

	/**
	 * Protection active, base et vaisseau A au joueur, vaisseau B à un autre (comme {@link #foreignDockedShipStaysHidden}). La
	 * batterie de A est déjà dans le nombre maximal de groupes. Le lot « ajouter Mine » sur les trois batteries pose le groupe sur
	 * celle de la base seulement : A est refusé (liste pleine), B interdit (vaisseau d'autrui), sans arrêter le lot.
	 */
	@GameTest(environment = PROTECTION, structure = TopologyTests.WIDE, maxTicks = 100)
	public void batchSkipsFullAndForeignBlocks(GameTestHelper helper) {
		Scene scene = scene(helper);
		ServerPlayer owner = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(4, 4, 1), uniqueName("lot-owner"));
		ServerPlayer stranger = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(4, 4, 5), uniqueName("lot-other"));
		BatteryBlockEntity batteryA = TopologyTests.hosted(helper, scene.a(), BATTERY_A, BatteryBlockEntity.class);
		BatteryBlockEntity batteryB = TopologyTests.hosted(helper, scene.b(), BATTERY_B, BatteryBlockEntity.class);
		helper.startSequence()
			.thenExecuteAfter(5, () -> {
				for (BlockPos pos : List.of(BATTERY, PORT_A, PORT_B)) {
					helper.getBlockEntity(pos, SEBlockEntity.class).setPlacer(owner.getUUID());
				}
				scene.a().setOwner(owner.getUUID(), owner.getScoreboardName());
				scene.b().setOwner(stranger.getUUID(), stranger.getScoreboardName());
				lock(helper, scene, true, true);
				List<String> full = new ArrayList<>();
				for (int i = 1; i <= CommonFields.MAX_GROUPS; i++) {
					full.add("G" + i);
					helper.assertTrue(batteryA.addGroup("G" + i), "groupe " + i + " de la batterie de A");
				}
				int id = openTerminal(helper, owner);
				TerminalService.BatchResult result = batch(owner, id, true, "Mine", scene.base().blockId(), batteryA.blockId(), batteryB.blockId());
				helper.assertValueEqual(result.outcome(), TerminalService.Outcome.CHANGED, "lot appliqué aux blocs permis");
				helper.assertValueEqual(result.changed(), 1, "batterie de la base : " + result);
				helper.assertValueEqual(result.refused(), 1, "batterie de A, liste de groupes pleine : " + result);
				helper.assertValueEqual(result.denied(), 1, "batterie de B, vaisseau d'autrui : " + result);
				helper.assertTrue(result.unchanged() == 0 && result.missing() == 0, "rien d'autre : " + result);
				helper.assertValueEqual(scene.base().groups(), List.of("Mine"), "groupe posé sur la base");
				helper.assertTrue(batteryB.groups().isEmpty(), "B sans groupe : " + batteryB.groups());
				helper.assertValueEqual(batteryA.groups(), full, "A garde ses " + CommonFields.MAX_GROUPS + " groupes");
				helper.assertValueEqual(indexed(scene, "Mine"), 1, "index : la base seule");
				owner.closeContainer();
				ConstructionTests.remove(helper, owner);
				ConstructionTests.remove(helper, stranger);
				scene.a().discard();
				scene.b().discard();
			})
			.thenSucceed();
	}
}
