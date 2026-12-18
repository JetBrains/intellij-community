// Copyright 2000-2021 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.sh.run;

import com.intellij.execution.actions.ConfigurationContext;
import com.intellij.execution.actions.LazyRunConfigurationProducer;
import com.intellij.execution.configurations.ConfigurationFactory;
import com.intellij.ide.TrustedFiles;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Pair;
import com.intellij.openapi.util.Ref;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.platform.eel.provider.EelNioBridgeServiceKt;
import com.intellij.psi.FileViewProvider;
import com.intellij.psi.MultiplePsiFilesPerDocumentFileViewProvider;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import com.intellij.sh.parser.ShShebangParserUtil;
import com.intellij.sh.psi.ShFile;
import com.intellij.testFramework.LightVirtualFile;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import static com.intellij.sh.parser.ShShebangParserUtil.parseInterpreterAndOptions;

final class ShRunConfigurationProducer extends LazyRunConfigurationProducer<ShRunConfiguration> {
  @Override
  public @NotNull ConfigurationFactory getConfigurationFactory() {
    return ShConfigurationType.getInstance();
  }

  @Override
  protected boolean setupConfigurationFromContext(@NotNull ShRunConfiguration configuration,
                                                  @NotNull ConfigurationContext context,
                                                  @NotNull Ref<PsiElement> sourceElement) {
    PsiFile psiFile = sourceElement.get().getContainingFile();
    if (!(psiFile instanceof ShFile) || !isRunnableScriptFile((ShFile)psiFile)) return false;
    VirtualFile virtualFile = psiFile.getVirtualFile();

    Pair<String, String> interpreter =
      getShellFileInterpreter(ShShebangParserUtil.getShebangExecutable((ShFile)psiFile), psiFile.getProject());
    configuration.setInterpreterPath(interpreter.first);
    configuration.setInterpreterOptions(interpreter.second);
    configuration.setScriptWorkingDirectory(virtualFile.getParent().getPath());
    configuration.setName(virtualFile.getPresentableName());
    configuration.setExecuteScriptFile(true);
    configuration.setScriptPath(virtualFile.getPath());
    return true;
  }

  /**
   * Tells if a configuration can run {@code file} as a script file.
   * The file must be a trusted file on disk and must not be a part of a file in another language.
   */
  static boolean isRunnableScriptFile(@NotNull ShFile file) {
    if (file.getViewProvider() instanceof MultiplePsiFilesPerDocumentFileViewProvider) return false;
    VirtualFile virtualFile = file.getVirtualFile();
    if (virtualFile == null || virtualFile instanceof LightVirtualFile) return false;
    return TrustedFiles.isTrusted(virtualFile, file.getProject());
  }

  /**
   * Tells if {@code configuration} runs the shell file of {@code context} in its parent directory.
   * If the file has a shebang, the interpreter and options must also match.
   */
  @Override
  public boolean isConfigurationFromContext(@NotNull ShRunConfiguration configuration, @NotNull ConfigurationContext context) {
    if (!configuration.isExecuteScriptFile()) return false;

    PsiElement psiLocation = context.getPsiLocation();
    if (psiLocation == null) return false;
    PsiFile psiFile = psiLocation.getContainingFile();
    if (!(psiFile instanceof ShFile shFile)) return false;
    FileViewProvider viewProvider = psiFile.getViewProvider();
    if (viewProvider instanceof MultiplePsiFilesPerDocumentFileViewProvider) return false;
    VirtualFile virtualFile = psiFile.getVirtualFile();
    if (virtualFile == null || !hasScriptFile(configuration, virtualFile)) return false;

    var shebang = ShShebangParserUtil.getShebangExecutable(shFile);
    if (shebang == null) return true;

    var interpreter = parseInterpreterAndOptions(shebang);
    return hasInterpreter(configuration, interpreter.first, interpreter.second);
  }

  /**
   * Gives the interpreter and its options of a shell file with the {@code shebang}.
   * The last word of the shebang is an option when it has no path separator.
   * A shell file without a shebang gets the default shell without the startup arguments of the terminal and without options.
   * The default shell can call the environment of the project.
   */
  static @NotNull Pair<String, String> getShellFileInterpreter(@Nullable String shebang, @NotNull Project project) {
    if (shebang == null) {
      return Pair.create(EelNioBridgeServiceKt.asNioPath(ShShellDetection.getDefaultShellPathBlocking(project)).toString(), "");
    }
    Pair<String, String> interpreter = parseInterpreterAndOptions(shebang);
    return Pair.create(interpreter.first.trim(), interpreter.second.trim());
  }

  /**
   * Tells if {@code configuration} has the interpreter {@code path} and the interpreter {@code options}.
   * The editor stores the text of its fields, so a Windows separator in the path must not matter.
   */
  static boolean hasInterpreter(@NotNull ShRunConfiguration configuration, @NotNull String path, @NotNull String options) {
    return FileUtil.pathsEqual(configuration.getInterpreterPath(), path.trim()) &&
           configuration.getInterpreterOptions().equals(options.trim());
  }

  /**
   * Tells if {@code configuration} runs {@code file} in the directory of the file.
   * The editor stores the text of its fields, so a Windows separator or a last slash must not matter.
   */
  static boolean hasScriptFile(@NotNull ShRunConfiguration configuration, @NotNull VirtualFile file) {
    VirtualFile directory = file.getParent();
    return directory != null &&
           FileUtil.pathsEqual(configuration.getScriptPath(), file.getPath()) &&
           FileUtil.pathsEqual(configuration.getScriptWorkingDirectory(), directory.getPath());
  }
}
