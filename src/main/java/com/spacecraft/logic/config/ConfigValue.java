package com.spacecraft.logic.config;

import com.mojang.serialization.Codec;
import com.spacecraft.gps.GpsNames;
import io.netty.buffer.ByteBuf;
import java.util.Arrays;
import java.util.stream.IntStream;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.util.StringRepresentable;

/**
 * Valeur d'un champ de configuration de bloc (P9_DESIGN §4.4) : booléen, nombre fini, texte d'au plus
 * {@value #MAX_TEXT} points de code (filtré comme les noms), ou liste d'au plus {@value #MAX_INTS} entiers. Les bornes
 * propres au champ sont appliquées par {@link ConfigField#normalize}.
 */
public sealed interface ConfigValue permits ConfigValue.Bool, ConfigValue.Num, ConfigValue.Text, ConfigValue.Ints {
	int MAX_TEXT = 64;
	int MAX_INTS = 8;

	Kind kind();

	enum Kind implements StringRepresentable {
		BOOL("bool"),
		NUMBER("number"),
		TEXT("text"),
		INTS("ints");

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

	record Bool(boolean value) implements ConfigValue {
		@Override
		public Kind kind() {
			return Kind.BOOL;
		}
	}

	/** Nombre fini (une valeur non finie devient 0). */
	record Num(double value) implements ConfigValue {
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

	record Text(String value) implements ConfigValue {
		public Text {
			value = GpsNames.sanitize(value, MAX_TEXT);
		}

		@Override
		public Kind kind() {
			return Kind.TEXT;
		}
	}

	/** Au plus {@value #MAX_INTS} entiers (les suivants sont ignorés) ; copie défensive. */
	record Ints(int[] values) implements ConfigValue {
		public Ints {
			values = Arrays.copyOf(values, Math.min(values.length, MAX_INTS));
		}

		@Override
		public int[] values() {
			return values.clone();
		}

		@Override
		public Kind kind() {
			return Kind.INTS;
		}

		@Override
		public boolean equals(Object other) {
			return other instanceof Ints ints && Arrays.equals(values, ints.values);
		}

		@Override
		public int hashCode() {
			return Arrays.hashCode(values);
		}

		@Override
		public String toString() {
			return "Ints" + Arrays.toString(values);
		}
	}

	/** NBT : {@code {kind: "number", value: 2.5}}. */
	Codec<ConfigValue> CODEC = Kind.CODEC.dispatch("kind", ConfigValue::kind, kind -> switch (kind) {
		case BOOL -> Codec.BOOL.fieldOf("value").xmap(Bool::new, Bool::value);
		case NUMBER -> Codec.DOUBLE.fieldOf("value").xmap(Num::new, Num::value);
		case TEXT -> Codec.STRING.fieldOf("value").xmap(Text::new, Text::value);
		case INTS -> Codec.INT.listOf().fieldOf("value").xmap(
			list -> new Ints(list.stream().mapToInt(Integer::intValue).toArray()),
			ints -> IntStream.of(ints.values()).boxed().toList());
	});

	/** Réseau : octet de type puis la valeur ; listes et textes bornés à la lecture. */
	StreamCodec<ByteBuf, ConfigValue> STREAM_CODEC = StreamCodec.of(ConfigValue::write, ConfigValue::read);

	private static void write(ByteBuf buf, ConfigValue value) {
		buf.writeByte(value.kind().ordinal());
		switch (value) {
			case Bool bool -> buf.writeBoolean(bool.value());
			case Num num -> buf.writeDouble(num.value());
			case Text text -> ByteBufCodecs.stringUtf8(MAX_TEXT * 2).encode(buf, text.value());
			case Ints ints -> {
				int[] values = ints.values();
				buf.writeByte(values.length);
				for (int v : values) {
					ByteBufCodecs.VAR_INT.encode(buf, v);
				}
			}
		}
	}

	private static ConfigValue read(ByteBuf buf) {
		int kind = buf.readUnsignedByte();
		return switch (kind) {
			case 0 -> new Bool(buf.readBoolean());
			case 1 -> new Num(buf.readDouble());
			case 2 -> new Text(ByteBufCodecs.stringUtf8(MAX_TEXT * 2).decode(buf));
			case 3 -> {
				int count = buf.readUnsignedByte();
				if (count > MAX_INTS) {
					throw new IllegalArgumentException("liste de réglage trop longue : " + count);
				}
				int[] values = new int[count];
				for (int i = 0; i < count; i++) {
					values[i] = ByteBufCodecs.VAR_INT.decode(buf);
				}
				yield new Ints(values);
			}
			default -> throw new IllegalArgumentException("type de valeur de réglage inconnu : " + kind);
		};
	}
}
