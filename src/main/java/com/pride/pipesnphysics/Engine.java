package com.pride.pipesnphysics;

import net.minecraft.block.Block;
import net.minecraft.block.BlockCauldron;
import net.minecraft.block.BlockFarmland;
import net.minecraft.block.state.IBlockState;
import net.minecraft.init.Blocks;
import net.minecraft.init.SoundEvents;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.EnumFacing;
import net.minecraft.util.EnumParticleTypes;
import net.minecraft.util.SoundCategory;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;
import net.minecraft.world.WorldServer;
import net.minecraftforge.fluids.Fluid;
import net.minecraftforge.fluids.FluidRegistry;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.fluids.capability.CapabilityFluidHandler;
import net.minecraftforge.fluids.capability.IFluidHandler;
import nl.melonstudios.create.block.actor.BlockMechanicalPump;
import nl.melonstudios.create.block.fluid.BlockFluidValve;
import nl.melonstudios.create.block.fluid.IPipe;
import nl.melonstudios.create.tileentity.actor.TileEntityMechanicalPump;
import nl.melonstudios.create.tileentity.fluid.TileEntityFluidValve;

import javax.annotation.Nullable;
import java.util.*;

/**
 * The fluid engine of one dimension (the original's FluidEngine + EngineTickHandler): finds the pipe networks, runs
 * the pumps / turbines / valves between them, then each awake network's hydraulics. Quiet networks sleep and only
 * peek at their tanks every second, so a big settled factory costs next to nothing.
 */
public final class Engine {
    private static final Map<World, Engine> ALL = new WeakHashMap<>();

    public static Engine of(World w) { return ALL.computeIfAbsent(w, Engine::new); }

    @Nullable public static Engine peek(World w) { return ALL.get(w); }

    public static void clearAll() { ALL.clear(); }

    public static void remove(World w) { ALL.remove(w); }

    final World w;
    final Map<Long, Net> netAt = new HashMap<>();
    final Set<Net> nets = new LinkedHashSet<>();
    final Set<Long> dirty = new HashSet<>();
    final Set<Long> seeds = new HashSet<>();
    final Set<Long> chunksToSeed = new HashSet<>();
    /** pumps and valves that ticked this tick */
    final Map<Long, TileEntity> linkTiles = new LinkedHashMap<>();
    /** last link state by block (goggles read it) */
    final Map<Long, Link> links = new HashMap<>();
    /** open-end buffers toward placing a source block (Create keeps up to 1000 mB) */
    final Map<Long, Double> openBuffer = new HashMap<>();
    final Map<Net, Long> intakeCooldown = new WeakHashMap<>();
    /** recent open-end pours for particles: pos -> {face, fluid id, ticks, out} */
    final List<Object[]> fx = new ArrayList<>();

    Engine(World w) { this.w = w; }

    // ------------------------------------------------------------------ changes from the world

    public static void markChanged(World w, BlockPos pos) {
        if (w.isRemote || !PnpConfig.enableEngine) return;
        Engine e = of(w);
        e.dirty.add(pos.toLong());
        for (EnumFacing f : EnumFacing.VALUES) e.dirty.add(pos.offset(f).toLong());
    }

    public static void seed(World w, BlockPos pos) {
        if (w.isRemote || !PnpConfig.enableEngine) return;
        of(w).seeds.add(pos.toLong());
    }

    void chunkLoaded(int cx, int cz) { this.chunksToSeed.add(((long) cx << 32) ^ (cz & 0xffffffffL)); }

    void chunkUnloaded(int cx, int cz) {
        for (Net n : new ArrayList<>(this.nets)) {
            for (long p : n.P) {
                BlockPos b = BlockPos.fromLong(p);
                if (b.getX() >> 4 == cx && b.getZ() >> 4 == cz) { this.drop(n); break; }
            }
        }
    }

    void drop(Net n) {
        if (!this.nets.remove(n)) return;
        for (long p : n.P) this.netAt.remove(p);
        for (long p : n.P) { Store.Cell c = n.C[this.idx(n, p)]; if (c.empty()) Store.of(this.w).cells.remove(p); }
    }

    private int idx(Net n, long p) { return n.index.get(p); }

    @Nullable
    public Net netAt(BlockPos p) { return this.netAt.get(p.toLong()); }

    /** the network containing this pipe, built now if needed */
    @Nullable
    Net netFor(BlockPos p) {
        Net n = this.netAt.get(p.toLong());
        if (n != null && !n.dirty) return n;
        if (n != null) this.drop(n);
        if (!this.w.isBlockLoaded(p)) return null;
        Net m = new Net(this, this.w);
        if (!m.build(p)) return null;
        this.nets.add(m);
        for (long q : m.P) { Net old = this.netAt.put(q, m); if (old != null && old != m) this.drop(old); this.netAt.put(q, m); }
        m.prepare();
        m.regions();
        return m;
    }

    /** a valve that is throttled or one-way sits between networks like a pump (an open, two-way valve is just pipe) */
    boolean isLinkValve(World w, BlockPos p, IBlockState s) {
        if (!(s.getBlock() instanceof BlockFluidValve)) return false;
        TileEntity te = w.getTileEntity(p);
        if (!(te instanceof TileEntityFluidValve)) return false;
        return Valves.isLink((TileEntityFluidValve) te);
    }

    // ------------------------------------------------------------------ tick

    void tick() {
        if (!PnpConfig.enableEngine) return;
        long now = this.w.getTotalWorldTime();
        // 1. topology changes
        if (!this.dirty.isEmpty()) {
            for (long p : this.dirty) {
                Net n = this.netAt.get(p);
                if (n != null) n.dirty = true;
                this.seeds.add(p);
            }
            this.dirty.clear();
            for (Net n : new ArrayList<>(this.nets)) if (n.dirty) { this.drop(n); for (long p : n.P) this.seeds.add(p); }
        }
        if (!this.chunksToSeed.isEmpty()) {
            for (Map.Entry<Long, Store.Cell> en : Store.of(this.w).cells.entrySet()) {
                if (en.getValue().empty()) continue;
                BlockPos b = BlockPos.fromLong(en.getKey());
                long ck = ((long) (b.getX() >> 4) << 32) ^ ((b.getZ() >> 4) & 0xffffffffL);
                if (this.chunksToSeed.contains(ck)) this.seeds.add(en.getKey());
            }
            this.chunksToSeed.clear();
        }
        if (!this.seeds.isEmpty()) {
            List<Long> l = new ArrayList<>(this.seeds);
            this.seeds.clear();
            for (long p : l) {
                BlockPos b = BlockPos.fromLong(p);
                if (this.netAt.containsKey(p) || !this.w.isBlockLoaded(b)) continue;
                if (Net.isPipe(this.w.getBlockState(b))) this.netFor(b);
            }
        }
        // 2. wake sleepers whose surroundings changed
        for (Net n : this.nets) {
            if (!n.asleep) continue;
            if ((now + n.hashCode()) % 20 == 0) { double s = n.signature(); if (Math.abs(s - n.sig) > 1e-6) { n.asleep = false; n.quiet = 0; } }
        }
        // 3. awake networks: read their surroundings and find full regions
        for (Net n : this.nets) if (!n.asleep) { n.prepare(); n.regions(); }
        // 4. pumps, turbines and valves between networks
        for (TileEntity te : this.linkTiles.values()) {
            if (te.isInvalid() || te.getWorld() != this.w) continue;
            if (te instanceof TileEntityMechanicalPump) Pumps.run(this, (TileEntityMechanicalPump) te);
            else if (te instanceof TileEntityFluidValve) Valves.run(this, (TileEntityFluidValve) te);
        }
        this.linkTiles.clear();
        // 5. hydraulics
        for (Net n : this.nets) {
            if (n.asleep) continue;
            n.note = Net.N_NONE;
            n.solveRegions();
            n.freeSurface();
            n.finish();
        }
        // 6. pour particles at open ends (Create's FluidFX at the mouth)
        if (!this.fx.isEmpty() && now % 2 == 0) { PnpNet.sendFx(this.w, this.fx); this.fx.clear(); }
        if (now % 200 == 0) Store.of(this.w).markDirty();
        else if (!this.nets.isEmpty()) Store.of(this.w).markDirty();
    }

    /** a pump / valve asks to be run this tick */
    void link(TileEntity te) { this.linkTiles.put(te.getPos().toLong(), te); }

    Link linkState(BlockPos p) { return this.links.computeIfAbsent(p.toLong(), k -> new Link()); }

    @Nullable public Link peekLink(BlockPos p) { return this.links.get(p.toLong()); }

    /** one side of a pump / valve at 'block', looking out through 'face' */
    @Nullable
    Link.Side side(BlockPos block, EnumFacing face) {
        BlockPos p = block.offset(face);
        if (!this.w.isBlockLoaded(p)) return null;
        IBlockState s = this.w.getBlockState(p);
        if (s.getBlock() instanceof IPipe) {
            if (!((IPipe) s.getBlock()).connectsTowards(this.w, p, s, face.getOpposite())) return null;
            if (!((IPipe) s.getBlock()).canFlowTowards(this.w, p, s, face.getOpposite())) return null;
            if (this.isLinkValve(this.w, p, s)) return null;
            Net n = this.netFor(p);
            if (n == null) return null;
            if (n.asleep) { n.asleep = false; n.quiet = 0; n.prepare(); n.regions(); }
            return new Link.Side(n, n.index.get(p.toLong()), null);
        }
        if (s.getBlock() instanceof BlockMechanicalPump) return null;
        Port port = this.portCache(block, face);
        if (port == null) return null;
        port.refresh(this.w);
        return new Link.Side(null, -1, port);
    }

    private final Map<Long, Port> directPorts = new HashMap<>();

    @Nullable
    private Port portCache(BlockPos block, EnumFacing face) {
        long key = block.toLong() * 7 + face.getIndex();
        Port p = this.directPorts.get(key);
        BlockPos at = block.offset(face);
        boolean water = Port.fluidAt(this.w, at) != null;
        if (p != null && p.kind == (water ? Port.OPEN : p.kind) && (p.kind == Port.OPEN) == water) return p;
        p = Port.find(this.w, block, face, water);
        if (p == null) this.directPorts.remove(key); else this.directPorts.put(key, p);
        return p;
    }

    // ------------------------------------------------------------------ open pipe ends (Create's OpenEndedPipe)

    double openSpace(World w, Port p, Fluid f) {
        BlockPos at = p.at;
        IBlockState s = w.getBlockState(at);
        double buf = this.openBuffer.getOrDefault(at.toLong(), 0.0);
        if (f == FluidRegistry.WATER && s.getBlock() == Blocks.CAULDRON) return s.getValue(BlockCauldron.LEVEL) < 3 ? 333 - buf % 333 : 0;
        if (f == FluidRegistry.WATER && s.getBlock() == Blocks.FIRE) return 50;
        if (f == FluidRegistry.WATER && s.getBlock() == Blocks.FARMLAND) return s.getValue(BlockFarmland.MOISTURE) < 7 ? 25 : 0;
        Fluid there = Port.fluidAt(w, at);
        if (there != null && Port.isSource(w, at)) return PnpConfig.behaviors.forceOpenEndOutput ? 1000 : 0;
        if (there != null && there != f) return 0;
        Block fb = f.getBlock();
        boolean replaceable = s.getMaterial().isReplaceable() || there != null;
        if (!replaceable) return PnpConfig.behaviors.forceOpenEndOutput ? 1000 : 0;
        if (fb == null) return PnpConfig.behaviors.forceOpenEndOutput ? 1000 : 0;
        return Math.max(0, 1000 - buf);
    }

    double openGive(World w, Port p, Fluid f, double amt) {
        BlockPos at = p.at;
        IBlockState s = w.getBlockState(at);
        long key = at.toLong();
        double buf = this.openBuffer.getOrDefault(key, 0.0) + amt;
        if (f == FluidRegistry.WATER && s.getBlock() == Blocks.FIRE) { w.setBlockToAir(at); w.playSound(null, at, SoundEvents.BLOCK_FIRE_EXTINGUISH, SoundCategory.BLOCKS, 0.5F, 2.6F); this.openBuffer.remove(key); return amt; }
        if (f == FluidRegistry.WATER && s.getBlock() == Blocks.FARMLAND) { w.setBlockState(at, s.withProperty(BlockFarmland.MOISTURE, 7), 2); this.openBuffer.remove(key); return amt; }
        if (f == FluidRegistry.WATER && s.getBlock() == Blocks.CAULDRON) {
            int lvl = s.getValue(BlockCauldron.LEVEL);
            if (buf >= 333 && lvl < 3) { ((BlockCauldron) Blocks.CAULDRON).setWaterLevel(w, at, s, lvl + 1); buf -= 333; }
            this.openBuffer.put(key, buf);
            return amt;
        }
        if (buf >= 999) {   // within 1 mB: the flow eases off as the buffer fills, so it may never quite reach 1000
            Fluid there = Port.fluidAt(w, at);
            if (there != null && Port.isSource(w, at)) { this.openBuffer.remove(key); return amt; }   // forced output: lost
            Block fb = f.getBlock();
            if (fb == null || !(s.getMaterial().isReplaceable() || there != null)) { this.openBuffer.remove(key); return amt; }
            if (w.provider.doesWaterVaporize() && f.doesVaporize(new FluidStack(f, 1000))) {
                f.vaporize(null, w, at, new FluidStack(f, 1000));
            } else {
                if (!s.getMaterial().isLiquid() && !w.isAirBlock(at)) w.destroyBlock(at, true);
                w.setBlockState(at, fb.getDefaultState(), 3);
            }
            buf = Math.max(0, buf - 1000);
        }
        this.openBuffer.put(key, buf);
        return amt;
    }

    double openTake(World w, Port p, double want) {
        Fluid f = Port.fluidAt(w, p.at);
        if (f == null || !Port.isSource(w, p.at)) return 0;
        long key = p.at.toLong() ^ 0x5a5a5a5aL;
        double buf = this.openBuffer.getOrDefault(key, 0.0);
        double got = Math.min(want, 1000);
        buf -= got;
        if (buf < 0) {
            buf += 1000;
            // Create: an open end drinking a source takes the block, but a water source with 2+ water sources around refills
            boolean infinite = f == FluidRegistry.WATER && waterNeighbours(w, p.at) >= 2;
            if (!infinite) w.setBlockToAir(p.at);
            this.fx.add(new Object[]{p.at.offset(p.face.getOpposite()).toLong(), p.face.getIndex(), f.getName(), false});
        }
        this.openBuffer.put(key, buf);
        return got;
    }

    private static int waterNeighbours(World w, BlockPos p) {
        int n = 0;
        for (EnumFacing f : EnumFacing.HORIZONTALS) if (Port.fluidAt(w, p.offset(f)) == FluidRegistry.WATER && Port.isSource(w, p.offset(f))) n++;
        return n;
    }

    /** fluid left through an open end: particles + the intake cooldown */
    void spilled(Net n, int cell, Port p, Fluid f) {
        this.intakeCooldown.put(n, this.w.getTotalWorldTime() + PnpConfig.behaviors.openEndIntakeCooldownTicks);
        if (this.w.getTotalWorldTime() % 2 == 0 && this.fx.size() < 32) this.fx.add(new Object[]{n.P[cell], p.face.getIndex(), f.getName(), true});
    }

    // ------------------------------------------------------------------ breaking a pipe: its fluid spills

    void broken(BlockPos pos) {
        Store store = Store.of(this.w);
        Store.Cell c = store.peek(pos.toLong());
        if (c == null || c.empty()) { store.cells.remove(pos.toLong()); return; }
        Fluid f = c.fluid;
        double left = c.amount;
        store.cells.remove(pos.toLong());
        // back into the neighbouring pipes, then tanks / machines
        for (EnumFacing face : EnumFacing.VALUES) {
            if (left <= 0) break;
            BlockPos q = pos.offset(face);
            if (!(this.w.getBlockState(q).getBlock() instanceof IPipe) || this.w.getBlockState(q).getBlock() instanceof BlockMechanicalPump) continue;
            Store.Cell d = store.get(q.toLong());
            if (!d.empty() && d.fluid != f) continue;
            double m = Math.min(left, PnpConfig.flowScaling.pipeVolumePerCell - d.amount);
            if (m <= 0) continue;
            if (d.empty()) d.fluid = f;
            d.amount += m; left -= m;
        }
        for (EnumFacing face : EnumFacing.VALUES) {
            if (left < 1) break;
            TileEntity te = this.w.getTileEntity(pos.offset(face));
            if (te == null) continue;
            IFluidHandler h = te.getCapability(CapabilityFluidHandler.FLUID_HANDLER_CAPABILITY, face.getOpposite());
            if (h != null) left -= h.fill(new FluidStack(f, (int) left), true);
        }
        if (left > 0.5 && this.w instanceof WorldServer)   // the splash of opening a wet line
            ((WorldServer) this.w).spawnParticle(f == FluidRegistry.LAVA ? EnumParticleTypes.DRIP_LAVA : EnumParticleTypes.WATER_SPLASH,
                    pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5, 12, 0.25, 0.25, 0.25, 0.05);
        markChanged(this.w, pos);
    }
}
