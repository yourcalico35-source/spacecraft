package com.spacecraft.content.item;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import java.util.Optional;
import net.minecraft.SharedConstants;
import net.minecraft.core.Direction;
import net.minecraft.network.VarInt;
import net.minecraft.resources.Identifier;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Sélection de l'outil de construction sur le réseau (corrections après revue, point 8) : aller-retour des 24 orientations de
 * forme ; un ordinal hors bornes (paquet créatif malformé) se lit comme l'identité, sans exception.
 */
class ConstructionSelectionCodecTest {
	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	@Test
	void roundTripOfEveryOrientation() {
		Identifier id = Identifier.fromNamespaceAndPath("spacecraft", "light_armor_slope_1x1");
		for (ShapeOrientation orientation : ShapeOrientation.values()) {
			ConstructionSelection selection = new ConstructionSelection(id, Optional.empty(), Optional.of(orientation));
			ByteBuf buffer = Unpooled.buffer();
			ConstructionSelection.STREAM_CODEC.encode(buffer, selection);
			assertEquals(selection, ConstructionSelection.STREAM_CODEC.decode(buffer));
		}
		ConstructionSelection facing = new ConstructionSelection(id, Optional.of(Direction.EAST));
		ByteBuf buffer = Unpooled.buffer();
		ConstructionSelection.STREAM_CODEC.encode(buffer, facing);
		assertEquals(facing, ConstructionSelection.STREAM_CODEC.decode(buffer));
	}

	@Test
	void outOfRangeOrdinalReadsAsIdentity() {
		for (int ordinal : new int[] {24, 99, 1 << 20}) {
			ByteBuf buffer = Unpooled.buffer();
			Identifier.STREAM_CODEC.encode(buffer, Identifier.fromNamespaceAndPath("spacecraft", "light_armor_corner"));
			buffer.writeBoolean(false);
			buffer.writeBoolean(true);
			VarInt.write(buffer, ordinal);
			ConstructionSelection decoded = ConstructionSelection.STREAM_CODEC.decode(buffer);
			assertEquals(Optional.of(ShapeOrientation.NORTH_UP), decoded.orientation(), "ordinal " + ordinal);
		}
	}
}
