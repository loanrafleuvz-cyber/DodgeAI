#include <jni.h>
#include <algorithm>
#include <cmath>
#include <cstdint>
#include <vector>
#include <deque>
#include <mutex>

namespace {
struct Blob { float x, y, area; };
struct Track { float x, y, vx, vy; int age; };
std::vector<Track> tracks;
std::mutex lock;
float previousDodgeX = 0.0f, previousDodgeY = 0.0f;
float clampf(float v, float lo, float hi) { return std::max(lo, std::min(hi, v)); }

// Initial generic bright/saturated projectile candidate detector.
// It deliberately does not claim semantic recognition: thresholds must be tuned
// against the user's actual game footage.
std::vector<Blob> detect(const uint8_t* p, int w, int h, int stride) {
    const int step = 3;
    std::vector<uint8_t> mask((w/step + 1) * (h/step + 1), 0);
    int mw = w/step + 1, mh = h/step + 1;
    for (int gy=1; gy<mh-1; ++gy) for (int gx=1; gx<mw-1; ++gx) {
        int x=gx*step, y=gy*step;
        const uint8_t* q=p+y*stride+x*4;
        int r=q[0], g=q[1], b=q[2];
        int hi=std::max({r,g,b}), lo=std::min({r,g,b});
        bool colorful=(hi>145 && hi-lo>55);
        mask[gy*mw+gx]=colorful?1:0;
    }
    std::vector<Blob> blobs;
    std::vector<uint8_t> seen(mask.size(),0);
    for (int sy=1; sy<mh-1; ++sy) for (int sx=1; sx<mw-1; ++sx) {
        int start=sy*mw+sx;
        if (!mask[start] || seen[start]) continue;
        std::vector<int> todo{start}; seen[start]=1;
        float sumx=0,sumy=0; int n=0;
        for (size_t k=0;k<todo.size();++k) {
            int idx=todo[k], x=idx%mw, y=idx/mw;
            sumx+=x; sumy+=y; n++;
            for(int dy=-1;dy<=1;++dy) for(int dx=-1;dx<=1;++dx) {
                int nx=x+dx, ny=y+dy, ni=ny*mw+nx;
                if(nx>0&&ny>0&&nx<mw-1&&ny<mh-1&&mask[ni]&&!seen[ni]) {
                    seen[ni]=1; todo.push_back(ni);
                }
            }
        }
        if(n>=2 && n<=120) blobs.push_back({sumx/n*step/w, sumy/n*step/h, (float)n});
    }
    return blobs;
}
}

extern "C" JNIEXPORT jfloatArray JNICALL
Java_com_dodgeai_NativeEngine_processRgba(JNIEnv* env, jobject,
    jbyteArray input, jint width, jint height, jint rowStride,
    jfloat playerX, jfloat playerY, jfloat manualX, jfloat manualY, jfloat dt) {
    jsize len=env->GetArrayLength(input);
    jbyte* raw=env->GetByteArrayElements(input,nullptr);
    auto blobs=detect(reinterpret_cast<uint8_t*>(raw),width,height,rowStride);
    env->ReleaseByteArrayElements(input,raw,JNI_ABORT);

    std::lock_guard<std::mutex> guard(lock);
    // Associate detections with recent tracks by nearest-neighbour matching.
    std::vector<bool> used(blobs.size(),false);
    for(auto& t:tracks) {
        int best=-1; float bestD=0.035f;
        for(size_t i=0;i<blobs.size();++i) if(!used[i]) {
            float dx=blobs[i].x-t.x, dy=blobs[i].y-t.y;
            float d=std::sqrt(dx*dx+dy*dy);
            if(d<bestD){bestD=d;best=(int)i;}
        }
        if(best>=0) {
            float nvx=(blobs[best].x-t.x)/std::max(0.005f,dt);
            float nvy=(blobs[best].y-t.y)/std::max(0.005f,dt);
            t.vx=0.55f*t.vx+0.45f*nvx; t.vy=0.55f*t.vy+0.45f*nvy;
            t.x=blobs[best].x; t.y=blobs[best].y; t.age++; used[best]=true;
        } else t.age--;
    }
    for(size_t i=0;i<blobs.size();++i) if(!used[i])
        tracks.push_back({blobs[i].x,blobs[i].y,0,0,1});
    tracks.erase(std::remove_if(tracks.begin(),tracks.end(),[](const Track& t){return t.age<0||t.age>90;}),tracks.end());

    float dodgeX=0.0f, dodgeY=0.0f, threat=0.0f;
    if(playerX>=0.0f && playerY>=0.0f) {
        // REvengeBS-inspired planner: score 48 candidate directions over a short
        // prediction horizon. All coordinates and velocities are normalized.
        constexpr int directionCount = 48;
        constexpr int sampleCount = 9;
        constexpr float horizon = 0.72f;
        constexpr float playerSpeed = 0.72f; // normalized screen units / second
        constexpr float safetyMargin = 0.085f;
        constexpr float wallMargin = 0.035f;
        auto dangerAt = [&](float px, float py, float time) {
            float danger = 0.0f;
            for (const auto& t : tracks) {
                if (t.age < 2) continue; // avoid reacting to one-frame color noise
                float tx = t.x + t.vx * time;
                float ty = t.y + t.vy * time;
                float dx = px - tx, dy = py - ty;
                float dist = std::sqrt(dx*dx + dy*dy);
                float risk = clampf((safetyMargin - dist) / safetyMargin, 0.0f, 1.0f);
                // Smooth near-miss penalty helps prefer wider escape corridors.
                float near = std::exp(-(dist*dist) / (2.0f*safetyMargin*safetyMargin));
                danger += risk*risk*2.0f + near*0.12f;
            }
            return danger;
        };

        float stationaryRisk = 0.0f;
        for (int k=1; k<=sampleCount; ++k) {
            float time = horizon * (float)k / (float)sampleCount;
            stationaryRisk += dangerAt(playerX, playerY, time);
        }
        threat = clampf(stationaryRisk / (float)sampleCount, 0.0f, 1.0f);

        if (threat > 0.035f) {
            float bestScore = 1.0e30f;
            float bestX = 0.0f, bestY = 0.0f;
            for (int i=0; i<directionCount; ++i) {
                float angle = 6.28318530718f * (float)i / (float)directionCount;
                float dx = std::cos(angle), dy = std::sin(angle);
                float score = 0.0f;
                for (int k=1; k<=sampleCount; ++k) {
                    float time = horizon * (float)k / (float)sampleCount;
                    float px = playerX + dx * playerSpeed * time;
                    float py = playerY + dy * playerSpeed * time;
                    score += dangerAt(px, py, time) * (0.65f + 0.35f*(float)k/(float)sampleCount);
                    if (px < wallMargin || px > 1.0f-wallMargin ||
                        py < wallMargin || py > 1.0f-wallMargin) {
                        score += 1.8f; // walls / screen boundary block this escape
                    }
                }
                // Small continuity reward prevents frame-to-frame direction flicker.
                score -= 0.10f * (dx*previousDodgeX + dy*previousDodgeY);
                if (score < bestScore) {
                    bestScore = score; bestX = dx; bestY = dy;
                }
            }
            dodgeX = bestX; dodgeY = bestY;
            previousDodgeX = dodgeX; previousDodgeY = dodgeY;
        } else {
            // Release the dodge direction gradually when the predicted danger clears.
            previousDodgeX *= 0.72f;
            previousDodgeY *= 0.72f;
            if (std::sqrt(previousDodgeX*previousDodgeX + previousDodgeY*previousDodgeY) < 0.08f) {
                previousDodgeX = previousDodgeY = 0.0f;
            }
        }
    }
    // Output remains a recommendation vector; this prototype does not inject touch input.
    jfloat out[4]={dodgeX,dodgeY,threat,(float)tracks.size()};
    jfloatArray arr=env->NewFloatArray(4); env->SetFloatArrayRegion(arr,0,4,out); return arr;
}

extern "C" JNIEXPORT void JNICALL
Java_com_dodgeai_NativeEngine_reset(JNIEnv*, jobject) {
    std::lock_guard<std::mutex> guard(lock); tracks.clear(); previousDodgeX = previousDodgeY = 0.0f;
}
