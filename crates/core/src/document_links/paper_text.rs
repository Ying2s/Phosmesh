/// Remove only plausible line wraps. An ordinary hyphen can be part of a real compound.
pub(super) fn join_wrapped_lines(text: &str) -> String {
    let mut result = String::with_capacity(text.len());
    let mut previous = "";
    for (index, raw) in text.lines().enumerate() {
        let line = raw.trim_end();
        if index != 0 {
            if preserve_break(previous, line) {
                result.push('\n');
            } else if result.ends_with('\u{ad}') {
                result.pop();
            } else if !compound_continuation(previous, line) && !cjk_continuation(previous, line) {
                result.push(' ');
            }
        }
        result.push_str(line);
        previous = line;
    }
    result
}

fn preserve_break(previous: &str, next: &str) -> bool {
    previous.is_empty()
        || next.is_empty()
        || previous.starts_with(char::is_whitespace)
        || next.starts_with(char::is_whitespace)
        || previous.ends_with(['.', '!', '?', ':', '。', '！', '？', '：', '；', ';'])
        || next.starts_with(['#', '[', '!', '>', '`', '|', '$', '•', '·'])
        || list_item(next)
}

fn list_item(line: &str) -> bool {
    let Some(marker) = line.split_whitespace().next() else {
        return false;
    };
    if matches!(marker, "-" | "+" | "*") {
        return true;
    }
    marker.strip_suffix(['.', ')', '、']).is_some_and(|label| {
        !label.is_empty()
            && (label.bytes().all(|c| c.is_ascii_digit())
                || (label.len() == 1 && label.starts_with(|c: char| c.is_ascii_alphabetic())))
    })
}

fn cjk_continuation(previous: &str, next: &str) -> bool {
    fn cjk(c: char) -> bool {
        matches!(c, '\u{3000}'..='\u{30ff}' | '\u{3400}'..='\u{9fff}' | '\u{f900}'..='\u{faff}' | '，' | '）' | '（')
    }
    previous.chars().next_back().is_some_and(cjk) && next.starts_with(cjk)
}

fn compound_continuation(previous: &str, next: &str) -> bool {
    previous
        .strip_suffix('-')
        .and_then(|word| word.chars().next_back())
        .is_some_and(char::is_alphabetic)
        && next.starts_with(char::is_alphabetic)
}
