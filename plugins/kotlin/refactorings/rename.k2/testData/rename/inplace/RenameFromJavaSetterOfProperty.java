// RENAME: member

class RenameFromJavaSetterOfProperty {
    void f() {
        new KotlinPropertyHolder().set<caret>SomeField("");
    }
}
