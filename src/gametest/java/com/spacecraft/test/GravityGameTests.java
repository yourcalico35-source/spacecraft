package com.spacecraft.test;

import com.spacecraft.registry.ModBlocks;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.assembly.ShipAssembler;
import com.spacecraft.ship.assembly.ShipOperationResult;
import java.util.Locale;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.animal.pig.Pig;
import net.minecraft.world.entity.item.FallingBlockEntity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;

/**
 * Gravité de champ des entités (P5, mixin M3) dans l'overworld du serveur de test : la gravité vanilla de chaque entité
 * suit le profil d'altitude (pleine jusqu'à y = 320, nulle à y = 1200) ; un bloc qui tombe garde la sienne ; un vaisseau
 * n'en a pas. En orbite, un objet lâché et un cochon flottent.
 */
public class GravityGameTests {
	private static Vec3 above(GameTestHelper helper, double y) {
		BlockPos base = helper.absolutePos(new BlockPos(1, 1, 1));
		return new Vec3(base.getX() + 0.5, y, base.getZ() + 0.5);
	}

	@GameTest
	public void entityGravityFollowsTheAltitudeProfile(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		ItemEntity item = new ItemEntity(level, 0, 0, 0, new ItemStack(Items.IRON_INGOT));
		item.setPos(above(helper, 0.0));
		helper.assertValueEqual(round(item.getGravity()), round(0.04), "objet au sol");
		item.setPos(above(helper, 1300.0));
		helper.assertValueEqual(item.getGravity(), 0.0, "objet en orbite");

		Pig pig = EntityTypes.PIG.create(level, EntitySpawnReason.COMMAND);
		helper.assertTrue(pig != null, "cochon créé");
		pig.setPos(above(helper, 760.0));
		helper.assertValueEqual(round(pig.getGravity()), round(0.04), "cochon à mi-chemin de l'orbite");

		FallingBlockEntity sand = FallingBlockEntity.fall(level, helper.absolutePos(new BlockPos(1, 2, 1)), Blocks.SAND.defaultBlockState());
		sand.setPos(above(helper, 1300.0));
		helper.assertValueEqual(round(sand.getGravity()), round(0.04), "le sable garde sa chute vanilla");
		sand.discard();
		helper.succeed();
	}

	@GameTest
	public void shipsHaveNoEntityGravity(GameTestHelper helper) {
		helper.setBlock(new BlockPos(1, 1, 1), ModBlocks.LIGHT_ARMOR_BLOCK);
		ShipOperationResult result = ShipAssembler.assemble(helper.getLevel(), helper.absolutePos(new BlockPos(1, 1, 1)));
		helper.assertTrue(result.success(), "assemblage refusé : " + result.message().getString());
		ShipEntity ship = result.ship();
		helper.assertValueEqual(ship.getGravity(), 0.0, "gravité d'entité d'un vaisseau");
		ship.discard();
		helper.succeed();
	}

	/** En orbite (y = 1300) : un objet lâché sans vitesse et un cochon restent à leur altitude pendant 40 ticks. */
	@GameTest(maxTicks = 80)
	public void itemsAndMobsFloatInOrbit(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		Vec3 start = above(helper, 1300.0);
		ItemEntity item = new ItemEntity(level, start.x, start.y, start.z, new ItemStack(Items.IRON_INGOT), 0.0, 0.0, 0.0);
		level.addFreshEntity(item);
		Pig pig = EntityTypes.PIG.create(level, EntitySpawnReason.COMMAND);
		helper.assertTrue(pig != null, "cochon créé");
		pig.snapTo(start.x + 2.0, start.y, start.z, 0.0F, 0.0F);
		pig.setNoAi(true);
		level.addFreshEntity(pig);
		helper.runAfterDelay(40, () -> {
			helper.assertTrue(Math.abs(item.getY() - start.y) < 1.0e-6, String.format(Locale.ROOT, "l'objet a dérivé : %.4f", item.getY() - start.y));
			helper.assertTrue(Math.abs(pig.getY() - start.y) < 1.0e-6, String.format(Locale.ROOT, "le cochon a dérivé : %.4f", pig.getY() - start.y));
			item.discard();
			pig.discard();
			helper.succeed();
		});
	}

	private static String round(double value) {
		return String.format(Locale.ROOT, "%.9f", value);
	}
}
