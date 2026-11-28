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
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class ParticleFormClient implements ClientModInitializer {
	public static final Logger LOGGER = LoggerFactory.getLogger("particleform");
	public static final ParticleSwarm SWARM = new ParticleSwarm();

	private static KeyBinding formKey, humanKey;

	/** Called from the player-renderer mixin: hide the normal model only while particles are showing. */
	public static boolean shouldHide(AbstractClientPlayerEntity player) {
		return SWARM.hasForm() && player == MinecraftClient.getInstance().player;
	}

	@Override
	public void onInitializeClient() {
		formKey = KeyBindingHelper.registerKeyBinding(new KeyBinding(
			"key.particleform.toggle", InputUtil.Type.KEYSYM, GLFW.GLFW_KEY_G, "category.particleform"));
		humanKey = KeyBindingHelper.registerKeyBinding(new KeyBinding(
			"key.particleform.mode", InputUtil.Type.KEYSYM, GLFW.GLFW_KEY_H, "category.particleform"));

		ClientTickEvents.END_CLIENT_TICK.register(mc -> {
			while (formKey.wasPressed()) {
				if (mc.player != null) SWARM.nextForm(mc.player);
			}
			while (humanKey.wasPressed()) {
				if (mc.player != null) SWARM.setForm(mc.player, ParticleSwarm.Form.HUMAN);
			}
			if (mc.player != null && mc.world != null && !mc.isPaused()) {
				SWARM.updateFlight(mc, mc.player);
				if (SWARM.busy()) SWARM.tick(mc, mc.player);
			}
		});

		WorldRenderEvents.AFTER_ENTITIES.register(ctx -> {
			MatrixStack matrices = ctx.matrixStack();
			if (matrices == null || ctx.consumers() == null) return;
			MinecraftClient mc = MinecraftClient.getInstance();
			SWARM.renderBlock(mc, matrices, ctx.consumers(), ctx.camera().getPos(),
				mc.options.getPerspective().isFirstPerson());
		});

		WorldRenderEvents.AFTER_TRANSLUCENT.register(ctx -> {
			if (!SWARM.hasForm()) return;
			MatrixStack matrices = ctx.matrixStack();
			if (matrices == null) return;
			MinecraftClient mc = MinecraftClient.getInstance();
			float delta = mc.getRenderTickCounter().getTickDelta(false);
			SWARM.render(matrices, ctx.camera().getPos(), delta, mc.options.getPerspective().isFirstPerson());
		});

		ClientPlayConnectionEvents.DISCONNECT.register((handler, mc) -> {
			SWARM.reset();
		});
	}
}
