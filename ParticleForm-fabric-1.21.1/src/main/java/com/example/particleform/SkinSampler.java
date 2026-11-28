package com.example.particleform;

import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.texture.AbstractTexture;
import net.minecraft.client.texture.NativeImage;
import net.minecraft.util.Identifier;
import org.lwjgl.opengl.GL11;

/**
 * Turns a player skin into one particle per visible skin pixel.
 *
 * Body frame (pixel units): x = player's right, y = up, z = forward.
 * Feet at y=0, hips y=12, shoulders y=24, top of head y=32.
 */
final class SkinSampler {
	private SkinSampler() {}

	/** Reads the skin back from the GPU. Must run on the render thread. Returns null if not loaded yet. */
	static Template sample(Identifier skin, boolean slim) {
		MinecraftClient mc = MinecraftClient.getInstance();
		AbstractTexture tex = mc.getTextureManager().getTexture(skin);
		RenderSystem.bindTexture(tex.getGlId());
		int w = GL11.glGetTexLevelParameteri(GL11.GL_TEXTURE_2D, 0, GL11.GL_TEXTURE_WIDTH);
		int h = GL11.glGetTexLevelParameteri(GL11.GL_TEXTURE_2D, 0, GL11.GL_TEXTURE_HEIGHT);
		if (w < 64 || h < 32 || w > 4096 || h > 4096) return null;

		try (NativeImage img = new NativeImage(w, h, false)) {
			img.loadFromTextureImage(0, false);
			return build(img, w, h, slim);
		}
	}

	private static Template build(NativeImage img, int w, int h, boolean slim) {
		int s = w / 64;                 // HD skin scale
		boolean legacy = h * 2 == w;    // old 64x32 layout (left limbs mirror right)
		Template.Builder b = new Template.Builder();

		float armW = slim ? 3f : 4f;
		float armX = 4f + armW / 2f;

		// part, u, v, w, h, d, cx, cy, cz, inflate, overlay
		box(b, img, s, Template.HEAD, 0, 0, 8, 8, 8, 0, 28, 0, 0f, false);
		box(b, img, s, Template.HEAD, 32, 0, 8, 8, 8, 0, 28, 0, 0.5f, true);

		box(b, img, s, Template.BODY, 16, 16, 8, 12, 4, 0, 18, 0, 0f, false);
		box(b, img, s, Template.R_ARM, 40, 16, (int) armW, 12, 4, armX, 18, 0, 0f, false);
		box(b, img, s, Template.R_LEG, 0, 16, 4, 12, 4, 2, 6, 0, 0f, false);

		if (legacy) {
			box(b, img, s, Template.L_ARM, 40, 16, (int) armW, 12, 4, -armX, 18, 0, 0f, false);
			box(b, img, s, Template.L_LEG, 0, 16, 4, 12, 4, -2, 6, 0, 0f, false);
		} else {
			box(b, img, s, Template.L_ARM, 32, 48, (int) armW, 12, 4, -armX, 18, 0, 0f, false);
			box(b, img, s, Template.L_LEG, 16, 48, 4, 12, 4, -2, 6, 0, 0f, false);

			box(b, img, s, Template.BODY, 16, 32, 8, 12, 4, 0, 18, 0, 0.25f, true);
			box(b, img, s, Template.R_ARM, 40, 32, (int) armW, 12, 4, armX, 18, 0, 0.25f, true);
			box(b, img, s, Template.L_ARM, 48, 48, (int) armW, 12, 4, -armX, 18, 0, 0.25f, true);
			box(b, img, s, Template.R_LEG, 0, 32, 4, 12, 4, 2, 6, 0, 0.25f, true);
			box(b, img, s, Template.L_LEG, 0, 48, 4, 12, 4, -2, 6, 0, 0.25f, true);
		}
		return b.build();
	}

	/** Emits one particle per texel on every face of a skin box. (u,v) is the box's texture origin. */
	private static void box(Template.Builder b, NativeImage img, int s, int part,
			int u, int v, int w, int h, int d,
			float cx, float cy, float cz, float inflate, boolean overlay) {
		float hw = w / 2f + inflate, hh = h / 2f + inflate, hd = d / 2f + inflate;

		for (int j = 0; j < h; j++) {
			for (int i = 0; i < w; i++) {
				// front: u increases towards the player's left
				put(b, img, s, part, overlay, u + d + i, v + d + j,
					cx + w / 2f - (i + .5f), cy + h / 2f - (j + .5f), cz + hd);
				// back: u increases towards the player's right
				put(b, img, s, part, overlay, u + 2 * d + w + i, v + d + j,
					cx - w / 2f + (i + .5f), cy + h / 2f - (j + .5f), cz - hd);
			}
		}
		for (int j = 0; j < h; j++) {
			for (int i = 0; i < d; i++) {
				// player's right side: u increases forward
				put(b, img, s, part, overlay, u + i, v + d + j,
					cx + hw, cy + h / 2f - (j + .5f), cz - d / 2f + (i + .5f));
				// player's left side: u increases backward
				put(b, img, s, part, overlay, u + d + w + i, v + d + j,
					cx - hw, cy + h / 2f - (j + .5f), cz + d / 2f - (i + .5f));
			}
		}
		for (int j = 0; j < d; j++) {
			for (int i = 0; i < w; i++) {
				// top: v increases forward
				put(b, img, s, part, overlay, u + d + i, v + j,
					cx + w / 2f - (i + .5f), cy + hh, cz - d / 2f + (j + .5f));
				// bottom
				put(b, img, s, part, overlay, u + d + w + i, v + j,
					cx + w / 2f - (i + .5f), cy - hh, cz + d / 2f - (j + .5f));
			}
		}
	}

	private static void put(Template.Builder b, NativeImage img, int s, int part, boolean overlay,
			int tx, int ty, float x, float y, float z) {
		int px = Math.min(img.getWidth() - 1, tx * s + s / 2);
		int py = Math.min(img.getHeight() - 1, ty * s + s / 2);
		int c = img.getColor(px, py); // ABGR
		int a = c >>> 24;
		if (a < (overlay ? 128 : 16)) return;
		float r = (c & 255) / 255f;
		float g = ((c >> 8) & 255) / 255f;
		float bl = ((c >> 16) & 255) / 255f;
		b.add(part, x, y, z, r, g, bl, 1f);
	}
}
