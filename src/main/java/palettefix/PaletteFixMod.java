package palettefix;

import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.common.event.FMLLoadCompleteEvent;
import net.minecraftforge.fml.common.event.FMLServerStartedEvent;

import palettefix.core.PaletteFixHooks;

/**
 * Regular mod container for the coremod.
 *
 * acceptableRemoteVersions is intentionally left at its default, so FML requires PaletteFix on BOTH the
 * server and the client: if only one side had it, the two sides would disagree on the global palette bit
 * width and chunk packets would be read incorrectly.
 */
@Mod(modid = PaletteFixMod.MODID, name = "PaletteFix", version = PaletteFixMod.VERSION,
        acceptedMinecraftVersions = "[1.12.2]")
public class PaletteFixMod {

    public static final String MODID = "palettefix";
    public static final String VERSION = "1.0.0";

    @Mod.EventHandler
    public void onLoadComplete(FMLLoadCompleteEvent event) {
        PaletteFixHooks.report("load complete");
    }

    @Mod.EventHandler
    public void onServerStarted(FMLServerStartedEvent event) {
        PaletteFixHooks.report("server started");
    }
}
