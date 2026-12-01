// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package de.plushnikov.intellij.plugin.logging

import com.intellij.lang.logging.JvmLogger
import com.siyeh.ig.psiutils.JavaLoggingUtils


class LombokLog4jLogger : JvmLogger by JvmLoggerAnnotationDelegate(
  JavaLoggingUtils.LOG4J,
  LombokLoggingUtils.ID_LOMBOK_LOG_4_J,
  LombokLoggingUtils.LOG4J_ANNOTATION,
  400
) {
  override fun toString(): String = id
}