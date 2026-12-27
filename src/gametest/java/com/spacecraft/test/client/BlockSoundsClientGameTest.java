package com.spacecraft.test.client;

import com.spacecraft.SpaceCraft;
import com.spacecraft.client.gps.GpsScreen;
import com.spacecraft.client.logic.LogicButton;
import com.spacecraft.client.sound.ShutterSounds;
import com.spacecraft.client.tabs.InventoryTabs;
import com.spacecraft.combat.BlastJobs;
import com.spacecraft.combat.CrashBlasts;
import com.spacecraft.combat.ModExplosions;
import com.spacecraft.combat.Shooter;
import com.spacecraft.combat.WeaponBlasts;
import com.spacecraft.combat.WeaponBlockEntity;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.block.door.DoorGroups;
import com.spacecraft.content.block.door.HangarShutterBlock;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.content.blockentity.CargoContainerBlockEntity;
import com.spacecraft.content.blockentity.life.GasTankBlockEntity;
import com.spacecraft.content.blockentity.power.ReactorBlockEntity;
import com.spacecraft.content.blockentity.ship.ConnectorBlockEntity;
import com.spacecraft.content.item.ConstructionToolItem;
import com.spacecraft.core.OreType;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.grid.construction.ConstructionService;
import com.spacecraft.grid.construction.ConstructionState;
import com.spacecraft.grid.gas.GasType;
import com.spacecraft.grid.staticgrid.StaticGridManager;
import com.spacecraft.logic.ButtonPanelLayout;
import com.spacecraft.network.payload.ConstructionSelectPayload;
import com.spacecraft.pressure.PressureService;
import com.spacecraft.pressure.Room;
import com.spacecraft.pressure.world.WorldRoomManager;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.ModItems;
import com.spacecraft.registry.SESound;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.attach.AttachFrames;
import com.spacecraft.ship.dock.ConnectorEject;
import com.spacecraft.survival.SuitService;
import com.spacecraft.survival.SuitSettings;
import com.spacecraft.test.Footprints;
import com.spacecraft.tools.ShipToolBlockEntity;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.client.sounds.SoundEventListener;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.joml.Vector3d;
import org.lwjgl.glfw.GLFW;

/**
 * Sons du mod tels que le client les joue vraiment (docs/BLOCK_SOUNDS_DESIGN.md §7), relevés par un {@link SoundEventListener} du moteur
 * audio pendant de vrais gestes : marcher et tomber sur les trois matières, frapper, poser, souder, meuler, forer, peindre, remplir et vider une
 * bouteille, commander une bouche d'aération, un panneau de boutons et les trois sortes de portes (celle à caisson aussi à bord d'un vaisseau),
 * tirer à la gatling et au missile, essuyer une explosion, un réacteur, une décompression et un choc, cliquer dans un écran.
 *
 * <p>Pour chaque son : le volume entendu à la source (code × {@code sounds.json}) et la portée sont ceux de la page d'écoute, la hauteur
 * est 1 (hors tirages voulus), et aucun son de Minecraft ne se mêle à ceux du mod. Le journal donne chaque son avec son tick, son fichier,
 * son gain à la distance du joueur et sa hauteur ({@code [sons-client]}), et les canaux audio pris au plus fort d'un combat. Le volume
 * général est réglé très bas pendant le test : le moteur joue pour de bon, presque sans bruit.
 */
public class BlockSoundsClientGameTest implements FabricClientGameTest {
	private static final int FLOOR_Y = -60;
	private static final double QUIET = 0.02;
	private static final Pattern CHANNELS = Pattern.compile("Sounds: (\\d+)/(\\d+) \\+ (\\d+)/(\\d+)");

	/** Un son joué : tick du test, événement, fichier, volume et hauteur (produits avec ceux de sounds.json), distance, portée. */
	private record Heard(long tick, Identifier event, Identifier file, float volume, float pitch, double distance, float range) {
		/** Gain à la position du joueur, comme le calcule Minecraft. */
		double gain() {
			return Math.min(1.0, volume) * (Float.isInfinite(range) ? 1.0 : Math.max(0.0, 1.0 - distance / range));
		}
	}

	private final List<Heard> heard = new ArrayList<>();
	private final List<Heard> everything = new ArrayList<>();
	private final List<String> problems = Collections.synchronizedList(new ArrayList<>());
	private long tick;

	@Override
	public void runTest(ClientGameTestContext context) {
		if (!ClientTestFilter.enabled(this)) {
			return;
		}
		double master = context.computeOnClient(minecraft -> minecraft.options.getSoundSourceOptionInstance(SoundSource.MASTER).get());
		SoundEventListener listener = (sound, events, range) -> {
			Vec3 ear = Minecraft.getInstance().getSoundManager().getListenerTransform().position();
			boolean relative = sound.isRelative() || sound.getAttenuation() == SoundInstance.Attenuation.NONE;
			Heard one = new Heard(tick, sound.getIdentifier(), sound.getSound().getLocation(), sound.getVolume(), Mth.clamp(sound.getPitch(), 0.5F, 2.0F),
				relative ? 0.0 : ear.distanceTo(new Vec3(sound.getX(), sound.getY(), sound.getZ())), relative ? Float.POSITIVE_INFINITY : range);
			heard.add(one);
			everything.add(one);
		};
		try (TestSingleplayerContext world = context.worldBuilder().create()) {
			TestServerContext server = world.getServer();
			world.getConnection().waitForChunksRender();
			server.runCommand("time set noon");
			server.runCommand("weather clear");
			server.runCommand("gamerule advance_time false");
			server.runCommand("gamerule spawn_mobs false");
			server.runCommand("gamemode survival @a");
			server.runCommand("effect give @a minecraft:resistance infinite 4 true");
			context.runOnClient(minecraft -> {
				HudVisibility.hide(minecraft, false);
				minecraft.options.getSoundSourceOptionInstance(SoundSource.MASTER).set(QUIET);
				minecraft.getSoundManager().addListener(listener);
			});
			walk(context, server);
			fall(context, server);
			strike(context, server);
			place(context, server);
			weld(context, server);
			grind(context, server);
			drill(context, server);
			paint(context, server);
			bottle(context, server);
			slidingDoor(context, server);
			hangarDoor(context, server);
			shutter(context, server);
			shutterReversed(context, server);
			shutterOnBoard(context, server);
			vent(context, server);
			panel(context, server);
			shipTools(context, server);
			connector(context, server);
			gatling(context, server);
			missile(context, server);
			explosion(context, server);
			reactor(context, server);
			decompression(context, server);
			collision(context, server);
			screen(context);
			fight(context, server);
			onlyKnownMinecraftSounds();
			if (!problems.isEmpty()) {
				throw new AssertionError(problems.size() + " écarts :\n" + String.join("\n", problems));
			}
		} finally {
			context.runOnClient(minecraft -> {
				minecraft.getSoundManager().removeListener(listener);
				minecraft.options.getSoundSourceOptionInstance(SoundSource.MASTER).set(master);
			});
		}
	}

	// --- Gestes ------------------------------------------------------------------------------------------------------

	/** Huit pas ou plus sur chacune des trois matières. */
	private void walk(ClientGameTestContext context, TestServerContext server) {
		String[] floors = {"light_armor_block", "heavy_armor_block", "window_block"};
		SESound[] steps = {SESound.METAL_STEP, SESound.HEAVY_ARMOR_STEP, SESound.ARMORED_GLASS_STEP};
		for (int i = 0; i < floors.length; i++) {
			int x = 6 * i;
			server.runCommand(String.format(Locale.ROOT, "fill %d %d 0 %d %d 22 spacecraft:%s", x, FLOOR_Y - 1, x + 2, FLOOR_Y - 1, floors[i]));
			server.runCommand(String.format(Locale.ROOT, "tp @a %.1f %d 1.5 0 0", x + 1.5, FLOOR_Y));
			ticks(context, 10);
			begin("marche_" + floors[i]);
			context.getInput().holdKey(options -> options.keyUp);
			ticks(context, 65);
			context.getInput().releaseKey(options -> options.keyUp);
			ticks(context, 5);
			List<Heard> played = expect(steps[i], 6, 12);
			for (int k = 1; k < played.size(); k++) {
				long gap = played.get(k).tick - played.get(k - 1).tick;
				check(gap >= 5 && gap <= 10, "pas à " + gap + " ticks d'écart sur " + floors[i]);
			}
		}
	}

	/** Chute de six blocs sur chacune des trois matières. */
	private void fall(ClientGameTestContext context, TestServerContext server) {
		SESound[] falls = {SESound.METAL_FALL, SESound.HEAVY_ARMOR_FALL, SESound.ARMORED_GLASS_FALL};
		for (int i = 0; i < falls.length; i++) {
			begin("chute_" + i);
			server.runCommand(String.format(Locale.ROOT, "tp @a %.1f %d 4.5 0 0", 6 * i + 1.5, FLOOR_Y + 6));
			ticks(context, 30);
			expect(falls[i], 1, 1);
		}
	}

	/** Bloc de métal frappé à la main, bouton tenu : un son toutes les 4 ticks, et le bloc ne casse pas. */
	private void strike(ClientGameTestContext context, TestServerContext server) {
		BlockPos wall = new BlockPos(30, FLOOR_Y + 1, 10);
		set(server, wall, "light_armor_block");
		face(context, server, wall, 2.0);
		begin("frappe");
		context.getInput().holdKey(options -> options.keyAttack);
		ticks(context, 30);
		context.getInput().releaseKey(options -> options.keyAttack);
		ticks(context, 3);
		expect(SESound.METAL_HIT, 6, 9);
		String[] others = {"heavy_armor_block", "window_block"};
		SESound[] hits = {SESound.HEAVY_ARMOR_HIT, SESound.ARMORED_GLASS_HIT};
		for (int i = 0; i < others.length; i++) {
			set(server, wall, others[i]);
			ticks(context, 3);
			begin("frappe_" + others[i]);
			context.getInput().holdKey(options -> options.keyAttack);
			ticks(context, 30);
			context.getInput().releaseKey(options -> options.keyAttack);
			ticks(context, 3);
			expect(hits[i], 6, 9);
		}
	}

	/** Pose à l'outil de construction, contre un bloc de pierre : les trois matières. */
	private void place(ClientGameTestContext context, TestServerContext server) {
		SESound[] sounds = {SESound.METAL_PLACE, SESound.HEAVY_ARMOR_PLACE, SESound.ARMORED_GLASS_PLACE};
		Block[] blocks = {ModBlocks.LIGHT_ARMOR_BLOCK, ModBlocks.HEAVY_ARMOR_BLOCK, ModBlocks.WINDOW_BLOCK};
		for (int i = 0; i < blocks.length; i++) {
			Block block = blocks[i];
			BlockPos support = new BlockPos(40 + 6 * i, FLOOR_Y + 1, 10);
			server.runCommand("setblock " + pos(support) + " minecraft:stone");
			server.runCommand("clear @a");
			server.runCommand("item replace entity @a weapon.mainhand with spacecraft:construction_tool");
			server.runCommand("give @a spacecraft:steel_plate 64");
			server.runCommand("give @a spacecraft:girder 64");
			server.runCommand("give @a spacecraft:bulletproof_glass 64");
			server.runOnServer(s -> ConstructionToolItem.select(player(s), InteractionHand.MAIN_HAND, BuiltInRegistries.BLOCK.getKey(block),
				ConstructionSelectPayload.AUTO));
			face(context, server, support, 3.0);
			begin("pose_" + BuiltInRegistries.BLOCK.getKey(block).getPath());
			context.getInput().pressKey(options -> options.keyUse);
			ticks(context, 6);
			check(server.computeOnServer(s -> s.overworld().getBlockState(support.north()).is(block)), "bloc non posé : " + block);
			expect(sounds[i], 1, 1);
		}
	}

	/** Soudeuse à main sur un squelette d'armure légère, jusqu'à la fin : un son toutes les 4 ticks, puis le verrou. */
	private void weld(ClientGameTestContext context, TestServerContext server) {
		BlockPos wall = new BlockPos(60, FLOOR_Y + 1, 10);
		set(server, wall, "light_armor_block[build_stage=" + BuildStage.FRAME.getSerializedName() + "]");
		server.runOnServer(s -> ConstructionService.set(StaticGridManager.get(s.overworld()).contextAt(wall), wall, new ConstructionState(1, 1.0F)));
		server.runCommand("clear @a");
		server.runCommand("item replace entity @a weapon.mainhand with spacecraft:welder");
		server.runCommand("give @a spacecraft:steel_plate 64");
		face(context, server, wall, 2.0);
		begin("soudure");
		context.getInput().holdKey(options -> options.keyUse);
		ticks(context, 60);
		context.getInput().releaseKey(options -> options.keyUse);
		ticks(context, 5);
		every(expect(SESound.HAND_WELDER, 8, 16), SESound.TOOL_INTERVAL);
		expect(SESound.WELD_COMPLETE, 1, 1);
	}

	/** Meuleuse à main sur les trois matières, jusqu'au démontage. */
	private void grind(ClientGameTestContext context, TestServerContext server) {
		String[] blocks = {"light_armor_block", "heavy_armor_block", "window_block"};
		SESound[] sounds = {SESound.METAL_BREAK, SESound.HEAVY_ARMOR_BREAK, SESound.ARMORED_GLASS_BREAK};
		for (int i = 0; i < blocks.length; i++) {
			BlockPos wall = new BlockPos(70 + 6 * i, FLOOR_Y + 1, 10);
			set(server, wall, blocks[i]);
			server.runCommand("clear @a");
			server.runCommand("item replace entity @a weapon.mainhand with spacecraft:grinder");
			face(context, server, wall, 2.0);
			begin("meuleuse_" + blocks[i]);
			context.getInput().holdKey(options -> options.keyUse);
			for (int t = 0; t < 120 && !server.computeOnServer(s -> s.overworld().getBlockState(wall).isAir()); t++) {
				ticks(context, 1);
			}
			context.getInput().releaseKey(options -> options.keyUse);
			ticks(context, 5);
			check(server.computeOnServer(s -> s.overworld().getBlockState(wall).isAir()), blocks[i] + " pas démonté");
			every(expect(SESound.HAND_GRINDER, 4, 25), SESound.TOOL_INTERVAL);
			expect(sounds[i], 1, 1);
		}
	}

	/** Foreuse à main dans la pierre : le contact du mod, la casse de la roche reste celle de Minecraft. */
	private void drill(ClientGameTestContext context, TestServerContext server) {
		// Deux couches de pierre, vite percées, puis de l'obsidienne : la foreuse garde de quoi forer jusqu'au bout.
		server.runCommand("fill 84 " + FLOOR_Y + " 10 88 " + (FLOOR_Y + 3) + " 11 minecraft:stone");
		server.runCommand("fill 84 " + FLOOR_Y + " 12 88 " + (FLOOR_Y + 3) + " 13 minecraft:obsidian");
		server.runCommand("clear @a");
		server.runCommand("item replace entity @a weapon.mainhand with spacecraft:hand_drill");
		face(context, server, new BlockPos(86, FLOOR_Y + 1, 10), 2.0);
		begin("foreuse");
		context.getInput().holdKey(options -> options.keyUse);
		ticks(context, 32);
		context.getInput().releaseKey(options -> options.keyUse);
		ticks(context, 5);
		for (Heard one : expect(SESound.HAND_DRILL, 5, 9)) {
			// Le bloc visé change quand la roche cède : un son peut sauter, jamais tomber hors du pas.
			check((one.tick - find(SESound.HAND_DRILL).getFirst().tick) % SESound.TOOL_INTERVAL == 0, "foreuse hors du pas : " + one);
		}
	}

	/** Pistolet à peinture, clic tenu sur un bloc : un son, puis plus rien tant que la couleur ne change pas. */
	private void paint(ClientGameTestContext context, TestServerContext server) {
		BlockPos wall = new BlockPos(94, FLOOR_Y + 1, 10);
		set(server, wall, "light_armor_block");
		server.runCommand("clear @a");
		server.runCommand("item replace entity @a weapon.mainhand with spacecraft:paint_gun");
		face(context, server, wall, 2.0);
		begin("peinture");
		context.getInput().holdKey(options -> options.keyUse);
		ticks(context, 12);
		context.getInput().releaseKey(options -> options.keyUse);
		ticks(context, 5);
		expect(SESound.PAINT, 1, 1);
	}

	/** Bouteille d'oxygène remplie d'un clic sur un réservoir, puis vidée d'un clic en l'air dans la combinaison. */
	private void bottle(ClientGameTestContext context, TestServerContext server) {
		BlockPos tank = new BlockPos(90, FLOOR_Y + 1, 30);
		set(server, tank, "oxygen_tank");
		server.runCommand("clear @a");
		server.runCommand("item replace entity @a weapon.mainhand with spacecraft:oxygen_bottle");
		face(context, server, tank, 2.0);
		server.runOnServer(s -> {
			GasTankBlockEntity gas = (GasTankBlockEntity) s.overworld().getBlockEntity(tank);
			gas.setGasAmount(GasType.OXYGEN, gas.capacity());
			// À moitié : sous un quart, la combinaison viderait la bouteille d'elle-même, sans son.
			SuitService.runtime(player(s)).setOxygen(SuitSettings.oxygenCapacity * 0.5);
		});
		begin("bouteille_remplie");
		context.getInput().pressKey(options -> options.keyUse);
		ticks(context, 6);
		expect(SESound.GAS_BOTTLE_FILL, 1, 1);
		lookAt(context, Vec3.atCenterOf(tank).add(0.0, 30.0, -20.0));
		ticks(context, 3);
		begin("bouteille_videe");
		context.getInput().pressKey(options -> options.keyUse);
		ticks(context, 6);
		expect(SESound.GAS_BOTTLE_EMPTY, 1, 1);
	}

	/** Porte coulissante, d'un clic : un son dès l'ordre, un autre à la fermeture. */
	private void slidingDoor(ClientGameTestContext context, TestServerContext server) {
		BlockPos lower = new BlockPos(100, FLOOR_Y, 10);
		server.runCommand("clear @a");
		server.runCommand("setblock " + pos(lower.below()) + " spacecraft:light_armor_block");
		server.runCommand("item replace entity @a weapon.mainhand with spacecraft:construction_tool");
		server.runCommand("give @a spacecraft:steel_plate 64");
		server.runCommand("fill 98 " + (FLOOR_Y - 1) + " 6 102 " + (FLOOR_Y - 1) + " 12 spacecraft:light_armor_block");
		server.runOnServer(s -> ConstructionToolItem.select(player(s), InteractionHand.MAIN_HAND, BuiltInRegistries.BLOCK.getKey(ModBlocks.SLIDING_DOOR),
			ConstructionSelectPayload.AUTO));
		server.runCommand("gamemode creative @a");
		server.runCommand("tp @a 100.5 " + FLOOR_Y + " 7.5 0 0");
		ticks(context, 5);
		lookAt(context, new Vec3(100.5, FLOOR_Y, 10.5));
		ticks(context, 2);
		context.getInput().pressKey(options -> options.keyUse);
		ticks(context, 5);
		check(server.computeOnServer(s -> s.overworld().getBlockState(lower).is(ModBlocks.SLIDING_DOOR)), "porte non posée");
		server.runCommand("clear @a");
		server.runCommand("gamemode survival @a");
		ticks(context, 3);
		lookAt(context, Vec3.atCenterOf(lower));
		ticks(context, 2);
		begin("porte_ouverture");
		long order = tick;
		context.getInput().pressKey(options -> options.keyUse);
		ticks(context, 30);
		for (Heard open : expect(SESound.SLIDING_DOOR_OPEN, 1, 1)) {
			check(open.tick - order <= 4, "son de porte " + (open.tick - order) + " ticks après le clic");
		}
		begin("porte_fermeture");
		server.runOnServer(s -> {
			GridContext grid = StaticGridManager.get(s.overworld()).contextAt(lower);
			DoorGroups.setTarget(grid, DoorGroups.collect(grid, lower), false, null);
		});
		ticks(context, 30);
		expect(SESound.SLIDING_DOOR_CLOSE, 1, 1);
	}

	/** Porte de hangar de neuf blocs, d'un clic : un seul son par course. */
	private void hangarDoor(ClientGameTestContext context, TestServerContext server) {
		BlockPos corner = new BlockPos(104, FLOOR_Y, 30);
		server.runCommand("fill " + pos(corner) + " " + pos(corner.offset(2, 2, 0)) + " spacecraft:hangar_door[facing=south]");
		server.runCommand("clear @a");
		face(context, server, corner.offset(1, 1, 0), 2.5);
		begin("hangar_ouverture");
		long order = tick;
		context.getInput().pressKey(options -> options.keyUse);
		ticks(context, 40);
		for (Heard open : expect(SESound.HANGAR_DOOR_OPEN, 1, 1)) {
			check(open.tick - order <= 4, "son de porte de hangar " + (open.tick - order) + " ticks après le clic");
		}
		begin("hangar_fermeture");
		server.runOnServer(s -> {
			GridContext grid = StaticGridManager.get(s.overworld()).contextAt(corner);
			DoorGroups.setTarget(grid, DoorGroups.collect(grid, corner), false, null);
		});
		ticks(context, 40);
		expect(SESound.HANGAR_DOOR_CLOSE, 1, 1);
	}

	/** Porte à caisson de quatre blocs : départ, course, arrivée, une fois chacun, à la fermeture comme à l'ouverture. */
	private void shutter(ClientGameTestContext context, TestServerContext server) {
		BlockPos caisson = new BlockPos(110, FLOOR_Y + 4, 12);
		set(server, caisson, "hangar_shutter[orientation=down_z]");
		server.runCommand("tp @a 110.5 " + FLOOR_Y + " 7.5 0 -10");
		ticks(context, 10);
		for (boolean open : new boolean[] {false, true}) {
			begin("caisson_" + (open ? "ouverture" : "fermeture"));
			server.runOnServer(s -> {
				ServerLevel level = s.overworld();
				check(HangarShutterBlock.command(StaticGridManager.get(level).contextAt(caisson), caisson, open, player(s)), "ordre refusé");
			});
			ticks(context, 60);
			List<Heard> starts = expect(SESound.SHUTTER_START, 1, 1);
			// La boucle entre en un tick : elle part à la moitié de son volume.
			List<Heard> loops = of(SESound.SHUTTER_LOOP);
			check(loops.size() == 1 && Math.abs(loops.getFirst().volume - 0.5F * SESound.SHUTTER_LOOP.volume()) < 1.0e-3, "boucle du rideau : " + loops);
			List<Heard> ends = expect(SESound.SHUTTER_END, 1, 1);
			if (!starts.isEmpty() && !loops.isEmpty() && !ends.isEmpty()) {
				long loop = loops.getFirst().tick - starts.getFirst().tick;
				long whole = ends.getFirst().tick - starts.getFirst().tick;
				log("caisson : boucle " + loop + " ticks après le départ, arrivée " + whole + " ticks après");
				check(loop >= 7 && loop <= 10 && whole >= 28 && whole <= 40, "enchaînement du rideau : " + loop + ", " + whole);
			}
			check(context.computeOnClient(minecraft -> ShutterSounds.moving()) == 0, "porte encore suivie");
		}
	}

	/** Porte de deux caissons, fermée depuis l'un et rouverte en route depuis l'autre : une seule porte suivie, une seule arrivée. */
	private void shutterReversed(ClientGameTestContext context, TestServerContext server) {
		BlockPos left = new BlockPos(112, FLOOR_Y + 4, 30);
		BlockPos right = left.east();
		set(server, left, "hangar_shutter[orientation=down_z]");
		set(server, right, "hangar_shutter[orientation=down_z]");
		server.runCommand("tp @a 113 " + FLOOR_Y + " 25.5 0 -10");
		ticks(context, 10);
		begin("caisson_inverse");
		order(server, left, false);
		ticks(context, 17);
		order(server, right, true);
		ticks(context, 5);
		int moving = context.computeOnClient(minecraft -> ShutterSounds.moving());
		check(moving == 1, "portes suivies après l'inversion : " + moving);
		ticks(context, 50);
		expect(SESound.SHUTTER_START, 2, 2);
		check(of(SESound.SHUTTER_LOOP).size() <= 2, "boucles du rideau inversé");
		expect(SESound.SHUTTER_END, 1, 1);
		check(context.computeOnClient(minecraft -> ShutterSounds.moving()) == 0, "porte encore suivie");
		begin("caisson_annule");
		order(server, left, false);
		ticks(context, 1);
		order(server, right, true);
		ticks(context, 30);
		check(of(SESound.SHUTTER_START).size() <= 1, "départs d'un ordre annulé");
		check(of(SESound.SHUTTER_LOOP).isEmpty() && of(SESound.SHUTTER_END).isEmpty(), "course jouée pour un ordre annulé");
	}

	private void order(TestServerContext server, BlockPos caisson, boolean open) {
		server.runOnServer(s -> check(HangarShutterBlock.command(StaticGridManager.get(s.overworld()).contextAt(caisson), caisson, open, player(s)),
			"ordre refusé"));
	}

	/** À bord d'un vaisseau, déplacé pendant la course : le son sort du caisson, et le client lit l'avancement dans les blocs du vaisseau. */
	private void shutterOnBoard(ClientGameTestContext context, TestServerContext server) {
		BlockPos caisson = new BlockPos(200, FLOOR_Y + 7, 12);
		server.runCommand("fill " + pos(caisson.offset(-1, 1, 0)) + " " + pos(caisson.offset(1, 1, 0)) + " spacecraft:light_armor_block");
		set(server, caisson, "hangar_shutter[orientation=down_z]");
		server.runCommand("tp @a 200.5 " + FLOOR_Y + " 7.5 0 -10");
		ticks(context, 5);
		server.runCommand("spacecraft ship assemble " + pos(caisson.above()));
		ticks(context, 5);
		BlockPos[] local = new BlockPos[1];
		int id = server.computeOnServer(s -> {
			ShipEntity ship = ShipManager.get(s.overworld()).nearest(Vec3.atCenterOf(caisson), 4.0)
				.orElseThrow(() -> new AssertionError("vaisseau de la porte non assemblé"));
			ship.setAnchored(true);
			local[0] = BlockPos.containing(ship.getTransform().toLocal(Vec3.atCenterOf(caisson)));
			return ship.getId();
		});
		ticks(context, 5);
		for (boolean open : new boolean[] {false, true}) {
			begin("caisson_a_bord_" + (open ? "ouverture" : "fermeture"));
			double before = distance(context, server, id, local[0]);
			server.runOnServer(s -> check(HangarShutterBlock.command(ship(s, id).gridContext(), local[0], open, player(s)), "ordre refusé à bord"));
			ticks(context, 12);
			server.runOnServer(s -> {
				ShipEntity ship = ship(s, id);
				ship.setPose(new Vector3d(ship.getTransform().position()).add(open ? -5.0 : 5.0, 0.0, 0.0), new Quaterniond(ship.getTransform().rotation()));
			});
			ticks(context, 40);
			double after = distance(context, server, id, local[0]);
			for (Heard start : expect(SESound.SHUTTER_START, 1, 1)) {
				check(Math.abs(start.distance - before) < 0.2, "départ à " + start.distance + " blocs, caisson à " + before);
			}
			check(of(SESound.SHUTTER_LOOP).size() == 1, "boucle du rideau à bord");
			for (Heard end : expect(SESound.SHUTTER_END, 1, 1)) {
				check(Math.abs(end.distance - after) < 0.2 && Math.abs(after - before) > 1.0, "arrivée à " + end.distance + " blocs, caisson à " + after);
			}
			check(context.computeOnClient(minecraft -> ShutterSounds.moving()) == 0, "porte à bord encore suivie");
		}
		server.runOnServer(s -> ship(s, id).discard());
	}

	private static ShipEntity ship(MinecraftServer server, int id) {
		return ShipManager.get(server.overworld()).byId(id);
	}

	/** Distance de l'oreille du joueur au centre du bloc {@code local} du vaisseau, selon la pose du serveur. */
	private static double distance(ClientGameTestContext context, TestServerContext server, int id, BlockPos local) {
		Vec3 at = server.computeOnServer(s -> ship(s, id).getTransform().toWorld(Vec3.atCenterOf(local)));
		return context.computeOnClient(minecraft -> minecraft.getSoundManager().getListenerTransform().position().distanceTo(at));
	}

	/** Bouche d'aération basculée accroupi, deux fois : aspire (plus grave), puis souffle (plus aigu). */
	private void vent(ClientGameTestContext context, TestServerContext server) {
		BlockPos vent = new BlockPos(210, FLOOR_Y + 1, 10);
		set(server, vent, "air_vent");
		server.runCommand("clear @a");
		face(context, server, vent, 2.0);
		context.getInput().holdKey(options -> options.keyShift);
		ticks(context, 6);
		lookAt(context, new Vec3(vent.getX() + 0.5, vent.getY() + 0.5, vent.getZ()));
		ticks(context, 3);
		for (float pitch : new float[] {SESound.VENT_INTAKE_PITCH, SESound.VENT_OUTLET_PITCH}) {
			begin("bouche_" + (pitch < 1.0F ? "aspire" : "souffle"));
			context.getInput().pressKey(options -> options.keyUse);
			ticks(context, 8);
			one(SESound.AIR_VENT_TOGGLE, SESound.AIR_VENT_TOGGLE.volume(), SESound.AIR_VENT_TOGGLE.volume(), pitch, pitch);
		}
		context.getInput().releaseKey(options -> options.keyShift);
		ticks(context, 5);
	}

	/** Panneau de boutons : refus sans courant, puis accepté. */
	private void panel(ClientGameTestContext context, TestServerContext server) {
		BlockPos panel = new BlockPos(220, FLOOR_Y + 1, 10);
		set(server, panel, "button_panel[facing=north]");
		face(context, server, panel, 2.0);
		double[] pixel = ButtonPanelLayout.centerPixel(0);
		lookAt(context, Vec3.atLowerCornerOf(panel).add(ButtonPanelLayout.pointAt(Direction.NORTH, pixel[0], pixel[1])));
		ticks(context, 3);
		begin("bouton_sans_courant");
		context.getInput().pressKey(options -> options.keyUse);
		ticks(context, 6);
		expect(SESound.BUTTON_DENY, 1, 1);
		check(of(SESound.BUTTON_ACCEPT).isEmpty(), "bouton accepté sans courant");
		battery(server, panel.south());
		ticks(context, 20);
		begin("bouton_accepte");
		context.getInput().pressKey(options -> options.keyUse);
		ticks(context, 6);
		expect(SESound.BUTTON_ACCEPT, 1, 1);
		check(of(SESound.BUTTON_DENY).isEmpty(), "bouton refusé avec du courant");
	}

	private static void battery(TestServerContext server, BlockPos pos) {
		set(server, pos, "battery");
		server.runOnServer(s -> {
			BatteryBlockEntity battery = (BatteryBlockEntity) s.overworld().getBlockEntity(pos);
			battery.setStored(battery.capacity());
		});
	}

	/** Foreuse, meuleuse et soudeuse de vaisseau au travail : un son toutes les 4 ticks. */
	private void shipTools(ClientGameTestContext context, TestServerContext server) {
		String[] tools = {"ship_drill", "ship_grinder", "ship_welder"};
		SESound[] sounds = {SESound.SHIP_DRILL, SESound.SHIP_GRINDER, SESound.SHIP_WELDER};
		for (int i = 0; i < tools.length; i++) {
			BlockPos tool = new BlockPos(230 + 10 * i, FLOOR_Y + 3, 10);
			BlockPos target = tool.east(2);
			server.runCommand("setblock " + pos(tool.west()) + " spacecraft:small_cargo_container");
			battery(server, tool.west().above());
			set(server, tool, tools[i] + "[facing=east]");
			if (sounds[i] == SESound.SHIP_DRILL) {
				server.runCommand("fill " + pos(tool.offset(1, -1, -1)) + " " + pos(tool.offset(4, 1, 1)) + " minecraft:obsidian");
			} else {
				set(server, target, "heavy_armor_block");
			}
			boolean welder = sounds[i] == SESound.SHIP_WELDER;
			server.runOnServer(s -> {
				ServerLevel level = s.overworld();
				if (welder) {
					ConstructionService.set(StaticGridManager.get(level).contextAt(target), target, new ConstructionState(1, 1.0F));
					((CargoContainerBlockEntity) level.getBlockEntity(tool.west())).setItem(0, new ItemStack(ModItems.STEEL_PLATE, 64));
				}
			});
			server.runCommand(String.format(Locale.ROOT, "tp @a %.1f %d 6.5 -45 0", tool.getX() + 0.5, FLOOR_Y));
			ticks(context, 20);
			begin("outil_" + tools[i]);
			server.runOnServer(s -> ((ShipToolBlockEntity) s.overworld().getBlockEntity(tool)).setContinuous(true));
			ticks(context, 25);
			server.runOnServer(s -> ((ShipToolBlockEntity) s.overworld().getBlockEntity(tool)).setContinuous(false));
			ticks(context, 5);
			every(expect(sounds[i], 3, 7), SESound.TOOL_INTERVAL);
		}
	}

	/** Connecteur en mode Éjecter, cargo plein : le réseau lui pousse des objets, il les détruit avec un son. */
	private void connector(ClientGameTestContext context, TestServerContext server) {
		BlockPos cargo = new BlockPos(260, FLOOR_Y + 1, 10);
		server.runCommand("setblock " + pos(cargo) + " spacecraft:small_cargo_container");
		set(server, cargo.east(), "connector[facing=east]");
		server.runCommand("tp @a 262.5 " + FLOOR_Y + " 6.5 0 0");
		ticks(context, 10);
		server.runOnServer(s -> {
			ServerLevel level = s.overworld();
			CargoContainerBlockEntity container = (CargoContainerBlockEntity) level.getBlockEntity(cargo);
			for (int slot = 0; slot < container.getContainerSize(); slot++) {
				container.setItem(slot, new ItemStack(Items.DIRT, 64));
			}
			((ConnectorBlockEntity) level.getBlockEntity(cargo.east())).setTransferMode(ConnectorBlockEntity.TransferMode.EJECT);
		});
		ticks(context, ConnectorEject.ARM_TICKS + 5);
		begin("connecteur");
		server.runOnServer(s -> {
			ItemStack rest = StaticGridManager.get(s.overworld()).gridAt(cargo).conveyorNetwork(cargo).push(new ItemStack(Items.COBBLESTONE, 8), null);
			check(rest.isEmpty(), "objets non éjectés : " + rest);
		});
		ticks(context, 8);
		expect(SESound.CONNECTOR_EJECT, 1, 1);
	}

	private static final UUID GUN_OWNER = UUID.fromString("5e5e5e5e-0000-4000-8000-000000000003");

	private static void gun(TestServerContext server, BlockPos pos) {
		server.runCommand("setblock " + pos(pos.west()) + " spacecraft:small_cargo_container");
		server.runCommand("setblock " + pos(pos) + " spacecraft:gatling_gun[facing=east]");
		server.runOnServer(s -> {
			ServerLevel level = s.overworld();
			((CargoContainerBlockEntity) level.getBlockEntity(pos.west())).setItem(0, new ItemStack(ModItems.GATLING_AMMO, 16));
			((WeaponBlockEntity) level.getBlockEntity(pos)).setPlacer(GUN_OWNER);
		});
	}

	private static void shoot(TestServerContext server, BlockPos pos, boolean fire) {
		server.runOnServer(s -> ((WeaponBlockEntity) s.overworld().getBlockEntity(pos)).setContinuous(fire));
	}

	/** Gatling du monde, joueur à côté : deux coups par fichier, un fichier toutes les 4 ticks. */
	private void gatling(ClientGameTestContext context, TestServerContext server) {
		BlockPos gun = new BlockPos(120, FLOOR_Y + 1, 10);
		server.runCommand("tp @a 120.5 " + FLOOR_Y + " 7.5 -45 0");
		ticks(context, 20);
		server.runCommand("fill 128 " + FLOOR_Y + " 4 128 " + (FLOOR_Y + 8) + " 40 minecraft:bedrock");
		gun(server, gun);
		ticks(context, 15);
		begin("gatling");
		shoot(server, gun, true);
		ticks(context, 40);
		shoot(server, gun, false);
		ticks(context, 10);
		every(expect(SESound.GATLING, 8, 11), 2 * 2);
		check(of(SESound.GATLING_FAR).isEmpty(), "gatling lointaine jouée");
	}

	/** Missile du monde contre un mur : le tir, puis l'explosion. */
	private void missile(ClientGameTestContext context, TestServerContext server) {
		BlockPos launcher = new BlockPos(270, FLOOR_Y + 1, 10);
		server.runCommand("tp @a 270.5 " + FLOOR_Y + " 6.5 -45 0");
		ticks(context, 20);
		server.runCommand("fill 284 " + FLOOR_Y + " 6 284 " + (FLOOR_Y + 5) + " 14 minecraft:bedrock");
		server.runCommand("setblock " + pos(launcher.west()) + " spacecraft:small_cargo_container");
		set(server, launcher, "missile_launcher[facing=east]");
		server.runOnServer(s -> {
			ServerLevel level = s.overworld();
			((CargoContainerBlockEntity) level.getBlockEntity(launcher.west())).setItem(0, new ItemStack(ModItems.MISSILE, 1));
			((WeaponBlockEntity) level.getBlockEntity(launcher)).setPlacer(GUN_OWNER);
		});
		ticks(context, 15);
		begin("missile");
		server.runOnServer(s -> check(((WeaponBlockEntity) s.overworld().getBlockEntity(launcher)).shootOnce(), "missile non tiré"));
		ticks(context, 30);
		expect(SESound.MISSILE_LAUNCH, 1, 1);
		one(SESound.EXPLOSION, 4.0F, 4.0F, 0.79F, 1.21F);
	}

	/** Petit réacteur chargé, détruit par une arme à 20 blocs : son grondement, avec l'explosion. */
	private void reactor(ClientGameTestContext context, TestServerContext server) {
		BlockPos main = new BlockPos(320, FLOOR_Y + 1, 40);
		server.runCommand("tp @a 320.5 " + FLOOR_Y + " 19.5 0 0");
		ticks(context, 20);
		server.runOnServer(s -> {
			ServerLevel level = s.overworld();
			level.setBlock(main, Footprints.mainState(ModBlocks.SMALL_REACTOR, ShapeOrientation.NORTH_UP, BuildStage.COMPLETE), Block.UPDATE_ALL);
			ReactorBlockEntity reactor = (ReactorBlockEntity) level.getBlockEntity(main);
			reactor.setItem(0, new ItemStack(ModItems.refined(OreType.URANIUM), 10));
			reactor.setEnabled(true);
		});
		ticks(context, 5);
		begin("reacteur");
		server.runOnServer(s -> {
			ServerLevel level = s.overworld();
			GridContext grid = StaticGridManager.get(level).contextAt(main);
			ReactorBlockEntity reactor = (ReactorBlockEntity) grid.getBlockEntity(main);
			// Coupée pour tous les autres tests par SpaceCraftTestMod ; lue à la destruction.
			level.getGameRules().set(BlastJobs.REACTOR_EXPLOSIONS, true, s);
			check(CrashBlasts.reactorArmed(reactor), "réacteur non armé");
			WeaponBlasts.damage(level, grid, main, ConstructionService.read(grid, main).integrity() + 1.0F, 0.0F, Shooter.natural(level), null);
			level.getGameRules().set(BlastJobs.REACTOR_EXPLOSIONS, false, s);
		});
		ticks(context, 30);
		expect(SESound.REACTOR_EXPLOSION, 1, 1);
		check(!of(SESound.EXPLOSION).isEmpty(), "réacteur sans explosion");
	}

	/** Pièce pleine d'air percée : le souffle, une fois. */
	private void decompression(ClientGameTestContext context, TestServerContext server) {
		BlockPos min = new BlockPos(350, FLOOR_Y, 10);
		BlockPos center = min.offset(2, 2, 2);
		server.runCommand("tp @a 352.5 " + FLOOR_Y + " 4.5 0 0");
		ticks(context, 20);
		server.runCommand("fill " + pos(min) + " " + pos(min.offset(4, 4, 4)) + " spacecraft:light_armor_block hollow");
		ticks(context, 5);
		server.runOnServer(s -> {
			WorldRoomManager rooms = PressureService.world(s.overworld());
			Room room = rooms.computeNow(center.asLong(), s.overworld().getGameTime());
			check(room != null && rooms.setOxygen(room, room.capacity()), "pièce non remplie : " + room);
		});
		ticks(context, 5);
		begin("decompression");
		server.runCommand("setblock " + pos(min.offset(2, 2, 0)) + " air");
		ticks(context, 40);
		one(SESound.BLOWOUT, 0.95F * SESound.BLOWOUT.volume(), SESound.BLOWOUT.volume(), 1.0F, 1.0F);
	}

	/** Vaisseau lancé contre le sol : le choc du mod, plus fort et plus grave selon l'énergie. */
	private void collision(ClientGameTestContext context, TestServerContext server) {
		BlockPos corner = new BlockPos(380, FLOOR_Y + 25, 20);
		server.runCommand("tp @a 381.5 " + FLOOR_Y + " 6.5 0 0");
		ticks(context, 20);
		server.runCommand("fill " + pos(corner) + " " + pos(corner.offset(2, 2, 2)) + " spacecraft:light_armor_block");
		ticks(context, 3);
		server.runCommand("spacecraft ship assemble " + pos(corner));
		ticks(context, 3);
		int id = server.computeOnServer(s -> ShipManager.get(s.overworld()).nearest(Vec3.atCenterOf(corner), 4.0)
			.orElseThrow(() -> new AssertionError("vaisseau du choc non assemblé")).getId());
		begin("choc");
		server.runCommand("spacecraft ship velocity " + id + " 0 -100 0");
		ticks(context, 40);
		List<Heard> played = of(SESound.COLLISION);
		check(!played.isEmpty(), "choc muet");
		for (Heard one : played) {
			check(one.volume >= 2.0F && one.pitch >= 0.8F * 0.97F - 1.0e-3 && one.pitch <= 1.05F * 1.03F + 1.0e-3,
				"choc : volume " + one.volume + ", hauteur " + one.pitch);
		}
	}

	/** Explosion d'arme à 8 blocs : le son du mod, dans le paquet de l'explosion, et aucune explosion de Minecraft. */
	private void explosion(ClientGameTestContext context, TestServerContext server) {
		server.runCommand("tp @a 150.5 " + FLOOR_Y + " 7.5 0 0");
		ticks(context, 10);
		begin("explosion");
		server.runOnServer(s -> {
			Vec3 center = player(s).getEyePosition().add(0.0, 0.0, 8.0);
			ModExplosions.explode(s.overworld(), null, null, null, center, 2.0F, Level.ExplosionInteraction.NONE);
		});
		ticks(context, 10);
		List<Heard> played = of(SESound.EXPLOSION);
		check(played.size() == 1, "explosions : " + played);
		for (Heard one : played) {
			check(Math.abs(one.volume - 4.0F) < 1.0e-3 && one.pitch > 0.79F && one.pitch < 1.21F, "explosion : volume " + one.volume + ", hauteur " + one.pitch);
		}
	}

	/** Vrais clics de souris : un onglet du mod sur l'inventaire, puis un bouton de l'écran GPS. */
	private void screen(ClientGameTestContext context) {
		context.getInput().pressKey(options -> options.keyInventory);
		context.waitForScreen(InventoryScreen.class);
		ticks(context, 3);
		begin("ecran_onglet");
		click(context, minecraft -> {
			int[] center = InventoryTabs.barOf(minecraft.gui.screen()).tabCenter(InventoryTabs.Tab.GPS);
			return new double[] {center[0] + 0.5, center[1] + 0.5};
		});
		context.waitForScreen(GpsScreen.class);
		ticks(context, 3);
		expect(SESound.UI_CLICK, 1, 1);
		begin("ecran_bouton");
		click(context, minecraft -> {
			for (GuiEventListener widget : minecraft.gui.screen().children()) {
				if (widget instanceof LogicButton button && button.active && button.visible) {
					log("bouton cliqué : " + button.getMessage().getString());
					return new double[] {button.getX() + button.getWidth() / 2.0, button.getY() + button.getHeight() / 2.0};
				}
			}
			throw new AssertionError("aucun bouton actif sur l'écran GPS");
		});
		ticks(context, 3);
		expect(SESound.UI_CLICK, 1, 1);
		context.runOnClient(minecraft -> minecraft.gui.setScreen(null));
		ticks(context, 3);
	}

	/** Clic gauche au point donné en coordonnées de l'interface. */
	private void click(ClientGameTestContext context, Function<Minecraft, double[]> point) {
		double[] window = context.computeOnClient(minecraft -> {
			double[] gui = point.apply(minecraft);
			return new double[] {gui[0] * minecraft.getWindow().getScreenWidth() / minecraft.getWindow().getGuiScaledWidth(),
				gui[1] * minecraft.getWindow().getScreenHeight() / minecraft.getWindow().getGuiScaledHeight()};
		});
		context.getInput().setCursorPos(window[0], window[1]);
		ticks(context, 1);
		context.getInput().pressMouse(GLFW.GLFW_MOUSE_BUTTON_LEFT);
		ticks(context, 1);
	}

	/** Dix gatlings, quatre explosions et une rafale de poses à la fois : le moteur garde des canaux libres. */
	private void fight(ClientGameTestContext context, TestServerContext server) {
		List<BlockPos> guns = new ArrayList<>();
		for (int i = 0; i < 10; i++) {
			guns.add(new BlockPos(120, FLOOR_Y + 1, 12 + 2 * i));
		}
		server.runCommand("tp @a 117.5 " + FLOOR_Y + " 21.5 -90 0");
		ticks(context, 20);
		guns.forEach(gun -> gun(server, gun));
		ticks(context, 15);
		begin("combat");
		guns.forEach(gun -> shoot(server, gun, true));
		int most = 0;
		int pool = 0;
		for (int t = 0; t < 60; t++) {
			if (t % 15 == 5) {
				server.runOnServer(s -> ModExplosions.explode(s.overworld(), null, null, null, player(s).getEyePosition().add(-10.0, 2.0, 0.0), 1.0F,
					Level.ExplosionInteraction.NONE));
			}
			ticks(context, 1);
			Matcher matcher = CHANNELS.matcher(context.computeOnClient(minecraft -> minecraft.getSoundManager().getChannelDebugString()));
			if (matcher.find()) {
				most = Math.max(most, Integer.parseInt(matcher.group(1)));
				pool = Integer.parseInt(matcher.group(2));
			}
		}
		guns.forEach(gun -> shoot(server, gun, false));
		ticks(context, 10);
		int shots = of(SESound.GATLING).size();
		log("combat : 10 gatlings, " + shots + " sons de tir, " + of(SESound.BULLET_IMPACT).size() + " impacts, " + of(SESound.EXPLOSION).size()
			+ " explosions ; canaux pris au plus " + most + " sur " + pool);
		check(shots >= 100, "sons de tir : " + shots);
		if (pool == 0) {
			// Machine sans sortie audio : le moteur ne donne pas de canaux, rien n'est vérifié ici.
			SpaceCraft.LOGGER.warn("[sons-client] ATTENTION : canaux audio illisibles, leur nombre n'est PAS vérifié");
		} else {
			check(most < pool / 2, "canaux audio : " + most + " sur " + pool);
		}
	}

	/**
	 * Hors des sons d'un joueur, du terrain (pierre, terre creusée par le choc du vaisseau) et des annonces de progrès, tout ce qui a été
	 * joué pendant les gestes vient du mod.
	 */
	private void onlyKnownMinecraftSounds() {
		Set<String> vanilla = new TreeSet<>();
		for (Heard one : everything) {
			if (one.event.getNamespace().equals("minecraft")) {
				vanilla.add(one.event.getPath());
			}
		}
		log("sons de Minecraft entendus : " + vanilla);
		vanilla.removeIf(path -> path.startsWith("entity.player.") || path.startsWith("entity.item.") || path.startsWith("item.armor.")
			|| path.startsWith("ambient.") || path.startsWith("music.") || path.startsWith("block.stone.") || path.startsWith("block.grass.") || path.startsWith("block.gravel.")
			|| path.startsWith("block.bedrock.") || path.startsWith("weather.") || path.startsWith("ui.toast."));
		check(vanilla.isEmpty(), "sons de Minecraft pendant les gestes du mod : " + vanilla);
	}

	// --- Relevé ------------------------------------------------------------------------------------------------------

	private void begin(String scene) {
		heard.clear();
		log("scène " + scene);
	}

	private void ticks(ClientGameTestContext context, int count) {
		for (int i = 0; i < count; i++) {
			tick++;
			context.waitTick();
		}
	}

	private List<Heard> of(SESound sound) {
		List<Heard> found = find(sound);
		for (Heard one : found) {
			log(String.format(Locale.ROOT, "%d %s %s volume %.4f hauteur %.4f distance %.2f portée %.1f gain %.4f", one.tick, one.event.getPath(),
				one.file.getPath(), one.volume, one.pitch, one.distance, one.range, one.gain()));
		}
		return found;
	}

	private List<Heard> find(SESound sound) {
		return List.copyOf(heard).stream().filter(one -> one.event.equals(sound.event().location())).toList();
	}

	/** Sons {@code sound} de la scène : entre {@code min} et {@code max}, au volume, à la hauteur et à la portée de la page d'écoute. */
	private List<Heard> expect(SESound sound, int min, int max) {
		List<Heard> found = of(sound);
		check(found.size() >= min && found.size() <= max, sound + " : " + found.size() + " sons (attendu de " + min + " à " + max + ")");
		float volume = sound.volume() * sound.jsonVolume();
		for (Heard one : found) {
			check(Math.abs(one.volume - volume) < 1.0e-3, sound + " : volume " + one.volume + " au lieu de " + volume);
			check(Math.abs(one.pitch - 1.0F) < 2.0e-3, sound + " : hauteur " + one.pitch);
			check(Float.isInfinite(one.range) || Math.abs(one.range - 16.0F * Math.max(1.0F, volume)) < 0.02, sound + " : portée " + one.range);
			check(one.event.getNamespace().equals(SpaceCraft.MOD_ID) && one.file.getPath().startsWith(SESound.FOLDER + "/"), sound + " : fichier " + one.file);
		}
		return found;
	}

	/** Un seul son {@code sound} dans la scène, entre ces volumes et ces hauteurs. */
	private void one(SESound sound, float minVolume, float maxVolume, float minPitch, float maxPitch) {
		List<Heard> found = of(sound);
		check(found.size() == 1, sound + " : " + found.size() + " sons au lieu d'un");
		for (Heard heard : found) {
			check(heard.volume >= minVolume - 1.0e-3 && heard.volume <= maxVolume + 1.0e-3 && heard.pitch >= minPitch - 2.0e-3
				&& heard.pitch <= maxPitch + 2.0e-3, sound + " : volume " + heard.volume + ", hauteur " + heard.pitch);
		}
	}

	private void every(List<Heard> found, int interval) {
		for (int i = 1; i < found.size(); i++) {
			long gap = found.get(i).tick - found.get(i - 1).tick;
			// Un tick d'écart entre le serveur et le client peut décaler un son, jamais la suite.
			check(Math.abs(gap - interval) <= 1, found.get(i).event + " : " + gap + " ticks entre deux sons au lieu de " + interval);
		}
	}

	// --- Aides -------------------------------------------------------------------------------------------------------

	private static void set(TestServerContext server, BlockPos pos, String state) {
		server.runCommand("setblock " + pos(pos) + " spacecraft:" + state);
	}

	/** Joueur devant la face nord du bloc, à {@code blocks} blocs, qui la vise. */
	private void face(ClientGameTestContext context, TestServerContext server, BlockPos target, double blocks) {
		server.runCommand(String.format(Locale.ROOT, "tp @a %.2f %d %.2f 0 0", target.getX() + 0.5, FLOOR_Y, target.getZ() - blocks));
		ticks(context, 10);
		lookAt(context, new Vec3(target.getX() + 0.5, target.getY() + 0.5, target.getZ()));
		ticks(context, 3);
	}

	private static void lookAt(ClientGameTestContext context, Vec3 target) {
		context.runOnClient(minecraft -> {
			Vec3 direction = target.subtract(minecraft.player.getEyePosition());
			minecraft.player.setYRot(AttachFrames.yawOf(direction));
			minecraft.player.setXRot(AttachFrames.pitchOf(direction));
		});
	}

	private static ServerPlayer player(MinecraftServer server) {
		return server.getPlayerList().getPlayers().getFirst();
	}

	private static String pos(BlockPos pos) {
		return pos.getX() + " " + pos.getY() + " " + pos.getZ();
	}

	private static void log(String message) {
		SpaceCraft.LOGGER.info("[sons-client] {}", message);
	}

	/** Un écart n'arrête pas le relevé : tous sont rapportés ensemble à la fin. */
	private void check(boolean condition, String message) {
		if (!condition) {
			problems.add(message);
			log("ÉCART : " + message);
		}
	}
}
