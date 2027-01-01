@file:Suppress("IO_FILE_USAGE")

package org.jetbrains.jewel.scripts.bazel

import java.io.File
import java.io.IOException
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import org.junit.Test

class MetalavaSignaturesTest {
    private val workspaceDir = createSafeTempDir("metalava-signatures-test").resolve("workspace-${System.nanoTime()}")
    private val moduleDirectory = workspaceDir.resolve("platform/jewel/ui").apply { resolve("metalava").mkdirs() }
    private val sourceRoot = moduleDirectory.resolve("src/main/kotlin").apply { mkdirs() }
    private val classpathJar =
        workspaceDir.resolve("jars/compose.jar").apply {
            parentFile.mkdirs()
            writeText("")
        }
    private val module =
        MetalavaModule(
            name = "ui",
            directory = moduleDirectory,
            sourceRoots = listOf(sourceRoot, moduleDirectory.resolve("generated/missing")),
            classpath = listOf(classpathJar),
        )

    private val currentDump = moduleDirectory.resolve("build/reports/metalava/ui-api-current.txt")
    private val storedDump = moduleDirectory.resolve("metalava/ui-api-0.44.0.txt")
    private val baseline = moduleDirectory.resolve("metalava/ui-baseline-current.txt")

    /**
     * A Metalava that writes [dump] for a generate run, and exits with [checkExitCode] for a check run. A generate run
     * that fails writes no dump, unless [writesDumpBeforeFailure] is set: the real Metalava can write the dump and then
     * exit with an error for a warning. A check run with a baseline update writes [baselineUpdate] to the baseline
     * file. As in the real Metalava, the default holds only the baseline header.
     */
    private class FakeMetalava(
        private val dump: String = "// Signature format: 4.0\n",
        private val generateExitCode: Int = 0,
        private val checkExitCode: Int = 0,
        private val output: ProcessOutput? = null,
        private val writesDumpBeforeFailure: Boolean = false,
        private val baselineUpdate: String = "// Baseline format: 1.0\n",
    ) {
        val runs = mutableListOf<List<String>>()
        val workingDirs = mutableListOf<File>()

        fun run(args: List<String>, workingDir: File): ProcessOutput {
            runs += args
            workingDirs += workingDir
            val apiIndex = args.indexOf("--api")
            if (apiIndex == -1) {
                val baselineIndex = args.indexOf("--update-baseline")
                if (baselineIndex != -1) File(args[baselineIndex + 1]).writeText(baselineUpdate)
                return output ?: ProcessOutput(checkExitCode, "", "")
            }

            if (generateExitCode == 0 || writesDumpBeforeFailure) File(args[apiIndex + 1]).writeText(dump)
            return output ?: ProcessOutput(generateExitCode, "", "")
        }
    }

    /**
     * The runner under test. A command that starts with the launcher goes to [metalava], without the launcher. Each
     * other command goes to [diff].
     */
    private fun signatures(
        metalava: FakeMetalava,
        diff: ProcessRunner = ProcessRunner { command, _ -> error("Unexpected command: $command") },
    ): MetalavaSignatures {
        val launcher = "/runfiles/metalava"
        val processRunner = ProcessRunner { command, workingDir ->
            if (command.first() == launcher) {
                metalava.run(command.drop(1), workingDir)
            } else {
                diff.run(command, workingDir)
            }
        }
        return MetalavaSignatures(workspaceDir, jdkHome = "/jdk", metalavaLauncher = launcher, processRunner)
    }

    @Test
    fun `ApiSurface names the dump and baseline files the same as the Gradle tasks`() {
        assertEquals("ui-api-stable-0.44.0.txt", ApiSurface.Stable.apiFileName("ui", "0.44.0"))
        assertEquals("ui-api-0.44.0.txt", ApiSurface.Experimental.apiFileName("ui", "0.44.0"))
        assertEquals("ui-api-stable-current.txt", ApiSurface.Stable.apiFileName("ui", "current"))
        assertEquals("ui-baseline-stable-current.txt", ApiSurface.Stable.baselineFileName("ui"))
        assertEquals("ui-baseline-current.txt", ApiSurface.Experimental.baselineFileName("ui"))
    }

    @Test
    fun `buildGenerateArgs passes the classpath, the source roots and the experimental surface arguments`() {
        val jarA = File("/cp/a.jar")
        val jarB = File("/cp/b.jar")
        val kotlinRoot = File("/src/kotlin")
        val generatedRoot = File("/src/generated")
        val output = File("/out/ui-api-current.txt")
        val args =
            buildGenerateArgs(
                jdkHome = "/jdk",
                classpath = listOf(jarA, jarB),
                sourceRoots = listOf(kotlinRoot, generatedRoot),
                output = output,
                surface = ApiSurface.Experimental,
            )

        assertEquals(
            listOf(
                "--format=v4",
                "--jdk-home",
                "/jdk",
                "--classpath",
                "${jarA.absolutePath}${File.pathSeparator}${jarB.absolutePath}",
                "--source-path",
                "${kotlinRoot.absolutePath}${File.pathSeparator}${generatedRoot.absolutePath}",
                "--api",
                output.absolutePath,
                "--warnings-as-errors",
                "--hide-annotation",
                "org.jetbrains.jewel.foundation.InternalJewelApi",
                "--hide-annotation",
                "org.jetbrains.annotations.ApiStatus.Internal",
                "--suppress-compatibility-meta-annotation",
                "org.jetbrains.jewel.foundation.GeneratedFromIntelliJSources",
                "--suppress-compatibility-meta-annotation",
                "org.jetbrains.jewel.foundation.ExperimentalJewelApi",
                "--suppress-compatibility-meta-annotation",
                "org.jetbrains.annotations.ApiStatus.Experimental",
            ),
            args,
        )
    }

    @Test
    fun `the stable surface hides the experimental annotations on top of the experimental surface arguments`() {
        assertEquals(
            apiSurfaceArgs(ApiSurface.Experimental) +
                listOf(
                    "--hide-annotation",
                    "org.jetbrains.jewel.foundation.ExperimentalJewelApi",
                    "--hide-annotation",
                    "org.jetbrains.annotations.ApiStatus.Experimental",
                ),
            apiSurfaceArgs(ApiSurface.Stable),
        )
    }

    @Test
    fun `buildCheckArgs compares the current dump with the released dump and passes the baseline`() {
        val currentDump = File("/out/ui-api-current.txt")
        val referenceDump = File("/metalava/ui-api-0.44.0.txt")
        val baseline = File("/metalava/ui-baseline-current.txt")
        val args =
            buildCheckArgs(
                jdkHome = "/jdk",
                currentDump = currentDump,
                referenceDump = referenceDump,
                baseline = baseline,
                surface = ApiSurface.Experimental,
                updateBaseline = false,
            )

        assertEquals(
            listOf(
                "--format=v4",
                "--jdk-home",
                "/jdk",
                "--source-files",
                currentDump.absolutePath,
                "--check-compatibility:api:released",
                referenceDump.absolutePath,
                "--warnings-as-errors",
            ) + apiSurfaceArgs(ApiSurface.Experimental) + listOf("--baseline", baseline.absolutePath),
            args,
        )
    }

    @Test
    fun `buildCheckArgs adds the baseline update arguments last`() {
        val baseline = File("/metalava/ui-baseline-current.txt")
        val args =
            buildCheckArgs(
                jdkHome = "/jdk",
                currentDump = File("/out/ui-api-current.txt"),
                referenceDump = File("/metalava/ui-api-0.44.0.txt"),
                baseline = baseline,
                surface = ApiSurface.Stable,
                updateBaseline = true,
            )

        assertEquals(listOf("--pass-baseline-updates", "--update-baseline", baseline.absolutePath), args.takeLast(3))
    }

    @Test
    fun `splitToolOutput replaces the unreadable metadata lines with one entry for each jar`() {
        val stdlibLine = { module: String ->
            "e: file:///base/external/lib/file/kotlin-stdlib-2.5.0-RC.jar!/META-INF/$module.kotlin_module Module was " +
                "compiled with an incompatible version of Kotlin. The binary version of its metadata is 2.5.0, " +
                "expected version is 2.2.0."
        }
        val output =
            ProcessOutput(
                exitCode = 0,
                stdout = "a line of the standard output\n",
                stderr = stdlibLine("kotlin-stdlib") + "\n" + stdlibLine("kotlin-stdlib-jdk8") + "\nan error line\n",
            )

        val (text, unreadable) = splitToolOutput(output)

        assertEquals("a line of the standard output\nan error line", text)
        assertEquals(setOf(UnreadableMetadata("kotlin-stdlib-2.5.0-RC.jar", "2.5.0", "2.2.0")), unreadable)
    }

    @Test
    fun `validate generates the dump in the module directory and succeeds when the check passes`() {
        storedDump.writeText("// Signature format: 4.0\n")
        val metalava = FakeMetalava()

        val result = signatures(metalava).validate(module, ApiSurface.Experimental, "0.44.0", updateBaseline = false)

        assertTrue(result.isSuccess, result.message)
        assertEquals("// Signature format: 4.0\n", currentDump.readText())
        assertEquals("// Baseline format: 1.0\n", baseline.readText(), "validate must create a missing baseline file")
        assertEquals(listOf(moduleDirectory, moduleDirectory), metalava.workingDirs)

        val (generateArgs, checkArgs) = metalava.runs
        assertEquals(classpathJar.absolutePath, generateArgs[generateArgs.indexOf("--classpath") + 1])
        assertEquals(sourceRoot.absolutePath, generateArgs[generateArgs.indexOf("--source-path") + 1])
        assertEquals(storedDump.absolutePath, checkArgs[checkArgs.indexOf("--check-compatibility:api:released") + 1])
    }

    @Test
    fun `validate removes the patch of an earlier run when the check passes`() {
        storedDump.writeText("// Signature format: 4.0\n")
        val oldPatch = moduleDirectory.resolve("build/reports/metalava/ui-api-current.patch")
        oldPatch.parentFile.mkdirs()
        oldPatch.writeText("the patch of an earlier run\n")

        val result = signatures(FakeMetalava()).validate(module, ApiSurface.Experimental, "0.44.0", false)

        assertTrue(result.isSuccess, result.message)
        assertFalse(oldPatch.exists(), "a patch of an earlier run must not stay after a check that passes")
    }

    @Test
    fun `validate fails with the patch and writes the patch file when the check fails`() {
        storedDump.writeText("// Signature format: 4.0\n")
        val metalava = FakeMetalava(checkExitCode = 255)
        var diffCommand = emptyList<String>()
        val diff = ProcessRunner { command, _ ->
            diffCommand = command
            ProcessOutput(1, "--- a/x\n+++ b/x\n-removed", "")
        }

        val result = signatures(metalava, diff).validate(module, ApiSurface.Experimental, "0.44.0", false)

        assertFalse(result.isSuccess)
        assertContains(result.message, "Experimental API compatibility check failed")
        assertContains(result.message, "-removed")
        val patchFile = moduleDirectory.resolve("build/reports/metalava/ui-api-current.patch")
        assertContains(result.message, "git -C '${workspaceDir.absolutePath}' apply '${patchFile.absolutePath}'")
        assertEquals("--- a/x\n+++ b/x\n-removed\n", patchFile.readText())
        assertEquals(listOf(storedDump.absolutePath, currentDump.absolutePath), diffCommand.takeLast(2))
    }

    @Test
    fun `validate fails before it runs Metalava when the stored dump of the release does not exist`() {
        val metalava = FakeMetalava()

        val result = signatures(metalava).validate(module, ApiSurface.Stable, "0.45.0", updateBaseline = false)

        assertFalse(result.isSuccess)
        assertContains(result.message, "ui-api-stable-0.45.0.txt")
        assertContains(result.message, "--release 0.45.0")
        assertTrue(metalava.runs.isEmpty(), "Metalava must not run without a stored dump to compare with")
    }

    @Test
    fun `validate with a baseline update names the baseline file that the check changed`() {
        storedDump.writeText("// Signature format: 4.0\n")
        val metalava = FakeMetalava(baselineUpdate = "// Baseline format: 1.0\nRemovedClass: org.jetbrains.Foo:\n")

        val result = signatures(metalava).validate(module, ApiSurface.Experimental, "0.44.0", updateBaseline = true)

        assertTrue(result.isSuccess, result.message)
        assertFalse("Compatible" in result.message, result.message)
        assertContains(result.message, "changed the baseline file platform/jewel/ui/metalava/ui-baseline-current.txt")
    }

    @Test
    fun `validate with a baseline update reports a compatible API when the baseline file does not change`() {
        storedDump.writeText("// Signature format: 4.0\n")

        val result =
            signatures(FakeMetalava()).validate(module, ApiSurface.Experimental, "0.44.0", updateBaseline = true)

        assertTrue(result.isSuccess, result.message)
        assertEquals("Compatible with ui-api-0.44.0.txt", result.message)
    }

    @Test
    fun `validate fails with the output of Metalava when the generation fails`() {
        storedDump.writeText("// Signature format: 4.0\n")
        val metalava = FakeMetalava(generateExitCode = 1, output = ProcessOutput(1, "", "error: Unresolved type\n"))

        val result = signatures(metalava).validate(module, ApiSurface.Experimental, "0.44.0", updateBaseline = false)

        assertFalse(result.isSuccess)
        assertContains(result.message, "could not generate the Experimental API dump")
        assertEquals("error: Unresolved type", result.toolOutput)
        assertEquals(1, metalava.runs.size)
    }

    @Test
    fun `validate fails before it runs Metalava when a classpath jar does not exist`() {
        storedDump.writeText("// Signature format: 4.0\n")
        val missingJar = workspaceDir.resolve("jars/missing.abi.jar")
        val moduleWithMissingJar =
            MetalavaModule(
                name = module.name,
                directory = module.directory,
                sourceRoots = module.sourceRoots,
                classpath = module.classpath + missingJar,
            )
        val metalava = FakeMetalava()

        val result =
            signatures(metalava)
                .validate(moduleWithMissingJar, ApiSurface.Experimental, "0.44.0", updateBaseline = false)

        assertFalse(result.isSuccess)
        assertContains(result.message, "1 of the 2 classpath jars of ui do not exist")
        assertContains(result.message, missingJar.absolutePath)
        assertTrue(metalava.runs.isEmpty(), "Metalava must not run with an incomplete classpath")
    }

    @Test
    fun `runStepOrFail turns an IOException of a step into a failed result`() {
        val result =
            runStepOrFail(module, ApiSurface.Stable) { _, _ -> throw IOException("Cannot run program \"metalava\"") }

        assertFalse(result.isSuccess)
        assertEquals("ui", result.moduleName)
        assertEquals(ApiSurface.Stable, result.surface)
        assertContains(result.message, "Cannot run program \"metalava\"")
    }

    @Test
    fun `runStepOrFail returns the result of a step that does not throw`() {
        val expected = StepResult("ui", ApiSurface.Stable, isSuccess = true, message = "done")

        assertSame(expected, runStepOrFail(module, ApiSurface.Stable) { _, _ -> expected })
    }

    @Test
    fun `update writes the current dump over the stored dump of the release`() {
        storedDump.writeText("the old dump\n")
        val metalava = FakeMetalava(dump = "the new dump\n")

        val result = signatures(metalava).update(module, ApiSurface.Experimental, "0.44.0")

        assertTrue(result.isSuccess, result.message)
        assertEquals("the new dump\n", storedDump.readText())
        assertContains(result.message, "platform/jewel/ui/metalava/ui-api-0.44.0.txt")
    }

    @Test
    fun `update creates a missing baseline file with the baseline header and names it`() {
        val result = signatures(FakeMetalava()).update(module, ApiSurface.Experimental, "0.44.0")

        assertTrue(result.isSuccess, result.message)
        assertEquals("// Baseline format: 1.0\n", baseline.readText())
        assertContains(result.message, "Created platform/jewel/ui/metalava/ui-baseline-current.txt")
    }

    @Test
    fun `update keeps an existing baseline file`() {
        baseline.parentFile.mkdirs()
        baseline.writeText("// Baseline format: 1.0\nRemovedClass: org.jetbrains.Foo:\n")

        val result = signatures(FakeMetalava()).update(module, ApiSurface.Experimental, "0.44.0")

        assertTrue(result.isSuccess, result.message)
        assertEquals("// Baseline format: 1.0\nRemovedClass: org.jetbrains.Foo:\n", baseline.readText())
        assertFalse("Created" in result.message, result.message)
    }

    @Test
    fun `update keeps the stored dump when the generation fails`() {
        storedDump.writeText("the old dump\n")

        val result = signatures(FakeMetalava(generateExitCode = 1)).update(module, ApiSurface.Experimental, "0.44.0")

        assertFalse(result.isSuccess)
        assertEquals("the old dump\n", storedDump.readText())
    }

    @Test
    fun `update keeps the stored dump when Metalava writes a dump and then fails`() {
        storedDump.writeText("the old dump\n")
        val metalava =
            FakeMetalava(dump = "a dump of a failed run\n", generateExitCode = 1, writesDumpBeforeFailure = true)

        val result = signatures(metalava).update(module, ApiSurface.Experimental, "0.44.0")

        assertFalse(result.isSuccess)
        assertEquals("the old dump\n", storedDump.readText())
    }

    @Test
    fun `validate does not run the check when Metalava writes a dump and then fails`() {
        storedDump.writeText("// Signature format: 4.0\n")
        val metalava = FakeMetalava(generateExitCode = 1, writesDumpBeforeFailure = true)

        val result = signatures(metalava).validate(module, ApiSurface.Experimental, "0.44.0", updateBaseline = false)

        assertFalse(result.isSuccess)
        assertContains(result.message, "could not generate the Experimental API dump")
        assertEquals(1, metalava.runs.size)
    }

    @Test
    fun `cleanMetalavaBaseline writes the header and reports the previous content`() {
        baseline.writeText("// Baseline format: 1.0\nRemovedMethod: org.jetbrains.jewel.ui.Foo#bar():\n    Removed\n")

        val result = cleanMetalavaBaseline(moduleDirectory, ApiSurface.Experimental, workspaceDir)

        assertTrue(result.isSuccess)
        assertEquals("// Baseline format: 1.0\n", baseline.readText())
        assertContains(result.message, "platform/jewel/ui/metalava/ui-baseline-current.txt")
        assertContains(result.message, "RemovedMethod: org.jetbrains.jewel.ui.Foo#bar():")
    }

    @Test
    fun `cleanMetalavaBaseline creates a missing baseline file without a previous content report`() {
        val stableBaseline = moduleDirectory.resolve("metalava/ui-baseline-stable-current.txt")

        val result = cleanMetalavaBaseline(moduleDirectory, ApiSurface.Stable, workspaceDir)

        assertEquals("// Baseline format: 1.0\n", stableBaseline.readText())
        assertFalse("previous content" in result.message)
    }

    @Test
    fun `cleanMetalavaBaseline returns a failed result when it cannot write the baseline file`() {
        // A directory at the path of the baseline file makes the write fail.
        baseline.mkdirs()

        val result = cleanMetalavaBaseline(moduleDirectory, ApiSurface.Experimental, workspaceDir)

        assertFalse(result.isSuccess)
        assertEquals("ui", result.moduleName)
        assertContains(result.message, "Could not reset platform/jewel/ui/metalava/ui-baseline-current.txt")
    }

    @Test
    fun `formatStepResult prints the output of Metalava before the message of a failure`() {
        val failure =
            StepResult("ui", ApiSurface.Stable, isSuccess = false, message = "THE MESSAGE", toolOutput = "THE CAUSE")

        val text = formatStepResult(failure)

        assertContains(text, "ui (Stable)")
        assertTrue(text.indexOf("THE CAUSE") < text.indexOf("THE MESSAGE"), text)
    }

    @Test
    fun `formatUnreadableMetadataWarning names the first jars and counts the others`() {
        val jars = (1..5).map { UnreadableMetadata("lib$it.abi.jar", "2.5.0", "2.2.0") }

        val warning = formatUnreadableMetadataWarning(jars + jars)

        assertContains(warning.orEmpty(), "up to version 2.2.0")
        assertContains(warning.orEmpty(), "5 jar(s)")
        assertContains(warning.orEmpty(), "lib1.abi.jar (2.5.0), lib2.abi.jar (2.5.0), lib3.abi.jar (2.5.0) and 2 more")
    }

    @Test
    fun `formatUnreadableMetadataWarning returns null when Metalava read all the metadata`() {
        assertNull(formatUnreadableMetadataWarning(emptyList()))
    }
}
