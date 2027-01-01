package dev.froyln.schematicpreview.mixin;

import litematica.data.DataManager;
import litematica.scheduler.tasks.TaskCountBlocksBase;
import litematica.scheduler.tasks.TaskCountBlocksPlacement;
import net.minecraft.util.math.ChunkPos;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * A placement's material list is counted from the schematic world, which is rebuilt over the next
 * ticks after a block replace. Without waiting for that, the list still shows the old blocks.
 */
@Mixin(TaskCountBlocksBase.class)
public abstract class TaskCountBlocksMixin
{
    @Inject(method = "canProcessChunk", at = @At("HEAD"), cancellable = true, remap = false)
    private void schematicpreview$waitForRebuild(ChunkPos pos, CallbackInfoReturnable<Boolean> cir)
    {
        if ((Object) this instanceof TaskCountBlocksPlacement &&
            DataManager.getSchematicPlacementManager().hasPendingRebuildForChunk(pos.x, pos.z))
        {
            cir.setReturnValue(false);
        }
    }
}
