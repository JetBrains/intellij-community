// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.packaging.management

import com.intellij.openapi.project.Project
import com.jetbrains.python.Result
import com.jetbrains.python.errorProcessing.PyResult
import com.intellij.python.requirements.PyPackageVersion
import com.jetbrains.python.packaging.PyRequirement
import com.jetbrains.python.packaging.cache.PythonPackageSearchResult
import com.jetbrains.python.packaging.cache.impl.InMemorySearchPage
import com.jetbrains.python.packaging.common.PythonPackageDetails
import com.jetbrains.python.packaging.common.PythonRepositoryPackageSpecification
import com.jetbrains.python.packaging.management.PythonRepositoryManager.PythonRepositoryIOError
import com.jetbrains.python.packaging.repository.PyPiPackageRepository
import com.jetbrains.python.packaging.repository.PyPackageRepository
import org.jetbrains.annotations.TestOnly

@TestOnly
class TestPythonRepositoryManager(
  override val project: Project,
) : PythonRepositoryManager {

  private var packageNames: Set<String> = emptySet()
  private var packageDetails: PythonPackageDetails? = null

  private var packageVersions = mapOf<String, List<String>>()
  override suspend fun findPackageSpecification(
    requirement: PyRequirement,
    repository: PyPackageRepository?,
  ): PythonRepositoryPackageSpecification {
    return PythonRepositoryPackageSpecification(repository ?: PyPiPackageRepository, requirement)
  }


  fun withPackageNames(packageNames: List<String>): TestPythonRepositoryManager {
    this.packageNames = packageNames.toSet()
    return this
  }

  fun withPackageDetails(details: PythonPackageDetails?): TestPythonRepositoryManager {
    this.packageDetails = details
    return this
  }


  fun withRepoPackagesVersions(versions: Map<String, List<String>>): TestPythonRepositoryManager {
    this.packageVersions = versions
    return this
  }

  override val allRepositories: List<PyPackageRepository>
    get() = listOf(TestPackageRepository(packageNames))

  override suspend fun getPackageDetails(packageName: String, repository: PyPackageRepository?): PyResult<PythonPackageDetails> {
    return PyResult.success(checkNotNull(packageDetails))
  }


  override suspend fun refreshCaches(): Result<Unit, PythonRepositoryIOError> =
    Result.Success(Unit)

  override suspend fun initCaches(): Result<Unit, PythonRepositoryIOError> =
    Result.Success(Unit)

  override suspend fun getVersions(packageName: String, repository: PyPackageRepository?): List<String> {
    return packageDetails?.availableVersions?.toList()?.ifEmpty { null } ?: packageVersions[packageName].orEmpty()
  }

  override suspend fun getLatestVersion(packageName: String, repository: PyPackageRepository?): PyPackageVersion {
    TODO("Not yet implemented")
  }
}

/** A package repository that holds [packages]. */
@TestOnly
class TestPackageRepository(private val packages: Set<String>) : PyPackageRepository("test repository", null, null) {
  override suspend fun search(needle: String, pageSize: Int): PythonPackageSearchResult {
    return InMemorySearchPage.resultFromMatches(packages.toList(), pageSize)
  }

  override suspend fun hasPackage(name: String): Boolean = name in packages
}