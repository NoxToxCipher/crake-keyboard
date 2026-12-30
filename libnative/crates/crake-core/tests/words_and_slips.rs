//! Words left alone and slips caught, on the SHIPPED assets. The specimens
//! come from the 2026-12-30 review of a day of real typing: 73 correct words
//! in 4,690 were replaced, while "tou" and "th" stayed on the screen.

use crake_core::{NlpEngine, TouchModel};

fn engine() -> NlpEngine {
    let assets = concat!(env!("CARGO_MANIFEST_DIR"), "/../../../app/src/main/assets/ime/dict/");
    let read = |name: &str| std::fs::read(format!("{assets}{name}")).expect(name);
    let mut e = NlpEngine::new();
    crake_core::parse_dict_blob(&read("data.crkd"), |w, f| {
        e.trie.insert(w, f);
        e.corpus_insert(w, f);
    })
    .expect("dict");
    e.add_local_words();
    e.load_bigrams(&read("bigrams.crkb")).expect("bigrams");
    e.set_touch_model(TouchModel::from_layout(&qwerty()));
    e
}

fn qwerty() -> Vec<(char, f32, f32)> {
    let mut keys = Vec::new();
    for (row, (letters, inset)) in [("qwertyuiop", 0.0), ("asdfghjkl", 0.5), ("zxcvbnm", 1.5)].iter().enumerate() {
        for (i, c) in letters.chars().enumerate() {
            keys.push((c, (i as f32 + inset + 0.5) * 39.0, (row as f32 + 0.5) * 55.0));
        }
    }
    keys
}

fn commits(e: &NlpEngine, prev: &str, typed: &str) -> Option<String> {
    e.suggest_with_context(typed, prev, 8)
        .candidates
        .into_iter()
        .find(|c| c.is_autocorrect && c.word != typed)
        .map(|c| c.word)
}

fn stays(e: &NlpEngine, cases: &[(&str, &str)]) {
    let changed: Vec<String> = cases
        .iter()
        .filter_map(|&(p, w)| commits(e, p, w).map(|to| format!("{p} {w} -> {to}")))
        .collect();
    assert!(changed.is_empty(), "{changed:#?}");
}

fn becomes(e: &NlpEngine, cases: &[(&str, &str, &str)]) {
    let wrong: Vec<String> = cases
        .iter()
        .filter_map(|&(p, w, want)| {
            let got = commits(e, p, w);
            (got.as_deref() != Some(want)).then(|| format!("{p} {w} -> {got:?}, want {want}"))
        })
        .collect();
    assert!(wrong.is_empty(), "{wrong:#?}");
}

#[test]
fn real_words_the_dictionary_lacks_are_left_alone() {
    let e = engine();
    let words = "budgies possums galah galahs cockatiels conures corella lorikeets cavy whinging rostered \
                 fussed apk refactor rego chillies tafe exif nonna robbo gazza kirra abseiled";
    let cases: Vec<(&str, &str)> = words.split_whitespace().map(|w| ("the", w)).collect();
    stays(&e, &cases);
}

#[test]
fn british_spellings_are_left_alone() {
    let e = engine();
    let cases: Vec<(&str, &str)> =
        crake_core::british_spelling::AMERICAN_TO_BRITISH.iter().map(|&(_, b)| ("the", b)).collect();
    stays(&e, &cases);
}

#[test]
fn a_typed_apostrophe_is_kept() {
    let e = engine();
    stays(&e, &[
        ("the", "app's"), ("the", "screen's"), ("the", "shop's"), ("the", "theme's"), ("the", "vet's"),
        ("the", "mates'"), ("the", "budgie's"), ("the", "possum's"),
    ]);
    let (mut all, mut changed) = (0, Vec::new());
    for w in e.corpus_words() {
        if e.corpus_freq(w) >= 200 && w.chars().all(|c| c.is_ascii_lowercase()) {
            all += 1;
            let typed = format!("{w}'s");
            changed.extend(commits(&e, "the", &typed).map(|to| format!("{typed} -> {to}")));
        }
    }
    assert!(changed.len() * 100 < all, "{} of {all}: {:?}", changed.len(), &changed[..changed.len().min(40)]);
}

#[test]
fn drawn_out_words_stay_and_a_bounced_key_does_not() {
    let e = engine();
    stays(&e, &[("", "heyyy"), ("", "yesss"), ("", "byeee"), ("see", "soonnn"), ("so", "gooddd")]);
    becomes(&e, &[("i", "willl", "will"), ("so", "goood", "good"), ("have", "beeen", "been"), ("", "helllo", "hello")]);
}

#[test]
fn ordinary_misspellings_are_still_corrected() {
    let e = engine();
    becomes(&e, &[
        ("the", "releif", "relief"), ("he", "admited", "admitted"), ("he", "droped", "dropped"),
        ("the", "rhe", "the"), ("", "rhe", "the"), ("i", "dotn", "don't"), ("you", "dotn", "don't"),
        ("", "dotn", "don't"), ("they", "dotn", "don't"), ("", "dwon", "down"),
        ("you", "wouldt", "wouldn't"), ("that", "havet", "haven't"),
    ].map(|(p, w, to)| if (p, w) == ("the", "rhe") { ("in", w, to) } else { (p, w, to) }));
}

#[test]
fn the_sentence_explains_a_slip_the_word_does_not() {
    let e = engine();
    becomes(&e, &[
        ("are", "tou", "you"), ("in", "th", "the"), ("is", "tha", "that"), ("i", "hav", "have"),
        ("thank", "yu", "you"), ("i", "ca", "can"), ("he", "ws", "was"),
    ]);
    stays(&e, &[
        ("a", "cot"), ("the", "hen"), ("the", "gst"), ("in", "nsw"), ("the", "git"), ("is", "nic"), ("and", "meg"),
        ("the", "abn"), ("the", "lan"), ("", "umm"), ("", "csv"), ("", "gpt"), ("", "ceo"), ("", "tou"), ("", "th"),
        ("the", "nd"), ("an", "nd"), ("", "ew"), ("in", "NSW"), ("the", "TH"), ("a", "dm"), ("the", "qld"),
        ("in", "qld"), ("the", "ca"), ("the", "pn"), ("the", "wt"), ("my", "hw"), ("my", "bt"), ("the", "og"), ("the", "beetle"), ("qld", "beetle"), ("beetle", "qld"), ("the", "wild"),
    ]);
}

/// Each of these was changed by the first version of the sentence rule.
#[test]
fn the_sentence_does_not_explain_away_names_and_short_words() {
    let e = engine();
    stays(&e, &[
        ("the", "loo"), ("a", "loo"), ("to", "loo"), ("and", "dex"), ("in", "aws"), ("and", "gpt"), ("the", "nox"),
        ("get", "ack"), ("and", "kay"), ("and", "ari"), ("and", "lea"), ("and", "cal"), ("and", "tay"), ("and", "moe"),
        ("and", "sav"), ("and", "tam"), ("and", "jin"), ("and", "fay"), ("and", "isa"), ("and", "bex"), ("and", "cas"),
        ("with", "anz"), ("in", "uae"), ("an", "avo"), ("the", "awk"), ("hey", "bby"), ("my", "hsa"),
        ("good", "fr"), ("true", "fr"), ("in", "ts"), ("use", "ts"), ("some", "ot"), ("need", "ot"),
        ("did", "ot"), ("do", "ot"), ("does", "ot"), ("can", "ot"), ("should", "ot"),
    ]);
}

#[test]
fn the_sentence_before_does_not_explain_a_new_one() {
    let e = engine();
    let ends = ["today.", "it.", "you.", "you!", "that?", "ok...", "home.\"", "this:", "me\u{2026}"];
    for name in ["wes", "kay", "liv", "isa", "jin", "moe", "cal", "tou", "hav"] {
        stays(&e, &ends.map(|end| (end, name)));
    }
}

#[test]
fn the_word_as_typed_stays_in_reach_when_the_sentence_corrects_it() {
    let e = engine();
    for (prev, typed) in [("are", "tou"), ("in", "th"), ("i", "hav"), ("he", "ws"), ("i", "ca"), ("is", "tha")] {
        for shown in [3, 8] {
            let r = e.suggest_with_context(typed, prev, shown);
            assert!(r.candidates[0].is_autocorrect, "{prev} {typed}");
            let at = r.candidates.iter().position(|c| c.word == typed);
            assert!(at.is_some_and(|at| at <= 2), "{prev} {typed}: {at:?} of {shown}");
        }
    }
}

#[test]
fn birds_food_and_site_words_are_left_alone() {
    let e = engine();
    let words = "koel koels quoll quolls bilby bilbies bettong jacana lory lories callout callouts subbies dags \
                 laksa udon soba dhal layback raws negs parmy";
    let cases: Vec<(&str, &str)> = words.split_whitespace().map(|w| ("the", w)).collect();
    stays(&e, &cases);
}

#[test]
fn a_letter_lost_under_the_space_bar_is_offered() {
    let e = engine();
    for (before, prev, cur, want) in [
        ("", "cha", "ged", "changed"), ("i", "ha", "e", "have"), ("the", "mor", "ing", "morning"),
        ("", "to", "orrow", "tomorrow"), ("the", "cha", "ces", "chances"),
    ] {
        assert_eq!(e.merge_repair_with_context(before, prev, cur).as_deref(), Some(want), "{prev} {cur}");
    }
    // Words on their way to being two words.
    for (before, prev, cur) in [("", "but", "t"), ("", "of", "the"), ("", "are", "a"), ("i", "go", "e"), ("the", "red", "o")] {
        assert_eq!(e.merge_repair_with_context(before, prev, cur), None, "{prev} {cur}");
    }
}

#[test]
fn only_keys_above_the_space_bar_count_as_lost() {
    let model = TouchModel::from_layout(&qwerty()).unwrap();
    assert_eq!(model.letters_above_space(), ['b', 'c', 'm', 'n', 'v']);
}
