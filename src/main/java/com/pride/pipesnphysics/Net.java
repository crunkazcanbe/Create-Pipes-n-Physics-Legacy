package com.pride.pipesnphysics;

import net.minecraft.block.state.IBlockState;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.EnumFacing;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;
import net.minecraftforge.fluids.Fluid;
import net.minecraftforge.fluids.FluidStack;
import nl.melonstudios.create.block.BlockFluidPipe;
import nl.melonstudios.create.block.actor.BlockMechanicalPump;
import nl.melonstudios.create.block.fluid.BlockFluidValve;
import nl.melonstudios.create.block.fluid.IPipe;
import nl.melonstudios.create.tileentity.fluid.TileEntityGlassFluidPipe;

import java.util.*;

/**
 * One connected pipe network (the original's Graph + FlowNetwork) and its hydraulics for a tick:
 * <ol>
 * <li>pipes that are FULL form pressurised regions; each region is solved for one head J against everything around it
 * (tank surfaces, open ends, the free surface in a part-filled pipe next to it) with a conductance of
 * pipeConductance / run length, so levels equalise, fluid runs downhill and a primed siphon keeps running;</li>
 * <li>a region whose crest sits more than suctionLimitBlocks above its head breaks there (air break), and so does one
 * that pulls through an opening that has run dry - air gets in;</li>
 * <li>pipes that are not full behave as open channels: fluid falls toward gravity and levels out sideways, it never
 * climbs on its own (an empty pipe over a crest stays empty: a siphon must be primed).</li>
 * </ol>
 * Pumps, turbines and throttled / one-way valves sit BETWEEN networks (see {@link Link}).
 */
public final class Net {
    final Engine engine;
    final World w;
    int n;
    long[] P;
    int[] Y;
    Store.Cell[] C;
    int[][] NB;            // per cell, per face: neighbour cell, -1 none
    boolean[] glass;
    FluidStack[] filter;
    final Map<Long, Integer> index = new HashMap<>();
    final List<Port> ports = new ArrayList<>();
    final List<List<Port>> portsAt = new ArrayList<>();
    /** faces leading into a shut valve (for status) */
    final Set<Long> shutValveFaces = new HashSet<>();
    final Set<Long> linkBlocks = new HashSet<>();
    int fittings;
    boolean dirty, asleep;
    int quiet;
    double sig;

    // per tick
    double[] J;            // region head (NaN = not in a region)
    int[] region;
    double[] flow;         // mB through the cell last tick
    byte[] dir;            // face index + 1 the flow went out through, 0 = none
    int[] airLock;
    boolean[] pressed;     // filled from a region standing above its top this tick: it joins the region next tick
    double suction;        // blocks a pump's intake pulls on this network this tick
    long suctionTick;
    Fluid fluid;           // the network's fluid (first found)
    boolean mixed;
    boolean linked;        // a pump / valve touched it this tick
    Link feeder; long feederTick;
    long pumpFedTick = -1;   // a pump pushed into this network this tick: its pipes fill one after another   // the last pump / valve that worked on it (goggles)
    double reach = Double.NaN; long reachTick;   // highest head a pump feeding it can lift to
    double movedTick;
    /** status notes for goggles: what stopped the flow last */
    int note;
    static final int N_NONE = 0, N_CREST = 1, N_BELOW = 2, N_SINK_FULL = 3, N_SOURCE_DRY = 4, N_OTHER_FLUID = 5, N_HELD = 6;

    Net(Engine e, World w) { this.engine = e; this.w = w; }

    int cap() { return PnpConfig.flowScaling.pipeVolumePerCell; }

    // ------------------------------------------------------------------ building (the original's GraphBuilder)

    static boolean isPipe(IBlockState s) { return s.getBlock() instanceof IPipe; }

    /** walk the pipes from a seed; returns false if the seed is not a usable pipe */
    boolean build(BlockPos seed) {
        IBlockState s0 = this.w.getBlockState(seed);
        if (!isPipe(s0) || this.engine.isLinkValve(this.w, seed, s0)) return false;
        List<BlockPos> cells = new ArrayList<>();
        Deque<BlockPos> todo = new ArrayDeque<>();
        todo.add(seed);
        this.index.put(seed.toLong(), 0);
        cells.add(seed);
        int max = PnpConfig.behaviors.maxNetworkSize;
        while (!todo.isEmpty()) {
            BlockPos p = todo.poll();
            IBlockState s = this.w.getBlockState(p);
            IPipe pipe = (IPipe) s.getBlock();
            for (EnumFacing f : EnumFacing.VALUES) {
                if (!pipe.connectsTowards(this.w, p, s, f)) continue;
                BlockPos q = p.offset(f);
                if (!this.w.isBlockLoaded(q)) continue;
                IBlockState t = this.w.getBlockState(q);
                if (!isPipe(t) || !((IPipe) t.getBlock()).connectsTowards(this.w, q, t, f.getOpposite())) continue;
                if (!pipe.canFlowTowards(this.w, p, s, f) || !((IPipe) t.getBlock()).canFlowTowards(this.w, q, t, f.getOpposite())) continue;
                if (this.engine.isLinkValve(this.w, q, t)) continue;
                if (this.index.containsKey(q.toLong()) || cells.size() >= max) continue;
                this.index.put(q.toLong(), cells.size());
                cells.add(q);
                todo.add(q);
            }
        }
        this.n = cells.size();
        this.P = new long[this.n]; this.Y = new int[this.n]; this.C = new Store.Cell[this.n];
        this.NB = new int[this.n][6]; this.glass = new boolean[this.n]; this.filter = new FluidStack[this.n];
        Store store = Store.of(this.w);
        for (int i = 0; i < this.n; i++) {
            BlockPos p = cells.get(i);
            this.P[i] = p.toLong(); this.Y[i] = p.getY(); this.C[i] = store.get(this.P[i]);
            TileEntity te = this.w.getTileEntity(p);
            this.glass[i] = te instanceof TileEntityGlassFluidPipe;
            IBlockState s = this.w.getBlockState(p);
            IPipe pipe = (IPipe) s.getBlock();
            this.filter[i] = pipe.getFilter(this.w, p);
            this.portsAt.add(new ArrayList<>());
            int links = 0; EnumFacing.Axis ax = null; boolean bend = false;
            EnumFacing open = s.getBlock() instanceof BlockFluidPipe ? BlockFluidPipe.openEnd(this.w, p) : null;
            for (EnumFacing f : EnumFacing.VALUES) {
                this.NB[i][f.getIndex()] = -1;
                if (!pipe.connectsTowards(this.w, p, s, f)) continue;
                BlockPos q = p.offset(f);
                Integer j = this.index.get(q.toLong());
                if (j != null && pipe.canFlowTowards(this.w, p, s, f)) {
                    this.NB[i][f.getIndex()] = j;
                    links++;
                    if (ax != null && ax != f.getAxis()) bend = true;
                    ax = f.getAxis();
                    continue;
                }
                if (!this.w.isBlockLoaded(q)) continue;
                IBlockState t = this.w.getBlockState(q);
                if (t.getBlock() instanceof BlockMechanicalPump || this.engine.isLinkValve(this.w, q, t)) { this.linkBlocks.add(q.toLong()); links++; continue; }
                if (isPipe(t)) {
                    if (((IPipe) t.getBlock()).connectsTowards(this.w, q, t, f.getOpposite())) this.shutValveFaces.add(q.toLong());
                    continue;
                }
                if (!pipe.canFlowTowards(this.w, p, s, f)) continue;
                Port port = Port.find(this.w, p, f, f == open);
                if (port == null) continue;
                // a plain pipe only opens to the world at its open end; other faces need something holding fluid
                port.cell = i;
                this.ports.add(port);
                this.portsAt.get(i).add(port);
                links++;
            }
            if (links > 2 || bend) this.fittings++;
        }
        this.J = new double[this.n]; Arrays.fill(this.J, Double.NaN);
        this.region = new int[this.n];
        this.flow = new double[this.n];
        this.dir = new byte[this.n];
        this.airLock = new int[this.n];
        this.pressed = new boolean[this.n];
        return true;
    }

    // ------------------------------------------------------------------ per-cell helpers

    boolean full(int i) { return this.C[i].amount >= this.cap() * 0.9; }

    boolean gas(int i) { return Props.gas(this.C[i].fluid); }

    /** a cell's bottom in elevation space for a fluid */
    double zb(int i, Fluid f) { return Props.gas(f) ? -(this.Y[i] + 1) : this.Y[i]; }

    /** free-surface head of a part-filled cell (pump suction lowers it) */
    double levelHead(int i, Fluid f) {
        double h = this.zb(i, f) + this.C[i].amount / this.cap();
        if (this.suctionTick == this.w.getTotalWorldTime()) h -= this.suction;
        return h;
    }

    /** may fluid f go into cell i? */
    boolean accepts(int i, Fluid f) {
        if (f == null) return false;
        Store.Cell c = this.C[i];
        if (!c.empty() && c.fluid != f) return false;
        if (this.filter[i] != null && this.filter[i].getFluid() != f) return false;
        if (!PnpConfig.flowScaling.allowMixedPipeFluids && this.fluid != null && this.fluid != f && c.empty()) return false;
        return true;
    }

    void move(int from, int to, double m) {
        if (m <= 0) return;
        Store.Cell a = this.C[from], b = this.C[to];
        if (b.empty()) b.fluid = a.fluid;
        a.amount -= m; b.amount += m;
        if (a.amount < 0.001) a.clear();
        this.movedTick += m;
        this.flow[from] += m / 2; this.flow[to] += m / 2;
    }

    int faceTo(int i, int j) {
        for (int f = 0; f < 6; f++) if (this.NB[i][f] == j) return f;
        return -1;
    }

    // ------------------------------------------------------------------ tick

    void prepare() {
        Arrays.fill(this.flow, 0);
        Arrays.fill(this.dir, (byte) 0);
        Arrays.fill(this.pressed, false);
        this.movedTick = 0;
        this.linked = false;
        this.fluid = null; this.mixed = false;
        for (int i = 0; i < this.n; i++) {
            Store.Cell c = this.C[i];
            if (c.empty()) continue;
            if (this.fluid == null) this.fluid = c.fluid; else if (this.fluid != c.fluid) this.mixed = true;
        }
        for (Port p : this.ports) p.refresh(this.w);
    }

    /** regions of full cells (union-find over open edges, same fluid) */
    void regions() {
        int[] parent = this.region;
        for (int i = 0; i < this.n; i++) parent[i] = this.full(i) && this.airLock[i] == 0 ? i : -1;
        for (int i = 0; i < this.n; i++) {
            if (parent[i] < 0) continue;
            for (int f = 0; f < 6; f++) {
                int j = this.NB[i][f];
                if (j < 0 || parent[j] < 0 || this.C[j].fluid != this.C[i].fluid) continue;
                int a = root(parent, i), b = root(parent, j);
                if (a != b) parent[Math.max(a, b)] = Math.min(a, b);
            }
        }
        for (int i = 0; i < this.n; i++) if (parent[i] >= 0) parent[i] = root(parent, i);
    }

    private static int root(int[] p, int i) { while (p[i] != i) { p[i] = p[p[i]]; i = p[i]; } return i; }

    /** the head a link (pump / valve) sees on this side */
    double sideHead(int i, Fluid f) {
        if (this.region[i] >= 0 && !Double.isNaN(this.J[i])) return this.J[i];
        if (this.C[i].empty()) return this.zb(i, f);
        return this.levelHead(i, f);
    }

    void solveRegions() {
        Map<Integer, List<Integer>> groups = new HashMap<>();
        for (int i = 0; i < this.n; i++) if (this.region[i] >= 0) groups.computeIfAbsent(this.region[i], k -> new ArrayList<>()).add(i);
        boolean[] in = new boolean[this.n];
        for (int i = 0; i < this.n; i++) this.J[i] = Double.NaN;
        for (List<Integer> members : groups.values()) {
            for (int i : members) in[i] = true;
            this.solveRegion(members, in);
            for (int i : members) in[i] = false;
        }
    }

    private static final class B {
        double hs = Double.NaN, hk = Double.NaN, sup, spc, g;
        Port port; int cell = -1; int member;
        double q;
        double flow(double J) {
            if (!Double.isNaN(this.hs) && J < this.hs) return Math.min(this.g * (this.hs - J), this.sup);
            if (!Double.isNaN(this.hk) && J > this.hk) return -Math.min(this.g * (J - this.hk), this.spc);
            return 0;
        }
    }

    private void solveRegion(List<Integer> members, boolean[] in) {
        int cap = this.cap();
        Fluid f = this.C[members.get(0)].fluid;
        boolean gas = Props.gas(f);
        double vf = Props.flowFactor(this.w, f);
        int fit = 0;
        for (int i : members) {
            int links = 0; int ax = -1; boolean bend = false;
            for (int k = 0; k < 6; k++) if (this.NB[i][k] >= 0 || !this.portsAt.get(i).isEmpty()) { if (this.NB[i][k] >= 0) { links++; if (ax >= 0 && ax != k / 2) bend = true; ax = k / 2; } }
            if (links > 2 || bend) fit++;
        }
        double L = members.size() + fit * PnpConfig.flowScaling.pipeFittingLength;
        double g = 2 * PnpConfig.flowScaling.pipeConductance * vf / Math.max(1, L);
        double lim = Math.min(PnpConfig.flowScaling.maxFlowPerEndpoint, cap);
        List<B> bs = new ArrayList<>();
        double E = 0;
        int top = members.get(0);
        for (int i : members) {
            E += this.C[i].amount - cap;
            if (this.zb(i, f) > this.zb(top, f)) top = i;
            for (Port p : this.portsAt.get(i)) {
                B b = new B();
                b.port = p; b.member = i; b.g = g;
                b.hs = p.kind == Port.OPEN && this.intakeCooling() ? Double.NaN : p.headSource(this.mixedOk(p.fluid) ? f : null, false);
                if (!Double.isNaN(b.hs)) b.sup = Math.min(lim, p.supply(f));
                b.hk = p.headSink(f);
                if (!Double.isNaN(b.hk)) b.spc = Math.min(lim, p.space(this.w, f, this.engine));
                if (b.sup <= 0) b.hs = Double.NaN;
                if (b.spc <= 0) { if (!Double.isNaN(b.hk) && b.spc <= 0) p.sinkFull = true; b.hk = Double.NaN; }
                bs.add(b);
            }
            int up = gas ? EnumFacing.DOWN.getIndex() : EnumFacing.UP.getIndex();
            for (Port p : this.portsAt.get(i))
                if (p.kind == Port.OPEN && p.worldFluid == null) bs.add(air(i, p.lo(gas) - this.suctionNow(), g));
            for (int k = 0; k < 6; k++) {
                int j = this.NB[i][k];
                if (j < 0 || in[j]) continue;
                if (k == up && !this.full(j)) bs.add(air(i, this.zb(j, f) + this.C[j].amount / cap - this.suctionNow(), g));
                boolean can = this.accepts(j, f) || (!this.C[j].empty() && this.C[j].fluid == f);
                if (!can) { this.note = N_OTHER_FLUID; continue; }
                B b = new B();
                b.cell = j; b.member = i; b.g = g;
                double h = this.C[j].empty() ? this.zb(j, f) - this.suctionNow() : this.levelHead(j, f);
                if (!this.C[j].empty()) { b.hs = h; b.sup = Math.min(lim, this.C[j].amount); }
                if (this.accepts(j, f)) { b.hk = h; b.spc = Math.min(lim, cap * 1.25 - this.C[j].amount); }   // may overfill: it joins the region next tick
                if (b.spc <= 0) b.hk = Double.NaN;
                bs.add(b);
            }
        }
        // solve sum q(J) + E = 0 (q is monotone, decreasing in J) by bisection
        double lo = -4096, hi = 4096;
        for (B b : bs) { if (!Double.isNaN(b.hs)) { lo = Math.min(lo, b.hs - 64); hi = Math.max(hi, b.hs + 64); } if (!Double.isNaN(b.hk)) { lo = Math.min(lo, b.hk - 64); hi = Math.max(hi, b.hk + 64); } }
        double flo = sum(bs, lo) + E, fhi = sum(bs, hi) + E;
        double J;
        if (flo <= 0) J = lo;               // cannot supply what is pulled out: starved
        else if (fhi >= 0) {                // more pushed in than the outlets take this tick
            double sinkTop = Double.NaN;
            for (B b : bs) if (!Double.isNaN(b.hk)) sinkTop = Double.isNaN(sinkTop) ? b.hk : Math.max(sinkTop, b.hk);
            J = Double.isNaN(sinkTop) ? hi : sinkTop + 1;   // no outlet at all: held (shut / full ahead); else pressurised, still finite
        }
        else {
            for (int it = 0; it < 48; it++) {
                double m = (lo + hi) / 2;
                if (sum(bs, m) + E > 0) lo = m; else hi = m;
            }
            J = (lo + hi) / 2;
        }
        double through = 0, out = 0, R = E;
        boolean anyFlow = false;
        for (B b : bs) {
            b.q = b.flow(J);
            if (Math.abs(b.q) < 1e-6) continue;
            double done;
            if (b.q > 0) {
                if (b.cell == -2) { R -= 0; continue; }   // air: nothing arrives, the crest gives up the volume
                done = b.port != null ? b.port.take(this.w, this.engine, b.q) : take(b.cell, b.q);
                through += done;
                this.dir[b.member] = (byte) 0;
            } else {
                done = -(b.port != null ? b.port.give(this.w, this.engine, f, -b.q) : give(b.cell, f, -b.q));
                if (b.cell >= 0 && (J > this.zb(b.cell, f) + 1 || E > 0.01)) this.pressed[b.cell] = true;
                if (b.port != null) this.dir[b.member] = (byte) (b.port.face.getIndex() + 1);
                else this.dir[b.member] = (byte) (this.faceTo(b.member, b.cell) + 1);
                if (b.port != null && b.port.kind == Port.OPEN && done < 0) this.engine.spilled(this, b.member, b.port, f);
            }
            R += done;
            if (done < 0) out -= done;
            anyFlow = true;
        }
        if (J >= hi && E > 0.5) this.note = N_HELD;
        // what neither left nor arrived stays as overpressure (spread) or as a deficit at the crest (air comes in there)
        for (int i : members) this.C[i].amount = cap;
        if (R > 0) for (int i : members) this.C[i].amount += R / members.size();
        else if (R < 0) {
            List<Integer> byTop = new ArrayList<>(members);
            byTop.sort((a, b) -> Double.compare(this.zb(b, f), this.zb(a, f)));
            double left = -R;
            for (int i : byTop) { double d = Math.min(left, cap); this.C[i].amount -= d; left -= d; if (left <= 0) break; }
        }
        through = Math.max(through + Math.max(0, E), out + Math.max(0, -E));   // a pump feeding / drawing on the region counts
        for (int i : members) {
            if (this.C[i].amount < 0.001) this.C[i].clear();
            this.J[i] = J;
            this.flow[i] += through;
        }
        this.movedTick += through;
        if (anyFlow) this.directions(members, bs);
        // air break over the crest: the column cannot hang more than suctionLimit below its head
        double crest = this.zb(top, f) + 0.5;
        if (through > 0.01 && J - crest < -PnpConfig.flowScaling.suctionLimitBlocks) {
            this.airLock[top] = 20;
            this.note = N_CREST;
        }
        // a member standing under tension next to a pipe that holds air: air gets in there and the column breaks
        for (B b : bs) {
            if (b.cell < 0 || this.full(b.cell)) continue;
            if (this.pumpFed()) break;   // a pump keeps the line filled while it pushes (priming)
            if (this.fedElsewhere(b.cell, b.member)) continue;   // another full run or a tank is filling that pipe: no air comes from it
            if (J < this.zb(b.member, f) - 0.05 - this.suctionNow() && this.airLock[b.member] == 0) {
                this.airLock[b.member] = 20;
                if (this.note == N_NONE) this.note = N_CREST;
                break;
            }
        }
        // air gets in through an opening that ran dry while the region still pulls on it
        for (B b : bs) {
            if (b.port == null || b.port.kind == Port.OPEN || b.port.kind == Port.SINK || !b.port.belowOpening) continue;
            if (through > 0.01 && J < b.port.lo(gas) - 0.05) { this.airLock[b.member] = 20; this.note = N_BELOW; }
        }
    }

    private boolean mixedOk(Fluid pf) { return true; }

    /** pipe j touches a full pipe (other than 'except') or a port holding fluid */
    boolean fedElsewhere(int j, int except) {
        for (Port p : this.portsAt.get(j)) if (p.kind != Port.SINK && p.kind != Port.OPEN && (p.fluid == null || p.belowOpening)) return false;   // open to a tank's air space
        for (int k = 0; k < 6; k++) { int m = this.NB[j][k]; if (m >= 0 && m != except && this.full(m)) return true; }
        for (Port p : this.portsAt.get(j)) if (p.fluid != null && !Double.isNaN(p.headSource(p.fluid, false))) return true;   // only if its surface reaches the opening
        return false;
    }

    /** a pump pushed into this network in the last second: its pipes fill one after another */
    boolean pumpFed() { return this.w.getTotalWorldTime() - this.pumpFedTick < 20; }

    /** an open end that just spilled may not drink again for a while (openEndIntakeCooldownTicks) */
    boolean intakeCooling() { Long t = this.engine.intakeCooldown.get(this); return t != null && t > this.w.getTotalWorldTime(); }

    double suctionNow() { return this.suctionTick == this.w.getTotalWorldTime() ? this.suction : 0; }

    /** air coming in over a free surface: lets the region's own fluid leave from the top (the crest takes the deficit) */
    private B air(int member, double head, double g) {
        B b = new B();
        b.member = member; b.cell = -2; b.g = g; b.hs = head; b.sup = this.cap();
        return b;
    }

    private static double sum(List<B> bs, double J) { double s = 0; for (B b : bs) s += b.flow(J); return s; }

    private double take(int j, double want) {
        Store.Cell c = this.C[j];
        double d = Math.min(want, c.amount);
        c.amount -= d;
        this.flow[j] += d / 2;
        if (c.amount < 0.001) c.clear();
        return d;
    }

    private double give(int j, Fluid f, double amt) {
        Store.Cell c = this.C[j];
        double d = Math.min(amt, this.cap() * 1.25 - c.amount);
        if (d <= 0) return 0;
        if (c.empty()) c.fluid = f;
        c.amount += d;
        this.flow[j] += d / 2;
        return d;
    }

    /** flow arrows inside a region: each member points one step toward the sink it drains to (BFS from the sinks) */
    private void directions(List<Integer> members, List<B> bs) {
        Deque<Integer> q = new ArrayDeque<>();
        Set<Integer> seen = new HashSet<>();
        for (B b : bs) if (b.q < -1e-6) { if (seen.add(b.member)) q.add(b.member); }
        Set<Integer> mem = new HashSet<>(members);
        while (!q.isEmpty()) {
            int i = q.poll();
            for (int k = 0; k < 6; k++) {
                int j = this.NB[i][k];
                if (j < 0 || !mem.contains(j) || !seen.add(j)) continue;
                this.dir[j] = (byte) ((k ^ 1) + 1);   // from j back toward i
                q.add(j);
            }
        }
    }

    /** open-channel flow in cells that are not full: fall toward gravity, level out sideways, ports fill / drain */
    void freeSurface() {
        int cap = this.cap();
        Integer[] order = new Integer[this.n];
        for (int i = 0; i < this.n; i++) order[i] = i;
        Arrays.sort(order, Comparator.comparingInt(i -> this.gas(i) ? -this.Y[i] : this.Y[i]));
        for (int i : order) {
            if (this.region[i] >= 0 && this.airLock[i] == 0 && !Double.isNaN(this.J[i])) continue;
            if (this.airLock[i] > 0) this.airLock[i]--;
            Store.Cell c = this.C[i];
            Fluid f = c.fluid;
            // ports: a tank above the pipe fills it up to its own surface, a pipe drains into a tank below it
            for (Port p : this.portsAt.get(i)) {
                Fluid pf = c.empty() ? p.fluid : f;
                if (pf == null) continue;
                double vf = Props.flowFactor(this.w, pf), rate = cap * Math.min(1, 0.5 * vf);
                double h = c.empty() ? this.zb(i, pf) : this.levelHead(i, pf);
                double hs = p.kind == Port.OPEN && this.intakeCooling() ? Double.NaN : p.headSource(c.empty() ? null : f, false);
                h -= this.suctionNow();   // a pump pulling on this line draws the fluid up into it (priming)
                if (!Double.isNaN(hs) && hs > h + 1e-3 && this.accepts(i, pf) && (this.fluid == null || this.fluid == pf || PnpConfig.flowScaling.allowMixedPipeFluids)) {
                    double m = Math.min(Math.min(rate, (hs - h) * cap + 1), Math.min(p.supply(pf), cap - c.amount));
                    if (m > 0) { m = p.take(this.w, this.engine, m); if (c.empty()) c.fluid = pf; c.amount += m; this.flow[i] += m / 2; this.movedTick += m; }
                    continue;
                }
                if (c.empty()) continue;
                double hk = p.headSink(f);
                if (!Double.isNaN(hk) && h > hk + 1e-3) {
                    double sp = p.space(this.w, f, this.engine);
                    if (sp <= 0) { p.sinkFull = true; continue; }
                    double m = Math.min(Math.min(rate, c.amount), sp);
                    if (p.kind != Port.OPEN && p.face.getAxis() != EnumFacing.Axis.Y) m = Math.min(m, (h - hk) * cap + 1);
                    m = p.give(this.w, this.engine, f, m);
                    c.amount -= m; this.flow[i] += m / 2; this.movedTick += m;
                    this.dir[i] = (byte) (p.face.getIndex() + 1);
                    if (p.kind == Port.OPEN) this.engine.spilled(this, i, p, f);
                    if (c.amount < 0.001) { c.clear(); break; }
                }
            }
            if (c.empty() || this.pressed[i] || this.pumpFed()) continue;
            f = c.fluid;
            boolean gas = Props.gas(f);
            double rate = cap * Math.min(1, 0.5 * Props.flowFactor(this.w, f));
            int down = gas ? EnumFacing.UP.getIndex() : EnumFacing.DOWN.getIndex();
            int j = this.NB[i][down];
            if (j >= 0 && !(this.region[j] >= 0 && !Double.isNaN(this.J[j])) && this.accepts(j, f)) {
                double m = Math.min(rate, Math.min(c.amount, cap - this.C[j].amount));
                this.move(i, j, m);
                if (m > 0) this.dir[i] = (byte) (down + 1);
            }
            if (c.empty()) continue;
            for (EnumFacing side : EnumFacing.HORIZONTALS) {
                int k = this.NB[i][side.getIndex()];
                if (k < 0 || (this.region[k] >= 0 && !Double.isNaN(this.J[k])) || !this.accepts(k, f)) continue;
                double diff = c.amount - this.C[k].amount;
                if (diff <= 0.5) continue;
                double m = Math.min(rate * 0.5, diff / 2);
                this.move(i, k, m);
                if (m > 0.05) this.dir[i] = (byte) (side.getIndex() + 1);
                if (c.empty()) break;
            }
        }
    }

    /** after the tick: glass pipes show their real contents, quiet networks fall asleep */
    void finish() {
        int cap = this.cap();
        for (int i = 0; i < this.n; i++) {
            if (!this.glass[i]) continue;
            TileEntity te = this.w.getTileEntity(BlockPos.fromLong(this.P[i]));
            if (!(te instanceof TileEntityGlassFluidPipe)) continue;
            Store.Cell c = this.C[i];
            FluidStack fs = null;
            if (!c.empty()) {
                fs = new FluidStack(c.fluid, (int) Math.round(Math.min(cap, c.amount) * 1000.0 / cap));
                net.minecraft.nbt.NBTTagCompound t = new net.minecraft.nbt.NBTTagCompound();
                t.setByte("PnpDir", this.dir[i]);
                t.setBoolean("PnpFlow", this.flow[i] > 0.5);
                fs.tag = t;
            }
            ((TileEntityGlassFluidPipe) te).setStored(fs);
        }
        if (this.movedTick < 0.01 && !this.linked) {
            if (++this.quiet > 40) { this.asleep = true; this.sig = this.signature(); }
        } else this.quiet = 0;
    }

    /** what the ports look like; a change wakes a sleeping network */
    double signature() {
        double s = 0;
        for (Port p : this.ports) {
            p.refresh(this.w);
            s = s * 31 + p.amount + (p.fluid == null ? 0 : p.fluid.hashCode() % 1000) + (p.kind == Port.OPEN ? (p.worldSource ? 7 : 3) : 0);
        }
        for (int i = 0; i < this.n; i++) s = s * 7 + (this.C[i].empty() ? 0 : this.C[i].amount);
        return s;
    }

    @SuppressWarnings("unused")
    static boolean isValve(IBlockState s) { return s.getBlock() instanceof BlockFluidValve; }
}
