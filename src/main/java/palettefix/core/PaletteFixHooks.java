package palettefix.core;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.IdentityHashMap;
import java.util.List;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/**
 * Runtime hooks called from the patched {@code BlockStateContainer.setBits}.
 *
 * Only reflection is used to touch Minecraft classes, so this class can be compiled without a
 * deobfuscated Minecraft jar and is independent of SRG/MCP member names.
 */
public final class PaletteFixHooks {

    private static final Logger LOG = LogManager.getLogger("PaletteFix");

    /**
     * Forge 1.12.2 limits block ids to 0..4095 and metadata to 0..15, so every state id
     * ({@code blockId << 4 | meta}) is below 65536 and 16 bits always suffice.
     *
     * A fixed width (instead of one computed from the local registry) also guarantees that the server
     * and every client use the same width for the global palette, which the chunk packet relies on.
     */
    static final int FORGE_STATE_ID_SPAN = 1 << 16;

    /** 1 = patched, negative = transformer failed / pattern not found, 0 = class not loaded yet. */
    static volatile int transformResult;

    private static volatile boolean firstUseLogged;

    private static volatile Field entriesField; // IdentityHashMap<T, Integer> identityMap
    private static volatile Field idListField;  // List<T> objectList (index == id, padded with nulls)
    private static volatile boolean fieldsResolved;

    private PaletteFixHooks() {
    }

    /**
     * Replacement for {@code Block.BLOCK_STATE_IDS.size()} inside {@code BlockStateContainer.setBits}.
     * The returned value is fed to {@code MathHelper.log2DeltaBruijn}, which yields ceil(log2(value)) bits.
     *
     * @param stateIdMap {@code Block.BLOCK_STATE_IDS} (an {@code ObjectIntIdentityMap<IBlockState>})
     */
    public static int globalPaletteSize(Object stateIdMap) {
        int span = idSpan(stateIdMap);
        // span > 65536 is only possible with an id-extending mod; never use fewer bits than it needs.
        int result = Math.max(FORGE_STATE_ID_SPAN, span);
        if (!firstUseLogged) {
            firstUseLogged = true;
            int entries = entryCount(stateIdMap);
            LOG.info("A chunk section switched to the global block state palette. Vanilla would use {} bits "
                    + "(registered states: {}), highest state id: {}. PaletteFix uses {} bits.",
                    entries < 0 ? "?" : String.valueOf(bitsFor(entries)), entries < 0 ? "?" : entries,
                    span < 0 ? "?" : String.valueOf(span - 1), bitsFor(result));
        }
        return result;
    }

    /** Logs the registry numbers once the registries are populated; called from the @Mod. */
    public static void report(String stage) {
        try {
            // Make sure the target class went through the transformer before checking the result.
            Class.forName("net.minecraft.world.chunk.BlockStateContainer", false,
                    PaletteFixHooks.class.getClassLoader());
        } catch (Throwable t) {
            LOG.warn("[{}] Could not load BlockStateContainer", stage, t);
        }
        if (transformResult == 1) {
            LOG.info("[{}] BlockStateContainer.setBits is patched.", stage);
        } else {
            LOG.error("[{}] BlockStateContainer was NOT patched (result {}). The palette crash is NOT fixed!",
                    stage, transformResult);
        }
        Object map = blockStateIds();
        if (map == null) {
            LOG.warn("[{}] Could not locate Block.BLOCK_STATE_IDS for the report", stage);
            return;
        }
        int entries = entryCount(map);
        int span = idSpan(map);
        if (entries < 0 || span < 0) {
            LOG.warn("[{}] Could not read ObjectIntIdentityMap internals for the report", stage);
            return;
        }
        int vanillaBits = bitsFor(entries);
        int neededBits = bitsFor(span);
        LOG.info("[{}] Registered block states: {}, highest state id: {}. Global palette bits: vanilla {}, "
                + "needed {}, PaletteFix {}.{}", stage, entries, span - 1, vanillaBits, neededBits,
                bitsFor(Math.max(FORGE_STATE_ID_SPAN, span)),
                neededBits > vanillaBits ? " Without this fix, sections with more than 256 distinct states would"
                        + " crash and lose blocks." : "");
    }

    /** ceil(log2(n)), the same as MathHelper.log2DeltaBruijn for n >= 1. */
    static int bitsFor(int n) {
        if (n <= 1) {
            return 0;
        }
        return 32 - Integer.numberOfLeadingZeros(n - 1);
    }

    private static int idSpan(Object map) {
        resolveFields(map);
        Field f = idListField;
        if (f == null || map == null) {
            return -1;
        }
        try {
            return ((List<?>) f.get(map)).size();
        } catch (Throwable t) {
            return -1;
        }
    }

    private static int entryCount(Object map) {
        resolveFields(map);
        Field f = entriesField;
        if (f == null || map == null) {
            return -1;
        }
        try {
            return ((IdentityHashMap<?, ?>) f.get(map)).size();
        } catch (Throwable t) {
            return -1;
        }
    }

    /** Finds the two backing fields of ObjectIntIdentityMap by type, so no field names are needed. */
    private static synchronized void resolveFields(Object map) {
        if (fieldsResolved || map == null) {
            return;
        }
        fieldsResolved = true;
        try {
            for (Class<?> c = map.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
                for (Field f : c.getDeclaredFields()) {
                    if (Modifier.isStatic(f.getModifiers())) {
                        continue;
                    }
                    if (entriesField == null && IdentityHashMap.class.isAssignableFrom(f.getType())) {
                        f.setAccessible(true);
                        entriesField = f;
                    } else if (idListField == null && List.class.isAssignableFrom(f.getType())) {
                        f.setAccessible(true);
                        idListField = f;
                    }
                }
            }
        } catch (Throwable t) {
            LOG.warn("Could not inspect {}", map.getClass().getName(), t);
        }
    }

    private static Object blockStateIds() {
        try {
            ClassLoader cl = PaletteFixHooks.class.getClassLoader();
            Class<?> block = Class.forName("net.minecraft.block.Block", false, cl);
            Class<?> idMap = Class.forName("net.minecraft.util.ObjectIntIdentityMap", false, cl);
            for (Field f : block.getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers()) && idMap.isAssignableFrom(f.getType())) {
                    f.setAccessible(true);
                    return f.get(null);
                }
            }
        } catch (Throwable t) {
            LOG.warn("Could not read Block.BLOCK_STATE_IDS", t);
        }
        return null;
    }
}
