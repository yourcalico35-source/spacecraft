package com.spacecraft.test;

import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.block.mech.WheelSuspensionBlock;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.content.blockentity.mech.WheelSuspensionBlockEntity;
import com.spacecraft.content.blockentity.power.ReactorBlockEntity;
import com.spacecraft.core.OreType;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.ModItems;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.collision.ShipImpact;
import com.spacecraft.ship.collision.ShipImpactListener;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.ship.wheel.WheelSet;
import com.spacecraft.ship.wheel.WheelSize;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import org.joml.Quaterniond;
import org.joml.Vector3d;

/**
 * Véhicules et pistes des GameTests physiques des roues ({@link WheelGameTests}, WHEELS_DESIGN, lot R2), sur de vrais blocs.
 *
 * <ul>
 *   <li>V1 « rover » : châssis 3 × 5 d'armure légère, poste et batterie au-dessus, quatre roues 1×1 aux coins (≈ 12,1 t) ;</li>
 *   <li>V2 « camion » : châssis 5 × 9, poste, deux batteries, quatre roues 2×2 (≈ 35,1 t) ;</li>
 *   <li>V3 « porteur » : châssis 7 × 13, poste, petit réacteur chargé d'uranium, treize armures lourdes, six roues 3×3 (≈ 110,7 t).</li>
 * </ul>
 * Tous regardent vers le nord (−Z) : roues de devant en z bas. Les pistes ({@link Lane}) sont posées loin des structures de test (la
 * zone de 8 × 8 × 8 est murée de barrières), une par test, chunks forcés pendant le test.
 */
final class WheelVehicles {
	/** Étiquette des vaisseaux des tests de roues (comptages). */
	static final String TAG = "wheel_test";
	/** Distance des pistes aux structures de test, le long de +X (blocs). */
	static final int FAR = 512;
	/** Écart entre les pistes de deux tests du lot, le long de +Z (blocs). */
	static final int SLOT_SPACING = 256;
	/** Hauteur du sol des pistes au-dessus de l'origine de la structure (dans le ciel du monde plat). */
	static final int HEIGHT = 40;

	private WheelVehicles() {
	}

	// --- Véhicules ---------------------------------------------------------------------------------------------

	/** Plan d'un véhicule : blocs locaux, roues, poste, sources d'énergie, largeur et taille des roues. */
	record Plan(ShipBlockStorage storage, WheelSize size, List<BlockPos> wheels, BlockPos cockpit, List<BlockPos> batteries, BlockPos reactor,
			int width) {
		/** Hauteur du bas du châssis au-dessus du sol, roues à pleine détente au contact. */
		double restClearance() {
			return size.definition().axleDrop() + size.definition().radius() - 0.5;
		}
	}

	/** Options du rover : gyroscope (allumé ou éteint), propulseurs de sustentation, batterie. */
	record RoverOptions(boolean battery, boolean gyroscope, boolean liftThrusters) {
		static final RoverOptions PLAIN = new RoverOptions(true, false, false);
	}

	private static BlockState wheel(WheelSize size, Direction mount) {
		return ModBlocks.wheelSuspension(size).defaultBlockState().setValue(WheelSuspensionBlock.MOUNT, mount);
	}

	private static BlockState facing(Block block, Direction facing) {
		return block.defaultBlockState().setValue(SEBlock.FACING, facing);
	}

	/** V1 : châssis 3 × 5, roues 1×1 aux coins (montées vers l'extérieur), poste en (1, 1, 1), batterie en (1, 1, 3). */
	static Plan rover(RoverOptions options) {
		ShipBlockStorage storage = new ShipBlockStorage();
		List<BlockPos> wheels = new ArrayList<>();
		for (int x = 0; x <= 2; x++) {
			for (int z = 0; z <= 4; z++) {
				boolean corner = (x == 0 || x == 2) && (z == 0 || z == 4);
				BlockPos pos = new BlockPos(x, 0, z);
				if (corner) {
					storage.setBlockState(pos, wheel(WheelSize.SMALL, x == 0 ? Direction.WEST : Direction.EAST));
					wheels.add(pos);
				} else {
					storage.setBlockState(pos, ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
				}
			}
		}
		BlockPos cockpit = new BlockPos(1, 1, 1);
		Cockpits.put(storage, cockpit, Direction.NORTH);
		List<BlockPos> batteries = new ArrayList<>();
		BlockPos battery = new BlockPos(1, 1, 3);
		storage.setBlockState(battery, options.battery() ? ModBlocks.BATTERY.defaultBlockState() : ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
		if (options.battery()) {
			batteries.add(battery);
		}
		for (BlockPos pos : List.of(new BlockPos(0, 1, 1), new BlockPos(2, 1, 1), new BlockPos(0, 1, 3), new BlockPos(2, 1, 3))) {
			storage.setBlockState(pos, ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
		}
		if (options.gyroscope()) {
			// À l'arrière du châssis : (1, 1, 2) est la masse arrière du poste de 6 cases.
			storage.setBlockState(new BlockPos(1, 1, 4), ModBlocks.GYROSCOPE.defaultBlockState());
		}
		if (options.liftThrusters()) {
			// Tuyères vers le bas : ils poussent vers le haut (sustentation). Propulseurs atmosphériques à empreinte (fiche 07), debout
			// sur le châssis : le ventilateur en (0, 1, 2) et (2, 1, 2), là où étaient les anciens d'une case, le dos au-dessus.
			int top = AtmoThrusters.length();
			AtmoThrusters.put(storage, new BlockPos(0, top, 2), Direction.DOWN);
			AtmoThrusters.put(storage, new BlockPos(2, top, 2), Direction.DOWN);
		}
		return new Plan(storage, WheelSize.SMALL, wheels, cockpit, batteries, null, 3);
	}

	/** Connecteur d'attelage du rover tracteur (arrière, vers le sud) et de la remorque (avant, vers le nord). */
	static final BlockPos HITCH_ROVER = new BlockPos(1, 0, 4);
	static final BlockPos HITCH_TRAILER = new BlockPos(1, 0, 0);

	/** V1 tracteur : le rover, connecteur d'attelage à l'arrière (au milieu de la dernière rangée). */
	static Plan tractor() {
		Plan plan = rover(RoverOptions.PLAIN);
		plan.storage().setBlockState(HITCH_ROVER, facing(ModBlocks.CONNECTOR, Direction.SOUTH));
		return plan;
	}

	/**
	 * Remorque 3 × 5 sans poste ni énergie : roues 1×1 en z = 1 et z = 4 (loin des roues arrière du tracteur), connecteur d'attelage à
	 * l'avant.
	 */
	static Plan trailer() {
		ShipBlockStorage storage = new ShipBlockStorage();
		List<BlockPos> wheels = new ArrayList<>();
		for (int x = 0; x <= 2; x++) {
			for (int z = 0; z <= 4; z++) {
				BlockPos pos = new BlockPos(x, 0, z);
				if ((x == 0 || x == 2) && (z == 1 || z == 4)) {
					storage.setBlockState(pos, wheel(WheelSize.SMALL, x == 0 ? Direction.WEST : Direction.EAST));
					wheels.add(pos);
				} else if (pos.equals(HITCH_TRAILER)) {
					storage.setBlockState(pos, facing(ModBlocks.CONNECTOR, Direction.NORTH));
				} else {
					storage.setBlockState(pos, ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
				}
			}
		}
		return new Plan(storage, WheelSize.SMALL, wheels, null, List.of(), null, 3);
	}

	/** V2 : châssis 5 × 9, roues 2×2 en z = 1 et z = 7, poste en (2, 1, 1), batteries en (1, 1, 4) et (3, 1, 4), dix armures. */
	static Plan truck() {
		ShipBlockStorage storage = new ShipBlockStorage();
		List<BlockPos> wheels = new ArrayList<>();
		for (int x = 0; x <= 4; x++) {
			for (int z = 0; z <= 8; z++) {
				BlockPos pos = new BlockPos(x, 0, z);
				if ((x == 0 || x == 4) && (z == 1 || z == 7)) {
					storage.setBlockState(pos, wheel(WheelSize.MEDIUM, x == 0 ? Direction.WEST : Direction.EAST));
					wheels.add(pos);
				} else {
					storage.setBlockState(pos, ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
				}
			}
		}
		BlockPos cockpit = new BlockPos(2, 1, 1);
		Cockpits.put(storage, cockpit, Direction.NORTH);
		List<BlockPos> batteries = List.of(new BlockPos(1, 1, 4), new BlockPos(3, 1, 4));
		for (BlockPos battery : batteries) {
			storage.setBlockState(battery, ModBlocks.BATTERY.defaultBlockState());
		}
		for (int x = 0; x <= 4; x++) {
			storage.setBlockState(new BlockPos(x, 1, 6), ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
		}
		for (BlockPos pos : List.of(new BlockPos(0, 1, 2), new BlockPos(4, 1, 2), new BlockPos(0, 1, 3), new BlockPos(4, 1, 3),
			new BlockPos(2, 1, 5))) {
			storage.setBlockState(pos, ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
		}
		return new Plan(storage, WheelSize.MEDIUM, wheels, cockpit, batteries, null, 5);
	}

	/**
	 * V3 : châssis 7 × 13, roues 3×3 en z = 2, 6 et 10, poste de siège (3, 1, 2), petit réacteur (2×2×2) de case principale (2, 1, 7),
	 * treize armures lourdes.
	 */
	static Plan carrier() {
		ShipBlockStorage storage = new ShipBlockStorage();
		List<BlockPos> wheels = new ArrayList<>();
		for (int x = 0; x <= 6; x++) {
			for (int z = 0; z <= 12; z++) {
				BlockPos pos = new BlockPos(x, 0, z);
				if ((x == 0 || x == 6) && (z == 2 || z == 6 || z == 10)) {
					storage.setBlockState(pos, wheel(WheelSize.LARGE, x == 0 ? Direction.WEST : Direction.EAST));
					wheels.add(pos);
				} else {
					storage.setBlockState(pos, ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
				}
			}
		}
		// Poste de 6 cases (COCKPIT_L_DESIGN) : siège en (3, 1, 2), nez en (3, 1, 1) à la place de l'ancien poste d'une case. Siège en
		// (3, 1, 1), le nez au bord avant du châssis, le porteur ne franchissait plus la marche de 1,5 (franchissement en limite, voir
		// le réacteur ci-dessous).
		BlockPos cockpit = new BlockPos(3, 1, 2);
		Cockpits.put(storage, cockpit, Direction.NORTH);
		// Petit réacteur 2×2×2 (lot J), cases de (2, 1, 7) à (3, 2, 8) : l'ancien d'une case était en (3, 1, 6). Placé là, entre les
		// roues du milieu et de l'arrière, le porteur franchit encore la marche de 1,5 (en (3, 1, 6) ou (2, 1, 6), même masse, ses
		// roues du milieu restaient calées contre l'arête : franchissement en limite, sensible au moindre écart de centre de masse).
		BlockPos reactor = new BlockPos(2, 1, 7);
		Footprints.put(storage, ModBlocks.SMALL_REACTOR, reactor, ShapeOrientation.NORTH_UP);
		// (3, 1, 3) est la masse arrière du poste de 6 cases : l'armure lourde qui y était passe juste derrière, en (3, 1, 4).
		int[][] heavy = {{1, 3}, {5, 3}, {1, 5}, {5, 5}, {1, 7}, {5, 7}, {1, 9}, {5, 9}, {3, 4}, {3, 9}, {2, 11}, {4, 11}, {3, 5}};
		for (int[] pos : heavy) {
			storage.setBlockState(new BlockPos(pos[0], 1, pos[1]), ModBlocks.HEAVY_ARMOR_BLOCK.defaultBlockState());
		}
		return new Plan(storage, WheelSize.LARGE, wheels, cockpit, List.of(), reactor, 7);
	}

	/** Véhicule posé : son vaisseau et son plan. */
	record Vehicle(ShipEntity ship, Plan plan) {
		WheelSet wheels() {
			return ship.getCollisionBody().wheels();
		}

		WheelSuspensionBlockEntity wheel(int index) {
			return (WheelSuspensionBlockEntity) ship.blockEntityHost().get(plan.wheels().get(index));
		}

		/** Règle toutes les roues du véhicule (réglages ramenés dans les bornes de leur taille). */
		void tune(java.util.function.UnaryOperator<com.spacecraft.ship.wheel.WheelParams> change) {
			for (int i = 0; i < plan.wheels().size(); i++) {
				wheel(i).update(change);
			}
		}

		BatteryBlockEntity battery(int index) {
			return (BatteryBlockEntity) ship.blockEntityHost().get(plan.batteries().get(index));
		}

		double storedMWh() {
			double stored = 0.0;
			for (int i = 0; i < plan.batteries().size(); i++) {
				stored += battery(i).stored();
			}
			return stored;
		}

		/** Puissance des roues au dernier tick (kW). */
		double wheelPowerKW() {
			WheelSet wheels = wheels();
			return wheels == null ? 0.0 : wheels.totalPower() / 1000.0;
		}

		/** Hauteur monde du bas du châssis sous le centre de masse (véhicule à plat). */
		double chassisBottom() {
			return ship.getTransform().position().y() - ship.getCenterOfMass().y();
		}

		/** Lacet (rad) : angle de l'avant (−Z local) autour de +Y monde, positif vers la gauche (ouest). */
		double yaw() {
			Vector3d forward = ship.getTransform().rotation().transform(new Vector3d(0.0, 0.0, -1.0), new Vector3d());
			return Math.atan2(-forward.x, -forward.z);
		}

		/** Inclinaison du haut local par rapport à la verticale (rad) : roulis et tangage confondus. */
		double tilt() {
			Vector3d up = ship.getTransform().rotation().transform(new Vector3d(0.0, 1.0, 0.0), new Vector3d());
			return Math.acos(Math.clamp(up.y, -1.0, 1.0));
		}

		/** Vitesse horizontale (m/s). */
		double horizontalSpeed() {
			return Math.hypot(ship.getVelocity().x(), ship.getVelocity().z());
		}
	}

	// --- Pistes ------------------------------------------------------------------------------------------------

	/**
	 * Piste d'un test : sol d'une couche de pierre (dessus en {@code y = floorY}) de {@code x0 − half} à {@code x0 + half}, de 16 blocs
	 * au sud du départ {@code z0} jusqu'à {@code length} blocs au nord ; abscisse de piste {@code v} = distance vers le nord depuis
	 * {@code z0}.
	 */
	record Lane(ServerLevel level, int x0, int z0, int floorY, int half, int length) {
		/** Piste n° {@code slot} du lot : loin des structures (+X), un couloir par test (+Z). */
		static Lane of(GameTestHelper helper, int slot, int half, int length) {
			BlockPos base = helper.absolutePos(BlockPos.ZERO);
			return new Lane(helper.getLevel(), base.getX() + FAR, base.getZ() + (slot + 1) * SLOT_SPACING, base.getY() + HEIGHT, half, length);
		}

		int worldZ(double v) {
			return (int) Math.floor(z0 - v);
		}

		/** Chunks couverts par la piste et ses abords (16 blocs de marge). */
		List<ChunkPos> chunks() {
			List<ChunkPos> chunks = new ArrayList<>();
			for (int cx = (x0 - half - 16) >> 4; cx <= (x0 + half + 16) >> 4; cx++) {
				for (int cz = (z0 - length - 16) >> 4; cz <= (z0 + 24) >> 4; cz++) {
					chunks.add(new ChunkPos(cx, cz));
				}
			}
			return chunks;
		}

		void force(boolean force) {
			TurretRangeGameTests.force(level, chunks(), force);
		}

		/** Chunks chargés avec leurs entités et simulés au départ. */
		boolean ready() {
			return TurretRangeGameTests.ready(level, chunks(), new BlockPos(x0, floorY, z0));
		}

		/** Sol de pierre sur toute la piste. */
		void floor() {
			fill(-half, half, -16, length, 0, Blocks.STONE);
		}

		/**
		 * Remplit la couche {@code dy} (0 : couche du sol, sous {@code floorY} ; 1 : première couche au-dessus) de {@code u0..u1} en
		 * travers et de {@code v0..v1} le long de la piste.
		 */
		void fill(int u0, int u1, int v0, int v1, int dy, Block block) {
			BlockState state = block.defaultBlockState();
			for (int u = u0; u <= u1; u++) {
				for (int v = v0; v <= v1; v++) {
					level.setBlock(new BlockPos(x0 + u, floorY - 1 + dy, worldZ(v + 0.5)), state, Block.UPDATE_CLIENTS);
				}
			}
		}

		void set(int u, int v, int dy, BlockState state) {
			level.setBlock(new BlockPos(x0 + u, floorY - 1 + dy, worldZ(v + 0.5)), state, Block.UPDATE_CLIENTS);
		}

		/**
		 * Marche de hauteur {@code height} (multiple de 0,5) au-dessus du sol, de {@code u0..u1} en travers, au bloc {@code v} : blocs
		 * pleins puis, pour un demi, une dalle basse.
		 */
		void raise(int u0, int u1, int v, double height) {
			int full = (int) Math.floor(height + 1.0e-9);
			boolean half = height - full > 0.25;
			BlockState slab = Blocks.SMOOTH_STONE_SLAB.defaultBlockState();
			for (int u = u0; u <= u1; u++) {
				for (int dy = 1; dy <= full; dy++) {
					set(u, v, dy, Blocks.STONE.defaultBlockState());
				}
				if (half) {
					set(u, v, full + 1, slab);
				}
			}
		}

		/**
		 * Rampe de dalles pleine largeur : {@code count} marches de 0,5 de haut sur un bloc de long (pente 1:2), la première au bloc
		 * {@code v0}, sur toute la largeur {@code u0..u1} (le châssis comme les roues), suivie d'un plateau jusqu'à {@code vEnd}.
		 */
		void slabRamp(int u0, int u1, int v0, int count, int vEnd) {
			for (int i = 0; i < count; i++) {
				raise(u0, u1, v0 + i, 0.5 * (i + 1));
			}
			for (int v = v0 + count; v <= vEnd; v++) {
				raise(u0, u1, v, 0.5 * count);
			}
		}

		/**
		 * Escalier de blocs d'escalier vanilla ({@code stairs}) montant vers le nord, pleine largeur {@code u0..u1} : {@code count}
		 * blocs, d'un bloc de haut et de long chacun (marches de 0,5 sur 0,5, pente 45°), le premier au bloc {@code v0}, posés sur de
		 * la pierre pleine, suivis d'un plateau jusqu'à {@code vEnd}.
		 */
		void stairs(Block stairs, int u0, int u1, int v0, int count, int vEnd) {
			BlockState state = stairs.defaultBlockState().setValue(StairBlock.FACING, ascendingFacing(stairs));
			for (int u = u0; u <= u1; u++) {
				for (int k = 0; k < count; k++) {
					for (int dy = 1; dy <= k; dy++) {
						set(u, v0 + k, dy, Blocks.STONE.defaultBlockState());
					}
					set(u, v0 + k, k + 1, state);
				}
			}
			for (int v = v0 + count; v <= vEnd; v++) {
				raise(u0, u1, v, count);
			}
		}

		AABB box() {
			return new AABB(x0 - half - 8, floorY - 8, z0 - length - 8, x0 + half + 9, floorY + 40, z0 + 24);
		}

		/** Retire les vaisseaux de la piste, vide ses blocs et rend ses chunks. */
		void release() {
			for (ShipEntity ship : List.copyOf(ShipManager.get(level).intersecting(box()))) {
				ship.discard();
			}
			for (BlockPos pos : BlockPos.betweenClosed(x0 - half, floorY - 2, z0 - length, x0 + half, floorY + 8, z0 + 16)) {
				if (!level.getBlockState(pos).isAir()) {
					level.setBlock(pos, Blocks.AIR.defaultBlockState(), Block.UPDATE_CLIENTS);
				}
			}
			force(false);
		}

		/**
		 * Pose le véhicule {@code plan} sur la piste, centré en travers sur {@code u}, avant à l'abscisse {@code v}, bas du châssis à
		 * {@code clearance} au-dessus du sol (sans rotation) ; batteries pleines, réacteur chargé. Étiqueté {@link #TAG}.
		 */
		Vehicle spawn(Plan plan, double u, double v, double clearance) {
			return place(level, plan, new BlockPos(x0, floorY, worldZ(v)), x0 + u - plan.width() / 2.0 + 0.5, floorY + clearance, z0 - v);
		}
	}

	/**
	 * Pose le véhicule {@code plan} dans le monde, coin bas nord-ouest de son châssis en {@code (x, y, z)} (sans rotation, avant vers
	 * le nord), créé à la case {@code origin} ; batteries pleines, réacteur chargé. Étiqueté {@link #TAG}.
	 */
	static Vehicle place(ServerLevel level, Plan plan, BlockPos origin, double x, double y, double z) {
		ShipEntity ship = ShipEntity.create(level, plan.storage(), origin);
		ship.setPose(new Vector3d(x, y, z).add(ship.getCenterOfMass()), new Quaterniond());
		ship.addTag(TAG);
		if (!level.addFreshEntity(ship)) {
			throw new IllegalStateException("ajout du véhicule refusé");
		}
		Vehicle vehicle = new Vehicle(ship, plan);
		for (int i = 0; i < plan.batteries().size(); i++) {
			BatteryBlockEntity battery = vehicle.battery(i);
			battery.setStored(battery.capacity());
		}
		if (plan.reactor() != null && ship.blockEntityHost().get(plan.reactor()) instanceof ReactorBlockEntity reactor) {
			reactor.setItem(0, new ItemStack(ModItems.refined(OreType.URANIUM), 16));
		}
		return vehicle;
	}

	/**
	 * Orientation d'un bloc d'escalier dont la moitié haute est au nord (dans le sens de la piste : l'escalier monte vers le nord).
	 * Lue dans la forme de collision (pas supposée) : la boîte qui monte à 1 doit tenir dans la moitié nord du bloc.
	 */
	static Direction ascendingFacing(Block stairs) {
		for (Direction facing : List.of(Direction.NORTH, Direction.SOUTH)) {
			BlockState state = stairs.defaultBlockState().setValue(StairBlock.FACING, facing);
			for (AABB box : state.getCollisionShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO).toAabbs()) {
				if (box.maxY > 0.99 && box.maxZ < 0.51) {
					return facing;
				}
			}
		}
		throw new IllegalStateException("moitié haute de l'escalier introuvable au nord ou au sud : " + stairs);
	}

	// --- Chocs ---------------------------------------------------------------------------------------------------

	/** Relevé des chocs d'un vaisseau (écouteur à retirer par {@link #close}). */
	static final class Impacts implements ShipImpactListener {
		private final ShipEntity ship;
		final List<ShipImpact> all = new ArrayList<>();

		Impacts(ShipEntity ship) {
			this.ship = ship;
			ShipImpactListener.register(this);
		}

		@Override
		public void onImpacts(ShipEntity target, List<ShipImpact> impacts) {
			if (target == ship) {
				all.addAll(impacts);
			}
		}

		double maxSpeed() {
			double max = 0.0;
			for (ShipImpact impact : all) {
				max = Math.max(max, impact.approachSpeed());
			}
			return max;
		}

		void close() {
			ShipImpactListener.LISTENERS.remove(this);
		}
	}

	/** Block entity de bord à une position locale (null si absente). */
	static SEBlockEntity hosted(ShipEntity ship, BlockPos local) {
		return ship.blockEntityHost().get(local);
	}
}
