package com.spacecraft.survival.look;

import com.google.common.annotations.VisibleForTesting;
import com.spacecraft.SpaceCraft;
import com.spacecraft.registry.ModAttachments;
import net.fabricmc.fabric.api.attachment.v1.AttachmentRegistry;
import net.fabricmc.fabric.api.attachment.v1.AttachmentType;
import net.fabricmc.fabric.api.entity.event.v1.ServerPlayerEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.player.Player;
import org.jspecify.annotations.Nullable;

/**
 * Tenues composées avec l'addon SpaceCraft Suit (0.1 à 0.6.1), dont cette fonction est issue : l'attachement {@code spacecraft_suit:look}
 * du joueur est relu à son arrivée et devient {@code spacecraft:suit_look}. Mêmes champs, donc même codec ; un modèle que nous n'avons pas
 * repris retombe sur le premier, et les accessoires au-delà du quatrième sont ôtés ({@link SuitLook}). Lecture seule : l'ancienne donnée
 * est retirée à la première conversion.
 *
 * <p>Sans effet si l'addon est installé : les deux ne peuvent pas marcher ensemble ({@code breaks} de {@code fabric.mod.json}).
 */
public final class LegacySuit {
	public static final String MOD_ID = "spacecraft_suit";
	/** Ancien attachement, ou null si l'addon est là (il l'enregistre lui-même). */
	private static @Nullable AttachmentType<SuitLook> look;

	private LegacySuit() {
	}

	static void initialize() {
		if (FabricLoader.getInstance().isModLoaded(MOD_ID)) {
			return;
		}
		look = AttachmentRegistry.create(Identifier.fromNamespaceAndPath(MOD_ID, "look"), builder -> builder.persistent(SuitLook.CODEC).copyOnDeath());
		ServerPlayerEvents.JOIN.register(LegacySuit::convert);
	}

	/** Reprend l'ancienne tenue de ce joueur s'il n'en a pas encore composé une chez nous. */
	private static void convert(Player player) {
		SuitLook old = look == null ? null : player.removeAttached(look);
		if (old != null && !player.hasAttached(ModAttachments.SUIT_LOOK)) {
			player.setAttached(ModAttachments.SUIT_LOOK, old);
			SpaceCraft.LOGGER.info("Tenue de {} reprise de l'addon SpaceCraft Suit", player.getGameProfile().name());
		}
	}

	/** Attachement de l'addon (tests). */
	@VisibleForTesting
	public static @Nullable AttachmentType<SuitLook> attachment() {
		return look;
	}
}
