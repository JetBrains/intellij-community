// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:Suppress("UndesirableClassUsage")

package com.intellij.ui

import com.intellij.ui.scale.paint.ImageComparator
import com.intellij.ui.scale.paint.ImageComparator.AASmootherComparator
import com.intellij.ui.svg.SvgCacheClassifier
import com.intellij.ui.svg.SvgCacheManager
import com.intellij.ui.svg.createIconCacheKey
import com.intellij.util.ArrayUtilRt
import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Disabled
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.awt.Color
import java.awt.image.BufferedImage
import java.nio.file.Path

@Disabled("AT-4013")
class SVGLoaderCacheTest {
  @Test
  fun noEntry(@TempDir dir: Path) = runBlocking {
    val cache = createCache(dir)
    try {
      assertThat(cache.loadFromCache(longArrayOf(42, 123), isPrecomputed = false)).isNull()
    }
    finally {
      cache.close()
    }
  }

  @Test
  fun saveAndLoad(@TempDir dir: Path) = runBlocking {
    var cache = createCache(dir)
    try {
      val i = BufferedImage(10, 10, BufferedImage.TYPE_INT_ARGB)
      i.setRGB(0, 0, 0xff00ff)
      i.setRGB(0, 1, 0x00ff00)
      val imageBytes = byteArrayOf(1, 2, 3)
      val colorPatcherDigest = ArrayUtilRt.EMPTY_LONG_ARRAY
      val svgCacheClassifier = SvgCacheClassifier(1f)
      cache.storeLoadedImage(createIconCacheKey(imageBytes = imageBytes, compoundKey = svgCacheClassifier, colorPatcherDigest = colorPatcherDigest), i, false)
      cache.close()
      cache = createCache(dir)
      val copy = cache.loadFromCache(createIconCacheKey(imageBytes = imageBytes, colorPatcherDigest = colorPatcherDigest, compoundKey = svgCacheClassifier), isPrecomputed = false)!!
      assertThat(copy.width).isEqualTo(10)
      assertThat(copy.height).isEqualTo(10)
      ImageComparator.compareAndAssert(AASmootherComparator(0.1, 0.1, Color(0, 0, 0, 0)), i, copy, null)
      assertThat(cache.loadFromCache((createIconCacheKey(imageBytes, SvgCacheClassifier(1f, false, false), longArrayOf(123))), isPrecomputed = false)).isNull()
      assertThat(cache.loadFromCache(createIconCacheKey(byteArrayOf(6, 7), SvgCacheClassifier(1f, false, false), colorPatcherDigest), isPrecomputed = false)).isNull()
      assertThat(cache.loadFromCache(createIconCacheKey(imageBytes, SvgCacheClassifier(2f, false, false), colorPatcherDigest), isPrecomputed = false)).isNull()
    }
    finally {
      cache.close()
    }
  }

  @Test
  fun saveAndLoadAbgrImage(@TempDir dir: Path) = runBlocking<Unit> {
    var cache = createCache(dir)
    try {
      val i = BufferedImage(2, 1, BufferedImage.TYPE_4BYTE_ABGR)
      i.setRGB(0, 0, 0xff112233.toInt())
      val key = createIconCacheKey(imageBytes = byteArrayOf(1, 2, 3), compoundKey = SvgCacheClassifier(1f), colorPatcherDigest = null)
      cache.storeLoadedImage(key, i, false)
      cache.close()
      cache = createCache(dir)
      val copy = cache.loadFromCache(key, isPrecomputed = false)!!
      assertThat(copy.type).isEqualTo(BufferedImage.TYPE_INT_ARGB)
      assertThat(copy.getRGB(0, 0)).isEqualTo(0xff112233.toInt())
      assertThat(copy.getRGB(1, 0)).isEqualTo(0)
    }
    finally {
      cache.close()
    }
  }
}

private suspend fun createCache(dir: Path): SvgCacheManager {
  return SvgCacheManager.createSvgCacheManager(dir.resolve("db.db"))!!
}

