// Copyright 2000-2018 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.codeInspection.tests.kotlin;

import com.intellij.codeInspection.blockingCallsDetection.BlockingMethodInNonBlockingContextInspection;
import com.intellij.openapi.application.PathManager;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.File;

import static com.intellij.codeInspection.blockingCallsDetection.BlockingMethodInNonBlockingContextInspection.DEFAULT_BLOCKING_ANNOTATIONS;
import static com.intellij.codeInspection.blockingCallsDetection.BlockingMethodInNonBlockingContextInspection.DEFAULT_NONBLOCKING_ANNOTATIONS;
import static com.intellij.testFramework.JavaCodeInsightFixtureKt.javaModuleCodeInsightFixture;

@TestApplication
public class KotlinBlockingCallDetectionTest {
  private final TestFixture<JavaCodeInsightTestFixture> fixture =
    javaModuleCodeInsightFixture(PathManager.getHomePath().replace(File.separatorChar, '/'));

  @BeforeEach
  void setUp() {
    BlockingMethodInNonBlockingContextInspection myInspection = new BlockingMethodInNonBlockingContextInspection();
    myInspection.myBlockingAnnotations = DEFAULT_BLOCKING_ANNOTATIONS;
    myInspection.myNonBlockingAnnotations = DEFAULT_NONBLOCKING_ANNOTATIONS;
    fixture.get().enableInspections(myInspection);
  }

  @Test
  public void testKotlinAnnotationDetection() {
    JavaCodeInsightTestFixture myFixture = fixture.get();
    EdtTestUtil.runInEdtAndWait(() -> {
      myFixture.addClass("package org.jetbrains.annotations;\n" +
                         "public @interface Blocking {}");
      myFixture.addClass("package org.jetbrains.annotations;\n" +
                         "public @interface NonBlocking {}");
    });
    myFixture.addFileToProject("/TestKotlinAnnotationDetection.kt",
                               """
                                 import org.jetbrains.annotations.Blocking
                                 import org.jetbrains.annotations.NonBlocking
                                 @NonBlocking
                                 fun nonBlockingFunction() {
                                   <warning descr="Possibly blocking call in non-blocking context could lead to thread starvation">blockingFunction</warning>();
                                 }
                                 @Blocking
                                 fun blockingFunction() {}""");

    myFixture.testHighlighting(true, false, true, "TestKotlinAnnotationDetection.kt");
  }

  @Test
  public void testKotlinThrowsTypeDetection() {
    JavaCodeInsightTestFixture myFixture = fixture.get();
    EdtTestUtil.runInEdtAndWait(() -> {
      myFixture.addClass("package org.jetbrains.annotations;\n" +
                         "public @interface NonBlocking {}");
    });

    myFixture.configureByText("/TestKotlinThrowsTypeDetection.kt",
                              """
                                import org.jetbrains.annotations.NonBlocking
                                import java.net.URL
                                
                                @NonBlocking
                                fun nonBlockingFunction() {
                                  Thread.<warning descr="Possibly blocking call in non-blocking context could lead to thread starvation">sleep</warning>(111);
                                 \s
                                  URL("https://example.com")
                                }""");

    myFixture.checkHighlighting(true, false, true);
  }

  @Test
  public void testDelegatingConstructor() {
    JavaCodeInsightTestFixture myFixture = fixture.get();
    EdtTestUtil.runInEdtAndWait(() -> {
      myFixture.addClass("package org.jetbrains.annotations;\n" +
                         "public @interface Blocking {}");
      myFixture.addClass("package org.jetbrains.annotations;\n" +
                         "public @interface NonBlocking {}");

      myFixture.addClass("""
                             import org.jetbrains.annotations.*;

                             public class BlockingCtrClass {
                                @Blocking
                                BlockingCtrClass() {
                                }

                                public static class Intermediate extends BlockingCtrClass {}
                             }
                           """
      );
    });

    myFixture.configureByText("file.kt",
                              """
                                  import org.jetbrains.annotations.*
                                
                                  class NonBlockingCtrClass : BlockingCtrClass {
                                    @NonBlocking
                                    <warning descr="Possibly blocking call from implicit constructor call in non-blocking context could lead to thread starvation">constructor</warning>() {}
                                  }
                                
                                  class NonBlockingCtrClassWithIntermediate : BlockingCtrClass.Intermediate {
                                    @NonBlocking
                                    <warning descr="Possibly blocking call from implicit constructor call in non-blocking context could lead to thread starvation">constructor</warning>() {}
                                  }
                                
                                  class NonBlockingCtrClassExplicit @NonBlocking constructor() : <warning descr="Possibly blocking call in non-blocking context could lead to thread starvation">BlockingCtrClass</warning>()
                                
                                  class NonBlockingCtrClassExplicit2 : BlockingCtrClass {
                                    @NonBlocking
                                    constructor() : <warning descr="Possibly blocking call in non-blocking context could lead to thread starvation">super</warning>()
                                  }
                                
                                  open class KotlinBlockingCtr @Blocking constructor()
                                
                                  class NonBlockingCtr : KotlinBlockingCtr {
                                    @NonBlocking
                                    <warning descr="Possibly blocking call from implicit constructor call in non-blocking context could lead to thread starvation">constructor</warning>() {}
                                  }
                                """);

    myFixture.testHighlighting(true, false, true, "file.kt");
  }
}
