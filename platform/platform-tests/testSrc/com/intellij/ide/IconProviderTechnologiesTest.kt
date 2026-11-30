// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.extensions.DefaultPluginDescriptor
import com.intellij.openapi.extensions.PluginDescriptor
import com.intellij.openapi.extensions.PluginId
import com.intellij.openapi.extensions.TechnologyFilter
import com.intellij.openapi.fileTypes.PlainTextFileType
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiFileFactory
import com.intellij.testFramework.FakeTechnologyFilterBase
import com.intellij.testFramework.LightVirtualFile
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.registerOrReplaceServiceInstance
import com.intellij.ui.IconDeferrer
import com.intellij.util.PsiIconUtil
import com.intellij.util.ui.EmptyIcon
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import javax.swing.Icon

/** The icon providers that give an icon are the ones that apply to the project, see [TechnologyFilter]. */
@TestApplication
internal class IconProviderTechnologiesTest {
  companion object {
    private val projectFixture = projectFixture()
  }

  private val project: Project
    get() = projectFixture.get()

  private val iconModule = DefaultPluginDescriptor(PluginId.getId("technology.icon"), javaClass.classLoader)

  @Test
  fun `an icon provider of a module that does not apply to the project gives no icon`(@TestDisposable disposable: Disposable) {
    IconProvider.EXTENSION_POINT_NAME.point.registerExtension(MarkingIconProvider(), iconModule, disposable)
    val filter = installFilter(disposable)
    val psiFile = runReadAction {
      PsiFileFactory.getInstance(project).createFileFromText(MARKED_FILE_NAME, PlainTextFileType.INSTANCE, "text")
    }

    assertThat(psiIcon(psiFile)).isSameAs(MARKED_ICON)

    filter.changeApplicable(false)
    assertThat(psiIcon(psiFile)).isNotSameAs(MARKED_ICON)

    filter.changeApplicable(true)
    assertThat(psiIcon(psiFile)).isSameAs(MARKED_ICON)
  }

  @Test
  fun `a file icon provider of a module that does not apply to the project gives no icon`(@TestDisposable disposable: Disposable) {
    FileIconProvider.EP_NAME.point.registerExtension(MarkingFileIconProvider(), iconModule, disposable)
    val filter = installFilter(disposable)
    val file = LightVirtualFile(MARKED_FILE_NAME)

    assertThat(fileIcon(file, project)).isSameAs(MARKED_ICON)

    filter.changeApplicable(false)
    assertThat(fileIcon(file, project)).isNotSameAs(MARKED_ICON)
    // without a project, every provider applies
    assertThat(fileIcon(file, null)).isSameAs(MARKED_ICON)

    filter.changeApplicable(true)
    assertThat(fileIcon(file, project)).isSameAs(MARKED_ICON)
  }

  @Test
  fun `a file icon patcher of a module that does not apply to the project patches no icon`(@TestDisposable disposable: Disposable) {
    FileIconPatcher.EP_NAME.point.registerExtension(MarkingFileIconPatcher(), iconModule, disposable)
    val filter = installFilter(disposable)
    val file = LightVirtualFile(MARKED_FILE_NAME)
    val icon = EmptyIcon.create(5)

    assertThat(patchedIcon(icon, file, project)).isSameAs(MARKED_ICON)

    filter.changeApplicable(false)
    assertThat(patchedIcon(icon, file, project)).isSameAs(icon)
    // without a project, every patcher applies
    assertThat(patchedIcon(icon, file, null)).isSameAs(MARKED_ICON)

    filter.changeApplicable(true)
    assertThat(patchedIcon(icon, file, project)).isSameAs(MARKED_ICON)
  }

  @Test
  fun `a change of the technology filter clears the deferred icons`(@TestDisposable disposable: Disposable) {
    val filter = installFilter(disposable)
    val deferrer = IconDeferrer.getInstance()
    val key = Any()
    val deferred = deferrer.defer(EmptyIcon.ICON_16, key) { MARKED_ICON }
    assertThat(deferrer.defer(EmptyIcon.ICON_16, key) { MARKED_ICON }).isSameAs(deferred)

    filter.changeApplicable(false)
    assertThat(deferrer.defer(EmptyIcon.ICON_16, key) { MARKED_ICON }).isNotSameAs(deferred)
  }

  private fun psiIcon(element: PsiElement): Icon? = runReadAction { PsiIconUtil.getIconFromProviders(element, 0) }

  private fun fileIcon(file: VirtualFile, project: Project?): Icon? = runReadAction { FileIconUtil.getIconFromProviders(file, 0, project) }

  private fun patchedIcon(icon: Icon, file: VirtualFile, project: Project?): Icon {
    return runReadAction { FileIconUtil.patchIconByIconPatchers(icon, file, 0, project) }
  }

  private fun installFilter(disposable: Disposable): FakeFilter {
    val filter = FakeFilter(project, iconModule)
    ApplicationManager.getApplication().registerOrReplaceServiceInstance(TechnologyFilter::class.java, filter, disposable)
    return filter
  }
}

private const val MARKED_FILE_NAME = "marked-by-technology-test.txt"

private val MARKED_ICON: Icon = EmptyIcon.create(7)

/** Decides if [module] applies to [project]. Every other module applies. */
private class FakeFilter(private val project: Project, private val module: PluginDescriptor) : FakeTechnologyFilterBase() {
  @Volatile
  private var applicable = true

  override fun isRestricted(project: Project): Boolean = project === this.project

  override fun isApplicable(module: PluginDescriptor, project: Project): Boolean {
    return project !== this.project || module !== this.module || applicable
  }

  /** Changes the answer for [module] and tells the listeners, as the filter of a product does. */
  fun changeApplicable(value: Boolean) {
    applicable = value
    incModificationCount()
    ApplicationManager.getApplication().messageBus.syncPublisher(TechnologyFilter.TOPIC).applicabilityChanged(project)
  }
}

/** Gives [MARKED_ICON] to the file named [MARKED_FILE_NAME]. */
private class MarkingIconProvider : IconProvider() {
  override fun getIcon(element: PsiElement, flags: Int): Icon? {
    return if (element is PsiFile && element.name == MARKED_FILE_NAME) MARKED_ICON else null
  }
}

/** Gives [MARKED_ICON] to the file named [MARKED_FILE_NAME]. */
private class MarkingFileIconProvider : FileIconProvider {
  override fun getIcon(file: VirtualFile, flags: Int, project: Project?): Icon? {
    return if (file.name == MARKED_FILE_NAME) MARKED_ICON else null
  }
}

/** Replaces the icon of the file named [MARKED_FILE_NAME] with [MARKED_ICON]. */
private class MarkingFileIconPatcher : FileIconPatcher {
  override fun patchIcon(icon: Icon, file: VirtualFile, flags: Int, project: Project?): Icon {
    return if (file.name == MARKED_FILE_NAME) MARKED_ICON else icon
  }
}
