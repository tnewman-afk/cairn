package app.cairn.notes;

import java.util.ArrayDeque;

/** In-memory destinations only. Never retain views, item contents or keys in navigation history. */
final class NavigationHistory {
  static final class Entry {
    final String page, id, section, folder, query;

    Entry(String page, String id, String section, String folder, String query) {
      this.page = page;
      this.id = id;
      this.section = section;
      this.folder = folder;
      this.query = query;
    }
  }

  private final ArrayDeque<Entry> previous = new ArrayDeque<>();
  private Entry current;
  boolean restoring;

  void visit(String page, String id, String[] context) {
    if (restoring) return;
    if (current != null && current.page.equals(page) && current.id.equals(id)) return;
    if (current != null) {
      previous.addLast(new Entry(current.page, current.id, context[0], context[1], context[2]));
      if (previous.size() > 64) previous.removeFirst();
    }
    current = new Entry(page, id, context[0], context[1], context[2]);
  }

  /** Swaps the current page for another, returning to it when it is the page just left. */
  void replace(String page, String id, String[] context) {
    Entry last = previous.peekLast();
    if (last != null && last.page.equals(page) && last.id.equals(id)) current = previous.removeLast();
    else current = new Entry(page, id, context[0], context[1], context[2]);
  }

  Entry back() {
    if (previous.isEmpty()) return null;
    current = previous.removeLast();
    return current;
  }

  Entry current(String[] context) {
    return current == null
        ? null
        : new Entry(current.page, current.id, context[0], context[1], context[2]);
  }

  void clear() {
    previous.clear();
    current = null;
    restoring = false;
  }
}
