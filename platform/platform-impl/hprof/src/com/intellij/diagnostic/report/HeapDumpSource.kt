// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.diagnostic.report

/** The origin of the heap dump that the analysis reads. */
internal enum class HeapDumpSource {
  /** The IDE captured the heap dump. */
  Ide,

  /** The JVM wrote the heap dump on an `OutOfMemoryError` because of `-XX:+HeapDumpOnOutOfMemoryError`. */
  JvmOnOutOfMemoryError,

  /** A user selected an existing heap dump file. */
  UserSelectedFile,
}
