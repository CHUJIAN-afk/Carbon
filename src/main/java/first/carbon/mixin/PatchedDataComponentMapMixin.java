package first.carbon.mixin;

import first.carbon.client.ItemBatchRenderer;
import net.minecraft.core.component.PatchedDataComponentMap;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(PatchedDataComponentMap.class)
public abstract class PatchedDataComponentMapMixin implements ItemBatchRenderer.ComponentVersion {
    @Unique
    private int imo$version;

    @Override
    public int imo$version() {
        return imo$version;
    }

    @Inject(method = "ensureMapOwnership", at = @At("HEAD"))
    private void imo$changed(CallbackInfo ci) {
        imo$version++;
    }
}
