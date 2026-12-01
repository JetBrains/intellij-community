// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package de.plushnikov.intellij.plugin.logging

import com.intellij.lang.logging.JvmLogger
import com.siyeh.ig.psiutils.JavaLoggingUtils


class LombokApacheCommonsLogger : JvmLogger by JvmLoggerAnnotationDelegate(
  JavaLoggingUtils.COMMONS_LOGGING,
  LombokLoggingUtils.ID_LOMBOK_APACHE_COMMONS_LOGGING,
  LombokLoggingUtils.COMMONS_ANNOTATION,
  500
) {
  override fun toString(): String = id
}