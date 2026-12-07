// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.groovy.compiler;

import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.jetbrains.plugins.groovy.GroovyProjectDescriptors;
import org.jetbrains.plugins.groovy.TestLibrary;

import java.util.ArrayList;
import java.util.List;

import static org.jetbrains.plugins.groovy.compiler.GroovyCompilerFixturesKt.grEclipseCompilerFixture;

@TestApplication
public class GrEclipse3020Test extends GroovyCompilerTest {
  @SuppressWarnings("unused")
  private final TestFixture<?> grEclipseFixture = grEclipseCompilerFixture(compilerFixture, "org.codehaus.groovy:groovy-eclipse-batch:3.0.20-02");

  @Override
  protected TestLibrary getGroovyLibrary() {
    return GroovyProjectDescriptors.LIB_GROOVY_3_0;
  }

  @Override
  protected List<String> chunkRebuildMessage(String builder) {
    return new ArrayList<>();
  }
}
