package com.spacecraft.test;

import com.spacecraft.SpaceCraft;
import com.spacecraft.combat.BlastJobs;
import com.spacecraft.combat.CrashBlasts;
import com.spacecraft.combat.ThrusterDamageSettings;
import com.spacecraft.combat.ThrusterFlames;
import com.spacecraft.combat.VanillaBlockDamage;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.block.multicell.Footprint;
import com.spacecraft.content.block.multicell.FootprintEntityBlock;
import com.spacecraft.content.block.ship.FootprintThrusterBlock;
import com.spacecraft.content.block.ship.ThrusterAnchors;
import com.spacecraft.content.block.ship.ThrusterType;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.content.blockentity.life.GasTankBlockEntity;
import com.spacecraft.content.blockentity.ship.ThrusterBlockEntity;
import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.core.definition.ConstructionDefinition;
import com.spacecraft.core.definition.ConstructionDefinitions;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.construction.ConstructionService;
import com.spacecraft.grid.construction.ConstructionState;
import com.spacecraft.grid.construction.MultiCellBlock;
import com.spacecraft.grid.gas.GasType;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.control.PilotInput;
import com.spacecraft.ship.control.ShipController;
import com.spacecraft.ship.control.ShipThrust;
import com.spacecraft.ship.grid.ShipBlockEntityHost;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.ship.thrust.FlameRays;
import com.spacecraft.ship.thrust.ThrusterFlame;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.monster.zombie.Husk;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3d;
import org.jspecify.annotations.Nullable;

/**
 * Dégâts des flammes de propulseur aux blocs (THRUSTER_DAMAGE_DESIGN §8.2, critères 1 à 7, 13, 14, 16 et D19 ; lot B1).
 *
 * <p>Montage de §3.10 : chaque banc ({@link Rig}) est un vaisseau porteur plaqué par sa propre poussée contre le mur de barrières nord
 * de la zone (z = −1), tuyère au sud ; sa flamme part vers les cibles, et le mur de barrières sud (z = 8) la borne sans dégât (bloc
 * immunisé) : aucune flamme n'atteint un test voisin. Le vaisseau a un propriétaire ({@link #OWNER}) : le serveur de GameTest se
 * déclare dédié, où un vaisseau sans propriétaire ni pilote n'abîme rien hors de lui-même ({@code WeaponRules#accountable}).
 *
 * <p>Les temps attendus viennent de la poussée réelle de la pose (intensité quantifiée, rendement à l'altitude de la zone) :
 * chaque tick où le propulseur brûle ({@link Rig#tick}) ajoute {@code 60 × h / 20} points à la prévision ; la destruction tombe au plus
 * une période d'évaluation (4 ticks) plus un tick de file après le tick prévu (tolérance §8.2).
 */
public class ThrusterDamageGameTests {
	static final String DAMAGE = "spacecraft-test:thruster_damage";
	static final String DAMAGE_OFF = "spacecraft-test:thruster_damage_off";
	/** Atmosphère supprimée : ioniques à plein rendement (I = 1 à pleine commande). */
	static final String DAMAGE_VACUUM = "spacecraft-test:thruster_damage_vacuum";
	/** Lot seul pour l'explosion du réservoir (rayon 6) : rien d'un test voisin à portée. */
	static final String DAMAGE_BLASTS = "spacecraft-test:thruster_damage_blasts";
	/** Propriétaire des vaisseaux d'essai. */
	static final UUID OWNER = UUID.fromString("5e5e5e5e-0000-4000-8000-0000000000f1");
	static final String OWNER_NAME = "flame-owner";
	/** Tolérance de temps (§8.2) : une période d'évaluation plus un tick de file. */
	static final int TIME_TOLERANCE = ThrusterDamageSettings.rayIntervalTicks + 1;
	/**
	 * Écart maximal d'un banc plaqué au mur (bloc). Tremblement du contact : quelques centièmes ; un banc coincé entre le mur et un bloc
	 * solide collé à sa tuyère glissait de côté (rien ne le ramène latéralement) : les cibles solides du monde sont donc à une case d'air
	 * de la tuyère.
	 */
	static final double MAX_DRIFT = 0.15;

	// --- Oracles (relecture des lots B : jamais les formules de production) ----------------------------------------------------

	/**
	 * Longueur visible {@code L(1)} à pleine poussée relevée à la main (§8.1, {@code ThrusterFlameTest} ; atmosphériques : flammes
	 * blanches validées par le joueur, lot D) ; NaN pour un propulseur inconnu.
	 */
	static double fullLength(Block block) {
		if (block == ModBlocks.ION_THRUSTER) {
			return 1.875;
		}
		if (block == ModBlocks.LARGE_ION_THRUSTER) {
			return 3.84375;
		}
		if (block == ModBlocks.HYDROGEN_THRUSTER) {
			return 3.35;
		}
		if (block == ModBlocks.LARGE_HYDROGEN_THRUSTER) {
			return 10.5;
		}
		if (block == ModBlocks.ATMOSPHERIC_THRUSTER) {
			return 1.7;
		}
		if (block == ModBlocks.LARGE_ATMOSPHERIC_THRUSTER) {
			return 3.4;
		}
		return Double.NaN;
	}

	/**
	 * Zone dangereuse attendue au-delà de la face avant (D19), d'après la conception et non le code : {@code L(I) = L(1) × (0,2 +
	 * 0,8·√I)} (rien sous I = 0,01), {@code D'(I) = (L(I) − s0) × min(1, 4 / (L(1) − s0))}, 0 si la flamme ne dépasse pas la face.
	 */
	static double expectedDanger(Layout layout, double intensity) {
		double full = fullLength(layout.block);
		if (!(intensity >= 0.01) || Double.isNaN(full)) {
			return 0.0;
		}
		double length = full * (0.2 + 0.8 * Math.sqrt(Math.min(1.0, intensity)));
		double beyond = length - layout.start;
		return beyond > 0.0 ? beyond * Math.min(1.0, 4.0 / (full - layout.start)) : 0.0;
	}

	/** Chaleur attendue (D5) à {@code beyond} blocs de la face avant, zone {@code danger} : {@code 0,25 + 0,75·clamp((D' − d') / 4, 0, 1)}. */
	static double expectedHeat(double danger, double beyond) {
		if (!(beyond < danger)) {
			return 0.0;
		}
		return 0.25 + 0.75 * Math.clamp((danger - beyond) / 4.0, 0.0, 1.0);
	}

	// --- Bancs ----------------------------------------------------------------------------------------------------------------

	/**
	 * Plan d'un banc, en coordonnées locales : propulseur {@code block} tuyère au sud, dos en z = {@link #back} contre une plaque
	 * d'armure légère (z = back − 1), poste de pilotage (vers le nord), gyroscope et batteries dans la même tranche, à l'est de la plaque ;
	 * réservoir d'H2 au port du dos pour un propulseur à hydrogène. Toute la face nord du vaisseau est dans la tranche z = back − 1.
	 * Variante à {@code count} propulseurs (sans hydrogène) : côte à côte vers l'est, le premier en {@link #main} ({@link #mains}).
	 */
	static final class Layout {
		final Block block;
		final FootprintThrusterBlock thruster;
		final ShipBlockStorage storage = new ShipBlockStorage();
		final BlockPos main;
		/** Cases principales de tous les propulseurs, d'ouest en est ({@link #main} en tête). */
		final List<BlockPos> mains = new ArrayList<>();
		final int minX;
		final int maxX;
		final int minY;
		final int maxY;
		/** z local du dos du propulseur. */
		final int back;
		/** z local de la première case libre devant la face de la tuyère. */
		final int front;
		final BlockPos seat;
		final List<BlockPos> batteries = new ArrayList<>();
		final @Nullable BlockPos tank;
		/** Bouche 0 (repère local), profondeur {@code s0} de la face avant devant son fond ; null et NaN sans bouche. */
		final ThrusterAnchors.@Nullable Mouth mouth;
		final double start;

		Layout(Block block, int batteryCount) {
			this(block, batteryCount, 1);
		}

		Layout(Block block, int batteryCount, int count) {
			this.block = block;
			this.thruster = FootprintThrusters.block(block);
			if (count < 1 || count > 1 && thruster.type().usesHydrogen()) {
				throw new IllegalArgumentException("banc à " + count + " propulseurs " + block + " : un seul à hydrogène");
			}
			this.main = FootprintThrusters.mainAgainst(block, new BlockPos(0, 0, 1), Direction.SOUTH);
			// Pas vers l'est : largeur réelle de l'empreinte tournée (tuyère au sud).
			int step = FootprintThrusters.cells(block, main, Direction.SOUTH).stream().mapToInt(BlockPos::getX).max().orElseThrow()
				- FootprintThrusters.cells(block, main, Direction.SOUTH).stream().mapToInt(BlockPos::getX).min().orElseThrow() + 1;
			List<BlockPos> cells = new ArrayList<>();
			for (int i = 0; i < count; i++) {
				BlockPos at = FootprintThrusters.mainAgainst(block, new BlockPos(i * step, 0, 1), Direction.SOUTH);
				FootprintThrusters.put(storage, block, at, Direction.SOUTH);
				cells.addAll(FootprintThrusters.cells(block, at, Direction.SOUTH));
				mains.add(at);
			}
			int x0 = Integer.MAX_VALUE;
			int x1 = Integer.MIN_VALUE;
			int y0 = Integer.MAX_VALUE;
			int y1 = Integer.MIN_VALUE;
			int z0 = Integer.MAX_VALUE;
			int z1 = Integer.MIN_VALUE;
			for (BlockPos cell : cells) {
				x0 = Math.min(x0, cell.getX());
				x1 = Math.max(x1, cell.getX());
				y0 = Math.min(y0, cell.getY());
				y1 = Math.max(y1, cell.getY());
				z0 = Math.min(z0, cell.getZ());
				z1 = Math.max(z1, cell.getZ());
			}
			minX = x0;
			maxX = x1;
			minY = y0;
			maxY = y1;
			back = z0;
			front = z1 + 1;
			BlockPos tankPos = null;
			if (thruster.type().usesHydrogen()) {
				Footprint footprint = thruster.spec().footprint();
				// Port du dos : case principale d'un petit, port (1, 0, 3) du dos d'un gros (LargeThrusterGameTests).
				ThrusterChecks.Port port = footprint.parts() == 1 || footprint.sizeZ() <= 2
					? new ThrusterChecks.Port(footprint.x(footprint.mainPart()), footprint.y(footprint.mainPart()), footprint.z(footprint.mainPart()),
						Direction.SOUTH)
					: new ThrusterChecks.Port(1, 0, 3, Direction.SOUTH);
				tankPos = ThrusterChecks.beside(footprint, main, FootprintThrusters.orientation(Direction.SOUTH), port);
				if (tankPos.getZ() != back - 1) {
					throw new IllegalStateException("port du dos attendu dans la tranche de la plaque : " + tankPos.toShortString());
				}
				storage.setBlockState(tankPos, ModBlocks.HYDROGEN_TANK.defaultBlockState());
			}
			tank = tankPos;
			for (BlockPos cell : cells) {
				if (cell.getZ() == back && !cell.north().equals(tank)) {
					storage.setBlockState(cell.north(), ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
				}
			}
			// Poste de 6 cases (COCKPIT_L_DESIGN) : siège à côté de la tranche arrière du propulseur, nez dans la tranche de la plaque
			// (z = back - 1, à la place de l'ancien poste d'une case : la face nord du banc reste contre le mur), verrière au-dessus,
			// masse arrière à côté du propulseur (z = back + 1).
			seat = new BlockPos(maxX + 1, minY, back);
			Cockpits.put(storage, seat, Direction.NORTH);
			// Gyroscope : sans lui, le contact du mur finit par faire tourner le vaisseau (commande de rotation nulle : il la tient à zéro).
			// Au-dessus de la verrière.
			storage.setBlockState(seat.above(2), ModBlocks.GYROSCOPE.defaultBlockState());
			for (int column = 1; batteries.size() < batteryCount; column++) {
				for (int y = column == 1 ? minY + 2 : minY; y <= minY + 3 && batteries.size() < batteryCount; y++) {
					BlockPos pos = new BlockPos(maxX + column, y, back - 1);
					storage.setBlockState(pos, ModBlocks.BATTERY.defaultBlockState());
					batteries.add(pos);
				}
			}
			ThrusterAnchors.Resolved anchors = ThrusterAnchors.resolve(storage.getBlockState(main.getX(), main.getY(), main.getZ()), main);
			mouth = anchors == null || anchors.mouths().isEmpty() ? null : anchors.mouths().get(0);
			start = mouth == null ? Double.NaN : FlameRays.start(thruster.visual().nozzles().get(0));
		}

		ThrusterAnchors.Mouth mouth() {
			if (mouth == null) {
				throw new IllegalStateException("propulseur sans bouche : " + block);
			}
			return mouth;
		}

		/**
		 * Case locale de l'axe de la bouche 0, {@code k} cases après la face de la tuyère (une bouche sur une frontière de cases : la
		 * case du bas ou de l'ouest, que le rayon central lit aussi).
		 */
		BlockPos ahead(int k) {
			ThrusterAnchors.Mouth at = mouth();
			return new BlockPos((int) Math.floor(at.x() - 0.01), (int) Math.floor(at.y() - 0.01), front + k);
		}

		/**
		 * Cases locales qui encadrent l'axe de la bouche 0, {@code k} cases après la face de la tuyère : {@link #ahead(int) ahead(k)},
		 * plus sa voisine est (ou haute) quand la bouche est sur une frontière de cases. Le banc pousse contre le mur et dérive de
		 * quelques centièmes de bloc (au plus {@code maxDrift}) : le rayon central lit alors l'une ou l'autre de ces cases.
		 */
		List<BlockPos> aroundAxis(int k) {
			ThrusterAnchors.Mouth at = mouth();
			BlockPos base = ahead(k);
			boolean onX = Math.abs(at.x() - Math.rint(at.x())) < 0.02;
			boolean onY = Math.abs(at.y() - Math.rint(at.y())) < 0.02;
			List<BlockPos> cells = new ArrayList<>();
			for (int dx = 0; dx <= (onX ? 1 : 0); dx++) {
				for (int dy = 0; dy <= (onY ? 1 : 0); dy++) {
					cells.add(base.offset(dx, dy, 0));
				}
			}
			return cells;
		}

		/** Distance {@code d} du fond de bouche à la face d'entrée de la case {@link #ahead(int) ahead(k)}. */
		double distance(int k) {
			return start + k;
		}

		void set(BlockPos local, BlockState state) {
			storage.setBlockState(local, state);
		}
	}

	/**
	 * Banc en place : vaisseau du plan {@code layout}, le coin bas-ouest du propulseur en ({@code x0}, {@code y0}) et sa face nord en
	 * z = 0 (contre le mur de barrières), batteries pleines, réservoir plein, propriétaire {@link #OWNER}. {@link #tick} pousse au nord
	 * à {@link #throttle} et compte les ticks où le propulseur brûle.
	 */
	static final class Rig {
		final GameTestHelper helper;
		final Layout layout;
		final ShipEntity ship;
		/** Position relative (zone) de la case locale (0, 0, 0). */
		final BlockPos origin;
		float throttle = 1.0F;
		/** Ticks de flamme comptés par {@link #tick}. */
		int active;
		/** Plus grand écart (blocs) du coin local (0, 0, 0) depuis l'apparition : le banc doit rester plaqué au mur sans glisser. */
		double maxDrift;
		private final Vec3 spawnCorner;

		Rig(GameTestHelper helper, Layout layout, BlockPos origin, ShipEntity ship) {
			this.helper = helper;
			this.layout = layout;
			this.origin = origin;
			this.ship = ship;
			this.spawnCorner = ship.getTransform().toWorld(Vec3.ZERO);
		}

		/** Écart actuel du coin local (0, 0, 0) depuis l'apparition (blocs). */
		double drift() {
			return ship.getTransform().toWorld(Vec3.ZERO).distanceTo(spawnCorner);
		}

		/** Le banc est resté en place (écart de moins de {@link #MAX_DRIFT} bloc) : sans quoi ses mesures ne valent rien. */
		void assertStill() {
			helper.assertTrue(maxDrift < MAX_DRIFT, "le banc a glissé de " + String.format(Locale.ROOT, "%.3f", maxDrift) + " bloc ; " + describe());
		}

		/** Position relative (zone) d'une case locale, à l'apparition (le vaisseau ne bouge pas, plaqué au mur). */
		BlockPos world(BlockPos local) {
			return local.offset(origin);
		}

		ThrusterBlockEntity thruster() {
			return TopologyTests.hosted(helper, ship, layout.main, ThrusterBlockEntity.class);
		}

		/** Propulseur du banc, ou null s'il n'est plus à bord (emporté par une explosion). */
		@Nullable ThrusterBlockEntity thrusterOrNull() {
			ShipBlockEntityHost host = ship.blockEntityHost();
			return host != null && host.get(layout.main) instanceof ThrusterBlockEntity thruster ? thruster : null;
		}

		ThrusterType type() {
			return layout.thruster.type();
		}

		/** Intensité de la bouche à ce tick (poussée de la pose, vers le nord). */
		double intensity() {
			ShipThrust thrust = ship.control().thrustAt(helper.getLevel().getGameTime());
			return thrust == null ? 0.0 : ThrusterFlame.intensity(thrust, type(), Direction.NORTH);
		}

		double length() {
			return layout.mouth == null ? 0.0 : ThrusterFlame.length(type(), layout.mouth.radius(), intensity());
		}

		/** Zone dangereuse attendue au-delà de la face avant ({@link #expectedDanger}), à l'intensité de ce tick. */
		double danger() {
			return layout.mouth == null ? 0.0 : expectedDanger(layout, intensity());
		}

		/**
		 * Le propulseur brûle-t-il à ce tick (à bord, non muet, zone dangereuse au-delà de la face avant) ? Jamais sans bouche ni sans
		 * propulseur.
		 */
		boolean burning() {
			ThrusterBlockEntity thruster = thrusterOrNull();
			return layout.mouth != null && thruster != null && !ShipController.flameMuted(thruster) && danger() > 0.0;
		}

		/** Points attendus par tick de flamme ({@code 60 × h / 20}) à la distance {@code d} du fond de bouche, à l'intensité de ce tick. */
		double pointsPerTick(double d) {
			return 60.0 * expectedHeat(danger(), d - layout.start) / 20.0;
		}

		/** À appeler une fois par tick (après le tick du niveau) : compte le tick s'il brûlait, puis commande la poussée du suivant. */
		boolean tick() {
			if (ship.isRemoved()) {
				return false;
			}
			boolean burning = burning();
			if (burning) {
				active++;
			}
			maxDrift = Math.max(maxDrift, drift());
			ship.applyPilotInput(new PilotInput(0, 0, throttle, 0, 0, 0), false);
			return burning;
		}

		/** Position de la case locale (0, 0, 0) relative à la zone (coin bas nord-ouest), pour les messages. */
		String relative() {
			Vec3 corner = ship.getTransform().toWorld(Vec3.ZERO);
			BlockPos zone = helper.absolutePos(BlockPos.ZERO);
			return String.format(Locale.ROOT, "(%.3f, %.3f, %.3f) au lieu de %s", corner.x - zone.getX(), corner.y - zone.getY(), corner.z - zone.getZ(),
				origin.toShortString());
		}

		/** État du banc pour les messages d'échec. */
		String describe() {
			ThrusterBlockEntity thruster = thrusterOrNull();
			if (thruster == null) {
				return String.format(Locale.ROOT, "banc %s : %d ticks de flamme, propulseur absent, position %s, écart %.3f (au plus %.3f)", layout.block,
					active, relative(), drift(), maxDrift);
			}
			return String.format(Locale.ROOT, "banc %s : %d ticks de flamme, I = %.3f, D' = %.3f, s0 = %.3f, muet %b, F = %.3f, position %s, "
				+ "écart %.3f (au plus %.3f), vitesse %s", layout.block, active, intensity(), danger(), layout.start, ShipController.flameMuted(thruster),
				ThrusterFlames.freeLength(ship, thruster, 0), relative(), drift(), maxDrift, ship.getVelocity());
		}

		void discard() {
			if (!ship.isRemoved()) {
				ship.discard();
			}
		}
	}

	/** Met en place le banc {@code layout}, coin bas-ouest du propulseur en ({@code x0}, {@code y0}), face nord en z = 0. */
	static Rig rig(GameTestHelper helper, Layout layout, int x0, int y0) {
		return rigAt(helper, layout, new BlockPos(x0 - layout.minX, y0 - layout.minY, 1 - layout.back));
	}

	/**
	 * Met en place le banc {@code layout}, case locale (0, 0, 0) en {@code origin} (relative à la zone) : batteries pleines,
	 * réservoir plein, propriétaire {@link #OWNER}.
	 */
	static Rig rigAt(GameTestHelper helper, Layout layout, BlockPos origin) {
		ShipEntity ship = TopologyTests.spawn(helper, layout.storage, origin);
		ship.setOwner(OWNER, OWNER_NAME);
		for (BlockPos battery : layout.batteries) {
			TopologyTests.hosted(helper, ship, battery, BatteryBlockEntity.class).setStored(BlockDefinitions.BATTERY.capacityMWh());
		}
		if (layout.tank != null) {
			GasTankBlockEntity tank = TopologyTests.hosted(helper, ship, layout.tank, GasTankBlockEntity.class);
			tank.setGasAmount(GasType.HYDROGEN, tank.capacity());
		}
		ship.wakeUp();
		return new Rig(helper, layout, origin, ship);
	}

	static float points(GameTestHelper helper, BlockPos relative) {
		return VanillaBlockDamage.worldPoints(helper.getLevel(), helper.absolutePos(relative));
	}

	/** Plus grand nombre de points de dégâts parmi les blocs {@code relatives}. */
	static float maxPoints(GameTestHelper helper, List<BlockPos> relatives) {
		float max = 0.0F;
		for (BlockPos relative : relatives) {
			max = Math.max(max, points(helper, relative));
		}
		return max;
	}

	static float resistance(GameTestHelper helper, BlockPos relative) {
		BlockPos pos = helper.absolutePos(relative);
		return VanillaBlockDamage.resistance(helper.getLevel().getBlockState(pos), helper.getLevel(), pos);
	}

	/** Intégrité du bloc local {@code local} du vaisseau (case propriétaire), ou −1 s'il n'y est plus. */
	static float integrity(ShipEntity ship, BlockPos local) {
		GridContext context = ship.gridContext();
		ConstructionState state = context == null ? null : ConstructionService.read(context, local);
		return state == null ? -1.0F : state.integrity();
	}

	static float maxIntegrity(Block block) {
		ConstructionDefinition definition = ConstructionDefinitions.get(block);
		if (definition == null) {
			throw new IllegalStateException("bloc non constructible : " + block);
		}
		return definition.maxIntegrity();
	}

	/**
	 * Tick de flamme prévu pour une cible qui cède avant que la prévision cumulée n'atteigne {@code resistance} (le service compte un tick
	 * de plus que le banc, au démarrage) : extrapolé au débit du tick courant.
	 */
	static int extrapolate(Rig rig, float resistance, double expected, double distance) {
		double perTick = rig.pointsPerTick(distance);
		return perTick > 0.0 ? rig.active + (int) Math.ceil((resistance - expected) / perTick) : -1;
	}

	/** Objets au sol dans la zone du test, à moins de {@code range} blocs de la case relative {@code relative}. */
	static int itemsNear(GameTestHelper helper, BlockPos relative, double range) {
		AABB near = new AABB(helper.absolutePos(relative)).inflate(range).intersect(helper.getBounds());
		return helper.getLevel().getEntitiesOfClass(ItemEntity.class, near).size();
	}

	// --- Témoin et règle ------------------------------------------------------------------------------------------------------

	/**
	 * Critère 16 : dans le lot par défaut, la règle de jeu est fausse (harnais de {@code SpaceCraftTestMod}) ; aucun vaisseau n'est suivi,
	 * même si d'autres tests du lot font voler des vaisseaux.
	 */
	@GameTest(maxTicks = 10)
	public void ruleIsOffInTheDefaultBatch(GameTestHelper helper) {
		helper.assertFalse(ThrusterFlames.enabled(helper.getLevel()), "règle spacecraft:thruster_damage fausse hors des lots de dégâts");
		helper.onEachTick(() -> {
			helper.assertValueEqual(ThrusterFlames.trackedShips(helper.getLevel()), 0, "aucun vaisseau suivi");
			helper.assertValueEqual(ThrusterFlames.cellVisits(helper.getLevel()), 0, "aucune lecture de case");
		});
		helper.runAfterDelay(8, helper::succeed);
	}

	/** Critère 14 : règle fausse ({@code thruster_damage_off}) : rien d'abîmé, aucun vaisseau suivi, aucun travail mesuré. */
	@GameTest(environment = DAMAGE_OFF, maxTicks = 80)
	public void ruleOffBurnsNothing(GameTestHelper helper) {
		Layout layout = new Layout(ModBlocks.HYDROGEN_THRUSTER, 1);
		Rig rig = rig(helper, layout, 3, 1);
		BlockPos stone = rig.world(layout.ahead(1));
		helper.setBlock(stone, Blocks.STONE);
		ServerLevel level = helper.getLevel();
		helper.onEachTick(() -> {
			rig.tick();
			helper.assertValueEqual(points(helper, stone), 0.0F, "pierre intacte");
			helper.assertValueEqual(ThrusterFlames.trackedShips(level), 0, "file vide");
			helper.assertValueEqual(ThrusterFlames.lastTickNanos(level), 0L, "aucun travail mesuré");
			helper.assertValueEqual(ThrusterFlames.cellVisits(level), 0, "aucune lecture de case");
			helper.assertValueEqual(ThrusterFlames.evaluations(level), 0, "aucune évaluation");
		});
		helper.runAfterDelay(60, () -> {
			try {
				helper.assertTrue(rig.active >= 50, "le propulseur a brûlé pendant le test : " + rig.active + " ticks");
				helper.assertTrue(helper.getBlockState(stone).is(Blocks.STONE), "pierre en place");
			} finally {
				rig.discard();
			}
			helper.succeed();
		});
	}

	// --- Blocs vanilla du monde -----------------------------------------------------------------------------------------------

	/**
	 * Critère 1 : pierre devant la tuyère d'un gros ionique à fond, à une case d'air (d = s0 + 1, environ 1,56) : fissurée avant de
	 * céder, détruite au tick prévu (résistance / (60 × h)) à la tolérance près, sans butin ; le banc n'a pas bougé. Dans le vide, pour
	 * que « à fond » donne I = 1 (au niveau de la mer, l'ionique ne rend que 30 % : seul le rayon central, sur la frontière des deux
	 * rangées de la bouche, irait jusqu'à la pierre, et le moindre tremblement du banc le ferait passer d'une rangée à l'autre).
	 */
	@GameTest(environment = DAMAGE_VACUUM, maxTicks = 320)
	public void stoneCracksThenBreaksWithoutLoot(GameTestHelper helper) {
		Layout layout = new Layout(ModBlocks.LARGE_ION_THRUSTER, 5);
		Rig rig = rig(helper, layout, 1, 1);
		BlockPos stone = rig.world(layout.ahead(1));
		helper.setBlock(stone, Blocks.STONE);
		float resistance = resistance(helper, stone);
		double[] expected = {0.0};
		int[] predicted = {-1};
		int[] broken = {-1};
		boolean[] cracked = {false};
		helper.onEachTick(() -> {
			if (broken[0] >= 0) {
				rig.tick();
				return;
			}
			if (rig.tick()) {
				expected[0] += rig.pointsPerTick(layout.distance(1));
				if (predicted[0] < 0 && expected[0] >= resistance - 1.0e-3) {
					predicted[0] = rig.active;
				}
			}
			if (helper.getBlockState(stone).is(Blocks.STONE)) {
				cracked[0] |= VanillaBlockDamage.worldStage(helper.getLevel(), helper.absolutePos(stone)) >= 1;
			} else {
				broken[0] = rig.active;
				predicted[0] = predicted[0] > 0 ? predicted[0] : extrapolate(rig, resistance, expected[0], layout.distance(1));
			}
		});
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(broken[0] >= 0, "pierre pas encore détruite : " + points(helper, stone) + " / " + resistance
				+ " points, " + rig.describe()))
			.thenIdle(2)
			.thenExecute(() -> {
				try {
					rig.assertStill();
					helper.assertTrue(cracked[0], "fissure vue avant la destruction");
					helper.assertTrue(predicted[0] > 0 && Math.abs(broken[0] - predicted[0]) <= TIME_TOLERANCE, "détruite au tick de flamme " + broken[0]
						+ ", prévu " + predicted[0] + " (" + String.format(Locale.ROOT, "%.2f", rig.pointsPerTick(layout.distance(1)) * 20.0) + " points/s)");
					helper.assertValueEqual(itemsNear(helper, stone, 6.0), 0, "aucun objet lâché");
				} finally {
					rig.discard();
				}
			})
			.thenSucceed();
	}

	/**
	 * Critère 2 : deux pierres alignées sur l'axe d'un gros hydrogène (d = s0 + 1 puis s0 + 2, dans la zone dangereuse de 4 blocs) : la
	 * seconde n'a aucun dégât tant que la première existe, puis brûle à son tour. La bouche est sur la frontière de deux colonnes : une
	 * pierre par colonne, à chaque rang ; seuls le rayon central et le premier anneau, tous dans ces deux colonnes, vont si loin.
	 */
	@GameTest(environment = DAMAGE, maxTicks = 300)
	public void secondStoneIsShieldedByTheFirst(GameTestHelper helper) {
		Layout layout = new Layout(ModBlocks.LARGE_HYDROGEN_THRUSTER, 1);
		Rig rig = rig(helper, layout, 2, 1);
		BlockPos[] first = {rig.world(layout.ahead(1)), rig.world(layout.ahead(1)).east()};
		BlockPos[] second = {rig.world(layout.ahead(2)), rig.world(layout.ahead(2)).east()};
		for (int column = 0; column < 2; column++) {
			helper.setBlock(first[column], Blocks.STONE);
			helper.setBlock(second[column], Blocks.STONE);
		}
		boolean[] leaked = {false};
		String[] leak = {""};
		helper.onEachTick(() -> {
			rig.tick();
			for (int column = 0; column < 2; column++) {
				if (helper.getBlockState(first[column]).is(Blocks.STONE) && points(helper, second[column]) > 0.0F && !leaked[0]) {
					leaked[0] = true;
					leak[0] = "colonne " + column + " : " + points(helper, second[column]) + " points au tick de flamme " + rig.active;
				}
			}
		});
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(helper.getBlockState(first[0]).isAir() && helper.getBlockState(first[1]).isAir(),
				"premières pierres pas encore détruites : " + points(helper, first[0]) + " / " + points(helper, first[1]) + " ; " + rig.describe()))
			.thenWaitUntil(() -> helper.assertTrue(points(helper, second[0]) > 0.0F || points(helper, second[1]) > 0.0F,
				"la seconde pierre brûle une fois la première détruite"))
			.thenExecute(() -> {
				try {
					rig.assertStill();
					helper.assertFalse(leaked[0], "la seconde pierre abîmée derrière la première : " + leak[0]);
				} finally {
					rig.discard();
				}
			})
			.thenSucceed();
	}

	/**
	 * Critère 3 : herbe haute contre la tuyère (sans forme de collision : {@code BURN}), pierre derrière : l'herbe disparaît à la
	 * première évaluation, sans butin ; la pierre est abîmée (la flamme traverse l'herbe).
	 */
	@GameTest(environment = DAMAGE, maxTicks = 80)
	public void tallGrassBurnsAndTheStoneBehindIsHit(GameTestHelper helper) {
		Layout layout = new Layout(ModBlocks.HYDROGEN_THRUSTER, 1);
		Rig rig = rig(helper, layout, 3, 1);
		BlockPos grass = rig.world(layout.ahead(0));
		BlockPos stone = rig.world(layout.ahead(1));
		helper.setBlock(grass.below(), Blocks.DIRT);
		helper.setBlock(grass, Blocks.SHORT_GRASS);
		helper.setBlock(stone, Blocks.STONE);
		int[] gone = {-1};
		helper.onEachTick(() -> {
			rig.tick();
			if (gone[0] < 0 && !helper.getBlockState(grass).is(Blocks.SHORT_GRASS)) {
				gone[0] = rig.active;
			}
		});
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(gone[0] >= 0 && points(helper, stone) > 0.0F, "herbe ou pierre pas encore touchée : herbe "
				+ helper.getBlockState(grass) + ", pierre " + points(helper, stone)))
			.thenIdle(2)
			.thenExecute(() -> {
				try {
					helper.assertTrue(gone[0] >= 1 && gone[0] <= TIME_TOLERANCE, "herbe brûlée à la première évaluation : tick de flamme " + gone[0]);
					helper.assertTrue(helper.getBlockState(grass).isAir(), "case de l'herbe vide : " + helper.getBlockState(grass));
					helper.assertValueEqual(itemsNear(helper, grass, 6.0), 0, "aucun objet lâché");
				} finally {
					rig.discard();
				}
			})
			.thenSucceed();
	}

	/**
	 * Critère 4 : eau, bedrock et barrière devant trois tuyères (à une case d'air) : intacts, et la pierre derrière chacun n'a aucun
	 * dégât (arrêt {@code STOP} : fluide, blocs immunisés).
	 */
	@GameTest(environment = DAMAGE, maxTicks = 100)
	public void waterBedrockAndBarrierStopTheFlame(GameTestHelper helper) {
		Layout layout = new Layout(ModBlocks.HYDROGEN_THRUSTER, 1);
		List<Rig> rigs = List.of(rig(helper, layout, 0, 1), rig(helper, layout, 3, 1), rig(helper, layout, 6, 1));
		Block[] stoppers = {Blocks.WATER, Blocks.BEDROCK, Blocks.BARRIER};
		List<BlockPos> stops = new ArrayList<>();
		List<BlockPos> behind = new ArrayList<>();
		for (int i = 0; i < rigs.size(); i++) {
			BlockPos stop = rigs.get(i).world(layout.ahead(1));
			BlockPos stone = rigs.get(i).world(layout.ahead(2));
			helper.setBlock(stone, Blocks.STONE);
			stops.add(stop);
			behind.add(stone);
		}
		// Eau en dernier, sans effet de bord (aucune mise à jour ni écoulement programmé) : une source immobile ; bassin de verre dessous
		// et à l'est (barrières à l'ouest) au cas où elle coulerait quand même.
		helper.setBlock(stops.get(0).below(), Blocks.GLASS);
		helper.setBlock(stops.get(0).east(), Blocks.GLASS);
		helper.setBlock(stops.get(1), Blocks.BEDROCK);
		helper.setBlock(stops.get(2), Blocks.BARRIER);
		helper.getLevel().setBlock(helper.absolutePos(stops.get(0)), Blocks.WATER.defaultBlockState(),
			Block.UPDATE_CLIENTS | Block.UPDATE_SKIP_ALL_SIDEEFFECTS);
		helper.onEachTick(() -> {
			for (Rig rig : rigs) {
				rig.tick();
			}
			for (int i = 0; i < 3; i++) {
				helper.assertValueEqual(points(helper, behind.get(i)), 0.0F, "pierre derrière " + stoppers[i] + " intacte");
				helper.assertValueEqual(points(helper, stops.get(i)), 0.0F, stoppers[i] + " sans dégât");
			}
		});
		helper.runAfterDelay(80, () -> {
			try {
				for (int i = 0; i < 3; i++) {
					helper.assertTrue(rigs.get(i).active >= 60, "banc " + i + " : flamme pendant le test (" + rigs.get(i).active + " ticks)");
					helper.assertTrue(helper.getBlockState(stops.get(i)).is(stoppers[i]), stoppers[i] + " en place : " + helper.getBlockState(stops.get(i)));
					helper.assertTrue(helper.getBlockState(behind.get(i)).is(Blocks.STONE), "pierre derrière " + stoppers[i] + " en place");
				}
			} finally {
				rigs.forEach(Rig::discard);
			}
			helper.succeed();
		});
	}

	// --- Blocs du mod du vaisseau porteur ---------------------------------------------------------------------------------------

	/** Critère 5 : armure légère du vaisseau porteur contre la tuyère : intégrité en baisse, détruite en t(200) à la tolérance près. */
	@GameTest(environment = DAMAGE, maxTicks = 200)
	public void carrierArmorInFrontOfTheNozzleBurns(GameTestHelper helper) {
		Layout layout = new Layout(ModBlocks.HYDROGEN_THRUSTER, 1);
		BlockPos armor = layout.ahead(0);
		layout.set(armor, ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
		Rig rig = rig(helper, layout, 3, 1);
		float max = maxIntegrity(ModBlocks.LIGHT_ARMOR_BLOCK);
		double[] expected = {0.0};
		int[] predicted = {-1};
		int[] broken = {-1};
		float[] lowest = {max};
		helper.onEachTick(() -> {
			if (broken[0] >= 0) {
				rig.tick();
				return;
			}
			if (rig.tick()) {
				expected[0] += rig.pointsPerTick(layout.distance(0));
				if (predicted[0] < 0 && expected[0] >= max - 1.0e-3) {
					predicted[0] = rig.active;
				}
			}
			if (rig.ship.getBlockState(armor).is(ModBlocks.LIGHT_ARMOR_BLOCK)) {
				float integrity = integrity(rig.ship, armor);
				helper.assertTrue(integrity <= lowest[0] + 1.0e-3F, "l'intégrité ne remonte pas : " + integrity + " après " + lowest[0]);
				lowest[0] = Math.min(lowest[0], integrity);
			} else {
				broken[0] = rig.active;
				predicted[0] = predicted[0] > 0 ? predicted[0] : extrapolate(rig, max, expected[0], layout.distance(0));
			}
		});
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(broken[0] >= 0, "armure pas encore détruite : " + integrity(rig.ship, armor) + " / " + max))
			.thenExecute(() -> {
				try {
					rig.assertStill();
					helper.assertTrue(lowest[0] < max, "intégrité vue en baisse avant la destruction");
					helper.assertTrue(predicted[0] > 0 && Math.abs(broken[0] - predicted[0]) <= TIME_TOLERANCE, "détruite au tick de flamme " + broken[0]
						+ ", prévu " + predicted[0]);
					helper.assertFalse(rig.ship.isRemoved(), "le vaisseau porteur reste");
				} finally {
					rig.discard();
				}
			})
			.thenSucceed();
	}

	/**
	 * Critère 6 : bloc à empreinte du vaisseau porteur (assembleur couché, deux cases) touché par au moins 5 rayons d'un gros
	 * hydrogène : il perd par évaluation un seul coup de {@code 60 × h × Δt}, pas un par rayon.
	 */
	@GameTest(environment = DAMAGE, maxTicks = 120)
	public void footprintBlockTakesOneHitPerEvaluation(GameTestHelper helper) {
		Layout layout = new Layout(ModBlocks.LARGE_HYDROGEN_THRUSTER, 1);
		// Bouche du gros hydrogène sur la frontière de deux colonnes : l'assembleur couvre les deux, à la rangée de l'axe.
		BlockPos left = layout.ahead(0);
		BlockPos right = left.east();
		FootprintEntityBlock assembler = (FootprintEntityBlock) ModBlocks.ASSEMBLER;
		BlockState state = assembler.mainState(ShapeOrientation.EAST_UP);
		BlockPos main = left;
		List<MultiCellBlock.Cell> cells = assembler.secondaryCells(state, main);
		if (cells.size() != 1) {
			throw new IllegalStateException("assembleur de deux cases attendu : " + cells.size() + " cases secondaires");
		}
		if (!cells.get(0).pos().equals(right)) {
			main = right;
			cells = assembler.secondaryCells(state, main);
		}
		helper.assertTrue(Set.of(main, cells.get(0).pos()).equals(Set.of(left, right)), "assembleur sur les deux colonnes de l'axe : "
			+ main.toShortString() + " / " + cells.get(0).pos().toShortString());
		layout.set(main, state);
		layout.set(cells.get(0).pos(), cells.get(0).state());
		BeamCount beam = BeamCount.of(layout, Set.of(left, right));
		helper.assertTrue(beam.hits() >= 5, "au moins 5 rayons sur l'assembleur : " + beam.hits());
		Rig rig = rig(helper, layout, 2, 1);
		BlockPos owner = main;
		float max = maxIntegrity(ModBlocks.ASSEMBLER);
		double[] expected = {0.0};
		double[] expectedAtChange = {0.0};
		float[] previous = {max};
		float[] lossAtChange = {0.0F};
		int[] changes = {0};
		double[] worstStep = {0.0};
		helper.onEachTick(() -> {
			if (rig.tick()) {
				expected[0] += rig.pointsPerTick(layout.distance(0));
			}
			float integrity = integrity(rig.ship, owner);
			helper.assertTrue(integrity > 0.0F, "assembleur en place");
			if (integrity < previous[0] - 1.0e-4F) {
				changes[0]++;
				worstStep[0] = Math.max(worstStep[0], previous[0] - integrity);
				previous[0] = integrity;
				lossAtChange[0] = max - integrity;
				expectedAtChange[0] = expected[0];
			}
		});
		helper.runAfterDelay(100, () -> {
			try {
				rig.assertStill();
				helper.assertTrue(changes[0] >= 10, "évaluations observées : " + changes[0]);
				double ratio = lossAtChange[0] / expectedAtChange[0];
				helper.assertTrue(Math.abs(ratio - 1.0) <= 0.01, String.format(Locale.ROOT,
					"un coup par évaluation : %.2f points perdus pour %.2f attendus (rapport %.3f, %d rayons sur le bloc)", lossAtChange[0],
					expectedAtChange[0], ratio, beam.hits()));
				double perEvaluation = rig.pointsPerTick(layout.distance(0)) * ThrusterDamageSettings.rayIntervalTicks;
				helper.assertTrue(worstStep[0] <= perEvaluation * 1.01, String.format(Locale.ROOT, "plus grand coup %.2f, au plus %.2f par évaluation",
					worstStep[0], perEvaluation));
			} finally {
				rig.discard();
			}
			helper.succeed();
		});
	}

	/** Rayons du faisceau de la bouche 0 d'un plan qui entrent dans les cases {@code cells} (repère local, case à case, sans le jeu). */
	record BeamCount(int hits) {
		static BeamCount of(Layout layout, Set<BlockPos> cells) {
			ThrusterAnchors.Mouth mouth = layout.mouth();
			FlameRays.Beam beam = FlameRays.beam(layout.thruster.type(), mouth.radius());
			Set<BlockPos> wanted = new HashSet<>(cells);
			double length = ThrusterFlame.length(layout.thruster.type(), mouth.radius(), 1.0);
			double reach = layout.start + expectedDanger(layout, 1.0);
			int hits = 0;
			// Chaque rayon seul : une bouche déplacée sur lui, faisceau d'un seul rayon (rayon de bouche nul), même portée.
			FlameRays.Beam single = FlameRays.beam(layout.thruster.type(), 0.0);
			for (int k = 0; k < beam.rays(); k++) {
				boolean[] hit = {false};
				List<FlameRays.Frame> frames = List.of(FlameRays.Frame.local((x, y, z, segment) -> {
					if (wanted.contains(new BlockPos(x, y, z))) {
						hit[0] = true;
						return FlameRays.Sample.STOP;
					}
					return FlameRays.Sample.EMPTY;
				}));
				double end = Math.min(length * beam.fraction(k), reach);
				if (!(end > layout.start)) {
					continue;
				}
				FlameRays.trace(shifted(mouth, beam, k), layout.start, single, end, end, frames);
				if (hit[0]) {
					hits++;
				}
			}
			return new BeamCount(hits);
		}

		/** Bouche déplacée sur le rayon {@code k} du faisceau (décalage le long de U et de A × U). */
		private static ThrusterAnchors.Mouth shifted(ThrusterAnchors.Mouth mouth, FlameRays.Beam beam, int k) {
			Direction axis = mouth.axis();
			Direction up = mouth.up();
			double ex = axis.getStepY() * up.getStepZ() - axis.getStepZ() * up.getStepY();
			double ey = axis.getStepZ() * up.getStepX() - axis.getStepX() * up.getStepZ();
			double ez = axis.getStepX() * up.getStepY() - axis.getStepY() * up.getStepX();
			return new ThrusterAnchors.Mouth(mouth.x() + up.getStepX() * beam.alongUp(k) + ex * beam.alongSide(k),
				mouth.y() + up.getStepY() * beam.alongUp(k) + ey * beam.alongSide(k), mouth.z() + up.getStepZ() * beam.alongUp(k) + ez * beam.alongSide(k),
				axis, up, mouth.radius(), mouth.shape());
		}
	}

	/**
	 * Critère 7 : réservoir d'hydrogène plein du vaisseau porteur contre la tuyère (pré-abîmé à 60 points pour la durée du test) : il
	 * explose quand la flamme le détruit, dans le tick même (détonation notée en son centre) ; ses tranches finies, le vaisseau porteur,
	 * origine de la chaîne, a perdu de l'intégrité hors de la zone de flamme (poste de pilotage). Le banc reste piloté après
	 * l'explosion, qui emporte la tuyère : le vaisseau vole encore, sans flamme. Réservoir de carburant du dos sous le seuil
	 * d'explosion : une seule explosion.
	 */
	@GameTest(environment = DAMAGE_BLASTS, maxTicks = 160)
	public void carrierHydrogenTankExplodes(GameTestHelper helper) {
		Layout layout = new Layout(ModBlocks.HYDROGEN_THRUSTER, 1);
		BlockPos tank = layout.ahead(0);
		layout.set(tank, ModBlocks.HYDROGEN_TANK.defaultBlockState());
		Rig rig = rig(helper, layout, 3, 2);
		GasTankBlockEntity target = TopologyTests.hosted(helper, rig.ship, tank, GasTankBlockEntity.class);
		target.setGasAmount(GasType.HYDROGEN, target.capacity());
		if (layout.tank != null) {
			GasTankBlockEntity fuel = TopologyTests.hosted(helper, rig.ship, layout.tank, GasTankBlockEntity.class);
			fuel.setGasAmount(GasType.HYDROGEN, fuel.capacity() * (CrashBlasts.MIN_FILL * 0.8));
		}
		GridContext context = rig.ship.gridContext();
		helper.assertTrue(context != null, "grille du vaisseau");
		float max = maxIntegrity(ModBlocks.HYDROGEN_TANK);
		ConstructionService.damage(context, tank, max - 60.0F, RandomSource.create(7L));
		helper.assertTrue(CrashBlasts.blastRadius(target) > 0.0F, "réservoir pré-abîmé toujours volatil");
		float seatMax = maxIntegrity(ModBlocks.COCKPIT);
		Vec3 center = rig.ship.getTransform().toWorld(Vec3.atCenterOf(tank));
		long before = CrashBlasts.detonated();
		boolean[] exploded = {false};
		int[] flamesAfter = {0};
		float[] seat = {Float.NaN};
		helper.onEachTick(() -> {
			if (!exploded[0] && (rig.ship.isRemoved() || !rig.ship.getBlockState(tank).is(ModBlocks.HYDROGEN_TANK))) {
				exploded[0] = true;
				// Détonation en fin de tick du niveau (BlastJobs), avant ce rappel : dans le tick de la destruction.
				helper.assertTrue(CrashBlasts.recentCenterNear(center, 0.75) != null, "explosion détonée dans le tick de la destruction");
			}
			// Piloté avant comme après l'explosion (rayon 6 : elle emporte la tuyère) ; le banc tolère la perte de son propulseur.
			if (rig.tick() && exploded[0]) {
				flamesAfter[0]++;
			}
		});
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(exploded[0], "réservoir pas encore détruit : " + integrity(rig.ship, tank)))
			.thenWaitUntil(() -> helper.assertTrue(BlastJobs.idle(helper.getLevel()), "tranches de l'explosion en cours"))
			.thenExecute(() -> seat[0] = rig.ship.isRemoved() ? -1.0F : integrity(rig.ship, layout.seat))
			.thenIdle(10)
			.thenExecute(() -> {
				try {
					helper.assertTrue(CrashBlasts.detonated() - before >= 1, "une explosion au moins");
					helper.assertTrue(seat[0] < seatMax - 0.01F, "le poste de pilotage (hors de la flamme) est abîmé par l'explosion : " + seat[0] + " / "
						+ seatMax);
					helper.assertTrue(!rig.ship.isRemoved(), "le vaisseau vole encore après l'explosion");
					helper.assertTrue(rig.thrusterOrNull() == null, "l'explosion emporte la tuyère : " + rig.describe());
					helper.assertValueEqual(flamesAfter[0], 0, "ticks de flamme après l'explosion");
				} finally {
					rig.discard();
				}
			})
			.thenSucceed();
	}

	// --- Longueur égale, dégât égal ---------------------------------------------------------------------------------------------

	/**
	 * Critère 13 (D1, distances depuis la face avant) : un petit ionique à fond et un petit hydrogène réglé pour la même longueur visible
	 * au-delà de sa face avant ({@code L − s0} : la même zone dangereuse, ni l'un ni l'autre n'étant plafonné, D19) encaissent les mêmes
	 * points sur une cible à la même distance {@code d'} de leur face (5 % près). Les faces avant ne sont pas à la même profondeur
	 * ({@code s0} différents) : chaque cible est un bloc d'armure d'un vaisseau tiers sans propriétaire, posé à {@code s0 + d'} exactement
	 * devant sa bouche (repère d'un autre vaisseau).
	 */
	@GameTest(environment = DAMAGE, maxTicks = 160)
	public void equalLengthsDealEqualDamage(GameTestHelper helper) {
		Layout ionLayout = new Layout(ModBlocks.ION_THRUSTER, 1);
		Layout hydrogenLayout = new Layout(ModBlocks.HYDROGEN_THRUSTER, 1);
		Rig ion = rig(helper, ionLayout, 1, 2);
		Rig hydrogen = rig(helper, hydrogenLayout, 5, 2);
		hydrogen.throttle = 0.0F;
		double beyond = 0.5;
		ShipEntity ionTarget = target(helper, ion, ionLayout.start + beyond);
		ShipEntity hydrogenTarget = target(helper, hydrogen, hydrogenLayout.start + beyond);
		float max = maxIntegrity(ModBlocks.LIGHT_ARMOR_BLOCK);
		Measure ionMeasure = new Measure();
		Measure hydrogenMeasure = new Measure();
		double[] lengths = {Double.NaN, Double.NaN};
		helper.onEachTick(() -> {
			boolean ionBurning = ion.tick();
			if (ionBurning && hydrogen.throttle == 0.0F) {
				// Commande de l'hydrogène choisie sur la longueur réelle de l'ionique au-delà de sa face (intensité quantifiée, rendement à
				// cette altitude).
				hydrogen.throttle = throttleForLength(hydrogen, ion.length() - ionLayout.start + hydrogenLayout.start);
			}
			boolean hydrogenBurning = hydrogen.throttle > 0.0F && hydrogen.tick();
			if (ionBurning) {
				lengths[0] = ion.length() - ionLayout.start;
			}
			if (hydrogenBurning) {
				lengths[1] = hydrogen.length() - hydrogenLayout.start;
			}
			ionMeasure.sample(ionBurning, max - integrity(ionTarget, BlockPos.ZERO));
			hydrogenMeasure.sample(hydrogenBurning, max - integrity(hydrogenTarget, BlockPos.ZERO));
		});
		helper.runAfterDelay(120, () -> {
			try {
				ion.assertStill();
				hydrogen.assertStill();
				// Un cran de commande (1/255) change la longueur d'environ 0,02 bloc à cette poussée : 2 %, sans effet visible sur la chaleur.
				helper.assertTrue(lengths[0] > beyond && Math.abs(lengths[0] - lengths[1]) <= 0.02 * lengths[0], String.format(Locale.ROOT,
					"longueurs au-delà de la face %.4f et %.4f", lengths[0], lengths[1]));
				helper.assertTrue(ionMeasure.changes >= 10 && hydrogenMeasure.changes >= 10, "évaluations : " + ionMeasure.changes + " / "
					+ hydrogenMeasure.changes);
				double ionRate = ionMeasure.rate();
				double hydrogenRate = hydrogenMeasure.rate();
				helper.assertTrue(Math.abs(ionRate / hydrogenRate - 1.0) <= 0.05, String.format(Locale.ROOT,
					"points par tick de flamme : ionique %.4f, hydrogène %.4f (L − s0 = %.3f)", ionRate, hydrogenRate, lengths[0]));
			} finally {
				ion.discard();
				hydrogen.discard();
				ionTarget.discard();
				hydrogenTarget.discard();
			}
			helper.succeed();
		});
	}

	/** Points encaissés par une cible : perte à la dernière évaluation vue et ticks de flamme comptés jusque-là. */
	static final class Measure {
		int burning;
		int changes;
		float last;
		float lossAtChange;
		int burningAtChange;

		void sample(boolean burningTick, float loss) {
			if (burningTick) {
				burning++;
			}
			if (loss > last + 1.0e-4F) {
				changes++;
				last = loss;
				lossAtChange = loss;
				burningAtChange = burning;
			}
		}

		double rate() {
			return burningAtChange == 0 ? 0.0 : lossAtChange / burningAtChange;
		}
	}

	/** Commande (quantifiée comme la pose) qui donne au banc {@code rig} la longueur visible la plus proche de {@code length}. */
	static float throttleForLength(Rig rig, double length) {
		int best = 1;
		double bestError = Double.POSITIVE_INFINITY;
		for (int q = 1; q <= 255; q++) {
			double error = Math.abs(ThrusterFlame.length(rig.type(), rig.layout.mouth().radius(), q / 255.0) - length);
			if (error < bestError) {
				bestError = error;
				best = q;
			}
		}
		return best / 255.0F;
	}

	/**
	 * Vaisseau tiers d'un bloc d'armure légère, sans propriétaire, dont la face nord est à {@code distance} du fond de la bouche 0 du
	 * banc {@code rig}, centré sur son axe.
	 */
	static ShipEntity target(GameTestHelper helper, Rig rig, double distance) {
		ShipBlockStorage storage = new ShipBlockStorage();
		storage.setBlockState(BlockPos.ZERO, ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
		BlockPos spawn = rig.world(rig.layout.ahead(0));
		ShipEntity target = TopologyTests.spawn(helper, storage, spawn);
		ThrusterAnchors.Mouth mouth = rig.layout.mouth();
		Vec3 bottom = rig.ship.getTransform().toWorld(new Vec3(mouth.x(), mouth.y(), mouth.z()));
		Vec3 wanted = bottom.add(0.0, 0.0, distance + 0.5);
		Vec3 current = target.getTransform().toWorld(Vec3.atCenterOf(BlockPos.ZERO));
		Vector3d position = new Vector3d(target.getTransform().position()).add(wanted.x - current.x, wanted.y - current.y, wanted.z - current.z);
		target.setPose(position, target.getTransform().rotation());
		return target;
	}

	// --- D19 ----------------------------------------------------------------------------------------------------------------------

	/**
	 * D19, comptée depuis la face avant (relecture des lots B) : la zone dangereuse d'un gros hydrogène à pleine poussée s'arrête à 4
	 * blocs de sa face avant (portée s0 + 4 ≈ 4,84 depuis le fond de bouche ; flamme visible de 10,5) : une pierre à 3 blocs de la face
	 * est touchée, une pierre à 5 blocs dans la colonne voisine, que les rayons parcourent, ne l'est pas. Zone large (16 × 16).
	 */
	@GameTest(environment = DAMAGE, structure = TopologyTests.WIDE, maxTicks = 100)
	public void largeHydrogenDangerZoneEndsFourBlocksBeyondTheFace(GameTestHelper helper) {
		Layout layout = new Layout(ModBlocks.LARGE_HYDROGEN_THRUSTER, 1);
		Rig rig = rig(helper, layout, 4, 1);
		BlockPos near = rig.world(layout.ahead(3));
		BlockPos far = rig.world(layout.ahead(5)).east();
		helper.setBlock(near, Blocks.STONE);
		helper.setBlock(far, Blocks.STONE);
		double[] danger = {Double.NaN};
		double[] intensity = {Double.NaN};
		helper.onEachTick(() -> {
			if (rig.tick()) {
				danger[0] = rig.danger();
				intensity[0] = rig.intensity();
			}
			helper.assertValueEqual(points(helper, far), 0.0F, "pierre à 5 blocs de la face intacte");
		});
		helper.runAfterDelay(80, () -> {
			try {
				rig.assertStill();
				helper.assertTrue(Math.abs(intensity[0] - 1.0) < 1.0e-6, "pleine poussée : I = " + intensity[0]);
				helper.assertTrue(Math.abs(danger[0] - 4.0) < 1.0e-6, "zone dangereuse à pleine poussée, au-delà de la face : " + danger[0]);
				helper.assertTrue(Math.abs(layout.start - 0.84375) < 1.0e-9, "face avant du gros hydrogène : s0 = " + layout.start);
				helper.assertTrue(rig.length() > 10.0, "flamme visible : " + rig.length());
				helper.assertTrue(points(helper, near) > 0.0F, "pierre à 3 blocs de la face touchée");
			} finally {
				rig.discard();
			}
			helper.succeed();
		});
	}

	// --- Atmosphériques retournés (lot D) -------------------------------------------------------------------------------------

	/**
	 * Relecture finale (mineur 3), petit atmosphérique à pleine poussée en atmosphère. Zone relevée à la main (lot D, bouche en z 0,2 px :
	 * {@code s0 = 0,0125}, {@code L(1) = 1,7}) : {@code D'(1) = 1,6875} bloc au-delà de la face.
	 */
	@GameTest(environment = DAMAGE, structure = TopologyTests.WIDE, maxTicks = 160)
	public void smallAtmosphericBurnsWithinItsReach(GameTestHelper helper) {
		atmosphericBlocks(helper, ModBlocks.ATMOSPHERIC_THRUSTER, 1, 0.0125, 1.6875, 1);
	}

	@GameTest(environment = DAMAGE, structure = TopologyTests.WIDE, maxTicks = 160)
	public void smallAtmosphericReachesItsHusksWithinItsReach(GameTestHelper helper) {
		atmosphericHusks(helper, ModBlocks.ATMOSPHERIC_THRUSTER, 1, 0.0125, 1.6875);
	}

	/** Relecture finale (mineur 3), grand atmosphérique ({@code s0 = 0,025}, {@code L(1) = 3,4}) : {@code D'(1) = 3,375}. */
	@GameTest(environment = DAMAGE, structure = TopologyTests.WIDE, maxTicks = 160)
	public void largeAtmosphericBurnsWithinItsReach(GameTestHelper helper) {
		atmosphericBlocks(helper, ModBlocks.LARGE_ATMOSPHERIC_THRUSTER, 3, 0.025, 3.375, 3);
	}

	@GameTest(environment = DAMAGE, structure = TopologyTests.WIDE, maxTicks = 160)
	public void largeAtmosphericReachesItsHusksWithinItsReach(GameTestHelper helper) {
		atmosphericHusks(helper, ModBlocks.LARGE_ATMOSPHERIC_THRUSTER, 3, 0.025, 3.375);
	}

	/** Deux bancs du même atmosphérique (un plan chacun : un vaisseau garde le stockage de son plan), coins en x = 0 et x = 8. */
	private static Rig[] atmosphericRigs(GameTestHelper helper, Block block, int batteries) {
		return new Rig[] {rig(helper, new Layout(block, batteries), 0, 1), rig(helper, new Layout(block, batteries), 8, 1)};
	}

	/** Pleine poussée en atmosphère, face avant et zone dangereuse attendues ({@code start}, {@code danger}), banc resté en place. */
	private static void assertFullAtmosphericFlame(GameTestHelper helper, Rig rig, double intensity, double measured, double start, double danger) {
		rig.assertStill();
		helper.assertTrue(Math.abs(intensity - 1.0) < 1.0e-6, "pleine poussée en atmosphère : I = " + intensity);
		helper.assertTrue(Math.abs(rig.layout.start - start) < 1.0e-8, "face avant : s0 = " + rig.layout.start + ", attendu " + start);
		helper.assertTrue(Math.abs(measured - danger) < 1.0e-6, "zone dangereuse au-delà de la face : " + measured + ", attendu " + danger);
	}

	/**
	 * Blocs : une pierre dont la face d'entrée est à {@code inside} blocs de la face avant (dans la zone) est abîmée ; sur l'autre banc,
	 * une pierre à {@code inside + 1} (au-delà de {@code danger}) reste intacte tout du long. Rien derrière : l'armure du porteur contre
	 * le dos du propulseur reste intacte sur les deux bancs. Bouche sur une frontière de cases (gros atmosphérique) : une pierre dans
	 * chaque case qui encadre l'axe ({@link Layout#aroundAxis}), une seule touchée suffit, aucune au-delà ne l'est. Sans quoi la
	 * dérive du banc contre le mur (quelques centièmes de bloc, vers l'est avec le poste de 6 cases) fait lire au rayon central la
	 * case voisine de la seule pierre posée, et la pierre de la zone attend une flamme qui ne la vise plus.
	 */
	private static void atmosphericBlocks(GameTestHelper helper, Block block, int batteries, double start, double danger, int inside) {
		helper.assertTrue(inside < danger && inside + 1 > danger, "précondition : la zone s'arrête entre les deux pierres");
		Rig[] rigs = atmosphericRigs(helper, block, batteries);
		Layout layout = rigs[0].layout;
		List<BlockPos> near = layout.aroundAxis(inside).stream().map(rigs[0]::world).toList();
		List<BlockPos> far = layout.aroundAxis(inside + 1).stream().map(rigs[1]::world).toList();
		for (BlockPos pos : near) {
			helper.setBlock(pos, Blocks.STONE);
		}
		for (BlockPos pos : far) {
			helper.setBlock(pos, Blocks.STONE);
		}
		float max = maxIntegrity(ModBlocks.LIGHT_ARMOR_BLOCK);
		double[] intensity = {Double.NaN};
		double[] measured = {Double.NaN};
		helper.onEachTick(() -> {
			for (Rig rig : rigs) {
				rig.tick();
			}
			if (Double.isNaN(intensity[0]) && rigs[0].burning()) {
				intensity[0] = rigs[0].intensity();
				measured[0] = rigs[0].danger();
			}
			for (BlockPos pos : far) {
				helper.assertValueEqual(points(helper, pos), 0.0F, "pierre à " + (inside + 1) + " blocs de la face, au-delà de la zone, intacte");
			}
		});
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(maxPoints(helper, near) > 0.0F, "pierre dans la zone pas encore touchée ; " + rigs[0].describe()))
			.thenIdle(20)
			.thenExecute(() -> {
				try {
					SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[ThrusterDamage] %s à fond (I = %.3f) : D' = %.4f, s0 = %.4f ; pierre à %d bloc(s) de la "
						+ "face %.1f points, à %d : %.1f", layout.block, intensity[0], measured[0], layout.start, inside, maxPoints(helper, near), inside + 1,
						maxPoints(helper, far)));
					for (Rig rig : rigs) {
						assertFullAtmosphericFlame(helper, rig, intensity[0], measured[0], start, danger);
						for (int x = layout.minX; x <= layout.maxX; x++) {
							for (int y = layout.minY; y <= layout.maxY; y++) {
								BlockPos plate = new BlockPos(x, y, layout.back - 1);
								helper.assertValueEqual(integrity(rig.ship, plate), max, "armure derrière le propulseur en " + plate.toShortString());
							}
						}
					}
				} finally {
					for (Rig rig : rigs) {
						rig.discard();
					}
				}
			})
			.thenSucceed();
	}

	/**
	 * Entités : un husk à 0,15 bloc en deçà de la portée {@code s0 + D'} (depuis le fond de bouche) est brûlé ; sur l'autre banc, un
	 * husk à 0,15 bloc au-delà ne l'est jamais : la portée vaut {@code s0 + danger} à ± 0,15 bloc près.
	 */
	private static void atmosphericHusks(GameTestHelper helper, Block block, int batteries, double start, double danger) {
		Rig[] rigs = atmosphericRigs(helper, block, batteries);
		double reach = start + danger;
		Husk burnt = ThrusterEntityDamageGameTests.husk(rigs[0], reach - 0.15);
		Husk spared = ThrusterEntityDamageGameTests.husk(rigs[1], reach + 0.15);
		ThrusterEntityDamageGameTests.Watch burntWatch = new ThrusterEntityDamageGameTests.Watch(burnt);
		ThrusterEntityDamageGameTests.Watch sparedWatch = new ThrusterEntityDamageGameTests.Watch(spared);
		double[] intensity = {Double.NaN};
		double[] measured = {Double.NaN};
		helper.onEachTick(() -> {
			long now = helper.getLevel().getGameTime();
			for (Rig rig : rigs) {
				rig.tick();
			}
			if (Double.isNaN(intensity[0]) && rigs[0].burning()) {
				intensity[0] = rigs[0].intensity();
				measured[0] = rigs[0].danger();
			}
			burntWatch.tick(now);
			sparedWatch.tick(now);
			helper.assertTrue(sparedWatch.untouched(), "husk à 0,15 bloc au-delà de la portée intact : " + ThrusterEntityDamageGameTests.health(spared));
		});
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(burntWatch.firstHit >= 0L, "husk en deçà de la portée pas encore brûlé : "
				+ ThrusterEntityDamageGameTests.health(burnt) + " ; " + rigs[0].describe()))
			.thenIdle(20)
			.thenExecute(() -> {
				try {
					SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[ThrusterDamage] %s à fond (I = %.3f) : D' = %.4f ; husk à %.3f du fond de bouche %s, "
						+ "à %.3f %s", rigs[0].layout.block, intensity[0], measured[0], reach - 0.15, ThrusterEntityDamageGameTests.health(burnt),
						reach + 0.15, ThrusterEntityDamageGameTests.health(spared)));
					for (Rig rig : rigs) {
						assertFullAtmosphericFlame(helper, rig, intensity[0], measured[0], start, danger);
					}
				} finally {
					for (Rig rig : rigs) {
						rig.discard();
					}
					burnt.discard();
					spared.discard();
				}
			})
			.thenSucceed();
	}
}
