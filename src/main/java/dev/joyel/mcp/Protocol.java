package dev.joyel.mcp;

import com.google.gson.*;
import java.util.*;
import static java.util.Map.entry;

/** Shared schema and validation on both sides of the workspace boundary. */
final class Protocol {
    static final String VERSION = "1.0.0";
    static final Gson JSON = new GsonBuilder().disableHtmlEscaping().serializeNulls().create();
    static final Set<String> EDITOR_ONLY = Set.of("jbm_selection","jbm_decompile","jbm_assembly","jbm_set_code","jbm_save");
    static final Map<String,String> ENGINES = Map.of(
        "CFR","me.grax.jbytemod.decompiler.CFRDecompiler",
        "PROCYON","me.grax.jbytemod.decompiler.ProcyonDecompiler",
        "KOFFEE","me.grax.jbytemod.decompiler.KoffeeDecompiler",
        "VINEFLOWER","de.xbrowniecodez.jbytemod.decompiler.VineflowerDecompiler",
        "JDCORE","de.xbrowniecodez.jbytemod.decompiler.JDCoreDecompiler",
        "ASMIFIER","de.xbrowniecodez.jbytemod.decompiler.ASMifierDecompiler");
    static final int MAX_REQUEST = 128 * 1024, MAX_RESPONSE = 1024 * 1024;

    static JsonObject object(Object... fields) {
        JsonObject result = new JsonObject();
        for (int i = 0; i < fields.length; i += 2)
            result.add((String) fields[i], JSON.toJsonTree(fields[i + 1]));
        return result;
    }

    static String string(JsonObject obj, String name, String fallback) {
        if (!obj.has(name)) return fallback;
        JsonElement v = obj.get(name);
        if (!v.isJsonPrimitive() || !v.getAsJsonPrimitive().isString())
            throw new IllegalArgumentException("Expected text for " + name);
        return v.getAsString();
    }

    static int number(JsonObject obj, String name, int fallback) {
        if (!obj.has(name)) return fallback;
        JsonElement v = obj.get(name);
        if (v.isJsonPrimitive() && v.getAsJsonPrimitive().isNumber()) {
            try { return v.getAsBigDecimal().intValueExact(); }
            catch (ArithmeticException | NumberFormatException ignored) {}
        }
        throw new IllegalArgumentException("Expected an integer for " + name);
    }

    static JsonObject child(JsonObject obj, String key) {
        if (!obj.has(key)) return new JsonObject();
        if (!obj.get(key).isJsonObject()) throw new IllegalArgumentException(key + " must be an object");
        return obj.getAsJsonObject(key);
    }

    private static final Map<String, String> help = Map.ofEntries(
        entry("owner", "Internal JVM class name, e.g. demo/Widget. Dotted names are accepted."),
        entry("name", "Exact JVM member name, including <init> for a constructor."),
        entry("desc", "Exact JVM descriptor, e.g. (I)Ljava/lang/String;. Required for overloaded methods."),
        entry("query", "Case-insensitive literal substring, not a regular expression."),
        entry("offset", "Zero-based offset in the filtered results. Default 0."),
        entry("limit", "Page size, 1 to 100. Default 40."),
        entry("decompiler", "CFR (default), PROCYON, VINEFLOWER, JDCORE, KOFFEE or ASMIFIER."),
        entry("code", "Complete method body in the assembler text returned by jbm_assembly."),
        entry("path", "Absolute path of a new .jar or .class file. Existing files are never overwritten.")
    );

    private record Tool(String name, String description, String arguments, boolean write) {
        Tool(String name, String description, String arguments) { this(name, description, arguments, false); }

        JsonObject schema() {
            List<String> required = new ArrayList<>();
            JsonObject fields = new JsonObject();
            for (String spec : arguments.split(" ")) {
                if (spec.isBlank()) continue;
                String key = spec.replace("!", "");
                if (spec.endsWith("!")) required.add(key);
                boolean integer = key.equals("offset") || key.equals("limit");
                var type = object("description", help.get(key), "type", integer ? "integer" : "string");
                if (integer) {
                    type.addProperty("minimum", key.equals("limit") ? 1 : 0);
                    type.addProperty("maximum", key.equals("limit") ? 100 : Integer.MAX_VALUE);
                } else {
                    type.addProperty("minLength", 1);
                    type.addProperty("maxLength", key.equals("code") ? 65536 : 4096);
                }
                fields.add(key, type);
            }
            return object("type","object", "properties",fields, "required",required, "additionalProperties",false);
        }
    }

    private static final List<Tool> tools = List.of(
        new Tool("jbm_workspace", "Check connection, scope, class count and file format versions. Start here.", ""),
        new Tool("jbm_selection", "Get the editor's current class and method, including the exact descriptor.", ""),
        new Tool("jbm_classes", "List class names sorted by JVM internal name. Filter by name or package.", "query offset limit"),
        new Tool("jbm_class", "Inspect class metadata, superclass, interfaces, source name and member counts.", "owner!"),
        new Tool("jbm_fields", "List declared fields with descriptors, access flags and generic signatures.", "owner! query offset limit"),
        new Tool("jbm_methods", "List declared methods with descriptors, access flags and instruction counts.", "owner! query offset limit"),
        new Tool("jbm_method", "Inspect a method's descriptor, declared exceptions, limits, branch and opcode statistics.", "owner! name! desc"),
        new Tool("jbm_bytecode", "Read JVM instructions. Indices count real opcodes, not byte offsets. Targets use those same indices.", "owner! name! desc offset limit"),
        new Tool("jbm_calls", "List direct method calls and invokedynamic sites, including bootstrap handles.", "owner! name! desc offset limit"),
        new Tool("jbm_references", "Find direct calls and field accesses with an exact symbolic owner and name. Excludes reflection and inferred dispatch.", "owner! name! desc offset limit"),
        new Tool("jbm_hierarchy", "Show the superclass chain, declared interfaces and directly derived types in the workspace.", "owner! offset limit"),
        new Tool("jbm_decompile", "Read a class as Java lines using one of the editor's decompilers (CFR by default). Requires the plugin. Generated source is approximate.", "owner! decompiler offset limit"),
        new Tool("jbm_search_strings", "Find string constants (LDC) containing the text, with the method and instruction index that loads each one.", "query! offset limit"),
        new Tool("jbm_assembly", "Read a method as editable assembler text, with the labels jbm_set_code expects. Requires the plugin. Try-catch and local variable tables are not included.", "owner! name! desc"),
        new Tool("jbm_set_code", "Replace a method's instructions from assembler text. Needs the user to turn on Allow editing in the plugin menu. Try-catch and local variable entries are kept only if their labels remain declared. Not verified: check the result with jbm_decompile and enable the editor's compute_maxs option before saving.", "owner! name! desc! code!", true),
        new Tool("jbm_save", "Write the edited classes to a new .jar or .class file. Needs Allow editing. Never overwrites an existing file.", "path!", true)
    );

    static boolean known(String name) { return tools.stream().anyMatch(t -> t.name.equals(name)); }

    static JsonArray catalog(boolean standalone) {
        var array = new JsonArray();
        for (Tool t : tools) {
            if (standalone && EDITOR_ONLY.contains(t.name)) continue;
            array.add(object("name",t.name, "description",t.description, "inputSchema",t.schema(),
                "annotations",object("readOnlyHint",!t.write, "destructiveHint",t.name.equals("jbm_set_code"),
                        "idempotentHint",!t.write, "openWorldHint",false)));
        }
        return array;
    }

    static void validate(String name, JsonObject args) {
        var schema = tools.stream().filter(t -> t.name.equals(name)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Unknown tool " + name)).schema();
        var properties = schema.getAsJsonObject("properties");
        for (var k : schema.getAsJsonArray("required"))
            if (!args.has(k.getAsString())) throw new IllegalArgumentException("Missing " + k.getAsString());
        for (String key : args.keySet()) {
            if (!properties.has(key)) throw new IllegalArgumentException("Unexpected argument: " + key);
            var rule = properties.getAsJsonObject(key);
            if (rule.has("minimum")) {
                int n = number(args, key, 0);
                if (n < rule.get("minimum").getAsInt() || n > rule.get("maximum").getAsInt())
                    throw new IllegalArgumentException("Out of range: " + key);
            } else {
                int len = string(args, key, "").length();
                if (len == 0 || len > rule.get("maxLength").getAsInt()) throw new IllegalArgumentException("Invalid length: " + key);
            }
        }
    }

    interface Backend {
        JsonObject call(String name, JsonObject arguments) throws Exception;
    }
}
