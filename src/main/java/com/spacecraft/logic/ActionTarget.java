package com.spacecraft.logic;

import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import io.netty.buffer.ByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.util.StringRepresentable;

/**
 * Cible d'une action (D7, P9_DESIGN §4.2) : un bloc par son identifiant stable ({@code block_id}), un groupe de blocs par
 * son nom, ou la grille de la source elle-même. Toujours résolue côté serveur, dans la construction de la source, à
 * chaque exécution : aucune position n'est mémorisée, la référence survit donc aux scissions, fusions, assemblages et
 * transits.
 */
public sealed interface ActionTarget permits ActionTarget.BlockRef, ActionTarget.GroupRef, ActionTarget.GridRef {
	Type type();

	enum Type implements StringRepresentable {
		BLOCK("block"),
		GROUP("group"),
		GRID("grid");

		public static final Codec<Type> CODEC = StringRepresentable.fromEnum(Type::values);
		private final String name;

		Type(String name) {
			this.name = name;
		}

		@Override
		public String getSerializedName() {
			return name;
		}
	}

	/** Bloc désigné par son identifiant stable (non nul). */
	record BlockRef(long blockId) implements ActionTarget {
		@Override
		public Type type() {
			return Type.BLOCK;
		}
	}

	/** Blocs d'un groupe (nom filtré comme à l'ajout d'un groupe). */
	record GroupRef(String name) implements ActionTarget {
		public GroupRef {
			name = CommonFields.sanitizeGroup(name);
		}

		@Override
		public Type type() {
			return Type.GROUP;
		}
	}

	/** La grille de la source (actions de grille : amortisseurs, verrouillage). */
	record GridRef() implements ActionTarget {
		public static final GridRef INSTANCE = new GridRef();

		@Override
		public Type type() {
			return Type.GRID;
		}
	}

	/** NBT : {@code {type: "block", id: 123}}, {@code {type: "group", name: "Portes"}}, {@code {type: "grid"}}. */
	Codec<ActionTarget> CODEC = Type.CODEC.dispatch("type", ActionTarget::type, type -> switch (type) {
		case BLOCK -> Codec.LONG.fieldOf("id").xmap(BlockRef::new, BlockRef::blockId);
		case GROUP -> Codec.STRING.fieldOf("name").xmap(GroupRef::new, GroupRef::name);
		case GRID -> MapCodec.unit(GridRef.INSTANCE);
	});

	StreamCodec<ByteBuf, ActionTarget> STREAM_CODEC = StreamCodec.of(ActionTarget::write, ActionTarget::read);

	private static void write(ByteBuf buf, ActionTarget target) {
		buf.writeByte(target.type().ordinal());
		switch (target) {
			case BlockRef block -> buf.writeLong(block.blockId());
			case GroupRef group -> ByteBufCodecs.stringUtf8(CommonFields.GROUP_NAME_MAX * 2).encode(buf, group.name());
			case GridRef grid -> {
			}
		}
	}

	private static ActionTarget read(ByteBuf buf) {
		int type = buf.readUnsignedByte();
		return switch (type) {
			case 0 -> new BlockRef(buf.readLong());
			case 1 -> new GroupRef(ByteBufCodecs.stringUtf8(CommonFields.GROUP_NAME_MAX * 2).decode(buf));
			case 2 -> GridRef.INSTANCE;
			default -> throw new IllegalArgumentException("type de cible d'action inconnu : " + type);
		};
	}
}
