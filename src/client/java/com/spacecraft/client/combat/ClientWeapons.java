package com.spacecraft.client.combat;

import com.spacecraft.client.render.ship.ShipPartRenderers;
import com.spacecraft.client.ship.ClientShipState;
import com.spacecraft.network.payload.TurretStatePayload;
import com.spacecraft.network.payload.WeaponFirePayload;
import com.spacecraft.registry.ModEntities;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.math.ShipTransform;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLevelEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.client.rendering.v1.EntityRendererRegistry;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.world.phys.Vec3;

/**
 * Armes côté client (P9, lot 4) : réception des tirs (traceurs, éclairs et fumée de bouche) et des orientations de tourelles,
 * rendu des traceurs, des têtes de tourelle (monde et à bord) et des missiles. Appelé une fois par {@code SpaceCraftClient}.
 */
public final class ClientWeapons {
	private ClientWeapons() {
	}

	public static void initialize() {
		ClientPlayNetworking.registerGlobalReceiver(WeaponFirePayload.TYPE, (payload, context) -> acceptShots(payload));
		ClientPlayNetworking.registerGlobalReceiver(TurretStatePayload.TYPE, (payload, context) -> {
			ClientLevel level = Minecraft.getInstance().level;
			if (level != null) {
				ClientTurrets.accept(payload, now(level), level.getGameTime());
			}
		});
		EntityRendererRegistry.register(ModEntities.MISSILE, MissileRenderer::new);
		ShipPartRenderers.register(new TurretRenderer());
		LevelRenderEvents.COLLECT_SUBMITS.register(TracerRenderer::collect);
		LevelRenderEvents.COLLECT_SUBMITS.register(TurretRenderer::collectWorld);
		ClientTickEvents.END_LEVEL_TICK.register(level -> {
			TracerRenderer.tick(level);
			if (level.getGameTime() % 20 == 0) {
				ClientTurrets.prune(level.getGameTime());
			}
		});
		ClientPlayConnectionEvents.DISCONNECT.register((listener, client) -> clear());
		ClientLevelEvents.AFTER_CLIENT_LEVEL_CHANGE.register((client, level) -> clear());
	}

	private static void clear() {
		TracerRenderer.clear();
		ClientTurrets.clear();
	}

	/** Temps client en ticks fractionnaires (dernière image). */
	static double now(ClientLevel level) {
		return level.getGameTime() + Minecraft.getInstance().getDeltaTracker().getGameTimeDeltaPartialTick(true);
	}

	/**
	 * Tirs reçus : traceur pour une balle (placé sur la pose de rendu à sa première image, {@link TracerRenderer}) ; éclair et
	 * fumée de bouche (le missile est une entité, il a sa propre traînée).
	 */
	static void acceptShots(WeaponFirePayload payload) {
		Minecraft minecraft = Minecraft.getInstance();
		ClientLevel level = minecraft.level;
		if (level == null) {
			return;
		}
		float partial = minecraft.getDeltaTracker().getGameTimeDeltaPartialTick(true);
		ShipManager ships = ShipManager.get(level);
		for (WeaponFirePayload.Shot shot : payload.shots()) {
			Vec3 origin = new Vec3(shot.x(), shot.y(), shot.z());
			if (shot.shipId() != WeaponFirePayload.WORLD) {
				ShipEntity ship = ships.byId(shot.shipId());
				if (ship == null) {
					continue;
				}
				ShipTransform pose = ship.getClientExtension() instanceof ClientShipState client ? client.renderTransform(partial) : ship.getTransform();
				origin = pose.toWorld(origin);
			}
			Vec3 velocity = new Vec3(shot.vx(), shot.vy(), shot.vz());
			Vec3 dir = velocity.lengthSqr() > 1.0e-9 ? velocity.normalize() : Vec3.ZERO;
			if (shot.kind() == WeaponFirePayload.BULLET) {
				TracerRenderer.add(shot);
				level.addParticle(ParticleTypes.SMALL_FLAME, origin.x + dir.x * 0.1, origin.y + dir.y * 0.1, origin.z + dir.z * 0.1,
					dir.x * 0.05, dir.y * 0.05, dir.z * 0.05);
				if (level.getRandom().nextInt(3) == 0) {
					level.addParticle(ParticleTypes.SMOKE, origin.x, origin.y, origin.z, dir.x * 0.02, dir.y * 0.02 + 0.01, dir.z * 0.02);
				}
			} else {
				for (int i = 0; i < 6; i++) {
					level.addParticle(ParticleTypes.CLOUD, origin.x, origin.y, origin.z, (level.getRandom().nextDouble() - 0.5) * 0.15,
						(level.getRandom().nextDouble() - 0.5) * 0.15, (level.getRandom().nextDouble() - 0.5) * 0.15);
				}
				level.addParticle(ParticleTypes.FLAME, origin.x, origin.y, origin.z, 0.0, 0.0, 0.0);
			}
		}
	}
}
