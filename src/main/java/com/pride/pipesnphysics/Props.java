package com.pride.pipesnphysics;

import net.minecraft.world.World;
import net.minecraftforge.fluids.Fluid;
import net.minecraftforge.fluids.FluidStack;

/** Fluid physics properties from Forge's fluid registry (density, viscosity, temperature) - the original's FluidKinds. */
public final class Props {
    private Props() {}

    /** lighter than air: rises instead of falls (Forge: negative density = gas) */
    public static boolean gas(Fluid f) { return f != null && (f.getDensity() < 0 || f.isGaseous()); }

    public static int density(Fluid f) { return f == null ? 1000 : f.getDensity(); }

    public static boolean molten(Fluid f) { return f != null && f.getTemperature() >= PnpConfig.flowScaling.moltenTemperatureKelvin; }

    /** viscosity in mPa*s as Forge stores it (water 1000, lava 6000), thinned for molten fluids in the Nether */
    public static double viscosity(World w, Fluid f) {
        double v = f == null ? 1000 : Math.max(1, f.getViscosity());
        if (w != null && molten(f) && w.provider.doesWaterVaporize()) v /= PnpConfig.flowScaling.ultrawarmViscosityThinning;
        return v;
    }

    /** how much faster than water it runs through a pipe: water 1, lava ~0.17 (6x more viscous) */
    public static double flowFactor(World w, Fluid f) {
        return Math.max(0.02, Math.min(4, 1000.0 / viscosity(w, f)));
    }

    public static String viscosityWord(double v) {
        return v < 1500 ? "thin" : v < 4000 ? "sluggish" : v < 10000 ? "syrupy" : "thick";
    }

    public static String name(FluidStack fs) { return fs == null ? "" : fs.getLocalizedName(); }
}
