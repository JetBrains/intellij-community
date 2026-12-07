// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.groovy.compiler;

import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.jetbrains.plugins.groovy.GroovyProjectDescriptors;
import org.jetbrains.plugins.groovy.TestLibrary;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.jetbrains.plugins.groovy.compiler.GroovyCompilerFixturesKt.grEclipseCompilerFixture;

@TestApplication
public class GrEclipse2421Test extends GroovyCompilerTest {
  @SuppressWarnings("unused")
  private final TestFixture<?> grEclipseFixture = grEclipseCompilerFixture(compilerFixture, "org.codehaus.groovy:groovy-eclipse-batch:2.4.21-01");

  @Override
  protected TestLibrary getGroovyLibrary() {
    return GroovyProjectDescriptors.LIB_GROOVY_2_4;
  }

  @Override
  protected List<String> chunkRebuildMessage(String builder) {
    return new ArrayList<>();
  }

  @Test
  @Override
  public void testHonorBytecodeVersion() {
    Assumptions.abort("Groovy-Eclipse 2.4 requires java 1.6 out which is missing");
  }
}
