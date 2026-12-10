// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.workspace.storage.tests.metadata.serialization

import com.intellij.platform.workspace.storage.EntityStorage
import com.intellij.platform.workspace.storage.impl.ClassToIntConverter
import com.intellij.platform.workspace.storage.impl.ImmutableEntityStorageImpl
import com.intellij.platform.workspace.storage.impl.assertConsistency
import com.intellij.platform.workspace.storage.impl.serialization.EntityStorageSerializerImpl
import com.intellij.platform.workspace.storage.metadata.diff.fqnsComparator
import com.intellij.platform.workspace.storage.metadata.diff.replaceMetadataTypesFqnComparator
import com.intellij.platform.workspace.storage.metadata.resolver.TypeMetadataResolver
import com.intellij.platform.workspace.storage.tests.metadata.serialization.service.TestClassToIntConverter
import com.intellij.platform.workspace.storage.tests.metadata.serialization.service.TestTypeMetadataResolver
import com.intellij.platform.workspace.storage.url.VirtualFileUrlManager
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.junit5.fixture.testFixture
import java.nio.file.Files

/**
 * Replaces the [ClassToIntConverter], the [TypeMetadataResolver] and the metadata types FQN comparator with the test versions
 * for the duration of a test, and restores the original ones after the test.
 * The test versions map the `cacheVersion` entity classes to the `currentVersion` entity classes.
 */
internal fun metadataSerializationFixture(): TestFixture<MetadataSerializationFixture> = testFixture {
  val classToIntConverter = ClassToIntConverter.getInstance()
  val typeMetadataResolver = TypeMetadataResolver.getInstance()
  val metadataTypesFqnComparator = fqnsComparator

  ClassToIntConverter.replaceClassToIntConverter(TestClassToIntConverter(classToIntConverter))
  TypeMetadataResolver.replaceTypeMetadataResolver(TestTypeMetadataResolver(typeMetadataResolver))
  replaceMetadataTypesFqnComparator { cache, current -> cache.replaceCacheVersion() == current }

  initialized(MetadataSerializationFixture()) {
    ClassToIntConverter.replaceClassToIntConverter(classToIntConverter)
    TypeMetadataResolver.replaceTypeMetadataResolver(typeMetadataResolver)
    replaceMetadataTypesFqnComparator(metadataTypesFqnComparator)
  }
}

internal class MetadataSerializationFixture {
  /**
   * Serializes [storage] to a temporary file and returns the metadata diff between the serialized cache and the current entity classes.
   */
  fun calculateCacheDiff(storage: EntityStorage, virtualFileManager: VirtualFileUrlManager): String {
    deserialization = false
    storage as ImmutableEntityStorageImpl
    storage.assertConsistency()

    val serializer = EntityStorageSerializerImpl(MetadataDiffTestResolver, virtualFileManager, ijBuildVersion = "")

    val file = Files.createTempFile("", "")
    try {
      serializer.serializeCache(file, storage)

      deserialization = true
      return serializer.calculateCacheDiff(file)
    }
    finally {
      Files.deleteIfExists(file)
    }
  }
}
