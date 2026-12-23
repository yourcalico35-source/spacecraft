package com.spacecraft.client.datagen;

import com.spacecraft.SpaceCraft;
import com.spacecraft.registry.ModSounds;
import com.spacecraft.ship.thrust.sound.ThrusterSoundIds;
import java.util.concurrent.CompletableFuture;
import net.fabricmc.fabric.api.client.datagen.v1.builder.SoundTypeBuilder;
import net.fabricmc.fabric.api.client.datagen.v1.provider.FabricSoundsProvider;
import net.fabricmc.fabric.api.datagen.v1.FabricPackOutput;
import net.minecraft.core.HolderLookup;
import net.minecraft.resources.Identifier;
import net.minecraft.sounds.SoundEvent;

/**
 * {@code assets/spacecraft/sounds.json} (THRUSTER_SOUNDS_DESIGN §4.1) : un fichier par événement des propulseurs, avec son
 * sous-titre (versions normales seulement, voir {@link ThrusterSoundIds}). Préchargé ({@code preload}), pour que les deux jumeaux d'une paire (normale et étouffée) démarrent dans la même
 * rafale du fil du son ; jamais en flux ({@code stream}), dont le pool ne compte que 2 à 8 canaux, partagés avec la musique, et
 * dont la boucle redécode le fichier au lieu de passer par {@code AL_LOOPING}. Volume et hauteur à 1 (valeurs par défaut,
 * omises) : le mixeur les pilote, et les jumeaux ne doivent pas diverger. Puis les deux sons de visière des tenues, qui n'ont pas ces
 * contraintes.
 */
public class ModSoundsProvider extends FabricSoundsProvider {
	public ModSoundsProvider(FabricPackOutput output, CompletableFuture<HolderLookup.Provider> registries) {
		super(output, registries);
	}

	@Override
	protected void configure(HolderLookup.Provider registryLookup, SoundExporter exporter) {
		for (ThrusterSoundIds.Entry entry : ThrusterSoundIds.ALL) {
			SoundTypeBuilder builder = SoundTypeBuilder.of();
			if (entry.subtitle() != null) {
				builder.subtitle(entry.subtitle());
			}
			exporter.add(ModSounds.thruster(entry),
				builder.sound(SoundTypeBuilder.RegistrationBuilder.ofFile(SpaceCraft.id(entry.file())).stream(false).preload(true)));
		}
		visor(exporter, ModSounds.VISOR_OPEN, "subtitles.spacecraft.suit.visor_open", 0.28F, 1.7F);
		visor(exporter, ModSounds.VISOR_CLOSE, "subtitles.spacecraft.suit.visor_close", 0.2F, 2.0F);
	}

	/** Visière d'une tenue : le souffle de Minecraft, court et discret, sans fichier à nous. */
	private static void visor(SoundExporter exporter, SoundEvent event, String subtitle, float volume, float pitch) {
		exporter.add(event, SoundTypeBuilder.of().subtitle(subtitle)
			.sound(SoundTypeBuilder.RegistrationBuilder.ofFile(Identifier.withDefaultNamespace("random/fizz")).volume(volume).pitch(pitch)));
	}

	@Override
	public String getName() {
		return "SpaceCraft Sounds";
	}
}
