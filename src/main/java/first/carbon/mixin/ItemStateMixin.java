package first.carbon.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import first.carbon.Carbon;
import first.carbon.client.ItemBatchRenderer;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.entity.state.ItemEntityRenderState;
import net.minecraft.client.renderer.item.ItemStackRenderState;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.client.resources.model.cuboid.ItemTransform;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.ArrayList;
import java.util.List;

@Mixin(ItemStackRenderState.class)
public abstract class ItemStateMixin implements ItemBatchRenderer.ItemStateAccess {
    @Shadow
    public abstract boolean isEmpty();

    @Shadow
    private ItemStackRenderState.LayerRenderState firstLayer() {
        throw new AssertionError();
    }

    @Unique private ItemStack imo$stack = ItemStack.EMPTY;
    @Unique private final List<Object> imo$identity = new ArrayList<>();

    @Override public ItemStack imo$stack() { return imo$stack; }
    @Override public void imo$stack(ItemStack stack) { imo$stack = stack; }
    @Override public List<Object> imo$identity() { return imo$identity; }

    @Override
    public ItemTransform carbon$firstTransform() {
        return isEmpty() ? ItemTransform.NO_TRANSFORM : ((LayerRenderStateAccessor) (Object) firstLayer()).carbon$itemTransform();
    }

    // 物理模组自行展开副本时，每次调用都携带真实的物品姿态。
    @Inject(method = "submit(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;III)V",
            at = @At("HEAD"), cancellable = true, require = 0)
    private void carbon$direct(PoseStack poseStack, SubmitNodeCollector collector, int lightCoords, int overlayCoords, int outlineColor, CallbackInfo ci) {
        var dropped = Carbon.RENDERER;
        ItemEntityRenderState current = dropped.current;
        if (current != null && (Object) this == current.item && overlayCoords == OverlayTexture.NO_OVERLAY
                && dropped.submit(current, poseStack.last(), lightCoords, 1, 0, 0, 0, 0)) {
            ci.cancel();
        }
    }

    @Inject(method = "clear", at = @At("HEAD"))
    private void imo$clear(CallbackInfo ci) {
        imo$stack = ItemStack.EMPTY;
        imo$identity.clear();
    }

    @Inject(method = "appendModelIdentityElement", at = @At("HEAD"))
    private void imo$identity(Object element, CallbackInfo ci) {
        imo$identity.add(element);
    }
}
