package com.pride.pipesnphysics;

import net.minecraft.block.state.IBlockState;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.EnumFacing;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;
import net.minecraftforge.fluids.Fluid;
import net.minecraftforge.fluids.FluidStack;
import nl.melonstudios.create.block.fluid.BlockFluidValve;
import nl.melonstudios.create.block.fluid.IPipe;
import nl.melonstudios.create.tileentity.TileEntityFluidTank;
import nl.melonstudios.create.tileentity.actor.TileEntityMechanicalPump;
import nl.melonstudios.create.tileentity.fluid.TileEntityFluidValve;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * What the engine knows about a block, for Engineer's Goggles (the original's PipeProbe / GoggleText) and Display Links
 * (PipeNetworkDisplaySource / TankContentsDisplaySource). Goggle lines travel as tokens: "#key" = a lang key the client
 * translates, anything else is literal text; tokens are joined by \u0001.
 */
public final class Status {
    private Status() {}
    static final String SEP = "\u0001";
    static final String G = "§7", W = "§f", GOLD = "§6", AQ = "§b", R = "§c", GR = "§a", Y = "§e", D = "§8";

    static String line(String... parts) { return String.join(SEP, parts); }

    /** a token line as plain text with the server's own lang table (commands, logs) */
    @SuppressWarnings("deprecation")
    public static String plain(String line) {
        StringBuilder sb = new StringBuilder();
        for (String t : line.split(SEP)) sb.append(t.startsWith("#") ? net.minecraft.util.text.translation.I18n.translateToLocal(t.substring(1)) : t);
        return sb.toString();
    }

    static String fmt(double v) {
        double a = Math.abs(v);
        return a >= 100 ? String.valueOf(Math.round(v)) : a >= 10 ? String.format(Locale.ROOT, "%.1f", v) : String.format(Locale.ROOT, "%.2f", v);
    }

    static String dirKey(int face) { return "#pipesnphysics.direction." + EnumFacing.getFront(face).getName(); }

    /** goggle lines for the block at pos (server side) */
    public static List<String> goggles(World w, BlockPos pos) {
        List<String> l = new ArrayList<>();
        Engine e = Engine.peek(w);
        if (e == null || !PnpConfig.enableEngine) return l;
        IBlockState s = w.getBlockState(pos);
        TileEntity te = w.getTileEntity(pos);
        if (te instanceof TileEntityMechanicalPump) { pump(l, e, (TileEntityMechanicalPump) te); return l; }
        if (te instanceof TileEntityFluidValve && Valves.isLink((TileEntityFluidValve) te)) { valve(l, e, (TileEntityFluidValve) te, s); return l; }
        if (!(s.getBlock() instanceof IPipe)) return l;
        Net n = e.netFor(pos);
        if (te instanceof TileEntityFluidValve) valve(l, e, (TileEntityFluidValve) te, s);
        if (n == null) { l.add(line("#pipesnphysics.gui.goggles.pipe_stats")); l.add(line(" ", G, "#pipesnphysics.gui.goggles.not_connected")); return l; }
        pipe(l, e, n, n.index.get(pos.toLong()), te instanceof TileEntityFluidValve);
        return l;
    }

    static void pipe(List<String> l, Engine e, Net n, int i, boolean sub) {
        World w = n.w;
        Store.Cell c = n.C[i];
        int cap = n.cap();
        long now = w.getTotalWorldTime();
        l.add(line(sub ? " " : "", "#pipesnphysics.gui.goggles.pipe_stats"));
        if (!c.empty()) l.add(line(" ", G, new FluidStack(c.fluid, 1).getLocalizedName()));
        boolean flowing = !n.asleep && n.flow[i] > 0.05;
        if (flowing) {
            String d = n.dir[i] > 0 ? dirKey(n.dir[i] - 1) : "";
            l.add(line(" ", G, "#pipesnphysics.gui.goggles.flow", AQ, fmt(n.flow[i] / (n.region[i] >= 0 ? 1 : 1)), G, "#pipesnphysics.gui.goggles.mb_per_tick", W, d));
        }
        l.add(line(" ", G, "#pipesnphysics.gui.goggles.holds", AQ, String.valueOf(Math.round(Math.min(c.amount, cap))), G, "#pipesnphysics.gui.goggles.mb", D, " / " + cap));
        Fluid f = c.empty() ? n.fluid : c.fluid;
        double Jh = n.region[i] >= 0 ? n.J[i] : Double.NaN;
        if (!Double.isNaN(Jh) && Jh >= 4000 && n.reachTick > now - 5 && !Double.isNaN(n.reach)) Jh = n.reach;   // held at the pump's shut-off head
        if (!Double.isNaN(Jh) && f != null && Math.abs(Jh) < 4000) {
            double p = Jh - (n.zb(i, f) + 0.5);
            if (p >= 0) l.add(line(" ", G, "#pipesnphysics.gui.goggles.pressure", GOLD, fmt(p), G, "#pipesnphysics.gui.goggles.pressure_unit"));
            else {
                l.add(line(" ", G, "#pipesnphysics.gui.goggles.suction", GOLD, fmt(-p), G, "#pipesnphysics.gui.goggles.suction_unit"));
                l.add(line(" ", G, "#pipesnphysics.gui.goggles.suction_margin", Y, fmt(PnpConfig.flowScaling.suctionLimitBlocks + p), G, "#pipesnphysics.gui.goggles.suction_margin_unit"));
            }
        }
        if (n.reachTick > now - 5 && !Double.isNaN(n.reach) && f != null) {
            double left = n.reach - (n.zb(i, f) + 0.5);
            l.add(line(" ", G, "#pipesnphysics.gui.goggles.head_left", left > 0 ? GR : R, fmt(Math.max(0, left)), G, "#pipesnphysics.gui.goggles.blocks"));
        }
        if (!flowing) reason(l, n, i);
        if (f != null) props(l, w, f);
    }

    static void reason(List<String> l, Net n, int i) {
        long now = n.w.getTotalWorldTime();
        Link fl = n.feederTick > now - 5 ? n.feeder : null;
        if (n.ports.isEmpty() && n.linkBlocks.isEmpty()) { l.add(line(" ", G, "#pipesnphysics.gui.goggles.not_connected")); return; }
        if (fl != null && fl.state == Link.S_NO_HEAD) {
            l.add(line(" ", R, "#pipesnphysics.gui.goggles.no_head"));
            l.add(line(" ", D, "#pipesnphysics.gui.goggles.reach_limit"));
            return;
        }
        if (fl != null && fl.state == Link.S_STARVED) { l.add(line(" ", R, "#pipesnphysics.gui.goggles.no_flow_starved")); return; }
        if (fl != null && fl.state == Link.S_NO_OUTPUT) { l.add(line(" ", R, "#pipesnphysics.gui.goggles.no_flow_no_output")); return; }
        if (fl != null && fl.state == Link.S_FALL) { l.add(line(" ", R, "#pipesnphysics.gui.goggles.detail.turbine_fall")); return; }
        if (fl != null && fl.state == Link.S_CHECK) { l.add(line(" ", R, "#pipesnphysics.gui.goggles.detail.check_valve")); return; }
        switch (n.note) {
            case Net.N_CREST:
                l.add(line(" ", R, "#pipesnphysics.gui.goggles.detail.crest"));
                l.add(line(" ", D, "#pipesnphysics.gui.goggles.air_break_fix"));
                return;
            case Net.N_BELOW:
                l.add(line(" ", R, "#pipesnphysics.gui.goggles.detail.below_opening"));
                l.add(line(" ", D, "#pipesnphysics.gui.goggles.below_opening_fix"));
                return;
            case Net.N_OTHER_FLUID:
                l.add(line(" ", R, "#pipesnphysics.gui.goggles.detail.other_fluid"));
                l.add(line(" ", D, "#pipesnphysics.gui.goggles.other_fluid_fix"));
                return;
            default:
        }
        for (Port p : n.ports) if (p.sinkFull) { l.add(line(" ", R, "#pipesnphysics.gui.goggles.stalled")); return; }
        if (!n.shutValveFaces.isEmpty() || n.note == Net.N_HELD) { l.add(line(" ", R, "#pipesnphysics.gui.goggles.held")); return; }
        if (n.C[i].empty() && n.fluid == null) { l.add(line(" ", G, "#pipesnphysics.gui.goggles.no_flow_dry")); return; }
        l.add(line(" ", G, "#pipesnphysics.gui.goggles.no_flow_settled"));
    }

    static void props(List<String> l, World w, Fluid f) {
        double v = Props.viscosity(w, f);
        l.add(line(" ", G, "#pipesnphysics.gui.goggles.density", W, String.valueOf(Props.density(f)), G, "#pipesnphysics.gui.goggles.density_unit"));
        l.add(line(" ", G, "#pipesnphysics.gui.goggles.viscosity", W, String.valueOf(Math.round(v)), G, "#pipesnphysics.gui.goggles.viscosity_unit", D, " (", "#pipesnphysics.gui.goggles.visc_" + Props.viscosityWord(v), ")"));
    }

    static void pump(List<String> l, Engine e, TileEntityMechanicalPump p) {
        Link L = e.peekLink(p.getPos());
        boolean turbine = Pumps.isTurbine(p);
        int role = Pumps.role(p);
        l.add(line(" ", "#pipesnphysics.gui.goggles.pump_stats"));
        String rk = role == Pumps.PUMP ? "role_pump" : role == Pumps.TURBINE ? "role_turbine" : turbine ? "role_auto_turbine" : "role_auto_pump";
        if (PnpConfig.turbine.enableHydroTurbine) l.add(line(" ", G, "#pipesnphysics.gui.goggles.role", W, "#pipesnphysics.gui.goggles." + rk));
        if (turbine) {
            double rated = PnpConfig.turbine.turbineRpm * PnpConfig.turbine.turbineHeadPerRpm;
            l.add(line(" ", "#pipesnphysics.gui.goggles.turbine_stats"));
            if (Pumps.generating(p) && L != null) {
                l.add(line(" ", G, "#pipesnphysics.gui.goggles.turbine_output", AQ, fmt(Pumps.stressUnits(L.flow)), G, "#pipesnphysics.gui.goggles.su"));
                l.add(line(" ", G, "#pipesnphysics.gui.goggles.turbine_passing", AQ, fmt(L.flow), G, "#pipesnphysics.gui.goggles.mb_per_tick"));
            } else if (L != null && L.flow > 0.05) {
                l.add(line(" ", G, "#pipesnphysics.gui.goggles.turbine_passing", AQ, fmt(L.flow), G, "#pipesnphysics.gui.goggles.mb_per_tick"));
            } else l.add(line(" ", R, "#pipesnphysics.gui.goggles.turbine_no_fall"));
            l.add(line(" ", G, "#pipesnphysics.gui.goggles.turbine_needs", W, fmt(rated), G, "#pipesnphysics.gui.goggles.blocks_fall"));
            l.add(line(" ", D, "#pipesnphysics.gui.goggles.role_hint_turbine"));
        } else {
            float speed = Math.abs(p.getSpeed());
            double hp = speed * PnpConfig.flowScaling.pumpHeadPerRpm, fmax = speed * PnpConfig.flowScaling.pumpFlowPerRpm;
            double flow = L == null ? 0 : L.flow;
            String lim = L == null || flow <= 0.01 ? "" : L.limiter == 1 ? "pump_cap_lift" : L.limiter == 2 ? "pump_cap_friction" : L.limiter == 3 ? "pump_cap_supply" : "";
            if (lim.isEmpty()) l.add(line(" ", G, "#pipesnphysics.gui.goggles.pumping", AQ, fmt(flow), G, "#pipesnphysics.gui.goggles.mb_per_tick"));
            else l.add(line(" ", G, "#pipesnphysics.gui.goggles.pumping", AQ, fmt(flow), G, "#pipesnphysics.gui.goggles.mb_per_tick", D, "(", "#pipesnphysics.gui.goggles." + lim, ")"));
            if (fmax > 0) l.add(line(" ", G, "#pipesnphysics.gui.goggles.load_throughput", W, Math.round(100 * Math.min(1, flow / fmax)) + "%", D, " of " + fmt(fmax) + " mB/t"));
            if (L != null && speed > 0) {
                if (L.lift > 0.01) l.add(line(" ", G, "#pipesnphysics.gui.goggles.load_backpressure", W, fmt(L.lift), G, "#pipesnphysics.gui.goggles.blocks"));
                else if (L.lift < -0.01) l.add(line(" ", G, "#pipesnphysics.gui.goggles.load_assist", W, fmt(-L.lift), G, "#pipesnphysics.gui.goggles.blocks_fall"));
            }
            l.add(line(" ", G, "#pipesnphysics.gui.goggles.head_supplied", GOLD, fmt(hp), G, "#pipesnphysics.gui.goggles.blocks"));
            if (L != null && speed > 0) {
                if (L.state == Link.S_STARVED) l.add(line(" ", R, "#pipesnphysics.gui.goggles.no_flow_starved"));
                else if (L.state == Link.S_NO_OUTPUT) l.add(line(" ", R, "#pipesnphysics.gui.goggles.no_flow_no_output"));
                else if (L.state == Link.S_NO_HEAD) l.add(line(" ", R, "#pipesnphysics.gui.goggles.no_head"));
                else if (L.state == Link.S_FULL) l.add(line(" ", R, "#pipesnphysics.gui.goggles.stalled"));
            }
            if (L != null && L.fluid != null) props(l, p.getWorld(), L.fluid);
        }
        if (PnpConfig.turbine.enableHydroTurbine) l.add(line(" ", D, "#pipesnphysics.gui.goggles.role_hint_dial"));
    }

    static void valve(List<String> l, Engine e, TileEntityFluidValve v, IBlockState s) {
        l.add(line(" ", "#pipesnphysics.gui.goggles.valve_stats"));
        if (v.pointer <= 0.0005) l.add(line(" ", R, "#pipesnphysics.gui.goggles.valve_shut_throttle"));
        else l.add(line(" ", G, "#pipesnphysics.gui.goggles.valve_opening", AQ, Math.round(100 * Valves.opening(v)) + "%"));
        int d = Valves.dir(v);
        EnumFacing f = d == Valves.REVERSE ? Valves.forward(s).getOpposite() : Valves.forward(s);
        if (d == Valves.BOTH) l.add(line(" ", G, "#pipesnphysics.gui.goggles.valve_direction", W, "#pipesnphysics.gui.valve.direction.both_ways"));
        else l.add(line(" ", G, "#pipesnphysics.gui.goggles.valve_direction", W, "#pipesnphysics.direction." + f.getName()));
        Link L = e.peekLink(v.getPos());
        if (L != null && Valves.isLink(v)) {
            if (L.flow > 0.05) l.add(line(" ", G, "#pipesnphysics.gui.goggles.flow", AQ, fmt(L.flow), G, "#pipesnphysics.gui.goggles.mb_per_tick"));
            else if (L.state == Link.S_CHECK) l.add(line(" ", R, "#pipesnphysics.gui.goggles.detail.check_valve"));
        }
    }

    // ------------------------------------------------------------------ display link sources

    public static final String[] PIPE_METRICS = {"summary", "flow", "fluid", "direction", "pressure", "lift", "status", "fill"};
    public static final String[] PUMP_METRICS = {"summary", "flow", "capacity", "throughput", "lift", "limiter", "fluid", "status"};
    public static final String[] TANK_METRICS = {"summary", "amount", "capacity", "fill", "fluid"};

    static final String[] DIR_NAME = {"Down", "Up", "North", "South", "West", "East"};

    /** "TOP|BOTTOM" for a display link reading the block at pos, null = not ours */
    public static String display(World w, BlockPos pos, int metric) {
        Engine e = Engine.peek(w);
        if (e == null || !PnpConfig.enableEngine) return null;
        TileEntity te = w.getTileEntity(pos);
        IBlockState s = w.getBlockState(pos);
        if (te instanceof TileEntityMechanicalPump) {
            Link L = e.peekLink(pos);
            float speed = Math.abs(((TileEntityMechanicalPump) te).getSpeed());
            double flow = L == null ? 0 : L.flow, fmax = speed * PnpConfig.flowScaling.pumpFlowPerRpm, hp = speed * PnpConfig.flowScaling.pumpHeadPerRpm;
            String st = flow > 0.05 ? "Flowing" : L == null || speed == 0 ? "Idle" : L.state == Link.S_NO_HEAD ? "Not enough lift" : L.state == Link.S_FULL ? "Backed up" : L.state == Link.S_NO_OUTPUT ? "Not connected" : "Idle";
            String fl = L == null || L.fluid == null ? "-" : new FluidStack(L.fluid, 1).getLocalizedName();
            String lim = L == null || flow <= 0.01 ? "At capacity" : L.limiter == 1 ? "Lift" : L.limiter == 2 ? "Pipe run" : L.limiter == 3 ? "Supply" : "At capacity";
            switch (PUMP_METRICS[Math.floorMod(metric, PUMP_METRICS.length)]) {
                case "flow": return "Output rate|" + fmt(flow) + " mB/t";
                case "capacity": return "Max output|" + fmt(fmax) + " mB/t";
                case "throughput": return "Throughput|" + (fmax > 0 ? Math.round(100 * flow / fmax) : 0) + "%";
                case "lift": return "Can lift|" + fmt(hp) + " blocks";
                case "limiter": return "Limited by|" + lim;
                case "fluid": return "Fluid|" + fl;
                case "status": return "Status|" + st;
                default: return fl + " " + fmt(flow) + " mB/t|" + st + ", lifts " + fmt(hp) + " blocks";
            }
        }
        if (te instanceof TileEntityFluidTank) {
            Port p = new Port(Port.TANK, pos, EnumFacing.UP, pos.getY() - 1);
            p.refresh(w);
            String fl = p.fluid == null ? "Empty" : new FluidStack(p.fluid, 1).getLocalizedName();
            int pct = p.capacity <= 0 ? 0 : (int) Math.round(100 * p.amount / p.capacity);
            switch (TANK_METRICS[Math.floorMod(metric, TANK_METRICS.length)]) {
                case "amount": return "Amount|" + Math.round(p.amount) + " mB";
                case "capacity": return "Capacity|" + Math.round(p.capacity) + " mB";
                case "fill": return "Fill level|" + pct + "%";
                case "fluid": return "Fluid|" + fl;
                default: return fl + "|" + Math.round(p.amount) + " / " + Math.round(p.capacity) + " mB (" + pct + "%)";
            }
        }
        if (!(s.getBlock() instanceof IPipe) || s.getBlock() instanceof BlockFluidValve && te instanceof TileEntityFluidValve && Valves.isLink((TileEntityFluidValve) te)) return null;
        Net n = e.netFor(pos);
        if (n == null) return "Pipe|Not connected";
        int i = n.index.get(pos.toLong());
        Store.Cell c = n.C[i];
        Fluid f = c.empty() ? n.fluid : c.fluid;
        String fl = c.empty() ? "Empty" : new FluidStack(c.fluid, 1).getLocalizedName();
        double flow = n.asleep ? 0 : n.flow[i];
        String dir = n.dir[i] > 0 ? DIR_NAME[n.dir[i] - 1] : "-";
        double pr = n.region[i] >= 0 && !Double.isNaN(n.J[i]) && f != null && Math.abs(n.J[i]) < 4000 ? n.J[i] - (n.zb(i, f) + 0.5) : 0;
        double lift = n.reachTick > w.getTotalWorldTime() - 5 && f != null ? n.reach - (n.zb(i, f) + 0.5) : Double.NaN;
        String st = flow > 0.05 ? "Flowing" : n.ports.isEmpty() && n.linkBlocks.isEmpty() ? "Not connected" : !n.shutValveFaces.isEmpty() ? "Blocked" : "Idle";
        for (Port p : n.ports) if (p.sinkFull && flow <= 0.05) st = "Backed up";
        Link fl2 = n.feederTick > w.getTotalWorldTime() - 5 ? n.feeder : null;
        if (fl2 != null && fl2.state == Link.S_NO_HEAD && flow <= 0.05) st = "Not enough lift";
        int pct = (int) Math.round(100 * Math.min(1, c.amount / n.cap()));
        switch (PIPE_METRICS[Math.floorMod(metric, PIPE_METRICS.length)]) {
            case "flow": return "Flow rate|" + fmt(flow) + " mB/t";
            case "fluid": return "Fluid|" + fl;
            case "direction": return "Direction|" + dir;
            case "pressure": return "Pressure|" + fmt(pr) + " blocks";
            case "lift": return "Lift left|" + (Double.isNaN(lift) ? "-" : fmt(Math.max(0, lift)) + " blocks");
            case "status": return "Status|" + st;
            case "fill": return "Fill level|" + pct + "%";
            default: return fl + " " + fmt(flow) + " mB/t|" + st + (dir.equals("-") ? "" : " " + dir);
        }
    }

    public static String metricName(World w, BlockPos src, int metric) {
        TileEntity te = w.getTileEntity(src);
        String[] m = te instanceof TileEntityMechanicalPump ? PUMP_METRICS : te instanceof TileEntityFluidTank ? TANK_METRICS : PIPE_METRICS;
        return m[Math.floorMod(metric, m.length)];
    }
}
