// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.run;

import org.jetbrains.annotations.ApiStatus;

/**
 * A run configuration with the "Emulate terminal in output console" option. Its program runs in a PTY, so it sees an
 * interactive terminal, and its output shows in a terminal console.
 * <p>
 * The debugpy launch path reads the option here for every configuration that has it, the script one and the FastAPI one
 * alike (PY-93613).
 */
@ApiStatus.Internal
public interface PyEmulatedTerminalRunConfiguration {
  /** Whether this launch emulates the terminal. */
  boolean emulateTerminal();
}
