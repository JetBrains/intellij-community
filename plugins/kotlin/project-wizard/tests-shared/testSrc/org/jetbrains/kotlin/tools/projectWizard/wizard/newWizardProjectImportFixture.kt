// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.

package org.jetbrains.kotlin.tools.projectWizard.wizard

import com.intellij.codeInspection.ex.LocalInspectionToolWrapper
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.application.runWriteActionAndWait
import com.intellij.openapi.components.serviceOrNull
import com.intellij.openapi.externalSystem.util.ExternalSystemApiUtil.getSettings
import com.intellij.openapi.project.Project
import com.intellij.openapi.projectRoots.JavaSdk
import com.intellij.openapi.projectRoots.ProjectJdkTable
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.registry.Registry
import com.intellij.openapi.vfs.StandardFileSystems
import com.intellij.platform.backend.workspace.findEntitiesByVirtualFile
import com.intellij.platform.backend.workspace.workspaceModel
import com.intellij.psi.PsiManager
import com.intellij.testFramework.IdeaTestUtil
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.common.runAll
import com.intellij.testFramework.enableInspectionTool
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.junit5.fixture.testFixture
import org.jetbrains.annotations.TestOnly
import org.jetbrains.kotlin.analysis.api.KaExperimentalApi
import org.jetbrains.kotlin.analysis.api.diagnostics.KaDiagnosticCheckerKind
import org.jetbrains.kotlin.analysis.api.diagnostics.KaSeverity
import org.jetbrains.kotlin.analysis.api.diagnostics.diagnostics
import org.jetbrains.kotlin.analysis.api.session.analyze
import org.jetbrains.kotlin.gradle.scripting.workspaceModel.GradleKotlinScriptEntitySource
import org.jetbrains.kotlin.idea.codeInsight.inspections.ReplaceUntilWithRangeUntilInspection
import org.jetbrains.kotlin.idea.core.script.alwaysVirtualFile
import org.jetbrains.kotlin.idea.core.script.modules.KotlinScriptEntity
import org.jetbrains.kotlin.idea.test.KotlinSdkCreationChecker
import org.jetbrains.kotlin.idea.test.PluginTestCaseBase
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.tools.projectWizard.Versions
import org.jetbrains.kotlin.tools.projectWizard.cli.BuildSystem
import org.jetbrains.kotlin.tools.projectWizard.cli.DefaultTestParameters
import org.jetbrains.kotlin.tools.projectWizard.cli.ProjectTemplateBasedTestWizard
import org.jetbrains.kotlin.tools.projectWizard.cli.TestWizardService
import org.jetbrains.kotlin.tools.projectWizard.cli.assertSuccess
import org.jetbrains.kotlin.tools.projectWizard.cli.isGradle
import org.jetbrains.kotlin.tools.projectWizard.core.service.Services
import org.jetbrains.kotlin.tools.projectWizard.core.service.ServicesManager
import org.jetbrains.kotlin.tools.projectWizard.phases.GenerationPhase
import org.jetbrains.kotlin.tools.projectWizard.wizard.service.IdeaServices
import org.jetbrains.kotlin.tools.projectWizard.wizard.service.IdeaWizardService
import org.jetbrains.kotlin.tools.projectWizard.wizard.services.TestWizardServices
import org.jetbrains.plugins.gradle.settings.DistributionType
import org.jetbrains.plugins.gradle.settings.GradleProjectSettings
import org.jetbrains.plugins.gradle.settings.GradleSettings
import org.jetbrains.plugins.gradle.util.GradleConstants.SYSTEM_ID
import org.jetbrains.plugins.gradle.util.GradleEnvironment
import org.junit.jupiter.api.Assertions.assertTrue
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths

/**
 * Creates a Kotlin project wizard from the test data directory, for a build system, into a project directory.
 * It replaces the abstract `createWizard` of the JUnit 3 `AbstractNewWizardProjectImportTest`.
 */
fun interface NewWizardFactory {
    fun createWizard(directory: Path, buildSystem: BuildSystem, projectDirectory: Path): Wizard
}

/**
 * Creates the JUnit 6 form of the JUnit 3 `AbstractNewWizardProjectImportTest`.
 * The fixture runs the Kotlin project wizard of [wizardFactory] in the project of [projectFixture].
 * During the test, the JDK table holds the JDKs `defaultSdk`, `1.8` and `11` of the real test JDK.
 * After the test, the fixture removes these JDKs and the Kotlin SDK that the test created.
 *
 * The default [wizardFactory] creates a wizard from a project template, as `AbstractProjectTemplateNewWizardProjectImportTestBase` did.
 * The wizard links a Gradle project to the project and imports its modules.
 * So declare [projectFixture] as an instance property, and each test gets a new project:
 * ```kotlin
 * private val projectFixture = projectFixture(openAfterCreation = true)
 * private val wizardImport by newWizardProjectImportFixture(projectFixture)
 * ```
 */
@TestOnly
fun newWizardProjectImportFixture(
    projectFixture: TestFixture<Project>,
    wizardFactory: NewWizardFactory = PROJECT_TEMPLATE_WIZARD_FACTORY,
): TestFixture<NewWizardProjectImportTestFixture> = testFixture("newWizardProjectImportFixture") {
    val project = projectFixture.init()
    val fixture = NewWizardProjectImportTestFixture(project, wizardFactory)
    fixture.setUp()
    initialized(fixture) {
        fixture.tearDown()
    }
}

/** The wizard factory of the JUnit 3 `AbstractProjectTemplateNewWizardProjectImportTestBase`. */
@JvmField
val PROJECT_TEMPLATE_WIZARD_FACTORY: NewWizardFactory = NewWizardFactory { directory, buildSystem, projectDirectory ->
    ProjectTemplateBasedTestWizard.createByDirectory(
        directory, buildSystem, projectDirectory, NewWizardProjectImportTestFixture.createWizardTestServiceManager()
    )
}

/**
 * The members of the JUnit 3 `AbstractNewWizardProjectImportTest`. [newWizardProjectImportFixture] creates it.
 */
class NewWizardProjectImportTestFixture internal constructor(
    val project: Project,
    private val wizardFactory: NewWizardFactory,
) {
    /** A disposable that the fixture disposes after the test. It replaces `testRootDisposable`. */
    val testDisposable: Disposable = Disposer.newDisposable("NewWizardProjectImportTestFixture")

    lateinit var sdkCreationChecker: KotlinSdkCreationChecker
        private set

    internal fun setUp() {
        Registry.get("use.jdk.vendor.in.suggested.jdk.name").setValue(false, testDisposable)
        runWriteActionAndWait {
            listOf(SDK_NAME, "1.8", "11").forEach { name ->
                PluginTestCaseBase.addJdk(testDisposable) {
                    val jdk = JavaSdk.getInstance().createJdk(name, IdeaTestUtil.requireRealJdkHome(), false)
                    val homePath = jdk.homePath ?: return@addJdk jdk
                    if (homePath.isNotEmpty()) {
                        val sdkModificator = jdk.sdkModificator
                        sdkModificator.versionString = jdk.sdkType.getVersionString(jdk)
                        sdkModificator.commitChanges()
                    }
                    jdk
                }
            }
        }
        sdkCreationChecker = KotlinSdkCreationChecker()
    }

    internal fun tearDown() {
        runAll(
            { sdkCreationChecker.removeNewKotlinSdk() },
            { Disposer.dispose(testDisposable) },
            {
                runWriteActionAndWait {
                    ProjectJdkTable.getInstance().findJdk(SDK_NAME)?.let(ProjectJdkTable.getInstance()::removeJdk)
                }
            },
        )
    }

    fun doTestGradleKts(directoryPath: String) {
        if (Versions.GRADLE.text.startsWith("6.") && Runtime.version().feature() >= 17) {
            System.err.println("Test cannot be launched under JVM of ver >=17 due to Gradle 6 usage")
            return
        }

        doTest(directoryPath, BuildSystem.GRADLE_KOTLIN_DSL)

        // we need code inside invokeLater in org.jetbrains.kotlin.idea.core.script.ucache.ScriptClassRootsUpdater.notifyRootsChanged
        // to be executed
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()

        checkScriptConfigurationsIfAny()
    }

    fun doTestGradleGroovy(directoryPath: String) {
        doTest(directoryPath, BuildSystem.GRADLE_GROOVY_DSL)
    }

    fun doTestMaven(directoryPath: String) {
        doTest(directoryPath, BuildSystem.MAVEN)
    }

    private fun doTest(directoryPath: String, buildSystem: BuildSystem) {
        // Enable inspection to avoid "Can't find tools" exception (only reproducible on TeamCity)
        val wrapper = LocalInspectionToolWrapper(ReplaceUntilWithRangeUntilInspection())
        enableInspectionTool(project, wrapper, testDisposable)

        val directory = Paths.get(directoryPath)

        val parameters = DefaultTestParameters.fromTestDataOrDefault(directory)
        if (!parameters.runForMaven && buildSystem == BuildSystem.MAVEN) return
        if (!parameters.runForGradleGroovy && buildSystem == BuildSystem.GRADLE_GROOVY_DSL) return

        val tempDirectory = Files.createTempDirectory(null)
        if (buildSystem.isGradle) {
            prepareGradleBuildSystem(tempDirectory)
        }

        runWizard(directory, buildSystem, tempDirectory)
    }

    fun runWizard(
        directory: Path,
        buildSystem: BuildSystem,
        tempDirectory: Path,
    ) {
        val wizard = wizardFactory.createWizard(directory, buildSystem, tempDirectory)

        val projectDependentServices =
            IdeaServices.createScopeDependent(project) +
            TestWizardServices.createProjectDependent(project) +
            TestWizardServices.PROJECT_INDEPENDENT
        wizard.apply(projectDependentServices, GenerationPhase.ALL).assertSuccess()
    }

    @JvmOverloads
    fun prepareGradleBuildSystem(
        directory: Path,
        distributionTypeSettings: DistributionType = DistributionType.WRAPPED,
    ) {
        project.serviceOrNull<GradleSettings>()?.apply {
            isOfflineWork = GradleEnvironment.Headless.GRADLE_OFFLINE?.toBoolean() ?: isOfflineWork
            serviceDirectoryPath = GradleEnvironment.Headless.GRADLE_SERVICE_DIRECTORY ?: serviceDirectoryPath
        }

        val settings = GradleProjectSettings().apply {
            externalProjectPath = directory.toString()
            isUseQualifiedModuleNames = true
            gradleJvm = SDK_NAME
            distributionType = distributionTypeSettings
        }

        getSettings(project, SYSTEM_ID).linkProject(settings)
    }

    fun checkScriptConfigurationsIfAny() {
        val settings = (getSettings(project, SYSTEM_ID) as GradleSettings).linkedProjectsSettings.firstOrNull()
                       ?: error("Cannot find linked gradle project: ${project.basePath}")
        val scripts = File(settings.externalProjectPath).walkTopDown().filter {
            it.name.endsWith("gradle.kts")
        }

        @OptIn(KaExperimentalApi::class)
        scripts.map { it.canonicalFile }.forEach { file ->
            val virtualFile = StandardFileSystems.local().refreshAndFindFileByPath(file.absolutePath)!!
            val psiFile = runReadActionBlocking { PsiManager.getInstance(project).findFile(virtualFile) as? KtFile }
                          ?: error("Cannot find KtFile for $file")
            assertTrue(psiFile.isProcessedAsKotlinScript(), "Configuration for ${file.path} is missing")
            analyze(psiFile) {
                val diagnostics = psiFile.diagnostics()
                    .withCheckers(KaDiagnosticCheckerKind.COMMON, KaDiagnosticCheckerKind.EXTENDED)
                    .filter { it.severity == KaSeverity.ERROR }
                assert(diagnostics.none()) {
                    "Diagnostics list should be empty:\n ${diagnostics.joinToString("\n") { it.defaultMessage }}"
                }
            }
        }
    }

    private fun KtFile.isProcessedAsKotlinScript(): Boolean {
        val workspaceModel = this.project.workspaceModel
        val fileUrlManager = workspaceModel.getVirtualFileUrlManager()
        val scriptEntities = workspaceModel.currentSnapshot.getVirtualFileUrlIndex()
            .findEntitiesByVirtualFile(this.alwaysVirtualFile, fileUrlManager)
            .filterIsInstance<KotlinScriptEntity>().toList()
        return scriptEntities.any { it.entitySource is GradleKotlinScriptEntitySource }
    }

    companion object {
        private const val SDK_NAME = "defaultSdk"

        fun createWizardTestServiceManager(): ServicesManager = ServicesManager(
            IdeaServices.PROJECT_INDEPENDENT + Services.IDEA_INDEPENDENT_SERVICES
        ) { services ->
            services.firstNotNullOfOrNull { it as? TestWizardService }
            ?: services.firstNotNullOfOrNull { it as? IdeaWizardService }
            ?: services.firstOrNull()
        }
    }
}
