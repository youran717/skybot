/* SkyBOT Windows 免安装启动器
 * exe 尾部附加一个 stored（不压缩）zip payload：runtime/（Python embeddable）
 * + app/（应用代码）。首次运行解压到 exe 同目录 skybot-data，之后版本一致
 * 就直接拉起 runtime\pythonw.exe app\main.py。配置数据都在 skybot-data，
 * 更新 exe 只覆盖 runtime/app，不动用户数据。
 * 同一份代码可在 Linux 编译测试解压逻辑（SKYBOT_LAUNCH=1 时 exec python3）。
 */
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <stdint.h>
#include <sys/stat.h>

#define SKYBOT_VERSION "1.0.0-installer-fix4"
#define PAYLOAD_MARKER "SKYBOT_PAYLOAD_V1"

#ifdef _WIN32
#define _WIN32_IE 0x0600
#include <windows.h>
#include <direct.h>
#include <shlobj.h>
#include <commctrl.h>
#include <tlhelp32.h>
#include <objbase.h>
#define PATH_SEP '\\'
#else
#include <unistd.h>
#include <limits.h>
#include <errno.h>
#define PATH_SEP '/'
#endif

static uint32_t crc_table[256];
static int crc_ready = 0;
static uint32_t crc32_of(const unsigned char *buf, size_t len) {
    if (!crc_ready) {
        for (uint32_t n = 0; n < 256; n++) {
            uint32_t c = n;
            for (int k = 0; k < 8; k++)
                c = (c & 1) ? (0xEDB88320u ^ (c >> 1)) : (c >> 1);
            crc_table[n] = c;
        }
        crc_ready = 1;
    }
    uint32_t c = 0xFFFFFFFFu;
    for (size_t i = 0; i < len; i++)
        c = crc_table[(c ^ buf[i]) & 0xFF] ^ (c >> 8);
    return c ^ 0xFFFFFFFFu;
}

static uint16_t rd16(const unsigned char *p) { return p[0] | (p[1] << 8); }
static uint32_t rd32(const unsigned char *p) {
    return p[0] | (p[1] << 8) | ((uint32_t)p[2] << 16) | ((uint32_t)p[3] << 24);
}

/* 建目录（含父级），path 用 '/' 分隔的相对或绝对路径 */
static void mkdirs(char *path) {
    for (char *p = path + 1; *p; p++) {
        if (*p == '/' || *p == '\\') {
            char save = *p;
            *p = 0;
#ifdef _WIN32
            _mkdir(path);
#else
            mkdir(path, 0755);
#endif
            *p = save;
        }
    }
#ifdef _WIN32
    _mkdir(path);
#else
    mkdir(path, 0755);
#endif
}

static int write_file(const char *path, const unsigned char *data, size_t len) {
    char dir[4096];
    snprintf(dir, sizeof(dir), "%s", path);
    char *slash = strrchr(dir, '/');
    char *bslash = strrchr(dir, '\\');
    if (bslash > slash) slash = bslash;
    if (slash) { *slash = 0; mkdirs(dir); }
    FILE *f = fopen(path, "wb");
    if (!f) return -1;
    if (len && fwrite(data, 1, len, f) != len) { fclose(f); return -1; }
    fclose(f);
    return 0;
}

/* 安装进度回调（安装窗口用），NULL 时不报告 */
static void (*g_extract_progress)(int done, int total, const char *name) = NULL;

/* 从 exe 尾部 zip 解压到 dest_dir，返回解压文件数，失败 -1 */
static int extract_payload(FILE *f, const char *dest_dir) {
    if (!f) return -1;
    fseek(f, 0, SEEK_END);
    long size = ftell(f);
    if (size < 22) { fclose(f); return -1; }
    long tail_len = size > 65557 ? 65557 : size;
    unsigned char *tail = malloc(tail_len);
    fseek(f, size - tail_len, SEEK_SET);
    if (fread(tail, 1, tail_len, f) != (size_t)tail_len) { fclose(f); free(tail); return -1; }
    /* 找 EOCD */
    long eocd = -1;
    for (long i = tail_len - 22; i >= 0; i--) {
        if (rd32(tail + i) == 0x06054b50u) { eocd = i; break; }
    }
    if (eocd < 0) { fclose(f); free(tail); return -1; }
    uint16_t count = rd16(tail + eocd + 10);
    uint32_t cd_size = rd32(tail + eocd + 12);
    uint32_t cd_off = rd32(tail + eocd + 16);
    /* zip 数据在 exe 中的起始偏移 = EOCD位置 - cd_size - cd_off */
    long eocd_abs = size - tail_len + eocd;
    long zip_base = eocd_abs - (long)cd_size - (long)cd_off;
    if (zip_base < 0) { fclose(f); free(tail); return -1; }
    unsigned char *cd = malloc(cd_size);
    fseek(f, zip_base + cd_off, SEEK_SET);
    if (fread(cd, 1, cd_size, f) != cd_size) { fclose(f); free(tail); free(cd); return -1; }
    free(tail);

    int done = 0;
    uint32_t pos = 0;
    for (int i = 0; i < count; i++) {
        if (pos + 46 > cd_size || rd32(cd + pos) != 0x02014b50u) break;
        uint16_t method = rd16(cd + pos + 10);
        uint32_t crc = rd32(cd + pos + 16);
        uint32_t comp_size = rd32(cd + pos + 20);
        uint16_t name_len = rd16(cd + pos + 28);
        uint16_t extra_len = rd16(cd + pos + 30);
        uint16_t comment_len = rd16(cd + pos + 32);
        uint32_t local_off = rd32(cd + pos + 42);
        char name[1024];
        if (name_len >= sizeof(name)) { fclose(f); free(cd); return -1; }
        memcpy(name, cd + pos + 46, name_len);
        name[name_len] = 0;
        pos += 46 + name_len + extra_len + comment_len;
        if (method != 0) { fclose(f); free(cd); return -1; } /* 只支持 stored */
        if (name_len && name[name_len - 1] == '/') continue;  /* 目录 */
        if (strstr(name, "..")) continue;                     /* 防穿越 */
        /* 读 local header 定位数据 */
        unsigned char lh[30];
        fseek(f, zip_base + local_off, SEEK_SET);
        if (fread(lh, 1, 30, f) != 30 || rd32(lh) != 0x04034b50u) {
            fclose(f); free(cd); return -1;
        }
        long data_off = zip_base + local_off + 30 + rd16(lh + 26) + rd16(lh + 28);
        unsigned char *data = malloc(comp_size ? comp_size : 1);
        fseek(f, data_off, SEEK_SET);
        if (comp_size && fread(data, 1, comp_size, f) != comp_size) {
            free(data); fclose(f); free(cd); return -1;
        }
        if (crc32_of(data, comp_size) != crc) {
            free(data); fclose(f); free(cd); return -1;
        }
        char out[4096];
        snprintf(out, sizeof(out), "%s/%s", dest_dir, name);
        if (write_file(out, data, comp_size) != 0) {
            free(data); fclose(f); free(cd); return -2;
        }
        free(data);
        done++;
        if (g_extract_progress) g_extract_progress(done, count, name);
    }
    fclose(f);
    free(cd);
    return done;
}

static int read_version_marker(const char *data_dir, char *buf, size_t cap) {
    char path[4096];
    snprintf(path, sizeof(path), "%s/.version", data_dir);
    FILE *f = fopen(path, "rb");
    if (!f) return -1;
    size_t n = fread(buf, 1, cap - 1, f);
    fclose(f);
    buf[n] = 0;
    return 0;
}

#ifdef _WIN32
static void show_error(const wchar_t *msg) {
    MessageBoxW(NULL, msg, L"SkyBOT", MB_OK | MB_ICONERROR);
}
/* ---- 原生应用程序窗口（WebView2 嵌入，不打开浏览器） ---- */
#include <winsock2.h>
#include <ws2tcpip.h>
#include "webview2/WebView2.h"

static HWND g_hwnd = NULL;
static ICoreWebView2Controller *g_controller = NULL;
static ICoreWebView2 *g_webview = NULL;
static HANDLE g_python = NULL;
static int g_own_backend = 1;
static wchar_t g_url[128] = L"http://127.0.0.1:7493/";
/* 启动状态：窗口先开出来显示这个，后台在工作线程里等，鼠标不再干转圈 */
#define WM_APP_BACKEND_READY (WM_APP + 10)
#define WM_APP_BACKEND_FAIL  (WM_APP + 11)
#define WM_APP_STATUS        (WM_APP + 12)
static wchar_t g_dir_w[MAX_PATH];
static wchar_t g_status[256] = L"SkyBOT 正在启动，请稍等…";
static void launcher_log(const char *msg) {
    if (!g_dir_w[0]) return;
    wchar_t logs[MAX_PATH], path[MAX_PATH];
    _snwprintf(logs, MAX_PATH, L"%s\\skybot-data\\logs", g_dir_w);
    CreateDirectoryW(logs, NULL);
    _snwprintf(path, MAX_PATH, L"%s\\launcher.log", logs);
    FILE *f = _wfopen(path, L"ab");
    if (f) { fprintf(f, "%s\r\n", msg); fclose(f); }
}

typedef HRESULT (STDMETHODCALLTYPE *CreateEnvFn)(PCWSTR, PCWSTR,
    ICoreWebView2EnvironmentOptions *,
    ICoreWebView2CreateCoreWebView2EnvironmentCompletedHandler *);

/* QI 必须按 IID 认：旧版对任何接口都返回自己，WebView2 问到别的接口
 * 会按不存在的方法表调用，窗口可能直接崩掉、表现为打不开。 */
static HRESULT STDMETHODCALLTYPE handler_qi_env(void *self, REFIID riid, void **ppv) {
    if (!ppv) return E_POINTER;
    *ppv = NULL;
    if (IsEqualIID(riid, &IID_IUnknown) ||
        IsEqualIID(riid, &IID_ICoreWebView2CreateCoreWebView2EnvironmentCompletedHandler)) {
        *ppv = self; return S_OK;
    }
    return E_NOINTERFACE;
}
static HRESULT STDMETHODCALLTYPE handler_qi_ctrl(void *self, REFIID riid, void **ppv) {
    if (!ppv) return E_POINTER;
    *ppv = NULL;
    if (IsEqualIID(riid, &IID_IUnknown) ||
        IsEqualIID(riid, &IID_ICoreWebView2CreateCoreWebView2ControllerCompletedHandler)) {
        *ppv = self; return S_OK;
    }
    return E_NOINTERFACE;
}
static ULONG STDMETHODCALLTYPE handler_addref(void *self) { (void)self; return 2; }
static ULONG STDMETHODCALLTYPE handler_release(void *self) { (void)self; return 1; }

static HRESULT STDMETHODCALLTYPE controller_done(
    ICoreWebView2CreateCoreWebView2ControllerCompletedHandler *self,
    HRESULT result, ICoreWebView2Controller *controller) {
    (void)self;
    if (FAILED(result) || !controller) {
        MessageBoxW(g_hwnd, L"SkyBOT 窗口创建失败。\n\n中文提示：请确认系统已安装 Microsoft Edge WebView2 Runtime（Windows 11 自带），然后重新打开 SkyBOT。",
                    L"SkyBOT", MB_OK | MB_ICONERROR);
        DestroyWindow(g_hwnd); return S_OK;
    }
    g_controller = controller;
    controller->lpVtbl->AddRef(controller);
    controller->lpVtbl->get_CoreWebView2(controller, &g_webview);
    RECT rc; GetClientRect(g_hwnd, &rc);
    rc.top += 52; /* 顶部服务按钮栏 */
    controller->lpVtbl->put_Bounds(controller, rc);
    controller->lpVtbl->put_IsVisible(controller, TRUE);
    if (g_webview) {
        ICoreWebView2Settings *settings = NULL;
        if (SUCCEEDED(g_webview->lpVtbl->get_Settings(g_webview, &settings)) && settings) {
            settings->lpVtbl->put_AreDefaultContextMenusEnabled(settings, FALSE);
            settings->lpVtbl->put_IsStatusBarEnabled(settings, FALSE);
            settings->lpVtbl->Release(settings);
        }
        g_webview->lpVtbl->Navigate(g_webview, g_url);
    }
    return S_OK;
}
static ICoreWebView2CreateCoreWebView2ControllerCompletedHandlerVtbl g_ctrl_vtbl = {
    (void*)handler_qi_ctrl, (void*)handler_addref, (void*)handler_release, controller_done
};
static ICoreWebView2CreateCoreWebView2ControllerCompletedHandler g_ctrl_handler = { &g_ctrl_vtbl };

static HRESULT STDMETHODCALLTYPE env_done(
    ICoreWebView2CreateCoreWebView2EnvironmentCompletedHandler *self,
    HRESULT result, ICoreWebView2Environment *env) {
    (void)self;
    if (FAILED(result) || !env) {
        MessageBoxW(g_hwnd, L"SkyBOT 窗口引擎启动失败。\n\n中文提示：请安装 Microsoft Edge WebView2 Runtime 后再打开 SkyBOT（不会改用浏览器）。",
                    L"SkyBOT", MB_OK | MB_ICONERROR);
        DestroyWindow(g_hwnd); return S_OK;
    }
    return env->lpVtbl->CreateCoreWebView2Controller(env, g_hwnd, &g_ctrl_handler);
}
static ICoreWebView2CreateCoreWebView2EnvironmentCompletedHandlerVtbl g_env_vtbl = {
    (void*)handler_qi_env, (void*)handler_addref, (void*)handler_release, env_done
};
static ICoreWebView2CreateCoreWebView2EnvironmentCompletedHandler g_env_handler = { &g_env_vtbl };

static void init_webview(void); /* 后台就绪后在 UI 线程创建 WebView2 */

/* ---- 服务按钮栏：启动 / 关闭 / 重启服务 + 关闭所有窗口和任务 ---- */
#define TOOLBAR_H 52
#define IDC_SVC_START   2001
#define IDC_SVC_STOP    2002
#define IDC_SVC_RESTART 2003
#define IDC_QUIT_ALL    2004
#define IDC_SVC_STATUS  2005
static HWND g_btn_start = NULL, g_btn_stop = NULL, g_btn_restart = NULL;
static HWND g_btn_quitall = NULL, g_lbl_status = NULL;
static int g_backend_running = 0;
static int g_backend_starting = 0;
static int g_backend_port = 0;
static wchar_t g_self_w[MAX_PATH]; /* 安装窗口也要用 */
static int scan_backend_once(void);
static DWORD WINAPI startup_worker(LPVOID arg);

static void update_service_buttons(void) {
    if (g_btn_start) EnableWindow(g_btn_start, !g_backend_running && !g_backend_starting);
    if (g_btn_stop) EnableWindow(g_btn_stop, g_backend_running && !g_backend_starting);
    if (g_btn_restart) EnableWindow(g_btn_restart, !g_backend_starting);
    if (g_btn_quitall) EnableWindow(g_btn_quitall, TRUE);
    if (g_lbl_status) {
        wchar_t text[160];
        if (g_backend_starting)
            _snwprintf(text, 160, L"服务状态：启动中…");
        else if (g_backend_running)
            _snwprintf(text, 160, L"服务状态：运行中（端口 %d）", g_backend_port);
        else
            _snwprintf(text, 160, L"服务状态：已关闭，点「启动服务」打开");
        SetWindowTextW(g_lbl_status, text);
    }
}

static void layout_toolbar(HWND hwnd) {
    RECT rc; GetClientRect(hwnd, &rc);
    int y = 9, h = 34;
    if (g_btn_start) MoveWindow(g_btn_start, 10, y, 104, h, TRUE);
    if (g_btn_stop) MoveWindow(g_btn_stop, 122, y, 104, h, TRUE);
    if (g_btn_restart) MoveWindow(g_btn_restart, 234, y, 104, h, TRUE);
    if (g_btn_quitall) MoveWindow(g_btn_quitall, 346, y, 196, h, TRUE);
    if (g_lbl_status) {
        int lw = rc.right - 556;
        if (lw < 80) lw = 80;
        MoveWindow(g_lbl_status, 552, y + 7, lw, 22, TRUE);
    }
}

static int path_prefix_ci(const wchar_t *path, const wchar_t *prefix) {
    size_t n = wcslen(prefix);
    return _wcsnicmp(path, prefix, n) == 0;
}
static const wchar_t *path_basename(const wchar_t *path) {
    const wchar_t *b = wcsrchr(path, L'\\');
    return b ? b + 1 : path;
}
static void terminate_pid(DWORD pid) {
    if (!pid || pid == GetCurrentProcessId()) return;
    HANDLE h = OpenProcess(PROCESS_TERMINATE | SYNCHRONIZE, FALSE, pid);
    if (h) {
        TerminateProcess(h, 0);
        WaitForSingleObject(h, 2000);
        CloseHandle(h);
    }
}
/* 先调后台自己的 /api/quit 正常停（机器人连接一起关），停不掉再杀进程 */
static void http_quit_backend(int port) {
    SOCKET sk = socket(AF_INET, SOCK_STREAM, IPPROTO_TCP);
    if (sk == INVALID_SOCKET) return;
    DWORD timeout = 600;
    setsockopt(sk, SOL_SOCKET, SO_RCVTIMEO, (const char *)&timeout, sizeof(timeout));
    setsockopt(sk, SOL_SOCKET, SO_SNDTIMEO, (const char *)&timeout, sizeof(timeout));
    struct sockaddr_in addr; memset(&addr, 0, sizeof(addr));
    addr.sin_family = AF_INET; addr.sin_port = htons((u_short)port);
    addr.sin_addr.s_addr = inet_addr("127.0.0.1");
    if (connect(sk, (struct sockaddr *)&addr, sizeof(addr)) == 0) {
        const char *req = "POST /api/quit HTTP/1.0\r\nHost: 127.0.0.1\r\n"
                          "X-Skybot: 1\r\nContent-Length: 0\r\nConnection: close\r\n\r\n";
        send(sk, req, (int)strlen(req), 0);
        char buf[512];
        recv(sk, buf, sizeof(buf), 0);
    }
    closesocket(sk);
}
static void kill_runtime_pythons(void) {
    if (g_python) {
        if (WaitForSingleObject(g_python, 0) != WAIT_OBJECT_0)
            TerminateProcess(g_python, 0);
        WaitForSingleObject(g_python, 2000);
        CloseHandle(g_python);
        g_python = NULL;
    }
    wchar_t runtime_prefix[MAX_PATH];
    _snwprintf(runtime_prefix, MAX_PATH, L"%s\\skybot-data\\runtime\\", g_dir_w);
    HANDLE snap = CreateToolhelp32Snapshot(TH32CS_SNAPPROCESS, 0);
    if (snap == INVALID_HANDLE_VALUE) return;
    PROCESSENTRY32W pe; pe.dwSize = sizeof(pe);
    if (Process32FirstW(snap, &pe)) {
        do {
            if (pe.th32ProcessID == GetCurrentProcessId()) continue;
            const wchar_t *base = pe.szExeFile;
            if (_wcsicmp(base, L"pythonw.exe") != 0 &&
                _wcsicmp(base, L"python.exe") != 0) continue;
            HANDLE h = OpenProcess(PROCESS_QUERY_LIMITED_INFORMATION | PROCESS_TERMINATE,
                                   FALSE, pe.th32ProcessID);
            if (!h) continue;
            wchar_t img[MAX_PATH]; DWORD cap = MAX_PATH;
            if (QueryFullProcessImageNameW(h, 0, img, &cap) &&
                path_prefix_ci(img, runtime_prefix)) {
                TerminateProcess(h, 0);
                WaitForSingleObject(h, 2000);
            }
            CloseHandle(h);
        } while (Process32NextW(snap, &pe));
    }
    CloseHandle(snap);
}
/* 关闭服务：正常退出优先，超时强杀本安装目录的后台 Python 任务 */
static void stop_backend_tasks(void) {
    WSADATA wsa; WSAStartup(MAKEWORD(2, 2), &wsa);
    int port = scan_backend_once();
    if (port) {
        http_quit_backend(port);
        for (int i = 0; i < 20 && scan_backend_once(); i++) Sleep(100);
    }
    if (scan_backend_once() || g_python) kill_runtime_pythons();
    for (int i = 0; i < 20 && scan_backend_once(); i++) Sleep(100);
    launcher_log("backend stopped by service button");
}
static BOOL CALLBACK close_other_windows_cb(HWND hwnd, LPARAM lp) {
    (void)lp;
    if (hwnd == g_hwnd) return TRUE;
    wchar_t cls[128];
    if (!GetClassNameW(hwnd, cls, 128)) return TRUE;
    if (wcscmp(cls, L"SkyBOTNativeWindow") != 0 &&
        wcscmp(cls, L"SkyBOTInstaller") != 0) return TRUE;
    DWORD pid = 0;
    GetWindowThreadProcessId(hwnd, &pid);
    terminate_pid(pid);
    return TRUE;
}
static void kill_other_launchers(void) {
    wchar_t installed_exe[MAX_PATH];
    _snwprintf(installed_exe, MAX_PATH, L"%s\\SkyBOT.exe", g_dir_w);
    DWORD targets[64]; int ntargets = 0;
    HANDLE snap = CreateToolhelp32Snapshot(TH32CS_SNAPPROCESS, 0);
    if (snap == INVALID_HANDLE_VALUE) return;
    PROCESSENTRY32W pe; pe.dwSize = sizeof(pe);
    if (Process32FirstW(snap, &pe)) {
        do {
            if (pe.th32ProcessID == GetCurrentProcessId()) continue;
            HANDLE h = OpenProcess(PROCESS_QUERY_LIMITED_INFORMATION, FALSE, pe.th32ProcessID);
            if (!h) continue;
            wchar_t img[MAX_PATH]; DWORD cap = MAX_PATH;
            if (QueryFullProcessImageNameW(h, 0, img, &cap) &&
                (_wcsicmp(img, g_self_w) == 0 || _wcsicmp(img, installed_exe) == 0)) {
                if (ntargets < 64) targets[ntargets++] = pe.th32ProcessID;
            }
            CloseHandle(h);
        } while (Process32NextW(snap, &pe));
    }
    CloseHandle(snap);
    for (int i = 0; i < ntargets; i++) terminate_pid(targets[i]);
    /* 顺带清掉那些窗口留下的 WebView2 子进程 */
    snap = CreateToolhelp32Snapshot(TH32CS_SNAPPROCESS, 0);
    if (snap == INVALID_HANDLE_VALUE) return;
    pe.dwSize = sizeof(pe);
    if (Process32FirstW(snap, &pe)) {
        do {
            if (_wcsicmp(pe.szExeFile, L"msedgewebview2.exe") != 0) continue;
            for (int i = 0; i < ntargets; i++)
                if (pe.th32ParentProcessID == targets[i])
                    terminate_pid(pe.th32ProcessID);
        } while (Process32NextW(snap, &pe));
    }
    CloseHandle(snap);
}
/* 关闭所有窗口和任务：其它 SkyBOT 窗口 + 后台服务，调用方再关自己窗口 */
static void close_all_tasks(void) {
    EnumWindows(close_other_windows_cb, 0);
    kill_other_launchers();
    stop_backend_tasks();
    launcher_log("close all windows and tasks");
}
static void start_service_thread(int wait_free) {
    g_backend_starting = 1;
    g_backend_running = 0;
    update_service_buttons();
    wcsncpy(g_status, L"SkyBOT 正在启动服务，请稍等…", 255);
    if (g_hwnd) InvalidateRect(g_hwnd, NULL, TRUE);
    CreateThread(NULL, 0, startup_worker, (LPVOID)(INT_PTR)wait_free, 0, NULL);
}



static LRESULT CALLBACK skybot_wndproc(HWND hwnd, UINT msg, WPARAM wp, LPARAM lp) {
    if (msg == WM_CREATE) {
        HFONT font = CreateFontW(-15, 0, 0, 0, FW_NORMAL, 0, 0, 0,
                                 DEFAULT_CHARSET, OUT_DEFAULT_PRECIS,
                                 CLIP_DEFAULT_PRECIS, CLEARTYPE_QUALITY,
                                 DEFAULT_PITCH, L"Microsoft YaHei");
        HINSTANCE inst = GetModuleHandleW(NULL);
        g_btn_start = CreateWindowExW(0, L"BUTTON", L"▶ 启动服务",
            WS_CHILD | WS_VISIBLE | BS_PUSHBUTTON, 10, 9, 104, 34, hwnd,
            (HMENU)(INT_PTR)IDC_SVC_START, inst, NULL);
        g_btn_stop = CreateWindowExW(0, L"BUTTON", L"■ 关闭服务",
            WS_CHILD | WS_VISIBLE | BS_PUSHBUTTON, 122, 9, 104, 34, hwnd,
            (HMENU)(INT_PTR)IDC_SVC_STOP, inst, NULL);
        g_btn_restart = CreateWindowExW(0, L"BUTTON", L"↻ 重启服务",
            WS_CHILD | WS_VISIBLE | BS_PUSHBUTTON, 234, 9, 104, 34, hwnd,
            (HMENU)(INT_PTR)IDC_SVC_RESTART, inst, NULL);
        g_btn_quitall = CreateWindowExW(0, L"BUTTON", L"✕ 关闭所有窗口和任务",
            WS_CHILD | WS_VISIBLE | BS_PUSHBUTTON, 346, 9, 196, 34, hwnd,
            (HMENU)(INT_PTR)IDC_QUIT_ALL, inst, NULL);
        g_lbl_status = CreateWindowExW(0, L"STATIC", L"服务状态：启动中…",
            WS_CHILD | WS_VISIBLE | SS_LEFT, 552, 16, 400, 22, hwnd,
            (HMENU)(INT_PTR)IDC_SVC_STATUS, inst, NULL);
        HWND ctrls[] = {g_btn_start, g_btn_stop, g_btn_restart, g_btn_quitall, g_lbl_status};
        for (size_t i = 0; i < sizeof(ctrls)/sizeof(ctrls[0]); i++)
            if (ctrls[i]) SendMessageW(ctrls[i], WM_SETFONT, (WPARAM)font, TRUE);
        layout_toolbar(hwnd);
        update_service_buttons();
        return 0;
    }
    if (msg == WM_CTLCOLORSTATIC) {
        HDC hdc = (HDC)wp;
        SetTextColor(hdc, RGB(0xF4, 0xF1, 0xFF));
        SetBkMode(hdc, TRANSPARENT);
        static HBRUSH bg = NULL;
        if (!bg) bg = CreateSolidBrush(RGB(0x17, 0x16, 0x2B));
        return (LRESULT)bg;
    }
    if (msg == WM_COMMAND) {
        int id = LOWORD(wp);
        if (id == IDC_SVC_START) {
            if (g_backend_running) {
                if (g_webview) g_webview->lpVtbl->Navigate(g_webview, g_url);
            } else if (!g_backend_starting) {
                start_service_thread(0);
            }
            return 0;
        }
        if (id == IDC_SVC_STOP) {
            if (g_backend_running && !g_backend_starting) {
                SetWindowTextW(g_lbl_status, L"服务状态：正在关闭…");
                UpdateWindow(hwnd);
                stop_backend_tasks();
                g_backend_running = 0; g_backend_port = 0;
                wcsncpy(g_status, L"SkyBOT 服务已关闭，点上方「启动服务」重新打开", 255);
                if (g_webview)
                    g_webview->lpVtbl->Navigate(g_webview,
                        L"data:text/html;charset=utf-8,%3Cbody%20style%3D%22margin:0;background:%2317162B;color:%23F4F1FF;font-family:Microsoft%20YaHei;display:grid;place-items:center;height:100vh%22%3E%3Ch2%3ESkyBOT%20%E6%9C%8D%E5%8A%A1%E5%B7%B2%E5%85%B3%E9%97%AD%3C/h2%3E%3C/body%3E");
                update_service_buttons();
                InvalidateRect(hwnd, NULL, TRUE);
            }
            return 0;
        }
        if (id == IDC_SVC_RESTART) {
            if (!g_backend_starting) {
                SetWindowTextW(g_lbl_status, L"服务状态：正在重启…");
                UpdateWindow(hwnd);
                if (g_backend_running) stop_backend_tasks();
                g_backend_running = 0; g_backend_port = 0;
                start_service_thread(1);
            }
            return 0;
        }
        if (id == IDC_QUIT_ALL) {
            close_all_tasks();
            DestroyWindow(hwnd);
            return 0;
        }
    }
    if (msg == WM_CLOSE) {
        /* 点窗口 X 也彻底关：所有 SkyBOT 窗口和后台任务一起关，不留残留 */
        close_all_tasks();
        DestroyWindow(hwnd);
        return 0;
    }
    if (msg == WM_SIZE) {
        layout_toolbar(hwnd);
        if (g_controller) {
            RECT rc; GetClientRect(hwnd, &rc);
            rc.top += TOOLBAR_H;
            g_controller->lpVtbl->put_Bounds(g_controller, rc);
        } else {
            InvalidateRect(hwnd, NULL, TRUE);
        }
        return 0;
    }
    if (msg == WM_PAINT && !g_controller) {
        PAINTSTRUCT ps;
        HDC hdc = BeginPaint(hwnd, &ps);
        RECT rc; GetClientRect(hwnd, &rc);
        HBRUSH bg = CreateSolidBrush(RGB(0x17, 0x16, 0x2B));
        FillRect(hdc, &rc, bg);
        DeleteObject(bg);
        SetBkMode(hdc, TRANSPARENT);
        SetTextColor(hdc, RGB(0xF4, 0xF1, 0xFF));
        HFONT font = CreateFontW(-20, 0, 0, 0, FW_NORMAL, 0, 0, 0,
                                 DEFAULT_CHARSET, OUT_DEFAULT_PRECIS,
                                 CLIP_DEFAULT_PRECIS, CLEARTYPE_QUALITY,
                                 DEFAULT_PITCH, L"Microsoft YaHei");
        HGDIOBJ old = SelectObject(hdc, font);
        rc.top += TOOLBAR_H;
        DrawTextW(hdc, g_status, -1, &rc,
                  DT_CENTER | DT_VCENTER | DT_SINGLELINE);
        SelectObject(hdc, old);
        DeleteObject(font);
        EndPaint(hwnd, &ps);
        return 0;
    }
    if (msg == WM_APP_STATUS) {
        wcsncpy(g_status, (const wchar_t *)lp, 255);
        g_status[255] = 0;
        InvalidateRect(hwnd, NULL, TRUE);
        return 0;
    }
    if (msg == WM_APP_BACKEND_READY) {
        _snwprintf(g_url, 128, L"http://127.0.0.1:%d/", (int)wp);
        g_backend_running = 1; g_backend_starting = 0; g_backend_port = (int)wp;
        wcsncpy(g_status, L"SkyBOT 正在打开控制台…", 255);
        update_service_buttons();
        InvalidateRect(hwnd, NULL, TRUE);
        if (g_controller && g_webview)
            g_webview->lpVtbl->Navigate(g_webview, g_url);
        else
            init_webview();
        return 0;
    }
    if (msg == WM_APP_BACKEND_FAIL) {
        const wchar_t *why =
            lp == 1 ? L"SkyBOT 首次解压失败。\n\n中文提示：请把 exe 放到一个能写文件的文件夹里（不要放系统目录），如果 SkyBOT 正在运行先退出再试。"
            : lp == 3 ? L"SkyBOT 启动失败：拉不起内置 Python。\n\n中文提示：删掉安装目录里的 skybot-data\\runtime 和 skybot-data\\app 文件夹，再重新双击 SkyBOT 解压；配置数据不在这两个文件夹里，不会丢。"
            : lp == 2 ? L"SkyBOT 后台刚启动就退出了。\n\n中文提示：打开安装目录 skybot-data\\logs\\launcher-python.log 看最后一行报错；常见原因是杀毒软件拦截内置 Python，请放行后重试。"
            : L"SkyBOT 后台启动超时（等了 60 秒）。\n\n中文提示：控制台端口 7493 附近可能被占用，或杀毒软件拦截了内置 Python，请放行后重试；日志在 skybot-data\\logs\\launcher-python.log。";
        g_backend_running = 0; g_backend_starting = 0; g_backend_port = 0;
        wcsncpy(g_status, L"SkyBOT 服务启动失败，处理好后点上方「启动服务」重试", 255);
        update_service_buttons();
        InvalidateRect(hwnd, NULL, TRUE);
        MessageBoxW(hwnd, why, L"SkyBOT", MB_OK | MB_ICONERROR);
        return 0;
    }
    if (msg == WM_DESTROY) {
        if (g_controller) { g_controller->lpVtbl->Close(g_controller); }
        if (g_own_backend && g_python) TerminateProcess(g_python, 0);
        PostQuitMessage(0);
        return 0;
    }
    return DefWindowProcW(hwnd, msg, wp, lp);
}

/* 扫一遍 7493-7502 找 SkyBOT 后台。连接必须带超时：旧版 connect 没超时，
 * 防火墙/杀软丢包时每个端口能卡二十多秒，十个端口就是鼠标一直转圈。 */
static int scan_backend_once(void) {
    for (int port = 7493; port <= 7502; port++) {
        SOCKET s = socket(AF_INET, SOCK_STREAM, IPPROTO_TCP);
        if (s == INVALID_SOCKET) continue;
        u_long nb = 1;
        ioctlsocket(s, FIONBIO, &nb);
        struct sockaddr_in addr; memset(&addr, 0, sizeof(addr));
        addr.sin_family = AF_INET; addr.sin_port = htons((u_short)port);
        addr.sin_addr.s_addr = inet_addr("127.0.0.1");
        int rc = connect(s, (struct sockaddr *)&addr, sizeof(addr));
        if (rc != 0) {
            if (WSAGetLastError() != WSAEWOULDBLOCK) { closesocket(s); continue; }
            fd_set wf; FD_ZERO(&wf); FD_SET(s, &wf);
            struct timeval tv; tv.tv_sec = 0; tv.tv_usec = 150000;
            if (select(0, NULL, &wf, NULL, &tv) <= 0) { closesocket(s); continue; }
            int err = 0; int elen = sizeof(err);
            getsockopt(s, SOL_SOCKET, SO_ERROR, (char *)&err, &elen);
            if (err != 0) { closesocket(s); continue; }
        }
        nb = 0; ioctlsocket(s, FIONBIO, &nb);
        DWORD timeout = 400;
        setsockopt(s, SOL_SOCKET, SO_RCVTIMEO, (const char *)&timeout, sizeof(timeout));
        setsockopt(s, SOL_SOCKET, SO_SNDTIMEO, (const char *)&timeout, sizeof(timeout));
        const char *req = "GET /api/ping HTTP/1.0\r\nHost: 127.0.0.1\r\nConnection: close\r\n\r\n";
        send(s, req, (int)strlen(req), 0);
        /* 必须循环 recv 收完整响应：旧版只 recv 一次，HTTP 头和 JSON 正文
         * 可能分两个包到，第一包只有响应头、没有 "skybot" 字样，于是
         * 明明后台已在运行却扫不到，新拉的 Python 因单实例退出后就被
         * 误报成「后台刚启动就退出了」。 */
        char buf[4096];
        int total = 0;
        while (total < (int)sizeof(buf) - 1) {
            int n = recv(s, buf + total, (int)sizeof(buf) - 1 - total, 0);
            if (n <= 0) break;
            total += n;
            buf[total] = 0;
            if (strstr(buf, "skybot")) break;
        }
        closesocket(s);
        if (total > 0) { buf[total] = 0; if (strstr(buf, "skybot")) return port; }
    }
    return 0;
}

/* g_self_w 已在服务按钮栏处定义 */

/* 工作线程：解压 -> 拉起 Python -> 等后台。窗口已经开着显示状态，不卡 UI。
 * Python 输出重定向到日志文件，pythonw 崩了也能看到原因，不再干等。 */
static DWORD WINAPI startup_worker(LPVOID arg) {
    int wait_free = (int)(INT_PTR)arg; /* 重启时先等旧后台端口释放 */
    if (wait_free) {
        WSADATA wsa1; WSAStartup(MAKEWORD(2, 2), &wsa1);
        for (int i = 0; i < 20 && scan_backend_once(); i++) Sleep(250);
    }
    /* 单实例预检：先扫已有后台，有就直接连已有控制台，不再重复拉
     * Python（新 Python 会因单实例检测自己退出，旧版把这个正常退出
     * 误报成后台崩溃）。关窗口时也不能杀掉先前已在运行的后台。 */
    {
        WSADATA wsa0; WSAStartup(MAKEWORD(2, 2), &wsa0);
        int existing = scan_backend_once();
        if (!existing) { Sleep(300); existing = scan_backend_once(); }
        if (existing) {
            g_own_backend = 0;
            launcher_log("SkyBOT already running, connecting to existing console");
            PostMessageW(g_hwnd, WM_APP_STATUS, 0,
                         (LPARAM)L"检测到 SkyBOT 已在运行，正在打开已有控制台…");
            PostMessageW(g_hwnd, WM_APP_BACKEND_READY, (WPARAM)existing, 0);
            return 0;
        }
    }
    const char *data_dir = "skybot-data";
    char marker[128] = "";
    int need_extract = read_version_marker(data_dir, marker, sizeof(marker)) != 0 ||
                       strcmp(marker, SKYBOT_VERSION) != 0;
    if (need_extract) {
        PostMessageW(g_hwnd, WM_APP_STATUS, 0,
                     (LPARAM)L"SkyBOT 正在解压文件，第一次启动稍等…");
        char dd[64];
        snprintf(dd, sizeof(dd), "%s", data_dir);
        mkdirs(dd);
        int n = extract_payload(_wfopen(g_self_w, L"rb"), data_dir);
        if (n < 0) {
            PostMessageW(g_hwnd, WM_APP_BACKEND_FAIL, 0, 1);
            return 0;
        }
        char vpath[256];
        snprintf(vpath, sizeof(vpath), "%s/.version", data_dir);
        write_file(vpath, (const unsigned char *)SKYBOT_VERSION,
                   strlen(SKYBOT_VERSION));
    }
    PostMessageW(g_hwnd, WM_APP_STATUS, 0,
                 (LPARAM)L"SkyBOT 正在启动后台，请稍等…");
    wchar_t data_w[MAX_PATH];
    _snwprintf(data_w, MAX_PATH, L"%s\\skybot-data", g_dir_w);
    SetEnvironmentVariableW(L"SKYBOT_DATA_DIR", data_w);
    SetEnvironmentVariableW(L"SKYBOT_EXE", g_self_w);
    wchar_t logs_w[MAX_PATH], log_path[MAX_PATH];
    _snwprintf(logs_w, MAX_PATH, L"%s\\skybot-data\\logs", g_dir_w);
    CreateDirectoryW(logs_w, NULL);
    _snwprintf(log_path, MAX_PATH, L"%s\\launcher-python.log", logs_w);
    SECURITY_ATTRIBUTES sa; memset(&sa, 0, sizeof(sa));
    sa.nLength = sizeof(sa); sa.bInheritHandle = TRUE;
    HANDLE log_h = CreateFileW(log_path, FILE_APPEND_DATA,
                               FILE_SHARE_READ | FILE_SHARE_WRITE, &sa,
                               OPEN_ALWAYS, FILE_ATTRIBUTE_NORMAL, NULL);
    wchar_t pythonw[MAX_PATH], main_py[MAX_PATH], cmd[MAX_PATH * 3];
    _snwprintf(pythonw, MAX_PATH, L"%s\\skybot-data\\runtime\\pythonw.exe", g_dir_w);
    _snwprintf(main_py, MAX_PATH, L"%s\\skybot-data\\app\\main.py", g_dir_w);
    _snwprintf(cmd, MAX_PATH * 3, L"\"%s\" \"%s\" --data-dir \"%s\" --no-browser",
               pythonw, main_py, data_w);
    STARTUPINFOW si;
    PROCESS_INFORMATION pi;
    memset(&si, 0, sizeof(si));
    si.cb = sizeof(si);
    if (log_h != INVALID_HANDLE_VALUE) {
        si.dwFlags |= STARTF_USESTDHANDLES;
        si.hStdOutput = log_h;
        si.hStdError = log_h;
        si.hStdInput = GetStdHandle(STD_INPUT_HANDLE);
    }
    memset(&pi, 0, sizeof(pi));
    BOOL ok = CreateProcessW(pythonw, cmd, NULL, NULL, TRUE, 0, NULL,
                             g_dir_w, &si, &pi);
    if (log_h != INVALID_HANDLE_VALUE) CloseHandle(log_h);
    if (!ok) {
        PostMessageW(g_hwnd, WM_APP_BACKEND_FAIL, 0, 3);
        return 0;
    }
    if (g_python) CloseHandle(g_python);
    g_python = pi.hProcess;
    g_own_backend = 1;
    CloseHandle(pi.hThread);
    WSADATA wsa; WSAStartup(MAKEWORD(2, 2), &wsa);
    ULONGLONG deadline = GetTickCount64() + 60000;
    while (GetTickCount64() < deadline) {
        int port = scan_backend_once();
        if (port) {
            /* 后台在、但我们拉的 Python 已退出 = 用的是先前已在运行的后台，
             * 关窗口时不要把它杀掉 */
            if (WaitForSingleObject(g_python, 0) == WAIT_OBJECT_0)
                g_own_backend = 0;
            PostMessageW(g_hwnd, WM_APP_BACKEND_READY, (WPARAM)port, 0);
            return 0;
        }
        if (WaitForSingleObject(g_python, 0) == WAIT_OBJECT_0) {
            /* Python 已退出：很可能是单实例检测到已有后台后正常退出
             * （日志「SkyBOT 已经在运行，打开已有控制台」），不是崩溃。
             * 反复扫几秒确认已有控制台，扫到就直接连，扫不到才报错。 */
            for (int i = 0; i < 20 && !port; i++) {
                Sleep(250);
                port = scan_backend_once();
            }
            if (port) {
                g_own_backend = 0;
                launcher_log("python exited, existing console found, connecting");
                PostMessageW(g_hwnd, WM_APP_BACKEND_READY, (WPARAM)port, 0);
            } else {
                PostMessageW(g_hwnd, WM_APP_BACKEND_FAIL, 0, 2);
            }
            return 0;
        }
        Sleep(250);
    }
    PostMessageW(g_hwnd, WM_APP_BACKEND_FAIL, 0, 4);
    return 0;
}

static void init_webview(void) {
    wchar_t dll_path[MAX_PATH], user_data[MAX_PATH];
    _snwprintf(dll_path, MAX_PATH, L"%s\\skybot-data\\WebView2Loader.dll", g_dir_w);
    _snwprintf(user_data, MAX_PATH, L"%s\\skybot-data\\webview2-data", g_dir_w);
    HMODULE dll = LoadLibraryW(dll_path);
    if (!dll) {
        MessageBoxW(g_hwnd, L"SkyBOT 窗口组件缺失。\n\n中文提示：删掉安装目录 skybot-data 里的 runtime 和 app 文件夹后重新打开 SkyBOT 解压（配置在 skybot-data 根目录，不会丢）。",
                    L"SkyBOT", MB_OK | MB_ICONERROR);
        DestroyWindow(g_hwnd);
        return;
    }
    typedef HRESULT (STDMETHODCALLTYPE *GetVerFn)(PCWSTR, LPWSTR *);
    GetVerFn get_ver = (GetVerFn)GetProcAddress(dll, "GetAvailableCoreWebView2BrowserVersionString");
    LPWSTR ver = NULL;
    if (get_ver && (FAILED(get_ver(NULL, &ver)) || !ver)) {
        launcher_log("WebView2 Runtime not found");
        MessageBoxW(g_hwnd, L"SkyBOT 打不开：电脑里没有 Microsoft Edge WebView2 Runtime。\n\n中文提示：到微软官网下载安装 WebView2 Runtime（Evergreen），装完再打开 SkyBOT；不会改用浏览器。日志在 skybot-data\\logs\\launcher.log。",
                    L"SkyBOT", MB_OK | MB_ICONERROR);
        DestroyWindow(g_hwnd);
        return;
    }
    if (ver) CoTaskMemFree(ver);
    launcher_log("WebView2 Runtime found, creating window");
    CreateEnvFn create_env = (CreateEnvFn)GetProcAddress(dll, "CreateCoreWebView2EnvironmentWithOptions");
    if (!create_env || FAILED(create_env(NULL, user_data, NULL, &g_env_handler))) {
        MessageBoxW(g_hwnd, L"SkyBOT 窗口引擎启动失败。\n\n中文提示：请安装 Microsoft Edge WebView2 Runtime 后再打开 SkyBOT（不会改用浏览器）。",
                    L"SkyBOT", MB_OK | MB_ICONERROR);
        DestroyWindow(g_hwnd);
    }
}

static int run_native_window(HINSTANCE inst, const wchar_t *dir_w) {
    wcsncpy(g_dir_w, dir_w, MAX_PATH - 1);
    g_dir_w[MAX_PATH - 1] = 0;
    CoInitializeEx(NULL, COINIT_APARTMENTTHREADED);
    WNDCLASSW wc; memset(&wc, 0, sizeof(wc));
    wc.lpfnWndProc = skybot_wndproc;
    wc.hInstance = inst;
    wc.lpszClassName = L"SkyBOTNativeWindow";
    wc.hIcon = LoadIconW(inst, MAKEINTRESOURCEW(1));
    wc.hCursor = LoadCursorW(NULL, (LPCWSTR)MAKEINTRESOURCEW(32512)); /* IDC_ARROW */
    wc.hbrBackground = CreateSolidBrush(RGB(0x17, 0x16, 0x2B));
    RegisterClassW(&wc);
    /* 先开窗口再等后台：旧版等后台就绪才建窗口，等待期间没窗口、鼠标转圈 */
    g_hwnd = CreateWindowExW(0, wc.lpszClassName, L"SkyBOT",
        WS_OVERLAPPEDWINDOW, CW_USEDEFAULT, CW_USEDEFAULT, 1280, 860,
        NULL, NULL, inst, NULL);
    if (!g_hwnd) return 1;
    ShowWindow(g_hwnd, SW_SHOW);
    UpdateWindow(g_hwnd);
    SetForegroundWindow(g_hwnd);
    launcher_log("SkyBOT window opened, starting backend");
    g_backend_starting = 1;
    update_service_buttons();
    CreateThread(NULL, 0, startup_worker, NULL, 0, NULL);
    MSG msg;
    while (GetMessageW(&msg, NULL, 0, 0) > 0) {
        TranslateMessage(&msg);
        DispatchMessageW(&msg);
    }
    return 0;
}


/* ---- QQ 式安装窗口：自定义安装地址、浏览、解压进度、快捷方式 ---- */
#define WM_INSTALL_PROGRESS (WM_APP + 1)
#define WM_INSTALL_DONE     (WM_APP + 2)
#define IDC_PATH_EDIT   1001
#define IDC_BROWSE      1002
#define IDC_INSTALL     1003
#define IDC_CANCEL      1004
#define IDC_PROGRESS    1005
#define IDC_STATUS      1006
#define IDC_DESKTOP     1007
#define IDC_STARTMENU   1008
#define IDC_LAUNCH      1009
#define IDC_SPACE       1010

static HWND g_inst_hwnd = NULL;
static wchar_t g_install_dir[MAX_PATH];
static int g_installing = 0;
static int g_opt_desktop = 1, g_opt_startmenu = 1, g_opt_launch = 1;

static void mkdirs_w(wchar_t *path) {
    for (wchar_t *p = path + 3; *p; p++) {
        if (*p == L'\\' || *p == L'/') {
            wchar_t save = *p; *p = 0;
            CreateDirectoryW(path, NULL);
            *p = save;
        }
    }
    CreateDirectoryW(path, NULL);
}

static void default_install_dir(wchar_t *out, size_t cap) {
    /* 上次安装位置优先，其次 %LOCALAPPDATA%\Programs\SkyBOT（免管理员） */
    HKEY key;
    DWORD type = 0, size = (DWORD)(cap * sizeof(wchar_t));
    if (RegOpenKeyExW(HKEY_CURRENT_USER, L"Software\\SkyBOT", 0, KEY_READ, &key) == ERROR_SUCCESS) {
        if (RegQueryValueExW(key, L"InstallDir", NULL, &type, (BYTE *)out, &size) == ERROR_SUCCESS
            && type == REG_SZ && out[0]) { RegCloseKey(key); return; }
        RegCloseKey(key);
    }
    wchar_t local[MAX_PATH];
    if (SHGetFolderPathW(NULL, CSIDL_LOCAL_APPDATA, NULL, 0, local) == S_OK)
        _snwprintf(out, cap, L"%s\\Programs\\SkyBOT", local);
    else
        _snwprintf(out, cap, L"C:\\SkyBOT");
}

static void save_install_dir(const wchar_t *dir) {
    HKEY key;
    if (RegCreateKeyExW(HKEY_CURRENT_USER, L"Software\\SkyBOT", 0, NULL, 0,
                        KEY_WRITE, NULL, &key, NULL) == ERROR_SUCCESS) {
        RegSetValueExW(key, L"InstallDir", 0, REG_SZ, (const BYTE *)dir,
                       (DWORD)((wcslen(dir) + 1) * sizeof(wchar_t)));
        RegCloseKey(key);
    }
}

static void make_shortcut_args(const wchar_t *link_path, const wchar_t *target,
                          const wchar_t *work_dir, const wchar_t *args) {
    IShellLinkW *link = NULL;
    CoInitializeEx(NULL, COINIT_APARTMENTTHREADED);
    if (SUCCEEDED(CoCreateInstance(&CLSID_ShellLink, NULL, CLSCTX_INPROC_SERVER,
                                   &IID_IShellLinkW, (void **)&link)) && link) {
        link->lpVtbl->SetPath(link, target);
        if (args) link->lpVtbl->SetArguments(link, args);
        link->lpVtbl->SetWorkingDirectory(link, work_dir);
        link->lpVtbl->SetIconLocation(link, target, 0);
        link->lpVtbl->SetDescription(link, L"SkyBOT");
        IPersistFile *pf = NULL;
        if (SUCCEEDED(link->lpVtbl->QueryInterface(link, &IID_IPersistFile, (void **)&pf)) && pf) {
            pf->lpVtbl->Save(pf, link_path, TRUE);
            pf->lpVtbl->Release(pf);
        }
        link->lpVtbl->Release(link);
    }
    CoUninitialize();
}
static void make_shortcut(const wchar_t *link_path, const wchar_t *target,
                          const wchar_t *work_dir) {
    make_shortcut_args(link_path, target, work_dir, NULL);
}

/* 写卸载注册表：没有这一项，Windows 设置「应用」里就找不到 SkyBOT、没法卸载 */
static void register_uninstall(const wchar_t *dir) {
    HKEY key;
    if (RegCreateKeyExW(HKEY_CURRENT_USER,
        L"Software\\Microsoft\\Windows\\CurrentVersion\\Uninstall\\SkyBOT",
        0, NULL, 0, KEY_WRITE, NULL, &key, NULL) != ERROR_SUCCESS) return;
    wchar_t exe[MAX_PATH], cmd[MAX_PATH + 32];
    _snwprintf(exe, MAX_PATH, L"%s\\SkyBOT.exe", dir);
    _snwprintf(cmd, MAX_PATH + 32, L"\"%s\" /uninstall", exe);
    struct { const wchar_t *name; const wchar_t *val; } vals[] = {
        {L"DisplayName", L"SkyBOT"},
        {L"DisplayVersion", L"1.0.0"},
        {L"Publisher", L"Mewi Studio"},
        {L"InstallLocation", dir},
        {L"DisplayIcon", exe},
        {L"UninstallString", cmd},
        {L"QuietUninstallString", cmd},
    };
    for (size_t i = 0; i < sizeof(vals)/sizeof(vals[0]); i++)
        RegSetValueExW(key, vals[i].name, 0, REG_SZ, (const BYTE *)vals[i].val,
                       (DWORD)((wcslen(vals[i].val) + 1) * sizeof(wchar_t)));
    DWORD one = 1, size_kb = 81920;
    RegSetValueExW(key, L"NoModify", 0, REG_DWORD, (const BYTE *)&one, sizeof(one));
    RegSetValueExW(key, L"NoRepair", 0, REG_DWORD, (const BYTE *)&one, sizeof(one));
    RegSetValueExW(key, L"EstimatedSize", 0, REG_DWORD, (const BYTE *)&size_kb, sizeof(size_kb));
    RegCloseKey(key);
}

static void install_progress_cb(int done, int total, const char *name) {
    int pct = total > 0 ? (done * 100 / total) : 100;
    /* 带超时发送：UI 线程万一卡住，安装工作线程也不会被拖死转圈 */
    if (g_inst_hwnd)
        SendMessageTimeoutW(g_inst_hwnd, WM_INSTALL_PROGRESS, (WPARAM)pct,
                            (LPARAM)name, SMTO_ABORTIFHUNG, 500, NULL);
}

static DWORD WINAPI install_worker(LPVOID arg) {
    (void)arg;
    wchar_t dir[MAX_PATH];
    wcsncpy(dir, g_install_dir, MAX_PATH - 1); dir[MAX_PATH - 1] = 0;
    size_t len = wcslen(dir);
    while (len > 3 && (dir[len - 1] == L'\\' || dir[len - 1] == L'/')) dir[--len] = 0;

    wchar_t tmp[MAX_PATH];
    wcsncpy(tmp, dir, MAX_PATH - 1); tmp[MAX_PATH - 1] = 0;
    mkdirs_w(tmp);
    if (!SetCurrentDirectoryW(dir)) {
        PostMessageW(g_inst_hwnd, WM_INSTALL_DONE, 0, 1);
        return 0;
    }
    /* 解压 payload 到 <安装目录>\skybot-data（相对路径，中文目录也没事） */
    g_extract_progress = install_progress_cb;
    int n = extract_payload(_wfopen(g_self_w, L"rb"), "skybot-data");
    g_extract_progress = NULL;
    if (n < 0) { PostMessageW(g_inst_hwnd, WM_INSTALL_DONE, 0, 2); return 0; }
    write_file("skybot-data/.version", (const unsigned char *)SKYBOT_VERSION,
               strlen(SKYBOT_VERSION));

    /* 把自己复制成安装目录里的 SkyBOT.exe（已在安装目录运行则跳过） */
    wchar_t target[MAX_PATH];
    _snwprintf(target, MAX_PATH, L"%s\\SkyBOT.exe", dir);
    if (_wcsicmp(target, g_self_w) != 0) {
        if (!CopyFileW(g_self_w, target, FALSE)) {
            wchar_t old[MAX_PATH];
            _snwprintf(old, MAX_PATH, L"%s\\SkyBOT.exe.old", dir);
            DeleteFileW(old);
            MoveFileW(target, old);
            if (!CopyFileW(g_self_w, target, FALSE)) {
                PostMessageW(g_inst_hwnd, WM_INSTALL_DONE, 0, 3);
                return 0;
            }
        }
    }
    /* 已安装标记：之后双击 SkyBOT.exe 直接进应用，不再弹安装窗口 */
    write_file(".skybot-installed", (const unsigned char *)SKYBOT_VERSION,
               strlen(SKYBOT_VERSION));
    save_install_dir(dir);
    register_uninstall(dir);

    if (g_opt_desktop) {
        wchar_t desk[MAX_PATH], link[MAX_PATH];
        if (SHGetFolderPathW(NULL, CSIDL_DESKTOPDIRECTORY, NULL, 0, desk) == S_OK) {
            _snwprintf(link, MAX_PATH, L"%s\\SkyBOT.lnk", desk);
            make_shortcut(link, target, dir);
        }
    }
    if (g_opt_startmenu) {
        wchar_t prog[MAX_PATH], link[MAX_PATH], folder[MAX_PATH];
        if (SHGetFolderPathW(NULL, CSIDL_PROGRAMS, NULL, 0, prog) == S_OK) {
            _snwprintf(folder, MAX_PATH, L"%s\\SkyBOT", prog);
            CreateDirectoryW(folder, NULL);
            _snwprintf(link, MAX_PATH, L"%s\\SkyBOT.lnk", folder);
            make_shortcut(link, target, dir);
            _snwprintf(link, MAX_PATH, L"%s\\卸载 SkyBOT.lnk", folder);
            make_shortcut_args(link, target, dir, L"/uninstall");
        }
    }
    PostMessageW(g_inst_hwnd, WM_INSTALL_DONE, 1, 0);
    return 0;
}

static void update_space_label(HWND hwnd) {
    wchar_t path[MAX_PATH];
    GetDlgItemTextW(hwnd, IDC_PATH_EDIT, path, MAX_PATH);
    wchar_t root[4] = L"C:\\";
    if (path[0] && path[1] == L':') { root[0] = path[0]; }
    ULARGE_INTEGER free_bytes;
    wchar_t text[256];
    if (GetDiskFreeSpaceExW(root, &free_bytes, NULL, NULL)) {
        double gb = (double)free_bytes.QuadPart / (1024.0 * 1024.0 * 1024.0);
        _snwprintf(text, 256, L"所需空间约 80 MB，此磁盘可用 %.1f GB。升级安装会保留原有配置和数据。", gb);
    } else {
        _snwprintf(text, 256, L"所需空间约 80 MB。升级安装会保留原有配置和数据。");
    }
    SetDlgItemTextW(hwnd, IDC_SPACE, text);
}

static HFONT make_font(int size, int bold) {
    return CreateFontW(-size, 0, 0, 0, bold ? FW_BOLD : FW_NORMAL, 0, 0, 0,
                       DEFAULT_CHARSET, OUT_DEFAULT_PRECIS, CLIP_DEFAULT_PRECIS,
                       CLEARTYPE_QUALITY, DEFAULT_PITCH, L"Microsoft YaHei");
}

static HWND add_ctrl(HWND parent, const wchar_t *cls, const wchar_t *text,
                     DWORD style, int x, int y, int w, int h, int id, HFONT font) {
    HWND c = CreateWindowExW(0, cls, text, WS_CHILD | WS_VISIBLE | style,
                             x, y, w, h, parent, (HMENU)(INT_PTR)id,
                             GetModuleHandleW(NULL), NULL);
    if (font) SendMessageW(c, WM_SETFONT, (WPARAM)font, TRUE);
    return c;
}

static LRESULT CALLBACK installer_wndproc(HWND hwnd, UINT msg, WPARAM wp, LPARAM lp) {
    if (msg == WM_CTLCOLORSTATIC || msg == WM_CTLCOLORBTN) {
        HDC hdc = (HDC)wp;
        SetTextColor(hdc, RGB(0xF4, 0xF1, 0xFF));
        SetBkMode(hdc, TRANSPARENT);
        static HBRUSH bg = NULL;
        if (!bg) bg = CreateSolidBrush(RGB(0x17, 0x16, 0x2B));
        return (LRESULT)bg;
    }
    switch (msg) {
    case WM_CREATE: {
        HFONT title_font = make_font(30, 1);
        HFONT normal = make_font(15, 0);
        HFONT small = make_font(13, 0);
        add_ctrl(hwnd, L"STATIC", L"SkyBOT", SS_LEFT, 36, 28, 300, 42, -1, title_font);
        add_ctrl(hwnd, L"STATIC", L"安装向导 · Mewi Studio · 喵云社", SS_LEFT, 38, 74, 420, 22, -1, normal);
        add_ctrl(hwnd, L"STATIC", L"安装位置", SS_LEFT, 38, 118, 200, 22, -1, normal);
        wchar_t def[MAX_PATH];
        default_install_dir(def, MAX_PATH);
        add_ctrl(hwnd, L"EDIT", def,
                 WS_BORDER | ES_AUTOHSCROLL, 38, 144, 430, 32, IDC_PATH_EDIT, normal);
        add_ctrl(hwnd, L"BUTTON", L"浏览…", BS_PUSHBUTTON, 478, 144, 92, 32, IDC_BROWSE, normal);
        add_ctrl(hwnd, L"STATIC", L"", SS_LEFT, 38, 184, 540, 36, IDC_SPACE, small);
        HWND cb1 = add_ctrl(hwnd, L"BUTTON", L"创建桌面快捷方式", BS_AUTOCHECKBOX, 38, 228, 220, 24, IDC_DESKTOP, normal);
        HWND cb2 = add_ctrl(hwnd, L"BUTTON", L"创建开始菜单快捷方式", BS_AUTOCHECKBOX, 268, 228, 260, 24, IDC_STARTMENU, normal);
        HWND cb3 = add_ctrl(hwnd, L"BUTTON", L"安装完成后立即启动 SkyBOT", BS_AUTOCHECKBOX, 38, 258, 320, 24, IDC_LAUNCH, normal);
        SendMessageW(cb1, BM_SETCHECK, BST_CHECKED, 0);
        SendMessageW(cb2, BM_SETCHECK, BST_CHECKED, 0);
        SendMessageW(cb3, BM_SETCHECK, BST_CHECKED, 0);
        HWND prog = add_ctrl(hwnd, PROGRESS_CLASSW, L"", PBS_SMOOTH, 38, 300, 532, 18, IDC_PROGRESS, normal);
        SendMessageW(prog, PBM_SETRANGE, 0, MAKELPARAM(0, 100));
        add_ctrl(hwnd, L"STATIC", L"选择安装位置后点「立即安装」", SS_LEFT, 38, 326, 532, 22, IDC_STATUS, small);
        add_ctrl(hwnd, L"BUTTON", L"立即安装", BS_DEFPUSHBUTTON, 368, 362, 110, 38, IDC_INSTALL, normal);
        add_ctrl(hwnd, L"BUTTON", L"取消", BS_PUSHBUTTON, 488, 362, 82, 38, IDC_CANCEL, normal);
        update_space_label(hwnd);
        return 0;
    }
    case WM_COMMAND: {
        int id = LOWORD(wp);
        if (id == IDC_BROWSE && !g_installing) {
            BROWSEINFOW bi; memset(&bi, 0, sizeof(bi));
            bi.hwndOwner = hwnd;
            bi.lpszTitle = L"选择 SkyBOT 的安装文件夹";
            bi.ulFlags = BIF_RETURNONLYFSDIRS | BIF_NEWDIALOGSTYLE;
            LPITEMIDLIST pidl = SHBrowseForFolderW(&bi);
            if (pidl) {
                wchar_t picked[MAX_PATH];
                if (SHGetPathFromIDListW(pidl, picked)) {
                    size_t plen = wcslen(picked);
                    if (plen < 7 || _wcsicmp(picked + plen - 6, L"SkyBOT") != 0) {
                        if (plen && picked[plen - 1] != L'\\')
                            wcsncat(picked, L"\\SkyBOT", MAX_PATH - plen - 1);
                        else
                            wcsncat(picked, L"SkyBOT", MAX_PATH - plen - 1);
                    }
                    SetDlgItemTextW(hwnd, IDC_PATH_EDIT, picked);
                    update_space_label(hwnd);
                }
                CoTaskMemFree(pidl);
            }
        } else if (id == IDC_PATH_EDIT && HIWORD(wp) == EN_CHANGE) {
            update_space_label(hwnd);
        } else if (id == IDC_INSTALL && !g_installing) {
            wchar_t path[MAX_PATH];
            GetDlgItemTextW(hwnd, IDC_PATH_EDIT, path, MAX_PATH);
            if (!path[0] || path[1] != L':') {
                MessageBoxW(hwnd, L"安装位置不对。\n\n中文提示：请填写完整的磁盘路径，例如 D:\\SkyBOT，或点「浏览…」选择文件夹。",
                            L"SkyBOT 安装", MB_OK | MB_ICONWARNING);
                return 0;
            }
            wcsncpy(g_install_dir, path, MAX_PATH - 1);
            g_install_dir[MAX_PATH - 1] = 0;
            g_opt_desktop = IsDlgButtonChecked(hwnd, IDC_DESKTOP) == BST_CHECKED;
            g_opt_startmenu = IsDlgButtonChecked(hwnd, IDC_STARTMENU) == BST_CHECKED;
            g_opt_launch = IsDlgButtonChecked(hwnd, IDC_LAUNCH) == BST_CHECKED;
            g_installing = 1;
            EnableWindow(GetDlgItem(hwnd, IDC_INSTALL), FALSE);
            EnableWindow(GetDlgItem(hwnd, IDC_BROWSE), FALSE);
            EnableWindow(GetDlgItem(hwnd, IDC_PATH_EDIT), FALSE);
            SetDlgItemTextW(hwnd, IDC_INSTALL, L"安装中…");
            SetDlgItemTextW(hwnd, IDC_STATUS, L"正在解压文件…");
            CreateThread(NULL, 0, install_worker, NULL, 0, NULL);
        } else if (id == IDC_CANCEL) {
            if (g_installing) {
                MessageBoxW(hwnd, L"正在安装，等进度走完再关窗口。", L"SkyBOT 安装",
                            MB_OK | MB_ICONINFORMATION);
            } else {
                DestroyWindow(hwnd);
            }
        }
        return 0;
    }
    case WM_INSTALL_PROGRESS: {
        SendDlgItemMessageW(hwnd, IDC_PROGRESS, PBM_SETPOS, wp, 0);
        const char *name = (const char *)lp;
        wchar_t wname[512], text[640];
        MultiByteToWideChar(CP_UTF8, 0, name, -1, wname, 512);
        _snwprintf(text, 640, L"正在解压 %d%% · %s", (int)wp, wname);
        SetDlgItemTextW(hwnd, IDC_STATUS, text);
        return 0;
    }
    case WM_INSTALL_DONE: {
        g_installing = 0;
        if (wp == 1) {
            SendDlgItemMessageW(hwnd, IDC_PROGRESS, PBM_SETPOS, 100, 0);
            SetDlgItemTextW(hwnd, IDC_STATUS, L"安装完成");
            wchar_t target[MAX_PATH];
            _snwprintf(target, MAX_PATH, L"%s\\SkyBOT.exe", g_install_dir);
            if (g_opt_launch) {
                STARTUPINFOW si; PROCESS_INFORMATION pi;
                memset(&si, 0, sizeof(si)); si.cb = sizeof(si);
                memset(&pi, 0, sizeof(pi));
                wchar_t cmd[MAX_PATH + 4];
                _snwprintf(cmd, MAX_PATH + 4, L"\"%s\"", target);
                if (CreateProcessW(target, cmd, NULL, NULL, FALSE, 0, NULL,
                                   g_install_dir, &si, &pi)) {
                    CloseHandle(pi.hThread); CloseHandle(pi.hProcess);
                }
            } else {
                MessageBoxW(hwnd, L"SkyBOT 安装完成。\n\n以后从桌面或开始菜单的 SkyBOT 图标打开。",
                            L"SkyBOT 安装", MB_OK | MB_ICONINFORMATION);
            }
            DestroyWindow(hwnd);
        } else {
            EnableWindow(GetDlgItem(hwnd, IDC_INSTALL), TRUE);
            EnableWindow(GetDlgItem(hwnd, IDC_BROWSE), TRUE);
            EnableWindow(GetDlgItem(hwnd, IDC_PATH_EDIT), TRUE);
            SetDlgItemTextW(hwnd, IDC_INSTALL, L"立即安装");
            const wchar_t *why = lp == 1 ? L"没法在这个位置创建文件夹。\n\n中文提示：换一个能写文件的位置，例如 D:\\SkyBOT，不要装到系统目录。"
                : lp == 3 ? L"SkyBOT.exe 复制失败。\n\n中文提示：如果 SkyBOT 正在运行，先退出再安装；或换一个安装位置。"
                : L"解压失败。\n\n中文提示：磁盘空间不足或杀毒软件拦截，请留足空间、放行后重试。";
            MessageBoxW(hwnd, why, L"SkyBOT 安装", MB_OK | MB_ICONERROR);
            SetDlgItemTextW(hwnd, IDC_STATUS, L"安装失败，改好后重试");
        }
        return 0;
    }
    case WM_CLOSE:
        if (g_installing) return 0;
        DestroyWindow(hwnd);
        return 0;
    case WM_DESTROY:
        PostQuitMessage(0);
        return 0;
    }
    return DefWindowProcW(hwnd, msg, wp, lp);
}

static int run_installer(HINSTANCE inst) {
    INITCOMMONCONTROLSEX icc;
    icc.dwSize = sizeof(icc);
    icc.dwICC = ICC_PROGRESS_CLASS;
    InitCommonControlsEx(&icc);
    WNDCLASSW wc; memset(&wc, 0, sizeof(wc));
    wc.lpfnWndProc = installer_wndproc;
    wc.hInstance = inst;
    wc.lpszClassName = L"SkyBOTInstaller";
    wc.hIcon = LoadIconW(inst, MAKEINTRESOURCEW(1));
    wc.hCursor = LoadCursorW(NULL, (LPCWSTR)MAKEINTRESOURCEW(32512));
    wc.hbrBackground = CreateSolidBrush(RGB(0x17, 0x16, 0x2B));
    RegisterClassW(&wc);
    int w = 626, h = 452;
    int x = (GetSystemMetrics(SM_CXSCREEN) - w) / 2;
    int y = (GetSystemMetrics(SM_CYSCREEN) - h) / 2;
    g_inst_hwnd = CreateWindowExW(0, wc.lpszClassName, L"SkyBOT 安装",
        WS_OVERLAPPED | WS_CAPTION | WS_SYSMENU | WS_MINIMIZEBOX,
        x, y, w, h, NULL, NULL, inst, NULL);
    if (!g_inst_hwnd) return 1;
    ShowWindow(g_inst_hwnd, SW_SHOW);
    UpdateWindow(g_inst_hwnd);
    SetForegroundWindow(g_inst_hwnd);
    MSG msg;
    while (GetMessageW(&msg, NULL, 0, 0) > 0) {
        if (!IsDialogMessageW(g_inst_hwnd, &msg)) {
            TranslateMessage(&msg);
            DispatchMessageW(&msg);
        }
    }
    return 0;
}

/* ---- 卸载：复制自己到临时目录再删安装目录（运行中的 exe 删不掉自己） ---- */
static int delete_tree_w(const wchar_t *path) {
    DWORD attr = GetFileAttributesW(path);
    if (attr == INVALID_FILE_ATTRIBUTES) return 1;
    if (!(attr & FILE_ATTRIBUTE_DIRECTORY)) {
        SetFileAttributesW(path, FILE_ATTRIBUTE_NORMAL);
        return DeleteFileW(path) != 0;
    }
    wchar_t pat[MAX_PATH];
    _snwprintf(pat, MAX_PATH, L"%s\\*", path);
    WIN32_FIND_DATAW fd;
    HANDLE h = FindFirstFileW(pat, &fd);
    int ok = 1;
    if (h != INVALID_HANDLE_VALUE) {
        do {
            if (!wcscmp(fd.cFileName, L".") || !wcscmp(fd.cFileName, L"..")) continue;
            wchar_t child[MAX_PATH];
            _snwprintf(child, MAX_PATH, L"%s\\%s", path, fd.cFileName);
            if (!delete_tree_w(child)) ok = 0;
        } while (FindNextFileW(h, &fd));
        FindClose(h);
    }
    if (!RemoveDirectoryW(path)) ok = 0;
    return ok;
}

static int looks_like_install_dir(const wchar_t *dir) {
    if (!dir || wcslen(dir) <= 3) return 0; /* 不删盘根 */
    wchar_t marker[MAX_PATH], exe[MAX_PATH];
    _snwprintf(marker, MAX_PATH, L"%s\\.skybot-installed", dir);
    _snwprintf(exe, MAX_PATH, L"%s\\SkyBOT.exe", dir);
    return GetFileAttributesW(marker) != INVALID_FILE_ATTRIBUTES &&
           GetFileAttributesW(exe) != INVALID_FILE_ATTRIBUTES;
}

static void remove_shortcuts_and_registry(void) {
    wchar_t buf[MAX_PATH], link[MAX_PATH];
    if (SHGetFolderPathW(NULL, CSIDL_DESKTOPDIRECTORY, NULL, 0, buf) == S_OK) {
        _snwprintf(link, MAX_PATH, L"%s\\SkyBOT.lnk", buf);
        DeleteFileW(link);
    }
    if (SHGetFolderPathW(NULL, CSIDL_PROGRAMS, NULL, 0, buf) == S_OK) {
        wchar_t folder[MAX_PATH];
        _snwprintf(folder, MAX_PATH, L"%s\\SkyBOT", buf);
        delete_tree_w(folder);
    }
    RegDeleteKeyW(HKEY_CURRENT_USER,
        L"Software\\Microsoft\\Windows\\CurrentVersion\\Uninstall\\SkyBOT");
    RegDeleteKeyW(HKEY_CURRENT_USER, L"Software\\SkyBOT");
}

static int run_uninstall_cleanup(const wchar_t *dir) {
    if (!looks_like_install_dir(dir)) {
        MessageBoxW(NULL, L"卸载停下了：这个文件夹不像 SkyBOT 安装目录，为防误删没有删除。\n\n中文提示：手动删除你安装 SkyBOT 的那个文件夹即可。",
                    L"SkyBOT 卸载", MB_OK | MB_ICONWARNING);
        return 1;
    }
    remove_shortcuts_and_registry();
    int ok = 0;
    for (int i = 0; i < 40 && !ok; i++) { /* 等原 exe 退出、文件解锁 */
        ok = delete_tree_w(dir);
        if (!ok) Sleep(250);
    }
    if (ok) {
        MessageBoxW(NULL, L"SkyBOT 已卸载：程序、数据、快捷方式和卸载记录都删掉了。",
                    L"SkyBOT 卸载", MB_OK | MB_ICONINFORMATION);
        return 0;
    }
    MessageBoxW(NULL, L"SkyBOT 没删干净：有文件正被占用。\n\n中文提示：先关闭 SkyBOT 窗口，在任务管理器里结束 pythonw.exe，再手动删除安装文件夹；快捷方式和卸载记录已经清掉。",
                L"SkyBOT 卸载", MB_OK | MB_ICONWARNING);
    return 1;
}

static int run_uninstaller(const wchar_t *dir_w, const wchar_t *exe_w) {
    if (!looks_like_install_dir(dir_w)) {
        MessageBoxW(NULL, L"这里不是已安装的 SkyBOT，卸载不了。\n\n中文提示：到安装目录双击 SkyBOT.exe 选卸载，或直接手动删除安装文件夹（默认在 %LOCALAPPDATA%\\Programs\\SkyBOT）。",
                    L"SkyBOT 卸载", MB_OK | MB_ICONWARNING);
        return 1;
    }
    int r = MessageBoxW(NULL,
        L"确定卸载 SkyBOT 吗？\n\n会删除安装目录里的程序和 skybot-data 数据（配置、插件都在里面），桌面和开始菜单快捷方式、设置里的卸载记录也会清掉。\n\n请先关闭正在运行的 SkyBOT 窗口。",
        L"SkyBOT 卸载", MB_YESNO | MB_ICONQUESTION);
    if (r != IDYES) return 0;
    wchar_t temp[MAX_PATH], copy[MAX_PATH];
    if (!GetTempPathW(MAX_PATH, temp)) return 1;
    _snwprintf(copy, MAX_PATH, L"%sSkyBOT-uninstall-%lu.exe", temp,
               (unsigned long)GetCurrentProcessId());
    if (!CopyFileW(exe_w, copy, FALSE)) {
        MessageBoxW(NULL, L"卸载程序复制失败。\n\n中文提示：手动删除安装文件夹即可（默认 %LOCALAPPDATA%\\Programs\\SkyBOT），再删桌面快捷方式。",
                    L"SkyBOT 卸载", MB_OK | MB_ICONERROR);
        return 1;
    }
    wchar_t cmd[MAX_PATH * 2 + 64];
    _snwprintf(cmd, MAX_PATH * 2 + 64, L"\"%s\" /uninstall-cleanup \"%s\"", copy, dir_w);
    STARTUPINFOW si; PROCESS_INFORMATION pi;
    memset(&si, 0, sizeof(si)); si.cb = sizeof(si);
    memset(&pi, 0, sizeof(pi));
    if (!CreateProcessW(copy, cmd, NULL, NULL, FALSE, 0, NULL, temp, &si, &pi)) {
        MessageBoxW(NULL, L"卸载程序启动失败。\n\n中文提示：手动删除安装文件夹即可（默认 %LOCALAPPDATA%\\Programs\\SkyBOT）。",
                    L"SkyBOT 卸载", MB_OK | MB_ICONERROR);
        return 1;
    }
    CloseHandle(pi.hThread); CloseHandle(pi.hProcess);
    return 0;
}

int WINAPI WinMain(HINSTANCE inst, HINSTANCE prev, LPSTR cmdline, int show) {
    (void)prev; (void)show;
    wchar_t exe_w[MAX_PATH];
    if (!GetModuleFileNameW(NULL, exe_w, MAX_PATH)) return 1;
    wchar_t dir_w[MAX_PATH];
    wcsncpy(dir_w, exe_w, MAX_PATH);
    wchar_t *slash = wcsrchr(dir_w, L'\\');
    if (slash) *slash = 0;
    SetCurrentDirectoryW(dir_w);
    wcsncpy(g_self_w, exe_w, MAX_PATH - 1);
    g_self_w[MAX_PATH - 1] = 0;

    /* 没装过（同目录没有 .skybot-installed）先弹 QQ 式安装窗口选安装地址；
       装好的 SkyBOT.exe 双击直接进应用。/setup 强制重装，/portable 免安装直跑。 */
    if (cmdline && strstr(cmdline, "uninstall-cleanup")) {
        int argc = 0;
        LPWSTR *argv = CommandLineToArgvW(GetCommandLineW(), &argc);
        const wchar_t *target = (argv && argc >= 3) ? argv[2] : dir_w;
        int rc = run_uninstall_cleanup(target);
        if (argv) LocalFree(argv);
        return rc;
    }
    if (cmdline && strstr(cmdline, "uninstall"))
        return run_uninstaller(dir_w, exe_w);
    int force_setup = cmdline && (strstr(cmdline, "setup") || strstr(cmdline, "install"));
    int portable = cmdline && strstr(cmdline, "portable");
    DWORD marker_attr = GetFileAttributesW(L".skybot-installed");
    if (!portable && (force_setup || marker_attr == INVALID_FILE_ATTRIBUTES))
        return run_installer(inst);

    /* 原生应用程序窗口：窗口先开，解压和等后台在工作线程里，不再打开浏览器 */
    return run_native_window(inst, dir_w);
}
#else
int main(int argc, char **argv) {
    char exe_path[PATH_MAX];
    ssize_t len = readlink("/proc/self/exe", exe_path, sizeof(exe_path) - 1);
    if (len < 0) { fprintf(stderr, "找不到自己\n"); return 1; }
    exe_path[len] = 0;
    char dir[PATH_MAX];
    snprintf(dir, sizeof(dir), "%s", exe_path);
    char *slash = strrchr(dir, '/');
    if (slash) *slash = 0;
    char data_dir[PATH_MAX];
    snprintf(data_dir, sizeof(data_dir), "%s/skybot-data", dir);
    char marker[128] = "";
    if (read_version_marker(data_dir, marker, sizeof(marker)) != 0 ||
        strcmp(marker, SKYBOT_VERSION) != 0) {
        char dd[PATH_MAX];
        snprintf(dd, sizeof(dd), "%s", data_dir);
        mkdirs(dd);
        int n = extract_payload(fopen(exe_path, "rb"), data_dir);
        if (n < 0) { fprintf(stderr, "解压失败 %d\n", n); return 1; }
        printf("已解压 %d 个文件到 %s\n", n, data_dir);
        char vpath[PATH_MAX];
        snprintf(vpath, sizeof(vpath), "%s/.version", data_dir);
        write_file(vpath, (const unsigned char *)SKYBOT_VERSION,
                   strlen(SKYBOT_VERSION));
    } else {
        printf("版本一致，跳过解压\n");
    }
    if (getenv("SKYBOT_LAUNCH")) {
        char main_py[PATH_MAX];
        snprintf(main_py, sizeof(main_py), "%s/app/main.py", data_dir);
        setenv("SKYBOT_DATA_DIR", data_dir, 1);
        setenv("SKYBOT_EXE", exe_path, 1);
        execlp("python3", "python3", main_py, "--data-dir", data_dir,
               "--no-browser", (char *)NULL);
        perror("exec python3");
        return 1;
    }
    (void)argc; (void)argv;
    return 0;
}
#endif
