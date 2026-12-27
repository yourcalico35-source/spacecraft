package com.spacecraft.test;

import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.spacecraft.blueprint.BlueprintData;
import com.spacecraft.blueprint.ProjectionService;
import com.spacecraft.blueprint.ProjectorBlockEntity;
import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.block.life.GasTank;
import com.spacecraft.content.block.logistics.ConveyorTubeBlock;
import com.spacecraft.content.block.multicell.Footprint;
import com.spacecraft.content.block.multicell.FootprintBlock;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.content.blockentity.life.GasTankBlockEntity;
import com.spacecraft.content.item.ConstructionSelection;
import com.spacecraft.content.item.ConstructionShortcuts;
import com.spacecraft.content.item.ConstructionToolItem;
import com.spacecraft.core.definition.BlockSuccessors;
import com.spacecraft.core.definition.ConstructionDefinition;
import com.spacecraft.core.definition.ConstructionDefinitions;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.grid.construction.ConstructionService;
import com.spacecraft.grid.construction.ConstructionState;
import com.spacecraft.grid.construction.PlayerComponentSource;
import com.spacecraft.grid.gas.GasPool;
import com.spacecraft.grid.gas.GasType;
import com.spacecraft.grid.power.PowerRatings;
import com.spacecraft.grid.staticgrid.StaticGridManager;
import com.spacecraft.network.payload.ShipInteractPayload;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.ModDataComponents;
import com.spacecraft.registry.ModItems;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.assembly.ShipAssembler;
import com.spacecraft.ship.assembly.ShipDisassembler;
import com.spacecraft.ship.assembly.ShipOperationResult;
import com.spacecraft.ship.interact.ShipInteractionService;
import com.spacecraft.ship.physics.BlockMass;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.TagParser;
import net.minecraft.network.protocol.game.ServerboundUseItemOnPacket;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructurePlaceSettings;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.jspecify.annotations.Nullable;

/**
 * Anciens blocs d'une case et leurs successeurs à la vraie taille (BLOCS_GRANDE_TAILLE_DESIGN, {@link BlockSuccessors}).
 *
 * <p>Les échantillons {@code /legacy/anciens_blocs_*} ont été écrits par la version d'avant les successeurs : un pont d'armure, les 18
 * anciens blocs orientés, remplis, nommés, groupés, avec un propriétaire, et un projecteur, sous trois formes : structure du monde, plan
 * (format 3) et vaisseau. {@code anciens_blocs.txt} en donne les états et le contenu lisibles : c'est la référence. Ils ne se
 * régénèrent pas : s'ils ne se relisent plus à l'identique, de vraies constructions sont perdues.
 */
public class SizedBlockGameTests {
	private static final String NO_GRAVITY = TopologyTests.NO_GRAVITY;
	private static final String WIDE = TopologyTests.WIDE;
	/** Les 18 anciens blocs, dans l'ordre des échantillons. */
	private static final List<String> NAMES = List.of("large_cargo_container", "oxygen_tank", "hydrogen_tank", "oxygen_hydrogen_generator",
		"hydrogen_engine", "solar_panel", "advanced_solar_panel", "medical_room", "beacon", "antenna", "ship_drill", "ship_welder", "ship_grinder",
		"missile_launcher", "gatling_turret", "missile_turret", "landing_gear", "piston");
	/** Coin du pont des échantillons (case (0, 0, 0)) dans la zone de test. */
	private static final BlockPos DECK = new BlockPos(1, 1, 1);
	/** Projecteur des échantillons, ancre du plan. */
	private static final BlockPos ANCHOR = new BlockPos(11, 1, 5);
	private static final double EPSILON = 1.0e-6;

	// --- Échantillons ---------------------------------------------------------------------------------------

	/** Un ancien bloc attendu : sa case, son état écrit, son état de construction écrit (null : aucun), son contenu (null : aucun). */
	private record Expected(String name, BlockPos cell, String state, @Nullable String construction, @Nullable CompoundTag data) {
	}

	private static InputStream resource(String name) {
		InputStream stream = SizedBlockGameTests.class.getResourceAsStream("/legacy/" + name);
		if (stream == null) {
			throw new IllegalStateException("échantillon absent : " + name);
		}
		return stream;
	}

	static CompoundTag sample(String name) {
		try (InputStream stream = resource(name)) {
			return NbtIo.readCompressed(stream, NbtAccounter.unlimitedHeap());
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}

	/** Relit {@code anciens_blocs.txt} : deux lignes par bloc, « nom @case état » puis « construction contenu ». */
	private static List<Expected> expected(GameTestHelper helper) {
		Pattern head = Pattern.compile("(\\w+) @(-?\\d+), (-?\\d+), (-?\\d+) (Block\\{.*)");
		List<Expected> blocks = new ArrayList<>();
		try (InputStream stream = resource("anciens_blocs.txt")) {
			List<String> lines = new String(stream.readAllBytes(), StandardCharsets.UTF_8).lines().toList();
			for (int i = 0; i + 1 < lines.size(); i += 2) {
				Matcher match = head.matcher(lines.get(i));
				if (!match.matches()) {
					throw new IllegalStateException("ligne illisible : " + lines.get(i));
				}
				String rest = lines.get(i + 1).strip();
				int data = rest.indexOf('{');
				String construction = (data < 0 ? rest : rest.substring(0, data)).strip();
				blocks.add(new Expected(match.group(1),
					new BlockPos(Integer.parseInt(match.group(2)), Integer.parseInt(match.group(3)), Integer.parseInt(match.group(4))), match.group(5),
					construction.startsWith("ConstructionState") ? construction : null,
					data < 0 ? null : TagParser.parseCompoundFully(rest.substring(data))));
			}
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		} catch (CommandSyntaxException e) {
			throw new IllegalStateException(e);
		}
		helper.assertValueEqual(blocks.stream().map(Expected::name).toList(), NAMES, "blocs de l'échantillon");
		return blocks;
	}

	/** Le contenu attendu est là, clé par clé (une clé nouvelle est permise, une clé perdue ou changée ne l'est pas). */
	private static void assertData(GameTestHelper helper, Expected block, @Nullable BlockEntity actual, String where) {
		if (block.data() == null) {
			helper.assertTrue(actual == null, where + " : " + block.name() + " a un contenu inattendu");
			return;
		}
		helper.assertTrue(actual != null, where + " : contenu de " + block.name() + " perdu");
		CompoundTag saved = actual.saveCustomOnly(helper.getLevel().registryAccess());
		for (String key : block.data().keySet()) {
			helper.assertValueEqual(saved.get(key), block.data().get(key), where + " : " + block.name() + ", " + key);
		}
	}

	/** Les 18 anciens blocs du monde, coin du pont en {@link #DECK} : états, contenu et, si {@code construction}, paliers. */
	private static void assertSampleInWorld(GameTestHelper helper, boolean construction, String where) {
		for (Expected block : expected(helper)) {
			BlockPos pos = DECK.offset(block.cell());
			helper.assertValueEqual(helper.getBlockState(pos).toString(), block.state(), where + " : état de " + block.name());
			assertData(helper, block, helper.getLevel().getBlockEntity(helper.absolutePos(pos)), where);
			if (construction && block.data() != null) {
				ConstructionState state = ConstructionTests.context(helper, pos).constructionState(helper.absolutePos(pos));
				helper.assertValueEqual(String.valueOf(state), String.valueOf(block.construction()), where + " : construction de " + block.name());
			}
		}
	}

	/** Retire les 18 blocs avant leur premier tick (un piston ferait sa tête, une tourelle tirerait). */
	private static void clearSample(GameTestHelper helper) {
		for (Expected block : expected(helper)) {
			helper.setBlock(DECK.offset(block.cell()), Blocks.AIR);
		}
	}

	/** Structure du monde : les 18 anciens blocs reviennent avec leurs états, leur contenu, leur nom, leurs groupes et leur propriétaire. */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, maxTicks = 40)
	public void legacyStructureLoadsUnchanged(GameTestHelper helper) {
		StructureTemplate template = new StructureTemplate();
		template.load(helper.getLevel().registryAccess().lookupOrThrow(Registries.BLOCK), sample("anciens_blocs_structure.nbt"));
		BlockPos at = helper.absolutePos(DECK);
		helper.assertTrue(template.placeInWorld(helper.getLevel(), at, at, new StructurePlaceSettings(), helper.getLevel().getRandom(), Block.UPDATE_ALL),
			"structure non posée");
		assertSampleInWorld(helper, false, "structure");
		clearSample(helper);
		helper.succeed();
	}

	/** Vaisseau : relu, puis désassemblé dans le monde, il rend les mêmes 18 blocs, contenu et paliers compris. */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, maxTicks = 40)
	public void legacyShipLoadsAndLandsUnchanged(GameTestHelper helper) {
		ShipEntity saved = TopologyTests.read(helper, sample("anciens_blocs_vaisseau.nbt"));
		for (Expected block : expected(helper)) {
			helper.assertValueEqual(saved.getBlockState(block.cell()).toString(), block.state(), "vaisseau : état de " + block.name());
			SEBlockEntity content = saved.blockEntityHost().get(block.cell());
			assertData(helper, block, content, "vaisseau");
			ConstructionState state = saved.getConstructionState(block.cell());
			if (block.data() != null) {
				helper.assertValueEqual(String.valueOf(state), String.valueOf(block.construction()), "vaisseau : construction de " + block.name());
			}
		}
		ShipEntity ship = TopologyTests.spawn(helper, saved.getStorage(), DECK);
		saved.discard();
		ShipOperationResult landed = ShipDisassembler.disassemble(ship);
		helper.assertTrue(landed.success(), "désassemblage refusé : " + landed.message().getString());
		assertSampleInWorld(helper, true, "désassemblé");
		clearSample(helper);
		helper.succeed();
	}

	/**
	 * Vieux plan : relu, il projette les 18 anciens blocs, pas leurs successeurs ; chacun se pose et se soude avec son ancienne liste,
	 * ni plus ni moins, et prend l'état du plan.
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, maxTicks = 60)
	public void legacyBlueprintBuildsTheLegacyBlocks(GameTestHelper helper) {
		BlueprintData plan = BlueprintData.CODEC.parse(NbtOps.INSTANCE, sample("anciens_blocs_plan.nbt")).getOrThrow();
		helper.assertValueEqual(plan.blockCount(), 12 * 6 + NAMES.size() + 1, "blocs du plan");
		List<Expected> blocks = expected(helper);
		Function<Expected, String> planned = block -> block.state().replaceFirst("build_stage=\\w+", "build_stage=complete");
		for (Expected block : blocks) {
			helper.assertValueEqual(plan.getBlockState(block.cell()).toString(), planned.apply(block), "plan : " + block.name());
		}
		for (int x = 0; x < 12; x++) {
			for (int z = 0; z < 6; z++) {
				helper.setBlock(DECK.offset(x, 0, z), ModBlocks.LIGHT_ARMOR_BLOCK);
			}
		}
		BlockPos projectorPos = DECK.offset(ANCHOR);
		helper.setBlock(projectorPos.east(), ModBlocks.BATTERY);
		BatteryBlockEntity battery = helper.getBlockEntity(projectorPos.east(), BatteryBlockEntity.class);
		battery.setStored(battery.capacity());
		helper.setBlock(projectorPos, ModBlocks.PROJECTOR.defaultBlockState().setValue(SEBlock.FACING, Direction.NORTH));
		ProjectorBlockEntity projector = helper.getBlockEntity(projectorPos, ProjectorBlockEntity.class);
		projector.setPlan(plan);
		ServerPlayer player = ConstructionTests.survivalPlayer(helper, new BlockPos(14, 1, 14));
		helper.runAfterDelay(3, () -> {
			try {
				helper.assertTrue(projector.isProjecting(), "projette");
				GridContext context = ConstructionTests.context(helper, projectorPos);
				PlayerComponentSource source = new PlayerComponentSource(player);
				for (Expected block : blocks) {
					BlockPos pos = helper.absolutePos(DECK.offset(block.cell()));
					Block legacy = byName(block.name());
					player.getInventory().clearContent();
					ConstructionTests.giveList(player, legacy);
					ProjectionService.Buildable buildable = ProjectionService.buildableAt(context, pos);
					helper.assertTrue(buildable != null, block.name() + " : projection non constructible");
					helper.assertTrue(ProjectionService.place(context, pos, buildable, source, player, ItemStack.EMPTY).placed(), block.name() + " : pose refusée");
					ConstructionTests.weld(context, pos, source, 5_000);
					helper.assertValueEqual(context.getBlockState(pos).toString(), planned.apply(block), "soudé : " + block.name());
					helper.assertTrue(player.getInventory().isEmpty(), block.name() + " : composants en trop, " + ConstructionTests.listOf(legacy));
				}
				projector.setPlan(null);
				clearSample(helper);
			} finally {
				ConstructionTests.remove(helper, player);
			}
			helper.succeed();
		});
	}

	// --- Couples --------------------------------------------------------------------------------------------

	private static Block byName(String name) {
		return BuiltInRegistries.BLOCK.getValue(Identifier.fromNamespaceAndPath("spacecraft", name));
	}

	private static Identifier id(Block block) {
		return BuiltInRegistries.BLOCK.getKey(block);
	}

	private static Block successorOf(String name) {
		return BlockSuccessors.successor(byName(name));
	}

	/**
	 * Les deux blocs d'un couple rendent le même objet, sous l'ancien identifiant : {@code asItem}, copie du bloc posé, pose. L'objet
	 * pose l'un ou l'autre selon que le couple est activé. Le nom du successeur dit ses dimensions.
	 */
	@GameTest(structure = WIDE, maxTicks = 40)
	public void bothBlocksOfAPairGiveTheSameItem(GameTestHelper helper) {
		helper.assertValueEqual(BlockSuccessors.legacyBlocks().stream().map(block -> id(block).getPath()).sorted().toList(), NAMES.stream().sorted().toList(),
			"couples inscrits");
		BlockPos corner = new BlockPos(1, 1, 1);
		for (String name : NAMES) {
			Block legacy = byName(name);
			Block successor = successorOf(name);
			Footprint footprint = Footprints.footprint(successor);
			int[] box = footprint.bounds(ShapeOrientation.NORTH_UP);
			helper.assertValueEqual(id(successor).getPath(),
				name + "_" + (box[3] - box[0] + 1) + "x" + (box[4] - box[1] + 1) + "x" + (box[5] - box[2] + 1), "identifiant du successeur");
			Item item = legacy.asItem();
			helper.assertValueEqual(BuiltInRegistries.ITEM.getKey(item).getPath(), name, "objet de l'ancien");
			helper.assertTrue(successor.asItem() == item, name + " : objet du successeur, " + successor.asItem());
			helper.assertTrue(BuiltInRegistries.ITEM.getOptional(id(successor)).isEmpty(), name + " : objet propre au successeur");
			helper.assertTrue(((BlockItem) item).getBlock() == (BlockSuccessors.isActive(name) ? successor : legacy), name + " : bloc posé par l'objet");
			helper.assertTrue(BlockSuccessors.predecessor(successor) == legacy, name + " : ancien du successeur");

			helper.setBlock(corner, legacy);
			assertClone(helper, corner, item, name);
			helper.setBlock(corner, Blocks.AIR);
			BlockPos main = Footprints.mainAt(successor, corner, ShapeOrientation.NORTH_UP);
			Footprints.place(helper, successor, main, ShapeOrientation.NORTH_UP);
			for (BlockPos cell : Footprints.cells(successor, main, ShapeOrientation.NORTH_UP)) {
				assertClone(helper, cell, item, name + " agrandi");
			}
			helper.setBlock(main, Blocks.AIR);
			for (BlockPos cell : Footprints.cells(successor, main, ShapeOrientation.NORTH_UP)) {
				helper.assertTrue(helper.getBlockState(cell).isAir(), name + " : case restée en " + cell.toShortString());
			}
		}
		helper.succeed();
	}

	private static void assertClone(GameTestHelper helper, BlockPos pos, Item item, String what) {
		ItemStack clone = helper.getBlockState(pos).getCloneItemStack(helper.getLevel(), helper.absolutePos(pos), false);
		helper.assertTrue(clone.is(item), what + " : copie du bloc, " + clone);
	}

	/** Démontage : chaque bloc rend sa propre liste, l'ancien l'ancienne, le nouveau la nouvelle, et disparaît en entier. */
	@GameTest(structure = WIDE, maxTicks = 40)
	public void grindingGivesEachBlockItsOwnList(GameTestHelper helper) {
		BlockPos corner = new BlockPos(1, 1, 1);
		ServerPlayer player = ConstructionTests.survivalPlayer(helper, new BlockPos(12, 1, 12));
		try {
			for (String name : NAMES) {
				helper.setBlock(corner, byName(name));
				assertGround(helper, player, corner, byName(name));
				Block successor = successorOf(name);
				BlockPos main = Footprints.mainAt(successor, corner, ShapeOrientation.NORTH_UP);
				Footprints.place(helper, successor, main, ShapeOrientation.NORTH_UP);
				// Meulé depuis sa dernière case : la liste est celle du bloc, pas de la case.
				List<BlockPos> cells = Footprints.cells(successor, main, ShapeOrientation.NORTH_UP);
				assertGround(helper, player, cells.getLast(), successor);
				for (BlockPos cell : cells) {
					helper.assertTrue(helper.getBlockState(cell).isAir(), name + " : case restée en " + cell.toShortString());
				}
			}
		} finally {
			ConstructionTests.remove(helper, player);
		}
		helper.succeed();
	}

	private static void assertGround(GameTestHelper helper, ServerPlayer player, BlockPos pos, Block block) {
		player.getInventory().clearContent();
		ConstructionTests.grind(ConstructionTests.context(helper, pos), helper.absolutePos(pos), new PlayerComponentSource(player), player, 5_000);
		helper.assertTrue(helper.getBlockState(pos).isAir(), id(block) + " : pas démonté");
		Map<Item, Integer> given = new HashMap<>();
		for (ItemStack stack : player.getInventory().getNonEquipmentItems()) {
			if (!stack.isEmpty()) {
				given.merge(stack.getItem(), stack.getCount(), Integer::sum);
			}
		}
		helper.assertValueEqual(given, ConstructionTests.listOf(block), "composants rendus par " + id(block));
	}

	/**
	 * Chiffres (plan §5, décision du joueur) : l'électricité ne change pas (panneaux, moteur, générateur : même puissance, même liste,
	 * même temps, même masse totale) ; les réservoirs doublent (contenance, liste, temps, masse).
	 */
	@GameTest
	public void powerStaysAndTanksDouble(GameTestHelper helper) {
		for (String name : List.of("solar_panel", "advanced_solar_panel", "hydrogen_engine", "oxygen_hydrogen_generator")) {
			assertFactor(helper, name, 1);
			helper.assertValueEqual(PowerRatings.maxOutputMW(successorOf(name)), PowerRatings.maxOutputMW(byName(name)), name + " : puissance");
		}
		for (String name : List.of("oxygen_tank", "hydrogen_tank")) {
			assertFactor(helper, name, 2);
			GasTank legacy = (GasTank) byName(name);
			GasTank successor = (GasTank) successorOf(name);
			helper.assertValueEqual(successor.gas(), legacy.gas(), name + " : gaz");
			helper.assertValueEqual(successor.definition().capacityLitres(), 2 * legacy.definition().capacityLitres(), name + " : contenance");
		}
		helper.succeed();
	}

	private static void assertFactor(GameTestHelper helper, String name, int factor) {
		ConstructionDefinition legacy = ConstructionDefinitions.get(byName(name));
		ConstructionDefinition successor = ConstructionDefinitions.get(successorOf(name));
		Map<Item, Integer> list = new HashMap<>(ConstructionTests.listOf(byName(name)));
		list.replaceAll((item, count) -> count * factor);
		helper.assertValueEqual(ConstructionTests.listOf(successorOf(name)), list, name + " : liste");
		helper.assertValueEqual(successor.buildSeconds(), legacy.buildSeconds() * factor, name + " : temps");
		double mass = BlockMass.whole(successorOf(name));
		helper.assertTrue(Math.abs(mass - factor * BlockMass.whole(byName(name))) < EPSILON, name + " : masse totale " + mass);
	}

	// --- Pose, pipette, sélection ---------------------------------------------------------------------------

	private static void useOnTop(ServerPlayer player, BlockPos absolute) {
		player.connection.handleUseItemOn(new ServerboundUseItemOnPacket(InteractionHand.MAIN_HAND,
			new BlockHitResult(Vec3.atCenterOf(absolute).add(0.0, 0.5, 0.0), Direction.UP, absolute, false), 1));
	}

	/**
	 * Objet du réservoir utilisé sur le sol : le nouveau réservoir se pose debout, complet, pour un objet, même en regardant vers le
	 * bas ; sous un plafond d'une case, refus sans rien prendre.
	 */
	@GameTest(maxTicks = 40)
	public void tankItemPlacesTheSizedTankOnTheGround(GameTestHelper helper) {
		BlockPos ground = new BlockPos(2, 1, 2);
		BlockPos low = new BlockPos(5, 1, 2);
		ServerPlayer player = ConstructionTests.survivalPlayer(helper, new BlockPos(4, 1, 4));
		try {
			player.snapTo(player.getX(), player.getY(), player.getZ(), 180.0F, 60.0F);
			for (String name : List.of("oxygen_tank", "hydrogen_tank")) {
				Block successor = successorOf(name);
				helper.setBlock(ground, ModBlocks.LIGHT_ARMOR_BLOCK);
				player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(byName(name), 2));
				useOnTop(player, helper.absolutePos(ground));
				BlockPos main = ground.above();
				helper.assertTrue(helper.getBlockState(main).is(successor), name + " : bloc posé, " + helper.getBlockState(main));
				ShapeOrientation orientation = FootprintBlock.orientation(helper.getBlockState(main));
				helper.assertValueEqual(orientation, ShapeOrientation.SOUTH_UP, name + " : debout, avant vers le joueur");
				Footprints.assertWhole(helper, successor, main, orientation, BuildStage.COMPLETE);
				helper.assertValueEqual(player.getMainHandItem().getCount(), 1, name + " : un objet pour un bloc");

				helper.setBlock(low, ModBlocks.LIGHT_ARMOR_BLOCK);
				helper.setBlock(low.above(2), ModBlocks.LIGHT_ARMOR_BLOCK);
				useOnTop(player, helper.absolutePos(low));
				helper.assertTrue(helper.getBlockState(low.above()).isAir(), name + " : posé sous un plafond trop bas");
				helper.assertValueEqual(player.getMainHandItem().getCount(), 1, name + " : objet pris par un refus");
				helper.setBlock(main, Blocks.AIR);
			}
		} finally {
			ConstructionTests.remove(helper, player);
		}
		helper.succeed();
	}

	/** Même objet à bord d'un vaisseau : le nouveau réservoir, debout sur le pont, deux cases, un objet. */
	@GameTest(environment = NO_GRAVITY, maxTicks = 40)
	public void tankItemPlacesTheSizedTankOnBoard(GameTestHelper helper) {
		ShipEntity ship = ShipInteractGameTests.deck(helper, 6, null, null);
		ServerPlayer player = ConstructionTests.survivalPlayer(helper, new BlockPos(1, 2, 3));
		try {
			var bounds = ship.getStorage().bounds();
			ShipInteractGameTests.attach(helper, ship, player, Vec3.atBottomCenterOf(new BlockPos(bounds.minX(), bounds.minY() + 1, bounds.minZ() + 1)),
				-90.0F, 60.0F);
			int x = bounds.minX() + 2;
			for (String name : List.of("oxygen_tank", "hydrogen_tank")) {
				Block successor = successorOf(name);
				BlockPos clicked = new BlockPos(x++, bounds.minY(), bounds.minZ() + 1);
				player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(byName(name), 2));
				ShipInteractionService.handle(player, ShipInteractGameTests.action(ship, clicked, Direction.UP, ShipInteractPayload.Action.PLACE));
				BlockPos main = clicked.above();
				BlockState placed = ship.getBlockState(main);
				helper.assertTrue(placed.is(successor), name + " : bloc posé à bord, " + placed);
				ShapeOrientation orientation = FootprintBlock.orientation(placed);
				helper.assertValueEqual(orientation, ShapeOrientation.WEST_UP, name + " : debout, avant vers le joueur");
				for (int part = 0; part < 2; part++) {
					BlockState cell = ship.getBlockState(Footprints.footprint(successor).cell(main, orientation, part));
					helper.assertTrue(Footprints.block(successor).isCell(cell, orientation, part) && BuildStage.of(cell) == BuildStage.COMPLETE,
						name + " : case " + part + " à bord, " + cell);
				}
				helper.assertValueEqual(player.getMainHandItem().getCount(), 1, name + " : un objet pour un bloc");
				TopologyTests.hosted(helper, ship, main, GasTankBlockEntity.class);
			}
		} finally {
			ConstructionTests.remove(helper, player);
			ship.discard();
		}
		helper.succeed();
	}

	/**
	 * Pipette sur un ancien bloc, sélection et raccourci enregistrés avant les successeurs : l'outil propose et pose le successeur d'un
	 * couple activé, en pose automatique ; l'ancien bloc d'un couple inactif reste proposé, avec son orientation.
	 */
	@GameTest(maxTicks = 40)
	public void oldSelectionsLeadToTheCurrentBlock(GameTestHelper helper) {
		ServerPlayer player = ConstructionTests.survivalPlayer(helper, new BlockPos(4, 1, 4));
		try {
			for (String name : NAMES) {
				Block legacy = byName(name);
				Block current = BlockSuccessors.isActive(name) ? successorOf(name) : legacy;
				helper.assertTrue(ConstructionDefinitions.isInPalette(current) && !ConstructionDefinitions.isInPalette(current == legacy ? successorOf(name) : legacy),
					name + " : un seul bloc du couple dans la palette");
				// Pipette sur un bloc posé.
				ItemStack tool = new ItemStack(ModItems.CONSTRUCTION_TOOL);
				player.setItemInHand(InteractionHand.MAIN_HAND, tool);
				ConstructionToolItem.pick(player, InteractionHand.MAIN_HAND, legacy.defaultBlockState());
				helper.assertTrue(ConstructionToolItem.selectedBlock(player.getMainHandItem()) == current, name + " : pipette sur l'ancien");
				// Sélection enregistrée, avec une face imposée que le successeur n'a pas.
				tool.set(ModDataComponents.CONSTRUCTION_SELECTION, new ConstructionSelection(id(legacy), Optional.of(Direction.EAST)));
				ConstructionSelection selection = ConstructionToolItem.selection(tool);
				helper.assertValueEqual(selection.block(), id(current), name + " : sélection relue");
				helper.assertValueEqual(selection.facing(), current == legacy ? Optional.of(Direction.EAST) : Optional.empty(), name + " : face relue");
				// Raccourci enregistré, puis raccourci créé.
				helper.assertTrue(ConstructionToolItem.selectedBlock(ConstructionShortcuts.shortcut(legacy)) == current, name + " : raccourci relu");
				player.getInventory().setItem(8, new ItemStack(ModItems.CONSTRUCTION_TOOL));
				helper.assertValueEqual(ConstructionShortcuts.create(player, 1, id(legacy)), ConstructionShortcuts.Outcome.DONE, name + " : raccourci créé");
				helper.assertTrue(ConstructionToolItem.selectedBlock(player.getInventory().getItem(1)) == current, name + " : bloc du raccourci créé");
				player.getInventory().setItem(1, ItemStack.EMPTY);
			}
			// L'outil à la vieille sélection pose bien le nouveau réservoir, en squelette, pour une unité.
			BlockPos ground = new BlockPos(2, 1, 2);
			helper.setBlock(ground, ModBlocks.LIGHT_ARMOR_BLOCK);
			ItemStack tool = new ItemStack(ModItems.CONSTRUCTION_TOOL);
			tool.set(ModDataComponents.CONSTRUCTION_SELECTION, new ConstructionSelection(id(ModBlocks.OXYGEN_TANK), Optional.of(Direction.UP)));
			player.setItemInHand(InteractionHand.MAIN_HAND, tool);
			Item first = ConstructionDefinitions.get(ModBlocks.OXYGEN_TANK_1X2X1).unit(0);
			ConstructionTests.give(player, first, 2);
			useOnTop(player, helper.absolutePos(ground));
			BlockState placed = helper.getBlockState(ground.above());
			helper.assertTrue(placed.is(ModBlocks.OXYGEN_TANK_1X2X1), "bloc posé par une vieille sélection : " + placed);
			Footprints.assertWhole(helper, ModBlocks.OXYGEN_TANK_1X2X1, ground.above(), FootprintBlock.orientation(placed), BuildStage.FRAME);
			helper.assertValueEqual(ConstructionTests.count(player, first), 1, "une unité prise");
		} finally {
			ConstructionTests.remove(helper, player);
		}
		helper.succeed();
	}

	// --- Convoyeurs et gaz ----------------------------------------------------------------------------------

	/**
	 * Convoyeurs du nouveau réservoir aux seuls ports : dos et dessous de la case du bas, dessus de celle du haut. Un tube contre
	 * chacune des dix faces, debout puis couché ; seuls trois tubes y tendent un bras, et leur réseau voit la contenance du réservoir.
	 */
	@GameTest(maxTicks = 100)
	public void sizedOxygenTankConnectsAtItsPortsOnly(GameTestHelper helper) {
		assertPorts(helper, ModBlocks.OXYGEN_TANK_1X2X1, ShapeOrientation.WEST_UP);
	}

	@GameTest(maxTicks = 100)
	public void sizedHydrogenTankConnectsAtItsPortsOnly(GameTestHelper helper) {
		assertPorts(helper, ModBlocks.HYDROGEN_TANK_1X2X1, ShapeOrientation.UP_EAST);
	}

	private static void assertPorts(GameTestHelper helper, Block block, ShapeOrientation orientation) {
		BlockPos main = new BlockPos(3, 3, 3);
		Footprints.place(helper, block, main, orientation);
		List<BlockPos> cells = Footprints.cells(block, main, orientation);
		List<BlockPos> ports = List.of(
			Footprints.outside(block, main, orientation, 0, 0, 0, Direction.SOUTH),
			Footprints.outside(block, main, orientation, 0, 0, 0, Direction.DOWN),
			Footprints.outside(block, main, orientation, 0, 1, 0, Direction.UP));
		List<BlockPos> tubes = new ArrayList<>();
		for (BlockPos cell : cells) {
			for (Direction face : Direction.values()) {
				if (!cells.contains(cell.relative(face))) {
					tubes.add(cell.relative(face));
					helper.setBlock(cell.relative(face), ModBlocks.CONVEYOR_TUBE);
				}
			}
		}
		helper.assertValueEqual(tubes.size(), 10, "faces de l'enveloppe");
		GasTank tank = (GasTank) block;
		helper.succeedWhen(() -> {
			for (BlockPos tube : tubes) {
				boolean arm = false;
				for (Direction direction : Direction.values()) {
					arm |= cells.contains(tube.relative(direction)) && helper.getBlockState(tube).getValue(ConveyorTubeBlock.PROPERTY_BY_DIRECTION.get(direction));
				}
				helper.assertValueEqual(arm, ports.contains(tube), "bras vers le réservoir depuis " + tube.toShortString());
			}
			GasPool pool = StaticGridManager.get(helper.getLevel()).gridAt(helper.absolutePos(main)).conveyorNetwork(helper.absolutePos(ports.getLast())).gas();
			helper.assertValueEqual(pool.capacity(tank.gas()), tank.definition().capacityLitres(), "contenance vue par le réseau du port du haut");
		});
	}

	/**
	 * Gaz conservé : anciens et nouveaux réservoirs côte à côte, assemblés, tournés d'un quart de tour, désassemblés. Chacun garde son
	 * type et ses litres ; ceux du nouveau dépassent la contenance de l'ancien.
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, maxTicks = 60)
	public void gasSurvivesAssemblyAndDisassembly(GameTestHelper helper) {
		for (int x = 4; x <= 9; x++) {
			for (int z = 4; z <= 8; z++) {
				helper.setBlock(new BlockPos(x, 2, z), ModBlocks.LIGHT_ARMOR_BLOCK);
			}
		}
		Map<Block, BlockPos> places = Map.of(
			ModBlocks.OXYGEN_TANK, new BlockPos(5, 3, 5), ModBlocks.HYDROGEN_TANK, new BlockPos(8, 3, 5),
			ModBlocks.OXYGEN_TANK_1X2X1, new BlockPos(5, 3, 7), ModBlocks.HYDROGEN_TANK_1X2X1, new BlockPos(8, 3, 7));
		Map<Block, Double> litres = Map.of(ModBlocks.OXYGEN_TANK, 12_345.0, ModBlocks.HYDROGEN_TANK, 43_210.0,
			ModBlocks.OXYGEN_TANK_1X2X1, 34_567.0, ModBlocks.HYDROGEN_TANK_1X2X1, 98_765.0);
		places.forEach((block, pos) -> {
			if (block instanceof FootprintBlock) {
				Footprints.place(helper, block, pos, ShapeOrientation.NORTH_UP);
			} else {
				helper.setBlock(pos, block);
			}
			helper.getBlockEntity(pos, GasTankBlockEntity.class).setGasAmount(((GasTank) block).gas(), litres.get(block));
		});
		ShipOperationResult assembled = ShipAssembler.assemble(helper.getLevel(), helper.absolutePos(new BlockPos(4, 2, 4)));
		helper.assertTrue(assembled.success(), "assemblage refusé : " + assembled.message().getString());
		ShipEntity ship = assembled.ship();
		places.forEach((block, pos) -> {
			BlockPos local = GasGameTests.local(helper, ship, pos);
			helper.assertTrue(ship.getBlockState(local).is(block), "à bord : " + ship.getBlockState(local));
			helper.assertValueEqual(TopologyTests.hosted(helper, ship, local, GasTankBlockEntity.class).litres(), litres.get(block), id(block) + " : litres à bord");
		});
		helper.runAfterDelay(2, () -> {
			ship.setPose(ship.getTransform().position(), new Quaterniond().rotationY(Math.PI / 2.0));
			ShipOperationResult landed = ShipDisassembler.disassemble(ship);
			helper.assertTrue(landed.success(), "désassemblage refusé : " + landed.message().getString());
			Map<Block, Double> found = new HashMap<>();
			for (BlockPos pos : BlockPos.betweenClosed(new BlockPos(0, 0, 0), new BlockPos(15, 7, 15))) {
				if (helper.getLevel().getBlockEntity(helper.absolutePos(pos)) instanceof GasTankBlockEntity tank) {
					Block block = helper.getBlockState(pos).getBlock();
					helper.assertTrue(found.put(block, tank.litres()) == null, "réservoir en double : " + id(block));
					if (block instanceof FootprintBlock) {
						ShapeOrientation orientation = FootprintBlock.orientation(helper.getBlockState(pos));
						helper.assertTrue(orientation.up() == Direction.UP && orientation != ShapeOrientation.NORTH_UP, "tourné, debout : " + orientation);
						Footprints.assertWhole(helper, block, pos.immutable(), orientation, BuildStage.COMPLETE);
					}
				}
			}
			helper.assertValueEqual(found, litres, "litres après le désassemblage");
			helper.succeed();
		});
	}
}
