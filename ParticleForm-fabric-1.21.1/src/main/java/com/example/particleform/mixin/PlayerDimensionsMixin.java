package com.example.particleform.mixin;

import com.example.particleform.ParticleSwarm;
import net.minecraft.entity.EntityDimensions;
import net.minecraft.entity.EntityPose;
import net.minecraft.entity.player.PlayerEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Makes your hitbox one block while you are a block, and the size of the mob while you are a mob. */
@Mixin(PlayerEntity.class)
public abstract class PlayerDimensionsMixin {
	@Inject(method = "getBaseDimensions", at = @At("HEAD"), cancellable = true, require = 0)
	private void particleform$blockHitbox(EntityPose pose, CallbackInfoReturnable<EntityDimensions> cir) {
		PlayerEntity self = (PlayerEntity) (Object) this;
		if (ParticleSwarm.blockHitbox && self.getUuid().equals(ParticleSwarm.hitboxPlayer)) {
			float w = ParticleSwarm.hitboxWidth;
			float h = ParticleSwarm.hitboxHeight;
			cir.setReturnValue(EntityDimensions.changing(w, h).withEyeHeight(h * 0.85F));
		}
	}
}
