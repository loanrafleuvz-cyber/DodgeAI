#include <jni.h>
#include <algorithm>
#include <cmath>
#include <cstdint>
#include <mutex>
#include <vector>

namespace {
struct Detection { float x, y, w, h; };
struct Track {
    float x=0, y=0, w=0, h=0, vx=0, vy=0;
    int missed=0;
};
std::vector<uint8_t> previous;
int previousW=0, previousH=0, previousStep=0;
std::vector<Track> tracks;
std::mutex engineMutex;

static inline float clampf(float v, float lo, float hi) {
    return std::max(lo, std::min(hi, v));
}
static inline int luminance(const uint8_t* p) {
    return (77 * p[0] + 150 * p[1] + 29 * p[2]) >> 8;
}

std::vector<Detection> detectMotion(const uint8_t* pixels, int width, int height,
                                    int rowStride, int step) {
    const int gw = (width + step - 1) / step;
    const int gh = (height + step - 1) / step;
    std::vector<uint8_t> current(static_cast<size_t>(gw) * gh);
    for (int gy=0; gy<gh; ++gy) {
        const int y = std::min(height-1, gy*step);
        for (int gx=0; gx<gw; ++gx) {
            const int x = std::min(width-1, gx*step);
            current[static_cast<size_t>(gy)*gw+gx] =
                static_cast<uint8_t>(luminance(pixels + static_cast<size_t>(y)*rowStride + x*4));
        }
    }
    if (previousW != gw || previousH != gh || previousStep != step || previous.size()!=current.size()) {
        previous = current; previousW=gw; previousH=gh; previousStep=step;
        return {};
    }

    std::vector<uint8_t> mask(current.size(), 0), seen(current.size(), 0);
    for (size_t i=0; i<current.size(); ++i) {
        const int diff = std::abs(static_cast<int>(current[i])-static_cast<int>(previous[i]));
        mask[i] = diff >= 24 ? 1 : 0;
    }
    previous.swap(current);

    std::vector<Detection> found;
    std::vector<int> queue;
    for (int sy=1; sy<gh-1; ++sy) for (int sx=1; sx<gw-1; ++sx) {
        const int start=sy*gw+sx;
        if (!mask[start] || seen[start]) continue;
        queue.clear(); queue.push_back(start); seen[start]=1;
        int minX=sx,maxX=sx,minY=sy,maxY=sy,count=0;
        for (size_t qi=0; qi<queue.size(); ++qi) {
            const int idx=queue[qi], x=idx%gw, y=idx/gw;
            ++count; minX=std::min(minX,x); maxX=std::max(maxX,x);
            minY=std::min(minY,y); maxY=std::max(maxY,y);
            for (int dy=-1; dy<=1; ++dy) for (int dx=-1; dx<=1; ++dx) {
                if (!dx && !dy) continue;
                const int nx=x+dx, ny=y+dy;
                if (nx<=0 || ny<=0 || nx>=gw-1 || ny>=gh-1) continue;
                const int ni=ny*gw+nx;
                if (mask[ni] && !seen[ni]) { seen[ni]=1; queue.push_back(ni); }
            }
        }
        const int bw=maxX-minX+1, bh=maxY-minY+1;
        if (count < 3 || count > 1100 || bw < 2 || bh < 2) continue;
        if (bw > gw*0.42 || bh > gh*0.42) continue;
        const float x0=static_cast<float>(minX*step)/width;
        const float y0=static_cast<float>(minY*step)/height;
        const float x1=static_cast<float>(std::min(width,(maxX+1)*step))/width;
        const float y1=static_cast<float>(std::min(height,(maxY+1)*step))/height;
        found.push_back({(x0+x1)*0.5f,(y0+y1)*0.5f,x1-x0,y1-y0});
    }

    // Merge nearby fragments from animated sprites into one larger motion region.
    bool changed=true;
    while (changed) {
        changed=false;
        for (size_t i=0; i<found.size() && !changed; ++i) {
            for (size_t j=i+1; j<found.size(); ++j) {
                const auto& a=found[i]; const auto& b=found[j];
                const float dx=std::abs(a.x-b.x), dy=std::abs(a.y-b.y);
                if (dx < (a.w+b.w)*0.5f+0.018f && dy < (a.h+b.h)*0.5f+0.018f) {
                    const float l=std::min(a.x-a.w*0.5f,b.x-b.w*0.5f);
                    const float t=std::min(a.y-a.h*0.5f,b.y-b.h*0.5f);
                    const float r=std::max(a.x+a.w*0.5f,b.x+b.w*0.5f);
                    const float bot=std::max(a.y+a.h*0.5f,b.y+b.h*0.5f);
                    found[i]={(l+r)*0.5f,(t+bot)*0.5f,r-l,bot-t};
                    found.erase(found.begin()+static_cast<long>(j));
                    changed=true; break;
                }
            }
        }
    }
    if (found.size()>70) {
        std::sort(found.begin(),found.end(),[](const Detection&a,const Detection&b){
            return a.w*a.h > b.w*b.h;
        });
        found.resize(70);
    }
    return found;
}

void updateTracks(const std::vector<Detection>& detections, float dt) {
    std::vector<bool> used(detections.size(),false);
    for (auto& t:tracks) {
        int best=-1; float bestD=0.10f;
        const float px=t.x+t.vx*dt, py=t.y+t.vy*dt;
        for (size_t i=0;i<detections.size();++i) {
            if (used[i]) continue;
            const float dx=detections[i].x-px, dy=detections[i].y-py;
            const float d=std::sqrt(dx*dx+dy*dy);
            if (d<bestD) { bestD=d; best=static_cast<int>(i); }
        }
        if (best>=0) {
            const auto& d=detections[best];
            const float measuredX=(d.x-t.x)/dt, measuredY=(d.y-t.y)/dt;
            t.vx=0.55f*t.vx+0.45f*measuredX;
            t.vy=0.55f*t.vy+0.45f*measuredY;
            t.x=d.x; t.y=d.y; t.w=d.w; t.h=d.h; t.missed=0;
            used[best]=true;
        } else {
            ++t.missed;
            t.x=clampf(t.x+t.vx*dt,0.0f,1.0f);
            t.y=clampf(t.y+t.vy*dt,0.0f,1.0f);
        }
    }
    for (size_t i=0;i<detections.size();++i) if (!used[i]) {
        const auto& d=detections[i];
        tracks.push_back({d.x,d.y,d.w,d.h,0,0,0});
    }
    tracks.erase(std::remove_if(tracks.begin(),tracks.end(),
        [](const Track&t){return t.missed>5;}),tracks.end());
    if (tracks.size()>70) tracks.resize(70);
}
}

extern "C" JNIEXPORT jfloatArray JNICALL
Java_com_dodgeai_NativeEngine_processRgba(JNIEnv* env, jobject, jbyteArray input,
    jint width, jint height, jint rowStride, jfloat, jfloat, jfloat, jfloat, jfloat deltaSeconds) {
    std::lock_guard<std::mutex> guard(engineMutex);
    if (width<=0 || height<=0 || rowStride<width*4) {
        jfloatArray empty=env->NewFloatArray(1); jfloat zero=0;
        env->SetFloatArrayRegion(empty,0,1,&zero); return empty;
    }
    jbyte* raw=env->GetByteArrayElements(input,nullptr);
    if (!raw) { jfloatArray empty=env->NewFloatArray(1); jfloat z=0; env->SetFloatArrayRegion(empty,0,1,&z); return empty; }
    const int step=std::max(3,std::max(width,height)/360);
    const auto detections=detectMotion(reinterpret_cast<const uint8_t*>(raw),width,height,rowStride,step);
    env->ReleaseByteArrayElements(input,raw,JNI_ABORT);
    const float dt=clampf(deltaSeconds,0.005f,0.12f);
    updateTracks(detections,dt);

    const int count=static_cast<int>(tracks.size());
    std::vector<jfloat> out(1+count*6,0.0f);
    out[0]=static_cast<float>(count);
    for (int i=0;i<count;++i) {
        const auto& t=tracks[i]; const int k=1+i*6;
        out[k]=t.x; out[k+1]=t.y; out[k+2]=t.w; out[k+3]=t.h;
        out[k+4]=t.vx; out[k+5]=t.vy;
    }
    jfloatArray result=env->NewFloatArray(static_cast<jsize>(out.size()));
    env->SetFloatArrayRegion(result,0,static_cast<jsize>(out.size()),out.data());
    return result;
}

extern "C" JNIEXPORT void JNICALL
Java_com_dodgeai_NativeEngine_reset(JNIEnv*, jobject) {
    std::lock_guard<std::mutex> guard(engineMutex);
    previous.clear(); previousW=previousH=previousStep=0; tracks.clear();
}