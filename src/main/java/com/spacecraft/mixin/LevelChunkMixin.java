package com.spacecraft.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.spacecraft.combat.VanillaBlockDamage;
import com.spacecraft.combat.WorldVanillaWearStore;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.grid.construction.ChunkConstructionStore;
import com.spacecraft.grid.conveyor.ConveyorConnectable;
import com.spacecraft.grid.staticgrid.StaticGridManager;
import com.spacecraft.paint.WorldPaintStore;
import com.spacecraft.pressure.PressureService;
import com.spacecraft.registry.ModAttachments;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;

/**
 * M11 — grilles statiques : aucun événement Fabric ne signale les changements de blocs. On enveloppe
 * l'écriture dans la section de {@code LevelChunk#setBlockState}, seul endroit où l'ancien état est
 * connu à coup sûr : la méthode renvoie {@code null} quand le bloc a été re-remplacé pendant ses
 * effets de bord, ce qui ferait manquer le retrait d'un membre si l'on se fiait à sa valeur de retour.
 *
 * <p>Garde bon marché (règle R6), du moins au plus coûteux : changement de bloc effectif, niveau
 * serveur, gestionnaire de grilles existant pour ce niveau, puis seulement le tag
 * {@code spacecraft:grid_member} de l'ancien ou du nouvel état.
 *
 * <p>Le même point sert aux vaisseaux (P2b) : tout changement d'un bloc qui touche sa forme de collision (autre bloc, ou état
 * de forme différente : trappe) réveille les vaisseaux endormis ou garés à son contact ({@link ShipManager#onWorldBlockChanged},
 * qui ne fait rien sans vaisseau chargé) ; un état visible à forme égale (jauge de batterie, {@link ShipEntity#changesCollisions})
 * ne réveille personne.
 *
 * <p>Construction (P4), deux branches de plus, après les mêmes gardes (écriture effective, niveau serveur) :
 * <ul>
 *   <li>l'ancien état porte {@code build_stage} et le bloc change : l'entrée de construction de cette position est
 *       retirée de ce chunk (elle suivrait sinon un autre bloc : duplication) ;</li>
 *   <li>un convoyeur devient fonctionnel ou cesse de l'être sans changer de bloc : sa grille est prévenue (un tube en
 *       squelette coupe le réseau, complet il le rétablit).</li>
 * </ul>
 *
 * <p>Pressurisation (P7), un appel de plus sous les mêmes gardes : {@link PressureService#onWorldBlockChanged}, qui ne fait
 * rien sans pièce dans ce niveau (une recherche dans une table), puis compare les profils d'étanchéité de l'ancien et du
 * nouvel état avant de marquer les pièces de la case et de ses voisines.
 *
 * <p>Usure des blocs vanilla (chantier vanilla-armor), sous les mêmes gardes et seulement quand le type de bloc change : si le chunk
 * porte l'attachement {@code spacecraft:vanilla_wear} (une recherche dans la table de ses attachements, sans rien charger), l'usure
 * de la case est retirée et sa fissure effacée ({@link VanillaBlockDamage#onWorldWearPurged}). Un autre état du même bloc (porte
 * ouverte) garde son usure ; un piston qui pousse le bloc l'efface. Peinture ({@link WorldPaintStore}) : même règle, même coût.
 */
@Mixin(LevelChunk.class)
abstract class LevelChunkMixin {
	@Shadow
	public abstract Level getLevel();

	@WrapOperation(method = "setBlockState", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/world/level/chunk/LevelChunkSection;setBlockState(IIILnet/minecraft/world/level/block/state/BlockState;)Lnet/minecraft/world/level/block/state/BlockState;"))
	private BlockState spacecraft$onSectionWrite(LevelChunkSection section, int x, int y, int z, BlockState state, Operation<BlockState> original,
		@Local(argsOnly = true) BlockPos pos) {
		BlockState previous = original.call(section, x, y, z, state);
		if (previous != state && getLevel() instanceof ServerLevel serverLevel) {
			if (previous.getBlock() != state.getBlock()) {
				StaticGridManager.onBlockChanged(serverLevel, pos, previous, state);
				if (previous.hasProperty(BuildStage.PROPERTY)) {
					ChunkConstructionStore.purge((LevelChunk) (Object) this, pos);
				}
				LevelChunk chunk = (LevelChunk) (Object) this;
				if (chunk.hasAttached(ModAttachments.CHUNK_VANILLA_WEAR) && WorldVanillaWearStore.purge(chunk, pos)) {
					VanillaBlockDamage.onWorldWearPurged(serverLevel, pos);
				}
				if (chunk.hasAttached(ModAttachments.CHUNK_PAINT)) {
					WorldPaintStore.purge(serverLevel, chunk, pos);
				}
			} else if (state.getBlock() instanceof ConveyorConnectable && BuildStage.isOperational(previous) != BuildStage.isOperational(state)) {
				StaticGridManager.onBlockChanged(serverLevel, pos, previous, state);
			}
			// Un changement d'état seul (trappe ouverte) change aussi la forme de collision sous un vaisseau ; un état qui garde le
			// bloc et sa forme (jauge d'une batterie) ne réveille personne.
			if (ShipEntity.changesCollisions(pos, previous, state)) {
				ShipManager.onWorldBlockChanged(serverLevel, pos);
			}
			// Une porte qui s'ouvre, un bloc posé ou retiré : les pièces voisines seront refaites (P7).
			PressureService.onWorldBlockChanged(serverLevel, pos, previous, state);
		}
		return previous;
	}
}
