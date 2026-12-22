//! High-speed zero-regex parsers for all lyric formats supported by LyricSync:
//! TTML, QRC, KRC, YRC, Musixmatch RichSync JSON, Enhanced LRC, Standard LRC, and Plain text.
//!
//! Includes native format auto-detection, `[offset:]` support, credit/ad junk line classification,
//! interlude insertion, and compact little-endian binary encoding (`LS\x01`) for zero-overhead JNI transfer.

use crate::matcher::{is_non_latin, title_similarity};

pub const FMT_AUTO: u8 = 0;
pub const FMT_TTML: u8 = 1;
pub const FMT_QRC: u8 = 2;
pub const FMT_KRC: u8 = 3;
pub const FMT_YRC: u8 = 4;
pub const FMT_ENHANCED_LRC: u8 = 5;
pub const FMT_LRC: u8 = 6;
pub const FMT_PLAIN: u8 = 7;
pub const FMT_RICHSYNC: u8 = 8;

pub const TYPE_SYLLABLE: u8 = 0;
pub const TYPE_LINE: u8 = 1;
pub const TYPE_STATIC: u8 = 2;

const INTERLUDE_GAP_MS: i64 = 3000;

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Word {
    pub start_ms: i64,
    pub end_ms: i64,
    pub text: String,
    pub is_part_of_word: bool,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct BgLine {
    pub start_ms: i64,
    pub end_ms: i64,
    pub text: String,
    pub words: Vec<Word>,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct LyricsLine {
    pub start_ms: i64,
    pub end_ms: i64,
    pub text: String,
    pub words: Vec<Word>,
    pub is_interlude: bool,
    pub background: Vec<BgLine>,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct LyricsDoc {
    pub kind_type: u8,
    pub lines: Vec<LyricsLine>,
}

impl LyricsDoc {
    pub fn new(kind_type: u8) -> Self {
        Self {
            kind_type,
            lines: Vec::new(),
        }
    }

    /// Encodes this document into the compact `LS\x01` little-endian binary format for Java `ByteBuffer`.
    pub fn encode_binary(&self) -> Vec<u8> {
        let mut buf = Vec::with_capacity(16 + self.lines.len() * 64);
        buf.extend_from_slice(b"LS");
        buf.push(1u8); // protocol version 1
        buf.push(self.kind_type);
        push_u32(&mut buf, self.lines.len() as u32);
        for line in &self.lines {
            push_i64(&mut buf, line.start_ms);
            push_i64(&mut buf, line.end_ms);
            buf.push(if line.is_interlude { 1 } else { 0 });
            push_str(&mut buf, &line.text);
            push_u32(&mut buf, line.words.len() as u32);
            for w in &line.words {
                push_i64(&mut buf, w.start_ms);
                push_i64(&mut buf, w.end_ms);
                buf.push(if w.is_part_of_word { 1 } else { 0 });
                push_str(&mut buf, &w.text);
            }
            push_u32(&mut buf, line.background.len() as u32);
            for bg in &line.background {
                push_i64(&mut buf, bg.start_ms);
                push_i64(&mut buf, bg.end_ms);
                push_str(&mut buf, &bg.text);
                push_u32(&mut buf, bg.words.len() as u32);
                for w in &bg.words {
                    push_i64(&mut buf, w.start_ms);
                    push_i64(&mut buf, w.end_ms);
                    buf.push(if w.is_part_of_word { 1 } else { 0 });
                    push_str(&mut buf, &w.text);
                }
            }
        }
        buf
    }
}

#[inline]
fn push_u32(buf: &mut Vec<u8>, v: u32) {
    buf.extend_from_slice(&v.to_le_bytes());
}

#[inline]
fn push_i64(buf: &mut Vec<u8>, v: i64) {
    buf.extend_from_slice(&v.to_le_bytes());
}

#[inline]
fn push_str(buf: &mut Vec<u8>, s: &str) {
    let b = s.as_bytes();
    push_u32(buf, b.len() as u32);
    buf.extend_from_slice(b);
}

// ── Syllable builder (mirrors SyllableLine.java) ──────────────────────────────

struct Syl {
    begin: i64,
    end: i64,
    text: String,
    space_after: bool,
}

struct SyllableBuilder {
    lead: Vec<Syl>,
    bg: Vec<Syl>,
}

impl SyllableBuilder {
    fn new() -> Self {
        Self {
            lead: Vec::new(),
            bg: Vec::new(),
        }
    }

    fn syllable(&mut self, begin: i64, end: i64, raw: &str, background: bool) {
        if begin < 0 {
            return;
        }
        let trimmed = raw.trim();
        if trimmed.is_empty() {
            return;
        }
        let list = if background { &mut self.bg } else { &mut self.lead };
        let leading_ws = raw.chars().next().map_or(false, char::is_whitespace);
        let trailing_ws = raw.chars().last().map_or(false, char::is_whitespace);
        if leading_ws {
            if let Some(prev) = list.last_mut() {
                prev.space_after = true;
            }
        }
        list.push(Syl {
            begin,
            end: end.max(begin),
            text: trimmed.to_string(),
            space_after: trailing_ws,
        });
    }

    fn space(&mut self, background: bool) {
        let list = if background { &mut self.bg } else { &mut self.lead };
        if let Some(prev) = list.last_mut() {
            prev.space_after = true;
        }
    }

    fn build(self, mut begin: i64, mut end: i64, fallback_text: &str) -> Option<LyricsLine> {
        let text = if self.lead.is_empty() {
            fallback_text.trim().to_string()
        } else {
            join_syls(&self.lead)
        };
        if text.is_empty() {
            return None;
        }
        if begin < 0 {
            if let Some(first) = self.lead.first() {
                begin = first.begin;
            }
        }
        if end < begin {
            if let Some(last) = self.lead.last() {
                end = last.end;
            }
        }
        let start_ms = begin.max(0);
        let end_ms = end.max(start_ms);
        let words = syls_to_words(&self.lead);
        let mut background = Vec::new();
        if !self.bg.is_empty() {
            let bg_start = self.bg.first().map_or(start_ms, |s| s.begin);
            let bg_end = self.bg.last().map_or(end_ms, |s| s.end).max(bg_start);
            background.push(BgLine {
                start_ms: bg_start,
                end_ms: bg_end,
                text: join_syls(&self.bg),
                words: syls_to_words(&self.bg),
            });
        }
        Some(LyricsLine {
            start_ms,
            end_ms,
            text,
            words,
            is_interlude: false,
            background,
        })
    }
}

fn syls_to_words(syls: &[Syl]) -> Vec<Word> {
    let mut out = Vec::with_capacity(syls.len());
    for (i, s) in syls.iter().enumerate() {
        let is_part = !s.space_after && (i + 1 < syls.len()) && !is_non_latin(&s.text);
        out.push(Word {
            start_ms: s.begin,
            end_ms: s.end,
            text: s.text.clone(),
            is_part_of_word: is_part,
        });
    }
    out
}

fn join_syls(syls: &[Syl]) -> String {
    let mut sb = String::new();
    for (i, s) in syls.iter().enumerate() {
        sb.push_str(&s.text);
        if s.space_after && i + 1 < syls.len() {
            sb.push(' ');
        }
    }
    sb
}

fn split_line_into_words(line: &mut LyricsLine) {
    let trimmed = line.text.trim();
    if trimmed.is_empty() {
        return;
    }
    let tokens: Vec<&str> = trimmed.split_whitespace().collect();
    if tokens.is_empty() {
        return;
    }
    let total_chars: usize = tokens.iter().map(|t| t.encode_utf16().count().max(1)).sum();
    let duration = (line.end_ms - line.start_ms).max(500);
    let mut t0 = line.start_ms;
    line.words.clear();
    for (i, tok) in tokens.iter().enumerate() {
        let wlen = tok.encode_utf16().count().max(1) as i64;
        let d = if i + 1 == tokens.len() {
            (line.end_ms - t0).max(100)
        } else {
            duration * wlen / (total_chars as i64)
        };
        line.words.push(Word {
            start_ms: t0,
            end_ms: t0 + d,
            text: (*tok).to_string(),
            is_part_of_word: false,
        });
        t0 += d;
    }
}

pub fn insert_interludes(doc: &mut LyricsDoc, gap_threshold_ms: i64) {
    if doc.lines.len() < 2 {
        return;
    }
    if doc.lines[0].start_ms >= gap_threshold_ms {
        let first_start = doc.lines[0].start_ms;
        doc.lines.insert(
            0,
            LyricsLine {
                start_ms: 0,
                end_ms: first_start,
                text: String::new(),
                words: Vec::new(),
                is_interlude: true,
                background: Vec::new(),
            },
        );
    }
    let mut i = doc.lines.len() - 1;
    while i > 0 {
        let prev_interlude = doc.lines[i - 1].is_interlude;
        let curr_interlude = doc.lines[i].is_interlude;
        if !prev_interlude && !curr_interlude {
            let prev_end = doc.lines[i - 1].end_ms;
            let curr_start = doc.lines[i].start_ms;
            if curr_start - prev_end >= gap_threshold_ms {
                doc.lines.insert(
                    i,
                    LyricsLine {
                        start_ms: prev_end,
                        end_ms: curr_start,
                        text: String::new(),
                        words: Vec::new(),
                        is_interlude: true,
                        background: Vec::new(),
                    },
                );
            }
        }
        i -= 1;
    }
}

// ── Format Detection ──────────────────────────────────────────────────────────

pub fn detect_format(raw: &str) -> u8 {
    if raw.is_empty() {
        return FMT_PLAIN;
    }
    let trimmed = raw.trim_start();
    if raw.contains("<tt") && raw.contains("<p") {
        return FMT_TTML;
    }
    if trimmed.starts_with('[') && raw.contains("\"ts\"") && raw.contains("\"l\"") {
        return FMT_RICHSYNC;
    }
    if raw.contains("LyricContent=") {
        return FMT_QRC;
    }

    let mut has_qrc = false;
    let mut has_krc = false;
    let mut has_yrc = false;
    let mut has_lrc = false;
    let mut has_word_tag = false;

    for line in raw.lines() {
        let l = line.trim();
        if l.is_empty() {
            continue;
        }
        if let Some((_, _, rest)) = parse_bracket_pair(l) {
            if contains_krc_tag(rest) {
                has_krc = true;
                break;
            }
            if contains_yrc_tag(rest) {
                has_yrc = true;
            } else if contains_qrc_tag(rest) {
                has_qrc = true;
            }
        }
        if parse_lrc_tag(l).is_some() {
            has_lrc = true;
            if contains_lrc_word_tag(l) {
                has_word_tag = true;
            }
        }
    }

    if has_qrc {
        return FMT_QRC;
    }
    if has_krc {
        return FMT_KRC;
    }
    if has_yrc {
        return FMT_YRC;
    }
    if has_lrc {
        return if has_word_tag { FMT_ENHANCED_LRC } else { FMT_LRC };
    }
    FMT_PLAIN
}

pub fn parse(raw: &str, format: u8) -> LyricsDoc {
    let fmt = if format == FMT_AUTO {
        detect_format(raw)
    } else {
        format
    };
    match fmt {
        FMT_TTML => parse_ttml(raw),
        FMT_QRC => parse_qrc(raw),
        FMT_KRC => parse_krc(raw),
        FMT_YRC => parse_yrc(raw),
        FMT_ENHANCED_LRC => parse_enhanced_lrc(raw),
        FMT_LRC => parse_lrc(raw),
        FMT_RICHSYNC => parse_richsync(raw),
        _ => parse_plain(raw),
    }
}

// ── Primitive Numeric / Tag Scanners ──────────────────────────────────────────

fn parse_u64_prefix(s: &str) -> Option<(u64, &str)> {
    let bytes = s.as_bytes();
    let mut i = 0;
    let mut val = 0u64;
    while i < bytes.len() && bytes[i].is_ascii_digit() {
        val = val.saturating_mul(10).saturating_add((bytes[i] - b'0') as u64);
        i += 1;
    }
    if i == 0 {
        None
    } else {
        Some((val, &s[i..]))
    }
}

fn parse_i64_prefix(s: &str) -> Option<(i64, &str)> {
    let (neg, rest) = if let Some(r) = s.strip_prefix('-') {
        (true, r)
    } else if let Some(r) = s.strip_prefix('+') {
        (false, r)
    } else {
        (false, s)
    };
    let (v, tail) = parse_u64_prefix(rest)?;
    let sv = v.min(i64::MAX as u64) as i64;
    Some((if neg { -sv } else { sv }, tail))
}

/// Parses `[start,dur]` at the start of `s`, returning `(start, dur, rest)`.
fn parse_bracket_pair(s: &str) -> Option<(i64, i64, &str)> {
    let r = s.strip_prefix('[')?;
    let (a, r) = parse_u64_prefix(r)?;
    let r = r.strip_prefix(',')?;
    let (b, r) = parse_u64_prefix(r)?;
    let r = r.strip_prefix(']')?;
    Some((a as i64, b as i64, r))
}

/// Parses `<a,b,c>` at start of `s`, returning `(a, b, rest)`.
fn parse_krc_tag(s: &str) -> Option<(i64, i64, &str)> {
    let r = s.strip_prefix('<')?;
    let (a, r) = parse_u64_prefix(r)?;
    let r = r.strip_prefix(',')?;
    let (b, r) = parse_u64_prefix(r)?;
    let r = r.strip_prefix(',')?;
    let (_, r) = parse_i64_prefix(r)?;
    let r = r.strip_prefix('>')?;
    Some((a as i64, b as i64, r))
}

/// Parses `(a,b,c)` at start of `s`, returning `(a, b, rest)`.
fn parse_yrc_tag(s: &str) -> Option<(i64, i64, &str)> {
    let r = s.strip_prefix('(')?;
    let (a, r) = parse_u64_prefix(r)?;
    let r = r.strip_prefix(',')?;
    let (b, r) = parse_u64_prefix(r)?;
    let r = r.strip_prefix(',')?;
    let (_, r) = parse_i64_prefix(r)?;
    let r = r.strip_prefix(')')?;
    Some((a as i64, b as i64, r))
}

/// Parses `(a,b)` at start of `s`, returning `(a, b, rest)`.
fn parse_qrc_tag(s: &str) -> Option<(i64, i64, &str)> {
    let r = s.strip_prefix('(')?;
    let (a, r) = parse_u64_prefix(r)?;
    let r = r.strip_prefix(',')?;
    let (b, r) = parse_u64_prefix(r)?;
    let r = r.strip_prefix(')')?;
    Some((a as i64, b as i64, r))
}

fn contains_krc_tag(s: &str) -> bool {
    let bytes = s.as_bytes();
    for i in 0..bytes.len() {
        if bytes[i] == b'<' && parse_krc_tag(&s[i..]).is_some() {
            return true;
        }
    }
    false
}

fn contains_yrc_tag(s: &str) -> bool {
    let bytes = s.as_bytes();
    for i in 0..bytes.len() {
        if bytes[i] == b'(' && parse_yrc_tag(&s[i..]).is_some() {
            return true;
        }
    }
    false
}

fn contains_qrc_tag(s: &str) -> bool {
    let bytes = s.as_bytes();
    for i in 0..bytes.len() {
        if bytes[i] == b'(' && parse_qrc_tag(&s[i..]).is_some() {
            return true;
        }
    }
    false
}

/// Parses `[mm:ss]`, `[mm:ss.x]`, `[mm:ss.xx]`, `[mm:ss.xxx]`, or `[mm:ss:xx]` at start of `s`.
fn parse_lrc_tag(s: &str) -> Option<(i64, &str)> {
    parse_delimited_timestamp(s, b'[', b']')
}

/// Parses `<mm:ss.xx>` at start of `s`.
fn parse_lrc_word_tag(s: &str) -> Option<(i64, &str)> {
    parse_delimited_timestamp(s, b'<', b'>')
}

fn parse_delimited_timestamp(s: &str, open: u8, close: u8) -> Option<(i64, &str)> {
    let bytes = s.as_bytes();
    if bytes.first().copied() != Some(open) {
        return None;
    }
    let r = &s[1..];
    let (min, r1) = parse_u64_prefix(r)?;
    let min_digits = r.len() - r1.len();
    if min_digits == 0 || min_digits > 3 {
        return None;
    }
    let r = r1.strip_prefix(':')?;
    let (sec, r2) = parse_u64_prefix(r)?;
    let sec_digits = r.len() - r2.len();
    if sec_digits == 0 || sec_digits > 2 {
        return None;
    }
    let mut ms = 0u64;
    let r_end = if r2.starts_with('.') || r2.starts_with(':') {
        let frac_src = &r2[1..];
        let (frac, r3) = parse_u64_prefix(frac_src)?;
        let fdigits = frac_src.len() - r3.len();
        if fdigits == 0 || fdigits > 3 {
            return None;
        }
        ms = match fdigits {
            1 => frac * 100,
            2 => frac * 10,
            _ => frac,
        };
        r3
    } else {
        r2
    };
    if r_end.as_bytes().first().copied() != Some(close) {
        return None;
    }
    let total_ms = (min * 60_000 + sec * 1_000 + ms) as i64;
    Some((total_ms, &r_end[1..]))
}

fn contains_lrc_word_tag(s: &str) -> bool {
    let bytes = s.as_bytes();
    for i in 0..bytes.len() {
        if bytes[i] == b'<' && parse_lrc_word_tag(&s[i..]).is_some() {
            return true;
        }
    }
    false
}

/// Scans `[offset:±ms]` metadata tag in LRC / Enhanced LRC.
/// Per LRC spec, positive offset shifts lyrics earlier (`time - offset`).
fn parse_lrc_offset(raw: &str) -> i64 {
    for line in raw.lines().take(30) {
        let t = line.trim();
        let b = t.as_bytes();
        if b.len() > 8 && b[0] == b'[' && b[1..8].eq_ignore_ascii_case(b"offset:") {
            if let Some(close) = t[8..].find(']') {
                let num_str = t[8..8 + close].trim();
                if let Some((val, tail)) = parse_i64_prefix(num_str) {
                    if tail.trim().is_empty() {
                        return val;
                    }
                }
            }
        }
    }
    0
}

// ── KRC & YRC Parsers ─────────────────────────────────────────────────────────

pub fn parse_krc(raw: &str) -> LyricsDoc {
    parse_word_timed(raw, true)
}

pub fn parse_yrc(raw: &str) -> LyricsDoc {
    parse_word_timed(raw, false)
}

fn parse_word_timed(raw: &str, is_krc: bool) -> LyricsDoc {
    let mut doc = LyricsDoc::new(TYPE_SYLLABLE);
    for raw_line in raw.lines() {
        let line = raw_line.trim();
        let Some((line_start, line_dur, rest)) = parse_bracket_pair(line) else {
            continue;
        };
        let mut syl = SyllableBuilder::new();
        let mut i = 0usize;
        let bytes = rest.as_bytes();
        let open = if is_krc { b'<' } else { b'(' };

        while i < bytes.len() {
            if bytes[i] != open {
                i += 1;
                continue;
            }
            let parsed = if is_krc {
                parse_krc_tag(&rest[i..])
            } else {
                parse_yrc_tag(&rest[i..])
            };
            let Some((w_start, w_dur, after_tag)) = parsed else {
                i += 1;
                continue;
            };
            let after_offset = rest.len() - after_tag.len();
            // Advance until the next valid tag
            let mut next_tag = after_offset;
            while next_tag < bytes.len() {
                if bytes[next_tag] == open {
                    let valid = if is_krc {
                        parse_krc_tag(&rest[next_tag..]).is_some()
                    } else {
                        parse_yrc_tag(&rest[next_tag..]).is_some()
                    };
                    if valid {
                        break;
                    }
                }
                next_tag += 1;
            }
            let word_text = &rest[after_offset..next_tag];
            if !word_text.is_empty() {
                if word_text.trim().is_empty() {
                    syl.space(false);
                } else {
                    let abs_start = if is_krc { line_start + w_start } else { w_start };
                    syl.syllable(abs_start, abs_start + w_dur, word_text, false);
                }
            }
            i = next_tag;
        }
        if let Some(ll) = syl.build(line_start, line_start + line_dur, "") {
            doc.lines.push(ll);
        }
    }
    if doc.lines.is_empty() {
        doc.kind_type = TYPE_LINE;
        return doc;
    }
    insert_interludes(&mut doc, INTERLUDE_GAP_MS);
    doc
}

// ── QRC Parser ────────────────────────────────────────────────────────────────

fn xml_unescape(s: &str) -> String {
    if !s.contains('&') {
        return s.to_string();
    }
    let mut out = String::with_capacity(s.len());
    let bytes = s.as_bytes();
    let mut i = 0;
    while i < bytes.len() {
        if bytes[i] == b'&' {
            if let Some(semi_rel) = s[i + 1..].find(';') {
                if semi_rel <= 10 {
                    let ent = &s[i + 1..i + 1 + semi_rel];
                    let decoded = match ent {
                        "quot" => Some('"'),
                        "apos" => Some('\''),
                        "lt" => Some('<'),
                        "gt" => Some('>'),
                        "amp" => Some('&'),
                        _ if ent.starts_with("#x") || ent.starts_with("#X") => {
                            u32::from_str_radix(&ent[2..], 16).ok().and_then(char::from_u32)
                        }
                        _ if ent.starts_with('#') => {
                            ent[1..].parse::<u32>().ok().and_then(char::from_u32)
                        }
                        _ => None,
                    };
                    if let Some(ch) = decoded {
                        out.push(ch);
                        i += semi_rel + 2;
                        continue;
                    }
                }
            }
        }
        let ch = s[i..].chars().next().unwrap();
        out.push(ch);
        i += ch.len_utf8();
    }
    out
}

fn unwrap_qrc_envelope(raw: &str) -> String {
    let needle = "LyricContent=\"";
    if let Some(pos) = raw.find(needle) {
        let start = pos + needle.len();
        let rest = &raw[start..];
        // Find closing `"` followed by optional whitespace and `/>`, `>`, or another XML attribute
        let bytes = rest.as_bytes();
        for i in 0..bytes.len() {
            if bytes[i] == b'"' {
                let tail = rest[i + 1..].trim_start();
                if tail.starts_with("/>")
                    || tail.starts_with('>')
                    || tail.starts_with("Lyric")
                    || tail.is_empty()
                {
                    return xml_unescape(&rest[..i]);
                }
            }
        }
        // Fallback: last `"` before `/>`
        if let Some(end) = rest.rfind('"') {
            return xml_unescape(&rest[..end]);
        }
    }
    raw.to_string()
}

pub fn parse_qrc(raw: &str) -> LyricsDoc {
    let mut doc = LyricsDoc::new(TYPE_SYLLABLE);
    let body = unwrap_qrc_envelope(raw);
    for raw_line in body.lines() {
        let line = raw_line.trim();
        let Some((line_start, line_dur, rest)) = parse_bracket_pair(line) else {
            continue;
        };
        let mut syl = SyllableBuilder::new();
        let bytes = rest.as_bytes();
        let mut from = 0usize;
        let mut i = 0usize;
        while i < bytes.len() {
            if bytes[i] == b'(' {
                if let Some((w_start, w_dur, after)) = parse_qrc_tag(&rest[i..]) {
                    let word_text = &rest[from..i];
                    if word_text.trim().is_empty() {
                        if !word_text.is_empty() {
                            syl.space(false);
                        }
                    } else {
                        syl.syllable(w_start, w_start + w_dur, word_text, false);
                    }
                    let consumed = rest.len() - after.len();
                    from = consumed;
                    i = consumed;
                    continue;
                }
            }
            i += 1;
        }
        if let Some(ll) = syl.build(line_start, line_start + line_dur, "") {
            doc.lines.push(ll);
        }
    }
    if doc.lines.is_empty() {
        doc.kind_type = TYPE_LINE;
        return doc;
    }
    insert_interludes(&mut doc, INTERLUDE_GAP_MS);
    doc
}

// ── TTML Parser (Zero-Dependency Streaming XML Scanner) ───────────────────────

/// Parses a non-negative decimal seconds string (e.g. `"12.345"`, `"30.189"`, `"5"`, `"0.3"`)
/// directly into rounded milliseconds without pulling in `str::parse::<f64>()` tables.
fn parse_decimal_ms(s: &str) -> Option<i64> {
    let s = s.trim();
    if s.is_empty() {
        return None;
    }
    let (neg, body) = if let Some(r) = s.strip_prefix('-') {
        (true, r)
    } else if let Some(r) = s.strip_prefix('+') {
        (false, r)
    } else {
        (false, s)
    };
    let mut iter = body.splitn(2, '.');
    let whole_s = iter.next()?;
    let frac_s = iter.next();
    let whole: i64 = if whole_s.is_empty() {
        0
    } else {
        let (v, tail) = parse_u64_prefix(whole_s)?;
        if !tail.is_empty() {
            return None;
        }
        v.min(1_000_000_000) as i64
    };
    let mut ms = whole.saturating_mul(1000);
    if let Some(f) = frac_s {
        let fb = f.as_bytes();
        let mut frac_ms = 0i64;
        let mut mul = 100i64;
        let mut round_up = false;
        for (idx, &b) in fb.iter().enumerate() {
            if !b.is_ascii_digit() {
                if matches!(b, b'e' | b'E') {
                    // Rare scientific notation like 1e-3 -> ignore tail safely
                    break;
                }
                return None;
            }
            let d = (b - b'0') as i64;
            if idx < 3 {
                frac_ms += d * mul;
                mul /= 10;
            } else if idx == 3 && d >= 5 {
                round_up = true;
            }
        }
        ms += frac_ms + i64::from(round_up);
    }
    Some(if neg { -ms } else { ms })
}

fn parse_ttml_time(t: &str) -> i64 {
    let mut s = t.trim();
    if s.is_empty() {
        return -1;
    }
    if let Some(ms_str) = s.strip_suffix("ms") {
        return parse_decimal_ms(ms_str).map_or(-1, |v| (v + 500) / 1000);
    }
    if let Some(sec_str) = s.strip_suffix('s') {
        s = sec_str.trim();
    }
    let parts: Vec<&str> = s.split(':').collect();
    let Some(mut total_ms) = parse_decimal_ms(parts.last().unwrap()) else {
        return -1;
    };
    if parts.len() >= 2 {
        let Some((m, tail)) = parse_u64_prefix(parts[parts.len() - 2].trim()) else {
            return -1;
        };
        if !tail.is_empty() {
            return -1;
        }
        total_ms += (m as i64) * 60_000;
    }
    if parts.len() >= 3 {
        let Some((h, tail)) = parse_u64_prefix(parts[parts.len() - 3].trim()) else {
            return -1;
        };
        if !tail.is_empty() {
            return -1;
        }
        total_ms += (h as i64) * 3_600_000;
    }
    if total_ms < 0 { -1 } else { total_ms }
}

fn parse_xml_attr<'a>(attrs: &'a str, key: &str) -> Option<String> {
    let bytes = attrs.as_bytes();
    let mut i = 0;
    while i < bytes.len() {
        while i < bytes.len() && bytes[i].is_ascii_whitespace() {
            i += 1;
        }
        let name_start = i;
        while i < bytes.len() && !bytes[i].is_ascii_whitespace() && bytes[i] != b'=' && bytes[i] != b'/' {
            i += 1;
        }
        let name = &attrs[name_start..i];
        while i < bytes.len() && bytes[i].is_ascii_whitespace() {
            i += 1;
        }
        if i >= bytes.len() || bytes[i] != b'=' {
            i += 1;
            continue;
        }
        i += 1; // '='
        while i < bytes.len() && bytes[i].is_ascii_whitespace() {
            i += 1;
        }
        if i >= bytes.len() {
            break;
        }
        let quote = bytes[i];
        if quote != b'"' && quote != b'\'' {
            while i < bytes.len() && !bytes[i].is_ascii_whitespace() {
                i += 1;
            }
            continue;
        }
        i += 1;
        let val_start = i;
        while i < bytes.len() && bytes[i] != quote {
            i += 1;
        }
        let val = &attrs[val_start..i];
        if i < bytes.len() {
            i += 1;
        }
        if name == key {
            return Some(xml_unescape(val));
        }
    }
    None
}

struct TtmlLineState {
    begin: i64,
    end: i64,
    syl: SyllableBuilder,
    plain: String,
    current: String,
    stack: Vec<u8>, // 0 plain, 1 bg wrapper, 2 timed span
    bg_depth: i32,
    s_begin: i64,
    s_end: i64,
}

impl TtmlLineState {
    fn new(begin: i64, end: i64) -> Self {
        Self {
            begin,
            end,
            syl: SyllableBuilder::new(),
            plain: String::new(),
            current: String::new(),
            stack: Vec::new(),
            bg_depth: 0,
            s_begin: -1,
            s_end: -1,
        }
    }

    fn open_span(&mut self, role: Option<&str>, b: Option<&str>, e: Option<&str>) {
        let is_bg = role == Some("x-bg");
        if is_bg {
            self.bg_depth += 1;
        }
        if let (Some(bs), Some(es)) = (b, e) {
            if !bs.is_empty() && !es.is_empty() {
                self.s_begin = parse_ttml_time(bs);
                self.s_end = parse_ttml_time(es);
                self.current.clear();
                self.stack.push(if is_bg { 3 } else { 2 });
                return;
            }
        }
        self.stack.push(if is_bg { 1 } else { 0 });
    }

    fn text(&mut self, t: &str) {
        if t.is_empty() {
            return;
        }
        if self.s_begin >= 0 {
            self.current.push_str(t);
        } else if t.trim().is_empty() {
            self.syl.space(self.bg_depth > 0);
        } else {
            self.plain.push_str(t);
        }
    }

    fn close_span(&mut self) {
        let Some(kind) = self.stack.pop() else {
            return;
        };
        if kind == 2 || kind == 3 {
            let txt = std::mem::take(&mut self.current);
            self.syl.syllable(self.s_begin, self.s_end, &txt, self.bg_depth > 0);
            self.s_begin = -1;
            if kind == 3 {
                self.bg_depth -= 1;
            }
        } else if kind == 1 {
            self.bg_depth -= 1;
        }
    }

    fn finish(self) -> Option<LyricsLine> {
        self.syl.build(self.begin, self.end, &self.plain)
    }
}

pub fn parse_ttml(raw: &str) -> LyricsDoc {
    let mut doc = LyricsDoc::new(TYPE_SYLLABLE);
    if raw.trim().is_empty() {
        doc.kind_type = TYPE_LINE;
        return doc;
    }

    let bytes = raw.as_bytes();
    let mut i = 0usize;
    let mut word_timed = true;
    let mut head_depth = 0i32;
    let mut cur_line: Option<TtmlLineState> = None;

    while i < bytes.len() {
        if bytes[i] == b'<' {
            // Comment <!-- ... -->
            if raw[i..].starts_with("<!--") {
                if let Some(end) = raw[i + 4..].find("-->") {
                    i += 4 + end + 3;
                    continue;
                } else {
                    break;
                }
            }
            // CDATA <![CDATA[...]]>
            if raw[i..].starts_with("<![CDATA[") {
                if let Some(end) = raw[i + 9..].find("]]>") {
                    if let Some(ref mut l) = cur_line {
                        l.text(&raw[i + 9..i + 9 + end]);
                    }
                    i += 9 + end + 3;
                    continue;
                } else {
                    break;
                }
            }
            // Processing instruction / doctype
            if raw[i..].starts_with("<?") || raw[i..].starts_with("<!") {
                if let Some(end) = raw[i..].find('>') {
                    i += end + 1;
                    continue;
                } else {
                    break;
                }
            }

            // Find end of tag `>` respecting quotes
            let mut j = i + 1;
            let mut in_quote: u8 = 0;
            while j < bytes.len() {
                let b = bytes[j];
                if in_quote != 0 {
                    if b == in_quote {
                        in_quote = 0;
                    }
                } else if b == b'"' || b == b'\'' {
                    in_quote = b;
                } else if b == b'>' {
                    break;
                }
                j += 1;
            }
            if j >= bytes.len() {
                break;
            }

            let tag_inner = raw[i + 1..j].trim();
            i = j + 1;
            if tag_inner.is_empty() {
                continue;
            }

            let is_close = tag_inner.starts_with('/');
            let self_closing = !is_close && tag_inner.ends_with('/');
            let body = if is_close {
                tag_inner[1..].trim()
            } else if self_closing {
                tag_inner[..tag_inner.len() - 1].trim()
            } else {
                tag_inner
            };

            let name_end = body
                .find(|c: char| c.is_ascii_whitespace())
                .unwrap_or(body.len());
            let tag_name = &body[..name_end];
            let attrs = &body[name_end..];

            if is_close {
                if tag_name == "head" {
                    head_depth = (head_depth - 1).max(0);
                } else if tag_name == "span" {
                    if let Some(ref mut l) = cur_line {
                        l.close_span();
                    }
                } else if tag_name == "p" {
                    if let Some(l) = cur_line.take() {
                        if let Some(built) = l.finish() {
                            doc.lines.push(built);
                        }
                    }
                }
            } else {
                if tag_name == "tt" {
                    if let Some(timing) = parse_xml_attr(attrs, "itunes:timing") {
                        word_timed = !timing.eq_ignore_ascii_case("line");
                    }
                } else if tag_name == "head" && !self_closing {
                    head_depth += 1;
                } else if head_depth == 0 && tag_name == "p" && !self_closing {
                    let b = parse_xml_attr(attrs, "begin")
                        .map_or(-1, |v| parse_ttml_time(&v));
                    let e = parse_xml_attr(attrs, "end")
                        .map_or(-1, |v| parse_ttml_time(&v));
                    cur_line = Some(TtmlLineState::new(b, e));
                } else if tag_name == "span" {
                    if let Some(ref mut l) = cur_line {
                        let role = parse_xml_attr(attrs, "ttm:role");
                        let b = parse_xml_attr(attrs, "begin");
                        let e = parse_xml_attr(attrs, "end");
                        l.open_span(role.as_deref(), b.as_deref(), e.as_deref());
                        if self_closing {
                            l.close_span();
                        }
                    }
                }
            }
        } else {
            let start = i;
            while i < bytes.len() && bytes[i] != b'<' {
                i += 1;
            }
            if let Some(ref mut l) = cur_line {
                let text = xml_unescape(&raw[start..i]);
                l.text(&text);
            }
        }
    }

    if doc.lines.is_empty() {
        doc.kind_type = TYPE_LINE;
        return doc;
    }

    let any_words = doc.lines.iter().any(|l| !l.words.is_empty());
    if !word_timed || !any_words {
        for l in &mut doc.lines {
            split_line_into_words(l);
        }
        doc.kind_type = TYPE_LINE;
    }
    insert_interludes(&mut doc, INTERLUDE_GAP_MS);
    doc
}

// ── Musixmatch RichSync JSON Parser (Zero-Dependency) ─────────────────────────

struct JsonCursor<'a> {
    s: &'a str,
    b: &'a [u8],
    i: usize,
}

impl<'a> JsonCursor<'a> {
    fn new(s: &'a str) -> Self {
        Self {
            s,
            b: s.as_bytes(),
            i: 0,
        }
    }

    fn skip_ws(&mut self) {
        while self.i < self.b.len() && matches!(self.b[self.i], b' ' | b'\t' | b'\r' | b'\n') {
            self.i += 1;
        }
    }

    fn peek(&mut self) -> Option<u8> {
        self.skip_ws();
        self.b.get(self.i).copied()
    }

    fn consume(&mut self, expected: u8) -> bool {
        self.skip_ws();
        if self.b.get(self.i) == Some(&expected) {
            self.i += 1;
            true
        } else {
            false
        }
    }

    fn parse_string(&mut self) -> Option<String> {
        if !self.consume(b'"') {
            return None;
        }
        let mut out = String::new();
        while self.i < self.b.len() {
            let ch_b = self.b[self.i];
            if ch_b == b'"' {
                self.i += 1;
                return Some(out);
            }
            if ch_b == b'\\' {
                self.i += 1;
                if self.i >= self.b.len() {
                    return None;
                }
                match self.b[self.i] {
                    b'"' => { out.push('"'); self.i += 1; }
                    b'\\' => { out.push('\\'); self.i += 1; }
                    b'/' => { out.push('/'); self.i += 1; }
                    b'b' => { out.push('\u{0008}'); self.i += 1; }
                    b'f' => { out.push('\u{000C}'); self.i += 1; }
                    b'n' => { out.push('\n'); self.i += 1; }
                    b'r' => { out.push('\r'); self.i += 1; }
                    b't' => { out.push('\t'); self.i += 1; }
                    b'u' => {
                        self.i += 1;
                        if self.i + 4 > self.b.len()
                            || !self.b[self.i..self.i + 4].iter().all(u8::is_ascii_hexdigit)
                        {
                            return None;
                        }
                        let code = u16::from_str_radix(&self.s[self.i..self.i + 4], 16).ok()?;
                        self.i += 4;
                        if (0xD800..=0xDBFF).contains(&code)
                            && self.i + 6 <= self.b.len()
                            && &self.b[self.i..self.i + 2] == b"\\u"
                            && self.b[self.i + 2..self.i + 6].iter().all(u8::is_ascii_hexdigit)
                        {
                            if let Ok(low) = u16::from_str_radix(&self.s[self.i + 2..self.i + 6], 16) {
                                if (0xDC00..=0xDFFF).contains(&low) {
                                    self.i += 6;
                                    let cp = 0x10000
                                        + (((code as u32 - 0xD800) << 10) | (low as u32 - 0xDC00));
                                    if let Some(c) = char::from_u32(cp) {
                                        out.push(c);
                                        continue;
                                    }
                                }
                            }
                        }
                        if let Some(c) = char::from_u32(code as u32) {
                            out.push(c);
                        }
                    }
                    _ => {
                        let c = self.s[self.i..].chars().next()?;
                        out.push(c);
                        self.i += c.len_utf8();
                    }
                }
            } else {
                let c = self.s[self.i..].chars().next()?;
                out.push(c);
                self.i += c.len_utf8();
            }
        }
        None
    }

    fn parse_ms(&mut self) -> Option<i64> {
        self.skip_ws();
        let start = self.i;
        while self.i < self.b.len()
            && matches!(self.b[self.i], b'-' | b'+' | b'0'..=b'9' | b'.' | b'e' | b'E')
        {
            self.i += 1;
        }
        if self.i == start {
            return None;
        }
        parse_decimal_ms(&self.s[start..self.i])
    }

    fn skip_value(&mut self) {
        self.skip_ws();
        match self.peek() {
            Some(b'"') => { let _ = self.parse_string(); }
            Some(b'{') => {
                self.i += 1;
                while let Some(c) = self.peek() {
                    if c == b'}' { self.i += 1; break; }
                    if self.parse_string().is_none() { break; }
                    let _ = self.consume(b':');
                    self.skip_value();
                    let _ = self.consume(b',');
                }
            }
            Some(b'[') => {
                self.i += 1;
                while let Some(c) = self.peek() {
                    if c == b']' { self.i += 1; break; }
                    self.skip_value();
                    let _ = self.consume(b',');
                }
            }
            _ => {
                while self.i < self.b.len()
                    && !matches!(self.b[self.i], b',' | b'}' | b']' | b' ' | b'\t' | b'\r' | b'\n')
                {
                    self.i += 1;
                }
            }
        }
    }
}

/// Parses Musixmatch RichSync JSON array:
/// `[{"ts":12.34,"te":15.67,"l":[{"c":"Hel","o":0},{"c":"lo","o":0.3},{"c":" ","o":0.5},{"c":"world","o":0.6}],"x":"Hello world"}]`
pub fn parse_richsync(raw: &str) -> LyricsDoc {
    let mut doc = LyricsDoc::new(TYPE_SYLLABLE);
    let mut cur = JsonCursor::new(raw);
    if !cur.consume(b'[') {
        doc.kind_type = TYPE_LINE;
        return doc;
    }

    while let Some(ch) = cur.peek() {
        if ch == b']' {
            break;
        }
        if !cur.consume(b'{') {
            break;
        }
        let mut ts_ms = -1i64;
        let mut te_ms = -1i64;
        let mut fallback_text = String::new();
        let mut raw_tokens: Vec<(String, i64)> = Vec::new();

        while let Some(kch) = cur.peek() {
            if kch == b'}' {
                cur.i += 1;
                break;
            }
            let Some(key) = cur.parse_string() else {
                break;
            };
            if !cur.consume(b':') {
                break;
            }
            match key.as_str() {
                "ts" => {
                    if let Some(v) = cur.parse_ms() {
                        ts_ms = v;
                    }
                }
                "te" => {
                    if let Some(v) = cur.parse_ms() {
                        te_ms = v;
                    }
                }
                "x" => {
                    if let Some(s) = cur.parse_string() {
                        fallback_text = s;
                    }
                }
                "l" => {
                    if cur.consume(b'[') {
                        while let Some(tch) = cur.peek() {
                            if tch == b']' {
                                cur.i += 1;
                                break;
                            }
                            if !cur.consume(b'{') {
                                break;
                            }
                            let mut c_str = String::new();
                            let mut o_ms = 0i64;
                            while let Some(fch) = cur.peek() {
                                if fch == b'}' {
                                    cur.i += 1;
                                    break;
                                }
                                let Some(fkey) = cur.parse_string() else {
                                    break;
                                };
                                let _ = cur.consume(b':');
                                match fkey.as_str() {
                                    "c" => {
                                        if let Some(s) = cur.parse_string() {
                                            c_str = s;
                                        }
                                    }
                                    "o" => {
                                        if let Some(v) = cur.parse_ms() {
                                            o_ms = v;
                                        }
                                    }
                                    _ => cur.skip_value(),
                                }
                                let _ = cur.consume(b',');
                            }
                            raw_tokens.push((c_str, o_ms));
                            let _ = cur.consume(b',');
                        }
                    } else {
                        cur.skip_value();
                    }
                }
                _ => cur.skip_value(),
            }
            let _ = cur.consume(b',');
        }
        let _ = cur.consume(b',');

        if ts_ms < 0 {
            continue;
        }
        let line_start = ts_ms;
        let line_end = if te_ms >= ts_ms {
            te_ms
        } else {
            line_start + 3000
        };

        let mut syl = SyllableBuilder::new();
        for idx in 0..raw_tokens.len() {
            let (ref txt, off_ms) = raw_tokens[idx];
            if txt.trim().is_empty() {
                if !txt.is_empty() {
                    syl.space(false);
                }
                continue;
            }
            let w_start = line_start + off_ms;
            let w_end = if idx + 1 < raw_tokens.len() {
                let next_ms = line_start + raw_tokens[idx + 1].1;
                if next_ms > w_start { next_ms } else { (w_start + 150).min(line_end.max(w_start)) }
            } else {
                line_end.max(w_start + 150)
            };
            syl.syllable(w_start, w_end, txt, false);
        }

        if let Some(mut ll) = syl.build(line_start, line_end, &fallback_text) {
            if ll.words.is_empty() {
                split_line_into_words(&mut ll);
            }
            doc.lines.push(ll);
        }
    }

    if doc.lines.is_empty() {
        doc.kind_type = TYPE_LINE;
        return doc;
    }
    doc.lines.sort_by_key(|l| l.start_ms);
    let any_words = doc.lines.iter().any(|l| !l.words.is_empty());
    if !any_words {
        doc.kind_type = TYPE_LINE;
    }
    insert_interludes(&mut doc, INTERLUDE_GAP_MS);
    doc
}

// ── Enhanced LRC Parser ───────────────────────────────────────────────────────

pub fn parse_enhanced_lrc(raw: &str) -> LyricsDoc {
    let mut doc = LyricsDoc::new(TYPE_SYLLABLE);
    let offset_ms = parse_lrc_offset(raw);

    for raw_line in raw.lines() {
        let trimmed = raw_line.trim_start();
        let Some((raw_start, body)) = parse_lrc_tag(trimmed) else {
            continue;
        };
        let line_start = (raw_start - offset_ms).max(0);
        let mut syl = SyllableBuilder::new();
        let bytes = body.as_bytes();
        let mut i = 0usize;
        let mut from = 0usize;
        let mut cur_t: i64 = -1;
        let mut plain = String::new();

        while i < bytes.len() {
            if bytes[i] == b'<' {
                if let Some((raw_next, after)) = parse_lrc_word_tag(&body[i..]) {
                    let next = (raw_next - offset_ms).max(0);
                    let seg = &body[from..i];
                    if cur_t >= 0 {
                        syl.syllable(cur_t, next, seg, false);
                    } else {
                        plain.push_str(seg);
                    }
                    cur_t = next;
                    let consumed = body.len() - after.len();
                    from = consumed;
                    i = consumed;
                    continue;
                }
            }
            i += 1;
        }
        let tail = &body[from..];
        if cur_t >= 0 && !tail.trim().is_empty() {
            syl.syllable(cur_t, -1, tail, false);
        }
        let mut fallback = plain;
        fallback.push_str(tail);
        let collapsed: String = fallback.split_whitespace().collect::<Vec<_>>().join(" ");
        if let Some(ll) = syl.build(line_start, -1, &collapsed) {
            doc.lines.push(ll);
        }
    }

    if doc.lines.is_empty() {
        doc.kind_type = TYPE_LINE;
        return doc;
    }

    doc.lines.sort_by_key(|l| l.start_ms);
    let mut any_words = false;
    let n = doc.lines.len();
    for i in 0..n {
        let next_start = if i + 1 < n {
            doc.lines[i + 1].start_ms
        } else {
            doc.lines[i].start_ms + 5000
        };
        let l = &mut doc.lines[i];
        if !l.words.is_empty() {
            any_words = true;
            if let Some(last) = l.words.last_mut() {
                if last.end_ms <= last.start_ms {
                    last.end_ms = (last.start_ms + 300).max(next_start.min(last.start_ms + 3000));
                }
                l.end_ms = l.end_ms.max(last.end_ms);
            }
        } else {
            l.end_ms = next_start;
            split_line_into_words(l);
        }
    }

    if !any_words {
        doc.kind_type = TYPE_LINE;
    }
    insert_interludes(&mut doc, INTERLUDE_GAP_MS);
    doc
}

// ── Standard LRC Parser ───────────────────────────────────────────────────────

pub fn parse_lrc(raw: &str) -> LyricsDoc {
    let mut doc = LyricsDoc::new(TYPE_LINE);
    let offset_ms = parse_lrc_offset(raw);

    for raw_line in raw.lines() {
        let line = raw_line.trim();
        let mut rest = line;
        let mut starts = Vec::new();
        while let Some((t, after)) = parse_lrc_tag(rest) {
            starts.push((t - offset_ms).max(0));
            rest = after;
        }
        let text = rest.trim();
        if starts.is_empty() || text.is_empty() {
            continue;
        }
        for s in starts {
            doc.lines.push(LyricsLine {
                start_ms: s,
                end_ms: s + 5000,
                text: text.to_string(),
                words: Vec::new(),
                is_interlude: false,
                background: Vec::new(),
            });
        }
    }

    doc.lines.sort_by_key(|l| l.start_ms);
    let n = doc.lines.len();
    for i in 0..n.saturating_sub(1) {
        let next_start = doc.lines[i + 1].start_ms;
        doc.lines[i].end_ms = next_start;
    }
    for l in &mut doc.lines {
        split_line_into_words(l);
    }
    insert_interludes(&mut doc, INTERLUDE_GAP_MS);
    doc
}

// ── Plain Text Parser ─────────────────────────────────────────────────────────

pub fn parse_plain(raw: &str) -> LyricsDoc {
    let mut doc = LyricsDoc::new(TYPE_STATIC);
    let mut t = 0i64;
    for row in raw.lines() {
        let text = row.trim();
        if text.is_empty() {
            continue;
        }
        doc.lines.push(LyricsLine {
            start_ms: t,
            end_ms: t + 5000,
            text: text.to_string(),
            words: Vec::new(),
            is_interlude: false,
            background: Vec::new(),
        });
        t += 5000;
    }
    doc
}

// ── Native Credit / Header / Ad Line Filter (mirrors + improves LyricsCleanup) ──

const CREDIT_PREFIXES: &[&str] = &[
    "作词", "作詞", "作曲", "编曲", "編曲", "制作人", "製作人", "制作", "監製", "监制",
    "混音", "母带", "母帶", "录音", "錄音", "和声", "和聲", "和音", "吉他", "贝斯", "貝斯",
    "鼓", "原唱", "翻唱", "翻译", "翻譯", "演唱", "歌手", "词曲", "詞曲", "弦乐", "弦樂",
    "出品", "发行", "發行", "统筹", "統籌", "op", "sp", "词", "詞", "曲",
    "lyricist", "lyrics by", "written by", "composer", "composed by", "producer", "produced by",
    "arranger", "arranged by", "mixing", "mixed by", "mastering", "recording", "vocal producer",
    "vocal produced", "vocal directed", "remixed by", "original",
    "pencipta", "lirik oleh", "aransemen", "produser",
];

const AD_MARKERS: &[&str] = &[
    "翻唱", "未音", "酷狗", "QQ音乐", "网易云", "纯音乐，请欣赏", "純音樂，請欣賞",
    "未经著作权人许可", "未經著作權人許可",
];

fn strip_from_first_bracket(s: &str) -> &str {
    for (idx, c) in s.char_indices() {
        if matches!(c, '(' | '（' | '[' | '【' | '《' | '「' | '『') {
            return s[..idx].trim();
        }
    }
    s.trim()
}

fn is_header_line(line: &str, title: &str) -> bool {
    if title.trim().is_empty() || !line.contains(" - ") {
        return false;
    }
    let bare = strip_from_first_bracket(title);
    for part in line.split(" - ") {
        let pt = part.trim();
        let pb = strip_from_first_bracket(pt);
        if title_similarity(title, pt) >= 0.9
            || (!pb.is_empty() && !bare.is_empty() && title_similarity(bare, pb) >= 0.9)
        {
            return true;
        }
    }
    false
}

fn matches_credit(line: &str) -> bool {
    let trimmed = line.trim_start();
    let lower = trimmed.to_ascii_lowercase();
    for &prefix in CREDIT_PREFIXES {
        if let Some(rest) = lower.strip_prefix(prefix) {
            let after = rest.trim_start();
            if after.starts_with(':') || after.starts_with('：') {
                return true;
            }
        }
    }
    false
}

fn matches_leading_credit(line: &str) -> bool {
    if line.contains('：') {
        return true;
    }
    let trimmed = line.trim_end();
    if trimmed.ends_with(':') || trimmed.ends_with('：') {
        return true;
    }
    let bytes = line.as_bytes();
    for i in 0..bytes.len().saturating_sub(2) {
        if (bytes[i] == b'b' || bytes[i] == b'B')
            && (bytes[i + 1] == b'y' || bytes[i + 1] == b'Y')
        {
            let before_ok = i == 0 || !bytes[i - 1].is_ascii_alphanumeric();
            if !before_ok {
                continue;
            }
            let mut j = i + 2;
            while j < bytes.len() && bytes[j].is_ascii_whitespace() {
                j += 1;
            }
            if j < bytes.len() && bytes[j] == b':' {
                return true;
            }
        }
    }
    false
}

/// Fast zero-regex replacement for `LyricsCleanup` line predicate.
pub fn is_junk_line(line: &str, title: &str, seen: i32, index: i32) -> bool {
    let t = line.trim();
    if t.is_empty() {
        return true;
    }
    if seen < 3 && is_header_line(t, title) {
        return true;
    }
    if seen == 0 && index < 25 && matches_leading_credit(t) {
        return true;
    }
    if matches_credit(t) {
        return true;
    }
    for &ad in AD_MARKERS {
        if t.contains(ad) {
            return true;
        }
    }
    false
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_ttml_with_bg_and_syllables() {
        let ttml = concat!(
            "<tt itunes:timing=\"Word\"><head><metadata><span begin=\"1\" end=\"2\">ignored</span></metadata></head>",
            "<body><div>",
            "<p begin=\"30.189\" end=\"32.529\"><span begin=\"30.189\" end=\"30.396\">I've</span> ",
            "<span begin=\"31.498\" end=\"31.839\">long</span> <span begin=\"31.839\" end=\"31.996\">e</span><span begin=\"31.996\" end=\"32.529\">nough</span></p>",
            "<p begin=\"2:21.228\" end=\"2:23.809\"><span begin=\"2:21.228\" end=\"2:21.445\">you</span> <span begin=\"2:21.445\" end=\"2:22.261\">know</span> ",
            "<span ttm:role=\"x-bg\"><span begin=\"2:21.720\" end=\"2:22.154\">(Back</span> <span begin=\"2:22.889\" end=\"2:23.809\">know)</span></span></p>",
            "</div></body></tt>"
        );
        let doc = parse_ttml(ttml);
        assert_eq!(doc.kind_type, TYPE_SYLLABLE);
        let sung: Vec<&LyricsLine> = doc.lines.iter().filter(|l| !l.is_interlude).collect();
        assert_eq!(sung.len(), 2);
        assert_eq!(sung[0].text, "I've long enough");
        assert_eq!(sung[0].words.len(), 4);
        assert!(sung[0].words[2].is_part_of_word);
        assert!(!sung[0].words[1].is_part_of_word);
        assert_eq!(sung[1].background.len(), 1);
        assert_eq!(sung[1].background[0].text, "(Back know)");
        assert_eq!(sung[1].background[0].words[0].start_ms, 141720);
    }

    #[test]
    fn parses_qrc_envelope_and_krc_and_yrc() {
        let qrc = "<QrcInfos><Lyric_1 LyricContent=\"[292333,1910]Let (292333,136)it (292469,97)&quot;go&quot;(292566,202)\n[300000,1000]This(300000,500) (300500,10)Is(300510,490)\"/></QrcInfos>";
        let qdoc = parse_qrc(qrc);
        let sung: Vec<&LyricsLine> = qdoc.lines.iter().filter(|l| !l.is_interlude).collect();
        assert_eq!(sung[0].text, "Let it \"go\"");
        assert_eq!(sung[0].words.len(), 3);
        assert_eq!(sung[1].text, "This Is");
        assert_eq!(sung[1].words.len(), 2);

        let kdoc = parse_krc("[ti:Song]\n[5000,1000]<0,300,0>Hi <300,700,0>there");
        assert_eq!(kdoc.lines[0].text, "Hi there");
        assert_eq!(kdoc.lines[0].words[1].start_ms, 5300);

        let ydoc = parse_yrc("{\"t\":0,\"c\":[]}\n[1000,900](1000,400,0)Hel(1400,500,0)lo");
        assert_eq!(ydoc.lines[0].text, "Hello");
        assert!(ydoc.lines[0].words[0].is_part_of_word);
    }

    #[test]
    fn parses_richsync_json_and_lrc_with_offset() {
        let rs = r#"[{"ts":10.5,"te":12.8,"l":[{"c":"Hel","o":0},{"c":"lo","o":0.3},{"c":" ","o":0.6},{"c":"world","o":0.7}],"x":"Hello world"}]"#;
        assert_eq!(detect_format(rs), FMT_RICHSYNC);
        let doc = parse_richsync(rs);
        assert_eq!(doc.kind_type, TYPE_SYLLABLE);
        assert_eq!(doc.lines[0].text, "Hello world");
        assert_eq!(doc.lines[0].words.len(), 3);
        assert!(doc.lines[0].words[0].is_part_of_word);
        assert_eq!(doc.lines[0].words[1].start_ms, 10800);
        assert_eq!(doc.lines[0].words[2].start_ms, 11200);

        let lrc = "[offset:500]\n[00:10.50]First line\n[00:15.00]Second line";
        let ldoc = parse_lrc(lrc);
        let sung: Vec<&LyricsLine> = ldoc.lines.iter().filter(|l| !l.is_interlude).collect();
        assert_eq!(sung[0].start_ms, 10000);
        assert_eq!(sung[1].start_ms, 14500);
    }

    #[test]
    fn junk_line_filter_matches_cleanup_rules() {
        assert!(is_junk_line("晴天 - 周杰伦", "晴天", 0, 0));
        assert!(is_junk_line("词：周杰伦", "晴天", 0, 1));
        assert!(is_junk_line("Wriiten by：Someone", "Africa", 0, 0));
        assert!(!is_junk_line("Mama said: run", "Song", 1, 1));
    }
}
