# Particle Form (Fabric, Minecraft 1.21.1)

Client-side mod. Your body becomes a swarm of cube particles coloured pixel-for-pixel from your own skin
(both skin layers, slim or wide arms). Hold a full block and you collapse into a cube made from that
block's real textures (biome tint included).

## Controls (rebind in Options > Controls > Particle Form)
- G : toggle Particle Form
- H : cycle mode: Auto (cube when holding a block) -> Body only -> Cube only

Walking swings the limbs, sneaking leans you forward, swimming/crawling/elytra lays you flat.

## Build
Needs JDK 21.

Option A (easiest, gives you the Gradle wrapper):
1. Go to https://fabricmc.net/develop/template and generate a project:
   Minecraft 1.21.1, Yarn mappings, mod id `particleform`, package `com.example.particleform`,
   UNTICK "Split client and common sources" and data generation.
2. Delete the generated `src` folder and `gradle.properties` content for versions, then copy this
   project's `src` folder over it, and copy `gradle.properties` and `build.gradle` over too.
3. In that folder run:  ./gradlew build   (Windows: gradlew.bat build)

Option B (if you already have Gradle 8.10+ installed):
   gradle wrapper   then   ./gradlew build

The jar is at `build/libs/particleform-1.0.0.jar` (ignore the `-sources` one).

## Install (Modrinth App)
1. Instance: Fabric + 1.21.1, with Fabric API installed.
2. Instance page > Add content > Add from file > pick `particleform-1.0.0.jar`.

## Known limits
- Only you see it (client-side). Other players need the mod, and it would need networking to sync.
- Armour and held items are hidden while active (the particles use your skin only).
- If Gradle cannot find `fabric_version`, set it in gradle.properties to the newest
  "+1.21.1" Fabric API version listed on Modrinth.
