use super::*;

fn texts(b: &Block) -> String {
    b.spans.iter().map(|s| s.text.as_str()).collect()
}

#[test]
fn headings_paragraphs_and_inline_styles() {
    let md = "# Title\n\nSome **bold**, *italic*, ~~gone~~ and `code` with a [link](https://x.dev).\n";
    let b = blocks(md);
    assert_eq!(b[0].kind, BlockKind::Heading { level: 1 });
    assert_eq!(texts(&b[0]), "Title");
    assert_eq!(b[1].kind, BlockKind::Paragraph);
    assert_eq!(b[1].line, 2);
    let spans = &b[1].spans;
    assert!(spans.iter().any(|s| s.text == "bold" && s.bold));
    assert!(spans.iter().any(|s| s.text == "italic" && s.italic));
    assert!(spans.iter().any(|s| s.text == "gone" && s.strike));
    assert!(spans.iter().any(|s| s.text == "code" && s.code));
    assert!(
        spans
            .iter()
            .any(|s| s.text == "link" && s.link.as_deref() == Some("https://x.dev"))
    );
}

#[test]
fn lists_nested_ordered_and_tasks() {
    let md = "- one\n- two\n  1. inner\n  2. second\n- [x] done\n- [ ] todo\n";
    let b = blocks(md);
    let items: Vec<_> = b
        .iter()
        .map(|b| match &b.kind {
            BlockKind::ListItem {
                ordered,
                number,
                checked,
            } => (texts(b), *ordered, *number, *checked, b.list_depth),
            other => panic!("{other:?}"),
        })
        .collect();
    assert_eq!(
        items,
        vec![
            ("one".into(), false, 1, None, 0),
            ("two".into(), false, 2, None, 0),
            ("inner".into(), true, 1, None, 1),
            ("second".into(), true, 2, None, 1),
            ("done".into(), false, 3, Some(true), 0),
            ("todo".into(), false, 4, Some(false), 0),
        ]
    );
}

#[test]
fn code_blocks_quotes_rules_tables_images() {
    let md = "> quoted\n\n```rust\nfn main() {}\n```\n\n---\n\n| a | b |\n|:--|--:|\n| 1 | 2 |\n\n![logo](img.png)\n";
    let b = blocks(md);
    assert_eq!(b[0].quote_depth, 1);
    assert_eq!(texts(&b[0]), "quoted");
    assert_eq!(
        b[1].kind,
        BlockKind::Code {
            language: "rust".into()
        }
    );
    assert_eq!(texts(&b[1]), "fn main() {}");
    assert_eq!(b[2].kind, BlockKind::Rule);
    match &b[3].kind {
        BlockKind::TableRow { header, cells, align } => {
            assert!(*header);
            assert_eq!(cells.len(), 2);
            assert_eq!(align, &vec![Align::Left, Align::Right]);
        }
        other => panic!("{other:?}"),
    }
    assert!(matches!(&b[4].kind, BlockKind::TableRow { header: false, .. }));
    assert_eq!(
        b[5].kind,
        BlockKind::Image {
            source: "img.png".into(),
            link: None
        }
    );
    assert_eq!(texts(&b[5]), "logo");
}

#[test]
fn raw_html_stays_literal_text_and_images_are_never_resolved() {
    let md = "<script>alert(1)</script>\n\nText <img src=\"https://tracker.example/p.png\"> end <b onclick=\"x()\">b</b>\n\n![remote](https://tracker.example/p.png)\n";
    let b = blocks(md);
    // Raw HTML is shown as monospace source text, never interpreted.
    let all: String = b.iter().map(texts).collect::<Vec<_>>().join("|");
    assert!(all.contains("<script>alert(1)</script>"), "{all}");
    assert!(
        all.contains("<img src=\"https://tracker.example/p.png\">"),
        "{all}"
    );
    assert!(all.contains("<b onclick=\"x()\">"), "{all}");
    assert!(
        b.iter()
            .flat_map(|b| &b.spans)
            .filter(|s| s.text.contains('<'))
            .all(|s| s.code && s.link.is_none())
    );
    // An image is a block that carries its source string; nothing here fetches it.
    let image = b.last().unwrap();
    assert_eq!(
        image.kind,
        BlockKind::Image {
            source: "https://tracker.example/p.png".into(),
            link: None
        }
    );
    assert_eq!(texts(image), "remote");
}

#[test]
fn inline_image_keeps_the_text_on_both_sides_in_order() {
    let b = blocks("Before ![alt](image.png) after.\n");
    let seen: Vec<_> = b.iter().map(|b| (b.kind.clone(), texts(b))).collect();
    assert_eq!(
        seen,
        vec![
            (BlockKind::Paragraph, "Before ".to_string()),
            (
                BlockKind::Image {
                    source: "image.png".into(),
                    link: None
                },
                "alt".to_string()
            ),
            (BlockKind::Paragraph, " after.".to_string()),
        ]
    );
}

#[test]
fn a_linked_image_badge_keeps_its_link_on_the_placeholder() {
    let b = blocks("[![Build](badge.svg)](https://example.com/ci)\n");
    assert_eq!(b.len(), 1, "{b:?}");
    assert_eq!(
        b[0].kind,
        BlockKind::Image {
            source: "badge.svg".into(),
            link: Some("https://example.com/ci".into())
        }
    );
    assert_eq!(texts(&b[0]), "Build");

    // Between text, and with no alt text: the link is on the placeholder block too.
    let b = blocks("Status [![](b.svg)](http://example.com) done\n");
    let seen: Vec<_> = b.iter().map(|b| (b.kind.clone(), texts(b))).collect();
    assert_eq!(
        seen,
        vec![
            (BlockKind::Paragraph, "Status ".to_string()),
            (
                BlockKind::Image {
                    source: "b.svg".into(),
                    link: Some("http://example.com".into())
                },
                String::new()
            ),
            (BlockKind::Paragraph, " done".to_string()),
        ]
    );
}

#[test]
fn an_image_inside_an_image_description_is_flattened_into_the_outer_image() {
    let b = blocks("![outer ![inner](inner.png) tail](outer.png)\n");
    let seen: Vec<_> = b.iter().map(|b| (b.kind.clone(), texts(b))).collect();
    assert_eq!(
        seen,
        vec![(
            BlockKind::Image {
                source: "outer.png".into(),
                link: None
            },
            "outer inner tail".to_string()
        )],
        "one placeholder, for the outer image: {b:?}"
    );

    // Text around it, a link around it, and a nested image with no description of its own.
    let b =
        blocks("Before [![a ![](x.png) b ![c ![d](d.png)](c.png)](o.png)](https://example.com/ci) after\n");
    let seen: Vec<_> = b.iter().map(|b| (b.kind.clone(), texts(b))).collect();
    assert_eq!(
        seen,
        vec![
            (BlockKind::Paragraph, "Before ".to_string()),
            (
                BlockKind::Image {
                    source: "o.png".into(),
                    link: Some("https://example.com/ci".into())
                },
                "a  b c d".to_string()
            ),
            (BlockKind::Paragraph, " after".to_string()),
        ]
    );

    // The next image after it is its own placeholder again.
    let b = blocks("![o ![i](i.png)](o.png) then ![second](s.png)\n");
    let sources: Vec<_> = b
        .iter()
        .filter_map(|b| match &b.kind {
            BlockKind::Image { source, .. } => Some(source.as_str()),
            _ => None,
        })
        .collect();
    assert_eq!(sources, vec!["o.png", "s.png"]);

    // Inside a list item the placeholder stays inline, whole.
    let b = blocks("- see ![outer ![inner](inner.png) tail](outer.png) here\n");
    assert_eq!(b.len(), 1, "{b:?}");
    assert_eq!(texts(&b[0]), "see outer inner tail here");
}

#[test]
fn an_unlinked_image_and_a_non_web_linked_image_are_told_apart() {
    let plain = blocks("![alt](a.png)\n");
    assert!(matches!(&plain[0].kind, BlockKind::Image { link: None, .. }));
    // The parser keeps the destination as written; the UI decides what may open.
    let local = blocks("[![alt](a.png)](javascript:alert(1))\n");
    match &local[0].kind {
        BlockKind::Image { link, .. } => assert_eq!(link.as_deref(), Some("javascript:alert(1)")),
        other => panic!("{other:?}"),
    }
    // Text after a linked image is not linked.
    let after = blocks("[![i](i.png)](https://x.example) plain\n");
    assert!(after.last().unwrap().spans.iter().all(|s| s.link.is_none()));
}

#[test]
fn inline_image_in_a_list_item_stays_in_the_item() {
    let b = blocks("- see ![pic](p.png) here\n- next\n");
    let seen: Vec<_> = b.iter().map(|b| (texts(b), b.kind.clone())).collect();
    assert_eq!(seen.len(), 2, "{seen:?}");
    assert_eq!(seen[0].0, "see pic here");
    assert!(matches!(seen[0].1, BlockKind::ListItem { number: 1, .. }));
    assert_eq!(seen[1].0, "next");
    assert!(matches!(seen[1].1, BlockKind::ListItem { number: 2, .. }));
}

#[test]
fn inline_image_in_a_heading_keeps_the_heading_block() {
    let b = blocks("# ![logo](logo.png) Release notes\n\nbody\n");
    let seen: Vec<_> = b.iter().map(|b| (b.kind.clone(), texts(b))).collect();
    assert_eq!(
        seen,
        vec![
            (BlockKind::Heading { level: 1 }, "logo Release notes".to_string()),
            (BlockKind::Paragraph, "body".to_string()),
        ]
    );
    // Text before the image keeps its order inside the heading too.
    let b = blocks("## Hi ![x](x.png) there\n");
    assert_eq!(b.len(), 1);
    assert_eq!(b[0].kind, BlockKind::Heading { level: 2 });
    assert_eq!(texts(&b[0]), "Hi x there");
}

#[test]
fn inline_image_without_alt_shows_its_source_in_heading_and_item() {
    let h = blocks("# ![](a.png) T\n");
    assert_eq!(h[0].kind, BlockKind::Heading { level: 1 });
    assert_eq!(texts(&h[0]), "a.png T");
    let l = blocks("- ![](b.png)\n");
    assert!(matches!(l[0].kind, BlockKind::ListItem { .. }));
    assert_eq!(texts(&l[0]), "b.png");
}

#[test]
fn inline_image_in_a_table_cell_loses_nothing() {
    let t = blocks("| a |\n|---|\n| x ![i](i.png) y |\n");
    match &t[1].kind {
        BlockKind::TableRow { cells, .. } => {
            let cell: String = cells[0].iter().map(|s| s.text.as_str()).collect();
            assert_eq!(cell, "x i y");
        }
        other => panic!("{other:?}"),
    }
}

#[test]
fn standalone_html_block_is_inert_literal_text() {
    let b = blocks("<div>literal</div>");
    assert_eq!(b.len(), 1, "{b:?}");
    assert_eq!(texts(&b[0]), "<div>literal</div>");
    assert!(b[0].spans.iter().all(|s| s.code && s.link.is_none()));

    let multi = blocks("<div>\n<b>x</b>\n</div>\n\nafter\n");
    assert_eq!(texts(&multi[0]), "<div>\n<b>x</b>\n</div>");
    assert_eq!(texts(&multi[1]), "after");
}
