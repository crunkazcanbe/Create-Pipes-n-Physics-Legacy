# Create: Pipes'n Physics Legacy (Unofficial 1.12.2 port) — PREVIEW

Unofficial Minecraft 1.12.2 (Forge / Cleanroom) port of **[Create: Pipes'n Physics](https://github.com/StaticFX/create-pipes-n-physics)** by **StaticFX**, as an add-on for Create Legacy+. Not affiliated with StaticFX, so please report port bugs here.

> **PREVIEW / beta.** It was play-tested in single player, but there will be bugs.
> Please **[report them here](../../issues/new?template=bug_report.md)**!

![A primed siphon lifts water over a wall](docs/images/demo_c_siphon.png)

## Features
- Fluid sits in the pipes and moves by gravity, equalising tanks and primed siphons
- Mechanical pumps with a pump curve (lift versus flow); run backwards they act as turbines and make stress
- Throttled and one-way valves with a handle
- Viscosity (lava is slow) and density (gases rise)
- Open pipe ends leak like the original (source blocks, cauldrons, farmland, fires, drinking); config `behaviors.openEnds`: `NEW_PIPES` (default: only pipes placed after the add-on was installed are open, so existing builds stay sealed), `ALL` (like the original) or `OFF`
- Goggles show pressure, flow and lift; Display Link sources; glass pipes show levels; Ponder scenes
- Operator commands: `/pipegraph`, `/pnpinfo`, `/pnpfill`

## Screenshots
![Falling water drives a turbine](docs/images/demo_f_turbine.png)
![Tank contents on a display board](docs/images/display_link_tank.png)
![Open pipe ends (NEW_PIPES): a sealed old stub next to a new open pipe](docs/images/openends.png)

## Requirements
- Minecraft **1.12.2** with **Forge 14.23.5.2860+** or **[Cleanroom](https://github.com/CleanroomMC/Cleanroom)**
- **[Create Legacy+](https://github.com/crunkazcanbe/Create-Legacy-Plus/releases) 26w51a or newer**, **MelonLib**

## Download
Get the jar from **[Releases](../../releases)**.

## Please report bugs!
**[Open an issue](../../issues/new?template=bug_report.md)** with `logs/latest.log`, any crash report and your mod list.

## Credits & licenses
- **Create: Pipes'n Physics** by StaticFX, MIT (`LICENSE.upstream`). The 1.12.2 port is also MIT (`LICENSE`).
- This is an unofficial add-on for Create Legacy+, not made or endorsed by the authors of Create.
- Made with AI (Claude Opus 5.5), directed by Josie. Built with Claude Code and Blockbench.
