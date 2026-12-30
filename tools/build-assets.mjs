#!/usr/bin/env node
/**
 * 从 dsh-pet 的素材目录批量转码成 480px 动画 WebP，并生成 anim-map.json 与 pet-config.json。
 *
 * 为什么单独成一个脚本：PowerShell 与 Bash 的排序规则对中文文件名可能不同，
 * slug（a001/a002…）一旦错位，配置里的动画就会指错段。这里用 Node 统一排序，两端共用。
 *
 * 用法：
 *   node tools/build-assets.mjs --pkg <dsh-pet 包目录> --out app/src/main/assets/webp \
 *        [--width 480] [--quality 50] [--fps 15] [--ffmpeg ffmpeg] [--force]
 */
import { existsSync, mkdirSync, readdirSync, readFileSync, writeFileSync } from 'node:fs';
import { execFileSync } from 'node:child_process';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { updateBounds } from './sprite-bounds.mjs';

const here = dirname(fileURLToPath(import.meta.url));
const repoRoot = resolve(here, '..');

const argv = process.argv.slice(2);
const opt = { width: '480', quality: '50', fps: '15', ffmpeg: 'ffmpeg', force: false };
for (let i = 0; i < argv.length; i++) {
  const a = argv[i];
  if (a === '--force') { opt.force = true; continue; }
  if (a.startsWith('--')) {
    opt[a.slice(2)] = argv[i + 1];
    i++;
  }
}
if (!opt.pkg || !opt.out) {
  console.error('usage: node tools/build-assets.mjs --pkg <dsh-pet package dir> --out <assets/webp> [--width 480] [--quality 50] [--fps 15] [--ffmpeg ffmpeg] [--force]');
  process.exit(2);
}

const srcDir = resolve(opt.pkg, 'assets', 'webm');
const configJsonc = resolve(opt.pkg, 'assets', 'config.jsonc');
const outDir = resolve(repoRoot, opt.out);
const mapPath = join(repoRoot, 'anim-map.json');
const petConfigPath = resolve(outDir, '..', 'pet-config.json');
const boundsPath = resolve(outDir, '..', 'sprite-bounds.json');
const durationsPath = join(repoRoot, 'build', 'durations.json');

/** 累加动画 WebP 里每个 ANMF 块的帧时长（毫秒） */
function webpDurationMs(file) {
  const buf = readFileSync(file);
  let total = 0;
  for (let off = 12; off + 8 <= buf.length;) {
    const size = buf.readUInt32LE(off + 4);
    if (buf.toString('latin1', off, off + 4) === 'ANMF' && off + 8 + 15 <= buf.length) {
      total += buf.readUIntLE(off + 8 + 12, 3);
    }
    off += 8 + size + (size & 1);
  }
  return total;
}

function transcode(src, dst, trim = '') {
  execFileSync(opt.ffmpeg, [
    '-hide_banner', '-loglevel', 'error', '-y',
    '-c:v', 'libvpx-vp9',            // 必须：默认解码器会丢掉 alpha
    '-i', src,
    '-vf', `${trim}fps=${opt.fps},scale=${opt.width}:-2:flags=lanczos`,
    '-c:v', 'libwebp_anim', '-pix_fmt', 'yuva420p', '-q:v', String(opt.quality),
    '-loop', '0', '-an', '-f', 'webp', dst,
  ], { stdio: 'inherit' });
}

if (!existsSync(srcDir)) {
  console.error(`找不到素材目录: ${srcDir}`);
  process.exit(2);
}
mkdirSync(outDir, { recursive: true });

// 逐字符比较，跨平台一致（不用 localeCompare，避免不同系统/区域设置排法不同）
const files = readdirSync(srcDir, { withFileTypes: true })
  .filter((e) => e.isFile() && e.name.toLowerCase().endsWith('.webm'))
  .map((e) => e.name)
  .sort((a, b) => (a < b ? -1 : a > b ? 1 : 0));

console.log(`转码 ${files.length} 段 → ${opt.width}px / q${opt.quality} / ${opt.fps}fps`);
const map = {};
const durations = {};
// 旧素材的编号可能对不上新的文件列表，只有编号表一致时才复用
const prev = existsSync(mapPath) ? JSON.parse(readFileSync(mapPath, 'utf8').replace(/^\uFEFF/, '')) : {};
let i = 0;
for (const name of files) {
  i++;
  const slug = 'a' + String(i).padStart(3, '0');
  const dst = join(outDir, slug + '.webp');
  const key = name.replace(/\.webm$/i, '');
  if (!existsSync(dst) || opt.force || prev[key]?.file !== slug) transcode(join(srcDir, name), dst);
  map[key] = { file: slug, kb: 0 };
  const ms = webpDurationMs(dst);
  if (ms > 0) durations[slug] = ms;
  if (i % 20 === 0) console.log(`  [${i}/${files.length}]`);
}
writeFileSync(mapPath, JSON.stringify(map, null, 2) + '\n', 'utf8');

// 倾斜漂移用的循环走路片段：AnimatedImageDrawable 不能跳转，所以预先剪掉起脚和收脚
const loopSrc = join(srcDir, '螃蟹走路.webm');
const loopDst = join(outDir, 'walk_loop.webp');
if (existsSync(loopSrc) && (!existsSync(loopDst) || opt.force)) {
  transcode(loopSrc, loopDst, 'trim=start=2:end=4.5,setpts=PTS-STARTPTS,');
}

console.log('量取动画可见范围');
const added = await updateBounds(srcDir, boundsPath, { ffmpeg: opt.ffmpeg });
console.log(`sprite-bounds.json 新增 ${added} 段`);

mkdirSync(dirname(durationsPath), { recursive: true });
writeFileSync(durationsPath, JSON.stringify(durations), 'utf8');

console.log('生成 anim-map.json 完毕，接着生成 pet-config.json');
execFileSync(process.execPath, [
  join(here, 'gen-config.mjs'), configJsonc, mapPath, petConfigPath,
  '--name', '大肥鱼', '--durations', durationsPath,
], { stdio: 'inherit' });
