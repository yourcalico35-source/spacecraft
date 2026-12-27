package com.spacecraft.test.client;

import com.spacecraft.SpaceCraft;
import com.spacecraft.client.combat.ClientTurrets;
import com.spacecraft.client.ship.ClientShipState;
import com.spacecraft.client.logic.BlockConfigScreen;
import com.spacecraft.client.logic.ClientBlockScreens;
import com.spacecraft.combat.MissileEntity;
import com.spacecraft.combat.TurretAim;
import com.spacecraft.combat.TurretBlockEntity;
import com.spacecraft.combat.WeaponStatus;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.content.blockentity.CargoContainerBlockEntity;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.grid.staticgrid.StaticGridManager;
import com.spacecraft.logic.config.BlockConfigService;
import com.spacecraft.network.payload.TurretStatePayload;
import com.spacecraft.registry.ModItems;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.ShipSettings;
import com.spacecraft.ship.math.ShipTransform;
import java.util.List;
import java.util.Locale;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.Vec3;
import org.lwjgl.glfw.GLFW;

/**
 * Tourelle lance-missiles (2026-10-22, P9_DESIGN §8.13 ; captures dans build/run/clientGameTest/screenshots), partie solo (armes
 * actives) :
 * <ul>
 *   <li>au repos, alimentée et chargée, sans cible : caisson à six tubes tourné vers le nord ({@code tourelle_missiles_01_repos}) ;</li>
 *   <li>un monstre invulnérable apparaît en hauteur au nord-est : la tête pivote vers lui (orientation côté client à moins de 2°
 *       de la direction de la cible) et tire ; capture au départ d'un missile ({@code tourelle_missiles_02_tir}) ;</li>
 *   <li>écran de la tourelle : « 2000 » tapé dans la case de la portée puis Entrée (2 000 m retenus par le serveur,
 *       {@code tourelle_missiles_03_portee}), puis « − » (1 990 m) ;</li>
 *   <li>même écran, en français : « Viser les mobs » actif sur une tourelle neuve ({@code tourelle_missiles_05_mobs_oui}), coupé d'un clic
 *       ({@code tourelle_missiles_06_mobs_non}) ; « Viser les vaisseaux » sur la seconde page ({@code tourelle_missiles_07_page_2}) ;</li>
 *   <li>à bord : une tourelle lance-missiles sur un petit vaisseau assemblé (gravité des vaisseaux coupée) vise la même cible ;
 *       tête dessinée par le rendu des pièces de vaisseau, orientée à moins de 2° de la cible côté client
 *       ({@code tourelle_missiles_04_a_bord}).</li>
 * </ul>
 */
public class MissileTurretClientGameTest implements FabricClientGameTest {
	private static final BlockPos TURRET = new BlockPos(0, -59, 20);
	private static final BlockPos SHIP = new BlockPos(-6, -59, 14);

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
			server.runCommand("gamemode spectator @a");
			context.runOnClient(minecraft -> HudVisibility.hide(minecraft, true));
			Vec3 husk = turret(context, world, server);
			rangeScreen(context, server);
			String language = context.computeOnClient(minecraft -> minecraft.getLanguageManager().getSelected());
			language(context, "fr_fr");
			mobsScreen(context, server);
			language(context, language);
			server.runCommand("gamemode spectator @a");
			shipTurret(context, world, server, husk);
		} finally {
			ShipSettings.gravityEnabled = gravity;
		}
	}

	/**
	 * Petit vaisseau assemblé (cargo de missiles, tourelle lance-missiles dessus, batterie et armure à côté) : sa tourelle vise la cible
	 * {@code target} ; orientation de la tête côté client (repère du vaisseau, non tourné) et capture.
	 */
	private static void shipTurret(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server, Vec3 target) {
		// Cargo sous la tourelle (convoyeur par contact), batterie et armure de part et d'autre.
		server.runCommand("setblock " + pos(SHIP) + " spacecraft:small_cargo_container");
		server.runCommand("setblock " + pos(SHIP.east()) + " spacecraft:battery");
		server.runCommand("setblock " + pos(SHIP.west()) + " spacecraft:light_armor_block");
		server.runCommand("setblock " + pos(SHIP.above()) + " spacecraft:missile_turret[facing=up]");
		context.waitTicks(3);
		server.runCommand("spacecraft ship assemble " + pos(SHIP));
		context.waitTicks(5);
		Object[] found = server.computeOnServer(s -> {
			ShipEntity ship = ShipManager.get(s.overworld()).nearest(Vec3.atCenterOf(SHIP), 4.0)
				.orElseThrow(() -> new AssertionError("Vaisseau de la tourelle lance-missiles non assemblé"));
			TurretBlockEntity turret = null;
			for (SEBlockEntity blockEntity : List.copyOf(ship.blockEntityHost().blockEntities())) {
				if (blockEntity instanceof BatteryBlockEntity battery) {
					battery.setStored(battery.capacity());
				} else if (blockEntity instanceof CargoContainerBlockEntity cargo) {
					cargo.setItem(0, new ItemStack(ModItems.MISSILE, 4));
				} else if (blockEntity instanceof TurretBlockEntity candidate) {
					turret = candidate;
				}
			}
			if (turret == null) {
				throw new AssertionError("Tourelle absente du vaisseau");
			}
			turret.setRange(40.0);
			return new Object[] {ship.getId(), turret.gridPos(), ship.gridContext().toWorld(turret.pivot())};
		});
		int shipId = (int) found[0];
		BlockPos local = (BlockPos) found[1];
		Vec3 pivot = (Vec3) found[2];
		look(server, pivot.add(-2.2, 1.0, 2.6), pivot.add(0.0, -0.2, 0.0));
		context.waitTicks(10);
		world.getConnection().waitForChunksRender();
		boolean aiming = false;
		for (int tick = 0; tick < 160 && !aiming; tick++) {
			context.waitTick();
			aiming = server.computeOnServer(s -> {
				ShipEntity ship = ShipManager.get(s.overworld()).byId(shipId);
				return ship != null && ship.blockEntityHost().get(local) instanceof TurretBlockEntity turret
					&& (turret.status() == WeaponStatus.FIRING || turret.status() == WeaponStatus.TRACKING) && turret.shotsFired() > 0;
			});
		}
		if (!aiming) {
			throw new AssertionError("La tourelle du vaisseau ne vise pas la cible : " + server.computeOnServer(s -> {
				ShipEntity ship = ShipManager.get(s.overworld()).byId(shipId);
				return ship != null && ship.blockEntityHost().get(local) instanceof TurretBlockEntity turret ? turret.status() + ", "
					+ turret.availableRounds() + " missiles, " + turret.shotsFired() + " tirés" : "tourelle absente";
			}));
		}
		// Le premier tir part dès 0,5° d'écart : la tête finit de tourner, et le client interpole sur 2 ticks ce qu'il reçoit.
		context.waitTicks(10);
		// Tête dessinée (état interpolé côté client) ramenée dans le monde par la pose de rendu du vaisseau, depuis son pivot à cette
		// image : le vaisseau peut avoir dérivé depuis l'assemblage.
		double[] measured = context.computeOnClient(minecraft -> {
			ClientTurrets.State state = ClientTurrets.get(shipId, local);
			ShipEntity ship = ShipManager.get(minecraft.level).byId(shipId);
			if (state == null || ship == null) {
				return new double[] {180.0, -1.0};
			}
			float partial = minecraft.getDeltaTracker().getGameTimeDeltaPartialTick(true);
			double now = minecraft.level.getGameTime() + partial;
			ShipTransform pose = ship.getClientExtension() instanceof ClientShipState client ? client.renderTransform(partial) : ship.getTransform();
			Vec3 head = pose.toWorld(Vec3.atCenterOf(local).add(0.0, 0.5 + TurretBlockEntity.PIVOT_HEIGHT, 0.0));
			Vec3 barrel = pose.toWorldDir(TurretAim.directionOf(TurretAim.Frame.of(Direction.UP), state.at(now)));
			return new double[] {Math.toDegrees(TurretAim.angleBetween(barrel, target.subtract(head))), head.distanceTo(pivot)};
		});
		String velocity = server.computeOnServer(s -> {
			ShipEntity ship = ShipManager.get(s.overworld()).byId(shipId);
			if (ship == null || !(ship.blockEntityHost().get(local) instanceof TurretBlockEntity turret)) {
				return "?";
			}
			Vec3 head = ship.gridContext().toWorld(turret.pivot());
			double serverError = Math.toDegrees(TurretAim.angleBetween(ship.getTransform().toWorldDir(turret.barrel()), target.subtract(head)));
			return String.format(Locale.ROOT, "%.3f m/s, tête du serveur à %.2f°, %s", ship.getVelocity().length(), serverError, turret.status());
		});
		SpaceCraft.LOGGER.info("[MissileTurretTest] à bord : tête côté client à {}° de la cible (vaisseau à {}, dérive du pivot {} m)",
			String.format(Locale.ROOT, "%.2f", measured[0]), velocity, String.format(Locale.ROOT, "%.2f", measured[1]));
		if (measured[0] > 2.0) {
			throw new AssertionError("Tête de la tourelle du vaisseau mal orientée côté client : " + measured[0] + "°");
		}
		Shots.takeFromFrame(context, "tourelle_missiles_04_a_bord");
		server.runOnServer(s -> {
			ShipEntity ship = ShipManager.get(s.overworld()).byId(shipId);
			if (ship != null) {
				ship.discard();
			}
		});
		context.waitTicks(3);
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

	private static TurretBlockEntity turretAt(net.minecraft.server.MinecraftServer server) {
		return (TurretBlockEntity) server.overworld().getBlockEntity(TURRET);
	}

	/** Tourelle au repos, puis en train de viser et de tirer ; rend la position du centre de la cible. */
	private static Vec3 turret(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		server.runCommand("setblock " + pos(TURRET.west()) + " spacecraft:battery");
		server.runCommand("setblock " + pos(TURRET.below()) + " spacecraft:small_cargo_container");
		server.runCommand("setblock " + pos(TURRET) + " spacecraft:missile_turret[facing=up]");
		context.waitTicks(3);
		server.runOnServer(s -> {
			ServerLevel level = s.overworld();
			BatteryBlockEntity battery = (BatteryBlockEntity) level.getBlockEntity(TURRET.west());
			battery.setStored(battery.capacity());
			((CargoContainerBlockEntity) level.getBlockEntity(TURRET.below())).setItem(0, new ItemStack(ModItems.MISSILE, 8));
			turretAt(s).setRange(40.0);
		});
		Vec3 head = Vec3.atCenterOf(TURRET).add(0.0, 0.5 + TurretBlockEntity.PIVOT_HEIGHT, 0.0);
		look(server, head.add(-1.5, 0.8, -2.0), head.add(0.0, -0.15, 0.0));
		context.waitTicks(30);
		world.getConnection().waitForChunksRender();
		WeaponStatus idle = server.computeOnServer(s -> turretAt(s).status());
		if (idle != WeaponStatus.SEARCHING) {
			throw new AssertionError("Tourelle au repos : " + idle);
		}
		Shots.take(context, "tourelle_missiles_01_repos");

		// Cible en hauteur au nord-nord-est (invulnérable : la tourelle continue de tirer), loin du sol (explosions en l'air).
		Vec3 huskFeet = Vec3.atBottomCenterOf(TURRET).add(6.0, 5.0, -11.0);
		server.runOnServer(s -> {
			ServerLevel level = s.overworld();
			Mob mob = EntityTypes.HUSK.create(level, EntitySpawnReason.COMMAND);
			mob.setPos(huskFeet);
			mob.setNoAi(true);
			mob.setNoGravity(true);
			mob.setInvulnerable(true);
			mob.setPersistenceRequired();
			level.addFreshEntity(mob);
		});
		Vec3 target = huskFeet.add(0.0, 0.975, 0.0);
		boolean launched = false;
		for (int tick = 0; tick < 160 && !launched; tick++) {
			context.waitTick();
			launched = context.computeOnClient(minecraft -> {
				for (var entity : minecraft.level.entitiesForRendering()) {
					if (entity instanceof MissileEntity missile && missile.position().distanceTo(head) < 7.0) {
						return true;
					}
				}
				return false;
			});
		}
		if (!launched) {
			throw new AssertionError("Aucun missile au départ vu par le client : " + server.computeOnServer(s -> turretAt(s).status() + ", "
				+ turretAt(s).shotsFired() + " tirés"));
		}
		Shots.takeFromFrame(context, "tourelle_missiles_02_tir");
		// Mesure une fois la tête immobile sur la cible fixe (fin de rotation et interpolation de 2 ticks du client).
		context.waitTicks(10);
		double error = context.computeOnClient(minecraft -> {
			ClientTurrets.State state = ClientTurrets.get(TurretStatePayload.WORLD, TURRET);
			if (state == null) {
				return 180.0;
			}
			double now = minecraft.level.getGameTime() + minecraft.getDeltaTracker().getGameTimeDeltaPartialTick(true);
			Vec3 barrel = TurretAim.directionOf(TurretAim.Frame.of(Direction.UP), state.at(now));
			return Math.toDegrees(TurretAim.angleBetween(barrel, target.subtract(head)));
		});
		long shots = server.computeOnServer(s -> turretAt(s).shotsFired());
		SpaceCraft.LOGGER.info("[MissileTurretTest] tête côté client à {}° de la cible, {} missile(s) tiré(s)", String.format(Locale.ROOT, "%.2f", error),
			shots);
		if (error > 2.0) {
			throw new AssertionError("Tête de la tourelle lance-missiles mal orientée côté client : " + error + "°");
		}
		context.waitTicks(20);
		server.runOnServer(s -> turretAt(s).setEnabled(false));
		return target;
	}

	/**
	 * Écran générique de la tourelle : portée tapée au clavier (case entre « − » et « + », premier champ de la page), Entrée,
	 * puis un clic sur « − » (pas des boutons : 10 m). Même mise en page que la tourelle gatling.
	 */
	private static void rangeScreen(ClientGameTestContext context, TestServerContext server) {
		int[] origin = openScreen(context, server);
		click(context, origin[0] + 178, origin[1] + 175);
		context.getInput().pressKey(GLFW.GLFW_KEY_END);
		for (int i = 0; i < 6; i++) {
			context.getInput().pressKey(GLFW.GLFW_KEY_BACKSPACE);
		}
		context.getInput().typeChars("2000");
		context.getInput().pressKey(GLFW.GLFW_KEY_ENTER);
		waitForRange(context, server, 2000.0);
		context.waitTicks(3);
		Shots.take(context, "tourelle_missiles_03_portee");
		click(context, origin[0] + 135, origin[1] + 175);
		waitForRange(context, server, 1990.0);
		SpaceCraft.LOGGER.info("[MissileTurretTest] portée réglée à l'écran : 2 000 m au clavier, 1 990 m après « − »");
		closeScreen(context);
	}

	/** « Viser les mobs », deuxième champ de la première page : coupé d'un clic, retenu par le serveur ; page suivante, « Viser les vaisseaux ». */
	private static void mobsScreen(ClientGameTestContext context, TestServerContext server) {
		int[] origin = openScreen(context, server);
		Shots.take(context, "tourelle_missiles_05_mobs_oui");
		click(context, origin[0] + 178, origin[1] + 191);
		context.waitTicks(5);
		if (server.computeOnServer(s -> turretAt(s).targetsMobs() || turretAt(s).targetsPlayers() || turretAt(s).targetsShips())) {
			throw new AssertionError("« Viser les mobs » pas coupé d'un clic, ou un autre réglage changé");
		}
		// Souris hors du bouton : il se montre comme au repos.
		context.getInput().setCursorPos(2.0, 2.0);
		context.waitTicks(2);
		Shots.take(context, "tourelle_missiles_06_mobs_non");
		click(context, origin[0] + 221, origin[1] + 160);
		context.getInput().setCursorPos(2.0, 2.0);
		context.waitTicks(2);
		Shots.take(context, "tourelle_missiles_07_page_2");
		click(context, origin[0] + 178, origin[1] + 175);
		context.waitTicks(5);
		if (server.computeOnServer(s -> !turretAt(s).targetsShips() || turretAt(s).targetsMobs() || turretAt(s).targetsPlayers())) {
			throw new AssertionError("« Viser les vaisseaux » absent de la seconde page");
		}
		server.runOnServer(s -> {
			turretAt(s).setTargetShips(false);
			turretAt(s).setTargetMobs(true);
		});
		closeScreen(context);
	}

	/** Change de langue et attend la fin de l'écran de chargement, qui cacherait l'interface. */
	private static void language(ClientGameTestContext context, String code) {
		BuildRotationClientGameTest.setLanguage(context, code);
		context.waitFor(minecraft -> minecraft.gui.overlay() == null, 1200);
		context.waitTicks(3);
	}

	/** Ouvre l'écran de configuration de la tourelle du monde ; rend le coin haut gauche du panneau (coordonnées d'interface). */
	private static int[] openScreen(ClientGameTestContext context, TestServerContext server) {
		context.runOnClient(minecraft -> HudVisibility.hide(minecraft, false));
		server.runCommand("gamemode creative @a");
		boolean opened = server.computeOnServer(s -> BlockConfigService.open(s.getPlayerList().getPlayers().getFirst(),
			StaticGridManager.get(s.overworld()).contextAt(TURRET), TURRET));
		if (!opened) {
			throw new AssertionError("Écran de configuration de la tourelle lance-missiles non ouvert");
		}
		context.waitForScreen(BlockConfigScreen.class);
		int containerId = context.computeOnClient(minecraft -> minecraft.player.containerMenu.containerId);
		context.waitFor(minecraft -> ClientBlockScreens.state(containerId) != null, 100);
		context.waitTicks(3);
		return context.computeOnClient(minecraft -> new int[] {
			(minecraft.getWindow().getGuiScaledWidth() - 236) / 2, (minecraft.getWindow().getGuiScaledHeight() - 232) / 2});
	}

	private static void closeScreen(ClientGameTestContext context) {
		context.runOnClient(minecraft -> {
			minecraft.player.closeContainer();
			HudVisibility.hide(minecraft, true);
		});
		context.waitTicks(3);
	}

	private static void waitForRange(ClientGameTestContext context, TestServerContext server, double expected) {
		for (int tick = 0; tick < 60; tick++) {
			if (server.computeOnServer(s -> turretAt(s).range()) == expected) {
				return;
			}
			context.waitTick();
		}
		throw new AssertionError("Portée de la tourelle lance-missiles : " + server.computeOnServer(s -> turretAt(s).range()) + " m au lieu de "
			+ expected);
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
}
