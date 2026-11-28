package com.example.particleform.mixin;

import com.example.particleform.ParticleSwarm;
import net.minecraft.client.network.AbstractClientPlayerEntity;
import net.minecraft.client.render.VertexConsumerProvider;
import net.minecraft.client.render.entity.PlayerEntityRenderer;
import net.minecraft.client.util.math.MatrixStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Draws your first-person hands as skin-coloured pixel cubes while you are in Swarm form. */
@Mixin(PlayerEntityRenderer.class)
public class PlayerHandMixin {
	// require = 0: if a method name is wrong the game still starts, you just keep the normal hand.
	@Inject(method = "renderRightArm", at = @At("HEAD"), cancellable = true, require = 0)
	private void particleform$rightHand(MatrixStack matrices, VertexConsumerProvider consumers, int light,
			AbstractClientPlayerEntity player, CallbackInfo ci) {
		ParticleSwarm s = ParticleSwarm.instance;
		if (s != null && s.handActive(player) && s.drawHand(matrices, true)) ci.cancel();
	}

	@Inject(method = "renderLeftArm", at = @At("HEAD"), cancellable = true, require = 0)
	private void particleform$leftHand(MatrixStack matrices, VertexConsumerProvider consumers, int light,
			AbstractClientPlayerEntity player, CallbackInfo ci) {
		ParticleSwarm s = ParticleSwarm.instance;
		if (s != null && s.handActive(player) && s.drawHand(matrices, false)) ci.cancel();
	}
}
