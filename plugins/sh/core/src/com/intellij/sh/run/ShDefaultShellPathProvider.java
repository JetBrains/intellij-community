package com.intellij.sh.run;

import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

@ApiStatus.Internal
public interface ShDefaultShellPathProvider {
  /**
   * @deprecated should be converted to suspend API (IJPL-191352)
   */
  @SuppressWarnings("DeprecatedIsStillUsed")
  @Deprecated
  @NotNull String getDefaultShell();

  /**
   * Returns the executable of the shell from {@link #getDefaultShell()}, without its startup arguments.
   * For {@code /bin/bash --login -i}, it is {@code /bin/bash}.
   * The path of an existing file stays whole, so it can contain spaces.
   * The method reads the file system.
   *
   * @return the executable, or {@code null} when the shell has no command
   */
  @Nullable String getDefaultShellExecutable();
}
