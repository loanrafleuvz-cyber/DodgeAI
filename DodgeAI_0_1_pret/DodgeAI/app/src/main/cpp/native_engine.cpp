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

    float dodgeX=0,dodgeY=0, threat=0;
    if(playerX>=0 && playerY>=0) {
        // Predict closest approach to player. Current player position must be calibrated.
        for(const auto& t:tracks) {
            float rx=playerX-t.x, ry=playerY-t.y;
            float vv=t.vx*t.vx+t.vy*t.vy;
            if(vv<1e-4f) continue;
            float time=clampf((rx*t.vx+ry*t.vy)/vv,0,0.65f);
            float cx=t.x+t.vx*time, cy=t.y+t.vy*time;
            float dx=playerX-cx, dy=playerY-cy;
            float dist=std::sqrt(dx*dx+dy*dy);
            float risk=clampf((0.095f-dist)/0.095f,0,1);
            if(time<0.03f) risk*=0.5f;
            dodgeX+=dx*risk; dodgeY+=dy*risk; threat=std::max(threat,risk);
        }
    }
    float norm=std::sqrt(dodgeX*dodgeX+dodgeY*dodgeY);
    if(norm>1e-4f){dodgeX/=norm;dodgeY/=norm;}
    // Never select targets or override manual input. Return a bounded correction vector.
    jfloat out[4]={dodgeX,dodgeY,threat,(float)tracks.size()};
    jfloatArray arr=env->NewFloatArray(4); env->SetFloatArrayRegion(arr,0,4,out); return arr;
}

extern "C" JNIEXPORT void JNICALL
Java_com_dodgeai_NativeEngine_reset(JNIEnv*, jobject) {
    std::lock_guard<std::mutex> guard(lock); tracks.clear();
}
