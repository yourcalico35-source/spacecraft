package com.spacecraft.client.render.ship;

import com.mojang.blaze3d.vertex.PoseStack;
import com.spacecraft.client.render.block.WheelSuspensionRenderer;
import com.spacecraft.client.ship.ClientShipState;
import com.spacecraft.client.ship.ClientWheels;
import com.spacecraft.content.block.mech.WheelSuspensionBlock;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.network.payload.ShipWheelsPayload;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.wheel.WheelSize;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.block.state.BlockState;
import org.jspecify.annotations.Nullable;

/**
 * Roues des vaisseaux (WHEELS_DESIGN, lot R3) : jambe et roue de chaque bloc de suspension à bord, dessinées par
 * {@link WheelSuspensionRenderer#submitWheel} dans le repère local du vaisseau (le carter est dans le maillage). Compression, roulement
 * et braquage viennent de {@link ClientWheels} (jeu de roues prédit pour le vaisseau du pilote, lancer de rayons sur le monde client
 * pour les autres), interpolés à la fraction d'image ; la hauteur réglée de chaque roue est transmise au dessin, qui place la roue là
 * où la physique la porte. Une roue non physique (sous son palier opérationnel) pend au repos ; un squelette (palier {@code FRAME})
 * n'a pas encore de roue. Éclairage : lumière monde de la section du bloc.
 */
public final class WheelPartRenderer implements ShipPartRenderers.ShipPartRenderer<WheelPartRenderer.Frame> {
	/**
	 * Une roue d'une image : position locale du carter, taille, face de montage, hauteur réglée, compression, roulement et braquage
	 * du rendu.
	 */
	public record Wheel(BlockPos pos, WheelSize size, Direction mount, double height, double compression, float roll, float steer,
			boolean mirrored, int light) {
	}

	/** Roues d'un vaisseau pour une image. */
	public record Frame(List<Wheel> wheels) {
	}

	@Override
	public @Nullable Frame extract(ShipEntity ship, ShipRenderState state, float partialTicks) {
		ClientWheels.Wheels data = ClientWheels.of(ship.getId());
		if (data == null || !(ship.getClientExtension() instanceof ClientShipState client)) {
			return null;
		}
		List<Wheel> wheels = new ArrayList<>(data.wheels.size());
		for (int j = 0; j < data.wheels.size(); j++) {
			ShipWheelsPayload.Wheel wheel = data.wheels.get(j);
			BlockState block = ship.getStorage().getBlockState(wheel.pos().getX(), wheel.pos().getY(), wheel.pos().getZ());
			if (!(block.getBlock() instanceof WheelSuspensionBlock) || BuildStage.of(block) == BuildStage.FRAME) {
				// Bloc retiré avant la prochaine diffusion des roues, ou squelette : pas de roue.
				continue;
			}
			int i = data.wheelSpec[j];
			double compression = i >= 0 && data.advanced() ? data.compression(i, partialTicks) : 0.0;
			float roll = i >= 0 ? (float) data.roll(i, partialTicks) : 0.0F;
			// Braquage physique positif vers f0 × up : rotation de −θ autour du haut (le rendu tourne autour de +Y).
			float steer = i >= 0 ? (float) -data.steer(i, partialTicks) : 0.0F;
			long section = SectionPos.asLong(wheel.pos().getX() >> 4, wheel.pos().getY() >> 4, wheel.pos().getZ() >> 4);
			boolean mirrored = i >= 0 && data.mirrored(i);
			// Hauteur réglée : celle de la spécification que la physique simule (la compression se compte depuis sa pleine détente).
			double height = i >= 0 ? data.specs.get(i).height() : wheel.params().height();
			wheels.add(new Wheel(wheel.pos(), wheel.size(), WheelSuspensionBlock.mount(block), height, compression, roll, steer, mirrored,
				client.sectionLight(section)));
		}
		return wheels.isEmpty() ? null : new Frame(List.copyOf(wheels));
	}

	@Override
	public void submit(Frame frame, ShipRenderState state, PoseStack poseStack, SubmitNodeCollector collector) {
		for (Wheel wheel : frame.wheels()) {
			poseStack.pushPose();
			poseStack.translate(wheel.pos().getX(), wheel.pos().getY(), wheel.pos().getZ());
			WheelSuspensionRenderer.submitWheel(poseStack, collector, wheel.size(), wheel.mount(), wheel.height(), wheel.compression(),
				wheel.roll(), wheel.steer(), wheel.mirrored(), wheel.light());
			poseStack.popPose();
		}
	}
}
