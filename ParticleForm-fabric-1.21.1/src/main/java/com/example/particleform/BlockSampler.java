package com.example.particleform;

import com.example.particleform.mixin.SpriteContentsAccessor;
import java.util.List;
import net.minecraft.block.BlockState;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.render.model.BakedModel;
import net.minecraft.client.render.model.BakedQuad;
import net.minecraft.client.texture.NativeImage;
import net.minecraft.client.texture.Sprite;
import net.minecraft.client.texture.SpriteContents;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.random.Random;

/** Builds a 16x16x16-surface cube of particles coloured from a block's real textures (incl. biome tint). */
final class BlockSampler {
	private BlockSampler() {}

	static Template sample(MinecraftClient mc, BlockState state, BlockPos pos) {
		BakedModel model = mc.getBlockRenderManager().getModel(state);
		Random rand = Random.create(42L);
		Template.Builder b = new Template.Builder();

		for (Direction dir : Direction.values()) {
			int[] pix = new int[256];
			List<BakedQuad> quads = model.getQuads(state, dir, rand);
			if (quads.isEmpty()) {
				paint(pix, model.getParticleSprite(), -1);
			} else {
				for (BakedQuad q : quads) {
					int tint = q.hasColor() ? mc.getBlockColors().getColor(state, mc.world, pos, q.getColorIndex()) : -1;
					paint(pix, q.getSprite(), tint);
				}
			}
			for (int j = 0; j < 16; j++) {
				for (int i = 0; i < 16; i++) {
					int c = pix[j * 16 + i];
					if ((c >>> 24) == 0) continue;
					float a = (i + .5f) / 16f - .5f;
					float v = (j + .5f) / 16f - .5f;
					float x, y, z;
					switch (dir) {
						case UP -> { x = a; y = .5f; z = v; }
						case DOWN -> { x = a; y = -.5f; z = -v; }
						case NORTH -> { x = -a; y = -v; z = -.5f; }
						case SOUTH -> { x = a; y = -v; z = .5f; }
						case EAST -> { x = .5f; y = -v; z = -a; }
						default -> { x = -.5f; y = -v; z = a; } // WEST
					}
					b.add(Template.NONE, x * 16f, y * 16f, z * 16f,
						((c >> 16) & 255) / 255f, ((c >> 8) & 255) / 255f, (c & 255) / 255f, 1f);
				}
			}
		}
		return b.build();
	}

	private static void paint(int[] pix, Sprite sprite, int tint) {
		SpriteContents contents = sprite.getContents();
		NativeImage img = ((SpriteContentsAccessor) (Object) contents).particleform$getImage();
		int sw = contents.getWidth(), sh = contents.getHeight();
		for (int j = 0; j < 16; j++) {
			for (int i = 0; i < 16; i++) {
				int col = img.getColor(i * sw / 16, j * sh / 16); // ABGR, first animation frame
				if ((col >>> 24) < 16) continue;
				int r = col & 255, g = (col >> 8) & 255, bl = (col >> 16) & 255;
				if (tint != -1) {
					r = r * ((tint >> 16) & 255) / 255;
					g = g * ((tint >> 8) & 255) / 255;
					bl = bl * (tint & 255) / 255;
				}
				pix[j * 16 + i] = (255 << 24) | (r << 16) | (g << 8) | bl;
			}
		}
	}
}
