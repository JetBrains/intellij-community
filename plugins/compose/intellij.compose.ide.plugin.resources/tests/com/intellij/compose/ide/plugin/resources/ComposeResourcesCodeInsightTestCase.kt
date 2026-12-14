// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.compose.ide.plugin.resources

import com.intellij.compose.ide.plugin.resources.psi.generateAccessorsFrom
import com.intellij.compose.ide.plugin.resources.resolveExtensions.COMPOSE_RESOURCES_RESOLVE_EXTENSION_REGISTRY_KEY
import com.intellij.compose.ide.plugin.resources.resolveExtensions.ComposeResourcesResolveExtensionProvider
import com.intellij.compose.ide.plugin.shared.ANDROID_MAIN
import com.intellij.compose.ide.plugin.shared.COMMON_MAIN
import com.intellij.compose.ide.plugin.shared.ComposeBaseTestCase
import com.intellij.compose.ide.plugin.shared.IOS_MAIN
import com.intellij.gradle.testFramework.fixtures.FileTestFixture
import com.intellij.openapi.application.readAction
import com.intellij.openapi.application.smartReadAction
import com.intellij.openapi.util.registry.Registry
import com.intellij.psi.PsiManager
import com.intellij.psi.util.parentOfType
import com.intellij.testFramework.common.timeoutRunBlocking
import org.jetbrains.kotlin.analysis.api.KaExperimentalApi
import org.jetbrains.kotlin.analysis.api.resolve.extensions.KaResolveExtensionProvider
import org.jetbrains.kotlin.idea.references.mainReference
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtProperty
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.params.provider.ValueSource
import java.nio.file.Path

@Target(AnnotationTarget.CLASS)
@Retention(AnnotationRetention.RUNTIME)
@ValueSource(strings = [COMMON_MAIN, ANDROID_MAIN, IOS_MAIN])
annotation class ComposeResourcesAllSourceSets

@Target(AnnotationTarget.CLASS)
@Retention(AnnotationRetention.RUNTIME)
@ValueSource(strings = [COMMON_MAIN])
annotation class ComposeResourcesCommonMainOnly

/** The source of the Compose resource accessors in a test. */
enum class ComposeResourcesAccessorsMode(val isResolveExtensionEnabled: Boolean) {
  /** The accessors come from the physical files that the build generates. */
  PHYSICAL_FILES(isResolveExtensionEnabled = false),

  /** The accessors come from the in-memory files of the Resolve Extension. */
  RESOLVE_EXTENSION(isResolveExtensionEnabled = true),
}

/**
 * The base class for a code insight test on the [COMPOSE_RESOURCES_PROJECT_NAME] test data project.
 *
 * A test class that resolves the accessors is abstract.
 * It has one concrete subclass for each [ComposeResourcesAccessorsMode].
 */
abstract class ComposeResourcesCodeInsightTestCase : ComposeBaseTestCase() {
  /** The source of the accessors in this test class. */
  protected abstract val accessorsMode: ComposeResourcesAccessorsMode

  override val testDataProjectRoot: Path
    get() = composeResourcesProjectRoot()

  override val excludedFilePatterns: Array<String>
    get() = arrayOf("glob:**/composeApp/src/commonMain/composeResources/drawable/*.png")

  override fun FileTestFixture.Builder.configureProject() {
    withAndroidSdk()
  }

  /**
   * Sets the registry flag of [accessorsMode].
   * The first test of the class opens the project after this method, and the project reads the flag when it opens.
   */
  @BeforeEach
  fun setUpAccessorsMode() {
    Registry.get(COMPOSE_RESOURCES_RESOLVE_EXTENSION_REGISTRY_KEY).setValue(accessorsMode.isResolveExtensionEnabled)
  }

  protected fun testComposeResourcesProject(test: () -> Unit) = testComposeProject {
    when (accessorsMode) {
      ComposeResourcesAccessorsMode.PHYSICAL_FILES -> Unit
      ComposeResourcesAccessorsMode.RESOLVE_EXTENSION -> generateResolveExtensionFiles()
    }
    test()
  }

  /**
   * Generates the Resolve Extension files of all Compose resources and waits until the cache has them.
   * A Gradle sync also generates them, but the fixture reopens a cached project without a sync.
   */
  @OptIn(KaExperimentalApi::class)
  private fun generateResolveExtensionFiles() {
    val resolveExtensionProviders = project.extensionArea.getExtensionPoint(KaResolveExtensionProvider.EP_NAME).extensionList
    assertTrue(resolveExtensionProviders.any { it is ComposeResourcesResolveExtensionProvider }) {
      "The project has no ${ComposeResourcesResolveExtensionProvider::class.simpleName}"
    }

    timeoutRunBlocking {
      val allComposeResourcesData = readAction { ComposeResourcesGenerationService.getInstance(project).getAllComposeResourcesData() }
      assertTrue(allComposeResourcesData.isNotEmpty()) { "The project has no Compose resources data" }
      project.generateAccessorsFrom(allComposeResourcesData)
      smartReadAction(project) {
        val declarationFile = resolveTestDrawable()?.containingFile?.virtualFile
        assertTrue(declarationFile?.name == "light_Drawable0.commonMain.kt" && !declarationFile.isInLocalFileSystem) {
          "Expected an in-memory accessor for Res.drawable.test in $sourceSetName, got $declarationFile"
        }
      }
    }
  }

  protected fun resolveTestDrawable(): KtProperty? {
    val source = canonicalProjectFile("composeApp/src/$sourceSetName/kotlin/org/example/project/test.$sourceSetName.kt")
    val file = requireNotNull(PsiManager.getInstance(project).findFile(source))
    val expression = "Res.drawable.test"
    val offset = file.text.indexOf(expression)
    require(offset >= 0) { "Missing $expression in ${file.name}" }
    val reference = requireNotNull(file.findElementAt(offset + expression.lastIndex)?.parentOfType<KtNameReferenceExpression>())
    return reference.mainReference.resolve() as? KtProperty
  }

  companion object {
    @JvmStatic
    @AfterAll
    fun resetAccessorsMode() {
      Registry.get(COMPOSE_RESOURCES_RESOLVE_EXTENSION_REGISTRY_KEY).resetToDefault()
    }
  }
}
