use dian_core::{CardPreviewBlock, Document};
#[test]
fn preview_is_bounded_unicode_text_without_images_or_tables_or_editor_side_effects()
-> Result<(), Box<dyn std::error::Error>> {
    let mut doc = Document::new("Title".into(), "#123456".parse()?);
    doc.body="# Heading\n**bold** [link](https://example.com) ![hidden](image.png)\n\n| a | b |\n|---|---|\n| secret | table |\n".into();
    let source = doc.render()?;
    let preview = doc.text_preview();
    assert!(preview.text.contains("Heading"));
    assert!(preview.text.contains("bold link"));
    assert!(!preview.text.contains("hidden"));
    assert!(!preview.text.contains("secret"));
    assert!(!preview.truncated);
    assert_eq!(doc.render()?, source);
    doc.body = "字".repeat(1024);
    assert!(!doc.text_preview().truncated);
    doc.body = "字".repeat(1025);
    let preview = doc.text_preview();
    assert_eq!(preview.text.chars().count(), 1024);
    assert!(preview.truncated);
    Ok(())
}

#[test]
fn preview_resumes_after_hidden_blocks_and_keeps_plain_text_line_boundaries()
-> Result<(), Box<dyn std::error::Error>> {
    let mut doc = Document::new("Title".into(), "#123456".parse()?);
    doc.body = "Before ![hidden](image.png) after\n\n| header |\n|---|\n| hidden table |\n\nFollowing\nsoft  \nhard\n\nLast".into();
    assert_eq!(
        doc.text_preview().text,
        "Before  after\nFollowing\nsoft\nhard\nLast\n"
    );
    Ok(())
}

#[test]
fn card_preview_preserves_combined_inline_markdown_and_keeps_code_literal()
-> Result<(), Box<dyn std::error::Error>> {
    let mut doc = Document::new("Card".into(), "#123456".parse()?);
    doc.body = concat!(
        "开头 *斜体* ~~删除~~ <u>下划线</u> ***加粗斜体*** ",
        "<u>~~双划线~~</u> `*字面* <u>~~代码~~</u>`\n\n",
        "未闭合 <u>普通\n\n另一段 普通</u>，转义 \\<u>字面\\</u>",
    )
    .into();
    let source = doc.render()?;
    let card = doc.card_preview();
    let [
        CardPreviewBlock::Paragraph { spans },
        CardPreviewBlock::Paragraph { spans: open },
        CardPreviewBlock::Paragraph { spans: close },
    ] = card.blocks.as_slice()
    else {
        return Err("expected three paragraphs".into());
    };
    assert!(spans.iter().any(|s| s.italic && s.text == "斜体"));
    assert!(spans.iter().any(|s| s.strikethrough && s.text == "删除"));
    assert!(spans.iter().any(|s| s.underline && s.text == "下划线"));
    assert!(
        spans
            .iter()
            .any(|s| s.bold && s.italic && s.text == "加粗斜体")
    );
    assert!(
        spans
            .iter()
            .any(|s| s.underline && s.strikethrough && s.text == "双划线")
    );
    assert!(spans.iter().any(|s| {
        s.code
            && !s.italic
            && !s.underline
            && !s.strikethrough
            && s.text == "*字面* <u>~~代码~~</u>"
    }));
    assert!(open.iter().chain(close).all(|s| !s.underline));
    assert!(close.iter().any(|s| s.text.contains("<u>字面</u>")));
    assert!(!card.truncated);
    assert_eq!(doc.render()?, source);
    Ok(())
}

#[test]
fn card_preview_projects_blocks_spans_media_and_enforces_all_budgets()
-> Result<(), Box<dyn std::error::Error>> {
    let mut doc = Document::new("Card".into(), "#123456".parse()?);
    doc.body = "\
<!-- dian:block:11111111-1111-4111-8111-111111111111 -->
# 主标题
> 引用 **重点** 与 `code`
- [ ] 未勾待办
- [x] 已勾待办
- 列表条目
普通 [普通链接](https://example.com) 与 [clip](assets/demo.mp4)

Before ![secret alt](assets/a.png) after ![封面2](assets/b.webp) ![封面3](assets/c.jpg) ![封面4](assets/d.png) ![封面5](assets/e.png)
[早晨录音](assets/voice1.m4a) [](assets/voice2.aac?t=1) [](phosmesh://audio/) [vid](phosmesh://video/v1)

| h1 | h2 |
|---|---|
| secret ![inner](assets/nested.png) [t_aud](assets/tab.mp3) [t_vid](assets/tab.mp4) | cell |
"
    .into();
    let card = doc.card_preview();
    assert!(!card.truncated);
    assert_eq!(card.media.image_count, 5);
    assert_eq!(card.media.thumbnails.len(), 4);
    assert_eq!(card.media.audio_count, 3);
    assert_eq!(
        card.media.audio_labels,
        vec!["早晨录音", "voice2.aac", "语音片段"]
    );
    assert_eq!(
        card.media.audio_targets,
        vec![
            "assets/voice1.m4a",
            "assets/voice2.aac?t=1",
            "phosmesh://audio/"
        ]
    );
    assert_eq!(card.media.video_count, 2);
    assert_eq!(card.media.video_labels, vec!["clip", "vid"]);
    assert_eq!(
        card.media.video_targets,
        vec!["assets/demo.mp4", "phosmesh://video/v1"]
    );
    assert!(matches!(
        &card.blocks[0],
        CardPreviewBlock::Heading { level: 1, spans } if spans[0].text == "主标题"
    ));
    assert!(matches!(
        &card.blocks[1],
        CardPreviewBlock::Quote { spans }
            if spans.iter().any(|s| s.bold && s.text == "重点")
                && spans.iter().any(|s| !s.bold && s.code && s.text == "code")
    ));
    assert!(matches!(
        &card.blocks[2],
        CardPreviewBlock::Todo { checked: false, .. }
    ));
    assert!(matches!(
        &card.blocks[3],
        CardPreviewBlock::Todo { checked: true, .. }
    ));
    assert!(matches!(&card.blocks[4], CardPreviewBlock::ListItem { .. }));
    assert!(matches!(
        &card.blocks[5],
        CardPreviewBlock::Paragraph { spans }
            if spans.iter().any(|s| s.text.contains("Before "))
                && spans.iter().any(|s| s.text.contains("after"))
    ));
    let rendered = format!("{card:?}");
    assert!(!rendered.contains("dian:block"));
    assert!(!rendered.contains("secret"));
    assert!(!rendered.contains("nested"));
    assert!(!rendered.contains("封面"));
    assert!(!rendered.contains("t_aud"));
    assert!(!rendered.contains("t_vid"));

    // Nested quotes, list sub-items/code, empty todo, soft/hard breaks, and audio/video variants.
    doc.body = "\
> 第一段 **[a](https://example.com)b**
>
> > 嵌套引用
>
> - 引用列表
>
> ```
> quote code
> ```
>
> quote_after

- [ ]
- 父条目
  - 子列表
- loose_p1

  loose_p2
- ```
  list code
  ```

  after_code

```
standalone code
```

pre [aud
io](assets/v.ogg) post [`code_rec`](assets/clip.MP3?v=1#t=2) [w](a.wav) [o](a.opus) [extra](e.m4a) [mv](a.mov) [mk](a.mkv) [wb](a.webm) [m4](a.m4v)
"
    .into();
    let rich = doc.card_preview();
    assert!(!rich.truncated);
    assert_eq!(rich.blocks.len(), 8);
    assert!(matches!(
        &rich.blocks[0],
        CardPreviewBlock::Quote { spans }
            if spans.iter().any(|s| s.bold && s.text == "ab")
                && spans.iter().any(|s| s.text.contains("引用列表"))
                && spans.iter().any(|s| s.code && s.text.contains("quote code"))
                && spans.iter().any(|s| !s.code && s.text.contains("quote_after"))
                && spans.iter().any(|s| s.text.contains('\n'))
    ));
    assert!(matches!(
        &rich.blocks[1],
        CardPreviewBlock::Todo { checked: false, spans } if spans.is_empty()
    ));
    assert!(matches!(
        &rich.blocks[2],
        CardPreviewBlock::ListItem { spans } if spans.iter().any(|s| s.text.contains("父条目"))
    ));
    assert!(matches!(
        &rich.blocks[3],
        CardPreviewBlock::ListItem { spans } if spans.iter().any(|s| s.text.contains("子列表"))
    ));
    assert!(matches!(
        &rich.blocks[4],
        CardPreviewBlock::ListItem { spans }
            if spans.iter().any(|s| s.text.contains("loose_p1\nloose_p2"))
    ));
    assert!(matches!(
        &rich.blocks[5],
        CardPreviewBlock::ListItem { spans }
            if spans.iter().any(|s| s.code && s.text.contains("list code"))
                && spans.iter().any(|s| !s.code && s.text.contains("after_code"))
    ));
    assert!(matches!(
        &rich.blocks[6],
        CardPreviewBlock::Paragraph { spans }
            if spans.iter().all(|s| s.code)
                && spans.iter().any(|s| s.text.contains("standalone code"))
    ));
    assert!(matches!(
        &rich.blocks[7],
        CardPreviewBlock::Paragraph { spans }
            if spans.iter().any(|s| s.text.contains("pre "))
                && spans.iter().any(|s| s.text.contains("post"))
                && !spans.iter().any(|s| s.text.contains('\n'))
    ));
    assert_eq!(rich.media.audio_count, 5);
    assert_eq!(rich.media.audio_labels, vec!["audio", "code_rec", "w", "o"]);
    assert_eq!(rich.media.video_count, 4);

    doc.body = "normal **`bc`** soft\nhard\\\nline".into();
    let breaks = doc.card_preview();
    assert!(matches!(
        &breaks.blocks[0],
        CardPreviewBlock::Paragraph { spans }
            if spans.iter().any(|s| s.bold && s.code && s.text == "bc")
                && spans.iter().any(|s| !s.code && !s.bold && s.text.contains("soft\nhard\nline"))
    ));

    // Thumbnail & audio label 256-scalar cap.
    let long_url = format!("assets/{}.png", "x".repeat(300));
    let long_audio = "音".repeat(300);
    doc.body = format!("![img]({long_url}) [{long_audio}](assets/long.mp3)");
    let media_capped = doc.card_preview();
    assert_eq!(media_capped.media.thumbnails[0].chars().count(), 256);
    assert_eq!(media_capped.media.audio_labels[0].chars().count(), 256);

    // Per-block scalar cap + leading newline skip + clipped ellipsis.
    doc.body = "长".repeat(300);
    let long_block = doc.card_preview();
    assert!(long_block.truncated);
    assert_eq!(long_block.blocks.len(), 1);
    if let CardPreviewBlock::Paragraph { spans } = &long_block.blocks[0] {
        assert_eq!(spans[0].text.chars().count(), 240);
        assert_eq!(spans.last().map(|s| s.text.as_str()), Some("…"));
    } else {
        return Err("expected paragraph block".into());
    }

    // >8 blocks cap with small text, plus whitespace-only block at boundary without truncation.
    let eight_blocks = (1..=8)
        .map(|i| format!("段落 {i}"))
        .collect::<Vec<_>>()
        .join("\n\n");
    doc.body = format!("{eight_blocks}\n\n```\n   \n```");
    let eight_ws = doc.card_preview();
    assert!(!eight_ws.truncated);
    assert_eq!(eight_ws.blocks.len(), 8);

    doc.body = format!("{eight_blocks}\n\n九");
    let nine_blocks = doc.card_preview();
    assert!(nine_blocks.truncated);
    assert_eq!(nine_blocks.blocks.len(), 8);

    // >16 spans per block cap.
    doc.body = (0..20)
        .map(|i| format!("`c{i}`**b{i}**"))
        .collect::<String>();
    let many_spans = doc.card_preview();
    assert!(many_spans.truncated);
    if let CardPreviewBlock::Paragraph { spans } = &many_spans.blocks[0] {
        assert_eq!(spans.len(), 16);
    } else {
        return Err("expected span-capped paragraph".into());
    }

    // Exact 1024-scalar boundary without clipping blocks starting extra block/todo, and non-ws sets truncated.
    let exact_1024 = format!(
        "{}\n\n{}",
        (1..=4)
            .map(|_| "文".repeat(240))
            .collect::<Vec<_>>()
            .join("\n\n"),
        "字".repeat(64)
    );
    doc.body = format!("{exact_1024}\n\n- [ ] ");
    let exact_todo = doc.card_preview();
    assert!(!exact_todo.truncated);
    assert_eq!(exact_todo.blocks.len(), 5);

    doc.body = format!("{exact_1024}\n\nx");
    let exact_plus_one = doc.card_preview();
    assert!(exact_plus_one.truncated);
    assert_eq!(exact_plus_one.blocks.len(), 5);

    // Global 1024-scalar cap across <8 blocks including dropped 7th block.
    doc.body = (1..=7)
        .map(|_| "文".repeat(200))
        .collect::<Vec<_>>()
        .join("\n\n");
    let global_cap = doc.card_preview();
    assert!(global_cap.truncated);
    assert_eq!(global_cap.blocks.len(), 6);
    Ok(())
}

#[test]
fn card_preview_at_normalizes_nested_relative_media_without_changing_root_behavior()
-> Result<(), Box<dyn std::error::Error>> {
    let mut doc = Document::new("MediaCard".into(), "#123456".parse()?);
    doc.body = "\
![cover](../assets/images/11111111-1111-4111-8111-111111111111.webp)
[语音 1](../assets/audio/22222222-2222-4222-8222-222222222222.m4a)
[clip](../assets/videos/33333333-3333-4333-8333-333333333333.video.json)
![bad](../../assets/images/escape.webp)
"
    .into();
    let nested = doc.card_preview_at("sub/note.md");
    assert_eq!(nested.media.image_count, 2);
    assert_eq!(
        nested.media.thumbnails,
        vec![
            "assets/images/11111111-1111-4111-8111-111111111111.webp",
            "../../assets/images/escape.webp"
        ]
    );
    assert_eq!(nested.media.audio_count, 1);
    assert_eq!(nested.media.audio_labels, vec!["语音 1"]);
    assert_eq!(
        nested.media.audio_targets,
        vec!["assets/audio/22222222-2222-4222-8222-222222222222.m4a"]
    );
    assert_eq!(nested.media.video_count, 1);
    assert_eq!(nested.media.video_labels, vec!["clip"]);
    assert_eq!(
        nested.media.video_targets,
        vec!["assets/videos/33333333-3333-4333-8333-333333333333.video.json"]
    );

    let root = doc.card_preview();
    assert_eq!(
        root.media.audio_targets,
        vec!["../assets/audio/22222222-2222-4222-8222-222222222222.m4a"]
    );

    doc.body = (1..=5)
        .map(|i| format!("[v{i}](assets/videos/clip{i}.mp4)"))
        .collect::<Vec<_>>()
        .join(" ");
    let capped_videos = doc.card_preview();
    assert_eq!(capped_videos.media.video_count, 5);
    assert_eq!(
        capped_videos.media.video_labels,
        vec!["v1", "v2", "v3", "v4"]
    );
    assert_eq!(
        capped_videos.media.video_targets,
        vec![
            "assets/videos/clip1.mp4",
            "assets/videos/clip2.mp4",
            "assets/videos/clip3.mp4",
            "assets/videos/clip4.mp4",
        ]
    );
    Ok(())
}
