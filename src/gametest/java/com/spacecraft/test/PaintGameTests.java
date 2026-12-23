package com.spacecraft.test;

import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.spacecraft.SpaceCraft;
import com.spacecraft.blueprint.BlueprintData;
import com.spacecraft.blueprint.BlueprintFiles;
import com.spacecraft.blueprint.BlueprintPrinter;
import com.spacecraft.blueprint.BlueprintSettings;
import com.spacecraft.blueprint.ProjectorBlockEntity;
import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.block.armor.ArmorMaterial;
import com.spacecraft.content.block.armor.shape.ArmorShape;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.content.item.HandToolItem;
import com.spacecraft.content.item.PaintGunItem;
import com.spacecraft.content.item.ToolTarget;
import com.spacecraft.content.item.ToolTargets;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.network.payload.BlueprintContentsPayload;
import com.spacecraft.network.payload.BlueprintPreviewShowPayload;
import com.spacecraft.paint.ChunkPaint;
import com.spacecraft.paint.LegacyPainter;
import com.spacecraft.paint.Paint;
import com.spacecraft.paint.PaintFinish;
import com.spacecraft.paint.PaintGunSettings;
import com.spacecraft.paint.Paintable;
import com.spacecraft.paint.WorldPaintStore;
import com.spacecraft.registry.ModAttachments;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.ModDataComponents;
import com.spacecraft.registry.ModEntities;
import com.spacecraft.registry.ModItems;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.assembly.LocalMapping;
import com.spacecraft.ship.assembly.MergeService;
import com.spacecraft.ship.assembly.ShipAssembler;
import com.spacecraft.ship.assembly.ShipDisassembler;
import com.spacecraft.ship.assembly.ShipOperationResult;
import com.spacecraft.ship.math.AxisRotation;
import com.spacecraft.ship.math.ShipTransform;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.survival.SuitRuntime;
import com.spacecraft.survival.SuitService;
import com.spacecraft.survival.SuitSettings;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.StreamSupport;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NbtOps;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.permissions.LevelBasedPermissionSet;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.joml.Vector3d;

/**
 * Peinture des blocs (docs/PAINT_DESIGN.md) : pistolet (peindre, gomme, pipette, droits, portée, énergie, débit), casse,
 * assemblage et désassemblage, sauvegarde et changement de niveau, scission, fusion, plans imprimés et soudés, commande, et mondes peints
 * avec SC Painter.
 */
public class PaintGameTests {
	private static final String NO_GRAVITY = "spacecraft-test:ship_gravity_off";
	private static final String PROTECTION = TopologyTests.PROTECTION;
	private static final int RED = Paint.of(0xD9480F, PaintFinish.STANDARD);
	private static final int CHROME = Paint.of(0x3366CC, PaintFinish.CHROME);
	/** Positions absolues dont l'usage est refusé par un « mod de protection » de test. */
	private static final Set<BlockPos> DENIED_USE = ConcurrentHashMap.newKeySet();

	static {
		UseBlockCallback.EVENT.register((player, level, hand, hit) -> DENIED_USE.contains(hit.getBlockPos()) ? InteractionResult.FAIL
			: InteractionResult.PASS);
	}

	// --- Aides -----------------------------------------------------------------------------------------------

	private static int world(GameTestHelper helper, BlockPos relative) {
		return WorldPaintStore.get(helper.getLevel(), helper.absolutePos(relative));
	}

	private static void paintWorld(GameTestHelper helper, BlockPos relative, int paint) {
		helper.assertTrue(WorldPaintStore.set(helper.getLevel(), helper.absolutePos(relative), paint), "peinture posée en " + relative.toShortString());
	}

	private static void assertPaint(GameTestHelper helper, int actual, int expected, String what) {
		helper.assertValueEqual(Integer.toHexString(actual), Integer.toHexString(expected), what);
	}

	private static ItemStack gun(int paint) {
		ItemStack stack = new ItemStack(ModItems.PAINT_GUN);
		stack.set(ModDataComponents.PAINT_GUN, PaintGunSettings.DEFAULT.with(paint));
		return stack;
	}

	private static void hold(ServerPlayer player, ItemStack stack) {
		player.setItemInHand(InteractionHand.MAIN_HAND, stack);
	}

	/** Un tick d'utilisation de l'outil tenu (même chemin que {@code LivingEntity#updatingUsingItem}) sur la face sud de la case. */
	private static void use(GameTestHelper helper, ServerPlayer player, BlockPos relative) {
		BlockPos pos = helper.absolutePos(relative);
		use(player, new ToolTarget.World(pos, Direction.SOUTH, Vec3.atCenterOf(pos).add(0.0, 0.0, 0.5)));
	}

	private static void use(ServerPlayer player, ShipEntity ship, BlockPos local) {
		use(player, new ToolTarget.Ship(ship.getId(), ship.level().getGameTime(), local, Direction.UP, Vec3.atCenterOf(local).add(0.0, 0.5, 0.0)));
	}

	private static void use(ServerPlayer player, ToolTarget target) {
		ToolTargets.set(player, target);
		ItemStack stack = player.getMainHandItem();
		stack.getItem().onUseTick(player.level(), player, stack, HandToolItem.USE_DURATION);
	}

	private static ShipEntity assemble(GameTestHelper helper, BlockPos relative) {
		ShipOperationResult result = ShipAssembler.assemble(helper.getLevel(), helper.absolutePos(relative));
		helper.assertTrue(result.success(), "assemblage refusé : " + result.message().getString());
		return result.ship();
	}

	// --- Pistolet --------------------------------------------------------------------------------------------

	/** Peindre, repeindre, gommer ; pipette accroupi ; bloc qui ne se peint pas et bloc en construction refusés ; énergie prélevée. */
	@GameTest
	public void gunPaintsErasesAndPicks(GameTestHelper helper) {
		BlockPos armor = new BlockPos(1, 1, 1);
		BlockPos window = new BlockPos(2, 1, 1);
		BlockPos stone = new BlockPos(3, 1, 1);
		BlockPos frame = new BlockPos(4, 1, 1);
		helper.setBlock(armor, ModBlocks.LIGHT_ARMOR_BLOCK);
		helper.setBlock(window, ModBlocks.WINDOW_BLOCK);
		helper.setBlock(stone, Blocks.STONE);
		helper.setBlock(frame, ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState().setValue(BuildStage.PROPERTY, BuildStage.FRAME));
		ServerPlayer player = ConstructionTests.survivalPlayer(helper, new BlockPos(2, 1, 3));
		try {
			SuitRuntime suit = SuitService.runtime(player);
			hold(player, gun(CHROME));
			use(helper, player, armor);
			assertPaint(helper, world(helper, armor), CHROME, "armure peinte");
			use(helper, player, armor);
			helper.assertTrue(Math.abs(1.0 - suit.energy() - SuitSettings.paintEnergyPerBlock) < 1.0e-9, "énergie d'un seul bloc : " + (1.0 - suit.energy()));
			use(helper, player, window);
			assertPaint(helper, world(helper, window), Paint.of(0x3366CC, PaintFinish.STANDARD), "vitre : la couleur, sans finition");
			use(helper, player, stone);
			use(helper, player, frame);
			assertPaint(helper, world(helper, stone), Paint.NONE, "pierre");
			assertPaint(helper, world(helper, frame), Paint.NONE, "bloc en construction");

			hold(player, gun(RED));
			player.setShiftKeyDown(true);
			use(helper, player, armor);
			assertPaint(helper, PaintGunItem.settings(player.getMainHandItem()).paint(), CHROME, "pipette");
			assertPaint(helper, world(helper, armor), CHROME, "la pipette ne peint pas");
			player.setShiftKeyDown(false);

			hold(player, gun(RED));
			use(helper, player, armor);
			assertPaint(helper, world(helper, armor), RED, "armure repeinte");
			hold(player, gun(Paint.NONE));
			use(helper, player, armor);
			use(helper, player, window);
			assertPaint(helper, world(helper, armor), Paint.NONE, "gomme");
			LevelChunk chunk = helper.getLevel().getChunkAt(helper.absolutePos(armor));
			helper.assertTrue(world(helper, window) == Paint.NONE && (chunk.getAttached(ModAttachments.CHUNK_PAINT) == null
				|| chunk.getAttached(ModAttachments.CHUNK_PAINT).snapshot().count() > 0), "chunk sans peinture : plus d'attachement");

			suit.setEnergy(0.5 * SuitSettings.paintEnergyPerBlock);
			hold(player, gun(RED));
			use(helper, player, armor);
			assertPaint(helper, world(helper, armor), Paint.NONE, "sans énergie");
		} finally {
			ConstructionTests.remove(helper, player);
		}
		helper.succeed();
	}

	/**
	 * Les douze formes en vitre se peignent au pistolet comme la vitre, au sol puis à bord du vaisseau assemblé : la couleur, sans la
	 * finition. La gomme les rend à leur bleu d'origine.
	 */
	@GameTest(maxTicks = 40)
	public void everyGlassShapeTakesTheColor(GameTestHelper helper) {
		ArmorShape[] shapes = ArmorShape.values();
		BlockPos deck = new BlockPos(1, 1, 1);
		for (int i = 0; i < shapes.length; i++) {
			BlockPos below = deck.offset(i % 4, 0, i / 4);
			helper.setBlock(below, ModBlocks.LIGHT_ARMOR_BLOCK);
			helper.setBlock(below.above(), ModBlocks.armorShape(ArmorMaterial.WINDOW, shapes[i]));
		}
		ServerPlayer player = ConstructionTests.survivalPlayer(helper, new BlockPos(3, 1, 5));
		try {
			for (int i = 0; i < shapes.length; i++) {
				BlockPos pos = deck.offset(i % 4, 1, i / 4);
				hold(player, gun(CHROME));
				use(helper, player, pos);
				assertPaint(helper, world(helper, pos), Paint.of(0x3366CC, PaintFinish.STANDARD), shapes[i] + " au sol");
			}
			ShipEntity ship = assemble(helper, deck);
			BlockPos start = helper.absolutePos(deck).subtract(ship.getSeedOrigin());
			for (int i = 0; i < shapes.length; i++) {
				BlockPos local = start.offset(i % 4, 1, i / 4);
				helper.assertTrue(ship.getStorage().getBlockState(local).is(ModBlocks.armorShape(ArmorMaterial.WINDOW, shapes[i])), shapes[i] + " à bord");
				assertPaint(helper, ship.getPaint(local), Paint.of(0x3366CC, PaintFinish.STANDARD), shapes[i] + " gardée à l'assemblage");
				hold(player, gun(RED));
				use(player, ship, local);
				assertPaint(helper, ship.getPaint(local), RED, shapes[i] + " repeinte à bord");
				hold(player, gun(Paint.NONE));
				use(player, ship, local);
				assertPaint(helper, ship.getPaint(local), Paint.NONE, shapes[i] + " gommée à bord");
			}
			ship.discard();
		} finally {
			ConstructionTests.remove(helper, player);
		}
		helper.succeed();
	}

	/** Trop loin, ou dans une zone protégée par un autre mod : rien n'est peint. Réglage reçu : pistolet en main et débit limité. */
	@GameTest
	public void gunRespectsReachProtectionAndRate(GameTestHelper helper) {
		BlockPos armor = new BlockPos(1, 1, 1);
		BlockPos guarded = new BlockPos(3, 1, 1);
		helper.setBlock(armor, ModBlocks.LIGHT_ARMOR_BLOCK);
		helper.setBlock(guarded, ModBlocks.LIGHT_ARMOR_BLOCK);
		ServerPlayer near = ConstructionTests.survivalPlayer(helper, new BlockPos(2, 1, 3));
		ServerPlayer far = ConstructionTests.survivalPlayer(helper, new BlockPos(1, 1, 12));
		DENIED_USE.add(helper.absolutePos(guarded));
		try {
			hold(near, gun(RED));
			hold(far, gun(RED));
			use(helper, far, armor);
			assertPaint(helper, world(helper, armor), Paint.NONE, "hors de portée");
			use(helper, near, guarded);
			assertPaint(helper, world(helper, guarded), Paint.NONE, "zone protégée");
			use(helper, near, armor);
			assertPaint(helper, world(helper, armor), RED, "témoin");

			PaintGunSettings settings = PaintGunSettings.DEFAULT.with(CHROME);
			hold(far, new ItemStack(ModItems.WELDER));
			helper.assertFalse(PaintGunItem.select(far, InteractionHand.MAIN_HAND, settings), "réglage sans pistolet");
			helper.assertFalse(far.getMainHandItem().has(ModDataComponents.PAINT_GUN), "soudeuse inchangée");
			helper.assertTrue(PaintGunItem.select(near, InteractionHand.MAIN_HAND, settings), "réglage accepté");
			helper.assertValueEqual(PaintGunItem.settings(near.getMainHandItem()), settings, "réglage");
			int accepted = 0;
			for (int i = 0; i < 100; i++) {
				accepted += PaintGunItem.select(near, InteractionHand.MAIN_HAND, settings) ? 1 : 0;
			}
			helper.assertTrue(accepted <= 20, "débit : " + accepted + " réglages sur 100");
		} finally {
			DENIED_USE.remove(helper.absolutePos(guarded));
			ConstructionTests.remove(helper, near);
			ConstructionTests.remove(helper, far);
		}
		helper.succeed();
	}

	/** Chunk déjà plein de peinture : le bloc visé n'est pas peint, aucune énergie n'est prise ; repeindre un bloc peint marche encore. */
	@GameTest
	public void gunStopsInAFullChunk(GameTestHelper helper) {
		BlockPos plain = new BlockPos(1, 1, 1);
		BlockPos painted = new BlockPos(1, 2, 1);
		helper.setBlock(plain, ModBlocks.LIGHT_ARMOR_BLOCK);
		helper.setBlock(painted, ModBlocks.LIGHT_ARMOR_BLOCK);
		paintWorld(helper, painted, CHROME);
		ServerPlayer player = ConstructionTests.survivalPlayer(helper, new BlockPos(2, 1, 3));
		LevelChunk chunk = helper.getLevel().getChunkAt(helper.absolutePos(plain));
		ChunkPaint before = chunk.getAttached(ModAttachments.CHUNK_PAINT);
		try {
			// Rempli loin au-dessus, sans blocs : seul le compte importe ici.
			ChunkPaint.Editor editor = new ChunkPaint.Editor(before.snapshot());
			for (int i = 0; !editor.full(); i++) {
				editor.set(i & 15, 64 + (i >> 8), i >> 4 & 15, RED);
			}
			chunk.setAttached(ModAttachments.CHUNK_PAINT, new ChunkPaint(editor.publish()));
			SuitRuntime suit = SuitService.runtime(player);
			hold(player, gun(RED));
			use(helper, player, plain);
			assertPaint(helper, world(helper, plain), Paint.NONE, "chunk plein");
			helper.assertValueEqual(suit.energy(), 1.0, "énergie gardée");
			use(helper, player, painted);
			assertPaint(helper, world(helper, painted), RED, "déjà peint : repeint");
		} finally {
			chunk.setAttached(ModAttachments.CHUNK_PAINT, before);
			ConstructionTests.remove(helper, player);
		}
		helper.succeed();
	}

	/** Vaisseaux protégés : le propriétaire peint, un inconnu non (sa pipette marche). */
	@GameTest(environment = PROTECTION, maxTicks = 40)
	public void onlyTheCrewPaintsAProtectedShip(GameTestHelper helper) {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, BlockPos.ZERO, new BlockPos(2, 0, 2), TopologyTests.armor());
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(3, 1, 3));
		ServerPlayer owner = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(3, 2, 2), "peintre");
		ServerPlayer stranger = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(4, 2, 2), "inconnu");
		ship.setOwner(owner.getUUID(), owner.getScoreboardName());
		BlockPos first = new BlockPos(0, 0, 0);
		BlockPos second = new BlockPos(1, 0, 0);
		try {
			hold(owner, gun(CHROME));
			hold(stranger, gun(RED));
			use(owner, ship, first);
			use(stranger, ship, first);
			use(stranger, ship, second);
			assertPaint(helper, ship.getPaint(first), CHROME, "propriétaire");
			assertPaint(helper, ship.getPaint(second), Paint.NONE, "inconnu");
			stranger.setShiftKeyDown(true);
			use(stranger, ship, first);
			assertPaint(helper, PaintGunItem.settings(stranger.getMainHandItem()).paint(), CHROME, "pipette de l'inconnu");
		} finally {
			ConstructionTests.remove(helper, owner);
			ConstructionTests.remove(helper, stranger);
			ship.discard();
		}
		helper.succeed();
	}

	// --- Monde -----------------------------------------------------------------------------------------------

	/** Un bloc cassé puis reposé n'est plus peint ; un bloc endommagé le reste. (Aucun piston ne pousse le blindage.) */
	@GameTest
	public void paintLeavesWithTheBlock(GameTestHelper helper) {
		BlockPos broken = new BlockPos(1, 1, 1);
		BlockPos damaged = new BlockPos(1, 1, 3);
		for (BlockPos pos : new BlockPos[] {broken, damaged}) {
			helper.setBlock(pos, ModBlocks.LIGHT_ARMOR_BLOCK);
			paintWorld(helper, pos, RED);
		}
		helper.setBlock(broken, Blocks.AIR);
		assertPaint(helper, world(helper, broken), Paint.NONE, "case vide");
		helper.setBlock(broken, ModBlocks.LIGHT_ARMOR_BLOCK);
		assertPaint(helper, world(helper, broken), Paint.NONE, "bloc reposé");
		helper.setBlock(damaged, ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState().setValue(BuildStage.PROPERTY, BuildStage.DAMAGED));
		assertPaint(helper, world(helper, damaged), RED, "bloc endommagé");
		helper.succeed();
	}

	/** {@code /spacecraft paint} : zone et vaisseau, finition, effacement ; couleur fausse et joueur ordinaire refusés. */
	@GameTest(maxTicks = 40)
	public void commandPaintsAreasAndShips(GameTestHelper helper) {
		for (int x = 1; x <= 3; x++) {
			helper.setBlock(new BlockPos(x, 1, 1), x == 2 ? Blocks.STONE : ModBlocks.LIGHT_ARMOR_BLOCK);
		}
		CommandSourceStack source = helper.getLevel().getServer().createCommandSourceStack().withLevel(helper.getLevel()).withSuppressedOutput();
		BlockPos from = helper.absolutePos(new BlockPos(1, 1, 1));
		BlockPos to = helper.absolutePos(new BlockPos(3, 1, 1));
		String area = "spacecraft paint area " + from.getX() + " " + from.getY() + " " + from.getZ() + " " + to.getX() + " " + to.getY() + " " + to.getZ();
		helper.assertValueEqual(run(source, area + " 3366CC chrome"), 2, "blocs peints");
		assertPaint(helper, world(helper, new BlockPos(3, 1, 1)), CHROME, "armure de la zone");
		helper.assertValueEqual(run(source, area + " 3366CC chrome"), 0, "déjà peints");
		helper.assertValueEqual(run(source, area + " rouge"), -1, "couleur fausse");
		helper.assertValueEqual(run(source, area + " 3366CC velours"), -1, "finition fausse");
		helper.assertValueEqual(run(source.withPermission(LevelBasedPermissionSet.ALL), area + " clear"), -1, "joueur ordinaire");
		helper.assertValueEqual(run(source, area + " clear"), 2, "effacés");

		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, BlockPos.ZERO, new BlockPos(1, 0, 0), TopologyTests.armor());
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(3, 3, 3));
		helper.assertValueEqual(run(source, "spacecraft paint ship " + ship.getUUID() + " d9480f"), 2, "vaisseau peint");
		assertPaint(helper, ship.getPaint(BlockPos.ZERO), RED, "bloc du vaisseau");
		ship.discard();
		helper.succeed();
	}

	private static int run(CommandSourceStack source, String command) {
		try {
			return source.getServer().getCommands().getDispatcher().execute(command, source);
		} catch (CommandSyntaxException e) {
			return -1;
		}
	}

	// --- Vaisseaux -------------------------------------------------------------------------------------------

	/**
	 * Tour complet : la peinture monte à bord à l'assemblage (le sol n'en garde rien), survit à la sauvegarde et au changement de niveau,
	 * reste au vaisseau sur un désassemblage refusé, puis redescend avec chaque bloc, vaisseau tourné d'un quart de tour. Un sol peint
	 * d'une autre couleur sous le vaisseau n'est pas touché.
	 */
	@GameTest(maxTicks = 40)
	public void paintFollowsAssemblyAndDisassembly(GameTestHelper helper) {
		BlockPos base = new BlockPos(3, 1, 3);
		for (int i = 0; i < 3; i++) {
			helper.setBlock(base.east(i), ModBlocks.LIGHT_ARMOR_BLOCK);
		}
		paintWorld(helper, base, RED);
		paintWorld(helper, base.east(2), CHROME);
		ShipEntity ship = assemble(helper, base);
		BlockPos start = helper.absolutePos(base).subtract(ship.getSeedOrigin());
		assertPaint(helper, ship.getPaint(start), RED, "à bord");
		assertPaint(helper, ship.getPaint(start.east()), Paint.NONE, "bloc non peint");
		assertPaint(helper, ship.getPaint(start.east(2)), CHROME, "à bord, finition");
		assertPaint(helper, world(helper, base), Paint.NONE, "sol vidé");
		// Peindre n'est pas une modification de structure (ni recalcul de masse, ni d'étanchéité), mais une nouvelle version à envoyer.
		long blocks = ship.getStorage().modificationCount();
		long content = ship.getStorage().contentVersion();
		helper.assertTrue(ship.setPaint(start.east(), RED) && ship.setPaint(start.east(), Paint.NONE), "peint puis effacé");
		helper.assertFalse(ship.setPaint(start.east(), Paint.NONE), "déjà sans peinture");
		helper.assertValueEqual(ship.getStorage().modificationCount(), blocks, "version de la structure");
		helper.assertValueEqual(ship.getStorage().contentVersion(), content + 2, "version du contenu");

		ShipEntity read = TopologyTests.read(helper, TopologyTests.save(helper, ship));
		assertPaint(helper, read.getPaint(start.east(2)), CHROME, "relu du disque");
		// Changement de dimension ou de couche : nouvelle entité, recopiée de l'ancienne (Entity#teleport).
		ShipEntity moved = new ShipEntity(ModEntities.SHIP, helper.getLevel());
		moved.restoreFrom(ship);
		assertPaint(helper, moved.getPaint(start), RED, "autre niveau");
		assertPaint(helper, moved.getPaint(start.east(2)), CHROME, "autre niveau, finition");

		helper.setBlock(base.east(2), Blocks.STONE);
		helper.assertFalse(ShipDisassembler.disassemble(ship).success(), "place occupée");
		assertPaint(helper, ship.getPaint(start), RED, "désassemblage refusé");
		helper.setBlock(base.east(2), Blocks.AIR);

		ShipTransform pose = ship.getTransform();
		ship.setPose(new Vector3d(pose.position()), new Quaterniond().rotationY(Math.PI / 2));
		ShipOperationResult result = ShipDisassembler.disassemble(ship);
		helper.assertTrue(result.success(), "désassemblage refusé : " + result.message().getString());
		// L'est part vers le nord, autour du bloc du milieu.
		assertPaint(helper, world(helper, base.east().south()), RED, "reposé");
		assertPaint(helper, world(helper, base.east()), Paint.NONE, "milieu non peint");
		assertPaint(helper, world(helper, base.east().north()), CHROME, "reposé, finition");
		helper.succeed();
	}

	/** Scission : chaque morceau garde sa peinture ; fusion du morceau retourné : elle suit ses blocs. Un bloc retiré perd la sienne. */
	@GameTest(environment = NO_GRAVITY, maxTicks = 40)
	public void paintFollowsSplitAndMerge(GameTestHelper helper) {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, BlockPos.ZERO, new BlockPos(2, 0, 0), TopologyTests.armor());
		storage.setBlockState(new BlockPos(3, 0, 0), ModBlocks.MERGE_BLOCK.defaultBlockState()
			.setValue(SEBlock.FACING, Direction.EAST));
		BlockPos aMerge = new BlockPos(5, 0, 0);
		storage.setBlockState(aMerge, ModBlocks.MERGE_BLOCK.defaultBlockState().setValue(SEBlock.FACING, Direction.WEST));
		TopologyTests.box(storage, new BlockPos(6, 0, 0), new BlockPos(7, 0, 0), TopologyTests.armor());
		// Pont au-dessus des blocs de fusion, à retirer.
		TopologyTests.box(storage, new BlockPos(2, 1, 0), new BlockPos(6, 1, 0), TopologyTests.armor());
		BlockPos bridge = new BlockPos(4, 1, 0);
		BlockPos kept = BlockPos.ZERO;
		BlockPos far = new BlockPos(7, 0, 0);
		storage.setPaint(kept, RED);
		storage.setPaint(far, CHROME);
		storage.setPaint(bridge, RED);
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(0, 10, 0));
		helper.runAfterDelay(2, () -> {
			TopologyTests.removeAndSplit(ship, bridge);
			ShipEntity child = TopologyTests.onlyChild(helper, ship);
			assertPaint(helper, ship.getPaint(kept), RED, "reste");
			assertPaint(helper, ship.getPaint(bridge), Paint.NONE, "pont retiré");
			assertPaint(helper, ship.getPaint(far), Paint.NONE, "parti avec le morceau");
			assertPaint(helper, child.getPaint(far), CHROME, "morceau");
			assertPaint(helper, child.getPaint(kept), Paint.NONE, "resté au vaisseau");
			helper.runAfterDelay(3, () -> {
				BlockPos sMerge = new BlockPos(3, 0, 0);
				LocalMapping mapping = LocalMapping.merge(AxisRotation.IDENTITY, aMerge, sMerge, Direction.EAST);
				Vec3 center = new Vec3(child.getCenterOfMass().x(), child.getCenterOfMass().y(), child.getCenterOfMass().z());
				Vec3 inShip = mapping.apply(center);
				child.setPose(ship.getTransform().localToWorld(inShip.x, inShip.y, inShip.z, new Vector3d()), new Quaterniond(ship.getTransform().rotation()));
				helper.assertValueEqual(MergeService.merge(ship, sMerge, child, aMerge), MergeService.Result.MERGED, "fusion");
				helper.assertFalse(mapping.apply(far).equals(far), "le morceau a bougé d'un bloc");
				assertPaint(helper, ship.getPaint(mapping.apply(far)), CHROME, "fusionné");
				assertPaint(helper, ship.getPaint(kept), RED, "survivant");
				ship.discard();
				helper.succeed();
			});
		});
	}

	// --- Plans -----------------------------------------------------------------------------------------------

	/** Plan d'un vaisseau peint : relu du fichier, puis imprimé, tourné d'un quart de tour. */
	@GameTest(environment = NO_GRAVITY, maxTicks = 40)
	public void paintFollowsAPrintedPlan(GameTestHelper helper) {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, BlockPos.ZERO, new BlockPos(2, 0, 1), TopologyTests.armor());
		storage.setPaint(BlockPos.ZERO, RED);
		storage.setPaint(new BlockPos(2, 0, 1), CHROME);
		BlueprintData captured = BlueprintData.capture(UUID.randomUUID(), "Peint", UUID.randomUUID(), "Testeur", 1L, storage, state -> false);
		CompoundTag file = (CompoundTag) BlueprintData.CODEC.encodeStart(helper.getLevel().registryAccess().createSerializationContext(NbtOps.INSTANCE),
			captured).getOrThrow();
		BlueprintData plan = BlueprintData.CODEC.parse(helper.getLevel().registryAccess().createSerializationContext(NbtOps.INSTANCE), file).getOrThrow();
		AxisRotation yaw = BlueprintPrinter.yaw(Rotation.CLOCKWISE_90);
		BlueprintPrinter.Placement placement = new BlueprintPrinter.Placement(helper.absolutePos(new BlockPos(2, 3, 2)), yaw);
		BlueprintPrinter.Result result = BlueprintPrinter.print(helper.getLevel(), plan, placement,
			new BlueprintPrinter.Request(UUID.randomUUID(), "Testeur", null, "test", true));
		helper.assertTrue(result instanceof BlueprintPrinter.Result.Printed, "impression refusée : " + result);
		ShipEntity ship = ((BlueprintPrinter.Result.Printed) result).ship();
		plan.forEachBlock((x, y, z, state) -> {
			BlockPos cell = new BlockPos(x, y, z);
			BlockPos local = BlueprintPrinter.toWorld(cell, plan.bounds(), placement).subtract(ship.getSeedOrigin());
			assertPaint(helper, ship.getPaint(local), plan.getPaint(cell), "case " + cell.toShortString());
		});
		assertPaint(helper, plan.getPaint(BlockPos.ZERO), RED, "plan relu");
		ship.discard();
		helper.succeed();
	}

	/**
	 * Pire plan peint (enveloppe : 16 384 blocs sur 1 024 sections, chacun de sa couleur, puis en bloc serré) : relu en entier, avec une
	 * marge de deux sous chaque borne d'échange, comme les plans non peints ({@code BlueprintTransferTest}).
	 */
	@GameTest
	public void worstPaintedPlanFitsTheTransferBounds(GameTestHelper helper) throws IOException {
		int blocks = BlueprintSettings.MAX_BLOCKS_CEILING;
		for (int sections : new int[] {BlueprintSettings.MAX_SECTIONS_CEILING, 4}) {
			Random random = new Random(7);
			List<BlockState> states = StreamSupport.stream(Block.BLOCK_STATE_REGISTRY.spliterator(), false).filter(Paintable::accepts).map(BlueprintData::normalize).distinct().toList();
			ShipBlockStorage storage = new ShipBlockStorage();
			for (int i = 0; i < blocks; i++) {
				int section = i % sections;
				int cell = sections == 4 ? i / sections : i / sections * 251 & 4095;
				BlockPos pos = new BlockPos((section & 15) * 16 + (cell & 15), (section >> 4 & 7) * 16 + (cell >> 4 & 15), (section >> 7) * 16 + (cell >> 8));
				storage.setBlockState(pos, states.get(random.nextInt(states.size())));
				storage.setPaint(pos, Paint.of(random.nextInt(1 << 24), PaintFinish.byIndex(random.nextInt(16))));
			}
			BlueprintData worst = BlueprintData.capture(UUID.randomUUID(), "Pire plan peint", UUID.randomUUID(), "Mesure", 0L, storage, state -> false);
			helper.assertValueEqual(worst.blockCount(), blocks, "blocs du plan");
			byte[] bytes = BlueprintFiles.encodeTransfer(worst);
			NbtAccounter accounter = NbtAccounter.create(Long.MAX_VALUE);
			NbtIo.readCompressed(new ByteArrayInputStream(bytes), accounter);
			int network = worst.networkBytes().length;
			SpaceCraft.LOGGER.info("[PaintTest] pire plan peint, {} sections : {} octets compressés, NBT {}, réseau {}", worst.sectionCount(), bytes.length,
				accounter.getUsage(), network);
			BlueprintData read = BlueprintFiles.decodeTransfer(bytes).data();
			helper.assertTrue(worst.sameAs(read) && read.hasPaint(), "relu à l'identique, peinture comprise");
			helper.assertTrue(bytes.length * 2L <= BlueprintFiles.TRANSFER_MAX_BYTES, "taille d'échange : " + bytes.length);
			BlueprintSettings.Limits own = new BlueprintSettings.Limits(worst.blockCount(), worst.sectionCount());
			helper.assertTrue(accounter.getUsage() * 2L <= BlueprintFiles.transferReadQuota(own), "quota du NBT : " + accounter.getUsage());
			helper.assertTrue(network * 2L <= BlueprintContentsPayload.MAX_SIZE && network * 2L <= BlueprintPreviewShowPayload.MAX_SIZE
				&& network * 2L <= BlueprintSettings.previewBytes, "paquets : " + network);
		}
		helper.succeed();
	}

	/** Projecteur : le squelette soudé prend la peinture du plan ; un bloc déjà construit garde la sienne. */
	@GameTest(maxTicks = 40)
	public void weldedProjectionIsPainted(GameTestHelper helper) {
		ShipBlockStorage storage = new ShipBlockStorage();
		storage.setBlockState(BlockPos.ZERO, ModBlocks.PROJECTOR.defaultBlockState().setValue(SEBlock.FACING, Direction.NORTH));
		TopologyTests.box(storage, new BlockPos(1, 0, 0), new BlockPos(2, 0, 0), TopologyTests.armor());
		storage.setPaint(new BlockPos(1, 0, 0), RED);
		storage.setPaint(new BlockPos(2, 0, 0), CHROME);
		BlueprintData plan = BlueprintData.capture(UUID.randomUUID(), "Ligne peinte", UUID.randomUUID(), "Testeur", 1L, storage,
			state -> state.is(ModBlocks.PROJECTOR));
		BlockPos pos = new BlockPos(2, 1, 2);
		helper.setBlock(pos.south(), ModBlocks.BATTERY);
		BatteryBlockEntity battery = helper.getBlockEntity(pos.south(),
			BatteryBlockEntity.class);
		battery.setStored(battery.capacity());
		helper.setBlock(pos, ModBlocks.PROJECTOR.defaultBlockState().setValue(SEBlock.FACING, Direction.NORTH));
		helper.setBlock(pos.east(2), ModBlocks.LIGHT_ARMOR_BLOCK);
		ProjectorBlockEntity projector = helper.getBlockEntity(pos, ProjectorBlockEntity.class);
		projector.setPlan(plan);
		ServerPlayer player = ConstructionTests.survivalPlayer(helper, new BlockPos(3, 1, 4));
		helper.runAfterDelay(5, () -> {
			try {
				helper.assertTrue(projector.isProjecting(), "projection active");
				hold(player, new ItemStack(ModItems.WELDER));
				ConstructionTests.give(player, ModItems.STEEL_PLATE, 2);
				use(helper, player, pos.east());
				helper.assertBlockPresent(ModBlocks.LIGHT_ARMOR_BLOCK, pos.east());
				assertPaint(helper, world(helper, pos.east()), RED, "squelette posé");
				assertPaint(helper, world(helper, pos.east(2)), Paint.NONE, "bloc déjà construit");
			} finally {
				ConstructionTests.remove(helper, player);
				projector.setPlan(null);
			}
			helper.succeed();
		});
	}

	// --- Mondes de SC Painter --------------------------------------------------------------------------------

	private static CompoundTag marks(BlockPos pos, int value) {
		CompoundTag marks = new CompoundTag();
		marks.putLongArray("p", new long[] {pos.asLong()});
		marks.putIntArray("v", new int[] {value});
		return marks;
	}

	/** Blocs et objets de SC Painter relus comme les nôtres ; marques d'un chunk, d'un vaisseau et d'un plan converties. */
	@GameTest(maxTicks = 40)
	public void worldsOfScPainterAreConverted(GameTestHelper helper) {
		// Blocs : la vitre peinte avait une propriété de plus.
		CompoundTag glass = new CompoundTag();
		glass.putString("Name", "sc_painter:glass");
		CompoundTag properties = new CompoundTag();
		properties.putString("paint", "red");
		properties.putString("build_stage", "damaged");
		glass.put("Properties", properties);
		BlockState window = BlockState.CODEC.parse(NbtOps.INSTANCE, glass).getOrThrow();
		helper.assertValueEqual(window, ModBlocks.WINDOW_BLOCK.defaultBlockState().setValue(BuildStage.PROPERTY, BuildStage.DAMAGED), "vitre peinte");
		for (ArmorShape shape : ArmorShape.values()) {
			Block ours = ModBlocks.armorShape(ArmorMaterial.WINDOW, shape);
			String path = BuiltInRegistries.BLOCK.getKey(ours).getPath().replace("window_", "glass_");
			for (String namespace : new String[] {"sc_painter", "sc_glass"}) {
				Identifier old = Identifier.fromNamespaceAndPath(namespace, path);
				helper.assertTrue(BuiltInRegistries.BLOCK.getValue(old) == ours, "bloc " + old);
				helper.assertTrue(BuiltInRegistries.ITEM.getValue(old) == ours.asItem(), "objet " + old);
			}
		}
		helper.assertTrue(BuiltInRegistries.ITEM.getValue(Identifier.fromNamespaceAndPath("sc_painter", "paint_gun")) == ModItems.PAINT_GUN, "pistolet");

		// Chunk : couleur libre et finition ; une marque sans bloc à peindre est ignorée, une peinture à nous reste.
		BlockPos armor = new BlockPos(1, 1, 1);
		BlockPos ours = new BlockPos(1, 2, 1);
		helper.setBlock(armor, ModBlocks.LIGHT_ARMOR_BLOCK);
		helper.setBlock(ours, ModBlocks.LIGHT_ARMOR_BLOCK);
		paintWorld(helper, ours, RED);
		int chrome = 17 + PaintFinish.CHROME.ordinal() | 0x3366CC << 6;
		LevelChunk chunk = helper.getLevel().getChunkAt(helper.absolutePos(armor));
		helper.assertValueEqual(LegacyPainter.chunkMarks().identifier().toString(), "sc_addons_core:marques", "attachement");
		helper.assertTrue(LegacyPainter.chunkMarks().isPersistent(), "attachement relu du disque");
		chunk.setAttached(LegacyPainter.chunkMarks(), new LegacyPainter.Marks(new long[] {helper.absolutePos(armor).asLong(),
			helper.absolutePos(armor.above(3)).asLong(), helper.absolutePos(ours).asLong()}, new int[] {chrome, chrome, chrome}));
		LegacyPainter.convert(chunk);
		assertPaint(helper, world(helper, armor), CHROME, "bloc du monde");
		assertPaint(helper, world(helper, armor.above(3)), Paint.NONE, "marque sans bloc");
		assertPaint(helper, world(helper, ours), RED, "peinture à nous gardée");
		helper.assertFalse(chunk.hasAttached(LegacyPainter.chunkMarks()), "marques retirées");

		// Vaisseau et plan.
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, BlockPos.ZERO, new BlockPos(1, 0, 0), TopologyTests.armor());
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(4, 3, 4));
		CompoundTag saved = TopologyTests.save(helper, ship);
		saved.put(LegacyPainter.KEY, marks(BlockPos.ZERO, chrome));
		ShipEntity read = TopologyTests.read(helper, saved);
		assertPaint(helper, read.getPaint(BlockPos.ZERO), CHROME, "bloc du vaisseau");
		helper.assertFalse(TopologyTests.save(helper, read).contains(LegacyPainter.KEY), "réécrit à notre format");

		var ops = helper.getLevel().registryAccess().createSerializationContext(NbtOps.INSTANCE);
		BlueprintData plan = BlueprintData.capture(UUID.randomUUID(), "Ancien", null, "", 1L, storage, state -> false);
		CompoundTag file = (CompoundTag) BlueprintData.CODEC.encodeStart(ops, plan).getOrThrow();
		helper.assertFalse(file.contains("paint"), "plan non peint : rien de plus dans le fichier");
		CompoundTag core = new CompoundTag();
		core.put("m", marks(BlockPos.ZERO, chrome));
		file.put(LegacyPainter.KEY, core);
		BlueprintData old = BlueprintData.CODEC.parse(ops, file).getOrThrow();
		assertPaint(helper, old.getPaint(BlockPos.ZERO), CHROME, "bloc du plan");
		helper.assertFalse(((CompoundTag) BlueprintData.CODEC.encodeStart(ops, old).getOrThrow()).contains(LegacyPainter.KEY), "plan réécrit à notre format");
		ship.discard();
		helper.succeed();
	}
}
