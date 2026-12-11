public class DoubleCommaRepro {
  static void accept(Class<String> first, int second) { }

  void test() {
    accept(String.class, <caret>);
  }
}