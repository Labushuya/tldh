// Transcribes a raw 16 kHz mono PCM16 file with Cohere Transcribe 2 (transcribe.cpp) and prints one JSON object per
// line, in the format of tinyasr-cli:
// {"type":"ready"} once the model is loaded,
// {"type":"words","position":s,"words":[{"text","start","end","p"}]} per piece of up to 30 s (times in seconds),
// then {"type":"done"}. `p` (0..1) is the probability of the word's least sure token. Without the last line the
// output is incomplete.
//
// Only the piece at hand is in memory, so a long recording needs no more than a short one.
//
// Now and then the decoder repeats itself and never ends. transcribe.cpp then reports the whole recording as failed.
// Here only the piece is affected: it is cut in two in a pause and tried again. What loops even in a few seconds of
// audio is left out; the app finds places with speech but without words by itself. The same goes for pieces whose
// words cannot be timed, except that their text is kept.
//
// Exit codes: 1 if the recognition failed, 2 for a wrong call or an unreadable file, 3 when nobody reads the output
// any more.

#include "pieces.h"
#include "transcribe.h"
#include "words.h"

#include <algorithm>
#include <cstdio>
#include <cstdlib>
#include <string>
#include <vector>

namespace {

struct Args {
    std::string model;
    std::string pcm;
    std::string lang    = "de";
    int         threads = 4;
};

[[noreturn]] void fail(int code, const std::string & message) {
    std::fprintf(stderr, "cohere-cli: %s\n", message.c_str());
    std::exit(code);
}

Args parse(int argc, char ** argv) {
    Args args;
    for (int i = 1; i < argc; i += 2) {
        const std::string key = argv[i];
        if (i + 1 >= argc) {
            fail(2, key + " needs a value");
        }
        const char * value = argv[i + 1];
        if (key == "--model") {
            args.model = value;
        } else if (key == "--pcm") {
            args.pcm = value;
        } else if (key == "--lang") {
            args.lang = value;
        } else if (key == "--threads") {
            args.threads = std::atoi(value);
        } else {
            fail(2, "unknown option " + key);
        }
    }
    if (args.model.empty() || args.pcm.empty()) {
        fail(2, "usage: --model x.gguf --pcm x.pcm [--lang de] [--threads 4]");
    }
    if (args.threads < 1 || args.threads > 16) {
        fail(2, "--threads must be 1 to 16");
    }
    return args;
}

// Written and flushed line by line, so the app can show progress. A closed pipe means the app is gone.
void print_line(const std::string & line) {
    if (std::fputs((line + "\n").c_str(), stdout) < 0 || std::fflush(stdout) != 0) {
        std::exit(3);
    }
}

void print_words(const std::vector<Word> & words, size_t position) {
    char buffer[96];
    std::snprintf(buffer, sizeof(buffer), "{\"type\":\"words\",\"position\":%.2f,\"words\":[", static_cast<double>(position) / kRate);
    std::string line = buffer;
    for (size_t i = 0; i < words.size(); ++i) {
        line += i == 0 ? "{\"text\":\"" : ",{\"text\":\"";
        for (const char c : words[i].text) {
            if (static_cast<unsigned char>(c) < 0x20) {
                continue;
            }
            if (c == '"' || c == '\\') {
                line += '\\';
            }
            line += c;
        }
        std::snprintf(buffer, sizeof(buffer), "\",\"start\":%.2f,\"end\":%.2f,\"p\":%.4f}", words[i].start_ms / 1000.0,
                      words[i].end_ms / 1000.0, words[i].p);
        line += buffer;
    }
    print_line(line + "]}");
}

class Recognizer {
  public:
    explicit Recognizer(const Args & args) : lang_(args.lang) {
        transcribe_log_set(
            [](transcribe_log_level level, const char * text, void *) {
                if (level == TRANSCRIBE_LOG_LEVEL_WARN || level == TRANSCRIBE_LOG_LEVEL_ERROR) {
                    std::fprintf(stderr, "%s\n", text);
                }
            },
            nullptr);
        transcribe_model_load_params load;
        transcribe_model_load_params_init(&load);
        load.backend = TRANSCRIBE_BACKEND_CPU;
        check(transcribe_model_load_file(args.model.c_str(), &load, &model_), "the model");
        transcribe_session_params params;
        transcribe_session_params_init(&params);
        params.n_threads = args.threads;
        check(transcribe_session_init(model_, &params, &session_), "the session");
    }

    ~Recognizer() {
        transcribe_session_free(session_);
        transcribe_model_free(model_);
    }

    Recognizer(const Recognizer &)             = delete;
    Recognizer & operator=(const Recognizer &) = delete;

    // Recognizes `length` samples that begin at sample `start` of the recording, and prints them.
    void piece(const int16_t * pcm, size_t start, size_t length) {
        // No word is that short, and the model refuses it.
        if (length < kRate / 10 || is_silent(pcm, length)) {
            print_words({}, start + length);
            return;
        }
        samples_.resize(length);
        std::transform(pcm, pcm + length, samples_.begin(), [](int16_t v) { return static_cast<float>(v) / 32768.0f; });
        transcribe_run_params run;
        transcribe_run_params_init(&run);
        run.language   = lang_.c_str();
        run.timestamps = TRANSCRIBE_TIMESTAMPS_WORD;

        const transcribe_status status = transcribe_run(session_, samples_.data(), static_cast<int>(length), &run);
        const bool looped = status == TRANSCRIBE_ERR_OUTPUT_TRUNCATED || status == TRANSCRIBE_ERR_OUTPUT_REPETITION;
        if (!looped) {
            check(status, "the audio");
        }
        const int64_t          start_ms = static_cast<int64_t>(start * 1000 / kRate);
        std::vector<Word>      words    = join(tokens());
        std::vector<TimedWord> timed    = timed_words(start_ms);
        const bool             untimed  = timed.empty() && std::any_of(words.begin(), words.end(), is_spoken);
        if (looped || untimed) {
            if (const size_t cut = middle_cut(pcm, length); cut > 0) {
                piece(pcm, start, cut);
                piece(pcm + cut, start + cut, length - cut);
                return;
            }
        }
        if (looped) {
            words.clear();
        }
        set_times(words, timed, start_ms, static_cast<int64_t>((start + length) * 1000 / kRate));
        print_words(words, start + length);
    }

  private:
    static void check(transcribe_status status, const char * what) {
        if (status != TRANSCRIBE_OK) {
            fail(1, std::string(what) + ": " + transcribe_status_string(status));
        }
    }

    std::vector<Token> tokens() const {
        std::vector<Token> tokens;
        for (int i = 0; i < transcribe_n_tokens(session_); ++i) {
            transcribe_token token;
            transcribe_token_init(&token);
            transcribe_get_token(session_, i, &token);
            tokens.push_back({ token.text != nullptr ? token.text : "", token.p });
        }
        return tokens;
    }

    std::vector<TimedWord> timed_words(int64_t start_ms) const {
        std::vector<TimedWord> words;
        for (int i = 0; i < transcribe_n_words(session_); ++i) {
            transcribe_word word;
            transcribe_word_init(&word);
            transcribe_get_word(session_, i, &word);
            std::string text = word.text != nullptr ? word.text : "";
            text.erase(std::remove(text.begin(), text.end(), ' '), text.end());
            words.push_back({ std::move(text), start_ms + word.t0_ms, start_ms + word.t1_ms });
        }
        return words;
    }

    const std::string    lang_;
    transcribe_model *   model_   = nullptr;
    transcribe_session * session_ = nullptr;
    std::vector<float>   samples_;
};

size_t size_in_samples(std::FILE * file) {
    // 15 minutes are 29 MB, so `long` is enough on every platform.
    if (std::fseek(file, 0, SEEK_END) != 0) {
        fail(2, "cannot read the audio");
    }
    const long bytes = std::ftell(file);
    if (bytes < 0 || std::fseek(file, 0, SEEK_SET) != 0) {
        fail(2, "cannot read the audio");
    }
    return static_cast<size_t>(bytes) / sizeof(int16_t);
}

}  // namespace

int main(int argc, char ** argv) {
    const Args  args = parse(argc, argv);
    std::FILE * file = std::fopen(args.pcm.c_str(), "rb");
    if (file == nullptr) {
        fail(2, "cannot open the audio");
    }
    const size_t total = size_in_samples(file);
    Recognizer   recognizer(args);
    print_line("{\"type\":\"ready\"}");

    std::vector<int16_t> window;  // what follows after `start`, up to kLongest
    size_t               start = 0;
    while (start < total) {
        const size_t have = window.size();
        window.resize(std::min(kLongest, total - start));
        if (std::fread(window.data() + have, sizeof(int16_t), window.size() - have, file) != window.size() - have) {
            fail(2, "cannot read the audio");
        }
        const size_t length = next_piece(window.data(), total - start);
        recognizer.piece(window.data(), start, length);
        window.erase(window.begin(), window.begin() + static_cast<std::ptrdiff_t>(length));
        start += length;
    }
    std::fclose(file);
    print_line("{\"type\":\"done\"}");
    return 0;
}
