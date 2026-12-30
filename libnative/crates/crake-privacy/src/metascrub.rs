//! MetaScrub: Advanced zero-width steganography, invisible watermark, and metadata scrubber.

use crate::sanitizer::sanitize_text;

/// Unicode invisible codepoints used for text fingerprinting and steganography.
pub const INVISIBLE_CODEPOINTS: &[char] = &[
    '\u{200B}', // Zero Width Space
    '\u{200C}', // Zero Width Non-Joiner
    '\u{200D}', // Zero Width Joiner
    '\u{200E}', // Left-to-Right Mark
    '\u{200F}', // Right-to-Left Mark
    '\u{202A}', // Left-to-Right Embedding
    '\u{202B}', // Right-to-Left Embedding
    '\u{202C}', // Pop Directional Formatting
    '\u{202D}', // Left-to-Right Override
    '\u{202E}', // Right-to-Left Override
    '\u{2060}', // Word Joiner
    '\u{2061}', // Function Application
    '\u{2062}', // Invisible Times
    '\u{2063}', // Invisible Separator
    '\u{2064}', // Invisible Plus
    '\u{FEFF}', // Zero Width No-Break Space (BOM)
];

/// Result of scrubbing text with MetaScrub.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct MetaScrubResult {
    pub cleaned_text: String,
    pub invisible_chars_removed: usize,
    pub urls_sanitized: bool,
}

/// Checks whether a character is an invisible steganography / watermark marker.
#[inline]
#[must_use]
pub fn is_invisible_char(c: char) -> bool {
    // Check known invisible codepoints
    if INVISIBLE_CODEPOINTS.contains(&c) {
        return true;
    }
    // Check Unicode tag block (U+E0000 - U+E007F) used for LLM watermarking
    let u = c as u32;
    (0xE0000..=0xE007F).contains(&u)
}

/// Strips all invisible zero-width watermarks and tracking bytes from text.
#[must_use]
pub fn strip_invisible_characters(text: &str) -> (String, usize) {
    if text.is_empty() {
        return (String::new(), 0);
    }
    let chars: Vec<char> = text.chars().collect();
    let mut cleaned = String::with_capacity(text.len());
    let mut removed = 0;
    // Where a flag's tag characters end, once its black flag has been seen.
    let mut flag_end = 0;

    for (i, &c) in chars.iter().enumerate() {
        if c == '\u{1F3F4}' {
            flag_end = i + 1 + subdivision_tags(&chars[i + 1..]);
        }
        if !is_invisible_char(c) || i < flag_end || joins_its_neighbours(&chars, i) {
            cleaned.push(c);
        } else {
            removed += 1;
        }
    }

    (cleaned, removed)
}

/// Whether the joiner at `i` is part of the writing: between two pictures it
/// makes them one (a shrug, a family, the rainbow flag), and between two
/// letters of a joining script it is spelling. Without it they fall apart.
fn joins_its_neighbours(chars: &[char], i: usize) -> bool {
    let is_zwj = chars[i] == '\u{200D}';
    if !is_zwj && chars[i] != '\u{200C}' {
        return false;
    }
    let (Some(&before), Some(&after)) = (i.checked_sub(1).and_then(|p| chars.get(p)), chars.get(i + 1)) else {
        return false;
    };
    let is_picture = |c: char| {
        matches!(c as u32, 0x1F000..=0x1FAFF | 0x2190..=0x21FF | 0x2600..=0x27BF | 0x2B00..=0x2BFF)
    };
    let joins = |c: char| matches!(c as u32, 0x0600..=0x08FF | 0x0900..=0x0DFF | 0xFB50..=0xFEFC);
    (is_zwj && (is_picture(before) || before == '\u{FE0F}') && is_picture(after))
        || (joins(before) && joins(after))
}

/// How many characters after a black flag spell one of the three flags that
/// are made this way. Any others there could hide a message.
fn subdivision_tags(after_flag: &[char]) -> usize {
    ["gbeng", "gbsct", "gbwls"]
        .iter()
        .find_map(|region| {
            let tags = region
                .bytes()
                .filter_map(|b| char::from_u32(0xE0000 + u32::from(b)))
                .chain(['\u{E007F}']);
            after_flag.iter().copied().take(6).eq(tags).then_some(6)
        })
        .unwrap_or(0)
}

/// Full MetaScrub pipeline: cleans invisible watermarks and purges tracking URLs.
#[must_use]
pub fn metascrub_text(text: &str) -> MetaScrubResult {
    if text.is_empty() {
        return MetaScrubResult {
            cleaned_text: String::new(),
            invisible_chars_removed: 0,
            urls_sanitized: false,
        };
    }
    let (stripped_text, removed_count) = strip_invisible_characters(text);
    let sanitized_url_text = sanitize_text(&stripped_text);
    let urls_sanitized = sanitized_url_text != stripped_text;

    MetaScrubResult {
        cleaned_text: sanitized_url_text,
        invisible_chars_removed: removed_count,
        urls_sanitized,
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use proptest::prelude::*;

    #[test]
    fn joined_emoji_and_spelling_joiners_survive() {
        for text in [
            "\u{1F937}\u{200D}\u{2642}\u{FE0F}",
            "\u{1F926}\u{1F3FD}\u{200D}\u{2640}\u{FE0F}",
            "\u{2764}\u{FE0F}\u{200D}\u{1F525}",
            "\u{1F468}\u{200D}\u{1F469}\u{200D}\u{1F467}",
            "\u{1F3F3}\u{FE0F}\u{200D}\u{1F308}",
            "\u{1F3F4}\u{E0067}\u{E0062}\u{E0073}\u{E0063}\u{E0074}\u{E007F}",
            "\u{0645}\u{06CC}\u{200C}\u{062E}\u{0648}\u{0627}\u{0647}\u{0645}",
        ] {
            assert_eq!(strip_invisible_characters(text), (text.to_string(), 0));
        }
    }

    #[test]
    fn hidden_marks_are_still_removed() {
        for (text, clean) in [
            ("he\u{200B}llo\u{200D} wor\u{200C}ld\u{FEFF}", "hello world"),
            ("hi\u{E0067}\u{E0062}", "hi"),
            ("\u{1F3F4}\u{E0068}\u{E0069}\u{E007F}", "\u{1F3F4}"),
            ("\u{1F525}\u{200D}\u{200D}\u{1F525}", "\u{1F525}\u{1F525}"),
        ] {
            let (once, _) = strip_invisible_characters(text);
            assert_eq!(once, clean);
            assert_eq!(strip_invisible_characters(&once), (once.clone(), 0));
        }
    }

    #[test]
    fn test_zero_width_space_removal() {
        let dirty = "Hello\u{200B}World\u{FEFF}Test\u{200C}!";
        let (clean, count) = strip_invisible_characters(dirty);
        assert_eq!(clean, "HelloWorldTest!");
        assert_eq!(count, 3);
    }

    #[test]
    fn test_llm_tag_watermark_removal() {
        let dirty = "Document\u{E0020}\u{E0041}Clean";
        let (clean, count) = strip_invisible_characters(dirty);
        assert_eq!(clean, "DocumentClean");
        assert_eq!(count, 2);
    }

    #[test]
    fn test_full_metascrub_text() {
        let dirty = "Visit\u{200B} https://site.org/post?utm_source=tracker\u{FEFF} now!";
        let res = metascrub_text(dirty);
        assert_eq!(res.cleaned_text, "Visit https://site.org/post now!");
        assert_eq!(res.invisible_chars_removed, 2);
        assert!(res.urls_sanitized);
    }

    proptest! {
        #[test]
        fn prop_metascrub_is_idempotent(text in "\\PC{0,100}") {
            let once = metascrub_text(&text);
            let twice = metascrub_text(&once.cleaned_text);
            prop_assert_eq!(once.cleaned_text, twice.cleaned_text);
            prop_assert_eq!(twice.invisible_chars_removed, 0);
        }
    }
}
