package com.spacecraft.client.suit.look;

import com.spacecraft.survival.look.SuitSlot;
import java.util.List;
import java.util.Map;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.model.player.PlayerModel;

/** Os qui portent les pièces : ceux du joueur, ou une pose debout fixe pour les vignettes. */
record SuitBones(ModelPart head, ModelPart body, ModelPart rightArm, ModelPart leftArm, ModelPart rightLeg, ModelPart leftLeg) {
	static final SuitBones STANDING = new SuitBones(
		at(0, 0, 0, 0), at(0, 0, 0, 0), at(-5, 2, 0, 0.07F), at(5, 2, 0, -0.07F), at(-1.9F, 12, 0, 0), at(1.9F, 12, 0, 0));

	static SuitBones of(PlayerModel model) {
		return new SuitBones(model.head, model.body, model.rightArm, model.leftArm, model.rightLeg, model.leftLeg);
	}

	private static ModelPart at(float x, float y, float z, float zRot) {
		ModelPart part = new ModelPart(List.of(), Map.of());
		part.setPos(x, y, z);
		part.zRot = zRot;
		return part;
	}

	ModelPart of(SuitSlot slot) {
		return switch (slot) {
			case HELMET -> head;
			case RIGHT_ARM -> rightArm;
			case LEFT_ARM -> leftArm;
			case RIGHT_LEG, RIGHT_BOOT -> rightLeg;
			case LEFT_LEG, LEFT_BOOT -> leftLeg;
			case TORSO, BACKPACK, ACCESSORY -> body;
		};
	}

	/** Os d'un accessoire, dans l'ordre de {@code SuitModels}. */
	ModelPart ofAccessory(int accessory) {
		return switch (accessory) {
			case 0, 3, 4, 8, 13 -> head;
			case 5, 12 -> leftArm;
			case 11 -> leftLeg;
			case 7 -> rightLeg;
			default -> body;
		};
	}
}
