package com.spacecraft.combat;

import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.registry.ModItems;
import java.util.Locale;
import java.util.function.Supplier;
import net.minecraft.world.item.Item;

/**
 * Armes du lot 4 (P9_DESIGN §8.2) : deux armes fixes (un bloc chacune, une block entity commune {@code spacecraft:weapon}) et deux
 * tourelles (un bloc chacune, une block entity commune {@code spacecraft:turret}) : la tourelle gatling, qui tire les balles de la
 * gatling, et la tourelle lance-missiles (2026-10-22, P9_DESIGN §8.13), qui tire les missiles du lance-missiles.
 */
public enum WeaponKind {
	/** Gatling fixe : balles simulées sans entité ({@link BulletSystem}). */
	GATLING(BlockDefinitions.GATLING, () -> ModItems.GATLING_AMMO, false),
	/** Lance-missiles fixe : missiles ({@link MissileEntity}), explosion à l'impact. */
	MISSILE(BlockDefinitions.MISSILE, () -> ModItems.MISSILE, true),
	/** Tourelle gatling automatique ({@link TurretBlockEntity}). */
	GATLING_TURRET(BlockDefinitions.GATLING_TURRET, () -> ModItems.GATLING_AMMO, false),
	/** Tourelle lance-missiles automatique ({@link TurretBlockEntity}) : missiles guidés vers la cible verrouillée. */
	MISSILE_TURRET(BlockDefinitions.MISSILE_TURRET, () -> ModItems.MISSILE, true);

	private static final WeaponKind[] VALUES = values();

	private final BlockDefinitions.WeaponDefinition definition;
	private final Supplier<Item> ammo;
	private final boolean missile;

	WeaponKind(BlockDefinitions.WeaponDefinition definition, Supplier<Item> ammo, boolean missile) {
		this.definition = definition;
		this.ammo = ammo;
		this.missile = missile;
	}

	public BlockDefinitions.WeaponDefinition definition() {
		return definition;
	}

	/** Objet de munition tiré des cargos. */
	public Item ammo() {
		return ammo.get();
	}

	/** Tire des missiles (sinon des balles). */
	public boolean firesMissiles() {
		return missile;
	}

	/** Tourelle automatique (bloc {@link TurretBlock}, block entity {@link TurretBlockEntity}). */
	public boolean isTurret() {
		return this == GATLING_TURRET || this == MISSILE_TURRET;
	}

	public String id() {
		return name().toLowerCase(Locale.ROOT);
	}

	public static WeaponKind byOrdinal(int ordinal) {
		return VALUES[Math.floorMod(ordinal, VALUES.length)];
	}
}
