// Tiny IndexedDB wrapper. All data stays on the phone.

const DB_NAME = 'birdcall-db';
const DB_VERSION = 1;
const STORES = ['species', 'templates', 'detections', 'bearings', 'settings'];

let dbPromise = null;

function open() {
  if (dbPromise) return dbPromise;
  dbPromise = new Promise((resolve, reject) => {
    const req = indexedDB.open(DB_NAME, DB_VERSION);
    req.onupgradeneeded = () => {
      const db = req.result;
      for (const s of STORES) {
        if (!db.objectStoreNames.contains(s)) {
          const os = db.createObjectStore(s, { keyPath: 'id' });
          if (s === 'templates' || s === 'detections' || s === 'bearings') os.createIndex('speciesId', 'speciesId');
        }
      }
    };
    req.onsuccess = () => resolve(req.result);
    req.onerror = () => reject(req.error);
  });
  return dbPromise;
}

function tx(store, mode, fn) {
  return open().then(
    (db) =>
      new Promise((resolve, reject) => {
        const t = db.transaction(store, mode);
        const os = t.objectStore(store);
        let result;
        Promise.resolve(fn(os)).then((r) => (result = r));
        t.oncomplete = () => resolve(result);
        t.onerror = () => reject(t.error);
        t.onabort = () => reject(t.error);
      }),
  );
}

const reqP = (r) => new Promise((res, rej) => { r.onsuccess = () => res(r.result); r.onerror = () => rej(r.error); });

export const uid = () => Date.now().toString(36) + Math.random().toString(36).slice(2, 8);

export const db = {
  put: (store, obj) => tx(store, 'readwrite', (os) => reqP(os.put(obj)).then(() => obj)),
  get: (store, id) => tx(store, 'readonly', (os) => reqP(os.get(id))),
  all: (store) => tx(store, 'readonly', (os) => reqP(os.getAll())),
  del: (store, id) => tx(store, 'readwrite', (os) => reqP(os.delete(id))),
  clear: (store) => tx(store, 'readwrite', (os) => reqP(os.clear())),
  bySpecies: (store, speciesId) => tx(store, 'readonly', (os) => reqP(os.index('speciesId').getAll(speciesId))),
  async delBySpecies(store, speciesId) {
    const items = await this.bySpecies(store, speciesId);
    await tx(store, 'readwrite', (os) => Promise.all(items.map((i) => reqP(os.delete(i.id)))));
  },
  async getSetting(key, fallback) {
    const r = await this.get('settings', key);
    return r ? r.value : fallback;
  },
  setSetting: (key, value) => db.put('settings', { id: key, value }),
};

export async function requestPersistentStorage() {
  if (navigator.storage?.persist) {
    try { return await navigator.storage.persist(); } catch { return false; }
  }
  return false;
}
