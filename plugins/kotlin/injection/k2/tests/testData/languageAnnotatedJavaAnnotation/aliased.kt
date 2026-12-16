// DEPENDENCY: JavaInjAnn.java
import JavaInjAnn as Alias

@Alias(kotlinValueAnn = "val v = 0", xmlValueAnn = "<tag>content</tag>", plainValue = "plain text")
fun usage() {}
