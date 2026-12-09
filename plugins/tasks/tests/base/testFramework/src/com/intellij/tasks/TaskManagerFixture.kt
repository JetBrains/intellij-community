// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:JvmName("TaskManagerFixture")

package com.intellij.tasks

import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Couple
import com.intellij.tasks.impl.TaskManagerImpl
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.junit5.fixture.testFixture
import com.intellij.util.ReflectionUtil
import org.apache.commons.httpclient.MultiThreadedHttpConnectionManager
import org.jetbrains.annotations.TestOnly
import java.text.SimpleDateFormat
import java.util.TimeZone

/**
 * The JUnit 6 replacement of [TaskManagerTestCase].
 *
 * Gives the [TaskManagerImpl] of the project of [projectFixture].
 * Before and after each test, the fixture resets the task manager to the default task and no repositories.
 * After each test, it also stops the connection threads of the Apache Commons HTTP client.
 *
 * Declare [projectFixture] as a static field, so that all tests of the class use one project.
 * The JUnit 3 base ran each test on the EDT. The tests of this fixture run off the EDT.
 */
@TestOnly
fun taskManagerFixture(projectFixture: TestFixture<Project>): TestFixture<TaskManagerImpl> = testFixture {
  val project = projectFixture.init()
  val taskManager = TaskManager.getManager(project) as TaskManagerImpl
  taskManager.prepareForNextTest()
  initialized(taskManager) {
    try {
      val thread = ReflectionUtil.getField(MultiThreadedHttpConnectionManager::class.java, null, Thread::class.java, "REFERENCE_QUEUE_THREAD")
      MultiThreadedHttpConnectionManager.shutdownAll()
      thread?.join()
    }
    finally {
      taskManager.prepareForNextTest()
    }
  }
}

/**
 * The UTC date format `yyyy-MM-dd HH:mm`, for unique names of the issues that a test creates on a server.
 */
@JvmField
val SHORT_TIMESTAMP_FORMAT: SimpleDateFormat = SimpleDateFormat("yyyy-MM-dd HH:mm").apply {
  timeZone = TimeZone.getTimeZone("UTC")
}

/**
 * @return semi-random duration for a work item in the range [1m, 4h 0m]
 */
@TestOnly
fun generateWorkItemDuration(): Couple<Int> {
  // semi-unique duration as timeSpend
  // should be no longer than 8 hours in total, because it's considered as one full day
  val minutes = (System.currentTimeMillis() % 240).toInt() + 1
  return Couple.of(minutes / 60, minutes % 60)
}
