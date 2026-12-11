package org.jetbrains.plugins.gradle.util;

import com.intellij.testFramework.SkipInHeadlessEnvironment;
import org.jetbrains.plugins.gradle.ui.RichTextControlBuilder;
import org.jmock.Expectations;
import org.jmock.Mockery;
import org.jmock.lib.legacy.ClassImposteriser;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.swing.JLabel;

import static org.junit.jupiter.api.Assertions.assertThrows;

@SkipInHeadlessEnvironment
public class RichTextControlBuilderTest {

  private static final String META_KEY = "my-key";
  
  private RichTextControlBuilder myBuilder;
  private Mockery myMockery;
  private RichTextControlBuilder.RichTextProcessor myProcessor;
  
  @BeforeEach
  public void setUp() {
    myBuilder = new RichTextControlBuilder();
    myMockery = new Mockery() {{
      setImposteriser(ClassImposteriser.INSTANCE);
    }};
    
    myProcessor = myMockery.mock(RichTextControlBuilder.RichTextProcessor.class);
    myMockery.checking(new Expectations() {{
      allowing(myProcessor).getKey(); will(returnValue(META_KEY));
    }});
    myBuilder.registerProcessor(myProcessor);
  }
  
  @AfterEach
  public void checkExpectations() {
    myMockery.assertIsSatisfied();
  }
  
  @Test
  public void invalidMetaKeyDefinition() {
    assertThrows(IllegalArgumentException.class, () -> myBuilder.setText("test {@ invalid-key data}"));
  }

  @Test
  public void noProcessorForMetaKey() {
    assertThrows(IllegalArgumentException.class, () -> myBuilder.setText("{@key data}"));
  }
  
  @Test
  public void completeMetaInfo() {
    String text = String.format("this is a test text with two inline meta-datas: {@%s meta \t text} and {@%s}", META_KEY, META_KEY);
    myMockery.checking(new Expectations() {{
      one(myProcessor).process("meta \t text"); will(returnValue(new JLabel("")));
      one(myProcessor).process(""); will(returnValue(new JLabel("")));
    }});
    myBuilder.setText(text);
  }
}
