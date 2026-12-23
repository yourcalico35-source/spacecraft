package com.spacecraft.ship.dock;

import com.spacecraft.content.block.SEBlock;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipOwnership;
import com.spacecraft.ship.control.PilotInput;
import com.spacecraft.ship.control.ShipController;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3d;
import org.jspecify.annotations.Nullable;

/**
 * Arrachement d'une saisie par patin (remorquage, P8_DESIGN §5.6), une instance par {@link DockingService}, appelée en phase
 * d'amarrage juste après le déverrouillage des patins automatiques à la commande, avant la recomposition des groupes. Les liens
 * de patin posés à la main vus du pont ({@link GearLinks#isHeldDeck}) sont regroupés par construction articulée tenue
 * ({@link GrabScope#joined} : le vaisseau saisi, ses têtes, et tout ce qui leur est relié par articulation) : une prise
 * ({@link Hold}) par construction tenue, qui réunit tous les patins qui la tiennent, quels que soient leurs vaisseaux (coque du
 * remorqueur, têtes de ses rotors, charnières et pistons : ils tiennent ensemble et cèdent ensemble). Deux remorqueurs distincts
 * ne tiennent jamais la même construction saisie : la saisie exige qu'elle n'ait pas d'autre lien que ses articulations et les
 * patins de ce remorqueur ({@code DockPermissions#grabbable}), puis plus rien ne s'y amarre ({@code DockPermissions#grabbedApart}).
 * Contre-revue finale (I1) : la prise garde sa clé, et donc son compteur d'arrachement, tant qu'un de ses liens demeure
 * ({@link #keyOf}) ; détacher et rattacher une tête du remorqueur, ou du vaisseau tenu, ne la remet pas à zéro.
 * <ol>
 *   <li>sans PvP ({@link DockPermissions#pvpAllowed}), une prise {@code GRAB} est relâchée dès qu'un joueur hors de l'équipage
 *       des vaisseaux de patin est à bord de la construction tenue ({@link DockPermissions#strangerAboard}) : comme un
 *       arrachement, sans délai de nouvelle saisie (contre-revue : la règle « occupé » ne vaut pas qu'au moment de saisir) ;</li>
 *   <li>pilotes valables : chacun aux commandes d'un poste d'un vaisseau de la construction tenue, vivant, et qui ne peut piloter
 *       aucun des vaisseaux de patin (sinon il libère la prise avec P) ; revue C1 : le pilote d'une tête du vaisseau saisi
 *       compte ;</li>
 *   <li>commande de chacun : son entrée en vigueur si elle n'est pas nulle, sinon sa lutte ({@code ShipControlState#struggleAt},
 *       notée avant la remise à zéro de la règle 2.C1, groupe statique compris) ;</li>
 *   <li>poussée {@code F} : somme, pour chaque pilote qui pousse, des seuls propulseurs de son vaisseau
 *       ({@link ShipController#struggleThrust}) ; normale = somme des faces des patins en repère monde (chacun selon la pose de son
 *       vaisseau), tension et tenue ({@link GrabStrain}, réglage {@link DockSettings#GRAB_BREAK_FORCE_KN} par patin, tous les patins
 *       de la prise) ;</li>
 *   <li>tension au-dessus de la tenue pendant {@link GrabStrain#BREAKAWAY_TICKS} ticks d'affilée (le compteur repart de zéro
 *       dès qu'elle passe en dessous) : la prise cède ({@code DockingService#breakGrab}), tous ses liens à la fois.</li>
 * </ol>
 * Pendant la tension : étincelles aux patins toutes les {@value #SPARK_INTERVAL_TICKS} ticks ; avancement aux pilotes saisis et
 * alerte à l'équipage du remorqueur toutes les {@value #MESSAGE_INTERVAL_TICKS} ticks ; sous la tenue, « poussée
 * insuffisante » aux pilotes qui poussent au même rythme, sauf prise incassable (réglage nul, revue M8). Aucune force n'est
 * appliquée au groupe (pas de tir à la corde physique), ni flammes ni consommation : écarts assumés à Space Engineers. Les
 * propulseurs d'un vaisseau de la construction sans pilote ne comptent pas. Tout passe par des paquets vanilla.
 */
final class GearBreakaway {
	/** Étincelles aux patins pendant la tension, tous les combien de ticks. */
	static final int SPARK_INTERVAL_TICKS = 4;
	/** Messages de barre d'action pendant la lutte, tous les combien de ticks. */
	static final int MESSAGE_INTERVAL_TICKS = 10;

	/** Patin d'une prise : lien {@code link} côté pont du vaisseau tenu {@code held}, patin porté par le vaisseau {@code ship}. */
	record Pad(ShipEntity held, ShipEntity ship, DockLink link) {
		PadId id() {
			return new PadId(held.getUUID(), link.selfPos());
		}
	}

	/** Lien de pont d'une prise : vaisseau tenu et bloc touché, stables tant que le lien existe. */
	private record PadId(UUID held, BlockPos deck) {
	}

	/**
	 * Prise sur une construction tenue : tous ses patins, et les vaisseaux des constructions qui les portent ({@code tow} : le
	 * remorqueur, ses têtes ; alerte, délai de nouvelle saisie).
	 */
	private record Hold(List<ShipEntity> construction, List<ShipEntity> tow, List<Pad> pads) {
		boolean grabs() {
			return pads.stream().anyMatch(pad -> pad.link().mode() == DockLink.LockMode.GRAB);
		}

		boolean anyPadPilotable(ServerPlayer pilot) {
			return pads.stream().anyMatch(pad -> ShipOwnership.mayPilot(pilot, pad.ship()));
		}

		boolean anyPadCrew(ServerPlayer player) {
			return pads.stream().anyMatch(pad -> ShipOwnership.isCrew(player, pad.ship()));
		}
	}

	/** Ticks d'affilée au-dessus de la tenue, par clé de prise ({@link #keyOf}). */
	private final Map<UUID, Integer> strained = new HashMap<>();
	/** Clé de prise de chaque lien de pont au tick précédent. */
	private Map<PadId, UUID> keys = new HashMap<>();

	void tick(List<ShipEntity> ships, DockingService service, long now) {
		List<Hold> holds = null;
		Map<List<ShipEntity>, Hold> byConstruction = new IdentityHashMap<>();
		Map<ShipEntity, List<ShipEntity>> constructions = new IdentityHashMap<>();
		for (ShipEntity held : ships) {
			if (!held.dock().hasLinks()) {
				continue;
			}
			for (DockLink link : held.dock().links()) {
				if (!GearLinks.isHeldDeck(held, link)) {
					continue;
				}
				ShipEntity padShip = service.loadedShip(link.other().shipOrNull());
				if (padShip == null) {
					continue;
				}
				List<ShipEntity> construction = constructionOf(held, constructions, service);
				List<ShipEntity> tow = constructionOf(padShip, constructions, service);
				if (tow == construction) {
					// Patin et pont dans la même construction articulée : pas une prise entre deux constructions.
					continue;
				}
				Hold hold = byConstruction.get(construction);
				if (hold == null) {
					hold = new Hold(construction, new ArrayList<>(), new ArrayList<>());
					byConstruction.put(construction, hold);
					if (holds == null) {
						holds = new ArrayList<>();
					}
					holds.add(hold);
				}
				hold.pads().add(new Pad(held, padShip, link));
				for (ShipEntity member : tow) {
					if (!hold.tow().contains(member)) {
						hold.tow().add(member);
					}
				}
			}
		}
		if (holds == null) {
			strained.clear();
			keys = new HashMap<>();
			return;
		}
		Map<PadId, UUID> next = new HashMap<>();
		Set<UUID> taken = new HashSet<>();
		for (Hold hold : holds) {
			UUID key = keyOf(hold, taken);
			taken.add(key);
			for (Pad pad : hold.pads()) {
				next.put(pad.id(), key);
			}
			if (strangerAboardWithoutPvp(hold)) {
				strained.remove(key);
				service.breakGrab(hold.construction(), hold.tow(), hold.pads(), now, false);
				continue;
			}
			strain(hold, key, service, now);
		}
		keys = next;
		strained.keySet().retainAll(taken);
	}

	/**
	 * Clé de la prise : celle qu'avait l'un de ses liens au tick précédent, pas encore reprise par une autre prise de ce tick (la
	 * plus avancée dans l'arrachement si ses liens en avaient plusieurs) ; sinon une nouvelle. Elle ne dépend d'aucun identifiant
	 * de vaisseau : la construction du remorqueur (une tête détachée puis rattachée, deux minuteries) ni celle du vaisseau tenu
	 * (une tête perdue ou gagnée) ne la changent tant qu'un lien de la prise demeure (contre-revue finale, I1).
	 */
	private UUID keyOf(Hold hold, Set<UUID> taken) {
		UUID best = null;
		int bestTicks = -1;
		for (Pad pad : hold.pads()) {
			UUID previous = keys.get(pad.id());
			if (previous != null && !taken.contains(previous)) {
				int ticks = strained.getOrDefault(previous, 0);
				if (ticks > bestTicks) {
					best = previous;
					bestTicks = ticks;
				}
			}
		}
		return best != null ? best : UUID.randomUUID();
	}

	/** Construction articulée du vaisseau, calculée une fois par tick pour tous ses vaisseaux. */
	private static List<ShipEntity> constructionOf(ShipEntity ship, Map<ShipEntity, List<ShipEntity>> constructions, DockingService service) {
		List<ShipEntity> construction = constructions.get(ship);
		if (construction == null) {
			construction = GrabScope.joined(ship, service::loadedShip);
			for (ShipEntity member : construction) {
				constructions.putIfAbsent(member, construction);
			}
		}
		return construction;
	}

	/**
	 * Saisie ({@code GRAB}) d'une construction où est monté un joueur hors de l'équipage des vaisseaux de patin, sans PvP : la règle
	 * « occupé » de la saisie ({@link DockPermissions#occupiedRefusal}) vaut tant que dure la prise. Avec le PvP, rien.
	 */
	private static boolean strangerAboardWithoutPvp(Hold hold) {
		if (!hold.grabs() || !(hold.construction().getFirst().level() instanceof ServerLevel level) || DockPermissions.pvpAllowed(level)) {
			return false;
		}
		return DockPermissions.strangerAboard(level, hold.construction(), hold::anyPadCrew) != null;
	}

	private void strain(Hold hold, UUID key, DockingService service, long now) {
		List<ServerPlayer> pilots = new ArrayList<>();
		List<ServerPlayer> pushing = new ArrayList<>();
		Vector3d force = new Vector3d();
		Vector3d part = new Vector3d();
		for (ShipEntity member : hold.construction()) {
			if (!(member.commander() instanceof ServerPlayer pilot) || !pilot.isAlive() || !member.seats().hasControls()
				|| hold.anyPadPilotable(pilot)) {
				continue;
			}
			pilots.add(pilot);
			PilotInput input = member.control().inputAt(now);
			if (input.isZero()) {
				input = member.control().struggleAt(now);
			}
			if (!input.isZero()) {
				force.add(ShipController.struggleThrust(member, input, part));
				pushing.add(pilot);
			}
		}
		if (pushing.isEmpty()) {
			strained.remove(key);
			return;
		}
		double strain = GrabStrain.strain(force, padNormal(hold.pads()));
		double holdNewtons = GrabStrain.holdNewtons(DockSettings.GRAB_BREAK_FORCE_KN.get(), hold.pads().size());
		if (!GrabStrain.breaks(strain, holdNewtons)) {
			strained.remove(key);
			if (strain > 0.0 && !Double.isInfinite(holdNewtons) && now % MESSAGE_INTERVAL_TICKS == 0) {
				Component weak = Component.translatable("message.spacecraft.dock.breakaway_weak", (int) Math.floor(strain / holdNewtons * 100.0));
				pushing.forEach(pilot -> pilot.sendOverlayMessage(weak));
			}
			return;
		}
		int ticks = strained.merge(key, 1, Integer::sum);
		if (ticks >= GrabStrain.BREAKAWAY_TICKS) {
			strained.remove(key);
			service.breakGrab(hold.construction(), hold.tow(), hold.pads(), now, true);
			return;
		}
		if (ticks % SPARK_INTERVAL_TICKS == 1 && hold.construction().getFirst().level() instanceof ServerLevel level) {
			sparks(level, hold.pads(), 3, 0.05);
		}
		if (ticks % MESSAGE_INTERVAL_TICKS == 1) {
			Component progress = Component.translatable("message.spacecraft.dock.breakaway_progress", ticks * 100 / GrabStrain.BREAKAWAY_TICKS);
			pilots.forEach(pilot -> pilot.sendOverlayMessage(progress));
			Component alert = Component.translatable("message.spacecraft.dock.grab_straining", ShipOwnership.ownerLabel(hold.construction().getFirst()));
			for (ShipEntity member : hold.tow()) {
				for (int id : member.seats().occupantIds()) {
					if (member.level().getEntity(id) instanceof ServerPlayer occupant) {
						occupant.sendOverlayMessage(alert);
					}
				}
			}
		}
	}

	/**
	 * Normale de séparation : somme des faces des patins ({@code otherPos} des liens côté pont), chacune en repère monde selon la
	 * pose du vaisseau qui la porte (normalisée par {@link GrabStrain#strain} ; nulle si elles s'annulent).
	 */
	static Vector3d padNormal(List<Pad> pads) {
		Vector3d sum = new Vector3d();
		Vector3d face = new Vector3d();
		for (Pad pad : pads) {
			Direction facing = SEBlock.facing(pad.ship().getBlockState(pad.link().otherPos()));
			face.set(facing.getStepX(), facing.getStepY(), facing.getStepZ());
			sum.add(pad.ship().getTransform().rotation().transform(face));
		}
		return sum;
	}

	/** Gerbe à la rupture : étincelles nourries aux patins et chaîne qui casse, plus grave. */
	static void burst(ServerLevel level, List<Pad> pads) {
		Vec3 at = sparks(level, pads, 24, 0.25);
		if (at != null) {
			level.playSound(null, at.x, at.y, at.z, SoundEvents.CHAIN_BREAK, SoundSource.BLOCKS, 1.5F, 0.5F);
		}
	}

	/** Étincelles à la face de chaque patin ; renvoie la position monde du premier (ou null sans patin). */
	private static @Nullable Vec3 sparks(ServerLevel level, List<Pad> pads, int count, double speed) {
		@Nullable Vec3 first = null;
		for (Pad pad : pads) {
			BlockPos at = pad.link().otherPos();
			Direction facing = SEBlock.facing(pad.ship().getBlockState(at));
			Vec3 world = pad.ship().getTransform().toWorld(Vec3.atCenterOf(at).add(facing.getStepX() * 0.5, facing.getStepY() * 0.5,
				facing.getStepZ() * 0.5));
			level.sendParticles(ParticleTypes.ELECTRIC_SPARK, world.x, world.y, world.z, count, 0.3, 0.1, 0.3, speed);
			if (first == null) {
				first = world;
			}
		}
		return first;
	}
}
