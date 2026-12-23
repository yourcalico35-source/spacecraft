package com.spacecraft.space;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.constantpool.PoolEntry;
import java.lang.classfile.constantpool.Utf8Entry;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Classes Minecraft citées par le bytecode d'une classe et de ses classes imbriquées (pool de constantes : références,
 * descripteurs, signatures). Sert à garder purs les noyaux de calcul (P6C_DESIGN, étape 1 : rien au-delà de JOML et
 * {@code Vec3}).
 */
public final class ClassReferences {
	private static final Pattern MINECRAFT = Pattern.compile("net/minecraft/[A-Za-z0-9_/$]+");

	private ClassReferences() {
	}

	/** Noms internes ({@code net/minecraft/...}) des classes Minecraft citées par ces classes et leur nid. */
	public static Set<String> minecraftClasses(Class<?>... roots) {
		Set<String> found = new TreeSet<>();
		for (Class<?> root : roots) {
			for (Class<?> member : root.getNestMembers()) {
				scan(member, found);
			}
		}
		return found;
	}

	private static void scan(Class<?> type, Set<String> found) {
		String resource = "/" + type.getName().replace('.', '/') + ".class";
		try (InputStream in = type.getResourceAsStream(resource)) {
			if (in == null) {
				throw new IllegalStateException("Bytecode introuvable : " + resource);
			}
			ClassModel model = ClassFile.of().parse(in.readAllBytes());
			for (PoolEntry entry : model.constantPool()) {
				if (entry instanceof Utf8Entry utf) {
					Matcher matcher = MINECRAFT.matcher(utf.stringValue());
					while (matcher.find()) {
						found.add(matcher.group());
					}
				}
			}
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}
}
