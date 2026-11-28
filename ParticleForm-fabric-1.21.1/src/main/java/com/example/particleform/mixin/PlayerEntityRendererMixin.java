package com.example.particleform.mixin;

import com.example.particleform.ParticleFormClient;
import net.minecraft.client.network.AbstractClientPlayerEntity;
import net.minecraft.client.render.VertexConsumerProvider;
import net.minecraft.client.render.entity.PlayerEntityRenderer;
import net.minecraft.client.util.math.MatrixStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Hides your normal player model (skin, armour, held item) while Particle Form is active. */
@Mixin(PlayerEntityRenderer.class)
public class PlayerEntityRendererMixin {
	@Inject(
		method = "render(Lnet/minecraft/client/network/AbstractClientPlayerEntity;FFLnet/minecraft/client/util/math/MatrixStack;Lnet/minecraft/client/render/VertexConsumerProvider;I)V",
		at = @At("HEAD"),
		cancellable = true
	)
	private void particleform$hideModel(AbstractClientPlayerEntity player, float yaw, float tickDelta,
			MatrixStack matrices, VertexConsumerProvider consumers, int light, CallbackInfo ci) {
		if (ParticleFormClient.shouldHide(player)) {
			ci.cancel();
		}
	}
}
