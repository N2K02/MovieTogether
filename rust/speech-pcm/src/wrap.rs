//! Choose the nearest ASCII-space UTF-16 offset to the midpoint.
//! Left wins ties, exactly matching Kotlin's first minByOrNull result.
use jni_sys::{jclass, jint, jstring, JNIEnv};

const MAX_UNITS: usize = 16384;
const FALLBACK: i32 = -2;
const NO_CUT: i32 = -1;

fn cut(text: &[u16]) -> i32 {
    if text.len() > MAX_UNITS { return FALLBACK; }
    if text.is_empty() { return NO_CUT; }
    let middle = text.len() / 2;
    for distance in 0..=middle {
        // The left candidate is always valid; the right may pass the end.
        let left = middle - distance;
        if text[left] == 32 { return left as i32; }
        let right = middle + distance;
        if distance != 0 && text.get(right) == Some(&32) { return right as i32; }
    }
    NO_CUT
}

/// SAFETY: JVM-owned environment and typed immutable string; no reference or
/// borrowed buffer survives this call, and no JNI call occurs during scanning.
#[no_mangle]
pub unsafe extern "system" fn Java_com_movietogether_app_watch_SubtitleWrap_cutNative(
    env: *mut JNIEnv, _: jclass, text: jstring,
) -> jint {
    if env.is_null() || text.is_null() { return FALLBACK; }
    let table = unsafe { &(**env).v1_2 };
    let len = unsafe { (table.GetStringLength)(env,text) };
    if unsafe { (table.ExceptionCheck)(env) } || len < 0 || len as usize > MAX_UNITS {
        return FALLBACK;
    }
    if len == 0 { return NO_CUT; }
    let chars = unsafe { (table.GetStringChars)(env,text,core::ptr::null_mut()) };
    if chars.is_null() { return FALLBACK; }
    let result = cut(unsafe { core::slice::from_raw_parts(chars,len as usize) });
    unsafe { (table.ReleaseStringChars)(env,text,chars) };
    if unsafe { (table.ExceptionCheck)(env) } { FALLBACK } else { result }
}

#[cfg(test)]
mod tests {
    use super::*;
    fn reference(text: &[u16]) -> i32 {
        if text.len() > MAX_UNITS { return FALLBACK; }
        text.iter().enumerate().filter(|(_,c)| **c==32).min_by_key(|(i,_)| i.abs_diff(text.len()/2))
            .map_or(NO_CUT, |(i,_)| i as i32)
    }
    #[test]
    fn boundaries_tie_and_utf16() {
        assert_eq!(cut(&[]),NO_CUT);
        assert_eq!(cut(&[32]),0);
        assert_eq!(cut(&[1,32,1,32,1]),1);
        assert_eq!(cut(&[0xd800,0xdc00,32,0xd800]),2);
        assert_eq!(cut(&[0xa0,0x2003,9]),NO_CUT);
        assert_eq!(cut(&[0;MAX_UNITS+1]),FALLBACK);
    }
    #[test]
    fn every_pair_and_generated_cut_matches_reference() {
        for len in 1..80 {
            for a in 0..len {
                for b in 0..len {
                    let mut text=vec![0x65;len];text[a]=32;text[b]=32;
                    assert_eq!(cut(&text),reference(&text));
                }
            }
        }
        let mut seed=31u32;
        for len in 0..2048 {
            let text=(0..len).map(|_| {
                seed=seed.wrapping_mul(1664525).wrapping_add(1013904223);
                if seed%19==0 {32}else{(seed>>8) as u16}
            }).collect::<Vec<_>>();
            assert_eq!(cut(&text),reference(&text));
        }
    }
}
