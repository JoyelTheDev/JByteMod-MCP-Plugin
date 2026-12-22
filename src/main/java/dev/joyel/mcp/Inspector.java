package dev.joyel.mcp;

import com.google.gson.*;
import org.objectweb.asm.tree.*;
import java.util.*;
import java.util.concurrent.Callable;
import static dev.joyel.mcp.Protocol.*;

final class Inspector implements Backend {
    interface Editor {
        <T> T read(Callable<T> action) throws Exception;
        JsonObject selection();
        List<String> source(String owner, String engine) throws Exception;
        boolean editing();
        String assembly(String owner, String name, String desc) throws Exception;
        String setCode(String owner, String name, String desc, String code) throws Exception;
        String save(String path) throws Exception;
    }

    private final Map<String,ClassNode> classes;
    private final int variants;
    private final Editor editor;

    Inspector(Map<String,ClassNode> classes, int variants, Editor editor) {
        this.classes = classes;
        this.variants = variants;
        this.editor = editor;
    }

    private <T> T read(Callable<T> task) throws Exception {
        return editor == null ? task.call() : editor.read(task);
    }

    private static final class Page {
        private final int offset, limit;
        private int seen;
        private final JsonArray rows = new JsonArray();
        Page(JsonObject args) {
            offset = number(args,"offset",0);
            limit = number(args,"limit",40);
        }
        boolean accept() { return seen++ >= offset && rows.size() < limit; }
        boolean full() { return (long)seen > (long)offset + limit; }
        JsonObject finish() {
            return object("offset",offset,"nextOffset",full() ? offset+limit : null,"items",rows);
        }
    }

    private ClassNode find(String owner) {
        var node = classes.get(owner);
        if (node == null) throw new IllegalArgumentException("Class missing. Use jbm_classes to check its internal name.");
        return node;
    }

    static MethodNode method(ClassNode c, String name, String descriptor) {
        MethodNode result = null;
        for (MethodNode m : c.methods) {
            if (!m.name.equals(name) || (descriptor != null && !m.desc.equals(descriptor))) continue;
            if (result != null) throw new IllegalArgumentException("Ambiguous method. Supply desc from jbm_methods.");
            result = m;
        }
        if (result == null) throw new IllegalArgumentException("Method not found. Check name and desc with jbm_methods.");
        return result;
    }

    @Override
    public JsonObject call(String tool, JsonObject args) throws Exception {
        validate(tool,args);
        String owner = string(args,"owner","").replace('.','/');
        String name = string(args,"name","");
        String desc = string(args,"desc",null);
        String filter = string(args,"query","").toLowerCase(Locale.ROOT);
        Page page = new Page(args);
        if (tool.equals("jbm_workspace")) {
            return read(() -> {
                var versions = new TreeMap<Integer,Integer>();
                for (ClassNode c : classes.values()) versions.merge(c.version & 65535,1,Integer::sum);
                var status = object("mode",editor == null ? "archive" : "editor", "connected",true, "readOnly",editor == null || !editor.editing(),
                        "classCount",classes.size(),"classFileMajorCounts",versions);
                if (editor == null) status.addProperty("skippedVersionEntries",variants);
                return status;
            });
        }
        if (tool.equals("jbm_selection") && editor != null) return read(editor::selection);
        if (tool.equals("jbm_decompile") && editor != null) {
            String engine = string(args,"decompiler","CFR").toUpperCase(Locale.ROOT);
            var lines = editor.source(owner,engine);
            for (int i=0; i<lines.size() && !page.full(); i++) {
                if (page.accept()) page.rows.add(object("line",i+1,"text",Bytecode.clip(lines.get(i))));
            }
            var data = page.finish();
            data.addProperty("lineCount",lines.size());
            data.addProperty("engine",engine);
            return data;
        }
        if (editor != null) {
            switch (tool) {
                case "jbm_assembly" -> {
                    return object("owner",owner,"name",name,"desc",desc,"code",editor.assembly(owner,name,desc));
                }
                case "jbm_set_code" -> {
                    return object("result",editor.setCode(owner,name,desc,string(args,"code","")));
                }
                case "jbm_save" -> {
                    return object("result",editor.save(string(args,"path","")));
                }
                default -> { }
            }
        }
        if (Set.of("jbm_classes","jbm_references","jbm_hierarchy","jbm_search_strings").contains(tool)) {
            var keys = read(() -> new ArrayList<>(classes.keySet()));
            Collections.sort(keys);
            // Yield to Swing between chunks instead of keeping the event thread for a full-JAR scan.
            int step = tool.equals("jbm_references") || tool.equals("jbm_search_strings") ? 24 : 256;
            for (int i=0; i<keys.size() && !page.full(); i+=step) {
                var window = keys.subList(i,Math.min(keys.size(),i+step));
                read(() -> {
                    for (var key : window) {
                        if (page.full()) break;
                        ClassNode c = classes.get(key);
                        if (c == null) throw new IllegalStateException("Workspace changed. Retry.");
                        switch (tool) {
                            case "jbm_classes" -> {
                                if (key.toLowerCase(Locale.ROOT).contains(filter.replace('.','/')) && page.accept())
                                    page.rows.add(object("owner",key,"methods",c.methods.size(),"fields",c.fields.size()));
                            }
                            case "jbm_references" -> references(c,owner,name,desc,page);
                            case "jbm_search_strings" -> strings(c,filter,page);
                            case "jbm_hierarchy" -> {
                                if ((owner.equals(c.superName) || c.interfaces.contains(owner)) && page.accept())
                                    page.rows.add(object("owner",c.name,"via",owner.equals(c.superName) ? "superclass" : "interface"));
                            }
                        }
                    }
                    return null;
                });
            }
            var result = page.finish();
            if (tool.equals("jbm_hierarchy")) read(() -> {
                ClassNode c = find(owner);
                result.add("interfaces", JSON.toJsonTree(c.interfaces));
                var chain = new LinkedHashSet<String>();
                while (c != null && c.superName != null && chain.size() < 256 && chain.add(c.superName))
                    c = classes.get(c.superName);
                result.add("superclasses",JSON.toJsonTree(chain));
                return null;
            });
            return result;
        }
        return read(() -> {
            ClassNode c = find(owner);
            switch (tool) {
                case "jbm_class" -> {
                    return object("owner",c.name,"major",c.version & 65535,"minor",c.version >>> 16,
                            "superclass",c.superName,"interfaces",c.interfaces,"access",c.access,
                            "sourceFile",c.sourceFile,"signature",c.signature,"fields",c.fields.size(),
                            "methods",c.methods.size(),"outerClass",c.outerClass,"nestHost",c.nestHostClass);
                }
                case "jbm_methods" -> {
                    for (MethodNode m : c.methods) {
                        if (page.full()) break;
                        if (!(m.name+m.desc).toLowerCase(Locale.ROOT).contains(filter) || !page.accept()) continue;
                        var row = Bytecode.method(m);
                        int count = 0;
                        for (var n : m.instructions) if (n.getOpcode() >= 0) count++;
                        row.addProperty("instructionCount", count);
                        page.rows.add(row);
                    }
                    return page.finish();
                }
                case "jbm_fields" -> {
                    for (FieldNode f : c.fields) {
                        if (page.full()) break;
                        if ((f.name+" "+f.desc).toLowerCase(Locale.ROOT).contains(filter) && page.accept())
                            page.rows.add(object("name",f.name,"desc",f.desc,"signature",f.signature,"access",f.access));
                    }
                    return page.finish();
                }
                case "jbm_method" -> { return Bytecode.summary(method(c,name,desc)); }
                case "jbm_calls", "jbm_bytecode" -> {
                    var m = method(c,name,desc);
                    var targets = new IdentityHashMap<LabelNode,Integer>();
                    int index = 0;
                    for (var n : m.instructions) {
                        if (n instanceof LabelNode label) targets.put(label,index);
                        if (n.getOpcode() >= 0) index++;
                    }
                    int line = -1;
                    index = 0;
                    for (var n : m.instructions) {
                        if (page.full()) break;
                        if (n instanceof LineNumberNode ln) line = ln.line;
                        if (n.getOpcode() < 0) continue;
                        if ((!tool.equals("jbm_calls") || n instanceof MethodInsnNode || n instanceof InvokeDynamicInsnNode)
                                && page.accept()) page.rows.add(Bytecode.row(n,index,line,targets));
                        index++;
                    }
                    var data = page.finish();
                    data.addProperty("owner",owner);
                    data.addProperty("name",m.name);
                    data.addProperty("desc",m.desc);
                    return data;
                }
                default -> throw new IllegalArgumentException("Unavailable tool");
            }
        });
    }

    private static void strings(ClassNode c, String filter, Page page) {
        for (MethodNode m : c.methods) {
            int index = 0;
            for (var n : m.instructions) {
                if (n.getOpcode() < 0) continue;
                if (n instanceof LdcInsnNode ldc && ldc.cst instanceof String s
                        && s.toLowerCase(Locale.ROOT).contains(filter) && page.accept()) {
                    page.rows.add(object("owner",c.name,"name",m.name,"desc",m.desc,"index",index,
                            "value",Bytecode.clip(s)));
                }
                if (page.full()) return;
                index++;
            }
        }
    }

    private static void references(ClassNode c, String owner, String name, String desc, Page page) {
        for (MethodNode m : c.methods) {
            int index = 0;
            for (var n : m.instructions) {
                if (n.getOpcode() < 0) continue;
                boolean match = n instanceof MethodInsnNode call && owner.equals(call.owner)
                        && name.equals(call.name) && (desc == null || desc.equals(call.desc));
                if (n instanceof FieldInsnNode f) match = owner.equals(f.owner) && name.equals(f.name)
                        && (desc == null || desc.equals(f.desc));
                if (match && page.accept()) {
                    page.rows.add(object("owner",c.name,"name",m.name,"desc",m.desc,"index",index,
                            "opcode",Bytecode.op(n),"targetDesc",n instanceof MethodInsnNode call ? call.desc : ((FieldInsnNode)n).desc));
                }
                if (page.full()) return;
                index++;
            }
        }
    }
}
