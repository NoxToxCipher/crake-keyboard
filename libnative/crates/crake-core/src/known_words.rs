//! Real words the frequency dictionary lacks: "abseil", "chillies", "rego".
//!
//! Without them every such word looked like a slip of a commoner one and was
//! replaced on space ("budgies" -> "buddies", "rostered" -> "fostered").
//! They only answer "is this a word?". Having no frequency, they are never
//! suggested, completed or glided, and they cost nothing at start-up: the list
//! is sorted text in the binary, searched in place.
//!
//! Source and licence: `data/known_words.LICENSE.txt`.

static WORDS: &str = include_str!("data/known_words.txt");

/// Everyday here and in no list: birds, Australian words. These go into the
/// dictionary itself, so they complete, glide and get corrected to as well.
pub const LOCAL_WORDS: &[&str] = &[
    "bikkies", "bilbies", "bilby", "budgerigar", "budgerigars", "budgie", "budgies", "callout", "callouts",
    "cassowaries", "cassowary", "cavies", "cavy", "cockatiel", "cockatiels", "conure", "conures", "corella",
    "corellas", "currawong", "currawongs", "eclectus", "galah", "galahs", "goanna", "goannas", "jacana", "jacanas",
    "koel", "koels", "kookaburra", "kookaburras", "laksa", "lories", "lorikeet", "lorikeets", "lory", "nonna",
    "parmy", "possum", "possums", "quokka", "quokkas", "quoll", "quolls", "rego", "roster", "rostered", "rosters",
    "subbie", "subbies", "tafe", "wallabies", "wallaby", "wombat", "wombats",
];

/// Real too, but close to everyday words, so only left alone and never offered.
const ALSO_WORDS: &[&str] =
    &["bettong", "bettongs", "dag", "dags", "dhal", "layback", "laybacks", "negs", "raws", "soba", "udon"];

/// Whether `word` (lower case) is on the list.
pub fn contains(word: &str) -> bool {
    if ALSO_WORDS.contains(&word) {
        return true;
    }
    let bytes = WORDS.as_bytes();
    let (mut lo, mut hi) = (0, bytes.len());
    while lo < hi {
        let mid = lo + (hi - lo) / 2;
        let start = bytes[lo..mid].iter().rposition(|&b| b == b'\n').map_or(lo, |i| lo + i + 1);
        let end = bytes[mid..hi].iter().position(|&b| b == b'\n').map_or(hi, |i| mid + i);
        match WORDS[start..end].cmp(word) {
            std::cmp::Ordering::Equal => return true,
            std::cmp::Ordering::Less => lo = end + 1,
            std::cmp::Ordering::Greater => hi = start,
        }
    }
    false
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn every_listed_word_is_found_and_nothing_else() {
        let words: Vec<&str> = WORDS.lines().collect();
        assert!(words.len() > 40_000);
        assert!(words.windows(2).all(|w| w[0] < w[1]), "the list must be sorted and free of repeats");
        assert!(words.iter().all(|w| contains(w)));
        for w in ["", "a", "zzzz", "the", "abseill", "absei", "rhe", "teh"] {
            assert!(!contains(w), "{w}");
        }
    }
}
