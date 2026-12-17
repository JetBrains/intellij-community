// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

use crate::update::interactive::STOPPED;
use crate::update::interactive::menu::{Menu, MenuGroup, MenuKind, MenuOption};
use crate::update::interactive::terminal::{Frame, LastLine, items};

#[test]
fn a_row_names_its_group_its_path_below_the_home_as_tilde_and_its_tag() {
    let menu = Menu {
        title: "Update which IDE?".to_owned(),
        kind: MenuKind::List { prompt: "Select a home" },
        groups: vec![
            MenuGroup {
                header: Some("Alt IDE".to_owned()),
                options: vec![
                    MenuOption::new("Alt IDE 2027.1")
                        .with_detail("/Users/me/Applications/Alt IDE.app")
                        .with_tag("last used"),
                ],
            },
            MenuGroup {
                header: None,
                options: vec![
                    MenuOption::new("Another path"),
                    MenuOption::new("/Users/meme/x").with_detail("/Users/meme/x"),
                ],
            },
        ],
        default: 0,
    };
    let rows: Vec<prompt::Item> = items(&menu, Some("/Users/me"));
    let row = |label: &str| prompt::Item {
        label: label.to_owned(),
        hint: String::new(),
    };
    assert_eq!(
        rows,
        [
            row("Alt IDE › Alt IDE 2027.1  ~/Applications/Alt IDE.app  (last used)"),
            row("Another path"),
            row("/Users/meme/x  /Users/meme/x"),
        ]
    );
}

#[test]
fn a_prompt_without_an_answer_closes_the_frame_and_the_next_answer_opens_it() {
    let mut frame = Frame::default();
    assert_eq!(frame.last_line(&Ok(0)), Some(LastLine::Done("Done.")));
    frame.prompt_starts();
    assert_eq!(frame.answered(None::<usize>), None);
    assert!(frame.closed);
    assert_eq!(frame.last_line(&Ok(0)), None, "the frame is closed after Esc at the start question");
    assert_eq!(frame.last_line(&Ok(STOPPED)), None);
    frame.prompt_starts();
    assert!(!frame.closed);
    assert_eq!(frame.answered(Some(2)), Some(2));
    assert!(!frame.closed);
}

#[test]
fn the_last_line_names_the_end_a_stop_or_a_failure() {
    let frame = Frame::default();
    assert_eq!(frame.last_line(&Ok(0)), Some(LastLine::Done("Done.")));
    assert_eq!(frame.last_line(&Ok(STOPPED)), Some(LastLine::Cancel("Stopped.")));
    assert_eq!(frame.last_line(&Err(anyhow::anyhow!("no home"))), Some(LastLine::Cancel("Failed.")));
}
