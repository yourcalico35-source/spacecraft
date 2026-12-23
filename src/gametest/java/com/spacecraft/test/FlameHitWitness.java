package com.spacecraft.test;

import com.spacecraft.combat.ThrusterFlames;
import com.spacecraft.content.blockentity.ship.ThrusterBlockEntity;
import com.spacecraft.core.TestHooks;
import com.spacecraft.ship.assembly.ShipTopologyHooks;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import net.fabricmc.fabric.api.event.Event;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.phys.AABB;
import org.jspecify.annotations.Nullable;

/**
 * Classement des coups de flamme du harnais règle vraie ({@link ThrusterHarnessGameTests}, THRUSTER_DAMAGE_DESIGN §3.10) au tick même
 * où le service les porte : en fin de tick de niveau, juste après {@link ThrusterFlames} (phase par défaut) et avant la topologie et
 * l'amarrage, tant que les coups sont journalisés ({@link TestHooks#recordFlameHits}, posé par {@link SettingEnvironment} pour la durée
 * d'un lot du harnais). Chaque coup est rangé dans ou hors des zones de flamme actives ({@link ThrusterHarnessGameTests#activeFlames},
 * pose de ce tick ou du précédent), puis lu par le témoin du lot ({@link #drain}).
 *
 * <p>Le témoin ne peut pas classer lui-même : un GameTest ne démarre qu'une fois les chunks de sa structure chargés, si bien que les
 * tests d'un lot démarrent à des ticks différents ; un délégué peut brûler puis retirer son vaisseau avant le premier tick du témoin,
 * dont le classement tardif rangeait alors ces coups hors des zones (vaisseau parti, propulseur jamais vu actif).
 */
final class FlameHitWitness {
	/** Phase de fin de tick de niveau : après {@link Event#DEFAULT_PHASE} (le service des flammes), avant la topologie des vaisseaux. */
	static final Identifier PHASE = Identifier.fromNamespaceAndPath("spacecraft-test", "flame_hit_witness");

	/** Coup classé : boîte monde au tick du coup ({@link ThrusterHarnessGameTests#box}), dans une zone de flamme active ou non. */
	record Classified(ThrusterFlames.Hit hit, AABB box, boolean inside) {
	}

	/** Dernier tick où chaque propulseur poussait, depuis le début du lot. */
	private static final Map<ThrusterBlockEntity, Long> LAST_ACTIVE = new IdentityHashMap<>();
	/** Zones de flamme actives du tick précédent, par niveau. */
	private static final Map<ServerLevel, List<ThrusterHarnessGameTests.Flame>> PREVIOUS = new IdentityHashMap<>();
	/** Coups lus du journal mais d'un autre niveau que celui qui finit son tick : classés à la fin du tick de leur niveau. */
	private static final List<ThrusterFlames.Hit> PENDING = new ArrayList<>();
	/** Coups classés, en attente du témoin. */
	private static final List<Classified> CLASSIFIED = new ArrayList<>();
	/** Première zone de flamme active vue dans le lot (contrôle négatif sur une flamme réelle). */
	private static ThrusterHarnessGameTests.@Nullable Flame firstReal;

	private FlameHitWitness() {
	}

	/** Branche le classement en fin de tick de niveau, après le service des flammes. */
	static void register() {
		ServerTickEvents.END_LEVEL_TICK.addPhaseOrdering(Event.DEFAULT_PHASE, PHASE);
		ServerTickEvents.END_LEVEL_TICK.addPhaseOrdering(PHASE, ShipTopologyHooks.TOPOLOGY_PHASE);
		ServerTickEvents.END_LEVEL_TICK.register(PHASE, FlameHitWitness::endLevelTick);
	}

	/** Oublie tout : au montage et au démontage des lots du harnais. */
	static void reset() {
		LAST_ACTIVE.clear();
		PREVIOUS.clear();
		PENDING.clear();
		CLASSIFIED.clear();
		firstReal = null;
	}

	/** Coups classés depuis la dernière lecture, puis oubliés. */
	static List<Classified> drain() {
		List<Classified> classified = List.copyOf(CLASSIFIED);
		CLASSIFIED.clear();
		return classified;
	}

	/** Première zone de flamme active vue dans le lot, ou {@code null}. */
	static ThrusterHarnessGameTests.@Nullable Flame firstRealFlame() {
		return firstReal;
	}

	private static void endLevelTick(ServerLevel level) {
		if (!TestHooks.recordFlameHits()) {
			return;
		}
		List<ThrusterHarnessGameTests.Flame> current = ThrusterHarnessGameTests.activeFlames(level, LAST_ACTIVE, level.getGameTime());
		List<ThrusterHarnessGameTests.Flame> previous = PREVIOUS.getOrDefault(level, List.of());
		if (firstReal == null && !current.isEmpty()) {
			firstReal = current.getFirst();
		}
		PENDING.addAll(ThrusterFlames.drainHits());
		for (Iterator<ThrusterFlames.Hit> it = PENDING.iterator(); it.hasNext();) {
			ThrusterFlames.Hit hit = it.next();
			if (hit.level() != level) {
				continue;
			}
			it.remove();
			AABB box = ThrusterHarnessGameTests.box(hit);
			CLASSIFIED.add(new Classified(hit, box, ThrusterHarnessGameTests.insideAFlame(current, box)
				|| ThrusterHarnessGameTests.insideAFlame(previous, box)));
		}
		PREVIOUS.put(level, current);
	}
}
