// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.fir.configuration

import com.intellij.framework.FrameworkType
import com.intellij.framework.addSupport.FrameworkSupportInModuleConfigurable
import com.intellij.framework.addSupport.FrameworkSupportInModuleProvider
import com.intellij.ide.util.frameworkSupport.FrameworkSupportConfigurable
import com.intellij.ide.util.frameworkSupport.FrameworkSupportModelImpl
import com.intellij.ide.util.frameworkSupport.FrameworkSupportUtil
import com.intellij.ide.util.newProjectWizard.FrameworkSupportNode
import com.intellij.ide.util.newProjectWizard.OldFrameworkSupportProviderWrapper
import com.intellij.ide.util.newProjectWizard.impl.FrameworkSupportCommunicator
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.module.JavaModuleType
import com.intellij.openapi.roots.IdeaModifiableModelsProvider
import com.intellij.openapi.roots.ModuleRootManager
import com.intellij.openapi.roots.ui.configuration.projectRoot.LibrariesContainerFactory
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.testFramework.PsiTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.moduleFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.kotlin.config.VersionView
import org.jetbrains.kotlin.config.apiVersionView
import org.jetbrains.kotlin.config.languageVersionView
import org.jetbrains.kotlin.idea.compiler.configuration.KotlinCommonCompilerArgumentsHolder
import org.jetbrains.kotlin.idea.jvm.shared.framework.JavaFrameworkSupportProvider
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.time.Duration.Companion.minutes

/**
 * Adds the support of a framework to a Java module, as the "Add Framework Support" dialog does,
 * and checks the Kotlin compiler settings of the project.
 */
@TestApplication
class KotlinFrameworkSupportProviderTest {
    private val module get() = moduleFixture.get()

    @TestDisposable
    lateinit var disposable: Disposable

    @TempDir
    lateinit var contentRootPath: Path

    private suspend fun doTest(provider: FrameworkSupportInModuleProvider) {
        withContext(Dispatchers.EDT) {
            val project = module.project
            val frameworkSupportModel = FrameworkSupportModelImpl(project, "", LibrariesContainerFactory.createContainer(project))
            val nodes = LinkedHashMap<FrameworkType, FrameworkSupportNode>()
            val providers = FrameworkSupportUtil.getAllProviders()
            providers.sortWith(FrameworkSupportUtil.getFrameworkSupportProvidersComparator(providers))
            for (frameworkProvider in providers) {
                val node = FrameworkSupportNode(frameworkProvider, null, frameworkSupportModel, disposable)
                nodes[frameworkProvider.frameworkType] = node
                frameworkSupportModel.registerComponent(frameworkProvider, node)
            }
            val configurables = HashMap<FrameworkType, FrameworkSupportInModuleConfigurable>()
            fun getOrCreateConfigurable(frameworkProvider: FrameworkSupportInModuleProvider): FrameworkSupportInModuleConfigurable =
                configurables.getOrPut(frameworkProvider.frameworkType) { frameworkProvider.createConfigurable(frameworkSupportModel) }

            // select the framework
            val configurable = getOrCreateConfigurable(provider)
            nodes.getValue(provider.frameworkType).isChecked = true
            configurable.onFrameworkSelectionChanged(true)
            configurable.createLibraryDescription()

            // add the support
            WriteCommandAction.writeCommandAction(project).run<RuntimeException> {
                val root = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(contentRootPath)!!
                PsiTestUtil.addContentRoot(module, root)
                val model = ModuleRootManager.getInstance(module).modifiableModel
                try {
                    val selectedConfigurables = ArrayList<FrameworkSupportConfigurable>()
                    val modelsProvider = IdeaModifiableModelsProvider()
                    for (node in nodes.values) {
                        if (node.isChecked) {
                            val nodeConfigurable = getOrCreateConfigurable(node.userObject)
                            nodeConfigurable.addSupport(module, model, modelsProvider)
                            if (nodeConfigurable is OldFrameworkSupportProviderWrapper.FrameworkSupportConfigurableWrapper) {
                                selectedConfigurables.add(nodeConfigurable.configurable)
                            }
                        }
                    }
                    for (communicator in FrameworkSupportCommunicator.EP_NAME.extensions) {
                        communicator.onFrameworkSupportAdded(module, model, selectedConfigurables, frameworkSupportModel)
                    }
                } finally {
                    model.commit()
                }
                for (nodeConfigurable in configurables.values) {
                    Disposer.dispose(nodeConfigurable)
                }
            }
        }

        with(KotlinCommonCompilerArgumentsHolder.getInstance(module.project).settings) {
            assertEquals(VersionView.LatestStable, languageVersionView)
            assertEquals(VersionView.LatestStable, apiVersionView)
        }
    }

    @Test
    fun testJvm(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        doTest(JavaFrameworkSupportProvider())
    }

    companion object {
        private val projectFixture = projectFixture(openAfterCreation = true)
        private val moduleFixture = projectFixture.moduleFixture(moduleType = JavaModuleType.getModuleType().id)
    }
}
