#pragma once

#include <array>
#include <cstddef>
#include <string_view>

namespace zero_query {

struct Result {
    std::array<std::u16string_view, 16> values{};
    std::size_t count = 0;
};

// All result views refer to static literals. Only supply previous for a separately
// committed particle whose adjacency to that noun has been verified by the IME.
// Both hints describe the noun, never the particle. Zero means unavailable.
Result lookup(std::u16string_view key, std::u16string_view previous,
              int category_hint, int right_id, bool include_particles);

}  // namespace zero_query
