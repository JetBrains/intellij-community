// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.env.debug.tests;

import com.jetbrains.env.debug.tasks.PyUnitTestDebuggingTask;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

public class PythonExceptionDataTest {
  @Test
  public void testPythonExceptionDataClass() {
    PyUnitTestDebuggingTask.PythonExceptionData pythonExceptionModel = PyUnitTestDebuggingTask.PythonExceptionData.fromString(
      "(<class 'foo'>, AssertionError('bar is not baz'), <traceback object at 0x123456789>)");
    assertEquals("foo", pythonExceptionModel.getExceptionClass());
    assertEquals("bar is not baz", pythonExceptionModel.getErrorMessage());
    assertNull(PyUnitTestDebuggingTask.PythonExceptionData.fromString("foobar"));
  }
}
