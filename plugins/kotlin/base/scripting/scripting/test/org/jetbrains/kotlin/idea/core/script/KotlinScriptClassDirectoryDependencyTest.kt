// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.core.script

import com.intellij.lang.annotation.HighlightSeverity
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.roots.CompilerModuleExtension
import com.intellij.openapi.roots.LibraryOrderEntry
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.openapi.roots.OrderRootType
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiManager
import com.intellij.psi.PsiNameIdentifierOwner
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.testFramework.DumbModeTestUtils
import com.intellij.testFramework.LightProjectDescriptor
import com.intellij.testFramework.PsiTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.registerExtension
import com.intellij.util.io.Decompressor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.kotlin.analysis.api.projectStructure.KaSourceModule
import org.jetbrains.kotlin.idea.artifacts.TestKotlinArtifacts
import org.jetbrains.kotlin.idea.base.projectStructure.getKaModule
import org.jetbrains.kotlin.idea.core.script.configurations.KotlinScriptService
import org.jetbrains.kotlin.idea.core.script.definitions.ScriptDefinitionProviderImpl
import org.jetbrains.kotlin.idea.test.KotlinCompilerStandalone
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.psi.KtNamedDeclaration
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Test
import java.io.File
import kotlin.script.experimental.api.KotlinType
import kotlin.script.experimental.api.ScriptAcceptedLocation
import kotlin.script.experimental.api.acceptedLocations
import kotlin.script.experimental.api.fileExtension
import kotlin.script.experimental.api.ide
import kotlin.script.experimental.host.ScriptDefinition
import kotlin.script.experimental.host.ScriptingHostConfiguration
import kotlin.script.experimental.host.createScriptDefinitionFromTemplate
import kotlin.script.experimental.intellij.ScriptDefinitionsProvider
import kotlin.script.experimental.jvm.defaultJvmScriptingHostConfiguration
import kotlin.script.experimental.jvm.updateClasspath
import kotlin.script.templates.standard.ScriptTemplateWithArgs
import kotlin.time.Duration.Companion.minutes

private val HELPER_SOURCE = """
    package dep

    class Helper {
        fun greet(): String = "hi"
        fun log(value: String) {}
        fun log(value: Int) {}
    }

    fun helperTop(): Int = 1
    fun String.pretty(): String = this
    fun Int.pretty(): String = toString()
""".trimIndent()

private val NAVIGATION_SCRIPT = """
    import dep.pretty

    dep.Helper().greet()
    dep.Helper().log(1)
    dep.helperTop()
    1.pretty()
""".trimIndent()

/** Checks that a script resolves a class from a class directory on the classpath of its definition. */
@TestApplication
class KotlinScriptClassDirectoryDependencyTest {
    companion object {
        private val DESCRIPTOR: LightProjectDescriptor = KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstanceFullJdk()
        private val projectFixture = kotlinProjectFixture(DESCRIPTOR)
    }

    private val myFixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = DESCRIPTOR)
    private val project get() = myFixture.project
    private val module get() = myFixture.module

    @TestDisposable
    lateinit var testRootDisposable: Disposable

    // KTIJ-40452: Gradle sync makes `build/classes/kotlin/main` the compiler output of the module
    @Test
    fun testClassDirectoryIsCompilerOutputOfModule() {
        val classes = compileHelperTo(FileUtil.createTempDirectory("output", null, true))
        onEdt { PsiTestUtil.setCompilerOutputPath(module, refreshAndFind(classes).url, false) }
        try {
            checkHelperResolves(classes)
        }
        finally {
            onEdt {
                ModuleRootModificationUtil.updateModel(module) {
                    it.getModuleExtension(CompilerModuleExtension::class.java).inheritCompilerOutputPath(true)
                }
            }
        }
    }

    @Test
    fun testNavigationFromModuleOutputLeadsToModuleSource() {
        withScriptOnModuleOutput("navigation.probe.kts") { script, helperSource ->
            runReadActionBlocking {
                assertNavigationLeadsToSource(resolveScriptTargets(script), helperSource)
                val helperFile = PsiManager.getInstance(project).findFile(helperSource)!!
                assertInstanceOf(KaSourceModule::class.java, helperFile.getKaModule(project, useSiteModule = null))
            }
        }
    }

    @Test
    fun testNavigationFromModuleOutputInDumbMode() {
        withScriptOnModuleOutput("dumbNavigation.probe.kts") { script, helperSource ->
            // The IDE resolves in the smart mode. Only the navigation runs in the dumb mode.
            val targets = runReadActionBlocking { resolveScriptTargets(script) }
            DumbModeTestUtils.runInDumbModeSynchronously(project) {
                runReadActionBlocking { assertNavigationLeadsToSource(targets, helperSource) }
            }
        }
    }

    @Test
    fun testRegularLibraryOnModuleOutputKeepsStandardNavigation() {
        val classes = compileHelperTo(FileUtil.createTempDirectory("output", null, true))
        val classesUrl = refreshAndFind(classes).url
        onEdt {
            PsiTestUtil.setCompilerOutputPath(module, classesUrl, false)
            PsiTestUtil.addLibrary(module, classes.path)
            myFixture.addFileToProject("dep/Helper.kt", HELPER_SOURCE)
        }
        try {
            runReadActionBlocking {
                val helperClass = refreshAndFind(File(classes, "dep/Helper.class"))
                val compiledHelper = PsiTreeUtil.findChildOfType(PsiManager.getInstance(project).findFile(helperClass), PsiNameIdentifierOwner::class.java)!!
                assertEquals(helperClass, compiledHelper.navigationElement.containingFile.virtualFile, "Only a script library gets the module source")
            }
        }
        finally {
            onEdt {
                ModuleRootModificationUtil.updateModel(module) { model ->
                    model.orderEntries.filterIsInstance<LibraryOrderEntry>()
                        .filter { classesUrl in it.getRootUrls(OrderRootType.CLASSES) }
                        .forEach(model::removeOrderEntry)
                    model.getModuleExtension(CompilerModuleExtension::class.java).inheritCompilerOutputPath(true)
                }
            }
        }
    }

    /** The light project keeps the script entity of an earlier test, so each test needs a script of its own. */
    private fun withScriptOnModuleOutput(scriptName: String, check: (script: VirtualFile, helperSource: VirtualFile) -> Unit) {
        val classes = compileHelperTo(FileUtil.createTempDirectory("output", null, true))
        val helperSource = onEdt {
            PsiTestUtil.setCompilerOutputPath(module, refreshAndFind(classes).url, false)
            myFixture.addFileToProject("dep/Helper.kt", HELPER_SOURCE).virtualFile
        }
        try {
            registerDefinition(classes)
            val script = myFixture.tempDirFixture.createFile("scripts/$scriptName", NAVIGATION_SCRIPT)
            runBlocking {
                KotlinScriptService.getInstance(project).load(script)
            }
            onEdt { myFixture.configureFromExistingVirtualFile(script) }
            check(script, helperSource)
        }
        finally {
            onEdt {
                ModuleRootModificationUtil.updateModel(module) {
                    it.getModuleExtension(CompilerModuleExtension::class.java).inheritCompilerOutputPath(true)
                }
            }
        }
    }

    private fun resolveScriptTargets(script: VirtualFile): Map<String, PsiElement?> {
        val scriptFile = PsiManager.getInstance(project).findFile(script)!!
        return listOf("Helper", "greet", "helperTop", "log(1)", "pretty()").associateWith {
            scriptFile.findReferenceAt(scriptFile.text.indexOf(it))?.resolve()
        }
    }

    private fun assertNavigationLeadsToSource(targets: Map<String, PsiElement?>, helperSource: VirtualFile) {
        fun navigationAt(text: String): KtNamedDeclaration? = targets.getValue(text)?.navigationElement as? KtNamedDeclaration
        for (name in listOf("Helper", "greet", "helperTop")) {
            val navigationElement = navigationAt(name)
            assertEquals(helperSource, navigationElement?.containingFile?.virtualFile, "Navigation of $name must lead to the module source")
            assertEquals(name, navigationElement?.name)
        }
        // The overloads and the extensions with the String variant come first, so a match by name alone takes the wrong one.
        val log = navigationAt("log(1)")
        assertEquals(helperSource, log?.containingFile?.virtualFile)
        assertEquals("fun log(value: Int) {}", log?.text)
        val pretty = navigationAt("pretty()")
        assertEquals(helperSource, pretty?.containingFile?.virtualFile)
        assertEquals("fun Int.pretty(): String = toString()", pretty?.text)
    }

    @Test
    fun testClassDirectoryOutsideProject() {
        checkHelperResolves(compileHelperTo(FileUtil.createTempDirectory("classes", null, true)))
    }

    private fun checkHelperResolves(classes: File) {
        registerDefinition(classes)
        val script = myFixture.tempDirFixture.createFile("scripts/script.probe.kts", "dep.Helper()")

        runBlocking {
            KotlinScriptService.getInstance(project).load(script)
        }

        onEdt {
            myFixture.configureFromExistingVirtualFile(script)
            assertThat(myFixture.doHighlighting(HighlightSeverity.ERROR).map { it.description }).isEmpty()
        }
    }

    private fun compileHelperTo(target: File): File {
        val sources = FileUtil.createTempDirectory("sources", null, true)
        File(sources, "Helper.kt").writeText(HELPER_SOURCE)
        Decompressor.Zip(KotlinCompilerStandalone(listOf(sources)).compile().toPath()).extract(target.toPath())
        refreshAndFind(target)
        return target
    }

    private fun refreshAndFind(file: File): VirtualFile =
        requireNotNull(LocalFileSystem.getInstance().refreshAndFindFileByIoFile(file)) { "No virtual file for $file" }

    private fun registerDefinition(classes: File) {
        val definition = createScriptDefinitionFromTemplate(
            KotlinType(ScriptTemplateWithArgs::class),
            defaultJvmScriptingHostConfiguration,
            compilation = {
                fileExtension("probe.kts")
                ide { acceptedLocations(ScriptAcceptedLocation.Everywhere) }
                updateClasspath(listOf(classes, TestKotlinArtifacts.kotlinStdlib.toFile(), TestKotlinArtifacts.kotlinScriptRuntime.toFile()))
            },
        )
        project.registerExtension(
            ScriptDefinitionsProvider.EP_NAME,
            object : ScriptDefinitionsProvider {
                override val id: String = "KotlinScriptClassDirectoryDependencyTest"
                override fun provideDefinitions(
                    baseHostConfiguration: ScriptingHostConfiguration,
                    loadedScriptDefinitions: List<ScriptDefinition>,
                ): Iterable<ScriptDefinition> = listOf(definition)
            },
            testRootDisposable,
        )
        runBlocking { ScriptDefinitionProviderImpl.getInstance(project).awaitLoading() }
    }

    private fun <T> onEdt(action: () -> T): T = timeoutRunBlocking(1.minutes) { withContext(Dispatchers.EDT) { action() } }
}
