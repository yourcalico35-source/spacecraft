package com.spacecraft.client.render.connected;

import com.spacecraft.SpaceCraft;
import com.spacecraft.content.block.armor.ArmorMaterial;
import com.spacecraft.content.block.armor.ArmorShapeBlock;
import com.spacecraft.content.block.armor.shape.ShapeConnections;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.registry.ModBlocks;
import it.unimi.dsi.fastutil.objects.Reference2IntOpenHashMap;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Qui se raccorde à qui (ARMOR_SHAPES_DESIGN, « Textures connectées ») : les cubes et les formes d'armure légère, d'armure lourde et de
 * vitre blindée, complets ou endommagés. Un code par état : matériau et géométrie ({@link ShapeConnections}) ; {@link #NONE} pour tout le
 * reste, dont les squelettes, les blocs partiels et l'ancienne pente. Table immuable, lue par les fils de maillage.
 */
final class ConnectedStates {
	/** L'état ne se raccorde à rien. */
	static final int NONE = -1;
	private static final int GEOMETRY_BITS = 12;
	private static final int GEOMETRY_MASK = (1 << GEOMETRY_BITS) - 1;

	private ConnectedStates() {
	}

	/** Code de l'état, ou {@link #NONE}. */
	static int code(BlockState state) {
		return Codes.BY_STATE.getInt(state);
	}

	static int geometry(int code) {
		return code & GEOMETRY_MASK;
	}

	/** Matériau d'un code : deux codes se raccordent s'ils ont le même. */
	static int material(int code) {
		return code >> GEOMETRY_BITS;
	}

	/** Le code est-il celui d'une vitre ? */
	static boolean isGlass(int code) {
		return material(code) == ArmorMaterial.WINDOW.ordinal();
	}

	/** Texture à bordure complète d'un état qui se raccorde : celle de son matériau, à son palier. Ses tuiles en sont la version lisse. */
	static Identifier texture(BlockState state) {
		return SpaceCraft.id("block/" + ArmorMaterial.values()[material(code(state))].texture() + (BuildStage.isComplete(state) ? "" : "_damaged"));
	}

	/** Construite à la première cuisson des modèles, registres figés. */
	private static final class Codes {
		static final Reference2IntOpenHashMap<BlockState> BY_STATE = new Reference2IntOpenHashMap<>();

		static {
			BY_STATE.defaultReturnValue(NONE);
			for (ArmorMaterial material : ArmorMaterial.values()) {
				add(material, ModBlocks.armorBlock(material));
			}
			for (Block block : ModBlocks.ARMOR_SHAPES) {
				add(((ArmorShapeBlock) block).material(), block);
			}
			BY_STATE.trim();
		}

		private static void add(ArmorMaterial material, Block block) {
			for (BlockState state : block.getStateDefinition().getPossibleStates()) {
				if (BuildStage.isOperational(state)) {
					int geometry = block instanceof ArmorShapeBlock shape ? ShapeConnections.geometry(shape.shape(), ArmorShapeBlock.orientation(state))
						: ShapeConnections.CUBE;
					BY_STATE.put(state, material.ordinal() << GEOMETRY_BITS | geometry);
				}
			}
		}
	}
}
