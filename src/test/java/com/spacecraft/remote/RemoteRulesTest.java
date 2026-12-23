package com.spacecraft.remote;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.remote.RemoteRules.CheckFacts;
import com.spacecraft.remote.RemoteRules.Refusal;
import com.spacecraft.remote.RemoteRules.StartFacts;
import com.spacecraft.remote.RemoteRules.TickFacts;
import java.util.List;
import java.util.function.UnaryOperator;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import org.junit.jupiter.api.Test;

/**
 * Règles de la commande à distance (REMOTE_CONTROL_DESIGN, lot 2, étape 4 ; vue, lot 3) : ordre des refus d'une prise en main
 * (chaque condition seule, puis toutes fausses à la fois : la première l'emporte), fins relevées au tick et au contrôle périodique,
 * cadence du contrôle.
 */
class RemoteRulesTest {
	/** Prise en main permise : toutes les conditions remplies (protection active, drone possédé). */
	private static StartFacts allowed() {
		return new StartFacts(true, true, false, false, true, true, true, true, true, true, true, true, true, false, false, false);
	}

	/** Les faits dans l'ordre des composantes du record. */
	private static boolean[] bits(StartFacts f) {
		return new boolean[] {f.enabled(), f.alive(), f.spectator(), f.attached(), f.droneAvailable(), f.operational(), f.controlOn(),
			f.controlPowered(), f.inRange(), f.viewReachable(), f.mayPilot(), f.protectionActive(), f.hasOwner(), f.aboard(),
			f.seatedCommander(), f.otherSession()};
	}

	private static StartFacts facts(boolean[] b) {
		return new StartFacts(b[0], b[1], b[2], b[3], b[4], b[5], b[6], b[7], b[8], b[9], b[10], b[11], b[12], b[13], b[14], b[15]);
	}

	/** La composante {@code index} des faits mise à {@code value}. */
	private static UnaryOperator<StartFacts> set(int index, boolean value) {
		return f -> {
			boolean[] b = bits(f);
			b[index] = value;
			return facts(b);
		};
	}

	/** Une condition de prise en main rendue fausse, et le refus attendu. */
	private record Case(Refusal expected, UnaryOperator<StartFacts> breaks) {
	}

	/** Chaque condition, dans l'ordre où elle est examinée : les droits avant tout état interne du drone (revue du lot 2, I-2). */
	private static List<Case> cases() {
		return List.of(
			new Case(Refusal.DISABLED, set(0, false)),
			new Case(Refusal.DEAD, set(1, false)),
			new Case(Refusal.SPECTATOR, set(2, true)),
			new Case(Refusal.ATTACHED, set(3, true)),
			new Case(Refusal.DRONE_UNAVAILABLE, set(4, false)),
			new Case(Refusal.NO_RIGHTS, set(10, false)),
			new Case(Refusal.OWNERLESS, set(12, false)),
			new Case(Refusal.NOT_A_REMOTE_CONTROL, set(5, false)),
			new Case(Refusal.CONTROL_OFF, set(6, false)),
			new Case(Refusal.CONTROL_UNPOWERED, set(7, false)),
			new Case(Refusal.OUT_OF_RANGE, set(8, false)),
			new Case(Refusal.OUT_OF_VIEW, set(9, false)),
			new Case(Refusal.ABOARD, set(13, true)),
			new Case(Refusal.OCCUPIED, set(14, true)),
			new Case(Refusal.ALREADY_CONTROLLED, set(15, true)));
	}

	@Test
	void allConditionsMetIsAllowed() {
		assertNull(RemoteRules.refuseStart(allowed()));
	}

	@Test
	void eachConditionAloneGivesItsRefusal() {
		List<Case> cases = cases();
		assertEquals(Refusal.values().length, cases.size(), "un cas par refus");
		for (Case c : cases) {
			assertEquals(c.expected(), RemoteRules.refuseStart(c.breaks().apply(allowed())), c.expected().name());
		}
	}

	@Test
	void refusalsAreExaminedInDeclarationOrder() {
		List<Case> cases = cases();
		for (int first = 0; first < cases.size(); first++) {
			StartFacts facts = allowed();
			// Ce refus et tous ceux qui le suivent : le premier l'emporte.
			for (int i = first; i < cases.size(); i++) {
				facts = cases.get(i).breaks().apply(facts);
			}
			assertEquals(cases.get(first).expected(), RemoteRules.refuseStart(facts), "à partir de " + cases.get(first).expected());
		}
		for (int i = 0; i < cases.size(); i++) {
			assertEquals(i, cases.get(i).expected().ordinal(), "ordre de déclaration de " + cases.get(i).expected());
		}
	}

	@Test
	void ownerlessDroneIsOnlyRefusedWhenProtectionIsActive() {
		StartFacts ownerless = cases().get(Refusal.OWNERLESS.ordinal()).breaks().apply(allowed());
		assertEquals(Refusal.OWNERLESS, RemoteRules.refuseStart(ownerless));
		StartFacts unprotected = set(11, false).apply(ownerless);
		assertNull(RemoteRules.refuseStart(unprotected), "protection inactive : un drone sans propriétaire se commande");
	}

	/**
	 * Faits d'un tick : les huit premiers et le déplacement du corps en booléens, puis l'état du drone (vue, commande en marche, ticks
	 * sans bilan, alimentée).
	 */
	private static TickFacts tick(boolean enabled, boolean connected, boolean alive, boolean spectator, boolean sameLevel, boolean mountKept,
		boolean attached, boolean droneValid, boolean viewReachable, boolean controlOn, int unsimulatedTicks, boolean controlPowered,
		boolean bodyMoved) {
		return new TickFacts(enabled, connected, alive, spectator, sameLevel, mountKept, attached, droneValid, viewReachable, controlOn,
			unsimulatedTicks, controlPowered, bodyMoved);
	}

	/** Tick sans fin : tout va bien, sauf l'état du drone donné (vue, commande en marche, ticks sans bilan, alimentée). */
	private static TickFacts drone(boolean viewReachable, boolean controlOn, int unsimulatedTicks, boolean controlPowered) {
		return tick(true, true, true, false, true, true, false, true, viewReachable, controlOn, unsimulatedTicks, controlPowered, false);
	}

	@Test
	void tickEndsInOrder() {
		assertNull(RemoteRules.endOnTick(drone(true, true, 0, true)));
		assertEquals(RemoteEnd.DISCONNECTED, RemoteRules.endOnTick(tick(false, false, false, true, false, false, true, false, false, false, 99, false, false)));
		assertEquals(RemoteEnd.DEATH, RemoteRules.endOnTick(tick(false, true, false, true, false, false, true, false, false, false, 99, false, false)));
		assertEquals(RemoteEnd.DISABLED, RemoteRules.endOnTick(tick(false, true, true, true, false, false, true, false, false, false, 99, false, false)));
		assertEquals(RemoteEnd.SPECTATOR, RemoteRules.endOnTick(tick(true, true, true, true, false, false, true, false, false, false, 99, false, false)));
		assertEquals(RemoteEnd.DIMENSION_CHANGED, RemoteRules.endOnTick(tick(true, true, true, false, false, false, true, false, false, false, 99, false, false)));
		assertEquals(RemoteEnd.MOUNT_CHANGED, RemoteRules.endOnTick(tick(true, true, true, false, true, false, true, false, false, false, 99, false, false)));
		assertEquals(RemoteEnd.ATTACHED, RemoteRules.endOnTick(tick(true, true, true, false, true, true, true, false, false, false, 99, false, false)));
		assertEquals(RemoteEnd.DRONE_LOST, RemoteRules.endOnTick(tick(true, true, true, false, true, true, false, false, false, false, 99, false, false)));
		assertEquals(RemoteEnd.OUT_OF_VIEW, RemoteRules.endOnTick(drone(false, false, 99, false)));
		assertEquals(RemoteEnd.CONTROL_LOST, RemoteRules.endOnTick(drone(true, false, 99, false)));
		assertEquals(RemoteEnd.CONTROL_LOST, RemoteRules.endOnTick(drone(true, true, 0, false)));
		// Revue du lot 3 (M-f) : corps à pied déplacé, après l'attache à une coque, avant l'état du drone.
		assertEquals(RemoteEnd.BODY_MOVED, RemoteRules.endOnTick(tick(true, true, true, false, true, true, false, false, false, false, 99, false, true)));
		assertEquals(RemoteEnd.ATTACHED, RemoteRules.endOnTick(tick(true, true, true, false, true, true, true, false, false, false, 99, false, true)));
	}

	/**
	 * Revue du build de la 0.3.0 : la vue du corps (repli {@code remote.far_view = 0}) est jugée à chaque tick, avant la commande. Un
	 * drone rapide sorti de la vue et de la zone simulée entre deux contrôles finissait sur « commande perdue », son énergie n'étant plus
	 * résolue : il finit « hors de vue », que son énergie soit connue ou non.
	 */
	@Test
	void outOfViewComesBeforeTheControlEveryTick() {
		assertEquals(RemoteEnd.OUT_OF_VIEW, RemoteRules.endOnTick(drone(false, true, 0, true)), "sorti de la vue, commande alimentée");
		assertEquals(RemoteEnd.OUT_OF_VIEW, RemoteRules.endOnTick(drone(false, true, 1, false)), "sorti de la vue, énergie inconnue");
		assertEquals(RemoteEnd.OUT_OF_VIEW, RemoteRules.endOnTick(drone(false, true, 0, false)), "sorti de la vue, bilan sous le seuil");
		assertEquals(RemoteEnd.OUT_OF_VIEW, RemoteRules.endOnTick(drone(false, false, 0, false)), "sorti de la vue, commande éteinte");
		assertEquals(RemoteEnd.DRONE_LOST, RemoteRules.endOnTick(tick(true, true, true, false, true, true, false, false, false, true, 0, true, false)),
			"drone perdu avant la vue");
	}

	/**
	 * Revue du build de la 0.3.0 : une énergie inconnue (drone que vanilla ne tique plus, chunk pas encore simulé) n'est pas une perte de
	 * contrôle. La session tient {@value RemoteRules#UNSIMULATED_TICKS} ticks, puis finit « hors de vue » ; une commande cassée ou éteinte
	 * finit toujours sur « commande perdue ».
	 */
	@Test
	void unknownEnergyIsNotAControlLoss() {
		int ticks = 0;
		for (int i = 0; i < RemoteRules.UNSIMULATED_TICKS; i++) {
			ticks = RemoteRules.unsimulatedTicks(ticks, false);
			assertNull(RemoteRules.endOnTick(drone(true, true, ticks, false)), "énergie inconnue depuis " + ticks + " ticks : la session tient");
		}
		ticks = RemoteRules.unsimulatedTicks(ticks, false);
		assertEquals(RemoteEnd.OUT_OF_VIEW, RemoteRules.endOnTick(drone(true, true, ticks, false)), "drone figé au-delà du délai");
		assertEquals(RemoteRules.UNSIMULATED_TICKS + 1, RemoteRules.unsimulatedTicks(ticks, false), "compte borné");
		assertEquals(0, RemoteRules.unsimulatedTicks(ticks, true), "bilan revenu : compte remis à zéro");
		assertEquals(RemoteEnd.CONTROL_LOST, RemoteRules.endOnTick(drone(true, false, 5, false)), "commande éteinte, énergie inconnue");
		assertEquals(RemoteEnd.CONTROL_LOST, RemoteRules.endOnTick(drone(true, true, 0, false)), "bilan connu sous le seuil");
		assertTrue(RemoteRules.UNSIMULATED_TICKS < 60, "la session finit avant que le drone figé ne perde ses tickets (60 ticks)");
	}

	@Test
	void bodyDriftIsHorizontalBeyondOneBlock() {
		assertFalse(RemoteRules.bodyMoved(10.0, -4.0, 10.9, -3.7), "0,95 bloc : reste");
		assertTrue(RemoteRules.bodyMoved(10.0, -4.0, 11.01, -4.0), "1,01 bloc : déplacé");
		assertTrue(RemoteRules.bodyMoved(10.0, -4.0, 10.8, -4.8), "1,13 bloc en diagonale : déplacé");
		assertFalse(RemoteRules.bodyMoved(10.0, -4.0, 10.0, -4.0), "chute verticale (hauteur non lue) : reste");
	}

	/** Revue du lot 4, I-6 : seul un déplacement net soutenu (10 ticks d'affilée au-delà d'un bloc) met fin à la session. */
	@Test
	void onlySustainedDriftEndsTheSession() {
		int ticks = 0;
		for (int i = 0; i < RemoteRules.BODY_DRIFT_TICKS - 1; i++) {
			ticks = RemoteRules.driftTicks(ticks, true);
			assertFalse(RemoteRules.drifted(ticks), "écart de " + (i + 1) + " ticks : passager");
		}
		ticks = RemoteRules.driftTicks(ticks, false);
		assertEquals(0, ticks, "revenu près du départ : compte remis à zéro");
		for (int i = 0; i < RemoteRules.BODY_DRIFT_TICKS; i++) {
			ticks = RemoteRules.driftTicks(ticks, true);
		}
		assertTrue(RemoteRules.drifted(ticks), "10 ticks d'affilée : déplacé");
		assertEquals(RemoteRules.BODY_DRIFT_TICKS, RemoteRules.driftTicks(ticks, true), "compte borné");
	}

	@Test
	void periodicCheckEndsOnRightsBeforeRange() {
		assertNull(RemoteRules.endOnCheck(new CheckFacts(true, true, true, true)));
		assertNull(RemoteRules.endOnCheck(new CheckFacts(true, true, false, false)), "protection inactive : sans propriétaire, permis");
		assertEquals(RemoteEnd.SIGNAL_LOST, RemoteRules.endOnCheck(new CheckFacts(false, true, true, true)));
		assertEquals(RemoteEnd.RIGHTS_LOST, RemoteRules.endOnCheck(new CheckFacts(false, false, true, true)), "droits avant portée");
		assertEquals(RemoteEnd.RIGHTS_LOST, RemoteRules.endOnCheck(new CheckFacts(true, true, true, false)), "Q3 : drone devenu sans propriétaire");
	}

	@Test
	void periodicCheckFallsEveryIntervalAfterTheStart() {
		assertFalse(RemoteRules.checkDue(0), "pas au tick du début (tout vient d'être vérifié)");
		assertFalse(RemoteRules.checkDue(1));
		assertTrue(RemoteRules.checkDue(RemoteRules.CHECK_INTERVAL_TICKS));
		assertFalse(RemoteRules.checkDue(RemoteRules.CHECK_INTERVAL_TICKS + 1));
		assertTrue(RemoteRules.checkDue(3L * RemoteRules.CHECK_INTERVAL_TICKS));
		int due = 0;
		for (long tick = 1; tick <= 100; tick++) {
			due += RemoteRules.checkDue(tick) ? 1 : 0;
		}
		assertEquals(100 / RemoteRules.CHECK_INTERVAL_TICKS, due, "un contrôle tous les " + RemoteRules.CHECK_INTERVAL_TICKS + " ticks");
	}

	@Test
	void rightsComeBeforeTheDroneState() {
		// Revue du lot 2 (I-2) : sans droit, rien de l'état interne du drone (commande, marche, énergie, portée, occupation).
		StartFacts stranger = new StartFacts(true, true, false, false, true, false, false, false, false, false, false, true, true, true, true, true);
		assertEquals(Refusal.NO_RIGHTS, RemoteRules.refuseStart(stranger));
		StartFacts ownerless = new StartFacts(true, true, false, false, true, false, false, false, false, false, true, true, false, true, true, true);
		assertEquals(Refusal.OWNERLESS, RemoteRules.refuseStart(ownerless));
	}

	@Test
	void refusalsBeforeRightsShareOneGenericMessage() {
		// Revue du lot 2 (I-2) : drone introuvable, sans droit ou sans propriétaire : le même refus, qui ne nomme pas le vaisseau.
		String generic = "message.spacecraft.remote.refused.unavailable";
		for (Refusal refusal : Refusal.values()) {
			boolean beforeRights = refusal.ordinal() <= Refusal.OWNERLESS.ordinal();
			assertEquals(!beforeRights, refusal.namesDrone(), refusal.name());
			Component message = refusal.message(Component.literal("Secret-7"));
			Object[] args = ((TranslatableContents) message.getContents()).getArgs();
			assertEquals(beforeRights ? 0 : 1, args.length, "nom du drone dans le refus " + refusal.name());
		}
		assertEquals(generic, Refusal.DRONE_UNAVAILABLE.messageKey());
		assertEquals(generic, Refusal.NO_RIGHTS.messageKey());
		assertEquals(generic, Refusal.OWNERLESS.messageKey());
		assertEquals("message.spacecraft.remote.refused.attached", Refusal.ATTACHED.messageKey(), "état du joueur : son propre message");
	}

	@Test
	void messageKeysFollowTheNames() {
		assertEquals("message.spacecraft.remote.refused.out_of_range", Refusal.OUT_OF_RANGE.messageKey());
		assertEquals("message.spacecraft.remote.refused.not_a_remote_control", Refusal.NOT_A_REMOTE_CONTROL.messageKey());
		assertEquals("message.spacecraft.remote.refused.out_of_view", Refusal.OUT_OF_VIEW.messageKey());
	}
}
