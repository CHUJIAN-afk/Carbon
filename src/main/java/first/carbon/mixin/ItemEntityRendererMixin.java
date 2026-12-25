package first.carbon.mixin;

import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.blaze3d.vertex.PoseStack;
import first.carbon.Carbon;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.ItemEntityRenderer;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

@Mixin(ItemEntityRenderer.class)
public abstract class ItemEntityRendererMixin {
    @Shadow(remap = false)
    public abstract boolean shouldSpreadItems();

    // 等调用方完成数量、散布和起始偏移计算，成功提交后跳过副本循环。
    @ModifyVariable(method = "render(Lnet/minecraft/world/entity/item/ItemEntity;FFLcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;I)V",
            at = @At("STORE"), ordinal = 3, require = 0)
    private int carbon$copies(int copy, ItemEntity entity, float yaw, float partialTick, PoseStack pose, MultiBufferSource buffers, int light,
                              @Local ItemStack stack, @Local BakedModel model, @Local boolean gui3d, @Local(ordinal = 2) int copies) {
        var dropped = Carbon.Client.DROPPED_RENDERER;
        if (dropped.current == entity && entity.getItem() == stack) {
            dropped.current = null;
            if (copy == 0 && copies > 0 && copies <= 5 && dropped.submit(entity, stack, model, pose.last(), buffers, light,
                    copies, copies > 1 && shouldSpreadItems(), gui3d || copies == 1 ? 0 : 0.09375f)) {
                return copies;
            }
        }
        return copy;
    }
}
