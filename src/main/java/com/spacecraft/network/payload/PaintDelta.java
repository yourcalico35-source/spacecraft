package com.spacecraft.network.payload;

import com.spacecraft.paint.Paint;
import net.minecraft.network.FriendlyByteBuf;

/** Peintures ({@link Paint}) d'une liste de positions, à la fin d'un payload de changements : un seul octet si aucune n'est peinte. */
final class PaintDelta {
	private PaintDelta() {
	}

	static void write(FriendlyByteBuf buf, int[] paints) {
		boolean any = false;
		for (int paint : paints) {
			any |= Paint.isPainted(paint);
		}
		buf.writeBoolean(any);
		if (any) {
			for (int paint : paints) {
				buf.writeInt(paint);
			}
		}
	}

	static int[] read(FriendlyByteBuf buf, int count) {
		int[] paints = new int[count];
		if (buf.readBoolean()) {
			for (int i = 0; i < count; i++) {
				paints[i] = Paint.sanitize(buf.readInt());
			}
		}
		return paints;
	}
}
