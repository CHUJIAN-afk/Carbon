package first.carbon.mixin;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import first.carbon.Carbon;
import first.carbon.client.DroppedItemBatchRenderer;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.PostChain;
import org.joml.Matrix4f;
import org.objectweb.asm.Opcodes;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import javax.annotation.Nullable;

@Mixin(LevelRenderer.class)
public abstract class LevelRendererMixin implements DroppedItemBatchRenderer.OutlineHost {
    @Shadow
    @Final
    private Minecraft minecraft;

    @Shadow
    @Nullable
    private ClientLevel level;

    @Shadow
    @Nullable
    private PostChain entityEffect;

    @Shadow
    protected abstract boolean shouldShowEntityOutlines();

    @Unique
    private boolean carbon$outlineProcessed;

    @Override
    public boolean carbon$showOutlines() {
        return shouldShowEntityOutlines();
    }

    @Inject(method = "renderLevel", at = @At("HEAD"))
    private void carbon$begin(PoseStack pose, float partialTick, long finishTime, boolean outline, Camera camera, GameRenderer renderer, LightTexture light, Matrix4f projection, CallbackInfo ci) {
        carbon$outlineProcessed = false;
        Carbon.Client.RENDERER.beginWorld(camera, pose.last().pose(), projection);
        Carbon.Client.DROPPED_RENDERER.beginFrame(camera, pose.last().pose(), RenderSystem.getModelViewMatrix(), projection, partialTick, (LevelRenderer) (Object) this);
    }

    @Inject(method = "renderLevel", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/RenderBuffers;bufferSource()Lnet/minecraft/client/renderer/MultiBufferSource$BufferSource;"))
    private void carbon$armEntities(PoseStack pose, float partialTick, long finishTime, boolean outline, Camera camera, GameRenderer renderer, LightTexture light, Matrix4f projection, CallbackInfo ci) {
        Carbon.Client.DROPPED_RENDERER.interceptEntities = true;
    }

    @Inject(method = "renderLevel", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/MultiBufferSource$BufferSource;endLastBatch()V", ordinal = 0))
    private void carbon$disarmEntities(PoseStack pose, float partialTick, long finishTime, boolean outline, Camera camera, GameRenderer renderer, LightTexture light, Matrix4f projection, CallbackInfo ci) {
        if (Carbon.Client.DROPPED_RENDERER.interceptEntities && level != null && Carbon.Client.DROPPED_RENDERER.collectFrame != Carbon.Client.DROPPED_RENDERER.frame) {
            level.entitiesForRendering();
        }
        Carbon.Client.DROPPED_RENDERER.interceptEntities = false;
    }

    @Inject(method = "renderLevel", at = @At(value = "FIELD", target = "Lnet/minecraft/client/renderer/LevelRenderer;entityEffect:Lnet/minecraft/client/renderer/PostChain;", opcode = Opcodes.GETFIELD))
    private void carbon$markOutlineProcessed(PoseStack pose, float partialTick, long finishTime, boolean outline, Camera camera, GameRenderer renderer, LightTexture light, Matrix4f projection, CallbackInfo ci) {
        carbon$outlineProcessed = true;
    }

    @Inject(method = "renderLevel", at = @At(value = "FIELD", target = "Lnet/minecraftforge/client/event/RenderLevelStageEvent$Stage;AFTER_BLOCK_ENTITIES:Lnet/minecraftforge/client/event/RenderLevelStageEvent$Stage;", opcode = Opcodes.GETSTATIC, remap = false))
    private void carbon$processOutlines(PoseStack pose, float partialTick, long finishTime, boolean outline, Camera camera, GameRenderer renderer, LightTexture light, Matrix4f projection, CallbackInfo ci) {
        if (Carbon.Client.DROPPED_RENDERER.consumeOutlines() && !carbon$outlineProcessed && shouldShowEntityOutlines() && entityEffect != null) {
            entityEffect.process(partialTick);
            minecraft.getMainRenderTarget().bindWrite(false);
        }
    }
}
