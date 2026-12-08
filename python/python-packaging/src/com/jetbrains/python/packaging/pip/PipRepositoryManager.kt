// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.packaging.pip

import com.github.benmanes.caffeine.cache.Caffeine
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.debug
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.project.Project
import com.jetbrains.python.Result
import com.jetbrains.python.errorProcessing.PyResult
import com.jetbrains.python.getOrNull
import com.jetbrains.python.mapError
import com.jetbrains.python.packaging.cache.PythonSimpleRepositoryCacheService
import com.jetbrains.python.packaging.common.PythonPackageDetails
import com.jetbrains.python.packaging.management.PythonRepositoryManager.PythonRepositoryIOError
import com.jetbrains.python.packaging.repository.PyPackageRepositories
import com.jetbrains.python.packaging.repository.PyPackageRepository
import com.jetbrains.python.packaging.repository.PyPiPackageRepository
import com.jetbrains.python.packaging.repository.PythonRepositoryManagerBase
import org.jetbrains.annotations.ApiStatus
import java.time.Duration

@Service(Service.Level.PROJECT)
@ApiStatus.Internal
class PipRepositoryManager(override val project: Project) : PythonRepositoryManagerBase() {
  override val allRepositories: List<PyPackageRepository>
    get() = listOf(PyPiPackageRepository) + service<PythonSimpleRepositoryCacheService>().repositories

  private val packageDetailsCache =
    Caffeine.newBuilder()
      .maximumSize(200)
      .expireAfterWrite(Duration.ofHours(1))
      .build<Pair<String, PyPackageRepository>, PyResult<PythonPackageDetails>>()

  init {
    if (!shouldBeInitInstantly())
      initializationJob.start()
  }

  override suspend fun getPackageDetails(packageName: String, repository: PyPackageRepository?): PyResult<PythonPackageDetails> {
    val repository = repository ?: PyPiPackageRepository
    val cached = packageDetailsCache.getIfPresent(packageName to repository)

    if (cached != null) {
      return cached
    }

    return repository.buildPackageDetails(packageName)
      .also {
        packageDetailsCache.put(packageName to repository, it)
      }
  }

  override suspend fun initCaches(): Result<Unit, PythonRepositoryIOError> {
    if (PyPiPackageRepository.enabled) {
      service<PyPiPackageCache>()
        .reload()
        .mapError { PythonRepositoryIOError(it.message) }
        .getOr {
          return it
        }
    }

    val repositoryService = service<PyPackageRepositories>()
    val repositoryCache = service<PythonSimpleRepositoryCacheService>()

    if (repositoryService.repositories.isNotEmpty() && repositoryCache.isEmpty()) {
      repositoryCache
        .reloadAll()
        .mapError { PythonRepositoryIOError(it.message) }
        .getOr { return it }
    }

    logger.debug {
      val pypiSummary = if (PyPiPackageRepository.enabled) "${service<PyPiPackageCache>().size} packages" else "PyPI disabled"
      "Pip repository cache initialized with $pypiSummary and ${repositoryCache.repositories.size} repositories"
    }

    return Result.Success(Unit)
  }

  override suspend fun refreshCaches(): Result<Unit, PythonRepositoryIOError> {
    if (PyPiPackageRepository.enabled) {
      service<PyPiPackageCache>()
        .reload()
        .mapError { PythonRepositoryIOError(it.message) }
        .getOr { return it }
    }

    return refreshAddedCaches()
  }

  suspend fun refreshAddedCaches(): Result<Unit, PythonRepositoryIOError> =
    service<PythonSimpleRepositoryCacheService>().reloadAll()

  override suspend fun getVersions(packageName: String, repository: PyPackageRepository?): List<String>? {
    return getPackageDetails(packageName, repository).getOrNull()?.availableVersions
  }

  companion object {
    private val logger = logger<PipRepositoryManager>()
    fun getInstance(project: Project): PipRepositoryManager = project.service()
  }
}