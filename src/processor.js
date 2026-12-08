const sharp = require('sharp');
const fs = require('fs');

// Turns one camera file into a finished, shareable JPEG plus a thumbnail.

const clamp = (v, lo, hi) => Math.min(hi, Math.max(lo, v));
const escapeXml = (s) =>
  String(s).replace(/[<>&'"]/g, (c) => ({ '<': '&lt;', '>': '&gt;', '&': '&amp;', "'": '&apos;', '"': '&quot;' }[c]));

function vignetteSvg(w, h, strength) {
  const a = clamp(strength, 0, 1);
  return Buffer.from(
    `<svg xmlns="http://www.w3.org/2000/svg" width="${w}" height="${h}">
      <defs><radialGradient id="v" cx="50%" cy="50%" r="75%">
        <stop offset="55%" stop-color="#000" stop-opacity="0"/>
        <stop offset="100%" stop-color="#000" stop-opacity="${(a * 0.85).toFixed(3)}"/>
      </radialGradient></defs>
      <rect width="100%" height="100%" fill="url(#v)"/>
    </svg>`
  );
}

function watermarkSvg(w, h, text) {
  const size = Math.round(Math.max(18, w * 0.028));
  const pad = Math.round(size * 0.9);
  return Buffer.from(
    `<svg xmlns="http://www.w3.org/2000/svg" width="${w}" height="${h}">
      <style>.t{font-family:Georgia,'DejaVu Serif',serif;font-size:${size}px;font-style:italic;}</style>
      <text x="${w - pad}" y="${h - pad}" text-anchor="end" class="t" fill="#000" fill-opacity="0.35" dx="2" dy="2">${escapeXml(text)}</text>
      <text x="${w - pad}" y="${h - pad}" text-anchor="end" class="t" fill="#fff" fill-opacity="0.9">${escapeXml(text)}</text>
    </svg>`
  );
}

/**
 * @param {string} input  path of the original file
 * @param {object} opts   { edit, outPath, thumbPath, maxSize, quality, watermarkText, logoPath }
 */
async function processPhoto(input, opts) {
  const e = opts.edit;
  const maxSize = opts.maxSize || 2400;

  // 1. Decode, apply camera orientation, resize to a share-friendly size.
  const base = await sharp(input, { failOn: 'none' })
    .rotate()
    .resize({ width: maxSize, height: maxSize, fit: 'inside', withoutEnlargement: true })
    .toBuffer({ resolveWithObject: true });
  const { width: w, height: h } = base.info;

  // 2. Colour edit.
  let img = sharp(base.data).modulate({
    brightness: clamp(e.brightness, 0.3, 2),
    saturation: e.grayscale ? 1 : clamp(e.saturation, 0, 3),
  });

  // Contrast around mid-grey + warmth as per-channel gain, in one linear pass.
  const c = clamp(e.contrast, 0.5, 2);
  const warm = clamp(e.warmth || 0, -50, 50) / 250;
  const offset = 128 * (1 - c);
  if (e.grayscale) {
    // sharp runs grayscale before linear, so use a single-band adjustment here.
    img = img.grayscale().linear(c, offset);
  } else {
    img = img.linear([c * (1 + warm), c, c * (1 - warm)], [offset, offset, offset]);
  }
  if (e.sharpen > 0) img = img.sharpen({ sigma: clamp(e.sharpen, 0.3, 3) });

  // 3. Overlays: vignette, logo, watermark text.
  const layers = [];
  if (e.vignette > 0) layers.push({ input: vignetteSvg(w, h, e.vignette), blend: 'over' });
  if (opts.logoPath && fs.existsSync(opts.logoPath)) {
    const logoW = Math.round(w * 0.16);
    const logo = await sharp(opts.logoPath).resize({ width: logoW }).png().toBuffer();
    const pad = Math.round(w * 0.025);
    layers.push({ input: logo, top: pad, left: pad });
  }
  if (opts.watermarkText) layers.push({ input: watermarkSvg(w, h, opts.watermarkText), blend: 'over' });

  // Flatten edits first so overlays are composited on the edited image.
  let out = sharp(await img.toColourspace('srgb').toBuffer());
  if (layers.length) out = out.composite(layers);

  await out
    .jpeg({ quality: opts.quality || 90, mozjpeg: true, chromaSubsampling: '4:4:4' })
    .withMetadata({ orientation: 1 })
    .toFile(opts.outPath);

  await sharp(opts.outPath).resize({ width: 480, height: 480, fit: 'inside' }).jpeg({ quality: 78 }).toFile(opts.thumbPath);

  return { width: w, height: h };
}

module.exports = { processPhoto };
