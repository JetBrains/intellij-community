// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.util.indexing.dependencies

import com.intellij.openapi.Disposable
import com.intellij.openapi.components.service
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.LoggedErrorProcessor
import com.intellij.util.application
import org.junit.jupiter.api.Assertions
import java.io.File

internal fun WriteOnlyFileIndexingStampImpl(
  stamp: Long,
  forceCheckingForOutdatedIndexesUsingFileModCount: Boolean = false,
): FileIndexingStampImpl {
  return FileIndexingStampImpl(
    stamp,
    allowReadingExistingStamp = false,
    forceCheckingForOutdatedIndexesUsingFileModCount = forceCheckingForOutdatedIndexesUsingFileModCount,
  )
}

internal fun ReadWriteFileIndexingStampImpl(
  stamp: Long,
  forceCheckingForOutdatedIndexesUsingFileModCount: Boolean = false,
): FileIndexingStampImpl {
  return FileIndexingStampImpl(
    stamp,
    allowReadingExistingStamp = true,
    forceCheckingForOutdatedIndexesUsingFileModCount = forceCheckingForOutdatedIndexesUsingFileModCount,
  )
}

class TestFactories(private val tmpDir: File,
                    private val testDisposable: Disposable,
                    private val useApplication: Boolean) {

  val sharedAppService: AppIndexingDependenciesService by lazy {
    if (useApplication) {
      application.service<AppIndexingDependenciesService>()
    }
    else {
      newAppIndexingDependenciesService(nonExistingFile("appStorage"))
    }
  }

  fun newProjectIndexingDependenciesService(): ProjectIndexingDependenciesService {
    return newProjectIndexingDependenciesService(nonExistingFile(), sharedAppService)
  }

  fun newProjectIndexingDependenciesService(appService: AppIndexingDependenciesService): ProjectIndexingDependenciesService {
    return newProjectIndexingDependenciesService(nonExistingFile(), appService)
  }

  fun newProjectIndexingDependenciesService(file: File): ProjectIndexingDependenciesService {
    return newProjectIndexingDependenciesService(file, sharedAppService)
  }

  fun newProjectIndexingDependenciesService(file: File,
                                            appService: AppIndexingDependenciesService): ProjectIndexingDependenciesService {
    return throwLoggedErrors { ProjectIndexingDependenciesService(file.toPath(), appService) }.also {
      Disposer.register(testDisposable, it)
      Assertions.assertTrue(file.exists())
    }
  }

  fun newAppIndexingDependenciesService(): AppIndexingDependenciesService {
    return newAppIndexingDependenciesService(nonExistingFile())
  }

  fun newAppIndexingDependenciesService(file: File): AppIndexingDependenciesService {
    return throwLoggedErrors { AppIndexingDependenciesService(file.toPath()) }.also {
      Disposer.register(testDisposable, it)
      Assertions.assertTrue(file.exists())
    }
  }

  /**
   * Runs [block] and throws an [AssertionError] with the message of each error that [block] logs.
   * The JUnit 6 test logger only records a logged error, so without this the service goes on after the error.
   */
  private fun <T : Any> throwLoggedErrors(block: () -> T): T {
    lateinit var result: T
    LoggedErrorProcessor.executeWith<RuntimeException>(object : LoggedErrorProcessor() {
      override fun processError(category: String, message: String, details: Array<out String>, t: Throwable?): Set<Action> {
        throw AssertionError(message, t)
      }
    }) {
      result = block()
    }
    return result
  }

  fun nonExistingFile(s: String = "storage"): File {
    val file = tmpDir.resolve(s)
    Assertions.assertFalse(file.exists())
    return file
  }
}
