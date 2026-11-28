// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.example;

/** A base class of another module with a test method that the plan cannot see. */
public abstract class OtherModuleBase {
  public void inheritedTest() {
  }
}
