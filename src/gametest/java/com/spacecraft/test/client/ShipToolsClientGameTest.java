package com.spacecraft.test.client;

import com.spacecraft.SpaceCraft;
import com.spacecraft.client.logic.BlockConfigScreen;
import com.spacecraft.client.input.ModKeyMappings;
import com.spacecraft.client.logic.ClientBlockScreens;
import com.spacecraft.client.logic.ClientTerminal;
import com.spacecraft.client.logic.ClientToolbar;
import com.spacecraft.client.logic.TerminalScreen;
import com.spacecraft.client.ship.ClientPilotStatus;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.content.blockentity.CargoContainerBlockEntity;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.content.blockentity.ship.CockpitBlockEntity;
import com.spacecraft.grid.construction.ConstructionService;
import com.spacecraft.grid.construction.ConstructionState;
import com.spacecraft.grid.staticgrid.StaticGridManager;
import com.spacecraft.logic.ActionList;
import com.spacecraft.logic.ActionSlot;
import com.spacecraft.logic.ActionTarget;
import com.spacecraft.logic.EquipService;
import com.spacecraft.logic.config.BlockConfigService;
import com.spacecraft.logic.terminal.TerminalEntry;
import com.spacecraft.network.payload.PilotStatusPayload;
import com.spacecraft.network.payload.SeatToolbarPayload;
import com.spacecraft.registry.ModItems;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.ShipSettings;
import com.spacecraft.tools.ShipToolBlockEntity;
import com.spacecraft.tools.ShipToolKind;
import com.spacecraft.tools.ShipToolStatus;
import com.spacecraft.tools.ShipTools;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.BlockDestructionProgress;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.lwjgl.glfw.GLFW;

/**
 * Outils de vaisseau (P9, lot 3 ; captures dans build/run/clientGameTest/screenshots), gravité des vaisseaux coupée :
 * <ul>
 *   <li>un vaisseau (batterie, cargo, foreuse, poste dans l'axe derrière la batterie) lancé à 1,2 m/s (sous le rythme d'un tunnel de
 *       3 × 3 dans la roche et les minerais ; 2 m/s avant la zone de 3 × 3) fore un astéroïde de pierre et de minerais : éclats
 *       de roche, fissure et casse des blocs à la tête ({@code outils_01} ; la fissure arrive au client), puis le tunnel
 *       ouvert ({@code outils_02}) ;</li>
 *   <li>assis au poste : HUD du pilote, « Foreuses : actives » et remplissage du cargo ({@code outils_03}) ;</li>
 *   <li>zone de 3 × 3 (2026-10-28) : le vaisseau repart jusqu'au milieu de l'astéroïde ; chaque tranche dépassée par la tête
 *       est vide sur 3 × 3, coins compris, la roche autour est intacte ; capture depuis l'entrée du tunnel carré, le vaisseau
 *       dedans ({@code outils_09}) ;</li>
 *   <li>gâchette de la barre d'outils (L3.5, lots 2 et 3) : un second vaisseau, ancré, dont la foreuse est équipée depuis
 *       la barre du poste (touche 1) ; clic gauche tenu en visant un mur d'obsidienne : la foreuse fore la pierre devant
 *       elle ({@code outils_07}), l'obsidienne visée reste (en créatif, un clic la casserait) ; relâché, elle s'arrête ;
 *       cargo plein, son état « Arrêté : cargo plein » s'affiche au terminal du poste ({@code outils_08}) ;</li>
 *   <li>une soudeuse du monde construit un squelette devant elle avec les plaques de son cargo, étincelles
 *       ({@code outils_04}), bloc achevé ({@code outils_05}) ; cargo vidé, son écran de configuration affiche le composant
 *       manquant ({@code outils_06}).</li>
 * </ul>
 * Côté serveur, contrôle que la foreuse travaille, que le butin est au cargo et que le squelette est achevé.
 */
public class ShipToolsClientGameTest implements FabricClientGameTest {
	private static final int FLY_Y = -52;
	private static final BlockPos ASTEROID = new BlockPos(14, FLY_Y, 0);
	private static final int ASTEROID_RADIUS = 4;
	private static final BlockPos SHIP = new BlockPos(0, FLY_Y, 0);
	/**
	 * Siège du poste de 6 cases (vers l'est) du vaisseau foreur, relié à la batterie par une armure en x = −1 : dans l'axe du vol
	 * (nez en x = −2, masse arrière en x = −4, y 0 à 1, z = 0), dans la section du tunnel de 3 × 3, centre de masse dans l'axe.
	 * Posé sur le cargo (ancien poste d'une case), son pare-brise et sa verrière (y = 2) butaient sur la roche autour du tunnel ;
	 * à côté de l'axe (z = 1), le centre de masse décalé faisait lacer le vaisseau, qui forait hors du carré. Juste derrière la
	 * batterie, la rangée du poste (jeu nul sous la couronne de roche) accrochait la colonne x = 11 de l'astéroïde avant la fin du
	 * trajet et le vaisseau montait (vitesse verticale 0,21 m/s) : une case plus loin, son nez n'y arrive pas.
	 */
	private static final BlockPos COCKPIT_LOCAL_OFFSET = new BlockPos(-3, 0, 0);
	/** Siège du poste du vaisseau des foreuses équipables : juste derrière la batterie, l'œil à portée du mur d'obsidienne. */
	private static final BlockPos EQUIP_COCKPIT_LOCAL_OFFSET = new BlockPos(-2, 0, 0);
	private static final BlockPos WELDER = new BlockPos(0, -60, 12);
	/** Vaisseau des foreuses équipables (batterie, cargo, foreuse vers l'est, poste derrière la batterie), loin de l'astéroïde. */
	private static final BlockPos EQUIP_SHIP = new BlockPos(0, FLY_Y, -14);
	private static final BlockPos FRAME = WELDER.east(2);
	/** Vitesse du vaisseau foreur (m/s) : sous le rythme d'un tunnel de 3 × 3 (≈ 1,8 m/s dans la pierre, moins dans les minerais). */
	private static final String DRILL_SPEED = "1.2";
	/** Le vaisseau foreur s'arrête quand la face avant de sa foreuse dépasse cette abscisse (milieu de l'astéroïde). */
	private static final double TUNNEL_END = 15.0;

	@Override
	public void runTest(ClientGameTestContext context) {
		if (!ClientTestFilter.enabled(this)) {
			return;
		}
		boolean gravity = ShipSettings.gravityEnabled;
		ShipSettings.gravityEnabled = false;
		try (TestSingleplayerContext world = context.worldBuilder().create()) {
			context.runOnClient(minecraft -> HudVisibility.hide(minecraft, true));
			TestServerContext server = world.getServer();
			world.getConnection().waitForChunksRender();
			server.runCommand("time set noon");
			server.runCommand("weather clear");
			server.runCommand("gamerule advance_time false");
			server.runCommand("gamemode spectator @a");
			buildAsteroid(server);
			buildShip(server);
			context.waitTicks(5);
			server.runCommand("spacecraft ship assemble " + pos(SHIP));
			context.waitTicks(5);
			int shipId = server.computeOnServer(ShipToolsClientGameTest::prepareShip);
			look(server, new Vec3(5.5, FLY_Y + 3.5, 9.0), new Vec3(10.0, FLY_Y + 0.5, 0.5));
			context.waitTicks(5);
			world.getConnection().waitForChunksRender();
			server.runCommand("spacecraft ship velocity " + shipId + " " + DRILL_SPEED + " 0 0");

			drill(context, world, server, shipId);
			hud(context, server, shipId);
			tunnel(context, world, server, shipId);
			equipAndFire(context, world, server);
			weld(context, world, server);
		} finally {
			ShipSettings.gravityEnabled = gravity;
		}
	}

	private static String pos(BlockPos pos) {
		return pos.getX() + " " + pos.getY() + " " + pos.getZ();
	}

	/** Boule de pierre (rayon 4) parsemée de minerais de fer, de cuivre et de nickel, flottant au-dessus du sol. */
	private static void buildAsteroid(TestServerContext server) {
		server.runOnServer(minecraftServer -> {
			ServerLevel level = minecraftServer.overworld();
			RandomSource random = RandomSource.create(9L);
			Block nickel = net.minecraft.core.registries.BuiltInRegistries.BLOCK.getValue(SpaceCraft.id("nickel_ore"));
			for (BlockPos pos : BlockPos.betweenClosed(ASTEROID.offset(-ASTEROID_RADIUS, -ASTEROID_RADIUS, -ASTEROID_RADIUS),
				ASTEROID.offset(ASTEROID_RADIUS, ASTEROID_RADIUS, ASTEROID_RADIUS))) {
				if (Vec3.atCenterOf(pos).distanceTo(Vec3.atCenterOf(ASTEROID)) > ASTEROID_RADIUS + 0.3) {
					continue;
				}
				int roll = random.nextInt(20);
				BlockState state = roll == 0 ? Blocks.IRON_ORE.defaultBlockState() : roll == 1 ? Blocks.COPPER_ORE.defaultBlockState()
					: roll == 2 ? nickel.defaultBlockState() : roll < 6 ? Blocks.ANDESITE.defaultBlockState() : Blocks.STONE.defaultBlockState();
				level.setBlock(pos, state, Block.UPDATE_CLIENTS);
			}
		});
	}

	/** Batterie, cargo, foreuse vers l'est ; armure et poste de pilotage dans l'axe derrière la batterie, tourné vers l'est. */
	private static void buildShip(TestServerContext server) {
		server.runCommand("setblock " + pos(SHIP) + " spacecraft:battery");
		server.runCommand("setblock " + pos(SHIP.east()) + " spacecraft:small_cargo_container");
		server.runCommand("setblock " + pos(SHIP.east(2)) + " spacecraft:ship_drill[facing=east]");
		server.runCommand("setblock " + pos(SHIP.west()) + " spacecraft:light_armor_block");
		server.runCommand("setblock " + pos(SHIP.offset(COCKPIT_LOCAL_OFFSET)) + " spacecraft:cockpit[orientation=east_up]");
	}

	private static ShipEntity ship(MinecraftServer server, int id) {
		ShipEntity ship = ShipManager.get(server.overworld()).byId(id);
		if (ship == null) {
			throw new AssertionError("Vaisseau " + id + " introuvable");
		}
		return ship;
	}

	private static <T extends SEBlockEntity> T first(ShipEntity ship, Class<T> type) {
		for (SEBlockEntity blockEntity : List.copyOf(ship.blockEntityHost().blockEntities())) {
			if (type.isInstance(blockEntity)) {
				return type.cast(blockEntity);
			}
		}
		throw new AssertionError(type.getSimpleName() + " absent du vaisseau " + ship.getId());
	}

	/** Batterie chargée, foreuse en marche continue ; renvoie l'identifiant du vaisseau. */
	private static int prepareShip(MinecraftServer server) {
		ShipEntity ship = ShipManager.get(server.overworld()).nearest(Vec3.atCenterOf(SHIP.east()), 4.0)
			.orElseThrow(() -> new AssertionError("Aucun vaisseau assemblé"));
		BatteryBlockEntity battery = first(ship, BatteryBlockEntity.class);
		battery.setStored(battery.capacity());
		first(ship, ShipToolBlockEntity.class).setContinuous(true);
		return ship.getId();
	}

	/** Place la caméra (spectateur) en {@code eye}, tournée vers {@code target}. */
	private static void look(TestServerContext server, Vec3 eye, Vec3 target) {
		Vec3 d = target.subtract(eye);
		float yaw = (float) (Mth.atan2(-d.x, d.z) * Mth.RAD_TO_DEG);
		float pitch = (float) (-Mth.atan2(d.y, Math.sqrt(d.x * d.x + d.z * d.z)) * Mth.RAD_TO_DEG);
		server.runCommand(String.format(Locale.ROOT, "tp @a %.2f %.2f %.2f %.2f %.2f", eye.x, eye.y - 1.62, eye.z, yaw, pitch));
	}

	private static String describe(MinecraftServer server, int shipId) {
		ShipEntity ship = ship(server, shipId);
		ShipToolBlockEntity drill = first(ship, ShipToolBlockEntity.class);
		CargoContainerBlockEntity cargo = first(ship, CargoContainerBlockEntity.class);
		int items = 0;
		for (int slot = 0; slot < cargo.getContainerSize(); slot++) {
			items += cargo.getItem(slot).getCount();
		}
		return String.format(Locale.ROOT, "foreuse %s, %d objets au cargo, pose %s, vitesse %.2f m/s", drill.status(), items,
			ship.getTransform().position(), ship.getVelocity().length());
	}

	/** Le vaisseau entre dans l'astéroïde : capture dès que la foreuse travaille, puis le tunnel. */
	private static void drill(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server, int shipId) {
		boolean working = false;
		for (int tick = 0; tick < 200 && !working; tick++) {
			context.waitTick();
			working = server.computeOnServer(s -> first(ship(s, shipId), ShipToolBlockEntity.class).status() == ShipToolStatus.WORKING);
		}
		if (!working) {
			throw new AssertionError("La foreuse n'a jamais atteint l'astéroïde : " + server.computeOnServer(s -> describe(s, shipId)));
		}
		// Vue plongeante depuis le nord sur l'entrée du tunnel : éclats de roche à la tête de forage.
		look(server, new Vec3(8.0, FLY_Y + 3.5, -4.5), new Vec3(10.5, FLY_Y + 0.5, 0.5));
		context.waitTicks(14);
		Shots.take(context, "outils_01_foreuse_contact");
		String contact = server.computeOnServer(s -> describe(s, shipId));
		SpaceCraft.LOGGER.info("[ShipToolsTest] contact : {}", contact);
		// Animation de minage : la fissure du bloc que la foreuse entame arrive au client (identifiant négatif des foreuses).
		String cracks = null;
		for (int tick = 0; tick < 20 && cracks == null; tick++) {
			List<BlockDestructionProgress> seen = context.computeOnClient(ClientCracks::negative);
			if (seen.isEmpty()) {
				context.waitTick();
			} else {
				cracks = ClientCracks.describe(seen);
			}
		}
		if (cracks == null) {
			throw new AssertionError("Aucune fissure de foreuse au client pendant le forage : " + contact);
		}
		SpaceCraft.LOGGER.info("[ShipToolsTest] fissures au client : {}", cracks);
		context.waitTicks(36);
		look(server, new Vec3(6.5, FLY_Y + 2.0, 3.5), new Vec3(12.0, FLY_Y, 0.5));
		context.waitTicks(4);
		world.getConnection().waitForChunksRender();
		Shots.take(context, "outils_02_foreuse_tunnel");
		String state = server.computeOnServer(s -> describe(s, shipId));
		SpaceCraft.LOGGER.info("[ShipToolsTest] tunnel : {}", state);
		int loot = server.computeOnServer(s -> {
			CargoContainerBlockEntity cargo = first(ship(s, shipId), CargoContainerBlockEntity.class);
			int items = 0;
			for (int slot = 0; slot < cargo.getContainerSize(); slot++) {
				items += cargo.getItem(slot).getCount();
			}
			return items;
		});
		if (loot < 10) {
			throw new AssertionError("Butin de forage absent du cargo : " + state);
		}
	}

	/** Centre de la face avant de la foreuse du vaisseau, repère monde. */
	private static Vec3 drillFront(MinecraftServer server, int shipId) {
		ShipEntity ship = ship(server, shipId);
		ShipToolBlockEntity drill = first(ship, ShipToolBlockEntity.class);
		return ship.getTransform().toWorld(Vec3.atCenterOf(drill.gridPos()).add(0.5, 0.0, 0.0));
	}

	/**
	 * Tunnel de 3 × 3 : chaque tranche de l'astéroïde dont le centre est derrière la face avant de la foreuse est vide sur 3 × 3
	 * autour de l'axe du vol (y = {@link #FLY_Y}, z = 0), coins compris ; la couronne autour (deux blocs de l'axe), là où il y
	 * avait de la roche, est intacte. Renvoie un résumé, ou lève une erreur.
	 */
	private static String checkTunnel(MinecraftServer server, int shipId) {
		ServerLevel level = server.overworld();
		Vec3 front = drillFront(server, shipId);
		int slices = 0;
		int ring = 0;
		for (int x = ASTEROID.getX() - ASTEROID_RADIUS; x + 0.5 < front.x; x++) {
			boolean rock = false;
			for (int dy = -2; dy <= 2; dy++) {
				for (int dz = -2; dz <= 2; dz++) {
					BlockPos pos = new BlockPos(x, FLY_Y + dy, dz);
					boolean wasRock = Vec3.atCenterOf(pos).distanceTo(Vec3.atCenterOf(ASTEROID)) <= ASTEROID_RADIUS + 0.3;
					rock |= wasRock;
					boolean inside = Math.abs(dy) <= 1 && Math.abs(dz) <= 1;
					if (inside && !level.getBlockState(pos).isAir()) {
						throw new AssertionError("Tunnel troué en " + pos.toShortString() + " (" + level.getBlockState(pos) + "), face avant à x = " + front.x);
					}
					if (!inside && wasRock) {
						ring++;
						if (level.getBlockState(pos).isAir()) {
							throw new AssertionError("Roche forée hors du carré de 3 × 3 en " + pos.toShortString());
						}
					}
				}
			}
			if (rock) {
				slices++;
			}
		}
		if (slices < 4) {
			throw new AssertionError("Tunnel trop court : " + slices + " tranches, face avant à x = " + front.x);
		}
		return String.format(Locale.ROOT, "%d tranches de 3 × 3 vides, %d blocs de couronne intacts, face avant à x = %.2f", slices, ring, front.x);
	}

	/**
	 * Le vaisseau repart (1,2 m/s) jusqu'à ce que sa foreuse atteigne le milieu de l'astéroïde, s'arrête, la foreuse finit sa
	 * zone ; contrôle du tunnel de 3 × 3 côté serveur, puis capture depuis l'entrée du tunnel, le vaisseau dedans.
	 */
	private static void tunnel(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server, int shipId) {
		server.runCommand("spacecraft ship velocity " + shipId + " " + DRILL_SPEED + " 0 0");
		double front = Double.NaN;
		for (int tick = 0; tick < 300; tick++) {
			context.waitTick();
			front = server.computeOnServer(s -> drillFront(s, shipId).x);
			if (front >= TUNNEL_END) {
				break;
			}
		}
		server.runCommand("spacecraft ship velocity " + shipId + " 0 0 0");
		if (!(front >= TUNNEL_END)) {
			throw new AssertionError("Le vaisseau n'a pas atteint le milieu de l'astéroïde : " + server.computeOnServer(s -> describe(s, shipId)));
		}
		// La foreuse finit les deux tranches de sa zone (≈ 25 ticks).
		context.waitTicks(40);
		String tunnel = server.computeOnServer(s -> checkTunnel(s, shipId));
		SpaceCraft.LOGGER.info("[ShipToolsTest] tunnel de 3 × 3 : {} ; {}", tunnel, server.computeOnServer(s -> describe(s, shipId)));
		look(server, new Vec3(5.0, FLY_Y + 2.2, -1.6), new Vec3(13.0, FLY_Y + 0.3, 0.5));
		context.waitTicks(5);
		world.getConnection().waitForChunksRender();
		Shots.take(context, "outils_09_tunnel_3x3");
	}

	/** Assis au poste : la ligne « Foreuses : actives » et le cargo s'affichent dans le HUD du pilote. */
	private static void hud(ClientGameTestContext context, TestServerContext server, int shipId) {
		server.runCommand("gamemode creative @a");
		context.waitTicks(2);
		String seated = server.computeOnServer(s -> {
			ShipEntity ship = ship(s, shipId);
			ServerPlayer player = s.getPlayerList().getPlayers().getFirst();
			InteractionResult result = ship.trySeat(player, ship.seats().firstCockpit());
			return result + " passager=" + (player.getVehicle() == ship);
		});
		SpaceCraft.LOGGER.info("[ShipToolsTest] au poste : {}", seated);
		context.runOnClient(minecraft -> HudVisibility.hide(minecraft, false));
		context.waitFor(minecraft -> {
			PilotStatusPayload status = ClientPilotStatus.forShip(shipId);
			if (status == null) {
				return false;
			}
			ShipTools.Summary tools = new ShipTools.Summary(status.tools(), status.cargoFill());
			return tools.present(ShipToolKind.DRILL) && tools.active(ShipToolKind.DRILL) && tools.cargoFill() > 0.0F;
		}, 200);
		context.runOnClient(minecraft -> minecraft.gui.hud.getChat().clearMessages(false));
		context.waitTicks(10);
		Shots.take(context, "outils_03_hud_pilote");
		server.runOnServer(s -> {
			ServerPlayer player = s.getPlayerList().getPlayers().getFirst();
			player.stopRiding();
		});
		server.runCommand("spacecraft ship velocity " + shipId + " 0 0 0");
		context.runOnClient(minecraft -> HudVisibility.hide(minecraft, true));
		server.runCommand("gamemode spectator @a");
		context.waitTicks(5);
	}

	/**
	 * Barre du poste → équiper les foreuses → clic gauche tenu → forage ; relâché → arrêt. Le pilote (créatif) vise un mur
	 * d'obsidienne au niveau du poste : avec l'équipement, le clic gauche est la gâchette et ne casse rien.
	 */
	private static void equipAndFire(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		BlockPos drillPos = EQUIP_SHIP.east(2);
		BlockPos cockpitPos = EQUIP_SHIP.offset(EQUIP_COCKPIT_LOCAL_OFFSET);
		List<BlockPos> stone = List.of(drillPos.east(), drillPos.east(2));
		// Mur au-dessus de la foreuse, hors de sa zone (devant sa face avant), à la hauteur de l'œil du pilote (y = 1) et à
		// portée de son bras : le poste de 6 cases est derrière la batterie, le pilote vise par-dessus le cargo.
		List<BlockPos> wall = List.of(drillPos.above(), drillPos.above(2));
		server.runCommand("setblock " + pos(EQUIP_SHIP) + " spacecraft:battery");
		server.runCommand("setblock " + pos(EQUIP_SHIP.east()) + " spacecraft:small_cargo_container");
		server.runCommand("setblock " + pos(drillPos) + " spacecraft:ship_drill[facing=east]");
		server.runCommand("setblock " + pos(cockpitPos) + " spacecraft:cockpit[orientation=east_up]");
		context.waitTicks(3);
		server.runCommand("spacecraft ship assemble " + pos(EQUIP_SHIP));
		context.waitTicks(5);
		stone.forEach(block -> server.runCommand("setblock " + pos(block) + " minecraft:stone"));
		wall.forEach(block -> server.runCommand("setblock " + pos(block) + " minecraft:obsidian"));
		server.runCommand("gamemode creative @a");
		context.waitTicks(2);
		int shipId = server.computeOnServer(s -> {
			ShipEntity ship = ShipManager.get(s.overworld()).nearest(Vec3.atCenterOf(EQUIP_SHIP.east()), 4.0)
				.orElseThrow(() -> new AssertionError("Vaisseau des foreuses équipables non assemblé"));
			ship.setAnchored(true);
			BatteryBlockEntity battery = first(ship, BatteryBlockEntity.class);
			battery.setStored(battery.capacity());
			ShipToolBlockEntity drill = first(ship, ShipToolBlockEntity.class);
			drill.setContinuous(false);
			drill.addGroup("Foreuses");
			CockpitBlockEntity cockpit = first(ship, CockpitBlockEntity.class);
			cockpit.setToolbar(ActionList.EMPTY.with(0, Optional.of(new ActionSlot(new ActionTarget.GroupRef("Foreuses"), EquipService.EQUIP))));
			InteractionResult seated = ship.trySeat(s.getPlayerList().getPlayers().getFirst(), cockpit.gridPos());
			if (seated != InteractionResult.SUCCESS) {
				throw new AssertionError("Pilote non assis au poste des foreuses : " + seated);
			}
			return ship.getId();
		});
		context.runOnClient(minecraft -> HudVisibility.hide(minecraft, false));
		context.waitFor(minecraft -> ClientToolbar.active(), 100);
		context.waitTicks(5);
		world.getConnection().waitForChunksRender();
		// Capture lisible : ni messages de changement de mode, ni « Appuyez sur Maj gauche pour descendre ».
		context.runOnClient(minecraft -> {
			minecraft.gui.hud.getChat().clearMessages(false);
			minecraft.gui.hud.setOverlayMessage(Component.empty(), false);
		});
		// Touche 1 : l'emplacement « Équiper [Foreuses] » équipe le poste (cadre ambre au HUD).
		context.getInput().pressKey(options -> options.keyHotbarSlots[0]);
		context.waitFor(minecraft -> {
			SeatToolbarPayload toolbar = ClientToolbar.toolbar();
			return toolbar != null && toolbar.equipped() == 0;
		}, 100);
		BlockPos aimed = context.computeOnClient(minecraft -> minecraft.hitResult instanceof BlockHitResult hit
			&& hit.getType() == HitResult.Type.BLOCK ? hit.getBlockPos() : null);
		if (aimed == null || !wall.contains(aimed)) {
			throw new AssertionError("Le pilote ne vise pas le mur d'obsidienne : " + aimed);
		}
		boolean idleBefore = server.computeOnServer(s -> !first(ship(s, shipId), ShipToolBlockEntity.class).isActive()
			&& stone.stream().noneMatch(block -> s.overworld().getBlockState(block).isAir()));
		if (!idleBefore) {
			throw new AssertionError("Foreuse active ou pierre forée avant le tir");
		}

		// Clic gauche tenu : gâchette (FLAG_FIRE) vers la foreuse équipée.
		context.getInput().holdMouse(GLFW.GLFW_MOUSE_BUTTON_LEFT);
		boolean working = false;
		for (int tick = 0; tick < 100 && !working; tick++) {
			context.waitTick();
			working = server.computeOnServer(s -> {
				ShipToolBlockEntity drill = first(ship(s, shipId), ShipToolBlockEntity.class);
				return drill.triggerHeld() && drill.status() == ShipToolStatus.WORKING;
			});
		}
		if (!working) {
			context.getInput().releaseMouse(GLFW.GLFW_MOUSE_BUTTON_LEFT);
			throw new AssertionError("Clic gauche tenu : la foreuse équipée ne travaille pas (" + server.computeOnServer(s -> describe(s, shipId)) + ")");
		}
		context.waitTicks(2);
		Shots.take(context, "outils_07_foreuse_equipee");
		boolean mined = false;
		for (int tick = 0; tick < 100 && !mined; tick++) {
			context.waitTick();
			mined = server.computeOnServer(s -> stone.stream().allMatch(block -> s.overworld().getBlockState(block).isAir()));
		}
		boolean wallKept = server.computeOnServer(s -> wall.stream().allMatch(block -> s.overworld().getBlockState(block).is(Blocks.OBSIDIAN)));
		String fired = server.computeOnServer(s -> describe(s, shipId));
		SpaceCraft.LOGGER.info("[ShipToolsTest] foreuse équipée, clic tenu : {} ; pierre forée {}, obsidienne visée intacte {}", fired, mined, wallKept);
		context.getInput().releaseMouse(GLFW.GLFW_MOUSE_BUTTON_LEFT);
		if (!mined || !wallKept) {
			throw new AssertionError("Clic gauche tenu : pierre forée " + mined + ", obsidienne visée intacte " + wallKept);
		}

		// Relâché : la gâchette retombe, la foreuse s'arrête ; la pierre remise devant elle reste.
		context.waitTicks(5);
		boolean stopped = server.computeOnServer(s -> {
			ShipToolBlockEntity drill = first(ship(s, shipId), ShipToolBlockEntity.class);
			return !drill.isActive() && drill.status() == ShipToolStatus.IDLE && drill.demand() == 0.0;
		});
		stone.forEach(block -> server.runCommand("setblock " + pos(block) + " minecraft:stone"));
		context.waitTicks(20);
		boolean kept = server.computeOnServer(s -> stone.stream().allMatch(block -> s.overworld().getBlockState(block).is(Blocks.STONE)));
		if (!stopped || !kept) {
			throw new AssertionError("Clic relâché : foreuse arrêtée " + stopped + ", pierre intacte " + kept);
		}
		terminalShowsToolState(context, server, shipId);
		server.runOnServer(s -> s.getPlayerList().getPlayers().getFirst().stopRiding());
		context.runOnClient(minecraft -> HudVisibility.hide(minecraft, true));
		server.runCommand("gamemode spectator @a");
		context.waitTicks(5);
	}

	/**
	 * Terminal du poste (K) : cargo rempli de terre, foreuse en marche continue devant la pierre : la ligne de la foreuse
	 * porte l'état « Arrêté : cargo plein » (alerte) ; filtre « Drill », choix de la ligne, capture du détail. Remet ensuite
	 * la foreuse à l'arrêt et vide le cargo.
	 */
	private static void terminalShowsToolState(ClientGameTestContext context, TestServerContext server, int shipId) {
		server.runOnServer(s -> {
			ShipEntity ship = ship(s, shipId);
			CargoContainerBlockEntity cargo = first(ship, CargoContainerBlockEntity.class);
			for (int slot = 0; slot < cargo.getContainerSize(); slot++) {
				cargo.setItem(slot, new ItemStack(Items.DIRT, 64));
			}
			first(ship, ShipToolBlockEntity.class).setContinuous(true);
		});
		boolean full = false;
		for (int tick = 0; tick < 100 && !full; tick++) {
			context.waitTick();
			full = server.computeOnServer(s -> first(ship(s, shipId), ShipToolBlockEntity.class).status() == ShipToolStatus.CARGO_FULL);
		}
		if (!full) {
			throw new AssertionError("Cargo plein : état de la foreuse " + server.computeOnServer(s -> describe(s, shipId)));
		}
		context.getInput().pressKey(ModKeyMappings.TERMINAL);
		context.waitForScreen(TerminalScreen.class);
		int containerId = context.computeOnClient(minecraft -> minecraft.player.containerMenu.containerId);
		context.waitFor(minecraft -> ClientTerminal.view(containerId).entries().stream().anyMatch(entry -> entry.has(TerminalEntry.EQUIPPABLE)
			&& entry.status().key().equals(ShipToolStatus.CARGO_FULL.translationKey()) && entry.status().bad()), 100);
		int[] origin = context.computeOnClient(minecraft -> new int[] {
			(minecraft.getWindow().getGuiScaledWidth() - 400) / 2, (minecraft.getWindow().getGuiScaledHeight() - 226) / 2});
		// Filtre « Drill », puis la première ligne : la foreuse.
		click(context, origin[0] + 30, origin[1] + 38);
		context.getInput().typeChars("Drill");
		context.waitTicks(2);
		click(context, origin[0] + 40, origin[1] + 49 + 5);
		context.waitTicks(3);
		Shots.take(context, "outils_08_terminal_foreuse");
		context.runOnClient(minecraft -> minecraft.player.closeContainer());
		context.waitTicks(3);
		server.runOnServer(s -> {
			ShipEntity ship = ship(s, shipId);
			first(ship, CargoContainerBlockEntity.class).clearContent();
			first(ship, ShipToolBlockEntity.class).setContinuous(false);
		});
	}

	/** Clic gauche au point de l'interface (coordonnées mises à l'échelle). */
	private static void click(ClientGameTestContext context, double guiX, double guiY) {
		double[] window = context.computeOnClient(minecraft -> new double[] {
			guiX * minecraft.getWindow().getScreenWidth() / minecraft.getWindow().getGuiScaledWidth(),
			guiY * minecraft.getWindow().getScreenHeight() / minecraft.getWindow().getGuiScaledHeight()});
		context.getInput().setCursorPos(window[0], window[1]);
		context.waitTick();
		context.getInput().pressMouse(GLFW.GLFW_MOUSE_BUTTON_LEFT);
		context.waitTicks(2);
	}

	/** Soudeuse du monde devant un squelette d'armure : étincelles, puis bloc achevé avec la plaque du cargo. */
	private static void weld(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		server.runCommand("setblock " + pos(WELDER.west()) + " spacecraft:small_cargo_container");
		server.runCommand("setblock " + pos(WELDER.west().above()) + " spacecraft:battery");
		server.runCommand("setblock " + pos(WELDER) + " spacecraft:ship_welder[facing=east]");
		server.runCommand("setblock " + pos(FRAME) + " spacecraft:light_armor_block");
		context.waitTicks(3);
		server.runOnServer(s -> {
			ServerLevel level = s.overworld();
			ConstructionService.set(StaticGridManager.get(level).contextAt(FRAME), FRAME, new ConstructionState(1, 1.0F));
			BatteryBlockEntity battery = TestBatteries.at(level, WELDER.west().above());
			battery.setStored(battery.capacity());
			if (level.getBlockEntity(WELDER.west()) instanceof CargoContainerBlockEntity cargo) {
				cargo.setItem(0, new ItemStack(ModItems.STEEL_PLATE, 4));
			}
			if (level.getBlockEntity(WELDER) instanceof ShipToolBlockEntity welder) {
				welder.setContinuous(true);
			}
		});
		look(server, new Vec3(WELDER.getX() + 1.5, WELDER.getY() + 2.2, WELDER.getZ() + 3.2), Vec3.atCenterOf(FRAME).add(-0.9, 0.0, 0.0));
		context.waitTicks(3);
		world.getConnection().waitForChunksRender();
		boolean welding = false;
		for (int tick = 0; tick < 120 && !welding; tick++) {
			context.waitTick();
			welding = server.computeOnServer(s -> {
				ConstructionState state = ConstructionService.read(StaticGridManager.get(s.overworld()).contextAt(FRAME), FRAME);
				return state != null && state.integrity() > 70.0F;
			});
		}
		if (!welding) {
			throw new AssertionError("La soudeuse n'a pas soudé le squelette");
		}
		Shots.take(context, "outils_04_soudure");
		boolean done = false;
		for (int tick = 0; tick < 200 && !done; tick++) {
			context.waitTick();
			done = server.computeOnServer(s -> com.spacecraft.grid.construction.BuildStage.isComplete(s.overworld().getBlockState(FRAME)));
		}
		if (!done) {
			throw new AssertionError("Squelette non achevé par la soudeuse");
		}
		context.waitTicks(3);
		Shots.take(context, "outils_05_soudure_achevee");

		// Nouveau squelette, cargo vidé : l'écran de configuration de la soudeuse affiche « Manque : … ».
		server.runOnServer(s -> {
			if (s.overworld().getBlockEntity(WELDER.west()) instanceof CargoContainerBlockEntity cargo) {
				cargo.clearContent();
			}
		});
		server.runCommand("setblock " + pos(FRAME) + " air");
		server.runCommand("setblock " + pos(FRAME) + " spacecraft:light_armor_block");
		context.waitTicks(3);
		server.runOnServer(s -> ConstructionService.set(StaticGridManager.get(s.overworld()).contextAt(FRAME), FRAME, new ConstructionState(1, 1.0F)));
		boolean missing = false;
		for (int tick = 0; tick < 200 && !missing; tick++) {
			context.waitTick();
			missing = server.computeOnServer(s -> s.overworld().getBlockEntity(WELDER) instanceof ShipToolBlockEntity welder
				&& welder.status() == ShipToolStatus.MISSING);
		}
		if (!missing) {
			throw new AssertionError("La soudeuse sans plaque n'affiche pas de composant manquant");
		}
		server.runCommand("gamemode creative @a");
		context.waitTicks(2);
		boolean opened = server.computeOnServer(s -> BlockConfigService.open(s.getPlayerList().getPlayers().getFirst(),
			StaticGridManager.get(s.overworld()).contextAt(WELDER), WELDER));
		if (!opened) {
			throw new AssertionError("Écran de configuration de la soudeuse non ouvert");
		}
		context.runOnClient(minecraft -> HudVisibility.hide(minecraft, false));
		context.waitForScreen(BlockConfigScreen.class);
		int containerId = context.computeOnClient(minecraft -> minecraft.player.containerMenu.containerId);
		context.waitFor(minecraft -> {
			CompoundTag state = ClientBlockScreens.state(containerId);
			return state != null && state.getCompoundOrEmpty(BlockConfigService.CUSTOM).getStringOr(BlockConfigService.STATUS, "")
				.equals(ShipToolStatus.MISSING.translationKey());
		}, 100);
		context.waitTicks(3);
		Shots.take(context, "outils_06_ecran_soudeuse");
		context.runOnClient(minecraft -> minecraft.player.closeContainer());
		context.waitTicks(3);
	}
}
