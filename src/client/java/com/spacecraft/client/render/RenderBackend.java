package com.spacecraft.client.render;

import com.mojang.blaze3d.systems.RenderSystem;

/**
 * Backend graphique actif. 26.2 garde OpenGL par défaut mais ajoute un backend Vulkan expérimental (options vidéo) : les rares
 * appels OpenGL directs du mod (remise des masques de couleur et de profondeur après une passe, pour les rendus en OpenGL direct
 * qui suivent, comme Distant Horizons ; sondes des tests) ne s'exécutent que sous OpenGL. Sous Vulkan, il n'y a pas de contexte
 * OpenGL : ces appels sont sautés (ni état à remettre, ni état à lire).
 *
 * <p>Même test que vanilla ({@code GpuWarnlistManager}) : le nom du backend dans {@code DeviceInfo#backendName}, {@code "OpenGL"}
 * ({@code GlHeuristics#createDeviceInfo}) ou {@code "Vulkan"} ({@code VulkanDevice}). Lu à chaque appel (un champ et une
 * comparaison de chaîne) : juste même si le périphérique est recréé.
 */
public final class RenderBackend {
	/** Nom du backend OpenGL dans {@code DeviceInfo#backendName}. */
	public static final String OPENGL = "OpenGL";

	private RenderBackend() {
	}

	/** Le backend actif est OpenGL (thread de rendu, périphérique créé). */
	public static boolean isOpenGl() {
		return OPENGL.equals(RenderSystem.getDevice().getDeviceInfo().backendName());
	}
}
