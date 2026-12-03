//! A tab stop's ranges are compared with arrays of one range on purpose.
#![allow(clippy::single_range_in_vec_init)]

use super::*;

fn plain(body: &str) -> Expanded {
    expand(body, ExpandOptions::default(), &|_| None)
}

/// The text a UTF-16 range covers.
fn slice(e: &Expanded, r: &Range<usize>) -> String {
    let units: Vec<u16> = e.text.encode_utf16().collect();
    String::from_utf16(&units[r.clone()]).unwrap()
}

fn stop(e: &Expanded, index: u32) -> &TabStop {
    e.stops.iter().find(|s| s.index == index).unwrap()
}

// ----- parsing the file -----------------------------------------------------------------------

#[test]
fn parses_vs_code_snippet_files() {
    let list = parse_snippets(
        r#"{
          // comments are allowed
          "For loop": { "prefix": ["for", "fori"], "body": ["for $1 in $2 {", "\t$0", "}"], "description": "Loop" },
          "One line": { "prefix": "log", "body": "console.log($1);" },
          /* block */ "No prefix": { "body": "x" },
          "Broken": { "prefix": "x" },
          "Not an object": 3,
        }"#,
    )
    .unwrap();
    let names: Vec<_> = list.iter().map(|s| s.name.as_str()).collect();
    assert_eq!(
        names,
        ["For loop", "No prefix", "One line"],
        "ordered by name; broken entries skipped"
    );
    let for_loop = &list[0];
    assert_eq!(for_loop.prefixes, ["for", "fori"]);
    assert_eq!(for_loop.body, "for $1 in $2 {\n\t$0\n}");
    assert_eq!(for_loop.description.as_deref(), Some("Loop"));
    assert!(list[1].prefixes.is_empty());
    assert_eq!(list[2].prefixes, ["log"]);
    assert_eq!(list[2].description, None);
}

#[test]
fn comment_markers_inside_strings_are_kept() {
    let list =
        parse_snippets(r#"{ "url": { "prefix": "u", "body": "https://example.com/* not a comment */" } }"#)
            .unwrap();
    assert_eq!(list[0].body, "https://example.com/* not a comment */");
}

#[test]
fn tolerates_a_bom_and_trailing_commas() {
    let src = "\u{feff}{ \"a\": { \"prefix\": [\"x\", /* c */ ], \"body\": [\"one\", \"two\",], }, }";
    let list = parse_snippets(src).unwrap();
    assert_eq!(list.len(), 1);
    assert_eq!(list[0].prefixes, ["x"]);
    assert_eq!(list[0].body, "one\ntwo");
}

#[test]
fn empty_prefixes_and_descriptions_are_dropped() {
    let list =
        parse_snippets(r#"{ "a": { "prefix": ["", "ok"], "body": "b", "description": "" } }"#).unwrap();
    assert_eq!(list[0].prefixes, ["ok"]);
    assert_eq!(list[0].description, None);
}

#[test]
fn rejects_files_that_are_not_snippet_objects() {
    assert!(matches!(parse_snippets("[1, 2]"), Err(SnippetError::NotAnObject)));
    assert!(matches!(parse_snippets("{ \"a\": "), Err(SnippetError::Json(_))));
    assert!(matches!(parse_snippets(""), Err(SnippetError::Json(_))));
    assert!(parse_snippets("{}").unwrap().is_empty());
}

// ----- tab stops and placeholders --------------------------------------------------------------

#[test]
fn text_without_stops_ends_with_the_final_cursor() {
    let e = plain("hello");
    assert_eq!(e.text, "hello");
    assert_eq!(
        e.stops,
        [TabStop {
            index: 0,
            ranges: vec![5..5],
            choices: vec![]
        }]
    );
    assert_eq!(plain("").stops[0].ranges, [0..0]);
}

#[test]
fn stops_come_in_order_with_the_final_cursor_last() {
    let e = plain("$2 $0 $1 ${3:c}");
    assert_eq!(e.stops.iter().map(|s| s.index).collect::<Vec<_>>(), [1, 2, 3, 0]);
    assert_eq!(e.text, "   c");
    assert_eq!(stop(&e, 0).ranges, [1..1]);
}

#[test]
fn placeholders_carry_their_default_text() {
    let e = plain("fn ${1:name}(${2:args}) {}");
    assert_eq!(e.text, "fn name(args) {}");
    assert_eq!(slice(&e, &stop(&e, 1).ranges[0]), "name");
    assert_eq!(slice(&e, &stop(&e, 2).ranges[0]), "args");
    assert_eq!(stop(&e, 0).ranges, [16..16], "$0 defaults to the end");
}

#[test]
fn braces_around_a_bare_number_are_a_tab_stop() {
    let e = plain("a${1}b$1c");
    assert_eq!(e.text, "abc");
    assert_eq!(stop(&e, 1).ranges, [1..1, 2..2]);
}

#[test]
fn placeholders_nest() {
    let e = plain("${1:-> ${2:()} }x");
    assert_eq!(e.text, "-> () x");
    assert_eq!(slice(&e, &stop(&e, 1).ranges[0]), "-> () ");
    assert_eq!(slice(&e, &stop(&e, 2).ranges[0]), "()");
}

#[test]
fn mirrors_show_the_placeholder_text() {
    let e = plain("${1:name} = $1; ${1}");
    assert_eq!(e.text, "name = name; name");
    let ranges = &stop(&e, 1).ranges;
    assert_eq!(ranges, &[0..4, 7..11, 13..17]);
    assert!(ranges.iter().all(|r| slice(&e, r) == "name"));
}

#[test]
fn the_placeholder_is_the_first_range_even_after_a_mirror() {
    let e = plain("$1 then ${1:value}");
    assert_eq!(e.text, "value then value");
    let ranges = &stop(&e, 1).ranges;
    assert_eq!(ranges, &[11..16, 0..5], "the placeholder first, then the mirror");
}

#[test]
fn a_second_placeholder_of_the_same_index_mirrors_the_first() {
    let e = plain("${1:a} ${1:b}");
    assert_eq!(e.text, "a a");
    assert_eq!(stop(&e, 1).ranges, [0..1, 2..3]);
}

#[test]
fn a_mirror_of_a_nested_placeholder_keeps_the_nested_stop() {
    let e = plain("${1:x ${2:y}} $1");
    assert_eq!(e.text, "x y x y");
    assert_eq!(stop(&e, 1).ranges, [0..3, 4..7]);
    assert_eq!(
        stop(&e, 2).ranges,
        [2..3, 6..7],
        "each copy of the default has its own stop 2"
    );
}

#[test]
fn every_copy_of_a_nested_stop_shows_the_same_text() {
    let e = plain("${1:a${2:b}c} = $1$0");
    assert_eq!(e.text, "abc = abc");
    assert_eq!(stop(&e, 1).ranges, [0..3, 6..9]);
    assert_eq!(stop(&e, 2).ranges, [1..2, 7..8]);
    // A mirror written before the definition: the definition's range still comes first.
    let e = plain("$1 ${1:a${2:b}c}");
    assert_eq!(e.text, "abc abc");
    assert_eq!(stop(&e, 1).ranges, [4..7, 0..3]);
    assert_eq!(stop(&e, 2).ranges, [5..6, 1..2]);
    // A bare nested tab stop and a nested choice are kept too.
    let e = plain("${1:a$2|${3|x,y|}} $1");
    assert_eq!(e.text, "a|x a|x");
    assert_eq!(stop(&e, 2).ranges, [1..1, 5..5]);
    assert_eq!(stop(&e, 3).ranges, [2..3, 6..7]);
    assert_eq!(stop(&e, 3).choices, ["x", "y"]);
}

#[test]
fn a_nested_stop_shows_its_canonical_text_in_every_copy() {
    // Stop 2 is defined first as `z`: the copy nested in stop 1 and the copy inside the `$1` mirror
    // both show `z`, never the nested placeholder's own default `b`.
    let e = plain("${2:z} ${1:a${2:b}c} = $1$0");
    assert_eq!(e.text, "z azc = azc");
    assert_eq!(stop(&e, 1).ranges, [2..5, 8..11]);
    assert_eq!(stop(&e, 2).ranges, [0..1, 3..4, 9..10]);
    // A nested choice follows the same rule.
    let e = plain("${2:z} ${1:a${2|x,y|}c} = $1$0");
    assert_eq!(e.text, "z azc = azc");
    assert_eq!(stop(&e, 2).ranges, [0..1, 3..4, 9..10]);
    // When the nested one is the first definition its own default is the canonical one.
    let e = plain("${1:a${2:b}c} = $1 ${2:z}$0");
    assert_eq!(e.text, "abc = abc b");
    assert_eq!(stop(&e, 2).ranges, [1..2, 7..8, 10..11]);
}

#[test]
fn an_empty_placeholder_does_not_hide_a_later_default() {
    let e = plain("${1:} / ${1:default}$0");
    assert_eq!(e.text, "default / default");
    assert_eq!(
        stop(&e, 1).ranges,
        [10..17, 0..7],
        "the placeholder with the default is the one Tab selects; the empty one mirrors it"
    );
    // Nothing defines a default: the first empty placeholder stays the stop.
    let e = plain("${1:}-${1:}$0");
    assert_eq!(e.text, "-");
    assert_eq!(stop(&e, 1).ranges, [0..0, 1..1]);
    // A default before the empty one is mirrored as before.
    let e = plain("${1:abc}-${1:}$0");
    assert_eq!(e.text, "abc-abc");
    assert_eq!(stop(&e, 1).ranges, [0..3, 4..7]);
}

#[test]
fn a_placeholder_may_mention_its_own_index_without_looping() {
    let e = plain("${1:a$1b}");
    assert_eq!(e.text, "ab");
}

// ----- choices ---------------------------------------------------------------------------------

#[test]
fn choices_insert_the_first_option() {
    let e = plain("-> ${1|u32,i64,String|} {");
    assert_eq!(e.text, "-> u32 {");
    let s = stop(&e, 1);
    assert_eq!(s.choices, ["u32", "i64", "String"]);
    assert_eq!(slice(&e, &s.ranges[0]), "u32");
}

#[test]
fn choice_options_can_be_empty_or_escaped() {
    let e = plain(r"[${1| ,x|}] ${2|a\,b,c\|d|}");
    assert_eq!(e.text, "[ ] a,b");
    assert_eq!(stop(&e, 1).choices, [" ", "x"]);
    assert_eq!(stop(&e, 2).choices, ["a,b", "c|d"]);
}

#[test]
fn a_mirror_of_a_choice_shows_the_first_option() {
    let e = plain("${1|a,b|} $1");
    assert_eq!(e.text, "a a");
    assert_eq!(stop(&e, 1).ranges, [0..1, 2..3]);
}

// ----- variables -------------------------------------------------------------------------------

fn vars(name: &str) -> Option<String> {
    match name {
        "TM_FILENAME" => Some("main.rs".to_owned()),
        "TM_SELECTED_TEXT" => Some(String::new()),
        "NOTE" => Some("a\nb".to_owned()),
        _ => None,
    }
}

#[test]
fn variables_expand_in_all_three_forms() {
    let e = expand(
        "$TM_FILENAME|${TM_FILENAME}|${TM_FILENAME:x}",
        ExpandOptions::default(),
        &vars,
    );
    assert_eq!(e.text, "main.rs|main.rs|main.rs");
}

#[test]
fn a_known_variable_without_a_value_uses_its_default_or_nothing() {
    let e = expand(
        "[$CLIPBOARD][${CLIPBOARD:fallback}]",
        ExpandOptions::default(),
        &vars,
    );
    assert_eq!(e.text, "[][fallback]");
    assert_eq!(
        e.stops.iter().map(|s| s.index).collect::<Vec<_>>(),
        [0],
        "no stop for a known variable"
    );
}

#[test]
fn selection_is_a_known_variable_with_or_without_a_selection() {
    let none = expand("BEGIN $SELECTION END$0", ExpandOptions::default(), &|_| None);
    assert_eq!(
        none.text, "BEGIN  END",
        "no selection: nothing, not the word SELECTION"
    );
    assert_eq!(
        none.stops.iter().map(|s| s.index).collect::<Vec<_>>(),
        [0],
        "and no synthetic stop"
    );
    let fallback = expand("${SELECTION:none}", ExpandOptions::default(), &|_| None);
    assert_eq!(fallback.text, "none");
    let some = expand("BEGIN ${SELECTION} END", ExpandOptions::default(), &|name| {
        (name == "SELECTION").then(|| "picked".to_owned())
    });
    assert_eq!(some.text, "BEGIN picked END");
}

#[test]
fn the_current_word_is_a_known_variable() {
    let word = |name: &str| (name == "TM_CURRENT_WORD").then(|| "total".to_owned());
    let e = expand("${TM_CURRENT_WORD:missing}", ExpandOptions::default(), &word);
    assert_eq!(e.text, "total");
    let e = expand("${TM_CURRENT_WORD:missing}", ExpandOptions::default(), &|_| None);
    assert_eq!(e.text, "missing");
}

#[test]
fn an_unknown_variable_becomes_a_placeholder_showing_its_name() {
    let e = expand(
        "[$SomeName][$SomeName]${2:tail}$0",
        ExpandOptions::default(),
        &vars,
    );
    assert_eq!(e.text, "[SomeName][SomeName]tail");
    assert_eq!(e.stops.iter().map(|s| s.index).collect::<Vec<_>>(), [2, 3, 0]);
    // One synthetic stop after the numbered ones; both uses are its ranges, the first being primary.
    assert_eq!(stop(&e, 3).ranges, [1..9, 11..19]);
    assert_eq!(slice(&e, &stop(&e, 3).ranges[1]), "SomeName");
}

#[test]
fn an_unknown_variable_shows_its_default_and_each_name_gets_its_own_stop() {
    let e = expand("${A:one}-${B}-$A-${1:x}", ExpandOptions::default(), &vars);
    assert_eq!(e.text, "one-B-one-x");
    assert_eq!(e.stops.iter().map(|s| s.index).collect::<Vec<_>>(), [1, 2, 3, 0]);
    assert_eq!(stop(&e, 2).ranges, [0..3, 6..9], "A: primary and mirror");
    assert_eq!(stop(&e, 3).ranges, [4..5], "B");
}

#[test]
fn a_set_variable_wins_over_the_unknown_placeholder() {
    let e = expand("$NOTE|$TM_FILENAME", ExpandOptions::default(), &vars);
    assert_eq!(e.text, "a\nb|main.rs");
    assert_eq!(e.stops.iter().map(|s| s.index).collect::<Vec<_>>(), [0]);
}

#[test]
fn an_empty_variable_counts_as_unset() {
    let e = expand(
        "${TM_SELECTED_TEXT:text}|${TM_SELECTED_TEXT}",
        ExpandOptions::default(),
        &vars,
    );
    assert_eq!(e.text, "text|");
}

#[test]
fn a_variable_default_can_hold_a_placeholder() {
    let e = expand(
        "[${TM_SELECTED_TEXT:${1:text}}](${2:url})",
        ExpandOptions::default(),
        &vars,
    );
    assert_eq!(e.text, "[text](url)");
    assert_eq!(slice(&e, &stop(&e, 1).ranges[0]), "text");
}

#[test]
fn a_set_variable_discards_the_placeholders_of_its_default() {
    let e = expand("${TM_FILENAME:${1:x}}!", ExpandOptions::default(), &vars);
    assert_eq!(e.text, "main.rs!");
    assert_eq!(
        e.stops.iter().map(|s| s.index).collect::<Vec<_>>(),
        [0],
        "no stop for the unused default"
    );
}

#[test]
fn variable_values_are_inserted_as_they_are() {
    let opts = ExpandOptions {
        indent: "    ",
        tab: "  ",
    };
    let e = expand("$NOTE", opts, &vars);
    assert_eq!(e.text, "a\nb", "a value keeps its own indentation");
}

#[test]
fn names_stop_at_the_first_non_word_character() {
    let e = expand("$TM_FILENAME.bak $CLIPBOARD_x-y", ExpandOptions::default(), &vars);
    assert_eq!(
        e.text, "main.rs.bak CLIPBOARD_x-y",
        "CLIPBOARD_x is an unknown name, not CLIPBOARD"
    );
    let e = expand("$CLIPBOARD-y", ExpandOptions::default(), &vars);
    assert_eq!(e.text, "-y");
}

#[test]
fn a_variable_transform_is_reduced_to_the_variable() {
    let e = expand(
        "${TM_FILENAME/(.*)\\.rs/$1/}.bak",
        ExpandOptions::default(),
        &vars,
    );
    assert_eq!(e.text, "main.rs.bak");
    let e = plain("a${1/x/y/g}b");
    assert_eq!(e.text, "ab");
    assert_eq!(stop(&e, 1).ranges, [1..1]);
}

#[test]
fn a_transform_with_nested_format_braces_is_consumed_whole() {
    // The documented upcase form: the `}` of `${1:/upcase}` is not the end of the transform.
    let e = expand(
        "${TM_FILENAME/(.*)/${1:/upcase}/}.bak",
        ExpandOptions::default(),
        &vars,
    );
    assert_eq!(e.text, "main.rs.bak");
    let e = expand(
        "<${TM_FILENAME/(.*)\\.rs/${1:+is rust:-other}${2:/capitalize}/g}>",
        ExpandOptions::default(),
        &vars,
    );
    assert_eq!(e.text, "<main.rs>");
    let e = plain("a${1/(.*)/${1:/upcase}/}b$0");
    assert_eq!(e.text, "ab");
    assert_eq!(stop(&e, 1).ranges, [1..1]);
}

#[test]
fn a_transform_with_escaped_delimiters_is_consumed_whole() {
    let e = expand(
        "${TM_FILENAME/a\\/b/x\\/y\\}z/g}!",
        ExpandOptions::default(),
        &vars,
    );
    assert_eq!(e.text, "main.rs!");
    // A `$` in the format that opens no `${` leaves the braces balanced.
    let e = expand("${TM_FILENAME/(.*)/$1-$0/}!", ExpandOptions::default(), &vars);
    assert_eq!(e.text, "main.rs!");
}

#[test]
fn a_transform_in_a_default_does_not_end_the_default_early() {
    let e = expand(
        "${CLIPBOARD:${TM_FILENAME/(.*)/${1:/upcase}/}}!",
        ExpandOptions::default(),
        &vars,
    );
    assert_eq!(e.text, "main.rs!");
}

// ----- escaping --------------------------------------------------------------------------------

#[test]
fn escapes_make_dollar_brace_and_backslash_literal() {
    let e = plain(r"cost \$1 \${2:x} \} \\ \n");
    assert_eq!(e.text, r"cost $1 ${2:x} } \ \n");
    assert_eq!(e.stops.len(), 1, "no tab stop came out of the escaped text");
}

#[test]
fn a_lone_dollar_or_brace_is_text() {
    let e = plain("$ $! } ${ ${} ${-} a$");
    assert_eq!(e.text, "$ $! } ${ ${} ${-} a$");
}

#[test]
fn an_escaped_brace_does_not_close_a_placeholder() {
    let e = plain(r"${1:a\}b}c");
    assert_eq!(e.text, "a}bc");
    assert_eq!(slice(&e, &stop(&e, 1).ranges[0]), "a}b");
}

#[test]
fn unterminated_forms_do_not_panic() {
    for body in [
        "${1:abc",
        "${1|a,b",
        "${",
        "$",
        "${TM_FILENAME",
        "${1/x",
        "\\",
        "${1:${2:${3:",
    ] {
        let e = plain(body);
        assert!(!e.stops.is_empty(), "{body}");
    }
    assert_eq!(plain("${1:abc").text, "abc");
    assert_eq!(plain("${1|a,b").text, "a");
}

#[test]
fn huge_tab_stop_numbers_saturate() {
    let e = plain("$99999999999999999999");
    assert_eq!(e.stops.iter().map(|s| s.index).collect::<Vec<_>>(), [u32::MAX, 0]);
}

// ----- indentation -----------------------------------------------------------------------------

#[test]
fn new_lines_follow_the_current_indentation_and_leading_tabs_become_the_editor_tab() {
    let opts = ExpandOptions {
        indent: "  ",
        tab: "    ",
    };
    let e = expand("if ($1) {\n\t$0\n}", opts, &|_| None);
    assert_eq!(e.text, "if () {\n      \n  }");
    assert_eq!(
        stop(&e, 0).ranges,
        [14..14],
        "the final cursor sits after the indentation"
    );
}

#[test]
fn only_leading_tabs_are_converted() {
    let opts = ExpandOptions {
        indent: "",
        tab: "    ",
    };
    let e = expand("a\tb\n\t\tc\td", opts, &|_| None);
    assert_eq!(e.text, "a\tb\n        c\td");
}

#[test]
fn a_real_tab_is_kept_when_the_editor_indents_with_tabs() {
    let opts = ExpandOptions {
        indent: "\t",
        tab: "\t",
    };
    let e = expand("{\n\t$0\n}", opts, &|_| None);
    assert_eq!(e.text, "{\n\t\t\n\t}");
}

#[test]
fn nested_placeholders_follow_the_indentation_too() {
    let opts = ExpandOptions {
        indent: "  ",
        tab: "\t",
    };
    let e = expand("${1:a\nb}", opts, &|_| None);
    assert_eq!(e.text, "a\n  b");
    assert_eq!(stop(&e, 1).ranges, [0..5]);
}

// ----- offsets are UTF-16 ----------------------------------------------------------------------

#[test]
fn offsets_count_utf16_code_units() {
    // "😀" is two UTF-16 units and four UTF-8 bytes; "é" is one unit and two bytes.
    let e = plain("😀é${1:ж😀}z$2");
    assert_eq!(e.text, "😀éж😀z");
    let first = &stop(&e, 1).ranges[0];
    assert_eq!(first, &(3..6));
    assert_eq!(slice(&e, first), "ж😀");
    assert_eq!(stop(&e, 2).ranges, [7..7]);
    assert_eq!(stop(&e, 0).ranges, [7..7]);
}

#[test]
fn indentation_with_astral_characters_is_counted_in_units() {
    let opts = ExpandOptions {
        indent: "😀",
        tab: "\t",
    };
    let e = expand("a\n${1:b}", opts, &|_| None);
    assert_eq!(e.text, "a\n😀b");
    assert_eq!(stop(&e, 1).ranges, [4..5]);
}

// ----- the built-in files ----------------------------------------------------------------------

/// The snippets shipped in the APK must parse and expand: this is the same
/// directory the app packs as assets.
#[test]
fn the_built_in_snippet_files_parse_and_expand() {
    let dir =
        std::path::Path::new(env!("CARGO_MANIFEST_DIR")).join("../../android/app/src/main/assets/snippets");
    let mut languages = Vec::new();
    for entry in std::fs::read_dir(&dir).unwrap() {
        let path = entry.unwrap().path();
        let source = std::fs::read_to_string(&path).unwrap();
        let list = parse_snippets(&source).unwrap_or_else(|e| panic!("{}: {e}", path.display()));
        assert!(list.len() >= 5, "{} has too few snippets", path.display());
        for snippet in &list {
            assert!(
                !snippet.prefixes.is_empty(),
                "{}: {} has no prefix",
                path.display(),
                snippet.name
            );
            let e = expand(
                &snippet.body,
                ExpandOptions {
                    indent: "  ",
                    tab: "    ",
                },
                &|_| None,
            );
            assert!(!e.text.is_empty(), "{}: {}", path.display(), snippet.name);
            assert_eq!(e.stops.last().map(|s| s.index), Some(0));
        }
        languages.push(path.file_stem().unwrap().to_string_lossy().into_owned());
    }
    languages.sort();
    assert_eq!(
        languages,
        ["javascript", "markdown", "python", "rust", "typescript"]
    );
}

#[test]
fn the_rust_fn_snippet_expands_with_nested_placeholders() {
    let list = parse_snippets(include_str!(
        "../../../../android/app/src/main/assets/snippets/rust.json"
    ))
    .unwrap();
    let f = list.iter().find(|s| s.prefixes == ["fn"]).unwrap();
    let e = expand(
        &f.body,
        ExpandOptions {
            indent: "",
            tab: "    ",
        },
        &|_| None,
    );
    assert_eq!(e.text, "fn name() -> () {\n    \n}");
    assert_eq!(
        e.stops.iter().map(|s| s.index).collect::<Vec<_>>(),
        [1, 2, 3, 4, 0]
    );
    assert_eq!(slice(&e, &stop(&e, 3).ranges[0]), "-> () ");
}

#[test]
fn the_rust_println_snippet_keeps_its_braces_inside_the_placeholder() {
    let list = parse_snippets(include_str!(
        "../../../../android/app/src/main/assets/snippets/rust.json"
    ))
    .unwrap();
    let p = list.iter().find(|s| s.prefixes == ["println"]).unwrap();
    let e = expand(&p.body, ExpandOptions::default(), &|_| None);
    assert_eq!(e.text, "println!(\"{value:?}\");");
    assert_eq!(slice(&e, &stop(&e, 1).ranges[0]), "{value:?}");
    assert_eq!(slice(&e, &stop(&e, 2).ranges[0]), "value");
}
