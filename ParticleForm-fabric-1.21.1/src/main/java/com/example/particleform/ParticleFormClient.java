package com.example.particleform;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderEvents;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.AbstractClientPlayerEntity;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.util.InputUtil;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.text.Text;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class ParticleFormClient implements ClientModInitializer {
	public static final Logger LOGGER = LoggerFactory.getLogger("particleform");
	public static final ParticleSwarm SWARM = new ParticleSwarm();

	public enum Mode {
		AUTO("Auto (cube when holding a block)"),
		BODY("Body only"),
		CUBE("Cube only");

		final String label;
		Mode(String label) { this.label = label; }
		Mode next() { return values()[(ordinal() + 1) % values().length]; }
	}

	private static boolean active = false;
	private static Mode mode = Mode.AUTO;
	private static KeyBinding toggleKey, modeKey;

	/** Called from the player-renderer mixin: hide the normal model only while particles are showing. */
	public static boolean shouldHide(AbstractClientPlayerEntity player) {
		return active && SWARM.hasForm() && player == MinecraftClient.getInstance().player;
	}

	@Override
	public void onInitializeClient() {
		toggleKey = KeyBindingHelper.registerKeyBinding(new KeyBinding(
			"key.particleform.toggle", InputUtil.Type.KEYSYM, GLFW.GLFW_KEY_G, "category.particleform"));
		modeKey = KeyBindingHelper.registerKeyBinding(new KeyBinding(
			"key.particleform.mode", InputUtil.Type.KEYSYM, GLFW.GLFW_KEY_H, "category.particleform"));

		ClientTickEvents.END_CLIENT_TICK.register(mc -> {
			while (toggleKey.wasPressed()) {
				active = !active;
				SWARM.reset();
				say(mc, "Particle Form: " + (active ? "ON" : "OFF"));
			}
			while (modeKey.wasPressed()) {
				mode = mode.next();
				say(mc, "Particle Form mode: " + mode.label);
			}
			if (active && mc.player != null && mc.world != null && !mc.isPaused()) {
				SWARM.tick(mc, mc.player, mode);
			}
		});

		WorldRenderEvents.AFTER_TRANSLUCENT.register(ctx -> {
			if (!active || !SWARM.hasForm()) return;
			MatrixStack matrices = ctx.matrixStack();
			if (matrices == null) return;
			MinecraftClient mc = MinecraftClient.getInstance();
			float delta = mc.getRenderTickCounter().getTickDelta(false);
			SWARM.render(matrices, ctx.camera().getPos(), delta, mc.options.getPerspective().isFirstPerson());
		});

		ClientPlayConnectionEvents.DISCONNECT.register((handler, mc) -> {
			active = false;
			SWARM.reset();
		});
	}

	private static void say(MinecraftClient mc, String text) {
		if (mc.player != null) mc.player.sendMessage(Text.literal(text), true);
	}
}
