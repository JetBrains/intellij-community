// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package de.plushnikov.intellij.plugin.logging

import com.intellij.lang.logging.JvmLogger
import com.siyeh.ig.psiutils.JavaLoggingUtils


class LombokSlf4jLogger : JvmLogger by JvmLoggerAnnotationDelegate(
  JavaLoggingUtils.SLF4J,
  LombokLoggingUtils.ID_LOMBOK_SLF_4_J,
  LombokLoggingUtils.SLF4J_ANNOTATION,
  700
) {
  override fun toString(): String = id
}