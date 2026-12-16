// "Replace with 'Map.ofEntries()'" "false"
import java.util.Map;

class X {
  Map<String, Integer> f(Map<String, Integer> map) {
    return map.of<caret>("a", 1, "b", 2, "c", 3, "d", 4, "e", 5, "f", 6, "g", 7, "h", 8, "i", 9, "j", 10, "k", 11);
  }
}
