package com.spacecraft.test;

import com.spacecraft.SpaceCraft;
import com.spacecraft.combat.BlastJobs;
import com.spacecraft.combat.ThrusterFlames;
import com.spacecraft.core.TestHooks;
import com.spacecraft.ship.attach.AttachSettings;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.stream.Stream;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.gamerules.GameRules;

/**
 * Initialisation du mod de test : types d'environnement de GameTest propres au projet, et dossier isolé de la bibliothèque
 * des plans ({@value #BLUEPRINT_FOLDER}, vidé à chaque lancement) : les tests n'écrivent jamais dans le vrai dossier
 * {@code blueprints} du jeu. Sonde facultative des contacts avec les barrières des zones ({@link BarrierProbe}).
 *
 * <p>Dégâts des flammes de propulseur (THRUSTER_DAMAGE_DESIGN §3.10) : règle de jeu {@code spacecraft:thruster_damage} mise à faux au
 * démarrage de chaque serveur (GameTests et tests client, qui chargent ce même point d'entrée) : les tests de vol, de poussée et
 * d'effets ne brûlent ni leurs barrières ni leurs plateformes. Seuls les lots {@code thruster_damage*} de {@link SettingEnvironment}
 * la mettent à vrai, et la rendent à faux au démontage. Les coups des lots du harnais règle vraie sont classés au tick même où ils
 * sont portés ({@link FlameHitWitness}, branché ici, inerte hors de ces lots).
 *
 * <p>Apparition naturelle des créatures : règle {@code spawn_mobs} mise à faux au même moment. Le monde des GameTests est gardé
 * d'un lancement à l'autre et ses chunks sont enregistrés avec leurs entités : les monstres apparus la nuit autour du faux joueur
 * d'un test (lot {@code wheels}, piste de roulage) restaient au sol après lui et attendaient qu'un autre test force les mêmes
 * chunks, plus tard dans le lancement ou un lancement suivant (les couloirs de {@code MissileTurretGameTests#precisionAt500To2000m},
 * à plusieurs kilomètres, en ont croisé une trentaine : tourelles détournées de leur cible). Aucun test ne compte sur
 * l'apparition naturelle : ceux qui veulent des créatures les font apparaître eux-mêmes.
 *
 * <p>Conteneurs d'un « autre mod » ({@link KeepingCrate}, revue et contre-revue du chantier des foreuses) : trois blocs et un type
 * de block entity de l'espace de noms {@code spacecraft-test}, hors de l'empreinte de compatibilité, pour vérifier que les
 * foreuses ne doublent ni ne perdent le contenu d'un bloc qu'elles ne connaissent pas (gardé, lâché au retrait, ou bloc remplacé
 * au retrait).
 *
 * <p>Vol sans appui à bord (audit de sécurité du 2026-12-05, 1.H2) : le serveur des GameTests autorise le vol
 * ({@code allowFlight}), ce qui l'exempterait comme vanilla ; {@link AttachSettings#judgeFloatingWhenFlightAllowed} est mis à vrai
 * pour tout le lancement : chaque test de vie à bord vérifie aussi qu'un joueur honnête n'est jamais détaché pour vol.
 */
public class SpaceCraftTestMod implements ModInitializer {
	/** Dossier des plans pendant les tests, dans le dossier de lancement des tests ({@code build/run/…}). */
	public static final String BLUEPRINT_FOLDER = "blueprints-test";

	@Override
	public void onInitialize() {
		Registry.register(BuiltInRegistries.TEST_ENVIRONMENT_DEFINITION_TYPE, Identifier.fromNamespaceAndPath("spacecraft-test", "ship_gravity_off"),
			ShipGravityOffEnvironment.CODEC);
		Registry.register(BuiltInRegistries.TEST_ENVIRONMENT_DEFINITION_TYPE, Identifier.fromNamespaceAndPath("spacecraft-test", "unbreathable_air"),
			UnbreathableAirEnvironment.CODEC);
		Registry.register(BuiltInRegistries.TEST_ENVIRONMENT_DEFINITION_TYPE, Identifier.fromNamespaceAndPath("spacecraft-test", "setting"),
			SettingEnvironment.CODEC);
		Registry.register(BuiltInRegistries.TEST_ENVIRONMENT_DEFINITION_TYPE, Identifier.fromNamespaceAndPath("spacecraft-test", "ship_limits"),
			ShipLimitEnvironment.CODEC);
		KeepingCrate.register();
		Path blueprints = FabricLoader.getInstance().getGameDir().resolve(BLUEPRINT_FOLDER).toAbsolutePath().normalize();
		clear(blueprints);
		TestHooks.setBlueprintRoot(blueprints);
		BarrierProbe.registerIfEnabled();
		FlameHitWitness.register();
		AttachSettings.judgeFloatingWhenFlightAllowed = true;
		// Règles vraies par défaut que seuls leurs lots activent : flammes des propulseurs, explosions des réacteurs, terrain creusé par
		// les réacteurs et les réservoirs d'hydrogène (lots reactor_*, SettingEnvironment). Apparition naturelle des monstres coupée :
		// aucun test ne compte sur elle (MissileTurretGameTests#precisionAt500To2000m).
		ServerLifecycleEvents.SERVER_STARTED.register(server -> {
			server.getGameRules().set(ThrusterFlames.RULE, false, server);
			server.getGameRules().set(GameRules.SPAWN_MOBS, false, server);
			server.getGameRules().set(BlastJobs.REACTOR_EXPLOSIONS, false, server);
			server.getGameRules().set(BlastJobs.VOLATILE_TERRAIN_DAMAGE, false, server);
		});
	}

	/** Vide le dossier des plans de test (plans laissés par un lancement précédent interrompu) ; seulement ce dossier-là. */
	private static void clear(Path folder) {
		if (!folder.getFileName().toString().equals(BLUEPRINT_FOLDER) || !Files.isDirectory(folder)) {
			return;
		}
		try (Stream<Path> paths = Files.walk(folder)) {
			for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
				if (!path.equals(folder)) {
					Files.deleteIfExists(path);
				}
			}
		} catch (IOException e) {
			SpaceCraft.LOGGER.warn("Tests : dossier des plans {} impossible à vider", folder, e);
		}
	}
}
