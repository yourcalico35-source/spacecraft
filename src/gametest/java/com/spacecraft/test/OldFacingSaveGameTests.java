package com.spacecraft.test;

import com.spacecraft.SpaceCraft;
import com.spacecraft.blueprint.BlueprintData;
import com.spacecraft.blueprint.BlueprintTransform;
import com.spacecraft.blueprint.ProjectedPlan;
import com.spacecraft.blueprint.ProjectionCompare;
import com.spacecraft.content.block.FacingRollBlock;
import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.block.multicell.FacingRotation;
import com.spacecraft.logic.SensorBlockEntity;
import com.spacecraft.logic.SensorBox;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.assembly.LocalMapping;
import com.spacecraft.ship.assembly.MergeService;
import com.spacecraft.ship.assembly.ShipDisassembler;
import com.spacecraft.ship.assembly.ShipOperationResult;
import com.spacecraft.ship.grid.ShipBlockEntityHost;
import com.spacecraft.ship.math.AxisRotation;
import com.spacecraft.ship.storage.ShipBlockStorage;
import java.util.ArrayList;
import io.netty.buffer.Unpooled;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.joml.Vector3d;

/**
 * Sauvegardes d'avant le roulis (FACING_ROLL_DESIGN) : le monde du joueur doit garder ses blocs, vaisseaux et plans tels quels.
 * Même motif que {@link OldMachineSaveGameTests} : NBT encodé, entrées de palette réécrites comme les écrivait main (sans
 * {@code roll}), puis relu.
 * <ul>
 *   <li>Stockage de vaisseau (34 blocs × 6 faces) : relu au roulis 0, rotation du modèle = celle d'avant ({@code FacingRotation#of}) ;
 *       palette de chunk : même codec des états ({@code BlockState.CODEC}, celui de {@code PalettedContainerFactory}).</li>
 *   <li>Ancien capteur face vers le haut, étendues asymétriques, NBT sans {@code frame} : à bord, la boîte est l'ancienne boîte (codée
 *       en dur), puis la même dans le monde après le désassemblage ; dans un chunk ({@code BlockEntity.loadStatic}), même boîte pour
 *       les six faces.</li>
 *   <li>Le même ancien capteur sur un vaisseau basculé, désassemblé (NBT brut, puis block entity instanciée), ou absorbé par une fusion
 *       basculée : même boîte dans le monde.</li>
 *   <li>Ancien plan (palette sans {@code roll}, sans marqueur {@code version}) : relu au roulis 0, il correspond aux blocs d'avant
 *       (transformation identité) ; projeté tourné, il tourne comme avant le roulis (aucun conflit avec les blocs construits depuis
 *       cette projection), un plan actuel tourne aussi le roulis.</li>
 * </ul>
 */
public class OldFacingSaveGameTests {
	private static final String NO_GRAVITY = TopologyTests.NO_GRAVITY;
	/** Étendues d'un ancien capteur (avant, arrière, gauche, droite, haut, bas) : toutes différentes. */
	private static final int[] OLD_EXTENTS = {5, 1, 2, 3, 4, 6};

	/** État d'avant le roulis : défaut du bloc, face {@code facing}. */
	private static BlockState legacy(Block block, Direction facing) {
		return block.defaultBlockState().setValue(SEBlock.FACING, facing);
	}

	private static Set<String> names(List<Block> blocks) {
		return blocks.stream().map(block -> BuiltInRegistries.BLOCK.getKey(block).toString()).collect(Collectors.toSet());
	}

	/**
	 * Ancien stockage de vaisseau : les 34 blocs aux 6 faces, palette sans {@code roll} ; relus au roulis 0, état identique à celui
	 * d'avant, rotation du modèle d'avant. Même chose pour une entrée de palette de chunk ({@code BlockState.CODEC}).
	 */
	@GameTest
	public void oldStatesWithoutRollReadAtRollZero(GameTestHelper helper) {
		List<Block> blocks = FacingRollGameTests.rolledBlocks();
		helper.assertValueEqual(blocks.size(), 34, "blocs à face et roulis");
		ShipBlockStorage source = new ShipBlockStorage();
		for (int i = 0; i < blocks.size(); i++) {
			for (Direction facing : Direction.values()) {
				source.setBlockState(new BlockPos(i, 0, facing.ordinal()), legacy(blocks.get(i), facing));
			}
		}
		Tag saved = ShipBlockStorage.CODEC.encodeStart(NbtOps.INSTANCE, source).getOrThrow();
		helper.assertValueEqual(removeRoll(saved, names(blocks)), blocks.size() * 6, "entrées de palette réécrites sans roll");
		ShipBlockStorage.DecodeResult result = ShipBlockStorage.decode(saved);
		helper.assertTrue(result.isComplete(), "relecture incomplète : " + result.problems());
		ShipBlockStorage storage = result.storage();
		int checked = 0;
		for (int i = 0; i < blocks.size(); i++) {
			Block block = blocks.get(i);
			for (Direction facing : Direction.values()) {
				BlockState read = storage.getBlockState(i, 0, facing.ordinal());
				String label = BuiltInRegistries.BLOCK.getKey(block).getPath() + " " + facing;
				helper.assertTrue(read == legacy(block, facing), "état relu de " + label + " : " + read);
				helper.assertValueEqual(read.getValue(SEBlock.ROLL), 0, "roulis relu de " + label);
				helper.assertValueEqual(FacingRollBlock.orientation(read), ShapeOrientation.of(FacingRotation.of(facing)), "rotation d'avant, " + label);

				// Palette de chunk : même codec des états.
				CompoundTag old = (CompoundTag) BlockState.CODEC.encodeStart(NbtOps.INSTANCE, legacy(block, facing)).getOrThrow();
				helper.assertValueEqual(removeRoll(old, names(blocks)), 1, "entrée de chunk réécrite, " + label);
				BlockState chunk = BlockState.CODEC.parse(NbtOps.INSTANCE, old).getOrThrow();
				helper.assertTrue(chunk == legacy(block, facing), "état de chunk relu de " + label + " : " + chunk);
				checked++;
			}
		}
		helper.assertValueEqual(checked, 34 * 6, "états vérifiés");
		helper.succeed();
	}

	// --- Ancien capteur -----------------------------------------------------------------------------------------

	/**
	 * Repère d'avant le roulis du capteur, codé en dur (droite, haut) : face horizontale {@code F} : droite = {@code F} tourné d'un
	 * quart de tour antihoraire, haut = haut ; face vers le bas : droite = ouest, haut = nord ; face vers le haut : droite = est,
	 * haut = nord.
	 */
	private static final Map<Direction, Direction[]> OLD_FRAME = Map.of(
		Direction.NORTH, new Direction[] {Direction.WEST, Direction.UP},
		Direction.SOUTH, new Direction[] {Direction.EAST, Direction.UP},
		Direction.WEST, new Direction[] {Direction.SOUTH, Direction.UP},
		Direction.EAST, new Direction[] {Direction.NORTH, Direction.UP},
		Direction.DOWN, new Direction[] {Direction.WEST, Direction.NORTH},
		Direction.UP, new Direction[] {Direction.EAST, Direction.NORTH});

	/** Boîte d'un ancien capteur en {@code pos} tourné vers {@code facing}, d'étendues {@code extents} (repère {@link #OLD_FRAME}). */
	private static AABB oldBox(BlockPos pos, Direction facing, int[] extents) {
		Direction right = OLD_FRAME.get(facing)[0];
		Direction up = OLD_FRAME.get(facing)[1];
		Direction[] sides = {facing, facing.getOpposite(), right.getOpposite(), right, up, up.getOpposite()};
		double[] min = {pos.getX(), pos.getY(), pos.getZ()};
		double[] max = {pos.getX() + 1.0, pos.getY() + 1.0, pos.getZ() + 1.0};
		for (int i = 0; i < sides.length; i++) {
			int axis = sides[i].getAxis().ordinal();
			if (sides[i].getAxisDirection() == Direction.AxisDirection.POSITIVE) {
				max[axis] += extents[i];
			} else {
				min[axis] -= extents[i];
			}
		}
		return new AABB(min[0], min[1], min[2], max[0], max[1], max[2]);
	}

	/** NBT d'un capteur sauvegardé avant le roulis : étendues {@code extents} dans l'ancien repère, sans {@code frame}. */
	private static CompoundTag oldSensorTag(BlockPos pos, BlockState state, int[] extents, HolderLookup.Provider registries) {
		CompoundTag tag = new SensorBlockEntity(pos, state).saveWithFullMetadata(registries);
		tag.putIntArray(SensorBlockEntity.EXTENTS_KEY, extents.clone());
		tag.remove(SensorBlockEntity.FRAME_KEY);
		return tag;
	}

	/**
	 * Ancien capteur face vers le haut à bord (palette sans {@code roll}, NBT sans {@code frame}) : au décodage, le NBT brut est mis à
	 * niveau ({@code frame} posé, étendues converties) ; la boîte hébergée est l'ancienne boîte (codée en dur), et après le
	 * désassemblage, la boîte dans le monde est la même autour du bloc.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 40)
	public void oldUpSensorKeepsItsBoxOnBoardAndInTheWorld(GameTestHelper helper) {
		BlockPos sensorLocal = new BlockPos(1, 1, 1);
		BlockState state = legacy(ModBlocks.SENSOR, Direction.UP);
		ShipBlockStorage source = new ShipBlockStorage();
		TopologyTests.box(source, new BlockPos(0, 0, 0), new BlockPos(2, 0, 2), TopologyTests.armor());
		source.setBlockState(sensorLocal, state);
		source.setBlockEntityData(sensorLocal, oldSensorTag(sensorLocal, state, OLD_EXTENTS, helper.getLevel().registryAccess()));
		Tag saved = ShipBlockStorage.CODEC.encodeStart(NbtOps.INSTANCE, source).getOrThrow();
		helper.assertValueEqual(removeRoll(saved, Set.of(BuiltInRegistries.BLOCK.getKey(ModBlocks.SENSOR).toString())), 1, "palette sans roll");
		ShipBlockStorage.DecodeResult result = ShipBlockStorage.decode(saved);
		helper.assertTrue(result.isComplete(), "relecture incomplète : " + result.problems());
		ShipBlockStorage storage = result.storage();
		helper.assertTrue(storage.getBlockState(sensorLocal.getX(), sensorLocal.getY(), sensorLocal.getZ()) == state, "capteur relu au roulis 0");
		CompoundTag upgraded = storage.getBlockEntityData(sensorLocal);
		helper.assertTrue(upgraded != null, "NBT du capteur relu");
		helper.assertValueEqual(upgraded.getIntOr(SensorBlockEntity.FRAME_KEY, 0), SensorBlockEntity.FRAME, "repère posé au décodage");
		// Ancien repère (droite = est, haut = nord) → actuel (droite = ouest, haut = sud) : gauche ↔ droite, haut ↔ bas.
		helper.assertValueEqual(Arrays.toString(upgraded.getIntArray(SensorBlockEntity.EXTENTS_KEY).orElseThrow()), "[5, 1, 3, 2, 6, 4]",
			"étendues converties");
		AABB oldLocal = oldBox(sensorLocal, Direction.UP, OLD_EXTENTS);
		helper.assertTrue(FacingRollGameTests.same(oldLocal, new AABB(-1, 0, -3, 5, 7, 8)), "ancienne boîte codée en dur : " + oldLocal);
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(3, 3, 3));
		helper.runAfterDelay(2, () -> {
			try {
				SensorBlockEntity onBoard = TopologyTests.hosted(helper, ship, sensorLocal, SensorBlockEntity.class);
				helper.assertTrue(FacingRollGameTests.same(onBoard.localBox(), oldLocal), "boîte à bord : " + onBoard.localBox() + ", ancienne " + oldLocal);
			} catch (RuntimeException | AssertionError failure) {
				ship.discard();
				throw failure;
			}
			helper.assertTrue(AxisRotation.nearest(ship.getTransform().rotation()) == AxisRotation.IDENTITY, "vaisseau droit");
			ShipOperationResult back = ShipDisassembler.disassemble(ship);
			helper.assertTrue(back.success(), "désassemblage refusé : " + back.message().getString());
			BlockPos found = null;
			for (BlockPos pos : BlockPos.betweenClosed(helper.absolutePos(new BlockPos(-2, -2, -2)), helper.absolutePos(new BlockPos(9, 9, 9)))) {
				if (helper.getLevel().getBlockState(pos).is(ModBlocks.SENSOR)) {
					found = pos.immutable();
				}
			}
			helper.assertTrue(found != null, "capteur posé par le désassemblage");
			helper.assertTrue(helper.getLevel().getBlockState(found) == state, "capteur posé tel quel : " + helper.getLevel().getBlockState(found));
			SensorBlockEntity inWorld = (SensorBlockEntity) helper.getLevel().getBlockEntity(found);
			AABB expected = oldBox(found, Direction.UP, OLD_EXTENTS);
			helper.assertTrue(FacingRollGameTests.same(inWorld.localBox(), expected), "boîte dans le monde : " + inWorld.localBox() + ", ancienne " + expected);
			helper.succeed();
		});
	}

	/**
	 * Ancien stockage de vaisseau relu : {@code source} encodé, {@code roll} retiré des entrées de palette des blocs à face et roulis
	 * ({@code rewritten} entrées attendues), puis décodé (NBT brut des capteurs mis à niveau au décodage).
	 */
	private static ShipBlockStorage decodedOld(GameTestHelper helper, ShipBlockStorage source, int rewritten) {
		Tag saved = ShipBlockStorage.CODEC.encodeStart(NbtOps.INSTANCE, source).getOrThrow();
		helper.assertValueEqual(removeRoll(saved, names(FacingRollGameTests.rolledBlocks())), rewritten, "palette sans roll");
		ShipBlockStorage.DecodeResult result = ShipBlockStorage.decode(saved);
		helper.assertTrue(result.isComplete(), "relecture incomplète : " + result.problems());
		return result.storage();
	}

	/** Vaisseau d'avant le roulis : dalle 3 × 3 d'armure, ancien capteur face vers le haut en {@code sensorLocal} (NBT sans frame). */
	private static ShipBlockStorage oldUpSensorShip(GameTestHelper helper, BlockPos sensorLocal) {
		BlockState state = legacy(ModBlocks.SENSOR, Direction.UP);
		ShipBlockStorage source = new ShipBlockStorage();
		TopologyTests.box(source, new BlockPos(0, 0, 0), new BlockPos(2, 0, 2), TopologyTests.armor());
		source.setBlockState(sensorLocal, state);
		source.setBlockEntityData(sensorLocal, oldSensorTag(sensorLocal, state, OLD_EXTENTS, helper.getLevel().registryAccess()));
		return decodedOld(helper, source, 1);
	}

	/** Boîte de l'ancien capteur à bord ({@link #oldBox}, ancien repère), vue du monde, relative au centre du capteur. */
	private static AABB oldBoxSeenFromTheWorld(ShipEntity ship, BlockPos sensorLocal) {
		AABB world = ship.getTransform().toWorldAabb(oldBox(sensorLocal, Direction.UP, OLD_EXTENTS));
		return world.move(ship.getTransform().toWorld(Vec3.atCenterOf(sensorLocal)).scale(-1.0));
	}

	/**
	 * Ancien capteur face vers le haut sur un vaisseau basculé de 90° autour de x, désassemblé deux fois : sans block entity
	 * instanciée (le désassemblage lit le NBT brut du stockage, mis à niveau au décodage) et après son instanciation. Dans les deux
	 * cas, le capteur est tourné en entier (codé en dur : face vers le sud, haut du modèle vers le bas, roulis 2) et sa boîte dans le
	 * monde est celle qu'il avait à bord (l'ancienne boîte vue du monde), autour du bloc posé.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 40)
	public void oldUpSensorKeepsItsBoxThroughATiltedDisassembly(GameTestHelper helper) {
		BlockPos sensorLocal = new BlockPos(1, 1, 1);
		BlockPos origin = new BlockPos(1, 3, 1);
		// rotateX, pas rotationX : Quaterniond#rotationX de JOML 1.10.8 écrit (sin, 0, cos, 0), un demi-tour autour de (1, 0, 1).
		Quaterniond tilt = new Quaterniond().rotateX(Math.PI / 2.0);
		ShipEntity raw = TopologyTests.spawn(helper, oldUpSensorShip(helper, sensorLocal), origin);
		raw.setPose(raw.getTransform().position(), tilt);
		// NBT brut : aucune block entity instanciée avant le désassemblage (même tick que l'apparition).
		ShipBlockEntityHost host = raw.blockEntityHost();
		if (host != null && host.isLoaded()) {
			raw.discard();
			throw helper.assertionException(Component.literal("block entities du vaisseau déjà instanciées"));
		}
		AABB area = tiltedDisassembly(helper, raw, sensorLocal, "NBT brut");
		// Blocs posés par ce désassemblage retirés : le second vaisseau se désassemble au même endroit.
		for (BlockPos pos : BlockPos.betweenClosed(BlockPos.containing(area.minX, area.minY, area.minZ), BlockPos.containing(area.maxX, area.maxY, area.maxZ))) {
			if (SpaceCraft.MOD_ID.equals(BuiltInRegistries.BLOCK.getKey(helper.getLevel().getBlockState(pos).getBlock()).getNamespace())) {
				helper.getLevel().setBlock(pos, Blocks.AIR.defaultBlockState(), Block.UPDATE_ALL);
			}
		}
		ShipEntity loaded = TopologyTests.spawn(helper, oldUpSensorShip(helper, sensorLocal), origin);
		try {
			loaded.setPose(loaded.getTransform().position(), tilt);
			SensorBlockEntity onBoard = TopologyTests.hosted(helper, loaded, sensorLocal, SensorBlockEntity.class);
			AABB oldLocal = oldBox(sensorLocal, Direction.UP, OLD_EXTENTS);
			helper.assertTrue(FacingRollGameTests.same(onBoard.localBox(), oldLocal), "boîte à bord : " + onBoard.localBox() + ", ancienne " + oldLocal);
		} catch (RuntimeException | AssertionError failure) {
			loaded.discard();
			throw failure;
		}
		tiltedDisassembly(helper, loaded, sensorLocal, "block entity instanciée");
		helper.succeed();
	}

	/** Désassemble {@code ship} et vérifie le capteur posé ; rend la zone fouillée (boîte du vaisseau élargie d'un bloc). */
	private static AABB tiltedDisassembly(GameTestHelper helper, ShipEntity ship, BlockPos sensorLocal, String label) {
		AxisRotation rotation = AxisRotation.nearest(ship.getTransform().rotation());
		label = label + " (" + rotation + ")";
		AABB expected = oldBoxSeenFromTheWorld(ship, sensorLocal);
		AABB area = ship.getWorldBounds().inflate(1.0);
		ShipOperationResult back = ShipDisassembler.disassemble(ship);
		helper.assertTrue(back.success(), label + " : désassemblage refusé : " + back.message().getString());
		BlockPos found = null;
		for (BlockPos pos : BlockPos.betweenClosed(BlockPos.containing(area.minX, area.minY, area.minZ), BlockPos.containing(area.maxX, area.maxY, area.maxZ))) {
			if (helper.getLevel().getBlockState(pos).is(ModBlocks.SENSOR)) {
				found = pos.immutable();
			}
		}
		helper.assertTrue(found != null, label + " : capteur posé par le désassemblage");
		BlockState state = helper.getLevel().getBlockState(found);
		helper.assertValueEqual(FacingRollBlock.orientation(state), ShapeOrientation.UP_SOUTH.then(rotation), label + " : orientation basculée");
		helper.assertValueEqual(FacingRollBlock.orientation(state), ShapeOrientation.SOUTH_DOWN, label + " : face vers le sud, haut vers le bas");
		helper.assertValueEqual(state.getValue(SEBlock.ROLL), 2, label + " : roulis");
		SensorBlockEntity inWorld = (SensorBlockEntity) helper.getLevel().getBlockEntity(found);
		AABB actual = inWorld.localBox().move(Vec3.atCenterOf(found).scale(-1.0));
		helper.assertTrue(FacingRollGameTests.same(actual, expected), label + " : boîte dans le monde " + actual + ", à bord " + expected);
		return area;
	}

	/**
	 * Ancien capteur face vers le haut sur un vaisseau absorbé par une fusion basculée ({@code MergeService}, l'est de l'absorbé vers le
	 * bas du survivant), sans block entity instanciée (NBT brut) : le capteur est tourné en entier (codé en dur : face vers l'est, haut
	 * du modèle au sud) et sa boîte dans le monde est celle qu'il avait sur l'absorbé.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 40)
	public void oldUpSensorKeepsItsBoxThroughATiltedMerge(GameTestHelper helper) {
		ShipBlockStorage top = new ShipBlockStorage();
		TopologyTests.box(top, new BlockPos(0, 0, 0), new BlockPos(2, 0, 2), TopologyTests.armor());
		BlockPos up = new BlockPos(1, 1, 1);
		top.setBlockState(up, ModBlocks.MERGE_BLOCK.defaultBlockState().setValue(SEBlock.FACING, Direction.UP));
		ShipEntity s = TopologyTests.spawn(helper, top, new BlockPos(0, 2, 0));
		BlockPos sensorLocal = new BlockPos(-1, 1, 0);
		BlockState sensorState = legacy(ModBlocks.SENSOR, Direction.UP);
		ShipBlockStorage source = new ShipBlockStorage();
		source.setBlockState(BlockPos.ZERO, legacy(ModBlocks.MERGE_BLOCK, Direction.EAST));
		source.setBlockState(new BlockPos(-1, 0, 0), TopologyTests.armor());
		source.setBlockState(sensorLocal, sensorState);
		source.setBlockEntityData(sensorLocal, oldSensorTag(sensorLocal, sensorState, OLD_EXTENTS, helper.getLevel().registryAccess()));
		ShipEntity a = TopologyTests.spawn(helper, decodedOld(helper, source, 2), new BlockPos(2, 23, 2));
		AxisRotation tilt = AxisRotation.nearest(new Quaterniond().rotateZ(-Math.PI / 2.0));
		BlockPos merged = LocalMapping.merge(tilt, BlockPos.ZERO, up, Direction.UP).apply(sensorLocal);
		try {
			helper.assertTrue(!tilt.isYawOnly() && tilt.apply(Direction.EAST) == Direction.DOWN, "rotation basculée : " + tilt);
			ShipMergeGameTests.align(s, up, Direction.UP, a, BlockPos.ZERO, tilt, new Vector3d(), 0.0);
			ShipBlockEntityHost host = a.blockEntityHost();
			helper.assertTrue(host == null || !host.isLoaded(), "block entities de l'absorbé pas encore instanciées");
			AABB expected = oldBoxSeenFromTheWorld(a, sensorLocal);
			helper.assertValueEqual(MergeService.merge(s, up, a, BlockPos.ZERO), MergeService.Result.MERGED, "fusion basculée");
			BlockState state = s.getBlockState(merged);
			helper.assertTrue(state.is(ModBlocks.SENSOR), "capteur importé : " + state);
			helper.assertValueEqual(FacingRollBlock.orientation(state), ShapeOrientation.UP_SOUTH.then(tilt), "orientation basculée");
			helper.assertValueEqual(FacingRollBlock.orientation(state), ShapeOrientation.EAST_SOUTH, "face vers l'est, haut au sud");
			SensorBlockEntity sensor = TopologyTests.hosted(helper, s, merged, SensorBlockEntity.class);
			AABB actual = s.getTransform().toWorldAabb(sensor.localBox()).move(s.getTransform().toWorld(Vec3.atCenterOf(merged)).scale(-1.0));
			helper.assertTrue(FacingRollGameTests.same(actual, expected), "boîte dans le monde après la fusion " + actual + ", avant " + expected);
		} finally {
			s.discard();
			if (!a.isRemoved()) {
				a.discard();
			}
		}
		helper.succeed();
	}

	/**
	 * Ancien capteur dans un chunk ({@code BlockEntity.loadStatic}, chemin de la relecture d'un chunk ; sans {@code frame}) : même
	 * boîte qu'avant le roulis pour les six faces (seule la face vers le haut change de repère).
	 */
	@GameTest
	public void oldSensorInAChunkKeepsItsBoxForTheSixFaces(GameTestHelper helper) {
		BlockPos relative = new BlockPos(2, 2, 2);
		BlockPos pos = helper.absolutePos(relative);
		HolderLookup.Provider registries = helper.getLevel().registryAccess();
		for (Direction facing : Direction.values()) {
			BlockState state = legacy(ModBlocks.SENSOR, facing);
			helper.setBlock(relative, state);
			BlockEntity loaded = BlockEntity.loadStatic(pos, state, oldSensorTag(pos, state, OLD_EXTENTS, registries), registries);
			helper.assertTrue(loaded instanceof SensorBlockEntity, "capteur relu : " + loaded);
			SensorBlockEntity sensor = (SensorBlockEntity) loaded;
			AABB expected = oldBox(pos, facing, OLD_EXTENTS);
			helper.assertTrue(FacingRollGameTests.same(sensor.localBox(), expected), facing + " : boîte " + sensor.localBox() + ", ancienne " + expected);
			for (int i = 0; i < SensorBox.COUNT; i++) {
				if (facing != Direction.UP) {
					helper.assertValueEqual(sensor.extent(i), OLD_EXTENTS[i], facing + " : étendue " + i + " inchangée");
				}
			}
			// Sauvegardé à nouveau : repère posé, relu tel quel (pas de seconde conversion).
			CompoundTag again = sensor.saveWithFullMetadata(registries);
			helper.assertValueEqual(again.getIntOr(SensorBlockEntity.FRAME_KEY, 0), SensorBlockEntity.FRAME, facing + " : repère écrit");
			SensorBlockEntity reread = (SensorBlockEntity) BlockEntity.loadStatic(pos, state, again, registries);
			helper.assertTrue(FacingRollGameTests.same(reread.localBox(), expected), facing + " : boîte relue une seconde fois " + reread.localBox());
		}
		helper.succeed();
	}

	// --- Ancien plan --------------------------------------------------------------------------------------------

	/**
	 * Ancien plan (les 34 blocs aux 6 faces, palette sans {@code roll}) : relu au roulis 0 ; à transformation identité, chaque case
	 * correspond au bloc d'avant ; un bloc de même face à un autre roulis est en conflit (le roulis est comparé).
	 */
	@GameTest
	public void oldBlueprintReadsAtRollZeroAndMatchesOldBlocks(GameTestHelper helper) {
		List<Block> blocks = FacingRollGameTests.rolledBlocks();
		ShipBlockStorage source = new ShipBlockStorage();
		for (int i = 0; i < blocks.size(); i++) {
			for (Direction facing : Direction.values()) {
				source.setBlockState(new BlockPos(i, 0, facing.ordinal()), legacy(blocks.get(i), facing));
			}
		}
		BlueprintData plan = BlueprintData.capture(UUID.randomUUID(), "Ancien plan", null, "", 0L, source, state -> false);
		Tag saved = BlueprintData.CODEC.encodeStart(NbtOps.INSTANCE, plan).getOrThrow();
		helper.assertValueEqual(removeRoll(saved, names(blocks)), blocks.size() * 6, "entrées de palette du plan réécrites sans roll");
		BlueprintData read = BlueprintData.CODEC.parse(NbtOps.INSTANCE, saved).getOrThrow();
		helper.assertValueEqual(read.blockCount(), blocks.size() * 6, "cases du plan relues");
		for (int i = 0; i < blocks.size(); i++) {
			Block block = blocks.get(i);
			for (Direction facing : Direction.values()) {
				String label = BuiltInRegistries.BLOCK.getKey(block).getPath() + " " + facing;
				BlockState planned = read.getBlockState(i, 0, facing.ordinal());
				helper.assertTrue(planned.is(block), "case du plan : " + label + " : " + planned);
				helper.assertValueEqual(planned.getValue(SEBlock.FACING), facing, "face du plan, " + label);
				helper.assertValueEqual(planned.getValue(SEBlock.ROLL), 0, "roulis du plan, " + label);
				BlockState transformed = BlueprintData.rotate(planned, AxisRotation.IDENTITY);
				helper.assertTrue(transformed != null && BlueprintData.matches(transformed, legacy(block, facing)), "bloc d'avant reconnu, " + label);
				helper.assertTrue(!BlueprintData.matches(transformed, legacy(block, facing).setValue(SEBlock.ROLL, 1)), "autre roulis en conflit, " + label);
			}
		}
		helper.succeed();
	}

	/**
	 * Ancien plan projeté tourné (lacet de 90°, basculement de 90° autour de x, et les deux composés) : aucune case en conflit avec
	 * les blocs construits avant le roulis depuis cette projection (face tournée, roulis 0) ; codé en dur : un capteur face vers le
	 * haut reste au roulis 0 au lacet. Le même plan capturé aujourd'hui (marqueur {@code version} actuel) tourne aussi le roulis
	 * (orientation composée) : il est en conflit avec ces anciens blocs, et pas avec ceux tournés en entier. Le format survit au
	 * disque et au réseau ; un ancien plan réécrit reste sans marqueur.
	 */
	@GameTest
	public void oldBlueprintRotatesTheOldWayAndNewOneWithTheRoll(GameTestHelper helper) {
		List<Block> blocks = FacingRollGameTests.rolledBlocks();
		ShipBlockStorage source = new ShipBlockStorage();
		for (int i = 0; i < blocks.size(); i++) {
			for (Direction facing : Direction.values()) {
				source.setBlockState(new BlockPos(i, 0, facing.ordinal()), legacy(blocks.get(i), facing));
			}
		}
		BlueprintData current = BlueprintData.capture(UUID.randomUUID(), "Plan", null, "", 0L, source, state -> false);
		helper.assertValueEqual(current.version(), BlueprintData.VERSION, "plan capturé aujourd'hui : marqueur");
		CompoundTag saved = (CompoundTag) BlueprintData.CODEC.encodeStart(NbtOps.INSTANCE, current).getOrThrow();
		helper.assertValueEqual(saved.getIntOr("version", 0), BlueprintData.VERSION, "marqueur écrit sur le disque");
		// Ancien plan : écrit sans version (l'ancienne valeur par défaut, 1, était omise) et sans roll.
		CompoundTag oldTag = saved.copy();
		oldTag.remove("version");
		helper.assertValueEqual(removeRoll(oldTag, names(blocks)), blocks.size() * 6, "entrées de palette réécrites sans roll");
		BlueprintData old = BlueprintData.CODEC.parse(NbtOps.INSTANCE, oldTag).getOrThrow();
		helper.assertValueEqual(old.version(), BlueprintData.LEGACY_VERSION, "ancien plan : sans marqueur");
		helper.assertTrue(!old.sameAs(current), "formats différents : jamais la même instance partagée");
		CompoundTag rewritten = (CompoundTag) BlueprintData.CODEC.encodeStart(NbtOps.INSTANCE, old).getOrThrow();
		helper.assertTrue(!rewritten.contains("version"), "ancien plan réécrit : toujours sans marqueur");
		FriendlyByteBuf buf = new FriendlyByteBuf(Unpooled.buffer());
		old.write(buf);
		current.write(buf);
		helper.assertValueEqual(BlueprintData.read(buf).version(), BlueprintData.LEGACY_VERSION, "format de l'ancien plan après le réseau");
		helper.assertValueEqual(BlueprintData.read(buf).version(), BlueprintData.VERSION, "format du plan actuel après le réseau");
		buf.release();

		AxisRotation yaw = AxisRotation.nearest(new Quaterniond().rotationY(Math.PI / 2.0));
		AxisRotation tilt = AxisRotation.nearest(new Quaterniond().rotateX(Math.PI / 2.0));
		helper.assertTrue(yaw.isYawOnly() && tilt.apply(Direction.UP) == Direction.SOUTH, "lacet et basculement (90° autour de x)");
		// Codé en dur : au lacet, un capteur face vers le haut d'un ancien plan reste au roulis 0 ; celui d'un plan actuel prend le roulis 1.
		BlockState upSensor = old.getBlockState(blocks.indexOf(ModBlocks.SENSOR), 0, Direction.UP.ordinal());
		helper.assertTrue(upSensor.is(ModBlocks.SENSOR) && FacingRollBlock.orientation(upSensor) == ShapeOrientation.UP_SOUTH,
			"capteur face vers le haut de l'ancien plan : " + upSensor);
		helper.assertTrue(old.rotateState(upSensor, yaw) == upSensor, "ancien plan au lacet : roulis 0 gardé");
		helper.assertValueEqual(FacingRollBlock.orientation(current.rotateState(upSensor, yaw)), ShapeOrientation.UP_EAST, "plan actuel au lacet : roulis 1");
		// Codé en dur sous basculement, calculé à la main. Basculement de 90° autour de x : haut → sud, sud → bas, bas → nord, nord →
		// haut. Lacet : sud → est. Ancien plan : face tournée, roulis 0 ; plan actuel : avant et haut du modèle tournés.
		// {face du plan, rotation, ancien plan attendu, plan actuel attendu}
		Object[][] tilted = {
			// Capteur vers le haut basculé : vers le sud, roulis 0 (haut du modèle en haut) ; plan actuel : haut du modèle (sud) → bas.
			{Direction.UP, tilt, ShapeOrientation.SOUTH_UP, ShapeOrientation.SOUTH_DOWN},
			// Vers le nord basculé : vers le haut, roulis 0 (haut du modèle au sud) ; plan actuel : haut (haut) → sud, le même état.
			{Direction.NORTH, tilt, ShapeOrientation.UP_SOUTH, ShapeOrientation.UP_SOUTH},
			// Vers le sud, basculé puis lacet : vers le bas (sud → bas, le lacet garde le bas), roulis 0 (haut du modèle au nord) ;
			// plan actuel : haut (haut) → sud → est.
			{Direction.SOUTH, yaw.compose(tilt), ShapeOrientation.DOWN_NORTH, ShapeOrientation.DOWN_EAST},
			// Vers le haut, basculé puis lacet : vers l'est (haut → sud → est), roulis 0 ; plan actuel : haut du modèle (sud) → bas.
			{Direction.UP, yaw.compose(tilt), ShapeOrientation.EAST_UP, ShapeOrientation.EAST_DOWN}};
		for (Object[] entry : tilted) {
			Direction face = (Direction) entry[0];
			AxisRotation rotation = (AxisRotation) entry[1];
			BlockState planned = old.getBlockState(blocks.indexOf(ModBlocks.SENSOR), 0, face.ordinal());
			String label = "capteur vers " + face + ", " + rotation;
			BlockState oldTurned = old.rotateState(planned, rotation);
			helper.assertValueEqual(FacingRollBlock.orientation(oldTurned), (ShapeOrientation) entry[2], "ancien plan : " + label);
			helper.assertValueEqual(oldTurned.getValue(SEBlock.ROLL), 0, "ancien plan, roulis 0 : " + label);
			helper.assertValueEqual(FacingRollBlock.orientation(current.rotateState(planned, rotation)), (ShapeOrientation) entry[3], "plan actuel : " + label);
		}
		ProjectionCompare.Rules rules = new ProjectionCompare.Rules(BlockState::isAir, state -> true, state -> !state.isAir(), 0L);
		for (AxisRotation rotation : List.of(yaw, tilt, yaw.compose(tilt))) {
			BlueprintTransform transform = new BlueprintTransform(new BlockPos(1000, 100, 1000), rotation, BlockPos.ZERO);
			// Blocs construits avant le roulis depuis cette projection : face tournée, roulis 0 ; et blocs tournés en entier.
			Map<BlockPos, BlockState> oldBuilt = new HashMap<>();
			Map<BlockPos, BlockState> fullyTurned = new HashMap<>();
			old.forEachBlock((x, y, z, state) -> {
				BlockPos grid = transform.toGrid(x, y, z);
				oldBuilt.put(grid, state.setValue(SEBlock.FACING, rotation.apply(state.getValue(SEBlock.FACING))));
				fullyTurned.put(grid, FacingRollBlock.withOrientation(state, FacingRollBlock.orientation(state).then(rotation)));
			});
			ProjectionCompare.Reader oldReader = pos -> oldBuilt.getOrDefault(pos, Blocks.AIR.defaultBlockState());
			ProjectionCompare.Reader turnedReader = pos -> fullyTurned.getOrDefault(pos, Blocks.AIR.defaultBlockState());
			ProjectionCompare.Report oldPlan = ProjectionCompare.compare(new ProjectedPlan(old, transform), oldReader, rules, null);
			helper.assertValueEqual(oldPlan.total(), blocks.size() * 6, "cases de l'ancien plan, " + rotation);
			helper.assertValueEqual(oldPlan.conflicts() + oldPlan.unrotatable(), 0, "ancien plan tourné contre les anciens blocs, " + rotation);
			helper.assertValueEqual(oldPlan.built() + oldPlan.weld(), oldPlan.total(), "ancien plan : tout est construit, " + rotation);
			ProjectionCompare.Report newPlan = ProjectionCompare.compare(new ProjectedPlan(current, transform), oldReader, rules, null);
			helper.assertTrue(newPlan.conflicts() > 0, "plan actuel tourné : le roulis tourne aussi (conflits contre les anciens blocs), " + rotation);
			ProjectionCompare.Report newTurned = ProjectionCompare.compare(new ProjectedPlan(current, transform), turnedReader, rules, null);
			helper.assertValueEqual(newTurned.conflicts() + newTurned.unrotatable(), 0, "plan actuel contre les blocs tournés en entier, " + rotation);
			SpaceCraft.LOGGER.info("[FacingRoll] plan tourné {} : ancien plan {} conflit(s), plan actuel {} conflit(s) contre les anciens blocs",
				rotation, oldPlan.conflicts(), newPlan.conflicts());
		}
		helper.succeed();
	}

	// --- Palette ------------------------------------------------------------------------------------------------

	/**
	 * Retire {@code roll} des entrées de palette (NBT d'un stockage, d'un plan ou d'un état seul) des blocs {@code names}, comme les
	 * écrivait main. Renvoie le nombre d'entrées réécrites.
	 */
	static int removeRoll(Tag tag, Set<String> names) {
		return removeProperty(tag, names, "roll");
	}

	/**
	 * Retire la propriété {@code property} des entrées de palette (NBT d'un stockage, d'un plan ou d'un état seul) des blocs
	 * {@code names}, comme les écrivait une version qui ne la connaissait pas. Renvoie le nombre d'entrées réécrites.
	 */
	static int removeProperty(Tag tag, Set<String> names, String property) {
		int rewritten = 0;
		if (tag instanceof CompoundTag compound) {
			if (names.contains(compound.getStringOr("Name", "")) && compound.get("Properties") instanceof CompoundTag properties
				&& properties.contains(property)) {
				properties.remove(property);
				return 1;
			}
			for (String key : new ArrayList<>(compound.keySet())) {
				rewritten += removeProperty(compound.get(key), names, property);
			}
		} else if (tag instanceof ListTag list) {
			for (Tag element : List.copyOf(list)) {
				rewritten += removeProperty(element, names, property);
			}
		}
		return rewritten;
	}
}
