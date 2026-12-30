//! Transcribes one 16 kHz mono PCM16 WAV with tinyasr and prints one JSON object per line:
//! {"type":"words","position":s,"words":[{"text","start","end","p"[,"join"]}]} per decoded piece, then
//! {"type":"done","load_ms","decode_ms","audio_ms","threads"}. `p` is the probability of the word's least sure token.

use std::io::Write;
use std::process::exit;
use std::time::Instant;

struct Args {
    model: String,
    vad: String,
    audio: String,
    lang: String,
    threads: usize,
    beam: usize,
}

fn fail(message: &str) -> ! {
    eprintln!("tinyasr-cli: {message}");
    exit(2)
}

fn args() -> Args {
    let mut a = Args { model: String::new(), vad: String::new(), audio: String::new(), lang: "de".into(), threads: 4, beam: tinyasr::DEFAULT_BEAM };
    let mut it = std::env::args().skip(1);
    while let Some(key) = it.next() {
        let value = it.next().unwrap_or_else(|| fail(&format!("{key} needs a value")));
        let number = || value.parse::<usize>().ok().filter(|n| (1..=16).contains(n)).unwrap_or_else(|| fail(&format!("{key} must be 1 to 16")));
        match key.as_str() {
            "--model" => a.model = value,
            "--vad" => a.vad = value,
            "--audio" => a.audio = value,
            "--lang" => a.lang = value,
            "--threads" => a.threads = number(),
            "--beam" => a.beam = number(),
            _ => fail(&format!("unknown option {key}")),
        }
    }
    if a.model.is_empty() || a.vad.is_empty() || a.audio.is_empty() {
        fail("usage: --model x.tzf --vad silero_vad.onnx --audio x.wav [--lang de] [--threads 4] [--beam 4]");
    }
    a
}

/// The samples of a 16 kHz mono PCM16 WAV as -1..1.
fn read_wav(path: &str) -> Result<Vec<f32>, String> {
    let b = std::fs::read(path).map_err(|e| format!("cannot read {path}: {e}"))?;
    let u16_at = |i: usize| u16::from_le_bytes([b[i], b[i + 1]]);
    let u32_at = |i: usize| u32::from_le_bytes([b[i], b[i + 1], b[i + 2], b[i + 3]]);
    if b.len() < 12 || &b[0..4] != b"RIFF" || &b[8..12] != b"WAVE" {
        return Err("not a WAV file".into());
    }
    let (mut i, mut format_ok) = (12, false);
    while i + 8 <= b.len() {
        let (id, size) = (&b[i..i + 4], u32_at(i + 4) as usize);
        let body = i + 8;
        if id == b"fmt " && body + 16 <= b.len() {
            format_ok = u16_at(body) == 1 && u16_at(body + 2) == 1 && u32_at(body + 4) == 16_000 && u16_at(body + 14) == 16;
        } else if id == b"data" {
            if !format_ok {
                return Err("expected 16 kHz mono PCM16".into());
            }
            let end = body.saturating_add(size).min(b.len());
            return Ok(b[body..end].chunks_exact(2).map(|s| i16::from_le_bytes([s[0], s[1]]) as f32 / 32768.0).collect());
        }
        i = body.saturating_add(size).saturating_add(size & 1);
    }
    Err("no audio data".into())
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

fn print_words(words: &[tinyasr::Word], position: f32) {
    let mut line = format!("{{\"type\":\"words\",\"position\":{position:.2},\"words\":[");
    for (i, w) in words.iter().enumerate() {
        if i > 0 {
            line.push(',');
        }
        line.push_str("{\"text\":");
        json_string(&w.text, &mut line);
        line.push_str(&format!(",\"start\":{:.2},\"end\":{:.2},\"p\":{:.4}", w.start, w.end, w.p));
        line.push_str(if w.join { ",\"join\":true}" } else { "}" });
    }
    line.push_str("]}\n");
    // Flushed per piece, so the app can show progress. A closed pipe means the app is gone.
    let mut out = std::io::stdout().lock();
    if out.write_all(line.as_bytes()).and_then(|_| out.flush()).is_err() {
        exit(3);
    }
}

fn main() {
    let a = args();
    let pcm = read_wav(&a.audio).unwrap_or_else(|e| fail(&e));
    let started = Instant::now();
    let mut models = tinyasr::Models::load_file(&a.model, &a.vad).unwrap_or_else(|e| fail(e));
    models.set_threads(a.threads);
    let load_ms = started.elapsed().as_millis();
    let started = Instant::now();
    let mut t = tinyasr::Transcription::new(&models, &a.lang, a.beam).unwrap_or_else(|e| fail(&e));
    // Ten seconds at a time: the decoder keeps only a short window, so long notes use constant memory.
    for chunk in pcm.chunks(160_000) {
        t.push(chunk);
        while let Some(words) = t.next() {
            print_words(&words, t.position());
        }
    }
    t.finish();
    while let Some(words) = t.next() {
        print_words(&words, t.position());
    }
    println!(
        "{{\"type\":\"done\",\"load_ms\":{load_ms},\"decode_ms\":{},\"audio_ms\":{},\"threads\":{}}}",
        started.elapsed().as_millis(),
        pcm.len() / 16,
        a.threads
    );
}
