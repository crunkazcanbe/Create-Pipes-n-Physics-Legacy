package com.pride.pipesnphysics;

import net.minecraft.block.state.IBlockState;
import net.minecraft.util.EnumFacing;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;
import net.minecraftforge.fluids.Fluid;
import nl.melonstudios.create.block.actor.BlockMechanicalPump;
import nl.melonstudios.create.tileentity.actor.TileEntityMechanicalPump;

import javax.annotation.Nullable;

/**
 * The pipes a pump can reach (the original's PumpRangeProbe): on the push side everything above the supply surface up
 * to supply + head; on the pull side down to the drawable floor (pump - suction). Each cell carries the share of the
 * reach left there and, where the limit runs through the pipe, the height the paint is cut at.
 */
public final class Reach {
    private Reach() {}

    @Nullable
    static PnpNet.Range of(World w, TileEntityMechanicalPump p) {
        Engine e = Engine.peek(w);
        if (e == null) return null;
        IBlockState s = w.getBlockState(p.getPos());
        if (!(s.getBlock() instanceof BlockMechanicalPump)) return null;
        EnumFacing out = s.getValue(BlockMechanicalPump.FACING);
        float speed = Math.abs(p.getSpeed());
        double hp = speed * PnpConfig.flowScaling.pumpHeadPerRpm;
        PnpNet.Range r = new PnpNet.Range();
        r.pump = p.getPos().toLong();
        if (hp <= 0) return r;
        Link L = e.peekLink(p.getPos());
        double supply = L != null && !Double.isNaN(L.supplyHead) ? L.supplyHead : p.getPos().getY() + 0.5;
        double ceiling = supply + hp;
        BlockPos o = p.getPos().offset(out);
        Net n = e.netAt(o) != null ? e.netAt(o) : null;
        if (n != null) for (int i = 0; i < n.n; i++) {
            Fluid f = n.C[i].empty() ? null : n.C[i].fluid;
            if (Props.gas(f)) continue;
            double bottom = n.Y[i], top = bottom + 1;
            if (top <= supply || bottom >= ceiling) continue;
            double share = Math.max(0, Math.min(1, (ceiling - (bottom + 0.5)) / hp));
            r.cells.add(new long[]{n.P[i], Math.round(share * 1000), ceiling < top ? Math.round(ceiling * 1000) : -1});
        }
        double s2 = Math.min(PnpConfig.flowScaling.suctionLimitBlocks, hp), floor = p.getPos().getY() + 0.5 - s2;
        BlockPos in = p.getPos().offset(out.getOpposite());
        Net m = e.netAt(in);
        if (m != null) for (int i = 0; i < m.n; i++) {
            double bottom = m.Y[i], top = bottom + 1;
            if (top <= floor) continue;
            double share = Math.max(0, Math.min(1, ((bottom + 0.5) - floor) / Math.max(0.01, s2)));
            r.cells.add(new long[]{m.P[i], Math.round(share * 1000), floor > bottom ? -Math.round(floor * 1000) - 1 : -1});
        }
        return r;
    }
}
