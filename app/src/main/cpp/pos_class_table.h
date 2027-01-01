#pragma once

#include <cstddef>
#include <cstdint>
#include <vector>

namespace converter_native {

/**
 * 64-bit POS / conjugation class bit flags derived deterministically from `id.def`.
 * Bit layout MUST match `PosClassFlags.kt` and `generatePosClassTable` in `app/build.gradle`.
 */
namespace pos_flags {
constexpr uint64_t kNone                 = 0ULL;
constexpr uint64_t kParticle             = 1ULL << 0;
constexpr uint64_t kAuxiliaryVerb        = 1ULL << 1;
constexpr uint64_t kFunc                 = 1ULL << 2;
constexpr uint64_t kContentNoun          = 1ULL << 3;
constexpr uint64_t kProperNounPerson     = 1ULL << 4;
constexpr uint64_t kProperNounOther      = 1ULL << 5;
constexpr uint64_t kNounSuffix           = 1ULL << 6;
constexpr uint64_t kNounSuffixGeneral    = 1ULL << 7;
constexpr uint64_t kCounterSuffix        = 1ULL << 8;
constexpr uint64_t kRegionSuffix         = 1ULL << 9;
constexpr uint64_t kPersonSuffix         = 1ULL << 10;
constexpr uint64_t kNonIndependent       = 1ULL << 11;
constexpr uint64_t kNumber               = 1ULL << 12;
constexpr uint64_t kNumberArabic         = 1ULL << 13;
constexpr uint64_t kVerb                 = 1ULL << 14;
constexpr uint64_t kVerbIndependent      = 1ULL << 15;
constexpr uint64_t kVerbSuffix           = 1ULL << 16;
constexpr uint64_t kAdjective            = 1ULL << 17;
constexpr uint64_t kAdjectiveSuffix      = 1ULL << 18;
constexpr uint64_t kPrefix               = 1ULL << 19;
constexpr uint64_t kNounPrefix           = 1ULL << 20;
constexpr uint64_t kVerbPrefix           = 1ULL << 21;
constexpr uint64_t kSymbolGeneralOrPunct = 1ULL << 22;
constexpr uint64_t kFiller               = 1ULL << 23;
constexpr uint64_t kConjunction          = 1ULL << 24;
constexpr uint64_t kConjTaConn           = 1ULL << 25;
constexpr uint64_t kConjUConn            = 1ULL << 26;
constexpr uint64_t kConjGaruConn         = 1ULL << 27;
constexpr uint64_t kConjImperative       = 1ULL << 28;
constexpr uint64_t kConjRenyo            = 1ULL << 29;
constexpr uint64_t kConjRenyoTe          = 1ULL << 30;
constexpr uint64_t kConjBase             = 1ULL << 31;
constexpr uint64_t kCopulaDesuDa         = 1ULL << 32;
constexpr uint64_t kTaAux                = 1ULL << 33;
constexpr uint64_t kCaseParticle         = 1ULL << 34;
constexpr uint64_t kTeParticle           = 1ULL << 35;
constexpr uint64_t kAlienFunc            = 1ULL << 36;
constexpr uint64_t kTaTeFollowable       = 1ULL << 37;
constexpr uint64_t kIchidanRenyo         = 1ULL << 38;
constexpr uint64_t kSuffixReru           = 1ULL << 39;
constexpr uint64_t kKagyoTaVerb          = 1ULL << 40;
constexpr uint64_t kWagyoRenyoVerb       = 1ULL << 41;
constexpr uint64_t kTeSuffix             = 1ULL << 42;
constexpr uint64_t kBindingParticle      = 1ULL << 43;
} // namespace pos_flags

/**
 * Immutable native mirror of Kotlin `PosClassTable`, owning its buffers by value.
 */
class NativePosClassTable {
public:
    bool load(
        const uint64_t* flags,
        size_t flags_len,
        const int16_t* baseline_in_cost,
        size_t baseline_len
    ) {
        if (!flags || !baseline_in_cost || flags_len == 0 || flags_len != baseline_len) {
            return false;
        }
        flags_.assign(flags, flags + flags_len);
        baseline_in_cost_.assign(baseline_in_cost, baseline_in_cost + baseline_len);
        return true;
    }

    int32_t size() const noexcept {
        return static_cast<int32_t>(flags_.size());
    }

    uint64_t flagsFor(int32_t id) const noexcept {
        if (id < 0 || static_cast<size_t>(id) >= flags_.size()) {
            return pos_flags::kNone;
        }
        return flags_[static_cast<size_t>(id)];
    }

    int32_t baselineInCostFor(int32_t id) const noexcept {
        if (id < 0 || static_cast<size_t>(id) >= baseline_in_cost_.size()) {
            return 0;
        }
        return static_cast<int32_t>(baseline_in_cost_[static_cast<size_t>(id)]);
    }

private:
    std::vector<uint64_t> flags_;
    std::vector<int16_t> baseline_in_cost_;
};

} // namespace converter_native
