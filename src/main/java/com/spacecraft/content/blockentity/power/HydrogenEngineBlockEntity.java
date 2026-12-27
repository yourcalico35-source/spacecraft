package com.spacecraft.content.blockentity.power;

import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.conveyor.ConveyorNetwork;
import com.spacecraft.grid.gas.GasType;
import com.spacecraft.grid.power.PowerProducer;
import com.spacecraft.registry.ModBlockEntities;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;

/**
 * Moteur à hydrogène ({@link BlockDefinitions#HYDROGEN_ENGINE}) : producteur à carburant, sollicité après le solaire.
 * Il brûle l'H2 de son tampon en proportion de la puissance prélevée ({@code puissance / max × débit}) ; sa sortie
 * disponible est bornée par ce que contient le tampon, si bien qu'il ne crée jamais d'énergie sans gaz. Le tampon se
 * remplit depuis le réseau de convoyeurs à chaque tick, au plus au débit de remplissage. Marche/arrêt sauvegardé.
 *
 * <p>Ordre d'un tick : résolution du réseau électrique (sortie du tampon courant, puis combustion), puis tick de la
 * block entity (remplissage du tampon).
 */
public class HydrogenEngineBlockEntity extends SEBlockEntity implements PowerProducer {
	private static final String BUFFER_KEY = "hydrogen";

	private double buffer;
	private double lastOutput;

	public HydrogenEngineBlockEntity(BlockPos pos, BlockState state) {
		super(ModBlockEntities.HYDROGEN_ENGINE, pos, state);
	}

	private static BlockDefinitions.HydrogenEngineDefinition definition() {
		return BlockDefinitions.HYDROGEN_ENGINE;
	}

	/** Éteint ou sous son seuil critique (P4) : il ne puise rien. */
	@Override
	public void serverTick(GridContext context) {
		if (!isWorking()) {
			return;
		}
		double space = definition().bufferLitres() - buffer;
		ConveyorNetwork network = context.grid().conveyorNetwork(gridPos());
		if (space > 1.0E-9 && network != null) {
			double taken = network.gasFor(this).extract(GasType.HYDROGEN, Math.min(space, definition().fillPerTick()));
			if (taken > 0.0) {
				buffer += taken;
				setChanged();
			}
		}
	}

	@Override
	public PowerSource source() {
		return PowerSource.FUEL;
	}

	/** Sortie maximale, bornée par l'hydrogène du tampon (un tick de combustion) ; nulle sous le seuil critique (P4). */
	@Override
	public double availableOutput() {
		if (!isWorking() || buffer <= 0.0) {
			return 0.0;
		}
		BlockDefinitions.HydrogenEngineDefinition definition = definition();
		return definition.maxOutputMW() * Math.min(1.0, buffer / definition.hydrogenPerTick());
	}

	@Override
	public void onOutput(double outputMW) {
		BlockDefinitions.HydrogenEngineDefinition definition = definition();
		lastOutput = Math.max(0.0, outputMW);
		double burnt = lastOutput / definition.maxOutputMW() * definition.hydrogenPerTick();
		if (burnt > 0.0) {
			buffer = Math.max(0.0, buffer - burnt);
			// Résolution du réseau, peut-être dans un chunk qui ne simule pas ses blocs : sans ticket (revue du lot 6B, BL-1).
			markChangedWithoutTicket();
		}
	}

	/** Hydrogène du tampon (L). */
	public double buffer() {
		return buffer;
	}

	/** Puissance prélevée à la dernière résolution (MW). */
	public double lastOutput() {
		return lastOutput;
	}

	@Override
	protected void loadAdditional(ValueInput input) {
		super.loadAdditional(input);
		buffer = Mth.clamp(input.getDoubleOr(BUFFER_KEY, 0.0), 0.0, definition().bufferLitres());
	}

	/** {@code enabled} est écrit et relu par {@code SEBlockEntity} (même clé qu'avant le lot S). */
	@Override
	protected void saveAdditional(ValueOutput output) {
		super.saveAdditional(output);
		output.putDouble(BUFFER_KEY, buffer);
	}
}
