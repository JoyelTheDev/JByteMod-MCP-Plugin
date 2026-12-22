package dev.joyel.mcp;

import com.google.gson.*;
import java.io.*;
import java.net.*;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import static java.nio.charset.StandardCharsets.UTF_8;
import static dev.joyel.mcp.Protocol.*;

/** A private local link between the stdio process and a single user-enabled editor session. */
final class Bridge implements AutoCloseable {
    private static final Path DIR = Path.of(System.getProperty("user.home"),".jbytemod-mcp");
    private static final Path SESSION = DIR.resolve("session.json");
    private static final String START = "Open a local file, then choose Plugins > JByteMod MCP > Start sharing.";
    private static final String LOOPBACK = "127.0.0.1";
    private final ServerSocket listener;
    private final Backend backend;
    private final byte[] token = new byte[32];
    private final AtomicBoolean closed = new AtomicBoolean();
    private volatile Socket client;
    private final String record;

    static String config(String client) throws Exception {
        var jar = Path.of(Bridge.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        var entry = object("command","java","args",List.of("-jar",jar.toString()));
        if (client.equals("codex"))
            return "[mcp_servers.jbytemod]\ncommand = \"java\"\nargs = " + JSON.toJson(entry.get("args"));
        var config = switch (client) {
            case "generic" -> object("mcpServers",object("jbytemod",entry));
            case "vscode" -> {
                entry.addProperty("type","stdio");
                yield object("servers",object("jbytemod",entry));
            }
            case "opencode" -> object("mcp",object("servers",object("jbytemod",
                    object("type","local","command",List.of("java","-jar",jar.toString())))));
            default -> throw new IllegalArgumentException("Use generic, vscode, codex or opencode");
        };
        return new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create().toJson(config);
    }

    Bridge(Backend backend) throws IOException {
        this.backend = backend;
        new SecureRandom().nextBytes(token);
        listener = new ServerSocket(0, 8, InetAddress.getByName(LOOPBACK));
        record = JSON.toJson(object("port",listener.getLocalPort(),"token",HexFormat.of().formatHex(token)));
        try {
            Files.createDirectories(DIR);
            if (Files.isSymbolicLink(DIR)) throw new IOException("Expected a private session directory");
            if (Files.getFileStore(DIR).supportsFileAttributeView("posix"))
                Files.setPosixFilePermissions(DIR,PosixFilePermissions.fromString("rwx------"));
            Path tmp = Files.createTempFile(DIR,"session-",".tmp");
            try {
                Files.writeString(tmp,record);
                try {
                    Files.move(tmp,SESSION,StandardCopyOption.REPLACE_EXISTING,StandardCopyOption.ATOMIC_MOVE);
                } catch (AtomicMoveNotSupportedException ex) {
                    Files.move(tmp,SESSION,StandardCopyOption.REPLACE_EXISTING);
                }
            } finally { Files.deleteIfExists(tmp); }
        } catch (IOException | RuntimeException e) {
            listener.close();
            throw e;
        }
        Thread thread = new Thread(this::serve, "JByteMod-MCP");
        thread.setDaemon(true);
        thread.start();
    }

    private void serve() {
        while (!closed.get()) {
            try (var socket = listener.accept()) {
                client = socket;
                if (closed.get()) return;
                socket.setSoTimeout(2500);
                var in = new DataInputStream(new BufferedInputStream(socket.getInputStream()));
                if (!MessageDigest.isEqual(token,in.readNBytes(token.length))) continue;
                var request = receive(in,MAX_REQUEST);
                var response = execute(request);
                if (!closed.get()) send(socket.getOutputStream(),response,MAX_RESPONSE);
            } catch (IOException | RuntimeException | StackOverflowError ignored) {
                // Invalid or abandoned connections are discarded without logging credentials or user code.
            } finally { client = null; }
        }
    }

    private JsonObject execute(JsonObject request) {
        try {
            String tool = string(request,"tool","");
            var args = child(request,"args");
            validate(tool,args);
            var result = object("result",backend.call(tool,args));
            if (JSON.toJson(result).getBytes(UTF_8).length > MAX_RESPONSE)
                return object("error","Result too large. Use a smaller limit.");
            return result;
        } catch (Exception | LinkageError | StackOverflowError ex) {
            return object("error",Objects.toString(ex.getMessage(),"Unable to read this editor view"));
        }
    }

    static JsonObject call(String tool, JsonObject args) throws IOException {
        JsonObject response;
        try {
            if (!Files.isRegularFile(SESSION,LinkOption.NOFOLLOW_LINKS) || Files.size(SESSION)>1024)
                throw new IOException("No session");
            var endpoint = JsonParser.parseString(Files.readString(SESSION)).getAsJsonObject();
            int port = number(endpoint,"port",-1);
            byte[] secret = HexFormat.of().parseHex(string(endpoint,"token",""));
            if (secret.length!=32) throw new IOException("Bad session");
            try (var s = new Socket(Proxy.NO_PROXY)) {
                s.connect(new InetSocketAddress(LOOPBACK,port),1500);
                s.setSoTimeout(30000);
                s.getOutputStream().write(secret);
                send(s.getOutputStream(),object("tool",tool,"args",args),MAX_REQUEST);
                response = receive(new DataInputStream(s.getInputStream()),MAX_RESPONSE);
            }
        } catch (SocketTimeoutException timeout) {
            throw new IOException("Editor timeout. Try a smaller query.");
        } catch (RuntimeException | IOException e) {
            if (tool.equals("jbm_workspace"))
                return object("mode","editor","connected",false,"readOnly",true,"hint",START);
            throw new IOException("No active JByteMod session. " + START);
        }
        if (response.has("error")) throw new IOException(string(response,"error","Tool failed"));
        return child(response,"result");
    }

    private static void send(OutputStream out, JsonObject data, int max) throws IOException {
        var bytes = JSON.toJson(data).getBytes(UTF_8);
        if (bytes.length > max) throw new IOException("Message too large");
        var stream = new DataOutputStream(out);
        stream.writeInt(bytes.length);
        stream.write(bytes);
        stream.flush();
    }

    private static JsonObject receive(DataInputStream in, int max) throws IOException {
        int size = in.readInt();
        if (size <= 0 || size > max) throw new IOException("Invalid message length");
        byte[] bytes = new byte[size];
        in.readFully(bytes);
        return JsonParser.parseString(new String(bytes, UTF_8)).getAsJsonObject();
    }

    @Override public void close() {
        if (!closed.compareAndSet(false,true)) return;
        try { listener.close(); } catch (IOException ignored) {}
        Socket socket = client;
        if (socket != null) try { socket.close(); } catch (IOException ignored) {}
        try {
            if (Files.isRegularFile(SESSION,LinkOption.NOFOLLOW_LINKS) && Files.size(SESSION) < 1024
                    && record.equals(Files.readString(SESSION))) Files.deleteIfExists(SESSION);
        } catch (IOException ignored) {}
    }
}
