package com.spacecraft.ship.weather;

import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.math.ShipTransform;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.levelgen.Heightmap;
import org.jspecify.annotations.Nullable;

/**
 * La pluie et la neige s'arrêtent sous les vaisseaux (chantier « weather ») : façade commune des mixins C22, C23 (serveur et code
 * commun) et du client (M19, M20, {@code ClientRainShelter}).
 *
 * <p><b>Règle.</b> Un vaisseau abrite le point {@code (x, z)} au-dessus de {@code y} si une de ses cases qui arrêtent la pluie
 * ({@link ShipRainColumns#blocksRain}, case entière) coupe la verticale du <em>centre</em> de la colonne, {@code (x + 0,5 ; z + 0,5)},
 * entre {@code y + 1e-6} et le plafond {@code min(sommet de la boîte du vaisseau, level.getMaxY() + 1)} : un vaisseau au-dessus de
 * la hauteur de construction n'abrite rien, comme le monde lui-même.
 *
 * <p><b>Caches.</b> Une carte {@link ShipRainColumns} par entité de vaisseau ({@link ShipEntity#rainColumns} : une côté serveur, une
 * côté client), lue seulement par le fil de son niveau, comme {@link ShipManager} ; des tampons par côté. Rien d'autre n'est mis en cache : le coût
 * d'une requête est déjà borné (index des vaisseaux, puis rayon en O(1) colonne pour un vaisseau droit).
 *
 * <p><b>Interrupteur.</b> {@code -Dspacecraft.shipWeather=false} coupe les quatre points d'accroche (C22, C23, M19, M20) : le
 * comportement redevient celui de vanilla (diagnostic avec Iris, par exemple).
 */
public final class ShipRainShelter {
	/** Réglage {@code spacecraft.shipWeather} (vrai par défaut). */
	public static final boolean ENABLED = !"false".equalsIgnoreCase(System.getProperty("spacecraft.shipWeather", "true"));
	/** Demi-largeur de la boîte fine d'une colonne pour l'index des vaisseaux (phase large). */
	private static final double COLUMN_HALF_WIDTH = 1.0e-4;
	/** Marge des arrondis de {@link #rainFloor} et {@link #heightmapCell} (blocs). */
	private static final double ROUNDING = 1.0e-3;

	private static final Side SERVER = new Side();
	private static final Side CLIENT = new Side();
	/** Fil du client (posé par le client à chaque tick de sa météo) : seul autorisé à lire les vaisseaux du niveau client. */
	private static volatile @Nullable Thread clientThread;

	/** Caches et tampons d'un côté. Lu par un seul fil. */
	private static final class Side {
		final ShipRainColumns.Hit hit = new ShipRainColumns.Hit();
		/** Candidats de l'index ({@link #near}), vidée après chaque requête. */
		final List<ShipEntity> near = new ArrayList<>();
		long queries;
		long casts;
		long candidates;
	}

	private ShipRainShelter() {
	}

	private static Side side(Level level) {
		return level.isClientSide() ? CLIENT : SERVER;
	}

	/** Le client se déclare (fil de rendu) : les requêtes faites depuis un autre fil sur un niveau client gardent la réponse vanilla. */
	public static void setClientThread(Thread thread) {
		clientThread = thread;
	}

	/**
	 * C22 : la réponse de vanilla à {@code Level#precipitationAt} n'est pas {@code NONE} ; vrai si un vaisseau abrite la position.
	 * Gardes, de la moins chère à la plus chère : réglage, fil propriétaire du niveau (sinon réponse vanilla), au moins un vaisseau
	 * dans le niveau, index, puis rayon.
	 */
	public static boolean sheltersPrecipitation(Level level, BlockPos pos) {
		if (!ENABLED || !onOwnerThread(level)) {
			return false;
		}
		return shelters(level, pos);
	}

	private static boolean onOwnerThread(Level level) {
		if (level instanceof ServerLevel server) {
			return server.getServer().isSameThread();
		}
		return level.isClientSide() && Thread.currentThread() == clientThread;
	}

	/**
	 * Vrai si un vaisseau abrite {@code pos} : une case qui arrête la pluie coupe la verticale du centre de sa colonne entre
	 * {@code pos.y + 1e-6} et le plafond. Pose : {@link ShipEntity#getTransform()} (serveur : état physique ; client : pose du tick).
	 */
	public static boolean shelters(Level level, BlockPos pos) {
		ShipManager manager = ShipManager.get(level);
		if (manager.size() == 0) {
			return false;
		}
		Side side = side(level);
		side.queries++;
		double cx = pos.getX() + 0.5;
		double cz = pos.getZ() + 0.5;
		double yLow = pos.getY() + 1.0e-6;
		double ceiling = level.getMaxY() + 1.0;
		if (!(ceiling > yLow)) {
			return false;
		}
		List<ShipEntity> ships = near(side, manager, cx, cz, pos.getY(), ceiling);
		try {
			for (int i = 0; i < ships.size(); i++) {
				ShipEntity ship = ships.get(i);
				double top = Math.min(ship.getWorldBounds().maxY, ceiling);
				if (top > yLow && cast(side, ship, ship.getTransform(), cx, cz, yLow, top)) {
					return true;
				}
			}
			return false;
		} finally {
			side.near.clear();
		}
	}

	/**
	 * Vaisseaux dont la boîte monde recoupe la colonne {@code (cx, cz)} entre {@code minY} et {@code maxY} : une requête de l'index,
	 * sans les très grands vaisseaux éloignés (revue I2), dans la liste réutilisée du côté (sans allocation) ; à vider par l'appelant.
	 */
	private static List<ShipEntity> near(Side side, ShipManager manager, double cx, double cz, double minY, double maxY) {
		List<ShipEntity> out = side.near;
		out.clear();
		manager.collectIntersecting(cx - COLUMN_HALF_WIDTH, minY, cz - COLUMN_HALF_WIDTH, cx + COLUMN_HALF_WIDTH, maxY, cz + COLUMN_HALF_WIDTH, out);
		side.candidates += out.size();
		return out;
	}

	/**
	 * C23 : vrai si la colonne de {@code pos} est abritée par un vaisseau au-dessus de la surface du monde (carte des hauteurs
	 * {@code MOTION_BLOCKING}) : ni glace, ni neige, ni chaudron rempli dessous. Gardes : réglage, météo possible dans la dimension
	 * (donc rien dans l'espace), vaisseaux présents et index, <em>avant</em> de lire la carte des hauteurs.
	 */
	public static boolean coversSurface(ServerLevel level, BlockPos pos) {
		if (!ENABLED || !level.canHaveWeather()) {
			return false;
		}
		ShipManager manager = ShipManager.get(level);
		if (manager.size() == 0) {
			return false;
		}
		double cx = pos.getX() + 0.5;
		double cz = pos.getZ() + 0.5;
		Side side = side(level);
		boolean any = !near(side, manager, cx, cz, level.getMinY(), level.getMaxY() + 1.0).isEmpty();
		side.near.clear();
		return any && shelters(level, level.getHeightmapPos(Heightmap.Types.MOTION_BLOCKING, pos));
	}

	/**
	 * Toit du vaisseau {@code ship} à la pose {@code pose} au-dessus de {@code (x, z)} monde, entre {@code yLow} et {@code yHigh}
	 * (le plafond est à la charge de l'appelant) : vrai si touché, {@code hit} reçoit le dessus, l'épaisseur et l'inclinaison. Pour le
	 * client (pose de rendu de l'image ou pose du tick). Sur le fil du niveau du vaisseau seulement.
	 */
	public static boolean roofAbove(ShipEntity ship, ShipTransform pose, double x, double z, double yLow, double yHigh, ShipRainColumns.Hit hit) {
		return columnsOf(ship).castDown(pose, x, z, yHigh, yLow, hit);
	}

	private static boolean cast(Side side, ShipEntity ship, ShipTransform pose, double x, double z, double yLow, double yHigh) {
		side.casts++;
		return columnsOf(ship).castDown(pose, x, z, yHigh, yLow, side.hit);
	}

	// --- Arrondis (rendu, particules, son) --------------------------------------------------------------------------------

	/**
	 * Bas entier d'une colonne de pluie arrêtée par un toit de vaisseau ({@code WeatherEffectRenderer}, bas entier) : de préférence
	 * dans l'épaisseur du toit, cachée par la profondeur au-dessus et par le plafond en dessous ; sinon (toit mince ou incliné) juste
	 * au-dessus du toit, à moins d'un bloc. La nappe de pluie fait un bloc de large : sous un toit incliné, son bord descend de
	 * {@code 0,5·tanθ} de plus, d'où la marge.
	 */
	public static int rainFloor(double top, double runBottom, double tanTilt) {
		int floor = Mth.floor(top + ROUNDING);
		double margin = Math.min(1.0, 0.05 + 0.5 * tanTilt);
		return floor >= runBottom + margin ? floor : Mth.ceil(top - ROUNDING);
	}

	/** Case de la « carte des hauteurs » d'un toit de vaisseau : la première au-dessus de son dessus (particules, son). */
	public static int heightmapCell(double top) {
		return Mth.ceil(top - ROUNDING);
	}

	// --- Tests et mesures --------------------------------------------------------------------------------------------------

	/** Requêtes arrivées jusqu'aux vaisseaux ({@link #shelters}) d'un côté depuis le démarrage (tests, mesures). */
	public static long queries(boolean client) {
		return (client ? CLIENT : SERVER).queries;
	}

	/** Vaisseaux candidats rendus par l'index aux requêtes d'un côté depuis le démarrage (tests, mesures). */
	public static long candidates(boolean client) {
		return (client ? CLIENT : SERVER).candidates;
	}

	/** Rayons lancés contre un vaisseau d'un côté depuis le démarrage (tests, mesures). */
	public static long casts(boolean client) {
		return (client ? CLIENT : SERVER).casts;
	}

	/**
	 * Carte d'un vaisseau, à jour : portée par l'entité ({@link ShipEntity#rainColumns}, revue M5), elle meurt avec elle et n'est
	 * jamais reprise par un autre vaisseau. Sur le fil du niveau du vaisseau seulement.
	 */
	public static ShipRainColumns columnsOf(ShipEntity ship) {
		ShipRainColumns columns = ship.rainColumns();
		columns.sync(ship.getStorage());
		return columns;
	}
}
