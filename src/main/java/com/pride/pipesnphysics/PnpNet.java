package com.pride.pipesnphysics;

import io.netty.buffer.ByteBuf;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;
import net.minecraftforge.fml.common.network.ByteBufUtils;
import net.minecraftforge.fml.common.network.NetworkRegistry;
import net.minecraftforge.fml.common.network.simpleimpl.IMessage;
import net.minecraftforge.fml.common.network.simpleimpl.IMessageHandler;
import net.minecraftforge.fml.common.network.simpleimpl.MessageContext;
import net.minecraftforge.fml.common.network.simpleimpl.SimpleNetworkWrapper;
import net.minecraftforge.fml.relauncher.Side;
import nl.melonstudios.create.tileentity.actor.TileEntityMechanicalPump;

import java.util.ArrayList;
import java.util.List;

/** packets (the original's EnginePackets): goggle status, pump reach, pour particles, /pipegraph overlay, open-end pipes */
public final class PnpNet {
    private PnpNet() {}
    public static final SimpleNetworkWrapper NET = NetworkRegistry.INSTANCE.newSimpleChannel(PipesNPhysics.MODID);

    static void register() {
        NET.registerMessage(StatusReq.H.class, StatusReq.class, 0, Side.SERVER);
        NET.registerMessage(Lines.H.class, Lines.class, 1, Side.CLIENT);
        NET.registerMessage(RangeReq.H.class, RangeReq.class, 2, Side.SERVER);
        NET.registerMessage(Range.H.class, Range.class, 3, Side.CLIENT);
        NET.registerMessage(Fx.H.class, Fx.class, 4, Side.CLIENT);
        NET.registerMessage(Graph.H.class, Graph.class, 6, Side.CLIENT);
        NET.registerMessage(NewPipes.H.class, NewPipes.class, 7, Side.CLIENT);
    }

    // ------------------------------------------------------------------ which pipes may be open ends (client draws the rim)

    public static class NewPipes implements IMessage {
        boolean reset;
        final List<Long> add = new ArrayList<>(), remove = new ArrayList<>();
        public NewPipes() {}
        @Override
        public void fromBytes(ByteBuf b) {
            this.reset = b.readBoolean();
            for (int i = b.readInt(); i > 0; i--) this.add.add(b.readLong());
            for (int i = b.readInt(); i > 0; i--) this.remove.add(b.readLong());
        }
        @Override
        public void toBytes(ByteBuf b) {
            b.writeBoolean(this.reset);
            b.writeInt(this.add.size()); for (long l : this.add) b.writeLong(l);
            b.writeInt(this.remove.size()); for (long l : this.remove) b.writeLong(l);
        }
        public static class H implements IMessageHandler<NewPipes, IMessage> {
            @Override public IMessage onMessage(NewPipes m, MessageContext ctx) { PipesNPhysics.proxy.newPipes(m); return null; }
        }
    }

    static void sendFx(World w, List<Object[]> fx) {
        Fx m = new Fx();
        m.rows.addAll(fx);
        if (fx.isEmpty()) return;
        BlockPos p = BlockPos.fromLong((Long) fx.get(0)[0]);
        NET.sendToAllAround(m, new NetworkRegistry.TargetPoint(w.provider.getDimension(), p.getX(), p.getY(), p.getZ(), 48));
    }

    // ------------------------------------------------------------------ goggles

    public static class StatusReq implements IMessage {
        long pos;
        public StatusReq() {}
        public StatusReq(BlockPos p) { this.pos = p.toLong(); }
        @Override public void fromBytes(ByteBuf b) { this.pos = b.readLong(); }
        @Override public void toBytes(ByteBuf b) { b.writeLong(this.pos); }
        public static class H implements IMessageHandler<StatusReq, IMessage> {
            @Override
            public IMessage onMessage(StatusReq m, MessageContext ctx) {
                EntityPlayerMP pl = ctx.getServerHandler().player;
                pl.getServerWorld().addScheduledTask(() -> {
                    BlockPos p = BlockPos.fromLong(m.pos);
                    if (pl.getDistanceSq(p) > 64 * 64 || !pl.world.isBlockLoaded(p)) return;
                    Lines r = new Lines();
                    r.pos = m.pos;
                    r.lines = Status.goggles(pl.world, p);
                    NET.sendTo(r, pl);
                });
                return null;
            }
        }
    }

    public static class Lines implements IMessage {
        long pos;
        List<String> lines = new ArrayList<>();
        public Lines() {}
        @Override public void fromBytes(ByteBuf b) { this.pos = b.readLong(); int n = b.readShort(); for (int i = 0; i < n; i++) this.lines.add(ByteBufUtils.readUTF8String(b)); }
        @Override public void toBytes(ByteBuf b) { b.writeLong(this.pos); b.writeShort(this.lines.size()); for (String s : this.lines) ByteBufUtils.writeUTF8String(b, s); }
        public static class H implements IMessageHandler<Lines, IMessage> {
            @Override public IMessage onMessage(Lines m, MessageContext ctx) { PipesNPhysics.proxy.lines(m.pos, m.lines); return null; }
        }
    }

    // ------------------------------------------------------------------ pump reach overlay

    public static class RangeReq implements IMessage {
        long pos;
        public RangeReq() {}
        public RangeReq(BlockPos p) { this.pos = p.toLong(); }
        @Override public void fromBytes(ByteBuf b) { this.pos = b.readLong(); }
        @Override public void toBytes(ByteBuf b) { b.writeLong(this.pos); }
        public static class H implements IMessageHandler<RangeReq, IMessage> {
            @Override
            public IMessage onMessage(RangeReq m, MessageContext ctx) {
                EntityPlayerMP pl = ctx.getServerHandler().player;
                pl.getServerWorld().addScheduledTask(() -> {
                    BlockPos p = BlockPos.fromLong(m.pos);
                    if (pl.getDistanceSq(p) > 64 * 64 || !(pl.world.getTileEntity(p) instanceof TileEntityMechanicalPump)) return;
                    Range r = Reach.of(pl.world, (TileEntityMechanicalPump) pl.world.getTileEntity(p));
                    if (r != null) NET.sendTo(r, pl);
                });
                return null;
            }
        }
    }

    /** cells a pump reaches: pos + how much of its reach is left there (1 = plenty, 0 = at the limit) */
    public static class Range implements IMessage {
        long pump;
        final List<long[]> cells = new ArrayList<>();   // {pos, share*1000, cutY*1000 (or -1)}
        public Range() {}
        @Override public void fromBytes(ByteBuf b) { this.pump = b.readLong(); int n = b.readInt(); for (int i = 0; i < n; i++) this.cells.add(new long[]{b.readLong(), b.readShort(), b.readInt()}); }
        @Override public void toBytes(ByteBuf b) { b.writeLong(this.pump); b.writeInt(this.cells.size()); for (long[] c : this.cells) { b.writeLong(c[0]); b.writeShort((int) c[1]); b.writeInt((int) c[2]); } }
        public static class H implements IMessageHandler<Range, IMessage> {
            @Override public IMessage onMessage(Range m, MessageContext ctx) { PipesNPhysics.proxy.range(m); return null; }
        }
    }

    // ------------------------------------------------------------------ pour particles at open ends

    public static class Fx implements IMessage {
        final List<Object[]> rows = new ArrayList<>();   // {pos, face, fluid name, out}
        public Fx() {}
        @Override
        public void fromBytes(ByteBuf b) {
            int n = b.readShort();
            for (int i = 0; i < n; i++) this.rows.add(new Object[]{b.readLong(), (int) b.readByte(), ByteBufUtils.readUTF8String(b), b.readBoolean()});
        }
        @Override
        public void toBytes(ByteBuf b) {
            b.writeShort(this.rows.size());
            for (Object[] r : this.rows) { b.writeLong((Long) r[0]); b.writeByte((Integer) r[1]); ByteBufUtils.writeUTF8String(b, (String) r[2]); b.writeBoolean((Boolean) r[3]); }
        }
        public static class H implements IMessageHandler<Fx, IMessage> {
            @Override public IMessage onMessage(Fx m, MessageContext ctx) { PipesNPhysics.proxy.fx(m.rows); return null; }
        }
    }

    // ------------------------------------------------------------------ /pipegraph overlay

    public static class Graph implements IMessage {
        final List<long[]> nodes = new ArrayList<>();   // {pos, kind (0 pipe, 1 handler, 2 pump, 3 junction), colour}
        public Graph() {}
        @Override public void fromBytes(ByteBuf b) { int n = b.readInt(); for (int i = 0; i < n; i++) this.nodes.add(new long[]{b.readLong(), b.readByte(), b.readInt()}); }
        @Override public void toBytes(ByteBuf b) { b.writeInt(this.nodes.size()); for (long[] c : this.nodes) { b.writeLong(c[0]); b.writeByte((int) c[1]); b.writeInt((int) c[2]); } }
        public static class H implements IMessageHandler<Graph, IMessage> {
            @Override public IMessage onMessage(Graph m, MessageContext ctx) { PipesNPhysics.proxy.graph(m.nodes); return null; }
        }
    }
}
