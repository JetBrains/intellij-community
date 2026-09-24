// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.completion.modcommand.javadoc;

import com.intellij.application.options.CodeStyle;
import com.intellij.codeInsight.javadoc.JavaDocUtil;
import com.intellij.codeInsight.lookup.Lookup;
import com.intellij.codeInsight.template.impl.ConstantNode;
import com.intellij.lang.java.JavaLanguage;
import com.intellij.modcommand.ModPsiUpdater;
import com.intellij.modcompletion.CommonCompletionItem;
import com.intellij.modcompletion.ModCompletionItem;
import com.intellij.modcompletion.ModCompletionItemPresentation;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.editor.RangeMarker;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Iconable;
import com.intellij.openapi.util.TextRange;
import com.intellij.openapi.util.text.MarkupText;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.pom.java.JavaFeature;
import com.intellij.psi.PsiDocumentManager;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiField;
import com.intellij.psi.PsiMethod;
import com.intellij.psi.PsiParameter;
import com.intellij.psi.PsiSubstitutor;
import com.intellij.psi.codeStyle.CodeStyleSettings;
import com.intellij.psi.codeStyle.JavaCodeStyleManager;
import com.intellij.psi.javadoc.PsiDocComment;
import com.intellij.psi.javadoc.PsiDocTag;
import com.intellij.psi.javadoc.PsiDocTagValue;
import com.intellij.psi.javadoc.PsiInlineDocTag;
import com.intellij.psi.javadoc.PsiMarkdownReferenceLink;
import com.intellij.psi.util.PsiFormatUtil;
import com.intellij.psi.util.PsiFormatUtilBase;
import com.intellij.psi.util.PsiTreeUtil;
import com.intellij.psi.util.PsiUtil;
import com.intellij.psi.util.TypeConversionUtil;
import com.intellij.util.IncorrectOperationException;
import com.intellij.util.text.CharArrayUtil;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNullByDefault;

import static com.intellij.java.completion.modcommand.JavaModCompletionUtils.typeMarkup;

@ApiStatus.Internal
@NotNullByDefault
public final class JavadocCompletionUtil {
  private static final Logger LOG = Logger.getInstance(JavadocCompletionUtil.class);

  /// {@return a [ModCompletionItem] to insert a field}
  public static CommonCompletionItem createFieldItem(PsiField field) {
    return new CommonCompletionItem(field.getName()).withObject(field).withPresentation(
      new ModCompletionItemPresentation(MarkupText.plainText(field.getName())).withMainIcon(
        () -> field.getIcon(Iconable.ICON_FLAG_VISIBILITY)).withDetailText(
        MarkupText.builder().append(PsiFormatUtil.formatType(field.getType(), 0, PsiSubstitutor.EMPTY), MarkupText.Kind.GRAYED).build()));
  }

  /// {@return a [ModCompletionItem] to insert a javadoc style method}
  /// Only the type of each parameter is inserted, not their name.
  public static CommonCompletionItem createMethodItem(PsiMethod method) {
    return new CommonCompletionItem(method.getName()).withPresentation(methodItemPresentation(method))
      .withAdditionalUpdater(methodSignatureInsertHandler(method)).addLookupString(
        PsiFormatUtil.formatMethod(method, PsiSubstitutor.EMPTY, PsiFormatUtilBase.SHOW_PARAMETERS, PsiFormatUtilBase.SHOW_TYPE))
      .withObject(method);
  }

  private static ModCompletionItemPresentation methodItemPresentation(PsiMethod method) {
    String parametersText =
      PsiFormatUtil.formatMethod(method, PsiSubstitutor.EMPTY, PsiFormatUtilBase.SHOW_PARAMETERS, PsiFormatUtilBase.SHOW_TYPE);
    MarkupText mainText =
      MarkupText.plainText(method.getName()).highlightAll(MarkupText.Kind.NORMAL).concat(parametersText, MarkupText.Kind.GRAYED);
    return new ModCompletionItemPresentation(mainText).withMainIcon(() -> method.getIcon(Iconable.ICON_FLAG_VISIBILITY))
      .withDetailText(typeMarkup(method.getReturnType()));
  }

  /// {@return A handler to insert the signature of a method (and close tags)}
  private static CommonCompletionItem.InsertionAwareUpdateHandler methodSignatureInsertHandler(PsiMethod method) {
    return new CommonCompletionItem.InsertionAwareUpdateHandler() {
      @Override
      public void update(int completionStart, ModPsiUpdater updater, ModCompletionItem.InsertionContext insertionContext) {
        PsiDocumentManager.getInstance(updater.getProject()).commitDocument(updater.getDocument());

        Document document = updater.getDocument();
        final CharSequence chars = document.getCharsSequence();
        int endOffset = updater.getCaretOffset();
        int afterSharp = CharArrayUtil.shiftBackwardUntil(chars, endOffset - 1, "#") + 1;
        int signatureOffset = afterSharp;

        PsiElement element = updater.getPsiFile().findElementAt(signatureOffset - 1);
        final CodeStyleSettings styleSettings = CodeStyle.getSettings(updater.getPsiFile());
        PsiDocTag tag = PsiTreeUtil.getParentOfType(element, PsiDocTag.class);
        final PsiMarkdownReferenceLink link = tag == null ? PsiTreeUtil.getParentOfType(element, PsiMarkdownReferenceLink.class) : null;

        if (insertionContext.insertionCharacter() == Lookup.REPLACE_SELECT_CHAR && tag != null) {
          PsiDocTagValue valueElement = tag.getValueElement();
          int valueEnd = valueElement != null ? valueElement.getTextRange().getEndOffset() : -1;
          if (valueEnd >= afterSharp) {
            endOffset = valueEnd;
          }
        }
        document.deleteString(afterSharp, endOffset);
        updater.moveCaretTo(signatureOffset);

        String methodName = method.getName();
        PsiParameter[] parameters = method.getParameterList().getParameters();

        String signatureSeparator = "," + (styleSettings.getCommonSettings(JavaLanguage.INSTANCE).SPACE_AFTER_COMMA ? " " : "");
        String signatureContent = link == null
                                  ? StringUtil.join(parameters, p -> TypeConversionUtil.erasure(p.getType()).getCanonicalText(),
                                                    signatureSeparator)
                                  : StringUtil.join(parameters,
                                                    p -> escapeBrackets(TypeConversionUtil.erasure(p.getType()).getCanonicalText()),
                                                    signatureSeparator);
        String signature = "(" + signatureContent + ")";

        String insertString = methodName + signature;
        int additionalEndOffset = 1;
        if (tag instanceof PsiInlineDocTag) {
          if (chars.charAt(signatureOffset) == '}') {
            afterSharp++;
          }
          else {
            insertString += "} ";
            additionalEndOffset = 2;
          }
        }
        else if (link != null) {
          if (chars.charAt(signatureOffset) == ']') {
            afterSharp++;
          }
        }
        else {
          insertString += " ";
        }

        document.insertString(signatureOffset, insertString);
        int beforeParenth = signatureOffset + methodName.length();
        RangeMarker paramListMarker = document.createRangeMarker(TextRange.from(beforeParenth, signature.length()));
        updater.moveCaretTo(afterSharp + insertString.length());
        PsiDocumentManager.getInstance(project).commitDocument(document);

        shortenReferences(updater, beforeParenth + 1);

        if (parameters.length > 0) {
          startParameterListTemplate(updater, paramListMarker, additionalEndOffset);
        }
      }

      private static void shortenReferences(ModPsiUpdater updater, int offset) {
        PsiDocumentManager.getInstance(updater.getProject()).commitDocument(updater.getDocument());
        final PsiElement element = updater.getPsiFile().findElementAt(offset);
        final PsiDocComment docComment = PsiTreeUtil.getParentOfType(element, PsiDocComment.class);
        if (!JavaDocUtil.isInsidePackageInfo(docComment) || PsiUtil.isAvailable(JavaFeature.PACKAGE_INFO_DOC_IMPORTS, docComment)) {
          final PsiDocTagValue tagValue = PsiTreeUtil.getParentOfType(element, PsiDocTagValue.class);
          if (tagValue != null) {
            try {
              JavaCodeStyleManager.getInstance(updater.getProject()).shortenClassReferences(tagValue);
            }
            catch (IncorrectOperationException e) {
              LOG.error(e);
            }
          }
          PsiDocumentManager.getInstance(updater.getProject()).commitDocument(updater.getDocument());
        }
      }

      private static void startParameterListTemplate(ModPsiUpdater updater, RangeMarker paramListMarker, int additionalEndOffset) {
        PsiDocumentManager.getInstance(updater.getProject()).doPostponedOperationsAndUnblockDocument(updater.getDocument());

        if (paramListMarker.isValid() && updater.getCaretOffset() >= paramListMarker.getEndOffset()) {
          PsiDocComment docComment =
            PsiTreeUtil.findElementOfClassAtOffset(updater.getPsiFile(), paramListMarker.getStartOffset(), PsiDocComment.class, false);
          if (docComment != null) {
            updater.moveCaretTo(paramListMarker.getStartOffset());

            updater.templateBuilder().field(docComment.getContainingFile(), paramListMarker.getTextRange(), "PARAMETERS",
                                            new ConstantNode(updater.getDocument().getText(paramListMarker.getTextRange())))
              .finishAt(paramListMarker.getEndOffset() + additionalEndOffset);
          }
        }
      }

      /// {@return Escaped brackets to conform with the JEP-467}
      private static String escapeBrackets(String input) {
        return input.replace("[", "\\[").replace("]", "\\]");
      }
    };
  }
}
