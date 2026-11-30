// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.jarRepository

import com.intellij.codeInsight.externalAnnotation.location.AnnotationsLocation
import com.intellij.openapi.application.runWriteActionAndWait
import com.intellij.openapi.roots.AnnotationOrderRootType
import com.intellij.openapi.roots.OrderRootType
import com.intellij.platform.backend.workspace.workspaceModel
import com.intellij.platform.workspace.storage.MutableEntityStorage
import com.intellij.platform.workspace.storage.instrumentation.EntityStorageInstrumentationApi
import com.intellij.platform.workspace.storage.instrumentation.MutableEntityStorageInstrumentation
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

@TestApplication
class ExternalAnnotationsRepositoryResolverTest {
  companion object {
    private val projectFixture = projectFixture()
  }

  private val lib by libraryTestFixture(projectFixture)

  private lateinit var annotationsRootType: OrderRootType

  @BeforeEach
  fun setUp() {
    annotationsRootType = AnnotationOrderRootType.getInstance()
  }

  @Test fun testAnnotationsResolution() {
    val resolver = ExternalAnnotationsRepositoryResolver()
    val library = lib.createLibrary()

    RemoteRepositoriesConfiguration.getInstance(lib.project).repositories = listOf(lib.mavenRepoDescription)

    MavenRepoFixture(lib.mavenRepo).apply {
      addAnnotationsArtifact(version = "1.0-an1")
      generateMavenMetadata("myGroup", "myArtifact")
    }

    val promise = resolver.resolveAsync(lib.project, library, "myGroup:myArtifact:1.0")
    val result = lib.getResult(promise)
    assertNotNull(result)
    result!!
    assertTrue(result.getFiles(annotationsRootType).isNotEmpty())
  }

  @Test fun testAnnotationsSyncResolution() {
    val resolver = ExternalAnnotationsRepositoryResolver()
    val library = lib.createLibrary()

    RemoteRepositoriesConfiguration.getInstance(lib.project).repositories = listOf(lib.mavenRepoDescription)

    MavenRepoFixture(lib.mavenRepo).apply {
      addAnnotationsArtifact(version = "1.0-an1")
      generateMavenMetadata("myGroup", "myArtifact")
    }

    resolver.resolve(lib.project, library, "myGroup:myArtifact:1.0")
    assertTrue(library.getFiles(annotationsRootType).isNotEmpty())
  }

  @Test fun testAnnotationsSyncResolutionUsingLocation() {
    val resolver = ExternalAnnotationsRepositoryResolver()
    val library = lib.createLibrary()

    MavenRepoFixture(lib.mavenRepo).apply {
      addAnnotationsArtifact(version = "1.0-an1")
      generateMavenMetadata("myGroup", "myArtifact")
    }

    resolver.resolve(lib.project, library, AnnotationsLocation("myGroup", "myArtifact", "1.0", lib.mavenRepoDescription.url))
    assertTrue(library.getFiles(annotationsRootType).isNotEmpty())
  }

  @Test fun testThirdPartyAnnotationsResolution() {
    val resolver = ExternalAnnotationsRepositoryResolver()
    val library = lib.createLibrary()

    RemoteRepositoriesConfiguration.getInstance(lib.project).repositories = listOf(lib.mavenRepoDescription)

    MavenRepoFixture(lib.mavenRepo).apply {
      addLibraryArtifact(version = "1.0")
      addAnnotationsArtifact(artifact = "myArtifact-annotations", version = "1.0")
      generateMavenMetadata("myGroup", "myArtifact")
      generateMavenMetadata("myGroup", "myArtifact-annotations")
    }

    resolver.resolve(lib.project, library, "myGroup:myArtifact:1.0")
    assertTrue(library.getFiles(annotationsRootType).isNotEmpty())
  }

  @Test fun testThirdPartyAnnotationsResolutionAsync() {
    val resolver = ExternalAnnotationsRepositoryResolver()
    val library = lib.createLibrary()

    RemoteRepositoriesConfiguration.getInstance(lib.project).repositories = listOf(lib.mavenRepoDescription)

    MavenRepoFixture(lib.mavenRepo).apply {
      addLibraryArtifact(version = "1.0")
      addAnnotationsArtifact(artifact = "myArtifact-annotations", version = "1.0")
      generateMavenMetadata("myGroup", "myArtifact")
      generateMavenMetadata("myGroup", "myArtifact-annotations")
    }

    val promise = resolver.resolveAsync(lib.project, library, "myGroup:myArtifact:1.0")
    val result = lib.getResult(promise)
    assertNotNull(result)
    result!!
    assertTrue(result.getFiles(annotationsRootType).isNotEmpty())
  }


  @Test fun `test select annotations artifact when newer library artifacts are available`() {
    val resolver = ExternalAnnotationsRepositoryResolver()
    val library = lib.createLibrary()

    RemoteRepositoriesConfiguration.getInstance(lib.project).repositories = listOf(lib.mavenRepoDescription)

    MavenRepoFixture(lib.mavenRepo).apply {
      addLibraryArtifact(version = "1.0")
      addAnnotationsArtifact(version = "1.0")
      addAnnotationsArtifact(version = "1.0-an1")
      addAnnotationsArtifact(artifact = "myArtifact-annotations", version = "1.0")
      addAnnotationsArtifact(artifact = "myArtifact-annotations", version = "1.0-an1")
      addLibraryArtifact(version = "1.1")
      generateMavenMetadata("myGroup", "myArtifact")
      generateMavenMetadata("myGroup", "myArtifact-annotations")
    }

    resolver.resolve(lib.project, library, "myGroup:myArtifact:1.1")
    assertTrue(library.getFiles(annotationsRootType).isNotEmpty(), "Annotations root is not attached to library")
  }


  @Test fun `test annotations resolution overrides existing roots`() {
    val resolver = ExternalAnnotationsRepositoryResolver()
    val library = lib.createLibrary()
    val modifiableModel = library.modifiableModel

    modifiableModel.addRoot("file:///fake.url", annotationsRootType)
    runWriteActionAndWait { modifiableModel.commit() }

    assertThat(library.getUrls(annotationsRootType).single())
      .endsWith("/fake.url")

    RemoteRepositoriesConfiguration.getInstance(lib.project).repositories = listOf(lib.mavenRepoDescription)

    MavenRepoFixture(lib.mavenRepo).apply {
      addAnnotationsArtifact(version = "1.0-an1")
      generateMavenMetadata("myGroup", "myArtifact")
    }

    resolver.resolve(lib.project, library, "myGroup:myArtifact:1.0")
    assertThat(library.getUrls(annotationsRootType).single())
      .endsWith("myGroup/myArtifact/1.0-an1/myArtifact-1.0-an1-annotations.zip!/")
  }


  @Test fun `test RootSetChanged should not be triggered resolving same artifact`() {
    val resolver = ExternalAnnotationsRepositoryResolver()
    val library = lib.createLibrary()
    var libraryRootsChangedCounter = 0
    library.rootProvider.addRootSetChangedListener {
      libraryRootsChangedCounter++
    }

    RemoteRepositoriesConfiguration.getInstance(lib.project).repositories = listOf(lib.mavenRepoDescription)

    MavenRepoFixture(lib.mavenRepo).apply {
      addAnnotationsArtifact(artifact = "myArtifact", version = "1.0")
      generateMavenMetadata("myGroup", "myArtifact")
    }

    resolver.resolve(lib.project, library, "myGroup:myArtifact:1.0")

    val modifiableModel = library.modifiableModel
    modifiableModel.addRoot("file:///fake.source", OrderRootType.SOURCES)
    runWriteActionAndWait { modifiableModel.commit() }

    resolver.resolve(lib.project, library, "myGroup:myArtifact:1.0")

    assertEquals(2, libraryRootsChangedCounter)
  }


  @Test fun `test annotations resolution using Workspace API`() {
    val resolver = ExternalAnnotationsRepositoryResolver()
    val library = lib.createLibrary()

    RemoteRepositoriesConfiguration.getInstance(lib.project).repositories = listOf(lib.mavenRepoDescription)

    MavenRepoFixture(lib.mavenRepo).apply {
      addAnnotationsArtifact(version = "1.0-an1")
      generateMavenMetadata("myGroup", "myArtifact")
    }

    val workspaceModel = lib.project.workspaceModel
    val diff = MutableEntityStorage.from(workspaceModel.currentSnapshot)
    resolver.resolve(lib.project, library, AnnotationsLocation("myGroup", "myArtifact", "1.0", lib.mavenRepoDescription.url), diff)
    runWriteActionAndWait { workspaceModel.updateProjectModel("applying changes after test") { it.applyChangesFrom(diff)} }
    assertTrue(library.getFiles(annotationsRootType).isNotEmpty())
  }

  @Test fun `test annotations resolution using Workspace API overrides existing roots`() {
    val resolver = ExternalAnnotationsRepositoryResolver()
    val library = lib.createLibrary()
    val modifiableModel = library.modifiableModel

    modifiableModel.addRoot("file:///fake.url", annotationsRootType)
    runWriteActionAndWait { modifiableModel.commit() }

    assertThat(library.getUrls(annotationsRootType).single())
      .endsWith("/fake.url")

    RemoteRepositoriesConfiguration.getInstance(lib.project).repositories = listOf(lib.mavenRepoDescription)

    MavenRepoFixture(lib.mavenRepo).apply {
      addAnnotationsArtifact(version = "1.0-an1")
      generateMavenMetadata("myGroup", "myArtifact")
    }

    val workspaceModel = lib.project.workspaceModel
    val diff = MutableEntityStorage.from(workspaceModel.currentSnapshot)
    resolver.resolve(lib.project, library,  AnnotationsLocation("myGroup", "myArtifact", "1.0", lib.mavenRepoDescription.url), diff)
    runWriteActionAndWait { workspaceModel.updateProjectModel("applying changes after test") { it.applyChangesFrom(diff)} }

    assertThat(library.getUrls(annotationsRootType).single())
      .endsWith("myGroup/myArtifact/1.0-an1/myArtifact-1.0-an1-annotations.zip!/")
  }


  @OptIn(EntityStorageInstrumentationApi::class)
  @Test fun `test RootSetChanged should not be triggered resolving same artifact using Workspace API`() {
    val resolver = ExternalAnnotationsRepositoryResolver()
    val library = lib.createLibrary()
    var libraryRootsChangedCounter = 0
    library.rootProvider.addRootSetChangedListener {
      libraryRootsChangedCounter++
    }

    RemoteRepositoriesConfiguration.getInstance(lib.project).repositories = listOf(lib.mavenRepoDescription)

    MavenRepoFixture(lib.mavenRepo).apply {
      addAnnotationsArtifact(artifact = "myArtifact", version = "1.0")
      generateMavenMetadata("myGroup", "myArtifact")
    }

    val workspaceModel = lib.project.workspaceModel
    val diff1= MutableEntityStorage.from(workspaceModel.currentSnapshot)
    resolver.resolve(lib.project, library, AnnotationsLocation("myGroup", "myArtifact", "1.0", lib.mavenRepoDescription.url), diff1)
    runWriteActionAndWait { workspaceModel.updateProjectModel("applying changes after test") { it.applyChangesFrom(diff1)} } // first write operation

    val modifiableModel = library.modifiableModel
    modifiableModel.addRoot("file:///fake.source", OrderRootType.SOURCES)
    runWriteActionAndWait { modifiableModel.commit() } // second write operation

    val diff2 = MutableEntityStorage.from(workspaceModel.currentSnapshot) as MutableEntityStorageInstrumentation
    resolver.resolve(lib.project, library, AnnotationsLocation("myGroup", "myArtifact", "1.0", lib.mavenRepoDescription.url), diff2)
    assertFalse(diff2.hasChanges())
    runWriteActionAndWait { workspaceModel.updateProjectModel("applying changes after test") { it.applyChangesFrom(diff2)} } // third write operation

    assertTrue(libraryRootsChangedCounter < 3, "Last library update should not cause root change events")
  }


}