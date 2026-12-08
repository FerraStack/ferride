//! A tab stop's ranges are compared with arrays of one range on purpose.
#![allow(clippy::single_range_in_vec_init)]

use super::*;

/// `expand` for bodies that are within the limits (the limits have their own cases at the end).
fn expand(body: &str, options: ExpandOptions<'_>, variables: &dyn Fn(&str) -> Option<String>) -> Expanded {
    super::expand(body, options, variables).unwrap()
}

fn plain(body: &str) -> Expanded {
    expand(body, ExpandOptions::default(), &|_| None)
}

fn refused(body: &str) -> ExpandError {
    super::expand(body, ExpandOptions::default(), &|_| None).unwrap_err()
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
            places: vec![Place { id: 0, parent: None }],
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
            assert!(
                snippet
                    .prefixes
                    .iter()
                    .all(|p| p.encode_utf16().count() <= MAX_PREFIX),
                "{}: {} has a prefix longer than an import accepts",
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

// ----- limits -----------------------------------------------------------------------------------

/// `${1:$2$2}${2:$3$3}…${n:x}`: stop `i` shows stop `i + 1` twice, so stop 1 alone is 2^(n-1) copies.
fn chained(n: usize) -> String {
    let mut body = String::new();
    for i in 1..n {
        let next = i + 1;
        body.push_str(&format!("${{{i}:${next}${next}}}"));
    }
    body.push_str(&format!("${{{n}:x}}"));
    body
}

#[test]
fn defaults_that_show_each_other_twice_are_refused_instead_of_rendered() {
    assert_eq!(
        plain(&chained(8)).text,
        "x".repeat(255),
        "a small chain: 128 + 64 + … + 1 copies"
    );
    // 27 links, about 300 bytes: 2^26 copies of stop 27 for stop 1 alone, 2^27 for the body.
    let body = chained(27);
    assert!(body.len() < 400);
    assert_eq!(refused(&body), ExpandError::TooManyRanges);
}

#[test]
fn placeholders_nested_too_deep_are_refused() {
    let nested = |n: usize| {
        let open: String = (1..=n).map(|i| format!("${{{i}:")).collect();
        format!("{open}x{}", "}".repeat(n))
    };
    assert_eq!(plain(&nested(MAX_DEPTH)).text, "x");
    assert_eq!(refused(&nested(MAX_DEPTH + 1)), ExpandError::TooDeep);
    assert_eq!(refused(&nested(100_000)), ExpandError::TooDeep);
}

#[test]
fn defaults_that_refer_down_a_long_chain_are_refused() {
    // `${1:$2}${2:$3}…`: each stop shows the next one, so the nesting is as long as the chain.
    let chain = |n: usize| {
        let links: String = (1..n).map(|i| format!("${{{i}:${}}}", i + 1)).collect();
        format!("{links}${{{n}:x}}")
    };
    assert_eq!(
        plain(&chain(10)).text,
        "x".repeat(10),
        "every stop shows the last one's text"
    );
    assert_eq!(refused(&chain(MAX_DEPTH * 4)), ExpandError::TooDeep);
}

#[test]
fn text_beyond_the_output_limit_is_refused() {
    let at_limit = |_: &str| Some("x".repeat(MAX_OUTPUT));
    assert_eq!(
        expand("$CLIPBOARD", ExpandOptions::default(), &at_limit)
            .text
            .len(),
        MAX_OUTPUT
    );
    let over = |_: &str| Some("x".repeat(MAX_OUTPUT + 1));
    let e = super::expand("$CLIPBOARD", ExpandOptions::default(), &over).unwrap_err();
    assert_eq!(e, ExpandError::TooLong);
}

#[test]
fn more_ranges_than_the_limit_are_refused() {
    // The total over every stop counts, the final cursor too, written or implicit.
    let total = |e: &Expanded| e.stops.iter().map(|s| s.ranges.len()).sum::<usize>();
    let with_end = format!("{}$0", "$1".repeat(MAX_RANGES - 1));
    assert_eq!(total(&plain(&with_end)), MAX_RANGES, "at the limit, $0 written");
    assert_eq!(
        total(&plain(&"$1".repeat(MAX_RANGES - 1))),
        MAX_RANGES,
        "at the limit, $0 implicit"
    );
    assert_eq!(
        refused(&format!("{}$0", "$1".repeat(MAX_RANGES))),
        ExpandError::TooManyRanges,
        "one above, $0 written"
    );
    assert_eq!(
        refused(&"$1".repeat(MAX_RANGES)),
        ExpandError::TooManyRanges,
        "one above: the implicit $0 is the 4,097th range"
    );
    let spread = format!("{}{}$0", "$1".repeat(MAX_RANGES / 2), "$2".repeat(MAX_RANGES / 2));
    assert_eq!(refused(&spread), ExpandError::TooManyRanges, "across stops");
}

#[test]
fn the_output_limit_is_checked_before_each_append_not_after() {
    // 16,384 newlines after a 65,536-unit indentation would be 1,073,758,209 units. It is refused
    // within the limit: the text built never passes MAX_OUTPUT (it only grows, so its final length
    // is its peak), and nothing near a gigabyte is allocated.
    let indent = " ".repeat(65_536);
    let body = format!("x{}", "\n".repeat(16_384));
    let options = ExpandOptions {
        indent: &indent,
        tab: "\t",
    };
    let (result, built) = expand_measured(&body, options, &|_| None);
    assert_eq!(result.unwrap_err(), ExpandError::TooLong);
    assert!(built <= MAX_OUTPUT, "built {built} bytes before refusing");
    assert!(
        built >= MAX_OUTPUT - 65_537,
        "it ran right up to the limit, {built}"
    );

    // The same budget holds for a leading tab turned into a wide tab, and for a variable value.
    let wide_tab = " ".repeat(1 << 16);
    let tabs = format!("\n{}", "\t".repeat(100));
    let (result, built) = expand_measured(
        &tabs,
        ExpandOptions {
            indent: "",
            tab: &wide_tab,
        },
        &|_| None,
    );
    assert_eq!(result.unwrap_err(), ExpandError::TooLong);
    assert!(built <= MAX_OUTPUT, "built {built} bytes");
    let huge = |_: &str| Some("é".repeat(MAX_OUTPUT));
    let (result, built) = expand_measured("a$CLIPBOARD", ExpandOptions::default(), &huge);
    assert_eq!(result.unwrap_err(), ExpandError::TooLong);
    assert_eq!(built, 1, "the value was refused before it was appended");

    // Exactly at the limit still works: 2 units for each of 524,288 lines (a newline and one space).
    let at_limit = "\n".repeat(MAX_OUTPUT / 2);
    let ok = expand(
        &at_limit,
        ExpandOptions {
            indent: " ",
            tab: "\t",
        },
        &|_| None,
    );
    assert_eq!(ok.text.encode_utf16().count(), MAX_OUTPUT);
}

#[test]
fn more_steps_than_the_limit_are_refused() {
    // Known variables without a value make no range and no text: only steps.
    assert_eq!(
        refused(&"$CLIPBOARD".repeat(MAX_STEPS + 1)),
        ExpandError::TooComplex
    );
}

#[test]
fn a_refusal_names_what_was_exceeded() {
    for e in [
        ExpandError::TooDeep,
        ExpandError::TooLong,
        ExpandError::TooManyRanges,
        ExpandError::TooComplex,
    ] {
        assert!(e.to_string().starts_with("it "), "{e}");
    }
}

// ----- the order and nesting of ranges -----------------------------------------------------------

#[test]
fn ranges_know_their_place_in_the_body() {
    let e = plain("$2$1$0");
    let id = |n: u32| stop(&e, n).places[0].id;
    assert!(id(2) < id(1) && id(1) < id(0), "source order, not stop order");

    let e = plain("${1:$2}");
    assert_eq!(stop(&e, 2).places[0].parent, Some(stop(&e, 1).places[0].id));
    assert_eq!(stop(&e, 1).places[0].parent, None);

    // `${2:${3:x}}`: stop 2 and stop 3 are the same text, and 3 is inside 2, in both copies.
    let e = plain("${1:a} ${2:${3:x}} = $2$0");
    let (two, three) = (stop(&e, 2), stop(&e, 3));
    assert_eq!(two.ranges, three.ranges);
    assert_eq!(three.places[0].parent, Some(two.places[0].id));
    assert_eq!(three.places[1].parent, Some(two.places[1].id));
    assert_eq!(two.places[0].parent, None);
    assert_eq!(two.places[1].parent, None);
    for s in &e.stops {
        assert_eq!(s.places.len(), s.ranges.len());
    }
}

// ----- importing a file -------------------------------------------------------------------------

#[test]
fn an_import_is_refused_whole_unless_every_entry_is_a_snippet() {
    let ok =
        r#"{ "a": { "prefix": ["x"], "body": ["one", "two"], "description": "d" }, "b": { "body": "y" } }"#;
    let list = parse_snippets_strict(ok).unwrap();
    assert_eq!(
        list.iter().map(|s| s.name.as_str()).collect::<Vec<_>>(),
        ["a", "b"]
    );
    assert_eq!(list[0].body, "one\ntwo");
    assert_eq!(list[0].prefixes, ["x"]);
    assert!(list[1].prefixes.is_empty());

    let too_deep = format!(r#"{{ "a": {{ "prefix": "x", "body": "{}" }} }}"#, chained(27));
    let refused_files = [
        (
            "an unrelated settings file",
            r#"{ "editor.tabSize": 4 }"#.to_owned(),
        ),
        (
            "a body line that is not text",
            r#"{ "a": { "body": ["one", 2] } }"#.to_owned(),
        ),
        (
            "a prefix that is not text",
            r#"{ "a": { "prefix": ["x", 1], "body": "y" } }"#.to_owned(),
        ),
        (
            "a prefix of another kind",
            r#"{ "a": { "prefix": 3, "body": "y" } }"#.to_owned(),
        ),
        (
            "a description that is not text",
            r#"{ "a": { "body": "y", "description": 1 } }"#.to_owned(),
        ),
        ("no body", r#"{ "a": { "prefix": "x" } }"#.to_owned()),
        ("a body of another kind", r#"{ "a": { "body": 7 } }"#.to_owned()),
        (
            "one entry that is not an object",
            r#"{ "a": { "body": "x" }, "b": 3 }"#.to_owned(),
        ),
        ("no entries", "{}".to_owned()),
        ("a list", "[1]".to_owned()),
        ("not JSON", "{ nope".to_owned()),
        ("a body that can't be expanded", too_deep),
    ];
    for (what, source) in &refused_files {
        assert!(parse_snippets_strict(source).is_err(), "{what} is refused");
    }
    // The reader of the files the user keeps still skips what it can't use.
    let lenient = parse_snippets(r#"{ "a": { "body": ["one", 2] }, "b": 3 }"#).unwrap();
    assert_eq!(lenient.len(), 1);
    assert_eq!(lenient[0].body, "one");
}

#[test]
fn a_refused_import_says_which_snippet_and_why() {
    let e = parse_snippets_strict(r#"{ "ok": { "body": "x" }, "Broken one": { "body": ["a", 2] } }"#)
        .unwrap_err();
    let text = e.to_string();
    assert!(text.contains("Broken one") && text.contains("not text"), "{text}");
}

#[test]
fn an_import_with_a_comment_that_never_closes_is_refused() {
    let valid = r#"{ "a": { "prefix": "a", "body": "x" } }"#;
    assert!(parse_snippets_strict(valid).is_ok());
    for (what, tail) in [
        ("an unterminated block comment", "\n/* never closed"),
        ("one that stops at a star", "\n/* never closed *"),
        ("a bare opener", "/*"),
    ] {
        let source = format!("{valid}{tail}");
        let e = parse_snippets_strict(&source).unwrap_err();
        assert!(e.to_string().contains("never closed"), "{what}: {e}");
    }
    // Inside the object, before a trailing comma, in the middle of an entry: still refused.
    let inside = r#"{ "a": { "body": "x" }, /* open"#;
    assert!(parse_snippets_strict(inside).is_err());
    // Closed comments and comment markers inside strings are fine.
    let closed = r#"{ /* one */ "a": { "body": "/* not a comment" } /* two */ }"#;
    assert_eq!(parse_snippets_strict(closed).unwrap()[0].body, "/* not a comment");
    // The reader of the files already installed keeps its old leniency.
    assert!(parse_snippets(&format!("{valid}\n/* never closed")).is_ok());
}

#[test]
fn a_comment_separates_tokens_and_a_comma_needs_a_member_before_it() {
    // Malformed JSONC the cleaner used to repair into something valid is refused, by both readers.
    for (what, source) in [
        (
            "a comma alone in an array",
            r#"{"Replacement":{"prefix":[,],"body":"new"}}"#,
        ),
        (
            "a leading comma in an array",
            r#"{"a":{"prefix":[,"x"],"body":"new"}}"#,
        ),
        ("two trailing commas", r#"{"a":{"prefix":["x",,],"body":"new"}}"#),
        ("a comma alone in an object", r#"{"a":{,"body":"new"}}"#),
        ("a comma after a colon", r#"{"a":{"body":,"new"}}"#),
        ("a leading comma in the file", r#"{,"a":{"body":"new"}}"#),
        (
            "a block comment inside a literal",
            r#"{"a":{"body":"x","flag":tr/**/ue}}"#,
        ),
        (
            "a line comment inside a literal",
            "{\"a\":{\"body\":\"x\",\"flag\":tr// c\nue}}",
        ),
        (
            "a block comment inside a number",
            r#"{"a":{"body":"x","n":1/**/2}}"#,
        ),
    ] {
        assert!(parse_snippets_strict(source).is_err(), "{what} is refused");
        assert!(
            parse_snippets(source).is_err(),
            "{what} is refused by the lenient reader too"
        );
    }
    // Valid JSONC keeps working: trailing commas (after strings, numbers, closed values, with
    // comments between), comments between tokens, and comment markers inside strings.
    let valid = "{ // c\n \"a\": { \"prefix\": [\"x\", /* two */ \"y\", /* end */ ], \"body\": [\"one\",], \"n\": 1, \"o\": {}, },\n /* tail */ }";
    let list = parse_snippets_strict(valid).unwrap();
    assert_eq!(list.len(), 1);
    assert_eq!(list[0].prefixes, ["x", "y"]);
    assert_eq!(list[0].body, "one");
    let flag = r#"{"a":{"body":"x","flag":true/**/,}}"#;
    assert!(parse_snippets_strict(flag).is_ok());
}

#[test]
fn a_line_comment_ends_at_lf_crlf_or_a_lone_cr() {
    for (what, eol) in [("LF", "\n"), ("CRLF", "\r\n"), ("a lone CR", "\r")] {
        // The comment ends with the line: the key after it is read, by both readers.
        let after = format!("{{ // a comment{eol}\"a\": {{ \"prefix\": \"p\", \"body\": \"x\" }} }}");
        for (reader, list) in [
            ("strict", parse_snippets_strict(&after).unwrap()),
            ("lenient", parse_snippets(&after).unwrap()),
        ] {
            assert_eq!(
                list.len(),
                1,
                "{what}, {reader}: the key after the comment is kept"
            );
            assert_eq!(list[0].name, "a", "{what}, {reader}");
        }
        // A comment before a trailing comma (the look-ahead skips it the same way).
        let trailing =
            format!("{{ \"a\": {{ \"prefix\": \"p\", \"body\": \"x\", // last{eol}}}, // end{eol}}}");
        assert_eq!(
            parse_snippets_strict(&trailing).unwrap().len(),
            1,
            "{what}: trailing comma"
        );
        // A comment hides what is on its own line only: the entry that is commented out is not there,
        // and the one on the next line is.
        let hidden =
            format!("{{ // \"gone\": {{ \"body\": \"no\" }},{eol}\"kept\": {{ \"body\": \"yes\" }} }}");
        let list = parse_snippets_strict(&hidden).unwrap();
        assert_eq!(
            list.iter().map(|s| s.name.as_str()).collect::<Vec<_>>(),
            ["kept"],
            "{what}: the commented-out entry stays out and the next line's stays in"
        );
        // A comment that swallowed the rest of the file made an empty object: it must stay an error.
        let swallowed = format!("{{ \"a\": {{ \"body\": \"x\" }}, // \"b\": {{ \"body\": \"y\" }}{eol}}}");
        assert_eq!(
            parse_snippets_strict(&swallowed).unwrap().len(),
            1,
            "{what}: swallowed"
        );
        // A line comment inside a literal still separates tokens: `tr// c<eol>ue` is not `true`.
        let literal = format!("{{\"a\":{{\"body\":\"x\",\"flag\":tr// c{eol}ue}}}}");
        assert!(
            parse_snippets_strict(&literal).is_err(),
            "{what}: comment inside a literal"
        );
    }
    // The old false OK: with a lone CR the comment used to run to the end of the file, taking the
    // keys after it, and the import still reported success with the entries before it.
    let source = "{ \"a\": { \"body\": \"x\" }, // note\r \"b\": { \"body\": \"y\" } }";
    let names: Vec<_> = parse_snippets_strict(source)
        .unwrap()
        .into_iter()
        .map(|s| s.name)
        .collect();
    assert_eq!(
        names,
        ["a", "b"],
        "the key after a CR-ended comment is not hidden"
    );
}

#[test]
fn an_import_refuses_a_prefix_longer_than_the_completion_window_can_replace() {
    let at = |n: usize| format!(r#"{{ "a": {{ "prefix": ["{}"], "body": "x" }} }}"#, "a".repeat(n));
    let at_limit = parse_snippets_strict(&at(MAX_PREFIX)).unwrap();
    assert_eq!(at_limit[0].prefixes[0].len(), MAX_PREFIX);
    let e = parse_snippets_strict(&at(MAX_PREFIX + 1))
        .unwrap_err()
        .to_string();
    assert!(
        e.contains("\"a\"") && e.contains("longer than 64 UTF-16 units"),
        "{e}"
    );
    assert!(
        !e.contains("characters"),
        "the limit is not counted in characters: {e}"
    );
    // A string prefix and one of several are checked alike; the limit counts UTF-16 units, as Kotlin does.
    let one = format!(
        r#"{{ "a": {{ "prefix": "{}", "body": "x" }} }}"#,
        "a".repeat(MAX_PREFIX + 1)
    );
    assert!(parse_snippets_strict(&one).is_err());
    let second = format!(
        r#"{{ "a": {{ "prefix": ["ok", "{}"], "body": "x" }} }}"#,
        "a".repeat(MAX_PREFIX + 1)
    );
    assert!(parse_snippets_strict(&second).is_err());
    let astral = format!(
        r#"{{ "a": {{ "prefix": "{}", "body": "x" }} }}"#,
        "\u{1F600}".repeat(MAX_PREFIX / 2 + 1)
    );
    let e = parse_snippets_strict(&astral).unwrap_err().to_string();
    assert!(
        e.contains("longer than 64 UTF-16 units (the emoji 😀, U+1F600, counts as 2)"),
        "33 of U+1F600 are 66 UTF-16 units: {e}"
    );
    // "An emoji" has no one length: 👩‍💻 (two emoji and a joiner) is 5 units, so 12 of them and 4
    // letters are at the limit and 13 of them are past it.
    let joined = |prefix: String| format!(r#"{{ "a": {{ "prefix": "{prefix}", "body": "x" }} }}"#);
    let woman_technologist = "\u{1F469}\u{200D}\u{1F4BB}";
    assert!(parse_snippets_strict(&joined(woman_technologist.repeat(12) + "abcd")).is_ok());
    assert!(parse_snippets_strict(&joined(woman_technologist.repeat(13))).is_err());
    // The file the user keeps by hand still loads whatever the prefix length.
    assert_eq!(parse_snippets(&at(MAX_PREFIX + 1)).unwrap().len(), 1);
}

#[test]
fn an_import_refuses_a_key_written_twice_in_any_object() {
    for (what, key, source) in [
        (
            "an entry whose later value hides a number",
            "a",
            r#"{"a":4,"a":{"body":"new"}}"#,
        ),
        (
            "two entries of one name",
            "a",
            r#"{"a":{"body":"x"},"b":{"body":"y"},"a":{"body":"z"}}"#,
        ),
        (
            "a prefix that hides a number",
            "prefix",
            r#"{"a":{"prefix":4,"prefix":"r","body":"new"}}"#,
        ),
        ("two bodies", "body", r#"{"a":{"body":7,"body":"new"}}"#),
        (
            "the same key spelled with an escape",
            "body",
            r#"{"a":{"body":"x","bod\u0079":"y"}}"#,
        ),
        (
            "an object in a list in an unread field",
            "k",
            r#"{"a":{"body":"x","extra":[{"j":1},{"k":1,"k":2}]}}"#,
        ),
        (
            "a comment between the key and its colon",
            "n",
            "{\"a\":{\"body\":\"x\",\"n\" /* c */ :1,\"n\" // c\n :2,},}",
        ),
    ] {
        let e = parse_snippets_strict(source).unwrap_err().to_string();
        assert_eq!(
            e,
            format!("the key \"{key}\" is written twice in the same object"),
            "{what}"
        );
    }
    // One name in different objects, and braces, quotes and colons inside strings, are no repeat.
    let fine = r#"{"body":{"body":"{\"body\": 1, \"body\": 2}","description":"a: \\","extra":[{"k":1},{"k":2},"k","k"]},"b":{"body":"y","prefix":["b","b"]}}"#;
    assert_eq!(parse_snippets_strict(fine).unwrap().len(), 2);
    // The reader of the files the user keeps by hand still takes the last value.
    assert_eq!(parse_snippets(r#"{"a":4,"a":{"body":"new"}}"#).unwrap().len(), 1);
}
