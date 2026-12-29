// Standalone native fixture. No app data, global input injection, screen reads
// or clipboard use. Renders only the hard-coded sample below into its own
// bitmap.
#include "../crates/cairn-desktop/src/quick.cpp"
#include <cassert>
#include <cstdio>

static HRGN checkClip(int width, int height) {
  HRGN region = CreateRectRgn(0, 0, 0, 0);
  assert(GetWindowRgn(s.panel, region) == COMPLEXREGION);
  for (int x : {0, width - 1}) {
    for (int y : {0, height - 1})
      assert(!PtInRegion(region, x, y));
    assert(PtInRegion(region, x, height / 2));
  }
  assert(PtInRegion(region, width / 2, 0));
  assert(PtInRegion(region, width / 2, height - 1));
  return region;
}

static void render(const char *file) {
  int width = px(WIDTH), height = px(::height());
  BITMAPINFO b{};
  b.bmiHeader = {sizeof(BITMAPINFOHEADER), width, -height, 1, 32, BI_RGB};
  void *pixels = nullptr;
  auto d = CreateCompatibleDC(nullptr);
  auto image = CreateDIBSection(d, &b, DIB_RGB_COLORS, &pixels, nullptr, 0);
  auto old = SelectObject(d, image);
  RECT bounds{0, 0, width, height};
  rect(d, bounds, RGB(24, 26, 30));
  HRGN region = checkClip(width, height);
  SelectClipRgn(d, region);
  DeleteObject(region);
  paint(d);
  GdiFlush();
  auto data = static_cast<DWORD *>(pixels);
  for (int x : {px(8), width - px(8)})
    for (int y : {px(8), height - px(8)})
      assert(data[y * width + x] == 0xffffffffu);
  for (int i = 0; i < 11; i++) {
    HWND h = i >= 4 ? s.buttons[i - 4] : s.field[i];
    if (!(GetWindowLong(h, GWL_STYLE) & WS_VISIBLE))
      continue;
    RECT r;
    GetWindowRect(h, &r);
    MapWindowPoints(nullptr, s.panel, (POINT *)&r, 2);
    int dc = SaveDC(d);
    IntersectClipRect(d, r.left, r.top, r.right, r.bottom);
    SetViewportOrgEx(d, r.left, r.top, nullptr);
    if (i >= 4) {
      DRAWITEMSTRUCT item{};
      item.CtlID = 96 + i;
      item.hwndItem = h;
      item.hDC = d;
      GetClientRect(h, &item.rcItem);
      SendMessage(s.panel, WM_DRAWITEM, 0, (LPARAM)&item);
    } else
      SendMessage(h, WM_PRINT, (WPARAM)d, PRF_CLIENT | PRF_ERASEBKGND);
    RestoreDC(d, dc);
  }
  GdiFlush();
  FILE *f = nullptr;
  fopen_s(&f, file, "wb");
  assert(f);
  fprintf(f, "P6\n%d %d\n255\n", width, height);
  for (int i = 0; i < width * height; i++) {
    auto p = (BYTE *)pixels + 4 * i;
    fputc(p[2], f);
    fputc(p[1], f);
    fputc(p[0], f);
  }
  fclose(f);
  SelectObject(d, old);
  DeleteObject(image);
  DeleteDC(d);
}
int main() {
  SetThreadDpiAwarenessContext(DPI_AWARENESS_CONTEXT_PER_MONITOR_AWARE_V2);
  HWND root = CreateWindow(L"STATIC", L"Fixture", WS_POPUP, 0, 0, 640, 480,
                           nullptr, nullptr, GetModuleHandle(nullptr), nullptr);
  assert(root && cq_start(root, nullptr, nullptr));
  assert(!cq_config(false, false, 0, 0) && !s.registered && !s.tray);
  assert(RegisterHotKey(root, 42, 7 | MOD_NOREPEAT, 'Y'));
  assert(cq_config(true, true, 7, 'Y') == 2 && s.tray && !s.registered);
  assert(UnregisterHotKey(root, 42));
  assert(cq_config(true, true, 7, 'Y') == 0 && s.registered);
  SendMessage(root, WM_HOTKEY, HOT, MAKELPARAM(7, 'Y'));
  assert(cq_event() == Toggle);
  SendMessage(root, WM_CLOSE, 0, 0);
  assert(cq_event() == HideMain);
  SendMessage(root, WM_SYSCOMMAND, SC_MINIMIZE, 0);
  assert(cq_event() == HideMain);
  assert(!cq_config(false, false, 0, 0) && !s.registered && !s.tray);
  assert(RegisterHotKey(root, 42, 7 | MOD_NOREPEAT, 'Y'));
  UnregisterHotKey(root, 42);
  puts("PASS native tray add/delete, close/minimise, registered chord, "
       "collision, disable and reuse");
  RECT work{-1920, 40, 0, 1040};
  for (POINT pt : {POINT{-1800, 950}, POINT{-50, 80}, POINT{4200, -230},
                   POINT{-2500, 1400}}) {
    for (bool moved : {false, true}) {
      auto r = clampPanel(work, pt, 852, 615, moved);
      assert(r.left >= work.left && r.top >= work.top &&
             r.right <= work.right && r.bottom <= work.bottom);
    }
  }
  for (int h : {76, 174, 336, 410, 512}) {
    for (POINT pt : {POINT{-900, 900}, POINT{100, 60}}) {
      auto r = clampPanel(work, pt, 568, h, false);
      assert(r.left == -1244 && r.top == 240);
    }
  }
  puts("PASS top centre independent of pointer, stable through expansion");
  assert(panel());
  for (double scale : {1., 1.25, 1.5, 1.75, 2.}) {
    s.scale = scale;
    for (int h : {76, 174, 336, 410, 512}) {
      SetWindowPos(s.panel, nullptr, 0, 0, px(WIDTH), px(h),
                   SWP_NOACTIVATE | SWP_NOZORDER);
      DeleteObject(checkClip(px(WIDTH), px(h)));
    }
  }
  puts("PASS rounded window clip at 5 scales and 5 panel heights");
  s.scale = 1.5;
  SetWindowPos(s.panel, nullptr, 10, 10, px(WIDTH), px(height()),
               SWP_NOACTIVATE | SWP_NOZORDER);
  layout();
  ShowWindow(s.panel, SW_SHOWNOACTIVATE);
  assert(height() == 76 && !IsWindowVisible(s.buttons[1]));
  render("quick-bar.ppm");
  SendMessage(s.buttons[6], BM_CLICK, 0, 0);
  assert(cq_event() == Expand);
  SetWindowText(s.field[0], L"work");
  assert(cq_event() == Query);
  cq_row(0, L"Firefox", L"alex@example.test");
  cq_row(1, L"Google Workspace", L"studio@example.test");
  cq_row(2, L"Design library", L"design.example.test");
  cq_row(3, L"Team calendar", L"alex@example.test");
  cq_row(4, L"Cloud storage", L"studio@example.test");
  cq_results(5, 0, 0, 4, true, false);
  assert(height() == 336 && IsWindowVisible(s.buttons[1]));
  render("quick-matches.ppm");
  cq_results(5, 0, 0, 5, true, true);
  render("quick-search.ppm");
  SendMessage(s.field[0], WM_KEYDOWN, VK_DOWN, 0);
  assert(cq_event() == Next);
  SendMessage(s.buttons[0], BM_CLICK, 0, 0);
  assert(cq_event() == User);
  SendMessage(s.buttons[1], BM_CLICK, 0, 0);
  assert(cq_event() == Password);
  cq_edit(L"Firefox", L"alex@example.test");
  render("quick-edit.ppm");
  SetWindowText(s.field[2], L"fixture");
  assert(cq_dirty() && cq_event() == 20);
  SendMessage(s.buttons[1], BM_CLICK, 0, 0);
  assert(cq_event() == Save);
  cq_edit(nullptr, nullptr);
  cq_results(0, 0, 0, 0, false, false);
  assert(height() == 76 && !IsWindowVisible(s.buttons[0]));
  puts("PASS collapsed start, expand button, four matches, expanded list, "
       "collapsed reset");
  s.pos = {45, 80};
  s.moved = true;
  cq_hide();
  assert(!s.moved && s.pos.x == 0 && !s.dirty && !s.count);
  MONITORINFO info{sizeof(info)};
  assert(GetMonitorInfo(MonitorFromWindow(GetForegroundWindow(), MONITOR_DEFAULTTOPRIMARY), &info));
  place(false);
  RECT actual;
  assert(GetWindowRect(s.panel, &actual));
  assert(std::abs(actual.left + actual.right - info.rcWork.left - info.rcWork.right) <= 1);
  assert(actual.top == info.rcWork.top + (info.rcWork.bottom - info.rcWork.top) / 5);
  puts("PASS native panel returns to work-area top centre after hide");
  for (HWND field : s.field)
    assert(!GetWindowTextLength(field));
  assert(!cq_config(true, true, 7, 'Y'));
  cq_stop();
  assert(RegisterHotKey(root, 42, 7 | MOD_NOREPEAT, 'Y'));
  UnregisterHotKey(root, 42);
  DestroyWindow(root);
  puts("PASS bounds, DPI layout, keyboard selection, copy action dispatch, "
       "edit/save dispatch, private-state reset, position reset and exit "
       "unregister");
}
