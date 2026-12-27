package com.spacecraft.space.solar;

import com.spacecraft.content.block.ConstructibleBehaviour;
import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.block.multicell.FootprintBlock;
import com.spacecraft.core.TestHooks;
import com.spacecraft.core.definition.BlockSuccessors;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.grid.staticgrid.WorldGridContext;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.ShipRaycast;
import com.spacecraft.ship.math.ShipTransform;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.space.SpaceRules;
import com.spacecraft.space.earth.EarthLayouts;
import com.spacecraft.space.slice.SpaceSliceLevels;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Éclairement solaire d'une face (P6B_DESIGN §4.1), de 0 à 1, serveur :
 * <ul>
 *   <li>incidence ({@link #incidence}) : {@code n·d}, {@code d} la direction du soleil ({@link SunDirection}) ; nulle si la face
 *       lui tourne le dos et, sur une planète (dimension avec lumière du ciel), si le soleil est sous l'horizon (face vers le bas,
 *       face inclinée au crépuscule : le soleil ne passe pas à travers le sol) ;</li>
 *   <li>dans une tranche de l'espace ({@link SpaceRules#isSpaceLike}) : nulle si la Terre est entre la face et le soleil
 *       ({@link EarthShadow}, test rayon-boîte en coordonnées globales, depuis toutes les tranches, sans portée maximale ni
 *       rayon compté dans {@link SolarBudget}) ; P6C_DESIGN §I ;</li>
 *   <li>avec lumière du ciel (overworld) : le calcul P1 (exposition au ciel de la case juste devant la face, météo), étendu aux six
 *       faces, ce qui préserve l'équilibrage : un bloc plein posé contre la face l'éteint, le verre laisse passer ; un bloc en relief du
 *       mod, où la lumière du ciel entre désormais, l'éteint toujours ({@link #closesFace}) ;</li>
 *   <li>sans lumière du ciel hors de l'espace (Nether, {@link #sunless}) : toujours nulle, aucun rayon lancé ;</li>
 *   <li>sans lumière du ciel (espace) : un rayon vers le soleil, sur {@value #MAX_RAY_BLOCKS} blocs du monde (ombre des
 *       astéroïdes et constructions ; un chunk absent compte comme dégagé), puis contre les autres vaisseaux ;</li>
 *   <li>à bord, dans toutes les dimensions : un rayon local à travers les blocs du vaisseau (son ombre propre).</li>
 * </ul>
 * Un bloc arrête la lumière s'il n'est ni de l'air ni transparent à la lumière du ciel ({@code propagatesSkylightDown}) :
 * verre et vitres la laissent passer, comme en P1. Tout ou rien par rayon : pas d'ombre partielle.
 */
public final class SolarExposure {
	/** Portée des rayons dans le monde (blocs) : pas d'ombre d'un astéroïde plus lointain. */
	public static final double MAX_RAY_BLOCKS = 256.0;
	/** Décalage de l'origine d'un rayon devant la face éclairée (blocs). */
	private static final double FACE_OFFSET = 0.51;
	/** Du centre d'une face au centre de la case voisine par cette face (blocs). */
	private static final double NEIGHBOR_CENTER = 0.5;

	private SolarExposure() {
	}

	/** Le soleil n'éclaire pas ce niveau : ni lumière du ciel, ni espace (Nether, dimensions souterraines d'autres mods). */
	public static boolean sunless(ServerLevel level) {
		return !level.dimensionType().hasSkyLight() && !SpaceRules.isSpaceLike(level);
	}

	/** Nombre de rayons qu'un calcul lancera (budget, {@link SolarBudget}) : 0 dans l'overworld hors vaisseau et sans soleil. */
	public static int raysNeeded(ServerLevel level, boolean onShip) {
		if (sunless(level)) {
			return 0;
		}
		return (level.dimensionType().hasSkyLight() ? 0 : 1) + (onShip ? 1 : 0);
	}

	/**
	 * Éclairement d'une face.
	 *
	 * @param faceCenter  centre de la face (monde)
	 * @param normal      normale de la face (monde, unitaire)
	 * @param self        vaisseau porteur (ombre propre), ou null dans le monde
	 * @param selfLocal   position du bloc : dans le monde sans vaisseau, locale à bord
	 * @param localFace   face du bloc : dans le monde sans vaisseau, locale à bord
	 */
	public static float exposure(ServerLevel level, Vec3 faceCenter, Vec3 normal, @Nullable ShipEntity self, BlockPos selfLocal, Direction localFace) {
		if (sunless(level)) {
			return 0.0F;
		}
		// Case juste devant la face (ciel, météo, attribut du soleil), lue telle quelle par skyAndWeather. Dans le monde : la voisine
		// du bloc par cette face. À bord : la case du monde qui contient le centre de la case voisine locale (centre de la face tournée
		// + n·0,5), soit la voisine par la face, pour toutes les faces, d'un vaisseau aligné ; le centre de la face lui-même est sur
		// une limite de case. Les blocs du vaisseau, absents du monde, sont son ombre propre (selfShadowClear).
		BlockPos pos = self == null ? selfLocal.relative(localFace) : BlockPos.containing(faceCenter.add(normal.scale(NEIGHBOR_CENTER)));
		// Direction imposée par un environnement de test (TestHooks), sinon attribut d'environnement du niveau.
		Vec3 forced = TestHooks.sunDirection();
		Vec3 sun = forced != null ? forced.normalize() : SunDirection.at(level, pos);
		boolean skyLight = level.dimensionType().hasSkyLight();
		double incidence = incidence(normal, sun, skyLight);
		if (incidence <= 0.0) {
			return 0.0F;
		}
		if (SpaceRules.isSpaceLike(level) && inEarthShadow(level, faceCenter, normal, sun)) {
			return 0.0F;
		}
		float base;
		if (skyLight) {
			base = WorldGridContext.skyAndWeather(level, pos);
			if (base > 0.0F && closesFace(level, pos)) {
				base = 0.0F;
			}
		} else {
			Vec3 origin = faceCenter.add(normal.scale(FACE_OFFSET));
			base = SolarRaycast.isClear(new WorldOccluder(level), origin.x, origin.y, origin.z, sun.x, sun.y, sun.z, MAX_RAY_BLOCKS) ? 1.0F : 0.0F;
		}
		if (base > 0.0F && self != null && !selfShadowClear(self, selfLocal, localFace, sun)) {
			base = 0.0F;
		}
		if (base > 0.0F && !skyLight) {
			Vec3 origin = faceCenter.add(normal.scale(FACE_OFFSET));
			Vec3 end = origin.add(sun.scale(MAX_RAY_BLOCKS));
			for (ShipEntity ship : ShipManager.get(level).ships()) {
				if (ship != self && !ship.isRemoved() && ShipRaycast.clip(ship, origin, end) != null) {
					base = 0.0F;
					break;
				}
			}
		}
		return Mth.clamp((float) incidence * base, 0.0F, 1.0F);
	}

	/**
	 * Incidence du soleil sur une face, de 0 à 1 : {@code n·d} ({@code normal} et {@code sun} unitaires), nulle si la face tourne le
	 * dos au soleil ; sur une planète ({@code planet} : dimension avec lumière du ciel), nulle aussi quand le soleil est sous
	 * l'horizon ({@code d.y ≤ 0}). Pour la face du dessus ({@code n·d = d.y}), c'est la règle d'avant, de jour comme de nuit ; dans
	 * l'espace, le soleil n'a pas d'horizon.
	 */
	static double incidence(Vec3 normal, Vec3 sun, boolean planet) {
		double incidence = normal.dot(sun);
		if (incidence <= 0.0 || planet && sun.y <= 0.0) {
			return 0.0;
		}
		return incidence;
	}

	/**
	 * Ombre de la Terre (P6C_DESIGN §I, étape 10) : le rayon part du même point que celui des blocs (juste devant la face) ;
	 * la tranche du niveau donne le décalage vers le repère global (la Terre est dans la tranche 0). Niveau supposé
	 * {@link SpaceRules#isSpaceLike} (sinon : tranche 0).
	 */
	private static boolean inEarthShadow(ServerLevel level, Vec3 faceCenter, Vec3 normal, Vec3 sun) {
		Vec3 origin = faceCenter.add(normal.scale(FACE_OFFSET));
		int slice = SpaceSliceLevels.indexOf(level).orElse(0);
		return EarthShadow.isShadowed(EarthLayouts.current(level.getServer()), slice, origin, sun);
	}

	/** Rayon local à travers les blocs du vaisseau, depuis la face {@code localFace} du bloc {@code local}, vers le soleil. */
	public static boolean selfShadowClear(ShipEntity ship, BlockPos local, Direction localFace, Vec3 sunWorld) {
		ShipTransform pose = ship.getTransform();
		Vec3 sun = pose.toLocalDir(sunWorld);
		Vec3 origin = Vec3.atCenterOf(local).add(new Vec3(localFace.getStepX(), localFace.getStepY(), localFace.getStepZ()).scale(0.5 + FACE_OFFSET));
		return localRayClear(ship.getStorage(), origin, sun);
	}

	/** Rayon dans le repère local d'un stockage de vaisseau ; borné à la sortie de la boîte de ses blocs. */
	public static boolean localRayClear(ShipBlockStorage storage, Vec3 origin, Vec3 direction) {
		BoundingBox bounds = storage.bounds();
		if (bounds == null) {
			return true;
		}
		double distance = SolarRaycast.exitDistance(origin.x, origin.y, origin.z, direction.x, direction.y, direction.z,
			bounds.minX(), bounds.minY(), bounds.minZ(), bounds.maxX() + 1, bounds.maxY() + 1, bounds.maxZ() + 1);
		if (distance <= 0.0) {
			return true;
		}
		return SolarRaycast.isClear((x, y, z) -> {
			if (!bounds.isInside(x, y, z)) {
				return VoxelOccluder.CLEAR;
			}
			return occludes(storage.getBlockState(x, y, z)) ? VoxelOccluder.BLOCKED : VoxelOccluder.CLEAR;
		}, origin.x, origin.y, origin.z, direction.x, direction.y, direction.z, distance);
	}

	/** Un bloc arrête la lumière du soleil : ni air, ni transparent à la lumière du ciel (verre, vitres). */
	public static boolean occludes(BlockState state) {
		return !state.isAir() && !state.propagatesSkylightDown();
	}

	/** Le bloc du monde posé contre la face (case {@code pos}) l'éteint-il à lui seul ? Lecture non chargeante. */
	private static boolean closesFace(ServerLevel level, BlockPos pos) {
		LevelChunk chunk = level.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4);
		return chunk != null && closesFace(chunk.getBlockState(pos));
	}

	/**
	 * Blocs du mod qui étaient des cubes opaques (cubes en relief, successeurs à la vraie taille) : la lumière du ciel n'y est plus nulle
	 * (elle éclaire leurs faces en retrait), mais ils couvrent un panneau comme avant s'ils arrêtent le soleil. Les blocs à empreinte qui
	 * laissaient déjà entrer la lumière (batterie, raffinerie…), les paliers ajourés, les feuilles et l'eau gardent leur part de diffus.
	 */
	public static boolean closesFace(BlockState state) {
		Block block = state.getBlock();
		boolean opaqueBefore = block instanceof FootprintBlock ? BlockSuccessors.predecessor(block) != null
			: block instanceof SEBlock && ConstructibleBehaviour.isReliefCube(state);
		return opaqueBefore && BuildStage.isOperational(state) && occludes(state);
	}

	/** Blocs du monde en lecture non chargeante : un chunk absent ou la sortie du haut du monde arrêtent le rayon, dégagé. */
	private static final class WorldOccluder implements VoxelOccluder {
		private final ServerLevel level;
		private int chunkX = Integer.MIN_VALUE;
		private int chunkZ = Integer.MIN_VALUE;
		private @Nullable LevelChunk chunk;

		WorldOccluder(ServerLevel level) {
			this.level = level;
		}

		@Override
		public int sample(int x, int y, int z) {
			if (y > level.getMaxY()) {
				return END_CLEAR;
			}
			if (y < level.getMinY()) {
				return CLEAR;
			}
			int cx = x >> 4;
			int cz = z >> 4;
			if (cx != chunkX || cz != chunkZ) {
				chunkX = cx;
				chunkZ = cz;
				chunk = level.getChunkSource().getChunkNow(cx, cz);
			}
			if (chunk == null) {
				return END_CLEAR;
			}
			LevelChunkSection section = chunk.getSection(chunk.getSectionIndex(y));
			if (section.hasOnlyAir()) {
				return CLEAR;
			}
			return occludes(section.getBlockState(x & 15, y & 15, z & 15)) ? BLOCKED : CLEAR;
		}
	}
}
