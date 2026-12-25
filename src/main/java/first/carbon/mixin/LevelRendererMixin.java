package first.carbon.mixin;

import first.carbon.Carbon;
import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import javax.annotation.Nullable;

@Mixin(LevelRenderer.class)
public abstract class LevelRendererMixin {
    @Shadow
    @Nullable
    private ClientLevel level;

    @Shadow
    public abstract boolean shouldShowEntityOutlines();

    @Inject(method = "extractVisibleEntities", at = @At("HEAD"))
    private void carbon$begin(Camera camera, Frustum frustum, DeltaTracker delta, LevelRenderState state, CallbackInfo ci) {
        Carbon.IRIS.beginFrame();
        Carbon.RENDERER.beginFrame(camera, delta.getGameTimeDeltaPartialTick(false), shouldShowEntityOutlines());
        Carbon.SHADOWS.beginFrame(camera);
        Carbon.RENDERER.interceptEntities = true;
    }

    @Inject(method = "extractVisibleEntities", at = @At("RETURN"))
    private void carbon$end(Camera camera, Frustum frustum, DeltaTracker delta, LevelRenderState state, CallbackInfo ci) {
        if (Carbon.RENDERER.interceptEntities && level != null && Carbon.RENDERER.collectFrame != Carbon.RENDERER.frame) {
            level.entitiesForRendering();
        }
        Carbon.RENDERER.interceptEntities = false;
        if (Carbon.RENDERER.hasOutlines() && shouldShowEntityOutlines()) {
            state.haveGlowingEntities = true;
        }
    }
}
