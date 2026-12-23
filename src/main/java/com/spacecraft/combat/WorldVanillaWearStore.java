package com.spacecraft.combat;

import com.spacecraft.registry.ModAttachments;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.chunk.LevelChunk;
import org.jspecify.annotations.Nullable;

/**
 * Usure des blocs vanilla du monde ({@link WorldVanillaWear}) : attachement Fabric de chunk persistant et <b>non</b> synchronisé,
 * sauvegardé dans le NBT du chunk, donc avec ses blocs, et gardé d'un redémarrage à l'autre. Lectures et écritures non chargeantes
 * ({@code getChunkNow}) : un chunk absent se lit « sans usure » et ne s'écrit pas. Le chunk est marqué modifié après chaque
 * changement ; l'attachement est retiré quand il est vide.
 *
 * <p>Réparation calculée à la lecture ({@link VanillaWear#effective}) : délai {@link WeaponSettings#blockRecoveryDelayTicks}, durée
 * {@link VanillaBlockSettings#worldRecoveryTicks()}, au temps du jeu du niveau ({@code getGameTime}). Au plus
 * {@link WeaponSettings#maxWornBlocksPerChunk} blocs par chunk.
 */
public final class WorldVanillaWearStore {
	/** Coup appliqué : fraction effective avant et après, tick du coup précédent ({@code Long.MIN_VALUE} s'il n'y en avait pas). */
	public record Hit(float before, float after, long previousHit) {
	}

	private WorldVanillaWearStore() {
	}

	/** Fraction effective de l'usure du bloc {@code pos} (0 sans usure, ou chunk non chargé). */
	public static float effective(ServerLevel level, BlockPos pos) {
		LevelChunk chunk = chunkNow(level, pos);
		WorldVanillaWear wear = chunk == null ? null : chunk.getAttached(ModAttachments.CHUNK_VANILLA_WEAR);
		return wear == null ? 0.0F : wear.effective(pos.asLong(), level.getGameTime(), delay(), VanillaBlockSettings.worldRecoveryTicks());
	}

	/**
	 * Ajoute {@code delta} (fraction de la résistance) à l'usure effective du bloc {@code pos}, bornée à 1, dernier coup maintenant.
	 * Null, sans rien écrire, si le chunk n'est pas chargé.
	 */
	public static @Nullable Hit hit(ServerLevel level, BlockPos pos, float delta) {
		LevelChunk chunk = chunkNow(level, pos);
		if (chunk == null) {
			return null;
		}
		long now = level.getGameTime();
		long recovery = VanillaBlockSettings.worldRecoveryTicks();
		WorldVanillaWear wear = chunk.getAttached(ModAttachments.CHUNK_VANILLA_WEAR);
		WorldVanillaWear.Entry previous = wear == null ? null : wear.get(pos.asLong());
		float before = previous == null ? 0.0F : VanillaWear.effective(previous.fraction(), previous.lastHit(), now, delay(), recovery);
		float after = Math.min(1.0F, before + Math.max(0.0F, delta));
		write(chunk, wear, pos, after, now, now, recovery);
		return new Hit(before, after, previous == null ? Long.MIN_VALUE : previous.lastHit());
	}

	/**
	 * Écrit l'usure {@code fraction} du bloc {@code pos} (≤ 0 : retirée), dernier coup au tick {@code lastHit} : assemblage annulé,
	 * désassemblage. Faux si le chunk n'est pas chargé (rien n'est écrit).
	 */
	public static boolean put(ServerLevel level, BlockPos pos, float fraction, long lastHit) {
		LevelChunk chunk = chunkNow(level, pos);
		if (chunk == null) {
			return false;
		}
		write(chunk, chunk.getAttached(ModAttachments.CHUNK_VANILLA_WEAR), pos, fraction, lastHit, level.getGameTime(),
			VanillaBlockSettings.worldRecoveryTicks());
		return true;
	}

	/** {@code wear} : l'attachement du chunk, déjà lu par l'appelant (null s'il n'y en a pas). */
	private static void write(LevelChunk chunk, @Nullable WorldVanillaWear wear, BlockPos pos, float fraction, long lastHit, long now,
		long recovery) {
		if (!(fraction > 0.0F)) {
			if (wear != null && wear.remove(pos.asLong())) {
				removeIfEmpty(chunk, wear);
				chunk.markUnsaved();
			}
			return;
		}
		if (wear == null) {
			wear = new WorldVanillaWear();
			chunk.setAttached(ModAttachments.CHUNK_VANILLA_WEAR, wear);
		}
		if (wear.put(pos.asLong(), fraction, lastHit, now, delay(), recovery, WeaponSettings.maxWornBlocksPerChunk)) {
			chunk.markUnsaved();
		}
	}

	/**
	 * Mixin M11 : le bloc de {@code pos} a changé de type (posé, cassé, poussé par un piston) ; son usure ne le concerne plus. Vrai si
	 * une entrée a été retirée. L'appelant teste d'abord {@code hasAttached} (chemin très fréquent).
	 */
	public static boolean purge(LevelChunk chunk, BlockPos pos) {
		WorldVanillaWear wear = chunk.getAttached(ModAttachments.CHUNK_VANILLA_WEAR);
		if (wear == null || !wear.remove(pos.asLong())) {
			return false;
		}
		removeIfEmpty(chunk, wear);
		chunk.markUnsaved();
		return true;
	}

	/**
	 * Chunk chargé, ou déchargé (avant sa sauvegarde : {@code ServerChunkEvents.CHUNK_UNLOAD} précède {@code ChunkMap.save} dans
	 * {@code ChunkMap.scheduleUnload}) : entrées entièrement réparées retirées, entrées hors du chunk retirées et dernier coup du futur
	 * ramené au présent ({@link WorldVanillaWear#sanitize}), attachement retiré s'il est vide. Revue du chantier, M4 et M5 : un chunk
	 * déchargé n'écrit plus sur le disque les blocs réparés pendant qu'il était chargé.
	 */
	public static void prune(ServerLevel level, LevelChunk chunk) {
		WorldVanillaWear wear = chunk.getAttached(ModAttachments.CHUNK_VANILLA_WEAR);
		if (wear == null) {
			return;
		}
		long now = level.getGameTime();
		boolean changed = wear.sanitize(chunk.getPos().x(), chunk.getPos().z(), now);
		changed |= wear.prune(now, delay(), VanillaBlockSettings.worldRecoveryTicks());
		if (wear.isEmpty()) {
			chunk.removeAttached(ModAttachments.CHUNK_VANILLA_WEAR);
			changed = true;
		}
		if (changed) {
			chunk.markUnsaved();
		}
	}

	/** Blocs usés gardés dans ce chunk (0 s'il n'est pas chargé). */
	public static int count(ServerLevel level, int chunkX, int chunkZ) {
		LevelChunk chunk = level.getChunkSource().getChunkNow(chunkX, chunkZ);
		WorldVanillaWear wear = chunk == null ? null : chunk.getAttached(ModAttachments.CHUNK_VANILLA_WEAR);
		return wear == null ? 0 : wear.size();
	}

	/** Tests : recule de {@code ticks} le dernier coup du bloc {@code pos} (comme si le temps avait passé) ; faux sans entrée. */
	public static boolean backdate(ServerLevel level, BlockPos pos, long ticks) {
		LevelChunk chunk = chunkNow(level, pos);
		WorldVanillaWear wear = chunk == null ? null : chunk.getAttached(ModAttachments.CHUNK_VANILLA_WEAR);
		WorldVanillaWear.Entry entry = wear == null ? null : wear.get(pos.asLong());
		if (entry == null) {
			return false;
		}
		wear.put(pos.asLong(), entry.fraction(), entry.lastHit() - ticks, level.getGameTime(), delay(), VanillaBlockSettings.worldRecoveryTicks(),
			Integer.MAX_VALUE);
		chunk.markUnsaved();
		return true;
	}

	private static void removeIfEmpty(LevelChunk chunk, WorldVanillaWear wear) {
		if (wear.isEmpty()) {
			chunk.removeAttached(ModAttachments.CHUNK_VANILLA_WEAR);
		}
	}

	private static long delay() {
		return Math.max(0, WeaponSettings.blockRecoveryDelayTicks);
	}

	private static @Nullable LevelChunk chunkNow(ServerLevel level, BlockPos pos) {
		return level.getChunkSource().getChunkNow(SectionPos.blockToSectionCoord(pos.getX()), SectionPos.blockToSectionCoord(pos.getZ()));
	}
}
