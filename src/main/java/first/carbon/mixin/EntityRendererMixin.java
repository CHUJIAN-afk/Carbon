package first.carbon.mixin;

import first.carbon.Carbon;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.item.ItemEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(EntityRenderer.class)
public abstract class EntityRendererMixin<T extends Entity, S extends EntityRenderState> {
    @Shadow protected abstract float getShadowRadius(S state);
    @Shadow protected abstract float getShadowStrength(S state);

    @Inject(method = "finalizeRenderState", at = @At("HEAD"), cancellable = true)
    private void carbon$reuseShadow(T entity, S state, CallbackInfo ci) {
        if (entity instanceof ItemEntity item && item.getClass() == ItemEntity.class
                && Carbon.SHADOWS.reuseShadow(item, state, getShadowRadius(state), getShadowStrength(state))) {
            ci.cancel();
        }
    }

    @Inject(method = "finalizeRenderState", at = @At("TAIL"))
    private void carbon$cacheShadow(T entity, S state, CallbackInfo ci) {
        if (entity instanceof ItemEntity item && item.getClass() == ItemEntity.class) {
            Carbon.SHADOWS.cacheShadow(item, state, getShadowRadius(state), getShadowStrength(state));
        }
    }
}
