// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:JvmName("ReferenceResolveTestSupport")

package org.jetbrains.kotlin.idea.resolve

import com.intellij.jarRepository.JarRepositoryManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.PathManager
import com.intellij.openapi.application.readAction
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.ex.FileEditorManagerEx
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.OrderRootType
import com.intellij.openapi.roots.libraries.LibraryUtil
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiReference
import com.intellij.psi.impl.source.resolve.reference.impl.PsiDelegateReference
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.fixtures.CodeInsightTestFixture
import com.intellij.testFramework.utils.vfs.getPsiFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.TestOnly
import org.jetbrains.idea.maven.utils.library.RepositoryLibraryProperties
import org.jetbrains.kotlin.asJava.elements.KtLightElement
import org.jetbrains.kotlin.idea.base.test.InTextDirectivesUtils
import org.jetbrains.kotlin.idea.base.util.KOTLIN_FILE_EXTENSIONS
import org.jetbrains.kotlin.idea.test.AstAccessControl
import org.jetbrains.kotlin.idea.test.AstAccessControl.ALLOW_AST_ACCESS_DIRECTIVE
import org.jetbrains.kotlin.idea.test.ConfigLibraryUtil
import org.jetbrains.kotlin.idea.test.IDEA_TEST_DATA_DIR
import org.jetbrains.kotlin.idea.test.MockLibraryFacility
import org.jetbrains.kotlin.idea.test.addRoot
import org.jetbrains.kotlin.idea.test.withCustomCompilerOptions
import org.jetbrains.kotlin.psi.KtDeclaration
import org.jetbrains.kotlin.psi.KtFile
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.fail
import java.io.File
import java.nio.file.Path
import kotlin.io.path.absolutePathString
import kotlin.time.Duration.Companion.minutes

/**
 * The library kind of [doReferenceResolveWithLibTest].
 */
@TestOnly
enum class ReferenceResolveLibraryKind {
    /** The library has the classes and the sources of the `lib` directory. */
    WITH_SOURCES,

    /**
     * The library has only the classes of the `lib` directory.
     * The `// CLS_REF:` directives come before the `// REF:` directives, see [getCompiledLibExpectedReferences].
     */
    COMPILED,

    /**
     * The library has the classes and the sources of the `lib` directory.
     * A second library has the classes and the sources of the `src` directory, and the main file opens from this library.
     */
    CROSS,
}

private const val USE_SITE_LIBRARY_NAME = "useSiteLibrary"

/**
 * Runs the reference resolve test of [testDirectory] with a mock library of [kind].
 * The main file is `src/<directory name>.kt`. The library compiles the `lib` directory.
 * With [withCompilerPlugins], the library compiles with the kotlinx serialization compiler plugin and its core library.
 * The resolve of a reference must not load the AST of a Kotlin file other than the main file, unless the file has the `ALLOW_AST_ACCESS` directive.
 */
@TestOnly
fun doReferenceResolveWithLibTest(
    fixture: CodeInsightTestFixture,
    testDirectory: File,
    kind: ReferenceResolveLibraryKind,
    withCompilerPlugins: Boolean = false,
) {
    val module = fixture.module
    val libCompilationClasspath = if (withCompilerPlugins) runOnEdt { fixture.project.resolveAdditionalLibClasspath() } else emptyList()
    val libCompilationOptions = if (withCompilerPlugins) additionalLibCompilationOptions else emptyList()

    val mockLibraryFacility = MockLibraryFacility(
        testDirectory.resolve("lib"),
        attachSources = kind != ReferenceResolveLibraryKind.COMPILED,
        classpath = libCompilationClasspath,
        options = libCompilationOptions,
    )
    runOnEdt { mockLibraryFacility.setUp(module) }
    try {
        val useSiteSourcesDir = if (kind == ReferenceResolveLibraryKind.CROSS) createUseSiteSources(testDirectory.resolve("src")) else null
        val useSiteMockLibraryFacility = useSiteSourcesDir?.let {
            MockLibraryFacility(
                it,
                classpath = listOf(mockLibraryFacility.target) + libCompilationClasspath,
                libraryName = USE_SITE_LIBRARY_NAME,
            )
        }
        try {
            useSiteMockLibraryFacility?.let { runOnEdt { it.setUp(module) } }

            val mainFile = testDirectory.resolve("src/${testDirectory.name}.kt")
            val tester = KotlinReferenceResolveTester(
                fixture,
                expectedReferences = if (kind == ReferenceResolveLibraryKind.COMPILED) ::getCompiledLibExpectedReferences else ::getK2ExpectedReferences,
                wrapReference = { reference -> wrapReferenceWithAstAccessControl(fixture, reference) },
            )
            tester.doTest(mainFile) {
                configureReferenceResolveTest(fixture, mainFile)
                if (useSiteMockLibraryFacility != null) {
                    openInUseSiteLibrary(fixture, mainFile.name)
                }
            }
        }
        finally {
            try {
                useSiteMockLibraryFacility?.let { runOnEdt { it.tearDown(module) } }
            }
            finally {
                useSiteSourcesDir?.let { FileUtil.delete(it) }
            }
        }
    }
    finally {
        runOnEdt { mockLibraryFacility.tearDown(module) }
    }
}

/**
 * Returns the `// CLS_REF:` renderings of the caret [index] for a compiled library,
 * or [getK2ExpectedReferences] when the file has no `CLS_REF` directive.
 */
@TestOnly
fun getCompiledLibExpectedReferences(text: String, index: Int): List<String> {
    return getExpectedReferences(text, index, "CLS_REF").ifEmpty { getK2ExpectedReferences(text, index) }
}

/**
 * Copies [sourcesDir] to a new temporary directory without the `<caret>` markers in the Kotlin files.
 */
private fun createUseSiteSources(sourcesDir: File): File {
    val patchedSourcesDir = FileUtil.createTempDirectory("src", "")
    FileUtil.copyDir(sourcesDir, patchedSourcesDir)
    patchedSourcesDir.walk().filter { it.isFile && it.extension in KOTLIN_FILE_EXTENSIONS }.forEach { file ->
        file.writeText(file.readText().replace("<caret>", ""))
    }
    // The library roots are URLs, so the VFS must know the new directory and its files
    VfsUtil.markDirtyAndRefresh(false, true, true, patchedSourcesDir)
    return patchedSourcesDir
}

/**
 * Opens the file [fileName] of the use-site library in the editor of [fixture], with the carets of the current editor.
 */
private suspend fun openInUseSiteLibrary(fixture: CodeInsightTestFixture, fileName: String) {
    withContext(Dispatchers.EDT) {
        // Read carets from the file opened as a source
        val caretsAndSelections = fixture.editor.caretModel.caretsAndSelections

        // Then open the same file, but inside an attached library to test cross-library navigation
        val useSiteLibrary = LibraryUtil.findLibrary(fixture.module, USE_SITE_LIBRARY_NAME)!!
        val virtualFile = useSiteLibrary.getFiles(OrderRootType.SOURCES).firstNotNullOf { it.findChild(fileName) }
        fixture.openFileInEditor(virtualFile)

        // Apply the carets we got above
        fixture.editor.caretModel.caretsAndSelections = caretsAndSelections
    }
}

private fun wrapReferenceWithAstAccessControl(fixture: CodeInsightTestFixture, reference: PsiReference): PsiReference {
    if (InTextDirectivesUtils.isDirectiveDefined(fixture.file.text, ALLOW_AST_ACCESS_DIRECTIVE)) {
        return reference
    }

    return object : PsiDelegateReference(reference) {
        override fun resolve(): PsiElement? {
            return AstAccessControl.execute(false, fixture.testRootDisposable, fixture) {
                reference.resolve() ?: error("Reference can't be resolved")
            }
        }

        override fun toString(): String {
            return reference.toString()
        }
    }
}

private val DIRECTORY_WITH_KOTLIN_CODE: File = IDEA_TEST_DATA_DIR.resolve("resolve/referenceInJava/dependency")

/**
 * Configures the Kotlin files of `resolve/referenceInJava/dependency` and the Java [mainFile] on [fixture].
 */
@TestOnly
fun configureReferenceResolveInJavaTest(fixture: CodeInsightTestFixture, mainFile: File) {
    assert(mainFile.name.endsWith(".java")) { mainFile.name }
    DIRECTORY_WITH_KOTLIN_CODE.listFiles()?.forEach {
        fixture.configureByText(it.name, FileUtil.loadFile(it, true))
    }

    fixture.configureByFile(mainFile.toRelativeString(File(fixture.testDataPath)))
}

/**
 * Creates the mock library with the compiled Kotlin files of `resolve/referenceInJava/dependency`.
 */
@TestOnly
fun compiledKotlinForJavaMockLibraryFacility(): MockLibraryFacility = MockLibraryFacility(DIRECTORY_WITH_KOTLIN_CODE)

/**
 * Returns the `// CLS_REF:` renderings of the caret [index].
 */
@TestOnly
fun getClsExpectedReferences(text: String, index: Int): List<String> = getExpectedReferences(text, index, "CLS_REF")

/**
 * Checks [checkIsReferenceTo], and checks that [element] navigates to a Kotlin declaration of the compiled library, not to a light element.
 */
@TestOnly
fun checkResolvedToCompiledKotlin(resolveData: ExpectedResolveData, reference: PsiReference, element: PsiElement) {
    checkIsReferenceTo(resolveData, reference, element)

    val navigationElement = element.navigationElement
    assertFalse(
        navigationElement is KtLightElement<*, *>,
        "Reference should not navigate to a light element\nWas: ${navigationElement::class.java.simpleName}",
    )
    assertTrue(
        navigationElement is KtDeclaration || navigationElement is KtFile && navigationElement.isCompiled,
        "Reference should navigate to a kotlin declaration\nWas: ${navigationElement::class.java.simpleName}",
    )
}

/**
 * A compiler plugin for [doReferenceResolveWithCompilerPluginInSourceTest].
 * [name] is the value of the `// COMPILER_PLUGIN_PRESET:` directive. The class [registrarClassName] gives the jar of the plugin.
 * The module gets the library of [libraryCoordinates] from Maven.
 */
@TestOnly
data class CompilerPluginConfiguration(
    val name: String,
    private val registrarClassName: String,
    val libraryCoordinates: String,
) {
    val jarPath: Path
        get() {
            val registrarClass = Class.forName(registrarClassName)
            return PathManager.getJarForClass(registrarClass) ?: error("Jar file for $registrarClass not found")
        }
}

/**
 * The kotlinx serialization compiler plugin of [doReferenceResolveWithCompilerPluginInSourceTest].
 */
@TestOnly
val SERIALIZATION_COMPILER_PLUGIN: CompilerPluginConfiguration = CompilerPluginConfiguration(
    name = "SERIALIZATION",
    registrarClassName = "org.jetbrains.kotlinx.serialization.compiler.extensions.SerializationComponentRegistrar",
    libraryCoordinates = KOTLINX_SERIALIZATION_CORE_JVM_MAVEN_COORDINATES,
)

private const val COMPILER_PLUGIN_PRESET_DIRECTIVE = "// COMPILER_PLUGIN_PRESET:"

/**
 * Runs the reference resolve test of [testDirectory] for the declarations that a source compiler plugin generates.
 * The main file is `<directory name>.kt`. Its `// COMPILER_PLUGIN_PRESET: <plugin>` directive selects one of [compilerPlugins].
 * The test adds the library of the plugin to the module and the plugin to the compiler arguments.
 */
@TestOnly
fun doReferenceResolveWithCompilerPluginInSourceTest(
    fixture: CodeInsightTestFixture,
    testDirectory: File,
    compilerPlugins: List<CompilerPluginConfiguration>,
) {
    val mainFile = testDirectory.resolve("${testDirectory.name}.kt")
    val fileText = mainFile.readText()
    val compilerPlugin = parseCompilerPlugin(fileText, compilerPlugins)
    val project = fixture.project
    val module = fixture.module
    var libraryConfigured = false

    try {
        runOnEdt {
            val libraryJar = project.loadSingleJarFromMaven(compilerPlugin.libraryCoordinates)
            ConfigLibraryUtil.addLibrary(module, compilerPlugin.libraryCoordinates) {
                addRoot(libraryJar, OrderRootType.CLASSES)
            }
        }
        libraryConfigured = true

        val pluginArgument = "-Xplugin=${compilerPlugin.jarPath.absolutePathString()}"
        withCustomCompilerOptions("$fileText\n// COMPILER_ARGUMENTS: $pluginArgument", project, module) {
            KotlinReferenceResolveTester(fixture).doTest(mainFile)
        }
    }
    finally {
        if (libraryConfigured) {
            runOnEdt { check(ConfigLibraryUtil.removeLibrary(module, compilerPlugin.libraryCoordinates)) }
        }
    }
}

private fun parseCompilerPlugin(fileText: String, compilerPlugins: List<CompilerPluginConfiguration>): CompilerPluginConfiguration {
    val pluginNames = InTextDirectivesUtils.findLinesWithPrefixesRemoved(fileText, COMPILER_PLUGIN_PRESET_DIRECTIVE)
    val pluginName = pluginNames.singleOrNull()
        ?: error("Specify exactly one $COMPILER_PLUGIN_PRESET_DIRECTIVE directive")
    return compilerPlugins.singleOrNull { it.name == pluginName }
        ?: error("Unknown compiler plugin: $pluginName. Available values: ${compilerPlugins.joinToString { it.name }}")
}

private const val REF_CARET_MARKER = "<ref-caret>"

/**
 * Creates the mock library with the sources of `resolve/referenceInLib/inLibrarySource`
 * for [doReferenceResolveInLibrarySourcesTest].
 */
@TestOnly
fun inLibrarySourcesMockLibraryFacility(): MockLibraryFacility = MockLibraryFacility(
    source = IDEA_TEST_DATA_DIR.resolve("resolve/referenceInLib/inLibrarySource"),
)

/**
 * Runs the test of [mainFile]: navigates to the declaration at the caret, which is in a library source file.
 * Then it checks the reference at the `<ref-caret>` of the `// CONTEXT:` directive in that file against the `// REF:` directive.
 */
@TestOnly
suspend fun doReferenceResolveInLibrarySourcesTest(fixture: CodeInsightTestFixture, mainFile: File) {
    fixture.configureByFile(mainFile.toRelativeString(File(fixture.testDataPath)))

    val fileText = readAction { fixture.file.text }
    val expectedReferences = getExpectedReferences(fileText, 0, "REF")
    val expectedResolveData = readResolveData(fileText, expectedReferences)

    val currentFile = withContext(Dispatchers.EDT) {
        fixture.performEditorAction("GotoDeclaration")
        val fileEditorManager = FileEditorManager.getInstance(fixture.project) as FileEditorManagerEx
        val currentEditor = fileEditorManager.selectedTextEditor ?: fail("No text editor is selected")
        currentEditor.virtualFile!!
    }

    readAction {
        val testedElementFile = currentFile.getPsiFile(fixture.project)
        assertNotEquals(fixture.file, testedElementFile, "There were no navigation from initial file to library made")

        val lineContext = InTextDirectivesUtils.findStringWithPrefixes(fileText, "CONTEXT:")
            ?: fail("'CONTEXT: ' directive is expected to set up position in library file: ${testedElementFile.name}")

        val inContextOffset = lineContext.indexOf(REF_CARET_MARKER)
        check(inContextOffset != -1) { "No '$REF_CARET_MARKER' marker found in 'CONTEXT: $lineContext'" }

        val contextStr = lineContext.replace(REF_CARET_MARKER, "")
        val offsetInFile = testedElementFile.text!!.indexOf(contextStr)
        check(offsetInFile != -1) { "Context '$contextStr' wasn't found in file ${testedElementFile.name}" }

        val offset = offsetInFile + inContextOffset

        val reference = testedElementFile.findReferenceAt(offset)!!

        checkReferenceResolve(expectedResolveData, offset, reference)
    }
}

const val KOTLINX_SERIALIZATION_CORE_JVM_MAVEN_COORDINATES: String = "org.jetbrains.kotlinx:kotlinx-serialization-core-jvm:1.5.0"

private fun Project.resolveAdditionalLibClasspath(): List<File> {
    val dependencyCoordinates = listOf(
        KOTLINX_SERIALIZATION_CORE_JVM_MAVEN_COORDINATES
    )

    return dependencyCoordinates.map(::loadSingleJarFromMaven)
}

/**
 * This variable dynamically resolves the location of the `SerializationComponentRegistrar` class
 * to determine the associated plugin's jar path.
 *
 * It is used to avoid direct dependency on the [org.jetbrains.kotlin.idea.fir.extensions.KotlinK2BundledCompilerPlugins].
 */
private val KOTLINX_SERIALIZATION_COMPILER_PLUGIN_PATH: Path
    get() {
        // Hack to avoid using KotlinK2BundledCompilerPlugins explicitly
        val registrarClass = Class.forName("org.jetbrains.kotlinx.serialization.compiler.extensions.SerializationComponentRegistrar")

        return PathManager.getJarForClass(registrarClass) ?: error("Jar file for $registrarClass not found")
    }

private val additionalLibCompilationOptions: List<String>
    get() {
        /*
        We're using KotlinK2BundledCompilerPlugins to get the bundled jar of the plugin
        and not some random (possibly incompatible) Maven version.
        The plugin jar should contain both K1 and K2 plugin implementations.
        */
        val compilerPlugins = listOf(
            KOTLINX_SERIALIZATION_COMPILER_PLUGIN_PATH
        )

        return compilerPlugins.map { "-Xplugin=${it.absolutePathString()}" }
    }

fun Project.loadSingleJarFromMaven(mavenCoordinates: String): File {
    val jarDescriptor = RepositoryLibraryProperties(mavenCoordinates, /* includeTransitiveDependencies = */ false)

    val dependencyRoots = JarRepositoryManager.loadDependenciesModal(
        this,
        jarDescriptor,
        /* loadSources = */ false,
        /* loadJavadoc = */ false,
        /* copyTo = */ null,
        /* repositories = */ emptyList()
    )

    val singleRoot = dependencyRoots.singleOrNull()
        ?: error("Maven library without transitive dependencies should only a single root: $dependencyRoots")

    val pathToJar = singleRoot.file.path.removeSuffix("!/")

    return File(pathToJar).also { require(it.exists()) }
}

/**
 * Runs [action] on the EDT and waits for the result. The library changes of a test need the EDT, as in JUnit 3.
 */
private fun <T> runOnEdt(action: () -> T): T = timeoutRunBlocking(timeout = 2.minutes) {
    withContext(Dispatchers.EDT) { action() }
}
