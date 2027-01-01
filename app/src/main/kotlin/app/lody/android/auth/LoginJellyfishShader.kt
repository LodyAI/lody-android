package app.lody.android.auth

/**
 * iOS `LoginJellyfishShader` on OpenGL ES 2. [FIELD] ray-marches web's `login-dither-visual.tsx`
 * jellyfish once per character cell; [GLYPHS] sets each cell as a character, or a filled block where
 * the body is dense, with the entrance's frames over it. Row 0 of every texture is the top.
 */
internal object LoginJellyfishShader {
    /** Sparse to dense, in the order the atlas is drawn. */
    const val CHARACTERS = " .:;!toSX%#8"

    const val VERTEX = "attribute vec2 p;void main(){gl_Position=vec4(p,0.,1.);}"

    private const val COMMON = """
precision highp float;
// Samplers default to lowp, too coarse for whole bytes.
precision highp sampler2D;
// smoothstep, which GLSL leaves undefined for reversed edges.
float ss(float a,float b,float x){float k=clamp((x-a)/(b-a),0.,1.);return k*k*(3.-2.*k);}
"""

    // Out, packed into bytes: density / 1.5, fade towards the edges, 1 on the body, and distance down
    // it (-1 crown, 0 rim, 3 tips) as (w + 1.5) / 5.
    const val FIELD = COMMON + """
uniform float t;
uniform vec2 r;
uniform vec2 m;
mat2 rot(float a){float c=cos(a),s=sin(a);return mat2(c,-s,s,c);}
// One stroke: a quick contraction, then a slow release.
float beat(float x){float k=fract(x/2.6);return ss(0.,.3,k)*(1.-ss(.3,1.,k));}
// The body swims up and to the left. LoginJellyfishBuild.place inverts this and the bend in map.
vec3 swim(vec3 p){
  p+=vec3(.6,.2,0.);
  p.xy=rot(.72+.05*sin(t*.6))*p.xy;
  p.y-=.16*beat(t-.35);
  return p;
}
float bell(vec3 p){
  float pu=1.07-.2*beat(t);vec3 q=p;q.xz/=pu;q.y*=pu;
  vec3 e=q*vec3(1.,1.3,1.);
  float d=max((length(e)-1.)/1.3,-(q.y+.05));
  d=max(d,-((length(e-vec3(0.,-.16,0.))-.84)/1.3));
  d+=.025*sin(atan(q.z,q.x)*12.+t*3.)*ss(.25,-.05,q.y);
  return d;
}
// Tentacles are wider than web's: a cell is coarser than their tips.
float tent(vec3 p){
  float d=1e5;
  for(int i=0;i<8;i++){
    float fi=float(i);float a=fi*.785+.3;float y=clamp(-p.y,0.,2.8);
    vec2 o=vec2(cos(a),sin(a))*(.62-y*.08)+vec2(sin(y*2.3-t*2.+fi),cos(y*2.-t*1.6+fi*1.3))*.13*y;
    d=min(d,length(p-vec3(o.x,-y,o.y))-.075*(1.-y/3.6));
  }
  float y=clamp(-p.y,0.,1.8);
  d=min(d,length(p-vec3(sin(y*3.-t*1.5)*.12*y,-y,cos(y*2.5-t*1.3)*.1*y))-.15*(1.-y/2.));
  return d;
}
float map(vec3 p){
  p=swim(p);
  float tail=clamp(-p.y,0.,3.);p.x-=(.07+.03*sin(t*1.2-tail))*tail*tail;
  p.xz=rot((m.x-.5)*1.4+.3*sin(t*.4))*p.xz;
  p.yz=rot(.24+(m.y-.5)*.6)*p.yz;
  // The bell is 15% larger than web's; the tentacles keep their size.
  return min(bell(p/1.15)*1.15,tent(p));
}
void main(){
  vec2 frag=vec2(gl_FragCoord.x,r.y-gl_FragCoord.y);
  vec2 sp=frag/r;
  vec2 uv=(frag-.5*r)/r.y*1.24;
  vec3 ro=vec3(0.,-.95,7.4),rd=normalize(vec3(uv,-1.7));
  float d=0.,hit=0.;
  for(int i=0;i<110;i++){float h=map(ro+rd*d);if(h<.002){hit=1.;break;}d+=h*.6;if(d>13.)break;}
  float L=.01+.035*(1.-sp.y)+.02*sin(sp.x*9.+t*.4+sin(sp.y*7.-t*.3)*2.);
  vec3 p=ro+rd*d;float w=0.;
  if(hit>.5){
    vec2 e=vec2(.003,0.);
    vec3 n=normalize(vec3(map(p+e.xyy)-map(p-e.xyy),map(p+e.yxy)-map(p-e.yxy),map(p+e.yyx)-map(p-e.yyx)));
    float dif=max(dot(n,normalize(vec3(-.5,.8,.6))),0.);
    float rim=pow(1.-max(dot(n,-rd),0.),2.);
    L=.16+.72*dif+.5*rim;
    w=-swim(p).y;
  }
  float fade=clamp((1.-length((sp-vec2(.5,.54))/vec2(.56,.52)))/.54,0.,1.)*ss(0.,.1,1.-sp.y);
  gl_FragColor=vec4(L/1.5,fade,hit,(w+1.5)/5.);
}
"""

    // marks, per cell while building, in bytes: when it was uncovered, its slice's shift, and its
    // frame's treatment, as LoginJellyfishBuild packs them.
    const val GLYPHS = COMMON + """
uniform sampler2D field;
uniform sampler2D atlas;
uniform sampler2D marks;
uniform sampler2D frames;
uniform vec2 size;
uniform vec2 grid;
uniform float cell;
uniform float time;
uniform float age;
uniform float building;
uniform vec3 page;
uniform vec3 ink;
uniform vec3 tentacle;
uniform vec3 tip;
float hash(vec2 p){return fract(sin(dot(p,vec2(12.9898,78.233)))*43758.5453);}
vec4 fieldAt(vec2 c){vec4 s=texture2D(field,(c+.5)/grid);return vec4(s.x*1.5,s.y,s.z,s.w*5.-1.5);}
vec3 markAt(vec2 c){
  vec3 b=floor(texture2D(marks,(c+.5)/grid).xyz*255.+.5);
  return vec3(b.x>254.5?1e5:b.x/200.,b.y-128.,b.z);
}
vec4 glyphs(vec2 px){
  vec2 home=floor(px/cell),c=home,f=fract(px/cell);
  float treatment=0.;
  bool fresh=false,print=false,on=building>.5;
  if(on){
    vec3 mark=markAt(home);treatment=mark.z;
    if(treatment==3.){c=floor(c/2.)*2.;f=fract(px/(cell*2.));}
    c.x=clamp(c.x-mark.y,0.,grid.x-1.);
  }
  vec4 s=fieldAt(c);
  if(on&&s.z<.5&&home!=c){
    // A shifted slice leaves a faint print where it was.
    vec4 was=fieldAt(home);
    if(was.z>.5&&markAt(home).x<age){s=was;c=home;print=true;}
  }
  bool body=s.z>.5;
  float n=hash(c+floor(time*2.5+hash(c)*7.)*.37),scramble=hash(c+floor(age*30.));
  float L=body?s.x+(n-.5)*.16:s.x*2.2*step(.8,n);
  if(on){
    float own=age-markAt(c).x;
    if(!body)L*=step(.6+hash(c+9.)*.4,age);
    else if(own<0.)return vec4(0.);
    else if(own<.06+hash(c+3.)*.08){fresh=true;L=.2+.7*scramble;}
    if(body&&treatment==1.){L=max(L,.62);fresh=true;}
    if(body&&treatment==2.)L=.12+.4*scramble;
    if(print){L=min(L,.22);fresh=true;}
  }
  float k=clamp(floor(L*13.),0.,11.);
  float glyph=texture2D(atlas,vec2((k+f.x)/12.,f.y)).r;
  bool block=body&&L>=.56;
  float shown=block?step(1./cell,min(f.x,f.y))*(1.-glyph):glyph;
  float tone=block?mix(.78,1.,clamp((L-.56)/.25,0.,1.)):mix(.6,1.,clamp(L/.5,0.,1.));
  vec3 color=ink;
  if(body)color=mix(mix(color,tentacle,ss(-.55,.7,s.w)),tip,ss(1.,2.6,s.w));
  if(fresh)color=tentacle;
  return vec4(color,shown*tone*(body?min(1.,s.y*2.6)*ss(0.,9.,grid.x-c.x):s.y*.4));
}
void main(){
  vec2 px=vec2(gl_FragCoord.x,size.y-gl_FragCoord.y),covered=grid*cell;
  vec3 color=page;
  if(px.x<covered.x&&px.y<covered.y){
    vec4 g=glyphs(px);
    color=mix(page,g.rgb,g.a);
    if(building>.5){vec4 o=texture2D(frames,px/covered);color=color*(1.-o.a)+o.rgb;}
  }
  gl_FragColor=vec4(color,1.);
}
"""
}
