// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.icons.rendering

import org.jetbrains.annotations.ApiStatus

/**
 * The logical size that an image is painted at: the device pixels divided by the screen density, before the rounding to
 * device pixels. It contains the IDE zoom.
 */
@ApiStatus.Internal
data class PaintedSize(val width: Double, val height: Double)
