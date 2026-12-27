package com.spacecraft.test;

import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.block.multicell.AutoOrientation;
import com.spacecraft.core.definition.LargeBlockDefinitions;
import com.spacecraft.grid.construction.PlayerComponentSource;
import com.spacecraft.network.ShipServerHandlers;
import com.spacecraft.network.payload.PilotInputPayload;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipSettings;
import com.spacecraft.ship.control.PilotInput;
import com.spacecraft.ship.dock.DockLink;
import com.spacecraft.ship.physics.BlockMass;
import com.spacecraft.ship.storage.ShipBlockStorage;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.gametest.framework.GameTestSequence;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import org.joml.Vector3d;

/**
 * Train d'atterrissage à sa vraie taille (BLOCS_GRANDE_TAILLE_DESIGN, lot 5) : trois cases de patin, un seul verrou, posé sur n'importe
 * laquelle ; garage au sol comme l'ancien. La tenue à l'arrachement est dans {@link GrabTowGameTests}, les scénarios de verrouillage
 * partagés avec l'ancien dans {@link DockingGameTests}.
 */
public class SizedGearGameTests {
	private static final String NO_GRAVITY = TopologyTests.NO_GRAVITY;
	private static final String WIDE = TopologyTests.WIDE;

	/** Écrit un train de patin central {@code pad}, tourné vers le bas : les deux autres patins au nord et au sud, ses cases arrière au-dessus. */
	private static void put(ShipBlockStorage storage, BlockPos pad) {
		Footprints.put(storage, ModBlocks.LANDING_GEAR_1X3X2, pad, AutoOrientation.of(Direction.DOWN, Direction.NORTH));
	}

	private static ShipBlockStorage gear() {
		ShipBlockStorage storage = new ShipBlockStorage();
		put(storage, BlockPos.ZERO);
		return storage;
	}

	// --- Verrou -----------------------------------------------------------------------------------------------------

	/** Posé sur le pont d'un autre vaisseau par ses trois patins : un seul lien, emporté à 20 m/s, libéré par son pilote. */
	@GameTest(environment = NO_GRAVITY, skyAccess = true, maxTicks = 120)
	public void sizedGearLocksOnShipDeck(GameTestHelper helper) {
		DockingGameTests.gearOnDeck(helper, gear(), new BlockPos(0, 2, 0));
	}

	/** Libéré par la touche P sur un porteur plus lourd : il ne se reverrouille pas, bien que ses trois patins touchent encore. */
	@GameTest(environment = NO_GRAVITY, skyAccess = true, maxTicks = 120)
	public void sizedGearUnlockedByKeyStaysFree(GameTestHelper helper) {
		DockingGameTests.gearUnlockedByKeyStaysFree(helper, gear(), new BlockPos(0, 2, 0), DockingGameTests.deck(5), new BlockPos(1, 1, 1), false, false,
			"sized-gear-key");
	}

	/**
	 * Un train dont une seule case de patin touche (l'une ou l'autre extrême, ou le centre), et un dont les deux extrêmes touchent deux
	 * vaisseaux : toujours un seul lien, à la case principale, vers le bloc touché ; dix ticks plus tard, toujours un seul.
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 120)
	public void oneLinkWhicheverPadTouches(GameTestHelper helper) {
		List<ShipEntity> ships = new ArrayList<>();
		TestCleanups.always(helper, () -> ships.forEach(ShipEntity::discard));
		List<ShipEntity> gears = new ArrayList<>();
		List<List<ShipEntity>> decks = new ArrayList<>();
		int x = 1;
		for (int[] touched : new int[][] {{-1}, {0}, {1}, {-1, 1}}) {
			BlockPos pad = new BlockPos(x, 3, 6);
			List<ShipEntity> under = new ArrayList<>();
			for (int z : touched) {
				ShipBlockStorage deck = new ShipBlockStorage();
				TopologyTests.box(deck, BlockPos.ZERO, new BlockPos(1, 0, 0), ModBlocks.HEAVY_ARMOR_BLOCK.defaultBlockState());
				under.add(TopologyTests.spawn(helper, deck, pad.offset(0, -1, z)));
			}
			ShipEntity ship = TopologyTests.spawn(helper, gear(), pad);
			ship.wakeUp();
			ships.add(ship);
			ships.addAll(under);
			gears.add(ship);
			decks.add(under);
			x += 4;
		}
		Runnable oneLinkEach = () -> {
			for (int i = 0; i < gears.size(); i++) {
				List<DockLink> links = List.copyOf(gears.get(i).dock().links());
				helper.assertValueEqual(links.size(), 1, "liens du train " + i);
				DockLink link = links.getFirst();
				helper.assertTrue(link.kind() == DockLink.Kind.GEAR && link.selfPos().equals(BlockPos.ZERO) && link.side() == DockLink.GearSide.PAD,
					"train " + i + " : " + link);
				helper.assertValueEqual(link.otherPos(), BlockPos.ZERO, "bloc touché par le train " + i);
				helper.assertValueEqual(decks.get(i).stream().mapToInt(deck -> deck.dock().links().size()).sum(), 1, "liens sous le train " + i);
			}
		};
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(gears.stream().allMatch(gear -> gear.dock().hasLinks()), "trains pas encore tous verrouillés"))
			.thenExecute(oneLinkEach)
			.thenExecuteAfter(10, oneLinkEach)
			.thenSucceed();
	}

	/**
	 * À cheval sur le vaisseau d'un étranger et sur un vaisseau de son propriétaire, protection active : le train se verrouille au second,
	 * quel que soit le patin qui touche l'étranger. À cheval sur deux vaisseaux du propriétaire : un seul lien ; la touche P le libère, et il
	 * ne saisit pas l'autre ; la touche P encore, un seul lien de nouveau.
	 */
	@GameTest(environment = "spacecraft-test:ship_protection", structure = WIDE, skyAccess = true, maxTicks = 200)
	public void straddlingGearLocksOnTheShipThatAcceptsIt(GameTestHelper helper) {
		UUID owner = UUID.randomUUID();
		UUID stranger = UUID.randomUUID();
		List<ShipEntity> ships = new ArrayList<>();
		List<ShipEntity> gears = new ArrayList<>();
		List<List<ShipEntity>> decks = new ArrayList<>();
		BlockPos seat = new BlockPos(0, 2, 0);
		int x = 2;
		for (UUID[] under : new UUID[][] {{stranger, owner}, {owner, stranger}, {owner, owner}}) {
			BlockPos pad = new BlockPos(x, 3, 6);
			List<ShipEntity> pair = new ArrayList<>();
			for (int side = 0; side < 2; side++) {
				ShipBlockStorage deck = new ShipBlockStorage();
				TopologyTests.box(deck, BlockPos.ZERO, new BlockPos(1, 0, 0), ModBlocks.HEAVY_ARMOR_BLOCK.defaultBlockState());
				ShipEntity ship = TopologyTests.spawn(helper, deck, pad.offset(0, -1, 2 * side - 1));
				ship.setOwner(under[side], under[side].equals(owner) ? "gear-owner" : "gear-stranger");
				pair.add(ship);
			}
			ShipBlockStorage storage = gear();
			Cockpits.put(storage, seat, Direction.NORTH);
			ShipEntity ship = TopologyTests.spawn(helper, storage, pad);
			ship.setOwner(owner, "gear-owner");
			ship.wakeUp();
			gears.add(ship);
			decks.add(pair);
			ships.add(ship);
			ships.addAll(pair);
			x += 5;
		}
		ShipEntity last = gears.getLast();
		ServerPlayer pilot = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(12, 5, 9), "gear-owner", owner);
		TestCleanups.always(helper, () -> {
			ConstructionTests.remove(helper, pilot);
			ships.forEach(ShipEntity::discard);
		});
		helper.assertTrue(last.trySeat(pilot, seat) == InteractionResult.SUCCESS, "le pilote du dernier train s'assoit");
		Runnable toggle = () -> ShipServerHandlers.onPilotInput(pilot, new PilotInputPayload(last.getId(), PilotInput.ZERO, PilotInputPayload.FLAG_TOGGLE_LOCK));
		Runnable oneLink = () -> {
			helper.assertValueEqual(last.dock().links().size(), 1, "liens du train entre deux vaisseaux du propriétaire");
			helper.assertValueEqual(decks.getLast().stream().mapToInt(deck -> deck.dock().links().size()).sum(), 1, "liens dessous");
		};
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(gears.stream().allMatch(gear -> gear.dock().hasLinks()), "trains pas encore tous verrouillés"))
			.thenExecuteAfter(10, () -> {
				for (int i = 0; i < 2; i++) {
					helper.assertValueEqual(gears.get(i).dock().links().size(), 1, "liens du train " + i);
					for (ShipEntity deck : decks.get(i)) {
						helper.assertValueEqual(deck.dock().links().size(), owner.equals(deck.owner()) ? 1 : 0, "liens du vaisseau de " + deck.ownerName());
					}
				}
				oneLink.run();
				toggle.run();
			})
			.thenWaitUntil(() -> helper.assertTrue(!last.dock().hasLinks(), "libéré par la touche P"))
			.thenExecuteFor(3 * ShipSettings.parkTicks + 5, () -> helper.assertTrue(!last.dock().hasLinks(), "libéré de l'un, il a saisi l'autre"))
			.thenExecute(toggle)
			.thenWaitUntil(() -> helper.assertTrue(last.dock().hasLinks(), "verrouillé de nouveau par la touche P"))
			.thenExecuteAfter(5, oneLink)
			.thenSucceed();
	}

	/**
	 * Touche P, train à cheval sur le vaisseau d'un étranger, qu'elle pourrait saisir, et sur un vaisseau de son propriétaire : il se verrouille
	 * au second, quel que soit le patin qui touche l'étranger, et le premier reste libre. Sans le second, elle saisit bien le premier.
	 */
	@GameTest(environment = "spacecraft-test:ship_protection", structure = WIDE, skyAccess = true, maxTicks = 300)
	public void keyLocksOnItsOwnDeckBeforeGrabbing(GameTestHelper helper) {
		BlockPos seat = new BlockPos(0, 2, 0);
		OwnershipGameTests.Cast cast = OwnershipGameTests.cast(helper, new BlockPos(12, 5, 9));
		GameTestSequence sequence = helper.startSequence();
		for (int strangerSide = 0; strangerSide < 2; strangerSide++) {
			int side = strangerSide;
			ShipEntity[] ships = new ShipEntity[3];
			sequence = sequence.thenExecute(cast.guard(helper, () -> {
				BlockPos pad = new BlockPos(3 + 6 * side, 3, 6);
				for (int i = 0; i < 2; i++) {
					ShipBlockStorage deck = new ShipBlockStorage();
					TopologyTests.box(deck, BlockPos.ZERO, new BlockPos(1, 0, 0), ModBlocks.HEAVY_ARMOR_BLOCK.defaultBlockState());
					ships[i] = TopologyTests.spawn(helper, deck, pad.offset(0, -1, 2 * i - 1));
					ServerPlayer owner = i == side ? cast.b : cast.a;
					ships[i].setOwner(owner.getUUID(), owner.getScoreboardName());
				}
				ShipBlockStorage storage = gear();
				Cockpits.put(storage, seat, Direction.NORTH);
				ships[2] = TopologyTests.spawn(helper, storage, pad);
				ships[2].setOwner(cast.a.getUUID(), cast.a.getScoreboardName());
				ships[2].wakeUp();
				for (ShipEntity ship : ships) {
					cast.later(ship, ship::discard);
				}
				helper.assertValueEqual(ships[2].trySeat(cast.a, seat), InteractionResult.SUCCESS, "A aux commandes");
			}))
				.thenWaitUntil(() -> helper.assertTrue(ships[2].dock().hasLinks(), "verrouillé seul au vaisseau de A"))
				.thenExecute(() -> GrabTowGameTests.press(cast.a, ships[2]))
				.thenWaitUntil(() -> helper.assertTrue(!ships[2].dock().hasLinks(), "libéré par la touche P"))
				.thenExecuteAfter(5, () -> GrabTowGameTests.press(cast.a, ships[2]))
				.thenWaitUntil(() -> helper.assertTrue(ships[2].dock().hasLinks(), "verrouillé par la touche P"))
				.thenExecute(cast.guard(helper, () -> {
					helper.assertTrue(!ships[side].dock().hasLinks(), "patin " + side + " : vaisseau de l'étranger saisi");
					helper.assertTrue(ships[1 - side].dock().hasLinks(), "patin " + side + " : vaisseau de A verrouillé");
					helper.assertValueEqual(ships[2].dock().links().getFirst().mode(), DockLink.LockMode.MANUAL, "verrou posé à la main");
					GrabTowGameTests.press(cast.a, ships[2]);
				}))
				.thenWaitUntil(() -> helper.assertTrue(!ships[2].dock().hasLinks(), "libéré de nouveau"))
				.thenExecute(() -> ships[1 - side].discard())
				.thenExecuteAfter(5, () -> GrabTowGameTests.press(cast.a, ships[2]))
				.thenWaitUntil(() -> helper.assertTrue(ships[side].dock().hasLinks(), "seul au contact, le vaisseau de l'étranger est saisi"))
				.thenExecute(cast.guard(helper, () -> {
					helper.assertValueEqual(ships[2].dock().links().getFirst().mode(), DockLink.LockMode.GRAB, "saisie");
					cast.a.stopRiding();
					ships[2].discard();
					ships[side].discard();
				}))
				.thenIdle(3);
		}
		sequence.thenExecute(cast.last(helper, () -> {
		})).thenSucceed();
	}

	/** Une case secondaire du train meulée : le bloc entier disparaît et son verrou avec lui, des deux côtés. */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 120)
	public void grindingAnyCellReleasesTheDeck(GameTestHelper helper) {
		ShipBlockStorage storage = gear();
		storage.setBlockState(new BlockPos(0, 2, 0), TopologyTests.armor());
		ShipEntity deck = TopologyTests.spawn(helper, DockingGameTests.deck(5), new BlockPos(2, 1, 2));
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(4, 2, 4));
		ship.wakeUp();
		ServerPlayer player = ConstructionTests.survivalPlayer(helper, new BlockPos(10, 1, 10));
		TestCleanups.always(helper, () -> {
			ConstructionTests.remove(helper, player);
			ship.discard();
			deck.discard();
		});
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(DockingTests.linked(ship, BlockPos.ZERO, DockLink.Kind.GEAR), "train verrouillé"))
			.thenExecute(() -> {
				ConstructionTests.grind(ship.gridContext(), new BlockPos(0, 1, 1), new PlayerComponentSource(player), player, 5_000);
				helper.assertValueEqual(ship.getStorage().blockCount(), 1, "blocs restants");
			})
			.thenExecuteAfter(3, () -> {
				helper.assertTrue(!ship.dock().hasLinks() && !deck.dock().hasLinks(), "verrou retiré avec le train");
				helper.assertTrue(DockingTests.cluster(deck) == null, "groupe dissous");
			})
			.thenSucceed();
	}

	// --- Garage -----------------------------------------------------------------------------------------------------

	/** Plate-forme 3 × 1 × 3 sur deux rangées de trains : quatre anciens aux coins, ou deux nouveaux, dont les patins finissent au même niveau. */
	private static ShipBlockStorage platform(Block gear) {
		ShipBlockStorage storage = new ShipBlockStorage();
		boolean sized = gear == ModBlocks.LANDING_GEAR_1X3X2;
		int deck = sized ? 2 : 1;
		TopologyTests.box(storage, new BlockPos(0, deck, 0), new BlockPos(2, deck, 2), TopologyTests.armor());
		for (int x : new int[] {0, 2}) {
			if (sized) {
				put(storage, new BlockPos(x, 0, 1));
			} else {
				for (int z : new int[] {0, 2}) {
					storage.setBlockState(new BlockPos(x, 0, z), gear.defaultBlockState().setValue(SEBlock.FACING, Direction.DOWN));
				}
			}
		}
		return storage;
	}

	/** Altitude (relative au test) du dessous des patins. */
	private static double soles(GameTestHelper helper, ShipEntity ship) {
		return ship.getTransform().localToWorld(1.5, 0.0, 1.5, new Vector3d()).y - helper.absolutePos(BlockPos.ZERO).getY();
	}

	/**
	 * Deux plates-formes lâchées d'un bloc, gravité active, l'une sur d'anciens trains, l'autre sur des nouveaux : elles touchent à la même
	 * vitesse, se garent à trois ticks près (masses et inerties différentes), patins au sol, sans dégât. Sous le nouveau, le sol n'existe que sous les patins extrêmes : le
	 * patin central, case principale, est au-dessus du vide. Masse : 2 t par nouveau train.
	 */
	@GameTest(structure = WIDE, skyAccess = true, maxTicks = 200)
	public void shipParksOnTheOuterPadsLikeOnOldGears(GameTestHelper helper) {
		for (BlockPos pos : BlockPos.betweenClosed(1, 0, 1, 14, 0, 6)) {
			helper.setBlock(pos.immutable(), Blocks.STONE);
		}
		for (int x = 9; x <= 12; x++) {
			helper.setBlock(new BlockPos(x, 0, 3), Blocks.AIR);
		}
		ShipEntity old = TopologyTests.spawn(helper, platform(ModBlocks.LANDING_GEAR), new BlockPos(3, 2, 2));
		ShipEntity sized = TopologyTests.spawn(helper, platform(ModBlocks.LANDING_GEAR_1X3X2), new BlockPos(9, 2, 2));
		TestCleanups.always(helper, () -> {
			old.discard();
			sized.discard();
		});
		double plates = 9 * BlockMass.of(TopologyTests.armor());
		helper.assertTrue(Math.abs(sized.getMass() - plates - 2 * LargeBlockDefinitions.LANDING_GEAR_MASS_KG) < 1.0e-6, "masse sur deux nouveaux trains : "
			+ sized.getMass() + " kg");
		helper.assertTrue(Math.abs(old.getMass() - plates - 4 * BlockMass.of(ModBlocks.LANDING_GEAR.defaultBlockState())) < 1.0e-6, "masse sur quatre anciens : "
			+ old.getMass() + " kg");
		helper.assertValueEqual(sized.getCollisionBody().hull().gearCount(), 6, "cases de patin de deux nouveaux trains");
		int[] tick = {0};
		int[] parked = {-1, -1};
		double[] fastest = {0.0, 0.0};
		List<ShipEntity> ships = List.of(old, sized);
		helper.onEachTick(() -> {
			tick[0]++;
			for (int i = 0; i < 2; i++) {
				fastest[i] = Math.max(fastest[i], -ships.get(i).getVelocity().y());
				if (parked[i] < 0 && ships.get(i).isParked()) {
					parked[i] = tick[0];
				}
			}
		});
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(old.isParked() && sized.isParked(), "garés : ancien " + old.getMotionState() + ", nouveau " + sized.getMotionState()))
			.thenExecuteAfter(10, () -> {
				helper.assertTrue(Math.abs(parked[0] - parked[1]) <= 3, "garés aux ticks " + parked[0] + " (ancien) et " + parked[1] + " (nouveau)");
				helper.assertTrue(fastest[0] > 1.0 && Math.abs(fastest[0] - fastest[1]) < 1.0e-6, "vitesses de chute : " + fastest[0] + " et " + fastest[1]);
				for (ShipEntity ship : ships) {
					helper.assertTrue(ship.isParked() && Math.abs(soles(helper, ship) - 1.0) < 0.02, "patins au sol : " + soles(helper, ship));
					helper.assertTrue(ship.getVelocity().length() == 0.0, "à l'arrêt : " + ship.getVelocity());
					helper.assertValueEqual(ship.getStorage().constructionCount(), 0, "blocs abîmés à l'atterrissage");
				}
				// Sol retiré sous les patins extrêmes : plus rien ne le porte, il est libéré.
				for (int x = 9; x <= 12; x++) {
					helper.setBlock(new BlockPos(x, 0, 2), Blocks.AIR);
					helper.setBlock(new BlockPos(x, 0, 4), Blocks.AIR);
				}
			})
			.thenWaitUntil(() -> helper.assertTrue(!sized.isParked(), "libéré quand ses patins ne touchent plus"))
			.thenExecute(() -> helper.assertTrue(old.isParked(), "l'ancien, dont le sol n'a pas bougé, reste garé"))
			.thenSucceed();
	}
}
