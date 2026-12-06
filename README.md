# LostWorlds
Lost worlds is a worldgen mod that works well together with Lost Cities

For floating cities above an ocean, choose the Lost Worlds **Islands** world type and the Lost Cities `floating` profile. Set the sea level in Lost Worlds' **Customize** screen. The seabed follows sea levels below Y=0, so Y=−40 still leaves an ocean beneath the islands. **Off** leaves the space beneath the islands empty.

In a new **Lost Worlds (Wastes)** world with the **Normal** terrain mode, the ocean floor is exposed. Underground water can still generate.

A datapack that uses the Lost Worlds chunk generator can set the optional `lwsettings.noise_sea_level` to an integer from `-64` to `384`. This overrides the selected noise settings’ sea level for terrain generation and aquifers, including in `normal` mode. Set it to `-64` to drain the global ocean in the Overworld. Presets that omit it continue to use the sea level from their selected noise settings. The `sea_level` field still controls the water layer in world types that support it.
