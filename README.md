# PaletteFix

A small coremod for **Minecraft 1.12.2 / Forge 14.23.5.x** that fixes a chunk storage bug. In large modpacks the bug crashes block placement and **silently wipes part of a chunk section**.

[中文說明](README.zh-TW.md)

## Do you need this mod?

You need it if your server or client log contains an error like this:

```
java.lang.IllegalArgumentException: The value 35313 is not in the specified inclusive range of 0 to 16383
    at org.apache.commons.lang3.Validate.inclusiveBetween(Validate.java:1032)
    at net.minecraft.util.BitArray.setAt(SourceFile:25)                          (func_188141_a)
    at net.minecraft.world.chunk.BlockStateContainer.set(BlockStateContainer.java:90)      (func_186014_b)
    at net.minecraft.world.chunk.BlockStateContainer.onResize(BlockStateContainer.java:75) (func_186008_a)
    at net.minecraft.world.chunk.BlockStatePaletteHashMap.idFor(SourceFile:28)   (func_186041_a)
    ...
```

The numbers differ between modpacks. The range limit is always `2^n - 1` (8191, 16383, 32767, ...) and the value is larger than that.

Typical symptoms:

- The error shows up when someone **places a block** (or runs `/setblock`, or a machine places a block) in an area that already contains **many different kinds of blocks**. Storage rooms, machine rooms, decorated builds, and AE2/RS setups are common places.
- On a server, the exception is usually logged as `Error executing task` and the server keeps running. The player who placed the block often gets disconnected, because their client hits the same bug.
- Afterwards, **part of a 16×16×16 chunk section is replaced by air**. Everything from a certain layer of that section up to its top is gone. Once the chunk is saved, the loss is permanent.
- A section that hit the bug can also crash the game when it is loaded from disk.

The bug only appears when **both** of these are true:

1. The modpack registers enough blocks that block IDs go well above 1024 (common with 200+ mods), **and**
2. A single 16×16×16 section contains **more than 256 distinct block states**. Every block type, color, rotation and metadata value counts as a separate state.

## What goes wrong

Each 16×16×16 chunk section stores its blocks through a *palette*:

| Distinct states in the section | Palette | Bits per block |
|---|---|---|
| up to 16 | linear | 4 |
| up to 256 | hash map | 5–8 |
| more than 256 | **global** (raw block state IDs) | computed from the registry |

When a section goes past 256 states, `BlockStateContainer.onResize` switches it to the global palette. It allocates a new, empty (all air) storage array and copies every block over. The width of that new array is computed in `BlockStateContainer.setBits`:

```java
this.bits = MathHelper.log2DeltaBruijn(Block.BLOCK_STATE_IDS.size());
```

`size()` is the **number** of registered block states. But Forge assigns state IDs as `blockId << 4 | meta`, so the IDs are sparse and the **highest** ID can be far larger than the count. For example, about 12,000 registered states only need 14 bits, but a block with ID 2207 has state ID 35313, which needs 16 bits.

When the copy loop reaches the first block whose ID does not fit, `BitArray.setAt` throws. By then the section already points at the new array, and every entry the loop had not copied yet is still 0, which is air. That is why the blocks vanish.

## How PaletteFix fixes it

PaletteFix patches a single bytecode instruction in `BlockStateContainer.setBits`. It replaces the `Block.BLOCK_STATE_IDS.size()` call with a hook that returns **65536**:

```java
// before
this.bits = MathHelper.log2DeltaBruijn(Block.BLOCK_STATE_IDS.size());               // e.g. 14
// after
this.bits = MathHelper.log2DeltaBruijn(PaletteFixHooks.globalPaletteSize(...));     // 16
```

- **Why 16 bits:** Forge 1.12.2 limits block IDs to 0–4095 and metadata to 0–15, so every state ID is below 65536. A fixed width also guarantees that the server and every client agree on the format of chunk data packets. If an ID-extending mod is installed and the highest state ID is even larger, the hook returns that larger value instead, so the width never shrinks below what is needed.
- **Cost:** only sections with more than 256 distinct states use 16 bits instead of 13–14.
- **Name-independent:** the patch site is found by its instruction pattern (`GETSTATIC Block.* : ObjectIntIdentityMap` → `INVOKEVIRTUAL ObjectIntIdentityMap.*()I` → `INVOKESTATIC MathHelper.*(I)I`), not by SRG or MCP names. It works on both vanilla's `setBits(int)` and Forge 14.23.5.2860's `setBits(int, boolean)`.
- **Fails safe:** if the pattern is not found (for example, because another mod rewrote this method), the class is left untouched and an `ERROR ... The palette crash is NOT fixed` line is logged.

## Installation

Put `palettefix-1.0.0.jar` in the `mods/` folder of **the server and every client**. The mod is marked as required on both sides, so FML refuses connections where only one side has it.

On startup, the log should show:

```
[PaletteFix]: Patched net.minecraft.world.chunk.BlockStateContainer.setBits(IZ)V: ...
[PaletteFix]: [server started] BlockStateContainer.setBits is patched.
[PaletteFix]: [server started] Registered block states: 7785, highest state id: 40848. Global palette bits: vanilla 13, needed 16, PaletteFix 16. ...
```

If `needed` is greater than `vanilla`, your modpack is affected by this bug.

## Important notes

- **Do not remove the mod after installing it.** The save format is unchanged, but once a section really contains more than 256 states, loading that chunk without PaletteFix hits the original bug again and crashes. Reinstalling the mod restores everything.
- **The mod does not bring back blocks that were already lost.** Restore the affected region file (`region/r.X.Z.mca`) from a backup.
- Tested on a dedicated server running Forge 14.23.5.2860. The test reproduced the original crash and section wipe, then confirmed that with the mod installed all blocks are placed and survive a restart. It has not been tested with a real client connection.
