#include <jni.h>
#include <algorithm>
#include <cmath>
#include <cstdint>
#include <vector>
#include <mutex>

namespace {
struct Blob { float x, y, area; };
struct Track { float x, y, vx, vy; int age; };

std::vector<Track> tracks;
std::mutex lock;
float previousDodgeX = 0.0f, previousDodgeY = 0.0f;
float plannerTime = 0.0f, lastDangerTime = -1000.0f, holdUntil = 0.0f;
int previousDirection = -1;

float clampf(float v, float lo, float hi) {
    return std::max(lo, std::min(hi, v));
}

std::vector<Blob> detect(const uint8_t* p, int w, int h, int stride) {
    const int step = 3;
    const int mw = w / step + 1, mh = h / step + 1;
    std::vector<uint8_t> mask(static_cast<size_t>(mw) * mh, 0);
    for (int gy = 1; gy < mh - 1; ++gy) {
        for (int gx = 1; gx < mw - 1; ++gx) {
            const int x = gx * step, y = gy * step;
            const uint8_t* q = p + y * stride + x * 4;
            const int r = q[0], g = q[1], b = q[2];
            const int hi = std::max({r, g, b}), lo = std::min({r, g, b});
            mask[static_cast<size_t>(gy) * mw + gx] =
                (hi > 145 && hi - lo > 55) ? 1 : 0;
        }
    }

    std::vector<Blob> blobs;
    std::vector<uint8_t> seen(mask.size(), 0);
    for (int sy = 1; sy < mh - 1; ++sy) {
        for (int sx = 1; sx < mw - 1; ++sx) {
            const int start = sy * mw + sx;
            if (!mask[start] || seen[start]) continue;
            std::vector<int> todo{start};
            seen[start] = 1;
            float sumx = 0.0f, sumy = 0.0f;
            int n = 0;
            for (size_t k = 0; k < todo.size(); ++k) {
                const int idx = todo[k], x = idx % mw, y = idx / mw;
                sumx += x; sumy += y; ++n;
                for (int dy = -1; dy <= 1; ++dy) {
                    for (int dx = -1; dx <= 1; ++dx) {
                        const int nx = x + dx, ny = y + dy;
                        if (nx <= 0 || ny <= 0 || nx >= mw - 1 || ny >= mh - 1) continue;
                        const int ni = ny * mw + nx;
                        if (mask[ni] && !seen[ni]) {
                            seen[ni] = 1;
                            todo.push_back(ni);
                        }
                    }
                }
            }
            if (n >= 2 && n <= 120) {
                blobs.push_back({sumx / n * step / w, sumy / n * step / h,
                                 static_cast<float>(n)});
            }
        }
    }
    return blobs;
}

// Continuous collision-risk estimate for a moving player path and a moving projectile.
float pathDanger(const std::vector<Track>& active, float px, float py,
                 float playerVx, float playerVy, float horizon) {
    constexpr int samples = 10;
    constexpr float radius = 0.075f;
    float total = 0.0f;
    for (const auto& t : active) {
        if (t.age < 2) continue;
        float closest = 1.0f;
        for (int k = 1; k <= samples; ++k) {
            const float time = horizon * static_cast<float>(k) / samples;
            const float dx = (t.x + t.vx * time) - (px + playerVx * time);
            const float dy = (t.y + t.vy * time) - (py + playerVy * time);
            closest = std::min(closest, std::sqrt(dx * dx + dy * dy));
        }
        const float normalized = clampf((radius - closest) / radius, 0.0f, 1.0f);
        const float nearMiss = std::exp(-(closest * closest) /
                                        (2.0f * radius * radius));
        total += normalized * normalized * 2.0f + nearMiss * 0.10f;
    }
    return total;
}
}

extern "C" JNIEXPORT jfloatArray JNICALL
Java_com_dodgeai_NativeEngine_processRgba(JNIEnv* env, jobject,
    jbyteArray input, jint width, jint height, jint rowStride,
    jfloat playerX, jfloat playerY, jfloat manualX, jfloat manualY, jfloat dt) {

    jfloat out[4] = {0.0f, 0.0f, 0.0f, 0.0f};
    if (input == nullptr || width <= 0 || height <= 0 ||
        rowStride < width * 4 || playerX < 0.0f || playerX > 1.0f ||
        playerY < 0.0f || playerY > 1.0f) {
        jfloatArray arr = env->NewFloatArray(4);
        env->SetFloatArrayRegion(arr, 0, 4, out);
        return arr;
    }

    const jsize len = env->GetArrayLength(input);
    if (static_cast<int64_t>(rowStride) * height > len) {
        jfloatArray arr = env->NewFloatArray(4);
        env->SetFloatArrayRegion(arr, 0, 4, out);
        return arr;
    }

    jbyte* raw = env->GetByteArrayElements(input, nullptr);
    if (raw == nullptr) {
        jfloatArray arr = env->NewFloatArray(4);
        env->SetFloatArrayRegion(arr, 0, 4, out);
        return arr;
    }
    auto blobs = detect(reinterpret_cast<const uint8_t*>(raw), width, height, rowStride);
    env->ReleaseByteArrayElements(input, raw, JNI_ABORT);

    {
        std::lock_guard<std::mutex> guard(lock);
        const float frameDt = clampf(dt, 0.005f, 0.12f);
        plannerTime += frameDt;

        std::vector<bool> used(blobs.size(), false);
        for (auto& t : tracks) {
            int best = -1;
            float bestD = 0.12f + std::min(0.10f, std::sqrt(t.vx*t.vx + t.vy*t.vy) * frameDt * 2.0f);
            for (size_t i = 0; i < blobs.size(); ++i) {
                if (used[i]) continue;
                const float dx = blobs[i].x - (t.x + t.vx * frameDt);
                const float dy = blobs[i].y - (t.y + t.vy * frameDt);
                const float d = std::sqrt(dx*dx + dy*dy);
                if (d < bestD) { bestD = d; best = static_cast<int>(i); }
            }
            if (best >= 0) {
                const float measuredVx = (blobs[best].x - t.x) / frameDt;
                const float measuredVy = (blobs[best].y - t.y) / frameDt;
                t.vx = 0.60f * t.vx + 0.40f * measuredVx;
                t.vy = 0.60f * t.vy + 0.40f * measuredVy;
                t.x = blobs[best].x; t.y = blobs[best].y;
                t.age = std::min(t.age + 1, 100);
                used[best] = true;
            } else {
                t.x += t.vx * frameDt;
                t.y += t.vy * frameDt;
                --t.age;
            }
        }
        for (size_t i = 0; i < blobs.size(); ++i) {
            if (!used[i]) tracks.push_back({blobs[i].x, blobs[i].y, 0.0f, 0.0f, 1});
        }
        tracks.erase(std::remove_if(tracks.begin(), tracks.end(),
            [](const Track& t) {
                return t.age < 0 || t.age > 100 || t.x < -0.1f ||
                       t.x > 1.1f || t.y < -0.1f || t.y > 1.1f;
            }), tracks.end());

        constexpr int directionCount = 48;
        constexpr float horizon = 0.72f;
        constexpr float playerSpeed = 0.72f;
        constexpr float wallMargin = 0.035f;
        const float stationaryRisk = pathDanger(tracks, playerX, playerY,
                                                0.0f, 0.0f, horizon);
        out[2] = clampf(stationaryRisk / 3.0f, 0.0f, 1.0f);
        out[3] = static_cast<float>(tracks.size());

        if (stationaryRisk > 0.10f) {
            lastDangerTime = plannerTime;
            float bestScore = 1.0e30f;
            float bestX = 0.0f, bestY = 0.0f;
            int bestIndex = -1;
            float scores[directionCount];

            for (int i = 0; i < directionCount; ++i) {
                const float angle = 6.28318530718f * i / directionCount;
                const float dx = std::cos(angle), dy = std::sin(angle);
                float score = pathDanger(tracks, playerX, playerY,
                                         dx * playerSpeed, dy * playerSpeed, horizon);
                for (int probe = 1; probe <= 3; ++probe) {
                    const float px = playerX + dx * playerSpeed * 0.25f * probe;
                    const float py = playerY + dy * playerSpeed * 0.25f * probe;
                    if (px < wallMargin || px > 1.0f-wallMargin ||
                        py < wallMargin || py > 1.0f-wallMargin) {
                        score += 1.2f * (4 - probe);
                    }
                }
                if (previousDirection >= 0) {
                    const float dot = dx * previousDodgeX + dy * previousDodgeY;
                    score -= 0.08f * dot;
                }
                scores[i] = score;
                if (score < bestScore) {
                    bestScore = score; bestX = dx; bestY = dy; bestIndex = i;
                }
            }

            // Brief direction lock avoids rapid left/right oscillation.
            if (previousDirection >= 0 && plannerTime < holdUntil &&
                scores[previousDirection] <= bestScore + 0.08f) {
                bestIndex = previousDirection;
                const float angle = 6.28318530718f * bestIndex / directionCount;
                bestX = std::cos(angle); bestY = std::sin(angle);
            } else {
                holdUntil = plannerTime + 0.14f;
            }

            if (bestIndex >= 0 && bestScore < stationaryRisk) {
                out[0] = bestX; out[1] = bestY;
                previousDodgeX = bestX; previousDodgeY = bestY;
                previousDirection = bestIndex;
            }
        } else if (plannerTime - lastDangerTime > 0.12f) {
            previousDodgeX *= 0.65f;
            previousDodgeY *= 0.65f;
            previousDirection = -1;
            if (std::sqrt(previousDodgeX*previousDodgeX +
                          previousDodgeY*previousDodgeY) < 0.08f) {
                previousDodgeX = previousDodgeY = 0.0f;
            }
        }
    }

    jfloatArray arr = env->NewFloatArray(4);
    env->SetFloatArrayRegion(arr, 0, 4, out);
    return arr;
}


extern "C" JNIEXPORT jfloatArray JNICALL
Java_com_dodgeai_NativeEngine_processDetections(JNIEnv* env, jobject,
    jfloatArray centersArray, jfloat playerX, jfloat playerY, jfloat dt) {
    jfloat out[4] = {0, 0, 0, 0};
    if (!centersArray || playerX < 0 || playerX > 1 || playerY < 0 || playerY > 1) {
        jfloatArray arr = env->NewFloatArray(4); env->SetFloatArrayRegion(arr,0,4,out); return arr;
    }
    const jsize n = env->GetArrayLength(centersArray);
    if (n % 2 != 0) { jfloatArray arr = env->NewFloatArray(4); env->SetFloatArrayRegion(arr,0,4,out); return arr; }
    jfloat* data = env->GetFloatArrayElements(centersArray, nullptr);
    if (!data) { jfloatArray arr = env->NewFloatArray(4); env->SetFloatArrayRegion(arr,0,4,out); return arr; }
    std::vector<Blob> blobs;
    for (jsize i=0; i<n; i+=2) {
        if (std::isfinite(data[i]) && std::isfinite(data[i+1]) &&
            data[i] >= 0 && data[i] <= 1 && data[i+1] >= 0 && data[i+1] <= 1)
            blobs.push_back({data[i], data[i+1], 1.0f});
    }
    env->ReleaseFloatArrayElements(centersArray, data, JNI_ABORT);
    {
        std::lock_guard<std::mutex> guard(lock);
        const float frameDt = clampf(dt, 0.005f, 0.12f);
        plannerTime += frameDt;
        std::vector<bool> used(blobs.size(), false);
        for (auto& t : tracks) {
            int best = -1;
            float bestD = 0.12f + std::min(0.10f, std::sqrt(t.vx*t.vx+t.vy*t.vy)*frameDt*2.0f);
            for (size_t i=0; i<blobs.size(); ++i) {
                if (used[i]) continue;
                float dx=blobs[i].x-(t.x+t.vx*frameDt), dy=blobs[i].y-(t.y+t.vy*frameDt);
                float d=std::sqrt(dx*dx+dy*dy);
                if (d<bestD) { bestD=d; best=static_cast<int>(i); }
            }
            if (best>=0) {
                float vx=(blobs[best].x-t.x)/frameDt, vy=(blobs[best].y-t.y)/frameDt;
                t.vx=0.60f*t.vx+0.40f*vx; t.vy=0.60f*t.vy+0.40f*vy;
                t.x=blobs[best].x; t.y=blobs[best].y; t.age=std::min(t.age+1,100); used[best]=true;
            } else { t.x+=t.vx*frameDt; t.y+=t.vy*frameDt; --t.age; }
        }
        for (size_t i=0; i<blobs.size(); ++i) if (!used[i]) tracks.push_back({blobs[i].x,blobs[i].y,0,0,1});
        tracks.erase(std::remove_if(tracks.begin(),tracks.end(),[](const Track& t) {
            return t.age<0 || t.age>100 || t.x<-.1f || t.x>1.1f || t.y<-.1f || t.y>1.1f;
        }),tracks.end());
        constexpr int directions=48; constexpr float horizon=.72f, speed=.72f, margin=.035f;
        const float stationary=pathDanger(tracks,playerX,playerY,0,0,horizon);
        out[2]=clampf(stationary/3.0f,0,1); out[3]=static_cast<float>(tracks.size());
        if (stationary>.10f) {
            lastDangerTime=plannerTime; float bestScore=1.0e30f,bx=0,by=0; int best=-1; float scores[directions];
            for(int i=0;i<directions;++i) {
                float a=6.28318530718f*i/directions, dx=std::cos(a),dy=std::sin(a);
                float score=pathDanger(tracks,playerX,playerY,dx*speed,dy*speed,horizon);
                for(int p=1;p<=3;++p) {
                    float x=playerX+dx*speed*.25f*p,y=playerY+dy*speed*.25f*p;
                    if(x<margin||x>1-margin||y<margin||y>1-margin) score+=1.2f*(4-p);
                }
                if(previousDirection>=0) score-=.08f*(dx*previousDodgeX+dy*previousDodgeY);
                scores[i]=score; if(score<bestScore){bestScore=score;bx=dx;by=dy;best=i;}
            }
            if(previousDirection>=0 && plannerTime<holdUntil && scores[previousDirection]<=bestScore+.08f) {
                best=previousDirection; float a=6.28318530718f*best/directions; bx=std::cos(a); by=std::sin(a);
            } else holdUntil=plannerTime+.14f;
            if(best>=0 && bestScore<stationary) {
                out[0]=bx;out[1]=by;previousDodgeX=bx;previousDodgeY=by;previousDirection=best;
            }
        } else if(plannerTime-lastDangerTime>.12f) {
            previousDodgeX*=.65f;previousDodgeY*=.65f;previousDirection=-1;
            if(std::sqrt(previousDodgeX*previousDodgeX+previousDodgeY*previousDodgeY)<.08f) previousDodgeX=previousDodgeY=0;
        }
    }
    jfloatArray arr=env->NewFloatArray(4); env->SetFloatArrayRegion(arr,0,4,out); return arr;
}

extern "C" JNIEXPORT void JNICALL
Java_com_dodgeai_NativeEngine_reset(JNIEnv*, jobject) {
    std::lock_guard<std::mutex> guard(lock);
    tracks.clear();
    previousDodgeX = previousDodgeY = 0.0f;
    plannerTime = 0.0f;
    lastDangerTime = -1000.0f;
    holdUntil = 0.0f;
    previousDirection = -1;
}
