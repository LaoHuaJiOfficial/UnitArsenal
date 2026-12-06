# Unit Arsenal

Targets Mindustry **160.6** with Java **17** bytecode. Use JDK 17 or 21 to build.

In survival, click a locked weapon to see its purchase price and research time. The server charges the team core once and unlocks that weapon for the whole team when research finishes. Campaign requires both the donor and receiving unit to be unlocked in Mindustry's tech tree. Custom maps use Mindustry's available unit roster and any restrictions in the map rules. Mirrored copies share one license.

Check one or more mounts and choose an unlocked weapon to stage a replacement. For a squad, select units in Mindustry's command mode before opening Arsenal. Each unit changing weapons is immobilized and disarmed until its installation finishes. Refit materials come from friendly cores at any distance. Use Undo in the mount list to revert an edit, or Cancel refit under the Arsenal HUD button to cancel the most recent active installation and recover its installation materials.

Strip stock removes the stock weapons currently fitted to the selected units. Strip all also removes replacement weapons and sandbox placements. Fixed mounts remain available for subsequent refits. Stripping takes three seconds in survival and is instant in sandbox.

### Materials and time

The per-mount share of a unit is its total production materials or production time divided by its count of replaceable physical mounts, with a minimum divisor of one.

- In survival, hull strength uses a weighted geometric score from health (40%), armor (15%), size (20%), material value (20%) and production time (5%). A weapon's load uses estimated output and range. A donor's lighter weapons use a smaller share of its strength rating. The receiving hull must pass both the strength comparison and an output limit based on its original loadout. Repair beams use healing output. Sandbox allows weapons from any donor.
- The weapon rating is the larger of damage per second and a third of volley damage, with up to 50% added for range. Volley damage includes direct hits, area damage, piercing, beam pulses, status damage, lightning, fire and nested projectiles and units. Repair is valued against a 1,000 HP reference target.
- The material multiplier is `3.15 + 2.45 × rating / (rating + 140)`. Research costs the donor material share times this multiplier. Research time is 65% of its donor time share, bounded to 10–240 seconds after applying the team's unit production speed.
- Each changed mount costs `1.10 × multiplier × donor share`. Each material is rounded up to a multiple of 50 for a research purchase or a single installation. The bill sums the charged mounts.
- Each changed mount contributes 30% of the donor time share plus 12% of the recipient time share. Sum the work per unit, divide by the team's production speed and bound the result to 3–180 seconds. Units in a batch install concurrently.

At world load, the economy indexes factories, reconstruction chains, assemblers and public recipe tables from modded production blocks by their unit, material and time data. Units can also supply their own requirements through Mindustry's `UnitType.getRequirements` API. This covers New Horizon jump gates and WARHAMMER call blocks and modification modules. Reconstruction costs include the original unit and each upgrade stage. Assemblers expand block and unit payloads into their materials and production times. A donor without a readable item recipe is available in sandbox.

Custom bullets can declare `public float arsenalDamage(float lifetimeTicks)` to return the complete per-projectile value for the supplied duration. This method should use deterministic content data. The estimator also reads `continuousDamage()`, public damage fields such as `DOTDamage`, and public nested projectile fields. Damage implemented entirely in combat callbacks requires the declaration for accurate pricing.

In sandbox, select a weapon and click anywhere on the preview grid to add it at that location. Mirror mode adds a second weapon on the opposite side when you click off the center line. You can undo the most recent placement. Sandbox placements are immediate and free, and the unit remains operational.

For multiplayer, install the same version on the server and all clients. The server validates and charges research and installations. Joining players receive their team's research state and current loadouts. World saves preserve weapon licenses, research progress and ongoing installations.

### Code structure

- `UnitProduction` indexes and expands recipes. `ModUnitRecipes` reads public recipe data from custom blocks.
- `WeaponOutput` scores projectiles and repair beams. `MountCompatibility` uses that score and the unit's production profile to check survival mounts. `RefitEconomy` computes the material bill and duration.
- `WeaponResearch` handles team licenses. `Refit` validates orders and manages installation, refunds, saved loadouts and their multiplayer synchronization. `RefitEffects` draws installation progress and completion.
- `content/UnitCustomDialog` owns workshop controls. `UnitCustomLayout` draws the preview and `WeaponArt` composes the sprites used there and in the catalog.

## Original template build instructions

A Java Mindustry mod template that works on Android and PC. The Kotlin version of this mod can be seen [here](https://github.com/Anuken/MindustryKotlinModTemplate).

## Building for Desktop Testing

1. Install JDK **17**.
2. Run `gradlew jar` [1].
3. Your mod jar will be in the `build/libs` directory. **Only use this version for testing on desktop. It will not work with Android.**
To build an Android-compatible version, you need the Android SDK. You can either let Github Actions handle this, or set it up yourself. See steps below.

## Building through Github Actions

This repository is set up with Github Actions CI to automatically build the mod for you every commit. This requires a Github repository, for obvious reasons.
To get a jar file that works for every platform, do the following:
1. Make a Github repository with your mod name, and upload the contents of this repo to it. Perform any modifications necessary, then commit and push. 
2. Check the "Actions" tab on your repository page. Select the most recent commit in the list. If it completed successfully, there should be a download link under the "Artifacts" section. 
3. Click the download link (should be the name of your repo). This will download a **zipped jar** - **not** the jar file itself [2]! Unzip this file and import the jar contained within in Mindustry. This version should work both on Android and Desktop.

## Building Locally

Building locally takes more time to set up, but shouldn't be a problem if you've done Android development before.
1. Download the Android SDK, unzip it and set the `ANDROID_HOME` environment variable to its location.
2. Make sure you have API level 30 installed, as well as any recent version of build tools (e.g. 30.0.1)
3. Add a build-tools folder to your PATH. For arsenal, if you have `30.0.1` installed, that would be `$ANDROID_HOME/build-tools/30.0.1`.
4. Run `gradlew deploy`. If you did everything correctlly, this will create a jar file in the `build/libs` directory that can be run on both Android and desktop. 

## Adding Dependencies

Please note that all dependencies on Mindustry, Arc or its submodules **must be declared as compileOnly in Gradle**. Never use `implementation` for core Mindustry or Arc dependencies. 

- `implementation` **places the entire dependency in the jar**, which is, in most mod dependencies, very undesirable. You do not want the entirety of the Mindustry API included with your mod.
- `compileOnly` means that the dependency is only around at compile time, and not included in the jar.

Only use `implementation` if you want to package another Java library *with your mod*, and that library is not present in Mindustry already.

--- 

*[1]* *On Linux/Mac it's `./gradlew`, but if you're using Linux I assume you know how to run executables properly anyway.*  
*[2]: Yes, I know this is stupid. It's a Github UI limitation - while the jar itself is uploaded unzipped, there is currently no way to download it as a single file.*
