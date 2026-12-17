/*
 * Copyright 2000-2014 JetBrains s.r.o.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.jetbrains.python.parsing.console;

import com.intellij.openapi.util.Key;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiFile;
import com.intellij.testFramework.LightVirtualFile;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

public class PythonConsoleData {
  /** The console data of a console file, in the user data of its virtual file. */
  @ApiStatus.Internal
  public static final Key<PythonConsoleData> KEY = Key.create("python-console-data");

  private boolean myIPythonEnabled;
  private boolean myIPythonAutomagic = true;
  private final Set<String> myIPythonMagicCommands = new HashSet<>();
  private int myIndentSize = -1;

  public boolean isIPythonEnabled() {
    return myIPythonEnabled;
  }

  public void setIPythonEnabled(boolean IPythonEnabled) {
    myIPythonEnabled = IPythonEnabled;
  }

  public boolean isIPythonAutomagic() {
    return myIPythonAutomagic;
  }

  public void setIPythonAutomagic(boolean IPythonAutomagic) {
    myIPythonAutomagic = IPythonAutomagic;
  }

  public void setIPythonMagicCommands(List<String> IPythonMagicCommands) {
    myIPythonMagicCommands.clear();
    myIPythonMagicCommands.addAll(IPythonMagicCommands);
  }

  public boolean isMagicCommand(String command) {
    return myIPythonMagicCommands.contains(command);
  }

  public int getIndentSize() {
    return myIndentSize;
  }

  public void setIndentSize(int indentSize) {
    myIndentSize = indentSize;
  }

  /**
   * Returns the console data of {@code file}, or {@code null} when {@code file} is not a console file.
   * A copy of a console file has a {@link LightVirtualFile} whose original file holds the data.
   */
  @ApiStatus.Internal
  public static @Nullable PythonConsoleData of(@NotNull PsiFile file) {
    VirtualFile virtualFile = file.getViewProvider().getVirtualFile();
    if (virtualFile instanceof LightVirtualFile) {
      virtualFile = ((LightVirtualFile)virtualFile).getOriginalFile();
    }
    return virtualFile == null ? null : virtualFile.getUserData(KEY);
  }

  /**
   * Whether {@code file} is a console file or a copy of one.
   * The virtual file of a console holds the data, and a copy of the console for a reparse finds it with {@link #of}.
   */
  @ApiStatus.Internal
  public static boolean isConsole(@NotNull PsiFile file) {
    return file.getViewProvider().getVirtualFile().getUserData(KEY) != null || of(file) != null;
  }
}
