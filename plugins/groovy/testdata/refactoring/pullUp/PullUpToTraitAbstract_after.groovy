trait PullUp {
    abstract String doSmthUseful()
}

class Container implements PullUp {
  @Override
  String doSmthUseful() { "Smth very useful" }<caret>
}