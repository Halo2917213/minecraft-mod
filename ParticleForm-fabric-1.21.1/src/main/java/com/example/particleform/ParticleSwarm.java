package com.example.particleform;

import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.client.render.BufferBuilder;
import net.minecraft.client.render.BufferRenderer;
import net.minecraft.client.render.GameRenderer;
import net.minecraft.client.render.Tessellator;
import net.minecraft.client.render.VertexFormat;
import net.minecraft.client.render.VertexFormats;
import net.minecraft.client.util.SkinTextures;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.entity.EntityPose;
import net.minecraft.item.BlockItem;
import net.minecraft.item.ItemStack;
import net.minecraft.text.Text;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import org.joml.Matrix4f;

/** A swarm of cube "particles" that chases target points on your body (or a cube) with spring physics. */
public final class ParticleSwarm {
	// ---- tuning ----
	private static final int MAX = Template.CAP;
	private static final float DAMP = 0.35f;    // velocity kept each tick
	private static final float STIFF = 0.55f;   // pull towards target
	private static final float FOLLOW = 0.8f;   // how much of the player's own movement is inherited
	private static final float JITTER = 0.012f; // shimmer
	private static final float SIZE_MUL = 0.9f; // <1 leaves tiny gaps between voxels

	private final double[] x = new double[MAX], y = new double[MAX], z = new double[MAX];
	private final double[] ox = new double[MAX], oy = new double[MAX], oz = new double[MAX];
	private final double[] tx = new double[MAX], ty = new double[MAX], tz = new double[MAX];
	private final float[] vx = new float[MAX], vy = new float[MAX], vz = new float[MAX];
	private final float[] r = new float[MAX], g = new float[MAX], b = new float[MAX];
	private final float[] tr = new float[MAX], tg = new float[MAX], tb = new float[MAX];
	private final float[] sz = new float[MAX], tsz = new float[MAX];

	private int active;
	private boolean haveForm;
	private Template body, cube;
	private Identifier bodySkin;
	private boolean bodySlim;
	private Block cubeBlock, announced;
	private int retryCooldown;
	private double lastX, lastY, lastZ;
	private boolean hasLast;
	private float light = 1f;
	private final java.util.Random rng = new java.util.Random();

	/** True once a form is ready, so the normal player model is only hidden when particles are showing. */
	public boolean hasForm() {
		return haveForm;
	}

	public void reset() {
		active = 0;
		haveForm = false;
		hasLast = false;
		announced = null;
	}

	// ------------------------------------------------------------------ tick

	public void tick(MinecraftClient mc, ClientPlayerEntity p, ParticleFormClient.Mode mode) {
		BlockState held = heldBlock(mc, p);
		boolean wantCube = switch (mode) {
			case AUTO -> held != null;
			case BODY -> false;
			case CUBE -> true;
		};

		Template tpl = null;
		if (wantCube) {
			BlockState st = held != null ? held : Blocks.GRASS_BLOCK.getDefaultState();
			if (cube == null || st.getBlock() != cubeBlock) {
				cubeBlock = st.getBlock();
				try {
					cube = BlockSampler.sample(mc, st, p.getBlockPos());
				} catch (Exception e) {
					ParticleFormClient.LOGGER.warn("Could not sample block {}", cubeBlock, e);
					cube = null;
				}
			}
			tpl = cube;
			if (tpl != null && announced != cubeBlock) {
				announced = cubeBlock;
				p.sendMessage(Text.literal("Disguised: ").append(cubeBlock.getName()), true);
			}
		}
		if (tpl == null) {
			wantCube = false;
			announced = null;
			SkinTextures skin = p.getSkinTextures();
			Identifier id = skin.texture();
			boolean slim = skin.model() == SkinTextures.Model.SLIM;
			if (body == null || !id.equals(bodySkin) || slim != bodySlim) {
				if (retryCooldown > 0) {
					retryCooldown--;
				} else {
					Template t = null;
					try {
						t = SkinSampler.sample(id, slim);
					} catch (Exception e) {
						ParticleFormClient.LOGGER.warn("Could not sample skin", e);
					}
					if (t != null) {
						body = t;
						bodySkin = id;
						bodySlim = slim;
					} else {
						retryCooldown = 40;
					}
				}
			}
			tpl = body;
		}
		if (tpl == null) {
			haveForm = false;
			return;
		}
		haveForm = true;

		int n = Math.min(tpl.count, MAX);
		double px = p.getX(), py = p.getY(), pz = p.getZ();

		if (wantCube) {
			for (int i = 0; i < n; i++) {
				tx[i] = px + tpl.x[i] / 16.0;
				ty[i] = py + 0.5 + tpl.y[i] / 16.0;
				tz[i] = pz + tpl.z[i] / 16.0;
			}
		} else {
			bodyTargets(tpl, p, n);
		}
		for (int i = 0; i < n; i++) {
			tr[i] = tpl.r[i];
			tg[i] = tpl.g[i];
			tb[i] = tpl.b[i];
			tsz[i] = tpl.size[i];
		}
		// particles beyond the new form shrink away
		for (int i = n; i < active; i++) {
			tx[i] = px;
			ty[i] = py + 0.9;
			tz[i] = pz;
			tsz[i] = 0f;
		}
		// brand-new particles burst out of the player
		for (int i = active; i < n; i++) {
			x[i] = ox[i] = px + (rng.nextDouble() - .5) * .3;
			y[i] = oy[i] = py + 0.9 + (rng.nextDouble() - .5) * .6;
			z[i] = oz[i] = pz + (rng.nextDouble() - .5) * .3;
			vx[i] = (rng.nextFloat() - .5f) * .5f;
			vy[i] = (rng.nextFloat() - .2f) * .4f;
			vz[i] = (rng.nextFloat() - .5f) * .5f;
			r[i] = tr[i];
			g[i] = tg[i];
			b[i] = tb[i];
			sz[i] = 0f;
		}
		active = Math.max(active, n);

		double dx = hasLast ? px - lastX : 0, dy = hasLast ? py - lastY : 0, dz = hasLast ? pz - lastZ : 0;
		lastX = px; lastY = py; lastZ = pz; hasLast = true;

		for (int i = 0; i < active; i++) {
			ox[i] = x[i]; oy[i] = y[i]; oz[i] = z[i];
			x[i] += dx * FOLLOW; y[i] += dy * FOLLOW; z[i] += dz * FOLLOW;
			vx[i] = vx[i] * DAMP + (float) (tx[i] - x[i]) * STIFF + (rng.nextFloat() - .5f) * JITTER;
			vy[i] = vy[i] * DAMP + (float) (ty[i] - y[i]) * STIFF + (rng.nextFloat() - .5f) * JITTER;
			vz[i] = vz[i] * DAMP + (float) (tz[i] - z[i]) * STIFF + (rng.nextFloat() - .5f) * JITTER;
			x[i] += vx[i]; y[i] += vy[i]; z[i] += vz[i];
			r[i] += (tr[i] - r[i]) * .25f;
			g[i] += (tg[i] - g[i]) * .25f;
			b[i] += (tb[i] - b[i]) * .25f;
			sz[i] += (tsz[i] - sz[i]) * .3f;
		}
		while (active > n && sz[active - 1] < 0.02f) active--;

		// match world lighting a little
		int lvl = mc.world.getLightLevel(BlockPos.ofFloored(px, p.getEyeY(), pz));
		light += ((0.35f + 0.65f * lvl / 15f) - light) * 0.2f;
	}

	private static BlockState heldBlock(MinecraftClient mc, ClientPlayerEntity p) {
		ItemStack st = p.getMainHandStack();
		if (st.getItem() instanceof BlockItem bi) {
			BlockState s = bi.getBlock().getDefaultState();
			if (s.isFullCube(mc.world, p.getBlockPos())) return s;
		}
		return null;
	}

	/** Poses the skin texels: walking swing, sneak lean, and swim/crawl/elytra lean. */
	private void bodyTargets(Template t, ClientPlayerEntity p, int n) {
		double yaw = Math.toRadians(p.bodyYaw);
		float fx = (float) -Math.sin(yaw), fz = (float) Math.cos(yaw);   // forward
		float rx = (float) -Math.cos(yaw), rz = (float) -Math.sin(yaw);  // player's right

		boolean lying = p.isSwimming() || p.isFallFlying() || p.getPose() == EntityPose.SWIMMING;
		boolean sneak = p.isSneaking() && !lying;
		float lean = lying ? (float) Math.toRadians(90 + p.getPitch()) : 0f;
		float yOff = lying ? -0.7f : 0f;
		float sneakA = sneak ? 0.5f : 0f;

		float lp = p.limbAnimator.getPos();
		float ls = Math.min(1f, p.limbAnimator.getSpeed());
		float sw = MathHelper.cos(lp * 0.6662f) * 1.4f * ls * (lying ? 0.4f : 1f);
		float[] ang = new float[6];
		ang[Template.R_LEG] = sw;
		ang[Template.L_LEG] = -sw;
		ang[Template.R_ARM] = -sw * 0.7f;
		ang[Template.L_ARM] = sw * 0.7f;
		float[] cs = new float[6], sn = new float[6];
		for (int k = 0; k < 6; k++) {
			cs[k] = MathHelper.cos(ang[k]);
			sn[k] = MathHelper.sin(ang[k]);
		}
		float cSneak = MathHelper.cos(sneakA), sSneak = MathHelper.sin(sneakA);
		float cLean = MathHelper.cos(lean), sLean = MathHelper.sin(lean);

		double px = p.getX(), py = p.getY(), pz = p.getZ();
		for (int i = 0; i < n; i++) {
			float lx = t.x[i], ly = t.y[i], lz = t.z[i];
			int part = t.part[i];

			if (part >= Template.R_ARM) { // limb swing about shoulder / hip
				float pivY = part <= Template.L_ARM ? 22f : 12f;
				float dy = ly - pivY, dz = lz;
				ly = pivY + dy * cs[part] - dz * sn[part];
				lz = dz * cs[part] + dy * sn[part];
			}
			if (sneak && part <= Template.L_ARM) { // upper body leans forward about the hip
				float dy = ly - 12f, dz = lz;
				ly = 12f + dy * cSneak - dz * sSneak;
				lz = dz * cSneak + dy * sSneak;
			}
			if (lying) { // whole body lies along the look direction
				float dy = ly - 16f, dz = lz;
				ly = 16f + dy * cLean - dz * sLean;
				lz = dz * cLean + dy * sLean;
			}
			tx[i] = px + rx * (lx / 16f) + fx * (lz / 16f);
			ty[i] = py + ly / 16f + yOff;
			tz[i] = pz + rz * (lx / 16f) + fz * (lz / 16f);
		}
	}

	// ---------------------------------------------------------------- render

	public void render(MatrixStack matrices, Vec3d cam, float delta, boolean firstPerson) {
		if (active == 0) return;
		Matrix4f m = matrices.peek().getPositionMatrix();
		BufferBuilder buf = Tessellator.getInstance().begin(VertexFormat.DrawMode.QUADS, VertexFormats.POSITION_COLOR);

		// a zero-area quad guarantees the buffer is never empty
		for (int k = 0; k < 4; k++) buf.vertex(m, 0f, 0f, 0f).color(0f, 0f, 0f, 1f);

		for (int i = 0; i < active; i++) {
			if (sz[i] < 0.02f) continue;
			float cx = (float) (ox[i] + (x[i] - ox[i]) * delta - cam.x);
			float cy = (float) (oy[i] + (y[i] - oy[i]) * delta - cam.y);
			float cz = (float) (oz[i] + (z[i] - oz[i]) * delta - cam.z);
			if (firstPerson && cx * cx + cy * cy + cz * cz < 0.2f) continue;

			float h = sz[i] * (1f / 16f) * 0.5f * SIZE_MUL;
			float cr = r[i] * light, cg = g[i] * light, cb = b[i] * light;

			// only the faces turned towards the camera
			if (cy < 0) quad(buf, m, cx - h, cy + h, cz - h, cx + h, cy + h, cz - h, cx + h, cy + h, cz + h, cx - h, cy + h, cz + h, cr, cg, cb, 1.0f);
			else quad(buf, m, cx - h, cy - h, cz - h, cx + h, cy - h, cz - h, cx + h, cy - h, cz + h, cx - h, cy - h, cz + h, cr, cg, cb, 0.5f);

			float sx = cx < 0 ? cx + h : cx - h;
			quad(buf, m, sx, cy - h, cz - h, sx, cy + h, cz - h, sx, cy + h, cz + h, sx, cy - h, cz + h, cr, cg, cb, 0.6f);

			float szz = cz < 0 ? cz + h : cz - h;
			quad(buf, m, cx - h, cy - h, szz, cx + h, cy - h, szz, cx + h, cy + h, szz, cx - h, cy + h, szz, cr, cg, cb, 0.8f);
		}

		RenderSystem.setShader(GameRenderer::getPositionColorProgram);
		RenderSystem.disableCull();
		RenderSystem.disableBlend();
		RenderSystem.enableDepthTest();
		BufferRenderer.drawWithGlobalProgram(buf.end());
		RenderSystem.enableCull();
	}

	private static void quad(BufferBuilder buf, Matrix4f m,
			float x1, float y1, float z1, float x2, float y2, float z2,
			float x3, float y3, float z3, float x4, float y4, float z4,
			float r, float g, float b, float shade) {
		float rr = r * shade, gg = g * shade, bb = b * shade;
		buf.vertex(m, x1, y1, z1).color(rr, gg, bb, 1f);
		buf.vertex(m, x2, y2, z2).color(rr, gg, bb, 1f);
		buf.vertex(m, x3, y3, z3).color(rr, gg, bb, 1f);
		buf.vertex(m, x4, y4, z4).color(rr, gg, bb, 1f);
	}
}
