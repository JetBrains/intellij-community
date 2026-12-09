// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.fir.uast.test.env.kotlin

import com.intellij.core.CoreApplicationEnvironment
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.extensions.Extensions
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.LightJavaCodeInsightTestFixture
import com.intellij.testFramework.fixtures.LightJavaProject
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.registerServiceInstance
import com.intellij.util.io.URLUtil
import org.jetbrains.fir.uast.test.invalidateAllCachesForUastTests
import org.jetbrains.kotlin.idea.KotlinLanguage
import org.jetbrains.kotlin.idea.base.test.IgnoreTests
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.test.KtAssert
import org.jetbrains.uast.UFile
import org.jetbrains.uast.UastFacade
import org.jetbrains.uast.UastLanguagePlugin
import org.jetbrains.uast.evaluation.UEvaluatorExtension
import org.jetbrains.uast.kotlin.BaseKotlinUastResolveProviderService
import org.jetbrains.uast.kotlin.FirKotlinUastResolveProviderService
import org.jetbrains.uast.kotlin.evaluation.KotlinEvaluatorExtension
import org.jetbrains.uast.kotlin.internal.FirCliKotlinUastResolveProviderService
import org.jetbrains.uast.kotlin.internal.FirKotlinUastLibraryPsiProviderService
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.TestInfo
import java.io.File
import java.nio.file.Path
import java.nio.file.Paths

/**
 * The base of the generated FIR UAST tests and of the UAST tests that check a test data file.
 * Each test class gets one project with one full JDK module.
 * Put `@TestApplication` on each concrete class.
 */
abstract class AbstractFirUastTest {
    companion object {
        private val descriptor = KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstanceFullJdk()

        @JvmStatic
        protected val projectFixture: TestFixture<LightJavaProject> = kotlinProjectFixture(descriptor)

        val String.withIgnoreFirDirective: Boolean
            get() {
                return IgnoreTests.DIRECTIVES.IGNORE_K2.replace("// ", "") in KotlinTestUtils.parseDirectives(this)
            }
    }

    protected val myFixture: LightJavaCodeInsightTestFixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = descriptor)

    protected val project: Project
        get() = myFixture.project

    /**
     * The test data directory of the test class, from its `@TestMetadata` and `@TestRoot` annotations.
     */
    protected val testDataDirectory: File
        get() = File(myFixture.testDataPath)

    /**
     * The name of the test method without the `test` prefix, as `getTestName(false)` of JUnit 3 gives it.
     */
    protected lateinit var testName: String

    @TestDisposable
    lateinit var testDisposable: Disposable

    protected open val testBasePath: Path? = null

    private fun registerExtensionPointAndServiceIfNeeded() {
        val area = Extensions.getRootArea()
        CoreApplicationEnvironment.registerExtensionPoint(
          area,
          UastLanguagePlugin.EP,
          UastLanguagePlugin::class.java
        )
        area.getExtensionPoint(UEvaluatorExtension.EXTENSION_POINT_NAME).registerExtension(KotlinEvaluatorExtension(), testDisposable)
        val service = FirCliKotlinUastResolveProviderService()
        val application = ApplicationManager.getApplication()
        application.registerServiceInstance(
            BaseKotlinUastResolveProviderService::class.java,
            service
        )

        application.registerServiceInstance(
            FirKotlinUastResolveProviderService::class.java,
            service
        )

        application.registerServiceInstance(
            FirKotlinUastLibraryPsiProviderService::class.java,
            FirKotlinUastLibraryPsiProviderService.Default(),
        )
    }

    @BeforeEach
    fun setUpFirUastTest(testInfo: TestInfo) {
        testName = PlatformTestUtil.getTestName(testInfo.testMethod.get().name, false)
        registerExtensionPointAndServiceIfNeeded()
    }

    @AfterEach
    fun tearDownFirUastTest() {
        project.invalidateAllCachesForUastTests()
    }

    /**
     * Runs [doTest] for [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({ doTest(it) }, javaClass, testDataFilePath)
    }

    protected fun doTest(filePath: String) {
        doCheck(filePath)
    }

    private fun getVirtualFile(filepath: String): VirtualFile {
        val vfs = VirtualFileManager.getInstance().getFileSystem(URLUtil.FILE_PROTOCOL)
        return vfs.findFileByPath(filepath)
            ?: error("Virtual file $filepath was not found in ${vfs.findFileByPath(".")?.path}")
    }

    abstract fun check(filePath: String, file: UFile)

    open fun isExpectedToFail(filePath: String, fileContent: String): Boolean {
        return fileContent.withIgnoreFirDirective
    }

    /**
     * Configures the file [filePath] of [testBasePath] in the fixture.
     * Then it calls [checkCallback] with the UAST file in a read action.
     */
    protected fun doCheck(filePath: String, checkCallback: (String, UFile) -> Unit = { _filePath, file -> check(_filePath, file) }) {
        check(UastLanguagePlugin.getInstances().count { it.language == KotlinLanguage.INSTANCE } == 1)
        val normalizedFile = Paths.get(filePath).let { testBasePath?.resolve(it) ?: it }.normalize()
        val virtualFile = getVirtualFile(normalizedFile.toString())

        val fileTestName = normalizedFile.fileName.toString().removeSuffix(".kt")
        val fileContent = File(virtualFile.canonicalPath!!).readText()

        val psiFile = myFixture.configureByText(virtualFile.name, fileContent)
        runReadAction {
            val uFile = UastFacade.convertElementWithParent(psiFile, null) ?: error("Can't get UFile for $fileTestName")
            try {
                checkCallback(normalizedFile.toString(), uFile as UFile)
            } catch (e: Throwable) {
                if (isExpectedToFail(filePath, fileContent))
                    return@runReadAction
                else
                    throw e
            }
            if (isExpectedToFail(filePath, fileContent)) {
                KtAssert.fail("This test seems not fail anymore. Drop this from the white-list and re-run the test.")
            }
        }
    }
}
