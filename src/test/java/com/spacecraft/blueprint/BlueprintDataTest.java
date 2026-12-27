package com.spacecraft.blueprint;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.ship.math.AxisRotation;
import com.spacecraft.ship.storage.ShipBlockStorage;
import io.netty.buffer.Unpooled;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Random;
import java.util.UUID;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.IronBarsBlock;
import net.minecraft.world.level.block.ObserverBlock;
import net.minecraft.world.level.block.RedstoneLampBlock;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Plans (P9_DESIGN §9.1, §18 L5.1) : normalisation des états, comparaison plan ↔ réalité d'un bloc, capture (coordonnées de
 * plan, ancre), 24 rotations, codecs disque (NBT compressé) et réseau. Blocs vanilla (registres amorcés), le projecteur étant
 * figuré par une balise.
 */
class BlueprintDataTest {
	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	private static BlockState observer(Direction facing) {
		return Blocks.OBSERVER.defaultBlockState().setValue(ObserverBlock.FACING, facing);
	}

	/** Petit vaisseau quelconque : fer, verre, observateur, escalier, lampe allumée, une balise (« projecteur »). */
	static ShipBlockStorage sampleShip() {
		ShipBlockStorage storage = new ShipBlockStorage();
		Random random = new Random(7);
		for (int i = 0; i < 300; i++) {
			storage.setBlockState(random.nextInt(20) - 30, random.nextInt(6) + 60, random.nextInt(20) + 5,
				random.nextBoolean() ? Blocks.IRON_BLOCK.defaultBlockState() : Blocks.GLASS.defaultBlockState());
		}
		storage.setBlockState(new BlockPos(-25, 62, 10), observer(Direction.EAST).setValue(ObserverBlock.POWERED, true));
		storage.setBlockState(new BlockPos(-24, 62, 10), Blocks.OAK_STAIRS.defaultBlockState().setValue(StairBlock.FACING, Direction.SOUTH));
		storage.setBlockState(new BlockPos(-23, 62, 10), Blocks.REDSTONE_LAMP.defaultBlockState().setValue(RedstoneLampBlock.LIT, true));
		storage.setBlockState(new BlockPos(-22, 61, 9), Blocks.BEACON.defaultBlockState());
		return storage;
	}

	static BlueprintData capture(ShipBlockStorage storage) {
		return BlueprintData.capture(UUID.randomUUID(), "Essai", UUID.randomUUID(), "Testeur", 1234L, storage, state -> state.is(Blocks.BEACON));
	}

	@Test
	void normalizeResetsDynamicPropertiesOnly() {
		BlockState lamp = Blocks.REDSTONE_LAMP.defaultBlockState().setValue(RedstoneLampBlock.LIT, true);
		assertFalse(BlueprintData.normalize(lamp).getValue(RedstoneLampBlock.LIT), "lampe : allumage ramené au défaut");
		BlockState door = Blocks.IRON_DOOR.defaultBlockState().setValue(DoorBlock.OPEN, true).setValue(DoorBlock.FACING, Direction.WEST);
		BlockState normalizedDoor = BlueprintData.normalize(door);
		assertFalse(normalizedDoor.getValue(DoorBlock.OPEN), "porte fermée");
		assertEquals(Direction.WEST, normalizedDoor.getValue(DoorBlock.FACING), "orientation gardée");
		BlockState powered = observer(Direction.UP).setValue(ObserverBlock.POWERED, true);
		assertEquals(observer(Direction.UP), BlueprintData.normalize(powered), "observateur : courant retiré, orientation gardée");
		BlockState stairs = Blocks.OAK_STAIRS.defaultBlockState().setValue(StairBlock.FACING, Direction.EAST);
		assertEquals(stairs, BlueprintData.normalize(stairs), "escalier inchangé");
	}

	@Test
	void matchesIgnoresDynamicAndConnectionsButNotOrientation() {
		BlockState bars = Blocks.IRON_BARS.defaultBlockState();
		BlockState connected = bars.setValue(IronBarsBlock.NORTH, true).setValue(IronBarsBlock.EAST, true);
		assertTrue(BlueprintData.matches(bars, connected), "connexions par face ignorées");
		BlockState lampOn = Blocks.REDSTONE_LAMP.defaultBlockState().setValue(RedstoneLampBlock.LIT, true);
		assertTrue(BlueprintData.matches(Blocks.REDSTONE_LAMP.defaultBlockState(), lampOn), "allumage ignoré");
		assertFalse(BlueprintData.matches(observer(Direction.EAST), observer(Direction.WEST)), "orientation différente : conflit");
		assertFalse(BlueprintData.matches(Blocks.IRON_BLOCK.defaultBlockState(), Blocks.GOLD_BLOCK.defaultBlockState()), "autre bloc");
		assertTrue(BlueprintData.matches(observer(Direction.EAST), observer(Direction.EAST).setValue(ObserverBlock.POWERED, true)), "même bloc");
	}

	@Test
	void captureTranslatesToOriginAndPicksAnchor() {
		ShipBlockStorage ship = sampleShip();
		BlueprintData plan = capture(ship);
		assertEquals(ship.blockCount(), plan.blockCount(), "tous les blocs");
		assertEquals(0, plan.bounds().minX());
		assertEquals(0, plan.bounds().minY());
		assertEquals(0, plan.bounds().minZ());
		var box = ship.bounds();
		assertNotNull(box);
		BlockPos anchor = new BlockPos(-22 - box.minX(), 61 - box.minY(), 9 - box.minZ());
		assertEquals(anchor, plan.anchor(), "ancre : la balise, en coordonnées de plan");
		assertTrue(plan.getBlockState(anchor).is(Blocks.BEACON));
		assertNull(plan.anchorFacing(), "balise sans orientation");
		// Normalisé et translaté : la lampe est éteinte, l'observateur sans courant.
		BlockPos lamp = new BlockPos(-23 - box.minX(), 62 - box.minY(), 10 - box.minZ());
		assertFalse(plan.getBlockState(lamp).getValue(RedstoneLampBlock.LIT));
		assertFalse(plan.getBlockState(lamp.west(2)).getValue(ObserverBlock.POWERED));
		ship.forEachBlock((x, y, z, state) -> assertTrue(BlueprintData.matches(plan.getBlockState(x - box.minX(), y - box.minY(), z - box.minZ()), state),
			"bloc " + x + "," + y + "," + z));

		// Sans projecteur : ancre sous le milieu de la boîte, une couche sous la plus basse.
		ShipBlockStorage plain = new ShipBlockStorage();
		plain.setBlockState(new BlockPos(10, 5, 10), Blocks.IRON_BLOCK.defaultBlockState());
		plain.setBlockState(new BlockPos(14, 5, 12), Blocks.IRON_BLOCK.defaultBlockState());
		BlueprintData noProjector = capture(plain);
		assertEquals(new BlockPos(2, -1, 1), noProjector.anchor());
		assertThrows(IllegalArgumentException.class, () -> capture(new ShipBlockStorage()), "plan vide refusé");
	}

	@Test
	void anchorIsFirstProjectorInYzxOrderWithFacing() {
		ShipBlockStorage storage = new ShipBlockStorage();
		storage.setBlockState(new BlockPos(5, 1, 0), observer(Direction.NORTH));
		storage.setBlockState(new BlockPos(0, 1, 3), observer(Direction.UP));
		storage.setBlockState(new BlockPos(9, 0, 9), Blocks.IRON_BLOCK.defaultBlockState());
		BlueprintData plan = BlueprintData.capture(UUID.randomUUID(), "x", null, "", 0L, storage, state -> state.is(Blocks.OBSERVER));
		assertEquals(new BlockPos(5, 1, 0), plan.anchor(), "plus petite couche, puis plus petit z");
		assertEquals(Direction.NORTH, plan.anchorFacing());
	}

	@Test
	void twentyFourRotationsRoundTrip() {
		BlockState[] states = {observer(Direction.EAST), Blocks.IRON_BLOCK.defaultBlockState(), Blocks.REDSTONE_LAMP.defaultBlockState(),
			Blocks.OAK_LOG.defaultBlockState().setValue(BlockStateProperties.AXIS, Direction.Axis.Z), Blocks.IRON_BARS.defaultBlockState()
			.setValue(IronBarsBlock.NORTH, true)};
		for (AxisRotation rotation : AxisRotation.ALL) {
			for (BlockState state : states) {
				BlockState turned = BlueprintData.rotate(state, rotation);
				if (state.is(Blocks.IRON_BARS) && !rotation.isYawOnly()) {
					continue;
				}
				assertNotNull(turned, state + " tourné par " + rotation);
				assertEquals(state, BlueprintData.rotate(turned, rotation.inverse()), "aller-retour " + state + " par " + rotation);
			}
			BlockState observerTurned = BlueprintData.rotate(observer(Direction.EAST), rotation);
			assertEquals(rotation.apply(Direction.EAST), observerTurned.getValue(ObserverBlock.FACING), "orientation tournée");
			BlockState stairs = Blocks.OAK_STAIRS.defaultBlockState().setValue(StairBlock.FACING, Direction.NORTH);
			BlockState stairsTurned = BlueprintData.rotate(stairs, rotation);
			assertEquals(rotation.isYawOnly(), stairsTurned != null, "escalier : tournable autour de la verticale seulement (" + rotation + ")");
		}
	}

	@Test
	void diskCodecAndCompressionRoundTrip(@TempDir Path dir) throws IOException {
		BlueprintData plan = capture(sampleShip());
		Tag encoded = BlueprintData.CODEC.encodeStart(NbtOps.INSTANCE, plan).getOrThrow();
		Path file = dir.resolve(plan.id() + ".nbt");
		NbtIo.writeCompressed((CompoundTag) encoded, file);
		assertTrue(Files.size(file) < 16384, "plan compressé : " + Files.size(file) + " octets");
		CompoundTag read = NbtIo.readCompressed(file, NbtAccounter.create(16L << 20));
		BlueprintData decoded = BlueprintData.CODEC.parse(NbtOps.INSTANCE, read).getOrThrow();
		assertSame(plan, decoded);
		assertEquals(plan.info(), decoded.info(), "métadonnées");

		// Un état dynamique glissé dans le fichier est renormalisé à la lecture.
		CompoundTag tampered = read.copy();
		ShipBlockStorage blocks = new ShipBlockStorage();
		blocks.setBlockState(BlockPos.ZERO, Blocks.REDSTONE_LAMP.defaultBlockState().setValue(RedstoneLampBlock.LIT, true));
		tampered.put("blocks", ShipBlockStorage.CODEC.encodeStart(NbtOps.INSTANCE, blocks).getOrThrow());
		BlueprintData relit = BlueprintData.CODEC.parse(NbtOps.INSTANCE, tampered).getOrThrow();
		assertFalse(relit.getBlockState(BlockPos.ZERO).getValue(RedstoneLampBlock.LIT));
		tampered.put("blocks", ShipBlockStorage.CODEC.encodeStart(NbtOps.INSTANCE, new ShipBlockStorage()).getOrThrow());
		assertTrue(BlueprintData.CODEC.parse(NbtOps.INSTANCE, tampered).isError(), "plan vide refusé à la lecture");
	}

	@Test
	void networkRoundTrip() {
		BlueprintData plan = capture(sampleShip());
		FriendlyByteBuf buf = new FriendlyByteBuf(Unpooled.buffer());
		plan.write(buf);
		BlueprintData read = BlueprintData.read(buf);
		assertEquals(0, buf.readableBytes(), "paquet entièrement lu");
		assertSame(plan, read);
		assertEquals(plan.name(), read.name());
		assertNull(read.author(), "l'UUID de l'auteur ne part pas au client");
	}

	@Test
	void namesAreSanitized() {
		assertEquals("Plan", BlueprintData.sanitizeName("  \n "));
		assertEquals("abc", BlueprintData.sanitizeName("a\u0007bc"));
		assertEquals(BlueprintData.NAME_MAX, BlueprintData.sanitizeName("x".repeat(100)).length());
		// Mise en forme de Minecraft, séparateurs de ligne Unicode, sens d'écriture forcé (audit de sécurité de la 0.3.0).
		assertEquals("cAdminfaux", BlueprintData.sanitizeName("§cAdmin\u2028\u2029\u202Efaux\u0085"));
		assertEquals("Plan", BlueprintData.sanitizeName("§\u2028"));
		assertEquals("Vaisseau d'Élodie n° 3 (été)", BlueprintData.sanitizeName("Vaisseau d'Élodie n° 3 (été)"), "nom honnête inchangé");
	}

	/** L'auteur est filtré comme le nom, vide permis, et coupé sans casser un caractère double. */
	@Test
	void authorIsSanitizedAndReplaced() {
		ShipBlockStorage storage = new ShipBlockStorage();
		storage.setBlockState(0, 0, 0, Blocks.IRON_BLOCK.defaultBlockState());
		UUID declared = UUID.randomUUID();
		BlueprintData plan = BlueprintData.capture(UUID.randomUUID(), "Plan", declared, "§kNotch\n\u2028", 5L, storage, state -> false);
		assertEquals("kNotch", plan.authorName());
		assertEquals("", BlueprintData.capture(UUID.randomUUID(), "Plan", null, "", 5L, storage, state -> false).authorName(), "sans auteur");
		String wide = BlueprintData.capture(UUID.randomUUID(), "Plan", null, "\uD83D\uDE80".repeat(80), 5L, storage, state -> false).authorName();
		assertEquals(64, wide.codePointCount(0, wide.length()));
		assertEquals("\uD83D\uDE80".repeat(64), wide);

		UUID sender = UUID.randomUUID();
		BlueprintData signed = plan.withAuthor(sender, "Envoyeur");
		assertEquals(sender, signed.author());
		assertEquals("Envoyeur", signed.authorName());
		assertEquals(plan.id(), signed.id());
		assertEquals(plan.name(), signed.name());
		assertEquals(plan.created(), signed.created());
		assertEquals(declared, plan.author(), "le plan d'origine ne change pas");
	}

	private static void assertSame(BlueprintData expected, BlueprintData actual) {
		assertEquals(expected.id(), actual.id());
		assertEquals(expected.blockCount(), actual.blockCount());
		assertEquals(expected.anchor(), actual.anchor());
		assertEquals(expected.anchorFacing(), actual.anchorFacing());
		expected.forEachBlock((x, y, z, state) -> assertEquals(state, actual.getBlockState(x, y, z), "bloc " + x + "," + y + "," + z));
	}
}
