package com.spacecraft.combat;

/**
 * Bloc qui porte une arme, à l'une ou l'autre taille : arme fixe ({@link WeaponBlock}) ou tourelle ({@link TurretBlock}), et leurs
 * successeurs à empreinte ({@link LargeWeaponBlock}). {@link WeaponKind#isTurret} les distingue.
 */
public interface WeaponHolder {
	WeaponKind kind();
}
