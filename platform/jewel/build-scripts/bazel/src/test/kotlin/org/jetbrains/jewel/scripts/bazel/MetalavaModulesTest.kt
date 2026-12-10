@file:Suppress("IO_FILE_USAGE")

package org.jetbrains.jewel.scripts.bazel

import java.io.File
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.Test

class MetalavaModulesTest {
    private val workspaceDir = createSafeTempDir("metalava-modules-test").resolve("workspace-${System.nanoTime()}")
    private val jewelRoot = workspaceDir.resolve("platform/jewel")

    private fun file(path: String, content: String = ""): File =
        workspaceDir.resolve(path).apply {
            parentFile.mkdirs()
            writeText(content)
        }

    private fun module(path: String): File = jewelRoot.resolve(path).apply { resolve("metalava").mkdirs() }

    @Test
    fun `findMetalavaModuleDirectories finds each directory with a metalava directory, sorted by path`() {
        module("ui")
        module("markdown/extensions/autolink")
        module("foundation")
        jewelRoot.resolve("samples/showcase/src").mkdirs()

        assertEquals(
            listOf("foundation", "markdown/extensions/autolink", "ui"),
            findMetalavaModuleDirectories(jewelRoot).map { it.relativeTo(jewelRoot).invariantSeparatorsPath },
        )
    }

    @Test
    fun `findMetalavaModuleDirectories ignores the Gradle reports directory and the build logic`() {
        module("ui")
        jewelRoot.resolve("ui/build/reports/metalava").mkdirs()
        jewelRoot.resolve("buildSrc/src/main/kotlin/org/jetbrains/jewel/buildlogic/metalava").mkdirs()

        assertEquals(listOf(jewelRoot.resolve("ui")), findMetalavaModuleDirectories(jewelRoot))
    }

    @Test
    fun `normalizeModulePath accepts a Gradle project path and a directory path`() {
        assertEquals("markdown/core", normalizeModulePath(":markdown:core"))
        assertEquals("markdown/core", normalizeModulePath("markdown:core"))
        assertEquals("markdown/core", normalizeModulePath("markdown/core/"))
        assertEquals("ui", normalizeModulePath(" ui "))
    }

    @Test
    fun `selectModuleDirectories returns all listed modules without a module, and one with a module`() {
        val directories = listOf(module("foundation"), module("markdown/core"))
        val modulePaths = listOf("foundation", "markdown/core")

        assertEquals(directories, selectModuleDirectories(jewelRoot, module = null, modulePaths = modulePaths))
        assertEquals(
            listOf(jewelRoot.resolve("markdown/core")),
            selectModuleDirectories(jewelRoot, module = ":markdown:core", modulePaths = modulePaths),
        )
    }

    @Test
    fun `selectModuleDirectories fails for an empty module list`() {
        module("foundation")

        assertFailsWith<IllegalStateException> {
            selectModuleDirectories(jewelRoot, module = null, modulePaths = emptyList())
        }
        assertFailsWith<IllegalStateException> {
            selectModuleDirectories(jewelRoot, module = "foundation", modulePaths = emptyList())
        }
    }

    @Test
    fun `selectModuleDirectories without a module fails for a listed module without a metalava directory`() {
        module("foundation")
        jewelRoot.resolve("ui").mkdirs()

        val error =
            assertFailsWith<IllegalStateException> {
                selectModuleDirectories(jewelRoot, module = null, modulePaths = listOf("foundation", "ui"))
            }

        assertContains(error.message.orEmpty(), "In the list, but without a `metalava` directory: ui")
        assertFalse("not in the list" in error.message.orEmpty(), error.message)
    }

    @Test
    fun `selectModuleDirectories without a module fails for a metalava directory that is not listed`() {
        module("foundation")
        module("markdown/core")

        val error =
            assertFailsWith<IllegalStateException> {
                selectModuleDirectories(jewelRoot, module = null, modulePaths = listOf("foundation"))
            }

        assertContains(error.message.orEmpty(), "With a `metalava` directory, but not in the list: markdown/core")
        assertFalse("without a `metalava` directory" in error.message.orEmpty(), error.message)
    }

    @Test
    fun `selectModuleDirectories with a module fails for a module that is not listed, and names the modules`() {
        module("foundation")
        module("ui")
        module("core")

        val error =
            assertFailsWith<IllegalStateException> {
                selectModuleDirectories(jewelRoot, module = "core", modulePaths = listOf("foundation", "ui"))
            }

        assertContains(error.message.orEmpty(), "'core'")
        assertContains(error.message.orEmpty(), "foundation, ui")
    }

    @Test
    fun `selectModuleDirectories with a module does not check the other modules`() {
        module("foundation")
        module("not-listed")

        assertEquals(
            listOf(jewelRoot.resolve("foundation")),
            selectModuleDirectories(jewelRoot, module = "foundation", modulePaths = listOf("foundation", "ui")),
        )
    }

    @Test
    fun `selectModuleDirectories with a module fails for a module without a metalava directory`() {
        jewelRoot.resolve("ui").mkdirs()

        val error =
            assertFailsWith<IllegalStateException> {
                selectModuleDirectories(jewelRoot, module = "ui", modulePaths = listOf("ui"))
            }

        assertContains(error.message.orEmpty(), "update --module ui")
    }

    @Test
    fun `selectModuleDirectories accepts a new module without a metalava directory when dumps can be missing`() {
        jewelRoot.resolve("ui").mkdirs()

        assertEquals(
            listOf(jewelRoot.resolve("ui")),
            selectModuleDirectories(jewelRoot, module = "ui", allowMissingDumps = true, modulePaths = listOf("ui")),
        )
    }

    @Test
    fun `selectModuleDirectories fails for a new module without a directory, and for one that is not listed`() {
        jewelRoot.resolve("ui").mkdirs()

        assertFailsWith<IllegalStateException> {
            selectModuleDirectories(jewelRoot, module = "core", allowMissingDumps = true, modulePaths = listOf("core"))
        }
        assertFailsWith<IllegalStateException> {
            selectModuleDirectories(jewelRoot, module = "ui", allowMissingDumps = true, modulePaths = listOf("core"))
        }
    }

    @Test
    fun `selectModuleDirectories without a module needs the metalava directory when dumps can be missing`() {
        module("foundation")
        jewelRoot.resolve("ui").mkdirs()

        assertFailsWith<IllegalStateException> {
            selectModuleDirectories(
                jewelRoot,
                module = null,
                allowMissingDumps = true,
                modulePaths = listOf("foundation", "ui"),
            )
        }
    }

    @Test
    fun `the module list has no duplicate and each path is in the form that the module option gives`() {
        assertEquals(METALAVA_MODULE_PATHS.distinct(), METALAVA_MODULE_PATHS)
        assertEquals(METALAVA_MODULE_PATHS.map(::normalizeModulePath), METALAVA_MODULE_PATHS)
    }

    @Test
    fun `libraryTargetsQuery asks for the JVM libraries of each package that are not testonly`() {
        assertEquals(
            """kind(".*jvm_library.* rule", //a:all + //b/c:all) except attr(testonly, 1, //a:all + //b/c:all)""",
            libraryTargetsQuery(listOf("//a", "//b/c")),
        )
    }

    @Test
    fun `parseLibraryTargets maps each package to its target`() {
        val output =
            """
            //platform/jewel/foundation:foundation
            //platform/jewel/int-ui/int-ui-standalone:jewel-intUi-standalone
            """
                .trimIndent()

        assertEquals(
            mapOf(
                "//platform/jewel/foundation" to "//platform/jewel/foundation:foundation",
                "//platform/jewel/int-ui/int-ui-standalone" to
                    "//platform/jewel/int-ui/int-ui-standalone:jewel-intUi-standalone",
            ),
            parseLibraryTargets(
                output,
                listOf("//platform/jewel/foundation", "//platform/jewel/int-ui/int-ui-standalone"),
            ),
        )
    }

    @Test
    fun `parseLibraryTargets fails for a package without a target and for a package with two targets`() {
        assertFailsWith<IllegalStateException> { parseLibraryTargets("", listOf("//platform/jewel/ui")) }
        assertFailsWith<IllegalStateException> {
            parseLibraryTargets("//platform/jewel/ui:ui\n//platform/jewel/ui:other", listOf("//platform/jewel/ui"))
        }
    }

    @Test
    fun `parseClasspaths reads the label without the repository marker and the jar paths`() {
        val output =
            "@@//platform/jewel/ui:ui\texternal/lib/a.jar\tbazel-out/bin/b.abi.jar\n" +
                "@@//platform/jewel/int-ui/int-ui-decorated-window:jewel-intUi-decoratedWindow\t\n"

        assertEquals(
            mapOf(
                "//platform/jewel/ui:ui" to listOf("external/lib/a.jar", "bazel-out/bin/b.abi.jar"),
                "//platform/jewel/int-ui/int-ui-decorated-window:jewel-intUi-decoratedWindow" to emptyList(),
            ),
            parseClasspaths(output),
        )
    }

    @Test
    fun `parseSourceFiles groups the Kotlin and Java files by package and ignores other labels`() {
        val output =
            """
            //platform/jewel/ui:src/main/kotlin/org/jetbrains/jewel/ui/Button.kt
            //platform/jewel/ui:generated/icons/org/jetbrains/jewel/ui/icons/AllIconsKeys.java
            //platform/jewel/ui:src/main/kotlin/org/jetbrains/jewel/ui/Panel.form
            //platform/jewel/foundation:src/main/kotlin/org/jetbrains/jewel/foundation/Stroke.kt
            """
                .trimIndent()

        assertEquals(
            mapOf(
                "//platform/jewel/ui" to
                    listOf(
                        workspaceDir.resolve("platform/jewel/ui/src/main/kotlin/org/jetbrains/jewel/ui/Button.kt"),
                        workspaceDir.resolve(
                            "platform/jewel/ui/generated/icons/org/jetbrains/jewel/ui/icons/AllIconsKeys.java"
                        ),
                    ),
                "//platform/jewel/foundation" to
                    listOf(
                        workspaceDir.resolve(
                            "platform/jewel/foundation/src/main/kotlin/org/jetbrains/jewel/foundation/Stroke.kt"
                        )
                    ),
            ),
            parseSourceFiles(output, workspaceDir),
        )
    }

    @Test
    fun `findSourceRoots removes the package directories from the directory of each file`() {
        val sources =
            listOf(
                file("ui/src/main/kotlin/org/jetbrains/jewel/ui/Button.kt", "package org.jetbrains.jewel.ui\n"),
                file(
                    "ui/src/main/kotlin/org/jetbrains/jewel/ui/theme/Theme.kt",
                    "@file:Suppress(\"unused\")\n\n// A comment.\npackage org.jetbrains.jewel.ui.theme\n",
                ),
                file(
                    "ui/generated/icons/org/jetbrains/jewel/ui/icons/Keys.java",
                    "package org.jetbrains.jewel.ui.icons;\n",
                ),
            )

        assertEquals(
            listOf(workspaceDir.resolve("ui/generated/icons"), workspaceDir.resolve("ui/src/main/kotlin")),
            findSourceRoots(sources).map { it.absoluteFile },
        )
    }

    @Test
    fun `findSourceRoots uses the directory of a file without a package declaration`() {
        val source = file("ui/src/main/kotlin/TopLevel.kt", "fun topLevel() = Unit\n")

        assertEquals(listOf(source.parentFile), findSourceRoots(listOf(source)))
    }

    @Test
    fun `findSourceRoots fails for a file whose directory does not match its package`() {
        val source = file("ui/src/main/kotlin/org/jetbrains/Other.kt", "package com.example\n")

        assertFailsWith<IllegalStateException> { findSourceRoots(listOf(source)) }
    }

    @Test
    fun `resolveMetalavaModules builds the targets before it reads the classpath, and resolves the jar paths`() {
        val directory = module("foundation")
        val source =
            file(
                "platform/jewel/foundation/src/main/kotlin/org/jetbrains/jewel/foundation/Stroke.kt",
                "package org.jetbrains.jewel.foundation\n",
            )
        val target = "//platform/jewel/foundation:foundation"
        val calls = mutableListOf<List<String>>()
        val bazel = BazelCommand { args ->
            calls += args.toList()
            when (args.first()) {
                "query" ->
                    if (args[1].startsWith("labels(")) {
                        "//platform/jewel/foundation:src/main/kotlin/org/jetbrains/jewel/foundation/Stroke.kt\n"
                    } else {
                        "$target\n"
                    }
                "build" -> ""
                "info" -> "execution_root: /base/execroot/_main\noutput_base: /base\n"
                "cquery" -> "@@$target\texternal/lib/a.jar\tbazel-out/bin/b.abi.jar\n"
                else -> error("Unexpected Bazel command: ${args.toList()}")
            }
        }

        val modules = resolveMetalavaModules(listOf(directory), workspaceDir, bazel)

        val module = modules.single()
        assertEquals("foundation", module.name)
        assertEquals(directory, module.directory)
        assertEquals(listOf(source.parentFile.parentFile.parentFile.parentFile.parentFile), module.sourceRoots)
        assertEquals(
            listOf(File("/base/external/lib/a.jar"), File("/base/execroot/_main/bazel-out/bin/b.abi.jar")),
            module.classpath,
        )
        assertEquals(listOf("query", "build", "info", "cquery", "query"), calls.map { it.first() })
        val (libraryQuery, build, _, classpathQuery, sourceQuery) = calls
        assertEquals(listOf("query", libraryTargetsQuery(listOf("//platform/jewel/foundation"))), libraryQuery)
        assertEquals(listOf("build", "--remote_download_outputs=all", target), build)
        assertEquals(listOf("cquery", target, "--output=starlark"), classpathQuery.take(3))
        assertTrue(classpathQuery[3].startsWith("--starlark:expr="), classpathQuery[3])
        assertEquals(listOf("query", "labels(srcs, $target)"), sourceQuery)
    }
}
