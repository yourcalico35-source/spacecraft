package com.spacecraft.network;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.network.CompatibilityFingerprint.BlockEntry;
import com.spacecraft.network.CompatibilityFingerprint.StateProperty;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.SharedConstants;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Description d'un bloc pour l'empreinte de compatibilité ({@link LocalVersion#describe}) : l'ordre des propriétés et de leurs
 * valeurs est bien celui qui numérote les états du bloc (produit cartésien, dernière propriété la plus rapide), donc celui des
 * identifiants d'états. Vérifié sur des blocs vanilla à plusieurs propriétés (ceux du mod ne sont pas enregistrés en JUnit).
 */
class LocalVersionTest {
	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	@Test
	void describedOrderIsTheStateIdOrder() {
		for (Block block : List.of(Blocks.OAK_STAIRS, Blocks.REDSTONE_WIRE, Blocks.CHEST, Blocks.NOTE_BLOCK, Blocks.STONE)) {
			BlockEntry entry = LocalVersion.describe(BuiltInRegistries.BLOCK.getKey(block), block);
			assertEquals(BuiltInRegistries.BLOCK.getKey(block).toString(), entry.id());
			List<List<String>> expected = cartesian(entry.properties());
			List<List<String>> actual = new ArrayList<>();
			List<Property<?>> properties = new ArrayList<>(block.getStateDefinition().getProperties());
			for (BlockState state : block.getStateDefinition().getPossibleStates()) {
				List<String> values = new ArrayList<>();
				for (Property<?> property : properties) {
					values.add(valueName(state, property));
				}
				actual.add(values);
			}
			assertEquals(expected, actual, "ordre des états de " + entry.id());
			// Les identifiants d'états du bloc se suivent dans cet ordre.
			List<BlockState> states = block.getStateDefinition().getPossibleStates();
			for (int i = 1; i < states.size(); i++) {
				assertEquals(Block.getId(states.get(i - 1)) + 1, Block.getId(states.get(i)), entry.id() + " : identifiants contigus");
			}
		}
	}

	@Test
	void descriptionIsStable() {
		assertEquals(LocalVersion.describe(BuiltInRegistries.BLOCK.getKey(Blocks.OAK_STAIRS), Blocks.OAK_STAIRS),
			LocalVersion.describe(BuiltInRegistries.BLOCK.getKey(Blocks.OAK_STAIRS), Blocks.OAK_STAIRS));
		BlockEntry stairs = LocalVersion.describe(BuiltInRegistries.BLOCK.getKey(Blocks.OAK_STAIRS), Blocks.OAK_STAIRS);
		assertTrue(stairs.properties().stream().anyMatch(p -> p.name().equals("facing") && p.values().size() == 4), stairs.toString());
	}

	/** États attendus : produit cartésien des valeurs, la dernière propriété variant le plus vite. */
	private static List<List<String>> cartesian(List<StateProperty> properties) {
		List<List<String>> result = new ArrayList<>();
		result.add(List.of());
		for (StateProperty property : properties) {
			List<List<String>> next = new ArrayList<>();
			for (List<String> prefix : result) {
				for (String value : property.values()) {
					List<String> extended = new ArrayList<>(prefix);
					extended.add(value);
					next.add(extended);
				}
			}
			result = next;
		}
		return result;
	}

	private static <T extends Comparable<T>> String valueName(BlockState state, Property<T> property) {
		return property.getName(state.getValue(property));
	}
}
