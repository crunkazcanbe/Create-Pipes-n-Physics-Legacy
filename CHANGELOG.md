# Changelog

## 1.0.1 - 2026-12-16

**Create: Pipes'n Physics Legacy 1.0.1 (PREVIEW)** — unofficial 1.12.2 port of Create: Pipes'n Physics: fluid really sits in pipes and moves by hydraulics.

- Fluid sits in the pipes and moves by gravity, equalising tanks and primed siphons
- Mechanical pumps with a pump curve (lift versus flow); run backwards they act as turbines and make stress
- Throttled and one-way valves with a handle
- Viscosity (lava is slow) and density (gases rise)
- Open pipe ends leak like the original (source blocks, cauldrons, farmland, fires, drinking); config `behaviors.openEnds`: `NEW_PIPES` (default: only pipes placed after the add-on was installed are open, so existing builds stay sealed), `ALL` (like the original) or `OFF`
- Goggles show pressure, flow and lift; Display Link sources; glass pipes show levels; Ponder scenes
- Operator commands: `/pipegraph`, `/pnpinfo`, `/pnpfill`

**Requirements:** Minecraft 1.12.2 (Forge 14.23.5.2860+ or Cleanroom), Create Legacy+ 26w51a or newer, MelonLib.

**PREVIEW — expect bugs, please report them in Issues (attach `logs/latest.log`).**

**Credits:** **Create: Pipes'n Physics** by StaticFX, MIT (`LICENSE.upstream`). The 1.12.2 port is also MIT (`LICENSE`). Made with AI (Claude Opus 5.5), directed by Josie.

### Screenshots
![demo c siphon](https://raw.githubusercontent.com/crunkazcanbe/Create-Pipes-n-Physics-Legacy/main/docs/images/demo_c_siphon.png)
![demo f turbine](https://raw.githubusercontent.com/crunkazcanbe/Create-Pipes-n-Physics-Legacy/main/docs/images/demo_f_turbine.png)
![display link tank](https://raw.githubusercontent.com/crunkazcanbe/Create-Pipes-n-Physics-Legacy/main/docs/images/display_link_tank.png)
![openends](https://raw.githubusercontent.com/crunkazcanbe/Create-Pipes-n-Physics-Legacy/main/docs/images/openends.png)

