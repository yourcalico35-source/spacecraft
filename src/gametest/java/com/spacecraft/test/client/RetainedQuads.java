package com.spacecraft.test.client;

import java.lang.ref.Reference;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayDeque;
import java.util.Collection;
import java.util.Collections;
import java.util.Deque;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicReferenceArray;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.Direction;

/**
 * Quads gardés en mémoire par des objets du mod, trouvés en suivant leurs champs (et les champs statiques de leurs classes) : un cache
 * ajouté dans l'un d'eux est compté sans que personne ait à le déclarer. Ne descend pas dans les objets de Minecraft ni des bibliothèques,
 * tableaux, listes, tables et références atomiques exceptés ; un {@link ThreadLocal} ou une référence faible, qu'on ne peut pas compter,
 * fait échouer. Un cache qu'aucun de ces objets n'atteint n'est pas vu.
 */
final class RetainedQuads {
	private final Set<Object> seen = Collections.newSetFromMap(new IdentityHashMap<>());
	private final Set<Class<?>> classes = Collections.newSetFromMap(new IdentityHashMap<>());
	private final Deque<Object> pending = new ArrayDeque<>();

	/** Ajoute à {@code into} les quads que garde {@code root} ; ce qu'un appel précédent a déjà vu n'est pas reparcouru. */
	void collect(Object root, Set<BakedQuad> into) {
		push(root);
		while (!pending.isEmpty()) {
			Object object = pending.pop();
			switch (object) {
				case BakedQuad quad -> into.add(quad);
				case AtomicReference<?> reference -> push(reference.get());
				case AtomicReferenceArray<?> array -> {
					for (int i = 0; i < array.length(); i++) {
						push(array.get(i));
					}
				}
				case Object[] array -> {
					for (Object element : array) {
						push(element);
					}
				}
				case Collection<?> collection -> collection.forEach(this::push);
				case Map<?, ?> map -> map.forEach((key, value) -> {
					push(key);
					push(value);
				});
				case BlockStateModelPart part -> {
					push(part.getQuads(null));
					for (Direction direction : Direction.values()) {
						push(part.getQuads(direction));
					}
				}
				case ThreadLocal<?> _, Reference<?> _ -> throw new AssertionError("cache de quads impossible à compter : " + object);
				default -> fields(object);
			}
		}
	}

	private void push(Object object) {
		if (object != null && seen.add(object)) {
			pending.push(object);
		}
	}

	private void fields(Object object) {
		for (Class<?> type = object.getClass(); type != null && type.getName().startsWith("com.spacecraft."); type = type.getSuperclass()) {
			boolean first = classes.add(type);
			for (Field field : type.getDeclaredFields()) {
				if (field.getType().isPrimitive() || Modifier.isStatic(field.getModifiers()) && !first) {
					continue;
				}
				try {
					field.setAccessible(true);
					push(field.get(object));
				} catch (IllegalAccessException e) {
					throw new AssertionError(e);
				}
			}
		}
	}
}
