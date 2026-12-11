// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.util.frameworkSupport

import com.intellij.facet.Facet
import com.intellij.facet.FacetManager
import com.intellij.facet.FacetTypeId
import com.intellij.facet.ui.FacetBasedFrameworkSupportProvider
import com.intellij.framework.FrameworkType
import com.intellij.framework.FrameworkVersion
import com.intellij.framework.addSupport.FrameworkSupportInModuleConfigurable
import com.intellij.framework.addSupport.FrameworkSupportInModuleProvider
import com.intellij.ide.util.newProjectWizard.FrameworkSupportNode
import com.intellij.ide.util.newProjectWizard.OldFrameworkSupportProviderWrapper
import com.intellij.ide.util.newProjectWizard.impl.FrameworkSupportCommunicator
import com.intellij.ide.util.newProjectWizard.impl.FrameworkSupportModelBase
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.edtWriteAction
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.module.JavaModuleType
import com.intellij.openapi.module.Module
import com.intellij.openapi.project.Project
import com.intellij.openapi.projectRoots.ProjectJdkTable
import com.intellij.openapi.roots.IdeaModifiableModelsProvider
import com.intellij.openapi.roots.ModuleRootManager
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.openapi.roots.ui.configuration.projectRoot.LibrariesContainerFactory
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.pom.java.LanguageLevel
import com.intellij.testFramework.IdeaTestUtil
import com.intellij.testFramework.IndexingTestUtil
import com.intellij.testFramework.PsiTestUtil
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.junit5.fixture.disposableFixture
import com.intellij.testFramework.junit5.fixture.moduleFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.intellij.testFramework.junit5.fixture.testFixture
import org.jetbrains.annotations.TestOnly
import java.nio.file.Files
import java.nio.file.Path

/**
 * Creates a [FrameworkSupportFixture] with a new opened project for each test. Declare the result as an instance field.
 *
 * The project has one Java module with the mock JDK 1.7, and the project language level is 1.6, as in `JavaProjectTestCase`.
 * The module has no content root. [FrameworkSupportFixture.addSupport] adds one.
 */
@TestOnly
fun frameworkSupportFixture(): TestFixture<FrameworkSupportFixture> = testFixture("frameworkSupportFixture") {
  val projectFixture = projectFixture(openAfterCreation = true)
  val project = projectFixture.init()
  val module = projectFixture.moduleFixture(tempPathFixture(), moduleTypeId = JavaModuleType.getModuleType().id).init()
  val rootsPath = tempPathFixture().init()
  val disposable = disposableFixture().init()
  val jdk = IdeaTestUtil.getMockJdk17()
  edtWriteAction {
    ProjectJdkTable.getInstance().addJdk(jdk, disposable)
    ModuleRootModificationUtil.setModuleSdk(module, jdk)
  }
  IdeaTestUtil.setProjectLanguageLevel(project, LanguageLevel.JDK_1_6)
  IndexingTestUtil.waitUntilIndexesAreReady(project)
  initialized(FrameworkSupportFixture(project, module, rootsPath, disposable)) {}
}

/**
 * The JUnit 6 replacement of [FrameworkSupportProviderTestCase]. Create it with [frameworkSupportFixture].
 *
 * The fixture registers a [FrameworkSupportNode] for each framework support provider.
 * A test selects the frameworks with [selectFramework] and [selectVersion], and then calls [addSupport].
 */
@TestOnly
class FrameworkSupportFixture internal constructor(
  val project: Project,
  val module: Module,
  private val rootsPath: Path,
  disposable: Disposable,
) {
  private val frameworkSupportModel: FrameworkSupportModelBase =
    FrameworkSupportModelImpl(project, "", LibrariesContainerFactory.createContainer(project))
  private val nodes = LinkedHashMap<FrameworkType, FrameworkSupportNode>()
  private val configurables = HashMap<FrameworkType, FrameworkSupportInModuleConfigurable>()

  init {
    val providers = FrameworkSupportUtil.getAllProviders()
    providers.sortWith(FrameworkSupportUtil.getFrameworkSupportProvidersComparator(providers))
    for (provider in providers) {
      val node = FrameworkSupportNode(provider, null, frameworkSupportModel, disposable)
      nodes[provider.frameworkType] = node
      frameworkSupportModel.registerComponent(provider, node)
    }
  }

  /**
   * The first content root of [module].
   */
  val contentRoot: VirtualFile
    get() = ModuleRootManager.getInstance(module).contentRoots[0]

  /**
   * Adds a new directory as a content root of [module], and then adds the support of each selected framework in a write command.
   */
  fun addSupport() {
    val rootPath = Files.createTempDirectory(rootsPath, "root")
    val root = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(rootPath)!!
    WriteCommandAction.writeCommandAction(project).run<RuntimeException> {
      PsiTestUtil.addContentRoot(module, root)
      val model = ModuleRootManager.getInstance(module).modifiableModel
      try {
        val selectedConfigurables = ArrayList<FrameworkSupportConfigurable>()
        val modelsProvider = IdeaModifiableModelsProvider()
        for (node in nodes.values) {
          if (node.isChecked) {
            val configurable = getOrCreateConfigurable(node.userObject)
            configurable.addSupport(module, model, modelsProvider)
            if (configurable is OldFrameworkSupportProviderWrapper.FrameworkSupportConfigurableWrapper) {
              selectedConfigurables.add(configurable.configurable)
            }
          }
        }
        for (communicator in FrameworkSupportCommunicator.EP_NAME.extensions) {
          communicator.onFrameworkSupportAdded(module, model, selectedConfigurables, frameworkSupportModel)
        }
      }
      finally {
        model.commit()
      }
      for (configurable in configurables.values) {
        Disposer.dispose(configurable)
      }
    }
  }

  fun selectFramework(id: FacetTypeId<*>): FrameworkSupportInModuleConfigurable =
    selectFramework(FacetBasedFrameworkSupportProvider.getProviderId(id))

  fun selectFramework(id: String): FrameworkSupportInModuleConfigurable {
    val provider = FrameworkSupportUtil.findProvider(id, FrameworkSupportUtil.getAllProviders())
                   ?: throw AssertionError("Framework provider with id='$id' not found")
    return selectFramework(provider)
  }

  fun selectFramework(provider: FrameworkSupportInModuleProvider): FrameworkSupportInModuleConfigurable {
    val configurable = getOrCreateConfigurable(provider)
    nodes[provider.frameworkType]!!.isChecked = true
    configurable.onFrameworkSelectionChanged(true)
    return configurable
  }

  fun selectVersion(frameworkType: FrameworkType, version: FrameworkVersion) {
    frameworkSupportModel.setSelectedVersion(frameworkType.id, version)
  }

  fun <F : Facet<*>> getFacet(id: FacetTypeId<F>): F =
    FacetManager.getInstance(module).getFacetByType(id) ?: throw AssertionError("$id facet not found")

  private fun getOrCreateConfigurable(provider: FrameworkSupportInModuleProvider): FrameworkSupportInModuleConfigurable =
    configurables.getOrPut(provider.frameworkType) { provider.createConfigurable(frameworkSupportModel) }
}
