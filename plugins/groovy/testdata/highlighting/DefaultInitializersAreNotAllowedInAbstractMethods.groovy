interface I {
  def foo(int x = <error descr="Default values not allowed for interface method parameters">5</error>)
}

abstract class A {
  abstract foo(int x = 5)

  def abr(int x = 5){}
}

enum E {
  ONE {
    def foo(x) {}
  };

  abstract foo(x = 3)
  def bar(y = 12) {}
}

@interface An {
  int foo()
  String bar(x = <error descr="Default values not allowed for interface method parameters">2</error>)
}

def a = new Runnable() {
  void run() {}
  <error descr="Anonymous class cannot have abstract method">abstract</error> foo(x = 5);
}

enum EE {
  T {
    def foo() {}
    <error descr="Anonymous class cannot have abstract method">abstract</error> bar(x = 4);
  };

  def foo() {}
}