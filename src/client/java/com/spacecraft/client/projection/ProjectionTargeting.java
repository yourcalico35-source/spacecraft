package com.spacecraft.client.projection;

import com.spacecraft.client.remote.ClientRemoteView;
import com.spacecraft.client.ship.ClientShipState;
import com.spacecraft.client.ship.ShipCameraFrame;
import com.spacecraft.client.ship.ShipTargeting;
import com.spacecraft.content.item.ToolTarget;
import com.spacecraft.content.item.WelderItem;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipRaycast;
import com.spacecraft.ship.attach.ShipAttachable;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.Shapes;
import org.jspecify.annotations.Nullable;

/**
 * Visée des cases projetées par la soudeuse à main (P9_DESIGN §9.4) : le rayon du regard est lancé, dans le repère de chaque
 * projection (le monde, ou le vaisseau porteur par sa pose courante, comme {@code ShipTargeting}), contre les cases où une
 * soudeuse peut poser un squelette, ou demander à sa base la tête d'une articulation (§9.12). Si une telle case est plus proche que la cible ordinaire (bloc du monde ou de vaisseau),
 * {@code ConstructionClient} l'annonce comme cible de l'outil ({@link ToolTarget.World} ou {@link ToolTarget.Ship}, sans
 * nouveau type de cible) ; le serveur revalide tout (portée, droits, constructibilité). Fil du client.
 */
public final class ProjectionTargeting {
	/** Case projetée visée : projection, case de grille, face et point d'impact (repère de la grille), distance à l'œil. */
	public record Hit(ClientProjections.Projection projection, @Nullable ShipEntity ship, BlockPos cell, BlockHitResult local, double distance) {
	}

	private static @Nullable Hit current;

	private ProjectionTargeting() {
	}

	/** Dernière case projetée visée (mise à jour avec la cible de l'outil), ou null. */
	public static @Nullable Hit current() {
		LocalPlayer player = Minecraft.getInstance().player;
		return player != null && player.getMainHandItem().getItem() instanceof WelderItem ? current : null;
	}

	/**
	 * Cible à annoncer si la soudeuse est tenue et qu'une case projetée posable est visée avant la cible ordinaire ; null
	 * sinon.
	 */
	public static @Nullable ToolTarget target(Minecraft minecraft) {
		current = null;
		LocalPlayer player = minecraft.player;
		if (player == null || minecraft.level == null || !(player.getMainHandItem().getItem() instanceof WelderItem)) {
			return null;
		}
		// Vue déportée (revue du lot 4) : le corps ne vise rien (MinecraftMixin#pick), la soudeuse non plus ; aucun rayon depuis le
		// corps, que la vue ne montre pas.
		if (ClientRemoteView.isViewing()) {
			return null;
		}
		Hit hit = raycast(minecraft, player);
		if (hit == null) {
			return null;
		}
		current = hit;
		BlockHitResult local = hit.local();
		if (hit.ship() == null) {
			return new ToolTarget.World(hit.cell(), local.getDirection(), local.getLocation());
		}
		double poseTick = hit.ship().getClientExtension() instanceof ClientShipState state ? state.interactionPoseTick() : 0.0;
		return new ToolTarget.Ship(hit.ship().getId(), Double.isFinite(poseTick) ? poseTick : 0.0, hit.cell(), local.getDirection(),
			local.getLocation());
	}

	private static @Nullable Hit raycast(Minecraft minecraft, LocalPlayer player) {
		Vec3 eye = ShipAttachable.isAttached(player) ? ShipCameraFrame.eyePosition(player, 1.0F, player.getEyeHeight()) : null;
		if (eye == null) {
			eye = player.getEyePosition();
		}
		Vec3 view = player.getViewVector(1.0F);
		double limit = player.blockInteractionRange();
		ShipRaycast.Hit shipHit = ShipTargeting.current();
		if (shipHit != null) {
			limit = Math.min(limit, shipHit.distance());
		} else if (minecraft.hitResult != null && minecraft.hitResult.getType() == HitResult.Type.BLOCK) {
			limit = Math.min(limit, minecraft.hitResult.getLocation().distanceTo(eye));
		}
		Hit best = null;
		for (ClientProjections.Projection projection : ClientProjections.current()) {
			if (projection.buildable.isEmpty()) {
				continue;
			}
			ShipEntity ship = projection.ship(minecraft.level);
			if (!projection.isWorld() && ship == null) {
				continue;
			}
			Vec3 from = ship == null ? eye : ship.getTransform().toLocal(eye);
			Vec3 direction = ship == null ? view : ship.getTransform().toLocalDir(view);
			double reach = best == null ? limit : Math.min(limit, best.distance());
			Vec3 to = from.add(direction.scale(reach));
			Hit hit = BlockGetter.traverseBlocks(from, to, projection, (candidate, pos) -> {
				if (!candidate.isBuildable(pos)) {
					return null;
				}
				BlockHitResult clip = Shapes.block().clip(from, to, pos);
				return clip == null ? null : new Hit(candidate, ship, pos.immutable(), clip, clip.getLocation().distanceTo(from));
			}, candidate -> null);
			if (hit != null && (best == null || hit.distance() < best.distance())) {
				best = hit;
			}
		}
		return best;
	}
}
