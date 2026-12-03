import { useEffect, useState } from 'react';

/** useState that is remembered in this browser (localStorage; best effort, storage can be blocked). */
export function useStoredState(key, initial) {
  const [value, setValue] = useState(() => {
    try {
      const saved = localStorage.getItem(key);
      if (saved !== null) {
        try { return JSON.parse(saved); } catch (e) { return saved; }   // a plain string saved earlier
      }
    } catch (e) { /* storage blocked */ }
    return typeof initial === 'function' ? initial() : initial;
  });
  useEffect(() => {
    try { localStorage.setItem(key, JSON.stringify(value)); } catch (e) { /* blocked */ }
  }, [key, value]);
  return [value, setValue];
}
