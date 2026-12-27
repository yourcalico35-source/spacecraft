package com.spacecraft.registry;

import com.spacecraft.SpaceCraft;
import com.spacecraft.content.block.ship.ThrusterType;
import com.spacecraft.ship.thrust.sound.ThrusterSoundIds;
import java.util.Objects;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.sounds.SoundEvent;
import org.jspecify.annotations.Nullable;

/**
 * Événements sonores du mod (THRUSTER_SOUNDS_DESIGN §4.1) : les {@value ThrusterSoundIds#EVENTS} sons des propulseurs, boucles,
 * allumages et coupures, chacun en variante normale et étouffée ({@code _vacuum}, transmise par la coque). Noms dans
 * {@link ThrusterSoundIds} ; {@code sounds.json} généré par {@code ModSoundsProvider} ; joués côté client par le mixeur des
 * propulseurs. Dans {@code main}, car le registre des sons est synchronisé entre serveur et client ({@code /playsound}).
 * Portée variable : le mixeur joue sans atténuation OpenAL et applique sa propre loi de distance. S'y ajoutent les sons de casque
 * des tenues, puis les sons des blocs, des outils, des armes et des écrans ({@link SESound}).
 */
public final class ModSounds {
	private static final @Nullable SoundEvent[] THRUSTERS = new SoundEvent[ThrusterSoundIds.SLOTS];

	static {
		for (ThrusterSoundIds.Entry entry : ThrusterSoundIds.ALL) {
			THRUSTERS[entry.slot()] = register(entry.event());
		}
	}

	/** Visière d'une tenue qui se relève ou se rabat (docs/SUIT_LOOK_DESIGN.md) : souffle d'air de Minecraft, joué par le client. */
	public static final SoundEvent VISOR_OPEN = register("suit.visor_open");
	public static final SoundEvent VISOR_CLOSE = register("suit.visor_close");

	/**
	 * Casque repliable des tenues qui se replie ou se forme : cliquetis de trappe de Minecraft, joué par le client seul, donc hors du
	 * registre synchronisé.
	 */
	public static final SoundEvent HELMET_FOLD = SoundEvent.createVariableRangeEvent(SpaceCraft.id("suit.helmet_fold"));
	public static final SoundEvent HELMET_UNFOLD = SoundEvent.createVariableRangeEvent(SpaceCraft.id("suit.helmet_unfold"));

	static {
		for (SESound sound : SESound.values()) {
			Registry.register(BuiltInRegistries.SOUND_EVENT, sound.event().location(), sound.event());
		}
	}

	private ModSounds() {
	}

	private static SoundEvent register(String name) {
		Identifier id = SpaceCraft.id(name);
		return Registry.register(BuiltInRegistries.SOUND_EVENT, id, SoundEvent.createVariableRangeEvent(id));
	}

	/** Boucle de la famille (toutes en ont une), normale ou étouffée. */
	public static SoundEvent loop(ThrusterType type, boolean vacuum) {
		return Objects.requireNonNull(thruster(type, ThrusterSoundIds.Kind.LOOP, vacuum), "boucle du propulseur");
	}

	/** Allumage de la famille, ou null si elle n'en a pas (atmosphérique, ionique). */
	public static @Nullable SoundEvent start(ThrusterType type, boolean vacuum) {
		return thruster(type, ThrusterSoundIds.Kind.START, vacuum);
	}

	/** Coupure de la famille, ou null si elle n'en a pas (atmosphérique). */
	public static @Nullable SoundEvent stop(ThrusterType type, boolean vacuum) {
		return thruster(type, ThrusterSoundIds.Kind.STOP, vacuum);
	}

	/** Événement de (famille, sorte, variante), ou null si la famille n'a pas ce son. */
	public static @Nullable SoundEvent thruster(ThrusterType type, ThrusterSoundIds.Kind kind, boolean vacuum) {
		return THRUSTERS[ThrusterSoundIds.slot(type, kind, vacuum)];
	}

	/** Événement enregistré d'une entrée de {@link ThrusterSoundIds#ALL}. */
	public static SoundEvent thruster(ThrusterSoundIds.Entry entry) {
		return Objects.requireNonNull(THRUSTERS[entry.slot()], entry.event());
	}

	/** Force le chargement de la classe, donc l'enregistrement des événements. */
	public static void initialize() {
	}
}
