// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:Suppress("JAVA_MODULE_DOES_NOT_EXPORT_PACKAGE")

package com.intellij.util.ui

import com.intellij.openapi.diagnostic.logger
import sun.awt.image.ImageDecoder
import sun.awt.image.InputStreamImageSource
import java.awt.image.ColorModel
import java.awt.image.ImageConsumer
import java.io.InputStream
import javax.imageio.ImageIO
import javax.imageio.stream.MemoryCacheImageInputStream

private val LOG = logger<ImageIoImageDecoder>()

/**
 * Decodes the first frame of an image with [ImageIO].
 * An image that no [ImageIO] reader supports completes with [ImageConsumer.IMAGEERROR].
 */
internal class ImageIoImageDecoder(src: InputStreamImageSource, private val stream: InputStream) : ImageDecoder(src, stream) {
  override fun produceImage() {
    try {
      // ImageIO.read(InputStream) can cache the stream in a temporary file
      val image = ImageIO.read(MemoryCacheImageInputStream(stream))
      if (image == null) {
        imageComplete(ImageConsumer.IMAGEERROR, true)
        return
      }

      val width = image.width
      val height = image.height
      val colorModel = ColorModel.getRGBdefault()
      setDimensions(width, height)
      setColorModel(colorModel)
      setHints(ImageConsumer.TOPDOWNLEFTRIGHT or ImageConsumer.COMPLETESCANLINES or ImageConsumer.SINGLEPASS or ImageConsumer.SINGLEFRAME)
      setPixels(0, 0, width, height, colorModel, image.getRGB(0, 0, width, height, null, 0, width), 0, width)
      imageComplete(ImageConsumer.STATICIMAGEDONE, true)
    }
    catch (e: Exception) {
      // InputStreamImageSource prints the stack trace of an exception that a decoder throws
      LOG.debug("Cannot decode the image with ImageIO", e)
      if (!aborted) {
        imageComplete(ImageConsumer.IMAGEERROR, true)
      }
    }
    finally {
      try {
        close()
      }
      catch (_: Throwable) {
      }
    }
  }
}
