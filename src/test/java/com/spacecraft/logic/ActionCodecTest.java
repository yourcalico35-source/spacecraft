package com.spacecraft.logic;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import java.util.List;
import java.util.Optional;
import net.minecraft.SharedConstants;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.entity.BlockEntityTypes;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Actions et propriétés (P9_DESIGN §4.3, étape S2) : codecs NBT et réseau des cibles, arguments, emplacements et listes
 * (lecture tolérante), types d'argument, registres d'actions et de propriétés (communes, propres, exclusion du
 * marche/arrêt), actions de grille. Les types de block entity vanilla servent de clés.
 */
class ActionCodecTest {
	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	@AfterEach
	void clearRegistries() {
		BlockActions.clearForTests();
		PropertyRegistry.clearForTests();
		GridActions.clearForTests();
	}

	private static <T> T nbtRoundTrip(com.mojang.serialization.Codec<T> codec, T value) {
		Tag tag = codec.encodeStart(NbtOps.INSTANCE, value).getOrThrow();
		return codec.parse(NbtOps.INSTANCE, tag).getOrThrow();
	}

	private static ActionList sampleList() {
		return ActionList.EMPTY
			.with(0, Optional.of(new ActionSlot(new ActionTarget.BlockRef(0x7FFF_0000_1234L), "off")))
			.with(3, Optional.of(new ActionSlot(new ActionTarget.GroupRef("Portes du hangar"), "set_velocity", new ActionArg.Num(-1.5))))
			.with(8, Optional.of(new ActionSlot(ActionTarget.GridRef.INSTANCE, "dampeners_toggle")))
			.with(5, Optional.of(new ActionSlot(new ActionTarget.BlockRef(-9L), "run", new ActionArg.Text("cycle 2"))));
	}

	@Test
	void slotsAndListsRoundTrip() {
		ActionList list = sampleList();
		assertEquals(list, nbtRoundTrip(ActionList.CODEC, list));
		ByteBuf buf = Unpooled.buffer();
		ActionList.STREAM_CODEC.encode(buf, list);
		assertEquals(list, ActionList.STREAM_CODEC.decode(buf));
		assertEquals(0, buf.readableBytes());
		assertTrue(ActionList.EMPTY.isEmpty());
		assertFalse(list.isEmpty());
		assertEquals(Optional.empty(), list.get(1));
		assertEquals(Optional.empty(), list.get(42), "index hors liste : vide");
		for (ActionArg arg : List.of(ActionArg.NONE, new ActionArg.Bool(true), new ActionArg.Num(3.25), new ActionArg.Text("abc"))) {
			assertEquals(arg, nbtRoundTrip(ActionArg.CODEC, arg));
		}
		for (ActionTarget target : List.of(new ActionTarget.BlockRef(5L), new ActionTarget.GroupRef("g"), ActionTarget.GridRef.INSTANCE)) {
			assertEquals(target, nbtRoundTrip(ActionTarget.CODEC, target));
		}
	}

	/** Un emplacement illisible (action invalide, index hors liste) est ignoré, les autres gardés. */
	@Test
	void listReadingIsLenient() {
		CompoundTag tag = (CompoundTag) ActionList.CODEC.encodeStart(NbtOps.INSTANCE, sampleList()).getOrThrow();
		ListTag slots = tag.getListOrEmpty("slots");
		CompoundTag broken = slots.getCompound(0).orElseThrow().copy();
		broken.getCompound("slot").orElseThrow().putString("action", "Pas Valide!");
		slots.add(broken);
		CompoundTag outOfRange = slots.getCompound(1).orElseThrow().copy();
		outOfRange.putInt("index", 12);
		slots.add(outOfRange);
		ActionList read = ActionList.CODEC.parse(NbtOps.INSTANCE, tag).getOrThrow();
		assertEquals(sampleList(), read, "les quatre emplacements valides gardés");
	}

	@Test
	void identifiersAndArgumentTypes() {
		assertThrows(IllegalArgumentException.class, () -> new ActionSlot(ActionTarget.GridRef.INSTANCE, "Majuscules"));
		assertThrows(IllegalArgumentException.class, () -> new ActionSlot(ActionTarget.GridRef.INSTANCE, "x".repeat(33)));
		assertEquals("Portes", new ActionTarget.GroupRef("  Portes\u0007 ").name(), "nom de groupe filtré comme à l'ajout");
		assertTrue(ArgType.number(0, 10).accepts(new ActionArg.Num(10)));
		assertFalse(ArgType.number(0, 10).accepts(new ActionArg.Num(10.01)));
		assertFalse(ArgType.number(0, 10).accepts(new ActionArg.Bool(true)), "mauvais type");
		assertTrue(ArgType.NONE.accepts(ActionArg.NONE));
		assertFalse(ArgType.NONE.accepts(new ActionArg.Num(1)));
		assertTrue(ArgType.TEXT.accepts(new ActionArg.Text("x".repeat(64))));
		assertEquals(0.0, new ActionArg.Num(Double.NaN).value());
	}

	@Test
	void registriesMergeCommonAndSpecific() {
		ActionDef on = ActionDef.of("on", ArgType.NONE, call -> true);
		ActionDef off = ActionDef.of("off", ArgType.NONE, call -> true);
		BlockActions.registerCommon(on);
		BlockActions.registerCommon(off);
		ActionDef chestOff = ActionDef.deferred("off", ArgType.BOOL, call -> false);
		ActionDef open = ActionDef.of("open", ArgType.NONE, call -> true);
		BlockActions.register(BlockEntityTypes.CHEST, List.of(chestOff, open));
		BlockActions.excludeOnOff(BlockEntityTypes.BARREL);
		BlockActions.register(BlockEntityTypes.BARREL, List.of(open));

		assertEquals(List.of("on", "off", "open"), BlockActions.of(BlockEntityTypes.CHEST).stream().map(ActionDef::id).toList());
		assertEquals(chestOff, BlockActions.find(BlockEntityTypes.CHEST, "off"), "la propre remplace la commune");
		assertEquals(on, BlockActions.find(BlockEntityTypes.FURNACE, "on"), "commune pour tout type non exclu");
		assertNull(BlockActions.find(BlockEntityTypes.FURNACE, "open"));
		assertFalse(BlockActions.hasOnOff(BlockEntityTypes.BARREL));
		assertNull(BlockActions.find(BlockEntityTypes.BARREL, "on"), "type exclu : pas d'action commune");
		assertEquals(List.of(open), BlockActions.of(BlockEntityTypes.BARREL));
		assertEquals("action.spacecraft.open", open.labelKey());
		assertTrue(chestOff.deferred());

		PropertyRegistry.registerCommon(PropertyDef.bool("enabled", be -> true));
		PropertyRegistry.register(BlockEntityTypes.CHEST, List.of(PropertyDef.number("fill", be -> 0.5)));
		assertEquals(List.of("enabled", "fill"), PropertyRegistry.of(BlockEntityTypes.CHEST).stream().map(PropertyDef::id).toList());
		assertNull(PropertyRegistry.find(BlockEntityTypes.FURNACE, "fill"));
		assertEquals("property.spacecraft.fill", PropertyRegistry.find(BlockEntityTypes.CHEST, "fill").labelKey());

		GridActions.register(ActionDef.of("dampeners_toggle", ArgType.NONE, call -> true));
		assertEquals(1, GridActions.all().size());
		assertNull(GridActions.find("lock_toggle"));
	}
}
