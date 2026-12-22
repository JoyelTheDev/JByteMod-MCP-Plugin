package dev.joyel.assembler;

import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.LabelNode;
import java.util.List;
import java.util.Map;

public final class AssemblerClipboardCodec {
    public interface LabelNamer { String name(LabelNode label); }
    public interface LabelResolver { LabelNode resolve(String name); }
    public static native String format(List<AbstractInsnNode> instructions, LabelNamer namer);
    public static native ParsedInstructions parse(String input, LabelResolver resolver);
    public static final class ParsedInstructions {
        public native List<AbstractInsnNode> instructions();
        public native Map<LabelNode, String> labelNames();
    }
}
