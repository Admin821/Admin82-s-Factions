package com.admin82.factions.map;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.util.Mth;
import net.minecraft.world.level.BlockAndTintGetter;
import net.minecraft.world.level.ColorResolver;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.lighting.LevelLightEngine;
import net.minecraft.world.level.material.FluidState;
import org.jetbrains.annotations.NotNull;

final class ChunkTintGetter implements BlockAndTintGetter {
    private final Level level;
    private final LevelChunk chunk;
    private final BiomeManager biomes;

    ChunkTintGetter(Level level, LevelChunk chunk) {
        this.level = level;
        this.chunk = chunk;
        int minQX = chunk.getPos().x << 2;   // 4 biome cells per chunk per axis
        int minQZ = chunk.getPos().z << 2;
        this.biomes = level.getBiomeManager().withDifferentSource(
                (qx, qy, qz) -> chunk.getNoiseBiome(
                        Mth.clamp(qx, minQX, minQX + 3), qy,
                        Mth.clamp(qz, minQZ, minQZ + 3)));
    }

    Holder<Biome> biomeAt(BlockPos pos) { return biomes.getBiome(pos); }

    @Override public int getBlockTint(BlockPos pos, ColorResolver resolver) {
        return resolver.getColor(biomeAt(pos).value(), pos.getX(), pos.getZ());
    }

    @Override public @NotNull BlockState getBlockState(BlockPos pos) { return level.getBlockState(pos); }
    @Override public @NotNull FluidState getFluidState(BlockPos pos) { return level.getFluidState(pos); }
    @Override public BlockEntity getBlockEntity(BlockPos pos) { return level.getBlockEntity(pos); }
    @Override public @NotNull LevelLightEngine getLightEngine() { return level.getLightEngine(); }
    @Override public float getShade(Direction dir, boolean shade) { return level.getShade(dir, shade); }
    @Override public int getHeight() { return level.getHeight(); }
    @Override public int getMinBuildHeight() { return level.getMinBuildHeight(); }
}
