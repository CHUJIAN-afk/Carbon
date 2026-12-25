package first.carbon.mixin;

import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.blaze3d.vertex.PoseStack;
import first.carbon.Carbon;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.ItemRenderer;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.item.ItemEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Pseudo
@Mixin(targets = {"team.creative.itemphysiclite.ItemPhysicLite", "team.creative.itemphysic.client.ItemPhysicClient"}, remap = false)
public abstract class ItemPhysicRendererMixin {
    // 专用物理化开关开启时直接在入口拦截，跳过原模组全部 CPU 变换与副本循环。
    @Inject(method = "render(Lnet/minecraft/world/entity/item/ItemEntity;FFLcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;ILnet/minecraft/client/renderer/entity/ItemRenderer;Lnet/minecraft/util/RandomSource;)Z",
            at = @At("HEAD"), cancellable = true, require = 0)
    private static void carbon$dedicated(ItemEntity entity, float yaw, float partialTick, PoseStack pose, MultiBufferSource buffers, int light,
                                         ItemRenderer renderer, RandomSource random, CallbackInfoReturnable<Boolean> ci) {
        if (Carbon.Client.DROPPED_RENDERER.submitDedicated(entity, 1, partialTick, pose, buffers, light)) {
            ci.setReturnValue(true);
        }
    }

    @Inject(method = "render(Lnet/minecraft/world/entity/item/ItemEntity;FFLcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;ILnet/minecraft/client/renderer/entity/ItemRenderer;Lnet/minecraft/util/RandomSource;)Z",
            at = @At(value = "INVOKE", target = "Lcom/mojang/blaze3d/vertex/PoseStack;mulPose(Lorg/joml/Quaternionf;)V", ordinal = 0, remap = true), cancellable = true, require = 0)
    private static void carbon$rest(ItemEntity entity, float yaw, float partialTick, PoseStack pose, MultiBufferSource buffers, int light,
                                    ItemRenderer renderer, RandomSource random, CallbackInfoReturnable<Boolean> ci,
                                    @Local BakedModel model, @Local(ordinal = 1) int copies) {
        if (copies >= 1 && copies <= 5 && Carbon.Client.DROPPED_RENDERER.resting(entity, model, pose.last(), buffers, light, copies)) {
            pose.popPose();
            ci.setReturnValue(true);
        }
    }

    // 两个版本都在进入副本循环前完成物理旋转与平面物品的起始偏移。
    @Inject(method = "render(Lnet/minecraft/world/entity/item/ItemEntity;FFLcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;ILnet/minecraft/client/renderer/entity/ItemRenderer;Lnet/minecraft/util/RandomSource;)Z",
            at = @At(value = "INVOKE", target = "Lcom/mojang/blaze3d/vertex/PoseStack;pushPose()V", ordinal = 1, remap = true), cancellable = true, require = 0)
    private static void carbon$copies(ItemEntity entity, float yaw, float partialTick, PoseStack pose, MultiBufferSource buffers, int light,
                                      ItemRenderer renderer, RandomSource random, CallbackInfoReturnable<Boolean> ci, @Local BakedModel model,
                                      @Local(ordinal = 1) int copies, @Local(ordinal = 2) int copy) {
        var dropped = Carbon.Client.DROPPED_RENDERER;
        if (copy == 0 && copies >= 1 && copies <= 5 && dropped.current == entity
                && dropped.submit(entity, entity.getItem(), model, pose.last(), buffers, light, copies, copies > 1 && model.isGui3d(),
                        copies > 1 && !model.isGui3d() ? 0.09375f : 0)) {
            pose.popPose();
            ci.setReturnValue(true);
        }
    }
}
