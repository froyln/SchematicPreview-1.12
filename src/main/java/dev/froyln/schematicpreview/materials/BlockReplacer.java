package dev.froyln.schematicpreview.materials;

import java.util.Collection;
import java.util.IdentityHashMap;
import java.util.Map;

import javax.annotation.Nullable;
import org.apache.commons.lang3.tuple.Pair;

import net.minecraft.block.Block;
import net.minecraft.block.BlockBed;
import net.minecraft.block.BlockDoor;
import net.minecraft.block.BlockDoublePlant;
import net.minecraft.block.ITileEntityProvider;
import net.minecraft.block.properties.IProperty;
import net.minecraft.block.state.IBlockState;
import net.minecraft.init.Blocks;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Vec3i;

import fi.dy.masa.litematica.data.DataManager;
import fi.dy.masa.litematica.materials.MaterialCache;
import fi.dy.masa.litematica.schematic.ISchematic;
import fi.dy.masa.litematica.schematic.ISchematicRegion;
import fi.dy.masa.litematica.schematic.SchematicMetadata;
import fi.dy.masa.litematica.schematic.container.ILitematicaBlockStateContainer;
import fi.dy.masa.litematica.schematic.placement.SchematicPlacement;
import fi.dy.masa.litematica.schematic.util.SchematicUtils;
import fi.dy.masa.malilib.util.position.LayerRange;

/**
 * Replaces every block state a material list row stands for, across the given regions, with
 * another block variant, keeping the old state's placement/orientation properties (a slab's
 * half) but not the ones that make up the variant itself (its stone/quartz type).
 * <p>
 * Rows are matched through Litematica's {@link MaterialCache} - the mapping the list was built
 * from - so item-placed blocks (doors, redstone dust) and multi-item states (double slabs)
 * resolve; {@link Block#getBlockFromItem} alone never could. Variant identity is
 * {@link Block#damageDropped(IBlockState)}, since raw metadata packs placement bits.
 * <p>
 * {@link ContainerAccessors#forceRealResizeOnOverflow} is called on every region's container
 * before any {@code setBlockState} - see its doc for why: without it, replacing enough distinct
 * states to overflow a hash-map palette can write a file with a palette one entry too large for
 * its packed bit width, which crashes the game on load/place.
 */
public final class BlockReplacer
{
    private BlockReplacer()
    {
    }

    public static long replace(ItemStack oldStack, Block newBlock, int newMeta,
                               ISchematic schematic, Collection<String> regionNames, @Nullable SchematicPlacement placement)
    {
        MaterialCache cache = MaterialCache.getInstance();
        // MaterialCache.getItems() rebuilds its list on every call; memoize per state.
        Map<IBlockState, Boolean> matches = new IdentityHashMap<>();
        IBlockState newBase = newBlock.getStateFromMeta(newMeta);
        long count = 0;
        long removedCompanions = 0;
        long addedCompanions = 0;
        LayerRange layerRange = placement != null ? DataManager.getRenderLayerRange().copy() : null;

        for (String regionName : regionNames)
        {
            ISchematicRegion region = schematic.getSchematicRegion(regionName);

            if (region == null)
            {
                continue;
            }

            ILitematicaBlockStateContainer container = region.getBlockStateContainer();
            Vec3i size = container.getSize();
            Vec3i min = BlockPos.ORIGIN;
            Vec3i max = new Vec3i(size.getX() - 1, size.getY() - 1, size.getZ() - 1);

            if (placement != null)
            {
                Pair<Vec3i, Vec3i> bounds = SchematicUtils.getLayerRangeClampedSubRegion(layerRange,
                        placement, placement.getRelativeSubRegionPlacement(regionName), region.getSize());

                if (bounds == null)
                {
                    continue;
                }

                min = bounds.getLeft();
                max = bounds.getRight();
            }

            ContainerAccessors.forceRealResizeOnOverflow(container);

            for (int y = min.getY(); y <= max.getY(); ++y)
            {
                for (int z = min.getZ(); z <= max.getZ(); ++z)
                {
                    for (int x = min.getX(); x <= max.getX(); ++x)
                    {
                        IBlockState state = container.getBlockState(x, y, z);

                        if (matches.computeIfAbsent(state, s -> requiresItem(cache, s, oldStack)))
                        {
                            IBlockState replacement = buildReplacement(state, newBlock, newBase, newMeta);

                            if (replacement.equals(state))
                            {
                                continue;
                            }

                            BlockPos pos = new BlockPos(x, y, z);
                            boolean replacingMultipart = newBlock != state.getBlock() && isMultipartBase(state);
                            BlockPos companion = replacingMultipart ? getCompanion(container, size, pos, state) : null;

                            if (replacingMultipart && (companion == null || isWithin(companion, min, max) == false))
                            {
                                continue;
                            }

                            BlockPos newPlantTop = null;

                            if (newBlock instanceof BlockDoublePlant && newBlock != state.getBlock())
                            {
                                newPlantTop = pos.up();

                                if (isWithin(newPlantTop, min, max) == false ||
                                    (newPlantTop.equals(companion) == false &&
                                     container.getBlockState(x, y + 1, z).getBlock() != Blocks.AIR))
                                {
                                    continue;
                                }
                            }

                            container.setBlockState(x, y, z, replacement);
                            ++count;

                            if (newBlock != state.getBlock())
                            {
                                replaceBlockEntityData(region, pos, newBlock, newMeta);

                                if (companion != null)
                                {
                                    container.setBlockState(companion.getX(), companion.getY(), companion.getZ(),
                                            Blocks.AIR.getDefaultState());
                                    replaceBlockEntityData(region, companion, Blocks.AIR, 0);
                                    ++removedCompanions;
                                }

                                if (newPlantTop != null)
                                {
                                    IBlockState upper = replacement.withProperty(BlockDoublePlant.HALF, BlockDoublePlant.EnumBlockHalf.UPPER);
                                    container.setBlockState(x, y + 1, z, upper);
                                    ++addedCompanions;
                                }
                            }
                        }
                    }
                }
            }
        }

        if (count > 0)
        {
            SchematicMetadata meta = schematic.getMetadata();

            long delta = addedCompanions - removedCompanions - (newBlock == Blocks.AIR ? count : 0);

            if (meta.getTotalBlocks() >= 0 && delta != 0)
            {
                meta.setTotalBlocks(Math.max(0, meta.getTotalBlocks() + delta));
            }

            meta.setTimeModifiedToNow();
            meta.setModifiedSinceSaved();

            DataManager.getSchematicPlacementManager().markAllPlacementsOfSchematicForRebuild(schematic);
        }

        return count;
    }

    private static boolean requiresItem(MaterialCache cache, IBlockState state, ItemStack stack)
    {
        if (state.getBlock() == Blocks.AIR)
        {
            return false;
        }

        for (ItemStack required : cache.getItems(state))
        {
            if (required.isEmpty() == false && required.getItem() == stack.getItem() && required.getMetadata() == stack.getMetadata())
            {
                return true;
            }
        }

        return false;
    }

    @Nullable
    private static BlockPos getCompanion(ILitematicaBlockStateContainer container, Vec3i size, BlockPos pos, IBlockState state)
    {
        Block block = state.getBlock();
        BlockPos other;

        if (block instanceof BlockDoor && state.getValue(BlockDoor.HALF) == BlockDoor.EnumDoorHalf.LOWER ||
            block instanceof BlockDoublePlant && state.getValue(BlockDoublePlant.HALF) == BlockDoublePlant.EnumBlockHalf.LOWER)
        {
            other = pos.up();
        }
        else if (block instanceof BlockBed && state.getValue(BlockBed.PART) == BlockBed.EnumPartType.FOOT)
        {
            other = pos.offset(state.getValue(BlockBed.FACING));
        }
        else
        {
            return null;
        }

        if (other.getX() < 0 || other.getX() >= size.getX() || other.getY() < 0 ||
            other.getY() >= size.getY() || other.getZ() < 0 || other.getZ() >= size.getZ())
        {
            return null;
        }

        IBlockState otherState = container.getBlockState(other.getX(), other.getY(), other.getZ());

        if (otherState.getBlock() != block)
        {
            return null;
        }

        boolean matches = block instanceof BlockDoor ? otherState.getValue(BlockDoor.HALF) == BlockDoor.EnumDoorHalf.UPPER :
                block instanceof BlockDoublePlant ? otherState.getValue(BlockDoublePlant.HALF) == BlockDoublePlant.EnumBlockHalf.UPPER :
                otherState.getValue(BlockBed.PART) == BlockBed.EnumPartType.HEAD &&
                otherState.getValue(BlockBed.FACING) == state.getValue(BlockBed.FACING);
        return matches ? other : null;
    }

    private static boolean isMultipartBase(IBlockState state)
    {
        Block block = state.getBlock();
        return block instanceof BlockDoor && state.getValue(BlockDoor.HALF) == BlockDoor.EnumDoorHalf.LOWER ||
               block instanceof BlockBed && state.getValue(BlockBed.PART) == BlockBed.EnumPartType.FOOT ||
               block instanceof BlockDoublePlant && state.getValue(BlockDoublePlant.HALF) == BlockDoublePlant.EnumBlockHalf.LOWER;
    }

    private static boolean isWithin(BlockPos pos, Vec3i min, Vec3i max)
    {
        return pos.getX() >= min.getX() && pos.getX() <= max.getX() &&
               pos.getY() >= min.getY() && pos.getY() <= max.getY() &&
               pos.getZ() >= min.getZ() && pos.getZ() <= max.getZ();
    }

    /**
     * Drops the old block's tile entity NBT and pending tick, and gives a new tile-entity block
     * a fresh default tag (TESR-only blocks like chests are invisible without one).
     */
    private static void replaceBlockEntityData(ISchematicRegion region, BlockPos pos, Block newBlock, int newMeta)
    {
        region.getBlockTickMap().remove(pos);

        NBTTagCompound nbt = createDefaultTileEntityNbt(newBlock, newMeta, pos);

        if (nbt != null)
        {
            region.getBlockEntityMap().put(pos, nbt);
        }
        else
        {
            region.getBlockEntityMap().remove(pos);
        }
    }

    @Nullable
    private static NBTTagCompound createDefaultTileEntityNbt(Block block, int meta, BlockPos pos)
    {
        if ((block instanceof ITileEntityProvider) == false)
        {
            return null;
        }

        try
        {
            TileEntity te = ((ITileEntityProvider) block).createNewTileEntity(null, meta);

            if (te == null)
            {
                return null;
            }

            te.setPos(pos);
            return te.writeToNBT(new NBTTagCompound());
        }
        catch (Throwable t)
        {
            return null;
        }
    }

    private static IBlockState buildReplacement(IBlockState oldState, Block newBlock, IBlockState newBase, int newMeta)
    {
        IBlockState result = newBase;

        for (IProperty<?> property : oldState.getPropertyKeys())
        {
            if (result.getPropertyKeys().contains(property))
            {
                IBlockState candidate = copyProperty(oldState, result, property);

                // Keep the old value only if it doesn't change the new block's item identity.
                if (newBlock.damageDropped(candidate) == newMeta)
                {
                    result = candidate;
                }
            }
        }

        return result;
    }

    private static <T extends Comparable<T>> IBlockState copyProperty(IBlockState from, IBlockState to, IProperty<T> property)
    {
        return to.withProperty(property, from.getValue(property));
    }
}
