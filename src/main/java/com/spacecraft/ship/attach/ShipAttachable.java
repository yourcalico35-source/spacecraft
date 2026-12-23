package com.spacecraft.ship.attach;

import net.minecraft.world.entity.Entity;
import org.jspecify.annotations.Nullable;

/**
 * Interface « duck » ajoutée à {@link Entity} par mixin : porte l'attache éventuelle de l'entité à un vaisseau. Le test
 * {@code != null} sert de garde bon marché à tous les mixins de la vie à bord.
 */
public interface ShipAttachable {
	@Nullable ShipAttachment spacecraft$getAttachment();

	void spacecraft$setAttachment(@Nullable ShipAttachment attachment);

	/** Attache de l'entité, ou null. */
	static @Nullable ShipAttachment of(Entity entity) {
		return ((ShipAttachable) entity).spacecraft$getAttachment();
	}

	static boolean isAttached(Entity entity) {
		return ((ShipAttachable) entity).spacecraft$getAttachment() != null;
	}

	static void set(Entity entity, @Nullable ShipAttachment attachment) {
		((ShipAttachable) entity).spacecraft$setAttachment(attachment);
	}
}
