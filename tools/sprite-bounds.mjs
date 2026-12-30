#!/usr/bin/env node
/**
 * 量出每段动画「看得见的部分」在 640×360 画布上的外接矩形，写进 sprite-bounds.json。
 * 手机端按它收缩悬浮窗：窗口外的透明区域不再挡住下层 App，窗口内也不会裁掉画面。
 *
 * 键是动画中文名（slug 会随素材数量变化，名字不会）。
 * 值是按时间分段的矩形：[起始毫秒, left, top, right, bottom]。
 * 轮廓稳定的动画只有一段；特效会突然铺开的动画拆成几段，避免整段 10 秒都占着大窗口。
 *
 * 用法：node tools/sprite-bounds.mjs <webm 目录> <输出 json> [--ffmpeg ffmpeg] [--all]
 * 默认只补输出文件里还没有的动画。
 */
import { execFile } from 'node:child_process';
import { existsSync, readdirSync, readFileSync, writeFileSync } from 'node:fs';
import { join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { cpus } from 'node:os';

const W = 160, H = 90, S = 4;          // 采样分辨率，1 格 = 画布 4px
const FPS = 12;
const BUCKET = 6;                      // 0.5 秒一桶
const ALPHA_MIN = 24;
const PAD = 8;                         // 画布像素
const MIN_BUCKETS = 3;                 // 每段至少 1.5 秒，限制改窗口尺寸的次数
const GROW = 1.3;

const area = (b) => (b[2] - b[0]) * (b[3] - b[1]);
const union = (a, b) => !a ? b : !b ? a : [Math.min(a[0], b[0]), Math.min(a[1], b[1]), Math.max(a[2], b[2]), Math.max(a[3], b[3])];

function alphaFrames(ffmpeg, file) {
  return new Promise((ok, fail) => {
    execFile(ffmpeg, [
      '-hide_banner', '-loglevel', 'error', '-c:v', 'libvpx-vp9', '-i', file,
      '-vf', `fps=${FPS},scale=${W}:${H},format=rgba,alphaextract`,
      '-f', 'rawvideo', '-pix_fmt', 'gray', '-',
    ], { encoding: 'buffer', maxBuffer: 256 * 1024 * 1024 }, (err, out) => (err ? fail(err) : ok(out)));
  });
}

function frameBox(buf, off) {
  let l = W, t = H, r = -1, b = -1;
  for (let y = 0; y < H; y++) {
    for (let x = 0; x < W; x++) {
      if (buf[off + y * W + x] > ALPHA_MIN) {
        if (x < l) l = x;
        if (x > r) r = x;
        if (y < t) t = y;
        if (y > b) b = y;
      }
    }
  }
  return r < 0 ? null : [l * S, t * S, (r + 1) * S, (b + 1) * S];
}

function segment(frames) {
  const n = Math.ceil(frames.length / BUCKET);
  const buckets = [];
  for (let i = 0; i < n; i++) {
    // 前后各多看 0.25 秒，播放时钟略有偏差也不会裁到
    let box = null;
    for (let k = Math.max(0, i * BUCKET - 3); k < Math.min(frames.length, (i + 1) * BUCKET + 3); k++) box = union(box, frames[k]);
    buckets.push(box ?? buckets[i - 1] ?? [200, 50, 440, 335]);
  }
  const whole = buckets.reduce(union, null);
  const mean = buckets.reduce((s, b) => s + area(b), 0) / n;
  let segs;
  if (area(whole) <= mean * 1.15) {
    segs = [{ start: 0, len: n, box: whole }];
  } else {
    segs = [];
    for (let i = 0; i < n; i++) {
      const cur = segs[segs.length - 1];
      if (cur) {
        const u = union(cur.box, buckets[i]);
        if (cur.len < MIN_BUCKETS || area(u) <= Math.min(area(cur.box), area(buckets[i])) * GROW) {
          cur.box = u; cur.len++; continue;
        }
      }
      segs.push({ start: i, len: 1, box: buckets[i] });
    }
    const last = segs[segs.length - 1];
    if (segs.length > 1 && last.len < MIN_BUCKETS) {
      segs.pop();
      const prev = segs[segs.length - 1];
      prev.box = union(prev.box, last.box); prev.len += last.len;
    }
  }
  return segs.map(({ start, box }) => [
    Math.round(start * BUCKET * 1000 / FPS),
    Math.max(0, box[0] - PAD), Math.max(0, box[1] - PAD),
    Math.min(640, box[2] + PAD), Math.min(360, box[3] + PAD),
  ]);
}

export async function measure(ffmpeg, file) {
  const buf = await alphaFrames(ffmpeg, file);
  const frames = [];
  for (let off = 0; off + W * H <= buf.length; off += W * H) frames.push(frameBox(buf, off));
  return frames.length ? segment(frames) : null;
}

export async function updateBounds(dir, out, { ffmpeg = 'ffmpeg', all = false } = {}) {
  const table = !all && existsSync(out) ? JSON.parse(readFileSync(out, 'utf8')) : {};
  const todo = readdirSync(dir).filter((f) => /\.webm$/i.test(f)).sort()
    .filter((f) => !table[f.replace(/\.webm$/i, '')]);
  let next = 0;
  const worker = async () => {
    while (next < todo.length) {
      const f = todo[next++];
      const segs = await measure(ffmpeg, join(dir, f));
      if (segs) table[f.replace(/\.webm$/i, '')] = segs;
    }
  };
  await Promise.all(Array.from({ length: Math.min(4, cpus().length) }, worker));
  if (todo.length) {
    const rows = Object.keys(table).sort().map((k) => `  ${JSON.stringify(k)}: ${JSON.stringify(table[k])}`);
    writeFileSync(out, `{\n${rows.join(',\n')}\n}\n`, 'utf8');
  }
  return todo.length;
}

if (process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  const [dir, out, ...rest] = process.argv.slice(2);
  if (!dir || !out) { console.error('usage: node tools/sprite-bounds.mjs <webm dir> <out.json> [--ffmpeg ffmpeg] [--all]'); process.exit(2); }
  const i = rest.indexOf('--ffmpeg');
  const n = await updateBounds(dir, out, { ffmpeg: i >= 0 ? rest[i + 1] : 'ffmpeg', all: rest.includes('--all') });
  console.log(`sprite bounds: 新增 ${n} 段 → ${out}`);
}
