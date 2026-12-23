package com.spacecraft.registry;

import com.mojang.serialization.Codec;
import com.spacecraft.SpaceCraft;
import com.spacecraft.blueprint.BlueprintRef;
import com.spacecraft.content.item.ConstructionSelection;
import com.spacecraft.paint.PaintGunSettings;
import net.minecraft.core.Registry;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.codec.ByteBufCodecs;

/** Composants de données des objets du mod. */
public final class ModDataComponents {
	/**
	 * Énergie stockée (MWh) portée par un objet de batterie : recopiée depuis la block entity par la copie avec données
	 * (sélection créative ; avant P4, par la table de butin) et rendue à la block entity quand on pose le bloc. Absente sur
	 * une batterie vide, pour que les batteries vides s'empilent avec les neuves.
	 */
	public static final DataComponentType<Double> STORED_ENERGY = Registry.register(BuiltInRegistries.DATA_COMPONENT_TYPE,
		SpaceCraft.id("stored_energy"), DataComponentType.<Double>builder()
			.persistent(Codec.doubleRange(0.0, Double.MAX_VALUE))
			.networkSynchronized(ByteBufCodecs.DOUBLE)
			.build());

	/** Sélection d'un outil de construction : bloc à poser et orientation imposée (P4). */
	public static final DataComponentType<ConstructionSelection> CONSTRUCTION_SELECTION = Registry.register(BuiltInRegistries.DATA_COMPONENT_TYPE,
		SpaceCraft.id("construction_selection"), DataComponentType.<ConstructionSelection>builder()
			.persistent(ConstructionSelection.CODEC)
			.networkSynchronized(ConstructionSelection.STREAM_CODEC)
			.build());

	/** Gaz contenu par une bouteille d'oxygène ou d'hydrogène (L) ; 0 par défaut (bouteille vide). */
	public static final DataComponentType<Float> GAS_LITRES = Registry.register(BuiltInRegistries.DATA_COMPONENT_TYPE,
		SpaceCraft.id("gas_litres"), DataComponentType.<Float>builder()
			.persistent(Codec.floatRange(0.0F, Float.MAX_VALUE))
			.networkSynchronized(ByteBufCodecs.FLOAT)
			.build());

	/** Plan écrit (P9, lot 5) : référence au plan de la bibliothèque du serveur, nom et nombre de blocs (jamais les blocs). */
	public static final DataComponentType<BlueprintRef> BLUEPRINT = Registry.register(BuiltInRegistries.DATA_COMPONENT_TYPE,
		SpaceCraft.id("blueprint"), DataComponentType.<BlueprintRef>builder()
			.persistent(BlueprintRef.CODEC)
			.networkSynchronized(BlueprintRef.STREAM_CODEC)
			.build());

	/** Réglage d'un pistolet à peinture : couleurs, finition, gomme (docs/PAINT_DESIGN.md). Absent : réglage d'un pistolet neuf. */
	public static final DataComponentType<PaintGunSettings> PAINT_GUN = Registry.register(BuiltInRegistries.DATA_COMPONENT_TYPE,
		SpaceCraft.id("paint_gun"), DataComponentType.<PaintGunSettings>builder()
			.persistent(PaintGunSettings.CODEC)
			.networkSynchronized(PaintGunSettings.STREAM_CODEC)
			.build());

	private ModDataComponents() {
	}

	/** Force le chargement de la classe, donc l'enregistrement de ses champs statiques. */
	public static void initialize() {
	}
}
