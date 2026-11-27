package pkg;

// compile with `javac -g -parameters --release 8 ...`, then rename `qefault` to `default` in the class file
public class TestKeywordParameterNames {
  public int sum(int x, int qefault) {
    return x + qefault;
  }
}
