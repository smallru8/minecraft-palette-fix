package palettefix.core;

import java.util.Map;

import net.minecraftforge.fml.relauncher.IFMLLoadingPlugin;

/**
 * Coremod entry point.
 *
 * SortingIndex > 1000 so the transformer runs after FML's deobfuscation transformer, i.e. it sees
 * MCP class names (net/minecraft/...) and SRG member names, exactly like on a production server.
 */
@IFMLLoadingPlugin.Name("PaletteFix")
@IFMLLoadingPlugin.MCVersion("1.12.2")
@IFMLLoadingPlugin.SortingIndex(1001)
@IFMLLoadingPlugin.TransformerExclusions({"palettefix.core."})
public class PaletteFixLoadingPlugin implements IFMLLoadingPlugin {

    @Override
    public String[] getASMTransformerClass() {
        return new String[] {BlockStateContainerTransformer.class.getName()};
    }

    @Override
    public String getModContainerClass() {
        // The real @Mod (palettefix.PaletteFixMod) is discovered through FMLCorePluginContainsFMLMod.
        return null;
    }

    @Override
    public String getSetupClass() {
        return null;
    }

    @Override
    public void injectData(Map<String, Object> data) {
    }

    @Override
    public String getAccessTransformerClass() {
        return null;
    }
}
