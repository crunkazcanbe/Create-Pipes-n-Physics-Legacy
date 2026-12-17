package com.pride.pipesnphysics;

import net.minecraft.block.Block;
import net.minecraft.block.state.IBlockState;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.BufferBuilder;
import net.minecraft.client.renderer.GlStateManager;
import net.minecraft.client.renderer.RenderGlobal;
import net.minecraft.client.renderer.Tessellator;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.renderer.texture.TextureMap;
import net.minecraft.client.renderer.tileentity.TileEntitySpecialRenderer;
import net.minecraft.client.renderer.vertex.DefaultVertexFormats;
import net.minecraft.client.resources.I18n;
import net.minecraft.entity.Entity;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.item.ItemStack;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.EnumFacing;
import net.minecraft.util.EnumHand;
import net.minecraft.util.ResourceLocation;
import net.minecraft.util.math.AxisAlignedBB;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.RayTraceResult;
import net.minecraft.util.math.Vec3d;
import net.minecraft.util.text.TextComponentString;
import net.minecraft.world.World;
import net.minecraftforge.client.event.RenderWorldLastEvent;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.entity.player.PlayerInteractEvent;
import net.minecraftforge.fluids.FluidRegistry;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.fml.client.registry.ClientRegistry;
import net.minecraftforge.fml.common.eventhandler.EventPriority;
import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;
import net.minecraftforge.fml.common.gameevent.TickEvent;
import nl.melonstudios.create.block.actor.BlockMechanicalPump;
import nl.melonstudios.create.block.fluid.BlockAxisPipe;
import nl.melonstudios.create.block.fluid.BlockFluidValve;
import nl.melonstudios.create.block.fluid.IPipe;
import nl.melonstudios.create.client.FluidFX;
import nl.melonstudios.create.init.ItemInit;
import nl.melonstudios.create.item.ItemGoggles;
import nl.melonstudios.create.tileentity.fluid.TileEntityFluidValve;
import nl.melonstudios.create.tileentity.fluid.TileEntityGlassFluidPipe;
import nl.melonstudios.create.util.interfaces.IGoggleInfo;
import org.lwjgl.opengl.GL11;

import java.util.*;

/**
 * Client side: goggle readouts (asked of the server, the original's PipeStatusClient), glass pipes drawn at their real
 * level with the fluid scrolling the way it flows, the pump reach overlay, one-way valve arrows, the pipe-swap ghost +
 * hint, pour particles at open ends, the /pipegraph overlay and the Ponder scenes.
 */
public class PnpClient extends PipesNPhysics.Proxy {
    static final ResourceLocation ARROW = new ResourceLocation(PipesNPhysics.MODID, "textures/misc/pipe_arrow.png");
    private final Map<Long, Object[]> status = new HashMap<>();   // pos -> {lines, time}
    private long asked, askedAt;
    private PnpNet.Range range;
    private long rangeUntil, rangeAsked;
    private final List<long[]> graph = new ArrayList<>();
    private long graphUntil;

    @Override
    public void preInit() {
        MinecraftForge.EVENT_BUS.register(this);
        MinecraftForge.EVENT_BUS.register(new PnpPonder());
        IGoggleInfo.EXTRA.add(this::goggles);
        // /pnpscroll [n]: turn the mouse wheel n notches at the crosshair (testing the pump / valve dials without a mouse)
        net.minecraftforge.client.ClientCommandHandler.instance.registerCommand(new net.minecraft.command.CommandBase() {
            @Override public String getName() { return "pnpscroll"; }
            @Override public String getUsage(net.minecraft.command.ICommandSender s) { return "/pnpscroll [notches]"; }
            @Override public int getRequiredPermissionLevel() { return 0; }
            @Override public void execute(net.minecraft.server.MinecraftServer server, net.minecraft.command.ICommandSender sender, String[] args) {
                int n = args.length > 0 ? Integer.parseInt(args[0]) : 1;
                for (int i = 0; i < Math.abs(n); i++) Minecraft.getMinecraft().player.inventory.changeCurrentItem(n > 0 ? 1 : -1);
            }
        });
    }

    @Override
    public void postInit() {
        ClientRegistry.bindTileEntitySpecialRenderer(TileEntityGlassFluidPipe.class, new GlassLevel());
    }

    static boolean goggled() {
        EntityPlayer p = Minecraft.getMinecraft().player;
        return p != null && p.inventory.armorInventory.get(3).getItem() instanceof ItemGoggles;
    }

    // ------------------------------------------------------------------ goggles

    private void goggles(World w, BlockPos pos, IBlockState state, List<String> lines) {
        if (!PnpConfig.client.showPipeGoggleInfo || !PnpConfig.enableEngine) return;
        Block b = state.getBlock();
        if (!(b instanceof IPipe || b instanceof BlockMechanicalPump)) return;
        long key = pos.toLong(), now = w.getTotalWorldTime();
        if (key != this.asked || now - this.askedAt >= 5) {
            this.asked = key; this.askedAt = now;
            PnpNet.NET.sendToServer(new PnpNet.StatusReq(pos));
        }
        Object[] c = this.status.get(key);
        if (c == null || now - (Long) c[1] > 40) return;
        @SuppressWarnings("unchecked") List<String> l = (List<String>) c[0];
        for (String line : l) lines.add(format(line));
    }

    static String format(String line) {
        StringBuilder sb = new StringBuilder();
        for (String t : line.split(Status.SEP)) sb.append(t.startsWith("#") ? I18n.format(t.substring(1)) : t);
        return sb.toString();
    }

    @Override
    public void lines(long pos, List<String> lines) {
        Minecraft.getMinecraft().addScheduledTask(() -> {
            World w = Minecraft.getMinecraft().world;
            if (w != null) this.status.put(pos, new Object[]{lines, w.getTotalWorldTime()});
            if (this.status.size() > 64) this.status.clear();
        });
    }

    @Override
    public void range(PnpNet.Range r) {
        Minecraft.getMinecraft().addScheduledTask(() -> {
            this.range = r;
            this.rangeUntil = System.currentTimeMillis() + (PnpConfig.client.preservePumpRangeIndicator ? PnpConfig.client.pumpRangePreserveSeconds * 1000L : 600);
        });
    }

    @Override
    public void graph(List<long[]> nodes) {
        Minecraft.getMinecraft().addScheduledTask(() -> { this.graph.clear(); this.graph.addAll(nodes); this.graphUntil = System.currentTimeMillis() + 10000; });
    }

    /** pipes the server lets open onto the world (openEnds = NEW_PIPES); read from chunk render threads */
    private final Set<Long> newPipes = java.util.concurrent.ConcurrentHashMap.newKeySet();

    @Override
    public boolean newPipe(long pos) { return this.newPipes.contains(pos); }

    @Override
    public void newPipes(PnpNet.NewPipes m) {
        Minecraft.getMinecraft().addScheduledTask(() -> {
            if (m.reset) this.newPipes.clear();
            this.newPipes.addAll(m.add);
            this.newPipes.removeAll(m.remove);
            World w = Minecraft.getMinecraft().world;
            if (w == null) return;
            for (List<Long> l : Arrays.asList(m.add, m.remove)) for (long p : l) { BlockPos b = BlockPos.fromLong(p); w.markBlockRangeForRenderUpdate(b, b); }
        });
    }

    // ------------------------------------------------------------------ open-end pour particles (Create's FluidFX)

    @Override
    public void fx(List<Object[]> rows) {
        Minecraft.getMinecraft().addScheduledTask(() -> {
            Random R = new Random();
            for (Object[] r : rows) {
                FluidStack fs = new FluidStack(FluidRegistry.getFluid((String) r[2]), 1000);
                if (fs.getFluid() == null) continue;
                BlockPos pipe = BlockPos.fromLong((Long) r[0]);
                EnumFacing face = EnumFacing.getFront((Integer) r[1]);
                boolean out = (Boolean) r[3];
                FluidFX.rim(pipe, face, fs, out);
                if (out) {   // the stream leaving the mouth
                    Vec3d m = new Vec3d(pipe).addVector(0.5 + face.getFrontOffsetX() * 0.55, 0.5 + face.getFrontOffsetY() * 0.55, 0.5 + face.getFrontOffsetZ() * 0.55);
                    for (int i = 0; i < 3; i++) FluidFX.drip(m.addVector((R.nextDouble() - 0.5) * 0.2, (R.nextDouble() - 0.5) * 0.2, (R.nextDouble() - 0.5) * 0.2), fs);
                }
            }
        });
    }

    // ------------------------------------------------------------------ ticks: reach requests, swap hint

    @SubscribeEvent
    public void clientTick(TickEvent.ClientTickEvent e) {
        if (e.phase != TickEvent.Phase.END) return;
        Minecraft mc = Minecraft.getMinecraft();
        if (mc.world == null || mc.player == null || !PnpConfig.enableEngine) return;
        RayTraceResult hit = mc.objectMouseOver;
        BlockPos at = hit != null && hit.typeOfHit == RayTraceResult.Type.BLOCK ? hit.getBlockPos() : null;
        long now = mc.world.getTotalWorldTime();
        if (at != null && PnpConfig.client.showPumpReachOverlay && goggled() && mc.world.getBlockState(at).getBlock() instanceof BlockMechanicalPump && now - this.rangeAsked >= 10) {
            this.rangeAsked = now;
            PnpNet.NET.sendToServer(new PnpNet.RangeReq(at));
        }
        if (at != null && PnpConfig.client.enablePipeSwap && mc.player.isSneaking()) {
            Block held = PipeSwap.held(mc.player.getHeldItemMainhand());
            if (held != null && PipeSwap.result(mc.world, at, held, hit.sideHit, mc.player) != null && now % 10 == 0)
                mc.player.sendStatusMessage(new TextComponentString(I18n.format("pipesnphysics.gui.swap.hint", mc.gameSettings.keyBindUseItem.getDisplayName())), true);
        }
    }

    /** the swap is decided here (it follows the CLIENT config, like the original) and done by the server */
    @SubscribeEvent(priority = EventPriority.HIGH)
    public void rightClick(PlayerInteractEvent.RightClickBlock e) {
        if (!e.getWorld().isRemote || !PnpConfig.client.enablePipeSwap || !PnpConfig.enableEngine || !e.getEntityPlayer().isSneaking()) return;
        Block held = PipeSwap.held(e.getItemStack());
        if (held == null || e.getFace() == null || PipeSwap.result(e.getWorld(), e.getPos(), held, e.getFace(), e.getEntityPlayer()) == null) return;
        e.setCanceled(true);
        e.setCancellationResult(net.minecraft.util.EnumActionResult.SUCCESS);
        e.getEntityPlayer().swingArm(e.getHand());   // the server swaps on its own copy of this event (PipesNPhysics.swap)
    }

    // ------------------------------------------------------------------ world overlays

    @SubscribeEvent
    public void renderLast(RenderWorldLastEvent e) {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc.world == null || !PnpConfig.enableEngine) return;
        Entity cam = mc.getRenderViewEntity();
        if (cam == null) return;
        float pt = e.getPartialTicks();
        double cx = cam.lastTickPosX + (cam.posX - cam.lastTickPosX) * pt, cy = cam.lastTickPosY + (cam.posY - cam.lastTickPosY) * pt, cz = cam.lastTickPosZ + (cam.posZ - cam.lastTickPosZ) * pt;
        GlStateManager.pushMatrix();
        GlStateManager.translate(-cx, -cy, -cz);
        this.swapGhost(mc, pt);
        if (this.range != null && System.currentTimeMillis() < this.rangeUntil) this.reach(mc);
        if (PnpConfig.client.showValveDirectionArrows && (goggled() || mc.player.getHeldItemMainhand().getItem() == ItemInit.WRENCH)) this.valveArrows(mc, pt);
        if (!this.graph.isEmpty() && System.currentTimeMillis() < this.graphUntil) this.graphOverlay();
        GlStateManager.popMatrix();
    }

    /** green -> amber -> red as the reach runs out (the original's rampColor) */
    static int ramp(double share) {
        double s = Math.max(0, Math.min(1, share));
        int r, g;
        if (s > 0.5) { double t = (s - 0.5) * 2; r = (int) (255 * (1 - t) + 60 * t); g = (int) (200 * (1 - t) + 220 * t); }
        else { double t = s * 2; r = 230; g = (int) (60 * (1 - t) + 200 * t); }
        return r << 16 | g << 8 | 40;
    }

    private void reach(Minecraft mc) {
        beginTint();
        Tessellator t = Tessellator.getInstance();
        BufferBuilder bb = t.getBuffer();
        bb.begin(GL11.GL_QUADS, DefaultVertexFormats.POSITION_COLOR);
        for (long[] c : this.range.cells) {
            BlockPos p = BlockPos.fromLong(c[0]);
            IBlockState s = mc.world.getBlockState(p);
            if (!(s.getBlock() instanceof IPipe)) continue;
            AxisAlignedBB box = s.getBoundingBox(mc.world, p).offset(p).grow(0.02);
            if (c[2] >= 0) box = new AxisAlignedBB(box.minX, box.minY, box.minZ, box.maxX, Math.min(box.maxY, c[2] / 1000.0), box.maxZ);
            else if (c[2] < -1) box = new AxisAlignedBB(box.minX, Math.max(box.minY, (-c[2] - 1) / 1000.0), box.minZ, box.maxX, box.maxY, box.maxZ);
            if (box.maxY <= box.minY) continue;
            cube(bb, box, ramp(c[1] / 1000.0), 0.35F);
        }
        t.draw();
        endTint();
    }

    private void graphOverlay() {
        beginTint();
        GlStateManager.disableDepth();
        Tessellator t = Tessellator.getInstance();
        BufferBuilder bb = t.getBuffer();
        bb.begin(GL11.GL_QUADS, DefaultVertexFormats.POSITION_COLOR);
        for (long[] c : this.graph) {
            BlockPos p = BlockPos.fromLong(c[0]);
            double r = c[1] == 0 ? 0.08 : c[1] == 3 ? 0.14 : 0.3;
            cube(bb, new AxisAlignedBB(p).shrink(0.5 - r), (int) c[2], 0.6F);
        }
        t.draw();
        GlStateManager.enableDepth();
        endTint();
    }

    /** a sliding arrow through every one-way valve, pointing the way it lets fluid pass */
    private void valveArrows(Minecraft mc, float pt) {
        BlockPos me = mc.player.getPosition();
        mc.getTextureManager().bindTexture(ARROW);
        GlStateManager.enableBlend();
        GlStateManager.disableCull();
        GlStateManager.disableLighting();
        GlStateManager.blendFunc(GlStateManager.SourceFactor.SRC_ALPHA, GlStateManager.DestFactor.ONE_MINUS_SRC_ALPHA);
        GlStateManager.color(1, 1, 1, 1);
        Tessellator t = Tessellator.getInstance();
        BufferBuilder bb = t.getBuffer();
        bb.begin(GL11.GL_QUADS, DefaultVertexFormats.POSITION_TEX);
        double slide = ((mc.world.getTotalWorldTime() + pt) % 30) / 30.0;
        for (TileEntity te : mc.world.loadedTileEntityList) {
            if (!(te instanceof TileEntityFluidValve) || te.getPos().distanceSq(me) > 24 * 24) continue;
            TileEntityFluidValve v = (TileEntityFluidValve) te;
            int d = Valves.dir(v);
            if (d == Valves.BOTH) continue;
            IBlockState s = mc.world.getBlockState(te.getPos());
            if (!(s.getBlock() instanceof BlockFluidValve)) continue;
            EnumFacing f = d == Valves.REVERSE ? Valves.forward(s).getOpposite() : Valves.forward(s);
            Vec3d c = new Vec3d(te.getPos()).addVector(0.5, 0.5, 0.5).add(new Vec3d(f.getDirectionVec()).scale(slide - 0.5));
            arrow(bb, c, f, Valves.dialSide(s));
        }
        t.draw();
        GlStateManager.enableCull();
        GlStateManager.disableBlend();
        GlStateManager.enableLighting();
    }

    /** a 0.5-block arrow quad centred at c pointing along f, lying in the plane facing 'normal' (drawn on both sides of it) */
    private static void arrow(BufferBuilder bb, Vec3d c, EnumFacing f, EnumFacing normal) {
        Vec3d a = new Vec3d(f.getDirectionVec()).scale(0.25);
        Vec3d n = new Vec3d(normal.getDirectionVec());
        Vec3d side = a.crossProduct(n).normalize().scale(0.25);
        for (double off : new double[]{0.53, -0.53}) {
            Vec3d o = c.add(n.scale(off));
            Vec3d p0 = o.subtract(a).subtract(side), p1 = o.subtract(a).add(side), p2 = o.add(a).add(side), p3 = o.add(a).subtract(side);
            bb.pos(p0.x, p0.y, p0.z).tex(0, 1).endVertex();
            bb.pos(p1.x, p1.y, p1.z).tex(1, 1).endVertex();
            bb.pos(p2.x, p2.y, p2.z).tex(1, 0).endVertex();
            bb.pos(p3.x, p3.y, p3.z).tex(0, 0).endVertex();
        }
    }

    /** the swap preview: the block it would become, drawn as a translucent ghost */
    private void swapGhost(Minecraft mc, float pt) {
        if (!PnpConfig.client.enablePipeSwap || !mc.player.isSneaking()) return;
        RayTraceResult hit = mc.objectMouseOver;
        if (hit == null || hit.typeOfHit != RayTraceResult.Type.BLOCK) return;
        Block held = PipeSwap.held(mc.player.getHeldItemMainhand());
        if (held == null) return;
        IBlockState next = PipeSwap.result(mc.world, hit.getBlockPos(), held, hit.sideHit, mc.player);
        if (next == null) return;
        BlockPos p = hit.getBlockPos();
        mc.getTextureManager().bindTexture(TextureMap.LOCATION_BLOCKS_TEXTURE);
        GlStateManager.enableBlend();
        GlStateManager.blendFunc(GlStateManager.SourceFactor.CONSTANT_ALPHA, GlStateManager.DestFactor.ONE_MINUS_CONSTANT_ALPHA);
        org.lwjgl.opengl.GL14.glBlendColor(1, 1, 1, 0.55F);
        GlStateManager.pushMatrix();
        GlStateManager.translate(p.getX() - 0.001, p.getY() - 0.001, p.getZ() - 0.001);
        GlStateManager.scale(1.002, 1.002, 1.002);
        GlStateManager.rotate(-90, 0, 1, 0);
        GlStateManager.translate(0, 0, -1);
        mc.getBlockRendererDispatcher().renderBlockBrightness(next, 1.0F);
        GlStateManager.popMatrix();
        org.lwjgl.opengl.GL14.glBlendColor(1, 1, 1, 1);
        GlStateManager.blendFunc(GlStateManager.SourceFactor.SRC_ALPHA, GlStateManager.DestFactor.ONE_MINUS_SRC_ALPHA);
        GlStateManager.disableBlend();
    }

    static void beginTint() {
        GlStateManager.disableTexture2D();
        GlStateManager.disableLighting();
        GlStateManager.disableCull();
        GlStateManager.enableBlend();
        GlStateManager.depthMask(false);
        GlStateManager.blendFunc(GlStateManager.SourceFactor.SRC_ALPHA, GlStateManager.DestFactor.ONE_MINUS_SRC_ALPHA);
    }

    static void endTint() {
        GlStateManager.depthMask(true);
        GlStateManager.disableBlend();
        GlStateManager.enableCull();
        GlStateManager.enableLighting();
        GlStateManager.enableTexture2D();
    }

    static void cube(BufferBuilder bb, AxisAlignedBB b, int rgb, float a) {
        float r = (rgb >> 16 & 255) / 255F, g = (rgb >> 8 & 255) / 255F, bl = (rgb & 255) / 255F;
        double x0 = b.minX, y0 = b.minY, z0 = b.minZ, x1 = b.maxX, y1 = b.maxY, z1 = b.maxZ;
        double[][] q = {
                {x0, y0, z0, x1, y0, z0, x1, y0, z1, x0, y0, z1}, {x0, y1, z0, x0, y1, z1, x1, y1, z1, x1, y1, z0},
                {x0, y0, z0, x0, y1, z0, x1, y1, z0, x1, y0, z0}, {x0, y0, z1, x1, y0, z1, x1, y1, z1, x0, y1, z1},
                {x0, y0, z0, x0, y0, z1, x0, y1, z1, x0, y1, z0}, {x1, y0, z0, x1, y1, z0, x1, y1, z1, x1, y0, z1}};
        for (double[] v : q) for (int i = 0; i < 12; i += 3) bb.pos(v[i], v[i + 1], v[i + 2]).color(r, g, bl, a).endVertex();
    }

    @SuppressWarnings("unused")
    static void outline(AxisAlignedBB b) { RenderGlobal.drawSelectionBoundingBox(b, 1, 1, 1, 0.4F); }

    @SuppressWarnings("unused")
    static boolean holding(EntityPlayer p, ItemStack s, EnumHand h) { return p.getHeldItem(h) == s; }

    // ------------------------------------------------------------------ glass pipes at their real level

    /** Glass Fluid Pipe contents: the stored amount fills the pipe from its low side; flowing fluid scrolls along the pipe */
    public static class GlassLevel extends TileEntitySpecialRenderer<TileEntityGlassFluidPipe> {
        @Override
        public void render(TileEntityGlassFluidPipe te, double x, double y, double z, float pt, int destroyStage, float alpha) {
            FluidStack fs = te.fluid;
            if (fs == null || fs.getFluid() == null) return;
            IBlockState s = te.getWorld().getBlockState(te.getPos());
            if (!(s.getBlock() instanceof BlockAxisPipe)) return;
            float lo = 5.01F / 16F, hi = 10.99F / 16F;
            double level = te.stored && PnpConfig.client.pipeLevelRender ? Math.max(0, Math.min(1, fs.amount / 1000.0)) : 1;
            if (level <= 0.01) return;
            boolean gas = Props.gas(fs.getFluid());
            boolean flowing = fs.tag != null && fs.tag.getBoolean("PnpFlow");
            int dir = fs.tag != null ? fs.tag.getByte("PnpDir") - 1 : -1;
            EnumFacing.Axis axis = s.getValue(BlockAxisPipe.AXIS);
            float a = lo, b = hi, c = lo, d = hi, y0 = lo, y1 = hi;
            if (axis == EnumFacing.Axis.Y) {
                y0 = 0; y1 = 1;
                if (gas) y0 = (float) (1 - level); else y1 = (float) level;
            } else {
                if (axis == EnumFacing.Axis.X) { a = 0; b = 1; } else { c = 0; d = 1; }
                float h = (float) ((hi - lo) * level);
                if (gas) y0 = hi - h; else y1 = lo + h;
            }
            double scroll = 0;
            if (flowing && dir >= 0 && EnumFacing.getFront(dir).getAxis() == axis) {
                long t = te.getWorld().getTotalWorldTime();
                scroll = ((t + pt) * 0.05 * PnpConfig.client.pipeLevelFlowSpeed * Props.flowFactor(te.getWorld(), fs.getFluid())) % 1.0;
                if (EnumFacing.getFront(dir).getAxisDirection() == EnumFacing.AxisDirection.NEGATIVE) scroll = 1 - scroll;
            }
            box(fs, flowing, axis, scroll, x, y, z, a, y0, c, b, y1, d);
        }

        static void box(FluidStack fs, boolean flowing, EnumFacing.Axis axis, double scroll, double x, double y, double z, float a, float y0, float c, float b, float y1, float d) {
            TextureAtlasSprite sp = Minecraft.getMinecraft().getTextureMapBlocks().getAtlasSprite(
                    (flowing ? fs.getFluid().getFlowing(fs) : fs.getFluid().getStill(fs)).toString());
            int col = fs.getFluid().getColor(fs);
            float r = (col >> 16 & 255) / 255F, g = (col >> 8 & 255) / 255F, bl = (col & 255) / 255F;
            int light = Minecraft.getMinecraft().world.getCombinedLight(new BlockPos(x + 0.5 + Minecraft.getMinecraft().getRenderManager().viewerPosX,
                    y + 0.5 + Minecraft.getMinecraft().getRenderManager().viewerPosY, z + 0.5 + Minecraft.getMinecraft().getRenderManager().viewerPosZ), fs.getFluid().getLuminosity(fs));
            Minecraft.getMinecraft().getTextureManager().bindTexture(TextureMap.LOCATION_BLOCKS_TEXTURE);
            GlStateManager.pushMatrix();
            GlStateManager.translate(x, y, z);
            GlStateManager.disableLighting();
            GlStateManager.disableCull();
            GlStateManager.enableBlend();
            GlStateManager.blendFunc(GlStateManager.SourceFactor.SRC_ALPHA, GlStateManager.DestFactor.ONE_MINUS_SRC_ALPHA);
            net.minecraft.client.renderer.OpenGlHelper.setLightmapTextureCoords(net.minecraft.client.renderer.OpenGlHelper.lightmapTexUnit, light & 0xFFFF, light >> 16);
            Tessellator t = Tessellator.getInstance();
            BufferBuilder bb = t.getBuffer();
            bb.begin(GL11.GL_QUADS, DefaultVertexFormats.POSITION_TEX_COLOR);
            float s0 = (float) scroll;
            // u runs along the pipe for the long faces so the scroll follows the flow
            float[][] faces = {
                    {a, y0, c, b, y1, c}, {a, y0, d, b, y1, d},          // -z, +z
                    {a, y0, c, a, y1, d}, {b, y0, c, b, y1, d},          // -x, +x
                    {a, y0, c, b, y0, d}, {a, y1, c, b, y1, d}};         // -y, +y
            for (int k = 0; k < 6; k++) {
                float[] f = faces[k];
                float w, h;
                if (k < 2) { w = f[3] - f[0]; h = f[4] - f[1]; }
                else if (k < 4) { w = f[5] - f[2]; h = f[4] - f[1]; }
                else { w = f[3] - f[0]; h = f[5] - f[2]; }
                float off = axis == EnumFacing.Axis.Y ? 0 : s0;
                float voff = axis == EnumFacing.Axis.Y ? s0 : 0;
                float u0 = sp.getInterpolatedU(16 * off), u1 = sp.getInterpolatedU(Math.min(16, 16 * (off + Math.min(1 - off, w)))),
                        v0 = sp.getInterpolatedV(16 * voff), v1 = sp.getInterpolatedV(Math.min(16, 16 * (voff + Math.min(1 - voff, h))));
                if (k < 2) { quad(bb, f[0], f[1], f[2], f[3], f[1], f[2], f[3], f[4], f[2], f[0], f[4], f[2], u0, v0, u1, v1, r, g, bl); }
                else if (k < 4) { quad(bb, f[0], f[1], f[2], f[0], f[1], f[5], f[0], f[4], f[5], f[0], f[4], f[2], u0, v0, u1, v1, r, g, bl); }
                else { quad(bb, f[0], f[1], f[2], f[3], f[1], f[2], f[3], f[1], f[5], f[0], f[1], f[5], u0, v0, u1, v1, r, g, bl); }
            }
            t.draw();
            GlStateManager.enableCull();
            GlStateManager.disableBlend();
            GlStateManager.enableLighting();
            GlStateManager.popMatrix();
        }

        private static void quad(BufferBuilder bb, float x0, float y0, float z0, float x1, float y1, float z1, float x2, float y2, float z2, float x3, float y3, float z3,
                                 float u0, float v0, float u1, float v1, float r, float g, float b) {
            bb.pos(x0, y0, z0).tex(u0, v1).color(r, g, b, 1F).endVertex();
            bb.pos(x1, y1, z1).tex(u1, v1).color(r, g, b, 1F).endVertex();
            bb.pos(x2, y2, z2).tex(u1, v0).color(r, g, b, 1F).endVertex();
            bb.pos(x3, y3, z3).tex(u0, v0).color(r, g, b, 1F).endVertex();
        }
    }
}
