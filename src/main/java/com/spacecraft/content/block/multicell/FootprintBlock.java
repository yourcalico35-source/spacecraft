package com.spacecraft.content.block.multicell;

import com.spacecraft.content.block.OrientedBlock;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.grid.construction.MultiCellBlock;
import com.spacecraft.ship.math.AxisRotation;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.EnumProperty;
import net.minecraft.world.level.block.state.properties.IntegerProperty;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3d;
import org.jspecify.annotations.Nullable;

/**
 * Bloc à empreinte (MULTICELL_DESIGN, décisions 1 à 4) : un bloc fonctionnel qui occupe sa taille SE en cases, décrit par une
 * {@link MultiCellSpec}. Chaque case est un état du même bloc, de propriétés {@code part} (indice de la case, absente pour une
 * empreinte d'une case), {@link #ORIENTATION} (24 orientations, instance distincte de celle des formes d'armure) et
 * {@code build_stage}. La case principale porte la block entity et l'entrée de construction.
 *
 * <p>Interface plutôt que classe : elle porte ce que les services et le client lisent (cases, orientation, aides de repère) ;
 * le comportement de bloc vit dans {@link FootprintEntityBlock}. {@link MultiCellBlock} y est réalisé en O(1) par case
 * ({@link #declaresSecondary}), {@link OrientedBlock} sans représentants canoniques (aucune symétrie : l'indice de case suit la
 * rotation).
 */
public interface FootprintBlock extends MultiCellBlock, OrientedBlock {
	/** Orientation des blocs à empreinte (24 valeurs, {@code NORTH_UP} = modèle tel quel). */
	EnumProperty<ShapeOrientation> ORIENTATION = EnumProperty.create("orientation", ShapeOrientation.class);

	/** Définition du bloc. */
	MultiCellSpec spec();

	/** Propriété d'indice de case, null pour une empreinte d'une case (mode dégénéré). */
	@Nullable IntegerProperty partProperty();

	// --- Lecture d'un état ---------------------------------------------------------------------------------

	/** Orientation d'un état de bloc à empreinte. */
	static ShapeOrientation orientation(BlockState state) {
		return state.getValue(ORIENTATION);
	}

	/** Indice de case d'un état de ce bloc (0 sans propriété {@code part}). */
	default int part(BlockState state) {
		IntegerProperty property = partProperty();
		return property == null ? 0 : state.getValue(property);
	}

	/** État de la case {@code part} du même bloc, même orientation et même palier que {@code state}. */
	default BlockState cellState(BlockState state, int part) {
		IntegerProperty property = partProperty();
		return property == null ? state : state.setValue(property, part);
	}

	/** L'état est-il celui de la case principale ? */
	default boolean isMain(BlockState state) {
		return part(state) == spec().footprint().mainPart();
	}

	/**
	 * {@code other} est-il la case {@code part} attendue d'un bloc d'orientation {@code orientation} (même bloc, même orientation,
	 * même indice ; le palier n'est pas comparé) ?
	 */
	default boolean isCell(BlockState other, ShapeOrientation orientation, int part) {
		return other.getBlock() == this && orientation(other) == orientation && part(other) == part;
	}

	// --- Cases (MultiCellBlock) ----------------------------------------------------------------------------

	@Override
	default BlockPos mainCell(BlockState state, BlockPos pos) {
		int part = part(state);
		Footprint footprint = spec().footprint();
		return part == footprint.mainPart() ? pos : footprint.mainOf(pos, orientation(state), part);
	}

	@Override
	default List<Cell> secondaryCells(BlockState mainState, BlockPos mainPos) {
		Footprint footprint = spec().footprint();
		if (footprint.single()) {
			return List.of();
		}
		ShapeOrientation orientation = orientation(mainState);
		List<Cell> cells = new ArrayList<>(footprint.parts() - 1);
		for (int part = 0; part < footprint.parts(); part++) {
			if (part != footprint.mainPart()) {
				cells.add(new Cell(footprint.cell(mainPos, orientation, part), cellState(mainState, part)));
			}
		}
		return cells;
	}

	@Override
	default int cellCount(BlockState state) {
		return spec().parts();
	}

	/**
	 * O(1) : la case principale (même bloc, reconnue par {@link #mainCell}) a la même orientation ; la position de la case
	 * secondaire découle alors de son propre indice.
	 */
	@Override
	default boolean declaresSecondary(BlockState mainState, BlockPos mainPos, BlockPos pos, BlockState state) {
		return orientation(mainState) == orientation(state) && isMain(mainState) && !isMain(state);
	}

	@Override
	default @Nullable BlockState mainStateOf(BlockState secondary) {
		return cellState(secondary, spec().footprint().mainPart());
	}

	@Override
	default boolean orphanIsDebris() {
		return true;
	}

	// --- Orientation (OrientedBlock) -----------------------------------------------------------------------

	@Override
	default ShapeOrientation orientationOf(BlockState state) {
		return orientation(state);
	}

	@Override
	default ShapeOrientation canonicalOrientation(ShapeOrientation orientation) {
		return orientation;
	}

	@Override
	default BlockState oriented(BlockState state, ShapeOrientation orientation) {
		return state.setValue(ORIENTATION, orientation);
	}

	/** Rotation d'un bloc posé (désassemblage, plans, fusion) : orientation composée, indice de case inchangé. */
	@Override
	default BlockState rotated(BlockState state, AxisRotation rotation) {
		return state.setValue(ORIENTATION, orientation(state).then(rotation));
	}

	// --- Aides de repère (décision 4) --------------------------------------------------------------------------

	/** Face avant (image du nord du modèle) d'un état de bloc à empreinte. */
	static Direction front(BlockState state) {
		return orientation(state).north();
	}

	/** Haut (image du haut du modèle). */
	static Direction up(BlockState state) {
		return orientation(state).up();
	}

	/** Face de la grille où va la face {@code modelFace} du modèle. */
	static Direction toGrid(BlockState state, Direction modelFace) {
		return orientation(state).rotation().apply(modelFace);
	}

	/** Toutes les cases (case principale comprise, dans l'ordre des indices) du bloc dont l'état {@code state} occupe {@code pos}. */
	static List<BlockPos> cells(BlockState state, BlockPos pos) {
		FootprintBlock block = (FootprintBlock) state.getBlock();
		Footprint footprint = block.spec().footprint();
		BlockPos main = block.mainCell(state, pos);
		List<BlockPos> cells = new ArrayList<>(footprint.parts());
		for (int part = 0; part < footprint.parts(); part++) {
			cells.add(footprint.cell(main, orientation(state), part));
		}
		return cells;
	}

	/** Centre du bloc entier (repère de la grille) d'une case principale en {@code mainPos}. */
	static Vec3 center(BlockState state, BlockPos mainPos) {
		FootprintBlock block = (FootprintBlock) state.getBlock();
		Vector3d center = block.spec().footprint().center(orientation(state));
		return new Vec3(mainPos.getX() + center.x, mainPos.getY() + center.y, mainPos.getZ() + center.z);
	}

	/**
	 * Point du modèle (en blocs, origine au coin ouest-bas-nord de l'empreinte, comme la maquette ÷ 16) dans le repère de la grille,
	 * pour une case principale en {@code mainPos}.
	 */
	static Vec3 toGrid(BlockState state, BlockPos mainPos, Vec3 model) {
		return toGrid(((FootprintBlock) state.getBlock()).spec().footprint(), orientation(state), mainPos, model);
	}

	/** Même point, pour une empreinte et une orientation données. */
	static Vec3 toGrid(Footprint footprint, ShapeOrientation orientation, BlockPos mainPos, Vec3 model) {
		int m = footprint.mainPart();
		// Repère centré sur le centre de la case principale, tourné, puis ramené au coin de la case principale.
		Vector3d rotated = orientation.rotation().transform(model.x - footprint.x(m) - 0.5, model.y - footprint.y(m) - 0.5,
			model.z - footprint.z(m) - 0.5, new Vector3d());
		return new Vec3(mainPos.getX() + 0.5 + rotated.x, mainPos.getY() + 0.5 + rotated.y, mainPos.getZ() + 0.5 + rotated.z);
	}

	/**
	 * Cases dont la face {@code modelFace} du modèle est sur l'enveloppe (face fonctionnelle : tuyère, outil, échantillonnage). Une
	 * face tournée vers une case absente d'une empreinte creuse compte comme face d'enveloppe : un L de 1 × 2 × 2 sans sa case
	 * avant-haut rendrait pour NORTH la case avant du bas <b>et</b> la case arrière du haut, dont la face nord donne sur la case
	 * absente. Aucune spec de production n'est creuse (le cockpit est une boîte pleine) ; l'empreinte creuse reste un outil générique.
	 */
	static List<BlockPos> faceCells(BlockState state, BlockPos mainPos, Direction modelFace) {
		FootprintBlock block = (FootprintBlock) state.getBlock();
		Footprint footprint = block.spec().footprint();
		List<BlockPos> cells = new ArrayList<>();
		for (int part = 0; part < footprint.parts(); part++) {
			if (footprint.onEnvelope(part, modelFace)) {
				cells.add(footprint.cell(mainPos, orientation(state), part));
			}
		}
		return cells;
	}
}
