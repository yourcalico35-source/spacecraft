package com.spacecraft.logic;

import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import com.spacecraft.gps.GpsNames;
import io.netty.buffer.ByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.util.StringRepresentable;

/**
 * Argument d'une action (P9_DESIGN §4.3) : aucun, booléen, nombre fini ou texte court ({@value #MAX_TEXT} points de code
 * au plus, filtré comme les noms). La conformité au type déclaré par l'action ({@link ArgType#accepts}) est vérifiée côté
 * serveur à chaque exécution.
 */
public sealed interface ActionArg permits ActionArg.None, ActionArg.Bool, ActionArg.Num, ActionArg.Text {
	int MAX_TEXT = 64;
	None NONE = new None();

	Kind kind();

	enum Kind implements StringRepresentable {
		NONE("none"),
		BOOL("bool"),
		NUMBER("number"),
		TEXT("text");

		public static final Codec<Kind> CODEC = StringRepresentable.fromEnum(Kind::values);
		private final String name;

		Kind(String name) {
			this.name = name;
		}

		@Override
		public String getSerializedName() {
			return name;
		}
	}

	record None() implements ActionArg {
		@Override
		public Kind kind() {
			return Kind.NONE;
		}
	}

	record Bool(boolean value) implements ActionArg {
		@Override
		public Kind kind() {
			return Kind.BOOL;
		}
	}

	/** Nombre fini (une valeur non finie devient 0). */
	record Num(double value) implements ActionArg {
		public Num {
			if (!Double.isFinite(value)) {
				value = 0.0;
			}
		}

		@Override
		public Kind kind() {
			return Kind.NUMBER;
		}
	}

	/** Texte filtré et borné. */
	record Text(String value) implements ActionArg {
		public Text {
			value = GpsNames.sanitize(value, MAX_TEXT);
		}

		@Override
		public Kind kind() {
			return Kind.TEXT;
		}
	}

	/** NBT : {@code {kind: "number", value: 2.5}}. */
	Codec<ActionArg> CODEC = Kind.CODEC.dispatch("kind", ActionArg::kind, kind -> switch (kind) {
		case NONE -> MapCodec.unit(NONE);
		case BOOL -> Codec.BOOL.fieldOf("value").xmap(Bool::new, Bool::value);
		case NUMBER -> Codec.DOUBLE.fieldOf("value").xmap(Num::new, Num::value);
		case TEXT -> Codec.STRING.fieldOf("value").xmap(Text::new, Text::value);
	});

	/** Réseau : octet de type, puis la valeur. */
	StreamCodec<ByteBuf, ActionArg> STREAM_CODEC = StreamCodec.of(ActionArg::write, ActionArg::read);

	private static void write(ByteBuf buf, ActionArg arg) {
		buf.writeByte(arg.kind().ordinal());
		switch (arg) {
			case None none -> {
			}
			case Bool bool -> buf.writeBoolean(bool.value());
			case Num num -> buf.writeDouble(num.value());
			case Text text -> ByteBufCodecs.stringUtf8(MAX_TEXT * 2).encode(buf, text.value());
		}
	}

	private static ActionArg read(ByteBuf buf) {
		int kind = buf.readUnsignedByte();
		return switch (kind) {
			case 0 -> NONE;
			case 1 -> new Bool(buf.readBoolean());
			case 2 -> new Num(buf.readDouble());
			case 3 -> new Text(ByteBufCodecs.stringUtf8(MAX_TEXT * 2).decode(buf));
			default -> throw new IllegalArgumentException("type d'argument d'action inconnu : " + kind);
		};
	}
}
