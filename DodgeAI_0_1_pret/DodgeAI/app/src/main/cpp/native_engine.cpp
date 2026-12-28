#include <jni.h>
#include <algorithm>
#include <array>
#include <cmath>
#include <cstdint>
#include <mutex>
#include <vector>

namespace {
constexpr float kPi = 3.14159265358979323846f;
constexpr float kProjectileRadius = 0.035f;
constexpr float kLookAhead = 0.42f;

struct Blob { float x, y, area; };
struct Track {
    float x = 0, y = 0, vx = 0, vy = 0;
    float confidence = 0.25f;
    int missed = 0;
    int hits = 1;
};

std::vector<Track> tracks;
std::mutex engineMutex;

float clampf(float v, float lo, float hi) {
    return std::max(lo, std::min(hi, v));
}

std::vector<Blob> detectProjectiles(const uint8_t* pixels, int width, int height, int rowStride) {
    const int step = std::max(2, std::max(width, height) / 420);
    const int mw = width / step + 1;
    const int mh = height / step + 1;
    std::vector<uint8_t> mask(static_cast<size_t>(mw) * mh, 0);
    for (int gy = 1; gy < mh - 1; ++gy) {
        for (int gx = 1; gx < mw - 1; ++gx) {
            const int x = gx * step;
            const int y = gy * step;
            const uint8_t* q = pixels + static_cast<size_t>(y) * rowStride + x * 4;
            const int r = q[0], g = q[1], b = q[2];
            const int hi = std::max({r, g, b});
            const int lo = std::min({r, g, b});
            // Broad candidate filter only. It is not a semantic classifier.
            const bool saturated = hi > 150 && hi - lo > 48;
            const bool brightNeutral = hi > 218 && hi - lo < 24;
            mask[static_cast<size_t>(gy) * mw + gx] = (saturated || brightNeutral) ? 1 : 0;
        }
    }

    std::vector<Blob> blobs;
    std::vector<uint8_t> seen(mask.size(), 0);
    for (int sy = 1; sy < mh - 1; ++sy) {
        for (int sx = 1; sx < mw - 1; ++sx) {
            const int start = sy * mw + sx;
            if (!mask[start] || seen[start]) continue;
            std::vector<int> queue{start};
            seen[start] = 1;
            float sumX = 0, sumY = 0;
            int count = 0;
            for (size_t qi = 0; qi < queue.size(); ++qi) {
                const int idx = queue[qi];
                const int x = idx % mw, y = idx / mw;
                sumX += x; sumY += y; ++count;
                for (int dy = -1; dy <= 1; ++dy) {
                    for (int dx = -1; dx <= 1; ++dx) {
                        if (dx == 0 && dy == 0) continue;
                        const int nx = x + dx, ny = y + dy;
                        if (nx <= 0 || ny <= 0 || nx >= mw - 1 || ny >= mh - 1) continue;
                        const int ni = ny * mw + nx;
                        if (mask[ni] && !seen[ni]) {
                            seen[ni] = 1;
                            queue.push_back(ni);
                        }
                    }
                }
            }
            // Discard isolated pixels and huge connected UI/background regions.
            if (count >= 2 && count <= 100) {
                blobs.push_back({(sumX / count * step) / width,
                                 (sumY / count * step) / height,
                                 static_cast<float>(count)});
            }
        }
    }
    return blobs;
}

void updateTracks(const std::vector<Blob>& blobs, float dt) {
    std::vector<bool> used(blobs.size(), false);
    for (auto& track : tracks) {
        int best = -1;
        float bestDistance = 0.055f;
        const float predictedX = track.x + track.vx * dt;
        const float predictedY = track.y + track.vy * dt;
        for (size_t i = 0; i < blobs.size(); ++i) {
            if (used[i]) continue;
            const float dx = blobs[i].x - predictedX;
            const float dy = blobs[i].y - predictedY;
            const float distance = std::sqrt(dx * dx + dy * dy);
            if (distance < bestDistance) {
                bestDistance = distance;
                best = static_cast<int>(i);
            }
        }
        if (best >= 0) {
            const float measuredVx = (blobs[best].x - track.x) / dt;
            const float measuredVy = (blobs[best].y - track.y) / dt;
            track.vx = 0.62f * track.vx + 0.38f * measuredVx;
            track.vy = 0.62f * track.vy + 0.38f * measuredVy;
            track.x = blobs[best].x;
            track.y = blobs[best].y;
            track.missed = 0;
            track.hits++;
            track.confidence = std::min(1.0f, track.confidence + 0.08f);
            used[best] = true;
        } else {
            track.missed++;
            track.confidence *= 0.88f;
        }
    }
    for (size_t i = 0; i < blobs.size(); ++i) {
        if (!used[i]) tracks.push_back({blobs[i].x, blobs[i].y, 0, 0, 0.25f, 0, 1});
    }
    tracks.erase(std::remove_if(tracks.begin(), tracks.end(),
        [](const Track& t) { return t.missed > 5 || t.confidence < 0.08f; }), tracks.end());
    if (tracks.size() > 160) {
        std::sort(tracks.begin(), tracks.end(),
            [](const Track& a, const Track& b) { return a.confidence > b.confidence; });
        tracks.resize(160);
    }
}

float collisionPenalty(float playerX, float playerY, float moveX, float moveY,
                       const Track& track, float horizon) {
    const float px = playerX + moveX * horizon;
    const float py = playerY + moveY * horizon;
    const float tx = track.x + track.vx * horizon;
    const float ty = track.y + track.vy * horizon;
    const float dx = px - tx, dy = py - ty;
    const float distance = std::sqrt(dx * dx + dy * dy);
    const float margin = kProjectileRadius + 0.035f;
    const float penetration = std::max(0.0f, margin - distance);
    return penetration * penetration * (0.25f + 0.75f * track.confidence);
}
}

extern "C" JNIEXPORT jfloatArray JNICALL
Java_com_dodgeai_NativeEngine_processRgba(JNIEnv* env, jobject,
    jbyteArray input, jint width, jint height, jint rowStride,
    jfloat playerX, jfloat playerY, jfloat manualX, jfloat manualY, jfloat deltaSeconds) {

    jfloat output[4] = {0, 0, 0, 0};
    const jsize length = env->GetArrayLength(input);
    if (width <= 0 || height <= 0 || rowStride < width * 4 ||
        static_cast<int64_t>(rowStride) * (height - 1) + width * 4 > length ||
        width > 10000 || height > 10000) {
        jfloatArray result = env->NewFloatArray(4);
        env->SetFloatArrayRegion(result, 0, 4, output);
        return result;
    }

    jbyte* raw = env->GetByteArrayElements(input, nullptr);
    if (!raw) {
        jfloatArray result = env->NewFloatArray(4);
        env->SetFloatArrayRegion(result, 0, 4, output);
        return result;
    }
    const auto blobs = detectProjectiles(reinterpret_cast<const uint8_t*>(raw),
                                         width, height, rowStride);
    env->ReleaseByteArrayElements(input, raw, JNI_ABORT);

    std::lock_guard<std::mutex> guard(engineMutex);
    const float dt = clampf(deltaSeconds, 0.005f, 0.1f);
    updateTracks(blobs, dt);
    output[3] = static_cast<float>(tracks.size());

    if (playerX >= 0 && playerY >= 0 && playerX <= 1 && playerY <= 1) {
        float maximumRisk = 0;
        for (const auto& track : tracks) {
            const float rx = playerX - track.x;
            const float ry = playerY - track.y;
            const float vv = track.vx * track.vx + track.vy * track.vy;
            if (vv < 1e-5f) continue;
            const float closestTime = clampf((rx * track.vx + ry * track.vy) / vv, 0, kLookAhead);
            const float cx = track.x + track.vx * closestTime;
            const float cy = track.y + track.vy * closestTime;
            const float dx = playerX - cx, dy = playerY - cy;
            const float distance = std::sqrt(dx * dx + dy * dy);
            const float risk = clampf((0.105f - distance) / 0.105f, 0, 1) * track.confidence;
            maximumRisk = std::max(maximumRisk, risk);
        }

        output[2] = maximumRisk;
        if (maximumRisk > 0.08f) {
            // Search candidate movement directions. This returns a correction vector;
            // it does not send touch events or select an enemy/target.
            float bestScore = -1e9f;
            float bestX = 0, bestY = 0;
            const float manualLength = std::sqrt(manualX * manualX + manualY * manualY);
            const float mx = manualLength > 0.01f ? manualX / manualLength : 0;
            const float my = manualLength > 0.01f ? manualY / manualLength : 0;
            for (int i = 0; i < 32; ++i) {
                const float angle = 2.0f * kPi * i / 32.0f;
                const float dx = std::cos(angle), dy = std::sin(angle);
                const float moveX = dx * 0.24f;
                const float moveY = dy * 0.24f;
                float penalty = 0;
                for (const auto& track : tracks) {
                    penalty += collisionPenalty(playerX, playerY, moveX, moveY,
                                                track, kLookAhead);
                }
                const float edgePenalty =
                    std::max(0.0f, 0.045f - (playerX + moveX)) +
                    std::max(0.0f, (playerX + moveX) - 0.955f) +
                    std::max(0.0f, 0.045f - (playerY + moveY)) +
                    std::max(0.0f, (playerY + moveY) - 0.955f);
                const float manualPreference = (dx * mx + dy * my) * 0.012f;
                const float score = -penalty * 120.0f - edgePenalty * 2.0f + manualPreference;
                if (score > bestScore) {
                    bestScore = score;
                    bestX = dx;
                    bestY = dy;
                }
            }
            output[0] = bestX;
            output[1] = bestY;
        }
    }

    jfloatArray result = env->NewFloatArray(4);
    env->SetFloatArrayRegion(result, 0, 4, output);
    return result;
}

extern "C" JNIEXPORT void JNICALL
Java_com_dodgeai_NativeEngine_reset(JNIEnv*, jobject) {
    std::lock_guard<std::mutex> guard(engineMutex);
    tracks.clear();
}