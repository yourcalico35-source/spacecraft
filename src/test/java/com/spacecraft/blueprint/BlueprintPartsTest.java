package com.spacecraft.blueprint;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import com.spacecraft.blueprint.BlueprintFiles.Problem;
import com.spacecraft.blueprint.BlueprintSettings.Limits;
import com.spacecraft.content.block.FacingRollBlock;
import com.spacecraft.grid.construction.MultiCellBlock;
import com.spacecraft.network.payload.BlueprintContentsPayload;
import com.spacecraft.network.payload.BlueprintPreviewShowPayload;
import com.spacecraft.ship.joint.JointKind;
import com.spacecraft.ship.math.AxisRotation;
import com.spacecraft.ship.storage.ShipBlockStorage;
import io.netty.buffer.Unpooled;
import io.netty.handler.codec.DecoderException;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.UUIDUtil;
import net.minecraft.nbt.ByteArrayTag;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.IntTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Parties mobiles d'un plan (P9_DESIGN §9.12) : un plan sans partie s'écrit comme avant et la 0.3.0 lit la grille principale d'un plan qui en
 * a ; aller-retour par le disque, l'échange et le réseau ; place au repos dans les 24 orientations ; fichiers et paquets forgés, refusés ou
 * réparés ; tailles comptées sur tout le plan. Articulations de {@link TestJoints} ; les vrais blocs, la peinture et le projecteur :
 * {@code BlueprintPartGameTests}.
 */
class BlueprintPartsTest {
	private static final int TRAP_BYTES = 1 << 20;

	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	// --- Plans d'exemple --------------------------------------------------------------------------------------------

	private static ShipBlockStorage iron(BlockPos... cells) {
		ShipBlockStorage storage = new ShipBlockStorage();
		for (BlockPos cell : cells) {
			storage.setBlockState(cell, Blocks.IRON_BLOCK.defaultBlockState());
		}
		return storage;
	}

	private static ShipBlockStorage with(ShipBlockStorage storage, BlockPos pos, BlockState state) {
		storage.setBlockState(pos, state);
		return storage;
	}

	private static BlueprintData capture(ShipBlockStorage storage) {
		return BlueprintData.capture(new UUID(1L, 2L), "Bras", new UUID(3L, 4L), "Testeur", 1_234L, storage, state -> state.is(Blocks.BEACON));
	}

	/** Trois blocs de fer, une balise (ancre du plan) et un rotor vers le haut. */
	private static BlueprintData base() {
		return capture(with(with(iron(BlockPos.ZERO, new BlockPos(1, 0, 0), new BlockPos(2, 0, 0)), new BlockPos(2, 1, 0),
			Blocks.BEACON.defaultBlockState()), new BlockPos(0, 1, 0), TestJoints.facing(TestJoints.ROTOR, Direction.UP, 1)));
	}

	/** Rotor sur piston sur rotor : la tête du rotor de {@link #base} porte un grand piston, dont la tête porte un autre rotor et sa tête. */
	static BlueprintData tower() {
		ShipBlockStorage first = with(iron(new BlockPos(0, 1, 1), new BlockPos(1, 1, 1), new BlockPos(2, 1, 1), new BlockPos(1, 1, 0)),
			new BlockPos(1, 0, 1), TestJoints.facing(TestJoints.ROTOR_HEAD, Direction.UP, 1));
		BlockPos pistonPos = new BlockPos(4, 1, 1);
		BlockState piston = TestJoints.largePiston(Direction.EAST, 2);
		first.setBlockState(pistonPos, piston);
		List<MultiCellBlock.Cell> others = MultiCellBlock.secondaries(piston, pistonPos);
		assertEquals(1, others.size(), "piston de deux cases");
		first.setBlockState(others.getFirst().pos(), others.getFirst().state());
		ShipBlockStorage second = with(with(iron(new BlockPos(1, 1, 0), new BlockPos(1, 0, 0)), new BlockPos(0, 1, 0),
			TestJoints.facing(TestJoints.PISTON_HEAD, Direction.EAST, 2)), new BlockPos(2, 1, 0),
			TestJoints.facing(TestJoints.ROTOR, Direction.NORTH, 3));
		ShipBlockStorage third = with(iron(BlockPos.ZERO, new BlockPos(1, 0, 0)), new BlockPos(1, 0, 1),
			TestJoints.facing(TestJoints.ROTOR_HEAD, Direction.NORTH, 3));
		return base().withParts(List.of(
			new BlueprintPart(0, new BlockPos(0, 1, 0), new BlockPos(1, 0, 1), 0.5, new PlanGrid(first)),
			new BlueprintPart(1, pistonPos, new BlockPos(0, 1, 0), 1.25, new PlanGrid(second)),
			new BlueprintPart(2, new BlockPos(2, 1, 0), new BlockPos(1, 0, 1), -2.0, new PlanGrid(third))));
	}

	/** Tête de rotor pour {@link #base}, et {@code more} blocs de fer au-dessus d'elle. */
	private static BlueprintPart rotorPart(double value, int more) {
		ShipBlockStorage storage = with(new ShipBlockStorage(), BlockPos.ZERO, TestJoints.facing(TestJoints.ROTOR_HEAD, Direction.UP, 1));
		for (int i = 1; i <= more; i++) {
			storage.setBlockState(new BlockPos(0, i, 0), Blocks.IRON_BLOCK.defaultBlockState());
		}
		return new BlueprintPart(0, new BlockPos(0, 1, 0), BlockPos.ZERO, value, new PlanGrid(storage));
	}

	private static void assertSameGrid(PlanGrid expected, PlanGrid actual, String label) {
		assertEquals(expected.blockCount(), actual.blockCount(), label + " : blocs");
		assertEquals(expected.bounds(), actual.bounds(), label + " : boîte");
		expected.forEachBlock((x, y, z, state) -> assertEquals(state, actual.getBlockState(x, y, z), label + " : bloc " + x + ", " + y + ", " + z));
	}

	private static void assertSamePlan(BlueprintData expected, BlueprintData actual, String label) {
		assertEquals(expected.parts().size(), actual.parts().size(), label + " : parties");
		for (int index = 0; index <= expected.parts().size(); index++) {
			assertSameGrid(expected.grid(index), actual.grid(index), label + ", grille " + index);
			assertEquals(expected.restOffset(index), actual.restOffset(index), label + " : place au repos de la grille " + index);
		}
		for (int i = 0; i < expected.parts().size(); i++) {
			BlueprintPart mine = expected.parts().get(i);
			BlueprintPart theirs = actual.parts().get(i);
			assertEquals(mine.parent(), theirs.parent(), label + " : parent");
			assertEquals(mine.base(), theirs.base(), label + " : base");
			assertEquals(mine.head(), theirs.head(), label + " : tête");
			assertEquals(mine.value(), theirs.value(), label + " : valeur");
		}
		assertTrue(expected.sameAs(actual) && actual.sameAs(expected), label + " : même plan");
	}

	private static byte[] raw(CompoundTag tag) throws IOException {
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		NbtIo.write(tag, new DataOutputStream(out));
		return out.toByteArray();
	}

	private static byte[] compress(CompoundTag tag) throws IOException {
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		NbtIo.writeCompressed(tag, out);
		return out.toByteArray();
	}

	private static BlueprintData fromNetwork(byte[] bytes) {
		FriendlyByteBuf buf = new FriendlyByteBuf(Unpooled.wrappedBuffer(bytes));
		BlueprintData plan = BlueprintData.read(buf);
		assertEquals(0, buf.readableBytes(), "lu en entier");
		return plan;
	}

	// --- Format -----------------------------------------------------------------------------------------------------

	/** Codec de la 0.3.0, réécrit ici : les mêmes champs, sans la clé des parties (la peinture, facultative, n'est pas dans ces plans). */
	private record OldPlan(int version, UUID id, String name, Optional<UUID> author, String authorName, long created, BlockPos anchor,
		Optional<Direction> anchorFacing, ShipBlockStorage blocks) {
		static final Codec<OldPlan> CODEC = RecordCodecBuilder.create(instance -> instance.group(
			Codec.INT.optionalFieldOf("version", 1).forGetter(OldPlan::version),
			UUIDUtil.CODEC.fieldOf("id").forGetter(OldPlan::id),
			Codec.STRING.optionalFieldOf("name", "Plan").forGetter(OldPlan::name),
			UUIDUtil.CODEC.optionalFieldOf("author").forGetter(OldPlan::author),
			Codec.STRING.optionalFieldOf("author_name", "").forGetter(OldPlan::authorName),
			Codec.LONG.optionalFieldOf("created", 0L).forGetter(OldPlan::created),
			BlockPos.CODEC.fieldOf("anchor").forGetter(OldPlan::anchor),
			Direction.CODEC.optionalFieldOf("anchor_facing").forGetter(OldPlan::anchorFacing),
			ShipBlockStorage.CODEC.fieldOf("blocks").forGetter(OldPlan::blocks)
		).apply(instance, OldPlan::new));

		static OldPlan of(BlueprintData plan) {
			return new OldPlan(plan.version(), plan.id(), plan.name(), Optional.ofNullable(plan.author()), plan.authorName(), plan.created(), plan.anchor(),
				Optional.ofNullable(plan.anchorFacing()), plan.grid(0).storage());
		}
	}

	@Test
	void planWithoutPartsIsWrittenAsBefore() throws IOException {
		for (BlueprintData plan : List.of(base(), BlueprintDataTest.capture(BlueprintDataTest.sampleShip()))) {
			CompoundTag tag = BlueprintFiles.encode(plan);
			assertFalse(tag.contains(BlueprintData.PARTS_KEY), "pas de clé");
			assertEquals(BlueprintData.VERSION, plan.version(), "même format");
			CompoundTag old = (CompoundTag) OldPlan.CODEC.encodeStart(NbtOps.INSTANCE, OldPlan.of(plan)).getOrThrow();
			assertArrayEquals(raw(old), raw(tag), "mêmes octets que la 0.3.0");
			assertSamePlan(plan, BlueprintFiles.decode(tag, Limits.CEILING).data(), "relu");
		}
		assertEquals(3, BlueprintData.VERSION, "le format ne change pas de numéro");
	}

	@Test
	void olderVersionReadsTheMainGrid() throws IOException {
		BlueprintData plan = tower();
		CompoundTag tag = BlueprintFiles.encode(plan);
		OldPlan old = OldPlan.CODEC.parse(NbtOps.INSTANCE, tag).getOrThrow();
		assertSameGrid(plan.grid(0), new PlanGrid(old.blocks()), "0.3.0");
		assertEquals(plan.anchor(), old.anchor());
		tag.remove(BlueprintData.PARTS_KEY);
		assertArrayEquals(raw(BlueprintFiles.encode(base())), raw(tag), "clé retirée : le même plan sans partie");
		BlueprintFiles.Read read = BlueprintFiles.decode(tag, Limits.CEILING);
		assertFalse(read.repaired());
		assertSamePlan(base(), read.data(), "clé retirée");
	}

	@Test
	void roundTripKeepsNestedParts() throws IOException {
		BlueprintData plan = tower();
		assertEquals(3, plan.parts().size());
		assertEquals(BlockPos.ZERO, plan.restOffset(0));
		assertEquals(new BlockPos(-1, 2, -1), plan.restOffset(1), "tête du rotor posée sur sa base");
		assertEquals(new BlockPos(4, 2, 0), plan.restOffset(2), "piston sur le rotor");
		assertEquals(new BlockPos(5, 3, -2), plan.restOffset(3), "rotor sur le piston");

		CompoundTag tag = BlueprintFiles.encode(plan);
		BlueprintFiles.Read disk = BlueprintFiles.decode(tag, Limits.CEILING);
		assertFalse(disk.repaired(), "disque : rien de réparé");
		assertSamePlan(plan, disk.data(), "disque");
		assertArrayEquals(raw(tag), raw(BlueprintFiles.encode(disk.data())), "disque : réécrit à l'identique");
		BlueprintFiles.Read transfer = BlueprintFiles.decodeTransfer(BlueprintFiles.encodeTransfer(plan));
		assertFalse(transfer.repaired(), "échange : rien de réparé");
		assertSamePlan(plan, transfer.data(), "échange");
		BlueprintData network = fromNetwork(plan.networkBytes());
		assertSamePlan(plan, network, "réseau");
		assertArrayEquals(plan.networkBytes(), network.networkBytes(), "réseau : réécrit à l'identique");
		assertSamePlan(base(), fromNetwork(base().networkBytes()), "réseau, sans partie");
	}

	@Test
	void copiesKeepTheParts() {
		BlueprintData plan = tower();
		assertSame(plan.parts(), plan.withId(UUID.randomUUID()).parts());
		assertSame(plan.parts(), plan.withAuthor(UUID.randomUUID(), "Autre").parts());
		assertThrows(UnsupportedOperationException.class, () -> plan.parts().clear());
	}

	/** Une partie de plus, ou un seul détail d'une partie : un autre plan, que {@link SharedPlans} ne confond pas avec le premier. */
	@Test
	void sameAsSeesTheParts() {
		BlueprintData none = base();
		BlueprintData one = none.withParts(List.of(rotorPart(0.5, 3)));
		assertTrue(one.sameAs(none.withParts(List.of(rotorPart(0.5, 3)))), "parties égales");
		for (BlueprintData other : List.of(none, none.withParts(List.of(rotorPart(0.75, 3))), none.withParts(List.of(rotorPart(0.5, 4))))) {
			assertFalse(one.sameAs(other), "autre partie : " + other);
			assertFalse(other.sameAs(one), "autre partie : " + other);
		}
		UUID id = UUID.randomUUID();
		BlueprintData shared = SharedPlans.intern(none.withId(id));
		BlueprintData withPart = SharedPlans.intern(one.withId(id));
		assertNotSame(shared, withPart, "plan réécrit sans ses parties par une version plus ancienne");
		assertSame(withPart, SharedPlans.intern(none.withParts(List.of(rotorPart(0.5, 3))).withId(id)), "même plan : même instance");
	}

	/** Dans les 24 orientations d'une base et les 24 rotations du plan, la tête au repos est dans la case devant sa base. */
	@Test
	void headRestsInFrontOfItsBase() {
		for (JointKind kind : JointKind.values()) {
			for (Direction facing : Direction.values()) {
				for (int roll = 0; roll < 4; roll++) {
					BlockState baseState = switch (kind) {
						case ROTOR -> TestJoints.facing(TestJoints.ROTOR, facing, roll);
						case HINGE -> TestJoints.facing(TestJoints.HINGE, facing, roll);
						case PISTON -> TestJoints.facing(TestJoints.PISTON, facing, roll);
					};
					BlockPos base = new BlockPos(1, 1, 1);
					BlockPos head = new BlockPos(2, 0, 3);
					BlueprintData plan = capture(with(iron(BlockPos.ZERO), base, baseState)).withParts(List.of(new BlueprintPart(0, base, head, 0.0,
						new PlanGrid(with(iron(BlockPos.ZERO), head, TestJoints.facing(TestJoints.head(kind), facing, roll))))));
					for (AxisRotation rotation : AxisRotation.ALL) {
						BlueprintTransform main = new BlueprintTransform(new BlockPos(7, 60, -9), rotation, new BlockPos(3, -1, 2));
						BlueprintTransform part = plan.atRest(1, main);
						assertEquals(main.toGrid(base).relative(rotation.apply(facing)), part.toGrid(head), () -> kind + " vers " + facing + ", rotation " + rotation.index());
						assertEquals(rotation, part.rotation());
						BlockState turnedHead = new ProjectedPlan(plan, 1, part, part).cellAt(part.toGrid(head)).projected();
						BlockState turnedBase = new ProjectedPlan(plan, main).cellAt(main.toGrid(base)).projected();
						assertEquals(FacingRollBlock.orientation(turnedBase), FacingRollBlock.orientation(turnedHead), "tête et base tournées ensemble");
					}
				}
			}
		}
	}

	@Test
	void sizesCountEveryGrid() throws IOException {
		BlueprintData plan = tower();
		int blocks = 0;
		int sections = 0;
		for (int index = 0; index <= 3; index++) {
			blocks += plan.grid(index).blockCount();
			sections += plan.grid(index).sectionCount();
		}
		assertEquals(5, plan.blockCount(), "grille principale");
		assertEquals(1, plan.sectionCount(), "grille principale");
		assertEquals(blocks, plan.totalBlockCount());
		assertEquals(sections, plan.totalSectionCount());
		assertEquals(blocks, plan.info().blocks(), "nombre annoncé");
		assertEquals(base().blockCount(), base().info().blocks(), "plan sans partie : inchangé");
		assertTrue(new Limits(blocks, sections).fits(plan));
		assertFalse(new Limits(blocks - 1, sections).fits(plan));
		assertFalse(new Limits(blocks, sections - 1).fits(plan));

		CompoundTag tag = BlueprintFiles.encode(plan);
		assertSamePlan(plan, BlueprintFiles.decode(tag, new Limits(blocks, sections)).data(), "juste à la limite");
		assertEquals(Problem.TOO_MANY_BLOCKS, problemOf(tag, new Limits(blocks - 1, sections)));
		assertEquals(Problem.TOO_SPREAD, problemOf(tag, new Limits(blocks, sections - 1)));
	}

	/** La projection d'une partie ne montre que ses blocs. */
	@Test
	void projectionOfAPartReadsItsGrid() {
		BlueprintData plan = tower();
		for (int index = 0; index <= 3; index++) {
			BlueprintTransform rest = plan.atRest(index, BlueprintTransform.IDENTITY);
			ProjectedPlan projection = new ProjectedPlan(plan, index, rest, rest);
			assertSame(plan.grid(index), projection.grid());
			int[] cells = {0};
			projection.forEachCell((pos, cell) -> {
				cells[0]++;
				assertEquals(cell, projection.cellAt(pos));
			});
			assertEquals(plan.grid(index).blockCount(), cells[0], "grille " + index);
		}
		assertSame(plan.grid(0), new ProjectedPlan(plan, BlueprintTransform.IDENTITY).grid(), "projection habituelle : grille principale");
	}

	// --- Plans refusés ou réparés ---------------------------------------------------------------------------------

	private static Problem problemOf(CompoundTag tag, Limits limits) {
		return assertThrows(BlueprintFiles.PlanFileException.class, () -> BlueprintFiles.decode(tag, limits)).problem();
	}

	/** Refusé par les trois chemins : fichier, envoi, copie d'un projecteur ; toujours avec un message court. */
	private static void assertRefused(Problem problem, CompoundTag tag, String label) throws IOException {
		BlueprintFiles.PlanFileException disk = assertThrows(BlueprintFiles.PlanFileException.class, () -> BlueprintFiles.decode(tag, Limits.CEILING), label);
		assertEquals(problem, disk.problem(), label + " : fichier");
		assertTrue(disk.getMessage().length() < 300, label + " : message court");
		byte[] bytes = compress(tag);
		assertTrue(bytes.length <= 64 << 10, label + " : " + bytes.length + " octets");
		assertEquals(problem, assertThrows(BlueprintFiles.PlanFileException.class, () -> BlueprintFiles.decodeTransfer(bytes), label).problem(), label + " : envoi");
		DataResult<BlueprintData> projector = BlueprintData.CODEC.parse(NbtOps.INSTANCE, tag);
		assertTrue(projector.resultOrPartial().isEmpty(), label + " : projecteur");
		assertTrue(projector.error().orElseThrow().message().length() < 300, label + " : message court du projecteur");
	}

	private static ListTag parts(CompoundTag plan) {
		return plan.getListOrEmpty(BlueprintData.PARTS_KEY);
	}

	private static CompoundTag part(CompoundTag plan, int rank) {
		return parts(plan).getCompoundOrEmpty(rank - 1);
	}

	private static CompoundTag firstSection(CompoundTag grid) {
		return grid.getCompoundOrEmpty("blocks").getListOrEmpty("sections").getCompoundOrEmpty(0);
	}

	/** {@link #tower}, modifiée par {@code edit}. */
	private static CompoundTag forged(Consumer<CompoundTag> edit) throws IOException {
		CompoundTag tag = BlueprintFiles.encode(tower());
		edit.accept(tag);
		return tag;
	}

	private static ListTag repeated(Tag element, int count) {
		ListTag list = new ListTag();
		for (int i = 0; i < count; i++) {
			list.add(element.copy());
		}
		return list;
	}

	@Test
	void refusesABadList() throws IOException {
		assertRefused(Problem.CORRUPT, forged(tag -> tag.put("parts", repeated(part(tag, 1), BlueprintSettings.MAX_PARTS + 1))), "33 parties");
		Map<String, Tag> lists = Map.of("tableau d'octets", new ByteArrayTag(new byte[TRAP_BYTES]), "petit tableau", new ByteArrayTag(new byte[3]),
			"texte", StringTag.valueOf("x"), "objet", new CompoundTag(), "liste de nombres", repeated(IntTag.valueOf(1), 3));
		for (Map.Entry<String, Tag> entry : lists.entrySet()) {
			assertRefused(Problem.CORRUPT, forged(tag -> tag.put("parts", entry.getValue())), entry.getKey());
		}
	}

	/** Tableau d'octets à la place d'un champ d'une partie : mêmes refus que dans la grille principale, avant tout décodage. */
	@Test
	void refusesByteArraysInPlaceOfPartFields() throws IOException {
		Map<String, BiConsumer<CompoundTag, Tag>> corrupt = Map.of(
			"base", (part, bytes) -> part.put("base", bytes),
			"head", (part, bytes) -> part.put("head", bytes),
			"palette", (part, bytes) -> firstSection(part).getCompoundOrEmpty("states").put("palette", bytes),
			"data", (part, bytes) -> firstSection(part).getCompoundOrEmpty("states").put("data", bytes),
			"pos", (part, bytes) -> firstSection(part).put("pos", bytes),
			"block_entities", (part, bytes) -> part.getCompoundOrEmpty("blocks").put("block_entities", bytes),
			"construction", (part, bytes) -> part.getCompoundOrEmpty("blocks").put("construction", bytes));
		for (Map.Entry<String, BiConsumer<CompoundTag, Tag>> entry : corrupt.entrySet()) {
			assertRefused(Problem.CORRUPT, forged(tag -> entry.getValue().accept(part(tag, 2), new ByteArrayTag(new byte[TRAP_BYTES]))), entry.getKey());
		}
		assertRefused(Problem.TOO_SPREAD, forged(tag -> part(tag, 2).getCompoundOrEmpty("blocks").put("sections", new ByteArrayTag(new byte[TRAP_BYTES]))),
			"sections");
		assertRefused(Problem.TOO_SPREAD, forged(tag -> part(tag, 2).put("paint", new ByteArrayTag(new byte[TRAP_BYTES]))), "paint");
	}

	/** Chaque grille tient seule dans les bornes, mais pas leur somme : 32 parties ne prennent pas chacune la mémoire d'un plan. */
	@Test
	void boundsAreSharedByAllGrids() throws IOException {
		Limits limits = new Limits(100, 10);
		CompoundTag sections = forged(tag -> {
			for (int rank = 1; rank <= 3; rank++) {
				part(tag, rank).getCompoundOrEmpty("blocks").put("sections", repeated(firstSection(part(tag, rank)), 4));
			}
		});
		assertEquals(Problem.TOO_SPREAD, shapeOf(sections, limits), "sections");
		assertNull(BlueprintShape.find(sections, new Limits(100, 13)), "sections : juste à la limite");

		CompoundTag palettes = forged(tag -> {
			for (int rank = 1; rank <= 3; rank++) {
				CompoundTag states = firstSection(part(tag, rank)).getCompoundOrEmpty("states");
				states.put("palette", repeated(states.getListOrEmpty("palette").getCompoundOrEmpty(0), 40));
			}
		});
		assertEquals(Problem.TOO_MANY_BLOCKS, shapeOf(palettes, limits), "états des palettes");

		CompoundTag element = new CompoundTag();
		element.putIntArray("pos", new int[] {0, 0, 0});
		element.putIntArray("colors", new int[] {1 << 30});
		element.putByteArray("runs", new byte[] {1, (byte) 0xFF, 0x1F});
		CompoundTag paint = forged(tag -> {
			for (int rank = 1; rank <= 3; rank++) {
				part(tag, rank).put("paint", repeated(element, 4));
			}
		});
		assertEquals(Problem.TOO_SPREAD, shapeOf(paint, limits), "sections peintes");
		assertNull(BlueprintShape.find(paint, new Limits(100, 12)), "sections peintes : juste à la limite");
	}

	private static Problem shapeOf(CompoundTag tag, Limits limits) {
		BlueprintShape.Defect defect = BlueprintShape.find(tag, limits);
		assertTrue(defect != null, "refusé avant décodage");
		return defect.problem();
	}

	/** Deux grilles de 32 768 blocs et plus, en quelques Kio : au-delà du plafond absolu, refusé même dans un projecteur. */
	@Test
	void refusesTooManyBlocksInTotal() throws IOException {
		BlockState iron = Blocks.IRON_BLOCK.defaultBlockState();
		ShipBlockStorage half = new ShipBlockStorage();
		for (int x = 0; x < 32; x++) {
			for (int y = 0; y < 32; y++) {
				for (int z = 0; z < 32; z++) {
					half.setBlockState(x, y, z, iron);
				}
			}
		}
		half.setBlockState(new BlockPos(0, 31, 0), TestJoints.facing(TestJoints.ROTOR, Direction.UP, 0));
		BlueprintData main = capture(half);
		ShipBlockStorage arm = new ShipBlockStorage();
		main.forEachBlock((x, y, z, state) -> arm.setBlockState(x, y, z, state));
		arm.setBlockState(BlockPos.ZERO, TestJoints.facing(TestJoints.ROTOR_HEAD, Direction.UP, 0));
		BlueprintPart part = new BlueprintPart(0, new BlockPos(0, 31, 0), BlockPos.ZERO, 0.0, new PlanGrid(arm));
		BlueprintData full = main.withParts(List.of(part));
		assertEquals(BlueprintData.HARD_MAX_BLOCKS, full.totalBlockCount());
		CompoundTag tag = BlueprintFiles.encode(full);
		assertSamePlan(full, BlueprintData.CODEC.parse(NbtOps.INSTANCE, tag).getOrThrow(), "au plafond absolu");

		arm.setBlockState(new BlockPos(0, 32, 0), iron);
		BlueprintPart larger = new BlueprintPart(0, part.base(), part.head(), 0.0, new PlanGrid(arm));
		assertThrows(IllegalArgumentException.class, () -> main.withParts(List.of(larger)));
		part(tag, 1).put("blocks", ShipBlockStorage.CODEC.encodeStart(NbtOps.INSTANCE, arm).getOrThrow());
		assertTrue(BlueprintData.CODEC.parse(NbtOps.INSTANCE, tag).resultOrPartial().isEmpty(), "un bloc de trop : refusé");
		FriendlyByteBuf buf = withoutParts(main);
		buf.writeVarInt(1);
		writePart(buf, larger);
		assertThrows(DecoderException.class, () -> BlueprintData.read(buf), "réseau");
	}

	/** Plan réparé, dont il reste les parties {@code kept} de {@link #tower} (rangs d'origine), dans cet ordre. */
	private static BlueprintData assertRepaired(Consumer<CompoundTag> edit, String label, int... kept) throws IOException {
		CompoundTag tag = forged(edit);
		BlueprintFiles.Read read = BlueprintFiles.decode(tag, Limits.CEILING);
		assertTrue(read.repaired(), label + " : signalé");
		assertTrue(BlueprintFiles.decodeTransfer(compress(tag)).repaired(), label + " : signalé à l'envoi");
		BlueprintData tower = tower();
		assertSameGrid(tower.grid(0), read.data().grid(0), label);
		assertEquals(kept.length, read.data().parts().size(), label + " : parties gardées");
		for (int i = 0; i < kept.length; i++) {
			assertSameGrid(tower.grid(kept[i]), read.data().grid(i + 1), label + ", partie " + kept[i]);
		}
		// Réécrit, le plan réparé est cohérent.
		BlueprintFiles.Read again = BlueprintFiles.decode(BlueprintFiles.encode(read.data()), Limits.CEILING);
		assertFalse(again.repaired(), label + " : réparé une fois pour toutes");
		assertSamePlan(read.data(), again.data(), label);
		return read.data();
	}

	/** Une partie incohérente est retirée avec tout ce qu'elle porte ; le reste du plan est gardé. */
	@Test
	void dropsIncoherentParts() throws IOException {
		assertRepaired(tag -> part(tag, 1).putInt("parent", -1), "parent négatif");
		assertRepaired(tag -> part(tag, 2).putInt("parent", 2), "sur elle-même", 1);
		assertRepaired(tag -> part(tag, 2).putInt("parent", 3), "cycle", 1);
		assertRepaired(tag -> part(tag, 3).putInt("parent", Integer.MAX_VALUE), "parent démesuré", 1, 2);
		assertRepaired(tag -> part(tag, 1).putIntArray("base", new int[] {1, 0, 0}), "base qui n'est pas une articulation");
		assertRepaired(tag -> part(tag, 1).putIntArray("base", new int[] {1, 1, 0}), "base absente");
		assertRepaired(tag -> part(tag, 2).putIntArray("base", new int[] {3, 1, 1}), "case secondaire du piston", 1);
		assertRepaired(tag -> part(tag, 3).putIntArray("head", new int[] {0, 0, 0}), "tête qui n'en est pas une", 1, 2);
		assertRepaired(tag -> part(tag, 3).remove("blocks"), "partie sans blocs", 1, 2);
		assertRepaired(tag -> part(tag, 3).getCompoundOrEmpty("blocks").put("sections", new ListTag()), "partie vide", 1, 2);
		assertRepaired(tag -> part(tag, 2).putString("parent", "x"), "parent illisible", 1);
		// Ramenées à leur section, ces positions retomberaient sur la base et sur la tête.
		int wrap = 1 << 26;
		assertRepaired(tag -> part(tag, 1).putIntArray("base", new int[] {wrap, 1, 0}), "base démesurée");
		assertRepaired(tag -> part(tag, 1).putIntArray("head", new int[] {1, 0, 1 - wrap}), "tête démesurée");
		assertRepaired(tag -> part(tag, 1).putIntArray("base", new int[] {Integer.MIN_VALUE, Integer.MAX_VALUE, Integer.MIN_VALUE}), "base aux bornes d'un entier");
	}

	/** Les rangs des parents suivent les retraits : une partie gardée reste sur la bonne grille. */
	@Test
	void keepsTheOtherPartsOnTheirParents() throws IOException {
		BlueprintData repaired = assertRepaired(tag -> {
			CompoundTag bad = part(tag, 1).copy();
			bad.remove("blocks");
			parts(tag).addFirst(bad);
			for (int rank = 3; rank <= 4; rank++) {
				part(tag, rank).putInt("parent", rank - 1);
			}
		}, "partie illisible en tête", 1, 2, 3);
		assertSamePlan(tower(), repaired, "décalée d'un rang");
		// La copie prend le rang 2 : le piston (parent 1) reste, le dernier rotor (parent 2) était sur elle et part avec elle.
		repaired = assertRepaired(tag -> parts(tag).add(1, part(tag, 1).copy()), "deux parties sur une base", 1, 2);
		assertEquals(1, repaired.parts().getLast().parent());
	}

	@Test
	void dropsAPartOfAnotherKind() throws IOException {
		assertRepaired(tag -> {
			ShipBlockStorage storage = with(iron(BlockPos.ZERO), new BlockPos(1, 0, 1), TestJoints.facing(TestJoints.HINGE_HEAD, Direction.NORTH, 3));
			part(tag, 3).put("blocks", ShipBlockStorage.CODEC.encodeStart(NbtOps.INSTANCE, storage).getOrThrow());
		}, "tête de charnière sur un rotor", 1, 2);
	}

	/** Blocs d'une partie hors de toute capture : retirée à la lecture d'un fichier, plan refusé à l'échange. */
	@Test
	void refusesImpossiblePartGeometry() throws IOException {
		for (BlockPos far : List.of(new BlockPos(-1, 0, 0), new BlockPos(BlueprintData.HARD_MAX_SPAN, 0, 0), new BlockPos(1 << 25, 0, 0))) {
			assertRepaired(tag -> {
				ShipBlockStorage storage = with(iron(BlockPos.ZERO, far), new BlockPos(1, 0, 1), TestJoints.facing(TestJoints.ROTOR_HEAD, Direction.NORTH, 3));
				part(tag, 3).put("blocks", ShipBlockStorage.CODEC.encodeStart(NbtOps.INSTANCE, storage).getOrThrow());
			}, "bloc en " + far.toShortString(), 1, 2);
		}
		ShipBlockStorage long_ = with(iron(new BlockPos(Limits.CEILING.maxBlocks(), 0, 0)), BlockPos.ZERO,
			TestJoints.facing(TestJoints.ROTOR_HEAD, Direction.UP, 1));
		BlueprintData stretched = base().withParts(List.of(new BlueprintPart(0, new BlockPos(0, 1, 0), BlockPos.ZERO, 0.0, new PlanGrid(long_))));
		assertEquals(Problem.BAD_GEOMETRY, assertThrows(BlueprintFiles.PlanFileException.class,
			() -> BlueprintFiles.decodeTransfer(BlueprintFiles.encodeTransfer(stretched))).problem(), "échange");
		assertFalse(BlueprintFiles.decode(BlueprintFiles.encode(stretched), Limits.CEILING).repaired(), "fichier du dossier : bornes absolues seules");
	}

	/** Valeur et orientation de la tête : corrigées sans bruit, elles ne changent pas la construction. */
	@Test
	void boundsTheValueAndTurnsTheHead() throws IOException {
		Map<Double, Double> pistons = Map.of(Double.NaN, 0.0, Double.POSITIVE_INFINITY, 0.0, 1.0e300, 10.0, -5.0, 0.0, 2.5, 2.5);
		for (Map.Entry<Double, Double> entry : pistons.entrySet()) {
			BlueprintFiles.Read read = BlueprintFiles.decode(forged(tag -> part(tag, 2).putDouble("value", entry.getKey())), Limits.CEILING);
			assertFalse(read.repaired());
			assertEquals(entry.getValue(), read.data().parts().get(1).value(), "extension " + entry.getKey());
		}
		BlueprintData turned = BlueprintFiles.decode(forged(tag -> part(tag, 1).putDouble("value", 0.5 + 4 * Math.PI)), Limits.CEILING).data();
		assertEquals(0.5, turned.parts().getFirst().value(), 1.0e-9, "deux tours de rotor en trop");
		BlueprintFiles.Read text = BlueprintFiles.decode(forged(tag -> part(tag, 1).putString("value", "x")), Limits.CEILING);
		assertEquals(0.0, text.data().parts().getFirst().value(), "valeur illisible");
		assertEquals(3, text.data().parts().size());

		CompoundTag head = forged(tag -> {
			ShipBlockStorage storage = with(iron(BlockPos.ZERO, new BlockPos(1, 0, 0)), new BlockPos(1, 0, 1),
				TestJoints.facing(TestJoints.ROTOR_HEAD, Direction.SOUTH, 0));
			part(tag, 3).put("blocks", ShipBlockStorage.CODEC.encodeStart(NbtOps.INSTANCE, storage).getOrThrow());
		});
		BlueprintFiles.Read read = BlueprintFiles.decode(head, Limits.CEILING);
		assertFalse(read.repaired());
		assertSamePlan(tower(), read.data(), "tête remise dans l'axe de sa base");
	}

	@Test
	void unknownBlockInAPartIsRepaired() throws IOException {
		CompoundTag tag = forged(plan -> {
			ListTag palette = firstSection(part(plan, 1)).getCompoundOrEmpty("states").getListOrEmpty("palette");
			for (int i = 0; i < palette.size(); i++) {
				if (palette.getCompoundOrEmpty(i).getStringOr("Name", "").equals("minecraft:iron_block")) {
					palette.getCompoundOrEmpty(i).putString("Name", "autre_mod:bloc");
				}
			}
		});
		BlueprintFiles.Read read = BlueprintFiles.decode(tag, Limits.CEILING);
		assertTrue(read.repaired(), "signalé");
		assertEquals(3, read.data().parts().size(), "partie gardée");
		assertEquals(3, read.data().grid(1).blockCount(), "fer changé en air ; restent la tête et le piston");
	}

	/** Un plan construit par le serveur ne porte jamais de partie incohérente. */
	@Test
	void withPartsIsStrict() {
		BlueprintData plan = base();
		BlueprintPart good = rotorPart(0.0, 1);
		assertEquals(1, plan.withParts(List.of(good)).parts().size());
		assertTrue(plan.withParts(List.of(good)).withParts(List.of()).sameAs(plan), "parties retirées");
		assertThrows(IllegalArgumentException.class, () -> plan.withParts(List.of(good, good)), "deux sur une base");
		assertThrows(IllegalArgumentException.class, () -> plan.withParts(List.of(new BlueprintPart(1, good.base(), good.head(), 0.0, good.grid()))), "parent absent");
		PlanGrid askew = new PlanGrid(with(iron(), BlockPos.ZERO, TestJoints.facing(TestJoints.ROTOR_HEAD, Direction.UP, 2)));
		assertThrows(IllegalArgumentException.class, () -> plan.withParts(List.of(new BlueprintPart(0, good.base(), good.head(), 0.0, askew))), "tête de travers");
	}

	// --- Réseau -----------------------------------------------------------------------------------------------------

	/** Octets réseau de {@code plan}, qui n'a pas de partie, jusqu'à leur nombre non compris. */
	private static FriendlyByteBuf withoutParts(BlueprintData plan) {
		assertTrue(plan.parts().isEmpty());
		byte[] bytes = plan.networkBytes();
		assertEquals(0, bytes[bytes.length - 1], "aucune partie : un seul octet");
		FriendlyByteBuf buf = new FriendlyByteBuf(Unpooled.buffer());
		buf.writeBytes(bytes, 0, bytes.length - 1);
		return buf;
	}

	private static void writePart(FriendlyByteBuf buf, BlueprintPart part) {
		buf.writeVarInt(part.parent());
		for (BlockPos pos : List.of(part.base(), part.head())) {
			buf.writeVarInt(pos.getX());
			buf.writeVarInt(pos.getY());
			buf.writeVarInt(pos.getZ());
		}
		buf.writeDouble(part.value());
		part.grid().storage().writeBlocks(buf);
	}

	@Test
	void networkRefusesForgedParts() {
		BlueprintPart good = rotorPart(0.5, 2);
		FriendlyByteBuf valid = withoutParts(base());
		valid.writeVarInt(1);
		writePart(valid, good);
		assertSamePlan(base().withParts(List.of(good)), BlueprintData.read(valid), "paquet écrit à la main");

		for (int count : new int[] {-1, BlueprintSettings.MAX_PARTS + 1, Integer.MAX_VALUE}) {
			FriendlyByteBuf buf = withoutParts(base());
			buf.writeVarInt(count);
			assertThrows(DecoderException.class, () -> BlueprintData.read(buf), count + " parties");
		}
		Map<String, BlueprintPart> forged = Map.of(
			"parent", new BlueprintPart(1, good.base(), good.head(), 0.0, good.grid()),
			"base", new BlueprintPart(0, new BlockPos(1 << 26, 1, 0), good.head(), 0.0, good.grid()),
			"tête", new BlueprintPart(0, good.base(), new BlockPos(0, 1, 0), 0.0, good.grid()),
			"géométrie", new BlueprintPart(0, good.base(), good.head(), 0.0, new PlanGrid(with(iron(new BlockPos(1 << 25, 0, 0)), BlockPos.ZERO,
				good.grid().getBlockState(BlockPos.ZERO)))));
		forged.forEach((label, part) -> {
			FriendlyByteBuf buf = withoutParts(base());
			buf.writeVarInt(1);
			writePart(buf, part);
			assertThrows(DecoderException.class, () -> BlueprintData.read(buf), label);
		});
		// Paquet coupé : une exception, comme pour la grille principale, jamais un plan à moitié lu.
		byte[] bytes = tower().networkBytes();
		for (int length : new int[] {bytes.length - 1, bytes.length / 2, base().networkBytes().length}) {
			FriendlyByteBuf cut = new FriendlyByteBuf(Unpooled.wrappedBuffer(bytes, 0, length));
			assertThrows(RuntimeException.class, () -> BlueprintData.read(cut), length + " octets");
		}
	}

	/** Le pire plan de l'enveloppe, réparti sur la grille principale et 32 parties, garde une marge de deux sous chaque borne d'échange. */
	@Test
	void worstPlanInPartsFitsTheTransferBounds() throws IOException {
		int grids = BlueprintSettings.MAX_PARTS + 1;
		int blocks = BlueprintSettings.MAX_BLOCKS_CEILING / grids - 1;
		int sections = BlueprintSettings.MAX_SECTIONS_CEILING / grids;
		PlanGrid shared = BlueprintTransferTest.worstPlan("part", blocks - 1, sections).grid(0);
		ShipBlockStorage main = copy(shared);
		List<BlueprintPart> parts = new ArrayList<>();
		for (int i = 0; i < BlueprintSettings.MAX_PARTS; i++) {
			BlockPos base = new BlockPos(i % 16, 0, i / 16);
			main.setBlockState(base, TestJoints.facing(TestJoints.HINGE, Direction.from3DDataValue(i % 6), i % 4));
		}
		BlueprintData plan = BlueprintData.capture(UUID.randomUUID(), "Pire plan en parties", UUID.randomUUID(), "Mesure", 0L, main, state -> false);
		assertEquals(0, main.bounds().minX() + main.bounds().minY() + main.bounds().minZ(), "cases non décalées");
		for (int i = 0; i < BlueprintSettings.MAX_PARTS; i++) {
			BlockPos base = new BlockPos(i % 16, 0, i / 16);
			BlockState baseState = plan.getBlockState(base);
			parts.add(new BlueprintPart(0, base, new BlockPos(5, 5, 5), 1.0, new PlanGrid(with(copy(shared), new BlockPos(5, 5, 5),
				FacingRollBlock.withOrientation(TestJoints.HINGE_HEAD.defaultBlockState(), FacingRollBlock.orientation(baseState))))));
		}
		BlueprintData worst = plan.withParts(parts);
		assertTrue(Limits.CEILING.fits(worst), "dans l'enveloppe : " + worst.totalBlockCount() + " blocs, " + worst.totalSectionCount() + " sections");
		assertTrue(worst.totalBlockCount() > BlueprintSettings.MAX_BLOCKS_CEILING * 9 / 10 && worst.totalSectionCount() > BlueprintSettings.MAX_SECTIONS_CEILING * 9 / 10,
			"près de l'enveloppe : " + worst.totalBlockCount() + " blocs, " + worst.totalSectionCount() + " sections");
		byte[] bytes = BlueprintFiles.encodeTransfer(worst);
		NbtAccounter accounter = NbtAccounter.create(Long.MAX_VALUE);
		NbtIo.readCompressed(new ByteArrayInputStream(bytes), accounter);
		int network = worst.networkBytes().length;
		System.out.printf("[BlueprintPartsTest] pire plan en %d parties : %d blocs, %d sections, %d octets compressés, NBT compté %d octets, réseau %d octets%n",
			worst.parts().size(), worst.totalBlockCount(), worst.totalSectionCount(), bytes.length, accounter.getUsage(), network);
		assertTrue(bytes.length * 2L <= BlueprintFiles.TRANSFER_MAX_BYTES, "échange : " + bytes.length);
		assertTrue(accounter.getUsage() * 2L <= BlueprintFiles.TRANSFER_READ_QUOTA, "quota du NBT : " + accounter.getUsage());
		assertTrue(network * 2L <= BlueprintContentsPayload.MAX_SIZE && network * 2L <= BlueprintPreviewShowPayload.MAX_SIZE
			&& network * 2L <= BlueprintSettings.previewBytes, "paquets : " + network);
		assertTrue(BlueprintContentsPayload.fits(worst) && BlueprintPreviewShowPayload.fits(worst), "envoyé");
		assertSamePlan(worst, BlueprintFiles.decodeTransfer(bytes).data(), "échange");
		assertSamePlan(worst, fromNetwork(worst.networkBytes()), "réseau");
	}

	// --- Capture ----------------------------------------------------------------------------------------------------

	/** Grille recopiée dans les 24 rotations : chaque bloc tourné, à sa place, coin de la boîte en (0, 0, 0). */
	@Test
	void capturedGridTurnsWithItsBlocks() {
		ShipBlockStorage source = with(with(iron(new BlockPos(-3, 7, 2), new BlockPos(-3, 8, 2), new BlockPos(-3, 8, 5)), new BlockPos(1, 8, 5),
			TestJoints.facing(TestJoints.HINGE, Direction.EAST, 3)), new BlockPos(-3, 7, 3),
			Blocks.OAK_LOG.defaultBlockState().setValue(BlockStateProperties.AXIS, Direction.Axis.Z));
		for (AxisRotation rotation : AxisRotation.ALL) {
			BlueprintData.Captured captured = BlueprintData.captureGrid(source, rotation);
			assertEquals(source.blockCount(), captured.blocks().blockCount(), "blocs, rotation " + rotation.index());
			PlanGrid grid = new PlanGrid(captured.blocks());
			assertEquals(BlockPos.ZERO, new BlockPos(grid.bounds().minX(), grid.bounds().minY(), grid.bounds().minZ()), "coin, rotation " + rotation.index());
			source.forEachBlock((x, y, z, state) -> assertEquals(BlueprintData.rotate(state, rotation), grid.getBlockState(captured.cell(new BlockPos(x, y, z))),
				"bloc " + x + ", " + y + ", " + z + ", rotation " + rotation.index()));
		}
	}

	/** Un seul bloc qu'il faudrait coucher suffit : pas de grille, plutôt qu'une grille à qui il manque un bloc. */
	@Test
	void unturnableBlockRefusesTheWholeGrid() {
		ShipBlockStorage source = with(iron(BlockPos.ZERO, new BlockPos(2, 0, 0)), new BlockPos(1, 0, 0),
			Blocks.FURNACE.defaultBlockState().setValue(BlockStateProperties.HORIZONTAL_FACING, Direction.NORTH));
		for (AxisRotation rotation : AxisRotation.ALL) {
			boolean lying = rotation.apply(Direction.NORTH).getAxis().isVertical();
			assertEquals(lying, BlueprintData.captureGrid(source, rotation) == null, "rotation " + rotation.index());
		}
		assertThrows(IllegalArgumentException.class, () -> BlueprintData.captureGrid(new ShipBlockStorage(), AxisRotation.IDENTITY), "rien à copier");
	}

	/** Chevauchement au repos : une case commune, entre une partie et la grille principale ou entre deux parties ; des boîtes sécantes ne suffisent pas. */
	@Test
	void overlapAtRestNeedsASharedCell() {
		assertFalse(base().overlapsAtRest(), "sans partie");
		assertFalse(tower().overlapsAtRest(), "tour");
		// Bras qui redescend à côté de la base : case (1, 1, 0) du plan, libre, puis (2, 1, 0), la balise.
		ShipBlockStorage arm = with(iron(new BlockPos(1, 1, 0), new BlockPos(1, 0, 0)), new BlockPos(0, 1, 0),
			TestJoints.facing(TestJoints.ROTOR_HEAD, Direction.UP, 1));
		BlueprintPart beside = new BlueprintPart(0, new BlockPos(0, 1, 0), new BlockPos(0, 1, 0), 0.0, new PlanGrid(arm));
		assertFalse(base().withParts(List.of(beside)).overlapsAtRest(), "boîtes sécantes, aucune case commune");
		ShipBlockStorage longer = with(copy(beside.grid()), new BlockPos(2, 0, 0), Blocks.IRON_BLOCK.defaultBlockState());
		assertTrue(base().withParts(List.of(new BlueprintPart(0, beside.base(), beside.head(), 0.0, new PlanGrid(longer)))).overlapsAtRest(),
			"bras dans la balise");

		// Deux rotors à deux cases l'un de l'autre, dont les bras se rejoignent au milieu.
		BlueprintData two = capture(with(with(iron(new BlockPos(1, 0, 0)), BlockPos.ZERO, TestJoints.facing(TestJoints.ROTOR, Direction.UP, 0)),
			new BlockPos(2, 0, 0), TestJoints.facing(TestJoints.ROTOR, Direction.UP, 0)));
		BlockState head = TestJoints.facing(TestJoints.ROTOR_HEAD, Direction.UP, 0);
		BlueprintPart left = new BlueprintPart(0, BlockPos.ZERO, BlockPos.ZERO, 0.0, new PlanGrid(with(iron(new BlockPos(1, 0, 0)), BlockPos.ZERO, head)));
		BlueprintPart right = new BlueprintPart(0, new BlockPos(2, 0, 0), new BlockPos(1, 0, 0), 0.0,
			new PlanGrid(with(iron(BlockPos.ZERO), new BlockPos(1, 0, 0), head)));
		assertFalse(two.withParts(List.of(left)).overlapsAtRest(), "bras gauche seul");
		assertFalse(two.withParts(List.of(right)).overlapsAtRest(), "bras droit seul");
		assertTrue(two.withParts(List.of(left, right)).overlapsAtRest(), "bras l'un dans l'autre");
	}

	private static ShipBlockStorage copy(PlanGrid grid) {
		ShipBlockStorage copy = new ShipBlockStorage();
		grid.forEachBlock((x, y, z, state) -> copy.setBlockState(x, y, z, state));
		return copy;
	}
}
