import org.jetbrains.annotations.Contract;

public class MutabilityArrays {
  @Contract(pure = true)
  void process(int[] data) {
    <warning descr="Immutable object is modified">data[0]</warning> = 1;
    data[1] = 2;
  }

  @Contract(pure = true)
  void compound(int[] data, String[] strings) {
    <warning descr="Immutable object is modified">data[0]</warning> += 1;
    <warning descr="Immutable object is modified">strings[0]</warning> = "foo";
  }

  @Contract(pure = true)
  void increment(int[] data) {
    <warning descr="Immutable object is modified">data[0]</warning>++;
  }

  @Contract(mutates = "param1")
  void mutatesFirst(int[] first, int[] second) {
    first[0] = 1;
    <warning descr="Immutable object is modified">second[0]</warning> = 1;
  }

  @Contract(pure = true)
  int[] local(int[] data) {
    int[] copy = data.clone();
    copy[0] = 1;
    int[] fresh = new int[10];
    fresh[0] = 2;
    return fresh;
  }

  @Contract(pure = true)
  void ternary(boolean foo, int[] first, int[] second) {
    <warning descr="Immutable object is modified">(foo ? first : second)[0]</warning> = 1;
  }

  @Contract(mutates = "param2")
  void ternaryOneMutable(boolean foo, int[] first, int[] second) {
    <warning descr="Immutable object is modified">(foo ? first : second)[0]</warning> = 1;
  }

  @Contract(mutates = "param2,param3")
  void ternaryBothMutable(boolean foo, int[] first, int[] second) {
    (foo ? first : second)[0] = 1;
  }

  void notAnnotated(int[] data) {
    data[0] = 1;
  }
}
