package com.spacecraft.client.projection;

import com.spacecraft.blueprint.BlueprintData;
import com.spacecraft.blueprint.ProjectionCompare;
import com.spacecraft.blueprint.ProjectionLayers;
import com.spacecraft.client.ModUiScale;
import com.spacecraft.client.construction.ConstructionClient;
import com.spacecraft.client.logic.LogicUi;
import com.spacecraft.client.remote.ClientRemoteView;
import com.spacecraft.content.block.Constructible;
import com.spacecraft.content.item.WelderItem;
import com.spacecraft.core.definition.ConstructionDefinition;
import com.spacecraft.core.definition.ConstructionDefinitions;
import com.spacecraft.ship.ShipEntity;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElement;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * HUD des projections (P9_DESIGN §9.4, « blocs restants : n »), à droite du réticule (à la place du HUD de construction,
 * qui s'efface quand une case projetée est visée), soudeuse en main : projection visée (sinon {@link #focused}), blocs restants (bilan du client, mêmes règles que le serveur), couches montrées et ce
 * qu'il y reste si elles ne le sont pas toutes ({@link ProjectionLayers}), parties mobiles qui attendent leur tête (P9_DESIGN §9.12), et pour une
 * case projetée visée, le bloc à poser et sa première unité (nombre en inventaire). Rien quand la soudeuse vise un bloc
 * constructible réel : le HUD de construction le décrit. Même famille visuelle que le HUD de construction (P4).
 */
public final class ProjectionHud implements HudElement {
	private static final int PANEL = 0xC82B3036;
	private static final int PANEL_INSET = 0xD822262B;
	private static final int EDGE = 0xFF59616B;
	private static final int AMBER = 0xFFFFB000;
	private static final int AMBER_DIM = 0xFF7A5A12;
	private static final int LABEL = 0xFF8D97A1;
	private static final int TEXT = 0xFFDCE1E6;
	private static final int GOOD = 0xFF7BCB6A;
	private static final int BAD = 0xFFE5583F;
	private static final int HOLO = 0xFF5AA8FF;
	private static final int WIDTH = 170;
	/** Espace réservé en bas (pixels à l'échelle de Minecraft) : barre rapide, jauges et message de barre d'action (comme le HUD de construction). */
	private static final int BOTTOM_RESERVE = 72;
	private static final int HEADER = 12;
	private static final int LINE = 10;
	/** Décalage du panneau à droite du réticule (pixels à l'échelle de Minecraft). */
	private static final int GAP = 14;
	private static final double NEAR = 32.0;
	/** Dernière projection visée ou réglée aux touches ; elle le reste sans case à viser tant qu'elle est montrée par couches. */
	private static ClientProjections.@Nullable Key followed;

	@Override
	public void extractRenderState(GuiGraphicsExtractor graphics, DeltaTracker deltaTracker) {
		Minecraft minecraft = Minecraft.getInstance();
		LocalPlayer player = minecraft.player;
		if (player == null || minecraft.level == null || minecraft.gui.hud.isHidden() || minecraft.gui.screen() != null
			|| !(player.getMainHandItem().getItem() instanceof WelderItem)) {
			return;
		}
		ProjectionTargeting.Hit target = ProjectionTargeting.current();
		if (target == null) {
			ConstructionClient.Aim aim = ConstructionClient.aim(minecraft);
			if (aim != null && Constructible.is(aim.state())) {
				return;
			}
		}
		ClientProjections.Projection projection = focused(minecraft, player);
		if (projection == null || projection.plan() == null) {
			return;
		}
		BlueprintData plan = projection.plan();
		ProjectionCompare.Report report = projection.report();
		BlockState planned = target == null ? null : target.projection().plannedAt(target.cell());
		ConstructionDefinition def = planned == null ? null : ConstructionDefinitions.get(planned);
		ProjectionLayers layers = projection.layers();
		boolean layered = layers.mode() != ProjectionLayers.Mode.ALL;
		int height = HEADER + 4 + LINE * ((def != null ? 4 : 2) + (layered ? 1 : 0) + (report.waitingParts() > 0 ? 1 : 0)) + 2;
		int x0 = graphics.guiWidth() / 2 + ModUiScale.minecraftPixels(GAP);
		int y0 = Math.max(4, Math.min(graphics.guiHeight() / 2 - height / 2,
			graphics.guiHeight() - ModUiScale.minecraftPixels(BOTTOM_RESERVE) - height));
		Font font = minecraft.font;
		frame(graphics, font, x0, y0, height, Component.translatable("hud.spacecraft.projection.title", plan.name()));
		int y = y0 + HEADER + 4;
		if (report.complete() && report.total() > 0) {
			graphics.text(font, Component.translatable("hud.spacecraft.projection.complete"), x0 + 4, y, GOOD, false);
		} else {
			graphics.text(font, Component.translatable("hud.spacecraft.projection.remaining", report.remaining()), x0 + 4, y, TEXT, false);
		}
		y += LINE;
		if (layered) {
			Component line = Component.translatable(layers.mode() == ProjectionLayers.Mode.SINGLE ? "hud.spacecraft.projection.layer"
				: "hud.spacecraft.projection.layers", layers.layer(), projection.layerCount(), projection.layerRemaining());
			graphics.text(font, LogicUi.trim(font, line.getString(), WIDTH - 8), x0 + 4, y, projection.layerRemaining() == 0 ? GOOD : TEXT, false);
			y += LINE;
		}
		if (report.waitingParts() > 0) {
			graphics.text(font, LogicUi.trim(font, waiting(report.waitingParts()).getString(), WIDTH - 8), x0 + 4, y, AMBER, false);
			y += LINE;
		}
		graphics.text(font, Component.translatable("hud.spacecraft.projection.detail", report.weld(), report.missing() + report.floating(),
			report.conflicts() + report.unrotatable()), x0 + 4, y, LABEL, false);
		if (def != null) {
			y += LINE;
			graphics.text(font, font.plainSubstrByWidth(Component.translatable("hud.spacecraft.projection.target", planned.getBlock().getName()).getString(),
				WIDTH - 8), x0 + 4, y, HOLO, false);
			y += LINE;
			Item first = def.unit(0);
			int owned = player.hasInfiniteMaterials() ? Integer.MAX_VALUE : player.getInventory().countItem(first);
			Component cost = Component.translatable("hud.spacecraft.projection.first_unit", Component.translatable(first.getDescriptionId()),
				player.hasInfiniteMaterials() ? "∞" : Integer.toString(owned));
			graphics.text(font, font.plainSubstrByWidth(cost.getString(), WIDTH - 8), x0 + 4, y, owned > 0 ? TEXT : BAD, false);
		}
	}

	/** « N parties attendent leur tête » (HUD et écran du projecteur). */
	static Component waiting(int parts) {
		return Component.translatable(parts == 1 ? "gui.spacecraft.projector.waiting_one" : "gui.spacecraft.projector.waiting", parts);
	}

	/**
	 * Projection principale décrite par le HUD et réglée par les touches des couches, à moins de {@value #NEAR} blocs de l'hologramme ou de son
	 * projecteur : celle de la case visée ; sinon la dernière visée ou réglée si elle est montrée par couches (une couche achevée n'a
	 * plus rien à viser, et c'est là qu'on veut la suivante) ; sinon la plus proche. Les parties mobiles comptent pour leur projecteur, où que
	 * soit leur bras.
	 */
	static ClientProjections.@Nullable Projection focused(Minecraft minecraft, LocalPlayer player) {
		ProjectionTargeting.Hit target = ProjectionTargeting.current();
		if (target != null) {
			follow(target.projection());
			return target.projection().main();
		}
		ClientProjections.Projection best = null;
		double bestDistance = NEAR * NEAR;
		double bestToProjector = Double.MAX_VALUE;
		// Vue déportée (revue du lot 4) : la projection la plus proche de l'œil du drone.
		Vec3 eye = ClientRemoteView.viewPoint(player.getEyePosition());
		for (ClientProjections.Projection projection : ClientProjections.current()) {
			ShipEntity ship = projection.ship(minecraft.level);
			Vec3 projector = projection.projectorCenter(minecraft.level);
			if (!projection.isWorld() && ship == null || projector == null) {
				continue;
			}
			Vec3 local = ship == null ? eye : ship.getTransform().toLocal(eye);
			double toProjector = projector.distanceToSqr(eye);
			double distance = Math.min(toProjector, AABB.of(projection.projected.gridBounds()).distanceToSqr(local));
			if (distance > NEAR * NEAR) {
				continue;
			}
			if (projection.main().key().equals(followed) && projection.layers().mode() != ProjectionLayers.Mode.ALL) {
				return projection.main();
			}
			// Dans plusieurs hologrammes à la fois : le projecteur départage.
			if (distance < bestDistance || distance == bestDistance && toProjector < bestToProjector) {
				bestDistance = distance;
				bestToProjector = toProjector;
				best = projection.main();
			}
		}
		return best;
	}

	static void follow(ClientProjections.Projection projection) {
		followed = projection.main().key();
	}

	private static void frame(GuiGraphicsExtractor graphics, Font font, int x0, int y0, int height, Component title) {
		graphics.fill(x0, y0, x0 + WIDTH, y0 + height, PANEL);
		graphics.outline(x0, y0, WIDTH, height, EDGE);
		graphics.fill(x0 + 1, y0 + 1, x0 + WIDTH - 1, y0 + HEADER, PANEL_INSET);
		graphics.fill(x0 + 1, y0 + HEADER, x0 + WIDTH - 1, y0 + HEADER + 1, AMBER_DIM);
		graphics.fill(x0 + 1, y0 + 1, x0 + 3, y0 + HEADER, HOLO);
		graphics.text(font, font.plainSubstrByWidth(title.getString(), WIDTH - 10), x0 + 6, y0 + 3, AMBER, false);
	}
}
