package com.pride.pipesnphysics;

import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagList;
import net.minecraft.world.World;
import net.minecraft.world.storage.WorldSavedData;
import net.minecraftforge.fluids.Fluid;
import net.minecraftforge.fluids.FluidRegistry;

import java.util.HashMap;
import java.util.Map;

/**
 * The fluid that really sits in each pipe block (the original's PipeStore), saved with the dimension. Pipes are plain
 * blocks in Create Legacy+, so contents live here keyed by position, not in a tile entity.
 */
public class Store extends WorldSavedData {
    public static final String NAME = "pipesnphysics_cells";

    public static final class Cell {
        public Fluid fluid;
        public double amount;
        public boolean empty() { return this.fluid == null || this.amount < 0.001; }
        public void clear() { this.fluid = null; this.amount = 0; }
    }

    public final Map<Long, Cell> cells = new HashMap<>();
    /** display link pos -> chosen metric */
    public final Map<Long, Integer> metrics = new HashMap<>();
    /** pipes placed since the add-on came in: only these may be open ends (config openEnds = NEW_PIPES) */
    public final java.util.Set<Long> newPipes = new java.util.HashSet<>();

    public Store() { super(NAME); }
    public Store(String name) { super(name); }

    public static Store of(World w) {
        Store s = (Store) w.getPerWorldStorage().getOrLoadData(Store.class, NAME);
        if (s == null) { s = new Store(); w.getPerWorldStorage().setData(NAME, s); }
        return s;
    }

    public Cell get(long pos) { return this.cells.computeIfAbsent(pos, k -> new Cell()); }

    public Cell peek(long pos) { return this.cells.get(pos); }

    @Override
    public void readFromNBT(NBTTagCompound nbt) {
        this.cells.clear();
        NBTTagList l = nbt.getTagList("Cells", 10);
        for (int i = 0; i < l.tagCount(); i++) {
            NBTTagCompound t = l.getCompoundTagAt(i);
            Fluid f = FluidRegistry.getFluid(t.getString("F"));
            if (f == null) continue;
            Cell c = new Cell();
            c.fluid = f;
            c.amount = t.getDouble("A");
            this.cells.put(t.getLong("P"), c);
        }
        NBTTagList m = nbt.getTagList("Metrics", 10);
        this.newPipes.clear();
        for (net.minecraft.nbt.NBTBase t : nbt.getTagList("NewPipes", 4)) this.newPipes.add(((net.minecraft.nbt.NBTTagLong) t).getLong());
        for (int i = 0; i < m.tagCount(); i++) this.metrics.put(m.getCompoundTagAt(i).getLong("P"), m.getCompoundTagAt(i).getInteger("M"));
    }

    @Override
    public NBTTagCompound writeToNBT(NBTTagCompound nbt) {
        NBTTagList l = new NBTTagList();
        for (Map.Entry<Long, Cell> e : this.cells.entrySet()) {
            if (e.getValue().empty()) continue;
            NBTTagCompound t = new NBTTagCompound();
            t.setLong("P", e.getKey());
            t.setString("F", e.getValue().fluid.getName());
            t.setDouble("A", e.getValue().amount);
            l.appendTag(t);
        }
        nbt.setTag("Cells", l);
        NBTTagList m = new NBTTagList();
        for (Map.Entry<Long, Integer> e : this.metrics.entrySet()) { NBTTagCompound t = new NBTTagCompound(); t.setLong("P", e.getKey()); t.setInteger("M", e.getValue()); m.appendTag(t); }
        nbt.setTag("Metrics", m);
        NBTTagList np = new NBTTagList();
        for (long p : this.newPipes) np.appendTag(new net.minecraft.nbt.NBTTagLong(p));
        nbt.setTag("NewPipes", np);
        return nbt;
    }
}
