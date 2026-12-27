package com.spacecraft.shield;

import com.spacecraft.combat.Shooter;
import com.spacecraft.grid.construction.ConstructionSettings;
import com.spacecraft.ship.ShipEntity;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Là où les coups rencontrent un bouclier, juste avant la coque (docs/SHIELD_FIELD_DESIGN.md). Appelé par chaque chemin de dégâts une
 * fois les règles des armes et les protections vérifiées : un coup interdit n'use pas la réserve. Sans bouclier levé, deux lectures de
 * champ. Meuleuse, casse à la main et commandes ne passent pas par ici : le bouclier n'arrête pas les outils.
 */
public final class ShieldGuard {
	/** Usure de la réserve par point arrêté : une explosion touche beaucoup de blocs à la fois, un choc abîme toute une face. */
	private static final double SHOT = 1.0, BLAST = 0.2, CRASH = 0.5;
	/** Reste d'un coup trop faible pour compter. */
	private static final double NOTHING = 0.01;

	private ShieldGuard() {
	}

	/** Balle ou flamme de {@code points} sur le bloc local {@code pos} : points qui atteignent la coque, 0 si tout est arrêté. */
	public static float shot(ShipEntity ship, BlockPos pos, float points, Shooter shooter) {
		ShieldGeneratorBlockEntity shield = ShieldGeneratorBlockEntity.of(ship);
		// Ses propres flammes partent de l'intérieur du bouclier.
		return shield == null || shooter.excludes(ship) ? points
			: absorb(shield, ship, points, SHOT, pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5);
	}

	/**
	 * Part d'une explosion, {@code points} pour un bloc du vaisseau : points qui atteignent la coque. {@code at} : le point du vaisseau
	 * où la montrer (repère local). {@code carrier} : vaisseau dont un bloc a explosé, ou null ; sa propre explosion part de l'intérieur
	 * du bouclier, qui ne l'arrête pas.
	 */
	public static float blast(ShipEntity ship, @Nullable ShipEntity carrier, Vec3 at, float points) {
		ShieldGeneratorBlockEntity shield = ShieldGeneratorBlockEntity.of(ship);
		return shield == null || carrier != null && ShipShield.root(carrier) == ShipShield.root(ship) ? points
			: absorb(shield, ship, points, BLAST, at.x, at.y, at.z);
	}

	/** Part de la coque dans l'énergie (J) d'un choc au point local {@code at} : énergie qui atteint la coque. */
	public static double crash(ShipEntity ship, Vec3 at, double energy) {
		ShieldGeneratorBlockEntity shield = energy > 0.0 ? ShieldGeneratorBlockEntity.of(ship) : null;
		if (shield == null) {
			return energy;
		}
		double perPoint = Math.max(1.0, ConstructionSettings.impactEnergyPerPoint);
		return absorb(shield, ship, (float) (energy / perPoint), CRASH, at.x, at.y, at.z) * perPoint;
	}

	private static float absorb(ShieldGeneratorBlockEntity shield, ShipEntity ship, float points, double weight, double x, double y, double z) {
		double left = shield.absorb(ship, points, weight, x, y, z);
		return left <= NOTHING ? 0.0F : (float) left;
	}
}
