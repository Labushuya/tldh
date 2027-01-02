// Puts the tokens of the decoder together to words and gives them their times.
#pragma once

#include <algorithm>
#include <cstddef>
#include <cstdint>
#include <string>
#include <string_view>
#include <utility>
#include <vector>

struct Token {
    std::string text;  // a space in front where a word begins
    float       p = 0;
};

// A word the model has timed. Signs such as € have no sound of their own in the model, so they are missing here.
struct TimedWord {
    std::string text;
    int64_t     start_ms = 0;
    int64_t     end_ms   = 0;
};

struct Word {
    std::string text;
    int64_t     start_ms = 0;
    int64_t     end_ms   = 0;
    float       p        = 0;  // that of the least sure token, see weight()
};

// What a character says about its word, as with TinyASR: letters and digits are the word, a sign like € or % is it
// where there are none, punctuation only where there is nothing else. Everything beyond ASCII that is not listed
// counts as a letter.
inline int weight(const std::string & text) {
    static constexpr std::string_view kPunctuation[] = { "…", "„", "“", "”", "‚", "‘", "’", "«", "»", "‹", "›", "–", "—", "·" };
    static constexpr std::string_view kSigns[]       = { "€", "£", "¥", "§", "°", "²", "³", "½", "¼", "¾", "×", "÷", "±", "µ", "™", "®", "©" };
    int most = 0;
    for (size_t i = 0; i < text.size();) {
        const auto c = static_cast<unsigned char>(text[i]);
        if (c < 0x80) {
            const bool letter = (c >= '0' && c <= '9') || (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z');
            const bool mark   = c <= ' ' || std::string_view(".,;:!?\"'()-").find(static_cast<char>(c)) != std::string_view::npos;
            most              = std::max(most, letter ? 2 : mark ? 0 : 1);
            i += 1;
            continue;
        }
        const std::string_view rest(text.data() + i, text.size() - i);
        const auto             starts = [&](std::string_view sign) { return rest.substr(0, sign.size()) == sign; };
        const auto             mark   = std::find_if(std::begin(kPunctuation), std::end(kPunctuation), starts);
        const auto             sign   = std::find_if(std::begin(kSigns), std::end(kSigns), starts);
        most = std::max(most, mark != std::end(kPunctuation) ? 0 : sign != std::end(kSigns) ? 1 : 2);
        i += 1;
        while (i < text.size() && (static_cast<unsigned char>(text[i]) & 0xC0) == 0x80) {
            i += 1;
        }
    }
    return most;
}

inline bool is_spoken(const Word & word) {
    return weight(word.text) == 2;
}

// Words without times.
inline std::vector<Word> join(const std::vector<Token> & tokens) {
    std::vector<Word>               words;
    std::vector<std::vector<Token>> parts;
    for (const Token & token : tokens) {
        if (parts.empty() || (!token.text.empty() && token.text[0] == ' ')) {
            parts.emplace_back();
        }
        parts.back().push_back(token);
    }
    for (const auto & part : parts) {
        Word word;
        for (const Token & token : part) {
            word.text += token.text;
        }
        word.text.erase(std::remove(word.text.begin(), word.text.end(), ' '), word.text.end());
        if (word.text.empty()) {
            continue;
        }
        int most = 0;
        for (const Token & token : part) {
            most = std::max(most, weight(token.text));
        }
        word.p = 1;
        for (const Token & token : part) {
            if (weight(token.text) == most) {
                word.p = std::min(word.p, token.p);
            }
        }
        words.push_back(std::move(word));
    }
    return words;
}

// Gives `words` the times of `timed`, which holds the same words in the same order without those the model does not
// time. Such a word lies between its neighbours. If nothing is timed, the words are spread over the piece.
inline void set_times(std::vector<Word> & words, const std::vector<TimedWord> & timed, int64_t from_ms, int64_t to_ms) {
    if (timed.empty()) {
        size_t letters = 0;
        for (const Word & word : words) {
            letters += word.text.size();
        }
        size_t before = 0;
        for (Word & word : words) {
            const auto at = [&](size_t n) { return from_ms + static_cast<int64_t>((to_ms - from_ms) * n / letters); };
            word.start_ms = at(before);
            before += word.text.size();
            word.end_ms = at(before);
        }
        return;
    }
    constexpr size_t  kAhead     = 4;    // words that may be missing in `words`; normally none
    constexpr int64_t kGuessedMs = 500;  // no longer than this, also if a pause follows
    std::vector<bool> known(words.size(), false);
    size_t            next = 0;
    for (size_t i = 0; i < words.size(); ++i) {
        for (size_t k = next; k < timed.size() && k < next + kAhead; ++k) {
            if (timed[k].text == words[i].text) {
                words[i].start_ms = timed[k].start_ms;
                words[i].end_ms   = timed[k].end_ms;
                known[i]          = true;
                next              = k + 1;
                break;
            }
        }
    }
    int64_t before = from_ms;
    for (size_t i = 0; i < words.size(); ++i) {
        if (!known[i]) {
            const auto    after = std::find(known.begin() + static_cast<std::ptrdiff_t>(i), known.end(), true);
            const int64_t limit = after == known.end() ? to_ms : words[static_cast<size_t>(after - known.begin())].start_ms;
            words[i].start_ms   = before;
            words[i].end_ms     = std::max(before, std::min(limit, before + kGuessedMs));
        }
        before = words[i].end_ms;
    }
}
