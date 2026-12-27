package com.spacecraft.test;

import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.spacecraft.ship.storage.ShipBlockStorage;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Vaisseaux de test, simples ou écrits en clair ({@code data/spacecraft-test/ship/<nom>.txt}) : une ligne par état de bloc, suivi des cases
 * {@code x,y,z} qui le portent ; {@code #} commence un commentaire.
 */
public final class TestShips {
	/** Navette d'un joueur, penchée ou non dans l'espace : porte coulissante d'un bloc, ouverte, dans sa paroi extérieure {@code z = 6}. */
	public static final String SHUTTLE = "shuttle";

	private TestShips() {
	}

	/** Pièce vide de 9 × 6 × 6, parois d'un bloc, ouverte de {@code from} à {@code to} compris. */
	public static ShipBlockStorage room(BlockPos from, BlockPos to) {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, BlockPos.ZERO, new BlockPos(8, 5, 5), TopologyTests.armor());
		TopologyTests.box(storage, new BlockPos(1, 1, 1), new BlockPos(7, 4, 4), Blocks.AIR.defaultBlockState());
		TopologyTests.box(storage, from, to, Blocks.AIR.defaultBlockState());
		return storage;
	}

	/** Cube plein de 7 blocs, avec en son milieu un creux fermé de 3 × 3, haut d'un seul bloc. */
	public static ShipBlockStorage hollow() {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, BlockPos.ZERO, new BlockPos(6, 6, 6), TopologyTests.armor());
		TopologyTests.box(storage, new BlockPos(2, 3, 2), new BlockPos(4, 3, 4), Blocks.AIR.defaultBlockState());
		return storage;
	}

	public static ShipBlockStorage load(String name) {
		ShipBlockStorage storage = new ShipBlockStorage();
		String path = "/data/spacecraft-test/ship/" + name + ".txt";
		try (BufferedReader reader = new BufferedReader(new InputStreamReader(TestShips.class.getResourceAsStream(path), StandardCharsets.UTF_8))) {
			for (String line = reader.readLine(); line != null; line = reader.readLine()) {
				if (line.isBlank() || line.startsWith("#")) {
					continue;
				}
				String[] parts = line.split(" ");
				BlockState state = BlockStateParser.parseForBlock(BuiltInRegistries.BLOCK, parts[0], false).blockState();
				for (int i = 1; i < parts.length; i++) {
					String[] at = parts[i].split(",");
					storage.setBlockState(new BlockPos(Integer.parseInt(at[0]), Integer.parseInt(at[1]), Integer.parseInt(at[2])), state);
				}
			}
		} catch (IOException e) {
			throw new UncheckedIOException(path, e);
		} catch (CommandSyntaxException e) {
			throw new IllegalStateException(path + " : " + e.getMessage(), e);
		}
		return storage;
	}
}
