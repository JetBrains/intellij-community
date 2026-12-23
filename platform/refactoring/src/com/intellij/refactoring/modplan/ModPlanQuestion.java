// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.refactoring.modplan;

import com.intellij.codeInspection.options.CustomComponentExtension;
import com.intellij.codeInspection.options.OptCheckbox;
import com.intellij.codeInspection.options.OptCheckboxList;
import com.intellij.codeInspection.options.OptControl;
import com.intellij.codeInspection.options.OptCustom;
import com.intellij.codeInspection.options.OptDropdown;
import com.intellij.codeInspection.options.OptMultiSelector;
import com.intellij.codeInspection.options.OptPane;
import com.intellij.codeInspection.options.OptRegularComponent;
import com.intellij.codeInspection.options.OptionContainer;
import com.intellij.codeInspection.options.OptionController;
import com.intellij.modcommand.ModChooseAction;
import com.intellij.modcommand.ModCommand;
import com.intellij.modcommand.ModCommandAction;
import com.intellij.modcommand.ModEditOptions;
import com.intellij.model.SymbolPointer;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.NlsContexts;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.util.concurrency.annotations.RequiresEdt;
import com.intellij.util.containers.ContainerUtil;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.Nls;
import org.jetbrains.annotations.NonNls;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Unmodifiable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * A question of a refactoring whose answer changes the result for the given targets. The questions are asked in the vocabulary of
 * {@link ModCommand}, see {@link #askCommand}: the IDE shows them in dialogs, batch execution takes the initial values, and a client such
 * as LSP reads them the same way.
 */
public sealed interface ModPlanQuestion {
  /**
   * An interpreter does not ask an answered question again.
   *
   * @param currentValues the answers so far
   * @return whether {@code currentValues} answer this question
   */
  boolean isAnswered(@NotNull ModPlanOptionValues currentValues);

  /**
   * @return where a UI remembers the answers between runs; null if they are not remembered, such as for a custom question
   */
  default @Nullable Storage storage() {
    return null;
  }

  /**
   * Asks {@code question} in a dialog, or a {@link Chooser} in a {@link ModChooseAction}. The pane of a custom question holds one
   * {@link OptCustom} with the id {@link Custom#COMPONENT_ID}, and the IDE shows the UI of the question for it. A product without that UI,
   * such as LSP, gets the {@linkplain Custom#fallback() fallback} instead. Batch execution, and a client that can show neither, take
   * {@code initialValues}.
   *
   * @param title         the title of the dialog
   * @param initialValues the answers that are already known; they are the initial values of the dialog
   * @param nextCommand   builds the command from the answers
   * @return a command that asks the question, and runs the command {@code nextCommand} builds from the answers
   */
  static @NotNull ModCommand askCommand(@NlsContexts.DialogTitle @NotNull String title,
                                        @NotNull ModPlanQuestion question,
                                        @NotNull ModPlanOptionValues initialValues,
                                        @NotNull Function<? super ModPlanOptionValues, ? extends ModCommand> nextCommand) {
    return switch (question) {
      case Form form -> askForm(title, form, initialValues, nextCommand);
      case Chooser<?> chooser -> askChooser(chooser, initialValues, nextCommand);
      case Custom customQuestion -> askCustom(title, customQuestion, initialValues, nextCommand);
    };
  }

  /**
   * @return a {@link ModChooseAction} of the answers of {@code chooser}, titled with its question. The answer of the current value of the
   * option comes first, so that batch execution and the preview, which take the first action, keep the current value.
   */
  private static <T> @NotNull ModCommand askChooser(@NotNull Chooser<T> chooser,
                                                    @NotNull ModPlanOptionValues currentValues,
                                                    @NotNull Function<? super ModPlanOptionValues, ? extends ModCommand> nextCommand) {
    T currentValue = currentValues.get(chooser.option());
    List<Chooser.Answer<T>> answers = new ArrayList<>();
    answers.addAll(ContainerUtil.filter(chooser.answers(), answer -> answer.value().equals(currentValue)));
    answers.addAll(ContainerUtil.filter(chooser.answers(), answer -> !answer.value().equals(currentValue)));
    return ModCommand.chooseAction(chooser.question(), ContainerUtil.map(answers, answer -> ModCommandAction.of(
      answer.text(), ignored -> nextCommand.apply(currentValues.with(chooser.option(), answer.value())))));
  }

  private static @NotNull ModCommand askForm(@NlsContexts.DialogTitle @NotNull String title,
                                             @NotNull Form form,
                                             @NotNull ModPlanOptionValues currentValues,
                                             @NotNull Function<? super ModPlanOptionValues, ? extends ModCommand> nextCommand) {
    return new ModEditOptions<>(title, () -> form.new Answers(currentValues), true, answers -> nextCommand.apply(answers.myValues));
  }

  private static @NotNull ModCommand askCustom(@NlsContexts.DialogTitle @NotNull String title,
                                               @NotNull Custom question,
                                               @NotNull ModPlanOptionValues currentValues,
                                               @NotNull Function<? super ModPlanOptionValues, ? extends ModCommand> nextCommand) {
    if (question.fallback() instanceof Chooser<?> chooser && CustomComponentExtension.find(Custom.COMPONENT_ID) == null) {
      return askChooser(chooser, currentValues, nextCommand);
    }
    return new ModEditOptions<>(title, () -> customAnswers(question, currentValues), true,
                                answers -> nextCommand.apply((ModPlanOptionValues)answers.getOptionController().getOption(Custom.ANSWERS_BIND_ID)));
  }

  /**
   * @return the options of the dialog of {@code question}: the question itself, and the answers so far, which its UI replaces.
   * A product without the renderer of {@link Custom#COMPONENT_ID}, such as LSP, gets the {@linkplain Custom#fallback() fallback form} as
   * the pane instead; its controls bind to the ids of its options. The fallback form starts with the
   * values that its {@linkplain Form#storage() storage} loads, as the dialog of a form does.
   */
  private static @NotNull OptionContainer customAnswers(@NotNull Custom question, @NotNull ModPlanOptionValues currentValues) {
    // The fallback form shows only in a product with no renderer of the question, such as LSP.
    Form fallback = question.fallback() instanceof Form form && CustomComponentExtension.find(Custom.COMPONENT_ID) == null ? form : null;
    return new OptionContainer() {
      private @NotNull ModPlanOptionValues myValues = currentValues;
      private boolean myFallbackValuesLoaded;

      @Override
      public @NotNull OptPane getOptionsPane() {
        return fallback == null ? OptPane.pane(new OptCustom(Custom.COMPONENT_ID)) : fallback.pane();
      }

      @Override
      public @NotNull OptionController getOptionController() {
        return OptionController.of(this::getValue, this::setValue);
      }

      private @NotNull Object getValue(@NotNull String bindId) {
        return switch (bindId) {
          case Custom.QUESTION_BIND_ID -> question;
          case Custom.ANSWERS_BIND_ID -> myValues;
          default -> fallbackForm(bindId).answerOf(bindId, fallbackValues());
        };
      }

      private void setValue(@NotNull String bindId, Object value) {
        if (Custom.ANSWERS_BIND_ID.equals(bindId) && value instanceof ModPlanOptionValues answers) {
          myValues = answers;
        }
        else {
          myValues = fallbackForm(bindId).withAnswer(bindId, value, fallbackValues());
        }
      }

      /** @return the answers so far, with the values that the storage of the fallback form loads at its first use */
      private @NotNull ModPlanOptionValues fallbackValues() {
        if (!myFallbackValuesLoaded) {
          myFallbackValuesLoaded = true;
          Storage storage = fallback == null ? null : fallback.storage();
          if (storage != null) {
            myValues = storage.load(myValues);
          }
        }
        return myValues;
      }

      private @NotNull Form fallbackForm(@NotNull String bindId) {
        if (fallback == null) {
          throw new IllegalArgumentException("Unknown option: " + bindId);
        }
        return fallback;
      }

      /** @return the error of the {@linkplain Form#validator() validator} of the fallback form; null while the UI of the question shows */
      @Override
      public @Nullable FormError findFormError() {
        return fallback == null ? null : fallback.findError(fallbackValues());
      }
    };
  }

  /**
   * Options asked with a pane, see {@link #askCommand}. The dialog shows the pane as it is, so one form asks several options together.
   * {@link #of} builds the form of a list of options; a language lays out a larger pane itself: groups, tabs, the controls that a checkbox
   * enables.
   * <p>
   * The pane binds to the options by id: each control of {@code pane} has the {@linkplain ModPlanOption#id id} of one of {@code options} as
   * its bindId, and each option has one control. A text option can have a {@link #keyCheckbox} for each key instead. A form of
   * {@link #ofValueRows} binds its one text option with a row for each key. The bindId of such a control holds its key, so the form keeps
   * no other data about it. The values stay in {@link ModPlanOptionValues}, so a headless caller sets them up front by id.
   * <p>
   * For example, a form with a checkbox for each member and the checkbox "Make abstract" under it:
   * <pre>{@code
   * OptCheckbox abstractCheckbox = Form.keyCheckbox(ABSTRACT_MEMBERS, fooKey, "Make abstract");
   * OptCheckbox memberCheckbox = Form.keyCheckbox(MEMBERS, fooKey, "foo(): int", abstractCheckbox);
   * new Form(OptPane.pane(memberCheckbox), List.of(MEMBERS, ABSTRACT_MEMBERS), null);
   * }</pre>
   *
   * @param pane      the controls of the options; only the controls of {@link OptPane} with no Swing UI of their own work for every client
   * @param options   the options that the pane asks
   * @param storage   where the answers are remembered for the next run; null if they are not. A UI that can remember starts with
   *                  {@link Storage#load} and calls {@link Storage#store} with the answers after OK; the headless callers ignore it
   * @param validator checks the answers together, see {@link #withValidator}; null if any answers are valid
   */
  record Form(@NotNull OptPane pane, @NotNull @Unmodifiable List<ModPlanOption<?>> options, @Nullable Storage storage,
              @Nullable Validator validator)
    implements ModPlanQuestion {
    public Form {
      options = List.copyOf(options);
      Set<String> optionIds = options.stream().map(ModPlanOption::getId).collect(Collectors.toSet());
      Set<String> boundOptionIds = pane.allControls().stream().map(control -> optionIdOf(control.bindId())).collect(Collectors.toSet());
      if (!optionIds.equals(boundOptionIds)) {
        throw new IllegalArgumentException("The controls of the pane must bind the options one to one: " + boundOptionIds + " for " +
                                           optionIds);
      }
      Set<String> textOptionIds = options.stream()
        .filter(option -> option.getType() == String.class)
        .map(ModPlanOption::getId)
        .collect(Collectors.toSet());
      for (OptControl control : pane.allControls()) {
        if (keyOf(control.bindId()) != null && !textOptionIds.contains(optionIdOf(control.bindId()))) {
          throw new IllegalArgumentException("A control of a key must bind a text option: " + control.bindId());
        }
      }
      if (validator != null && pane.findControls(validator.bindId()).isEmpty()) {
        throw new IllegalArgumentException("The validator must show its message at a control of the pane: " + validator.bindId());
      }
    }

    public Form(@NotNull OptPane pane, @NotNull List<ModPlanOption<?>> options, @Nullable Storage storage) {
      this(pane, options, storage, null);
    }

    /**
     * The form shows the message of {@code validator} at its control and does not accept the answers while there is a message. Batch
     * execution takes the start values with no check. For example, a pull up form that lists the members of all its target classes:
     * <pre>{@code
     * form.withValidator(new Validator(TARGET_CLASS.getId(), answers ->
     *   answers.get(TARGET_CLASS).equals("I") && answers.chosenKeys(MEMBERS).contains(xKey)
     *   ? "Field 'x' is not static. Interface I can hold only static fields." : null));
     * }</pre>
     *
     * @return this form with {@code validator}
     */
    public @NotNull Form withValidator(@NotNull Validator validator) {
      return new Form(pane, options, storage, validator);
    }

    /** @return the error of {@link #validator} for {@code values}; null if the form has no validator or the values are valid */
    private @Nullable OptionContainer.FormError findError(@NotNull ModPlanOptionValues values) {
      if (validator == null) return null;
      String message = validator.errorMessage().apply(values);
      return message == null ? null : new OptionContainer.FormError(validator.bindId(), message);
    }

    /**
     * @param options the options to ask, each with the control of {@link #control}, one under another in their order
     * @param storage see {@link #storage}
     * @return one form of all {@code options}: they are asked and answered together
     */
    public static @NotNull Form of(@NotNull List<ModPlanOption<?>> options, @Nullable Storage storage) {
      OptPane pane = OptPane.pane(ContainerUtil.map(options, Form::control).toArray(OptRegularComponent[]::new));
      return new Form(pane, options, storage);
    }

    /**
     * The rows of one {@link ValueRow#group} stand together in a group of their own, in the order of the first row of each group:
     * <pre>
     * Rename variables
     *   A.java
     *     [x] foo (line 12)
     *           New name: [bar]
     *     [x] fooList (line 40)
     *           New name: [barList]
     * </pre>
     *
     * @param option     the text option that holds the value of each key of {@code rows}, see {@link ModPlanOptionValues#valueOf}
     * @param title      the label of the group of the rows
     * @param valueLabel the label of the edit box of each row, such as "New name"
     * @param rows       the rows, one under another in their order; not empty
     * @param storage    see {@link #storage}
     * @return the form of the rows: each row has a checkbox that chooses its key, and under it an edit box of the value of the key, which
     * the checkbox enables
     */
    public static @NotNull Form ofValueRows(@NotNull ModPlanOption<String> option,
                                            @NlsContexts.Label @NotNull String title,
                                            @NlsContexts.Label @NotNull String valueLabel,
                                            @NotNull List<ValueRow> rows,
                                            @Nullable Storage storage) {
      // The key null holds the rows without a group.
      Map<@Nls String, List<OptCheckbox>> checkboxesByGroup = new LinkedHashMap<>();
      for (ValueRow row : rows) {
        checkboxesByGroup.computeIfAbsent(row.group(), ignored -> new ArrayList<>())
          .add(OptPane.checkbox(keyBindId(option, row.key(), CHOSEN_SEPARATOR), row.label(),
                                OptPane.string(keyBindId(option, row.key(), VALUE_SEPARATOR), valueLabel)));
      }
      List<OptRegularComponent> controls = new ArrayList<>();
      checkboxesByGroup.forEach((group, checkboxes) -> {
        OptCheckboxList list = OptPane.checkboxList(checkboxes.toArray(OptCheckbox[]::new));
        controls.add(group == null ? list : OptPane.group(group, list));
      });
      OptPane pane = OptPane.pane(OptPane.group(title, controls.toArray(OptRegularComponent[]::new)));
      return new Form(pane, List.of(option), storage);
    }

    /**
     * A checkbox that chooses one key of a text option, as one element of a multi-selector does. The option keeps the chosen keys, one per
     * line, see {@link ModPlanOptionValues#chosenKeys}. The key checkboxes of one option can stand in different places of the pane, and
     * each can hold the controls that it enables:
     * <pre>
     * Members to be pulled up
     *   [x] foo(): int
     *         [ ] Make abstract
     *   [ ] x: int
     * </pre>
     * Here the outer checkboxes choose the keys of the members, and the inner one chooses the key of {@code foo} in the option of the
     * abstract members.
     *
     * @param option   the text option that holds the chosen keys
     * @param key      the key that the checkbox chooses; its bindId is the id of {@code option}, {@code _} and {@code key}
     * @param label    the label of the checkbox
     * @param children the controls under the checkbox, which it enables
     * @return the checkbox
     */
    public static @NotNull OptCheckbox keyCheckbox(@NotNull ModPlanOption<String> option,
                                                   @NotNull @NonNls String key,
                                                   @NlsContexts.Checkbox @NotNull String label,
                                                   @NotNull OptRegularComponent @NotNull ... children) {
      return OptPane.checkbox(keyBindId(option, key, CHOSEN_SEPARATOR), label, children);
    }

    /** The separator of the option id and the key in the bindId of a checkbox that chooses the key. An option id has none. */
    private static final char CHOSEN_SEPARATOR = '_';

    /** The separator of the option id and the key in the bindId of an edit box of the value of the key. An option id has none. */
    private static final char VALUE_SEPARATOR = '=';

    private static final String SEPARATORS = String.valueOf(CHOSEN_SEPARATOR) + VALUE_SEPARATOR;

    private static @NotNull String keyBindId(@NotNull ModPlanOption<String> option, @NotNull String key, char separator) {
      return option.getId() + separator + key;
    }

    private static int separatorIndex(@NotNull String bindId) {
      return StringUtil.indexOfAny(bindId, SEPARATORS);
    }

    /** @return the id of the option of the control {@code bindId}: the bindId itself, or its start for the control of a key */
    private static @NotNull String optionIdOf(@NotNull String bindId) {
      int separator = separatorIndex(bindId);
      return separator < 0 ? bindId : bindId.substring(0, separator);
    }

    /** @return the key of the control {@code bindId}, see {@link #keyCheckbox} and {@link #ofValueRows}; null for the control of an option */
    private static @Nullable String keyOf(@NotNull String bindId) {
      int separator = separatorIndex(bindId);
      return separator < 0 ? null : bindId.substring(separator + 1);
    }

    /** @return whether {@code bindId} is the bindId of the edit box of the value of a key */
    private static boolean isValueBindId(@NotNull String bindId) {
      int separator = separatorIndex(bindId);
      return separator >= 0 && bindId.charAt(separator) == VALUE_SEPARATOR;
    }

    /**
     * @return the control of {@code option}: it binds to the id of the option and shows its description. A boolean option is a checkbox, a
     * text option an edit box, an enum option a dropdown
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private static @NotNull OptRegularComponent control(@NotNull ModPlanOption<?> option) {
      String label = option.getDescription().get();
      if (option.getType() == Boolean.class) {
        return OptPane.checkbox(option.getId(), label);
      }
      if (option.getType() == String.class) {
        return OptPane.string(option.getId(), label);
      }
      return dropdown((ModPlanOption)option, label);
    }

    private static <E extends Enum<E>> @NotNull OptDropdown dropdown(@NotNull ModPlanOption<E> option, @Nls @NotNull String label) {
      Function<? super E, String> text = Objects.requireNonNull(option.getValueText());
      return OptPane.dropdown(option.getId(), label, option.getType(), text::apply);
    }

    /** @return whether all {@link #options} have explicit values in {@code currentValues}, such as answers earlier in the run */
    @Override
    public boolean isAnswered(@NotNull ModPlanOptionValues currentValues) {
      return ContainerUtil.and(options, currentValues::has);
    }

    /** The options of the dialog of a form: the controls of its pane bind to the ids of the options. */
    private final class Answers implements OptionContainer {
      private @NotNull ModPlanOptionValues myValues;

      private Answers(@NotNull ModPlanOptionValues initialValues) {
        myValues = initialValues;
      }

      @Override
      public @NotNull OptPane getOptionsPane() {
        return pane;
      }

      @Override
      public @NotNull OptionController getOptionController() {
        return OptionController.of(id -> answerOf(id, myValues), (id, value) -> myValues = withAnswer(id, value, myValues));
      }

      @Override
      public @Nullable FormError findFormError() {
        return findError(myValues);
      }
    }

    /**
     * @return the value of the control {@code id}: the chosen {@link Choice}s for a multi-selector, the choice or the value of a key, else
     * the value of the option
     */
    private @NotNull Object answerOf(@NotNull String id, @NotNull ModPlanOptionValues values) {
      ModPlanOption<?> option = optionOf(id);
      String key = keyOf(id);
      if (key != null) {
        ModPlanOption<String> textOption = asText(option);
        return isValueBindId(id) ? Objects.requireNonNullElse(values.valueOf(textOption, key), "") : values.isChosen(textOption, key);
      }
      OptMultiSelector selector = findMultiSelector(id, option);
      if (selector != null) {
        Set<String> chosenKeys = values.chosenKeys(asText(option));
        return new ArrayList<>(ContainerUtil.filter(selector.elements(),
                                                    element -> element instanceof Choice choice && chosenKeys.contains(choice.key())));
      }
      return values.get(option);
    }

    /**
     * @return {@code values} with the value of the control {@code id}. A multi-selector answers about the keys of all its {@link Choice}s,
     * as {@link ModPlanOptionValues#withChosenKeys} does, and keeps the answers about other keys of the option. The control of a key
     * changes the line of its key only, and a checkbox keeps the value of the line.
     */
    private @NotNull ModPlanOptionValues withAnswer(@NotNull String id, Object value, @NotNull ModPlanOptionValues values) {
      ModPlanOption<?> option = optionOf(id);
      String key = keyOf(id);
      if (key != null) {
        ModPlanOption<String> textOption = asText(option);
        if (isValueBindId(id) && value instanceof String keyValue) {
          return values.withValue(textOption, key, values.isChosen(textOption, key), keyValue);
        }
        if (value instanceof Boolean chosen) {
          String keyValue = values.valueOf(textOption, key);
          return keyValue == null || keyValue.isEmpty()
                 ? values.withChosenKeys(textOption, List.of(key), chosen ? List.of(key) : List.of())
                 : values.withValue(textOption, key, chosen, keyValue);
        }
      }
      OptMultiSelector selector = findMultiSelector(id, option);
      if (selector != null && value instanceof List<?> elements) {
        return values.withChosenKeys(asText(option), choiceKeys(selector.elements()), choiceKeys(elements));
      }
      return with(values, option, value);
    }

    /** @return the multi-selector {@code id} of a text option; null for another control */
    private @Nullable OptMultiSelector findMultiSelector(@NotNull String id, @NotNull ModPlanOption<?> option) {
      return option.getType() == String.class && ContainerUtil.getOnlyItem(pane.findControls(id)) instanceof OptMultiSelector selector
             ? selector
             : null;
    }

    private static @NotNull List<String> choiceKeys(@NotNull List<?> elements) {
      return ContainerUtil.mapNotNull(elements, element -> element instanceof Choice choice ? choice.key() : null);
    }

    @SuppressWarnings("unchecked")
    private static @NotNull ModPlanOption<String> asText(@NotNull ModPlanOption<?> option) {
      return (ModPlanOption<String>)option;
    }

    /** @return the option of the control {@code id}: the option of its id, or of its key */
    private @NotNull ModPlanOption<?> optionOf(@NotNull String id) {
      String optionId = optionIdOf(id);
      ModPlanOption<?> option = ContainerUtil.find(options, o -> o.getId().equals(optionId));
      if (option == null) {
        throw new IllegalArgumentException("Unknown option: " + id);
      }
      return option;
    }

    private static <T> @NotNull ModPlanOptionValues with(@NotNull ModPlanOptionValues optionValues, @NotNull ModPlanOption<T> option,
                                                         Object value) {
      T typedValue = option.fromRaw(value);
      return typedValue == null ? optionValues : optionValues.with(option, typedValue);
    }
  }

  /**
   * An element of a multi-selector in a {@link Form}. The multi-selector binds to a text option, and the option keeps the keys of the
   * chosen elements, one per line, see {@link ModPlanOptionValues#chosenKeys}.
   *
   * @param key           the key of the element in the option
   * @param text          the text of the element
   * @param secondaryText the additional text of the element, or null
   */
  record Choice(@NotNull @NonNls String key, @NotNull @Nls String text, @Nullable @Nls String secondaryText)
    implements OptMultiSelector.OptElement {
    @Override
    public @NotNull String getText() {
      return text;
    }

    @Override
    public @Nullable String getSecondaryText() {
      return secondaryText;
    }
  }

  /**
   * A row of a form of {@link Form#ofValueRows}: a checkbox that chooses the key, and under it an edit box of the value of the key.
   *
   * @param key   the key of the row in the option, see {@link ModPlanOptionValues#valueOf}; it has no tab
   * @param label the label of the checkbox, such as the old name of an element and its line
   * @param group the label of the group of the row, such as the file of an element; null for a row outside any group
   */
  record ValueRow(@NotNull @NonNls String key, @NotNull @Nls String label, @Nullable @Nls String group) {
  }

  /**
   * Checks the answers of a {@link Form} together, see {@link Form#withValidator}. Keep no live PSI element in {@code errorMessage}: compute
   * what it needs when the form is built, as for a {@link Custom} question.
   *
   * @param bindId       the bindId of the control where the message shows, such as the dropdown of the target class
   * @param errorMessage gives the message for the answers, or null if they are valid. The message says what is wrong in plain words
   */
  record Validator(@NotNull @NonNls String bindId,
                   @NotNull Function<? super ModPlanOptionValues, @NlsContexts.DialogMessage @Nullable String> errorMessage) {
  }

  /**
   * A choice of one of a few answers, such as yes or no, asked with a {@link ModChooseAction}: the question and the answers. Each answer
   * sets {@link #option} to its value. A client that closes the chooser with no answer cancels the refactoring, so there is no answer to
   * cancel.
   *
   * @param option   the option that the answer sets
   * @param question the whole question, such as {@code "foo() overrides Base.foo(). Rename the base method?"}
   * @param answers  the answers in the order the UI shows them; each sets a different value
   */
  record Chooser<T>(@NotNull ModPlanOption<T> option, @Nls @NotNull String question, @NotNull @Unmodifiable List<Answer<T>> answers)
    implements ModPlanQuestion {
    public Chooser {
      answers = List.copyOf(answers);
    }

    /**
     * @param option   the answer of the question
     * @param question see {@link #question}
     * @param yesText  the full sentence of the answer that sets {@code option} to true, such as {@code "Rename the base methods in Base"}
     * @param noText   the full sentence of the answer that sets {@code option} to false, such as {@code "Rename only the method in Impl"}
     * @return the chooser of a yes-or-no question; yes comes first
     */
    public static @NotNull Chooser<Boolean> yesNo(@NotNull ModPlanOption<Boolean> option, @Nls @NotNull String question,
                                                  @Nls @NotNull String yesText, @Nls @NotNull String noText) {
      return new Chooser<>(option, question, List.of(new Answer<>(true, yesText), new Answer<>(false, noText)));
    }

    /** @return whether {@link #option} has an explicit value in {@code currentValues}, such as an answer earlier in the run */
    @Override
    public boolean isAnswered(@NotNull ModPlanOptionValues currentValues) {
      return currentValues.has(option);
    }

    /**
     * An answer of a {@link Chooser}.
     *
     * @param value the value of the option for this answer
     * @param text  the full sentence of the answer, not a bare "Yes"
     */
    public record Answer<T>(@NotNull T value, @Nls @NotNull String text) {
    }
  }

  /**
   * Where a UI keeps the answers to {@link Form} questions between runs, for example in the settings of the refactoring, see
   * {@link ModPlanQuestion#storage()}.
   */
  interface Storage {
    /**
     * @return {@code optionValues} with the remembered values of the options that this storage keeps
     */
    @NotNull ModPlanOptionValues load(@NotNull ModPlanOptionValues optionValues);

    /**
     * Remembers the values of the options that this storage keeps.
     *
     * @param answers the answers of the user, after OK
     */
    void store(@NotNull ModPlanOptionValues answers);

    /**
     * @return the storage that starts with every one of {@code keys} chosen in {@code option}, such as the start values of a multi-selector
     * of a fallback form. It remembers nothing between runs.
     */
    static @NotNull Storage chooseAll(@NotNull ModPlanOption<String> option, @NotNull List<String> keys) {
      List<String> allKeys = List.copyOf(keys);
      return new Storage() {
        @Override
        public @NotNull ModPlanOptionValues load(@NotNull ModPlanOptionValues optionValues) {
          return optionValues.withChosenKeys(option, allKeys, allKeys);
        }

        @Override
        public void store(@NotNull ModPlanOptionValues answers) {
        }
      };
    }
  }

  /**
   * A question that a language asks with its own UI. The answers are values of {@link #options()}: a headless caller sets them
   * up front instead.
   * <p>
   * <b>Do not keep a live PSI element in a question.</b> A question is created in a read action of a {@link ModPlanChain} and asked later
   * on the EDT, after the read action ends. A write action can change PSI while the dialog is open. A {@code ModCommand} can keep the
   * question long after the run. So an element that the question keeps can become invalid, or keep a whole file in memory.
   * <ul>
   *   <li>Keep the data of the question: the texts, the names and the keys that the dialog shows and the answer holds.</li>
   *   <li>Keep an element only as a {@link SymbolPointer} or a {@link com.intellij.psi.SmartPsiElementPointer}, and get the
   *   element again in {@link #ask}. It can be gone: then {@link #ask} returns null.</li>
   *   <li>This also applies to a lambda or an inner class of the question, and to the objects that they capture, such as a
   *   {@code UsageInfo} or a {@code PsiMethod}.</li>
   * </ul>
   */
  non-sealed interface Custom extends ModPlanQuestion {
    /** The id of the {@link OptCustom} that stands for a custom question in {@link ModPlanQuestion#askCommand}. */
    @ApiStatus.Internal
    @NonNls String COMPONENT_ID = "modPlan.question";

    /** The bindId of the question in the dialog of a custom question: its value is the {@link Custom} itself. */
    @ApiStatus.Internal
    @NonNls String QUESTION_BIND_ID = "question";

    /**
     * The bindId of the answers in the dialog of a custom question: its value is {@link ModPlanOptionValues}, and the answer sets it whole.
     */
    @ApiStatus.Internal
    @NonNls String ANSWERS_BIND_ID = "answers";

    /**
     * @return the options this question answers
     */
    @NotNull @Unmodifiable List<ModPlanOption<?>> options();

    /**
     * Override it for a question whose options other questions answer too, such as the subset of the overriding methods of one method in
     * a list of all the chosen ones.
     *
     * @return by default, whether the question has options and all of them have explicit values
     */
    @Override
    default boolean isAnswered(@NotNull ModPlanOptionValues currentValues) {
      List<ModPlanOption<?>> answeredOptions = options();
      return !answeredOptions.isEmpty() && ContainerUtil.and(answeredOptions, currentValues::has);
    }

    /**
     * Shows the UI of the question.
     *
     * @param currentValues the answers known so far
     * @return {@code currentValues} with the answers to {@link #options()}; null if the user cancelled the refactoring
     */
    @RequiresEdt
    @Nullable ModPlanOptionValues ask(@NotNull Project project, @NotNull ModPlanOptionValues currentValues);

    /**
     * A client without the Swing UI of {@link #ask}, such as LSP, asks this question instead. Batch execution takes the current values.
     * A {@link Form} starts with the values that its {@link Form#storage() storage} loads; the request gets them only after the user
     * accepts the form. A {@link Chooser} is asked with a {@link ModChooseAction}.
     *
     * @return the form or the chooser of some or all of {@link #options()}; null if such a client takes the current values
     */
    default @Nullable ModPlanQuestion fallback() {
      return null;
    }
  }
}
