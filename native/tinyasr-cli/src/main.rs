//! Transcribes a raw 16 kHz mono PCM16 file with TinyASR and prints one JSON object per line:
//! {"type":"words","position":s,"words":[{"text","start","end","p"}]} per decoded piece (times in seconds),
//! then {"type":"done"}. `p` (0..1) is the probability of the word's least sure token. Without the last line
//! the output is incomplete.
//!
//! Exit codes: 2 for a wrong call or an unreadable file, 3 when nobody reads the output any more.

use std::io::{Read, Write};
use std::process::exit;

/// Ten seconds of audio at a time: the decoder keeps only a short window, so long notes use constant memory.
const CHUNK_BYTES: u64 = 10 * 16_000 * 2;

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

fn print_words(words: &[tinyasr::Word], position: f32) {
    let mut line = format!("{{\"type\":\"words\",\"position\":{position:.2},\"words\":[");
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

fn main() {
    let a = args();
    let mut pcm = std::fs::File::open(&a.pcm).unwrap_or_else(|e| fail(&format!("cannot open the audio: {e}")));
    let mut models = tinyasr::Models::load_file(&a.model, &a.vad).unwrap_or_else(|e| fail(e));
    models.set_threads(a.threads);
    let mut t = tinyasr::Transcription::new(&models, &a.lang, tinyasr::DEFAULT_BEAM).unwrap_or_else(|e| fail(&e));
    let mut bytes = Vec::new();
    let mut reported = 0.0;
    loop {
        bytes.clear();
        (&mut pcm).take(CHUNK_BYTES).read_to_end(&mut bytes).unwrap_or_else(|e| fail(&format!("cannot read the audio: {e}")));
        if bytes.is_empty() {
            t.finish();
        } else {
            let samples: Vec<f32> = bytes.chunks_exact(2).map(|s| i16::from_le_bytes([s[0], s[1]]) as f32 / 32768.0).collect();
            t.push(&samples);
        }
        while let Some(words) = t.next() {
            reported = t.position();
            print_words(&words, reported);
        }
        // Silence has no words, but it is progress too.
        if t.position() > reported {
            reported = t.position();
            print_words(&[], reported);
        }
        if bytes.is_empty() {
            break;
        }
    }
    print_line("{\"type\":\"done\"}");
}
