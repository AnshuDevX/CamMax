package com.anshuabhya.cammax.imaging

internal const val VERTEX = """
attribute vec2 position;
uniform mat4 transform;
uniform mat2 outputAxes;
uniform float flip;
varying highp vec2 coord;
varying highp vec2 pixel;
uniform vec4 region;
void main(){
    gl_Position=vec4(outputAxes*position,0.,1.);
    vec2 uv=position*.5+.5;
    pixel=region.xy+vec2(uv.x,1.-uv.y)*region.zw;
    uv.y=mix(uv.y,1.-uv.y,flip);
    coord=(transform*vec4(uv,0.,1.)).xy;
}
"""

internal fun fragment(external:Boolean) = (if(external)
    "#extension GL_OES_EGL_image_external : require\nuniform lowp samplerExternalOES tex;\n"
    else "uniform lowp sampler2D tex;\n") + """
precision highp float;
varying vec2 coord;
varying vec2 pixel;
uniform vec2 stepUV;
uniform vec4 tone;
uniform vec4 detail;
uniform vec4 face;
uniform float bypass;
uniform vec4 beauty;
uniform vec4 mouth;
uniform vec4 film;
uniform vec4 balance;
uniform vec4 extras;
uniform vec4 secondFace;
uniform vec4 thirdFace;
float luma(vec3 c){return dot(c,vec3(.2126,.7152,.0722));}
vec3 tap(vec2 offset){return texture2D(tex,coord+offset*stepUV).rgb;}
void main(){
    vec3 c=tap(vec2(0.));
    vec3 source=c;
    float y=luma(c);
    vec3 local=.25*(tap(vec2(1.,0.))+tap(vec2(-1.,0.))+tap(vec2(0.,1.))+tap(vec2(0.,-1.)));
    float diff=y-luma(local);
    float edge=1.-smoothstep(.018,.115,length(c-local));
    vec3 wide=local;
    if(detail.w<.5){
        wide=.25*(tap(vec2(3.,3.))+tap(vec2(-3.,3.))+tap(vec2(3.,-3.))+tap(vec2(-3.,-3.)));
    }
    float scene=luma(wide);
    float shadows=1.-smoothstep(.08,.58,scene);
    float skin=smoothstep(-.04,.04,c.r-c.b)*(1.-smoothstep(.23,.45,c.r-c.g));
    float mask=0., eyes=0., lips=0., enamel=0., underEye=0.;
    vec4 regionFace=face;
    float distanceToFace=length(pixel-face.xy)/max(face.z,.001);
    if(secondFace.z>0. && length(pixel-secondFace.xy)/secondFace.z<distanceToFace){
        regionFace=secondFace;
        distanceToFace=length(pixel-secondFace.xy)/secondFace.z;
    }
    if(thirdFace.z>0. && length(pixel-thirdFace.xy)/thirdFace.z<distanceToFace) regionFace=thirdFace;
    if(regionFace.z>0.){
        vec2 p=(pixel-regionFace.xy)/regionFace.z;
        float a=cos(regionFace.w),b=sin(regionFace.w);
        p=vec2(a*p.x+b*p.y,-b*p.x+a*p.y);
        mask=1.-smoothstep(.67,1.,length((p-vec2(0.,.32))/vec2(1.06,1.43)));
        lips=1.-smoothstep(.65,1.,length((p-vec2(0.,.78))/vec2(.54,.28)));
        if(all(equal(regionFace,face)) && mouth.z>.0 && mouth.w>.0) {
            float area=1.-smoothstep(.55,1.,length((p-mouth.xy)/mouth.zw));
            float neutral=(1.-smoothstep(.025,.08,abs(c.r-c.g)))*(1.-smoothstep(.11,.21,abs(c.g-c.b)));
            enamel=area*neutral*smoothstep(.48,.74,y)*smoothstep(.015,.075,c.g-c.b)*beauty.w;
        }
        underEye=1.-smoothstep(.07,.27,length(vec2(abs(p.x)-.5,(p.y-.21)*1.8)));
        eyes=1.-smoothstep(.11,.29,length(vec2(abs(p.x)-.5,p.y*1.65)));
    }
    float cheeks=mask*(1.-eyes)*(1.-lips)*(.64+.36*skin);
    float denoise=min(1.,detail.x+extras.z*shadows*.4)*(.3+.6*shadows)*edge;
    float smoothSkin=cheeks*detail.z*(1.2-.65*beauty.y)*(1.-smoothstep(.03,.17,length(c-local)));
    c=mix(c,mix(local,wide,.28*smoothSkin),min(.78,denoise+.66*smoothSkin));
    float micro=clamp(diff,-.045,.045)*(tone.z+balance.x*balance.w+beauty.z*eyes)*(1.-smoothSkin)*(1.-shadows*.56);
    float contrast=.105*clamp(y-scene,-.15,.15);
    float correction=.23*(.46-scene)+.17*shadows+tone.x+.09*skin+.5*beauty.x*mask+.68*detail.y*cheeks;
    correction+=.24*underEye*(1.-eyes)*beauty.x*shadows;
    correction+=extras.x*cheeks*(.27-.8*smoothstep(.65,.95,y));
    float lift=y*(1.-y)*correction;
    float highlight=smoothstep(.76,1.,max(c.r,max(c.g,c.b)));
    c+=(micro+contrast+lift)*(1.-highlight*.86);
    c+=vec3(.05,.007,-.055)*tone.w*(1.-highlight)*smoothstep(.0,.2,y);
    float sat=mix(tone.y,1.,skin*.36)+.065*cheeks;
    c=mix(vec3(luma(c)),c,sat);
    c.b+=enamel*max(0.,c.g-c.b)*.64;
    c+=enamel*.08*(1.-y);
    float lum=luma(c);
    float mid=clamp(lum*(1.-lum),0.,.25);
    vec3 graded=mix(vec3(lum),c,film.x);
    graded+=mid*(film.y*2.*(lum-.5)+film.w);
    graded+=vec3(.27,.048,-.32)*film.z*mid*(1.-.48*skin);
    graded+=vec3(.24,.04,-.20)*balance.y*mid*(2.*lum-1.);
    graded.g+=balance.z*mid*smoothstep(.015,.25,c.g-c.r);
    c=mix(c,graded,balance.w);
    float peak=max(c.r,max(c.g,c.b));
    if(peak>1.) c=mix(vec3(clamp(luma(c),0.,1.)),c,clamp((1.-luma(c))/max(.001,peak-luma(c)),0.,1.));
    c=mix(source,clamp(c,0.,1.),(1.-bypass)*balance.w);
    if(extras.y==1. && y>.94 && mod(gl_FragCoord.x+gl_FragCoord.y,14.)<6.) c=vec3(.98,.22,.24);
    if(extras.y==2. && abs(diff)>.055) c=vec3(.12,.9,1.);
    if(extras.y==3.) c=y<.08?vec3(.08,.2,.85):y>.94?vec3(1.,.13,.22):y>.40&&y<.52?vec3(.1,.73,.4):vec3(y);
    gl_FragColor=vec4(c,1.);
}
"""
