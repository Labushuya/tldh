//! Transcribes a raw 16 kHz mono PCM16 file with TinyASR and prints one JSON object per line:
//! {"type":"ready"} once the models are loaded,
//! {"type":"words","position":s,"words":[{"text","start","end","p"}]} per decoded piece (times in seconds),
//! {"type":"found","words":[...]} per place where a second try found words the first one had left out,
//! {"type":"speech","sections":[[start,end],...]} with what Silero VAD takes for speech,
//! then {"type":"done"}. `p` (0..1) is the probability of the word's least sure token. Without the last line
//! the output is incomplete.
//!
//! Why a second try: for some pieces of up to 20 s the model writes nothing at all although somebody speaks.
//! It depends on where the piece begins. The same audio, cut where the words stop, is often recognized.
//!
//! Exit codes: 2 for a wrong call or an unreadable file, 3 when nobody reads the output any more.

use std::io::{Read, Seek, SeekFrom, Write};
use std::process::exit;

/// Ten seconds of audio at a time: the decoder keeps only a short window, so long notes use constant memory.
const CHUNK_BYTES: u64 = 10 * 16_000 * 2;
/// What the VAD hears at a time, and its duration in seconds.
const VAD_CHUNK: usize = 512;
const VAD_STEP: f32 = VAD_CHUNK as f32 / 16_000.0;
/// Speech begins above the first and ends at or below the second probability, as in TinyASR.
const VAD_ON: f32 = 0.5;
const VAD_OFF: f32 = 0.35;
/// A place between two words gets a second try if it holds this many seconds of speech.
const RETRY_SPEECH: f32 = 0.9;
/// Fewer words are not taken over: mostly they are the neighbours' sounds, heard a second time.
const RETRY_WORDS: usize = 4;
/// Distance of words found to the words of the first run next to them (s).
const RETRY_EDGE: f32 = 0.08;

struct Args {
    model: String,
    vad: String,
    pcm: String,
    lang: String,
    threads: usize,
}

fn fail(message: &str) -> ! {
    eprintln!("tinyasr-cli: {message}");
    exit(2)
}

fn args() -> Args {
    let mut a = Args { model: String::new(), vad: String::new(), pcm: String::new(), lang: "de".into(), threads: 4 };
    let mut it = std::env::args().skip(1);
    while let Some(key) = it.next() {
        let value = it.next().unwrap_or_else(|| fail(&format!("{key} needs a value")));
        match key.as_str() {
            "--model" => a.model = value,
            "--vad" => a.vad = value,
            "--pcm" => a.pcm = value,
            "--lang" => a.lang = value,
            "--threads" => {
                a.threads = value.parse().ok().filter(|n| (1..=16).contains(n)).unwrap_or_else(|| fail("--threads must be 1 to 16"))
            }
            _ => fail(&format!("unknown option {key}")),
        }
    }
    if a.model.is_empty() || a.vad.is_empty() || a.pcm.is_empty() {
        fail("usage: --model x.tzf --vad silero_vad.onnx --pcm x.pcm [--lang de] [--threads 4]");
    }
    a
}

fn json_string(s: &str, out: &mut String) {
    out.push('"');
    for c in s.chars() {
        match c {
            '"' => out.push_str("\\\""),
            '\\' => out.push_str("\\\\"),
            c if (c as u32) < 0x20 => out.push_str(&format!("\\u{:04x}", c as u32)),
            c => out.push(c),
        }
    }
    out.push('"');
}

/// Written and flushed line by line, so the app can show progress. A closed pipe means the app is gone.
fn print_line(line: &str) {
    let mut out = std::io::stdout().lock();
    if writeln!(out, "{line}").and_then(|_| out.flush()).is_err() {
        exit(3);
    }
}

fn print_words(head: &str, words: &[tinyasr::Word]) {
    let mut line = format!("{{{head},\"words\":[");
    for (i, w) in words.iter().enumerate() {
        if i > 0 {
            line.push(',');
        }
        line.push_str("{\"text\":");
        json_string(&w.text, &mut line);
        line.push_str(&format!(",\"start\":{:.2},\"end\":{:.2},\"p\":{:.4}}}", w.start, w.end, w.p));
    }
    line.push_str("]}");
    print_line(&line);
}

fn print_piece(words: &[tinyasr::Word], position: f32) {
    print_words(&format!("\"type\":\"words\",\"position\":{position:.2}"), words);
}

/// Silero VAD over the whole recording. TinyASR runs its own and does not hand out what it heard.
struct Speech {
    vad: tinyasr::Vad,
    state: tinyasr::VadState,
    rest: Vec<f32>,
    /// One per [`VAD_STEP`].
    flags: Vec<bool>,
}

impl Speech {
    fn load(path: &str) -> Speech {
        let bytes = std::fs::read(path).unwrap_or_else(|e| fail(&format!("cannot open the VAD model: {e}")));
        let vad = tinyasr::Vad::from_onnx(&bytes).unwrap_or_else(|e| fail(e));
        Speech { vad, state: tinyasr::VadState::new(), rest: Vec::new(), flags: Vec::new() }
    }

    fn push(&mut self, samples: &[f32]) {
        self.rest.extend_from_slice(samples);
        let whole = self.rest.len() / VAD_CHUNK * VAD_CHUNK;
        for chunk in self.rest[..whole].chunks_exact(VAD_CHUNK) {
            let p = self.vad.chunk(&mut self.state, chunk);
            self.flags.push(p > VAD_ON || (p > VAD_OFF && self.flags.last() == Some(&true)));
        }
        self.rest.drain(..whole);
    }

    fn print(&self) {
        let mut sections: Vec<String> = Vec::new();
        let mut i = 0;
        for run in self.flags.chunk_by(|a, b| a == b) {
            if run[0] {
                sections.push(format!("[{:.2},{:.2}]", i as f32 * VAD_STEP, (i + run.len()) as f32 * VAD_STEP));
            }
            i += run.len();
        }
        print_line(&format!("{{\"type\":\"speech\",\"sections\":[{}]}}", sections.join(",")));
    }
}

/// A place without words, in seconds. At the start and at the end of the recording there is no word next to it.
#[derive(Clone, Copy, Debug, PartialEq)]
struct Place {
    from: f32,
    to: f32,
    word_before: bool,
    word_after: bool,
}

/// The places before, between and after `words` (start, end; in order) with enough speech for a second try.
fn places_without_words(words: &[(f32, f32)], flags: &[bool]) -> Vec<Place> {
    let end = flags.len() as f32 * VAD_STEP;
    let mut from = 0.0_f32;
    let mut places = Vec::new();
    for (i, &(start, stop)) in words.iter().chain([&(end, end)]).enumerate() {
        let heard = (from / VAD_STEP) as usize..((start / VAD_STEP) as usize).min(flags.len());
        let speech = flags.get(heard).map_or(0, |f| f.iter().filter(|f| **f).count());
        if speech as f32 * VAD_STEP >= RETRY_SPEECH {
            places.push(Place { from, to: start, word_before: i > 0, word_after: i < words.len() });
        }
        from = from.max(stop);
    }
    places
}

fn read_samples(pcm: &mut impl Read, bytes: &mut Vec<u8>, limit: u64) -> Vec<f32> {
    bytes.clear();
    pcm.take(limit).read_to_end(bytes).unwrap_or_else(|e| fail(&format!("cannot read the audio: {e}")));
    bytes.chunks_exact(2).map(|s| i16::from_le_bytes([s[0], s[1]]) as f32 / 32768.0).collect()
}

/// What is taken over of `words`, heard in the second try of `place`: nothing that touches a word of the first run,
/// that would be its sound heard once more. Where no word is next to the place, every word counts.
fn worth_keeping(mut words: Vec<tinyasr::Word>, place: Place) -> Vec<tinyasr::Word> {
    words.retain(|w| {
        (!place.word_before || w.start >= place.from + RETRY_EDGE) && (!place.word_after || w.end <= place.to - RETRY_EDGE)
    });
    if words.len() < RETRY_WORDS {
        words.clear();
    }
    words
}

/// Recognizes one place on its own, greedily: that leaves out less than beam search. Empty if it brings nothing.
fn second_try(models: &tinyasr::Models, lang: &str, pcm: &mut std::fs::File, place: Place) -> Vec<tinyasr::Word> {
    let Place { from, to, .. } = place;
    let sample = |s: f32| (s as f64 * 16_000.0) as u64;
    let mut left = (sample(to) - sample(from)) * 2;
    pcm.seek(SeekFrom::Start(sample(from) * 2)).unwrap_or_else(|e| fail(&format!("cannot read the audio: {e}")));
    let mut t = tinyasr::Transcription::new(models, lang, 1).unwrap_or_else(|e| fail(&e));
    let mut words = Vec::new();
    let mut bytes = Vec::new();
    loop {
        let samples = read_samples(pcm, &mut bytes, left.min(CHUNK_BYTES));
        left -= bytes.len() as u64;
        if samples.is_empty() { t.finish() } else { t.push(&samples) }
        words.extend(t.by_ref().flatten());
        if samples.is_empty() {
            break;
        }
    }
    for w in &mut words {
        w.start += from;
        w.end += from;
    }
    worth_keeping(words, place)
}

fn main() {
    let a = args();
    let mut pcm = std::fs::File::open(&a.pcm).unwrap_or_else(|e| fail(&format!("cannot open the audio: {e}")));
    let mut models = tinyasr::Models::load_file(&a.model, &a.vad).unwrap_or_else(|e| fail(e));
    models.set_threads(a.threads);
    let mut t = tinyasr::Transcription::new(&models, &a.lang, tinyasr::DEFAULT_BEAM).unwrap_or_else(|e| fail(&e));
    let mut speech = Speech::load(&a.vad);
    print_line("{\"type\":\"ready\"}");
    let mut times = Vec::new();
    let mut bytes = Vec::new();
    let mut reported = 0.0;
    loop {
        let samples = read_samples(&mut pcm, &mut bytes, CHUNK_BYTES);
        if samples.is_empty() {
            t.finish();
        } else {
            speech.push(&samples);
            t.push(&samples);
        }
        while let Some(words) = t.next() {
            reported = t.position();
            times.extend(words.iter().map(|w| (w.start, w.end)));
            print_piece(&words, reported);
        }
        // Silence has no words, but it is progress too.
        if t.position() > reported {
            reported = t.position();
            print_piece(&[], reported);
        }
        if samples.is_empty() {
            break;
        }
    }
    for place in places_without_words(&times, &speech.flags) {
        let words = second_try(&models, &a.lang, &mut pcm, place);
        if !words.is_empty() {
            print_words("\"type\":\"found\"", &words);
        }
    }
    speech.print();
    print_line("{\"type\":\"done\"}");
}

#[cfg(test)]
mod tests {
    use super::*;

    /// `speech`: seconds [start, end) with speech in a recording of `length` seconds.
    fn flags(length: f32, speech: &[(f32, f32)]) -> Vec<bool> {
        (0..(length / VAD_STEP) as usize).map(|i| speech.iter().any(|s| (s.0..s.1).contains(&(i as f32 * VAD_STEP)))).collect()
    }

    #[test]
    fn places_with_speech_but_without_words_at_the_start_in_the_middle_and_at_the_end() {
        let heard = flags(30.0, &[(0.0, 30.0)]);
        let places = places_without_words(&[(5.0, 6.0), (6.2, 7.0), (12.0, 13.0), (13.1, 20.0)], &heard);
        assert_eq!(places.len(), 3);
        assert_eq!(places[0], Place { from: 0.0, to: 5.0, word_before: false, word_after: true });
        assert_eq!(places[1], Place { from: 7.0, to: 12.0, word_before: true, word_after: true });
        assert_eq!((places[2].from, places[2].word_before, places[2].word_after), (20.0, true, false));
    }

    /// Words of 0.3 s, one after the other.
    fn heard(from: f32, count: usize) -> Vec<tinyasr::Word> {
        (0..count)
            .map(|i| from + i as f32 * 0.3)
            .map(|start| tinyasr::Word { text: "ja".into(), start, end: start + 0.3, join: false, p: 0.9 })
            .collect()
    }

    fn starts(words: &[tinyasr::Word]) -> Vec<f32> {
        words.iter().map(|w| w.start).collect()
    }

    #[test]
    fn words_found_between_others_keep_their_distance_to_them() {
        let place = Place { from: 10.0, to: 12.0, word_before: true, word_after: true };
        let inside = heard(10.1, 6);
        assert_eq!(starts(&worth_keeping(inside.clone(), place)), starts(&inside));
        // The first one begins with the sound of the word before, the last one ends with that of the word after.
        assert_eq!(starts(&worth_keeping(heard(10.02, 6), place)), starts(&heard(10.02, 6)[1..]));
        assert_eq!(starts(&worth_keeping(heard(10.18, 6), place)), starts(&heard(10.18, 6)[..5]));
    }

    #[test]
    fn a_word_at_the_very_start_or_end_of_the_recording_is_kept() {
        let start = Place { from: 0.0, to: 3.0, word_before: false, word_after: true };
        assert_eq!(starts(&worth_keeping(heard(0.0, 4), start)), starts(&heard(0.0, 4)));
        let end = Place { from: 20.0, to: 21.5, word_before: true, word_after: false };
        assert_eq!(starts(&worth_keeping(heard(20.3, 4), end)), starts(&heard(20.3, 4)));
        // Only the side without a neighbour is open.
        assert_eq!(starts(&worth_keeping(heard(20.0, 5), end)), starts(&heard(20.0, 5)[1..]));
    }

    #[test]
    fn a_few_words_are_rather_the_sounds_of_the_neighbours() {
        let place = Place { from: 0.0, to: 9.0, word_before: false, word_after: true };
        assert_eq!(worth_keeping(heard(1.0, 4), place).len(), 4);
        assert!(worth_keeping(heard(1.0, 3), place).is_empty());
        // Too few are left once the one that touches the next word is gone.
        assert!(worth_keeping(heard(7.95, 4), place).is_empty());
    }

    #[test]
    fn silence_and_complete_text_need_no_second_try() {
        assert!(places_without_words(&[(1.0, 2.0), (12.0, 13.0)], &flags(13.0, &[(0.9, 2.5), (11.9, 13.0)])).is_empty());
        assert!(places_without_words(&[], &flags(20.0, &[])).is_empty());
        assert!(places_without_words(&[], &[]).is_empty());
    }

    #[test]
    fn without_any_word_the_whole_recording_is_tried_again() {
        assert_eq!(places_without_words(&[], &flags(8.0, &[(2.0, 4.0)])).len(), 1);
    }
}
