package com.spacecraft.client.datagen;

import com.spacecraft.SpaceCraft;
import com.spacecraft.registry.ModSounds;
import com.spacecraft.registry.SESound;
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
 * contraintes, et ceux de {@link SESound} : toutes leurs variantes, avec le volume et la hauteur qui annulent ceux que Minecraft
 * impose (docs/BLOCK_SOUNDS_DESIGN.md §7).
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
		helmet(exporter, ModSounds.HELMET_FOLD, "subtitles.spacecraft.suit.helmet_fold", "open", 1.9F);
		helmet(exporter, ModSounds.HELMET_UNFOLD, "subtitles.spacecraft.suit.helmet_unfold", "close", 1.6F);
		for (SESound sound : SESound.values()) {
			SoundTypeBuilder builder = SoundTypeBuilder.of();
			if (sound.subtitle() != null) {
				builder.subtitle(sound.subtitle());
			}
			for (String file : sound.files()) {
				builder.sound(SoundTypeBuilder.RegistrationBuilder.ofFile(SpaceCraft.id(file)).stream(false).preload(sound.preload())
					.volume(sound.jsonVolume()).pitch(sound.jsonPitch()).attenuationDistance(sound.range()));
			}
			exporter.add(sound.event(), builder);
		}
	}

	/** Casque repliable : une trappe de fer de Minecraft, aiguë et discrète, parmi ses quatre enregistrements. */
	private static void helmet(SoundExporter exporter, SoundEvent event, String subtitle, String side, float pitch) {
		SoundTypeBuilder sounds = SoundTypeBuilder.of().subtitle(subtitle);
		for (int i = 1; i <= 4; i++) {
			sounds.sound(SoundTypeBuilder.RegistrationBuilder.ofFile(Identifier.withDefaultNamespace("block/iron_trapdoor/" + side + i)).volume(0.45F).pitch(pitch));
		}
		exporter.add(event, sounds);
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
