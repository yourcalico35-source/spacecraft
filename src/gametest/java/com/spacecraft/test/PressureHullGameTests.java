package com.spacecraft.test;

import com.spacecraft.SpaceCraft;
import com.spacecraft.command.PressureCommands;
import com.spacecraft.content.block.armor.ArmorMaterial;
import com.spacecraft.content.block.armor.ArmorShapeBlock;
import com.spacecraft.content.block.armor.shape.ArmorShape;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.pressure.AirtightProfile;
import com.spacecraft.pressure.LeakReason;
import com.spacecraft.pressure.OxygenStore;
import com.spacecraft.pressure.Room;
import com.spacecraft.pressure.RoomManager;
import com.spacecraft.pressure.RoomSpace;
import com.spacecraft.pressure.RoomStatus;
import com.spacecraft.pressure.ship.RoomOxygenList;
import com.spacecraft.pressure.world.ChunkOxygenStore;
import com.spacecraft.pressure.world.ChunkRoomOxygen;
import com.spacecraft.registry.ModAttachments;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.ModEntities;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.assembly.ShipAssembler;
import com.spacecraft.ship.assembly.ShipDisassembler;
import com.spacecraft.ship.assembly.ShipOperationResult;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import java.util.function.IntConsumer;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.SlabType;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.storage.TagValueInput;
import net.minecraft.world.level.storage.TagValueOutput;
import org.jspecify.annotations.Nullable;

/**
 * Pièce de la capture du joueur : sol et plafond en demi-blocs d'armure, murs pleins, vitres blindées, porte coulissante de deux
 * blocs, machines contre les murs, et chaque façon plausible de finir le bord du plafond (P7_DESIGN §3.3). Une finition visiblement
 * fermée tient la pression, une finition qui laisse un trou fuit, dans le monde comme à bord.
 *
 * <p>Coque de (1, 1, 1) à (6, 4, 6) : le plafond est fait de demi-blocs hauts dans la couche y 4, au-dessus d'un mur ouest de vitres.
 * La finition occupe la couche y 4 de ce mur ({@code x 1, z 2 à 5}) et la case au-dessus (y 5).
 */
public class PressureHullGameTests {
	private static final String NO_GRAVITY = "spacecraft-test:ship_gravity_off";
	private static final BlockPos CENTER = new BlockPos(3, 3, 3);
	private static final int MIN = 1;
	private static final int MAX = 6;
	private static final int CEILING = 4;

	/** Une finition : son nom, si elle est visiblement fermée, et ses blocs pour une case {@code z} du mur ouest. */
	private record Edge(String name, boolean closed, GameTestHelper helper, IntConsumer column) {
	}

	private static BlockState shape(ArmorMaterial material, ArmorShape shape, Direction base, Direction back) {
		ArmorShapeBlock block = (ArmorShapeBlock) ModBlocks.armorShape(material, shape);
		return block.oriented(block.defaultBlockState(), ShapeOrientation.fromBaseAndBack(base, back));
	}

	/** Demi-bloc dont la face pleine regarde {@code full}. */
	private static BlockState half(ArmorMaterial material, Direction full) {
		return shape(material, ArmorShape.HALF_BLOCK, full, full.getAxis() == Direction.Axis.Y ? Direction.NORTH : Direction.UP);
	}

	private static BlockState half(Direction full) {
		return half(ArmorMaterial.LIGHT, full);
	}

	private static BlockState slope(Direction base, Direction back) {
		return shape(ArmorMaterial.LIGHT, ArmorShape.SLOPE_1X1, base, back);
	}

	/** La coque de la capture, avec un bord ouest en blocs pleins (les finitions le remplacent). */
	private static void hull(GameTestHelper helper) {
		BlockState armor = ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState();
		for (int x = MIN; x <= MAX; x++) {
			for (int z = MIN; z <= MAX; z++) {
				boolean border = x == MIN || x == MAX || z == MIN || z == MAX;
				helper.setBlock(new BlockPos(x, 1, z), border ? armor : half(Direction.DOWN));
				for (int y = 2; y < CEILING; y++) {
					helper.setBlock(new BlockPos(x, y, z), border ? armor : Blocks.AIR.defaultBlockState());
				}
				helper.setBlock(new BlockPos(x, CEILING, z), border ? armor : half(Direction.UP));
				helper.setBlock(new BlockPos(x, CEILING + 1, z), Blocks.AIR);
			}
		}
		for (int z : new int[] {2, 3, 5}) {
			helper.setBlock(new BlockPos(MIN, 2, z), ModBlocks.WINDOW_BLOCK);
			helper.setBlock(new BlockPos(MIN, 3, z), ModBlocks.WINDOW_BLOCK);
		}
		TallDoorGameTests.setDoor(helper, new BlockPos(MIN, 2, 4), Direction.WEST);
		helper.setBlock(new BlockPos(5, 2, 5), ModBlocks.SMALL_CARGO_CONTAINER);
		helper.setBlock(new BlockPos(5, 3, 5), ModBlocks.GYROSCOPE);
		helper.setBlock(new BlockPos(5, 2, 2), ModBlocks.AIR_VENT);
	}

	private static List<Edge> edges(GameTestHelper helper) {
		BlockState armor = ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState();
		BlockState stoneSlab = Blocks.STONE_SLAB.defaultBlockState().setValue(SlabBlock.TYPE, SlabType.BOTTOM);
		BlockState stair = Blocks.OAK_STAIRS.defaultBlockState().setValue(StairBlock.FACING, Direction.WEST);
		List<Edge> edges = new ArrayList<>();
		edges.add(new Edge("bord en blocs pleins", true, helper, z -> { }));
		// Bande de demi-blocs debout, face pleine dehors (celle de la capture), et ce qui la coiffe.
		edges.add(new Edge("bande debout, bloc plein dessus", true, helper, z -> column(helper, z, half(Direction.WEST), armor)));
		edges.add(new Edge("bande debout, demi-bloc couché posé dessus", true, helper, z -> column(helper, z, half(Direction.WEST), half(Direction.DOWN))));
		edges.add(new Edge("bande debout, rien dessus", false, helper, z -> column(helper, z, half(Direction.WEST), Blocks.AIR.defaultBlockState())));
		edges.add(new Edge("bande debout, demi-bloc debout opposé dessus", true, helper, z -> column(helper, z, half(Direction.WEST), half(Direction.EAST))));
		edges.add(new Edge("bande debout, demi-bloc debout de même côté dessus", false, helper,
			z -> column(helper, z, half(Direction.WEST), half(Direction.WEST))));
		// Rebord couché contre la tranche du plafond.
		edges.add(new Edge("rebord couché bas contre la tranche du plafond", true, helper, z -> column(helper, z, half(Direction.DOWN), null)));
		edges.add(new Edge("rebord couché bas en verre", true, helper, z -> column(helper, z, half(ArmorMaterial.WINDOW, Direction.DOWN), null)));
		edges.add(new Edge("rebord en dalle vanilla", true, helper, z -> column(helper, z, stoneSlab, null)));
		edges.add(new Edge("rebord en escalier vanilla", true, helper, z -> column(helper, z, stair, null)));
		edges.add(new Edge("rebord couché haut, à hauteur du plafond", false, helper, z -> column(helper, z, half(Direction.UP), null)));
		// Corniches en pente.
		edges.add(new Edge("corniche en pente, faces pleines dehors", true, helper, z -> column(helper, z, slope(Direction.UP, Direction.WEST), null)));
		edges.add(new Edge("corniche en pente ouverte au-dessus", false, helper, z -> column(helper, z, slope(Direction.DOWN, Direction.WEST), null)));
		edges.add(new Edge("flancs de pentes complémentaires", true, helper, z -> {
			column(helper, z, slope(Direction.DOWN, Direction.SOUTH), null);
			helper.setBlock(new BlockPos(MIN + 1, CEILING, z), slope(Direction.UP, Direction.NORTH));
		}));
		edges.add(new Edge("flancs de pentes du même côté", false, helper, z -> {
			column(helper, z, slope(Direction.DOWN, Direction.SOUTH), null);
			helper.setBlock(new BlockPos(MIN + 1, CEILING, z), slope(Direction.UP, Direction.SOUTH));
		}));
		// Coin de deux bandes debout (ouest et nord) coiffées de blocs pleins.
		edges.add(new Edge("coin de deux bandes, bloc plein", true, helper, z -> corner(helper, z, armor)));
		edges.add(new Edge("coin de deux bandes, demi-bloc", false, helper, z -> corner(helper, z, half(Direction.WEST))));
		// Même jeu en bas : allège haute contre la tranche du sol.
		edges.add(new Edge("allège haute contre la tranche du sol", true, helper, z -> helper.setBlock(new BlockPos(MIN, 1, z), half(Direction.UP))));
		edges.add(new Edge("allège basse à hauteur du sol", false, helper, z -> helper.setBlock(new BlockPos(MIN, 1, z), half(Direction.DOWN))));
		return edges;
	}

	/** Couche du plafond du mur ouest, et la case au-dessus (null : air). */
	private static void column(GameTestHelper helper, int z, BlockState edge, BlockState above) {
		helper.setBlock(new BlockPos(MIN, CEILING, z), edge);
		if (above != null) {
			helper.setBlock(new BlockPos(MIN, CEILING + 1, z), above);
		}
	}

	private static void corner(GameTestHelper helper, int z, BlockState corner) {
		BlockState armor = ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState();
		column(helper, z, half(Direction.WEST), armor);
		helper.setBlock(new BlockPos(z, CEILING, MIN), half(Direction.NORTH));
		helper.setBlock(new BlockPos(z, CEILING + 1, MIN), armor);
		helper.setBlock(new BlockPos(MIN, CEILING, MIN), corner);
		helper.setBlock(new BlockPos(MIN, CEILING + 1, MIN), armor);
	}

	private static void build(GameTestHelper helper, Edge edge) {
		// Un bloc plein au centre puis de l'air : la pièce du montage précédent est refaite, quoi qu'ait changé la finition.
		helper.setBlock(CENTER, Blocks.STONE);
		hull(helper);
		for (int z = MIN + 1; z < MAX; z++) {
			edge.column().accept(z);
		}
	}

	private static void check(List<String> wrong, Edge edge, Room room) {
		boolean sealed = room != null && room.status() == RoomStatus.SEALED;
		if (sealed != edge.closed()) {
			wrong.add(edge.name() + (sealed ? " (tient malgré son trou)" : " (fuit à tort)"));
		}
	}

	/** Dans le monde : chaque finition visiblement fermée tient, chaque vrai trou fuit. */
	@GameTest(skyAccess = true, maxTicks = 40)
	public void everyCeilingEdgeInTheWorld(GameTestHelper helper) {
		List<String> wrong = new ArrayList<>();
		for (Edge edge : edges(helper)) {
			build(helper, edge);
			check(wrong, edge, PressureTests.compute(helper, CENTER));
		}
		helper.assertTrue(wrong.isEmpty(), "dans le monde : " + String.join(" ; ", wrong));
		helper.succeed();
	}

	/** À bord : mêmes réponses que dans le monde. */
	@GameTest(environment = NO_GRAVITY, skyAccess = true, maxTicks = 80)
	public void everyCeilingEdgeOnAShip(GameTestHelper helper) {
		List<String> wrong = new ArrayList<>();
		for (Edge edge : edges(helper)) {
			build(helper, edge);
			ShipOperationResult result = ShipAssembler.assemble(helper.getLevel(), helper.absolutePos(new BlockPos(MIN, 1, MIN)));
			helper.assertTrue(result.success(), edge.name() + " : assemblage refusé, " + result.message().getString());
			ShipEntity ship = result.ship();
			try {
				check(wrong, edge, PressureTests.computeOnShip(helper, ship, PressureTests.local(helper, ship, CENTER)));
			} finally {
				ship.discard();
			}
		}
		helper.assertTrue(wrong.isEmpty(), "à bord : " + String.join(" ; ", wrong));
		helper.succeed();
	}

	// --- Une paroi de demi-faces vit comme une autre --------------------------------------------------------

	/** Rebord couché : une dalle à la place du demi-bloc ne recalcule rien ; retiré, la pièce fuit ; remis, elle tient à nouveau. */
	@GameTest(skyAccess = true, maxTicks = 60)
	public void aHalfBlockLedgeLeaksWhenRemovedAndSealsAgain(GameTestHelper helper) {
		hull(helper);
		BlockPos ledge = new BlockPos(MIN, CEILING, 3);
		helper.setBlock(ledge, half(Direction.DOWN));
		Room room = PressureTests.compute(helper, CENTER);
		helper.assertTrue(room != null && room.isSealed(), "rebord couché non étanche : " + room);
		helper.setBlock(ledge, Blocks.STONE_SLAB.defaultBlockState());
		helper.startSequence()
			.thenIdle(8)
			.thenExecute(() -> {
				helper.assertTrue(PressureTests.roomAt(helper, CENTER) == room, "même profil, pièce refaite : " + PressureTests.roomAt(helper, CENTER));
				helper.setBlock(ledge, Blocks.AIR);
			})
			.thenWaitUntil(() -> assertStatus(helper, RoomStatus.LEAKING, "rebord retiré"))
			.thenExecute(() -> helper.setBlock(ledge, half(ArmorMaterial.HEAVY, Direction.DOWN)))
			.thenWaitUntil(() -> assertStatus(helper, RoomStatus.SEALED, "rebord remis"))
			.thenSucceed();
	}

	private static void assertStatus(GameTestHelper helper, RoomStatus expected, String what) {
		Room room = PressureTests.roomAt(helper, CENTER);
		helper.assertTrue(room != null && room.status() == expected, what + " : " + room);
	}

	// --- Brèche nommée --------------------------------------------------------------------------------------

	/** Bande debout ouverte sur le dessus : la commande donne les deux cases et leur bloc, en coordonnées du monde, à bord aussi. */
	@GameTest(environment = NO_GRAVITY, skyAccess = true, maxTicks = 40)
	public void theBreachIsNamedInTheWorldAndAboard(GameTestHelper helper) {
		hull(helper);
		BlockPos gap = new BlockPos(MIN, CEILING, 3);
		helper.setBlock(gap, half(Direction.WEST));
		Room room = PressureTests.compute(helper, CENTER);
		Component inWorld = PressureCommands.describeBreach(helper.getLevel(), room, null);
		assertBreach(helper, inWorld, gap, gap.above());
		ShipOperationResult result = ShipAssembler.assemble(helper.getLevel(), helper.absolutePos(new BlockPos(MIN, 1, MIN)));
		helper.assertTrue(result.success(), "assemblage refusé : " + result.message().getString());
		ShipEntity ship = result.ship();
		try {
			Room aboard = PressureTests.computeOnShip(helper, ship, PressureTests.local(helper, ship, CENTER));
			assertBreach(helper, PressureCommands.describeBreach(helper.getLevel(), aboard, ship), gap, gap.above());
			ship.setBlockState(PressureTests.local(helper, ship, gap), ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
			aboard = PressureTests.computeOnShip(helper, ship, PressureTests.local(helper, ship, CENTER));
			helper.assertTrue(PressureCommands.describeBreach(helper.getLevel(), aboard, ship) == null, "brèche d'une pièce étanche : " + aboard);
		} finally {
			ship.discard();
		}
		helper.succeed();
	}

	private static void assertBreach(GameTestHelper helper, Component message, BlockPos inside, BlockPos outside) {
		helper.assertTrue(message != null && message.getContents() instanceof TranslatableContents, "message de brèche : " + message);
		TranslatableContents contents = (TranslatableContents) message.getContents();
		helper.assertValueEqual(contents.getKey(), "command.spacecraft.pressure.breach", "clé");
		helper.assertValueEqual(((Component) contents.getArgs()[0]).getString(),
			coordinates(helper.absolutePos(inside)) + " (" + half(Direction.WEST).getBlock().getName().getString() + ")", "case intérieure");
		helper.assertValueEqual(((Component) contents.getArgs()[1]).getString(),
			coordinates(helper.absolutePos(outside)) + " (" + Blocks.AIR.getName().getString() + ")", "case extérieure");
	}

	private static String coordinates(BlockPos pos) {
		return pos.getX() + " " + pos.getY() + " " + pos.getZ();
	}

	/** Brèche dont le chunk n'est plus chargé : la commande donne les positions sans les blocs, et ne charge rien. */
	@GameTest
	public void theBreachOfAnUnloadedChunkOnlyGivesItsPlace(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		BlockPos inside = helper.absolutePos(CENTER).offset(100_000, 0, 100_000);
		// Une case vide, ouverte sur le ciel par le dessus.
		RoomManager far = new RoomManager(OxygenStore.NONE) {
			@Override
			protected RoomSpace openSpace() {
				return new RoomSpace() {
					private long cell;

					@Override
					public int probe(long pos) {
						cell = pos;
						return CELL;
					}

					@Override
					public AirtightProfile profile() {
						return cell == inside.asLong() || exposed() ? AirtightProfile.EMPTY : AirtightProfile.WALL;
					}

					@Override
					public boolean exposed() {
						return cell == inside.above().asLong();
					}

					@Override
					public LeakReason exposedReason() {
						return LeakReason.SKY;
					}

					@Override
					public long chunkOf(long pos) {
						return 0L;
					}
				};
			}
		};
		Room room = far.computeNow(inside.asLong(), 0L);
		Component message = PressureCommands.describeBreach(level, room, null);
		helper.assertTrue(message != null && message.getContents() instanceof TranslatableContents, "message de brèche : " + message);
		TranslatableContents contents = (TranslatableContents) message.getContents();
		helper.assertValueEqual(((Component) contents.getArgs()[0]).getString(), coordinates(inside), "case intérieure");
		helper.assertValueEqual(((Component) contents.getArgs()[1]).getString(), coordinates(inside.above()), "case extérieure");
		helper.assertTrue(level.getChunkSource().getChunkNow(inside.getX() >> 4, inside.getZ() >> 4) == null, "chunk chargé par la commande");
		helper.succeed();
	}

	/** Case à l'air libre, sans pièce autour : pas de brèche, le message le dit. */
	@GameTest(skyAccess = true)
	public void openAirHasNoBreach(GameTestHelper helper) {
		assertNoBreach(helper, PressureTests.compute(helper, CENTER), LeakReason.SKY, "command.spacecraft.pressure.breach_open");
	}

	/** Volume trop grand (la structure fermée de barrières fait plus de 4 096 cases) : pas de brèche, le message le dit. */
	@GameTest(structure = "spacecraft-test:empty_32x10x32")
	public void aTooLargeRoomHasNoBreach(GameTestHelper helper) {
		assertNoBreach(helper, PressureTests.compute(helper, new BlockPos(16, 5, 16)), LeakReason.TOO_LARGE, "command.spacecraft.pressure.breach_too_large");
	}

	private static void assertNoBreach(GameTestHelper helper, Room room, LeakReason reason, String key) {
		helper.assertTrue(room != null && room.reason() == reason, "cause : " + room);
		Component message = PressureCommands.describeBreach(helper.getLevel(), room, null);
		helper.assertTrue(message != null && message.getContents() instanceof TranslatableContents contents && contents.getKey().equals(key),
			"message : " + message);
		helper.succeed();
	}

	// --- Pièces d'avant la 0.4.0 ----------------------------------------------------------------------------

	/** Un point de chacune des quatre pièces d'aujourd'hui : les trois étages de demi-blocs bas, puis le reste. */
	private static final List<BlockPos> CUT_ROOMS = List.of(new BlockPos(2, 2, 3), new BlockPos(2, 3, 3), new BlockPos(2, 4, 3), new BlockPos(5, 3, 3));

	/**
	 * Coque de 36 cases coupée par deux couches de demi-blocs complémentaires (bas en x 2, hauts en x 3) : une seule pièce avec la
	 * règle d'avant ; aujourd'hui, trois de 3 cases (chaque demi-bloc bas ferme le dessous de sa case) et une de 27.
	 */
	private static void cutShell(GameTestHelper helper) {
		PressureTests.shell(helper, new BlockPos(1, 1, 1), new BlockPos(6, 5, 5), ModBlocks.LIGHT_ARMOR_BLOCK);
		for (int y = 2; y <= 4; y++) {
			for (int z = 2; z <= 4; z++) {
				helper.setBlock(new BlockPos(2, y, z), half(Direction.DOWN));
				helper.setBlock(new BlockPos(3, y, z), half(Direction.UP));
			}
		}
	}

	private static void assertShared(GameTestHelper helper, Function<BlockPos, @Nullable Room> roomAt) {
		double total = 0.0;
		for (BlockPos cell : CUT_ROOMS) {
			Room room = roomAt.apply(cell);
			int volume = cell == CUT_ROOMS.getLast() ? 27 : 3;
			helper.assertTrue(room != null && room.isSealed() && room.volume() == volume, "pièce en " + cell + " : " + room);
			helper.assertTrue(Math.abs(room.oxygen() - volume * 3000.0 / 36.0) < 1.0e-6, "O2 en " + cell + " : " + room.oxygen());
			total += room.oxygen();
		}
		helper.assertTrue(Math.abs(total - 3000.0) < 1.0e-6, "O2 total : " + total);
	}

	/** Coin de la coque coupée, et graine de sa pièce d'alors : sa plus petite case. */
	private static final BlockPos CUT_SHELL = new BlockPos(1, 1, 1);
	private static final BlockPos OLD_SEED = new BlockPos(2, 2, 2);

	/**
	 * Monde : l'attachement d'un chunk écrit avant la 0.4.0 (sans règle) est relu à son chargement ; l'O2 de la pièce d'alors
	 * (3 000 L) est partagé entre celles d'aujourd'hui, et leurs enregistrements portent la règle d'aujourd'hui.
	 */
	@GameTest(maxTicks = 40)
	public void oldOxygenIsReadFromItsChunk(GameTestHelper helper) {
		cutShell(helper);
		BlockPos seed = helper.absolutePos(OLD_SEED);
		LevelChunk chunk = helper.getLevel().getChunkAt(seed);
		ChunkRoomOxygen known = ChunkOxygenStore.records(chunk);
		// Un chunk peut porter plusieurs tests : ses autres enregistrements restent.
		ListTag saved = known == null ? new ListTag() : (ListTag) ChunkRoomOxygen.CODEC.encodeStart(NbtOps.INSTANCE, known).getOrThrow();
		CompoundTag old = new CompoundTag();
		old.putLong("p", seed.asLong());
		old.putDouble("o", 3000.0);
		saved.add(old);
		chunk.setAttached(ModAttachments.CHUNK_ROOM_OXYGEN, ChunkRoomOxygen.CODEC.parse(NbtOps.INSTANCE, saved).getOrThrow());
		PressureTests.world(helper).onChunkAccessible(chunk);
		helper.succeedWhen(() -> assertSharedInTheWorld(helper));
	}

	/** Pièces du monde, puis leurs enregistrements. */
	private static void assertSharedInTheWorld(GameTestHelper helper) {
		assertShared(helper, cell -> PressureTests.roomAt(helper, cell));
		for (BlockPos cell : CUT_ROOMS) {
			Room room = PressureTests.roomAt(helper, cell);
			ChunkRoomOxygen records = ChunkOxygenStore.records(helper.getLevel().getChunkAt(BlockPos.of(room.seed())));
			helper.assertTrue(records != null && records.contains(room.seed()), "aucun enregistrement en " + cell);
			helper.assertTrue(Math.abs(records.get(room.seed()) - room.oxygen()) < 1.0e-6, "enregistrement en " + cell + " : " + records.get(room.seed()));
			helper.assertTrue(!records.isOld(room.seed()), "règle d'avant gardée en " + cell);
		}
	}

	/** Un vaisseau fait de la coque coupée, son O2 d'avant la 0.4.0 pas encore partagé. */
	private static ShipEntity shipWithOldOxygen(GameTestHelper helper) {
		ShipOperationResult result = ShipAssembler.assemble(helper.getLevel(), helper.absolutePos(CUT_SHELL));
		helper.assertTrue(result.success(), "assemblage refusé : " + result.message().getString());
		ShipEntity ship = result.ship();
		long seed = PressureTests.local(helper, ship, OLD_SEED).asLong();
		ship.rooms().loadDeposits(new RoomOxygenList(List.of(new RoomOxygenList.Entry(seed, 3000.0, true))));
		return ship;
	}

	/** Désassemblé avant son premier passage : le partage se fait dans le monde. */
	@GameTest(environment = NO_GRAVITY, maxTicks = 40)
	public void oldOxygenIsSharedAfterADisassembly(GameTestHelper helper) {
		cutShell(helper);
		ShipOperationResult back = ShipDisassembler.disassemble(shipWithOldOxygen(helper));
		helper.assertTrue(back.success(), "désassemblage refusé : " + back.message().getString());
		helper.succeedWhen(() -> assertSharedInTheWorld(helper));
	}

	/** Détaché d'une plateforme avant son premier passage : le partage se fait dans le morceau. */
	@GameTest(structure = "spacecraft-test:empty_32x10x32", environment = NO_GRAVITY, maxTicks = 40)
	public void oldOxygenIsSharedAfterASplit(GameTestHelper helper) {
		cutShell(helper);
		// La coque pend sous une plateforme plus lourde qu'elle, reliée par un seul bloc.
		BlockPos bridge = new BlockPos(3, 6, 3);
		helper.setBlock(bridge, ModBlocks.LIGHT_ARMOR_BLOCK);
		for (BlockPos pos : BlockPos.betweenClosed(0, 7, 0, 7, 9, 7)) {
			helper.setBlock(pos, ModBlocks.LIGHT_ARMOR_BLOCK);
		}
		ShipEntity ship = shipWithOldOxygen(helper);
		ShipEntity child = null;
		try {
			TopologyTests.removeAndSplit(ship, PressureTests.local(helper, ship, bridge));
			child = TopologyTests.onlyChild(helper, ship);
			ShipEntity piece = child;
			piece.rooms().tick(PressureTests.now(helper));
			assertShared(helper, cell -> piece.rooms().roomAt(PressureTests.local(helper, piece, cell)));
		} finally {
			ship.discard();
			if (child != null) {
				child.discard();
			}
		}
		helper.succeed();
	}

	/** À bord : même partage au premier passage après la lecture d'une sauvegarde sans règle d'étanchéité, et une seule fois. */
	@GameTest(environment = NO_GRAVITY, maxTicks = 40)
	public void oldOxygenIsSharedAboard(GameTestHelper helper) {
		cutShell(helper);
		ShipOperationResult result = ShipAssembler.assemble(helper.getLevel(), helper.absolutePos(CUT_SHELL));
		helper.assertTrue(result.success(), "assemblage refusé : " + result.message().getString());
		ShipEntity ship = result.ship();
		try {
			ListTag oxygen = new ListTag();
			CompoundTag entry = new CompoundTag();
			entry.putLong("seed", PressureTests.local(helper, ship, OLD_SEED).asLong());
			entry.putDouble("litres", 3000.0);
			oxygen.add(entry);
			CompoundTag saved = save(helper, ship);
			saved.put("room_oxygen", oxygen);
			ShipEntity old = load(helper, saved);
			long now = PressureTests.now(helper);
			helper.assertValueEqual(old.rooms().snapshot().entries().getFirst().old(), true, "règle gardée tant que l'O2 n'est pas partagé");
			old.rooms().tick(now);
			assertShared(helper, cell -> old.rooms().roomAt(PressureTests.local(helper, ship, cell)));
			BlockPos west = PressureTests.local(helper, ship, CUT_ROOMS.getFirst());
			BlockPos east = PressureTests.local(helper, ship, CUT_ROOMS.getLast());
			// Vidée puis relue, la grande pièce reste vide : la sauvegarde porte maintenant la règle d'aujourd'hui.
			old.rooms().setOxygen(old.rooms().roomAt(east), 0.0);
			ShipEntity again = load(helper, save(helper, old));
			again.rooms().tick(now);
			helper.assertTrue(Math.abs(again.rooms().roomAt(west).oxygen() - 250.0) < 1.0e-6, "O2 relu : " + again.rooms().roomAt(west));
			Room emptied = again.rooms().computeNow(east.asLong(), now);
			helper.assertValueEqual(emptied.oxygen(), 0.0, "O2 créé à la relecture");
		} finally {
			ship.discard();
		}
		helper.succeed();
	}

	private static CompoundTag save(GameTestHelper helper, ShipEntity ship) {
		try (ProblemReporter.ScopedCollector reporter = new ProblemReporter.ScopedCollector(SpaceCraft.LOGGER)) {
			TagValueOutput output = TagValueOutput.createWithContext(reporter, helper.getLevel().registryAccess());
			ship.saveWithoutId(output);
			return output.buildResult();
		}
	}

	private static ShipEntity load(GameTestHelper helper, CompoundTag saved) {
		ShipEntity ship = new ShipEntity(ModEntities.SHIP, helper.getLevel());
		try (ProblemReporter.ScopedCollector reporter = new ProblemReporter.ScopedCollector(SpaceCraft.LOGGER)) {
			ship.load(TagValueInput.create(reporter, helper.getLevel().registryAccess(), saved));
		}
		return ship;
	}
}
