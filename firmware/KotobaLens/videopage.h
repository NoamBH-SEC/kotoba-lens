// The clip's video page (port 81): lists the recordings for download, and shows the live view.
// Kept in its own header because the Arduino tools don't read raw strings well in .ino files.
#pragma once

static const char PAGE[] = R"HTML(<!doctype html><html><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>Kotoba Lens videos</title><style>
body{margin:0;background:#000a18;color:#e8eef8;font:15px/1.45 system-ui,sans-serif}main{max-width:720px;margin:auto;padding:20px}
h1{font-size:20px;margin:0 0 4px}p{color:#9aa8bd;margin:4px 0 16px}button,a.b{background:#1b2a44;color:#e8eef8;border:0;border-radius:8px;padding:8px 12px;font:inherit;text-decoration:none;cursor:pointer}
a.b{background:#2f7cf6}.row{display:flex;gap:10px;align-items:center;padding:12px 0;border-top:1px solid #1b2a44}.row div{flex:1}
small{color:#9aa8bd}img{width:100%;border-radius:10px;background:#111;display:none;margin-bottom:12px}.rec{color:#ff6b5e}
</style></head><body><main><h1>Kotoba Lens videos</h1><p id="st">Loading…</p>
<button id="lv">Show live view</button> <img id="live"><div id="list"></div>
<p>Videos are 960×540 AVI files with sound; they play in VLC. In the app, Video → a recording → "Make 720p" gives a 720p MP4 (and optional smoothing to 60 fps).</p></main>
<script>
const k=new URLSearchParams(location.search).get('k'),q='?k='+k;
function sz(b){return b>1e9?(b/1e9).toFixed(2)+' GB':(b/1e6).toFixed(0)+' MB'}
function nm(n){const m=n.match(/^V_(\d+)/);return m?new Date(m[1]*1000).toLocaleString():n}
async function load(){const r=await fetch('/api/list'+q);if(!r.ok){st.textContent='Not allowed: open this page from the app.';return}
const j=await r.json();st.innerHTML=(j.rec?'<span class=rec>● Recording now</span> · ':'')+j.files.length+' videos · '+(j.free>=0?j.free+' MB free':'');
list.innerHTML='';for(const f of j.files){const d=document.createElement('div');d.className='row';
d.innerHTML='<div>'+nm(f.n)+'<br><small>'+f.n+' · '+sz(f.b)+' · '+Math.round(f.s/60*10)/10+' min · '+f.f+' fps</small></div>'+
(f.busy?'<small>recording…</small>':'<a class=b href="/v/'+f.n+q+'" download>Download</a><button>Delete</button>');
const b=d.querySelector('button');if(b)b.onclick=async()=>{if(confirm('Delete '+f.n+'?')){await fetch('/del'+q+'&n='+f.n,{method:'POST'});load()}};list.appendChild(d)}}
lv.onclick=()=>{const on=live.style.display!='block';live.style.display=on?'block':'none';live.src=on?'http://'+location.hostname+':82/stream'+q:'';lv.textContent=on?'Hide live view':'Show live view'};
load();setInterval(load,15000);
</script></body></html>)HTML";
