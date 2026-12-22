package dev.joyel.mcp;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.tree.ClassNode;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;

/** Reads only the explicit launch argument. No extraction, resolution, loading or execution. */
final class Archive {
    private static final int MAX_CLASS = 8 << 20, MAX_TOTAL = 64 << 20;
    private final Map<String,ClassNode> classes = new TreeMap<>();
    private int total, variants;

    static Inspector open(Path path) throws IOException {
        if (!Files.isRegularFile(path)) throw new IOException("Expected a local JAR or .class file");
        Archive a = new Archive();
        if (path.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".class")) {
            try (InputStream in = Files.newInputStream(path)) { a.add(in); }
        } else {
            try (ZipFile zip = new ZipFile(path.toFile())) {
                if (zip.size() > 200_000) throw new IOException("Too many ZIP entries");
                var entries = zip.entries();
                while (entries.hasMoreElements()) {
                    ZipEntry e = entries.nextElement();
                    if (e.isDirectory() || !e.getName().endsWith(".class")) continue;
                    if (e.getName().startsWith("META-INF/versions/")) { a.variants++; continue; }
                    try (InputStream in = zip.getInputStream(e)) { a.add(in); }
                }
            }
        }
        if (a.classes.isEmpty()) throw new IOException("No base classes found");
        return new Inspector(a.classes, a.variants, null);
    }

    private void add(InputStream in) throws IOException {
        byte[] bytes = in.readNBytes(MAX_CLASS + 1);
        total += bytes.length;
        if (bytes.length > MAX_CLASS || total > MAX_TOTAL || classes.size() >= 25000)
            throw new IOException("Standalone limit reached (8 MiB/class, 64 MiB total, 25000 classes)");
        if (bytes.length < 10 || bytes[0] != (byte)0xca || bytes[1] != (byte)0xfe
                || bytes[2] != (byte)0xba || bytes[3] != (byte)0xbe)
            throw new IOException("Invalid class file");
        var node = new ClassNode();
        try {
            new ClassReader(bytes).accept(node, ClassReader.SKIP_FRAMES);
        } catch (RuntimeException | StackOverflowError ex) {
            throw new IOException("Unable to parse class: " + ex.getMessage() + ". For newer bytecode, use JByteMod plugin mode.");
        }
        if (classes.putIfAbsent(node.name,node) != null)
            throw new IOException("Duplicate class: " + node.name);
    }
}
