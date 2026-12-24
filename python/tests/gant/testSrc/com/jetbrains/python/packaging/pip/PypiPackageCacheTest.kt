package com.jetbrains.python.packaging.pip

import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Components
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.service
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.RegistryKey
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.registerServiceInstance
import com.intellij.util.io.write
import com.jetbrains.python.Result
import com.jetbrains.python.getOrThrow
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.Mockito
import java.nio.file.attribute.FileTime
import java.time.Duration
import java.time.Instant
import kotlin.io.path.setLastModifiedTime
import kotlin.time.Duration.Companion.minutes

@TestApplication
@RegistryKey(key = "disable.python.cache.memory.mapping", value = "true")
@Subsystems.PackagingRequirements
@Components.Pip
@Layers.Functional
class PypiPackageCacheTest {
  @Test
  fun testCacheShouldNotBeUpdatedIfLocalStorageIsntExpired(): Unit = timeoutRunBlocking(1.minutes) {
    withLocalStoredPackages(listOf("c-pkg", "a-pkg", "b-pkg"), Instant.now())
    withPypiLoaderThrowingError()
    val cache = PyPiPackageCache()
    cache.reload().orThrow()
    assertThat(cache.search("").pages[0].contents().getOrThrow().toList()).contains("c-pkg", "a-pkg", "b-pkg")
  }

  @Test
  fun testAnswerBeforeLoadIsNotKept(): Unit = timeoutRunBlocking(1.minutes) {
    withLocalStoredPackages(listOf("a-pkg"), Instant.now())
    withPypiLoaderThrowingError()
    val cache = PyPiPackageCache()
    assertThat(cache.contains("a-pkg")).isFalse()
    assertThat(cache.search("a").total).isZero()
    cache.reload().orThrow()
    assertThat(cache.contains("a-pkg")).isTrue()
    assertThat(cache.search("a").total).isEqualTo(1)
  }

  @Test
  fun testCacheShouldBeUpdatedIfLocalStorageIsExpired(): Unit = timeoutRunBlocking(1.minutes) {
    withLocalStoredPackages(listOf("a-pkg"), Instant.now().minus(Duration.ofDays(2)))
    withPypiPackages(listOf("c-pkg", "b-pkg", "a-pkg"))
    val cache = PyPiPackageCache()
    cache.reload().orThrow()
    assertThat(cache.search("").pages[0].contents().getOrThrow().toList()).contains("c-pkg", "a-pkg", "b-pkg")
  }

  @Test
  fun testBrokenLocalStorageShouldBeGracefullyHandled(): Unit = timeoutRunBlocking(1.minutes) {
    withBrokenLocalStorage()
    withPypiPackages(listOf("c-pkg", "b-pkg", "a-pkg"))
    val cache = PyPiPackageCache()
    cache.reload().orThrow()
    assertThat(cache.search("").pages[0].contents().getOrThrow().toList()).contains("c-pkg", "a-pkg", "b-pkg")
  }

  private fun withLocalStoredPackages(pypiPackages: List<String>, modifiedAt: Instant) {
    val filePath = service<PyPiPackageCache>().filePath
    filePath.write(
      buildString {
        for (pkg in pypiPackages.sorted()) {
          append(pkg)
          append('\n')
        }
      }
    )
    filePath.setLastModifiedTime(FileTime.from(modifiedAt))
  }

  private fun withBrokenLocalStorage() {
    val filePath = service<PyPiPackageCache>().filePath
    filePath.write("corrupted")
    filePath.setLastModifiedTime(FileTime.from(Instant.now()))
  }

  private suspend fun withPypiPackages(pypiPackages: List<String>) {
    val mock = Mockito.mock(PyPiPackageCache.PyPiPackageLoader::class.java)
    Mockito.`when`(mock.loadPackages()).thenReturn(Result.success(pypiPackages.toSet().associateWith { emptySet() }))
    ApplicationManager.getApplication().registerServiceInstance(
      PyPiPackageCache.PyPiPackageLoader::class.java,
      mock
    )
  }

  private suspend fun withPypiLoaderThrowingError() {
    val mock = Mockito.mock(PyPiPackageCache.PyPiPackageLoader::class.java)
    Mockito.`when`(mock.loadPackages()).thenAnswer { error("Should not be invoked") }
    ApplicationManager.getApplication().registerServiceInstance(
      PyPiPackageCache.PyPiPackageLoader::class.java,
      mock
    )
  }
}