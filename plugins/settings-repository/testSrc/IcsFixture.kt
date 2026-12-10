// Copyright 2000-2021 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package org.jetbrains.settingsRepository.test

import com.intellij.configurationStore.TestScheme
import com.intellij.configurationStore.TestSchemeProcessor
import com.intellij.configurationStore.schemeManager.SchemeManagerFactoryBase
import com.intellij.configurationStore.schemeManager.SchemeManagerImpl
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.junit5.fixture.testFixture
import com.intellij.testFramework.refreshVfs
import com.intellij.util.io.write
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import org.eclipse.jgit.lib.Repository
import org.jetbrains.settingsRepository.IcsManager
import org.jetbrains.settingsRepository.git.AddLoadedFile
import org.jetbrains.settingsRepository.git.DeleteFile
import org.jetbrains.settingsRepository.git.buildRepository
import org.jetbrains.settingsRepository.git.edit
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.EmptyCoroutineContext

fun Repository.add(path: String, data: String) = add(path, data.toByteArray())

fun Repository.add(path: String, data: ByteArray): Repository {
  workTreePath.resolve(path).write(data)
  edit(AddLoadedFile(path, data))
  return this
}

fun Repository.delete(path: String): Repository {
  edit(DeleteFile(path))
  return this
}

val Repository.workTreePath: Path
  get() = workTree.toPath()

const val SAMPLE_FILE_NAME = "file.xml"
const val SAMPLE_FILE_CONTENT = """<application>
  <component name="Encoding" default_encoding="UTF-8" />
</application>"""

internal const val dirName = "keymaps"

private val pathCounter = AtomicInteger()

fun Path.newPath(fileName: String? = null, refreshVfs: Boolean = false): Path {
  val path = resolve("${fileName ?: "path"}_${pathCounter.incrementAndGet()}")
  if (refreshVfs) {
    path.refreshVfs()
  }
  return path
}

class IcsFixture(tempDir: Path, private val createAndActivateRepository: Boolean) : AutoCloseable {
  private val coroutineScope = CoroutineScope(EmptyCoroutineContext)

  val configDir = lazy { tempDir.newPath() }

  private val settingsRepositoryDir: Path
    get() = configDir.value.resolve("settingsRepository")

  val repositoryDir: Path
    get() = settingsRepositoryDir.resolve("repository")

  val icsManager by lazy(LazyThreadSafetyMode.NONE) {
    val icsManager = IcsManager(dir = settingsRepositoryDir,
                                coroutineScope = coroutineScope,
                                schemeManagerFactory = lazy { SchemeManagerFactoryBase.TestSchemeManagerFactory(repositoryDir) })

    if (createAndActivateRepository) {
      icsManager.repositoryManager.createRepositoryIfNeeded()
      icsManager.isRepositoryActive = true
    }
    icsManager
  }

  val provider by lazy(LazyThreadSafetyMode.NONE) { icsManager.IcsStreamProvider() }

  fun createSchemeManager(dirPath: String): SchemeManagerImpl<TestScheme, TestScheme> {
    @Suppress("UNCHECKED_CAST")
    return icsManager.schemeManagerFactory.value.create(dirPath, TestSchemeProcessor(), streamProvider = provider) as SchemeManagerImpl<TestScheme, TestScheme>
  }

  override fun close() {
    coroutineScope.cancel()
  }
}

fun icsFixture(tempDir: TestFixture<Path>, createAndActivateRepository: Boolean = true): TestFixture<IcsFixture> = testFixture {
  val fixture = IcsFixture(tempDir.init(), createAndActivateRepository)
  initialized(fixture) {
    fixture.close()
  }
}

fun Path.createRepository(directoryName: String? = null) = createGitRepository(newPath(directoryName))

private fun createGitRepository(dir: Path): Repository {
  val repository = buildRepository(workTree = dir)
  repository.create()
  return repository
}
