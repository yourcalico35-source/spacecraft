package com.spacecraft.registry;

import com.spacecraft.SpaceCraft;
import com.spacecraft.grid.GridContext;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Sons des blocs, des outils, des armes et des écrans (docs/BLOCK_SOUNDS_DESIGN.md §7), table unique : événement
 * ({@code spacecraft:<path>}), fichiers ({@code sounds/block/<file>_1.ogg}… ou {@code <file>.ogg}), volume et hauteur auxquels le code
 * le joue, volume et hauteur écrits dans {@code sounds.json}. Lue par {@link ModSounds} (registre), {@code ModSoundsProvider}
 * ({@code sounds.json}), {@link ModSoundTypes} (matières) et les tests ; {@code tools/block_sounds_plan.py} porte les mêmes valeurs,
 * comparées par un test.
 *
 * <p>Ce que le joueur a validé est le <b>fichier à hauteur 1</b> et le produit des deux volumes. Pour les matières et les explosions,
 * Minecraft impose le volume et la hauteur du code : la hauteur de {@code sounds.json} les annule. Les outils et la gatling restent à
 * hauteur 1 : leurs fichiers se recouvrent exactement toutes les 4 ticks, une autre hauteur en changerait la durée.
 *
 * <p>Les {@link SoundEvent} sont créés ici, sans toucher au registre : une matière chargée tôt ne l'ouvre donc pas.
 */
public enum SESound {
	// Matières : volume et hauteur du code sont ceux que Minecraft tire d'un SoundType de volume ModSoundTypes.VOLUME et de hauteur 1 (pose
	// et casse : (v + 1) / 2 ; 0,8, pas : 0,15 v ; 1, frappe : (v + 1) / 8 ; 0,5, chute : v / 2 ; 0,75).
	METAL_PLACE("block.metal.place", "metal_place", 4, 1.15F, 0.8F, 0.5217F, 1.25F),
	METAL_BREAK("block.metal.break", "metal_break", 3, 1.15F, 0.8F, 0.6087F, 1.25F),
	METAL_STEP("block.metal.step", "metal_step", 5, 0.195F, 1.0F, 1.0F, 1.0F),
	METAL_HIT("block.metal.hit", "metal_hit", 4, 0.2875F, 0.5F, 0.8696F, 2.0F),
	METAL_FALL("block.metal.fall", "metal_fall", 3, 0.65F, 0.75F, 0.7692F, 1.3333F),
	HEAVY_ARMOR_PLACE("block.heavy_armor.place", "heavy_place", 4, 1.15F, 0.8F, 0.6087F, 1.25F),
	HEAVY_ARMOR_BREAK("block.heavy_armor.break", "heavy_break", 3, 1.15F, 0.8F, 0.6957F, 1.25F),
	HEAVY_ARMOR_STEP("block.heavy_armor.step", "heavy_step", 5, 0.195F, 1.0F, 1.0F, 1.0F),
	HEAVY_ARMOR_HIT("block.heavy_armor.hit", "heavy_hit", 4, 0.2875F, 0.5F, 0.8696F, 2.0F),
	HEAVY_ARMOR_FALL("block.heavy_armor.fall", "heavy_fall", 3, 0.65F, 0.75F, 0.7692F, 1.3333F),
	ARMORED_GLASS_PLACE("block.armored_glass.place", "window_place", 4, 1.15F, 0.8F, 0.5217F, 1.25F),
	ARMORED_GLASS_BREAK("block.armored_glass.break", "window_break", 3, 1.15F, 0.8F, 0.6087F, 1.25F),
	ARMORED_GLASS_STEP("block.armored_glass.step", "window_step", 5, 0.195F, 1.0F, 1.0F, 1.0F),
	ARMORED_GLASS_HIT("block.armored_glass.hit", "window_hit", 4, 0.2875F, 0.5F, 0.8696F, 2.0F),
	ARMORED_GLASS_FALL("block.armored_glass.fall", "window_fall", 3, 0.65F, 0.75F, 0.7692F, 1.3333F),

	// Portes : un seul son par groupe (DoorVoice), lancé dès l'ordre.
	SLIDING_DOOR_OPEN("door.sliding.open", "door_open", 1, 0.6F),
	SLIDING_DOOR_CLOSE("door.sliding.close", "door_close", 1, 0.6F),
	HANGAR_DOOR_OPEN("door.hangar.open", "hangar_open", 1, 0.8F),
	HANGAR_DOOR_CLOSE("door.hangar.close", "hangar_close", 1, 0.8F),
	/** Porte à caisson : départ (8 ticks), course (boucle), arrivée ; enchaînés par le client ({@code ShutterSounds}). */
	SHUTTER_START("door.shutter.start", "shutter_start", 1, 0.8F),
	SHUTTER_LOOP("door.shutter.loop", "shutter_loop", 1, 0.8F),
	SHUTTER_END("door.shutter.end", "shutter_end", 1, 0.8F),

	BUTTON_ACCEPT("button.accept", "button_accept", 1, 0.4F),
	BUTTON_DENY("button.deny", "button_deny", 1, 0.4F),
	/** Bouche d'aération : hauteur {@link #VENT_INTAKE_PITCH} quand elle aspire, {@link #VENT_OUTLET_PITCH} quand elle souffle. */
	AIR_VENT_TOGGLE("air_vent.toggle", "vent_toggle", 1, 0.6F),

	// Outils : un fichier de 0,6 s toutes les TOOL_INTERVAL ticks.
	HAND_WELDER("tool.hand_welder", "welder", 5, 0.3F),
	SHIP_WELDER("tool.ship_welder", "welder", 5, 0.35F),
	HAND_GRINDER("tool.hand_grinder", "grinder", 5, 0.3F),
	SHIP_GRINDER("tool.ship_grinder", "grinder", 5, 0.35F),
	HAND_DRILL("tool.hand_drill", "drill_contact", 5, 0.35F),
	SHIP_DRILL("tool.ship_drill", "drill_contact", 5, 0.6F),
	WELD_COMPLETE("tool.weld_complete", "weld_done", 3, 0.6F),
	PAINT("tool.paint", "paint", 3, 0.5F),

	/** Gatling : un fichier porte deux coups (10 par seconde), joué un tir sur deux ; portée 19 blocs. */
	GATLING("weapon.gatling", "gatling", 5, 1.2F),
	/** Gatling entendue de loin (128 blocs) : prête, mais <b>jouée nulle part</b> (portée longue non décidée). */
	GATLING_FAR("weapon.gatling_far", "gatling_far", 5, 8.0F),
	MISSILE_LAUNCH("weapon.missile_launch", "missile_launch", 3, 2.0F),
	BULLET_IMPACT("weapon.bullet_impact", "bullet_impact", 5, 0.6F),

	/** Son du paquet d'explosion : le client le joue au volume 4, à une hauteur tirée entre 0,56 et 0,84. */
	EXPLOSION("explosion.blast", "explosion", 3, 4.0F, 0.7F, 1.0F, 1.4286F),
	/** Réacteur : volume 8 (128 blocs) pour un petit, {@link #LARGE_REACTOR_VOLUME} pour un grand. */
	REACTOR_EXPLOSION("explosion.reactor", "reactor", 1, 8.0F),
	REACTOR_FIZZLE("explosion.reactor_fizzle", "reactor_fizzle", 1, 1.0F),
	/** Choc de vaisseau : volume 3 à 8 selon l'énergie ({@code CrashEffects}), 4 pour un choc moyen. */
	COLLISION("explosion.collision", "collision", 3, 4.0F),

	CONNECTOR_EJECT("connector.eject", "connector_eject", 4, 0.35F),
	LANDING_GEAR_BREAK("landing_gear.break", "gear_break", 1, 1.5F),
	/** Pièce percée : volume d'une brèche seule à pleine force ; {@code Blowout} le baisse avec la force et le nombre de brèches. */
	BLOWOUT("pressure.blowout", "decompression", 3, 0.7F),
	GAS_BOTTLE_FILL("gas_bottle.fill", "bottle_fill", 1, 0.6F),
	GAS_BOTTLE_EMPTY("gas_bottle.empty", "bottle_empty", 1, 0.6F),

	// Bouclier et champ de force (docs/SHIELD_FIELD_DESIGN.md) : joués par ShieldSound, qui en limite le nombre.
	SHIELD_RAISE("shield.raise", "shield_raise", 1, 0.8F),
	SHIELD_FULL("shield.full", "shield_full", 1, 0.6F),
	SHIELD_HIT("shield.hit", "shield_hit", 5, 1.4F),
	SHIELD_BREAK("shield.break", "shield_break", 2, 2.0F),
	SHIELD_DOWN("shield.down", "shield_down", 1, 1.5F),
	SHIELD_HUM("shield.hum", "shield_hum", 1, 0.4F),
	FORCE_FIELD_ON("force_field.on", "field_on", 1, 0.7F),
	FORCE_FIELD_OFF("force_field.off", "field_off", 1, 0.7F),
	FORCE_FIELD_TOUCH("force_field.touch", "field_touch", 4, 0.5F),
	FORCE_FIELD_PASS("force_field.pass", "field_pass", 3, 0.4F),
	FORCE_FIELD_SHIP("force_field.ship", "field_ship", 2, 1.4F),

	UI_CLICK("ui.click", "ui_click", 1, 0.25F);

	/** Dossier des fichiers, sous {@code assets/spacecraft/sounds/}. */
	public static final String FOLDER = "block";
	/** Préfixe des clés de sous-titre. */
	public static final String SUBTITLE_PREFIX = "subtitles.spacecraft.";
	/** Ticks entre deux sons d'un outil au travail : le pas pour lequel les fichiers sont montés. */
	public static final int TOOL_INTERVAL = 4;
	public static final float VENT_INTAKE_PITCH = 0.92F;
	public static final float VENT_OUTLET_PITCH = 1.08F;
	public static final float LARGE_REACTOR_VOLUME = 12.0F;

	private final String path;
	private final String file;
	private final int variants;
	private final float volume;
	private final float pitch;
	private final float jsonVolume;
	private final float jsonPitch;
	private final SoundEvent event;

	SESound(String path, String file, int variants, float volume) {
		this(path, file, variants, volume, 1.0F, 1.0F, 1.0F);
	}

	SESound(String path, String file, int variants, float volume, float pitch, float jsonVolume, float jsonPitch) {
		this.path = path;
		this.file = file;
		this.variants = variants;
		this.volume = volume;
		this.pitch = pitch;
		this.jsonVolume = jsonVolume;
		this.jsonPitch = jsonPitch;
		this.event = SoundEvent.createVariableRangeEvent(SpaceCraft.id(path));
	}

	/** Chemin de l'événement ({@code door.sliding.open}). */
	public String path() {
		return path;
	}

	/** Fichiers, sous {@code sounds/} et sans {@code .ogg} : Minecraft en tire un au hasard. */
	public List<String> files() {
		if (variants == 1) {
			return List.of(FOLDER + "/" + file);
		}
		List<String> files = new ArrayList<>(variants);
		for (int i = 1; i <= variants; i++) {
			files.add(FOLDER + "/" + file + "_" + i);
		}
		return List.copyOf(files);
	}

	/** Clé du sous-titre, ou null : le clic d'écran n'en a pas, comme celui de Minecraft, sinon il s'afficherait à chaque clic. */
	public @Nullable String subtitle() {
		return this == UI_CLICK ? null : SUBTITLE_PREFIX + path;
	}

	/** Volume du code ; au-delà de 1, il n'augmente plus que la portée (16 blocs × volume). */
	public float volume() {
		return volume;
	}

	public float pitch() {
		return pitch;
	}

	public float jsonVolume() {
		return jsonVolume;
	}

	public float jsonPitch() {
		return jsonPitch;
	}

	/** Portée à volume 1, en blocs : celle de Minecraft, sauf le ronron d'un générateur, qui ne remplit pas tout le vaisseau. */
	public int range() {
		return this == SHIELD_HUM ? 8 : 16;
	}

	/** Préchargé : sons enchaînés à un pas fixe, où le premier décodage s'entendrait comme un trou. */
	public boolean preload() {
		return switch (this) {
			case SHUTTER_START, SHUTTER_LOOP, SHUTTER_END, HAND_WELDER, SHIP_WELDER, HAND_GRINDER, SHIP_GRINDER, HAND_DRILL, SHIP_DRILL,
				GATLING -> true;
			default -> false;
		};
	}

	public SoundEvent event() {
		return event;
	}

	/** Événement enregistré, pour les paquets qui veulent un {@link Holder}. */
	public Holder<SoundEvent> holder() {
		return BuiltInRegistries.SOUND_EVENT.wrapAsHolder(event);
	}

	/** Joue le son au volume et à la hauteur de la table, au bloc {@code pos} de la grille (monde ou vaisseau). */
	public void play(GridContext context, BlockPos pos) {
		context.playSound(pos, event, volume, pitch);
	}

	/** Joue le son au volume et à la hauteur de la table ; {@code except} ne le reçoit pas (il l'a déjà joué chez lui). */
	public void play(Level level, @Nullable Player except, Vec3 at, SoundSource source) {
		play(level, except, at, source, volume, pitch);
	}

	public void play(Level level, @Nullable Player except, Vec3 at, SoundSource source, float volume, float pitch) {
		level.playSound(except, at.x, at.y, at.z, event, source, volume, pitch);
	}
}
