// The demo starts fresh on every load, even with browser storage disabled.
const values = new Map();
export const localStorage = {
  getItem: key => values.get(key) ?? null,
  setItem(key, value) { values.set(key, String(value)); },
  removeItem(key) { values.delete(key); },
};
