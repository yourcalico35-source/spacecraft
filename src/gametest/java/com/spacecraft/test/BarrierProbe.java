package com.spacecraft.test;

import com.spacecraft.SpaceCraft;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.dock.ShipCluster;
import java.lang.reflect.Field;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestInfo;
import net.minecraft.gametest.framework.GameTestTicker;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3d;
import org.jspecify.annotations.Nullable;

/**
 * Diagnostic des barrières des zones de GameTest (8 × 8 × 8, murs et plafond de barrières) : un vaisseau qui les heurte reçoit des
 * chocs qui faussent les mesures de vol (vitesse, rotation, dégâts). Activé par {@code -Dspacecraft.test.barrierProbe=true}
 * ({@code ./gradlew runGameTest -PgameTestJvmArgs=-Dspacecraft.test.barrierProbe=true}) : à la fin de chaque tick, pour chaque vaisseau
 * en contact avec le monde pendant le tick, cherche dans la boîte monde de sa coque ({@link ShipEntity#getWorldBounds()}, gonflée de
 * 0,05 bloc ; la boîte de l'entité ne fait qu'un bloc) les blocs de barrière qui touchent l'une de ses cases (boîte de la case dans
 * le monde, à 0,05 bloc près) et journalise une fois par test et par vaisseau la ligne {@code [Barrières] <test> : …}, avec la
 * position relative de la barrière dans la zone du test. Rien n'est vérifié ni modifié : c'est une sonde, sans effet sur les tests.
 * La recherche elle-même ({@link #touchingBarrier}) est vérifiée par {@code BarrierProbeGameTests}.
 *
 * <p>Tolérance réglable par {@code -Dspacecraft.test.barrierProbe.touch=<blocs>} ({@value #TOUCH} par défaut) : à 0,3, la sonde
 * signale aussi le vaisseau en contact avec le monde qui passe près d'une barrière sans la toucher (journalisé à part du contact
 * franc). Seul compte un vaisseau qui a des contacts pendant le tick : un vaisseau immobile ou endormi contre un mur n'en a pas et
 * n'est jamais signalé (le balayage purement géométrique du 2026-11-05, non versionné, le comptait). Chaque vaisseau est rattaché,
 * à sa première apparition, au test dont la colonne de zone (x, z de la structure, toutes hauteurs, même dimension) le contient :
 * une barrière hors de toute zone (dalle posée en altitude par un test) est ainsi rapportée au test qui a fait apparaître le vaisseau.
 * Les cases de tous les membres d'un groupe amarré sont examinées.
 */
public final class BarrierProbe {
	/** Écart admis entre la boîte d'une case du vaisseau et celle de la barrière (bloc). */
	private static final double TOUCH = 0.05;
	/** Écart admis par la sonde en marche ({@code spacecraft.test.barrierProbe.touch}, {@value #TOUCH} par défaut). */
	private static double probeTouch = TOUCH;
	/**
	 * Au plus ce nombre de barrières examinées par vaisseau et par tick : la boîte d'un grand vaisseau tourné couvre des pans de mur
	 * qu'il ne touche pas ; 125 cases lues par barrière, soit au plus ≈ 1 ms par tick et par vaisseau en contact.
	 */
	private static final int MAX_BARRIERS = 512;

	private static final Set<String> reported = new HashSet<>();
	/** Test (et position d'apparition) de chaque vaisseau vu par la sonde, relevés à sa première apparition. */
	private static final Map<UUID, String> spawnedIn = new HashMap<>();
	/** Vaisseaux déjà signalés au contact franc : plus réexaminés. */
	private static final Set<UUID> firmReported = new HashSet<>();
	private static @Nullable Field testInfos;

	private BarrierProbe() {
	}

	static void registerIfEnabled() {
		if (!Boolean.getBoolean("spacecraft.test.barrierProbe")) {
			return;
		}
		String touch = System.getProperty("spacecraft.test.barrierProbe.touch");
		if (touch != null) {
			try {
				probeTouch = Math.max(TOUCH, Double.parseDouble(touch));
			} catch (NumberFormatException e) {
				SpaceCraft.LOGGER.warn("[Barrières] tolérance illisible « {} » : {} bloc", touch, TOUCH);
			}
		}
		SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[Barrières] sonde active (tolérance %.2f bloc) : contacts des vaisseaux avec"
			+ " les barrières des zones de test journalisés", probeTouch));
		ServerTickEvents.END_SERVER_TICK.register(BarrierProbe::tick);
	}

	private static void tick(MinecraftServer server) {
		try {
			for (ServerLevel level : server.getAllLevels()) {
				for (Entity entity : level.getAllEntities()) {
					if (!(entity instanceof ShipEntity ship) || ship.isRemoved()) {
						continue;
					}
					spawnedIn.computeIfAbsent(ship.getUUID(), id -> spawnOwner(ship));
					if (ship.getCollisionBody().tickContactCount() > 0) {
						probe(level, ship);
					}
				}
			}
		} catch (RuntimeException e) {
			// Une sonde ne doit jamais faire échouer un test.
			SpaceCraft.LOGGER.warn("[Barrières] sonde en échec", e);
		}
	}

	/**
	 * Le corps de collision d'un groupe amarré est celui de son membre-repère, avec une partie par membre ({@code ClusterBody}) : ses
	 * contacts peuvent venir de n'importe quel membre, dont les cases sont donc toutes examinées.
	 */
	private static void probe(ServerLevel level, ShipEntity ship) {
		ShipCluster cluster = ship.dock().cluster();
		List<ShipEntity> members = cluster != null && cluster.frame() == ship ? List.copyOf(cluster.members()) : List.of(ship);
		for (ShipEntity member : members) {
			if (firmReported.contains(member.getUUID())) {
				continue;
			}
			BlockPos barrier = touchingBarrier(level, member, probeTouch);
			if (barrier != null) {
				// Tolérance élargie : contact franc (à TOUCH près) distingué d'un simple passage à moins de probeTouch.
				BlockPos firm = probeTouch > TOUCH ? touchingBarrier(level, member, TOUCH) : barrier;
				report(level, member, ship, firm != null ? firm : barrier, firm != null);
			}
		}
	}

	/**
	 * Première barrière (ordre de balayage) qu'une case du vaisseau touche à {@value #TOUCH} bloc près, cherchée dans la boîte monde de
	 * la coque ({@link ShipEntity#getWorldBounds()}) gonflée de {@value #TOUCH} ; {@code null} s'il n'y en a pas (ou au-delà de
	 * {@value #MAX_BARRIERS} barrières examinées).
	 */
	static @Nullable BlockPos touchingBarrier(ServerLevel level, ShipEntity ship) {
		return touchingBarrier(level, ship, TOUCH);
	}

	/** Comme {@link #touchingBarrier(ServerLevel, ShipEntity)}, à {@code touch} bloc près. */
	static @Nullable BlockPos touchingBarrier(ServerLevel level, ShipEntity ship, double touch) {
		AABB bounds = ship.getWorldBounds().inflate(touch);
		int examined = 0;
		for (BlockPos pos : BlockPos.betweenClosed(BlockPos.containing(bounds.minX, bounds.minY, bounds.minZ),
			BlockPos.containing(bounds.maxX, bounds.maxY, bounds.maxZ))) {
			if (!level.getBlockState(pos).is(Blocks.BARRIER)) {
				continue;
			}
			if (++examined > MAX_BARRIERS) {
				return null;
			}
			BlockPos barrier = pos.immutable();
			if (touches(ship, barrier, touch)) {
				return barrier;
			}
		}
		return null;
	}

	/** Une case du vaisseau, dans le monde (boîte de la case tournée), touche la barrière à {@code touch} bloc près. */
	private static boolean touches(ShipEntity ship, BlockPos barrier, double touch) {
		AABB target = new AABB(barrier).inflate(touch);
		Vector3d local = ship.getTransform().worldToLocal(barrier.getX() + 0.5, barrier.getY() + 0.5, barrier.getZ() + 0.5, new Vector3d());
		// Cases du vaisseau à moins de 2 blocs de la barrière, dans le repère local.
		int cx = (int) Math.floor(local.x);
		int cy = (int) Math.floor(local.y);
		int cz = (int) Math.floor(local.z);
		for (int x = cx - 2; x <= cx + 2; x++) {
			for (int y = cy - 2; y <= cy + 2; y++) {
				for (int z = cz - 2; z <= cz + 2; z++) {
					if (ship.getStorage().getBlockState(x, y, z).isAir()) {
						continue;
					}
					if (ship.getTransform().toWorldAabb(x, y, z, x + 1, y + 1, z + 1).intersects(target)) {
						return true;
					}
				}
			}
		}
		return false;
	}

	/** {@code body} : vaisseau qui porte le corps de collision (le repère d'un groupe amarré, sinon {@code ship} lui-même). */
	private static void report(ServerLevel level, ShipEntity ship, ShipEntity body, BlockPos barrier, boolean firm) {
		GameTestInfo test = owner(level, barrier, 1.5);
		String name;
		BlockPos relative;
		if (test != null) {
			name = test.id().toString();
			relative = barrier.subtract(test.getTestOrigin());
		} else {
			// Barrière d'aucune zone en cours (dalle posée par un test, reste d'une zone) : rapportée au test le plus proche, et au
			// test qui a fait apparaître le vaisseau.
			GameTestInfo near = owner(level, barrier, 24.0);
			name = (near == null ? "(hors zone de test" : "(hors zone, près de " + near.id() + " " + bounds(near))
				+ " ; vaisseau apparu " + spawnedIn.computeIfAbsent(ship.getUUID(), id -> spawnOwner(ship)) + ")";
			relative = near == null ? barrier : barrier.subtract(near.getTestOrigin());
		}
		// Clé stable : le nom ci-dessus dépend des tests en cours (test le plus proche d'une barrière hors zone).
		if (!reported.add(ship.getUUID() + "|" + firm + "|" + (test == null ? "hors zone" : test.id()))) {
			return;
		}
		if (firm) {
			firmReported.add(ship.getUUID());
		}
		String touch = firm ? "touche la barrière" : String.format(Locale.ROOT, "passe à moins de %.2f bloc de la barrière", probeTouch);
		String group = body == ship ? "" : " (membre du groupe de " + body.getId() + ")";
		SpaceCraft.LOGGER.warn(String.format(Locale.ROOT, "[Barrières] %s : vaisseau %d%s (%d blocs, y = %.1f) %s en %s (relatif %s) au tick %d,"
			+ " vitesse %.2f m/s, contacts du tick %d", name, ship.getId(), group, ship.getStorage().blockCount(), ship.getY(), touch,
			barrier.toShortString(), relative.toShortString(), level.getGameTime(), ship.getVelocity().length(),
			body.getCollisionBody().tickContactCount()));
	}

	/**
	 * Test dont la colonne de zone (x, z de la structure à 1,5 bloc près, toutes hauteurs) contient le vaisseau à sa première
	 * apparition, le plus proche en hauteur, avec la position d'apparition relative à son origine.
	 */
	private static String spawnOwner(ShipEntity ship) {
		GameTestInfo best = null;
		double bestDy = Double.MAX_VALUE;
		for (GameTestInfo info : infos()) {
			AABB structure = info.getLevel() == ship.level() ? bounds(info) : null;
			if (structure == null) {
				continue;
			}
			AABB bounds = structure.inflate(1.5);
			if (ship.getX() < bounds.minX || ship.getX() > bounds.maxX || ship.getZ() < bounds.minZ || ship.getZ() > bounds.maxZ) {
				continue;
			}
			double dy = ship.getY() < bounds.minY ? bounds.minY - ship.getY() : Math.max(0.0, ship.getY() - bounds.maxY);
			if (dy < bestDy) {
				bestDy = dy;
				best = info;
			}
		}
		if (best == null) {
			return String.format(Locale.ROOT, "hors de toute zone en (%.1f, %.1f, %.1f)", ship.getX(), ship.getY(), ship.getZ());
		}
		BlockPos origin = best.getTestOrigin();
		return String.format(Locale.ROOT, "dans %s en (%.1f, %.1f, %.1f) relatif", best.id(), ship.getX() - origin.getX(),
			ship.getY() - origin.getY(), ship.getZ() - origin.getZ());
	}

	/**
	 * Test en cours, dans {@code level}, dont la zone élargie de {@code margin} (1,5 : structure et enveloppe de barrières) contient la
	 * barrière.
	 */
	private static @Nullable GameTestInfo owner(ServerLevel level, BlockPos barrier, double margin) {
		for (GameTestInfo info : infos()) {
			AABB structure = info.getLevel() == level ? bounds(info) : null;
			if (structure != null && structure.inflate(margin).contains(Vec3.atCenterOf(barrier))) {
				return info;
			}
		}
		return null;
	}

	/** Boîte de la structure du test ; {@code null} si son bloc d'instance est introuvable (zone pas encore posée ou déjà retirée). */
	private static @Nullable AABB bounds(GameTestInfo info) {
		try {
			return info.getStructureBounds();
		} catch (IllegalStateException e) {
			return null;
		}
	}

	@SuppressWarnings("unchecked")
	private static Collection<GameTestInfo> infos() {
		try {
			if (testInfos == null) {
				Field field = GameTestTicker.class.getDeclaredField("testInfos");
				field.setAccessible(true);
				testInfos = field;
			}
			return (Collection<GameTestInfo>) testInfos.get(GameTestTicker.SINGLETON);
		} catch (ReflectiveOperationException e) {
			return List.of();
		}
	}
}
