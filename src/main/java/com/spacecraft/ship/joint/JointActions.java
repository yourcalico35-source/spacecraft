package com.spacecraft.ship.joint;

import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.content.blockentity.mech.JointBaseBlockEntity;
import com.spacecraft.grid.GridContext;
import com.spacecraft.logic.ActionArg;
import com.spacecraft.logic.ActionCall;
import com.spacecraft.logic.ActionDef;
import com.spacecraft.logic.Agent;
import com.spacecraft.logic.ArgType;
import com.spacecraft.logic.BlockActions;
import com.spacecraft.logic.PropertyDef;
import com.spacecraft.logic.PropertyRegistry;
import com.spacecraft.registry.ModBlockEntities;
import java.util.List;
import java.util.function.Predicate;
import java.util.function.ToDoubleFunction;
import net.minecraft.network.chat.Component;

/**
 * Actions et propriétés des bases d'articulation (P9_DESIGN §5.11), branchées sur le socle du lot S ({@code BlockActions},
 * {@code PropertyRegistry}) : terminal, barre d'outils, minuterie, capteur, programme.
 * <ul>
 *   <li>actions : {@code reverse}, {@code lock_toggle}, {@code velocity_inc} / {@code velocity_dec} (pas de 10 % de la
 *       vitesse maximale), {@code set_velocity}(tr/min ou m/s), {@code set_target}(degrés ou blocs), {@code attach},
 *       {@code detach}, {@code add_head} (joueurs seulement : la tête est payée par leur inventaire ; refusée à un programme,
 *       sans effet depuis une minuterie, un capteur ou un contrôleur) ; plus les communes
 *       ({@code onoff}, {@code on}, {@code off}) ;</li>
 *   <li>propriétés : {@code value} (degrés, ou blocs pour un piston), {@code rate} (tr/min, ou m/s), {@code locked},
 *       {@code attached}, {@code blocked}.</li>
 * </ul>
 * Unités d'affichage partout (écran, actions, propriétés) : un contrôleur d'événements compare l'angle en degrés, comme
 * {@code set_target} le règle (branchement avec le lot 2) ; la block entity garde radians et rad/s.
 */
public final class JointActions {
	private JointActions() {
	}

	/** Enregistrement ; à appeler une fois à l'initialisation du mod (après les registres et le socle du lot S). */
	public static void register() {
		BlockActions.register(ModBlockEntities.JOINT_BASE, List.of(
			ActionDef.of("reverse", ArgType.NONE, call -> joint(call).reverse()),
			ActionDef.of("lock_toggle", ArgType.NONE, call -> joint(call).setLocked(!joint(call).isLocked())),
			ActionDef.of("velocity_inc", ArgType.NONE, call -> step(joint(call), 0.1)),
			ActionDef.of("velocity_dec", ArgType.NONE, call -> step(joint(call), -0.1)),
			ActionDef.of("set_velocity", ArgType.number(-100.0, 100.0), call -> {
				JointBaseBlockEntity joint = joint(call);
				double display = ((ActionArg.Num) call.arg()).value();
				return joint.setVelocity(display / rateScale(joint));
			}),
			ActionDef.of("set_target", ArgType.number(-3600.0, 3600.0), call -> {
				JointBaseBlockEntity joint = joint(call);
				double display = ((ActionArg.Num) call.arg()).value();
				return joint.setTarget(display / valueScale(joint));
			}),
			// Au nom du propriétaire de la base (faux joueur ; l'auteur a déjà le droit de commander la base, revue finale B1) : une
			// tête d'autrui n'est jamais capturée (B2).
			ActionDef.of("attach", ArgType.NONE, call -> !joint(call).hasHead() && JointHeads.attachAligned(joint(call), call.context())),
			// Limite de vaisseaux : une sous-grille détachée deviendrait un vaisseau de plus (refus annoncé au joueur qui agit).
			ActionDef.of("detach", ArgType.NONE, call -> {
				Component refusal = JointHeads.detachRefusal(joint(call), call.context());
				if (refusal != null) {
					if (call.agent() instanceof Agent.PlayerAgent player) {
						player.player().sendOverlayMessage(refusal);
					}
					return false;
				}
				return JointHeads.detach(joint(call), call.context(), "action");
			}),
			ActionDef.of("add_head", ArgType.NONE, call -> {
				if (!(call.agent() instanceof Agent.PlayerAgent player)) {
					return false;
				}
				GridContext context = call.context();
				JointHeads.Result result = JointHeads.attachOrAdd(joint(call), context, player.player());
				return result == JointHeads.Result.SPAWNED || result == JointHeads.Result.ATTACHED;
			})));
		// Un programme qui la lance s'arrête sur une erreur (au lieu d'un « vrai » sans effet).
		BlockActions.markPlayerOnly(ModBlockEntities.JOINT_BASE, "add_head");
		PropertyRegistry.register(ModBlockEntities.JOINT_BASE, List.of(
			// Rotor sans limite : angle ramené dans ]−180°, 180°] (revue finale, I8 : comparable à un angle demandé après des tours).
			PropertyDef.number("value", numberOf(joint -> joint.turnValue() * valueScale(joint))),
			PropertyDef.number("rate", numberOf(joint -> joint.rate() * rateScale(joint))),
			PropertyDef.bool("locked", jointTest(JointBaseBlockEntity::isLocked)),
			PropertyDef.bool("attached", jointTest(JointBaseBlockEntity::hasHead)),
			PropertyDef.bool("blocked", jointTest(joint -> joint.status() == JointBaseBlockEntity.Status.BLOCKED))));
	}

	private static JointBaseBlockEntity joint(ActionCall call) {
		return (JointBaseBlockEntity) call.block();
	}

	private static boolean step(JointBaseBlockEntity joint, double fraction) {
		double max = joint.definition().maxRate();
		return joint.setVelocity(joint.velocity() + fraction * max);
	}

	private static double rateScale(JointBaseBlockEntity joint) {
		return joint.kind().rotates() ? 60.0 / (2.0 * Math.PI) : 1.0;
	}

	private static double valueScale(JointBaseBlockEntity joint) {
		return joint.kind().rotates() ? 180.0 / Math.PI : 1.0;
	}

	private static ToDoubleFunction<SEBlockEntity> numberOf(ToDoubleFunction<JointBaseBlockEntity> read) {
		return be -> be instanceof JointBaseBlockEntity joint ? read.applyAsDouble(joint) : 0.0;
	}

	private static Predicate<SEBlockEntity> jointTest(Predicate<JointBaseBlockEntity> read) {
		return be -> be instanceof JointBaseBlockEntity joint && read.test(joint);
	}
}
