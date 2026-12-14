// Grava os pedaços do vídeo direto no armazenamento do aparelho (OPFS),
// para não encher a memória num jogo longo e não perder o vídeo se o app fechar.
let ah = null, off = 0, n = 0, fila = Promise.resolve();

async function tratar(m) {
  if (m.op === 'open') {
    const root = await navigator.storage.getDirectory();
    const dir = await root.getDirectoryHandle('jogos', { create: true });
    const fh = await dir.getFileHandle(m.name, { create: true });
    ah = await fh.createSyncAccessHandle();
    ah.truncate(0); off = 0; n = 0;
    return { bytes: 0 };
  }
  if (m.op === 'write') {
    if (!ah) throw new Error('arquivo não aberto');
    const dados = new Uint8Array(m.buf);
    let escrito = 0;
    while (escrito < dados.length) {
      const k = ah.write(dados.subarray(escrito), { at: off + escrito });
      if (!k) throw new Error('sem espaço');
      escrito += k;
    }
    off += escrito;
    if (++n % 5 === 0) ah.flush();
    return { bytes: off };
  }
  if (m.op === 'close') {
    if (ah) { ah.flush(); ah.close(); ah = null; }
    return { bytes: off };
  }
  throw new Error('operação desconhecida');
}

onmessage = e => {
  const m = e.data;
  fila = fila.then(() => tratar(m))
    .then(r => postMessage({ id: m.id, ok: true, ...r }))
    .catch(err => postMessage({ id: m.id, ok: false, err: String(err && err.message || err) }));
};
