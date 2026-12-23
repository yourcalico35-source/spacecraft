package com.spacecraft.client.weather;

import com.spacecraft.client.ship.ClientShipState;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.math.ShipTransform;
import com.spacecraft.ship.weather.ShipRainColumns;
import com.spacecraft.ship.weather.ShipRainShelter;
import java.util.ArrayList;
import java.util.List;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLevelEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * La pluie et la neige s'arrêtent sous les vaisseaux, côté client (chantier « weather ») : rendu des colonnes de pluie (M19,
 * {@code WeatherEffectRenderer#extractRenderState}), éclaboussures et son de la pluie (M20, {@code ClientLevel#tickWeatherEffects}).
 * Même règle que le serveur ({@link ShipRainShelter}) : verticale du centre de chaque colonne, cases qui arrêtent la pluie.
 *
 * <p><b>Rendu (une fois par image).</b> {@link #beginFrame} retient les vaisseaux proches de la caméra et leur pose de <em>rendu</em>
 * (interpolée, celle de leur maillage à cette image) ; {@link #columnHeight} remonte la « hauteur du terrain » de vanilla jusqu'au
 * toit du vaisseau ({@link ShipRainShelter#rainFloor}) : la colonne ne descend plus dans la cabine ni sous la coque.
 *
 * <p><b>Particules et son (une fois par tick).</b> {@link #beginTick} retient les vaisseaux et leur pose du tick ;
 * {@link #heightmapPos} remonte la case de la carte des hauteurs au-dessus du toit ({@link ShipRainShelter#heightmapCell}) : pas
 * d'éclaboussure sous un vaisseau, et le son est celui de la pluie au-dessus de soi ({@code WEATHER_RAIN_ABOVE}) quand un toit de
 * vaisseau couvre la caméra. L'éclaboussure sur le toit lui-même n'est pas créée ({@link #keepParticle}) : vanilla la poserait sur le
 * bloc du monde à cet endroit (de l'air).
 *
 * <p>Fil du client seulement. Sans vaisseau proche, une lecture de liste par colonne.
 */
public final class ClientRainShelter {
	/** Marge horizontale des candidats de l'index (blocs) : la pose de rendu peut suivre celle du tick de quelques blocs. */
	private static final double INDEX_MARGIN = 16.0;
	/** Écart vertical des particules de pluie de vanilla autour de la caméra ({@code tickWeatherEffects}). */
	private static final int PARTICLE_RANGE = 10;

	private static final Frame FRAME = new Frame();
	private static final Frame TICK = new Frame();
	private static final ShipRainColumns.Hit HIT = new ShipRainColumns.Hit();
	private static final List<ShipEntity> CANDIDATES = new ArrayList<>();

	private static long frames;
	private static long ticks;
	private static long columnsRaised;
	private static long cellsRaised;
	private static long particlesSuppressed;
	/** Sonde des tests : positions des éclaboussures gardées (null hors des tests). */
	private static @Nullable List<Vec3> keptProbe;

	/** Vaisseaux retenus pour une image ou un tick, avec leur pose et leur boîte monde à cette pose. */
	private static final class Frame {
		final List<ShipEntity> ships = new ArrayList<>();
		final List<ShipTransform> poses = new ArrayList<>();
		final List<AABB> boxes = new ArrayList<>();
		@Nullable ClientLevel level;
		int floorY;
		double ceiling;

		void clear() {
			ships.clear();
			poses.clear();
			boxes.clear();
			level = null;
		}

		boolean active() {
			return level != null;
		}
	}

	private ClientRainShelter() {
	}

	/** Oubli de tout ce qui est retenu à la déconnexion et au changement de niveau (revue M6). */
	public static void initialize() {
		ClientPlayConnectionEvents.DISCONNECT.register((listener, client) -> client.execute(ClientRainShelter::reset));
		ClientLevelEvents.AFTER_CLIENT_LEVEL_CHANGE.register((client, level) -> reset());
	}

	/** Vide les listes statiques (vaisseaux retenus pour l'image et le tick, candidats). Fil du client. */
	public static void reset() {
		FRAME.clear();
		TICK.clear();
		CANDIDATES.clear();
	}

	// --- Rendu (M19) ---------------------------------------------------------------------------------------------------------

	/**
	 * Début de l'extraction de la pluie d'une image : vaisseaux dont la boîte à la pose de rendu recoupe le carré des colonnes
	 * ({@code cameraPos} ± rayon de la météo) au-dessus du bas des colonnes ({@code caméra − rayon}).
	 */
	public static void beginFrame(ClientLevel level, float partialTick, Vec3 cameraPos) {
		FRAME.clear();
		if (!ShipRainShelter.ENABLED) {
			return;
		}
		ShipRainShelter.setClientThread(Thread.currentThread());
		if (level.getRainLevel(partialTick) <= 0.0F) {
			return;
		}
		frames++;
		int radius = Minecraft.getInstance().options.weatherRadius().get();
		collect(FRAME, level, cameraPos, radius, Mth.floor(cameraPos.y) - radius, partialTick, true);
	}

	/** Fin de l'extraction de la pluie d'une image : les vaisseaux retenus sont oubliés (rien n'est gardé d'un monde quitté). */
	public static void endFrame() {
		FRAME.clear();
	}

	/**
	 * Hauteur du terrain de vanilla en {@code (x, z)} ({@code getHeight(MOTION_BLOCKING)}), remontée au toit d'un vaisseau retenu
	 * par {@link #beginFrame} s'il est plus haut : bas entier de la colonne de pluie.
	 */
	public static int columnHeight(int x, int z, int vanilla) {
		if (!FRAME.active()) {
			return vanilla;
		}
		int best = vanilla;
		double cx = x + 0.5;
		double cz = z + 0.5;
		double yLow = Math.max(vanilla, FRAME.floorY);
		for (int i = 0; i < FRAME.ships.size(); i++) {
			AABB box = FRAME.boxes.get(i);
			if (cx < box.minX || cx > box.maxX || cz < box.minZ || cz > box.maxZ) {
				continue;
			}
			double top = Math.min(box.maxY, FRAME.ceiling);
			if (top > yLow && ShipRainShelter.roofAbove(FRAME.ships.get(i), FRAME.poses.get(i), cx, cz, yLow, top, HIT)) {
				best = Math.max(best, ShipRainShelter.rainFloor(HIT.top, HIT.runBottom, HIT.tanTilt));
			}
		}
		if (best != vanilla) {
			columnsRaised++;
		}
		return best;
	}

	// --- Particules et son (M20) ---------------------------------------------------------------------------------------------

	/**
	 * Début de la météo d'un tick client : vaisseaux dont la boîte (pose du tick) recoupe le carré des éclaboussures (caméra ± rayon
	 * de la météo) et descend à moins de {@value #PARTICLE_RANGE} blocs sous la caméra (vanilla ignore les cases plus basses).
	 */
	public static void beginTick(ClientLevel level) {
		TICK.clear();
		if (!ShipRainShelter.ENABLED) {
			return;
		}
		ShipRainShelter.setClientThread(Thread.currentThread());
		if (level.getRainLevel(1.0F) <= 0.0F) {
			return;
		}
		ticks++;
		Minecraft minecraft = Minecraft.getInstance();
		int radius = minecraft.options.weatherRadius().get();
		Vec3 camera = minecraft.gameRenderer.mainCamera().position();
		collect(TICK, level, camera, radius, Mth.floor(camera.y) - PARTICLE_RANGE - 1, 1.0F, false);
	}

	/** Fin de la météo d'un tick client : les vaisseaux retenus sont oubliés. */
	public static void endTick() {
		TICK.clear();
	}

	/**
	 * Case de la carte des hauteurs de vanilla ({@code getHeightmapPos(MOTION_BLOCKING)}), remontée au-dessus du toit d'un vaisseau
	 * retenu par {@link #beginTick} s'il est plus haut ; l'instance de vanilla telle quelle sinon (l'appelant compare les références).
	 */
	public static BlockPos heightmapPos(BlockPos vanilla) {
		if (!TICK.active()) {
			return vanilla;
		}
		int best = vanilla.getY();
		double cx = vanilla.getX() + 0.5;
		double cz = vanilla.getZ() + 0.5;
		double yLow = vanilla.getY();
		for (int i = 0; i < TICK.ships.size(); i++) {
			AABB box = TICK.boxes.get(i);
			if (cx < box.minX || cx > box.maxX || cz < box.minZ || cz > box.maxZ) {
				continue;
			}
			double top = Math.min(box.maxY, TICK.ceiling);
			if (top > yLow && ShipRainShelter.roofAbove(TICK.ships.get(i), TICK.poses.get(i), cx, cz, yLow, top, HIT)) {
				best = Math.max(best, ShipRainShelter.heightmapCell(HIT.top));
			}
		}
		if (best == vanilla.getY()) {
			return vanilla;
		}
		cellsRaised++;
		return new BlockPos(vanilla.getX(), best, vanilla.getZ());
	}

	/**
	 * Éclaboussure de pluie à créer ? Non si sa case vient d'un toit de vaisseau ({@code onShip}, {@link #heightmapPos}) : vanilla
	 * la poserait sur le bloc du monde à cet endroit, de l'air, donc dans le toit.
	 */
	public static boolean keepParticle(boolean onShip, double x, double y, double z) {
		if (onShip) {
			particlesSuppressed++;
			return false;
		}
		List<Vec3> probe = keptProbe;
		if (probe != null) {
			probe.add(new Vec3(x, y, z));
		}
		return true;
	}

	// --- Candidats -----------------------------------------------------------------------------------------------------------

	private static void collect(Frame frame, ClientLevel level, Vec3 camera, int radius, int floorY, float partialTick, boolean render) {
		ShipManager manager = ShipManager.get(level);
		if (manager.size() == 0) {
			return;
		}
		double reach = radius + 1.0;
		CANDIDATES.clear();
		double margin = reach + INDEX_MARGIN;
		if (!manager.collectNear(camera.x - margin, camera.z - margin, camera.x + margin, camera.z + margin, CANDIDATES)) {
			CANDIDATES.addAll(manager.ships());
		}
		for (int i = 0; i < CANDIDATES.size(); i++) {
			ShipEntity ship = CANDIDATES.get(i);
			BoundingBox local = ship.isRemoved() ? null : ship.getStorage().bounds();
			if (local == null) {
				continue;
			}
			ShipTransform pose = render && ship.getClientExtension() instanceof ClientShipState state ? state.renderTransform(partialTick)
				: ship.getTransform();
			AABB box = pose.toWorldAabb(local.minX(), local.minY(), local.minZ(), local.maxX() + 1, local.maxY() + 1, local.maxZ() + 1);
			if (box.maxY <= floorY || box.maxX < camera.x - reach || box.minX > camera.x + reach || box.maxZ < camera.z - reach
				|| box.minZ > camera.z + reach) {
				continue;
			}
			frame.ships.add(ship);
			frame.poses.add(pose);
			frame.boxes.add(box);
		}
		CANDIDATES.clear();
		if (!frame.ships.isEmpty()) {
			frame.level = level;
			frame.floorY = floorY;
			frame.ceiling = level.getMaxY() + 1.0;
		}
	}

	// --- Tests et mesures ----------------------------------------------------------------------------------------------------

	/** Images de pluie vues depuis le démarrage (pluie en cours, réglage actif). */
	public static long frames() {
		return frames;
	}

	/** Ticks de pluie vus depuis le démarrage (pluie en cours, réglage actif). */
	public static long ticks() {
		return ticks;
	}

	/** Colonnes de pluie remontées sur un toit de vaisseau depuis le démarrage. */
	public static long columnsRaised() {
		return columnsRaised;
	}

	/** Cases de la carte des hauteurs remontées sur un toit de vaisseau depuis le démarrage (particules et son). */
	public static long cellsRaised() {
		return cellsRaised;
	}

	/** Éclaboussures non créées (sur un toit de vaisseau) depuis le démarrage. */
	public static long particlesSuppressed() {
		return particlesSuppressed;
	}

	/** Vaisseaux retenus pour l'image en cours ({@link #beginFrame}). */
	public static int frameShips() {
		return FRAME.ships.size();
	}

	/** Sonde des tests : chaque éclaboussure gardée est ajoutée à {@code kept} ; null pour arrêter. Fil du client. */
	public static void probeKeptParticles(@Nullable List<Vec3> kept) {
		keptProbe = kept;
	}
}
