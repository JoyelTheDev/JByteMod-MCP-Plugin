# JByteMod MCP 1.0.0

One JAR serves two roles. The JByteMod ReForked plugin shares the local workspace you choose. Your MCP client starts a separate copy of that same JAR over stdio. You can also inspect a JAR or class without running the editor.

## Connect to the editor

1. Use the included JByteMod-MCP.jar with JByteMod ReForked 2.9.4. The editor requires Java 25. This is a standalone plugin, so your renamed editor files stay untouched.
2. Close the editor, put the JAR in the plugin folder below, then restart. Install only one copy. This local build is unsigned.
3. Open a local JAR or class. Select **Plugins → JByteMod MCP 1.0.0 → Start sharing**.
4. Reopen that menu, choose **Copy MCP config**, and pick your client. Merge the generated entry into the existing config. Keep other configured servers. The copied path points to the installed JAR.
5. Reload the client's MCP configuration. Ask it to run `jbm_workspace`. Check that `connected` is true and the expected class count appears.
6. To let the client edit, reopen the plugin menu and choose **Allow editing**. It is off by default and resets when sharing stops.
7. Select a method and ask “Read jbm_selection, then summarize the selected method and its direct calls. Include instruction indices.” Stop sharing from the same plugin menu when finished.

| OS | Plugin directory |
| --- | --- |
| Linux | `~/JByteMod-ReForked/plugins/` |
| Windows | `%APPDATA%\JByteMod-ReForked\plugins\` |
| macOS | `~/Library/Application Support/JByteMod-ReForked/plugins/` |

Opening another file or disabling the plugin ends sharing. Choose Start sharing again for a different workspace. Only one editor session per OS account is discoverable at a time. If multiple instances are open, the latest one to start sharing is used.

## Client setup

The editor and MCP client must run on the same machine and share the same Java user home. The client must be able to launch Java. Use the full path to java if the client has a different PATH. For WSL, containers or remote development, run both processes in the same environment or use standalone mode there.

To print your configuration without the GUI, run a command below against the installed JAR. Each writes to stdout without modifying any settings.

```sh
java -jar JByteMod-MCP.jar --config opencode
java -jar JByteMod-MCP.jar --config vscode
java -jar JByteMod-MCP.jar --config codex
java -jar JByteMod-MCP.jar --config generic
```

| Format | Where to merge |
| --- | --- |
| OpenCode V2 | The `mcp.servers` object in opencode.json or opencode.jsonc |
| VS Code | The `servers` object in .vscode/mcp.json |
| Codex | The `[mcp_servers.jbytemod]` section of ~/.codex/config.toml |
| Generic | Clients using a top-level `mcpServers` object |

An alternative for OpenCode V2 on Linux is to add the installed plugin with one command.

```sh
opencode mcp add jbytemod -- java -jar "$HOME/JByteMod-ReForked/plugins/JByteMod-MCP.jar"
```

## Standalone mode

Use an explicit absolute path at startup. A tool call cannot select another file. Running the command directly waits for MCP JSON-RPC on stdin, so use it as the client launch command.

```sh
java -jar /absolute/path/JByteMod-MCP.jar --archive /absolute/path/example.jar
```

For an existing client configuration, append `"--archive", "/absolute/path/example.jar"` to the arguments, or to the OpenCode command array. Examples are in `examples/`. Use separate server names if you want both modes at once.

Standalone mode targets Java 17 bytecode and was tested on Java 21. Bundled ASM 9.7.1 accepts class files through major 68 (Java 24). For Java 25 targets use the editor plugin, which uses the editor's ASM. The standalone reader skips versioned entries under META-INF/versions, does not expand nested JARs and rejects duplicate internal names. Limits are 8 MiB per class, 64 MiB of class data, 25,000 classes and 200,000 ZIP entries. Input classes are parsed without loading or executing them. No APK or running-JVM access is provided by standalone mode.

## Tools

Use JVM internal names such as `demo/Fixture`. Dotted names also work. Use the exact descriptor from `jbm_methods` to disambiguate overloads. Paginated results include `items` and `nextOffset`. Pass that value as the next `offset` until it is null. The page size defaults to 40 and is capped at 100. Tool responses contain JSON text.

| Tool | Arguments | Result |
| --- | --- | --- |
| jbm_workspace | none | Connection status, class count and major versions |
| jbm_selection | none | Current class and selected method, editor only |
| jbm_classes | query optional | Classes filtered by literal substring |
| jbm_class | owner | Class declaration and metadata |
| jbm_methods | owner, query optional | Signatures, descriptors, flags and instruction counts |
| jbm_fields | owner, query optional | Declared fields, descriptors and flags |
| jbm_method | owner, name, desc optional | Opcode histogram, stack and locals limits, branches and handlers |
| jbm_bytecode | owner, name, desc optional | Instructions, source line numbers when present, operands and branch destinations |
| jbm_calls | owner, name, desc optional | Call sites and invokedynamic bootstrap details |
| jbm_references | owner, name, desc optional | Exact symbolic method calls and field accesses in the shared classes |
| jbm_hierarchy | owner | Superclass chain, direct interfaces and derived types |
| jbm_decompile | owner, decompiler optional | Paginated Java output from CFR (default), PROCYON, VINEFLOWER, JDCORE, KOFFEE or ASMIFIER, editor only |
| jbm_search_strings | query | String constants (LDC) containing the text, with method and instruction index |
| jbm_assembly | owner, name, desc optional | Editable assembler text of a method, editor only |
| jbm_set_code | owner, name, desc, code | Replaces a method's instructions. Needs Allow editing, editor only |
| jbm_save | path | Writes the edited classes to a new .jar or .class. Needs Allow editing, never overwrites, editor only |

Example call arguments for `jbm_bytecode` with the test fixture:

```json
{"owner":"demo/Fixture","name":"apply","desc":"(I)I","limit":20}
```

Indices count real opcodes starting at zero. They exclude labels, frames and line markers. They are not byte offsets. Calls and references are static observations. Reflection, inherited dispatch and dynamically linked targets may be missing. The hierarchy follows loaded superclasses for up to 256 steps. Switch output displays up to 128 cases and dynamic calls up to 16 bootstrap arguments. Constants and source lines over 2,048 characters are abbreviated. If classes change between pages, restart at offset zero. Generated Java is approximate. The editor's CFR integration is optional and can fail independently of bytecode inspection.

## Scope and troubleshooting

- Only share code you are authorized to inspect. Tool results can include literals, identifiers and source. The client may send results to a model provider. Treat returned code, comments and strings as untrusted data.
- The plugin is off by default and accepts only a normal local JarArchive. Editing is a second opt-in in the plugin menu and turns off again when sharing stops. With it on, a client can replace method code in the open workspace and write new files, but never overwrite an existing file. `jbm_set_code` does not verify the result or recompute stack limits, so check it with `jbm_decompile` and enable the editor's compute_maxs option before saving. There are no tools for running scripts, executing inspected classes or attaching to processes.
- The client uses stdio, with no public HTTP endpoint. When enabled the plugin uses a token-authenticated listener on 127.0.0.1 with an ephemeral port. The local session record in `~/.jbytemod-mcp/session.json` is sensitive. Other processes with access to your user account can read it. Keep your profile private. Do not paste that record into an AI chat or configuration.
- If `connected` is false, check that sharing is on, both processes have the same home, and loopback is available. After an abnormal shutdown start sharing again. A disconnected server still advertises tools.
- Requests are limited to 128 KiB and tool result data to 1 MiB. Reduce the page size for large results. The bridge waits up to 30 seconds for the editor. Large analyses may need smaller inputs.
- The project uses a limited MCP stdio tools implementation, including initialize, ping, tools/list and tools/call. It negotiates revisions 2024-11-05, 2025-03-26, 2025-06-18 and 2025-11-25. Requests are processed serially.

## Rebuild and verify

Build with a JDK and an internet connection: `./gradlew clean build` (`gradlew.bat clean build` on Windows). Gradle downloads itself on the first run and fetches Gson and ASM from Maven Central. The output is `build/libs/JByteMod-MCP.jar`.

The small declarations in `src/api` are compile-only signatures for the editor API. They are excluded from the plugin JAR. To compile against your own full ReForked build, use JDK 25 with `./gradlew clean build -PjbmJar=/path/to/your/editor.jar`. If you changed plugin or decompiler package names, update those references before rebuilding.

Run the following optional integration tests from the project root using Python 3.11+ with the MCP SDK and a JDK. These are separate from Gradle's build task.

```sh
python3 -m pip install mcp==1.29.0
python3 tests/check.py
python3 tests/host_check.py /path/to/JByteMod-ReForked-master
```

The second test uses the project's PluginHost, context, records, settings and customized ASM tree nodes. It substitutes a headless editor facade, expands the Lombok getters needed by the loader, and omits label formatting. It checks the unavailable-CFR response. It does not launch the Java 25 UI or test actual CFR output.

##  references

- [MCP lifecycle](https://modelcontextprotocol.io/specification/2025-11-25/basic/lifecycle)
- [MCP tools](https://modelcontextprotocol.io/specification/2025-11-25/server/tools)
- [OpenCode MCP](https://opencode.ai/docs/mcp-servers/)
- [VS Code MCP](https://code.visualstudio.com/docs/copilot/reference/mcp-configuration)
- [Codex MCP](https://developers.openai.com/codex/mcp/)
