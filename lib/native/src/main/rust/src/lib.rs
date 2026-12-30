use crake_core::{GlideEngine, KeyInfo, NlpEngine, Point2D};
use jni::objects::{JByteArray, JClass, JFloatArray, JIntArray, JLongArray, JObjectArray, JString};
use jni::sys::{jboolean, jfloat, jint, jlong, jobjectArray, jstring};
use jni::JNIEnv;
use once_cell::sync::Lazy;
use std::sync::RwLock;

static NLP_ENGINE: Lazy<RwLock<NlpEngine>> = Lazy::new(|| RwLock::new(NlpEngine::new()));
static HIT_TESTER: Lazy<RwLock<crake_core::HitTester>> =
    Lazy::new(|| RwLock::new(crake_core::HitTester::new()));
static GLIDE_ENGINE: Lazy<RwLock<GlideEngine>> = Lazy::new(|| RwLock::new(GlideEngine::new()));

#[no_mangle]
pub extern "system" fn Java_org_florisboard_libnative_FlorisNative_nativeNlpInsertWord(
    mut env: JNIEnv,
    _class: JClass,
    word: JString,
    frequency: jint,
) {
    if let Ok(w) = env.get_string(&word) {
        if let Ok(mut engine) = NLP_ENGINE.write() {
            let word_str = w.to_str().unwrap_or("");
            // learn_word records the entry in the persisted learned set as
            // well as the trie, so user vocabulary survives restarts.
            engine.learn_word(word_str, frequency.max(0) as u32);
        }
    }
}

/// True when `word` is in the native trie: a shipped corpus word or one
/// learned from a backspace revert, an accepted suggestion or the personal
/// dictionary. Matched the way the suggest path's `is_exact` test matches
/// (trimmed, lowercased), so the answer is exactly "would the engine leave
/// this token alone". Hunt 2026-09-18 (finding 19): the Kotlin fleet map
/// fired ahead of the engine with no way to tell a real word from a slip.
#[no_mangle]
pub extern "system" fn Java_org_florisboard_libnative_FlorisNative_nativeNlpIsKnownWord(
    mut env: JNIEnv,
    _class: JClass,
    word: JString,
) -> jboolean {
    let Ok(w) = env.get_string(&word) else {
        return 0;
    };
    let lower = w.to_str().unwrap_or("").trim().to_lowercase();
    if lower.is_empty() {
        return 0;
    }
    match NLP_ENGINE.read() {
        Ok(engine) => engine.trie.contains(&lower) as jboolean,
        Err(_) => 0,
    }
}

/// Whether the user taught this word, so the strip only offers to delete what
/// it can delete. See crake_core::NlpEngine::is_learned_word.
#[no_mangle]
pub extern "system" fn Java_org_florisboard_libnative_FlorisNative_nativeNlpIsLearnedWord(
    mut env: JNIEnv,
    _class: JClass,
    word: JString,
) -> jboolean {
    let Ok(w) = env.get_string(&word) else {
        return 0;
    };
    match NLP_ENGINE.read() {
        Ok(engine) => engine.is_learned_word(w.to_str().unwrap_or("")) as jboolean,
        Err(_) => 0,
    }
}

/// Unlearns a word. See crake_core::NlpEngine::forget_word.
#[no_mangle]
pub extern "system" fn Java_org_florisboard_libnative_FlorisNative_nativeNlpForgetWord(
    mut env: JNIEnv,
    _class: JClass,
    word: JString,
) {
    if let Ok(w) = env.get_string(&word) {
        if let Ok(mut engine) = NLP_ENGINE.write() {
            engine.forget_word(w.to_str().unwrap_or(""));
        }
    }
}

/// The word `prev` should have been, judged by the word typed after it;
/// empty string when the follower settles nothing. "its" and "it's" are
/// indistinguishable at the moment they are typed, so this is asked once
/// the NEXT word is committed. See crake_core::retro_word_fix.
#[no_mangle]
pub extern "system" fn Java_org_florisboard_libnative_FlorisNative_nativeNlpRetroWordFix(
    mut env: JNIEnv,
    _class: JClass,
    prev: JString,
    next: JString,
) -> jstring {
    let empty = env
        .new_string("")
        .map(|s| s.into_raw())
        .unwrap_or(std::ptr::null_mut());
    let get = |env: &mut JNIEnv, s: &JString| {
        env.get_string(s)
            .map(|v| v.to_str().unwrap_or("").to_string())
            .unwrap_or_default()
    };
    let p = get(&mut env, &prev);
    let n = get(&mut env, &next);
    match crake_core::retro_word_fix(&p, &n) {
        Some(word) => env.new_string(&word).map(|s| s.into_raw()).unwrap_or(empty),
        None => empty,
    }
}

/// Three-fragment split repair ("cha nbn ges" -> "changes"); empty string
/// when the fragments should not weld. See NlpEngine::merge_repair3.
#[no_mangle]
pub extern "system" fn Java_org_florisboard_libnative_FlorisNative_nativeNlpMergeRepair3(
    mut env: JNIEnv,
    _class: JClass,
    preceding: JString,
    first: JString,
    second: JString,
    third: JString,
) -> jstring {
    let empty = env
        .new_string("")
        .map(|s| s.into_raw())
        .unwrap_or(std::ptr::null_mut());
    let get = |env: &mut JNIEnv, s: &JString| {
        env.get_string(s)
            .map(|v| v.to_str().unwrap_or("").to_string())
            .unwrap_or_default()
    };
    let ctx = get(&mut env, &preceding);
    let f1 = get(&mut env, &first);
    let f2 = get(&mut env, &second);
    let f3 = get(&mut env, &third);
    let merged = match NLP_ENGINE.read() {
        Ok(engine) => engine.merge_repair3(&ctx, &f1, &f2, &f3),
        Err(_) => None,
    };
    match merged {
        Some(word) => env.new_string(&word).map(|s| s.into_raw()).unwrap_or(empty),
        None => empty,
    }
}

/// Records a personal bigram: the user wrote `next` after `prev`. Feeds the
/// personal context layer consulted by every bigram consumer.
#[no_mangle]
pub extern "system" fn Java_org_florisboard_libnative_FlorisNative_nativeNlpRecordPersonalBigram(
    mut env: JNIEnv,
    _class: JClass,
    prev_word: JString,
    next_word: JString,
) {
    let prev = env
        .get_string(&prev_word)
        .map(|s| s.to_str().unwrap_or("").to_string())
        .unwrap_or_default();
    let next = env
        .get_string(&next_word)
        .map(|s| s.to_str().unwrap_or("").to_string())
        .unwrap_or_default();
    if let Ok(mut engine) = NLP_ENGINE.write() {
        engine.record_personal_bigram(&prev, &next);
    }
}

/// Serializes the learned state (user words + correction habits) for the
/// Kotlin side to write to app-private storage.
#[no_mangle]
pub extern "system" fn Java_org_florisboard_libnative_FlorisNative_nativeNlpExportLearned(
    env: JNIEnv,
    _class: JClass,
) -> jni::sys::jbyteArray {
    let data = match NLP_ENGINE.read() {
        Ok(engine) => engine.export_learned(),
        Err(_) => Vec::new(),
    };
    env.byte_array_from_slice(&data)
        .map(|arr| arr.into_raw())
        .unwrap_or(std::ptr::null_mut())
}

/// Restores learned state from a previously exported blob. Returns the
/// number of learned words restored, or -1 for a corrupt blob (which
/// restores nothing).
#[no_mangle]
pub extern "system" fn Java_org_florisboard_libnative_FlorisNative_nativeNlpImportLearned(
    env: JNIEnv,
    _class: JClass,
    data: JByteArray,
) -> jint {
    let bytes = match env.convert_byte_array(&data) {
        Ok(b) => b,
        Err(_) => return -1,
    };
    match NLP_ENGINE.write() {
        Ok(mut engine) => match engine.import_learned(&bytes) {
            Ok(count) => count.min(jint::MAX as usize) as jint,
            Err(_) => -1,
        },
        Err(_) => -1,
    }
}

/// Bulk dictionary load from the CRKD binary asset: one JNI crossing instead
/// of one per word. Skips the per-word secret inspection deliberately — the
/// blob is the static corpus shipped in our APK, and single words cannot trip
/// the shield's phrase/prefix checks anyway. Returns the entry count, or -1
/// so the Kotlin side falls back to the JSON path.
#[no_mangle]
pub extern "system" fn Java_org_florisboard_libnative_FlorisNative_nativeNlpLoadDictBlob(
    env: JNIEnv,
    _class: JClass,
    data: JByteArray,
) -> jint {
    let bytes = match env.convert_byte_array(&data) {
        Ok(b) => b,
        Err(_) => return -1,
    };
    if let Ok(mut engine) = NLP_ENGINE.write() {
        // CRKD header: magic(4) + version(1) + count(u32 LE). Pre-sizing
        // saves rehash churn across the 49k-word bulk load.
        if bytes.len() >= 9 {
            let count = u32::from_le_bytes([bytes[5], bytes[6], bytes[7], bytes[8]]) as usize;
            if count <= 1_000_000 {
                engine.reserve_corpus(count);
            }
        }
        match crake_core::parse_dict_blob(&bytes, |word, freq| {
            engine.trie.insert(word, freq);
            engine.corpus_insert(word, freq);
        }) {
            Ok(count) => count.min(jint::MAX as u32) as jint,
            Err(_) => -1,
        }
    } else {
        -1
    }
}

/// Uploads a keyboard layout's touch bounds as a flat [l,t,r,b]*n array for
/// shadow hit-testing. Returns the layout generation (>= 1), or -1 on error.
#[no_mangle]
pub extern "system" fn Java_org_florisboard_libnative_FlorisNative_nativeHitSetKeys(
    mut env: JNIEnv,
    _class: JClass,
    rects: JFloatArray,
    chars: JString,
) -> jint {
    let len = match env.get_array_length(&rects) {
        Ok(l) if l >= 0 => l as usize,
        _ => return -1,
    };
    let mut buf = vec![0f32; len];
    if env.get_float_array_region(&rects, 0, &mut buf).is_err() {
        return -1;
    }
    let labels: Vec<char> = env
        .get_string(&chars)
        .map(|s| s.to_str().unwrap_or("").chars().collect())
        .unwrap_or_default();
    match HIT_TESTER.write() {
        Ok(mut tester) => match tester.set_keys(&buf, &labels) {
            Some(generation) => generation.min(jint::MAX as u32) as jint,
            None => -1,
        },
        Err(_) => -1,
    }
}

/// Shadow hit test: first key containing (x, y) in upload order, half-open
/// bounds — the FlorisRect contract. Returns the key index, -1 for no key
/// (Kotlin's null), or -2 when `generation` is not the current layout (a
/// different keyboard page was uploaded since; the comparison must be
/// skipped, not counted).
#[no_mangle]
pub extern "system" fn Java_org_florisboard_libnative_FlorisNative_nativeHitTest(
    _env: JNIEnv,
    _class: JClass,
    generation: jint,
    x: jfloat,
    y: jfloat,
) -> jint {
    let Ok(mut tester) = HIT_TESTER.write() else {
        return -2;
    };
    if generation < 0 || tester.generation() != generation as u32 {
        return -2;
    }
    match tester.hit(x, y) {
        Some(index) => {
            // In-bounds hits feed per-key offset learning (EMA, clamped).
            tester.record_hit(index, x, y);
            index.min(jint::MAX as usize) as jint
        }
        None => -1,
    }
}

/// Learned per-key touch offsets as a CRKT blob, for persistence.
#[no_mangle]
pub extern "system" fn Java_org_florisboard_libnative_FlorisNative_nativeHitExportOffsets(
    env: JNIEnv,
    _class: JClass,
) -> jni::sys::jbyteArray {
    let data = match HIT_TESTER.read() {
        Ok(tester) => tester.export_offsets(),
        Err(_) => Vec::new(),
    };
    env.byte_array_from_slice(&data)
        .map(|arr| arr.into_raw())
        .unwrap_or(std::ptr::null_mut())
}

/// Restores per-key touch offsets; returns entries restored or -1.
#[no_mangle]
pub extern "system" fn Java_org_florisboard_libnative_FlorisNative_nativeHitImportOffsets(
    env: JNIEnv,
    _class: JClass,
    data: JByteArray,
) -> jint {
    let bytes = match env.convert_byte_array(&data) {
        Ok(b) => b,
        Err(_) => return -1,
    };
    match HIT_TESTER.write() {
        Ok(mut tester) => match tester.import_offsets(&bytes) {
            Ok(count) => count.min(jint::MAX as usize) as jint,
            Err(()) => -1,
        },
        Err(_) => -1,
    }
}

/// Records a physical biometric touch hit with contact ellipse and orientation angle correction.
#[no_mangle]
pub extern "system" fn Java_org_florisboard_libnative_FlorisNative_nativeRecordTouchHit(
    _env: JNIEnv,
    _class: JClass,
    ch: jint,
    x: jfloat,
    y: jfloat,
    major: jfloat,
    minor: jfloat,
    orientation: jfloat,
) {
    let char_code = match char::from_u32(ch as u32) {
        Some(c) => c.to_ascii_lowercase(),
        None => return,
    };
    if let Ok(mut tester) = HIT_TESTER.write() {
        if let Some(index) = tester.chars().iter().position(|&c| c == char_code) {
            let patch = crake_core::ContactPatch::new(x, y, major, minor, orientation);
            let (ax, ay) = patch.corrected_apex();
            tester.record_hit(index, ax, ay);
        }
    }
    // The touch model has its own lock inside the engine (perf item 6), so a
    // SHARED engine read is enough here — this per-key-down record no longer takes
    // the engine WRITE lock and therefore never stalls in-flight suggest reads.
    if let Ok(nlp) = NLP_ENGINE.read() {
        nlp.record_touch_hit_biometrics(char_code, x, y, major, minor, orientation);
    }
}

/// Returns the learned centroid offset (dx, dy) for a character.
#[no_mangle]
pub extern "system" fn Java_org_florisboard_libnative_FlorisNative_nativeGetTouchOffset(
    env: JNIEnv,
    _class: JClass,
    ch: jint,
) -> jni::sys::jfloatArray {
    let char_code = char::from_u32(ch as u32).unwrap_or('\0');
    let (dx, dy) = match HIT_TESTER.read() {
        Ok(tester) => tester.offset_for(char_code),
        Err(_) => (0.0, 0.0),
    };
    let arr = env.new_float_array(2).unwrap();
    let _ = env.set_float_array_region(&arr, 0, &[dx, dy]);
    arr.into_raw()
}

/// Batched full-precision offsets: for the `n` input char codes, returns a
/// flat `[dx0, dy0, dx1, dy1, ...]` float array of length `2 * n`, each pair
/// identical to what [`nativeGetTouchOffset`] returns for that code (same
/// `char::from_u32(..).unwrap_or('\0')` decode, full precision, `(0, 0)`
/// default for unlearned keys). One JNI crossing per tap instead of ~30.
#[no_mangle]
pub extern "system" fn Java_org_florisboard_libnative_FlorisNative_nativeGetTouchOffsets(
    env: JNIEnv,
    _class: JClass,
    codes: JIntArray,
) -> jni::sys::jfloatArray {
    let empty = || {
        env.new_float_array(0)
            .map(|a| a.into_raw())
            .unwrap_or(std::ptr::null_mut())
    };
    let len = match env.get_array_length(&codes) {
        Ok(l) if l >= 0 => l as usize,
        _ => return empty(),
    };
    let mut raw = vec![0i32; len];
    if len > 0 && env.get_int_array_region(&codes, 0, &mut raw).is_err() {
        return empty();
    }
    let chars: Vec<char> = raw
        .iter()
        .map(|&c| char::from_u32(c as u32).unwrap_or('\0'))
        .collect();
    let flat: Vec<f32> = match HIT_TESTER.read() {
        Ok(tester) => tester
            .offsets_for(&chars)
            .into_iter()
            .flat_map(|(dx, dy)| [dx, dy])
            .collect(),
        Err(_) => vec![0.0; len * 2],
    };
    let Ok(arr) = env.new_float_array(flat.len() as i32) else {
        return empty();
    };
    let _ = env.set_float_array_region(&arr, 0, &flat);
    arr.into_raw()
}

/// Returns all learned per-key offsets formatted as an array of "char:dx,dy" strings.
#[no_mangle]
pub extern "system" fn Java_org_florisboard_libnative_FlorisNative_nativeGetAllTouchOffsets(
    mut env: JNIEnv,
    _class: JClass,
) -> jobjectArray {
    let empty_array = env
        .new_object_array(0, "java/lang/String", JString::default())
        .map(|arr| arr.into_raw())
        .unwrap_or(std::ptr::null_mut());

    let offsets: Vec<String> = match HIT_TESTER.read() {
        Ok(tester) => tester
            .get_all_offsets()
            .iter()
            .map(|&(c, dx, dy)| format!("{}:{:.1},{:.1}", c, dx, dy))
            .collect(),
        Err(_) => Vec::new(),
    };

    let Ok(result_array) = env.new_object_array(
        offsets.len() as i32,
        "java/lang/String",
        JString::default(),
    ) else {
        return empty_array;
    };

    for (i, off_str) in offsets.iter().enumerate() {
        if let Ok(jstr) = env.new_string(off_str) {
            let _ = env.set_object_array_element(&result_array, i as i32, &jstr);
        }
    }
    result_array.into_raw()
}

/// Loads the CRKB bigram language model for context re-ranking. Returns the
/// pair count, or -1 on any parse error (in which case a previously loaded
/// table, if any, stays in effect).
#[no_mangle]
pub extern "system" fn Java_org_florisboard_libnative_FlorisNative_nativeNlpLoadBigramBlob(
    env: JNIEnv,
    _class: JClass,
    data: JByteArray,
) -> jint {
    let bytes = match env.convert_byte_array(&data) {
        Ok(b) => b,
        Err(_) => return -1,
    };
    match NLP_ENGINE.write() {
        Ok(mut engine) => match engine.load_bigrams(&bytes) {
            Ok(count) => count.min(jint::MAX as usize) as jint,
            Err(_) => -1,
        },
        Err(_) => -1,
    }
}

/// Context-aware suggest: identical to nativeNlpSuggest plus the previous
/// word, which feeds homophone disambiguation and the bigram re-ranker.
#[no_mangle]
pub extern "system" fn Java_org_florisboard_libnative_FlorisNative_nativeNlpSuggestCtx(
    mut env: JNIEnv,
    _class: JClass,
    query: JString,
    prev_word: JString,
    limit: jint,
    include_personal: jboolean,
) -> jobjectArray {
    let empty_array = env
        .new_object_array(0, "java/lang/String", JString::default())
        .map(|arr| arr.into_raw())
        .unwrap_or(std::ptr::null_mut());

    let query_str = match env.get_string(&query) {
        Ok(s) => match s.to_str() {
            Ok(valid) => valid.to_string(),
            Err(_) => return empty_array,
        },
        Err(_) => return empty_array,
    };
    let prev_str = env
        .get_string(&prev_word)
        .map(|s| s.to_str().unwrap_or("").to_string())
        .unwrap_or_default();

    let candidates = {
        if let Ok(engine) = NLP_ENGINE.read() {
            engine
                .suggest_with_context_opts(
                    &query_str,
                    &prev_str,
                    limit.max(1) as usize,
                    include_personal != 0,
                )
                .candidates
        } else {
            Vec::new()
        }
    };

    let string_class = match env.find_class("java/lang/String") {
        Ok(cls) => cls,
        Err(_) => return empty_array,
    };
    let result_array = match env.new_object_array(
        candidates.len() as jint,
        string_class,
        JString::default(),
    ) {
        Ok(arr) => arr,
        Err(_) => return empty_array,
    };
    for (i, cand) in candidates.iter().enumerate() {
        let serialized = format!("{}:{}", cand.word, if cand.is_autocorrect { 1 } else { 0 });
        if let Ok(jstr) = env.new_string(&serialized) {
            let _ = env.set_object_array_element(&result_array, i as jint, jstr);
        }
    }
    result_array.into_raw()
}

/// Two-token spurious-space repair ("shou kd" -> "should"). Returns the
/// merged dictionary word, or an empty string when the fragments should not
/// merge (legitimate pairs never do — see NlpEngine::merge_repair).
#[no_mangle]
pub extern "system" fn Java_org_florisboard_libnative_FlorisNative_nativeNlpMergeRepair(
    mut env: JNIEnv,
    _class: JClass,
    preceding: JString,
    prev_word: JString,
    current: JString,
) -> jstring {
    let empty = env
        .new_string("")
        .map(|s| s.into_raw())
        .unwrap_or(std::ptr::null_mut());
    let ctx = env
        .get_string(&preceding)
        .map(|s| s.to_str().unwrap_or("").to_string())
        .unwrap_or_default();
    let prev = match env.get_string(&prev_word) {
        Ok(s) => s.to_str().unwrap_or("").to_string(),
        Err(_) => return empty,
    };
    let cur = match env.get_string(&current) {
        Ok(s) => s.to_str().unwrap_or("").to_string(),
        Err(_) => return empty,
    };
    let merged = match NLP_ENGINE.read() {
        Ok(engine) => engine.merge_repair_with_context(&ctx, &prev, &cur),
        Err(_) => None,
    };
    match merged {
        Some(word) => env.new_string(&word).map(|s| s.into_raw()).unwrap_or(empty),
        None => empty,
    }
}

#[no_mangle]
pub extern "system" fn Java_org_florisboard_libnative_FlorisNative_nativeNlpSuggest(
    mut env: JNIEnv,
    _class: JClass,
    query: JString,
    limit: jint,
) -> jobjectArray {
    let empty_array = env
        .new_object_array(0, "java/lang/String", JString::default())
        .map(|arr| arr.into_raw())
        .unwrap_or(std::ptr::null_mut());

    let query_str = match env.get_string(&query) {
        Ok(s) => match s.to_str() {
            Ok(valid) => valid.to_string(),
            Err(_) => return empty_array,
        },
        Err(_) => return empty_array,
    };

    let candidates = {
        if let Ok(engine) = NLP_ENGINE.read() {
            let res = engine.suggest(&query_str, limit.max(1) as usize);
            res.candidates
        } else {
            Vec::new()
        }
    };

    let string_class = match env.find_class("java/lang/String") {
        Ok(cls) => cls,
        Err(_) => return empty_array,
    };

    let result_array = match env.new_object_array(
        candidates.len() as jint,
        string_class,
        JString::default(),
    ) {
        Ok(arr) => arr,
        Err(_) => return empty_array,
    };

    for (i, cand) in candidates.iter().enumerate() {
        let serialized = format!("{}:{}", cand.word, if cand.is_autocorrect { 1 } else { 0 });
        if let Ok(jstr) = env.new_string(&serialized) {
            let _ = env.set_object_array_element(&result_array, i as jint, jstr);
        }
    }

    result_array.into_raw()
}

#[no_mangle]
pub extern "system" fn Java_org_florisboard_libnative_FlorisNative_nativeNlpPredictNextLetterWords(
    mut env: JNIEnv,
    _class: JClass,
    query: JString,
    prev_word: JString,
) -> jobjectArray {
    let empty_array = env
        .new_object_array(0, "java/lang/String", JString::default())
        .map(|arr| arr.into_raw())
        .unwrap_or(std::ptr::null_mut());

    let query_str = env.get_string(&query).map(|s| s.to_str().unwrap_or("").to_string()).unwrap_or_default();
    let prev_word_str = env.get_string(&prev_word).map(|s| s.to_str().unwrap_or("").to_string()).unwrap_or_default();

    let predictions = {
        if let Ok(engine) = NLP_ENGINE.read() {
            engine.predict_next_letter_words(&query_str, &prev_word_str)
        } else {
            Vec::new()
        }
    };

    let string_class = match env.find_class("java/lang/String") {
        Ok(cls) => cls,
        Err(_) => return empty_array,
    };

    let result_array = match env.new_object_array(
        predictions.len() as jint,
        string_class,
        JString::default(),
    ) {
        Ok(arr) => arr,
        Err(_) => return empty_array,
    };

    for (i, (ch, word)) in predictions.iter().enumerate() {
        let serialized = format!("{}:{}", ch, word);
        if let Ok(jstr) = env.new_string(&serialized) {
            let _ = env.set_object_array_element(&result_array, i as jint, jstr);
        }
    }

    result_array.into_raw()
}

#[no_mangle]
pub extern "system" fn Java_org_florisboard_libnative_FlorisNative_nativeSanitizeUrl(
    mut env: JNIEnv,
    _class: JClass,
    raw_url: JString,
) -> jstring {
    if let Ok(s) = env.get_string(&raw_url) {
        let clean = crake_privacy::sanitize_url(s.to_str().unwrap_or(""));
        if let Ok(out) = env.new_string(&clean) {
            return out.into_raw();
        }
    }
    raw_url.into_raw()
}

#[no_mangle]
pub extern "system" fn Java_org_florisboard_libnative_FlorisNative_nativeSanitizeText(
    mut env: JNIEnv,
    _class: JClass,
    raw_text: JString,
) -> jstring {
    if let Ok(s) = env.get_string(&raw_text) {
        let res = crake_privacy::metascrub_text(s.to_str().unwrap_or(""));
        if let Ok(out) = env.new_string(&res.cleaned_text) {
            return out.into_raw();
        }
    }
    raw_text.into_raw()
}

#[no_mangle]
pub extern "system" fn Java_org_florisboard_libnative_FlorisNative_nativeMetaScrubText(
    mut env: JNIEnv,
    _class: JClass,
    raw_text: JString,
) -> jstring {
    if let Ok(s) = env.get_string(&raw_text) {
        let res = crake_privacy::metascrub_text(s.to_str().unwrap_or(""));
        // cleaned_text is the last field and the Kotlin side splits with
        // limit = 3, so pipes inside the text are safe and must NOT be
        // escaped (replacing them would corrupt the stored clip).
        let payload = format!(
            "{}|{}|{}",
            res.invisible_chars_removed,
            if res.urls_sanitized { "1" } else { "0" },
            res.cleaned_text
        );
        if let Ok(out) = env.new_string(&payload) {
            return out.into_raw();
        }
    }
    raw_text.into_raw()
}

#[no_mangle]
pub extern "system" fn Java_org_florisboard_libnative_FlorisNative_nativeInspectSecret(
    mut env: JNIEnv,
    _class: JClass,
    raw_text: JString,
) -> jstring {
    if let Ok(s) = env.get_string(&raw_text) {
        let res = crake_privacy::inspect_text(s.to_str().unwrap_or(""));
        let warning = res.warning_message.unwrap_or_default();
        // redacted_text is the last field of a limit-3 split on the Kotlin
        // side — leave its pipes intact. Only the middle warning field needs
        // escaping.
        let payload = format!(
            "{}|{}|{}",
            if res.is_secret_detected { "1" } else { "0" },
            warning.replace('|', "_"),
            res.redacted_text
        );
        if let Ok(out) = env.new_string(&payload) {
            return out.into_raw();
        }
    }
    env.new_string("0||").map(|s| s.into_raw()).unwrap_or(std::ptr::null_mut())
}

/// Encrypt-in-place engine (PGPony + passphrase). Each returns a String:
/// on success the payload; on failure "ERR:<reason>" so the Kotlin side can
/// surface a message without a second call. Plaintext never leaves Rust
/// except as ciphertext.
#[no_mangle]
pub extern "system" fn Java_org_florisboard_libnative_FlorisNative_nativeCryptoEncrypt(
    mut env: JNIEnv,
    _class: JClass,
    scheme: JString,
    plaintext: JString,
    secret: JString,
) -> jstring {
    let s = jstr(&mut env, &scheme);
    let pt = jstr(&mut env, &plaintext);
    let sec = jstr(&mut env, &secret);
    let result = match s.as_str() {
        "passphrase" => crake_privacy::pgpony::passphrase_encrypt(&pt, &sec),
        "publickey" => crake_privacy::pgpony::pgpony_encrypt(&pt, &sec),
        _ => Err("unknown scheme".to_string()),
    };
    crypto_out(&mut env, result)
}

#[no_mangle]
pub extern "system" fn Java_org_florisboard_libnative_FlorisNative_nativeCryptoDecrypt(
    mut env: JNIEnv,
    _class: JClass,
    scheme: JString,
    armored: JString,
    secret: JString,
) -> jstring {
    let s = jstr(&mut env, &scheme);
    let arm = jstr(&mut env, &armored);
    let sec = jstr(&mut env, &secret);
    let result = match s.as_str() {
        "passphrase" => crake_privacy::pgpony::passphrase_decrypt(&arm, &sec),
        "publickey" => crake_privacy::pgpony::pgpony_decrypt(&arm, &sec),
        _ => Err("unknown scheme".to_string()),
    };
    crypto_out(&mut env, result)
}

/// Returns "passphrase" | "publickey" | "" for the armored text - lets the
/// UI auto-pick the decrypt path.
#[no_mangle]
pub extern "system" fn Java_org_florisboard_libnative_FlorisNative_nativeCryptoScheme(
    mut env: JNIEnv,
    _class: JClass,
    text: JString,
) -> jstring {
    let t = jstr(&mut env, &text);
    new_jstring(&mut env, crake_privacy::pgpony::message_scheme(&t))
}

/// Generates a PGPony identity keypair: "privateHex|publicKeyString".
#[no_mangle]
pub extern "system" fn Java_org_florisboard_libnative_FlorisNative_nativeCryptoGenerateKeypair(
    mut env: JNIEnv,
    _class: JClass,
) -> jstring {
    let kp = crake_privacy::pgpony::generate_keypair();
    new_jstring(&mut env, &format!("{}|{}", kp.private_key_hex, kp.public_key_bech))
}

/// Derives the shareable public key string from a private key hex, or
/// "ERR:..." if the key is malformed.
#[no_mangle]
pub extern "system" fn Java_org_florisboard_libnative_FlorisNative_nativeCryptoDerivePublic(
    mut env: JNIEnv,
    _class: JClass,
    private_hex: JString,
) -> jstring {
    let p = jstr(&mut env, &private_hex);
    match crake_privacy::pgpony::derive_public_key(&p) {
        Some(pubkey) => new_jstring(&mut env, &pubkey),
        None => new_jstring(&mut env, "ERR:invalid private key"),
    }
}

fn jstr(env: &mut JNIEnv, s: &JString) -> String {
    env.get_string(s).ok().and_then(|v| v.to_str().ok().map(|x| x.to_string())).unwrap_or_default()
}

fn new_jstring(env: &mut JNIEnv, s: &str) -> jstring {
    env.new_string(s).map(|j| j.into_raw()).unwrap_or(std::ptr::null_mut())
}

fn crypto_out(env: &mut JNIEnv, result: Result<String, String>) -> jstring {
    match result {
        Ok(s) => new_jstring(env, &s),
        Err(e) => new_jstring(env, &format!("ERR:{e}")),
    }
}

/// The developer's telemetry public key. Sprint diagnostic bundles are
/// sealed to this key (X25519 + XChaCha20Poly1305) so only the holder of the
/// matching private key - which is never on any device and never in this
/// repo - can read them. Rotating the sprint means regenerating the keypair
/// (crake-telemetry keygen) and replacing these bytes.
const TELEMETRY_PUBLIC_KEY: [u8; 32] = [
    0xe6, 0xab, 0xda, 0xaa, 0x11, 0x18, 0x32, 0x31, 0xcc, 0x1a, 0xd0, 0xd2, 0x2d, 0x4c, 0xc9, 0x57,
    0xf7, 0x87, 0x66, 0xb9, 0xb0, 0x3a, 0x2e, 0x83, 0xb2, 0xa8, 0xd6, 0x22, 0x22, 0x2f, 0xdd, 0x76,
];

/// Seals a diagnostic bundle to the developer's telemetry public key,
/// returning the opaque sealed blob for the Kotlin side to base64 and
/// transmit. Nothing but the developer's private key can open the result,
/// so the bundle is safe to carry over a public transport.
#[no_mangle]
pub extern "system" fn Java_org_florisboard_libnative_FlorisNative_nativeSealTelemetry(
    mut env: JNIEnv,
    _class: JClass,
    plaintext: JString,
) -> jni::sys::jbyteArray {
    let text = match env.get_string(&plaintext) {
        Ok(s) => s.to_str().unwrap_or("").to_string(),
        Err(_) => String::new(),
    };
    let sealed = crake_privacy::intrusion::seal(&TELEMETRY_PUBLIC_KEY, text.as_bytes());
    env.byte_array_from_slice(&sealed)
        .map(|arr| arr.into_raw())
        .unwrap_or(std::ptr::null_mut())
}

/// Opens the hidden note page sealed under `pin` from the given vault bytes.
/// Returns the page text (empty string for an unused PIN - a blank page,
/// never an error). See crake_privacy::note_vault for the deniability model.
#[no_mangle]
pub extern "system" fn Java_org_florisboard_libnative_FlorisNative_nativeNoteVaultOpen(
    mut env: JNIEnv,
    _class: JClass,
    vault: JByteArray,
    pin: JString,
) -> jstring {
    let bytes = env.convert_byte_array(&vault).unwrap_or_default();
    let pin_str = match env.get_string(&pin) {
        Ok(s) => s.to_str().unwrap_or("").to_string(),
        Err(_) => String::new(),
    };
    let content = crake_privacy::note_vault::note_vault_open(&bytes, &pin_str);
    env.new_string(&content)
        .map(|s| s.into_raw())
        .unwrap_or(std::ptr::null_mut())
}

/// Saves `content` as the note page for `pin`, returning the new vault bytes
/// for the Kotlin side to persist. Empty content removes the PIN's page.
#[no_mangle]
pub extern "system" fn Java_org_florisboard_libnative_FlorisNative_nativeNoteVaultSave(
    mut env: JNIEnv,
    _class: JClass,
    vault: JByteArray,
    pin: JString,
    content: JString,
) -> jni::sys::jbyteArray {
    let bytes = env.convert_byte_array(&vault).unwrap_or_default();
    let pin_str = match env.get_string(&pin) {
        Ok(s) => s.to_str().unwrap_or("").to_string(),
        Err(_) => String::new(),
    };
    let content_str = match env.get_string(&content) {
        Ok(s) => s.to_str().unwrap_or("").to_string(),
        Err(_) => String::new(),
    };
    let out = crake_privacy::note_vault::note_vault_save(&bytes, &pin_str, &content_str);
    env.byte_array_from_slice(&out)
        .map(|arr| arr.into_raw())
        .unwrap_or(std::ptr::null_mut())
}

/// Session privacy telemetry snapshot for the Security Telemetry board:
/// "clips|invisibleChars|urlsSanitized|secretsCaught|borealHits|borealReady".
/// Every value is measured by the live clipboard path — never invent these
/// numbers UI-side.
#[no_mangle]
pub extern "system" fn Java_org_florisboard_libnative_FlorisNative_nativePrivacyTelemetry(
    env: JNIEnv,
    _class: JClass,
) -> jstring {
    let ready = crake_privacy::boreal_guard::shared_scanner().is_some();
    let t = crake_privacy::telemetry::snapshot(ready);
    let payload = format!(
        "{}|{}|{}|{}|{}|{}",
        t.clips_processed,
        t.invisible_chars_removed,
        t.urls_sanitized,
        t.secrets_caught,
        t.boreal_hits,
        if t.boreal_ready { 1 } else { 0 },
    );
    env.new_string(&payload)
        .map(|s| s.into_raw())
        .unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_org_florisboard_libnative_FlorisNative_nativeScanThreats(
    mut env: JNIEnv,
    _class: JClass,
    raw_text: JString,
) -> jobjectArray {
    let empty_array = env
        .new_object_array(0, "java/lang/String", JString::default())
        .map(|arr| arr.into_raw())
        .unwrap_or(std::ptr::null_mut());

    let text_str = match env.get_string(&raw_text) {
        Ok(s) => match s.to_str() {
            Ok(v) => v.to_string(),
            Err(_) => return empty_array,
        },
        Err(_) => return empty_array,
    };

    let matches = match crake_privacy::boreal_guard::shared_scanner() {
        Some(scanner) => scanner.scan_text(&text_str),
        None => Vec::new(),
    };

    let string_class = match env.find_class("java/lang/String") {
        Ok(cls) => cls,
        Err(_) => return empty_array,
    };

    let result_array = match env.new_object_array(
        matches.len() as jint,
        string_class,
        JString::default(),
    ) {
        Ok(arr) => arr,
        Err(_) => return empty_array,
    };

    for (i, m) in matches.iter().enumerate() {
        let serialized = format!("{}:{}:{}", m.rule_name, m.category, m.severity);
        if let Ok(jstr) = env.new_string(&serialized) {
            let _ = env.set_object_array_element(&result_array, i as jint, jstr);
        }
    }

    result_array.into_raw()
}

#[no_mangle]
pub extern "system" fn Java_org_florisboard_libnative_FlorisNative_nativeGenerateQrMatrix(
    mut env: JNIEnv,
    _class: JClass,
    data: JString,
) -> jstring {
    if let Ok(s) = env.get_string(&data) {
        if let Some(matrix) = crake_privacy::generate_qr_matrix(s.to_str().unwrap_or("")) {
            if let Ok(out) = env.new_string(&matrix) {
                return out.into_raw();
            }
        }
    }
    env.new_string("").map(|s| s.into_raw()).unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_org_florisboard_libnative_FlorisNative_nativeCreateSyncBundle(
    mut env: JNIEnv,
    _class: JClass,
    key_hex: JString,
    raw_data: JString,
    chunk_size: jint,
) -> jobjectArray {
    let empty_array = env
        .new_object_array(0, "java/lang/String", JString::default())
        .map(|arr| arr.into_raw())
        .unwrap_or(std::ptr::null_mut());

    let key_bytes: [u8; 32] = match env.get_string(&key_hex) {
        Ok(s) => {
            let mut k = [0u8; 32];
            let str_val = s.to_str().unwrap_or("");
            if str_val.len() == 64 {
                for i in 0..32 {
                    if let Ok(b) = u8::from_str_radix(&str_val[i * 2..i * 2 + 2], 16) {
                        k[i] = b;
                    }
                }
            }
            k
        }
        Err(_) => return empty_array,
    };

    let data_bytes = match env.get_string(&raw_data) {
        Ok(s) => s.to_str().unwrap_or("").as_bytes().to_vec(),
        Err(_) => return empty_array,
    };

    let encrypted_bundle = crake_privacy::create_encrypted_sync_bundle(&key_bytes, &data_bytes);
    let frames = crake_privacy::chunk_for_optical_qr(&encrypted_bundle, chunk_size.max(32) as usize);

    let string_class = match env.find_class("java/lang/String") {
        Ok(cls) => cls,
        Err(_) => return empty_array,
    };

    let result_array = match env.new_object_array(
        frames.len() as jint,
        string_class,
        JString::default(),
    ) {
        Ok(arr) => arr,
        Err(_) => return empty_array,
    };

    for (i, f) in frames.iter().enumerate() {
        let frame_str = f.to_string_repr();
        if let Ok(jstr) = env.new_string(&frame_str) {
            let _ = env.set_object_array_element(&result_array, i as jint, jstr);
        }
    }

    result_array.into_raw()
}

#[no_mangle]
pub extern "system" fn Java_org_florisboard_libnative_FlorisNative_nativeReassembleSyncBundle(
    mut env: JNIEnv,
    _class: JClass,
    key_hex: JString,
    frames_array: JObjectArray,
) -> jstring {
    let key_bytes: [u8; 32] = match env.get_string(&key_hex) {
        Ok(s) => {
            let mut k = [0u8; 32];
            let str_val = s.to_str().unwrap_or("");
            if str_val.len() == 64 {
                for i in 0..32 {
                    if let Ok(b) = u8::from_str_radix(&str_val[i * 2..i * 2 + 2], 16) {
                        k[i] = b;
                    }
                }
            }
            k
        }
        Err(_) => return env.new_string("").unwrap().into_raw(),
    };

    let count = env.get_array_length(&frames_array).unwrap_or(0);
    let mut frames = Vec::with_capacity(count as usize);

    for i in 0..count {
        if let Ok(elem) = env.get_object_array_element(&frames_array, i) {
            let jstr: JString = elem.into();
            let parsed = if let Ok(s) = env.get_string(&jstr) {
                crake_privacy::QrFrame::parse_string_repr(s.to_str().unwrap_or(""))
            } else {
                None
            };
            if let Some(f) = parsed {
                frames.push(f);
            }
        }
    }

    if let Some(bundle) = crake_privacy::reassemble_qr_frames(&frames) {
        if let Some(decrypted) = crake_privacy::open_encrypted_sync_bundle(&key_bytes, &bundle) {
            if let Ok(text) = String::from_utf8(decrypted) {
                if let Ok(out) = env.new_string(&text) {
                    return out.into_raw();
                }
            }
        }
    }

    env.new_string("").map(|s| s.into_raw()).unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_org_florisboard_libnative_FlorisNative_nativeGlideSetLayout(
    mut env: JNIEnv,
    _class: JClass,
    codes: JIntArray,
    chars: JString,
    xs: JFloatArray,
    ys: JFloatArray,
    widths: JFloatArray,
    heights: JFloatArray,
) {
    let chars_str = match env.get_string(&chars) {
        Ok(s) => match s.to_str() {
            Ok(v) => v.to_string(),
            Err(_) => return,
        },
        Err(_) => return,
    };

    let len = chars_str.chars().count();
    let mut code_buf = vec![0i32; len];
    let mut x_buf = vec![0.0f32; len];
    let mut y_buf = vec![0.0f32; len];
    let mut w_buf = vec![0.0f32; len];
    let mut h_buf = vec![0.0f32; len];

    if env.get_int_array_region(&codes, 0, &mut code_buf).is_err()
        || env.get_float_array_region(&xs, 0, &mut x_buf).is_err()
        || env.get_float_array_region(&ys, 0, &mut y_buf).is_err()
        || env.get_float_array_region(&widths, 0, &mut w_buf).is_err()
        || env.get_float_array_region(&heights, 0, &mut h_buf).is_err()
    {
        return;
    }

    let mut keys = Vec::with_capacity(len);
    for (i, ch) in chars_str.chars().enumerate() {
        keys.push(KeyInfo {
            code: code_buf[i],
            character: ch,
            center: Point2D::new(x_buf[i], y_buf[i]),
            width: w_buf[i],
            height: h_buf[i],
        });
    }

    // The same geometry feeds the Gaussian touch model, so autocorrect slip
    // costs always describe the layout the user is actually typing on
    // (Dvorak gets Dvorak neighbours, not a hardcoded union table). Learned
    // per-key touch offsets shift each centre to where THIS user actually
    // taps. Locks here are taken strictly SEQUENTIALLY (each guard dropped
    // before the next is acquired) — no nesting, no ordering hazard.
    let offsets: std::collections::HashMap<char, (f32, f32)> = match HIT_TESTER.read() {
        Ok(tester) => keys
            .iter()
            .map(|k| (k.character, tester.offset_for(k.character)))
            .collect(),
        Err(_) => Default::default(),
    };
    let model_keys: Vec<(char, f32, f32)> = keys
        .iter()
        .map(|k| {
            let (dx, dy) = offsets.get(&k.character).copied().unwrap_or((0.0, 0.0));
            (k.character, k.center.x + dx, k.center.y + dy)
        })
        .collect();
    if let Ok(mut engine) = NLP_ENGINE.write() {
        engine.set_touch_model(crake_core::TouchModel::from_layout(&model_keys));
    }

    if let Ok(mut engine) = GLIDE_ENGINE.write() {
        engine.set_layout(keys);
    }
}

#[no_mangle]
pub extern "system" fn Java_org_florisboard_libnative_FlorisNative_nativeGlideMatch(
    mut env: JNIEnv,
    _class: JClass,
    xs: JFloatArray,
    ys: JFloatArray,
    times: JLongArray,
    max_results: jint,
    prev_word: JString,
) -> jobjectArray {
    let empty_array = env
        .new_object_array(0, "java/lang/String", JString::default())
        .map(|arr| arr.into_raw())
        .unwrap_or(std::ptr::null_mut());

    let len = match env.get_array_length(&xs) {
        Ok(l) => l as usize,
        Err(_) => return empty_array,
    };

    if len < 2 {
        return empty_array;
    }

    let mut x_buf = vec![0.0f32; len];
    let mut y_buf = vec![0.0f32; len];
    let mut t_buf = vec![0i64; len];

    if env.get_float_array_region(&xs, 0, &mut x_buf).is_err()
        || env.get_float_array_region(&ys, 0, &mut y_buf).is_err()
        || env.get_long_array_region(&times, 0, &mut t_buf).is_err()
    {
        return empty_array;
    }

    let mut path = Vec::with_capacity(len);
    let mut timestamps = Vec::with_capacity(len);
    let t0 = t_buf.first().copied().unwrap_or(0);
    for i in 0..len {
        path.push(Point2D::new(x_buf[i], y_buf[i]));
        let rel_ms = (t_buf[i].saturating_sub(t0)).max(0).min(u32::MAX as i64) as u32;
        timestamps.push(rel_ms);
    }

    let prev = env
        .get_string(&prev_word)
        .map(|s| s.to_str().unwrap_or("").to_string())
        .unwrap_or_default();

    let matches = {
        let glide_guard = GLIDE_ENGINE.read();
        let nlp_guard = NLP_ENGINE.read();

        if let (Ok(glide), Ok(nlp)) = (glide_guard, nlp_guard) {
            let context = Some((&*nlp, prev.as_str()));
            glide.match_gesture_timed(&path, &timestamps, &nlp.trie, max_results.max(1) as usize, context)
        } else {
            Vec::new()
        }
    };

    let string_class = match env.find_class("java/lang/String") {
        Ok(cls) => cls,
        Err(_) => return empty_array,
    };

    // Stray-flick guard: when NOTHING in the result set is a solid word,
    // the whole set is display-only. A leading empty string is the
    // documented sentinel — the Kotlin side shows the words but commits
    // nothing (device traces 2026-08-27: short flicks committed junk like
    // "oui"/"upi" because every candidate was junk).
    let commit_safe = matches
        .iter()
        .any(|m| m.frequency >= crake_core::glide::GLIDE_COMMIT_MIN_FREQ);
    let offset: usize = if commit_safe { 0 } else { 1 };

    let result_array = match env.new_object_array(
        (matches.len() + offset) as jint,
        string_class,
        JString::default(),
    ) {
        Ok(arr) => arr,
        Err(_) => return empty_array,
    };

    if !commit_safe {
        if let Ok(jstr) = env.new_string("") {
            let _ = env.set_object_array_element(&result_array, 0, jstr);
        }
    }
    for (i, m) in matches.iter().enumerate() {
        if let Ok(jstr) = env.new_string(&m.word) {
            let _ = env.set_object_array_element(&result_array, (i + offset) as jint, jstr);
        }
    }

    result_array.into_raw()
}

#[no_mangle]
pub extern "system" fn Java_org_florisboard_libnative_FlorisNative_nativeNlpPredictNextWords(
    mut env: JNIEnv,
    _class: JClass,
    prev_word: JString,
    max_results: jint,
    include_personal: jboolean,
) -> jobjectArray {
    let empty_array = env
        .new_object_array(0, "java/lang/String", JString::default())
        .map(|arr| arr.into_raw())
        .unwrap_or(std::ptr::null_mut());

    let prev = env
        .get_string(&prev_word)
        .map(|s| s.to_str().unwrap_or("").to_string())
        .unwrap_or_default();

    let words = {
        if let Ok(engine) = NLP_ENGINE.read() {
            engine.predict_next_words_filtered(
                &prev,
                max_results.max(0) as usize,
                include_personal != 0,
            )
        } else {
            Vec::new()
        }
    };

    let string_class = match env.find_class("java/lang/String") {
        Ok(cls) => cls,
        Err(_) => return empty_array,
    };
    let result_array = match env.new_object_array(words.len() as jint, string_class, JString::default()) {
        Ok(arr) => arr,
        Err(_) => return empty_array,
    };
    for (i, w) in words.iter().enumerate() {
        if let Ok(jstr) = env.new_string(w) {
            let _ = env.set_object_array_element(&result_array, i as jint, jstr);
        }
    }
    result_array.into_raw()
}

#[no_mangle]
pub extern "system" fn Java_org_florisboard_libnative_FlorisNative_nativeNlpRecordRejectedCorrection(
    mut env: JNIEnv,
    _class: JClass,
    typo: JString,
    wrong_suggestion: JString,
) -> jboolean {
    let t = env.get_string(&typo).map(|s| s.to_str().unwrap_or("").to_string()).unwrap_or_default();
    let w = env.get_string(&wrong_suggestion).map(|s| s.to_str().unwrap_or("").to_string()).unwrap_or_default();
    if let Ok(mut engine) = NLP_ENGINE.write() {
        engine.record_rejected_correction(&t, &w);
        return engine.is_rejected_correction(&t, &w) as jboolean;
    }
    0
}

#[no_mangle]
pub extern "system" fn Java_org_florisboard_libnative_FlorisNative_nativeNlpRecordPersonalCorrection(
    mut env: JNIEnv,
    _class: JClass,
    typo: JString,
    intended: JString,
) {
    if let (Ok(t), Ok(i)) = (env.get_string(&typo), env.get_string(&intended)) {
        if let Ok(mut engine) = NLP_ENGINE.write() {
            let typo_str = t.to_str().unwrap_or("");
            let intended_str = i.to_str().unwrap_or("");
            engine.record_personal_correction(typo_str, intended_str);
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_org_florisboard_libnative_FlorisNative_nativePgponyGenerateKeypair(
    mut env: JNIEnv,
    _class: JClass,
) -> jobjectArray {
    let empty_array = env
        .new_object_array(0, "java/lang/String", JString::default())
        .map(|arr| arr.into_raw())
        .unwrap_or(std::ptr::null_mut());

    let keypair = crake_privacy::generate_keypair();
    let string_class = match env.find_class("java/lang/String") {
        Ok(cls) => cls,
        Err(_) => return empty_array,
    };

    let result_array = match env.new_object_array(2, string_class, JString::default()) {
        Ok(arr) => arr,
        Err(_) => return empty_array,
    };

    if let Ok(j_priv) = env.new_string(&keypair.private_key_hex) {
        let _ = env.set_object_array_element(&result_array, 0, j_priv);
    }
    if let Ok(j_pub) = env.new_string(&keypair.public_key_bech) {
        let _ = env.set_object_array_element(&result_array, 1, j_pub);
    }

    result_array.into_raw()
}

#[no_mangle]
pub extern "system" fn Java_org_florisboard_libnative_FlorisNative_nativePgponyEncrypt(
    mut env: JNIEnv,
    _class: JClass,
    plaintext: JString,
    recipient_pubkey: JString,
) -> jstring {
    let plain_str = match env.get_string(&plaintext) {
        Ok(s) => s.to_str().unwrap_or("").to_string(),
        Err(_) => return std::ptr::null_mut(),
    };
    let pub_str = match env.get_string(&recipient_pubkey) {
        Ok(s) => s.to_str().unwrap_or("").to_string(),
        Err(_) => return std::ptr::null_mut(),
    };

    match crake_privacy::pgpony_encrypt(&plain_str, &pub_str) {
        Ok(armored) => env.new_string(&armored).map(|s| s.into_raw()).unwrap_or(std::ptr::null_mut()),
        Err(_) => std::ptr::null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_org_florisboard_libnative_FlorisNative_nativePgponyDecrypt(
    mut env: JNIEnv,
    _class: JClass,
    armored_text: JString,
    private_key_hex: JString,
) -> jstring {
    let arm_str = match env.get_string(&armored_text) {
        Ok(s) => s.to_str().unwrap_or("").to_string(),
        Err(_) => return std::ptr::null_mut(),
    };
    let priv_str = match env.get_string(&private_key_hex) {
        Ok(s) => s.to_str().unwrap_or("").to_string(),
        Err(_) => return std::ptr::null_mut(),
    };

    match crake_privacy::pgpony_decrypt(&arm_str, &priv_str) {
        Ok(decrypted) => env.new_string(&decrypted).map(|s| s.into_raw()).unwrap_or(std::ptr::null_mut()),
        Err(_) => std::ptr::null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_org_florisboard_libnative_FlorisNative_nativePgponyIsArmored(
    mut env: JNIEnv,
    _class: JClass,
    text: JString,
) -> jboolean {
    let str_val = match env.get_string(&text) {
        Ok(s) => s.to_str().unwrap_or("").to_string(),
        Err(_) => return 0,
    };
    if crake_privacy::is_pgpony_message(&str_val) {
        1
    } else {
        0
    }
}

/// Scrubs incoming clipboard text and classifies its sensitivity in one JNI
/// crossing. Returns a flag character ('0'/'1' = sensitive) followed by the
/// cleaned text verbatim — fixed-width prefix, no escaping needed.
#[no_mangle]
pub extern "system" fn Java_org_florisboard_libnative_FlorisNative_nativeClipboardProcessText(
    mut env: JNIEnv,
    _class: JClass,
    raw_text: JString,
) -> jstring {
    if let Ok(s) = env.get_string(&raw_text) {
        let res = crake_privacy::process_incoming_text(s.to_str().unwrap_or(""));
        let payload = format!(
            "{}{}",
            if res.is_sensitive { '1' } else { '0' },
            res.cleaned_text
        );
        if let Ok(out) = env.new_string(&payload) {
            return out.into_raw();
        }
    }
    std::ptr::null_mut()
}

/// Retention sweep over the clipboard history: returns the ids of clips the
/// enabled rules (size limit / age expiry / sensitive TTL) say to remove.
/// `flags` carries bit 0 = pinned, bit 1 = sensitive per clip.
#[no_mangle]
#[allow(clippy::too_many_arguments)]
pub extern "system" fn Java_org_florisboard_libnative_FlorisNative_nativeClipboardRetentionSweep(
    env: JNIEnv,
    _class: JClass,
    ids: JLongArray,
    flags: JIntArray,
    created_ms: JLongArray,
    now_ms: jlong,
    limit_enabled: jboolean,
    max_unpinned: jint,
    expiry_enabled: jboolean,
    expiry_after_ms: jlong,
    sensitive_enabled: jboolean,
    sensitive_after_ms: jlong,
) -> jni::sys::jlongArray {
    let empty = env
        .new_long_array(0)
        .map(|arr| arr.into_raw())
        .unwrap_or(std::ptr::null_mut());

    let len = match env.get_array_length(&ids) {
        Ok(l) if l >= 0 => l as usize,
        _ => return empty,
    };
    let mut id_buf = vec![0i64; len];
    let mut flag_buf = vec![0i32; len];
    let mut created_buf = vec![0i64; len];
    if env.get_long_array_region(&ids, 0, &mut id_buf).is_err()
        || env.get_int_array_region(&flags, 0, &mut flag_buf).is_err()
        || env.get_long_array_region(&created_ms, 0, &mut created_buf).is_err()
    {
        return empty;
    }

    let clips: Vec<crake_privacy::ClipMeta> = (0..len)
        .map(|i| crake_privacy::ClipMeta {
            id: id_buf[i],
            created_at_ms: created_buf[i],
            is_pinned: flag_buf[i] & 1 != 0,
            is_sensitive: flag_buf[i] & 2 != 0,
        })
        .collect();
    let rules = crake_privacy::RetentionRules {
        limit_enabled: limit_enabled != 0,
        max_unpinned: max_unpinned.max(0) as usize,
        expiry_enabled: expiry_enabled != 0,
        expiry_after_ms,
        sensitive_expiry_enabled: sensitive_enabled != 0,
        sensitive_expiry_after_ms: sensitive_after_ms,
    };
    let removed = crake_privacy::retention_sweep(&clips, &rules, now_ms);

    let Ok(result) = env.new_long_array(removed.len() as jint) else {
        return empty;
    };
    if env.set_long_array_region(&result, 0, &removed).is_err() {
        return empty;
    }
    result.into_raw()
}

/// Index of the first history clip duplicating the incoming one, or -1.
/// `contents` carries text for text clips and the URI string for media clips.
#[no_mangle]
pub extern "system" fn Java_org_florisboard_libnative_FlorisNative_nativeClipboardFindDuplicate(
    mut env: JNIEnv,
    _class: JClass,
    kinds: JIntArray,
    contents: JObjectArray,
    new_kind: jint,
    new_content: JString,
) -> jint {
    let len = match env.get_array_length(&kinds) {
        Ok(l) if l >= 0 => l as usize,
        _ => return -1,
    };
    let mut kind_buf = vec![0i32; len];
    if env.get_int_array_region(&kinds, 0, &mut kind_buf).is_err() {
        return -1;
    }
    let kinds_u8: Vec<u8> = kind_buf.iter().map(|&k| k.clamp(0, 255) as u8).collect();

    let mut content_strs = Vec::with_capacity(len);
    for i in 0..len {
        let Ok(elem) = env.get_object_array_element(&contents, i as jint) else {
            return -1;
        };
        let jstr: JString = elem.into();
        let s = env
            .get_string(&jstr)
            .map(|v| v.to_str().unwrap_or("").to_string())
            .unwrap_or_default();
        content_strs.push(s);
    }
    let content_refs: Vec<&str> = content_strs.iter().map(|s| s.as_str()).collect();

    let new_content_str = env
        .get_string(&new_content)
        .map(|s| s.to_str().unwrap_or("").to_string())
        .unwrap_or_default();

    match crake_privacy::find_duplicate(
        &kinds_u8,
        &content_refs,
        new_kind.clamp(0, 255) as u8,
        &new_content_str,
    ) {
        Some(index) => index.min(jint::MAX as usize) as jint,
        None => -1,
    }
}

/// Assigns each history clip to a display group (0 pinned, 1 recent,
/// 2 other), returned as one byte per clip. `flags` bit 0 = pinned.
#[no_mangle]
pub extern "system" fn Java_org_florisboard_libnative_FlorisNative_nativeClipboardClassifyHistory(
    env: JNIEnv,
    _class: JClass,
    flags: JIntArray,
    created_ms: JLongArray,
    now_ms: jlong,
) -> jni::sys::jbyteArray {
    let empty = env
        .byte_array_from_slice(&[])
        .map(|arr| arr.into_raw())
        .unwrap_or(std::ptr::null_mut());

    let len = match env.get_array_length(&flags) {
        Ok(l) if l >= 0 => l as usize,
        _ => return empty,
    };
    let mut flag_buf = vec![0i32; len];
    let mut created_buf = vec![0i64; len];
    if env.get_int_array_region(&flags, 0, &mut flag_buf).is_err()
        || env.get_long_array_region(&created_ms, 0, &mut created_buf).is_err()
    {
        return empty;
    }
    let pinned: Vec<bool> = flag_buf.iter().map(|&f| f & 1 != 0).collect();
    let groups = crake_privacy::classify_history(&pinned, &created_buf, now_ms);
    env.byte_array_from_slice(&groups)
        .map(|arr| arr.into_raw())
        .unwrap_or(empty)
}

/// AOSP-semantics MIME type comparison where `desired` may be a pattern.
#[no_mangle]
pub extern "system" fn Java_org_florisboard_libnative_FlorisNative_nativeClipboardCompareMimeTypes(
    mut env: JNIEnv,
    _class: JClass,
    concrete: JString,
    desired: JString,
) -> jboolean {
    let concrete_str = env
        .get_string(&concrete)
        .map(|s| s.to_str().unwrap_or("").to_string())
        .unwrap_or_default();
    let desired_str = env
        .get_string(&desired)
        .map(|s| s.to_str().unwrap_or("").to_string())
        .unwrap_or_default();
    if crake_privacy::compare_mime_types(&concrete_str, &desired_str) {
        1
    } else {
        0
    }
}

#[no_mangle]
pub extern "system" fn Java_org_florisboard_libnative_FlorisNative_nativeToBritishSpelling(
    mut env: JNIEnv,
    _class: JClass,
    word: JString,
) -> jstring {
    let empty = env
        .new_string("")
        .map(|s| s.into_raw())
        .unwrap_or(std::ptr::null_mut());
    let w = match env.get_string(&word) {
        Ok(s) => s.to_str().unwrap_or("").to_string(),
        Err(_) => return empty,
    };
    match crake_core::british_spelling::to_british_spelling(&w.to_lowercase()) {
        Some(br) => env.new_string(br).map(|s| s.into_raw()).unwrap_or(empty),
        None => empty,
    }
}

// ---------------------------------------------------------------------------
// Composers (ime/text/composing): Hangul, Kana, rule-table
// ---------------------------------------------------------------------------

static RULE_COMPOSERS: Lazy<RwLock<Vec<crake_core::RuleComposer>>> =
    Lazy::new(|| RwLock::new(Vec::new()));

/// Composer action for the stateless composers. Returns "N|text" where N is
/// the number of UTF-16 code units to delete before the cursor and text is
/// the replacement (may itself contain '|'; the Kotlin side splits with
/// limit = 2). Returns null for an unknown kind or on string-conversion
/// failure, which the Kotlin shim treats as "no action".
#[no_mangle]
pub extern "system" fn Java_org_florisboard_libnative_FlorisNative_nativeComposerAction(
    mut env: JNIEnv,
    _class: JClass,
    kind: JString,
    preceding: JString,
    to_insert: JString,
) -> jstring {
    let kind = match env.get_string(&kind) {
        Ok(s) => s.to_str().unwrap_or("").to_string(),
        Err(_) => return std::ptr::null_mut(),
    };
    let to_insert = match env.get_string(&to_insert) {
        Ok(s) => match s.to_str() {
            Ok(v) => v.to_string(),
            Err(_) => return std::ptr::null_mut(),
        },
        Err(_) => return std::ptr::null_mut(),
    };
    // A preceding text whose UTF-16 tail is a lone surrogate half cannot
    // cross JNI as UTF-8; U+FFFD matches nothing in any composer table and
    // yields the same no-action result the Kotlin code produced.
    let preceding = env
        .get_string(&preceding)
        .ok()
        .and_then(|s| s.to_str().map(|v| v.to_string()).ok())
        .unwrap_or_else(|| "\u{FFFD}".to_string());
    let (n, text) = match kind.as_str() {
        "hangul-unicode" => crake_core::hangul_unicode_actions(&preceding, &to_insert),
        "kana-unicode" => crake_core::kana_unicode_actions(&preceding, &to_insert),
        _ => return std::ptr::null_mut(),
    };
    let payload = format!("{n}|{text}");
    env.new_string(&payload)
        .map(|s| s.into_raw())
        .unwrap_or(std::ptr::null_mut())
}

/// Registers a rule table for the "with-rules" composer. The blob encodes
/// entries in JSON insertion order as key U+001F value, entries separated by
/// U+001E. Returns a handle for nativeComposerActionRules, or -1 on a
/// malformed blob.
#[no_mangle]
pub extern "system" fn Java_org_florisboard_libnative_FlorisNative_nativeComposerRegisterRules(
    mut env: JNIEnv,
    _class: JClass,
    rules_blob: JString,
) -> jlong {
    let blob = match env.get_string(&rules_blob) {
        Ok(s) => match s.to_str() {
            Ok(v) => v.to_string(),
            Err(_) => return -1,
        },
        Err(_) => return -1,
    };
    let mut entries: Vec<(String, String)> = Vec::new();
    if !blob.is_empty() {
        for entry in blob.split('\u{001E}') {
            match entry.split_once('\u{001F}') {
                Some((k, v)) => entries.push((k.to_string(), v.to_string())),
                None => return -1,
            }
        }
    }
    let composer = crake_core::RuleComposer::new(entries);
    match RULE_COMPOSERS.write() {
        Ok(mut reg) => {
            reg.push(composer);
            (reg.len() - 1) as jlong
        }
        Err(_) => -1,
    }
}

/// Rule-table composer action for a previously registered handle. Same
/// "N|text" payload as nativeComposerAction; null on unknown handle.
#[no_mangle]
pub extern "system" fn Java_org_florisboard_libnative_FlorisNative_nativeComposerActionRules(
    mut env: JNIEnv,
    _class: JClass,
    handle: jlong,
    preceding: JString,
    to_insert: JString,
) -> jstring {
    let to_insert = match env.get_string(&to_insert) {
        Ok(s) => match s.to_str() {
            Ok(v) => v.to_string(),
            Err(_) => return std::ptr::null_mut(),
        },
        Err(_) => return std::ptr::null_mut(),
    };
    let preceding = env
        .get_string(&preceding)
        .ok()
        .and_then(|s| s.to_str().map(|v| v.to_string()).ok())
        .unwrap_or_else(|| "\u{FFFD}".to_string());
    let reg = match RULE_COMPOSERS.read() {
        Ok(r) => r,
        Err(_) => return std::ptr::null_mut(),
    };
    let composer = match usize::try_from(handle).ok().and_then(|h| reg.get(h)) {
        Some(c) => c,
        None => return std::ptr::null_mut(),
    };
    let (n, text) = composer.get_actions(&preceding, &to_insert);
    let payload = format!("{n}|{text}");
    env.new_string(&payload)
        .map(|s| s.into_raw())
        .unwrap_or(std::ptr::null_mut())
}
