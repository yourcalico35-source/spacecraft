package com.spacecraft.content.block.armor;

import com.spacecraft.content.block.armor.shape.ArmorShape;
import com.spacecraft.content.block.armor.shape.ShapeGeometry;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.grid.construction.ConstructionState;
import com.spacecraft.grid.staticgrid.StaticGridManager;
import com.spacecraft.pressure.Airtightness;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.ship.ShipEntity;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.StairsShape;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.phys.AABB;
import org.jspecify.annotations.Nullable;

/**
 * Conversion facultative des anciennes pentes {@code light_armor_slope} (escaliers de P1) en formes d'armure
 * (ARMOR_SHAPES_DESIGN, décision 5, lot 2) : escalier droit → pente, angle extérieur → coin incliné, angle intérieur → noue,
 * toutes en armure légère. L'orientation est celle de la forme cible qui épouse le mieux l'escalier (accord des 512 cellules
 * de 1/8 entre la forme de collision de l'escalier et la forme exacte), demi haute comprise (base vers le haut). Le palier est
 * gardé ; l'entrée de construction aussi : les trois cibles coûtent une plaque, comme l'ancienne pente, donc ses unités
 * montées et son intégrité restent valides.
 *
 * <p>En deux temps (corrections après revue, point 1) : toutes les anciennes pentes sont d'abord relevées (position, état
 * d'origine, entrée de construction) et tous les états cibles calculés depuis cet instantané, puis écrits sans mise à jour de
 * forme des voisins ({@code UPDATE_CLIENTS | UPDATE_KNOWN_SHAPE}) : un escalier vanilla recalcule sa forme d'après ses voisins
 * ({@code StairBlock#updateShape}), une conversion écrite avec les mises à jour remodèlerait les anciennes pentes voisines pas
 * encore converties (et celles juste hors du rayon). Une erreur de calcul tombe avant la moindre écriture.
 *
 * <p><b>Irréversible</b> : à essayer sur une copie de monde ; sur le monde du joueur, seulement avec son accord et une
 * sauvegarde. Le comptage ({@code apply} faux) ne modifie rien.
 */
public final class LegacySlopeConversion {
	private static final Map<BlockState, BlockState> CACHE = new ConcurrentHashMap<>();
	/** Écriture sans mise à jour de forme des voisins ni de voisinage. */
	private static final int WRITE_FLAGS = Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE;

	/** Nature de l'escalier. */
	public enum Kind {
		STRAIGHT, OUTER, INNER
	}

	/**
	 * Bilan : nombre d'anciennes pentes par nature, dont immergées (l'eau est perdue à la conversion), entrées de construction
	 * reportées, blocs dont les faces étanches pleines changent (aucun pour les correspondances du catalogue : mêmes faces pleines),
	 * vaisseaux traités et vaisseaux ignorés (illisibles ou sans grille). Toujours, en plus : un escalier ferme aussi par l'union
	 * de ses demi-faces avec celles du voisin, une forme seulement par ses faces pleines (message du comptage).
	 */
	public record Report(int straight, int outer, int inner, int waterlogged, int entries, int airtightChanged, int ships, int skippedShips) {
		public int total() {
			return straight + outer + inner;
		}

		public Report plus(Report other) {
			return new Report(straight + other.straight, outer + other.outer, inner + other.inner, waterlogged + other.waterlogged,
				entries + other.entries, airtightChanged + other.airtightChanged, ships + other.ships, skippedShips + other.skippedShips);
		}
	}

	public static final Report EMPTY = new Report(0, 0, 0, 0, 0, 0, 0, 0);

	/** Conversion prévue d'une case : grille, position, état d'origine, état cible, entrée de construction. */
	private record Planned(GridContext context, BlockPos pos, BlockState original, BlockState target, @Nullable ConstructionState entry) {
	}

	private LegacySlopeConversion() {
	}

	public static boolean isLegacy(BlockState state) {
		return state.is(ModBlocks.LIGHT_ARMOR_SLOPE);
	}

	public static Kind kind(BlockState legacy) {
		StairsShape shape = legacy.getValue(StairBlock.SHAPE);
		return switch (shape) {
			case STRAIGHT -> Kind.STRAIGHT;
			case OUTER_LEFT, OUTER_RIGHT -> Kind.OUTER;
			case INNER_LEFT, INNER_RIGHT -> Kind.INNER;
		};
	}

	/** Forme cible d'une nature d'escalier. */
	public static ArmorShape target(Kind kind) {
		return switch (kind) {
			case STRAIGHT -> ArmorShape.SLOPE_1X1;
			case OUTER -> ArmorShape.SLOPED_CORNER;
			case INNER -> ArmorShape.INV_SLOPED_CORNER;
		};
	}

	/** État converti (forme légère, orientation canonique la plus proche, palier gardé), ou l'état lui-même s'il n'est pas une ancienne pente. */
	public static BlockState convert(BlockState legacy) {
		return isLegacy(legacy) ? CACHE.computeIfAbsent(legacy, LegacySlopeConversion::compute) : legacy;
	}

	private static BlockState compute(BlockState legacy) {
		ArmorShape shape = target(kind(legacy));
		ArmorShapeBlock block = (ArmorShapeBlock) ModBlocks.armorShape(ArmorMaterial.LIGHT, shape);
		// Forme de l'escalier au palier complet (la collision ne dépend pas du palier).
		List<AABB> boxes = legacy.setValue(BuildStage.PROPERTY, BuildStage.COMPLETE).getCollisionShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO).toAabbs();
		ShapeOrientation best = ShapeOrientation.NORTH_UP;
		int bestScore = -1;
		for (ShapeOrientation orientation : shape.canonicalOrientations()) {
			ShapeGeometry geometry = shape.geometry(orientation);
			int score = 0;
			for (int x = 0; x < 8; x++) {
				for (int y = 0; y < 8; y++) {
					for (int z = 0; z < 8; z++) {
						double cx = (x + 0.5) / 8, cy = (y + 0.5) / 8, cz = (z + 0.5) / 8;
						boolean inStairs = false;
						for (AABB box : boxes) {
							if (box.contains(cx, cy, cz)) {
								inStairs = true;
								break;
							}
						}
						if (inStairs == geometry.contains(cx, cy, cz, 1.0e-9)) {
							score++;
						}
					}
				}
			}
			if (score > bestScore) {
				bestScore = score;
				best = orientation;
			}
		}
		return block.oriented(block.defaultBlockState(), best).setValue(BuildStage.PROPERTY, BuildStage.of(legacy));
	}

	/**
	 * Anciennes pentes des chunks chargés à moins de {@code radius} blocs (horizontalement, toute la hauteur) de {@code center} ;
	 * converties si {@code apply}. La grille statique suit le changement de bloc ; l'entrée de construction est reposée.
	 */
	public static Report world(ServerLevel level, BlockPos center, int radius, boolean apply) {
		StaticGridManager grids = StaticGridManager.get(level);
		List<Planned> plan = new ArrayList<>();
		for (BlockPos pos : scan(level, center, radius)) {
			GridContext context = grids.contextAt(pos);
			BlockState original = context.getBlockState(pos);
			if (isLegacy(original)) {
				plan.add(new Planned(context, pos, original, convert(original), context.constructionState(pos)));
			}
		}
		return execute(plan, apply);
	}

	/** Positions des anciennes pentes (relevé seul, rien n'est lu deux fois ni écrit). */
	private static List<BlockPos> scan(ServerLevel level, BlockPos center, int radius) {
		List<BlockPos> found = new ArrayList<>();
		int minCx = SectionPos.blockToSectionCoord(center.getX() - radius);
		int maxCx = SectionPos.blockToSectionCoord(center.getX() + radius);
		int minCz = SectionPos.blockToSectionCoord(center.getZ() - radius);
		int maxCz = SectionPos.blockToSectionCoord(center.getZ() + radius);
		Block legacyBlock = ModBlocks.LIGHT_ARMOR_SLOPE;
		for (int cx = minCx; cx <= maxCx; cx++) {
			for (int cz = minCz; cz <= maxCz; cz++) {
				LevelChunk chunk = level.getChunkSource().getChunkNow(cx, cz);
				if (chunk == null) {
					continue;
				}
				LevelChunkSection[] sections = chunk.getSections();
				for (int index = 0; index < sections.length; index++) {
					LevelChunkSection section = sections[index];
					if (section.hasOnlyAir() || !section.maybeHas(state -> state.is(legacyBlock))) {
						continue;
					}
					int baseY = SectionPos.sectionToBlockCoord(chunk.getSectionYFromSectionIndex(index));
					for (int y = 0; y < 16; y++) {
						for (int z = 0; z < 16; z++) {
							for (int x = 0; x < 16; x++) {
								if (!section.getBlockState(x, y, z).is(legacyBlock)) {
									continue;
								}
								int wx = (cx << 4) + x;
								int wz = (cz << 4) + z;
								if (Math.abs(wx - center.getX()) <= radius && Math.abs(wz - center.getZ()) <= radius) {
									found.add(new BlockPos(wx, baseY + y, wz));
								}
							}
						}
					}
				}
			}
		}
		return found;
	}

	/**
	 * Anciennes pentes d'un vaisseau, converties si {@code apply} (journal, coque, maillage, masse : par le stockage du vaisseau).
	 * Un vaisseau illisible (ses écritures seraient ignorées) ou sans grille est ignoré et compté comme tel.
	 */
	public static Report ship(ShipEntity ship, boolean apply) {
		GridContext context = ship.gridContext();
		if (ship.isUnreadable() || context == null) {
			return new Report(0, 0, 0, 0, 0, 0, 0, 1);
		}
		List<Planned> plan = new ArrayList<>();
		ship.getStorage().forEachBlock((x, y, z, state) -> {
			if (isLegacy(state)) {
				BlockPos local = new BlockPos(x, y, z);
				plan.add(new Planned(context, local, state, convert(state), context.constructionState(local)));
			}
		});
		Report report = execute(plan, apply);
		return plan.isEmpty() ? report : report.plus(new Report(0, 0, 0, 0, 0, 0, 1, 0));
	}

	/** Bilan du relevé, puis, si {@code apply}, écriture de tous les états cibles calculés d'avance. */
	private static Report execute(List<Planned> plan, boolean apply) {
		Report report = EMPTY;
		for (Planned planned : plan) {
			BlockState original = planned.original();
			Kind kind = kind(original);
			boolean wet = original.hasProperty(BlockStateProperties.WATERLOGGED) && original.getValue(BlockStateProperties.WATERLOGGED);
			// Faces étanches pleines comparées ; les demi-faces d'escalier (union avec la demi-face voisine) disparaissent toujours.
			boolean airtightChanged = Airtightness.profile(original).sealedMask() != Airtightness.profile(planned.target()).sealedMask();
			report = report.plus(new Report(kind == Kind.STRAIGHT ? 1 : 0, kind == Kind.OUTER ? 1 : 0, kind == Kind.INNER ? 1 : 0, wet ? 1 : 0,
				planned.entry() != null ? 1 : 0, airtightChanged ? 1 : 0, 0, 0));
		}
		if (apply) {
			for (Planned planned : plan) {
				planned.context().setBlockState(planned.pos(), planned.target(), WRITE_FLAGS);
				if (planned.entry() != null) {
					// Le changement de bloc purge l'entrée : elle est reposée telle quelle (une plaque des deux côtés).
					planned.context().setConstructionState(planned.pos(), planned.entry());
				}
			}
		}
		return report;
	}
}
