// Where a long recording is cut. Cohere Transcribe takes at most 35 s at once; longer recordings are given to it
// piece by piece, each one cut in a pause. Pieces do not overlap, so no word is heard twice.
#pragma once

#include <algorithm>
#include <cstddef>
#include <cstdint>
#include <vector>

constexpr size_t kRate = 16000;

// A piece is at most this long, and a cut is looked for in its last 12 s.
constexpr size_t kLongest = 30 * kRate;
constexpr size_t kSearch  = 12 * kRate;
// A piece shorter than this has too little context: the model misunderstands a word or two on their own.
constexpr size_t kShortest = 3 * kRate;

// A pause between words lasts about this long; it is looked for in steps of 20 ms.
constexpr size_t kPause = kRate / 4;
constexpr size_t kStep  = kRate / 50;

// The middle of the quietest kPause between `from` and `to`. The later one counts if two are equally quiet.
inline size_t quietest(const int16_t * pcm, size_t from, size_t to) {
    if (to < from + kPause) {
        return from + (to - from) / 2;
    }
    std::vector<uint64_t> energy((to - from) / kStep);
    for (size_t i = 0; i < energy.size(); ++i) {
        for (size_t k = 0; k < kStep; ++k) {
            const int64_t v = pcm[from + i * kStep + k];
            energy[i] += static_cast<uint64_t>(v * v);
        }
    }
    const size_t width = kPause / kStep;
    uint64_t     sum   = 0;
    uint64_t     least = UINT64_MAX;
    size_t       best  = 0;
    for (size_t i = 0; i < energy.size(); ++i) {
        sum += energy[i];
        if (i + 1 < width) {
            continue;
        }
        if (sum <= least) {
            least = sum;
            best  = i + 1 - width;
        }
        sum -= energy[i + 1 - width];
    }
    return from + best * kStep + kPause / 2;
}

// Nobody speaks: no sample reaches -60 dB of full scale. Given complete silence, the model makes up a sentence.
inline bool is_silent(const int16_t * pcm, size_t length) {
    return std::all_of(pcm, pcm + length, [](int16_t v) { return v > -33 && v < 33; });
}

// Length of the next piece. `pcm` holds what follows, `left` samples are still to come; only the first kLongest
// of them are looked at.
inline size_t next_piece(const int16_t * pcm, size_t left) {
    if (left <= kLongest) {
        return left;
    }
    return quietest(pcm, kLongest - kSearch, std::min(kLongest, left - kShortest));
}

// Where to cut a piece that failed in two, or 0 if it is too short for that.
inline size_t middle_cut(const int16_t * pcm, size_t length) {
    if (length < 2 * kShortest) {
        return 0;
    }
    return quietest(pcm, std::max(kShortest, length / 4), std::min(length - kShortest, length - length / 4));
}
