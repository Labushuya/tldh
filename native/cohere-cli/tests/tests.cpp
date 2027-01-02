// Tests for what cohere-cli does itself: where it cuts, and how words get their text, times and probability.
#include "pieces.h"
#include "words.h"

#include <cstdio>
#include <cstdlib>

static int failures = 0;

#define CHECK(condition)                                                      \
    do {                                                                      \
        if (!(condition)) {                                                   \
            std::fprintf(stderr, "%s:%d: %s\n", __FILE__, __LINE__, #condition); \
            ++failures;                                                       \
        }                                                                     \
    } while (false)

// Loud sound with pauses (from, to, in seconds).
static std::vector<int16_t> sound(double seconds, const std::vector<std::pair<double, double>> & pauses) {
    std::vector<int16_t> pcm(static_cast<size_t>(seconds * kRate));
    for (size_t i = 0; i < pcm.size(); ++i) {
        pcm[i] = static_cast<int16_t>((i * 7919) % 20000 - 10000);
        for (const auto & pause : pauses) {
            if (i >= pause.first * kRate && i < pause.second * kRate) {
                pcm[i] = static_cast<int16_t>(pcm[i] / 500);
            }
        }
    }
    return pcm;
}

static std::vector<double> cuts(const std::vector<int16_t> & pcm) {
    std::vector<double> ends;
    for (size_t start = 0; start < pcm.size();) {
        start += next_piece(pcm.data() + start, pcm.size() - start);
        ends.push_back(static_cast<double>(start) / kRate);
    }
    return ends;
}

static void pieces() {
    // Up to 30 s at once, also when there is a pause.
    CHECK(cuts(sound(30, { { 10, 11 } })) == std::vector<double>{ 30 });
    // In the middle of the pause, not at its edge.
    const auto two = cuts(sound(50, { { 24.0, 24.6 } }));
    CHECK(two.size() == 2 && two[0] > 24.1 && two[0] < 24.5 && two[1] == 50);
    // The pause is further from the end than transcribe.cpp itself would look (its last 5 s).
    const auto early = cuts(sound(49, { { 19.0, 19.4 } }));
    CHECK(early.size() == 2 && early[0] > 19 && early[0] < 19.4);
    // Nobody pauses: it is cut anyway, and no piece is longer than 30 s.
    double before = 0;
    const auto none = cuts(sound(200, {}));
    for (const double end : none) {
        CHECK(end - before <= 30 && end - before >= 3);
        before = end;
    }
    CHECK(none.back() == 200);
    // No tiny rest, even if the quietest place is at the very end.
    const auto rest = cuts(sound(31, { { 29.5, 30.5 } }));
    CHECK(rest.size() == 2 && rest[1] - rest[0] >= 3);
    // Every sample belongs to exactly one piece, for 15 minutes.
    const auto     pcm = sound(900, { { 20, 21 }, { 47, 47.5 }, { 100, 130 }, { 899.5, 900 } });
    size_t         sum = 0;
    for (size_t start = 0; start < pcm.size();) {
        const size_t length = next_piece(pcm.data() + start, pcm.size() - start);
        CHECK(length > 0 && length <= kLongest);
        start += length;
        sum += length;
    }
    CHECK(sum == pcm.size());
    // The quietest speech is no silence, a soft hiss from the decoder is.
    CHECK(is_silent(std::vector<int16_t>(1000, 0).data(), 1000) && is_silent(std::vector<int16_t>{ 3, -32, 32 }.data(), 3));
    CHECK(!is_silent(std::vector<int16_t>{ 0, 0, -33 }.data(), 3) && !is_silent(pcm.data() + 20 * kRate, kRate * 2));
}

static void second_tries() {
    const auto pcm = sound(30, { { 12.0, 12.5 } });
    const auto cut = middle_cut(pcm.data(), pcm.size());
    CHECK(cut > 12 * kRate && cut < 12.5 * kRate);
    CHECK(middle_cut(pcm.data(), 2 * kShortest - 1) == 0);
    const auto half = middle_cut(pcm.data(), 2 * kShortest);
    CHECK(half >= kShortest - kPause && half <= kShortest + kPause);
}

static std::vector<Word> timed(const std::vector<Token> & tokens, const std::vector<TimedWord> & times, int64_t from, int64_t to) {
    auto words = join(tokens);
    set_times(words, times, from, to);
    return words;
}

static void words() {
    auto w = join({ { " Sams", 0.9f }, { "tag", 0.4f }, { ".", 0.1f }, { " \"", 0.2f }, { "Ja", 0.8f }, { "\"", 0.1f } });
    CHECK(w.size() == 2 && w[0].text == "Samstag." && w[0].p == 0.4f && w[1].text == "\"Ja\"" && w[1].p == 0.8f);
    // A space of its own belongs to the word that follows.
    w = join({ { " 20", 0.9f }, { " ", 0.8f }, { "%", 0.5f }, { " €", 0.3f }, { ",", 0.1f }, { " –", 0.7f } });
    CHECK(w.size() == 4 && w[1].text == "%" && w[1].p == 0.5f && w[2].text == "€," && w[2].p == 0.3f && w[3].p == 0.7f);
    // Letters beyond ASCII, whole and as single bytes.
    w = join({ { " Ü", 0.6f }, { "ber", 0.9f }, { " \xC3", 0.5f }, { "\xB8", 0.7f }, { " „Öl“", 0.4f } });
    CHECK(w.size() == 3 && w[0].p == 0.6f && w[1].text == "ø" && w[1].p == 0.5f && is_spoken(w[2]));
    CHECK(is_spoken(w[0]) && !is_spoken(join({ { " €", 1 } })[0]) && !is_spoken(join({ { " …", 1 } })[0]));
    CHECK(join({}).empty() && join({ { " ", 1 } }).empty());
}

static void times() {
    // Signs have no time of their own: they lie between their neighbours.
    auto w = timed({ { " 20", 1 }, { " €", 1 }, { " bis", 1 }, { " %", 1 } }, { { "20", 1000, 1400 }, { "bis", 1700, 1900 } }, 0, 9000);
    CHECK(w[0].start_ms == 1000 && w[0].end_ms == 1400);
    CHECK(w[1].start_ms == 1400 && w[1].end_ms == 1700);
    CHECK(w[2].start_ms == 1700 && w[3].start_ms == 1900 && w[3].end_ms == 2400);
    // The same word twice keeps its order.
    w = timed({ { " ja", 1 }, { " ja", 1 }, { " gut", 1 } }, { { "ja", 10, 20 }, { "ja", 30, 40 }, { "gut", 50, 60 } }, 0, 100);
    CHECK(w[0].start_ms == 10 && w[1].start_ms == 30 && w[2].start_ms == 50);
    // One that is missing does not take the times from all that follow.
    w = timed({ { " a", 1 }, { " c", 1 }, { " d", 1 } }, { { "a", 10, 20 }, { "b", 20, 30 }, { "c", 30, 40 }, { "d", 40, 50 } }, 0, 100);
    CHECK(w[1].start_ms == 30 && w[2].start_ms == 40);
    // Nothing is timed: spread over the piece, in order.
    w = timed({ { " eins", 1 }, { " zwei", 1 } }, {}, 2000, 4000);
    CHECK(w[0].start_ms == 2000 && w[0].end_ms == 3000 && w[1].start_ms == 3000 && w[1].end_ms == 4000);
}

int main() {
    pieces();
    second_tries();
    words();
    times();
    if (failures > 0) {
        std::fprintf(stderr, "%d checks failed\n", failures);
        return EXIT_FAILURE;
    }
    std::puts("cohere-cli: all checks passed");
    return EXIT_SUCCESS;
}
