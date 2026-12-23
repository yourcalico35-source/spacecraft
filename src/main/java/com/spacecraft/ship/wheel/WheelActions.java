package com.spacecraft.ship.wheel;

import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.content.blockentity.mech.WheelSuspensionBlockEntity;
import com.spacecraft.logic.ActionArg;
import com.spacecraft.logic.ActionCall;
import com.spacecraft.logic.ActionDef;
import com.spacecraft.logic.ArgType;
import com.spacecraft.logic.BlockActions;
import com.spacecraft.logic.GridActions;
import com.spacecraft.logic.PropertyDef;
import com.spacecraft.logic.PropertyRegistry;
import com.spacecraft.registry.ModBlockEntities;
import com.spacecraft.ship.ShipEntity;
import java.util.List;
import java.util.function.Predicate;
import java.util.function.ToDoubleFunction;
import java.util.function.ToIntFunction;

/**
 * Actions et propriétés des roues (WHEELS_DESIGN, « Réglages par roue » et « Commandes »), branchées sur le socle de la logique
 * ({@code BlockActions}, {@code PropertyRegistry}, {@code GridActions}) : terminal, barre d'outils, minuterie, capteur, programme.
 * <ul>
 *   <li>actions de bloc : {@code brake_toggle} (frein permanent), {@code strength_inc} / {@code _dec}, {@code height_inc} / {@code _dec},
 *       {@code friction_inc} / {@code _dec}, {@code power_inc} / {@code _dec}, {@code speed_inc} / {@code _dec},
 *       {@code steer_inc} / {@code _dec}, {@code propulsion_toggle}, {@code steering_toggle}, {@code invert_propulsion},
 *       {@code invert_steering}, {@code set_propulsion_override}(−100 à 100), {@code set_steering_override}(−100 à 100),
 *       {@code set_speed_limit}(m/s) ; plus les communes ({@code onoff}, {@code on}, {@code off}). Toutes passent par
 *       {@link WheelSuspensionBlockEntity#update}, qui ramène le réglage dans ses bornes : un pas qui n'a plus d'effet (butée) rend faux ;</li>
 *   <li>propriétés : {@code speed} (m/s), {@code compression} (fraction de la course), {@code grounded}, {@code steer} (degrés),
 *       {@code power} (kW), {@code braking}, {@code obstructed} — mesures déposées par la physique du lot R2 (au repos tant qu'elle
 *       n'alimente pas la roue) ;</li>
 *   <li>action de grille : {@code handbrake_toggle} (barre d'outils du pilote, entrée numérotée comme les amortisseurs), qui bascule
 *       le frein à main du vaisseau ({@link WheelService#toggleHandbrake}, champ sauvegardé de {@code ShipControlState}).</li>
 * </ul>
 */
public final class WheelActions {
	/** Pas des actions {@code *_inc} / {@code *_dec} : pourcentages, hauteur (blocs), vitesse (m/s), braquage (degrés). */
	private static final int PERCENT_STEP = WheelParams.PERCENT_STEP;
	private static final double HEIGHT_STEP = WheelParams.LENGTH_STEP;
	private static final double SPEED_STEP = 1.0;
	private static final double STEER_STEP_DEG = 5.0;
	/** Bornes de l'argument de {@code set_speed_limit} : la plus haute des bornes des trois tailles (la taille ramène au sien). */
	private static final double SPEED_ARGUMENT_MAX = 40.0;

	private WheelActions() {
	}

	/** Enregistrement ; à appeler une fois à l'initialisation du mod (après les registres et le socle de la logique). */
	public static void register() {
		BlockActions.register(ModBlockEntities.WHEEL_SUSPENSION, List.of(
			ActionDef.of("brake_toggle", ArgType.NONE, call -> wheel(call).update(p -> p.withBrake(!p.brake()))),
			ActionDef.of("strength_inc", ArgType.NONE, call -> stepPercent(call, PERCENT_STEP, WheelParams::strengthPct, WheelParams::withStrengthPct)),
			ActionDef.of("strength_dec", ArgType.NONE, call -> stepPercent(call, -PERCENT_STEP, WheelParams::strengthPct, WheelParams::withStrengthPct)),
			ActionDef.of("height_inc", ArgType.NONE, call -> wheel(call).update(p -> p.withHeight(p.height() + HEIGHT_STEP, wheel(call).size()))),
			ActionDef.of("height_dec", ArgType.NONE, call -> wheel(call).update(p -> p.withHeight(p.height() - HEIGHT_STEP, wheel(call).size()))),
			ActionDef.of("friction_inc", ArgType.NONE, call -> stepPercent(call, PERCENT_STEP, WheelParams::frictionPct, WheelParams::withFrictionPct)),
			ActionDef.of("friction_dec", ArgType.NONE, call -> stepPercent(call, -PERCENT_STEP, WheelParams::frictionPct, WheelParams::withFrictionPct)),
			ActionDef.of("power_inc", ArgType.NONE, call -> stepPercent(call, PERCENT_STEP, WheelParams::powerPct, WheelParams::withPowerPct)),
			ActionDef.of("power_dec", ArgType.NONE, call -> stepPercent(call, -PERCENT_STEP, WheelParams::powerPct, WheelParams::withPowerPct)),
			ActionDef.of("speed_inc", ArgType.NONE, call -> wheel(call).update(p -> p.withMaxSpeed(p.maxSpeed() + SPEED_STEP, wheel(call).size()))),
			ActionDef.of("speed_dec", ArgType.NONE, call -> wheel(call).update(p -> p.withMaxSpeed(p.maxSpeed() - SPEED_STEP, wheel(call).size()))),
			ActionDef.of("steer_inc", ArgType.NONE, call -> wheel(call).update(p -> p.withMaxSteerDeg(p.maxSteerDeg() + STEER_STEP_DEG, wheel(call).size()))),
			ActionDef.of("steer_dec", ArgType.NONE, call -> wheel(call).update(p -> p.withMaxSteerDeg(p.maxSteerDeg() - STEER_STEP_DEG, wheel(call).size()))),
			ActionDef.of("propulsion_toggle", ArgType.NONE, call -> wheel(call).update(p -> p.withPropulsion(!p.propulsion()))),
			ActionDef.of("steering_toggle", ArgType.NONE, call -> wheel(call).update(p -> p.withSteering(!p.steering()))),
			ActionDef.of("invert_propulsion", ArgType.NONE, call -> wheel(call).update(p -> p.withInvertPropulsion(!p.invertPropulsion()))),
			ActionDef.of("invert_steering", ArgType.NONE, call -> wheel(call).update(p -> p.withInvertSteering(!p.invertSteering()))),
			ActionDef.of("set_propulsion_override", ArgType.number(-WheelParams.OVERRIDE_LIMIT_PCT, WheelParams.OVERRIDE_LIMIT_PCT),
				call -> wheel(call).update(p -> p.withPropulsionOverridePct((int) Math.round(number(call)), wheel(call).size()))),
			ActionDef.of("set_steering_override", ArgType.number(-WheelParams.OVERRIDE_LIMIT_PCT, WheelParams.OVERRIDE_LIMIT_PCT),
				call -> wheel(call).update(p -> p.withSteeringOverridePct((int) Math.round(number(call)), wheel(call).size()))),
			ActionDef.of("set_speed_limit", ArgType.number(0.0, SPEED_ARGUMENT_MAX),
				call -> wheel(call).update(p -> p.withMaxSpeed(number(call), wheel(call).size())))));

		PropertyRegistry.register(ModBlockEntities.WHEEL_SUSPENSION, List.of(
			PropertyDef.number("speed", numberOf(wheel -> wheel.isWorking() ? wheel.telemetry().speed() : 0.0)),
			PropertyDef.number("compression", numberOf(wheel -> wheel.telemetry().compression())),
			PropertyDef.bool("grounded", test(wheel -> wheel.isWorking() && wheel.telemetry().grounded())),
			PropertyDef.number("steer", numberOf(wheel -> wheel.telemetry().steerDeg())),
			PropertyDef.number("power", numberOf(wheel -> wheel.demand() * 1000.0)),
			PropertyDef.bool("braking", test(WheelSuspensionBlockEntity::isBraking)),
			PropertyDef.bool("obstructed", test(wheel -> wheel.isWorking() && (wheel.telemetry().obstructed()
				|| wheel.state() == WheelSuspensionBlockEntity.WheelState.OBSTRUCTED)))));

		// Frein à main du vaisseau (ShipControlState, lu par WheelService), seulement à bord d'un vaisseau.
		GridActions.register(ActionDef.of("handbrake_toggle", ArgType.NONE, call -> {
			if (!(call.context().ship().orElse(null) instanceof ShipEntity ship)) {
				return false;
			}
			WheelService.toggleHandbrake(ship);
			return true;
		}));
	}

	private static WheelSuspensionBlockEntity wheel(ActionCall call) {
		return (WheelSuspensionBlockEntity) call.block();
	}

	private static double number(ActionCall call) {
		return ((ActionArg.Num) call.arg()).value();
	}

	/** Fonction qui règle un pourcentage : nouvelle valeur et taille, nouveaux réglages. */
	@FunctionalInterface
	private interface PercentSetter {
		WheelParams with(WheelParams params, int value, WheelSize size);
	}

	private static boolean stepPercent(ActionCall call, int delta, ToIntFunction<WheelParams> read, PercentSetter setter) {
		WheelSuspensionBlockEntity wheel = wheel(call);
		WheelSize size = wheel.size();
		return wheel.update(p -> setter.with(p, read.applyAsInt(p) + delta, size));
	}

	private static ToDoubleFunction<SEBlockEntity> numberOf(ToDoubleFunction<WheelSuspensionBlockEntity> read) {
		return be -> be instanceof WheelSuspensionBlockEntity wheel ? read.applyAsDouble(wheel) : 0.0;
	}

	private static Predicate<SEBlockEntity> test(Predicate<WheelSuspensionBlockEntity> read) {
		return be -> be instanceof WheelSuspensionBlockEntity wheel && read.test(wheel);
	}
}
