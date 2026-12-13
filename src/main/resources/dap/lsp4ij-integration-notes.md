# cuda-gdb DAP / LSP4IJ integration notes (prepared, not wired)

Status: **not wired**. This repo does not yet declare the LSP4IJ dependency or plugin.xml
extension points. The pure model `com.gpudev.toolchain.debug.dap.CudaGdbDapLaunchConfig`
is the compile-safe seam that builds the adapter command line and DAP request arguments.

## Adapter (parallel work)

Python stdio DAP adapter:

```text
python3 <cuda_gdb_dap_adapter.py> --gdb <cuda-gdb-path> [--interpreter mi2]
```

DAP requests:
- `launch` arguments: `program`, `args`, `cwd`, `env`
- `attach` arguments: `pid`

## When wiring (other agent / follow-up)

1. Add optional LSP4IJ dependency in `build.gradle.kts` (do not do in this task; build files owned by platform-bump agent).
   Example shape (verify version against target platform):
   ```kotlin
   // build.gradle.kts
   intellij {
       plugins.set(listOf(/* existing */ "com.redhat.devtools.lsp4ij:<version>"))
   }
   ```
   Or use Gradle plugin dependency per the project's chosen convention.

2. Add optional plugin dependency in `plugin.xml` (do not do in this task):
   ```xml
   <depends optional="true" config-file="lsp4ij-dap.xml">com.redhat.devtools.lsp4ij</depends>
   ```

3. Register the DAP server in the optional config file (e.g. `src/main/resources/META-INF/lsp4ij-dap.xml`):
   ```xml
   <idea-plugin>
       <extensions defaultExtensionNs="com.redhat.devtools.lsp4ij">
           <debugAdapterServer
                   id="gpudev.cuda-gdb"
                   name="CUDA-GDB (DAP)"
                   factoryClass="com.gpudev.toolchain.debug.dap.lsp4ij.CudaGdbDebugAdapterDescriptorFactory"/>
       </extensions>
   </idea-plugin>
   ```

4. Implement factory/descriptor (requires LSP4IJ on classpath). Suggested skeleton:

```kotlin
package com.gpudev.toolchain.debug.dap.lsp4ij

import com.gpudev.toolchain.debug.dap.CudaGdbDapLaunchConfig
import com.intellij.execution.configurations.GeneralCommandLine
import com.intellij.execution.process.ProcessHandler
import com.intellij.execution.process.ProcessHandlerFactory
import com.intellij.execution.process.ProcessTerminatedListener
import com.intellij.openapi.project.Project
import com.intellij.xdebugger.XDebugSession
import com.redhat.devtools.lsp4ij.dap.DebugAdapterDescriptor
import com.redhat.devtools.lsp4ij.dap.DebugAdapterDescriptorFactory
import com.redhat.devtools.lsp4ij.dap.DebugMode
import com.redhat.devtools.lsp4ij.dap.configurations.DAPRunConfigurationOptions
import com.redhat.devtools.lsp4ij.dap.definitions.DebugAdapterServerDefinition

class CudaGdbDebugAdapterDescriptorFactory : DebugAdapterDescriptorFactory() {
    override fun getServerDefinition(): DebugAdapterServerDefinition =
        // return the definition registered for id "gpudev.cuda-gdb"
        TODO("lookup DebugAdapterManager/server definition by id")

    override fun createDebugAdapterDescriptor(
        options: DAPRunConfigurationOptions,
        environment: com.intellij.execution.runners.ExecutionEnvironment
    ): DebugAdapterDescriptor = CudaGdbDebugAdapterDescriptor(options, environment.project)
}

class CudaGdbDebugAdapterDescriptor(
    private val options: DAPRunConfigurationOptions,
    private val project: Project
) : DebugAdapterDescriptor() {

    // Source of truth for command/args; replace hardcoded paths with resolved toolchain settings.
    private val config = CudaGdbDapLaunchConfig(
        adapterScript = "/path/to/cuda_gdb_dap_adapter.py", // TODO: resolve/bundle
        gdbPath = "cuda-gdb" // TODO: resolve from ToolchainService/RunSpec
    )

    override fun getName(): String = "CUDA-GDB (DAP)"

    override fun startServer(): ProcessHandler {
        val command = GeneralCommandLine(config.adapterCommand())
            .withCharset(Charsets.UTF_8)
        val handler = ProcessHandlerFactory.getInstance().createColoredProcessHandler(command)
        ProcessTerminatedListener.attach(handler)
        return handler
    }

    override fun getDapParameters(): MutableMap<String, Any> {
        // TODO: branch on launch/attach from options; map working dir/env/program/args/pid.
        // Example launch:
        // return config.launchArguments(program = ..., args = ..., cwd = ..., env = ...).toMutableMap()
        // Example attach:
        // return config.attachArguments(pid = ...).toMutableMap()
        return mutableMapOf()
    }
}
```

Notes:
- The exact LSP4IJ base-class signatures vary by LSP4IJ version; confirm against the version
  selected for the platform bump (LSP4IJ DAP API changed across releases).
- `DebugAdapterDescriptor` also exposes `getServerReadyConfig()`, `getDebugMode()`,
  and file-type gating (`isDebuggableFile`) where supported; wire as needed.
- For remote/plugin-SSH targets, the adapter process must run where cuda-gdb runs (remote host)
  and paths must be mapped via the existing `PathMapper`/toolchain resolution — do not assume local.
- Keep all LSP4IJ-dependent classes in a package/files that are only loaded when the optional
  dependency is present (separate optional config xml / plugin dependency).
