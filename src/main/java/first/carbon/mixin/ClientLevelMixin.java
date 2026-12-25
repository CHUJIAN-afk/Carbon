package first.carbon.mixin;

import first.carbon.Carbon;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(ClientLevel.class)
public abstract class ClientLevelMixin {
    @Inject(method = "entitiesForRendering", at = @At("RETURN"), cancellable = true)
    private void carbon$entities(CallbackInfoReturnable<Iterable<Entity>> cir) {
        if (Carbon.Client.DROPPED_RENDERER.interceptEntities) {
            cir.setReturnValue(Carbon.Client.DROPPED_RENDERER.collect(cir.getReturnValue()));
        }
    }

    @Inject(method = {"addEntity", "removeEntity", "sendBlockUpdated", "onChunkLoaded", "unload"}, at = @At("HEAD"))
    private void carbon$changed(CallbackInfo ci) {
        Carbon.Client.DROPPED_RENDERER.sceneDirty = true;
    }

    @Inject(method = {"sendBlockUpdated", "onChunkLoaded", "unload"}, at = @At("HEAD"))
    private void carbon$blockChanged(CallbackInfo ci) {
        Carbon.Client.DROPPED_RENDERER.blockCacheDirty = true;
    }
}
