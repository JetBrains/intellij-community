// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.test.projectStructureTest

import com.google.gson.JsonObject
import com.intellij.openapi.module.Module
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.OrderRootType
import com.intellij.openapi.roots.libraries.Library
import com.intellij.openapi.vfs.JarFileSystem
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.PsiTestUtil
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.junit5.fixture.testFixture
import com.intellij.testFramework.runInEdtAndWait
import com.intellij.testFramework.utils.io.createDirectory
import com.intellij.util.io.jarFile
import com.intellij.util.io.write
import org.jetbrains.annotations.TestOnly
import org.jetbrains.kotlin.idea.base.test.IgnoreTests
import org.jetbrains.kotlin.idea.test.ConfigLibraryUtil
import org.jetbrains.kotlin.idea.test.KotlinCompilerStandalone
import org.jetbrains.kotlin.idea.test.KotlinMultiModuleTestFixture
import org.jetbrains.kotlin.idea.test.addDependency
import org.jetbrains.kotlin.idea.test.addModuleDependency
import org.jetbrains.kotlin.idea.test.createMultiplatformFacetM3
import org.jetbrains.kotlin.idea.test.kotlinMultiModuleTestFixture
import org.jetbrains.kotlin.idea.test.util.slashedPath
import org.jetbrains.kotlin.platform.TargetPlatform
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.tooling.core.closure
import org.jetbrains.kotlin.tooling.core.withClosure
import java.io.File
import java.nio.file.Path
import java.nio.file.Paths
import kotlin.io.path.Path
import kotlin.io.path.exists
import kotlin.io.path.isDirectory

/**
 * The fixture of a multi-module test which builds the project structure from a test data file `structure.json`.
 * It replaces [AbstractProjectStructureTest].
 *
 * [doTest] builds the project structure of a test directory and then runs the check of the test.
 * Library and module sources are discovered automatically. If a test data directory with the same name as a library root or module exists,
 * it will be used as a source directory for the library root/module.
 *
 * Each source module file may contain an optional `<caret>`. Its position will be memorized by the fixture (see [getCaretPosition]), and it
 * will be removed from the file for test execution.
 *
 * The fixture is a [KotlinMultiModuleTestFixture], so the tests of a class share one project. After each test, the fixture disposes the
 * modules and removes the project libraries of the test. [module] is the main module of the multi-module fixture. It is not part of the
 * project structure.
 *
 * A member runs on the test thread. The check of [doTest] runs there too, so a PSI read of the check needs a read action.
 *
 * Create it with [projectStructureTestFixture].
 */
@TestOnly
class ProjectStructureTestFixture<S : TestProjectStructure> internal constructor(
    val multiModuleFixture: KotlinMultiModuleTestFixture,
    private val testProjectStructureParser: TestProjectStructureParser<S>,
) {
    private val caretProvider = TestDataCaretProvider()

    private lateinit var _testProjectStructure: S

    val project: Project get() = multiModuleFixture.project

    /**
     * The main module of [multiModuleFixture]. It is not a module of [testProjectStructure].
     */
    val module: Module get() = multiModuleFixture.module

    val testProjectStructure: S get() = _testProjectStructure

    lateinit var projectLibrariesByName: ProjectLibrariesByName
        private set

    lateinit var modulesByName: ModulesByName
        private set

    lateinit var moduleContentRoots: ModuleContentRoots
        private set

    /**
     * Builds the project structure of the test data directory [testDirectory] and runs [test] with it.
     * When `structure.json` marks the test as disabled, the test passes only when [test] fails.
     */
    fun doTest(testDirectory: String, test: (testDirectory: String) -> Unit) {
        val jsonFile = Paths.get(testDirectory).resolve("structure.json")
        val json = TestProjectStructureReader.readJsonFile(jsonFile)
        val isDisabled = json.getAsJsonPrimitive(TestProjectStructureFields.IS_DISABLED_FIELD)?.asBoolean == true

        IgnoreTests.runTestIfEnabled(isEnabled = !isDisabled, jsonFile) {
            initializeProjectStructure(testDirectory, json)
            test(testDirectory)
        }
    }

    private fun initializeProjectStructure(testDirectory: String, json: JsonObject) {
        val testStructure = TestProjectStructureReader.parseTestStructure(json, testProjectStructureParser)

        val libraryRootsByLabel = testStructure.libraries
            .flatMapTo(mutableSetOf()) { it.roots }
            .associate { it to createLibraryRoot(it, testDirectory) }

        val projectLibrariesByName = testStructure.libraries.associate { libraryData ->
            libraryData.name to addProjectLibrary(libraryData.name) {
                libraryData.roots.forEach { rootLabel ->
                    val libraryRoot = libraryRootsByLabel.getValue(rootLabel)
                    addRoot(libraryRoot.classRoot, OrderRootType.CLASSES)
                    libraryRoot.sourceRoot?.let { addRoot(it, OrderRootType.SOURCES) }
                }
                commit()
            }
        }

        val modulesByName = mutableMapOf<String, Module>()
        val moduleContentRoots = mutableMapOf<Module, List<VirtualFile>>()

        testStructure.modules.forEach { testModule ->
            val contentRootVirtualFiles = mutableListOf<VirtualFile>()
            val module = createModuleWithSources(testModule, testDirectory, contentRootVirtualFiles)

            modulesByName[testModule.name] = module
            moduleContentRoots[module] = contentRootVirtualFiles
        }

        val duplicateNames = projectLibrariesByName.keys.intersect(modulesByName.keys)
        if (duplicateNames.isNotEmpty()) {
            error("Test project libraries and modules may not share names. Duplicate names: ${duplicateNames.joinToString()}.")
        }

        val refinementMap: Map<String, List<String>> = testStructure.modules.associate { testModule ->
            testModule.name to testModule.dependencies.filter { it.kind == DependencyKind.REFINEMENT }.map { it.name }
        }

        testStructure.modules.forEach { moduleData ->
            val module = modulesByName.getValue(moduleData.name)
            val dependenciesByKind = moduleData.dependencies.groupBy { it.kind }

            dependenciesByKind[DependencyKind.REGULAR].orEmpty().let { regularDependencies ->
                addRegularDependencies(module, regularDependencies, modulesByName, projectLibrariesByName)
            }
            val directFriendDependencies = dependenciesByKind[DependencyKind.FRIEND].orEmpty().map(Dependency::name)
            setUpSpecialDependenciesAndPlatform(module, moduleData.targetPlatform, modulesByName, refinementMap, directFriendDependencies)
        }

        _testProjectStructure = testStructure
        this.projectLibrariesByName = projectLibrariesByName
        this.modulesByName = modulesByName
        this.moduleContentRoots = moduleContentRoots
    }

    private fun addProjectLibrary(name: String, init: Library.ModifiableModel.() -> Unit): Library {
        lateinit var library: Library
        // `ConfigLibraryUtil.addProjectLibrary` runs a plain write action.
        runInEdtAndWait {
            library = ConfigLibraryUtil.addProjectLibrary(project, name, init)
        }
        return library
    }

    private class LibraryRoot(val classRoot: VirtualFile, val sourceRoot: VirtualFile?)

    private fun createLibraryRoot(rootLabel: String, testDirectory: String): LibraryRoot {
        // If the root label is also a directory in the test case's test data, we should compile the JAR from those sources.
        val librarySources = Path(testDirectory, rootLabel).toFile()

        val jarFile = if (librarySources.isDirectory) {
            KotlinCompilerStandalone(
                listOf(librarySources),
                target = File(multiModuleFixture.createTempVirtualDir().toNioPath().toFile(), "$rootLabel.jar"),
            ).compile()
        } else {
            jarFile { }.generateInTempDir().toFile()
        }

        // We need to convert the JAR virtual file into a JAR file system root virtual file. Generally, in IntelliJ, the root of a library
        // is not the JAR *file* (`file:///.../abc.jar`) but rather the JAR *file system root* (`jar:///.../abc.jar!/`).
        val jarRoot = JarFileSystem.getInstance().getJarRootForLocalFile(getVirtualFile(jarFile))!!

        return LibraryRoot(jarRoot, librarySources.takeIf { it.isDirectory }?.let { getVirtualFile(it) })
    }

    private fun createModuleWithSources(
        testModule: TestProjectModule,
        testDirectory: String,
        contentRootVirtualFiles: MutableList<VirtualFile>,
    ): Module {
        val tmpPath = multiModuleFixture.createTempVirtualDir().toNioPath()
        val module: Module = multiModuleFixture.createModule(tmpPath.resolve(testModule.name))
        val rootPath = tmpPath.createDirectory(testModule.name)

        copyModuleContent(testModule, testDirectory, rootPath)

        val root = getVirtualFile(rootPath.toFile())
        root.refresh(false, true)

        val contentRoots =
            testModule.contentRoots
                ?: listOf(TestContentRoot(null, TestContentRootKind.PRODUCTION))

        contentRoots.forEach { testContentRoot ->
            val contentRootPath = testContentRoot.path?.let { rootPath.resolve(it) } ?: rootPath

            // Create an empty directory to allow tests to easily specify content roots without associated test data files.
            if (!contentRootPath.exists()) {
                contentRootPath.createDirectory()
            }

            require(contentRootPath.isDirectory()) {
                "Expected the content root directory `$contentRootPath` to be a directory."
            }

            val contentRoot = getVirtualFile(contentRootPath.toFile())
            when (testContentRoot.kind) {
                TestContentRootKind.PRODUCTION -> PsiTestUtil.addSourceRoot(module, contentRoot)
                TestContentRootKind.TESTS -> PsiTestUtil.addSourceRoot(module, contentRoot, true)
                TestContentRootKind.RESOURCES -> PsiTestUtil.addResourceContentToRoots(module, contentRoot, false)
                TestContentRootKind.TEST_RESOURCES -> PsiTestUtil.addResourceContentToRoots(module, contentRoot, true)
            }

            contentRootVirtualFiles.add(contentRoot)
        }

        return module
    }

    /**
     * If the [testModule] is also a directory in the test case's test data, we should include these sources.
     */
    private fun copyModuleContent(testModule: TestProjectModule, testDirectory: String, destinationSrcDir: Path) {
        val moduleRootPath = Path(testDirectory, testModule.name)
        val moduleRoot = moduleRootPath.toFile()
        if (moduleRoot.isDirectory) {
            moduleRoot.walk().forEach { file ->
                if (file.isDirectory) return@forEach

                val relativePath = moduleRootPath.relativize(file.toPath())
                val destinationPath = destinationSrcDir.resolve(relativePath)

                val processedFileText = caretProvider.processFile(file, destinationPath)
                destinationPath.write(processedFileText)
            }
        }
    }

    private fun addRegularDependencies(
        module: Module,
        dependencies: List<Dependency>,
        modulesByName: Map<String, Module>,
        librariesByName: Map<String, Library>,
    ) {
        dependencies.forEach { dependency ->
            check(dependency.kind == DependencyKind.REGULAR)
            val scope = when (dependency.scope) {
                DependencyScope.COMPILE -> com.intellij.openapi.roots.DependencyScope.COMPILE
                DependencyScope.RUNTIME -> com.intellij.openapi.roots.DependencyScope.RUNTIME
                DependencyScope.TEST -> com.intellij.openapi.roots.DependencyScope.TEST
                DependencyScope.PROVIDED -> com.intellij.openapi.roots.DependencyScope.PROVIDED
            }
            librariesByName[dependency.name]
                ?.let { library -> module.addDependency(library, exported = dependency.isExported, dependencyScope = scope) }
                ?: module.addModuleDependency(
                    modulesByName.getValue(dependency.name),
                    exported = dependency.isExported,
                    dependencyScope = scope,
                    productionOnTest = dependency.productionOnTest,
                )
        }
    }

    /**
     * Setting refinement and friend dependencies includes two parts:
     * - creating normal module dependencies (IJ workspace model);
     * - writing information in the Kotlin Facet Settings.
     *
     * Friend dependencies allow everything the regular dependencies allow + internal declarations become visible.
     * Refinement dependencies allow everything the regular dependencies allow + internals + expect-actual matching.
     */
    private fun setUpSpecialDependenciesAndPlatform(
        module: Module,
        platform: TargetPlatform,
        modulesByName: Map<String, Module>,
        refinementMap: Map<String, List<String>>,
        directFriendDependencies: List<String>,
    ) {
        val refinementDependencyClosure = module.name.closure(refinementMap::getValue)

        refinementDependencyClosure.forEach { refinementDependencyModuleName ->
            module.addModuleDependency(modulesByName.getValue(refinementDependencyModuleName))
        }

        // KGP provides friend modules as a flat list: a production source set + its dependsOn closure.
        // E.g., friends of a jvmTest source set will be jvmMain and commonMain.
        // To not write them all explicitly in test data, we calculate them here from direct friend modules.
        val friendModulesClosure = directFriendDependencies.flatMap { moduleName ->
            moduleName.withClosure(refinementMap::getValue)
        }.toSet()

        friendModulesClosure.forEach { friendModuleName ->
            module.addModuleDependency(modulesByName.getValue(friendModuleName))
        }

        // `createMultiplatformFacetM3` runs a plain write action.
        runInEdtAndWait {
            module.createMultiplatformFacetM3(
                platformKind = platform,
                useProjectSettings = true,
                dependsOnModuleNames = refinementDependencyClosure.toList(),
                pureKotlinSourceFolders = emptyList(),
                additionalVisibleModuleNames = friendModulesClosure,
            )
        }
    }

    fun getCaretPosition(ktFile: KtFile): Int = getCaretPositionOrNull(ktFile) ?: error("Expected `<caret>` in file: $ktFile")

    fun getCaretPositionOrNull(ktFile: KtFile): Int? = caretProvider.getCaretPosition(ktFile.virtualFile)

    fun TestProjectModule.toModule(): Module = modulesByName.getValue(name)

    /**
     * Returns all content root virtual files in the [TestProjectModule] of the given [kinds] while preserving their original order.
     */
    fun TestProjectModule.contentRootVirtualFilesByKind(vararg kinds: TestContentRootKind): List<VirtualFile> {
        val module = toModule()
        val contentRoots = contentRoots ?: return emptyList()
        return contentRoots
            .zip(moduleContentRoots.getValue(module))
            .mapNotNull { (testContentRoot, contentRootFile) ->
                if (testContentRoot.kind in kinds) contentRootFile else null
            }
    }

    fun List<TestProjectModule>.filterByContentRootKind(kind: TestContentRootKind): List<TestProjectModule> =
        filter { it.contentRoots?.any { root -> root.kind == kind } == true }

    fun TestProjectLibrary.toLibrary(): Library = projectLibrariesByName.getValue(name)

    private fun getVirtualFile(file: File): VirtualFile =
        checkNotNull(LocalFileSystem.getInstance().refreshAndFindFileByIoFile(file)) { file.path }
}

/**
 * Creates a [ProjectStructureTestFixture] for one test on the project of [projectFixture]. Declare it as an instance field.
 * Declare [projectFixture] with [org.jetbrains.kotlin.idea.test.kotlinMultiModuleTestProjectFixture] in a companion object.
 * [testDataDirectory] is the test data directory of the test class. [parser] reads the project structure of a test from `structure.json`.
 */
@TestOnly
fun <S : TestProjectStructure> projectStructureTestFixture(
    projectFixture: TestFixture<Project>,
    testDataDirectory: File,
    parser: TestProjectStructureParser<S>,
): TestFixture<ProjectStructureTestFixture<S>> {
    val multiModuleFixture = kotlinMultiModuleTestFixture(projectFixture, testDataDirectory.slashedPath)
    return testFixture("projectStructureTestFixture") {
        initialized(ProjectStructureTestFixture(multiModuleFixture.init(), parser)) {}
    }
}

private const val CARET_MARKER = "<caret>"

private class TestDataCaretProvider {
    private val caretPositionByFilePath = mutableMapOf<String, Int>()

    /**
     * Extracts a caret position from [file] and returns the file text without the `<caret>` marker.
     */
    fun processFile(file: File, destinationPath: Path): String {
        val fileText = file.readText()

        val caretPosition = fileText.indexOf(CARET_MARKER)
        if (caretPosition < 0) return fileText

        caretPositionByFilePath[destinationPath.toString()] = caretPosition

        return fileText.removeRange(caretPosition..<caretPosition + CARET_MARKER.length).also { processedText ->
            if (processedText.contains(CARET_MARKER)) {
                error("The following file contains more than one `$CARET_MARKER`: $file")
            }
        }
    }

    fun getCaretPosition(virtualFile: VirtualFile): Int? {
        // The fixture only needs to support the local file system, so the virtual file's path should be equal to the
        // processed file's path.
        return caretPositionByFilePath[virtualFile.path]
    }
}
