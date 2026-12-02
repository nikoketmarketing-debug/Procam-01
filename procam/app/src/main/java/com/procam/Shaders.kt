package com.procam

object Shaders {
    const val VERT = """#version 300 es
in vec2 aPos;
uniform mat4 uTex;
out vec2 vUv;
void main(){ vUv=(uTex*vec4(aPos*0.5+0.5,0.0,1.0)).xy; gl_Position=vec4(aPos,0.0,1.0); }
"""

    private const val HEAD = """
precision highp float; precision highp int; precision highp sampler2D; precision highp sampler3D; precision highp usampler2D;
in vec2 vUv; out vec4 oc;
"""

    // Duong cong Log: cac cong thuc cong khai (S-Log3, LogC3 EI800, V-Log) + Flat Log tu xay dung
    private const val LOGF = """
vec3 srgbOetf(vec3 l){ l=clamp(l,0.0,1.0); return mix(l*12.92, 1.055*pow(l,vec3(1.0/2.4))-0.055, step(0.0031308,l)); }
vec3 srgbEotf(vec3 c){ return mix(c/12.92, pow((c+0.055)/1.055,vec3(2.4)), step(0.04045,c)); }
const float L10=2.302585093;
float slog3(float x){ return x>=0.01125 ? (420.0+log((x+0.01)/0.19)/L10*261.5)/1023.0 : (x*(171.2102946929-95.0)/0.01125+95.0)/1023.0; }
float slog3i(float y){ return y>=171.2102946929/1023.0 ? pow(10.0,(y*1023.0-420.0)/261.5)*0.19-0.01 : (y*1023.0-95.0)*0.01125/(171.2102946929-95.0); }
float logc(float x){ return x>0.010591 ? 0.247190*log(5.555556*x+0.052272)/L10+0.385537 : 5.367655*x+0.092809; }
float logci(float y){ return y>5.367655*0.010591+0.092809 ? (pow(10.0,(y-0.385537)/0.247190)-0.052272)/5.555556 : (y-0.092809)/5.367655; }
float vlog(float x){ return x<0.01 ? 5.6*x+0.125 : 0.241514*log(x+0.00873)/L10+0.598206; }
float vlogi(float y){ return y<0.181 ? (y-0.125)/5.6 : pow(10.0,(y-0.598206)/0.241514)-0.00873; }
float flog(float x){ return clamp((log2(max(x,0.0)+0.0005)-log2(0.0005))/14.0,0.0,1.0); }
float flogi(float y){ return 0.0005*exp2(14.0*y)-0.0005; }
vec3 logEnc(int m, vec3 x){
  x=max(x,vec3(0.0));
  if(m==1) return vec3(slog3(x.r),slog3(x.g),slog3(x.b));
  if(m==2) return vec3(logc(x.r),logc(x.g),logc(x.b));
  if(m==3) return vec3(vlog(x.r),vlog(x.g),vlog(x.b));
  return vec3(flog(x.r),flog(x.g),flog(x.b));
}
vec3 logDec(int m, vec3 y){
  if(m==1) return vec3(slog3i(y.r),slog3i(y.g),slog3i(y.b));
  if(m==2) return vec3(logci(y.r),logci(y.g),logci(y.b));
  if(m==3) return vec3(vlogi(y.r),vlogi(y.g),vlogi(y.b));
  return vec3(flogi(y.r),flogi(y.g),flogi(y.b));
}
"""

    private const val GRADE = """
uniform sampler2D uCurve; uniform float uEv; uniform int uLogMode; uniform float uSat;
vec3 grade(vec3 lin){
  lin*=exp2(uEv);
  vec3 c = uLogMode==0 ? srgbOetf(lin) : logEnc(uLogMode, lin);
  c=clamp(c,0.0,1.0);
  float l=dot(c,vec3(0.2126,0.7152,0.0722));
  c=clamp(mix(vec3(l),c,uSat),0.0,1.0);
  float k=255.0/256.0; float o=0.5/256.0;
  return vec3(texture(uCurve,vec2(c.r*k+o,0.5)).r, texture(uCurve,vec2(c.g*k+o,0.5)).g, texture(uCurve,vec2(c.b*k+o,0.5)).b);
}
"""

    // ---------- Pass 1a: RAW Bayer -> demosaic -> WB -> CCM -> tone/log -> curve
    private const val RAW_MAIN = """
uniform highp usampler2D uRaw; uniform sampler2D uShade;
uniform ivec2 uSize; uniform ivec4 uCfa; uniform vec4 uBlack; uniform float uWhite;
uniform vec3 uWb; uniform mat3 uCcm; uniform int uSuper;
ivec2 mirrorP(ivec2 p){
  if(p.x<0)p.x=-p.x; if(p.y<0)p.y=-p.y;
  if(p.x>=uSize.x)p.x=2*(uSize.x-1)-p.x; if(p.y>=uSize.y)p.y=2*(uSize.y-1)-p.y;
  return p;
}
int colAt(ivec2 p){ return uCfa[(p.y&1)*2+(p.x&1)]; }
float rawAt(ivec2 p0){
  ivec2 p=mirrorP(p0);
  int i=(p.y&1)*2+(p.x&1);
  float v=float(texelFetch(uRaw,p,0).r);
  float b=uBlack[i];
  float n=max((v-b)/(uWhite-b),0.0);
  vec4 s=texture(uShade,(vec2(p)+0.5)/vec2(uSize));
  int c=uCfa[i];
  float g=(c==0)?s.r:((c==2)?s.a:(s.g+s.b)*0.5);
  return n*g;
}
vec3 superpix(ivec2 q){
  vec3 s=vec3(0.0); vec3 n=vec3(0.0);
  for(int j=0;j<2;j++) for(int i=0;i<2;i++){
    ivec2 p=q+ivec2(i,j); int c=colAt(p); float v=rawAt(p);
    s[c]+=v; n[c]+=1.0;
  }
  return s/max(n,vec3(1.0));
}
vec3 bilinear(ivec2 p){
  int c=colAt(p); float v=rawAt(p);
  float l=rawAt(p+ivec2(-1,0)), r=rawAt(p+ivec2(1,0)), u=rawAt(p+ivec2(0,-1)), d=rawAt(p+ivec2(0,1));
  vec3 o=vec3(0.0);
  if(c==1){
    o.g=v; int ch=colAt(p+ivec2(1,0)); float hh=(l+r)*0.5; float vv=(u+d)*0.5;
    if(ch==0){o.r=hh;o.b=vv;} else {o.b=hh;o.r=vv;}
  } else {
    float g=(l+r+u+d)*0.25;
    float dg=(rawAt(p+ivec2(-1,-1))+rawAt(p+ivec2(1,-1))+rawAt(p+ivec2(-1,1))+rawAt(p+ivec2(1,1)))*0.25;
    o.g=g; if(c==0){o.r=v;o.b=dg;} else {o.b=v;o.r=dg;}
  }
  return o;
}
void main(){
  vec2 uv=vec2(vUv.x,1.0-vUv.y);
  vec3 cam;
  if(uSuper==1){ ivec2 q=ivec2(uv*vec2(uSize)*0.5)*2; cam=superpix(q); }
  else { ivec2 p=min(ivec2(uv*vec2(uSize)),uSize-ivec2(1)); cam=bilinear(p); }
  vec3 lin=uCcm*(cam*uWb);
  oc=vec4(grade(lin),1.0);
}
"""

    // ---------- Pass 1b: nguon YUV/OES (quay video, may khong co RAW)
    private const val OES_MAIN = """
precision highp samplerExternalOES;
uniform samplerExternalOES uOes; uniform vec3 uRelWb;
void main(){
  vec3 c=texture(uOes,vUv).rgb;
  vec3 lin=srgbEotf(c)*uRelWb;
  oc=vec4(grade(lin),1.0);
}
"""

    // ---------- Pass 2: giai ma log (monitor) -> LUT -> halation/bloom -> vignette -> grain -> overlay
    private const val FX_MAIN = """
uniform sampler2D uSrc; uniform sampler3D uLut;
uniform float uLutMix; uniform float uLutN;
uniform int uLutOn, uDecode, uLogMode, uFx, uOver, uZebra, uPeak, uFalse;
uniform vec2 uTexel; uniform mat2 uRot;
uniform float uGrain, uGrainSize, uHal, uBloom, uVig, uTime, uRad;
float luma(vec3 c){ return dot(c,vec3(0.2126,0.7152,0.0722)); }
vec3 pre(vec2 uv){
  vec3 c=texture(uSrc,uv).rgb;
  if(uDecode==1 && uLogMode>0) c=srgbOetf(logDec(uLogMode,c));
  return c;
}
float hash(vec2 p){ vec3 p3=fract(vec3(p.xyx)*0.1031); p3+=dot(p3,p3.yzx+33.33); return fract((p3.x+p3.y)*p3.z); }
void main(){
  vec2 uv=uRot*(vUv-0.5)+0.5;
  vec3 c=pre(uv);
  if(uFx==1 && (uHal>0.001 || uBloom>0.001)){
    vec3 g=vec3(0.0); float ws=0.0;
    for(int r=1;r<=2;r++){
      float rad=uRad*float(r);
      for(int i=0;i<8;i++){
        float a=6.2831853*float(i)/8.0;
        vec3 s=pre(uv+vec2(cos(a),sin(a))*rad*uTexel);
        g+=max(s-0.72,vec3(0.0))*(r==1?1.0:0.7); ws+=1.0;
      }
    }
    g/=ws;
    c+=g*(uHal*vec3(2.2,0.7,0.25)+vec3(uBloom)*1.5)*2.5;
  }
  if(uLutOn==1){
    vec3 t=clamp(c,0.0,1.0)*((uLutN-1.0)/uLutN)+0.5/uLutN;
    c=mix(c,texture(uLut,t).rgb,uLutMix);
  }
  if(uFx==1){
    vec2 d=vUv-0.5; c*=1.0-uVig*clamp(dot(d,d)*2.2,0.0,1.0);
    float n=hash(floor(gl_FragCoord.xy/uGrainSize)+uTime);
    float l=luma(c);
    c+=(n-0.5)*uGrain*(1.0-0.7*pow(abs(2.0*l-1.0),2.0));
  }
  if(uOver==1){
    float l=luma(c);
    if(uFalse==1){
      vec3 f=vec3(l);
      if(l<0.04) f=vec3(0.45,0.0,0.65); else if(l<0.15) f=vec3(0.0,0.1,0.85);
      else if(l>=0.44&&l<0.52) f=vec3(0.0,0.75,0.0); else if(l>=0.55&&l<0.64) f=vec3(0.95,0.55,0.65);
      else if(l>=0.93&&l<0.98) f=vec3(0.95,0.9,0.0); else if(l>=0.98) f=vec3(0.95,0.0,0.0);
      c=f;
    }
    if(uZebra==1 && l>0.94){ float s=step(0.5,fract((gl_FragCoord.x+gl_FragCoord.y)/18.0)); c=mix(c,vec3(1.0,0.1,0.1),s*0.8); }
    if(uPeak==1){
      vec2 e=uTexel*1.5;
      float gx=luma(pre(uv+vec2(e.x,0.0)))-luma(pre(uv-vec2(e.x,0.0)));
      float gy=luma(pre(uv+vec2(0.0,e.y)))-luma(pre(uv-vec2(0.0,e.y)));
      if(sqrt(gx*gx+gy*gy)>0.13) c=vec3(0.1,1.0,0.2);
    }
  }
  oc=vec4(clamp(c,0.0,1.0),1.0);
}
"""

    val RAW_FS = "#version 300 es\n" + HEAD + LOGF + GRADE + RAW_MAIN
    val OES_FS = "#version 300 es\n#extension GL_OES_EGL_image_external_essl3 : require\n" + HEAD + LOGF + GRADE + OES_MAIN
    val FX_FS = "#version 300 es\n" + HEAD + LOGF + FX_MAIN
}
