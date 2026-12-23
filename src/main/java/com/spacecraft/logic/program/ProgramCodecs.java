package com.spacecraft.logic.program;

import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import com.spacecraft.script.ScriptError;
import com.spacecraft.script.ScriptLimits;
import com.spacecraft.script.ScriptValue;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import net.minecraft.util.StringRepresentable;

/**
 * Codecs NBT (et état d'écran) du bloc programmable : valeurs des variables persistantes ({@code nil}, booléen, nombre,
 * chaîne, référence de bloc), erreur d'un programme, lignes de sortie. Lecture tolérante et bornée : une valeur abîmée ou
 * hors bornes est ramenée dans les bornes (chaîne coupée, nombre non fini à 0), un nom invalide est ignoré.
 */
public final class ProgramCodecs {
	private static final Pattern NAME = Pattern.compile("[A-Za-z_][A-Za-z0-9_]{0,31}");

	private ProgramCodecs() {
	}

	private enum Kind implements StringRepresentable {
		NIL, BOOL, NUM, STR, REF;

		static final Codec<Kind> CODEC = StringRepresentable.fromEnum(Kind::values);

		@Override
		public String getSerializedName() {
			return name().toLowerCase(Locale.ROOT);
		}
	}

	private static Kind kindOf(ScriptValue value) {
		return switch (value) {
			case ScriptValue.Nil nil -> Kind.NIL;
			case ScriptValue.Bool bool -> Kind.BOOL;
			case ScriptValue.Num num -> Kind.NUM;
			case ScriptValue.Str str -> Kind.STR;
			case ScriptValue.Ref ref -> Kind.REF;
			// Jamais persistée (refusée par l'interpréteur) : écrite comme nil par sécurité.
			case ScriptValue.ListValue list -> Kind.NIL;
		};
	}

	static String clip(String value, int max) {
		return value.length() > max ? value.substring(0, max) : value;
	}

	private static final MapCodec<ScriptValue.Ref> REF = RecordCodecBuilder.mapCodec(instance -> instance.group(
		Codec.LONG.fieldOf("id").forGetter(ScriptValue.Ref::id),
		Codec.STRING.optionalFieldOf("label", "").forGetter(ScriptValue.Ref::label)
	).apply(instance, (id, label) -> new ScriptValue.Ref(id, clip(label, 64))));

	/** Valeur persistante : {@code {type: "num", value: 2.5}}, {@code {type: "ref", id: 123, label: "Cargo"}}… */
	public static final Codec<ScriptValue> VALUE = Kind.CODEC.dispatch("type", ProgramCodecs::kindOf, kind -> switch (kind) {
		case NIL -> MapCodec.unit(ScriptValue.NIL);
		case BOOL -> Codec.BOOL.fieldOf("value").xmap(value -> (ScriptValue.Bool) ScriptValue.of(value), ScriptValue.Bool::value);
		case NUM -> Codec.DOUBLE.fieldOf("value").xmap(value -> new ScriptValue.Num(Double.isFinite(value) ? value : 0.0), ScriptValue.Num::value);
		case STR -> Codec.STRING.fieldOf("value").xmap(value -> new ScriptValue.Str(clip(value, ScriptLimits.DEFAULT.maxString())),
			ScriptValue.Str::value);
		case REF -> REF;
	});

	private record Entry(String name, ScriptValue value) {
		static final Codec<Entry> CODEC = RecordCodecBuilder.create(instance -> instance.group(
			Codec.STRING.fieldOf("name").forGetter(Entry::name),
			VALUE.fieldOf("value").forGetter(Entry::value)
		).apply(instance, Entry::new));
	}

	/** Variables persistantes, dans l'ordre ; noms invalides et doublons ignorés à la lecture. */
	public static final Codec<Map<String, ScriptValue>> PERSISTED = Entry.CODEC.listOf().xmap(entries -> {
		Map<String, ScriptValue> map = new LinkedHashMap<>();
		for (Entry entry : entries) {
			if (NAME.matcher(entry.name()).matches() && map.size() < 256) {
				map.putIfAbsent(entry.name(), entry.value());
			}
		}
		return map;
	}, map -> {
		List<Entry> entries = new ArrayList<>();
		map.forEach((name, value) -> entries.add(new Entry(name, value)));
		return entries;
	});

	/** Erreur d'un programme (genre, position, clé, arguments). */
	public static final Codec<ScriptError> ERROR = RecordCodecBuilder.create(instance -> instance.group(
		Codec.STRING.fieldOf("kind").forGetter(error -> error.kind().name()),
		Codec.INT.optionalFieldOf("line", 0).forGetter(ScriptError::line),
		Codec.INT.optionalFieldOf("column", 0).forGetter(ScriptError::column),
		Codec.STRING.fieldOf("key").forGetter(ScriptError::key),
		Codec.STRING.listOf().optionalFieldOf("args", List.of()).forGetter(ScriptError::args)
	).apply(instance, (kind, line, column, key, args) -> new ScriptError(parseKind(kind), line, column, clip(key, 64), args)));

	private static ScriptError.Kind parseKind(String name) {
		for (ScriptError.Kind kind : ScriptError.Kind.values()) {
			if (kind.name().equals(name)) {
				return kind;
			}
		}
		return ScriptError.Kind.RUNTIME;
	}

	/** Lignes de sortie (20 de 256 caractères au plus). */
	public static final Codec<List<String>> OUTPUT = Codec.STRING.listOf().xmap(lines -> {
		List<String> result = new ArrayList<>();
		int from = Math.max(0, lines.size() - ScriptLimits.DEFAULT.outputLines());
		for (int i = from; i < lines.size(); i++) {
			result.add(clip(lines.get(i), ScriptLimits.DEFAULT.outputLineLength()));
		}
		return result;
	}, lines -> lines);
}
