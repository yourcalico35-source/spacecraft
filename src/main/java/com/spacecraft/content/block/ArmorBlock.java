package com.spacecraft.content.block;

import com.mojang.serialization.MapCodec;

/** Bloc d'armure (légère ou lourde) : bloc plein constructible, sans logique (P4). */
public class ArmorBlock extends SEBlock {
	public static final MapCodec<ArmorBlock> CODEC = simpleCodec(ArmorBlock::new);

	public ArmorBlock(Properties properties) {
		super(properties);
	}

	@Override
	protected MapCodec<? extends ArmorBlock> codec() {
		return CODEC;
	}
}
