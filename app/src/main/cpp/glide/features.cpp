#include "sumire_glide.hpp"

#include <algorithm>
#include <cmath>
#include <cstring>

namespace sumire::glide {

namespace {

constexpr float kPi = 3.14159265358979323846f;

inline float clampf(float v, float lo, float hi) {
    return v < lo ? lo : (v > hi ? hi : v);
}

void resample_trajectory(
    const TouchPoint* points,
    int num_points,
    float resample_dt_ms,
    int max_frames,
    std::vector<float>& out_x,
    std::vector<float>& out_y,
    std::vector<float>& out_dt) {
    if (num_points <= 0) {
        out_x = {0.0f, 0.0f};
        out_y = {0.0f, 0.0f};
        out_dt = {0.0f, resample_dt_ms};
        return;
    }
    if (num_points == 1) {
        out_x = {points[0].x, points[0].x};
        out_y = {points[0].y, points[0].y};
        out_dt = {0.0f, resample_dt_ms};
        return;
    }

    std::vector<float> cum_t(num_points, 0.0f);
    for (int i = 1; i < num_points; ++i) {
        float dt = clampf(points[i].dt_ms, 0.0f, 500.0f);
        if (dt < 0.5f) dt = 0.5f;
        cum_t[i] = cum_t[i - 1] + dt;
    }
    float total_t = cum_t.back();
    if (total_t <= 1e-3f) {
        int n = std::min(num_points, max_frames);
        out_x.resize(n);
        out_y.resize(n);
        out_dt.resize(n, 0.0f);
        for (int i = 0; i < n; ++i) {
            out_x[i] = points[i].x;
            out_y[i] = points[i].y;
            if (i > 0) out_dt[i] = std::max(0.5f, clampf(points[i].dt_ms, 0.0f, 500.0f));
        }
        return;
    }

    int n_out = static_cast<int>(std::lround(total_t / resample_dt_ms)) + 1;
    n_out = std::max(4, std::min(max_frames, n_out));
    out_x.resize(n_out);
    out_y.resize(n_out);
    out_dt.assign(n_out, 0.0f);

    float step = total_t / static_cast<float>(n_out - 1);
    int src_idx = 0;
    for (int i = 0; i < n_out; ++i) {
        float tt = (i == n_out - 1) ? total_t : (step * static_cast<float>(i));
        while (src_idx + 1 < num_points - 1 && cum_t[src_idx + 1] < tt) {
            ++src_idx;
        }
        float t0 = cum_t[src_idx];
        float t1 = cum_t[src_idx + 1];
        float alpha = (t1 > t0) ? clampf((tt - t0) / (t1 - t0), 0.0f, 1.0f) : 0.0f;
        out_x[i] = points[src_idx].x + alpha * (points[src_idx + 1].x - points[src_idx].x);
        out_y[i] = points[src_idx].y + alpha * (points[src_idx + 1].y - points[src_idx].y);
        if (i > 0) {
            out_dt[i] = step;
        }
    }
}

}  // namespace

int extract_features(
    const TouchPoint* points,
    int num_points,
    float* out_feats,
    float resample_dt_ms,
    int max_frames) {
    std::vector<float> rx, ry, rdt;
    resample_trajectory(points, num_points, resample_dt_ms, max_frames, rx, ry, rdt);
    const int t_len = static_cast<int>(rx.size());
    std::memset(out_feats, 0, sizeof(float) * t_len * kFeatureDim);

    std::vector<float> dx(t_len, 0.0f);
    std::vector<float> dy(t_len, 0.0f);
    for (int t = 1; t < t_len; ++t) {
        dx[t] = rx[t] - rx[t - 1];
        dy[t] = ry[t] - ry[t - 1];
    }

    for (int t = 0; t < t_len; ++t) {
        float* row = out_feats + t * kFeatureDim;
        row[0] = rx[t];
        row[1] = ry[t];
        row[2] = dx[t] * 10.0f;
        row[3] = dy[t] * 10.0f;

        if (t > 0) {
            float dt_sec = std::max(rdt[t] / 1000.0f, 1e-3f);
            float dist = std::sqrt(dx[t] * dx[t] + dy[t] * dy[t] + 1e-12f);
            row[4] = clampf(dist / dt_sec, 0.0f, 15.0f) / 5.0f;
        }
        row[5] = std::log1p(rdt[t] / 10.0f);

        if (t >= 2) {
            row[6] = clampf((dx[t] - dx[t - 1]) * 10.0f, -5.0f, 5.0f);
            row[7] = clampf((dy[t] - dy[t - 1]) * 10.0f, -5.0f, 5.0f);

            float v1x = dx[t - 1], v1y = dy[t - 1];
            float v2x = dx[t], v2y = dy[t];
            float n1 = std::sqrt(v1x * v1x + v1y * v1y);
            float n2 = std::sqrt(v2x * v2x + v2y * v2y);
            float denom = n1 * n2;
            if (denom > 1e-6f) {
                float dot = v1x * v2x + v1y * v2y;
                float cross = v1x * v2y - v1y * v2x;
                row[8] = clampf(dot / denom, -1.0f, 1.0f);
                row[9] = clampf(cross / denom, -1.0f, 1.0f);
            } else {
                row[8] = 1.0f;
                row[9] = 0.0f;
            }
        } else {
            row[8] = 1.0f;
            row[9] = 0.0f;
        }
    }

    out_feats[0 * kFeatureDim + 10] = 1.0f;
    out_feats[(t_len - 1) * kFeatureDim + 11] = 1.0f;
    return t_len;
}

void compute_dct_basis(
    const LayoutGeometry& layout,
    int nx,
    int ny,
    std::vector<float>& out_basis) {
    const int k_dim = nx * ny;
    out_basis.assign(static_cast<size_t>(kNumKeys * k_dim), 0.0f);

    std::vector<float> sx(nx, std::sqrt(2.0f));
    std::vector<float> sy(ny, std::sqrt(2.0f));
    sx[0] = 1.0f;
    sy[0] = 1.0f;

    std::vector<float> cx(nx), cy(ny);
    for (int v = 0; v < kNumKeys; ++v) {
        float x = clampf(layout.coords[v * 2 + 0], -0.25f, 1.25f);
        float y = clampf(layout.coords[v * 2 + 1], -0.25f, 1.25f);
        for (int u = 0; u < nx; ++u) {
            cx[u] = std::cos(kPi * x * static_cast<float>(u)) * sx[u];
        }
        for (int w = 0; w < ny; ++w) {
            cy[w] = std::cos(kPi * y * static_cast<float>(w)) * sy[w];
        }
        float* dst = out_basis.data() + v * k_dim;
        for (int u = 0; u < nx; ++u) {
            for (int w = 0; w < ny; ++w) {
                dst[u * ny + w] = cx[u] * cy[w];
            }
        }
    }
}

}  // namespace sumire::glide
