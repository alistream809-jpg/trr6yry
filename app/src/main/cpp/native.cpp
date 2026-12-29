#include <jni.h>
#include <cmath>
#include <complex>
#include <algorithm>
#include <cstdio>
#include "lame.h"
typedef std::complex<float> cf;
static const int N=1024,H=512; static const float FS=48000, PI=3.14159265f;
static void fft(cf*a,bool inv){
  for(int i=1,j=0;i<N;i++){int b=N>>1;for(;j&b;b>>=1)j^=b;j^=b;if(i<j)std::swap(a[i],a[j]);}
  for(int l=2;l<=N;l<<=1){cf w=std::polar(1.f,(inv?2:-2)*PI/l);
    for(int i=0;i<N;i+=l){cf c(1,0);for(int k=0;k<l/2;k++){cf u=a[i+k],v=a[i+k+l/2]*c;a[i+k]=u+v;a[i+k+l/2]=u-v;c*=w;}}}
}
struct Biquad{
  float b0=1,b1=0,b2=0,a1=0,a2=0,z1=0,z2=0;
  // t: 0 highpass, 1 peak, 2 low shelf, 3 high shelf
  void set(int t,float f,float db,float q=0.707f){
    float A=powf(10,db/40),w=2*PI*f/FS,c=cosf(w),al=sinf(w)/(2*q),s=2*sqrtf(A)*al,a0;
    if(t==0){a0=1+al;b0=(1+c)/2;b1=-(1+c);b2=b0;a1=-2*c;a2=1-al;}
    else if(t==1){a0=1+al/A;b0=1+al*A;b1=-2*c;b2=1-al*A;a1=-2*c;a2=1-al/A;}
    else{float d=t==2?1:-1;a0=(A+1)+d*(A-1)*c+s;b0=A*((A+1)-d*(A-1)*c+s);b1=d*2*A*((A-1)-d*(A+1)*c);
      b2=A*((A+1)-d*(A-1)*c-s);a1=-d*2*((A-1)+d*(A+1)*c);a2=(A+1)+d*(A-1)*c-s;}
    b0/=a0;b1/=a0;b2/=a0;a1/=a0;a2/=a0;
  }
  float run(float x){float y=b0*x+z1;z1=b1*x-a1*y+z2;z2=b2*x-a2*y;return y;}
};
// p: 0 cancel,1 clarity,2 enhance,3 background,4 keyboard,5 mouse,6 fan,7 gain,8 bass,9 mid,10 treble,11 comp,12 deess
struct Dsp{
  float in[N]={},ola[N]={},noise[N/2+1],gs[N/2+1],sm[N/2+1]={};
  Biquad hp,bass,mid,treb,pres,warm,ess,low;
  float env=0,agc=1,essEnv=0,lowEnv=0; bool first=true;
  Dsp(){for(int i=0;i<=N/2;i++){noise[i]=0;gs[i]=1;}}
  void process(float*x,const float*p){
    cf s[N];
    for(int i=0;i<H;i++){in[i]=in[i+H];in[i+H]=x[i];}
    for(int i=0;i<N;i++)s[i]=in[i]*sinf(PI*i/N);
    fft(s,false);
    float sp=0,np=0,hf=0,hn=0;
    for(int k=0;k<=N/2;k++){
      float pw=std::norm(s[k]); sm[k]=0.6f*sm[k]+0.4f*pw;
      if(first)noise[k]=pw; else if(sm[k]<noise[k])noise[k]=0.9f*noise[k]+0.1f*sm[k]; else noise[k]*=1.003f;
      if(k>=2&&k<22){sp+=pw;np+=noise[k];} if(k>=43){hf+=pw;hn+=noise[k];}
    }
    first=false;
    bool voice=sp>4*np+1e-4f, click=!voice&&hf>6*hn+1e-4f;
    for(int k=0;k<=N/2;k++){
      float amt=std::max(p[0],p[3]); if(k<9)amt=std::max(amt,p[6]);
      float g=std::max(1-0.85f*amt, 1-(0.5f+1.5f*amt)*noise[k]/(sm[k]+1e-9f));
      gs[k]+=(g>gs[k]?0.8f:0.25f)*(g-gs[k]);
      float t=gs[k];
      if(click){ if(k>=32)t*=1-0.8f*p[4]; if(k>=85)t*=1-0.8f*p[5]; }
      s[k]*=t; if(k>0&&k<N/2)s[N-k]=std::conj(s[k]);
    }
    fft(s,true);
    for(int i=0;i<N;i++)ola[i]+=s[i].real()/N*sinf(PI*i/N);
    for(int i=0;i<H;i++){x[i]=ola[i];}
    for(int i=0;i<N;i++)ola[i]=i<H?ola[i+H]:0;
    hp.set(0,70+60*p[6],0); bass.set(2,150,(p[8]-.5f)*18); mid.set(1,1000,(p[9]-.5f)*18,1);
    treb.set(3,5000,(p[10]-.5f)*18); pres.set(1,3200,p[1]*5,1); warm.set(1,220,p[2]*3,1);
    ess.set(0,5500,0); low.set(1,100,0);
    float rms=0; for(int i=0;i<H;i++)rms+=x[i]*x[i]; rms=sqrtf(rms/H);
    float want=(voice&&rms>0.005f)?std::min(3.f,std::max(0.6f,0.12f/rms)):agc;
    agc+=0.03f*(want-agc);
    float gain=powf(10,(p[7]-.5f)*24/20)*(1+p[2]*(agc-1)), ratio=1+4*p[11];
    for(int i=0;i<H;i++){
      float v=warm.run(pres.run(treb.run(mid.run(bass.run(hp.run(x[i]))))));
      // plosive: tame sudden low-frequency bursts
      lowEnv=0.99f*lowEnv+0.01f*fabsf(v); if(lowEnv>0.25f)v*=0.25f/lowEnv;
      float h=ess.run(v); essEnv=std::max(fabsf(h),essEnv*0.995f);
      if(essEnv>0.08f)v-=h*p[12]*(1-0.08f/essEnv);
      float a=fabsf(v); env+=(a>env?0.01f:0.0005f)*(a-env);
      if(env>0.12f)v*=powf(env/0.12f,1/ratio-1);
      v*=gain*(1+p[11]*0.5f);
      if(fabsf(v)>0.8f)v=copysignf(0.8f+0.19f*tanhf((fabsf(v)-0.8f)/0.19f),v);
      x[i]=v;
    }
  }
};
static bool encode(const char*in,const char*out,int kbps){
  FILE*i=fopen(in,"rb"),*o=fopen(out,"wb+"); bool ok=i&&o;
  if(ok){
    fseek(i,44,SEEK_SET); lame_t l=lame_init(); lame_set_in_samplerate(l,48000); lame_set_num_channels(l,1);
    lame_set_mode(l,MONO); lame_set_brate(l,kbps); lame_set_quality(l,2); ok=lame_init_params(l)>=0;
    short pcm[4096]; unsigned char m[16384]; size_t n;
    while(ok&&(n=fread(pcm,2,4096,i))>0){int w=lame_encode_buffer(l,pcm,pcm,n,m,sizeof m); ok=w>=0&&fwrite(m,1,w,o)==(size_t)w;}
    if(ok){int w=lame_encode_flush(l,m,sizeof m); if(w>0)fwrite(m,1,w,o); lame_mp3_tags_fid(l,o);}
    lame_close(l);
  }
  if(i)fclose(i); if(o)fclose(o); return ok;
}
#define F(n) Java_com_voxera_ai_Native_##n
extern "C"{
JNIEXPORT jlong JNICALL F(create)(JNIEnv*,jobject){return (jlong)new Dsp();}
JNIEXPORT void JNICALL F(destroy)(JNIEnv*,jobject,jlong h){delete (Dsp*)h;}
JNIEXPORT void JNICALL F(process)(JNIEnv*e,jobject,jlong h,jshortArray a,jfloatArray pa){
  short s[H]; float x[H],p[13]; e->GetShortArrayRegion(a,0,H,s); e->GetFloatArrayRegion(pa,0,13,p);
  for(int i=0;i<H;i++)x[i]=s[i]/32768.f; ((Dsp*)h)->process(x,p);
  for(int i=0;i<H;i++)s[i]=(short)std::max(-32768.f,std::min(32767.f,x[i]*32767)); e->SetShortArrayRegion(a,0,H,s);
}
JNIEXPORT jboolean JNICALL F(mp3)(JNIEnv*e,jobject,jstring a,jstring b,jint k){
  const char*i=e->GetStringUTFChars(a,0),*o=e->GetStringUTFChars(b,0); bool r=encode(i,o,k);
  e->ReleaseStringUTFChars(a,i); e->ReleaseStringUTFChars(b,o); return r;
}}
