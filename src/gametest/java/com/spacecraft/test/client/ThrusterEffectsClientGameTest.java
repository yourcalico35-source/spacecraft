package com.spacecraft.test.client;

import com.spacecraft.SpaceCraft;
import com.spacecraft.client.render.ship.AtmosphericRotorRenderer;
import com.spacecraft.client.render.ship.ShipMesh;
import com.spacecraft.client.render.ship.ShipRenderState;
import com.spacecraft.client.render.ship.ShipSectionMesh;
import com.spacecraft.client.render.ship.ThrusterEffects;
import com.spacecraft.client.render.ship.ThrusterPlumeRenderer;
import com.spacecraft.client.ship.ClientShipPrediction;
import com.spacecraft.client.ship.ClientShipState;
import com.spacecraft.client.ship.ClientThrust;
import com.spacecraft.client.ship.ThrusterSparks;
import com.spacecraft.content.block.multicell.Footprint;
import com.spacecraft.content.block.ship.FootprintThrusterBlock;
import com.spacecraft.content.block.ship.ThrusterAnchors;
import com.spacecraft.content.block.ship.ThrusterType;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.content.blockentity.life.GasTankBlockEntity;
import com.spacecraft.grid.gas.GasType;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.ShipSettings;
import com.spacecraft.ship.control.PilotInput;
import com.spacecraft.ship.grid.ShipBlockEntityHost;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.ship.thrust.PlumeGeometry;
import com.spacecraft.ship.thrust.ThrusterIndex;
import com.spacecraft.space.SpaceDimensions;
import com.spacecraft.test.Cockpits;
import com.spacecraft.test.FootprintThrusters;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import javax.imageio.ImageIO;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Quaterniond;
import org.joml.Vector3d;

/**
 * Effets de poussée côté client (THRUSTER_EFFECTS_DESIGN §11 ; captures {@code plume_NN_*} dans build/run/clientGameTest/screenshots,
 * préfixe {@code compat_} avec {@code -PwithCompatMods=sodium,iris}). Propulseurs à empreinte posés tuyère au sud, dos (case
 * principale) contre la coque : petits de 1×1×2 (ionique, hydrogène, atmosphérique) et les trois gros (grand atmosphérique 2×2×4,
 * gros ionique 3×2×4, gros hydrogène 4×3×4). Les caméras visent les ancres déclarées ({@link ThrusterAnchors} : centre de la bouche,
 * flamme blanche des atmosphériques comprise). Les vaisseaux d'essai poussent contre un mur de blindage posé dans le monde devant
 * eux : ils gardent la commande voulue sans partir (commande = consigne, comme le serveur l'alloue). Atmosphériques retournés
 * (THRUSTER_DAMAGE_DESIGN §4) : leur
 * hélice est dans la case du fond, contre la coque, donc cachée ; elle tourne toujours (mesurée) et la flamme blanche sort du dos rond.
 *
 * <ol>
 *   <li>Overworld en plein jour : station (rien, rotor fixe), petit puis grand atmosphérique au repos et à pleine poussée (hélice :
 *       deux mesures à 2 ticks d'écart, angle proportionnel à l'intensité et à l'ωmax déclaré, aucun remaillage, rotor absent du
 *       maillage et redessiné ; flamme blanche dessinée), petit et gros hydrogène lisibles en plein jour, ionique au sol (court),
 *       brouillard lointain, élagage (coque hors champ, panache dans le champ), flamme blanche comparée à l'ionique et à
 *       l'hydrogène de jour et de nuit (luminance de la bouche nettement plus forte qu'à poussée nulle), 64 atmosphériques allumés
 *       (performance sur 200 images, aucune particule), pilote (flamme au tick de l'entrée) puis observateur (prédiction coupée :
 *       allumage et extinction à ±1 tick de l'accélération affichée).</li>
 *   <li>Espace : ionique à 0, 50, 100 % de profil et de dos, hydrogène à 100 %, planche côte à côte, batterie vide, H2 vide et
 *       propulseur arrêté (rien sur eux), atmosphériques arrêtés (ni rotation ni flamme blanche), gros ionique, gros hydrogène et grand
 *       atmosphérique à pleine commande, vaisseau de 64 propulseurs (performance sur 200 images), solidarité à 100 m/s et π rad/s,
 *       masque de profondeur après rétablissement, 10 s de poussée en boucle sans remaillage.</li>
 * </ol>
 */
public class ThrusterEffectsClientGameTest implements FabricClientGameTest {
	private static final int GROUND = -60;
	private static final String TAG = "[ThrusterEffects]";
	/** Commande imposée par vaisseau (identifiant d'entité), appliquée à chaque fin de tick serveur : comme un pilote qui tient. */
	private static final Map<Integer, PilotInput> DRIVEN = new ConcurrentHashMap<>();
	private static boolean driverRegistered;
	private static final PilotInput FULL = new PilotInput(0, 0, 1, 0, 0, 0);
	private static final PilotInput HALF = new PilotInput(0, 0, 0.5F, 0, 0, 0);
	/** Extraction des hélices d'un vaisseau au repos en jeu : seuil d'échec de la médiane (µs ; mesuré vers 14 µs, code peu compilé). */
	private static final double ROTOR_EXTRACT_LIMIT_MICROS = 100.0;

	// --- Overworld ---------------------------------------------------------------------------------------------
	/** Station : mur d'armure et trois propulseurs sur sa face sud (ionique, hydrogène, atmosphérique). */
	static final BlockPos STATION = new BlockPos(0, GROUND, 30);
	/** Vaisseaux de l'overworld (avant au nord, contre un mur en z = origine). */
	static final BlockPos ATMO_SHIP = new BlockPos(14, GROUND + 4, 30);
	static final BlockPos DAY_SHIP = new BlockPos(28, GROUND + 4, 30);
	static final BlockPos GROUND_ION = new BlockPos(42, GROUND + 4, 30);
	/** Gros hydrogène en plein jour et grand atmosphérique (rotor), même rangée. */
	static final BlockPos LARGE_DAY_SHIP = new BlockPos(56, GROUND + 4, 30);
	static final BlockPos LARGE_ATMO_SHIP = new BlockPos(72, GROUND + 4, 30);
	/**
	 * Plan des bouches des petits propulseurs dans le repère local des vaisseaux d'essai : dos en z = 2, avant en z = 3, face avant
	 * en z = 4 (les bouches déclarées sont quelques pixels en retrait).
	 */
	static final double NOZZLE_PLANE = 4.0;
	/** Vaisseau du pilote, en vol libre au-dessus de tout. */
	static final BlockPos PILOT_SHIP = new BlockPos(0, GROUND + 40, 80);
	/** Comparaison des flammes ({@link #flameComparisonShip}) : petits ionique, hydrogène et atmosphérique, grand atmosphérique. */
	static final BlockPos FLAME_SHIP = new BlockPos(-40, GROUND + 4, 30);
	/** Vaisseau de 64 petits atmosphériques allumés (performance de la flamme blanche, voile compris). */
	static final BlockPos ATMO_FLEET_SHIP = new BlockPos(-80, GROUND + 4, 30);
	/**
	 * Hausse minimale de la luminance moyenne (0–255) de la boîte de la bouche du petit atmosphérique, de la poussée nulle à la pleine
	 * poussée (§8.3 de THRUSTER_DAMAGE_DESIGN : « nettement »), de jour et de nuit.
	 */
	private static final double WHITE_FLAME_MIN_GAIN = 20.0;

	@Override
	public void runTest(ClientGameTestContext context) {
		if (!ClientTestFilter.enabled(this)) {
			return;
		}
		registerDriver();
		boolean gravity = ShipSettings.gravityEnabled;
		ShipSettings.gravityEnabled = false;
		double fadeIn = context.computeOnClient(minecraft -> minecraft.options.chunkSectionFadeInTime().get());
		context.runOnClient(minecraft -> {
			HudVisibility.hide(minecraft, true);
			minecraft.options.chunkSectionFadeInTime().set(0.0);
		});
		try (TestSingleplayerContext world = context.worldBuilder().create()) {
			TestServerContext server = world.getServer();
			server.runCommand("time set noon");
			server.runCommand("weather clear");
			server.runCommand("gamerule advance_time false");
			server.runCommand("gamemode spectator @a");
			world.getConnection().waitForChunksRender();
			overworld(context, world, server);
			space(context, world, server);
		} finally {
			dimension = Level.OVERWORLD;
			DRIVEN.clear();
			ShipSettings.gravityEnabled = gravity;
			ClientShipPrediction.setEnabled(true);
			ThrusterEffects.setProbeDepthMask(false);
			ThrusterPlumeRenderer.setSolidityProbe(false);
			context.runOnClient(minecraft -> {
				HudVisibility.hide(minecraft, false);
				minecraft.options.chunkSectionFadeInTime().set(fadeIn);
			});
		}
	}

	/**
	 * Inscrit, une fois par client, le pilote des tests ({@link #drive}) : à chaque fin de tick serveur, la commande imposée de chaque
	 * vaisseau. Partagé avec le test des sons de propulseurs.
	 */
	static void registerDriver() {
		if (driverRegistered) {
			return;
		}
		driverRegistered = true;
		ServerTickEvents.END_SERVER_TICK.register(server -> {
			if (DRIVEN.isEmpty()) {
				return;
			}
			for (ServerLevel level : server.getAllLevels()) {
				for (Map.Entry<Integer, PilotInput> entry : DRIVEN.entrySet()) {
					if (level.getEntity(entry.getKey()) instanceof ShipEntity ship && !ship.isRemoved()) {
						ship.applyPilotInput(entry.getValue(), false);
					}
				}
			}
		});
	}

	// --- Construction ---------------------------------------------------------------------------------------

	/** Famille des propulseurs d'un vaisseau d'essai. */
	enum Kind {
		ION, HYDROGEN, ATMOSPHERIC, MIXED
	}

	/**
	 * Vaisseau d'essai (repère local) : avant au nord en z = 1, contre le mur ; poste, batterie, gyroscope, réservoir d'H2 ; propulseurs
	 * de 1×1×2 à l'arrière, tuyère au sud (dos en z = 2, avant en z = 3), {@code cluster} × {@code cluster} pour l'ionique et
	 * l'hydrogène (réservoir dans la coque derrière chaque colonne d'hydrogène).
	 */
	static ShipBlockStorage testShip(Kind kind, int cluster) {
		ShipBlockStorage storage = new ShipBlockStorage();
		int width = Math.max(3, cluster);
		for (int x = 0; x < width; x++) {
			for (int y = 0; y < cluster + 1; y++) {
				storage.setBlockState(new BlockPos(x, y, 1), ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
			}
		}
		// Poste de 6 cases : siège en z = 2, nez dans la rangée avant (z = 1, contre le mur), masse arrière en z = 3 ; au-dessus des
		// propulseurs.
		Cockpits.put(storage, new BlockPos(1, cluster + 1, 2), Direction.NORTH);
		storage.setBlockState(new BlockPos(0, cluster + 1, 1), ModBlocks.BATTERY.defaultBlockState());
		storage.setBlockState(new BlockPos(2, cluster + 1, 1), ModBlocks.GYROSCOPE.defaultBlockState());
		switch (kind) {
			case ATMOSPHERIC -> {
				if (cluster == 1) {
					FootprintThrusters.put(storage, ModBlocks.ATMOSPHERIC_THRUSTER, SMALL_ATMO_MAIN, Direction.SOUTH);
				} else {
					for (int x = 0; x < cluster; x++) {
						for (int y = 0; y < cluster; y++) {
							FootprintThrusters.put(storage, ModBlocks.ATMOSPHERIC_THRUSTER, new BlockPos(x, y, 2), Direction.SOUTH);
						}
					}
				}
			}
			case ION, HYDROGEN, MIXED -> {
				for (int x = 0; x < cluster; x++) {
					boolean hydrogen = kind == Kind.HYDROGEN || kind == Kind.MIXED && x % 2 == 1;
					if (hydrogen) {
						// Réservoir dans la coque, contre le port du dos du propulseur du bas ; les autres de la colonne se relient par
						// les ports du dessus et du dessous de leurs dos (case principale).
						storage.setBlockState(new BlockPos(x, 0, 1), ModBlocks.HYDROGEN_TANK.defaultBlockState());
					}
					for (int y = 0; y < cluster; y++) {
						FootprintThrusters.put(storage, hydrogen ? ModBlocks.HYDROGEN_THRUSTER : ModBlocks.ION_THRUSTER, new BlockPos(x, y, 2),
							Direction.SOUTH);
					}
				}
			}
		}
		// Énergie : 0,45 MW par propulseur ionique, 1 MW par batterie ; une rangée de batteries en plus au-dessus du poste si besoin
		// (le gros vaisseau de 64 propulseurs a les siennes dans sa coque).
		int ions = 0;
		for (BlockPos pos : BlockPos.betweenClosed(0, 0, 2, cluster, cluster, 2)) {
			if (storage.getBlockState(pos).is(ModBlocks.ION_THRUSTER)) {
				ions++;
			}
		}
		int extra = cluster > 4 ? 0 : (int) Math.ceil(ions * 0.45 + 0.1) - 1;
		// En sautant le pare-brise du poste (1, cluster + 2, 1).
		for (int i = 0, x = 0; i < extra; x++) {
			BlockPos pos = new BlockPos(x, cluster + 2, 1);
			if (storage.getBlockState(pos).isAir()) {
				storage.setBlockState(pos, ModBlocks.BATTERY.defaultBlockState());
				i++;
			}
		}
		return storage;
	}

	/** Case principale (dos) du petit atmosphérique du vaisseau d'essai. */
	static final BlockPos SMALL_ATMO_MAIN = new BlockPos(1, 0, 2);

	/**
	 * Case principale d'un gros propulseur du vaisseau d'essai {@link #largeShip} : tuyère au sud, dos en z = 2, coin minimal de
	 * l'empreinte en x = 0, y = 0.
	 */
	static BlockPos largeMain(Block block) {
		int minX = Integer.MAX_VALUE;
		int minY = Integer.MAX_VALUE;
		int minZ = Integer.MAX_VALUE;
		for (BlockPos cell : FootprintThrusters.cells(block, BlockPos.ZERO, Direction.SOUTH)) {
			minX = Math.min(minX, cell.getX());
			minY = Math.min(minY, cell.getY());
			minZ = Math.min(minZ, cell.getZ());
		}
		return new BlockPos(-minX, -minY, 2 - minZ);
	}

	/**
	 * Vaisseau d'essai d'un gros propulseur (repère local), sur le modèle de {@link #testShip} : plaque d'armure en z = 1 sur toute la
	 * section du propulseur (3 de large au moins) et une rangée au-dessus, poste, batterie et gyroscope sur la plaque, batteries en
	 * plus pour la puissance de la définition du bloc (1 MW chacune) ; propulseur tuyère au sud, dos contre la plaque
	 * ({@link #largeMain}) ; hydrogène : réservoir dans la plaque, contre le port du dos de la case principale.
	 */
	static ShipBlockStorage largeShip(Block block) {
		FootprintThrusterBlock thruster = FootprintThrusters.block(block);
		Footprint footprint = thruster.spec().footprint();
		int height = footprint.sizeY();
		int width = largeWidth(block);
		ShipBlockStorage storage = new ShipBlockStorage();
		for (int x = 0; x < width; x++) {
			for (int y = 0; y < height + 1; y++) {
				storage.setBlockState(new BlockPos(x, y, 1), ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
			}
		}
		BlockPos main = largeMain(block);
		FootprintThrusters.put(storage, block, main, Direction.SOUTH);
		if (thruster.type().usesHydrogen()) {
			storage.setBlockState(main.north(), ModBlocks.HYDROGEN_TANK.defaultBlockState());
		}
		// Comme testShip : siège en z = 2, nez et pare-brise dans la rangée avant (z = 1).
		Cockpits.put(storage, new BlockPos(1, height + 1, 2), Direction.NORTH);
		storage.setBlockState(new BlockPos(0, height + 1, 1), ModBlocks.BATTERY.defaultBlockState());
		storage.setBlockState(new BlockPos(2, height + 1, 1), ModBlocks.GYROSCOPE.defaultBlockState());
		int extra = (int) Math.ceil(thruster.definition().maxPowerMW() + 0.1) - 1;
		// Batteries en plus dans la rangée z = 1 au-dessus, en sautant le pare-brise du poste de 6 cases (1, height + 2, 1).
		for (int i = 0, slot = 0; i < extra; slot++) {
			BlockPos pos = new BlockPos(slot % width, height + 2 + slot / width, 1);
			if (storage.getBlockState(pos).isAir()) {
				storage.setBlockState(pos, ModBlocks.BATTERY.defaultBlockState());
				i++;
			}
		}
		return storage;
	}

	private static int largeWidth(Block block) {
		return Math.max(3, FootprintThrusters.footprint(block).sizeX());
	}

	/** Hauteur (blocs) du vaisseau d'essai d'un gros propulseur, batteries comprises. */
	private static int largeHeight(Block block) {
		int extra = (int) Math.ceil(FootprintThrusters.block(block).definition().maxPowerMW() + 0.1) - 1;
		return FootprintThrusters.footprint(block).sizeY() + 2 + (extra + largeWidth(block) - 1) / largeWidth(block);
	}

	/** Gros propulseur contre son mur, dans {@code dimension}. */
	static int walledLargeShip(TestServerContext server, ResourceKey<Level> dimension, Block block, BlockPos origin) {
		wall(server, dimension, origin, largeWidth(block), largeHeight(block));
		return spawn(server, dimension, largeShip(block), origin, ship -> {
		});
	}

	/** Ancres (repère local) du propulseur {@code block} de case principale {@code main}, tuyère au sud. */
	static ThrusterAnchors.Resolved anchors(Block block, BlockPos main) {
		return ThrusterAnchors.resolve(FootprintThrusters.state(block, Direction.SOUTH), main);
	}

	/** Centre de la première bouche déclarée, en monde, d'un propulseur d'un vaisseau d'essai posé en {@code origin}. */
	static Vec3 mouth(BlockPos origin, Block block, BlockPos main) {
		ThrusterAnchors.Mouth mouth = anchors(block, main).mouths().getFirst();
		return center(origin, mouth.x(), mouth.y(), mouth.z());
	}

	/**
	 * Vaisseau de comparaison des flammes (repère local), sur le modèle de {@link #testShip} : plaque d'armure en z = 1 (10 de large,
	 * 3 de haut), poste, gyroscope et 5 batteries au-dessus ; tuyères au sud, dos contre la plaque : petit ionique en x = 0, petit
	 * hydrogène en x = 2 (réservoir dans la plaque, derrière lui), petit atmosphérique en x = {@value #FLAME_SMALL_ATMO_X}, grand
	 * atmosphérique en x 7 à 8 (deux cases d'écart : place pour les caméras entre les deux atmosphériques).
	 */
	static ShipBlockStorage flameComparisonShip() {
		ShipBlockStorage storage = new ShipBlockStorage();
		for (int x = 0; x < FLAME_SHIP_WIDTH; x++) {
			for (int y = 0; y < 3; y++) {
				storage.setBlockState(new BlockPos(x, y, 1), ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
			}
		}
		// Comme testShip : siège en z = 2, nez dans la plaque avant (z = 1).
		Cockpits.put(storage, new BlockPos(1, 3, 2), Direction.NORTH);
		storage.setBlockState(new BlockPos(2, 3, 1), ModBlocks.GYROSCOPE.defaultBlockState());
		for (int x : new int[] {0, 3, 4, 5, 6}) {
			storage.setBlockState(new BlockPos(x, 3, 1), ModBlocks.BATTERY.defaultBlockState());
		}
		storage.setBlockState(new BlockPos(2, 0, 1), ModBlocks.HYDROGEN_TANK.defaultBlockState());
		FootprintThrusters.put(storage, ModBlocks.ION_THRUSTER, FLAME_ION_MAIN, Direction.SOUTH);
		FootprintThrusters.put(storage, ModBlocks.HYDROGEN_THRUSTER, FLAME_H2_MAIN, Direction.SOUTH);
		FootprintThrusters.put(storage, ModBlocks.ATMOSPHERIC_THRUSTER, FLAME_SMALL_ATMO_MAIN, Direction.SOUTH);
		FootprintThrusters.put(storage, ModBlocks.LARGE_ATMOSPHERIC_THRUSTER, flameLargeAtmoMain(), Direction.SOUTH);
		return storage;
	}

	static final int FLAME_SHIP_WIDTH = 10;
	static final int FLAME_SMALL_ATMO_X = 4;
	static final BlockPos FLAME_ION_MAIN = new BlockPos(0, 0, 2);
	static final BlockPos FLAME_H2_MAIN = new BlockPos(2, 0, 2);
	static final BlockPos FLAME_SMALL_ATMO_MAIN = new BlockPos(FLAME_SMALL_ATMO_X, 0, 2);

	/** Case principale du grand atmosphérique du vaisseau de comparaison : empreinte en x 7 à 8, y 0 à 1, z 2 à 5. */
	static BlockPos flameLargeAtmoMain() {
		return largeMain(ModBlocks.LARGE_ATMOSPHERIC_THRUSTER).offset(7, 0, 0);
	}

	/** Vaisseau créé dans {@code dimension} en {@code origin} (coin local 0, 0, 0), batteries pleines, réservoirs pleins, éveillé. */
	static int spawn(TestServerContext server, ResourceKey<Level> dimension, ShipBlockStorage storage, BlockPos origin, Consumer<ShipEntity> setup) {
		return server.computeOnServer(s -> {
			ServerLevel level = s.getLevel(dimension);
			ShipEntity ship = ShipEntity.create(level, storage, origin);
			if (!level.addFreshEntity(ship)) {
				throw new AssertionError("vaisseau refusé en " + origin.toShortString());
			}
			ShipBlockEntityHost host = ship.blockEntityHost();
			host.ensureLoaded();
			for (SEBlockEntity blockEntity : host.blockEntities()) {
				if (blockEntity instanceof BatteryBlockEntity battery) {
					battery.setStored(battery.capacity());
				} else if (blockEntity instanceof GasTankBlockEntity tank && tank.gas() == GasType.HYDROGEN) {
					tank.setGasAmount(GasType.HYDROGEN, tank.capacity());
				}
			}
			ship.wakeUp();
			setup.accept(ship);
			return ship.getId();
		});
	}

	/** Mur de blindage léger (monde) de {@code w} × {@code h} en z = {@code origin.z}, à partir de {@code origin.x - 1}, {@code origin.y - 1}. */
	static void wall(TestServerContext server, ResourceKey<Level> dimension, BlockPos origin, int w, int h) {
		server.runOnServer(s -> {
			ServerLevel level = s.getLevel(dimension);
			for (int x = -1; x < w + 1; x++) {
				for (int y = -1; y < h + 1; y++) {
					level.setBlockAndUpdate(origin.offset(x, y, 0), ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
				}
			}
		});
	}

	/** Vaisseau d'essai contre son mur, dans {@code dimension}. */
	static int walledShip(TestServerContext server, ResourceKey<Level> dimension, Kind kind, int cluster, BlockPos origin, Consumer<ShipEntity> setup) {
		int width = Math.max(3, cluster);
		wall(server, dimension, origin, width, cluster + 3);
		return spawn(server, dimension, testShip(kind, cluster), origin, setup);
	}

	static <T extends SEBlockEntity> T hosted(ShipEntity ship, BlockPos local, Class<T> type) {
		SEBlockEntity blockEntity = ship.blockEntityHost().get(local);
		if (!type.isInstance(blockEntity)) {
			throw new AssertionError(type.getSimpleName() + " absente en " + local.toShortString() + " : " + blockEntity);
		}
		return type.cast(blockEntity);
	}

	static void drive(int shipId, PilotInput input) {
		if (input == null) {
			DRIVEN.remove(shipId);
		} else {
			DRIVEN.put(shipId, input);
		}
	}

	static void stop(int shipId) {
		DRIVEN.put(shipId, PilotInput.ZERO);
	}

	/** Effets de poussée côté client d'un vaisseau (attendus : il existe). */
	static ClientThrust.Ship thrustOf(Minecraft minecraft, int shipId) {
		ClientThrust.Ship thrust = ClientThrust.of(shipId);
		if (thrust == null) {
			throw new AssertionError("aucun effet de poussée côté client pour le vaisseau " + shipId);
		}
		return thrust;
	}

	/** Plus forte intensité lissée (fin du tick) des propulseurs de la famille {@code type} du vaisseau. */
	static double intensity(ClientGameTestContext context, int shipId, ThrusterType type) {
		return context.computeOnClient(minecraft -> {
			ClientThrust.Ship thrust = ClientThrust.of(shipId);
			if (thrust == null) {
				return 0.0;
			}
			double max = 0.0;
			for (ThrusterIndex.Entry entry : thrust.index.entries()) {
				if (entry.type() == type) {
					max = Math.max(max, thrust.currentIntensity(entry));
				}
			}
			return max;
		});
	}

	static void shot(ClientGameTestContext context, TestSingleplayerContext world, String name) {
		context.waitTicks(3);
		world.getConnection().waitForChunksRender();
		Shots.take(context, name);
	}

	static void check(boolean condition, String message) {
		if (!condition) {
			throw new AssertionError(message);
		}
	}

	static Vec3 center(BlockPos origin, double dx, double dy, double dz) {
		return new Vec3(origin.getX() + dx, origin.getY() + dy, origin.getZ() + dz);
	}

	// --- Overworld ----------------------------------------------------------------------------------------------

	private static void overworld(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		ResourceKey<Level> overworld = Level.OVERWORLD;
		station(context, world, server);
		int atmo = walledShip(server, overworld, Kind.ATMOSPHERIC, 1, ATMO_SHIP, ship -> {
		});
		int day = walledShip(server, overworld, Kind.HYDROGEN, 2, DAY_SHIP, ship -> {
		});
		int groundIon = walledShip(server, overworld, Kind.ION, 2, GROUND_ION, ship -> {
		});
		int largeDay = walledLargeShip(server, overworld, ModBlocks.LARGE_HYDROGEN_THRUSTER, LARGE_DAY_SHIP);
		int largeAtmo = walledLargeShip(server, overworld, ModBlocks.LARGE_ATMOSPHERIC_THRUSTER, LARGE_ATMO_SHIP);
		context.waitTicks(10);

		Block small = ModBlocks.ATMOSPHERIC_THRUSTER;
		rotor(context, world, server, atmo, small, mouth(ATMO_SHIP, small, SMALL_ATMO_MAIN), 1.0, true, "plume_02_atmospherique_repos",
			"plume_03_atmospherique_flamme_blanche_a", "plume_04_atmospherique_flamme_blanche_b");
		Block large = ModBlocks.LARGE_ATMOSPHERIC_THRUSTER;
		rotor(context, world, server, largeAtmo, large, mouth(LARGE_ATMO_SHIP, large, largeMain(large)), 2.0, false,
			"plume_05_grand_atmospherique_repos", "plume_06_grand_atmospherique_flamme_blanche_a", "plume_07_grand_atmospherique_flamme_blanche_b");

		// Hydrogène en plein jour et ionique au sol (efficacité 30 %), à pleine poussée.
		drive(day, FULL);
		drive(groundIon, FULL);
		context.waitTicks(30);
		Vec3 dayNozzle = center(DAY_SHIP, 1.0, 1.0, NOZZLE_PLANE);
		look(server, dayNozzle.add(4.5, 1.6, 2.8), dayNozzle.add(0.0, 0.0, 1.2));
		shot(context, world, "plume_10_hydrogene_plein_jour");
		look(server, dayNozzle.add(-3.0, 1.2, 6.5), dayNozzle);
		shot(context, world, "plume_11_hydrogene_plein_jour_dos");
		double groundIonIntensity = intensity(context, groundIon, ThrusterType.ION);
		double dayH2 = intensity(context, day, ThrusterType.HYDROGEN);
		SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "%s au sol : ionique %.3f (efficacité 0,3 attendue), hydrogène %.3f", TAG, groundIonIntensity,
			dayH2));
		check(Math.abs(groundIonIntensity - 0.3) < 0.03, "ionique au sol : intensité " + groundIonIntensity + " au lieu de 0,3");
		check(dayH2 > 0.95, "hydrogène au sol : intensité " + dayH2);
		Vec3 ionNozzle = center(GROUND_ION, 1.0, 1.0, NOZZLE_PLANE);
		look(server, ionNozzle.add(4.5, 1.6, 2.8), ionNozzle.add(0.0, 0.0, 1.0));
		shot(context, world, "plume_12_ionique_au_sol_court");
		stop(groundIon);

		// Gros hydrogène en plein jour, à pleine poussée (jet d'environ 12 blocs).
		drive(largeDay, FULL);
		context.waitTicks(30);
		Block largeH2 = ModBlocks.LARGE_HYDROGEN_THRUSTER;
		Vec3 largeNozzle = mouth(LARGE_DAY_SHIP, largeH2, largeMain(largeH2));
		look(server, largeNozzle.add(13.0, 3.5, 7.5), largeNozzle.add(0.0, 0.0, 5.0));
		shot(context, world, "plume_15_gros_hydrogene_plein_jour");
		look(server, largeNozzle.add(-6.0, 3.2, 15.0), largeNozzle.add(0.0, 0.0, 2.0));
		shot(context, world, "plume_16_gros_hydrogene_plein_jour_dos");
		double largeDayH2 = intensity(context, largeDay, ThrusterType.HYDROGEN);
		SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "%s au sol : gros hydrogène %.3f", TAG, largeDayH2));
		check(largeDayH2 > 0.95, "gros hydrogène au sol : intensité " + largeDayH2);
		stop(largeDay);

		culling(context, world, server, day);
		// Brouillard lointain : distance de vue réduite à 2 tronçons (brouillard de 28 à 32 blocs), panache hydrogène vu à 30 blocs.
		int renderDistance = context.computeOnClient(minecraft -> minecraft.options.renderDistance().get());
		context.runOnClient(minecraft -> minecraft.options.renderDistance().set(2));
		try {
			look(server, dayNozzle.add(21.0, 5.0, 20.8), dayNozzle.add(0.0, 0.0, 1.0));
			context.waitTicks(10);
			shot(context, world, "plume_13_brouillard_lointain");
		} finally {
			context.runOnClient(minecraft -> minecraft.options.renderDistance().set(renderDistance));
		}
		context.waitTicks(10);
		world.getConnection().waitForChunksRender();
		stop(day);
		stop(groundIon);

		whiteFlame(context, world, server);
		atmosphericFleet(context, world, server);
		pilot(context, world, server);
	}

	/**
	 * Station : mur d'armure, trois propulseurs posés dos contre sa face sud (la case principale pose l'avant, {@code onPlace}) ; rien
	 * ne pousse, le rotor reste celui du modèle.
	 */
	private static void station(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		server.runCommand("fill " + pos(STATION.offset(-3, 0, 0)) + " " + pos(STATION.offset(3, 2, 0)) + " spacecraft:light_armor_block");
		Block[] thrusters = {ModBlocks.ION_THRUSTER, ModBlocks.HYDROGEN_THRUSTER, ModBlocks.ATMOSPHERIC_THRUSTER};
		server.runOnServer(s -> {
			for (int i = 0; i < thrusters.length; i++) {
				BlockPos main = STATION.offset(-2 + 2 * i, 1, 1);
				s.overworld().setBlockAndUpdate(main, FootprintThrusters.state(thrusters[i], Direction.SOUTH)
					.setValue(com.spacecraft.grid.construction.BuildStage.PROPERTY, com.spacecraft.grid.construction.BuildStage.COMPLETE));
				for (BlockPos cell : FootprintThrusters.cells(thrusters[i], main, Direction.SOUTH)) {
					if (!s.overworld().getBlockState(cell).is(thrusters[i])) {
						throw new AssertionError("station : case du propulseur absente en " + cell.toShortString());
					}
				}
			}
		});
		server.runCommand("setblock " + pos(STATION.offset(2, 0, 0)) + " spacecraft:battery");
		context.waitTicks(10);
		Vec3 front = center(STATION, 0.5, 1.5, 4.0);
		look(server, front.add(2.0, 1.2, 4.2), front.add(0.0, 0.0, -1.0));
		shot(context, world, "plume_01_station_rien");
	}

	/**
	 * Atmosphérique retourné ({@code block}, bouche déclarée en {@code mouth}, vu à l'échelle {@code scale}, de trois quarts avant : le
	 * dos rond et sa flamme blanche ; l'hélice, contre la coque, est cachée) : hélice au repos (deux mesures, même angle), puis à pleine
	 * poussée (au sol, efficacité 1) : deux mesures à 2 ticks d'écart, angle différent, proportionnel à l'intensité et à l'ωmax déclaré
	 * du bloc ({@code Δθ = ωmax·s·Δt}) ; flamme blanche allumée et dessinée ; aucune reconstruction de section ni changement d'index
	 * pendant ce temps. {@code measureCost} : coût de l'extraction mesuré (une fois suffit).
	 */
	private static void rotor(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server, int shipId, Block block,
			Vec3 mouth, double scale, boolean measureCost, String restShot, String spinShotA, String spinShotB) {
		look(server, nacelleEye(mouth, scale), mouth.add(0.0, 0.0, 0.5 * scale));
		shot(context, world, restShot);
		rotorDrawnAndOutOfTheMesh(context, shipId);
		// Au repos, de façon non triviale : l'état avance à chaque tick (ClientThrust), l'hélice est dessinée, sa vitesse est nulle et son
		// angle (déphasé par la graine du propulseur) ne bouge pas.
		long ticksBefore = context.computeOnClient(minecraft -> thrustOf(minecraft, shipId).ticks());
		double[] rest = rotorAngles(context, shipId, 2);
		long ticksAfter = context.computeOnClient(minecraft -> thrustOf(minecraft, shipId).ticks());
		double restSpeed = context.computeOnClient(minecraft -> {
			ClientThrust.Ship thrust = thrustOf(minecraft, shipId);
			return thrust.rotorSpeed(thrust.index.entries().iterator().next());
		});
		check(ticksAfter >= ticksBefore + 2, "hélice au repos : l'état n'avance pas (" + ticksBefore + " → " + ticksAfter + ")");
		check(restSpeed == 0.0, "hélice au repos : vitesse " + restSpeed);
		check(Math.abs(rest[1] - rest[0]) < 1.0e-9, "hélice au repos : l'angle a changé de " + (rest[1] - rest[0]));
		check(context.computeOnClient(minecraft -> AtmosphericRotorRenderer.drawnQuads(shipId)) > 0, "hélice au repos : non dessinée");
		if (measureCost) {
			rotorExtractCost(context, shipId);
		}
		MeshMark mark = meshMark(context, shipId);
		drive(shipId, FULL);
		context.waitTicks(60);
		double[] spin = rotorAngles(context, shipId, 2);
		double speed = context.computeOnClient(minecraft -> {
			ClientThrust.Ship thrust = thrustOf(minecraft, shipId);
			return thrust.rotorSpeed(thrust.index.entries().iterator().next());
		});
		// ωmax déclaré par le bloc (ThrusterVisuals), sous la borne π·fréquence minimale / pales (aucun effet stroboscopique).
		double omega = FootprintThrusters.block(block).visual().rotor().maxOmega();
		double expected = omega * speed * 2.0 / 20.0;
		double delta = spin[1] - spin[0];
		if (delta < 0.0) {
			delta += Math.PI * 2.0;
		}
		SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "%s %s : ωmax %.2f rad/s, vitesse lissée %.3f, Δθ sur 2 ticks %.4f rad (attendu %.4f)", TAG,
			restShot, omega, speed, delta, expected));
		check(speed > 0.5, "hélice : vitesse lissée " + speed);
		check(Math.abs(delta - expected) < 0.05 * expected + 1.0e-3, "hélice : Δθ " + delta + " au lieu de " + expected);
		shot(context, world, spinShotA);
		double white = intensity(context, shipId, ThrusterType.ATMOSPHERIC);
		int drawn = context.computeOnClient(minecraft -> ThrusterPlumeRenderer.lastFrame().drawnMouths());
		SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "%s %s : flamme blanche, intensité %.3f, %d bouche(s) dessinée(s)", TAG, spinShotA, white, drawn));
		check(white > 0.9, "flamme blanche au sol : intensité " + white);
		check(drawn >= 1, "flamme blanche au sol : aucune bouche dessinée");
		context.waitTicks(2);
		Shots.take(context, spinShotB);
		checkNoRemesh(context, shipId, mark, "hélice en rotation");
		stop(shipId);
	}

	/** Œil de trois quarts avant sur la nacelle d'un atmosphérique et sa flamme blanche (bouche {@code mouth}, tuyère au sud). */
	private static Vec3 nacelleEye(Vec3 mouth, double scale) {
		return mouth.add(1.7 * scale, 0.8 * scale, 2.0 * scale);
	}

	/**
	 * Flamme blanche comparée (THRUSTER_DAMAGE_DESIGN §4.5 et §8.3), au niveau de la mer : petit ionique, petit hydrogène, petit et grand
	 * atmosphériques sur la même coque, à pleine poussée, de jour puis de nuit (captures {@code plume_50} à {@code plume_59}). Pour chaque
	 * éclairage, la luminance moyenne de la boîte de la bouche du petit atmosphérique (centre de l'image, visée sur la flamme) augmente
	 * d'au moins {@value #WHITE_FLAME_MIN_GAIN} sur 255 entre la poussée nulle et la pleine poussée.
	 */
	private static void whiteFlame(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		ResourceKey<Level> overworld = Level.OVERWORLD;
		wall(server, overworld, FLAME_SHIP, FLAME_SHIP_WIDTH, 5);
		int ship = spawn(server, overworld, flameComparisonShip(), FLAME_SHIP, s -> {
		});
		context.waitTicks(20);
		world.getConnection().waitForChunksRender();
		Vec3 small = mouth(FLAME_SHIP, ModBlocks.ATMOSPHERIC_THRUSTER, FLAME_SMALL_ATMO_MAIN);
		Vec3 large = mouth(FLAME_SHIP, ModBlocks.LARGE_ATMOSPHERIC_THRUSTER, flameLargeAtmoMain());
		Vec3 middle = center(FLAME_SHIP, 5.0, 1.0, 5.5);
		// Visée de la boîte de luminance : 0,5 bloc dans la flamme du petit atmosphérique (centre de l'image), de trois quarts au-dessus,
		// l'œil entre les deux atmosphériques.
		Vec3 inFlame = small.add(0.0, 0.0, 0.5);
		Vec3 closeEye = inFlame.add(0.9, 1.4, 1.5);
		try {
			for (boolean night : new boolean[] {false, true}) {
				String when = night ? "nuit" : "jour";
				int base = night ? 55 : 50;
				server.runCommand(night ? "time set midnight" : "time set noon");
				stop(ship);
				context.waitTicks(30);
				look(server, closeEye, inFlame);
				Path rest = shotPath(context, world, "plume_" + base + "_flamme_blanche_" + when + "_repos");
				drive(ship, FULL);
				context.waitTicks(40);
				double[] values = {intensity(context, ship, ThrusterType.ATMOSPHERIC), intensity(context, ship, ThrusterType.ION),
					intensity(context, ship, ThrusterType.HYDROGEN)};
				check(values[0] > 0.95, "flamme blanche (" + when + ") : intensité atmosphérique " + values[0]);
				check(values[2] > 0.95, "flamme blanche (" + when + ") : intensité hydrogène " + values[2]);
				look(server, closeEye, inFlame);
				Path lit = shotPath(context, world, "plume_" + (base + 1) + "_flamme_blanche_" + when + "_petit");
				double[] luminance = {centerLuminance(rest), centerLuminance(lit)};
				SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "%s flamme blanche, %s : intensités atmo %.3f, ionique %.3f, hydrogène %.3f ; luminance de la "
					+ "bouche %.1f → %.1f (+%.1f, seuil +%.0f)", TAG, when, values[0], values[1], values[2], luminance[0], luminance[1],
					luminance[1] - luminance[0], WHITE_FLAME_MIN_GAIN));
				check(luminance[1] - luminance[0] >= WHITE_FLAME_MIN_GAIN, String.format(Locale.ROOT, "flamme blanche peu visible (%s) : luminance %.1f → %.1f",
					when, luminance[0], luminance[1]));
				look(server, large.add(3.0, 1.6, 3.4), large.add(0.0, 0.0, 1.3));
				shot(context, world, "plume_" + (base + 2) + "_flamme_blanche_" + when + "_grand");
				look(server, middle.add(6.0, 4.5, 8.0), middle.add(0.0, 0.0, 0.8));
				shot(context, world, "plume_" + (base + 3) + "_flamme_blanche_" + when + "_ensemble");
				look(server, middle.add(0.0, 10.0, 1.2), middle.add(0.0, -0.5, 1.0));
				shot(context, world, "plume_" + (base + 4) + "_flamme_blanche_" + when + "_dessus");
			}
		} finally {
			server.runCommand("time set noon");
			stop(ship);
		}
		context.waitTicks(30);
		world.getConnection().waitForChunksRender();
	}

	/** Capture d'une vue (comme {@link #shot}), dont le fichier est rendu pour être lu. */
	private static Path shotPath(ClientGameTestContext context, TestSingleplayerContext world, String name) {
		context.waitTicks(3);
		world.getConnection().waitForChunksRender();
		return Shots.take(context, name);
	}

	/**
	 * Luminance moyenne (0–255, Rec. 709) de la boîte centrale de la capture {@code file}, de côté 5 % de la hauteur de l'image : là où
	 * la caméra vise la flamme.
	 */
	static double centerLuminance(Path file) {
		try {
			BufferedImage image = ImageIO.read(file.toFile());
			int half = Math.max(2, (int) Math.round(image.getHeight() * 0.025));
			int cx = image.getWidth() / 2;
			int cy = image.getHeight() / 2;
			double sum = 0.0;
			int count = 0;
			for (int y = cy - half; y <= cy + half; y++) {
				for (int x = cx - half; x <= cx + half; x++) {
					int rgb = image.getRGB(x, y);
					sum += 0.2126 * ((rgb >> 16) & 0xFF) + 0.7152 * ((rgb >> 8) & 0xFF) + 0.0722 * (rgb & 0xFF);
					count++;
				}
			}
			return sum / count;
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}

	/**
	 * 64 petits atmosphériques allumés au niveau de la mer (8 × 8, plein jour) : coût du rendu des panaches sur 200 images (flamme
	 * blanche et voile, cible et seuil de {@link #measurePlumes}) ; aucune particule pour la flamme blanche. Vaisseau retiré ensuite.
	 */
	private static void atmosphericFleet(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		ShipBlockStorage storage = testShip(Kind.ATMOSPHERIC, 8);
		// Batteries en plus (64 × 0,28 MW) dans la coque.
		for (int x = 0; x < 8; x++) {
			for (int y = 1; y < 4; y++) {
				storage.setBlockState(new BlockPos(x, y, 1), ModBlocks.BATTERY.defaultBlockState());
			}
		}
		wall(server, Level.OVERWORLD, ATMO_FLEET_SHIP, 8, 10);
		int fleet = spawn(server, Level.OVERWORLD, storage, ATMO_FLEET_SHIP, ship -> {
		});
		context.waitTicks(10);
		drive(fleet, FULL);
		context.waitTicks(40);
		Vec3 nozzles = center(ATMO_FLEET_SHIP, 4.0, 4.0, NOZZLE_PLANE);
		look(server, nozzles.add(13.0, 4.0, 7.0), nozzles.add(0.0, 0.0, 1.6));
		shot(context, world, "plume_31_vaisseau_64_atmospheriques");
		measurePlumes(context, fleet, "64 atmosphériques");
		int requested = context.computeOnClient(minecraft -> ThrusterSparks.lastTickRequested());
		SpaceCraft.LOGGER.info("{} 64 atmosphériques : {} particule(s) demandée(s) au dernier tick", TAG, requested);
		check(requested == 0, "flamme blanche : " + requested + " particules demandées (aucune attendue)");
		stop(fleet);
		context.waitTicks(10);
		server.runOnServer(s -> {
			DRIVEN.remove(fleet);
			if (s.overworld().getEntity(fleet) instanceof ShipEntity ship) {
				ship.discard();
			}
		});
		context.waitTicks(5);
	}

	/**
	 * L'hélice est dessinée par sa pièce et absente du maillage du vaisseau : quads dessinés = quads marqués du modèle du propulseur ;
	 * maillage qui garde l'hélice (celui des vaisseaux fantômes, {@code ShipMesh(true)}) = maillage du vaisseau + ces quads.
	 */
	private static void rotorDrawnAndOutOfTheMesh(ClientGameTestContext context, int shipId) {
		ShipMeshes.awaitSettled(context, 40);
		int[] counts = context.computeOnClient(minecraft -> {
			ShipEntity ship = (ShipEntity) minecraft.level.getEntity(shipId);
			ClientThrust.Ship thrust = thrustOf(minecraft, shipId);
			// Quads marqués des modèles des cases du propulseur atmosphérique, comptés ici d'après le jeu de modèles.
			int marked = 0;
			for (ThrusterIndex.Entry entry : thrust.index.entries()) {
				BlockPos main = BlockPos.of(entry.pos());
				BlockState state = ship.getStorage().getBlockState(main);
				for (BlockPos cell : com.spacecraft.content.block.multicell.FootprintBlock.cells(state, main)) {
					var model = minecraft.getModelManager().getBlockStateModelSet().get(ship.getStorage().getBlockState(cell));
					List<net.minecraft.client.renderer.block.dispatch.BlockStateModelPart> parts = new ArrayList<>();
					model.collectParts(net.minecraft.util.RandomSource.create(0L), parts);
					for (var part : parts) {
						for (var quad : part.getQuads(null)) {
							marked += quad.materialInfo().tintIndex() == com.spacecraft.content.block.ship.ThrusterVisual.ROTOR_TINT ? 1 : 0;
						}
						for (Direction face : Direction.values()) {
							for (var quad : part.getQuads(face)) {
								marked += quad.materialInfo().tintIndex() == com.spacecraft.content.block.ship.ThrusterVisual.ROTOR_TINT ? 1 : 0;
							}
						}
					}
				}
			}
			ShipMesh mesh = ((ClientShipState) ship.getClientExtension()).mesh();
			int shipQuads = 0;
			for (ShipSectionMesh section : mesh.sections()) {
				shipQuads += section.quadCount();
			}
			ShipMesh ghost = new ShipMesh(true);
			ghost.rebuild(ship, minecraft.level, Long.MAX_VALUE);
			int ghostQuads = 0;
			for (ShipSectionMesh section : ghost.sections()) {
				ghostQuads += section.quadCount();
			}
			return new int[] {marked, AtmosphericRotorRenderer.drawnQuads(shipId), AtmosphericRotorRenderer.cachedQuads(shipId), shipQuads, ghostQuads};
		});
		SpaceCraft.LOGGER.info("{} hélice : {} quads marqués, {} dessinés par la pièce ({} en cache), maillage {} quads, maillage de fantôme {}", TAG,
			counts[0], counts[1], counts[2], counts[3], counts[4]);
		check(counts[0] > 0, "aucun quad marqué dans le modèle de l'atmosphérique");
		check(counts[1] == counts[0] && counts[2] == counts[0], "quads d'hélice dessinés " + counts[1] + " (cache " + counts[2] + ") au lieu de "
			+ counts[0]);
		check(counts[4] - counts[3] == counts[0], "quads d'hélice restés dans le maillage du vaisseau : fantôme " + counts[4] + " − vaisseau "
			+ counts[3] + " ≠ " + counts[0]);
	}

	/**
	 * Coût de l'extraction des hélices d'un vaisseau au repos (le cas qu'une image resservie économisait) : médiane sur 40 ticks de
	 * la dernière extraction en jeu (code encore peu compilé), puis extraction répétée 20 000 fois après 20 000 de chauffe (code
	 * compilé, champ de vision réel testé), journalisées ; échec si la médiane en jeu dépasse {@value #ROTOR_EXTRACT_LIMIT_MICROS} µs.
	 */
	private static void rotorExtractCost(ClientGameTestContext context, int shipId) {
		long[] samples = new long[40];
		for (int i = 0; i < samples.length; i++) {
			context.waitTick();
			samples[i] = context.computeOnClient(minecraft -> AtmosphericRotorRenderer.lastExtractNanos(shipId));
		}
		Arrays.sort(samples);
		double median = samples[samples.length / 2] / 1000.0;
		double p90 = samples[samples.length * 9 / 10] / 1000.0;
		double warm = context.computeOnClient(minecraft -> {
			ShipEntity ship = (ShipEntity) minecraft.level.getEntity(shipId);
			ShipRenderState state = new ShipRenderState();
			state.renderPose = ((ClientShipState) ship.getClientExtension()).renderTransform(1.0F);
			Vec3 camera = minecraft.gameRenderer.mainCamera().position();
			Frustum frustum = new Frustum(new Matrix4f(), new Matrix4f().perspective((float) Math.toRadians(70.0), 16.0F / 9.0F, 0.05F, 1024.0F));
			frustum.prepare(camera.x, camera.y, camera.z);
			state.frustum = frustum;
			AtmosphericRotorRenderer renderer = new AtmosphericRotorRenderer();
			int runs = 20_000;
			int visible = 0;
			for (int i = 0; i < runs; i++) {
				visible += renderer.extract(ship, state, 1.0F) == null ? 0 : 1;
			}
			long start = System.nanoTime();
			for (int i = 0; i < runs; i++) {
				visible += renderer.extract(ship, state, 1.0F) == null ? 0 : 1;
			}
			long nanos = System.nanoTime() - start;
			return visible == 2 * runs ? nanos / (double) runs / 1000.0 : Double.NaN;
		});
		SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "%s hélice au repos : extraction médiane %.2f µs par vaisseau en jeu (90 %% %.2f µs), %.3f µs"
			+ " une fois compilée", TAG, median, p90, warm));
		check(median < ROTOR_EXTRACT_LIMIT_MICROS, "hélice au repos : extraction médiane " + median + " µs");
		check(!Double.isNaN(warm), "hélice au repos : extraction répétée sans image");
	}

	/** Angles de l'hélice du premier propulseur à {@code ticks} + 1 ticks successifs (fin de tick). */
	private static double[] rotorAngles(ClientGameTestContext context, int shipId, int ticks) {
		double first = rotorAngle(context, shipId);
		context.waitTicks(ticks);
		return new double[] {first, rotorAngle(context, shipId)};
	}

	private static double rotorAngle(ClientGameTestContext context, int shipId) {
		return context.computeOnClient(minecraft -> {
			ClientThrust.Ship thrust = thrustOf(minecraft, shipId);
			return thrust.rotorAngle(thrust.index.entries().iterator().next(), 1.0F);
		});
	}

	/** Repère du maillage d'un vaisseau : sections (instances), lots installés, version de l'index, modifications du stockage. */
	record MeshMark(Map<ShipSectionMesh, Boolean> sections, int batches, int indexVersion, long modifications) {
	}

	static MeshMark meshMark(ClientGameTestContext context, int shipId) {
		return context.computeOnClient(minecraft -> {
			ShipEntity ship = (ShipEntity) minecraft.level.getEntity(shipId);
			ShipMesh mesh = ((ClientShipState) ship.getClientExtension()).mesh();
			Map<ShipSectionMesh, Boolean> sections = new IdentityHashMap<>();
			for (ShipSectionMesh section : mesh.sections()) {
				sections.put(section, Boolean.TRUE);
			}
			return new MeshMark(sections, mesh.installedBatches(), thrustOf(minecraft, shipId).index.version(), ship.getStorage().modificationCount());
		});
	}

	static void checkNoRemesh(ClientGameTestContext context, int shipId, MeshMark before, String what) {
		MeshMark after = meshMark(context, shipId);
		check(after.batches() == before.batches(), what + " : lots de maillage installés " + before.batches() + " → " + after.batches());
		check(after.sections().keySet().equals(before.sections().keySet()) && after.sections().size() == before.sections().size(),
			what + " : sections du maillage remplacées");
		check(after.indexVersion() == before.indexVersion(), what + " : index des propulseurs modifié");
		check(after.modifications() == before.modifications(), what + " : stockage modifié");
	}

	/**
	 * Élagage (critère 9) : caméra sur le côté du panache, tournée de 35° vers l'aval : toute la coque est hors du champ (vérifié sur
	 * ses coins), une partie du panache dedans ; le vaisseau reste dessiné (boîte agrandie) et au moins une bouche est émise.
	 */
	private static void culling(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server, int shipId) {
		Vec3 nozzle = center(DAY_SHIP, 1.0, 1.0, NOZZLE_PLANE);
		Vec3 eye = nozzle.add(3.0, 0.0, 1.6);
		double yaw = Math.toRadians(35.0);
		Vec3 target = eye.add(-Math.cos(yaw), 0.0, Math.sin(yaw));
		look(server, eye, target);
		context.waitTicks(5);
		boolean hullOut = context.computeOnClient(minecraft -> {
			ShipEntity ship = (ShipEntity) minecraft.level.getEntity(shipId);
			var bounds = ship.getStorage().bounds();
			var camera = minecraft.gameRenderer.mainCamera();
			Vec3 look = Vec3.directionFromRotation(camera.xRot(), camera.yRot());
			double fov = Math.toRadians(minecraft.options.fov().get());
			double aspect = (double) minecraft.getWindow().getWidth() / minecraft.getWindow().getHeight();
			double halfHorizontal = Math.atan(Math.tan(fov / 2.0) * aspect);
			var pose = ((ClientShipState) ship.getClientExtension()).currentTransform();
			for (int i = 0; i < 8; i++) {
				Vec3 corner = pose.toWorld(new Vec3((i & 1) == 0 ? bounds.minX() : bounds.maxX() + 1, (i & 2) == 0 ? bounds.minY() : bounds.maxY() + 1,
					(i & 4) == 0 ? bounds.minZ() : bounds.maxZ() + 1));
				Vec3 d = corner.subtract(camera.position()).normalize();
				if (Math.acos(Math.clamp(d.dot(look), -1.0, 1.0)) < halfHorizontal * 0.98) {
					return false;
				}
			}
			return true;
		});
		Shots.take(context, "plume_14_elagage_coque_hors_champ");
		ThrusterPlumeRenderer.FrameStats stats = context.computeOnClient(minecraft -> ThrusterPlumeRenderer.lastFrame());
		SpaceCraft.LOGGER.info("{} élagage : coque hors champ {}, bouches dessinées {}", TAG, hullOut, stats.drawnMouths());
		check(hullOut, "élagage : la coque devait être hors du champ");
		check(stats.drawnMouths() >= 1, "élagage : aucune bouche dessinée (vaisseau élagué) : " + stats);
	}

	/**
	 * Pilote (critère 4) : assis au poste d'un vaisseau libre, il avance : la flamme s'allume au premier tick de l'entrée (prédiction),
	 * sans attendre l'aller-retour. Puis prédiction coupée (critère 5) : l'intensité affichée s'allume et s'éteint à ±1 tick du début
	 * et de la fin de l'accélération de la pose affichée.
	 */
	private static void pilot(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		ShipBlockStorage storage = testShip(Kind.MIXED, 2);
		int shipId = spawn(server, Level.OVERWORLD, storage, PILOT_SHIP, ship -> {
		});
		context.waitTicks(10);
		server.runOnServer(s -> {
			ShipEntity ship = (ShipEntity) s.overworld().getEntity(shipId);
			ServerPlayer player = s.getPlayerList().getPlayers().getFirst();
			if (ship.trySeat(player, ship.seats().firstCockpit()) != InteractionResult.SUCCESS) {
				throw new AssertionError("le joueur doit s'asseoir au poste");
			}
		});
		context.waitTicks(30);
		check(context.computeOnClient(minecraft -> ClientShipPrediction.isPredicting(shipId)), "prédiction attendue au poste");
		check(intensity(context, shipId, ThrusterType.HYDROGEN) < 0.01, "au repos : aucune flamme");
		context.getInput().holdKey(options -> options.keyUp);
		int lit = -1;
		for (int tick = 1; tick <= 4; tick++) {
			context.waitTick();
			boolean predicted = context.computeOnClient(minecraft -> thrustOf(minecraft, shipId).predicted());
			double value = intensity(context, shipId, ThrusterType.HYDROGEN);
			if (lit < 0 && value > 0.01) {
				lit = tick;
				check(predicted, "flamme du pilote : commandes non prédites");
			}
		}
		context.getInput().releaseKey(options -> options.keyUp);
		SpaceCraft.LOGGER.info("{} pilote prédit : flamme allumée au tick {} de l'entrée", TAG, lit);
		// Garanti par construction, indépendamment de l'ordre des écouteurs : ClientThrust#tick est appelé dans le même écouteur que
		// ClientShipState#advanceAll, juste après (SpaceCraftClient), et l'entrée du tick est notée avant (PilotInputCollector).
		check(lit == 1, "flamme du pilote allumée au tick " + lit + " de l'entrée (attendu : le premier)");
		context.waitTicks(40);

		// Observateur : prédiction coupée, la pose affichée est l'interpolation (retard de 2 ticks + aller-retour). Vaisseau arrêté
		// d'abord (sans propulseur vers l'arrière, les amortisseurs ne le freinent pas) : l'accélération ne bute pas sur 100 m/s.
		ClientShipPrediction.setEnabled(false);
		server.runOnServer(s -> ((ShipEntity) s.overworld().getEntity(shipId)).setVelocity(new Vector3d()));
		context.waitTicks(20);
		List<double[]> samples = new ArrayList<>();
		context.getInput().holdKey(options -> options.keyUp);
		for (int tick = 0; tick < 24; tick++) {
			if (tick == 6) {
				context.getInput().releaseKey(options -> options.keyUp);
			}
			context.waitTick();
			samples.add(context.computeOnClient(minecraft -> {
				ShipEntity ship = (ShipEntity) minecraft.level.getEntity(shipId);
				ClientShipState state = (ClientShipState) ship.getClientExtension();
				Vector3d p = new Vector3d(state.currentTransform().position());
				ClientThrust.Ship thrust = thrustOf(minecraft, shipId);
				return new double[] {p.x, p.y, p.z, thrust.targetMax(), thrust.predicted() ? 1.0 : 0.0};
			}));
		}
		ClientShipPrediction.setEnabled(true);
		// Accélération affichée : seconde différence des positions ; allumage : première cible non nulle.
		int accelStart = -1;
		int accelEnd = -1;
		int litStart = -1;
		int litEnd = -1;
		for (int k = 2; k < samples.size(); k++) {
			double[] a = samples.get(k - 2);
			double[] b = samples.get(k - 1);
			double[] c = samples.get(k);
			double accel = Math.sqrt(sq(c[0] - 2 * b[0] + a[0]) + sq(c[1] - 2 * b[1] + a[1]) + sq(c[2] - 2 * b[2] + a[2]));
			if (accelStart < 0 && accel > 1.0e-3) {
				accelStart = k;
			}
			if (accelStart >= 0 && accelEnd < 0 && k > accelStart + 2 && accel < 1.0e-4) {
				accelEnd = k;
			}
		}
		for (int k = 0; k < samples.size(); k++) {
			check(samples.get(k)[4] == 0.0, "prédiction coupée : commandes lues dans les poses");
			if (litStart < 0 && samples.get(k)[3] > 0.0) {
				litStart = k;
			}
			if (litStart >= 0 && litEnd < 0 && samples.get(k)[3] == 0.0) {
				litEnd = k;
			}
		}
		SpaceCraft.LOGGER.info("{} observateur : accélération affichée ticks {} → {}, poussée affichée ticks {} → {}", TAG, accelStart, accelEnd, litStart,
			litEnd);
		check(accelStart >= 0 && litStart >= 0 && Math.abs(litStart - accelStart) <= 1, "allumage " + litStart + " / accélération " + accelStart);
		check(accelEnd >= 0 && litEnd >= 0 && Math.abs(litEnd - accelEnd) <= 1, "extinction " + litEnd + " / fin d'accélération " + accelEnd);
		// Sortie du poste.
		context.getInput().holdKey(options -> options.keyShift);
		context.waitTicks(3);
		context.getInput().releaseKey(options -> options.keyShift);
		context.waitTicks(5);
		server.runCommand("gamemode spectator @a");
	}

	private static double sq(double v) {
		return v * v;
	}

	// --- Espace -------------------------------------------------------------------------------------------------

	private static void space(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		server.runCommand("spacecraft space @a");
		context.waitFor(minecraft -> minecraft.level != null && minecraft.level.dimension() == SpaceDimensions.SPACE, 600);
		dimension = SpaceDimensions.SPACE;
		context.waitTicks(40);
		server.runCommand("gamemode spectator @a");
		Vec3 arrival = context.computeOnClient(minecraft -> minecraft.player.position());
		BlockPos base = BlockPos.containing(arrival).offset(16, -6, 16);
		ResourceKey<Level> space = SpaceDimensions.SPACE;
		BlockPos ionPos = base;
		BlockPos h2Pos = base.offset(10, 0, 0);
		BlockPos mutedPos = base.offset(22, 0, 0);
		BlockPos atmoPos = base.offset(-12, 0, 0);
		BlockPos bigPos = base.offset(0, 0, 30);
		int ion = walledShip(server, space, Kind.ION, 2, ionPos, ship -> {
		});
		int h2 = walledShip(server, space, Kind.HYDROGEN, 2, h2Pos, ship -> {
		});
		int atmo = walledShip(server, space, Kind.ATMOSPHERIC, 1, atmoPos, ship -> {
		});
		// Trois vaisseaux mixtes (ionique à gauche, hydrogène à droite) : batterie vide, H2 vide, un propulseur arrêté.
		int noBattery = walledShip(server, space, Kind.MIXED, 2, mutedPos, ship -> hosted(ship, new BlockPos(0, 3, 1), BatteryBlockEntity.class)
			.setStored(0.0));
		int noFuel = walledShip(server, space, Kind.MIXED, 2, mutedPos.offset(6, 0, 0), ship -> hosted(ship, new BlockPos(1, 0, 1),
			GasTankBlockEntity.class).setGasAmount(GasType.HYDROGEN, 0.0));
		int stopped = walledShip(server, space, Kind.MIXED, 2, mutedPos.offset(12, 0, 0), ship -> hosted(ship, new BlockPos(0, 1, 2),
			com.spacecraft.content.blockentity.ship.ThrusterBlockEntity.class).setEnabled(false));
		context.waitTicks(20);
		world.getConnection().waitForChunksRender();

		Vec3 ionNozzle = center(ionPos, 1.0, 1.0, NOZZLE_PLANE);
		Vec3 profile = ionNozzle.add(5.0, 1.0, 1.4);
		Vec3 back = ionNozzle.add(-2.2, 1.8, 6.0);
		look(server, profile, ionNozzle.add(0.0, 0.0, 1.0));
		shot(context, world, "plume_20_ionique_0_profil");
		for (PilotInput input : new PilotInput[] {HALF, FULL}) {
			drive(ion, input);
			context.waitTicks(25);
			String level = input == HALF ? "50" : "100";
			look(server, profile, ionNozzle.add(0.0, 0.0, 1.0));
			shot(context, world, "plume_2" + (input == HALF ? "1" : "3") + "_ionique_" + level + "_profil");
			look(server, back, ionNozzle);
			shot(context, world, "plume_2" + (input == HALF ? "2" : "4") + "_ionique_" + level + "_dos");
			double value = intensity(context, ion, ThrusterType.ION);
			SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "%s espace : ionique à %s %% : intensité %.3f", TAG, level, value));
			check(Math.abs(value - (input == HALF ? 0.5 : 1.0)) < 0.02, "ionique à " + level + " % : intensité " + value);
			check(context.computeOnClient(minecraft -> thrustOf(minecraft, ion).factorsKnown()), "facteurs lus dans les poses (pas le repli)");
		}
		drive(h2, FULL);
		context.waitTicks(25);
		Vec3 h2Nozzle = center(h2Pos, 1.0, 1.0, NOZZLE_PLANE);
		look(server, h2Nozzle.add(5.0, 1.0, 1.6), h2Nozzle.add(0.0, 0.0, 1.2));
		shot(context, world, "plume_25_hydrogene_100_profil");
		look(server, h2Nozzle.add(-2.2, 1.8, 7.0), h2Nozzle);
		shot(context, world, "plume_26_hydrogene_100_dos");
		// Planche : ionique et hydrogène côte à côte, à pleine poussée.
		Vec3 between = ionNozzle.add(5.0, 0.0, 1.5);
		look(server, between.add(0.0, 7.0, 3.6), between.add(0.0, 0.0, 1.4));
		shot(context, world, "plume_27_ionique_hydrogene_cote_a_cote");

		mutedShips(context, world, server, noBattery, noFuel, stopped, mutedPos);
		spaceRotor(context, world, server, atmo, ModBlocks.ATMOSPHERIC_THRUSTER, mouth(atmoPos, ModBlocks.ATMOSPHERIC_THRUSTER, SMALL_ATMO_MAIN), 1.0,
			"plume_29_atmospherique_espace_arrete");
		largeThrusters(context, world, server, base.offset(-20, 18, -30), ion, h2);
		bigShip(context, world, server, bigPos, ion, h2);
		drive(ion, FULL);
		drive(h2, FULL);
		context.waitTicks(20);
		look(server, h2Nozzle.add(5.0, 1.0, 1.6), h2Nozzle.add(0.0, 0.0, 1.2));
		depthMask(context);
		noRemeshLoop(context, ion);
		solidity(context, server, base.offset(-40, 20, -40));
		DRIVEN.clear();
	}

	/** Batterie vide, H2 vide, propulseur arrêté : rien sur les propulseurs concernés, le reste pousse. */
	private static void mutedShips(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server, int noBattery, int noFuel,
			int stopped, BlockPos mutedPos) {
		for (int id : new int[] {noBattery, noFuel, stopped}) {
			drive(id, FULL);
		}
		context.waitTicks(30);
		Vec3 middle = center(mutedPos, 7.5, 1.5, NOZZLE_PLANE);
		look(server, middle.add(0.0, 5.0, 13.0), middle);
		shot(context, world, "plume_28_batterie_vide_h2_vide_arrete");
		double ionNoBattery = intensity(context, noBattery, ThrusterType.ION);
		double h2NoBattery = intensity(context, noBattery, ThrusterType.HYDROGEN);
		double ionNoFuel = intensity(context, noFuel, ThrusterType.ION);
		double h2NoFuel = intensity(context, noFuel, ThrusterType.HYDROGEN);
		int[] stoppedLit = context.computeOnClient(minecraft -> {
			ClientThrust.Ship thrust = thrustOf(minecraft, stopped);
			int lit = 0;
			int dark = 0;
			for (ThrusterIndex.Entry entry : thrust.index.entries()) {
				if (entry.type() == ThrusterType.ION) {
					if (thrust.currentIntensity(entry) > 0.5) {
						lit++;
					} else if (thrust.currentIntensity(entry) < 0.01) {
						dark++;
					}
				}
			}
			return new int[] {lit, dark};
		});
		SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "%s batterie vide : ionique %.3f, hydrogène %.3f ; H2 vide : ionique %.3f, hydrogène %.3f ; "
			+ "arrêté : %d ioniques allumés, %d éteint(s)", TAG, ionNoBattery, h2NoBattery, ionNoFuel, h2NoFuel, stoppedLit[0], stoppedLit[1]));
		check(ionNoBattery < 0.01 && h2NoBattery > 0.9, "batterie vide : ionique éteint, hydrogène allumé");
		check(h2NoFuel < 0.01 && ionNoFuel > 0.9, "H2 vide : hydrogène éteint (muet), ionique allumé");
		check(stoppedLit[0] == 1 && stoppedLit[1] == 1, "propulseur arrêté : un ionique éteint, l'autre allumé : " + Arrays.toString(stoppedLit));
		for (int id : new int[] {noBattery, noFuel, stopped}) {
			stop(id);
		}
	}

	/**
	 * Atmosphérique dans l'espace (bouche déclarée en {@code mouth}) : facteur nul, l'hélice ne tourne pas malgré la commande, aucune
	 * flamme blanche (capture {@code name}).
	 */
	private static void spaceRotor(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server, int atmo, Block block,
			Vec3 mouth, double scale, String name) {
		drive(atmo, FULL);
		context.waitTicks(20);
		look(server, nacelleEye(mouth, scale), mouth.add(0.0, 0.0, 0.5 * scale));
		shot(context, world, name);
		double[] angles = rotorAngles(context, atmo, 4);
		double factor = context.computeOnClient(minecraft -> thrustOf(minecraft, atmo).factor(ThrusterType.ATMOSPHERIC));
		double white = intensity(context, atmo, ThrusterType.ATMOSPHERIC);
		SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "%s %s dans l'espace : facteur %.3f, Δθ sur 4 ticks %.5f, flamme blanche %.3f", TAG,
			BuiltInRegistries.BLOCK.getKey(block).getPath(), factor, angles[1] - angles[0], white));
		check(factor == 0.0 && Math.abs(angles[1] - angles[0]) < 1.0e-9, "hélice dans l'espace : elle ne doit pas tourner");
		check(white < PlumeGeometry.MIN_INTENSITY, "flamme blanche dans l'espace : intensité " + white + " (aucune attendue)");
		stop(atmo);
	}

	/**
	 * Les trois gros dans l'espace, à pleine commande, chacun contre son mur (rangée en {@code row}, au-dessus et au nord des autres) :
	 * gros ionique (intensité 1, énergie suffisante), gros hydrogène (intensité 1), grand atmosphérique (rien, rotor fixe) ; captures
	 * de profil et de dos ; les autres vaisseaux se taisent ; vaisseaux et murs retirés ensuite (64 bouches exactement pour la mesure
	 * suivante).
	 */
	private static void largeThrusters(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server, BlockPos row,
			int... others) {
		for (int other : others) {
			stop(other);
		}
		ResourceKey<Level> space = SpaceDimensions.SPACE;
		Block ionBlock = ModBlocks.LARGE_ION_THRUSTER;
		Block h2Block = ModBlocks.LARGE_HYDROGEN_THRUSTER;
		Block atmoBlock = ModBlocks.LARGE_ATMOSPHERIC_THRUSTER;
		BlockPos ionPos = row;
		BlockPos h2Pos = row.offset(14, 0, 0);
		BlockPos atmoPos = row.offset(-14, 0, 0);
		// Rangée hors des autres vaisseaux : la place (murs, vaisseaux, jets, caméras) est vidée d'éventuels astéroïdes, et de nouveau
		// après (murs retirés).
		BlockPos from = atmoPos.offset(-10, -4, -2);
		BlockPos to = h2Pos.offset(22, 14, 26);
		clear(server, space, from, to);
		int largeIon = walledLargeShip(server, space, ionBlock, ionPos);
		int largeH2 = walledLargeShip(server, space, h2Block, h2Pos);
		int largeAtmo = walledLargeShip(server, space, atmoBlock, atmoPos);
		context.waitTicks(20);
		world.getConnection().waitForChunksRender();
		for (int id : new int[] {largeIon, largeH2}) {
			drive(id, FULL);
		}
		context.waitTicks(30);
		Vec3 ionMouth = mouth(ionPos, ionBlock, largeMain(ionBlock));
		look(server, ionMouth.add(6.5, 1.8, 3.2), ionMouth.add(0.0, 0.0, 2.0));
		shot(context, world, "plume_40_gros_ionique_100_profil");
		look(server, ionMouth.add(-3.5, 2.6, 8.5), ionMouth);
		shot(context, world, "plume_41_gros_ionique_100_dos");
		Vec3 h2Mouth = mouth(h2Pos, h2Block, largeMain(h2Block));
		look(server, h2Mouth.add(13.0, 3.5, 7.5), h2Mouth.add(0.0, 0.0, 5.0));
		shot(context, world, "plume_42_gros_hydrogene_100_profil");
		look(server, h2Mouth.add(-6.0, 3.2, 15.0), h2Mouth.add(0.0, 0.0, 2.0));
		shot(context, world, "plume_43_gros_hydrogene_100_dos");
		double ionValue = intensity(context, largeIon, ThrusterType.ION);
		double h2Value = intensity(context, largeH2, ThrusterType.HYDROGEN);
		SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "%s espace : gros ionique %.3f, gros hydrogène %.3f", TAG, ionValue, h2Value));
		check(Math.abs(ionValue - 1.0) < 0.02, "gros ionique à 100 % : intensité " + ionValue);
		check(h2Value > 0.95, "gros hydrogène à 100 % : intensité " + h2Value);
		spaceRotor(context, world, server, largeAtmo, atmoBlock, mouth(atmoPos, atmoBlock, largeMain(atmoBlock)), 2.0,
			"plume_44_grand_atmospherique_espace_arrete");
		for (int id : new int[] {largeIon, largeH2, largeAtmo}) {
			stop(id);
		}
		context.waitTicks(10);
		server.runOnServer(s -> {
			ServerLevel level = s.getLevel(space);
			for (int id : new int[] {largeIon, largeH2, largeAtmo}) {
				DRIVEN.remove(id);
				if (level.getEntity(id) instanceof ShipEntity ship) {
					ship.discard();
				}
			}
		});
		clear(server, space, from, to);
		context.waitTicks(5);
	}

	/** Vide la boîte {@code from}–{@code to} (monde) de {@code dimension}. */
	private static void clear(TestServerContext server, ResourceKey<Level> dimension, BlockPos from, BlockPos to) {
		server.runOnServer(s -> {
			ServerLevel level = s.getLevel(dimension);
			for (BlockPos pos : BlockPos.betweenClosed(from, to)) {
				if (!level.getBlockState(pos).isAir()) {
					level.setBlock(pos, net.minecraft.world.level.block.Blocks.AIR.defaultBlockState(), Block.UPDATE_CLIENTS);
				}
			}
		});
	}

	/** Vaisseau de 64 propulseurs (32 ioniques, 32 à hydrogène) : capture et coût du rendu sur 200 images (médiane), étincelles. */
	private static void bigShip(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server, BlockPos pos, int... others) {
		ShipBlockStorage storage = testShip(Kind.MIXED, 8);
		// Batteries en plus (32 ioniques × 0,45 MW) dans la coque, devant les colonnes ioniques.
		for (int x = 0; x < 8; x += 2) {
			for (int y = 1; y < 5; y++) {
				storage.setBlockState(new BlockPos(x, y, 1), ModBlocks.BATTERY.defaultBlockState());
			}
		}
		wall(server, SpaceDimensions.SPACE, pos, 8, 10);
		int big = spawn(server, SpaceDimensions.SPACE, storage, pos, ship -> {
		});
		context.waitTicks(10);
		drive(big, FULL);
		// Les autres vaisseaux se taisent : la mesure porte sur 64 bouches exactement.
		for (int other : others) {
			stop(other);
		}
		context.waitTicks(30);
		Vec3 nozzles = center(pos, 4.0, 4.0, NOZZLE_PLANE);
		look(server, nozzles.add(13.0, 4.0, 7.0), nozzles.add(0.0, 0.0, 1.6));
		shot(context, world, "plume_30_vaisseau_64_propulseurs");
		measurePlumes(context, big, "64 propulseurs");
		int sparks = context.computeOnClient(minecraft -> ThrusterSparks.lastTickSpawned());
		long sparksBefore = context.computeOnClient(minecraft -> ThrusterSparks.totalSpawned());
		context.waitTicks(10);
		long sparksAfter = context.computeOnClient(minecraft -> ThrusterSparks.totalSpawned());
		int requested = context.computeOnClient(minecraft -> ThrusterSparks.lastTickRequested());
		// Option Particules minimale : plus aucune étincelle.
		net.minecraft.server.level.ParticleStatus particles = context.computeOnClient(minecraft -> minecraft.options.particles().get());
		context.runOnClient(minecraft -> minecraft.options.particles().set(net.minecraft.server.level.ParticleStatus.MINIMAL));
		context.waitTicks(3);
		long minimalBefore = context.computeOnClient(minecraft -> ThrusterSparks.totalSpawned());
		context.waitTicks(10);
		long minimalAfter = context.computeOnClient(minecraft -> ThrusterSparks.totalSpawned());
		context.runOnClient(minecraft -> minecraft.options.particles().set(particles));
		SpaceCraft.LOGGER.info("{} étincelles : {} en 10 ticks ({} demandées au dernier tick, plafond {}), {} avec l'option minimale", TAG,
			sparksAfter - sparksBefore, requested, ThrusterSparks.MAX_PER_TICK, minimalAfter - minimalBefore);
		check(sparksAfter > sparksBefore && sparks <= ThrusterSparks.MAX_PER_TICK, "étincelles : " + (sparksAfter - sparksBefore) + " en 10 ticks, "
			+ sparks + " au dernier");
		check(minimalAfter == minimalBefore, "option Particules minimale : " + (minimalAfter - minimalBefore) + " étincelles");
		stop(big);
	}

	/**
	 * Coût du rendu des panaches du vaisseau {@code shipId} (64 bouches allumées, seules dans l'image) : 120 images de chauffe, puis
	 * médiane d'au moins 200 images à 64 bouches dessinées, journalisée ; cible de la conception 0,15 ms (vanilla) et 0,25 ms
	 * (Sodium + Iris sans pack), échec au double.
	 */
	private static void measurePlumes(ClientGameTestContext context, int shipId, String label) {
		int active = context.computeOnClient(minecraft -> {
			ClientThrust.Ship thrust = thrustOf(minecraft, shipId);
			int count = 0;
			for (ThrusterIndex.Entry entry : thrust.index.entries()) {
				if (thrust.currentIntensity(entry) > 0.01) {
					count++;
				}
			}
			return count;
		});
		// Chauffe (compilation à la volée) : 120 images non mesurées, puis 240 images au moins.
		context.runOnClient(minecraft -> ThrusterPlumeRenderer.startRecording());
		for (int i = 0; i < 600 && context.computeOnClient(minecraft -> ThrusterPlumeRenderer.recordedFrames()) < 360; i++) {
			context.waitTick();
		}
		List<ThrusterPlumeRenderer.FrameStats> all = context.computeOnClient(minecraft -> ThrusterPlumeRenderer.stopRecording());
		List<ThrusterPlumeRenderer.FrameStats> frames = all.subList(Math.min(120, all.size()), all.size());
		long[] costs = frames.stream().filter(frame -> frame.drawnMouths() == 64).mapToLong(frame -> frame.extractNanos() + frame.emitNanos()).sorted()
			.toArray();
		long[] extracts = frames.stream().filter(frame -> frame.drawnMouths() == 64).mapToLong(ThrusterPlumeRenderer.FrameStats::extractNanos).sorted()
			.toArray();
		long[] emits = frames.stream().filter(frame -> frame.drawnMouths() == 64).mapToLong(ThrusterPlumeRenderer.FrameStats::emitNanos).sorted()
			.toArray();
		if (costs.length > 0) {
			SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "%s %s : extraction médiane %.3f ms, émission médiane %.3f ms", TAG, label,
				extracts[extracts.length / 2] / 1.0e6, emits[emits.length / 2] / 1.0e6));
		}
		double median = costs.length == 0 ? Double.NaN : costs[costs.length / 2] / 1.0e6;
		double p90 = costs.length == 0 ? Double.NaN : costs[costs.length * 9 / 10] / 1.0e6;
		int mouths = frames.stream().mapToInt(ThrusterPlumeRenderer.FrameStats::drawnMouths).max().orElse(0);
		int triangles = frames.stream().mapToInt(ThrusterPlumeRenderer.FrameStats::triangles).max().orElse(0);
		double clientTick = context.computeOnClient(minecraft -> ClientThrust.meanTickNanos() / 1000.0);
		SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "%s %s : %d actifs, %d images mesurées, %d bouches, %d triangles ; rendu médian %.3f ms "
			+ "(90 %% %.3f ms) ; tick client moyen %.1f µs", TAG, label, active, costs.length, mouths, triangles, median, p90, clientTick));
		check(active == 64, label + " : " + active + " actifs");
		check(costs.length >= 200, label + " : images mesurées avec 64 bouches : " + costs.length);
		// Cible de la conception : 0,15 ms (vanilla), 0,25 ms (Sodium + Iris sans pack), journalisée ; le test échoue au double, pour
		// ne pas tomber sur une machine chargée (builds en parallèle) tout en attrapant une vraie régression.
		boolean compat = net.fabricmc.loader.api.FabricLoader.getInstance().isModLoaded("sodium");
		double target = compat ? 0.25 : 0.15;
		SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "%s %s : cible %.2f ms %s (médiane %.3f ms)", TAG, label, target,
			median <= target ? "tenue" : "DÉPASSÉE", median));
		check(median <= 2.0 * target, String.format(Locale.ROOT, "%s : coût médian du rendu des panaches %.3f ms > %.2f ms (double de la cible)", label,
			median, 2.0 * target));
	}

	/** Masque de profondeur (critère 10) : vrai dans l'état OpenGL réel après le rétablissement, image avec panaches. */
	private static void depthMask(ClientGameTestContext context) {
		int restoredBefore = context.computeOnClient(minecraft -> ThrusterEffects.restoredFrames());
		context.runOnClient(minecraft -> ThrusterEffects.setProbeDepthMask(true));
		context.waitTicks(5);
		Boolean mask = context.computeOnClient(minecraft -> ThrusterEffects.depthMaskAfterRestore());
		int restoredAfter = context.computeOnClient(minecraft -> ThrusterEffects.restoredFrames());
		context.runOnClient(minecraft -> ThrusterEffects.setProbeDepthMask(false));
		SpaceCraft.LOGGER.info("{} masque de profondeur après rétablissement : {} ({} images rétablies en 5 ticks)", TAG, mask,
			restoredAfter - restoredBefore);
		check(restoredAfter > restoredBefore, "aucune image où le masque a été rendu");
		check(Boolean.TRUE.equals(mask), "GL_DEPTH_WRITEMASK après le rétablissement : " + mask);
	}

	/** Aucun remaillage (critère 7) : 10 s de poussée de 0 à 100 % puis 0 en boucle, sans reconstruction ni changement d'index. */
	private static void noRemeshLoop(ClientGameTestContext context, int shipId) {
		MeshMark mark = meshMark(context, shipId);
		for (int cycle = 0; cycle < 10; cycle++) {
			drive(shipId, FULL);
			context.waitTicks(10);
			stop(shipId);
			context.waitTicks(10);
		}
		checkNoRemesh(context, shipId, mark, "10 s de poussée en boucle");
		SpaceCraft.LOGGER.info("{} 10 s de poussée en boucle : aucun remaillage, index inchangé", TAG);
	}

	/**
	 * Solidarité (critère 6) : vaisseau lancé à 100 m/s qui tourne à π rad/s, propulseurs à fond ; à chaque image, l'origine et l'axe de
	 * la première bouche dessinée (pose du rappel de géométrie) coïncident avec ceux de la bouche portée par la pose de rendu de l'image
	 * (double précision) à 1e-4 bloc et 0,01° près, sur 200 images au moins (plusieurs passages devant la caméra).
	 */
	private static void solidity(ClientGameTestContext context, TestServerContext server, BlockPos start) {
		ShipBlockStorage storage = testShip(Kind.HYDROGEN, 2);
		// Sans gyroscope : rien n'arrête la rotation imposée.
		storage.setBlockState(new BlockPos(2, 3, 1), ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
		int shipId = spawn(server, SpaceDimensions.SPACE, storage, start, ship -> ship.control().setDampeners(false));
		// Caméra à 40 blocs de la trajectoire, au milieu : le vaisseau reste dans le champ environ une seconde par passage.
		Vec3 camera = new Vec3(start.getX() + 62.0, start.getY() + 6.0, start.getZ() + 40.0);
		look(server, camera, new Vec3(start.getX() + 62.0, start.getY(), start.getZ()));
		context.runOnClient(minecraft -> ThrusterPlumeRenderer.setSolidityProbe(true));
		drive(shipId, FULL);
		int frames = 0;
		for (int pass = 0; pass < 12 && frames < 200; pass++) {
			server.runOnServer(s -> {
				ShipEntity ship = (ShipEntity) s.getLevel(SpaceDimensions.SPACE).getEntity(shipId);
				ship.setPose(new Vector3d(start.getX(), start.getY(), start.getZ()).add(ship.getCenterOfMass()), new Quaterniond());
				ship.setVelocity(new Vector3d(100.0, 0.0, 0.0));
				ship.setAngularVelocity(new Vector3d(Math.PI, 0.0, 0.0));
			});
			context.waitTicks(25);
			frames = context.computeOnClient(minecraft -> ThrusterPlumeRenderer.solidityFrames());
		}
		double origin = context.computeOnClient(minecraft -> ThrusterPlumeRenderer.maxOriginError());
		double axis = Math.toDegrees(context.computeOnClient(minecraft -> ThrusterPlumeRenderer.maxAxisError()));
		context.runOnClient(minecraft -> ThrusterPlumeRenderer.setSolidityProbe(false));
		stop(shipId);
		SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "%s solidarité à 100 m/s et π rad/s : %d images, écart d'origine %.2e bloc, d'axe %.2e°", TAG,
			frames, origin, axis));
		check(frames >= 200, "images mesurées : " + frames);
		check(origin <= 1.0e-4, "écart d'origine du panache : " + origin + " bloc");
		check(axis <= 0.01, "écart d'axe du panache : " + axis + "°");
	}

	static String pos(BlockPos pos) {
		return pos.getX() + " " + pos.getY() + " " + pos.getZ();
	}

	/** Dimension où se trouve le joueur de test (les téléportations de la console partiraient sinon vers l'overworld). */
	private static ResourceKey<Level> dimension = Level.OVERWORLD;

	/** Caméra (joueur spectateur) en {@code eye}, regard vers {@code target}, dans la dimension courante du test. */
	static void look(TestServerContext server, Vec3 eye, Vec3 target) {
		look(server, dimension, eye, target);
	}

	/** Caméra (joueur spectateur) en {@code eye}, regard vers {@code target}, dans {@code dimension}. */
	static void look(TestServerContext server, ResourceKey<Level> dimension, Vec3 eye, Vec3 target) {
		Vec3 d = target.subtract(eye);
		float yaw = (float) Math.toDegrees(Math.atan2(-d.x, d.z));
		float pitch = (float) -Math.toDegrees(Math.atan2(d.y, Math.sqrt(d.x * d.x + d.z * d.z)));
		server.runCommand(String.format(Locale.ROOT, "execute in %s run tp @a %.3f %.3f %.3f %.2f %.2f", dimension.identifier(), eye.x, eye.y - 1.62,
			eye.z, yaw, pitch));
	}
}
