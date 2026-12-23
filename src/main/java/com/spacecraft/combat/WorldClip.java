package com.spacecraft.combat;

import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.jspecify.annotations.Nullable;

/**
 * Traversée des blocs du monde par un projectile (P9_DESIGN §8.3), <b>sans jamais charger de chunk</b> : chaque case du
 * segment (ordre de parcours de {@code BlockGetter#traverseBlocks}) est lue dans un chunk déjà chargé
 * ({@code getChunkNow}) ; un chunk absent arrête la traversée ({@link Result#unloaded}) et le projectile est retiré. Formes de
 * collision (l'herbe haute, les fleurs et les liquides laissent passer), sans voisins.
 */
public final class WorldClip {
	/** Bloc touché (null : rien) ; {@code unloaded} : un chunk non chargé barre le segment avant tout impact. */
	public record Result(@Nullable BlockHitResult hit, @Nullable BlockState state, boolean unloaded) {
		static final Result MISS = new Result(null, null, false);
		static final Result UNLOADED = new Result(null, null, true);
	}

	private WorldClip() {
	}

	public static Result clip(ServerLevel level, Vec3 from, Vec3 to) {
		Context context = new Context(level, from, to);
		return BlockGetter.traverseBlocks(from, to, context, WorldClip::visit, ctx -> Result.MISS);
	}

	private static @Nullable Result visit(Context context, BlockPos pos) {
		int y = pos.getY();
		if (y < context.level.getMinY() || y > context.level.getMaxY()) {
			return null;
		}
		LevelChunk chunk = context.chunk(SectionPos.blockToSectionCoord(pos.getX()), SectionPos.blockToSectionCoord(pos.getZ()));
		if (chunk == null) {
			return Result.UNLOADED;
		}
		BlockState state = chunk.getBlockState(pos);
		if (state.isAir()) {
			return null;
		}
		VoxelShape shape = state.getCollisionShape(EmptyBlockGetter.INSTANCE, pos);
		if (shape.isEmpty()) {
			return null;
		}
		BlockHitResult hit = shape.clip(context.from, context.to, pos);
		return hit == null ? null : new Result(hit, state, false);
	}

	/** Contexte de parcours : niveau, segment, dernier chunk lu (les cases voisines sont presque toujours dans le même). */
	private static final class Context {
		final ServerLevel level;
		final Vec3 from;
		final Vec3 to;
		int chunkX = Integer.MIN_VALUE;
		int chunkZ = Integer.MIN_VALUE;
		@Nullable LevelChunk chunk;

		Context(ServerLevel level, Vec3 from, Vec3 to) {
			this.level = level;
			this.from = from;
			this.to = to;
		}

		@Nullable LevelChunk chunk(int x, int z) {
			if (x != chunkX || z != chunkZ) {
				chunkX = x;
				chunkZ = z;
				chunk = level.getChunkSource().getChunkNow(x, z);
			}
			return chunk;
		}
	}
}
