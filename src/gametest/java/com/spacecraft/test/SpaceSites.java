package com.spacecraft.test;

import com.spacecraft.pressure.PressureService;
import com.spacecraft.pressure.Room;
import com.spacecraft.pressure.RoomStatus;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.gametest.framework.GameTestSequence;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Sites de l'End des GameTests des fluides et des cultures de l'espace ({@code SpaceFluidGameTests}, {@code SpaceCropGameTests}) et de
 * la météo sous les vaisseaux ({@code ShipWeatherGameTests}),
 * environnement {@code space_slices} : l'End y joue la tranche 0 (le Nether, tranche 1, a {@code water_evaporates}).
 *
 * <p>Deux rangées de {@value #PER_ROW} sites : le site {@code n} est centré en (−312 − 48·(n mod 7) ; 100 ; 568 − 48·(n div 7)),
 * au milieu d'un chunk, dans le vide entre l'île centrale (rayon d'environ 200 blocs) et les îles extérieures (au-delà de
 * 1 024 blocs) : de 606 à 826 blocs de l'origine, et moins de 860 pour les coins de leurs chunks. Les 3 × 3 chunks d'un site
 * sont forcés le temps du test ; deux sites voisins, dans une rangée ou d'une rangée à l'autre, ne partagent aucun chunk (48
 * blocs, trois chunks). Aucun autre GameTest ne bâtit dans ce quart de l'End (les Terres de test sont en (600 ; −600) et
 * (600 ; 600), les autres tests de tranches loin de y = 100). Numéros pris ({@value #SITES} au plus) :
 * <ul>
 *   <li>0 à 4 : {@code SpaceFluidGameTests} ;</li>
 *   <li>5 à 12 : {@code SpaceCropGameTests} ;</li>
 *   <li>13 : {@code ShipWeatherGameTests}.</li>
 * </ul>
 */
final class SpaceSites {
	/**
	 * Écriture de nettoyage : sans mise à jour des voisins ni objet lâché (plante privée de son sol, contenu d'un distributeur).
	 */
	private static final int QUIET = Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE | Block.UPDATE_SUPPRESS_DROPS
		| Block.UPDATE_SKIP_BLOCK_ENTITY_SIDEEFFECTS;

	/** Sites par rangée. */
	private static final int PER_ROW = 7;
	/** Nombre de sites (deux rangées). */
	private static final int SITES = 2 * PER_ROW;

	private SpaceSites() {
	}

	/** Centre du site {@code n} (de 0 à {@value #SITES} − 1). */
	static BlockPos site(int n) {
		if (n < 0 || n >= SITES) {
			throw new IllegalArgumentException("site de l'End hors des deux rangées : " + n);
		}
		return new BlockPos(-312 - 48 * (n % PER_ROW), 100, 568 - 48 * (n / PER_ROW));
	}

	/** Force (ou libère) les 3 × 3 chunks du site. */
	static void force(ServerLevel level, BlockPos site, boolean force) {
		ChunkPos chunk = ChunkPos.containing(site);
		for (int dx = -1; dx <= 1; dx++) {
			for (int dz = -1; dz <= 1; dz++) {
				level.setChunkForced(chunk.x() + dx, chunk.z() + dz, force);
			}
		}
	}

	/** Chunks du site forcés et générés tout de suite, puis attente qu'ils tiquent (blocs et entités). */
	static GameTestSequence prepare(GameTestHelper helper, ServerLevel level, BlockPos site) {
		force(level, site, true);
		OrbitGameTests.generate(level, Vec3.atCenterOf(site), 1);
		return helper.startSequence().thenWaitUntil(() -> {
			if (!level.isPositionEntityTicking(site)) {
				OrbitGameTests.letLoadersWork();
				throw helper.assertionException("chunks de l'End pas encore prêts autour de " + site.toShortString());
			}
		});
	}

	/** Remet de l'air dans la boîte (du haut vers le bas, sans mise à jour des voisins) et libère les chunks du site. */
	static void release(ServerLevel level, BlockPos site, BlockPos min, BlockPos max) {
		for (int y = max.getY(); y >= min.getY(); y--) {
			for (int x = min.getX(); x <= max.getX(); x++) {
				for (int z = min.getZ(); z <= max.getZ(); z++) {
					level.setBlock(new BlockPos(x, y, z), Blocks.AIR.defaultBlockState(), QUIET);
				}
			}
		}
		force(level, site, false);
	}

	/** Coquille creuse (parois d'un bloc) entre deux coins absolus. */
	static void shell(ServerLevel level, BlockPos min, BlockPos max, BlockState wall) {
		for (int x = min.getX(); x <= max.getX(); x++) {
			for (int y = min.getY(); y <= max.getY(); y++) {
				for (int z = min.getZ(); z <= max.getZ(); z++) {
					if (x == min.getX() || x == max.getX() || y == min.getY() || y == max.getY() || z == min.getZ() || z == max.getZ()) {
						level.setBlockAndUpdate(new BlockPos(x, y, z), wall);
					}
				}
			}
		}
	}

	/** Plateforme d'un bloc d'épaisseur, de {@code min} à {@code max} (même y). */
	static void floor(ServerLevel level, BlockPos min, BlockPos max, BlockState block) {
		for (int x = min.getX(); x <= max.getX(); x++) {
			for (int z = min.getZ(); z <= max.getZ(); z++) {
				level.setBlockAndUpdate(new BlockPos(x, min.getY(), z), block);
			}
		}
	}

	/** La lumière de bloc a atteint 9 (seuil des cultures et des pousses) à chacune de ces cases. */
	static void assertLit(GameTestHelper helper, ServerLevel level, BlockPos... cells) {
		for (BlockPos cell : cells) {
			int light = level.getRawBrightness(cell, 0);
			if (light < 9) {
				throw helper.assertionException("lumière pas encore prête en " + cell.toShortString() + " : " + light);
			}
		}
	}

	/** Pièce du monde de la case, calculée tout de suite ; étanche exigée. */
	static Room sealedRoom(GameTestHelper helper, ServerLevel level, BlockPos cell) {
		Room room = PressureService.world(level).computeNow(cell.asLong(), level.getGameTime());
		helper.assertTrue(room != null && room.status() == RoomStatus.SEALED, "pièce étanche attendue en " + cell.toShortString() + " : " + room);
		return room;
	}

	/** Fixe l'O2 de la pièce à {@code ratio} de sa capacité. */
	static void fill(GameTestHelper helper, ServerLevel level, Room room, double ratio) {
		helper.assertTrue(PressureService.world(level).setOxygen(room, room.capacity() * ratio), "O2 refusé par " + room);
	}

	/** Pièce indexée à la case (sans calcul). */
	static @Nullable Room roomAt(ServerLevel level, BlockPos cell) {
		return PressureService.world(level).roomAt(cell);
	}

	/** {@code count} tics aléatoires forcés de l'état de la case (relu à chaque fois), graine fixe. */
	static void randomTicks(ServerLevel level, BlockPos pos, int count, long seed) {
		RandomSource random = RandomSource.create(seed);
		for (int i = 0; i < count; i++) {
			level.getBlockState(pos).randomTick(level, pos, random);
		}
	}
}
