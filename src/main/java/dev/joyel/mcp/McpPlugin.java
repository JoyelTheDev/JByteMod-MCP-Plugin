package dev.joyel.mcp;

import com.google.gson.JsonObject;
import de.xbrowniecodez.jbytemod.Main;
import de.xbrowniecodez.jbytemod.plugin.Plugin;
import dev.joyel.assembler.AssemblerClipboardCodec;
import me.grax.jbytemod.JarArchive;
import me.grax.jbytemod.utils.task.SaveTask;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.tree.*;
import javax.swing.*;
import java.awt.Toolkit;
import java.awt.datatransfer.StringSelection;
import java.io.File;
import java.util.*;
import java.util.concurrent.*;
import static dev.joyel.mcp.Protocol.*;

/** Plugin lifecycle is independent of the client's stdio server. */
public final class McpPlugin extends Plugin {
    private volatile Bridge bridge;
    private volatile Map<String,ClassNode> shared;
    private volatile boolean editing;
    private static final Object DECOMPILE = new Object();

    public McpPlugin() { super("JByteMod MCP", VERSION, "Joyel"); }

    @Override public void init() { log("MCP ready. Workspace sharing is off."); }
    @Override public boolean isClickable() { return true; }
    @Override public void shutdown() { stop(); }
    @Override public void loadFile(Map<String,ClassNode> map) { stop(); }

    @Override public void menuClick() {
        if (!SwingUtilities.isEventDispatchThread()) {
            SwingUtilities.invokeLater(this::menuClick);
            return;
        }
        boolean active = bridge != null;
        String message = active
                ? "Sharing this workspace with local MCP clients. Editing is " + (editing ? "ON" : "off")
                + ". Opening another file stops sharing."
                : "Share the current local archive read-only with MCP clients running as your user?\n"
                + "Clients can read classes, bytecode, Java source and your current selection.\n"
                + "Your AI client may send results to its model provider.\n"
                + "Editing stays off until you choose Allow editing.";
        int action = JOptionPane.showOptionDialog(null,message,"JByteMod MCP",
                JOptionPane.DEFAULT_OPTION,JOptionPane.PLAIN_MESSAGE,null,
                active
                        ? new String[]{"Stop sharing","Copy MCP config",editing ? "Disallow editing" : "Allow editing","Close"}
                        : new String[]{"Start sharing","Copy MCP config","Close"},"Close");
        try {
            if (action == 1) {
                String choice = (String) JOptionPane.showInputDialog(null,"Choose your client",
                        "Copy MCP config",JOptionPane.PLAIN_MESSAGE,null,
                        new String[]{"generic","opencode","vscode","codex"},"generic");
                if (choice == null) return;
                Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(Bridge.config(choice)),null);
                JOptionPane.showMessageDialog(null,"Copied the stdio configuration for this plugin JAR.");
            } else if (active && action == 2) {
                editing = !editing;
                log(editing ? "MCP editing allowed." : "MCP editing disallowed.");
                JOptionPane.showMessageDialog(null,editing
                        ? "Clients can now replace method code and save new files. Changes stay in the open workspace until saved."
                        : "Editing is off again. Clients are read-only.");
            } else if (action == 0) {
                if (active) stop(); else start();
                JOptionPane.showMessageDialog(null,active ? "Sharing stopped." :
                        "Sharing started. Run jbm_workspace in your client.\nReopen this menu to stop sharing.");
            }
        } catch (Exception | LinkageError error) {
            JOptionPane.showMessageDialog(null,Objects.toString(error.getMessage(),"Could not start sharing"),
                    "JByteMod MCP",JOptionPane.ERROR_MESSAGE);
        }
    }

    private boolean local() {
        var archive = Main.INSTANCE.getJByteMod().getJarArchive();
        return archive != null && archive.getClass() == JarArchive.class;
    }

    synchronized void start() throws Exception {
        if (bridge != null) return;
        if (!local() || getCurrentFile() == null)
            throw new IllegalStateException("Open a local file first. Attached JVMs cannot be shared.");
        var view = getCurrentFile();
        var inspector = new Inspector(view,0,new EditorAccess(view));
        shared = view;
        try {
            bridge = new Bridge(inspector);
        } catch (Exception e) {
            shared = null;
            throw e;
        }
        log("Read-only MCP sharing started.");
    }

    private synchronized void stop() {
        shared = null;
        editing = false;
        if (bridge != null) {
            bridge.close();
            bridge = null;
            log("MCP sharing stopped.");
        }
    }

    private final class EditorAccess implements Inspector.Editor {
        private final Map<String,ClassNode> view;
        EditorAccess(Map<String,ClassNode> view) { this.view = view; }

        @Override public <T> T read(Callable<T> action) throws Exception {
            var task = new FutureTask<T>(() -> {
                if (shared != view || !local() || getCurrentFile() != view)
                    throw new IllegalStateException("The shared archive has changed. Restart sharing.");
                return action.call();
            });
            SwingUtilities.invokeLater(task);
            try { return task.get(10,TimeUnit.SECONDS); }
            catch (TimeoutException e) {
                task.cancel(false);
                throw new IllegalStateException("Editor is busy. Retry when it is responsive.");
            } catch (ExecutionException e) {
                if (e.getCause() instanceof Exception cause) throw cause;
                throw new IllegalStateException("Editor could not process this class");
            }
        }

        @Override public boolean editing() { return editing; }

        private void requireEditing() {
            if (!editing) throw new IllegalStateException(
                    "Editing is off. The user must choose Plugins > JByteMod MCP > Allow editing.");
        }

        private ClassNode owner(String name) {
            ClassNode c = view.get(name);
            if (c == null) throw new IllegalArgumentException("Class missing. Use jbm_classes to check its internal name.");
            return c;
        }

        @Override public String assembly(String owner, String name, String desc) throws Exception {
            return read(() -> {
                MethodNode m = Inspector.method(owner(owner),name,desc);
                var labels = new IdentityHashMap<LabelNode,String>();
                for (var insn : m.instructions) if (insn instanceof LabelNode l) labels.put(l,"L" + labels.size());
                try {
                    return AssemblerClipboardCodec.format(Arrays.asList(m.instructions.toArray()),
                            l -> labels.computeIfAbsent(l,k -> "L" + labels.size()));
                } catch (LinkageError e) {
                    throw new IllegalStateException("This editor build has no assembler support.");
                }
            });
        }

        @Override public String setCode(String owner, String name, String desc, String code) throws Exception {
            requireEditing();
            return read(() -> {
                MethodNode m = Inspector.method(owner(owner),name,desc);
                var before = new LinkedHashMap<String,LabelNode>();
                for (var insn : m.instructions) if (insn instanceof LabelNode l) before.put("L" + before.size(),l);
                AssemblerClipboardCodec.ParsedInstructions parsed;
                try {
                    parsed = AssemblerClipboardCodec.parse(code,label -> {
                        throw new IllegalArgumentException("Undefined label: " + label);
                    });
                } catch (LinkageError e) {
                    throw new IllegalStateException("This editor build has no assembler support.");
                }
                var after = new HashMap<String,LabelNode>();
                parsed.labelNames().forEach((node,label) -> after.put(label,node));
                var remap = new IdentityHashMap<LabelNode,LabelNode>();
                before.forEach((label,node) -> { if (after.containsKey(label)) remap.put(node,after.get(label)); });
                var list = new InsnList();
                parsed.instructions().forEach(list::add);
                m.tryCatchBlocks.removeIf(t -> !remap.containsKey(t.start) || !remap.containsKey(t.end) || !remap.containsKey(t.handler));
                m.tryCatchBlocks.forEach(t -> { t.start = remap.get(t.start); t.end = remap.get(t.end); t.handler = remap.get(t.handler); });
                if (m.localVariables != null) {
                    m.localVariables.removeIf(v -> !remap.containsKey(v.start) || !remap.containsKey(v.end));
                    m.localVariables.forEach(v -> { v.start = remap.get(v.start); v.end = remap.get(v.end); });
                }
                m.instructions = list;
                updateTree();
                return "Replaced " + owner + "." + name + m.desc + " with " + list.size() + " instructions.";
            });
        }

        @Override public String save(String path) throws Exception {
            requireEditing();
            File target = new File(path);
            String lower = path.toLowerCase(Locale.ROOT);
            if (!target.isAbsolute() || !(lower.endsWith(".jar") || lower.endsWith(".class")))
                throw new IllegalArgumentException("Give an absolute path ending in .jar or .class.");
            if (target.exists()) throw new IllegalArgumentException("That file exists. Choose a new path.");
            File parent = target.getParentFile();
            if (parent == null || !parent.isDirectory()) throw new IllegalArgumentException("The folder does not exist.");
            JarArchive archive = read(() -> {
                if (Main.INSTANCE.getJByteMod().getJarArchive() == null) throw new IllegalStateException("Nothing is open.");
                return Main.INSTANCE.getJByteMod().getJarArchive();
            });
            var task = new SaveTask(Main.INSTANCE.getJByteMod(),target,archive);
            task.execute();
            task.get(5,TimeUnit.MINUTES);
            if (!target.isFile()) throw new IllegalStateException("Save failed. See the JByteMod log.");
            return "Saved " + target + " (" + target.length() + " bytes).";
        }

        @Override public JsonObject selection() {
            var c = getSelectedNode();
            if (c == null || view.get(c.name) != c) return object("selected",false);
            var m = getSelectedMethod();
            return object("selected",true,"owner",c.name,
                    "method",m != null && c.methods.contains(m) ? Bytecode.method(m) : null);
        }

        @Override public List<String> source(String owner, String engine) throws Exception {
            String type = ENGINES.get(engine);
            if (type == null) throw new IllegalArgumentException("Unknown decompiler. Use " + String.join(", ", new TreeSet<>(ENGINES.keySet())) + ".");
            byte[] bytes = read(() -> {
                ClassNode c = view.get(owner);
                if (c == null) throw new IllegalArgumentException("Unknown class");
                var out = new ClassWriter(0);
                c.accept(out);
                return out.toByteArray();
            });
            // Keep the optional decompiler off Swing's event thread and away from mutable nodes.
            var copy = new ClassNode();
            new ClassReader(bytes).accept(copy,0);
            String java;
            try {
                Class<?> cfr = Class.forName(type);
                Object instance = cfr.getConstructor(Main.INSTANCE.getJByteMod().getClass(),
                        Class.forName("me.grax.jbytemod.ui.DecompilerPanel"))
                        .newInstance(Main.INSTANCE.getJByteMod(),null);
                cfr.getMethod("setNode",ClassNode.class,MethodNode.class).invoke(instance,copy,null);
                synchronized (DECOMPILE) {
                    java = (String)cfr.getMethod("decompile",byte[].class,MethodNode.class).invoke(instance,bytes,null);
                }
            } catch (ReflectiveOperationException | LinkageError ex) {
                throw new IllegalStateException(engine + " is unavailable in this editor build. Try jbm_bytecode.");
            }
            if (java == null || java.isBlank() || java.startsWith("Failed to decompile") || java.contains("\n\tat org.benf.cfr.")
                    || java.contains("\n\tat me.grax.jbytemod.decompiler."))
                throw new IllegalStateException(engine + " could not decompile this class. Try another decompiler or jbm_bytecode.");
            return java.lines().toList();
        }
    }
}
