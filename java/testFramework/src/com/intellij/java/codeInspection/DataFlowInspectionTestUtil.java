// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.codeInspection;

import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture;

public final class DataFlowInspectionTestUtil {
  public static void addJavaxNullabilityAnnotations(final JavaCodeInsightTestFixture fixture) {
    fixture.addClass("package javax.annotation.meta; public @interface TypeQualifierNickname {}");
    fixture.addClass("package javax.annotation.meta;" +
                     "public @interface TypeQualifierDefault { java.lang.annotation.ElementType[] value() default {};}");
    fixture.addClass("package javax.annotation.meta;" +
                     "public enum When { ALWAYS, UNKNOWN, MAYBE, NEVER }");

    fixture.addClass("""
                       package javax.annotation;
                       import javax.annotation.meta.*;
                       public @interface Nonnull {
                         When when() default When.ALWAYS;
                       }""");
    fixture.addClass("""
                       package javax.annotation;
                       import javax.annotation.meta.*;
                       @TypeQualifierNickname
                       @Nonnull(when = When.MAYBE)
                       public @interface CheckForNull {}""");
    fixture.addClass("""
                       package javax.annotation;
                       import javax.annotation.meta.*;
                       @TypeQualifierNickname
                       @Nonnull(when = When.UNKNOWN)
                       public @interface Nullable {}""");
  }
}
