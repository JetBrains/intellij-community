// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package fixtures;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import jdk.jfr.Event;
import jdk.jfr.Name;

/** No unit: a supertype of the JDK outside `java.` and `javax.` declares no test. */
class JdkHandler implements HttpHandler {
  @Override
  public void handle(HttpExchange exchange) {
  }
}

/** No unit: a superclass and a class annotation of the JDK outside `java.` and `javax.` make no test. */
@Name("fixtures.JdkEvent")
class JdkEvent extends Event {
}
