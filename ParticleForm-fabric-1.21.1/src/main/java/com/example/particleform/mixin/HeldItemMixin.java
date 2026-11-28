package com.example.particleform.mixin;

import com.example.particleform.ParticleSwarm;
import net.minecraft.client.render.VertexConsumerProvider;
import net.minecraft.client.render.item.HeldItemRenderer;
import net.minecraft.client.render.model.json.ModelTransformationMode;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.entity.LivingEntity;
import net.minecraft.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Draws your held weapon as pixels while you are in a pixel form. */
@Mixin(HeldItemRenderer.class)
public class HeldItemMixin {
	// require = 0: if the method name is wrong the game still starts, you just keep the normal weapon.
	@Inject(method = "renderItem(Lnet/minecraft/entity/LivingEntity;Lnet/minecraft/item/ItemStack;Lnet/minecraft/client/render/model/json/ModelTransformationMode;ZLnet/minecraft/client/util/math/MatrixStack;Lnet/minecraft/client/render/VertexConsumerProvider;I)V",
		at = @At("HEAD"), cancellable = true, require = 0)
	private void particleform$pixelWeapon(LivingEntity entity, ItemStack stack, ModelTransformationMode mode,
			boolean leftHanded, MatrixStack matrices, VertexConsumerProvider consumers, int light, CallbackInfo ci) {
		ParticleSwarm s = ParticleSwarm.instance;
		if (s != null && !stack.isEmpty()
				&& s.drawWeapon(entity, stack, mode, leftHanded, matrices, consumers, light)) {
			ci.cancel();
		}
	}
}
