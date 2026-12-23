package com.spacecraft.mixin;

import net.minecraft.commands.CommandSource;
import net.minecraft.commands.CommandSourceStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * Accesseur (lecture seule, sans changement de comportement) de l'émetteur d'une commande : le {@link CommandSource} qui reçoit
 * ses réponses (le joueur qui l'a tapée, la console, un bloc de commande, RCON, une fonction). Vanilla ne l'expose pas ;
 * {@code /execute as} change l'entité de la source sans le changer. L'impression d'un plan ({@code BlueprintPrintCommand},
 * P9_DESIGN §9.10) s'en sert pour n'obéir qu'au joueur qui a tapé la commande.
 */
@Mixin(CommandSourceStack.class)
public interface CommandSourceStackAccessor {
	@Accessor("source")
	CommandSource spacecraft$source();
}
