package com.spacecraft.blueprint;

import com.spacecraft.command.BlueprintCommands;
import com.spacecraft.logic.PropertyDef;
import com.spacecraft.logic.PropertyRegistry;
import com.spacecraft.registry.ModBlockEntities;
import java.util.List;

/**
 * Projecteur de plans (P9, lot 5) : bibliothèque, dépôt des plans reçus des clients, copies protégées de l'hôtel des ventes
 * (§9.9), index des projections, synchronisation des clients, couches montrées, propriétés du projecteur pour la logique ({@code remaining} :
 * blocs restants, {@code conflicts} : cases occupées par un autre bloc, {@code complete} : plan achevé ; marche/arrêt communs) et
 * commandes. Appelé une fois par {@code SpaceCraft#onInitialize}, après le socle logique.
 */
public final class BlueprintBootstrap {
	private BlueprintBootstrap() {
	}

	public static void initialize() {
		BlueprintLibrary.initialize();
		UploadedBlueprints.initialize();
		ProtectedBlueprints.initialize();
		BlueprintPreviewService.initialize();
		BlueprintTransfer.initialize();
		ProjectorIndex.initialize();
		ProjectionSync.initialize();
		ProjectionLayersService.initialize();
		PropertyRegistry.register(ModBlockEntities.PROJECTOR, List.of(
			PropertyDef.number("remaining", be -> be instanceof ProjectorBlockEntity projector && projector.isProjecting()
				? projector.report().remaining() : 0.0),
			PropertyDef.number("conflicts", be -> be instanceof ProjectorBlockEntity projector && projector.isProjecting()
				? projector.report().conflicts() + projector.report().unrotatable() : 0.0),
			PropertyDef.bool("complete", be -> be instanceof ProjectorBlockEntity projector && projector.isProjecting()
				&& projector.report().total() > 0 && projector.report().complete())));
		BlueprintCommands.initialize();
	}
}
