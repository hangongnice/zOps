/*! dissolve-ui@0.0.6 · UploadTile / UploadTray
MIT License

Copyright (c) 2026 Rayan Selmi

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.
*/

// LeiBox upload-tile · Rayan Selmi / dissolve. Adapted to a controlled inline icon.
// Only paint progress supplied by the host. Upload and cancellation belong to useAttachments.
var clamp = (x, a = 0, b = 1) => x < a ? a : x > b ? b : x;
var hash = (i, k) => {
  const x = Math.sin(i * 12.9898 + k * 78.233) * 43758.5453;
  return x - Math.floor(x);
};
const TILE = 24, PAD = 4, OUT = TILE + 2 * PAD, DPR = 2;
const GRAIN = 2, WINDOW = 0.20, DRIFT = 7;
var DOC = "M14 3H7a2 2 0 0 0-2 2v14a2 2 0 0 0 2 2h10a2 2 0 0 0 2-2V8z M14 3v5h5";
function grainField(size) {
  const n = Math.floor(size / GRAIN), data = [];
  for (let r = 0; r < n; r++) for (let c = 0; c < n; c++) {
    const i = r * n + c, lx = (c + 0.5) * GRAIN, ly = (r + 0.5) * GRAIN;
    data.push(lx, ly, (0.78 * (lx / size) + 0.22 * hash(i, 1)) * (1 - WINDOW), (hash(i, 2) - 0.5) * 2 * DRIFT, (hash(i, 3) - 0.5) * 2 * DRIFT);
  }
  return { n, data };
}

const field = grainField(TILE);
export function createUploadTile(canvas) {
  const ax = canvas.getContext('2d');
  const face = document.createElement('canvas');
  const fx = face.getContext('2d');
  if (!ax || !fx) return;
  canvas.width = canvas.height = OUT * DPR;
  face.width = face.height = TILE * DPR;
  const glyph = new Path2D(DOC);
  let current = 0, frame = 0;
  function drawAsm(P) {
    current = P;
    const G = GRAIN * DPR, d = field.data, n = field.n;
    ax.setTransform(DPR, 0, 0, DPR, 0, 0);
    ax.clearRect(0, 0, OUT, OUT);
    if (P >= 1) {
      ax.drawImage(face, PAD, PAD, TILE, TILE);
      return;
    }
    ax.globalAlpha = 0.15 * P;
    ax.drawImage(face, PAD, PAD, TILE, TILE);
    ax.globalAlpha = 1;
    for (let i = 0; i < n * n; i++) {
      const k = i * 5;
      const t = clamp((P - d[k + 2]) / WINDOW);
      if (t <= 0) continue;
      const e = 1 - (1 - t) ** 3, w = e * GRAIN;
      const cx = PAD + d[k] + d[k + 3] * (1 - e), cy = PAD + d[k + 1] + d[k + 4] * (1 - e);
      ax.drawImage(face, i % n * G, (i / n | 0) * G, G, G, cx - w / 2, cy - w / 2, w, w);
    }
  }

  function animate(target, duration, done) {
    cancelAnimationFrame(frame);
    const from = current, start = performance.now();
    function tick(now) {
      const t = clamp((now - start) / duration);
      drawAsm(from + (target - from) * (1 - (1 - t) ** 2));
      if (t < 1) frame = requestAnimationFrame(tick);
      else done?.();
    }
    if (from === target || !duration) {
      drawAsm(target);
      done?.();
    } else frame = requestAnimationFrame(tick);
  }
  return {
    update(progress, color, animated) {
      fx.setTransform(DPR, 0, 0, DPR, 0, 0);
      fx.clearRect(0, 0, TILE, TILE);
      fx.strokeStyle = fx.fillStyle = color;
      fx.lineJoin = 'round';
      fx.lineWidth = 1.8;
      fx.globalAlpha = 0.16;
      fx.fill(glyph);
      fx.globalAlpha = 1;
      fx.stroke(glyph);
      animate(clamp(progress), animated ? 230 : 0);
    },
    leave(done) { animate(0, 260, done); },
    destroy() { cancelAnimationFrame(frame); }
  };
}

