// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The questions of the dialog as menus, and the numbered line form of a menu. The terminal form is in `terminal`.

use anyhow::Result;

use crate::update::interactive::Console;

/// One question of the dialog: a list of options in groups, with one default option.
#[derive(Debug, Clone, PartialEq, Eq)]
pub(crate) struct Menu {
    pub(crate) title: String,
    pub(crate) kind: MenuKind,
    pub(crate) groups: Vec<MenuGroup>,
    /// The index of the default option, counted over all groups.
    pub(crate) default: usize,
}

/// The line form of a menu.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub(crate) enum MenuKind {
    /// The title, one row for each option, and then the prompt with the default number.
    List { prompt: &'static str },
    /// The title and the numbered options on the line of the prompt.
    Inline,
    /// The title with `[y/N]` or `[Y/n]`. The options are "Yes" and then "No".
    YesNo,
}

/// The options under one header. A group without a header has no header row.
#[derive(Debug, Clone, PartialEq, Eq)]
pub(crate) struct MenuGroup {
    pub(crate) header: Option<String>,
    pub(crate) options: Vec<MenuOption>,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub(crate) struct MenuOption {
    pub(crate) label: String,
    /// The text after the label, such as a path. The line form writes it after a colon.
    pub(crate) detail: Option<String>,
    /// A short mark of the terminal form, such as `last used`.
    pub(crate) tag: Option<&'static str>,
}

impl MenuOption {
    pub(crate) fn new(label: impl Into<String>) -> Self {
        Self {
            label: label.into(),
            detail: None,
            tag: None,
        }
    }

    pub(crate) fn with_detail(mut self, detail: impl Into<String>) -> Self {
        self.detail = Some(detail.into());
        self
    }

    pub(crate) const fn with_tag(mut self, tag: &'static str) -> Self {
        self.tag = Some(tag);
        self
    }
}

impl Menu {
    /// A menu of one group without a header.
    pub(crate) fn flat(title: impl Into<String>, kind: MenuKind, options: Vec<MenuOption>, default: usize) -> Self {
        Self {
            title: title.into(),
            kind,
            groups: vec![MenuGroup { header: None, options }],
            default,
        }
    }

    /// A yes or no question. Option 0 is "Yes", option 1 is "No".
    pub(crate) fn yes_no(question: impl Into<String>, default_yes: bool) -> Self {
        Self::flat(
            question,
            MenuKind::YesNo,
            vec![MenuOption::new("Yes"), MenuOption::new("No")],
            usize::from(!default_yes),
        )
    }

    pub(crate) fn option_count(&self) -> usize {
        self.groups.iter().map(|group| group.options.len()).sum()
    }
}

/// The answer to a menu.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub(crate) enum Choice {
    /// The index of the option, counted over all groups.
    Picked(usize),
    /// The user pressed Esc.
    Declined,
    /// The input ended.
    EndOfInput,
}

/// The kind of a message of the dialog. The line form writes only the text.
pub(crate) use prompt::Tone;

/// Asks a menu in the line form: numbered options, and an empty answer for the default. A yes or no question takes `y` or
/// `n`. It never returns [`Choice::Declined`].
pub(crate) fn line_select(console: &mut (impl Console + ?Sized), menu: &Menu) -> Result<Choice> {
    let count = menu.option_count();
    let default_number = menu.default + 1;
    let prompt = match menu.kind {
        MenuKind::List { prompt } => {
            let mut text = format!("{}\n", menu.title);
            let mut number = 0;
            for group in &menu.groups {
                let indent = if let Some(header) = &group.header {
                    text.push_str(&format!("  {header}\n"));
                    "    "
                } else {
                    "  "
                };
                for option in &group.options {
                    number += 1;
                    text.push_str(&format!("{indent}[{number}] {}\n", line_label(option)));
                }
            }
            console.write(&text);
            format!("{prompt} [{default_number}]: ")
        }
        MenuKind::Inline => {
            let mut labels = Vec::with_capacity(count);
            for (index, option) in menu.groups.iter().flat_map(|group| &group.options).enumerate() {
                labels.push(format!("[{}] {}", index + 1, line_label(option)));
            }
            format!("{}: {} [{default_number}]: ", menu.title, labels.join(", "))
        }
        MenuKind::YesNo => {
            let hint = if menu.default == 0 { "[Y/n]" } else { "[y/N]" };
            format!("{} {hint} ", menu.title)
        }
    };
    loop {
        console.write(&prompt);
        let Some(line) = console.read_line()? else {
            return Ok(Choice::EndOfInput);
        };
        let line = line.trim();
        if line.is_empty() {
            return Ok(Choice::Picked(menu.default));
        }
        if menu.kind == MenuKind::YesNo {
            match line.to_ascii_lowercase().as_str() {
                "y" | "yes" => return Ok(Choice::Picked(0)),
                "n" | "no" => return Ok(Choice::Picked(1)),
                _ => console.write("Enter y or n.\n"),
            }
            continue;
        }
        match line.parse::<usize>() {
            Ok(number) if (1..=count).contains(&number) => return Ok(Choice::Picked(number - 1)),
            _ => console.write(&format!("Enter a number from 1 to {count}.\n")),
        }
    }
}

fn line_label(option: &MenuOption) -> String {
    match &option.detail {
        Some(detail) => format!("{}: {detail}", option.label),
        None => option.label.clone(),
    }
}

#[cfg(test)]
mod tests;
