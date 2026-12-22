package de.xbrowniecodez.jbytemod.plugin;

import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodNode;
import java.util.Map;

// Compile-only signatures from ReForked 2.9.4. The editor supplies this class at runtime.
public abstract class Plugin {
    public Plugin(String name, String version, String author) {}
    public abstract void init();
    public void shutdown() {}
    public abstract void loadFile(Map<String, ClassNode> classes);
    public abstract boolean isClickable();
    public abstract void menuClick();
    protected final native Map<String, ClassNode> getCurrentFile();
    protected final native ClassNode getSelectedNode();
    protected final native MethodNode getSelectedMethod();
    protected final native void log(String message);
    protected final native void updateTree();
}
