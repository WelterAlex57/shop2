package dev.alex.shopfinder.mixin;

import dev.alex.shopfinder.ShopFinder;
import net.minecraft.client.MinecraftClient;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(MinecraftClient.class)
public class ClientMixin {
    @Inject(method = "tick", at = @At("TAIL"))
    private void shopfinder$tick(CallbackInfo ci) {
        ShopFinder.tick((MinecraftClient) (Object) this);
    }
}
