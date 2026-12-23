package com.spacecraft.test.client;

import com.spacecraft.SpaceCraft;
import com.spacecraft.client.combat.ClientTurrets;
import com.spacecraft.client.combat.TracerRenderer;
import com.spacecraft.client.logic.BlockConfigScreen;
import com.spacecraft.client.logic.ClientBlockScreens;
import com.spacecraft.client.logic.ClientToolbar;
import com.spacecraft.client.ship.ClientShipState;
import com.spacecraft.client.ship.ShipBreakController;
import com.spacecraft.combat.MissileEntity;
import com.spacecraft.combat.TurretAim;
import com.spacecraft.combat.TurretBlockEntity;
import com.spacecraft.combat.VanillaBlockDamage;
import com.spacecraft.combat.WeaponBlockEntity;
import com.spacecraft.combat.WeaponStatus;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.content.blockentity.CargoContainerBlockEntity;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.content.blockentity.ship.CockpitBlockEntity;
import com.spacecraft.grid.staticgrid.StaticGridManager;
import com.spacecraft.logic.ActionList;
import com.spacecraft.logic.ActionSlot;
import com.spacecraft.logic.ActionTarget;
import com.spacecraft.logic.EquipService;
import com.spacecraft.logic.config.BlockConfigService;
import com.spacecraft.network.payload.SeatToolbarPayload;
import com.spacecraft.network.payload.TurretStatePayload;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.ModItems;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.ShipSettings;
import com.spacecraft.ship.math.ShipTransform;
import com.spacecraft.ship.storage.ShipBlockStorage;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;
import org.lwjgl.glfw.GLFW;

/**
 * Armes (P9, lot 4 ; captures dans build/run/clientGameTest/screenshots), partie solo (mode automatique : armes actives),
 * gravité des vaisseaux coupée :
 * <ul>
 *   <li>gatling d'un vaisseau lancé à 50 m/s, équipée depuis la barre du poste (touche 1) et tenue au clic gauche par le pilote :
 *       traceurs, HUD « Armes » ({@code armes_01}) ; à chaque image mesurée, la tête du traceur le plus récent est sur l'axe du
 *       canon dessiné (écart &lt; 0,3 bloc), comme le veut le placement de la bouche sur la pose de rendu ;</li>
 *   <li>gatling du monde contre un mur d'armures : étincelles et blocs abîmés ({@code armes_02}) ;</li>
 *   <li>missile en vol vers un vaisseau, traînée de fumée ({@code armes_03}), puis l'explosion et la coque entamée
 *       ({@code armes_04}) ;</li>
 *   <li>tourelle du monde qui pivote vers un monstre (invulnérable, pour qu'elle continue de tirer) : orientation de la tête
 *       côté client à moins de 2° de la direction de la cible ({@code armes_05}) ;</li>
 *   <li>portée de la tourelle réglée dans son écran (2026-10-22) : « 1000 » tapé au clavier dans la case de la portée puis
 *       Entrée (1 000 m retenus par le serveur, {@code armes_05b_portee_tourelle}), puis le bouton « − » (990 m) ;</li>
 *   <li>dégâts des armes sur tous les blocs : deux gatlings du monde tirent six balles chacune, l'une sur un mur de pierre, l'autre
 *       sur une colonne de pierre d'un vaisseau : fissures vanilla sur le mur et fissures de bord sur le vaisseau, vues par le
 *       client ({@code armes_06_fissures_pierre}).</li>
 * </ul>
 */
public class WeaponsClientGameTest implements FabricClientGameTest {
	private static final int Y = -52;
	private static final BlockPos SHIP = new BlockPos(0, Y, 0);
	private static final BlockPos WALL_GUN = new BlockPos(0, -58, 24);
	private static final BlockPos LAUNCHER = new BlockPos(0, -56, 40);
	private static final BlockPos TURRET = new BlockPos(0, -59, 60);
	private static final BlockPos STONE_GUN = new BlockPos(0, -58, 84);

	@Override
	public void runTest(ClientGameTestContext context) {
		if (!ClientTestFilter.enabled(this)) {
			return;
		}
		boolean gravity = ShipSettings.gravityEnabled;
		ShipSettings.gravityEnabled = false;
		try (TestSingleplayerContext world = context.worldBuilder().create()) {
			TestServerContext server = world.getServer();
			world.getConnection().waitForChunksRender();
			server.runCommand("time set noon");
			server.runCommand("weather clear");
			server.runCommand("gamerule advance_time false");
			server.runCommand("gamemode creative @a");
			gatlingInFlight(context, world, server);
			impact(context, world, server);
			missile(context, world, server);
			turret(context, world, server);
			turretRangeScreen(context, server);
			stoneCracks(context, world, server);
		} finally {
			ShipSettings.gravityEnabled = gravity;
		}
	}

	private static String pos(BlockPos pos) {
		return pos.getX() + " " + pos.getY() + " " + pos.getZ();
	}

	private static void look(TestServerContext server, Vec3 eye, Vec3 target) {
		Vec3 d = target.subtract(eye);
		float yaw = (float) (Mth.atan2(-d.x, d.z) * Mth.RAD_TO_DEG);
		float pitch = (float) (-Mth.atan2(d.y, Math.sqrt(d.x * d.x + d.z * d.z)) * Mth.RAD_TO_DEG);
		server.runCommand(String.format(Locale.ROOT, "tp @a %.2f %.2f %.2f %.2f %.2f", eye.x, eye.y - 1.62, eye.z, yaw, pitch));
	}

	private static <T extends SEBlockEntity> T first(ShipEntity ship, Class<T> type) {
		for (SEBlockEntity blockEntity : List.copyOf(ship.blockEntityHost().blockEntities())) {
			if (type.isInstance(blockEntity)) {
				return type.cast(blockEntity);
			}
		}
		throw new AssertionError(type.getSimpleName() + " absent du vaisseau " + ship.getId());
	}

	private static ShipEntity ship(MinecraftServer server, int id) {
		ShipEntity ship = ShipManager.get(server.overworld()).byId(id);
		if (ship == null) {
			throw new AssertionError("Vaisseau " + id + " introuvable");
		}
		return ship;
	}

	private static void clearMessages(ClientGameTestContext context) {
		context.runOnClient(minecraft -> {
			minecraft.gui.hud.getChat().clearMessages(false);
			minecraft.gui.hud.setOverlayMessage(Component.empty(), false);
		});
	}

	// --- Gatling d'un vaisseau à 50 m/s ---------------------------------------------------------------------------------

	private static void gatlingInFlight(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		server.runCommand("setblock " + pos(SHIP) + " spacecraft:small_cargo_container");
		// Gatlings tournées vers le sud, le vaisseau file vers l'est : le pilote, qui regarde au sud-est, voit les traceurs de
		// côté (dans l'axe de la vue, ils ne seraient que des points).
		server.runCommand("setblock " + pos(SHIP.east()) + " spacecraft:gatling_gun[facing=south]");
		server.runCommand("setblock " + pos(SHIP.south()) + " spacecraft:gatling_gun[facing=south]");
		server.runCommand("setblock " + pos(SHIP.above()) + " spacecraft:cockpit[orientation=east_up]");
		server.runCommand("setblock " + pos(SHIP.west()) + " spacecraft:light_armor_block");
		context.waitTicks(3);
		server.runCommand("spacecraft ship assemble " + pos(SHIP));
		context.waitTicks(5);
		int shipId = server.computeOnServer(s -> {
			ShipEntity ship = ShipManager.get(s.overworld()).nearest(Vec3.atCenterOf(SHIP), 4.0)
				.orElseThrow(() -> new AssertionError("Vaisseau des gatlings non assemblé"));
			first(ship, CargoContainerBlockEntity.class).setItem(0, new ItemStack(ModItems.GATLING_AMMO, 16));
			for (SEBlockEntity blockEntity : List.copyOf(ship.blockEntityHost().blockEntities())) {
				if (blockEntity instanceof WeaponBlockEntity gun) {
					gun.addGroup("Gatlings");
				}
			}
			CockpitBlockEntity cockpit = first(ship, CockpitBlockEntity.class);
			cockpit.setToolbar(ActionList.EMPTY.with(0, Optional.of(new ActionSlot(new ActionTarget.GroupRef("Gatlings"), EquipService.EQUIP))));
			InteractionResult seated = ship.trySeat(s.getPlayerList().getPlayers().getFirst(), cockpit.gridPos());
			if (seated != InteractionResult.SUCCESS) {
				throw new AssertionError("Pilote non assis : " + seated);
			}
			return ship.getId();
		});
		context.runOnClient(minecraft -> HudVisibility.hide(minecraft, false));
		context.waitFor(minecraft -> ClientToolbar.active(), 100);
		context.waitTicks(15);
		server.runCommand("spacecraft ship velocity " + shipId + " 50 0 0");
		context.waitTicks(10);
		clearMessages(context);
		context.getInput().pressKey(options -> options.keyHotbarSlots[0]);
		context.waitFor(minecraft -> {
			SeatToolbarPayload toolbar = ClientToolbar.toolbar();
			return toolbar != null && toolbar.equipped() == 0;
		}, 100);
		// Le pilote tourne la tête vers le sud-est : les traceurs filent sur la droite de la vue.
		context.getInput().lookAt(-40.0F, 12.0F);
		context.getInput().holdMouse(GLFW.GLFW_MOUSE_BUTTON_LEFT);
		context.waitFor(minecraft -> TracerRenderer.count() > 4, 100);
		// Alignement : à chaque tick mesuré, la tête du traceur le plus récent sur l'axe du canon dessiné (pose de rendu).
		double worst = 0.0;
		for (int i = 0; i < 8; i++) {
			context.waitTick();
			// Mesure prise à l'image même (tête dessinée et pose de rendu du vaisseau de cette image).
			double error = context.computeOnClient(minecraft -> {
				ShipEntity ship = ShipManager.get(minecraft.level).byId(shipId);
				TracerRenderer.FrameSample sample = TracerRenderer.lastSample();
				if (ship == null || sample == null || sample.shipId() != shipId) {
					return -1.0;
				}
				ShipTransform pose = sample.pose();
				// Mouvement du traceur vu du vaisseau : vitesse du tir moins celle du vaisseau (la dispersion comprise).
				Vec3 shipVelocity = new Vec3(ship.getVelocity().x(), ship.getVelocity().y(), ship.getVelocity().z());
				Vec3 dir = sample.velocity().subtract(shipVelocity).normalize();
				double best = Double.MAX_VALUE;
				Vec3 head = sample.head();
				// Les deux gatlings : la plus proche des deux axes.
				for (BlockPos local : gunPositions(ship)) {
					Vec3 muzzle = pose.toWorld(Vec3.atCenterOf(local).add(0.0, 0.0, 0.6));
					best = Math.min(best, TracerRenderer.distanceToLine(head, muzzle, dir));
				}
				return best;
			});
			if (error >= 0.0) {
				worst = Math.max(worst, error);
			}
		}
		double speed = server.computeOnServer(s -> ship(s, shipId).getVelocity().length());
		SpaceCraft.LOGGER.info("[WeaponsTest] gatling à {} m/s : écart maximal traceur ↔ axe du canon {} bloc, {} traceurs", String.format(Locale.ROOT, "%.1f", speed),
			String.format(Locale.ROOT, "%.3f", worst), context.computeOnClient(minecraft -> TracerRenderer.count()));
		if (worst > 0.3) {
			context.getInput().releaseMouse(GLFW.GLFW_MOUSE_BUTTON_LEFT);
			throw new AssertionError("Traceurs décalés de la bouche à 50 m/s : " + worst);
		}
		// Vue du pilote (le poste regarde vers l'est, les gatlings tirent au sud) : HUD « Armes : tir ».
		Shots.takeFromFrame(context, "armes_01_gatling_vol_pilote");
		context.getInput().releaseMouse(GLFW.GLFW_MOUSE_BUTTON_LEFT);
		long shots = server.computeOnServer(s -> first(ship(s, shipId), WeaponBlockEntity.class).shotsFired());
		if (shots < 3) {
			throw new AssertionError("La gatling équipée n'a pas tiré : " + shots);
		}
		// Vue extérieure : le pilote descend, les gatlings passent en tir continu, la caméra attend le vaisseau à 50 m/s sur sa route.
		double[] start = server.computeOnServer(s -> {
			ShipEntity ship = ship(s, shipId);
			s.getPlayerList().getPlayers().getFirst().stopRiding();
			for (SEBlockEntity blockEntity : List.copyOf(ship.blockEntityHost().blockEntities())) {
				if (blockEntity instanceof WeaponBlockEntity gun) {
					gun.setContinuous(true);
				}
			}
			return new double[] {ship.getX(), ship.getY(), ship.getZ()};
		});
		context.runOnClient(minecraft -> HudVisibility.hide(minecraft, true));
		server.runCommand("gamemode spectator @a");
		double cameraX = start[0] + 40.0;
		look(server, new Vec3(cameraX, start[1] + 4.0, start[2] - 10.0), new Vec3(cameraX - 3.0, start[1], start[2] + 5.0));
		boolean passing = false;
		for (int tick = 0; tick < 60 && !passing; tick++) {
			context.waitTick();
			passing = server.computeOnServer(s -> ship(s, shipId).getX()) >= cameraX - 9.0;
		}
		if (!passing) {
			throw new AssertionError("Le vaisseau n'est pas passé devant la caméra");
		}
		waitForImpactOrFlight(context);
		Shots.takeFromFrame(context, "armes_01b_gatling_vol_exterieur");
		server.runCommand("spacecraft ship velocity " + shipId + " 0 0 0");
		server.runOnServer(s -> ship(s, shipId).discard());
		context.waitTicks(5);
	}

	/** Attend une image où le traceur le plus récent a parcouru au moins 3 m (traînée bien visible). */
	private static void waitForImpactOrFlight(ClientGameTestContext context) {
		context.waitFor(minecraft -> {
			double now = minecraft.level.getGameTime() + minecraft.getDeltaTracker().getGameTimeDeltaPartialTick(true);
			Vec3[] tracer = TracerRenderer.newest(now);
			return tracer != null && tracer[2].x >= 3.0 && TracerRenderer.lastQuads() > 0;
		}, 60);
	}

	/** Positions locales des gatlings du vaisseau (stockage du client). */
	private static List<BlockPos> gunPositions(ShipEntity ship) {
		ShipBlockStorage storage = ship.getStorage();
		var bounds = storage.bounds();
		List<BlockPos> guns = new java.util.ArrayList<>();
		if (bounds != null) {
			for (BlockPos pos : BlockPos.betweenClosed(bounds.minX(), bounds.minY(), bounds.minZ(), bounds.maxX(), bounds.maxY(), bounds.maxZ())) {
				if (storage.getBlockState(pos).is(ModBlocks.GATLING_GUN)) {
					guns.add(pos.immutable());
				}
			}
		}
		return guns;
	}

	// --- Impact sur un mur d'armures --------------------------------------------------------------------------------------

	private static void impact(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		// Le vol de la gatling laisse le joueur à une centaine de blocs : le chunk du conteneur (x = -1) peut déjà être déchargé, et le
		// /setblock échouerait (« That position is not loaded »). Le joueur se place d'abord devant le mur, puis la scène attend ses chunks.
		look(server, new Vec3(4.0, WALL_GUN.getY() + 2.5, WALL_GUN.getZ() - 6.5), new Vec3(4.5, WALL_GUN.getY() + 0.5, WALL_GUN.getZ() + 0.5));
		BlockPos farWall = new BlockPos(10, WALL_GUN.getY(), WALL_GUN.getZ());
		for (int tick = 0; !server.computeOnServer(s -> s.overworld().isLoaded(WALL_GUN.west()) && s.overworld().isLoaded(farWall)); tick++) {
			if (tick >= 100) {
				throw new AssertionError("Chunks de la scène d'impact non chargés après 100 ticks");
			}
			context.waitTicks(1);
		}
		server.runCommand("setblock " + pos(WALL_GUN.west()) + " spacecraft:small_cargo_container");
		server.runCommand("setblock " + pos(WALL_GUN) + " spacecraft:gatling_gun[facing=east]");
		server.runCommand(String.format(Locale.ROOT, "fill %d %d %d %d %d %d spacecraft:light_armor_block", 8, WALL_GUN.getY() - 1, WALL_GUN.getZ() - 1, 8,
			WALL_GUN.getY() + 1, WALL_GUN.getZ() + 1));
		server.runCommand(String.format(Locale.ROOT, "fill %d %d %d %d %d %d minecraft:obsidian", 10, WALL_GUN.getY() - 2, WALL_GUN.getZ() - 3, 10,
			WALL_GUN.getY() + 3, WALL_GUN.getZ() + 3));
		context.waitTicks(3);
		server.runOnServer(s -> {
			ServerLevel level = s.overworld();
			if (!(level.getBlockEntity(WALL_GUN.west()) instanceof CargoContainerBlockEntity cargo)) {
				throw new AssertionError("Conteneur de la scène d'impact non posé en " + WALL_GUN.west().toShortString());
			}
			cargo.setItem(0, new ItemStack(ModItems.GATLING_AMMO, 4));
		});
		context.waitTicks(15);
		server.runOnServer(s -> ((WeaponBlockEntity) s.overworld().getBlockEntity(WALL_GUN)).setContinuous(true));
		context.waitTicks(16);
		world.getConnection().waitForChunksRender();
		context.waitFor(minecraft -> TracerRenderer.lastQuads() > 0, 40);
		Shots.take(context, "armes_02_impact");
		String state = server.computeOnServer(s -> {
			WeaponBlockEntity gun = (WeaponBlockEntity) s.overworld().getBlockEntity(WALL_GUN);
			gun.setContinuous(false);
			return gun.status() + ", " + gun.shotsFired() + " coups ; mur : " + s.overworld().getBlockState(new BlockPos(8, WALL_GUN.getY(), WALL_GUN.getZ()));
		});
		SpaceCraft.LOGGER.info("[WeaponsTest] impact : {}", state);
		boolean hurt = server.computeOnServer(s -> {
			Block block = s.overworld().getBlockState(new BlockPos(8, WALL_GUN.getY(), WALL_GUN.getZ())).getBlock();
			return block == Blocks.AIR || !s.overworld().getBlockState(new BlockPos(8, WALL_GUN.getY(), WALL_GUN.getZ()))
				.getValue(com.spacecraft.grid.construction.BuildStage.PROPERTY).equals(com.spacecraft.grid.construction.BuildStage.COMPLETE);
		});
		if (!hurt) {
			throw new AssertionError("Le mur d'armures n'est pas abîmé : " + state);
		}
	}

	// --- Missile ----------------------------------------------------------------------------------------------------------

	private static void missile(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		server.runCommand("setblock " + pos(LAUNCHER.west()) + " spacecraft:small_cargo_container");
		server.runCommand("setblock " + pos(LAUNCHER) + " spacecraft:missile_launcher[facing=east]");
		context.waitTicks(3);
		int targetId = server.computeOnServer(s -> {
			ServerLevel level = s.overworld();
			((CargoContainerBlockEntity) level.getBlockEntity(LAUNCHER.west())).setItem(0, new ItemStack(ModItems.MISSILE, 2));
			ShipBlockStorage storage = new ShipBlockStorage();
			for (BlockPos pos : BlockPos.betweenClosed(BlockPos.ZERO, new BlockPos(2, 2, 2))) {
				storage.setBlockState(pos, ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
			}
			ShipEntity ship = ShipEntity.create(level, storage, LAUNCHER.offset(36, -1, -1));
			level.addFreshEntity(ship);
			return ship.getId();
		});
		look(server, new Vec3(18.0, LAUNCHER.getY() + 4.0, LAUNCHER.getZ() - 9.0), new Vec3(22.0, LAUNCHER.getY() + 0.5, LAUNCHER.getZ() + 0.5));
		context.waitTicks(15);
		world.getConnection().waitForChunksRender();
		server.runOnServer(s -> ((WeaponBlockEntity) s.overworld().getBlockEntity(LAUNCHER)).shootOnce());
		boolean flying = false;
		for (int tick = 0; tick < 40 && !flying; tick++) {
			context.waitTick();
			flying = context.computeOnClient(minecraft -> {
				for (var entity : minecraft.level.entitiesForRendering()) {
					if (entity instanceof MissileEntity missile && missile.getX() > 14.0) {
						return true;
					}
				}
				return false;
			});
		}
		if (!flying) {
			throw new AssertionError("Aucun missile en vol vu par le client");
		}
		Shots.takeFromFrame(context, "armes_03_missile");
		context.waitTicks(4);
		Shots.takeFromFrame(context, "armes_04_explosion");
		context.waitTicks(20);
		String hull = server.computeOnServer(s -> {
			ShipEntity ship = ShipManager.get(s.overworld()).byId(targetId);
			if (ship == null) {
				return "vaisseau disparu";
			}
			int air = 0;
			for (BlockPos pos : BlockPos.betweenClosed(BlockPos.ZERO, new BlockPos(2, 2, 2))) {
				if (ship.getBlockState(pos).isAir()) {
					air++;
				}
			}
			return air + " blocs détruits";
		});
		SpaceCraft.LOGGER.info("[WeaponsTest] missile : {}", hull);
		if (hull.startsWith("0 ")) {
			throw new AssertionError("Le missile n'a pas entamé la coque : " + hull);
		}
		look(server, new Vec3(30.0, LAUNCHER.getY() + 3.0, LAUNCHER.getZ() - 6.0), new Vec3(36.5, LAUNCHER.getY(), LAUNCHER.getZ() + 0.5));
		context.waitTicks(10);
		world.getConnection().waitForChunksRender();
		Shots.take(context, "armes_04b_coque_entamee");
		server.runOnServer(s -> {
			ShipEntity ship = ShipManager.get(s.overworld()).byId(targetId);
			if (ship != null) {
				ship.discard();
			}
		});
	}

	// --- Tourelle -------------------------------------------------------------------------------------------------------

	private static void turret(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		server.runCommand("setblock " + pos(TURRET.west()) + " spacecraft:battery");
		server.runCommand("setblock " + pos(TURRET.below()) + " spacecraft:small_cargo_container");
		server.runCommand("setblock " + pos(TURRET) + " spacecraft:gatling_turret[facing=up]");
		server.runCommand(String.format(Locale.ROOT, "fill %d %d %d %d %d %d minecraft:obsidian", 14, TURRET.getY(), TURRET.getZ() - 8, 14,
			TURRET.getY() + 8, TURRET.getZ() + 8));
		context.waitTicks(3);
		Vec3 huskPos = new Vec3(9.5, TURRET.getY() + 2.0, TURRET.getZ() - 4.5);
		server.runOnServer(s -> {
			ServerLevel level = s.overworld();
			BatteryBlockEntity battery = (BatteryBlockEntity) level.getBlockEntity(TURRET.west());
			battery.setStored(battery.capacity());
			((CargoContainerBlockEntity) level.getBlockEntity(TURRET.below())).setItem(0, new ItemStack(ModItems.GATLING_AMMO, 4));
			((TurretBlockEntity) level.getBlockEntity(TURRET)).setRange(24.0);
			Mob husk = EntityTypes.HUSK.create(level, net.minecraft.world.entity.EntitySpawnReason.COMMAND);
			husk.setPos(huskPos);
			husk.setNoAi(true);
			husk.setNoGravity(true);
			husk.setInvulnerable(true);
			husk.setPersistenceRequired();
			level.addFreshEntity(husk);
		});
		look(server, new Vec3(5.0, TURRET.getY() + 3.5, TURRET.getZ() + 6.0), new Vec3(4.0, TURRET.getY() + 1.0, TURRET.getZ() - 2.0));
		context.waitTicks(10);
		world.getConnection().waitForChunksRender();
		boolean firing = false;
		for (int tick = 0; tick < 120 && !firing; tick++) {
			context.waitTick();
			firing = server.computeOnServer(s -> ((TurretBlockEntity) s.overworld().getBlockEntity(TURRET)).status() == WeaponStatus.FIRING);
		}
		if (!firing) {
			throw new AssertionError("La tourelle ne tire pas : " + server.computeOnServer(s -> ((TurretBlockEntity) s.overworld().getBlockEntity(TURRET)).status()));
		}
		context.waitTicks(4);
		double error = context.computeOnClient(minecraft -> {
			ClientTurrets.State state = ClientTurrets.get(TurretStatePayload.WORLD, TURRET);
			if (state == null) {
				return 180.0;
			}
			double now = minecraft.level.getGameTime() + minecraft.getDeltaTracker().getGameTimeDeltaPartialTick(true);
			Vec3 barrel = TurretAim.directionOf(TurretAim.Frame.of(Direction.UP), state.at(now));
			Vec3 pivot = Vec3.atCenterOf(TURRET).add(0.0, 0.5 + TurretBlockEntity.PIVOT_HEIGHT, 0.0);
			Vec3 husk = huskPos.add(0.0, 0.975, 0.0);
			return Math.toDegrees(TurretAim.angleBetween(barrel, husk.subtract(pivot)));
		});
		SpaceCraft.LOGGER.info("[WeaponsTest] tourelle : tête côté client à {}° de la cible", String.format(Locale.ROOT, "%.2f", error));
		if (error > 2.0) {
			throw new AssertionError("Tête de tourelle mal orientée côté client : " + error + "°");
		}
		String tracer = context.computeOnClient(minecraft -> {
			double now = minecraft.level.getGameTime() + minecraft.getDeltaTracker().getGameTimeDeltaPartialTick(true);
			Vec3[] newest = TracerRenderer.newest(now);
			return newest == null ? "aucun" : String.format(Locale.ROOT, "origine %s, parcouru %.1f m, arrêt %.1f m, %d traceurs, %d quads", newest[0],
				newest[2].x, newest[2].y, TracerRenderer.count(), TracerRenderer.lastQuads());
		});
		SpaceCraft.LOGGER.info("[WeaponsTest] tourelle : traceur {}", tracer);
		waitForImpactOrFlight(context);
		Shots.takeFromFrame(context, "armes_05_tourelle");
		server.runOnServer(s -> ((TurretBlockEntity) s.overworld().getBlockEntity(TURRET)).setEnabled(false));
	}

	/**
	 * Écran générique de la tourelle : portée tapée au clavier (case entre « − » et « + », premier champ de la page), Entrée,
	 * puis un clic sur « − » (pas des boutons : 10 m).
	 */
	private static void turretRangeScreen(ClientGameTestContext context, TestServerContext server) {
		context.runOnClient(minecraft -> HudVisibility.hide(minecraft, false));
		boolean opened = server.computeOnServer(s -> BlockConfigService.open(s.getPlayerList().getPlayers().getFirst(),
			StaticGridManager.get(s.overworld()).contextAt(TURRET), TURRET));
		if (!opened) {
			throw new AssertionError("Écran de configuration de la tourelle non ouvert");
		}
		context.waitForScreen(BlockConfigScreen.class);
		int containerId = context.computeOnClient(minecraft -> minecraft.player.containerMenu.containerId);
		context.waitFor(minecraft -> ClientBlockScreens.state(containerId) != null, 100);
		context.waitTicks(3);
		// Panneau de 236 × 232 centré ; champ de portée à y = 168, case de x = 143 à 213, « − » de x = 128 à 142.
		int[] origin = context.computeOnClient(minecraft -> new int[] {
			(minecraft.getWindow().getGuiScaledWidth() - 236) / 2, (minecraft.getWindow().getGuiScaledHeight() - 232) / 2});
		click(context, origin[0] + 178, origin[1] + 175);
		context.getInput().pressKey(GLFW.GLFW_KEY_END);
		for (int i = 0; i < 6; i++) {
			context.getInput().pressKey(GLFW.GLFW_KEY_BACKSPACE);
		}
		context.getInput().typeChars("1000");
		context.getInput().pressKey(GLFW.GLFW_KEY_ENTER);
		waitForRange(context, server, 1000.0);
		context.waitTicks(3);
		Shots.take(context, "armes_05b_portee_tourelle");
		click(context, origin[0] + 135, origin[1] + 175);
		waitForRange(context, server, 990.0);
		SpaceCraft.LOGGER.info("[WeaponsTest] portée de la tourelle réglée à l'écran : 1 000 m au clavier, 990 m après « − »");
		context.runOnClient(minecraft -> {
			minecraft.player.closeContainer();
			HudVisibility.hide(minecraft, true);
		});
		context.waitTicks(3);
	}

	private static void waitForRange(ClientGameTestContext context, TestServerContext server, double expected) {
		for (int tick = 0; tick < 60; tick++) {
			if (server.computeOnServer(s -> ((TurretBlockEntity) s.overworld().getBlockEntity(TURRET)).range()) == expected) {
				return;
			}
			context.waitTick();
		}
		throw new AssertionError("Portée de la tourelle : " + server.computeOnServer(s -> ((TurretBlockEntity) s.overworld().getBlockEntity(TURRET))
			.range()) + " m au lieu de " + expected);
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

	// --- Fissures sur de la pierre --------------------------------------------------------------------------------------------

	private static void stoneCracks(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		BlockPos shipGun = STONE_GUN.south(3);
		BlockPos wall = new BlockPos(6, STONE_GUN.getY(), STONE_GUN.getZ());
		for (BlockPos gun : List.of(STONE_GUN, shipGun)) {
			server.runCommand("setblock " + pos(gun.west()) + " spacecraft:small_cargo_container");
			server.runCommand("setblock " + pos(gun) + " spacecraft:gatling_gun[facing=east]");
		}
		server.runCommand(String.format(Locale.ROOT, "fill %d %d %d %d %d %d minecraft:stone", 6, STONE_GUN.getY() - 1, STONE_GUN.getZ() - 2, 6,
			STONE_GUN.getY() + 1, STONE_GUN.getZ() + 1));
		context.waitTicks(3);
		int shipId = server.computeOnServer(s -> {
			ServerLevel level = s.overworld();
			for (BlockPos gun : List.of(STONE_GUN, shipGun)) {
				((CargoContainerBlockEntity) level.getBlockEntity(gun.west())).setItem(0, new ItemStack(ModItems.GATLING_AMMO, 1));
			}
			ShipBlockStorage storage = new ShipBlockStorage();
			for (int y = -1; y <= 1; y++) {
				storage.setBlockState(new BlockPos(0, y, 0), Blocks.STONE.defaultBlockState());
			}
			ShipEntity ship = ShipEntity.create(level, storage, new BlockPos(6, shipGun.getY(), shipGun.getZ()));
			level.addFreshEntity(ship);
			return ship.getId();
		});
		// En vol (créatif) : la caméra reste où on la pose.
		server.runOnServer(s -> s.getPlayerList().getPlayers().forEach(player -> {
			player.getAbilities().flying = true;
			player.onUpdateAbilities();
		}));
		look(server, new Vec3(2.0, STONE_GUN.getY() + 1.4, STONE_GUN.getZ() + 1.5), new Vec3(6.0, STONE_GUN.getY() + 0.3, STONE_GUN.getZ() + 1.5));
		context.waitTicks(15);
		world.getConnection().waitForChunksRender();
		server.runOnServer(s -> {
			for (BlockPos gun : List.of(STONE_GUN, shipGun)) {
				((WeaponBlockEntity) s.overworld().getBlockEntity(gun)).setContinuous(true);
			}
		});
		// Mur : six balles (180 points sur les 255 de la pierre du monde : étape 7). Vaisseau : cinq balles (150 points sur les 180 du
		// plafond à bord : étape 8 ; la sixième la détruirait). Puis arrêt.
		for (int tick = 0; tick < 40; tick++) {
			context.waitTick();
			boolean done = server.computeOnServer(s -> {
				boolean all = true;
				for (BlockPos gun : List.of(STONE_GUN, shipGun)) {
					WeaponBlockEntity weapon = (WeaponBlockEntity) s.overworld().getBlockEntity(gun);
					if (weapon.shotsFired() >= (gun.equals(STONE_GUN) ? 6 : 5)) {
						weapon.setContinuous(false);
					} else {
						all = false;
					}
				}
				return all;
			});
			if (done) {
				break;
			}
		}
		context.waitTicks(4);
		String stages = server.computeOnServer(s -> {
			ServerLevel level = s.overworld();
			ShipEntity ship = ShipManager.get(level).byId(shipId);
			return VanillaBlockDamage.worldStage(level, wall) + " " + (ship == null ? -1 : VanillaBlockDamage.shipStage(level, ship, BlockPos.ZERO));
		});
		int shipCrack = context.computeOnClient(minecraft -> {
			int best = -1;
			for (ShipBreakController.Crack crack : ShipBreakController.cracks()) {
				if (crack.shipId() == shipId) {
					best = Math.max(best, crack.stage());
				}
			}
			return best;
		});
		SpaceCraft.LOGGER.info("[WeaponsTest] fissures : étapes serveur (mur, vaisseau) {} ; fissure de bord vue par le client {}", stages, shipCrack);
		Shots.take(context, "armes_06_fissures_pierre");
		String[] parts = stages.split(" ");
		if (Integer.parseInt(parts[0]) < 5 || Integer.parseInt(parts[1]) < 5 || shipCrack < 5) {
			throw new AssertionError("Fissures attendues sur la pierre du mur et du vaisseau : serveur " + stages + ", client (bord) " + shipCrack);
		}
		// À bord, l'usure ne se répare jamais : la fissure est toujours là 100 ticks plus tard, chez le serveur comme chez le client.
		context.waitTicks(100);
		int shipStageLater = server.computeOnServer(s -> {
			ShipEntity ship = ShipManager.get(s.overworld()).byId(shipId);
			return ship == null ? -1 : VanillaBlockDamage.shipStage(s.overworld(), ship, BlockPos.ZERO);
		});
		int shipCrackLater = context.computeOnClient(minecraft -> {
			int best = -1;
			for (ShipBreakController.Crack crack : ShipBreakController.cracks()) {
				if (crack.shipId() == shipId) {
					best = Math.max(best, crack.stage());
				}
			}
			return best;
		});
		SpaceCraft.LOGGER.info("[WeaponsTest] fissure de bord 100 ticks plus tard : serveur {}, client {}", shipStageLater, shipCrackLater);
		if (shipStageLater != Integer.parseInt(parts[1]) || shipCrackLater != shipCrack) {
			throw new AssertionError("Fissure de bord effacée ou changée après 100 ticks : serveur " + parts[1] + " → " + shipStageLater + ", client "
				+ shipCrack + " → " + shipCrackLater);
		}
		server.runOnServer(s -> {
			ShipEntity ship = ShipManager.get(s.overworld()).byId(shipId);
			if (ship != null) {
				ship.discard();
			}
		});
	}
}
