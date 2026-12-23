package com.spacecraft.ship.attach;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.ship.ShipEntity;
import java.util.List;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.ExperienceOrb;
import net.minecraft.world.entity.ambient.Bat;
import net.minecraft.world.entity.animal.allay.Allay;
import net.minecraft.world.entity.animal.axolotl.Axolotl;
import net.minecraft.world.entity.animal.bee.Bee;
import net.minecraft.world.entity.animal.camel.Camel;
import net.minecraft.world.entity.animal.cow.Cow;
import net.minecraft.world.entity.animal.dolphin.Dolphin;
import net.minecraft.world.entity.animal.fish.Cod;
import net.minecraft.world.entity.animal.fish.Salmon;
import net.minecraft.world.entity.animal.frog.Frog;
import net.minecraft.world.entity.animal.happyghast.HappyGhast;
import net.minecraft.world.entity.animal.nautilus.Nautilus;
import net.minecraft.world.entity.animal.parrot.Parrot;
import net.minecraft.world.entity.animal.sheep.Sheep;
import net.minecraft.world.entity.animal.squid.GlowSquid;
import net.minecraft.world.entity.animal.squid.Squid;
import net.minecraft.world.entity.boss.enderdragon.EnderDragon;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.monster.Ghast;
import net.minecraft.world.entity.monster.Guardian;
import net.minecraft.world.entity.monster.Phantom;
import net.minecraft.world.entity.monster.cubemob.Slime;
import net.minecraft.world.entity.monster.spider.Spider;
import net.minecraft.world.entity.monster.zombie.Zombie;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.arrow.Arrow;
import net.minecraft.world.entity.vehicle.boat.Boat;
import net.minecraft.world.entity.vehicle.minecart.Minecart;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** Entités embarquées (P8, lot D, étape D1) : genres embarquables par classe et règle d'état (P8_DESIGN §7.2). */
class CarriedRulesTest {
	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	@Test
	void itemsAreCarriedAsItems() {
		assertEquals(CarriedRules.Kind.ITEM, CarriedRules.kindOf(ItemEntity.class));
	}

	@Test
	void groundCreaturesAndArmorStandsAreCarriedAsMobs() {
		for (Class<? extends Entity> type : List.of(Sheep.class, Cow.class, Zombie.class, Spider.class, Camel.class, Slime.class, Axolotl.class,
			Frog.class, ArmorStand.class)) {
			assertEquals(CarriedRules.Kind.MOB, CarriedRules.kindOf(type), type.getSimpleName());
		}
	}

	@Test
	void flyingAndAquaticCreaturesAreNotCarried() {
		for (Class<? extends Entity> type : List.of(Bee.class, Parrot.class, Bat.class, Allay.class, Ghast.class, HappyGhast.class, Phantom.class,
			EnderDragon.class, Cod.class, Salmon.class, Squid.class, GlowSquid.class, Dolphin.class, Guardian.class, Nautilus.class)) {
			assertEquals(CarriedRules.Kind.NONE, CarriedRules.kindOf(type), type.getSimpleName());
		}
	}

	@Test
	void playersShipsAndOtherEntitiesAreNotCarried() {
		for (Class<? extends Entity> type : List.of(Player.class, ServerPlayer.class, ShipEntity.class, Arrow.class, Boat.class, Minecart.class,
			ExperienceOrb.class)) {
			assertEquals(CarriedRules.Kind.NONE, CarriedRules.kindOf(type), type.getSimpleName());
		}
	}

	@Test
	void stateRuleExcludesPassengersMountsGhostsDeadAndTagged() {
		CarriedRules.Kind mob = CarriedRules.Kind.MOB;
		assertTrue(CarriedRules.eligible(mob, true, false, false, false, false));
		assertTrue(CarriedRules.eligible(CarriedRules.Kind.ITEM, true, false, false, false, false));
		assertFalse(CarriedRules.eligible(CarriedRules.Kind.NONE, true, false, false, false, false), "genre non embarquable");
		assertFalse(CarriedRules.eligible(mob, false, false, false, false, false), "morte");
		assertFalse(CarriedRules.eligible(mob, true, true, false, false, false), "passager");
		assertFalse(CarriedRules.eligible(mob, true, false, true, false, false), "monture portant un passager");
		assertFalse(CarriedRules.eligible(mob, true, false, false, true, false), "sans physique");
		assertFalse(CarriedRules.eligible(mob, true, false, false, false, true), "tag not_carriable");
	}
}
