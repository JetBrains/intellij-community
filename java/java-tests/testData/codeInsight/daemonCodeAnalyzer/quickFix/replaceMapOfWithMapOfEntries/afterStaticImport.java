// "Replace with 'Map.ofEntries()'" "true-preview"
import java.util.Map;

import static java.util.Map.of;

class X {
  Object f() {
    return Map.ofEntries(Map.entry("a", 1), Map.entry("b", 2), Map.entry("c", 3), Map.entry("d", 4), Map.entry("e", 5), Map.entry("f", 6), Map.entry("g", 7), Map.entry("h", 8), Map.entry("i", 9), Map.entry("j", 10), Map.entry("k", 11));
  }
}
