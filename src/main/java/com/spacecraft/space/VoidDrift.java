package com.spacecraft.space;

import com.spacecraft.SpaceCraft;
import com.spacecraft.mixin.AbstractArrowAccessor;
import com.spacecraft.registry.ModAttachments;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.attach.ShipAttachable;
import com.spacecraft.space.slice.SpaceSliceLevels;
import com.spacecraft.space.slice.SpaceSlices;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.OptionalInt;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLevelEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.AreaEffectCloud;
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Interaction;
import net.minecraft.world.entity.LightningBolt;
import net.minecraft.world.entity.Marker;
import net.minecraft.world.entity.OminousItemSpawner;
import net.minecraft.world.entity.decoration.HangingEntity;
import net.minecraft.world.entity.item.FallingBlockEntity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.item.PrimedTnt;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.EvokerFangs;
import net.minecraft.world.entity.projectile.EyeOfEnder;
import net.minecraft.world.entity.projectile.FireworkRocketEntity;
import net.minecraft.world.entity.projectile.FishingHook;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.entity.projectile.arrow.AbstractArrow;
import net.minecraft.world.entity.projectile.arrow.ThrownTrident;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Entités qui dérivent dans le vide des tranches (P6C_DESIGN §D, revue de P6c), serveur. Le mixin C6 annule
 * {@code Entity#checkBelowWorld} dans toute tranche : plus rien n'y retire une entité sous le monde, et en apesanteur rien ne
 * retombe. Sans garde, une flèche, une boule de neige, une charge de vent ou une boule de feu tirée dans le vide volerait sans
 * fin ; une perle de l'Ender, dont vanilla renouvelle le ticket de chargement tant que son lanceur est connecté
 * ({@code ThrownEnderpearl#tick}) et qu'il sauvegarde avec lui, serait éternelle et chargerait des chunks sur sa route.
 *
 * <p>Seuls les vaisseaux et les joueurs passent d'une tranche à l'autre ({@code OrbitTransitions}, {@code PlayerTransit}),
 * boucle verticale comprise : la pile n'a plus de vide extérieur, mais toute autre entité qui franchit un seuil reste dans sa
 * tranche et y dérive sans fin, au-delà de la frontière (un vaisseau trop grand pour changer de tranche aussi, avec ce qu'il
 * porte). D'où, tous les {@value #SWEEP_INTERVAL_TICKS}
 * ticks, dans chaque niveau de l'espace ({@link SpaceRules#isSpaceLike}), à un tick propre à chaque tranche (phase : l'indice
 * de la tranche modulo la période, les 15 tranches ne balaient pas au même tick) :
 * <ul>
 *   <li><b>Projectile en vol libre en apesanteur</b> (flèche non plantée, objet lancé, perle, charge de vent, boule de feu…) :
 *       retiré après {@value #FREE_FLIGHT_TICKS} ticks de vol sans contact et sans gravité (comptés sur son
 *       {@code tickCount} : un projectile figé dans un chunk qui ne tique pas ne vieillit pas). Une flèche plantée, ou un
 *       projectile dans un champ de gravité, repart de zéro. Sauf le bouchon de canne à pêche (vanilla le retire loin de son
 *       pêcheur) et la fusée (durée de vie propre). Un trident ramassable ({@code pickup == ALLOWED}, Loyauté ou non) n'est pas
 *       supprimé : il tombe en objet, sans vitesse, là où il est.</li>
 *   <li><b>Entité éphémère au-delà de {@value #DRIFT_LIMIT_Y} blocs</b> (|y local|, deux pas de tranche) : projectiles,
 *       blocs qui tombent, TNT amorcée, nuages d'effet, crocs, yeux de l'Ender, éclairs, générateurs d'objets sinistres ;
 *       retirée (un trident ramassable tombe en objet). Les objets ({@code ItemEntity}) et orbes d'expérience gardent leur âge
 *       vanilla (5 minutes), ceux d'un joueur mort ou lâchés près d'un vaisseau au-delà d'un seuil (vaisseau trop grand pour
 *       passer) restent donc ramassables ; les véhicules (bateaux, wagonnets, à coffre compris) restent.</li>
 *   <li><b>Toute autre entité au-delà de {@value #LIVING_LIMIT_Y} blocs</b> (créatures, objets, orbes, véhicules…) : retirée
 *       (journal pour une créature) ; c'est la moitié de la portée des clés de section d'entités ({@code SectionPos} code y sur
 *       20 bits : ±8,4 M blocs), qu'une entité emportée par son élan en apesanteur, restée dans une colonne chargée (par un
 *       vaisseau trop grand qui dérive avec elle), finirait par dépasser. La boucle verticale ne change rien pour elles : ces
 *       entités ne passent pas, la borne garde son sens.</li>
 * </ul>
 * Pas de borne horizontale (vanilla n'en a pas pour les entités). Jamais retirés : les joueurs, les vaisseaux, les entités
 * embarquées (attachées à un vaisseau ou qui attendent le leur), les passagers et les montures, les entités fixes par nature
 * (marqueurs, affichages, interactions, objets accrochés). Coût : un parcours des entités du niveau par seconde. Thread
 * serveur.
 */
public final class VoidDrift {
	/** Période du balayage (ticks). */
	public static final int SWEEP_INTERVAL_TICKS = 20;
	/** Vol libre en apesanteur au-delà duquel un projectile est retiré (ticks). */
	public static final int FREE_FLIGHT_TICKS = 1200;
	/** Borne verticale (|y local|) des entités éphémères : deux pas de tranche. */
	public static final double DRIFT_LIMIT_Y = 2.0 * SpaceSlices.PITCH;
	/** Borne verticale (|y local|) des autres entités : la moitié de la portée des clés de section d'entités. */
	public static final double LIVING_LIMIT_Y = 1 << 22;

	/** Par niveau : projectile en vol libre → son {@code tickCount} au début de ce vol (premier balayage qui l'a vu). */
	private static final Map<ServerLevel, Map<Entity, Integer>> FLIGHTS = new IdentityHashMap<>();

	/** Compteurs (tests, débogage) : projectiles retirés après leur vol libre, entités retirées hors des bornes, tridents tombés. */
	public static int expiredFlights;
	public static int removedBeyondLimit;
	public static int droppedTridents;

	private VoidDrift() {
	}

	public static void initialize() {
		ServerTickEvents.END_LEVEL_TICK.register(level -> {
			OptionalInt slice = SpaceSliceLevels.indexOf(level);
			if (slice.isPresent() && (level.getGameTime() + phase(slice.getAsInt())) % SWEEP_INTERVAL_TICKS == 0) {
				sweep(level);
			}
		});
		ServerLevelEvents.UNLOAD.register((server, level) -> FLIGHTS.remove(level));
		ServerLifecycleEvents.SERVER_STOPPED.register(server -> FLIGHTS.clear());
	}

	/** Phase du balayage d'une tranche (ticks ajoutés au temps de jeu) : un tick propre à chacune des 15 tranches. */
	public static int phase(int slice) {
		return Math.floorMod(slice, SWEEP_INTERVAL_TICKS);
	}

	/** Un balayage du niveau (appelé tous les {@value #SWEEP_INTERVAL_TICKS} ticks ; public pour les tests). */
	public static void sweep(ServerLevel level) {
		Map<Entity, Integer> flights = FLIGHTS.computeIfAbsent(level, key -> new IdentityHashMap<>());
		List<Entity> expired = new ArrayList<>();
		List<Entity> beyond = new ArrayList<>();
		for (Entity entity : level.getAllEntities()) {
			if (entity.isRemoved() || isExempt(entity)) {
				continue;
			}
			double y = Math.abs(entity.getY());
			if (!isEphemeral(entity)) {
				if (y > LIVING_LIMIT_Y) {
					beyond.add(entity);
				}
				continue;
			}
			if (y > DRIFT_LIMIT_Y) {
				beyond.add(entity);
				continue;
			}
			if (entity instanceof Projectile projectile && countsFlight(projectile)) {
				if (inFreeFlight(projectile)) {
					int start = flights.computeIfAbsent(projectile, key -> projectile.tickCount);
					if (projectile.tickCount - start >= FREE_FLIGHT_TICKS) {
						expired.add(projectile);
					}
				} else {
					flights.remove(projectile);
				}
			}
		}
		for (Entity entity : expired) {
			flights.remove(entity);
			expire(level, entity);
			expiredFlights++;
			SpaceCraft.LOGGER.debug("{} retiré après {} ticks de vol libre en apesanteur en {}", entity, FREE_FLIGHT_TICKS, level.dimension().identifier());
		}
		for (Entity entity : beyond) {
			flights.remove(entity);
			expire(level, entity);
			removedBeyondLimit++;
			if (!isEphemeral(entity) && !(entity instanceof ItemEntity)) {
				SpaceCraft.LOGGER.warn("{} retiré : y = {} en {}, au-delà de la borne de ±{}", entity, entity.getY(), level.dimension().identifier(),
					(long) LIVING_LIMIT_Y);
			} else {
				SpaceCraft.LOGGER.debug("{} retiré hors des bornes du vide en {}", entity, level.dimension().identifier());
			}
		}
		if (!flights.isEmpty()) {
			// Oubli des projectiles retirés (touchés, ramassés, déchargés) ou partis dans un autre niveau.
			Iterator<Entity> iterator = flights.keySet().iterator();
			while (iterator.hasNext()) {
				Entity entity = iterator.next();
				if (entity.isRemoved() || entity.level() != level) {
					iterator.remove();
				}
			}
		}
	}

	/** Retrait d'une entité ; un trident ramassable tombe en objet (sa pile d'origine), sans vitesse, là où il est. */
	private static void expire(ServerLevel level, Entity entity) {
		ItemStack dropped = tridentDrop(entity);
		if (dropped != null) {
			ItemEntity item = new ItemEntity(level, entity.getX(), entity.getY(), entity.getZ(), dropped);
			item.setDeltaMovement(Vec3.ZERO);
			level.addFreshEntity(item);
			droppedTridents++;
		}
		entity.discard();
	}

	/** Pile que lâche un trident ramassable, ou null. */
	private static @Nullable ItemStack tridentDrop(Entity entity) {
		if (entity instanceof ThrownTrident trident && trident.pickup == AbstractArrow.Pickup.ALLOWED) {
			ItemStack stack = trident.getPickupItemStackOrigin();
			return stack.isEmpty() ? null : stack.copy();
		}
		return null;
	}

	/**
	 * Jamais retirée : joueur, vaisseau, entité embarquée (attachée à un vaisseau ou en attente du sien, ancre persistante
	 * comprise), passager ou monture, entité fixe par nature.
	 */
	static boolean isExempt(Entity entity) {
		return entity instanceof Player || entity instanceof ShipEntity || ShipAttachable.isAttached(entity) || entity.isPassenger()
			|| entity.isVehicle() || entity.getAttached(ModAttachments.SHIP_CARRIED) != null || entity instanceof Marker
			|| entity instanceof Display || entity instanceof Interaction || entity instanceof HangingEntity;
	}

	/**
	 * Entité éphémère par nature (bornée à {@value #DRIFT_LIMIT_Y}) : projectile, bloc qui tombe, TNT amorcée, nuage d'effet,
	 * crocs, œil de l'Ender, éclair, générateur d'objets sinistres. Pas les objets ni les orbes (âge vanilla) ni les véhicules.
	 */
	public static boolean isEphemeral(Entity entity) {
		return entity instanceof Projectile || entity instanceof FallingBlockEntity || entity instanceof PrimedTnt || entity instanceof AreaEffectCloud
			|| entity instanceof EvokerFangs || entity instanceof EyeOfEnder || entity instanceof LightningBolt || entity instanceof OminousItemSpawner;
	}

	/** Projectile dont le vol libre est compté : pas le bouchon de canne à pêche ni la fusée (durées de vie vanilla). */
	private static boolean countsFlight(Projectile projectile) {
		return !(projectile instanceof FishingHook) && !(projectile instanceof FireworkRocketEntity);
	}

	/** En vol libre en apesanteur : sans gravité ressentie (champs compris, de côté ou vers le haut aussi) et, pour une flèche, pas plantée. */
	private static boolean inFreeFlight(Projectile projectile) {
		if (EntityGravity.feltStrength(projectile) != 0.0) {
			return false;
		}
		return !(projectile instanceof AbstractArrow arrow) || !((AbstractArrowAccessor) arrow).spacecraft$isInGround();
	}

	/** Projectiles suivis dans ce niveau (tests). */
	public static int trackedFlights(ServerLevel level) {
		Map<Entity, Integer> flights = FLIGHTS.get(level);
		return flights == null ? 0 : flights.size();
	}

	/** Ce projectile est suivi (vol libre en cours de décompte) dans ce niveau (tests). */
	public static boolean isTracked(ServerLevel level, Entity entity) {
		Map<Entity, Integer> flights = FLIGHTS.get(level);
		return flights != null && flights.containsKey(entity);
	}
}
