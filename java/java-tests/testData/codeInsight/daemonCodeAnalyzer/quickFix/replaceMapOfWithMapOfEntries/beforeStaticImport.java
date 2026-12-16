// "Replace with 'Map.ofEntries()'" "true-preview"
import static java.util.Map.of;

class X {
  Object f() {
    return of<caret>("a", 1, "b", 2, "c", 3, "d", 4, "e", 5, "f", 6, "g", 7, "h", 8, "i", 9, "j", 10, "k", 11);
  }
}
