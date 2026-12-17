package com.pride.pipesnphysics;

import net.minecraft.block.state.IBlockState;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.util.EnumFacing;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.text.TextComponentTranslation;
import net.minecraft.util.text.TextFormatting;
import net.minecraft.world.World;
import net.minecraftforge.fluids.Fluid;
import nl.melonstudios.create.block.fluid.BlockFluidValve;
import nl.melonstudios.create.legacyplus.BlockValveHandle;
import nl.melonstudios.create.tileentity.fluid.TileEntityFluidValve;
import nl.melonstudios.create.util.SubInteractionBox;

import java.util.*;

/**
 * The Fluid Valve under the engine (the original's ValveThrottle + ValveDirectionBehaviour): the shaft cranks a 0-90
 * degree throttle that HOLDS where it stops (a Valve Handle turns it a set angle per use), the opening curve maps that
 * to a share of the flow, and a dial on its side makes it one-way (a check valve). A new valve starts fully open.
 */
public final class Valves implements TileEntityFluidValve.Engine {
    public static final int BOTH = 0, FORWARD = 1, REVERSE = 2;
    private static final Map<TileEntityFluidValve, Object[]> BOXES = new WeakHashMap<>();

    public static int dir(TileEntityFluidValve v) { return PnpConfig.valves.enableValveOneWay ? v.addonData.getInteger("Dir") : BOTH; }

    /** share of the flow let through at this pointer (0 shut .. 1 open) */
    public static double opening(TileEntityFluidValve v) {
        double p = Math.max(0, Math.min(1, v.pointer));
        if (!PnpConfig.valves.enableValveThrottle) return p > 0 ? 1 : 0;
        switch (PnpConfig.valves.valveCharacteristic.toUpperCase(Locale.ROOT)) {
            case "EQUAL_PERCENTAGE": return p <= 0 ? 0 : Math.pow(30, p - 1);
            case "QUICK_OPENING": return Math.sqrt(p);
            default: return p;
        }
    }

    /** sits between networks (throttled or one-way); a shut valve is no link at all, an open two-way one is pipe */
    public static boolean isLink(TileEntityFluidValve v) {
        if (!PnpConfig.enableEngine || v.pointer <= 0.0005) return false;
        return dir(v) != BOTH || (PnpConfig.valves.enableValveThrottle && v.pointer < 0.999);
    }

    /** the dial sits on the side that is neither the pipe, the shaft nor the handle */
    public static EnumFacing dialSide(IBlockState s) {
        return s.getValue(BlockFluidValve.AXIS) == EnumFacing.Axis.X ? EnumFacing.SOUTH : EnumFacing.EAST;
    }

    /** "forward" = toward the positive end of the valve's axis */
    public static EnumFacing forward(IBlockState s) {
        return EnumFacing.getFacingFromAxis(EnumFacing.AxisDirection.POSITIVE, s.getValue(BlockFluidValve.AXIS));
    }

    @Override
    public boolean tick(TileEntityFluidValve v) {
        if (!PnpConfig.enableEngine || !PnpConfig.valves.enableValveThrottle) return false;
        World w = v.getWorld();
        IBlockState s = w.getBlockState(v.getPos());
        if (!(s.getBlock() instanceof BlockFluidValve)) return true;
        v.prevPointer = v.pointer;
        // a Valve Handle turns the valve by exactly its set angle (the original applies the handle's intent, not its
        // timed kinetic burst, which lands a tick or two short); any other shaft cranks it by the degrees it turns
        net.minecraft.tileentity.TileEntity h = w.getTileEntity(v.getPos().offset(BlockFluidValve.shaftSide(s)));
        BlockValveHandle.TE handle = h instanceof BlockValveHandle.TE && (((BlockValveHandle.TE) h).inUse > 0 || ((BlockValveHandle.TE) h).cooldown > 0) ? (BlockValveHandle.TE) h : null;
        if (handle == null) v.pointer = Math.max(0, Math.min(1, v.pointer + v.getSpeed() * 0.3F / 90F));   // RPM -> degrees per tick, over the 90 degree travel
        else if (!w.isRemote && v.getSpeed() != 0 && handle.targetAngle != v.addonData.getInteger("HandleAt")) {
            v.pointer = Math.max(0, Math.min(1, v.pointer + Math.signum(v.getSpeed()) * Math.abs(handle.targetAngle - handle.startAngle) / 90F));
            v.addonData.setInteger("HandleAt", handle.targetAngle);
        }
        if (w.isRemote) return true;
        boolean link = isLink(v);
        if (link != v.addonData.getBoolean("Link")) {
            v.addonData.setBoolean("Link", link);
            Engine.markChanged(w, v.getPos());
        }
        boolean open = v.pointer > 0.0005;
        if (open != s.getValue(BlockFluidValve.OPEN)) w.setBlockState(v.getPos(), s.withProperty(BlockFluidValve.OPEN, open), 3);
        float synced = v.addonData.getFloat("Sent");
        if (Math.abs(synced - v.pointer) > 0.02F || (v.pointer != synced && (v.pointer == 0 || v.pointer == 1))) {
            v.addonData.setFloat("Sent", v.pointer);
            v.markDirty();
            v.sync();
        }
        if (link) Engine.of(w).link(v);
        return true;
    }

    @Override
    @SuppressWarnings("unchecked")
    public Collection<SubInteractionBox> boxes(TileEntityFluidValve v) {
        if (v.getWorld() == null || !PnpConfig.valves.enableValveOneWay) return Collections.emptyList();
        IBlockState s = v.getWorld().getBlockState(v.getPos());
        if (!(s.getBlock() instanceof BlockFluidValve)) return Collections.emptyList();
        EnumFacing side = dialSide(s);
        Object[] c = BOXES.get(v);
        if (c != null && c[0] == side) return (List<SubInteractionBox>) c[1];
        List<SubInteractionBox> l = Collections.singletonList(SubInteractionBox.Helper.createCenteredSide(side, 0.4F, (player, sneaking, held, direction) -> {
            if (!SubInteractionBox.Helper.basicScrollRequirements(held, sneaking)) return false;
            int d = Math.floorMod(dir(v) + (direction > 0 ? 1 : -1), 3);
            v.addonData.setInteger("Dir", d);
            v.markDirty();
            v.sync();
            if (player != null && !v.getWorld().isRemote) say(player, d, s);
            Engine.markChanged(v.getWorld(), v.getPos());
            return true;
        }));
        BOXES.put(v, new Object[]{side, l});
        return l;
    }

    static void say(EntityPlayer player, int d, IBlockState s) {
        EnumFacing f = d == REVERSE ? forward(s).getOpposite() : forward(s);
        TextComponentTranslation t = d == BOTH ? new TextComponentTranslation("pipesnphysics.gui.valve.direction.both_ways")
                : new TextComponentTranslation("pipesnphysics.gui.valve.direction.one_way", new TextComponentTranslation("pipesnphysics.direction." + f.getName()));
        player.sendStatusMessage(new TextComponentTranslation("pipesnphysics.gui.valve.flow_direction").appendText(": ").appendSibling(t)
                .setStyle(new net.minecraft.util.text.Style().setColor(TextFormatting.GOLD)), true);
    }

    /** a freshly placed valve starts fully open (the original's throttle mode) */
    public static void placed(World w, BlockPos pos) {
        net.minecraft.tileentity.TileEntity te = w.getTileEntity(pos);
        if (!(te instanceof TileEntityFluidValve) || !PnpConfig.enableEngine || !PnpConfig.valves.enableValveThrottle) return;
        TileEntityFluidValve v = (TileEntityFluidValve) te;
        v.pointer = v.prevPointer = 1;
        v.addonData.setBoolean("Init", true);
        v.markDirty();
        IBlockState s = w.getBlockState(pos);
        if (s.getBlock() instanceof BlockFluidValve && !s.getValue(BlockFluidValve.OPEN)) w.setBlockState(pos, s.withProperty(BlockFluidValve.OPEN, true), 3);
        v.sync();
    }

    static void run(Engine e, TileEntityFluidValve v) {
        World w = v.getWorld();
        IBlockState s = w.getBlockState(v.getPos());
        if (!(s.getBlock() instanceof BlockFluidValve)) return;
        BlockPos pos = v.getPos();
        EnumFacing fwd = forward(s);
        Link L = e.linkState(pos);
        Link.Side a = e.side(pos, fwd.getOpposite()), b = e.side(pos, fwd);
        Fluid f = a != null && a.fluid() != null ? a.fluid() : b != null ? b.fluid() : null;
        double g = PnpConfig.flowScaling.pipeConductance * Props.flowFactor(w, f) * opening(v) / 2;
        int d = dir(v);
        L.passive(w, e, a, b, g, 0, Math.min(PnpConfig.flowScaling.maxFlowPerEndpoint, PnpConfig.flowScaling.pipeVolumePerCell),
                d == FORWARD ? 1 : d == REVERSE ? -1 : 0);
    }
}
