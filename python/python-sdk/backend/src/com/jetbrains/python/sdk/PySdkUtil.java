// Copyright 2000-2019 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.jetbrains.python.sdk;

import com.intellij.openapi.projectRoots.Sdk;
import com.jetbrains.python.psi.LanguageLevel;
import com.jetbrains.python.sdk.flavors.PythonSdkFlavor;
import com.jetbrains.python.sdk.legacy.PythonSdkUtil;
import kotlin.coroutines.Continuation;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.nio.file.Path;


/**
 * <strong>DO NOT USE THIS CLASS</strong>. Use {@link com.intellij.python.community.execService.ExecService}
 * A more flexible cousin of SdkVersionUtil.
 * Needs not to be instantiated and only holds static methods.
 *
 * @deprecated Use {@link com.intellij.python.community.execService.ExecService}
 */
@Deprecated(forRemoval = true)
@ApiStatus.Internal
public final class PySdkUtil {

  public static final String PATH_ENV_VARIABLE = "PATH";

  private PySdkUtil() {
    // explicitly none
  }

  /**
   * @deprecated use {@link PythonInterpreterKt#getVersion(PythonInterpreter, Continuation)}
   * or {@link com.intellij.python.community.execService.python.ApiKt#validatePythonAndGetInfo(Path, Continuation)}
   */
  @Deprecated(forRemoval = true)
  public static @NotNull LanguageLevel getLanguageLevelForSdk(@Nullable Sdk sdk) {
    if (sdk != null && PythonSdkUtil.isPythonSdk(sdk)) {
      final PythonSdkFlavor<?> flavor = PythonSdkFlavor.getFlavor(sdk);
      if (flavor != null) {
        return flavor.getLanguageLevel(sdk);
      }
      String versionString = sdk.getVersionString();
      if (versionString != null) {
        return LanguageLevel.fromPythonVersion(sdk.getVersionString());
      }
    }
    return LanguageLevel.getDefault();
  }
}
