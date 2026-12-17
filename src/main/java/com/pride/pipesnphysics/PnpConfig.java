package com.pride.pipesnphysics;

import net.minecraftforge.common.config.Config;

/**
 * The original's server + client configs (PipesNPhysicsConfig), same names and defaults. Sections that only act with the
 * Sable physics mod (sub-level fluid, tank mass, centrifuge, momentum) have nothing to act on in 1.12.2 and are left out.
 */
@Config(modid = PipesNPhysics.MODID, name = "pipesnphysics")
public class PnpConfig {
    @Config.Comment("Master switch. When false, Create Legacy+'s own pump transport runs unmodified.")
    public static boolean enableEngine = true;

    public static final Behaviors behaviors = new Behaviors();
    public static final FlowScaling flowScaling = new FlowScaling();
    public static final Turbine turbine = new Turbine();
    public static final Valves valves = new Valves();
    public static final Client client = new Client();

    public static class Behaviors {
        @Config.Comment("Let a pump drain a tank from a connection ABOVE the fluid's surface (pull a tank dry from its top).")
        public boolean pumpDrainAnyLevel = false;
        @Config.Comment("Let an open pipe end draw fluid IN from the world when the network wants it (a submerged mouth drinks).")
        public boolean enableOpenEndIntake = true;
        @Config.Comment("After an open end on a network spills, how many ticks before that network may draw through an open end again.")
        @Config.RangeInt(min = 0, max = 200)
        public int openEndIntakeCooldownTicks = 20;
        @Config.Comment("Let an open-ended pipe keep draining fluid OUT even when the space it faces is taken (the fluid is lost).")
        public boolean forceOpenEndOutput = false;
        @Config.Comment({"Which free pipe ends are OPEN onto the world (spill out, drink in, show the open rim):",
                "NEW_PIPES = only pipes placed after this add-on was installed, so pipe stubs in older builds stay sealed and can't flood;",
                "ALL = every free pipe end, like the original mod; OFF = no open ends at all."})
        public String openEnds = "NEW_PIPES";
        @Config.Comment("Treat fluid handlers that are not tanks (machines) as sinks that only take fluid in, never feed a line by gravity.")
        public boolean autoDetectRelayHandlers = true;
        @Config.Comment("Drive pumps from OTHER mods with the hydraulic engine (blocks listed in 'pumps').")
        public boolean enableForeignPumps = true;
        @Config.Comment("Scales how strong another mod's pump is.")
        @Config.RangeDouble(min = 0, max = 100)
        public double foreignPumpStrengthScale = 1.0;
        @Config.Comment("Reuse each pipe network's discovered graph across ticks instead of re-scanning it every tick.")
        public boolean enableNetworkCache = true;
        @Config.Comment("Largest pipe network (in pipe blocks) the engine follows.")
        @Config.RangeInt(min = 16, max = 16384)
        public int maxNetworkSize = 2048;
        @Config.Comment({"Block ids the engine treats as plain tanks (a free surface it can read).", "The original's is_reservoir tag."})
        public String[] reservoirs = {};
        @Config.Comment({"Block ids that only take fluid in (machines).", "The original's sink_only tag."})
        public String[] sinkOnly = {"create:spout", "create:steam_engine"};
        @Config.Comment({"Block ids whose fluid handler the engine must not touch.", "The original's ignore_fluid_handler tag."})
        public String[] ignoreFluidHandler = {};
        @Config.Comment({"Block ids of other mods' pumps to drive like a Mechanical Pump (strength from their RPM).", "The original's pumps tag."})
        public String[] pumps = {};
    }

    public static class FlowScaling {
        @Config.Comment("Flow in mB/tick that one pipe segment passes per block of head difference.")
        @Config.RangeDouble(min = 0.1, max = 10000)
        public double pipeConductance = 240;
        @Config.Comment("How many blocks of straight pipe a run's FITTINGS (tees, bends) are worth.")
        @Config.RangeDouble(min = 1, max = 64)
        public double pipeFittingLength = 5;
        @Config.Comment("Blocks of head a pump adds per RPM.")
        @Config.RangeDouble(min = 0.01, max = 100)
        public double pumpHeadPerRpm = 0.25;
        @Config.Comment("Pump throughput in mB/tick per RPM when pumping freely. Together with pumpHeadPerRpm this is the pump curve.")
        @Config.RangeDouble(min = 0.01, max = 100)
        public double pumpFlowPerRpm = 1.0;
        @Config.Comment("How deep a running pump can start pulling through its own DRY suction line, as a share of its head.")
        @Config.RangeDouble(min = 0, max = 1)
        public double pumpPullHeadFraction = 0.1;
        @Config.Comment("Hard cap on fluid moved into or out of a single tank or machine per tick, in mB.")
        @Config.RangeInt(min = 1, max = 8192)
        public int maxFlowPerEndpoint = 256;
        @Config.Comment("Let one pipe network carry MORE THAN ONE fluid (each pipe still holds one) instead of refusing the second.")
        public boolean allowMixedPipeFluids = false;
        @Config.Comment("How much fluid one pipe block holds, in mB. Fluid really resides in the pipes.")
        @Config.RangeInt(min = 1, max = 8000)
        public int pipeVolumePerCell = 250;
        @Config.Comment("How many blocks the head at a pipe's highest point may sit below that point before the column breaks (siphon limit).")
        @Config.RangeDouble(min = 0, max = 256)
        public double suctionLimitBlocks = 8;
        @Config.Comment("Molten fluids run thinner in an ultrawarm dimension (the Nether): their viscosity is divided by this.")
        @Config.RangeDouble(min = 1, max = 100)
        public double ultrawarmViscosityThinning = 3;
        @Config.Comment("Fluids whose temperature reaches this many Kelvin count as molten.")
        @Config.RangeInt(min = 0, max = 100000)
        public int moltenTemperatureKelvin = 1000;
    }

    public static class Turbine {
        @Config.Comment("Whether a Mechanical Pump can run backwards as a turbine at all.")
        public boolean enableHydroTurbine = true;
        @Config.Comment("The fixed speed a generating turbine produces, in RPM (a water wheel is 8).")
        @Config.RangeDouble(min = 1, max = 256)
        public double turbineRpm = 8;
        @Config.Comment("Blocks of head a turbine takes out of the line per RPM of its rating (the fall it needs).")
        @Config.RangeDouble(min = 0.01, max = 100)
        public double turbineHeadPerRpm = 0.25;
        @Config.Comment("How much a turbine can swallow per RPM of its rating, in mB/tick.")
        @Config.RangeDouble(min = 0.01, max = 1000)
        public double turbineFlowPerRpm = 8;
        @Config.Comment("Stress units produced per block of rated fall per mB/tick passed.")
        @Config.RangeDouble(min = 0, max = 100)
        public double turbineSuPerPower = 1;
    }

    public static class Valves {
        @Config.Comment("Let a fluid valve throttle its flow by a 0-90 degree angle, cranked by its shaft (a Valve Handle turns it a set amount).")
        public boolean enableValveThrottle = true;
        @Config.Comment("The valve's opening curve: LINEAR, EQUAL_PERCENTAGE or QUICK_OPENING.")
        public String valveCharacteristic = "LINEAR";
        @Config.Comment("Let a fluid valve be set to pass fluid ONE WAY (a check valve) via the dial on its side.")
        public boolean enableValveOneWay = true;
    }

    public static class Client {
        @Config.Comment("Show engine stats (status, fluid, flow, pressure) when looking at pipes and pumps with Engineer's Goggles.")
        public boolean showPipeGoggleInfo = true;
        @Config.Comment("Colour the pipes a pump can reach while looking at it with goggles (green -> amber -> red toward its limit).")
        public boolean showPumpReachOverlay = true;
        @Config.Comment("Show a sliding arrow through every ONE-WAY fluid valve while wearing goggles or holding a wrench.")
        public boolean showValveDirectionArrows = true;
        @Config.Comment("Keep showing the pump range indicator for a few seconds after looking away.")
        public boolean preservePumpRangeIndicator = true;
        @Config.Comment("How many seconds the pump range indicator lingers after looking away.")
        @Config.RangeInt(min = 1, max = 60)
        public int pumpRangePreserveSeconds = 5;
        @Config.Comment("Sneak + right-click a pipe element (pump, valve, smart pipe, pipe) held in hand onto another to replace it in place.")
        public boolean enablePipeSwap = true;
        @Config.Comment("Draw the fluid inside glass pipes at its REAL stored level.")
        public boolean pipeLevelRender = true;
        @Config.Comment("Speed multiplier for the in-pipe fluid scroll animation.")
        @Config.RangeDouble(min = 0, max = 10)
        public double pipeLevelFlowSpeed = 1;
    }
}
