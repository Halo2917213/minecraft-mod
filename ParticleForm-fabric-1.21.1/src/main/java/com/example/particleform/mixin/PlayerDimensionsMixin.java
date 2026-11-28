package com.example.particleform.mixin;

import com.example.particleform.ParticleSwarm;
import net.minecraft.entity.EntityDimensions;
import net.minecraft.entity.EntityPose;
import net.minecraft.entity.player.PlayerEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Makes your hitbox 1 x 1 x 1 (a full block) while you are a block. */
@Mixin(PlayerEntity.class)
public class PlayerDimensionsMixin {
	// require = 0: if this method name is wrong the game still starts, it just keeps the normal hitbox.
	@Inject(method = "getBaseDimensions", at = @At("HEAD"), cancellable = true, require = 0)
	private void particleform$blockHitbox(EntityPose pose, CallbackInfoReturnable<EntityDimensions> cir) {
		if (!ParticleSwarm.blockHitbox) return;
		PlayerEntity self = (PlayerEntity) (Object) this;
		if (self.getUuid().equals(ParticleSwarm.hitboxPlayer)) {
			cir.setReturnValue(EntityDimensions.changing(1.0f, 1.0f).withEyeHeight(0.8f));
		}
	}
}
