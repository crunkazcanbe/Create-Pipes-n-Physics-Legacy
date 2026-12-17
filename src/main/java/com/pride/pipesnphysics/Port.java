package com.pride.pipesnphysics;

import net.minecraft.block.Block;
import net.minecraft.block.BlockLiquid;
import net.minecraft.block.state.IBlockState;
import net.minecraft.init.Blocks;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.EnumFacing;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;
import net.minecraftforge.fluids.Fluid;
import net.minecraftforge.fluids.FluidRegistry;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.fluids.IFluidBlock;
import net.minecraftforge.fluids.capability.CapabilityFluidHandler;
import net.minecraftforge.fluids.capability.IFluidHandler;
import net.minecraftforge.fluids.capability.IFluidTankProperties;
import nl.melonstudios.create.tileentity.TileEntityFluidTank;
import nl.melonstudios.create.tileentity.actor.TileEntityHosePulley;

import javax.annotation.Nullable;
import java.util.List;

/**
 * Where a pipe meets something that holds fluid (the original's boundary nodes): a Create tank (a free surface the
 * engine reads), another machine, a Hose Pulley's fluid body, or the world itself through an open pipe end. Heights are
 * in "elevation" space: world y for liquids, -y for gases (which collect at the top and rise).
 */
public final class Port {
    public static final int TANK = 0, HANDLER = 1, BODY = 2, OPEN = 3, SINK = 4;
    public final int kind;
    /** the pipe cell it hangs on (-1 = a pump / valve side) */
    public int cell = -1;
    public final BlockPos at;
    /** from the pipe (or pump) toward the port block */
    public final EnumFacing face;
    /** y of the pipe / pump block the opening belongs to */
    public final int cy;

    // refreshed every tick
    @Nullable public Fluid fluid;
    public double amount, capacity, surfaceY;
    @Nullable IFluidHandler handler;
    private double carry;
    /** last tick: mB that went into the pipes (+) or out of them (-) through this port */
    public double moved;
    public boolean sinkFull, belowOpening;

    public Port(int kind, BlockPos at, EnumFacing face, int cy) { this.kind = kind; this.at = at; this.face = face; this.cy = cy; }

    /** what (if anything) sits at 'at' seen from a pipe / pump at at.offset(face.opposite) */
    @Nullable
    public static Port find(World w, BlockPos from, EnumFacing face, boolean openEnd) {
        BlockPos at = from.offset(face);
        if (!w.isBlockLoaded(at)) return null;
        IBlockState s = w.getBlockState(at);
        String id = String.valueOf(s.getBlock().getRegistryName());
        if (contains(PnpConfig.behaviors.ignoreFluidHandler, id)) return null;
        TileEntity te = w.getTileEntity(at);
        if (te != null && te.hasCapability(CapabilityFluidHandler.FLUID_HANDLER_CAPABILITY, face.getOpposite())) {
            int kind = te instanceof TileEntityFluidTank || contains(PnpConfig.behaviors.reservoirs, id) ? TANK
                    : te instanceof TileEntityHosePulley ? BODY
                    : contains(PnpConfig.behaviors.sinkOnly, id) ? SINK : HANDLER;
            return new Port(kind, at, face, from.getY());
        }
        if (openEnd) return new Port(OPEN, at, face, from.getY());
        return null;
    }

    static boolean contains(String[] l, String id) {
        for (String s : l) if (s.equals(id)) return true;
        return false;
    }

    /** the opening's lowest point in elevation space for this fluid */
    public double lo(boolean gas) {
        double ylo, yhi;
        if (this.face == EnumFacing.DOWN) ylo = yhi = this.cy;
        else if (this.face == EnumFacing.UP) ylo = yhi = this.cy + 1;
        else { ylo = this.cy + 0.25; yhi = this.cy + 0.75; }
        return gas ? -yhi : ylo;
    }

    /** read the far side for this tick */
    public void refresh(World w) {
        this.moved = 0;
        this.handler = null;
        this.fluid = null;
        this.amount = 0;
        this.capacity = 0;
        this.sinkFull = false;
        if (!w.isBlockLoaded(this.at)) return;
        if (this.kind == OPEN) { this.refreshOpen(w); return; }
        TileEntity te = w.getTileEntity(this.at);
        if (te == null) return;
        IFluidHandler h = te.getCapability(CapabilityFluidHandler.FLUID_HANDLER_CAPABILITY, this.face.getOpposite());
        if (h == null) return;
        this.handler = h;
        for (IFluidTankProperties p : h.getTankProperties()) {
            FluidStack c = p.getContents();
            if (c != null && c.amount > 0) { if (this.fluid == null) this.fluid = c.getFluid(); if (c.getFluid() == this.fluid) this.amount += c.amount; }
            this.capacity += p.getCapacity();
        }
        if (te instanceof TileEntityFluidTank) {
            List<List<TileEntityFluidTank>> layers = ((TileEntityFluidTank) te).layers();
            int y0 = layers.isEmpty() ? this.at.getY() : layers.get(0).get(0).getPos().getY();
            int hgt = Math.max(1, layers.size());
            double fill = this.capacity <= 0 ? 0 : this.amount / this.capacity;
            this.surfaceY = y0 + fill * hgt;
            this.top = y0 + hgt; this.bottom = y0;
        } else if (te instanceof TileEntityHosePulley) {
            BlockPos tip = ((TileEntityHosePulley) te).tip();
            this.bottom = this.top = this.surfaceY = tip == null ? this.at.getY() : tip.getY() + 1;
        } else {
            double fill = this.capacity <= 0 ? 0 : this.amount / this.capacity;
            this.bottom = this.at.getY(); this.top = this.bottom + 1;
            this.surfaceY = this.bottom + fill;
        }
    }

    double top, bottom;

    /** free surface in elevation space (a gas fills its tank from the top) */
    public double surface(boolean gas) {
        if (!gas) return this.surfaceY;
        return -this.top + (this.surfaceY - this.bottom);
    }

    // ---------------------------------------------------------------- open pipe ends (Create's OpenEndedPipe)

    @Nullable public Fluid worldFluid;
    public boolean worldSource;
    public double worldSurface;

    private void refreshOpen(World w) {
        this.worldFluid = fluidAt(w, this.at);
        this.worldSource = this.worldFluid != null && isSource(w, this.at);
        this.worldSurface = this.at.getY();
        if (this.worldFluid != null) {
            BlockPos p = this.at;
            for (int i = 0; i < 32 && fluidAt(w, p.up()) == this.worldFluid; i++) p = p.up();
            IBlockState s = w.getBlockState(p);
            double h = s.getBlock() instanceof BlockLiquid ? 1 - BlockLiquid.getLiquidHeightPercent(s.getValue(BlockLiquid.LEVEL)) : 0.9;
            this.worldSurface = p.getY() + h;
            this.fluid = this.worldFluid;
            this.amount = this.worldSource ? 1000 : 0;
        }
    }

    @Nullable
    public static Fluid fluidAt(World w, BlockPos p) {
        if (!w.isBlockLoaded(p)) return null;
        IBlockState s = w.getBlockState(p);
        Block b = s.getBlock();
        if (b == Blocks.WATER || b == Blocks.FLOWING_WATER) return FluidRegistry.WATER;
        if (b == Blocks.LAVA || b == Blocks.FLOWING_LAVA) return FluidRegistry.LAVA;
        if (b instanceof IFluidBlock) return ((IFluidBlock) b).getFluid();
        return null;
    }

    public static boolean isSource(World w, BlockPos p) {
        IBlockState s = w.getBlockState(p);
        if (s.getBlock() instanceof BlockLiquid) return s.getValue(BlockLiquid.LEVEL) == 0;
        if (s.getBlock() instanceof IFluidBlock) return ((IFluidBlock) s.getBlock()).canDrain(w, p);
        return false;
    }

    // ---------------------------------------------------------------- moving fluid

    /** mB this port can hand to the pipes now (of the pipe side's fluid, null = any) */
    public double supply(@Nullable Fluid want) {
        if (this.fluid == null || (want != null && want != this.fluid)) return 0;
        if (this.kind == SINK) return 0;
        if (this.kind == OPEN) return this.worldSource && PnpConfig.behaviors.enableOpenEndIntake ? 1000 : 0;
        if (this.handler == null) return 0;
        FluidStack d = this.handler.drain(new FluidStack(this.fluid, Integer.MAX_VALUE / 2), false);
        return d == null ? 0 : d.amount;
    }

    /** mB of this fluid it can take now */
    public double space(World w, Fluid f, Engine e) {
        if (f == null) return 0;
        if (this.kind == OPEN) return e.openSpace(w, this, f);
        if (this.handler == null) return 0;
        return this.handler.fill(new FluidStack(f, Integer.MAX_VALUE / 2), false);
    }

    /** source head: the surface it pushes with, NaN = it cannot feed the pipe through this opening right now */
    public double headSource(Fluid pipeFluid, boolean pumpPull) {
        Fluid f = this.fluid;
        if (f == null || (pipeFluid != null && pipeFluid != f) || this.kind == SINK) return Double.NaN;
        boolean gas = Props.gas(f);
        if (this.kind == OPEN) {
            if (!this.worldSource || !PnpConfig.behaviors.enableOpenEndIntake) return Double.NaN;
            return gas ? -this.at.getY() : this.worldSurface;
        }
        if (this.kind == BODY) return gas ? -this.surfaceY : this.surfaceY;
        if (this.kind == HANDLER && PnpConfig.behaviors.autoDetectRelayHandlers && !(this.capacity > 0)) return Double.NaN;
        double s = this.surface(gas), lo = this.lo(gas);
        this.belowOpening = s <= lo + 1e-4;
        if (this.belowOpening && !(pumpPull && PnpConfig.behaviors.pumpDrainAnyLevel)) return Double.NaN;
        return Math.max(s, lo);
    }

    /** sink head: what the pipe must stand above to pour in; NaN = cannot take this fluid */
    public double headSink(Fluid f) {
        if (f == null) return Double.NaN;
        boolean gas = Props.gas(f);
        if (this.kind == OPEN) return this.lo(gas);
        if (this.kind == BODY) return gas ? -(this.surfaceY - 1) : this.surfaceY - 1;
        return Math.max(this.surface(gas), this.lo(gas));
    }

    /** drain up to 'want' mB, returns what came out (fractions are carried over) */
    public double take(World w, Engine e, double want) {
        if (want <= 0 || this.fluid == null) return 0;
        if (this.kind == OPEN) return e.openTake(w, this, want);
        if (this.handler == null) return 0;
        double total = want + this.carry;
        int whole = (int) Math.floor(total);
        if (whole <= 0) { this.carry = total; this.moved += want; return want; }
        FluidStack d = this.handler.drain(new FluidStack(this.fluid, whole), true);
        int got = d == null ? 0 : d.amount;
        if (got < whole) { this.carry = 0; this.moved += got; return got; }
        this.carry = total - whole;
        this.moved += want;
        return want;
    }

    /** fill up to 'amt' mB of f, returns what went in */
    public double give(World w, Engine e, Fluid f, double amt) {
        if (amt <= 0 || f == null) return 0;
        if (this.kind == OPEN) return e.openGive(w, this, f, amt);
        if (this.handler == null) return 0;
        double total = amt + this.carry;
        int whole = (int) Math.floor(total);
        if (whole <= 0) { this.carry = total; this.moved -= amt; return amt; }
        int put = this.handler.fill(new FluidStack(f, whole), true);
        if (put < whole) { this.carry = 0; this.moved -= put; this.sinkFull = true; return put; }
        this.carry = total - whole;
        this.moved -= amt;
        if (this.fluid == null) this.fluid = f;
        return amt;
    }
}
