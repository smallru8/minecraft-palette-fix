package palettefix.core;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;

import net.minecraft.launchwrapper.IClassTransformer;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;

/**
 * Patches {@code BlockStateContainer.setBits} (vanilla {@code setBits(int)}; in Forge 14.23.5.2860 the body
 * lives in {@code setBits(int, boolean)}).
 *
 * Vanilla code for the global (registry based) palette:
 * <pre>
 *   this.palette = REGISTRY_BASED_PALETTE;
 *   this.bits = MathHelper.log2DeltaBruijn(Block.BLOCK_STATE_IDS.size());
 * </pre>
 * {@code size()} is the NUMBER of registered states, but Forge state ids are {@code blockId << 4 | meta}
 * and are sparse, so the highest id can need more bits than that. When a 16x16x16 section grows past
 * 256 distinct states, {@code onResize} switches to the global palette and crashes on the first state
 * whose id does not fit, leaving the rest of the section as air.
 *
 * The patch replaces only the {@code size()} call with {@link PaletteFixHooks#globalPaletteSize(Object)},
 * so the bit width is derived from the whole id range instead. The instruction is swapped 1:1 with an
 * identical stack effect (objectref -> int), so stack map frames stay valid.
 *
 * Matching is structural (GETSTATIC Block.*:ObjectIntIdentityMap -> INVOKEVIRTUAL ()I -> INVOKESTATIC
 * MathHelper.*(I)I) and does not depend on SRG/MCP method names.
 */
public class BlockStateContainerTransformer implements IClassTransformer, Opcodes {

    private static final Logger LOG = LogManager.getLogger("PaletteFix");

    private static final String TARGET = "net.minecraft.world.chunk.BlockStateContainer";
    private static final String BLOCK = "net/minecraft/block/Block";
    private static final String ID_MAP = "net/minecraft/util/ObjectIntIdentityMap";
    private static final String ID_MAP_DESC = "L" + ID_MAP + ";";
    private static final String MATH_HELPER = "net/minecraft/util/math/MathHelper";
    private static final String HOOKS = "palettefix/core/PaletteFixHooks";

    @Override
    public byte[] transform(String name, String transformedName, byte[] basicClass) {
        if (basicClass == null || !TARGET.equals(transformedName)) {
            return basicClass;
        }
        try {
            ClassNode cn = new ClassNode();
            new ClassReader(basicClass).accept(cn, 0);

            int patched = 0;
            for (MethodNode m : cn.methods) {
                // No name/descriptor filter: vanilla has setBits(I)V, Forge 14.23.5.2860 moved the body
                // into setBits(IZ)V. The instruction pattern below is unique within the class.
                for (AbstractInsnNode insn = m.instructions.getFirst(); insn != null; insn = insn.getNext()) {
                    if (insn.getOpcode() != GETSTATIC) {
                        continue;
                    }
                    FieldInsnNode field = (FieldInsnNode) insn;
                    if (!BLOCK.equals(field.owner) || !ID_MAP_DESC.equals(field.desc)) {
                        continue;
                    }
                    AbstractInsnNode sizeCall = nextReal(field);
                    if (!isMethod(sizeCall, INVOKEVIRTUAL, ID_MAP, "()I")) {
                        continue;
                    }
                    AbstractInsnNode log2Call = nextReal(sizeCall);
                    if (!isMethod(log2Call, INVOKESTATIC, MATH_HELPER, "(I)I")) {
                        continue;
                    }
                    MethodInsnNode replacement = new MethodInsnNode(INVOKESTATIC, HOOKS,
                            "globalPaletteSize", "(Ljava/lang/Object;)I", false);
                    m.instructions.set(sizeCall, replacement);
                    insn = replacement;
                    patched++;
                    LOG.info("Patched {}.{}{}: {}.{}.{}() -> PaletteFixHooks.globalPaletteSize()",
                            TARGET, m.name, m.desc, BLOCK, field.name, ((MethodInsnNode) sizeCall).name);
                }
            }

            if (patched != 1) {
                LOG.error("Expected exactly 1 patch site in {}, found {}. The class was NOT modified; "
                        + "another mod may have changed BlockStateContainer.setBits. "
                        + "The palette crash is NOT fixed.", TARGET, patched);
                PaletteFixHooks.transformResult = patched == 0 ? -1 : -patched;
                if (Boolean.getBoolean("palettefix.dump")) {
                    dump(transformedName, basicClass, null);
                }
                return basicClass;
            }

            ClassWriter cw = new ClassWriter(ClassWriter.COMPUTE_MAXS);
            cn.accept(cw);
            byte[] out = cw.toByteArray();
            PaletteFixHooks.transformResult = 1;
            if (Boolean.getBoolean("palettefix.dump")) {
                dump(transformedName, basicClass, out);
            }
            return out;
        } catch (Throwable t) {
            LOG.error("Failed to patch {}; leaving it unmodified. The palette crash is NOT fixed.", TARGET, t);
            PaletteFixHooks.transformResult = -100;
            return basicClass;
        }
    }

    private static boolean isMethod(AbstractInsnNode insn, int opcode, String owner, String desc) {
        if (!(insn instanceof MethodInsnNode) || insn.getOpcode() != opcode) {
            return false;
        }
        MethodInsnNode m = (MethodInsnNode) insn;
        return owner.equals(m.owner) && desc.equals(m.desc);
    }

    /** Next instruction that is not a label, line number or frame node. */
    private static AbstractInsnNode nextReal(AbstractInsnNode insn) {
        AbstractInsnNode n = insn.getNext();
        while (n != null && n.getOpcode() < 0) {
            n = n.getNext();
        }
        return n;
    }

    private static void dump(String name, byte[] before, byte[] after) {
        try {
            File dir = new File("palettefix-dump");
            dir.mkdirs();
            write(new File(dir, name + ".original.class"), before);
            if (after != null) {
                write(new File(dir, name + ".patched.class"), after);
            }
            LOG.info("Dumped original/patched {} to {}", name, dir.getAbsolutePath());
        } catch (Throwable t) {
            LOG.warn("Could not dump {}", name, t);
        }
    }

    private static void write(File f, byte[] data) throws Exception {
        OutputStream os = new FileOutputStream(f);
        try {
            os.write(data);
        } finally {
            os.close();
        }
    }
}
