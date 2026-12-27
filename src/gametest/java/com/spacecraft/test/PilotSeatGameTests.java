package com.spacecraft.test;

import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.block.ship.ControlSeatBlock;
import com.spacecraft.content.block.ship.PilotSeatBlock;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.content.blockentity.ship.CockpitBlockEntity;
import com.spacecraft.content.item.ToolTarget;
import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.core.definition.ConstructionDefinition;
import com.spacecraft.core.definition.ConstructionDefinitions;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.logic.ActionList;
import com.spacecraft.logic.ActionService;
import com.spacecraft.logic.ActionSlot;
import com.spacecraft.logic.ActionTarget;
import com.spacecraft.logic.EquipService;
import com.spacecraft.logic.Equippable;
import com.spacecraft.logic.InteriorLightBlockEntity;
import com.spacecraft.logic.RateLimits;
import com.spacecraft.logic.ToolbarService;
import com.spacecraft.logic.terminal.GridTerminalMenu;
import com.spacecraft.logic.terminal.TerminalService;
import com.spacecraft.network.payload.SeatFirePayload;
import com.spacecraft.network.payload.SeatToolbarPayload;
import com.spacecraft.network.payload.ToolbarTriggerPayload;
import com.spacecraft.pressure.PressureService;
import com.spacecraft.pressure.Room;
import com.spacecraft.pressure.RoomStatus;
import com.spacecraft.registry.ModBlockEntities;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.ModItems;
import com.spacecraft.seat.SeatSession;
import com.spacecraft.seat.WorldSeatEntity;
import com.spacecraft.seat.WorldSeats;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.assembly.ShipAssembler;
import com.spacecraft.ship.assembly.ShipDisassembler;
import com.spacecraft.ship.assembly.ShipOperationResult;
import com.spacecraft.ship.control.PilotInput;
import com.spacecraft.ship.control.SeatFrame;
import com.spacecraft.ship.physics.BlockMass;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.survival.SuitService;
import com.spacecraft.survival.SuitState;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.WeakHashMap;
import net.fabricmc.fabric.api.entity.FakePlayer;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.joml.Vector3d;

/**
 * Siège de pilotage (siège de commande ouvert) : pose et orientations, forme ; à bord, il pilote comme le poste (entrées de vol
 * dans son repère, passager, sortie) ; sur une grille du monde, poste comme siège : on s'assoit sans piloter, la barre d'outils
 * commande les blocs de la grille avec les seuls droits du joueur, Maj fait descendre, l'assemblage et la casse débarquent ;
 * barre gardée à l'assemblage, au rechargement et au désassemblage ; paliers de construction.
 */
public class PilotSeatGameTests {
	/** Grille du monde : siège au centre (regard au nord), lampe à l'ouest, dalle d'armure dessous. */
	private static final BlockPos SEAT = new BlockPos(3, 2, 3);
	private static final BlockPos LIGHT = new BlockPos(2, 2, 3);
	/** Overworld irrespirable comme l'espace : seule la pièce fait respirer. */
	private static final String UNBREATHABLE = "spacecraft-test:unbreathable_air";

	private static String uniqueName(String prefix) {
		return prefix + "-" + UUID.randomUUID().toString().substring(0, 6);
	}

	/** État d'un siège regardant vers {@code direction} ; le poste de pilotage (bloc à empreinte, 6 cases) par son siège. */
	private static BlockState facing(net.minecraft.world.level.block.Block block, Direction direction) {
		return block == ModBlocks.COCKPIT ? Cockpits.state(direction) : block.defaultBlockState().setValue(SEBlock.FACING, direction);
	}

	private static ActionList list(ActionSlot... slots) {
		ActionList list = ActionList.EMPTY;
		for (int i = 0; i < slots.length; i++) {
			list = list.with(i, Optional.ofNullable(slots[i]));
		}
		return list;
	}

	private static ActionSlot slot(SEBlockEntity target, String action) {
		return new ActionSlot(new ActionTarget.BlockRef(target.blockId()), action);
	}

	/** Grille du monde : dalle d'armure 3×3, siège {@code seat} au centre, lampe à l'ouest. */
	private static void buildWorldGrid(GameTestHelper helper, BlockState seat) {
		for (int x = 1; x <= 4; x++) {
			for (int z = 2; z <= 4; z++) {
				helper.setBlock(new BlockPos(x, 1, z), ModBlocks.LIGHT_ARMOR_BLOCK);
			}
		}
		helper.setBlock(SEAT, seat);
		helper.setBlock(LIGHT, ModBlocks.INTERIOR_LIGHT);
	}

	/** Le joueur clique le siège du monde (même chemin que le clic droit vanilla : {@code useInGrid} avec le contexte statique). */
	private static InteractionResult use(GameTestHelper helper, ServerPlayer player, BlockPos relative) {
		BlockPos pos = helper.absolutePos(relative);
		BlockState state = helper.getLevel().getBlockState(pos);
		GridContext context = ConstructionTests.context(helper, relative);
		return ((SEBlock) state.getBlock()).useInGrid(context, state, pos, player, new BlockHitResult(Vec3.atCenterOf(pos), Direction.UP, pos, false));
	}

	/** Œil attendu de l'occupant du siège {@code relative} (monde). */
	private static Vec3 expectedEye(GameTestHelper helper, BlockPos relative) {
		BlockPos pos = helper.absolutePos(relative);
		Vector3d eye = SeatFrame.eyeLocal(pos, helper.getLevel().getBlockState(pos), new Vector3d());
		return new Vec3(eye.x, eye.y, eye.z);
	}

	// --- Bloc ----------------------------------------------------------------------------------------------

	/**
	 * Pose : regard dans la direction horizontale du joueur ; forme de siège (pas un cube, non occultant) qui tourne avec lui ;
	 * block entity de barre d'outils commune au poste ; masse et liste de composants ; œil sur l'assise, dans la case du dessus.
	 */
	@GameTest(maxTicks = 20)
	public void placementAndShape(GameTestHelper helper) {
		ServerPlayer player = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(1, 2, 1), uniqueName("builder"));
		try {
			for (Direction look : Direction.Plane.HORIZONTAL) {
				player.setYRot(look.toYRot());
				player.setXRot(30.0F);
				BlockPos pos = helper.absolutePos(new BlockPos(3, 2, 3));
				BlockPlaceContext context = new BlockPlaceContext(player, InteractionHand.MAIN_HAND, new ItemStack(ModBlocks.PILOT_SEAT),
					new BlockHitResult(Vec3.atCenterOf(pos), Direction.UP, pos, false));
				BlockState placed = ModBlocks.PILOT_SEAT.getStateForPlacement(context);
				helper.assertValueEqual(SEBlock.facing(placed), look, "regard du siège posé en regardant " + look);
			}
			BlockState north = facing(ModBlocks.PILOT_SEAT, Direction.NORTH);
			helper.assertTrue(!north.canOcclude(), "le siège n'occulte pas ses voisins");
			VoxelShape shape = north.getCollisionShape(helper.getLevel(), BlockPos.ZERO);
			helper.assertTrue(!shape.isEmpty() && shape.bounds().getYsize() < 1.0 + 1.0e-6, "forme bornée au bloc");
			helper.assertTrue(contains(shape, 0.5, 0.75, 0.85) && !contains(shape, 0.5, 0.75, 0.25), "dossier à l'arrière (sud) d'un siège tourné au nord");
			helper.assertTrue(!contains(shape, 0.5, 0.95, 0.5), "rien au-dessus de l'assise, devant le dossier");
			for (Direction direction : Direction.Plane.HORIZONTAL) {
				VoxelShape turned = facing(ModBlocks.PILOT_SEAT, direction).getCollisionShape(helper.getLevel(), BlockPos.ZERO);
				Direction back = direction.getOpposite();
				double bx = 0.5 + back.getStepX() * 0.35;
				double bz = 0.5 + back.getStepZ() * 0.35;
				double fx = 0.5 + direction.getStepX() * 0.25;
				double fz = 0.5 + direction.getStepZ() * 0.25;
				helper.assertTrue(contains(turned, bx, 0.75, bz) && !contains(turned, fx, 0.75, fz), "dossier à l'opposé du regard " + direction);
				helper.assertTrue(facing(ModBlocks.PILOT_SEAT, direction).getShape(helper.getLevel(), BlockPos.ZERO) == turned, "contour = collision");
			}
			helper.setBlock(SEAT, north);
			helper.assertTrue(helper.getBlockEntity(SEAT, CockpitBlockEntity.class).getType() == ModBlockEntities.COCKPIT, "barre d'outils du poste");
			helper.assertValueEqual(BlockMass.of(north), BlockDefinitions.PILOT_SEAT_MASS_KG, "masse");
			ConstructionDefinition definition = ConstructionDefinitions.get(north);
			helper.assertTrue(definition != null, "liste de composants déclarée");
			helper.assertValueEqual(definition.groups(), List.of(new ConstructionDefinition.ComponentGroup(ModItems.INTERIOR_PLATE, 1),
				new ConstructionDefinition.ComponentGroup(ModItems.CONSTRUCTION_COMPONENT, 2), new ConstructionDefinition.ComponentGroup(ModItems.DISPLAY, 1),
				new ConstructionDefinition.ComponentGroup(ModItems.COMPUTER, 1), new ConstructionDefinition.ComponentGroup(ModItems.STEEL_PLATE, 1)),
				"composants (sans verre, plaque d'acier finale)");
			helper.assertValueEqual(definition.criticalUnit(), definition.unitCount() - 1, "seuil = dernière unité, comme le poste");
			helper.assertTrue(definition.maxIntegrity() > 180.0F - 1.0e-3F && definition.maxIntegrity() < 182.0F, "intégrité 181 : "
				+ definition.maxIntegrity());
			ControlSeatBlock seat = (ControlSeatBlock) ModBlocks.PILOT_SEAT;
			helper.assertTrue(!seat.suppliesLifeSupport(), "siège ouvert : ni air ni recharge");
			double eyeAboveFloor = seat.eyeUp() + 0.5;
			helper.assertTrue(eyeAboveFloor > 1.3 && eyeAboveFloor < 1.6, "œil assis dans la case du dessus : " + eyeAboveFloor);
			helper.assertTrue(Math.abs(eyeAboveFloor - (PilotSeatBlock.SEAT_TOP_PX / 16.0 + PilotSeatBlock.SEATED_EYE)) < 1.0e-9, "œil sur l'assise");
		} finally {
			ConstructionTests.remove(helper, player);
		}
		helper.succeed();
	}

	private static boolean contains(VoxelShape shape, double x, double y, double z) {
		return shape.toAabbs().stream().anyMatch(box -> box.contains(x, y, z));
	}

	// --- À bord : comme le poste ---------------------------------------------------------------------------

	/** Croix de pilotage : siège au centre (regard à l'est), un propulseur par face, gyroscope et batterie au-dessus. */
	private static ShipBlockStorage seatCross() {
		ShipBlockStorage storage = new ShipBlockStorage();
		BlockPos center = new BlockPos(1, 1, 1);
		storage.setBlockState(center, facing(ModBlocks.PILOT_SEAT, Direction.EAST));
		for (Direction direction : Direction.values()) {
			AtmoThrusters.put(storage, center.relative(direction), direction);
		}
		storage.setBlockState(center.above().north(), ModBlocks.GYROSCOPE.defaultBlockState());
		storage.setBlockState(center.above().south(), ModBlocks.BATTERY.defaultBlockState());
		return storage;
	}

	/**
	 * À bord : on s'assoit au siège (pilote aux commandes, œil sur l'assise, regard dans l'axe du siège), la commande « avant »
	 * pousse le vaisseau dans le regard du siège (est), sans dérive latérale ; un second joueur ne prend pas la place.
	 */
	@GameTest(environment = TopologyTests.NO_GRAVITY, maxTicks = 40)
	public void shipSeatPilotsLikeCockpit(GameTestHelper helper) {
		// Croix de 2 × longueur + 1 blocs (propulseurs atmosphériques à empreinte, fiche 07) : dans la zone, ses bras toucheraient les
		// murs et le sol de barrières ; posée au-dessus des murs et du plafond (bras du bas au-dessus de y = 8).
		ShipEntity ship = TopologyTests.spawn(helper, seatCross(), new BlockPos(2, 13, 2));
		BlockPos seat = new BlockPos(1, 1, 1);
		TopologyTests.hosted(helper, ship, seat.above().south(), BatteryBlockEntity.class).setStored(1.0);
		ServerPlayer pilot = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(1, 2, 1), uniqueName("pilot"));
		ServerPlayer other = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(6, 2, 6), uniqueName("other"));
		helper.assertTrue(ship.seats().isCockpit(seat), "siège reconnu comme poste de commande");
		helper.assertValueEqual(ship.trySeat(pilot, seat), InteractionResult.SUCCESS, "le pilote s'assoit");
		helper.assertValueEqual(ship.seats().controllerId(), pilot.getId(), "pilote aux commandes");
		helper.assertTrue(ship.trySeat(other, seat) != InteractionResult.SUCCESS && other.getVehicle() == null, "un seul occupant");
		Vector3d eye = ship.getTransform().localToWorld(SeatFrame.eyeLocal(seat, ship.getBlockState(seat), new Vector3d()), new Vector3d());
		helper.assertTrue(pilot.getEyePosition().distanceTo(new Vec3(eye.x, eye.y, eye.z)) < 1.0e-3, "œil à l'œil du siège");
		Vec3 seatFloor = ship.getTransform().toWorld(Vec3.atBottomCenterOf(seat));
		helper.assertTrue(pilot.getEyePosition().y - seatFloor.y > 1.3, "œil au-dessus de l'assise : " + (pilot.getEyePosition().y - seatFloor.y));
		helper.assertTrue(Math.abs(Mth.wrapDegrees(pilot.getYRot() - Direction.EAST.toYRot())) < 1.0F, "regard à l'est : " + pilot.getYRot());
		PilotInput forward = new PilotInput(0, 0, 0.3F, 0, 0, 0);
		for (int tick = 1; tick <= 4; tick++) {
			helper.runAfterDelay(tick, () -> ship.applyPilotInput(forward, false));
		}
		helper.runAfterDelay(5, () -> ship.applyPilotInput(PilotInput.ZERO, false));
		helper.runAfterDelay(8, () -> {
			try {
				helper.assertValueEqual(ship.getCollisionBody().lastContactCount(), 0, "vol libre, sans contact");
				helper.assertTrue(ship.getVelocity().x() > 0.05, "le vaisseau avance dans le regard du siège (est) : " + ship.getVelocity());
				helper.assertTrue(Math.abs(ship.getVelocity().z()) < 0.2 * ship.getVelocity().x(), "sans dérive latérale : " + ship.getVelocity());
				pilot.stopRiding();
				helper.assertTrue(ship.seats().isEmpty(), "siège libéré");
			} finally {
				ConstructionTests.remove(helper, pilot);
				ConstructionTests.remove(helper, other);
				ship.discard();
			}
			helper.succeed();
		});
	}

	/**
	 * À bord avec un poste et un siège : le premier assis pilote, l'autre est passager ; le pilote parti, le passager prend la
	 * main ; en se levant, il se retrouve devant le siège.
	 */
	@GameTest(environment = TopologyTests.NO_GRAVITY, maxTicks = 20)
	public void shipSeatPassenger(GameTestHelper helper) {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, new BlockPos(0, 0, 0), new BlockPos(3, 0, 2), TopologyTests.armor());
		BlockPos cockpit = new BlockPos(1, 1, 1);
		BlockPos seat = new BlockPos(2, 1, 1);
		Cockpits.put(storage, cockpit, Direction.NORTH);
		storage.setBlockState(seat, facing(ModBlocks.PILOT_SEAT, Direction.NORTH));
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(1, 2, 1));
		ServerPlayer pilot = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(1, 4, 1), uniqueName("pilot"));
		ServerPlayer passenger = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(3, 4, 1), uniqueName("passenger"));
		try {
			helper.assertValueEqual(ship.trySeat(pilot, cockpit), InteractionResult.SUCCESS, "pilote au poste");
			helper.assertValueEqual(ship.trySeat(passenger, seat), InteractionResult.SUCCESS, "passager au siège");
			helper.assertValueEqual(ship.seats().controllerId(), pilot.getId(), "le premier assis pilote");
			helper.assertTrue(SeatSession.of(passenger) != null && SeatSession.of(passenger).cockpit() == TopologyTests.hosted(helper, ship, seat,
				CockpitBlockEntity.class), "barre du siège pour le passager");
			pilot.stopRiding();
			helper.assertValueEqual(ship.seats().controllerId(), passenger.getId(), "le passager prend les commandes");
			passenger.stopRiding();
			helper.assertTrue(ship.seats().isEmpty(), "plus personne");
			Vec3 front = ship.getTransform().toWorld(Vec3.atBottomCenterOf(seat.north()));
			helper.assertTrue(passenger.position().distanceTo(front) < 0.3, "sortie devant le siège : " + passenger.position() + " au lieu de " + front);
		} finally {
			ConstructionTests.remove(helper, pilot);
			ConstructionTests.remove(helper, passenger);
			ship.discard();
		}
		helper.succeed();
	}

	// --- Grille du monde -----------------------------------------------------------------------------------

	/**
	 * Grille du monde, pour le siège comme pour le poste : on s'assoit (monture invisible, œil à l'œil du siège, regard dans son
	 * axe, aucun vaisseau), la barre d'outils allume la lampe de la grille, le terminal K s'ouvre sur la grille avec la barre
	 * du siège ; la position ne dérive pas ; Maj fait descendre devant le siège et la monture disparaît.
	 */
	@GameTest(maxTicks = 40)
	public void worldPilotSeatSitsAndUsesToolbar(GameTestHelper helper) {
		worldSeatSitsAndUsesToolbar(helper, ModBlocks.PILOT_SEAT);
	}

	@GameTest(maxTicks = 40)
	public void worldCockpitSitsAndUsesToolbar(GameTestHelper helper) {
		worldSeatSitsAndUsesToolbar(helper, ModBlocks.COCKPIT);
	}

	private static void worldSeatSitsAndUsesToolbar(GameTestHelper helper, net.minecraft.world.level.block.Block block) {
		buildWorldGrid(helper, facing(block, Direction.NORTH));
		// Poste de pilotage (6 cases, nez devant le siège, masse arrière derrière) : sa première sortie est à droite du siège.
		BlockPos frontExit = block == ModBlocks.COCKPIT ? SEAT.east() : SEAT.north();
		InteriorLightBlockEntity light = helper.getBlockEntity(LIGHT, InteriorLightBlockEntity.class);
		CockpitBlockEntity cockpit = helper.getBlockEntity(SEAT, CockpitBlockEntity.class);
		cockpit.setToolbar(list(slot(light, "onoff")));
		cockpit.setActionList(3, list(slot(light, "on")));
		ServerPlayer player = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(3, 2, 1), uniqueName("sitter"));
		RateLimits.forget(player);
		helper.assertValueEqual(use(helper, player, SEAT), InteractionResult.SUCCESS, "on s'assoit au siège du monde");
		helper.assertTrue(player.getVehicle() instanceof WorldSeatEntity, "monté sur la monture du siège : " + player.getVehicle());
		WorldSeatEntity mount = (WorldSeatEntity) player.getVehicle();
		helper.assertValueEqual(mount.seatPos(), helper.absolutePos(SEAT), "monture au siège");
		helper.assertTrue(player.getEyePosition().distanceTo(expectedEye(helper, SEAT)) < 1.0e-3, "œil à l'œil du siège : " + player.getEyePosition());
		helper.assertTrue(Math.abs(Mth.wrapDegrees(player.getYRot() - Direction.NORTH.toYRot())) < 1.0F, "regard au nord : " + player.getYRot());
		SeatSession session = SeatSession.of(player);
		helper.assertTrue(session != null && !session.onShip() && session.cockpit() == cockpit, "siège du monde, barre de ce siège");
		helper.assertTrue(light.isEnabled(), "lampe allumée au départ");
		ToolbarService.Trigger trigger = ToolbarService.onTrigger(player, new ToolbarTriggerPayload(mount.getId(), helper.absolutePos(SEAT), 0));
		helper.assertTrue(trigger.accepted(), "barre d'outils : " + trigger);
		helper.assertTrue(!light.isEnabled(), "la barre bascule la lampe de la grille");
		helper.assertTrue(ToolbarService.onTrigger(player, new ToolbarTriggerPayload(mount.getId(), helper.absolutePos(SEAT), 3, 0)).accepted()
			&& light.isEnabled(), "la barre 4 rallume la lampe");
		helper.assertValueEqual(ToolbarService.onTrigger(player, new ToolbarTriggerPayload(mount.getId() + 1, helper.absolutePos(SEAT), 0)).outcome(),
			ToolbarService.Outcome.NOT_SEATED, "autre monture : refusé");
		helper.assertTrue(TerminalService.open(player, ToolTarget.NONE), "terminal ouvert assis");
		helper.assertTrue(player.containerMenu instanceof GridTerminalMenu menu && menu.seat() == cockpit, "onglet de la barre du siège");
		player.closeContainer();
		Vec3 seated = player.position();
		helper.startSequence()
			.thenExecuteAfter(10, () -> {
				helper.assertTrue(player.getVehicle() == mount, "toujours assis");
				helper.assertTrue(player.position().distanceTo(seated) < 1.0e-6, "aucune dérive : " + player.position().distanceTo(seated));
				player.setShiftKeyDown(true);
			})
			.thenExecuteAfter(3, () -> {
				try {
					helper.assertTrue(player.getVehicle() == null, "Maj : descendu");
					helper.assertTrue(mount.isRemoved(), "monture retirée sans passager");
					Vec3 front = Vec3.atBottomCenterOf(helper.absolutePos(frontExit));
					helper.assertTrue(player.position().distanceTo(front) < 0.3, "première sortie du siège : " + player.position() + " au lieu de " + front);
				} finally {
					ConstructionTests.remove(helper, player);
				}
			})
			.thenSucceed();
	}

	/**
	 * Grille d'autrui : le siège posé par un autre est réservé à son équipe (postes réservés à l'équipage, 2026-12-05 : tests
	 * complets dans {@code CrewSeatGameTests}) ; un siège public de sa base reste ouvert, mais la barre n'agit qu'avec les droits du
	 * joueur (comme le terminal) : la lampe d'un autre propriétaire ne bouge pas ; la sienne, si.
	 */
	@GameTest(maxTicks = 20)
	public void worldSeatToolbarRespectsOwnership(GameTestHelper helper) {
		buildWorldGrid(helper, facing(ModBlocks.PILOT_SEAT, Direction.NORTH));
		InteriorLightBlockEntity light = helper.getBlockEntity(LIGHT, InteriorLightBlockEntity.class);
		CockpitBlockEntity cockpit = helper.getBlockEntity(SEAT, CockpitBlockEntity.class);
		UUID owner = UUID.randomUUID();
		light.setPlacer(owner, "Owner");
		cockpit.setPlacer(owner, "Owner");
		cockpit.setToolbar(list(slot(light, "onoff")));
		ServerPlayer stranger = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(3, 2, 1), uniqueName("stranger"));
		RateLimits.forget(stranger);
		try {
			helper.assertValueEqual(use(helper, stranger, SEAT), InteractionResult.FAIL, "un passant s'assoit au siège d'autrui");
			helper.assertTrue(stranger.getVehicle() == null, "monté au siège d'autrui");
			cockpit.setPlacer(null, null);
			helper.assertValueEqual(use(helper, stranger, SEAT), InteractionResult.SUCCESS, "un passant peut s'asseoir au siège public");
			WorldSeatEntity mount = (WorldSeatEntity) stranger.getVehicle();
			ToolbarService.Trigger refused = ToolbarService.onTrigger(stranger, new ToolbarTriggerPayload(mount.getId(), helper.absolutePos(SEAT), 0));
			helper.assertTrue(!refused.accepted() && refused.result() == ActionService.Result.REFUSED, "barre refusée sur la lampe d'autrui : " + refused);
			helper.assertTrue(light.isEnabled(), "la lampe d'autrui n'a pas bougé");
			SeatToolbarPayload.Slot hidden = ToolbarService.payloadFor(stranger, SeatSession.of(stranger)).bar(0).slot(0);
			helper.assertTrue(hidden.has(SeatToolbarPayload.MISSING) && hidden.name().isEmpty() && !hidden.has(SeatToolbarPayload.ON),
				"cible d'autrui affichée absente, sans nom : " + hidden);
			light.setPlacer(stranger.getUUID(), stranger.getScoreboardName());
			helper.assertTrue(ToolbarService.onTrigger(stranger, new ToolbarTriggerPayload(mount.getId(), helper.absolutePos(SEAT), 0)).accepted(),
				"sa propre lampe : accordé");
			helper.assertTrue(!light.isEnabled(), "sa lampe s'éteint");
			stranger.stopRiding();
		} finally {
			ConstructionTests.remove(helper, stranger);
		}
		helper.succeed();
	}

	// --- Corrections après revue ------------------------------------------------------------------------------

	/**
	 * Pièce étanche pressurisée dans un environnement irrespirable : assis au poste (œil dans son bloc, paroi pleine) comme au
	 * siège (œil au-dessus), le joueur respire l'air de la pièce (case au-dessus du siège ou devant lui, comme à bord).
	 */
	@GameTest(environment = UNBREATHABLE, maxTicks = 40)
	public void worldCockpitBreathesRoomAir(GameTestHelper helper) {
		breathesRoomAir(helper, ModBlocks.COCKPIT);
	}

	@GameTest(environment = UNBREATHABLE, maxTicks = 40)
	public void worldPilotSeatBreathesRoomAir(GameTestHelper helper) {
		breathesRoomAir(helper, ModBlocks.PILOT_SEAT);
	}

	private static void breathesRoomAir(GameTestHelper helper, net.minecraft.world.level.block.Block block) {
		BlockPos seat = new BlockPos(2, 2, 2);
		// Poste de pilotage (6 cases) : la coque s'allonge d'une case vers le nord pour son nez et son pare-brise, et d'une case vers
		// le sud pour sa masse arrière ; la pièce est au-dessus de sa verrière (une de ses sondes), le siège d'une case a la sienne
		// au-dessus de lui.
		boolean cockpit = block == ModBlocks.COCKPIT;
		PressureTests.shell(helper, new BlockPos(1, 1, cockpit ? 0 : 1), new BlockPos(3, 5, cockpit ? 4 : 3), ModBlocks.LIGHT_ARMOR_BLOCK);
		helper.setBlock(seat, facing(block, Direction.NORTH));
		Room room = PressureTests.compute(helper, seat.above(cockpit ? 2 : 1));
		helper.assertTrue(room != null && room.status() == RoomStatus.SEALED, "pièce étanche : " + room);
		PressureTests.fill(helper, PressureTests.world(helper), room);
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		SuitService.runtime(player).setOxygen(50.0);
		SuitService.runtime(player).set(SuitState.HELMET_CLOSED, false);
		// L'œil dans la pièce : à travers la coque, le siège ne se prend pas (ShipReachGameTests#stationSeatsNeedALineOfSightToo).
		Vec3 eye = Vec3.atCenterOf(helper.absolutePos(seat.above(cockpit ? 2 : 1)));
		player.snapTo(eye.x, eye.y - player.getEyeHeight(), eye.z, 0.0F, 0.0F);
		helper.assertValueEqual(use(helper, player, seat), InteractionResult.SUCCESS, "assis");
		helper.runAfterDelay(15, () -> {
			try {
				int status = SuitService.runtime(player).status();
				helper.assertTrue(player.getVehicle() instanceof WorldSeatEntity, "toujours assis");
				helper.assertTrue((status & SuitState.BREATHABLE) != 0, "air de la pièce respirable assis : statut " + status);
				helper.assertTrue((status & SuitState.ASPHYXIA) == 0 && !SuitService.runtime(player).has(SuitState.HELMET_CLOSED),
					"ni asphyxie ni casque refermé");
				helper.assertTrue(PressureService.locate(player) != null && PressureService.locate(player).room().isSealed(), "pièce trouvée");
			} finally {
				ConstructionTests.remove(helper, player);
			}
			helper.succeed();
		});
	}

	/**
	 * Cockpit d'une case de large : fenêtre devant, parois sur les côtés, ouvert derrière, diagonales avant libres : en se levant,
	 * le joueur sort derrière (jamais en diagonale à travers le coin de deux parois). Arrière fermé aussi : il ne sort pas non
	 * plus par la diagonale avant.
	 */
	@GameTest(maxTicks = 20)
	public void worldSeatDismountNeverCutsCorners(GameTestHelper helper) {
		for (int x = 1; x <= 5; x++) {
			for (int z = 1; z <= 5; z++) {
				helper.setBlock(new BlockPos(x, 1, z), ModBlocks.LIGHT_ARMOR_BLOCK);
			}
		}
		helper.setBlock(SEAT, facing(ModBlocks.PILOT_SEAT, Direction.NORTH));
		for (int y = 2; y <= 3; y++) {
			helper.setBlock(new BlockPos(3, y, 2), ModBlocks.WINDOW_BLOCK);
			helper.setBlock(new BlockPos(2, y, 3), ModBlocks.LIGHT_ARMOR_BLOCK);
			helper.setBlock(new BlockPos(4, y, 3), ModBlocks.LIGHT_ARMOR_BLOCK);
		}
		ServerPlayer player = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(3, 2, 5), uniqueName("narrow"));
		ServerPlayer[] second = new ServerPlayer[1];
		try {
			helper.assertValueEqual(use(helper, player, SEAT), InteractionResult.SUCCESS, "assis");
			player.stopRiding();
			Vec3 behind = Vec3.atBottomCenterOf(helper.absolutePos(SEAT.south()));
			helper.assertTrue(player.position().distanceTo(behind) < 0.3, "sortie derrière : " + player.position() + " au lieu de " + behind);
			helper.setBlock(SEAT.south(), ModBlocks.LIGHT_ARMOR_BLOCK);
			helper.setBlock(SEAT.south().above(), ModBlocks.LIGHT_ARMOR_BLOCK);
			second[0] = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(5, 2, 5), uniqueName("narrow2"));
			helper.assertValueEqual(use(helper, second[0], SEAT), InteractionResult.SUCCESS, "second joueur assis");
			second[0].stopRiding();
			for (Direction side : List.of(Direction.EAST, Direction.WEST)) {
				Vec3 diagonal = Vec3.atBottomCenterOf(helper.absolutePos(SEAT.north().relative(side)));
				helper.assertTrue(second[0].position().distanceTo(diagonal) > 0.3, "pas de sortie en diagonale à travers le coin : "
					+ second[0].position());
			}
		} finally {
			ConstructionTests.remove(helper, player);
			if (second[0] != null) {
				ConstructionTests.remove(helper, second[0]);
			}
		}
		helper.succeed();
	}

	/**
	 * Hauteur libre : un bloc plein dans la case de l'œil refuse l'assise (siège du monde, siège d'un vaisseau) ; le poste, dont
	 * l'œil est dans son propre bloc, s'accepte sous un plafond.
	 */
	@GameTest(environment = TopologyTests.NO_GRAVITY, maxTicks = 20)
	public void seatNeedsHeadroom(GameTestHelper helper) {
		buildWorldGrid(helper, facing(ModBlocks.PILOT_SEAT, Direction.NORTH));
		helper.setBlock(SEAT.above(), ModBlocks.LIGHT_ARMOR_BLOCK);
		BlockPos cockpit = new BlockPos(1, 2, 3);
		Cockpits.place(helper, cockpit, Direction.NORTH);
		// Plafond au-dessus de la verrière (la case au-dessus du siège est la verrière, une case du poste).
		helper.setBlock(cockpit.above(2), ModBlocks.LIGHT_ARMOR_BLOCK);
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, new BlockPos(0, 0, 0), new BlockPos(2, 0, 2), TopologyTests.armor());
		BlockPos shipSeat = new BlockPos(1, 1, 1);
		storage.setBlockState(shipSeat, facing(ModBlocks.PILOT_SEAT, Direction.NORTH));
		storage.setBlockState(shipSeat.above(), ModBlocks.WINDOW_BLOCK.defaultBlockState());
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(1, 5, 1));
		ServerPlayer player = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(3, 2, 1), uniqueName("tall"));
		try {
			use(helper, player, SEAT);
			helper.assertTrue(player.getVehicle() == null, "bloc plein au-dessus du siège du monde : refusé");
			helper.assertTrue(WorldSeats.mountAt(helper.getLevel(), helper.absolutePos(SEAT)) == null, "aucune monture créée");
			BlockState state = ship.getBlockState(shipSeat);
			((SEBlock) state.getBlock()).useInGrid(ship.gridContext(), state, shipSeat, player,
				new BlockHitResult(Vec3.ZERO, Direction.UP, shipSeat, false));
			helper.assertTrue(player.getVehicle() == null, "fenêtre au-dessus du siège du vaisseau : refusé");
			// Devant le poste : le siège du monde et sa lampe ne le cachent pas.
			Vec3 front = Vec3.atBottomCenterOf(helper.absolutePos(cockpit.north(2)));
			player.snapTo(front.x, front.y, front.z, 0.0F, 0.0F);
			helper.assertValueEqual(use(helper, player, cockpit), InteractionResult.SUCCESS, "poste sous un plafond : accepté");
			helper.assertTrue(player.getVehicle() instanceof WorldSeatEntity, "assis au poste");
			player.stopRiding();
		} finally {
			ConstructionTests.remove(helper, player);
			ship.discard();
		}
		helper.succeed();
	}

	/**
	 * Délai de remontée : juste après s'être levé, un clic ne crée pas de monture (refus annoncé) ; une fois le délai de vanilla
	 * passé (60 ticks), on se rassoit. Le faux joueur d'un bloc automatique ne s'assoit jamais.
	 */
	@GameTest(maxTicks = 120)
	public void worldSeatBoardingCooldownAndFakePlayer(GameTestHelper helper) {
		buildWorldGrid(helper, facing(ModBlocks.PILOT_SEAT, Direction.NORTH));
		ServerPlayer player = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(3, 2, 1), uniqueName("again"));
		RateLimits.forget(player);
		helper.assertValueEqual(use(helper, player, SEAT), InteractionResult.SUCCESS, "assis");
		WorldSeatEntity first = (WorldSeatEntity) player.getVehicle();
		player.stopRiding();
		helper.assertTrue(use(helper, player, SEAT) != InteractionResult.SUCCESS && player.getVehicle() == null, "trop tôt : refusé");
		FakePlayer fake = FakePlayer.get(helper.getLevel());
		helper.assertTrue(use(helper, fake, SEAT) != InteractionResult.SUCCESS && fake.getVehicle() == null, "faux joueur refusé");
		helper.startSequence()
			.thenExecuteAfter(2, () -> {
				helper.assertTrue(first.isRemoved(), "ancienne monture retirée");
				helper.assertTrue(WorldSeats.mountAt(helper.getLevel(), helper.absolutePos(SEAT)) == null, "aucune monture créée par le refus");
			})
			.thenExecuteAfter(WorldSeats.BOARDING_COOLDOWN_TICKS, () -> {
				try {
					helper.assertValueEqual(use(helper, player, SEAT), InteractionResult.SUCCESS, "délai passé : on se rassoit");
					helper.assertTrue(player.getVehicle() instanceof WorldSeatEntity, "rassis");
					player.stopRiding();
				} finally {
					ConstructionTests.remove(helper, player);
				}
			})
			.thenSucceed();
	}

	/**
	 * Le délai de remontée appartient à l'entité joueur qui est descendue, sur l'horloge de son serveur : une nouvelle entité du même
	 * compte n'en hérite pas. C'est ce qui se passe quand on quitte un monde pour en ouvrir un autre dans le même jeu (serveur intégré
	 * neuf, horloge repartie de zéro) ou qu'on se reconnecte. Avant le correctif, la descente était retenue par UUID : le joueur
	 * descendu d'un poste dans un monde se voyait refuser un siège du monde suivant tant que l'horloge du nouveau serveur restait à
	 * moins de {@value WorldSeats#BOARDING_COOLDOWN_TICKS} ticks de celle de la descente (test client RemoteViewBody, après
	 * ShipPilot). Le joueur qui reste, lui, garde son délai.
	 */
	@GameTest(maxTicks = 20)
	public void worldSeatCooldownStaysWithItsPlayerEntity(GameTestHelper helper) {
		buildWorldGrid(helper, facing(ModBlocks.PILOT_SEAT, Direction.NORTH));
		UUID account = UUID.randomUUID();
		String name = uniqueName("rejoin");
		ServerPlayer before = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(3, 2, 1), name, account);
		boolean beforeGone = false;
		ServerPlayer after = null;
		try {
			RateLimits.forget(before);
			helper.assertValueEqual(use(helper, before, SEAT), InteractionResult.SUCCESS, "assis");
			before.stopRiding();
			helper.assertTrue(use(helper, before, SEAT) != InteractionResult.SUCCESS && before.getVehicle() == null,
				"même entité, trop tôt : refusé");
			ConstructionTests.remove(helper, before);
			beforeGone = true;
			after = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(3, 2, 1), name, account);
			RateLimits.forget(after);
			helper.assertValueEqual(use(helper, after, SEAT), InteractionResult.SUCCESS,
				"nouvelle entité du même compte : aucun délai hérité d'une autre entité ni d'une autre horloge");
			helper.assertTrue(after.getVehicle() instanceof WorldSeatEntity, "assise");
			after.stopRiding();
		} finally {
			if (!beforeGone) {
				ConstructionTests.remove(helper, before);
			}
			if (after != null) {
				ConstructionTests.remove(helper, after);
			}
		}
		helper.succeed();
	}

	/** Un seul occupant par siège du monde ; un siège incomplet (ou squelette) refuse qu'on s'y asseye, endommagé il sert. */
	@GameTest(maxTicks = 20)
	public void worldSeatOccupancyAndStages(GameTestHelper helper) {
		buildWorldGrid(helper, facing(ModBlocks.PILOT_SEAT, Direction.NORTH));
		ServerPlayer first = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(3, 2, 1), uniqueName("first"));
		ServerPlayer second = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(4, 2, 1), uniqueName("second"));
		try {
			helper.assertValueEqual(use(helper, first, SEAT), InteractionResult.SUCCESS, "premier assis");
			helper.assertTrue(use(helper, second, SEAT) != InteractionResult.SUCCESS && second.getVehicle() == null, "siège occupé");
			first.stopRiding();
			for (BuildStage stage : List.of(BuildStage.PARTIAL, BuildStage.FRAME)) {
				helper.setBlock(SEAT, facing(ModBlocks.PILOT_SEAT, Direction.NORTH).setValue(BuildStage.PROPERTY, stage));
				use(helper, second, SEAT);
				helper.assertTrue(second.getVehicle() == null, "palier " + stage + " : on ne s'assoit pas");
			}
			helper.setBlock(SEAT, facing(ModBlocks.PILOT_SEAT, Direction.NORTH).setValue(BuildStage.PROPERTY, BuildStage.DAMAGED));
			helper.assertValueEqual(use(helper, second, SEAT), InteractionResult.SUCCESS, "endommagé : il sert encore");
			second.stopRiding();
		} finally {
			ConstructionTests.remove(helper, first);
			ConstructionTests.remove(helper, second);
		}
		helper.succeed();
	}

	/** Siège cassé (ou meulé sous le seuil) sous l'occupant : il est débarqué au tick suivant, la monture disparaît. */
	@GameTest(maxTicks = 30)
	public void worldSeatDismountsWhenBroken(GameTestHelper helper) {
		buildWorldGrid(helper, facing(ModBlocks.PILOT_SEAT, Direction.NORTH));
		Cockpits.place(helper, new BlockPos(3, 2, 5), Direction.NORTH);
		ServerPlayer broken = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(3, 2, 1), uniqueName("broken"));
		ServerPlayer ground = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(4, 2, 6), uniqueName("ground"));
		helper.assertValueEqual(use(helper, broken, SEAT), InteractionResult.SUCCESS, "assis au siège");
		helper.assertValueEqual(use(helper, ground, new BlockPos(3, 2, 5)), InteractionResult.SUCCESS, "assis au poste");
		WorldSeatEntity mountA = (WorldSeatEntity) broken.getVehicle();
		WorldSeatEntity mountB = (WorldSeatEntity) ground.getVehicle();
		helper.setBlock(SEAT, Blocks.AIR);
		helper.setBlock(new BlockPos(3, 2, 5), Cockpits.state(Direction.NORTH).setValue(BuildStage.PROPERTY, BuildStage.PARTIAL));
		helper.startSequence()
			.thenExecuteAfter(3, () -> {
				try {
					helper.assertTrue(broken.getVehicle() == null && ground.getVehicle() == null, "débarqués");
					helper.assertTrue(mountA.isRemoved() && mountB.isRemoved(), "montures retirées");
					helper.assertTrue(broken.getY() >= helper.absolutePos(SEAT).getY() - 1.0e-6, "debout, pas sous le plancher : " + broken.position());
				} finally {
					ConstructionTests.remove(helper, broken);
					ConstructionTests.remove(helper, ground);
				}
			})
			.thenSucceed();
	}

	/**
	 * Assemblage de la grille pendant qu'on est assis : débarqué avant que les blocs quittent le monde (debout dans le vaisseau
	 * qui naît) ; la barre suit le siège à bord, au rechargement du vaisseau et au désassemblage.
	 */
	@GameTest(environment = TopologyTests.NO_GRAVITY, maxTicks = 30)
	public void worldSeatAssemblyDismountsAndKeepsToolbar(GameTestHelper helper) {
		buildWorldGrid(helper, facing(ModBlocks.PILOT_SEAT, Direction.NORTH));
		InteriorLightBlockEntity light = helper.getBlockEntity(LIGHT, InteriorLightBlockEntity.class);
		CockpitBlockEntity cockpit = helper.getBlockEntity(SEAT, CockpitBlockEntity.class);
		ActionList toolbar = list(slot(light, "onoff"), slot(light, "on"));
		cockpit.setToolbar(toolbar);
		cockpit.setActionList(5, list(slot(light, "off")));
		List<ActionList> toolbars = cockpit.toolbars();
		ServerPlayer player = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(3, 2, 1), uniqueName("assembler"));
		helper.assertValueEqual(use(helper, player, SEAT), InteractionResult.SUCCESS, "assis");
		WorldSeatEntity mount = (WorldSeatEntity) player.getVehicle();
		ShipOperationResult result = ShipAssembler.assemble(helper.getLevel(), helper.absolutePos(SEAT));
		helper.assertTrue(result.success(), "assemblage : " + result.message().getString());
		ShipEntity ship = result.ship();
		helper.assertTrue(player.getVehicle() == null, "débarqué à l'assemblage");
		helper.assertTrue(player.getY() > helper.absolutePos(SEAT).getY() - 1.0e-6, "debout sur la dalle : " + player.position());
		BlockPos local = helper.absolutePos(SEAT).subtract(helper.absolutePos(new BlockPos(1, 1, 2)));
		CockpitBlockEntity hosted = TopologyTests.hosted(helper, ship, local, CockpitBlockEntity.class);
		helper.assertValueEqual(hosted.toolbars(), toolbars, "barres à bord");
		ShipEntity reloaded = TopologyTests.read(helper, TopologyTests.save(helper, ship));
		helper.assertValueEqual(TopologyTests.hosted(helper, reloaded, local, CockpitBlockEntity.class).toolbars(), toolbars, "barres relues");
		reloaded.discard();
		helper.startSequence()
			.thenExecuteAfter(2, () -> helper.assertTrue(mount.isRemoved(), "monture retirée"))
			.thenExecute(() -> {
				try {
					ShipOperationResult back = ShipDisassembler.disassemble(ship);
					helper.assertTrue(back.success(), "désassemblage : " + back.message().getString());
					helper.assertValueEqual(helper.getBlockEntity(SEAT, CockpitBlockEntity.class).toolbars(), toolbars, "barres revenues dans le monde");
				} finally {
					ConstructionTests.remove(helper, player);
					if (!ship.isRemoved()) {
						ship.discard();
					}
				}
			})
			.thenSucceed();
	}

	/**
	 * Siège du monde avec un équipement : la gâchette ({@link SeatFirePayload}) tient le bloc équipé tant qu'elle est confirmée,
	 * relâché quand elle cesse ou quand l'occupant se lève.
	 */
	@GameTest(maxTicks = 60)
	public void worldSeatEquipFires(GameTestHelper helper) {
		Map<SEBlockEntity, Probe> probes = new WeakHashMap<>();
		EquipService.registerAdapter(ModBlockEntities.TIMER, blockEntity -> probes.computeIfAbsent(blockEntity, key -> new Probe()));
		buildWorldGrid(helper, facing(ModBlocks.PILOT_SEAT, Direction.NORTH));
		helper.setBlock(LIGHT.south(), ModBlocks.TIMER_BLOCK);
		SEBlockEntity timer = helper.getBlockEntity(LIGHT.south(), SEBlockEntity.class);
		CockpitBlockEntity cockpit = helper.getBlockEntity(SEAT, CockpitBlockEntity.class);
		cockpit.setToolbar(list(slot(timer, EquipService.EQUIP)));
		ServerPlayer gunner = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(3, 2, 1), uniqueName("gunner"));
		RateLimits.forget(gunner);
		helper.assertValueEqual(use(helper, gunner, SEAT), InteractionResult.SUCCESS, "assis");
		WorldSeatEntity mount = (WorldSeatEntity) gunner.getVehicle();
		helper.assertTrue(ToolbarService.onTrigger(gunner, new ToolbarTriggerPayload(mount.getId(), helper.absolutePos(SEAT), 0)).accepted(), "équipé");
		boolean[] firing = {true};
		helper.onEachTick(() -> {
			if (firing[0] && gunner.getVehicle() == mount) {
				helper.assertTrue(EquipService.onSeatFire(gunner, new SeatFirePayload(mount.getId(), true)), "gâchette reçue");
			}
		});
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(probes.containsKey(timer) && probes.get(timer).held, "gâchette tenue"))
			.thenExecute(() -> {
				firing[0] = false;
				helper.assertTrue(EquipService.onSeatFire(gunner, new SeatFirePayload(mount.getId(), false)), "relâchée");
			})
			.thenWaitUntil(() -> helper.assertTrue(!probes.get(timer).held, "bloc relâché"))
			.thenExecute(() -> {
				firing[0] = true;
			})
			.thenWaitUntil(() -> helper.assertTrue(probes.get(timer).held, "tenue de nouveau"))
			.thenExecute(() -> {
				firing[0] = false;
				gunner.stopRiding();
			})
			.thenWaitUntil(() -> helper.assertTrue(!probes.get(timer).held && mount.isRemoved(), "levé : relâché, monture retirée"))
			.thenExecute(() -> ConstructionTests.remove(helper, gunner))
			.thenSucceed();
	}

	/** Bloc équipable de test (adaptateur sur la minuterie). */
	private static final class Probe implements Equippable {
		boolean held;

		@Override
		public void setTriggerHeld(boolean held) {
			this.held = held;
		}
	}

	/** Un joueur déjà assis à un siège du monde change de siège d'un clic ; aucune monture orpheline ne reste. */
	@GameTest(maxTicks = 20)
	public void worldSeatChangeSeat(GameTestHelper helper) {
		buildWorldGrid(helper, facing(ModBlocks.PILOT_SEAT, Direction.NORTH));
		BlockPos other = new BlockPos(4, 2, 3);
		helper.setBlock(other, facing(ModBlocks.PILOT_SEAT, Direction.EAST));
		ServerPlayer player = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(3, 2, 1), uniqueName("mover"));
		try {
			helper.assertValueEqual(use(helper, player, SEAT), InteractionResult.SUCCESS, "premier siège");
			WorldSeatEntity first = (WorldSeatEntity) player.getVehicle();
			helper.assertValueEqual(use(helper, player, other), InteractionResult.SUCCESS, "second siège");
			helper.assertTrue(player.getVehicle() instanceof WorldSeatEntity mount && mount != first && mount.seatPos().equals(helper.absolutePos(other)),
				"monté au second siège");
			helper.assertTrue(player.getEyePosition().distanceTo(expectedEye(helper, other)) < 1.0e-3, "œil au second siège");
			helper.assertTrue(WorldSeats.mountAt(helper.getLevel(), helper.absolutePos(SEAT)) == null
				|| WorldSeats.mountAt(helper.getLevel(), helper.absolutePos(SEAT)).getPassengers().isEmpty(), "premier siège libre");
			player.stopRiding();
		} finally {
			ConstructionTests.remove(helper, player);
		}
		helper.succeed();
	}
}
