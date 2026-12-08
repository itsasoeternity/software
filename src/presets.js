// Edit presets applied automatically to every incoming photo.
// Each value is a plain number so presets can also be tweaked from the dashboard.
//   brightness  multiplier (1 = unchanged)
//   saturation  multiplier (1 = unchanged)
//   contrast    multiplier around mid-grey (1 = unchanged)
//   warmth      -50..50  (positive = warmer / more orange, negative = cooler / bluer)
//   sharpen     0 = off, otherwise sigma (0.5–2)
//   vignette    0..1 strength of darkened corners
//   grayscale   true/false

const PRESETS = {
  natural: {
    label: 'Natural',
    brightness: 1.03, saturation: 1.05, contrast: 1.05, warmth: 3,
    sharpen: 0.6, vignette: 0, grayscale: false,
  },
  wedding_warm: {
    label: 'Wedding Warm',
    brightness: 1.08, saturation: 1.1, contrast: 1.08, warmth: 12,
    sharpen: 0.8, vignette: 0.25, grayscale: false,
  },
  bright_airy: {
    label: 'Bright & Airy',
    brightness: 1.15, saturation: 0.92, contrast: 0.95, warmth: 4,
    sharpen: 0.5, vignette: 0, grayscale: false,
  },
  vivid: {
    label: 'Vivid Party',
    brightness: 1.05, saturation: 1.3, contrast: 1.15, warmth: 0,
    sharpen: 1, vignette: 0.2, grayscale: false,
  },
  moody: {
    label: 'Moody',
    brightness: 0.95, saturation: 0.85, contrast: 1.2, warmth: -6,
    sharpen: 0.8, vignette: 0.45, grayscale: false,
  },
  black_white: {
    label: 'Black & White',
    brightness: 1.05, saturation: 1, contrast: 1.2, warmth: 0,
    sharpen: 0.8, vignette: 0.3, grayscale: true,
  },
  none: {
    label: 'No edit (original)',
    brightness: 1, saturation: 1, contrast: 1, warmth: 0,
    sharpen: 0, vignette: 0, grayscale: false,
  },
};

module.exports = { PRESETS };
