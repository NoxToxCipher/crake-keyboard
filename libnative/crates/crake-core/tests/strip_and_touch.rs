//! What the strip offers from the second word on, and where a finger aims.
//! Everything here was measured on the shipped assets on 2026-12-30.
use crake_core::{HitTester, NlpEngine};

fn engine() -> NlpEngine {
    let mut e = NlpEngine::new();
    let assets = concat!(env!("CARGO_MANIFEST_DIR"), "/../../../app/src/main/assets/ime/dict/");
    let dict = std::fs::read(format!("{assets}data.crkd")).expect("dict blob");
    crake_core::parse_dict_blob(&dict, |w, f| {
        e.trie.insert(w, f);
        e.corpus_insert(w, f);
    })
    .expect("dict parse");
    e.load_bigrams(&std::fs::read(format!("{assets}bigrams.crkb")).expect("bigram blob")).expect("bigram parse");
    e
}

fn strip(e: &NlpEngine, typed: &str, prev: &str) -> Vec<String> {
    e.suggest_with_context(typed, prev, 5).candidates.into_iter().map(|c| c.word).collect()
}

#[test]
fn the_strip_goes_on_after_a_contraction_a_name_or_a_comma() {
    let e = engine();
    for prev in ["don't", "I'm", "it's", "that's", "can't", "you're", "I've", "they're", "he's", "let's", "mum's", "today's"] {
        let next = e.predict_next_words(prev, 3);
        assert_eq!(next.len(), 3, "{prev}: {next:?}");
        assert!(!next.iter().any(|w| w == "How" || w == "The"), "{prev}: {next:?}");
    }
    assert!(e.predict_next_words("don't", 5).iter().any(|w| w == "know"));
    assert!(e.predict_next_words("you're", 5).iter().any(|w| w == "not"));
    for prev in [",", "aoife", "5"] {
        assert_eq!(e.predict_next_words(prev, 3), ["and", "I", "the"], "{prev}");
        let keys = e.predict_next_letter_words("", prev);
        assert!(keys.iter().any(|(c, w)| *c == 'a' && w == "and"), "{prev}: {keys:?}");
    }
    assert!(e.predict_next_words("", 3).iter().all(|w| w.starts_with(char::is_uppercase)));
}

#[test]
fn days_places_and_contractions_are_offered_the_way_they_are_written() {
    let e = engine();
    for (typed, wanted) in [("frid", "Friday"), ("brisb", "Brisbane"), ("janu", "January"), ("aust", "Australia"), ("I'", "I'll"), ("i'", "I'll")] {
        let s = strip(&e, typed, "");
        assert!(s.iter().any(|w| w == wanted), "{typed}: {s:?}");
    }
    let auto = |t: &str| e.suggest_with_context(t, "", 5).candidates.into_iter().find(|c| c.is_autocorrect).map(|c| c.word);
    assert_eq!(auto("monday").as_deref(), Some("Monday"));
    for typed in ["Monday", "MONDAY", "may", "march", "august"] {
        assert_eq!(auto(typed), None, "{typed}");
    }
    let key = |prefix: &str, c: char| e.predict_next_letter_words(prefix, "").into_iter().find(|&(k, _)| k == c).map(|(_, w)| w);
    assert_eq!(key("don", 't').as_deref(), Some("don't"));
    assert_eq!(key("Can", 't').as_deref(), Some("Can't"));
    for prefix in ["don", "I", "it", "that"] {
        assert!(e.predict_next_letter_words(prefix, "").iter().all(|(c, _)| c.is_alphabetic()), "{prefix}");
    }
}

#[test]
fn a_word_being_typed_is_finished_rather_than_replaced() {
    let e = engine();
    for (typed, prev, wanted) in [("frid", "on", "friday"), ("tal", "can't", "talk"), ("wednes", "on", "wednesday"), ("tomor", "see", "tomorrow")] {
        let s = strip(&e, typed, prev);
        let at = s.iter().position(|w| w.eq_ignore_ascii_case(wanted));
        assert!(at.is_some_and(|i| i < 3), "{prev} {typed}: {s:?}");
    }
}

#[test]
fn the_typed_word_stays_within_reach_of_a_correction() {
    let e = engine();
    for (typed, prev) in [("galah", "a"), ("becuase", "is"), ("thier", "in"), ("wierd", "a")] {
        let r = e.suggest_with_context(typed, prev, 8).candidates;
        if r[0].is_autocorrect {
            let at = r.iter().position(|c| c.word == typed);
            assert!(at.is_some_and(|i| i <= 2), "{prev} {typed}: {:?}", r.iter().map(|c| &c.word).collect::<Vec<_>>());
        }
    }
}

#[test]
fn no_joined_word_is_offered_while_the_next_word_is_on_its_way() {
    let e = engine();
    for (prev, cur) in [("but", "t"), ("you", "s"), ("was", "t"), ("and", "gra"), ("in", "th")] {
        assert_eq!(e.merge_repair_with_context("", prev, cur), None, "{prev} {cur}");
    }
    // a word really split by a stray space is still put together
    for (prev, cur, whole) in [("shou", "kd", "should"), ("fin", "ishing", "finishing")] {
        assert_eq!(e.merge_repair(prev, cur).as_deref(), Some(whole));
    }
}

/// The phone's layout: letter keys 100 wide, the second row half a key in,
/// and the touch boxes of A and L stretched to the edge of the screen.
fn tester() -> HitTester {
    let (mut flat, mut chars) = (Vec::new(), Vec::new());
    for (r, (row, inset)) in [("qwertyuiop", 0.0), ("asdfghjkl", 50.0), ("zxcvbnm", 150.0)].iter().enumerate() {
        let n = row.len();
        for (k, c) in row.chars().enumerate() {
            let mut left = inset + k as f32 * 100.0;
            let mut right = left + 100.0;
            if r == 1 && k == 0 { left = 0.0 }
            if r == 1 && k == n - 1 { right = 1000.0 }
            flat.extend_from_slice(&[left, r as f32 * 150.0, right, (r + 1) as f32 * 150.0]);
            chars.push(c);
        }
    }
    let mut t = HitTester::new();
    t.set_keys(&flat, &chars).expect("layout");
    t
}

#[test]
fn taps_in_the_middle_of_a_and_l_teach_no_offset() {
    let mut t = tester();
    for (c, x) in [('a', 100.0), ('s', 200.0), ('k', 800.0), ('l', 900.0)] {
        let i = t.chars().iter().position(|&k| k == c).unwrap();
        for _ in 0..600 {
            t.record_hit(i, x, 225.0);
        }
        let (dx, dy) = t.offset_for(c);
        assert!(dx.abs() < 0.5 && dy.abs() < 0.5, "{c}: {dx} {dy}");
    }
    // a real habit is still learned, on those two keys as well
    let a = t.chars().iter().position(|&k| k == 'a').unwrap();
    for _ in 0..600 {
        t.record_hit(a, 112.0, 225.0);
    }
    assert!((t.offset_for('a').0 - 12.0).abs() < 1.0);
}
