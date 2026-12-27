package com.spacecraft.test.client;

import com.spacecraft.SpaceCraft;
import com.spacecraft.client.input.ModKeyMappings;
import com.spacecraft.client.logic.BlockConfigScreen;
import com.spacecraft.client.logic.ClientTerminal;
import com.spacecraft.client.logic.TerminalScreen;
import com.spacecraft.client.logic.TimerScreen;
import com.spacecraft.client.ship.EjectedItems;
import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.blockentity.CargoContainerBlockEntity;
import com.spacecraft.content.blockentity.ship.ConnectorBlockEntity;
import com.spacecraft.content.blockentity.ship.ConnectorBlockEntity.TransferMode;
import com.spacecraft.core.definition.ConstructionDefinition;
import com.spacecraft.core.definition.ConstructionDefinitions;
import com.spacecraft.grid.construction.ConstructionRules;
import com.spacecraft.grid.construction.ConstructionService;
import com.spacecraft.grid.construction.ConstructionState;
import com.spacecraft.grid.conveyor.ConveyorNetwork;
import com.spacecraft.grid.staticgrid.StaticGridManager;
import com.spacecraft.logic.BlockActions;
import com.spacecraft.logic.RateLimits;
import com.spacecraft.logic.terminal.TerminalEntry;
import com.spacecraft.registry.ModBlockEntities;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.dock.ConnectorEject;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.space.SpaceDimensions;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Function;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ParticleStatus;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3d;
import org.lwjgl.glfw.GLFW;

/**
 * Connecteur en mode Éjecter vu du joueur (P8_DESIGN §5.7 bis ; captures {@code ejection_*} dans build/run/clientGameTest/screenshots).
 * <ol>
 *   <li>Menu K et écran de réglage : le bouton Éjecter dit au survol que tout est détruit, avant même de le choisir ; une fois choisi, une
 *       ligne le rappelle. En anglais et en français, à plusieurs échelles ; le texte tient dans sa colonne. Même infobulle dans la liste
 *       des actions d'une minuterie.</li>
 *   <li>Au sol : des objets sortent du port, seulement devant lui, bornés, et disparaissent quand l'éjection cesse ; aucune entité
 *       d'objet ; réglage « Particules » suivi.</li>
 *   <li>Douze ports à la fois : jamais plus que la borne totale.</li>
 *   <li>Dans l'espace, à bord d'un vaisseau qui avance : les objets gardent sa vitesse et ne tombent pas.</li>
 * </ol>
 */
public class ConnectorEjectClientGameTest implements FabricClientGameTest {
	private static final int GROUND = -60;
	private static final BlockPos CONNECTOR = new BlockPos(0, GROUND + 3, -6);
	private static final BlockPos TIMER = CONNECTOR.west(2);
	private static final BlockPos ROW = new BlockPos(60, GROUND + 3, -6);
	private static final int PORTS = 12;
	private static final int MAX_PER_PORT = 20;
	private static final int MAX_TOTAL = 160;
	private static final List<Item> KINDS = List.of(Items.DIAMOND_PICKAXE, Items.RAW_IRON, Items.IRON_ORE, Items.COBBLESTONE);

	@Override
	public void runTest(ClientGameTestContext context) {
		if (!ClientTestFilter.enabled(this)) {
			return;
		}
		int guiScale = context.computeOnClient(minecraft -> minecraft.options.guiScale().get());
		context.runOnClient(minecraft -> HudVisibility.hide(minecraft, false));
		try (TestSingleplayerContext world = context.worldBuilder().create()) {
			TestServerContext server = world.getServer();
			world.getConnection().waitForChunksRender();
			server.runCommand("time set noon");
			server.runCommand("weather clear");
			server.runCommand("gamerule advance_time false");
			server.runCommand("gamemode creative @a");
			station(server);
			server.runCommand("tp @a -0.5 " + (GROUND + 1) + " -3.4 180 0");
			context.waitTicks(10);
			world.getConnection().waitForChunksRender();
			menus(context, server);
			onGround(context, server);
			manyPorts(context, world, server);
			inSpace(context, server);
		} finally {
			setLanguage(context, "en_us");
			context.runOnClient(minecraft -> {
				minecraft.options.guiScale().set(guiScale);
				minecraft.options.particles().set(ParticleStatus.ALL);
				minecraft.resizeGui();
				HudVisibility.hide(minecraft, false);
			});
		}
	}

	// --- Scènes ----------------------------------------------------------------------------------------------

	/** Mur d'armure, conteneur plein de terre et connecteur tourné vers l'est ; minuterie collée au conteneur. */
	private static void station(TestServerContext server) {
		server.runCommand("fill -6 " + GROUND + " -9 2 " + GROUND + " -4 spacecraft:light_armor_block");
		server.runCommand("fill -6 " + (GROUND + 1) + " -8 0 " + (GROUND + 5) + " -8 spacecraft:light_armor_block");
		server.runCommand("fill -1 " + (GROUND + 1) + " -7 0 " + (GROUND + 2) + " -6 spacecraft:light_armor_block");
		unit(server, CONNECTOR);
		server.runCommand("setblock " + pos(TIMER) + " spacecraft:timer_block");
	}

	private static void unit(TestServerContext server, BlockPos connector) {
		server.runCommand("setblock " + pos(connector.west()) + " spacecraft:small_cargo_container");
		server.runCommand("setblock " + pos(connector) + " spacecraft:connector[facing=east]");
		server.runOnServer(s -> fill((CargoContainerBlockEntity) s.overworld().getBlockEntity(connector.west())));
	}

	private static void fill(CargoContainerBlockEntity cargo) {
		for (int slot = 0; slot < cargo.getContainerSize(); slot++) {
			cargo.setItem(slot, new ItemStack(Items.DIRT, 64));
		}
	}

	private static ConnectorBlockEntity connector(MinecraftServer server, BlockPos pos) {
		return (ConnectorBlockEntity) server.overworld().getBlockEntity(pos);
	}

	private static void feed(MinecraftServer server, BlockPos connector) {
		push(StaticGridManager.get(server.overworld()).gridAt(connector).conveyorNetwork(connector));
	}

	/** Pousse chaque sorte sur un réseau dont le conteneur est plein : un peu plus que le débit d'un tick en tout. */
	private static void push(ConveyorNetwork network) {
		KINDS.forEach(kind -> network.push(new ItemStack(kind, Math.min(24, kind.getDefaultMaxStackSize())), null));
	}

	// --- Menu K, réglages, liste d'actions -------------------------------------------------------------------

	private static void menus(ClientGameTestContext context, TestServerContext server) {
		for (String language : List.of("en_us", "fr_fr")) {
			setLanguage(context, language);
			String suffix = "_" + language.substring(0, 2);
			server.runOnServer(s -> connector(s, CONNECTOR).setTransferMode(TransferMode.NORMAL));
			checkWidths(context);
			terminal(context, server, suffix);
			settings(context, server, suffix);
			actionList(context, server, suffix);
		}
	}

	/** La ligne du mode Éjecter tient dans la colonne du menu K (182 pixels), donc aussi dans l'écran de réglage (220). */
	private static void checkWidths(ClientGameTestContext context) {
		context.runOnClient(minecraft -> {
			Component note = Component.translatable("gui.spacecraft.config.connector.transfer.eject.note");
			int width = minecraft.font.width(note);
			check(width <= 182, "ligne trop longue : « " + note.getString() + " », " + width + " pixels");
			SpaceCraft.LOGGER.info("[EjectionTest] « {} » : {} pixels sur 182", note.getString(), width);
		});
	}

	private static void terminal(ClientGameTestContext context, TestServerContext server, String suffix) {
		look(context, CONNECTOR);
		server.runOnServer(s -> RateLimits.forget(player(s)));
		context.getInput().pressKey(ModKeyMappings.TERMINAL);
		context.waitForScreen(TerminalScreen.class);
		context.waitFor(minecraft -> connectorEntry(terminal(minecraft)) != null, 100);
		click(context, context.computeOnClient(minecraft -> terminal(minecraft).rowCenter(connectorEntry(terminal(minecraft)).blockId())));
		context.waitFor(minecraft -> terminal(minecraft).actionCenter("transfer_normal") != null, 100);
		shot(context, "ejection_10_menu_k_normal" + suffix);
		scrollToEject(context);
		int[] button = context.computeOnClient(minecraft -> terminal(minecraft).actionCenter("transfer_eject"));
		hover(context, button);
		context.waitTicks(3);
		Shots.take(context, "ejection_11_menu_k_survol" + suffix);
		click(context, button);
		status(context, ConnectorBlockEntity.STATUS_EJECT_ARMING);
		check(server.computeOnServer(s -> connector(s, CONNECTOR).transferMode() == TransferMode.EJECT), "mode Éjecter choisi au menu K");
		shot(context, "ejection_13_menu_k_armement" + suffix);
		status(context, ConnectorBlockEntity.STATUS_EJECT_IDLE);
		check(server.computeOnServer(s -> connector(s, CONNECTOR).ejectedItems()) == 0L, "rien détruit en changeant de mode");
		for (int scale : new int[] {1, 2, 3}) {
			scale(context, scale);
			shot(context, "ejection_12_menu_k_ejecter_echelle" + scale + suffix);
		}
		scale(context, 2);
		// Conteneur sous son seuil critique : l'état, coupé, se lit en entier au survol.
		construct(server, def -> new ConstructionState(def.criticalUnit() + 1, def.criticalIntegrity() - 1.0F));
		status(context, ConnectorBlockEntity.STATUS_EJECT_STORAGE);
		hover(context, context.computeOnClient(minecraft -> new int[] {(minecraft.getWindow().getGuiScaledWidth() - 400) / 2 + 210 + 30,
			(minecraft.getWindow().getGuiScaledHeight() - 226) / 2 + 33 + 17 + 4}));
		context.waitTicks(3);
		Shots.take(context, "ejection_14_menu_k_conteneur_abime" + suffix);
		construct(server, ConstructionRules::full);
		status(context, ConnectorBlockEntity.STATUS_EJECT_IDLE);
		close(context);
	}

	/** Éjecter est la dernière action du connecteur : la molette, sur la liste des actions, la fait venir. */
	private static void scrollToEject(ClientGameTestContext context) {
		hover(context, context.computeOnClient(minecraft -> terminal(minecraft).actionCenter("transfer_normal")));
		for (int i = 0; i < 20 && context.computeOnClient(minecraft -> terminal(minecraft).actionCenter("transfer_eject") == null); i++) {
			context.getInput().scroll(-1.0);
			context.waitTick();
		}
		check(context.computeOnClient(minecraft -> terminal(minecraft).actionCenter("transfer_eject") != null), "Éjecter atteint à la molette");
	}

	/** Attend que K affiche cet état du connecteur. */
	private static void status(ClientGameTestContext context, String key) {
		context.waitFor(minecraft -> connectorEntry(terminal(minecraft)).status().key().equals(key), 200);
	}

	/** État de construction du conteneur de la station. */
	private static void construct(TestServerContext server, Function<ConstructionDefinition, ConstructionState> state) {
		server.runOnServer(s -> ConstructionService.set(connector(s, CONNECTOR).gridContext(), CONNECTOR.west(),
			state.apply(ConstructionDefinitions.get(ModBlocks.SMALL_CARGO_CONTAINER))));
	}

	private static void settings(ClientGameTestContext context, TestServerContext server, String suffix) {
		server.runOnServer(s -> connector(s, CONNECTOR).setTransferMode(TransferMode.NORMAL));
		// Accroupi d'abord : les yeux descendent, la visée se fait ensuite.
		context.getInput().holdKey(options -> options.keyShift);
		context.waitTicks(5);
		look(context, CONNECTOR);
		context.getInput().pressKey(options -> options.keyUse);
		context.waitForScreen(BlockConfigScreen.class);
		context.getInput().releaseKey(options -> options.keyShift);
		context.waitFor(minecraft -> transferCenter(minecraft) != null, 100);
		hover(context, context.computeOnClient(ConnectorEjectClientGameTest::transferCenter));
		context.waitTicks(3);
		Shots.take(context, "ejection_20_reglage_survol" + suffix);
		server.runOnServer(s -> connector(s, CONNECTOR).setTransferMode(TransferMode.EJECT));
		context.waitTicks(30);
		shot(context, "ejection_21_reglage_ejecter" + suffix);
		close(context);
	}

	private static int[] transferCenter(Minecraft minecraft) {
		return minecraft.gui.screen() instanceof BlockConfigScreen screen ? screen.choiceFieldCenter(ConnectorBlockEntity.FIELD_TRANSFER_MODE) : null;
	}

	/** Minuterie : premier emplacement, cible « connecteur » (filtrée par son nom), puis la souris sur l'action Éjecter. */
	private static void actionList(ClientGameTestContext context, TestServerContext server, String suffix) {
		server.runOnServer(s -> connector(s, CONNECTOR).setCustomName("Ejecteur"));
		look(context, TIMER);
		context.getInput().pressKey(options -> options.keyUse);
		context.waitForScreen(TimerScreen.class);
		int container = context.computeOnClient(minecraft -> minecraft.player.containerMenu.containerId);
		context.waitFor(minecraft -> ClientTerminal.view(container).received(), 100);
		context.waitTicks(3);
		int[] origin = context.computeOnClient(minecraft -> new int[] {(minecraft.getWindow().getGuiScaledWidth() - 320) / 2,
			(minecraft.getWindow().getGuiScaledHeight() - 226) / 2});
		int editor = origin[1] + 68;
		click(context, new int[] {origin[0] + 60, editor + 12 + 5});
		click(context, new int[] {origin[0] + 60, editor + 18});
		context.getInput().typeChars("Ejecteur");
		context.waitTicks(2);
		click(context, new int[] {origin[0] + 40, editor + 27 + 5});
		// Actions communes d'abord, puis celles du connecteur dans l'ordre de leur déclaration : Éjecter est la dernière.
		for (int i = 0; i < 20; i++) {
			context.getInput().scroll(-1.0);
		}
		context.waitTicks(2);
		int row = lastActionRow();
		hover(context, new int[] {origin[0] + 60, editor + 13 + row * 11 + 5});
		context.waitTicks(3);
		Shots.take(context, "ejection_30_liste_actions" + suffix);
		close(context);
		server.runOnServer(s -> connector(s, CONNECTOR).setCustomName(""));
	}

	/** Rang de la dernière action du connecteur dans la liste affichée, défilée au plus bas. */
	private static int lastActionRow() {
		int actions = BlockActions.of(ModBlockEntities.CONNECTOR).size();
		int visible = (226 - 68 - 6 - 13) / 11;
		return Math.min(actions, visible) - 1;
	}

	private static TerminalScreen terminal(Minecraft minecraft) {
		if (!(minecraft.gui.screen() instanceof TerminalScreen screen)) {
			throw new AssertionError("terminal fermé : " + minecraft.gui.screen());
		}
		return screen;
	}

	private static TerminalEntry connectorEntry(TerminalScreen screen) {
		return ClientTerminal.view(screen.terminalContainerId()).entries().stream().filter(entry -> entry.block() == ModBlocks.CONNECTOR).findFirst()
			.orElse(null);
	}

	// --- Au sol ----------------------------------------------------------------------------------------------

	private static void onGround(ClientGameTestContext context, TestServerContext server) {
		context.runOnClient(minecraft -> HudVisibility.hide(minecraft, true));
		server.runOnServer(s -> connector(s, CONNECTOR).setTransferMode(TransferMode.EJECT));
		server.runCommand("tp @a 4.5 " + (GROUND + 1) + " -1.0 145 2");
		context.getInput().resizeWindow(1600, 900);
		context.waitTicks(ConnectorEject.ARM_TICKS + 5);
		check(flying(context).isEmpty(), "rien ne vole avant l'éjection");
		int most = eject(context, server, 60, s -> feed(s, CONNECTOR), "ejection_01_sol");
		check(most >= 10 && most <= MAX_PER_PORT, "objets en vol au plus : " + most);
		for (Vec3 at : flying(context)) {
			check(at.x > CONNECTOR.getX() + 0.5 && at.x < CONNECTOR.getX() + 14.0 && at.y > GROUND - 0.5 && at.y < CONNECTOR.getY() + 2.0,
				"objet ailleurs que devant le port : " + at);
		}
		noItems(context, server, CONNECTOR);
		vanish(context);
		long destroyed = server.computeOnServer(s -> connector(s, CONNECTOR).ejectedItems());
		SpaceCraft.LOGGER.info("[EjectionTest] au sol : {} objets détruits, {} montrés à la fois au plus", destroyed, most);
		check(destroyed > 3_000L, "débit plein : " + destroyed);

		particles(context, ParticleStatus.DECREASED);
		int fewer = eject(context, server, 60, s -> feed(s, CONNECTOR), null);
		vanish(context);
		particles(context, ParticleStatus.MINIMAL);
		int none = eject(context, server, 30, s -> feed(s, CONNECTOR), null);
		particles(context, ParticleStatus.ALL);
		SpaceCraft.LOGGER.info("[EjectionTest] particules réduites : {} au plus ; minimales : {}", fewer, none);
		check(fewer > 0 && fewer < most, "particules réduites : " + fewer + " au plus, contre " + most);
		check(none == 0, "particules minimales : rien, trouvé " + none);
		vanish(context);
	}

	private static void particles(ClientGameTestContext context, ParticleStatus status) {
		context.runOnClient(minecraft -> minecraft.options.particles().set(status));
	}

	/** Éjecte pendant {@code ticks} ticks ; renvoie le plus grand nombre d'objets en vol. Capture au milieu, facultative. */
	private static int eject(ClientGameTestContext context, TestServerContext server, int ticks, Consumer<MinecraftServer> feed, String shot) {
		int most = 0;
		for (int tick = 0; tick < ticks; tick++) {
			server.runOnServer(feed::accept);
			context.waitTick();
			most = Math.max(most, flying(context).size());
			if (tick == ticks - 1 && shot != null) {
				Shots.take(context, shot);
			}
		}
		return most;
	}

	private static List<Vec3> flying(ClientGameTestContext context) {
		return context.computeOnClient(minecraft -> EjectedItems.positions());
	}

	/** Plus rien n'est poussé : tout a disparu en moins de deux secondes et demie. */
	private static void vanish(ClientGameTestContext context) {
		context.waitTicks(50);
		check(flying(context).isEmpty(), "objets encore en vol : " + flying(context));
	}

	/** Aucune entité d'objet autour du port, ni sur le serveur, ni chez le client. */
	private static void noItems(ClientGameTestContext context, TestServerContext server, BlockPos port) {
		AABB area = new AABB(port).inflate(16.0);
		int onServer = server.computeOnServer(s -> s.overworld().getEntitiesOfClass(ItemEntity.class, area).size());
		int onClient = context.computeOnClient(minecraft -> minecraft.level.getEntitiesOfClass(ItemEntity.class, area).size());
		check(onServer == 0 && onClient == 0, "entités d'objets : " + onServer + " au serveur, " + onClient + " chez le client");
	}

	// --- Douze ports -----------------------------------------------------------------------------------------

	private static BlockPos port(int index) {
		return ROW.offset(0, 2 * (index / 6), 2 * (index % 6));
	}

	private static void manyPorts(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		for (int i = 0; i < PORTS; i++) {
			unit(server, port(i));
		}
		server.runOnServer(s -> {
			for (int i = 0; i < PORTS; i++) {
				connector(s, port(i)).setTransferMode(TransferMode.EJECT);
			}
		});
		server.runCommand("tp @a 70.5 " + (GROUND + 4) + " 6.5 125 10");
		context.waitTicks(ConnectorEject.ARM_TICKS + 10);
		world.getConnection().waitForChunksRender();
		int most = eject(context, server, 70, s -> {
			for (int i = 0; i < PORTS; i++) {
				feed(s, port(i));
			}
		}, "ejection_02_douze_ports");
		SpaceCraft.LOGGER.info("[EjectionTest] douze ports : {} objets montrés au plus", most);
		check(most > 100 && most <= MAX_TOTAL, "douze ports : " + most + " objets montrés au plus");
		vanish(context);
	}

	// --- Dans l'espace ---------------------------------------------------------------------------------------

	private static void inSpace(ClientGameTestContext context, TestServerContext server) {
		server.runCommand("spacecraft space @a");
		context.waitFor(minecraft -> minecraft.level != null && minecraft.level.dimension() == SpaceDimensions.SPACE, 600);
		server.runCommand("gamemode spectator @a");
		server.runCommand("execute in spacecraft:space run tp @a 8.5 1500 7.5 155 8");
		context.waitTicks(40);
		int id = server.computeOnServer(s -> {
			ServerLevel space = s.getLevel(SpaceDimensions.SPACE);
			ShipBlockStorage storage = new ShipBlockStorage();
			storage.setBlockState(BlockPos.ZERO, ModBlocks.CONNECTOR.defaultBlockState().setValue(SEBlock.FACING, Direction.SOUTH));
			storage.setBlockState(new BlockPos(0, 0, -1), ModBlocks.SMALL_CARGO_CONTAINER.defaultBlockState());
			for (int x = -3; x <= 3; x++) {
				for (int z = -3; z <= -1; z++) {
					if (x != 0 || z != -1) {
						storage.setBlockState(new BlockPos(x, 0, z), ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
					}
				}
			}
			ShipEntity ship = ShipEntity.create(space, storage, new BlockPos(-8, 1500, 0));
			if (!space.addFreshEntity(ship)) {
				throw new AssertionError("vaisseau refusé");
			}
			return ship.getId();
		});
		context.waitFor(minecraft -> minecraft.level.getEntity(id) instanceof ShipEntity, 200);
		context.waitTicks(5);
		server.runOnServer(s -> {
			ShipEntity ship = ship(s, id);
			fill(ThrusterEffectsClientGameTest.hosted(ship, new BlockPos(0, 0, -1), CargoContainerBlockEntity.class));
			ThrusterEffectsClientGameTest.hosted(ship, BlockPos.ZERO, ConnectorBlockEntity.class).setTransferMode(TransferMode.EJECT);
		});
		context.waitTicks(ConnectorEject.ARM_TICKS + 2);
		// 6 m/s vers l'est, en travers du port : 0,3 bloc par tick.
		Consumer<MinecraftServer> push = s -> {
			ShipEntity ship = ship(s, id);
			ship.setVelocity(new Vector3d(6.0, 0.0, 0.0));
			push(ship.blockEntityHost().grid().conveyorNetwork(BlockPos.ZERO));
		};
		int most = eject(context, server, 45, push, "ejection_03_espace");
		check(most >= 10 && most <= MAX_PER_PORT, "dans l'espace, objets en vol au plus : " + most);
		// La dernière annonce finie (dix ticks), l'objet le plus récent garde la vitesse du vaisseau, s'éloigne du port vers le sud et ne
		// tombe pas.
		context.waitTicks(12);
		List<Vec3> before = flying(context);
		context.waitTicks(5);
		List<Vec3> after = flying(context);
		check(!before.isEmpty() && !after.isEmpty(), "objets encore en vol");
		Vec3 step = after.getLast().subtract(before.getLast()).scale(0.2);
		SpaceCraft.LOGGER.info("[EjectionTest] dans l'espace, déplacement par tick : {}", step);
		check(Math.abs(step.x - 0.3) < 0.08 && step.z > 0.15 && step.z < 0.3 && Math.abs(step.y) < 0.05, "dérive avec le vaisseau : " + step);
		vanish(context);
		server.runOnServer(s -> ship(s, id).discard());
		context.getInput().resizeWindow(854, 480);
	}

	private static ShipEntity ship(MinecraftServer server, int id) {
		return ShipManager.get(server.getLevel(SpaceDimensions.SPACE)).byId(id);
	}

	// --- Outils ----------------------------------------------------------------------------------------------

	private static String pos(BlockPos pos) {
		return pos.getX() + " " + pos.getY() + " " + pos.getZ();
	}

	private static ServerPlayer player(MinecraftServer server) {
		return server.getPlayerList().getPlayers().getFirst();
	}

	private static void check(boolean condition, String message) {
		if (!condition) {
			throw new AssertionError(message);
		}
	}

	private static void look(ClientGameTestContext context, BlockPos target) {
		context.getInput().lookAt(target);
		context.waitTicks(2);
	}

	private static void close(ClientGameTestContext context) {
		context.runOnClient(minecraft -> minecraft.player.closeContainer());
		context.waitTicks(5);
	}

	private static void scale(ClientGameTestContext context, int scale) {
		context.runOnClient(minecraft -> {
			minecraft.options.guiScale().set(scale);
			minecraft.resizeGui();
		});
		context.waitTicks(3);
	}

	private static void click(ClientGameTestContext context, int[] point) {
		hover(context, point);
		context.getInput().pressMouse(GLFW.GLFW_MOUSE_BUTTON_LEFT);
		context.waitTicks(2);
	}

	/** Curseur au milieu du pixel d'interface {@code point}, sans clic. */
	private static void hover(ClientGameTestContext context, int[] point) {
		double[] window = context.computeOnClient(minecraft -> new double[] {
			(point[0] + 0.5) * minecraft.getWindow().getScreenWidth() / minecraft.getWindow().getGuiScaledWidth(),
			(point[1] + 0.5) * minecraft.getWindow().getScreenHeight() / minecraft.getWindow().getGuiScaledHeight()});
		context.getInput().setCursorPos(window[0], window[1]);
		context.waitTick();
	}

	/** Capture, curseur écarté. */
	private static void shot(ClientGameTestContext context, String name) {
		hover(context, new int[] {0, 0});
		context.waitTicks(3);
		Shots.take(context, name);
	}

	/** Change la langue du client et attend la fin du rechargement, écran de chargement parti (il avale les clics). */
	private static void setLanguage(ClientGameTestContext context, String code) {
		if (context.computeOnClient(minecraft -> minecraft.getLanguageManager().getSelected().equals(code))) {
			return;
		}
		AtomicReference<CompletableFuture<Void>> reload = new AtomicReference<>();
		context.runOnClient(minecraft -> {
			minecraft.getLanguageManager().setSelected(code);
			minecraft.options.languageCode = code;
			reload.set(minecraft.reloadResourcePacks());
		});
		context.waitFor(minecraft -> reload.get().isDone() && minecraft.gui.overlay() == null, 1200);
		context.waitTicks(3);
	}
}
