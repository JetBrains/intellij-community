// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.parameterInfo;

import com.intellij.lang.parameterInfo.ParameterInfoUIContext;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.psi.PsiElement;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.kotlin.idea.codeinsights.impl.base.parameterInfo.KotlinParameterInfoBase;

import java.awt.Color;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public class MockParameterInfoUIContext implements ParameterInfoUIContext {
    private final PsiElement myParameterOwner;
    private final int myCurrentParameterIndex;
    private boolean myEnabled = true;
    private boolean myHighlighted;

    private final ArrayList<String> result = new ArrayList<>();

    MockParameterInfoUIContext(PsiElement parameterOwner, int currentParameterIndex) {
        myParameterOwner = parameterOwner;
        myCurrentParameterIndex = currentParameterIndex;
    }
    
    @Override
    public String setupUIComponentPresentation(String text, int highlightStartOffset, int highlightEndOffset,
                                             boolean isDisabled, boolean strikeout,
                                             boolean isDisabledBeforeHighlight, Color background) {
        String taggedText;
        if (highlightStartOffset != -1 && highlightEndOffset != -1) {
            StringBuilder sb = new StringBuilder();
            if (isDisabledBeforeHighlight) {
                sb.append("<disabled>");
            }

            sb.append(text, 0, highlightStartOffset);

            if (isDisabledBeforeHighlight) {
                sb.append("</disabled>");
            }

            sb.append("<highlight>");
            sb.append(text, highlightStartOffset, highlightEndOffset);
            sb.append("</highlight>");

            sb.append(text, highlightEndOffset, text.length());

            taggedText = sb.toString();
        }
        else {
            taggedText = text;
        }

        String resultText = "Text: (" + taggedText + "), " +
                            "Disabled: " + isDisabled + ", " +
                            "Strikeout: " + strikeout + ", " +
                            "Green: " + KotlinParameterInfoBase.GREEN_BACKGROUND.equals(background);

        result.add(resultText);

        // return value not used, just return something
        return resultText;
    }

    /**
     * Sets the state of the next item, as the update of the parameter info left it.
     */
    void setItemState(boolean enabled, boolean highlighted) {
        myEnabled = enabled;
        myHighlighted = highlighted;
    }

    /**
     * Writes the colored presentation in the format of {@link #setupUIComponentPresentation}, without the colors.
     * A mismatched parameter is in a {@code mismatched} tag, and a line break of the multiline mode is a new line.
     */
    @Override
    public void setupSignatureHtmlPresentation(@NotNull List<@NotNull ParameterHtmlPresentation> parameters,
                                               int currentParameterIndex,
                                               @NotNull String separator,
                                               boolean isDeprecated) {
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < parameters.size(); i++) {
            ParameterHtmlPresentation parameter = parameters.get(i);
            String html = parameter.nameAndType() + StringUtil.notNullize(parameter.defaultValue());
            boolean lineBreak = html.startsWith("<br>");
            String parameterText = StringUtil.unescapeXmlEntities(StringUtil.removeHtmlTags(StringUtil.trimStart(html, "<br>")));
            if (i == currentParameterIndex) parameterText = "<highlight>" + parameterText + "</highlight>";
            if (parameter.isMismatched()) parameterText = "<mismatched>" + parameterText + "</mismatched>";
            if (i > 0) text.append(separator).append(lineBreak ? "\n" : " ");
            text.append(parameterText);
        }

        result.add("Text: (" + text + "), " +
                   "Disabled: " + !myEnabled + ", " +
                   "Strikeout: " + isDeprecated + ", " +
                   "Green: " + myHighlighted);
    }

    @Override
    public void setupRawUIComponentPresentation(String htmlText) {
        throw new UnsupportedOperationException();
    }

    @Override
    public boolean isUIComponentEnabled() {
        return myEnabled;
    }

    @Override
    public void setUIComponentEnabled(boolean enabled) {
        myEnabled = enabled;
    }

    @Override
    public int getCurrentParameterIndex() {
        return myCurrentParameterIndex;
    }

    @Override
    public PsiElement getParameterOwner() {
        return myParameterOwner;
    }

    @Override
    public boolean isSingleOverload() {
        return false;
    }

    @Override
    public boolean isSingleParameterInfo() {
        return false;
    }

    @Override
    public Color getDefaultParameterColor() {
        return null;
    }
    
    public String getResultText() {
        if (result.isEmpty()) {
            return "NO_CANDIDATES";
        }
        StringBuilder stringBuilder = new StringBuilder();
        Collections.sort(result);
        for (String s : result) {
            stringBuilder.append(s).append("\n");
        }
        return stringBuilder.toString().trim();
    }
}
