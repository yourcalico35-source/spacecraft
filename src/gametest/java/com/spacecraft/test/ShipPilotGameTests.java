package com.spacecraft.test;

import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.content.blockentity.CargoContainerBlockEntity;
import com.spacecraft.content.blockentity.MachineBlockEntity;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.core.OreType;
import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.ModItems;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipSettings;
import com.spacecraft.ship.assembly.ShipAssembler;
import com.spacecraft.ship.assembly.ShipDisassembler;
import com.spacecraft.ship.assembly.ShipOperationResult;
import com.spacecraft.ship.collision.HullSamples;
import com.spacecraft.ship.control.PilotInput;
import com.spacecraft.ship.control.ShipController;
import com.spacecraft.ship.grid.ShipBlockEntityHost;
import com.spacecraft.ship.math.ShipTransform;
import com.spacecraft.ship.storage.ShipBlockStorage;
import java.util.List;
import java.util.Locale;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3d;

/**
 * Pilotage (P2b) : propulseurs et énergie, amortisseurs et gyroscopes, vol stationnaire dans la gravité, block
 * entities qui tournent à bord, conservation de leur état au désassemblage, poste de pilotage et ticket de chunks ;
 * intégration avec les collisions (P2c) : garage sur train d'atterrissage, décollage piloté, atterrissage.
 */
public class ShipPilotGameTests {
	/**
	 * Centre de la croix (poste au centre, un propulseur sur chaque face, tuyère vers l'extérieur, batterie et gyroscope au-dessus).
	 * Avec les propulseurs atmosphériques à empreinte (fiche 07, {@link AtmoThrusters#length()} cases), la croix fait
	 * 2 × longueur + 1 blocs de large : dans la zone de 8 × 8 × 8, ses bouts toucheraient les murs de barrières et elle ne pourrait
	 * plus avancer librement. Elle est donc construite au-dessus des murs : à 13 de haut, le propulseur du bas s'arrête au moins deux
	 * blocs au-dessus du plafond de barrières (y = 8) ; aucun mur autour.
	 */
	private static final BlockPos CENTER = new BlockPos(3, 13, 3);

	private static ShipEntity assemble(GameTestHelper helper, BlockPos start) {
		ShipOperationResult result = ShipAssembler.assemble(helper.getLevel(), helper.absolutePos(start));
		helper.assertTrue(result.success(), "assemblage refusé : " + result.message().getString());
		return result.ship();
	}

	private static void setFacing(GameTestHelper helper, BlockPos pos, Block block, Direction facing) {
		helper.setBlock(pos, block.defaultBlockState().setValue(SEBlock.FACING, facing));
	}

	/** Construit le vaisseau « croix » ; renvoie l'origine relative (coin minimal) de ses blocs. */
	private static BlockPos buildCross(GameTestHelper helper, boolean withBattery) {
		Cockpits.place(helper, CENTER, Direction.NORTH);
		for (Direction direction : Direction.values()) {
			// Propulseurs atmosphériques à empreinte (fiche 07) : dos contre le poste, ventilateur au bout. Poste de 6 cases : les propulseurs avant, arrière et du haut se posent après son nez, sa masse arrière et sa verrière.
			helper.setBlock(Cockpits.outside(CENTER, Direction.NORTH, direction), AtmoThrusters.state(direction));
		}
		helper.setBlock(CENTER.above().west(), ModBlocks.GYROSCOPE);
		if (withBattery) {
			helper.setBlock(CENTER.above().east(), ModBlocks.BATTERY);
			helper.getBlockEntity(CENTER.above().east(), BatteryBlockEntity.class).setStored(1.0);
		}
		int reach = AtmoThrusters.length();
		// Le propulseur avant part du nez du poste : une case de plus vers le nord.
		return CENTER.offset(-reach, -reach, -reach - 1);
	}

	/** Pavé de maniabilité : poste au centre (face au nord), batterie à l'ouest, gyroscopes autour, dans la couche du milieu. */
	private static final BlockPos SLAB_SEAT = new BlockPos(2, 1, 2);
	private static final BlockPos SLAB_BATTERY = new BlockPos(1, 1, 2);
	/**
	 * Hors de la tranche x = 2 du poste de 6 cases (nez (2, 1, 1), siège, masse arrière (2, 1, 3)) : en (1, 1, 1) et (1, 1, 3) au
	 * lieu de (2, 1, 1) et (2, 1, 3).
	 */
	private static final List<BlockPos> SLAB_GYROSCOPES = List.of(new BlockPos(3, 1, 2), new BlockPos(1, 1, 1), new BlockPos(1, 1, 3),
		new BlockPos(3, 1, 1));

	/** Pavé plein 5×5×3 d'armure {@code armor} avec {@code gyroscopes} gyroscopes (1 à 4). */
	private static ShipBlockStorage slab(Block armor, int gyroscopes) {
		ShipBlockStorage storage = new ShipBlockStorage();
		for (BlockPos pos : BlockPos.betweenClosed(0, 0, 0, 4, 2, 4)) {
			storage.setBlockState(pos.immutable(), armor.defaultBlockState());
		}
		// Poste de 6 cases noyé dans le pavé : il remplace les armures de ses cases.
		Cockpits.replace(storage, SLAB_SEAT, Direction.NORTH);
		storage.setBlockState(SLAB_BATTERY, ModBlocks.BATTERY.defaultBlockState());
		for (BlockPos gyroscope : SLAB_GYROSCOPES.subList(0, gyroscopes)) {
			storage.setBlockState(gyroscope, ModBlocks.GYROSCOPE.defaultBlockState());
		}
		return storage;
	}

	private static <T extends SEBlockEntity> T hosted(ShipEntity ship, BlockPos local, Class<T> type) {
		ShipBlockEntityHost host = ship.blockEntityHost();
		SEBlockEntity blockEntity = host == null ? null : host.get(local);
		if (!type.isInstance(blockEntity)) {
			throw new AssertionError("block entity " + type.getSimpleName() + " absente à bord en " + local.toShortString() + " : " + blockEntity);
		}
		return type.cast(blockEntity);
	}

	private static int count(Container container, Item item) {
		int total = 0;
		for (int slot = 0; slot < container.getContainerSize(); slot++) {
			ItemStack stack = container.getItem(slot);
			if (stack.is(item)) {
				total += stack.getCount();
			}
		}
		return total;
	}

	/**
	 * Sans aucune source d'énergie, la commande « avant » ne fait pas bouger le vaisseau horizontalement (seule la
	 * gravité, si elle est activée, peut le faire tomber). Mesuré avant que le vaisseau, à 1 bloc du plafond de barrières de la
	 * zone, ne le touche (vers le 9e tick sous gravité) : au contact, le choc et le frottement le font bouger, sans rapport avec
	 * l'énergie.
	 */
	@GameTest(maxTicks = 40)
	public void thrustersWithoutPowerDoNotPush(GameTestHelper helper) {
		BlockPos origin = buildCross(helper, false);
		ShipEntity ship = assemble(helper, CENTER);
		Vector3d start = new Vector3d(ship.getTransform().position());
		PilotInput forward = new PilotInput(0, 0, 1, 0, 0, 0);
		helper.onEachTick(() -> ship.applyPilotInput(forward, false));
		helper.runAfterDelay(6, () -> {
			helper.assertTrue(ship.getCollisionBody().lastContactCount() == 0, "mesure à faire avant le contact avec le sol");
			Vector3d moved = new Vector3d(ship.getTransform().position()).sub(start);
			helper.assertTrue(Math.abs(ship.getVelocity().z()) < 1.0e-3 && Math.abs(ship.getVelocity().x()) < 1.0e-3,
				"vitesse horizontale sans énergie : " + ship.getVelocity());
			helper.assertTrue(Math.abs(moved.x) < 1.0e-3 && Math.abs(moved.z) < 1.0e-3, "déplacement horizontal sans énergie : " + moved);
			helper.assertValueEqual(ship.control().powerFactor(), 0.0, "facteur d'énergie");
			helper.assertTrue(ship.seats().isCockpit(CENTER.subtract(origin)), "poste de pilotage reconnu à bord");
			ship.discard();
			helper.succeed();
		});
	}

	/**
	 * Sur batterie : une impulsion « avant » fait avancer le vaisseau vers le nord (regard du poste), puis, sans entrée,
	 * les amortisseurs l'arrêtent (et le maintiennent en l'air si la gravité est activée) et les gyroscopes stoppent sa
	 * rotation ; la batterie s'est vidée un peu ; le vaisseau en mouvement retient ses chunks. Sans gravité, il s'endort
	 * ensuite et libère ses chunks.
	 */
	@GameTest(maxTicks = 140)
	public void dampenersAndGyroscopesStopTheShip(GameTestHelper helper) {
		BlockPos origin = buildCross(helper, true);
		ShipEntity ship = assemble(helper, CENTER);
		BlockPos batteryLocal = CENTER.above().east().subtract(origin);
		Vector3d start = new Vector3d(ship.getTransform().position());
		PilotInput nudge = new PilotInput(0, 0, 0.05F, 0, 0, 0);
		for (int tick = 1; tick <= 3; tick++) {
			helper.runAfterDelay(tick, () -> ship.applyPilotInput(nudge, false));
		}
		// Comme un client qui relâche la touche : une entrée nulle (sinon la dernière vaudrait encore 10 ticks).
		helper.runAfterDelay(4, () -> ship.applyPilotInput(PilotInput.ZERO, false));
		helper.runAfterDelay(8, () -> {
			helper.assertValueEqual(ship.getCollisionBody().lastContactCount(), 0, "vol libre, sans contact");
			helper.assertTrue(ship.getVelocity().z() < -0.1, "le vaisseau aurait dû avancer vers le nord : " + ship.getVelocity());
			helper.assertTrue(ship.ticketChunk() != null, "un vaisseau en mouvement retient ses chunks");
			// Perturbation : dérive et rotation, sans aucune entrée pilote.
			ship.setVelocity(new Vector3d(3, 1, -2));
			ship.setAngularVelocity(new Vector3d(0.2, 0.5, -0.3));
		});
		helper.runAfterDelay(60, () -> {
			helper.assertTrue(ship.getVelocity().length() < 0.01, "amortisseurs : vitesse résiduelle " + ship.getVelocity().length());
			helper.assertTrue(ship.getAngularVelocity().length() < 1.0e-3, "gyroscopes : rotation résiduelle " + ship.getAngularVelocity().length());
			helper.assertTrue(ship.getTransform().position().z() < start.z, "déplacement net vers le nord attendu");
			double stored = hosted(ship, batteryLocal, BatteryBlockEntity.class).stored();
			helper.assertTrue(stored < 1.0, "la propulsion aurait dû puiser dans la batterie : " + stored);
		});
		helper.runAfterDelay(110, () -> {
			if (ShipSettings.gravityEnabled) {
				helper.assertTrue(ship.getVelocity().length() < 0.01, "vol stationnaire attendu : " + ship.getVelocity());
			} else {
				helper.assertTrue(ship.isAsleep(), "le vaisseau arrêté doit s'endormir");
				helper.assertTrue(ship.ticketChunk() == null, "ticket de chunks libéré au sommeil");
			}
			ship.discard();
			helper.succeed();
		});
	}

	/**
	 * Vol stationnaire avec la gravité des vaisseaux activée (environnement dédié : ce lot tourne seul, le réglage
	 * global ne gêne aucun autre test ; il est ensuite remis à sa valeur d'origine). Amortisseurs actifs : le vaisseau
	 * tient son altitude ; coupés, il tombe (vérifié avant qu'il ne touche le sol, 2 blocs plus bas).
	 */
	/**
	 * Maniabilité (2026-10-22), en apesanteur : quatre pavés 5×5×3 superposés au-dessus de la zone, lacet à fond pendant 10
	 * ticks. Le couple disponible suit le nombre de gyroscopes ; en armure lourde (≈ 235 t), 4 gyroscopes font tourner bien plus
	 * vite qu'un seul ; avec un gyroscope, le même pavé en armure légère (≈ 40 t) tourne bien plus vite que le lourd ; et le
	 * léger, qui suit déjà la consigne de base avec un gyroscope, tourne encore plus vite avec 4 (vitesse de rotation relevée).
	 */
	@GameTest(environment = TopologyTests.NO_GRAVITY, maxTicks = 40)
	public void moreGyroscopesAndLessMassTurnFaster(GameTestHelper helper) {
		ShipEntity heavyOne = DockingTests.spawn(helper, slab(ModBlocks.HEAVY_ARMOR_BLOCK, 1), new BlockPos(1, 12, 1));
		ShipEntity heavyFour = DockingTests.spawn(helper, slab(ModBlocks.HEAVY_ARMOR_BLOCK, 4), new BlockPos(1, 18, 1));
		ShipEntity lightOne = DockingTests.spawn(helper, slab(ModBlocks.LIGHT_ARMOR_BLOCK, 1), new BlockPos(1, 24, 1));
		ShipEntity lightFour = DockingTests.spawn(helper, slab(ModBlocks.LIGHT_ARMOR_BLOCK, 4), new BlockPos(1, 30, 1));
		List<ShipEntity> ships = List.of(heavyOne, heavyFour, lightOne, lightFour);
		for (ShipEntity ship : ships) {
			hosted(ship, SLAB_BATTERY, BatteryBlockEntity.class).setStored(BlockDefinitions.BATTERY.capacityMWh());
		}
		helper.runAfterDelay(4, () -> {
			double one = ShipController.flightModel(heavyOne).maxTorque();
			helper.assertValueEqual(one, BlockDefinitions.GYROSCOPE.maxTorqueNm(), "couple d'un gyroscope alimenté");
			helper.assertValueEqual(ShipController.flightModel(heavyFour).maxTorque(), 4 * one, "couple de 4 gyroscopes");
			helper.assertTrue(heavyOne.physicsMass() > 5 * lightOne.physicsMass(), "armure lourde : " + heavyOne.physicsMass() + " kg contre "
				+ lightOne.physicsMass());
		});
		PilotInput yaw = new PilotInput(0, 0, 0, 0, 1, 0);
		for (int tick = 5; tick < 15; tick++) {
			helper.runAfterDelay(tick, () -> ships.forEach(ship -> ship.applyPilotInput(yaw, false)));
		}
		helper.runAfterDelay(15, () -> {
			double heavy1 = Math.abs(heavyOne.getAngularVelocity().y());
			double heavy4 = Math.abs(heavyFour.getAngularVelocity().y());
			double light1 = Math.abs(lightOne.getAngularVelocity().y());
			double light4 = Math.abs(lightFour.getAngularVelocity().y());
			String rates = String.format(Locale.ROOT, "lourd 1 gyroscope %.3f, lourd 4 gyroscopes %.3f, léger 1 gyroscope %.3f, léger 4 gyroscopes "
				+ "%.3f rad/s", heavy1, heavy4, light1, light4);
			helper.assertTrue(heavy1 > 0.05, "le pavé lourd tourne avec un gyroscope : " + rates);
			helper.assertTrue(heavy4 > 1.5 * heavy1, "plus de gyroscopes, plus maniable : " + rates);
			helper.assertTrue(light1 > 1.5 * heavy1, "plus léger, plus maniable : " + rates);
			helper.assertTrue(light4 > 1.3 * light1 && light4 > ShipController.PILOT_ANGULAR_SPEED * 1.2,
				"même léger, plus de gyroscopes : plus maniable : " + rates);
			ships.forEach(ShipEntity::discard);
			helper.succeed();
		});
	}

	@GameTest(maxTicks = 100, environment = "spacecraft-test:ship_gravity")
	public void hoverAgainstGravity(GameTestHelper helper) {
		// Poste à 6 de haut : le propulseur atmosphérique du bas (fiche 07, à empreinte) s'arrête 1 + longueur blocs plus bas.
		BlockPos cockpit = new BlockPos(3, 6, 3);
		Cockpits.place(helper, cockpit, Direction.NORTH);
		helper.setBlock(cockpit.below(), AtmoThrusters.state(Direction.DOWN));
		helper.setBlock(cockpit.east(), ModBlocks.BATTERY);
		helper.getBlockEntity(cockpit.east(), BatteryBlockEntity.class).setStored(1.0);
		boolean gravityBefore = ShipSettings.gravityEnabled;
		ShipSettings.gravityEnabled = true;
		ShipEntity ship;
		try {
			ship = assemble(helper, cockpit);
		} catch (RuntimeException | AssertionError e) {
			ShipSettings.gravityEnabled = gravityBefore;
			throw e;
		}
		double startY = ship.getTransform().position().y();
		helper.runAfterDelay(40, () -> {
			try {
				double drift = ship.getTransform().position().y() - startY;
				helper.assertTrue(Math.abs(drift) < 0.05, String.format(Locale.ROOT, "dérive verticale en vol stationnaire : %.4f", drift));
				helper.assertTrue(ship.getVelocity().length() < 0.01, "vitesse en vol stationnaire : " + ship.getVelocity());
				helper.assertTrue(ship.control().lastThrottle() > 0.01, "le propulseur du bas doit porter le poids");
				ship.applyPilotInput(PilotInput.ZERO, true);
				helper.assertTrue(!ship.control().dampeners(), "amortisseurs coupés");
			} catch (RuntimeException | AssertionError e) {
				ShipSettings.gravityEnabled = gravityBefore;
				throw e;
			}
		});
		helper.runAfterDelay(46, () -> {
			try {
				helper.assertTrue(ship.getVelocity().y() < -1.0, "sans amortisseurs, le vaisseau doit tomber : " + ship.getVelocity());
			} finally {
				ShipSettings.gravityEnabled = gravityBefore;
				ship.discard();
			}
			helper.succeed();
		});
	}

	/**
	 * Une raffinerie à bord, alimentée par une batterie à bord, raffine son minerai (block entities tickées par le vaisseau).
	 * Raffinerie de 2×4×2 cases : case principale (2,2,2), empreinte x 2–3, y 1–4, z 2–3 ; batterie contre son flanc est, armure
	 * devant sa case (0,0,0) (coin minimal du vaisseau en (2,1,1)). Le vaisseau repose sur un sol de pierre (y = 0), pas sur le sol
	 * de barrières de la zone.
	 */
	@GameTest(maxTicks = 200)
	public void refineryWorksOnBoard(GameTestHelper helper) {
		for (BlockPos pos : BlockPos.betweenClosed(1, 0, 0, 5, 0, 4)) {
			helper.setBlock(pos, Blocks.STONE);
		}
		BlockPos refinery = new BlockPos(2, 2, 2);
		BlockPos batteryPos = refinery.east(2);
		helper.setBlock(refinery, ModBlocks.REFINERY);
		helper.setBlock(batteryPos, ModBlocks.BATTERY);
		helper.getBlockEntity(batteryPos, BatteryBlockEntity.class).setStored(1.0);
		helper.setBlock(new BlockPos(2, 1, 1), ModBlocks.LIGHT_ARMOR_BLOCK);
		ShipEntity ship = assemble(helper, refinery);
		BlockPos origin = new BlockPos(2, 1, 1);
		BlockPos refineryLocal = refinery.subtract(origin);
		Item raw = ModItems.raw(OreType.NICKEL);
		Item ingot = ModItems.refined(OreType.NICKEL);
		MachineBlockEntity machine = hosted(ship, refineryLocal, MachineBlockEntity.class);
		machine.setItem(0, new ItemStack(raw, 2));
		helper.assertTrue(machine.isHosted() && machine.gridContext() == ship.gridContext(), "raffinerie rattachée au vaisseau");
		helper.succeedWhen(() -> {
			helper.assertValueEqual(count(machine, ingot), 2, "lingots produits à bord");
			helper.assertTrue(hosted(ship, batteryPos.subtract(origin), BatteryBlockEntity.class).stored() < BlockDefinitions.BATTERY.capacityMWh(),
				"batterie de bord sollicitée");
			helper.assertItemEntityNotPresent(ingot);
			ship.discard();
		});
	}

	/** Un panneau solaire à bord, à midi et en plein ciel, charge la batterie de bord (exposition évaluée en monde). */
	@GameTest(skyAccess = true, maxTicks = 100)
	public void solarPanelChargesBatteryOnBoard(GameTestHelper helper) {
		helper.setTime(6000);
		BlockPos panel = new BlockPos(1, 1, 1);
		helper.setBlock(panel, ModBlocks.SOLAR_PANEL);
		helper.setBlock(panel.east(), ModBlocks.BATTERY);
		ShipEntity ship = assemble(helper, panel);
		BatteryBlockEntity battery = hosted(ship, new BlockPos(1, 0, 0), BatteryBlockEntity.class);
		helper.succeedWhen(() -> {
			helper.assertTrue(battery.stored() > 0, "batterie de bord toujours vide : " + battery.stored());
			ship.discard();
		});
	}

	/**
	 * L'état vivant des block entities à bord (charge, inventaire modifiés après l'assemblage) est sauvegardé avec le
	 * vaisseau et restauré à l'identique par le désassemblage, sans objet perdu ni dupliqué.
	 */
	@GameTest(maxTicks = 40)
	public void disassemblyKeepsLiveBlockEntityState(GameTestHelper helper) {
		BlockPos battery = new BlockPos(2, 1, 2);
		BlockPos cargo = battery.east();
		helper.setBlock(battery, ModBlocks.BATTERY);
		helper.setBlock(cargo, ModBlocks.SMALL_CARGO_CONTAINER);
		double capacity = BlockDefinitions.BATTERY.capacityMWh();
		double charge = 0.37 * capacity;
		helper.getBlockEntity(battery, BatteryBlockEntity.class).setStored(0.9 * capacity);
		ShipEntity ship = assemble(helper, battery);
		BlockPos batteryLocal = BlockPos.ZERO;
		BlockPos cargoLocal = new BlockPos(1, 0, 0);

		hosted(ship, batteryLocal, BatteryBlockEntity.class).setStored(charge);
		hosted(ship, cargoLocal, CargoContainerBlockEntity.class).setItem(4, new ItemStack(Items.DIAMOND, 7));
		CompoundTag saved = ship.getBlockEntityData(batteryLocal);
		helper.assertTrue(saved != null && Math.abs(saved.getDoubleOr("stored", -1) - charge) < 1.0e-12, "NBT de bord à jour : " + saved);

		ShipOperationResult result = ShipDisassembler.disassemble(ship);
		helper.assertTrue(result.success(), "désassemblage refusé : " + result.message().getString());
		helper.assertTrue(ship.isRemoved(), "le vaisseau doit disparaître");
		double stored = helper.getBlockEntity(battery, BatteryBlockEntity.class).stored();
		helper.assertTrue(Math.abs(stored - charge) < 1.0e-12, "charge restaurée : " + stored);
		helper.assertValueEqual(count(helper.getBlockEntity(cargo, CargoContainerBlockEntity.class), Items.DIAMOND), 7, "diamants du cargo");
		helper.assertItemEntityNotPresent(Items.DIAMOND);
		helper.succeed();
	}

	/**
	 * Poste de pilotage : un joueur s'assoit (œil dans le bloc du poste, regard vers le nord), un second ne peut pas
	 * prendre la même place, la commande n'est retenue que par le pilote ; en descendant, il se retrouve devant le poste.
	 */
	@SuppressWarnings("removal")
	@GameTest(maxTicks = 40)
	public void cockpitSeatsOnePilot(GameTestHelper helper) {
		BlockPos cockpit = new BlockPos(3, 1, 3);
		Cockpits.place(helper, cockpit, Direction.NORTH);
		// Derrière la masse arrière du poste de 6 cases.
		helper.setBlock(cockpit.south(2), ModBlocks.LIGHT_ARMOR_BLOCK);
		ShipEntity ship = assemble(helper, cockpit);
		// Siège du poste de 6 cases : son nez est devant, en z = 0 local.
		BlockPos cockpitLocal = new BlockPos(0, 0, 1);
		ServerPlayer pilot = helper.makeMockServerPlayerInLevel();
		ServerPlayer other = helper.makeMockServerPlayerInLevel();
		try {
			helper.assertTrue(ship.trySeat(pilot, cockpitLocal) == InteractionResult.SUCCESS, "le pilote doit pouvoir s'asseoir");
			helper.assertTrue(pilot.getVehicle() == ship, "pilote passager du vaisseau");
			helper.assertTrue(ship.trySeat(other, cockpitLocal) != InteractionResult.SUCCESS, "un seul pilote par poste");
			helper.assertTrue(other.getVehicle() == null, "le second joueur reste à pied");
			helper.assertValueEqual(ship.seats().controllerId(), pilot.getId(), "pilote aux commandes");

			// Œil dans la verrière, la case au-dessus du siège.
			Vec3 canopyCenter = ship.getTransform().toWorld(Vec3.atCenterOf(cockpitLocal.above()));
			helper.assertTrue(pilot.getEyePosition().distanceTo(canopyCenter) < 0.5, "œil du pilote dans le poste : " + pilot.getEyePosition());
			helper.assertTrue(Math.abs(net.minecraft.util.Mth.wrapDegrees(pilot.getYRot() - 180.0F)) < 1.0F, "regard vers le nord : " + pilot.getYRot());

			pilot.stopRiding();
			helper.assertTrue(ship.seats().isEmpty(), "poste libéré");
			// À droite du siège, première sortie du poste de 6 cases.
			Vec3 exit = ship.getTransform().toWorld(Vec3.atBottomCenterOf(cockpitLocal.east()));
			helper.assertTrue(pilot.position().distanceTo(exit) < 0.2, "sortie à droite du poste : " + pilot.position() + " au lieu de " + exit);
		} finally {
			helper.getLevel().getServer().getPlayerList().remove(pilot);
			helper.getLevel().getServer().getPlayerList().remove(other);
			ship.discard();
		}
		helper.succeed();
	}

	/** Point le plus bas de la coque (y monde relatif au test). */
	private static double hullBottom(GameTestHelper helper, ShipEntity ship) {
		HullSamples hull = ship.getCollisionBody().hull();
		ShipTransform pose = ship.getTransform();
		double originY = helper.absolutePos(BlockPos.ZERO).getY();
		double lowest = Double.MAX_VALUE;
		Vector3d p = new Vector3d();
		for (int i = 0; i < hull.size(); i++) {
			pose.localToWorld(hull.x(i), hull.y(i), hull.z(i), p);
			lowest = Math.min(lowest, p.y - originY);
		}
		return lowest;
	}

	/**
	 * Intégration pilotage × collisions, avec un vrai pilote assis au poste (joueur de test) et une entrée renvoyée à
	 * chaque tick comme le fait le client. Vaisseau posé sur 4 trains d'atterrissage, propulseur vers le bas, batterie,
	 * gyroscope, amortisseurs actifs : il se gare (le train porte le poids, les amortisseurs ne le soulèvent pas) ; le
	 * pilote immobile ne le libère pas ; « monter » le libère et le fait décoller ; entrée nulle, les amortisseurs le
	 * tiennent en vol stationnaire ; amortisseurs coupés, il retombe sans traverser la dalle et se regare.
	 */
	@SuppressWarnings("removal")
	@GameTest(skyAccess = true, maxTicks = 400)
	public void pilotTakesOffHoversAndLandsOnLandingGear(GameTestHelper helper) {
		helper.assertTrue(ShipSettings.gravityEnabled, "précondition : gravité des vaisseaux activée (valeur par défaut)");
		for (BlockPos pos : BlockPos.betweenClosed(0, 0, 0, 7, 0, 7)) {
			helper.setBlock(pos, Blocks.STONE);
		}
		for (int[] corner : new int[][] {{2, 2}, {4, 2}, {2, 4}, {4, 4}}) {
			setFacing(helper, new BlockPos(corner[0], 1, corner[1]), ModBlocks.LANDING_GEAR, Direction.DOWN);
		}
		// Propulseur atmosphérique à empreinte (fiche 07), debout à côté du poste : ventilateur dans la dalle (2, 2, 3), au-dessus des
		// patins comme l'ancien d'une case ; la case de la dalle est laissée libre pour lui, le dos est au niveau du poste.
		BlockPos hover = new BlockPos(2, 2, 3);
		for (BlockPos pos : BlockPos.betweenClosed(2, 2, 2, 4, 2, 4)) {
			if (!pos.equals(hover)) {
				helper.setBlock(pos, ModBlocks.LIGHT_ARMOR_BLOCK);
			}
		}
		BlockPos cockpit = new BlockPos(3, 3, 3);
		helper.setBlock(hover.above(AtmoThrusters.length() - 1), AtmoThrusters.state(Direction.DOWN));
		Cockpits.place(helper, cockpit, Direction.NORTH);
		helper.setBlock(cockpit.east(), ModBlocks.BATTERY);
		helper.getBlockEntity(cockpit.east(), BatteryBlockEntity.class).setStored(1.0);
		// Gyroscope sur le toit de la verrière (derrière le siège, c'est la masse arrière du poste de 6 cases).
		helper.setBlock(cockpit.above(2), ModBlocks.GYROSCOPE);
		ShipEntity ship = assemble(helper, cockpit);
		BlockPos cockpitLocal = cockpit.subtract(new BlockPos(2, 1, 2));
		helper.assertTrue(ship.seats().isCockpit(cockpitLocal), "poste de pilotage reconnu à bord");
		helper.assertTrue(ship.getCollisionBody().hull().gearCount() == 4, "4 trains d'atterrissage attendus à bord");
		helper.assertTrue(ship.control().dampeners(), "amortisseurs actifs par défaut");

		ServerPlayer pilot = helper.makeMockServerPlayerInLevel();
		// Entrée du pilote, renvoyée à chaque tick (comme le client) une fois qu'il est assis.
		PilotInput[] input = {null};
		double[] lowest = {Double.MAX_VALUE};
		double[] heights = new double[2];
		helper.onEachTick(() -> {
			if (input[0] != null && !ship.isRemoved()) {
				ship.applyPilotInput(input[0], false);
			}
			if (!ship.isRemoved()) {
				lowest[0] = Math.min(lowest[0], hullBottom(helper, ship));
			}
		});
		helper.startSequence()
			.thenWaitUntil(() -> {
				helper.assertTrue(ship.isParked(), "posé sur ses trains, amortisseurs actifs, il doit se garer (état "
					+ ship.getMotionState() + ", poussée " + ship.control().lastThrottle() + ")");
				double bottom = hullBottom(helper, ship);
				helper.assertTrue(Math.abs(bottom - 1.0) < 0.05, "patins attendus sur la dalle (y = 1) : " + bottom);
				heights[0] = ship.getTransform().position().y();
			})
			.thenExecute(() -> {
				helper.assertTrue(ship.trySeat(pilot, cockpitLocal) == InteractionResult.SUCCESS, "le pilote doit pouvoir s'asseoir");
				helper.assertValueEqual(ship.seats().controllerId(), pilot.getId(), "pilote aux commandes");
				input[0] = PilotInput.ZERO;
			})
			.thenExecuteAfter(10, () -> {
				helper.assertTrue(ship.isParked(), "un pilote immobile ne doit pas libérer le vaisseau garé (état " + ship.getMotionState() + ")");
				helper.assertTrue(ship.ticketChunk() != null, "un vaisseau occupé retient ses chunks");
				input[0] = new PilotInput(0, 0.2F, 0, 0, 0, 0);
			})
			.thenWaitUntil(() -> {
				helper.assertTrue(!ship.isParked(), "« monter » doit libérer le vaisseau garé");
				helper.assertTrue(ship.getTransform().position().y() > heights[0] + 1.0, String.format(Locale.ROOT,
					"le vaisseau doit décoller : %.3f (garé à %.3f)", ship.getTransform().position().y(), heights[0]));
			})
			.thenExecute(() -> input[0] = PilotInput.ZERO)
			.thenWaitUntil(() -> {
				helper.assertTrue(ship.getVelocity().length() < 0.01 && ship.getAngularVelocity().length() < 1.0e-3,
					"entrée nulle : les amortisseurs doivent arrêter le vaisseau, v = " + ship.getVelocity() + ", ω = " + ship.getAngularVelocity());
				heights[1] = ship.getTransform().position().y();
			})
			.thenExecuteAfter(20, () -> {
				double drift = ship.getTransform().position().y() - heights[1];
				helper.assertTrue(Math.abs(drift) < 0.05, String.format(Locale.ROOT, "dérive en vol stationnaire : %.4f", drift));
				helper.assertTrue(heights[1] > heights[0] + 1.0, "vol stationnaire au-dessus du sol attendu");
				helper.assertTrue(ship.getMotionState() == ShipEntity.MotionState.ACTIVE, "en vol stationnaire, le vaisseau reste simulé : "
					+ ship.getMotionState());
				helper.assertTrue(ship.control().lastThrottle() > 0.01, "le propulseur du bas doit porter le poids");
				// Coupure des amortisseurs (bascule), entrée toujours nulle.
				ship.applyPilotInput(PilotInput.ZERO, true);
				helper.assertTrue(!ship.control().dampeners(), "amortisseurs coupés");
			})
			.thenExecuteAfter(4, () -> helper.assertTrue(ship.getVelocity().y() < -0.5, "sans amortisseurs, le vaisseau doit tomber : "
				+ ship.getVelocity()))
			.thenWaitUntil(() -> {
				helper.assertTrue(ship.isParked(), "reposé sur ses trains, il doit se regarer (état " + ship.getMotionState() + ")");
				double bottom = hullBottom(helper, ship);
				helper.assertTrue(Math.abs(bottom - 1.0) < 0.05, "patins attendus sur la dalle (y = 1) : " + bottom);
			})
			.thenExecute(() -> {
				helper.assertTrue(lowest[0] > 1.0 - 0.1, "la coque est descendue dans la dalle : " + lowest[0]);
				helper.assertBlockPresent(Blocks.STONE, new BlockPos(3, 0, 3));
				helper.assertTrue(pilot.getVehicle() == ship, "le pilote est resté assis");
				input[0] = null;
				helper.getLevel().getServer().getPlayerList().remove(pilot);
				ship.discard();
			})
			.thenSucceed();
	}
}
