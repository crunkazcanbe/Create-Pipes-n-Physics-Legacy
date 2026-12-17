package com.pride.pipesnphysics;

import net.minecraft.block.Block;
import net.minecraft.block.state.IBlockState;
import net.minecraft.command.CommandBase;
import net.minecraft.command.CommandException;
import net.minecraft.command.ICommandSender;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.server.MinecraftServer;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.EnumFacing;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.RayTraceResult;
import net.minecraft.util.math.Vec3d;
import net.minecraft.util.text.TextComponentString;
import net.minecraft.util.text.TextFormatting;
import net.minecraft.world.World;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.common.config.ConfigManager;
import net.minecraftforge.event.world.BlockEvent;
import net.minecraftforge.event.world.ChunkEvent;
import net.minecraftforge.event.world.WorldEvent;
import net.minecraftforge.event.entity.player.PlayerInteractEvent;
import net.minecraftforge.fluids.capability.CapabilityFluidHandler;
import net.minecraftforge.fml.client.event.ConfigChangedEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.common.SidedProxy;
import net.minecraftforge.fml.common.event.FMLPostInitializationEvent;
import net.minecraftforge.fml.common.event.FMLPreInitializationEvent;
import net.minecraftforge.fml.common.event.FMLServerStartingEvent;
import net.minecraftforge.fml.common.event.FMLServerStoppedEvent;
import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;
import net.minecraftforge.fml.common.gameevent.TickEvent;
import nl.melonstudios.create.block.BlockFluidPipe;
import nl.melonstudios.create.block.actor.BlockMechanicalPump;
import nl.melonstudios.create.block.fluid.BlockFluidValve;
import nl.melonstudios.create.block.fluid.IPipe;
import nl.melonstudios.create.init.ItemInit;
import nl.melonstudios.create.tileentity.TileEntityDisplayLink;
import nl.melonstudios.create.tileentity.actor.TileEntityMechanicalPump;
import nl.melonstudios.create.tileentity.fluid.TileEntityFluidValve;

import java.util.*;

/**
 * Create: Pipes'n Physics Legacy - a 1.12.2 port of StaticFX's Create: Pipes'n Physics (MIT) for Create Legacy+.
 * Fluid really sits in the pipes and moves by hydraulics: pressure from the head of fluid above, gravity flow downhill,
 * levels equalising between tanks, siphons (primed, with an air break past the suction limit), pumps as head + flow
 * along a pump curve (and run backwards as turbines), throttled and one-way valves, viscosity and density per fluid,
 * open pipe ends that spill and drink. Notes: ~/mc-mods/research/pipes-n-physics-port.md
 */
@Mod(modid = PipesNPhysics.MODID, name = "Create: Pipes'n Physics Legacy", version = "1.0.1",
        dependencies = "required-after:create;required-after:melonlib", acceptedMinecraftVersions = "1.12.2")
public class PipesNPhysics {
    public static final String MODID = "pipesnphysics";
    public static final org.apache.logging.log4j.Logger LOG = org.apache.logging.log4j.LogManager.getLogger("Pipes'n Physics");

    @SidedProxy(clientSide = "com.pride.pipesnphysics.PnpClient", serverSide = "com.pride.pipesnphysics.PipesNPhysics$Proxy")
    public static Proxy proxy;

    public static class Proxy {
        public void preInit() { }
        public void postInit() { }
        public void lines(long pos, List<String> lines) { }
        public void range(PnpNet.Range r) { }
        public void fx(List<Object[]> rows) { }
        public void graph(List<long[]> nodes) { }
        public void newPipes(PnpNet.NewPipes m) { }
        public boolean newPipe(long pos) { return false; }
    }

    /** pipes broken this tick: their fluid spills once the block is really gone */
    private static final List<Object[]> BROKEN = new ArrayList<>();

    @Mod.EventHandler
    public void preInit(FMLPreInitializationEvent e) {
        MinecraftForge.EVENT_BUS.register(this);
        PnpNet.register();
        hooks();
        TileEntityDisplayLink.EXTRA.add((w, src, link) -> {
            if (!PnpConfig.enableEngine) return null;
            return Status.display(w, src, Store.of(w).metrics.getOrDefault(link.getPos().toLong(), 0));
        });
        proxy.preInit();
    }

    @Mod.EventHandler
    public void postInit(FMLPostInitializationEvent e) { proxy.postInit(); }

    /** core hooks on / off with the master switch */
    static void hooks() {
        boolean on = PnpConfig.enableEngine;
        TileEntityMechanicalPump.ENGINE = on ? new Pumps() : null;
        TileEntityFluidValve.ENGINE = on ? new Valves() : null;
        String mode = PnpConfig.behaviors.openEnds.trim().toUpperCase(Locale.ROOT);
        BlockFluidPipe.OPEN_ENDS = on && !mode.equals("OFF");
        BlockFluidPipe.OPEN_END_FILTER = mode.equals("ALL") ? null : PipesNPhysics::openAllowed;
    }

    /** openEnds = NEW_PIPES: only pipes placed since the add-on came in open onto the world (old stubs stay sealed) */
    static boolean openAllowed(net.minecraft.world.IBlockAccess w, BlockPos p) {
        if (w instanceof World && !((World) w).isRemote) return Store.of((World) w).newPipes.contains(p.toLong());
        return proxy.newPipe(p.toLong());
    }

    /** remember (or forget) a pipe placed by a player, and tell the players in that dimension */
    static void newPipe(World w, BlockPos p, boolean placed) {
        Store s = Store.of(w);
        if (placed ? !s.newPipes.add(p.toLong()) : !s.newPipes.remove(p.toLong())) return;
        s.markDirty();
        PnpNet.NewPipes m = new PnpNet.NewPipes();
        (placed ? m.add : m.remove).add(p.toLong());
        PnpNet.NET.sendToDimension(m, w.provider.getDimension());
    }

    static void sendNewPipes(EntityPlayer pl) {
        if (!(pl instanceof EntityPlayerMP)) return;
        PnpNet.NewPipes m = new PnpNet.NewPipes();
        m.reset = true;
        m.add.addAll(Store.of(pl.world).newPipes);
        PnpNet.NET.sendTo(m, (EntityPlayerMP) pl);
    }

    @SubscribeEvent public void login(net.minecraftforge.fml.common.gameevent.PlayerEvent.PlayerLoggedInEvent e) { sendNewPipes(e.player); }
    @SubscribeEvent public void dim(net.minecraftforge.fml.common.gameevent.PlayerEvent.PlayerChangedDimensionEvent e) { sendNewPipes(e.player); }
    @SubscribeEvent public void respawn(net.minecraftforge.fml.common.gameevent.PlayerEvent.PlayerRespawnEvent e) { sendNewPipes(e.player); }

    @SubscribeEvent
    public void config(ConfigChangedEvent.OnConfigChangedEvent e) {
        if (!MODID.equals(e.getModID())) return;
        ConfigManager.sync(MODID, net.minecraftforge.common.config.Config.Type.INSTANCE);
        hooks();
    }

    @Mod.EventHandler
    public void serverStarting(FMLServerStartingEvent e) {
        e.registerServerCommand(new GraphCommand());
        e.registerServerCommand(new InfoCommand());
        e.registerServerCommand(new FillCommand());
    }

    @Mod.EventHandler
    public void serverStopped(FMLServerStoppedEvent e) { Engine.clearAll(); BROKEN.clear(); }

    // ------------------------------------------------------------------ world events

    @SubscribeEvent
    public void tick(TickEvent.WorldTickEvent e) {
        if (e.phase != TickEvent.Phase.END || e.world.isRemote || !PnpConfig.enableEngine) return;
        if (!BROKEN.isEmpty()) {
            for (Iterator<Object[]> it = BROKEN.iterator(); it.hasNext(); ) {
                Object[] b = it.next();
                if (b[0] != e.world) continue;
                it.remove();
                BlockPos p = (BlockPos) b[1];
                if (!(e.world.getBlockState(p).getBlock() instanceof IPipe)) Engine.of(e.world).broken(p);
            }
        }
        Engine.of(e.world).tick();
    }

    static boolean relevant(Block b) { return b instanceof IPipe || b instanceof BlockMechanicalPump; }

    @SubscribeEvent
    public void placed(BlockEvent.PlaceEvent e) {
        if (e.getWorld().isRemote) return;
        Block b = e.getPlacedBlock().getBlock();
        if (b instanceof BlockFluidValve) Valves.placed(e.getWorld(), e.getPos());
        if (b instanceof IPipe) newPipe(e.getWorld(), e.getPos(), true);
        if (relevant(b)) { Engine.markChanged(e.getWorld(), e.getPos()); Engine.seed(e.getWorld(), e.getPos()); }
    }

    @SubscribeEvent
    public void broken(BlockEvent.BreakEvent e) {
        if (e.getWorld().isRemote || !PnpConfig.enableEngine) return;
        if (e.getState().getBlock() instanceof IPipe) { BROKEN.add(new Object[]{e.getWorld(), e.getPos().toImmutable()}); newPipe(e.getWorld(), e.getPos(), false); }
    }

    /** any block change next to a pipe network re-reads its topology */
    @SubscribeEvent
    public void neighbour(BlockEvent.NeighborNotifyEvent e) {
        World w = e.getWorld();
        if (w.isRemote || !PnpConfig.enableEngine) return;
        Engine en = Engine.peek(w);
        BlockPos p = e.getPos();
        boolean near = relevant(e.getState().getBlock());
        if (!near && en != null) {
            if (en.netAt(p) != null) near = true;
            else for (EnumFacing f : EnumFacing.VALUES) if (en.netAt(p.offset(f)) != null) { near = true; break; }
        }
        if (!near) {
            // a new tank / machine next to an unknown pipe: start following it
            TileEntity te = w.getTileEntity(p);
            if (te == null || !te.hasCapability(CapabilityFluidHandler.FLUID_HANDLER_CAPABILITY, null)) return;
            for (EnumFacing f : EnumFacing.VALUES) if (w.getBlockState(p.offset(f)).getBlock() instanceof IPipe) { Engine.seed(w, p.offset(f)); }
            return;
        }
        Engine.markChanged(w, p);
    }

    @SubscribeEvent
    public void chunkLoad(ChunkEvent.Load e) {
        World w = e.getWorld();
        if (w.isRemote || !PnpConfig.enableEngine) return;
        Engine en = Engine.of(w);
        en.chunkLoaded(e.getChunk().x, e.getChunk().z);
        // pipes touching tanks / pumps / glass pipes in this chunk (tile entities are what a chunk lists cheaply)
        for (TileEntity te : e.getChunk().getTileEntityMap().values()) {
            BlockPos p = te.getPos();
            boolean pipeTe = te instanceof TileEntityMechanicalPump || te instanceof TileEntityFluidValve
                    || te instanceof nl.melonstudios.create.tileentity.fluid.TileEntityGlassFluidPipe
                    || te.hasCapability(CapabilityFluidHandler.FLUID_HANDLER_CAPABILITY, null);
            if (!pipeTe) continue;
            en.seeds.add(p.toLong());
            for (EnumFacing f : EnumFacing.VALUES) en.seeds.add(p.offset(f).toLong());
        }
    }

    @SubscribeEvent
    public void chunkUnload(ChunkEvent.Unload e) {
        if (e.getWorld().isRemote) return;
        Engine en = Engine.peek(e.getWorld());
        if (en != null) en.chunkUnloaded(e.getChunk().x, e.getChunk().z);
    }

    @SubscribeEvent
    public void worldUnload(WorldEvent.Unload e) { if (!e.getWorld().isRemote) Engine.remove(e.getWorld()); }

    /** sneak + right-click a pipe element onto another: swap it in place. The client cancels its own copy of the click, but the
     *  server still gets the use packet, so it must cancel here too or the held block would ALSO be placed against the face. */
    @SubscribeEvent
    public void swap(PlayerInteractEvent.RightClickBlock e) {
        if (e.getWorld().isRemote || !PnpConfig.client.enablePipeSwap || !PnpConfig.enableEngine || !e.getEntityPlayer().isSneaking() || e.getFace() == null) return;
        Block held = PipeSwap.held(e.getItemStack());
        if (held == null || PipeSwap.result(e.getWorld(), e.getPos(), held, e.getFace(), e.getEntityPlayer()) == null) return;
        e.setCanceled(true);
        e.setCancellationResult(net.minecraft.util.EnumActionResult.SUCCESS);
        PipeSwap.swap(e.getEntityPlayer(), e.getPos(), e.getFace(), e.getHand());
    }

    /** right-click a Display Link with Engineer's Goggles in hand: next metric (the original picks it in the link's screen) */
    @SubscribeEvent
    public void displayMetric(PlayerInteractEvent.RightClickBlock e) {
        World w = e.getWorld();
        if (!(e.getItemStack().getItem() == ItemInit.GOGGLES)) return;
        TileEntity te = w.getTileEntity(e.getPos());
        if (!(te instanceof TileEntityDisplayLink)) return;
        e.setCanceled(true);
        if (w.isRemote) return;
        IBlockState s = w.getBlockState(e.getPos());
        EnumFacing f = s.getValue(nl.melonstudios.create.block.BlockDisplayLink.FACING);
        BlockPos src = e.getPos().offset(f.getOpposite());
        Map<Long, Integer> m = Store.of(w).metrics;
        int next = m.getOrDefault(e.getPos().toLong(), 0) + (e.getEntityPlayer().isSneaking() ? -1 : 1);
        m.put(e.getPos().toLong(), next);
        Store.of(w).markDirty();
        String name = Status.metricName(w, src, next);
        e.getEntityPlayer().sendStatusMessage(new net.minecraft.util.text.TextComponentTranslation("pipesnphysics.display_source.pipe_metric.title")
                .appendText(": ").appendSibling(new net.minecraft.util.text.TextComponentTranslation(metricKey(w, src, name)))
                .setStyle(new net.minecraft.util.text.Style().setColor(TextFormatting.GOLD)), true);
    }

    static String metricKey(World w, BlockPos src, String name) {
        TileEntity te = w.getTileEntity(src);
        String kind = te instanceof TileEntityMechanicalPump ? "pump" : te instanceof nl.melonstudios.create.tileentity.TileEntityFluidTank ? "tank" : "pipe";
        return "pipesnphysics.display_source." + kind + "_metric." + name;
    }

    // ------------------------------------------------------------------ commands

    /** /pipegraph: the network at your crosshair as chat lines + a 10 s overlay (the original's PipeGraphCommand) */
    static final class GraphCommand extends CommandBase {
        @Override public String getName() { return "pipegraph"; }
        @Override public String getUsage(ICommandSender s) { return "/pipegraph [x y z]"; }
        @Override public int getRequiredPermissionLevel() { return 2; }

        @Override
        public void execute(MinecraftServer server, ICommandSender sender, String[] args) throws CommandException {
            World w = sender.getEntityWorld();
            BlockPos pos;
            if (args.length >= 3) pos = parseBlockPos(sender, args, 0, false);
            else {
                EntityPlayerMP pl = getCommandSenderAsPlayer(sender);
                Vec3d eye = pl.getPositionEyes(1), end = eye.add(pl.getLookVec().scale(16));
                RayTraceResult r = w.rayTraceBlocks(eye, end, false, false, true);
                if (r == null || r.typeOfHit != RayTraceResult.Type.BLOCK) throw new CommandException("Not looking at a block");
                pos = r.getBlockPos();
            }
            Engine en = Engine.of(w);
            Net n = en.netFor(pos);
            if (n == null) { sender.sendMessage(new TextComponentString(TextFormatting.RED + "No pipe network at " + pos)); return; }
            Set<Integer> regions = new HashSet<>();
            double held = 0, through = 0;
            for (int i = 0; i < n.n; i++) { if (n.region[i] >= 0) regions.add(n.region[i]); if (!n.C[i].empty()) held += n.C[i].amount; through = Math.max(through, n.flow[i]); }
            sender.sendMessage(new TextComponentString(TextFormatting.GOLD + "Pipe network: " + TextFormatting.WHITE + n.n + " pipes, " + n.ports.size() + " ports, "
                    + n.linkBlocks.size() + " pumps/valves, " + regions.size() + " full regions, " + n.fittings + " fittings"));
            sender.sendMessage(new TextComponentString(TextFormatting.GRAY + " holds " + Math.round(held) + " mB" + (n.fluid != null ? " of " + n.fluid.getName() : "")
                    + ", peak flow " + Status.fmt(through) + " mB/t, " + (n.asleep ? "asleep" : "awake") + (n.mixed ? ", MIXED fluids" : "")));
            for (Port p : n.ports)
                sender.sendMessage(new TextComponentString(TextFormatting.GRAY + " port " + new String[]{"tank", "machine", "fluid body", "open end", "sink"}[p.kind] + " at "
                        + p.at.getX() + " " + p.at.getY() + " " + p.at.getZ() + " (" + p.face.getName() + ")" + (p.fluid != null ? " " + p.fluid.getName() + " " + Math.round(p.amount) + " mB" : "")
                        + (p.kind != Port.OPEN && p.fluid != null ? " surface y " + Status.fmt(p.surfaceY) : "") + " moved " + Status.fmt(p.moved)));
            if (args.length >= 4 && args[3].equals("cells")) for (int i = 0; i < n.n; i++) {
                BlockPos b = BlockPos.fromLong(n.P[i]);
                String line = String.format("cell %d %d %d amt %.1f reg %d J %.2f pressed %b lock %d flow %.1f dir %d fed %b",
                        b.getX(), b.getY(), b.getZ(), n.C[i].amount, n.region[i], n.J[i], n.pressed[i], n.airLock[i], n.flow[i], n.dir[i], n.pumpFed());
                LOG.info(line);
            }
            PnpNet.Graph g = new PnpNet.Graph();
            for (int i = 0; i < n.n; i++) {
                int links = 0; for (int k = 0; k < 6; k++) if (n.NB[i][k] >= 0) links++;
                int colour = n.C[i].empty() ? 0x888888 : n.flow[i] > 0.05 ? 0x33ccff : n.region[i] >= 0 ? 0xcc33cc : 0x3366ff;
                g.nodes.add(new long[]{n.P[i], links > 2 ? 3 : 0, colour});
            }
            for (Port p : n.ports) g.nodes.add(new long[]{p.at.toLong(), 1, 0x33ff33});
            for (long l : n.linkBlocks) g.nodes.add(new long[]{l, 2, 0xff9933});
            if (sender instanceof EntityPlayerMP) PnpNet.NET.sendTo(g, (EntityPlayerMP) sender);
        }
    }

    /** /pnpinfo x y z: the goggle lines the server would send for a block (testing) */
    static final class InfoCommand extends CommandBase {
        @Override public String getName() { return "pnpinfo"; }
        @Override public String getUsage(ICommandSender s) { return "/pnpinfo <x> <y> <z>"; }
        @Override public int getRequiredPermissionLevel() { return 2; }

        @Override
        public void execute(MinecraftServer server, ICommandSender sender, String[] args) throws CommandException {
            if (args.length < 3) throw new CommandException(this.getUsage(sender));
            World w = sender.getEntityWorld();
            BlockPos pos = parseBlockPos(sender, args, 0, false);
            Engine.of(w).netFor(pos);
            StringBuilder sb = new StringBuilder(String.valueOf(w.getBlockState(pos).getBlock().getRegistryName()));
            for (String l : Status.goggles(w, pos)) sb.append(" | ").append(TextFormatting.getTextWithoutFormattingCodes(Status.plain(l)));
            Store.Cell c = Store.of(w).peek(pos.toLong());
            if (c != null && !c.empty()) sb.append(" | cell ").append(c.fluid.getName()).append(' ').append(Status.fmt(c.amount));
            TileEntity te = w.getTileEntity(pos);
            if (te instanceof nl.melonstudios.create.tileentity.TileEntityKinetic) {
                nl.melonstudios.create.tileentity.TileEntityKinetic k = (nl.melonstudios.create.tileentity.TileEntityKinetic) te;
                sb.append(" | speed ").append(k.getSpeed()).append(" stress ").append(k.stress).append('/').append(k.capacity);
            }
            if (te != null && te.hasCapability(CapabilityFluidHandler.FLUID_HANDLER_CAPABILITY, null)) {
                for (net.minecraftforge.fluids.capability.IFluidTankProperties p : te.getCapability(CapabilityFluidHandler.FLUID_HANDLER_CAPABILITY, null).getTankProperties())
                    if (p.getContents() != null) sb.append(" | tank ").append(p.getContents().getFluid().getName()).append(' ').append(p.getContents().amount).append('/').append(p.getCapacity());
            }
            sender.sendMessage(new TextComponentString(sb.toString()));
            LOG.info(sb.toString());
        }
    }

    /** /pnpfill x y z fluid mB: fill (or with a negative amount drain) a tank / machine through its fluid handler (testing) */
    static final class FillCommand extends CommandBase {
        @Override public String getName() { return "pnpfill"; }
        @Override public String getUsage(ICommandSender s) { return "/pnpfill <x> <y> <z> <fluid> <mB> [x2 y2 z2]"; }
        @Override public int getRequiredPermissionLevel() { return 2; }

        @Override
        public void execute(MinecraftServer server, ICommandSender sender, String[] args) throws CommandException {
            if (args.length < 5) throw new CommandException(this.getUsage(sender));
            World w = sender.getEntityWorld();
            BlockPos pos = parseBlockPos(sender, args, 0, false);
            net.minecraftforge.fluids.Fluid f = net.minecraftforge.fluids.FluidRegistry.getFluid(args[3]);
            int amt = parseInt(args[4]);
            if (f == null) throw new CommandException("No fluid " + args[3]);
            TileEntity te = w.getTileEntity(pos);
            int done;
            if (te != null && te.hasCapability(CapabilityFluidHandler.FLUID_HANDLER_CAPABILITY, null)) {
                net.minecraftforge.fluids.capability.IFluidHandler h = te.getCapability(CapabilityFluidHandler.FLUID_HANDLER_CAPABILITY, null);
                if (amt >= 0) done = h.fill(new net.minecraftforge.fluids.FluidStack(f, amt), true);
                else { net.minecraftforge.fluids.FluidStack d = h.drain(new net.minecraftforge.fluids.FluidStack(f, -amt), true); done = d == null ? 0 : -d.amount; }
            } else if (w.getBlockState(pos).getBlock() instanceof IPipe) {
                // optional x2 y2 z2: every pipe in the box at once (primes a siphon in one tick)
                BlockPos to = args.length >= 8 ? parseBlockPos(sender, args, 5, false) : pos;
                done = 0;
                for (BlockPos q : BlockPos.getAllInBox(pos, to)) {
                    if (!(w.getBlockState(q).getBlock() instanceof IPipe)) continue;
                    Store.Cell c = Store.of(w).get(q.toLong());
                    c.fluid = amt > 0 ? f : null; c.amount = Math.max(0, Math.min(PnpConfig.flowScaling.pipeVolumePerCell, amt));
                    Engine.markChanged(w, q);
                    done += (int) c.amount;
                }
            } else throw new CommandException("Nothing holding fluid at " + pos);
            sender.sendMessage(new TextComponentString("pnpfill " + done + " mB " + f.getName()));
        }
    }

    @SuppressWarnings("unused")
    static boolean isPlayer(Object o) { return o instanceof EntityPlayer; }
}
