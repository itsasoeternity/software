const fs = require('fs');
const path = require('path');

// Tiny JSON-file database: settings + list of photos. Good enough for one event laptop/phone.

class Store {
  constructor(file, defaults) {
    this.file = file;
    this.data = { settings: defaults, photos: [] };
    if (fs.existsSync(file)) {
      try {
        const saved = JSON.parse(fs.readFileSync(file, 'utf8'));
        this.data = { ...this.data, ...saved, settings: { ...defaults, ...saved.settings } };
      } catch (err) {
        console.error('Could not read', file, '- starting fresh:', err.message);
      }
    }
    this._timer = null;
  }

  save() {
    clearTimeout(this._timer);
    this._timer = setTimeout(() => {
      const tmp = this.file + '.tmp';
      fs.writeFileSync(tmp, JSON.stringify(this.data, null, 2));
      fs.renameSync(tmp, this.file);
    }, 100);
  }

  get settings() { return this.data.settings; }
  updateSettings(patch) { Object.assign(this.data.settings, patch); this.save(); }

  addPhoto(p) { this.data.photos.unshift(p); this.save(); return p; }
  getPhoto(id) { return this.data.photos.find((p) => p.id === id); }
  updatePhoto(id, patch) { const p = this.getPhoto(id); if (p) { Object.assign(p, patch); this.save(); } return p; }
  removePhoto(id) { this.data.photos = this.data.photos.filter((p) => p.id !== id); this.save(); }
  photosFor(event) { return this.data.photos.filter((p) => p.event === event); }
  events() {
    const map = new Map();
    for (const p of this.data.photos) {
      if (!map.has(p.event)) map.set(p.event, { slug: p.event, name: p.eventName, count: 0 });
      map.get(p.event).count++;
    }
    return [...map.values()];
  }
}

module.exports = { Store, ensureDir: (d) => (fs.mkdirSync(d, { recursive: true }), d), path };
