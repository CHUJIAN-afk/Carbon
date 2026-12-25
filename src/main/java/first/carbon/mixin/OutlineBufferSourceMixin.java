package first.carbon.mixin;

import first.carbon.client.DroppedItemBatchRenderer;
import net.minecraft.client.renderer.OutlineBufferSource;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

@Mixin(OutlineBufferSource.class)
public abstract class OutlineBufferSourceMixin implements DroppedItemBatchRenderer.OutlineColor {
    @Shadow private int teamR;
    @Shadow private int teamG;
    @Shadow private int teamB;

    @Override
    public int carbon$color() {
        return teamR << 16 | teamG << 8 | teamB;
    }
}
