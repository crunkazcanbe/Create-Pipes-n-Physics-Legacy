package com.pride.pipesnphysics;

import net.minecraft.util.EnumFacing;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;
import net.minecraftforge.fluids.Fluid;

import javax.annotation.Nullable;

/**
 * Something that sits BETWEEN two pipe networks and moves fluid across: a Mechanical Pump (head + flow from its RPM,
 * the original's pump curve), a pump running backwards as a turbine, or a throttled / one-way Fluid Valve. Each side is
 * either a pipe cell of a network or a port (a tank / machine / open water the block touches directly).
 */
public final class Link {
    public static final class Side {
        @Nullable final Net net; final int cell; @Nullable final Port port;
        Side(@Nullable Net net, int cell, @Nullable Port port) { this.net = net; this.cell = cell; this.port = port; }

        @Nullable Fluid fluid() {
            if (this.net != null) return this.net.C[this.cell].empty() ? null : this.net.C[this.cell].fluid;
            return this.port == null ? null : this.port.fluid;
        }

        /** head on this side for fluid f (NaN = nothing there to push against / draw from) */
        double head(Fluid f, boolean drawing) {
            if (this.net != null) return this.net.sideHead(this.cell, f);
            if (this.port == null) return Double.NaN;
            return drawing ? this.port.headSource(f, true) : this.port.headSink(f);
        }

        double available(World w, Fluid f) {
            if (this.net != null) {
                Store.Cell c = this.net.C[this.cell];
                if (c.empty() || c.fluid != f) return 0;
                boolean member = this.net.region[this.cell] >= 0;
                return member ? Math.min(c.amount, this.net.cap() * 0.5) : c.amount;
            }
            return this.port == null ? 0 : this.port.supply(f);
        }

        double space(World w, Engine e, Fluid f) {
            if (this.net != null) {
                if (!this.net.accepts(this.cell, f)) return 0;
                Store.Cell c = this.net.C[this.cell];
                boolean member = this.net.region[this.cell] >= 0;
                return Math.max(0, member ? this.net.cap() * 1.25 - c.amount : this.net.cap() - c.amount);
            }
            return this.port == null ? 0 : this.port.space(w, f, e);
        }

        double take(World w, Engine e, double amt) {
            if (this.net != null) {
                Store.Cell c = this.net.C[this.cell];
                double d = Math.min(amt, c.amount);
                c.amount -= d;
                if (c.amount < 0.001) c.clear();
                if (this.net.region[this.cell] < 0) this.net.flow[this.cell] += d / 2;   // a full region counts its whole throughput itself
                this.net.linked = true;
                return d;
            }
            return this.port == null ? 0 : this.port.take(w, e, amt);
        }

        double give(World w, Engine e, Fluid f, double amt) {
            if (this.net != null) {
                Store.Cell c = this.net.C[this.cell];
                if (c.empty()) c.fluid = f;
                c.amount += amt;
                if (this.press) this.net.pumpFedTick = w.getTotalWorldTime();   // a pumped line fills like a plug, it does not trickle
                if (this.net.region[this.cell] < 0) this.net.flow[this.cell] += amt / 2;
                this.net.linked = true;
                return amt;
            }
            return this.port == null ? 0 : this.port.give(w, e, f, amt);
        }

        boolean press;

        BlockPos pos() { return this.net != null ? BlockPos.fromLong(this.net.P[this.cell]) : this.port != null ? this.port.at : BlockPos.ORIGIN; }
    }

    // what the last tick did (goggles, display links, turbine sampling)
    public double flow, lift, headCap, maxFlow;
    public int limiter;           // 0 none (at capacity), 1 lift, 2 pipe run, 3 supply
    public int state;             // see S_*
    public Fluid fluid;
    public double q;              // damped flow, A -> B positive
    public double supplyHead = Double.NaN;
    public static final int S_OK = 0, S_STARVED = 1, S_NO_OUTPUT = 2, S_NO_HEAD = 3, S_OFF = 4, S_FALL = 5, S_SHUT = 6, S_CHECK = 7, S_FULL = 8;

    /** move fluid from a to b along a pump curve (head hp blocks, free flow fmax mB/t); returns mB moved */
    double pump(World w, Engine e, @Nullable Side a, @Nullable Side b, double hp, double fmax, double pumpZ) {
        this.headCap = hp; this.maxFlow = fmax;
        if (b == null) { this.state = S_NO_OUTPUT; this.flow = 0; return 0; }
        if (a == null) { this.state = S_STARVED; this.flow = 0; return 0; }
        Fluid f = a.fluid();
        // the pump pulls on its intake line: a dry line only a little (priming), a full one up to the suction limit
        if (a.net != null) {
            boolean primed = a.net.full(a.cell);
            double s = primed ? Math.min(PnpConfig.flowScaling.suctionLimitBlocks, hp) : hp * PnpConfig.flowScaling.pumpPullHeadFraction;
            long now = w.getTotalWorldTime();
            if (a.net.suctionTick != now) { a.net.suctionTick = now; a.net.suction = 0; }
            a.net.suction = Math.max(a.net.suction, s);
            a.net.linked = true;
            a.net.asleep = false;
        }
        if (b.net != null) { b.net.linked = true; b.net.asleep = false; }
        long now = w.getTotalWorldTime();
        for (Side x : new Side[]{a, b}) if (x.net != null) { x.net.feeder = this; x.net.feederTick = now; }
        if (f == null) { this.state = S_STARVED; this.flow = 0; this.q *= 0.5; return 0; }
        this.fluid = f;
        if (b.net != null && !PnpConfig.flowScaling.allowMixedPipeFluids && b.net.fluid != null && b.net.fluid != f) { this.state = S_FULL; this.flow = 0; return 0; }
        double ha = a.head(f, true), hb = b.head(f, false);
        if (Double.isNaN(ha)) { this.state = S_STARVED; this.flow = 0; return 0; }
        if (Double.isNaN(hb)) hb = pumpZ;
        if (hb > 4000) {   // the line ahead is shut / full: the pump stands at its shut-off head, holding pressure
            if (b.net != null) { b.net.reach = ha + hp; b.net.reachTick = now; }
            this.supplyHead = ha; this.lift = hp; this.q = 0; this.flow = 0; this.state = S_FULL;
            return 0;
        }
        if (b.net != null) { b.net.reach = ha + hp; b.net.reachTick = now; }
        this.supplyHead = ha;
        this.lift = hb - ha;
        double ideal = this.lift <= 0 ? fmax : fmax * Math.max(0, 1 - this.lift / Math.max(1e-6, hp));
        this.q = this.q * 0.5 + ideal * 0.5;
        if (ideal <= 0 && this.q < 0.05) this.q = 0;
        double m = Math.min(this.q, Math.min(PnpConfig.flowScaling.maxFlowPerEndpoint, a.available(w, f)));
        double sp = b.space(w, e, f);
        this.limiter = 0;
        if (this.lift > 0 && ideal < fmax * 0.98) this.limiter = 1;
        if (sp < m) { m = sp; this.limiter = 2; }
        if (a.available(w, f) < this.q) this.limiter = 3;
        if (m <= 0.0001) {
            this.flow = 0;
            this.state = ideal <= 0 ? S_NO_HEAD : sp <= 0 ? S_FULL : S_STARVED;
            return 0;
        }
        double got = a.take(w, e, m);
        b.press = true;
        double put = b.give(w, e, f, got);
        b.press = false;
        if (put < got) a.give(w, e, f, got - put);
        this.flow = put;
        this.state = S_OK;
        return put;
    }

    /**
     * Passive flow from the higher side to the lower one through a restriction (valve: conductance g, no fall needed;
     * turbine: needs 'rated' blocks of fall and swallows at most 'cap'). allowed: +1 only a->b, -1 only b->a, 0 both.
     */
    double passive(World w, Engine e, @Nullable Side a, @Nullable Side b, double g, double rated, double cap, int allowed) {
        this.flow = 0;
        long now = w.getTotalWorldTime();
        for (Side x : new Side[]{a, b}) if (x != null && x.net != null) { x.net.feeder = this; x.net.feederTick = now; }
        if (a == null || b == null) { this.state = S_NO_OUTPUT; this.q = 0; return 0; }
        Fluid f = a.fluid() != null ? a.fluid() : b.fluid();
        if (f == null) { this.state = S_STARVED; this.q = 0; return 0; }
        this.fluid = f;
        if (a.net != null) { a.net.linked |= this.q != 0; }
        if (b.net != null) { b.net.linked |= this.q != 0; }
        double ha = a.head(f, true), hb = b.head(f, true);
        double haK = a.head(f, false), hbK = b.head(f, false);
        double dAB = Double.isNaN(ha) || Double.isNaN(hbK) ? Double.NaN : ha - hbK;
        double dBA = Double.isNaN(hb) || Double.isNaN(haK) ? Double.NaN : hb - haK;
        this.lift = Double.isNaN(dAB) ? (Double.isNaN(dBA) ? 0 : dBA) : Double.isNaN(dBA) ? dAB : Math.max(dAB, dBA);
        double target = 0;
        this.state = S_OK;
        if (!Double.isNaN(dAB) && dAB > rated) target = Math.min(cap, g * (dAB - rated));
        else if (!Double.isNaN(dBA) && dBA > rated) target = -Math.min(cap, g * (dBA - rated));
        else if (rated > 0) this.state = S_FALL;
        if (allowed > 0 && target < 0 || allowed < 0 && target > 0) { target = 0; this.state = S_CHECK; }
        this.q = this.q * 0.5 + target * 0.5;
        if (Math.abs(target) < 1e-4 && Math.abs(this.q) < 0.05) this.q = 0;
        if (this.q == 0) return 0;
        Side from = this.q > 0 ? a : b, to = this.q > 0 ? b : a;
        Fluid ff = from.fluid();
        if (ff == null) { this.state = S_STARVED; return 0; }
        double m = Math.min(Math.abs(this.q), Math.min(PnpConfig.flowScaling.maxFlowPerEndpoint, from.available(w, ff)));
        m = Math.min(m, to.space(w, e, ff));
        if (m <= 0.0001) { this.state = S_FULL; return 0; }
        if (from.net != null) { from.net.linked = true; from.net.asleep = false; }
        if (to.net != null) { to.net.linked = true; to.net.asleep = false; }
        double got = from.take(w, e, m);
        double put = to.give(w, e, ff, got);
        if (put < got) from.give(w, e, ff, got - put);
        this.flow = put;
        return this.q > 0 ? put : -put;
    }

    static EnumFacing.AxisDirection sign(EnumFacing f) { return f.getAxisDirection(); }
}
