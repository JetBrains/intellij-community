// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.project.impl

import com.intellij.ide.AppLifecycleListener
import com.intellij.ide.RecentProjectsManagerBase
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.project.ProjectCloseListener
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.junit5.fixture.testFixture
import org.jetbrains.annotations.TestOnly

/**
 * Subscribes the listeners of [RecentProjectsManagerBase] to the application message bus for the test.
 */
@TestOnly
internal fun recentProjectManagerListenerFixture(): TestFixture<Unit> = testFixture {
  val connection = ApplicationManager.getApplication().messageBus.simpleConnect()
  connection.subscribe(ProjectCloseListener.TOPIC, RecentProjectsManagerBase.MyProjectListener())
  connection.subscribe(AppLifecycleListener.TOPIC, RecentProjectsManagerBase.MyAppLifecycleListener())
  initialized(Unit) {
    connection.disconnect()
  }
}
