package com.spacecraft.blueprint;

import com.spacecraft.content.block.FacingRollBlock;
import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.block.mech.JointBaseBlock;
import com.spacecraft.content.block.mech.JointHeadBlock;
import com.spacecraft.content.block.mech.LargePistonBlock;
import com.spacecraft.content.block.multicell.FootprintBlock;
import com.spacecraft.content.block.multicell.MultiCellSpecs;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.ship.joint.JointKind;
import java.lang.reflect.Field;
import java.util.IdentityHashMap;
import java.util.function.Function;
import net.minecraft.core.Direction;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Articulations pour les tests unitaires : les vraies classes de blocs (bases, têtes, grand piston de deux cases), inscrites sous
 * {@code spacecraft_test:} dans le registre de Minecraft déjà amorcé. {@code ModBlocks} ne s'amorce pas ici (registres figés) ; ses propres
 * blocs se vérifient en GameTest ({@code BlueprintPartGameTests}). À n'utiliser qu'après {@code Bootstrap.bootStrap()}.
 */
final class TestJoints {
	static final Block ROTOR;
	static final Block HINGE;
	static final Block PISTON;
	/** Piston de deux cases : la principale à l'avant, l'autre derrière. */
	static final Block LARGE_PISTON;
	static final Block ROTOR_HEAD;
	static final Block HINGE_HEAD;
	static final Block PISTON_HEAD;

	static {
		// Registre rouvert le temps d'inscrire ces blocs, puis refermé : les blocs de Minecraft gardent leurs numéros.
		reopen(false, new IdentityHashMap<>());
		ROTOR = register("rotor", properties -> new JointBaseBlock(properties, JointKind.ROTOR));
		HINGE = register("hinge", properties -> new JointBaseBlock(properties, JointKind.HINGE));
		PISTON = register("piston", properties -> new JointBaseBlock(properties, JointKind.PISTON));
		LARGE_PISTON = register("large_piston", properties -> new LargePistonBlock(properties, MultiCellSpecs.PISTON_1X1X2));
		ROTOR_HEAD = register("rotor_head", properties -> new JointHeadBlock(properties, JointKind.ROTOR));
		HINGE_HEAD = register("hinge_head", properties -> new JointHeadBlock(properties, JointKind.HINGE));
		PISTON_HEAD = register("piston_head", properties -> new JointHeadBlock(properties, JointKind.PISTON));
		reopen(true, null);
	}

	private TestJoints() {
	}

	private static Block register(String name, Function<BlockBehaviour.Properties, Block> factory) {
		ResourceKey<Block> key = ResourceKey.create(Registries.BLOCK, Identifier.fromNamespaceAndPath("spacecraft_test", name));
		Block block = Registry.register(BuiltInRegistries.BLOCK, key, factory.apply(BlockBehaviour.Properties.of().setId(key)));
		// Un plan n'a que des états complets : les autres n'ont pas de numéro. Un numéro de plus de 15 bits changerait la taille des
		// palettes des autres tests.
		for (BlockState state : block.getStateDefinition().getPossibleStates()) {
			if (BuildStage.isComplete(state)) {
				Block.BLOCK_STATE_REGISTRY.add(state);
				state.initCache();
			}
		}
		if (Block.BLOCK_STATE_REGISTRY.size() > 1 << 15) {
			throw new IllegalStateException("trop d'états de blocs : " + Block.BLOCK_STATE_REGISTRY.size());
		}
		return block;
	}

	private static void reopen(boolean frozen, Object intrusiveHolders) {
		try {
			Field frozenField = MappedRegistry.class.getDeclaredField("frozen");
			Field holdersField = MappedRegistry.class.getDeclaredField("unregisteredIntrusiveHolders");
			frozenField.setAccessible(true);
			holdersField.setAccessible(true);
			frozenField.setBoolean(BuiltInRegistries.BLOCK, frozen);
			holdersField.set(BuiltInRegistries.BLOCK, intrusiveHolders);
		} catch (ReflectiveOperationException e) {
			throw new IllegalStateException("registre des blocs", e);
		}
	}

	/** Tête d'une base de cette nature. */
	static Block head(JointKind kind) {
		return switch (kind) {
			case ROTOR -> ROTOR_HEAD;
			case HINGE -> HINGE_HEAD;
			case PISTON -> PISTON_HEAD;
		};
	}

	/** Base d'une case ou tête, face avant {@code facing}, roulis {@code roll}. */
	static BlockState facing(Block block, Direction facing, int roll) {
		return block.defaultBlockState().setValue(SEBlock.FACING, facing).setValue(SEBlock.ROLL, roll);
	}

	/** Case principale du grand piston dans l'orientation d'une base d'une case ({@link #facing}). */
	static BlockState largePiston(Direction facing, int roll) {
		ShapeOrientation orientation = FacingRollBlock.orientation(facing(PISTON, facing, roll));
		return LARGE_PISTON.defaultBlockState().setValue(FootprintBlock.ORIENTATION, orientation);
	}
}
