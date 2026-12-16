// "Replace with 'Map.ofEntries()'" "false"
class X {
  static void of(int i) {}

  void f() {
    of<caret>("a", 1, "b", 2, "c", 3, "d", 4, "e", 5, "f", 6, "g", 7, "h", 8, "i", 9, "j", 10, "k", 11);
  }
}
