{
'use strict';
const $ = id => document.getElementById(id);
const CORES = [['Azul','#1E6FD9'],['Vermelho','#D7263D'],['Verde','#1F9D55'],['Amarelo','#E8B10E'],['Laranja','#F27F1B'],['Roxo','#7B3FC4'],['Branco','#E9EEF2'],['Preto','#2A2F36']];
const PRE = 8, POS = 3; // segundos antes e depois de cada lance no corte
const QUAL = {
  alta:   { w:1920, h:1080, fps:60, bps:16e6 },
  padrao: { w:1920, h:1080, fps:30, bps:12e6 },
  leve:   { w:1280, h:720,  fps:30, bps:4.5e6 }
};
const LS = 'saque.v1';

/* ---------- dados ---------- */
let estado;
try { estado = JSON.parse(localStorage.getItem(LS)) || null; } catch { estado = null; }
if (!estado || !Array.isArray(estado.jogos)) estado = { jogos: [], prefs: {} };
estado.prefs = estado.prefs || {};
// 1.2.3: o normal passa a ser 1080p a 30 quadros (mais luz por quadro = imagem mais limpa em ginásio)
if (!estado.prefs.v123) { if (estado.prefs.qual === 'alta') estado.prefs.qual = 'padrao'; estado.prefs.v123 = true; try { localStorage.setItem(LS, JSON.stringify(estado)); } catch {} }
function salvar() {
  try { localStorage.setItem(LS, JSON.stringify(estado)); }
  catch { toast('Não deu para salvar a lista de lances'); }
}

const temOPFS = !!(navigator.storage && navigator.storage.getDirectory && window.Worker &&
  window.FileSystemFileHandle && 'createSyncAccessHandle' in FileSystemFileHandle.prototype);
const memVideos = new Map(); // reserva quando o navegador não tem OPFS

/* ---------- utilidades ---------- */
const pad = n => String(n).padStart(2, '0');
function fmt(s) {
  s = Math.max(0, Math.floor(s || 0));
  const h = Math.floor(s / 3600), m = Math.floor(s % 3600 / 60), x = s % 60;
  return h ? `${h}:${pad(m)}:${pad(x)}` : `${pad(m)}:${pad(x)}`;
}
const esc = v => String(v ?? '').replace(/[&<>"']/g, c => ({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[c]));
const slug = s => String(s).normalize('NFD').replace(/[̀-ͯ]/g,'').replace(/[^\w]+/g,'-').replace(/^-|-$/g,'').toLowerCase() || 'jogo';
const mb = b => b > 1e9 ? (b/1e9).toFixed(1).replace('.',',') + ' GB' : Math.round(b/1e6) + ' MB';
function dataCurta(iso) { const d = new Date(iso); return `${pad(d.getDate())}/${pad(d.getMonth()+1)} ${pad(d.getHours())}:${pad(d.getMinutes())}`; }

let toastT;
function toast(msg) {
  const t = $('toast');
  t.textContent = msg; t.classList.add('on');
  clearTimeout(toastT); toastT = setTimeout(() => t.classList.remove('on'), 1800);
  if (!document.getElementById('grav').classList.contains('ativa')) avisoLeve(msg);
}
function avisoLeve(msg) {
  let el = $('toastHome');
  if (!el) { el = document.createElement('div'); el.id = 'toastHome'; el.className = 'toast'; el.style.position = 'fixed'; document.body.appendChild(el); }
  el.textContent = msg; el.classList.add('on');
  setTimeout(() => el.classList.remove('on'), 2200);
}
function confirmar(txt, sim = 'Confirmar', nao = 'Cancelar') {
  return new Promise(res => {
    $('dlgTxt').textContent = txt; $('dlgSim').textContent = sim; $('dlgNao').textContent = nao; $('dlg').hidden = false;
    const fim = v => { $('dlg').hidden = true; $('dlgSim').onclick = $('dlgNao').onclick = null; res(v); };
    $('dlgSim').onclick = () => fim(true); $('dlgNao').onclick = () => fim(false);
    $('dlgSim').focus();
  });
}
function mostrar(id) {
  document.querySelectorAll('.tela').forEach(t => t.classList.toggle('ativa', t.id === id));
  window.scrollTo(0, 0);
}
const espera = ms => new Promise(res => setTimeout(res, ms));
function baixar(blob, nome) {
  const u = URL.createObjectURL(blob), a = document.createElement('a');
  a.href = u; a.download = nome; document.body.appendChild(a); a.click(); a.remove();
  setTimeout(() => URL.revokeObjectURL(u), 60000);
}

/* ---------- arquivos de vídeo ---------- */
async function pastaJogos() {
  const root = await navigator.storage.getDirectory();
  return root.getDirectoryHandle('jogos', { create: true });
}
async function arquivo(nome) {
  if (memVideos.has(nome)) return memVideos.get(nome);
  if (!temOPFS) throw new Error('vídeo não encontrado');
  const fh = await (await pastaJogos()).getFileHandle(nome);
  return fh.getFile();
}
async function apagarArquivo(nome) {
  memVideos.delete(nome);
  if (!temOPFS) return;
  try { await (await pastaJogos()).removeEntry(nome); } catch {}
}

function criarEscritor(ctx) {
  const w = new Worker('writer.js');
  let seq = 0; const pend = new Map();
  w.onmessage = e => {
    const { id, ok, err, bytes } = e.data;
    if (bytes != null && ctx) ctx.parte.bytes = bytes;
    const p = pend.get(id);
    if (p) { pend.delete(id); ok ? p.res(e.data) : p.rej(new Error(err)); }
  };
  return {
    call(op, extra = {}, transfer = []) {
      const id = ++seq;
      return new Promise((res, rej) => { pend.set(id, { res, rej }); w.postMessage({ id, op, ...extra }, transfer); });
    },
    fim() { w.terminate(); }
  };
}

/* ---------- tela inicial ---------- */
const escolha = { casa: estado.prefs.corCasa || CORES[0][1], vis: estado.prefs.corVis || CORES[1][1] };
function montarCores() {
  document.querySelectorAll('.cores').forEach(box => {
    const alvo = box.dataset.alvo;
    box.innerHTML = CORES.map(([n, c]) =>
      `<button type="button" style="background:${c}" aria-label="${n}" aria-pressed="${escolha[alvo] === c}" data-c="${c}"></button>`).join('');
    box.onclick = e => {
      const b = e.target.closest('button'); if (!b) return;
      escolha[alvo] = b.dataset.c; montarCores();
    };
  });
}
function iniciarHome() {
  const p = estado.prefs, hoje = new Date();
  $('fNome').value = `Jogo ${pad(hoje.getDate())}/${pad(hoje.getMonth()+1)}`;
  $('fCasa').value = p.casa || 'Meu time';
  $('fVis').value = p.vis || 'Adversário';
  $('fAtleta').value = p.atleta || '';
  $('fNum').value = p.num || '';
  $('fAtleta').placeholder = 'Nome do atleta';
  if (p.qual) { const r = document.querySelector(`input[name=qual][value=${p.qual}]`); if (r) r.checked = true; }
  if (p.formato != null) { const r = document.querySelector(`input[name=formato][value="${p.formato}"]`); if (r) r.checked = true; }
  if (p.som === false) $('fSom').checked = false;
  if (p.papel) { const r = document.querySelector(`input[name=papel][value=${p.papel}]`); if (r) r.checked = true; }
  ajustarPapel();
  $('dica').hidden = !!p.dicaVista;
  montarCores(); listarJogos(); mostrarEspaco();
}
$('dicaOk').onclick = () => { estado.prefs.dicaVista = true; salvar(); $('dica').hidden = true; };

async function mostrarEspaco() {
  if (!navigator.storage || !navigator.storage.estimate) return;
  try {
    const { quota = 0, usage = 0 } = await navigator.storage.estimate();
    const q = QUAL[document.querySelector('input[name=qual]:checked').value];
    const min = Math.floor((quota - usage) * 8 / (q.bps + 128000) / 60);
    $('espaco').textContent = min > 0
      ? `Cabem cerca de ${min >= 120 ? Math.floor(min/60) + ' horas' : min + ' minutos'} de vídeo nesta qualidade.`
      : 'O celular está quase sem espaço. Apague jogos antigos antes de gravar.';
  } catch {}
}
document.querySelectorAll('input[name=qual]').forEach(r => r.onchange = mostrarEspaco);
const papelEscolhido = () => (document.querySelector('input[name=papel]:checked') || {}).value || 'unico';
function ajustarPapel() {
  const pp = papelEscolhido();
  $('novo').classList.toggle('form-extra', pp === 'extra');
  $('notaPapel').hidden = pp === 'unico';
}
document.querySelectorAll('input[name=papel]').forEach(r => r.onchange = ajustarPapel);

function resumoPlacar(j) {
  if (j.formato == 0) return `Treino · ${j.pts[0]} × ${j.pts[1]}`;
  const parc = j.parciais.length ? ` (${j.parciais.join(', ')})` : '';
  return `${j.sets[0]} × ${j.sets[1]} em sets${parc}`;
}
function listarJogos() {
  const js = [...estado.jogos].reverse();
  $('semJogos').hidden = js.length > 0;
  $('jogos').innerHTML = js.map(j => {
    const lances = j.eventos.filter(e => e.tipo === 'lance').length;
    const bytes = j.partes.reduce((a, p) => a + (p.bytes || 0), 0);
    return `<li><div class="j-info"><b>${esc(j.nome)}</b><small>${dataCurta(j.criado)} · ${j.papel === 'extra' ? 'Câmera extra' : esc(j.times[0].nome) + ' × ' + esc(j.times[1].nome)} · ${lances} lance${lances === 1 ? '' : 's'}${bytes ? ' · ' + mb(bytes) : ''}</small></div><button data-id="${esc(j.id)}">Ver</button></li>`;
  }).join('');
}
$('jogos').onclick = e => {
  const b = e.target.closest('button[data-id]'); if (!b) return;
  const j = estado.jogos.find(x => x.id === b.dataset.id); if (j) abrirRevisao(j);
};

$('novo').onsubmit = async e => {
  e.preventDefault();
  const v = id => $(id).value.trim();
  const p = estado.prefs;
  Object.assign(p, {
    casa: v('fCasa') || 'Time A', vis: v('fVis') || 'Time B', atleta: v('fAtleta'), num: v('fNum'),
    corCasa: escolha.casa, corVis: escolha.vis,
    qual: document.querySelector('input[name=qual]:checked').value,
    formato: +document.querySelector('input[name=formato]:checked').value,
    som: $('fSom').checked, papel: papelEscolhido()
  });
  const extra = p.papel === 'extra';
  jogo = {
    id: 'j' + Date.now().toString(36),
    nome: v('fNome') || 'Jogo', criado: new Date().toISOString(),
    times: [{ nome: p.casa, cor: p.corCasa }, { nome: p.vis, cor: p.corVis }],
    atleta: !extra && p.atleta ? (p.atleta + (p.num ? ' ' + p.num : '')) : '',
    formato: extra ? 0 : p.formato, qualidade: p.qual, som: p.som, papel: p.papel,
    pts: [0, 0], sets: [0, 0], setAtual: 1, parciais: [], partes: [], eventos: []
  };
  estado.jogos.push(jogo);
  salvar();
  if (navigator.storage && navigator.storage.persist) navigator.storage.persist().catch(() => {});
  telaCheia();
  entrarGravacao();
};

/* ---------- gravação ---------- */
let jogo = null, stream = null, track = null;
let recState = 'parado', tick = null, wakeLock = null, hist = [], lados = false;
let ignorarFimSet = -1, lentes = [], lenteIdx = 0, principalIdx = -1, escolhendo = false, zoomEscolhido = null, avisoQuadros = false, ultimoPonto = -1e9;
const gEl = $('grav');

function telaCheia() {
  const d = document.documentElement;
  if (d.requestFullscreen && !document.fullscreenElement) {
    d.requestFullscreen({ navigationUI: 'hide' })
      .then(() => screen.orientation && screen.orientation.lock && screen.orientation.lock('landscape'))
      .catch(() => {});
  }
}
async function manterTela() {
  try { if ('wakeLock' in navigator && !wakeLock) { wakeLock = await navigator.wakeLock.request('screen'); wakeLock.addEventListener('release', () => { wakeLock = null; }); } } catch {}
}
function soltarTela() { try { wakeLock && wakeLock.release(); } catch {} wakeLock = null; }

async function entrarGravacao() {
  hist = []; lados = false; ignorarFimSet = -1; cur = null; pendenteRetomar = false; zoomEscolhido = null; avisoQuadros = false;
  mostrar('grav'); setRec('parado'); renderPlacar();
  clearTimeout(toastT); $('toast').classList.remove('on'); $('toast').textContent = '';
  history.pushState({ t: 'grav' }, '');
  $('btAtleta').textContent = jogo.atleta || 'Destaque';
  $('btAtleta').hidden = !jogo.atleta;
  const pp = jogo.papel || 'unico';
  gEl.classList.toggle('extra', pp === 'extra');
  $('camExtra').hidden = pp !== 'extra';
  $('btSinc').hidden = pp === 'unico';
  $('palma').hidden = true;
  manterTela();
  await abrirCameraInicial();
  vigiarBateria();
}

function avisar(msg) { $('aviso').textContent = msg; $('aviso').hidden = !msg; }

async function abrirCamera(deviceId) {
  pararStream();
  avisar('');
  if (!navigator.mediaDevices || !navigator.mediaDevices.getUserMedia) {
    avisar('Este navegador não deixa usar a câmera. Abra o app no Chrome.'); return;
  }
  const q = QUAL[jogo.qualidade];
  const qual = deviceId ? { deviceId: { exact: deviceId } } : { facingMode: { ideal: 'environment' } };
  // primeiro exige a resolução cheia (nitidez vale mais que quadros); se o celular não der, aceita o que tiver
  const tentativas = [
    { ...qual, width: { min: q.w, ideal: q.w }, height: { min: q.h, ideal: q.h }, frameRate: { ideal: q.fps } },
    { ...qual, width: { min: q.h, ideal: q.w }, height: { min: q.h, ideal: q.h }, frameRate: { ideal: q.fps } },
    { ...qual, width: { ideal: q.w }, height: { ideal: q.h }, aspectRatio: { ideal: 16 / 9 }, frameRate: { ideal: q.fps } }
  ];
  try {
    stream = await pedirCamera(tentativas);
  } catch (e) {
    avisar(e.name === 'NotAllowedError'
      ? 'O app não tem permissão para usar a câmera. Toque no cadeado ao lado do endereço, permita Câmera e Microfone e abra de novo.'
      : e.name === 'NotFoundError' || e.name === 'OverconstrainedError'
        ? 'Não achei uma câmera neste aparelho. Abra o app no Chrome do celular.'
        : 'Não consegui abrir a câmera. Feche outros apps que usam a câmera e tente de novo.');
    return;
  }
  track = stream.getVideoTracks()[0];
  $('preview').srcObject = stream;
  track.addEventListener('ended', interrompido);
  await ajustarImagem();
  // zoom digital deixa a imagem borrada: sem escolha da pessoa, fica no 1× da lente
  if (zoomEscolhido != null) await aplicarZoom(zoomEscolhido).catch(() => {});
  else {
    try {
      const zc = (track.getCapabilities ? track.getCapabilities() : {}).zoom, z = track.getSettings().zoom;
      if (zc && z != null) { const um = Math.min(Math.max(1, zc.min), zc.max); if (Math.abs(z - um) > .05) await aplicarZoom(um); }
    } catch {}
  }
  mostrarInfoCamera();
  if (!escolhendo) avisarQualidade();
  montarZoom();
}
function avisarQualidade() {
  if (avisoQuadros || !track) return;
  const q = QUAL[jogo.qualidade], cam = descreverCamera(), menor = Math.min(cam.w, cam.h);
  if (menor && menor < q.h * 0.9) { avisoQuadros = true; toast(`Este celular abriu a câmera só em ${menor}p`); }
  else if (jogo.qualidade === 'alta' && cam.fps && cam.fps < 50) { avisoQuadros = true; toast(`Câmera em ${menor}p a ${cam.fps} quadros: nitidez cheia, sem câmera lenta`); }
}
// lentes traseiras em ordem; no Samsung a "camera2 0" é a principal, as outras são grande-angular e zoom
async function listarLentes() {
  try {
    const devs = (await navigator.mediaDevices.enumerateDevices()).filter(d => d.kind === 'videoinput' && d.label);
    const num = d => { const m = d.label.match(/camera2?\s*(\d+)/i); return m ? +m[1] : 99; };
    return devs.filter(d => !/front|frontal|user/i.test(d.label) && /back|tras|rear|environment/i.test(d.label))
      .sort((a, b) => num(a) - num(b));
  } catch { return []; }
}
function idAtual() { return track && track.getSettings ? track.getSettings().deviceId : undefined; }
// abre a câmera, descobre as lentes e fica na lente principal (ou na que a pessoa escolheu antes)
async function abrirCameraInicial() {
  escolhendo = true;
  try {
    await abrirCamera();
    if (!stream) return;
    lentes = await listarLentes();
    if (lentes.length < 2) { lentes = []; lenteIdx = 0; principalIdx = -1; return; }
    principalIdx = await acharPrincipal();
    const salva = estado.prefs.lente ? lentes.findIndex(d => d.label === estado.prefs.lente) : -1;
    lenteIdx = salva >= 0 ? salva : principalIdx;
    if (idAtual() !== lentes[lenteIdx].deviceId) await abrirCamera(lentes[lenteIdx].deviceId);
    if (!stream) { lenteIdx = 0; await abrirCamera(lentes[0].deviceId); }
  } finally {
    escolhendo = false;
    if (stream) { mostrarInfoCamera(); avisarQualidade(); montarZoom(); }
  }
}
// a principal é a primeira traseira com foco automático (a grande-angular costuma ter foco fixo)
async function acharPrincipal() {
  const temFoco = () => { const c = track && track.getCapabilities ? track.getCapabilities() : {}; return !c.focusMode || c.focusMode.includes('continuous'); };
  for (let i = 0; i < lentes.length && i < 4; i++) {
    if (idAtual() !== lentes[i].deviceId) await abrirCamera(lentes[i].deviceId);
    if (stream && temFoco()) return i;
  }
  return 0;
}
async function pedirCamera(tentativas) {
  let erro;
  for (const video of tentativas) {
    try { return await navigator.mediaDevices.getUserMedia({ video, audio: !!jogo.som }); }
    catch (e) {
      erro = e;
      if (e.name === 'NotAllowedError') throw e;
      if (e.name === 'OverconstrainedError') continue;
      if (jogo.som) {
        try {
          const s = await navigator.mediaDevices.getUserMedia({ video, audio: false });
          toast('Microfone indisponível: gravando sem som'); return s;
        } catch (e2) { erro = e2; if (e2.name === 'NotAllowedError') throw e2; }
      }
    }
  }
  throw erro;
}
// foco, exposição e branco automáticos contínuos, sem mexer na resolução já escolhida
async function ajustarImagem() {
  try {
    const c = track.getCapabilities ? track.getCapabilities() : {}, adv = {};
    ['focusMode', 'exposureMode', 'whiteBalanceMode'].forEach(k => { if (c[k] && c[k].includes('continuous')) adv[k] = 'continuous'; });
    if (Object.keys(adv).length) await track.applyConstraints({ ...track.getConstraints(), advanced: [adv] });
  } catch {}
}
function nomeLente(label) {
  if (!label) return 'câmera';
  if (/front|frontal|user/i.test(label)) return 'câmera da frente';
  if (lentes.length > 1 && principalIdx >= 0 && lentes[principalIdx] && lentes[principalIdx].label === label) return 'lente principal';
  const n = label.match(/camera2?\s*(\d+)/i);
  return 'câmera traseira' + (n ? ' ' + n[1] : '');
}
function descreverCamera() {
  const s = track && track.getSettings ? track.getSettings() : {};
  return { w: s.width || 0, h: s.height || 0, fps: Math.round(s.frameRate || 0), lente: nomeLente(track && track.label), zoom: s.zoom };
}
function mostrarInfoCamera() {
  const c = descreverCamera();
  $('info').textContent = `${c.w && c.h ? c.w + '×' + c.h : '?'} · ${c.fps || '?'} quadros · ${c.lente}${c.zoom && Math.abs(c.zoom - 1) > .05 ? ' · zoom ' + String(+c.zoom.toFixed(1)).replace('.', ',') + '×' : ''}`;
  return c;
}
function pararStream() {
  if (stream) stream.getTracks().forEach(t => { t.removeEventListener('ended', interrompido); t.stop(); });
  stream = null; track = null;
}

function montarZoom() {
  const box = $('zoom'); let html = '';
  const caps = track && track.getCapabilities ? track.getCapabilities() : {};
  if (caps.zoom && caps.zoom.max > caps.zoom.min) {
    const atual = (track.getSettings().zoom) || 1;
    const vals = [caps.zoom.min, 1, 2, 3, 5].filter(z => z >= caps.zoom.min && z <= caps.zoom.max);
    [...new Set(vals.map(z => +z.toFixed(1)))].forEach(z => {
      html += `<button data-z="${z}" aria-pressed="${Math.abs(atual - z) < .05}">${String(z).replace('.', ',')}×</button>`;
    });
  }
  if (lentes.length > 1 && recState === 'parado') html += `<button data-lente="1">Trocar câmera</button>`;
  box.innerHTML = html;
}
$('zoom').onclick = async e => {
  const b = e.target.closest('button'); if (!b) return;
  if (b.dataset.lente) {
    lenteIdx = (lenteIdx + 1) % lentes.length;
    zoomEscolhido = null; avisoQuadros = false;
    await abrirCamera(lentes[lenteIdx].deviceId);
    estado.prefs.lente = lentes[lenteIdx].label; salvar();
    toast(`${descreverCamera().lente[0].toUpperCase() + descreverCamera().lente.slice(1)} (${lenteIdx + 1} de ${lentes.length})`);
    return;
  }
  try {
    await aplicarZoom(+b.dataset.z);
    zoomEscolhido = +b.dataset.z;
    box_pressed(b);
  } catch { toast('Este celular não deixou mudar o zoom'); }
};
async function aplicarZoom(z) {
  if (!track) throw new Error('sem câmera');
  const base = track.getConstraints ? track.getConstraints() : {};
  try { await track.applyConstraints({ ...base, advanced: [{ zoom: z }] }); }
  catch { await track.applyConstraints({ ...base, zoom: z }); }
  mostrarInfoCamera();
}
function box_pressed(b) { b.parentNode.querySelectorAll('[data-z]').forEach(x => x.setAttribute('aria-pressed', x === b)); }

function escolherMime(audio) {
  const l = audio
    ? ['video/mp4;codecs=avc1,mp4a.40.2', 'video/mp4;codecs=avc1.64002A,mp4a.40.2', 'video/mp4', 'video/webm;codecs=vp9,opus', 'video/webm;codecs=vp8,opus', 'video/webm']
    : ['video/mp4;codecs=avc1', 'video/mp4;codecs=avc1.64002A', 'video/mp4', 'video/webm;codecs=vp9', 'video/webm;codecs=vp8', 'video/webm'];
  return l.find(m => MediaRecorder.isTypeSupported(m)) || '';
}

/* cada parte do vídeo tem o seu gravador e o seu arquivo */
const fechamentos = new Set();
let cur = null, girando = false, ultimoEspaco = 0, avisoBateria = false, bateria = null;
const PARTE_MAX = 30 * 60; // corta uma parte nova a cada 30 min, além de a cada set

function tempoAtual() {
  if (!cur) return 0;
  return cur.acumulado + (recState === 'gravando' ? (performance.now() - cur.inicio) / 1000 : 0);
}
function idxParte() { return cur ? jogo.partes.indexOf(cur.parte) + 1 : jogo.partes.length; }

function setRec(s) {
  recState = s;
  gEl.classList.toggle('gravando', s === 'gravando');
  gEl.classList.toggle('pausado', s === 'pausado');
  $('btRec').textContent = s === 'gravando' ? 'Pausar' : s === 'pausado' ? 'Continuar' : 'Gravar';
  $('btLance').disabled = $('btAtleta').disabled = s === 'parado';
  clearInterval(tick);
  if (s === 'gravando') tick = setInterval(vigiar, 500);
  atualizarRelogio();
  if (track) montarZoom();
}
function atualizarRelogio() {
  const n = jogo ? jogo.partes.length : 0;
  $('tempo').textContent = fmt(tempoAtual()) + (n > 1 && cur ? ` · P${idxParte()}` : '');
}
function vigiar() {
  atualizarRelogio();
  const t = tempoAtual();
  if (recState === 'gravando' && t > PARTE_MAX &&
      (performance.now() - ultimoPonto < 4000 || t > PARTE_MAX + 600)) girarParte();
  const agora = Date.now();
  if (agora - ultimoEspaco > 30000) { ultimoEspaco = agora; checarEspaco(); }
}
async function espacoLivre() {
  try { const { quota = 0, usage = 0 } = await navigator.storage.estimate(); return quota - usage; } catch { return Infinity; }
}
async function checarEspaco() {
  if (!navigator.storage || !navigator.storage.estimate) return;
  const livre = await espacoLivre();
  if (recState === 'parado') return;
  if (livre < 150e6) {
    await pararTudo();
    avisar('O espaço do celular acabou. O vídeo até aqui está salvo. Apague jogos antigos para gravar mais.');
  } else if (livre < 600e6) {
    avisar(`Pouco espaço: cabem só uns ${Math.max(1, Math.floor(livre * 8 / QUAL[jogo.qualidade].bps / 60))} minutos.`);
  }
}
async function vigiarBateria() {
  try {
    if (!bateria && navigator.getBattery) {
      bateria = await navigator.getBattery();
      bateria.addEventListener('levelchange', vigiarBateria);
      bateria.addEventListener('chargingchange', vigiarBateria);
    }
    if (!bateria) return;
    const pct = Math.round(bateria.level * 100);
    $('bat').textContent = `${bateria.charging ? '⚡' : ''}${pct}%`;
    $('bat').classList.toggle('baixa', pct <= 20 && !bateria.charging);
    if (pct <= 15 && !bateria.charging && !avisoBateria && recState !== 'parado') {
      avisoBateria = true; toast(`Bateria em ${pct}%. Ligue o carregador.`); vibrar([80, 60, 80]);
    }
  } catch {}
}

async function novaParte() {
  if (!stream) { await abrirCamera(lentes[lenteIdx] && lentes[lenteIdx].deviceId); if (!stream) return null; }
  if (!window.MediaRecorder) { avisar('Este navegador não grava vídeo. Abra o app no Chrome.'); return null; }
  const audio = stream.getAudioTracks().length > 0;
  const mime = escolherMime(audio);
  const ext = mime.includes('mp4') ? 'mp4' : 'webm';
  const q = QUAL[jogo.qualidade];
  const parte = { arquivo: `${jogo.id}-p${jogo.partes.length + 1}-${Date.now().toString(36)}.${ext}`, mime: (mime || 'video/webm').split(';')[0], dur: 0, bytes: 0, fechada: false, set: jogo.setAtual };
  const ctx = { parte, rec: null, w: null, fila: Promise.resolve(), mem: [], falhou: false, acumulado: 0, inicio: performance.now() };
  if (temOPFS) {
    try { ctx.w = criarEscritor(ctx); await ctx.w.call('open', { name: parte.arquivo }); }
    catch { if (ctx.w) ctx.w.fim(); ctx.w = null; }
  }
  if (!ctx.w) toast('Este navegador guarda o vídeo só na memória: salve antes de fechar');
  try { ctx.rec = new MediaRecorder(stream, { mimeType: mime || undefined, videoBitsPerSecond: q.bps, audioBitsPerSecond: 128000 }); }
  catch { ctx.rec = new MediaRecorder(stream); }
  ctx.rec.ondataavailable = ev => { if (ev.data && ev.data.size) guardarPedaco(ctx, ev.data); };
  ctx.rec.onerror = () => { if (cur === ctx) retomarDepoisDeQueda(); };
  try { ctx.rec.start(1000); }
  catch {
    if (ctx.w) { ctx.w.fim(); ctx.w = null; }
    avisar('O celular não deixou gravar agora. Feche outros apps que usam a câmera e toque em Gravar.');
    return null;
  }
  ctx.inicio = performance.now();
  parte.trechos = [{ t: 0, hora: Date.now() }];
  { const c = descreverCamera(); parte.camera = { w: c.w, h: c.h, fps: c.fps, lente: c.lente }; } // hora real do começo, para juntar com o outro celular
  jogo.partes.push(parte); salvar();
  return ctx;
}
function guardarPedaco(ctx, blob) {
  if (!ctx.w) { ctx.mem.push(blob); ctx.parte.bytes += blob.size; return; }
  ctx.fila = ctx.fila.then(async () => {
    const buf = await blob.arrayBuffer();
    await ctx.w.call('write', { buf }, [buf]);
  }).catch(err => {
    if (ctx.falhou) return; ctx.falhou = true;
    avisar(/espa|quota/i.test(err.message) ? 'O celular ficou sem espaço. O vídeo até aqui está salvo.' : 'Problema ao salvar o vídeo. O que já foi gravado está salvo.');
    if (cur === ctx) pararTudo();
  });
}
async function fecharParte(ctx, dur) {
  if (!ctx || ctx.fechando) return; ctx.fechando = true;
  const r = ctx.rec;
  if (r && r.state !== 'inactive') {
    const parou = new Promise(res => r.addEventListener('stop', res, { once: true }));
    try { r.stop(); } catch {}
    await Promise.race([parou, new Promise(res => setTimeout(res, 4000))]);
  }
  await ctx.fila;
  ctx.parte.dur = dur;
  if (ctx.w) { try { await ctx.w.call('close'); } catch {} ctx.w.fim(); ctx.w = null; }
  else { const b = new Blob(ctx.mem, { type: ctx.parte.mime }); memVideos.set(ctx.parte.arquivo, b); ctx.parte.bytes = b.size; ctx.mem = []; }
  ctx.parte.fechada = true;
  salvar();
}
async function comecarGravacao() {
  const livre = await espacoLivre();
  if (livre < 300e6) { avisar('O celular está quase sem espaço. Apague jogos antigos antes de gravar.'); return; }
  const ctx = await novaParte(); if (!ctx) return;
  cur = ctx; avisoBateria = false;
  setRec('gravando'); avisar('');
  if ((jogo.papel || 'unico') !== 'unico' && !jogo.eventos.some(e => e.tipo === 'palma')) pedirPalma();
  if (jogo.partes.length > 1) toast(`Gravando a parte ${jogo.partes.length}`);
  vigiarBateria();
}
// troca de arquivo: para o gravador antigo e abre o novo logo em seguida (fração de segundo).
// Dois gravadores ao mesmo tempo podem falhar em celulares com só um codificador de vídeo.
async function girarParte() {
  if (!cur || girando || recState === 'parado') return;
  girando = true;
  try {
    const velho = cur, dur = tempoAtual(), pausado = recState === 'pausado';
    const r = velho.rec;
    if (r && r.state !== 'inactive') {
      const parou = new Promise(res => r.addEventListener('stop', res, { once: true }));
      try { r.stop(); } catch {}
      await Promise.race([parou, espera(3000)]);
    }
    const p = fecharParte(velho, dur); fechamentos.add(p); p.finally(() => fechamentos.delete(p));
    const novo = await novaParte();
    if (cur !== velho || recState === 'parado') { if (novo) await fecharParte(novo, 0); return; }
    if (!novo) {
      cur = null; setRec('parado');
      avisar('A gravação parou. O vídeo até aqui está salvo. Toque em Gravar para continuar.');
      return;
    }
    if (pausado) { try { novo.rec.pause(); } catch {} }
    novo.inicio = performance.now();
    cur = novo;
    atualizarRelogio();
  } finally { girando = false; }
}
async function pararTudo() {
  while (girando) await espera(100);
  if (!cur) { setRec('parado'); return; }
  const ctx = cur, dur = tempoAtual();
  cur = null; setRec('parado');
  await fecharParte(ctx, dur);
}

// se o celular fechou a câmera (tela desligou, ligação, outro app), salva o que tem e volta a gravar sozinho
let retomando = false;
async function retomarDepoisDeQueda() {
  if (retomando || recState === 'parado' || !gEl.classList.contains('ativa')) return;
  retomando = true;
  const estava = recState;
  try {
    await pararTudo();
    pararStream();
    if (document.visibilityState !== 'visible') { pendenteRetomar = estava === 'gravando'; return; }
    await abrirCamera(lentes[lenteIdx] && lentes[lenteIdx].deviceId);
    if (stream && estava === 'gravando') { await comecarGravacao(); toast('A gravação voltou numa nova parte'); }
    else avisar('A câmera foi fechada. O vídeo até aqui está salvo. Toque em Gravar para continuar.');
  } finally { retomando = false; }
}
let pendenteRetomar = false;
function interrompido() { retomarDepoisDeQueda(); }

document.addEventListener('visibilitychange', async () => {
  if (!gEl.classList.contains('ativa')) return;
  if (document.visibilityState !== 'visible') {
    // a câmera para quando o app sai da tela: fecha a parte já, para o vídeo e os lances não ficarem fora de tempo
    if (recState !== 'parado' && !retomando) {
      pendenteRetomar = recState === 'gravando';
      const fim = pararTudo(); pararStream();
      fechamentos.add(fim); fim.finally(() => fechamentos.delete(fim));
      if (!pendenteRetomar) avisar('O vídeo até aqui está salvo. Toque em Gravar para continuar.');
    }
    return;
  }
  manterTela();
  const caiu = !track || track.readyState === 'ended' || track.muted;
  if (recState !== 'parado' && caiu) { await retomarDepoisDeQueda(); return; }
  if (recState === 'parado' && (!track || track.readyState === 'ended')) {
    await abrirCamera(lentes[lenteIdx] && lentes[lenteIdx].deviceId);
    if (pendenteRetomar && stream) { pendenteRetomar = false; await comecarGravacao(); toast('A gravação voltou numa nova parte'); }
  }
});
window.addEventListener('beforeunload', e => { if (recState !== 'parado') { e.preventDefault(); e.returnValue = ''; } });
window.addEventListener('pagehide', () => { if (cur && cur.w) cur.w.call('close').catch(() => {}); });
window.addEventListener('popstate', () => {
  if (gEl.classList.contains('ativa')) { history.pushState({ t: 'grav' }, ''); sair(); }
});

$('btRec').onclick = async () => {
  telaCheia(); manterTela();
  if (recState === 'parado') { avisar(''); await comecarGravacao(); }
  else if (recState === 'gravando') {
    cur.acumulado = tempoAtual(); try { cur.rec.pause(); } catch {}
    setRec('pausado'); registrar('pausa');
  } else {
    try { cur.rec.resume(); } catch {}
    cur.inicio = performance.now(); setRec('gravando'); avisar('');
    (cur.parte.trechos = cur.parte.trechos || []).push({ t: +cur.acumulado.toFixed(2), hora: Date.now() }); salvar();
  }
};

let saindo = false;
async function sair(semPerguntar) {
  if (saindo) return;
  saindo = true;
  try {
    const algo = jogo.partes.length || jogo.eventos.length;
    if (algo && semPerguntar !== true && !(await confirmar('Encerrar o jogo? O vídeo e os lances ficam salvos neste celular.', 'Encerrar'))) return;
    await pararTudo();
    await Promise.all([...fechamentos]);
    pararStream(); soltarTela(); clearInterval(tick); pendenteRetomar = false;
    if (document.fullscreenElement) document.exitFullscreen().catch(() => {});
    try { screen.orientation.unlock(); } catch {}
    $('fimSet').hidden = true; avisar('');
    if (!algo) { estado.jogos = estado.jogos.filter(j => j !== jogo); salvar(); mostrar('home'); listarJogos(); mostrarEspaco(); history.back(); return; }
    jogo.fim = new Date().toISOString(); salvar();
    history.back();
    abrirRevisao(jogo);
  } finally { saindo = false; }
}
$('btSair').onclick = sair;


/* ---------- dois celulares: palma para acertar os vídeos ---------- */
let palmaT;
function pedirPalma() {
  $('palma').hidden = false;
  clearTimeout(palmaT); palmaT = setTimeout(() => { $('palma').hidden = true; }, 60000);
}
$('btPalma').onclick = () => {
  $('palma').hidden = true; clearTimeout(palmaT);
  if (recState === 'parado') { toast('Comece a gravar antes da palma'); return; }
  const ev = registrar('palma');
  hist.push({ ev });
  vibrar(40); toast(`Palma marcada em ${fmt(ev.t)}`);
};
$('btPalmaPular').onclick = () => { $('palma').hidden = true; clearTimeout(palmaT); };
$('btSinc').onclick = () => {
  if (recState === 'parado') { toast('Comece a gravar antes da palma'); return; }
  pedirPalma();
};

/* ---------- placar e lances ---------- */
function registrar(tipo, extra = {}) {
  const ev = {
    tipo, parte: idxParte(), t: +tempoAtual().toFixed(2),
    set: jogo.setAtual, placar: `${jogo.pts[0]}x${jogo.pts[1]}`, quando: new Date().toISOString(), ...extra
  };
  if (recState === 'parado') ev.semVideo = true;
  jogo.eventos.push(ev); salvar();
  return ev;
}
const foto = () => ({ pts: [...jogo.pts], sets: [...jogo.sets], setAtual: jogo.setAtual, parciais: [...jogo.parciais], lados });
function vibrar(ms) { try { navigator.vibrate && navigator.vibrate(ms); } catch {} }
function piscar(el) { el.classList.remove('flash'); void el.offsetWidth; el.classList.add('flash'); }

const ultimoToque = [-1e9, -1e9];
function ponto(time) {
  const agora = performance.now();
  if (agora - ultimoToque[time] < 700) return; // toque duplo sem querer
  ultimoToque[time] = agora; ultimoPonto = agora;
  const snap = foto();
  jogo.pts[time]++;
  const ev = registrar('ponto', { time, placar: `${jogo.pts[0]}x${jogo.pts[1]}` });
  hist.push({ snap, ev });
  vibrar(25); renderPlacar(); verificarSet();
}
function lance(atleta) {
  const ev = registrar('lance', { atleta: !!atleta });
  hist.push({ ev });
  vibrar(40);
  const n = jogo.eventos.filter(e => e.tipo === 'lance').length;
  toast(`${atleta ? 'Lance de ' + jogo.atleta : 'Lance'} marcado em ${fmt(ev.t)} (${n})`);
}
$('btLance').onclick = e => { piscar(e.currentTarget); lance(false); };
$('btAtleta').onclick = e => { piscar(e.currentTarget); lance(true); };
$('zonaA').onclick = e => { piscar(e.currentTarget); ponto(lados ? 1 : 0); };
$('zonaB').onclick = e => { piscar(e.currentTarget); ponto(lados ? 0 : 1); };
$('btTrocar').onclick = () => { lados = !lados; renderPlacar(); toast('Lados trocados'); };
$('btDesfazer').onclick = () => {
  const h = hist.pop();
  if (!h) { toast('Nada para desfazer'); return; }
  const i = jogo.eventos.indexOf(h.ev); if (i >= 0) jogo.eventos.splice(i, 1);
  if (h.snap) { Object.assign(jogo, { pts: h.snap.pts, sets: h.snap.sets, setAtual: h.snap.setAtual, parciais: h.snap.parciais }); lados = h.snap.lados; }
  salvar(); renderPlacar(); verificarSet();
  toast(h.ev.tipo === 'lance' ? 'Lance desmarcado' : h.ev.tipo === 'set' ? 'Set reaberto' : h.ev.tipo === 'palma' ? 'Palma desmarcada' : 'Ponto desfeito');
};

function verificarSet() {
  const f = +jogo.formato, [a, b] = jogo.pts, total = a + b;
  if (!f || total === ignorarFimSet) { $('fimSet').hidden = true; return; }
  const alvo = jogo.setAtual >= f ? 15 : 25;
  const fim = Math.max(a, b) >= alvo && Math.abs(a - b) >= 2;
  $('fimSet').hidden = !fim;
  if (fim) $('fimSetTxt').textContent = `${jogo.times[a > b ? 0 : 1].nome} fechou o ${jogo.setAtual}º set, ${Math.max(a,b)} a ${Math.min(a,b)}?`;
}
$('btContinuarSet').onclick = () => { ignorarFimSet = jogo.pts[0] + jogo.pts[1]; $('fimSet').hidden = true; };
$('btFecharSet').onclick = () => {
  const snap = foto(), [a, b] = jogo.pts, w = a > b ? 0 : 1;
  jogo.parciais.push(`${a}x${b}`);
  jogo.sets[w]++;
  const ev = registrar('set', { time: w, placar: `${a}x${b}` });
  hist.push({ snap, ev });
  jogo.pts = [0, 0]; jogo.setAtual++;
  lados = !lados; ignorarFimSet = -1;
  salvar(); renderPlacar(); $('fimSet').hidden = true;
  const f = +jogo.formato;
  if (jogo.sets[w] >= Math.ceil(f / 2)) {
    toast(`Fim de jogo: ${jogo.times[w].nome} venceu`);
    setTimeout(async () => {
      if (await confirmar(`Fim de jogo: ${jogo.times[w].nome} venceu ${jogo.sets[w]} a ${jogo.sets[1 - w]}. Parar a gravação e ver os lances?`, 'Ver os lances', 'Seguir gravando')) sair(true);
    }, 600);
  } else {
    girarParte();
    toast('Set fechado, lados trocados');
  }
};

function renderPlacar() {
  if (!jogo) return;
  const e = lados ? 1 : 0, d = lados ? 0 : 1, t = jogo.times;
  gEl.style.setProperty('--corA', t[e].cor); gEl.style.setProperty('--corB', t[d].cor);
  $('pNomeA').textContent = t[e].nome; $('pNomeB').textContent = t[d].nome;
  $('zNomeA').textContent = t[e].nome; $('zNomeB').textContent = t[d].nome;
  $('zonaA').setAttribute('aria-label', `Ponto para ${t[e].nome}`); $('zonaB').setAttribute('aria-label', `Ponto para ${t[d].nome}`);
  $('pPtsA').textContent = jogo.pts[e]; $('pPtsB').textContent = jogo.pts[d];
  $('pSetsA').textContent = jogo.sets[e]; $('pSetsB').textContent = jogo.sets[d];
  const semSets = +jogo.formato === 0;
  $('pSetsA').hidden = $('pSetsB').hidden = semSets;
  // texto escuro sobre cores claras
  [['pPtsA', t[e].cor], ['pPtsB', t[d].cor]].forEach(([id, c]) => { $(id).style.color = claro(c) ? '#10161d' : '#fff'; });
  [['zonaA', t[e].cor], ['zonaB', t[d].cor]].forEach(([id, c]) => { $(id).style.color = claro(c) ? '#10161d' : '#fff'; });
}
function claro(hex) { const n = parseInt(hex.slice(1), 16); return ((n >> 16) * 299 + (n >> 8 & 255) * 587 + (n & 255) * 114) / 1000 > 160; }

/* ---------- revisão ---------- */
let rJogo = null, rParte = 1, urlAtual = null, filtro = 'lance', seq = null, carregando = false;
function nomeTime(j, i) { return j.times[i] ? j.times[i].nome : ''; }
function rotulo(j, e) {
  if (e.tipo === 'lance') return e.atleta ? `Lance de ${j.atleta || 'destaque'}` : 'Lance';
  if (e.tipo === 'ponto') return `Ponto ${nomeTime(j, e.time)}`;
  if (e.tipo === 'set') return `Fim do ${e.set}º set, ${e.placar}`;
  if (e.tipo === 'pausa') return 'Pausa';
  if (e.tipo === 'palma') return 'Palma (acerto dos dois celulares)';
  return e.tipo;
}
async function abrirRevisao(j) {
  rJogo = j; rParte = 1; seq = null;
  mostrar('rev');
  $('rNome').textContent = j.nome;
  $('rPlacar').textContent = j.papel === 'extra'
    ? `Câmera extra · ${dataCurta(j.criado)}`
    : `${j.times[0].nome} × ${j.times[1].nome} · ${resumoPlacar(j)}`;
  $('fAtletaBt').hidden = !j.atleta;
  $('fAtletaBt').textContent = j.atleta ? `De ${j.atleta.split(' ')[0]}` : 'Do atleta';
  rotularPartes();
  const semVideo = !j.partes.length;
  $('rNota').hidden = semVideo;
  ['btLances', 'btSalvar', 'btCompart'].forEach(id => $(id).disabled = semVideo);
  renderEventos();
  await carregarParte(1);
}
function rotularPartes() {
  const j = rJogo;
  $('rPartes').innerHTML = j.partes.length > 1
    ? j.partes.map((p, i) => `<button data-p="${i + 1}" aria-pressed="${i + 1 === rParte}">Parte ${i + 1}${+j.formato && p.set ? ` · ${p.set}º set` : ''}${p.dur ? ' · ' + fmt(p.dur) : ''}</button>`).join('') : '';
}
async function carregarParte(n) {
  carregando = true;
  try { await carregarParte_(n); } finally { carregando = false; }
}
async function carregarParte_(n) {
  rParte = n;
  document.querySelectorAll('#rPartes button').forEach(b => b.setAttribute('aria-pressed', +b.dataset.p === n));
  if (urlAtual) { URL.revokeObjectURL(urlAtual); urlAtual = null; }
  const p = rJogo.partes[n - 1];
  const pl = $('player');
  if (!p) { pl.removeAttribute('src'); pl.load(); return; }
  try {
    const f = await arquivo(p.arquivo);
    urlAtual = URL.createObjectURL(f);
    pl.src = urlAtual;
    await new Promise(res => { pl.onloadedmetadata = res; pl.onerror = res; setTimeout(res, 3000); });
    if (!isFinite(pl.duration)) {
      await new Promise(res => { pl.ondurationchange = () => { if (isFinite(pl.duration)) res(); }; pl.currentTime = 1e101; setTimeout(res, 4000); });
      pl.ondurationchange = null; pl.currentTime = 0;
    }
    if (!p.dur && isFinite(pl.duration)) { p.dur = pl.duration; salvar(); rotularPartes(); }
    mostrarComoGravou(p, pl);
  } catch {
    pl.removeAttribute('src'); pl.load();
    toast('O vídeo desta parte não está mais no celular');
  }
}
function mostrarComoGravou(p, pl) {
  const w = pl.videoWidth || (p.camera && p.camera.w), h = pl.videoHeight || (p.camera && p.camera.h);
  const partes = [];
  if (w && h) partes.push(`${w}×${h}`);
  if (p.camera && p.camera.fps) partes.push(`${p.camera.fps} quadros`);
  if (p.bytes && p.dur) partes.push(`${(p.bytes * 8 / p.dur / 1e6).toFixed(1).replace('.', ',')} Mbps`);
  if (p.camera && p.camera.lente) partes.push(p.camera.lente);
  $('rCam').textContent = partes.length ? 'Gravado em ' + partes.join(' · ') : '';
  $('rCam').hidden = !partes.length;
}
$('rPartes').onclick = e => { const b = e.target.closest('button'); if (b) { seq = null; carregarParte(+b.dataset.p); } };

function eventosFiltrados() {
  return rJogo.eventos.filter(e =>
    filtro === 'tudo' ? e.tipo !== 'pausa' : filtro === 'atleta' ? e.tipo === 'lance' && e.atleta : e.tipo === 'lance');
}
function renderEventos() {
  const evs = eventosFiltrados();
  $('eventos').innerHTML = evs.length ? evs.map(e => {
    const i = rJogo.eventos.indexOf(e);
    const parteTxt = rJogo.partes.length > 1 && e.parte ? ` · parte ${e.parte}` : '';
    const setTxt = +rJogo.formato ? ` · ${e.set}º set` : '';
    return `<li><button class="ir" data-i="${i}"><span class="t">${e.semVideo ? '--:--' : fmt(e.t)}</span><span><span class="tipo">${e.atleta ? '<span class="estrela">★</span> ' : ''}${esc(rotulo(rJogo, e))}</span><small>Placar ${esc(e.placar)}${setTxt}${parteTxt}</small></span></button>${e.tipo === 'lance' ? `<button class="del" data-del="${i}" aria-label="Apagar lance">✕</button>` : ''}</li>`;
  }).join('') : `<li class="vazio" style="padding:12px 0">${filtro === 'tudo' ? 'Nada marcado neste jogo.' : 'Nenhum lance marcado. Use o botão Lance durante a gravação.'}</li>`;
}
document.querySelector('.filtro').onclick = e => {
  const b = e.target.closest('button'); if (!b) return;
  filtro = b.dataset.f;
  document.querySelectorAll('.filtro button').forEach(x => x.classList.toggle('on', x === b));
  renderEventos();
};
async function irPara(e) {
  if (e.semVideo || !e.parte) { toast('Esse lance foi marcado sem gravação'); return; }
  if (e.parte !== rParte) await carregarParte(e.parte);
  const pl = $('player');
  carregando = true;
  pl.currentTime = Math.max(0, e.t - PRE);
  setTimeout(() => { carregando = false; }, 300);
  pl.play().catch(() => {});
}
$('eventos').onclick = async e => {
  const d = e.target.closest('[data-del]');
  if (d) {
    if (!(await confirmar('Apagar este lance da lista? O vídeo continua igual.', 'Apagar'))) return;
    rJogo.eventos.splice(+d.dataset.del, 1); salvar(); renderEventos(); return;
  }
  const b = e.target.closest('[data-i]'); if (!b) return;
  seq = null; irPara(rJogo.eventos[+b.dataset.i]);
};

$('btLances').onclick = async () => {
  const lista = rJogo.eventos.filter(e => e.tipo === 'lance' && !e.semVideo && e.parte && (filtro !== 'atleta' || e.atleta));
  if (!lista.length) { toast('Nenhum lance com vídeo para mostrar'); return; }
  seq = { lista, i: 0 };
  await tocarSeq();
};
async function tocarSeq() {
  if (!seq) return;
  const e = seq.lista[seq.i];
  avisoLeve(`Lance ${seq.i + 1} de ${seq.lista.length}`);
  await irPara(e);
}
$('player').addEventListener('timeupdate', () => {
  if (!seq || carregando) return;
  const e = seq.lista[seq.i], pl = $('player');
  if (pl.currentTime >= e.t + POS) {
    seq.i++;
    if (seq.i >= seq.lista.length) { seq = null; pl.pause(); avisoLeve('Fim dos lances'); return; }
    tocarSeq();
  }
});
$('player').addEventListener('seeking', () => {
  if (!seq || carregando) return;
  const e = seq.lista[seq.i], t = $('player').currentTime;
  if (t < e.t - PRE - 1 || t > e.t + POS + 1) seq = null; // a pessoa mexeu no vídeo
});

const sufixoCamera = j => j.papel === 'extra' ? '-camera2' : j.papel === 'principal' ? '-camera1' : '';
function horaReal(ms) {
  const d = new Date(ms); if (isNaN(d)) return '';
  return `${d.getFullYear()}-${pad(d.getMonth()+1)}-${pad(d.getDate())} ${pad(d.getHours())}:${pad(d.getMinutes())}:${pad(d.getSeconds())},${String(d.getMilliseconds()).padStart(3, '0')}`;
}
function nomeArquivo(n) {
  const p = rJogo.partes[n - 1];
  const ext = p.arquivo.split('.').pop();
  return `${slug(rJogo.nome)}${sufixoCamera(rJogo)}${rJogo.partes.length > 1 ? '-parte' + n : ''}.${ext}`;
}
$('btSalvar').onclick = async () => {
  const n = rJogo.partes.length;
  let quais = [rParte];
  if (n > 1 && await confirmar(`Este jogo tem ${n} partes. Salvar todas no celular?`, 'Salvar todas', 'Só esta parte')) quais = rJogo.partes.map((_, i) => i + 1);
  let ok = 0;
  for (const k of quais) {
    try { baixar(await arquivo(rJogo.partes[k - 1].arquivo), nomeArquivo(k)); ok++; } catch {}
    if (quais.length > 1) await espera(1500);
  }
  if (ok) avisoLeve(ok > 1 ? `${ok} vídeos vão para a pasta Downloads. Se o Chrome perguntar, toque em Permitir.` : 'O vídeo vai para a pasta Downloads');
  else toast('O vídeo não está mais no celular');
};
$('btCompart').onclick = async () => {
  try {
    const p = rJogo.partes[rParte - 1];
    const f = await arquivo(p.arquivo);
    const file = new File([f], nomeArquivo(rParte), { type: p.mime });
    if (!navigator.canShare || !navigator.canShare({ files: [file] })) throw new Error('nao');
    await navigator.share({ files: [file], title: rJogo.nome });
  } catch (err) {
    if (err && err.name === 'AbortError') return;
    toast('Não deu para enviar daqui. Use Salvar vídeo no celular.');
  }
};
$('btCsv').onclick = () => {
  const j = rJogo;
  const camera = j.papel === 'extra' ? 'extra' : j.papel === 'principal' ? 'principal' : 'unica';
  const linhas = [['parte', 'tempo', 'segundos', 'inicio_corte', 'fim_corte', 'tipo', 'descricao', 'destaque', 'placar', 'set', 'arquivo', 'hora_real', 'camera']];
  const extra = j.papel === 'extra';
  const itens = [];
  // começo de cada trecho de vídeo com a hora real: é o que junta os dois celulares na edição
  j.partes.forEach((p, i) => (p.trechos || []).forEach((tr, k) => itens.push({ ordem: tr.hora, linha: [i + 1, fmt(tr.t), tr.t.toFixed(2).replace('.', ','), '', '',
    'inicio_video', k ? 'Vídeo volta a gravar' : 'Começo do vídeo', '', '', '', nomeArquivo(i + 1), horaReal(tr.hora), camera] })));
  j.eventos.filter(e => e.tipo !== 'pausa').forEach(e => {
    const p = j.partes[e.parte - 1];
    itens.push({ ordem: Date.parse(e.quando) || 0, linha: [e.parte || '', e.semVideo ? '' : fmt(e.t), e.semVideo ? '' : e.t.toFixed(2).replace('.', ','),
      e.tipo === 'lance' && !e.semVideo ? Math.max(0, e.t - PRE).toFixed(1).replace('.', ',') : '',
      e.tipo === 'lance' && !e.semVideo ? (e.t + POS).toFixed(1).replace('.', ',') : '',
      e.tipo, rotulo(j, e), e.atleta ? 'sim' : '', extra ? '' : e.placar, extra ? '' : e.set, p ? nomeArquivo(e.parte) : '', horaReal(Date.parse(e.quando)), camera] });
  });
  itens.sort((a, b) => a.ordem - b.ordem).forEach(x => linhas.push(x.linha));
  const csv = '﻿' + linhas.map(l => l.map(c => /[;"\n]/.test(String(c)) ? `"${String(c).replace(/"/g, '""')}"` : c).join(';')).join('\r\n');
  baixar(new Blob([csv], { type: 'text/csv;charset=utf-8' }), `${slug(j.nome)}${sufixoCamera(j)}-lances.csv`);
  avisoLeve('A lista vai para a pasta Downloads');
};
$('btApagar').onclick = async () => {
  if (!(await confirmar(`Apagar "${rJogo.nome}" e o vídeo dele deste celular? Não dá para desfazer.`, 'Apagar'))) return;
  for (const p of rJogo.partes) await apagarArquivo(p.arquivo);
  estado.jogos = estado.jogos.filter(j => j !== rJogo); salvar();
  voltarHome();
};
function voltarHome() {
  if (urlAtual) { URL.revokeObjectURL(urlAtual); urlAtual = null; }
  $('player').pause(); seq = null;
  mostrar('home'); listarJogos(); mostrarEspaco();
}
$('btVoltar').onclick = voltarHome;
$('btContinuar').onclick = () => {
  if (urlAtual) { URL.revokeObjectURL(urlAtual); urlAtual = null; }
  $('player').pause(); seq = null;
  jogo = rJogo; delete jogo.fim; salvar();
  telaCheia(); entrarGravacao();
};

/* ---------- recuperar jogos se o app fechou no meio ---------- */
async function recuperar() {
  if (!temOPFS) return;
  let mudou = false;
  for (const j of estado.jogos) for (const p of j.partes) {
    if (p.fechada) continue;
    try { const f = await arquivo(p.arquivo); p.bytes = f.size; } catch {}
    p.fechada = true; p.recuperada = true; mudou = true;
  }
  if (mudou) { salvar(); listarJogos(); }
  try {
    const dir = await pastaJogos();
    for await (const nome of dir.keys()) {
      const usados = new Set(estado.jogos.flatMap(j => j.partes.map(p => p.arquivo)));
      if (usados.has(nome) || (jogo && nome.startsWith(jogo.id + '-'))) continue;
      await dir.removeEntry(nome).catch(() => {});
    }
    mostrarEspaco();
  } catch {}
}

/* ---------- início ---------- */
iniciarHome();
recuperar();
if ('serviceWorker' in navigator && location.protocol === 'https:') {
  navigator.serviceWorker.register('sw.js').catch(() => {});
}
}
