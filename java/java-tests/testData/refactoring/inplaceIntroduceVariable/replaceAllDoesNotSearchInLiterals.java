class C {
    String getTitle() { return ""; }

    void test() {
        System.out.println("title");
        String a = <caret>getTitle();
        String b = getTitle();
    }
}