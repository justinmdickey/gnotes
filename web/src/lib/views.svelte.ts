// Saved views: fetched at start and when the server says they changed. They need a connection, so
// they aren't kept on the device; the list in memory is what an offline sidebar shows, greyed.
import { api, type SavedView } from "./api";

export const viewsState = $state({ list: [] as SavedView[], loaded: false });

let inflight: Promise<void> | null = null;
let again = false;

export function refreshViews(): Promise<void> {
  if (inflight) {
    again = true;
    return inflight;
  }
  inflight = api
    .views()
    .then((list) => {
      viewsState.list = list;
      viewsState.loaded = true;
    })
    .catch((e) => console.warn("views refresh failed", e))
    .finally(() => {
      inflight = null;
      if (again) {
        again = false;
        void refreshViews();
      }
    });
  return inflight;
}
