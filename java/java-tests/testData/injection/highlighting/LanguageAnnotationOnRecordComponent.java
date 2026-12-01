package org.example;

import org.intellij.lang.annotations.Language;

public class LanguageAnnotationOnRecordComponent {
  public <info descr="null">record</info> Inner(@Language("XML") String text) {
  }

  public static void main(String[] args) {
    new Inner("<inject descr="null"><a/></inject>");
  }
}