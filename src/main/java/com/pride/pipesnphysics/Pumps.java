package com.pride.pipesnphysics;

import net.minecraft.block.state.IBlockState;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.util.EnumFacing;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.text.TextComponentString;
import net.minecraft.util.text.TextComponentTranslation;
import net.minecraft.util.text.TextFormatting;
import net.minecraft.world.World;
import nl.melonstudios.create.block.actor.BlockMechanicalPump;
import nl.melonstudios.create.tileentity.actor.TileEntityMechanicalPump;
import nl.melonstudios.create.util.SubInteractionBox;

import java.util.*;

/**
 * The Mechanical Pump under the engine (the original's PumpBlockEntityMixin + PumpModeBehaviour): its RPM gives head
 * (pumpHeadPerRpm) and free flow (pumpFlowPerRpm); a dial on its side picks Pump / Turbine / Automatic, and as a
 * turbine the fluid falling through it turns it at a fixed turbineRpm, producing stress units from the flow
 * (debounced: 5 good samples to start, 40 quiet ones to stop, because Create breaks a generator that flickers).
 */
public final class Pumps implements TileEntityMechanicalPump.Engine {
    public static final int AUTO = 0, PUMP = 1, TURBINE = 2;
    private static final Map<Long, int[]> SAMPLES = new HashMap<>();   // {flowing, quiet}
    private static final Map<TileEntityMechanicalPump, Object[]> BOXES = new WeakHashMap<>();

    public static int role(TileEntityMechanicalPump p) { return p.addonData.getInteger("Role"); }

    public static boolean generating(TileEntityMechanicalPump p) { return p.addonData.getBoolean("Gen"); }

    @Override
    public boolean tick(TileEntityMechanicalPump pump) {
        if (!PnpConfig.enableEngine) return false;
        Engine.of(pump.getWorld()).link(pump);
        return true;
    }

    @Override
    public float generatedSpeed(TileEntityMechanicalPump p) {
        if (!PnpConfig.enableEngine || !generating(p)) return 0;
        return sign(p) * (float) PnpConfig.turbine.turbineRpm;
    }

    @Override
    public float capacity(TileEntityMechanicalPump p) { return generating(p) ? p.addonData.getFloat("Cap") : -1; }

    @Override
    public float impact(TileEntityMechanicalPump p) { return generating(p) ? 0 : -1; }

    static float sign(TileEntityMechanicalPump p) {
        IBlockState s = p.getWorld().getBlockState(p.getPos());
        if (!(s.getBlock() instanceof BlockMechanicalPump)) return 1;
        return s.getValue(BlockMechanicalPump.FACING).getAxisDirection() == EnumFacing.AxisDirection.POSITIVE ? 1 : -1;
    }

    /** the dial sits on a side across the pump's axis */
    public static EnumFacing dialSide(IBlockState s) {
        EnumFacing f = s.getValue(BlockMechanicalPump.FACING);
        return f.getAxis() == EnumFacing.Axis.Y ? EnumFacing.NORTH : EnumFacing.UP;
    }

    @Override
    @SuppressWarnings("unchecked")
    public Collection<SubInteractionBox> boxes(TileEntityMechanicalPump p) {
        if (p.getWorld() == null || !PnpConfig.turbine.enableHydroTurbine) return Collections.emptyList();
        IBlockState s = p.getWorld().getBlockState(p.getPos());
        if (!(s.getBlock() instanceof BlockMechanicalPump)) return Collections.emptyList();
        EnumFacing side = dialSide(s);
        Object[] c = BOXES.get(p);
        if (c != null && c[0] == side) return (List<SubInteractionBox>) c[1];
        List<SubInteractionBox> l = Collections.singletonList(SubInteractionBox.Helper.createCenteredSide(side, 0.4F, (player, sneaking, held, direction) -> {
            if (!SubInteractionBox.Helper.basicScrollRequirements(held, sneaking)) return false;
            int r = Math.floorMod(role(p) + (direction > 0 ? 1 : -1), 3);
            p.addonData.setInteger("Role", r);
            p.markDirty();
            p.sync();
            if (player != null && !p.getWorld().isRemote) say(player, r);
            Engine.markChanged(p.getWorld(), p.getPos());
            return true;
        }));
        BOXES.put(p, new Object[]{side, l});
        return l;
    }

    static void say(EntityPlayer player, int r) {
        String key = r == PUMP ? "pipesnphysics.gui.pump.mode.pump" : r == TURBINE ? "pipesnphysics.gui.pump.mode.turbine" : "pipesnphysics.gui.pump.mode.auto";
        player.sendStatusMessage(new TextComponentTranslation("pipesnphysics.gui.pump.mode").appendText(": ").appendSibling(new TextComponentTranslation(key))
                .setStyle(new net.minecraft.util.text.Style().setColor(TextFormatting.GOLD)), true);
    }

    static boolean industrial(TileEntityMechanicalPump p) { return p instanceof nl.melonstudios.create.loconautics.LocoExtras.IndustrialPumpTE; }

    /** acting as a turbine right now (the dial, or Automatic with nothing else turning it) */
    public static boolean isTurbine(TileEntityMechanicalPump p) {
        if (!PnpConfig.turbine.enableHydroTurbine) return false;
        int r = role(p);
        return r == TURBINE || r == AUTO && !p.hasSource();
    }

    static void run(Engine e, TileEntityMechanicalPump p) {
        World w = p.getWorld();
        IBlockState s = w.getBlockState(p.getPos());
        if (!(s.getBlock() instanceof BlockMechanicalPump)) return;
        EnumFacing out = s.getValue(BlockMechanicalPump.FACING);
        BlockPos pos = p.getPos();
        Link L = e.linkState(pos);
        Link.Side a = e.side(pos, out.getOpposite()), b = e.side(pos, out);
        float speed = Math.abs(p.getSpeed());
        boolean gen = generating(p);
        if (isTurbine(p)) {
            double rpm = PnpConfig.turbine.turbineRpm, rated = rpm * PnpConfig.turbine.turbineHeadPerRpm;
            double swallow = rpm * PnpConfig.turbine.turbineFlowPerRpm, g = PnpConfig.turbine.turbineFlowPerRpm / PnpConfig.turbine.turbineHeadPerRpm;
            double moved = L.passive(w, e, a, b, g, rated, swallow, 0);
            L.headCap = rated; L.maxFlow = swallow;
            sample(p, Math.abs(moved));
            return;
        }
        if (gen) setGenerating(p, false);
        double min = industrial(p) ? 32.01 : 0;
        if (speed <= 0 || speed < min) { L.state = Link.S_OFF; L.flow = 0; L.q = 0; return; }
        double hp = speed * PnpConfig.flowScaling.pumpHeadPerRpm, fmax = speed * PnpConfig.flowScaling.pumpFlowPerRpm;
        L.pump(w, e, a, b, hp, fmax, pos.getY() + 0.5);
    }

    // ------------------------------------------------------------------ turbine lifecycle

    static void sample(TileEntityMechanicalPump p, double flow) {
        int[] c = SAMPLES.computeIfAbsent(p.getPos().toLong(), k -> new int[2]);
        double swallow = PnpConfig.turbine.turbineRpm * PnpConfig.turbine.turbineFlowPerRpm;
        double start = Math.max(1, Math.ceil(swallow * 0.1));
        boolean gen = generating(p);
        if (flow >= start) { c[0]++; c[1] = 0; if (!gen && c[0] >= 5 && mayStart(p)) setGenerating(p, true); }
        else { c[0] = 0; if (flow > 0.01) c[1] = 0; else c[1]++; }
        if (generating(p) && c[1] >= 40) setGenerating(p, false);
        if (generating(p)) pushCapacity(p, flow);
    }

    private static boolean mayStart(TileEntityMechanicalPump p) {
        if (!p.hasSource()) return true;
        float cur = p.getTheoreticalSpeed();
        return cur == 0 || Math.signum(cur) == sign(p);
    }

    static void setGenerating(TileEntityMechanicalPump p, boolean on) {
        if (generating(p) == on) return;
        p.addonData.setBoolean("Gen", on);
        if (!on) p.addonData.setFloat("Cap", 0);
        int[] c = SAMPLES.get(p.getPos().toLong());
        if (c != null) { c[0] = 0; c[1] = 0; }
        p.markDirty();
        p.updateGeneratedRotation();
        p.sync();
    }

    /** stress units for the flow passed: suPerPower x rated fall x mB/t, given to Create per RPM */
    public static double stressUnits(double flow) {
        double rated = PnpConfig.turbine.turbineRpm * PnpConfig.turbine.turbineHeadPerRpm;
        return PnpConfig.turbine.turbineSuPerPower * rated * Math.max(0, flow);
    }

    private static void pushCapacity(TileEntityMechanicalPump p, double flow) {
        float cap = (float) (stressUnits(flow) / PnpConfig.turbine.turbineRpm);
        float last = p.addonData.getFloat("Cap");
        long now = p.getWorld().getTotalWorldTime();
        boolean moved = Math.abs(cap - last) > Math.max(0.5F, 0.05F * Math.abs(last));
        if (!moved && now - p.addonData.getLong("CapT") < 20) return;
        p.addonData.setFloat("Cap", cap);
        p.addonData.setLong("CapT", now);
        p.lastCapacityProvided = cap;
        if (p.hasNetwork()) p.getOrCreateNetwork().updateCapacityFor(p, cap);
    }

    @SuppressWarnings("unused")
    static TextComponentString lit(String s) { return new TextComponentString(s); }
}
