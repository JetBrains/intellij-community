// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The terminal form of the dialog: each menu, each path question, each message and the wait for the exit of the IDE
//! through the `prompt` crate, on every OS.

use anyhow::Result;

use crate::update::interactive::menu::{Choice, Menu, MenuKind, Tone};
use crate::update::interactive::{Console, LineConsole, STOPPED};

/// The dialog in a terminal: one frame of the menus of the arrow keys, the messages with a symbol, and a spinner for a
/// wait.
pub(crate) struct TerminalConsole {
    /// The home directory of the user, which a path in a row shows as `~`.
    home: Option<String>,
    /// The running wait and its text, from [`Console::wait_begin`] until [`Console::wait_end`].
    wait: Option<(prompt::Wait, String)>,
    frame: Frame,
}

impl TerminalConsole {
    /// Starts the frame of the dialog with its title.
    pub(crate) fn new(home: Option<String>) -> Self {
        prompt::intro("update-ide");
        Self {
            home,
            wait: None,
            frame: Frame::default(),
        }
    }
}

impl Console for TerminalConsole {
    /// A line for a wait, such as "press Enter", in the mode of the terminal.
    fn read_line(&mut self) -> Result<Option<String>> {
        LineConsole.read_line()
    }

    fn write(&mut self, text: &str) {
        LineConsole.write(text);
    }

    fn select(&mut self, menu: &Menu) -> Result<Choice> {
        self.frame.prompt_starts();
        let answer = if menu.kind == MenuKind::YesNo {
            prompt::confirm(&menu.title, menu.default == 0)?.map(|yes| usize::from(!yes))
        } else {
            prompt::select(&menu.title, items(menu, self.home.as_deref()), menu.default)?
        };
        Ok(self.frame.answered(answer).map_or(Choice::Declined, Choice::Picked))
    }

    /// Writes nothing after a prompt without an answer closed the frame.
    fn message(&mut self, tone: Tone, text: &str) {
        if !self.frame.closed {
            prompt::message(tone, text.trim_start_matches('\n'));
        }
    }

    /// Esc and Ctrl+C give `None`, as the end of the input does.
    fn ask_line(&mut self, prompt: &str) -> Result<Option<String>> {
        self.frame.prompt_starts();
        let answer = prompt::text(prompt.trim_end().trim_end_matches(':'))?;
        Ok(self.frame.answered(answer))
    }

    fn wait_begin(&mut self, text: &str) {
        self.wait_end();
        self.wait = Some((prompt::wait(text), text.to_owned()));
    }

    /// Stops the spinner, and keeps its text as the line of a finished step.
    fn wait_end(&mut self) {
        if let Some((wait, text)) = self.wait.take() {
            wait.done(&text);
        }
    }

    fn end(&mut self, result: &Result<u8>) {
        match self.frame.last_line(result) {
            Some(LastLine::Done(text)) => prompt::outro(text),
            Some(LastLine::Cancel(text)) => prompt::outro_cancel(text),
            None => {}
        }
    }
}

/// The state of the frame of the dialog. `prompt` closes the frame itself after a prompt without an answer.
#[derive(Debug, Default)]
pub(crate) struct Frame {
    /// The last prompt got no answer, so the frame has its last line.
    pub(crate) closed: bool,
}

/// The last line of the frame.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub(crate) enum LastLine {
    /// The dialog reached its end.
    Done(&'static str),
    /// The dialog stopped or failed.
    Cancel(&'static str),
}

impl Frame {
    pub(crate) const fn prompt_starts(&mut self) {
        self.closed = false;
    }

    /// Returns the answer of a prompt, and notes that a prompt without an answer closed the frame.
    pub(crate) const fn answered<T>(&mut self, answer: Option<T>) -> Option<T> {
        self.closed = answer.is_none();
        answer
    }

    /// The last line for the result of the dialog: the exit code 0, [`STOPPED`] or an error. `None` when the frame is
    /// closed.
    pub(crate) const fn last_line(&self, result: &Result<u8>) -> Option<LastLine> {
        if self.closed {
            return None;
        }
        Some(match result {
            Ok(0) => LastLine::Done("Done."),
            Ok(STOPPED) => LastLine::Cancel("Stopped."),
            Ok(_) | Err(_) => LastLine::Cancel("Failed."),
        })
    }
}

/// The rows of a menu. A row starts with its group header, a path below `home` starts with `~`, and a tag ends the row.
/// The hint is empty.
pub(crate) fn items(menu: &Menu, home: Option<&str>) -> Vec<prompt::Item> {
    let mut items = Vec::with_capacity(menu.option_count());
    for group in &menu.groups {
        for option in &group.options {
            let mut label = match &group.header {
                Some(header) => format!("{header} › {}", option.label),
                None => option.label.clone(),
            };
            if let Some(detail) = &option.detail {
                label.push_str("  ");
                label.push_str(&short(detail, home));
            }
            if let Some(tag) = option.tag {
                label.push_str(&format!("  ({tag})"));
            }
            items.push(prompt::Item {
                label,
                hint: String::new(),
            });
        }
    }
    items
}

/// The path with `~` for the home directory of the user.
fn short(path: &str, home: Option<&str>) -> String {
    match home.and_then(|home| path.strip_prefix(home)) {
        Some(rest) if rest.starts_with('/') || rest.starts_with('\\') => format!("~{rest}"),
        _ => path.to_owned(),
    }
}

#[cfg(test)]
mod tests;
