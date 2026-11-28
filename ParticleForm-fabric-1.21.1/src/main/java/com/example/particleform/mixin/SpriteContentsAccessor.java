package com.example.particleform.mixin;

import net.minecraft.client.texture.NativeImage;
import net.minecraft.client.texture.SpriteContents;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Lets us read the raw pixels of a block texture so cube form uses the real colours. */
@Mixin(SpriteContents.class)
public interface SpriteContentsAccessor {
	@Accessor("image")
	NativeImage particleform$getImage();
}
