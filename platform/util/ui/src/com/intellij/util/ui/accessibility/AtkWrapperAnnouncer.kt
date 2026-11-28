// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.util.ui.accessibility

import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.util.SystemInfoRt
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.VisibleForTesting
import java.lang.reflect.Method
import javax.accessibility.Accessible
import javax.accessibility.AccessibleContext

private val LOG = logger<AtkWrapperAnnouncer>()

/**
 * Sends an announcement to the assistive technology through the Java ATK Wrapper.
 * The wrapper sends it as the AT-SPI event `object:announcement`.
 */
@ApiStatus.Internal
object AtkWrapperAnnouncer {
  private val announceMethod: Method? by lazy {
    findAnnounceMethod(ScreenReader.ATK_WRAPPER, ClassLoader.getSystemClassLoader())
  }

  /**
   * Returns true if the Java ATK Wrapper is in use and has the method that sends an announcement.
   */
  @JvmStatic
  fun isAvailable(): Boolean {
    return SystemInfoRt.isLinux &&
           isAtkWrapperRequested(System.getProperty(ScreenReader.ASSISTIVE_TECHNOLOGIES_PROPERTY)) &&
           announceMethod != null
  }

  /**
   * Sends [text] as an announcement that relates to [accessible]. Call this function on the event dispatch thread.
   *
   * @return true if the wrapper sent [text] to ATK
   */
  @JvmStatic
  fun announce(accessible: Accessible, text: String, interruptCurrentOutput: Boolean): Boolean {
    if (!isAvailable()) {
      return false
    }
    val method = announceMethod ?: return false
    return announce(method, accessible, text, interruptCurrentOutput)
  }

  /**
   * Returns true if [assistiveTechnologies] names the Java ATK Wrapper.
   * [assistiveTechnologies] is the value of the [ScreenReader.ASSISTIVE_TECHNOLOGIES_PROPERTY] system property.
   *
   * The JDK loads only the assistive technologies that this property names.
   * A call of the wrapper that the JDK did not load starts the ATK bridge.
   */
  @VisibleForTesting
  fun isAtkWrapperRequested(assistiveTechnologies: String?): Boolean {
    return assistiveTechnologies != null && assistiveTechnologies.split(',').any { it.trim() == ScreenReader.ATK_WRAPPER }
  }

  /**
   * Returns the `announce(AccessibleContext, String, boolean)` method of the wrapper class, or null if the class has no such method.
   * This function does not initialize the class.
   */
  @VisibleForTesting
  fun findAnnounceMethod(wrapperClassName: String, classLoader: ClassLoader): Method? {
    return try {
      Class.forName(wrapperClassName, false, classLoader)
        .getMethod("announce", AccessibleContext::class.java, String::class.java, Boolean::class.javaPrimitiveType)
    }
    catch (e: ReflectiveOperationException) {
      LOG.info("The Java ATK Wrapper cannot send an announcement: $e")
      null
    }
  }

  @VisibleForTesting
  fun announce(announceMethod: Method, accessible: Accessible, text: String, interruptCurrentOutput: Boolean): Boolean {
    val context = accessible.accessibleContext ?: return false
    return try {
      announceMethod.invoke(null, context, text, interruptCurrentOutput) == true
    }
    catch (e: ReflectiveOperationException) {
      LOG.warn("The Java ATK Wrapper failed to send an announcement", e)
      false
    }
  }
}
