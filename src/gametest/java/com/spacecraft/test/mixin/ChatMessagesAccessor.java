package com.spacecraft.test.mixin;

import java.util.List;
import net.minecraft.client.gui.components.ChatComponent;
import net.minecraft.client.multiplayer.chat.GuiMessage;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Accesseur des tests (sans changement de comportement) : messages de la discussion, le plus récent d'abord ({@code SuitLookClientGameTest}). */
@Mixin(ChatComponent.class)
public interface ChatMessagesAccessor {
	@Accessor("allMessages")
	List<GuiMessage> spacecrafttest$messages();
}
