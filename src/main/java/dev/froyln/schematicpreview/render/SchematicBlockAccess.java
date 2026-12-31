package dev.froyln.schematicpreview.render;

import java.util.ArrayList;
import java.util.List;
import javax.annotation.Nullable;

import net.minecraft.block.state.IBlockState;
import net.minecraft.init.Biomes;
import net.minecraft.init.Blocks;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.EnumFacing;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Vec3i;
import net.minecraft.world.IBlockAccess;
import net.minecraft.world.WorldType;
import net.minecraft.world.biome.Biome;

import fi.dy.masa.litematica.schematic.ISchematic;
import fi.dy.masa.litematica.schematic.ISchematicRegion;
import fi.dy.masa.litematica.schematic.container.ILitematicaBlockStateContainer;

/**
 * A light-weight {@link IBlockAccess} over an {@link ISchematic}'s regions, modeled after
 * Litematica's own {@code ChunkCacheSchematic} (full skylight, no real World). Positions are
 * in schematic-local space: each region's blocks live at {@code region.getPosition() + local},
 * where {@code local} ranges over the region's container indices (always {@code 0..|size|-1},
 * regardless of the sign of {@link ISchematicRegion#getSize()}).
 */
public class SchematicBlockAccess implements IBlockAccess
{
    private static final IBlockState AIR = Blocks.AIR.getDefaultState();
    private static final int FULL_BRIGHT_LIGHT = 0xF000F0;

    private final RegionEntry[] regions;
    private final BlockPos boxMin;
    private final BlockPos boxMax;

    public SchematicBlockAccess(ISchematic schematic)
    {
        List<RegionEntry> list = new ArrayList<>();
        BlockPos min = null;
        BlockPos max = null;

        for (ISchematicRegion region : schematic.getRegions().values())
        {
            BlockPos pos = region.getPosition();
            Vec3i size = region.getSize();
            int minX = pos.getX() + (size.getX() < 0 ? size.getX() + 1 : 0);
            int minY = pos.getY() + (size.getY() < 0 ? size.getY() + 1 : 0);
            int minZ = pos.getZ() + (size.getZ() < 0 ? size.getZ() + 1 : 0);
            BlockPos regionMin = new BlockPos(minX, minY, minZ);
            BlockPos regionMax = regionMin.add(Math.abs(size.getX()) - 1, Math.abs(size.getY()) - 1, Math.abs(size.getZ()) - 1);

            list.add(new RegionEntry(regionMin, region.getBlockStateContainer(), region.getBlockEntityMap()));

            min = min == null ? regionMin : new BlockPos(Math.min(min.getX(), regionMin.getX()), Math.min(min.getY(), regionMin.getY()), Math.min(min.getZ(), regionMin.getZ()));
            max = max == null ? regionMax : new BlockPos(Math.max(max.getX(), regionMax.getX()), Math.max(max.getY(), regionMax.getY()), Math.max(max.getZ(), regionMax.getZ()));
        }

        this.regions = list.toArray(new RegionEntry[list.size()]);
        this.boxMin = min != null ? min : BlockPos.ORIGIN;
        this.boxMax = max != null ? max : BlockPos.ORIGIN;
    }

    public BlockPos getBoxMin()
    {
        return this.boxMin;
    }

    public Vec3i getBoxSize()
    {
        return new Vec3i(this.boxMax.getX() - this.boxMin.getX() + 1,
                          this.boxMax.getY() - this.boxMin.getY() + 1,
                          this.boxMax.getZ() - this.boxMin.getZ() + 1);
    }

    int getRegionCount()
    {
        return this.regions.length;
    }

    BlockPos getRegionMin(int index)
    {
        return this.regions[index].min;
    }

    Vec3i getRegionSize(int index)
    {
        return this.regions[index].size;
    }

    @Nullable
    IBlockState getRenderState(int regionIndex, int worldX, int worldY, int worldZ, int localX, int localY, int localZ)
    {
        for (int i = 0; i < regionIndex; ++i)
        {
            if (this.regions[i].contains(worldX, worldY, worldZ))
            {
                return null;
            }
        }

        return this.regions[regionIndex].container.getBlockState(localX, localY, localZ);
    }

    @Override
    public IBlockState getBlockState(BlockPos pos)
    {
        int x = pos.getX();
        int y = pos.getY();
        int z = pos.getZ();

        if (this.regions.length == 1)
        {
            IBlockState state = this.regions[0].getBlockState(x, y, z);
            return state != null ? state : AIR;
        }

        for (int i = 0; i < this.regions.length; ++i)
        {
            IBlockState state = this.regions[i].getBlockState(x, y, z);

            if (state != null)
            {
                return state;
            }
        }

        return AIR;
    }

    @Override
    public boolean isAirBlock(BlockPos pos)
    {
        return this.getBlockState(pos).getBlock() == Blocks.AIR;
    }

    @Override
    public int getCombinedLight(BlockPos pos, int lightValue)
    {
        return FULL_BRIGHT_LIGHT;
    }

    @Override
    public Biome getBiome(BlockPos pos)
    {
        return Biomes.PLAINS;
    }

    @Override
    public int getStrongPower(BlockPos pos, EnumFacing direction)
    {
        return 0;
    }

    @Override
    public WorldType getWorldType()
    {
        return WorldType.DEFAULT;
    }

    public List<BlockPos> getTileEntityPositions()
    {
        List<BlockPos> positions = new ArrayList<>();

        if (this.regions.length == 1)
        {
            RegionEntry region = this.regions[0];

            for (BlockPos local : region.blockEntities.keySet())
            {
                positions.add(region.min.add(local));
            }

            return positions;
        }

        java.util.Set<BlockPos> seen = new java.util.HashSet<>();

        for (int i = 0; i < this.regions.length; ++i)
        {
            RegionEntry region = this.regions[i];

            for (BlockPos local : region.blockEntities.keySet())
            {
                BlockPos worldPos = region.min.add(local);

                if (seen.add(worldPos))
                {
                    positions.add(worldPos);
                }
            }
        }

        return positions;
    }

    @Nullable
    public String getTileEntityId(BlockPos pos)
    {
        for (int i = 0; i < this.regions.length; ++i)
        {
            NBTTagCompound tag = this.regions[i].getTileEntityTag(pos);

            if (tag != null)
            {
                return tag.getString("id");
            }
        }

        return null;
    }

    @Override
    @Nullable
    public TileEntity getTileEntity(BlockPos pos)
    {
        for (int i = 0; i < this.regions.length; ++i)
        {
            TileEntity te = this.regions[i].getTileEntity(pos);

            if (te != null)
            {
                return te;
            }
        }

        return null;
    }

    private static final class RegionEntry
    {
        private final BlockPos min;
        private final int minX;
        private final int minY;
        private final int minZ;
        private final int sizeX;
        private final int sizeY;
        private final int sizeZ;
        private final Vec3i size;
        private final ILitematicaBlockStateContainer container;
        private final java.util.Map<BlockPos, NBTTagCompound> blockEntities;
        private final java.util.Map<BlockPos, TileEntity> createdTileEntities = new java.util.HashMap<>();

        RegionEntry(BlockPos min, ILitematicaBlockStateContainer container, java.util.Map<BlockPos, NBTTagCompound> blockEntities)
        {
            this.min = min;
            this.minX = min.getX();
            this.minY = min.getY();
            this.minZ = min.getZ();
            this.size = container.getSize();
            this.sizeX = this.size.getX();
            this.sizeY = this.size.getY();
            this.sizeZ = this.size.getZ();
            this.container = container;
            this.blockEntities = blockEntities;
        }

        boolean contains(int worldX, int worldY, int worldZ)
        {
            int x = worldX - this.minX;
            int y = worldY - this.minY;
            int z = worldZ - this.minZ;
            return x >= 0 && y >= 0 && z >= 0 && x < this.sizeX && y < this.sizeY && z < this.sizeZ;
        }

        @Nullable
        IBlockState getBlockState(int worldX, int worldY, int worldZ)
        {
            int x = worldX - this.minX;
            int y = worldY - this.minY;
            int z = worldZ - this.minZ;

            if (x < 0 || y < 0 || z < 0 || x >= this.sizeX || y >= this.sizeY || z >= this.sizeZ)
            {
                return null;
            }

            return this.container.getBlockState(x, y, z);
        }

        @Nullable
        NBTTagCompound getTileEntityTag(BlockPos pos)
        {
            if (this.blockEntities.isEmpty() || this.contains(pos.getX(), pos.getY(), pos.getZ()) == false)
            {
                return null;
            }

            return this.blockEntities.get(pos.subtract(this.min));
        }

        @Nullable
        TileEntity getTileEntity(BlockPos pos)
        {
            if (this.blockEntities.isEmpty() || this.contains(pos.getX(), pos.getY(), pos.getZ()) == false)
            {
                return null;
            }

            if (this.createdTileEntities.containsKey(pos))
            {
                return this.createdTileEntities.get(pos);
            }

            TileEntity te = null;
            NBTTagCompound tag = this.blockEntities.get(pos.subtract(this.min));

            if (tag != null)
            {
                try
                {
                    te = TileEntity.create(null, stripInventoryNbt(tag));
                }
                catch (Throwable ignored)
                {
                    te = null;
                }
            }

            this.createdTileEntities.put(pos, te);

            return te;
        }

        /**
         * Drops heavy container contents ({@code Items}/{@code LootTable}) before constructing a
         * preview-only {@link TileEntity}; vanilla TESRs (shulker boxes, signs, banners, etc.)
         * never inspect stored item stacks, while deserializing thousands of full shulkers stalls
         * the render thread.
         */
        private static NBTTagCompound stripInventoryNbt(NBTTagCompound tag)
        {
            if (tag.hasKey("Items") == false && tag.hasKey("LootTable") == false)
            {
                return tag;
            }

            NBTTagCompound stripped = new NBTTagCompound();

            for (String key : tag.getKeySet())
            {
                if ("Items".equals(key) == false && "LootTable".equals(key) == false)
                {
                    stripped.setTag(key, tag.getTag(key));
                }
            }

            return stripped;
        }
    }
}
