// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

use std::collections::VecDeque;

use anyhow::Result;

use crate::update::interactive::Console;
use crate::update::interactive::menu::{Choice, Menu, MenuGroup, MenuKind, MenuOption, line_select};

fn home_menu() -> Menu {
    Menu {
        title: "Update which IDE?".to_owned(),
        kind: MenuKind::List { prompt: "Select a home" },
        groups: vec![
            MenuGroup {
                header: Some("IntelliJ IDEA".to_owned()),
                options: vec![MenuOption::new("IntelliJ IDEA 2027.1 (271.SNAPSHOT)").with_detail("/Applications/Idea.app")],
            },
            MenuGroup {
                header: Some("Alt IDE".to_owned()),
                options: vec![
                    MenuOption::new("Alt IDE 2027.1 (271.SNAPSHOT)")
                        .with_detail("/Users/me/Applications/Alt IDE.app")
                        .with_tag("last used"),
                ],
            },
            MenuGroup {
                header: None,
                options: vec![MenuOption::new("Another path")],
            },
        ],
        default: 1,
    }
}

/// A console of scripted lines.
struct Lines {
    answers: VecDeque<&'static str>,
    output: String,
}

impl Console for Lines {
    fn read_line(&mut self) -> Result<Option<String>> {
        Ok(self.answers.pop_front().map(str::to_owned))
    }

    fn write(&mut self, text: &str) {
        self.output.push_str(text);
    }
}

fn ask(menu: &Menu, answers: &[&'static str]) -> (Choice, String) {
    let mut console = Lines {
        answers: answers.iter().copied().collect(),
        output: String::new(),
    };
    let choice = line_select(&mut console, menu).unwrap();
    (choice, console.output)
}

#[test]
fn the_line_form_numbers_the_options_and_asks_again_after_a_bad_answer() {
    let (choice, output) = ask(&home_menu(), &["7", "3"]);
    assert_eq!(choice, Choice::Picked(2));
    assert_eq!(
        output,
        "Update which IDE?\n  IntelliJ IDEA\n    [1] IntelliJ IDEA 2027.1 (271.SNAPSHOT): /Applications/Idea.app\n  Alt IDE\n    \
         [2] Alt IDE 2027.1 (271.SNAPSHOT): /Users/me/Applications/Alt IDE.app\n  [3] Another path\n\
         Select a home [2]: Enter a number from 1 to 3.\nSelect a home [2]: "
    );
    assert_eq!(ask(&home_menu(), &[""]).0, Choice::Picked(1), "Enter takes the default");
    assert_eq!(ask(&home_menu(), &[]).0, Choice::EndOfInput);

    let menu = Menu::flat(
        "Plugins",
        MenuKind::Inline,
        vec![MenuOption::new("none"), MenuOption::new("all")],
        0,
    );
    let (choice, output) = ask(&menu, &["x", "2"]);
    assert_eq!(choice, Choice::Picked(1));
    assert_eq!(
        output,
        "Plugins: [1] none, [2] all [1]: Enter a number from 1 to 2.\nPlugins: [1] none, [2] all [1]: "
    );
}

#[test]
fn the_line_form_of_a_yes_or_no_question_takes_y_or_n() {
    let menu = Menu::yes_no("Continue?", false);
    let (choice, output) = ask(&menu, &["maybe", "Y"]);
    assert_eq!(choice, Choice::Picked(0));
    assert_eq!(output, "Continue? [y/N] Enter y or n.\nContinue? [y/N] ");
    assert_eq!(ask(&menu, &[""]).0, Choice::Picked(1), "the default is no");
    assert_eq!(ask(&Menu::yes_no("Go?", true), &[""]).1, "Go? [Y/n] ");
}
