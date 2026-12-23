package com.spacecraft.test;

import com.spacecraft.grid.GridMembership;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.ModItems;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.ShipSettings;
import com.spacecraft.ship.assembly.ShipAssembler;
import com.spacecraft.ship.assembly.ShipDisassembler;
import com.spacecraft.ship.assembly.ShipOperationResult;
import com.spacecraft.ship.math.ShipTransform;
import java.util.Locale;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.fabricmc.fabric.api.tag.convention.v2.ConventionalBlockTags;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.DoubleTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.Container;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.animal.pig.Pig;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.storage.TagValueInput;
import net.minecraft.world.level.storage.TagValueOutput;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.joml.Vector3d;

/** Assemblage, désassemblage, sauvegarde et mouvement des vaisseaux, sans perte ni duplication d'items. */
public class ShipGameTests {
	private static int count(Container container, Item item) {
		int total = 0;
		for (int slot = 0; slot < container.getContainerSize(); slot++) {
			ItemStack stack = container.getItem(slot);
			if (stack.is(item)) {
				total += stack.getCount();
			}
		}
		return total;
	}

	/**
	 * Petite structure : plancher 3×3 d'armure, un tonneau garni (embarqué avec son NBT), de la laine,
	 * un escalier orienté, et un coffre garni qui n'est pas membre de grille (il reste dans le monde).
	 */
	private static BlockPos buildSample(GameTestHelper helper, boolean withChest) {
		BlockPos base = new BlockPos(1, 1, 1);
		for (int x = 0; x < 3; x++) {
			for (int z = 0; z < 3; z++) {
				helper.setBlock(base.offset(x, 0, z), ModBlocks.LIGHT_ARMOR_BLOCK);
			}
		}
		helper.setBlock(base.offset(0, 1, 0), Blocks.BARREL);
		Container barrel = (Container) helper.getBlockEntity(base.offset(0, 1, 0), net.minecraft.world.level.block.entity.BlockEntity.class);
		barrel.setItem(0, new ItemStack(Items.DIAMOND, 5));
		barrel.setItem(7, new ItemStack(Items.IRON_INGOT, 33));
		helper.setBlock(base.offset(2, 1, 2), Blocks.WOOL.pick(DyeColor.RED));
		helper.setBlock(base.offset(1, 1, 2), Blocks.OAK_STAIRS.defaultBlockState().setValue(StairBlock.FACING, Direction.EAST));
		helper.setBlock(base.offset(1, 1, 0), ModBlocks.HEAVY_ARMOR_BLOCK);
		if (withChest) {
			helper.setBlock(base.offset(1, 1, 1), Blocks.CHEST);
			Container chest = (Container) helper.getBlockEntity(base.offset(1, 1, 1), net.minecraft.world.level.block.entity.BlockEntity.class);
			chest.setItem(3, new ItemStack(Items.APPLE, 4));
		}
		return base;
	}

	/**
	 * Clic droit sur le poste de pilotage, convertisseur de grille en main : le vaisseau est assemblé. Le poste,
	 * interactif à main vide, ne doit pas garder le clic (sinon seul le message « assemblez d'abord » s'affichait).
	 */
	@GameTest(maxTicks = 40)
	public void converterOnCockpitAssembles(GameTestHelper helper) {
		BlockPos base = new BlockPos(1, 1, 1);
		for (int x = 0; x < 3; x++) {
			for (int z = 0; z < 3; z++) {
				helper.setBlock(base.offset(x, 0, z), ModBlocks.LIGHT_ARMOR_BLOCK);
			}
		}
		BlockPos cockpit = base.offset(1, 1, 1);
		helper.setBlock(cockpit, ModBlocks.COCKPIT);
		ServerPlayer player = helper.makeMockServerPlayerInLevel();
		player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModItems.GRID_CONVERTER));
		int before = ShipManager.get(helper.getLevel()).ships().size();

		helper.useBlock(cockpit, player);

		helper.assertBlockPresent(Blocks.AIR, cockpit);
		helper.assertBlockPresent(Blocks.AIR, base);
		helper.assertValueEqual(ShipManager.get(helper.getLevel()).ships().size(), before + 1, "vaisseaux chargés");
		helper.succeed();
	}

	@GameTest(maxTicks = 40)
	public void assembleThenDisassembleKeepsEverything(GameTestHelper helper) {
		BlockPos base = buildSample(helper, true);
		ServerLevel level = helper.getLevel();
		ShipOperationResult assembled = ShipAssembler.assemble(level, helper.absolutePos(base));
		helper.assertTrue(assembled.success(), "assemblage refusé : " + assembled.message().getString());
		ShipEntity ship = assembled.ship();
		helper.assertValueEqual(ship.getStorage().blockCount(), 13, "blocs embarqués");
		helper.assertValueEqual(ship.getStorage().blockEntityCount(), 1, "block entities embarquées");

		// Le monde est vidé, le coffre (non membre) est intact, et rien n'est tombé par terre.
		helper.assertBlockPresent(Blocks.AIR, base);
		helper.assertBlockPresent(Blocks.AIR, base.offset(0, 1, 0));
		helper.assertBlockPresent(Blocks.CHEST, base.offset(1, 1, 1));
		helper.assertValueEqual(count((Container) helper.getBlockEntity(base.offset(1, 1, 1), net.minecraft.world.level.block.entity.BlockEntity.class), Items.APPLE), 4, "pommes du coffre");
		helper.assertItemEntityNotPresent(Items.DIAMOND);
		helper.assertItemEntityNotPresent(Items.IRON_INGOT);
		helper.assertItemEntityNotPresent(Items.BARREL);

		// Un bloc posé entre-temps à la place d'un bloc du vaisseau : refus, et rien ne change.
		helper.setBlock(base, Blocks.STONE);
		ShipOperationResult blocked = ShipDisassembler.disassemble(ship);
		helper.assertTrue(!blocked.success(), "le désassemblage aurait dû être refusé (place occupée)");
		helper.assertTrue(!ship.isRemoved(), "le vaisseau ne doit pas disparaître sur un refus");
		helper.assertBlockPresent(Blocks.AIR, base.offset(0, 1, 0));
		helper.setBlock(base, Blocks.AIR);

		ShipOperationResult disassembled = ShipDisassembler.disassemble(ship);
		helper.assertTrue(disassembled.success(), "désassemblage refusé : " + disassembled.message().getString());
		helper.assertTrue(ship.isRemoved(), "l'entité doit disparaître");
		helper.assertBlockPresent(ModBlocks.LIGHT_ARMOR_BLOCK, base);
		helper.assertBlockPresent(ModBlocks.HEAVY_ARMOR_BLOCK, base.offset(1, 1, 0));
		helper.assertBlockState(base.offset(1, 1, 2), state -> state.is(Blocks.OAK_STAIRS) && state.getValue(StairBlock.FACING) == Direction.EAST,
			state -> net.minecraft.network.chat.Component.literal("escalier attendu vers l'est : " + state));
		Container barrel = (Container) helper.getBlockEntity(base.offset(0, 1, 0), net.minecraft.world.level.block.entity.BlockEntity.class);
		helper.assertValueEqual(count(barrel, Items.DIAMOND), 5, "diamants du tonneau");
		helper.assertValueEqual(count(barrel, Items.IRON_INGOT), 33, "lingots du tonneau");
		helper.assertItemEntityNotPresent(Items.DIAMOND);
		helper.succeed();
	}

	@GameTest(maxTicks = 40)
	public void rotatedShipLandsRotated(GameTestHelper helper) {
		BlockPos base = new BlockPos(2, 1, 2);
		helper.setBlock(base, ModBlocks.LIGHT_ARMOR_BLOCK);
		helper.setBlock(base.east(), ModBlocks.LIGHT_ARMOR_BLOCK);
		helper.setBlock(base.east(2), Blocks.OAK_STAIRS.defaultBlockState().setValue(StairBlock.FACING, Direction.EAST));
		ShipEntity ship = ShipAssembler.assemble(helper.getLevel(), helper.absolutePos(base)).ship();
		helper.assertTrue(ship != null, "assemblage refusé");

		// Quart de tour (presque exact) autour de la verticale, sans translation du centre de masse.
		ShipTransform pose = ship.getTransform();
		ship.setPose(new Vector3d(pose.position()), new Quaterniond().rotationY(Math.PI / 2 + 0.05));
		ShipOperationResult result = ShipDisassembler.disassemble(ship);
		helper.assertTrue(result.success(), "désassemblage refusé : " + result.message().getString());
		// +90° autour de Y : l'est part vers le nord. La rangée est-ouest devient nord-sud autour du centre.
		helper.assertBlockPresent(ModBlocks.LIGHT_ARMOR_BLOCK, base.east());
		helper.assertBlockPresent(ModBlocks.LIGHT_ARMOR_BLOCK, base.east().south());
		helper.assertBlockState(base.east().north(), state -> state.is(Blocks.OAK_STAIRS) && state.getValue(StairBlock.FACING) == Direction.NORTH,
			state -> net.minecraft.network.chat.Component.literal("escalier attendu vers le nord : " + state));
		helper.succeed();
	}

	@GameTest
	public void refusesInvalidRequests(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		BlockPos dirt = new BlockPos(1, 1, 1);
		helper.setBlock(dirt, Blocks.DIRT);
		helper.assertTrue(!ShipAssembler.assemble(level, helper.absolutePos(dirt)).success(), "la terre n'est pas membre de grille");

		// Un joueur en aventure ne peut ni assembler ni désassembler (droits de construction).
		Player adventurer = helper.makeMockPlayer(GameType.ADVENTURE);
		GameType.ADVENTURE.updatePlayerAbilities(adventurer.getAbilities());
		BlockPos armor = new BlockPos(3, 1, 3);
		helper.setBlock(armor, ModBlocks.LIGHT_ARMOR_BLOCK);
		helper.assertTrue(!ShipAssembler.assemble(level, helper.absolutePos(armor), adventurer).success(), "assemblage refusé en aventure");
		helper.assertBlockPresent(ModBlocks.LIGHT_ARMOR_BLOCK, armor);

		ShipEntity ship = ShipAssembler.assemble(level, helper.absolutePos(armor)).ship();
		helper.assertTrue(ship != null, "assemblage refusé");
		helper.assertTrue(!ShipDisassembler.disassemble(ship, adventurer).success(), "désassemblage refusé en aventure");
		// /kill @e n'efface pas un vaisseau (seule la suppression explicite le peut).
		ship.kill(level);
		helper.assertTrue(!ship.isRemoved(), "un vaisseau ne doit pas mourir sur /kill");
		ship.setVelocity(new Vector3d(5, 0, 0));
		helper.assertTrue(!ShipDisassembler.disassemble(ship).success(), "un vaisseau en mouvement ne se désassemble pas");
		ship.discard();
		helper.succeed();
	}

	/**
	 * Règle R7 et blocs indéplaçables. Le datapack du mod de test (src/gametest/resources) ajoute le cadre de
	 * portail de l'End (incassable) et le bloc d'émeraude ({@code c:relocation_not_supported}) au tag de grille :
	 * ils doivent quand même être refusés, et rien ne doit bouger.
	 */
	@GameTest
	public void refusesUnmovableBlocks(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		BlockPos probe = helper.absolutePos(new BlockPos(1, 1, 1));
		helper.assertTrue(!ShipAssembler.isEmbeddable(Blocks.BEDROCK.defaultBlockState(), level, probe), "bedrock embarquable");
		helper.assertTrue(!ShipAssembler.isEmbeddable(Blocks.CHEST.defaultBlockState(), level, probe), "coffre (rendu par BER) embarquable");
		helper.assertTrue(!ShipAssembler.isEmbeddable(Blocks.SHULKER_BOX.defaultBlockState(), level, probe), "boîte de Shulker embarquable");
		helper.assertTrue(ShipAssembler.isEmbeddable(Blocks.BARREL.defaultBlockState(), level, probe), "le tonneau doit rester embarquable");
		helper.assertTrue(ShipAssembler.isEmbeddable(ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState(), level, probe), "armure non embarquable");

		BlockPos armor = new BlockPos(2, 1, 2);
		for (Block unmovable : new Block[] {Blocks.END_PORTAL_FRAME, Blocks.EMERALD_BLOCK}) {
			helper.setBlock(armor, ModBlocks.LIGHT_ARMOR_BLOCK);
			helper.setBlock(armor.east(), unmovable);
			helper.assertTrue(level.getBlockState(helper.absolutePos(armor.east())).is(GridMembership.GRID_MEMBER),
				"datapack de test absent : " + unmovable + " n'est pas membre de grille");
			ShipOperationResult result = ShipAssembler.assemble(level, helper.absolutePos(armor));
			helper.assertTrue(!result.success(), unmovable + " aurait dû être refusé");
			helper.assertBlockPresent(ModBlocks.LIGHT_ARMOR_BLOCK, armor);
			helper.assertBlockPresent(unmovable, armor.east());
		}
		helper.assertTrue(Blocks.EMERALD_BLOCK.defaultBlockState().is(ConventionalBlockTags.RELOCATION_NOT_SUPPORTED), "tag c: de test absent");
		helper.succeed();
	}

	/** Désassemblage refusé sur une source de fluide ou une créature ; un bloc remplaçable ordinaire est écrasé. */
	@GameTest
	public void disassemblyRespectsFluidsAndCreatures(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		BlockPos base = new BlockPos(2, 1, 2);
		helper.setBlock(base, ModBlocks.LIGHT_ARMOR_BLOCK);
		helper.setBlock(base.east(), ModBlocks.LIGHT_ARMOR_BLOCK);
		ShipEntity ship = ShipAssembler.assemble(level, helper.absolutePos(base)).ship();
		helper.assertTrue(ship != null, "assemblage refusé");

		helper.setBlock(base.east(), Blocks.WATER);
		ShipOperationResult water = ShipDisassembler.disassemble(ship);
		helper.assertTrue(!water.success(), "une source d'eau aurait dû bloquer le désassemblage");
		helper.assertTrue(!ship.isRemoved(), "le vaisseau ne doit pas disparaître sur un refus");
		helper.assertBlockPresent(Blocks.WATER, base.east());
		helper.assertBlockPresent(Blocks.AIR, base);
		helper.setBlock(base.east(), Blocks.AIR);

		Pig pig = helper.spawn(EntityTypes.PIG, base);
		helper.assertTrue(!ShipDisassembler.disassemble(ship).success(), "un cochon dans un bloc posé aurait dû bloquer le désassemblage");
		helper.assertTrue(!ship.isRemoved(), "le vaisseau ne doit pas disparaître sur un refus");
		pig.discard();

		helper.setBlock(base.east(), Blocks.SHORT_GRASS);
		ShipOperationResult result = ShipDisassembler.disassemble(ship);
		helper.assertTrue(result.success(), "désassemblage refusé : " + result.message().getString());
		helper.assertBlockPresent(ModBlocks.LIGHT_ARMOR_BLOCK, base);
		helper.assertBlockPresent(ModBlocks.LIGHT_ARMOR_BLOCK, base.east());
		helper.succeed();
	}

	/** Un tonneau garni retiré puis reposé à bord revient vide : son ancien contenu n'est pas dupliqué au désassemblage. */
	@GameTest(maxTicks = 40)
	public void rebuiltBarrelOnBoardIsEmpty(GameTestHelper helper) {
		BlockPos base = buildSample(helper, false);
		ShipEntity ship = ShipAssembler.assemble(helper.getLevel(), helper.absolutePos(base)).ship();
		helper.assertTrue(ship != null, "assemblage refusé");
		BlockPos barrelLocal = BlockPos.ZERO.above();
		helper.assertTrue(ship.getBlockEntityData(barrelLocal) != null, "NBT du tonneau embarqué");

		ship.setBlockState(barrelLocal, Blocks.AIR.defaultBlockState());
		helper.assertTrue(ship.getBlockEntityData(barrelLocal) == null, "le NBT doit partir avec le bloc");
		ship.setBlockState(barrelLocal, Blocks.BARREL.defaultBlockState());
		helper.assertTrue(ship.getBlockEntityData(barrelLocal) == null, "un tonneau reposé ne doit pas retrouver l'ancien contenu");

		ShipOperationResult result = ShipDisassembler.disassemble(ship);
		helper.assertTrue(result.success(), "désassemblage refusé : " + result.message().getString());
		Container barrel = (Container) helper.getBlockEntity(base.offset(0, 1, 0), net.minecraft.world.level.block.entity.BlockEntity.class);
		helper.assertValueEqual(count(barrel, Items.DIAMOND), 0, "diamants du tonneau reposé");
		helper.assertValueEqual(count(barrel, Items.IRON_INGOT), 0, "lingots du tonneau reposé");
		helper.assertItemEntityNotPresent(Items.DIAMOND);
		helper.assertItemEntityNotPresent(Items.IRON_INGOT);
		helper.succeed();
	}

	/**
	 * Téléportation externe ({@code /tp}) : l'état physique suit la position de l'entité, la pose reste cohérente
	 * dans le temps, et le désassemblage pose les blocs à la nouvelle place.
	 */
	@GameTest(maxTicks = 40)
	public void externalTeleportMovesThePhysicalPose(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		BlockPos base = new BlockPos(2, 1, 2);
		helper.setBlock(base, ModBlocks.LIGHT_ARMOR_BLOCK);
		helper.setBlock(base.east(), ModBlocks.HEAVY_ARMOR_BLOCK);
		// Appuis sous la destination : avec la gravité, le vaisseau téléporté y reste posé, immobile.
		helper.setBlock(base.offset(0, 2, 1), Blocks.STONE);
		helper.setBlock(base.offset(1, 2, 1), Blocks.STONE);
		ShipEntity ship = ShipAssembler.assemble(level, helper.absolutePos(base)).ship();
		helper.assertTrue(ship != null, "assemblage refusé");
		Vector3d target = new Vector3d(ship.getTransform().position()).add(0, 3, 1);
		String command = String.format(Locale.ROOT, "tp %s %.6f %.6f %.6f", ship.getStringUUID(), target.x, target.y, target.z);
		level.getServer().getCommands().performPrefixedCommand(level.getServer().createCommandSourceStack().withLevel(level).withSuppressedOutput(), command);

		helper.assertTrue(ship.getTransform().position().distance(target) < 1.0e-5, "pose physique après /tp : " + ship.getTransform());
		helper.assertTrue(ship.position().distanceTo(new Vec3(target.x, target.y, target.z)) < 1.0e-5, "position d'entité après /tp");
		helper.assertTrue(!ship.isAsleep(), "le vaisseau téléporté doit être réveillé (pose diffusée)");
		helper.runAfterDelay(3, () -> {
			helper.assertTrue(ship.getTransform().position().distance(target) < 1.0e-5,
				"la physique ne doit pas ramener le vaisseau à l'ancienne pose : " + ship.getTransform());
			ShipOperationResult result = ShipDisassembler.disassemble(ship);
			helper.assertTrue(result.success(), "désassemblage refusé : " + result.message().getString());
			helper.assertBlockPresent(ModBlocks.LIGHT_ARMOR_BLOCK, base.offset(0, 3, 1));
			helper.assertBlockPresent(ModBlocks.HEAVY_ARMOR_BLOCK, base.offset(1, 3, 1));
			helper.assertBlockPresent(Blocks.AIR, base);
			helper.succeed();
		});
	}

	/**
	 * Sauvegarde illisible (bloc inconnu dans une section, orientation NaN) : le vaisseau est conservé, figé et
	 * non désassemblable, et ses blocs d'origine sont réécrits tels quels. Un vaisseau légitimement vide chargé
	 * n'est pas non plus supprimé au premier tick.
	 */
	@GameTest(maxTicks = 40)
	public void unreadableShipIsKeptAndInert(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		BlockPos base = buildSample(helper, false);
		ShipEntity ship = ShipAssembler.assemble(level, helper.absolutePos(base)).ship();
		helper.assertTrue(ship != null, "assemblage refusé");
		CompoundTag saved = save(helper, ship);
		ship.discard();

		CompoundTag corrupted = saved.copy();
		corrupted.remove("UUID");
		CompoundTag blocks = corrupted.getCompoundOrEmpty("blocks");
		blocks.getListOrEmpty("sections").getCompoundOrEmpty(0).getCompoundOrEmpty("states").getListOrEmpty("palette").getCompoundOrEmpty(0)
			.putString("Name", "spacecraft:missing_block");
		ListTag nanRotation = new ListTag();
		for (int i = 0; i < 4; i++) {
			nanRotation.add(DoubleTag.valueOf(Double.NaN));
		}
		corrupted.put("rotation", nanRotation);
		CompoundTag originalBlocks = blocks.copy();

		ShipEntity unreadable = load(helper, corrupted);
		helper.assertTrue(unreadable.isUnreadable(), "le vaisseau aurait dû être marqué illisible");
		helper.assertTrue(Math.abs(Math.abs(unreadable.getTransform().rotation().w()) - 1.0) < 1.0e-12, "orientation NaN → identité");
		Vector3d frozenAt = new Vector3d(unreadable.getTransform().position());
		helper.assertTrue(level.addFreshEntity(unreadable), "ajout du vaisseau illisible");
		unreadable.setVelocity(new Vector3d(0, 5, 0));
		helper.assertTrue(!ShipDisassembler.disassemble(unreadable).success(), "un vaisseau illisible ne se désassemble pas");

		CompoundTag empty = saved.copy();
		empty.remove("UUID");
		empty.put("blocks", new CompoundTag());
		ShipEntity emptyShip = load(helper, empty);
		helper.assertTrue(!emptyShip.isUnreadable(), "un vaisseau vide n'est pas illisible");
		helper.assertTrue(level.addFreshEntity(emptyShip), "ajout du vaisseau vide");

		helper.runAfterDelay(5, () -> {
			helper.assertTrue(!unreadable.isRemoved(), "un vaisseau illisible ne doit jamais être supprimé automatiquement");
			helper.assertTrue(!emptyShip.isRemoved(), "un vaisseau tout juste chargé ne doit pas être supprimé");
			helper.assertTrue(unreadable.getTransform().position().distance(frozenAt) < 1.0e-9, "un vaisseau illisible ne bouge pas");
			CompoundTag resaved = save(helper, unreadable);
			helper.assertValueEqual(resaved.getCompoundOrEmpty("blocks"), originalBlocks, "NBT des blocs réécrit tel quel");
			unreadable.discard();
			emptyShip.discard();
			helper.succeed();
		});
	}

	private static CompoundTag save(GameTestHelper helper, ShipEntity ship) {
		try (ProblemReporter.ScopedCollector reporter = new ProblemReporter.ScopedCollector(com.spacecraft.SpaceCraft.LOGGER)) {
			TagValueOutput output = TagValueOutput.createWithContext(reporter, helper.getLevel().registryAccess());
			ship.saveWithoutId(output);
			return output.buildResult();
		}
	}

	private static ShipEntity load(GameTestHelper helper, CompoundTag data) {
		try (ProblemReporter.ScopedCollector reporter = new ProblemReporter.ScopedCollector(com.spacecraft.SpaceCraft.LOGGER)) {
			ShipEntity ship = new ShipEntity(com.spacecraft.registry.ModEntities.SHIP, helper.getLevel());
			ship.load(TagValueInput.create(reporter, helper.getLevel().registryAccess(), data));
			return ship;
		}
	}

	@GameTest
	public void saveAndLoadRoundTrip(GameTestHelper helper) {
		BlockPos base = buildSample(helper, false);
		ShipEntity ship = ShipAssembler.assemble(helper.getLevel(), helper.absolutePos(base)).ship();
		helper.assertTrue(ship != null, "assemblage refusé");
		ship.setPose(new Vector3d(ship.getTransform().position()).add(0.25, 3.5, -1), new Quaterniond().rotationXYZ(0.3, -0.7, 0.1));
		ship.setVelocity(new Vector3d(1, 2, 3));
		ship.setAngularVelocity(new Vector3d(0, 0.5, 0));

		CompoundTag saved;
		try (ProblemReporter.ScopedCollector reporter = new ProblemReporter.ScopedCollector(com.spacecraft.SpaceCraft.LOGGER)) {
			TagValueOutput output = TagValueOutput.createWithContext(reporter, helper.getLevel().registryAccess());
			ship.saveWithoutId(output);
			saved = output.buildResult();
			ShipEntity loaded = new ShipEntity(com.spacecraft.registry.ModEntities.SHIP, helper.getLevel());
			loaded.load(TagValueInput.create(reporter, helper.getLevel().registryAccess(), saved));

			helper.assertValueEqual(loaded.getStorage().blockCount(), ship.getStorage().blockCount(), "blocs");
			ship.getStorage().forEachBlock((x, y, z, state) ->
				helper.assertValueEqual(loaded.getStorage().getBlockState(x, y, z), state, "bloc " + x + "," + y + "," + z));
			helper.assertTrue(loaded.getTransform().position().distance(ship.getTransform().position()) < 1.0e-9, "position");
			helper.assertTrue(Math.abs(Math.abs(loaded.getTransform().rotation().dot(ship.getTransform().rotation())) - 1.0) < 1.0e-9, "orientation");
			helper.assertTrue(loaded.getCenterOfMass().distance(ship.getCenterOfMass()) < 1.0e-9, "centre de masse");
			helper.assertTrue(loaded.getVelocity().distance(ship.getVelocity()) < 1.0e-9, "vitesse");
			CompoundTag barrel = loaded.getBlockEntityData(BlockPos.ZERO.above());
			helper.assertTrue(barrel != null && barrel.toString().contains("minecraft:diamond"), "NBT du tonneau : " + barrel);
		}
		ship.discard();
		helper.succeed();
	}

	/** Vol libre sans force : le vaisseau est envoyé au-delà de l'altitude d'orbite, où la gravité est nulle. */
	@GameTest(maxTicks = 60)
	public void freeFlightAndSleep(GameTestHelper helper) {
		BlockPos base = new BlockPos(2, 2, 2);
		helper.setBlock(base, ModBlocks.HEAVY_ARMOR_BLOCK);
		ShipEntity ship = ShipAssembler.assemble(helper.getLevel(), helper.absolutePos(base)).ship();
		helper.assertTrue(ship != null, "assemblage refusé");
		helper.assertTrue(ShipManager.get(helper.getLevel()).byId(ship.getId()) == ship, "vaisseau indexé par le ShipManager");
		Vector3d orbit = new Vector3d(ship.getTransform().position()).setComponent(1, ShipSettings.orbitAltitudeY + 100.0);
		ship.setPose(orbit, ship.getTransform().rotation());
		Vector3d start = new Vector3d(ship.getTransform().position());
		ship.setVelocity(new Vector3d(0, 1, 0));
		helper.runAfterDelay(20, () -> {
			double climbed = ship.getTransform().position().y() - start.y;
			helper.assertTrue(Math.abs(climbed - 1.0) < 0.051, "montée attendue de 1 bloc en 1 s : " + climbed);
			ship.stopMotion();
		});
		helper.runAfterDelay(25, () -> {
			helper.assertTrue(ship.isAsleep(), "le vaisseau arrêté doit s'endormir");
			ship.discard();
			helper.succeed();
		});
	}
}
