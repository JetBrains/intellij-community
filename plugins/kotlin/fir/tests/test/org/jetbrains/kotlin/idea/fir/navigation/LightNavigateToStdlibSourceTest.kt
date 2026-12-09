// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.fir.navigation

import com.intellij.openapi.application.edtWriteAction
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.vfs.JarFileSystem
import com.intellij.psi.PsiElement
import com.intellij.testFramework.LightProjectDescriptor
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.kotlin.idea.KotlinFileType
import org.jetbrains.kotlin.idea.test.JDK_AND_MULTIPLATFORM_STDLIB_WITH_SOURCES
import org.jetbrains.kotlin.idea.test.KOTLIN_JAVASCRIPT
import org.jetbrains.kotlin.idea.test.KOTLIN_JAVASCRIPT_WITH_ADDITIONAL_JVM_WITH_STDLIB
import org.jetbrains.kotlin.idea.test.KOTLIN_JVM_WITH_STDLIB_SOURCES
import org.jetbrains.kotlin.idea.test.KOTLIN_JVM_WITH_STDLIB_SOURCES_WITH_ADDITIONAL_JS
import org.jetbrains.kotlin.idea.test.KotlinJdkAndMultiplatformStdlibDescriptor
import org.jetbrains.kotlin.idea.test.KotlinMultiModuleProjectDescriptor
import org.jetbrains.kotlin.idea.test.KotlinStdJSProjectDescriptor
import org.jetbrains.kotlin.idea.test.ProjectDescriptorKind
import org.jetbrains.kotlin.idea.test.ProjectDescriptorWithStdlibSources
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtModifierListOwner
import org.jetbrains.kotlin.psi.KtTypeAlias
import org.jetbrains.kotlin.psi.psiUtil.hasActualModifier
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import kotlin.time.Duration.Companion.minutes

@TestApplication
class LightNavigateToStdlibSourceTest {
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture, descriptorForMainFile = ::descriptorOfMainFile)

    @Test
    @ProjectDescriptorKind(JDK_AND_MULTIPLATFORM_STDLIB_WITH_SOURCES)
    fun testNavigateToCommonDeclarationWhenPlatformSpecificOverloadAvailable() {
        doTest(
            "fun some() { <caret>mapOf(1 to 2, 3 to 4) }",
            "Maps.kt"
        )
    }

    @Test
    @ProjectDescriptorKind(JDK_AND_MULTIPLATFORM_STDLIB_WITH_SOURCES)
    fun testNavigateToJVMSpecificationWithoutExpectActual() {
        doTest(
            "fun some() { <caret>mapOf(1 to 2) }",
            "MapsJVM.kt"
        )
    }

    @Test
    @ProjectDescriptorKind(JDK_AND_MULTIPLATFORM_STDLIB_WITH_SOURCES)
    fun testNavigateToArrays() {
        doTest("fun some() { <caret>emptyArray<Int>() }") { resolved, navigationElement ->
            assertEquals(
                "ArrayIntrinsics.kt",
                navigationElement.containingFile.name
            )
            val clsJarName =
                JarFileSystem.getInstance().getVirtualFileForJar(resolved.containingFile.virtualFile)!!.nameWithoutExtension
            val srcJarName =
                JarFileSystem.getInstance().getVirtualFileForJar(navigationElement.containingFile.virtualFile)!!.nameWithoutExtension
            assertEquals(clsJarName, srcJarName.replace("-sources", ""),
                "Cls root should correspond to src root: cls: $clsJarName, src: $srcJarName")
        }
    }

    @Test
    @ProjectDescriptorKind(KOTLIN_JVM_WITH_STDLIB_SOURCES)
    fun testNavigateToJVMActualClassDeclarations() {
        val checkedTypes = listOf(
            "AbstractMutableCollection<String>",
            "AbstractMutableList<String>",
            "AbstractMutableSet<String>",
            "AbstractMutableMap<String, String>",
            "ArrayList<String>",
            "HashSet<String>"
        )

        for (type in checkedTypes) {
            doTest("fun some() { val collection: <caret>$type? = null }") { _, navigationElement ->
                assertTrue(
                    navigationElement is KtClassOrObject || navigationElement is KtTypeAlias,
                    "$navigationElement is not instance of ${KtClassOrObject::class} or ${KtTypeAlias::class}"
                )

                assertTrue(
                    (navigationElement as KtModifierListOwner).hasActualModifier(),
                    "$navigationElement is not actual declaration"
                )
            }
        }
    }

    @Test
    @ProjectDescriptorKind(KOTLIN_JVM_WITH_STDLIB_SOURCES)
    fun testRefToPrintlnWithJVM() {
        doTest("fun foo() { <caret>println() }", "Console.kt")
    }

    @Test
    @ProjectDescriptorKind(KOTLIN_JAVASCRIPT)
    fun testRefToPrintlnWithJS() {
        doTest("fun foo() { <caret>println() }", "Console.kt")
    }

    @Test
    @ProjectDescriptorKind(KOTLIN_JVM_WITH_STDLIB_SOURCES_WITH_ADDITIONAL_JS)
    fun testRefToPrintlnWithJVMAndJS(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        withAdditionalModule(JVM_WITH_ADDITIONAL_JS) {
            doTest("fun foo() { <caret>println() }", "Console.kt")
        }
    }

    @Test
    @ProjectDescriptorKind(KOTLIN_JAVASCRIPT_WITH_ADDITIONAL_JVM_WITH_STDLIB)
    fun testRefToPrintlnWithJSAndJVM(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        withAdditionalModule(JS_WITH_ADDITIONAL_JVM) {
            doTest("fun foo() { <caret>println() }", "Console.kt")
        }
    }

    /**
     * Runs [block], and then disposes the additional module of [descriptor], so that the other tests of the class do not see it.
     */
    private suspend fun withAdditionalModule(descriptor: KotlinMultiModuleProjectDescriptor, block: () -> Unit) {
        try {
            block()
        }
        finally {
            edtWriteAction {
                val moduleManager = ModuleManager.getInstance(myFixture.project)
                moduleManager.findModuleByName(descriptor.additionalModuleName)?.let { moduleManager.disposeModule(it) }
            }
        }
    }

    private fun doTest(text: String, sourceFileName: String) = doTest(text) { _, navigationElement ->
        assertEquals(sourceFileName, navigationElement.containingFile.name)
    }

    private fun doTest(text: String, checker: (resolved: PsiElement, navigationElement: PsiElement) -> Unit) {
        myFixture.configureByText(KotlinFileType.INSTANCE, text)

        runReadAction {
            val ref = myFixture.file.findReferenceAt(myFixture.editor.caretModel.offset)
            val resolve = ref!!.resolve()!!

            checker(resolve, resolve.navigationElement)
        }
    }

    companion object {
        private val projectFixture = kotlinProjectFixture()
    }
}

/**
 * Returns the descriptor of the [ProjectDescriptorKind] annotation of the test method of [mainFile],
 * as `getProjectDescriptorFromAnnotation` of the JUnit 3 base selects it.
 */
private fun descriptorOfMainFile(mainFile: File): LightProjectDescriptor {
    val testMethod = LightNavigateToStdlibSourceTest::class.java.getDeclaredMethod("test" + mainFile.nameWithoutExtension)
    return when (testMethod.getAnnotation(ProjectDescriptorKind::class.java)?.value) {
        JDK_AND_MULTIPLATFORM_STDLIB_WITH_SOURCES -> KotlinJdkAndMultiplatformStdlibDescriptor.JDK_AND_MULTIPLATFORM_STDLIB_WITH_SOURCES

        KOTLIN_JVM_WITH_STDLIB_SOURCES -> ProjectDescriptorWithStdlibSources.getInstanceWithStdlibSources()

        KOTLIN_JAVASCRIPT -> KotlinStdJSProjectDescriptor

        KOTLIN_JVM_WITH_STDLIB_SOURCES_WITH_ADDITIONAL_JS -> JVM_WITH_ADDITIONAL_JS

        KOTLIN_JAVASCRIPT_WITH_ADDITIONAL_JVM_WITH_STDLIB -> JS_WITH_ADDITIONAL_JVM

        else -> throw IllegalStateException("Unknown value for project descriptor kind")
    }
}

private val JVM_WITH_ADDITIONAL_JS = KotlinMultiModuleProjectDescriptor(
    KOTLIN_JVM_WITH_STDLIB_SOURCES_WITH_ADDITIONAL_JS,
    mainModuleDescriptor = ProjectDescriptorWithStdlibSources.getInstanceWithStdlibSources(),
    additionalModuleDescriptor = KotlinStdJSProjectDescriptor
)

private val JS_WITH_ADDITIONAL_JVM = KotlinMultiModuleProjectDescriptor(
    KOTLIN_JAVASCRIPT_WITH_ADDITIONAL_JVM_WITH_STDLIB,
    mainModuleDescriptor = KotlinStdJSProjectDescriptor,
    additionalModuleDescriptor = ProjectDescriptorWithStdlibSources.getInstanceWithStdlibSources()
)
