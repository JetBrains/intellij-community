package ru.adelf.idea.dotenv.python;

import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiRecursiveElementVisitor;
import com.jetbrains.python.ast.PyAstCallExpression;
import com.jetbrains.python.ast.PyAstStringLiteralExpression;
import com.jetbrains.python.ast.PyAstSubscriptionExpression;
import org.jetbrains.annotations.NotNull;
import ru.adelf.idea.dotenv.models.KeyUsagePsiElement;

import java.util.Collection;
import java.util.HashSet;

class PythonEnvironmentCallsVisitor extends PsiRecursiveElementVisitor {
    private final Collection<KeyUsagePsiElement> collectedItems = new HashSet<>();

    @Override
    public void visitElement(PsiElement element) {
        if(element instanceof PyAstCallExpression) {
            this.visitCall((PyAstCallExpression) element);
        }

        if(element instanceof PyAstSubscriptionExpression) {
            this.visitIndex((PyAstSubscriptionExpression) element);
        }

        super.visitElement(element);
    }

    private void visitCall(PyAstCallExpression expression) {
        if(PythonPsiHelper.checkGetMethodCall(expression)
                && expression.getArgumentList() != null
                && expression.getArgumentList().getArguments().length > 0
                && expression.getArgumentList().getArguments()[0] instanceof PyAstStringLiteralExpression) {
            PyAstStringLiteralExpression stringLiteral = (PyAstStringLiteralExpression) expression.getArgumentList().getArguments()[0];

            collectedItems.add(new KeyUsagePsiElement(stringLiteral.getStringValue(), stringLiteral));
        }
    }

    private void visitIndex(PyAstSubscriptionExpression expression) {
        if(PythonPsiHelper.checkIndexCall(expression) &&
                expression.getIndexExpression() instanceof PyAstStringLiteralExpression) {

            PyAstStringLiteralExpression stringLiteral = (PyAstStringLiteralExpression) expression.getIndexExpression();

            collectedItems.add(new KeyUsagePsiElement(stringLiteral.getStringValue(), stringLiteral));
        }
    }

    @NotNull
    Collection<KeyUsagePsiElement> getCollectedItems() {
        return collectedItems;
    }
}
