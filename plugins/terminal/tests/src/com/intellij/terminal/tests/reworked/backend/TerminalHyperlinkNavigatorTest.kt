// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.terminal.tests.reworked.backend

import com.intellij.execution.filters.FileHyperlinkInfoBase
import com.intellij.openapi.Disposable
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.backend.navigation.NavigationRequest
import com.intellij.platform.eel.provider.getEelDescriptor
import com.intellij.platform.ide.navigation.NavigationOptions
import com.intellij.platform.ide.navigation.NavigationService
import com.intellij.platform.testFramework.junit5.eel.params.api.EelHolder
import com.intellij.pom.Navigatable
import com.intellij.terminal.tests.eel.TerminalTestApplicationWithEel
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.moduleFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.sourceRootFixture
import com.intellij.testFramework.replaceService
import kotlinx.coroutines.Dispatchers
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.plugins.terminal.hyperlinks.TerminalHyperlinkNavigator
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedClass
import java.util.concurrent.CompletableFuture

@TerminalTestApplicationWithEel
@ParameterizedClass
internal class TerminalHyperlinkNavigatorTest(private val eelHolder: EelHolder) {
  private val testProject = projectFixture()
  private val testModule = testProject.moduleFixture()
  private val sourceRoot = testModule.sourceRootFixture()

  private val project get() = testProject.get()

  @Test
  fun `directory hyperlink info base uses async file navigation`(@TestDisposable disposable: Disposable): Unit = timeoutRunBlocking(context = Dispatchers.Default) {
    assertThat(project.getEelDescriptor()).isEqualTo(eelHolder.eel.descriptor)
    val navigationService = RecordingNavigationService()
    project.replaceService(NavigationService::class.java, navigationService, disposable)
    val hyperlinkInfo = SyncFailingFileHyperlinkInfo(project, sourceRoot.get().virtualFile)

    TerminalHyperlinkNavigator.navigate(project, hyperlinkInfo, mouseEvent = null)

    assertThat(hyperlinkInfo.syncNavigateCalls).isZero()
    assertThat(navigationService.requestCalls).isEqualTo(1)
    assertThat(navigationService.navigatableCalls).isZero()
  }
}

private class SyncFailingFileHyperlinkInfo(project: Project, override val virtualFile: VirtualFile) :
  FileHyperlinkInfoBase(project, 0, 0) {
  var syncNavigateCalls: Int = 0
    private set

  override fun navigate(project: Project) {
    syncNavigateCalls++
    error("Sync navigation should not be used for terminal file hyperlinks")
  }
}

private class RecordingNavigationService : NavigationService {
  var requestCalls: Int = 0
    private set
  var navigatableCalls: Int = 0
    private set

  override fun requestNavigate(navigatable: Navigatable, options: NavigationOptions): CompletableFuture<Boolean> =
    error("Unexpected navigation submission")

  override fun requestNavigate(request: NavigationRequest, options: NavigationOptions): CompletableFuture<Boolean> =
    error("Unexpected navigation submission")

  override suspend fun navigate(request: NavigationRequest, options: NavigationOptions): Boolean {
    requestCalls++
    return true
  }

  override suspend fun navigate(
    requests: Collection<NavigationRequest>,
    options: NavigationOptions,
  ): Boolean {
    requestCalls += requests.size
    return requests.isNotEmpty()
  }

  override suspend fun navigate(navigatables: List<Navigatable>, options: NavigationOptions): Boolean {
    navigatableCalls++
    return true
  }
}
