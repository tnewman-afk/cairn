// UI-thread-only Win32 surface. No vault access, persistence, hooks or
// clipboard writes.
#define UNICODE
#define _UNICODE
#define NOMINMAX
#include <windows.h>

#include <algorithm>
#include <cmath>
#include <commctrl.h>
#include <deque>
#include <dwmapi.h>
#include <shellapi.h>
#include <shellscalingapi.h>
#include <string>
#include <windowsx.h>
#include <wtsapi32.h>

namespace {
constexpr UINT TRAY = WM_APP + 0x362, HOT = 0x451;
constexpr int WIDTH = 568, HEIGHT = 410;
enum Event {
  Open = 1,
  Toggle,
  Lock,
  Exit,
  HideMain,
  Query,
  Prev,
  Next,
  User,
  Password,
  Edit,
  Save,
  Back,
  Full,
  Close,
  Confirm,
  Refresh,
  Lost,
  Session,
  Changed
};
struct Row {
  wchar_t title[256], detail[256];
};
struct State {
  HWND root{}, panel{}, field[4]{}, buttons[6]{};
  NOTIFYICONDATAW icon{};
  bool tray{}, closeTray{}, minTray{}, registered{}, editing{}, dirty{},
      quiet{}, moved{}, confirm{};
  UINT taskbar{}, mods{}, key{};
  int count{}, total{}, current{}, selected{}, hover = -1;
  Row rows[5]{};
  wchar_t status[150]{};
  HFONT normal{}, bold{}, caption{}, large{};
  double scale = 1;
  POINT pos{}, target{};
  ULONGLONG began{};
  std::deque<int> events;
  void (*wake)(void *){};
  void *data{};
};
thread_local State s;
void send(int e) {
  if (e == Lock || e == Session)
    s.events.clear();
  if (s.events.size() < 64 && !((e == Query || e == Changed) &&
                                !s.events.empty() && s.events.back() == e))
    s.events.push_back(e);
  if (s.wake)
    s.wake(s.data);
}
bool visible() { return s.panel && IsWindowVisible(s.panel); }
int px(int x) { return (int)std::lround(x * s.scale); }
RECT box(int x, int y, int w, int h) {
  return {px(x), px(y), px(x + w), px(y + h)};
}
void rect(HDC d, RECT r, COLORREF c, int radius = 0) {
  auto brush = CreateSolidBrush(c);
  if (radius) {
    auto old = SelectObject(d, brush);
    auto pen = SelectObject(d, GetStockObject(NULL_PEN));
    RoundRect(d, r.left, r.top, r.right, r.bottom, px(radius), px(radius));
    SelectObject(d, old);
    SelectObject(d, pen);
  } else
    FillRect(d, &r, brush);
  DeleteObject(brush);
}
constexpr COLORREF pine = RGB(22, 94, 71), ink = RGB(23, 43, 38),
                   muted = RGB(79, 99, 92), white = RGB(255, 255, 255),
                   mist = RGB(239, 245, 242), mint = RGB(220, 241, 232);
void text(HDC d, RECT r, LPCWSTR t, HFONT font, COLORREF color,
          UINT align = DT_LEFT) {
  auto old = SelectObject(d, font);
  SetTextColor(d, color);
  SetBkMode(d, TRANSPARENT);
  DrawText(d, t, -1, &r,
           DT_SINGLELINE | DT_VCENTER | DT_NOPREFIX | DT_END_ELLIPSIS | align);
  SelectObject(d, old);
}
void paint(HDC dc) {
  RECT area;
  GetClientRect(s.panel, &area);
  auto d = CreateCompatibleDC(dc);
  auto bmp = CreateCompatibleBitmap(dc, area.right, area.bottom);
  auto old = SelectObject(d, bmp);
  rect(d, area, white);
  rect(d, box(20, 14, 23, 23), pine, 9);
  for (int i = 0; i < 3; i++)
    rect(d, box(25 + i * 2, 29 - i * 5, 13 - i * 4, 3), white, 3);
  text(d, box(52, 11, 280, 29),
       s.editing ? L"CAIRN     /     EDIT LOGIN"
                 : L"CAIRN     /     QUICK SEARCH",
       s.caption, pine);
  text(d, box(328, 11, 174, 29), s.editing ? L"Local vault" : L"Drag to move",
       s.caption, muted, DT_RIGHT);
  if (!s.editing) {
    rect(d, box(18, 49, 532, 51), mist, 18);
    auto pen = CreatePen(PS_SOLID, std::max(1, px(2)), pine);
    auto prev = SelectObject(d, pen);
    auto b = SelectObject(d, GetStockObject(NULL_BRUSH));
    Ellipse(d, px(35), px(65), px(51), px(81));
    MoveToEx(d, px(48), px(78), nullptr);
    LineTo(d, px(55), px(85));
    SelectObject(d, b);
    SelectObject(d, prev);
    DeleteObject(pen);
    wchar_t index[48]{};
    if (s.total)
      swprintf_s(index, L"%d / %d", s.current + 1, s.total);
    text(d, box(448, 56, 88, 36), index, s.caption, muted, DT_RIGHT);
    if (!s.count) {
      text(d, box(24, 169, 520, 32), L"No matching logins", s.bold, ink,
           DT_CENTER);
      text(d, box(24, 201, 520, 28), L"Try a title, username, domain or tag.",
           s.normal, muted, DT_CENTER);
    }
    for (int i = 0; i < s.count; i++) {
      int y = 108 + 45 * i;
      if (i == s.selected || i == s.hover)
        rect(d, box(18, y, 532, 43), i == s.selected ? mint : mist, 14);
      if (i == s.selected)
        rect(d, box(19, y + 10, 4, 23), pine, 4);
      text(d, box(34, y, 226, 43), s.rows[i].title, s.bold, ink);
      text(d, box(270, y, 261, 43), s.rows[i].detail, s.normal, muted,
           DT_RIGHT);
    }
  } else {
    LPCWSTR names[] = {L"Title", L"Username",
                       L"New password   ·   leave blank to keep current"};
    for (int i = 0; i < 3; i++) {
      text(d, box(24, 52 + i * 89, 520, 23), names[i], s.normal, muted);
      rect(d, box(20, 78 + i * 89, 528, 45),
           GetFocus() == s.field[i + 1] ? mint : mist, 12);
    }
  }
  auto hint =
      s.editing
          ? L"Ctrl+S   Save      ·      Esc   Back      ·      Lock discards "
            L"edits"
          : L"↑ ↓   Select      ·      Enter   Edit      ·      Esc   Hide";
  text(d, box(18, 376, 532, 28), *s.status ? s.status : hint, s.caption,
       *s.status ? pine : muted, DT_CENTER);
  BitBlt(dc, 0, 0, area.right, area.bottom, d, 0, 0, SRCCOPY);
  SelectObject(d, old);
  DeleteObject(bmp);
  DeleteDC(d);
}
void redraw() {
  if (s.panel)
    InvalidateRect(s.panel, nullptr, FALSE);
}
void position(HWND w, int x, int y, int width, int height) {
  MoveWindow(w, px(x), px(y), px(width), px(height), TRUE);
}
void layout() {
  if (!s.panel)
    return;
  HFONT old[] = {s.normal, s.bold, s.caption, s.large};
  auto font = [](int size, int weight) {
    return CreateFont(-px(size), 0, 0, 0, weight, 0, 0, 0, DEFAULT_CHARSET, 0,
                      0, CLEARTYPE_QUALITY, 0, L"Segoe UI");
  };
  s.normal = font(15, 400);
  s.bold = font(16, 600);
  s.caption = font(13, 600);
  s.large = font(20, 500);
  for (int i = 0; i < 4; i++) {
    auto f = s.field[i];
    SendMessage(f, WM_SETFONT, (WPARAM)(i ? s.bold : s.large), TRUE);
    if (!i)
      position(f, 66, 61, 375, 29);
    else
      position(f, 33, 89 + (i - 1) * 89, 500, 26);
    ShowWindow(f, (i != 0) == s.editing ? SW_SHOWNA : SW_HIDE);
  }
  for (auto f : old)
    if (f)
      DeleteObject(f);
  LPCWSTR labels[] = {
      L"Copy username", L"Copy password", L"Edit", L"Open full", L"×",
      L"Confirm copy"};
  LPCWSTR edit[] = {L"Back", L"Save changes", L"", L"", L"×", L""};
  int xs[] = {18, 180, 342, 428, 512, 176}, ws[] = {154, 154, 78, 122, 39, 216};
  for (int i = 0; i < 6; i++) {
    auto w = s.buttons[i];
    bool show = i == 4 || (s.confirm ? i == 5 : s.editing ? i < 2 : i < 4);
    SetWindowText(w, s.editing ? edit[i] : labels[i]);
    position(w, s.editing && i < 2 ? 18 + i * 270 : xs[i], i == 4 ? 7 : 338,
             s.editing && i < 2 ? 262 : ws[i], i == 4 ? 35 : 36);
    ShowWindow(w, show ? SW_SHOWNA : SW_HIDE);
    EnableWindow(w, s.editing || i == 4 || s.count > 0);
  }
  redraw();
}
void action(int i) {
  if (i == 4) {
    send(Close);
    return;
  }
  if (s.confirm) {
    if (i == 5)
      send(Confirm);
    return;
  }
  if (s.editing) {
    send(i == 1 ? Save : Back);
    return;
  }
  int actions[] = {User, Password, Edit, Full};
  if (i >= 0 && i < 4 && s.count)
    send(actions[i]);
}
LRESULT CALLBACK control(HWND w, UINT msg, WPARAM k, LPARAM l, UINT_PTR,
                         DWORD_PTR) {
  if (msg == WM_COPY || msg == WM_CUT || msg == WM_CONTEXTMENU)
    return 0;
  if (msg == WM_KEYDOWN) {
    if (k == VK_ESCAPE) {
      if (!(l & (1 << 30)))
        send(s.editing ? Back : Close);
      return 0;
    }
    if (k == VK_TAB) {
      HWND next = GetNextDlgTabItem(s.panel, w, GetKeyState(VK_SHIFT) < 0);
      if (next)
        SetFocus(next);
      return 0;
    }
    if (GetKeyState(VK_CONTROL) < 0 && k == 'L') {
      send(Lock);
      return 0;
    }
    if (s.editing && GetKeyState(VK_CONTROL) < 0 && k == 'S') {
      send(Save);
      return 0;
    }
    if (!s.editing && (k == VK_UP || k == VK_DOWN)) {
      send(k == VK_UP ? Prev : Next);
      return 0;
    }
    if (k == VK_RETURN) {
      if (l & (1 << 30))
        return 0;
      if (GetDlgCtrlID(w) >= 100)
        SendMessage(w, BM_CLICK, 0, 0);
      else if (!s.editing && !s.confirm)
        send(Edit);
      else if (s.editing)
        SetFocus(GetNextDlgTabItem(s.panel, w, FALSE));
      return 0;
    }
  }
  if (msg == WM_CHAR && (k == VK_TAB || k == VK_RETURN || k == VK_ESCAPE))
    return 0;
  if (msg == WM_SETFOCUS || msg == WM_KILLFOCUS)
    redraw();
  if (msg == WM_MOUSEWHEEL && !s.editing) {
    send(GET_WHEEL_DELTA_WPARAM(k) > 0 ? Prev : Next);
    return 0;
  }
  return DefSubclassProc(w, msg, k, l);
}
RECT clampPanel(RECT area, POINT point, int w, int h, bool moved) {
  int x = moved ? point.x : point.x - w / 2;
  int y = moved ? point.y : point.y - h - 14;
  if (!moved && y < area.top)
    y = point.y + 14;
  x = std::clamp(x, (int)area.left,
                 std::max((int)area.left, (int)area.right - w));
  y = std::clamp(y, (int)area.top,
                 std::max((int)area.top, (int)area.bottom - h));
  return {x, y, x + w, y + h};
}
void place(bool animate) {
  POINT p = s.pos;
  if (!s.moved)
    GetCursorPos(&p);
  auto monitor = MonitorFromPoint(p, MONITOR_DEFAULTTONEAREST);
  MONITORINFO mi{sizeof(mi)};
  if (!GetMonitorInfo(monitor, &mi))
    return;
  UINT x = 96, y = 96;
  GetDpiForMonitor(monitor, MDT_EFFECTIVE_DPI, &x, &y);
  auto a = mi.rcWork;
  s.scale = std::min({x / 96., (a.right - a.left) / double(WIDTH),
                      (a.bottom - a.top) / double(HEIGHT)});
  RECT r = clampPanel(a, p, px(WIDTH), px(HEIGHT), s.moved);
  s.target = {r.left, r.top};
  BOOL motion = FALSE;
  if (animate && (GetWindowLongPtr(s.panel, GWL_EXSTYLE) & WS_EX_LAYERED))
    SystemParametersInfo(SPI_GETCLIENTAREAANIMATION, 0, &motion, 0);
  KillTimer(s.panel, 1);
  SetLayeredWindowAttributes(s.panel, 0, motion ? 130 : 255, LWA_ALPHA);
  SetWindowPos(s.panel, HWND_TOPMOST, r.left, r.top + (motion ? 6 : 0),
               px(WIDTH), px(HEIGHT), SWP_NOACTIVATE);
  layout();
  if (motion) {
    s.began = GetTickCount64();
    SetTimer(s.panel, 1, 15, nullptr);
  }
}

LRESULT CALLBACK panelProc(HWND w, UINT m, WPARAM k, LPARAM l) {
  switch (m) {
  case WM_CLOSE:
    send(Close);
    return 0;
  case WM_ERASEBKGND:
    return 1;
  case WM_PAINT: {
    PAINTSTRUCT ps;
    auto dc = BeginPaint(w, &ps);
    paint(dc);
    EndPaint(w, &ps);
    return 0;
  }
  case WM_CTLCOLOREDIT: {
    auto dc = (HDC)k;
    auto color = s.editing && GetFocus() == (HWND)l ? mint : mist;
    SetTextColor(dc, ink);
    SetBkColor(dc, color);
    SetDCBrushColor(dc, color);
    return (LRESULT)GetStockObject(DC_BRUSH);
  }
  case WM_DRAWITEM: {
    auto item = (DRAWITEMSTRUCT *)l;
    int i = item->CtlID - 100;
    auto dc = item->hDC;
    auto r = item->rcItem;
    bool active = i == 1 || i == 5;
    rect(dc, r, white);
    rect(dc, r, active ? pine : i == 4 ? white : mist, 14);
    wchar_t label[40]{};
    GetWindowText(item->hwndItem, label, 40);
    text(dc, r, label, i == 4 ? s.large : s.caption, active ? white : pine,
         DT_CENTER);
    if (item->itemState & (ODS_FOCUS | ODS_SELECTED)) {
      InflateRect(&r, -4, -4);
      DrawFocusRect(dc, &r);
    }
    return TRUE;
  }
  case WM_COMMAND:
    if (!s.quiet && HIWORD(k) == EN_CHANGE) {
      if (s.editing) {
        s.dirty = true;
        send(Changed);
      } else {
        if (s.confirm) {
          s.confirm = false;
          layout();
        }
        send(Query);
      }
      *s.status = 0;
      redraw();
    }
    if (LOWORD(k) >= 100 && HIWORD(k) == BN_CLICKED)
      action(LOWORD(k) - 100);
    return 0;
  case WM_TIMER:
    if (k == 1) {
      double t = std::min(1., (GetTickCount64() - s.began) / 130.);
      auto left = (1 - t) * (1 - t);
      SetLayeredWindowAttributes(w, 0, (BYTE)(255 - 125 * left), LWA_ALPHA);
      SetWindowPos(w, HWND_TOPMOST, s.target.x, s.target.y + (int)(left * 6), 0,
                   0, SWP_NOACTIVATE | SWP_NOSIZE);
      if (t >= 1)
        KillTimer(w, 1);
    }
    return 0;
  case WM_DISPLAYCHANGE:
  case WM_SETTINGCHANGE:
    if (visible())
      place(false);
    break;
  case WM_EXITSIZEMOVE: {
    RECT r;
    GetWindowRect(w, &r);
    s.moved = true;
    s.pos = {r.left, r.top};
    place(false);
    return 0;
  }
  case WM_MOUSEWHEEL:
    if (!s.editing)
      send(GET_WHEEL_DELTA_WPARAM(k) > 0 ? Prev : Next);
    return 0;
  case WM_LBUTTONDOWN:
  case WM_LBUTTONDBLCLK:
  case WM_MOUSEMOVE: {
    auto y = GET_Y_LPARAM(l);
    if (y < px(47) && m == WM_LBUTTONDOWN) {
      KillTimer(w, 1);
      SetLayeredWindowAttributes(w, 0, 255, LWA_ALPHA);
      SendMessage(w, WM_NCLBUTTONDOWN, HTCAPTION, GetMessagePos());
      return 0;
    }
    if (!s.editing && !s.confirm) {
      int row = y < px(108) ? -1 : (int)((y / s.scale - 108) / 45);
      if (row >= s.count)
        row = -1;
      if (s.hover != row) {
        s.hover = row;
        redraw();
      }
      if (row >= 0 && m != WM_MOUSEMOVE) {
        send(100 + row);
        SetFocus(s.field[0]);
        if (m == WM_LBUTTONDBLCLK)
          send(Edit);
      }
    }
    return 0;
  }
  }
  return DefWindowProc(w, m, k, l);
}
bool panel() {
  if (s.panel)
    return s.buttons[5] != nullptr;
  WNDCLASS cls{};
  cls.hInstance = GetModuleHandle(nullptr);
  cls.lpfnWndProc = panelProc;
  cls.style = CS_DBLCLKS | CS_DROPSHADOW;
  cls.hCursor = LoadCursor(nullptr, IDC_ARROW);
  cls.lpszClassName = L"Cairn.Quick";
  RegisterClass(&cls);
  s.panel = CreateWindowEx(WS_EX_TOOLWINDOW | WS_EX_TOPMOST | WS_EX_LAYERED,
                           cls.lpszClassName, L"Cairn Quick Search",
                           WS_POPUP | WS_CLIPCHILDREN, 0, 0, WIDTH, HEIGHT,
                           nullptr, nullptr, cls.hInstance, nullptr);
  if (!s.panel)
    return false;
  if (!SetWindowDisplayAffinity(s.panel, WDA_EXCLUDEFROMCAPTURE)) {
    // Some Windows builds do not support affinity on layered windows.
    SetWindowLongPtr(s.panel, GWL_EXSTYLE,
                     GetWindowLongPtr(s.panel, GWL_EXSTYLE) & ~WS_EX_LAYERED);
    if (!SetWindowDisplayAffinity(s.panel, WDA_EXCLUDEFROMCAPTURE)) {
      DestroyWindow(s.panel);
      s.panel = nullptr;
      return false;
    }
  }
  DWORD rounded = 2;
  DwmSetWindowAttribute(s.panel, 33, &rounded, sizeof(rounded));
  LPCWSTR hints[] = {L"Search logins", L"Login title", L"Username",
                     L"New password"};
  for (int i = 0; i < 10; i++) {
    bool btn = i >= 4;
    DWORD style =
        WS_CHILD | WS_TABSTOP |
        (btn ? BS_OWNERDRAW : ES_AUTOHSCROLL | (i == 3 ? ES_PASSWORD : 0));
    HWND child = CreateWindowEx(
        0, btn ? L"BUTTON" : L"EDIT", L"", style, 0, 0, 0, 0, s.panel,
        (HMENU)INT_PTR(btn ? 96 + i : i + 1), cls.hInstance, nullptr);
    if (!child)
      return false;
    SetWindowSubclass(child, control, 1, 0);
    if (btn)
      s.buttons[i - 4] = child;
    else {
      s.field[i] = child;
      SendMessage(child, EM_SETLIMITTEXT,
                  i == 0   ? 128
                  : i == 1 ? 240
                           : 16384,
                  0);
      SendMessage(child, EM_SETCUEBANNER, TRUE, (LPARAM)hints[i]);
    }
  }
  return true;
}
void wipeFields(int first) {
  s.quiet = true;
  for (int i = first; i < 4; i++)
    if (s.field[i]) {
      SetWindowText(s.field[i], L"");
      SendMessage(s.field[i], EM_EMPTYUNDOBUFFER, 0, 0);
    }
  s.quiet = false;
}
void hide() {
  if (s.panel) {
    KillTimer(s.panel, 1);
    ShowWindow(s.panel, SW_HIDE);
    wipeFields(0);
  }
  s.editing = s.dirty = s.confirm = false;
  s.hover = -1;
  s.count = s.total = 0;
  SecureZeroMemory(s.rows, sizeof(s.rows));
  SecureZeroMemory(s.status, sizeof(s.status));
  std::erase_if(s.events,
                [](int x) { return x >= Query && x != Lost && x != Session; });
}
bool tray(bool want) {
  if (!want && s.tray) {
    Shell_NotifyIcon(NIM_DELETE, &s.icon);
    s.tray = false;
  }
  if (want && !s.tray)
    s.tray = Shell_NotifyIcon(NIM_ADD, &s.icon) != FALSE;
  return s.tray == want;
}
void popup() {
  HMENU menu = CreatePopupMenu();
  POINT pt;
  GetCursorPos(&pt);
  AppendMenu(menu, MF_STRING, Open, L"Open Cairn");
  AppendMenu(menu, MF_STRING, Toggle, L"Quick Search");
  AppendMenu(menu, MF_STRING, Lock, L"Lock");
  AppendMenu(menu, MF_SEPARATOR, 0, nullptr);
  AppendMenu(menu, MF_STRING, Exit, L"Exit");
  SetForegroundWindow(s.root);
  int choice = TrackPopupMenu(menu, TPM_RETURNCMD | TPM_RIGHTBUTTON, pt.x, pt.y,
                              0, s.root, nullptr);
  DestroyMenu(menu);
  PostMessage(s.root, WM_NULL, 0, 0);
  if (choice)
    send(choice);
}
LRESULT CALLBACK host(HWND w, UINT m, WPARAM k, LPARAM l, UINT_PTR, DWORD_PTR) {
  if (m == s.taskbar && s.taskbar && s.tray) {
    s.tray = false;
    if (!tray(true))
      send(Lost);
  }
  if (m == WM_WTSSESSION_CHANGE &&
      (k == WTS_SESSION_LOCK || k == WTS_CONSOLE_DISCONNECT ||
       k == WTS_REMOTE_DISCONNECT)) {
    hide();
    send(Session);
  }
  if (m == WM_HOTKEY && k == HOT && s.registered &&
      (LOWORD(l) & ~MOD_NOREPEAT) == s.mods && HIWORD(l) == s.key) {
    send(Toggle);
    return 0;
  }
  if (m == TRAY) {
    if (l == WM_LBUTTONUP)
      send(Open);
    if (l == WM_RBUTTONUP || l == WM_CONTEXTMENU)
      popup();
    return 0;
  }
  if (m == WM_CLOSE && !s.closeTray && s.editing && s.dirty) {
    send(Exit);
    return 0;
  }
  if (s.tray &&
      ((s.closeTray && m == WM_CLOSE) ||
       (s.minTray && m == WM_SYSCOMMAND && (k & 0xfff0) == SC_MINIMIZE))) {
    send(HideMain);
    return 0;
  }
  if (s.minTray && s.tray && m == WM_SIZE && k == SIZE_MINIMIZED)
    send(HideMain);
  return DefSubclassProc(w, m, k, l);
}
} // namespace
extern "C" {
bool cq_start(HWND w, void (*wake)(void *), void *data) {
  if (!w || s.root || !SetWindowSubclass(w, host, 0x451, 0))
    return false;
  s.root = w;
  s.wake = wake;
  s.data = data;
  s.taskbar = RegisterWindowMessage(L"TaskbarCreated");
  WTSRegisterSessionNotification(w, NOTIFY_FOR_THIS_SESSION);
  auto &i = s.icon;
  i.cbSize = sizeof(i);
  i.hWnd = w;
  i.uID = 91;
  i.uFlags = NIF_ICON | NIF_MESSAGE | NIF_TIP;
  i.uCallbackMessage = TRAY;
  i.hIcon = (HICON)SendMessage(w, WM_GETICON, ICON_SMALL, 0);
  if (!i.hIcon)
    i.hIcon = LoadIcon(nullptr, IDI_APPLICATION);
  wcscpy_s(i.szTip, L"Cairn");
  return true;
}
int cq_config(bool close, bool min, UINT mods, UINT key) {
  if (!s.root)
    return 3;
  if (!tray(close || min))
    return 1;
  s.closeTray = close;
  s.minTray = min;
  if (s.registered && (mods != s.mods || key != s.key)) {
    UnregisterHotKey(s.root, HOT);
    s.registered = false;
  }
  if (key && !s.registered) {
    if (!RegisterHotKey(s.root, HOT, mods | MOD_NOREPEAT, key))
      return 2;
    s.registered = true;
    s.mods = mods;
    s.key = key;
  }
  return 0;
}
void cq_hide() { hide(); }
void cq_stop() {
  if (!s.root)
    return;
  hide();
  cq_config(false, false, 0, 0);
  WTSUnRegisterSessionNotification(s.root);
  RemoveWindowSubclass(s.root, host, 0x451);
  if (s.panel)
    DestroyWindow(s.panel);
  for (auto f : {s.normal, s.large, s.caption, s.bold})
    if (f)
      DeleteObject(f);
  s = State{};
}
int cq_event() {
  if (s.events.empty())
    return 0;
  int e = s.events.front();
  s.events.pop_front();
  return e;
}
void cq_open() {
  ShowWindow(s.root, SW_RESTORE);
  SetForegroundWindow(s.root);
}
void cq_background() {
  if (s.tray)
    ShowWindow(s.root, SW_HIDE);
}
bool cq_show() {
  if (!panel())
    return false;
  place(true);
  ShowWindow(s.panel, SW_SHOW);
  SetForegroundWindow(s.panel);
  SetFocus(s.field[0]);
  return true;
}
void cq_row(int i, LPCWSTR title, LPCWSTR detail) {
  wcsncpy_s(s.rows[i].title, title, _TRUNCATE);
  wcsncpy_s(s.rows[i].detail, detail, _TRUNCATE);
}
void cq_results(int total, int current, int selected, int count) {
  s.count = count;
  s.current = current;
  s.selected = selected;
  s.total = total;
  s.hover = -1;
  for (int i = count; i < 5; i++)
    SecureZeroMemory(&s.rows[i], sizeof(Row));
  *s.status = 0;
  if (s.panel)
    for (int i = 0; i < 4; i++)
      EnableWindow(s.buttons[i], count > 0);
  redraw();
}
void cq_message(LPCWSTR msg, bool confirm) {
  wcsncpy_s(s.status, msg, _TRUNCATE);
  if (s.confirm != confirm) {
    s.confirm = confirm;
    layout();
    SetFocus(confirm ? s.buttons[5] : s.field[0]);
  }
  redraw();
}
void cq_edit(LPCWSTR title, LPCWSTR user) {
  wipeFields(1);
  s.editing = title != nullptr;
  s.dirty = false;
  *s.status = 0;
  if (title) {
    s.quiet = true;
    SetWindowText(s.field[1], title);
    SetWindowText(s.field[2], user);
    s.quiet = false;
  }
  layout();
  SetFocus(s.field[s.editing ? 1 : 0]);
}
bool cq_dirty() { return s.dirty; }
int cq_read(int i, wchar_t *out, int n) {
  return GetWindowText(s.field[i], out, n);
}
}
