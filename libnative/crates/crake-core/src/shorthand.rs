//! English SMS, Chat, and Internet Slang Shorthand Lexicon.
//! Binary search lookup table for instant zero-latency slang expansion.

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct ShorthandEntry {
    pub code: &'static str,
    pub expansion: &'static str,
    pub is_autocorrect: bool,
}

// 2026-09-18 hunt: also suggestion-only — codes one slip from a top-band
// word (np/no, gl/go, bf/be, rn/run, nw/now, ty/try, yt/yet, op/top,
// irl/girl, cu/cut, tg/tv, rt/art), codes that are shipped words (asap,
// faq, nsfw, stfu, yolo), and spelled-out profanity (ffs, fml, omfg, idgaf,
// htf, ptfo): people abbreviate those on purpose. Brand casing: YouTube,
// Facebook. Typed ALL-CAPS codes never expand (see the shorthand arm).
// Suggestion-only codes (2026-09-13 sweep): a code that is itself a common
// word (aka, rip, til, sec, wtf) or one adjacent-key slip from a top-tier
// word (alr/all, atm/at, dnd/end, eta/eat, idts/its, ofc/off, otp/top,
// sup/up, json/son, wth/with, ik/ok) must never auto-expand on space —
// "rip" became "rest in peace" and "with" mistyped as "wth" became "what
// the hell". The expansion stays one tap away in the strip.
// 2026-12-30: also suggestion-only, the ones people write as they are and
// mean as nouns or names (dm, diy, gf, fb, fomo, ootd, tldr, Tia, ...).
// "Sent you a dm" became "Sent you a direct message".
pub const SHORTHAND_LEXICON: &[ShorthandEntry] = &[
    ShorthandEntry { code: "!=", expansion: "≠", is_autocorrect: true },
    ShorthandEntry { code: "!btc", expansion: "₿", is_autocorrect: true },
    ShorthandEntry { code: "!eth", expansion: "Ξ", is_autocorrect: true },
    ShorthandEntry { code: "!sol", expansion: "◎", is_autocorrect: true },
    ShorthandEntry { code: "!xmr", expansion: "ɱ", is_autocorrect: true },
    ShorthandEntry { code: "(c)", expansion: "©", is_autocorrect: true },
    ShorthandEntry { code: "(r)", expansion: "®", is_autocorrect: true },
    ShorthandEntry { code: "(tm)", expansion: "™", is_autocorrect: true },
    ShorthandEntry { code: "+-", expansion: "±", is_autocorrect: true },
    ShorthandEntry { code: "--", expansion: "—", is_autocorrect: true },
    ShorthandEntry { code: "-->", expansion: "→", is_autocorrect: true },
    ShorthandEntry { code: "->", expansion: "→", is_autocorrect: true },
    ShorthandEntry { code: ".btc", expansion: "₿", is_autocorrect: true },
    ShorthandEntry { code: ".eth", expansion: "Ξ", is_autocorrect: true },
    ShorthandEntry { code: ".sol", expansion: "◎", is_autocorrect: true },
    ShorthandEntry { code: ".xmr", expansion: "ɱ", is_autocorrect: true },
    ShorthandEntry { code: "2", expansion: "to", is_autocorrect: false },
    ShorthandEntry { code: "4", expansion: "for", is_autocorrect: false },
    ShorthandEntry { code: "8", expansion: "ate", is_autocorrect: false },
    ShorthandEntry { code: ":100", expansion: "💯", is_autocorrect: true },
    ShorthandEntry { code: ":btc", expansion: "₿", is_autocorrect: true },
    ShorthandEntry { code: ":check", expansion: "✅", is_autocorrect: true },
    ShorthandEntry { code: ":clap", expansion: "👏", is_autocorrect: true },
    ShorthandEntry { code: ":coffee", expansion: "☕", is_autocorrect: true },
    ShorthandEntry { code: ":cross", expansion: "❌", is_autocorrect: true },
    ShorthandEntry { code: ":cry", expansion: "😭", is_autocorrect: true },
    ShorthandEntry { code: ":dealwithit", expansion: "(•_•) ( •_•)>⌐■-■ (⌐■_■)", is_autocorrect: true },
    ShorthandEntry { code: ":diamond", expansion: "💎", is_autocorrect: true },
    ShorthandEntry { code: ":eth", expansion: "Ξ", is_autocorrect: true },
    ShorthandEntry { code: ":eyes", expansion: "👀", is_autocorrect: true },
    ShorthandEntry { code: ":fire", expansion: "🔥", is_autocorrect: true },
    ShorthandEntry { code: ":gear", expansion: "⚙️", is_autocorrect: true },
    ShorthandEntry { code: ":heart", expansion: "❤️", is_autocorrect: true },
    ShorthandEntry { code: ":hug", expansion: "(づ｡◕‿‿◕｡)づ", is_autocorrect: true },
    ShorthandEntry { code: ":key", expansion: "🔑", is_autocorrect: true },
    ShorthandEntry { code: ":laugh", expansion: "😂", is_autocorrect: true },
    ShorthandEntry { code: ":lenny", expansion: "( ͡° ͜ʖ ͡°)", is_autocorrect: true },
    ShorthandEntry { code: ":lock", expansion: "🔒", is_autocorrect: true },
    ShorthandEntry { code: ":look", expansion: "ಠ_ಠ", is_autocorrect: true },
    ShorthandEntry { code: ":love", expansion: "😍", is_autocorrect: true },
    ShorthandEntry { code: ":moon", expansion: "🌕", is_autocorrect: true },
    ShorthandEntry { code: ":pray", expansion: "🙏", is_autocorrect: true },
    ShorthandEntry { code: ":rocket", expansion: "🚀", is_autocorrect: true },
    ShorthandEntry { code: ":shrug", expansion: "¯\\_(ツ)_/¯", is_autocorrect: true },
    ShorthandEntry { code: ":skull", expansion: "💀", is_autocorrect: true },
    ShorthandEntry { code: ":star", expansion: "⭐", is_autocorrect: true },
    ShorthandEntry { code: ":sunglasses", expansion: "😎", is_autocorrect: true },
    ShorthandEntry { code: ":tableflip", expansion: "(╯°□°)╯︵ ┻━┻", is_autocorrect: true },
    ShorthandEntry { code: ":tada", expansion: "🎉", is_autocorrect: true },
    ShorthandEntry { code: ":thinking", expansion: "🤔", is_autocorrect: true },
    ShorthandEntry { code: ":unflip", expansion: "┬─┬ノ( º _ ºノ)", is_autocorrect: true },
    ShorthandEntry { code: ":warning", expansion: "⚠️", is_autocorrect: true },
    ShorthandEntry { code: ":wave", expansion: "👋", is_autocorrect: true },
    ShorthandEntry { code: "<-", expansion: "←", is_autocorrect: true },
    ShorthandEntry { code: "<--", expansion: "←", is_autocorrect: true },
    ShorthandEntry { code: "<=", expansion: "≤", is_autocorrect: true },
    ShorthandEntry { code: "==>", expansion: "⇒", is_autocorrect: true },
    ShorthandEntry { code: "=>", expansion: "⇒", is_autocorrect: true },
    ShorthandEntry { code: ">=", expansion: "≥", is_autocorrect: true },
    ShorthandEntry { code: "afaik", expansion: "as far as I know", is_autocorrect: true },
    ShorthandEntry { code: "afk", expansion: "away from keyboard", is_autocorrect: true },
    ShorthandEntry { code: "aka", expansion: "also known as", is_autocorrect: false },
    ShorthandEntry { code: "alr", expansion: "already", is_autocorrect: false },
    ShorthandEntry { code: "api", expansion: "API", is_autocorrect: true },
    ShorthandEntry { code: "asap", expansion: "as soon as possible", is_autocorrect: false },
    ShorthandEntry { code: "atm", expansion: "at the moment", is_autocorrect: false },
    ShorthandEntry { code: "b", expansion: "be", is_autocorrect: false },
    ShorthandEntry { code: "b/c", expansion: "because", is_autocorrect: true },
    ShorthandEntry { code: "b4", expansion: "before", is_autocorrect: true },
    ShorthandEntry { code: "b4n", expansion: "bye for now", is_autocorrect: true },
    ShorthandEntry { code: "bc", expansion: "because", is_autocorrect: true },
    ShorthandEntry { code: "bcuz", expansion: "because", is_autocorrect: true },
    ShorthandEntry { code: "bf", expansion: "boyfriend", is_autocorrect: false },
    ShorthandEntry { code: "bff", expansion: "best friends forever", is_autocorrect: false },
    ShorthandEntry { code: "brb", expansion: "be right back", is_autocorrect: true },
    ShorthandEntry { code: "btc", expansion: "BTC", is_autocorrect: true },
    ShorthandEntry { code: "btw", expansion: "by the way", is_autocorrect: true },
    ShorthandEntry { code: "c", expansion: "see", is_autocorrect: false },
    ShorthandEntry { code: "cmon", expansion: "c'mon", is_autocorrect: true },
    ShorthandEntry { code: "cu", expansion: "see you", is_autocorrect: false },
    ShorthandEntry { code: "cul8r", expansion: "see you later", is_autocorrect: true },
    ShorthandEntry { code: "cuz", expansion: "because", is_autocorrect: true },
    ShorthandEntry { code: "cya", expansion: "see ya", is_autocorrect: true },
    ShorthandEntry { code: "dae", expansion: "does anyone else", is_autocorrect: false },
    ShorthandEntry { code: "def", expansion: "definitely", is_autocorrect: false },
    ShorthandEntry { code: "deg", expansion: "°", is_autocorrect: false },
    ShorthandEntry { code: "diy", expansion: "do it yourself", is_autocorrect: false },
    ShorthandEntry { code: "dm", expansion: "direct message", is_autocorrect: false },
    ShorthandEntry { code: "dnd", expansion: "do not disturb", is_autocorrect: false },
    ShorthandEntry { code: "eta", expansion: "estimated time of arrival", is_autocorrect: false },
    ShorthandEntry { code: "eth", expansion: "ETH", is_autocorrect: true },
    ShorthandEntry { code: "faq", expansion: "frequently asked questions", is_autocorrect: false },
    ShorthandEntry { code: "fb", expansion: "Facebook", is_autocorrect: false },
    ShorthandEntry { code: "ffs", expansion: "for fuck's sake", is_autocorrect: false },
    ShorthandEntry { code: "fml", expansion: "fuck my life", is_autocorrect: false },
    ShorthandEntry { code: "fomo", expansion: "fear of missing out", is_autocorrect: false },
    ShorthandEntry { code: "ftf", expansion: "face to face", is_autocorrect: true },
    ShorthandEntry { code: "ftr", expansion: "for the record", is_autocorrect: true },
    ShorthandEntry { code: "ftw", expansion: "for the win", is_autocorrect: true },
    ShorthandEntry { code: "fwiw", expansion: "for what it's worth", is_autocorrect: true },
    ShorthandEntry { code: "fyi", expansion: "for your information", is_autocorrect: true },
    ShorthandEntry { code: "g2g", expansion: "got to go", is_autocorrect: true },
    ShorthandEntry { code: "gf", expansion: "girlfriend", is_autocorrect: false },
    ShorthandEntry { code: "gg", expansion: "good game", is_autocorrect: false },
    ShorthandEntry { code: "gj", expansion: "good job", is_autocorrect: true },
    ShorthandEntry { code: "gl", expansion: "good luck", is_autocorrect: false },
    ShorthandEntry { code: "glhf", expansion: "good luck have fun", is_autocorrect: true },
    ShorthandEntry { code: "gm", expansion: "good morning", is_autocorrect: false },
    ShorthandEntry { code: "gn", expansion: "good night", is_autocorrect: true },
    ShorthandEntry { code: "gr8", expansion: "great", is_autocorrect: true },
    ShorthandEntry { code: "gtg", expansion: "got to go", is_autocorrect: true },
    ShorthandEntry { code: "hbd", expansion: "happy birthday", is_autocorrect: true },
    ShorthandEntry { code: "hbu", expansion: "how about you", is_autocorrect: true },
    ShorthandEntry { code: "hmu", expansion: "hit me up", is_autocorrect: true },
    ShorthandEntry { code: "hru", expansion: "how are you", is_autocorrect: true },
    ShorthandEntry { code: "htf", expansion: "how the fuck", is_autocorrect: false },
    ShorthandEntry { code: "html", expansion: "HTML", is_autocorrect: true },
    ShorthandEntry { code: "http", expansion: "HTTP", is_autocorrect: true },
    ShorthandEntry { code: "https", expansion: "HTTPS", is_autocorrect: true },
    ShorthandEntry { code: "icymi", expansion: "in case you missed it", is_autocorrect: true },
    ShorthandEntry { code: "idc", expansion: "I don't care", is_autocorrect: true },
    ShorthandEntry { code: "idgaf", expansion: "I don't give a fuck", is_autocorrect: false },
    ShorthandEntry { code: "idk", expansion: "I don't know", is_autocorrect: true },
    ShorthandEntry { code: "idts", expansion: "I don't think so", is_autocorrect: false },
    ShorthandEntry { code: "iirc", expansion: "if I remember correctly", is_autocorrect: true },
    ShorthandEntry { code: "ik", expansion: "I know", is_autocorrect: false },
    ShorthandEntry { code: "ikr", expansion: "I know right", is_autocorrect: true },
    ShorthandEntry { code: "ily", expansion: "I love you", is_autocorrect: false },
    ShorthandEntry { code: "ilysm", expansion: "I love you so much", is_autocorrect: true },
    ShorthandEntry { code: "imho", expansion: "in my humble opinion", is_autocorrect: true },
    ShorthandEntry { code: "imo", expansion: "in my opinion", is_autocorrect: true },
    ShorthandEntry { code: "ip", expansion: "IP", is_autocorrect: false },
    ShorthandEntry { code: "irl", expansion: "in real life", is_autocorrect: false },
    ShorthandEntry { code: "istg", expansion: "I swear to god", is_autocorrect: true },
    ShorthandEntry { code: "iykyk", expansion: "if you know you know", is_autocorrect: true },
    ShorthandEntry { code: "jk", expansion: "just kidding", is_autocorrect: true },
    ShorthandEntry { code: "json", expansion: "JSON", is_autocorrect: false },
    ShorthandEntry { code: "k", expansion: "okay", is_autocorrect: false },
    ShorthandEntry { code: "kk", expansion: "okay", is_autocorrect: false },
    ShorthandEntry { code: "l8r", expansion: "later", is_autocorrect: true },
    ShorthandEntry { code: "lmao", expansion: "lmao", is_autocorrect: true },
    ShorthandEntry { code: "lmfao", expansion: "lmfao", is_autocorrect: true },
    ShorthandEntry { code: "lmk", expansion: "let me know", is_autocorrect: true },
    ShorthandEntry { code: "lol", expansion: "lol", is_autocorrect: true },
    ShorthandEntry { code: "mfw", expansion: "my face when", is_autocorrect: true },
    ShorthandEntry { code: "msg", expansion: "message", is_autocorrect: true },
    ShorthandEntry { code: "mybad", expansion: "my bad", is_autocorrect: true },
    ShorthandEntry { code: "nbd", expansion: "no big deal", is_autocorrect: true },
    ShorthandEntry { code: "ne1", expansion: "anyone", is_autocorrect: true },
    ShorthandEntry { code: "nfc", expansion: "NFC", is_autocorrect: false },
    ShorthandEntry { code: "ngl", expansion: "not gonna lie", is_autocorrect: true },
    ShorthandEntry { code: "nm", expansion: "not much", is_autocorrect: false },
    ShorthandEntry { code: "np", expansion: "no problem", is_autocorrect: false },
    ShorthandEntry { code: "nsfw", expansion: "not safe for work", is_autocorrect: false },
    ShorthandEntry { code: "nvm", expansion: "never mind", is_autocorrect: true },
    ShorthandEntry { code: "nw", expansion: "no worries", is_autocorrect: false },
    ShorthandEntry { code: "ofc", expansion: "of course", is_autocorrect: false },
    ShorthandEntry { code: "omfg", expansion: "oh my fucking god", is_autocorrect: false },
    ShorthandEntry { code: "omg", expansion: "oh my god", is_autocorrect: true },
    ShorthandEntry { code: "omw", expansion: "on my way", is_autocorrect: true },
    ShorthandEntry { code: "ootd", expansion: "outfit of the day", is_autocorrect: false },
    ShorthandEntry { code: "op", expansion: "original poster", is_autocorrect: false },
    ShorthandEntry { code: "otp", expansion: "OTP", is_autocorrect: false },
    ShorthandEntry { code: "otw", expansion: "on the way", is_autocorrect: true },
    ShorthandEntry { code: "pls", expansion: "please", is_autocorrect: true },
    ShorthandEntry { code: "plz", expansion: "please", is_autocorrect: true },
    ShorthandEntry { code: "pov", expansion: "point of view", is_autocorrect: true },
    ShorthandEntry { code: "ppl", expansion: "people", is_autocorrect: true },
    ShorthandEntry { code: "prob", expansion: "probably", is_autocorrect: false },
    ShorthandEntry { code: "prolly", expansion: "probably", is_autocorrect: true },
    ShorthandEntry { code: "ptfo", expansion: "passed the fuck out", is_autocorrect: false },
    ShorthandEntry { code: "qna", expansion: "question and answer", is_autocorrect: false },
    ShorthandEntry { code: "r", expansion: "are", is_autocorrect: false },
    ShorthandEntry { code: "rip", expansion: "rest in peace", is_autocorrect: false },
    ShorthandEntry { code: "rlly", expansion: "really", is_autocorrect: true },
    ShorthandEntry { code: "rn", expansion: "right now", is_autocorrect: false },
    ShorthandEntry { code: "rofl", expansion: "rolling on the floor laughing", is_autocorrect: false },
    ShorthandEntry { code: "rt", expansion: "retweet", is_autocorrect: false },
    ShorthandEntry { code: "sec", expansion: "second", is_autocorrect: false },
    ShorthandEntry { code: "sfw", expansion: "safe for work", is_autocorrect: false },
    ShorthandEntry { code: "smh", expansion: "shaking my head", is_autocorrect: true },
    ShorthandEntry { code: "sometm", expansion: "sometime", is_autocorrect: true },
    ShorthandEntry { code: "sql", expansion: "SQL", is_autocorrect: true },
    ShorthandEntry { code: "srsly", expansion: "seriously", is_autocorrect: true },
    ShorthandEntry { code: "sry", expansion: "sorry", is_autocorrect: true },
    ShorthandEntry { code: "ssh", expansion: "SSH", is_autocorrect: true },
    ShorthandEntry { code: "stfu", expansion: "shut the fuck up", is_autocorrect: false },
    ShorthandEntry { code: "sup", expansion: "what's up", is_autocorrect: false },
    ShorthandEntry { code: "tbf", expansion: "to be fair", is_autocorrect: true },
    ShorthandEntry { code: "tbh", expansion: "to be honest", is_autocorrect: true },
    ShorthandEntry { code: "tbt", expansion: "throwback thursday", is_autocorrect: false },
    ShorthandEntry { code: "tfw", expansion: "that feel when", is_autocorrect: true },
    ShorthandEntry { code: "tg", expansion: "thank goodness", is_autocorrect: false },
    ShorthandEntry { code: "tgif", expansion: "thank god it's friday", is_autocorrect: true },
    ShorthandEntry { code: "thx", expansion: "thanks", is_autocorrect: true },
    ShorthandEntry { code: "tia", expansion: "thanks in advance", is_autocorrect: false },
    ShorthandEntry { code: "til", expansion: "today I learned", is_autocorrect: false },
    ShorthandEntry { code: "tldr", expansion: "too long didn't read", is_autocorrect: false },
    ShorthandEntry { code: "tmi", expansion: "too much information", is_autocorrect: true },
    ShorthandEntry { code: "tmrw", expansion: "tomorrow", is_autocorrect: true },
    ShorthandEntry { code: "ttyl", expansion: "talk to you later", is_autocorrect: true },
    ShorthandEntry { code: "ttys", expansion: "talk to you soon", is_autocorrect: true },
    ShorthandEntry { code: "txt", expansion: "text", is_autocorrect: true },
    ShorthandEntry { code: "ty", expansion: "thank you", is_autocorrect: false },
    ShorthandEntry { code: "tysm", expansion: "thank you so much", is_autocorrect: true },
    ShorthandEntry { code: "tyt", expansion: "take your time", is_autocorrect: true },
    ShorthandEntry { code: "u", expansion: "you", is_autocorrect: false },
    ShorthandEntry { code: "u2", expansion: "you too", is_autocorrect: true },
    ShorthandEntry { code: "ui", expansion: "UI", is_autocorrect: false },
    ShorthandEntry { code: "ur", expansion: "your", is_autocorrect: false },
    ShorthandEntry { code: "uri", expansion: "URI", is_autocorrect: true },
    ShorthandEntry { code: "url", expansion: "URL", is_autocorrect: true },
    ShorthandEntry { code: "ux", expansion: "UX", is_autocorrect: false },
    ShorthandEntry { code: "vpn", expansion: "VPN", is_autocorrect: true },
    ShorthandEntry { code: "w/", expansion: "with", is_autocorrect: true },
    ShorthandEntry { code: "w/e", expansion: "whatever", is_autocorrect: true },
    ShorthandEntry { code: "w/o", expansion: "without", is_autocorrect: true },
    ShorthandEntry { code: "wb", expansion: "welcome back", is_autocorrect: false },
    ShorthandEntry { code: "wdym", expansion: "what do you mean", is_autocorrect: true },
    ShorthandEntry { code: "wfh", expansion: "work from home", is_autocorrect: true },
    ShorthandEntry { code: "wip", expansion: "work in progress", is_autocorrect: true },
    ShorthandEntry { code: "wknd", expansion: "weekend", is_autocorrect: true },
    ShorthandEntry { code: "wtf", expansion: "what the fuck", is_autocorrect: false },
    ShorthandEntry { code: "wth", expansion: "what the hell", is_autocorrect: false },
    ShorthandEntry { code: "wyd", expansion: "what are you doing", is_autocorrect: true },
    ShorthandEntry { code: "wym", expansion: "what you mean", is_autocorrect: true },
    ShorthandEntry { code: "y", expansion: "why", is_autocorrect: false },
    ShorthandEntry { code: "yolo", expansion: "you only live once", is_autocorrect: false },
    ShorthandEntry { code: "yt", expansion: "YouTube", is_autocorrect: false },
    ShorthandEntry { code: "yw", expansion: "you're welcome", is_autocorrect: true },
    ShorthandEntry { code: "~=", expansion: "≈", is_autocorrect: true },
];

/// Looks up an SMS/slang shorthand code in O(log N) binary search time with zero heap allocation.
#[inline]
pub fn lookup_shorthand(query: &str) -> Option<ShorthandEntry> {
    if query.is_ascii() {
        match SHORTHAND_LEXICON.binary_search_by(|entry| {
            let mut it1 = entry.code.bytes();
            let mut it2 = query.bytes();
            loop {
                match (it1.next(), it2.next()) {
                    (Some(b1), Some(b2)) => {
                        let c1 = b1.to_ascii_lowercase();
                        let c2 = b2.to_ascii_lowercase();
                        if c1 != c2 {
                            return c1.cmp(&c2);
                        }
                    }
                    (None, None) => return std::cmp::Ordering::Equal,
                    (None, Some(_)) => return std::cmp::Ordering::Less,
                    (Some(_), None) => return std::cmp::Ordering::Greater,
                }
            }
        }) {
            Ok(idx) => Some(SHORTHAND_LEXICON[idx]),
            Err(_) => None,
        }
    } else {
        let query_lower = query.to_lowercase();
        match SHORTHAND_LEXICON.binary_search_by_key(&query_lower.as_str(), |entry| entry.code) {
            Ok(idx) => Some(SHORTHAND_LEXICON[idx]),
            Err(_) => None,
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn test_shorthand_lexicon_is_sorted() {
        for window in SHORTHAND_LEXICON.windows(2) {
            assert!(
                window[0].code <= window[1].code,
                "SHORTHAND_LEXICON must be alphabetically sorted: {} > {}",
                window[0].code,
                window[1].code
            );
        }
    }

    #[test]
    fn test_shorthand_lookups() {
        let u = lookup_shorthand("u").unwrap();
        assert_eq!(u.expansion, "you");
        assert!(!u.is_autocorrect);

        let r = lookup_shorthand("r").unwrap();
        assert_eq!(r.expansion, "are");
        assert!(!r.is_autocorrect);

        let idk = lookup_shorthand("idk").unwrap();
        assert_eq!(idk.expansion, "I don't know");
        assert!(idk.is_autocorrect);

        let tbh = lookup_shorthand("tbh").unwrap();
        assert_eq!(tbh.expansion, "to be honest");
        assert!(tbh.is_autocorrect);

        let omw = lookup_shorthand("omw").unwrap();
        assert_eq!(omw.expansion, "on my way");
        assert!(omw.is_autocorrect);
    }
}
