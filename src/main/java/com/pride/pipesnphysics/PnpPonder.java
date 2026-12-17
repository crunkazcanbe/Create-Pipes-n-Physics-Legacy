package com.pride.pipesnphysics;

import net.minecraft.block.Block;
import net.minecraft.block.state.IBlockState;
import net.minecraft.init.Blocks;
import net.minecraft.item.Item;
import net.minecraft.util.EnumFacing;
import net.minecraft.util.math.BlockPos;
import net.minecraftforge.fluids.Fluid;
import net.minecraftforge.fluids.FluidRegistry;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;
import nl.melonstudios.create.block.BlockKineticDirectionalBase;
import nl.melonstudios.create.block.BlockKineticRotatedPillarBase;
import nl.melonstudios.create.block.fluid.BlockAxisPipe;
import nl.melonstudios.create.block.fluid.BlockFluidValve;
import nl.melonstudios.create.init.BlockInit;
import nl.melonstudios.create.legacyplus.LPInit;
import nl.melonstudios.create.ponder.CreatePonderPlanBuilder;
import nl.melonstudios.create.tileentity.TileEntityFluidTank;
import nl.melonstudios.create.tileentity.fluid.TileEntityFluidValve;
import nl.melonstudios.create.tileentity.fluid.TileEntityGlassFluidPipe;
import nl.melonstudios.ponder.PonderContainer;
import nl.melonstudios.ponder.PonderRegistrar;
import nl.melonstudios.ponder.event.RegisterPondersEvent;
import nl.melonstudios.ponder.scene.IPonderSceneProvider;

import java.io.IOException;
import java.util.function.Consumer;

/**
 * The original's Ponder scenes (pipe_overview, pipe_gravity, equalizing_fluids, siphon, pump_intro, pump_vertically,
 * valve_throttle) with its own texts. Create Legacy+'s Ponder holds one plan per item, so an item's scenes run one
 * after another. The fluid is animated on the tiles (tank amounts, glass pipe levels), the same picture the engine
 * makes in the world. Texts go to the lang file via tools/gen_lang.py.
 */
public class PnpPonder {
    static final Fluid WATER = FluidRegistry.WATER;

    @SubscribeEvent
    public void ponders(RegisterPondersEvent e) {
        try { register(e.getRegistrar()); } catch (IOException x) { throw new RuntimeException("Pipes'n Physics ponders", x); }
    }

    static BlockPos p(int x, int y, int z) { return new BlockPos(x, y, z); }

    static void plan(PonderRegistrar r, IPonderSceneProvider base, String name, Consumer<CreatePonderPlanBuilder> plan, Block... items) {
        for (Block s : items)
            r.register(Item.getItemFromBlock(s), new PonderContainer(CreatePonderPlanBuilder.builder(name, b -> {
                b.setInitialScene("main");
                b.setInitialSubject(name);
                b.setInitialOffset(-2, -1, -3);
                clear(b);
                plan.accept(b);
            })).addSceneProvider("main", base));
    }

    static void clear(CreatePonderPlanBuilder b) {
        for (int x = 0; x < 5; x++) for (int y = 1; y < 9; y++) for (int z = 0; z < 5; z++) { b.removeTileEntity(p(x, y, z)); b.setBlock(p(x, y, z), Blocks.AIR.getDefaultState()); }   // a tile entity left on air crashes its renderer
    }

    static void tank(CreatePonderPlanBuilder b, BlockPos at, int height, int mb) {
        for (int y = 0; y < height; y++) {
            BlockPos q = at.up(y);
            b.setBlock(q, BlockInit.FLUID_TANK.getDefaultState());
            b.setTileEntity(q, TileEntityFluidTank::new, false);
        }
        level(b, at, height, mb);
    }

    /** a tank column's contents, bottom layer first (8000 mB a block, like the real tank) */
    static void level(CreatePonderPlanBuilder b, BlockPos at, int height, int mb) {
        int left = mb;
        for (int y = 0; y < height; y++) {
            final int here = Math.max(0, Math.min(TileEntityFluidTank.CAPACITY, left));
            left -= here;
            b.modifyTileEntity(at.up(y), TileEntityFluidTank.class, t -> t.tank.setFluid(here > 0 ? new FluidStack(WATER, here) : null));
        }
    }

    static void glass(CreatePonderPlanBuilder b, BlockPos at, EnumFacing.Axis axis) {
        b.setBlock(at, BlockInit.GLASS_FLUID_PIPE.getDefaultState().withProperty(BlockAxisPipe.AXIS, axis));
        b.setTileEntity(at, TileEntityGlassFluidPipe::new, false);
    }

    /** glass pipe contents: share 0..1 of a full pipe, flowing toward 'dir' (null = still) */
    static void fill(CreatePonderPlanBuilder b, BlockPos at, double share, EnumFacing dir) {
        final int amt = (int) Math.round(1000 * Math.max(0, Math.min(1, share)));
        b.modifyTileEntity(at, TileEntityGlassFluidPipe.class, t -> {
            t.stored = true;
            if (amt <= 0) { t.fluid = null; return; }
            FluidStack fs = new FluidStack(WATER, amt);
            fs.tag = new net.minecraft.nbt.NBTTagCompound();
            fs.tag.setBoolean("PnpFlow", dir != null);
            fs.tag.setByte("PnpDir", (byte) (dir == null ? 0 : dir.getIndex() + 1));
            t.fluid = fs;
        });
    }

    static void kin(CreatePonderPlanBuilder b, BlockPos pos, IBlockState st) {
        b.setBlock(pos, st);
        b.setTileEntity(pos, () -> st.getBlock().createTileEntity(null, st), false);
    }

    static IBlockState dir(Block blk, EnumFacing f) { return blk.getDefaultState().withProperty(BlockKineticDirectionalBase.FACING, f); }

    static IBlockState ax(Block blk, EnumFacing.Axis a) { return blk.getDefaultState().withProperty(BlockKineticRotatedPillarBase.AXIS, a); }

    /** run 'step' once a tick for n ticks with t going 0 -> 1 */
    static void animate(CreatePonderPlanBuilder b, int n, Consumer<Double> step) {
        for (int k = 0; k <= n; k++) { step.accept(k / (double) n); b.pause(1); }
    }

    static double ease(double t) { return 1 - (1 - t) * (1 - t); }

    static void register(PonderRegistrar r) throws IOException {
        IPonderSceneProvider base = IPonderSceneProvider.of(r.getClassNBT("assets/create/ponders/test.nbt"));

        // ---------------------------------------------------------------- pipe_overview -> pipe_gravity -> siphon
        plan(r, base, "pipesnphysics.pipe_overview", b -> {   // title: Pipes overview
            overview(b);
            clear(b);
            gravity(b);
            clear(b);
            siphon(b);
        }, BlockInit.FLUID_PIPE);

        plan(r, base, "pipesnphysics.pipe_gravity", PnpPonder::gravity, BlockInit.GLASS_FLUID_PIPE, BlockInit.ENCASED_FLUID_PIPE);
        plan(r, base, "pipesnphysics.siphon", PnpPonder::siphon, BlockInit.SMART_FLUID_PIPE);
        plan(r, base, "pipesnphysics.equalizing_fluids", PnpPonder::equalizing, BlockInit.FLUID_TANK);

        // ---------------------------------------------------------------- pump_intro -> pump_vertically
        plan(r, base, "pipesnphysics.pump_intro", b -> {   // title: Moving Fluids with Pumps
            pumpIntro(b);
            clear(b);
            pumpVertically(b);
        }, BlockInit.MECHANICAL_PUMP);

        plan(r, base, "pipesnphysics.valve_throttle", PnpPonder::valve, BlockInit.FLUID_VALVE, LPInit.VALVE_HANDLES[0]);
    }

    static void overview(CreatePonderPlanBuilder b) {
        tank(b, p(0, 1, 2), 2, 16000);
        tank(b, p(4, 1, 2), 2, 0);
        b.setBlock(p(1, 1, 2), BlockInit.FLUID_PIPE.getDefaultState());
        b.setBlock(p(2, 1, 2), BlockInit.FLUID_PIPE.getDefaultState());
        b.setBlock(p(3, 1, 2), BlockInit.FLUID_PIPE.getDefaultState());
        b.addTooltip(90, 2.5F, 1.5F, 2.5F, "Pipes carry fluid between tanks and machines");
        b.pause(100);
        glass(b, p(3, 1, 2), EnumFacing.Axis.X);
        b.addTooltip(100, 3.5F, 1.5F, 2.5F, "A Wrench turns a straight pipe into a windowed one, showing the fluid inside");
        b.pause(110);
        b.addTooltip(90, 3.5F, 1.5F, 2.5F, "Windowed pipes only run straight through, they cannot branch sideways");
        b.pause(100);
        kin(b, p(2, 1, 2), dir(BlockInit.MECHANICAL_PUMP, EnumFacing.EAST));
        kin(b, p(2, 2, 1), ax(BlockInit.COG_LARGE, EnumFacing.Axis.X));
        b.addTooltip(90, 2.5F, 1.5F, 2.5F, "A powered pump then drives the fluid through the run");
        b.pause(40);
        b.setSpeed(p(2, 1, 2), 32);
        b.setSpeed(p(2, 2, 1), -16);
        b.pause(60);
        b.addTooltip(110, 3.5F, 1.5F, 2.5F, "It takes time to travel, filling one pipe after another");
        animate(b, 40, t -> fill(b, p(3, 1, 2), t, EnumFacing.EAST));
        animate(b, 70, t -> { level(b, p(0, 1, 2), 2, (int) (16000 - 9000 * t)); level(b, p(4, 1, 2), 2, (int) (9000 * t)); });
        b.addTooltip(110, 3.5F, 1.5F, 2.5F, "Unlike in vanilla Create, each pipe really holds fluid, up to 250 mB");
        b.pause(120);
    }

    static void gravity(CreatePonderPlanBuilder b) {
        tank(b, p(0, 4, 2), 1, 8000);
        b.setBlock(p(0, 3, 2), BlockInit.CASING.getDefaultState());
        b.setBlock(p(0, 2, 2), BlockInit.CASING.getDefaultState());
        b.setBlock(p(0, 1, 2), BlockInit.CASING.getDefaultState());
        b.setBlock(p(1, 4, 2), BlockInit.FLUID_PIPE.getDefaultState());
        glass(b, p(1, 3, 2), EnumFacing.Axis.Y);
        glass(b, p(1, 2, 2), EnumFacing.Axis.Y);
        b.setBlock(p(1, 1, 2), BlockInit.FLUID_PIPE.getDefaultState());
        tank(b, p(2, 1, 2), 1, 0);
        b.addTooltip(90, 0.5F, 4.5F, 2.5F, "Fluid stored high up wants to come down");
        b.pause(100);
        b.addTooltip(110, 1.5F, 2.5F, 2.5F, "Through pipes it flows downhill on its own, no pump needed");
        animate(b, 30, t -> { fill(b, p(1, 3, 2), Math.min(1, t * 2), EnumFacing.DOWN); fill(b, p(1, 2, 2), Math.max(0, t * 2 - 1), EnumFacing.DOWN); });
        animate(b, 80, t -> { level(b, p(0, 4, 2), 1, (int) (8000 - 6000 * ease(t))); level(b, p(2, 1, 2), 1, (int) (6000 * ease(t))); });
        fill(b, p(1, 3, 2), 0.05, null);
        fill(b, p(1, 2, 2), 0.05, null);
        b.addTooltip(100, 2.5F, 1.5F, 2.5F, "It rests at the lowest spot it can reach, until something pushes it");
        b.pause(110);
        b.addTooltip(100, 0.5F, 4.5F, 2.5F, "A tank only drains while its fluid stands above the pipe opening");
        b.pause(110);
        b.addTooltip(110, 0.5F, 4.2F, 2.5F, "Fluid below the opening stays behind, so connect as low as you can");
        b.pause(120);
    }

    static void equalizing(CreatePonderPlanBuilder b) {
        tank(b, p(0, 1, 2), 3, 24000);
        tank(b, p(4, 1, 2), 3, 0);
        b.setBlock(p(1, 1, 2), BlockInit.FLUID_PIPE.getDefaultState());
        glass(b, p(2, 1, 2), EnumFacing.Axis.X);
        b.setBlock(p(3, 1, 2), BlockInit.FLUID_PIPE.getDefaultState());
        fill(b, p(2, 1, 2), 1, null);
        b.addTooltip(100, 0.5F, 3.5F, 2.5F, "The higher the fluid stands, the harder it presses at the bottom");
        b.pause(110);
        b.addTooltip(110, 2.5F, 1.5F, 2.5F, "Connected by a pipe, the higher level pushes fluid toward the lower one");
        fill(b, p(2, 1, 2), 1, EnumFacing.EAST);
        // the flow follows the level difference: fast at first, slower and slower (an exponential approach)
        animate(b, 120, t -> { double s = 1 - Math.exp(-3.2 * t); level(b, p(0, 1, 2), 3, (int) (24000 - 12000 * s)); level(b, p(4, 1, 2), 3, (int) (12000 * s)); });
        b.addTooltip(90, 2.5F, 2.5F, 2.5F, "The flow slows down as the levels approach each other");
        animate(b, 60, t -> { double s = 1 - Math.exp(-3.2 * (1 + t)); s = s / (1 - Math.exp(-6.4)); level(b, p(0, 1, 2), 3, (int) (24000 - 12000 * Math.min(1, s))); level(b, p(4, 1, 2), 3, (int) (12000 * Math.min(1, s))); });
        level(b, p(0, 1, 2), 3, 12000);
        level(b, p(4, 1, 2), 3, 12000);
        fill(b, p(2, 1, 2), 1, null);
        b.addTooltip(100, 2.5F, 2.5F, 2.5F, "and stops once both surfaces stand at the same height");
        b.pause(110);
    }

    static void siphon(CreatePonderPlanBuilder b) {
        tank(b, p(0, 1, 2), 2, 16000);
        tank(b, p(4, 1, 1), 1, 0);
        for (int y = 1; y < 3; y++) for (int z = 1; z < 4; z++) b.setBlock(p(2, y, z), Blocks.STONEBRICK.getDefaultState());
        b.setBlock(p(1, 1, 2), BlockInit.FLUID_PIPE.getDefaultState());
        kin(b, p(1, 2, 2), dir(BlockInit.MECHANICAL_PUMP, EnumFacing.UP));
        kin(b, p(0, 2, 3), ax(BlockInit.COG_LARGE, EnumFacing.Axis.Y));
        b.setBlock(p(1, 3, 2), BlockInit.FLUID_PIPE.getDefaultState());
        glass(b, p(2, 3, 2), EnumFacing.Axis.X);
        b.setBlock(p(3, 3, 2), BlockInit.FLUID_PIPE.getDefaultState());
        glass(b, p(3, 2, 2), EnumFacing.Axis.Y);
        b.setBlock(p(3, 1, 2), BlockInit.FLUID_PIPE.getDefaultState());
        b.setBlock(p(3, 1, 1), BlockInit.FLUID_PIPE.getDefaultState());
        b.addTooltip(90, 0.5F, 2.5F, 2.5F, "This full tank must drain past the ridge");
        b.pause(100);
        b.addTooltip(100, 2.5F, 3.5F, 2.5F, "The pipe climbs over the ridge. Its highest point is called the crest");
        b.pause(110);
        b.addTooltip(90, 2.5F, 3.5F, 2.5F, "Nothing flows yet, because the pipe over the crest is dry");
        b.pause(100);
        b.addTooltip(90, 1.5F, 3.5F, 2.5F, "Fluid cannot climb into an empty pipe on its own");
        b.pause(100);
        b.addTooltip(110, 1.5F, 2.5F, 2.5F, "A pump whose lift reaches the crest can fill the line. This is called priming");
        b.setSpeed(p(1, 2, 2), 32);
        b.setSpeed(p(0, 2, 3), -16);
        animate(b, 50, t -> { fill(b, p(2, 3, 2), Math.min(1, t * 2), EnumFacing.EAST); fill(b, p(3, 2, 2), Math.max(0, t * 2 - 1), EnumFacing.DOWN); });
        b.pause(30);
        b.setSpeed(p(1, 2, 2), 0);
        b.setSpeed(p(0, 2, 3), 0);
        b.removeTileEntity(p(1, 2, 2));
        b.removeTileEntity(p(0, 2, 3));
        b.setBlock(p(1, 2, 2), BlockInit.FLUID_PIPE.getDefaultState());
        b.setBlock(p(0, 2, 3), Blocks.AIR.getDefaultState());
        b.addTooltip(90, 1.5F, 2.5F, 2.5F, "Once primed, the pump is no longer needed");
        b.pause(100);
        b.addTooltip(110, 3.5F, 2.5F, 2.5F, "This is a siphon. The height difference keeps it flowing on its own");
        animate(b, 110, t -> { double s = 1 - Math.exp(-2.5 * t); level(b, p(0, 1, 2), 2, (int) (16000 - 7000 * s)); level(b, p(4, 1, 1), 1, (int) (7000 * s)); });
        b.addTooltip(110, 3.5F, 1.5F, 1.5F, "It runs until the surfaces level out, or air enters the pipe");
        b.pause(120);
    }

    static void pumpIntro(CreatePonderPlanBuilder b) {
        tank(b, p(0, 1, 2), 2, 16000);
        tank(b, p(4, 1, 2), 2, 0);
        b.setBlock(p(1, 1, 2), BlockInit.FLUID_PIPE.getDefaultState());
        kin(b, p(2, 1, 2), dir(BlockInit.MECHANICAL_PUMP, EnumFacing.EAST));
        kin(b, p(2, 2, 1), ax(BlockInit.COG_LARGE, EnumFacing.Axis.X));
        kin(b, p(1, 2, 1), ax(BlockInit.SHAFT, EnumFacing.Axis.X));
        glass(b, p(3, 1, 2), EnumFacing.Axis.X);
        b.addTooltip(90, 0.5F, 2.5F, 2.5F, "Fluid sits in a tank until something moves it");
        b.pause(100);
        b.addTooltip(110, 2.5F, 1.5F, 2.5F, "A Mechanical Pump moves it through pipes, out of the side its arrow points");
        b.pause(120);
        b.addTooltip(90, 2.5F, 1.5F, 2.5F, "It only works while rotation powers it");
        b.setSpeed(p(2, 1, 2), 32);
        b.setSpeed(p(2, 2, 1), -16);
        b.setSpeed(p(1, 2, 1), -16);
        b.pause(100);
        b.addTooltip(100, 3.5F, 1.5F, 2.5F, "Watch the fluid travel, filling each pipe on its way");
        animate(b, 30, t -> fill(b, p(3, 1, 2), t, EnumFacing.EAST));
        animate(b, 70, t -> { level(b, p(0, 1, 2), 2, (int) (16000 - 2240 * t)); level(b, p(4, 1, 2), 2, (int) (2240 * t)); });
        b.addTooltip(110, 2.5F, 1.5F, 2.5F, "Faster rotation moves more fluid, but costs more Stress Units");
        b.setSpeed(p(2, 1, 2), 64);
        b.setSpeed(p(2, 2, 1), -32);
        b.setSpeed(p(1, 2, 1), -32);
        animate(b, 90, t -> { level(b, p(0, 1, 2), 2, (int) (13760 - 5760 * t)); level(b, p(4, 1, 2), 2, (int) (2240 + 5760 * t)); });
        b.pause(30);
    }

    static void pumpVertically(CreatePonderPlanBuilder b) {
        tank(b, p(0, 1, 2), 2, 16000);
        tank(b, p(4, 6, 2), 1, 0);
        for (int y = 1; y < 6; y++) b.setBlock(p(4, y, 2), BlockInit.CASING.getDefaultState());
        kin(b, p(1, 1, 2), dir(BlockInit.MECHANICAL_PUMP, EnumFacing.EAST));
        kin(b, p(1, 2, 1), ax(BlockInit.COG_LARGE, EnumFacing.Axis.X));
        b.setBlock(p(2, 1, 2), BlockInit.FLUID_PIPE.getDefaultState());
        for (int y = 2; y < 6; y++) glass(b, p(2, y, 2), EnumFacing.Axis.Y);
        b.setBlock(p(2, 6, 2), BlockInit.FLUID_PIPE.getDefaultState());
        b.setBlock(p(3, 6, 2), BlockInit.FLUID_PIPE.getDefaultState());
        b.addTooltip(90, 4.5F, 6.5F, 2.5F, "This tank sits high above the supply");
        b.pause(100);
        b.addTooltip(110, 2.5F, 4.5F, 2.5F, "Only the height of the climb matters, not the length of the pipe");
        b.pause(120);
        b.addTooltip(110, 1.5F, 1.5F, 2.5F, "Pumps push far better than they pull, so keep them close to the supply");
        b.pause(120);
        b.setSpeed(p(1, 1, 2), 12);
        b.setSpeed(p(1, 2, 1), -6);
        b.addTooltip(110, 2.5F, 3.5F, 2.5F, "At low speed this pump cannot lift the fluid all the way");
        // 12 RPM x 0.25 = 3 blocks of head over a supply surface at y 3: the column stops near y 4.5
        animate(b, 60, t -> { fill(b, p(2, 2, 2), Math.min(1, t * 2), EnumFacing.UP); fill(b, p(2, 3, 2), Math.max(0, Math.min(1, t * 2 - 1)), EnumFacing.UP); });
        animate(b, 20, t -> fill(b, p(2, 4, 2), 0.5 * t, EnumFacing.UP));
        fill(b, p(2, 2, 2), 1, null); fill(b, p(2, 3, 2), 1, null); fill(b, p(2, 4, 2), 0.5, null);
        b.pause(40);
        kin(b, p(2, 3, 2), dir(BlockInit.MECHANICAL_PUMP, EnumFacing.UP));
        kin(b, p(1, 3, 2), ax(BlockInit.COG_SMALL, EnumFacing.Axis.Y));
        b.setSpeed(p(2, 3, 2), 12);
        b.setSpeed(p(1, 3, 2), -12);
        b.addTooltip(100, 2.5F, 3.5F, 2.5F, "A second pump on the same line adds its lift on top");
        b.pause(110);
        b.addTooltip(110, 4.5F, 6.5F, 2.5F, "Together they reach the top, faster rotation would as well");
        animate(b, 30, t -> { fill(b, p(2, 4, 2), 0.5 + 0.5 * t, EnumFacing.UP); fill(b, p(2, 5, 2), t, EnumFacing.UP); });
        animate(b, 80, t -> { level(b, p(0, 1, 2), 2, (int) (16000 - 4000 * t)); level(b, p(4, 6, 2), 1, (int) (4000 * t)); });
        b.pause(30);
    }

    static void valve(CreatePonderPlanBuilder b) {
        tank(b, p(0, 1, 2), 3, 24000);
        tank(b, p(4, 1, 2), 3, 0);
        b.setBlock(p(1, 2, 2), BlockInit.FLUID_PIPE.getDefaultState());
        IBlockState v = BlockInit.FLUID_VALVE.getDefaultState().withProperty(BlockFluidValve.AXIS, EnumFacing.Axis.X).withProperty(BlockFluidValve.OPEN, true);
        b.setBlock(p(2, 2, 2), v);
        b.setTileEntity(p(2, 2, 2), TileEntityFluidValve::new, false);
        b.modifyTileEntity(p(2, 2, 2), TileEntityFluidValve.class, t -> { t.pointer = t.prevPointer = 1; });
        IBlockState handle = LPInit.VALVE_HANDLES[0].getDefaultState().withProperty(BlockKineticDirectionalBase.FACING, EnumFacing.UP);
        kin(b, p(2, 1, 2), handle);
        glass(b, p(3, 2, 2), EnumFacing.Axis.X);
        b.addTooltip(90, 2.5F, 2.5F, 2.5F, "A Fluid Valve sits in a pipe and starts fully open");
        fill(b, p(3, 2, 2), 1, EnumFacing.EAST);
        animate(b, 90, t -> { level(b, p(0, 1, 2), 3, (int) (24000 - 3000 * t)); level(b, p(4, 1, 2), 3, (int) (3000 * t)); });
        b.addTooltip(100, 2.5F, 1.5F, 2.5F, "Turning the handle winds the valve shut, and the flow stops");
        b.setSpeed(p(2, 1, 2), -32);
        b.setSpeed(p(2, 2, 2), -32);
        animate(b, 20, t -> b.modifyTileEntity(p(2, 2, 2), TileEntityFluidValve.class, x -> { x.prevPointer = x.pointer; x.pointer = (float) (1 - t); }));
        b.setSpeed(p(2, 1, 2), 0);
        b.setSpeed(p(2, 2, 2), 0);
        fill(b, p(3, 2, 2), 1, null);
        b.pause(90);
        b.addTooltip(90, 2.5F, 2.5F, 2.5F, "It holds its position while the handle rests");
        b.pause(100);
        b.setSpeed(p(2, 1, 2), 32);
        b.setSpeed(p(2, 2, 2), 32);
        animate(b, 10, t -> b.modifyTileEntity(p(2, 2, 2), TileEntityFluidValve.class, x -> { x.prevPointer = x.pointer; x.pointer = (float) (0.5 * t); }));
        b.setSpeed(p(2, 1, 2), 0);
        b.setSpeed(p(2, 2, 2), 0);
        b.addTooltip(110, 2.5F, 2.5F, 2.5F, "A valve stopped halfway lets only half the flow through");
        fill(b, p(3, 2, 2), 1, EnumFacing.EAST);
        animate(b, 110, t -> { level(b, p(0, 1, 2), 3, (int) (21000 - 1500 * t)); level(b, p(4, 1, 2), 3, (int) (3000 + 1500 * t)); });
        b.addTooltip(110, 2.5F, 1.5F, 2.5F, "A Valve Handle turns the valve by a set amount with each use");
        b.pause(120);
        b.addTooltip(110, 2.5F, 2.5F, 1.5F, "A dial on its side can restrict the direction, so fluid passes one way only");
        b.modifyTileEntity(p(2, 2, 2), TileEntityFluidValve.class, x -> x.addonData.setInteger("Dir", Valves.FORWARD));
        b.setSpeed(p(2, 1, 2), 32);
        b.setSpeed(p(2, 2, 2), 32);
        animate(b, 10, t -> b.modifyTileEntity(p(2, 2, 2), TileEntityFluidValve.class, x -> { x.prevPointer = x.pointer; x.pointer = (float) (0.5 + 0.5 * t); }));
        b.setSpeed(p(2, 1, 2), 0);
        b.setSpeed(p(2, 2, 2), 0);
        animate(b, 60, t -> { level(b, p(0, 1, 2), 3, (int) (19500 - 9000 * t)); level(b, p(4, 1, 2), 3, (int) (4500 + 9000 * t)); });
        level(b, p(0, 1, 2), 3, 8000);
        level(b, p(4, 1, 2), 3, 16000);
        fill(b, p(3, 2, 2), 1, null);
        b.addTooltip(110, 4.5F, 3.5F, 2.5F, "The far tank now stands higher, but cannot push back through the valve");
        b.pause(120);
        b.modifyTileEntity(p(2, 2, 2), TileEntityFluidValve.class, x -> x.addonData.setInteger("Dir", Valves.BOTH));
        b.addTooltip(110, 2.5F, 2.5F, 2.5F, "Allowed both ways again, the higher side drains back");
        fill(b, p(3, 2, 2), 1, EnumFacing.WEST);
        animate(b, 100, t -> { double s = 1 - Math.exp(-3 * t); level(b, p(0, 1, 2), 3, (int) (8000 + 4000 * s)); level(b, p(4, 1, 2), 3, (int) (16000 - 4000 * s)); });
        b.pause(20);
    }
}
