package com.pride.pipesnphysics;

import net.minecraft.block.Block;
import net.minecraft.block.state.IBlockState;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.init.SoundEvents;
import net.minecraft.item.ItemBlock;
import net.minecraft.item.ItemStack;
import net.minecraft.util.EnumFacing;
import net.minecraft.util.EnumHand;
import net.minecraft.util.NonNullList;
import net.minecraft.util.SoundCategory;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;
import nl.melonstudios.create.block.BlockFluidPipe;
import nl.melonstudios.create.block.actor.BlockMechanicalPump;
import nl.melonstudios.create.block.fluid.BlockAxisPipe;
import nl.melonstudios.create.block.fluid.BlockFluidValve;
import nl.melonstudios.create.block.fluid.BlockSmartFluidPipe;
import nl.melonstudios.create.init.BlockInit;

import javax.annotation.Nullable;

/**
 * Sneak + right-click a pipe element (pump, valve, smart fluid pipe, pipe) held in hand onto another pipe element to
 * replace it in place, refunding the old block (the original's PipeSwapHandler). The fluid in it stays: contents are
 * kept by position.
 */
public final class PipeSwap {
    private PipeSwap() {}

    public static boolean element(Block b) {
        return b == BlockInit.FLUID_PIPE || b instanceof BlockMechanicalPump || b instanceof BlockFluidValve || b instanceof BlockSmartFluidPipe;
    }

    @Nullable
    public static Block held(ItemStack s) {
        if (!(s.getItem() instanceof ItemBlock)) return null;
        Block b = ((ItemBlock) s.getItem()).getBlock();
        return element(b) ? b : null;
    }

    /** the pipe's run axis at pos (null = a junction, nothing straight to keep) */
    @Nullable
    static EnumFacing.Axis axis(World w, BlockPos pos, IBlockState s) {
        if (s.getBlock() instanceof BlockMechanicalPump) return s.getValue(BlockMechanicalPump.FACING).getAxis();
        if (s.getBlock() instanceof BlockFluidValve) return s.getValue(BlockFluidValve.AXIS);
        if (s.getBlock() instanceof BlockAxisPipe) return s.getValue(BlockAxisPipe.AXIS);
        if (s.getBlock() instanceof BlockFluidPipe) return BlockFluidPipe.straightAxis(w, pos);
        return null;
    }

    /** what the swap would place (null = no swap) */
    @Nullable
    public static IBlockState result(World w, BlockPos pos, Block with, EnumFacing hitFace, EntityPlayer player) {
        IBlockState old = w.getBlockState(pos);
        if (!element(old.getBlock()) || old.getBlock() == with || with == null) return null;
        EnumFacing.Axis a = axis(w, pos, old);
        if (with == BlockInit.FLUID_PIPE) return with.getDefaultState();
        if (a == null) return null;
        if (with instanceof BlockMechanicalPump) {
            EnumFacing f = old.getBlock() instanceof BlockMechanicalPump ? old.getValue(BlockMechanicalPump.FACING) : null;
            if (f == null) {
                EnumFacing look = EnumFacing.getFacingFromVector((float) player.getLookVec().x, (float) player.getLookVec().y, (float) player.getLookVec().z);
                f = look.getAxis() == a ? look : EnumFacing.getFacingFromAxis(EnumFacing.AxisDirection.POSITIVE, a);
            }
            return with.getDefaultState().withProperty(BlockMechanicalPump.FACING, f);
        }
        if (with instanceof BlockFluidValve) return with.getDefaultState().withProperty(BlockFluidValve.AXIS, a).withProperty(BlockFluidValve.OPEN, true);
        if (with instanceof BlockAxisPipe) return with.getDefaultState().withProperty(BlockAxisPipe.AXIS, a);
        return null;
    }

    static void swap(EntityPlayer player, BlockPos pos, EnumFacing face, EnumHand hand) {
        World w = player.world;
        if (player.getDistanceSq(pos) > 64 || !w.isBlockLoaded(pos) || !player.isSneaking()) return;
        ItemStack held = player.getHeldItem(hand);
        Block with = held(held);
        IBlockState next = result(w, pos, with, face, player);
        if (next == null || !player.canPlayerEdit(pos, face, held)) return;
        IBlockState old = w.getBlockState(pos);
        if (!player.capabilities.isCreativeMode) {
            NonNullList<ItemStack> drops = NonNullList.create();
            old.getBlock().getDrops(drops, w, pos, old, 0);
            for (ItemStack d : drops) if (!player.inventory.addItemStackToInventory(d)) player.dropItem(d, false);
            held.shrink(1);
        }
        Store.Cell keep = Store.of(w).peek(pos.toLong());
        Store.Cell copy = null;
        if (keep != null && !keep.empty()) { copy = new Store.Cell(); copy.fluid = keep.fluid; copy.amount = keep.amount; }
        w.setBlockState(pos, next, 3);
        if (copy != null) { Store.Cell c = Store.of(w).get(pos.toLong()); c.fluid = copy.fluid; c.amount = copy.amount; }
        if (next.getBlock() instanceof BlockFluidValve) Valves.placed(w, pos);
        PipesNPhysics.newPipe(w, pos, true);
        w.playSound(null, pos, SoundEvents.BLOCK_METAL_PLACE, SoundCategory.BLOCKS, 1, 0.9F);
        Engine.markChanged(w, pos);
    }
}
