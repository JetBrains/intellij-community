// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package fixtures;

import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;

/** A runtime-visible class annotation, as `@org.junit.platform.suite.api.Suite` is. */
@Retention(RetentionPolicy.RUNTIME)
public @interface Suite {
}
