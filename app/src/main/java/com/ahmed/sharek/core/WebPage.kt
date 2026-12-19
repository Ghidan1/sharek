package com.ahmed.sharek.core

/** Browser page served by the phone — the laptop route (and fallback for phones without the app). */
object WebPage {
    val html: String = """
<!DOCTYPE html>
<html lang="ar" dir="rtl">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>شارِك Sharek</title>
<style>
  body{font-family:system-ui,sans-serif;background:#0A192F;color:#E6EDF7;margin:0;padding:20px}
  .card{background:#12263F;border-radius:16px;padding:18px;margin:14px auto;max-width:640px}
  h1{color:#22C55E;margin:0 0 4px;font-size:30px}
  .sub{color:#94A3B8;margin-bottom:8px}
  .file{display:flex;justify-content:space-between;align-items:center;gap:10px;background:#0E2038;
        border-radius:12px;padding:12px;margin:8px 0}
  .name{word-break:break-all;font-weight:600}
  .size{color:#94A3B8;font-size:13px}
  a.dl,button{background:#22C55E;color:#06281A;border:0;border-radius:10px;padding:10px 18px;
        font-weight:700;text-decoration:none;cursor:pointer;font-size:15px;white-space:nowrap}
  button.blue{background:#3B82F6;color:#fff}
  input[type=file],textarea,input[type=text]{width:100%;box-sizing:border-box;background:#0E2038;color:#E6EDF7;
        border:1px solid #1E3A5F;border-radius:10px;padding:12px;margin:8px 0;font-size:15px}
  progress{width:100%;height:18px}
  #status{color:#FBBF24;min-height:22px;margin-top:8px}
  .hidden{display:none}
</style>
</head>
<body>
<div class="card">
  <h1>شارِك</h1>
  <div class="sub" id="device">جارٍ الاتصال…</div>
  <div id="files"></div>
</div>

<div class="card">
  <h3>ابعت ملفات للموبايل</h3>
  <input type="text" id="sender" placeholder="اسمك (اختياري)">
  <input type="file" id="picker" multiple>
  <button class="blue" id="sendBtn">إرسال</button>
  <progress id="bar" class="hidden" value="0" max="100"></progress>
  <div id="status"></div>
</div>

<div class="card">
  <h3>نص أو لينك</h3>
  <div id="phoneText" class="sub"></div>
  <textarea id="text" rows="3" placeholder="اكتب نص أو لينك وابعه للموبايل"></textarea>
  <button id="textBtn">إرسال النص</button>
</div>

<script>
const t = new URLSearchParams(location.search).get('t') || '';
const q = '?t=' + encodeURIComponent(t);
const fmt = n => n<1024? n+' B' : n<1048576? (n/1024).toFixed(1)+' KB' :
  n<1073741824? (n/1048576).toFixed(1)+' MB' : (n/1073741824).toFixed(2)+' GB';
const esc = s => s.replace(/[&<>"']/g, c => ({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[c]));

async function loadInfo(){
  try{
    const r = await fetch('/api/info'+q); const info = await r.json();
    document.getElementById('device').textContent =
      'متصل بـ ' + info.device + (info.mode==='SEND' ? ' — ملفات جاهزة للتنزيل' : ' — جاهز يستقبل منك');
    const box = document.getElementById('files');
    if(!info.files.length){ box.innerHTML = '<div class="sub">لا توجد ملفات معروضة للتنزيل الآن.</div>'; }
    else box.innerHTML = info.files.map(f =>
      '<div class="file"><div><div class="name">'+esc(f.name)+'</div><div class="size">'+fmt(f.size)+'</div></div>' +
      '<a class="dl" href="/download/'+f.id+q+'">تنزيل</a></div>').join('');
  }catch(e){ document.getElementById('device').textContent = 'تعذر الاتصال بالموبايل.'; }
}
async function loadText(){
  try{
    const r = await fetch('/api/text'+q); const d = await r.json();
    document.getElementById('phoneText').textContent = d.text ? ('من الموبايل: ' + d.text) : '';
  }catch(e){}
}
loadInfo(); loadText(); setInterval(loadText, 5000);

const status = m => document.getElementById('status').textContent = m;
document.getElementById('sendBtn').onclick = async () => {
  const files = [...document.getElementById('picker').files];
  if(!files.length){ status('اختار ملفات الأول.'); return; }
  const sender = document.getElementById('sender').value || 'Laptop';
  status('بطلب إذن الاستلام من الموبايل…');
  let offerId;
  try{
    const r = await fetch('/api/offer'+q, {method:'POST', headers:{'Content-Type':'application/json'},
      body: JSON.stringify({sender, files: files.map(f=>({name:f.name, size:f.size}))})});
    offerId = (await r.json()).offerId;
  }catch(e){ status('تعذر إرسال الطلب.'); return; }
  for(let i=0;i<120;i++){
    await new Promise(res=>setTimeout(res,1000));
    try{
      const r = await fetch('/api/offer/'+offerId+q); const d = await r.json();
      if(d.status==='ACCEPTED') break;
      if(d.status==='REJECTED'){ status('الموبايل رفض الاستلام.'); return; }
      if(i===119){ status('مفيش رد من الموبايل.'); return; }
    }catch(e){}
  }
  const form = new FormData();
  files.forEach(f=>form.append('files', f, f.name));
  const bar = document.getElementById('bar'); bar.classList.remove('hidden'); bar.value = 0;
  const xhr = new XMLHttpRequest();
  xhr.open('POST', '/upload'+q+'&offer='+offerId);
  xhr.upload.onprogress = e => { if(e.lengthComputable){ bar.value = e.loaded/e.total*100;
    status('جارٍ الإرسال… ' + Math.round(e.loaded/e.total*100) + '%'); } };
  xhr.onload = () => { status(xhr.status===200 ? 'تم الإرسال بنجاح ✅' : 'حصلت مشكلة في الإرسال.');
    bar.classList.add('hidden'); };
  xhr.onerror = () => { status('انقطع الاتصال أثناء الإرسال.'); bar.classList.add('hidden'); };
  xhr.send(form);
};
document.getElementById('textBtn').onclick = async () => {
  const text = document.getElementById('text').value.trim();
  if(!text) return;
  const sender = document.getElementById('sender').value || 'Laptop';
  await fetch('/api/text'+q, {method:'POST', headers:{'Content-Type':'application/json'},
    body: JSON.stringify({sender, text})});
  document.getElementById('text').value = '';
  status('النص وصل للموبايل ✅');
};
</script>
</body>
</html>
""".trimIndent()
}
